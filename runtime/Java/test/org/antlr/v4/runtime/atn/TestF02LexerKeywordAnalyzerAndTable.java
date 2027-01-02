/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.add;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.addLiteralRule;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.addPlusSetRule;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.buildTwoRuleAtn;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.initRule;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link LexerKeywordTable} direct classification overloads,
 * hash-collision probing, bounds handling, and defensive edge cases in
 * {@link LexerKeywordAnalyzer} and {@link LexerKeywordRuleSim}.
 */
public class TestF02LexerKeywordAnalyzerAndTable {

	@Test
	public void testDirectClassifyOverloadsCollisionsAndBounds() {
		// Construct table with both <64 ('$'=36) and >=64 ('a'..'z') first chars + forced hash collisions + alt >= 64
		String[] lits = { "$", "ab", "ba", "ac", "ad", "ae", "af", "ag", "ifdef" };
		int[] types = { 10, 11, 12, 13, 14, 15, 16, 17, 18 };
		long[] supp = new long[] { 1L, 1L << 5 }; // alt 0 and alt 69
		LexerKeywordTable tbl = new LexerKeywordTable(99, lits, types, supp);

		assertEquals(99, tbl.getIdentifierType());
		assertEquals(lits.length, tbl.getKeywordCount());
		assertTrue(tbl.isSuppressedAlt(0));
		assertTrue(tbl.isSuppressedAlt(69));
		assertFalse(tbl.isSuppressedAlt(-1));
		assertFalse(tbl.isSuppressedAlt(1));
		assertFalse(tbl.isSuppressedAlt(200));

		// Every literal matches across String, byte[], char[], int[], CharStream
		for (int i = 0; i < lits.length; i++) {
			String w = lits[i];
			String padded = "X" + w + "Y";
			assertEquals(types[i], tbl.classify(padded, 1, 1 + w.length()));
			assertEquals(types[i], tbl.classify(padded.getBytes(StandardCharsets.ISO_8859_1), 1, 1 + w.length()));
			assertEquals(types[i], tbl.classify(padded.toCharArray(), 1, 1 + w.length()));
			int[] cps = new int[padded.length()];
			for (int k = 0; k < padded.length(); k++) {
				cps[k] = padded.charAt(k);
			}
			assertEquals(types[i], tbl.classify(cps, 1, 1 + w.length()));
			assertEquals(types[i], tbl.classify(CharStreams.fromString(padded), 1, 1 + w.length()));
		}

		// Miss cases: empty, non-ASCII first, <64 miss ('!'), >=64 miss ('z'), len >= 64, len mask miss,
		// same-len hash miss ("az"), prefix-of-keyword ("if" vs "ifdef"!), and non-ASCII inner char ("a\u00e9")
		char[] c65 = new char[65]; Arrays.fill(c65, 'a');
		String[] misses = { "", "\u00e9", "!", "z", "abc", "az", "if", "a\u00e9", "$x", new String(c65) };
		for (String m : misses) {
			assertEquals("String miss: " + m, 99, tbl.classify(m, 0, m.length()));
			byte[] mb = m.getBytes(StandardCharsets.ISO_8859_1);
			assertEquals("byte[] miss: " + m, 99, tbl.classify(mb, 0, mb.length));
			assertEquals("char[] miss: " + m, 99, tbl.classify(m.toCharArray(), 0, m.length()));
			int[] mi = new int[m.length()];
			for (int k = 0; k < m.length(); k++) {
				mi[k] = m.charAt(k);
			}
			assertEquals("int[] miss: " + m, 99, tbl.classify(mi, 0, mi.length));
			assertEquals("CharStream miss: " + m, 99, tbl.classify(CharStreams.fromString(m), 0, m.length()));
		}
		// Negative int code point in int[] classify
		assertEquals(99, tbl.classify(new int[] { -1, 'b' }, 0, 2));
		// Parser ATN returns null
		ATN parserAtn = ATNTestHelpers.buildParserAB();
		assertNull(LexerKeywordTable.get(parserAtn, 0));
		assertNull(LexerKeywordTable.getForModeStart(parserAtn.states.get(0)));
		assertNull(LexerKeywordTable.getForModeStart(parserAtn, 0, parserAtn.states.get(0)));

		// Empty mode list on lexer ATN
		ATN emptyLex = new ATN(ATNType.LEXER, 1);
		BasicState orphan = new BasicState();
		emptyLex.addState(orphan);
		assertNull(LexerKeywordTable.getForModeStart(orphan));
		assertNull(LexerKeywordTable.getForModeStart(new BasicState())); // atn == null
	}

