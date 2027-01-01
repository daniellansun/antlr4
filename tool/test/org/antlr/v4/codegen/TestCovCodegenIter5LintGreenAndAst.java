/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-5 branch-completion sweep across {@link JavaFastPathPerfLint},
 * {@link GreenCstCodeGenSupport}, {@link AstProjectionDefaultInferrer},
 * {@link AstProjectionValidator}, and {@link FlatCstActionLoweringHelper}.
 */
public class TestCovCodegenIter5LintGreenAndAst {

	private static Grammar loadGrammar(String grammarText, String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertNotNull("Grammar ATN must build", g.atn);
		return g;
	}

	@Test
	public void testJavaFastPathPerfLintBaseContextAndSingleAltLabeledBranches() {
		// 1) Labeled-alt rule with baseContext pointing to:
		//    - a rule with args (line 260!)
		//    - a rule with locals (line 260!)
		//    - a rule with returns (line 260!)
		//    - a non-existent baseContext (line 258!)
		//    - a single-alt labeled rule where top-level block is NOT a DecisionState (line 305!)
		String gText =
			"grammar PlBaseCtx;\n" +
			"baseArgs[int x] : A ;\n" +
			"baseLocs locals [int y] : A ;\n" +
			"baseRets returns [int z] : A ;\n" +
			"subArgs : A #sA1 | B #sA2 ;\n" +
			"subLocs : A #sL1 | B #sL2 ;\n" +
			"subRets : A #sR1 | B #sR2 ;\n" +
			"oneAlt : {_ctx != null}? A #onlyOne ;\n" +
			"A : 'a' ; B : 'b' ;\n";
		Grammar g = loadGrammar(gText);
		g.getRule("subArgs").setBaseContext("baseArgs");
		g.getRule("subLocs").setBaseContext("baseLocs");
		g.getRule("subRets").setBaseContext("baseRets");
		List<JavaFastPathPerfLint.Finding> findings = JavaFastPathPerfLint.analyze(g);
		StringBuilder allMsg = new StringBuilder();
		for (JavaFastPathPerfLint.Finding f : findings) {
			allMsg.append(f.code).append(':').append(f.message).append('\n');
		}
		String report = allMsg.toString();
		assertTrue("Expected PL202 baseContext args/locals/returns diagnostic: " + report,
			report.contains("baseContext rule 'baseArgs'")
				&& report.contains("baseContext rule 'baseLocs'")
				&& report.contains("baseContext rule 'baseRets'"));

		// Also test non-existent baseContext (line 258!)
		Grammar badBase = loadGrammar(
			"grammar PlMissingBase;\n" +
			"r : A #a1 | B #a2 ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		badBase.getRule("r").setBaseContext("ghostRule");
		List<JavaFastPathPerfLint.Finding> fBad = JavaFastPathPerfLint.analyze(badBase);
		boolean sawNonCanonical = false;
		for (JavaFastPathPerfLint.Finding f : fBad) {
			if (f.message.contains("does not resolve to a canonical base rule")) {
				sawNonCanonical = true;
			}
		}
		assertTrue("Expected canonical baseContext PL202 finding", sawNonCanonical);

		// Also test left-recursive rule with nullable recursive alt (hits lines 190, 203!)
		Grammar nullLr = loadGrammar(
			"grammar PlNullLr;\n" +
			"e : e A? | B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		List<JavaFastPathPerfLint.Finding> fNullLr = JavaFastPathPerfLint.analyze(nullLr);
		boolean sawNullable = false;
		for (JavaFastPathPerfLint.Finding f : fNullLr) {
			if (f.message.contains("nullable or empty on FIRST_1")) {
				sawNullable = true;
			}
		}
		assertTrue("Expected nullable FIRST_1 PL201 finding", sawNullable);
	}

	@Test
	public void testGreenCstPreambleGuardsAndAstDefaultInferrerAndActionLoweringBranches() {
		// 1) GreenCstCodeGenSupport.isSyntheticLeftRecPreambleAction edge guards (lines 168, 172, 176!)
		Tool t = new Tool();
		t.removeListeners();
		t.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = t.parseGrammarFromString("grammar GPre; e : e '+' e | A ; A : 'a' ;");
		Grammar g = t.createGrammar(root);
		t.process(g, false);
		CodeGenerator cg = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(cg);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);

		Rule eRule = g.getRule("e");
		assertNotNull(eRule);
		// Add a `{}` action with null atnState (hits line 168!)
		ActionAST nullStateAct = new ActionAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}"));
		nullStateAct.atnState = null;
		eRule.actions.add(nullStateAct);
		file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(pf, g, file.parser);
		assertNull("Empty {} action with null atnState is not synthetic preamble", file.parser.flatCstMethods);
		eRule.actions.remove(nullStateAct);

		// Temporarily mark RuleStartState.isPrecedenceRule = false (hits line 172!)
		RuleStartState rs = g.atn.ruleToStartState[eRule.index];
		boolean savedPrec = rs.isPrecedenceRule;
		try {
			rs.isPrecedenceRule = false;
			file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(pf, g, file.parser);
			assertNull(file.parser.flatCstMethods);
		}
		finally {
			rs.isPrecedenceRule = savedPrec;
		}

		// 2) AstProjectionDefaultInferrer: expansion cap hit inside CLOSURE / OPTIONAL / SET / multi-alt BLOCK
		//    (lines 121, 143, 152!) + AstProjectionValidator edge branches (sealed rule with 0 variants, unknown rule!)
		Grammar astG = loadGrammar(
			"grammar AstCaps;\n" +
			"root : (A B)* (C D)? (A | B) (A C | B D) ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n");
		AstProjectionSpecParser.AstSpec emptySpec = new AstProjectionSpecParser.AstSpec();
		AstProjectionValidator.AstModel astModel = AstProjectionValidator.buildAndValidate(astG, emptySpec);
		assertNotNull(astModel);
		org.antlr.v4.tool.ast.AltAST altAst = AstProjectionDefaultInferrer.collectOuterAltAsts(astG.getRule("root")).get(0);
		// Exhaust visit cap right before CLOSURE / OPTIONAL / SET / BLOCK children (hits lines 121, 143, 152!)
		for (int remaining = 1; remaining <= 12; remaining++) {
			AstProjectionDefaultInferrer.extractRawElements(
				astG, altAst, emptySpec, astModel,
				new int[] { 0, AstProjectionDefaultInferrer.MAX_AST_EXPANSION_VISITS - remaining });
		}

		// AstProjectionValidator: capitalize(null) / capitalize("") indirectly & sealed rule with 0 alts
		Rule rRoot = astG.getRule("root");
		int savedNumAlts = rRoot.numberOfAlts;
		try {
			rRoot.numberOfAlts = 0;
			AstProjectionSpecParser.AstSpec sealedSpec = new AstProjectionSpecParser.AstSpec();
			sealedSpec.sealedRules.add("root");
			assertNull("Sealed rule with 0 variants must fail validation (lines 345-347)",
				AstProjectionValidator.buildAndValidate(astG, sealedSpec));
		}
		finally {
			rRoot.numberOfAlts = savedNumAlts;
		}

		// 3) FlatCstActionLoweringHelper branch sweep: SetAttr, TokenPropertyRef_*, LocalRef valid/invalid, null chunk
		Set<String> locals = new HashSet<String>(Collections.singleton("x"));
		Set<String> singleToks = new HashSet<String>(Collections.singleton("tok"));
		Set<String> forbidden = new HashSet<String>(Collections.singleton("bad"));
		Set<String> roOut = new HashSet<String>();

		Action badLocal = new Action(pf, (ActionAST) null);
		badLocal.chunks = Collections.<ActionChunk>singletonList(new LocalRef(null, "notALocal"));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badLocal, locals, singleToks, forbidden, roOut));

		Action badSetAttr = new Action(pf, (ActionAST) null);
		badSetAttr.chunks = Collections.<ActionChunk>singletonList(
			new SetAttr(null, "notALocal", Collections.<ActionChunk>emptyList()));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badSetAttr, locals, singleToks, forbidden, roOut));

		Action goodSetAttr = new Action(pf, (ActionAST) null);
		goodSetAttr.chunks = Collections.<ActionChunk>singletonList(
			new SetAttr(null, "x", Collections.<ActionChunk>singletonList(new TokenPropertyRef_type(null, "tok"))));
		assertTrue(FlatCstActionLoweringHelper.validateAction(goodSetAttr, locals, singleToks, forbidden, roOut));
		assertTrue(roOut.contains("tok"));

		Action badTokProp = new Action(pf, (ActionAST) null);
		badTokProp.chunks = Arrays.<ActionChunk>asList(
			new TokenPropertyRef_text(null, "unknownTok"),
			new TokenPropertyRef_index(null, "tok"));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badTokProp, locals, singleToks, forbidden, roOut));
	}
}
