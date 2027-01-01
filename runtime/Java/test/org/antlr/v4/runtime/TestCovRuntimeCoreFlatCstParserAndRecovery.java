/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link FlatCstParserSupport},
 * {@link FlatCstRecoverySupport}, and {@link FlatCstPackedCursor}.
 */
public class TestCovRuntimeCoreFlatCstParserAndRecovery {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "' '" },
		new String[] { null, "A", "B", "WS" });

	private static final class RecordingSink implements FlatCstParserSupport.LeafSink {
		final List<Integer> tokens = new ArrayList<Integer>();
		final List<Integer> errors = new ArrayList<Integer>();
		final List<Token> missing = new ArrayList<Token>();

		@Override public void acceptToken(int tokenIndex) { tokens.add(Integer.valueOf(tokenIndex)); }
		@Override public void acceptErrorToken(int tokenIndex) { errors.add(Integer.valueOf(tokenIndex)); }
		@Override public void acceptMissingToken(Token token) { missing.add(token); }
	}

	/**
	 * Parser ATN with:
	 * state 0: RuleStartState -> state 1 (BasicBlockStartState, decision 0, nullable: alt1=T_A -> state 3, alt2=epsilon -> state 3)
	 * state 2: Atom(T_A) -> state 3
	 * state 3: BlockEndState -> state 4 (Atom(T_B)) -> state 5 (PredicateTransition) -> state 6 (RuleStopState)
	 */
	private static ATN buildParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_WS);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState blk = new BasicBlockStartState();
		BasicState sA = new BasicState();
		BlockEndState blkEnd = new BlockEndState();
		BasicBlockStartState blkB = new BasicBlockStartState();
		BasicState sB = new BasicState();
		BlockEndState blkBEnd = new BlockEndState();
		BasicState sPred = new BasicState();
		RuleStopState stop = new RuleStopState();
		start.stopState = stop;
		blk.endState = blkEnd;
		blkB.endState = blkBEnd;
		ATNState[] all = new ATNState[] { start, blk, sA, blkEnd, blkB, sB, blkBEnd, sPred, stop };
		for (ATNState st : all) {
			st.stateNumber = atn.states.size();
			st.ruleIndex = 0;
			atn.addState(st);
		}
		blk.decision = 0;
		blkB.decision = 1;
		atn.decisionToState.add(blk);
		atn.decisionToState.add(blkB);

		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(sA));      // alt 1: T_A
		blk.addTransition(new EpsilonTransition(blkEnd));  // alt 2: epsilon (nullable!)
		sA.addTransition(new AtomTransition(blkEnd, T_A));
		blkEnd.addTransition(new EpsilonTransition(blkB));
		blkB.addTransition(new EpsilonTransition(sB));     // alt 1: T_B -> sPred -> blkBEnd
		blkB.addTransition(new EpsilonTransition(blkBEnd));// alt 2: epsilon (so blk can reach stop via epsilon without sPred!)
		sB.addTransition(new AtomTransition(sPred, T_B));
		sPred.addTransition(new PredicateTransition(blkBEnd, 0, 0, false));
		blkBEnd.addTransition(new EpsilonTransition(stop));

		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildSimpleLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, T_WS);
		atn.lexerActions = new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) };
		TokensStartState m0 = new TokensStartState();
		m0.stateNumber = 0;
		m0.ruleIndex = -1;
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);

		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];
		for (int i = 0; i < 3; i++) {
			starts[i] = new RuleStartState();
			stops[i] = new RuleStopState();
			starts[i].stopState = stops[i];
			starts[i].stateNumber = atn.states.size(); starts[i].ruleIndex = i; atn.addState(starts[i]);
			stops[i].stateNumber = atn.states.size(); stops[i].ruleIndex = i; atn.addState(stops[i]);
			m0.addTransition(new EpsilonTransition(starts[i]));
		}
		starts[0].addTransition(new AtomTransition(stops[0], 'a'));
		starts[1].addTransition(new AtomTransition(stops[1], 'b'));
		BasicState wsMid = new BasicState();
		wsMid.stateNumber = atn.states.size(); wsMid.ruleIndex = 2; atn.addState(wsMid);
		starts[2].addTransition(new AtomTransition(wsMid, ' '));
		wsMid.addTransition(new ActionTransition(stops[2], 2, 0, false));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { T_A, T_B, T_WS };
		atn.clearDFA();
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Lexer makeSimpleLexer(final ATN lexAtn, CharStream input) {
		return new Lexer(input) {
			{
				setInterpreter(new LexerATNSimulator(this, lexAtn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "A", "B", "WS" }; }
			@Override public String[] getTokenNames() { return new String[] { null, "'a'", "'b'", "' '" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "SimpleLex.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};
	}

	@SuppressWarnings("deprecation")
	private static Parser makeParser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String[] getTokenNames() { return new String[] { null, "'a'", "'b'", "' '" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Simple.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> makeToks(int... types) {
		List<Token> out = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			CommonToken ct = new CommonToken(t, t == T_A ? "a" : (t == T_B ? "b" : " "));
			if (t == T_WS) {
				ct.setChannel(Lexer.HIDDEN);
			}
			out.add(ct);
		}
		out.add(new CommonToken(Token.EOF, "<EOF>"));
		return out;
	}

	private static TokenStream customNonBufferedStream(final List<Token> list) {
		return new TokenStream() {
			int idx = 0;
			@Override public Token LT(int k) {
				if (k == -1) return idx > 0 ? list.get(idx - 1) : null;
				int p = idx + k - 1;
				return (p >= 0 && p < list.size()) ? list.get(p) : null;
			}
			@Override public Token get(int i) { return list.get(i); }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public String getText(Interval interval) { return ""; }
			@Override public String getText() { return ""; }
			@Override public String getText(RuleContext ctx) { return ""; }
			@Override public String getText(Object start, Object stop) { return ""; }
			@Override public void consume() { if (idx < list.size()) idx++; }
			@Override public int LA(int i) { Token t = LT(i); return t != null ? t.getType() : Token.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return idx; }
			@Override public void seek(int index) { idx = index; }
			@Override public int size() { return list.size(); }
			@Override public String getSourceName() { return "custom"; }
		};
	}

	@Test
	public void testStreamClassificationCapacityLookupsAndGenericFallback() {
		// asFastCommonStream: null, non-Common, subclass (isBaseStream=false), mutated tokens, valid
		assertNull(FlatCstParserSupport.asFastCommonStream(null));
		BufferedTokenStream btsOnly = new BufferedTokenStream(new ListTokenSource(makeToks(T_A)));
		assertNull(FlatCstParserSupport.asFastCommonStream(btsOnly));
		CommonTokenStream subCts = new CommonTokenStream(new ListTokenSource(makeToks(T_A))) { };
		assertNull(FlatCstParserSupport.asFastCommonStream(subCts));
		CommonTokenStream mutCts = new CommonTokenStream(new ListTokenSource(makeToks(T_A)));
		mutCts.tokens = new ArrayList<Token>(Collections.<Token>singletonList(new CommonToken(T_A, "a")));
		assertNull(FlatCstParserSupport.asFastCommonStream(mutCts));
		CommonTokenStream fastCts = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		assertSame(fastCts, FlatCstParserSupport.asFastCommonStream(fastCts));

		// estimateInitialNodeCap across all branches
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(null));
		TokenStream nonBuf = customNonBufferedStream(makeToks(T_A));
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(nonBuf));
		// Empty list with null CharStream
		CommonTokenStream noCs = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(noCs));
		// Empty list with Lexer CharStream: 0 chars, small (< 256), medium, huge (> 32768)
		ATN lexAtn = buildSimpleLexerAtn();
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(
			new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString("")))));
		assertEquals(256, FlatCstParserSupport.estimateInitialNodeCap(
			new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString("aaa")))));
		StringBuilder med = new StringBuilder();
		for (int i = 0; i < 1000; i++) med.append('a');
		assertEquals(564, FlatCstParserSupport.estimateInitialNodeCap(
			new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString(med.toString())))));
		StringBuilder huge = new StringBuilder();
		for (int i = 0; i < 70000; i++) huge.append('a');
		assertEquals(32768, FlatCstParserSupport.estimateInitialNodeCap(
			new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString(huge.toString())))));
		// Populated list: small (<= 64), medium, huge (>= 32768)
		fastCts.fill();
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(fastCts));
		CommonTokenStream medList = new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString(med.toString())));
		medList.fill();
		assertTrue(FlatCstParserSupport.estimateInitialNodeCap(medList) > 64);
		CommonTokenStream hugeList = new CommonTokenStream(makeSimpleLexer(lexAtn, CharStreams.fromString(huge.toString())));
		hugeList.fill();
		assertEquals(32768, FlatCstParserSupport.estimateInitialNodeCap(hugeList));

		// la1, fastLa1, currentTokenIndex, fastCurrentTokenIndex, ltMinus1Index, consumeGeneric, tokenTypeAt
		CommonTokenStream uninit = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		assertEquals(T_A, FlatCstParserSupport.la1(uninit, uninit)); // p == -1 -> la1Slow
		assertEquals(T_A, FlatCstParserSupport.la1(uninit, uninit)); // fast hit
		uninit.p = -1;
		assertEquals(T_A, FlatCstParserSupport.fastLa1(uninit));
		assertEquals(T_A, FlatCstParserSupport.fastLa1(uninit));
		uninit.p = -1;
		assertEquals(0, FlatCstParserSupport.currentTokenIndex(uninit, uninit));
		assertEquals(0, FlatCstParserSupport.currentTokenIndex(uninit, uninit));
		uninit.p = -1;
		assertEquals(0, FlatCstParserSupport.fastCurrentTokenIndex(uninit));
		assertEquals(0, FlatCstParserSupport.fastCurrentTokenIndex(uninit));
		assertEquals(-1, FlatCstParserSupport.ltMinus1Index(uninit, uninit));
		uninit.consume();
		assertEquals(0, FlatCstParserSupport.ltMinus1Index(uninit, uninit));

		// Non-buffered / null-token fallback paths
		TokenStream custom = customNonBufferedStream(makeToks(T_A));
		((CommonToken) custom.get(0)).setTokenIndex(0);
		((CommonToken) custom.get(1)).setTokenIndex(1);
		assertEquals(T_A, FlatCstParserSupport.la1(custom, null));
		assertEquals(0, FlatCstParserSupport.currentTokenIndex(custom, null));
		assertEquals(-1, FlatCstParserSupport.ltMinus1Index(custom, null));
		assertEquals(T_A, FlatCstParserSupport.tokenTypeAt(custom, 0));
		assertEquals(0, FlatCstParserSupport.consumeGeneric(custom)); // consumes T_A
		assertEquals(0, FlatCstParserSupport.ltMinus1Index(custom, null));
		assertEquals(1, FlatCstParserSupport.consumeGeneric(custom)); // on EOF -> does not consume past EOF
		TokenStream emptyCustom = customNonBufferedStream(Collections.<Token>emptyList());
		assertEquals(-1, FlatCstParserSupport.currentTokenIndex(emptyCustom, null));
		assertEquals(-1, FlatCstParserSupport.consumeGeneric(emptyCustom));
		assertEquals(T_A, FlatCstParserSupport.tokenTypeAt(fastCts, 0));
		assertEquals(T_A, FlatCstParserSupport.tokenTypeAt(mutCts, 0)); // tokens != fastTokens fallback
	}

	@Test
	public void testPackedMatchersAdvanceSlowAndPackedCursor() {
		ATN pAtn = buildParserAtn();
		ATN lAtn = buildSimpleLexerAtn();

		// 1. Packed lexer stream spanning > 256 tokens (crosses 256-slot page boundary + frontier refill + off-channel WS!)
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 270; i++) {
			sb.append(i % 2 == 0 ? 'a' : 'b');
			if (i == 254 || i == 255 || i == 260) {
				sb.append("   "); // off-channel whitespace forcing scanBufferedOnChannelIndex & frontier refill!
			}
		}
		CommonTokenStream packedCts = new CommonTokenStream(makeSimpleLexer(lAtn, CharStreams.fromString(sb.toString())));
		Parser p = makeParser(pAtn, packedCts);

		// Invalid p / ttype / errorRecoveryMode / custom error handler rejections
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, 0));
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, T_A)); // p == -1
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, packedCts));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, packedCts, T_A, T_B));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, packedCts, 0, 1L << T_A));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, 0, "a"));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, T_A, "a"));

		// Initialize via consumePacked (handles p == -1 setup)
		assertEquals(0, FlatCstParserSupport.consumePacked(packedCts));
		// Now p == 1 (T_B). Exercise tryMatchPacked, tryConsumePacked, tryMatchSet2Packed, tryMatchSetMaskPacked, tryMatchKwPacked
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, T_A)); // type mismatch
		assertEquals(1, FlatCstParserSupport.tryMatchPacked(p, packedCts, T_B));
		assertEquals(2, FlatCstParserSupport.tryMatchSet2Packed(p, packedCts, T_B, T_A));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, packedCts, T_A, T_WS)); // cur is T_B
		assertEquals(3, FlatCstParserSupport.tryMatchSetMaskPacked(p, packedCts, 0, (1L << T_B)));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, packedCts, 0, (1L << T_WS)));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, packedCts, 100, 1L)); // (d & ~0x3f) != 0
		assertEquals(4, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, T_A, "a"));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, T_B, "nope"));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, T_A, "b"));

		// Exercise cachedLT1 / cachedLTMinus1 invalidation inside advancePackedAt & advancePackedSlow
		packedCts.LT(1);
		packedCts.LT(-1);
		assertEquals(5, FlatCstParserSupport.tryConsumePacked(p, packedCts)); // hits advancePackedSlow clearing cachedLT1/LTMinus1!

		// Walk across the 256-slot page boundary & off-channel WS runs using FlatCstPackedCursor!
		FlatCstParserSupport.SessionState ss = FlatCstParserSupport.beginSession(p);
		try {
			FlatCstParserSupport.invalidateCursor(null);
			FlatCstParserSupport.invalidateCursor(ss);
			assertEquals(T_A, FlatCstParserSupport.fastLa1(packedCts, ss)); // binds page 0
			assertEquals(T_A, FlatCstParserSupport.fastLa1(packedCts, ss)); // cache hit
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, 0));
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_B)); // cached mismatch
			assertEquals(6, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_A));   // cached hit
			assertEquals(7, FlatCstParserSupport.tryConsumePacked(p, packedCts, ss));    // cached hit

			// Walk up to & past index 255 (crossing page 0 -> page 1, off-channel WS, and 256-token frontier refill!)
			while (FlatCstParserSupport.fastLa1(packedCts, ss) != Token.EOF) {
				int la = FlatCstParserSupport.fastLa1(packedCts, ss);
				if ((packedCts.p & 1) == 0) {
					assertTrue(FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, la) >= 0);
				}
				else {
					assertTrue(FlatCstParserSupport.tryConsumePacked(p, packedCts, ss) >= 0);
				}
			}
			// At EOF: tryMatchPacked/tryConsumePacked with cachedLT1 set and fetchedEOF == true
			packedCts.seek(0);
			FlatCstParserSupport.invalidateCursor(ss);
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_B)); // refreshAndTryMatch mismatch
			packedCts.LT(1); // set cachedLT1 to force refreshAndTryMatch -> advancePackedSlow!
			assertEquals(0, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_A));
			// Force modCount change & chunks materialization so cached page invalidates cleanly
			packedCts.fastTokens.get(0); // materializes chunks != null
			assertEquals(T_B, FlatCstParserSupport.fastLa1(packedCts, ss));
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_A)); // advancePackedSlow expectedType mismatch
			assertEquals(1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_B));  // advancePackedSlow expectedType match
			assertEquals(2, FlatCstParserSupport.tryConsumePacked(p, packedCts, ss));

			// Error recovery mode & non-default error handler gate all packed fast paths
			p.errorRecoveryMode = true;
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, packedCts, ss, T_B));
			assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, packedCts, ss));
			assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, packedCts, T_A, T_B));
			assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, packedCts, 0, 1L << T_B));
			assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, packedCts, T_B, "b"));
			p.errorRecoveryMode = false;

			// Non-packed ListTokenSource hitting pullNextMatchIndex in advancePackedSlow
			CommonTokenStream nonPacked = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_WS, T_WS, T_B)));
			nonPacked.LA(1);
			assertEquals(0, FlatCstParserSupport.tryConsumePacked(p, nonPacked));
			assertEquals(3, nonPacked.p);
			// Out-of-bounds p in FlatCstPackedCursor
			nonPacked.p = -1;
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, nonPacked, ss, T_A));
			assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, nonPacked, ss));
			assertEquals(T_A, FlatCstParserSupport.fastLa1(nonPacked, ss));
		}
		finally {
			FlatCstParserSupport.endSession(p, ss);
		}
	}

	@Test
	public void testSpineSyncRecoveryDrainAndParserSupportHelpers() {
		ATN atn = buildParserAtn();
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		Parser p = makeParser(atn, cts);

		// SpineContext create & reset, canReusePredictSpine, precedence stack, listeners, EOF flags
		ParserRuleContext sp1 = FlatCstParserSupport.createSpineContext(0, null, -1);
		FlatCstParserSupport.resetSpineContext(sp1, 0, null, 2);
		assertEquals(0, sp1.getRuleIndex());
		assertEquals(2, sp1.invokingState);

		assertTrue(FlatCstParserSupport.canReusePredictSpine(p)); // empty listeners + base ParserATNSimulator
		p.addErrorListener(new BaseErrorListener());
		assertFalse(FlatCstParserSupport.canReusePredictSpine(p));
		p.removeErrorListeners();
		p.setInterpreter(new ParserATNSimulator(p, atn) { });
		assertFalse(FlatCstParserSupport.canReusePredictSpine(p));
		p.setInterpreter(new ParserATNSimulator(p, atn));

		assertFalse(FlatCstParserSupport.hasParseListeners(p));
		assertTrue(FlatCstParserSupport.isDirectPrecParserEligible(p));
		assertTrue(FlatCstParserSupport.canDirectPrecSwitch(p));
		p.addParseListener(new org.antlr.v4.runtime.tree.ParseTreeListener() {
			@Override public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode n) {}
			@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode n) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {}
			@Override public void exitEveryRule(ParserRuleContext ctx) {}
		});
		assertTrue(FlatCstParserSupport.hasParseListeners(p));
		assertFalse(FlatCstParserSupport.isDirectPrecParserEligible(p));
		p.removeParseListeners();

		FlatCstParserSupport.SessionState ss = FlatCstParserSupport.beginSession(p);
		FlatCstParserSupport.pushPrecedence(p, 5);
		FlatCstParserSupport.pushPrecedence(p, 7);
		FlatCstParserSupport.popPrecedence(p);
		FlatCstParserSupport.markMatchedEOF(p);
		assertTrue(FlatCstParserSupport.isMatchedEOF(p));
		FlatCstParserSupport.endSession(p, ss); // restores precedence depth & matchedEOF!
		assertFalse(FlatCstParserSupport.isMatchedEOF(p));

		// lastConsumedTokenIndex: null, real token, EOF token
		p.lastConsumed = null;
		assertEquals(-1, FlatCstParserSupport.lastConsumedTokenIndex(p));
		CommonToken realTok = new CommonToken(T_A, "a");
		realTok.setTokenIndex(4);
		p.lastConsumed = realTok;
		assertEquals(4, FlatCstParserSupport.lastConsumedTokenIndex(p));
		CommonToken eofTok = new CommonToken(Token.EOF, "<EOF>");
		eofTok.setTokenIndex(9);
		p.lastConsumed = eofTok;
		assertEquals(-1, FlatCstParserSupport.lastConsumedTokenIndex(p));

		// reportMatchIfNeeded & isInErrorRecoveryMode (normal, errorRecoveryMode, custom reportMatchRequired handler)
		assertFalse(FlatCstParserSupport.isInErrorRecoveryMode(p));
		((DefaultErrorStrategy) p.getErrorHandler()).beginErrorCondition(p);
		assertTrue(FlatCstParserSupport.isInErrorRecoveryMode(p));
		FlatCstParserSupport.reportMatchIfNeeded(p);
		assertFalse(p.errorRecoveryMode);

		final boolean[] customInRec = new boolean[] { true };
		final int[] reportMatchCalls = new int[] { 0 };
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override public boolean inErrorRecoveryMode(Parser r) { return customInRec[0]; }
			@Override public void reportMatch(Parser r) { reportMatchCalls[0]++; super.reportMatch(r); }
		});
		assertTrue(FlatCstParserSupport.isInErrorRecoveryMode(p));
		FlatCstParserSupport.reportMatchIfNeeded(p);
		assertEquals(1, reportMatchCalls[0]);

		// fastSyncProbe, installDeferredNextTokens, tryFastSyncNoOp, canDeferSyncLa
		p.setErrorHandler(new BailErrorStrategy());
		assertEquals(2, FlatCstParserSupport.fastSyncProbe(p, 1, T_A)); // fastNoSyncHandler
		assertTrue(FlatCstParserSupport.tryFastSyncNoOp(p, 1));
		assertTrue(FlatCstParserSupport.canDeferSyncLa(p));

		DefaultErrorStrategy baseDes = new DefaultErrorStrategy();
		p.setErrorHandler(baseDes);
		assertEquals(1, FlatCstParserSupport.fastSyncProbe(p, 1, T_A)); // directly expected
		assertEquals(0, FlatCstParserSupport.fastSyncProbe(p, 1, T_WS)); // nullable epsilon -> latch deferred (0)
		assertTrue(FlatCstParserSupport.canDeferSyncLa(p));
		FlatCstParserSupport.installDeferredNextTokens(p, 1, sp1);
		assertSame(sp1, baseDes.nextTokensContext);
		assertEquals(2, FlatCstParserSupport.fastSyncProbe(p, 1, T_WS)); // already latched -> 2
		assertFalse(FlatCstParserSupport.canDeferSyncLa(p));
		assertEquals(1, FlatCstParserSupport.fastSyncProbe(p, 1, T_A)); // clears latch -> 1
		assertNull(baseDes.nextTokensContext);
		baseDes.errorRecoveryMode = true;
		assertEquals(2, FlatCstParserSupport.fastSyncProbe(p, 1, T_WS));
		baseDes.errorRecoveryMode = false;

		// Non-base DefaultErrorStrategy subclass -> fastSyncProbe returns -1 on probe==0, installDeferredNextTokens invokes onLatchNextTokens
		final int[] latchCalls = new int[1];
		DefaultErrorStrategy subDes = new DefaultErrorStrategy() {
			@Override protected void onLatchNextTokens(Parser r) { latchCalls[0]++; }
		};
		p.setErrorHandler(subDes);
		p.fastErrorHandler = subDes;
		assertEquals(-1, FlatCstParserSupport.fastSyncProbe(p, 1, T_WS));
		FlatCstParserSupport.installDeferredNextTokens(p, 1, sp1);
		assertEquals(1, latchCalls[0]);
		FlatCstParserSupport.installDeferredNextTokens(p, 1, sp1); // already set -> no-op
		assertEquals(1, latchCalls[0]);

		// tryFastSll & adaptivePredictWithSpine (first miss -> warm LL(1)/DFA hit)
		p.setErrorHandler(new DefaultErrorStrategy());
		assertEquals(0, FlatCstParserSupport.tryFastSll(p, 0));
		assertEquals(1, FlatCstParserSupport.adaptivePredictWithSpine(p, 0, sp1));
		assertEquals(1, FlatCstParserSupport.tryFastSll(p, 0));

		// Recovery drain helpers: syncAndDrain, syncChoiceMissAndDrain, recoverInlineAndDrain,
		// recoverExceptionAndDrain, throwNoViableAlt, throwFailedPredicate, matchKwAndDrain, drainSpineErrors
		CommonTokenStream errCts = new CommonTokenStream(new ListTokenSource(makeToks(T_WS, T_B, T_B)));
		Parser ep = makeParser(atn, errCts);
		ep.setState(2); // expects T_A, current is T_B (followed by T_B, not T_A) -> single-token insertion!
		RecordingSink sink = new RecordingSink();
		ParserRuleContext spine = FlatCstParserSupport.createSpineContext(0, null, -1);

		// recoverInlineAndDrain with recordMissingAsError=true (missing token) & false (set miss)
		FlatCstParserSupport.recoverInlineAndDrain(ep, spine, sink, true);
		assertEquals(1, sink.missing.size());
		ep.setState(2);
		RecordingSink sinkNoMiss = new RecordingSink();
		FlatCstParserSupport.recoverInlineAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), sinkNoMiss, false);
		assertTrue(sinkNoMiss.missing.isEmpty());

		// recoverInlineAndDrain returning a real token without adding a child to spine (hits else-if t.getTokenIndex() >= 0 && lastIdx < 0)
		CommonToken realRecTok = new CommonToken(T_A, "a"); realRecTok.setTokenIndex(2);
		CommonToken eofRecTok = new CommonToken(Token.EOF, "<EOF>"); eofRecTok.setTokenIndex(3);
		ep.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return realRecTok; }
		});
		RecordingSink sinkReal = new RecordingSink();
		assertEquals(2, FlatCstParserSupport.recoverInlineAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), sinkReal, true));
		assertEquals(Arrays.asList(Integer.valueOf(2)), sinkReal.tokens);
		ep.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return eofRecTok; }
		});
		RecordingSink sinkEof = new RecordingSink();
		assertEquals(-1, FlatCstParserSupport.recoverInlineAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), sinkEof, true));
		assertEquals(Arrays.asList(Integer.valueOf(3)), sinkEof.tokens);

		// syncAndDrain, syncChoiceMissAndDrain, matchKwAndDrain, throwNoViableAlt, throwFailedPredicate, recoverExceptionAndDrain
		ep.setErrorHandler(new DefaultErrorStrategy());
		ep.setState(1);
		FlatCstParserSupport.syncAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), new RecordingSink());
		FlatCstParserSupport.syncChoiceMissAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), new RecordingSink());
		FlatCstParserSupport.matchKwAndDrain(ep, 2, T_A, "a", FlatCstParserSupport.createSpineContext(0, null, -1), new RecordingSink());
		try {
			FlatCstParserSupport.throwNoViableAlt(ep, 1, FlatCstParserSupport.createSpineContext(0, null, -1));
			fail();
		}
		catch (NoViableAltException nve) {
			FlatCstParserSupport.recoverExceptionAndDrain(ep, nve, FlatCstParserSupport.createSpineContext(0, null, -1), new RecordingSink());
		}
		try {
			FlatCstParserSupport.throwFailedPredicate(ep, 7, "ok()", "custom msg", FlatCstParserSupport.createSpineContext(0, null, -1));
			fail();
		}
		catch (FailedPredicateException fpe) {
			assertTrue(fpe.getMessage().contains("custom msg"));
		}

		// Direct drainSpineErrors & drainChildren via ErrorNode / TerminalNode (real, EOF, missing idx=-1, null symbol)
		ParserRuleContext richSpine = FlatCstParserSupport.createSpineContext(0, null, -1);
		CommonToken errReal = new CommonToken(T_B, "b"); errReal.setTokenIndex(1);
		CommonToken errEof = new CommonToken(Token.EOF, "<EOF>"); errEof.setTokenIndex(2);
		CommonToken errMiss = new CommonToken(T_A, "<missing>"); errMiss.setTokenIndex(-1);
		CommonToken termReal = new CommonToken(T_A, "a"); termReal.setTokenIndex(3);
		CommonToken termEof = new CommonToken(Token.EOF, "<EOF>"); termEof.setTokenIndex(4);
		CommonToken termMiss = new CommonToken(T_B, "<missing>"); termMiss.setTokenIndex(-1);
		richSpine.addChild(new ErrorNodeImpl(errReal));
		richSpine.addChild(new ErrorNodeImpl(errEof));
		richSpine.addChild(new ErrorNodeImpl(errMiss));
		richSpine.addChild(new ErrorNodeImpl(null));
		richSpine.addChild(new TerminalNodeImpl(termReal));
		richSpine.addChild(new TerminalNodeImpl(termEof));
		richSpine.addChild(new TerminalNodeImpl(termMiss));
		richSpine.addChild(new TerminalNodeImpl(null));
		RecordingSink errOnly = new RecordingSink();
		FlatCstRecoverySupport.drainSpineErrors(richSpine, -1, errOnly);
		assertEquals(Arrays.asList(Integer.valueOf(1), Integer.valueOf(2)), errOnly.errors);
		assertEquals(1, errOnly.missing.size());

		// Trigger drainChildren over all 8 nodes via a no-op error handler in syncAndDrain
		ep.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				r._ctx.addChild(new ErrorNodeImpl(errReal));
				r._ctx.addChild(new ErrorNodeImpl(errEof));
				r._ctx.addChild(new ErrorNodeImpl(errMiss));
				r._ctx.addChild(new ErrorNodeImpl(null));
				r._ctx.addChild(new TerminalNodeImpl(termReal));
				r._ctx.addChild(new TerminalNodeImpl(termEof));
				r._ctx.addChild(new TerminalNodeImpl(termMiss));
				r._ctx.addChild(new TerminalNodeImpl(null));
			}
		});
		RecordingSink allSink = new RecordingSink();
		int lastReal = FlatCstRecoverySupport.syncAndDrain(ep, FlatCstParserSupport.createSpineContext(0, null, -1), allSink);
		assertEquals(3, lastReal);
		assertEquals(2, allSink.errors.size());
		assertEquals(2, allSink.tokens.size());
		assertEquals(2, allSink.missing.size());
	}
}
