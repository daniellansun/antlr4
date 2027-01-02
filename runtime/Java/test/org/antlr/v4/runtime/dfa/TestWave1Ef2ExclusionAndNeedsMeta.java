/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenFactory;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * White-box unit tests for Wave 1C ({@code EF2}): 1–4-stop exclusion self-loop
 * tagging, {@link FlatLexerExclusionScanner} String &amp; {@code byte[]} fast
 * paths, DFA-level BMP {@code nonAsciiSelfLoops} proof, Hopcroft bit-28
 * non-merging, eager-line shared-table safety, and {@code NEEDS_META_BIT}.
 */
public class TestWave1Ef2ExclusionAndNeedsMeta {

	private static long packDesc(int count, boolean nonAscii, boolean stopsCrlf, int a, int b, int c, int d) {
		if (count < 2) { b = a; }
		if (count < 3) { c = a; }
		if (count < 4) { d = a; }
		return count
			| (nonAscii ? FlatLexerExclusionScanner.DESC_NON_ASCII : 0L)
			| (stopsCrlf ? FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF : 0L)
			| (((long) a) << 8)
			| (((long) b) << 16)
			| (((long) c) << 24)
			| (((long) d) << 32);
	}

	private static CharStream bytesStream(String s) {
		return org.antlr.v4.runtime.CodePointCharStream.fromBuffer(
			org.antlr.v4.runtime.CodePointBuffer.withBytes(
				java.nio.ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1))));
	}

	@Test
	public void testReconstructHiAndDirectExclusionScanners() {
		// 1..4 stops covering both < 64 and >= 64 stop bytes
		long d1 = packDesc(1, true, false, '*', 0, 0, 0);
		assertEquals(~0L, FlatLexerExclusionScanner.reconstructHi(d1));
		long d2 = packDesc(2, false, false, '"', '\\', 0, 0);
		assertEquals(~(1L << ('\\' - 64)), FlatLexerExclusionScanner.reconstructHi(d2));
		long d3 = packDesc(3, true, true, '\n', '\r', 'z', 0);
		assertEquals(~(1L << ('z' - 64)), FlatLexerExclusionScanner.reconstructHi(d3));
		long d4 = packDesc(4, true, true, '\n', '\r', '\\', '~');
		assertEquals(~((1L << ('\\' - 64)) | (1L << ('~' - 64))), FlatLexerExclusionScanner.reconstructHi(d4));

		// 1-stop String scanner: short (< 8 chars), long (>= 8 chars) with non-ASCII, and EOF clamp
		String shortStr = "abc*def";
		long rShort = FlatLexerExclusionScanner.scanString(shortStr, shortStr.length(), 0, d1, true);
		assertEquals(3, (int) rShort);
		assertEquals('*', (int) (rShort >>> 32));

		String longStr = "0123456789\u4E2D\u6587abcdef*end";
		long rLong = FlatLexerExclusionScanner.scanString(longStr, longStr.length(), 0, d1, true);
		assertEquals(longStr.indexOf('*'), (int) rLong);
		assertEquals('*', (int) (rLong >>> 32));

		long rSubLimit = FlatLexerExclusionScanner.scanString(longStr, 14, 0, d1, true);
		assertEquals(14, (int) rSubLimit);
		assertEquals(-1, (int) (rSubLimit >>> 32));

		// Eager-line mode (!lineFree) on d1 stops at '\n' instead of scanning past it
		String nlStr = "abc\ndef*";
		long rEagerNl = FlatLexerExclusionScanner.scanString(nlStr, nlStr.length(), 0, d1, false);
		assertEquals(3, (int) rEagerNl);
		assertEquals('\n', (int) (rEagerNl >>> 32));

		// 2-stop with nonAsciiSelfLoops == false MUST stop at BMP non-ASCII char!
		String nonAsciiStop = "0123456789\u00E9\"tail";
		long rBail = FlatLexerExclusionScanner.scanString(nonAsciiStop, nonAsciiStop.length(), 0, d2, true);
		assertEquals(10, (int) rBail);
		assertEquals('\u00E9', (int) (rBail >>> 32));

		// 3-stop & 4-stop String and byte[] scanners
		String s3 = "0123456789abcdz!";
		long r3 = FlatLexerExclusionScanner.scanString(s3, s3.length(), 0, d3, false);
		assertEquals(14, (int) r3);
		assertEquals('z', (int) (r3 >>> 32));

		byte[] b4 = "0123456789abcdef~tail".getBytes(StandardCharsets.ISO_8859_1);
		long rb4 = FlatLexerExclusionScanner.scanBytes(b4, b4.length, 0, d4, false);
		assertEquals(16, (int) rb4);
		assertEquals('~', (int) (rb4 >>> 32));

		byte[] bNonAscii = new byte[] { 'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i', (byte) 0xE9, '"' };
		long rbBail = FlatLexerExclusionScanner.scanBytes(bNonAscii, bNonAscii.length, 0, d2, true);
		assertEquals(9, (int) rbBail);
		assertEquals(0xE9, (int) (rbBail >>> 32));
		long rbPass = FlatLexerExclusionScanner.scanBytes(bNonAscii, bNonAscii.length, 0,
			packDesc(1, true, false, '"', 0, 0, 0), true);
		assertEquals(10, (int) rbPass);
		assertEquals('"', (int) (rbPass >>> 32));
	}

	@Test
	public void testExclusionTaggingBmpNonAsciiProofEagerLineAndHopcroftBit28() {
		ATN atnBmp = buildCommentStringAtn(true);
		StringBuilder sample = new StringBuilder();
		sample.append("/* short */ /* long block comment with 16+ chars and unicode \u4E2D\u6587 \u00E9\nnext line */ ");
		sample.append("// line comment with unicode \u4E2D\u6587 and length > 16\n");
		sample.append("\"quoted string with escape \\\" and unicode \u4E2D\u6587 inside\" ");
		sample.append("'single quoted string longer than eight chars \u00E9' ");
		sample.append("ident123 ");
		String input = sample.toString();

		Lexer prime = newDirectLexer(atnBmp, CharStreams.fromString(input));
		while (prime.nextToken().getType() != Token.EOF) {
			// populate DFA
		}
		DFA dfa = atnBmp.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl);

		int taggedCount = 0;
		int bmpTrueCount = 0;
		int crlfStopCount = 0;
		int nNt = tbl.selfMasks.length / 3;
		for (int s = 1; s < nNt; s++) {
			if ((tbl.selfMasks[s << 1] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L) {
				taggedCount++;
				long desc = FlatLexerExclusionScanner.descriptorOf(tbl.selfMasks, s);
				assertEquals("Intact hi bitmap must match reconstructHi(desc)",
					FlatLexerExclusionScanner.reconstructHi(desc), tbl.selfMasks[(s << 1) | 1]);
				if ((desc & FlatLexerExclusionScanner.DESC_NON_ASCII) != 0L) {
					bmpTrueCount++;
				}
				if ((desc & FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF) != 0L) {
					crlfStopCount++;
				}
			}
		}
		assertTrue("Expected >= 3 exclusion-tagged states", taggedCount >= 3);
		assertTrue("Expected >= 3 BMP nonAsciiSelfLoops-proven states", bmpTrueCount >= 3);
		assertTrue("Expected >= 2 CRLF-stopping exclusion states (// and \")", crlfStopCount >= 2);

		// Publish shared table and test BOTH line-free and eager-line modes on String and byte[]
		dfa.buildAndPublishFlatLexer(dfa.s0.get());
		Lexer refLex = newDirectLexer(atnBmp, CharStreams.fromString(input));
		refLex.setTokenFactory(new CommonTokenFactory(true));
		List<Token> expected = collectAll(refLex);

		CommonTokenStream ctsLf = new CommonTokenStream(newDirectLexer(atnBmp, CharStreams.fromString(input)));
		ctsLf.fill();
		assertTokensEqual(expected, ctsLf.getTokens());

		Lexer eagerLex = newDirectLexer(atnBmp, CharStreams.fromString(input));
		eagerLex.setLine(1);
		CommonTokenStream ctsEager = new CommonTokenStream(eagerLex);
		ctsEager.fill();
		assertTokensEqual(expected, ctsEager.getTokens());

		// Also verify Latin-1 byte[] stream on shared table (line-free + eager-line)
		String latin1 = "/* short */ /* long comment \u00E9 \n line2 \r\n line3 */ // lc \u00E9 123456789\n\"str \u00E9 \\\" ok\" 'sq \u00E9 12345678' id ";
		Lexer refByte = newDirectLexer(atnBmp, bytesStream(latin1));
		refByte.setTokenFactory(new CommonTokenFactory(true));
		List<Token> expectedByte = collectAll(refByte);

		CommonTokenStream ctsByteLf = new CommonTokenStream(newDirectLexer(atnBmp, bytesStream(latin1)));
		ctsByteLf.fill();
		assertTokensEqual(expectedByte, ctsByteLf.getTokens());

		Lexer eagerByte = newDirectLexer(atnBmp, bytesStream(latin1));
		eagerByte.setLine(1);
		CommonTokenStream ctsByteEager = new CommonTokenStream(eagerByte);
		ctsByteEager.fill();
		assertTokensEqual(expectedByte, ctsByteEager.getTokens());

		// ASCII-only exclusion comment: nonAsciiSelfLoops MUST be false
		ATN asciiOnlyAtn = buildCommentStringAtn(false);
		Lexer primeAscii = newDirectLexer(asciiOnlyAtn, CharStreams.fromString("/*abcdef0123456789*/ id"));
		collectAll(primeAscii);
		DFA asciiDfa = asciiOnlyAtn.modeToDFA[0];
		FlatLexerTable asciiTbl = FlatLexerTableBuilder.build(asciiDfa, asciiDfa.s0.get(), asciiDfa.getClearEpoch(), 0);
		assertNotNull(asciiTbl);
		for (int s = 1, asciiNt = asciiTbl.selfMasks.length / 3; s < asciiNt; s++) {
			if ((asciiTbl.selfMasks[s << 1] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L) {
				assertEquals(0L, FlatLexerExclusionScanner.descriptorOf(asciiTbl.selfMasks, s)
					& FlatLexerExclusionScanner.DESC_NON_ASCII);
			}
		}
		for (DFAState st : asciiDfa.states.keySet()) {
			assertFalse(LexerMintermEdgeCache.isBmpNonAsciiSelfLoop(asciiDfa, st));
		}

		// Hopcroft bit-28 discriminator: identical ASCII states differing in nonAsciiSelfLoops MUST NOT merge
		// Add state 4 identical to state 3 so minimization fires (returns non-null Result) while keeping 2 != 3!
		short[] raw = new short[5 << 7];
		int[] meta = new int[5];
		int plain1 = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = plain1;
		meta[3] = plain1;
		meta[4] = plain1;
		raw[(1 << 7) | 'a'] = 2;
		raw[(1 << 7) | 'b'] = 3;
		raw[(1 << 7) | 'c'] = 4;
		raw[(2 << 7) | 'x'] = 2;
		raw[(3 << 7) | 'x'] = 3;
		raw[(4 << 7) | 'x'] = 4;
		boolean[] nonAscii = new boolean[] { false, false, true, false, false };
		FlatLexerHopcroftMinimizer.Result res = FlatLexerHopcroftMinimizer.minimize(raw, meta, 4, 4, nonAscii);
		assertNotNull("Expected states 3 and 4 to merge while state 2 stays distinct", res);
		assertEquals(3, res.numStates);
		assertNotNull(res.nonAsciiSelfLoops);
		assertTrue(res.nonAsciiSelfLoops[2] != res.nonAsciiSelfLoops[3]);
	}

	private static ATN buildCommentStringAtn(boolean bmpWildcard) {
		AtnBuilder b = AtnBuilder.lexer(6);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		b.lexerActions(LexerSkipAction.INSTANCE);

		// Rule 0: '/*' body* '*/'
		RuleStartState r0 = b.lexerRule(0, 1);
		eps(ts, r0);
		BasicState r0a = b.basic(0), r0b = b.basic(0), r0c = b.basic(0);
		atom(r0, r0a, '/');
		atom(r0a, r0b, '*');
		org.antlr.v4.runtime.atn.StarLoopEntryState r0star = b.starLoop(0);
		StarBlockStartState r0blk = (StarBlockStartState) r0star.transition(0).target;
		eps(r0b, r0star);
		if (bmpWildcard) {
			notSet(r0blk, r0blk.endState, IntervalSet.of('*'));
		}
		else {
			IntervalSet asciiNoStar = new IntervalSet();
			asciiNoStar.add(0, '*' - 1);
			asciiNoStar.add('*' + 1, 127);
			set(r0blk, r0blk.endState, asciiNoStar);
		}
		ATNState r0after = r0star.transition(1).target;
		atom(r0after, r0c, '*');
		atom(r0c, r0.stopState, '/');

		// Rule 1: '//' (~[\r\n])*
		RuleStartState r1 = b.lexerRule(1, 2);
		eps(ts, r1);
		BasicState r1a = b.basic(1), r1b = b.basic(1);
		atom(r1, r1a, '/');
		atom(r1a, r1b, '/');
		org.antlr.v4.runtime.atn.StarLoopEntryState r1star = b.starLoop(1);
		StarBlockStartState r1blk = (StarBlockStartState) r1star.transition(0).target;
		eps(r1b, r1star);
		IntervalSet crlf = new IntervalSet();
		crlf.add('\r');
		crlf.add('\n');
		if (bmpWildcard) {
			notSet(r1blk, r1blk.endState, crlf);
		}
		else {
			IntervalSet asciiNoCrlf = new IntervalSet();
			asciiNoCrlf.add(0, 9);
			asciiNoCrlf.add(11, 12);
			asciiNoCrlf.add(14, 127);
			set(r1blk, r1blk.endState, asciiNoCrlf);
		}
		eps(r1star.transition(1).target, r1.stopState);

		// Rule 2: '"' ('\\' ~[\r\n] | ~["\\\r\n])* '"'
		RuleStartState r2 = b.lexerRule(2, 3);
		eps(ts, r2);
		BasicState r2a = b.basic(2), r2esc = b.basic(2);
		atom(r2, r2a, '"');
		org.antlr.v4.runtime.atn.StarLoopEntryState r2star = b.starLoop(2);
		StarBlockStartState r2blk = (StarBlockStartState) r2star.transition(0).target;
		eps(r2a, r2star);
		BasicState r2alt1 = b.basic(2);
		eps(r2blk, r2alt1);
		if (bmpWildcard) {
			IntervalSet dqStop = new IntervalSet();
			dqStop.add('"');
			dqStop.add('\\');
			dqStop.add('\r');
			dqStop.add('\n');
			notSet(r2alt1, r2blk.endState, dqStop);
		}
		else {
			range(r2alt1, r2blk.endState, 'a', 'z');
		}
		BasicState r2alt2 = b.basic(2);
		eps(r2blk, r2alt2);
		atom(r2alt2, r2esc, '\\');
		range(r2esc, r2blk.endState, ' ', '~');
		atom(r2star.transition(1).target, r2.stopState, '"');

		// Rule 3: '\'' (~'\'')* '\''
		RuleStartState r3 = b.lexerRule(3, 4);
		eps(ts, r3);
		BasicState r3a = b.basic(3);
		atom(r3, r3a, '\'');
		org.antlr.v4.runtime.atn.StarLoopEntryState r3star = b.starLoop(3);
		StarBlockStartState r3blk = (StarBlockStartState) r3star.transition(0).target;
		eps(r3a, r3star);
		if (bmpWildcard) {
			notSet(r3blk, r3blk.endState, IntervalSet.of('\''));
		}
		else {
			range(r3blk, r3blk.endState, 'a', 'z');
		}
		atom(r3star.transition(1).target, r3.stopState, '\'');

		// Rule 4: [a-zA-Z0-9]+
		RuleStartState r4 = b.lexerRule(4, 5);
		eps(ts, r4);
		PlusBlockStartState r4p = b.plusLoop(4);
		eps(r4, r4p);
		IntervalSet idSet = new IntervalSet();
		idSet.add('a', 'z');
		idSet.add('A', 'Z');
		idSet.add('0', '9');
		set(r4p, r4p.endState, idSet);
		eps(r4p.loopBackState.transition(1).target, r4.stopState);

		// Rule 5: [ \t\r\n]+ -> skip
		RuleStartState r5 = b.lexerRule(5, 6);
		eps(ts, r5);
		PlusBlockStartState r5p = b.plusLoop(5);
		eps(r5, r5p);
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		wsSet.add('\r');
		wsSet.add('\n');
		set(r5p, r5p.endState, wsSet);
		BasicState r5act = b.basic(5);
		eps(r5p.loopBackState.transition(1).target, r5act);
		action(r5act, r5.stopState, 5, 0, false);

		return b.build();
	}

	private static Lexer newDirectLexer(final ATN atn, CharStream cs) {
		return new Lexer(cs) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Ef2.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> collectAll(Lexer lex) {
		List<Token> out = new ArrayList<Token>();
		for (Token t = lex.nextToken(); ; t = lex.nextToken()) {
			out.add(t);
			if (t.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	private static void assertTokensEqual(List<Token> expected, List<Token> actual) {
		assertEquals("token count", expected.size(), actual.size());
		for (int i = 0; i < expected.size(); i++) {
			Token e = expected.get(i);
			Token a = actual.get(i);
			assertEquals("type@" + i, e.getType(), a.getType());
			assertEquals("start@" + i, e.getStartIndex(), a.getStartIndex());
			assertEquals("stop@" + i, e.getStopIndex(), a.getStopIndex());
			assertEquals("line@" + i, e.getLine(), a.getLine());
			assertEquals("col@" + i, e.getCharPositionInLine(), a.getCharPositionInLine());
		}
	}

	@Test
	public void testExclusionScannerAndLineBreakWalkerRemainingBranches() {
		// 1. FlatLexerExclusionScanner L263 (id >= nonAsciiSelfLoops.length when nonAsciiSelfLoops != null)
		long loAllButQuote = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		int[] exMeta = new int[] {
			0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR
		};
		long[] exSm = new long[] { 0L, 0L, loAllButQuote, ~0L, loAllButQuote, ~0L };
		long[] tagged = FlatLexerExclusionScanner.tagExclusionStates(2, exMeta, exSm, new boolean[] { false, true });
		assertTrue((tagged[2 << 1] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L);

		// 2. FlatLexerExclusionScanner.scanString L294 (stopCount==1, !hasCtrlRange, !lineFree, DESC_STOPS_ON_CRLF != 0 AND == 0)
		long descSingleNoCrlf = 1L | (((long) '"') << 8) | FlatLexerExclusionScanner.DESC_NON_ASCII;
		long r294 = FlatLexerExclusionScanner.scanString("abc\ndef", 7, 0, descSingleNoCrlf, false);
		assertEquals(3, (int) r294);
		assertEquals('\n', (int) (r294 >>> 32));
		long r294True = FlatLexerExclusionScanner.scanString("abc\"def", 7, 0,
			descSingleNoCrlf | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF, false);
		assertEquals(3, (int) r294True);
		assertEquals('"', (int) (r294True >>> 32));

		// 3. FlatLexerExclusionScanner.scanString L319 (a >= 64 in multi-stop path!)
		long descHighA = 2L | (((long) '\\') << 8) | (((long) '~') << 16) | FlatLexerExclusionScanner.DESC_NON_ASCII;
		long r319 = FlatLexerExclusionScanner.scanString("abc\\def", 7, 0, descHighA, true);
		assertEquals(3, (int) r319);
		assertEquals('\\', (int) (r319 >>> 32));

		// 4. FlatLexerExclusionScanner.scanBytes L389 (nonAscii, stopHi==0L, tail loop ch <= maxStop NOT in stopLo)
		//    and L411 (nonAscii, stopHi!=0L, tail loop ch <= maxStop NOT in stopLo/stopHi)
		long descLowStop = 1L | (((long) '"') << 8) | FlatLexerExclusionScanner.DESC_NON_ASCII; // maxStop = 34 ('"')
		byte[] tailLow = new byte[] { '!', 'a' }; // '!' = 33 <= 34, not in stopLo!
		long r389 = FlatLexerExclusionScanner.scanBytes(tailLow, 2, 0, descLowStop, true);
		assertEquals(2, (int) r389);
		assertEquals(-1, (int) (r389 >>> 32));
		byte[] tailHigh = new byte[] { 'A', 'z' }; // 'A' = 65 <= 126 ('~'), not in stopHi!
		long r411 = FlatLexerExclusionScanner.scanBytes(tailHigh, 2, 0, descHighA, true);
		assertEquals(2, (int) r411);
		assertEquals(-1, (int) (r411 >>> 32));

		// 5. FlatLexerLineBreakWalker L199 (EXCLUSION_TAG_BIT != 0 && FLAG_LF_SELF_LOOP == 0)
		DFA dfa = DfaTestHelpers.createLexerDfa(8);
		DFAState s0 = new DfaTestHelpers.DfaStateFactory(750).addLexerState(dfa, 0, null, false);
		short[] st = new short[128];
		java.util.Arrays.fill(st, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[3 * 128];
		java.util.Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] lbMeta = new int[] {
			0,
			FlatLexerTable.FLAG_EOF_ERROR,
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR)
		};
		long[] lbSm = new long[9];
		lbSm[2 << 1] = loAllButQuote | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		lbSm[(2 << 1) | 1] = ~0L;
		lbSm[lbSm.length - 1 - 2] = FlatLexerExclusionScanner.extractExclusionStops(loAllButQuote, ~0L)
			| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		FlatLexerTable lbTbl = DfaTestHelpers.buildFlatTable(dfa, s0, true, 3, st, raw, lbMeta, lbSm,
			0L, true, false, 0L, -1, true, 0);
		long lbRes = FlatLexerLineBreakWalker.walkWithLineBreaks(lbTbl, "\nabc\"", 5, 0, 2);
		assertTrue("Expected valid accept from single-line exclusion state entered after LF", lbRes > 0L);

		// 6. FlatLexerLineBreakWalker L351 & L413 (c <= '\r' && c != '\n' && c != '\r', i.e. '\t')
		//    and L364 & L426 (endPos >= (1 << 20) -> -1L!) in scanExclMultiline & scanExclMultilineBytes!
		long exclDesc = 1L | (((long) '*') << 8) | FlatLexerExclusionScanner.DESC_NON_ASCII;
		long tabStr = FlatLexerLineBreakWalker.scanExclMultiline("a\tb*", 4, 0, exclDesc, true);
		assertEquals(3, (int) (tabStr & 0xFFFFFL));
		byte[] tabBytes = new byte[] { 'a', '\t', 'b', '*' };
		long tabB = FlatLexerLineBreakWalker.scanExclMultilineBytes(tabBytes, 4, 0, exclDesc, true);
		assertEquals(3, (int) (tabB & 0xFFFFFL));

		int megLen = (1 << 20) + 2;
		char[] megChars = new char[megLen];
		java.util.Arrays.fill(megChars, 'a');
		assertEquals(-1L, FlatLexerLineBreakWalker.scanExclMultiline(new String(megChars), megLen, (1 << 20) - 2, exclDesc, true));
		byte[] megBytes = new byte[megLen];
		java.util.Arrays.fill(megBytes, (byte) 'a');
		assertEquals(-1L, FlatLexerLineBreakWalker.scanExclMultilineBytes(megBytes, megLen, (1 << 20) - 2, exclDesc, true));
	}
}
