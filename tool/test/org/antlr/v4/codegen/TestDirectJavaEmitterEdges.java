/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.*;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Targeted unit tests for edge branches, defensive fallbacks, formatting
 * primitives, empty/null collections, and malformed-AST guards across all
 * {@code DirectJava*Emitter} helpers and {@link DirectSourceGenTriggers}.
 */
public class TestDirectJavaEmitterEdges {

	@Test
	public void testDirectJavaWriterIndentsAnchorsWrappingAndEscapes() throws Exception {
		StringWriter sw = new StringWriter();
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", 10);
		w.pop().unanchor().w(null).w("").s(null).s("").indentExpr("\t", null).indentExpr("\t", "");
		assertEquals("", sw.toString());

		w.push(null).push("");
		for (int i = 0; i < 18; i++) w.push("");
		w.push("  ");
		for (int i = 0; i < 21; i++) w.pop();

		w.s("abcde");
		for (int i = 0; i < 10; i++) w.anchor();
		w.push("\t").nl().s("x");
		for (int i = 0; i < 10; i++) w.unanchor();
		w.pop().nl();
		assertEquals("abcde\n\t    x\n", sw.toString());

		StringWriter sw2 = new StringWriter();
		new DirectJavaWriter(sw2, "\n", 8).c('\r').c('a').c('\n').w("bc\r\nde\rfg");
		assertEquals("a\nbc\ndefg", sw2.toString());

		StringWriter sw3 = new StringWriter();
		new DirectJavaWriter(sw3, "\n", -1).s("0123456789").wrap("WRAP").wrapNl();
		assertEquals("0123456789", sw3.toString());

		StringWriter sw4 = new StringWriter();
		new DirectJavaWriter(sw4, "\n", 5).wrap("W").wrapNl().s("ab").wrap("W").wrapNl()
			.s("cdef").wrap(null).wrap("+\r\n>").s("12345").wrapNl().s("z");
		assertEquals("abcdef+\n>12345\nz", sw4.toString());

		StringWriter sw5 = new StringWriter();
		DirectJavaWriter w5 = new DirectJavaWriter(sw5, "\n", 72);
		assertTrue(w5.isAtStartOfLine() && w5.currentIndent().isEmpty());
		assertEquals("", w5.push(null).currentIndent());
		assertEquals("\t", w5.pop().push("\t").currentIndent());
		assertEquals("\t", w5.push(null).currentIndent());
		assertEquals("\t\t", w5.push("\t").currentIndent());
		w5.pop().pop().pop().push("  ").push(null).push("").nl().s("x");
		assertFalse(w5.isAtStartOfLine());
		assertTrue(w5.nl().isAtStartOfLine());
		w5.markMidLine();
		assertFalse(w5.isAtStartOfLine());
		w5.pop().pop().pop();
		assertEquals("\n  x\n", sw5.toString());

		assertEquals("", DirectJavaWriter.escapeJava(null));
		assertEquals("plain", DirectJavaWriter.escapeJava("plain"));
		assertEquals("a\\u005Cu1234b", DirectJavaWriter.escapeJava("a\\u1234b"));
		assertEquals("", DirectJavaWriter.capitalize(null));
		assertEquals("", DirectJavaWriter.capitalize(""));
		assertEquals("Abc", DirectJavaWriter.capitalize("Abc"));
		assertEquals("Abc", DirectJavaWriter.capitalize("abc"));
	}

