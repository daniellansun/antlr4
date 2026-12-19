/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DecisionDfaStats;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.junit.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Chunk 6 {@code D1} (default-parser error listener dispatch and
 * {@code needsContextSensitivityReport}) and {@code M2} ({@link DfaStats} /
 * {@link DecisionDfaStats} telemetry).
 */
public class TestChunk6ErrorDispatchAndDfaStats {

	private static final class DummyParser extends Parser {
		private final ATN atn;
		private final String[] rules;

		DummyParser(TokenStream input, ATN atn, String[] rules) {
			super(input);
			this.atn = atn;
			this.rules = rules;
			if (atn != null) {
				setInterpreter(new ParserATNSimulator(this, atn));
			}
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return rules; }
		@Override public String getGrammarFileName() { return "Dummy.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class CustomDispatchParser extends Parser {
		private final ParserErrorListener custom;

		CustomDispatchParser(TokenStream input, ParserErrorListener custom) {
			super(input);
			this.custom = custom;
		}

		@Override public ParserErrorListener getErrorListenerDispatch() { return custom; }
		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "Custom.g4"; }
		@Override public ATN getATN() { return null; }
	}

	private static final class DummyLexer extends Lexer {
		private final ATN atn;
		private final String[] modes;

		DummyLexer(CharStream input, ATN atn, String[] modes) {
			super(input);
			this.atn = atn;
			this.modes = modes;
			if (atn != null) {
				setInterpreter(new LexerATNSimulator(this, atn));
			}
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String[] getModeNames() { return modes; }
		@Override public String getGrammarFileName() { return "DummyLexer.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class SyntaxOnlyListener extends BaseErrorListener {
		@Override
		public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
												  int line, int charPositionInLine, String msg,
												  RecognitionException e) {
		}
	}

	private static final class ContextOnlyListener extends BaseErrorListener {
		final AtomicInteger calls = new AtomicInteger();

		@Override
		public void reportContextSensitivity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
											 int prediction, SimulatorState acceptState) {
			calls.incrementAndGet();
		}
	}

