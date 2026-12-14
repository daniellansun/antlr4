/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for arena-backed {@link MSLLParserInterpreter},
 * {@link MSLLResult}, {@link ConflictDeathTrace}, CoStar++
 * {@link PureSemanticSpec}, and unified {@link ParserInterpreter}.
 */
public class TestMSLLParserInterpreter {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;
	private static final int T_INT = 4;
	private static final int T_PLUS = 5;
	private static final int T_STAR = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", null, "'+'", "'*'" },
		new String[] { null, "A", "B", "C", "INT", "PLUS", "STAR" });

	private static void finalizeAtn(ATN atn) {
		atn.clearDFA();
		atn.getStaticSummary();
	}

	/**
	 * Builds: s : (A B | A C) EOF ; (multi-token lookahead conflict that forks and prunes one branch).
	 */
	private static ATN buildForkAndPruneAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a1b = new BasicState(); a1b.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2c = new BasicState(); a2c.ruleIndex = 0;
		for (ATNState s : new ATNState[] { start, stop, dec, end, a1, a1b, a2, a2c }) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(a1b, T_A));
		a1b.addTransition(new AtomTransition(end, T_B));
		a2.addTransition(new AtomTransition(a2c, T_A));
		a2c.addTransition(new AtomTransition(end, T_C));
		end.addTransition(new AtomTransition(stop, Token.EOF));
		finalizeAtn(atn);
		return atn;
	}

	/**
	 * Builds ambiguous grammar: s : p1 | p2 ; p1 : A B ; p2 : A B ;
	 */
	private static ATN buildAmbiguousAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState sStart = new RuleStartState(); sStart.ruleIndex = 0;
		RuleStopState sStop = new RuleStopState(); sStop.ruleIndex = 0; sStart.stopState = sStop;
		RuleStartState p1Start = new RuleStartState(); p1Start.ruleIndex = 1;
		RuleStopState p1Stop = new RuleStopState(); p1Stop.ruleIndex = 1; p1Start.stopState = p1Stop;
		RuleStartState p2Start = new RuleStartState(); p2Start.ruleIndex = 2;
		RuleStopState p2Stop = new RuleStopState(); p2Stop.ruleIndex = 2; p2Start.stopState = p2Stop;

		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState c1 = new BasicState(); c1.ruleIndex = 0;
		BasicState c2 = new BasicState(); c2.ruleIndex = 0;
		BasicState p1Mid = new BasicState(); p1Mid.ruleIndex = 1;
		BasicState p2Mid = new BasicState(); p2Mid.ruleIndex = 2;

		for (ATNState s : new ATNState[] {
			sStart, sStop, p1Start, p1Stop, p2Start, p2Stop, dec, end, c1, c2, p1Mid, p2Mid
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { sStart, p1Start, p2Start };
		atn.ruleToStopState = new RuleStopState[] { sStop, p1Stop, p2Stop };
		atn.defineDecisionState(dec);

		sStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(c1));
		dec.addTransition(new EpsilonTransition(c2));
		c1.addTransition(new RuleTransition(p1Start, 1, 0, end));
		c2.addTransition(new RuleTransition(p2Start, 2, 0, end));
		end.addTransition(new AtomTransition(sStop, Token.EOF));

		p1Start.addTransition(new AtomTransition(p1Mid, T_A));
		p1Mid.addTransition(new AtomTransition(p1Stop, T_B));
		p2Start.addTransition(new AtomTransition(p2Mid, T_A));
		p2Mid.addTransition(new AtomTransition(p2Stop, T_B));
		finalizeAtn(atn);
		return atn;
	}

	/**
	 * Builds left-recursive precedence expression ATN:
	 *   e[p] : INT ( {3 >= p}? '*' e[4] | {2 >= p}? '+' e[3] )* ;
	 */
	private static ATN buildPrecedenceExprAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0; start.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicState afterInt = new BasicState(); afterInt.ruleIndex = 0;
		StarLoopEntryState loopEntry = new StarLoopEntryState(); loopEntry.ruleIndex = 0; loopEntry.precedenceRuleDecision = true;
		StarBlockStartState starStart = new StarBlockStartState(); starStart.ruleIndex = 0;
		BlockEndState starEnd = new BlockEndState(); starEnd.ruleIndex = 0; starStart.endState = starEnd;
		StarLoopbackState loopback = new StarLoopbackState(); loopback.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 0; loopEnd.loopBackState = loopback;
		loopEntry.loopBackState = loopback;

		BasicState altMul = new BasicState(); altMul.ruleIndex = 0;
		BasicState mulTok = new BasicState(); mulTok.ruleIndex = 0;
		BasicState mulRhs = new BasicState(); mulRhs.ruleIndex = 0;
		BasicState altAdd = new BasicState(); altAdd.ruleIndex = 0;
		BasicState addTok = new BasicState(); addTok.ruleIndex = 0;
		BasicState addRhs = new BasicState(); addRhs.ruleIndex = 0;

		for (ATNState s : new ATNState[] {
			start, stop, afterInt, loopEntry, starStart, starEnd, loopback, loopEnd,
			altMul, mulTok, mulRhs, altAdd, addTok, addRhs
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(loopEntry);
		atn.defineDecisionState(starStart);

		start.addTransition(new AtomTransition(afterInt, T_INT));
		afterInt.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(starStart));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		starStart.addTransition(new EpsilonTransition(altMul));
		starStart.addTransition(new EpsilonTransition(altAdd));
		altMul.addTransition(new PrecedencePredicateTransition(mulTok, 3));
		mulTok.addTransition(new AtomTransition(mulRhs, T_STAR));
		mulRhs.addTransition(new RuleTransition(start, 0, 4, starEnd));
		altAdd.addTransition(new PrecedencePredicateTransition(addTok, 2));
		addTok.addTransition(new AtomTransition(addRhs, T_PLUS));
		addRhs.addTransition(new RuleTransition(start, 0, 3, starEnd));
		starEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(stop));
		finalizeAtn(atn);
		return atn;
	}

	@Test
	public void testDeterministicForkPruningAndConflictDeathTrace() {
		ATN atn = buildForkAndPruneAtn();
		CommonTokenStream input = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_C, "c"))));
		MSLLParserInterpreter interp = new MSLLParserInterpreter("Fork.g4", VOCAB,
			Collections.singletonList("s"), atn, input);
		assertEquals("Fork.g4", interp.getGrammarFileName());
		assertSame(VOCAB, interp.getVocabulary());
		assertSame(atn, interp.getATN());
		assertEquals(1, interp.getRuleNames().length);

		// Invalid maxActiveStacks rejected
		try {
			interp.setMaxActiveStacks(0);
			fail("Expected IllegalArgumentException for maxActiveStacks < 1");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		interp.setMaxActiveStacks(64);
		assertEquals(64, interp.getMaxActiveStacks());

		MSLLResult<Void> res = interp.parse(0);
		assertTrue(res.isSuccess());
		assertFalse(res.isAmbiguous());
		assertEquals(1, res.getTrees().size());
		assertTrue(res.getTotalForks() >= 1);
		assertTrue(res.getMaxActiveStacks() >= 2);
		assertTrue(res.getArenaEventCount() > 0);
		assertEquals("(s a c EOF)", res.getTrees().get(0).toStringTree(Arrays.asList("s")));

		// Alt 1 (A B) must have produced a ConflictDeathTrace when encountering 'c'
		assertFalse(res.getConflictDeathTraces().isEmpty());
		ConflictDeathTrace trace = res.getConflictDeathTraces().get(0);
		assertEquals(0, trace.getDecision());
		assertEquals(0, trace.getRuleIndex());
		assertEquals(1, trace.getAlt());
		assertEquals(0, trace.getForkTokenIndex());
		assertEquals(1, trace.getDeathTokenIndex());
		assertNotNull(trace.getOffendingToken());
		assertEquals("c", trace.getOffendingToken().getText());
		assertNotNull(trace.getReason());
		assertTrue(trace.toString().contains("ConflictDeathTrace"));
	}

	@Test
	public void testAmbiguityDiscoveryAndCoStarPlusPureSemanticValidation() {
		ATN atn = buildAmbiguousAtn();
		List<String> rules = Arrays.asList("s", "p1", "p2");
		CommonTokenStream input = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLParserInterpreter interp = new MSLLParserInterpreter("Amb.g4", VOCAB, rules, atn, input);

		// Without semantic filter: both ambiguous trees survive in declaration order (p1 then p2)
		MSLLResult<Void> amb = interp.parse(0);
		assertTrue(amb.isSuccess());
		assertTrue(amb.isAmbiguous());
		assertEquals(2, amb.getTrees().size());
		assertEquals("(s (p1 a b) EOF)", amb.getTrees().get(0).toStringTree(rules));
		assertEquals("(s (p2 a b) EOF)", amb.getTrees().get(1).toStringTree(rules));

		// With PureSemanticSpec rejecting rule p1 (ruleIndex == 1): only p2 survives and reduces to "P2:ab"
		input.seek(0);
		MSLLResult<String> validated = interp.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override
			public String onTerminal(Token token) {
				return token.getType() == Token.EOF ? "" : token.getText();
			}
			@Override
			public boolean validateAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				return ruleIndex != 1;
			}
			@Override
			public String reduceAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				StringBuilder sb = new StringBuilder();
				if (ruleIndex == 2) {
					sb.append("P2:");
				}
				for (String v : childValues) {
					sb.append(v);
				}
				return sb.toString();
			}
		});
		assertTrue(validated.isSuccess());
		assertFalse(validated.isAmbiguous());
		assertEquals(1, validated.getTrees().size());
		assertEquals(Collections.singletonList("P2:ab"), validated.getValues());
	}

	@Test
	public void testLeftRecursivePrecedenceAndParserInterpreterUnifiedLoopAndPureEval() {
		ATN atn = buildPrecedenceExprAtn();
		List<String> rules = Collections.singletonList("e");
		List<Token> exprTokens = Arrays.<Token>asList(
			new CommonToken(T_INT, "1"),
			new CommonToken(T_PLUS, "+"),
			new CommonToken(T_INT, "2"),
			new CommonToken(T_STAR, "*"),
			new CommonToken(T_INT, "3"));

		// 1. MSLLParserInterpreter handles ANTLR4 precedence left recursion natively
		CommonTokenStream msllStream = new CommonTokenStream(new ListTokenSource(exprTokens));
		MSLLParserInterpreter msll = new MSLLParserInterpreter("Expr.g4", VOCAB, rules, atn, msllStream);
		MSLLResult<Integer> msllEval = msll.parseAndEvaluate(0, new PureSemanticSpec<Integer>() {
			@Override
			public Integer onTerminal(Token token) {
				return token.getType() == T_INT ? Integer.valueOf(token.getText()) : null;
			}
			@Override
			public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
				if (childValues.size() == 1) {
					return childValues.get(0);
				}
				int left = childValues.get(0);
				int right = childValues.get(2);
				return tokens.get(0).getType() == T_STAR ? left * right : left + right;
			}
		});
		assertTrue(msllEval.isSuccess());
		assertFalse(msllEval.isAmbiguous());
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", msllEval.getTrees().get(0).toStringTree(rules));
		assertEquals(Integer.valueOf(7), msllEval.getValues().get(0));

		// 2. Unified ParserInterpreter (base AND subclass) produces identical parse tree and PureSemanticSpec value
		CommonTokenStream piStream = new CommonTokenStream(new ListTokenSource(exprTokens));
		ParserInterpreter pi = new ParserInterpreter("Expr.g4", VOCAB, rules, atn, piStream);
		ParserRuleContext piTree = pi.parse(0);
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", piTree.toStringTree(rules));

		piStream.seek(0);
		pi.reset();
		Integer piVal = pi.parseAndEvaluate(0, new PureSemanticSpec<Integer>() {
			@Override
			public Integer onTerminal(Token token) {
				return token.getType() == T_INT ? Integer.valueOf(token.getText()) : null;
			}
			@Override
			public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
				if (childValues.size() == 1) {
					return childValues.get(0);
				}
				int left = childValues.get(0);
				int right = childValues.get(2);
				return tokens.get(0).getType() == T_STAR ? left * right : left + right;
			}
		});
		assertEquals(Integer.valueOf(7), piVal);

		// Subclass overriding visitDecisionState exercises hook-flag slow dispatch transparently
		final int[] decisionVisits = new int[1];
		CommonTokenStream subStream = new CommonTokenStream(new ListTokenSource(exprTokens));
		ParserInterpreter subPi = new ParserInterpreter("Expr.g4", VOCAB, rules, atn, subStream) {
			@Override
			protected int visitDecisionState(DecisionState p) {
				decisionVisits[0]++;
				return super.visitDecisionState(p);
			}
		};
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", subPi.parse(0).toStringTree(rules));
		assertTrue(decisionVisits[0] > 0);
	}

	@Test
	public void testTrailingInputPrefixReductionIsNotSuccess() {
		// Grammar: s : A ; (no explicit EOF alternative)
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new AtomTransition(stop, T_A));
		finalizeAtn(atn);

		// Trailing token B after matching A -> NOT success, unforked root death trace recorded at index 1
		CommonTokenStream trailing = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLParserInterpreter interp = new MSLLParserInterpreter("Prefix.g4", VOCAB,
			Collections.singletonList("s"), atn, trailing);
		MSLLResult<Void> failRes = interp.parse(0);
		assertFalse("Prefix reduction with trailing token B must not succeed", failRes.isSuccess());
		assertFalse(failRes.isTruncated());
		assertTrue(failRes.getTrees().isEmpty());
		assertEquals(1, failRes.getConflictDeathTraces().size());
		ConflictDeathTrace rootDeath = failRes.getFarthestDeathTrace();
		assertNotNull(rootDeath);
		assertEquals(-1, rootDeath.getDecision());
		assertEquals(1, rootDeath.getDeathTokenIndex());
		assertNotNull(rootDeath.getOffendingToken());
		assertEquals("b", rootDeath.getOffendingToken().getText());
		assertTrue(rootDeath.getReason().contains("EOF"));

		// Exact input A (no EOF alt in grammar, LT(1) == EOF) -> succeeds
		CommonTokenStream exact = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> okRes = new MSLLParserInterpreter("Prefix.g4", VOCAB,
			Collections.singletonList("s"), atn, exact).parse(0);
		assertTrue(okRes.isSuccess());
		assertEquals(1, okRes.getTrees().size());
		assertEquals("(s a)", okRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// Empty rule s : ; succeeds on empty input and fails on non-empty input
		ATN emptyAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState eStart = new RuleStartState(); eStart.ruleIndex = 0;
		RuleStopState eStop = new RuleStopState(); eStop.ruleIndex = 0;
		eStart.stopState = eStop;
		emptyAtn.addState(eStart);
		emptyAtn.addState(eStop);
		emptyAtn.ruleToStartState = new RuleStartState[] { eStart };
		emptyAtn.ruleToStopState = new RuleStopState[] { eStop };
		eStart.addTransition(new EpsilonTransition(eStop));
		finalizeAtn(emptyAtn);

		CommonTokenStream noToks = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		MSLLResult<Void> emptyOk = new MSLLParserInterpreter("Empty.g4", VOCAB,
			Collections.singletonList("s"), emptyAtn, noToks).parse(0);
		assertTrue(emptyOk.isSuccess());
		assertEquals("s", emptyOk.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		CommonTokenStream oneTok = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> emptyFail = new MSLLParserInterpreter("Empty.g4", VOCAB,
			Collections.singletonList("s"), emptyAtn, oneTok).parse(0);
		assertFalse(emptyFail.isSuccess());
		assertNotNull(emptyFail.getFarthestDeathTrace());
		assertEquals(0, emptyFail.getFarthestDeathTrace().getDeathTokenIndex());

		// s : A | A B ; on input A B -> alt 1 prefix pruned at B, alt 2 survives uniquely
		ATN prefixVsFull = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState ps = new RuleStartState(); ps.ruleIndex = 0;
		RuleStopState pe = new RuleStopState(); pe.ruleIndex = 0;
		ps.stopState = pe;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2b = new BasicState(); a2b.ruleIndex = 0;
		for (ATNState st : new ATNState[] { ps, pe, dec, end, a1, a2, a2b }) {
			prefixVsFull.addState(st);
		}
		prefixVsFull.ruleToStartState = new RuleStartState[] { ps };
		prefixVsFull.ruleToStopState = new RuleStopState[] { pe };
		prefixVsFull.defineDecisionState(dec);
		ps.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, T_A));
		a2.addTransition(new AtomTransition(a2b, T_A));
		a2b.addTransition(new AtomTransition(end, T_B));
		end.addTransition(new EpsilonTransition(pe));
		finalizeAtn(prefixVsFull);

		CommonTokenStream ab = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLResult<Void> pfRes = new MSLLParserInterpreter("PF.g4", VOCAB,
			Collections.singletonList("s"), prefixVsFull, ab).parse(0);
		assertTrue(pfRes.isSuccess());
		assertFalse(pfRes.isAmbiguous());
		assertEquals("(s a b)", pfRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));
		assertFalse(pfRes.getConflictDeathTraces().isEmpty());
		assertEquals(1, pfRes.getConflictDeathTraces().get(0).getAlt());
		assertEquals(1, pfRes.getConflictDeathTraces().get(0).getDeathTokenIndex());
	}

	@Test
	public void testMaxActiveStacksTruncationForcesFailure() {
		// 1. Ambiguous grammar with maxActiveStacks == 1 drops alt 1 while alt 2 still completes
		ATN atn = buildAmbiguousAtn();
		List<String> rules = Arrays.asList("s", "p1", "p2");
		CommonTokenStream input = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLParserInterpreter interp = new MSLLParserInterpreter("Cap.g4", VOCAB, rules, atn, input);
		interp.setMaxActiveStacks(1);
		MSLLResult<Void> res = interp.parse(0);
		assertTrue("Cap drop must set truncated=true", res.isTruncated());
		assertFalse("Truncated parse must never report isSuccess()=true", res.isSuccess());
		assertEquals("Completed tree remains available for debugging", 1, res.getTrees().size());
		boolean sawCapTrace = false;
		for (ConflictDeathTrace t : res.getConflictDeathTraces()) {
			if (t.getReason().contains("maxActiveStacks")) {
				sawCapTrace = true;
			}
		}
		assertTrue("Expected maxActiveStacks death trace", sawCapTrace);

		// 2. Cap drop inside expandEofCompletions also marks truncated and forces isSuccess() == false
		ATN eofForkAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicState afterEof = new BasicState(); afterEof.ruleIndex = 0;
		BasicState b1 = new BasicState(); b1.ruleIndex = 0;
		BasicState b2 = new BasicState(); b2.ruleIndex = 0;
		BasicState b3 = new BasicState(); b3.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, afterA, afterEof, b1, b2, b3 }) {
			eofForkAtn.addState(st);
		}
		eofForkAtn.ruleToStartState = new RuleStartState[] { start };
		eofForkAtn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new AtomTransition(afterA, T_A));
		afterA.addTransition(new AtomTransition(afterEof, Token.EOF));
		afterEof.addTransition(new EpsilonTransition(b1));
		afterEof.addTransition(new EpsilonTransition(b2));
		afterEof.addTransition(new EpsilonTransition(b3));
		b1.addTransition(new EpsilonTransition(stop));
		b2.addTransition(new EpsilonTransition(stop));
		b3.addTransition(new EpsilonTransition(stop));
		finalizeAtn(eofForkAtn);

		CommonTokenStream eofIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLParserInterpreter eofInterp = new MSLLParserInterpreter("EofCap.g4", VOCAB,
			Collections.singletonList("s"), eofForkAtn, eofIn);
		eofInterp.setMaxActiveStacks(1);
		MSLLResult<Void> eofRes = eofInterp.parse(0);
		assertTrue("Cap drop during EOF completion must set truncated=true", eofRes.isTruncated());
		assertFalse("Truncated EOF completion must not report success", eofRes.isSuccess());
	}

	@Test
	public void testPredicateGateRefusalExplicitEvaluatorAndActionSkipping() {
		// 1. Grammar with semantic predicate: s : {p0}? p1 | p2 ; p1 : A ; p2 : A ;
		ATN predAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		RuleStartState p1Start = new RuleStartState(); p1Start.ruleIndex = 1;
		RuleStopState p1Stop = new RuleStopState(); p1Stop.ruleIndex = 1;
		p1Start.stopState = p1Stop;
		RuleStartState p2Start = new RuleStartState(); p2Start.ruleIndex = 2;
		RuleStopState p2Stop = new RuleStopState(); p2Stop.ruleIndex = 2;
		p2Start.stopState = p2Stop;

		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState alt1Pred = new BasicState(); alt1Pred.ruleIndex = 0;
		BasicState alt1Call = new BasicState(); alt1Call.ruleIndex = 0;
		BasicState alt2Call = new BasicState(); alt2Call.ruleIndex = 0;
		for (ATNState st : new ATNState[] {
			start, stop, p1Start, p1Stop, p2Start, p2Stop, dec, end, alt1Pred, alt1Call, alt2Call
		}) {
			predAtn.addState(st);
		}
		predAtn.ruleToStartState = new RuleStartState[] { start, p1Start, p2Start };
		predAtn.ruleToStopState = new RuleStopState[] { stop, p1Stop, p2Stop };
		predAtn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1Pred));
		dec.addTransition(new EpsilonTransition(alt2Call));
		alt1Pred.addTransition(new PredicateTransition(alt1Call, 0, 0, false));
		alt1Call.addTransition(new RuleTransition(p1Start, 1, 0, end));
		alt2Call.addTransition(new RuleTransition(p2Start, 2, 0, end));
		end.addTransition(new EpsilonTransition(stop));
		p1Start.addTransition(new AtomTransition(p1Stop, T_A));
		p2Start.addTransition(new AtomTransition(p2Stop, T_A));
		finalizeAtn(predAtn);

		List<String> predRules = Arrays.asList("s", "p1", "p2");

		// Without evaluator -> refused upfront, distinct reason, no trees
		CommonTokenStream in1 = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLParserInterpreter interp = new MSLLParserInterpreter("Pred.g4", VOCAB, predRules, predAtn, in1);
		MSLLResult<Void> refused = interp.parse(0);
		assertFalse(refused.isSuccess());
		assertFalse(refused.isTruncated());
		assertTrue(refused.getTrees().isEmpty());
		assertEquals(1, refused.getConflictDeathTraces().size());
		assertEquals("semantic predicate not supported", refused.getConflictDeathTraces().get(0).getReason());
		assertSame(refused.getConflictDeathTraces().get(0), refused.getFarthestDeathTrace());
		assertEquals("Refusal must not consume input", 0, in1.index());

		// With explicit evaluator returning false -> kills only alt 1 (p1), alt 2 (p2) survives uniquely
		MSLLResult<Void> evalFalse = interp.parse(0, new MSLLParserInterpreter.PredicateEvaluator() {
			@Override
			public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
				return false;
			}
		});
		assertTrue(evalFalse.isSuccess());
		assertFalse(evalFalse.isAmbiguous());
		assertEquals(1, evalFalse.getTrees().size());
		assertEquals("(s (p2 a))", evalFalse.getTrees().get(0).toStringTree(predRules));
		assertFalse(evalFalse.getConflictDeathTraces().isEmpty());
		assertTrue(evalFalse.getConflictDeathTraces().get(0).getReason().contains("semantic predicate rejected"));

		// With explicit evaluator returning true -> both alternatives survive
		in1.seek(0);
		MSLLResult<String> evalTrue = interp.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override
			public String onTerminal(Token token) {
				return token.getText();
			}
			@Override
			public String reduceAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				if (ruleIndex == 1) return "p1:" + childValues.get(0);
				if (ruleIndex == 2) return "p2:" + childValues.get(0);
				return childValues.get(0);
			}
		}, new MSLLParserInterpreter.PredicateEvaluator() {
			@Override
			public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
				return true;
			}
		});
		assertTrue(evalTrue.isSuccess());
		assertTrue(evalTrue.isAmbiguous());
		assertEquals(Arrays.asList("p1:a", "p2:a"), evalTrue.getValues());

		// 2. Predicate reached inside expandEofCompletions (after explicit EOF atom)
		ATN eofPredAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState es = new RuleStartState(); es.ruleIndex = 0;
		RuleStopState ee = new RuleStopState(); ee.ruleIndex = 0;
		es.stopState = ee;
		BasicState ea = new BasicState(); ea.ruleIndex = 0;
		BasicState eofAfter = new BasicState(); eofAfter.ruleIndex = 0;
		for (ATNState st : new ATNState[] { es, ee, ea, eofAfter }) {
			eofPredAtn.addState(st);
		}
		eofPredAtn.ruleToStartState = new RuleStartState[] { es };
		eofPredAtn.ruleToStopState = new RuleStopState[] { ee };
		es.addTransition(new AtomTransition(ea, T_A));
		ea.addTransition(new AtomTransition(eofAfter, Token.EOF));
		eofAfter.addTransition(new PredicateTransition(ee, 0, 0, false));
		finalizeAtn(eofPredAtn);

		CommonTokenStream eofIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLParserInterpreter eofInterp = new MSLLParserInterpreter("EofPred.g4", VOCAB,
			Collections.singletonList("s"), eofPredAtn, eofIn);
		assertFalse(eofInterp.parse(0).isSuccess());
		MSLLResult<Void> eofPredFalse = eofInterp.parse(0, new MSLLParserInterpreter.PredicateEvaluator() {
			@Override
			public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
				return false;
			}
		});
		assertFalse(eofPredFalse.isSuccess());
		assertTrue(eofPredFalse.getTrees().isEmpty());
		assertTrue(eofPredFalse.getConflictDeathTraces().get(0).getReason().contains("semantic predicate rejected at EOF"));

		eofIn.seek(0);
		MSLLResult<Void> eofPredTrue = eofInterp.parse(0, new MSLLParserInterpreter.PredicateEvaluator() {
			@Override
			public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
				return true;
			}
		});
		assertTrue(eofPredTrue.isSuccess());
		assertEquals(1, eofPredTrue.getTrees().size());

		// 3. Grammar with ACTION transitions (no predicates) is NOT refused; actions are skipped
		ATN actAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState as = new RuleStartState(); as.ruleIndex = 0;
		RuleStopState ae = new RuleStopState(); ae.ruleIndex = 0;
		as.stopState = ae;
		BasicState aMid1 = new BasicState(); aMid1.ruleIndex = 0;
		BasicState aMid2 = new BasicState(); aMid2.ruleIndex = 0;
		BasicState aAfterEof = new BasicState(); aAfterEof.ruleIndex = 0;
		for (ATNState st : new ATNState[] { as, ae, aMid1, aMid2, aAfterEof }) {
			actAtn.addState(st);
		}
		actAtn.ruleToStartState = new RuleStartState[] { as };
		actAtn.ruleToStopState = new RuleStopState[] { ae };
		as.addTransition(new AtomTransition(aMid1, T_A));
		aMid1.addTransition(new ActionTransition(aMid2, 0, 0, false));
		aMid2.addTransition(new AtomTransition(aAfterEof, Token.EOF));
		aAfterEof.addTransition(new ActionTransition(ae, 0, 1, false));
		finalizeAtn(actAtn);

		CommonTokenStream actIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> actRes = new MSLLParserInterpreter("Act.g4", VOCAB,
			Collections.singletonList("s"), actAtn, actIn).parse(0);
		assertTrue("ACTION transitions must be skipped without refusing the grammar", actRes.isSuccess());
		assertEquals("(s a EOF)", actRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));
	}

	@Test
	public void testHighRuleIndexLeftRecursionSpineBitSet() {
		// 70-rule grammar where rule 64 is directly left-recursive through epsilon (r64 : r64 | A),
		// rule 65/66 are mutually left-recursive (r65 : r66 | A; r66 : r65), and rule 67 is a pure cycle (r67 : r67).
		final int numRules = 70;
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState[] starts = new RuleStartState[numRules];
		RuleStopState[] stops = new RuleStopState[numRules];
		List<String> names = new ArrayList<String>(numRules);
		for (int i = 0; i < numRules; i++) {
			starts[i] = new RuleStartState();
			starts[i].ruleIndex = i;
			stops[i] = new RuleStopState();
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
			names.add("r" + i);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// Dummy transitions for unused rules 2..63 and 68..69
		for (int i = 2; i < numRules; i++) {
			if (i == 64 || i == 65 || i == 66 || i == 67) {
				continue;
			}
			starts[i].addTransition(new EpsilonTransition(stops[i]));
		}

		// r0 : r64 ;
		starts[0].addTransition(new RuleTransition(starts[64], 64, 0, stops[0]));
		// r1 : r65 ;
		starts[1].addTransition(new RuleTransition(starts[65], 65, 0, stops[1]));

		// r64 : r64 | A ;
		BasicBlockStartState d64 = new BasicBlockStartState(); d64.ruleIndex = 64;
		BlockEndState e64 = new BlockEndState(); e64.ruleIndex = 64; d64.endState = e64;
		BasicState b64Rec = new BasicState(); b64Rec.ruleIndex = 64;
		BasicState b64Tok = new BasicState(); b64Tok.ruleIndex = 64;
		for (ATNState st : new ATNState[] { d64, e64, b64Rec, b64Tok }) {
			atn.addState(st);
		}
		atn.defineDecisionState(d64);
		starts[64].addTransition(new EpsilonTransition(d64));
		d64.addTransition(new EpsilonTransition(b64Rec));
		d64.addTransition(new EpsilonTransition(b64Tok));
		b64Rec.addTransition(new RuleTransition(starts[64], 64, 0, e64));
		b64Tok.addTransition(new AtomTransition(e64, T_A));
		e64.addTransition(new EpsilonTransition(stops[64]));

		// r65 : r66 | A ; r66 : r65 ;
		BasicBlockStartState d65 = new BasicBlockStartState(); d65.ruleIndex = 65;
		BlockEndState e65 = new BlockEndState(); e65.ruleIndex = 65; d65.endState = e65;
		BasicState b65Call = new BasicState(); b65Call.ruleIndex = 65;
		BasicState b65Tok = new BasicState(); b65Tok.ruleIndex = 65;
		for (ATNState st : new ATNState[] { d65, e65, b65Call, b65Tok }) {
			atn.addState(st);
		}
		atn.defineDecisionState(d65);
		starts[65].addTransition(new EpsilonTransition(d65));
		d65.addTransition(new EpsilonTransition(b65Call));
		d65.addTransition(new EpsilonTransition(b65Tok));
		b65Call.addTransition(new RuleTransition(starts[66], 66, 0, e65));
		b65Tok.addTransition(new AtomTransition(e65, T_A));
		e65.addTransition(new EpsilonTransition(stops[65]));
		starts[66].addTransition(new RuleTransition(starts[65], 65, 0, stops[66]));

		// r67 : r67 ; (pure unforked cycle at index >= 64)
		starts[67].addTransition(new RuleTransition(starts[67], 67, 0, stops[67]));
		finalizeAtn(atn);

		// Direct left recursion on rule 64 detected by BitSet spine
		CommonTokenStream in0 = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> r0 = new MSLLParserInterpreter("High70.g4", VOCAB, names, atn, in0).parse(0);
		assertTrue("Rule 64 epsilon left recursion must terminate and succeed via alt 2", r0.isSuccess());
		assertFalse(r0.isTruncated());
		assertEquals("(r0 (r64 a))", r0.getTrees().get(0).toStringTree(names));
		assertTrue(r0.getConflictDeathTraces().get(0).getReason().contains("left-recursive cycle"));

		// Mutual left recursion on rules 65 <-> 66 detected by BitSet spine
		CommonTokenStream in1 = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> r1 = new MSLLParserInterpreter("High70.g4", VOCAB, names, atn, in1).parse(1);
		assertTrue("Mutual rule 65/66 epsilon left recursion must terminate and succeed", r1.isSuccess());
		assertFalse(r1.isTruncated());
		assertEquals("(r1 (r65 a))", r1.getTrees().get(0).toStringTree(names));

		// Pure unforked cycle on rule 67 terminates cleanly and records root death trace
		CommonTokenStream in67 = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> r67 = new MSLLParserInterpreter("High70.g4", VOCAB, names, atn, in67).parse(67);
		assertFalse(r67.isSuccess());
		assertFalse(r67.isTruncated());
		assertNotNull(r67.getFarthestDeathTrace());
		assertEquals(-1, r67.getFarthestDeathTrace().getDecision());
		assertTrue(r67.getFarthestDeathTrace().getReason().contains("left-recursive cycle"));
	}

	@Test
	public void testPrecedenceSiblingFallthroughOnFailedGuard() {
		// Build caller c (rule 0) -> e[prec=2] '+' INT, where e (rule 1, precedence rule) has
		// StarLoopEntryState whose transition(0) is a direct PrecedencePredicateTransition(prec=1) -> '+'
		// and transition(1) exits the loop to caller c which consumes '+' INT.
		// Because StaticLL1Analyzer.computeStaticPrecedenceTables walks from transition(0).target
		// (past the direct PrecedencePredicateTransition) and eStop has no static caller edge to afterE,
		// summary.getStaticPrecedenceLl1Alt(loopEntry.decision, 2, T_PLUS) returns 1 even though
		// transition(0)'s guard (1 >= 2) fails at curPrec=2. MSLL must fall through to sibling alt 2.
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 0;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 0;
		cStart.stopState = cStop;
		BasicState afterE = new BasicState(); afterE.ruleIndex = 0;
		BasicState afterPlus = new BasicState(); afterPlus.ruleIndex = 0;

		RuleStartState eStart = new RuleStartState(); eStart.ruleIndex = 1; eStart.isPrecedenceRule = true;
		RuleStopState eStop = new RuleStopState(); eStop.ruleIndex = 1;
		eStart.stopState = eStop;
		BasicState afterInt = new BasicState(); afterInt.ruleIndex = 1;
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.ruleIndex = 1;
		loopEntry.precedenceRuleDecision = true;
		BasicState enterPlus = new BasicState(); enterPlus.ruleIndex = 1;
		BasicState enterRhs = new BasicState(); enterRhs.ruleIndex = 1;
		StarLoopbackState loopback = new StarLoopbackState(); loopback.ruleIndex = 1;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 1; loopEnd.loopBackState = loopback;
		loopEntry.loopBackState = loopback;

		for (ATNState st : new ATNState[] {
			cStart, cStop, afterE, afterPlus,
			eStart, eStop, afterInt, loopEntry, enterPlus, enterRhs, loopback, loopEnd
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { cStart, eStart };
		atn.ruleToStopState = new RuleStopState[] { cStop, eStop };
		atn.defineDecisionState(loopEntry);

		cStart.addTransition(new RuleTransition(eStart, 1, 2, afterE));
		afterE.addTransition(new AtomTransition(afterPlus, T_PLUS));
		afterPlus.addTransition(new AtomTransition(cStop, T_INT));

		eStart.addTransition(new AtomTransition(afterInt, T_INT));
		afterInt.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new PrecedencePredicateTransition(enterPlus, 1)); // alt 1: fails at curPrec == 2!
		loopEntry.addTransition(new EpsilonTransition(loopEnd));                 // alt 2: exits to caller c!
		enterPlus.addTransition(new AtomTransition(enterRhs, T_PLUS));
		enterRhs.addTransition(new RuleTransition(eStart, 1, 2, loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(eStop));
		finalizeAtn(atn);

		// Confirm precondition: static precedence table really did return alt 1 at prec=2 for '+'
		assertEquals(1, atn.getStaticSummary().getStaticPrecedenceLl1Alt(loopEntry.decision, 2, T_PLUS));

		CommonTokenStream input = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_INT, "1"),
			new CommonToken(T_PLUS, "+"),
			new CommonToken(T_INT, "2"))));
		List<String> rules = Arrays.asList("c", "e");
		MSLLResult<Void> res = new MSLLParserInterpreter("PrecFallthrough.g4", VOCAB, rules, atn, input).parse(0);
		assertTrue("Failed static precedence guard must fall through to untried sibling alt 2", res.isSuccess());
		assertFalse(res.isTruncated());
		assertEquals("(c (e 1) + 2)", res.getTrees().get(0).toStringTree(rules));
		assertFalse(res.getConflictDeathTraces().isEmpty());
		assertTrue(res.getConflictDeathTraces().get(0).getReason().contains("precedence 1 < 2"));
	}

	@Test
	public void testUnforkedRootFailuresAndFarthestDeathQueries() {
		// 1. Multi-branch failure at different distances: s : A B C | A D ; on input A B D
		//    Alt 2 dies at index 1 ('b'), alt 1 dies at index 2 ('d'). List order is NOT reordered.
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a1b = new BasicState(); a1b.ruleIndex = 0;
		BasicState a1c = new BasicState(); a1c.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2d = new BasicState(); a2d.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, a1, a1b, a1c, a2, a2d }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(a1b, T_A));
		a1b.addTransition(new AtomTransition(a1c, T_B));
		a1c.addTransition(new AtomTransition(end, T_C));
		a2.addTransition(new AtomTransition(a2d, T_A));
		a2d.addTransition(new AtomTransition(end, T_INT));
		end.addTransition(new EpsilonTransition(stop));
		finalizeAtn(atn);

		CommonTokenStream failIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"), new CommonToken(T_INT, "9"))));
		MSLLResult<Void> failRes = new MSLLParserInterpreter("Far.g4", VOCAB,
			Collections.singletonList("s"), atn, failIn).parse(0);
		assertFalse(failRes.isSuccess());
		assertEquals(2, failRes.getConflictDeathTraces().size());
		// Original encounter order preserved: alt 2 died first at index 1, alt 1 died second at index 2
		assertEquals(1, failRes.getConflictDeathTraces().get(0).getDeathTokenIndex());
		assertEquals(2, failRes.getConflictDeathTraces().get(1).getDeathTokenIndex());
		assertEquals(2, failRes.getFarthestDeathTrace().getDeathTokenIndex());
		assertEquals(1, failRes.getFarthestDeathTraces().size());
		assertSame(failRes.getConflictDeathTraces().get(1), failRes.getFarthestDeathTrace());

		// 2. Tied farthest deaths: both alt 1 and alt 2 fail at index 1 on input A PLUS
		CommonTokenStream tieIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_PLUS, "+"))));
		MSLLResult<Void> tieRes = new MSLLParserInterpreter("Far.g4", VOCAB,
			Collections.singletonList("s"), atn, tieIn).parse(0);
		assertFalse(tieRes.isSuccess());
		assertEquals(2, tieRes.getFarthestDeathTraces().size());
		assertEquals(1, tieRes.getFarthestDeathTrace().getDeathTokenIndex());

		// 3. Unforked root static LL(1) reject on unexpected leading token '+'
		CommonTokenStream staticRejectIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_PLUS, "+"))));
		MSLLResult<Void> staticRej = new MSLLParserInterpreter("Far.g4", VOCAB,
			Collections.singletonList("s"), atn, staticRejectIn).parse(0);
		assertFalse(staticRej.isSuccess());
		assertEquals(1, staticRej.getConflictDeathTraces().size());
		assertEquals(-1, staticRej.getFarthestDeathTrace().getDecision());
		assertTrue(staticRej.getFarthestDeathTrace().getReason().contains("no viable alternative"));

		// 4. Unforked root PureSemanticSpec rejection records trace with forkDecision == -1
		ATN singleAlt = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState s0 = new RuleStartState(); s0.ruleIndex = 0;
		RuleStopState s1 = new RuleStopState(); s1.ruleIndex = 0;
		s0.stopState = s1;
		singleAlt.addState(s0);
		singleAlt.addState(s1);
		singleAlt.ruleToStartState = new RuleStartState[] { s0 };
		singleAlt.ruleToStopState = new RuleStopState[] { s1 };
		s0.addTransition(new AtomTransition(s1, T_A));
		finalizeAtn(singleAlt);

		CommonTokenStream valIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<String> valRej = new MSLLParserInterpreter("ValRej.g4", VOCAB,
			Collections.singletonList("s"), singleAlt, valIn).parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token token) { return token.getText(); }
				@Override public boolean validateAlt(int r, int alt, List<String> vals, List<Token> toks) { return false; }
				@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) { return ""; }
			});
		assertFalse(valRej.isSuccess());
		assertEquals(1, valRej.getConflictDeathTraces().size());
		assertEquals(-1, valRej.getFarthestDeathTrace().getDecision());
		assertTrue(valRej.getFarthestDeathTrace().getReason().contains("PureSemanticSpec.validateAlt"));

		// 5. Legacy 6-arg MSLLResult constructor compatibility and empty farthest queries
		MSLLResult<Void> emptyResult = new MSLLResult<Void>(
			Collections.<ParserRuleContext>emptyList(),
			Collections.<Void>emptyList(),
			Collections.<ConflictDeathTrace>emptyList(),
			0, 0, 0);
		assertFalse(emptyResult.isSuccess());
		assertFalse(emptyResult.isTruncated());
		assertNull(emptyResult.getFarthestDeathTrace());
		assertTrue(emptyResult.getFarthestDeathTraces().isEmpty());
	}

	@Test
	public void testP16FiveComponentDuplicateStackMergeAndCollisionResistance() {
		// 1. End-to-end identical-derivation diamond (EOF epsilon diamond with identical treeEventHead):
		//    Previously branchId prevented merging and falsely produced 2 duplicate trees (isAmbiguous == true).
		//    Under P1.6, the two branches share (atnState, callSpine, precSpine, inputIndex, treeEventHead)
		//    and merge cleanly into 1 survivor.
		ATN diamondAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicState afterEof = new BasicState(); afterEof.ruleIndex = 0;
		BasicState left = new BasicState(); left.ruleIndex = 0;
		BasicState right = new BasicState(); right.ruleIndex = 0;
		BasicState join = new BasicState(); join.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, afterA, afterEof, left, right, join }) {
			diamondAtn.addState(st);
		}
		diamondAtn.ruleToStartState = new RuleStartState[] { start };
		diamondAtn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new AtomTransition(afterA, T_A));
		afterA.addTransition(new AtomTransition(afterEof, Token.EOF));
		afterEof.addTransition(new EpsilonTransition(left));
		afterEof.addTransition(new EpsilonTransition(right));
		left.addTransition(new EpsilonTransition(join));
		right.addTransition(new EpsilonTransition(join));
		join.addTransition(new EpsilonTransition(stop));
		finalizeAtn(diamondAtn);

		CommonTokenStream dIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> dRes = new MSLLParserInterpreter("EofDiamond.g4", VOCAB,
			Collections.singletonList("s"), diamondAtn, dIn).parse(0);
		assertTrue(dRes.isSuccess());
		assertFalse("Identical-derivation EOF diamond must merge to 1 non-ambiguous tree", dRes.isAmbiguous());
		assertEquals(1, dRes.getTrees().size());
		assertEquals("(s a EOF)", dRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// 2. End-to-end genuinely ambiguous diamond (s : p1 | p2 ; p1 : A B ; p2 : A B ;):
		//    Both stacks reach 'end' with identical (atnState, callSpine, precSpine, inputIndex)
		//    but distinct treeEventHead values -> MUST NOT merge, both trees survive, even when
		//    a PureSemanticSpec reduces both trees to the exact same semantic value!
		ATN ambAtn = buildAmbiguousAtn();
		List<String> ambRules = Arrays.asList("s", "p1", "p2");
		CommonTokenStream ambIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLResult<String> sameValRes = new MSLLParserInterpreter("AmbSameVal.g4", VOCAB, ambRules, ambAtn, ambIn)
			.parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token token) { return "const"; }
				@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) { return "SAME"; }
			});
		assertTrue(sameValRes.isSuccess());
		assertTrue("Distinct treeEventHead derivations must never merge even with identical semantic values",
			sameValRes.isAmbiguous());
		assertEquals(2, sameValRes.getTrees().size());
		assertEquals(Arrays.asList("SAME", "SAME"), sameValRes.getValues());
		assertEquals("(s (p1 a b) EOF)", sameValRes.getTrees().get(0).toStringTree(ambRules));
		assertEquals("(s (p2 a b) EOF)", sameValRes.getTrees().get(1).toStringTree(ambRules));

		// 3. Direct MsllEventArena structural spine equality + MsllStepMergeTable 5-component exactness
		//    and forced hash-collision resistance + rehash preservation.
		MsllEventArena arena = new MsllEventArena();
		arena.reset();

		int rootCallA = arena.pushCallFrame(-1, -1, 0, false, -1);
		int rootCallB = arena.pushCallFrame(-1, -1, 0, false, -1); // distinct slot, structurally equal!
		int childCallA1 = arena.pushCallFrame(rootCallA, 10, 1, false, 5);
		int childCallA2 = arena.pushCallFrame(rootCallB, 10, 1, false, 5); // distinct slot, structurally equal!
		int childCallDiffRet = arena.pushCallFrame(rootCallA, 11, 1, false, 5);
		int childCallDiffRule = arena.pushCallFrame(rootCallA, 10, 2, false, 5);
		int childCallDiffInv = arena.pushCallFrame(rootCallA, 10, 1, false, 6);
		int childCallDeeper = arena.pushCallFrame(childCallA1, 12, 2, false, 7);

		assertTrue(arena.callSpinesEqual(-1, -1));
		assertFalse(arena.callSpinesEqual(rootCallA, -1));
		assertFalse(arena.callSpinesEqual(-1, rootCallA));
		assertTrue(arena.callSpinesEqual(rootCallA, rootCallB));
		assertTrue(arena.callSpinesEqual(childCallA1, childCallA2));
		assertFalse(arena.callSpinesEqual(childCallA1, childCallDiffRet));
		assertFalse(arena.callSpinesEqual(childCallA1, childCallDiffRule));
		assertFalse(arena.callSpinesEqual(childCallA1, childCallDiffInv));
		assertFalse(arena.callSpinesEqual(childCallA1, childCallDeeper));

		int precRootA = arena.pushPrecFrame(-1, 0);
		int precRootB = arena.pushPrecFrame(-1, 0); // distinct slot, structurally equal!
		int precChildA1 = arena.pushPrecFrame(precRootA, 3);
		int precChildA2 = arena.pushPrecFrame(precRootB, 3); // distinct slot, structurally equal!
		int precChildDiff = arena.pushPrecFrame(precRootA, 4);
		int precDeeper = arena.pushPrecFrame(precChildA1, 5);

		assertTrue(arena.precSpinesEqual(-1, -1));
		assertFalse(arena.precSpinesEqual(precRootA, -1));
		assertFalse(arena.precSpinesEqual(-1, precRootA));
		assertTrue(arena.precSpinesEqual(precRootA, precRootB));
		assertTrue(arena.precSpinesEqual(precChildA1, precChildA2));
		assertFalse(arena.precSpinesEqual(precChildA1, precChildDiff));
		assertFalse(arena.precSpinesEqual(precChildA1, precDeeper));

		MsllStepMergeTable table = new MsllStepMergeTable(arena, 16);
		assertEquals(0, table.size());

		// Baseline entry
		assertTrue(table.addIfAbsent(7, childCallA1, precChildA1, 2, 100));
		assertEquals(1, table.size());
		// Exact duplicate with identical heads -> merged (false)
		assertFalse(table.addIfAbsent(7, childCallA1, precChildA1, 2, 100));
		// Structurally equal callSpine + precSpine in DIFFERENT arena slots -> merged (false)
		assertFalse(table.addIfAbsent(7, childCallA2, precChildA2, 2, 100));
		assertEquals(1, table.size());

		// Varying ANY SINGLE component of the 5-tuple MUST NOT merge (returns true):
		assertTrue("Different atnState must stay separate",
			table.addIfAbsent(8, childCallA1, precChildA1, 2, 100));
		assertTrue("Different callSpine must stay separate",
			table.addIfAbsent(7, childCallDiffRet, precChildA1, 2, 100));
		assertTrue("Different precSpine must stay separate",
			table.addIfAbsent(7, childCallA1, precChildDiff, 2, 100));
		assertTrue("Different inputIndex must stay separate",
			table.addIfAbsent(7, childCallA1, precChildA1, 3, 100));
		assertTrue("Different treeEventHead must stay separate",
			table.addIfAbsent(7, childCallA1, precChildA1, 2, 101));
		assertEquals(6, table.size());

		// Forced 100% hash collision resistance across all 5 components + table rehash (> 8 entries)
		table.clear();
		assertEquals(0, table.size());
		table.clear(); // idempotent empty clear
		final int fixedHash = 0x5A5A5A5A;
		assertTrue(table.addIfAbsentWithHash(fixedHash, 7, childCallA1, precChildA1, 2, 100));
		assertFalse("Equal 5-tuple under colliding hash still merges",
			table.addIfAbsentWithHash(fixedHash, 7, childCallA2, precChildA2, 2, 100));
		assertTrue("Colliding hash with different atnState must NOT merge",
			table.addIfAbsentWithHash(fixedHash, 9, childCallA1, precChildA1, 2, 100));
		assertTrue("Colliding hash with different callSpine must NOT merge",
			table.addIfAbsentWithHash(fixedHash, 7, childCallDiffRule, precChildA1, 2, 100));
		assertTrue("Colliding hash with different precSpine must NOT merge",
			table.addIfAbsentWithHash(fixedHash, 7, childCallA1, precChildDiff, 2, 100));
		assertTrue("Colliding hash with different inputIndex must NOT merge",
			table.addIfAbsentWithHash(fixedHash, 7, childCallA1, precChildA1, 4, 100));
		assertTrue("Colliding hash with different treeEventHead must NOT merge",
			table.addIfAbsentWithHash(fixedHash, 7, childCallA1, precChildA1, 2, 200));

		// Trigger rehash beyond initial capacity (16 -> 32 -> 64) and verify prior entries remain deduplicated
		for (int i = 0; i < 25; i++) {
			assertTrue(table.addIfAbsent(100 + i, childCallA1, precChildA1, i, 300 + i));
		}
		assertFalse("Pre-rehash entry must still deduplicate after rehash",
			table.addIfAbsentWithHash(fixedHash, 7, childCallA2, precChildA2, 2, 100));
		assertFalse("Post-rehash entry must deduplicate",
			table.addIfAbsent(110, childCallA2, precChildA2, 10, 310));
	}

	@Test
	public void testWave4ArenaGrowthHashCollisionsAndEofRulePrecedenceEdgeCases() {
		// 1. MsllEventArena growth across all 3 arenas (>256 tree events, >64 call frames, >32 prec frames)
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		int evt = -1;
		for (int i = 0; i < 270; i++) {
			evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_CONSUME_TOKEN, i, i);
		}
		assertEquals(270, arena.getTreeEventCount());
		int call = -1;
		for (int i = 0; i < 70; i++) {
			call = arena.pushCallFrame(call, i, i & 3, false, i);
		}
		assertEquals(69, arena.callReturnState(call));
		int prec = -1;
		for (int i = 0; i < 40; i++) {
			prec = arena.pushPrecFrame(prec, i);
		}
		assertEquals(39, arena.currentPrecedence(prec));

		// 2. Exact hash-collision mismatches in callSpinesEqual & precSpinesEqual (both equal & unequal lengths)
		// Call frame hash: ((parentHash * 31 + returnState) * 31 + meta) * 31 + invokingState
		int cHash31A = arena.pushCallFrame(-1, 0, 0, false, 31); // hash == 31
		int cHash31B = arena.pushCallFrame(-1, 0, 1, false, 0);  // hash == 31 (different meta & invokingState)
		assertEquals(arena.callSpineHash(cHash31A), arena.callSpineHash(cHash31B));
		assertFalse("Same-hash distinct call frames must not compare equal",
			arena.callSpinesEqual(cHash31A, cHash31B));

		int cZero = arena.pushCallFrame(-1, 0, 0, false, 0);          // hash == 0
		int cLen2Hash1 = arena.pushCallFrame(cZero, 0, 0, false, 1);  // hash == 1, length 2
		int cLen1Hash1 = arena.pushCallFrame(-1, 0, 0, false, 1);     // hash == 1, length 1
		assertEquals(arena.callSpineHash(cLen2Hash1), arena.callSpineHash(cLen1Hash1));
		assertFalse("Same-hash unequal-length call spines must not compare equal",
			arena.callSpinesEqual(cLen2Hash1, cLen1Hash1));
		assertFalse(arena.callSpinesEqual(cLen1Hash1, cLen2Hash1));

		// Prec frame hash: parentHash * 31 + prec
		int pOne = arena.pushPrecFrame(-1, 1);
		int pLen2Hash31 = arena.pushPrecFrame(pOne, 0); // hash == 31, length 2
		int pLen1Hash31 = arena.pushPrecFrame(-1, 31);  // hash == 31, length 1
		assertEquals(arena.precSpineHash(pLen2Hash31), arena.precSpineHash(pLen1Hash31));
		assertFalse("Same-hash unequal-length prec spines must not compare equal",
			arena.precSpinesEqual(pLen2Hash31, pLen1Hash31));
		assertFalse(arena.precSpinesEqual(pLen1Hash31, pLen2Hash31));

		int pTwo = arena.pushPrecFrame(-1, 2);
		int pHash62A = arena.pushPrecFrame(pOne, 31); // 1*31 + 31 == 62
		int pHash62B = arena.pushPrecFrame(pTwo, 0);  // 2*31 + 0  == 62
		assertEquals(arena.precSpineHash(pHash62A), arena.precSpineHash(pHash62B));
		assertFalse("Same-hash distinct prec frames must not compare equal",
			arena.precSpinesEqual(pHash62A, pHash62B));

		// 3. MINOR-12: materializeTree enforces @NotNull on empty event chains
		try {
			arena.materializeTree(-1, Collections.<Token>emptyList());
			fail("Expected IllegalStateException for empty MSLL event chain");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("Empty"));
		}

		// 4. edgeMayPassPrecedence: non-epsilon transition, StarBlockStartState all-fail vs pass,
		//    non-StarBlock multi-way target, and epsilon cycle hop bound
		BasicState atomTarget = new BasicState();
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new AtomTransition(atomTarget, T_A), 5, 10, true));

		StarBlockStartState starBlock = new StarBlockStartState();
		BasicState sb1 = new BasicState();
		BasicState sb2 = new BasicState();
		starBlock.addTransition(new PrecedencePredicateTransition(sb1, 2));
		starBlock.addTransition(new PrecedencePredicateTransition(sb2, 3));
		EpsilonTransition toStar = new EpsilonTransition(starBlock);
		assertFalse("StarBlock where all branches fail prec=5 must return false",
			MSLLParserInterpreter.edgeMayPassPrecedence(toStar, 5, 10, true));
		assertTrue("StarBlock where branch 2 passes prec=3 must return true",
			MSLLParserInterpreter.edgeMayPassPrecedence(toStar, 3, 10, true));

		BasicBlockStartState multiBasic = new BasicBlockStartState();
		multiBasic.addTransition(new EpsilonTransition(sb1));
		multiBasic.addTransition(new EpsilonTransition(sb2));
		assertTrue("Non-StarBlock multi-way target conservatively returns true",
			MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(multiBasic), 5, 10, true));

		BasicState cycA = new BasicState();
		BasicState cycB = new BasicState();
		cycA.addTransition(new EpsilonTransition(cycB));
		cycB.addTransition(new EpsilonTransition(cycA));
		assertTrue("Epsilon cycle hits hop bound safely and returns true",
			MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(cycA), 5, 4, true));

		// 5. expandEofCompletions: precedence rule unroll, passing/failing PrecedencePredicateTransition,
		//    nullable Transition.RULE after explicit EOF (MINOR-11), and null state slot in ATN
		ATN eofRuleAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0; r0Start.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;
		BasicState afterInt = new BasicState(); afterInt.ruleIndex = 0;
		BasicState afterEof = new BasicState(); afterEof.ruleIndex = 0;
		BasicState afterPrec = new BasicState(); afterPrec.ruleIndex = 0;
		BasicState unusedRemoved = new BasicState(); unusedRemoved.ruleIndex = 0;
		for (ATNState st : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop, afterInt, afterEof, afterPrec, unusedRemoved
		}) {
			eofRuleAtn.addState(st);
		}
		eofRuleAtn.removeState(unusedRemoved); // leaves null entry in atn.states (exercises hasSemanticPredicate null check)
		eofRuleAtn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		eofRuleAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0Start.addTransition(new AtomTransition(afterInt, T_INT));
		afterInt.addTransition(new AtomTransition(afterEof, Token.EOF));
		afterEof.addTransition(new PrecedencePredicateTransition(afterPrec, 0));   // passes at prec=0
		afterEof.addTransition(new PrecedencePredicateTransition(afterPrec, -1));  // fails at prec=0
		afterPrec.addTransition(new RuleTransition(r1Start, 1, 0, r0Stop));        // nullable rule after EOF
		r1Start.addTransition(new EpsilonTransition(r1Stop));
		finalizeAtn(eofRuleAtn);

		CommonTokenStream eofRuleIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_INT, "7"))));
		List<String> eofRules = Arrays.asList("e", "tail");
		MSLLResult<Void> eofRuleRes = new MSLLParserInterpreter("EofRule.g4", VOCAB, eofRules, eofRuleAtn, eofRuleIn).parse(0);
		assertTrue("Precedence rule + nullable rule after explicit EOF must succeed", eofRuleRes.isSuccess());
		assertEquals(1, eofRuleRes.getTrees().size());
		assertEquals("(e 7 EOF tail)", eofRuleRes.getTrees().get(0).toStringTree(eofRules));
		assertFalse(eofRuleRes.getConflictDeathTraces().isEmpty());
		assertTrue(eofRuleRes.getConflictDeathTraces().get(0).getReason().contains("precedence predicate rejected at EOF"));

		// 6. expandEofCompletions Transition.RULE cap truncation (3 rule edges after EOF with maxActiveStacks == 1)
		ATN eofRuleCapAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState cs0 = new RuleStartState(); cs0.ruleIndex = 0;
		RuleStopState ce0 = new RuleStopState(); ce0.ruleIndex = 0;
		cs0.stopState = ce0;
		RuleStartState cs1 = new RuleStartState(); cs1.ruleIndex = 1;
		RuleStopState ce1 = new RuleStopState(); ce1.ruleIndex = 1;
		cs1.stopState = ce1;
		BasicState cAfterA = new BasicState(); cAfterA.ruleIndex = 0;
		BasicState cAfterEof = new BasicState(); cAfterEof.ruleIndex = 0;
		for (ATNState st : new ATNState[] { cs0, ce0, cs1, ce1, cAfterA, cAfterEof }) {
			eofRuleCapAtn.addState(st);
		}
		eofRuleCapAtn.ruleToStartState = new RuleStartState[] { cs0, cs1 };
		eofRuleCapAtn.ruleToStopState = new RuleStopState[] { ce0, ce1 };
		cs0.addTransition(new AtomTransition(cAfterA, T_A));
		cAfterA.addTransition(new AtomTransition(cAfterEof, Token.EOF));
		cAfterEof.addTransition(new RuleTransition(cs1, 1, 0, ce0));
		cAfterEof.addTransition(new RuleTransition(cs1, 1, 0, ce0));
		cAfterEof.addTransition(new RuleTransition(cs1, 1, 0, ce0));
		cs1.addTransition(new EpsilonTransition(ce1));
		finalizeAtn(eofRuleCapAtn);

		CommonTokenStream capIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLParserInterpreter capInterp = new MSLLParserInterpreter("EofRuleCap.g4", VOCAB,
			Arrays.asList("s", "t"), eofRuleCapAtn, capIn);
		capInterp.setMaxActiveStacks(1);
		MSLLResult<Void> capRes = capInterp.parse(0);
		assertTrue(capRes.isTruncated());
		assertFalse(capRes.isSuccess());
	}

	@Test
	public void testMsllEventArenaCompleteSpineCollisionsAndMaterializeEdgeCases() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();

		// Empty spine hashes and precedence
		assertEquals(0, arena.callSpineHash(-1));
		assertEquals(0, arena.precSpineHash(-1));
		assertEquals(0, arena.currentPrecedence(-1));

		// callSpinesEqual hash-collision tests differentiating each of the 3 frame fields:
		// spineHash = ((parentHash * 31 + returnState) * 31 + meta) * 31 + invokingState
		// 1. Different returnState (off+1), identical hash (961):
		int retDiffA = arena.pushCallFrame(-1, 1, 0, false, 0);
		int retDiffB = arena.pushCallFrame(-1, 0, 31, false, 0);
		assertEquals(arena.callSpineHash(retDiffA), arena.callSpineHash(retDiffB));
		assertFalse(arena.callSpinesEqual(retDiffA, retDiffB));

		// 2. Identical returnState & meta, different invokingState (off+3), identical hash:
		//    pA hash = 0, pB hash = 1 -> delta in parentHash*31^3 = 29791
		int pA = arena.pushCallFrame(-1, 0, 0, false, 0);
		int pB = arena.pushCallFrame(-1, 0, 0, false, 1);
		int invDiffA = arena.pushCallFrame(pA, 5, 2, false, 29791);
		int invDiffB = arena.pushCallFrame(pB, 5, 2, false, 0);
		assertEquals(arena.callSpineHash(invDiffA), arena.callSpineHash(invDiffB));
		assertFalse(arena.callSpinesEqual(invDiffA, invDiffB));

		// precSpinesEqual hash-collision with matching top precedence and different spine lengths
		// so the while(a != b) loop advances until one head hits -1 (covers both a < 0 and b < 0):
		int precZero = arena.pushPrecFrame(-1, 0);       // hash = 0
		int precLen2 = arena.pushPrecFrame(precZero, 5); // hash = 0*31 + 5 = 5, top = 5
		int precLen1 = arena.pushPrecFrame(-1, 5);       // hash = 5, top = 5
		assertEquals(arena.precSpineHash(precLen2), arena.precSpineHash(precLen1));
		assertFalse(arena.precSpinesEqual(precLen2, precLen1));
		assertFalse(arena.precSpinesEqual(precLen1, precLen2));

		// materializeTree defensive cur == null / unknown event kind / duplicate SET_ALT / null lastConsumed paths
		List<Token> toks = Collections.<Token>singletonList(new CommonToken(T_A, "a"));
		int evt = -1;
		evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_CONSUME_TOKEN, 0, T_A); // cur == null
		evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_EXIT_RULE, 0, 0);       // cur == null
		evt = arena.appendTreeEvent(evt, 7, 0, 0);                                  // unknown kind -> default
		evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_PUSH_REC_RULE, 0, -1);  // cur == null -> creates cur
		evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_EXIT_RULE, 0, 0);       // exits rec -> sets root
		ParserRuleContext orphanRoot = arena.materializeTree(evt, toks);
		assertNotNull(orphanRoot);
		assertEquals(0, orphanRoot.getRuleIndex());

		// EVT_PUSH_REC_RULE with lastConsumed == null works for both root (parent == null) and nested child (parent != null)
		int evt2 = -1;
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_ENTER_RULE, 0, -1);
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_ENTER_RULE, 1, 3);
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_PUSH_REC_RULE, 1, 3); // parent != null, lastConsumed == null
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_UNROLL_REC, 1, 0);
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_PUSH_REC_RULE, 0, -1); // parent == null, lastConsumed == null
		evt2 = arena.appendTreeEvent(evt2, MsllEventArena.EVT_UNROLL_REC, 0, 0);
		ParserRuleContext recRoot = arena.materializeTree(evt2, Collections.<Token>emptyList());
		assertNotNull(recRoot);
		assertEquals(0, recRoot.getRuleIndex());
		assertEquals(1, recRoot.getChildCount());
		ParserRuleContext innerOriginal = (ParserRuleContext) recRoot.getChild(0);
		assertEquals(0, innerOriginal.getRuleIndex());
		assertEquals(1, innerOriginal.getChildCount());
		assertEquals(1, ((ParserRuleContext) innerOriginal.getChild(0)).getRuleIndex());
	}

	@Test
	public void testMsllFullBranchCoverageStarLoopEmptySpineCyclesSetsAndEdgeCases() {
		// 1. maxTokenType <= 0 (null static summary) + multi-alt fork fallback
		ATN noSummaryAtn = new ATN(ATNType.PARSER, -1);
		RuleStartState nsStart = new RuleStartState(); nsStart.ruleIndex = 0;
		RuleStopState nsStop = new RuleStopState(); nsStop.ruleIndex = 0; nsStart.stopState = nsStop;
		BasicBlockStartState nsDec = new BasicBlockStartState(); nsDec.ruleIndex = 0;
		BlockEndState nsEnd = new BlockEndState(); nsEnd.ruleIndex = 0; nsDec.endState = nsEnd;
		BasicState nsA1 = new BasicState(); nsA1.ruleIndex = 0;
		BasicState nsA2 = new BasicState(); nsA2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { nsStart, nsStop, nsDec, nsEnd, nsA1, nsA2 }) {
			noSummaryAtn.addState(st);
		}
		noSummaryAtn.ruleToStartState = new RuleStartState[] { nsStart };
		noSummaryAtn.ruleToStopState = new RuleStopState[] { nsStop };
		noSummaryAtn.defineDecisionState(nsDec);
		nsStart.addTransition(new EpsilonTransition(nsDec));
		nsDec.addTransition(new EpsilonTransition(nsA1));
		nsDec.addTransition(new EpsilonTransition(nsA2));
		nsA1.addTransition(new AtomTransition(nsEnd, T_A));
		nsA2.addTransition(new AtomTransition(nsEnd, T_B));
		nsEnd.addTransition(new EpsilonTransition(nsStop));
		assertNull(noSummaryAtn.getStaticSummary());

		CommonTokenStream nsIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_B, "b"))));
		MSLLResult<Void> nsRes = new MSLLParserInterpreter("NoSum.g4", VOCAB,
			Collections.singletonList("s"), noSummaryAtn, nsIn).parse(0);
		assertTrue(nsRes.isSuccess());
		assertEquals("(s b)", nsRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// 2. Non-precedence StarLoopEntryState (s : A* ;) exercises precedenceRuleDecision == false
		ATN starAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState slStart = new RuleStartState(); slStart.ruleIndex = 0;
		RuleStopState slStop = new RuleStopState(); slStop.ruleIndex = 0; slStart.stopState = slStop;
		StarLoopEntryState slEntry = new StarLoopEntryState(); slEntry.ruleIndex = 0; slEntry.precedenceRuleDecision = false;
		StarBlockStartState slBlk = new StarBlockStartState(); slBlk.ruleIndex = 0;
		BlockEndState slBlkEnd = new BlockEndState(); slBlkEnd.ruleIndex = 0; slBlk.endState = slBlkEnd;
		StarLoopbackState slBack = new StarLoopbackState(); slBack.ruleIndex = 0;
		LoopEndState slLoopEnd = new LoopEndState(); slLoopEnd.ruleIndex = 0; slLoopEnd.loopBackState = slBack;
		slEntry.loopBackState = slBack;
		for (ATNState st : new ATNState[] { slStart, slStop, slEntry, slBlk, slBlkEnd, slBack, slLoopEnd }) {
			starAtn.addState(st);
		}
		starAtn.ruleToStartState = new RuleStartState[] { slStart };
		starAtn.ruleToStopState = new RuleStopState[] { slStop };
		starAtn.defineDecisionState(slEntry);
		slStart.addTransition(new EpsilonTransition(slEntry));
		slEntry.addTransition(new EpsilonTransition(slBlk));
		slEntry.addTransition(new EpsilonTransition(slLoopEnd));
		slBlk.addTransition(new AtomTransition(slBlkEnd, T_A));
		slBlkEnd.addTransition(new EpsilonTransition(slBack));
		slBack.addTransition(new EpsilonTransition(slEntry));
		slLoopEnd.addTransition(new EpsilonTransition(slStop));
		finalizeAtn(starAtn);

		CommonTokenStream slIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_A, "a"))));
		MSLLResult<Void> slRes = new MSLLParserInterpreter("Star.g4", VOCAB,
			Collections.singletonList("s"), starAtn, slIn).parse(0);
		assertTrue(slRes.isSuccess());
		assertEquals("(s a a)", slRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// 3. cloneSpine with null spine AND with non-null empty spine:
		//    r0 : A emptyRule (B C | B A) ; emptyRule : ;
		ATN spineAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState sp0 = new RuleStartState(); sp0.ruleIndex = 0;
		RuleStopState sp0Stop = new RuleStopState(); sp0Stop.ruleIndex = 0; sp0.stopState = sp0Stop;
		RuleStartState sp1 = new RuleStartState(); sp1.ruleIndex = 1;
		RuleStopState sp1Stop = new RuleStopState(); sp1Stop.ruleIndex = 1; sp1.stopState = sp1Stop;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicBlockStartState spDec = new BasicBlockStartState(); spDec.ruleIndex = 0;
		BlockEndState spEnd = new BlockEndState(); spEnd.ruleIndex = 0; spDec.endState = spEnd;
		BasicState spB1 = new BasicState(); spB1.ruleIndex = 0;
		BasicState spC1 = new BasicState(); spC1.ruleIndex = 0;
		BasicState spB2 = new BasicState(); spB2.ruleIndex = 0;
		BasicState spA2 = new BasicState(); spA2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sp0, sp0Stop, sp1, sp1Stop, afterA, spDec, spEnd, spB1, spC1, spB2, spA2 }) {
			spineAtn.addState(st);
		}
		spineAtn.ruleToStartState = new RuleStartState[] { sp0, sp1 };
		spineAtn.ruleToStopState = new RuleStopState[] { sp0Stop, sp1Stop };
		spineAtn.defineDecisionState(spDec);
		sp0.addTransition(new AtomTransition(afterA, T_A));
		afterA.addTransition(new RuleTransition(sp1, 1, 0, spDec));
		sp1.addTransition(new EpsilonTransition(sp1Stop));
		spDec.addTransition(new EpsilonTransition(spB1));
		spDec.addTransition(new EpsilonTransition(spB2));
		spB1.addTransition(new AtomTransition(spC1, T_B));
		spC1.addTransition(new AtomTransition(spEnd, T_C));
		spB2.addTransition(new AtomTransition(spA2, T_B));
		spA2.addTransition(new AtomTransition(spEnd, T_A));
		spEnd.addTransition(new EpsilonTransition(sp0Stop));
		finalizeAtn(spineAtn);

		CommonTokenStream spIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"), new CommonToken(T_C, "c"))));
		MSLLResult<Void> spRes = new MSLLParserInterpreter("EmptySpine.g4", VOCAB,
			Arrays.asList("r0", "empty"), spineAtn, spIn).parse(0);
		assertTrue(spRes.isSuccess());
		assertEquals("(r0 a empty b c)", spRes.getTrees().get(0).toStringTree(Arrays.asList("r0", "empty")));

		// 4. Epsilon self-loop hits ffHops cap (L353) AND main-loop stepMerge duplicate prune (L362);
		//    dead-end state with 0 transitions hits nTrans == 0 (L373)
		ATN cycAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 0;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 0; cStart.stopState = cStop;
		BasicBlockStartState cDec = new BasicBlockStartState(); cDec.ruleIndex = 0;
		BlockEndState cEnd = new BlockEndState(); cEnd.ruleIndex = 0; cDec.endState = cEnd;
		BasicState epsLoop = new BasicState(); epsLoop.ruleIndex = 0;
		BasicState deadEnd = new BasicState(); deadEnd.ruleIndex = 0;
		BasicState goodA = new BasicState(); goodA.ruleIndex = 0;
		for (ATNState st : new ATNState[] { cStart, cStop, cDec, cEnd, epsLoop, deadEnd, goodA }) {
			cycAtn.addState(st);
		}
		cycAtn.ruleToStartState = new RuleStartState[] { cStart };
		cycAtn.ruleToStopState = new RuleStopState[] { cStop };
		cycAtn.defineDecisionState(cDec);
		cStart.addTransition(new EpsilonTransition(cDec));
		cDec.addTransition(new EpsilonTransition(epsLoop));
		cDec.addTransition(new EpsilonTransition(deadEnd));
		cDec.addTransition(new EpsilonTransition(goodA));
		epsLoop.addTransition(new EpsilonTransition(epsLoop)); // pure self-loop
		// deadEnd intentionally has 0 transitions
		goodA.addTransition(new AtomTransition(cEnd, T_A));
		cEnd.addTransition(new EpsilonTransition(cStop));
		// Build with no summary so cDec forks all 3 alternatives directly
		ATN cycNoSum = new ATN(ATNType.PARSER, -1);
		for (ATNState st : new ATNState[] { cStart, cStop, cDec, cEnd, epsLoop, deadEnd, goodA }) {
			st.stateNumber = ATNState.INVALID_STATE_NUMBER;
			cycNoSum.addState(st);
		}
		cycNoSum.ruleToStartState = new RuleStartState[] { cStart };
		cycNoSum.ruleToStopState = new RuleStopState[] { cStop };
		cDec.decision = -1;
		cycNoSum.defineDecisionState(cDec);

		CommonTokenStream cycIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> cycRes = new MSLLParserInterpreter("CycDead.g4", VOCAB,
			Collections.singletonList("s"), cycNoSum, cycIn).parse(0);
		assertTrue("Epsilon cycle and dead-end branches must terminate cleanly while valid alt succeeds", cycRes.isSuccess());
		assertEquals("(s a)", cycRes.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// 5. Direct PrecedencePredicateTransition on a decision state that PASSES during fork (reqPrec >= curPrec)
		ATN precForkAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState pfStart = new RuleStartState(); pfStart.ruleIndex = 0; pfStart.isPrecedenceRule = true;
		RuleStopState pfStop = new RuleStopState(); pfStop.ruleIndex = 0; pfStart.stopState = pfStop;
		BasicBlockStartState pfDec = new BasicBlockStartState(); pfDec.ruleIndex = 0;
		BlockEndState pfEnd = new BlockEndState(); pfEnd.ruleIndex = 0; pfDec.endState = pfEnd;
		BasicState pfAlt1 = new BasicState(); pfAlt1.ruleIndex = 0;
		BasicState pfAlt2 = new BasicState(); pfAlt2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { pfStart, pfStop, pfDec, pfEnd, pfAlt1, pfAlt2 }) {
			precForkAtn.addState(st);
		}
		precForkAtn.ruleToStartState = new RuleStartState[] { pfStart };
		precForkAtn.ruleToStopState = new RuleStopState[] { pfStop };
		precForkAtn.defineDecisionState(pfDec);
		pfStart.addTransition(new EpsilonTransition(pfDec));
		pfDec.addTransition(new PrecedencePredicateTransition(pfAlt1, 2)); // 2 >= 0 -> passes during fork!
		pfDec.addTransition(new EpsilonTransition(pfAlt2));
		pfAlt1.addTransition(new AtomTransition(pfEnd, T_A));
		pfAlt2.addTransition(new AtomTransition(pfEnd, T_A));
		pfEnd.addTransition(new EpsilonTransition(pfStop));
		finalizeAtn(precForkAtn);

		CommonTokenStream pfIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> pfRes = new MSLLParserInterpreter("PrecPassFork.g4", VOCAB,
			Collections.singletonList("e"), precForkAtn, pfIn).parse(0);
		assertTrue(pfRes.isSuccess());
		assertTrue(pfRes.isAmbiguous());
		assertEquals(2, pfRes.getTrees().size());

		// 6. edgeMayPassPrecedence: null target, empty StarBlockStartState (n == 0), nested StarBlock (inspectStarBlock == false)
		BasicState dummy = new BasicState();
		EpsilonTransition nullTargetTr = new EpsilonTransition(dummy);
		nullTargetTr.target = null;
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(nullTargetTr, 5, 10, true));

		StarBlockStartState emptyStar = new StarBlockStartState();
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(emptyStar), 5, 10, true));

		StarBlockStartState outerStar = new StarBlockStartState();
		StarBlockStartState innerStar = new StarBlockStartState();
		innerStar.addTransition(new PrecedencePredicateTransition(dummy, 1));
		innerStar.addTransition(new PrecedencePredicateTransition(dummy, 2));
		outerStar.addTransition(new EpsilonTransition(innerStar));
		outerStar.addTransition(new PrecedencePredicateTransition(dummy, 1));
		assertTrue("Nested StarBlock with inspectStarBlock=false conservatively returns true",
			MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(outerStar), 5, 10, true));

		// 7. expandEofCompletions ignores non-epsilon/non-rule/non-pred/non-prec AtomTransition after EOF
		ATN eofAtomAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState eaStart = new RuleStartState(); eaStart.ruleIndex = 0;
		RuleStopState eaStop = new RuleStopState(); eaStop.ruleIndex = 0; eaStart.stopState = eaStop;
		BasicState eaAfterA = new BasicState(); eaAfterA.ruleIndex = 0;
		BasicState eaAfterEof = new BasicState(); eaAfterEof.ruleIndex = 0;
		for (ATNState st : new ATNState[] { eaStart, eaStop, eaAfterA, eaAfterEof }) {
			eofAtomAtn.addState(st);
		}
		eofAtomAtn.ruleToStartState = new RuleStartState[] { eaStart };
		eofAtomAtn.ruleToStopState = new RuleStopState[] { eaStop };
		eaStart.addTransition(new AtomTransition(eaAfterA, T_A));
		eaAfterA.addTransition(new AtomTransition(eaAfterEof, Token.EOF));
		eaAfterEof.addTransition(new AtomTransition(eaStop, T_B)); // neither RULE/EPS/ACT/PRED/PREC -> ignored
		eaAfterEof.addTransition(new EpsilonTransition(eaStop));
		finalizeAtn(eofAtomAtn);

		CommonTokenStream eaIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> eaRes = new MSLLParserInterpreter("EofAtom.g4", VOCAB,
			Collections.singletonList("s"), eofAtomAtn, eaIn).parse(0);
		assertTrue(eaRes.isSuccess());

		// 8. dispatchTransition: SET, RANGE, NOT_SET, WILDCARD (match, non-EOF mismatch, EOF mismatch) + unknown default
		ATN setAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState stStart = new RuleStartState(); stStart.ruleIndex = 0;
		RuleStopState stStop = new RuleStopState(); stStop.ruleIndex = 0; stStart.stopState = stStop;
		BasicState st1 = new BasicState(); st1.ruleIndex = 0;
		BasicState st2 = new BasicState(); st2.ruleIndex = 0;
		BasicState st3 = new BasicState(); st3.ruleIndex = 0;
		for (ATNState st : new ATNState[] { stStart, stStop, st1, st2, st3 }) {
			setAtn.addState(st);
		}
		setAtn.ruleToStartState = new RuleStartState[] { stStart };
		setAtn.ruleToStopState = new RuleStopState[] { stStop };
		stStart.addTransition(new SetTransition(st1, IntervalSet.of(T_A, T_B)));
		st1.addTransition(new RangeTransition(st2, T_B, T_C));
		st2.addTransition(new NotSetTransition(st3, IntervalSet.of(T_A)));
		st3.addTransition(new WildcardTransition(stStop));
		finalizeAtn(setAtn);

		// Matching all 4 set/range/not-set/wildcard transitions
		CommonTokenStream setOkIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"),
			new CommonToken(T_C, "c"), new CommonToken(T_INT, "9"))));
		MSLLResult<Void> setOk = new MSLLParserInterpreter("Set.g4", VOCAB,
			Collections.singletonList("s"), setAtn, setOkIn).parse(0);
		assertTrue(setOk.isSuccess());
		assertEquals("(s a b c 9)", setOk.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		// Non-EOF mismatch on SetTransition (T_PLUS not in {T_A, T_B})
		CommonTokenStream setMisIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_PLUS, "+"))));
		MSLLResult<Void> setMis = new MSLLParserInterpreter("Set.g4", VOCAB,
			Collections.singletonList("s"), setAtn, setMisIn).parse(0);
		assertFalse(setMis.isSuccess());
		assertTrue(setMis.getFarthestDeathTrace().getReason().contains("set/wildcard"));

		// EOF mismatch on SetTransition (empty stream)
		CommonTokenStream setEofIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		MSLLResult<Void> setEof = new MSLLParserInterpreter("Set.g4", VOCAB,
			Collections.singletonList("s"), setAtn, setEofIn).parse(0);
		assertFalse(setEof.isSuccess());

		// Unknown transition serialization type hits dispatchTransition default branch cleanly
		ATN unkAtn = new ATN(ATNType.PARSER, -1);
		RuleStartState uStart = new RuleStartState(); uStart.ruleIndex = 0;
		RuleStopState uStop = new RuleStopState(); uStop.ruleIndex = 0; uStart.stopState = uStop;
		unkAtn.addState(uStart);
		unkAtn.addState(uStop);
		unkAtn.ruleToStartState = new RuleStartState[] { uStart };
		unkAtn.ruleToStopState = new RuleStopState[] { uStop };
		uStart.addTransition(new Transition(uStop) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		CommonTokenStream unkIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		MSLLResult<Void> unkRes = new MSLLParserInterpreter("Unk.g4", VOCAB,
			Collections.singletonList("s"), unkAtn, unkIn).parse(0);
		assertFalse(unkRes.isSuccess());

		// 9. parseAndEvaluate on empty rule (0 children -> Collections.emptyList() branch in evaluatePureTree)
		ATN emptyEvalAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState eeStart = new RuleStartState(); eeStart.ruleIndex = 0;
		RuleStopState eeStop = new RuleStopState(); eeStop.ruleIndex = 0; eeStart.stopState = eeStop;
		emptyEvalAtn.addState(eeStart);
		emptyEvalAtn.addState(eeStop);
		emptyEvalAtn.ruleToStartState = new RuleStartState[] { eeStart };
		emptyEvalAtn.ruleToStopState = new RuleStopState[] { eeStop };
		eeStart.addTransition(new EpsilonTransition(eeStop));
		finalizeAtn(emptyEvalAtn);

		CommonTokenStream eeIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		MSLLResult<String> eeRes = new MSLLParserInterpreter("EmptyEval.g4", VOCAB,
			Collections.singletonList("s"), emptyEvalAtn, eeIn).parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token token) { return token.getText(); }
				@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) {
					assertTrue(vals.isEmpty());
					assertTrue(toks.isEmpty());
					return "EMPTY";
				}
			});
		assertTrue(eeRes.isSuccess());
		assertTrue(eeRes.isInputExhausted());
		assertEquals(Collections.singletonList("EMPTY"), eeRes.getValues());
	}

	@Test
	public void testInputExhaustedFlagAndPostEofTokenTransitions() {
		// 1. Direct 8-arg MSLLResult distinguishes non-empty partial trees (inputExhausted=false) from true EOF exhaustion
		ParserRuleContext dummyTree = new ParserRuleContext();
		MSLLResult<Void> partial = new MSLLResult<Void>(
			Collections.singletonList(dummyTree),
			Collections.<Void>emptyList(),
			Collections.<ConflictDeathTrace>emptyList(),
			1, 0, 1, false, false);
		assertFalse(partial.isInputExhausted());
		assertFalse(partial.isSuccess());
		assertFalse(partial.isTruncated());

		// 2. Interpreter returns inputExhausted=true even when PureSemanticSpec rejects every tree,
		//    and inputExhausted=false when trailing tokens stop parse before EOF.
		ATN aEofAndDeadTokens = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicState postEofBranch = new BasicState(); postEofBranch.ruleIndex = 0;
		BasicState deadAtom = new BasicState(); deadAtom.ruleIndex = 0;
		BasicState deadSet = new BasicState(); deadSet.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, afterA, postEofBranch, deadAtom, deadSet }) {
			aEofAndDeadTokens.addState(st);
		}
		aEofAndDeadTokens.ruleToStartState = new RuleStartState[] { start };
		aEofAndDeadTokens.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new AtomTransition(afterA, T_A));
		afterA.addTransition(new AtomTransition(postEofBranch, Token.EOF));
		// Multi-edge BasicState after explicit EOF: ATOM branch (ignored), SET branch (ignored), EPSILON branch (survives).
		postEofBranch.addTransition(new AtomTransition(deadAtom, T_B));
		postEofBranch.addTransition(new SetTransition(deadSet, IntervalSet.of(T_C, T_INT)));
		postEofBranch.addTransition(new EpsilonTransition(stop));
		deadAtom.addTransition(new EpsilonTransition(stop));
		deadSet.addTransition(new EpsilonTransition(stop));
		finalizeAtn(aEofAndDeadTokens);

		CommonTokenStream okIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> postEofOk = new MSLLParserInterpreter("PostEofOk.g4", VOCAB,
			Collections.singletonList("s"), aEofAndDeadTokens, okIn).parse(0);
		assertTrue(postEofOk.isInputExhausted());
		assertTrue(postEofOk.isSuccess());
		assertEquals("(s a EOF)", postEofOk.getTrees().get(0).toStringTree(Collections.singletonList("s")));

		CommonTokenStream specIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<String> specRejected = new MSLLParserInterpreter("PostEofSpec.g4", VOCAB,
			Collections.singletonList("s"), aEofAndDeadTokens, specIn).parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token token) { return token.getText(); }
				@Override public boolean validateAlt(int r, int a, List<String> v, List<Token> t) { return false; }
				@Override public String reduceAlt(int r, int a, List<String> v, List<Token> t) { return ""; }
			});
		assertTrue("Start rule completed at EOF before PureSemanticSpec rejected", specRejected.isInputExhausted());
		assertFalse(specRejected.isSuccess());

		CommonTokenStream prefixIn = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"))));
		MSLLResult<Void> prefixFail = new MSLLParserInterpreter("Prefix.g4", VOCAB,
			Collections.singletonList("s"), aEofAndDeadTokens, prefixIn).parse(0);
		assertFalse(prefixFail.isInputExhausted());
		assertFalse(prefixFail.isSuccess());

		// Single-edge unreachable ATOM after explicit EOF is silently dropped in postEofDrain mode.
		ATN deadSingleAtomAtn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState dsStart = new RuleStartState(); dsStart.ruleIndex = 0;
		RuleStopState dsStop = new RuleStopState(); dsStop.ruleIndex = 0; dsStart.stopState = dsStop;
		BasicState dsAfterA = new BasicState(); dsAfterA.ruleIndex = 0;
		BasicState dsAfterEof = new BasicState(); dsAfterEof.ruleIndex = 0;
		for (ATNState st : new ATNState[] { dsStart, dsStop, dsAfterA, dsAfterEof }) {
			deadSingleAtomAtn.addState(st);
		}
		deadSingleAtomAtn.ruleToStartState = new RuleStartState[] { dsStart };
		deadSingleAtomAtn.ruleToStopState = new RuleStopState[] { dsStop };
		dsStart.addTransition(new AtomTransition(dsAfterA, T_A));
		dsAfterA.addTransition(new AtomTransition(dsAfterEof, Token.EOF));
		dsAfterEof.addTransition(new AtomTransition(dsStop, T_B));
		finalizeAtn(deadSingleAtomAtn);
		CommonTokenStream dsIn = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> dsRes = new MSLLParserInterpreter("DeadSingleAtom.g4", VOCAB,
			Collections.singletonList("s"), deadSingleAtomAtn, dsIn).parse(0);
		assertFalse(dsRes.isInputExhausted());
		assertFalse(dsRes.isSuccess());
	}

	@Test
	public void testMsllPostEofDrainDecisionAndResultTruncatedFlags() {
		MSLLResult<String> emptyTrunc = new MSLLResult<String>(
			Collections.<ParserRuleContext>emptyList(),
			Collections.<String>emptyList(),
			Collections.<ConflictDeathTrace>emptyList(),
			1, 0, 0, true);
		assertTrue(emptyTrunc.isTruncated());
		assertFalse(emptyTrunc.isInputExhausted());

		MSLLResult<String> nonEmptyTrunc = new MSLLResult<String>(
			Collections.singletonList(new ParserRuleContext()),
			Collections.<String>emptyList(),
			Collections.<ConflictDeathTrace>emptyList(),
			1, 0, 0, false);
		assertFalse(nonEmptyTrunc.isTruncated());
		assertTrue(nonEmptyTrunc.isInputExhausted());

		// ATN with a DecisionState after explicit Token.EOF exercises postEofDrain with nTrans > 1 (lines 572, 596)
		// and a precedence push-recursion state with single transition stops fast-forward (line 544).
		ATN atn = new ATN(ATNType.PARSER, T_STAR);
		RuleStartState sStart = new RuleStartState();
		sStart.ruleIndex = 0;
		sStart.isPrecedenceRule = true;
		RuleStopState sStop = new RuleStopState();
		sStop.ruleIndex = 0;
		sStart.stopState = sStop;
		StarLoopEntryState loopDec = new StarLoopEntryState();
		loopDec.ruleIndex = 0;
		loopDec.precedenceRuleDecision = true;
		BasicState afterA = new BasicState();
		afterA.ruleIndex = 0;
		BasicState afterEof = new BasicState();
		afterEof.ruleIndex = 0;
		BasicBlockStartState postDec = new BasicBlockStartState();
		postDec.ruleIndex = 0;
		BasicState precSelf = new BasicState();
		precSelf.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sStart, sStop, loopDec, afterA, afterEof, postDec, precSelf }) {
			atn.addState(st);
		}
		atn.defineDecisionState(loopDec);
		atn.defineDecisionState(postDec);
		atn.ruleToStartState = new RuleStartState[] { sStart };
		atn.ruleToStopState = new RuleStopState[] { sStop };

		// Alt 1: A EOF postDec (with post-EOF choice); Alt 2: Precedence-guarded RuleTransition to self
		BasicBlockStartState entryDec = new BasicBlockStartState();
		entryDec.ruleIndex = 0;
		atn.addState(entryDec);
		atn.defineDecisionState(entryDec);
		sStart.addTransition(new EpsilonTransition(entryDec));
		entryDec.addTransition(new EpsilonTransition(afterA));
		entryDec.addTransition(new EpsilonTransition(precSelf));
		precSelf.addTransition(new RuleTransition(sStart, 99, afterA)); // single-edge push state -> stops ff at L544
		afterA.addTransition(new AtomTransition(loopDec, T_A));
		loopDec.addTransition(new PrecedencePredicateTransition(afterEof, 10)); // alt 1 fails prec guard if curPrec=0? wait: prec >= 0 passes; fail at high prec
		loopDec.addTransition(new EpsilonTransition(afterEof));
		afterEof.addTransition(new AtomTransition(postDec, Token.EOF));
		postDec.addTransition(new AtomTransition(sStop, T_B));
		postDec.addTransition(new EpsilonTransition(sStop));
		finalizeAtn(atn);

		CommonTokenStream in = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a"))));
		MSLLResult<Void> res = new MSLLParserInterpreter("PostEofDec.g4", VOCAB,
			Collections.singletonList("s"), atn, in).parse(0);
		assertTrue(res.isSuccess());
		assertTrue(res.isInputExhausted());
		assertFalse(res.isTruncated());
		assertEquals(2, res.getTrees().size());
		assertTrue(res.getConflictDeathTraces().isEmpty());
	}
}
