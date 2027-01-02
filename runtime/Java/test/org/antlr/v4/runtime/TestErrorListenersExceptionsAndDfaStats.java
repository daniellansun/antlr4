/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerIndexedCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.atn.OrderedATNConfigSet;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DecisionDfaStats;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.antlr.v4.runtime.misc.Array2DHashSet;
import org.antlr.v4.runtime.misc.FlexibleHashMap;
import org.antlr.v4.runtime.misc.ObjectEqualityComparator;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.Trees;
import org.antlr.v4.runtime.tree.xpath.XPath;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.ParserTestSupport.AB_VOCAB;
import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildContextSensitiveAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildSequenceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTokens;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTypes;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.ThrowingAction;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureErr;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for error listeners ({@link BaseErrorListener},
 * {@link ConsoleErrorListener}, {@link ProxyErrorListener},
 * {@link ProxyParserErrorListener}, {@link DiagnosticErrorListener},
 * {@link ParserErrorDispatchSupport}), {@link RecognitionException} hierarchy,
 * {@link DfaStats}/{@link DecisionDfaStats} telemetry (including concurrent
 * polling), and helper {@code equals}/error edge paths.
 */
public class TestErrorListenersExceptionsAndDfaStats {

	private static DFAState dfaState(int number) {
		DFAState s = new DFAState(
			new EmptyEdgeMap<DFAState>(0, 10),
			new EmptyEdgeMap<DFAState>(-1, 10),
			new ATNConfigSet());
		s.stateNumber = number;
		return s;
	}