	private static final class AmbiguityOnlyListener extends BaseErrorListener {
		@Override
		public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
									boolean exact, BitSet ambigAlts, ATNConfigSet configs) {
		}
	}

	private static final class DirectParserErrorListener implements ParserErrorListener {
		@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) {}
		@Override public void reportAmbiguity(Parser r, DFA d, int s, int e, boolean ex, BitSet a, ATNConfigSet c) {}
		@Override public void reportAttemptingFullContext(Parser r, DFA d, int s, int e, BitSet c, SimulatorState st) {}
		@Override public void reportContextSensitivity(Parser r, DFA d, int s, int e, int p, SimulatorState st) {}
	}

	/**
	 * Builds a minimal parser ATN with a genuine SLL conflict that resolves uniquely
	 * in full context:
	 * <pre>
	 *   r0: r2 'b' 'c' ;
	 *   r1: r2 'c' ;
	 *   r2: 'a' 'b' | 'a' ;
	 * </pre>
	 * Inside {@code r1} on input {@code "a b c"}, SLL sees {@code 'b'} in both alt 1
	 * ({@code 'a' 'b'}) and alt 2 ({@code 'a'} followed by {@code r0}'s FOLLOW {@code 'b'}),
	 * triggering an SLL conflict. Full-context prediction restricts FOLLOW to {@code r1}
	 * ({@code 'c'}), uniquely resolving alt 1 and triggering context-sensitivity reporting.
	 */
	private static ATN buildContextSensitiveAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];

		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		atn.ruleToStartState[0] = r0Start;
		atn.ruleToStopState[0] = r0Stop;

		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState[1] = r1Start;
		atn.ruleToStopState[1] = r1Stop;

		RuleStartState r2Start = addState(atn, new RuleStartState(), 2);
		RuleStopState r2Stop = addState(atn, new RuleStopState(), 2);
		r2Start.stopState = r2Stop;
		atn.ruleToStartState[2] = r2Start;
		atn.ruleToStopState[2] = r2Stop;

		// r0: r2 'b' 'c' (tok 2, tok 3)
		BasicState r0Follow = addState(atn, new BasicState(), 0);
		BasicState r0Mid = addState(atn, new BasicState(), 0);
		r0Start.addTransition(new RuleTransition(r2Start, 2, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(r0Mid, 2));
		r0Mid.addTransition(new AtomTransition(r0Stop, 3));

		// r1: r2 'c' (tok 3)
		BasicState r1Follow = addState(atn, new BasicState(), 1);
		r1Start.addTransition(new RuleTransition(r2Start, 2, 0, r1Follow));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));

		// r2: decision 0: alt1 = 'a' 'b' (tok 1, tok 2) ; alt2 = 'a' (tok 1)
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 2);
		BlockEndState end = addState(atn, new BlockEndState(), 2);
		dec.endState = end;

		BasicState alt1a = addState(atn, new BasicState(), 2);
		BasicState alt1b = addState(atn, new BasicState(), 2);
		BasicState alt2 = addState(atn, new BasicState(), 2);

		r2Start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1a));
		dec.addTransition(new EpsilonTransition(alt2));
		alt1a.addTransition(new AtomTransition(alt1b, 1));
		alt1b.addTransition(new AtomTransition(end, 2));
		alt2.addTransition(new AtomTransition(end, 1));
		end.addTransition(new EpsilonTransition(r2Stop));

		atn.defineDecisionState(dec);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		r2Stop.addTransition(new EpsilonTransition(r0Follow));
		r2Stop.addTransition(new EpsilonTransition(r1Follow));
		for (ATNState s : atn.states) {
			s.onlyHasEpsilonTransitions();
		}
		return atn;
	}

	private static <T extends ATNState> T addState(ATN atn, T s, int ruleIdx) {
		s.ruleIndex = ruleIdx;
		atn.addState(s);
		return s;
	}

	private static CommonTokenStream tokenStreamOf(int... types) {
		List<Token> toks = new ArrayList<>();
		for (int t : types) {
			toks.add(new CommonToken(t, "t" + t));
		}
		toks.add(new CommonToken(Token.EOF, "<EOF>"));
		return new CommonTokenStream(new ListTokenSource(toks));
	}

	@Test
	public void testD1DefaultSingletonAndListenerMaskMatrix() {
		CommonTokenStream ts = tokenStreamOf(1);
		DummyParser p1 = new DummyParser(ts, null, new String[0]);
		DummyParser p2 = new DummyParser(ts, null, new String[0]);

		// Default ConsoleErrorListener shares one singleton dispatch and reports mask 0
		ParserErrorListener d1 = p1.getErrorListenerDispatch();
		ParserErrorListener d2 = p2.getErrorListenerDispatch();
		assertSame(d1, d2);
		assertEquals(0, p1._getErrorListenerReportMask());

		// Empty listeners return shared empty dispatch and mask 0
		p1.removeErrorListeners();
		assertSame(ParserErrorDispatchSupport.EMPTY_PARSER_ERROR_LISTENER, p1.getErrorListenerDispatch());
		assertEquals(0, p1._getErrorListenerReportMask());

		// Syntax-only BaseErrorListener subclass -> mask 0, cached on repeated calls
		SyntaxOnlyListener syn = new SyntaxOnlyListener();
		p1.addErrorListener(syn);
		assertSame(syn, p1.getErrorListenerDispatch());
		assertEquals(0, p1._getErrorListenerReportMask());
		assertEquals(0, p1._getErrorListenerReportMask()); // cache hit

		// Context-sensitivity-only listener -> bit 0 (1)
		ContextOnlyListener ctx = new ContextOnlyListener();
		p1.addErrorListener(ctx);
		assertEquals(ParserErrorDispatchSupport.REPORT_CONTEXT_SENSITIVITY, p1._getErrorListenerReportMask());
		assertTrue(p1.getErrorListenerDispatch() instanceof ProxyParserErrorListener);

		// Adding ambiguity-only listener -> REPORT_ALL (3)
		AmbiguityOnlyListener amb = new AmbiguityOnlyListener();
		p1.addErrorListener(amb);
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		// Removing context listener leaves only ambiguity listener -> bit 1 (2)
		p1.removeErrorListener(ctx);
		assertEquals(ParserErrorDispatchSupport.REPORT_AMBIGUITY, p1._getErrorListenerReportMask());

		// Direct ParserErrorListener implementation -> REPORT_ALL (3)
		p1.removeErrorListeners();
		p1.addErrorListener(new DirectParserErrorListener());
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		// DiagnosticErrorListener -> REPORT_ALL (3)
		p1.removeErrorListeners();
		p1.addErrorListener(new DiagnosticErrorListener());
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		// Non-ParserErrorListener + syntax-only -> 0
		p1.removeErrorListeners();
		p1.addErrorListener(ConsoleErrorListener.INSTANCE);
		p1.addErrorListener(syn);
		assertEquals(0, p1._getErrorListenerReportMask());

		// Mutable ProxyParserErrorListener conservatively reports REPORT_ALL (3) even when initially empty
		p1.removeErrorListeners();
		List<ANTLRErrorListener<? super Token>> mutableDelegates = new ArrayList<>();
		ProxyParserErrorListener userProxy = new ProxyParserErrorListener(mutableDelegates);
		p1.addErrorListener(userProxy);
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		// Custom Parser overriding getErrorListenerDispatch() conservatively reports REPORT_ALL (3)
		CustomDispatchParser customParser = new CustomDispatchParser(ts, new BaseErrorListener());
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, customParser._getErrorListenerReportMask());
	}

	@Test
	public void testD1ReachComputationContextSensitivityReportingBehavior() {
		ATN atn = buildContextSensitiveAtn();
		// Input: 'a' (1), 'b' (2), 'c' (3) inside r1 (invokingState = r1Start.stateNumber)
		ParserRuleContext r1Ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), atn.ruleToStartState[1].stateNumber);

		// 1. Default parser (ConsoleErrorListener): resolves alt 1 accurately with reportMask == 0
		CommonTokenStream ts1 = tokenStreamOf(1, 2, 3);
		DummyParser defParser = new DummyParser(ts1, atn, new String[] { "r0", "r1", "r2" });
		assertEquals(0, defParser._getErrorListenerReportMask());
		int altDefault = defParser.getInterpreter().adaptivePredict(ts1, 0, r1Ctx);
		assertEquals(1, altDefault);

		// 2. ContextOnlyListener installed: DOES receive reportContextSensitivity callback
		CommonTokenStream ts2 = tokenStreamOf(1, 2, 3);
		DummyParser ctxParser = new DummyParser(ts2, atn, new String[] { "r0", "r1", "r2" });
		ctxParser.removeErrorListeners();
		ContextOnlyListener ctxListener = new ContextOnlyListener();
		ctxParser.addErrorListener(ctxListener);
		assertEquals(1, ctxParser._getErrorListenerReportMask());
		assertEquals(1, ctxParser.getInterpreter().adaptivePredict(ts2, 0, r1Ctx));
		assertEquals(1, ctxListener.calls.get());

		// 3. Mutable ProxyParserErrorListener mutated AFTER caching still receives callback
		CommonTokenStream ts3 = tokenStreamOf(1, 2, 3);
		DummyParser proxyParser = new DummyParser(ts3, atn, new String[] { "r0", "r1", "r2" });
		proxyParser.removeErrorListeners();
		List<ANTLRErrorListener<? super Token>> delegates = new ArrayList<>();
		proxyParser.addErrorListener(new ProxyParserErrorListener(delegates));
		assertEquals(3, proxyParser._getErrorListenerReportMask()); // populate cache while empty
		ContextOnlyListener lateListener = new ContextOnlyListener();
		delegates.add(lateListener); // mutate caller list post-cache!
		assertEquals(1, proxyParser.getInterpreter().adaptivePredict(ts3, 0, r1Ctx));
		assertEquals(1, lateListener.calls.get());

		// 4. Custom ParserATNSimulator subclass (!isBaseSimulator) still invokes reportContextSensitivity
		CommonTokenStream ts4 = tokenStreamOf(1, 2, 3);
		DummyParser subSimParser = new DummyParser(ts4, atn, new String[] { "r0", "r1", "r2" });
		final AtomicInteger simReportCalls = new AtomicInteger();
		subSimParser.setInterpreter(new ParserATNSimulator(subSimParser, atn) {
			@Override
			protected void reportContextSensitivity(DFA dfa, int prediction, SimulatorState acceptState, int startIndex, int stopIndex) {
				simReportCalls.incrementAndGet();
				super.reportContextSensitivity(dfa, prediction, acceptState, startIndex, stopIndex);
			}
		});
		assertEquals(1, subSimParser.getInterpreter().adaptivePredict(ts4, 0, r1Ctx));
		assertEquals(1, simReportCalls.get());
	}

	@Test
	public void testM2DfaStatsParserLexerEmptyAndRanking() {
		// 1. Empty / null / negative clamping
		DfaStats empty = DfaStats.fromDfas(null, false, null, -5, -10L, -20L);
		assertEquals(0, empty.getTotalDecisions());
		assertEquals(0, empty.getNonEmptyDecisions());
		assertEquals(0, empty.getTotalDfaStates());
		assertEquals(0, empty.getCanonicalAcceptStates());
		assertEquals(0, empty.getShadowFullStates());
		assertEquals(0, empty.getContextCacheSize());
		assertEquals(0L, empty.getLl1TableBytes());
		assertEquals(0L, empty.getPrecedenceTableBytes());
		assertEquals(0L, empty.getEstimatedTotalDfaBytes());
		assertTrue(empty.getDecisions().isEmpty());
		assertTrue(empty.topDecisionsByStates(5).isEmpty());
		assertTrue(empty.topDecisionsByBytes(0).isEmpty());
		assertTrue(empty.toSummaryString().contains("DfaStats{decisions=0/0"));
		assertEquals(empty.toSummaryString(), empty.toString());

		// Null ATN fallback on Parser & Lexer
		DummyParser nullAtnParser = new DummyParser(tokenStreamOf(1), null, new String[] { "r0" });
		assertEquals(0, nullAtnParser.getDfaStats().getTotalDecisions());
		DummyLexer nullAtnLexer = new DummyLexer(CharStreams.fromString("a"), null, new String[] { "DEFAULT_MODE" });
		assertEquals(0, nullAtnLexer.getDfaStats().getTotalDecisions());

		// 2. Rich Parser ATN with 3 decisions (regular, precedence, empty/null)
		ATN pAtn = new ATN(ATNType.PARSER, 16);
		BasicBlockStartState d0Start = addState(pAtn, new BasicBlockStartState(), 0);
		d0Start.decision = 0;
		StarLoopEntryState d1Start = addState(pAtn, new StarLoopEntryState(), 1);
		d1Start.decision = 1;
		d1Start.precedenceRuleDecision = true;
		BasicBlockStartState d2Start = addState(pAtn, new BasicBlockStartState(), 2);
		d2Start.decision = 2;

		pAtn.decisionToState.add(d0Start);
		pAtn.decisionToState.add(d1Start);
		pAtn.decisionToState.add(d2Start);

		DFA dfa0 = new DFA(d0Start, 0);
		DFA dfa1 = new DFA(d1Start, 1);
		DFA dfa2 = new DFA(d2Start, 2);
		pAtn.decisionToDFA = new DFA[] { dfa0, dfa1, dfa2 };

		// Populate dfa0 with 2 states: singleton edge + dense ArrayEdgeMap + predicated + predTree + fullCtx
		ATNConfigSet sllSet = new ATNConfigSet();
		sllSet.add(ATNConfig.create(d0Start, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa0.addState(new DFAState(dfa0, sllSet.clone(true)));
		s0.setAcceptState(new AcceptStateInfo(1));
		s0.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		};
		PredDecisionTree tree = PredDecisionTree.compile(s0.predicates);
		assertNotNull(tree);
		s0.setPredTree(tree);
		s0.setTarget(1, s0); // SingletonEdgeMap

		ATNConfigSet fullSet = new ATNConfigSet();
		fullSet.setOutermostConfigSet(true);
		fullSet.add(ATNConfig.create(d1Start, 2, PredictionContext.EMPTY_FULL));
		DFAState s1 = dfa0.addState(new DFAState(dfa0, fullSet.clone(true)));
		// Populate enough edges on s1 to promote HashEdgeMap -> ArrayEdgeMap
		for (int tok = 1; tok <= 12; tok++) {
			s1.setTarget(tok, s0);
		}
		dfa0.s0.set(s0);

		// Populate dfa1 (precedence + context-sensitive + HashEdgeMap) with 3 states
		ATNConfigSet precSetA = new ATNConfigSet();
		precSetA.add(ATNConfig.create(d1Start, 1, PredictionContext.EMPTY_LOCAL));
		DFAState ps0 = dfa1.addState(new DFAState(dfa1, precSetA.clone(true)));
		ps0.setContextSensitive(pAtn);
		ps0.setContextTarget(0, ps0);
		ps0.setTarget(1, ps0);
		ps0.setTarget(2, ps0); // HashEdgeMap

		ATNConfigSet precSetB = new ATNConfigSet();
		precSetB.add(ATNConfig.create(d2Start, 2, PredictionContext.EMPTY_LOCAL));
		DFAState ps1 = dfa1.addState(new DFAState(dfa1, precSetB.clone(true)));
		ps1.setAcceptState(new AcceptStateInfo(2));

		ATNConfigSet precSetC = new ATNConfigSet();
		precSetC.add(ATNConfig.create(d0Start, 3, PredictionContext.EMPTY_LOCAL));
		DFAState ps2 = dfa1.addState(new DFAState(dfa1, precSetC.clone(true)));
		dfa1.setPrecedenceStartState(0, false, ps0);
		dfa1.setPrecedenceStartState(0, true, ps0);

		// Populate context cache
		pAtn.getCachedContext(PredictionContext.EMPTY_FULL.getChild(10));

		String[] ruleNames = new String[] { "stmt", "expr", "atom" };
		DummyParser p = new DummyParser(tokenStreamOf(1), pAtn, ruleNames);
		DfaStats stats = p.getDfaStats();

		assertEquals(3, stats.getTotalDecisions());
		assertEquals(2, stats.getNonEmptyDecisions());
		assertEquals(5, stats.getTotalDfaStates());
		assertEquals(0, stats.getCanonicalAcceptStates());
		assertEquals(0, stats.getShadowFullStates());
		assertEquals(1, stats.getContextSensitiveDecisions());
		assertEquals(1, stats.getFullContextStates());
		assertEquals(2, stats.getAcceptStates());
		assertEquals(1, stats.getPredicatedStates());
		assertEquals(1, stats.getPredDecisionTreeStates());
		assertTrue(stats.getContextCacheSize() >= 1);
		assertTrue(stats.getEstimatedTotalDfaBytes() > 0L);

		DecisionDfaStats dec0 = stats.getDecisions().get(0);
		DecisionDfaStats dec1 = stats.getDecisions().get(1);
		DecisionDfaStats dec2 = stats.getDecisions().get(2);
		assertEquals("stmt", dec0.getName());
		assertEquals("expr", dec1.getName());
		assertEquals("atom", dec2.getName());
		assertFalse(dec0.isPrecedenceDfa());
		assertTrue(dec1.isPrecedenceDfa());
		assertTrue(dec1.isContextSensitive());
		assertEquals(2, dec0.getStateCount());
		assertEquals(3, dec1.getStateCount());
		assertEquals(0, dec2.getStateCount());
		assertEquals(0, dec0.getCanonicalAcceptStates());
		assertEquals(0, dec0.getShadowFullStates());
		assertTrue(dec0.toString().contains("decision=0(stmt)"));

		// Top-K ranking by states & bytes + deterministic tie-breaking
		List<DecisionDfaStats> topStates = stats.topDecisionsByStates(2);
		assertEquals(2, topStates.size());
		assertEquals(1, topStates.get(0).getDecision()); // 3 states
		assertEquals(0, topStates.get(1).getDecision()); // 2 states
		assertEquals(3, stats.topDecisionsByStates(10).size());
		assertTrue(stats.topDecisionsByStates(0).isEmpty());

		List<DecisionDfaStats> topBytes = stats.topDecisionsByBytes(3);
		assertEquals(3, topBytes.size());
		assertTrue(topBytes.get(0).getEstimatedBytes() >= topBytes.get(1).getEstimatedBytes());
		assertTrue(topBytes.get(1).getEstimatedBytes() >= topBytes.get(2).getEstimatedBytes());

		// Tie-breaker matrix: equal states (different bytes) + equal states & bytes (ascending decision index)
		DFA tieA = new DFA(d0Start, 0);
		DFA tieB = new DFA(d0Start, 1);
		DFA tieC = new DFA(d0Start, 2);
		DFAState tA = tieA.addState(new DFAState(tieA, sllSet.clone(true)));
		tA.setTarget(1, tA);
		DFAState tB = tieB.addState(new DFAState(tieB, sllSet.clone(true)));
		for (int tok = 1; tok <= 12; tok++) {
			tB.setTarget(tok, tB); // larger estimatedBytes than tieA, same stateCount=1
		}
		DFAState tC = tieC.addState(new DFAState(tieC, sllSet.clone(true)));
		tC.setTarget(1, tC); // identical stateCount=1 AND identical estimatedBytes to tieA
		DfaStats tieStats = DfaStats.fromDfas(new DFA[] { tieA, tieB, tieC }, false, null, 0, 0L, 0L);
		List<DecisionDfaStats> byStates = tieStats.topDecisionsByStates(3);
		assertEquals(1, byStates.get(0).getDecision()); // tieB wins on bytes
		assertEquals(0, byStates.get(1).getDecision()); // tieA beats tieC on ascending decision
		assertEquals(2, byStates.get(2).getDecision());
		List<DecisionDfaStats> byBytes = tieStats.topDecisionsByBytes(3);
		assertEquals(1, byBytes.get(0).getDecision());
		assertEquals(0, byBytes.get(1).getDecision());
		assertEquals(2, byBytes.get(2).getDecision());
		// Equal bytes, different states: compare empty dfa2 vs null? Use two equal-byte DFAs with same/different states via topDecisionsByBytes tie
		DfaStats emptyTies = DfaStats.fromDfas(new DFA[] { new DFA(d0Start, 0), new DFA(d0Start, 1) }, false, new String[] { "only0" }, 0, 0L, 0L);
		assertEquals(0, emptyTies.topDecisionsByBytes(2).get(0).getDecision());
		assertEquals(1, emptyTies.topDecisionsByBytes(2).get(1).getDecision());

		// ATN.getDfaStats() without names -> null decision names
		DfaStats unnamed = pAtn.getDfaStats();
		assertNull(unnamed.getDecisions().get(0).getName());
		assertFalse(unnamed.getDecisions().get(0).toString().contains("("));

		// Null DFA entry in array is handled gracefully
		DfaStats withNullDfa = DfaStats.fromDfas(new DFA[] { dfa0, null }, false, ruleNames, 0, 0L, 0L);
		assertEquals(2, withNullDfa.getTotalDecisions());
		assertEquals(1, withNullDfa.getNonEmptyDecisions());
		assertEquals(0L, withNullDfa.getDecisions().get(1).getEstimatedBytes());

		// 3. Lexer ATN stats with populated ASCII table + mode names
		ATN lAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState m0 = addState(lAtn, new TokensStartState(), 0);
		lAtn.modeToStartState.add(m0);
		DFA lDfa = new DFA(m0, 0);
		lAtn.modeToDFA = new DFA[] { lDfa };
		DFAState ls0 = lDfa.addState(new DFAState(lDfa, new ATNConfigSet()));
		ls0.setTarget('a', ls0); // populates 128-slot asciiEdges
		ls0.setTarget(0x00E9, ls0); // non-ASCII HashEdgeMap
		DummyLexer lex = new DummyLexer(CharStreams.fromString("a"), lAtn, new String[] { "DEFAULT_MODE" });
		DfaStats lexStats = lex.getDfaStats();
		assertEquals(1, lexStats.getTotalDecisions());
		assertEquals("DEFAULT_MODE", lexStats.getDecisions().get(0).getName());
		assertTrue(lexStats.getEstimatedTotalDfaBytes() >= 528L);
	}

	@Test
	public void testM2ConcurrentDfaStatsPolling() throws Exception {
		ATN atn = new ATN(ATNType.PARSER, 32);
		BasicBlockStartState start = addState(atn, new BasicBlockStartState(), 0);
		start.decision = 0;
		atn.decisionToState.add(start);
		final DFA dfa = new DFA(start, 0);
		atn.decisionToDFA = new DFA[] { dfa };

		final CountDownLatch go = new CountDownLatch(1);
		final AtomicReference<Throwable> failure = new AtomicReference<>();
		// Pre-create shared states that writers will concurrently promote Empty -> Singleton -> Hash -> Array
		final DFAState[] sharedStates = new DFAState[24];
		for (int i = 0; i < sharedStates.length; i++) {
			ATNConfigSet set = new ATNConfigSet();
			set.add(ATNConfig.create(start, 1000 + i, PredictionContext.EMPTY_LOCAL));
			sharedStates[i] = dfa.addState(new DFAState(dfa, set.clone(true)));
		}
		Thread[] threads = new Thread[5];
		for (int t = 0; t < 3; t++) {
			final int tid = t;
			threads[t] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						go.await();
						for (int i = 0; i < 40; i++) {
							ATNConfigSet set = new ATNConfigSet();
							set.add(ATNConfig.create(start, tid * 100 + i + 1, PredictionContext.EMPTY_LOCAL));
							DFAState st = dfa.addState(new DFAState(dfa, set.clone(true)));
							// Drive every newly added state through Empty -> Singleton -> Hash -> Array promotion
							for (int tok = 1; tok <= 14; tok++) {
								st.setTarget(tok, st);
							}
							DFAState shared = sharedStates[i % sharedStates.length];
							for (int tok = 1 + tid * 5; tok <= 6 + tid * 5; tok++) {
								shared.setTarget(tok, st);
							}
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			});
		}
		for (int r = 3; r < 5; r++) {
			threads[r] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						go.await();
						for (int i = 0; i < 120; i++) {
							DfaStats snap = atn.getDfaStats(new String[] { "r0" });
							assertNotNull(snap.toSummaryString());
							assertTrue(snap.getEstimatedTotalDfaBytes() >= 0L);
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			});
		}
		for (Thread th : threads) {
			th.start();
		}
		go.countDown();
		for (Thread th : threads) {
			th.join(10_000L);
		}
		assertNull(failure.get());
		assertEquals(120 + sharedStates.length, atn.getDfaStats().getTotalDfaStates());
	}
}
