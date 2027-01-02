/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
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

import java.io.IOException;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Cohesive sibling of {@link TestDirectJavaEmitterEdges} exercising struct,
 * rule, outer-alt, action, operation, choice, LL(2), static-DFA, metadata, and
 * lexer edge branches across {@code DirectJava*Emitter} helpers.
 */
public class TestDirectJavaEmitterChoiceAndRuleEdges {

	private static final String EDGE_ALL_GRAMMAR =
		"grammar EdgeAll;\ns : A A | B B ;\noptR : (A A)? ;\noptNG : (A)?? ;\nstarR : (A A)* ;\n" +
		"plusR : (A A)+ ;\nplusMultiR : (A A | B B)+ ;\nplusMultiNG : (A A | B B)+? ;\npredR : {true}? A ;\nA:'a'; B:'b';";

	@Test
	public void testDirectJavaStructAndRuleEmitterEdges() throws Throwable {
		Grammar g = buildGrammar(
			"grammar RuleStruct;\ne : e '+' e | A ;\ns[int a] : x=A # Alt1 | B # Alt2 ;\nplain : A ;\nA:'a'; B:'b';",
			true, true, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), true);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;

		// --- StructDecl & AltLabelStructDecl edges ---
		RuleFunction sRf = parser.funcs.get(1);
		StructDecl struct = sRf.ruleCtx;
		struct.interfaces = Collections.<OutputModelObject>singletonList(new Action(factory, (ActionAST) null));
		assertThrowsUnsupportedModel(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));
		struct.interfaces = Collections.emptyList();

		struct.extensionMembers = Collections.singletonList(new Action(factory, (ActionAST) null));
		assertThrowsUnsupportedModel(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));
		struct.extensionMembers = Collections.emptyList();

		struct.provideCopyFrom = true;
		OrderedHashSet<Decl> origAttrs = struct.attrs;
		parser.compactContextClasses = true;
		parser.compactControlFlow = false;
		struct.attrs = new OrderedHashSet<Decl>();
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"))
			.contains("public void copyFrom(SContext ctx) { super.copyFrom(ctx); }"));

		struct.attrs.add(attrDecl(factory, "int", "a1", null));
		struct.attrs.add(attrDecl(factory, "int", "a2", ""));
		String midAttrs = emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"));
		assertTrue(midAttrs.contains("this.a1 = ctx.a1;") && midAttrs.contains("this.a2 = ctx.a2;"));

		parser.compactContextClasses = false;
		String legAttrs = emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"));
		assertTrue(legAttrs.contains("this.a1 = ctx.a1;") && legAttrs.contains("this.a2 = ctx.a2;"));
		struct.attrs = origAttrs;

		StructDecl st = new StructDecl(factory, g.getRule("s"));
		st.interfaces = Collections.emptyList();
		st.extensionMembers = Collections.emptyList();
		st.attrs = null;
		st.getters = null;
		st.ctorAttrs = null;
		st.dispatchMethods = null;
		st.provideCopyFrom = true;
		parser.compactContextClasses = true;
		parser.compactControlFlow = true;
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"))
			.contains("public SContext() { }"));

		st.attrs = new OrderedHashSet<Decl>();
		st.attrs.add(attrDecl(factory, "int", "singleLoc", null));
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"))
			.contains("this.singleLoc = ctx.singleLoc;"));

		parser.compactControlFlow = false;
		st.ctorAttrs = new OrderedHashSet<AttributeDecl>();
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"))
			.contains("this.singleLoc = ctx.singleLoc;"));
		st.attrs = null;
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"))
			.contains("public SContext() { }"));
		st.ctorAttrs.add(attrDecl(factory, "int", "c1", null));
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, st, "Token"))
			.contains("public SContext() { }"));

		AltLabelStructDecl altStruct = sRf.altLabelCtxs.values().iterator().next();
		altStruct.getters = new OrderedHashSet<Decl>();
		altStruct.dispatchMethods = Collections.emptyList();
		parser.compactContextClasses = true;
		parser.compactControlFlow = false;
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, sRf, altStruct, "Token"))
			.contains("extends SContext"));
		parser.compactContextClasses = false;
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, sRf, altStruct, "Token"))
			.contains("super(parent, invokingState);"));

		AltLabelStructDecl altNull = new AltLabelStructDecl(factory, g.getRule("s"), "Alt1");
		altNull.attrs = null;
		altNull.getters = null;
		altNull.dispatchMethods = null;
		assertTrue(emitDirect(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, sRf, altNull, "Token"))
			.contains("public static class Alt1Context extends SContext"));

		struct.dispatchMethods = Collections.<DispatchMethod>singletonList(new DispatchMethod(factory) { });
		assertThrowsUnsupportedModel(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));
		assertThrowsUnsupportedModel(() -> DirectJavaStructEmitter.emitDecl(writer(), new Decl(factory, "m", "m") { }, parser, "Token"));

		// --- DirectJavaRuleEmitter edges ---
		Rule sRule = g.getRule("s");
		LeftFactoredRuleFunction lf = new LeftFactoredRuleFunction(factory, sRule);
		lf.variantOf = "s";
		lf.modifiers = Collections.singletonList("protected");
		lf.hasLookaheadBlock = true;
		lf.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, sRule.ast, null));
		lf.postamble = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "tok"));
		lf.namedActions = Collections.singletonMap("version",
			DirectJavaActionEmitter.createDirectTemplateAction(factory, lf.ruleCtx, "42"));
		assertEquals("", emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, lf, "Token")));
		String lfOut = emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lf, "Token", true));
		assertTrue(lfOut.contains("protected ") && lfOut.contains("enterLeftFactoredRule(_localctx,") && lfOut.contains("int _alt;"));

		LeftUnfactoredRuleFunction lu = new LeftUnfactoredRuleFunction(factory, sRule);
		lu.variantOf = "s";
		lu.hasLookaheadBlock = false;
		lu.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, sRule.ast, null));
		assertEquals("", emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, lu, "Token")));
		String luOut = emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lu, "Token", true));
		assertTrue(luOut.contains("private final ") && luOut.contains("enterRule(_localctx,"));

		LeftRecursiveRuleFunction lrf = (LeftRecursiveRuleFunction) parser.funcs.get(0);
		lrf.args = new OrderedHashSet<AttributeDecl>();
		lrf.exceptions = null;
		lrf.hasLookaheadBlock = false;
		assertFalse(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lrf, "Token", false))
			.contains("int _alt;"));
		lrf.args.add(attrDecl(factory, "int", "k", null));
		lrf.modifiers = Collections.singletonList("public");
		lrf.namedActions = Collections.singletonMap("version",
			DirectJavaActionEmitter.createDirectTemplateAction(factory, lrf.ruleCtx, "7"));
		lrf.exceptions = Collections.emptyList();
		String lrOut = emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lrf, "Token", false));
		assertTrue(lrOut.contains("@RuleVersion(7)") && lrOut.contains("(int _p, int k)"));

		sRf.ruleCtx = null;
		sRf.altLabelCtxs = null;
		assertEquals("", emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, sRf, "Token")));
		sRf.altLabelCtxs = Collections.emptyMap();
		sRf.modifiers = Collections.emptyList();
		sRf.args = new OrderedHashSet<AttributeDecl>();
		sRf.locals = new OrderedHashSet<Decl>();
		sRf.postamble = Collections.emptyList();
		sRf.exceptions = Collections.emptyList();
		sRf.namedActions = null;
		sRf.hasLookaheadBlock = true;
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, sRf, "Token", false))
			.contains("int _alt;"));

		sRf.locals.add(attrDecl(factory, "int", "l1", null));
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, sRf, "Token", false))
			.contains("int l1"));

		sRf.deferredAltBlock = new AltBlock(factory,
			(GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK), Collections.<CodeBlockForAlt>emptyList());
		sRf.entryKind = RuleFunction.EntryKind.DEFERRED_ALT_BLOCK;
		sRf.exceptions = null;
		sRf.finallyAction = DirectJavaActionEmitter.createDirectTemplateAction(factory, null, "cleanup();");
		parser.compactControlFlow = true;
		parser.fusedDeferredAltEntry = true;
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, sRf, "Token", false))
			.contains("cleanup();"));
		sRf.finallyAction = null;
		parser.fusedDeferredAltEntry = false;
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, sRf, "Token", false))
			.contains("if (_localctx == null)"));

		sRf.locals.add(attrDecl(factory, "int", "l2", null));
		sRf.postamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(factory, "_la"));
		sRf.exceptions = Arrays.asList(
			new ExceptionClause(factory, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "IllegalStateException e1")),
				new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ throw e1; }"))),
			new ExceptionClause(factory, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "RuntimeException e2")),
				new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ throw e2; }"))));
		String defOut = emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, sRf, "Token", true));
		assertTrue(defOut.contains("catch (IllegalStateException e1)")
			&& defOut.contains("catch (RuntimeException e2)")
			&& defOut.contains("int l1")
			&& defOut.contains("int l2"));

		RuleFunction plainRf = parser.funcs.get(2);
		plainRf.hasLookaheadBlock = false;
		plainRf.locals = new OrderedHashSet<Decl>();
		plainRf.locals.add(new TokenDecl(factory, "loc1"));
		plainRf.locals.add(new TokenDecl(factory, "loc2"));
		String p1 = emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, plainRf, "Token", false));
		assertTrue(p1.contains("Token loc1") && p1.contains("Token loc2") && !p1.contains("int _alt;"));
		plainRf.locals = null;
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, plainRf, "Token", false))
			.contains("public final PlainContext plain()"));
	}

	@Test
	public void testDirectJavaOuterAltActionAndOpEmitterEdges() throws Throwable {
		Grammar g = buildGrammar(EDGE_ALL_GRAMMAR, false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), true);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule r = g.getRule("s");
		RuleFunction rf = parser.funcs.get(0);
		ctrl.currentRule.push(rf);

		// --- DirectJavaOuterAltEmitter & CodeBlockForOuterMostAlt.getTemplateName() ---
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, r.alt[1]);
		oa.deferredRule = rf;
		oa.deferredStateNumber = 5;
		oa.omitBraces = true;
		oa.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "t1"));
		oa.ops = Collections.emptyList();
		oa.entryKind = OuterAltEntryKind.DEFERRED_ALT_BASE;
		assertTrue(emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"))
			.contains("_enterDeferredAlt(new SContext"));
		oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED;
		assertTrue(emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"))
			.contains("_enterDeferredSyncAlt(null, new SContext"));
		oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_LEGACY;
		assertTrue(emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"))
			.contains("_enterDeferred(_localctx,"));
		oa.entryKind = null;
		assertEquals("outerAltStandard", oa.getEntryTemplate());
		oa.omitBraces = false;
		oa.locals = new OrderedHashSet<Decl>();
		oa.locals.add(attrDecl(factory, "int", "x1", null));
		oa.locals.add(attrDecl(factory, "int", "x2", null));
		assertTrue(emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"))
			.contains("enterOuterAlt(_localctx, 1);"));

		CodeBlockForOuterMostAlt oaEmpty = new CodeBlockForOuterMostAlt(factory, r.alt[1]);
		oaEmpty.locals = new OrderedHashSet<Decl>();
		oaEmpty.preamble = Collections.emptyList();
		oaEmpty.omitBraces = true;
		assertEquals("", emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, oaEmpty, "Token")));
		oaEmpty.locals.add(attrDecl(factory, "int", "sl", null));
		assertTrue(emitDirect(w -> DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, oaEmpty, "Token"))
			.contains("int sl"));

		// --- DirectJavaActionEmitter & DirectJavaOpEmitter ---
		assertTrue(((ActionText) DirectJavaActionEmitter.buildRecRuleDeferredAltInit(
			factory, rf.ruleCtx, "", "SContext", 3, false, false).chunks.get(0)).text.contains("if (_localctx == null)"));
		assertFalse(((ActionText) DirectJavaActionEmitter.buildRecRuleAltStartAction(
			factory, rf.ruleCtx, "", "s", "SContext", "", false).chunks.get(0)).text.contains("_prevctx"));
		assertFalse(((ActionText) DirectJavaActionEmitter.buildRecRuleLabeledAltStartAction(
			factory, rf.ruleCtx, "", "s", "myAlt", "", false).chunks.get(0)).text.contains("_altctx"));

		Action nullChunksAct = new Action(factory, (ActionAST) null);
		nullChunksAct.chunks = null;
		assertEquals("this", emitDirect(w -> {
			DirectJavaActionEmitter.emitAction(w, null, "");
			DirectJavaActionEmitter.emitAction(w, nullChunksAct, "");
			DirectJavaActionEmitter.emitChunks(w, null, "");
			DirectJavaActionEmitter.emitChunk(w, null, "");
			DirectJavaActionEmitter.emitChunk(w, new RulePropertyRef_parser(rf.ruleCtx, "sub"), "");
		}));
		assertThrowsUnsupportedModel(() -> DirectJavaActionEmitter.emitChunk(writer(), new ActionTemplate(rf.ruleCtx, new ST("x")), ""));
		assertThrowsUnsupportedModel(() -> DirectJavaActionEmitter.emitChunk(writer(), new ActionChunk(rf.ruleCtx) { }, ""));
		Decl localDecl = new TokenDecl(factory, "locTok");
		localDecl.isLocal = true;
		assertEquals("_localctx:locTok", emitDirect(w -> {
			DirectJavaActionEmitter.emitTypedContext(w, null, "");
			w.c(':');
			DirectJavaActionEmitter.emitLabelRef(w, localDecl, "");
		}));
		SemPred sp = new SemPred(factory, (ActionAST) g.getRule("predR").ast.getFirstDescendantWithType(ANTLRParser.SEMPRED));
		sp.failChunks = Collections.emptyList();
		sp.msg = "";
		assertTrue(emitDirect(w -> DirectJavaActionEmitter.emitSemPred(w, sp, "")).contains("createFailedPredicateException("));

		// emitTestSetInline with null bitsets (ranges only) and BOTH bitsets + ranges (" || " joiner)
		TestSetInline tsiRange = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);
		TestSetInline.Range rng = new TestSetInline.Range(1, 2, "A", "B");
		setField(tsiRange, "bitsets", null);
		setField(tsiRange, "ranges", new TestSetInline.Range[]{rng});
		assertEquals("(_la >= A && _la <= B)", emitDirect(w -> DirectJavaActionEmitter.emitTestSetInline(w, tsiRange)));
		TestSetInline tsiBoth = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);
		setField(tsiBoth, "ranges", new TestSetInline.Range[]{rng});
		String bothStr = emitDirect(w -> DirectJavaActionEmitter.emitTestSetInline(w, tsiBoth));
		assertTrue(bothStr.contains("_la==A || (_la >= A && _la <= B)"));

		// DirectJavaOpEmitter.isEmptyOp(null), null ctxPrefix, and outlined helper empty/null/non-empty branches
		assertTrue(DirectJavaOpEmitter.isEmptyOp(null));
		Action emptyTextAct = new Action(factory, (ActionAST) null);
		emptyTextAct.chunks = Arrays.<ActionChunk>asList(new ActionText(rf.ruleCtx, null), new ActionText(rf.ruleCtx, ""));
		Action emptyChunksAct = new Action(factory, (ActionAST) null);
		emptyChunksAct.chunks = Collections.emptyList();
		InlineOpGroup grpWithNull = new InlineOpGroup(factory, Arrays.<SrcOp>asList(null, new CaptureNextToken(factory, "c1")));
		ArgAction argAct = new ArgAction(factory, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1+2")), "int");
		argAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(rf.ruleCtx, "1+2"));
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		String origCtxPrefix = parser.ctxPrefix;
		setField(parser, "ctxPrefix", null);
		String opsOut = emitDirect(w -> {
			DirectJavaOpEmitter.emitSrcOps(w, parser, null, "Token", true);
			DirectJavaOpEmitter.emitSrcOp(w, parser, null, "Token");
			DirectJavaOpEmitter.emitSrcOps(w, parser, Arrays.<SrcOp>asList(
				null, nullChunksAct, emptyChunksAct, emptyTextAct, argAct, grpWithNull,
				new CaptureNextTokenType(factory, "tt"), tsi), "Token", false);
		});
		assertTrue(opsOut.contains("1+2") && opsOut.contains("c1 = _input.LT(1);") && opsOut.contains("tt = _input.LA(1);"));

		rf.outlinedInSetHelpers = Collections.emptyList();
		rf.outlinedAltHelpers = Collections.emptyList();
		rf.directLl2Switches = Collections.emptyList();
		assertEquals("", emitDirect(w -> DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, "Token", true)));
		OutlinedAltHelper oh = new OutlinedAltHelper(factory, "_alt_0", "SContext", false, false, false,
			Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "t")));
		rf.outlinedAltHelpers = Collections.singletonList(oh);
		assertTrue(emitDirect(w -> DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, "Token", false))
			.contains("private final void _alt_0(SContext _localctx)"));
		rf.outlinedInSetHelpers = null;
		rf.outlinedAltHelpers = null;
		rf.directLl2Switches = null;
		setField(parser, "ctxPrefix", origCtxPrefix);

		assertThrowsUnsupportedModel(() -> DirectJavaOpEmitter.emitSrcOp(
			writer(), parser, new Sync(factory, r.ast, IntervalSet.of(1), 1, "s"), "Token"));
		assertThrowsUnsupportedModel(() -> DirectJavaOpEmitter.emitSrcOp(writer(), parser, new SrcOp(factory) { }, "Token"));

		RuleRefAST pAst = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "s"));
		pAst.setOption("p", ast(ANTLRParser.INT, "3"));
		InvokeRule invP = new InvokeRule(factory, pAst, null);
		invP.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(rf.ruleCtx, "99"));
		assertTrue(emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, invP, "Token")).contains("s(3,99);"));
		InvokeRule invPlain = new InvokeRule(factory, ast(ANTLRParser.RULE_REF, "s"), null);
		invPlain.argExprsChunks = Collections.emptyList();
		assertEquals("setState(0); s();", emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, invPlain, "Token")));
		MatchToken mtNullLbl = new MatchToken(factory, (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0));
		mtNullLbl.labels = null;
		assertTrue(emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, mtNullLbl, "Token")).contains("_match("));
	}

	@Test
	public void testDirectJavaChoiceAndLl2EmitterEdges() throws Throwable {
		Grammar g = buildGrammar(EDGE_ALL_GRAMMAR, false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), true);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule r = g.getRule("s");
		RuleFunction rf = parser.funcs.get(0);
		ctrl.currentRule.push(rf);
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		GrammarAST blkAst = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST optAst = (GrammarAST) g.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST optNGAst = (GrammarAST) g.getRule("optNG").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST plusAst = (GrammarAST) g.getRule("plusR").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST plusMultiAst = (GrammarAST) g.getRule("plusMultiR").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST plusMultiNGAst = (GrammarAST) g.getRule("plusMultiNG").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		TerminalAST tokA = (TerminalAST) g.getRule("optNG").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		CodeBlockForAlt alt1 = new CodeBlockForAlt(factory);
		CodeBlockForAlt alt2 = new CodeBlockForAlt(factory);
		alt1.addOp(new CaptureNextToken(factory, "t1"));
		alt2.addOp(new CaptureNextTokenType(factory, "u"));
		List<CodeBlockForAlt> twoAlts = Arrays.asList(alt1, alt2);
		List<SrcOp> pre = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "pre"));
		List<SrcOp> iter = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "it"));
		List<SrcOp> emptyOps = Collections.emptyList();

		parser.compactControlFlow = false;
		parser.compactSyncLa = false;
		LL1AltBlock ll1 = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1.deferredSync = true;
		ll1.altTests = null;
		ll1.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		ll1.error = new ThrowNoViableAlt(factory, blkAst, null);
		assertTrue(emitChoice(parser, ll1).contains("if (_syncChoiceMiss()) continue;"));

		ll1.deferredSync = false;
		ll1.deferredRule = rf;
		ll1.label = new TokenDecl(factory, "lbl");
		ll1.preamble = pre;
		ll1.altTests = Arrays.asList(tsi, tsi);
		assertTrue(emitChoice(parser, ll1).contains("_localctx.lbl = _input.LT(1);"));
		ll1.deferredRule = null;
		assertTrue(emitChoice(parser, ll1).contains("pre = _input.LT(1);"));

		parser.compactSyncLa = true;
		parser.compactControlFlow = true;
		ll1.label = null;
		ll1.preamble = emptyOps;
		ll1.altTests = Collections.emptyList();
		alt1.inlineBreak = false;
		alt2.inlineBreak = true;
		String swCompact = emitChoice(parser, ll1);
		assertTrue(swCompact.contains("switch (_syncLa(") && swCompact.contains("\tbreak;") && swCompact.contains(" break;"));
		parser.compactControlFlow = false;
		assertFalse(emitChoice(parser, ll1).contains(" break;"));

		ll1.altTests = Arrays.asList(tsi, tsi);
		ll1.preamble = pre;
		assertTrue(emitChoice(parser, ll1).contains("pre = _input.LT(1);"));
		ll1.altTests = null;
		assertTrue(emitChoice(parser, ll1).contains("switch (_input.LA(1))"));
		ll1.label = new TokenDecl(factory, "x");
		ll1.preamble = null;
		assertTrue(emitChoice(parser, ll1).contains("_localctx.x = _input.LT(1);"));

		LL1OptionalBlock ll1Opt = new LL1OptionalBlock(factory, blkAst, twoAlts);
		ll1Opt.altTests = Arrays.asList(tsi, tsi);
		parser.compactSyncLa = false;
		parser.compactControlFlow = false;
		assertTrue(emitChoice(parser, ll1Opt).contains("else if ("));
		parser.compactSyncLa = true;
		parser.compactControlFlow = true;
		assertTrue(emitChoice(parser, ll1Opt).contains("_la = _syncLa("));
		ll1Opt.altTests = Collections.emptyList();
		ll1Opt.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		assertTrue(emitChoice(parser, ll1Opt).contains("switch (_syncLa("));
		ll1Opt.altTests = null;
		assertTrue(emitChoice(parser, ll1Opt).contains("switch (_syncLa("));

		LL1OptionalBlockSingleAlt optS = new LL1OptionalBlockSingleAlt(factory, optAst, Collections.singletonList(alt1));
		optS.expr = tsi;
		for (List<SrcOp> p : Arrays.asList(pre, null, emptyOps)) {
			optS.preamble = p;
			assertTrue(emitChoice(parser, optS).contains("_sync("));
		}

		LL1StarBlockSingleAlt starS = new LL1StarBlockSingleAlt(factory, starAst, Collections.singletonList(alt1));
		starS.loopExpr = tsi;
		for (List<SrcOp> p : Arrays.asList(pre, null, emptyOps)) {
			starS.preamble = p;
			starS.iteration = p == pre ? iter : p;
			assertTrue(emitChoice(parser, starS).contains("while ("));
		}

		// DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt: all 3 (compactControlFlow, compactForLoop) outcomes
		List<SrcOp> laCap = Collections.<SrcOp>singletonList(new CaptureNextTokenType(factory, "_la"));
		starS.preamble = laCap;
		starS.iteration = laCap;
		parser.compactSyncLa = true;
		parser.compactControlFlow = false;
		starS.compactForLoop = true;
		assertTrue(emitChoice(parser, starS).contains("while ("));
		parser.compactControlFlow = true;
		starS.compactForLoop = false;
		assertTrue(emitChoice(parser, starS).contains("while ("));
		starS.compactForLoop = true;
		assertTrue(emitChoice(parser, starS).contains("for (_la = _syncLa("));

		LL1PlusBlockSingleAlt plusS = new LL1PlusBlockSingleAlt(factory, plusAst, Collections.singletonList(alt1));
		plusS.loopExpr = tsi;
		for (List<SrcOp> p : Arrays.asList(pre, null, emptyOps)) {
			plusS.preamble = p;
			plusS.iteration = p == pre ? iter : p;
			assertTrue(emitChoice(parser, plusS).contains("do {"));
		}

		AltBlock ab = new AltBlock(factory, blkAst, twoAlts);
		ab.preamble = emptyOps;
		assertTrue(emitChoice(parser, ab).contains("_syncPredict("));
		ab.preamble = pre;
		assertTrue(emitChoice(parser, ab).contains("pre = _input.LT(1);"));
		ab.label = new TokenDecl(factory, "abLbl");
		assertTrue(emitChoice(parser, ab).contains("_localctx.abLbl = _input.LT(1);"));
		ab.preamble = null;
		assertTrue(emitChoice(parser, ab).contains("_localctx.abLbl = _input.LT(1);"));

		CodeBlockForAlt singleTokBlk = new CodeBlockForAlt(factory);
		singleTokBlk.addOp(new MatchToken(factory, tokA));
		String optNgOut = emitChoice(parser, new OptionalBlock(factory, optNGAst, Collections.singletonList(singleTokBlk)));
		assertTrue(optNgOut.contains("_matchOptPredict(") && optNgOut.contains(", 2, A);"));
		assertTrue(emitChoice(parser, new OptionalBlock(factory, blkAst, Collections.singletonList(alt1))).contains("==1"));

		PlusBlock pbG = new PlusBlock(factory, plusMultiAst, twoAlts);
		pbG.error = new ThrowNoViableAlt(factory, blkAst, null);
		assertTrue(emitChoice(parser, pbG).contains("case 2:"));
		PlusBlock pbNG = new PlusBlock(factory, plusMultiNGAst, twoAlts);
		pbNG.error = new ThrowNoViableAlt(factory, blkAst, null);
		assertTrue(emitChoice(parser, pbNG).contains("case 2+1:"));

		StarBlock sb = new StarBlock(factory, starAst, twoAlts);
		sb.directPrecSwitch = new StarBlock.DirectPrecSwitch(1, 1, 10, 2,
			Collections.singletonList(new StarBlock.PrecCase(Collections.singletonList("A"), 2, 1)));
		assertEquals(0, sb.directPrecSwitch.getLl1TableLength());
		StarBlock.DirectPrecSwitch dpsEmptyArms = new StarBlock.DirectPrecSwitch(
			1, 1, 10, 2, Collections.<StarBlock.PrecCase>emptyList(), new short[]{0, 1},
			Collections.<DirectLL2Switch.CollisionArm>emptyList());
		assertEquals(2, dpsEmptyArms.getLl1TableLength());
		assertTrue(dpsEmptyArms.ll2Arms.isEmpty());
		for (List<SrcOp> it : Arrays.asList(iter, null, emptyOps)) {
			sb.iteration = it;
			assertTrue(emitChoice(parser, sb).contains("_precSwitch"));
		}
		StarBlock sbPlain = new StarBlock(factory, starAst, Collections.singletonList(alt1));
		sbPlain.iteration = emptyOps;
		assertTrue(emitChoice(parser, sbPlain).contains("while (_alt=="));

		// DirectJavaLl2ChoiceSupport: StarBlock LL2 iteration empty vs non-empty + CollisionArm with 3-token single innerCase & mask
		DirectLL2Switch emptyColsSw = new DirectLL2Switch(factory, 0, 1, "_ll2_empty",
			Collections.singletonList(new DirectLL2Switch.DirectCase(new String[]{"A"}, 1)),
			Collections.<DirectLL2Switch.CollisionArm>emptyList());
		assertTrue(emptyColsSw.collisionArms.isEmpty());
		DirectLL2Switch.CollisionArm emptyInnerArm = new DirectLL2Switch.CollisionArm(
			"A", Collections.<DirectLL2Switch.DirectCase>emptyList(),
			Collections.singletonList(new DirectLL2Switch.MaskCase(tsi, false, 2, 0)));
		assertTrue(emptyInnerArm.innerCases.isEmpty());
		DirectLL2Switch.CollisionArm threeTokMaskArm = new DirectLL2Switch.CollisionArm(
			"A", Collections.singletonList(new DirectLL2Switch.DirectCase(new String[]{"A", "B", "EOF"}, 1)),
			Collections.singletonList(new DirectLL2Switch.MaskCase(tsi, false, 2, 0)));
		DirectLL2Switch sw3Tok = new DirectLL2Switch(factory, 0, 1, "_ll2_3tok",
			Collections.<DirectLL2Switch.DirectCase>emptyList(), Collections.singletonList(threeTokMaskArm));
		assertTrue(emitDirect(w -> DirectJavaLl2ChoiceSupport.emitDirectLl2Switch(w, sw3Tok))
			.contains("switch (_la2)"));
		StarBlock sbLl2 = new StarBlock(factory, starAst, Collections.singletonList(alt1));
		sbLl2.directLl2 = sw3Tok;
		sbLl2.iteration = emptyOps;
		assertTrue(emitDirect(w -> DirectJavaLl2ChoiceSupport.emitStarBlockLl2(w, parser, sbLl2, "Token", null))
			.contains("_ll2_3tok("));
		sbLl2.iteration = null;
		assertTrue(emitDirect(w -> DirectJavaLl2ChoiceSupport.emitStarBlockLl2(w, parser, sbLl2, "Token", null))
			.contains("_ll2_3tok("));
	}

	@Test
	public void testDirectJavaMetadataStaticDfaAndLexerEmitterEdges() throws Throwable {
		Grammar g = buildGrammar(EDGE_ALL_GRAMMAR, false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), true);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;

		// DirectJavaStaticDfaEmitter empty & null segment guards
		assertEquals("", emitDirect(w -> {
			DirectJavaStaticDfaEmitter.emitStaticDfaBlock(w, null, true);
			DirectJavaStaticDfaEmitter.emitStaticDfaBlock(w, Collections.<String>emptyList(), false);
		}));

		// DirectJavaMetadataEmitter edges (DFA empty staticDfaSegments, null ctxPrefix, empty flatCstMethods,
		// splitParser + non-lean, empty ruleNames, null modes, empty lexer staticDfaSegments)
		parser.staticDfaSegments = Collections.emptyList();
		assertFalse(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE_DFA, 72).contains("_staticDfa"));
		setField(parser, "splitParser", Boolean.TRUE);
		parser.staticDfaSegments = Collections.singletonList("AA==");
		assertFalse(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("_staticDfa"));
		setField(parser, "splitParser", Boolean.FALSE);
		parser.staticDfaSegments = Collections.emptyList();
		assertFalse(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("_staticDfa"));
		parser.staticDfaSegments = null;
		setField(parser, "ctxPrefix", null);
		parser.flatCstMethods = Collections.emptyList();
		Set<String> origRuleNames = parser.ruleNames;
		parser.ruleNames = Collections.emptySet();
		parser.packedRuleNames = "";
		assertTrue(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("makeRuleNames()"));
		parser.ruleNames = origRuleNames;

		SerializedATN multiCompact = new SerializedATN(factory, g.atn, Arrays.asList("s"));
		setField(multiCompact, "compactSegments", Arrays.asList(new String[]{"\\3", "\\4"}, new String[]{"\\5"}));
		assertTrue(emitDirect(w -> DirectJavaMetadataEmitter.emitSerializedATN(w, multiCompact))
			.contains("Utils.join(new String[] { _serializedATNSegment0, _serializedATNSegment1 }, \"\")"));

		SerializedATN emptyCompact = new SerializedATN(factory, g.atn, Arrays.asList("s"));
		setField(emptyCompact, "compactSegments", Collections.emptyList());
		pf.genPackage = "";
		pf.namedActions = null;
		parser.abstractRecognizer = true;
		parser.tokens = Collections.emptyMap();
		parser.flatSempreds = null;
		parser.sempredFuncs = null;
		parser.packedRuleNames = "";
		parser.packedLiteralNames = "";
		parser.packedSymbolicNames = "";
		parser.allowListedSempredTexts = Collections.singletonList(new Recognizer.SempredTextEntry(0, 0, "\"ok\""));
		parser.atn = null;
		String metaOut = DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72);
		assertTrue(metaOut.contains("abstract class EdgeAllParser")
			&& metaOut.contains("getSempredText")
			&& !metaOut.contains("package "));

		parser.atn = emptyCompact;
		assertTrue(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("getSempredText"));
		parser.tokens = null;
		parser.allowListedSempredTexts = Collections.emptyList();
		assertTrue(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("makeRuleNames()"));
		parser.allowListedSempredTexts = null;
		parser.flatSempreds = Collections.emptyList();
		assertTrue(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72).contains("class EdgeAllParser"));

		Grammar lg = buildGrammar("lexer grammar LxE; A : 'a' ;", false, false, false);
		OutputModelController lCtrl = createController(new CodeGenerator(lg), true);
		ParserFactory lpf = (ParserFactory) lCtrl.delegate;
		LexerFile lfModel = (LexerFile) lCtrl.buildLexerOutputModel(false);
		Lexer lx = lfModel.lexer;
		lx.abstractRecognizer = true;
		lx.tokens = Collections.emptyMap();
		lx.modes = Collections.emptyList();
		lx.staticDfaSegments = Collections.emptyList();
		Rule lexRule = lg.getRule("A");
		RuleActionFunction raf = new RuleActionFunction(lpf, lexRule, "A");
		raf.actions.put(0, DirectJavaActionEmitter.createDirectTemplateAction(lpf, null, "x = 1;"));
		raf.actions.put(1, DirectJavaActionEmitter.createDirectTemplateAction(lpf, null, "x = 2;"));
		lx.actionFuncs.put(lexRule, raf);
		lx.flatActions = Collections.emptyList();
		lx.flatSempreds = Collections.singletonList(new FlatSempredCase(lpf, 0, "RuleContext", false, true,
			DirectJavaActionEmitter.createDirectTemplateAction(lpf, null, "true")));
		lx.flatSempredHelpers = Collections.emptyList();
		String lexOut = DirectJavaCodeEmitter.renderToString(lfModel, SourceType.SOURCE, 72);
		assertTrue(lexOut.contains("abstract class LxE")
			&& lexOut.contains("case 1:")
			&& lexOut.contains("_sempred_0(_localctx)"));

		// DirectJavaActionEmitter.emitDumpActions / emitSempredDispatch with modes == null vs non-empty & empty sempredFuncs
		lx.modes = null;
		String nullModesAct = emitDirect(w -> DirectJavaActionEmitter.emitDumpActions(w, lx, ""));
		assertTrue(nullModesAct.contains("(A)_localctx") && nullModesAct.contains("sempred("));
		lx.modes = Collections.singletonList("DEFAULT_MODE");
		assertTrue(emitDirect(w -> DirectJavaActionEmitter.emitDumpActions(w, lx, "")).contains("A_action(_localctx"));

		lx.sempredFuncs = new LinkedHashMap<Rule, RuleSempredFunction>();
		lx.flatSempreds = Collections.emptyList();
		assertTrue(emitDirect(w -> DirectJavaActionEmitter.emitDumpActions(w, lx, "")).contains("public void action("));
		assertEquals("", emitDirect(w -> DirectJavaActionEmitter.emitSempredDispatch(w, lx, true, "")));

		lfModel.namedActions = null;
		lx.tokens = null;
		lx.channels = null;
		lx.flatActions = null;
		lx.actionFuncs = null;
		lx.flatSempreds = Collections.emptyList();
		lx.sempredFuncs = null;
		lx.modes = Collections.emptyList();
		assertTrue(DirectJavaCodeEmitter.renderToString(lfModel, SourceType.SOURCE, 72).contains("class LxE extends Lexer"));

		lx.channels = Collections.emptyMap();
		lx.modes = Collections.singletonList("DEFAULT_MODE");
		lx.actionFuncs = new LinkedHashMap<Rule, RuleActionFunction>();
		lx.actionFuncs.put(lexRule, new RuleActionFunction(lpf, lexRule, "RuleContext"));
		assertTrue(DirectJavaCodeEmitter.renderToString(lfModel, SourceType.SOURCE, 72).contains("DEFAULT_MODE"));

		lx.actionFuncs = null;
		lx.flatSempreds = null;
		lx.modes = null;
		assertEquals("", emitDirect(w -> DirectJavaActionEmitter.emitDumpActions(w, lx, "")));

		// DirectJavaMetadataEmitter L336/L338 (emitWrappedIntDecl with null & empty modes) and L371 (empty/null items)
		java.lang.reflect.Method emitIntDecl = DirectJavaMetadataEmitter.class.getDeclaredMethod(
			"emitWrappedIntDecl", DirectJavaWriter.class, Map.class, Collection.class, Collection.class);
		emitIntDecl.setAccessible(true);
		String emptyModesOut = emitDirect(w -> {
			try {
				emitIntDecl.invoke(null, w, null, null, Collections.emptyList());
				emitIntDecl.invoke(null, w, null, null, null);
			}
			catch (Exception ex) {
				throw new RuntimeException(ex);
			}
		});
		assertTrue(emptyModesOut.contains("public static final int"));

		java.lang.reflect.Method emitStrArr = DirectJavaMetadataEmitter.class.getDeclaredMethod(
			"emitPackedOrMakeNameArray", DirectJavaWriter.class, String.class, String.class,
			String.class, String.class, String.class, Collection.class, boolean.class);
		emitStrArr.setAccessible(true);
		String emptyArrOut = emitDirect(w -> {
			try {
				emitStrArr.invoke(null, w, "\t", "private static final", "a", "makeA", null, null, true);
				emitStrArr.invoke(null, w, "\t", "private static final", "b", "makeB", "", Collections.emptyList(), true);
			}
			catch (Exception ex) {
				throw new RuntimeException(ex);
			}
		});
		assertTrue(emptyArrOut.contains("makeA()") && emptyArrOut.contains("makeB()"));
	}

	private static String emitChoice(Parser parser, SrcOp op) throws IOException {
		return emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, op, "Token"));
	}
}
