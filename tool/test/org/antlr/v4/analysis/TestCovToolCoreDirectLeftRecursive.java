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
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RangeAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link DirectLeftRecursiveAstMatcher} and
 * {@link DirectLeftRecursiveRuleAnalyzer}.
 */
public class TestCovToolCoreDirectLeftRecursive {

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static GrammarAST elemOptsValid() {
		GrammarAST opts = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		opts.addChild(node(ANTLRParser.ID, "flag"));
		for (int valType : new int[] {
			ANTLRParser.ID, ANTLRParser.STRING_LITERAL, ANTLRParser.ACTION, ANTLRParser.INT
		}) {
			GrammarAST assign = node(ANTLRParser.ASSIGN, "=");
			assign.addChild(node(ANTLRParser.ID, "k"));
			assign.addChild(node(valType, "v"));
			opts.addChild(assign);
		}
		return opts;
	}

	private static BlockAST simpleValidBlock() {
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		blk.addChild(alt);
		return blk;
	}

	@Test
	public void testAstMatcherExhaustivePositiveAndNegativeShapes() {
		// matchExceptionGroup: valid catch+finally, invalid catch child count/arg/act, invalid finally, trailing node
		GrammarAST ruleWithCatch = node(ANTLRParser.RULE, "RULE");
		GrammarAST catchOk = node(ANTLRParser.CATCH, "catch");
		catchOk.addChild(node(ANTLRParser.ARG_ACTION, "Ex e"));
		catchOk.addChild(node(ANTLRParser.ACTION, "{}"));
		GrammarAST finOk = node(ANTLRParser.FINALLY, "finally");
		finOk.addChild(node(ANTLRParser.ACTION, "{}"));
		ruleWithCatch.addChild(catchOk);
		ruleWithCatch.addChild(finOk);
		assertTrue(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleWithCatch, 0, 2));
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleWithCatch, 0, 3));

		GrammarAST badCatch1 = node(ANTLRParser.RULE, "RULE");
		GrammarAST c1 = node(ANTLRParser.CATCH, "catch");
		c1.addChild(node(ANTLRParser.ARG_ACTION, "Ex e"));
		badCatch1.addChild(c1);
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(badCatch1, 0, 1));

		GrammarAST badCatch2 = node(ANTLRParser.RULE, "RULE");
		GrammarAST c2 = node(ANTLRParser.CATCH, "catch");
		c2.addChild(node(ANTLRParser.ID, "wrong"));
		c2.addChild(node(ANTLRParser.ACTION, "{}"));
		badCatch2.addChild(c2);
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(badCatch2, 0, 1));

		GrammarAST badCatch3 = node(ANTLRParser.RULE, "RULE");
		GrammarAST c3 = node(ANTLRParser.CATCH, "catch");
		c3.addChild(node(ANTLRParser.ARG_ACTION, "Ex e"));
		c3.addChild(node(ANTLRParser.ID, "wrong"));
		badCatch3.addChild(c3);
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(badCatch3, 0, 1));

		GrammarAST badFin1 = node(ANTLRParser.RULE, "RULE");
		badFin1.addChild(node(ANTLRParser.FINALLY, "finally"));
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(badFin1, 0, 1));

		GrammarAST badFin2 = node(ANTLRParser.RULE, "RULE");
		GrammarAST f2 = node(ANTLRParser.FINALLY, "finally");
		f2.addChild(node(ANTLRParser.ID, "notAction"));
		badFin2.addChild(f2);
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(badFin2, 0, 1));

		// isRuleModifier: PUBLIC/PRIVATE/PROTECTED, non-modifier, node with children
		assertTrue(DirectLeftRecursiveAstMatcher.isRuleModifier(node(ANTLRParser.PUBLIC, "public")));
		assertTrue(DirectLeftRecursiveAstMatcher.isRuleModifier(node(ANTLRParser.PRIVATE, "private")));
		assertTrue(DirectLeftRecursiveAstMatcher.isRuleModifier(node(ANTLRParser.PROTECTED, "protected")));
		assertFalse(DirectLeftRecursiveAstMatcher.isRuleModifier(node(ANTLRParser.ID, "x")));
		GrammarAST modWithChild = node(ANTLRParser.PUBLIC, "public");
		modWithChild.addChild(node(ANTLRParser.ID, "x"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRuleModifier(modWithChild));

		// isLeafOfType
		assertFalse(DirectLeftRecursiveAstMatcher.isLeafOfType(null, ANTLRParser.ID));
		assertFalse(DirectLeftRecursiveAstMatcher.isLeafOfType(modWithChild, ANTLRParser.PUBLIC));

		// isRecurse: null, RULE_REF (match, mismatch, with children), ASSIGN/PLUS_ASSIGN (valid, bad lhs, bad rhs)
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(null, "e"));
		assertTrue(DirectLeftRecursiveAstMatcher.isRecurse(node(ANTLRParser.RULE_REF, "e"), "e"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(node(ANTLRParser.RULE_REF, "other"), "e"));
		GrammarAST rrChild = node(ANTLRParser.RULE_REF, "e");
		rrChild.addChild(node(ANTLRParser.ARG_ACTION, "1"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(rrChild, "e"));

		GrammarAST assignRec = node(ANTLRParser.ASSIGN, "=");
		assignRec.addChild(node(ANTLRParser.ID, "a"));
		assignRec.addChild(node(ANTLRParser.RULE_REF, "e"));
		assertTrue(DirectLeftRecursiveAstMatcher.isRecurse(assignRec, "e"));

		GrammarAST plusRec = node(ANTLRParser.PLUS_ASSIGN, "+=");
		plusRec.addChild(node(ANTLRParser.ID, "a"));
		plusRec.addChild(node(ANTLRParser.RULE_REF, "e"));
		assertTrue(DirectLeftRecursiveAstMatcher.isRecurse(plusRec, "e"));

		GrammarAST badAssign1 = node(ANTLRParser.ASSIGN, "=");
		badAssign1.addChild(node(ANTLRParser.ID, "a"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(badAssign1, "e"));

		GrammarAST badAssign2 = node(ANTLRParser.ASSIGN, "=");
		badAssign2.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		badAssign2.addChild(node(ANTLRParser.RULE_REF, "e"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(badAssign2, "e"));

		GrammarAST badAssign3 = node(ANTLRParser.ASSIGN, "=");
		badAssign3.addChild(node(ANTLRParser.ID, "a"));
		badAssign3.addChild(node(ANTLRParser.TOKEN_REF, "E"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(badAssign3, "e"));

		GrammarAST badAssign4 = node(ANTLRParser.ASSIGN, "=");
		badAssign4.addChild(node(ANTLRParser.ID, "a"));
		badAssign4.addChild(rrChild);
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(badAssign4, "e"));

		GrammarAST badAssign5 = node(ANTLRParser.ASSIGN, "=");
		badAssign5.addChild(node(ANTLRParser.ID, "a"));
		badAssign5.addChild(node(ANTLRParser.RULE_REF, "other"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(badAssign5, "e"));

		// isElementOptions: valid all value types + invalid shapes
		assertTrue(DirectLeftRecursiveAstMatcher.isElementOptions(elemOptsValid()));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(null));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(node(ANTLRParser.OPTIONS, "OPTIONS")));

		GrammarAST badOpt1 = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST idWithChild = node(ANTLRParser.ID, "flag");
		idWithChild.addChild(node(ANTLRParser.ID, "sub"));
		badOpt1.addChild(idWithChild);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(badOpt1));

		GrammarAST badOpt2 = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST badValAssign = node(ANTLRParser.ASSIGN, "=");
		badValAssign.addChild(node(ANTLRParser.ID, "k"));
		badValAssign.addChild(node(ANTLRParser.RULE_REF, "badVal"));
		badOpt2.addChild(badValAssign);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(badOpt2));

		GrammarAST badOpt3 = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST valWithChild = node(ANTLRParser.ASSIGN, "=");
		valWithChild.addChild(node(ANTLRParser.ID, "k"));
		valWithChild.addChild(idWithChild);
		badOpt3.addChild(valWithChild);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(badOpt3));

		// isEpsilonElement
		assertFalse(DirectLeftRecursiveAstMatcher.isEpsilonElement(null));
		assertTrue(DirectLeftRecursiveAstMatcher.isEpsilonElement(node(ANTLRParser.EPSILON, "EPSILON")));
		GrammarAST badEps = node(ANTLRParser.EPSILON, "EPSILON");
		badEps.addChild(node(ANTLRParser.ID, "x"));
		assertFalse(DirectLeftRecursiveAstMatcher.isEpsilonElement(badEps));
		GrammarAST predWithOpt = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		predWithOpt.addChild(elemOptsValid());
		assertTrue(DirectLeftRecursiveAstMatcher.isEpsilonElement(predWithOpt));
		GrammarAST actBad = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		actBad.addChild(node(ANTLRParser.ID, "bad"));
		assertFalse(DirectLeftRecursiveAstMatcher.isEpsilonElement(actBad));

		// isElement: RULE_REF (0, 1 arg, 1 opts, 2 arg+opts, 3 bad), DOT, NOT, RANGE (atoms incl RULE_REF/DOT/WILDCARD/bad),
		//            ASSIGN/PLUS_ASSIGN, SET (empty, valid w/ opts, invalid), BLOCK (w/ leading ACTION, empty, bad alt),
		//            OPTIONAL/CLOSURE/POSITIVE_CLOSURE, default
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(null));
		RuleRefAST rr1 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rr1.addChild(elemOptsValid());
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(rr1));
		RuleRefAST rr2 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rr2.addChild(node(ANTLRParser.ARG_ACTION, "1"));
		rr2.addChild(elemOptsValid());
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(rr2));
		RuleRefAST rr3 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rr3.addChild(node(ANTLRParser.ID, "bad"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(rr3));

		GrammarAST dotOk = node(ANTLRParser.DOT, ".");
		dotOk.addChild(node(ANTLRParser.ID, "pkg"));
		dotOk.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(dotOk));
		GrammarAST dotBad = node(ANTLRParser.DOT, ".");
		dotBad.addChild(node(ANTLRParser.ID, "pkg"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(dotBad));

		NotAST notOk = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		notOk.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(notOk));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"))));

		// RANGE tests isAtom across RULE_REF(with arg), STRING_LITERAL(with opts), WILDCARD, DOT, and invalid atom
		RangeAST rangeOk = new RangeAST(new CommonToken(ANTLRParser.RANGE, ".."));
		TerminalAST sLitOpt = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		sLitOpt.addChild(elemOptsValid());
		rangeOk.addChild(sLitOpt);
		rangeOk.addChild(dotOk);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(rangeOk));

		RangeAST rangeRrWild = new RangeAST(new CommonToken(ANTLRParser.RANGE, ".."));
		rangeRrWild.addChild(rr2);
		rangeRrWild.addChild(node(ANTLRParser.WILDCARD, "."));
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(rangeRrWild));

		RangeAST rangeBad = new RangeAST(new CommonToken(ANTLRParser.RANGE, ".."));
		rangeBad.addChild(node(ANTLRParser.ID, "notAtom"));
		rangeBad.addChild(node(ANTLRParser.WILDCARD, "."));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(rangeBad));

		// SET: empty, valid with ELEMENT_OPTIONS, invalid element type, too many children
		SetAST emptySet = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(emptySet));
		SetAST validSet = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		validSet.addChild(sLitOpt);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(validSet));
		SetAST badSet1 = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		badSet1.addChild(node(ANTLRParser.RULE_REF, "r"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(badSet1));
		SetAST badSet2 = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		TerminalAST badSetElem = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		badSetElem.addChild(node(ANTLRParser.ID, "bad"));
		badSet2.addChild(badSetElem);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(badSet2));

		// BLOCK with leading ACTION, alt with ELEMENT_OPTIONS, empty block, empty alt, bad alt opts
		BlockAST blkWithAct = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkWithAct.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		AltAST altWithOpts = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		altWithOpts.addChild(elemOptsValid());
		altWithOpts.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		blkWithAct.addChild(altWithOpts);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(blkWithAct));

		BlockAST actionOnlyBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		actionOnlyBlk.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(actionOnlyBlk));

		BlockAST badAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST optOnlyAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		optOnlyAlt.addChild(elemOptsValid());
		badAltBlk.addChild(optOnlyAlt);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(badAltBlk));

		BlockAST badAltOptBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST badAltOpt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		badAltOpt.addChild(badOpt1);
		badAltOpt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		badAltOptBlk.addChild(badAltOpt);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(badAltOptBlk));

		// Quantifiers & unknown node type
		OptionalBlockAST opt = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		opt.addChild(simpleValidBlock());
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(opt));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), null)));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(node(ANTLRParser.ID, "unknown")));
	}

	@Test
	public void testDirectAnalyzerMalformedRulesAndNullTokenStream() {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("LrEdge.g4", new ANTLRStringStream(
			"grammar LrEdge;\ne : e '+' e | ID ;\nID : [a-z]+ ;\n"));
		Grammar g = tool.createGrammar(root);

		// hasImmediateRecursiveRuleRefs: no BLOCK, empty alt, alt with ELEMENT_OPTIONS only, alt with ELEMENT_OPTIONS + rec
		GrammarAST noBlkRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		assertFalse(DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(noBlkRule, "e"));
		BlockAST optOnlyBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST emptyAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		AltAST optOnlyAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		optOnlyAlt.addChild(elemOptsValid());
		optOnlyBlk.addChild(emptyAlt);
		optOnlyBlk.addChild(optOnlyAlt);
		noBlkRule.addChild(optOnlyBlk);
		assertFalse(DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(noBlkRule, "e"));

		// analyzeRule rejections on malformed RuleASTs
		GrammarAST validRule = (GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		validRule.g = g;
		DirectLeftRecursiveRuleAnalyzer analyzer = new DirectLeftRecursiveRuleAnalyzer(validRule, tool, "e");
		assertFalse(analyzer.analyzeRule(null));
		assertFalse(analyzer.analyzeRule(node(ANTLRParser.BLOCK, "BLOCK")));

		RuleAST badIdRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badIdRule.addChild(node(ANTLRParser.TOKEN_REF, "E"));
		badIdRule.addChild(simpleValidBlock());
		assertFalse(analyzer.analyzeRule(badIdRule));

		// Rule with PUBLIC modifier + bad RETURNS
		RuleAST badRet = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badRet.addChild(node(ANTLRParser.RULE_REF, "e"));
		badRet.addChild(node(ANTLRParser.PUBLIC, "public"));
		badRet.addChild(node(ANTLRParser.RETURNS, "returns"));
		assertFalse(analyzer.analyzeRule(badRet));

		// Bad LOCALS
		RuleAST badLoc = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badLoc.addChild(node(ANTLRParser.RULE_REF, "e"));
		badLoc.addChild(node(ANTLRParser.LOCALS, "locals"));
		assertFalse(analyzer.analyzeRule(badLoc));

		// Empty OPTIONS
		RuleAST emptyOpts = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		emptyOpts.addChild(node(ANTLRParser.RULE_REF, "e"));
		emptyOpts.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		assertFalse(analyzer.analyzeRule(emptyOpts));

		// Bad AT action
		RuleAST badAt = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badAt.addChild(node(ANTLRParser.RULE_REF, "e"));
		GrammarAST atNode = node(ANTLRParser.AT, "@");
		atNode.addChild(node(ANTLRParser.ID, "init"));
		badAt.addChild(atNode);
		assertFalse(analyzer.analyzeRule(badAt));

		// Missing BLOCK
		RuleAST noBlock = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		noBlock.addChild(node(ANTLRParser.RULE_REF, "e"));
		noBlock.addChild(node(ANTLRParser.ID, "notBlock"));
		assertFalse(analyzer.analyzeRule(noBlock));

		// Empty BLOCK
		RuleAST emptyBlkRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		emptyBlkRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		emptyBlkRule.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		assertFalse(analyzer.analyzeRule(emptyBlkRule));

		// Non-AltAST child inside BLOCK
		RuleAST nonAltRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		nonAltRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST bNonAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		bNonAlt.addChild(node(ANTLRParser.ID, "x"));
		nonAltRule.addChild(bNonAlt);
		assertFalse(analyzer.analyzeRule(nonAltRule));

		// AltAST with wrong token type, bad ELEMENT_OPTIONS, empty after ELEMENT_OPTIONS, bad element
		RuleAST badAltTypeRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badAltTypeRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST b1 = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		b1.addChild(new AltAST(new CommonToken(ANTLRParser.ID, "wrong")));
		badAltTypeRule.addChild(b1);
		assertFalse(analyzer.analyzeRule(badAltTypeRule));

		RuleAST badAltElemOptsRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badAltElemOptsRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST b2 = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST a2 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST invalidOpts = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		invalidOpts.addChild(node(ANTLRParser.TOKEN_REF, "BAD"));
		a2.addChild(invalidOpts);
		b2.addChild(a2);
		badAltElemOptsRule.addChild(b2);
		assertFalse(analyzer.analyzeRule(badAltElemOptsRule));

		RuleAST emptyAfterOptsRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		emptyAfterOptsRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST b3 = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST a3 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		a3.addChild(elemOptsValid());
		b3.addChild(a3);
		emptyAfterOptsRule.addChild(b3);
		assertFalse(analyzer.analyzeRule(emptyAfterOptsRule));

		RuleAST badElemRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		badElemRule.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST b4 = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST a4 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		a4.addChild(node(ANTLRParser.ID, "badElem"));
		b4.addChild(a4);
		badElemRule.addChild(b4);
		assertFalse(analyzer.analyzeRule(badElemRule));

		// addPrecedenceArgToRules null and no RULE_REF
		assertNull(analyzer.addPrecedenceArgToRules(null, 2));
		AltAST noRefAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		noRefAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		assertEquals(noRefAlt, analyzer.addPrecedenceArgToRules(noRefAlt, 2));

		// tool.log = true branch in renderJavaArtificialOpPrecRule
		assertTrue(analyzer.analyzeRule(validRule));
		tool.log = true;
		String rendered = analyzer.renderJavaArtificialOpPrecRule();
		assertTrue(rendered.contains("{_prec("));
	}

	@Test
	public void testSynthesizedAstRenderingAndLargeTokenSpanMap() {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("SynthLr.g4", new ANTLRStringStream(
			"grammar SynthLr;\ne : e '+' e | ID ;\nID : [a-z]+ ;\n"));
		Grammar g = tool.createGrammar(root);
		GrammarAST ruleAst = (GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		ruleAst.g = g;
		DirectLeftRecursiveRuleAnalyzer analyzer = new DirectLeftRecursiveRuleAnalyzer(ruleAst, tool, "e");

		// Build synthesized AltAST (tokenStartIndex == -1) containing every node kind handled by renderSynthesizedAst
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.setTokenStartIndex(-1);
		alt.setTokenStopIndex(-1);
		alt.addChild(elemOptsValid());
		alt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));

		// BLOCK with OPTIONS + 2 alts
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blk.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST ba1 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		ba1.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		AltAST ba2 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		ba2.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'b'")));
		blk.addChild(ba1);
		blk.addChild(ba2);

		// Non-greedy OPTIONAL, greedy CLOSURE, non-greedy POSITIVE_CLOSURE
		OptionalBlockAST optNg = new OptionalBlockAST(
			ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), new CommonToken(ANTLRParser.QUESTION, "?"));
		optNg.addChild(blk);
		alt.addChild(optNg);

		StarBlockAST starG = new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), null);
		starG.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "C")));
		alt.addChild(starG);

		PlusBlockAST plusNg = new PlusBlockAST(
			ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), new CommonToken(ANTLRParser.QUESTION, "?"));
		plusNg.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "D")));
		alt.addChild(plusNg);

		// NOT + SET
		NotAST notSet = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		SetAST setAst = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		setAst.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "X")));
		setAst.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "Y")));
		notSet.addChild(setAst);
		alt.addChild(notSet);

		// ASSIGN and PLUS_ASSIGN
		GrammarAST assign = node(ANTLRParser.ASSIGN, "=");
		assign.addChild(node(ANTLRParser.ID, "lhs"));
		assign.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "T1")));
		alt.addChild(assign);

		GrammarAST plusAssign = node(ANTLRParser.PLUS_ASSIGN, "+=");
		plusAssign.addChild(node(ANTLRParser.ID, "xs"));
		plusAssign.addChild(node(ANTLRParser.WILDCARD, "."));
		alt.addChild(plusAssign);

		// RULE_REF with ARG_ACTION and multiple options (including null option value)
		RuleRefAST rr = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rr.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		rr.setOption("p", node(ANTLRParser.INT, "3"));
		rr.setOption("flag", null);
		alt.addChild(rr);

		// ACTION, SEMPRED, default node with text, default node with null text
		alt.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ act(); }")));
		alt.addChild(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{ ok }")));
		alt.addChild(node(ANTLRParser.ID, "rawTok"));
		alt.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, null)));

		String rendered = analyzer.text(alt);
		assertEquals("(A | 'b')?? C* D+? ~(X | Y) lhs=T1 xs+=. sub[1]<p=3,flag> { act(); } { ok }? rawTok ", rendered);

		// Span > 4096 triggers byTokenMap path in text() and indexAltSubtree()
		StringBuilder bigGrammar = new StringBuilder("grammar BigSpan;\ne : e '+' ");
		for (int i = 0; i < 1500; i++) {
			bigGrammar.append("ID ");
		}
		bigGrammar.append("e | ID ;\nID : [a-z]+ ;\n");
		GrammarRootAST bigRoot = tool.parse("BigSpan.g4", new ANTLRStringStream(bigGrammar.toString()));
		Grammar bigG = tool.createGrammar(bigRoot);
		GrammarAST bigRule = (GrammarAST) bigRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		bigRule.g = bigG;
		DirectLeftRecursiveRuleAnalyzer bigAnalyzer = new DirectLeftRecursiveRuleAnalyzer(bigRule, tool, "e");
		assertTrue(bigAnalyzer.analyzeRule(bigRule));
		assertEquals(1, bigAnalyzer.binaryAlts.size());
		assertTrue(bigAnalyzer.binaryAlts.get(1).altText.contains("ID<tokenIndex="));
	}
}
