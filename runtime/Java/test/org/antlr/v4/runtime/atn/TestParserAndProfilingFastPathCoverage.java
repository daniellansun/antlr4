/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenFactory;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenFactory;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted unit tests for {@link ProfilingATNSimulator} warm-SLL 1-token and
 * multi-token fast paths (including bit-identical {@link DecisionInfo} parity
 * and lazy {@link ProfilingATNSimulator#getCurrentState()}),
 * {@link ParserATNSimulator} 3-tier LL(1)/precedence/branchless-SLL/LL paths,
 * {@link BufferedTokenStream#fill()} alignment & exception safety, and
 * {@link CommonTokenStream#setTokenSource} cache refresh.
 */
public class TestParserAndProfilingFastPathCoverage {

	private static final class DummyParser extends Parser {
		private final ATN atn;

		DummyParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[]{"r0"}; }
		@Override public String getGrammarFileName() { return "Dummy.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class SlowOnlyProfiler extends ProfilingATNSimulator {
		SlowOnlyProfiler(Parser parser) {
			super(parser);
		}
	}

	private static ATN buildSimpleParserAtn(boolean precedence, boolean sllDecision) {
		ATN atn = new ATN(ATNType.PARSER, 16);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		r0.isPrecedenceRule = precedence;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0.stopState = r0Stop;
		DecisionState dec;
		if (precedence) {
			StarLoopEntryState sle = new StarLoopEntryState();
			sle.precedenceRuleDecision = true;
			dec = sle;
		}
		else {
			dec = new BasicBlockStartState();
		}
		dec.ruleIndex = 0;
		dec.sll = sllDecision;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2b = new BasicState(); a2b.ruleIndex = 0;
		atn.addState(r0);
		atn.addState(dec);
		atn.addState(a1);
		atn.addState(a2);
		atn.addState(a2b);
		atn.addState(r0Stop);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		// Alt 1: token 1, then token 3
		a1.addTransition(new AtomTransition(r0Stop, 1));
		// Alt 2: token 2, then token 3 (or token 1 then token 4)
		a2.addTransition(new AtomTransition(a2b, 2));
		a2b.addTransition(new AtomTransition(r0Stop, 3));
		atn.ruleToStartState = new RuleStartState[]{r0};
		atn.ruleToStopState = new RuleStopState[]{r0Stop};
		atn.defineDecisionState(dec);
		atn.clearDFA();
		return atn;
	}

	private static DFAState makeMidState(DFA dfa, int uniqueStateNum) {
		ATNConfigSet cfgs = new ATNConfigSet();
		BasicState st = new BasicState();
		st.stateNumber = uniqueStateNum;
		cfgs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		return dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs.clone(true)));
	}

	private static DFAState makeAcceptState(DFA dfa, int alt, boolean conflicted, boolean predicated) {
		ATNConfigSet cfgs = new ATNConfigSet();
		BasicState st = new BasicState();
		st.stateNumber = 50 + alt + (conflicted ? 100 : 0) + (predicated ? 200 : 0);
		cfgs.add(ATNConfig.create(st, alt, PredictionContext.EMPTY_LOCAL));
		if (conflicted) {
			BasicState st2 = new BasicState();
			st2.stateNumber = 70 + alt;
			cfgs.add(ATNConfig.create(st2, alt + 1, PredictionContext.EMPTY_LOCAL));
			java.util.BitSet bs = new java.util.BitSet();
			bs.set(alt);
			bs.set(alt + 1);
			cfgs.setConflictInfo(new ConflictInfo(bs, false));
		}
		ATNConfigSet ro = cfgs.clone(true);
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), ro);
		s.setAcceptState(new AcceptStateInfo(alt));
		if (predicated) {
			s.predicates = new DFAState.PredPrediction[]{
				new DFAState.PredPrediction(SemanticContext.NONE, alt)
			};
		}
		return dfa.addState(s);
	}

	private static CommonTokenStream streamOf(int... typesAndChannels) {
		java.util.List<Token> toks = new java.util.ArrayList<Token>();
		for (int i = 0; i < typesAndChannels.length; i += 2) {
			CommonToken ct = new CommonToken(typesAndChannels[i], "t" + i);
			ct.setChannel(typesAndChannels[i + 1]);
			toks.add(ct);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		toks.add(eof);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	@Test
	public void testProfilingATNSimulatorWarmSllOneAndMultiTokenParityAndLazyState() {
		ATN atn = buildSimpleParserAtn(false, false);
		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = makeMidState(dfa, 10);
		DFAState acc1 = makeAcceptState(dfa, 1, false, false);
		DFAState mid2 = makeMidState(dfa, 11);
		DFAState acc2 = makeAcceptState(dfa, 2, false, false);
		DFAState accConflict = makeAcceptState(dfa, 1, true, false);
		DFAState accPred = makeAcceptState(dfa, 2, false, true);
		DFAState midConflict = makeMidState(dfa, 12);
		DFAState midPred = makeMidState(dfa, 13);
		DFAState midErr = makeMidState(dfa, 14);

		s0.setTarget(1, acc1);
		s0.setTarget(2, mid2);
		mid2.setTarget(3, acc2);
		s0.setTarget(4, accConflict);
		s0.setTarget(5, accPred);
		s0.setTarget(6, midConflict);
		midConflict.setTarget(3, accConflict);
		s0.setTarget(7, midPred);
		midPred.setTarget(3, accPred);
		s0.setTarget(8, midErr);
		midErr.setTarget(3, ATNSimulator.ERROR);
		s0.setTarget(9, ATNSimulator.ERROR);
		dfa.s0.set(s0);

		// Hidden tokens between token 2 and token 3 verify SLL_k == bufIdx - startIndex + 1!
		CommonTokenStream fastStream = streamOf(
			1, 0,
			2, 0, 99, 1, 99, 1, 3, 0,
			4, 0,
			6, 0, 3, 0
		);
		CommonTokenStream slowStream = streamOf(
			1, 0,
			2, 0, 99, 1, 99, 1, 3, 0,
			4, 0,
			6, 0, 3, 0
		);

		DummyParser pFast = new DummyParser(atn, fastStream);
		ProfilingATNSimulator fastProf = new ProfilingATNSimulator(pFast);
		fastProf.setPredictionMode(PredictionMode.SLL);
		pFast.setInterpreter(fastProf);

		DummyParser pSlow = new DummyParser(atn, slowStream);
		SlowOnlyProfiler slowProf = new SlowOnlyProfiler(pSlow);
		slowProf.setPredictionMode(PredictionMode.SLL);
		pSlow.setInterpreter(slowProf);

		ParserRuleContext ctx = ParserRuleContext.emptyContext();

		// 1-token accept (k=1) — also verify currentDecision == -1 matches adaptivePredictSlow postcondition
		assertEquals(1, fastProf.adaptivePredict(fastStream, 0, ctx));
		assertEquals(-1, fastProf.currentDecision);
		assertEquals(1, slowProf.adaptivePredict(slowStream, 0, ctx));
		// Lazy getCurrentState materialization + cached return on 2nd call
		SimulatorState st1 = fastProf.getCurrentState();
		assertNotNull(st1);
		assertSame(acc1, st1.s0);
		assertSame(st1, fastProf.getCurrentState());

		// Advance to multi-token (2, hidden, hidden, 3 -> k=4!)
		fastStream.consume();
		slowStream.consume();
		assertEquals(2, fastProf.adaptivePredict(fastStream, 0, ctx));
		assertEquals(2, slowProf.adaptivePredict(slowStream, 0, ctx));
		assertSame(acc2, fastProf.getCurrentState().s0);

		// Advance to conflicted 1-token (token 4) in SLL mode -> fast accept alt 1
		fastStream.consume(); fastStream.consume();
		slowStream.consume(); slowStream.consume();
		assertEquals(1, fastProf.adaptivePredict(fastStream, 0, ctx));
		assertEquals(1, slowProf.adaptivePredict(slowStream, 0, ctx));

		// Advance to conflicted multi-token (token 6, 3) in SLL mode -> fast accept alt 1
		fastStream.consume();
		slowStream.consume();
		assertEquals(1, fastProf.adaptivePredict(fastStream, 0, ctx));
		assertEquals(1, slowProf.adaptivePredict(slowStream, 0, ctx));

		// Verify bit-identical DecisionInfo counters between fast and slow profilers!
		DecisionInfo fi = fastProf.getDecisionInfo()[0];
		DecisionInfo si = slowProf.getDecisionInfo()[0];
		assertEquals(si.invocations, fi.invocations);
		assertEquals(si.SLL_DFATransitions, fi.SLL_DFATransitions);
		assertEquals(si.SLL_TotalLook, fi.SLL_TotalLook);
		assertEquals(si.SLL_MinLook, fi.SLL_MinLook);
		assertEquals(si.SLL_MaxLook, fi.SLL_MaxLook);
		assertEquals(si.SLL_MaxLookEvent.startIndex, fi.SLL_MaxLookEvent.startIndex);
		assertEquals(si.SLL_MaxLookEvent.stopIndex, fi.SLL_MaxLookEvent.stopIndex);

		// Exercise LL conflict bailout, predicated 1-token & multi-token bailouts, ERROR/EOF bailouts,
		// null outerContext (getCurrentState -> emptyContext), and guard bypasses (force_global_context, LL_EXACT_AMBIG_DETECTION, optimize_ll1, non-CommonTokenStream)
		fastProf.setPredictionMode(PredictionMode.LL);
		CommonTokenStream sConf = streamOf(4, 0);
		assertEquals(1, fastProf.adaptivePredict(sConf, 0, null)); // null outerContext -> allowConflictMask = -1!
		assertNotNull(fastProf.getCurrentState());

		CommonTokenStream sPred1 = streamOf(5, 0);
		assertEquals(2, fastProf.adaptivePredict(sPred1, 0, ctx));

		CommonTokenStream sPred2 = streamOf(7, 0, 3, 0);
		assertEquals(2, fastProf.adaptivePredict(sPred2, 0, ctx));

		// Multi-token hitting EOF (token 2 followed immediately by EOF)
		CommonTokenStream sEof = streamOf(2, 0);
		sEof.consume(); // now at EOF -> s0.getTarget(EOF) == null -> bailout cleanly
		try {
			fastProf.adaptivePredict(sEof, 0, ctx);
			fail("Expected NoViableAltException on EOF");
		}
		catch (NoViableAltException expected) {
			// no viable alt on EOF
		}

		// Multi-token ERROR target bailout in tryProfileWarmSllMulti (token 8 -> midErr -> token 3 ERROR)
		try {
			fastProf.adaptivePredict(streamOf(8, 0, 3, 0), 0, ctx);
			fail("Expected NoViableAltException on ERROR target");
		}
		catch (NoViableAltException expected) {
			// expected from adaptivePredictSlow
		}

		// Non-CommonTokenStream (BufferedTokenStream) bypasses fast path
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		bts.fill();
		assertEquals(1, fastProf.adaptivePredict(bts, 0, ctx));

		// Precedence DFA profiling fast path
		ATN precAtn = buildSimpleParserAtn(true, false);
		DFA pDfa = precAtn.decisionToDFA[0];
		DFAState ps0 = pDfa.addState(new DFAState(pDfa.getEmptyEdgeMap(), pDfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true)));
		DFAState pAcc = makeAcceptState(pDfa, 1, false, false);
		ps0.setTarget(1, pAcc);
		pDfa.setPrecedenceStartState(0, false, ps0);
		CommonTokenStream pStream = streamOf(1, 0);
		DummyParser precParser = new DummyParser(precAtn, pStream);
		ProfilingATNSimulator precProf = new ProfilingATNSimulator(precParser);
		precParser.setInterpreter(precProf);
		assertEquals(1, precProf.adaptivePredict(pStream, 0, ctx));

		// Bypass guards: LL_EXACT_AMBIG_DETECTION, force_global_context, optimize_ll1
		precProf.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, precProf.adaptivePredict(pStream, 0, ctx));
		precProf.setPredictionMode(PredictionMode.LL);
		precProf.optimize_ll1 = true;
		assertEquals(1, precProf.adaptivePredict(pStream, 0, ctx));
	}

	@Test
	public void testParserATNSimulatorOverflowBranchlessSllAndLlTransitions() {
		ATN atn = buildSimpleParserAtn(false, false);
		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = makeMidState(dfa, 20);
		DFAState accConf = makeAcceptState(dfa, 1, true, false);
		DFAState mid = makeMidState(dfa, 21);
		s0.setTarget(1, accConf);
		s0.setTarget(2, mid);
		mid.setTarget(3, accConf);
		dfa.s0.set(s0);

		CommonTokenStream cts = streamOf(1, 0, 2, 0, 3, 0);
		DummyParser parser = new DummyParser(atn, cts);
		ParserATNSimulator sim = parser.getInterpreter();
		ParserRuleContext ctx = ParserRuleContext.emptyContext();

		// 1. SLL mode -> branchless mask -1 accepts conflicted 1-token and multi-token directly
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		cts.consume();
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));

		// 2. Switch to LL mode -> branchless mask 0 routes conflicted state cleanly without deopt; null outerContext -> mask -1
		sim.setPredictionMode(PredictionMode.LL);
		cts.seek(0);
		assertEquals(1, sim.adaptivePredict(cts, 0, null));

		// 3. Populate ll1Overflow to cover adaptivePredictAfterLl1Cold hit, miss->warmS0, and miss->warmS0==null
		atn.putLl1Overflow(0, 1, 1);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx)); // overflow hit
		cts.consume(); // token 2 -> overflow miss -> warmS0 -> execDFASllWarm
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		// Clear s0 so overflow miss hits warmS0 == null -> adaptivePredictSlow
		dfa.s0.set(null);
		cts.seek(0);
		atn.ll1Overflow.clear();
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
	}

	@Test
	public void testBufferedFillAlignedExceptionAndCommonTokenStreamSetTokenSource() {
		// 1. BufferedTokenStream.fill() when tokenSource throws mid-fill initializes p via finally
		final int[] calls = {0};
		TokenSource failingSource = new TokenSource() {
			@Override
			public Token nextToken() {
				if (calls[0]++ == 0) {
					return new CommonToken(1, "ok");
				}
				throw new IllegalStateException("boom");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "fail"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		BufferedTokenStream bts = new BufferedTokenStream(failingSource);
		boolean threw = false;
		try {
			bts.fill();
		}
		catch (IllegalStateException ex) {
			threw = true;
		}
		assertTrue(threw);
		assertEquals(0, bts.index());
		assertEquals(1, bts.get(0).getType());

		// 1b. CommonTokenStream.fill() when tokenSource throws after buffering ONLY off-channel tokens:
		//     finally MUST NOT re-invoke tokenSource.nextToken() or mask the original exception!
		final int[] hiddenCalls = {0};
		TokenSource failingHiddenSource = new TokenSource() {
			@Override
			public Token nextToken() {
				int call = hiddenCalls[0]++;
				if (call == 0) {
					CommonToken hidden = new CommonToken(99, " ");
					hidden.setChannel(Token.HIDDEN_CHANNEL);
					return hidden;
				}
				if (call == 1) {
					throw new IllegalStateException("boom-original");
				}
				throw new AssertionError("fill() finally must NOT re-invoke tokenSource.nextToken()");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "fail-hidden"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		CommonTokenStream ctsFailHidden = new CommonTokenStream(failingHiddenSource);
		try {
			ctsFailHidden.fill();
			fail("Expected IllegalStateException from failingHiddenSource");
		}
		catch (IllegalStateException ex) {
			assertEquals("boom-original", ex.getMessage());
		}
		assertEquals("nextToken() must be invoked exactly twice (never re-entered in finally)", 2, hiddenCalls[0]);
		assertEquals(-1, ctsFailHidden.index());
		assertEquals(1, ctsFailHidden.size());

		// 1c. CommonTokenStream.fill() throwing after [HIDDEN, ON_CHANNEL] sets p = 1 without re-invoking nextToken()
		final int[] mixedCalls = {0};
		TokenSource failingMixedSource = new TokenSource() {
			@Override
			public Token nextToken() {
				int call = mixedCalls[0]++;
				if (call == 0) {
					CommonToken hidden = new CommonToken(99, " ");
					hidden.setChannel(Token.HIDDEN_CHANNEL);
					return hidden;
				}
				if (call == 1) {
					return new CommonToken(1, "on");
				}
				if (call == 2) {
					throw new IllegalStateException("boom-mixed");
				}
				throw new AssertionError("fill() finally must NOT re-invoke tokenSource.nextToken()");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "fail-mixed"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		CommonTokenStream ctsFailMixed = new CommonTokenStream(failingMixedSource);
		try {
			ctsFailMixed.fill();
			fail("Expected IllegalStateException from failingMixedSource");
		}
		catch (IllegalStateException ex) {
			assertEquals("boom-mixed", ex.getMessage());
		}
		assertEquals(3, mixedCalls[0]);
		assertEquals(1, ctsFailMixed.index());

		// 2. BufferedTokenStream.fill() on already-initialized stream (> 1024 tokens exercises loop continuation in fill())
		java.util.List<Token> many = new java.util.ArrayList<Token>(1100);
		for (int i = 0; i < 1050; i++) {
			many.add(new CommonToken(1, "x"));
		}
		many.add(new CommonToken(Token.EOF, "<EOF>"));
		BufferedTokenStream preInit = new BufferedTokenStream(new ListTokenSource(many));
		assertEquals(1, preInit.LA(1)); // sets p = 0 so fill() takes non-aligned path
		preInit.fill();
		assertEquals(1051, preInit.size());

		// 3. CommonTokenStream.setTokenSource refreshes fastPackedLexer (Lexer -> ListTokenSource -> Lexer with custom factory)
		ATN lexAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState ms = new TokensStartState();
		lexAtn.addState(ms);
		lexAtn.modeToStartState.add(ms);
		RuleStartState r0s = new RuleStartState(); r0s.ruleIndex = 0;
		RuleStopState r0e = new RuleStopState(); r0e.ruleIndex = 0;
		r0s.stopState = r0e;
		BasicState mid = new BasicState(); mid.ruleIndex = 0;
		lexAtn.addState(r0s); lexAtn.addState(mid); lexAtn.addState(r0e);
		r0s.addTransition(new AtomTransition(mid, 'a'));
		mid.addTransition(new EpsilonTransition(r0e));
		ms.addTransition(new EpsilonTransition(r0s));
		lexAtn.ruleToStartState = new RuleStartState[]{r0s};
		lexAtn.ruleToStopState = new RuleStopState[]{r0e};
		lexAtn.ruleToTokenType = new int[]{1};
		lexAtn.defineDecisionState(ms);
		lexAtn.modeToDFA = new DFA[]{new DFA(ms, 0)};

		Vocabulary vocab = new VocabularyImpl(new String[]{null, null}, new String[]{null, "A"});
		Lexer lex1 = new LexerInterpreter("A.g4", vocab, Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"), lexAtn, CharStreams.fromString("aaa"));
		CommonTokenStream cts = new CommonTokenStream(lex1);
		assertEquals(1, cts.LA(1));
		cts.consume();

		// Swap to non-Lexer TokenSource
		cts.setTokenSource(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(Token.EOF, ""))));
		assertEquals(1, cts.LA(1));

		// Swap back to Lexer with non-default TokenFactory (exercises isDirectPackedRuntimeReady() == false branch)
		Lexer lex2 = new LexerInterpreter("A.g4", vocab, Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"), lexAtn, CharStreams.fromString("aa"));
		lex2.setTokenFactory(new CommonTokenFactory(true));
		cts.setTokenSource(lex2);
		assertEquals(1, cts.LA(1));
		assertEquals(1, cts.LA(2));
		cts.consume();
		assertEquals(1, cts.LA(1));
	}

	@Test
	public void testProfilingAndParserWarmSllEdgeCasesAndMinLookShrink() {
		ATN atn = buildSimpleParserAtn(false, false);
		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = makeMidState(dfa, 30);
		DFAState midA = makeMidState(dfa, 31);
		DFAState midB = makeMidState(dfa, 32);
		DFAState midConf = makeMidState(dfa, 33);
		DFAState midEof = makeMidState(dfa, 34);
		DFAState acc1 = makeAcceptState(dfa, 1, false, false);
		DFAState acc2 = makeAcceptState(dfa, 2, false, false);
		DFAState accConf = makeAcceptState(dfa, 1, true, false);

		s0.setTarget(1, acc1);
		s0.setTarget(2, midA);
		midA.setTarget(3, acc2);
		midA.setTarget(4, midB);
		midB.setTarget(3, acc2);
		s0.setTarget(6, midConf);
		midConf.setTarget(3, accConf);
		s0.setTarget(IntStream.EOF, midEof);
		midEof.setTarget(IntStream.EOF, acc1);
		dfa.s0.set(s0);

		// 1. Fresh profiler: SLL_MinLook starts at 0 -> 4 (hidden tokens), then shrinks to 2, then 3-token loop (L261),
		//    then switches SLL -> LL on unconflicted multi-token (hits userWantsCtxSensitive flip at L238),
		//    then LL conflict bailout in tryProfileWarmSllMulti (L232).
		CommonTokenStream cts = streamOf(
			2, 0, 99, 1, 99, 1, 3, 0,
			2, 0, 3, 0,
			2, 0, 4, 0, 3, 0,
			6, 0, 3, 0
		);
		DummyParser p = new DummyParser(atn, cts);
		ProfilingATNSimulator prof = new ProfilingATNSimulator(p);
		prof.setPredictionMode(PredictionMode.SLL);
		p.setInterpreter(prof);
		ParserRuleContext ctx = ParserRuleContext.emptyContext();

		assertEquals(2, prof.adaptivePredict(cts, 0, ctx)); // SLL_MinLook 0 -> 4
		assertEquals(4, prof.getDecisionInfo()[0].SLL_MinLook);
		cts.consume(); cts.consume(); // advance to (2, 3)
		assertEquals(2, prof.adaptivePredict(cts, 0, ctx)); // SLL_MinLook 4 -> 2
		assertEquals(2, prof.getDecisionInfo()[0].SLL_MinLook);

		// Switch to LL: unconflicted 3-token chain (2, 4, 3) exercises multi-loop (L261) + userWantsCtxSensitive flip (L238)
		prof.setPredictionMode(PredictionMode.LL);
		cts.consume(); cts.consume(); // advance to (2, 4, 3)
		assertEquals(2, prof.adaptivePredict(cts, 0, ctx));

		// Conflicted multi-token (6, 3) in LL mode bails out at tryProfileWarmSllMulti -> slow path
		cts.consume(); cts.consume(); cts.consume(); // advance to (6, 3)
		try {
			prof.adaptivePredict(cts, 0, ctx);
			fail("Expected NoViableAltException on synthetic conflicted ATN");
		}
		catch (NoViableAltException expected) {
			// slow path reports NoViableAlt on synthetic ATN
		}

		// 2. tryProfileWarmSll: decision < 0 / out-of-bounds, t == EOF in tryProfileWarmSllMulti, packed < 0L
		try {
			prof.adaptivePredict(cts, -1, ctx);
			fail("Expected ArrayIndexOutOfBoundsException for decision=-1");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			// expected from adaptivePredictSlow
		}
		try {
			prof.adaptivePredict(cts, 99, ctx);
			fail("Expected ArrayIndexOutOfBoundsException for out-of-bounds decision");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			// expected from adaptivePredictSlow
		}
		CommonTokenStream eofStream = streamOf();
		assertEquals(1, prof.adaptivePredict(eofStream, 0, ctx)); // s0 -EOF-> midEof -> L210 bailout -> slow path accepts 1

		// Custom non-CommonToken token forces CommonTokenStream.nextOnChannelIndexAndType -> -1L (L214 & ParserATNSimulator L954)
		final CommonToken customSecond = new CommonToken(3, "c3") { };
		CommonTokenStream customStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(2, "t2"), customSecond, new CommonToken(Token.EOF, "<EOF>")
		)));
		customStream.fill();
		assertEquals(2, prof.adaptivePredict(customStream, 0, ctx)); // hits L214 packed < 0L -> slow path accepts 2!

		// Same customStream on ParserATNSimulator hits execDFASllWarm packed < 0L (L954)
		ParserATNSimulator baseSim = new ParserATNSimulator(p, atn);
		baseSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, baseSim.adaptivePredict(customStream, 0, ctx));
		// BufferedTokenStream on warm multi-token & warm miss exercises ParserATNSimulator L979 & L985
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(2, "t2"), new CommonToken(3, "t3"), new CommonToken(Token.EOF, "<EOF>")
		)));
		bts.fill();
		assertEquals(2, baseSim.adaptivePredict(bts, 0, ctx));

		// 3. ProfilingATNSimulator guard branches: force_global_context, always_try_local_context=false, null parser precedence
		prof.force_global_context = true;
		assertEquals(1, prof.adaptivePredict(streamOf(1, 0), 0, ctx));
		prof.force_global_context = false;
		prof.always_try_local_context = false;
		assertEquals(1, prof.adaptivePredict(streamOf(1, 0), 0, ctx));
		prof.always_try_local_context = true;

		// Precedence DFA with sllDecision=true exercises warmPrecedenceStart + dfa.isSllDecision() true branch
		ATN precAtn = buildSimpleParserAtn(true, true);
		ProfilingATNSimulator precSllProf = new ProfilingATNSimulator(new DummyParser(precAtn, streamOf(1, 0)));
		DFA psDfa = precAtn.decisionToDFA[0];
		DFAState ps0 = makeMidState(psDfa, 40);
		DFAState pAcc = makeAcceptState(psDfa, 1, false, false);
		ps0.setTarget(1, pAcc);
		psDfa.setPrecedenceStartState(0, false, ps0);
		assertEquals(1, precSllProf.adaptivePredict(streamOf(1, 0), 0, ctx));
		assertEquals(-1, precSllProf.currentDecision);
	}
}