	@Test
	public void testAnalyzerAndRuleSimDefensiveEdgesAndCaps() {
		// 1. Missing rule arrays / <2 alts / null modeStart / empty states
		ATN bare = new ATN(ATNType.LEXER, 1);
		assertNull(LexerKeywordAnalyzer.analyze(bare, 0, 1));
		bare.ruleToTokenType = new int[2];
		bare.ruleToStartState = new RuleStartState[2];
		bare.ruleToStopState = new RuleStopState[2];
		TokensStartState m0 = add(bare, new TokensStartState(), -1);
		bare.defineMode("DEFAULT_MODE", m0);
		assertNull(LexerKeywordAnalyzer.analyze(bare, 0, 1)); // < 2 transitions

		// 2. Non-epsilon / non-RuleStartState / optimized mismatch / precedence / out-of-order ruleIndex
		ATN badStart = new ATN(ATNType.LEXER, 4);
		badStart.ruleToTokenType = new int[] { 1, 2 };
		badStart.ruleToStartState = new RuleStartState[2];
		badStart.ruleToStopState = new RuleStopState[2];
		TokensStartState bm0 = add(badStart, new TokensStartState(), -1);
		badStart.defineMode("DEFAULT_MODE", bm0);
		RuleStartState r0 = initRule(badStart, 0, 1);
		RuleStartState r1 = initRule(badStart, 1, 2);
		bm0.addTransition(new AtomTransition(r0, 'a'));
		bm0.addTransition(new EpsilonTransition(r1));
		assertNull(LexerKeywordAnalyzer.analyze(badStart, 0, 1));

		// Optimized transition count mismatch on modeStart
		ATN optMis = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		optMis.modeToStartState.get(0).addOptimizedTransition(new EpsilonTransition(optMis.ruleToStartState[0]));
		assertNull(LexerKeywordAnalyzer.analyze(optMis, 0, 1));
		// Optimized transition target mismatch on modeStart
		ATN optMis2 = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		optMis2.modeToStartState.get(0).addOptimizedTransition(new EpsilonTransition(optMis2.ruleToStartState[1]));
		optMis2.modeToStartState.get(0).addOptimizedTransition(new EpsilonTransition(optMis2.ruleToStartState[0]));
		assertNull(LexerKeywordAnalyzer.analyze(optMis2, 0, 1));

		// Precedence rule start state / non-unique id token type / out-of-order ruleIndex
		ATN precAtn = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		precAtn.ruleToStartState[0].isPrecedenceRule = true;
		assertNull(LexerKeywordAnalyzer.analyze(precAtn, 0, 1));

		ATN dupTok = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		dupTok.ruleToTokenType[0] = 2; // same token type as ID (2)
		assertNull(LexerKeywordAnalyzer.analyze(dupTok, 0, 1));

		// 3. Keyword rule edge cases: cyclic keyword, empty-string keyword, dead-end state, >32 literals
		ATN cycKw = new ATN(ATNType.LEXER, 5);
		cycKw.ruleToTokenType = new int[2];
		cycKw.ruleToStartState = new RuleStartState[2];
		cycKw.ruleToStopState = new RuleStopState[2];
		TokensStartState cm0 = add(cycKw, new TokensStartState(), -1);
		cycKw.defineMode("DEFAULT_MODE", cm0);
		RuleStartState kCyc = initRule(cycKw, 0, 1);
		BasicState cLoop = add(cycKw, new BasicState(), 0);
		kCyc.addTransition(new AtomTransition(cLoop, 'a'));
		cLoop.addTransition(new EpsilonTransition(kCyc)); // cycle!
		cLoop.addTransition(new EpsilonTransition(kCyc.stopState));
		cm0.addTransition(new EpsilonTransition(kCyc));
		addPlusSetRule(cycKw, cm0, 1, 2, IntervalSet.of('a', 'z'), -1);
		assertNull(LexerKeywordAnalyzer.analyze(cycKw, 0, 1));

		// Empty-string keyword + dead-end state + >32 literals in one rule
		ATN emptyKw = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		emptyKw.ruleToStartState[0].addTransition(new EpsilonTransition(emptyKw.ruleToStopState[0]));
		assertNull(LexerKeywordAnalyzer.analyze(emptyKw, 0, 1));

		ATN deadKw = new ATN(ATNType.LEXER, 5);
		deadKw.ruleToTokenType = new int[2];
		deadKw.ruleToStartState = new RuleStartState[2];
		deadKw.ruleToStopState = new RuleStopState[2];
		TokensStartState dm0 = add(deadKw, new TokensStartState(), -1);
		deadKw.defineMode("DEFAULT_MODE", dm0);
		RuleStartState kDead = initRule(deadKw, 0, 1);
		BasicState dead = add(deadKw, new BasicState(), 0); // 0 transitions!
		kDead.addTransition(new AtomTransition(dead, 'a'));
		dm0.addTransition(new EpsilonTransition(kDead));
		addPlusSetRule(deadKw, dm0, 1, 2, IntervalSet.of('a', 'z'), -1);
		assertNull(LexerKeywordAnalyzer.analyze(deadKw, 0, 1));

		ATN manyLits = new ATN(ATNType.LEXER, 5);
		manyLits.ruleToTokenType = new int[2];
		manyLits.ruleToStartState = new RuleStartState[2];
		manyLits.ruleToStopState = new RuleStopState[2];
		TokensStartState mm0 = add(manyLits, new TokensStartState(), -1);
		manyLits.defineMode("DEFAULT_MODE", mm0);
		String[] lits33 = new String[33];
		for (int i = 0; i < 33; i++) {
			lits33[i] = "k" + (char) ('a' + (i / 26)) + (char) ('a' + (i % 26));
		}
		addLiteralRule(manyLits, mm0, 0, 1, lits33);
		addPlusSetRule(manyLits, mm0, 1, 2, IntervalSet.of('a', 'z'), -1);
		assertNull(LexerKeywordAnalyzer.analyze(manyLits, 0, 1));

		// 4. Multiple eligible identifier rules I -> analyzer picks the stronger candidate + shared fragment called twice
		//    (covers PhaseQueue growth > 64 states, handleFragmentCall vis0/vis1 propagation, and bestRules/bestChars tiebreak)
		ATN twoId = new ATN(ATNType.LEXER, 12);
		twoId.ruleToTokenType = new int[6];
		twoId.ruleToStartState = new RuleStartState[6];
		twoId.ruleToStopState = new RuleStopState[6];
		TokensStartState tm0 = add(twoId, new TokensStartState(), -1);
		twoId.defineMode("DEFAULT_MODE", tm0);
		addLiteralRule(twoId, tm0, 0, 1, "ab");
		addLiteralRule(twoId, tm0, 1, 2, "xy");
		addLiteralRule(twoId, tm0, 2, 3, "xz");
		// ID1 matches [a-b]+ (only 1 keyword 'ab')
		addPlusSetRule(twoId, tm0, 3, 4, IntervalSet.of('a', 'b'), -1);
		// Fragment F: [a-z] plus a long epsilon chain >70 states so PhaseQueue resizes past 64!
		RuleStartState frag = initRule(twoId, 5, 0);
		ATNState cur = frag;
		for (int i = 0; i < 70; i++) {
			BasicState next = add(twoId, new BasicState(), 5);
			cur.addTransition(new EpsilonTransition(next));
			cur = next;
		}
		BasicState afterF = add(twoId, new BasicState(), 5);
		cur.addTransition(new RangeTransition(afterF, 'x', 'z'));
		afterF.addTransition(new EpsilonTransition(frag.stopState));
		// ID2 calls fragment F twice (F F -> matches 2-char [x-z][x-z], covering vis1 re-entry on same fragment!)
		RuleStartState id2 = initRule(twoId, 4, 5);
		BasicState mid2 = add(twoId, new BasicState(), 4);
		id2.addTransition(new RuleTransition(frag, 5, 0, mid2));
		mid2.addTransition(new RuleTransition(frag, 5, 0, id2.stopState));
		tm0.addTransition(new EpsilonTransition(id2));
		twoId.clearDFA();
		LexerKeywordTable best = LexerKeywordAnalyzer.analyze(twoId, 0, 1);
		assertNotNull(best);
		assertEquals("Analyzer must select ID2 (type 5) factoring 2 keywords over ID1 (1 keyword)", 5, best.getIdentifierType());
		assertEquals(2, best.getKeywordCount());

		// 5. Recursive fragment rule in R > I hitting MAX_RULE_CALL_DEPTH (16) -> conservatively treated as prefix!
		ATN recFrag = new ATN(ATNType.LEXER, 8);
		recFrag.ruleToTokenType = new int[4];
		recFrag.ruleToStartState = new RuleStartState[4];
		recFrag.ruleToStopState = new RuleStopState[4];
		TokensStartState rm0 = add(recFrag, new TokensStartState(), -1);
		recFrag.defineMode("DEFAULT_MODE", rm0);
		addLiteralRule(recFrag, rm0, 0, 1, "if");
		addPlusSetRule(recFrag, rm0, 1, 2, IntervalSet.of('a', 'z'), -1);
		RuleStartState rf = initRule(recFrag, 3, 0);
		BasicState rMid = add(recFrag, new BasicState(), 3);
		rf.addTransition(new RuleTransition(rf, 3, 0, rMid)); // left-recursive fragment -> hits depth cap!
		rMid.addTransition(new AtomTransition(rf.stopState, 'x'));
		RuleStartState rAfter = initRule(recFrag, 2, 3);
		rAfter.addTransition(new RuleTransition(rf, 3, 0, rAfter.stopState));
		rm0.addTransition(new EpsilonTransition(rAfter));
		recFrag.clearDFA();
		assertNull("Recursive fragment hitting depth cap must conservatively exclude 'if'", LexerKeywordAnalyzer.analyze(recFrag, 0, 1));

		// 6. R > I calling a normal fragment F_DASH : '-' [a-z]+ (exercises RULE_STOP pop in epsilonClose!)
		ATN fragDash = new ATN(ATNType.LEXER, 8);
		fragDash.ruleToTokenType = new int[4];
		fragDash.ruleToStartState = new RuleStartState[4];
		fragDash.ruleToStopState = new RuleStopState[4];
		TokensStartState fdm0 = add(fragDash, new TokensStartState(), -1);
		fragDash.defineMode("DEFAULT_MODE", fdm0);
		addLiteralRule(fragDash, fdm0, 0, 1, "if");
		addPlusSetRule(fragDash, fdm0, 1, 2, IntervalSet.of('a', 'z'), -1);
		RuleStartState fIf = initRule(fragDash, 3, 0);
		BasicState f1 = add(fragDash, new BasicState(), 3);
		BasicState f2 = add(fragDash, new BasicState(), 3);
		fIf.addTransition(new AtomTransition(f1, 'i'));
		f1.addTransition(new AtomTransition(f2, 'f'));
		f2.addTransition(new EpsilonTransition(fIf.stopState));
		RuleStartState rFrag = initRule(fragDash, 2, 3);
		BasicState afterCall = add(fragDash, new BasicState(), 2);
		rFrag.addTransition(new RuleTransition(fIf, 3, 0, afterCall));
		afterCall.addTransition(new AtomTransition(rFrag.stopState, '-'));
		fdm0.addTransition(new EpsilonTransition(rFrag));
		fragDash.clearDFA();
		assertNull("Fragment-returning R>I with '-' continuation must exclude 'if'", LexerKeywordAnalyzer.analyze(fragDash, 0, 1));
	}

