/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget;
import org.antlr.v4.codegen.CodegenTestSupport.TargetFlag;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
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

	@Test
	public void testCompactLayoutPrefiltersAndUpperBoundEdgeBranches() throws Exception {
		Tool tool = new Tool();
		tool.removeListeners();
		StringBuilder gText = new StringBuilder();
		gText.append("grammar CompactPrefilterEdges;\n");
		gText.append("start : (A B | B A) (A B | B A)? (A B | B A)* (A B | B A)+ (A | B) sub ;\n");
		gText.append("sub : A ;\n");
		gText.append("sparse : (T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12) A | T30 A | T50 A | T70 A ;\n");
		gText.append("A:'a'; B:'b';\n");
		for (int i = 1; i <= 70; i++) {
			gText.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(gText.toString()));
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		RuleFunction rf = pf.rule(g.getRule("start"));
		ctrl.currentRule.push(rf);

		GrammarAST blkAst = (GrammarAST) ((GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.ALT))
			.getFirstDescendantWithType(ANTLRParser.BLOCK);
		GrammarAST optAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST starAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST plusAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST tokAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		// 1) AltBlock with compactTwoAlt && deferredRule/deferredLeftRecRule (L 103),
		//    MatchSet with compactSetT1 (T2 == null) & compactSetBitset(ttypes == null) (L 271, 273),
		//    wide MatchToken pair exceeding MAX_LINE_CHARS (L 195), empty/null block ops (L 121, 181, 230)
		AltBlock defAb1 = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		defAb1.compactTwoAlt = true;
		defAb1.deferredRule = rf;
		AltBlock defAb2 = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		defAb2.compactTwoAlt = true;
		defAb2.deferredLeftRecRule = rf;

		CodeBlockForAlt wideBlk = new CodeBlockForAlt(pf);
		MatchToken wide1 = new MatchToken(pf, tokAst);
		wide1.name = "VERY_LONG_TOKEN_NAME_ONE_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
		MatchToken wide2 = new MatchToken(pf, tokAst);
		wide2.name = "VERY_LONG_TOKEN_NAME_TWO_BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";
		wideBlk.addOp(wide1);
		wideBlk.addOp(wide2);
		GrammarAST setAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.SET);
		if (setAst != null) {
			wideBlk.addOp(new MatchSet(pf, setAst));
		}

		CodeBlockForAlt emptyBlk = new CodeBlockForAlt(pf);
		emptyBlk.ops = Collections.emptyList();
		CodeBlockForAlt omitWithEmpty = new CodeBlockForAlt(pf);
		omitWithEmpty.omitBraces = true;
		omitWithEmpty.ops = Collections.emptyList();

		rf.hasLookaheadBlock = true;
		rf.code = Arrays.<SrcOp>asList(defAb1, defAb2, wideBlk, emptyBlk, omitWithEmpty, null);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, rf);
		assertFalse("Deferred compactTwoAlt blocks without other _alt users must clear hasLookaheadBlock",
			rf.hasLookaheadBlock);
		assertEquals(6, rf.code.size());
		assertEquals(defAb1, rf.code.get(0));
		assertEquals(defAb2, rf.code.get(1));
		assertFalse("Oversized MatchToken pair must not collapse into a single InlineOpGroup",
			wideBlk.ops.size() == 1);
		assertTrue(emptyBlk.ops.isEmpty());
		assertFalse(omitWithEmpty.inlineBreak);

		// 2) hasCandidateSparseSwitch: InlineOpGroup, nested Choice alt, altTests non-empty, altLook null/size-mismatch,
		//    out-of-range decision (L 327, 335, 344-347)
		GrammarAST sparseBlkAst = (GrammarAST) g.getRule("sparse").ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		LL1AltBlock realSparse = new LL1AltBlock(pf, sparseBlkAst, Arrays.asList(
			new CodeBlockForAlt(pf), new CodeBlockForAlt(pf), new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		InlineOpGroup sparseGrp = new InlineOpGroup(pf, Collections.<SrcOp>singletonList(realSparse));
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(sparseGrp), g));

		CodeBlockForAlt hostAlt = new CodeBlockForAlt(pf);
		hostAlt.addOp(realSparse);
		AltBlock hostChoice = new AltBlock(pf, blkAst, Arrays.asList(null, hostAlt));
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(hostChoice), g));

		LL1AltBlock badSparse = new LL1AltBlock(pf, sparseBlkAst, Arrays.asList(
			new CodeBlockForAlt(pf), new CodeBlockForAlt(pf), new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		badSparse.altTests = Collections.singletonList(new TestSetInline(pf, blkAst, IntervalSet.of(1), 64));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(badSparse), g));
		badSparse.altTests = null;
		badSparse.altLook = null;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(badSparse), g));
		badSparse.altLook = Collections.<String[]>singletonList(new String[] { "A" });
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(badSparse), g));
		badSparse.altLook = realSparse.altLook;
		badSparse.decision = -1;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(badSparse), g));
		badSparse.decision = 999;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(badSparse), g));

		// 3) hasCandidateLl2Block: label/preamble rejections on AltBlock/StarBlock, null alts/alt (L 389-408)
		AltBlock lblAb = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		lblAb.label = new TokenDecl(pf, "lbl");
		AltBlock preAb = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		preAb.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		StarBlock preStar = new StarBlock(pf, starAst, Arrays.asList(null, new CodeBlockForAlt(pf)));
		preStar.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		StarBlock nullAltsStar = new StarBlock(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		nullAltsStar.alts = null;
		nullAltsStar.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(
			Arrays.<SrcOp>asList(lblAb, preAb, preStar, nullAltsStar)));

		// 4) mightReachHugeLimit: null op, altTests non-empty, altLook == null, LL1PlusBlockSingleAlt (with & without TestSetInline),
		//    TestSetInline with null bitsets, ActionText(null), and budget >= 6000 early exit (L 441-520)
		LL1AltBlock ubLl1Tests = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ubLl1Tests.altTests = Collections.singletonList(new TestSetInline(pf, blkAst, IntervalSet.of(1), 64));
		LL1AltBlock ubLl1NullLook = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ubLl1NullLook.altLook = null;
		LL1PlusBlockSingleAlt ubPlusNonTest = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ubPlusNonTest.loopExpr = new CaptureNextTokenType(pf, "_la");
		LL1PlusBlockSingleAlt ubPlusTest = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		TestSetInline nullBsTsi = new TestSetInline(pf, blkAst, IntervalSet.of(1), 64);
		nullBsTsi.bitsets = null;
		ubPlusTest.loopExpr = nullBsTsi;
		Action actNullText = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		actNullText.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, null));
		Action hugeAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		StringBuilder bigTxt = new StringBuilder(13000);
		for (int i = 0; i < 13000; i++) {
			bigTxt.append('x');
		}
		hugeAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, bigTxt.toString()));

		RuleFunction ubRf = pf.rule(g.getRule("start"));
		ubRf.code = Arrays.<SrcOp>asList(null, ubLl1Tests, ubLl1NullLook, ubPlusNonTest, ubPlusTest, actNullText, hugeAct, new MatchToken(pf, tokAst));
		assertTrue("Huge action must trip mightReachHugeLimit >= 6000", JavaCompactLayoutOptimizer.mightReachHugeLimit(ubRf));
		// Also test optAst single-token check
		OptionalBlock optNoSingle = new OptionalBlock(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(optNoSingle)));

		// 5) JavaCompactLayoutOptimizer remaining branches: ArgAction in mightReachHugeLimit (L489-490!),
		//    MatchToken/InvokeRule labels & argExprs, MatchSet compactSetT2==null, omitBraces with locals,
		//    StarBlock with singleTokenMatch in hasCandidateLl2Block, empty altTests
		ArgAction ubArgAct = new ArgAction(pf, new org.antlr.v4.tool.ast.ActionAST(
			new org.antlr.runtime.CommonToken(ANTLRParser.ARG_ACTION, "1+2")), "int");
		ubArgAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "1+2"));
		LL1AltBlock ubEmptyTests = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ubEmptyTests.altTests = Collections.emptyList();
		ubRf.code = Arrays.<SrcOp>asList(ubArgAct, ubEmptyTests);
		assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(ubRf));

		CodeBlockForAlt locOmitBlk = new CodeBlockForAlt(pf);
		locOmitBlk.omitBraces = true;
		locOmitBlk.addLocalDecl(new TokenDecl(pf, "locVar"));
		MatchToken lblMt = new MatchToken(pf, tokAst);
		lblMt.labels = Collections.<Decl>singletonList(new TokenDecl(pf, "tLbl"));
		ctrl.setCurrentOuterMostAlt(g.getRule("start").alt[1]);
		GrammarAST ruleRefAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.RULE_REF);
		InvokeRule lblInv = new InvokeRule(pf, ruleRefAst, null);
		lblInv.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(null, "42"));
		lblInv.labels = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		lblInv.labels.add(new RuleContextDecl(pf, "rLbl", "StartContext"));
		locOmitBlk.addOp(lblMt);
		locOmitBlk.addOp(lblInv);
		if (setAst != null) {
			MatchSet msHalf = new MatchSet(pf, setAst);
			CodegenTestSupport.setField(msHalf, "compactSetT1", "A");
			CodegenTestSupport.setField(msHalf, "compactSetT2", null);
			locOmitBlk.addOp(msHalf);
		}
		rf.code = Collections.<SrcOp>singletonList(locOmitBlk);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, rf);

		CodeBlockForAlt singleStarAlt = new CodeBlockForAlt(pf);
		MatchToken singleStarMt = new MatchToken(pf, tokAst);
		singleStarAlt.addOp(singleStarMt);
		StarBlock starWithSingle = new StarBlock(pf, starAst, Collections.singletonList(singleStarAlt));
		CodegenTestSupport.setField(starWithSingle, "candidateSingleTokenMatch", singleStarMt);
		starWithSingle.preamble = null;
		starWithSingle.iteration = null;
		assertNotNull(starWithSingle.getSingleTokenMatch());
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(starWithSingle)));

		// 6) JavaFlatDispatchOptimizer.populateFlatActions with lexer.actionFuncs == null (L55 -> 100% L+B!)
		Grammar lgNull = CodegenTestSupport.buildGrammar("lexer grammar LxNullAct; A : 'a' ;", false, false, false);
		OutputModelController lgCtrl = CodegenTestSupport.createController(new CodeGenerator(lgNull), false);
		LexerFile lfNull = (LexerFile) lgCtrl.buildLexerOutputModel(false);
		lfNull.lexer.actionFuncs = null;
		JavaFlatDispatchOptimizer.populateFlatActions(lgCtrl.delegate, lfNull.lexer);
		assertNull(lfNull.lexer.flatActions);

		// 7) JavaFastPathPerfLint remaining branches: null/lexer/null-atn guards, non-DecisionState top-level block (L305!),
		//    baseContext with args/locals/retvals, missing baseContext, and EOF in PL201
		assertTrue(JavaFastPathPerfLint.analyze(null).isEmpty());
		assertTrue(JavaFastPathPerfLint.analyze(lgNull).isEmpty());
		Tool lintTool = new Tool();
		CodegenTestSupport.installQuietListener(lintTool, new java.util.ArrayList<org.antlr.v4.tool.ANTLRMessage>(), null);
		Grammar lintG = CodegenTestSupport.parseAndProcess(lintTool,
			"grammar LintMore;\n" +
			"baseArg[int a] : A # BaseA ;\n" +
			"subArg options { baseContext = baseArg; } : A # S1 | B # S2 ;\n" +
			"lblTwo : A # L1 | B # L2 ;\n" +
			"rawP : {_ctx != null}? A | B ;\n" +
			"lrEof : lrEof '+' lrEof | A ;\n" +
			"A:'a'; B:'b';\n");
		assertEquals(0, lintTool.getNumErrors());
		// Replace ruleToStartState[lblTwo].transition(0).target with BasicState so isTopLevelDecisionLL1 hits L304-305!
		int lblTwoIdx = lintG.getRule("lblTwo").index;
		org.antlr.v4.runtime.atn.RuleStartState lblRs = lintG.atn.ruleToStartState[lblTwoIdx];
		org.antlr.v4.runtime.atn.Transition origT0 = lblRs.transition(0);
		try {
			lblRs.setTransition(0, new org.antlr.v4.runtime.atn.EpsilonTransition(new org.antlr.v4.runtime.atn.BasicState()));
			List<JavaFastPathPerfLint.Finding> findings = JavaFastPathPerfLint.analyze(lintG);
			assertFalse(findings.isEmpty());
		}
		finally {
			lblRs.setTransition(0, origT0);
		}
		org.antlr.v4.runtime.atn.ATN origLintAtn = lintG.atn;
		try {
			lintG.atn = null;
			assertTrue(JavaFastPathPerfLint.analyze(lintG).isEmpty());
		}
		finally {
			lintG.atn = origLintAtn;
		}
		// Format EOF token via formatTokens (L381)
		String eofFmt = (String) CodegenTestSupport.invokeStatic(JavaFastPathPerfLint.class, "formatTokens",
			new Class<?>[]{Grammar.class, IntervalSet.class}, lintG, IntervalSet.of(org.antlr.v4.runtime.Token.EOF));
		assertEquals("[EOF]", eofFmt);
	}
}
