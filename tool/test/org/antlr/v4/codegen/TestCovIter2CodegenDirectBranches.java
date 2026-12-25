/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.DirectSourceGenTriggers.UnsupportedAstShape;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.AttributeDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 branch-completion tests for all {@code DirectJava*Emitter}
 * collaborators and {@link DirectSourceGenTriggers}, covering empty/null
 * collections, compact/non-compact flag permutations, inline-break/greedy
 * switch combinations, and null-child defensive AST shapes.
 */
public class TestCovIter2CodegenDirectBranches {

	@Test
	public void testDirectJavaChoiceEmitterBranchMatrix() throws Exception {
		Grammar g = buildGrammar(
			"grammar ChBr;\n" +
			"s : A A | B B ;\n" +
			"optR : (A A)? ;\n" +
			"optNG : (A)?? ;\n" +
			"starR : (A A)* ;\n" +
			"plusR : (A A)+ ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		ctrl.directJavaMode = true;
		factory.setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule r = g.getRule("s");
		RuleFunction rf = pf.parser.funcs.get(0);
		ctrl.currentRule.push(rf);

		GrammarAST blkAst = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST optAst = (GrammarAST) g.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST optNGAst = (GrammarAST) g.getRule("optNG").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST plusAst = (GrammarAST) g.getRule("plusR").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST tokA = (GrammarAST) g.getRule("optNG").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		CodeBlockForAlt alt1 = new CodeBlockForAlt(factory);
		alt1.addOp(new CaptureNextToken(factory, "t1"));
		CodeBlockForAlt alt2 = new CodeBlockForAlt(factory);
		alt2.addOp(new CaptureNextToken(factory, "t2"));
		List<CodeBlockForAlt> twoAlts = Arrays.asList(alt1, alt2);
		List<SrcOp> pre = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "pre"));
		List<SrcOp> emptyOps = Collections.emptyList();
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		// 1. LL1AltBlock: empty altTests list (L40), empty preamble list (L86), compactSyncLa with preamble/label (L92, L123)
		parser.compactSyncLa = true;
		parser.compactControlFlow = true;
		LL1AltBlock ll1EmptyTests = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1EmptyTests.altTests = Collections.emptyList();
		ll1EmptyTests.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		ll1EmptyTests.preamble = emptyOps;
		ll1EmptyTests.error = new ThrowNoViableAlt(factory, blkAst, null);
		alt1.inlineBreak = false;
		alt2.inlineBreak = true;
		String swCompact = emit(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1EmptyTests, "Token"));
		assertTrue(swCompact.contains("switch (_syncLa("));
		assertTrue(swCompact.contains("\tbreak;"));
		assertTrue(swCompact.contains(" break;"));

		// compactControlFlow=false with inlineBreak=true (L350 false branch)
		parser.compactControlFlow = false;
		String swNonCompact = emit(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1EmptyTests, "Token"));
		assertFalse(swNonCompact.contains(" break;"));

		// compactSyncLa=true with label == null && hasPreamble=true -> L92 & L123
		parser.compactSyncLa = true;
		LL1AltBlock ll1PreWithTests = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1PreWithTests.altTests = Arrays.asList(tsi, tsi);
		ll1PreWithTests.preamble = pre;
		ll1PreWithTests.error = new ThrowNoViableAlt(factory, blkAst, null);
		String preTestOut = emit(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1PreWithTests, "Token"));
		assertTrue(preTestOut.contains("pre = _input.LT(1);"));

		LL1AltBlock ll1PreSwitch = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1PreSwitch.altTests = null;
		ll1PreSwitch.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		ll1PreSwitch.preamble = pre;
		ll1PreSwitch.error = new ThrowNoViableAlt(factory, blkAst, null);
		String preSwOut = emit(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1PreSwitch, "Token"));
		assertTrue(preSwOut.contains("switch (_input.LA(1))"));

		LL1AltBlock ll1LblSwitch = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1LblSwitch.altTests = null;
		ll1LblSwitch.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		ll1LblSwitch.label = new TokenDecl(factory, "x");
		ll1LblSwitch.preamble = null;
		ll1LblSwitch.error = new ThrowNoViableAlt(factory, blkAst, null);
		String lblSwOut = emit(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1LblSwitch, "Token"));
		assertTrue(lblSwOut.contains("_localctx.x = _input.LT(1);"));
		assertTrue(lblSwOut.contains("switch (_input.LA(1))"));

		// 2. LL1OptionalBlock with empty altTests list (L168)
		LL1OptionalBlock ll1OptEmpty = new LL1OptionalBlock(factory, blkAst, twoAlts);
		ll1OptEmpty.altTests = Collections.emptyList();
		ll1OptEmpty.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		String optEmptyOut = emit(w -> DirectJavaChoiceEmitter.emitLL1OptionalBlock(w, parser, ll1OptEmpty, "Token"));
		assertTrue(optEmptyOut.contains("switch (_syncLa("));

		// 3. LL1OptionalBlockSingleAlt / LL1StarBlockSingleAlt / LL1PlusBlockSingleAlt with null vs empty preamble & iteration (L205, L234, L245, L253, L261)
		LL1OptionalBlockSingleAlt optS = new LL1OptionalBlockSingleAlt(factory, optAst, Collections.singletonList(alt1));
		optS.expr = tsi;
		optS.preamble = null;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, parser, optS, "Token")).contains("_sync("));
		optS.preamble = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, parser, optS, "Token")).contains("_sync("));

		LL1StarBlockSingleAlt starS = new LL1StarBlockSingleAlt(factory, starAst, Collections.singletonList(alt1));
		starS.loopExpr = tsi;
		starS.preamble = null;
		starS.iteration = null;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt(w, parser, starS, "Token")).contains("while ("));
		starS.preamble = emptyOps;
		starS.iteration = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt(w, parser, starS, "Token")).contains("while ("));

		LL1PlusBlockSingleAlt plusS = new LL1PlusBlockSingleAlt(factory, plusAst, Collections.singletonList(alt1));
		plusS.loopExpr = tsi;
		plusS.preamble = null;
		plusS.iteration = null;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1PlusBlockSingleAlt(w, parser, plusS, "Token")).contains("do {"));
		plusS.preamble = emptyOps;
		plusS.iteration = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitLL1PlusBlockSingleAlt(w, parser, plusS, "Token")).contains("do {"));

		// 4. AltBlock: empty preamble (L270), label==null + hasPreamble (L298, L305), label!=null + !hasPreamble (L306)
		AltBlock abEmptyPre = new AltBlock(factory, blkAst, twoAlts);
		abEmptyPre.preamble = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitAltBlock(w, parser, abEmptyPre, "Token")).contains("_syncPredict("));

		AltBlock abPreOnly = new AltBlock(factory, blkAst, twoAlts);
		abPreOnly.label = null;
		abPreOnly.preamble = pre;
		String abPreOnlyOut = emit(w -> DirectJavaChoiceEmitter.emitAltBlock(w, parser, abPreOnly, "Token"));
		assertTrue(abPreOnlyOut.contains("pre = _input.LT(1);"));
		assertFalse(abPreOnlyOut.contains("_localctx."));

		AltBlock abLblOnly = new AltBlock(factory, blkAst, twoAlts);
		abLblOnly.label = new TokenDecl(factory, "onlyLbl");
		abLblOnly.preamble = null;
		String abLblOnlyOut = emit(w -> DirectJavaChoiceEmitter.emitAltBlock(w, parser, abLblOnly, "Token"));
		assertTrue(abLblOnlyOut.contains("_localctx.onlyLbl = _input.LT(1);"));

		// 5. OptionalBlock with singleTokenMatch != null AND greedy == false (L361) + non-QuantifierAST ast (L451)
		CodeBlockForAlt singleTokBlk = new CodeBlockForAlt(factory);
		singleTokBlk.addOp(new MatchToken(factory, (org.antlr.v4.tool.ast.TerminalAST) tokA));
		OptionalBlock optSingleNG = new OptionalBlock(factory, optNGAst, Collections.singletonList(singleTokBlk));
		String optNgOut = emit(w -> DirectJavaChoiceEmitter.emitOptionalBlock(w, parser, optSingleNG, "Token"));
		assertTrue("Unexpected optNgOut: " + optNgOut, optNgOut.contains("_matchOptPredict("));
		assertTrue("Unexpected optNgOut: " + optNgOut, optNgOut.contains(", 2, A);"));

		OptionalBlock optNonQuant = new OptionalBlock(factory, blkAst, Collections.singletonList(alt1));
		String optNonQOut = emit(w -> DirectJavaChoiceEmitter.emitOptionalBlock(w, parser, optNonQuant, "Token"));
		assertTrue(optNonQOut.contains("==1"));

		// 6. StarBlock: directPrecSwitch with iteration == null and iteration == [] (L385), plain StarBlock with iteration == [] (L404)
		StarBlock sbPrec = new StarBlock(factory, starAst, twoAlts);
		sbPrec.directPrecSwitch = new StarBlock.DirectPrecSwitch(
			1, 1, 10, 2,
			Collections.singletonList(new StarBlock.PrecCase(Collections.singletonList("A"), 2, 1)));
		sbPrec.iteration = null;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitStarBlock(w, parser, sbPrec, "Token")).contains("_precSwitch"));
		sbPrec.iteration = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitStarBlock(w, parser, sbPrec, "Token")).contains("_precSwitch"));

		StarBlock sbPlain = new StarBlock(factory, starAst, Collections.singletonList(alt1));
		sbPlain.iteration = emptyOps;
		assertTrue(emit(w -> DirectJavaChoiceEmitter.emitStarBlock(w, parser, sbPlain, "Token")).contains("while (_alt=="));
	}

	@Test
	public void testDirectJavaRuleStructMetadataActionOuterAltOpAndWriterBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar RsmBr;\n" +
			"e : e '+' e | A ;\n" +
			"s[int p] : A # AltA | B # AltB ;\n" +
			"predR : {true}? A ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		ctrl.directJavaMode = true;
		factory.setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule sRule = g.getRule("s");

		// 1. DirectJavaRuleEmitter: empty collections (args/locals/modifiers/postamble/exceptions), ruleCtx==null,
		//    altLabelCtxs==null, LeftRecursiveRuleFunction empty args & hasLookaheadBlock=false, deferred finallyAction
		RuleFunction rf = pf.parser.funcs.get(1);
		rf.ruleCtx = null;
		rf.altLabelCtxs = null;
		assertEquals("", emit(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, rf, "Token")));

		rf.modifiers = Collections.emptyList();
		rf.args = new OrderedHashSet<AttributeDecl>();
		rf.locals = new OrderedHashSet<Decl>();
		rf.postamble = Collections.emptyList();
		rf.exceptions = Collections.emptyList();
		rf.hasLookaheadBlock = true;
		String rfEmptyOut = emit(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, rf, "Token", false));
		assertTrue(rfEmptyOut.contains("int _alt;"));
		// 1 local (exercises !first false vs true on L466)
		Attribute locAttr = new Attribute("singleLoc", "int singleLoc");
		locAttr.type = "int";
		rf.locals.add(new AttributeDecl(factory, locAttr));
		String rfOneLoc = emit(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, rf, "Token", false));
		assertTrue(rfOneLoc.contains("int singleLoc"));

		// Deferred rule with finallyAction != null (L533-534) and fusedDeferredAltEntry=false + compactControlFlow=true
		rf.deferredAltBlock = new AltBlock(factory, (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK),
			Collections.<CodeBlockForAlt>emptyList());
		rf.exceptions = null;
		rf.finallyAction = DirectJavaActionEmitter.createDirectTemplateAction(factory, null, "cleanup();");
		parser.compactControlFlow = true;
		parser.fusedDeferredAltEntry = true;
		String defFinOut = emit(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, rf, "Token", false));
		assertTrue(defFinOut.contains("finally {"));
		assertTrue(defFinOut.contains("cleanup();"));
		rf.finallyAction = null;
		parser.fusedDeferredAltEntry = false;
		String defNoFuseOut = emit(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, rf, "Token", false));
		assertTrue(defNoFuseOut.contains("if (_localctx == null)"));

		// LeftRecursiveRuleFunction with empty args, empty exceptions, hasLookaheadBlock=false (L274, L325, L338)
		LeftRecursiveRuleFunction lrf = (LeftRecursiveRuleFunction) pf.parser.funcs.get(0);
		lrf.args = new OrderedHashSet<AttributeDecl>();
		lrf.exceptions = null;
		lrf.hasLookaheadBlock = false;
		String lrOut = emit(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lrf, "Token", false));
		assertFalse(lrOut.contains("int _alt;"));

		// 2. DirectJavaStructEmitter: empty interfaces/extensionMembers (L48-49), null attrs/getters/ctorAttrs/dispatch (L53-56, L219-221),
		//    provideCopyFrom combinations (L79, L83, L128, L134)
		StructDecl st = new StructDecl(factory, sRule);
		st.interfaces = Collections.emptyList();
		st.extensionMembers = Collections.emptyList();
		st.attrs = null;
		st.getters = null;
		st.ctorAttrs = null;
		st.dispatchMethods = null;
		st.provideCopyFrom = true;
		parser.compactContextClasses = true;
		parser.compactControlFlow = true;
		String stCompactNoFields = emit(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"));
		assertTrue(stCompactNoFields.contains("public SContext() { }"));

		// provideCopyFrom=true with hasCtorAttrs=false && hasAttrs=true in compact mode (L79, L83)
		st.attrs = new OrderedHashSet<Decl>();
		st.attrs.add(new AttributeDecl(factory, locAttr));
		String stCompactAttrsOnly = emit(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"));
		assertTrue(stCompactAttrsOnly.contains("this.singleLoc = ctx.singleLoc;"));

		// Middle mode (compactContextClasses=true, compactControlFlow=false): provideCopyFrom=true with !hasCtorAttrs && !hasAttrs (L128, L134)
		parser.compactControlFlow = false;
		st.attrs = null;
		String stMidNoFields = emit(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"));
		assertTrue(stMidNoFields.contains("public SContext() { }"));

		// AltLabelStructDecl with null attrs/getters/dispatchMethods (L219-221)
		AltLabelStructDecl altSt = new AltLabelStructDecl(factory, sRule, "AltA");
		altSt.attrs = null;
		altSt.getters = null;
		altSt.dispatchMethods = null;
		String altNullOut = emit(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altSt, "Token"));
		assertTrue(altNullOut.contains("public static class AltAContext extends SContext"));

		// 3. DirectJavaMetadataEmitter: null/empty tokens, flatSempreds, sempredFuncs, allowListedSempredTexts,
		//    packed names empty, compactSegments empty, lexer null channels/modes/namedActions/flatActions
		parser.tokens = null;
		parser.flatSempreds = null;
		parser.sempredFuncs = null;
		parser.allowListedSempredTexts = Collections.emptyList();
		parser.packedRuleNames = "";
		parser.packedLiteralNames = "";
		parser.packedSymbolicNames = "";
		SerializedATN emptyCompactAtn = new SerializedATN(factory, g.atn, Arrays.asList("e", "s"));
		Field csField = SerializedATN.class.getDeclaredField("compactSegments");
		csField.setAccessible(true);
		csField.set(emptyCompactAtn, Collections.emptyList());
		parser.atn = emptyCompactAtn;
		String metaParserOut = DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72);
		assertTrue(metaParserOut.contains("makeRuleNames()"));

		// Parser with allowListedSempredTexts == null and sempredFuncs non-empty (L148, L155, L167)
		parser.allowListedSempredTexts = null;
		parser.flatSempreds = Collections.emptyList();
		assertTrue(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("class RsmBrParser"));

		Grammar lg = buildGrammar("lexer grammar LexMeta; A : 'a' ;", false, false, false);
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory lpf = new ParserFactory(lgen);
		OutputModelController lctrl = new OutputModelController(lpf);
		lctrl.directJavaMode = true;
		lpf.setController(lctrl);
		LexerFile lf = (LexerFile) lctrl.buildLexerOutputModel(false);
		Lexer lx = lf.lexer;
		lf.namedActions = null;
		lx.tokens = null;
		lx.channels = null;
		lx.modes = Collections.emptyList();
		lx.flatActions = null;
		lx.flatSempreds = null;
		lx.actionFuncs = null;
		lx.sempredFuncs = null;
		String lexNullOut = DirectJavaCodeEmitter.renderToString(lf, SourceType.SOURCE, 72);
		assertTrue(lexNullOut.contains("class LexMeta extends Lexer"));

		// Lexer with 1 mode (modes.size() == 1 -> L205, L311) and empty channels map (L200, L212) and actionFuncs non-empty
		lx.channels = Collections.emptyMap();
		lx.modes = Collections.singletonList("DEFAULT_MODE");
		lx.actionFuncs = new java.util.LinkedHashMap<Rule, RuleActionFunction>();
		lx.actionFuncs.put(lg.getRule("A"), new RuleActionFunction(lpf, lg.getRule("A"), "RuleContext"));
		String lexSingleMode = DirectJavaCodeEmitter.renderToString(lf, SourceType.SOURCE, 72);
		assertTrue(lexSingleMode.contains("DEFAULT_MODE"));

		// 4. DirectJavaActionEmitter: SemPred with empty failChunks & empty msg (L321, L325); emitDumpActions with null maps (L385-386)
		ActionAST realPred = (ActionAST) g.getRule("predR").ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);
		SemPred sp = new SemPred(factory, realPred);
		sp.failChunks = Collections.emptyList();
		sp.msg = "";
		String spOut = emit(w -> DirectJavaActionEmitter.emitSemPred(w, sp, ""));
		assertTrue(spOut.contains("createFailedPredicateException("));
		lx.flatActions = null;
		lx.actionFuncs = null;
		lx.flatSempreds = null;
		lx.sempredFuncs = null;
		lx.modes = null;
		assertEquals("", emit(w -> DirectJavaActionEmitter.emitDumpActions(w, lx, "")));

		// 5. DirectJavaOuterAltEmitter: empty locals/preamble and omitBraces=true with non-empty locals (L108-111)
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);
		oa.locals = new OrderedHashSet<Decl>();
		oa.preamble = Collections.emptyList();
		oa.omitBraces = true;
		assertTrue(emit(w -> DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, oa, "Token")).isEmpty());
		oa.locals.add(new AttributeDecl(factory, locAttr));
		String oaBraces = emit(w -> DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, oa, "Token"));
		assertTrue(oaBraces.contains("int singleLoc"));

		// 6. DirectJavaOpEmitter: InvokeRule with empty argExprsChunks (L202)
		InvokeRule invEmptyArgs = new InvokeRule(factory, new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		invEmptyArgs.argExprsChunks = Collections.emptyList();
		assertEquals("setState(0); s();", emit(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, invEmptyArgs, "Token")));

		// 7. DirectJavaWriter: indent() with null, empty, and non-empty indent slots actually emitted (L211)
		StringWriter sw = new StringWriter();
		DirectJavaWriter djw = new DirectJavaWriter(sw, "\n", 72);
		djw.push("  ").push(null).push("").nl().s("x").pop().pop().pop();
		assertEquals("\n  x", sw.toString());

		// 8. DirectJavaCodeEmitter: target == null (L63), wantsBaseListener/wantsBaseVisitor false (L128, L141)
		CodeGenerator nullTGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return null; }
		};
		assertFalse(DirectJavaCodeEmitter.isEligible(nullTGen));

		Tool tNoBase = new Tool();
		tNoBase.gen_listener = true;
		tNoBase.gen_visitor = true;
		Grammar gNb = tNoBase.createGrammar(tNoBase.parseGrammarFromString("grammar NbG; s : A ; A : 'a' ;"));
		gNb.fileName = "NbG.g4";
		tNoBase.process(gNb, false);
		CodeGenerator nbGen = new CodeGenerator(gNb) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean wantsBaseListener() { return false; }
					@Override public boolean wantsBaseVisitor() { return false; }
				};
			}
		};
		assertFalse(DirectJavaCodeEmitter.isEligible(nbGen));
	}

	@Test
	public void testDirectSourceGenTriggersNullChildAndEmptyBlockGuards() throws Exception {
		Grammar g = buildGrammar("grammar DsgtBr; s : A ; A : 'a' ;");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.buildParserOutputModel(false);
		DirectSourceGenTriggers tr = new DirectSourceGenTriggers(ctrl);
		GrammarAST realA = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0);

		// 1. Empty BlockAST (0 children -> L71 idx < n false)
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"))));

		// 2. BlockAST with OPTIONS followed by valid ALT (L71 true)
		BlockAST optThenAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		optThenAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS")));
		AltAST validAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		validAlt.alt = g.getRule("s").alt[1];
		validAlt.addChild(realA.dupTree());
		optThenAlt.addChild(validAlt);
		List<? extends SrcOp> optOps = tr.walkRuleBlock(optThenAlt);
		assertEquals(1, optOps.size());

		// 3. Empty AltAST (0 children -> L103 idx < n false)
		BlockAST blkEmptyAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkEmptyAlt.addChild(new AltAST(new CommonToken(ANTLRParser.ALT, "ALT")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(blkEmptyAlt));

		// 4. Null-child defensive guards in CommonTree.children (L133-134, L144-145, L190-191, L244-245)
		Field childrenField = org.antlr.runtime.tree.BaseTree.class.getDeclaredField("children");
		childrenField.setAccessible(true);

		// 4a. ALT with null element child at index 1 (L133-134)
		AltAST nullElemAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		nullElemAlt.alt = g.getRule("s").alt[1];
		childrenField.set(nullElemAlt, new ArrayList<Object>(Arrays.<Object>asList(realA.dupTree(), null)));
		BlockAST blkNullElem = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkNullElem.addChild(nullElemAlt);
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(blkNullElem));

		// 4b. ASSIGN with null rhs (L144-145)
		GrammarAST assignNullRhs = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		childrenField.set(assignNullRhs, new ArrayList<Object>(Arrays.<Object>asList(
			new GrammarAST(new CommonToken(ANTLRParser.ID, "x")), null)));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(g, assignNullRhs)));

		// 4c. NOT with null atom child (L190-191)
		GrammarAST notNullAtom = new GrammarAST(new CommonToken(ANTLRParser.NOT, "~"));
		childrenField.set(notNullAtom, new ArrayList<Object>(Collections.<Object>singletonList(null)));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(g, notNullAtom)));

		// 4d. DOT with null target child (L244-245)
		GrammarAST dotNullTarget = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		childrenField.set(dotNullTarget, new ArrayList<Object>(Arrays.<Object>asList(
			new GrammarAST(new CommonToken(ANTLRParser.ID, "M")), null)));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(g, dotNullTarget)));
	}

	private static BlockAST wrapAlt(Grammar g, GrammarAST elem) {
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.alt = g.getRule("s").alt[1];
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}

	private interface WriterAction {
		void run(DirectJavaWriter w) throws IOException;
	}

	private static String emit(WriterAction action) throws IOException {
		StringWriter sw = new StringWriter();
		action.run(new DirectJavaWriter(sw, "\n", 72));
		return sw.toString();
	}

	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	private static void assertThrowsUnsupportedAst(ThrowingRunnable r) throws Exception {
		try {
			r.run();
			fail("Expected UnsupportedAstShape");
		}
		catch (UnsupportedAstShape expected) {
			assertSame(UnsupportedAstShape.INSTANCE, expected);
		}
	}

	private static Grammar buildGrammar(String grammarText) throws Exception {
		return buildGrammar(grammarText, false, false, false);
	}

	private static Grammar buildGrammar(String grammarText, boolean genListener,
										boolean genVisitor, boolean split) throws Exception {
		Tool tool = new Tool();
		tool.gen_listener = genListener;
		tool.gen_visitor = genVisitor;
		tool.gen_split_parser = split;
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}
}
