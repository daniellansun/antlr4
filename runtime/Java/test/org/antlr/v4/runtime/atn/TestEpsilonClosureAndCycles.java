/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.InterpreterRuleContext;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.*;
import static org.junit.Assert.*;

/**
 * Tests for lexer/parser epsilon-closure cycles, EOF DFA/ATN cycle guards,
 * {@link ShadowFullDFA}, {@link EpsilonClosure}, and
 * {@link EpsilonClosureColdOps} deep-hop, precedence, tail-call, and virtual
 * dispatch branches.
 */
public class TestEpsilonClosureAndCycles {

	static void freezeAll(ATN atn) {
		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
	}

	/** Plain parser without {@code precpred} override so {@code FLAG_DEFAULT_PRECPRED} stays active. */
	static Parser plainParser(final ATN atn, TokenStream input) {
		Parser p = new Parser(input) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "ClosureTest.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		return p;
	}

	static Parser plainParser(ATN atn, int... tokens) {
		return plainParser(atn, primedStream(tokens));
	}

	static ParserATNSimulator virtualEpsSim(Parser parser, ATN atn) {
		return new ParserATNSimulator(parser, atn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
	}

	static ATNConfigSet cfgSet(ATNConfig... configs) {
		ATNConfigSet s = new ATNConfigSet();
		for (ATNConfig c : configs) {
			s.add(c);
		}
		return s;
	}

	static ATNConfigSet closeSet(EpsilonClosure ec, ATNConfigSet src, boolean preds, boolean fullCtx,
								 PredictionContextCache cache, boolean eofAsEps) {
		ATNConfigSet dst = new ATNConfigSet();
		ec.close(src, dst, preds, fullCtx, cache, eofAsEps);
		return dst;
	}

	static BasicState[] epsChain(AtnBuilder b, int ruleIndex, int len) {
		BasicState[] chain = new BasicState[len];
		for (int i = 0; i < len; i++) {
			chain[i] = b.basic(ruleIndex);
			if (i > 0) {
				eps(chain[i - 1], chain[i]);
			}
		}
		return chain;
	}

	static StarLoopEntryState precLoopState(AtnBuilder b, int ruleIndex) {
		StarLoopEntryState s = b.add(new StarLoopEntryState(), ruleIndex);
		s.precedenceRuleDecision = true;
		s.precedenceLoopbackStates = new BitSet();
		b.atn.defineDecisionState(s);
		return s;
	}

	private static ParserInterpreter eofParser(ATN atn) {
		ParserInterpreter parser = new ParserInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.<String>emptyList(), atn, streamOf());
		parser.removeErrorListeners();
		return parser;
	}

	@Test(timeout = 15000)
	public void lexerCyclesEofDfaAtnGuardsAndContextSymbolPublish() {
		AtnBuilder lb1 = AtnBuilder.lexer(Lexer.MAX_CHAR_VALUE);
		BasicState a = lb1.basic(0);
		BasicState b = lb1.basic(0);
		eps(a, b);
		eps(b, a);
		assertFalse(new LexerATNSimulator(lb1.atn).closure(
			CharStreams.fromString(""), fullCfg(a, 1), new OrderedATNConfigSet(), false, false, false));

		AtnBuilder lb2 = AtnBuilder.lexer(Lexer.MAX_CHAR_VALUE);
		for (int i = 0; i < 200; i++) {
			lb2.basic(0);
		}
		BasicState ca = lb2.basic(0);
		BasicState cb = lb2.basic(0);
		eps(ca, cb);
		eps(cb, ca);
		CountingLexerSim cSim = new CountingLexerSim(lb2.atn);
		ATNConfig cStart = fullCfg(ca, 1);
		assertFalse(cSim.closure(CharStreams.fromString(""), cStart, new OrderedATNConfigSet(), false, false, false));
		int afterFirst = cSim.calls;
		assertTrue(afterFirst < 100
			&& !cSim.closure(CharStreams.fromString(""), cStart, new OrderedATNConfigSet(), false, false, false)
			&& cSim.calls > afterFirst);

		// execDFA & execATN EOF self-edge + fresh outermost DFAState per EOF reach
		AtnBuilder pb = AtnBuilder.parser(1);
		BasicBlockStartState dec = pb.add(new BasicBlockStartState(), 0);
		ParserInterpreter p1 = eofParser(pb.atn);
		DFA dfa1 = new DFA(dec, 0);
		DFAState selfSt = new DFAState(dfa1, new ATNConfigSet());
		dfa1.states.put(selfSt, selfSt);
		dfa1.s0.set(selfSt);
		selfSt.setTarget(Token.EOF, selfSt);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		ExposedSim exSim = new ExposedSim(p1, pb.atn);
		assertThrows(NoViableAltException.class, () -> exSim.walk(dfa1, p1.getInputStream(), new SimulatorState(ctx, selfSt, false, ctx)));
		assertTrue(p1.getInputStream().LA(1) == Token.EOF && selfSt.stateNumber == -1);
		assertThrows(NoViableAltException.class, () -> exSim.walkAtn(dfa1, p1.getInputStream(), new SimulatorState(ctx, selfSt, false, ctx)));
		assertEquals(0, p1.getInputStream().index());

		ATNConfigSet shared = new ATNConfigSet();
		FreshReachSim frSim = new FreshReachSim(p1, pb.atn, shared);
		assertThrows(NoViableAltException.class,
			() -> frSim.walkAtn(dfa1, p1.getInputStream(), new SimulatorState(ctx, new DFAState(dfa1, shared), false, ctx)));

		// Full-context EOF revisit with new remaining outer context still accepts
		AtnBuilder fb = AtnBuilder.parser(1);
		BasicBlockStartState fDec = fb.add(new BasicBlockStartState(), 0);
		RuleStartState fRule = fb.add(new RuleStartState(), 0);
		BasicState fFollow = fb.basic(0);
		BasicState fInvoke = fb.basic(0);
		call(fInvoke, fRule, 0, fFollow);
		ParserInterpreter p2 = eofParser(fb.atn);
		DFA dfa2 = new DFA(fDec, 0);
		DFAState startS = new DFAState(dfa2, new ATNConfigSet());
		DFAState revisitS = new DFAState(dfa2, new ATNConfigSet());
		DFAState afterPopS = new DFAState(dfa2, new ATNConfigSet());
		DFAState acceptS = new DFAState(dfa2, new ATNConfigSet());
		acceptS.setAcceptState(new AcceptStateInfo(1));
		revisitS.setContextSensitive(fb.atn);
		revisitS.setContextSymbol(Token.EOF);
		revisitS.setContextTarget(fFollow.stateNumber, afterPopS);
		revisitS.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, acceptS);
		startS.setTarget(Token.EOF, revisitS);
		afterPopS.setTarget(Token.EOF, revisitS);
		ParserRuleContext childCtx = new ParserRuleContext(new ParserRuleContext(), fInvoke.stateNumber);
		assertEquals(1, new ExposedSim(p2, fb.atn).walk(dfa2, p2.getInputStream(),
			new SimulatorState(childCtx, startS, true, childCtx)));

