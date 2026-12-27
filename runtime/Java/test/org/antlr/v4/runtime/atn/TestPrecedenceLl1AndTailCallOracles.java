/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserExecDfaAndFullContext.findFirstRuleInvokeState;
import static org.junit.Assert.*;

/**
 * Unit tests and differential oracles for {@link PrecedenceLL1Analyzer},
 * {@link StaticLL1Analyzer}, {@link ATNStaticSummary}, {@link ATN.Ll1Table},
 * {@link ATN.PrecedenceTable} COW sharing, and tail-call elision in
 * {@code buildFullContextInitial}.
 */
public class TestPrecedenceLl1AndTailCallOracles {

	private static final int TOK_ID = 1, TOK_PLUS = 2, TOK_STAR = 3, TOK_SEMI = 4;
	private static final int TOK_RPAREN = 5, TOK_COLON = 6, TOK_QMARK = 7;

	/** Minimal {@link Parser} without overriding {@code precpred} so {@code _defaultPrecedence()} stays active. */
	private static final class DefaultPrecParser extends Parser {
		private final ATN atn;

		DefaultPrecParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[] { "", "ID", "+", "*", ";", ")", ":", "?" }; }
		@Override public String[] getRuleNames() { return new String[] { "expr", "caller", "helper" }; }
		@Override public String getGrammarFileName() { return "Prec.g4"; }
		@Override public ATN getATN() { return atn; }

		void pushPrec(int p) { _precedenceStack.push(p); }
		void popPrec() { _precedenceStack.pop(); }