	@Test
	public void testSameSignatureCollisionsNonAsciiInnerLargeAndEmptyTables() {
		// Same-sig (len=4, first='a', mid='d', last='e') collision chain: "abde" vs "acde",
		// plus non-ASCII mid ("a\u00e9de" -> mid='d' ok, index 1='\u00e9'!), non-ASCII mid ("ab\u00e9e"),
		// non-ASCII last ("abd\u00e9"), len<=3 exact bijection ("x", "if", "for"), and inner mismatch ("axde").
		String[] lits = { "x", "if", "for", "abde", "acde", "return" };
		int[] types = { 1, 2, 3, 4, 5, 6 };
		LexerKeywordTable tbl = new LexerKeywordTable(99, lits, types, new long[1]);

		for (int i = 0; i < lits.length; i++) {
			String w = lits[i];
			assertAllOverloads(tbl, w, types[i]);
		}
		String[] misses = {
			"axde", "abxe", "retxrn", "a\u00e9de", "ab\u00e9e", "abd\u00e9",
			"i\u00e9", "f\u00e9r", "fo\u00e9", "re\u00e9urn", "retu\u00e9n", "retur\u00e9"
		};
		for (String m : misses) {
			assertAllOverloads(tbl, m, 99);
		}
		// Negative int[] inner/mid/last values must cleanly return identifierType
		assertEquals(99, tbl.classify(new int[] { 'a', 'b', -1, 'e' }, 0, 4));
		assertEquals(99, tbl.classify(new int[] { 'a', 'b', 'd', -1 }, 0, 4));
		assertEquals(99, tbl.classify(new int[] { 'a', -1, 'd', 'e' }, 0, 4));

		// Empty table
		LexerKeywordTable empty = new LexerKeywordTable(77, new String[0], new int[0], new long[0]);
		assertEquals(77, empty.classify("if", 0, 2));
		assertEquals(77, empty.classify(new byte[] { 'i', 'f' }, 0, 2));

		// Large > 512 keyword table exercises 2x capacity sizing branch
		int nLarge = 520;
		String[] bigLits = new String[nLarge];
		int[] bigTypes = new int[nLarge];
		for (int i = 0; i < nLarge; i++) {
			bigLits[i] = String.format("kw%03d", i);
			bigTypes[i] = i + 1;
		}
		LexerKeywordTable big = new LexerKeywordTable(999, bigLits, bigTypes, new long[1]);
		assertEquals(1, big.classify("kw000", 0, 5));
		assertEquals(520, big.classify("kw519", 0, 5));
		assertEquals(999, big.classify("kw999", 0, 5));

		// DFAState FLAG_KEYWORD_CHECK flag pre-publication + reset on setAcceptState
		ATN lexAtn = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		DFA dfa = lexAtn.modeToDFA[0];
		DFAState st = new DFAState(dfa, new ATNConfigSet());
		assertFalse(st.isKeywordCheckAccept());
		st.markStaticAcyclic();
		st.setAcceptState(new AcceptStateInfo(2, null));
		st.markKeywordCheckAccept();
		assertTrue(st.isKeywordCheckAccept());
		assertTrue(st.isStaticAcyclic());
		// Replacing accept state clears FLAG_KEYWORD_CHECK while preserving FLAG_STATIC_ACYCLIC
		st.setAcceptState(new AcceptStateInfo(3, null));
		assertFalse(st.isKeywordCheckAccept());
		assertTrue(st.isStaticAcyclic());
		// Clearing accept state also clears FLAG_KEYWORD_CHECK
		st.markKeywordCheckAccept();
		assertTrue(st.isKeywordCheckAccept());
		st.setAcceptState(null);
		assertFalse(st.isKeywordCheckAccept());
		assertTrue(st.isStaticAcyclic());

		// Direct helper coverage: markIfKeywordAccept + classifyStream on ineligible mode
		LexerKeywordTable.markIfKeywordAccept(lexAtn, 0, st, 2);
		assertFalse(st.isKeywordCheckAccept());
		assertEquals(42, LexerKeywordTable.classifyStream(lexAtn, 0, CharStreams.fromString("if"), 0, 2, 42));
	}