	@Test
	public void testDirectJavaCodeEmitterFallbacksIoErrorsAndErrorShortCircuit() throws Throwable {
		withSt4DebugFlags(false, false, () -> {
			assertThrowsUnsupportedModel(() -> DirectJavaCodeEmitter.renderToString(
				new OutputModelObject(null) { }, SourceType.SOURCE, 72));

			final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
			Tool failingTool = new Tool() {
				@Override
				public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
					throw new IOException("disk full: " + fileName);
				}
			};
			installQuietListener(failingTool, errors, null);
			failingTool.gen_listener = true;
			failingTool.gen_visitor = true;

			Grammar fg = parseAndProcess(failingTool, "grammar FailG; s : A ; A : 'a' ;");
			CodeGenerator failGen = new CodeGenerator(fg);
			failGen.lineWidth = 100;
			assertTrue(DirectJavaCodeEmitter.tryProcess(failGen, failingTool.errMgr.getNumErrors()));
			assertFalse(errors.isEmpty());

			errors.clear();
			Grammar flx = parseAndProcess(failingTool, "lexer grammar FailLex; A : 'a' ;");
			assertTrue(DirectJavaCodeEmitter.tryProcess(
				new CodeGenerator(flx), failingTool.errMgr.getNumErrors()));
			assertFalse(errors.isEmpty());

			Grammar sg = buildGrammar("grammar ErrSplit; s : A ; A : 'a' ;", true, true, true);
			assertTrue(DirectJavaCodeEmitter.tryProcess(new CodeGenerator(sg), -1));
			assertFalse(DirectJavaCodeEmitter.tryProcess(new CodeGenerator(null, sg, "Java"), 0));

			CodeGenerator pExtGen = new CodeGenerator(sg);
			OutputModelController pExtCtrl = createController(pExtGen, true);
			pExtCtrl.addExtension(new CodeGeneratorExtension(pExtCtrl.delegate));
			assertFalse(DirectJavaCodeEmitter.tryProcess(pExtGen, 0, pExtCtrl));

			Grammar lxExtG = buildGrammar("lexer grammar LexExt; A : 'a' ;", false, false, false);
			CodeGenerator lExtGen = new CodeGenerator(lxExtG);
			assertTrue(DirectJavaCodeEmitter.tryProcess(lExtGen, -1));
			OutputModelController lExtCtrl = createController(lExtGen, true);
			lExtCtrl.addExtension(new CodeGeneratorExtension(lExtCtrl.delegate));
			assertFalse(DirectJavaCodeEmitter.tryProcess(lExtGen, 0, lExtCtrl));
		});
	}

	@Test
	public void testSplitParserAtomicRollbackOnUnsupportedModelNode() throws Throwable {
		withSt4DebugFlags(false, false, () -> {
			Map<String, String> written = new LinkedHashMap<String, String>();
			List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
			Tool memTool = memoryTool(written, errors);
			memTool.gen_split_parser = true;
			Grammar g = parseAndProcess(memTool, "grammar AtomicSplit; s : A ; A : 'a' ;");
			CodeGenerator gen = new CodeGenerator(g);

			OutputModelController ctrl = createController(gen, true);
			ParserFile model = (ParserFile) ctrl.buildParserOutputModel(SourceType.SOURCE_LEAN);
			// Inject an unsupported Sync op into rule body so SOURCE_DFA & SOURCE_CONTEXTS
			// succeed in memory while SOURCE_LEAN signals UnsupportedModelNode.
			RuleFunction sRf = model.parser.funcs.get(0);
			sRf.code.add(new Sync(ctrl.delegate, g.getRule("s").ast, IntervalSet.of(1), 1, "s"));

			assertFalse(DirectJavaCodeEmitter.renderSplitParserAndWrite(gen, memTool.errMgr.getNumErrors(), 220, model));
			assertTrue("Must not open or write any split-parser output on fallback: " + written.keySet(), written.isEmpty());
			assertTrue(errors.isEmpty());

			// Also cover error short-circuit after first split file IOException
			final int[] writeCalls = new int[1];
			Tool failSecondTool = new Tool() {
				@Override
				public Writer getOutputFileWriter(Grammar gr, String fileName) throws IOException {
					if (++writeCalls[0] == 1) {
						throw new IOException("fail dfa");
					}
					return new StringWriter();
				}
			};
			List<ANTLRMessage> failErrs = new ArrayList<ANTLRMessage>();
			installQuietListener(failSecondTool, failErrs, null);
			failSecondTool.gen_split_parser = true;
			Grammar fg = parseAndProcess(failSecondTool, "grammar SplitIo; s : A ; A : 'a' ;");
			CodeGenerator fgen = new CodeGenerator(fg);
			ParserFile fmodel = (ParserFile) createController(fgen, true).buildParserOutputModel(SourceType.SOURCE_LEAN);
			assertTrue(DirectJavaCodeEmitter.renderSplitParserAndWrite(fgen, failSecondTool.errMgr.getNumErrors(), 220, fmodel));
			assertEquals(1, writeCalls[0]);
			assertEquals(1, failErrs.size());

			// And cover tryProcess fallback returning false on split-parser UnsupportedModelNode
			sRf.code.remove(sRf.code.size() - 1);
			OutputModelController badSplitCtrl = new OutputModelController(ctrl.delegate) {
				@Override
				public OutputModelObject buildParserOutputModel(SourceType st) {
					ParserFile pf = (ParserFile) super.buildParserOutputModel(st);
					pf.parser.funcs.get(0).code.add(new Sync(ctrl.delegate, g.getRule("s").ast, IntervalSet.of(1), 1, "s"));
					return pf;
				}
			};
			assertFalse(DirectJavaCodeEmitter.tryProcess(gen, memTool.errMgr.getNumErrors(), badSplitCtrl));
			assertTrue(written.isEmpty());

			// And cover non-split tryProcess fallback on UnsupportedModelNode
			memTool.gen_split_parser = false;
			OutputModelController badNonSplitCtrl = new OutputModelController(ctrl.delegate) {
				@Override
				public OutputModelObject buildParserOutputModel(boolean header) {
					ParserFile pf = (ParserFile) super.buildParserOutputModel(header);
					pf.parser.funcs.get(0).code.add(new Sync(ctrl.delegate, g.getRule("s").ast, IntervalSet.of(1), 1, "s"));
					return pf;
				}
			};
			assertFalse(DirectJavaCodeEmitter.tryProcess(gen, memTool.errMgr.getNumErrors(), badNonSplitCtrl));
			assertTrue(written.isEmpty());
		});
	}

	@Test
	public void testRuleFunctionEntryKindAndSt4JavaFragmentBridgeOverrides() throws Throwable {
		Grammar g = buildGrammar(
			"grammar BridgeTest;\nplain : A ;\nsingleLbl : A # OnlyA ;\nll1Lbl : A # L1 | B # L2 ;\n" +
			"altLbl : A A # A1 | A B # A2 ;\nstarR : (A A)* ;\nA:'a'; B:'b';",
			false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = createController(gen, false);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		ParserFactory factory = (ParserFactory) ctrl.delegate;

		// Verify optimizer stamps RuleFunction.entryKind atomically alongside legacy fields
		assertEquals(RuleFunction.EntryKind.COMPACT_SINGLE_ALT_ENTRY, parser.funcs.get(0).entryKind);
		assertFalse(parser.funcs.get(0).resolveEntryKind().isDeferred());
		assertEquals(RuleFunction.EntryKind.DIRECT_ALT_LABEL, parser.funcs.get(1).entryKind);
		assertEquals(RuleFunction.EntryKind.DEFERRED_LL1_BLOCK, parser.funcs.get(2).entryKind);
		assertTrue(parser.funcs.get(2).resolveEntryKind().isDeferred());
		assertEquals(RuleFunction.EntryKind.DEFERRED_ALT_BLOCK, parser.funcs.get(3).entryKind);
		assertTrue(parser.funcs.get(3).resolveEntryKind().isDeferred());

		// Verify resolveEntryKind() fallback precedence for legacy callers setting only legacy fields
		Rule plainRule = g.getRule("plain");
		RuleFunction synth = new RuleFunction(factory, plainRule);
		assertEquals(RuleFunction.EntryKind.STANDARD, synth.resolveEntryKind());
		synth.entryKind = null;
		assertEquals(RuleFunction.EntryKind.STANDARD, synth.resolveEntryKind());
		synth.compactRuleEntry = true;
		assertEquals(RuleFunction.EntryKind.COMPACT_RULE_ENTRY, synth.resolveEntryKind());
		synth.compactSingleAltEntry = true;
		assertEquals(RuleFunction.EntryKind.COMPACT_SINGLE_ALT_ENTRY, synth.resolveEntryKind());
		synth.directAltLabel = "OnlyA";
		assertEquals(RuleFunction.EntryKind.DIRECT_ALT_LABEL, synth.resolveEntryKind());
		GrammarAST blkAst = (GrammarAST) g.getRule("altLbl").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		synth.deferredAltBlock = new AltBlock(factory, blkAst, Collections.<CodeBlockForAlt>emptyList());
		assertEquals(RuleFunction.EntryKind.DEFERRED_ALT_BLOCK, synth.resolveEntryKind());
		synth.deferredLL1Block = new LL1AltBlock(factory, blkAst, Collections.<CodeBlockForAlt>emptyList());
		assertEquals(RuleFunction.EntryKind.DEFERRED_LL1_BLOCK, synth.resolveEntryKind());
		synth.entryKind = RuleFunction.EntryKind.COMPACT_RULE_ENTRY;
		assertEquals(RuleFunction.EntryKind.COMPACT_RULE_ENTRY, synth.resolveEntryKind());

		// Verify St4JavaFragmentBridge preserves custom Target MatchToken override & standalone walks
		STGroup base = gen.getTarget().getTemplates();
		STGroup custom = new STGroupString("MatchToken(m) ::= \"/*CUSTOM_MATCH:<m.name>*/\"\n");
		custom.importTemplates(base);
		String renderedCustom = new OutputModelWalker(g.tool, custom).walk(pf, false).render();
		assertTrue(renderedCustom.contains("/*CUSTOM_MATCH:A*/") && renderedCustom.contains("/*CUSTOM_MATCH:B*/"));
		STGroup standaloneGroup = new STGroupString("UnknownModel(o, _java) ::= \"OK:<_java>\"\n");
		assertEquals("OK:", new OutputModelWalker(g.tool, standaloneGroup).walk(new UnknownModel(), false).render());

		OutputModelWalker walker = new OutputModelWalker(g.tool, base);

		// Multi-op emitOpList(..., false) under active indent -> exact Direct==ST4 parity, 0 mid-line tabs
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		CodeBlockForAlt starAlt = new CodeBlockForAlt(factory);
		starAlt.addOp(new CaptureNextToken(factory, "bodyTok"));
		StarBlock sb = new StarBlock(factory, starAst, Collections.singletonList(starAlt));
		Action multiLineAct = new Action(factory, (ActionAST) null);
		multiLineAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "m1();\nm2();"));
		sb.iteration = Arrays.<SrcOp>asList(new CaptureNextToken(factory, "it1"), multiLineAct);
		String sbSt4 = walker.walk(sb, false).render().replace("\r\n", "\n");
		assertEquals(emitChoice(parser, sb), sbSt4);
		assertTrue(sbSt4.contains("\tit1 = _input.LT(1);m1();\n\tm2();"));
		assertFalse(sbSt4.contains("LT(1);\tm1()"));

		RuleFunction defRf = parser.funcs.get(2);
		Action emptyAct = new Action(factory, (ActionAST) null);
		emptyAct.chunks = Collections.emptyList();
		List<SrcOp> origDefCode = defRf.code;
		defRf.code = Arrays.<SrcOp>asList(null, emptyAct, new CaptureNextToken(factory, "c1"), new CaptureNextTokenType(factory, "c2"));
		String defSt4 = renderSt4(gen, pf, SourceType.SOURCE, 72);
		assertEquals(DirectJavaCodeEmitter.renderToString(pf, SourceType.SOURCE, 72), defSt4);
		assertTrue(defSt4.contains("\t\t\tc1 = _input.LT(1);c2 = _input.LA(1);"));
		assertFalse(defSt4.contains("LT(1);\t"));
		defRf.code = origDefCode;

		// LeftFactoredRuleFunction, LeftUnfactoredRuleFunction & DirectLL2Switch via ST4 OutputModelWalker
		LeftFactoredRuleFunction lf = new LeftFactoredRuleFunction(factory, plainRule);
		lf.variantOf = "plain";
		lf.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, plainRule.ast, null));
		lf.locals = new OrderedHashSet<Decl>();
		lf.locals.add(new TokenDecl(factory, "l1"));
		lf.locals.add(new TokenDecl(factory, "l2"));
		InSetHelper helper = new InSetHelper(factory, "_inSet_0", new TestSetInline(factory, plainRule.ast, IntervalSet.of(1), 1));
		lf.outlinedInSetHelpers = Collections.singletonList(helper);
		assertEquals(
			emitDirect(w -> DirectJavaRuleEmitter.emitLeftFactoredOrUnfactoredRuleBody(w, parser, lf, "Token", null, true)),
			walker.walk(lf, false).render().replace("\r\n", "\n"));
		LeftUnfactoredRuleFunction lu = new LeftUnfactoredRuleFunction(factory, plainRule);
		lu.variantOf = "plain";
		lu.code = Collections.<SrcOp>singletonList(new ThrowNoViableAlt(factory, plainRule.ast, null));
		assertEquals(
			emitDirect(w -> DirectJavaRuleEmitter.emitLeftFactoredOrUnfactoredRuleBody(w, parser, lu, "Token", null, false)),
			walker.walk(lu, false).render().replace("\r\n", "\n"));
		DirectLL2Switch ll2Sw = new DirectLL2Switch(factory, 0, 1, "_ll2_0",
			Collections.singletonList(new DirectLL2Switch.DirectCase(new String[]{"A", "B"}, 1)),
			Collections.singletonList(new DirectLL2Switch.CollisionArm("A",
				Collections.singletonList(new DirectLL2Switch.DirectCase(new String[]{"B"}, 2)))));
		assertEquals(emitDirect(w -> DirectJavaOpEmitter.emitDirectLl2Switch(w, ll2Sw)), walker.walk(ll2Sw, false).render().replace("\r\n", "\n"));
		RuleFunction plainRf = parser.funcs.get(0);
		plainRf.outlinedInSetHelpers = Collections.singletonList(helper);
		assertTrue(walker.walk(plainRf, false).render().contains("private static boolean _inSet_0"));
		plainRf.outlinedInSetHelpers = null;

		// resolveParser edges: ParserFile(parser), root instanceof Parser, ParserFile(null parser), null root/controller/omo
		OutputModelObject origRoot = ctrl.root;
		CodeBlockForAlt cba = new CodeBlockForAlt(factory);
		cba.addOp(new ThrowNoViableAlt(factory, plainRule.ast, null));
		for (OutputModelObject root : Arrays.<OutputModelObject>asList(origRoot, parser, new ParserFile(factory, "Empty.java"))) {
			ctrl.root = root;
			assertTrue(walker.walk(cba, false).render().contains("throw new NoViableAltException(this);"));
		}
		ctrl.root = null;
		GrammarAST ll1Ast = (GrammarAST) g.getRule("ll1Lbl").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		LL1OptionalBlock nullParserOpt = new LL1OptionalBlock(factory, ll1Ast, Collections.singletonList(cba));
		nullParserOpt.altTests = null;
		nullParserOpt.altLook = Collections.singletonList(new String[]{"A"});
		assertTrue(walker.walk(nullParserOpt, false).render().contains("switch (_input.LA(1))"));
		ctrl.root = origRoot;
		CodeBlockForAlt noCtrlBlk = new CodeBlockForAlt(factory);
		noCtrlBlk.factory = new ParserFactory(gen);
		noCtrlBlk.addOp(new ThrowNoViableAlt(factory, plainRule.ast, null));
		assertTrue(walker.walk(noCtrlBlk, false).render().contains("throw new NoViableAltException(this);"));
		ST nullOmoSt = new ST("<_java>");
		St4JavaFragmentBridge.populate(base, null, null, nullOmoSt);
		assertEquals("", nullOmoSt.render());

		// Custom STGroup omitting _ind1/_ind2/_ind3/_casesCompact -> graceful fallback, zero NPE
		STGroup minimalGroup = new STGroupString(
			"LL1AltBlock(choice, preamble, alts, error, altTests, defaultArmTest, defaultArmAlt, _java) ::= \"<_java>\"\n" +
			"CodeBlockForAlt(currentAltCodeBlock, locals, preamble, ops, _java) ::= \"<_java>\"\n" +
			"ThrowNoViableAlt(t) ::= \"throw new NoViableAltException(this);\"\n" +
			"CaptureNextToken(c) ::= \"<c.varName> = _input.LT(1);\"\n");
		LL1AltBlock ll1Mini = new LL1AltBlock(factory, ll1Ast, Collections.singletonList(starAlt));
		ll1Mini.deferredSync = true;
		ll1Mini.altTests = null;
		ll1Mini.altLook = Collections.singletonList(new String[]{"A", "B"});
		ll1Mini.error = new ThrowNoViableAlt(factory, ll1Ast, null);
		String miniOut = new OutputModelWalker(g.tool, minimalGroup).walk(ll1Mini, false).render();
		assertTrue(miniOut.contains("case A: case B:") && miniOut.contains("throw new NoViableAltException(this);"));

		// Bridge edge guards: 4-tab wrapIndented, mid-line appendSt, isTabsOnly, null/empty/mismatched attrs
		assertTrue(St4JavaFragmentBridge.isTabsOnly("\t\t"));
		assertFalse(St4JavaFragmentBridge.isTabsOnly("\t "));
		ST host = new ST(base, "<_java>");
		host.add("single", new ST("S;"));
		host.add("oneOp", new ST("O1;"));
		host.add("twoOps", Arrays.asList(new ST("O1;"), new ST("O2;")));
		for (String bad : new String[]{"badSt", "badList", "namedActions", "finallyAction"}) host.add(bad, "x");
		St4JavaFragmentBridge br = new St4JavaFragmentBridge(base, host);
		DirectJavaWriter bw = new DirectJavaWriter(br.sb, "\n", -1);
		bw.nl().push("\t\t\t\t");
		br.emitSingleOp(bw, "single", null);
		bw.pop().nl().push("\t").s("mid ");
		br.emitSingleOp(bw, "single", null);
		bw.pop().nl().push("\t");
		br.emitOpList(bw, "oneOp", Arrays.<SrcOp>asList(null, emptyAct), false);
		br.emitOpList(bw, "oneOp", Arrays.<SrcOp>asList(new CaptureNextToken(factory, "x"), new CaptureNextToken(factory, "y")), false);
		bw.pop().nl();
		br.emitOpList(bw, "oneOp", null, false);
		br.emitOpList(bw, "twoOps", Arrays.<SrcOp>asList(new CaptureNextToken(factory, "a"), new CaptureNextToken(factory, "b")), false);
		br.emitOpList(bw, "oneOp", Arrays.<SrcOp>asList(null, emptyAct, new CaptureNextToken(factory, "a"), emptyAct, new CaptureNextToken(factory, "b")), true);
		List<SrcOp> nullLeadOps = Arrays.<SrcOp>asList(null, new CaptureNextToken(factory, "a"), new CaptureNextToken(factory, "b"));
		br.emitOpAt(bw, "oneOp", null, 0);
		for (int idx : new int[]{-1, 3, 0, 2, 1}) br.emitOpAt(bw, "oneOp", nullLeadOps, idx);
		br.emitSingleOp(bw, "badSt", null);
		br.emitDecls(bw, "badList", null, ",", false);
		br.emitDecls(bw, "twoOps", null, ",", true);
		br.emitNamedAction(bw, null, "missing");
		br.emitFinallyAction(bw, null);
		br.flushText();
		host.add("_java", br.parts);
		String hostOut = host.render();
		assertTrue(hostOut.contains("\t\t\t\tS;") && hostOut.contains("\tmid S;") && hostOut.contains("O1;O2;"));

		// DirectJavaStructEmitter.emitDeclList & DirectJavaRuleEmitter null-parser / empty-locals / null-decl edges
		assertEquals("\nToken d1\nToken d2", emitDirect(w -> {
			DirectJavaStructEmitter.emitDeclList(w, "args", null, ",", null, "Token", null);
			DirectJavaStructEmitter.emitDeclList(w, "args", Collections.<Decl>emptyList(), ",", null, "Token", null);
			DirectJavaStructEmitter.emitLeadingSepDeclList(w, "locals",
				Arrays.<Decl>asList(null, new TokenDecl(factory, "d1"), null, new TokenDecl(factory, "d2")),
				"\n", null, "Token", null);
		}));
		RuleFunction nullParserRf = new RuleFunction(factory, plainRule);
		nullParserRf.code = Collections.emptyList();
		nullParserRf.locals = new OrderedHashSet<Decl>();
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitNormalRuleBody(w, null, nullParserRf, "Token", null))
			.contains("catch (RecognitionException re)"));
		nullParserRf.entryKind = RuleFunction.EntryKind.DEFERRED_ALT_BLOCK;
		assertTrue(emitDirect(w -> DirectJavaRuleEmitter.emitNormalRuleBody(w, null, nullParserRf, "Token", null))
			.contains("if (_localctx == null)"));
	}

	private static final class UnknownModel extends OutputModelObject {
		UnknownModel() { super(null); }
	}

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

	private static final String EDGE_ALL_GRAMMAR =
		"grammar EdgeAll;\ns : A A | B B ;\noptR : (A A)? ;\noptNG : (A)?? ;\nstarR : (A A)* ;\n" +
		"plusR : (A A)+ ;\nplusMultiR : (A A | B B)+ ;\nplusMultiNG : (A A | B B)+? ;\npredR : {true}? A ;\nA:'a'; B:'b';";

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

		// --- DirectJavaOuterAltEmitter ---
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

		Action emptyTextAct = new Action(factory, (ActionAST) null);
		emptyTextAct.chunks = Arrays.<ActionChunk>asList(new ActionText(rf.ruleCtx, null), new ActionText(rf.ruleCtx, ""));
		Action emptyChunksAct = new Action(factory, (ActionAST) null);
		emptyChunksAct.chunks = Collections.emptyList();
		InlineOpGroup grpWithNull = new InlineOpGroup(factory, Arrays.<SrcOp>asList(null, new CaptureNextToken(factory, "c1")));
		ArgAction argAct = new ArgAction(factory, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1+2")), "int");
		argAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(rf.ruleCtx, "1+2"));
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		String opsOut = emitDirect(w -> {
			DirectJavaOpEmitter.emitSrcOps(w, parser, null, "Token", true);
			DirectJavaOpEmitter.emitSrcOp(w, parser, null, "Token");
			DirectJavaOpEmitter.emitSrcOps(w, parser, Arrays.<SrcOp>asList(
				null, nullChunksAct, emptyChunksAct, emptyTextAct, argAct, grpWithNull,
				new CaptureNextTokenType(factory, "tt"), tsi), "Token", false);
		});
		assertTrue(opsOut.contains("1+2") && opsOut.contains("c1 = _input.LT(1);") && opsOut.contains("tt = _input.LA(1);"));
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
	public void testDirectJavaChoiceMetadataAndLexerEmitterEdges() throws Throwable {
		Grammar g = buildGrammar(EDGE_ALL_GRAMMAR, false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), true);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		Parser parser = pf.parser;
		Rule r = g.getRule("s");
		RuleFunction rf = parser.funcs.get(0);
		ctrl.currentRule.push(rf);
		TestSetInline tsi = new TestSetInline(factory, r.ast, IntervalSet.of(1), 1);

		// --- DirectJavaChoiceEmitter ---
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

		// DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt: cover all 3 (compactControlFlow, compactForLoop) outcomes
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
		for (List<SrcOp> it : Arrays.asList(iter, null, emptyOps)) {
			sb.iteration = it;
			assertTrue(emitChoice(parser, sb).contains("_precSwitch"));
		}
		StarBlock sbPlain = new StarBlock(factory, starAst, Collections.singletonList(alt1));
		sbPlain.iteration = emptyOps;
		assertTrue(emitChoice(parser, sbPlain).contains("while (_alt=="));

		// --- DirectJavaMetadataEmitter & Lexer edges ---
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
	}

	@Test
	public void testDirectSourceGenTriggersValidMalformedAndNullChildGuards() throws Throwable {
		Grammar g = buildGrammar("grammar TrigG; s : A ; A : 'a' ;", false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ctrl.buildParserOutputModel(false);
		DirectSourceGenTriggers tr = new DirectSourceGenTriggers(ctrl);
		GrammarAST realA = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0);

		BlockAST emptyAfterOpts = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		emptyAfterOpts.addChild(ast(ANTLRParser.OPTIONS, "OPTIONS"));
		BlockAST badAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		badAltBlk.addChild(ast(ANTLRParser.ID, "notAlt"));
		BlockAST wrongTypeAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		wrongTypeAltBlk.addChild(new AltAST(new CommonToken(ANTLRParser.ID, "wrongType")));
		BlockAST emptyAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		emptyAltBlk.addChild(new AltAST(new CommonToken(ANTLRParser.ALT, "ALT")));

		GrammarAST[] badRoots = {
			ast(ANTLRParser.ID, "x"), new BlockAST(new CommonToken(ANTLRParser.ID, "x")),
			new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")), emptyAfterOpts,
			badAltBlk, wrongTypeAltBlk, emptyAltBlk,
			wrapAlt(g, ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS")),
			wrapAlt(g, ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"))),
			wrapAlt(g, ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.BLOCK, "BLOCK"))),
			wrapAlt(g, ast(ANTLRParser.ACTION, "{}")), wrapAlt(g, ast(ANTLRParser.SEMPRED, "{}?")),
			wrapAlt(g, ast(ANTLRParser.OPTIONAL, "?")), wrapAlt(g, ast(ANTLRParser.CLOSURE, "*")),
			wrapAlt(g, ast(ANTLRParser.POSITIVE_CLOSURE, "+")), wrapAlt(g, ast(ANTLRParser.NOT, "~")),
			wrapAlt(g, ast(ANTLRParser.RANGE, "..")), wrapAlt(g, ast(ANTLRParser.DOT, ".")),
			wrapAlt(g, ast(ANTLRParser.SET, "SET")), wrapAlt(g, ast(ANTLRParser.ID, "UNKNOWN")),
			wrapAlt(g, ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "M"), ast(ANTLRParser.INT, "1")))
		};
		for (GrammarAST root : badRoots) assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(root));

		AltAST nullElemAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		nullElemAlt.alt = g.getRule("s").alt[1];
		setField(nullElemAlt, "children", new ArrayList<Object>(Arrays.<Object>asList(realA.dupTree(), null)));
		BlockAST blkNullElem = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkNullElem.addChild(nullElemAlt);
		GrammarAST assignNullRhs = ast(ANTLRParser.ASSIGN, "=");
		setField(assignNullRhs, "children", new ArrayList<Object>(Arrays.<Object>asList(ast(ANTLRParser.ID, "x"), null)));
		GrammarAST notNullAtom = ast(ANTLRParser.NOT, "~");
		setField(notNullAtom, "children", new ArrayList<Object>(Collections.<Object>singletonList(null)));
		GrammarAST dotNullTarget = ast(ANTLRParser.DOT, ".");
		setField(dotNullTarget, "children", new ArrayList<Object>(Arrays.<Object>asList(ast(ANTLRParser.ID, "M"), null)));
		for (GrammarAST badNull : new GrammarAST[]{
			blkNullElem, wrapAlt(g, assignNullRhs), wrapAlt(g, notNullAtom), wrapAlt(g, dotNullTarget)
		}) {
			assertThrowsUnsupportedAst(() -> tr.walkRuleBlock(badNull));
		}

		BlockAST optThenAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		optThenAlt.addChild(ast(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST validAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		validAlt.alt = g.getRule("s").alt[1];
		validAlt.addChild(realA.dupTree());
		optThenAlt.addChild(validAlt);
		assertEquals(1, tr.walkRuleBlock(optThenAlt).size());

		assertNotNull(tr.walkRuleBlock(wrapAlt(g, ast(ANTLRParser.RANGE, "..",
			ast(ANTLRParser.STRING_LITERAL, "'a'"), ast(ANTLRParser.STRING_LITERAL, "'z'")))));
		assertNotNull(tr.walkRuleBlock(wrapAlt(g, ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "M"), realA.dupTree()))));

		GrammarAST tokArg = realA.dupNode();
		tokArg.addChild(ast(ANTLRParser.ARG_ACTION, "1"));
		tokArg.addChild(ast(ANTLRParser.ELEMENT_OPTIONS, "OPTS"));
		assertNotNull(tr.walkRuleBlock(wrapAlt(g, tokArg)));

		GrammarAST tokNoArg = realA.dupNode();
		tokNoArg.addChild(ast(ANTLRParser.ELEMENT_OPTIONS, "OPTS"));
		tokNoArg.addChild(ast(ANTLRParser.ID, "extra"));
		assertNotNull(tr.walkRuleBlock(wrapAlt(g, tokNoArg)));

		BlockAST innerBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST innerAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		innerAlt.addChild(realA.dupTree());
		innerBlk.addChild(innerAlt);
		assertNotNull(tr.walkRuleBlock(wrapAlt(g, ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "lbl"), innerBlk))));
	}

	private static String emitChoice(Parser parser, SrcOp op) throws IOException {
		return emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, op, "Token"));
	}

	private static BlockAST wrapAlt(Grammar g, GrammarAST elem) {
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.alt = g.getRule("s").alt[1];
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}
}
