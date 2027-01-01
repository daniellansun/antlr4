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
		RuleStartState rs0 = new RuleStartState(); rs0.ruleIndex = 0; rs0.stateNumber = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0; stop0.stateNumber = 1;
		rs0.stopState = stop0;
		chainAtn.addState(rs0); chainAtn.addState(stop0);
		chainAtn.ruleToStartState = new RuleStartState[] { rs0 };
		chainAtn.ruleToStopState = new RuleStopState[] { stop0 };
		BasicState headA = new BasicState(); headA.ruleIndex = 0; headA.stateNumber = chainAtn.states.size(); chainAtn.addState(headA);
		BasicState headB = new BasicState(); headB.ruleIndex = 0; headB.stateNumber = chainAtn.states.size(); chainAtn.addState(headB);
		rs0.addTransition(new EpsilonTransition(headA));
		rs0.addTransition(new EpsilonTransition(headB));
		BasicState curA = headA;
		BasicState curB = headB;
		for (int i = 0; i < AtnConflictWitnessFinder.MAX_SUFFIX_DEPTH + 3; i++) {
			BasicState na = new BasicState(); na.ruleIndex = 0; na.stateNumber = chainAtn.states.size(); chainAtn.addState(na);
			BasicState nb = new BasicState(); nb.ruleIndex = 0; nb.stateNumber = chainAtn.states.size(); chainAtn.addState(nb);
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
		RuleStartState s0 = new RuleStartState(); s0.ruleIndex = 0; s0.stateNumber = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0; e0.stateNumber = 1;
		s0.stopState = e0;
		RuleStartState s1 = new RuleStartState(); s1.ruleIndex = 1; s1.stateNumber = 2;
		RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1; e1.stateNumber = 3;
		s1.stopState = e1;
		synAtn.addState(s0); synAtn.addState(e0); synAtn.addState(s1); synAtn.addState(e1);
		synAtn.ruleToStartState = new RuleStartState[] { s0, s1 };
		synAtn.ruleToStopState = new RuleStopState[] { e0, e1 };

		// Rule 0: separate states for epsilon/predicate, terminal, and rule transitions (zero mixed-transition warnings!)
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.ruleIndex = 0; sle.stateNumber = synAtn.states.size(); sle.decision = 0;
		synAtn.addState(sle); synAtn.decisionToState.add(sle);
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0; le.stateNumber = synAtn.states.size();
		synAtn.addState(le);
		BasicState midEps = new BasicState(); midEps.ruleIndex = 0; midEps.stateNumber = synAtn.states.size(); synAtn.addState(midEps);
		BasicState midTok = new BasicState(); midTok.ruleIndex = 0; midTok.stateNumber = synAtn.states.size(); synAtn.addState(midTok);
		BasicState midRule = new BasicState(); midRule.ruleIndex = 0; midRule.stateNumber = synAtn.states.size(); synAtn.addState(midRule);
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
		leNonStop.addTransition(new EpsilonTransition(midEps)); // target not RuleStopState (L96)
		lrSleNonStop.addTransition(new EpsilonTransition(midEps));
		lrSleNonStop.addTransition(new EpsilonTransition(leNonStop));
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, lrSleNonStop));
	}
}
