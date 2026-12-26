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
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;

import static org.antlr.v4.runtime.ParserTestSupport.AB_VOCAB;
import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.RecordingParseListener;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildSequenceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildTwoRuleChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTypes;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.ThrowingAction;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureOut;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link Parser} compact generated-parser hooks,
 * {@link Parser#_canDirectPrecSwitch}, trace/trim/profiling listeners,
 * recursion-context management, and left-factored rule entry.
 */
public class TestParserCompactHooksAndTrace {

	private static ParserInterpreter simpleInterp(ATN atn, int... types) {
		ParserInterpreter p = new ParserInterpreter("P.g4", AB_VOCAB,
			Collections.singletonList("s"), atn, streamOfTypes(types));
		p.removeErrorListeners();
		return p;
	}

	@Test
	public void compactHooksTryFastSllStarPredictAndCanDirectPrecSwitch() {
		ATN choice3 = buildChoiceAtn(4, 1, 2, 4);
		int decSt = choice3.getDecisionState(0).stateNumber;
		int b1St = 4, b2St = 5, b4St = 6, endSt = 3, stopSt = choice3.ruleToStopState[0].stateNumber;

		class TrackedCtx extends ParserRuleContext {
			int alt;
			TrackedCtx(ParserRuleContext parent, int inv) { super(parent, inv); }
			@Override public int getAltNumber() { return alt; }
			@Override public void setAltNumber(int a) { alt = a; }
		}
		MiniParser hp = new MiniParser(streamOfTypes(1, 2, 3, 1, 1, 2, 4), choice3, true);
		ParserRuleContext root = hp._enter(new TrackedCtx(null, -1), 0, 0);
		assertSame(root, hp._ctx);
		ParserRuleContext child = hp._enter1(new TrackedCtx(hp._ctx, 0), 0, 0);
		assertEquals(1, child.getAltNumber());
		hp.exitRule();
		assertEquals(1, hp._lt1(b1St).getType());
		assertEquals(1, hp._matchSet2(b1St, 1, 2).getType());
		assertEquals(2, hp._matchSetMask(b2St, 0, (1L << 2) | (1L << 3)).getType());
		assertEquals(3, hp._matchWildcard(endSt).getType());
		hp._matchOpt(decSt, b1St, 99);
		hp._matchOpt(decSt, b1St, 1);
		hp._matchOptPredict(decSt, b1St, 0, 2, 2);
		hp._matchOptPredict(decSt, b1St, 0, 1, 1);
		hp._matchStarPredict(decSt, b2St, decSt, 0, 2, 2);
		assertEquals(4, hp._match(b4St, 4).getType());
		hp.setErrorHandler(new DefaultErrorStrategy());
		assertEquals(0, hp._syncPredictDeferred(decSt, 0));
		DefaultErrorStrategy strat = (DefaultErrorStrategy) hp.getErrorHandler();
		strat.beginErrorCondition(hp);
		assertTrue(strat.tryFastSync(hp, decSt));
		strat.endErrorCondition(hp);

		ParserRuleContext dAlt = hp._enterDeferredAlt(new TrackedCtx(hp._ctx, 0), 0, 0, decSt, 2);
		assertEquals(2, dAlt.getAltNumber());
		assertEquals(3, hp._swapOuterAlt(new TrackedCtx(dAlt.getParent(), 0), 3).getAltNumber());
		hp.exitRule();

		ParserRuleContext parentCtx = hp._ctx;
		hp._precedenceStack.push(0);
		assertEquals(1, hp._enterRecAlt(new TrackedCtx(parentCtx, 0), decSt).getAltNumber());
		hp._enterRecDeferred(new TrackedCtx(parentCtx, 0), 0, 0);
		hp._unrollDeferredRec(parentCtx);
		assertSame(parentCtx, hp._ctx);

		NoViableAltException nvae = new NoViableAltException(hp);
		hp._recover(root, nvae);
		assertSame(nvae, root.exception);
		assertEquals(Token.EOF, hp._matchEOF(stopSt).getType());
		hp.exitRule();

		// _enterDeferred, _enterDeferredError, _enterRecDeferredError, _prec, _sync, _syncPredict, _adaptivePredict
		ATN twoRule = buildTwoRuleChoiceAtn();
		MiniParser p2 = new MiniParser(streamOfTypes(1, 2), twoRule, AB_VOCAB, new String[] { "r0", "r1" }, false, true);
		ParserRuleContext dCtx = new ParserRuleContext();
		p2._enterDeferred(dCtx, twoRule.ruleToStartState[0].stateNumber, 0, twoRule.ruleToStartState[1].stateNumber);
		assertEquals(twoRule.ruleToStartState[1].stateNumber, p2.getState());
		assertTrue(p2._prec(0) && !p2._prec(-1));
		int d0St = twoRule.getDecisionState(0).stateNumber;
		p2._sync();
		p2._sync(d0St);
		assertEquals(1, p2._syncPredict(d0St, 0));
		assertEquals(1, p2._adaptivePredict(0));
		p2.setErrorHandler(new BailErrorStrategy());
		p2._sync();
		p2._sync(d0St);
		assertEquals(1, p2._syncPredict(d0St, 0));
		p2.setState(4);
		assertSame(dCtx, p2._enterDeferredError(dCtx, 1, 0));
		assertEquals(4, p2.getState());
		p2.setState(6);
		ParserRuleContext recErr = new ParserRuleContext();
		assertSame(recErr, p2._enterRecDeferredError(recErr, 2, 0));
		assertEquals(6, p2.getState());

		// Pure tryFastSll contract on cold/warm/LL_EXACT_AMBIG/force_global_context/custom sync
		hp.setInputStream(streamOfTypes(1));
		hp.setErrorHandler(new DefaultErrorStrategy());
		choice3.clearDFA();
		assertEquals(0, hp._syncPredictDeferred(decSt, 0));
		assertEquals(1, hp._interp.adaptivePredict(hp._input, 0, new TrackedCtx(null, -1)));
		assertEquals(1, hp._syncPredictDeferred(decSt, 0));
		hp._interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, hp._syncPredictDeferred(decSt, 0));
		hp._interp.setPredictionMode(PredictionMode.LL);
		hp._interp.force_global_context = true;
		assertEquals(0, hp._syncPredictDeferred(decSt, 0));
		hp._interp.force_global_context = false;
		hp.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) { super.sync(r); }
		});
		assertEquals(0, hp._syncPredictDeferred(decSt, 0));

		final int[] customSyncs = new int[1];
		hp._errHandler = new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				customSyncs[0]++;
				super.sync(r);
			}
		};
		hp._sync(decSt);
		assertEquals(1, hp._syncLa(decSt));
		assertEquals(2, customSyncs[0]);
		hp.setErrorHandler(new BailErrorStrategy());
		hp._sync(decSt);
		assertEquals(1, hp._syncLa(decSt));

		// _matchStarPredict 0 iterations and 2 iterations
		ATN oneStar = new ATN(ATNType.PARSER, 1);
		RuleStartState ss = addState(oneStar, new RuleStartState(), 0);
		RuleStopState se = addState(oneStar, new RuleStopState(), 0);
		ss.stopState = se;
		StarLoopEntryState sle = addState(oneStar, new StarLoopEntryState(), 0);
		BasicBlockStartState sbs = addState(oneStar, new BasicBlockStartState(), 0);
		BlockEndState sbe = addState(oneStar, new BlockEndState(), 0);
		sbs.endState = sbe;
		StarLoopbackState slb = addState(oneStar, new StarLoopbackState(), 0);
		LoopEndState slend = addState(oneStar, new LoopEndState(), 0);
		slend.loopBackState = slb;
		oneStar.ruleToStartState = new RuleStartState[] { ss };
		oneStar.ruleToStopState = new RuleStopState[] { se };
		oneStar.defineDecisionState(sle);
		ss.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(slend));
		sbs.addTransition(new AtomTransition(sbe, 1));
		sbe.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		slend.addTransition(new EpsilonTransition(se));
		oneStar.clearDFA();

		MiniParser star0 = new MiniParser(streamOfTypes(), oneStar, true);
		star0._ctx = new ParserRuleContext();
		star0._matchStarPredict(sle.stateNumber, sbs.stateNumber, slb.stateNumber, 0, 1, 1);
		assertEquals(Token.EOF, star0.getCurrentToken().getType());

		MiniParser star2 = new MiniParser(streamOfTypes(1, 1), oneStar, true);
		star2._ctx = new ParserRuleContext();
		star2._matchStarPredict(sle.stateNumber, sbs.stateNumber, slb.stateNumber, 0, 1, 1);
		assertEquals(2, star2.getCurrentToken().getTokenIndex());

		// _canDirectPrecSwitch across all handler, simulator, and listener gates
		MiniParser precP = new MiniParser(streamOfTypes(), buildSequenceAtn(2, 1), true);
		assertTrue(precP._canDirectPrecSwitch());
		precP.setErrorHandler(new BailErrorStrategy());
		assertTrue(precP._canDirectPrecSwitch());
		precP.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) { super.sync(r); }
		});
		assertFalse(precP._canDirectPrecSwitch());
		precP.setErrorHandler(new DefaultErrorStrategy());
		precP._errHandler = new BailErrorStrategy();
		assertFalse(precP._canDirectPrecSwitch());
		precP.setErrorHandler(new DefaultErrorStrategy());
		precP.setProfile(true);
		assertFalse(precP._canDirectPrecSwitch());
		precP.setProfile(false);
		ParserATNSimulator sim = precP.getInterpreter();
		sim.optimize_ll1 = false;
		assertFalse(precP._canDirectPrecSwitch());
		sim.optimize_ll1 = true;
		sim.always_try_local_context = false;
		assertFalse(precP._canDirectPrecSwitch());
		sim.always_try_local_context = true;
		sim.force_global_context = true;
		assertFalse(precP._canDirectPrecSwitch());
		sim.force_global_context = false;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(precP._canDirectPrecSwitch());
		sim.setPredictionMode(PredictionMode.LL);
		precP.addParseListener(new RecordingParseListener());
		assertFalse(precP._canDirectPrecSwitch());
		precP.removeParseListeners();
		assertTrue(precP._canDirectPrecSwitch());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void traceTrimProfileRecursionLeftFactoredAndNullListenerGuard() throws Exception {
		ATN seqAtn = buildSequenceAtn(2, 1);
		final ParserInterpreter p = simpleInterp(seqAtn, 1);

		// 1. setTrace(true/true/false) + TraceListener.visitErrorNode + dumpDFA captured cleanly
		assertFalse(p.isTrace());
		String out = captureOut(new ThrowingAction() {
			@Override public void run() {
				p.setTrace(true);
				assertTrue(p.isTrace());
				p.setTrace(true);
				assertNotNull(p.parse(0));
				p.new TraceListener().visitErrorNode(new ErrorNodeImpl(new CommonToken(Token.INVALID_TYPE, "x")));
				p.dumpDFA();
			}
		});
		assertTrue(out.contains("enter") || out.contains("consume") || out.contains("exit"));
		p.setTrace(false);
		assertFalse(p.isTrace());

		// 2. setTrimParseTree & TrimToSizeListener (ArrayList and LinkedList)
		assertFalse(p.getTrimParseTree());
		p.setTrimParseTree(true);
		p.setTrimParseTree(true);
		assertTrue(p.getTrimParseTree());
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
		p.setTrimParseTree(false);
		assertFalse(p.getTrimParseTree());

		Parser.TrimToSizeListener trim = Parser.TrimToSizeListener.INSTANCE;
		ParserRuleContext arrCtx = new ParserRuleContext();
		arrCtx.children = new ArrayList<ParseTree>();
		arrCtx.children.add(new TerminalNodeImpl(new CommonToken(1, "x")));
		trim.enterEveryRule(arrCtx);
		trim.visitTerminal(new TerminalNodeImpl(new CommonToken(1, "x")));
		trim.visitErrorNode(new ErrorNodeImpl(new CommonToken(Token.INVALID_TYPE)));
		trim.exitEveryRule(arrCtx);
		ParserRuleContext linkCtx = new ParserRuleContext();
		linkCtx.children = new LinkedList<ParseTree>();
		trim.exitEveryRule(linkCtx);
		assertTrue(linkCtx.children.isEmpty());

		// 3. setProfile & getParseInfo & addParseListener(null) & empty precedence stack
		assertNull(p.getParseInfo());
		p.setProfile(true);
		assertTrue(p.getInterpreter() instanceof ProfilingATNSimulator);
		assertNotNull(p.getParseInfo());
		p.setProfile(true);
		p.setProfile(false);
		assertFalse(p.getInterpreter() instanceof ProfilingATNSimulator);
		p.setProfile(false);
		try {
			p.addParseListener(null);
			fail();
		}
		catch (NullPointerException ex) { assertEquals("listener", ex.getMessage()); }

		p._precedenceStack.clear();
		assertEquals(-1, p.getPrecedence());

		// 4. enterRecursionRule (parent!=null with & without listeners, deprecated overload),
		//    pushNewRecursionContext (_ltMinus1Slow when cachedLTMinus1==null), unrollRecursionContexts, enterLeftFactoredRule
		MiniParser recP = new MiniParser(streamOfTypes(1, 2, 1), seqAtn, true);
		ParserRuleContext rp = new ParserRuleContext();
		ParserRuleContext rc1 = new ParserRuleContext(rp, 0);
		recP._parseListeners = null;
		recP.enterRecursionRule(rc1, 0, 0, 5);
		assertSame(rc1, recP._ctx);
		assertEquals(5, recP.getPrecedence());
		assertTrue(recP.precpred(rc1, 5) && recP.precpred(rc1, 6) && !recP.precpred(rc1, 4));
		RecordingParseListener rLis = new RecordingParseListener();
		recP.addParseListener(rLis);
		ParserRuleContext rc2 = new ParserRuleContext(rp, 0);
		recP.enterRecursionRule(rc2, 0, 0, 5);
		assertSame(rc2, recP._ctx);

		// _ltMinus1Slow when cachedLTMinus1 is null during pushNewRecursionContext
		CommonTokenStream ts = (CommonTokenStream) recP.getInputStream();
		ts.consume();
		ts.cachedLTMinus1 = null;
		recP.pushNewRecursionContext(new ParserRuleContext(rp, 0), 0, 0);
		assertNotNull(rc2.stop);
		recP.unrollRecursionContexts(rp);

		// Tree-ON, Tree-OFF, and Tree-ON + listeners + root unroll (parent == null)
		for (int mode = 0; mode < 3; mode++) {
			MiniParser mp = new MiniParser(streamOfTypes(1, 2, 1), seqAtn, true);
			mp.setBuildParseTree(mode != 1);
			RecordingParseListener lis = mode == 2 ? new RecordingParseListener() : null;
			if (lis != null) mp.addParseListener(lis);
			ParserRuleContext outer = mode == 2 ? null : new ParserRuleContext(null, -1);
			if (outer != null) mp.enterRule(outer, 0, 0);
			ParserRuleContext rA = new ParserRuleContext(outer, 10);
			mp.enterRecursionRule(rA, 0, 0, 0);
			mp.consume();
			ParserRuleContext rB = new ParserRuleContext(outer, 20);
			mp.pushNewRecursionContext(rB, 0, 0);
			assertEquals(mode == 1 ? 0 : 1, rB.getChildCount());
			if (mode != 2) mp.consume();
			mp.unrollRecursionContexts(outer);
			assertSame(outer, mp._ctx);
			if (mode == 2) {
				assertNull(mp.lastConsumed);
				assertEquals(Arrays.asList("enter:10", "T:a", "enter:20", "exit:20"), lis.events);
			}
		}

		// enterLeftFactoredRule with & without tree/listener + deprecated 2-arg enterRecursionRule
		MiniParser lfP = new MiniParser(streamOfTypes(1), seqAtn, true);
		ParserRuleContext lfParent = new ParserRuleContext();
		ParserRuleContext factored = new ParserRuleContext(lfParent, 0);
		lfParent.addChild(factored);
		lfP.setContext(lfParent);
		RecordingParseListener lfLis = new RecordingParseListener();
		lfP.addParseListener(lfLis);
		ParserRuleContext lfCtx = new ParserRuleContext(lfParent, 0);
		lfP.enterLeftFactoredRule(lfCtx, 0, 0);
		assertSame(lfCtx, lfP.getContext());
		assertSame(lfCtx, factored.parent);
		assertFalse(lfLis.events.isEmpty());
		lfP.removeParseListeners();
		lfP.setBuildParseTree(false);
		ParserRuleContext lfCtx2 = new ParserRuleContext(lfCtx, 0);
		lfP.enterLeftFactoredRule(lfCtx2, 0, 0);
		assertSame(lfCtx2, lfP.getContext());
		lfP.enterRecursionRule(new ParserRuleContext(), 0);
		assertTrue(lfP.getPrecedence() >= 0);

		// Public token-stream / token-factory / context / error-node setters & getters
		CommonTokenStream ts1 = streamOfTypes(1), ts2 = streamOfTypes(2);
		MiniParser apiP = new MiniParser(ts1, seqAtn, true);
		assertSame(ts1, apiP.getTokenStream());
		apiP.setTokenStream(ts2);
		assertSame(ts2, apiP.getTokenStream());
		CommonTokenFactory customTf = new CommonTokenFactory(true);
		apiP.setTokenFactory(customTf);
		assertSame(customTf, apiP.getTokenFactory());
		assertNotNull(apiP.createErrorNode(new ParserRuleContext(), tokAt(1, "x", 0)));
		assertFalse(apiP.inContext("nope"));
		assertEquals(0, apiP.getNumberOfSyntaxErrors());
		assertSame(apiP.getContext(), apiP.getRuleContext());
		assertNotNull(apiP.getSourceName());
		apiP.setState(0);
		apiP.isExpectedToken(1);
		assertNotNull(apiP.getExpectedTokensWithinCurrentRule());

		// _matchSetEOF with EOF token sets matchedEOF; _matchStar loops >= 2 iterations;
		// ParserErrorDispatchSupport syncs errorRecoveryMode when new handler is already in recovery;
		// custom getErrorListenerDispatch clears FLAG_DEFAULT_ERROR_DISPATCH
		MiniParser customDisp = new MiniParser(streamOfTypes(1, 1, 2), seqAtn, false) {
			@Override public ParserErrorListener getErrorListenerDispatch() { return super.getErrorListenerDispatch(); }
		};
		assertTrue(customDisp._getErrorListenerReportMask() != 0);
		customDisp.removeErrorListeners();
		customDisp.enterRule(new ParserRuleContext(), 0, 0);
		customDisp._matchStar(0, 0, 0, 1);
		assertEquals(2, customDisp.getCurrentToken().getType());
		DefaultErrorStrategy inRec = new DefaultErrorStrategy();
		inRec.beginErrorCondition(customDisp);
		customDisp.setErrorHandler(inRec);
		assertTrue(customDisp.errorRecoveryMode);
		inRec.endErrorCondition(customDisp);
		customDisp.setErrorHandler(inRec);
		customDisp._matchSetEOF(tokAt(Token.EOF, "<EOF>", 3), true);
		assertTrue(customDisp.isMatchedEOF());
	}
}
