/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNDeserializerAndLegacyUuids.opts;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.*;
import static org.antlr.v4.runtime.atn.TestEpsilonClosureAndCycles.*;
import static org.junit.Assert.*;

/**
 * Tests for CoStar left-recursion termination (direct, mutual, indirect,
 * nullable left-prefix, EOF-gated, tail-call cycles), active-spine and
 * {@code closeOne} session isolation, structural-edit epoch invalidation,
 * and retained {@link EpsilonClosure} scratch buffer reuse.
 */
public class TestEpsilonClosureLeftRecursionAndReuse {

	@Test(timeout = 15000)
	public void mutualIndirectNullableLeftRecursionAndTailCallCycles() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. Mutual left-recursion: r0 : r1 'a' | 'b' ; r1 : r0 'c' | 'a' ; (buildRaw keeps ll1Table null -> exercises overflow)
		AtnBuilder mb = AtnBuilder.parser(3);
		RuleStartState r0 = mb.rule(0);
		RuleStartState r1 = mb.rule(1);
		BasicBlockStartState r0Dec = altBlock(mb, r0);
		BasicState r0Alt1 = mb.basic(0);
		eps(r0Dec, r0Alt1);
		BasicState r0Alt2 = branchAtom(mb, r0Dec, r0Dec.endState, 2);
		callAtom(mb, r0Alt1, r1, r0Dec.endState, 1);
		BasicBlockStartState r1Dec = altBlock(mb, r1);
		BasicState r1Alt1 = mb.basic(1);
		eps(r1Dec, r1Alt1);
		BasicState r1Alt2 = branchAtom(mb, r1Dec, r1Dec.endState, 1);
		callAtom(mb, r1Alt1, r0, r1Dec.endState, 3);
		ATN mutAtn = mb.buildRaw();
		freezeAll(mutAtn);

