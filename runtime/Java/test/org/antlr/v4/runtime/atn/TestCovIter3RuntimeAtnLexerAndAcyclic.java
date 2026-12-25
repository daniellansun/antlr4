/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 branch-exhaustive coverage tests for {@link LexerATNSimulator},
 * {@link LexerStaticFastPathAnalyzer}, {@link LexerPredEdgeTable},
 * {@link LexerAcyclicRuleAnalyzer}, and {@link LexerActionExecutor}.
 */
public class TestCovIter3RuntimeAtnLexerAndAcyclic {

	/** Subclass overriding a hook method so useFastExec == false even with CodePointCharStream (L947!). */
	private static final class IneligibleSubSim extends LexerATNSimulator {
		IneligibleSubSim(ATN atn) {
			super(atn);
		}

		@Override
		protected void accept(CharStream input, LexerActionExecutor lexerActionExecutor,
							  int startIndex, int index, int line, int charPos) {
			super.accept(input, lexerActionExecutor, startIndex, index, line, charPos);
		}
	}

	private static final class SimplePredLexer extends LexerInterpreter {
		boolean flag = true;

		SimplePredLexer(ATN atn, CharStream input) {
			super("SPL",
				new VocabularyImpl(new String[] { null, "'a'", "'b'" }, new String[] { null, "A", "B" }),
				Arrays.asList("A", "B"),
				Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN"),
				Collections.singletonList("DEFAULT_MODE"),
				atn,
				input);
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return flag;
		}
	}

	/** Builds a 60-rule lexer ATN so computeStartState takes enough time for deterministic s0 CAS races (L450-453). */
	private static ATN buildHeavyLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		atn.addState(ts);
		int nRules = 60;
		RuleStartState[] starts = new RuleStartState[nRules];
		RuleStopState[] stops = new RuleStopState[nRules];
		int[] tokTypes = new int[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState r = new RuleStartState(); r.ruleIndex = i;
			BasicState mid = new BasicState(); mid.ruleIndex = i;
			RuleStopState e = new RuleStopState(); e.ruleIndex = i;
			r.stopState = e;
			atn.addState(r); atn.addState(mid); atn.addState(e);
			ts.addTransition(new EpsilonTransition(r));
			r.addTransition(new AtomTransition(mid, 'a' + (i % 26)));
			mid.addTransition(new EpsilonTransition(e));
			starts[i] = r;
			stops[i] = e;
			tokTypes[i] = i + 1;
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = tokTypes;
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", ts);
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testLexerATNSimulatorAndAcyclicRacesAndHookBranches() throws Exception {
		ATN baseLex = ATNTestHelpers.buildLexerMatchA();
		IneligibleSubSim inelig = new IneligibleSubSim(baseLex);
		assertEquals(1, inelig.match(CharStreams.fromString("a"), 0)); // useFastExec == false with CodePointCharStream -> L947!

		Method pkgNameM = LexerATNSimulator.class.getDeclaredMethod("packageName", Class.class);
		pkgNameM.setAccessible(true);
		assertEquals("", pkgNameM.invoke(null, int[].class)); // "[I" has no '.' -> dot < 0 -> L191 2/2!

		// Non-greedy lexer rule + tail-call fragment: exercises L784 & L854!
		ATN ngAtn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		StarLoopEntryState loop = new StarLoopEntryState(); loop.nonGreedy = true; loop.ruleIndex = 0;
		StarBlockStartState blk = new StarBlockStartState(); blk.ruleIndex = 0;
		BasicState chAny = new BasicState(); chAny.ruleIndex = 0;
		BlockEndState blkEnd = new BlockEndState(); blkEnd.ruleIndex = 0;
		StarLoopbackState back = new StarLoopbackState(); back.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 0;
		BasicState endQ = new BasicState(); endQ.ruleIndex = 0;
		BasicState callFrag = new BasicState(); callFrag.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		RuleStartState rFrag = new RuleStartState(); rFrag.ruleIndex = 1;
		RuleStopState eFrag = new RuleStopState(); eFrag.ruleIndex = 1;
		r0.stopState = e0; rFrag.stopState = eFrag;
		loop.loopBackState = back; loopEnd.loopBackState = back;
		blk.endState = blkEnd; blkEnd.startState = blk;
		for (ATNState st : new ATNState[] { ts, r0, loop, blk, chAny, blkEnd, back, loopEnd, endQ, callFrag, e0, rFrag, eFrag }) {
			ngAtn.addState(st);
		}
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(loop, '"'));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(loopEnd));
		blk.addTransition(new EpsilonTransition(chAny));
		chAny.addTransition(new AtomTransition(blkEnd, 'x'));
		blkEnd.addTransition(new EpsilonTransition(back));
		back.addTransition(new EpsilonTransition(loop));
		loopEnd.addTransition(new AtomTransition(callFrag, '"'));
		RuleTransition fragRt = new RuleTransition(rFrag, 1, 0, e0);
		fragRt.tailCall = true;
		fragRt.optimizedTailCall = true;
		callFrag.addTransition(fragRt);
		rFrag.addTransition(new AtomTransition(eFrag, '!'));
		ngAtn.defineDecisionState(loop);
		ngAtn.defineDecisionState(blk);
		ngAtn.ruleToStartState = new RuleStartState[] { r0, rFrag };
		ngAtn.ruleToStopState = new RuleStopState[] { e0, eFrag };
		ngAtn.ruleToTokenType = new int[] { 1, 0 };
		ngAtn.lexerActions = new LexerAction[0];
		ngAtn.defineMode("DEFAULT_MODE", ts);
		ngAtn.clearDFA();

