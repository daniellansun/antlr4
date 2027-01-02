/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.Assert.*;

/**
 * Targeted tests for {@code RS-1b} ({@link LexerKeywordTable} split
 * {@code int[] sigs} + {@code int[] metaAndType} collision-free table, BMP
 * inner-char collision guard, linear fallback, and {@code overflowKeyOff}
 * {@code > 0xFFFF} pool guard), {@code CQ-S1} ({@link LexerATNSimulator} cold
 * delegation to {@link LexerSimulatorHooks}), and {@code CQ-S2}
 * ({@link Locale#ROOT} on lexer action {@code toString()}).
 */
public class TestStreamWaveLexerKeywordAndHooks {

	private static final String[] JAVA_KEYWORDS = {
		"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
		"continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
		"for", "if", "goto", "implements", "import", "instanceof", "int", "interface", "long", "native",
		"new", "package", "private", "protected", "public", "return", "short", "static", "strictfp", "super",
		"switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while"
	};

	private static void assertAllOverloads(LexerKeywordTable tbl, String s, int expected) {
		assertEquals("String:" + s, expected, tbl.classify(s, 0, s.length()));
		char[] ch = s.toCharArray();
		assertEquals("char[]:" + s, expected, tbl.classify(ch, 0, ch.length));
		int[] cps = new int[s.length()];
		for (int i = 0; i < s.length(); i++) {
			cps[i] = s.charAt(i);
		}
		assertEquals("int[]:" + s, expected, tbl.classify(cps, 0, cps.length));
		assertEquals("CharStream:" + s, expected, tbl.classify(CharStreams.fromString(s), 0, s.length()));
		boolean latin1 = true;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) > 0xFF) {
				latin1 = false;
				break;
			}
		}
		if (latin1) {
			byte[] bs = s.getBytes(StandardCharsets.ISO_8859_1);
			assertEquals("byte[]:" + s, expected, tbl.classify(bs, 0, bs.length));
		}
	}

	@Test
	public void testSplitPerfectTableBaseCap256AndBmpCollisionGuard() throws Exception {
		Field perfectField = LexerKeywordTable.class.getDeclaredField("perfect");
		perfectField.setAccessible(true);
		Field sigsField = LexerKeywordTable.class.getDeclaredField("sigs");
		sigsField.setAccessible(true);
		Field metaField = LexerKeywordTable.class.getDeclaredField("metaAndType");
		metaField.setAccessible(true);

		// Small 16-keyword set stays collision-free at baseCap (64)
		String[] small = {
			"if", "do", "for", "try", "int", "new", "void", "else",
			"this", "case", "class", "final", "while", "public", "return", "static"
		};
		int[] smallTypes = new int[small.length];
		for (int i = 0; i < small.length; i++) {
			smallTypes[i] = i + 1;
		}
		LexerKeywordTable smallTbl = new LexerKeywordTable(999, small, smallTypes, new long[1]);
		assertTrue("16-keyword table must find 0-collision multiplier", perfectField.getBoolean(smallTbl));
		int[] smallSigs = (int[]) sigsField.get(smallTbl);
		assertEquals(smallSigs.length, ((int[]) metaField.get(smallTbl)).length);
		assertTrue("16-keyword table must stay <= 128 slots", smallSigs.length <= 128);
		for (int i = 0; i < small.length; i++) {
			assertAllOverloads(smallTbl, small[i], smallTypes[i]);
		}

		// Full 50-keyword Java set: collision-free split int[] table <= 512 slots
		int[] javaTypes = new int[JAVA_KEYWORDS.length];
		for (int i = 0; i < JAVA_KEYWORDS.length; i++) {
			javaTypes[i] = i + 1;
		}
		LexerKeywordTable javaTbl = new LexerKeywordTable(999, JAVA_KEYWORDS, javaTypes, new long[2]);
		assertTrue("Java 50-keyword table must achieve 0 collisions", perfectField.getBoolean(javaTbl));
		int[] javaSigs = (int[]) sigsField.get(javaTbl);
		assertTrue("Java 50-keyword sigs table must stay <= 512 slots", javaSigs.length <= 512);
		for (int i = 0; i < JAVA_KEYWORDS.length; i++) {
			assertAllOverloads(javaTbl, JAVA_KEYWORDS[i], javaTypes[i]);
		}
		String[] misses = {
			"i", "in", "it", "fo", "els", "thix", "voids", "clasx", "claxs",
			"finxl", "whixx", "publix", "returx", "statix", "synchronizedx", "identifier"
		};
		for (String m : misses) {
			assertAllOverloads(javaTbl, m, 999);
		}

		// Critical BMP & Latin-1 collision guard: 0x0162 / 0xE2 must NEVER match ASCII 'b'
		String[] bmpTarget = { "abcd", "abcde", "abcdef" };
		LexerKeywordTable bmpTbl = new LexerKeywordTable(500, bmpTarget, new int[] { 10, 11, 12 }, new long[1]);
		assertAllOverloads(bmpTbl, "abcd", 10);
		assertAllOverloads(bmpTbl, "abcde", 11);
		assertAllOverloads(bmpTbl, "abcdef", 12);
		assertAllOverloads(bmpTbl, "a\u0162cd", 500);
		assertAllOverloads(bmpTbl, "a\u0162cde", 500);
		assertAllOverloads(bmpTbl, "abc\u0164e", 500);
		assertAllOverloads(bmpTbl, "a\u0162cdef", 500);
		assertEquals(500, bmpTbl.classify(new byte[] { 'a', (byte) 0xE2, 'c', 'd' }, 0, 4));
		assertEquals(500, bmpTbl.classify(new byte[] { 'a', (byte) 0xE2, 'c', 'd', 'e' }, 0, 5));
		assertEquals(500, bmpTbl.classify(new byte[] { 'a', 'b', 'c', (byte) 0xE4, 'e' }, 0, 5));
		assertAllOverloads(bmpTbl, "abce", 500);
		assertAllOverloads(bmpTbl, "abcdd", 500);
	}

	@Test
	public void testLinearProbingCollisionFallbackPromotedCapAndOverflowPool() throws Exception {
		Field perfectField = LexerKeywordTable.class.getDeclaredField("perfect");
		perfectField.setAccessible(true);

		// Duplicate signature forces perfect == false linear probing across all lengths
		String[] lits = { "a", "if", "for", "abde", "acde", "abxde", "acyde", "ab1234e", "ac1234e" };
		int[] types = { 1, 2, 3, 4, 5, 6, 7, 8, 9 };
		LexerKeywordTable linear = new LexerKeywordTable(777, lits, types, new long[1]);
		assertFalse("Duplicate signatures must select linear probe fallback", perfectField.getBoolean(linear));
		for (int i = 0; i < lits.length; i++) {
			assertAllOverloads(linear, lits[i], types[i]);
		}
		assertAllOverloads(linear, "azde", 777);
		assertAllOverloads(linear, "a\u0162de", 777);
		assertAllOverloads(linear, "abzde", 777);
		assertAllOverloads(linear, "abx\u0164e", 777);
		assertAllOverloads(linear, "ab9999e", 777);

		// Overflow keyPool (> 0xFFFF bytes of len>=4 keywords) uses overflowKeyOff fallback
		int nHuge = 1100;
		String[] hugeLits = new String[nHuge];
		int[] hugeTypes = new int[nHuge];
		char[] pad = new char[58];
		Arrays.fill(pad, 'x');
		String prefix = new String(pad);
		for (int i = 0; i < nHuge; i++) {
			hugeLits[i] = prefix + String.format(Locale.ROOT, "%04d", i);
			hugeTypes[i] = i + 1;
		}
		LexerKeywordTable hugeTbl = new LexerKeywordTable(9999, hugeLits, hugeTypes, new long[1]);
		assertFalse("Overflow keyPool must use linear overflowKeyOff fallback", perfectField.getBoolean(hugeTbl));
		assertAllOverloads(hugeTbl, hugeLits[0], 1);
		assertAllOverloads(hugeTbl, hugeLits[nHuge - 1], nHuge);
		assertAllOverloads(hugeTbl, prefix + "9999", 9999);

		// Dense 64-keyword distinct-sig set (baseCap=256 fails 512 trials -> promotes to 512!)
		Field sigsField = LexerKeywordTable.class.getDeclaredField("sigs");
		sigsField.setAccessible(true);
		String[] dense = new String[64];
		int[] denseTypes = new int[64];
		for (int i = 0; i < 64; i++) {
			int x = (i * 37 + 9 * 13) ^ (i * 7);
			dense[i] = String.valueOf((char) ('a' + (i % 26)))
				+ (char) ('a' + ((x >>> 1) % 26))
				+ (char) ('a' + ((x >>> 3) % 26))
				+ (char) ('a' + ((i / 26) % 26))
				+ (char) ('a' + (x % 26));
			denseTypes[i] = i + 1;
		}
		LexerKeywordTable denseTbl = new LexerKeywordTable(888, dense, denseTypes, new long[2]);
		assertTrue("64-keyword distinct-sig set must promote to 512 perfect table", perfectField.getBoolean(denseTbl));
		assertEquals(512, ((int[]) sigsField.get(denseTbl)).length);
		for (int i = 0; i < 64; i++) {
			assertAllOverloads(denseTbl, dense[i], denseTypes[i]);
		}
		assertAllOverloads(denseTbl, "zzzzz", 888);

		// Single-keyword table (rawSigs.length == 1 branch)
		LexerKeywordTable single = new LexerKeywordTable(50, new String[] { "alpha" }, new int[] { 2 }, new long[1]);
		assertTrue(perfectField.getBoolean(single));
		assertAllOverloads(single, "alpha", 2);
		assertAllOverloads(single, "alphb", 50);
	}

	@Test
	public void testLexerSimulatorHooksColdDelegationAndActionsLocaleRoot() {
		// Verify CQ-S1 cold methods on LexerATNSimulator delegate cleanly to LexerSimulatorHooks
		ATN atn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.ruleIndex = 0;
		s0.ruleIndex = 0;
		r0.stopState = s0;
		atn.addState(r0);
		atn.addState(s0);
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(mid);
		r0.addTransition(new AtomTransition(mid, 'a'));
		mid.addTransition(new EpsilonTransition(s0));
		modeStart.addTransition(new EpsilonTransition(r0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[] { new LexerTypeAction(2) };
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };

		LexerATNSimulator sim = new LexerATNSimulator(null, atn);
		org.antlr.v4.runtime.CharStream cs = CharStreams.fromString("a");
		ATNConfigSet start = sim.computeStartState(cs, modeStart);
		assertFalse(start.isEmpty());

		ATNConfigSet reach = new OrderedATNConfigSet();
		sim.getReachableConfigSet(cs, start, reach, 'a');
		assertFalse(reach.isEmpty());

		ATNConfig baseCfg = ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL);
		assertNotNull(sim.getEpsilonTarget(cs, baseCfg, new EpsilonTransition(mid), reach, false, false));

		RuleTransition rt = new RuleTransition(r0, 0, 0, s0);
		ATNConfig ruleCfg = sim.getEpsilonTarget(cs, baseCfg, rt, reach, false, false);
		assertNotNull(ruleCfg);
		rt.optimizedTailCall = true;
		PredictionContext nonEmptyCtx = PredictionContext.EMPTY_FULL.getChild(s0.stateNumber);
		ATNConfig nonEmptyCfg = ATNConfig.create(r0, 1, nonEmptyCtx);
		assertNotNull(sim.getEpsilonTarget(cs, nonEmptyCfg, rt, reach, false, false));

		ATNConfig actCfg = sim.getEpsilonTarget(cs, baseCfg, new ActionTransition(mid, 0, 0, false), reach, false, false);
		assertNotNull(actCfg.getLexerActionExecutor());
		ATNConfig actRefCfg = sim.getEpsilonTarget(cs, nonEmptyCfg, new ActionTransition(mid, 0, 0, false), reach, false, false);
		assertNull(actRefCfg.getLexerActionExecutor());

		ATNConfig predCfg = sim.getEpsilonTarget(cs, baseCfg, new PredicateTransition(mid, 0, 0, false), reach, false, false);
		assertNotNull(predCfg);
		assertTrue(reach.hasSemanticContext());

		assertNull(sim.getEpsilonTarget(cs, baseCfg, new AtomTransition(mid, 'a'), reach, false, false));
		assertNotNull(sim.getEpsilonTarget(cs, baseCfg, new SetTransition(mid, IntervalSet.of(org.antlr.v4.runtime.CharStream.EOF)), reach, false, true));

		try {
			sim.getEpsilonTarget(cs, baseCfg, new PrecedencePredicateTransition(mid, 1), reach, false, false);
			fail("Expected UnsupportedOperationException for lexer precedence predicate");
		}
		catch (UnsupportedOperationException expected) {
		}

		// CQ-S2: Locale.ROOT formatting under Arabic-Indic digit locale
		Locale prev = Locale.getDefault();
		try {
			Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
			assertEquals("channel(12)", new LexerChannelAction(12).toString());
			assertEquals("mode(3)", new LexerModeAction(3).toString());
			assertEquals("pushMode(4)", new LexerPushModeAction(4).toString());
			assertEquals("type(7)", new LexerTypeAction(7).toString());
		}
		finally {
			Locale.setDefault(prev);
		}
	}
}
