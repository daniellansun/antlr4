/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests covering Wave 2 ATN static precedence analysis
 * ({@link PrecedenceLL1Analyzer}), copy-on-write precedence table caching
 * ({@link ATNCacheSupport}), pure-precedence warm predicate evaluation
 * ({@link ParserPredicateSupport}), and warm {@link ProfilingATNSimulator}
 * pure-precedence profiling.
 */
public class TestWave2RuntimeOptimizations {

	private static final int TOK_ID = 1;
	private static final int TOK_PLUS = 2;
	private static final int TOK_STAR = 3;
	private static final int TOK_SEMI = 4;
	private static final int TOK_RPAREN = 5;
	private static final int TOK_COLON = 6;
	private static final int TOK_QMARK = 7;

	private static final class DummyParser extends Parser {
		private final ATN atn;

		DummyParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated
		public String[] getTokenNames() { return new String[] { "<INVALID>", "ID", "+", "*", ";", ")", ":", "?" }; }
		@Override public String[] getRuleNames() { return new String[] { "expr", "caller", "helper" }; }
		@Override public String getGrammarFileName() { return "Dummy.g4"; }
		@Override public ATN getATN() { return atn; }

		void pushPrec(int p) {
			_precedenceStack.push(p);
		}

		void popPrec() {
			_precedenceStack.pop();
		}