		void exerciseSetRecStop(boolean consumeFirst) {
			setContext(new ParserRuleContext());
			if (consumeFirst) {
				consume();
			}
			_setRecStop();
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return predIndex == 0;
		}
	}

	/** Builds {@code rule -> StarLoopEntry(prec=true) -> (enter | LoopEnd -> stop)} and returns {@code {rule, loop, enter, stop}}. */
	private static ATNState[] precLoopSkeleton(AtnBuilder b, int ruleIdx, boolean isPrecRule, int leadTok) {
		RuleStartState r = isPrecRule ? b.precRule(ruleIdx) : b.rule(ruleIdx);
		StarLoopEntryState loop = b.add(new StarLoopEntryState(), ruleIdx);
		loop.precedenceRuleDecision = true;
		b.atn.defineDecisionState(loop);
		LoopEndState end = b.add(new LoopEndState(), ruleIdx);
		BasicState enter = b.basic(ruleIdx);
		if (leadTok > 0) {
			atom(r, loop, leadTok);
		}
		else {
			eps(r, loop);
		}
		eps(loop, enter);
		eps(loop, end);
		eps(end, r.stopState);
		return new ATNState[] { r, loop, enter, r.stopState };
	}

	private static StarBlockStartState precStarBlock(AtnBuilder b, RuleStartState r, int leadTok) {
		StarLoopEntryState star = b.starLoop(r.ruleIndex);
		star.precedenceRuleDecision = true;
		StarBlockStartState sb = (StarBlockStartState) star.transition(0).target;
		b.atn.defineDecisionState(sb);
		if (leadTok > 0) {
			BasicState after = b.basic(r.ruleIndex);
			atom(r, after, leadTok);
			eps(after, star);
		}
		else eps(r, star);
		eps((LoopEndState) star.transition(1).target, r.stopState);
		return sb;
	}

	static void freezeState(ATNState s) {
		s.onlyHasEpsilonTransitions();
		s.freezeOptimizedTransitions();
	}

	static void freezeAll(ATN atn, boolean copyOpt) {
		for (ATNState st : atn.states) {
			if (st != null) {
				if (copyOpt) {
					for (int i = 0; i < st.getNumberOfTransitions(); i++) {
						st.addOptimizedTransition(st.transition(i));
					}
				}
				freezeState(st);
			}
		}
	}

	private static ATN seedPrec(ATN atn) {
		atn.ensureLl1Dense(atn.decisionToDFA.length);
		atn.ensureStaticLl1Seeded();
		return atn;
	}

	static void reparse(ParserInterpreter p) {
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
	}

	/** Left-recursive {@code expr : ID ({p>=2}? '+' expr | {p>=3}? '*' expr)*; caller : expr ';';}. */
	static ATN buildLeftRecursiveExprAtn(boolean actionBeforePrec, boolean outerFollowStar, boolean nonStructExit,
										 boolean tailAtEnter, boolean customPredInOp, boolean ruleAltInOp) {
		java.io.PrintStream origErr = muteErr();
		try {
			return buildLeftRecursiveExprAtnBody(actionBeforePrec, outerFollowStar, nonStructExit,
				tailAtEnter, customPredInOp, ruleAltInOp);
		}
		finally {
			System.setErr(origErr);
		}
	}

	private static ATN buildLeftRecursiveExprAtnBody(boolean actionBeforePrec, boolean outerFollowStar,
													 boolean nonStructExit, boolean tailAtEnter,
													 boolean customPredInOp, boolean ruleAltInOp) {
		AtnBuilder b = AtnBuilder.parser(8);
		RuleStartState r0 = b.precRule(0), r1 = b.rule(1), r2 = b.rule(2);
		BasicState r2Body = b.basic(2), r2End = b.basic(2);
		if (customPredInOp) {
			pred(r2, r2Body, 2, 0, false);
			atom(r2Body, r2End, TOK_QMARK);
		}
		else atom(r2, r2End, TOK_QMARK);
		eps(r2, r2.stopState);
		eps(r2End, r2.stopState);

		BasicState afterPrimary = b.basic(0);
		StarLoopEntryState loopEntry = b.add(new StarLoopEntryState(), 0);
		loopEntry.precedenceRuleDecision = true;
		b.atn.defineDecisionState(loopEntry);
		StarBlockStartState loopBody = b.add(new StarBlockStartState(), 0);
		StarLoopbackState loopBack = b.add(new StarLoopbackState(), 0);
		LoopEndState loopEnd = b.add(new LoopEndState(), 0);
		loopEnd.loopBackState = loopBack;
		loopEntry.loopBackState = loopBack;

		BasicBlockStartState opBlock = b.block(0);
		BasicState a1Pred = b.basic(0), a1Tok = b.basic(0), a1Fol = b.basic(0);
		BasicState a2Pred = b.basic(0), a2Tok = b.basic(0), a2Fol = b.basic(0);
		atom(r0, afterPrimary, TOK_ID);
		eps(afterPrimary, loopEntry);
		if (actionBeforePrec) {
			BasicState gate = b.basic(0);
			eps(loopEntry, gate);
			action(gate, loopBody, 0, 0, false);
		}
		else eps(loopEntry, loopBody);
		if (nonStructExit) {
			BasicState ex = b.basic(0);
			eps(loopEntry, ex);
			eps(ex, r0.stopState);
		}
		else {
			eps(loopEntry, loopEnd);
			eps(loopEnd, r0.stopState);
		}
		eps(loopBody, opBlock);
		eps(opBlock.endState, loopBack);
		eps(loopBack, loopEntry);

		precPred(opBlock, a1Pred, 2);
		if (tailAtEnter) call(a1Pred, r2, 0, a1Tok).optimizedTailCall = true;
		atom(a1Pred, a1Tok, TOK_PLUS);
		call(a1Tok, r0, 3, a1Fol);
		eps(a1Fol, opBlock.endState);
		precPred(opBlock, a2Pred, 3);
		atom(a2Pred, a2Tok, TOK_STAR);
		call(a2Tok, r0, 4, a2Fol);
		eps(a2Fol, opBlock.endState);
		if (ruleAltInOp) {
			BasicState a3After = b.basic(0), a4 = b.basic(0), a5 = b.basic(0);
			call(opBlock, r2, 0, a3After);
			atom(a3After, opBlock.endState, TOK_COLON);
			pred(opBlock, a4, 0, 0, false);
			atom(a4, opBlock.endState, TOK_RPAREN);
			atom(opBlock, a5, TOK_SEMI);
			eps(a5, opBlock.endState);
		}
		eps(r0.stopState, a1Fol);
		eps(r0.stopState, a2Fol);

		BasicState r1Fol = b.basic(1), r1After = b.basic(1);
		call(r1, r0, 0, r1Fol);
		atom(r1Fol, r1After, TOK_SEMI);
		if (outerFollowStar) atom(r1Fol, r1After, TOK_STAR);
		eps(r1After, r1.stopState);
		eps(r0.stopState, r1Fol);
		return b.build();
	}

	private static ATN buildActionAfterPrecAtn(boolean viaNullableCallee) {
		AtnBuilder b = AtnBuilder.parser(8);
		ATNState[] sk = precLoopSkeleton(b, 0, true, TOK_ID);
		RuleStartState r0 = (RuleStartState) sk[0], rAct = b.rule(1), rCaller = b.rule(2);
		action(rAct, rAct.stopState, 1, 0, false);
		BasicState mid = b.basic(0), afterAct = b.basic(0), afterP2 = b.basic(0);
		if (viaNullableCallee) call(sk[2], rAct, 0, afterAct);
		else {
			precPred(sk[2], mid, 5);
			action(mid, afterAct, 0, 0, false);
		}
		precPred(afterAct, afterP2, 2);
		atom(afterP2, sk[1], TOK_PLUS);
		BasicState callerFol = b.basic(2);
		call(rCaller, r0, 0, callerFol);
		atom(callerFol, rCaller.stopState, TOK_PLUS);
		eps(r0.stopState, callerFol);
		return b.build();
	}

	@Test
	public void precedenceLl1TheoremsCowTemplatesAndRuntimeFastPath() {
		ATN atn = buildLeftRecursiveExprAtn(false, false, false, false, false, false);
		atn.precedenceLL1 = null;
		atn.staticLl1Seeded = false;
		seedPrec(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		ATN.PrecedenceTable[] shared = summary.sharedPrecedenceTemplates();
		assertNotNull(shared);
		assertTrue(shared[0].sharedTemplate && shared[1].sharedTemplate);
		// Theorems 1A, 1B, 2A: {decision, prec, tok, expectedAlt}
		int[][] checks = {
			{ 0, 3, TOK_PLUS, 2 }, { 0, 0, TOK_SEMI, 2 }, { 0, 0, TOK_PLUS, 1 },
			{ 0, 2, TOK_PLUS, 1 }, { 0, 3, TOK_STAR, 1 }, { 0, 4, TOK_STAR, 2 },
			{ 1, 0, TOK_PLUS, 1 }, { 1, 3, TOK_PLUS, 0 }, { 1, 3, TOK_STAR, 2 }, { 1, 4, TOK_STAR, 0 }
		};
		for (int[] c : checks) assertEquals(c[3], summary.getStaticPrecedenceLl1Alt(c[0], c[1], c[2]));
		// 0xFE sentinel hidden from ConcurrentIntIntMapView & decode()
		assertEquals(0, ATN.Ll1Table.decode(ATN.LL1_CHECK_PRECEDENCE));
		assertEquals(ATN.LL1_CHECK_PRECEDENCE, atn.ll1Table.probe(0, TOK_PLUS));
		Map<Integer, Integer> view = new ConcurrentIntIntMapView(atn);
		assertNull(view.get((0 << 16) + TOK_PLUS));
		assertFalse(view.containsKey((0 << 16) + TOK_PLUS) || view.containsKey((1 << 16) + TOK_STAR));
		assertEquals(view.size(), view.keySet().size());
		assertEquals(view.size(), view.entrySet().size());
		// Copy-on-write sharing, isolation, no-op on populated slot, null staticSummary, invalidateClosureTables, dynamic merge, row grow
		assertSame(shared, atn.precedenceLL1);
		ATN.PrecedenceTable orig0 = atn.precedenceLL1[0], orig1 = atn.precedenceLL1[1];
		atn.cachePrecedenceAlt(1, 0, TOK_QMARK, 1);
		assertNotSame(shared, atn.precedenceLL1);
		assertNotSame(orig1, atn.precedenceLL1[1]);
		assertSame(orig0, atn.precedenceLL1[0]);
		assertFalse(atn.precedenceLL1[1].sharedTemplate);
		assertEquals(0, summary.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));

		ATN cowTwo = seedPrec(buildLeftRecursiveExprAtn(false, true, false, false, false, false));
		ATN.PrecedenceTable c0 = cowTwo.precedenceLL1[0];
		cowTwo.cachePrecedenceAlt(1, 0, TOK_QMARK, 1);
		assertSame(c0, cowTwo.precedenceLL1[0]);
		cowTwo.cachePrecedenceAlt(0, 3, TOK_STAR, 1);
		assertNotSame(c0, cowTwo.precedenceLL1[0]);
		assertEquals(1, cowTwo.cachedPrecedenceAlt(0, 3, TOK_STAR));

		atn.clearDFA();
		assertSame(shared, atn.precedenceLL1);
		atn.cachePrecedenceAlt(0, 0, TOK_PLUS, 1);
		assertSame(shared, atn.precedenceLL1);
		atn.staticSummary = null;
		atn.cachePrecedenceAlt(1, 0, TOK_COLON, 2);
		assertEquals(2, atn.cachedPrecedenceAlt(1, 0, TOK_COLON));
		atn.invalidateClosureTables();
		assertNull(atn.precedenceLL1);
		atn.ensureLl1Dense(atn.decisionToDFA.length);
		atn.cachePrecedenceAlt(1, 0, TOK_QMARK, 2);
		atn.ensureStaticLl1Seeded();
		assertEquals(2, atn.cachedPrecedenceAlt(1, 0, TOK_QMARK));
		assertEquals(1, atn.cachedPrecedenceAlt(1, 0, TOK_PLUS));
		atn.cachePrecedenceAlt(1, 20, TOK_QMARK, 1);
		assertEquals(1, atn.cachedPrecedenceAlt(1, 20, TOK_QMARK));
		atn.cachePrecedenceAlt(-1, 0, TOK_PLUS, 1);
		atn.cachePrecedenceAlt(0, 0, TOK_PLUS, ATN.MAX_LL1_DENSE_ALT + 1);
		atn.learnLl1Alt(0, TOK_QMARK, ATN.MAX_LL1_DENSE_ALT + 1);
		assertEquals(Integer.valueOf(ATN.MAX_LL1_DENSE_ALT + 1), view.get((0 << 16) + TOK_QMARK));

		ATN ovAtn = ATNTestHelpers.buildParserAorB();
		ovAtn.putLl1Overflow(0, 1, 300);
		assertEquals(300, ovAtn.getLl1Overflow(0, 1));
		assertEquals(0, ovAtn.getLl1Overflow(0, 2));
		ovAtn.clearDFA();
		assertEquals(0, ovAtn.getLl1Overflow(0, 1));
		// Runtime adaptivePredict & tryFastSll via 0xFE, predicated DFA accept, recursion helpers & _setRecStop
		ATN rtAtn = seedPrec(buildLeftRecursiveExprAtn(false, false, false, false, false, false));
		CommonTokenStream ts = streamOf(TOK_PLUS, TOK_ID, TOK_SEMI);
		DefaultPrecParser p = new DefaultPrecParser(ts, rtAtn);
		p.pushPrec(2);
		assertEquals(2, p._defaultPrecedence());
		ParserATNSimulator sim = p.getInterpreter();
		assertEquals(1, sim.adaptivePredict(ts, 0, null));
		assertEquals(1, sim.tryFastSll(ts, 0));
		assertEquals(1, sim.adaptivePredict(ts, 1, null));
		assertEquals(1, sim.tryFastSll(ts, 1));

		DFA dfa1 = rtAtn.decisionToDFA[1];
		DFAState predS0 = new DFAState(dfa1, new ATNConfigSet());
		DFAState predAccept = new DFAState(dfa1, new ATNConfigSet());
		predAccept.setAcceptState(new AcceptStateInfo(ATN.INVALID_ALT_NUMBER));
		predAccept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(3), 2)
		};
		predS0.setTarget(TOK_PLUS, predAccept);
		dfa1.s0.set(predS0);
		p.pushPrec(3);
		assertEquals(2, sim.tryFastSll(ts, 1));
		assertEquals(2, sim.adaptivePredict(ts, 1, null));
		assertEquals(2, sim.adaptivePredict(ts, 0, null));
		assertEquals(2, sim.tryFastSll(ts, 0));
		sim.always_try_local_context = false;
		assertEquals(2, sim.adaptivePredict(ts, 0, null));
		sim.always_try_local_context = true;
		p.popPrec();

		ParserRuleContext recParent = new ParserRuleContext();
		p.setContext(recParent);
		p.enterRecursionRule(new ParserRuleContext(recParent, 0), 0, 0, 0);
		p.pushNewRecursionContext(new ParserRuleContext(recParent, 0), 0, 0);
		p.unrollRecursionContexts(recParent);
		assertSame(recParent, p.getContext());
		p.setBuildParseTree(false);
		p.enterRecursionRule(new ParserRuleContext(recParent, 0), 0, 0, 0);
		p.unrollRecursionContexts(recParent);
		p.setBuildParseTree(true);

		assertEquals(Integer.MIN_VALUE, StubRecognizers.stubParser(atn, streamOf(TOK_PLUS))._defaultPrecedence());
		p.pushPrec(-5);
		assertEquals(Integer.MIN_VALUE, p._defaultPrecedence());
		p.popPrec();

		DefaultPrecParser stopP = new DefaultPrecParser(streamOf(TOK_ID, TOK_PLUS), atn);
		stopP.exerciseSetRecStop(false);
		assertNull(stopP.getContext().stop);
		stopP.exerciseSetRecStop(true);
		assertEquals(TOK_ID, stopP.getContext().stop.getType());
	}

	@Test
	public void precedenceLl1SoundnessGatesCounterexamplesNestedPrecAndBudget() throws Exception {
		// Soundness gates & 3 Action counterexamples
		assertEquals(0, buildLeftRecursiveExprAtn(false, true, false, false, false, false).getStaticSummary().getStaticPrecedenceLl1Alt(0, 3, TOK_STAR));
		ATNStaticSummary sAct = buildLeftRecursiveExprAtn(true, false, false, false, false, false).getStaticSummary();
		assertEquals(0, sAct.getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));
		assertEquals(0, sAct.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));
		assertEquals(0, buildActionAfterPrecAtn(false).getStaticSummary().getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));
		assertEquals(0, buildActionAfterPrecAtn(true).getStaticSummary().getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));
		assertEquals(0, buildLeftRecursiveExprAtn(false, false, true, false, false, false).getStaticSummary().getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));
		assertEquals(0, buildLeftRecursiveExprAtn(false, false, false, true, false, false).getStaticSummary().getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));

		ATNStaticSummary sRich1 = buildLeftRecursiveExprAtn(false, false, false, false, true, true).getStaticSummary();
		assertEquals(1, sRich1.getStaticPrecedenceLl1Alt(1, 2, TOK_PLUS));
		assertEquals(5, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_SEMI));
		assertEquals(0, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_RPAREN));
		assertEquals(0, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));
		ATNStaticSummary sRich2 = buildLeftRecursiveExprAtn(false, false, false, false, false, true).getStaticSummary();
		assertEquals(3, sRich2.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));
		assertEquals(3, sRich2.getStaticPrecedenceLl1Alt(1, 0, TOK_COLON));

		// Guard branches: nonGreedy, non-prec StarLoopEntry in prec rule, maxPrec clamp, blockedRoots grow, stop edges, nullable pure-prec block
		AtnBuilder gb = AtnBuilder.parser(4);
		ATNState[] gsk = precLoopSkeleton(gb, 0, false, 0);
		BasicState gTok = gb.basic(0), actChain = gb.basic(0);
		BasicBlockStartState nonGreedyDec = gb.block(0);
		nonGreedyDec.nonGreedy = true;
		BasicBlockStartState nullableOp = gb.block(0);
		StarLoopEntryState plainStar = gb.starLoop(0);
		atom((StarBlockStartState) plainStar.transition(0).target, ((StarBlockStartState) plainStar.transition(0).target).endState, TOK_STAR);
		eps((LoopEndState) plainStar.transition(1).target, gsk[3]);
		for (int i = 0; i < 16; i++) {
			precPred(gsk[2], gTok, 1);
		}
		precPred(gsk[2], gTok, ATN.MAX_PRECEDENCE_LL1 + 10);
		pred(gsk[2], gTok, 0, 0, false);
		atom(gTok, gsk[3], TOK_PLUS);
		gsk[3].addTransition(new EpsilonTransition(gsk[3], 0));
		eps(gsk[3], actChain);
		action(actChain, gsk[1], 0, 0, false);
		precPred(nullableOp, gsk[3], 2);
		atom(nullableOp, gsk[3], TOK_STAR);
		ATNStaticSummary gSum = gb.build().getStaticSummary();
		assertEquals(0, gSum.getStaticPrecedenceLl1Alt(1, 0, TOK_PLUS));
		assertEquals(0, gSum.getStaticPrecedenceLl1Alt(2, 0, TOK_STAR));
		assertEquals(0, gSum.getStaticPrecedenceLl1Alt(0, ATN.MAX_PRECEDENCE_LL1, TOK_PLUS));
		assertEquals(2, gSum.getStaticPrecedenceLl1Alt(0, 0, TOK_SEMI));

		// 1 MiB table budget cap: first 823 KB fits, second skipped
		AtnBuilder capB = AtnBuilder.parser(ATN.MAX_PRECEDENCE_LL1_STRIDE - 1);
		for (int r = 0; r < 2; r++) {
			ATNState[] sk = precLoopSkeleton(capB, r, false, 0);
			BasicState tk = capB.basic(r);
			precPred(sk[2], tk, ATN.MAX_PRECEDENCE_LL1);
			atom(tk, sk[3], TOK_PLUS);
		}
		ATN.PrecedenceTable[] capTables = capB.build().getStaticSummary().sharedPrecedenceTemplates();
		assertNotNull(capTables[0]);
		assertNull(capTables[1]);

		// Nullable enter + direct optimizedTailCall + non-epsilon stop transition + lexer clearDFA clears precedenceLL1
		AtnBuilder ntB = AtnBuilder.parser(4);
		ATNState[] nsk = precLoopSkeleton(ntB, 0, false, 0);
		BasicState nDead = ntB.basic(0), midOuter = ntB.basic(0);
		precPred(nsk[2], nsk[3], 2);
		call(nsk[2], (RuleStartState) nsk[0], 2, nsk[3]).optimizedTailCall = true;
		atom(nsk[3], nDead, TOK_SEMI);
		eps(nsk[3], nDead);
		eps(nsk[3], midOuter);
		midOuter.addTransition(new EpsilonTransition(nsk[1], 0));
		assertEquals(0, ntB.build().getStaticSummary().getStaticPrecedenceLl1Alt(0, 3, TOK_SEMI));

		ATN lexClear = ATNTestHelpers.buildLexerMatchA();
		lexClear.precedenceLL1 = new ATN.PrecedenceTable[0];
		lexClear.clearDFA();
		assertNull(lexClear.precedenceLL1);

		// Single-pass nested PrecedencePredicateTransition (direct & via nullable RuleTransition) + Integer.MAX_VALUE
		AtnBuilder npB = AtnBuilder.parser(7);
		RuleStartState np0 = npB.precRule(0), np1 = npB.rule(1);
		StarBlockStartState sb = precStarBlock(npB, np0, 0);
		BasicState t1 = npB.basic(0), t2 = npB.basic(0), t3a = npB.basic(0), t3b = npB.basic(0);
		BasicState r1Fol = npB.basic(0), t5a = npB.basic(0), t5Fol = npB.basic(0), t5Aft = npB.basic(0), t6 = npB.basic(0);
		atom(sb, t1, 1);
		eps(t1, sb.endState);
		precPred(sb, t2, 3);
		atom(t2, sb.endState, 2);
		precPred(sb, t3a, 5);
		precPred(t3a, t3b, 2);
		atom(t3b, sb.endState, 3);
		call(sb, np1, 0, r1Fol);
		atom(r1Fol, sb.endState, 4);
		precPred(sb, t5a, 5);
		call(t5a, np1, 0, t5Fol);
		precPred(t5Fol, t5Aft, 2);
		atom(t5Aft, sb.endState, 6);
		precPred(sb, t6, Integer.MAX_VALUE);
		atom(t6, sb.endState, 7);
		eps(np1, np1.stopState);
		atom(np1, np1.stopState, 5);
		ATN npAtn = npB.build();
		assertNotNull(npAtn.getStaticSummary().sharedPrecedenceTemplates());
		int[][] npChecks = {
			{ 0, 1, 1 }, { 3, 2, 2 }, { 4, 2, 0 }, { 2, 3, 3 }, { 3, 3, 0 },
			{ 0, 4, 4 }, { 2, 6, 5 }, { 3, 6, 0 }, { 5, 6, 0 }, { 0, 7, 6 }, { 5, 7, 6 }
		};
		for (int[] c : npChecks) {
			assertEquals(c[2], npAtn.cachedPrecedenceAlt(1, c[0], c[1]));
		}

		// Direct PrecedencePredicateTransition (null target, prec=-1, conflict) & walkEnterOverCheckNullOrTail(null)
		AtnBuilder dpB = AtnBuilder.parser(4);
		RuleStartState dr0 = dpB.precRule(0);
		BasicBlockStartState dPrec = dpB.block(0), dAtom = dpB.block(0);
		BasicState negT = dpB.basic(0), c1T = dpB.basic(0), c2T = dpB.basic(0), uT = dpB.basic(0);
		eps(dr0, dPrec);
		PrecedencePredicateTransition nullPpt = new PrecedencePredicateTransition(dPrec.endState, 2);
		nullPpt.target = null;
		dPrec.addTransition(nullPpt);
		precPred(dPrec, negT, -1);
		atom(negT, dPrec.endState, 3);
		precPred(dPrec, c1T, 2);
		atom(c1T, dPrec.endState, 2);
		precPred(dPrec, c2T, 2);
		atom(c2T, dPrec.endState, 2);
		precPred(dPrec, uT, 3);
		atom(uT, dPrec.endState, 4);
		eps(dPrec.endState, dr0.stopState);
		atom(dAtom, dPrec.endState, 1);
		atom(dAtom, dPrec.endState, 1);
		ATN dpAtn = dpB.build();
		assertNotNull(StaticLL1Analyzer.buildSummary(dpAtn));
		StaticLL1Analyzer sl = ReflectTestSupport.newInstance(StaticLL1Analyzer.class,
			new Class<?>[] { ATNState[].class, int.class }, (Object) dpAtn.states.toArray(new ATNState[0]), 4);
		long[][] z = new long[1][1];
		boolean[] nb = new boolean[1];
		PrecedenceLL1Analyzer pla = new PrecedenceLL1Analyzer(sl, z, nb, z, nb, z, z, nb, nb);
		assertTrue((Boolean) ReflectTestSupport.invoke(pla, "walkEnterOverCheckNullOrTail",
			new Class<?>[] { ATNState.class, int.class, long[].class }, dr0.stopState, 0, null));

		// Incremental blockedWalked + seededTokens on left-recursive prec rule with frozen optimized transitions
		AtnBuilder incB = AtnBuilder.parser(4);
		StarBlockStartState iSb = precStarBlock(incB, incB.precRule(0), 1);
		BasicState ia1p = incB.basic(0), ia1t = incB.basic(0), ia2p = incB.basic(0), ia2t = incB.basic(0);
		eps(iSb, ia1p);
		precPred(ia1p, ia1t, 4);
		atom(ia1t, iSb.endState, 2);
		eps(iSb, ia2p);
		precPred(ia2p, ia2t, 5);
		atom(ia2t, iSb.endState, 3);
		ATN incAtn = incB.build();
		freezeAll(incAtn, true);
		incAtn.freezeStatesSnapshot();
		incAtn.buildAndPublishStaticSummary();
		incAtn.ensureStaticLl1Seeded();
		assertEquals(1, incAtn.cachedPrecedenceAlt(0, 0, 2));
		assertEquals(2, incAtn.cachedPrecedenceAlt(0, 5, 2));
		assertEquals(1, incAtn.cachedPrecedenceAlt(0, 5, 3));
		assertEquals(2, incAtn.cachedPrecedenceAlt(0, 6, 3));
	}
}
