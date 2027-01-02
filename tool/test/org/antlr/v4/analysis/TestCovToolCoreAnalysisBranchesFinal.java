/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 final handwritten branch closure for {@link DirectLeftRecursiveAstMatcher},
 * {@link DirectLeftRecursiveRuleAnalyzer}, {@link LeftRecursiveRuleTransformer},
 * {@link AtnConflictSuffixFinder}, and {@link MinDerivationTable}.
 */
public class TestCovToolCoreAnalysisBranchesFinal {

	private static void addStates(ATN atn, org.antlr.v4.runtime.atn.ATNState... states) {
		for (org.antlr.v4.runtime.atn.ATNState s : states) {
			atn.addState(s);
		}
	}

	private static BasicState addBasic(ATN atn, int ruleIndex) {
		BasicState s = new BasicState();
		s.ruleIndex = ruleIndex;
		s.stateNumber = atn.states.size();
		atn.addState(s);
		return s;
	}

	private static BasicState basicAt(int stateNumber, int ruleIndex) {
		BasicState s = new BasicState();
		s.stateNumber = stateNumber;
		s.ruleIndex = ruleIndex;
		return s;
	}

	private static RuleStartState ruleStart(int ruleIndex, int stateNumber) {
		RuleStartState s = new RuleStartState();
		s.ruleIndex = ruleIndex;
		s.stateNumber = stateNumber;
		return s;
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	private static GrammarAST ast(int type, String text, GrammarAST... children) {
		GrammarAST n = new GrammarAST(new CommonToken(type, text));
		for (GrammarAST c : children) {
			n.addChild(c);
		}
		return n;
	}

	private static GrammarAST opts() {
		return ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "assoc"), ast(ANTLRParser.ID, "right")));
	}

	private static GrammarAST badOpts() {
		return ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.ID, "right")));
	}

	@Test
	public void testDirectLeftRecursiveAstMatcherAndAnalyzerBranches() throws Exception {
		// 1. DirectLeftRecursiveAstMatcher: systematically cover every false/edge branch
		assertFalse(DirectLeftRecursiveAstMatcher.isLeafOfType(null, ANTLRParser.ID));
		assertFalse(DirectLeftRecursiveAstMatcher.isLeafOfType(ast(ANTLRParser.ID, "a", ast(ANTLRParser.ID, "b")), ANTLRParser.ID));
		assertTrue(DirectLeftRecursiveAstMatcher.isLeafOfType(ast(ANTLRParser.ID, "a"), ANTLRParser.ID));

		// matchExceptionGroup: FINALLY branch + trailing garbage
		GrammarAST ruleWithFin = ast(ANTLRParser.RULE, "RULE",
			ast(ANTLRParser.FINALLY, "finally", ast(ANTLRParser.ACTION, "{}")));
		assertTrue(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleWithFin, 0, 1));
		GrammarAST ruleBadFin = ast(ANTLRParser.RULE, "RULE",
			ast(ANTLRParser.FINALLY, "finally", ast(ANTLRParser.ID, "bad")));
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleBadFin, 0, 1));

		// isElementOptions: valid & invalid option shapes
		assertTrue(DirectLeftRecursiveAstMatcher.isElementOptions(opts()));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(badOpts()));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(
			ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
				ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "k")))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(
			ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
				ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "k"), ast(ANTLRParser.SEMI, ";")))));

		// isElement: ACTION/SEMPRED, ASSIGN/PLUS_ASSIGN, NOT, RANGE, SET, DOT, RULE_REF, STRING_LITERAL, TOKEN_REF, WILDCARD
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.ACTION, "{a}", opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.ACTION, "{a}", ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.ACTION, "{a}", opts(), opts())));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.SEMPRED, "{p}?", opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.SEMPRED, "{p}?", ast(ANTLRParser.SEMI, ";"))));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"))));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.PLUS_ASSIGN, "+=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.PLUS_ASSIGN, "+=", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.PLUS_ASSIGN, "+=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.SEMI, ";"))));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.NOT, "~", ast(ANTLRParser.STRING_LITERAL, "'a'"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.NOT, "~")));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.NOT, "~", ast(ANTLRParser.SEMI, ";"))));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RANGE, "..", ast(ANTLRParser.STRING_LITERAL, "'a'"), ast(ANTLRParser.STRING_LITERAL, "'z'"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RANGE, "..", ast(ANTLRParser.SEMI, ";"), ast(ANTLRParser.STRING_LITERAL, "'z'"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RANGE, "..", ast(ANTLRParser.STRING_LITERAL, "'a'"), ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.RANGE, "..")));

		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "g"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.TOKEN_REF, "ID"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "g"), ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.DOT, ".")));

		// isAtom via isElement: STRING_LITERAL, TOKEN_REF, WILDCARD, RULE_REF with options / bad child / 2 children
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.STRING_LITERAL, "'a'", opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.STRING_LITERAL, "'a'", ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.STRING_LITERAL, "'a'", opts(), opts())));
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.WILDCARD, ".", opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(ast(ANTLRParser.WILDCARD, ".", ast(ANTLRParser.SEMI, ";"))));
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RULE_REF, "r", ast(ANTLRParser.ARG_ACTION, "[x]"), opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RULE_REF, "r", ast(ANTLRParser.ARG_ACTION, "[x]"), ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RULE_REF, "r", ast(ANTLRParser.SEMI, ";"), opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.RULE_REF, "r", opts(), opts(), opts())));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "g"), ast(ANTLRParser.SEMI, ";"))));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.TOKEN_REF, "ID"))));

		// isBlock & isAlternative via isElement: BLOCK with ACTION, ALT with ELEMENT_OPTIONS / bad child
		AltAST validAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		validAlt.addChild(opts());
		validAlt.addChild(ast(ANTLRParser.TOKEN_REF, "ID"));
		BlockAST blkWithAct = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkWithAct.addChild(ast(ANTLRParser.ACTION, "{init}"));
		blkWithAct.addChild(validAlt);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(blkWithAct));
		BlockAST blkBadAct = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkBadAct.addChild(ast(ANTLRParser.ACTION, "{init}", ast(ANTLRParser.ID, "x")));
		blkBadAct.addChild(validAlt);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkBadAct));
		BlockAST blkBadAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkBadAlt.addChild(ast(ANTLRParser.SEMI, ";"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkBadAlt));
		BlockAST blkBadOptAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST badOptAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		badOptAlt.addChild(badOpts());
		badOptAlt.addChild(ast(ANTLRParser.TOKEN_REF, "ID"));
		blkBadOptAlt.addChild(badOptAlt);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkBadOptAlt));

		// 2. DirectLeftRecursiveRuleAnalyzer edge AST shapes & renderSynthesizedAst helpers
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("DlrBr.g4", new ANTLRStringStream(
			"grammar DlrBr; e : e '+' e | ID ; ID : [a-z]+ ;")));
		g.fileName = "DlrBr.g4";
		tool.process(g, false);
		RuleAST eAst = g.getRule("e").ast;
		DirectLeftRecursiveRuleAnalyzer analyzer = new DirectLeftRecursiveRuleAnalyzer(eAst, tool, "e");

		assertFalse(analyzer.analyzeRule(null));
		assertFalse(analyzer.analyzeRule(ast(ANTLRParser.SEMI, ";")));
		assertFalse(analyzer.analyzeRule(ast(ANTLRParser.RULE, "RULE", ast(ANTLRParser.RULE_REF, "e"))));
		assertFalse(analyzer.analyzeRule(ast(ANTLRParser.RULE, "RULE", ast(ANTLRParser.TOKEN_REF, "E"), ast(ANTLRParser.BLOCK, "BLOCK"))));
		assertFalse(analyzer.analyzeRule(ast(ANTLRParser.RULE, "RULE",
			ast(ANTLRParser.RULE_REF, "e", ast(ANTLRParser.ID, "extra")), ast(ANTLRParser.BLOCK, "BLOCK"))));
		assertFalse(analyzer.analyzeRule(ast(ANTLRParser.RULE, "RULE",
			ast(ANTLRParser.RULE_REF, "e"),
			ast(ANTLRParser.PRIVATE, "private"),
			ast(ANTLRParser.AT, "@", ast(ANTLRParser.INT, "1"), ast(ANTLRParser.ACTION, "{}")),
			ast(ANTLRParser.BLOCK, "BLOCK"))));

		// Exercise renderSynthesizedAst with non-greedy quantifier, 0-child OPTIONAL/CLOSURE/NOT/ASSIGN, ALT(EPSILON/OPTIONS), BLOCK(OPTIONS)
		Method renderM = DirectLeftRecursiveRuleAnalyzer.class.getDeclaredMethod(
			"renderSynthesizedAst", GrammarAST.class, StringBuilder.class);
		renderM.setAccessible(true);
		StringBuilder sb = new StringBuilder();
		CommonToken qTok = new CommonToken(ANTLRParser.QUESTION, "?");
		OptionalBlockAST nonGreedyOpt = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), qTok);
		nonGreedyOpt.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		renderM.invoke(null, nonGreedyOpt, sb);
		renderM.invoke(null, new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null), sb);
		renderM.invoke(null, new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), null), sb);
		renderM.invoke(null, new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null), sb);
		renderM.invoke(null, ast(ANTLRParser.ASSIGN, "="), sb);
		renderM.invoke(null, ast(ANTLRParser.NOT, "~"), sb);
		AltAST altOptEps = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		altOptEps.addChild(opts());
		altOptEps.addChild(ast(ANTLRParser.EPSILON, "EPSILON"));
		altOptEps.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		renderM.invoke(null, altOptEps, sb);
		BlockAST blkWithOpts = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkWithOpts.addChild(ast(ANTLRParser.OPTIONS, "OPTIONS"));
		blkWithOpts.addChild(altOptEps);
		renderM.invoke(null, blkWithOpts, sb);
		assertTrue(sb.length() > 0);
	}

	@Test
	public void testLeftRecursiveRuleTransformerCacheAndSuffixFinderAndMinDerivationBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("LrtCache.g4", new ANTLRStringStream(
			"grammar LrtCache; e : e '+' e | 'a' ;")));
		g.fileName = "LrtCache.g4";
		tool.process(g, false);

		// 1. LeftRecursiveRuleTransformer.canDeferJavaTemplates cache hit (==, .equals, non-Java, null tool)
		LeftRecursiveRuleTransformer lrt = new LeftRecursiveRuleTransformer(g.ast, g.rules.values(), g);
		Method canDeferM = LeftRecursiveRuleTransformer.class.getDeclaredMethod("canDeferJavaTemplates", String.class);
		canDeferM.setAccessible(true);
		assertEquals(Boolean.TRUE, canDeferM.invoke(lrt, "Java"));
		assertEquals(Boolean.TRUE, canDeferM.invoke(lrt, "Java")); // == hit (L136)
		assertEquals(Boolean.TRUE, canDeferM.invoke(lrt, new String("Java"))); // .equals hit (L136)
		assertEquals(Boolean.FALSE, canDeferM.invoke(lrt, "Python3")); // non-Java (L140)
		assertEquals(Boolean.FALSE, canDeferM.invoke(lrt, new String("Python3")));
		assertEquals(Boolean.TRUE, canDeferM.invoke(lrt, new Object[] { null }));
		LeftRecursiveRuleTransformer lrtNullTool = new LeftRecursiveRuleTransformer(
			g.ast, g.rules.values(), g);
		lrtNullTool.tool = null;
		assertEquals(Boolean.FALSE, canDeferM.invoke(lrtNullTool, "Java"));

		// 2. AtnConflictSuffixFinder: MAX_SUFFIX_DEPTH skip (L71 -> 0L!) + stepBudget=0 + completeConfigToStop edges
		ATN chainAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = ruleStart(0, 0);
		RuleStopState stop0 = makeRulePair(rs0, 0);
		stop0.stateNumber = 1;
		addStates(chainAtn, rs0, stop0);
		chainAtn.ruleToStartState = new RuleStartState[] { rs0 };
		chainAtn.ruleToStopState = new RuleStopState[] { stop0 };
		BasicState headA = addBasic(chainAtn, 0);
		BasicState headB = addBasic(chainAtn, 0);
		rs0.addTransition(new EpsilonTransition(headA));
		rs0.addTransition(new EpsilonTransition(headB));
		BasicState curA = headA;
		BasicState curB = headB;
		for (int i = 0; i < AtnConflictWitnessFinder.MAX_SUFFIX_DEPTH + 3; i++) {
			BasicState na = addBasic(chainAtn, 0);
			BasicState nb = addBasic(chainAtn, 0);
			curA.addTransition(new AtomTransition(na, 1));
			curB.addTransition(new AtomTransition(nb, 1));
			curA = na;
			curB = nb;
		}
		curA.addTransition(new AtomTransition(stop0, 2));
		curB.addTransition(new AtomTransition(stop0, 3));
		Grammar chainG = tool.createGrammar(tool.parse("ChainSfx.g4", new ANTLRStringStream(
			"grammar ChainSfx; s : 'a' | 'b' | 'c' ;")));
		chainG.fileName = "ChainSfx.g4";
		tool.process(chainG, false);
		chainG.atn = chainAtn;
		MinDerivationTable chainMdt = MinDerivationTable.build(chainG);

		ATNConfig cfgA = ATNConfig.create(headA, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfgB = ATNConfig.create(headB, 2, PredictionContext.EMPTY_LOCAL);
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(
			chainAtn, cfgA, cfgB, chainMdt, new int[] { 1, 2, 3 }, new int[] { 500 }));
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(
			chainAtn, cfgA, cfgB, chainMdt, new int[] { 1, 2, 3 }, new int[] { 0 }));

		// completeConfigToStop: null ctx, ArrayPredictionContext, deep SingletonPredictionContext (>16), OOB retState
		assertNotNull(AtnConflictSuffixFinder.completeConfigToStop(
			ATNConfig.create(stop0, 1, null), chainMdt));
		PredictionContext deepCtx = PredictionContext.EMPTY_LOCAL;
		for (int i = 0; i < 18; i++) {
			deepCtx = deepCtx.getChild(stop0.stateNumber);
		}
		assertNotNull(AtnConflictSuffixFinder.completeConfigToStop(
			ATNConfig.create(stop0, 1, deepCtx), chainMdt));
		PredictionContext oobCtx = PredictionContext.EMPTY_LOCAL.getChild(99999);
		assertNotNull(AtnConflictSuffixFinder.completeConfigToStop(
			ATNConfig.create(stop0, 1, oobCtx), chainMdt));
		PredictionContext arrCtx = PredictionContext.join(
			PredictionContext.EMPTY_LOCAL.getChild(stop0.stateNumber),
			PredictionContext.EMPTY_LOCAL.getChild(headA.stateNumber));
		assertNotNull(AtnConflictSuffixFinder.completeConfigToStop(
			ATNConfig.create(stop0, 1, arrCtx), chainMdt));

		// 3. MinDerivationTable: LoopEndState variants (L92-96), PrecedencePredicate (L293), Wildcard maxTok=0 (L477),
		//    SetTransition with EOF (L208), unreachable callee rule (L303), self-recursion (L430)
		ATN synAtn = new ATN(ATNType.PARSER, 0);
		RuleStartState s0 = ruleStart(0, 0);
		RuleStopState e0 = makeRulePair(s0, 0);
		e0.stateNumber = 1;
		RuleStartState s1 = ruleStart(1, 2);
		RuleStopState e1 = makeRulePair(s1, 1);
		e1.stateNumber = 3;
		addStates(synAtn, s0, e0, s1, e1);
		synAtn.ruleToStartState = new RuleStartState[] { s0, s1 };
		synAtn.ruleToStopState = new RuleStopState[] { e0, e1 };

		// Rule 0: separate states for epsilon/predicate, terminal, and rule transitions (zero mixed-transition warnings!)
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.ruleIndex = 0;
		sle.stateNumber = synAtn.states.size();
		sle.decision = 0;
		synAtn.addState(sle);
		synAtn.decisionToState.add(sle);
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		le.stateNumber = synAtn.states.size();
		synAtn.addState(le);
		BasicState midEps = addBasic(synAtn, 0);
		BasicState midTok = addBasic(synAtn, 0);
		BasicState midRule = addBasic(synAtn, 0);
		s0.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(midEps));
		sle.addTransition(new EpsilonTransition(le));
		le.addTransition(new AtomTransition(e0, 1));
		midEps.addTransition(new PrecedencePredicateTransition(midTok, 2));
		midEps.addTransition(new PrecedencePredicateTransition(midRule, 0));
		midTok.addTransition(new SetTransition(e0, IntervalSet.of(Token.EOF)));
		midTok.addTransition(new WildcardTransition(e0));
		midRule.addTransition(new RuleTransition(s0, 0, 5, e0)); // self-call (L430 false)
		midRule.addTransition(new RuleTransition(s1, 1, 0, e0)); // unreachable/dead rule 1 (L303 false)

		Grammar synG = tool.createGrammar(tool.parse("SynMdt.g4", new ANTLRStringStream(
			"grammar SynMdt; r0 : 'a' ; r1 : 'b' ;")));
		synG.fileName = "SynMdt.g4";
		tool.process(synG, false);
		synG.atn = synAtn;
		assertNotNull(MinDerivationTable.build(synG));

		// Also test isSyntheticPrecedenceStar on LeftRecursiveRule with all LoopEndState false branches (L92-96)
		StarLoopEntryState lrSle = new StarLoopEntryState();
		lrSle.ruleIndex = g.getRule("e").index;
		lrSle.addTransition(new EpsilonTransition(midEps));
		lrSle.addTransition(new EpsilonTransition(midEps)); // exit not LoopEndState (L92)
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, lrSle));

		StarLoopEntryState lrSle0 = new StarLoopEntryState();
		lrSle0.ruleIndex = g.getRule("e").index;
		LoopEndState le0 = new LoopEndState();
		lrSle0.addTransition(new EpsilonTransition(midEps));
		lrSle0.addTransition(new EpsilonTransition(le0)); // 0 transitions (L94)
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, lrSle0));

		le0.addTransition(new PrecedencePredicateTransition(e0, 0)); // epsilon transition not EpsilonTransition.class (L95)
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, lrSle0));

		StarLoopEntryState lrSleNonStop = new StarLoopEntryState();
		lrSleNonStop.ruleIndex = g.getRule("e").index;
		LoopEndState leNonStop = new LoopEndState();
		leNonStop.epsilonOnlyTransitions = true;
		leNonStop.addTransition(new EpsilonTransition(midEps)); // target not RuleStopState (L96)
		lrSleNonStop.addTransition(new EpsilonTransition(midEps));
		lrSleNonStop.addTransition(new EpsilonTransition(leNonStop));
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, lrSleNonStop));
	}

	@Test
	public void testMinDerivationTableLeftFactoringAndSuffixFinderClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. MinDerivationTable:
		//    - isSyntheticPrecedenceStar with epsilonOnlyTransitions=true & 0 transitions (L94)
		//    - PrecedencePredicateTransition where precedence < curPrec (L293 false!)
		//    - WildcardTransition with maxTok == 0 (L477 false!)
		//    - > MAX_MIN_DERIVATION_LEN (128) exponential grammar (L188, L305) & uninhabited right-rec rule (L185, L203, L303)
		Grammar lrG = tool.createGrammar(tool.parse("MdtLr.g4", new ANTLRStringStream(
			"grammar MdtLr; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ;")));
		lrG.fileName = "MdtLr.g4";
		tool.process(lrG, false);
		StarLoopEntryState sleZero = new StarLoopEntryState();
		sleZero.ruleIndex = lrG.getRule("e").index;
		LoopEndState leEmpty = new LoopEndState();
		leEmpty.epsilonOnlyTransitions = true; // 0 transitions -> hits L94 false!
		sleZero.addTransition(new EpsilonTransition(new BasicState()));
		sleZero.addTransition(new EpsilonTransition(leEmpty));
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(lrG, sleZero));
		assertEquals(org.antlr.v4.runtime.Token.INVALID_TYPE,
			MinDerivationTable.firstNonEofToken(new WildcardTransition(new BasicState()), 0));

		// r0 calls r1 with precedence 5; r1 has PrecedencePredicateTransition(prec=2) so 2 >= 5 is FALSE (L293)!
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState p0 = new RuleStartState();
		RuleStopState q0 = makeRulePair(p0, 0);
		RuleStartState p1 = new RuleStartState();
		RuleStopState q1 = makeRulePair(p1, 1);
		BasicState blocked = new BasicState();
		blocked.ruleIndex = 1;
		addStates(precAtn, p0, q0, p1, q1, blocked);
		precAtn.ruleToStartState = new RuleStartState[] { p0, p1 };
		precAtn.ruleToStopState = new RuleStopState[] { q0, q1 };
		p0.addTransition(new RuleTransition(p1, 1, 5, q0));
		p1.addTransition(new PrecedencePredicateTransition(blocked, 2)); // 2 < curPrec(5) -> L293 false!
		blocked.addTransition(new AtomTransition(q1, 1));
		Grammar precG = tool.createGrammar(tool.parse("PrecMdt.g4", new ANTLRStringStream(
			"grammar PrecMdt; r0 : r1 ; r1 : 'a' ;")));
		precG.fileName = "PrecMdt.g4";
		tool.process(precG, false);
		precG.atn = precAtn;
		MinDerivationTable precTbl = MinDerivationTable.build(precG);
		assertNull("precedence-blocked state must have null prefix", precTbl.getMinPrefixTokens(blocked.stateNumber));

		// Exponential chain > 128 tokens (L188 & L305) + uninhabited right-recursive rule (L185, L203, L303)
		Grammar expG = tool.createGrammar(tool.parse("ExpMdt.g4", new ANTLRStringStream(
			"grammar ExpMdt;\n" +
			"s : c0 'z' | 'a' dead | dead 'b' | 'ok' ;\n" +
			"dead : 'x' dead ;\n" +
			"c0 : c1 c1 ; c1 : c2 c2 ; c2 : c3 c3 ; c3 : c4 c4 ;\n" +
			"c4 : c5 c5 ; c5 : c6 c6 ; c6 : c7 c7 ; c7 : 'a' 'b' ;\n")));
		expG.fileName = "ExpMdt.g4";
		tool.process(expG, false);
		MinDerivationTable expTbl = MinDerivationTable.build(expG);
		assertNull("rule > MAX_MIN_DERIVATION_LEN must return null", expTbl.getMinRuleTokens(expG.getRule("c0").index));
		assertNull("uninhabited right-rec rule must return null", expTbl.getMinRuleTokens(expG.getRule("dead").index));

		// 2. LeftFactoringRuleTransformer remaining branches:
		//    - COMBINED_FACTOR with includeFactoredElement=false -> IllegalArgumentException (L567)
		//    - consecutive factored alts with #altLabel -> canCombineFactoredAlts false (L512)
		//    - single-alt block with ELEMENT_OPTIONS -> unwrapSingleAltBlock null (L775)
		//    - direct positive closure a+ & multi-alt nested block (L767, L815)
		//    - detached ASSIGN AST with null RULE ancestor (L651)
		ErrorQueue lfEq = new ErrorQueue();
		Tool lfTool = ToolTestSupport.newQuietTool(lfEq);
		Grammar lfG = lfTool.createGrammar(lfTool.parse("LfDeep.g4", new ANTLRStringStream(
			"grammar LfDeep;\n" +
			"s1 @leftfactor{a} : a+ 'z' | (<assoc=right> a 'w') | (a 'p' | a 'q') 'r' | 'u' ;\n" +
			"s2 @leftfactor{a} : a 'x' #A1 | a 'y' #A2 | 'v' #A3 ;\n" +
			"a : 'a' ;\n")));
		lfG.fileName = "LfDeep.g4";
		lfTool.process(lfG, false);
		assertEquals("left-factoring grammar should compile cleanly: " + lfEq.errors, 0, lfEq.errors.size());

		LeftFactoringRuleTransformer lft = new LeftFactoringRuleTransformer(lfG.ast, lfG.rules, lfG);
		org.antlr.v4.tool.ast.AltAST dummyAlt = new org.antlr.v4.tool.ast.AltAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		dummyAlt.addChild(new org.antlr.v4.tool.ast.RuleRefAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "a")));
		try {
			lft.translateLeftFactoredAlternative(
				dummyAlt, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, false);
			org.junit.Assert.fail("expected IllegalArgumentException for COMBINED_FACTOR without factored element");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("combined"));
		}
		// Detached ASSIGN node (no RULE ancestor, currentRuleName == null) -> L651
		org.antlr.v4.tool.ast.GrammarAST detachedAssign = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ASSIGN, "="));
		detachedAssign.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "x")));
		detachedAssign.addChild(new org.antlr.v4.tool.ast.RuleRefAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "a")));
		java.util.logging.Logger lftLogger = java.util.logging.Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		java.util.logging.Level prevLvl = lftLogger.getLevel();
		lftLogger.setLevel(java.util.logging.Level.OFF);
		try {
			assertNull(lft.translateLeftFactoredElement(
				detachedAssign, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.FULL_FACTOR, false));
		}
		finally {
			lftLogger.setLevel(prevLvl);
		}

		// 3. LeftFactoringRuleTransformer: multi-alt nested block inside rule variant (L428, L767),
		//    all-unfactored PARTIAL_UNFACTORED (L433), unwrapSingleAltBlock non-ALT & empty ALT (L771, L775),
		//    canCombineFactoredAlts with prev.altLabel == null && cur.altLabel != null (L512)
		ErrorQueue lf2Eq = new ErrorQueue();
		Tool lf2Tool = ToolTestSupport.newQuietTool(lf2Eq);
		Grammar lf2G = lf2Tool.createGrammar(lf2Tool.parse("LfNested.g4", new ANTLRStringStream(
			"grammar LfNested;\n" +
			"s @leftfactor{a} : b '1' | '2' ;\n" +
			"b : (a 'x' | a 'y') 'k' | 'w' ;\n" +
			"u : 'p' | 'q' ;\n" +
			"a : 'a' ;\n")));
		lf2G.fileName = "LfNested.g4";
		lf2Tool.process(lf2G, false);
		assertEquals("nested left-factor grammar must compile cleanly: " + lf2Eq.errors, 0, lf2Eq.errors.size());

		LeftFactoringRuleTransformer lft2 = new LeftFactoringRuleTransformer(lf2G.ast, lf2G.rules, lf2G);
		Method unwrapM = LeftFactoringRuleTransformer.class.getDeclaredMethod(
			"unwrapSingleAltBlock", org.antlr.v4.tool.ast.GrammarAST.class);
		unwrapM.setAccessible(true);
		org.antlr.v4.tool.ast.BlockAST nonAltBlk = new org.antlr.v4.tool.ast.BlockAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
		nonAltBlk.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.OPTIONS, "OPTIONS")));
		assertNull(unwrapM.invoke(lft2, nonAltBlk));
		org.antlr.v4.tool.ast.BlockAST emptyAltBlk = new org.antlr.v4.tool.ast.BlockAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
		emptyAltBlk.addChild(new org.antlr.v4.tool.ast.AltAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT")));
		assertNotNull(unwrapM.invoke(lft2, emptyAltBlk));

		Method canCombM = LeftFactoringRuleTransformer.class.getDeclaredMethod(
			"canCombineFactoredAlts", boolean.class, org.antlr.v4.tool.ast.AltAST.class, org.antlr.v4.tool.ast.AltAST.class);
		canCombM.setAccessible(true);
		org.antlr.v4.tool.ast.AltAST unlbl = new org.antlr.v4.tool.ast.AltAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		org.antlr.v4.tool.ast.AltAST lbl = new org.antlr.v4.tool.ast.AltAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		lbl.altLabel = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "L"));
		assertEquals(Boolean.FALSE, canCombM.invoke(null, true, unlbl, lbl));
		assertEquals(Boolean.FALSE, canCombM.invoke(null, true, lbl, unlbl));

		// 4. WitnessSentenceBuilder: literal name len 1 / bad quote (L216), implicitLexer.atn == null (L219),
		//    empty lexeme from nullable lexer rule (L221), > 32 char lexer rule (L284), control-char lexer rule (L303)
		Grammar wsbG = tool.createGrammar(tool.parse("WsbEdges.g4", new ANTLRStringStream(
			"grammar WsbEdges;\n" +
			"s : EMPTY_L | LONG_L | CTRL_L ;\n" +
			"EMPTY_L : 'a'? ;\n" +
			"LONG_L : 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' ;\n" +
			"CTRL_L : '\\u0001' ;\n")));
		wsbG.fileName = "WsbEdges.g4";
		tool.process(wsbG, false);
		int emptyTok = wsbG.getTokenType("EMPTY_L");
		int longTok = wsbG.getTokenType("LONG_L");
		int ctrlTok = wsbG.getTokenType("CTRL_L");
		assertNotNull(WitnessSentenceBuilder.toConcreteSourceText(wsbG, new int[] { emptyTok, longTok, ctrlTok }));
		wsbG.implicitLexer.atn = null;
		assertNotNull(WitnessSentenceBuilder.toConcreteSourceText(wsbG, new int[] { emptyTok }));
	}

	@Test
	public void testMinDerivationTableAndWitnessFinderRemainingBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. MinDerivationTable edge branches:
		//    - ruleToStartState[r] == null (L153, L249)
		//    - RuleTransition with callee < 0 / >= nRules / follow < 0 / >= nStates (L185, L303, L430)
		//    - EpsilonTransition & AtomTransition with tgt < 0 / >= nStates (L196, L203)
		//    - atn.states.get(i) == null at reachable prefix index (L283)
		//    - firstNonEofToken with non-Wildcard transition (L477)
		assertEquals(org.antlr.v4.runtime.Token.INVALID_TYPE,
			MinDerivationTable.firstNonEofToken(new EpsilonTransition(new BasicState()), 4));

		ATN mdtAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = new RuleStartState();
		RuleStopState re0 = makeRulePair(rs0, 0);
		BasicState bEps = new BasicState();
		bEps.ruleIndex = 0;
		BasicState bAtom = new BasicState();
		bAtom.ruleIndex = 0;
		BasicState negTgt = basicAt(-1, 0);
		BasicState oobTgt = basicAt(999, 0);
		RuleStartState negCallee = ruleStart(-1, 0);
		RuleStartState oobCallee = ruleStart(99, 0);
		addStates(mdtAtn, rs0, re0, bEps, bAtom);
		// Slot 4 is null in atn.states; wire an epsilon from rs0 to a ghost state whose stateNumber == 4!
		mdtAtn.states.add(null);
		BasicState ghostNullSlot = new BasicState(); ghostNullSlot.stateNumber = 4;
		mdtAtn.ruleToStartState = new RuleStartState[] { rs0, null };
		mdtAtn.ruleToStopState = new RuleStopState[] { re0, null };
		rs0.addTransition(new EpsilonTransition(bEps));
		rs0.addTransition(new EpsilonTransition(bAtom));
		rs0.addTransition(new EpsilonTransition(ghostNullSlot)); // sets prefLen[4] = 0 -> L283 s == null!
		bEps.addTransition(new RuleTransition(negCallee, -1, 0, re0));
		bEps.addTransition(new RuleTransition(oobCallee, 99, 0, re0));
		bAtom.addTransition(new AtomTransition(re0, 1));
		Grammar mdtG = tool.createGrammar(tool.parse("MdtEdge.g4", new ANTLRStringStream("grammar MdtEdge; r0 : 'a' ; r1 : 'b' ;")));
		mdtG.fileName = "MdtEdge.g4";
		tool.process(mdtG, false);
		mdtG.atn = mdtAtn;
		MinDerivationTable mdtTbl = MinDerivationTable.build(mdtG);
		assertNotNull(mdtTbl.getMinRuleTokens(0));
		assertNull(mdtTbl.getMinRuleTokens(1));
		// Also test relaxSuffixPass directly with negative/OOB follow & target stateNumbers (L185, L196, L203)
		bEps.addTransition(new RuleTransition(rs0, 0, 0, negTgt));
		bEps.addTransition(new RuleTransition(rs0, 0, 0, oobTgt));
		bEps.addTransition(new EpsilonTransition(negTgt));
		bEps.addTransition(new EpsilonTransition(oobTgt));
		bAtom.addTransition(new AtomTransition(negTgt, 1));
		bAtom.addTransition(new AtomTransition(oobTgt, 1));
		Method relaxSufM = MinDerivationTable.class.getDeclaredMethod(
			"relaxSuffixPass", ATN.class, int.class, int.class, int.class,
			int[].class, int[][].class, int[].class, int[][].class);
		relaxSufM.setAccessible(true);
		int ns = mdtAtn.states.size();
		int[] sLen = new int[ns];
		java.util.Arrays.fill(sLen, Integer.MAX_VALUE / 4);
		sLen[re0.stateNumber] = 0;
		int[][] sTok = new int[ns][];
		sTok[re0.stateNumber] = new int[0];
		int[] rLen = new int[] { 1, Integer.MAX_VALUE / 4 };
		int[][] rTok = new int[][] { new int[] { 1 }, null };
		relaxSufM.invoke(null, mdtAtn, ns, 2, 4, sLen, sTok, rLen, rTok);

		// 2. AtnConflictWitnessFinder:
		//    - next.size() > MAX_CONFIGS_PER_BFS_STATE -> L265-266 (1 ML + 1 B!)
		//    - buildRuleCallers with r < 0 / >= nRules / followState == null (L175)
		//    - searchDecision with ds.ruleIndex < 0 (L231), tight stepBudget mid-loop (L236, L250)
		//    - buildCandidateWithSuffix with c1 == null / c2 == null & stepBudget[0] == 0 (L304, L307, L311, L315)
		//    - closure with ctx == null, EMPTY_LOCAL_STATE_KEY, ret < 0, duplicate up (seen.add == false), rIdx < 0 / >= len (L395, L399, L405, L414)
		ATN fanAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState fr0 = new RuleStartState();
		RuleStopState fs0 = makeRulePair(fr0, 0);
		org.antlr.v4.runtime.atn.BasicBlockStartState fanDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		fanDec.ruleIndex = -1;
		fanDec.decision = 0;
		BasicState arm1 = new BasicState();
		arm1.ruleIndex = 0;
		BasicState arm2 = new BasicState();
		arm2.ruleIndex = 0;
		BasicState after1 = new BasicState();
		after1.ruleIndex = 0;
		BasicState after2 = new BasicState();
		after2.ruleIndex = 0;
		addStates(fanAtn, fr0, fs0, fanDec, arm1, arm2, after1, after2);
		fanAtn.ruleToStartState = new RuleStartState[] { fr0 };
		fanAtn.ruleToStopState = new RuleStopState[] { fs0 };
		fanAtn.decisionToState.add(fanDec);
		fr0.addTransition(new EpsilonTransition(fanDec));
		fanDec.addTransition(new EpsilonTransition(arm1));
		fanDec.addTransition(new EpsilonTransition(arm2));
		arm1.addTransition(new AtomTransition(after1, 1));
		arm2.addTransition(new AtomTransition(after2, 1));
		// Fan out after1 to 270 distinct target states (> MAX_CONFIGS_PER_BFS_STATE = 256) so step(..., 1) overflows!
		for (int i = 0; i < 270; i++) {
			after1.addTransition(new EpsilonTransition(addBasic(fanAtn, 0)));
		}
		// Add bad RuleTransitions for buildRuleCallers (L175) AFTER MinDerivationTable.build
		after2.addTransition(new RuleTransition(negCallee, -1, 0, fs0));
		after2.addTransition(new RuleTransition(oobCallee, 99, 0, fs0));

		Grammar fanG = tool.createGrammar(tool.parse("FanFind.g4", new ANTLRStringStream("grammar FanFind; r0 : 'a' ;")));
		fanG.fileName = "FanFind.g4";
		tool.process(fanG, false);
		fanG.atn = fanAtn;
		MinDerivationTable fanTbl = MinDerivationTable.build(fanG);
		after2.addTransition(new RuleTransition(fr0, 0, 0, null));
		assertTrue(AtnConflictWitnessFinder.findCandidates(fanG, fanTbl).isEmpty());

		// searchDecision with large budget -> fanAtn overflows MAX_CONFIGS_PER_BFS_STATE (L265-266!),
		// plus tiny budgets (L236, L250) and unreachable decision with ruleIndex = -1 (L231)
		Method searchM = AtnConflictWitnessFinder.class.getDeclaredMethod(
			"searchDecision", ATN.class, org.antlr.v4.runtime.atn.DecisionState.class,
			MinDerivationTable.class, int[].class, org.antlr.v4.runtime.atn.ATNState[][].class, int[].class);
		searchM.setAccessible(true);
		org.antlr.v4.runtime.atn.ATNState[][] emptyCallers = new org.antlr.v4.runtime.atn.ATNState[][] { new org.antlr.v4.runtime.atn.ATNState[0] };
		assertNull(searchM.invoke(null, fanAtn, fanDec, fanTbl, new int[] { 1 }, emptyCallers, new int[] { 10_000 }));
		assertNull(searchM.invoke(null, fanAtn, fanDec, fanTbl, new int[] { 1 }, emptyCallers, new int[] { 0 }));
		assertNull(searchM.invoke(null, fanAtn, fanDec, fanTbl, new int[] { 1 }, emptyCallers, new int[] { 2 }));
		org.antlr.v4.runtime.atn.BasicBlockStartState unreachDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		unreachDec.ruleIndex = -1;
		unreachDec.decision = 1;
		fanAtn.addState(unreachDec);
		unreachDec.addTransition(new EpsilonTransition(fs0));
		assertNull(searchM.invoke(null, fanAtn, unreachDec, fanTbl, new int[] { 1 }, emptyCallers, new int[] { 50 }));

		// buildCandidateWithSuffix with stepBudget == 0 (L307, L315) and missing alt config (L304, L311)
		Method buildCwM = AtnConflictWitnessFinder.class.getDeclaredMethod(
			"buildCandidateWithSuffix", ATN.class, org.antlr.v4.runtime.atn.DecisionState.class, int.class,
			int[].class, int[].class, org.antlr.v4.runtime.atn.ATNConfigSet.class, java.util.BitSet.class,
			MinDerivationTable.class, int[].class, int[].class);
		buildCwM.setAccessible(true);
		java.util.BitSet alts12 = new java.util.BitSet();
		alts12.set(1, 3);
		org.antlr.v4.runtime.atn.ATNConfigSet onlyAlt1 = new org.antlr.v4.runtime.atn.ATNConfigSet();
		onlyAlt1.add(org.antlr.v4.runtime.atn.ATNConfig.create(fs0, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		org.antlr.v4.runtime.atn.ATNConfigSet emptySet = new org.antlr.v4.runtime.atn.ATNConfigSet();
		org.antlr.v4.runtime.atn.ATNConfigSet bothSameStop = new org.antlr.v4.runtime.atn.ATNConfigSet();
		bothSameStop.add(org.antlr.v4.runtime.atn.ATNConfig.create(fs0, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		bothSameStop.add(org.antlr.v4.runtime.atn.ATNConfig.create(fs0, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		assertNotNull(buildCwM.invoke(null, fanAtn, fanDec, 0, new int[0], new int[0], onlyAlt1, alts12, fanTbl, new int[] { 1 }, new int[] { 0 }));
		assertNotNull(buildCwM.invoke(null, fanAtn, fanDec, 0, new int[0], new int[0], emptySet, alts12, fanTbl, new int[] { 1 }, new int[] { 0 }));
		assertNotNull(buildCwM.invoke(null, fanAtn, fanDec, 0, new int[0], new int[0], bothSameStop, alts12, fanTbl, new int[] { 1 }, new int[] { 0 }));

		// closureRuleStop edge branches (L395, L399, L405, L414)
		Method closureStopM = AtnConflictWitnessFinder.class.getDeclaredMethod(
			"closureRuleStop", ATN.class, org.antlr.v4.runtime.atn.ATNConfig.class, int.class,
			org.antlr.v4.runtime.atn.ATNState.class, org.antlr.v4.runtime.atn.ATNConfigSet.class,
			org.antlr.v4.runtime.atn.ATNState[][].class, java.util.ArrayDeque.class, java.util.ArrayDeque.class, java.util.Set.class);
		closureStopM.setAccessible(true);
		org.antlr.v4.runtime.atn.ATNConfigSet outCfg = new org.antlr.v4.runtime.atn.ATNConfigSet();
		java.util.ArrayDeque<org.antlr.v4.runtime.atn.ATNConfig> wk = new java.util.ArrayDeque<org.antlr.v4.runtime.atn.ATNConfig>();
		java.util.ArrayDeque<Integer> dp = new java.util.ArrayDeque<Integer>();
		java.util.Set<org.antlr.v4.runtime.atn.ATNConfig> seen = new java.util.HashSet<org.antlr.v4.runtime.atn.ATNConfig>();
		// ctx == null with rIdx < 0 & rIdx >= ruleCallers.length (L395, L414)
		RuleStopState negS = new RuleStopState(); negS.ruleIndex = -1;
		RuleStopState oobS = new RuleStopState(); oobS.ruleIndex = 9;
		closureStopM.invoke(null, fanAtn, org.antlr.v4.runtime.atn.ATNConfig.create(negS, 1, null), 0, negS, outCfg, emptyCallers, wk, dp, seen);
		closureStopM.invoke(null, fanAtn, org.antlr.v4.runtime.atn.ATNConfig.create(oobS, 1, null), 0, oobS, outCfg, emptyCallers, wk, dp, seen);
		// ArrayPredictionContext with EMPTY_LOCAL_STATE_KEY, ret < 0, and duplicate valid ret (L399, L405)
		org.antlr.v4.runtime.atn.PredictionContext pBadNeg = org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(-5);
		org.antlr.v4.runtime.atn.PredictionContext pValid = org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(fs0.stateNumber);
		org.antlr.v4.runtime.atn.PredictionContext pMixed = org.antlr.v4.runtime.atn.PredictionContext.join(pBadNeg, pValid);
		org.antlr.v4.runtime.atn.ATNConfig validCfg = org.antlr.v4.runtime.atn.ATNConfig.create(fs0, 1, pMixed);
		closureStopM.invoke(null, fanAtn, validCfg, 1, fs0, outCfg, emptyCallers, wk, dp, seen);
		closureStopM.invoke(null, fanAtn, validCfg, 1, fs0, outCfg, emptyCallers, wk, dp, seen); // seen.add == false -> L405!
		org.antlr.v4.runtime.atn.PredictionContext pWithLocalKey = org.antlr.v4.runtime.atn.PredictionContext.join(
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL, pValid);
		closureStopM.invoke(null, fanAtn, org.antlr.v4.runtime.atn.ATNConfig.create(fs0, 1, pWithLocalKey), 1, fs0, outCfg, emptyCallers, wk, dp, seen);
		assertFalse(outCfg.isEmpty());
	}
}
