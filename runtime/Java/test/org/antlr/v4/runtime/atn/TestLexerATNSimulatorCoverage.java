/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Branch-coverage tests for {@link LexerATNSimulator} static self-loop and
 * fast-skip discovery ({@code addStaticStartDFAState},
 * {@code computeStaticFastSkipLo}, {@code computeStaticAsciiSelfLoop},
 * {@code markAsciiTransitionSignature}, {@code computeStaticReachNoPred},
 * {@code staticClosureNoPred}) and {@link LexerPredEdgeTable} non-fast-DFA
 * start-state publication.
 */
public class TestLexerATNSimulatorCoverage {

	private static ATN newBaseLexerAtn(int ruleCount) {
		ATN atn = new ATN(ATNType.LEXER, ruleCount);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.ruleToStartState = new RuleStartState[ruleCount];
		atn.ruleToStopState = new RuleStopState[ruleCount];
		atn.ruleToTokenType = new int[ruleCount];
		atn.lexerActions = new LexerAction[0];
		return atn;
	}

	private static void wireRule(ATN atn, int idx, int tokenType, RuleStartState start, RuleStopState stop) {
		start.ruleIndex = idx;
		stop.ruleIndex = idx;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		atn.ruleToStartState[idx] = start;
		atn.ruleToStopState[idx] = stop;
		atn.ruleToTokenType[idx] = tokenType;
		atn.modeToStartState.get(0).addTransition(new EpsilonTransition(start));
	}

	private static void freezeAll(ATN atn) {
		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.clearDFA();
	}

	private static final class CustomNonEpsilonTransition extends Transition {
		private final int matchChar;

		CustomNonEpsilonTransition(ATNState target, int matchChar) {
			super(target);
			this.matchChar = matchChar;
		}

		@Override
		public int getSerializationType() {
			return 99;
		}

