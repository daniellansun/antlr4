/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Exhaustive branch and guard tests for {@link LeftFactoringRuleTransformer}.
 */
public class TestCovIter1ToolCoreLeftFactoring {

	private static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	private static LeftFactoringRuleTransformer makeTransformer(String grammarText, Map<String, Rule> outRules) {
		Tool tool = new Tool();
		tool.addListener(new SilentListener());
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		RuleCollector rc = new RuleCollector(g);
		rc.process(root);
		for (Rule r : rc.rules.values()) {
			g.defineRule(r);
			outRules.put(r.name, r);
		}
		return new LeftFactoringRuleTransformer(root, outRules, g);
	}

	@Test
	public void testLeftFactoringRuleTransformerGuardsAndQuantifierExpansion() {
		String grammarText =
			"grammar LfGuards;\n" +
			"start\n" +
			"@leftfactor { , fact , }\n" +
			"    : fact? 'a'\n" +
			"    | fact* 'b'\n" +
			"    | fact+? 'c'\n" +
			"    | fact?\n" +
			"    | fact*\n" +
			"    | ( <assoc=right> fact ) 'd'\n" +
			"    | x=fact 'e'\n" +
			"    | 'z'\n" +
			"    ;\n" +
			"fact : ID ;\n" +
			"withArg[int k] : ID ;\n" +
			"ID : [a-z]+ ;\n";

		Map<String, Rule> rules = new HashMap<String, Rule>();
		LeftFactoringRuleTransformer t = makeTransformer(grammarText, rules);

		java.util.logging.Logger lfLog = java.util.logging.Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		java.util.logging.Level prevLevel = lfLog.getLevel();
		lfLog.setLevel(java.util.logging.Level.SEVERE);
		try {
		// Exercises token-name skip (ID), comma-trimmed empty segment, OPTIONAL/CLOSURE leaving empty alt -> EPSILON,
		// non-greedy +?, soleAlt with ELEMENT_OPTIONS, labeled rule ref warning
		t.translateLeftFactoredRules();
		assertNotNull(rules.get("start"));

		// parseFactoredRuleNames with non-braced text (no '{' / '}')
		ActionAST bareAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "fact"));
		rules.get("start").namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, bareAct);
		t.translateLeftFactoredRules();

		// validateFactoredRuleNames throws UnsupportedOperationException for rule with args
		ActionAST argAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{withArg}"));
		rules.get("start").namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, argAct);
		try {
			t.translateLeftFactoredRules();
			fail("Expected UnsupportedOperationException for rule with args");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("arguments"));
		}

		// Direct guard checks on expandOptionalQuantifiersForAlt / expandOptionalQuantifiersForBlock / translateLeftFactoredDecision
		AltAST emptyAlt = new AltAST(ANTLRParser.ALT);
		assertNull(t.expandOptionalQuantifiersForAlt(emptyAlt));

		BlockAST blkWithEmptyAlt = new BlockAST(ANTLRParser.BLOCK);
		blkWithEmptyAlt.addChild(new AltAST(ANTLRParser.ALT));
		assertFalse(t.expandOptionalQuantifiersForBlock(blkWithEmptyAlt, false));
		assertFalse(t.translateLeftFactoredDecision(
			blkWithEmptyAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, true));

		// syncRuleAltsIfTopLevel when rule is absent from _rules
		RuleAST orphanRule = new RuleAST(ANTLRParser.RULE);
		orphanRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "notInMap")));
		BlockAST orphanBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST okAlt = new AltAST(ANTLRParser.ALT);
		okAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
		orphanBlk.addChild(okAlt);
		orphanRule.addChild(orphanBlk);
		assertTrue(t.expandOptionalQuantifiersForBlock(orphanBlk, false));

		// translateLeftFactoredAlternative guards & EPSILON behavior
		AltAST epsAlt = new AltAST(ANTLRParser.ALT);
		epsAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		try {
			t.translateLeftFactoredAlternative(epsAlt, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, true);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) { }
		try {
			t.translateLeftFactoredAlternative(epsAlt, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, false);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) { }
		assertSame(epsAlt, t.translateLeftFactoredAlternative(epsAlt, "fact", false,
			LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, false));
		assertNull(t.translateLeftFactoredAlternative(epsAlt, "fact", false,
			LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

		// translateLeftFactoredElement guards
		RuleRefAST factRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact"));
		try {
			t.translateLeftFactoredElement(factRef, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, true);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) { }
		try {
			t.translateLeftFactoredElement(factRef, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, true);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) { }

		// translateRuleRefElement throws on factoredRule with args
		try {
			t.translateLeftFactoredElement(factRef, "withArg", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) { }

		// translateLabeledElement without RuleAST ancestor (falls back to "<unknown>")
		GrammarAST assign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "lbl")));
		assign.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
		assertNull(t.translateLeftFactoredElement(assign, "fact", false,
			LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

		// translatePositiveClosureElement with non-greedy PlusBlockAST
		PlusBlockAST ngPlus = new PlusBlockAST(
			ANTLRParser.POSITIVE_CLOSURE,
			new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"),
			new CommonToken(ANTLRParser.QUESTION, "?"));
		ngPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
		GrammarAST translatedPlus = t.translateLeftFactoredElement(ngPlus, "fact", false,
			LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true);
		assertNotNull(translatedPlus);

		// computeAndRegisterRuleVariants defensive IllegalStateException when PARTIAL_UNFACTORED fails
		Map<String, Rule> rules2 = new HashMap<String, Rule>();
		Tool tool2 = new Tool();
		tool2.addListener(new SilentListener());
		GrammarRootAST root2 = tool2.parseGrammarFromString("grammar LfBadState; a : fact 'x' | 'y'; fact : ID; ID : 'a';");
		Grammar g2 = new Grammar(tool2, root2);
		RuleCollector rc2 = new RuleCollector(g2);
		rc2.process(root2);
		for (Rule r : rc2.rules.values()) {
			g2.defineRule(r);
			rules2.put(r.name, r);
		}
		LeftFactoringRuleTransformer failUnfactored = new LeftFactoringRuleTransformer(root2, rules2, g2) {
			@Override
			protected boolean translateLeftFactoredDecision(GrammarAST block, String factoredRule, boolean variant, DecisionFactorMode mode, boolean includeFactoredElement) {
				if (mode == DecisionFactorMode.PARTIAL_UNFACTORED) {
					return false;
				}
				return super.translateLeftFactoredDecision(block, factoredRule, variant, mode, includeFactoredElement);
			}
		};
		try {
			failUnfactored.createLeftFactoredRuleVariant(rules2.get("a"), "fact");
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("unfactored"));
		}
		}
		finally {
			lfLog.setLevel(prevLevel);
		}
	}
}