	private static final class SyntaxOnlyListener extends BaseErrorListener {
		@Override
		public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) {}
	}

	private static final class ContextOnlyListener extends BaseErrorListener {
		final AtomicInteger calls = new AtomicInteger();

		@Override
		public void reportContextSensitivity(Parser r, DFA dfa, int start, int stop, int pred, SimulatorState accept) {
			calls.incrementAndGet();
		}
	}

	private static final class AmbiguityOnlyListener extends BaseErrorListener {
		@Override
		public void reportAmbiguity(Parser r, DFA dfa, int start, int stop, boolean exact, BitSet ambigAlts, ATNConfigSet configs) {}
	}

	private static final class DirectParserErrorListener implements ParserErrorListener {
		@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) {}
		@Override public void reportAmbiguity(Parser r, DFA d, int s, int e, boolean ex, BitSet a, ATNConfigSet c) {}
		@Override public void reportAttemptingFullContext(Parser r, DFA d, int s, int e, BitSet c, SimulatorState st) {}
		@Override public void reportContextSensitivity(Parser r, DFA d, int s, int e, int p, SimulatorState st) {}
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

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String[] getModeNames() { return modes; }
		@Override public String getGrammarFileName() { return "DummyLexer.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void testErrorListenersProxyConsoleAndDiagnosticReporting() throws Exception {
		ATN atn = buildSequenceAtn(2, 1);
		MiniParser parser = new MiniParser(streamOfTypes(1), atn, AB_VOCAB, new String[] { "r" }, false, true);
		parser._ctx = new InterpreterRuleContext(null, -1, 0);
		parser.setState(atn.ruleToStartState[0].stateNumber);

		// 1. BaseErrorListener no-ops + ConsoleErrorListener formatting (captured cleanly)
		BaseErrorListener base = new BaseErrorListener();
		DFA dfa = new DFA(atn.ruleToStartState[0], 0);
		ATNConfigSet configs = new OrderedATNConfigSet();
		SimulatorState sim = new SimulatorState(parser.getContext(), dfaState(0), false, parser.getContext());
		base.syntaxError(parser, parser.getCurrentToken(), 1, 0, "msg", null);
		base.reportAmbiguity(parser, dfa, 0, 0, true, null, configs);
		base.reportAttemptingFullContext(parser, dfa, 0, 0, null, sim);
		base.reportContextSensitivity(parser, dfa, 0, 0, 1, sim);

		String consoleErr = captureErr(new ThrowingAction() {
			@Override public void run() { ConsoleErrorListener.INSTANCE.syntaxError(null, null, 3, 7, "boom", null); }
		});
		assertEquals("line 3:7 boom" + System.lineSeparator(), consoleErr);

		// 2. ProxyErrorListener & ProxyParserErrorListener dispatch + null check
		assertThrows(NullPointerException.class, () -> new ProxyErrorListener<Token>(null));
		final List<String> events = new ArrayList<String>();
		ANTLRErrorListener<Token> a = new ANTLRErrorListener<Token>() {
			@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) { events.add("a:" + m); }
		};
		ANTLRErrorListener<Token> b = new ANTLRErrorListener<Token>() {
			@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) { events.add("b:" + m); }
		};
		new ProxyErrorListener<Token>(Arrays.asList(a, b)).syntaxError(null, null, 1, 0, "err", null);
		assertEquals(Arrays.asList("a:err", "b:err"), events);

		events.clear();
		BaseErrorListener parserListener = new BaseErrorListener() {
			@Override public void reportAmbiguity(Parser r, DFA d, int s, int e, boolean ex, BitSet alts, ATNConfigSet c) { events.add("ambig"); }
			@Override public void reportAttemptingFullContext(Parser r, DFA d, int s, int e, BitSet alts, SimulatorState st) { events.add("full"); }
			@Override public void reportContextSensitivity(Parser r, DFA d, int s, int e, int p, SimulatorState st) { events.add("sens"); }
		};
		ANTLRErrorListener<Token> nonParser = new ANTLRErrorListener<Token>() {
			@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) { events.add("syntax"); }
		};
		ProxyParserErrorListener pProxy = new ProxyParserErrorListener(Arrays.asList(parserListener, nonParser));
		pProxy.reportAmbiguity(parser, dfa, 0, 0, true, null, configs);
		pProxy.reportAttemptingFullContext(parser, dfa, 0, 0, null, sim);
		pProxy.reportContextSensitivity(parser, dfa, 0, 0, 1, sim);
		pProxy.syntaxError(parser, parser.getCurrentToken(), 1, 0, "s", null);
		assertEquals(Arrays.asList("ambig", "full", "sens", "syntax"), events);

		// 3. DiagnosticErrorListener: reportAmbiguity (exact & inexact), fullContext, sensitivity, decisionDescription fallbacks
		final List<String> diagMsgs = new ArrayList<String>();
		parser.addErrorListener(new BaseErrorListener() {
			@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) { diagMsgs.add(m); }
		});
		BasicState st = addState(atn, new BasicState(), 0);
		configs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_FULL));
		configs.add(ATNConfig.create(st, 2, PredictionContext.EMPTY_FULL));
		new DiagnosticErrorListener(false).reportAmbiguity(parser, dfa, 0, 0, true, null, configs);
		assertEquals(1, diagMsgs.size());
		assertTrue(diagMsgs.get(0).contains("reportAmbiguity"));

		diagMsgs.clear();
		DiagnosticErrorListener exactDiag = new DiagnosticErrorListener(true);
		exactDiag.reportAmbiguity(parser, dfa, 0, 0, false, null, new OrderedATNConfigSet());
		assertTrue(diagMsgs.isEmpty());
		exactDiag.reportAttemptingFullContext(parser, dfa, 0, 0, null, sim);
		exactDiag.reportContextSensitivity(parser, dfa, 0, 0, 1, sim);
		assertEquals(2, diagMsgs.size());
		assertTrue(diagMsgs.get(0).contains("reportAttemptingFullContext"));
		assertTrue(diagMsgs.get(1).contains("reportContextSensitivity"));

		// getDecisionDescription: valid rule name, empty rule name, null rule name, out-of-range rule index, ruleIndex=-1
		DFA dfa3 = new DFA(atn.ruleToStartState[0], 3);
		assertTrue(exactDiag.getDecisionDescription(parser, dfa3).contains("3") && exactDiag.getDecisionDescription(parser, dfa3).contains("r"));
		MiniParser emptyNameP = new MiniParser(streamOfTypes(1), atn, AB_VOCAB, new String[] { "" }, false, true);
		assertEquals("3", exactDiag.getDecisionDescription(emptyNameP, dfa3));
		MiniParser nullNameP = new MiniParser(streamOfTypes(1), atn, AB_VOCAB, new String[] { null }, false, true);
		assertEquals("3", exactDiag.getDecisionDescription(nullNameP, dfa3));
		MiniParser noRuleP = new MiniParser(streamOfTypes(1), atn, AB_VOCAB, new String[0], false, true);
		assertEquals("3", exactDiag.getDecisionDescription(noRuleP, dfa3));
		BasicState negRuleSt = new BasicState();
		negRuleSt.atn = atn;
		negRuleSt.ruleIndex = -1;
		assertEquals("3", exactDiag.getDecisionDescription(parser, new DFA(negRuleSt, 3)));

		// Real ambiguous grammar with LL_EXACT_AMBIG_DETECTION
		ATN ambigAtn = buildChoiceAtn(2, 1, 1);
		ParserInterpreter ambigPi = new ParserInterpreter("Ambig.g4", AB_VOCAB, Collections.singletonList("s"), ambigAtn, streamOfTypes(1));
		ambigPi.removeErrorListeners();
		final List<String> ambigMsgs = new ArrayList<String>();
		ambigPi.addErrorListener(new BaseErrorListener() {
			@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) { ambigMsgs.add(m); }
		});
		ambigPi.addErrorListener(new DiagnosticErrorListener(true));
		ambigPi.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ambigPi.getInterpreter().reportAmbiguities = true;
		ambigPi.parse(0);
		assertFalse(ambigMsgs.isEmpty());
	}

	@Test
	public void testD1ErrorDispatchMatrixContextSensitivityAndFallbackCache() {
		CommonTokenStream ts = streamOfTypes(1);
		MiniParser p1 = new MiniParser(ts, null, AB_VOCAB, new String[0], false, false);
		MiniParser p2 = new MiniParser(ts, null, AB_VOCAB, new String[0], false, false);
		assertSame(p1.getErrorListenerDispatch(), p2.getErrorListenerDispatch());
		assertEquals(0, p1._getErrorListenerReportMask());

		p1.removeErrorListeners();
		assertSame(ParserErrorDispatchSupport.EMPTY_PARSER_ERROR_LISTENER, p1.getErrorListenerDispatch());
		assertEquals(0, p1._getErrorListenerReportMask());

		SyntaxOnlyListener syn = new SyntaxOnlyListener();
		p1.addErrorListener(syn);
		assertSame(syn, p1.getErrorListenerDispatch());
		assertEquals(0, p1._getErrorListenerReportMask());
		assertEquals(0, p1._getErrorListenerReportMask());

		ContextOnlyListener ctxLis = new ContextOnlyListener();
		p1.addErrorListener(ctxLis);
		assertEquals(ParserErrorDispatchSupport.REPORT_CONTEXT_SENSITIVITY, p1._getErrorListenerReportMask());
		assertTrue(p1.getErrorListenerDispatch() instanceof ProxyParserErrorListener);

		AmbiguityOnlyListener ambLis = new AmbiguityOnlyListener();
		p1.addErrorListener(ambLis);
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());
		p1.removeErrorListener(ctxLis);
		assertEquals(ParserErrorDispatchSupport.REPORT_AMBIGUITY, p1._getErrorListenerReportMask());

		p1.removeErrorListeners();
		p1.addErrorListener(new DirectParserErrorListener());
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		p1.removeErrorListeners();
		p1.addErrorListener(new DiagnosticErrorListener());
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		p1.removeErrorListeners();
		p1.addErrorListener(ConsoleErrorListener.INSTANCE);
		p1.addErrorListener(syn);
		assertEquals(0, p1._getErrorListenerReportMask());

		p1.removeErrorListeners();
		List<ANTLRErrorListener<? super Token>> mutableDelegates = new ArrayList<ANTLRErrorListener<? super Token>>();
		p1.addErrorListener(new ProxyParserErrorListener(mutableDelegates));
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, p1._getErrorListenerReportMask());

		final ParserErrorListener customDisp = new BaseErrorListener();
		MiniParser customDispP = new MiniParser(ts, null, AB_VOCAB, new String[0], false, true) {
			@Override public ParserErrorListener getErrorListenerDispatch() { return customDisp; }
		};
		assertEquals(ParserErrorDispatchSupport.REPORT_ALL, customDispP._getErrorListenerReportMask());

		// Context-sensitivity reporting across default, ContextOnly, mutated Proxy, and subclass ParserATNSimulator
		ATN csAtn = buildContextSensitiveAtn();
		ParserRuleContext r1Ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), csAtn.ruleToStartState[1].stateNumber);

		CommonTokenStream ts1 = streamOfTypes(1, 2, 3);
		MiniParser defP = new MiniParser(ts1, csAtn, AB_VOCAB, new String[] { "r0", "r1", "r2" }, false, false);
		assertEquals(0, defP._getErrorListenerReportMask());
		assertEquals(1, defP.getInterpreter().adaptivePredict(ts1, 0, r1Ctx));

		CommonTokenStream ts2 = streamOfTypes(1, 2, 3);
		MiniParser ctxP = new MiniParser(ts2, csAtn, AB_VOCAB, new String[] { "r0", "r1", "r2" }, false, true);
		ContextOnlyListener csRec = new ContextOnlyListener();
		ctxP.addErrorListener(csRec);
		assertEquals(1, ctxP.getInterpreter().adaptivePredict(ts2, 0, r1Ctx));
		assertEquals(1, csRec.calls.get());

		CommonTokenStream ts3 = streamOfTypes(1, 2, 3);
		MiniParser proxyP = new MiniParser(ts3, csAtn, AB_VOCAB, new String[] { "r0", "r1", "r2" }, false, true);
		List<ANTLRErrorListener<? super Token>> delegates = new ArrayList<ANTLRErrorListener<? super Token>>();
		proxyP.addErrorListener(new ProxyParserErrorListener(delegates));
		assertEquals(3, proxyP._getErrorListenerReportMask());
		ContextOnlyListener late = new ContextOnlyListener();
		delegates.add(late);
		assertEquals(1, proxyP.getInterpreter().adaptivePredict(ts3, 0, r1Ctx));
		assertEquals(1, late.calls.get());

		CommonTokenStream ts4 = streamOfTypes(1, 2, 3);
		MiniParser subSimP = new MiniParser(ts4, csAtn, AB_VOCAB, new String[] { "r0", "r1", "r2" }, false, true);
		final AtomicInteger simCalls = new AtomicInteger();
		subSimP.setInterpreter(new ParserATNSimulator(subSimP, csAtn) {
			@Override
			protected void reportContextSensitivity(DFA dfa, int pred, SimulatorState accept, int s, int e) {
				simCalls.incrementAndGet();
				super.reportContextSensitivity(dfa, pred, accept, s, e);
			}
		});
		assertEquals(1, subSimP.getInterpreter().adaptivePredict(ts4, 0, r1Ctx));
		assertEquals(1, simCalls.get());

		// ParserErrorDispatchSupport syncSlowFallback / syncLaSlowFallback / resolveErrorDispatchCache
		ATN seqAtn = buildSequenceAtn(2, 1);
		MiniParser dispP = new MiniParser(streamOfTypes(1), seqAtn, AB_VOCAB, new String[] { "r0" }, false, true);
		dispP.setState(0);
		dispP.errorRecoveryMode = false;
		ParserErrorDispatchSupport.syncSlowFallback(dispP);
		assertEquals(1, ParserErrorDispatchSupport.syncLaSlowFallback(dispP));
		dispP.errorRecoveryMode = true;
		ParserErrorDispatchSupport.syncSlowFallback(dispP);
		assertEquals(1, ParserErrorDispatchSupport.syncLaSlowFallback(dispP));
		dispP.addErrorListener(new BaseErrorListener());
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP));
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP));
		dispP.addErrorListener(new BaseErrorListener());
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP));
	}

	@Test
	public void testRecognitionExceptionsHierarchyAndEdgeConstructors() {
		CharStream input = CharStreams.fromString("x");
		Lexer lexer = new LexerInterpreter("L", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("A"), null, Collections.singletonList("DEFAULT_MODE"),
			new AtnBuilder().atom(1, 'a').build(), input);
		RecognitionException lexEx = new RecognitionException(lexer, input);
		assertSame(lexer, lexEx.getRecognizer());
		assertSame(input, lexEx.getInputStream());
		assertNull(lexEx.getContext());
		assertEquals(-1, lexEx.getOffendingState());

		ParserRuleContext ctx = new ParserRuleContext(null, 7);
		CommonTokenStream tokens = streamOfTypes(1);
		RecognitionException msgEx = new RecognitionException("boom", null, tokens, ctx);
		assertEquals("boom", msgEx.getMessage());
		assertSame(tokens, msgEx.getInputStream());
		assertSame(ctx, msgEx.getContext());
		assertSame(ctx, msgEx.getCtx());
		assertNull(msgEx.getRecognizer());
		assertNull(msgEx.getExpectedTokens());

		// setOffendingToken(Token) & setOffendingToken(otherRecognizer, tok) mismatch guard
		ATN atn = buildSequenceAtn(2, 1);
		MiniParser p1 = new MiniParser(streamOfTokens(tokAt(1, "a", 0)), atn, true);
		MiniParser p2 = new MiniParser(streamOfTokens(tokAt(2, "q", 0)), atn, true);
		p1._ctx = new InterpreterRuleContext(null, -1, 0);
		RecognitionException nullRecEx = new RecognitionException((Recognizer<Token, ?>) null, null, null);
		assertEquals(-1, nullRecEx.getOffendingState());
		nullRecEx.setOffendingToken(p1, tokAt(1, "a", 0));
		assertNull(nullRecEx.getOffendingToken());
		RecognitionException exposedEx = new RecognitionException("test", null, null, null) {
			void assign(Token t) { setOffendingToken(t); }
		};
		CommonToken offTok = tokAt(1, "offending", 0);
		exposedEx.setOffendingToken(offTok);
		assertSame(offTok, exposedEx.getOffendingToken());

		// NoViableAltException (full & simple ctors) + InputMismatchException
		ATNConfigSet cfg = new OrderedATNConfigSet();
		Token start = p1.getCurrentToken();
		NoViableAltException nvae = new NoViableAltException(p1, p1.getInputStream(), start, start, cfg, p1.getContext());
		assertSame(start, nvae.getStartToken());
		assertSame(cfg, nvae.getDeadEndConfigs());
		assertSame(start, nvae.getOffendingToken());

		NoViableAltException simpleNvae = new NoViableAltException(p1);
		assertSame(start, simpleNvae.getStartToken());
		assertNull(simpleNvae.getDeadEndConfigs());
		assertSame(start, simpleNvae.getOffendingToken(p1));
		assertNull(simpleNvae.getOffendingToken(p2));

		InputMismatchException ime = new InputMismatchException(p1);
		assertSame(start, ime.getOffendingToken());
		InputMismatchException ime2 = new InputMismatchException(p1, 9, ctx);
		assertEquals(9, ime2.getOffendingState());
		assertSame(ctx, ime2.getContext());

		// LexerNoViableAltException
		CharStream csQ = CharStreams.fromString("q");
		LexerNoViableAltException lnvae = new LexerNoViableAltException(null, csQ, 0, null);
		assertEquals(0, lnvae.getStartIndex());
		assertNull(lnvae.getDeadEndConfigs());
		assertSame(csQ, lnvae.getInputStream());
		assertTrue(lnvae.toString().contains("LexerNoViableAltException") && lnvae.toString().contains("q"));
		assertSame(cfg, new LexerNoViableAltException(null, csQ, 0, cfg).getDeadEndConfigs());

		// FailedPredicateException: PredicateTransition (custom msg, default msg, no-arg) & PrecedencePredicateTransition
		BasicState predSt = addState(atn, new BasicState(), 0);
		BasicState targetSt = addState(atn, new BasicState(), 0);
		predSt.addTransition(new PredicateTransition(targetSt, 2, 3, false));
		p1.setState(predSt.stateNumber);
		FailedPredicateException fpe1 = new FailedPredicateException(p1, "x>0", "custom msg");
		assertEquals("custom msg", fpe1.getMessage());
		assertEquals("x>0", fpe1.getPredicate());
		assertEquals(2, fpe1.getRuleIndex());
		assertEquals(3, fpe1.getPredIndex());
		assertTrue(new FailedPredicateException(p1, "pred").getMessage().contains("pred"));
		FailedPredicateException fpeNoArg = new FailedPredicateException(p1);
		assertNull(fpeNoArg.getPredicate());
		assertNotNull(fpeNoArg.getMessage());

		BasicState precSt = addState(atn, new BasicState(), 0);
		precSt.addTransition(new PrecedencePredicateTransition(targetSt, 0));
		p1.setState(precSt.stateNumber);
		FailedPredicateException fpePrec = new FailedPredicateException(p1, "prec", "msg");
		assertEquals(0, fpePrec.getRuleIndex());
		assertEquals(0, fpePrec.getPredIndex());
	}

	@Test
	public void testM2DfaStatsRankingTieBreakersAndConcurrentPolling() throws Exception {
		// 1. Empty / null / negative clamping + null ATN fallback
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
		assertTrue(empty.getDecisions().isEmpty() && empty.topDecisionsByStates(5).isEmpty() && empty.topDecisionsByBytes(0).isEmpty());
		assertEquals(empty.toSummaryString(), empty.toString());
		assertEquals(0, new MiniParser(streamOfTypes(1), null, true).getDfaStats().getTotalDecisions());
		assertEquals(0, new DummyLexer(CharStreams.fromString("a"), null, new String[] { "DEFAULT_MODE" }).getDfaStats().getTotalDecisions());

		// 2. Rich 3-decision parser ATN stats + tie-breakers + Lexer ATN ASCII/non-ASCII stats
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
		s0.setTarget(1, s0);

		ATNConfigSet fullSet = new ATNConfigSet();
		fullSet.setOutermostConfigSet(true);
		fullSet.add(ATNConfig.create(d1Start, 2, PredictionContext.EMPTY_FULL));
		DFAState s1 = dfa0.addState(new DFAState(dfa0, fullSet.clone(true)));
		for (int tok = 1; tok <= 12; tok++) s1.setTarget(tok, s0);
		dfa0.s0.set(s0);

		ATNConfigSet pSetA = new ATNConfigSet();
		pSetA.add(ATNConfig.create(d1Start, 1, PredictionContext.EMPTY_LOCAL));
		DFAState ps0 = dfa1.addState(new DFAState(dfa1, pSetA.clone(true)));
		ps0.setContextSensitive(pAtn);
		ps0.setContextTarget(0, ps0);
		ps0.setTarget(1, ps0);
		ps0.setTarget(2, ps0);
		ATNConfigSet pSetB = new ATNConfigSet();
		pSetB.add(ATNConfig.create(d2Start, 2, PredictionContext.EMPTY_LOCAL));
		DFAState ps1 = dfa1.addState(new DFAState(dfa1, pSetB.clone(true)));
		ps1.setAcceptState(new AcceptStateInfo(2));
		ATNConfigSet pSetC = new ATNConfigSet();
		pSetC.add(ATNConfig.create(d0Start, 3, PredictionContext.EMPTY_LOCAL));
		dfa1.addState(new DFAState(dfa1, pSetC.clone(true)));
		dfa1.setPrecedenceStartState(0, false, ps0);
		dfa1.setPrecedenceStartState(0, true, ps0);
		pAtn.getCachedContext(PredictionContext.EMPTY_FULL.getChild(10));

		String[] ruleNames = { "stmt", "expr", "atom" };
		DfaStats stats = new MiniParser(streamOfTypes(1), pAtn, AB_VOCAB, ruleNames, false, true).getDfaStats();
		assertEquals(3, stats.getTotalDecisions());
		assertEquals(2, stats.getNonEmptyDecisions());
		assertEquals(5, stats.getTotalDfaStates());
		assertEquals(1, stats.getContextSensitiveDecisions());
		assertEquals(1, stats.getFullContextStates());
		assertEquals(2, stats.getAcceptStates());
		assertEquals(1, stats.getPredicatedStates());
		assertEquals(1, stats.getPredDecisionTreeStates());
		assertTrue(stats.getContextCacheSize() >= 1 && stats.getEstimatedTotalDfaBytes() > 0L);

		DecisionDfaStats dec0 = stats.getDecisions().get(0);
		DecisionDfaStats dec1 = stats.getDecisions().get(1);
		assertEquals("stmt", dec0.getName());
		assertEquals(0, dec0.getCanonicalAcceptStates());
		assertEquals(0, dec0.getShadowFullStates());
		assertFalse(dec0.isPrecedenceDfa());
		assertTrue(dec1.isPrecedenceDfa() && dec1.isContextSensitive());
		assertTrue(dec0.toString().contains("decision=0(stmt)"));
		assertEquals(1, stats.topDecisionsByStates(2).get(0).getDecision());
		assertTrue(stats.topDecisionsByStates(0).isEmpty());
		assertEquals(3, stats.topDecisionsByBytes(3).size());

		// Tie-breakers + unnamed + null DFA entry
		DFA tieA = new DFA(d0Start, 0), tieB = new DFA(d0Start, 1), tieC = new DFA(d0Start, 2);
		DFAState tA = tieA.addState(new DFAState(tieA, sllSet.clone(true)));
		tA.setTarget(1, tA);
		DFAState tB = tieB.addState(new DFAState(tieB, sllSet.clone(true)));
		for (int tok = 1; tok <= 12; tok++) tB.setTarget(tok, tB);
		DFAState tC = tieC.addState(new DFAState(tieC, sllSet.clone(true)));
		tC.setTarget(1, tC);
		DfaStats tieStats = DfaStats.fromDfas(new DFA[] { tieA, tieB, tieC }, false, null, 0, 0L, 0L);
		assertEquals(1, tieStats.topDecisionsByStates(3).get(0).getDecision());
		assertEquals(0, tieStats.topDecisionsByStates(3).get(1).getDecision());
		assertEquals(1, tieStats.topDecisionsByBytes(3).get(0).getDecision());
		assertEquals(0, tieStats.topDecisionsByBytes(3).get(1).getDecision());
		DfaStats emptyTies = DfaStats.fromDfas(new DFA[] { new DFA(d0Start, 0), new DFA(d0Start, 1) }, false, new String[] { "only0" }, 0, 0L, 0L);
		assertEquals(0, emptyTies.topDecisionsByBytes(2).get(0).getDecision());
		DecisionDfaStats unnamedDec0 = pAtn.getDfaStats().getDecisions().get(0);
		assertNull(unnamedDec0.getName());
		assertFalse(unnamedDec0.toString().contains("("));
		assertEquals(1, DfaStats.fromDfas(new DFA[] { dfa0, null }, false, ruleNames, 0, 0L, 0L).getNonEmptyDecisions());

		ATN lAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState m0 = addState(lAtn, new TokensStartState(), 0);
		lAtn.modeToStartState.add(m0);
		DFA lDfa = new DFA(m0, 0);
		lAtn.modeToDFA = new DFA[] { lDfa };
		DFAState ls0 = lDfa.addState(new DFAState(lDfa, new ATNConfigSet()));
		ls0.setTarget('a', ls0);
		ls0.setTarget(0x00E9, ls0);
		DfaStats lexStats = new DummyLexer(CharStreams.fromString("a"), lAtn, new String[] { "DEFAULT_MODE" }).getDfaStats();
		assertEquals("DEFAULT_MODE", lexStats.getDecisions().get(0).getName());
		assertTrue(lexStats.getEstimatedTotalDfaBytes() >= 528L);

		// 3. 5-thread concurrent DFA state promotion + DfaStats polling
		final ATN concAtn = new ATN(ATNType.PARSER, 32);
		final BasicBlockStartState cStart = addState(concAtn, new BasicBlockStartState(), 0);
		cStart.decision = 0;
		concAtn.decisionToState.add(cStart);
		final DFA concDfa = new DFA(cStart, 0);
		concAtn.decisionToDFA = new DFA[] { concDfa };
		final DFAState[] sharedStates = new DFAState[24];
		for (int i = 0; i < sharedStates.length; i++) {
			ATNConfigSet set = new ATNConfigSet();
			set.add(ATNConfig.create(cStart, 1000 + i, PredictionContext.EMPTY_LOCAL));
			sharedStates[i] = concDfa.addState(new DFAState(concDfa, set.clone(true)));
		}
		final CountDownLatch go = new CountDownLatch(1);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		Thread[] threads = new Thread[5];
		for (int t = 0; t < 3; t++) {
			final int tid = t;
			threads[t] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						assertTrue(go.await(15, java.util.concurrent.TimeUnit.SECONDS));
						for (int i = 0; i < 40; i++) {
							ATNConfigSet set = new ATNConfigSet();
							set.add(ATNConfig.create(cStart, tid * 100 + i + 1, PredictionContext.EMPTY_LOCAL));
							DFAState st = concDfa.addState(new DFAState(concDfa, set.clone(true)));
							for (int tok = 1; tok <= 14; tok++) st.setTarget(tok, st);
							DFAState shared = sharedStates[i % sharedStates.length];
							for (int tok = 1 + tid * 5; tok <= 6 + tid * 5; tok++) shared.setTarget(tok, st);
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
						assertTrue(go.await(15, java.util.concurrent.TimeUnit.SECONDS));
						for (int i = 0; i < 120; i++) {
							DfaStats snap = concAtn.getDfaStats(new String[] { "r0" });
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
		try {
			for (Thread th : threads) th.start();
			go.countDown();
			for (Thread th : threads) {
				th.join(15_000L);
				assertFalse("DfaStats worker thread hung", th.isAlive());
			}
		}
		finally {
			go.countDown();
			boolean interrupted = false;
			for (Thread th : threads) {
				if (th != null && th.isAlive()) th.interrupt();
			}
			for (Thread th : threads) {
				if (th != null) {
					try {
						th.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		assertNull(failure.get());
		assertEquals(120 + sharedStates.length, concAtn.getDfaStats().getTotalDfaStates());
	}

	@Test
	public void testHelperEqualsCollectionMissEmptyDfaXPathAndNoViableErrorNode() {
		// Trees.stripChildrenOutOfRange
		ParserRuleContext parent = new ParserRuleContext();
		ParserRuleContext mid = new ParserRuleContext();
		ParserRuleContext displayed = new ParserRuleContext();
		CommonToken far = tokAt(1, "far", 0);
		mid.start = far;
		mid.stop = far;
		mid.parent = parent;
		displayed.parent = mid;
		parent.addChild(mid);
		mid.addChild(displayed);
		Trees.stripChildrenOutOfRange(parent, displayed, 10, 20);
		assertEquals(1, parent.getChildCount());
		assertTrue(parent.getChild(0).getText().contains("...") || parent.getChild(0) instanceof TerminalNode);

		// LexerAction equals contracts & PredictionMode.hasConflictingAltSet
		LexerCustomAction ca = new LexerCustomAction(1, 2);
		assertFalse(ca.equals("x"));
		assertEquals(ca, new LexerCustomAction(1, 2));
		LexerIndexedCustomAction idx = new LexerIndexedCustomAction(0, LexerSkipAction.INSTANCE);
		assertFalse(idx.equals("x"));
		assertEquals(idx, new LexerIndexedCustomAction(0, LexerSkipAction.INSTANCE));
		LexerActionExecutor ex = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		assertFalse(ex.equals("x"));
		assertEquals(ex, new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE }));
		LexerChannelAction chAct = new LexerChannelAction(2);
		assertTrue(chAct.equals(chAct) && !chAct.equals("x") && !chAct.equals(new LexerChannelAction(3)) && chAct.equals(new LexerChannelAction(2)));
		LexerTypeAction tyAct = new LexerTypeAction(5);
		assertTrue(tyAct.equals(tyAct) && !tyAct.equals("x") && !tyAct.equals(new LexerTypeAction(6)));

		BitSet one = new BitSet();
		one.set(1);
		assertFalse(PredictionMode.hasConflictingAltSet(Collections.singletonList(one)));
		assertFalse(PredictionMode.hasConflictingAltSet(Collections.<BitSet>emptyList()));

		// Array2DHashSet / FlexibleHashMap miss & empty DFA toString & XPath invalid
		Array2DHashSet<String> set = new Array2DHashSet<String>(ObjectEqualityComparator.INSTANCE, 8, 1);
		assertNull(set.get("missing"));
		set.add("a");
		set.add("b");
		set.add("c");
		assertFalse(set.remove("zzz"));
		Array2DHashSet<String> keep = new Array2DHashSet<String>(ObjectEqualityComparator.INSTANCE, 8, 1);
		keep.add("a");
		keep.add("c");
		set.retainAll(keep);
		assertTrue(set.contains("a") && !set.contains("b"));

		FlexibleHashMap<String, String> map = new FlexibleHashMap<String, String>();
		map.put("a", "1");
		assertNull(map.get("b"));
		assertNull(map.get(null));

		ATN dfaAtn = new ATN(ATNType.PARSER, 2);
		BasicState ds = addState(dfaAtn, new BasicState(), 0);
		assertEquals("", new DFA(ds, 0).toString(VocabularyImpl.EMPTY_VOCABULARY, new String[] { "s" }));

		final ParserInterpreter xpParser = new ParserInterpreter("P", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("s"), new ATN(ATNType.PARSER, 2), streamOfTypes(1));
		assertThrows(RuntimeException.class, () -> XPath.findAll(new ParserRuleContext(), "///", xpParser));

		// ParserInterpreter no-viable recover with silent error listener (no stderr noise)
		ATN choiceAtn = buildChoiceAtn(3, 1, 2);
		ParserInterpreter recP = new ParserInterpreter("P", AB_VOCAB, Collections.singletonList("s"), choiceAtn, streamOfTypes(3));
		recP.removeErrorListeners();
		recP.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void recover(Parser recognizer, RecognitionException e) {}
		});
		assertNotNull(recP.parse(0));
	}

	@Test
	public void testErrorMessageContextFallbacksAndParserDiagnosticsEmptyLocalDag() {
		ATN seqAtn = ParserTestSupport.buildSequenceAtn(4, 1, 2);
		Parser pNoVocab = new ParserTestSupport.MiniParser(streamOfTypes(1), seqAtn, true) {
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String[] getRuleNames() { return new String[] { "r0", null }; }
		};
		ErrorMessageContext emc1 = new ErrorMessageContext(
			pNoVocab, 1, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH, 2, 1, null, null, null);
		assertEquals("2", emc1.formatExpected());
		assertEquals("", emc1.formatRule());
		assertEquals("", emc1.formatCaller());
		Parser pWithVocab = new ParserTestSupport.MiniParser(streamOfTypes(1), seqAtn, true);
		ErrorMessageContext emcVocab = new ErrorMessageContext(
			pWithVocab, 0, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH, 2, 1, null, null, null);
		assertEquals(AB_VOCAB.getDisplayName(2), emcVocab.formatExpected());
		ErrorMessageContext emcOob = new ErrorMessageContext(
			pNoVocab, 9, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH, 2, 1, null, null, null);
		assertEquals("", emcOob.formatRule());
		Parser pNullNames = new ParserTestSupport.MiniParser(streamOfTypes(1), seqAtn, true) {
			@Override public String[] getRuleNames() { return null; }
		};
		ErrorMessageContext emcNullNames = new ErrorMessageContext(
			pNullNames, 0, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH, 2, 1, null, null, null);
		assertEquals("", emcNullNames.formatRule());
		assertEquals("a\\ud800", ErrorMessageContext.sanitize("a\uD800", 32));
		assertEquals("a\\ud800x", ErrorMessageContext.sanitize("a\uD800x", 32));

		// ParserDiagnostics.reachesEmptyLocal: distinct alts so ATNConfigSet does not merge EMPTY_LOCAL into EMPTY_FULL
		Parser pDiag = new ParserTestSupport.MiniParser(streamOfTypes(3), seqAtn, true);
		ParserRuleContext diagCtx = new ParserRuleContext();
		pDiag._ctx = diagCtx;
		org.antlr.v4.runtime.atn.PredictionContext emptyLocalPlus = org.antlr.v4.runtime.atn.PredictionContext.join(
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(1),
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL);
		org.antlr.v4.runtime.atn.PredictionContext sharedParent =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL.getChild(2);
		org.antlr.v4.runtime.atn.PredictionContext diamond = org.antlr.v4.runtime.atn.PredictionContext.join(
			sharedParent.getChild(0), sharedParent.getChild(1));
		org.antlr.v4.runtime.atn.PredictionContext withNullParent = org.antlr.v4.runtime.atn.PredictionContext.join(
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL.getChild(1),
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL);
		org.antlr.v4.runtime.atn.ATNConfigSet deadEnds = new org.antlr.v4.runtime.atn.ATNConfigSet();
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(seqAtn.ruleToStopState[0], 1, emptyLocalPlus));
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(seqAtn.ruleToStopState[0], 2, diamond));
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(seqAtn.ruleToStopState[0], 3, withNullParent));
		NoViableAltException nvae = new NoViableAltException(
			pDiag, pDiag.getInputStream(), pDiag.getCurrentToken(), pDiag.getCurrentToken(), deadEnds, diagCtx);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvae));
		// Also outermostConfigSet == true -> outerPredCtx == null branch at ParserDiagnostics:598
		deadEnds.setOutermostConfigSet(true);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvae));
	}
}
