/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodegenTestSupport.MinimalTarget;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.tool.*;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Core codegen unit tests for {@link CodeGenerator}, {@link CodeGenPipeline},
 * {@link Target}, {@link JavaTarget}, {@link SplitParserCodeGenSupport},
 * {@link OutputModelController}, {@link ActionTranslator},
 * {@link ParserFactory}, {@link DefaultOutputModelFactory},
 * {@link OutputModelWalker}, {@link UseDefAnalyzer}, and AST node helpers.
 */
public class TestCodegenCorePipelineAndTargets {

	@org.junit.Rule public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testCodeGeneratorProvidersSourceTypesIoErrorsAndPipelinePaths() throws Throwable {
		// 1. Static TargetProvider SPI lookup, null/duplicate provider, cleared WeakReference rediscovery
		assertNotNull(invokeStatic(CodeGenerator.class, "getTargetProviders", new Class<?>[]{ClassLoader.class}, new Object[]{null}));
		Map<String, WeakReference<Class<? extends TargetProvider>>> pmap =
			new LinkedHashMap<String, WeakReference<Class<? extends TargetProvider>>>();
		Class<?>[] regArgs = {Map.class, TargetProvider.class};
		invokeStatic(CodeGenerator.class, "registerProvider", regArgs, pmap, null);
		assertTrue(pmap.isEmpty());
		invokeStatic(CodeGenerator.class, "registerProvider", regArgs, pmap, new DummyProviderA());
		invokeStatic(CodeGenerator.class, "registerProvider", regArgs, pmap, new DummyProviderB());
		assertSame(DummyProviderA.class, pmap.get("DummyLang").get());

		@SuppressWarnings("unchecked")
		Map<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>> cache =
			(Map<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>>)
				getField(new CodeGenerator(buildGrammar("grammar SpiG; s : 'a' ;")), "TARGET_PROVIDER_CACHE");
		ClassLoader isolatedCl = new ClassLoader(CodeGenerator.class.getClassLoader()) { };
		Map<String, WeakReference<Class<? extends TargetProvider>>> cleared =
			new LinkedHashMap<String, WeakReference<Class<? extends TargetProvider>>>();
		cleared.put("Java", new WeakReference<Class<? extends TargetProvider>>(null));
		cleared.put("GoneLang", new WeakReference<Class<? extends TargetProvider>>(null));
		ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
		try {
			synchronized (cache) { cache.put(isolatedCl, cleared); }
			Thread.currentThread().setContextClassLoader(isolatedCl);
			assertNotNull(invokeStatic(CodeGenerator.class, "resolveTargetProviderClass", new Class<?>[]{String.class}, "Java"));
			synchronized (cache) { cache.put(isolatedCl, cleared); }
			assertNull(invokeStatic(CodeGenerator.class, "resolveTargetProviderClass", new Class<?>[]{String.class}, "GoneLang"));
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevTccl);
			synchronized (cache) { cache.remove(isolatedCl); }
		}

		// 2. SourceType generation, null language, null target, non-split target
		Grammar g = buildGrammar("grammar CgCov; s : A ; A : 'a' ;", false, false, false);
		List<ANTLRMessage> hdrErrs = new ArrayList<ANTLRMessage>();
		installQuietListener(g.tool, hdrErrs, null);
		CodeGenerator defGen = new CodeGenerator(g.tool, g, null);
		assertEquals(CodeGenerator.DEFAULT_LANGUAGE, defGen.language);
		defGen.generateParser(SourceType.HEADER);
		assertFalse(hdrErrs.isEmpty());
		assertNotNull(defGen.generateParser((SourceType) null));
		assertNotNull(defGen.generateParser(SourceType.SOURCE));

