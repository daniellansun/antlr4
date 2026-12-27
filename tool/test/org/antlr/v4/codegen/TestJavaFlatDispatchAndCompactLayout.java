/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget;
import org.antlr.v4.codegen.CodegenTestSupport.TargetFlag;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Package-scoped unit tests for {@link JavaFlatDispatchOptimizer},
 * {@link OutputModelController#analyzeActionChunks}, and
 * {@link JavaCompactLayoutOptimizer}.
 */
public class TestJavaFlatDispatchAndCompactLayout {

	@Test
	public void testFlatDispatchOptimizerActionChunksAndCompactLayoutOptimizer() throws Exception {
		Grammar g = buildGrammar(
			"grammar FlatLay;\ns : A B C D E F G H I J K L M N ;\nr : (A | B | C) . s (A)? (A B)? ;\nstarR : (A)* ;\n" +
			"A:'a';B:'b';C:'c';D:'d';E:'e';F:'f';G:'g';H:'h';I:'i';J:'j';K:'k';L:'l';M:'m';N:'n';",
			false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		ParserFile model = (ParserFile) ctrl.buildParserOutputModel(false);
		Rule sRule = g.getRule("s");
		Rule rRule = g.getRule("r");
		Action tplAct = new Action(pf, new StructDecl(pf, sRule), (ST) null);
		tplAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, new ST("x")));

		// 1. JavaFlatDispatchOptimizer: populateFlatActions, populateFlatSempreds, populateAllowListedSempredTexts
		LexerFactory lexFac = new LexerFactory(new CodeGenerator(g.getImplicitLexer()));
		OutputModelController lexCtrl = new OutputModelController(lexFac);
		lexFac.setController(lexCtrl);
		Lexer lexModel = ((LexerFile) lexCtrl.buildLexerOutputModel(false)).lexer;
		lexModel.actionFuncs = null;
		JavaFlatDispatchOptimizer.populateFlatActions(pf, lexModel);
		lexModel.actionFuncs = new LinkedHashMap<Rule, RuleActionFunction>();
		RuleActionFunction raf1 = new RuleActionFunction(pf, sRule, "RuleContext");
		lexModel.actionFuncs.put(sRule, raf1);
		JavaFlatDispatchOptimizer.populateFlatActions(pf, lexModel);
		assertNull(lexModel.flatActions);
		raf1.actions.put(null, tplAct);
		JavaFlatDispatchOptimizer.populateFlatActions(pf, lexModel);
		raf1.actions.clear();
		raf1.actions.put(0, tplAct);
		RuleActionFunction raf2 = new RuleActionFunction(pf, rRule, "RuleContext");
		raf2.actions.put(0, tplAct);
		lexModel.actionFuncs.put(rRule, raf2);
		JavaFlatDispatchOptimizer.populateFlatActions(pf, lexModel);
		assertNull(lexModel.flatActions);

		Recognizer semModel = model.parser;
		semModel.flatSempreds = null;
		semModel.sempredFuncs = null;
		JavaFlatDispatchOptimizer.populateFlatSempreds(pf, g, semModel, true);
		semModel.sempredFuncs = new LinkedHashMap<Rule, RuleSempredFunction>();
		RuleSempredFunction rsf1 = new RuleSempredFunction(pf, sRule, "SContext");
		semModel.sempredFuncs.put(sRule, rsf1);
		JavaFlatDispatchOptimizer.populateFlatSempreds(pf, g, semModel, false);
		assertNull(semModel.flatSempreds);
		rsf1.actions.put(null, tplAct);
		JavaFlatDispatchOptimizer.populateFlatSempreds(pf, g, semModel, false);
		rsf1.actions.clear();
		rsf1.actions.put(0, null);
		JavaFlatDispatchOptimizer.populateFlatSempreds(pf, g, semModel, false);
		assertNotNull(semModel.flatSempreds);
		semModel.flatSempreds = null;
		RuleSempredFunction rsf2 = new RuleSempredFunction(pf, rRule, "RContext");
		rsf2.actions.put(0, null);
		semModel.sempredFuncs.put(rRule, rsf2);
		JavaFlatDispatchOptimizer.populateFlatSempreds(pf, g, semModel, false);
		assertNull(semModel.flatSempreds);

		Grammar gNullSem = new Grammar("grammar NS; r : A ; A:'a';");
		gNullSem.sempreds = null;
		JavaFlatDispatchOptimizer.populateAllowListedSempredTexts(pf, null, semModel);
		JavaFlatDispatchOptimizer.populateAllowListedSempredTexts(pf, gNullSem, semModel);
		Grammar gAllow = buildGrammar("grammar AllowE; s : {true}? A | B ; A:'a'; B:'b';");
		Rule aeRule = gAllow.getRule("s");
		PredAST unmapped = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		PredAST nullTxt = new PredAST(new CommonToken(ANTLRParser.SEMPRED, (String) null));
		gAllow.sempreds.put(nullTxt, 77);
		aeRule.actions.add(unmapped);
		aeRule.actions.add(nullTxt);
		Rule nullActsR = new Rule(gAllow, "nullActs", aeRule.ast, 1);
		nullActsR.actions = null;
		gAllow.rules.put("nullRule", null);
		gAllow.rules.put("nullActs", nullActsR);
		JavaFlatDispatchOptimizer.populateAllowListedSempredTexts(
			(ParserFactory) createController(new CodeGenerator(gAllow), false).delegate, gAllow, semModel);
		assertNotNull(semModel.allowListedSempredTexts);

		// 2. OutputModelController.analyzeActionChunks (exhaustive family check)
		OutputModelController.ActionRefs refs = new OutputModelController.ActionRefs();
		OutputModelController.analyzeActionChunks(null, refs);
		assertFalse(refs.referencesLocalCtx || refs.referencesPredIndex);
		OutputModelController.analyzeActionChunks(Collections.<ActionChunk>singletonList(null), refs);
		assertFalse(refs.referencesLocalCtx || refs.referencesPredIndex);
		OutputModelController.analyzeActionChunks(Arrays.<ActionChunk>asList(
			new ThisRulePropertyRef_parser(null, "r"), new RulePropertyRef_parser(null, "r"),
			new NonLocalAttrRef(null, "o", "v", 1)), refs);
		assertFalse(refs.referencesLocalCtx || refs.referencesPredIndex);

		refs.reset();
		OutputModelController.analyzeActionChunks(Collections.<ActionChunk>singletonList(
			new SetNonLocalAttr(null, "o", "v", 1, Collections.<ActionChunk>singletonList(new ActionText(null, "predIndex == 0")))), refs);
		assertTrue(!refs.referencesLocalCtx && refs.referencesPredIndex);
		refs.reset();
		OutputModelController.analyzeActionChunks(Collections.<ActionChunk>singletonList(
			new SetNonLocalAttr(null, "o", "v", 1, Collections.<ActionChunk>singletonList(new ArgRef(null, "x")))), refs);
		assertTrue(refs.referencesLocalCtx && !refs.referencesPredIndex);
		refs.reset();
		OutputModelController.analyzeActionChunks(Collections.<ActionChunk>singletonList(
			new SetAttr(null, "v", Collections.<ActionChunk>singletonList(new ActionText(null, "predIndex + 1")))), refs);
		assertTrue(refs.referencesLocalCtx && refs.referencesPredIndex);

		for (ActionChunk ch : Arrays.<ActionChunk>asList(
			new ArgRef(null, "x"), new LocalRef(null, "v"), new RetValueRef(null, "r"), new QRetValueRef(null, "r", "v"),
			new TokenRef(null, "A"), new LabelRef(null, "l"), new ListLabelRef(null, "ls"), new TokenPropertyRef(null, "t"),
			new TokenPropertyRef_text(null, "A"), new RulePropertyRef(null, "r"), new RulePropertyRef_ctx(null, "p"),
			new ThisRulePropertyRef_ctx(null, "s"))) {
			refs.reset();
			OutputModelController.analyzeActionChunks(Collections.singletonList(ch), refs);
			assertTrue(refs.referencesLocalCtx && !refs.referencesPredIndex);
		}
		refs.reset();
		OutputModelController.analyzeActionChunks(Arrays.<ActionChunk>asList(null, new ActionTemplate(null, new ST("x"))), refs);
		assertTrue(refs.referencesLocalCtx && refs.referencesPredIndex);
		refs.reset();
		OutputModelController.analyzeActionChunks(Collections.<ActionChunk>singletonList(new ActionChunk(null) { }), refs);
		assertTrue(refs.referencesLocalCtx && refs.referencesPredIndex);

		// 3. JavaCompactLayoutOptimizer edge guards, width limits, non-fused target, null/empty blocks
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, null);
		RuleFunction nullCodeRf = pf.rule(sRule);
		nullCodeRf.code = null;
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, nullCodeRf);
		assertNull(nullCodeRf.code);
		RuleFunction emptyRf = pf.rule(sRule);
		emptyRf.code = Collections.emptyList();
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, emptyRf);

		CodeGenerator noFusedGen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new ConfigurableJavaTarget(this)
					.set(TargetFlag.FUSED_STATE_MATCH, false)
					.set(TargetFlag.COMPACT_ALT_BLOCKS, false)
					.set(TargetFlag.COMPACT_BITMASK_TESTS, false);
			}
		};
		OutputModelController nfCtrl = createController(noFusedGen, false);
		ParserFactory nfPf = (ParserFactory) nfCtrl.delegate;
		RuleFunction nfRf = nfPf.rule(rRule);
		nfCtrl.currentRule.push(nfRf);
		nfCtrl.setCurrentOuterMostAlt(rRule.alt[1]);
		nfCtrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(nfPf, rRule.alt[1]);
		CodeBlockForAlt wideBlk = new CodeBlockForAlt(nfPf);
		nfCtrl.setCurrentBlock(wideBlk);
		GrammarAST rBlk = (GrammarAST) rRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		TerminalAST tokA = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		wideBlk.addOp(new MatchToken(nfPf, tokA));
		wideBlk.addOp(new Wildcard(nfPf, (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.WILDCARD)));
		wideBlk.addOp(new MatchSet(nfPf, (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.SET)));
		wideBlk.addOp(new InvokeRule(nfPf, (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.RULE_REF), null));
		wideBlk.addOp(null);
		nfRf.code = Collections.<SrcOp>singletonList(wideBlk);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(nfPf, nfRf);
		assertEquals(5, wideBlk.ops.size());

		// Long line (> MAX_LINE_CHARS), > MAX_GROUP_OPS (8), null alts/ops, null names, non-simple last op
		ctrl.currentRule.push(pf.rule(sRule));
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);
		ctrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(pf, sRule.alt[1]);
		CodeBlockForAlt longBlk = new CodeBlockForAlt(pf);
		CodeBlockForAlt manyShort = new CodeBlockForAlt(pf);
		for (int i = 0; i < 6; i++) {
			MatchToken mt = new MatchToken(pf, tokA);
			mt.name = "VERY_LONG_TOKEN_IDENTIFIER_NAME_FOR_LINE_WIDTH_LIMIT_" + i;
			longBlk.addOp(mt);
		}
		for (int i = 0; i < 8; i++) {
			MatchToken mt = new MatchToken(pf, tokA);
			mt.name = "A";
			manyShort.addOp(mt);
		}

		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		LL1StarBlockSingleAlt nullAltsStar = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		nullAltsStar.alts = null;
		CodeBlockForAlt nullOpsBlk = new CodeBlockForAlt(pf);
		nullOpsBlk.ops = null;
		LL1StarBlockSingleAlt nullOpsStar = new LL1StarBlockSingleAlt(pf, starAst, Arrays.asList(null, nullOpsBlk));

		CodeBlockForAlt edgeWidths = new CodeBlockForAlt(pf);
		edgeWidths.omitBraces = true;
		edgeWidths.addLocalDecl(new TokenDecl(pf, "loc"));
		MatchToken nnMt = new MatchToken(pf, tokA);
		nnMt.name = null;
		nnMt.labels = Collections.<Decl>singletonList(new TokenDecl(pf, "t"));
		edgeWidths.addOp(nnMt);
		InvokeRule irArgs = new InvokeRule(pf, ast(ANTLRParser.RULE_REF, "s"), null);
		irArgs.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(null, "1"));
		edgeWidths.addOp(irArgs);
		InvokeRule irNn = new InvokeRule(pf, ast(ANTLRParser.RULE_REF, "s"), null);
		irNn.name = null;
		OrderedHashSet<Decl> irLbls = new OrderedHashSet<Decl>();
		irLbls.add(new TokenDecl(pf, "r"));
		irNn.labels = irLbls;
		edgeWidths.addOp(irNn);
		GrammarAST optAst = (GrammarAST) rRule.ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		CodeBlockForAlt sAltNn = new CodeBlockForAlt(pf);
		MatchToken mtNamed = new MatchToken(pf, tokA);
		sAltNn.addOp(mtNamed);
		LL1OptionalBlockSingleAlt ll1OptNn = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(sAltNn));
		OptionalBlock optBlkNn = new OptionalBlock(pf, optAst, Collections.singletonList(sAltNn));
		mtNamed.name = null;
		edgeWidths.addOp(ll1OptNn);
		edgeWidths.addOp(optBlkNn);
		CodeBlockForAlt nonSimpleLast = new CodeBlockForAlt(pf);
		nonSimpleLast.omitBraces = true;
		nonSimpleLast.addOp(new CaptureNextToken(pf, "cap"));
		CodeBlockForAlt trailSimple = new CodeBlockForAlt(pf);
		trailSimple.addOp(tplAct);
		trailSimple.addOp(new MatchToken(pf, tokA));

		// Nested Choice inside LL1StarBlockSingleAlt with and without Action (JavaCompactLayoutOptimizer.containsActionOps L164)
		CodeBlockForAlt nestedNoAct = new CodeBlockForAlt(pf);
		nestedNoAct.addOp(new MatchToken(pf, tokA));
		CodeBlockForAlt nestedWithAct = new CodeBlockForAlt(pf);
		nestedWithAct.addOp(tplAct);
		CodeBlockForAlt wrapNoAct = new CodeBlockForAlt(pf);
		wrapNoAct.addOp(new Choice(pf, rBlk, Collections.singletonList(nestedNoAct)) { });
		CodeBlockForAlt wrapWithAct = new CodeBlockForAlt(pf);
		wrapWithAct.addOp(new Choice(pf, rBlk, Collections.singletonList(nestedWithAct)) { });
		CaptureNextTokenType laCap = new CaptureNextTokenType(pf, "_la");
		LL1StarBlockSingleAlt starNoAct = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(wrapNoAct));
		starNoAct.preamble = Collections.<SrcOp>singletonList(laCap);
		starNoAct.iteration = Collections.<SrcOp>singletonList(laCap);
		LL1StarBlockSingleAlt starWithAct = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(wrapWithAct));
		starWithAct.preamble = Collections.<SrcOp>singletonList(laCap);
		starWithAct.iteration = Collections.<SrcOp>singletonList(laCap);

		RuleFunction layRf = pf.rule(sRule);
		layRf.hasLookaheadBlock = true;
		layRf.code = Arrays.<SrcOp>asList(
			longBlk, nullAltsStar, nullOpsStar, manyShort, edgeWidths, nonSimpleLast, trailSimple, starNoAct, starWithAct);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layRf);
		assertTrue(longBlk.ops.size() >= 2
			&& manyShort.ops.size() < 8
			&& !nonSimpleLast.inlineBreak
			&& !edgeWidths.inlineBreak
			&& starNoAct.compactForLoop
			&& !starWithAct.compactForLoop);
	}
}
