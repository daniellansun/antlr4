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
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
}
