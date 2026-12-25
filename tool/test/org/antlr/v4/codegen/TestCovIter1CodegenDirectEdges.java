/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.DirectJavaCodeEmitter.UnsupportedModelNode;
import org.antlr.v4.codegen.DirectSourceGenTriggers.UnsupportedAstShape;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.ArgAction;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.DispatchMethod;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.FlatSempredCase;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftFactoredRuleFunction;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.LeftUnfactoredRuleFunction;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.AttributeDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted unit tests for edge branches, defensive fallbacks, formatting
 * primitives, and malformed-AST guards across all {@code DirectJava*Emitter}
 * helpers and {@link DirectSourceGenTriggers}.
 */
public class TestCovIter1CodegenDirectEdges {

	@Test
	public void testDirectJavaWriterIndentsAnchorsWrappingAndEscapes() throws Exception {
		StringWriter sw = new StringWriter();
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", 10);

		// Pop/unanchor on empty stacks must be safe no-ops
		w.pop().unanchor();
		// Null/empty writes must be no-ops
		w.w(null).w("").s(null).s("").indentExpr("\t", null).indentExpr("\t", "");
		assertEquals("", sw.toString());

		// Push > 16 indents (forces array growth) including null and empty slots
		w.push(null).push("");
		for (int i = 0; i < 18; i++) {
			w.push("");
		}
		w.push("  ");
		for (int i = 0; i < 21; i++) {
			w.pop();
		}

		// Anchor > 8 times (forces array growth) and test anchor > indent padding
		w.s("abcde"); // charPosition = 5
		for (int i = 0; i < 10; i++) {
			w.anchor();
		}
		w.push("\t"); // indent length = 1 < anchor 5 -> pads 4 spaces
		w.nl().s("x");
		for (int i = 0; i < 10; i++) {
			w.unanchor();
		}
		w.pop().nl();
		assertEquals("abcde\n\t    x\n", sw.toString());

		// Test c('\r'), c('\n'), w() with \r and \r\n
		StringWriter sw2 = new StringWriter();
		DirectJavaWriter w2 = new DirectJavaWriter(sw2, "\n", 8);
		w2.c('\r').c('a').c('\n').w("bc\r\nde\rfg");
		assertEquals("a\nbc\ndefg", sw2.toString());

		// Test wrap(String) and wrapNl() across all guard branches
		StringWriter sw3 = new StringWriter();
		DirectJavaWriter wNoWrap = new DirectJavaWriter(sw3, "\n", -1);
		wNoWrap.s("0123456789").wrap("WRAP").wrapNl();
		assertEquals("0123456789", sw3.toString());

		StringWriter sw4 = new StringWriter();
		DirectJavaWriter wWrap = new DirectJavaWriter(sw4, "\n", 5);
		wWrap.wrap("W").wrapNl(); // atStartOfLine -> no-op
		wWrap.s("ab").wrap("W").wrapNl(); // charPosition < 5 -> no-op
		wWrap.s("cdef").wrap(null); // wrap == null -> no-op
		wWrap.wrap("+\r\n>"); // charPosition >= 5 -> executes wrap loop with \r, \n, regular chars
		wWrap.s("12345").wrapNl().s("z");
		assertEquals("abcdef+\n>12345\nz", sw4.toString());

		// escapeJava & capitalize edge branches
		assertEquals("", DirectJavaWriter.escapeJava(null));
		assertEquals("plain", DirectJavaWriter.escapeJava("plain"));
		assertEquals("a\\u005Cu1234b", DirectJavaWriter.escapeJava("a\\u1234b"));
		assertEquals("", DirectJavaWriter.capitalize(null));
		assertEquals("", DirectJavaWriter.capitalize(""));
		assertEquals("Abc", DirectJavaWriter.capitalize("Abc"));
		assertEquals("Abc", DirectJavaWriter.capitalize("abc"));
	}

