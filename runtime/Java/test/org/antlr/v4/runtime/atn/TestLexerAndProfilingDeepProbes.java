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

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestAtnDeepBranchProbes.freezeOptimized;
import static org.antlr.v4.runtime.atn.TestParserPredicatesAndContextPaths.buildDualPredA;
import static org.antlr.v4.runtime.atn.TestParserPredicatesAndContextPaths.predParser;
import static org.antlr.v4.runtime.atn.TestPrecedenceLl1AndTailCallOracles.buildLeftRecursiveExprAtn;
import static org.junit.Assert.*;

/**
 * Unit tests covering lexer simulation and static analyzers
 * ({@link LexerATNSimulator}, {@link LexerAcyclicRuleAnalyzer},
 * {@link LexerStaticFastPathAnalyzer}, {@link LexerPredEdgeTable},
 * {@link LexerActionExecutor}) and {@link ProfilingATNSimulator} deep paths.
 */
public class TestLexerAndProfilingDeepProbes {

	private static final class CustomHookLexerSim extends LexerATNSimulator {
		CustomHookLexerSim(ATN atn) { super(atn); }

		@Override
		protected void accept(CharStream input, LexerActionExecutor exec, int start, int index, int line, int pos) {
			super.accept(input, exec, start, index, line, pos);
		}

		@SuppressWarnings("unused") private void privateHelper() { }
		@SuppressWarnings("unused") static void staticHelper() { }
		@SuppressWarnings("unused") final void finalHelper() { }
	}

	private static final class ExposedProfiling extends ProfilingATNSimulator {
		ExposedProfiling(Parser parser) { super(parser); }