		final CodeGenerator noSplitGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return new MinimalTarget(this, "NoSplit"); }
		};
		assertThrows(UnsupportedOperationException.class, () -> noSplitGen.generateParser(SourceType.SOURCE_LEAN));
		final CodeGenerator nullTargetGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return null; }
		};
		assertNull(nullTargetGen.getTemplates());
		assertThrows(UnsupportedOperationException.class, () -> nullTargetGen.generateParser(false));
		assertThrows(UnsupportedOperationException.class, () -> nullTargetGen.generateParser(SourceType.SOURCE_DFA));

		// 3. IO errors on vocab/recognizer/write + null vocabFileName + null target write
		final List<ANTLRMessage> ioErrs = new ArrayList<ANTLRMessage>();
		Tool ioFailTool = new Tool() {
			@Override public Writer getOutputFileWriter(Grammar grammar, String fileName) throws IOException {
				throw new IOException("denied: " + fileName);
			}
		};
		installQuietListener(ioFailTool, ioErrs, null);
		Grammar fg = parseAndProcess(ioFailTool, "grammar IoFail; s : 'k' ;");
		CodeGenerator ioGen = new CodeGenerator(fg);
		ioGen.lineWidth = 80;
		ioGen.writeVocabFile();
		ioGen.writeRecognizer(ioGen.generateParser(false), false);
		ioGen.write(new ST("hello"), "out.java");
		assertEquals(3, ioErrs.size());

		CodeGenerator noBaseGen = new CodeGenerator(fg) {
			@Override public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean wantsBaseListener() { return false; }
					@Override public boolean wantsBaseVisitor() { return false; }
				};
			}
		};
		assertEquals("IoFailParser.java", noBaseGen.getRecognizerFileName(SourceType.HEADER));
		assertEquals("IoFailParserDFA.java", noBaseGen.getRecognizerFileName(SourceType.SOURCE_DFA));

		final Map<String, String> written = new LinkedHashMap<String, String>();
		Tool memTool = memoryTool(written, null);
		Grammar mg = parseAndProcess(memTool, "grammar MemCg; s : A ; A : 'a' ;");
		CodeGenerator memGen = new CodeGenerator(mg) {
			@Override public String getVocabFileName() { return null; }
		};
		memGen.writeRecognizer(new ST("hdr"), true);
		assertTrue(written.containsKey("MemCgParser.java"));
		int beforeVocab = written.size();
		memGen.writeVocabFile();
		assertEquals(beforeVocab, written.size());
		new CodeGenerator(mg) {
			@Override public Target getTarget() { return null; }
		}.write(new ST("body"), "NullT.java");
		assertTrue(written.containsKey("NullT.java"));

		// 4. CodeGenPipeline ST4 branches: no listener/visitor, both listener/visitor, header write, error short-circuit
		withSt4DebugFlags(true, false, () -> {
			written.clear();
			Tool tNoLV = memoryTool(written, null);
			tNoLV.gen_listener = false;
			tNoLV.gen_visitor = false;
			new CodeGenPipeline(parseAndProcess(tNoLV, "grammar PipeNoLV; s : A ; A : 'a' ;")).process();
			assertTrue(written.containsKey("PipeNoLVParser.java") && !written.containsKey("PipeNoLVListener.java"));

			written.clear();
			Tool tLV = memoryTool(written, null);
			tLV.gen_listener = true;
			tLV.gen_visitor = true;
			Grammar gLV = parseAndProcess(tLV, "grammar PipeLV; s : A ; A : 'a' ;");
			new CodeGenPipeline(gLV).process();
			assertTrue(written.containsKey("PipeLVParser.java") && written.containsKey("PipeLVListener.java")
				&& written.containsKey("PipeLVBaseListener.java") && written.containsKey("PipeLVVisitor.java")
				&& written.containsKey("PipeLVBaseVisitor.java"));

			written.clear();
			SplitParserCodeGenSupport.generateAndWriteSplitParser(new CodeGenPipeline(gLV), new CodeGenerator(gLV), -1);
			assertTrue(written.isEmpty());

			CodeGenerator hdrGen = new CodeGenerator(gLV) {
				@Override public Target getTarget() {
					return new JavaTarget(this) {
						@Override public boolean needsHeader() { return true; }
						@Override public boolean wantsBaseListener() { return false; }
						@Override public boolean wantsBaseVisitor() { return false; }
					};
				}
			};
			new CodeGenPipeline(gLV).writeRecognizer(new ST("ok"), hdrGen, true);
			assertTrue(written.containsKey("PipeLVParser.java"));

			written.clear();
			final List<ANTLRMessage> failErrs = new ArrayList<ANTLRMessage>();
			Tool tFail = new Tool() {
				@Override public Writer getOutputFileWriter(Grammar g2, String fn) throws IOException {
					if (fn.endsWith("Parser.java")) throw new IOException("fail " + fn);
					written.put(fn, "");
					return new StringWriter();
				}
			};
			installQuietListener(tFail, failErrs, null);
			tFail.gen_listener = true;
			tFail.gen_visitor = true;
			new CodeGenPipeline(parseAndProcess(tFail, "grammar PipeFail; s : A ; A : 'a' ;")).process();
			assertTrue(!failErrs.isEmpty() && written.isEmpty());
		});
	}

	@Test
	public void testJavaTargetBaseTargetEscapesFullBmpAndAccessLevelBranches() throws Throwable {
		Grammar g = buildGrammar("grammar JtCov; options { accessLevel = public; } s : A ; A : 'a' ;", false, false, false);
		final CodeGenerator gen = new CodeGenerator(g);
		final JavaTarget jt = (JavaTarget) gen.getTarget();

		assertEquals("Java", jt.getLanguage());
		assertSame(gen, jt.getCodeGenerator());
		assertNotNull(jt.getRuleFunctionContextStructName(g.getRule("s")));
		assertNotNull(jt.getAltLabelContextStructName("X"));
		assertNotNull(jt.getImplicitTokenLabel("t"));
		assertNotNull(jt.getImplicitSetLabel("s"));
		assertNotNull(jt.getTargetStringLiteralFromString("bar\n"));
		assertTrue(jt.supportsOverloadedMethods());

		// Full BMP parity for JavaTarget.encodeIntAsCharEscape + out-of-range guards
		String[] defaultEsc = new String[255];
		defaultEsc['\n'] = "\\n";
		defaultEsc['\r'] = "\\r";
		defaultEsc['\t'] = "\\t";
		defaultEsc['\b'] = "\\b";
		defaultEsc['\f'] = "\\f";
		defaultEsc['\\'] = "\\\\";
		defaultEsc['\''] = "\\'";
		defaultEsc['"'] = "\\\"";
		for (int v = 0; v <= 0xFFFF; v++) {
			String expected;
			if (v < defaultEsc.length && defaultEsc[v] != null) expected = defaultEsc[v];
			else if (v >= 0x20 && v < 127 && (!Character.isDigit(v) || v == '8' || v == '9')) expected = String.valueOf((char) v);
			else if (v <= 127) expected = "\\" + Integer.toOctalString(v);
			else expected = "\\u" + Integer.toHexString(v | 0x10000).substring(1, 5);
			assertEquals("Code unit " + v, expected, jt.encodeIntAsCharEscape(v));
		}
		assertThrows(IllegalArgumentException.class, () -> jt.encodeIntAsCharEscape(-1));
		assertThrows(IllegalArgumentException.class, () -> jt.encodeIntAsCharEscape(0x10000));

		// getSplitTemplates warm cache + non-split subclass + verbose mode
		withSt4DebugFlags(false, false, () -> {
			assertSame(jt.getSplitTemplates(), jt.getSplitTemplates());
			JavaTarget nonSplit = new JavaTarget(gen) {
				@Override public boolean supportsSplitParser() { return false; }
			};
			assertSame(nonSplit.getTemplates(), nonSplit.getSplitTemplates());
			PrintStream prevOut = System.out;
			System.setOut(new PrintStream(new ByteArrayOutputStream()));
			try {
				withSt4DebugFlags(false, true, () -> assertNotNull(jt.getSplitTemplates()));
			}
			finally { System.setOut(prevOut); }
		});

		// Unicode literal escapes & appendJavaStringCodePoint bounds
		String[][] litCases = {
			{"'\\u{12'", "\"\\\\u{12\""}, {"'\\u{110000}'", "\"\\\\u{110000}\""},
			{"'\r\n\"\\'", "\"\\r\\n\\\"\\\\\""}, {"'\\u0041'", "\"A\""}, {"'\\u00'", "\"\\\\u00\""},
			{"'\\uZZZZ'", "\"\\\\uZZZZ\""}, {"'\\u00aB'", "\"\\u00AB\""}, {"'\\u{123456789}'", "\"\\\\u{123456789}\""},
			{"'\\u{41}'", "\"A\""}, {"'\\u{}'", "\"\\\\u{}\""}, {"'\\u000/'", "\"\\\\u000/\""},
			{"'\\u000G'", "\"\\\\u000G\""}, {"'\\u000{'", "\"\\\\u000{\""}
		};
		for (String[] c : litCases) {
			assertEquals(c[1], jt.getTargetStringLiteralFromANTLRStringLiteral(gen, c[0], true));
		}
		for (final int badCp : new int[]{-1, Character.MAX_CODE_POINT + 1}) {
			InvocationTargetException ite = assertThrows(InvocationTargetException.class,
				() -> invoke(jt, "appendJavaStringCodePoint", new Class<?>[]{int.class, StringBuilder.class}, badCp, new StringBuilder()));
			assertTrue(ite.getCause() instanceof IllegalArgumentException);
		}

		// normalizeAccessLevel error paths: null g, null g.tool, null g.ast, cmdLineOptions, grammar option + dedup
		List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		installQuietListener(g.tool, errs, null);
		assertEquals("public ", jt.normalizeAccessLevel(null, "invalid-level"));
		assertEquals("public ", new JavaTarget(gen).normalizeAccessLevel(new Grammar(null, g.ast), "bogus"));
		GrammarRootAST origAst = g.ast;
		try {
			g.ast = null;
			assertEquals("public ", jt.normalizeAccessLevel(g, "bogus"));
			assertEquals(1, errs.size());
			assertEquals("public ", jt.normalizeAccessLevel(g, "protected")); // deduplicated on same JavaTarget
			assertEquals(1, errs.size());
		}
		finally { g.ast = origAst; }

		Map<String, String> origCmd = g.ast.cmdLineOptions;
		try {
			g.ast.cmdLineOptions = Collections.singletonMap("accessLevel", "bogus");
			assertEquals("public ", new JavaTarget(gen).normalizeAccessLevel(g, "bogus"));
			assertEquals(2, errs.size());
		}
		finally { g.ast.cmdLineOptions = origCmd; }
		assertEquals("public ", new JavaTarget(gen).normalizeAccessLevel(g, "bogus"));
		assertEquals(3, errs.size());

		// Base Target defaults & Lexer RuleFunction context struct name
		Grammar lg = buildGrammar("lexer grammar JtLex; A : 'a' ;", false, false, false);
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory pf = (ParserFactory) createController(gen, false).delegate;
		RuleFunction lrf = new RuleFunction(pf, g.getRule("s"));
		lrf.rule = lg.getRule("A");
		assertEquals("RuleContext", lgen.getTarget().getRuleFunctionContextStructName(lrf));
		Target baseLexT = new MinimalJavaNamedTarget(lgen);
		assertEquals("RuleContext", baseLexT.getRuleFunctionContextStructName(lg.getRule("A")));
		assertEquals("RuleContext", baseLexT.getRuleFunctionContextStructName(lrf));
		Target baseParT = new MinimalJavaNamedTarget(gen);
		assertEquals("s", baseParT.getImplicitRuleLabel("s"));
		assertEquals("A", baseParT.getImplicitTokenLabel("A"));
		assertEquals("A", baseParT.getElementListName("A"));
		assertEquals("s", baseParT.getElementName("s"));
		assertEquals("unknownSym", baseParT.getElementName("unknownSym"));
		assertEquals("_wild", baseParT.getElementName("."));
		assertFalse(baseParT.supportsSplitParser());
	}

	@Test
	public void testSplitSupportAndOutputModelControllerEdges() throws Exception {
		Grammar g = buildGrammar("grammar SpCov; s : A | B ; A : 'a' ; B : 'b' ;", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = createController(gen, false);
		ParserFactory factory = (ParserFactory) ctrl.delegate;

		// 1. SplitParserCodeGenSupport guards
		assertFalse(SplitParserCodeGenSupport.isSplitParser((Target) null, g));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(gen.getTarget(), null));
		assertFalse(SplitParserCodeGenSupport.isSplitParser((OutputModelFactory) null));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(new ParserFactory(gen)));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(gen.getTarget(), new Grammar(null, g.ast)));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(new MinimalJavaNamedTarget(gen), g));
		Grammar lexG = buildGrammar("lexer grammar SpLex; A : 'a' ;", false, false, false);
		assertFalse(SplitParserCodeGenSupport.isSplitParser(new ParserFactory(new CodeGenerator(lexG))));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(new CodeGenerator(lexG).getTarget(), lexG));
		assertNull(SplitParserCodeGenSupport.qualifyContextType(factory, null));
		assertEquals("RuleContext", SplitParserCodeGenSupport.qualifyContextType(factory, "RuleContext"));
		assertEquals("SpCovParser", SplitParserCodeGenSupport.getContextClassName(null, g));
		assertEquals("", SplitParserCodeGenSupport.getRuleIndexPrefix(factory));

		Target dotless = new JavaTarget(gen) {
			@Override public String getRecognizerFileName(boolean header) { return "NoExt"; }
		};
		assertEquals("NoExtDFA", SplitParserCodeGenSupport.getFileName(dotless, g, SourceType.SOURCE_DFA));
		assertEquals("NoExt", SplitParserCodeGenSupport.getFileName(dotless, g, null));

		assertNotNull(ctrl.buildParserOutputModel(SourceType.HEADER));
		assertNotNull(ctrl.buildParserOutputModel((SourceType) null));
		assertNotNull(ctrl.buildParserOutputModel(SourceType.SOURCE_LEAN));
		assertNotNull(SplitParserCodeGenSupport.buildParserOutputModel(ctrl, SourceType.SOURCE));

		final boolean[] extHit = new boolean[2];
		ctrl.addExtension(new CodeGeneratorExtension(factory) {
			@Override public Parser parser(Parser current) {
				extHit[0] = true;
				return current;
			}
			@Override public List<SrcOp> set(List<SrcOp> current) {
				extHit[1] = true;
				return current;
			}
		});
		final OutputModelObject ctxModel = ctrl.buildParserOutputModel(SourceType.SOURCE_CONTEXTS);
		assertTrue(ctxModel != null && extHit[0] && extHit[1]);

		final OutputModelController noSplitCtrl = createController(new CodeGenerator(g) {
			@Override public Target getTarget() { return new MinimalTarget(this, "NoSplit"); }
		}, false);
		assertThrows(UnsupportedOperationException.class, () -> SplitParserCodeGenSupport.buildParserOutputModel(noSplitCtrl, SourceType.SOURCE_DFA));
		final CodeGenerator nullTGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return null; }
		};
		ParserFactory ntPf = new ParserFactory(gen) {
			@Override public CodeGenerator getGenerator() { return nullTGen; }
		};
		final OutputModelController ntCtrl = new OutputModelController(ntPf);
		ntPf.setController(ntCtrl);
		assertThrows(UnsupportedOperationException.class, () -> SplitParserCodeGenSupport.buildParserOutputModel(ntCtrl, SourceType.SOURCE_DFA));
		assertThrows(UnsupportedOperationException.class, () -> SplitParserCodeGenSupport.walk(nullTGen, ctxModel, SourceType.SOURCE_CONTEXTS));
		assertNotNull(SplitParserCodeGenSupport.walk(gen, ctrl.buildParserOutputModel(false), SourceType.SOURCE));

		// 2. OutputModelController: DirectSourceGenTriggers fallback (failure + success), buildLexerRuleActions,
		//    deferredLeftRec edge cases, custom ST templates missing optional formal args
		Grammar gFbFail = buildGrammar("grammar FbFail; s : A ; A : 'a' ;", false, false, false);
		Rule fbFailRule = gFbFail.getRule("s");
		final OutputModelController fbFailCtrl = createController(new CodeGenerator(gFbFail), false);
		final RuleFunction fbFailRf = ((ParserFactory) fbFailCtrl.delegate).rule(fbFailRule);
		((AltAST) fbFailRule.ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0))
			.addChild(ast(ANTLRParser.ACTION, "{}"));
		fbFailCtrl.currentRule.push(fbFailRf);
		PrintStream prevErr = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		try {
			assertThrows(ClassCastException.class, () -> fbFailCtrl.buildNormalRuleFunction(fbFailRule, fbFailRf));
		}
		finally { System.setErr(prevErr); }
		assertNotNull(fbFailCtrl.walker);

		Grammar gFbOk = buildGrammar("grammar FbOk; s : A ; A : 'a' ;", false, false, false);
		Rule fbOkRule = gFbOk.getRule("s");
		GrammarAST origBlk = (GrammarAST) fbOkRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST plainBlk = ast(ANTLRParser.BLOCK, "BLOCK", ((GrammarAST) origBlk.getChild(0)).dupTree());
		fbOkRule.ast.setChild(origBlk.getChildIndex(), plainBlk);
		OutputModelController fbOkCtrl = createController(new CodeGenerator(gFbOk), false);
		RuleFunction fbOkRf = ((ParserFactory) fbOkCtrl.delegate).rule(fbOkRule);
		fbOkCtrl.currentRule.push(fbOkRf);
		fbOkCtrl.buildNormalRuleFunction(fbOkRule, fbOkRf);
		assertTrue(fbOkRf.code != null && !fbOkRf.code.isEmpty());

		Grammar lg = buildGrammar("lexer grammar LexAct; A : 'a' { int x = 1; } ;", false, false, false);
		OutputModelController lctrl = createController(new CodeGenerator(lg), false);
		ParserFactory lpf = (ParserFactory) lctrl.delegate;
		Lexer lxModel = new Lexer(lpf, lctrl.lexerFile("LexAct.java"));
		Rule ar = lg.getRule("A");
		ar.actions.add(new ActionAST(new CommonToken(ANTLRParser.ID, "ignored")));
		lctrl.buildLexerRuleActions(lxModel, ar);
		lctrl.buildLexerRuleActions(lxModel, ar);
		assertEquals(1, lxModel.actionFuncs.size());

		// Left-rec deferredLeftRec branches (all null labels, missing ctx key, mixed labeled/unlabeled, @init, custom STs)
		Grammar validLr = buildGrammar("grammar LrDef; e : e '+' e # Add | A B # P1 | A C # P2 ; A:'a'; B:'b'; C:'c';", false, false, false);
		LeftRecursiveRule lrRule = (LeftRecursiveRule) validLr.getRule("e");
		String origL0 = lrRule.recPrimaryAlts.get(0).altLabel, origL1 = lrRule.recPrimaryAlts.get(1).altLabel;
		try {
			lrRule.recPrimaryAlts.get(0).altLabel = null;
			lrRule.recPrimaryAlts.get(1).altLabel = null;
			assertFalse(((org.antlr.v4.codegen.model.LeftRecursiveRuleFunction)
				((ParserFile) createController(new CodeGenerator(validLr), false).buildParserOutputModel(false)).parser.funcs.get(0)).deferredLeftRec);
			lrRule.recPrimaryAlts.get(0).altLabel = "MissingCtx";
			assertFalse(((org.antlr.v4.codegen.model.LeftRecursiveRuleFunction)
				((ParserFile) createController(new CodeGenerator(validLr), false).buildParserOutputModel(false)).parser.funcs.get(0)).deferredLeftRec);
			lrRule.recPrimaryAlts.get(0).altLabel = origL0;
			lrRule.recPrimaryAlts.get(1).altLabel = null;
			assertTrue(((org.antlr.v4.codegen.model.LeftRecursiveRuleFunction)
				((ParserFile) createController(new CodeGenerator(validLr), false).buildParserOutputModel(false)).parser.funcs.get(0)).deferredLeftRec);
		}
		finally {
			lrRule.recPrimaryAlts.get(0).altLabel = origL0;
			lrRule.recPrimaryAlts.get(1).altLabel = origL1;
		}
		assertNotNull(new CodeGenerator(buildGrammar("grammar LrInit; e @init { int x = 0; } : e '+' e # Add | A # Atom ; A:'a';")).generateParser(false));

		// Custom ST templates missing isListLabel / useFusedRecAlt / fastRecStop / omitPrevCtx
		Grammar lrListG = buildGrammar("grammar LrLst; e : xs+=e '+' xs+=e | A ; A:'a';", false, false, false);
		List<ANTLRMessage> tplErrs = new ArrayList<ANTLRMessage>();
		installQuietListener(lrListG.tool, tplErrs, null);
		assertNotNull(customTplGen(lrListG,
			"recRuleAltStartAction(ruleName, ctxName, label) ::= \"_localctx = new <ctxName>(_parentctx, _parentState);\"\n").generateParser(false));
		assertFalse(tplErrs.isEmpty());

		String oldRendered = customTplGen(validLr,
			"recRuleDeferredAltInit(ctxName, decState, hasLabel) ::= \"/* old deferred */\"\n" +
			"recRuleSetStopToken() ::= \"_ctx.stop = _input.LT(-1);\"\n" +
			"recRuleSetPrevCtx() ::= \"_prevctx = _localctx;\"\n").generateParser(false).render();
		assertTrue(oldRendered.contains("/* old deferred */") && oldRendered.contains("_ctx.stop = _input.LT(-1);"));

		Grammar singleLblLr = buildGrammar("grammar SingleLblLr; e : lhs=e '+' rhs=e # Add | A # Atom ; A:'a';", false, false, false);
		assertNotNull(customTplGen(singleLblLr,
			"recRuleDeferredAltInit() ::= \"\"\n" +
			"recRuleSetStopToken(dummy) ::= \"_ctx.stop = _input.LT(-1);\"\n" +
			"recRuleSetPrevCtx(dummy) ::= \"_prevctx = _localctx;\"\n").generateParser(false).render());
	}

	@Test
	public void testActionTranslatorFactoryWalkerAndSemanticErrorChecks() throws Exception {
		Grammar g = buildGrammar("grammar SpCov; s : A | B ; A : 'a' ; B : 'b' ;", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = createController(gen, false);
		ParserFactory factory = (ParserFactory) ctrl.delegate;

		// 1. ActionTranslator, DefaultOutputModelFactory, ParserFactory, OutputModelWalker
		Grammar atG = buildGrammar(
			"grammar AtCov;\nstart[int a] returns [int r] locals [int loc] : x=ID sub[1] { $loc = $start.a + $a + $sub.val; $r = $loc; $x.text.length(); } ;\n" +
			"sub[int p] returns [int val] : ID { $val = $p + $start::a; $start::loc = 2; } ;\nID : [a-z]+ ;", false, false, false);
		atG.tool.log = true;
		CodeGenerator atGen = new CodeGenerator(atG);
		assertNotNull(atGen.generateParser(false));
		OutputModelController atCtrl = createController(atGen, false);
		ParserFactory atPf = (ParserFactory) atCtrl.delegate;
		RuleFunction startRf = atPf.rule(atG.getRule("start"));
		atCtrl.currentRule.push(startRf);
		ActionAST actAst = new ActionAST(new CommonToken(ANTLRParser.ACTION, "plain"));
		actAst.resolver = atG.getRule("start");
		assertEquals(1, ActionTranslator.translateAction(atPf, startRf, new CommonToken(ANTLRParser.ACTION, "plain"), actAst).size());
		assertEquals(0, ActionTranslator.translateActionChunk(atPf, startRf, "", actAst).size());
		assertEquals(0, ActionTranslator.translateActionChunk(atPf, startRf, null, actAst).size());
		assertTrue(ActionTranslator.translateAction(atPf, startRf, new CommonToken(ANTLRParser.ACTION, null), actAst).isEmpty());
		assertTrue(ActionTranslator.translateAction(atPf, startRf, new CommonToken(ANTLRParser.ACTION, ""), actAst).isEmpty());
		assertFalse(ActionTranslator.translateAction(atPf, startRf, new CommonToken(ANTLRParser.ACTION, "noOpen}"), actAst).isEmpty());
		assertFalse(ActionTranslator.translateAction(atPf, startRf, new CommonToken(ANTLRParser.ACTION, "{noClose"), actAst).isEmpty());

		List<ANTLRMessage> atErrs = new ArrayList<ANTLRMessage>();
		installQuietListener(atG.tool, atErrs, null);
		AttributeDict argD = new AttributeDict(AttributeDict.DictType.ARG), locD = new AttributeDict(AttributeDict.DictType.LOCAL),
			tokD = new AttributeDict(AttributeDict.DictType.TOKEN);
		final Attribute argA = new Attribute("p", "int p"), locA = new Attribute("l", "int l"), tokA = new Attribute("t", "Token t");
		argD.add(argA);
		locD.add(locA);
		tokD.add(tokA);
		ActionAST customNode = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{$myLbl; $start.p; $start.l; $t;}"));
		customNode.resolver = new AttributeResolver() {
			@Override public boolean resolvesToListLabel(String x, ActionAST n) { return false; }
			@Override public boolean resolvesToLabel(String x, ActionAST n) { return "myLbl".equals(x); }
			@Override public boolean resolvesToAttributeDict(String x, ActionAST n) { return false; }
			@Override public boolean resolvesToToken(String x, ActionAST n) { return false; }
			@Override public Attribute resolveToAttribute(String x, ActionAST n) { return "t".equals(x) ? tokA : null; }
			@Override public Attribute resolveToAttribute(String x, String y, ActionAST n) {
				return "p".equals(y) ? argA : ("l".equals(y) ? locA : null);
			}
		};
		List<ActionChunk> qChunks = ActionTranslator.translateAction(atPf, startRf, customNode.token, customNode);
		boolean foundArgRef = false;
		for (ActionChunk ch : qChunks) if (ch instanceof ArgRef) foundArgRef = true;
		assertTrue(foundArgRef);
		assertEquals(1, ActionTranslator.translateActionChunk(atPf, startRf, "$myLbl", customNode).size());

		ActionTranslator rawTr = new ActionTranslator(atPf, customNode);
		assertNull(rawTr.getTokenPropertyRef(new CommonToken(ANTLRParser.ID, "t"), new CommonToken(ANTLRParser.ID, "noSuch")));
		assertNull(rawTr.getRulePropertyRef(new CommonToken(ANTLRParser.ID, "noSuch")));
		assertNull(rawTr.getRulePropertyRef(new CommonToken(ANTLRParser.ID, "r"), new CommonToken(ANTLRParser.ID, "noSuch")));
		assertEquals(3, atErrs.size());

		// OutputModelWalker missing template + split template walk
		new OutputModelWalker(atG.tool, new STGroupString("known() ::= \"ok\"\n")).walk(new UnknownModelObject(atPf), false);
		assertTrue(atErrs.size() >= 4);
		assertNotNull(new OutputModelWalker(g.tool, gen.getTarget().getSplitTemplates())
			.walk(ctrl.buildParserOutputModel(SourceType.SOURCE_DFA), SourceType.SOURCE_DFA));

		// DefaultOutputModelFactory @after with null controller + ParserFactory multi-alt EBNF/choice
		Grammar afterG = buildGrammar("grammar AfterF; s @after { int a = 1; } : A ; A : 'a' ;", false, false, false);
		ParserFactory afterPf = new ParserFactory(new CodeGenerator(afterG)) {
			@Override public CodeBlock getCurrentBlock() { return null; }
			@Override public RuleFunction getCurrentRuleFunction() { return null; }
		};
		assertEquals(1, afterPf.rulePostamble(startRf, afterG.getRule("s")).size());

		Grammar pfG = buildGrammar(
			"grammar PfCov; s : (A B | C D)* (A B | C D)+ (A B | C D)? (A B | C D) EOF ; "
				+ "alt2 : A A | B B ; A:'a'; B:'b'; C:'c'; D:'d';",
			false, false, false);
		OutputModelController pfCtrl = createController(new CodeGenerator(pfG), false);
		ParserFactory pfFac = (ParserFactory) pfCtrl.delegate;
		assertNotNull(pfCtrl.buildParserOutputModel(false));
		pfCtrl.currentRule.push(pfFac.rule(pfG.getRule("s")));
		List<CodeBlockForAlt> twoAlts = Arrays.asList(new CodeBlockForAlt(pfFac), new CodeBlockForAlt(pfFac));
		assertNotNull(pfFac.getLL1EBNFBlock((GrammarAST) pfG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE), twoAlts));
		assertNotNull(pfFac.getLL1EBNFBlock((GrammarAST) pfG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE), twoAlts));
		BlockAST alt2Blk = (BlockAST) pfG.getRule("alt2").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		pfCtrl.currentRule.push(pfFac.rule(pfG.getRule("alt2")));
		assertNotNull(pfFac.getChoiceBlock(alt2Blk, twoAlts, null));
		assertNotNull(pfFac.getLL1ChoiceBlock(alt2Blk, twoAlts));

		// 2. UseDefAnalyzer, semantic checks, qualified imports, lexer actions/charsets, AST dupNode
		Grammar depG = buildGrammar("grammar DepG; a : b c ; b : d ; c : 'x' ; d : 'y' ;");
		assertNotNull(UseDefAnalyzer.getRuleDependencies(depG));
		assertNotNull(UseDefAnalyzer.getRuleDependencies(depG, depG.rules.values()));
		if (depG.implicitLexer != null) assertNotNull(UseDefAnalyzer.getRuleDependencies(depG.implicitLexer));
		assertTrue(buildGrammar("grammar LrChk; e : e '*' e | e '+' e | e '?' | '-' e | ID ; ID : [a-z]+ ;").getRule("e") instanceof LeftRecursiveRule);

		for (String bad : new String[]{
			"parser grammar P; fragment F : 'x' ;", "lexer grammar L; a : 'x' ;",
			"grammar T; a : b ; b : a ;", "grammar T; options { tokenVocab=Missing; } a : X ;",
			"grammar T; import Missing; a : 'x' ;", "grammar T; a : {$x}? 'x' ;"
		}) {
			List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
			Tool t = memoryTool(null, errs);
			parseAndProcess(t, bad);
			assertFalse("Expected grammar error for: " + bad, errs.isEmpty());
		}
		List<ANTLRMessage> dupTokErrs = new ArrayList<ANTLRMessage>();
		List<ANTLRMessage> dupTokWarns = new ArrayList<ANTLRMessage>();
		Tool dupTool = memoryTool(null, dupTokErrs);
		installQuietListener(dupTool, dupTokErrs, dupTokWarns);
		parseAndProcess(dupTool, "grammar T; tokens { A, A } a : A ;");
		assertFalse("Expected duplicate-token diagnostic", dupTokErrs.isEmpty() && dupTokWarns.isEmpty());

		// Qualified import + lexer commands/charsets/package extraction
		File impDir = tmp.newFolder("imp");
		writeUtf8(new File(impDir, "S.g4"), "parser grammar S; s : 's' ;");
		File mFile = writeUtf8(new File(impDir, "M.g4"), "grammar M; import S; a : s ;");
		Tool impTool = new Tool(new String[]{"-o", impDir.getAbsolutePath(), "-lib", impDir.getAbsolutePath(), mFile.getAbsolutePath()});
		impTool.processGrammarsOnCommandLine();
		assertEquals(0, impTool.getNumErrors());

		List<ANTLRMessage> lexCmdErrs = new ArrayList<ANTLRMessage>();
		Tool lexCmdTool = memoryTool(new LinkedHashMap<String, String>(), lexCmdErrs, "-package", "p");
		parseAndProcess(lexCmdTool,
			"lexer grammar L; tokens { FOO } @members { void m() {} }\n" +
			"A : 'a' -> channel(HIDDEN), mode(M), type(FOO) ; B : 'b' -> more ; C : 'c' -> skip, pushMode(M) ;\n" +
			"D : 'd' -> popMode ; R1 : [\\u0041-\\u005A] ; R2 : '/*' .*? '*/' ; R3 : ~[\\r\\n]* ; R4 : [\\-\\]] ;\n" +
			"mode M; E : 'e' -> type(FOO) ;");
		assertTrue(lexCmdErrs.isEmpty());

		// AST dupNode & options + CodeBlock/StructDecl helpers
		GrammarASTWithOptions optAst = new RuleRefAST(new CommonToken(1, "X"));
		optAst.setOption("k", ast(1, "1"));
		assertEquals("1", optAst.getOptionString("k"));
		assertNull(optAst.getOptionString("missing"));
		assertNotNull(new RuleRefAST(new CommonToken(1, "r")).dupNode());
		assertNotNull(new PredAST(new CommonToken(1, "{true}?")).dupNode());
		ActionAST aDup = new ActionAST(new CommonToken(1, "{;}"));
		assertNotNull(aDup.dupNode());
		aDup.setScope(null);

		CodeBlock cb = new CodeBlock(factory, 1, 1);
		cb.addLocalDecl(new Decl(factory, "x"));
		cb.addPreambleOp(new Action(factory, new StructDecl(factory, g.getRule("s")), "// pre"));
		assertEquals(1, cb.preamble.size());
	}

	@Test
	public void testOutputModelControllerDirectLeftRecDeferralAndSourceTypeEdges() throws Exception {
		// OutputModelController edge branches: SourceType == null / SOURCE / SOURCE_LEAN (L 183),
		// lexer with action + sempred (L 205, 208), left-recursive deferral rejection guards with non-LL(1) AltBlock
		// primary alts (locals/retvals/init/finally/catch/baseContext/rawCtxPred, L 489-503), and missing altLabelCtxs key (L 477-478!)
		Grammar gNullSrc = buildGrammar("grammar NullSrcType; s : 'a' ;", false, false, false);
		OutputModelController nullSrcCtrl = createController(new CodeGenerator(gNullSrc), false);
		assertNotNull(nullSrcCtrl.buildParserOutputModel((SourceType) null));
		assertNotNull(nullSrcCtrl.buildParserOutputModel(SourceType.SOURCE));
		assertNotNull(nullSrcCtrl.buildParserOutputModel(SourceType.SOURCE_LEAN));

		Grammar gLexActPred = buildGrammar(
			"lexer grammar LexActPred; A : 'a' { int x = 1; } ; B : {true}? 'b' ;", true, false, false);
		OutputModelController lexActCtrl = createController(new CodeGenerator(gLexActPred), true);
		LexerFile lexActFile = (LexerFile) lexActCtrl.buildLexerOutputModel(false);
		assertFalse(lexActFile.lexer.actionFuncs.isEmpty());
		assertFalse(lexActFile.lexer.sempredFuncs.isEmpty());

		Grammar gLrGuards = buildGrammar(
			"grammar LrDefGuards;\n" +
			"start : eLoc eRet eInit eFin eCatch eBase EOF ;\n" +
			"eLoc locals [int y] : eLoc '+' eLoc #AddL | A B #LitL | A C #LitL2 ;\n" +
			"eRet returns [int z] : eRet '+' eRet #AddR | A B #LitR | A C #LitR2 ;\n" +
			"eInit @init { int a = 1; } : eInit '+' eInit #AddI | A B #LitI | A C #LitI2 ;\n" +
			"eFin : eFin '+' eFin #AddF | A B #LitF | A C #LitF2 ; finally { int b = 2; }\n" +
			"eCatch : eCatch '+' eCatch #AddC | A B #LitC | A C #LitC2 ; catch [RuntimeException ex] { }\n" +
			"eBase options { baseContext = eFin; } : eBase '+' eBase #AddB | A B #LitB1 | A C #LitB2 ;\n" +
			"A:'a'; B:'b'; C:'c';\n",
			false, false, false);
		OutputModelController lrCtrl = createController(new CodeGenerator(gLrGuards), false);
		lrCtrl.directJavaMode = true;
		ParserFile lrFile = (ParserFile) lrCtrl.buildParserOutputModel(false);
		assertNotNull(lrFile);

		// Raw _ctx predicate disables direct left-rec deferral (L 489); use quiet listener to suppress expected warning(207)
		Tool rawPredTool = new Tool();
		rawPredTool.removeListeners();
		rawPredTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar gLrRawPred = rawPredTool.createGrammar(rawPredTool.parseGrammarFromString(
			"grammar LrRawPred;\n" +
			"start : e p EOF ;\n" +
			"e : e '+' e #Add | A B #LitA | A C #LitB ;\n" +
			"p : {_ctx != null}? A | B ;\n" +
			"A:'a'; B:'b'; C:'c';\n"));
		gLrRawPred.fileName = "LrRawPred.g4";
		rawPredTool.process(gLrRawPred, false);
		OutputModelController rawPredCtrl = createController(new CodeGenerator(gLrRawPred), false);
		rawPredCtrl.directJavaMode = true;
		assertNotNull(rawPredCtrl.buildParserOutputModel(false));

		// Missing altLabelCtxs entry on non-LL(1) primary AltBlock -> canDeferDirectLeftRec returns false at L 477-478!
		// Also test r.args != null (L 493) and a mix of labeled + null primary altLabel (L 430-432, L 476)
		Grammar gLrMissingLbl = buildGrammar(
			"grammar LrMissLbl;\ne : e '+' e #Add | A B #LitA | A C #LitB ;\nA:'a'; B:'b'; C:'c';\n",
			false, false, false);
		org.antlr.v4.tool.LeftRecursiveRule lrRule = (org.antlr.v4.tool.LeftRecursiveRule) gLrMissingLbl.getRule("e");
		String savedLbl = lrRule.recPrimaryAlts.get(0).altLabel;
		try {
			OutputModelController missCtrl = createController(new CodeGenerator(gLrMissingLbl), false);
			missCtrl.directJavaMode = true;
			lrRule.recPrimaryAlts.get(0).altLabel = "MissingCtxLabel";
			assertNotNull(missCtrl.buildParserOutputModel(false));

			lrRule.recPrimaryAlts.get(0).altLabel = null;
			OutputModelController mixedNullCtrl = createController(new CodeGenerator(gLrMissingLbl), false);
			mixedNullCtrl.directJavaMode = true;
			assertNotNull(mixedNullCtrl.buildParserOutputModel(false));

			lrRule.recPrimaryAlts.get(0).altLabel = savedLbl;
			lrRule.args = new org.antlr.v4.tool.AttributeDict();
			OutputModelController argsCtrl = createController(new CodeGenerator(gLrMissingLbl), false);
			argsCtrl.directJavaMode = true;
			assertNotNull(argsCtrl.buildParserOutputModel(false));
		}
		finally {
			lrRule.recPrimaryAlts.get(0).altLabel = savedLbl;
			lrRule.args = null;
		}
	}

	private static CodeGenerator customTplGen(Grammar g, final String stgOverride) {
		return new CodeGenerator(g) {
			@Override public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup custom;
					@Override public STGroup getTemplates() {
						if (custom == null) {
							STGroup child = new STGroupString(stgOverride);
							child.importTemplates(super.getTemplates());
							custom = child;
						}
						return custom;
					}
				};
			}
		};
	}

	public static final class DummyProviderA implements TargetProvider {
		@Override public String getLanguage() { return "DummyLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return new JavaTarget(gen); }
	}

	public static final class DummyProviderB implements TargetProvider {
		@Override public String getLanguage() { return "DummyLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return new JavaTarget(gen); }
	}

	private static final class MinimalJavaNamedTarget extends MinimalTarget {
		private final STGroup tpls = new STGroupString(
			"LexerRuleContext() ::= \"RuleContext\"\nRuleContextNameSuffix() ::= \"Context\"\n" +
			"ImplicitRuleLabel(ruleName) ::= \"<ruleName>\"\nImplicitTokenLabel(tokenName) ::= \"<tokenName>\"\n" +
			"ElementListName(elemName) ::= \"<elemName>\"\n");
		MinimalJavaNamedTarget(CodeGenerator gen) { super(gen, "Java"); }
		@Override public STGroup getTemplates() { return tpls; }
	}

	private static final class UnknownModelObject extends OutputModelObject {
		UnknownModelObject(OutputModelFactory f) { super(f); }
	}
}