	private static void assertAllOverloads(LexerKeywordTable tbl, String s, int expected) {
		assertEquals("String: " + s, expected, tbl.classify(s, 0, s.length()));
		byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
		assertEquals("byte[]: " + s, expected, tbl.classify(b, 0, b.length));
		assertEquals("char[]: " + s, expected, tbl.classify(s.toCharArray(), 0, s.length()));
		int[] cps = new int[s.length()];
		for (int k = 0; k < s.length(); k++) {
			cps[k] = s.charAt(k);
		}
		assertEquals("int[]: " + s, expected, tbl.classify(cps, 0, cps.length));
		assertEquals("CharStream: " + s, expected, tbl.classify(CharStreams.fromString(s), 0, s.length()));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void keywordAnalyzerAndRuleSimExhaustiveEdgeBranches() throws Exception {
		// 1. LexerKeywordAnalyzer.analyze defensive guards (L65, L74, L112, L127)
		ATN lex = buildTwoRuleAtn("if", false, false, false, false, false, false, -1);
		assertNull(LexerKeywordAnalyzer.analyze(lex, -1, 1));
		assertNull(LexerKeywordAnalyzer.analyze(lex, 99, 1));
		RuleStartState[] savedStarts = lex.ruleToStartState;
		RuleStopState[] savedStops = lex.ruleToStopState;
		lex.ruleToStartState = null;
		assertNull(LexerKeywordAnalyzer.analyze(lex, 0, 1));
		lex.ruleToStartState = savedStarts;
		lex.ruleToStopState = null;
		assertNull(LexerKeywordAnalyzer.analyze(lex, 0, 1));
		lex.ruleToStopState = savedStops;
		TokensStartState origMode = lex.modeToStartState.get(0);
		lex.modeToStartState.set(0, null);
		assertNull(LexerKeywordAnalyzer.analyze(lex, 0, 1));
		lex.modeToStartState.set(0, origMode);

		// Two candidate ID rules tying on surviving keyword count -> tie-break on chars (L127)
		ATN tieAtn = new ATN(ATNType.LEXER, 255);
		TokensStartState tm = new TokensStartState(); add(tieAtn, tm, -1);
		tieAtn.modeToStartState.add(tm);
		tieAtn.ruleToStartState = new RuleStartState[5];
		tieAtn.ruleToStopState = new RuleStopState[5];
		tieAtn.ruleToTokenType = new int[5];
		addLiteralRule(tieAtn, tm, 0, 1, "ab");
		addPlusSetRule(tieAtn, tm, 1, 2, IntervalSet.of('a', 'b'), -1);
		addLiteralRule(tieAtn, tm, 2, 3, "xyzxyz");
		addPlusSetRule(tieAtn, tm, 3, 4, IntervalSet.of('x', 'z'), -1);
		addPlusSetRule(tieAtn, tm, 4, 50000, IntervalSet.of('A', 'Z'), -1); // > MAX_COMPACT_TYPE (L112)
		RuleStartState rKw1 = tieAtn.ruleToStartState[0];
		RuleStartState rKw2 = tieAtn.ruleToStartState[2];
		RuleStartState rId2 = tieAtn.ruleToStartState[3];
		tieAtn.clearDFA();
		for (ATNState s : tieAtn.states) {
			if (s != null) {
				for (int i = 0; i < s.getNumberOfTransitions(); i++) s.addOptimizedTransition(s.transition(i));
				s.freezeOptimizedTransitions();
			}
		}
		assertNotNull(LexerKeywordAnalyzer.analyze(tieAtn, 0, 1));

		// 2. LexerKeywordAnalyzer.selectContainedKeywords L272-273 (altStarts[k].ruleIndex >= rsI.ruleIndex)
		Class<?>[] sckSig = new Class<?>[] { ATN.class, RuleStartState[].class, String[][].class, int.class, int.class };
		RuleStartState[] outOfOrder = new RuleStartState[] { rId2, rKw1 }; // ruleIndex 3 >= 0!
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "selectContainedKeywords", sckSig,
			tieAtn, outOfOrder, new String[][] { { "ab" }, null }, 1, tieAtn.states.size()));