	@Test
	public void testDirectJavaCodeEmitterGuardsFallbacksAndIoErrors() throws Exception {
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;

			// isEligible null and debug-flag guards
			assertFalse(DirectJavaCodeEmitter.isEligible(null));

			Grammar g = buildGrammar("grammar EmitGuard; s : A ; A : 'a' ;", true, true, false);
			CodeGenerator gen = new CodeGenerator(g);
			assertTrue(DirectJavaCodeEmitter.isEligible(gen));
			STGroup.trackCreationEvents = true;
			assertFalse(DirectJavaCodeEmitter.isEligible(gen));
			STGroup.trackCreationEvents = false;
			STGroup.verbose = true;
			assertFalse(DirectJavaCodeEmitter.isEligible(gen));
			STGroup.verbose = false;

			// Unknown OutputModelObject throws UnsupportedModelNode.INSTANCE
			try {
				DirectJavaCodeEmitter.renderToString(new OutputModelObject(null) { }, SourceType.SOURCE, 72);
				fail("Expected UnsupportedModelNode");
			}
			catch (UnsupportedModelNode expected) {
				assertSame(UnsupportedModelNode.INSTANCE, expected);
			}

			// Custom lineWidth != 72 + IOException from getOutputFileWriter -> reports CANNOT_WRITE_FILE
			final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
			Tool failingTool = new Tool() {
				@Override
				public Writer getOutputFileWriter(Grammar grammar, String fileName) throws IOException {
					throw new IOException("disk full: " + fileName);
				}
			};
			failingTool.removeListeners();
			failingTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { errors.add(msg); }
				@Override public void warning(ANTLRMessage msg) { }
			});
			failingTool.gen_listener = true;
			failingTool.gen_visitor = true;
			Grammar fg = failingTool.createGrammar(failingTool.parseGrammarFromString("grammar FailG; s : A ; A : 'a' ;"));
			fg.fileName = "FailG.g4";
			failingTool.process(fg, false);
			CodeGenerator failGen = new CodeGenerator(fg);
			failGen.lineWidth = 100; // hits gen.lineWidth != 72 branch
			CodeGenPipeline pipe = new CodeGenPipeline(fg);
			assertTrue(DirectJavaCodeEmitter.tryProcess(pipe, failGen, failingTool.errMgr.getNumErrors()));
			assertFalse("Expected CANNOT_WRITE_FILE errors", errors.isEmpty());

			// Also test lexer IOException + split-parser error short-circuiting
			errors.clear();
			Grammar flx = failingTool.createGrammar(failingTool.parseGrammarFromString("lexer grammar FailLex; A : 'a' ;"));
			flx.fileName = "FailLex.g4";
			failingTool.process(flx, false);
			CodeGenerator failLexGen = new CodeGenerator(flx);
			assertTrue(DirectJavaCodeEmitter.tryProcess(new CodeGenPipeline(flx), failLexGen,
				failingTool.errMgr.getNumErrors()));
			assertFalse(errors.isEmpty());

			// Split parser where errorCount already differs -> skips all writeDirect & writeVocabFile
			Tool errTool = new Tool();
			errTool.gen_split_parser = true;
			errTool.gen_listener = true;
			errTool.gen_visitor = true;
			Grammar sg = errTool.createGrammar(errTool.parseGrammarFromString("grammar ErrSplit; s : A ; A : 'a' ;"));
			sg.fileName = "ErrSplit.g4";
			errTool.process(sg, false);
			CodeGenerator splitGen = new CodeGenerator(sg);
			assertTrue(DirectJavaCodeEmitter.tryProcess(new CodeGenPipeline(sg), splitGen, -1));

			// Also test tryProcess returning false when not eligible (null tool on gen)
			CodeGenerator noToolGen = new CodeGenerator(null, g, "Java");
			assertFalse(DirectJavaCodeEmitter.isEligible(noToolGen));
			assertFalse(DirectJavaCodeEmitter.tryProcess(null, noToolGen, 0));
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testDirectJavaStructEmitterUnsupportedAndEdgeBranches() throws Exception {
		Grammar g = buildGrammar("grammar StructG; s[int a] : x=A # Alt1 ; A : 'a' ;", true, true, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;

		RuleFunction rf = pf.parser.funcs.get(0);
		StructDecl struct = rf.ruleCtx;

		// 1. interfaces non-empty -> UnsupportedModelNode
		struct.interfaces = Collections.<OutputModelObject>singletonList(new Action(factory, (ActionAST) null));
		assertThrowsUnsupported(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));
		struct.interfaces = null;

		// 2. extensionMembers non-empty -> UnsupportedModelNode
		struct.extensionMembers = Collections.singletonList(new Action(factory, (ActionAST) null));
		assertThrowsUnsupported(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));
		struct.extensionMembers = null;

		// 3. compactContextClasses=true, compactControlFlow=false, provideCopyFrom=true:
		//    (a) hasCtorAttrs=true, hasAttrs=false -> hits L135-137
		parser.compactContextClasses = true;
		parser.compactControlFlow = false;
		struct.provideCopyFrom = true;
		OrderedHashSet<Decl> origAttrs = struct.attrs;
		struct.attrs = new OrderedHashSet<Decl>();
		String outNoAttrs = emitWithWriter(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"));
		assertTrue(outNoAttrs.contains("public void copyFrom(SContext ctx) { super.copyFrom(ctx); }"));

		//    (b) hasAttrs=true with 2 attrs -> hits L140-142 and emitCopyFromAssignments multi-attr (L345)
		struct.attrs = new OrderedHashSet<Decl>();
		struct.attrs.add(attrDecl(factory, "int", "a1", null));
		struct.attrs.add(attrDecl(factory, "int", "a2", ""));
		String outWithAttrs = emitWithWriter(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"));
		assertTrue(outWithAttrs.contains("this.a1 = ctx.a1;"));
		assertTrue(outWithAttrs.contains("this.a2 = ctx.a2;"));

		// 4. Legacy mode (compactContextClasses=false) with provideCopyFrom=true and 2 attrs (hits L200-203)
		parser.compactContextClasses = false;
		String outLegacy = emitWithWriter(w -> DirectJavaStructEmitter.emitStructDecl(w, parser, null, struct, "Token"));
		assertTrue(outLegacy.contains("this.a1 = ctx.a1;"));
		assertTrue(outLegacy.contains("this.a2 = ctx.a2;"));
		struct.attrs = origAttrs;

		// 5. AltLabelStructDecl with empty getters and empty dispatchMethods in middle & legacy modes
		AltLabelStructDecl altStruct = rf.altLabelCtxs.values().iterator().next();
		altStruct.getters = new OrderedHashSet<Decl>();
		altStruct.dispatchMethods = Collections.emptyList();
		parser.compactContextClasses = true;
		parser.compactControlFlow = false;
		String altMid = emitWithWriter(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altStruct, "Token"));
		assertTrue(altMid.contains("extends SContext"));
		parser.compactContextClasses = false;
		String altLeg = emitWithWriter(w -> DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altStruct, "Token"));
		assertTrue(altLeg.contains("super(parent, invokingState);"));

		// 6. Unknown DispatchMethod -> UnsupportedModelNode (L390)
		struct.dispatchMethods = Collections.<DispatchMethod>singletonList(new DispatchMethod(factory) { });
		assertThrowsUnsupported(() -> DirectJavaStructEmitter.emitStructDecl(writer(), parser, null, struct, "Token"));

		// 7. Unknown Decl -> UnsupportedModelNode (L470)
		Decl customDecl = new Decl(factory, "mystery", "mystery") { };
		assertThrowsUnsupported(() -> DirectJavaStructEmitter.emitDecl(writer(), customDecl, parser, "Token"));
	}

	@Test
	public void testDirectJavaRuleEmitterLeftFactoredUnfactoredAndEdgeBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar RuleEdge;\n" +
			"e : e '+' e | A ;\n" +
			"r[int x] : A A | B B ;\n" +
			"A : 'a' ; B : 'b' ;\n", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		ctrl.directJavaMode = true;
		factory.setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;

		Rule r = g.getRule("r");
		// LeftFactoredRuleFunction & LeftUnfactoredRuleFunction
		LeftFactoredRuleFunction lf = new LeftFactoredRuleFunction(factory, r);
		lf.variantOf = "r";
		lf.modifiers = Collections.singletonList("protected");
		lf.hasLookaheadBlock = true;
		lf.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, r.ast, null));
		lf.postamble = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "tok"));
		lf.namedActions = new LinkedHashMap<String, Action>();
		lf.namedActions.put("version", DirectJavaActionEmitter.createDirectTemplateAction(factory, lf.ruleCtx, "42"));

		// emitRuleFunctionContexts returns immediately for LeftFactored & LeftUnfactored (L36-37)
		String lfCtxOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, lf, "Token"));
		assertEquals("", lfCtxOut);
		String lfOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lf, "Token", true));
		assertTrue(lfOut.contains("protected "));
		assertTrue(lfOut.contains("enterLeftFactoredRule(_localctx,"));
		assertTrue(lfOut.contains("int _alt;"));

		LeftUnfactoredRuleFunction lu = new LeftUnfactoredRuleFunction(factory, r);
		lu.variantOf = "r";
		lu.hasLookaheadBlock = false;
		lu.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, r.ast, null));
		String luCtxOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunctionContexts(w, parser, null, lu, "Token"));
		assertEquals("", luCtxOut);
		String luOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lu, "Token", true));
		assertTrue(luOut.contains("private final "));
		assertTrue(luOut.contains("enterRule(_localctx,"));

		// LeftRecursiveRuleFunction with args (L274-278), version action (L433), modifiers (L423), null namedActions
		LeftRecursiveRuleFunction lrf = (LeftRecursiveRuleFunction) pf.parser.funcs.get(0);
		lrf.args = new OrderedHashSet<AttributeDecl>();
		lrf.args.add(attrDecl(factory, "int", "k", null));
		lrf.modifiers = Collections.singletonList("public");
		lrf.namedActions = Collections.singletonMap("version",
			DirectJavaActionEmitter.createDirectTemplateAction(factory, lrf.ruleCtx, "7"));
		lrf.exceptions = Collections.emptyList();
		String lrOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, lrf, "Token", false));
		assertTrue(lrOut.contains("@RuleVersion(7)"));
		assertTrue(lrOut.contains("(int _p, int k)"));

		// Deferred rule with 2 exceptions (L542-545), 2 locals (L466, L480), postamble, hasLookaheadBlock=true
		RuleFunction normalRf = pf.parser.funcs.get(1);
		normalRf.ruleCtx = null;
		normalRf.altLabelCtxs = Collections.emptyMap();
		normalRf.namedActions = null;
		normalRf.hasLookaheadBlock = true;
		normalRf.locals = new OrderedHashSet<Decl>();
		normalRf.locals.add(attrDecl(factory, "int", "l1", null));
		normalRf.locals.add(attrDecl(factory, "int", "l2", null));
		normalRf.postamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(factory, "_la"));
		ExceptionClause ec1 = new ExceptionClause(factory,
			new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "IllegalStateException e1")),
			new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ throw e1; }")));
		ExceptionClause ec2 = new ExceptionClause(factory,
			new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "RuntimeException e2")),
			new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ throw e2; }")));
		normalRf.exceptions = Arrays.asList(ec1, ec2);
		normalRf.deferredAltBlock = new AltBlock(factory, (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK),
			Collections.<CodeBlockForAlt>emptyList());
		String defOut = emitWithWriter(w -> DirectJavaRuleEmitter.emitRuleFunction(w, parser, null, normalRf, "Token", true));
		assertTrue(defOut.contains("catch (IllegalStateException e1)"));
		assertTrue(defOut.contains("catch (RuntimeException e2)"));
		assertTrue(defOut.contains("int l1"));
		assertTrue(defOut.contains("int l2"));
		assertTrue(defOut.contains("int _alt;"));
	}

	@Test
	public void testDirectJavaOuterAltChoiceOpActionAndMetadataEdges() throws Exception {
		Grammar g = buildGrammar(
			"grammar EdgeAll;\n" +
			"s : A A | B B ;\n" +
			"optR : (A A)? ;\n" +
			"starR : (A A)* ;\n" +
			"plusR : (A A)+ ;\n" +
			"plusMultiR : (A A | B B)+ ;\n" +
			"plusMultiNG : (A A | B B)+? ;\n" +
			"A : 'a' ; B : 'b' ;\n", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		ctrl.directJavaMode = true;
		factory.setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule r = g.getRule("s");
		RuleFunction rf = pf.parser.funcs.get(0);
		Alternative alt = r.alt[1];

		// 1. DirectJavaOuterAltEmitter: DEFERRED_ALT_BASE, DEFERRED_SYNC_BASE_FUSED,
		//    DEFERRED_SYNC_LEGACY (no altLabel), entryKind == null, CodeBlockForAlt locals/preamble/omitBraces
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, alt);
		oa.deferredRule = rf;
		oa.deferredStateNumber = 5;
		oa.altLabel = null;
		oa.omitBraces = true;
		oa.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "t1"));
		oa.ops = Collections.emptyList();

		oa.entryKind = OuterAltEntryKind.DEFERRED_ALT_BASE;
		String sBase = emitWithWriter(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"));
		assertTrue(sBase.contains("_enterDeferredAlt(new SContext"));
		assertTrue(sBase.contains("t1 = _input.LT(1);"));

		oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED;
		String sSyncBase = emitWithWriter(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"));
		assertTrue(sSyncBase.contains("_enterDeferredSyncAlt(null, new SContext"));

		oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_LEGACY;
		String sLegacy = emitWithWriter(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"));
		assertTrue(sLegacy.contains("_enterDeferred(_localctx,"));

		oa.entryKind = null;
		oa.omitBraces = false;
		oa.locals = new OrderedHashSet<Decl>();
		oa.locals.add(attrDecl(factory, "int", "x1", null));
		oa.locals.add(attrDecl(factory, "int", "x2", null));
		String sNullKind = emitWithWriter(w -> DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, oa, "Token"));
		assertTrue(sNullKind.contains("int x1\nint x2"));
		assertTrue(sNullKind.contains("enterOuterAlt(_localctx, 1);"));

		// 2. DirectJavaActionEmitter edge branches
		Action defNoLbl = DirectJavaActionEmitter.buildRecRuleDeferredAltInit(factory, rf.ruleCtx, "", "SContext", 3, false, false);
		assertTrue(((ActionText) defNoLbl.chunks.get(0)).text.contains("if (_localctx == null)"));
		Action altStartEmpty = DirectJavaActionEmitter.buildRecRuleAltStartAction(factory, rf.ruleCtx, "", "s", "SContext", "", false);
		assertFalse(((ActionText) altStartEmpty.chunks.get(0)).text.contains("_prevctx"));
		Action lblStartEmpty = DirectJavaActionEmitter.buildRecRuleLabeledAltStartAction(factory, rf.ruleCtx, "", "s", "myAlt", "", false);
		assertFalse(((ActionText) lblStartEmpty.chunks.get(0)).text.contains("_altctx"));

		// emitAction/emitChunks/emitChunk null, ActionTemplate, RulePropertyRef_parser, unknown ActionChunk
		Action nullChunksAct = new Action(factory, (ActionAST) null);
		nullChunksAct.chunks = null;
		String emptyActOut = emitWithWriter(w -> {
			DirectJavaActionEmitter.emitAction(w, null, "");
			DirectJavaActionEmitter.emitAction(w, nullChunksAct, "");
			DirectJavaActionEmitter.emitChunks(w, null, "");
			DirectJavaActionEmitter.emitChunk(w, null, "");
			DirectJavaActionEmitter.emitChunk(w, new RulePropertyRef_parser(rf.ruleCtx, "sub"), "");
		});
		assertEquals("this", emptyActOut);
		assertThrowsUnsupported(() -> DirectJavaActionEmitter.emitChunk(writer(), new ActionTemplate(rf.ruleCtx, new ST("x")), ""));
		assertThrowsUnsupported(() -> DirectJavaActionEmitter.emitChunk(writer(), new ActionChunk(rf.ruleCtx) { }, ""));

		// emitTypedContext(null) and emitLabelRef(isLocal=true)
		Decl localDecl = new TokenDecl(factory, "locTok");
		localDecl.isLocal = true;
		String locRef = emitWithWriter(w -> {
			DirectJavaActionEmitter.emitTypedContext(w, null, "");
			w.c(':');
			DirectJavaActionEmitter.emitLabelRef(w, localDecl, "");
		});
		assertEquals("_localctx:locTok", locRef);

		// emitDumpActions on lexer with actionFuncs, null modes, multiple actions in one rule, and flatSempreds outlined w/o typed ctx
		Grammar lexG = buildGrammar("lexer grammar LxE; A : 'a' ;", false, false, false);
		CodeGenerator lexGen = new CodeGenerator(lexG);
		ParserFactory lexFactory = new ParserFactory(lexGen);
		OutputModelController lexCtrl = new OutputModelController(lexFactory);
		lexFactory.setController(lexCtrl);
		LexerFile lfModel = (LexerFile) lexCtrl.buildLexerOutputModel(false);
		Lexer lx = lfModel.lexer;
		lx.abstractRecognizer = true;
		lx.tokens = Collections.emptyMap();
		lx.modes = Collections.emptyList();
		Rule lexRule = lexG.getRule("A");
		RuleActionFunction raf = new RuleActionFunction(lexFactory, lexRule, "A");
		raf.actions.put(0, DirectJavaActionEmitter.createDirectTemplateAction(lexFactory, null, "x = 1;"));
		raf.actions.put(1, DirectJavaActionEmitter.createDirectTemplateAction(lexFactory, null, "x = 2;"));
		lx.actionFuncs.put(lexRule, raf);
		lx.flatActions = Collections.emptyList();
		lx.flatSempreds = Collections.singletonList(
			new FlatSempredCase(lexFactory, 0, "RuleContext", false, true,
				DirectJavaActionEmitter.createDirectTemplateAction(lexFactory, null, "true")));
		lx.flatSempredHelpers = Collections.emptyList();
		String lexOut = DirectJavaCodeEmitter.renderToString(lfModel, SourceType.SOURCE, 72);
		assertTrue(lexOut.contains("abstract class LxE"));
		assertTrue(lexOut.contains("case 0:"));
		assertTrue(lexOut.contains("case 1:"));
		assertTrue(lexOut.contains("_sempred_0(_localctx)"));

		// emitSempredDispatch with both flatSempreds and sempredFuncs empty -> emits nothing
		lx.flatSempreds = Collections.emptyList();
		lx.sempredFuncs.clear();
		assertEquals("", emitWithWriter(w -> DirectJavaActionEmitter.emitSempredDispatch(w, lx, true, "")));

		// 3. DirectJavaOpEmitter edges: null ops, empty Action ops, null op, ArgAction, CaptureNextToken*, Sync, unknown SrcOp
		Action emptyTextAct = new Action(factory, (ActionAST) null);
		emptyTextAct.chunks = Arrays.<ActionChunk>asList(new ActionText(rf.ruleCtx, null), new ActionText(rf.ruleCtx, ""));
		Action emptyChunksAct = new Action(factory, (ActionAST) null);
		emptyChunksAct.chunks = Collections.emptyList();
		InlineOpGroup grpWithNull = new InlineOpGroup(factory, Arrays.<SrcOp>asList(null, new CaptureNextToken(factory, "c1")));
		ArgAction argAct = new ArgAction(factory, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1+2")), "int");
		argAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(rf.ruleCtx, "1+2"));
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		String opsOut = emitWithWriter(w -> {
			DirectJavaOpEmitter.emitSrcOps(w, parser, null, "Token", true);
			DirectJavaOpEmitter.emitSrcOp(w, parser, null, "Token");
			DirectJavaOpEmitter.emitSrcOps(w, parser, Arrays.<SrcOp>asList(
				null, nullChunksAct, emptyChunksAct, emptyTextAct,
				argAct, grpWithNull, new CaptureNextTokenType(factory, "tt"), tsi), "Token", false);
		});
		assertTrue(opsOut.contains("1+2"));
		assertTrue(opsOut.contains("c1 = _input.LT(1);"));
		assertTrue(opsOut.contains("tt = _input.LA(1);"));

		assertThrowsUnsupported(() -> DirectJavaOpEmitter.emitSrcOp(writer(), parser, new Sync(factory, r.ast, IntervalSet.of(1), 1, "s"), "Token"));
		assertThrowsUnsupported(() -> DirectJavaOpEmitter.emitSrcOp(writer(), parser, new SrcOp(factory) { }, "Token"));

		// InvokeRule with non-GrammarASTWithOptions ast, and with both p option and args
		RuleRefAST pAst = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "s"));
		pAst.setOption("p", new GrammarAST(new CommonToken(ANTLRParser.INT, "3")));
		InvokeRule invP = new InvokeRule(factory, pAst, null);
		invP.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(rf.ruleCtx, "99"));
		String invPOut = emitWithWriter(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, invP, "Token"));
		assertTrue(invPOut.contains("s(3,99);"));
		InvokeRule invPlain = new InvokeRule(factory, new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		String invPlainOut = emitWithWriter(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, invPlain, "Token"));
		assertTrue(invPlainOut.contains("s();"));
		org.antlr.v4.codegen.model.MatchToken mtNullLbl = new org.antlr.v4.codegen.model.MatchToken(
			factory, (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0));
		mtNullLbl.labels = null;
		String mtNullOut = emitWithWriter(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, mtNullLbl, "Token"));
		assertTrue(mtNullOut.contains("_match("));

		// 4. DirectJavaChoiceEmitter remaining edges using real DecisionState / Loop ASTs
		ctrl.currentRule.push(rf);
		GrammarAST blkAst = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST optAst = (GrammarAST) g.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST plusAst = (GrammarAST) g.getRule("plusR").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST plusMultiAst = (GrammarAST) g.getRule("plusMultiR").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		CodeBlockForAlt alt1 = new CodeBlockForAlt(factory);
		alt1.addOp(new CaptureNextToken(factory, "t"));
		CodeBlockForAlt alt2 = new CodeBlockForAlt(factory);
		alt2.addOp(new CaptureNextTokenType(factory, "u"));
		List<CodeBlockForAlt> twoAlts = Arrays.asList(alt1, alt2);
		List<SrcOp> pre = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "pre"));
		List<SrcOp> iter = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "it"));

		// LL1AltBlock deferredSync + switch + !compactControlFlow (L78-80) and non-deferred with label+preamble
		parser.compactControlFlow = false;
		parser.compactSyncLa = false;
		LL1AltBlock ll1DefSwitch = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1DefSwitch.deferredSync = true;
		ll1DefSwitch.altTests = null;
		ll1DefSwitch.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		ll1DefSwitch.error = new ThrowNoViableAlt(factory, blkAst, null);
		String ll1SwOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1DefSwitch, "Token"));
		assertTrue(ll1SwOut.contains("if (_syncChoiceMiss()) continue;"));

		LL1AltBlock ll1LabeledPre = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1LabeledPre.deferredRule = rf;
		ll1LabeledPre.label = new TokenDecl(factory, "lbl");
		ll1LabeledPre.preamble = pre;
		ll1LabeledPre.altTests = Arrays.asList(tsi, tsi);
		ll1LabeledPre.error = new ThrowNoViableAlt(factory, blkAst, null);
		String ll1PreOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1LabeledPre, "Token"));
		assertTrue(ll1PreOut.contains("_localctx.lbl = _input.LT(1);"));
		assertTrue(ll1PreOut.contains("pre = _input.LT(1);"));

		LL1AltBlock ll1NonDefPre = new LL1AltBlock(factory, blkAst, twoAlts);
		ll1NonDefPre.label = new TokenDecl(factory, "lbl2");
		ll1NonDefPre.preamble = pre;
		ll1NonDefPre.altTests = Arrays.asList(tsi, tsi);
		ll1NonDefPre.error = new ThrowNoViableAlt(factory, blkAst, null);
		String ll1NonDefOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, ll1NonDefPre, "Token"));
		assertTrue(ll1NonDefOut.contains("_localctx.lbl2 = _input.LT(1);"));

		// LL1OptionalBlock with altTests (2 tests) & !compactSyncLa (L171, L178)
		LL1OptionalBlock ll1OptTests = new LL1OptionalBlock(factory, blkAst, twoAlts);
		ll1OptTests.altTests = Arrays.asList(tsi, tsi);
		String ll1OptOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1OptionalBlock(w, parser, ll1OptTests, "Token"));
		assertTrue(ll1OptOut.contains("_la = _input.LA(1);"));
		assertTrue(ll1OptOut.contains("else if ("));

		// LL1OptionalBlockSingleAlt / LL1StarBlockSingleAlt / LL1PlusBlockSingleAlt with preamble & iteration
		LL1OptionalBlockSingleAlt optS = new LL1OptionalBlockSingleAlt(factory, optAst, Collections.singletonList(alt1));
		optS.preamble = pre;
		optS.expr = tsi;
		String optSOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, parser, optS, "Token"));
		assertTrue(optSOut.contains("pre = _input.LT(1);"));

		LL1StarBlockSingleAlt starS = new LL1StarBlockSingleAlt(factory, starAst, Collections.singletonList(alt1));
		starS.preamble = pre;
		starS.iteration = iter;
		starS.loopExpr = tsi;
		String starSOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt(w, parser, starS, "Token"));
		assertTrue(starSOut.contains("pre = _input.LT(1);"));
		assertTrue(starSOut.contains("it = _input.LT(1);"));

		LL1PlusBlockSingleAlt plusS = new LL1PlusBlockSingleAlt(factory, plusAst, Collections.singletonList(alt1));
		plusS.preamble = pre;
		plusS.iteration = iter;
		plusS.loopExpr = tsi;
		String plusSOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitLL1PlusBlockSingleAlt(w, parser, plusS, "Token"));
		assertTrue(plusSOut.contains("pre = _input.LT(1);"));
		assertTrue(plusSOut.contains("it = _input.LT(1);"));

		// AltBlock with label + preamble -> _sync + _adaptivePredict (L304-309)
		AltBlock altBlk = new AltBlock(factory, blkAst, twoAlts);
		altBlk.label = new TokenDecl(factory, "abLbl");
		altBlk.preamble = pre;
		String abOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitAltBlock(w, parser, altBlk, "Token"));
		assertTrue(abOut.contains("_localctx.abLbl = _input.LT(1);"));
		assertTrue(abOut.contains("_adaptivePredict("));

		// PlusBlock with >1 alts (both greedy and non-greedy) -> L417-429
		PlusBlock pbGreedy = new PlusBlock(factory, plusMultiAst, twoAlts);
		pbGreedy.error = new ThrowNoViableAlt(factory, blkAst, null);
		String pbGOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitPlusBlock(w, parser, pbGreedy, "Token"));
		assertTrue(pbGOut.contains("switch (_alt)"));
		assertTrue(pbGOut.contains("case 1:"));
		assertTrue(pbGOut.contains("case 2:"));

		GrammarAST plusMultiNGAst = (GrammarAST) g.getRule("plusMultiNG").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		PlusBlock pbNonGreedy = new PlusBlock(factory, plusMultiNGAst, twoAlts);
		pbNonGreedy.error = new ThrowNoViableAlt(factory, blkAst, null);
		String pbNGOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitPlusBlock(w, parser, pbNonGreedy, "Token"));
		assertTrue(pbNGOut.contains("case 1+1:"));
		assertTrue(pbNGOut.contains("case 2+1:"));

		// StarBlock with directPrecSwitch + non-empty iteration
		StarBlock sbPrec = new StarBlock(factory, starAst, twoAlts);
		sbPrec.iteration = iter;
		sbPrec.directPrecSwitch = new StarBlock.DirectPrecSwitch(
			1, 1, 10, 2,
			Collections.singletonList(new StarBlock.PrecCase(Collections.singletonList("A"), 2, 1)));
		String sbPrecOut = emitWithWriter(w -> DirectJavaChoiceEmitter.emitStarBlock(w, parser, sbPrec, "Token"));
		assertTrue(sbPrecOut.contains("it = _input.LT(1);"));
		assertTrue(sbPrecOut.contains("_precSwitch"));

		// 5. DirectJavaMetadataEmitter edges: multi-segment compactSerializedATN, abstract parser, allowListed without sempreds, null atn
		SerializedATN multiCompact = new SerializedATN(factory, g.atn, Arrays.asList("s"));
		Field csField = SerializedATN.class.getDeclaredField("compactSegments");
		csField.setAccessible(true);
		csField.set(multiCompact, Arrays.asList(new String[]{"\\3", "\\4"}, new String[]{"\\5"}));
		String multiCompactOut = emitWithWriter(w -> DirectJavaMetadataEmitter.emitSerializedATN(w, multiCompact));
		assertTrue(multiCompactOut.contains("_serializedATNSegment0"));
		assertTrue(multiCompactOut.contains("_serializedATNSegment1"));
		assertTrue(multiCompactOut.contains("Utils.join(new String[] { _serializedATNSegment0, _serializedATNSegment1 }, \"\")"));

		pf.genPackage = "";
		pf.namedActions = null;
		parser.abstractRecognizer = true;
		parser.tokens = Collections.emptyMap();
		parser.allowListedSempredTexts = Collections.singletonList(new Recognizer.SempredTextEntry(0, 0, "\"ok\""));
		parser.atn = null;
		String metaEdgeOut = DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72);
		assertTrue(metaEdgeOut.contains("abstract class EdgeAllParser"));
		assertTrue(metaEdgeOut.contains("getSempredText"));
		assertFalse(metaEdgeOut.contains("package "));
	}

	@Test
	public void testDirectSourceGenTriggersValidAndMalformedAstShapes() throws Exception {
		Grammar g = buildGrammar("grammar TrigG; s : A ; A : 'a' ;", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.buildParserOutputModel(false);
		DirectSourceGenTriggers tr = new DirectSourceGenTriggers(ctrl);

		// 1. Non-BlockAST and wrong type at top level (L58-59)
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(new GrammarAST(new CommonToken(ANTLRParser.ID, "x"))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(new BlockAST(new CommonToken(ANTLRParser.ID, "x"))));

		// 2. Empty BlockAST after OPTIONS (L74-75)
		BlockAST emptyAfterOpts = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		emptyAfterOpts.addChild(new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(emptyAfterOpts));

		// 3. Non-AltAST child in block (L94-95)
		BlockAST badAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		badAltBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notAlt")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(badAltBlk));
		BlockAST wrongTypeAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		wrongTypeAltBlk.addChild(new AltAST(new CommonToken(ANTLRParser.ID, "wrongType")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrongTypeAltBlk));

		// 4. Empty AltAST after ELEMENT_OPTIONS (L106-107)
		BlockAST emptyAltBlk = wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(emptyAltBlk));

		// 5. Malformed ASSIGN (childCount != 2, and rhs == BLOCK non-BlockAST -> L66)
		GrammarAST badAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		badAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(badAssign)));

		GrammarAST assignBlockBad = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assignBlockBad.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		assignBlockBad.addChild(new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(assignBlockBad)));

		// 6. Non-ActionAST for ACTION & SEMPRED (L153-160)
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{}")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.SEMPRED, "{}?")))));

		// 7. Malformed OPTIONAL / CLOSURE / POSITIVE_CLOSURE (childCount != 1)
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.CLOSURE, "*")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+")))));

		// 8. Malformed NOT / RANGE / DOT / SET / unknown atom
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.NOT, "~")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.RANGE, "..")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.DOT, ".")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.SET, "SET")))));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(new GrammarAST(new CommonToken(ANTLRParser.ID, "UNKNOWN")))));

		// 9. Valid RANGE (returns null -> L203) & valid DOT with STRING_LITERAL, TOKEN_REF, RULE_REF, and invalid target (L205-252)
		GrammarAST validRange = new GrammarAST(new CommonToken(ANTLRParser.RANGE, ".."));
		validRange.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		validRange.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		List<? extends SrcOp> rangeOps = tr.walkRuleBlock(wrapAlt(validRange));
		assertNotNull(rangeOps);

		GrammarAST realTokenAst = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK)
			.getChild(0).getChild(0);
		GrammarAST validDotTok = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		validDotTok.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
		validDotTok.addChild(realTokenAst.dupTree());
		assertNotNull(tr.walkRuleBlock(wrapAlt(validDotTok)));

		GrammarAST badDotTarget = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		badDotTarget.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
		badDotTarget.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")));
		assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(wrapAlt(badDotTarget)));

		// 10. TOKEN_REF with 2 children where child(0) is ARG_ACTION (L215-218)
		GrammarAST tokWithArg = realTokenAst.dupNode();
		tokWithArg.addChild(new GrammarAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		tokWithArg.addChild(new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "OPTS")));
		assertNotNull(tr.walkRuleBlock(wrapAlt(tokWithArg)));

		// 11. TOKEN_REF with 2 children where child(0) is NOT ARG_ACTION (false branch of L216)
		GrammarAST tokNoArg = realTokenAst.dupNode();
		tokNoArg.addChild(new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "OPTS")));
		tokNoArg.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "extra")));
		assertNotNull(tr.walkRuleBlock(wrapAlt(tokNoArg)));

		// 12. Valid ASSIGN with rhs == BLOCK (L147-148)
		BlockAST innerBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST innerAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		innerAlt.addChild(realTokenAst.dupTree());
		innerBlk.addChild(innerAlt);
		GrammarAST assignBlk = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assignBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "lbl")));
		assignBlk.addChild(innerBlk);
		assertNotNull(tr.walkRuleBlock(wrapAlt(assignBlk)));
	}

	private static BlockAST wrapAlt(GrammarAST elem) {
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}

	private static DirectJavaWriter writer() {
		return new DirectJavaWriter(new StringWriter(), "\n", 72);
	}

	private interface WriterAction {
		void run(DirectJavaWriter w) throws IOException;
	}

	private static String emitWithWriter(WriterAction action) throws IOException {
		StringWriter sw = new StringWriter();
		action.run(new DirectJavaWriter(sw, "\n", 72));
		return sw.toString();
	}

	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	private static void assertThrowsUnsupported(ThrowingRunnable r) throws Exception {
		try {
			r.run();
			fail("Expected UnsupportedModelNode");
		}
		catch (UnsupportedModelNode expected) {
			assertSame(UnsupportedModelNode.INSTANCE, expected);
		}
	}

	private static void assertThrowsUnsupportedAst(ThrowingRunnable r) {
		try {
			r.run();
			fail("Expected UnsupportedAstShape");
		}
		catch (UnsupportedAstShape expected) {
			assertSame(UnsupportedAstShape.INSTANCE, expected);
		}
		catch (Exception other) {
			fail("Unexpected exception: " + other);
		}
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
		assertEquals(0, tool.getNumErrors());
		return g;
	}

	private static AttributeDecl attrDecl(OutputModelFactory factory, String type, String name, String initValue) {
		Attribute a = new Attribute(name, type + " " + name);
		a.type = type;
		a.initValue = initValue;
		return new AttributeDecl(factory, a);
	}
}
