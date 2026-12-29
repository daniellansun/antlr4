/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenFactory;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerNoViableAltException;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.UnbufferedCharStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.add;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.addLiteralRule;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.addPlusSetRule;
import static org.antlr.v4.runtime.atn.TestF02LexerKeywordFactoring.initRule;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Soundness, parity, lifecycle, concurrency, and coverage test suite for
 * {@code F01a} ({@link LexerModeMinterms}, {@link LexerModeMintermsBuilder},
 * {@link LexerMintermEdgeCache}, {@link AtnOptRegistry},
 * {@link LexerATNSimulator}, and {@code CodePointLexerRunner}).
 */
public class TestF01aUnicodeMinterms {

	private static final int T_ID = 1;
	private static final int T_GREEK = 2;
	private static final int T_EMOJI = 3;
	private static final int T_STRING = 4;
	private static final int T_LINE_COMMENT = 5;
	private static final int T_BLOCK_COMMENT = 6;
	private static final int T_WS = 7;
	private static final int T_OTHER = 8;

	private static final class UnicodeTestLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final int predMode; // 0 = none, 1 = JavaLetter, 2 = even SMP code point

		UnicodeTestLexer(ATN atn, CharStream input, int predMode) {
			super(input);
			this.atn = atn;
			this.predMode = predMode;
			this.ruleNames = new String[atn.ruleToTokenType.length];
			for (int i = 0; i < ruleNames.length; i++) {
				ruleNames[i] = "R" + i;
			}
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			int cp = _input.LA(-1);
			if (predMode == 1) {
				return predIndex == 0 ? Character.isJavaIdentifierStart(cp) : Character.isJavaIdentifierPart(cp);
			}
			if (predMode == 2) {
				return (cp & 1) == 0;
			}
			return true;
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "F01aTest.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	/**
	 * Builds a rich unpredicated Unicode lexer ATN exercising CJK, Latin-1,
	 * Greek, SMP Emoji, CJK-ExtB, NotSet strings & line comments, non-greedy
	 * block comments, whitespace skip, and optional catch-all.
	 */
	private static ATN buildRichUnicodeAtn(boolean includeOther) {
		int numRules = includeOther ? 8 : 7;
		ATN atn = new ATN(ATNType.LEXER, 16);
		atn.ruleToStartState = new RuleStartState[numRules];
		atn.ruleToStopState = new RuleStopState[numRules];
		atn.ruleToTokenType = new int[numRules];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		// R0 (T_ID): ([a-zA-Z0-9_] | [\u00C0-\u00FF] | [\u4E00-\u9FFF] | [\u20000-\u2A6DF])+
		IntervalSet idSet = new IntervalSet();
		idSet.add('a', 'z');
		idSet.add('A', 'Z');
		idSet.add('0', '9');
		idSet.add('_');
		idSet.add(0x00C0, 0x00FF);
		idSet.add(0x4E00, 0x9FFF);
		idSet.add(0x20000, 0x2A6DF);
		addPlusSetRule(atn, m0, 0, T_ID, idSet, -1);

		// R1 (T_GREEK): [\u0370-\u03FF]+
		addPlusSetRule(atn, m0, 1, T_GREEK, IntervalSet.of(0x0370, 0x03FF), -1);

		// R2 (T_EMOJI): [\u1F600-\u1F64F]+
		addPlusSetRule(atn, m0, 2, T_EMOJI, IntervalSet.of(0x1F600, 0x1F64F), -1);

		// R3 (T_STRING): '"' (~["\r\n])* '"'
		RuleStartState strStart = initRule(atn, 3, T_STRING);
		BasicState strOpen = add(atn, new BasicState(), 3);
		StarBlockStartState strStar = add(atn, new StarBlockStartState(), 3);
		BlockEndState strEnd = add(atn, new BlockEndState(), 3);
		StarLoopEntryState strEntry = add(atn, new StarLoopEntryState(), 3);
		StarLoopbackState strLoop = add(atn, new StarLoopbackState(), 3);
		LoopEndState strAfter = add(atn, new LoopEndState(), 3);
		strStar.endState = strEnd;
		strEnd.startState = strStar;
		strEntry.loopBackState = strLoop;
		strAfter.loopBackState = strLoop;
		BasicState strBody = add(atn, new BasicState(), 3);
		BasicState strBodyAfter = add(atn, new BasicState(), 3);
		IntervalSet notStr = new IntervalSet();
		notStr.add('"');
		notStr.add('\r');
		notStr.add('\n');
		strStart.addTransition(new AtomTransition(strOpen, '"'));
		strOpen.addTransition(new EpsilonTransition(strEntry));
		strEntry.addTransition(new EpsilonTransition(strStar));
		strEntry.addTransition(new EpsilonTransition(strAfter));
		strStar.addTransition(new EpsilonTransition(strBody));
		strBody.addTransition(new NotSetTransition(strBodyAfter, notStr));
		strBodyAfter.addTransition(new EpsilonTransition(strEnd));
		strEnd.addTransition(new EpsilonTransition(strLoop));
		strLoop.addTransition(new EpsilonTransition(strEntry));
		strAfter.addTransition(new AtomTransition(strStart.stopState, '"'));
		m0.addTransition(new EpsilonTransition(strStart));

		// R4 (T_LINE_COMMENT): '//' (~[\r\n])*
		RuleStartState lcStart = initRule(atn, 4, T_LINE_COMMENT);
		BasicState lc1 = add(atn, new BasicState(), 4);
		BasicState lc2 = add(atn, new BasicState(), 4);
		StarBlockStartState lcStar = add(atn, new StarBlockStartState(), 4);
		BlockEndState lcEnd = add(atn, new BlockEndState(), 4);
		StarLoopEntryState lcEntry = add(atn, new StarLoopEntryState(), 4);
		StarLoopbackState lcLoop = add(atn, new StarLoopbackState(), 4);
		LoopEndState lcAfter = add(atn, new LoopEndState(), 4);
		lcStar.endState = lcEnd;
		lcEnd.startState = lcStar;
		lcEntry.loopBackState = lcLoop;
		lcAfter.loopBackState = lcLoop;
		BasicState lcBody = add(atn, new BasicState(), 4);
		BasicState lcBodyAfter = add(atn, new BasicState(), 4);
		IntervalSet notNl = new IntervalSet();
		notNl.add('\r');
		notNl.add('\n');
		lcStart.addTransition(new AtomTransition(lc1, '/'));
		lc1.addTransition(new AtomTransition(lc2, '/'));
		lc2.addTransition(new EpsilonTransition(lcEntry));
		lcEntry.addTransition(new EpsilonTransition(lcStar));
		lcEntry.addTransition(new EpsilonTransition(lcAfter));
		lcStar.addTransition(new EpsilonTransition(lcBody));
		lcBody.addTransition(new NotSetTransition(lcBodyAfter, notNl));
		lcBodyAfter.addTransition(new EpsilonTransition(lcEnd));
		lcEnd.addTransition(new EpsilonTransition(lcLoop));
		lcLoop.addTransition(new EpsilonTransition(lcEntry));
		lcAfter.addTransition(new EpsilonTransition(lcStart.stopState));
		m0.addTransition(new EpsilonTransition(lcStart));

		// R5 (T_BLOCK_COMMENT): '/*' .*? '*/' (uses WildcardTransition + non-greedy)
		RuleStartState bcStart = initRule(atn, 5, T_BLOCK_COMMENT);
		BasicState bc1 = add(atn, new BasicState(), 5);
		BasicState bc2 = add(atn, new BasicState(), 5);
		StarBlockStartState bcStar = add(atn, new StarBlockStartState(), 5);
		BlockEndState bcEnd = add(atn, new BlockEndState(), 5);
		StarLoopEntryState bcEntry = add(atn, new StarLoopEntryState(), 5);
		bcEntry.nonGreedy = true;
		StarLoopbackState bcLoop = add(atn, new StarLoopbackState(), 5);
		LoopEndState bcAfter = add(atn, new LoopEndState(), 5);
		bcStar.endState = bcEnd;
		bcEnd.startState = bcStar;
		bcEntry.loopBackState = bcLoop;
		bcAfter.loopBackState = bcLoop;
		BasicState bcBody = add(atn, new BasicState(), 5);
		BasicState bcBodyAfter = add(atn, new BasicState(), 5);
		BasicState bcClose1 = add(atn, new BasicState(), 5);
		bcStart.addTransition(new AtomTransition(bc1, '/'));
		bc1.addTransition(new AtomTransition(bc2, '*'));
		bc2.addTransition(new EpsilonTransition(bcEntry));
		bcEntry.addTransition(new EpsilonTransition(bcAfter)); // non-greedy exit first
		bcEntry.addTransition(new EpsilonTransition(bcStar));
		bcStar.addTransition(new EpsilonTransition(bcBody));
		bcBody.addTransition(new WildcardTransition(bcBodyAfter));
		bcBodyAfter.addTransition(new EpsilonTransition(bcEnd));
		bcEnd.addTransition(new EpsilonTransition(bcLoop));
		bcLoop.addTransition(new EpsilonTransition(bcEntry));
		bcAfter.addTransition(new AtomTransition(bcClose1, '*'));
		bcClose1.addTransition(new AtomTransition(bcStart.stopState, '/'));
		m0.addTransition(new EpsilonTransition(bcStart));

		// R6 (T_WS): [ \t\r\n]+ -> skip
		IntervalSet ws = new IntervalSet();
		ws.add(' '); ws.add('\t'); ws.add('\r'); ws.add('\n');
		addPlusSetRule(atn, m0, 6, T_WS, ws, 0);

		if (includeOther) {
			RuleStartState o = initRule(atn, 7, T_OTHER);
			BasicState om = add(atn, new BasicState(), 7);
			o.addTransition(new WildcardTransition(om));
			om.addTransition(new EpsilonTransition(o.stopState));
			m0.addTransition(new EpsilonTransition(o));
		}

		atn.clearDFA();
		return atn;
	}

	private static String lexDigest(ATN atn, CharStream cs, int predMode, boolean uncachedOracle, boolean batch)
			throws Exception
	{
		UnicodeTestLexer lex = new UnicodeTestLexer(atn, cs, predMode);
		if (cs instanceof UnbufferedCharStream) {
			lex.setTokenFactory(new CommonTokenFactory(true));
		}
		if (uncachedOracle) {
			lex.setInterpreter(new LexerATNSimulator(lex, atn) {
				@Override
				protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() {
					return null;
				}
			});
		}
		List<Token> tokens = new ArrayList<Token>();
		if (batch) {
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.fill();
			for (int i = 0; i < cts.size(); i++) {
				tokens.add(cts.get(i));
			}
		}
		else {
			while (true) {
				Token t = lex.nextToken();
				tokens.add(t);
				if (t.getType() == Token.EOF) {
					break;
				}
			}
		}
		StringBuilder sb = new StringBuilder();
		for (Token tok : tokens) {
			sb.append(tok.getType()).append(':')
				.append(tok.getStartIndex()).append(':')
				.append(tok.getStopIndex()).append(':')
				.append(tok.getLine()).append(':')
				.append(tok.getCharPositionInLine()).append(':')
				.append(tok.getType() == Token.EOF ? "<EOF>" : tok.getText()).append('\n');
		}
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		byte[] d = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder(d.length * 2);
		for (byte b : d) {
			hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
			hex.append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}

	private static CodePointCharStream fromLatin1(String s) {
		return CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1))));
	}

	private static CodePointCharStream fromChars(String s) {
		return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(s.toCharArray())));
	}

	private static CodePointCharStream fromInts(String s) {
		int[] cps = new int[s.codePointCount(0, s.length())];
		for (int i = 0, k = 0; i < s.length(); ) {
			int cp = s.codePointAt(i);
			cps[k++] = cp;
			i += Character.charCount(cp);
		}
		return CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)));
	}

	@Test
	public void testPureAsciiLeavesMintermsUnallocated() throws Exception {
		ATN atn = buildRichUnicodeAtn(true);
		String ascii = "foo bar \"hello world\" // comment\n/* block\r\ncomment */ baz_123 \r xyz ";
		String oracle = lexDigest(buildRichUnicodeAtn(true), CharStreams.fromString(ascii), 0, true, false);
		assertEquals(oracle, lexDigest(atn, CharStreams.fromString(ascii), 0, false, true));
		assertEquals(oracle, lexDigest(atn, CharStreams.fromString(ascii), 0, false, false));

		// Pure ASCII must NEVER materialize modeMinterms or modeMintermEdges!
		AtnOptRegistry reg = atn.optRegistry;
		if (reg != null) {
			assertEquals("Pure-ASCII lexing must not build modeMinterms", 0, reg.modeMinterms.length);
			assertEquals("Pure-ASCII lexing must not build modeMintermEdges", 0, reg.modeMintermEdges.length);
		}
	}

	@Test
	public void testMintermPartitionPropertiesLineBreakPinsAndSmpBinarySearch() {
		ATN atn = buildRichUnicodeAtn(true);
		LexerModeMinterms mt = LexerModeMinterms.get(atn, 0);
		assertNotNull(mt);
		assertTrue(mt.mintermCount > 4 && mt.mintermCount <= 256);
		assertNotNull(mt.bmpPagesByte);
		assertNull(mt.bmpPagesShort);
		assertEquals("Multiple SMP intervals must use binary search", -1, mt.smpSingleClass);
		assertTrue(mt.uniqueBmpPageCount <= 32);

		// '\n' and '\r' must be strictly singleton minterms across ALL of [0..0x10FFFF]!
		int lfClass = mt.mintermOf('\n');
		int crClass = mt.mintermOf('\r');
		assertNotEquals(lfClass, crClass);
		for (int c = 0; c <= 0xFFFF; c++) {
			if (c != '\n') {
				assertNotEquals("Char " + c + " must not share minterm with '\\n'", lfClass, mt.mintermOf(c));
			}
			if (c != '\r') {
				assertNotEquals("Char " + c + " must not share minterm with '\\r'", crClass, mt.mintermOf(c));
			}
		}
		assertNotEquals(lfClass, mt.mintermOf(0x10000));
		assertNotEquals(crClass, mt.mintermOf(0x1F600));

		// Same-class equivalence across CJK, Greek, Emoji, CJK-ExtB
		assertEquals(mt.mintermOf(0x4E00), mt.mintermOf(0x9FFF));
		assertEquals(mt.mintermOf(0x0370), mt.mintermOf(0x03FF));
		assertEquals(mt.mintermOf(0x1F600), mt.mintermOf(0x1F64F));
		assertEquals(mt.mintermOf(0x20000), mt.mintermOf(0x2A6DF));
		assertNotEquals(mt.mintermOf(0x4E00), mt.mintermOf(0x0370));
		assertNotEquals(mt.mintermOf(0x1F600), mt.mintermOf(0x20000));
		assertNotEquals(mt.mintermOf(0x1F600), mt.mintermOf(0x10000));
		assertEquals(mt.mintermOf(0x10000), mt.mintermOf(0x10FFFF));

		// Out-of-range guards (EOF = -1, > 0x10FFFF)
		assertEquals(-1, mt.mintermOf(IntStream.EOF));
		assertEquals(-1, mt.mintermOf(0x110000));

		// Single-class SMP fast path (grammar with zero SMP ranges)
		ATN bmpOnly = new ATN(ATNType.LEXER, 4);
		bmpOnly.ruleToStartState = new RuleStartState[1];
		bmpOnly.ruleToStopState = new RuleStopState[1];
		bmpOnly.ruleToTokenType = new int[1];
		TokensStartState bm0 = add(bmpOnly, new TokensStartState(), -1);
		bmpOnly.defineMode("DEFAULT_MODE", bm0);
		addPlusSetRule(bmpOnly, bm0, 0, 1, IntervalSet.of('a', 'z'), -1);
		bmpOnly.clearDFA();
		LexerModeMinterms bmpMt = LexerModeMinterms.get(bmpOnly, 0);
		assertNotNull(bmpMt);
		assertTrue("BMP-only grammar must set smpSingleClass >= 0", bmpMt.smpSingleClass >= 0);
		assertEquals(bmpMt.smpSingleClass, bmpMt.mintermOf(0x1F600));
		assertEquals(bmpMt.smpSingleClass, bmpMt.mintermOf(0x10FFFF));
	}

	@Test
	public void testAllStreamTypesUnicodeBitIdentityAndZeroEdgeClutter() throws Exception {
		// Build BMP corpus (1,000+ distinct CJK, Greek, accented Latin-1, comments, strings, CR/LF/CRLF)
		StringBuilder bmp = new StringBuilder();
		for (int i = 0; i < 600; i++) {
			bmp.append((char) (0x4E00 + i));
			if (i % 12 == 11) {
				bmp.append("abc123").append((char) (0x4E00 + i + 1000)).append(' ');
			}
		}
		bmp.append('\n');
		for (int i = 0; i < 90; i++) {
			bmp.append((char) (0x0370 + i));
			if (i % 10 == 9) {
				bmp.append('\t');
			}
		}
		bmp.append("\r\n\"中文字符串αβγéàü\"\r// 中文单行注释αβγ\n/* 多行\n中文\r\n注释αβγ */\n");
		bmp.append("\u3002\u3001\uFF01 "); // unmatched non-ASCII punctuation -> T_OTHER
		String bmpCorpus = bmp.toString();

		ATN optAtn = buildRichUnicodeAtn(true);
		String bmpOracle = lexDigest(buildRichUnicodeAtn(true), CharStreams.fromString(bmpCorpus), 0, true, false);
		assertEquals("String batch parity", bmpOracle, lexDigest(optAtn, CharStreams.fromString(bmpCorpus), 0, false, true));
		assertEquals("String runner parity", bmpOracle, lexDigest(optAtn, CharStreams.fromString(bmpCorpus), 0, false, false));
		assertEquals("16-bit char[] parity", bmpOracle, lexDigest(optAtn, fromChars(bmpCorpus), 0, false, false));
		assertEquals("32-bit int[] BMP parity", bmpOracle, lexDigest(optAtn, fromInts(bmpCorpus), 0, false, false));
		assertEquals("UnbufferedCharStream parity", bmpOracle,
			lexDigest(optAtn, new UnbufferedCharStream(new StringReader(bmpCorpus)), 0, false, false));

		// Verify ZERO non-ASCII HashEdgeMap clutter in DFAState.edges!
		DFA dfa = optAtn.modeToDFA[0];
		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);
		for (DFAState st : dfa.getStates()) {
			for (Integer key : st.getEdgeMap().keySet()) {
				assertTrue("DFA state " + st.stateNumber + " must not populate non-ASCII edge " + key + " in DFAState.edges",
					key.intValue() < 128);
			}
		}

		// Verify 8-bit Latin-1 stream (128..255 accented Latin self-loop)
		StringBuilder l1 = new StringBuilder();
		for (int i = 0xC0; i <= 0xFF; i++) {
			l1.append((char) i);
			if ((i & 7) == 7) {
				l1.append(" \"caf\u00e9\u00fc\u00f1\"\n");
			}
		}
		String latin1 = l1.toString();
		String l1Oracle = lexDigest(buildRichUnicodeAtn(true), fromLatin1(latin1), 0, true, false);
		assertEquals("8-bit Latin-1 parity", l1Oracle, lexDigest(optAtn, fromLatin1(latin1), 0, false, false));

		// Verify SMP Emoji + CJK-ExtB (surrogate pairs -> CodePoint32BitCharStream + UnbufferedCharStream)
		StringBuilder smp = new StringBuilder();
		for (int cp = 0x1F600; cp <= 0x1F64F; cp++) {
			smp.appendCodePoint(cp);
			if ((cp & 7) == 7) {
				smp.append(' ');
			}
		}
		for (int cp = 0x20000; cp < 0x20100; cp++) {
			smp.appendCodePoint(cp);
			if ((cp & 15) == 15) {
				smp.append("abc ");
			}
		}
		smp.append("\"emoji\uD83D\uDE00\uD83D\uDE01\" /* \uD83D\uDE02\n\uD83D\uDE03 */ \uD83D\uDE80");
		String smpCorpus = smp.toString();
		String smpOracle = lexDigest(buildRichUnicodeAtn(true), CharStreams.fromString(smpCorpus), 0, true, false);
		assertEquals("SMP fromString parity", smpOracle, lexDigest(optAtn, CharStreams.fromString(smpCorpus), 0, false, false));
		assertEquals("SMP batch parity", smpOracle, lexDigest(optAtn, CharStreams.fromString(smpCorpus), 0, false, true));
		assertEquals("SMP int[] parity", smpOracle, lexDigest(optAtn, fromInts(smpCorpus), 0, false, false));
		// UnbufferedCharStream reads UTF-16 code units, so compare against an UnbufferedCharStream oracle!
		String smpUnbufOracle = lexDigest(
			buildRichUnicodeAtn(true), new UnbufferedCharStream(new StringReader(smpCorpus)), 0, true, false);
		assertEquals("SMP UnbufferedCharStream parity", smpUnbufOracle,
			lexDigest(optAtn, new UnbufferedCharStream(new StringReader(smpCorpus)), 0, false, false));

		// Also verify unpredicated non-ASCII ERROR caching (grammar WITHOUT T_OTHER)
		ATN noOther = buildRichUnicodeAtn(false);
		UnicodeTestLexer errLex1 = new UnicodeTestLexer(noOther, CharStreams.fromString("\u4E00\u3002"), 0);
		assertEquals(T_ID, errLex1.nextToken().getType()); // stops cleanly at '\u3002' -> caches (s_id, minterm('\u3002')) = ERROR
		UnicodeTestLexer errLex2 = new UnicodeTestLexer(noOther, CharStreams.fromString("\u4E01\u3001"), 0);
		assertEquals(T_ID, errLex2.nextToken().getType()); // reuses cached ERROR minterm for '\u3001'!
		DFAState idSt = LexerModeMinterms.lookupEdge(errLex2.getInterpreter(), noOther.modeToDFA[0].s0.get(), '\u4E00');
		assertNotNull(idSt);
		assertSame(ATNSimulator.ERROR, LexerModeMinterms.lookupEdge(errLex2.getInterpreter(), idSt, '\u3001'));
	}

	@Test
	public void testPredicatedUnicodeJavaLetterAndSmpSoundness() throws Exception {
		// Java.g4 JavaLetter trap: '~[\u0000-\u007F]' + PredicateTransition(Character.isJavaIdentifierStart)
		// Both '\u4E2D' ('中', valid JavaLetter) and '\u3002' ('。', NOT JavaLetter) share the SAME minterm!
		ATN predWithOther = buildPredicatedJavaLetterAtn(true);
		String sample1 = "\u4E2D\u6587 \u3002 \u4E2D\u3002\u6587 /* \u4E2D\u6587\u3002 */ \"\u3002\u4E2D\"";
		String sample2 = "\u3002 \u4E2D\u6587 \u3002\u4E2D /* \u3002\u4E2D\u6587 */";

		String o1 = lexDigest(buildPredicatedJavaLetterAtn(true), CharStreams.fromString(sample1), 1, true, false);
		assertEquals("Predicated JavaLetter ('中' first) String parity", o1,
			lexDigest(predWithOther, CharStreams.fromString(sample1), 1, false, false));
		assertEquals("Predicated JavaLetter ('中' first) char[] parity", o1,
			lexDigest(predWithOther, fromChars(sample1), 1, false, false));
		assertEquals("Predicated JavaLetter ('中' first) Unbuffered parity", o1,
			lexDigest(predWithOther, new UnbufferedCharStream(new StringReader(sample1)), 1, false, false));

		ATN predReverse = buildPredicatedJavaLetterAtn(true);
		String o2 = lexDigest(buildPredicatedJavaLetterAtn(true), CharStreams.fromString(sample2), 1, true, false);
		assertEquals("Predicated JavaLetter ('。' first) parity", o2,
			lexDigest(predReverse, CharStreams.fromString(sample2), 1, false, false));

		// Predicated ds0 edges MUST NOT be recorded in LexerMintermEdgeCache!
		DFA dfa = predWithOther.modeToDFA[0];
		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);
		LexerATNSimulator sim = new LexerATNSimulator(predWithOther);
		assertNull("Predicated ds0 -> '中' must NOT be cached in minterm side map",
			LexerModeMinterms.lookupEdge(sim, ds0, '\u4E2D'));
		assertNull("Predicated ds0 -> '。' must NOT be cached in minterm side map",
			LexerModeMinterms.lookupEdge(sim, ds0, '\u3002'));

		// Meanwhile, unpredicated block comment body state inside the SAME mode MUST cache non-ASCII minterms!
		DFAState slash = ds0.getLexerTarget('/');
		assertNotNull(slash);
		DFAState commentBody = slash.getLexerTarget('*');
		assertNotNull(commentBody);
		assertSame("Unpredicated comment body must cache non-ASCII minterm self-loop",
			commentBody, LexerModeMinterms.lookupEdge(sim, commentBody, '\u4E2D'));
		assertSame(commentBody, LexerModeMinterms.lookupEdge(sim, commentBody, '\u3002'));

		// Predicated JavaLetter WITHOUT T_OTHER: '。' produces empty reach with hasSemanticContext==true -> must NOT cache ERROR!
		ATN predNoOther = buildPredicatedJavaLetterAtn(false);
		UnicodeTestLexer lexOk = new UnicodeTestLexer(predNoOther, CharStreams.fromString("\u4E2D"), 1);
		assertEquals(1, lexOk.nextToken().getType());
		// '。' fails predicate (empty reach with semantic context)
		UnicodeTestLexer lexFail = new UnicodeTestLexer(predNoOther, CharStreams.fromString("\u3002"), 1);
		try {
			lexFail.getInterpreter().match(lexFail.getInputStream(), 0);
			fail("Expected LexerNoViableAltException on non-JavaLetter '\u3002'");
		}
		catch (LexerNoViableAltException expected) {
			// expected
		}
		// After '。' failed, '\u6587' (same minterm!) MUST still succeed as ID (ERROR was NOT cached!)
		UnicodeTestLexer lexAfter = new UnicodeTestLexer(predNoOther, CharStreams.fromString("\u6587"), 1);
		assertEquals("'\u6587' must still lex as ID after '\u3002' predicate failure", 1, lexAfter.nextToken().getType());

		// Predicated SMP code points: even 0x1F600 passes, odd 0x1F601 fails (same minterm!)
		ATN smpPred = buildPredicatedSmpAtn();
		UnicodeTestLexer sp1 = new UnicodeTestLexer(smpPred, fromInts("\uD83D\uDE00"), 2);
		assertEquals(1, sp1.nextToken().getType());
		UnicodeTestLexer sp2 = new UnicodeTestLexer(smpPred, fromInts("\uD83D\uDE01"), 2);
		assertEquals(2, sp2.nextToken().getType());
		UnicodeTestLexer sp3 = new UnicodeTestLexer(smpPred, fromInts("\uD83D\uDE02"), 2);
		assertEquals(1, sp3.nextToken().getType());
	}

	private static ATN buildPredicatedJavaLetterAtn(boolean includeOther) {
		int nRules = includeOther ? 5 : 4;
		ATN atn = new ATN(ATNType.LEXER, 12);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		// R0 (type 1): JavaLetter JavaLetterOrDigit* (predicated on ~[\u0000-\u007F])
		RuleStartState idStart = initRule(atn, 0, 1);
		BasicState a1 = add(atn, new BasicState(), 0);
		BasicState a2 = add(atn, new BasicState(), 0);
		StarBlockStartState star = add(atn, new StarBlockStartState(), 0);
		BlockEndState starEnd = add(atn, new BlockEndState(), 0);
		StarLoopEntryState entry = add(atn, new StarLoopEntryState(), 0);
		StarLoopbackState loop = add(atn, new StarLoopbackState(), 0);
		LoopEndState after = add(atn, new LoopEndState(), 0);
		star.endState = starEnd;
		starEnd.startState = star;
		entry.loopBackState = loop;
		after.loopBackState = loop;
		BasicState b1 = add(atn, new BasicState(), 0);
		BasicState b2 = add(atn, new BasicState(), 0);

		idStart.addTransition(new NotSetTransition(a1, IntervalSet.of(0, 127)));
		a1.addTransition(new PredicateTransition(a2, 0, 0, false));
		a2.addTransition(new EpsilonTransition(entry));
		entry.addTransition(new EpsilonTransition(star));
		entry.addTransition(new EpsilonTransition(after));
		star.addTransition(new EpsilonTransition(b1));
		b1.addTransition(new NotSetTransition(b2, IntervalSet.of(0, 127)));
		b2.addTransition(new PredicateTransition(starEnd, 0, 1, false));
		starEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(entry));
		after.addTransition(new EpsilonTransition(idStart.stopState));
		m0.addTransition(new EpsilonTransition(idStart));

		// R1 (type 2): '/*' .*? '*/'
		RuleStartState bcStart = initRule(atn, 1, 2);
		BasicState bc1 = add(atn, new BasicState(), 1);
		BasicState bc2 = add(atn, new BasicState(), 1);
		StarBlockStartState bcStar = add(atn, new StarBlockStartState(), 1);
		BlockEndState bcEnd = add(atn, new BlockEndState(), 1);
		StarLoopEntryState bcEntry = add(atn, new StarLoopEntryState(), 1);
		bcEntry.nonGreedy = true;
		StarLoopbackState bcLoop = add(atn, new StarLoopbackState(), 1);
		LoopEndState bcAfter = add(atn, new LoopEndState(), 1);
		bcStar.endState = bcEnd;
		bcEnd.startState = bcStar;
		bcEntry.loopBackState = bcLoop;
		bcAfter.loopBackState = bcLoop;
		BasicState bcBody = add(atn, new BasicState(), 1);
		BasicState bcBodyAfter = add(atn, new BasicState(), 1);
		BasicState bcClose = add(atn, new BasicState(), 1);
		bcStart.addTransition(new AtomTransition(bc1, '/'));
		bc1.addTransition(new AtomTransition(bc2, '*'));
		bc2.addTransition(new EpsilonTransition(bcEntry));
		bcEntry.addTransition(new EpsilonTransition(bcAfter));
		bcEntry.addTransition(new EpsilonTransition(bcStar));
		bcStar.addTransition(new EpsilonTransition(bcBody));
		bcBody.addTransition(new WildcardTransition(bcBodyAfter));
		bcBodyAfter.addTransition(new EpsilonTransition(bcEnd));
		bcEnd.addTransition(new EpsilonTransition(bcLoop));
		bcLoop.addTransition(new EpsilonTransition(bcEntry));
		bcAfter.addTransition(new AtomTransition(bcClose, '*'));
		bcClose.addTransition(new AtomTransition(bcStart.stopState, '/'));
		m0.addTransition(new EpsilonTransition(bcStart));

		// R2 (type 3): '"' ~["\r\n]* '"'
		RuleStartState strStart = initRule(atn, 2, 3);
		BasicState s1 = add(atn, new BasicState(), 2);
		StarBlockStartState sStar = add(atn, new StarBlockStartState(), 2);
		BlockEndState sEnd = add(atn, new BlockEndState(), 2);
		StarLoopEntryState sEntry = add(atn, new StarLoopEntryState(), 2);
		StarLoopbackState sLoop = add(atn, new StarLoopbackState(), 2);
		LoopEndState sAfter = add(atn, new LoopEndState(), 2);
		sStar.endState = sEnd;
		sEnd.startState = sStar;
		sEntry.loopBackState = sLoop;
		sAfter.loopBackState = sLoop;
		BasicState sb1 = add(atn, new BasicState(), 2);
		BasicState sb2 = add(atn, new BasicState(), 2);
		IntervalSet notStr = new IntervalSet();
		notStr.add('"'); notStr.add('\r'); notStr.add('\n');
		strStart.addTransition(new AtomTransition(s1, '"'));
		s1.addTransition(new EpsilonTransition(sEntry));
		sEntry.addTransition(new EpsilonTransition(sStar));
		sEntry.addTransition(new EpsilonTransition(sAfter));
		sStar.addTransition(new EpsilonTransition(sb1));
		sb1.addTransition(new NotSetTransition(sb2, notStr));
		sb2.addTransition(new EpsilonTransition(sEnd));
		sEnd.addTransition(new EpsilonTransition(sLoop));
		sLoop.addTransition(new EpsilonTransition(sEntry));
		sAfter.addTransition(new AtomTransition(strStart.stopState, '"'));
		m0.addTransition(new EpsilonTransition(strStart));

		// R3 (type 4): ' '+ -> skip
		addPlusSetRule(atn, m0, 3, 4, IntervalSet.of(' '), 0);

		if (includeOther) {
			RuleStartState o = initRule(atn, 4, 5);
			BasicState om = add(atn, new BasicState(), 4);
			o.addTransition(new WildcardTransition(om));
			om.addTransition(new EpsilonTransition(o.stopState));
			m0.addTransition(new EpsilonTransition(o));
		}
		atn.clearDFA();
		return atn;
	}

	private static ATN buildPredicatedSmpAtn() {
		ATN atn = new ATN(ATNType.LEXER, 6);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[2];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		RuleStartState r0 = initRule(atn, 0, 1);
		BasicState m = add(atn, new BasicState(), 0);
		r0.addTransition(new RangeTransition(m, 0x1F600, 0x1F64F));
		m.addTransition(new PredicateTransition(r0.stopState, 0, 0, false));
		m0.addTransition(new EpsilonTransition(r0));

		RuleStartState r1 = initRule(atn, 1, 2);
		r1.addTransition(new WildcardTransition(r1.stopState));
		m0.addTransition(new EpsilonTransition(r1));
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testClearDfaDirectDfaClearInvalidateAndConcurrentStress() throws Exception {
		final ATN atn = buildRichUnicodeAtn(true);
		String sample = "\u4E2D\u6587 \u03B1\u03B2 \uD83D\uDE00\uD83D\uDE01 \"\u4E2D\u6587\"";
		final String expected = lexDigest(buildRichUnicodeAtn(true), CharStreams.fromString(sample), 0, true, false);
		assertEquals(expected, lexDigest(atn, CharStreams.fromString(sample), 0, false, false));

		AtnOptRegistry reg = atn.getOptRegistry();
		LexerModeMinterms mtBefore = (LexerModeMinterms) reg.getModeMintermsSlot(0);
		assertNotNull(mtBefore);
		assertTrue(reg.modeMintermEdges.length > 0 && reg.modeMintermEdges[0] != null);
		LexerMintermEdgeCache cacheBefore = reg.modeMintermEdges[0];

		// 1. atn.clearDFA(): clears modeMintermEdges while PRESERVING static modeMinterms!
		atn.clearDFA();
		assertSame("Static modeMinterms must survive ATN.clearDFA()", mtBefore, reg.getModeMintermsSlot(0));
		assertEquals("modeMintermEdges must be cleared by ATN.clearDFA()", 0, reg.modeMintermEdges.length);
		assertEquals(expected, lexDigest(atn, CharStreams.fromString(sample), 0, false, false));
		LexerMintermEdgeCache cacheAfterClear = reg.modeMintermEdges[0];
		assertNotNull(cacheAfterClear);
		assertNotSame(cacheBefore, cacheAfterClear);

		// 2. Direct dfa.clear() without atn.clearDFA(): epoch check rejects stale cache and rebuilds!
		atn.modeToDFA[0].clear();
		assertEquals(expected, lexDigest(atn, CharStreams.fromString(sample), 0, false, false));
		assertNotSame(cacheAfterClear, reg.modeMintermEdges[0]);

		// 3. Structural mutation (invalidateClosureTables): drops registry -> rebuilds BOTH minterms and edges!
		BasicState dummy = new BasicState();
		atn.addState(dummy);
		assertNotSame("invalidateClosureTables must drop AtnOptRegistry", reg, atn.getOptRegistry());
		assertEquals(expected, lexDigest(atn, CharStreams.fromString(sample), 0, false, false));
		assertNotSame(mtBefore, atn.getOptRegistry().getModeMintermsSlot(0));

		// 4. Multi-threaded stress: 3 reader threads lexing BMP+SMP while 1 clearer toggles clearDFA()/dfa.clear()
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		Thread clearer = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					for (int i = 0; i < 40 && err.get() == null; i++) {
						if ((i & 1) == 0) {
							atn.clearDFA();
						}
						else {
							atn.modeToDFA[0].clear();
						}
						Thread.yield();
					}
				}
				catch (Throwable t) {
					err.compareAndSet(null, t);
				}
				finally {
					stop.set(true);
				}
			}
		});
		Thread[] workers = new Thread[3];
		try {
			for (int w = 0; w < workers.length; w++) {
				workers[w] = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							while (!stop.get() && err.get() == null) {
								String got = lexDigest(atn, CharStreams.fromString(sample), 0, false, false);
								if (!expected.equals(got)) {
									err.compareAndSet(null, new AssertionError("Digest mismatch during concurrent clear"));
								}
							}
						}
						catch (Throwable t) {
							err.compareAndSet(null, t);
						}
					}
				});
				workers[w].start();
			}
			clearer.start();
			clearer.join(15_000L);
			assertFalse("clearer thread must terminate", clearer.isAlive());
			stop.set(true);
			for (Thread t : workers) {
				t.join(15_000L);
				assertFalse("worker thread must terminate", t.isAlive());
			}
		}
		finally {
			stop.set(true);
			boolean interrupted = false;
			if (clearer.isAlive()) {
				clearer.interrupt();
				try {
					clearer.join(5_000L);
				}
				catch (InterruptedException ie) {
					interrupted = true;
				}
			}
			for (Thread t : workers) {
				if (t != null && t.isAlive()) {
					t.interrupt();
					try {
						t.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		if (err.get() != null) {
			throw new AssertionError("Concurrent F01a clear stress failed", err.get());
		}
	}

	@Test
	public void testShortBmpPagesSparseEdgeCacheAndDefensivePaths() throws Exception {
		// 1. > 256 minterms (300 distinct BMP atoms spaced by 2 -> exercises short[] BMP pages + dense cache + stack/page growth!)
		ATN atn300 = buildManyAtomAtn(300);
		LexerModeMinterms mt300 = LexerModeMinterms.get(atn300, 0);
		assertNotNull(mt300);
		assertTrue("Expected > 256 minterms", mt300.mintermCount > 256);
		assertNull(mt300.bmpPagesByte);
		assertNotNull(mt300.bmpPagesShort);
		assertNotEquals(mt300.mintermOf(0x0100), mt300.mintermOf(0x0102));
		UnicodeTestLexer l300 = new UnicodeTestLexer(atn300, CharStreams.fromString("\u0100\u0102" + (char) (0x0100 + 299 * 2)), 0);
		assertEquals(1, l300.nextToken().getType());
		assertEquals(2, l300.nextToken().getType());
		assertEquals(300, l300.nextToken().getType());

		// 2. > 512 minterms (560 spaced atoms -> 1,123 segments -> exercises SegmentBuffer growth > 1024 + sparse ConcurrentHashMap!)
		ATN atn560 = buildManyAtomAtn(560);
		LexerModeMinterms mt560 = LexerModeMinterms.get(atn560, 0);
		assertNotNull(mt560);
		assertTrue("Expected > 512 minterms for sparse cache", mt560.mintermCount > LexerMintermEdgeCache.MAX_DENSE_MINTERMS);
		String s560 = "\u0100" + (char) (0x0100 + 512 * 2) + "\u0100" + (char) (0x0100 + 512 * 2);
		UnicodeTestLexer l560 = new UnicodeTestLexer(atn560, CharStreams.fromString(s560), 0);
		assertEquals(1, l560.nextToken().getType());
		assertEquals(513, l560.nextToken().getType());
		assertEquals(1, l560.nextToken().getType());
		assertEquals(513, l560.nextToken().getType());
		assertNotNull("Sparse cache must be populated", atn560.getOptRegistry().modeMintermEdges[0].sparse);

		// Exercise scanBmp/Bytes/Chars/IntsSelfLoop direct hit & break paths (ASCII break, non-self-loop break, SMP break, out-of-range break)
		ATN rich = buildRichUnicodeAtn(true);
		// 3-char tokens so s0 -> s1 (ID+OTHER) -> s2 (ID self-loop) -> s2!
		lexDigest(rich, CharStreams.fromString("\u4E2D\u6587\u5B57 \u00E9\u00E0\u00FC \uD840\uDC00\uD840\uDC01\uD840\uDC02 \uD83D\uDE00\uD83D\uDE01\uD83D\uDE02"), 0, false, false);
		DFAState richDs0 = rich.modeToDFA[0].s0.get();
		LexerATNSimulator richSim = new LexerATNSimulator(rich);
		LexerMintermEdgeCache richCache = LexerMintermEdgeCache.getForRunner(richSim, 0, richDs0);
		assertNotNull(richCache);
		DFAState idSt1 = richCache.get(richDs0, '\u4E2D');
		assertNotNull(idSt1);
		DFAState idSt = richCache.get(idSt1, '\u6587');
		assertNotNull(idSt);
		assertEquals(2, richCache.scanBmpSelfLoop("\u4E2D\u6587\u03B1", 0, 3, idSt));
		assertEquals(2, richCache.scanBytesSelfLoop(new byte[] { (byte) 0xE9, (byte) 0xE0, (byte) 0xA0 }, 0, 3, idSt));
		assertEquals(2, richCache.scanCharsSelfLoop(new char[] { '\u4E2D', '\u6587', '\u03B1' }, 0, 3, idSt));
		assertEquals(2, richCache.scanIntsSelfLoop(new int[] { 0x4E2D, 0x20000, 0x1F600 }, 0, 3, idSt));
		assertEquals(1, richCache.scanIntsSelfLoop(new int[] { 0x4E2D, 0x110000 }, 0, 2, idSt));
		assertEquals(0, richCache.scanIntsSelfLoop(new int[] { 'a' }, 0, 1, idSt));
		assertSame(idSt, richSim.getExistingTargetState(idSt, '\u4E2D'));
		assertNull(richSim.getExistingTargetState(idSt, 0x110000));
		// Sparse fallback for high stateNumber >= MAX_DENSE_STATES when mintermCount <= 256 (bmpPagesByte != null)
		assertTrue("Expected dense-byte BMP mode (mintermCount <= 256)", richCache.mintermCount <= 256);
		DFA richDfa = richSim.atn.modeToDFA[0];
		DFAState highSnState = new DFAState(richDfa, new ATNConfigSet());
		highSnState.stateNumber = LexerMintermEdgeCache.MAX_DENSE_STATES;
		richDfa.states.put(highSnState, highSnState);
		assertTrue(richCache.put(highSnState, '\u4E2D', idSt));
		assertSame("Expected sparse hit for stateNumber >= MAX_DENSE_STATES in BMP byte mode",
			idSt, richCache.get(highSnState, '\u4E2D'));
		assertSame("Expected minterm-equivalent sparse hit for sibling CJK code point",
			idSt, richCache.get(highSnState, '\u6587'));
		assertEquals(0, richCache.scanBmpSelfLoop("\u4E2D\u6587", 0, 2, highSnState));
		richDfa.states.remove(highSnState);
		// Duplicate SparseKey equals/hashCode coverage
		LexerModeMinterms.SparseKey sk1 = new LexerModeMinterms.SparseKey(idSt, 3);
		LexerModeMinterms.SparseKey sk2 = new LexerModeMinterms.SparseKey(idSt, 3);
		LexerModeMinterms.SparseKey sk3 = new LexerModeMinterms.SparseKey(richDs0, 3);
		assertTrue(sk1.equals(sk1));
		assertTrue(sk1.equals(sk2));
		assertFalse(sk1.equals(sk3));
		assertFalse(sk1.equals("other"));

		// 3. Direct defensive boundary checks on LexerMintermEdgeCache, AtnOptRegistry, and LexerModeMinterms
		ATN parserAtn = ATNTestHelpers.buildParserAB();
		assertNull(LexerModeMinterms.get(parserAtn, 0));
		assertNull(LexerModeMintermsBuilder.build(parserAtn, 0));
		assertNull(LexerModeMinterms.get(atn300, -1));
		assertNull(LexerModeMinterms.get(atn300, 99));

		LexerATNSimulator sim = new LexerATNSimulator(atn300);
		DFA dfa = atn300.modeToDFA[0];
		DFAState ds0 = dfa.s0.get();
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.getForRunner(sim, 0, ds0);
		assertNotNull(cache);
		assertNull(cache.get(ds0, 'A'));           // ASCII < 128 -> null
		assertNull(cache.get(ds0, -1));            // EOF -> null
		assertNull(cache.get(ds0, 0x110000));      // > MAX_CODE_POINT -> null
		assertNull(cache.get(ATNSimulator.ERROR, 0x4E00)); // stateNumber == MAX_VALUE -> null
		DFAState detached = new DFAState(dfa, new ATNConfigSet());
		assertNull(cache.get(detached, 0x4E00));   // stateNumber == -1 -> null
		assertFalse(cache.put(detached, 0x4E00, ds0));
		assertFalse(cache.put(ds0, 'a', ds0));
		assertFalse(LexerModeMinterms.recordEdge(sim, detached, 0x4E00, ds0));
		assertNull(LexerMintermEdgeCache.getForRunner(sim, -1, ds0));
		assertNull(LexerMintermEdgeCache.getForRunner(sim, 99, ds0));
		// Stale static ds0 check
		dfa.clear();
		assertNull(LexerMintermEdgeCache.getForRunner(sim, 0, ds0));
		assertFalse(cache.put(ds0, 0x4E00, ds0));

		// AtnOptRegistry negative mode & dropped-registry guard
		AtnOptRegistry reg = atn300.getOptRegistry();
		try {
			reg.publishModeMinterms(-1, mt300);
			fail("Expected IllegalArgumentException for negative mode");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		reg.resetKeywordModeDfas();
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.publishModeMinterms(0, mt300));
		assertNull(reg.publishMintermEdgeCache(0, dfa, dfa.s0.get(), dfa.getClearEpoch(), mt300));

		// NotSetTransition edge cases (EOF-only, empty, full range) + RuleTransition fragment call + optimized modeStart
		ATN edgeAtn = buildNotSetAndFragmentEdgeAtn();
		LexerModeMinterms edgeMt = LexerModeMinterms.get(edgeAtn, 0);
		assertNotNull(edgeMt);
		assertNotEquals(edgeMt.mintermOf('\u4E2D'), edgeMt.mintermOf('\u03B1'));

		// LexerClosureBusyMap.reuseOrMark branch coverage
		LexerClosureBusyMap busy = new LexerClosureBusyMap();
		ATNConfig cfg = ATNConfig.create(edgeAtn.states.get(0), 1, PredictionContext.EMPTY_FULL);
		assertFalse(busy.reuseOrMark(cfg, true));  // first insert (value=2)
		assertTrue(busy.reuseOrMark(cfg, true));   // already seen under same flag (value=2)
		assertFalse(busy.reuseOrMark(cfg, false)); // weaker -> upgrade to value=1
		assertTrue(busy.reuseOrMark(cfg, false));  // value=1 -> already closed
		assertTrue(busy.reuseOrMark(cfg, true));   // value=1 covers true too
	}

	private static ATN buildManyAtomAtn(int count) {
		ATN atn = new ATN(ATNType.LEXER, count + 2);
		atn.ruleToStartState = new RuleStartState[count];
		atn.ruleToStopState = new RuleStopState[count];
		atn.ruleToTokenType = new int[count];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);
		for (int i = 0; i < count; i++) {
			RuleStartState rs = initRule(atn, i, i + 1);
			rs.addTransition(new AtomTransition(rs.stopState, 0x0100 + (i * 2)));
			m0.addTransition(new EpsilonTransition(rs));
		}
		atn.clearDFA();
		return atn;
	}

	private static ATN buildNotSetAndFragmentEdgeAtn() {
		ATN atn = new ATN(ATNType.LEXER, 8);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];
		atn.ruleToTokenType = new int[3];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		// Fragment R2: [\u03B1] (Greek alpha)
		RuleStartState frag = initRule(atn, 2, 0);
		frag.addTransition(new AtomTransition(frag.stopState, '\u03B1'));

		// R0: calls fragment R2 then NotSet({EOF}) + NotSet([0..MAX]) + Atom(EOF) + Range(0..MAX) + Set([0..MAX])
		RuleStartState r0 = initRule(atn, 0, 1);
		BasicState a = add(atn, new BasicState(), 0);
		BasicState b = add(atn, new BasicState(), 0);
		BasicState c = add(atn, new BasicState(), 0);
		BasicState d = add(atn, new BasicState(), 0);
		r0.addTransition(new RuleTransition(frag, 2, 0, a));
		a.addTransition(new NotSetTransition(b, IntervalSet.of(IntStream.EOF)));
		b.addTransition(new NotSetTransition(c, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT)));
		c.addTransition(new RangeTransition(d, 0, LexerModeMinterms.MAX_CODE_POINT));
		d.addTransition(new SetTransition(r0.stopState, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT)));
		r0.addTransition(new AtomTransition(r0.stopState, IntStream.EOF));
		m0.addTransition(new EpsilonTransition(r0));
		m0.addOptimizedTransition(new EpsilonTransition(r0));

		// R1: single CJK range
		RuleStartState r1 = initRule(atn, 1, 2);
		r1.addTransition(new RangeTransition(r1.stopState, 0x4E00, 0x4EFF));
		m0.addTransition(new EpsilonTransition(r1));
		m0.addOptimizedTransition(new EpsilonTransition(r1));
		atn.clearDFA();
		return atn;
	}
}
