/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep branch coverage for {@link FlatCstTriviaBridge},
 * {@link FlatCstPackedCursor}, {@link FlatCstParserSupport},
 * {@link FlatCstRecoverySupport}, and {@link SoftKeywordSupport}.
 */
public class TestCovRuntimeCoreFlatSupportIter5 {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "' '" },
		new String[] { null, "A", "B", "WS" }
	);

	private static ATN buildSimpleParserAtn(ATNType type) {
		ATN atn = new ATN(type, 10);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		BasicBlockStartState opt = new BasicBlockStartState(); opt.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		opt.endState = end; end.startState = opt;
		atn.addState(start); atn.addState(opt); atn.addState(body); atn.addState(end); atn.addState(stop);
		atn.defineDecisionState(opt);
		start.addTransition(new EpsilonTransition(opt));
		opt.addTransition(new EpsilonTransition(body));
		opt.addTransition(new EpsilonTransition(end));
		body.addTransition(new AtomTransition(end, T_A));
		end.addTransition(new AtomTransition(stop, T_B));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	private static Parser newParser(TokenStream ts, final ATN atn) {
		Parser p = new Parser(ts) {
			@Override public ATN getATN() { return atn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "F.g4"; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p.removeErrorListeners();
		return p;
	}

	private static CommonTokenStream buildPackedStream(String text) {
		CharStream cs = CharStreams.fromString(text);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		TokenList list = cts.fastTokens;
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> srcPair =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs);
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			int tt = c == 'a' ? T_A : (c == 'b' ? T_B : T_WS);
			int ch = c == ' ' || c == '\n' ? Token.HIDDEN_CHANNEL : Token.DEFAULT_CHANNEL;
			list.appendPacked(srcPair, tt, ch, i, i, 1, i, null);
		}
		list.appendPacked(srcPair, Token.EOF, Token.DEFAULT_CHANNEL, text.length(), text.length() - 1, 1, text.length(), null);
		cts.p = 0;
		cts.fetchedEOF = true;
		return cts;
	}

	@Test
	public void testFlatCstTriviaBridgeMatrix() {
		CommonTokenStream packed = buildPackedStream("a b\na");
		final int[] visits = new int[1];
		FlatCstTriviaIndex.TriviaVisitor counter = new FlatCstTriviaIndex.TriviaVisitor() {
			@Override
			public void visit(int tokIdx, int type, int channel, int start, int stop) {
				visits[0]++;
			}
		};

		// 1. Packed fast paths vs chunks!=null / packedDeltaChunks!=null / size!=packedSize / OOB / non-packed
		int[] meta4 = new int[4];
		FlatCstTriviaBridge.readTokenMeta4(packed, 0, meta4);
		assertEquals(T_A, meta4[0]);
		FlatCstTriviaBridge.visitTriviaRange(packed, -1, 0, counter);
		assertEquals(0, visits[0]);
		FlatCstTriviaBridge.visitTriviaRange(packed, 0, 3, counter);
		assertEquals(3, visits[0]);

		// Force materialized chunk (list.chunks != null) -> hits false arm of list.chunks == null (L154, L201)
		// and existing != null in tokenStartCharIndex / tokenStopCharIndex / tokenContainsNewline (L114, L129, L239)
		assertEquals("a", packed.get(0).getText());
		assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(packed, 0));
		assertEquals(0, FlatCstTriviaBridge.tokenStopCharIndex(packed, 0));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(packed, 0));
		FlatCstTriviaBridge.readTokenMeta4(packed, 0, meta4);
		assertEquals(T_A, meta4[0]);
		FlatCstTriviaBridge.visitTriviaRange(packed, 0, 2, counter);
		assertEquals(5, visits[0]);

		// OOB & non-packed TokenStream (L66, L114, L129, L239, L244, L276)
		CommonToken negTok = new CommonToken(T_A, "a");
		negTok.setStartIndex(5);
		negTok.setStopIndex(2); // stop < start -> L244!
		CommonTokenStream nonPacked = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			negTok, new CommonToken(Token.EOF, "<EOF>")
		)));
		nonPacked.fill();
		assertEquals(0, FlatCstTriviaBridge.tokenChannelAt(nonPacked, 0));
		assertEquals(5, FlatCstTriviaBridge.tokenStartCharIndex(nonPacked, 0));
		assertEquals(2, FlatCstTriviaBridge.tokenStopCharIndex(nonPacked, 0));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(nonPacked, 0));
		FlatCstTriviaBridge.readTokenMeta4(nonPacked, 0, meta4);
		assertEquals(T_A, meta4[0]);

		// Packed token with stop < start (EOF token at index 5 in "a b\na") -> L244!
		CommonTokenStream packedFresh = buildPackedStream("a b\na");
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(packedFresh, 5));
		assertTrue(FlatCstTriviaBridge.tokenContainsNewline(packedFresh, 3)); // '\n'

		// Packed stream: test EVERY short-circuit arm of visitTriviaRange (L154) & readTokenMeta4 (L201) INDEPENDENTLY!
		CommonTokenStream pInd = buildPackedStream("a b\na");
		// (a) packedDeltaChunks != null while chunks == null
		pInd.fastTokens.packedDeltaChunks = new byte[1][];
		FlatCstTriviaBridge.visitTriviaRange(pInd, 0, 2, counter);
		FlatCstTriviaBridge.readTokenMeta4(pInd, 0, meta4);
		pInd.fastTokens.packedDeltaChunks = null;
		// (b) size != packedSize while chunks == null && packedDeltaChunks == null
		int savedPackedSize = pInd.fastTokens.packedSize;
		pInd.fastTokens.packedSize = 0;
		FlatCstTriviaBridge.visitTriviaRange(pInd, 0, 2, counter);
		FlatCstTriviaBridge.readTokenMeta4(pInd, 0, meta4);
		pInd.fastTokens.packedSize = savedPackedSize;
		// (c) hi > list.size in visitTriviaRange & index < 0 / index >= list.size in tokenChannelAt/Start/Stop/ContainsNewline/readTokenMeta4!
		try { FlatCstTriviaBridge.visitTriviaRange(pInd, 0, pInd.fastTokens.size + 1, counter); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenChannelAt(pInd, -1); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenChannelAt(pInd, pInd.fastTokens.size); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenStartCharIndex(pInd, -1); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenStartCharIndex(pInd, pInd.fastTokens.size); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenStopCharIndex(pInd, -1); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenStopCharIndex(pInd, pInd.fastTokens.size); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.readTokenMeta4(pInd, -1, meta4); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.readTokenMeta4(pInd, pInd.fastTokens.size, meta4); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenContainsNewline(pInd, -1); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		try { FlatCstTriviaBridge.tokenContainsNewline(pInd, pInd.fastTokens.size); fail(); } catch (IndexOutOfBoundsException expected) { assertNotNull(expected); }
		// (d) packed token with start < 0 (L244 second arm!)
		CommonTokenStream pNegStart = buildPackedStream("ab");
		pNegStart.fastTokens.packedMetaA[0][0] = (-1L << 32) | (2L << 16);
		pNegStart.fastTokens.packedMetaB[0] = new long[] { (0L << 32), 0L };
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(pNegStart, 0));

		// (e) isLexerIncrementalPure with atn == null (L351) & lexer ATN containing PredicateTransition (!isFastDFAEligible -> L514)!
		CharStream lexCs = CharStreams.fromString("ab");
		Lexer nullAtnLex = new Lexer(lexCs) {
			@Override public ATN getATN() { return null; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "N.g4"; }
		};
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(nullAtnLex));
		final ATN predLexAtn = new ATN(ATNType.LEXER, 10);
		TokensStartState pm0 = new TokensStartState();
		RuleStartState pr0 = new RuleStartState(); pr0.ruleIndex = 0;
		RuleStopState pstop = new RuleStopState(); pstop.ruleIndex = 0;
		pr0.stopState = pstop;
		predLexAtn.addState(pm0); predLexAtn.addState(pr0); predLexAtn.addState(pstop);
		predLexAtn.defineDecisionState(pm0); predLexAtn.modeToStartState.add(pm0);
		pm0.addTransition(new EpsilonTransition(pr0));
		pr0.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(pstop, 0, 0, false));
		predLexAtn.ruleToStartState = new RuleStartState[] { pr0 };
		predLexAtn.ruleToStopState = new RuleStopState[] { pstop };
		predLexAtn.ruleToTokenType = new int[] { T_A };
		predLexAtn.modeToDFA = new DFA[] { new DFA(pm0, 0) };
		Lexer predLex = new Lexer(lexCs) {
			@Override public ATN getATN() { return predLexAtn; }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		predLex.setInterpreter(new LexerATNSimulator(predLex, predLexAtn));
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(predLex));

		// charRangeContainsNewline / codePointRangeContainsNewline bounds (L276)
		CharStream cs = CharStreams.fromString("ab\nc");
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(null, 0, 1));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, -1, 1));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 2, 1));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 0, 99));
		assertTrue(FlatCstTriviaBridge.charRangeContainsNewline(cs, 0, 3));

		// isLexerIncrementalPure: atn.lexerActions == null (L351), interp == null (L514), !isFastDFAEligible (L514),
		// custom subclass hierarchy (L518)
		final ATN lexAtn = new ATN(ATNType.LEXER, 10);
		TokensStartState m0 = new TokensStartState();
		lexAtn.addState(m0); lexAtn.defineDecisionState(m0);
		lexAtn.modeToStartState.add(m0);
		lexAtn.lexerActions = null;
		Lexer bareLex = new Lexer(cs) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "L.g4"; }
		};
		bareLex.setInterpreter(null);
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(bareLex));
		// Pure subclass with fastDFAEligible true & null lexerActions -> hits L351 false arm!
		bareLex.setInterpreter(new LexerATNSimulator(bareLex, lexAtn));
		assertTrue(FlatCstTriviaBridge.isLexerIncrementalPure(bareLex));

		// isResilientErrorHandler (L388): ResilientErrorStrategy vs DefaultErrorStrategy
		Parser p = newParser(packed, buildSimpleParserAtn(ATNType.PARSER));
		p.setErrorHandler(new DefaultErrorStrategy());
		assertFalse(FlatCstTriviaBridge.isResilientErrorHandler(p));
		p.setErrorHandler(new ResilientErrorStrategy());
		assertTrue(FlatCstTriviaBridge.isResilientErrorHandler(p));
	}

	@Test
	public void testFlatCstPackedCursorParserAndRecoverySupportBranches() {
		ATN atn = buildSimpleParserAtn(ATNType.PARSER);
		CommonTokenStream cts = buildPackedStream("abab");
		Parser p = newParser(cts, atn);
		FlatCstParserSupport.SessionState st = FlatCstParserSupport.beginSession(p);
		try {
			// Prime cursor on page 0
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st));
			// 1. Invalidate via cachedLT1 != null and cachedLTMinus1 != null (L75, L104)
			cts.cachedLT1 = new CommonToken(T_A, "a");
			assertEquals(0, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
			cts.cachedLT1 = null;
			cts.cachedLTMinus1 = new CommonToken(T_A, "a");
			assertEquals(1, FlatCstPackedCursor.tryConsumePacked(p, cts, st));
			cts.cachedLTMinus1 = null;

			// 2. modCount mismatch & packedSize mismatch (L50, L52, L73, L75, L102, L104)
			st.curModCount = -999;
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st));
			st.curPackedSize = -1;
			assertEquals(2, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
			st.curModCount = -999;
			assertEquals(3, FlatCstPackedCursor.tryConsumePacked(p, cts, st));

			// 3. cur < 0 (p = -1) & cur >= size & off < 0 (cur < curPageBase) & independent bindPage arms (L50, L52, L75, L102, L104, L120, L146, L202)
			st.curPageBase = 2; // makes off = cur - curPageBase < 0 for cur == 1!
			cts.p = 1;
			assertEquals(T_B, FlatCstPackedCursor.fastLa1(cts, st));
			st.curPageBase = 2;
			cts.p = 1;
			assertEquals(1, FlatCstPackedCursor.tryConsumePacked(p, cts, st));
			// Independent bindPage & FlatCstParserSupport.tryMatchPacked/tryConsumePacked arms (packedDeltaChunks != null, size != packedSize)
			CommonTokenStream ctsInd = buildPackedStream("abab");
			Parser pInd2 = newParser(ctsInd, atn);
			ctsInd.fastTokens.packedDeltaChunks = new byte[1][];
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(pInd2, ctsInd, T_B));
			assertEquals(0, FlatCstParserSupport.tryConsumePacked(pInd2, ctsInd));
			ctsInd.fastTokens.packedDeltaChunks = null;
			int oldPs = ctsInd.fastTokens.packedSize;
			ctsInd.fastTokens.packedSize = 0;
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(pInd2, ctsInd, T_A));
			assertEquals(1, FlatCstParserSupport.tryConsumePacked(pInd2, ctsInd));
			ctsInd.fastTokens.packedSize = oldPs;
			// FlatCstPackedCursor.bindPage with cur < 0 & refreshAndTryConsume with cachedLT1 != null (L202)
			ctsInd.p = 0;
			ctsInd.cachedLT1 = new CommonToken(T_A, "a");
			FlatCstParserSupport.SessionState stInd = FlatCstParserSupport.beginSession(pInd2);
			assertEquals(0, FlatCstPackedCursor.tryConsumePacked(pInd2, ctsInd, stInd));
			FlatCstParserSupport.endSession(pInd2, stInd);
			ctsInd.cachedLT1 = null;

			cts.p = -1;
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st));
			cts.p = cts.fastTokens.size;
			assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
			assertEquals(-1, FlatCstPackedCursor.tryConsumePacked(p, cts, st));

			// 4. list.chunks != null while packedSize & modCount STILL match (hits FlatCstPackedCursor L52, L75, L104, L120!)
			CommonTokenStream ctsChunk = buildPackedStream("abab");
			Parser pChunk = newParser(ctsChunk, atn);
			FlatCstParserSupport.SessionState stCh = FlatCstParserSupport.beginSession(pChunk);
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(ctsChunk, stCh)); // binds page 0
			ctsChunk.fastTokens.chunks = new Token[1][]; // non-null chunks without changing modCount/packedSize!
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(ctsChunk, stCh));
			assertEquals(0, FlatCstPackedCursor.tryMatchPacked(pChunk, ctsChunk, stCh, T_A));
			assertEquals(1, FlatCstPackedCursor.tryConsumePacked(pChunk, ctsChunk, stCh));
			ctsChunk.fastTokens.chunks = null;
			ctsChunk.fastTokens.packedDeltaChunks = new byte[1][];
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(ctsChunk, stCh)); // bindPage packedDeltaChunks != null (L120)
			ctsChunk.fastTokens.packedDeltaChunks = null;
			ctsChunk.fastTokens.packedSize = 0;
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(ctsChunk, stCh)); // bindPage size != packedSize (L120)
			FlatCstParserSupport.endSession(pChunk, stCh);

			// Also FlatCstRecoverySupport.la1Slow with p >= 0 (L58, L72 false!) & p >= size (L63) + advancePackedSlow non-packed (L135)
			CommonTokenStream unp2 = buildPackedStream("ab");
			unp2.p = 0;
			assertEquals(T_A, FlatCstRecoverySupport.la1Slow(unp2, unp2));
			unp2.p = 99;
			assertEquals(Token.EOF, FlatCstRecoverySupport.la1Slow(unp2, unp2));
			CommonTokenStream objCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
				new CommonToken(T_A, "a"), new CommonToken(T_B, "b"), new CommonToken(Token.EOF, "<EOF>")
			)));
			objCts.fill();
			assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(objCts, objCts.fastTokens, 0, 1, 0, T_A));

			cts.p = 0;
			cts.get(0); // creates chunks != null
			assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st));
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, 0)); // ttype <= 0 (L266)
			p.reportMatchRequired = true;
			FlatCstParserSupport.reportMatchIfNeeded(p); // L588 first arm!
			p.reportMatchRequired = false;
			p.errorRecoveryMode = true;
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
			assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, cts));
			assertTrue(FlatCstParserSupport.isInErrorRecoveryMode(p));
			FlatCstParserSupport.reportMatchIfNeeded(p); // L588 second arm!
			p.errorRecoveryMode = false;
			p._parseListeners = Collections.emptyList();
			assertFalse(FlatCstParserSupport.hasParseListeners(p)); // L497 length == 0!
			p._parseListeners = null;

			// 5. FlatCstParserSupport: tokenTypeAt OOB, fastSyncProbe with summary == null (L652), tryFastSyncNoOp (L680, L703)
			try {
				FlatCstParserSupport.tokenTypeAt(cts, -1);
				fail("expected IOOBE");
			}
			catch (IndexOutOfBoundsException expected) {
				assertTrue(expected.getMessage().length() > 0);
			}
			try {
				FlatCstParserSupport.tokenTypeAt(cts, 999);
				fail("expected IOOBE");
			}
			catch (IndexOutOfBoundsException expected) {
				assertTrue(expected.getMessage().length() > 0);
			}
			ATN noSumAtn = buildSimpleParserAtn(ATNType.LEXER);
			Parser pNoSum = newParser(cts, noSumAtn);
			assertEquals(-1, FlatCstParserSupport.fastSyncProbe(pNoSum, noSumAtn.states.get(1).stateNumber, T_A));
			DefaultErrorStrategy des = new DefaultErrorStrategy();
			pNoSum.setErrorHandler(des);
			des.nextTokensContext = new ParserRuleContext();
			assertTrue(FlatCstParserSupport.tryFastSyncNoOp(pNoSum, noSumAtn.states.get(1).stateNumber));
			assertTrue(FlatCstParserSupport.isDirectPrecParserEligible(pNoSum));
			pNoSum.setErrorHandler(new DefaultErrorStrategy() {
				@Override public void sync(Parser recognizer) {}
			});
			pNoSum.addParseListener(new org.antlr.v4.runtime.tree.ParseTreeListener() {
				@Override public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode node) {}
				@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) {}
				@Override public void enterEveryRule(ParserRuleContext ctx) {}
				@Override public void exitEveryRule(ParserRuleContext ctx) {}
			});
			assertFalse(FlatCstParserSupport.isDirectPrecParserEligible(pNoSum));
			assertFalse(FlatCstParserSupport.tryFastSyncNoOp(pNoSum, noSumAtn.states.get(1).stateNumber));

			// 6. FlatCstRecoverySupport: estimateInitialNodeCap empty & null tokenSource (L31, L39),
			//    la1Slow with p == -1 & OOB (L58, L63, L72), advancePackedSlow consumed<0/mismatch/hidden EOF/non-packed (L107, L119, L135, L157)
			CommonTokenStream emptyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
				@Override public TokenSource getTokenSource() { return null; }
			};
			assertTrue(FlatCstRecoverySupport.estimateInitialNodeCap(emptyCts) > 0);
			CommonTokenStream unprimedCts = buildPackedStream("ab");
			unprimedCts.p = -1;
			assertEquals(T_A, FlatCstRecoverySupport.la1Slow(unprimedCts, unprimedCts));
			assertEquals(-1, FlatCstRecoverySupport.advancePackedSlow(unprimedCts, unprimedCts.fastTokens, -1, 0, 0, T_A)); // consumed < 0 (L107)
			assertEquals(-1, FlatCstRecoverySupport.advancePackedSlow(unprimedCts, unprimedCts.fastTokens, 99, 100, 0, T_A)); // consumed >= size (L107)
			CommonTokenStream hidEof = buildPackedStream("a ");
			// Put EOF on hidden channel at index 2 to hit L119 (typeAtFast == EOF on off-channel)!
			hidEof.fastTokens.packedMetaA[0][2] = (hidEof.fastTokens.packedMetaA[0][2] & ~(3L << TokenList.COMPACT_CHANNEL_SHIFT))
				| (1L << TokenList.COMPACT_CHANNEL_SHIFT);
			assertEquals(-1, FlatCstRecoverySupport.advancePackedSlow(hidEof, hidEof.fastTokens, 0, 1, 0, T_B)); // type mismatch (L107)
			assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(hidEof, hidEof.fastTokens, 0, 1, 0, T_A)); // scans over ' ' to hidden EOF!
			ParserRuleContext spine = new ParserRuleContext();
			spine.addChild(new TerminalNodeImpl(new CommonToken(T_A, "a")));
			FlatCstTriviaBridge.attachDelimiterOpenersToSpine(p, spine, cts, new int[] { 0 }, 0, new int[] { -1 });
			assertTrue(spine.children.size() >= 1);
		}
		finally {
			FlatCstParserSupport.endSession(p, st);
		}
	}

	@Test
	public void testSoftKeywordSupportDeepBranches() throws RecognitionException {
		ATN atn = buildSimpleParserAtn(ATNType.PARSER);

		// 1. isTextEqual with input.getText(...) returning null (L55) & start/stop >= n (L71)
		CharStream nullTextCs = new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 5; }
			@Override public String getSourceName() { return "null"; }
		};
		CommonToken tok = new CommonToken(org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, nullTextCs), T_A, 0, 0, 0);
		assertFalse(SoftKeywordSupport.textEqualsFromStream(tok, "a"));
		assertFalse(SoftKeywordSupport.textEqualsFromStream(new CommonToken(org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("a")), T_A, 0, 0, 5), "a"));
		assertFalse(SoftKeywordSupport.textEqualsFromStream(new CommonToken(org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("a")), T_A, 0, 5, 5), "a"));

		// 2. kw(parser, k, literal): k <= 0 (L174), non-CommonTokenStream (L174), CommonTokenStream subclass (L176),
		//    cts.tokens != cts.fastTokens (L176), k=1/k=2 hitting EOF or OOB (L187, L204, L209)
		CommonTokenStream packed = buildPackedStream("ab");
		Parser p = newParser(packed, atn);
		assertFalse(SoftKeywordSupport.kw(p, 0, "a"));
		assertTrue(SoftKeywordSupport.kw(p, 1, "a"));
		assertTrue(SoftKeywordSupport.kw(p, 2, "b"));
		assertFalse(SoftKeywordSupport.kw(p, 5, "a")); // hits EOF mid-scan (L204)!

		// Subclass of CommonTokenStream (isBaseStream == false -> L176 false arm) & cts.tokens != cts.fastTokens & OOB p!
		CommonTokenStream subCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		))) {};
		subCts.fill();
		p.setInputStream(subCts);
		assertTrue(SoftKeywordSupport.kw(p, 1, "a"));
		CommonTokenStream mutCts = buildPackedStream("ab");
		mutCts.tokens = new ArrayList<Token>(Arrays.<Token>asList(new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")));
		p.setInputStream(mutCts);
		assertTrue(SoftKeywordSupport.kw(p, 1, "a")); // cts.tokens != cts.fastTokens (L176)!
		CommonTokenStream oobCts = buildPackedStream("ab");
		oobCts.p = 99;
		p.setInputStream(oobCts);
		assertFalse(SoftKeywordSupport.kw(p, 1, "a")); // idx >= list.size (L187)!
		assertFalse(SoftKeywordSupport.kw(p, 2, "a")); // i >= list.size (L204, L209)!

		// Non-CommonTokenStream (UnbufferedTokenStream -> L174 false arm)
		UnbufferedTokenStream uts = new UnbufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		)));
		p.setInputStream(uts);
		assertTrue(SoftKeywordSupport.kw(p, 1, "a"));

		// matchKw with errorRecoveryMode == true (L224) & ResilientErrorStrategy (L252)
		CommonTokenStream packed2 = buildPackedStream("ab");
		Parser p2 = newParser(packed2, atn);
		p2.setErrorHandler(new ResilientErrorStrategy());
		p2._ctx = new ParserRuleContext();
		p2.setState(atn.states.get(0).stateNumber);
		p2.errorRecoveryMode = true;
		Token m1 = SoftKeywordSupport.matchKw(p2, atn.states.get(0).stateNumber, T_A, "a");
		assertEquals(T_A, m1.getType());
		// Mismatch under ResilientErrorStrategy -> hits L252!
		Token m2 = SoftKeywordSupport.matchKw(p2, atn.states.get(0).stateNumber, T_A, "expected_kw");
		assertEquals(T_A, m2.getType());
	}

	@Test
	public void testFlatSupportTriviaBridgeRecoveryAndPackedCursorEdgeBranches() throws RecognitionException {
		ATN atn = buildSimpleParserAtn(ATNType.PARSER);

		// 1. FlatCstTriviaBridge OOB, non-packed, chunks/delta/size mismatch, stop<start, null ATN & null interp (L66/114/129/154/201/239/244/276/351/473):
		CommonTokenStream packed = buildPackedStream("a b");
		// OOB negative & >= size on CommonTokenStream (fall back to tokens.get -> catch IOOBE on negative/huge, or wrap get):
		CommonTokenStream safeGetCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		))) {
			@Override public Token get(int i) { return (i >= 0 && i < size()) ? super.get(i) : null; }
		};
		safeGetCts.fill();
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, FlatCstTriviaBridge.tokenChannelAt(safeGetCts, -1)); // index < 0 (L66)
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, FlatCstTriviaBridge.tokenChannelAt(safeGetCts, 99)); // index >= size (L66)
		assertEquals(-1, FlatCstTriviaBridge.tokenStartCharIndex(safeGetCts, -1)); // L114
		assertEquals(-1, FlatCstTriviaBridge.tokenStartCharIndex(safeGetCts, 99)); // L114
		assertEquals(-1, FlatCstTriviaBridge.tokenStopCharIndex(safeGetCts, -1));  // L129
		assertEquals(-1, FlatCstTriviaBridge.tokenStopCharIndex(safeGetCts, 99));  // L129
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(safeGetCts, -1));     // L239
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(safeGetCts, 99));     // L239

		// visitTriviaRange (L154) & readTokenMeta4 (L201): hi > list.size, chunks != null, packedDeltaChunks != null, size != packedSize
		final int[] vCount = new int[1];
		org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex.TriviaVisitor counter =
			new org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex.TriviaVisitor() {
				@Override public void visit(int i, int t, int c, int s, int e) { vCount[0]++; }
			};
		int[] out4 = new int[4];
		packed.fastTokens.packedDeltaChunks = new byte[1][];
		FlatCstTriviaBridge.visitTriviaRange(packed, 0, 1, counter);
		FlatCstTriviaBridge.readTokenMeta4(packed, 0, out4);
		packed.fastTokens.packedDeltaChunks = null;
		int origPackedSz = packed.fastTokens.packedSize;
		packed.fastTokens.packedSize = 0;
		FlatCstTriviaBridge.visitTriviaRange(packed, 0, 1, counter);
		FlatCstTriviaBridge.readTokenMeta4(packed, 0, out4);
		packed.fastTokens.packedSize = origPackedSz;
		CommonTokenStream oobFallbackCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		))) {
			@Override public Token get(int i) { return (i >= 0 && i < size()) ? super.get(i) : new CommonToken(Token.EOF, "<EOF>"); }
		};
		oobFallbackCts.fill();
		FlatCstTriviaBridge.readTokenMeta4(oobFallbackCts, -1, out4); // index < 0 -> L201
		assertEquals(Token.EOF, out4[0]);
		FlatCstTriviaBridge.readTokenMeta4(oobFallbackCts, 99, out4); // index >= size -> L201
		assertEquals(Token.EOF, out4[0]);
		assertTrue(vCount[0] >= 2);

		// packed token with stop < start (zero-length token -> L244!) & charRangeContainsNewline stop >= size (L276)
		CommonTokenStream zeroLenPacked = buildPackedStream("a");
		// Replace slot 0's compact len (bits 29..36) with 0 so stop = start - 1 < start!
		zeroLenPacked.fastTokens.packedMetaA[0][0] &= ~(0xFFL << TokenList.COMPACT_LEN_SHIFT);
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(zeroLenPacked, 0)); // L244 stop < start!
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(CharStreams.fromString("ab"), 0, 99)); // L276 stop >= size!

		// isLosslessSource with lexer.getATN() == null (L351) & isLexerIncrementalPure with interp == null (L473)
		Lexer nullAtnLex = new Lexer(CharStreams.fromString("a")) {
			@Override public ATN getATN() { return null; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Null.g4"; }
		};
		nullAtnLex.setInterpreter(null);
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(nullAtnLex)); // interp == null (L473)!
		CommonTokenStream nullAtnCts = new CommonTokenStream(nullAtnLex);
		assertFalse(FlatCstTriviaBridge.isLosslessSource(nullAtnCts, 0)); // atn == null (L351)!

		// 2. FlatCstParserSupport remaining branches:
		//    - la1 & fastLa1 with p < 0 and p >= list.size (L179, L197)
		//    - tryMatchPacked with packedDeltaChunks != null and sz != packedSize (L275)
		//    - canReusePredictSpine with custom error listener & null interp & custom interp subclass (L497)
		//    - isDirectPrecParserEligible with _parseListeners == null & custom handler (L555)
		//    - reportMatchIfNeeded with BailErrorStrategy (reportMatchRequired==false && errorRecoveryMode==false -> L588)
		//    - installDeferredNextTokens with des == null, handler != des, and nextTokensContext != null (L680)
		CommonTokenStream pCts = buildPackedStream("ab");
		Parser p = newParser(pCts, atn);
		pCts.p = -1;
		assertEquals(T_A, FlatCstParserSupport.la1(pCts, pCts)); // L179 idx < 0
		pCts.p = -1;
		assertEquals(T_A, FlatCstParserSupport.fastLa1(pCts));   // L197 idx < 0!
		pCts.p = 99;
		assertEquals(Token.EOF, FlatCstParserSupport.la1(pCts, pCts)); // L179 idx >= size
		assertEquals(Token.EOF, FlatCstParserSupport.fastLa1(pCts));   // L197 idx >= size
		// Object-mode CommonTokenStream -> tryMatchPacked list.packedMode == false (L275)!
		CommonTokenStream objMatchCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>"))));
		objMatchCts.fill();
		assertEquals(0, FlatCstParserSupport.tryMatchPacked(p, objMatchCts, T_A));
		pCts.p = 0;
		pCts.fastTokens.packedDeltaChunks = new byte[1][];
		assertEquals(0, FlatCstParserSupport.tryMatchPacked(p, pCts, T_A)); // L275 packedDeltaChunks != null!
		pCts.fastTokens.packedDeltaChunks = null;
		pCts.p = 0;
		int origP = pCts.fastTokens.packedSize;
		pCts.fastTokens.packedSize = 0;
		assertEquals(0, FlatCstParserSupport.tryMatchPacked(p, pCts, T_A)); // L275 sz != packedSize!
		pCts.fastTokens.packedSize = origP;

		// canReusePredictSpine (L497)
		p.setInterpreter(null);
		assertFalse(FlatCstParserSupport.canReusePredictSpine(p));
		p.setInterpreter(new ParserATNSimulator(p, atn) {});
		assertFalse(FlatCstParserSupport.canReusePredictSpine(p));
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p.addErrorListener(new BaseErrorListener());
		assertFalse(FlatCstParserSupport.canReusePredictSpine(p));
		p.removeErrorListeners();
		assertTrue(FlatCstParserSupport.canReusePredictSpine(p));

		// isDirectPrecParserEligible (L555) & reportMatchIfNeeded (L588) & installDeferredNextTokens (L680)
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) {}
		});
		assertFalse(FlatCstParserSupport.isDirectPrecParserEligible(p)); // _parseListeners==null, handler!=fastDirectPrecHandler (L555)
		// Custom DefaultErrorStrategy subclass overriding only sync() has reportMatchRequired==false && errorRecoveryMode==false -> L588 false!
		p.fastNoReportMatchHandler = null;
		p.reportMatchRequired = false;
		p.errorRecoveryMode = false;
		FlatCstParserSupport.reportMatchIfNeeded(p);
		p.setErrorHandler(new BailErrorStrategy());
		assertTrue(FlatCstParserSupport.isDirectPrecParserEligible(p));
		FlatCstParserSupport.reportMatchIfNeeded(p);
		FlatCstParserSupport.installDeferredNextTokens(p, 0, ParserRuleContext.EMPTY); // fastErrorHandler == null (L680)
		DefaultErrorStrategy des = new DefaultErrorStrategy();
		p.setErrorHandler(des);
		p.fastErrorHandler = des;
		des.nextTokensContext = ParserRuleContext.EMPTY;
		FlatCstParserSupport.installDeferredNextTokens(p, 0, ParserRuleContext.EMPTY); // nextTokensContext != null (L680)
		p._errHandler = new BailErrorStrategy();
		FlatCstParserSupport.installDeferredNextTokens(p, 0, ParserRuleContext.EMPTY); // _errHandler != des (L680)
		p.setErrorHandler(des);

		// 3. FlatCstRecoverySupport remaining branches:
		//    - la1Slow p = -2 (< 0 and != -1 -> L63), currentTokenIndexSlow p >= 0 (L72)
		//    - advancePackedSlow: next pointing directly to hidden EOF (L119), unfilled packed refill (L135/L142),
		//      unfilled non-packed pullNextMatchIndex returning -1 (L157)
		//    - recoverInlineAndDrain with recordMissingAsError==false, t==null, and spine child non-Terminal/non-Error (L237/L240/L374)
		CommonTokenStream pRec = buildPackedStream("a ");
		pRec.p = 0;
		assertEquals(0, FlatCstRecoverySupport.currentTokenIndexSlow(pRec, pRec)); // L72 p != -1
		// Hidden EOF directly at index 1 so next=1 hits L119 (channelAtFast(1)!=0 && typeAtFast(1)==EOF)!
		CommonTokenStream hidDirect = buildPackedStream("a");
		hidDirect.fastTokens.packedMetaA[0][1] = (hidDirect.fastTokens.packedMetaA[0][1] & ~(3L << TokenList.COMPACT_CHANNEL_SHIFT))
			| (1L << TokenList.COMPACT_CHANNEL_SHIFT);
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(hidDirect, hidDirect.fastTokens, 0, 1, 0, T_A)); // L119!

		// Unfilled packed stream -> advancePackedSlow triggers CodePointTokenBatcher.appendPackedBatch refill (L135/L142)!
		LexerAtnTestBuilder lexBuilder = new LexerAtnTestBuilder();
		lexBuilder.literal(T_A, "a");
		lexBuilder.literal(T_B, "b");
		lexBuilder.literal(T_WS, " ");
		final ATN lexAtn = lexBuilder.build();
		Lexer unfillLex = new Lexer(CharStreams.fromString("a b a")) {
			{ setInterpreter(new LexerATNSimulator(this, lexAtn)); }
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return new String[] { "A", "B", "WS" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "U.g4"; }
		};
		CommonTokenStream unfillCts = new CommonTokenStream(unfillLex);
		unfillCts.LA(1);
		unfillCts.fetchedEOF = false;
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(unfillCts, unfillCts.fastTokens, 0, unfillCts.fastTokens.size, 0, 0));

		// Unfilled non-packed stream with empty TokenSource returning EOF -> pullNextMatchIndex (L157)
		CommonTokenStream emptyUnfilled = new CommonTokenStream(new TokenSource() {
			@Override public Token nextToken() { return new CommonToken(Token.EOF, "<EOF>"); }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "e"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		});
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(emptyUnfilled, emptyUnfilled.fastTokens, 0, 0, 0, 0));

		// recoverInlineAndDrain L237/L240/L374: custom handler returning null, synthetic, and adding a RuleContext child to spine!
		final FlatCstParserSupport.LeafSink noopSink = new FlatCstParserSupport.LeafSink() {
			@Override public void acceptToken(int tokenIndex) {}
			@Override public void acceptErrorToken(int tokenIndex) {}
			@Override public void acceptMissingToken(Token token) {}
		};
		Parser pDrain = newParser(pCts, atn);
		pDrain.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) {
				recognizer._ctx.addChild(new ParserRuleContext()); // neither ErrorNode nor TerminalNode -> L374!
				return null; // t == null -> L237 & L240!
			}
		});
		assertEquals(-1, FlatCstRecoverySupport.recoverInlineAndDrain(pDrain, new ParserRuleContext(), noopSink, true));
		pDrain.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) {
				CommonToken syn = new CommonToken(T_A, "<missing>");
				syn.setTokenIndex(-1);
				return syn;
			}
		});
		assertEquals(-1, FlatCstRecoverySupport.recoverInlineAndDrain(pDrain, new ParserRuleContext(), noopSink, false)); // recordMissingAsError==false (L237)!
		pDrain.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) {
				CommonToken real = new CommonToken(T_A, "a");
				real.setTokenIndex(0);
				recognizer._ctx.addChild(new TerminalNodeImpl(real)); // lastIdx becomes 0 >= 0 -> L240 false!
				return real;
			}
		});
		assertEquals(0, FlatCstRecoverySupport.recoverInlineAndDrain(pDrain, new ParserRuleContext(), noopSink, true));

		// 4. FlatCstPackedCursor L118 (bindPage cur < 0 & cur >= sz) & L144 (refreshAndLa1 idx >= size):
		CommonTokenStream curCts = buildPackedStream("ab");
		Parser curP = newParser(curCts, atn);
		FlatCstParserSupport.SessionState curSt = FlatCstParserSupport.beginSession(curP);
		try {
			curCts.p = 99;
			assertEquals(Token.EOF, FlatCstPackedCursor.fastLa1(curCts, curSt)); // idx >= size -> L144 & L118!
			curCts.p = -2;
			assertEquals(Token.EOF, FlatCstPackedCursor.tryMatchPacked(curP, curCts, curSt, T_A) == -1 ? Token.EOF : 0); // cur < 0 -> L118!
		}
		finally {
			FlatCstParserSupport.endSession(curP, curSt);
		}
	}
}