		LexerATNSimulator ngSim = new LexerATNSimulator(ngAtn);
		assertEquals(1, ngSim.match(CharStreams.fromString("\"xx\"!"), 0));
		ngAtn.clearDFA();
		ngSim.optimize_tail_calls = false; // L854 optimize_tail_calls == false!
		assertEquals(1, ngSim.match(CharStreams.fromString("\"x\"!"), 0));
		ngSim.optimize_tail_calls = true;

		// 2. Deterministic 6-thread race on heavy 60-rule lexer ATN for LexerATNSimulator L450-453 & LexerAcyclicRuleAnalyzer L60-61!
		final ATN heavyLex = buildHeavyLexerAtn();
		final DFA heavyDfa = heavyLex.modeToDFA[0];
		final int threads = 6;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					LexerATNSimulator localSim = new LexerATNSimulator(heavyLex);
					try {
						for (int r = 0; r < 40; r++) {
							if (idx == 0) {
								heavyDfa.s0.set(null);
								heavyLex.lexerAcyclicRules = null;
							}
							barrier.await();
							assertEquals(1, localSim.match(CharStreams.fromString("a"), 0));
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("Heavy lexer s0 CAS race failed", errs[ti]);
			}
		}

		// 3. LexerAcyclicRuleAnalyzer L124 (other.getAlt() == alt && !isRootAcyclic(other)) & L54 (epoch mismatch)
		boolean[] acycFlags = new boolean[] { true, false };
		ATNConfigSet mixHighAlt = new ATNConfigSet();
		mixHighAlt.add(new ATNConfig(baseLex.states.get(0), 70, PredictionContext.EMPTY_LOCAL)); // root-acyclic
		mixHighAlt.add(new ATNConfig(baseLex.states.get(1), 70, PredictionContext.EMPTY_LOCAL)); // NOT root-acyclic (same alt -> L124!)
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(mixHighAlt, mixHighAlt.size(), acycFlags));
		baseLex.invalidateClosureTables(); // bumps structuralEpoch -> L54 epoch mismatch!
		assertNotNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(baseLex));
	}

	@Test
	public void testLexerPredEdgeTableL611AndLexerStaticFastPathBranches() throws Exception {
		// 1. LexerPredEdgeTable L607-611: BOTH branches of !(next instanceof PredNode)!
		//    - Leaf-first at depth 1 (tA), then insert depth-2 trace sharing prefix -> hits !(next instanceof PredNode) -> return (L609)!
		//    - Depth-2 first (true, true), then depth-2 (true, false) -> hits cur = (PredNode) next (L611)!
		//    - Depth-3 first (true, true, true), then depth-3 (true, true, false) -> hits L611 at depth 1 AND depth 2!
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		DFA dfa = lexAtn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet().clone(true)); s0.stateNumber = 0;
		DFAState tA = new DFAState(dfa, new ATNConfigSet().clone(true));
		DFAState tB = new DFAState(dfa, new ATNConfigSet().clone(true));
		LexerPredEdgeTable tbl = new LexerPredEdgeTable(s0, 0);

		// Leaf-first on 'x': depth 1 leaf tA, then depth 2 -> hits !(next instanceof PredNode) return!
		tbl.put(0, 'x', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, tA);
		tbl.put(0, 'x', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, tB);
		// Depth-3 branching on 'y': hits L611 cur = (PredNode) next!
		tbl.put(0, 'y', new int[] { 0, 0, 0 }, new int[] { 0, 1, 2 }, new boolean[] { true, true, true }, 3, tA);
		tbl.put(0, 'y', new int[] { 0, 0, 0 }, new int[] { 0, 1, 2 }, new boolean[] { true, true, false }, 3, tB);
		assertNotNull(tbl.getRoot(0, 'x'));
		assertNotNull(tbl.getRoot(0, 'y'));

		// Guard edges on putNonAscii (L484): length > MAX_PRED_DEPTH & bmpChar < 128!
		int overMax = LexerPredEdgeTable.MAX_PRED_DEPTH + 1;
		tbl.putNonAscii(0, 0x0100, new int[overMax], new int[overMax], new boolean[overMax], overMax, tA);
		tbl.putNonAscii(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, tA);
		// Non-zero PredTrace recordAbort during replay (L114 !recordAbort false!)
		SimplePredLexer spl = new SimplePredLexer(lexAtn, CharStreams.fromString("a"));
		LexerATNSimulator splSim = new LexerATNSimulator(spl, lexAtn);
		LexerPredEdgeTable.PredTrace pt = new LexerPredEdgeTable.PredTrace();
		pt.ensureBuffers();
		pt.captureActive = true;
		pt.recordAbort = true;
		java.lang.reflect.Field rlF = LexerPredEdgeTable.PredTrace.class.getDeclaredField("replayLen");
		rlF.setAccessible(true);
		rlF.setInt(pt, 2);
		assertTrue(pt.evaluateOrReplay(splSim, CharStreams.fromString("a"), 0, 0, false)); // step < replayLen && !recordAbort == false -> L114!

		// 2. LexerStaticFastPathAnalyzer L137/139/153 (cache hit & mismatch, mode < 0 / >= len, empty configs),
		//    L393/397 (\r self-loop mismatch), L465/477 (markAcyclicIfZeroBailout == false), L549/L620 (RuleStop transitions > 0)
		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);
		// L137 & L153: mode = -1, mode = 99, and empty ds0.configs!
		sim.mode = -1;
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(sim, dfa, ds0);
		sim.mode = 99;
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(sim, dfa, ds0);
		sim.mode = 0;
		DFAState emptyDs0 = new DFAState(dfa, new ATNConfigSet().clone(true));
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(sim, dfa, emptyDs0);
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(sim, dfa, ds0);

		// L465 & L477: computeStaticAsciiSelfLoop with markAcyclicIfZeroBailout == false!
		Method selfLoopM = LexerStaticFastPathAnalyzer.class.getDeclaredMethod(
			"computeStaticAsciiSelfLoop", LexerATNSimulator.class, DFAState.class, boolean.class, boolean.class);
		selfLoopM.setAccessible(true);
		selfLoopM.invoke(null, sim, ds0, false, false);

		// L393 & L397: lexer rule accepting '\n'+ followed by '\r' -> different reach on '\r'!
		ATN crDiffAtn = new ATN(ATNType.LEXER, 127);
		TokensStartState cts = new TokensStartState(); cts.ruleIndex = -1;
		RuleStartState cr0 = new RuleStartState(); cr0.ruleIndex = 0;
		BasicState cLoop = new BasicState(); cLoop.ruleIndex = 0;
		BasicState cLf = new BasicState(); cLf.ruleIndex = 0;
		BasicState cCr = new BasicState(); cCr.ruleIndex = 0;
		RuleStopState ce0 = new RuleStopState(); ce0.ruleIndex = 0;
		cr0.stopState = ce0;
		for (ATNState st : new ATNState[] { cts, cr0, cLoop, cLf, cCr, ce0 }) crDiffAtn.addState(st);
		cts.addTransition(new EpsilonTransition(cr0));
		cr0.addTransition(new AtomTransition(cLoop, '\n'));
		cLoop.addTransition(new EpsilonTransition(cLf));
		cLoop.addTransition(new EpsilonTransition(cCr));
		cLoop.addTransition(new EpsilonTransition(ce0));
		cLf.addTransition(new AtomTransition(cLoop, '\n'));
		cCr.addTransition(new AtomTransition(ce0, '\r')); // '\r' moves to DIFFERENT state ce0 != cLoop!
		crDiffAtn.ruleToStartState = new RuleStartState[] { cr0 };
		crDiffAtn.ruleToStopState = new RuleStopState[] { ce0 };
		crDiffAtn.ruleToTokenType = new int[] { 1 };
		crDiffAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		crDiffAtn.defineMode("DEFAULT_MODE", cts);
		crDiffAtn.clearDFA();
		LexerATNSimulator crSim = new LexerATNSimulator(crDiffAtn);
		assertEquals(1, crSim.match(CharStreams.fromString("\n\r"), 0));

		// 3. LexerActionExecutor L241 (KIND_CUSTOM vs non-custom) & L305 (isPositionDependent && instanceof LexerIndexedCustomAction)
		LexerCustomAction customAct = new LexerCustomAction(0, 7);
		LexerActionExecutor exec1 = new LexerActionExecutor(new LexerAction[] { customAct, LexerSkipAction.INSTANCE });
		LexerActionExecutor fixed1 = exec1.fixOffsetBeforeMatch(2);
		assertNotNull(fixed1);
		// Mix an already-indexed action AND an unindexed custom action -> hits BOTH L305 true AND L305 false!
		LexerActionExecutor mixed = new LexerActionExecutor(
			new LexerAction[] { new LexerIndexedCustomAction(1, customAct), customAct });
		LexerActionExecutor fixedMixed = mixed.fixOffsetBeforeMatch(5);
		assertNotNull(fixedMixed);
	}
}