		void exerciseHooks() {
			Parser p = getParser();
			((CommonTokenStream) p.getInputStream()).fill();
			currentDecision = 0;
			_input = p.getInputStream();
			_startIndex = 0;
			_sllStopIndex = 0;
			_llStopIndex = -1;
			ATNConfigSet cfgs = new ATNConfigSet();
			cfgs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_FULL));
			currentState = new SimulatorState(new ParserRuleContext(), new DFAState(atn.decisionToDFA[0], cfgs), false, null);
			evalSemanticContext(new SemanticContext.Predicate(0, 0, false), new ParserRuleContext(), 1);
			_llStopIndex = 0;
			evalSemanticContext(new SemanticContext.Predicate(0, 0, false), new ParserRuleContext(), 2);
			p.enterRecursionRule(new ParserRuleContext(), 0, 0, 0);
			evalSemanticContext(new SemanticContext.PrecedencePredicate(0), p.getContext(), 1);
			DFA dfa = atn.decisionToDFA[0];
			BitSet alts = new BitSet();
			alts.set(1);
			reportAttemptingFullContext(dfa, alts, currentState, 0, 0);
			reportAttemptingFullContext(dfa, null, currentState, 0, 0);
			reportContextSensitivity(dfa, 1, currentState, 0, 0);
			conflictingAltResolvedBySLL = 2;
			reportContextSensitivity(dfa, 1, currentState, 0, 0);
			reportAmbiguity(dfa, currentState.s0, 0, 0, true, alts, cfgs);
			cfgs.setConflictInfo(new ConflictInfo(alts, true));
			reportAmbiguity(dfa, currentState.s0, 0, 0, false, null, cfgs);
		}
	}

	private static StubRecognizers.StubLexer runStubLex(ATN atn, String text, final boolean predRes) {
		StubRecognizers.StubLexer lex = StubRecognizers.stubLexer(atn, CharStreams.fromString(text), new String[] { "A", "B" }, new String[] { "DEFAULT_MODE" });
		lex.removeErrorListeners();
		lex.sempredFn = new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext c, int r, int p) { return predRes; }
		};
		return lex;
	}

	private static DFAState makePredAccept(DFA dfa, int prec, int alt) {
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		s.setAcceptState(new AcceptStateInfo(ATN.INVALID_ALT_NUMBER));
		s.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(prec), alt) };
		return s;
	}

	@Test
	@SuppressWarnings("deprecation")
	public void lexerSimulatorActionsPredicatesModesAndConcurrency() throws Exception {
		// 1. Fresh-ATN base LexerATNSimulator (addStaticStartDFAState), CustomHookLexerSim, ANTLRInputStream, letter range
		assertEquals(1, new LexerATNSimulator(ATNTestHelpers.buildLexerMatchA()).match(CharStreams.fromString("a"), 0));
		ATN lexA = ATNTestHelpers.buildLexerMatchA();
		assertEquals(1, new CustomHookLexerSim(lexA).match(CharStreams.fromString("a"), 0));
		LexerATNSimulator sim = new LexerATNSimulator(lexA);
		org.antlr.v4.runtime.ANTLRInputStream legacy = new org.antlr.v4.runtime.ANTLRInputStream("aaa");
		assertEquals(1, sim.match(legacy, 0));
		assertEquals("a", sim.getText(legacy));
		assertNotNull(sim.getTokenName('a'));
		assertNotNull(sim.getTokenName(Token.EOF));
		assertNotNull(sim.getTokenName(99999));
		try {
			sim.getDFA(99);
			fail("Expected ArrayIndexOutOfBoundsException for out-of-range mode");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		assertEquals(Token.EOF, createLexer(lexA, "").nextToken().getType());

		LexerInterpreter rangeLex = createLexer(ATNTestHelpers.buildLexerMatchLetterRange(), "abc");
		int count = 0;
		while (rangeLex.nextToken().getType() != Token.EOF && count < 10) count++;
		assertEquals(3, count);

		// 2. reuseClosure, addDFAEdge(null), addDFAState upgrade, PrecedencePredicateTransition throws
		ATNConfig cfg = new ATNConfig(lexA.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfgStop = new ATNConfig(lexA.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL);
		Class<?>[] reuseSig = new Class<?>[] { ATNConfig.class, boolean.class };
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "reuseClosure", reuseSig, cfg, true));
		assertTrue((Boolean) ReflectTestSupport.invoke(sim, "reuseClosure", reuseSig, cfg, true));
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "reuseClosure", reuseSig, cfg, false));
		assertTrue((Boolean) ReflectTestSupport.invoke(sim, "reuseClosure", reuseSig, cfg, false));
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "reuseClosure", reuseSig, cfgStop, false));
		sim.reset();
		sim.addDFAEdge(null, 'a', new DFAState(lexA.modeToDFA[0], new ATNConfigSet()));
		ATNConfigSet q = new ATNConfigSet();
		q.add(cfg);
		Class<?>[] addSig = new Class<?>[] { ATNConfigSet.class, boolean.class };
		DFAState addedQ = (DFAState) ReflectTestSupport.invoke(sim, "addDFAState", addSig, q, false);
		assertFalse(addedQ.isStaticLexerStart());
		DFAState upgraded = (DFAState) ReflectTestSupport.invoke(sim, "addDFAState", addSig, q.clone(true), true);
		assertSame(addedQ, upgraded);
		assertTrue(upgraded.isStaticLexerStart());

		try {
			new LexerATNSimulator(lexA) {
				void probe() {
					getEpsilonTarget(CharStreams.fromString("a"), new ATNConfig(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_FULL),
						new PrecedencePredicateTransition(atn.ruleToStopState[0], 0), new OrderedATNConfigSet(), false, false);
				}
			}.probe();
			fail();
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("Precedence"));
		}

		// 3. 2-thread concurrent s0 CAS race on shared lexer ATN
		final ATN sharedLex = ATNTestHelpers.buildLexerMatchA();
		final java.util.concurrent.atomic.AtomicReference<Throwable> raceErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Runnable lexTask = new Runnable() {
			@Override
			public void run() {
				try {
					assertEquals(1, createLexer(sharedLex, "a").nextToken().getType());
				}
				catch (Throwable t) {
					raceErr.compareAndSet(null, t);
				}
			}
		};
		Thread t1 = new Thread(lexTask);
		Thread t2 = new Thread(lexTask);
		t1.start();
		t2.start();
		t1.join(10_000L);
		t2.join(10_000L);
		assertFalse(t1.isAlive());
		assertFalse(t2.isAlive());
		assertNull(raceErr.get());

		// 4. Lexer semantic predicates: pass, fail, alternate 'b', speculative position-dependent, bare simulator
		AtnBuilder lpB = AtnBuilder.lexer(2);
		TokensStartState lm0 = lpB.mode("DEFAULT_MODE");
		RuleStartState lp0 = lpB.lexerRule(0, 1);
		BasicState pMid = lpB.basic(0), pAft = lpB.basic(0);
		pred(lp0, pMid, 0, 0, false);
		eps(pMid, pAft);
		atom(pAft, lp0.stopState, 'a');
		RuleStartState lp1 = lpB.lexerRule(1, 2);
		BasicState bMid = lpB.basic(1);
		atom(lp1, bMid, 'b');
		eps(bMid, lp1.stopState);
		eps(lm0, lp0);
		eps(lm0, lp1);
		ATN lpAtn = lpB.build();

		assertEquals(1, runStubLex(lpAtn, "a", true).nextToken().getType());
		assertNotNull(runStubLex(lpAtn, "a", false).nextToken());
		assertEquals(2, runStubLex(lpAtn, "b", false).nextToken().getType());
		final StubRecognizers.StubLexer lexSpec = StubRecognizers.stubLexer(
			lpAtn, CharStreams.fromString("a"), new String[] { "A", "B" }, new String[] { "DEFAULT_MODE" });
		lexSpec.sempredFn = new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext c, int r, int p) { return lexSpec.getInputStream().index() >= 0; }
		};
		assertEquals(1, lexSpec.nextToken().getType());
		assertEquals(1, new LexerATNSimulator(lpAtn).match(CharStreams.fromString("a"), 0));

		// 5. LexerAction equality & LexerActionExecutor.append / fixOffsetBeforeMatch
		LexerChannelAction ch = new LexerChannelAction(7);
		assertTrue(ch.equals(ch) && !ch.equals(new LexerChannelAction(8)) && !ch.equals("x"));
		LexerTypeAction ty = new LexerTypeAction(3);
		assertTrue(ty.equals(ty) && !ty.equals(new LexerTypeAction(4)) && !ty.equals(null));
		LexerIndexedCustomAction idx1 = new LexerIndexedCustomAction(3, LexerSkipAction.INSTANCE);
		LexerIndexedCustomAction idx2 = new LexerIndexedCustomAction(3, LexerSkipAction.INSTANCE);
		assertEquals(idx1, idx2);
		assertEquals(idx1.hashCode(), idx2.hashCode());
		assertNotEquals(idx1, new LexerIndexedCustomAction(4, LexerSkipAction.INSTANCE));
		assertEquals(3, idx1.getOffset());
		assertFalse(idx1.equals("x"));

		LexerActionExecutor appExec = LexerActionExecutor.append(null, LexerSkipAction.INSTANCE);
		assertSame(appExec, appExec.fixOffsetBeforeMatch(5));
		LexerActionExecutor twoPos = new LexerActionExecutor(new LexerAction[] { new LexerCustomAction(0, 0), new LexerCustomAction(0, 1) });
		LexerActionExecutor fixedTwo = twoPos.fixOffsetBeforeMatch(5);
		assertSame(fixedTwo, fixedTwo.fixOffsetBeforeMatch(5));
	}

	@Test
	public void lexerAcyclicRuleAnalyzerModeStartSummaryAndPredEdgeTable() {
		assertNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(new ATN(ATNType.PARSER, 1)));
		assertNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(new ATN(ATNType.LEXER, 1)));

		AtnBuilder ab = AtnBuilder.lexer(5);
		TokensStartState ms = ab.mode("DEFAULT_MODE");
		RuleStartState r0 = ab.lexerRule(0, 1);
		BasicState r0m = ab.basic(0);
		atom(r0, r0m, 'i');
		atom(r0m, r0.stopState, 'f');
		eps(ms, r0);
		RuleStartState r1 = ab.lexerRule(1, 2);
		PlusBlockStartState cycBlk = ab.plusLoop(0);
		eps(r1, cycBlk);
		range(cycBlk, cycBlk.endState, 'a', 'z');
		eps((LoopEndState) cycBlk.loopBackState.transition(1).target, r1.stopState);
		eps(ms, r1);
		RuleStartState r2 = ab.lexerRule(2, 0);
		BasicState r2m = ab.basic(2);
		atom(r2, r2m, 'x');
		atom(r2m, r2.stopState, 'y');
		RuleStartState r3 = ab.lexerRule(3, 3);
		BasicState r3f = ab.basic(3);
		call(r3, r2, 0, r3f);
		atom(r3f, r3.stopState, 'z');
		eps(ms, r3);
		RuleStartState r4 = ab.lexerRule(4, 4);
		BasicState r4f = ab.basic(4);
		call(r4, r1, 0, r4f);
		atom(r4f, r4.stopState, '!');
		eps(ms, r4);
		ATN acAtn = ab.build();
		freezeOptimized(acAtn);

		boolean[] acyc = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(acAtn);
		assertSame(acyc, LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(acAtn));
		assertTrue(acyc[r0.stateNumber] && acyc[r0m.stateNumber] && acyc[r2.stateNumber] && acyc[r3.stateNumber]);
		assertFalse(acyc[r1.stateNumber] || acyc[cycBlk.stateNumber] || acyc[cycBlk.loopBackState.stateNumber] || acyc[r4.stateNumber] || acyc[ms.stateNumber]);

		ATNConfigSet pure = cfgSetOf(r0m, 1, cycBlk, 2);
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(pure, pure.size(), acyc));
		ATNConfigSet mixed = cfgSetOf(r0m, 1, cycBlk, 1);
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(mixed, mixed.size(), acyc));
		ATNConfigSet nonEmpty = new ATNConfigSet();
		nonEmpty.add(ATNConfig.create(r2m, 1, PredictionContext.EMPTY_LOCAL.getChild(r3f.stateNumber)));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(nonEmpty, nonEmpty.size(), acyc));
		acAtn.invalidateClosureTables();
		assertNull(acAtn.lexerAcyclicRules);
		boolean[] recomp = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(acAtn);
		assertTrue(recomp != acyc && recomp[r0.stateNumber] && !recomp[cycBlk.stateNumber]);

		// Deep 80-hop acyclic chain + 70 rules high-alt (>= 64)
		AtnBuilder deepB = AtnBuilder.lexer(70);
		TokensStartState dms = deepB.mode("DEFAULT_MODE");
		RuleStartState deepR = deepB.lexerRule(0, 1);
		ATNState cur = deepR;
		for (int i = 0; i < 80; i++) {
			BasicState next = deepB.basic(0);
			atom(cur, next, 'a');
			cur = next;
		}
		atom(cur, deepR.stopState, 'b');
		eps(dms, deepR);
		RuleStartState cycR = deepB.lexerRule(1, 2);
		PlusBlockStartState dCyc = deepB.plusLoop(1);
		eps(cycR, dCyc);
		atom(dCyc, dCyc.endState, 'z');
		eps((LoopEndState) dCyc.loopBackState.transition(1).target, cycR.stopState);
		eps(dms, cycR);
		for (int i = 2; i < 70; i++) {
			RuleStartState r = deepB.lexerRule(i, i + 1);
			atom(r, r.stopState, 'c');
			eps(dms, r);
		}
		ATN deepAtn = deepB.build();
		deepR.addOptimizedTransition(deepR.transition(0));
		deepR.freezeOptimizedTransitions();
		boolean[] dAcyc = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(deepAtn);
		assertTrue(dAcyc[deepR.stateNumber] && !dAcyc[cycR.stateNumber]);
		ATNConfigSet hiPure = cfgSetOf(dCyc.loopBackState, 1, deepR, 65);
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(hiPure, hiPure.size(), dAcyc));
		ATNConfigSet hiMix = cfgSetOf(deepR, 65, dCyc.loopBackState, 65);
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(hiMix, hiMix.size(), dAcyc));

		// 2. ModeStartSummary cache across clearDFA & invalidateClosureTables + 3-arg computeStaticFastSkipAndHidden
		AtnBuilder tinyB = AtnBuilder.lexer(2);
		tinyB.mode("DEFAULT_MODE");
		ATN tinyLex = tinyB.build();
		LexerStaticFastPathAnalyzer.computeStaticFastSkipAndHidden(new LexerATNSimulator(tinyLex),
			tinyLex.modeToDFA[0], new DFAState(tinyLex.modeToDFA[0], new ATNConfigSet()));
		AtnBuilder sumB = AtnBuilder.lexer(3);
		TokensStartState sm0 = sumB.mode("DEFAULT_MODE");
		RuleStartState sId = sumB.lexerRule(0, 1);
		BasicState idM = sumB.basic(0);
		eps(sm0, sId);
		range(sId, idM, 'a', 'z');
		range(idM, idM, 'a', 'z');
		eps(idM, sId.stopState);
		IntervalSet spTab = IntervalSet.of(' ', ' ');
		spTab.add('\t');
		addActionLoopRule(sumB, sm0, 1, 2, spTab, 0);
		addActionLoopRule(sumB, sm0, 2, 3, IntervalSet.of('\f', '\f'), 1);
		sumB.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		ATN sumAtn = sumB.build();
		List<String> sumRules = Arrays.asList("ID", "WS", "FF");
		for (int pass = 0; pass < 3; pass++) {
			String txt = pass == 2 ? " ghi" : (pass == 0 ? " \f abc" : " \f def");
			LexerInterpreter li = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY, sumRules,
				Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"), sumAtn, CharStreams.fromString(txt));
			if (pass < 2) assertEquals(3, li.nextToken().getType());
			assertEquals(1, li.nextToken().getType());
			if (pass == 0) {
				assertEquals((1L << ' ') | (1L << '\t'), sumAtn.modeToDFA[0].getFastSkipLo());
				assertEquals(1L << '\f', sumAtn.modeToDFA[0].getFastHiddenLo());
				sumAtn.clearDFA();
				assertEquals(0L, sumAtn.modeToDFA[0].getFastSkipLo());
			}
			else if (pass == 1) {
				assertEquals((1L << ' ') | (1L << '\t'), sumAtn.modeToDFA[0].getFastSkipLo());
				sumAtn.invalidateClosureTables();
				assertNull(sumAtn.lexerModeStartSummaries);
				sumAtn.clearDFA();
			}
		}
		assertNotNull(sumAtn.lexerModeStartSummaries);

		// 3. LexerPredEdgeTable: put/getRoot, putNonAscii, deep 2-pred start & 3-pred edge trees, putStart guards, ATNCacheSupport
		DFA modeDfa = sumAtn.modeToDFA[0];
		DFAState ds0 = new DFAState(modeDfa, new ATNConfigSet());
		ds0.stateNumber = 0;
		DFAState dt1 = new DFAState(modeDfa, new ATNConfigSet()), dt2 = new DFAState(modeDfa, new ATNConfigSet());
		LexerPredEdgeTable ptbl = new LexerPredEdgeTable(ds0, 0);
		ptbl.put(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, dt1);
		ptbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, dt2);
		ptbl.put(0, 'a', new int[] { 0 }, new int[] { 9 }, new boolean[] { true }, 1, dt2);
		assertNotNull(ptbl.getRoot(0, 'a'));
		ptbl.putNonAscii(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, dt1);
		assertNull(ptbl.getNonAsciiRoot(0, 'a'));
		ptbl.putNonAscii(0, 0x0100, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, dt1);
		assertNotNull(ptbl.getNonAsciiRoot(0, 0x0100));

		AtnBuilder treeB = AtnBuilder.lexer(10);
		TokensStartState tm0 = treeB.mode("DEFAULT_MODE");
		RuleStartState tr0 = treeB.lexerRule(0, 1);
		BasicState aft = treeB.basic(0);
		eps(tm0, tr0);
		atom(chainPreds(treeB, tr0, 0, 1), aft, 'a');
		atom(chainPreds(treeB, aft, 2, 3, 4), tr0.stopState, 'b');
		ATN treeAtn = treeB.build();
		final boolean[] pVals = { true, true, true, true, true };
		StubRecognizers.StubLexer treeLex = StubRecognizers.stubLexer(treeAtn, CharStreams.fromString("ab"), new String[] { "T" }, new String[] { "DEFAULT_MODE" });
		treeLex.sempredFn = new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext c, int r, int idx) { return pVals[idx]; }
		};
		LexerATNSimulator treeSim = treeLex.getInterpreter();
		DFAState stTrue = LexerPredEdgeTable.resolveFastStartState(treeSim, treeLex.getInputStream(), 0);
		assertSame(stTrue, LexerPredEdgeTable.resolveFastStartState(treeSim, treeLex.getInputStream(), 0));
		pVals[1] = false;
		DFAState stBr2 = LexerPredEdgeTable.resolveFastStartState(treeSim, treeLex.getInputStream(), 0);
		assertSame(stBr2, LexerPredEdgeTable.resolveFastStartState(treeSim, treeLex.getInputStream(), 0));
		pVals[1] = true;
		for (int flipIdx : new int[] { -1, 4, 3 }) {
			if (flipIdx >= 0) pVals[flipIdx] = false;
			DFAState resolved = LexerPredEdgeTable.resolveFast(treeSim, treeLex.getInputStream(), stTrue, stTrue, 'a');
			assertSame(resolved, LexerPredEdgeTable.resolveFast(treeSim, treeLex.getInputStream(), stTrue, stTrue, 'a'));
		}
		LexerPredEdgeTable guardTbl = new LexerPredEdgeTable(null, 0);
		guardTbl.putStart(new int[0], new int[0], new boolean[0], 0, stTrue);
		guardTbl.putStart(new int[10], new int[10], new boolean[10], 9, stTrue);
		assertNull(guardTbl.predStartRoot);
		int ep = treeAtn.modeToDFA[0].getClearEpoch();
		LexerPredEdgeTable c1 = ATNCacheSupport.getOrCreateLexerPredEdgeTable(treeAtn, 0, ds0, ep);
		assertSame(c1, ATNCacheSupport.getOrCreateLexerPredEdgeTable(treeAtn, 0, ds0, ep));
		assertNotSame(c1, ATNCacheSupport.getOrCreateLexerPredEdgeTable(treeAtn, 0, ds0, ep - 1));
	}

	private static ATNState chainPreds(AtnBuilder b, ATNState from, int... predIndices) {
		ATNState cur = from;
		for (int idx : predIndices) {
			BasicState next = b.basic(0);
			pred(cur, next, 0, idx, false);
			cur = next;
		}
		return cur;
	}

	private static ATNConfigSet cfgSetOf(ATNState s1, int a1, ATNState s2, int a2) {
		ATNConfigSet s = new ATNConfigSet();
		s.add(ATNConfig.create(s1, a1, PredictionContext.EMPTY_LOCAL));
		s.add(ATNConfig.create(s2, a2, PredictionContext.EMPTY_LOCAL));
		return s;
	}

	private static void addActionLoopRule(AtnBuilder b, TokensStartState mode, int ruleIdx, int tokType, IntervalSet chars, int actionIdx) {
		RuleStartState r = b.lexerRule(ruleIdx, tokType);
		BasicState mid = b.basic(ruleIdx), act = b.basic(ruleIdx);
		eps(mode, r);
		set(r, mid, chars);
		set(mid, mid, chars);
		action(mid, act, ruleIdx, actionIdx, false);
		eps(act, r.stopState);
	}

	@Test
	public void profilingATNSimulatorWarmSllPurePrecedenceGuardsAndDirectHooks() {
		// 1. Warm 1-tok & 2-tok SLL fast paths (T1 T2 | T1 T3 | T2)
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0), a3 = b.basic(0);
		eps(r0, dec);
		eps(dec, a1);
		b.chainAtoms(0, a1, dec.endState, 1, 2);
		eps(dec, a2);
		b.chainAtoms(0, a2, dec.endState, 1, 3);
		eps(dec, a3);
		atom(a3, dec.endState, 2);
		eps(dec.endState, r0.stopState);
		ATN atn = b.build();
		freezeOptimized(atn);
		ParserInterpreter dummy = createParser(atn, vocabABC(), Collections.singletonList("start"), 2);
		ProfilingATNSimulator prof = new ProfilingATNSimulator(dummy);
		dummy.setInterpreter(prof);
		prof.setPredictionMode(PredictionMode.SLL);
		assertFalse(prof.isDirectPrecEligible());
		CommonTokenStream s3 = primedStream(2), s1 = primedStream(1, 2), s2 = primedStream(1, 3);
		CommonTokenStream[] streams = { s3, s1, s2 };
		int[] expectedAlts = { 3, 1, 2 };
		for (int pass = 0; pass < 2; pass++) {
			for (int i = 0; i < streams.length; i++) {
				streams[i].seek(0);
				assertEquals(expectedAlts[i], prof.adaptivePredict(streams[i], 0, ParserRuleContext.emptyContext()));
			}
		}
		assertNotNull(prof.getCurrentState());
		DecisionInfo di = prof.getDecisionInfo()[0];
		assertEquals(6, di.invocations);
		assertEquals(1, di.SLL_MinLook);
		assertEquals(2, di.SLL_MaxLook);
		assertTrue(di.SLL_TotalLook >= 9);

		// 2. tryProfileWarmSll guard toggles, subclass, BufferedTokenStream
		ParserRuleContext ctx = new ParserRuleContext();
		s3.seek(0);
		prof.optimize_ll1 = true;
		assertEquals(3, prof.adaptivePredict(s3, 0, ctx));
		prof.optimize_ll1 = false;
		prof.always_try_local_context = false;
		assertEquals(3, prof.adaptivePredict(s3, 0, ctx));
		prof.always_try_local_context = true;
		prof.force_global_context = true;
		assertEquals(3, prof.adaptivePredict(s3, 0, ctx));
		prof.force_global_context = false;
		prof.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(3, prof.adaptivePredict(s3, 0, ctx));
		prof.setPredictionMode(PredictionMode.SLL);
		assertEquals(3, new ProfilingATNSimulator(dummy) { }.adaptivePredict(s3, 0, ctx));
		assertEquals(3, prof.adaptivePredict(bufferedStream(2), 0, ctx));

		// 3. Pure-precedence warm profiling (1-tok hit, 1-tok pred miss fallthrough, 2-tok hit)
		ATN precAtn = buildLeftRecursiveExprAtn(false, false, false, false, false, false);
		DFA dfa1 = precAtn.decisionToDFA[1];
		DFAState ps0 = new DFAState(dfa1, new ATNConfigSet()), pMid = new DFAState(dfa1, new ATNConfigSet());
		ps0.setTarget(3, makePredAccept(dfa1, 3, 2));
		ps0.setTarget(2, pMid);
		pMid.setTarget(1, makePredAccept(dfa1, 2, 1));
		dfa1.s0.set(ps0);
		ParserInterpreter pp = createParser(precAtn, vocabABC(), Arrays.asList("expr", "caller", "helper"), 3, 1, 4);
		pp.enterRecursionRule(new ParserRuleContext(), 0, 0, 3);
		pp.setProfile(true);
		ProfilingATNSimulator pProf = (ProfilingATNSimulator) pp.getInterpreter();
		pProf.setPredictionMode(PredictionMode.SLL);
		pp.getInputStream().LA(1);
		assertEquals(2, pProf.adaptivePredict(pp.getInputStream(), 1, null));
		assertEquals(2, pProf.getDecisionInfo()[1].SLL_MaxLookEvent.predictedAlt);
		pp.enterRecursionRule(new ParserRuleContext(), 0, 0, 10);
		try { pProf.adaptivePredict(pp.getInputStream(), 1, null); } catch (NoViableAltException ignored) { }
		CommonTokenStream pts2 = primedStream(2, 1, 4);
		pp.setInputStream(pts2);
		pp.enterRecursionRule(new ParserRuleContext(), 0, 0, 2);
		assertEquals(1, pProf.adaptivePredict(pts2, 1, null));
		assertEquals(2L, pProf.getDecisionInfo()[1].SLL_MaxLook);
		assertEquals(1, pProf.getDecisionInfo()[1].SLL_MaxLookEvent.predictedAlt);

		// 4. Context-sensitive SLL->LL, AmbiguousAA, dual-pred, errors & ExposedProfiling direct hooks
		ATN cs = ATNTestHelpers.buildParserContextSensitive();
		ParserInterpreter pcs = createParser(cs, vocabABC(), Arrays.asList("s", "t"), 1, 2);
		pcs.removeErrorListeners();
		pcs.addErrorListener(new DiagnosticErrorListener(true));
		ProfilingATNSimulator csProf = new ProfilingATNSimulator(pcs);
		csProf.enable_global_context_dfa = true;
		csProf.reportAmbiguities = true;
		csProf.setPredictionMode(PredictionMode.LL);
		pcs.setInterpreter(csProf);
		assertNotNull(pcs.parse(0));
		TestParserExecDfaAndFullContext.reparse(pcs, csProf);
		assertTrue(csProf.getDecisionInfo()[0].invocations >= 1);

		ATN amb = ATNTestHelpers.buildParserAmbiguousAA();
		ParserInterpreter pAmb = createParser(amb, vocabABC(), Collections.singletonList("s"), 1);
		ProfilingATNSimulator ambProf = new ProfilingATNSimulator(pAmb);
		pAmb.setInterpreter(ambProf);
		ambProf.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertNotNull(pAmb.parse(0));

		ATN dual = buildDualPredA();
		final int[] calls = { 0 };
		ParserInterpreter pDual = predParser(dual, new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext c, int r, int idx) {
				calls[0]++;
				return idx == 0 || calls[0] < 3;
			}
		}, 1);
		pDual.removeErrorListeners();
		pDual.addErrorListener(new DiagnosticErrorListener(true));
		ProfilingATNSimulator dualProf = new ProfilingATNSimulator(pDual);
		dualProf.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		dualProf.reportAmbiguities = true;
		pDual.setInterpreter(dualProf);
		assertNotNull(pDual.parse(0));
		pDual.getInputStream().seek(0);
		pDual.reset();
		pDual.setInterpreter(dualProf);
		assertTrue(dualProf.adaptivePredict(pDual.getInputStream(), 0, new ParserRuleContext()) >= 1);

		ATN aorb = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pErr = createParser(aorb, 9);
		pErr.removeErrorListeners();
		ProfilingATNSimulator errProf = new ProfilingATNSimulator(pErr);
		pErr.setInterpreter(errProf);
		pErr.setErrorHandler(new DefaultErrorStrategy());
		try { pErr.parse(0); } catch (RecognitionException ignored) { }
		assertNotNull(errProf.getDecisionInfo());
		ParserInterpreter pBail = createParser(aorb, 3);
		pBail.removeErrorListeners();
		pBail.setErrorHandler(new BailErrorStrategy());
		try {
			pBail.parse(0);
			fail();
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}

		ParserInterpreter pHook = predParser(aorb, new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext c, int r, int idx) { return true; }
		}, 1);
		pHook.addErrorListener(new BaseErrorListener());
		pHook.addErrorListener(new DiagnosticErrorListener(true));
		ExposedProfiling exp = new ExposedProfiling(pHook);
		pHook.setInterpreter(exp);
		PrintStream oldErr = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		try {
			exp.exerciseHooks();
		}
		finally {
			System.setErr(oldErr);
		}
		assertTrue(exp.getDecisionInfo()[0].predicateEvals.size() >= 1);
		assertTrue(exp.getDecisionInfo()[0].LL_Fallback >= 1);
		assertTrue(exp.getDecisionInfo()[0].ambiguities.size() >= 1);
	}
}