		void exerciseSetRecStop(boolean consumeFirst) {
			ParserRuleContext ctx = new ParserRuleContext();
			setContext(ctx);
			if (consumeFirst) {
				consume();
			}
			_setRecStop();
		}

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			return predIndex == 0;
		}
	}

	private static final class PrecpredOverrideParser extends Parser {
		private final ATN atn;
		boolean precpredResult = true;

		PrecpredOverrideParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated
		public String[] getTokenNames() { return new String[] { "<INVALID>", "ID", "+", "*", ";", ")", ":", "?" }; }
		@Override public String[] getRuleNames() { return new String[] { "expr" }; }
		@Override public String getGrammarFileName() { return "Override.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public boolean precpred(RuleContext localctx, int precedence) {
			return precpredResult && super.precpred(localctx, precedence);
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonToken[] toks = new CommonToken[types.length + 1];
		for (int i = 0; i < types.length; i++) {
			toks[i] = new CommonToken(types[i], "t" + types[i]);
		}
		toks[types.length] = new CommonToken(Token.EOF, "<EOF>");
		return new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(toks)));
	}

	/**
	 * Builds a realistic left-recursive ATN for:
	 * <pre>
	 *   expr : ID ( {prec >= 2}? '+' expr | {prec >= 3}? '*' expr )* ;
	 *   caller : expr ';' ;
	 * </pre>
	 * with decision 0 = StarLoopEntryState (precedenceRuleDecision=true) and
	 * decision 1 = inner operator BasicBlockStartState (Theorem 2A).
	 */
	private static ATN buildLeftRecursiveExprAtn(boolean includeActionBeforePrec,
												 boolean includeOuterFollowStar,
												 boolean nonStructExit,
												 boolean includeTailCall,
												 boolean includeCustomPredInOp,
												 boolean includeRuleAltInOp) {
		ATN atn = new ATN(ATNType.PARSER, 8);
		RuleStartState r0Start = new RuleStartState();
		r0Start.ruleIndex = 0;
		r0Start.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState r1Start = new RuleStartState();
		r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState();
		r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		RuleStartState r2Start = new RuleStartState();
		r2Start.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState();
		r2Stop.ruleIndex = 2;
		r2Start.stopState = r2Stop;

		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, r2Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };

		BasicState r2Body = new BasicState();
		r2Body.ruleIndex = 2;
		BasicState r2End = new BasicState();
		r2End.ruleIndex = 2;
		addStates(atn, r0Start, r0Stop, r1Start, r1Stop, r2Start, r2Stop, r2Body, r2End);

		if (includeCustomPredInOp) {
			r2Start.addTransition(new PredicateTransition(r2Body, 2, 0, false));
			r2Start.addTransition(new EpsilonTransition(r2Stop));
			r2Body.addTransition(new AtomTransition(r2End, TOK_QMARK));
			r2End.addTransition(new EpsilonTransition(r2Stop));
		}
		else {
			r2Start.addTransition(new AtomTransition(r2End, TOK_QMARK));
			r2Start.addTransition(new EpsilonTransition(r2Stop));
			r2End.addTransition(new EpsilonTransition(r2Stop));
		}

		BasicState afterPrimary = new BasicState();
		afterPrimary.ruleIndex = 0;
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.ruleIndex = 0;
		loopEntry.precedenceRuleDecision = true;
		StarBlockStartState loopBodyStart = new StarBlockStartState();
		loopBodyStart.ruleIndex = 0;
		StarLoopbackState loopBack = new StarLoopbackState();
		loopBack.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		loopEnd.loopBackState = loopBack;
		loopEntry.loopBackState = loopBack;

		BasicBlockStartState opBlock = new BasicBlockStartState();
		opBlock.ruleIndex = 0;
		BlockEndState opEnd = new BlockEndState();
		opEnd.ruleIndex = 0;
		opBlock.endState = opEnd;

		BasicState alt1Pred = new BasicState();
		alt1Pred.ruleIndex = 0;
		BasicState alt1AfterTok = new BasicState();
		alt1AfterTok.ruleIndex = 0;
		BasicState alt1Follow = new BasicState();
		alt1Follow.ruleIndex = 0;

		BasicState alt2Pred = new BasicState();
		alt2Pred.ruleIndex = 0;
		BasicState alt2AfterTok = new BasicState();
		alt2AfterTok.ruleIndex = 0;
		BasicState alt2Follow = new BasicState();
		alt2Follow.ruleIndex = 0;

		BasicState actionGate = new BasicState();
		actionGate.ruleIndex = 0;
		BasicState alt3State = new BasicState();
		alt3State.ruleIndex = 0;
		BasicState alt3After = new BasicState();
		alt3After.ruleIndex = 0;
		BasicState alt4State = new BasicState();
		alt4State.ruleIndex = 0;
		BasicState alt4Follow = new BasicState();
		alt4Follow.ruleIndex = 0;
		BasicState alt5State = new BasicState();
		alt5State.ruleIndex = 0;

		addStates(atn, afterPrimary, loopEntry, loopBodyStart, loopBack, loopEnd,
			opBlock, opEnd, alt1Pred, alt1AfterTok, alt1Follow, alt2Pred, alt2AfterTok, alt2Follow,
			actionGate, alt3State, alt3After, alt4State, alt4Follow, alt5State);

		atn.defineDecisionState(loopEntry); // dec 0
		atn.defineDecisionState(opBlock);   // dec 1

		r0Start.addTransition(new AtomTransition(afterPrimary, TOK_ID));
		afterPrimary.addTransition(new EpsilonTransition(loopEntry));

		if (includeActionBeforePrec) {
			loopEntry.addTransition(new EpsilonTransition(actionGate));
			actionGate.addTransition(new ActionTransition(loopBodyStart, 0, 0, false));
		}
		else {
			loopEntry.addTransition(new EpsilonTransition(loopBodyStart));
		}

		if (nonStructExit) {
			BasicState extraExit = new BasicState();
			extraExit.ruleIndex = 0;
			atn.addState(extraExit);
			loopEntry.addTransition(new EpsilonTransition(extraExit));
			extraExit.addTransition(new EpsilonTransition(r0Stop));
		}
		else {
			loopEntry.addTransition(new EpsilonTransition(loopEnd));
			loopEnd.addTransition(new EpsilonTransition(r0Stop));
		}

		loopBodyStart.addTransition(new EpsilonTransition(opBlock));
		opEnd.addTransition(new EpsilonTransition(loopBack));
		loopBack.addTransition(new EpsilonTransition(loopEntry));

		// Alt 1: {prec >= 2}? '+' expr
		opBlock.addTransition(new PrecedencePredicateTransition(alt1Pred, 2));
		if (includeTailCall) {
			RuleTransition tailAtEnter = new RuleTransition(r2Start, 2, 0, alt1AfterTok);
			tailAtEnter.optimizedTailCall = true;
			alt1Pred.addTransition(tailAtEnter);
		}
		alt1Pred.addTransition(new AtomTransition(alt1AfterTok, TOK_PLUS));
		alt1AfterTok.addTransition(new RuleTransition(r0Start, 0, 3, alt1Follow));
		alt1Follow.addTransition(new EpsilonTransition(opEnd));

		// Alt 2: {prec >= 3}? '*' expr
		opBlock.addTransition(new PrecedencePredicateTransition(alt2Pred, 3));
		alt2Pred.addTransition(new AtomTransition(alt2AfterTok, TOK_STAR));
		alt2AfterTok.addTransition(new RuleTransition(r0Start, 0, 4, alt2Follow));
		alt2Follow.addTransition(new EpsilonTransition(opEnd));

		if (includeRuleAltInOp) {
			opBlock.addTransition(new RuleTransition(r2Start, 2, 0, alt3After));
			alt3After.addTransition(new AtomTransition(opEnd, TOK_COLON));
			opBlock.addTransition(new PredicateTransition(alt4State, 0, 0, false));
			alt4State.addTransition(new AtomTransition(opEnd, TOK_RPAREN));
			opBlock.addTransition(new AtomTransition(alt5State, TOK_SEMI));
			alt5State.addTransition(new EpsilonTransition(opEnd));
		}

		r0Stop.addTransition(new EpsilonTransition(alt1Follow));
		r0Stop.addTransition(new EpsilonTransition(alt2Follow));

		BasicState r1Follow = new BasicState();
		r1Follow.ruleIndex = 1;
		BasicState r1AfterSemi = new BasicState();
		r1AfterSemi.ruleIndex = 1;
		addStates(atn, r1Follow, r1AfterSemi);
		r1Start.addTransition(new RuleTransition(r0Start, 0, 0, r1Follow));
		r1Follow.addTransition(new AtomTransition(r1AfterSemi, TOK_SEMI));
		if (includeOuterFollowStar) {
			r1Follow.addTransition(new AtomTransition(r1AfterSemi, TOK_STAR));
		}
		r1AfterSemi.addTransition(new EpsilonTransition(r1Stop));
		r0Stop.addTransition(new EpsilonTransition(r1Follow));

		initDfas(atn);
		return atn;
	}

	private static void initDfas(ATN atn) {
		if (atn.grammarType == ATNType.LEXER) {
			atn.modeToDFA = new DFA[atn.modeToStartState.size()];
			for (int i = 0; i < atn.modeToDFA.length; i++) {
				atn.modeToDFA[i] = new DFA(atn.modeToStartState.get(i), i);
			}
		}
		else {
			atn.decisionToDFA = new DFA[atn.decisionToState.size()];
			for (int i = 0; i < atn.decisionToDFA.length; i++) {
				atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
			}
		}
	}

	private static void addStates(ATN atn, ATNState... list) {
		for (ATNState s : list) {
			atn.addState(s);
		}
	}

	@Test
	public void testPrecedenceLL1Theorems1A_1B_2A_AndCowTemplates() {
		ATN atn = buildLeftRecursiveExprAtn(false, false, false, false, false, false);
		atn.ensureLl1Dense(atn.decisionToDFA.length);
		atn.ensureStaticLl1Seeded();
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ATN.PrecedenceTable[] shared = summary.sharedPrecedenceTemplates();
		assertNotNull(shared);
		assertNotNull(shared[0]);
		assertNotNull(shared[1]);
		assertTrue(shared[0].sharedTemplate);
		assertTrue(shared[1].sharedTemplate);

		// Theorem 1A (exit) & Theorem 1B (enter)
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(0, 0, TOK_SEMI));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(0, 0, TOK_PLUS));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(0, 3, TOK_STAR));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(0, 4, TOK_STAR));

		// Theorem 2A (inner operator switch, dec 1)
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(1, 0, TOK_PLUS));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(1, 2, TOK_PLUS));
		assertEquals(0, summary.getStaticPrecedenceLl1Alt(1, 3, TOK_PLUS));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(1, 3, TOK_STAR));
		assertEquals(0, summary.getStaticPrecedenceLl1Alt(1, 4, TOK_STAR));

		// Verify 0xFE sentinel in ll1Table is hidden from public ConcurrentIntIntMapView & decode()
		assertEquals(0, ATN.Ll1Table.decode(ATN.LL1_CHECK_PRECEDENCE));
		assertEquals(ATN.LL1_CHECK_PRECEDENCE, atn.ll1Table.probe(0, TOK_PLUS));
		assertEquals(ATN.LL1_CHECK_PRECEDENCE, atn.ll1Table.probe(1, TOK_STAR));
		Map<Integer, Integer> view = new ConcurrentIntIntMapView(atn);
		assertNull(view.get((0 << 16) + TOK_PLUS));
		assertFalse(view.containsKey((0 << 16) + TOK_PLUS));
		assertFalse(view.containsKey((1 << 16) + TOK_STAR));
		int oldSize = view.size();
		assertEquals(oldSize, view.keySet().size());
		assertEquals(oldSize, view.entrySet().size());

		// Verify zero-copy COW PrecedenceTable sharing before & after dynamic writes on BOTH decisions
		assertSame(shared, atn.precedenceLL1);
		ATN.PrecedenceTable origTable0 = atn.precedenceLL1[0];
		ATN.PrecedenceTable origTable1 = atn.precedenceLL1[1];
		atn.cachePrecedenceAlt(1, 0, TOK_QMARK, 1);
		assertNotSame(shared, atn.precedenceLL1);
		assertNotSame(origTable1, atn.precedenceLL1[1]);
		assertFalse(atn.precedenceLL1[1].sharedTemplate);
		assertSame(origTable0, atn.precedenceLL1[0]);
		assertEquals(1, atn.cachedPrecedenceAlt(1, 0, TOK_QMARK));
		assertEquals(0, summary.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));

		// Second COW write on dec 0 (using extStar where (0, 3, TOK_STAR) == 0 and (1, 0, TOK_QMARK) == 0)
		ATN cowTwo = buildLeftRecursiveExprAtn(false, true, false, false, false, false);
		cowTwo.ensureLl1Dense(cowTwo.decisionToDFA.length);
		cowTwo.ensureStaticLl1Seeded();
		ATNStaticSummary cowTwoSum = cowTwo.getStaticSummary();
		ATN.PrecedenceTable cow0 = cowTwo.precedenceLL1[0];
		ATN.PrecedenceTable cow1 = cowTwo.precedenceLL1[1];
		cowTwo.cachePrecedenceAlt(1, 0, TOK_QMARK, 1);
		assertNotSame(cow1, cowTwo.precedenceLL1[1]);
		assertSame(cow0, cowTwo.precedenceLL1[0]);
		cowTwo.cachePrecedenceAlt(0, 3, TOK_STAR, 1);
		assertNotSame(cow0, cowTwo.precedenceLL1[0]);
		assertFalse(cowTwo.precedenceLL1[0].sharedTemplate);
		assertEquals(1, cowTwo.cachedPrecedenceAlt(0, 3, TOK_STAR));
		assertEquals(0, cowTwoSum.getStaticPrecedenceLl1Alt(0, 3, TOK_STAR));

		// Dynamic write onto an already-populated slot in shared template is a zero-clone no-op
		atn.clearDFA();
		assertSame(shared, atn.precedenceLL1);
		assertEquals(0, atn.cachedPrecedenceAlt(1, 0, TOK_QMARK));
		atn.cachePrecedenceAlt(0, 0, TOK_PLUS, 1);
		assertSame(shared, atn.precedenceLL1);

		// Self-enforcing sharedTemplate immutability even if staticSummary is cleared directly
		atn.staticSummary = null;
		atn.cachePrecedenceAlt(1, 0, TOK_COLON, 2);
		assertEquals(2, atn.cachedPrecedenceAlt(1, 0, TOK_COLON));
		assertEquals(0, summary.getStaticPrecedenceLl1Alt(1, 0, TOK_COLON));

		// invalidateClosureTables() clears precedenceLL1 so stale epoch data cannot survive
		atn.invalidateClosureTables();
		assertNull(atn.precedenceLL1);

		// Dynamic write before ensureStaticLl1Seeded() merges static seeds without losing dynamic write
		atn.ensureLl1Dense(atn.decisionToDFA.length);
		atn.cachePrecedenceAlt(1, 0, TOK_QMARK, 2);
		atn.ensureStaticLl1Seeded();
		assertEquals(2, atn.cachedPrecedenceAlt(1, 0, TOK_QMARK));
		assertEquals(1, atn.cachedPrecedenceAlt(1, 0, TOK_PLUS));
		assertEquals(1, atn.cachedPrecedenceAlt(0, 2, TOK_PLUS));

		// Dynamic write at higher precedence row grows table via COW
		atn.cachePrecedenceAlt(1, 20, TOK_QMARK, 1);
		assertEquals(1, atn.cachedPrecedenceAlt(1, 20, TOK_QMARK));

		// Invalid bounds / alt >= 254 overflow behavior
		atn.cachePrecedenceAlt(-1, 0, TOK_PLUS, 1);
		atn.cachePrecedenceAlt(0, 0, TOK_PLUS, ATN.MAX_LL1_DENSE_ALT + 1);
		atn.learnLl1Alt(0, TOK_QMARK, ATN.MAX_LL1_DENSE_ALT + 1);
		assertEquals(Integer.valueOf(ATN.MAX_LL1_DENSE_ALT + 1), view.get((0 << 16) + TOK_QMARK));
	}

	@Test
	public void testPrecedenceLL1SoundnessGatesAndActionCounterexamples() {
		// External caller also expecting '*': Theorem 1B must NOT statically prove enter on '*'
		ATN extStar = buildLeftRecursiveExprAtn(false, true, false, false, false, false);
		ATNStaticSummary sExt = extStar.getStaticSummary();
		assertEquals(0, sExt.getStaticPrecedenceLl1Alt(0, 3, TOK_STAR));
		assertEquals(1, sExt.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));

		// Counterexample 1: ActionTransition before precedence disables u0 pruning and enhanced 1A/1B
		ATN actAtn = buildLeftRecursiveExprAtn(true, false, false, false, false, false);
		ATNStaticSummary sAct = actAtn.getStaticSummary();
		assertNotNull(sAct);
		assertEquals("ActionTransition before prec must suppress exit on '+' at prec 3",
			0, sAct.getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));
		assertEquals("ActionTransition before prec must suppress enter on '+' at prec 2",
			0, sAct.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));

		// Counterexample 2: ActionTransition AFTER a passing PrecedencePredicateTransition
		// enterTarget -> PrecPred(5) -> ActionTransition -> PrecPred(2) -> '+'
		ATN actAfterPrec = buildActionAfterPrecedenceAtn(false);
		ATNStaticSummary sActAfter = actAfterPrec.getStaticSummary();
		assertNotNull(sActAfter);
		assertEquals("Action after passing PrecPred(5) must suppress exit on '+' at prec 3",
			0, sActAfter.getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));

		// Counterexample 3: ActionTransition inside a nullable callee RuleTransition
		// r_act : { action } ; enterTarget -> RuleTransition(r_act, follow=s_prec) -> PrecPred(2) -> '+'
		ATN actInNullableCallee = buildActionAfterPrecedenceAtn(true);
		ATNStaticSummary sActCallee = actInNullableCallee.getStaticSummary();
		assertNotNull(sActCallee);
		assertEquals("Action in nullable callee must suppress exit on '+' at prec 3",
			0, sActCallee.getStaticPrecedenceLl1Alt(0, 3, TOK_PLUS));

		// Non-structural exit disables enhanced Theorem 1B enter on '+' (since u1 includes '+')
		ATN nonStruct = buildLeftRecursiveExprAtn(false, false, true, false, false, false);
		ATNStaticSummary sNonStruct = nonStruct.getStaticSummary();
		assertNotNull(sNonStruct);
		assertEquals(0, sNonStruct.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));

		// Optimized tail-call disables enhanced enter/exit
		ATN tailAtn = buildLeftRecursiveExprAtn(false, false, false, true, false, false);
		ATNStaticSummary sTail = tailAtn.getStaticSummary();
		assertNotNull(sTail);
		assertEquals(0, sTail.getStaticPrecedenceLl1Alt(0, 2, TOK_PLUS));

		// Inner op block with RuleTransition (nullable + custom pred), PredicateTransition, and AtomTransition
		ATN richOp1 = buildLeftRecursiveExprAtn(false, false, false, false, true, true);
		ATNStaticSummary sRich1 = richOp1.getStaticSummary();
		assertEquals(1, sRich1.getStaticPrecedenceLl1Alt(1, 2, TOK_PLUS));
		assertEquals(5, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_SEMI));
		assertEquals(0, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_RPAREN));
		assertEquals(0, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));
		assertEquals(0, sRich1.getStaticPrecedenceLl1Alt(1, 0, TOK_COLON));

		// Nullable non-pred RuleTransition alt in inner op block
		ATN richOp2 = buildLeftRecursiveExprAtn(false, false, false, false, false, true);
		ATNStaticSummary sRich2 = richOp2.getStaticSummary();
		assertEquals(3, sRich2.getStaticPrecedenceLl1Alt(1, 0, TOK_QMARK));
		assertEquals(3, sRich2.getStaticPrecedenceLl1Alt(1, 0, TOK_COLON));
	}

	private static ATN buildActionAfterPrecedenceAtn(boolean viaNullableCallee) {
		ATN atn = new ATN(ATNType.PARSER, 8);
		RuleStartState r0Start = new RuleStartState();
		r0Start.ruleIndex = 0;
		r0Start.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState rActStart = new RuleStartState();
		rActStart.ruleIndex = 1;
		RuleStopState rActStop = new RuleStopState();
		rActStop.ruleIndex = 1;
		rActStart.stopState = rActStop;

		RuleStartState rCallerStart = new RuleStartState();
		rCallerStart.ruleIndex = 2;
		RuleStopState rCallerStop = new RuleStopState();
		rCallerStop.ruleIndex = 2;
		rCallerStart.stopState = rCallerStop;

		atn.ruleToStartState = new RuleStartState[] { r0Start, rActStart, rCallerStart };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, rActStop, rCallerStop };

		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.ruleIndex = 0;
		loopEntry.precedenceRuleDecision = true;
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		BasicState enter = new BasicState();
		enter.ruleIndex = 0;
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		BasicState afterAct = new BasicState();
		afterAct.ruleIndex = 0;
		BasicState afterPrec2 = new BasicState();
		afterPrec2.ruleIndex = 0;
		BasicState callerFollow = new BasicState();
		callerFollow.ruleIndex = 2;
		addStates(atn, r0Start, r0Stop, rActStart, rActStop, rCallerStart, rCallerStop,
			loopEntry, loopEnd, enter, mid, afterAct, afterPrec2, callerFollow);

		// r_act : { action } ;
		rActStart.addTransition(new ActionTransition(rActStop, 1, 0, false));

		// r0 : ID loopEntry*
		r0Start.addTransition(new AtomTransition(loopEntry, TOK_ID));
		loopEntry.addTransition(new EpsilonTransition(enter));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		loopEnd.addTransition(new EpsilonTransition(r0Stop));

		if (viaNullableCallee) {
			enter.addTransition(new RuleTransition(rActStart, 1, 0, afterAct));
		}
		else {
			enter.addTransition(new PrecedencePredicateTransition(mid, 5));
			mid.addTransition(new ActionTransition(afterAct, 0, 0, false));
		}
		afterAct.addTransition(new PrecedencePredicateTransition(afterPrec2, 2));
		afterPrec2.addTransition(new AtomTransition(loopEntry, TOK_PLUS));

		// External caller expects '+' so s1 contains '+'
		rCallerStart.addTransition(new RuleTransition(r0Start, 0, 0, callerFollow));
		callerFollow.addTransition(new AtomTransition(rCallerStop, TOK_PLUS));
		r0Stop.addTransition(new EpsilonTransition(callerFollow));

		atn.defineDecisionState(loopEntry);
		initDfas(atn);
		return atn;
	}

	@Test
	public void testPrecedenceLL1AnalyzerGuardBranchesAndBlockedRootGrowth() {
		// Synthetic ATN exercising: nonGreedy skip, maxPrec clamp,
		// blockedRoots dynamic array growth, non-self-loopback stop edges, and nullable pure-prec block.
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0.stopState = r0Stop;
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop };

		StarLoopEntryState loop = new StarLoopEntryState();
		loop.ruleIndex = 0;
		loop.precedenceRuleDecision = true;
		LoopEndState end = new LoopEndState();
		end.ruleIndex = 0;
		BasicState enter = new BasicState();
		enter.ruleIndex = 0;
		BasicState tokState = new BasicState();
		tokState.ruleIndex = 0;
		BasicBlockStartState nonGreedyDec = new BasicBlockStartState();
		nonGreedyDec.ruleIndex = 0;
		nonGreedyDec.nonGreedy = true;
		BasicBlockStartState nullableOp = new BasicBlockStartState();
		nullableOp.ruleIndex = 0;

		addStates(atn, r0, r0Stop, loop, end, enter, tokState, nonGreedyDec, nullableOp);
		r0.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(enter));
		loop.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(r0Stop));

		// Push > states.length blocked roots to trigger dynamic growth in appendBlockedRoot
		for (int i = 0; i < 16; i++) {
			enter.addTransition(new PrecedencePredicateTransition(tokState, 1));
		}
		enter.addTransition(new PrecedencePredicateTransition(tokState, ATN.MAX_PRECEDENCE_LL1 + 10));
		enter.addTransition(new PredicateTransition(tokState, 0, 0, false));
		tokState.addTransition(new AtomTransition(r0Stop, TOK_PLUS));

		// Non-self-loopback edges on r0Stop (outermostPrecedenceReturn != -1 and action chain to loop)
		r0Stop.addTransition(new EpsilonTransition(r0Stop, 0));
		BasicState actChain = new BasicState();
		actChain.ruleIndex = 0;
		atn.addState(actChain);
		r0Stop.addTransition(new EpsilonTransition(actChain));
		actChain.addTransition(new ActionTransition(loop, 0, 0, false));

		// Nullable pure-precedence block (hits anyNullable -> returns null)
		nullableOp.addTransition(new PrecedencePredicateTransition(r0Stop, 2));
		nullableOp.addTransition(new AtomTransition(r0Stop, TOK_STAR));

		atn.defineDecisionState(loop);         // dec 0
		atn.defineDecisionState(nonGreedyDec); // dec 1
		atn.defineDecisionState(nullableOp);   // dec 2
		initDfas(atn);
		ATNStaticSummary guardSum = atn.getStaticSummary();
		assertNotNull(guardSum);
		assertEquals(0, guardSum.getStaticPrecedenceLl1Alt(1, 0, TOK_PLUS));
		assertEquals(0, guardSum.getStaticPrecedenceLl1Alt(2, 0, TOK_STAR));
		// Clamped rows == MAX_PRECEDENCE_LL1 + 1; at prec 200, PrecPred(210) still passes -> not exit on '+'
		assertEquals(0, guardSum.getStaticPrecedenceLl1Alt(0, ATN.MAX_PRECEDENCE_LL1, TOK_PLUS));
		// Token TOK_SEMI is impossible on enter -> exit (alt 2) via Bonus 1D
		assertEquals(2, guardSum.getStaticPrecedenceLl1Alt(0, 0, TOK_SEMI));

		// 1 MiB precedence table budget cap with stride == 4096 (<= MAX_PRECEDENCE_LL1_STRIDE):
		// dec 0 needs 201 * 4096 = 823,296 B (fits <= 1 MiB); dec 1 would push total to 1,646,592 B (> 1 MiB, skipped)
		ATN bigCapAtn = new ATN(ATNType.PARSER, ATN.MAX_PRECEDENCE_LL1_STRIDE - 1);
		RuleStartState bStart0 = new RuleStartState();
		bStart0.ruleIndex = 0;
		RuleStopState bStop0 = new RuleStopState();
		bStop0.ruleIndex = 0;
		bStart0.stopState = bStop0;
		RuleStartState bStart1 = new RuleStartState();
		bStart1.ruleIndex = 1;
		RuleStopState bStop1 = new RuleStopState();
		bStop1.ruleIndex = 1;
		bStart1.stopState = bStop1;
		bigCapAtn.ruleToStartState = new RuleStartState[] { bStart0, bStart1 };
		bigCapAtn.ruleToStopState = new RuleStopState[] { bStop0, bStop1 };
		addStates(bigCapAtn, bStart0, bStop0, bStart1, bStop1);

		for (int idx = 0; idx < 2; idx++) {
			RuleStartState rs = bigCapAtn.ruleToStartState[idx];
			RuleStopState rstop = bigCapAtn.ruleToStopState[idx];
			StarLoopEntryState bLoop = new StarLoopEntryState();
			bLoop.ruleIndex = idx;
			bLoop.precedenceRuleDecision = true;
			LoopEndState bEnd = new LoopEndState();
			bEnd.ruleIndex = idx;
			BasicState bEnter = new BasicState();
			bEnter.ruleIndex = idx;
			BasicState bTok = new BasicState();
			bTok.ruleIndex = idx;
			addStates(bigCapAtn, bLoop, bEnd, bEnter, bTok);
			rs.addTransition(new EpsilonTransition(bLoop));
			bLoop.addTransition(new EpsilonTransition(bEnter));
			bLoop.addTransition(new EpsilonTransition(bEnd));
			bEnd.addTransition(new EpsilonTransition(rstop));
			bEnter.addTransition(new PrecedencePredicateTransition(bTok, ATN.MAX_PRECEDENCE_LL1));
			bTok.addTransition(new AtomTransition(rstop, TOK_PLUS));
			bigCapAtn.defineDecisionState(bLoop);
		}
		initDfas(bigCapAtn);
		ATN.PrecedenceTable[] capTables = bigCapAtn.getStaticSummary().sharedPrecedenceTemplates();
		assertNotNull(capTables);
		assertNotNull("first 823 KB table fits within 1 MiB budget", capTables[0]);
		assertNull("second 823 KB table exceeds 1 MiB budget and must be skipped", capTables[1]);

		// Nullable enter + optimizedTailCall directly on enter target + non-epsilon stop transition
		ATN nullTailAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState nStart = new RuleStartState();
		nStart.ruleIndex = 0;
		RuleStopState nStop = new RuleStopState();
		nStop.ruleIndex = 0;
		nStart.stopState = nStop;
		nullTailAtn.ruleToStartState = new RuleStartState[] { nStart };
		nullTailAtn.ruleToStopState = new RuleStopState[] { nStop };
		StarLoopEntryState nLoop = new StarLoopEntryState();
		nLoop.ruleIndex = 0;
		nLoop.precedenceRuleDecision = true;
		LoopEndState nEnd = new LoopEndState();
		nEnd.ruleIndex = 0;
		BasicState nEnter = new BasicState();
		nEnter.ruleIndex = 0;
		BasicState nDead = new BasicState();
		nDead.ruleIndex = 0;
		addStates(nullTailAtn, nStart, nStop, nLoop, nEnd, nEnter, nDead);
		nStart.addTransition(new EpsilonTransition(nLoop));
		nLoop.addTransition(new EpsilonTransition(nEnter));
		nLoop.addTransition(new EpsilonTransition(nEnd));
		nEnd.addTransition(new EpsilonTransition(nStop));
		nEnter.addTransition(new PrecedencePredicateTransition(nStop, 2));
		RuleTransition directTail = new RuleTransition(nStart, 0, 2, nStop);
		directTail.optimizedTailCall = true;
		nEnter.addTransition(directTail);
		nStop.addTransition(new AtomTransition(nDead, TOK_SEMI));
		nStop.addTransition(new EpsilonTransition(nDead));
		BasicState midOuter = new BasicState();
		midOuter.ruleIndex = 0;
		nullTailAtn.addState(midOuter);
		nStop.addTransition(new EpsilonTransition(midOuter));
		midOuter.addTransition(new EpsilonTransition(nLoop, 0));
		nullTailAtn.defineDecisionState(nLoop);
		initDfas(nullTailAtn);
		ATNStaticSummary nullTailSum = nullTailAtn.getStaticSummary();
		assertNotNull(nullTailSum);
		assertEquals(0, nullTailSum.getStaticPrecedenceLl1Alt(0, 3, TOK_SEMI));

		// Lexer ATN clearDFA() clears stale precedenceLL1 if manually populated
		ATN lexClear = new ATN(ATNType.LEXER, 16);
		TokensStartState lms = new TokensStartState();
		lexClear.addState(lms);
		lexClear.modeToStartState.add(lms);
		initDfas(lexClear);
		lexClear.precedenceLL1 = new ATN.PrecedenceTable[0];
		lexClear.clearDFA();
		assertNull(lexClear.precedenceLL1);
	}

	@Test
	public void testParserPredicateSupportAllPaths() {
		SemanticContext.PrecedencePredicate p2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate p5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext.Predicate customIndep = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate customDep = new SemanticContext.Predicate(0, 1, true);

		// Tier-1 single entry
		assertEquals(1, ParserPredicateSupport.evalPurePrecedence(
			new DFAState.PredPrediction[] { new DFAState.PredPrediction(p2, 1) }, 2, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(
			new DFAState.PredPrediction[] { new DFAState.PredPrediction(p2, 1) }, 3, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(
			new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.NONE, 1) }, 0, false));

		// Tier-2 multi entry: needUnique=false vs needUnique=true
		DFAState.PredPrediction[] multi = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p5, 1),
			new DFAState.PredPrediction(p2, 2),
			new DFAState.PredPrediction(SemanticContext.NONE, 3),
		};
		assertEquals(1, ParserPredicateSupport.evalPurePrecedence(multi, 2, false));
		assertEquals(3, ParserPredicateSupport.evalPurePrecedence(multi, 6, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(multi, 5, true));
		DFAState.PredPrediction[] sameAlt = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p5, 2),
			new DFAState.PredPrediction(p2, 2),
		};
		assertEquals(2, ParserPredicateSupport.evalPurePrecedence(sameAlt, 2, true));
		DFAState.PredPrediction[] mixed = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p5, 1),
			new DFAState.PredPrediction(customIndep, 2),
		};
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(mixed, 6, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(mixed, 5, true));

		// isContextIndependent across all SemanticContext variants
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.NONE));
		assertTrue(ParserPredicateSupport.isContextIndependent(p2));
		assertTrue(ParserPredicateSupport.isContextIndependent(customIndep));
		assertFalse(ParserPredicateSupport.isContextIndependent(customDep));
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.and(p2, customIndep)));
		assertFalse(ParserPredicateSupport.isContextIndependent(SemanticContext.and(customIndep, customDep)));
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.or(p2, customIndep)));
		assertFalse(ParserPredicateSupport.isContextIndependent(SemanticContext.or(customIndep, customDep)));

		SemanticContext.Operator customOpTrue = new SemanticContext.Operator() {
			@Override public Collection<SemanticContext> getOperands() { return Collections.<SemanticContext>singletonList(customIndep); }
			@Override public <T> boolean eval(Recognizer<T, ?> parser, RuleContext outerContext) { return true; }
		};
		SemanticContext.Operator customOpFalse = new SemanticContext.Operator() {
			@Override public Collection<SemanticContext> getOperands() { return Collections.<SemanticContext>singletonList(customDep); }
			@Override public <T> boolean eval(Recognizer<T, ?> parser, RuleContext outerContext) { return false; }
		};
		SemanticContext customOpaque = new SemanticContext() {
			@Override public <T> boolean eval(Recognizer<T, ?> parser, RuleContext outerContext) { return true; }
		};
		assertTrue(ParserPredicateSupport.isContextIndependent(customOpTrue));
		assertFalse(ParserPredicateSupport.isContextIndependent(customOpFalse));
		assertFalse(ParserPredicateSupport.isContextIndependent(customOpaque));

		// evalWithMemo null-memo/parser, Predicate, AND, OR
		ATN atn = buildLeftRecursiveExprAtn(false, false, false, false, false, false);
		DummyParser parser = new DummyParser(streamOf(TOK_ID), atn);
		ParserRuleContext ctx = new ParserRuleContext();
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		assertTrue(ParserPredicateSupport.evalWithMemo(null, customOpaque, ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, customIndep, ctx, null));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, customIndep, ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, customDep, ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.and(customIndep, customDep), ctx, memo));
		parser.pushPrec(2);
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.and(customIndep, p2), ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.or(customDep, customIndep), ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.or(customDep, customOpaque), ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.or(customDep, customOpFalse), ctx, memo));

		// getPredsForAmbigAlts & getPredicatePredictions
		ATNConfigSet configs = new ATNConfigSet();
		ATNState st = atn.states.get(0);
		configs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, p2));
		configs.add(ATNConfig.create(st, 2, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE));
		configs.add(ATNConfig.create(st, 3, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE));
		BitSet ambig = new BitSet();
		ambig.set(1);
		ambig.set(2);
		SemanticContext[] altToPred = ParserPredicateSupport.getPredsForAmbigAlts(ambig, configs, 3);
		assertNotNull(altToPred);
		DFAState.PredPrediction[] preds = ParserPredicateSupport.getPredicatePredictions(ambig, altToPred);
		assertNotNull(preds);
		assertEquals(2, preds.length);
		assertNull(ParserPredicateSupport.getPredicatePredictions(ambig,
			new SemanticContext[] { SemanticContext.NONE, SemanticContext.NONE, SemanticContext.NONE }));
	}

	@Test
	public void testRuntimePrecedenceLl1AndWarmProfilingMaxLookEventAlt() {
		ATN atn = buildLeftRecursiveExprAtn(false, false, false, false, false, false);
		atn.ensureLl1Dense(atn.decisionToDFA.length);
		atn.ensureStaticLl1Seeded();
		CommonTokenStream ts = streamOf(TOK_PLUS, TOK_ID, TOK_SEMI);
		DummyParser p = new DummyParser(ts, atn);
		p.pushPrec(2);
		assertEquals(2, p._defaultPrecedence());

		// ParserATNSimulator adaptivePredict & tryFastSll hit 0xFE -> probePrecedenceLl1
		ParserATNSimulator sim = p.getInterpreter();
		assertEquals(1, sim.adaptivePredict(ts, 0, null));
		assertEquals(1, sim.tryFastSll(ts, 0));
		assertEquals(1, sim.adaptivePredict(ts, 1, null));
		assertEquals(1, sim.tryFastSll(ts, 1));

		// 0xFE -> probePrecedenceLl1 miss on dec 1 at prec 3 on '+' (static entry is 0)
		// plus warm predicated DFA accept state hitting acceptFastSllPredicated pure-precedence fast path!
		DFA dfa1 = atn.decisionToDFA[1];
		DFAState predS0 = new DFAState(dfa1, new ATNConfigSet());
		DFAState predAccept = new DFAState(dfa1, new ATNConfigSet());
		predAccept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(ATN.INVALID_ALT_NUMBER));
		predAccept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(3), 2),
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

		// Exercise pushNewRecursionContext and unrollRecursionContexts (both buildParseTree=true & false fast path)
		ParserRuleContext recParent = new ParserRuleContext();
		p.setContext(recParent);
		p.enterRecursionRule(new ParserRuleContext(recParent, 0), 0, 0, 0);
		p.pushNewRecursionContext(new ParserRuleContext(recParent, 0), 0, 0);
		p.unrollRecursionContexts(recParent);
		assertSame(recParent, p.getContext());

		p.setBuildParseTree(false);
		p.enterRecursionRule(new ParserRuleContext(recParent, 0), 0, 0, 0);
		p.unrollRecursionContexts(recParent);
		assertSame(recParent, p.getContext());
		p.setBuildParseTree(true);

		// Overridden precpred disables _defaultPrecedence() fast path
		PrecpredOverrideParser ov = new PrecpredOverrideParser(streamOf(TOK_PLUS, TOK_ID, TOK_SEMI), atn);
		assertEquals(Integer.MIN_VALUE, ov._defaultPrecedence());

		// Negative precedence on stack returns Integer.MIN_VALUE
		p.pushPrec(-5);
		assertEquals(Integer.MIN_VALUE, p._defaultPrecedence());
		p.popPrec();

		// ProfilingATNSimulator pure-precedence warm profiling (1-token & multi-token)
		CommonTokenStream profTs = streamOf(TOK_STAR, TOK_ID, TOK_SEMI);
		DummyParser profParser = new DummyParser(profTs, atn);
		profParser.pushPrec(3);
		profParser.setProfile(true);
		ProfilingATNSimulator profSim = (ProfilingATNSimulator) profParser.getInterpreter();
		profSim.setPredictionMode(PredictionMode.SLL);

		DFAState s0 = new DFAState(dfa1, new ATNConfigSet());
		DFAState accept = new DFAState(dfa1, new ATNConfigSet());
		accept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(ATN.INVALID_ALT_NUMBER));
		accept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(3), 2),
		};
		s0.setTarget(TOK_STAR, accept);
		dfa1.s0.set(s0);

		DFAState mid = new DFAState(dfa1, new ATNConfigSet());
		DFAState accept2 = new DFAState(dfa1, new ATNConfigSet());
		accept2.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(ATN.INVALID_ALT_NUMBER));
		accept2.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(2), 1),
		};
		s0.setTarget(TOK_PLUS, mid);
		mid.setTarget(TOK_ID, accept2);

		profTs.LA(1);
		assertEquals(2, profSim.adaptivePredict(profTs, 1, null));
		DecisionInfo di = profSim.getDecisionInfo()[1];
		assertEquals(1L, di.invocations);
		assertEquals(1L, di.SLL_MaxLook);
		assertNotNull(di.SLL_MaxLookEvent);
		assertEquals(2, di.SLL_MaxLookEvent.predictedAlt);

		CommonTokenStream profTs2 = streamOf(TOK_PLUS, TOK_ID, TOK_SEMI);
		profParser.setInputStream(profTs2);
		profParser.pushPrec(2);
		profTs2.LA(1);
		assertEquals(1, profSim.adaptivePredict(profTs2, 1, null));
		assertEquals(2L, di.invocations);
		assertEquals(2L, di.SLL_MaxLook);
		assertEquals(1, di.SLL_MaxLookEvent.predictedAlt);

		// ATNCacheSupport.getOrCreateLexerPredEdgeTable cache-hit and stale-epoch branches
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState mode0 = new TokensStartState();
		lexAtn.addState(mode0);
		lexAtn.modeToStartState.add(mode0);
		initDfas(lexAtn);
		DFA modeDfa = lexAtn.modeToDFA[0];
		int ep = modeDfa.getClearEpoch();
		DFAState lds0 = new DFAState(modeDfa.getEmptyEdgeMap(), modeDfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		LexerPredEdgeTable t1 = ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, lds0, ep);
		LexerPredEdgeTable t2 = ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, lds0, ep);
		assertSame(t1, t2);
		LexerPredEdgeTable stale = ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, lds0, ep - 1);
		assertNotSame(t1, stale);

		// Exercise Parser._setRecStop() without and with prior consume
		DummyParser stopParser = new DummyParser(streamOf(TOK_ID, TOK_PLUS), atn);
		stopParser.exerciseSetRecStop(false);
		assertNull(stopParser.getContext().stop);
		stopParser.exerciseSetRecStop(true);
		assertNotNull(stopParser.getContext().stop);
		assertEquals(TOK_ID, stopParser.getContext().stop.getType());
	}
}