		// Full-context DFA edge notifies getExistingTargetState + DFAState contextSymbol bits
		DFAState obsStart = new DFAState(dfa1, new ATNConfigSet());
		DFAState obsAccept = new DFAState(dfa1, new ATNConfigSet());
		obsAccept.setAcceptState(new AcceptStateInfo(1));
		obsStart.setTarget(Token.EOF, obsAccept);
		ExposedSim obsSim = new ExposedSim(p1, pb.atn);
		ATN csAtn = new ATN(ATNType.PARSER, 2);
		BasicState csSt = new BasicState();
		csAtn.addState(csSt);
		DFAState csDfa = new DFAState(new DFA(csSt, 0), new ATNConfigSet());
		csDfa.setContextSensitive(csAtn);
		csDfa.setContextSymbol(1);
		csDfa.setContextSymbol(2);
		csDfa.setContextSymbol(1);
		assertTrue(obsSim.walk(dfa1, p1.getInputStream(), new SimulatorState(ctx, obsStart, true, ctx)) == 1
			&& obsSim.observed >= 1
			&& csDfa.isContextSymbol(1) && csDfa.isContextSymbol(2) && !csDfa.isContextSymbol(3)
			&& csDfa.contextSymbolAfterEdge(1) && csDfa.contextSymbolAfterEdge(2) && !csDfa.contextSymbolAfterEdge(3));
	}

	@Test(timeout = 15000)
	public void tailStopMemoDeepArrayCycleGuardShadowFullDfaAndLongEpsilonRing() {
		AtnBuilder cb = AtnBuilder.parser(5);
		RuleStartState cS = cb.rule(0);
		BasicBlockStartState cDec = altBlock(cb, cS);
		RuleStartState bS = cb.rule(1);
		BasicState bCall = cb.basic(1);
		RuleStartState aS = cb.rule(2);
		BasicState aCall1 = cb.basic(2);
		BasicState aCall2 = cb.basic(2);
		branchAtom(cb, cDec, cDec.endState, 1);
		BasicState cAlt2 = cb.basic(0);
		eps(cDec, cAlt2);
		eps(cAlt2, cDec.endState);
		eps(bS, bCall);
		call(bCall, cS, 0, bS.stopState);
		eps(cS.stopState, bS.stopState);
		eps(aS, aCall1);
		eps(aS, aCall2);
		eps(bS.stopState, callAtom(cb, aCall1, bS, aS.stopState, 3));
		eps(bS.stopState, callAtom(cb, aCall2, bS, aS.stopState, 4));
		ATN chainAtn = cb.build();

		ParserATNSimulator chainSim = new ParserATNSimulator(chainAtn);
		chainSim.optimize_ll1 = false;
		assertTrue(chainSim.adaptivePredict(primedStream(3), 0, ParserRuleContext.EMPTY) == 2
			&& chainSim.adaptivePredict(primedStream(4), 0, ParserRuleContext.EMPTY) == 2);

		PredictionContext deepArr = PredictionContext.EMPTY_FULL;
		for (int i = 0; i < 10; i++) {
			deepArr = new ArrayPredictionContext(
				new PredictionContext[] { deepArr, deepArr },
				new int[] { cS.stopState.stateNumber, bS.stopState.stateNumber });
		}
		assertTrue(closeSet(chainSim.epsilonClosure(), cfgSet(new ATNConfig(cS.stopState, 1, deepArr)),
			false, false, new PredictionContextCache(), false).size() >= 1);

		ParserATNSimulator snapSim = new ParserATNSimulator(chainAtn) {
			@Override protected boolean snapshotStartState() { return true; }
		};
		DFA chainDfa = chainAtn.decisionToDFA[0];
		assertTrue(ShadowFullDFA.tryWarmPredict(snapSim, chainDfa, primedStream(3), 0, ParserRuleContext.EMPTY, false) == ATN.INVALID_ALT_NUMBER
			&& ShadowFullDFA.predict(chainSim, chainDfa, primedStream(1), 0, ParserRuleContext.EMPTY, true) == ATN.INVALID_ALT_NUMBER);

		// 72-state epsilon ring terminates identically in direct and virtual subclass closure
		AtnBuilder rb = AtnBuilder.parser(2);
		RuleStartState rStart = rb.rule(0);
		BasicState[] ring = epsChain(rb, 0, 72);
		eps(rStart, ring[0]);
		eps(ring[71], ring[0]);
		BasicState exit = branchAtom(rb, ring[71], rStart.stopState, 1);
		ATN ringAtn = rb.buildRaw();
		freezeAll(ringAtn);

		Parser pDirect = plainParser(ringAtn, 1);
		ATNConfigSet ringSrc = cfgSet(ATNConfig.create(ring[0], 1, sc(PredictionContext.EMPTY_FULL, rStart.stopState.stateNumber)));
		ATNConfigSet directOut = closeSet(new EpsilonClosure(pDirect.getInterpreter()), ringSrc, true, true, new PredictionContextCache(), false);
		assertTrue(directOut.getStates().contains(exit));

		final int[] vCalls = new int[1];
		ParserATNSimulator vSim = new ParserATNSimulator(pDirect, ringAtn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				vCalls[0]++;
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts,
					contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet virtOut = new ATNConfigSet();
		vSim.closure(ringSrc.get(0), virtOut, null, new HashSet<ATNConfig>(), true, true, new PredictionContextCache(), 0, false);
		assertTrue(vCalls[0] >= 1 && directOut.getStates().equals(virtOut.getStates()));
	}

	@Test(timeout = 15000)
	public void tailCallSummaryRuleStopVirtualAndColdOpsBranches() {
		final PredictionContext customCtx = new PredictionContext(12345) {
			@Override public int size() { return 1; }
			@Override public PredictionContext getParent(int index) { return PredictionContext.EMPTY_LOCAL; }
			@Override public int getReturnState(int index) { return 2; }
			@Override public int findReturnState(int returnState) { return returnState == 2 ? 0 : -1; }
			@Override protected PredictionContext addEmptyContext() { return this; }
			@Override protected PredictionContext removeEmptyContext() { return this; }
			@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache c) { return this; }
			@Override public boolean isEmpty() { return false; }
			@Override public boolean hasEmpty() { return false; }
			@Override public boolean equals(Object o) { return this == o; }
		};

		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicState r0CallTail = b.basic(0);
		BasicState r0CallNormal = b.basic(0);
		RuleStartState r1 = b.rule(1);
		RuleStartState r2 = b.rule(2);
		StarLoopEntryState precLoop = precLoopState(b, 2);
		BasicState precBody = b.basic(2);
		BasicState precAfter = b.basic(2);

		call(r0CallTail, r1, 0, r0.stopState).optimizedTailCall = true;
		BasicState r0Follow = callAtom(b, r0CallNormal, r1, r0.stopState, 1);
		eps(r0, r0CallTail);
		eps(r0, r0CallNormal);
		branchAtom(b, r1, r1.stopState, 2);
		eps(r1, r1.stopState);
		eps(r2, precLoop);
		eps(r2, r2.stopState);
		eps(r2, r1.stopState);
		eps(precLoop, precBody);
		BasicState r2Leaf = branchAtom(b, precLoop, r2.stopState, 4);
		precPred(precBody, precAfter, 1);
		atom(precAfter, r2.stopState, 3);

		r1.stopState.addTransition(new EpsilonTransition(r0Follow, 2));
		r1.stopState.addTransition(new EpsilonTransition(r0Follow, 0));
		call(r1.stopState, r2, 0, r0.stopState).optimizedTailCall = true;
		call(r1.stopState, r2, 0, r0Follow);
		pred(r1.stopState, r2Leaf, 1, 0, false);
		action(r1.stopState, r2Leaf, 1, 0, false);
		atom(r1.stopState, r2Leaf, Token.EOF);
		ATN atn = b.buildRaw();
		freezeAll(atn);
		atn.buildAndPublishStaticSummary();

		Parser parser = plainParser(atn, 1);
		ParserATNSimulator sim = parser.getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();

		ATNConfigSet srcTail = cfgSet(cfg(r0, 1), ATNConfig.create(r0, 2, sc(PredictionContext.EMPTY_LOCAL, r0Follow.stateNumber)), cfg(r2, 3));
		ATNConfigSet srcRec = cfgSet(fullCfg(r0, 1), cfg(r0, 2), cfg(r1.stopState, 3),
			ATNConfig.create(r1.stopState, 4, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)),
			ATNConfig.create(r1.stopState, 5, customCtx));

		for (boolean eofAsEps : new boolean[] { false, true }) {
			sim.optimize_tail_calls = false;
			closeSet(ec, srcTail, false, true, cache, eofAsEps);
			sim.optimize_tail_calls = true;
			for (boolean keepSll : new boolean[] { true, false }) {
				sim.tail_call_preserves_sll = keepSll;
				closeSet(ec, srcTail, false, true, cache, eofAsEps);
			}
		}
		closeSet(ec, srcRec, true, true, cache, true);
		sim.tail_call_preserves_sll = true;
		closeSet(ec, srcRec, true, true, cache, false);
		sim.closure(cfg(r0, 1), new ATNConfigSet(), null, new HashSet<ATNConfig>(), false, true, cache, 0, false);

		new EpsilonClosure(new ParserATNSimulator(atn)).closeStartTransitions(
			precLoop, PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), true, cache, true, ParserRuleContext.emptyContext());
		EpsilonClosure freshEc = new EpsilonClosure(sim);
		boolean overCheck = ec.isOversized(4) && !ec.isOversized(1 << 20) && freshEc.isOversized(16);
		freshEc.inClose = true;
		freshEc.unbind();

		ATN staleAtn = buildParserAorB();
		freezeAll(staleAtn);
		ATNStaticSummary preBump = staleAtn.getStaticSummary();
		staleAtn.bumpStructuralEpoch();
		assertTrue(overCheck && !freshEc.inClose && preBump != null
			&& !closeSet(new EpsilonClosure(plainParser(staleAtn, 1).getInterpreter()),
				cfgSet(cfg(staleAtn.states.get(0), 1)), false, false, cache, false).isEmpty());

		// Virtual subclass simulator across adaptivePredict (exercises FLAG_DEFAULT_PRECPRED & cachedPrecedenceAlt), BFS, recursive
		atn.clearDFA();
		Parser precParser = plainParser(atn, 4);
		ParserATNSimulator vSim = virtualEpsSim(precParser, atn);
		int firstPred = vSim.adaptivePredict(precParser.getInputStream(), 0, ParserRuleContext.emptyContext());
		precParser.getInputStream().seek(0);
		assertTrue(firstPred == 2 && vSim.adaptivePredict(precParser.getInputStream(), 0, ParserRuleContext.emptyContext()) == 2);
		EpsilonClosure vEc = vSim.epsilonClosure();
		vSim.optimize_tail_calls = true;
		for (boolean keepSll : new boolean[] { false, true }) {
			vSim.tail_call_preserves_sll = keepSll;
			closeSet(vEc, srcTail, false, true, cache, false);
			closeSet(vEc, srcRec, true, true, cache, !keepSll);
		}
		vSim.optimize_tail_calls = false;
		closeSet(vEc, srcTail, false, true, cache, false);

		// Left-recursive unfrozen ATN with duplicate rule pushes & RuleTransition on RuleStopState (direct + virtual)
		AtnBuilder lrb = AtnBuilder.parser(2);
		RuleStartState lrS = lrb.rule(0);
		BasicState lrDup1 = lrb.basic(0);
		BasicState lrDup2 = lrb.basic(0);
		eps(lrS, lrDup1);
		eps(lrS, lrDup2);
		BasicState lrFollow = callAtom(lrb, lrDup1, lrS, lrS.stopState, 1);
		call(lrDup2, lrS, 0, lrFollow);
		atom(lrS, lrS.stopState, 2);
		eps(lrS, lrS.stopState);
		call(lrS.stopState, lrS, 0, lrFollow);
		call(lrS.stopState, lrS, 0, lrFollow);
		ATN lrAtn = lrb.buildRaw();
		lrAtn.freezeStatesSnapshot();

		Parser lrP = plainParser(lrAtn, 1);
		ATNConfigSet lrSrc = cfgSet(cfg(lrS, 1), cfg(lrS.stopState, 2));
		assertTrue(closeSet(lrP.getInterpreter().epsilonClosure(), lrSrc, false, true, cache, false).getStates().contains(lrFollow));
		EpsilonClosure lrVEc = virtualEpsSim(lrP, lrAtn).epsilonClosure();
		assertTrue(closeSet(lrVEc, lrSrc, false, true, cache, false).getStates().contains(lrFollow)
			&& closeSet(lrVEc, lrSrc, true, true, cache, false).getStates().contains(lrFollow));
	}

	@Test(timeout = 15000)
	public void postThresholdChainsPrecedenceMatrixAndColdOpsDirectGuards() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. 70-hop epsilon chain crossing EPSILON_CYCLE_GUARD_THRESHOLD (64)
		AtnBuilder hb = AtnBuilder.parser(4);
		RuleStartState hStart = hb.precRule(0);
		BasicState[] chain = epsChain(hb, 0, 70);
		StarLoopEntryState hPrecLoop = precLoopState(hb, 0);
		BasicState hPrecEntry = hb.basic(0);
		eps(hStart, chain[0]);
		eps(chain[69], chain[65]);
		pred(chain[69], chain[66], 0, 0, false);
		eps(chain[69], hPrecEntry);
		eps(chain[69], hStart.stopState);
		eps(hStart.stopState, hPrecLoop);
		eps(hPrecEntry, hPrecLoop);
		BasicState hLeaf = branchAtom(hb, hPrecLoop, hStart.stopState, 1);
		ATN hopAtn = hb.buildRaw();
		hStart.stopState.freezeOptimizedTransitions();
		hPrecLoop.freezeOptimizedTransitions();
		hLeaf.freezeOptimizedTransitions();
		hopAtn.freezeStatesSnapshot();

		EpsilonClosure hopEc = plainParser(hopAtn, 1).getInterpreter().epsilonClosure();
		PredictionContext singCycle = sc(sc(PredictionContext.EMPTY_LOCAL, chain[65].stateNumber), chain[65].stateNumber);
		PredictionContext arrCycle = new ArrayPredictionContext(
			new PredictionContext[] { singCycle, PredictionContext.EMPTY_FULL },
			new int[] { chain[65].stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		ATNConfigSet hopSrc = cfgSet(ATNConfig.create(hStart, 1, singCycle), ATNConfig.create(hStart, 2, arrCycle));
		assertTrue(closeSet(hopEc, hopSrc, false, true, cache, false).getStates().contains(hLeaf)
			&& closeSet(hopEc, hopSrc, true, true, cache, false).getStates().contains(hLeaf));

		// 2. Unfrozen 68-hop chain at depth == -1 & post-threshold distinct RuleStopStates
		AtnBuilder nb = AtnBuilder.parser(2);
		RuleStartState nStart = nb.rule(0);
		BasicState[] nc = epsChain(nb, 0, 68);
		eps(nStart, nc[0]);
		eps(nc[67], nStart.stopState);
		atom(nc[67], nStart.stopState, 1);
		eps(nStart.stopState, nc[0]);
		ATN negAtn = nb.buildRaw();
		negAtn.freezeStatesSnapshot();
		EpsilonClosure negEc = plainParser(negAtn, 1).getInterpreter().epsilonClosure();
		PredictionContext arrNeg = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { nc[0].stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		negEc.closeOne(ATNConfig.create(nc[0], 1, arrNeg), new ATNConfigSet(), null, negEc.retainedBusy(), false, true, cache, -1, false);
		negEc.closeOne(ATNConfig.create(nc[0], 2, sc(PredictionContext.EMPTY_LOCAL, nc[0].stateNumber)),
			new ATNConfigSet(), null, negEc.retainedBusy(), false, true, cache, -1, false);

		AtnBuilder db = AtnBuilder.parser(2);
		RuleStartState dr0 = db.rule(0);
		RuleStartState dr1 = db.rule(1);
		BasicState drFollow = db.basic(0);
		BasicState[] dc = epsChain(db, 0, EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD);
		eps(dr0, dc[0]);
		eps(dr1, dr1.stopState);
		for (RuleStopState stop : new RuleStopState[] { dr0.stopState, dr1.stopState }) {
			BasicState br = db.basic(0);
			eps(dc[dc.length - 1], br);
			eps(br, stop);
		}
		atom(drFollow, db.basic(0), 1);
		ATN distAtn = db.build();
		freezeAll(distAtn);
		ATNConfigSet distOut = closeSet(plainParser(distAtn, 1).getInterpreter().epsilonClosure(),
			cfgSet(ATNConfig.create(dc[0], 1, sc(PredictionContext.EMPTY_LOCAL, drFollow.stateNumber))), true, false, cache, false);
		assertTrue(distOut.size() == 1 && distOut.getStates().contains(drFollow));

		// 3. RuleStop / Precedence / TailStop / CustomBusy / Virtual matrix during live adaptivePredict
		AtnBuilder mb = AtnBuilder.parser(4);
		RuleStartState m0 = mb.precRule(0);
		StarLoopEntryState m0Prec = precLoopState(mb, 0);
		BasicState m0Body = mb.basic(0);
		BasicState m0After = mb.basic(0);
		RuleStartState m1 = mb.rule(1);
		RuleStartState m2 = mb.rule(2);
		BasicState m0TwoStops = mb.basic(0);
		BasicState m1Leaf = branchAtom(mb, m1, m1.stopState, 2);
		BasicState m1ActTgt = mb.basic(1);
		BasicState m1TailF = mb.basic(1);
		eps(m0, m0Prec);
		eps(m0Prec, m0Body);
		eps(m0Prec, m0.stopState);
		precPred(m0Body, m0After, 5);
		atom(m0After, m0.stopState, 1);
		eps(m0TwoStops, m1.stopState);
		eps(m0TwoStops, m2.stopState);
		atom(m1ActTgt, m1.stopState, 3);
		atom(m1TailF, m1.stopState, 4);
		eps(m2.stopState, m0.stopState);
		m1.stopState.addTransition(new EpsilonTransition(m1Leaf, 0));
		m1.stopState.addTransition(new EpsilonTransition(m1Leaf, 2));
		action(m1.stopState, m1ActTgt, 1, 0, false);
		action(m1.stopState, m1ActTgt, 1, 0, false);
		precPred(m1.stopState, m1Leaf, 1);
		atom(m1.stopState, m1Leaf, 2);
		set(m1.stopState, m1Leaf, IntervalSet.of(2));
		call(m1.stopState, m1, 0, m1TailF).optimizedTailCall = true;
		ATN mat = mb.build();
		freezeAll(mat);

		final boolean[] ranBase = { false };
		CommonTokenStream matStream = primedStream(1);
		StubRecognizers.StubParser matP = StubRecognizers.stubParser(mat, matStream, "r0", "r1", "r2");
		final ParserATNSimulator matSim = matP.getInterpreter();
		matSim.optimize_tail_calls = true;
		matSim.tail_call_preserves_sll = false;
		matSim.optimize_ll1 = false;
		matP.precpredFn = (localctx, precedence) -> {
			if (!ranBase[0]) {
				ranBase[0] = true;
				EpsilonClosure ec = new EpsilonClosure(matSim);
				ATNConfig sup = cfg(m1.stopState, 2);
				sup.setPrecedenceFilterSuppressed(true);
				ATNConfig predSup = ATNConfig.create(m1.stopState, 4, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false));
				predSup.setPrecedenceFilterSuppressed(true);
				ATNConfigSet matSrc = cfgSet(cfg(m0TwoStops, 1), cfg(m2.stopState, 2), cfg(m1.stopState, 1), sup,
					ATNConfig.create(m1.stopState, 3, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)), predSup);
				closeSet(ec, matSrc, false, true, cache, false);
				closeSet(ec, matSrc, false, true, cache, true);
				closeSet(ec, matSrc, true, true, cache, true);
				Set<ATNConfig> customBusy = new HashSet<ATNConfig>();
				matSim.closure(cfg(m1.stopState, 1), new ATNConfigSet(), null, customBusy, false, true, cache, 0, true);
				matSim.closure(cfg(m1.stopState, 1), new ATNConfigSet(), null, customBusy, true, true, cache, 1, false);
				ec.closeStartTransitions(m0Prec, PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), true, cache, true, ParserRuleContext.emptyContext());
			}
			return false;
		};
		matSim.adaptivePredict(matStream, 0, ParserRuleContext.emptyContext());
		assertTrue(ranBase[0]);

		final boolean[] ranVirt = { false };
		ParserATNSimulator matVirt = new ParserATNSimulator(matP, mat) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				if (!ranVirt[0]) {
					ranVirt[0] = true;
					this.closure(cfg(m1.stopState, 1), new ATNConfigSet(), null, new HashSet<ATNConfig>(), false, true, cache, 0, false);
					this.closure(cfg(m1.stopState, 1), new ATNConfigSet(), null, new HashSet<ATNConfig>(), true, true, cache, 1, false);
				}
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		matVirt.optimize_tail_calls = true;
		matVirt.tail_call_preserves_sll = false;
		matVirt.optimize_ll1 = false;
		mat.clearDFA();
		matStream.seek(0);
		matVirt.adaptivePredict(matStream, 0, ParserRuleContext.emptyContext());
		assertTrue(ranVirt[0]);

		// 4. Direct ColdOps guards: applyNoPredPrecLoops visited skip + unknown transition 99 + duplicate EOF atom
		AtnBuilder cob = AtnBuilder.parser(2);
		RuleStartState cs = cob.rule(0);
		BasicState pl = cob.basic(0);
		atom(pl, cs.stopState, 1);
		ParserATNSimulator lSim = new ParserATNSimulator(cob.buildRaw());
		EpsilonClosure lEc = lSim.epsilonClosure();
		ATNConfigSet lOut = new ATNConfigSet();
		lEc.curConfigs = lOut;
		lEc.curBusy = lEc.retainedBusy();
		lEc.curContextCache = PredictionContextCache.UNCACHED;
		lEc.simulator = lSim;
		lEc.curDirect = true;
		lEc.inClose = true;
		ATNConfig seed = cfg(pl, 1);
		assertTrue(lEc.addIntraRuleVisited(pl, PredictionContext.EMPTY_LOCAL, seed, 0, false));
		EpsilonClosureColdOps.applyNoPredPrecLoops(
			lEc, new ATNState[] { pl }, PredictionContext.EMPTY_LOCAL, seed, 0, EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD);
		Transition unknownTr = new Transition(cs.stopState) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		};
		EpsilonClosureColdOps.closeRareTransitionDirect(lEc, PredictionContext.EMPTY_LOCAL, seed, unknownTr, 99, false, 0, false);
		assertEquals(0, lOut.size());
		AtomTransition eofAtom = new AtomTransition(cs.stopState, Token.EOF);
		lEc.curTreatEofAsEpsilon = true;
		EpsilonClosureColdOps.closeRareTransitionDirect(lEc, PredictionContext.EMPTY_LOCAL, seed, eofAtom, Transition.ATOM, false, 0, false);
		EpsilonClosureColdOps.closeRareTransitionDirect(lEc, PredictionContext.EMPTY_LOCAL, seed, eofAtom, Transition.ATOM, false, 0, false);
		assertEquals(1, lOut.size());
		lEc.curTreatEofAsEpsilon = false;
		lEc.inClose = false;
		lEc.unbind();
	}

	@Test
	public void epsilonClosureNullSnapshotRuleStopBusyAndAddConfigBranches() throws Exception {
		// 1. L544 & L928: closeRuleStop with statesSnapshot == null and short snapshot on both Singleton and Array contexts
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		RuleStartState r1 = b.rule(1);
		BasicState afterCall1 = b.basic(0);
		BasicState afterCall2 = b.basic(0);
		eps(r0, afterCall1); // placeholder
		BasicState call1 = b.basic(0);
		BasicState call2 = b.basic(0);
		eps(r0, call1);
		eps(r0, call2);
		call(call1, r1, 0, afterCall1);
		call(call2, r1, 0, afterCall2);
		atom(afterCall1, r0.stopState, 1);
		atom(afterCall2, r0.stopState, 2);
		eps(r1, r1.stopState);
		ATN atn = b.build();
		atn.statesSnapshot = null; // forces snap == null at L544 & L928!

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext singleCtx = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, afterCall1.stateNumber);
		PredictionContext arrCtx = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { afterCall1.stateNumber, afterCall2.stateNumber });
		ATNConfigSet out = new ATNConfigSet();
		ATNConfigSet inter = new ATNConfigSet();
		inter.add(ATNConfig.create(r1.stopState, 1, singleCtx));
		inter.add(ATNConfig.create(r1.stopState, 1, arrCtx));
		sim.closure(inter, out, true, true, cache, false);
		assertTrue(out.size() >= 2);

		// Short snapshot (snap != null && rs >= snap.length) at L544 & L928!
		atn.statesSnapshot = new ATNState[1];
		out.clear();
		sim.closure(inter, out, true, true, cache, false);
		assertTrue(out.size() >= 2);

		// 2. L807 (addDirectBusy with !reachesIntoOuterContext, context != EMPTY_LOCAL, sem != NONE)
		//    and L824/828/841 (walkRuleStopTransitions with treatEof, collectPredicates && depth > 0, sem != NONE,
		//    stateNumber < 0, precRuleIndex >= 0, stale summary epoch)
		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();
		EpsilonClosure ec = sim.epsilonClosure();
		ec.curConfigs = out;
		ec.curBusy = ec.retainedBusy();
		ec.curContextCache = cache;
		ec.simulator = sim;
		ec.curDirect = true;
		ec.inClose = true;
		ATNConfig localNoOuter = ATNConfig.create(r1.stopState, 1, PredictionContext.EMPTY_LOCAL);
		assertTrue(ec.addDirectBusy(localNoOuter)); // !reachesIntoOuterContext (L807)
		ATNConfig fullOuter = ATNConfig.create(r1.stopState, 1, PredictionContext.EMPTY_FULL);
		fullOuter.setOuterContextDepth(1);
		assertTrue(ec.addDirectBusy(fullOuter)); // context != EMPTY_LOCAL (L807)
		ATNConfig predOuter = ATNConfig.create(r1.stopState, 1, PredictionContext.EMPTY_LOCAL,
			new SemanticContext.Predicate(0, 0, false));
		predOuter.setOuterContextDepth(1);
		assertTrue(ec.addDirectBusy(predOuter)); // sem != NONE (L807)
		ec.inClose = false;
		ec.unbind();
		ec.simulator = sim;

		// L828/841: walkRuleStopTransitions with treatEof=true, collectPredicates=true & depth>0, sem!=NONE
		out.clear();
		ATNConfigSet rsSeeds = new ATNConfigSet();
		rsSeeds.add(ATNConfig.create(r1.stopState, 1, PredictionContext.EMPTY_LOCAL));
		rsSeeds.add(ATNConfig.create(r1.stopState, 2, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		sim.closure(rsSeeds, out, true, true, cache, true); // treatEof == true!
		out.clear();
		sim.closure(rsSeeds, out, false, true, cache, false); // collectPredicates == false!

		// L962 & L974: non-direct addConfig (curDirect == false) with template.getState() == state vs != state
		// and closeRuleStop on EMPTY_LOCAL with reachesIntoOuterContext == true!
		ExposedSim subSim = new ExposedSim(null, atn);
		ATNConfigSet subOut = new ATNConfigSet();
		ATNConfig outerLocal = ATNConfig.create(r1.stopState, 1, PredictionContext.EMPTY_LOCAL);
		outerLocal.setOuterContextDepth(1);
		ATNConfigSet subIn = new ATNConfigSet();
		subIn.add(outerLocal);
		subSim.closure(subIn, subOut, true, true, cache, false);
		assertEquals(1, subOut.size());

		// Additional EpsilonClosure branches:
		// L544 & L928: snap == null and rs >= snap.length on SingletonPredictionContext & ArrayPredictionContext rule-stop pops!
		ATNTestHelpers.AtnBuilder eb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState er0 = eb.rule(0), er1 = eb.rule(1);
		BasicState ef1 = eb.basic(0), ef2 = eb.basic(0);
		ATNTestHelpers.eps(er0, er1);
		ATNTestHelpers.atom(ef1, er0.stopState, 1);
		ATNTestHelpers.atom(ef2, er0.stopState, 2);
		ATN eAtn = eb.build();
		ATNDeserializationOptimizer.freezeAndFinalize(eAtn);
		ParserATNSimulator eSim = new ParserATNSimulator(null, eAtn);
		// Clear statesSnapshot so curStates == null -> fallback atn.getCachedState(rs) on both L544 and L928!
		ATNState[] savedSnap = (ATNState[]) ReflectTestSupport.getField(eAtn, "statesSnapshot");
		ReflectTestSupport.setField(eAtn, "statesSnapshot", null);
		PredictionContext spcPop = PredictionContext.EMPTY_LOCAL.getChild(ef1.stateNumber);
		PredictionContext apcPop = PredictionContext.join(spcPop, PredictionContext.EMPTY_LOCAL.getChild(ef2.stateNumber), cache);
		assertTrue(apcPop instanceof ArrayPredictionContext);
		ATNConfigSet popIn = new ATNConfigSet();
		popIn.add(ATNConfig.create(er1.stopState, 1, spcPop));
		popIn.add(ATNConfig.create(er1.stopState, 2, apcPop));
		ATNConfigSet popOut = new ATNConfigSet();
		eSim.closure(popIn, popOut, false, true, cache, false);
		assertTrue(popOut.size() >= 2);
		// Short snapshot (length 1 < ef1.stateNumber) -> hits rs < snap.length FALSE on L544 & L928!
		ReflectTestSupport.setField(eAtn, "statesSnapshot", new ATNState[] { savedSnap[0] });
		popOut.clear();
		eSim.closure(popIn, popOut, false, true, cache, false);
		assertTrue(popOut.size() >= 2);
		ReflectTestSupport.setField(eAtn, "statesSnapshot", savedSnap);

		// L824/828/841: walkRuleStopTransitions with p.stateNumber < 0, curSummary == null, and precRuleIndex >= 0!
		RuleStopState negStop = new RuleStopState();
		negStop.stateNumber = -1;
		negStop.ruleIndex = 1;
		negStop.addTransition(new EpsilonTransition(ef1));
		negStop.freezeOptimizedTransitions();
		ATNConfigSet negIn = new ATNConfigSet();
		negIn.add(ATNConfig.create(negStop, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet negOut = new ATNConfigSet();
		eSim.closure(negIn, negOut, false, true, cache, false); // p.stateNumber < 0 (L828!)
		assertTrue(negOut.size() >= 1);
		// curSummary == null -> L841 false!
		ATNStaticSummary savedSum = eAtn.staticSummary;
		eAtn.staticSummary = null;
		ATNConfigSet sumNullIn = new ATNConfigSet();
		sumNullIn.add(ATNConfig.create(er1.stopState, 1, PredictionContext.EMPTY_LOCAL));
		er1.stopState.addTransition(new EpsilonTransition(ef1));
		er1.stopState.freezeOptimizedTransitions();
		ATNConfigSet sumNullOut = new ATNConfigSet();
		eSim.closure(sumNullIn, sumNullOut, false, true, cache, false);
		assertTrue(sumNullOut.size() >= 1);
		eAtn.staticSummary = savedSum;
		// L962: closeRuleStop on EMPTY_LOCAL with reachesIntoOuterContext == false vs true (hasMoreContexts == true)
		// and L974: non-direct addConfig with template.getState() == state && template.getContext() != predictionContext!
		ExposedSim eSub = new ExposedSim(null, eAtn);
		ATNConfigSet subOut2 = new ATNConfigSet();
		ATNConfigSet subIn2 = new ATNConfigSet();
		subIn2.add(ATNConfig.create(ef1, 1, PredictionContext.EMPTY_FULL));
		subIn2.add(ATNConfig.create(er1.stopState, 2, PredictionContext.EMPTY_FULL));
		eSub.closure(subIn2, subOut2, false, true, cache, false);
		assertTrue(subOut2.size() >= 1);
	}

	private static final class ExposedSim extends ParserATNSimulator {
		int observed;
		ExposedSim(Parser parser, ATN atn) { super(parser, atn); }
		@Override protected DFAState getExistingTargetState(DFAState s, int t) {
			observed++;
			return super.getExistingTargetState(s, t);
		}
		int walk(DFA dfa, TokenStream input, SimulatorState state) { return execDFA(dfa, input, 0, state); }
		int walkAtn(DFA dfa, TokenStream input, SimulatorState state) { return execATN(dfa, input, 0, state); }
	}

	private static final class FreshReachSim extends ParserATNSimulator {
		private final ATNConfigSet shared;
		FreshReachSim(Parser parser, ATN atn, ATNConfigSet shared) {
			super(parser, atn);
			this.shared = shared;
		}
		@Override
		protected SimulatorState computeReachSet(DFA dfa, SimulatorState prev, int t, PredictionContextCache c) {
			return new SimulatorState(prev.outerContext, new DFAState(dfa, shared), prev.useContext, prev.remainingOuterContext);
		}
		int walkAtn(DFA dfa, TokenStream input, SimulatorState state) { return execATN(dfa, input, 0, state); }
	}

	private static final class CountingLexerSim extends LexerATNSimulator {
		int calls;
		CountingLexerSim(ATN atn) { super(atn); }
		@Override
		protected boolean closure(CharStream input, ATNConfig config, ATNConfigSet configs,
								  boolean accepted, boolean speculative, boolean treatEofAsEpsilon) {
			calls++;
			return super.closure(input, config, configs, accepted, speculative, treatEofAsEpsilon);
		}
	}
}
