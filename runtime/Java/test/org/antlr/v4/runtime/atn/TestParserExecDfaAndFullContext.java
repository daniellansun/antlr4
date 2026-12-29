/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.*;
import org.junit.Test;

import java.io.*;
import java.util.*;
import java.util.concurrent.CyclicBarrier;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link ParserATNSimulator} DFA execution, global/full-context
 * prediction, {@link ShadowFullDFA} guards and stream parity, warm multi-token
 * SLL fast paths, concurrent start-state races, and {@link DFA#isSllDecision()}.
 */
public class TestParserExecDfaAndFullContext {

	/** {@code s : A | B ;} with wide {@code maxTokenType=5} for ERROR-edge tests. */
	static ATN buildWideAorB() {
		AtnBuilder b = AtnBuilder.parser(5);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		eps(r0, blk);
		atom(blk, blk.endState, 1);
		atom(blk, blk.endState, 2);
		eps(blk.endState, r0.stopState);
		return b.build();
	}

	/** Precedence {@code StarLoopEntryState} ATN with {@code precedenceRuleDecision=true}. */
	static ATN buildPrecedenceStarAtn() {
		AtnBuilder b = AtnBuilder.parser(3);
		RuleStartState r0 = b.precRule(0);
		StarLoopEntryState entry = b.starLoop(0);
		entry.precedenceRuleDecision = true;
		entry.precedenceLoopbackStates = new BitSet();
		StarBlockStartState blk = (StarBlockStartState) entry.transition(0).target;
		LoopEndState end = (LoopEndState) entry.transition(1).target;
		BasicState primary = b.basic(0);
		eps(r0, entry);
		atom(blk, blk.endState, 2);
		precPred(blk.endState, entry.loopBackState, 0);
		eps(end, primary);
		atom(primary, r0.stopState, 1);
		b.atn.decisionToDFA = null;
		return b.build();
	}

	static int findFirstRuleInvokeState(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					if (st.transition(i) instanceof RuleTransition) {
						return st.stateNumber;
					}
				}
			}
		}
		return -1;
	}

	static ParserInterpreter filledParser(ATN atn, List<String> rules, int... toks) {
		ParserInterpreter p = createParser(atn, vocabABC(), rules, toks);
		((CommonTokenStream) p.getInputStream()).fill();
		return p;
	}

	static ParserATNSimulator baseSimNoLl1(Parser parser, ATN atn) {
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.optimize_ll1 = false;
		return sim;
	}

	private static ATNConfigSet singletonSet(ATNState s, int alt, PredictionContext ctx, PredictionContextCache cache) {
		ATNConfigSet set = new ATNConfigSet();
		set.add(ATNConfig.create(s, alt, ctx), cache);
		return set;
	}

	private static DFAState acceptState(DFA dfa, ATNConfigSet cfgs, int alt) {
		DFAState s = new DFAState(dfa, cfgs);
		s.setAcceptState(new AcceptStateInfo(alt));
		return s;
	}

	static void reparse(ParserInterpreter p, ParserATNSimulator sim) {
		p.getInputStream().seek(0);
		p.reset();
		if (sim != null) {
			p.setInterpreter(sim);
		}
		assertNotNull(p.parse(0));
	}

	private static void assertWarmMiss(ParserATNSimulator sim, DFA dfa, TokenStream in, int start, ParserRuleContext ctx, boolean prec) {
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, in, start, ctx, prec));
	}

	private static void assertShadowPredict(ParserATNSimulator sim, DFA dfa, TokenStream in, ParserRuleContext ctx, int exp, boolean warm) {
		assertEquals(exp, ShadowFullDFA.predict(sim, dfa, in, 0, ctx, false));
		if (warm) {
			assertEquals(exp, ShadowFullDFA.tryWarmPredict(sim, dfa, in, 0, ctx, false));
		}
		assertEquals(exp, ShadowFullDFA.predict(sim, dfa, in, 0, ctx, false));
		assertEquals(0, in.index());
	}

	private static void assertExecNvae(ParserATNSimulator sim, DFA dfa, TokenStream in, SimulatorState st, boolean useAtn) {
		try {
			if (useAtn) {
				sim.execATN(dfa, in, 0, st);
			}
			else {
				sim.execDFA(dfa, in, 0, st);
			}
			fail();
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void execDfaErrorEdgesNullReachTransientFullAndSetReachableTarget() {
		ATN atn = buildWideAorB();
		List<String> sRule = Collections.singletonList("s");
		ParserInterpreter warm = filledParser(atn, sRule, 1);
		ParserATNSimulator warmSim = baseSimNoLl1(warm, atn);
		warm.setInterpreter(warmSim);
		assertEquals(1, warmSim.adaptivePredict(warm.getInputStream(), 0, new ParserRuleContext()));
		// Non-accept s0 with ERROR edge on token 3 hits execDFA ERROR branch + SingletonEdgeMap overwrites
		DFA dfa = atn.decisionToDFA[0];
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet s0c = singletonSet(atn.decisionToState.get(0), 1, PredictionContext.EMPTY_LOCAL, cache);
		DFAState errS0 = new DFAState(dfa, s0c);
		errS0.setTarget(3, ATNSimulator.ERROR);
		errS0.setTarget(3, ATNSimulator.ERROR);
		errS0.setTarget(3, new DFAState(dfa, s0c));
		errS0.setTarget(3, ATNSimulator.ERROR);
		ParserInterpreter p2 = filledParser(atn, sRule, 3);
		p2.removeErrorListeners();
		ParserATNSimulator sim2 = baseSimNoLl1(p2, atn);
		assertExecNvae(sim2, dfa, p2.getInputStream(), new SimulatorState(new ParserRuleContext(), errS0, false, null), false);
		// execATN null reach path & transient full-context empty reach (!enable_global_context_dfa, stateNumber < 0)
		ATNConfigSet s0c2 = singletonSet(atn.decisionToState.get(0), 1, PredictionContext.EMPTY_LOCAL, cache);
		s0c2.add(ATNConfig.create(atn.decisionToState.get(0), 2, PredictionContext.EMPTY_LOCAL), cache);
		assertExecNvae(sim2, dfa, p2.getInputStream(), new SimulatorState(new ParserRuleContext(), new DFAState(dfa, s0c2), false, null), true);
		sim2.enable_global_context_dfa = false;
		assertEquals(ATNSimulator.ERROR, sim2.computeTargetState(dfa, new DFAState(dfa, s0c2), ParserRuleContext.emptyContext(), 3, true, cache).getItem1());
		// Narrow A|B high-symbol ERROR edge & getReachableTarget(SetTransition)
		ATN narrow = buildParserAorB();
		ParserInterpreter pn = filledParser(narrow, sRule, 1);
		ParserATNSimulator nSim = baseSimNoLl1(pn, narrow);
		SimulatorState st = nSim.computeStartState(narrow.decisionToDFA[0], new ParserRuleContext(), false);
		st.s0.setTarget(99, ParserATNSimulator.ERROR);
		assertEquals(1, nSim.execDFA(narrow.decisionToDFA[0], pn.getInputStream(), 0, st));
		ATNConfig cfg = new ATNConfig(narrow.states.get(0), 1, PredictionContext.EMPTY_FULL);
		SetTransition setTr = new SetTransition(narrow.states.get(1), IntervalSet.of(1, 2));
		assertNotNull(nSim.getReachableTarget(cfg, setTr, 1));
		assertNull(nSim.getReachableTarget(cfg, setTr, 9));
	}

	@Test
	public void execDfaContextSymbolWalkFailoverAndNullRemaining() {
		ATN atn = buildParserAorB();
		ParserInterpreter p = filledParser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = baseSimNoLl1(p, atn);
		p.setInterpreter(sim);
		sim.enable_global_context_dfa = true;
		DFA dfa = atn.decisionToDFA[0];
		PredictionContextCache cache = new PredictionContextCache();
		BasicState mid = new BasicState();
		mid.stateNumber = 900;
		atn.addState(mid);
		ATNConfigSet s0cfgs = singletonSet(mid, 1, PredictionContext.EMPTY_FULL.getChild(1), cache);
		DFAState s0 = new DFAState(dfa, s0cfgs);
		s0.setContextSensitive(atn);
		s0.setContextSymbol(1);
		ATNConfigSet leafCfgs = singletonSet(atn.ruleToStopState[0], 1, PredictionContext.EMPTY_FULL, cache);
		s0.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, acceptState(dfa, leafCfgs, 1));
		dfa.s0full.compareAndSet(null, s0);
		ParserRuleContext empty = new ParserRuleContext();
		assertEquals(1, sim.execDFA(dfa, p.getInputStream(), 0, new SimulatorState(empty, s0, true, empty)));
		ParserATNSimulator subSim = new ParserATNSimulator(p, atn) { };
		subSim.enable_global_context_dfa = true;
		assertEquals(1, subSim.execDFA(dfa, p.getInputStream(), 0, new SimulatorState(empty, s0, true, empty)));
		// Missing context target -> failover to execATN
		DFAState noTarget = new DFAState(dfa, s0cfgs);
		noTarget.setContextSensitive(atn);
		noTarget.setContextSymbol(1);
		try { sim.execDFA(dfa, p.getInputStream(), 0, new SimulatorState(empty, noTarget, true, empty)); }
		catch (RecognitionException ignored) { }
		// Nested remainingOuterContext -> walks returnState target and pops parent
		ATN callAtn = buildParserRuleCall();
		ParserInterpreter pc = filledParser(callAtn, Arrays.asList("s", "t"), 1);
		ParserATNSimulator cSim = baseSimNoLl1(pc, callAtn);
		cSim.optimize_tail_calls = false;
		int inv = findFirstRuleInvokeState(callAtn);
		ParserRuleContext child = new ParserRuleContext(new ParserRuleContext(), inv);
		DFA cDfa = new DFA(dfa.atnStartState, 0);
		DFAState cs0 = new DFAState(cDfa, s0cfgs.clone(true));
		cs0.setContextSensitive(callAtn);
		cs0.setContextSymbol(1);
		cs0.setContextTarget(cSim.getReturnState(child), acceptState(cDfa, leafCfgs, 1));
		assertEquals(1, cSim.execDFA(cDfa, pc.getInputStream(), 0, new SimulatorState(child, cs0, true, child)));
		// remainingOuterContext == null -> falls back to execATN and throws NoViableAltException
		DFAState ctxNullS0 = new DFAState(dfa, s0cfgs.clone(true));
		ctxNullS0.setContextSensitive(atn);
		ctxNullS0.setContextSymbol(1);
		assertExecNvae(sim, dfa, primedStream(1), new SimulatorState(ParserRuleContext.EMPTY, ctxNullS0, true, null), false);
	}

	@Test
	@SuppressWarnings("deprecation")
	public void computeStartStateGetStartStateAndGlobalContextDfaModes() throws Exception {
		ATN cs = buildParserContextSensitive();
		List<String> rules = Arrays.asList("s", "t");
		ParserInterpreter p = filledParser(cs, rules, 1, 2);
		ParserATNSimulator sim = baseSimNoLl1(p, cs);
		sim.enable_global_context_dfa = true;
		sim.optimize_tail_calls = false;

		int invoke = findFirstRuleInvokeState(cs);
		assertTrue(invoke >= 0);
		ParserRuleContext leaf = new ParserRuleContext(new ParserRuleContext(new ParserRuleContext(), invoke), invoke);
		DFA csDfa = cs.decisionToDFA[0];

		assertNull(sim.getStartState(csDfa, p.getInputStream(), leaf, false));
		assertNull(sim.getStartState(csDfa, p.getInputStream(), leaf, true));
		assertTrue(sim.computeStartState(csDfa, leaf, true).useContext);
		assertNotNull(sim.computeStartState(csDfa, leaf, true));
		SimulatorState got = sim.getStartState(csDfa, p.getInputStream(), leaf, true);
		if (got != null) {
			assertTrue(got.useContext);
		}

		DFAState s0full = csDfa.s0full.get();
		if (s0full != null && !s0full.configs.isOutermostConfigSet()) {
			s0full.setContextSensitive(cs);
			DFAState leafD = sim.addDFAState(csDfa,
				singletonSet(cs.ruleToStopState[0], 1, PredictionContext.EMPTY_FULL, new PredictionContextCache()), new PredictionContextCache());
			s0full.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, leafD);
			s0full.setContextTarget(((RuleTransition) cs.states.get(invoke).transition(0)).followState.stateNumber, leafD);
			sim.getStartState(csDfa, p.getInputStream(), ParserRuleContext.emptyContext(), true);
			sim.computeStartState(csDfa, ParserRuleContext.emptyContext(), true);
			sim.computeStartState(csDfa, leaf, true);
		}

		sim.enable_global_context_dfa = false;
		cs.clearDFA();
		assertNotNull(sim.computeStartState(csDfa, leaf, true));
		sim.enable_global_context_dfa = true;
		cs.clearDFA();
		assertNotNull(sim.computeStartState(csDfa, ParserRuleContext.emptyContext(), true));
		assertNotNull(sim.computeStartState(csDfa, ParserRuleContext.emptyContext(), false));
		assertNotNull(sim.getStartState(csDfa, p.getInputStream(), ParserRuleContext.emptyContext(), false));
		p.getInputStream().seek(0);
		assertTrue(sim.adaptivePredict(p.getInputStream(), 0, null) >= 1);

		// Base + non-base subclass global-context DFA warmup across SLL/LL modes & error listeners
		PrintStream oldErr = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		try {
			for (boolean useSub : new boolean[] { false, true }) {
				for (int pass = 0; pass < 2; pass++) {
					if (useSub) cs.clearDFA();
					for (int[] toks : new int[][] { { 1, 1 }, { 1, 2 } }) {
						ParserInterpreter pc = filledParser(cs, rules, toks);
						if (!useSub) pc.removeErrorListeners();
						pc.addErrorListener(new DiagnosticErrorListener(true));
						pc.addErrorListener(new BaseErrorListener() { });
						ParserATNSimulator sc = useSub ? new ParserATNSimulator(pc, cs) { } : baseSimNoLl1(pc, cs);
						sc.reportAmbiguities = true;
						sc.enable_global_context_dfa = !useSub || pass == 0;
						sc.always_try_local_context = (pass == 0) || useSub;
						sc.optimize_ll1 = useSub && pass == 0;
						sc.force_global_context = (!useSub && pass == 1 && toks[1] == 2);
						sc.treat_sllk1_conflict_as_ambiguity = (!useSub && pass == 0 && toks[1] == 1);
						sc.setPredictionMode(PredictionMode.LL);
						pc.setInterpreter(sc);
						assertNotNull(pc.parse(0));
						reparse(pc, sc);
					}
				}
			}
		}
		finally {
			System.setErr(oldErr);
		}

		ParserInterpreter pSll = createParser(cs, vocabABC(), rules, 1, 2);
		pSll.removeErrorListeners();
		ParserATNSimulator simSll = baseSimNoLl1(pSll, cs);
		simSll.setPredictionMode(PredictionMode.SLL);
		simSll.treat_sllk1_conflict_as_ambiguity = false;
		pSll.setInterpreter(simSll);
		assertNotNull(pSll.parse(0));

		ATN ambig = buildParserAmbiguousAA();
		for (PredictionMode mode : new PredictionMode[] { PredictionMode.LL, PredictionMode.LL_EXACT_AMBIG_DETECTION }) {
			ParserInterpreter pa = createParser(ambig, vocabABC(), Collections.singletonList("s"), 1);
			pa.removeErrorListeners();
			pa.addErrorListener(new DiagnosticErrorListener(mode == PredictionMode.LL_EXACT_AMBIG_DETECTION));
			ParserATNSimulator sa = baseSimNoLl1(pa, ambig);
			pa.setInterpreter(sa);
			sa.reportAmbiguities = true;
			sa.enable_global_context_dfa = true;
			sa.setPredictionMode(mode);
			assertNotNull(pa.parse(0));
			reparse(pa, null);
		}

		for (ATN loopAtn : new ATN[] { buildParserAStar(), buildParserAPlus() }) {
			ParserInterpreter pl = createParser(loopAtn, 1, 1);
			pl.getInterpreter().enable_global_context_dfa = true;
			pl.getInterpreter().setPredictionMode(PredictionMode.LL);
			assertNotNull(pl.parse(0));
		}

		// Precedence start-state lookup & setPrecedenceDfa
		ATN precAtn = buildPrecedenceStarAtn();
		ParserInterpreter pp = filledParser(precAtn, Collections.singletonList("e"), 2, 1);
		ParserATNSimulator pSim = baseSimNoLl1(pp, precAtn);
		pSim.enable_global_context_dfa = true;
		pp.setInterpreter(pSim);
		pp.enterRecursionRule(new ParserRuleContext(), precAtn.ruleToStartState[0].stateNumber, 0, 0);
		DFA precDfa = precAtn.decisionToDFA[0];
		assertTrue(precDfa.isPrecedenceDfa());
		precDfa.setPrecedenceDfa(true);
		assertNull(pSim.getStartState(precDfa, pp.getInputStream(), ParserRuleContext.emptyContext(), false));
		assertNull(pSim.getStartState(precDfa, pp.getInputStream(), ParserRuleContext.emptyContext(), true));
		assertNotNull(pSim.computeStartState(precDfa, ParserRuleContext.emptyContext(), false));
		assertNotNull(pSim.computeStartState(precDfa, ParserRuleContext.emptyContext(), true));
		pSim.getStartState(precDfa, pp.getInputStream(), ParserRuleContext.emptyContext(), false);
		pSim.getStartState(precDfa, pp.getInputStream(), ParserRuleContext.emptyContext(), true);
		try {
			new DFA(buildParserAorB().decisionToState.get(0), 0).setPrecedenceDfa(true);
			fail();
		}
		catch (UnsupportedOperationException expected) { assertNotNull(expected); }

		// Deterministic 4-thread race on computeStartState s0 CAS
		final ATN raceAtn = buildParserAorB();
		final DFA raceDfa = raceAtn.decisionToDFA[0];
		final CyclicBarrier barrier = new CyclicBarrier(4);
		final Throwable[] errs = new Throwable[4];
		final Thread[] pool = new Thread[4];
		for (int ti = 0; ti < 4; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					ParserATNSimulator localSim = new ParserATNSimulator(raceAtn);
					localSim.optimize_ll1 = false;
					try {
						for (int r = 0; r < 50; r++) {
							if (idx == 0) raceDfa.clear();
							barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
							assertEquals(1, localSim.adaptivePredict(primedStream(1), 0, ParserRuleContext.EMPTY));
							barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		try {
			for (int ti = 0; ti < 4; ti++) {
				pool[ti].join(15_000L);
				assertFalse("computeStartState race thread hung", pool[ti].isAlive());
				if (errs[ti] != null) throw new AssertionError("computeStartState race failed", errs[ti]);
			}
		}
		finally {
			boolean interrupted = false;
			for (Thread t : pool) {
				if (t != null && t.isAlive()) t.interrupt();
			}
			for (Thread t : pool) {
				if (t != null) {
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
	}

	@Test
	public void computeReachTargetContextEdgeChainsWarmS0AcceptAndRepeatedEof() {
		// 1. Optional empty alt with rule-stop follow + context edge chains
		AtnBuilder b = AtnBuilder.parser(5);
		RuleStartState start = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState afterStop = b.basic(0);
		eps(start, blk);
		atom(blk, blk.endState, 1);
		eps(blk, blk.endState);
		eps(blk.endState, start.stopState);
		start.stopState.addTransition(new EpsilonTransition(afterStop, 0));
		atom(afterStop, afterStop, 2);
		ATN optAtn = b.build();

		ParserInterpreter p = filledParser(optAtn, Collections.singletonList("s"), 2);
		ParserATNSimulator sim = baseSimNoLl1(p, optAtn);
		sim.enable_global_context_dfa = true;
		sim.optimize_tail_calls = false;
		sim.optimize_unique_closure = false;
		ReflectTestSupport.setField(sim, "dfa", optAtn.decisionToDFA[0]);
		PredictionContextCache cache = new PredictionContextCache();
		DFA dfa = optAtn.decisionToDFA[0];
		ParserRuleContext outer = ParserRuleContext.emptyContext();
		SimulatorState st = sim.computeStartState(dfa, outer, true);
		assertNotNull(st);
		assertTrue(st.s0.isAcceptState());
		if (ParserATNSimulator.class.desiredAssertionStatus()) {
			try {
				sim.computeReachSet(dfa, st, 2, cache);
				fail("Expected AssertionError when calling computeReachSet from accept state");
			}
			catch (AssertionError expected) {
				assertNotNull(expected);
			}
		}
		else {
			assertNotNull(sim.computeReachSet(dfa, st, 2, cache));
		}
		assertNotNull(sim.computeTargetState(dfa, st.s0, outer, 2, true, cache));
		assertNotNull(sim.computeTargetState(dfa, st.s0, outer, 99, true, cache));

		ATN optAB = buildParserOptionalAthenB();
		ParserInterpreter pOpt = filledParser(optAB, Collections.singletonList("s"), 1, 2);
		ParserATNSimulator optSim = baseSimNoLl1(pOpt, optAB);
		SimulatorState os = optSim.computeStartState(optAB.decisionToDFA[0], ParserRuleContext.emptyContext(), false);
		optSim.computeReachSet(optAB.decisionToDFA[0], os, 1, cache);
		optSim.computeReachSet(optAB.decisionToDFA[0], os, 99, cache);
		optSim.computeTargetState(optAB.decisionToDFA[0], os.s0, ParserRuleContext.emptyContext(), 1, false, cache);
		pOpt.getInputStream().seek(0);
		assertTrue(optSim.adaptivePredict(pOpt.getInputStream(), 0, ParserRuleContext.emptyContext()) >= 1);
		pOpt.getInputStream().seek(0);
		assertTrue(optSim.adaptivePredict(pOpt.getInputStream(), 0, ParserRuleContext.emptyContext(), true) >= 1);

		// 2. addDFAState (dedup, existing conflicted, empty-DFA), addDFAContextState (base & subSim), addDFAEdge chains
		ATNConfigSet base = singletonSet(afterStop, 1, PredictionContext.EMPTY_FULL.getChild(1), cache);
		DFAState from = sim.addDFAState(dfa, base, cache);
		assertSame(from, sim.addDFAState(dfa, base, cache));
		from.setContextSensitive(optAtn);
		DFAState existing5 = sim.addDFAContextState(dfa, from.configs, 5, cache);
		assertSame(existing5, sim.addDFAContextState(dfa, from.configs, 5, cache));
		from.setContextTarget(5, existing5);
		assertNotNull(sim.addDFAContextState(dfa, new ATNConfigSet(), 0, cache));

		ATNConfigSet dupConf1 = singletonSet(start.stopState, 1, PredictionContext.EMPTY_FULL, cache);
		dupConf1.add(ATNConfig.create(start.stopState, 2, PredictionContext.EMPTY_FULL), cache);
		DFAState confD1 = sim.addDFAState(dfa, dupConf1, cache);
		ATNConfigSet dupConf2 = singletonSet(start.stopState, 1, PredictionContext.EMPTY_FULL, cache);
		dupConf2.add(ATNConfig.create(start.stopState, 2, PredictionContext.EMPTY_FULL), cache);
		assertSame(confD1, sim.addDFAState(dfa, dupConf2, cache));
		ATNConfigSet emptyDfaConf = singletonSet(start.stopState, 1, PredictionContext.EMPTY_FULL, cache);
		emptyDfaConf.add(ATNConfig.create(start.stopState, 2, PredictionContext.EMPTY_FULL), cache);
		assertNotNull(sim.addDFAState(new DFA(optAtn.decisionToState.get(0), 0), emptyDfaConf, cache));
		ATNConfigSet outConf = singletonSet(start.stopState, 1, PredictionContext.EMPTY_FULL, cache);
		outConf.add(ATNConfig.create(start.stopState, 2, PredictionContext.EMPTY_FULL), cache);
		outConf.setOutermostConfigSet(true);
		sim.enable_global_context_dfa = false;
		assertNotNull(sim.addDFAState(dfa, outConf, cache));
		sim.enable_global_context_dfa = true;

		IntegerList chain = new IntegerList();
		chain.add(5);
		chain.add(6);
		ATNConfigSet to = singletonSet(afterStop, 1, PredictionContext.EMPTY_FULL.getChild(1).getChild(5).getChild(6), cache);
		sim.addDFAEdge(dfa, from, 1, chain, to, cache);
		assertNotNull(sim.addDFAEdge(dfa, from, 4, new IntegerList(), to, cache));

		ATNConfigSet mixCtx = new ATNConfigSet();
		mixCtx.add(ATNConfig.create(afterStop, 1, PredictionContext.EMPTY_FULL));
		mixCtx.add(ATNConfig.create(afterStop, 2, PredictionContext.EMPTY_LOCAL));
		mixCtx.add(ATNConfig.create(afterStop, 3, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7)));
		DFAState cs1 = sim.addDFAContextState(dfa, mixCtx, 11, cache);
		assertSame(cs1, sim.addDFAContextState(dfa, mixCtx, 11, cache));
		assertSame(cs1, new ParserATNSimulator(p, optAtn) { }.addDFAContextState(dfa, mixCtx, 11, cache));

		IntegerList fullChain = new IntegerList();
		fullChain.add(PredictionContext.EMPTY_FULL_STATE_KEY);
		ATNConfigSet toFull = singletonSet(afterStop, 1, PredictionContext.EMPTY_FULL, cache);
		sim.addDFAEdge(dfa, from, 2, fullChain, toFull, cache);
		fullChain.add(9);
		if (DFAState.class.desiredAssertionStatus()) {
			try {
				sim.addDFAEdge(dfa, from, 3, fullChain, toFull, cache);
				fail("Expected AssertionError when setting contextSensitive on outermost state");
			}
			catch (AssertionError expected) {
				assertNotNull(expected);
			}
		}
		else {
			assertNotNull(sim.addDFAEdge(dfa, from, 3, fullChain, toFull, cache));
		}

		// isAcceptState & getConflictingAltsFromConfigSet
		BitSet confAlts = new BitSet();
		confAlts.set(1);
		confAlts.set(2);
		ATNConfigSet confConfigs = singletonSet(start.stopState, 1, PredictionContext.EMPTY_FULL, cache);
		confConfigs.add(ATNConfig.create(start.stopState, 2, PredictionContext.EMPTY_FULL), cache);
		confConfigs.setConflictInfo(new ConflictInfo(confAlts, false));
		DFAState dConf = acceptState(dfa, confConfigs, 1);
		assertTrue(sim.isAcceptState(dConf, false));
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(sim.isAcceptState(dConf, true));
		confConfigs.setConflictInfo(new ConflictInfo(confAlts, true));
		assertTrue(sim.isAcceptState(dConf, true));
		assertNotNull(sim.getConflictingAltsFromConfigSet(confConfigs));
		assertTrue(sim.getConflictingAltsFromConfigSet(singletonSet(afterStop, 1, PredictionContext.EMPTY_FULL, cache)).get(1));
		assertNull(sim.getConflictingAltsFromConfigSet(new ATNConfigSet()));
	}

	@Test
	public void warmS0AcceptRepeatedEofAndTransientNvae() {
		PredictionContextCache cache = new PredictionContextCache();
		// 3. 1-alt accept-s0 warm SLL hit, 4-arg adaptivePredict(useContext=true), repeatedEof,
		//    warmS0.isAcceptState, transient full-ctx NVAE, ReachComputation epsilon skip
		AtnBuilder oneB = AtnBuilder.parser(5);
		RuleStartState or0 = oneB.rule(0);
		BasicBlockStartState odec = oneB.block(0);
		BasicState ob1 = oneB.basic(0);
		eps(or0, odec);
		atom(odec, ob1, 1);
		eps(ob1, or0.stopState);
		ATN oneAtn = oneB.build();
		oneAtn.ensureLl1Dense(1);
		final boolean[] execCalled = { false };
		ParserATNSimulator spy = new ParserATNSimulator(oneAtn) {
			@Override protected int execDFA(DFA d, TokenStream in, int si, SimulatorState st) {
				execCalled[0] = true;
				return super.execDFA(d, in, si, st);
			}
		};
		CommonTokenStream toks = streamOf(1);
		assertEquals(1, spy.adaptivePredict(toks, 0, null));
		execCalled[0] = false;
		assertEquals(1, spy.adaptivePredict(toks, 0, null, true));
		assertTrue(execCalled[0]);
		ParserATNSimulator baseOne = new ParserATNSimulator(oneAtn);
		baseOne.optimize_ll1 = false;
		assertEquals(1, baseOne.adaptivePredict(toks, 0, null));
		assertEquals(1, baseOne.adaptivePredict(toks, 0, null));

		DFA dfaOne = oneAtn.decisionToDFA[0];
		ATNConfigSet cA = singletonSet(oneAtn.states.get(0), 1, PredictionContext.EMPTY_FULL, cache);
		ATNConfigSet cB = singletonSet(oneAtn.states.get(1), 2, PredictionContext.EMPTY_FULL, cache);
		ArrayList<DFAState> seenStates = new ArrayList<DFAState>();
		ArrayList<ParserRuleContext> seenCtxs = new ArrayList<ParserRuleContext>();
		assertFalse(ParserSimulatorColdSupport.repeatedEof(
			seenStates, seenCtxs, new DFAState(dfaOne, cA.clone(true)), ParserRuleContext.EMPTY, false));
		assertFalse(ParserSimulatorColdSupport.repeatedEof(
			seenStates, seenCtxs, new DFAState(dfaOne, cB.clone(true)), ParserRuleContext.EMPTY, false));
		assertTrue(ParserSimulatorColdSupport.repeatedEof(
			seenStates, seenCtxs, new DFAState(dfaOne, cA.clone(true)), ParserRuleContext.EMPTY, false));

		// Unseeded LL_EXACT_AMBIG, force_global_context+optimize_ll1, s0==null && s0full!=null,
		// warmS0.isAcceptState via AmbiguousAA, getStartState cs targets, transient NVAE
		ATN ab = buildParserAorB();
		ParserInterpreter pAb = filledParser(ab, Collections.singletonList("s"), 1);
		ParserATNSimulator abSim = pAb.getInterpreter();
		abSim.optimize_ll1 = true;
		abSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, abSim.adaptivePredict(pAb.getInputStream(), 0, null));
		abSim.force_global_context = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, abSim.tryFastSll(pAb.getInputStream(), 0));
		assertEquals(1, abSim.adaptivePredict(pAb.getInputStream(), 0, ParserRuleContext.emptyContext()));
		abSim.force_global_context = false;

		ab.clearDFA();
		DFA abDfa = ab.decisionToDFA[0];
		assertNull(abSim.getStartState(abDfa, pAb.getInputStream(), ParserRuleContext.emptyContext(), false));
		ATNConfigSet accCfgs = singletonSet(ab.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL, cache);
		DFAState accS0 = acceptState(abDfa, accCfgs, 1);
		abDfa.s0.set(null);
		abDfa.s0full.set(accS0);
		abSim.optimize_ll1 = false;
		abSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, abSim.adaptivePredict(pAb.getInputStream(), 0, null));

		ATN ambWarm = buildParserAmbiguousAA();
		ParserInterpreter pAmbW = filledParser(ambWarm, Collections.singletonList("s"), 1);
		ambWarm.ensureLl1Dense(1);
		ambWarm.decisionToDFA[0].s0.set(acceptState(ambWarm.decisionToDFA[0], accCfgs, 1));
		pAmbW.getInterpreter().optimize_ll1 = true;
		pAmbW.getInterpreter().setPredictionMode(PredictionMode.SLL);
		assertEquals(1, pAmbW.getInterpreter().adaptivePredict(pAmbW.getInputStream(), 0, null));

		ATN csSub = buildParserContextSensitive();
		ParserInterpreter pCsSub = filledParser(csSub, Arrays.asList("s", "t"), 1, 2);
		ParserATNSimulator subExec = new ParserATNSimulator(pCsSub, csSub) { };
		subExec.enable_global_context_dfa = false;
		subExec.optimize_ll1 = true;
		subExec.setPredictionMode(PredictionMode.LL);
		assertEquals(2, subExec.adaptivePredict(pCsSub.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		try { subExec.adaptivePredict(primedStream(9), 0, ParserRuleContext.emptyContext(), true); } catch (NoViableAltException ignored) { }

		ParserATNSimulator baseTr = baseSimNoLl1(pCsSub, csSub);
		baseTr.enable_global_context_dfa = false;
		baseTr.setPredictionMode(PredictionMode.LL);
		try { baseTr.adaptivePredict(primedStream(9), 0, ParserRuleContext.emptyContext(), true); } catch (NoViableAltException ignored) { }
		DFAState nonNeg = new DFAState(csSub.decisionToDFA[0], accCfgs.clone(false));
		nonNeg.stateNumber = 0;
		baseTr.computeReachSet(csSub.decisionToDFA[0],
			new SimulatorState(ParserRuleContext.emptyContext(), nonNeg, true, ParserRuleContext.emptyContext()), 1, cache);
		try {
			baseTr.execATN(csSub.decisionToDFA[0], primedStream(9), 0,
				new SimulatorState(ParserRuleContext.emptyContext(), nonNeg, true, ParserRuleContext.emptyContext()));
		}
		catch (NoViableAltException ignored) { }
		baseTr.enable_global_context_dfa = true;
		try { baseTr.adaptivePredict(primedStream(9), 0, ParserRuleContext.emptyContext(), true); } catch (NoViableAltException ignored) { }

		DFAState csTgt = new DFAState(abDfa, accCfgs.clone(false));
		csTgt.setContextSensitive(ab);
		abDfa.s0full.set(csTgt);
		abSim.enable_global_context_dfa = true;
		assertNull(abSim.getStartState(abDfa, pAb.getInputStream(), ParserRuleContext.emptyContext(), true));
		csTgt.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, accS0);
		assertNotNull(abSim.getStartState(abDfa, pAb.getInputStream(), ParserRuleContext.emptyContext(), true));
		abSim.enable_global_context_dfa = false;
		IntegerList nonEmptyCtx = new IntegerList();
		nonEmptyCtx.add(1);
		if (ParserATNSimulator.class.desiredAssertionStatus()) {
			try {
				abSim.addDFAEdge(new DFA(ab.decisionToState.get(0), 0), csTgt, 1, nonEmptyCtx, accCfgs, cache);
				fail("Expected AssertionError for non-empty contextTransitions on non-context-sensitive DFA");
			}
			catch (AssertionError expected) {
				assertNotNull(expected);
			}
		}
		else {
			assertNotNull(abSim.addDFAEdge(new DFA(ab.decisionToState.get(0), 0), csTgt, 1, nonEmptyCtx, accCfgs, cache));
		}

		// ReachComputation epsilon transition skip
		AtnBuilder rb = AtnBuilder.parser(2);
		RuleStartState rr0 = rb.rule(0);
		BasicState rEps = rb.basic(0);
		eps(rr0, rEps);
		atom(rr0, rr0.stopState, 1);
		atom(rEps, rr0.stopState, 2);
		ATN rAtn = rb.build();
		SimulatorState rSt = new SimulatorState(ParserRuleContext.emptyContext(),
			new DFAState(abDfa, singletonSet(rr0, 1, PredictionContext.EMPTY_LOCAL, cache)), false, null);
		assertNotNull(new ParserATNSimulator(rAtn).computeReachSet(abDfa, rSt, 1, cache));
	}

	@Test
	public void warmSllMultiTokenRaceStaticNoViableAndDirectPrecEligible() {
		AtnBuilder b = AtnBuilder.parser(3);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		eps(r0, blk);
		eps(blk, a1);
		b.chainAtoms(0, a1, blk.endState, 1, 2);
		eps(blk, a2);
		b.chainAtoms(0, a2, blk.endState, 1, 3);
		eps(blk.endState, r0.stopState);
		ATN atn = b.build();

		ParserATNSimulator baseSim = new ParserATNSimulator(atn);
		assertTrue(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.SLL);
		assertTrue(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.LL);
		baseSim.reportAmbiguities = true;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.reportAmbiguities = false;
		baseSim.force_global_context = true;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.force_global_context = false;
		baseSim.optimize_ll1 = false;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.optimize_ll1 = true;
		baseSim.always_try_local_context = false;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.always_try_local_context = true;

		ParserInterpreter parser = createParser(atn, vocabABC(), Collections.singletonList("s"), 1, 3);
		ParserATNSimulator sim = parser.getInterpreter();
		sim.setPredictionMode(PredictionMode.SLL);
		ParserRuleContext ctx = new ParserRuleContext();
		assertEquals(2, sim.adaptivePredict(parser.getInputStream(), 0, ctx));
		assertEquals(2, sim.adaptivePredict(parser.getInputStream(), 0, ctx));
		assertEquals(2, sim.adaptivePredict(bufferedStream(1, 3), 0, ctx));
		sim.optimize_ll1 = false;
		assertEquals(2, sim.adaptivePredict(parser.getInputStream(), 0, ctx));
		sim.optimize_ll1 = true;

		// Concurrent DFA.clear() race during execDFASllWarmMulti fetch of token 2
		final DFA multiDfa = atn.decisionToDFA[0];
		CommonTokenStream raceCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()) {
			private int n;
			@Override
			public Token nextToken() {
				if (n++ == 0) return new CommonToken(1, "a");
				if (n == 2) {
					multiDfa.clear();
					return new Token() {
						@Override public String getText() { return "c"; }
						@Override public int getType() { return 3; }
						@Override public int getLine() { return 1; }
						@Override public int getCharPositionInLine() { return 1; }
						@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
						@Override public int getTokenIndex() { return 1; }
						@Override public int getStartIndex() { return 1; }
						@Override public int getStopIndex() { return 1; }
						@Override public org.antlr.v4.runtime.TokenSource getTokenSource() { return null; }
						@Override public org.antlr.v4.runtime.CharStream getInputStream() { return null; }
					};
				}
				return new CommonToken(Token.EOF, "<EOF>");
			}
		});
		assertEquals(1, raceCts.LA(1));
		assertEquals(2, sim.adaptivePredict(raceCts, 0, ctx));
		assertNotNull(multiDfa.s0.get());

		CommonTokenStream badCts = primedStream(1, 1);
		try {
			sim.adaptivePredict(badCts, 0, ctx);
			fail();
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected);
		}
		parser.setState(blk.stateNumber);
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(sim, badCts, 0, null).getExpectedTokens());
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(sim, badCts, 99, ctx));
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(new ParserATNSimulator(parser, atn) { }, badCts, 0, ctx));

		ATNStaticSummary summary = atn.getStaticSummary();
		IntervalSet nextToks = summary.getStateNextTokens(blk.stateNumber);
		assertTrue(nextToks.contains(1));
		assertEquals(nextToks, summary.getStateNextTokens(blk.stateNumber));
	}

	@Test
	public void shadowFullDfaGuardsRaceWarmStreamParityAndIsSllDecision() throws Exception {
		ATN sllAtn = new ATN(ATNType.PARSER, 8);
		BasicBlockStartState sllDec = new BasicBlockStartState();
		sllDec.sll = true;
		sllAtn.addState(sllDec);
		BasicBlockStartState llDec = new BasicBlockStartState();
		llDec.sll = false;
		sllAtn.addState(llDec);
		assertTrue(new DFA(sllDec, 0).isSllDecision());
		assertFalse(new DFA(llDec, 1).isSllDecision());
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState modeStart = new TokensStartState();
		lexAtn.addState(modeStart);
		assertFalse(new DFA(modeStart, 0).isSllDecision());

		final ATN ab = buildParserAorB();
		ParserInterpreter parser = createParser(ab, 1, 2);
		CommonTokenStream cts = (CommonTokenStream) parser.getInputStream();
		cts.LA(1);
		ParserATNSimulator sim = parser.getInterpreter();
		final DFA dfa = ab.decisionToDFA[0];
		ParserRuleContext ctx = new ParserRuleContext();

		sim.enable_global_context_dfa = true;
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		sim.enable_global_context_dfa = false;
		assertWarmMiss(new ParserATNSimulator(parser, ab) { }, dfa, cts, 0, ctx, false);
		assertWarmMiss(sim, dfa, bufferedStream(1), 0, ctx, false);
		sim.reportAmbiguities = true;
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		sim.reportAmbiguities = false;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		sim.setPredictionMode(PredictionMode.LL);
		assertWarmMiss(sim, dfa, cts, -1, ctx, false);

		DFA negDfa = new DFA(ab.decisionToState.get(0), -1);
		assertWarmMiss(sim, negDfa, cts, 0, ctx, false);
		assertNull(ShadowFullDFA.getOrCreate(ab, negDfa));

		ab.shadowFullDfas = null;
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		ShadowFullDFA s0 = ShadowFullDFA.getOrCreate(ab, dfa);
		assertSame(s0, ShadowFullDFA.getOrCreate(ab, dfa));
		DFA oobDfa = new DFA(ab.decisionToState.get(0), 5);
		assertWarmMiss(sim, oobDfa, cts, 0, ctx, false);
		assertNotNull(ShadowFullDFA.getOrCreate(ab, oobDfa));
		assertSame(s0, ab.shadowFullDfas.get(0));
		ab.shadowFullDfas.set(0, null);
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		assertNotNull(ShadowFullDFA.getOrCreate(ab, dfa));
		dfa.clear();
		assertWarmMiss(sim, dfa, cts, 0, ctx, false);
		assertEquals(dfa.getClearEpoch(), ShadowFullDFA.getOrCreate(ab, dfa).clearEpoch);

		StarLoopEntryState pStart = new StarLoopEntryState();
		pStart.atn = ab;
		pStart.precedenceRuleDecision = true;
		DFA precDfa = new DFA(pStart, 0);
		ab.shadowFullDfas.set(0, null);
		assertNotNull(ShadowFullDFA.getOrCreate(ab, precDfa));
		assertWarmMiss(new ParserATNSimulator(ab), precDfa, cts, 0, ctx, true);
		assertWarmMiss(sim, precDfa, cts, 0, ctx, true);
		parser.enterRecursionRule(new ParserRuleContext(), 0, 0, -2);
		assertWarmMiss(sim, precDfa, cts, 0, ctx, true);

		for (int round = 0; round < 20; round++) {
			dfa.clear();
			final ShadowFullDFA[] out = new ShadowFullDFA[2];
			final java.util.concurrent.atomic.AtomicReference<Throwable> raceErr =
				new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread t1 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						out[0] = ShadowFullDFA.getOrCreate(ab, dfa);
					}
					catch (Throwable t) {
						raceErr.compareAndSet(null, t);
					}
				}
			});
			Thread t2 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						out[1] = ShadowFullDFA.getOrCreate(ab, dfa);
					}
					catch (Throwable t) {
						raceErr.compareAndSet(null, t);
					}
				}
			});
			t1.start();
			t2.start();
			t1.join(10_000L);
			t2.join(10_000L);
			assertFalse(t1.isAlive());
			assertFalse(t2.isAlive());
			assertNull(raceErr.get());
			assertSame(out[0], out[1]);
		}

		// Warm CommonTokenStream vs BufferedTokenStream parity
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0), r1 = b.rule(1);
		BasicBlockStartState r0Dec = b.block(0), r1Dec = b.block(1);
		BasicState c1 = b.basic(0), a1 = b.basic(0), c2 = b.basic(0), a2 = b.basic(0);
		BasicState x1 = b.basic(1), x2 = b.basic(1);
		eps(r0, r0Dec);
		eps(r0Dec, c1);
		call(c1, r1, 0, a1);
		b.chainAtoms(0, a1, r0Dec.endState, 2, Token.EOF);
		eps(r0Dec, c2);
		call(c2, r1, 0, a2);
		b.chainAtoms(0, a2, r0Dec.endState, 3, Token.EOF);
		eps(r0Dec.endState, r0.stopState);
		eps(r1, r1Dec);
		eps(r1Dec, x1);
		b.chainAtoms(1, x1, r1Dec.endState, 1, 2);
		eps(r1Dec, x2);
		atom(x2, r1Dec.endState, 1);
		eps(r1Dec.endState, r1.stopState);

		ATN loaded = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(b.buildRaw(), Arrays.asList("r0", "r1")));
		ParserATNSimulator pSim = new ParserATNSimulator(loaded);
		pSim.setPredictionMode(PredictionMode.LL);
		DFA dfa1 = loaded.decisionToDFA[1];
		ParserRuleContext outer1 = new ParserRuleContext(ParserRuleContext.emptyContext(), c1.stateNumber);
		ParserRuleContext outer2 = new ParserRuleContext(ParserRuleContext.emptyContext(), c2.stateNumber);

		assertShadowPredict(pSim, dfa1, streamOf(1, 2, 2), outer1, 1, true);
		assertShadowPredict(pSim, dfa1, bufferedStream(1, 2, 2), outer1, 1, false);
		assertShadowPredict(pSim, dfa1, streamOf(1, 2), outer1, 2, true);
		assertShadowPredict(pSim, dfa1, bufferedStream(1, 2), outer1, 2, false);
		assertShadowPredict(pSim, dfa1, bufferedStream(1, 2, 3), outer2, 1, false);
		assertShadowPredict(pSim, dfa1, bufferedStream(1, 99), outer1, ATN.INVALID_ALT_NUMBER, false);
	}
}