		// 3. LexerKeywordAnalyzer.collectModeRuleStarts (L150, L156, L161) & extractDfs (L194, L215, L219, L234)
		Class<?>[] cmrsSig = new Class<?>[] { ATN.class, TokensStartState.class, int.class };
		TokensStartState badMs = new TokensStartState();
		badMs.transitions.add(null); // rawTr == null (L150)
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		badMs.transitions.set(0, new AtomTransition(rKw1, 'a')); // rawTr != EPSILON (L150)
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		badMs.transitions.set(0, new EpsilonTransition(rKw1));
		badMs.optimizedTransitions = new java.util.ArrayList<Transition>();
		badMs.optimizedTransitions.add(null); // optTr == null (L156)
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		badMs.optimizedTransitions.set(0, new EpsilonTransition(rKw2)); // optTr.target != rawTr.target (L156)
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		badMs.optimizedTransitions.set(0, new EpsilonTransition(rKw1));
		rKw1.isPrecedenceRule = true; // L161
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		rKw1.isPrecedenceRule = false;
		RuleStopState savedRkwStop = rKw1.stopState;
		rKw1.stopState = null; // L161
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "collectModeRuleStarts", cmrsSig, tieAtn, badMs, 1));
		rKw1.stopState = savedRkwStop;

		// extractDfs: bad sn, wrong state slot, wrong stopState, depth == 0, tr == null, tr.target == null
		Class<?>[] edfsSig = new Class<?>[] {
			ATN.class, ATNState.class, RuleStopState.class, int.class,
			boolean[].class, char[].class, int.class, java.util.List.class, int[].class
		};
		int nSt = tieAtn.states.size();
		BasicState unreg = new BasicState(); unreg.stateNumber = 0; // atn.states.get(0) != unreg (L215)
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, unreg, rKw1.stopState, nSt, new boolean[nSt], new char[32], 0, new java.util.ArrayList<String>(), new int[1]));
		BasicState oobSt = new BasicState(); oobSt.stateNumber = nSt + 5; // sn >= nStates (L215)
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, oobSt, rKw1.stopState, nSt, new boolean[nSt], new char[32], 0, new java.util.ArrayList<String>(), new int[1]));
		// st == rKw2.stopState != rKw1.stopState (L219) and depth == 0 at stopState (L219)
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, rKw2.stopState, rKw1.stopState, nSt, new boolean[nSt], new char[32], 1, new java.util.ArrayList<String>(), new int[1]));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, rKw1.stopState, rKw1.stopState, nSt, new boolean[nSt], new char[32], 0, new java.util.ArrayList<String>(), new int[1]));
		// tr == null & tr.target == null (L234)
		BasicState nullTrSt = new BasicState(); add(tieAtn, nullTrSt, 0);
		nullTrSt.optimizedTransitions = new java.util.ArrayList<Transition>();
		nullTrSt.optimizedTransitions.add(null);
		int nSt2 = tieAtn.states.size();
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, nullTrSt, rKw1.stopState, nSt2, new boolean[nSt2], new char[32], 0, new java.util.ArrayList<String>(), new int[1]));
		EpsilonTransition ntEps = new EpsilonTransition(rKw1.stopState);
		ReflectTestSupport.setField(ntEps, "target", null);
		nullTrSt.optimizedTransitions.set(0, ntEps);
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", edfsSig,
			tieAtn, nullTrSt, rKw1.stopState, nSt2, new boolean[nSt2], new char[32], 0, new java.util.ArrayList<String>(), new int[1]));

		// 4. LexerKeywordRuleSim L160-161 (enqueueFollows out-of-range), L311/L314-315/L317 (epsilonClose EMPTY_FULL_STATE_KEY & bad retSn),
		//    L60, L116, L227, L251, L291!
		Class<?> pqCls = Class.forName("org.antlr.v4.runtime.atn.LexerKeywordRuleSim$PhaseQueue");
		Object pq = ReflectTestSupport.newInstance(pqCls, new Class<?>[] { int.class }, 8);
		BasicState negF = new BasicState(); negF.stateNumber = -1;
		BasicState hiF = new BasicState(); hiF.stateNumber = 99;
		Class<?>[] efSig = new Class<?>[] { pqCls, java.util.List.class, int.class, int.class };
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordRuleSim.class, "enqueueFollows", efSig,
			pq, java.util.Collections.singletonList(negF), 0, 8));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordRuleSim.class, "enqueueFollows", efSig,
			pq, java.util.Collections.singletonList(hiF), 0, 8));

		// epsilonClose with EMPTY_FULL_STATE_KEY in ArrayPredictionContext (L314-315), depth == 0 (L311), and bad retSn (L317)
		Class<?> scCls = Class.forName("org.antlr.v4.runtime.atn.LexerKeywordRuleSim$SimConfig");
		Class<?>[] scCtor = new Class<?>[] { ATNState.class, PredictionContext.class, int.class };
		ArrayPredictionContext mixedCtx = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { rKw1.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		java.util.List<Object> wl1 = new java.util.ArrayList<Object>();
		wl1.add(ReflectTestSupport.newInstance(scCls, scCtor, rKw1.stopState, mixedCtx, 0));
		assertNotNull(ReflectTestSupport.invokeStatic(LexerKeywordRuleSim.class, "epsilonClose",
			new Class<?>[] { ATN.class, java.util.List.class, int.class }, tieAtn, wl1, tieAtn.states.size()));

		java.util.List<Object> wlBad = new java.util.ArrayList<Object>();
		wlBad.add(ReflectTestSupport.newInstance(scCls, scCtor, rKw1.stopState,
			new SingletonPredictionContext(PredictionContext.EMPTY_FULL, -2), 1));
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordRuleSim.class, "epsilonClose",
			new Class<?>[] { ATN.class, java.util.List.class, int.class }, tieAtn, wlBad, tieAtn.states.size()));

		java.util.List<Object> wlOob = new java.util.ArrayList<Object>();
		wlOob.add(ReflectTestSupport.newInstance(scCls, scCtor, rKw1.stopState,
			new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 9999), 1));
		assertNull(ReflectTestSupport.invokeStatic(LexerKeywordRuleSim.class, "epsilonClose",
			new Class<?>[] { ATN.class, java.util.List.class, int.class }, tieAtn, wlOob, tieAtn.states.size()));

		// verifyAsciiIdentifierRule: stopSn >= nStates / single-char rule (!canMatchLen2 -> L116) / bad state slot (L60)
		ATN singleCharAtn = new ATN(ATNType.LEXER, 128);
		singleCharAtn.ruleToStartState = new RuleStartState[2];
		singleCharAtn.ruleToStopState = new RuleStopState[2];
		singleCharAtn.ruleToTokenType = new int[2];
		RuleStartState scRule = initRule(singleCharAtn, 0, 1);
		scRule.addTransition(new AtomTransition(scRule.stopState, 'a'));
		for (ATNState s : singleCharAtn.states) {
			if (s != null) {
				for (int i = 0; i < s.getNumberOfTransitions(); i++) s.addOptimizedTransition(s.transition(i));
				s.freezeOptimizedTransitions();
			}
		}
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(singleCharAtn, scRule, singleCharAtn.states.size())); // !canMatchLen2
		// null state slot & mismatched stateNumber (L60)
		singleCharAtn.states.set(scRule.stateNumber, null);
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(singleCharAtn, scRule, singleCharAtn.states.size()));
		singleCharAtn.states.set(scRule.stateNumber, scRule);
		scRule.stateNumber = 999;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(singleCharAtn, scRule, singleCharAtn.states.size()));
		scRule.stateNumber = 0;

		// isStrictPrefixOfRule & stepAndClose with null transition / null target (L251, L291)
		BasicState nullTrSim = new BasicState(); add(singleCharAtn, nullTrSim, 0);
		nullTrSim.optimizedTransitions = new java.util.ArrayList<Transition>();
		nullTrSim.optimizedTransitions.add(null);
		AtomTransition nullTgtAtom = new AtomTransition(scRule.stopState, 'a');
		ReflectTestSupport.setField(nullTgtAtom, "target", null);
		nullTrSim.optimizedTransitions.add(nullTgtAtom);
		RuleStartState rNullSim = initRule(singleCharAtn, 1, 2);
		rNullSim.optimizedTransitions = new java.util.ArrayList<Transition>();
		rNullSim.optimizedTransitions.add(new EpsilonTransition(nullTrSim));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(singleCharAtn, rNullSim, "", singleCharAtn.states.size()));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(singleCharAtn, rNullSim, "a", singleCharAtn.states.size()));
	}
}
