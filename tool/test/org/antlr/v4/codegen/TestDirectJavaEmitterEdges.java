/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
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
 * Targeted unit tests for writer formatting primitives, emitter fallback/error
 * short-circuits, split-parser atomic rollback, {@link St4JavaFragmentBridge}
 * overrides, {@link SplitParserCodeGenSupport}, and
 * {@link DirectSourceGenTriggers}. Struct/rule/choice/metadata/lexer edge tests
 * live in {@link TestDirectJavaEmitterChoiceAndRuleEdges}.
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

		// Also cover StringBuilder-backed DirectJavaWriter anchor padding (b != null branch)
		StringBuilder sbDirect = new StringBuilder();
		DirectJavaWriter wSb = new DirectJavaWriter(sbDirect, 10);
		wSb.s("abcde").anchor().push("\t").nl().s("x").unanchor().pop().nl();
		assertEquals("abcde\n\t    x\n", sbDirect.toString().replace("\r\n", "\n"));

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
			// Unknown language -> target == null branch in isEligible
			Tool quietT = memoryTool(null, new ArrayList<ANTLRMessage>());
			Grammar unkG = parseAndProcess(quietT, "grammar UnkLang; s : A ; A : 'a' ;");
			assertFalse(DirectJavaCodeEmitter.isEligible(new CodeGenerator(quietT, unkG, "NoSuchLang")));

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

			// Cover errorCount short-circuits during buildListener/BaseListener/Visitor/BaseVisitor & writeRendered(empty)
			for (final int failStage : new int[]{1, 2, 3, 4}) {
				Map<String, String> out = new LinkedHashMap<String, String>();
				List<ANTLRMessage> stageErrs = new ArrayList<ANTLRMessage>();
				Tool stTool = memoryTool(out, stageErrs);
				stTool.gen_listener = true;
				stTool.gen_visitor = true;
				Grammar stG = parseAndProcess(stTool, "grammar StageG; s : A ; A : 'a' ;");
				CodeGenerator stGen = new CodeGenerator(stG);
				ParserFactory stPf = new ParserFactory(stGen);
				OutputModelController stCtrl = new OutputModelController(stPf) {
					@Override public OutputModelObject buildListenerOutputModel(boolean header) {
						OutputModelObject m = super.buildListenerOutputModel(header);
						if (failStage == 1) stTool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "stage1");
						return m;
					}
					@Override public OutputModelObject buildBaseListenerOutputModel(boolean header) {
						OutputModelObject m = super.buildBaseListenerOutputModel(header);
						if (failStage == 2) stTool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "stage2");
						return m;
					}
					@Override public OutputModelObject buildVisitorOutputModel(boolean header) {
						OutputModelObject m = super.buildVisitorOutputModel(header);
						if (failStage == 3) stTool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "stage3");
						return m;
					}
					@Override public OutputModelObject buildBaseVisitorOutputModel(boolean header) {
						OutputModelObject m = super.buildBaseVisitorOutputModel(header);
						if (failStage == 4) stTool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "stage4");
						return m;
					}
				};
				stPf.setController(stCtrl);
				assertTrue(DirectJavaCodeEmitter.tryProcess(stGen, stTool.errMgr.getNumErrors(), stCtrl));
				assertEquals("stage " + failStage, 1, stageErrs.size());
			}
			// Also cover listener write IOException short-circuiting baseListener & visitor IOException short-circuiting baseVisitor
			for (final String failKey : new String[]{"Listener.java", "Visitor.java"}) {
				List<ANTLRMessage> ioErrs = new ArrayList<ANTLRMessage>();
				Tool ioTool = new Tool() {
					@Override public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
						if (fileName.endsWith(failKey)) throw new IOException("fail " + failKey);
						return new StringWriter();
					}
				};
				installQuietListener(ioTool, ioErrs, null);
				ioTool.gen_listener = true;
				ioTool.gen_visitor = true;
				Grammar ioG = parseAndProcess(ioTool, "grammar IoShort; s : A ; A : 'a' ;");
				assertTrue(DirectJavaCodeEmitter.tryProcess(new CodeGenerator(ioG), ioTool.errMgr.getNumErrors()));
				assertEquals(1, ioErrs.size());
			}
			// Cover writeRendered empty buffer short-circuit
			Map<String, String> emptyWritten = new LinkedHashMap<String, String>();
			Tool emptyTool = memoryTool(emptyWritten, new ArrayList<ANTLRMessage>());
			Grammar emptyG = parseAndProcess(emptyTool, "grammar EmptyBuf; s : A ; A : 'a' ;");
			invokeStatic(DirectJavaCodeEmitter.class, "writeRendered",
				new Class<?>[]{CodeGenerator.class, String.class, StringBuilder.class, char[].class},
				new CodeGenerator(emptyG), "Empty.java", new StringBuilder(), new char[64]);
			assertEquals("", emptyWritten.get("Empty.java"));
		});
	}

	@Test
	public void testSplitParserAtomicRollbackAndStaticDfaSupport() throws Throwable {
		withSt4DebugFlags(false, false, () -> {
			Map<String, String> written = new LinkedHashMap<String, String>();
			List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
			Tool memTool = memoryTool(written, errors);
			memTool.gen_split_parser = true;
			Grammar g = parseAndProcess(memTool, "grammar AtomicSplit; s : A ; A : 'a' ;");
			CodeGenerator gen = new CodeGenerator(g);

			OutputModelController ctrl = createController(gen, true);
			ParserFile model = (ParserFile) ctrl.buildParserOutputModel(SourceType.SOURCE_LEAN);
			RuleFunction sRf = model.parser.funcs.get(0);
			sRf.code.add(new Sync(ctrl.delegate, g.getRule("s").ast, IntervalSet.of(1), 1, "s"));

			assertFalse(DirectJavaCodeEmitter.renderSplitParserAndWrite(gen, memTool.errMgr.getNumErrors(), 220, model));
			assertTrue("Must not open or write any split-parser output on fallback: " + written.keySet(), written.isEmpty());
			assertTrue(errors.isEmpty());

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

			// SplitParserCodeGenSupport: SOURCE_DFA with -static-parser-dfa + null/lexer/tool==null guards
			Tool sdfaTool = memoryTool(new LinkedHashMap<String, String>(), new ArrayList<ANTLRMessage>());
			sdfaTool.gen_split_parser = true;
			sdfaTool.gen_static_parser_dfa = true;
			Grammar sdfaG = parseAndProcess(sdfaTool, "grammar SplitStaticDfa; s : A B | A C ; A:'a'; B:'b'; C:'c';");
			OutputModelController sdfaCtrl = createController(new CodeGenerator(sdfaG), false);
			ParserFile dfaPf = (ParserFile) SplitParserCodeGenSupport.buildParserOutputModel(sdfaCtrl, SourceType.SOURCE_DFA);
			assertNotNull(dfaPf.parser.staticDfaSegments);
			assertFalse(dfaPf.parser.staticDfaSegments.isEmpty());

			assertFalse(SplitParserCodeGenSupport.isSplitParser((OutputModelFactory) null));
			Grammar lexG = buildGrammar("lexer grammar SplitLex; A : 'a' ;", false, false, false);
			assertFalse(SplitParserCodeGenSupport.isSplitParser(new LexerFactory(new CodeGenerator(lexG))));
			OutputModelFactory nullToolFac = new ParserFactory(new CodeGenerator(null, sdfaG, "Java"));
			Tool savedTool = sdfaG.tool;
			try {
				setField(sdfaG, "tool", null);
				assertFalse(SplitParserCodeGenSupport.isSplitParser(nullToolFac));
			}
			finally {
				setField(sdfaG, "tool", savedTool);
			}
			assertFalse(SplitParserCodeGenSupport.isSplitParser(new ParserFactory(new CodeGenerator(sdfaG)) {
				@Override public Target getTarget() { return null; }
			}));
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

		assertEquals(RuleFunction.EntryKind.COMPACT_SINGLE_ALT_ENTRY, parser.funcs.get(0).entryKind);
		assertFalse(parser.funcs.get(0).resolveEntryKind().isDeferred());
		assertEquals(RuleFunction.EntryKind.DIRECT_ALT_LABEL, parser.funcs.get(1).entryKind);
		assertEquals(RuleFunction.EntryKind.DEFERRED_LL1_BLOCK, parser.funcs.get(2).entryKind);
		assertTrue(parser.funcs.get(2).resolveEntryKind().isDeferred());
		assertEquals(RuleFunction.EntryKind.DEFERRED_ALT_BLOCK, parser.funcs.get(3).entryKind);
		assertTrue(parser.funcs.get(3).resolveEntryKind().isDeferred());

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

		STGroup base = gen.getTarget().getTemplates();
		STGroup custom = new STGroupString("MatchToken(m) ::= \"/*CUSTOM_MATCH:<m.name>*/\"\n");
		custom.importTemplates(base);
		String renderedCustom = new OutputModelWalker(g.tool, custom).walk(pf, false).render();
		assertTrue(renderedCustom.contains("/*CUSTOM_MATCH:A*/") && renderedCustom.contains("/*CUSTOM_MATCH:B*/"));
		STGroup standaloneGroup = new STGroupString("UnknownModel(o, _java) ::= \"OK:<_java>\"\n");
		assertEquals("OK:", new OutputModelWalker(g.tool, standaloneGroup).walk(new UnknownModel(), false).render());

		OutputModelWalker walker = new OutputModelWalker(g.tool, base);

		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		CodeBlockForAlt starAlt = new CodeBlockForAlt(factory);
		starAlt.addOp(new CaptureNextToken(factory, "bodyTok"));
		StarBlock sb = new StarBlock(factory, starAst, Collections.singletonList(starAlt));
		Action multiLineAct = new Action(factory, (ActionAST) null);
		multiLineAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "m1();\nm2();"));
		sb.iteration = Arrays.<SrcOp>asList(new CaptureNextToken(factory, "it1"), multiLineAct);
		String sbSt4 = walker.walk(sb, false).render().replace("\r\n", "\n");
		assertEquals(emitDirect(w -> DirectJavaOpEmitter.emitSrcOp(w, parser, sb, "Token")), sbSt4);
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
	public void testDirectSourceGenTriggersValidMalformedAndNullChildGuards() throws Throwable {
		Grammar g = buildGrammar("grammar TrigG; s : A ; starR : (A)* A B ; plusR : (A)+ A B ; A : 'a' ; B : 'b' ;",
			false, false, false);
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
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
			ast(ANTLRParser.BLOCK, "notBlockAst"),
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

		// Exercise walkRuleBlock on top-level StarBlock & PlusBlock for hasLookaheadBlock branches
		for (String rName : new String[]{"starR", "plusR"}) {
			Rule rRule = g.getRule(rName);
			ctrl.currentRule.push(new RuleFunction(pf, rRule));
			try {
				DirectSourceGenTriggers trLoop = new DirectSourceGenTriggers(ctrl);
				GrammarAST loopBlk = (GrammarAST) rRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
				assertNotNull(trLoop.walkRuleBlock(loopBlk));
				assertTrue(trLoop.hasLookaheadBlock);
			}
			finally {
				ctrl.currentRule.pop();
			}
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

	private static BlockAST wrapAlt(Grammar g, GrammarAST elem) {
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.alt = g.getRule("s").alt[1];
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}
}