		@Override
		public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
			return symbol == matchChar;
		}
	}

	private static final class CustomEpsilonTransition extends Transition {
		CustomEpsilonTransition(ATNState target) {
			super(target);
		}

		@Override
		public int getSerializationType() {
			return 98;
		}

		@Override
		public boolean isEpsilon() {
			return true;
		}

		@Override
		public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
			return false;
		}
	}

	@Test
	public void testLexerPredEdgeTableNonFastDfaEligibleStaticStart() {
		// Covers LexerPredEdgeTable L312 (!suppressEdge && !sim.isFastDFAEligible()) and L317 (if (!suppressEdge))
		final ATN atn = newBaseLexerAtn(1);
		RuleStartState r0 = new RuleStartState();
		RuleStopState e0 = new RuleStopState();
		wireRule(atn, 0, 1, r0, e0);
		r0.addTransition(new AtomTransition(e0, 'a'));
		freezeAll(atn);

		Lexer lex = new Lexer(CharStreams.fromString("a")) {
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "NonFast.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		// Explicit opt-out makes sim.isFastDFAEligible() == false while mode 0 has no predicates (!suppressEdge)
		LexerATNSimulator nonFastSim = new LexerATNSimulator(lex, atn) {
			@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return null; }
		};
		lex.setInterpreter(nonFastSim);
		assertFalse(nonFastSim.isFastDFAEligible());

		// Invoke resolveFastStartState directly to exercise LexerPredEdgeTable L312 (!suppressEdge && !isFastDFAEligible) & L317 (!suppressEdge)
		DFAState s0 = nonFastSim.resolveFastStartState(lex.getInputStream(), Lexer.DEFAULT_MODE);
		assertNotNull(s0);
		assertTrue("Non-predicated static start state must be marked staticLexerStart even on non-fast sim",
			s0.isStaticLexerStart());
		assertEquals(1, nonFastSim.match(lex.getInputStream(), Lexer.DEFAULT_MODE));
	}

	@Test
	public void testAddStaticStartDFAStateAndFastSkipLoEdgeBranches() {
		// 1. addStaticStartDFAState: assert !configs.hasSemanticContext(), existing hit, existing miss, accept start, empty start
		ATN atn1 = newBaseLexerAtn(1);
		RuleStartState r0 = new RuleStartState();
		RuleStopState e0 = new RuleStopState();
		wireRule(atn1, 0, 1, r0, e0);
		r0.addTransition(new AtomTransition(e0, 'a'));
		freezeAll(atn1);

		LexerATNSimulator sim1 = new LexerATNSimulator(atn1);
		if (LexerATNSimulator.class.desiredAssertionStatus()) {
			OrderedATNConfigSet predConfigs = new OrderedATNConfigSet();
			predConfigs.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
			try {
				sim1.addStaticStartDFAState(predConfigs);
				fail("Expected AssertionError for configs.hasSemanticContext()");
			}
			catch (AssertionError expected) {
			}
		}

		// Empty configs -> computeStaticAsciiSelfLoop(nConfigs == 0) & computeStaticFastSkipLo(src.isEmpty())
		OrderedATNConfigSet empty = new OrderedATNConfigSet();
		DFAState emptyState = sim1.addStaticStartDFAState(empty);
		assertNotNull(emptyState);
		// Second call with identical configs hits !dfa.states.isEmpty() && existing != null (L1091, L1094)
		assertSame(emptyState, sim1.addStaticStartDFAState(new OrderedATNConfigSet()));

		// Non-empty accept start configs when !dfa.states.isEmpty() hits existing == null (L1094) & ds0.isAcceptState() (L1127)
		OrderedATNConfigSet acceptCfg = new OrderedATNConfigSet();
		acceptCfg.add(ATNConfig.create(e0, 1, PredictionContext.EMPTY_FULL));
		DFAState acceptState = sim1.addStaticStartDFAState(acceptCfg);
		assertTrue(acceptState.isAcceptState());

		// Config with explicit semantic context cleared -> c.getSemanticContext() != SemanticContext.NONE (L1132 & L1228)
		OrderedATNConfigSet clearedSem = new OrderedATNConfigSet();
		clearedSem.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		clearedSem.clearExplicitSemanticContext();
		assertNotNull(sim1.addStaticStartDFAState(clearedSem));

		// Config with non-position-dependent exec (LexerSkipAction -> fixOffsetBeforeMatch == exec) vs position-dependent (LexerCustomAction -> != exec) (L1137 & L1236)
		OrderedATNConfigSet nonPosExec = new OrderedATNConfigSet();
		nonPosExec.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL, SemanticContext.NONE,
			new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE })));
		assertNotNull(sim1.addStaticStartDFAState(nonPosExec));

		OrderedATNConfigSet posExec = new OrderedATNConfigSet();
		posExec.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL, SemanticContext.NONE,
			new LexerActionExecutor(new LexerAction[] { new LexerCustomAction(0, 0) })));
		assertNotNull(sim1.addStaticStartDFAState(posExec));

		// 2. computeStaticFastSkipLo probe branches:
		// 2a. ' ' leads to PredicateTransition (!computeStaticReachNoPred L1148), '\t' matches 2-char rule (winner == null L1152/L1159),
		//     '\f' matches [\fA]+ -> skip (proven[1] != 0L L1170)
		ATN atn2 = newBaseLexerAtn(3);
		RuleStartState p0 = new RuleStartState(); RuleStopState pe0 = new RuleStopState();
		BasicState pMid = new BasicState(); pMid.ruleIndex = 0; atn2.addState(pMid);
		wireRule(atn2, 0, 1, p0, pe0);
		p0.addTransition(new AtomTransition(pMid, ' '));
		pMid.addTransition(new PredicateTransition(pe0, 0, 0, false));

		RuleStartState p1 = new RuleStartState(); RuleStopState pe1 = new RuleStopState();
		BasicState tMid = new BasicState(); tMid.ruleIndex = 1; atn2.addState(tMid);
		wireRule(atn2, 1, 2, p1, pe1);
		p1.addTransition(new AtomTransition(tMid, '\t'));
		tMid.addTransition(new AtomTransition(pe1, 'x'));

		RuleStartState p2 = new RuleStartState(); RuleStopState pe2 = new RuleStopState();
		BasicState fLoop = new BasicState(); fLoop.ruleIndex = 2; atn2.addState(fLoop);
		wireRule(atn2, 2, 3, p2, pe2);
		IntervalSet faSet = IntervalSet.of('\f'); faSet.add('A');
		p2.addTransition(new SetTransition(fLoop, faSet));
		fLoop.addTransition(new SetTransition(fLoop, faSet));
		fLoop.addTransition(new ActionTransition(pe2, 2, 0, false));
		atn2.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn2);

		LexerATNSimulator sim2 = new LexerATNSimulator(atn2);
		OrderedATNConfigSet s2 = new OrderedATNConfigSet();
		s2.add(ATNConfig.create(p0, 1, PredictionContext.EMPTY_FULL));
		s2.add(ATNConfig.create(p1, 2, PredictionContext.EMPTY_FULL));
		s2.add(ATNConfig.create(p2, 3, PredictionContext.EMPTY_FULL));
		sim2.addStaticStartDFAState(s2);
		assertEquals(0L, atn2.modeToDFA[0].getFastSkipLo());

		// 2b. ' ' '\t'* -> skip: proven = {1L << '\t', 0L}, sealed, proven[1]==0, ((skipLo >>> ' ') & 1L) == 0L (L1174)!
		ATN atn3 = newBaseLexerAtn(1);
		RuleStartState q0 = new RuleStartState(); RuleStopState qe0 = new RuleStopState();
		BasicState qLoop = new BasicState(); qLoop.ruleIndex = 0; atn3.addState(qLoop);
		wireRule(atn3, 0, 1, q0, qe0);
		q0.addTransition(new AtomTransition(qLoop, ' '));
		qLoop.addTransition(new AtomTransition(qLoop, '\t'));
		qLoop.addTransition(new ActionTransition(qe0, 0, 0, false));
		atn3.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn3);

		LexerATNSimulator sim3 = new LexerATNSimulator(atn3);
		OrderedATNConfigSet s3 = new OrderedATNConfigSet();
		s3.add(ATNConfig.create(q0, 1, PredictionContext.EMPTY_FULL));
		sim3.addStaticStartDFAState(s3);
		assertEquals(0L, atn3.modeToDFA[0].getFastSkipLo());

		// 2c. [ \t\f]+ -> skip: 3 chars exercises verify == null (2nd bit) and verify != null -> verify.clear() (3rd bit) (L1185)!
		ATN atn4 = newBaseLexerAtn(1);
		RuleStartState w0 = new RuleStartState(); RuleStopState we0 = new RuleStopState();
		BasicState wLoop = new BasicState(); wLoop.ruleIndex = 0; atn4.addState(wLoop);
		wireRule(atn4, 0, 1, w0, we0);
		IntervalSet threeWs = IntervalSet.of(' '); threeWs.add('\t'); threeWs.add('\f');
		w0.addTransition(new SetTransition(wLoop, threeWs));
		wLoop.addTransition(new SetTransition(wLoop, threeWs));
		wLoop.addTransition(new ActionTransition(we0, 0, 0, false));
		atn4.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn4);

		LexerATNSimulator sim4 = new LexerATNSimulator(atn4);
		OrderedATNConfigSet s4 = new OrderedATNConfigSet();
		s4.add(ATNConfig.create(w0, 1, PredictionContext.EMPTY_FULL));
		sim4.addStaticStartDFAState(s4);
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\f'), atn4.modeToDFA[0].getFastSkipLo());

		// 2d. Verify loop failure on !verify.equals(reach) (L1191, L1196): rule 0 = ' ' [ \t]* -> skip, rule 1 = '\t' 'x'
		ATN atn5 = newBaseLexerAtn(2);
		RuleStartState v0 = new RuleStartState(); RuleStopState ve0 = new RuleStopState();
		BasicState vLoop = new BasicState(); vLoop.ruleIndex = 0; atn5.addState(vLoop);
		wireRule(atn5, 0, 1, v0, ve0);
		IntervalSet spTab = IntervalSet.of(' '); spTab.add('\t');
		v0.addTransition(new AtomTransition(vLoop, ' '));
		vLoop.addTransition(new SetTransition(vLoop, spTab));
		vLoop.addTransition(new ActionTransition(ve0, 0, 0, false));

		RuleStartState v1 = new RuleStartState(); RuleStopState ve1 = new RuleStopState();
		BasicState vMid = new BasicState(); vMid.ruleIndex = 1; atn5.addState(vMid);
		wireRule(atn5, 1, 2, v1, ve1);
		v1.addTransition(new AtomTransition(vMid, '\t'));
		vMid.addTransition(new AtomTransition(ve1, 'x'));
		atn5.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn5);

		LexerATNSimulator sim5 = new LexerATNSimulator(atn5);
		OrderedATNConfigSet s5 = new OrderedATNConfigSet();
		s5.add(ATNConfig.create(v0, 1, PredictionContext.EMPTY_FULL));
		s5.add(ATNConfig.create(v1, 2, PredictionContext.EMPTY_FULL));
		sim5.addStaticStartDFAState(s5);
		assertEquals(0L, atn5.modeToDFA[0].getFastSkipLo());

		// 2e. Verify loop failure on !computeStaticReachNoPred(src, bit, verify) (L1191): rule 0 = ' ' [ \t]* -> skip, rule 1 = '\t' {pred}?
		ATN atn6 = newBaseLexerAtn(2);
		RuleStartState u0 = new RuleStartState(); RuleStopState ue0 = new RuleStopState();
		BasicState uLoop = new BasicState(); uLoop.ruleIndex = 0; atn6.addState(uLoop);
		wireRule(atn6, 0, 1, u0, ue0);
		u0.addTransition(new AtomTransition(uLoop, ' '));
		uLoop.addTransition(new SetTransition(uLoop, spTab));
		uLoop.addTransition(new ActionTransition(ue0, 0, 0, false));

		RuleStartState u1 = new RuleStartState(); RuleStopState ue1 = new RuleStopState();
		BasicState uPred = new BasicState(); uPred.ruleIndex = 1; atn6.addState(uPred);
		wireRule(atn6, 1, 2, u1, ue1);
		u1.addTransition(new AtomTransition(uPred, '\t'));
		uPred.addTransition(new PredicateTransition(ue1, 1, 0, false));
		atn6.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn6);

		LexerATNSimulator sim6 = new LexerATNSimulator(atn6);
		OrderedATNConfigSet s6 = new OrderedATNConfigSet();
		s6.add(ATNConfig.create(u0, 1, PredictionContext.EMPTY_FULL));
		s6.add(ATNConfig.create(u1, 2, PredictionContext.EMPTY_FULL));
		sim6.addStaticStartDFAState(s6);
		assertEquals(0L, atn6.modeToDFA[0].getFastSkipLo());

		// 2f. Single-char ' '+ -> skip (verify == null before '\n' check & verify.isEmpty()),
		//     '\n' predicate/non-self/divergence rejections, and [ \t\r\n]+ -> skip certification
		ATN atn7 = newBaseLexerAtn(1);
		RuleStartState sp0 = new RuleStartState(); RuleStopState spe0 = new RuleStopState();
		BasicState spLoop = new BasicState(); spLoop.ruleIndex = 0; atn7.addState(spLoop);
		wireRule(atn7, 0, 1, sp0, spe0);
		sp0.addTransition(new AtomTransition(spLoop, ' '));
		spLoop.addTransition(new AtomTransition(spLoop, ' '));
		spLoop.addTransition(new ActionTransition(spe0, 0, 0, false));
		atn7.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn7);
		LexerATNSimulator sim7 = new LexerATNSimulator(atn7);
		OrderedATNConfigSet s7 = new OrderedATNConfigSet();
		s7.add(ATNConfig.create(sp0, 1, PredictionContext.EMPTY_FULL));
		sim7.addStaticStartDFAState(s7);
		assertEquals(1L << ' ', atn7.modeToDFA[0].getFastSkipLo());
		assertEquals(1L << ' ', atn7.modeToDFA[0].getFastSkipLoWithLf());

		ATN atn8 = newBaseLexerAtn(1);
		RuleStartState np0 = new RuleStartState(); RuleStopState npe0 = new RuleStopState();
		BasicState npLoop = new BasicState(); npLoop.ruleIndex = 0; atn8.addState(npLoop);
		BasicState npPred = new BasicState(); npPred.ruleIndex = 0; atn8.addState(npPred);
		wireRule(atn8, 0, 1, np0, npe0);
		np0.addTransition(new AtomTransition(npLoop, ' '));
		npLoop.addTransition(new AtomTransition(npLoop, ' '));
		npLoop.addTransition(new AtomTransition(npPred, '\n'));
		npPred.addTransition(new PredicateTransition(npLoop, 0, 0, false));
		npLoop.addTransition(new ActionTransition(npe0, 0, 0, false));
		atn8.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn8);
		LexerATNSimulator sim8 = new LexerATNSimulator(atn8);
		OrderedATNConfigSet s8 = new OrderedATNConfigSet();
		s8.add(ATNConfig.create(np0, 1, PredictionContext.EMPTY_FULL));
		sim8.addStaticStartDFAState(s8);
		assertEquals(0L, atn8.modeToDFA[0].getFastSkipLo());

		ATN atn9 = newBaseLexerAtn(2);
		RuleStartState nr0 = new RuleStartState(); RuleStopState nre0 = new RuleStopState();
		BasicState nrLoop = new BasicState(); nrLoop.ruleIndex = 0; atn9.addState(nrLoop);
		wireRule(atn9, 0, 1, nr0, nre0);
		nr0.addTransition(new AtomTransition(nrLoop, ' '));
		nrLoop.addTransition(new AtomTransition(nrLoop, ' '));
		nrLoop.addTransition(new ActionTransition(nre0, 0, 0, false));
		RuleStartState nr1 = new RuleStartState(); RuleStopState nre1 = new RuleStopState();
		BasicState nr1Loop = new BasicState(); nr1Loop.ruleIndex = 1; atn9.addState(nr1Loop);
		wireRule(atn9, 1, 2, nr1, nre1);
		nr1.addTransition(new AtomTransition(nr1Loop, ' '));
		nr1Loop.addTransition(new AtomTransition(nr1Loop, ' '));
		nr1Loop.addTransition(new AtomTransition(nre1, '\n'));
		atn9.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn9);
		LexerATNSimulator sim9 = new LexerATNSimulator(atn9);
		OrderedATNConfigSet s9 = new OrderedATNConfigSet();
		s9.add(ATNConfig.create(nr0, 1, PredictionContext.EMPTY_FULL));
		s9.add(ATNConfig.create(nr1, 2, PredictionContext.EMPTY_FULL));
		sim9.addStaticStartDFAState(s9);
		assertEquals(0L, atn9.modeToDFA[0].getFastSkipLo());

		ATN atn10 = newBaseLexerAtn(2);
		RuleStartState ps0 = new RuleStartState(); RuleStopState pse0 = new RuleStopState();
		BasicState psLoop = new BasicState(); psLoop.ruleIndex = 0; atn10.addState(psLoop);
		wireRule(atn10, 0, 1, ps0, pse0);
		IntervalSet spLf = IntervalSet.of(' '); spLf.add('\n');
		ps0.addTransition(new AtomTransition(psLoop, ' '));
		psLoop.addTransition(new SetTransition(psLoop, spLf));
		psLoop.addTransition(new ActionTransition(pse0, 0, 0, false));
		RuleStartState ps1 = new RuleStartState(); RuleStopState pse1 = new RuleStopState();
		BasicState ps1Pred = new BasicState(); ps1Pred.ruleIndex = 1; atn10.addState(ps1Pred);
		wireRule(atn10, 1, 2, ps1, pse1);
		ps1.addTransition(new AtomTransition(ps1Pred, '\n'));
		ps1Pred.addTransition(new PredicateTransition(pse1, 1, 0, false));
		atn10.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn10);
		LexerATNSimulator sim10 = new LexerATNSimulator(atn10);
		OrderedATNConfigSet s10 = new OrderedATNConfigSet();
		s10.add(ATNConfig.create(ps0, 1, PredictionContext.EMPTY_FULL));
		s10.add(ATNConfig.create(ps1, 2, PredictionContext.EMPTY_FULL));
		sim10.addStaticStartDFAState(s10);
		assertEquals(0L, atn10.modeToDFA[0].getFastSkipLo());

		ATN atn11 = newBaseLexerAtn(2);
		RuleStartState dv0 = new RuleStartState(); RuleStopState dve0 = new RuleStopState();
		BasicState dvLoop = new BasicState(); dvLoop.ruleIndex = 0; atn11.addState(dvLoop);
		wireRule(atn11, 0, 1, dv0, dve0);
		dv0.addTransition(new AtomTransition(dvLoop, ' '));
		dvLoop.addTransition(new SetTransition(dvLoop, spLf));
		dvLoop.addTransition(new ActionTransition(dve0, 0, 0, false));
		RuleStartState dv1 = new RuleStartState(); RuleStopState dve1 = new RuleStopState();
		wireRule(atn11, 1, 2, dv1, dve1);
		dv1.addTransition(new AtomTransition(dve1, '\n'));
		atn11.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn11);
		LexerATNSimulator sim11 = new LexerATNSimulator(atn11);
		OrderedATNConfigSet s11 = new OrderedATNConfigSet();
		s11.add(ATNConfig.create(dv0, 1, PredictionContext.EMPTY_FULL));
		s11.add(ATNConfig.create(dv1, 2, PredictionContext.EMPTY_FULL));
		sim11.addStaticStartDFAState(s11);
		assertEquals(0L, atn11.modeToDFA[0].getFastSkipLo());

		ATN atn12 = newBaseLexerAtn(1);
		RuleStartState crlf0 = new RuleStartState(); RuleStopState crlfe0 = new RuleStopState();
		BasicState crlfLoop = new BasicState(); crlfLoop.ruleIndex = 0; atn12.addState(crlfLoop);
		wireRule(atn12, 0, 1, crlf0, crlfe0);
		IntervalSet crlfWs = IntervalSet.of(' '); crlfWs.add('\t'); crlfWs.add('\r'); crlfWs.add('\n');
		crlf0.addTransition(new SetTransition(crlfLoop, crlfWs));
		crlfLoop.addTransition(new SetTransition(crlfLoop, crlfWs));
		crlfLoop.addTransition(new ActionTransition(crlfe0, 0, 0, false));
		atn12.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn12);
		LexerATNSimulator sim12 = new LexerATNSimulator(atn12);
		OrderedATNConfigSet s12 = new OrderedATNConfigSet();
		s12.add(ATNConfig.create(crlf0, 1, PredictionContext.EMPTY_FULL));
		sim12.addStaticStartDFAState(s12);
		assertEquals((1L << ' ') | (1L << '\t'), atn12.modeToDFA[0].getFastSkipLo());
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\n'), atn12.modeToDFA[0].getFastSkipLoWithLf());
	}

	@Test
	public void testComputeStaticAsciiSelfLoopAndTransitionSignatureBranches() {
		// 1. > 64 non-epsilon transitions bailout (L1246)
		ATN fanoutAtn = newBaseLexerAtn(1);
		RuleStartState fStart = new RuleStartState(); RuleStopState fStop = new RuleStopState();
		wireRule(fanoutAtn, 0, 1, fStart, fStop);
		for (int c = 0; c < 65; c++) {
			fStart.addTransition(new AtomTransition(fStop, c));
		}
		freezeAll(fanoutAtn);
		LexerATNSimulator fanSim = new LexerATNSimulator(fanoutAtn);
		OrderedATNConfigSet fanSet = new OrderedATNConfigSet();
		fanSet.add(ATNConfig.create(fStart, 1, PredictionContext.EMPTY_FULL));
		DFAState fanDfa = fanSim.addDFAState(fanSet);
		assertFalse(fanDfa.isAsciiSelfComplete());

		// 2. Pure-leaf self-loop (L1256 true), pure-leaf acyclic (!anyLoopCandidate L1265), and nConfigs > 8 with pureLeaf (L1251)
		ATN leafAtn = newBaseLexerAtn(1);
		RuleStartState lStart = new RuleStartState(); RuleStopState lStop = new RuleStopState();
		BasicState leafSelf = new BasicState(); leafSelf.ruleIndex = 0; leafAtn.addState(leafSelf);
		BasicState leafNext = new BasicState(); leafNext.ruleIndex = 0; leafAtn.addState(leafNext);
		wireRule(leafAtn, 0, 1, lStart, lStop);
		leafSelf.addTransition(new AtomTransition(leafSelf, 'a')); // pureLeaf == true, target == leafSelf!
		leafNext.addTransition(new AtomTransition(lStop, 'b'));    // pureLeaf == true, target != leafNext!
		lStart.addTransition(new AtomTransition(leafNext, 'c'));   // pureLeaf == true -> target leafNext not in src!
		freezeAll(leafAtn);
		assertTrue(leafSelf.pureLeaf);
		assertTrue(leafNext.pureLeaf);
		LexerATNSimulator leafSim = new LexerATNSimulator(leafAtn);

		OrderedATNConfigSet selfLeafCfg = new OrderedATNConfigSet();
		selfLeafCfg.add(ATNConfig.create(leafSelf, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(leafSim.addDFAState(selfLeafCfg));

		OrderedATNConfigSet acyclicLeafCfg = new OrderedATNConfigSet();
		acyclicLeafCfg.add(ATNConfig.create(lStart, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(leafSim.addDFAState(acyclicLeafCfg));

		OrderedATNConfigSet manyConfigs = new OrderedATNConfigSet();
		for (int alt = 1; alt <= 9; alt++) {
			manyConfigs.add(ATNConfig.create(lStart, alt, PredictionContext.EMPTY_FULL));
		}
		assertNotNull(leafSim.addDFAState(manyConfigs));

		// 3. Accept state with EOF transition unseals sealedCandidate (L1286)
		ATN eofAtn = newBaseLexerAtn(1);
		RuleStartState es = new RuleStartState(); RuleStopState ee = new RuleStopState();
		BasicState eLoop = new BasicState(); eLoop.ruleIndex = 0; eofAtn.addState(eLoop);
		wireRule(eofAtn, 0, 1, es, ee);
		eLoop.addTransition(new AtomTransition(eLoop, 'a'));
		eLoop.addTransition(new AtomTransition(ee, IntStream.EOF));
		eLoop.addTransition(new EpsilonTransition(ee));
		freezeAll(eofAtn);
		LexerATNSimulator eofSim = new LexerATNSimulator(eofAtn);
		OrderedATNConfigSet eofCfg = new OrderedATNConfigSet();
		eofCfg.add(ATNConfig.create(eLoop, 1, PredictionContext.EMPTY_FULL));
		eofCfg.add(ATNConfig.create(ee, 1, PredictionContext.EMPTY_FULL));
		DFAState eofDfa = eofSim.addDFAState(eofCfg);
		assertFalse("Accept state with EOF outgoing transition must not be sealed", eofDfa.isAsciiSelfComplete());

		// 4. markAsciiTransitionSignature: RANGE(from < 0), SET(empty, a<0 & b>127, a>127), NOT_SET(empty, a<0 & b>127, a>127), WILDCARD, and custom default transition (L1358-1439)
		ATN sigAtn = newBaseLexerAtn(1);
		RuleStartState ss = new RuleStartState(); RuleStopState se = new RuleStopState();
		BasicState sigState = new BasicState(); sigState.ruleIndex = 0; sigAtn.addState(sigState);
		wireRule(sigAtn, 0, 1, ss, se);

		sigState.addTransition(new RangeTransition(sigState, -1, 200)); // rt.from < 0, rt.to > 127

		sigState.addTransition(new SetTransition(sigState, new IntervalSet())); // SET empty -> isNil() true
		IntervalSet setSpan = IntervalSet.of(-1, 200);
		setSpan.add(300, 310);
		sigState.addTransition(new SetTransition(sigState, setSpan)); // SET iv.a < 0, iv.b > 127, and iv.a > 127

		sigState.addTransition(new NotSetTransition(sigState, new IntervalSet())); // NOT_SET empty -> isNil() true
		IntervalSet notSetSpan = IntervalSet.of(-1, 200);
		notSetSpan.add(300, 310);
		sigState.addTransition(new NotSetTransition(sigState, notSetSpan)); // NOT_SET iv.a < 0, iv.b > 127, and iv.a > 127

		sigState.addTransition(new WildcardTransition(sigState));
		sigState.addTransition(new CustomNonEpsilonTransition(sigState, 'x')); // default: matches 'x', not others

		// Intentionally do NOT freeze sigState to also exercise unfrozen branches (L1469, L1471) in computeStaticReachNoPred!
		sigAtn.clearDFA();
		LexerATNSimulator sigSim = new LexerATNSimulator(sigAtn);
		OrderedATNConfigSet sigCfg = new OrderedATNConfigSet();
		sigCfg.add(ATNConfig.create(sigState, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sigSim.addDFAState(sigCfg));
	}

	@Test
	public void testStaticClosureNoPredAllControlFlowBranches() {
		// Exercises:
		//  - computeStaticReachNoPred singleNonEpsilonTransition returning res < 0 (L1459)
		//  - staticClosureNoPred depth > CLOSURE_BUSY_DEPTH (L1501)
		//  - RULE_STOP with ArrayPredictionContext containing EMPTY_FULL_STATE_KEY + returnState (L1511, L1517)
		//  - RULE_STOP returning sub < 0 (L1523) and sub == 0 vs sub == 1 (L1526, L1528)
		//  - non-greedy guard (!currentAltReachedAcceptState || !hasPassedThroughNonGreedyDecision) (L1532)
		//  - switch default on custom epsilon transition (L1545)
		//  - RuleTransition with optimize_tail_calls=true/false, optimizedTailCall=true, context.hasEmpty()=true/false (L1551)
		//  - ActionTransition with context.hasEmpty()=true vs false (L1560)
		//  - recursive sub < 0 propagation (L1576)
		ATN atn = newBaseLexerAtn(3);

		// Rule 0: main rule; Rule 1: fragment rule; Rule 2: tail-call fragment
		RuleStartState r0 = new RuleStartState(); RuleStopState e0 = new RuleStopState();
		RuleStartState r1 = new RuleStartState(); RuleStopState e1 = new RuleStopState();
		RuleStartState r2 = new RuleStartState(); RuleStopState e2 = new RuleStopState();
		wireRule(atn, 0, 1, r0, e0);
		wireRule(atn, 1, 2, r1, e1);
		wireRule(atn, 2, 3, r2, e2);

		// 1. Epsilon self-loop -> depth > CLOSURE_BUSY_DEPTH (L1501) + singleNonEpsilonTransition res < 0 (L1459)
		BasicState epsCycle = new BasicState(); epsCycle.ruleIndex = 0; atn.addState(epsCycle);
		BasicState toEpsCycle = new BasicState(); toEpsCycle.ruleIndex = 0; atn.addState(toEpsCycle);
		toEpsCycle.addTransition(new AtomTransition(epsCycle, 'a'));
		epsCycle.addTransition(new EpsilonTransition(epsCycle)); // infinite epsilon cycle -> returns -1

		// 2. Fragment call chain covering RuleTransition (tail call + non-tail call), ActionTransition (in fragment & top-level),
		//    custom epsilon default, and RULE_STOP return states (accept, non-accept, and predicate abort)
		BasicState followAccept = new BasicState(); followAccept.ruleIndex = 0; atn.addState(followAccept);
		BasicState followNonAccept = new BasicState(); followNonAccept.ruleIndex = 0; atn.addState(followNonAccept);
		BasicState followPred = new BasicState(); followPred.ruleIndex = 0; atn.addState(followPred);
		followAccept.addTransition(new EpsilonTransition(e0));
		followNonAccept.addTransition(new AtomTransition(e0, 'z'));
		followPred.addTransition(new PredicateTransition(e0, 0, 0, false));

		// Fragment r2: action -> tail-call? -> e2
		BasicState fragAct = new BasicState(); fragAct.ruleIndex = 2; atn.addState(fragAct);
		r2.addTransition(new ActionTransition(fragAct, 2, 0, false));
		fragAct.addTransition(new CustomEpsilonTransition(e2)); // custom epsilon -> switch default (L1545)
		fragAct.addTransition(new EpsilonTransition(e2));

		// Fragment r1: optimizedTailCall RuleTransition to r2
		RuleTransition tailRt = new RuleTransition(r2, 2, 0, e1);
		tailRt.optimizedTailCall = true;
		r1.addTransition(tailRt);

		// State calling r1 from top-level (context.hasEmpty() == true) and from nested (context.hasEmpty() == false)
		BasicState caller = new BasicState(); caller.ruleIndex = 0; atn.addState(caller);
		BasicState afterCall = new BasicState(); afterCall.ruleIndex = 0; atn.addState(afterCall);
		caller.addTransition(new AtomTransition(afterCall, 'a'));
		RuleTransition topRt = new RuleTransition(r1, 1, 0, followAccept);
		topRt.optimizedTailCall = true;
		afterCall.addTransition(topRt);

		// Non-greedy decision state reaching both accept (e0) and a non-epsilon state (ngBody) on the same alt (L1532)
		BasicBlockStartState ngDecision = new BasicBlockStartState();
		ngDecision.ruleIndex = 0;
		ngDecision.nonGreedy = true;
		atn.addState(ngDecision);
		BasicState ngBody = new BasicState(); ngBody.ruleIndex = 0; atn.addState(ngBody);
		ngBody.addTransition(new AtomTransition(ngBody, 'q'));
		ngDecision.addTransition(new EpsilonTransition(e0));     // sets currentAltReachedAcceptState = true
		ngDecision.addTransition(new EpsilonTransition(ngBody)); // non-epsilon state with currentAltReachedAcceptState == true && hasPassedThroughNonGreedyDecision() == true!

		BasicState ngEntry = new BasicState(); ngEntry.ruleIndex = 0; atn.addState(ngEntry);
		ngEntry.addTransition(new AtomTransition(ngDecision, 'q'));

		// Direct transition to e1 with joined ArrayPredictionContext (EMPTY_FULL + followNonAccept / followPred)
		BasicState stopCaller = new BasicState(); stopCaller.ruleIndex = 0; atn.addState(stopCaller);
		stopCaller.addTransition(new AtomTransition(e1, 'a'));

		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		freezeAll(atn);
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// Case A: singleNonEpsilonTransition -> epsilon cycle -> depth > CLOSURE_BUSY_DEPTH -> res < 0 (L1459, L1501, L1576)
		OrderedATNConfigSet cycCfg = new OrderedATNConfigSet();
		cycCfg.add(ATNConfig.create(toEpsCycle, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sim.addDFAState(cycCfg));

		// Case B: RuleTransition with optimize_tail_calls=true and false, top-level (hasEmpty) and nested (!hasEmpty), ActionTransition in fragment (!hasEmpty), custom epsilon default
		OrderedATNConfigSet callCfg = new OrderedATNConfigSet();
		callCfg.add(ATNConfig.create(caller, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sim.addDFAState(callCfg));

		sim.optimize_tail_calls = false;
		try {
			atn.clearDFA();
			OrderedATNConfigSet callCfgNoTail = new OrderedATNConfigSet();
			callCfgNoTail.add(ATNConfig.create(caller, 1, PredictionContext.EMPTY_FULL));
			assertNotNull(sim.addDFAState(callCfgNoTail));
		}
		finally {
			sim.optimize_tail_calls = true;
		}

		// Case C: RULE_STOP with ArrayPredictionContext containing EMPTY_FULL_STATE_KEY + followNonAccept (sub == 0) AND followPred (sub < 0)
		PredictionContext joinNonAccept = PredictionContext.join(
			PredictionContext.EMPTY_FULL,
			PredictionContext.EMPTY_FULL.getChild(followNonAccept.stateNumber));
		OrderedATNConfigSet joinCfg1 = new OrderedATNConfigSet();
		joinCfg1.add(ATNConfig.create(stopCaller, 1, joinNonAccept));
		assertNotNull(sim.addDFAState(joinCfg1));

		PredictionContext joinPred = PredictionContext.join(
			PredictionContext.EMPTY_FULL,
			PredictionContext.EMPTY_FULL.getChild(followPred.stateNumber));
		OrderedATNConfigSet joinCfg2 = new OrderedATNConfigSet();
		joinCfg2.add(ATNConfig.create(stopCaller, 1, joinPred));
		assertNotNull(sim.addDFAState(joinCfg2));

		// Singleton non-empty context returning sub == 0 (L1528 false!)
		PredictionContext singleNonAccept = PredictionContext.EMPTY_FULL.getChild(followNonAccept.stateNumber);
		OrderedATNConfigSet singleCfg = new OrderedATNConfigSet();
		singleCfg.add(ATNConfig.create(stopCaller, 1, singleNonAccept));
		assertNotNull(sim.addDFAState(singleCfg));

		// Case D: Non-greedy decision reaching accept then visiting non-epsilon state with currentAltReachedAcceptState == true (L1532)
		OrderedATNConfigSet ngCfg = new OrderedATNConfigSet();
		ngCfg.add(ATNConfig.create(ngEntry, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sim.addDFAState(ngCfg));

		// Case E: computeStaticReachNoPred L1446 (same-alt config with hasPassedThroughNonGreedyDecision == true after earlier config reached accept)
		BasicState acceptOnQ = new BasicState(); acceptOnQ.ruleIndex = 0; atn.addState(acceptOnQ);
		acceptOnQ.addTransition(new AtomTransition(e0, 'q'));
		acceptOnQ.freezeOptimizedTransitions();
		OrderedATNConfigSet skipNgCfg = new OrderedATNConfigSet();
		skipNgCfg.add(ATNConfig.create(acceptOnQ, 1, PredictionContext.EMPTY_FULL)); // reaches RULE_STOP on 'q' -> sets skipAlt = 1!
		ATNConfig ngMarked = ATNConfig.create(ngBody, 1, PredictionContext.EMPTY_FULL).transform(ngDecision, true).transform(ngBody, true);
		assertTrue(ngMarked.hasPassedThroughNonGreedyDecision());
		skipNgCfg.add(ngMarked); // alt == 1 == skipAlt && hasPassedThroughNonGreedyDecision() == true -> continues at L1446!
		assertNotNull(sim.addDFAState(skipNgCfg));

		// Case F: RuleTransition with optimizedTailCall == false while optimize_tail_calls == true (L1549)
		BasicState nonTailCaller = new BasicState(); nonTailCaller.ruleIndex = 0; atn.addState(nonTailCaller);
		BasicState afterNonTail = new BasicState(); afterNonTail.ruleIndex = 0; atn.addState(afterNonTail);
		nonTailCaller.addTransition(new AtomTransition(afterNonTail, 'a'));
		RuleTransition nonTailRt = new RuleTransition(r2, 2, 0, followAccept); // optimizedTailCall defaults to false!
		afterNonTail.addTransition(nonTailRt);
		nonTailCaller.freezeOptimizedTransitions();
		afterNonTail.freezeOptimizedTransitions();
		OrderedATNConfigSet nonTailCfg = new OrderedATNConfigSet();
		nonTailCfg.add(ATNConfig.create(nonTailCaller, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sim.addDFAState(nonTailCfg));
	}
}