		Parser pA = plainParser(mutAtn, 1, 1);
		EpsilonClosure mEc = new EpsilonClosure(pA.getInterpreter());
		ATNConfigSet mSrc = cfgSet(cfg(r0Alt1, 1), cfg(r0Alt2, 2));
		ATNConfigSet mPred = closeSet(mEc, mSrc, true, true, cache, false);
		ATNConfigSet mBfs = closeSet(mEc, mSrc, false, true, cache, false);
		assertTrue(mPred.getStates().contains(r1Alt2) && mPred.getStates().contains(r0Alt2)
			&& mBfs.getStates().contains(r1Alt2) && mBfs.getStates().contains(r0Alt2)
			&& pA.getInterpreter().adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()) == 1);
		Parser pB = plainParser(mutAtn, 2);
		assertEquals(2, pB.getInterpreter().adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));

		// Busy-set substituting subclass with nested closure on mutual left-recursive ATN
		final boolean[] nestedRan = { false };
		ParserATNSimulator busySwapSim = new ParserATNSimulator(pA, mutAtn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				if (!nestedRan[0] && intermediate != null && !collectPredicates) {
					nestedRan[0] = true;
					ATNConfigSet sideCfg = new ATNConfigSet();
					super.closure(cfg(r0Alt2, 1), sideCfg, new ATNConfigSet(), new HashSet<ATNConfig>(), false, true, contextCache, 0, false);
					assertTrue(sideCfg.getStates().contains(r0Alt2));
				}
				super.closure(config, configs, intermediate, new HashSet<ATNConfig>(closureBusy), collectPredicates,
					hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet cycSrc = cfgSet(cfg(r0, 1));
		ATNConfigSet bsBfs = new ATNConfigSet();
		ATNConfigSet bsRec = new ATNConfigSet();
		busySwapSim.closure(cycSrc, bsBfs, false, true, new PredictionContextCache(), false);
		busySwapSim.closure(cycSrc, bsRec, true, true, new PredictionContextCache(), false);
		assertTrue(nestedRan[0] && bsBfs.getStates().contains(r0Alt2) && bsBfs.getStates().contains(r1Alt2)
			&& bsBfs.getStates().equals(bsRec.getStates()));
		ATNConfigSet extInter = new ATNConfigSet();
		busySwapSim.closure(cycSrc.get(0), new ATNConfigSet(), extInter, new HashSet<ATNConfig>(), false, true, cache, 0, false);
		ATNConfigSet extPredOut = new ATNConfigSet();
		busySwapSim.closure(cycSrc.get(0), extPredOut, new ATNConfigSet(), new HashSet<ATNConfig>(), true, true, cache, 0, false);
		assertTrue(!extInter.isEmpty() && extPredOut.getStates().contains(r1Alt2));

		// 2. Indirect left-recursion merging into ArrayPredictionContext
		AtnBuilder ib = AtnBuilder.parser(5);
		RuleStartState ir0 = ib.rule(0);
		RuleStartState ir1 = ib.rule(1);
		RuleStartState ir2 = ib.rule(2);
		BasicState ir0X = callAtom(ib, ir0, ir1, ir0.stopState, 1);
		BasicBlockStartState ir1Dec = altBlock(ib, ir1);
		BasicState ir1C1 = ib.basic(1);
		BasicState ir1C2 = ib.basic(1);
		eps(ir1Dec, ir1C1);
		eps(ir1Dec, ir1C2);
		BasicState ir1Y = callAtom(ib, ir1C1, ir2, ir1Dec.endState, 2);
		BasicState ir1Z = callAtom(ib, ir1C2, ir2, ir1Dec.endState, 3);
		BasicBlockStartState ir2Dec = altBlock(ib, ir2);
		BasicState ir2Call = ib.basic(2);
		eps(ir2Dec, ir2Call);
		BasicState ir2A = branchAtom(ib, ir2Dec, ir2Dec.endState, 5);
		BasicState ir2W = callAtom(ib, ir2Call, ir1, ir2Dec.endState, 4);
		ATN indAtn = ib.buildRaw();
		freezeAll(indAtn);

		EpsilonClosure iEc = new EpsilonClosure(plainParser(indAtn, 5).getInterpreter());
		ATNConfigSet iSrc = cfgSet(fullCfg(ir0, 1));
		assertTrue(closeSet(iEc, iSrc, false, false, cache, false).getStates().contains(ir2A)
			&& closeSet(iEc, iSrc, true, false, cache, false).getStates().contains(ir2A));

		ir2A.removeTransition(0);
		eps(ir2A, ir2Dec.endState);
		ir2A.freezeOptimizedTransitions();
		indAtn.freezeStatesSnapshot();
		ATNConfigSet nullR2 = closeSet(iEc, iSrc, false, false, cache, false);
		assertTrue(nullR2.getStates().contains(ir1Y) && nullR2.getStates().contains(ir1Z) && !nullR2.getStates().contains(ir2W));

		eps(ir1Y, ir1Dec.endState);
		ir1Y.freezeOptimizedTransitions();
		indAtn.freezeStatesSnapshot();
		ATNConfigSet nullR1 = closeSet(iEc, iSrc, false, false, cache, false);
		assertTrue(nullR1.getStates().contains(ir0X) && nullR1.getStates().contains(ir1Y)
			&& nullR1.getStates().contains(ir1Z) && nullR1.getStates().contains(ir2W));

		// 3. Nullable left-prefix full-context closure preserves 2nd-entry follow + self-tail-call cycle
		AtnBuilder nb = AtnBuilder.parser(3);
		RuleStartState aS = nb.rule(0);
		RuleStartState bS = nb.rule(1);
		RuleStartState sS = nb.rule(2);
		BasicBlockStartState aDec = altBlock(nb, aS);
		BasicState aCallB = nb.basic(0);
		BasicState aAfterB = nb.basic(0);
		eps(aDec, aCallB);
		BasicState aAlt2 = branchAtom(nb, aDec, aDec.endState, 1);
		call(aCallB, bS, 0, aAfterB);
		BasicState aFollowC = callAtom(nb, aAfterB, aS, aDec.endState, 2);
		eps(bS, bS.stopState);
		BasicState sFollowS = callAtom(nb, sS, aS, sS.stopState, 3);
		ATN npAtn = nb.buildRaw();
		freezeAll(npAtn);

		EpsilonClosure nEc = new EpsilonClosure(plainParser(npAtn, 1).getInterpreter());
		assertTrue(closeSet(nEc, cfgSet(fullCfg(aCallB, 1), fullCfg(aAlt2, 2)), true, false, cache, false).getStates().contains(aAlt2));
		aAlt2.removeTransition(0);
		eps(aAlt2, aDec.endState);
		aAlt2.freezeOptimizedTransitions();
		npAtn.freezeStatesSnapshot();
		ATNConfigSet srcS = cfgSet(fullCfg(sS, 1));
		ATNConfigSet nRec = closeSet(nEc, srcS, true, false, cache, false);
		ATNConfigSet nBfs = closeSet(nEc, srcS, false, false, cache, false);
		assertTrue(nRec.getStates().contains(sFollowS) && nRec.getStates().contains(aFollowC)
			&& nBfs.getStates().contains(sFollowS) && nBfs.getStates().contains(aFollowC));

		AtnBuilder tb = AtnBuilder.parser(2);
		RuleStartState tS = tb.rule(0);
		call(tS, tS, 0, tS.stopState).optimizedTailCall = true;
		BasicState tLeaf = branchAtom(tb, tS, tS.stopState, 1);
		ATN tailAtn = tb.buildRaw();
		freezeAll(tailAtn);
		EpsilonClosure tEc = new EpsilonClosure(plainParser(tailAtn, 1).getInterpreter());
		ATNConfigSet tSrc = cfgSet(fullCfg(tS, 1));
		assertTrue(closeSet(tEc, tSrc, false, false, cache, false).getStates().contains(tLeaf)
			&& closeSet(tEc, tSrc, true, false, cache, false).getStates().contains(tLeaf));
	}

	@Test(timeout = 15000)
	public void activePushReturnsDeepChainAndCloseOneIsolation() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. Nullable continuation call A : B C ; B : eps | B 'x' ; C : D 'z' ; D : 'y'
		AtnBuilder ab = AtnBuilder.parser(4);
		RuleStartState aS = ab.rule(0);
		RuleStartState bS = ab.rule(1);
		RuleStartState cS = ab.rule(2);
		RuleStartState dS = ab.rule(3);
		BasicState aAfterB = ab.basic(0);
		call(aS, bS, 0, aAfterB);
		call(aAfterB, cS, 0, aS.stopState);
		BasicBlockStartState bDec = altBlock(ab, bS);
		BasicState bAltEps = ab.basic(1);
		BasicState bAltRec = ab.basic(1);
		eps(bDec, bAltEps);
		eps(bDec, bAltRec);
		eps(bAltEps, bDec.endState);
		BasicState bFollowX = callAtom(ab, bAltRec, bS, bDec.endState, 1);
		callAtom(ab, cS, dS, cS.stopState, 3);
		BasicState dLeafY = branchAtom(ab, dS, dS.stopState, 2);
		ATN contAtn = ab.buildRaw();
		freezeAll(contAtn);

		Parser contP = plainParser(contAtn, 1);
		EpsilonClosure contEc = new EpsilonClosure(contP.getInterpreter());
		ATNConfigSet contSrc = cfgSet(fullCfg(aS, 1));
		ATNConfigSet contRec = closeSet(contEc, contSrc, true, false, cache, false);
		ATNConfigSet contNoSum = closeSet(contEc, contSrc, false, false, cache, true);
		assertTrue(contRec.getStates().contains(dLeafY) && contRec.getStates().contains(bFollowX)
			&& contNoSum.getStates().contains(dLeafY) && contNoSum.getStates().contains(bFollowX));
		ParserATNSimulator contVirt = virtualEpsSim(contP, contAtn);
		ATNConfigSet vRec = new ATNConfigSet();
		ATNConfigSet vBfs = new ATNConfigSet();
		contVirt.closure(contSrc, vRec, true, false, cache, false);
		contVirt.closure(contSrc, vBfs, false, false, cache, false);
		assertTrue(vRec.getStates().contains(dLeafY) && vRec.getStates().contains(bFollowX)
			&& vBfs.getStates().contains(dLeafY) && vBfs.getStates().contains(bFollowX));

		// 2. 36-level non-tail chain (grows activePushReturns 32->64) + duplicate r0 push + direct leaf summary
		AtnBuilder db = AtnBuilder.parser(2);
		int depth = 36;
		RuleStartState[] starts = new RuleStartState[depth];
		for (int i = 0; i < depth; i++) {
			starts[i] = db.rule(i);
		}
		for (int b = 0; b < 2; b++) {
			BasicState br = db.basic(0);
			eps(starts[0], br);
			call(br, starts[1], 0, starts[0].stopState);
		}
		for (int i = 1; i < depth - 1; i++) {
			call(starts[i], starts[i + 1], 0, starts[i].stopState);
		}
		BasicState leaf = branchAtom(db, starts[depth - 1], starts[depth - 1].stopState, 1);
		ATN deepAtn = db.buildRaw();
		freezeAll(deepAtn);
		deepAtn.buildAndPublishStaticSummary();

		EpsilonClosure deepEc = new EpsilonClosure(plainParser(deepAtn, 1).getInterpreter());
		ATNConfigSet deepSrc = cfgSet(fullCfg(starts[0], 1));
		assertTrue(closeSet(deepEc, deepSrc, true, false, cache, false).getStates().contains(leaf)
			&& closeSet(deepEc, deepSrc, false, false, cache, false).getStates().contains(leaf)
			&& closeSet(deepEc, cfgSet(cfg(starts[depth - 2], 1)), false, true, cache, false).getStates().contains(leaf));

		// 3. Standalone closeOne session isolation, zero dead tracking, substituted intermediate, nested unrelated closeOne
		AtnBuilder sb = AtnBuilder.parser(3);
		RuleStartState s0 = sb.rule(0);
		BasicState s0F = sb.basic(0);
		RuleStartState s1 = sb.rule(1);
		BasicState s1L = sb.basic(1);
		atom(s0, s0.stopState, 1);
		call(s0.stopState, s1, 0, s0F).optimizedTailCall = true;
		atom(s0F, sb.basic(0), 2);
		atom(s1, s1L, 1);
		eps(s1L, s1.stopState);
		ATN stopAtn = sb.build();
		freezeAll(stopAtn);

		Parser sp = plainParser(stopAtn, 1);
		EpsilonClosure spEc = sp.getInterpreter().epsilonClosure();
		for (boolean preserveSll : new boolean[] { true, false }) {
			sp.getInterpreter().tail_call_preserves_sll = preserveSll;
			ATNConfigSet stInter = new ATNConfigSet();
			spEc.closeOne(cfg(s0.stopState, 1), new ATNConfigSet(), stInter, new HashSet<ATNConfig>(), false, true, new PredictionContextCache(), 0, false);
			assertTrue(!stInter.isEmpty() && spEc.returnTracker == null);
		}

		final boolean[] subInter = { false };
		ParserATNSimulator subInterSim = new ParserATNSimulator(sp, stopAtn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				if (!subInter[0] && intermediate != null && !collectPredicates) {
					subInter[0] = true;
					ATNConfigSet customInter = new ATNConfigSet() { };
					super.closure(cfg(s0.stopState, 2), configs, customInter,
						closureBusy, collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
					assertTrue(!customInter.isEmpty() && epsilonClosure().returnTracker == null);
				}
				super.closure(config, configs, intermediate, closureBusy, collectPredicates,
					hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet stOut = new ATNConfigSet();
		subInterSim.closure(cfgSet(cfg(s0.stopState, 1)), stOut, false, true, new PredictionContextCache(), false);
		assertTrue(subInter[0] && stOut.getStates().contains(s1));

		AtnBuilder loopB = AtnBuilder.parser(2);
		RuleStartState lc0 = loopB.rule(0);
		BasicState lcMid = loopB.basic(0);
		eps(lc0, lcMid);
		eps(lcMid, lc0);
		BasicState lcLeaf = callAtom(loopB, lcMid, lc0, lc0.stopState, 1);
		ATN lcAtn = loopB.buildRaw();
		freezeAll(lcAtn);
		final boolean[] unrelated = { false };
		ParserATNSimulator lcSim = new ParserATNSimulator(plainParser(lcAtn, 1), lcAtn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				if (!unrelated[0] && config.getState() == lcMid) {
					unrelated[0] = true;
					super.closure(cfg(lcLeaf, 1), new ATNConfigSet(), new ATNConfigSet(), new HashSet<ATNConfig>(), false, true, contextCache, 0, false);
				}
				super.closure(config, configs, intermediate, closureBusy, collectPredicates,
					hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet lcInter = new ATNConfigSet();
		lcSim.closure(cfg(lc0, 1), new ATNConfigSet(), lcInter, new HashSet<ATNConfig>(), false, true, cache, 0, false);
		assertTrue(unrelated[0] && !lcInter.isEmpty() && lcSim.epsilonClosure().returnTracker == null);
	}

	@Test(timeout = 15000)
	public void ruleStopOuterContextDepthEofGatedCycleAndStructuralEpochScaling() {
		// 1. RuleStop -> RuleTransition BFS preserves dipsIntoOuterContext in direct & virtual
		AtnBuilder sb = AtnBuilder.parser(2);
		RuleStartState sr0 = sb.rule(0);
		RuleStartState sr1 = sb.rule(1);
		eps(sr0, sr0.stopState);
		call(sr0.stopState, sr1, 0, sr0.stopState);
		branchAtom(sb, sr1, sr1.stopState, 1);
		ATN srAtn = sb.buildRaw();
		freezeAll(srAtn);

		Parser srP = plainParser(srAtn, 1);
		ATNConfigSet srSrc = cfgSet(cfg(sr0.stopState, 1));
		ATNConfigSet srRec = closeSet(srP.getInterpreter().epsilonClosure(), srSrc, true, true, new PredictionContextCache(), false);
		ATNConfigSet srBfs = closeSet(srP.getInterpreter().epsilonClosure(), srSrc, false, true, new PredictionContextCache(), false);
		ATNConfigSet srVirt = new ATNConfigSet();
		virtualEpsSim(srP, srAtn).closure(srSrc, srVirt, false, true, new PredictionContextCache(), false);
		assertTrue(srRec.getDipsIntoOuterContext() && srBfs.getDipsIntoOuterContext() && srVirt.getDipsIntoOuterContext()
			&& srRec.getStates().equals(srBfs.getStates()) && srRec.getStates().equals(srVirt.getStates()));

		// 2. EOF-gated rule cycle
		AtnBuilder eb = AtnBuilder.parser(3);
		RuleStartState e0 = eb.rule(0);
		RuleStartState e1 = eb.rule(1);
		BasicState e0AfterEof = eb.basic(0);
		BasicState e1AfterEof = eb.basic(1);
		callAtom(eb, e0, e1, e0.stopState, 1);
		atom(e0, e0AfterEof, Token.EOF);
		BasicState e0Leaf = branchAtom(eb, e0, e0.stopState, 1);
		callAtom(eb, e0AfterEof, e0, e0.stopState, 2);
		atom(e1, e1AfterEof, Token.EOF);
		BasicState e1Leaf = branchAtom(eb, e1, e1.stopState, 2);
		callAtom(eb, e1AfterEof, e0, e1.stopState, 3);
		ATN eofAtn = eb.buildRaw();
		freezeAll(eofAtn);
		assertFalse(eofAtn.getStaticSummary().hasZeroTokenRuleCycle);

		EpsilonClosure eofEc = new EpsilonClosure(plainParser(eofAtn, 1).getInterpreter());
		ATNConfigSet eofSrc = cfgSet(cfg(e0, 1));
		ATNConfigSet noEof = closeSet(eofEc, eofSrc, false, true, new PredictionContextCache(), false);
		assertTrue(eofEc.returnTracker == null && noEof.getStates().contains(e0Leaf) && noEof.getStates().contains(e1Leaf));
		ATNConfigSet eofBfs = closeSet(eofEc, eofSrc, false, true, new PredictionContextCache(), true);
		assertTrue(eofEc.returnTracker != null
			&& closeSet(eofEc, eofSrc, true, true, new PredictionContextCache(), true).getStates().equals(eofBfs.getStates()));

		// 3. Structural edit invalidates noPredClosure epoch even while staticSummary == null + linear addState scaling
		AtnBuilder epb = AtnBuilder.parser(3);
		RuleStartState start = epb.rule(0);
		BasicState[] ch = epsChain(epb, 0, 3);
		eps(start, ch[0]);
		atom(ch[2], start.stopState, 1);
		ATN epAtn = epb.buildRaw();
		freezeAll(epAtn);
		epAtn.buildAndPublishStaticSummary();

		EpsilonClosure epEc = new EpsilonClosure(plainParser(epAtn, 1).getInterpreter());
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet epSrc = cfgSet(cfg(ch[0], 1));
		assertEquals(Collections.singleton(ch[2]), closeSet(epEc, epSrc, false, true, cache, false).getStates());
		int epoch1 = ch[0].noPredClosure.epoch;
		assertEquals(epAtn.structuralEpoch(), epoch1);

		BasicState s3 = new BasicState();
		s3.ruleIndex = 0;
		epAtn.addState(s3);
		boolean summaryCleared = epAtn.staticSummary == null;
		atom(s3, start.stopState, 2);
		eps(ch[1], s3);
		ATNConfigSet second = closeSet(epEc, epSrc, false, true, cache, false);
		assertTrue(summaryCleared && epAtn.structuralEpoch() > epoch1
			&& second.getStates().contains(ch[2]) && second.getStates().contains(s3));

		ch[1].removeTransition(0);
		epAtn.removeState(ch[2]);
		freezeAll(epAtn);
		assertTrue(Collections.singleton(s3).equals(closeSet(epEc, epSrc, false, true, cache, false).getStates())
			&& epAtn.structuralEpoch() == ch[0].noPredClosure.epoch);

		int beforeDec = epAtn.structuralEpoch();
		BasicBlockStartState extraDec = new BasicBlockStartState();
		extraDec.ruleIndex = 0;
		epAtn.addState(extraDec);
		epAtn.defineDecisionState(extraDec);
		ATNDeserializationOptions noOpt = opts(true, false, false);
		ATN dSmall = new ATNDeserializer(noOpt).deserialize(
			ATNSerializer.getSerializedAsChars(linearAtomChain(20), Collections.singletonList("r0")));
		ATN dLarge = new ATNDeserializer(noOpt).deserialize(
			ATNSerializer.getSerializedAsChars(linearAtomChain(80), Collections.singletonList("r0")));
		ATN cntAtn = new ATN(ATNType.PARSER, 2);
		int eBase = cntAtn.structuralEpoch();
		for (int i = 0; i < 100; i++) {
			cntAtn.addState(new BasicState());
		}
		assertTrue(epAtn.structuralEpoch() >= beforeDec + 2
			&& dLarge.structuralEpoch() < dSmall.structuralEpoch() * 5
			&& cntAtn.structuralEpoch() == eBase + 100);
	}

	@Test
	public void retainedBuffersReuseOversizedDepthNegativeAndWave3Edges() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. Retained busy set & buffers reused across closures; predicate/empty paths; HashSet subclass; 3-layer chain
		AtnBuilder tb = AtnBuilder.parser(1);
		BasicState st = tb.basic(0);
		EpsilonClosure cl = new ParserATNSimulator(tb.atn).epsilonClosure();
		cl.close(new ATNConfigSet(), new ATNConfigSet(), false, false, PredictionContextCache.UNCACHED, false);
		assertFalse(cl.hasIntermediateBuffers());

		ATNConfigSet src1 = cfgSet(cfg(st, 1));
		assertTrue(closeSet(cl, src1, true, false, PredictionContextCache.UNCACHED, false).size() >= 1
			&& !cl.hasIntermediateBuffers() && cl.retainedBufferA() == null && cl.retainedBufferB() == null
			&& cl.retainedBusy().isEmpty());

		closeSet(cl, src1, false, false, PredictionContextCache.UNCACHED, false);
		Object bufA = cl.retainedBufferA();
		Set<ATNConfig> busy = cl.retainedBusy();
		assertTrue(cl.hasIntermediateBuffers() && bufA != null && cl.retainedBufferB() == null && busy instanceof OpenAddressedHashSet);
		closeSet(cl, cfgSet(cfg(st, 2)), false, false, PredictionContextCache.UNCACHED, false);
		assertTrue(cl.retainedBufferA() == bufA && cl.retainedBufferB() == null && cl.retainedBusy() == busy
			&& busy.isEmpty() && cl.isRetainedBufferAEmpty() && busy.add(cfg(st, 1)) && !busy.add(cfg(st, 1)));
		busy.clear();

		AtnBuilder subB = AtnBuilder.parser(1);
		BasicState subS = subB.basic(0);
		RuleStopState subStop = subB.add(new RuleStopState(), 0);
		eps(subS, subStop);
		eps(subStop, subB.basic(0));
		final boolean[] swapped = { false };
		ParserATNSimulator subSim = new ParserATNSimulator(subB.atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				swapped[0] = true;
				super.closure(config, configs, intermediate, new HashSet<ATNConfig>(closureBusy),
					collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};
		assertTrue(closeSet(subSim.epsilonClosure(), cfgSet(cfg(subS, 1)),
			true, false, PredictionContextCache.UNCACHED, false).size() >= 1 && swapped[0]);

		// Right-recursive stop edge with unadded RuleStartState (stateNumber == -1 -> StaticLL1Analyzer L456)
		ATN rrAtn = new ATN(ATNType.PARSER, 1);
		RuleStopState rrStop = new RuleStopState();
		BasicState rrAgain = new BasicState();
		rrStop.ruleIndex = rrAgain.ruleIndex = 0;
		rrAtn.addState(rrStop);
		rrAtn.addState(rrAgain);
		eps(rrStop, rrAgain);
		eps(rrAgain, rrStop);
		rrAtn.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		rrAtn.ruleToStopState = new RuleStopState[] { rrStop };
		assertTrue(closeSet(new ParserATNSimulator(rrAtn).epsilonClosure(),
			cfgSet(cfg(rrStop, 1)), false, true, PredictionContextCache.UNCACHED, false).size() >= 1);

		// 3-layer chain + unbind/rebind + closeStartTransitions with returnTracker != null
		AtnBuilder ch3 = AtnBuilder.parser(1);
		RuleStartState c0 = ch3.rule(0);
		RuleStartState c1 = ch3.rule(1);
		RuleStartState c2 = ch3.rule(2);
		call(c0, c1, 0, ch3.basic(0));
		call(c1, c2, 0, ch3.basic(1));
		atom(c2, c2.stopState, 1);
		BasicBlockStartState chDec = ch3.block(0);
		atom(chDec, c0.stopState, 1);
		ParserATNSimulator ch3Sim = new ParserATNSimulator(ch3.buildRaw());
		EpsilonClosure ch3Ec = ch3Sim.epsilonClosure();
		closeSet(ch3Ec, cfgSet(cfg(c0, 1)), false, true, PredictionContextCache.UNCACHED, false);
		assertTrue(ch3Ec.retainedBufferA() != null && ch3Ec.retainedBufferB() != null);
		ch3Ec.returnTracker = new FreshReturnTracker();
		ch3Ec.inClose = true;
		ch3Ec.unbind();
		assertFalse(ch3Ec.inClose);
		ch3Ec.rebind(ch3Sim);
		ATNConfigSet chStartOut = new ATNConfigSet();
		ch3Ec.closeStartTransitions(chDec, PredictionContext.EMPTY_FULL, chStartOut, false, PredictionContextCache.UNCACHED, false, null);
		assertFalse(chStartOut.isEmpty());

		// 2. Zero-wave/bigSrc bfsWorklist, rsKeys oversized, popIfActiveReturnTop, activePushReturns oversized
		AtnBuilder owB = AtnBuilder.parser(2);
		RuleStartState w0 = owB.rule(0);
		RuleStartState w1 = owB.rule(1);
		call(w0, w1, 0, w0.stopState);
		branchAtom(owB, w1, w1.stopState, 1);
		branchAtom(owB, w1, w1.stopState, 2);
		ATN owAtn = owB.buildRaw();
		owAtn.freezeStatesSnapshot();
		ParserATNSimulator owSim = plainParser(owAtn, 1).getInterpreter();
		EpsilonClosure owEc = new EpsilonClosure(owSim);
		closeSet(owEc, cfgSet(cfg(w1, 1)), false, false, cache, false);
		assertFalse(owEc.isOversized(1024));
		ATNConfigSet bigSrc = new ATNConfigSet();
		for (int i = 0; i < 80; i++) {
			bigSrc.add(cfg(w0, 1 + i));
		}
		closeSet(owEc, bigSrc, false, false, cache, false);

		EpsilonClosure pushEc = new EpsilonClosure(owSim);
		for (int i = 0; i < 33; i++) {
			pushEc.pushActiveReturn(i);
		}
		assertTrue(pushEc.isOversized(32) && !pushEc.isOversized(64));
		for (int i = 0; i < 33; i++) {
			pushEc.popActiveReturn();
		}
		pushEc.pushActiveReturn(10);
		assertTrue(!pushEc.popIfActiveReturnTop(20) && pushEc.popIfActiveReturnTop(10) && !pushEc.popIfActiveReturnTop(10));
		for (int i = 0; i < 40; i++) {
			pushEc.visited.recordQueuedReturnState(100 + i, 0);
		}
		assertTrue(pushEc.isOversized(64) && !pushEc.isOversized(256));

		// 3. depth < 0 pushRuleTransition + dup preds/precPreds + curStates==null / bumped epoch walk + wave3Atn
		AtnBuilder dpB = AtnBuilder.parser(4);
		RuleStartState d0 = dpB.rule(0);
		RuleStartState d1 = dpB.rule(1);
		RuleStartState d2 = dpB.rule(2);
		BasicState d0Follow = dpB.basic(0);
		BasicState[] dp = new BasicState[6];
		for (int i = 0; i < dp.length; i++) {
			dp[i] = dpB.basic(2);
		}
		call(d0, d1, 0, d0Follow);
		callAtom(dpB, d0Follow, d2, d0.stopState, 1);
		eps(d1, d1.stopState);
		eps(d1.stopState, d0Follow);
		pred(d2, dp[0], 2, 0, false);
		pred(dp[0], dp[1], 2, 0, false);
		pred(dp[1], dp[2], 2, 1, true);
		precPred(dp[2], dp[3], 2);
		precPred(dp[3], dp[4], 2);
		atom(dp[4], dp[5], 2);
		eps(dp[5], d2.stopState);
		ATN depAtn = dpB.buildRaw();
		freezeAll(depAtn);
		ATNStaticSummary depSum = depAtn.getStaticSummary();

		EpsilonClosure dEc = new EpsilonClosure(plainParser(depAtn, 1).getInterpreter());
		assertTrue(closeSet(dEc, cfgSet(cfg(d1.stopState, 1), cfg(d2, 2)), true, true, cache, false).getStates().contains(dp[4]));

		dEc.inClose = true;
		dEc.curConfigs = new ATNConfigSet();
		dEc.curBusy = dEc.retainedBusy();
		dEc.curContextCache = cache;
		dEc.curStates = null;
		dEc.curDirect = true;
		dEc.curHasMoreContexts = true;
		dEc.curSummary = depSum;
		dEc.curSummaryEpoch = depSum.structuralEpoch;
		dEc.curIntermediate = new ATNConfigSet();
		dEc.pushActiveReturn(999);
		try {
			dEc.walk(d1.stopState, sc(PredictionContext.EMPTY_LOCAL, d0Follow.stateNumber), cfg(d1.stopState, 1), 0, false);
			ArrayPredictionContext arrForStop = new ArrayPredictionContext(
				new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
				new int[] { d0Follow.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
			dEc.walk(d1.stopState, arrForStop, ATNConfig.create(d1.stopState, 2, arrForStop), 0, false);
			depAtn.bumpStructuralEpoch();
			dEc.visited.clear();
			dEc.walk(d1.stopState, PredictionContext.EMPTY_LOCAL, cfg(d1.stopState, 3), 0, false);
			dEc.walk(d0, PredictionContext.EMPTY_LOCAL, cfg(d0, 4), 0, false);
		}
		finally {
			dEc.popActiveReturn();
			dEc.unbind();
		}

		AtnBuilder w3B = AtnBuilder.parser(2);
		RuleStartState sA = w3B.rule(0);
		RuleStartState sB = w3B.rule(1);
		RuleStartState sC = w3B.rule(2);
		RuleStartState sD = w3B.rule(3);
		call(sA, sB, 0, sA.stopState);
		call(sB, sC, 0, sB.stopState);
		eps(sC, sC.stopState);
		call(sA.stopState, sD, 0, sC.stopState);
		call(sA.stopState, sD, 0, sA.stopState).optimizedTailCall = true;
		BasicState sDLeaf = branchAtom(w3B, sD, sD.stopState, 1);
		ATN w3Atn = w3B.buildRaw();
		w3Atn.freezeStatesSnapshot();
		Parser w3p = plainParser(w3Atn, 1);
		w3p.getInterpreter().optimize_tail_calls = true;
		w3p.getInterpreter().tail_call_preserves_sll = false;
		assertTrue(closeSet(w3p.getInterpreter().epsilonClosure(), cfgSet(cfg(sA, 1)), false, true, cache, false).getStates().contains(sDLeaf));
	}

	private static ATN linearAtomChain(int atoms) {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState start = b.rule(0);
		ATNState prev = start;
		for (int i = 0; i < atoms; i++) {
			BasicState mid = b.basic(0);
			atom(prev, mid, 1);
			prev = mid;
		}
		atom(prev, start.stopState, 2);
		return b.buildRaw();
	}

	@Test
	public void testRuleStopTailCallDepthPositiveNullSummaryAndSubclassAddConfig() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. L828 (#46): walkRuleStopTransitions with fastRuleStopBusy == true && collectPredicates == true && depth > 0
		//    via an optimized tail-call rule r0 -> r1 (keeps predictionContext == EMPTY_LOCAL while depth == 1 > 0!).
		AtnBuilder tcB = AtnBuilder.parser(4);
		RuleStartState r0 = tcB.rule(0);
		RuleStartState r1 = tcB.rule(1);
		BasicState r0Call = tcB.basic(0);
		BasicState r0Follow = tcB.basic(0);
		BasicState r1After = tcB.basic(1);
		eps(r0, r0Call);
		RuleTransition rt = call(r0Call, r1, 0, r0Follow);
		rt.tailCall = true;
		rt.optimizedTailCall = true;
		eps(r1.stopState, r0Follow);
		eps(r0Follow, r0.stopState);
		eps(r1, r1.stopState);
		atom(r0.stopState, r1After, 1);
		ATN tcAtn = tcB.buildRaw();
		freezeAll(tcAtn);
		ParserATNSimulator tcSim = plainParser(tcAtn, 1).getInterpreter();
		tcSim.optimize_tail_calls = true;
		EpsilonClosure tcEc = new EpsilonClosure(tcSim);
		ATNConfigSet tcOut = closeSet(tcEc, cfgSet(cfg(r0, 1)), true, true, cache, false);
		assertNotNull(tcOut);

		// 2. L841 (#111): walkRuleStopTransitions with fastRuleStopBusy && !collectPredicates && !treatEof
		//    && curIntermediate != null && curSummary == null (ATN with maxTokenType == -1 so getStaticSummary() == null!).
		AtnBuilder bigTokB = AtnBuilder.parser(-1);
		RuleStartState bt0 = bigTokB.rule(0);
		BasicState btAfter = bigTokB.basic(0);
		eps(bt0, bt0.stopState);
		eps(bt0.stopState, btAfter);
		atom(btAfter, bt0.stopState, 1);
		ATN bigTokAtn = bigTokB.buildRaw();
		freezeAll(bigTokAtn);
		assertNull(bigTokAtn.getStaticSummary());
		ParserATNSimulator btSim = plainParser(bigTokAtn, 1).getInterpreter();
		ATNConfigSet btOut = closeSet(new EpsilonClosure(btSim), cfgSet(cfg(bt0, 1)), false, true, cache, false);
		assertTrue(btOut.getStates().contains(btAfter));

		// 3. L974 (#23): !curDirect (ParserATNSimulator subclass) calling addConfig where template.getState() != state
		ParserATNSimulator subSim = new ParserATNSimulator(plainParser(tcAtn, 1), tcAtn) { };
		EpsilonClosure subEc = new EpsilonClosure(subSim);
		ATNConfigSet subOut = new ATNConfigSet();
		subEc.curConfigs = subOut;
		subEc.curContextCache = cache;
		subEc.curDirect = false;
		subEc.curHasMoreContexts = false;
		try {
			// Pass configState == r0Follow != template.getState() (r0) to closeRuleStop -> addConfig(!curDirect, state != template.state)!
			ReflectTestSupport.invoke(subEc, "addConfig",
				new Class<?>[] { ATNState.class, PredictionContext.class, ATNConfig.class },
				r0Follow, PredictionContext.EMPTY_LOCAL, cfg(r0, 1));
		}
		finally {
			subEc.unbind();
		}
		assertEquals(1, subOut.size());
		assertSame(r0Follow, subOut.get(0).getState());
	}
}
