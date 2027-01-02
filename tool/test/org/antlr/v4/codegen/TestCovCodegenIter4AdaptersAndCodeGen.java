/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.compiler.CompiledST;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration-4 coverage tests for {@link FastObjectModelAdaptor},
 * {@link AstProjectionCodeGen}, {@link ErrorMessagesCompiler} tail paths,
 * {@link DirectJavaCodeEmitter} I/O failures, {@link JavaTarget},
 * {@link JavaFastPathPerfLint} tail guards, and {@link TargetProviderDiscovery}
 * module-reflection fallback.
 */
public class TestCovCodegenIter4AdaptersAndCodeGen {

	private static final class CapturingTool extends Tool {
		final List<String> errors = new ArrayList<String>();

		CapturingTool(String... args) {
			super(args);
			removeListeners();
			addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) {
					errors.add(msg.getErrorType().name() + ":" + Arrays.toString(msg.getArgs()));
				}
				@Override public void warning(ANTLRMessage msg) { }
			});
		}
	}

	private static Grammar loadGrammar(Tool tool, String text) {
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		return g;
	}

	public static final class UnknownOmo extends OutputModelObject {
		UnknownOmo(OutputModelFactory factory) {
			super(factory);
		}
	}

	public static final class SampleBean {
		public String pubField = "fval";
		public boolean isFlag() { return true; }
		public boolean hasItems() { return true; }
		public String getName() { return "bean"; }
		public String getBoom() { throw new IllegalStateException("boom"); }
		public String getParam(int x) { return String.valueOf(x); }
		public String getlower() { return "ignored"; }
		public String getX() { return "X"; }
	}

	public interface BridgeI1 { Object getCovVal(); }
	public interface BridgeI2 { CharSequence getCovVal(); }
	static class PkgBridgeBase { public String getCovVal() { return "cov"; } }
	public static class PubDualBridge extends PkgBridgeBase implements BridgeI1, BridgeI2 { }

	private static final class FailingWriteVfs implements ToolFileSystem {
		private final ToolFileSystem delegate;
		private final String failSuffix;

		FailingWriteVfs(ToolFileSystem delegate, String failSuffix) {
			this.delegate = delegate;
			this.failSuffix = failSuffix;
		}

		@Override public boolean exists(String path) { return delegate.exists(path); }
		@Override public boolean isDirectory(String path) { return delegate.isDirectory(path); }
		@Override public void createDirectories(String path) throws IOException { delegate.createDirectories(path); }
		@Override public InputStream openInputStream(String path) throws IOException { return delegate.openInputStream(path); }
		@Override public OutputStream openOutputStream(String path) throws IOException { return delegate.openOutputStream(path); }
		@Override public String toAbsolutePath(String path) { return delegate.toAbsolutePath(path); }

		@Override
		public Writer openWriter(String path, String encoding) throws IOException {
			if (failSuffix == null || path.endsWith(failSuffix)) {
				throw new IOException("simulated write failure on " + path);
			}
			return delegate.openWriter(path, encoding);
		}
	}

	@Test
	public void testFastObjectModelAdaptorGettersFieldsExceptionsAndGuards() {
		FastObjectModelAdaptor adaptor = FastObjectModelAdaptor.INSTANCE;
		SampleBean bean = new SampleBean();
		assertEquals("bean", adaptor.getProperty(null, null, bean, "name", "name"));
		assertEquals("bean", adaptor.getProperty(null, null, bean, "Name", "Name"));
		assertEquals("X", adaptor.getProperty(null, null, bean, "x", "x"));
		assertEquals(Boolean.TRUE, adaptor.getProperty(null, null, bean, "flag", "flag"));
		assertEquals(Boolean.TRUE, adaptor.getProperty(null, null, bean, "items", "items"));
		assertEquals("fval", adaptor.getProperty(null, null, bean, "pubField", "pubField"));

		// Null receiver -> NullPointerException
		try {
			adaptor.getProperty(null, null, null, "name", "name");
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}

		// Null property -> STNoSuchPropertyException (line 55)
		try {
			adaptor.getProperty(null, null, bean, null, null);
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			// expected
		}

		// Missing property -> STNoSuchPropertyException (line 59)
		try {
			adaptor.getProperty(null, null, bean, "missing", "missing");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			// expected
		}

		// Getter throwing exception -> InvocationTargetException wrapped in STNoSuchPropertyException (line 74)
		try {
			adaptor.getProperty(null, null, bean, "boom", "boom");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			assertNotNull(expected.getCause());
		}
	}

	@Test
	public void testAstProjectionCodeGenAndDirectJavaCodeEmitterIoErrors() {
		// 1) AstProjectionCodeGen guards: null/lexer, disabled flags, unsupported target, bad filename, IO error
		AstProjectionCodeGen.generateIfRequested(null, null, 0);
		CapturingTool lexTool = new CapturingTool("-gen-ast");
		AstProjectionCodeGen.generateIfRequested(
			loadGrammar(lexTool, "lexer grammar AstLex; A : 'a' ;"), null, 0);

		CapturingTool offTool = new CapturingTool();
		Grammar gOff = loadGrammar(offTool, "grammar AstOff; r : A ; A : 'a' ;");
		AstProjectionCodeGen.generateIfRequested(gOff, null, 0);
		assertTrue(offTool.errors.isEmpty());

		// Unsupported / null target (lines 42-45)
		CapturingTool genTool = new CapturingTool("-gen-ast", "-o", "/out");
		Grammar g = loadGrammar(genTool, "grammar AstErr; r : A ; A : 'a' ;");
		CodeGenerator cg = new CodeGenerator(g);
		Target noAstTarget = new JavaTarget(cg) {
			@Override public String getLanguage() { return "CustomNoAst"; }
			@Override public boolean supportsAstProjection() { return false; }
		};
		AstProjectionCodeGen.generateIfRequested(g, null, 0);
		assertFalse(genTool.errors.isEmpty());
		genTool.errors.clear();
		AstProjectionCodeGen.generateIfRequested(g, noAstTarget, 0);
		assertTrue(genTool.errors.get(0).contains("CustomNoAst"));

		// Unsafe filename (lines 68-69)
		g.name = "../BadAst";
		genTool.errors.clear();
		AstProjectionCodeGen.generateIfRequested(g, cg.getTarget(), genTool.errMgr.getNumErrors());
		assertTrue(genTool.errors.get(0).contains("Invalid AST projection output filename"));

		// IOException on writeSource (lines 74-75)
		g.name = "AstErr";
		genTool.setFileSystem(new FailingWriteVfs(MemoryToolFileSystem.create(), null));
		genTool.errors.clear();
		AstProjectionCodeGen.generateIfRequested(g, cg.getTarget(), genTool.errMgr.getNumErrors());
		assertFalse(genTool.errors.isEmpty());

		// 2) DirectJavaCodeEmitter I/O failure paths (lines 202-204, 244-246, 255)
		MemoryToolFileSystem baseVfs = MemoryToolFileSystem.create();
		CapturingTool ioTool = new CapturingTool("-o", "/out", "-listener", "-visitor");
		ioTool.setFileSystem(new FailingWriteVfs(baseVfs, "Listener.java"));
		Grammar gIo = loadGrammar(ioTool, "grammar DirectIo; r : A ; A : 'a' ;");
		new CodeGenPipeline(gIo).process();
		assertFalse("Expected CANNOT_WRITE_FILE on listener write failure", ioTool.errors.isEmpty());

		CapturingTool ioTool2 = new CapturingTool("-o", "/out");
		ioTool2.setFileSystem(new FailingWriteVfs(MemoryToolFileSystem.create(), "Parser.java"));
		Grammar gIo2 = loadGrammar(ioTool2, "grammar DirectIo2; r : A ; A : 'a' ;");
		new CodeGenPipeline(gIo2).process();
		assertFalse("Expected CANNOT_WRITE_FILE on parser write failure", ioTool2.errors.isEmpty());
	}

	@Test
	public void testErrorMessagesCompilerJavaTargetPerfLintAndModuleCheckEdges() {
		// 1) ErrorMessagesCompiler: missing compile_error_messages file (line 105),
		//    compile_error_messages == null (line 93), empty witness "" (line 439)
		CapturingTool t = new CapturingTool();
		Grammar g = loadGrammar(t, "grammar ErrTail; r : A ; A : 'a' ;");
		ErrorMessagesCompiler.compileMessagesIfRequested(g); // null -> line 93
		assertTrue(t.errors.isEmpty());

		t.compile_error_messages = "/does/not/exist.messages";
		t.setFileSystem(MemoryToolFileSystem.create());
		ErrorMessagesCompiler.compileMessagesIfRequested(g); // missing file -> line 105
		assertFalse(t.errors.isEmpty());

		ErrorMessagesParser.ParsedEntry emptyWit = new ErrorMessagesParser.ParsedEntry(
			1, 0, null, 0, -1, "match", 1, null, 0, -1, "", "m");
		t.errors.clear();
		assertFalse(ErrorMessagesCompiler.verifyEntryWitness(
			g, g.atn, "/x.messages", 1, emptyWit, new long[] { 1000L }));

		// 2) JavaTarget.encodeIntAsCharEscape out-of-range (line 265)
		CodeGenerator cg = new CodeGenerator(g);
		JavaTarget jt = (JavaTarget) cg.getTarget();
		try {
			jt.encodeIntAsCharEscape(-1);
			fail("Expected IllegalArgumentException for negative char escape");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		try {
			jt.encodeIntAsCharEscape(0x10000);
			fail("Expected IllegalArgumentException for >0xFFFF char escape");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}

		// 3) JavaFastPathPerfLint: rule with r.ast == null (line 105), non-LL1 with decisionLOOK == null (line 301)
		Grammar lg = loadGrammar(new CapturingTool(),
			"grammar PlTail;\n" +
			"r : {_ctx != null}? A #a | A B #b ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		lg.decisionLOOK = null;
		Rule rA = lg.getRule("r");
		List<JavaFastPathPerfLint.Finding> f1 = JavaFastPathPerfLint.analyze(lg);
		assertFalse(f1.isEmpty());
		RuleAST savedAst = rA.ast;
		try {
			rA.ast = null;
			List<JavaFastPathPerfLint.Finding> fNull = JavaFastPathPerfLint.analyze(lg);
			for (JavaFastPathPerfLint.Finding f : fNull) {
				assertFalse("Skipped null-AST rule must not emit PL202", "PL202".equals(f.code));
			}
		}
		finally {
			rA.ast = savedAst;
		}

		// 4) TargetProviderDiscovery jdk.module.main fail-closed gate
		String savedMain = System.getProperty("jdk.module.main");
		try {
			System.setProperty("jdk.module.main", "org.antlr.antlr4");
			assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(ClassLoader.getSystemClassLoader()));
		}
		finally {
			restoreProp("jdk.module.main", savedMain);
		}

		// 5) FlatCstCodeGenSupport null guards & pre-existing flatCstMethods append (lines 59, 128)
		FlatCstCodeGenSupport.populateFlatCst(null, null, null);
		Grammar okFlatG = loadGrammar(new CapturingTool("-flat-cst"), "grammar OkFlatApp; r : A ; A : 'a' ;");
		CodeGenerator okFlatCg = new CodeGenerator(okFlatG);
		ParserFactory okFlatPf = new ParserFactory(okFlatCg);
		OutputModelController okFlatCtrl = new OutputModelController(okFlatPf);
		okFlatPf.setController(okFlatCtrl);
		ParserFile okFlatFile = (ParserFile) okFlatCtrl.buildParserOutputModel(false);
		okFlatFile.parser.flatCstMethods = new ArrayList<String>(Arrays.asList("// existing"));
		FlatCstCodeGenSupport.populateFlatCst(okFlatPf, okFlatG, okFlatFile.parser);
		assertTrue(okFlatFile.parser.flatCstMethods.size() > 1);

		// 6) DirectJavaActionEmitter multi-word TestSetInline " || " separator (line 563 -> 100% Line!)
		IntervalSet twoWords = IntervalSet.of(1);
		twoWords.add(70);
		TestSetInline multiWordTs = new TestSetInline(okFlatPf, null, twoWords, 64);
		java.io.StringWriter tsSw = new java.io.StringWriter();
		try {
			DirectJavaActionEmitter.emitTestSetInline(new DirectJavaWriter(tsSw, "\n", -1), multiWordTs);
		}
		catch (IOException ex) {
			throw new AssertionError(ex);
		}
		assertTrue("Multi-word TestSetInline must emit ||", tsSw.toString().contains(" || "));

		// 7) ErrorMessagesParser: comment between header & template (lines 164-165) + #altLabel on unlabeled rule (line 440)
		MemoryToolFileSystem emVfs = MemoryToolFileSystem.create();
		CapturingTool emTool = new CapturingTool();
		emTool.setFileSystem(emVfs);
		Grammar emG = loadGrammar(emTool, "grammar EmTail; r : A ';' ; A : 'a' ;");
		List<org.antlr.v4.tool.ErrorSiteEnumerator.ErrorSite> emSites =
			org.antlr.v4.tool.ErrorSiteEnumerator.enumerate(emG);
		try (Writer w = emVfs.openWriter("/cmt.messages", "UTF-8")) {
			w.write("r @ match(';') on *\n# comment between header and template\n  \"missing semi\"\n");
		}
		catch (IOException ex) {
			throw new AssertionError(ex);
		}
		assertNotNull(ErrorMessagesParser.parseAndValidate(emG, "/cmt.messages", emSites, false));

		try (Writer w = emVfs.openWriter("/noalt.messages", "UTF-8")) {
			w.write("r#missingAlt @ match(';') on *\n  \"x\"\n");
		}
		catch (IOException ex) {
			throw new AssertionError(ex);
		}
		assertNull(ErrorMessagesParser.parseAndValidate(emG, "/noalt.messages", emSites, false));

		// 8) CodeGenerator.getTemplates() with missing target (line 278) + OutputModelWalker unknown OMO (lines 168-169)
		CapturingTool noTgtTool = new CapturingTool();
		Grammar noTgtG = loadGrammar(noTgtTool, "grammar NoTgt; options { language = NoSuchLang99; } r : A ; A : 'a' ;");
		CodeGenerator noTgtCg = new CodeGenerator(noTgtG);
		try {
			noTgtCg.generateParser(false);
			fail("Expected UnsupportedOperationException when target is null");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}

		OutputModelWalker walker = new OutputModelWalker(okFlatG.tool, okFlatCg.getTemplates());
		OutputModelObject unknownOmo = new UnknownOmo(okFlatPf);
		assertTrue(walker.walk(unknownOmo, false).render().contains("invalid"));
	}

	private static void restoreProp(String k, String v) {
		if (v == null) {
			System.clearProperty(k);
		}
		else {
			System.setProperty(k, v);
		}
	}

	@Test
	public void testDualBridgePipelineControllerPrecompiledAndSpiCapBranches() throws Exception {
		// 1) FastObjectModelAdaptor L252: PubDualBridge has 2 bridge methods for getCovVal() and 0 non-bridge
		assertEquals("cov", FastObjectModelAdaptor.INSTANCE.getProperty(
			null, null, new PubDualBridge(), "covVal", "covVal"));

		// 2) DirectJavaCodeEmitter (L141, L154) error-skip on Visitor write failure + CodeGenPipeline (-ast-spec, L164)
		MemoryToolFileSystem vfsVisFail = MemoryToolFileSystem.create();
		CapturingTool visFailTool = new CapturingTool("-o", "/out", "-listener", "-visitor");
		visFailTool.setFileSystem(new FailingWriteVfs(vfsVisFail, "Visitor.java"));
		Grammar gVisFail = loadGrammar(visFailTool, "grammar VisFail; r : A ; A : 'a' ;");
		new CodeGenPipeline(gVisFail).process();
		assertFalse("Expected CANNOT_WRITE_FILE on visitor write failure", visFailTool.errors.isEmpty());
		assertFalse(vfsVisFail.exists("/out/VisFailBaseVisitor.java"));

		// Exercise CodeGenPipeline with -ast-spec (with gen_ast == false -> L164)
		MemoryToolFileSystem vfs2 = MemoryToolFileSystem.create();
		try (Writer w = vfs2.openWriter("/spec.ast", "UTF-8")) {
			w.write("node RNode from r { tok : String <- A; }\n");
		}
		CapturingTool pipeTool = new CapturingTool("-o", "/out", "-listener", "-visitor", "-ast-spec", "/spec.ast");
		pipeTool.setFileSystem(vfs2);
		Grammar gPipe = loadGrammar(pipeTool, "grammar PipeCov; r : A ; A : 'a' ;");
		new CodeGenPipeline(gPipe).process();
		assertTrue(vfs2.exists("/out/PipeCovAst.java"));

		// 3) OutputModelController: lexer with actions/sempreds AND clean lexer without actions/sempreds (L205, 208),
		//    parser with null sempreds (L155-156), and isDeferrableDirectLeftRecRule guards (L489, 494, 502-503)
		CapturingTool lexTool = new CapturingTool();
		GrammarRootAST lexRoot = lexTool.parseGrammarFromString(
			"lexer grammar LexActPred;\n" +
			"A : 'a' { int x = 1; } ;\n" +
			"B : 'b' { true }? ;\n");
		LexerGrammar lg = (LexerGrammar) lexTool.createGrammar(lexRoot);
		lexTool.process(lg, false);
		CodeGenerator lexCg = new CodeGenerator(lg);
		LexerFactory lf = new LexerFactory(lexCg);
		OutputModelController lexCtrl = new OutputModelController(lf);
		lf.setController(lexCtrl);
		assertNotNull(lexCtrl.buildLexerOutputModel(false));

		Grammar gLr = loadGrammar(new CapturingTool(),
			"grammar LrDefGuards;\n" +
			"base : A ;\n" +
			"e1 @init { int a = 0; } : e1 '+' e1 #add1 | A #a1 ;\n" +
			"e2 : e2 '+' e2 #add2 | A #a2 ; finally { int b = 0; }\n" +
			"e3 : e3 '+' e3 #add3 | A #a3 ;\n" +
			"e5 locals [int q] : e5 '+' e5 #add5 | A #a5 ;\n" +
			"e6 returns [int r] : e6 '+' e6 #add6 | A #a6 ;\n" +
			"e7 : e7 '+' e7 #add7 | A #a7 ; catch [RuntimeException ex] {}\n" +
			"A : 'a' ;\n");
		gLr.getRule("e3").setBaseContext("base");
		CodeGenerator lrCg = new CodeGenerator(gLr);
		ParserFactory lrPf = new ParserFactory(lrCg);
		OutputModelController lrCtrl = new OutputModelController(lrPf);
		lrPf.setController(lrCtrl);
		assertNotNull(lrCtrl.buildParserOutputModel(false));

		Grammar gNullSem = loadGrammar(new CapturingTool(), "grammar NullSem; r : A ; A : 'a' ;");
		gNullSem.sempreds = null; // hits L155 g.sempreds == null
		CodeGenerator nsCg = new CodeGenerator(gNullSem);
		ParserFactory nsPf = new ParserFactory(nsCg);
		OutputModelController nsCtrl = new OutputModelController(nsPf);
		nsPf.setController(nsCtrl);
		assertNotNull(nsCtrl.buildParserOutputModel(false));

		// Target.shouldUseUnicodeEscapeForCodePointInDoubleQuotedString backslash branch (L222)
		assertTrue(lrCg.getTarget().shouldUseUnicodeEscapeForCodePointInDoubleQuotedString(0x5C));

		// Also direct call on isDeferrableDirectLeftRecRule with primaryAltBlock.label != null & non-empty/empty preamble (L502-503)
		Grammar gLrPure = loadGrammar(new CapturingTool(),
			"grammar LrPureDef; e : e '+' e #add | A #a | B #b ; A:'a'; B:'b';");
		CodeGenerator pureCg = new CodeGenerator(gLrPure);
		ParserFactory purePf = new ParserFactory(pureCg);
		OutputModelController pureCtrl = new OutputModelController(purePf);
		purePf.setController(pureCtrl);
		LeftRecursiveRule lrPure = (LeftRecursiveRule) gLrPure.getRule("e");
		org.antlr.v4.tool.ast.GrammarAST lrBlk =
			(org.antlr.v4.tool.ast.GrammarAST) lrPure.ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		AltBlock abLbl = new AltBlock(purePf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abLbl.label = new Decl(purePf, "x", "Token x");
		AltBlock abEmptyPre = new AltBlock(purePf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abEmptyPre.preamble = Collections.<SrcOp>emptyList();
		AltBlock abNonEmptyPre = new AltBlock(purePf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abNonEmptyPre.preamble = Collections.<SrcOp>singletonList(new CodeBlockForAlt(purePf));
		java.lang.reflect.Method mDefer = OutputModelController.class.getDeclaredMethod(
			"isDeferrableDirectLeftRecRule", Target.class, LeftRecursiveRule.class, SrcOp.class, Map.class);
		mDefer.setAccessible(true);
		Map<String, AltLabelStructDecl> nonEmptyMap =
			Collections.singletonMap("a", new AltLabelStructDecl(purePf, lrPure, "a"));
		assertFalse((Boolean) mDefer.invoke(pureCtrl, purePf.getTarget(), lrPure, abLbl, nonEmptyMap));
		assertTrue((Boolean) mDefer.invoke(pureCtrl, purePf.getTarget(), lrPure, abEmptyPre, nonEmptyMap));
		assertFalse((Boolean) mDefer.invoke(pureCtrl, purePf.getTarget(), lrPure, abNonEmptyPre, nonEmptyMap));
		assertFalse((Boolean) mDefer.invoke(pureCtrl, purePf.getTarget(), lrPure, abEmptyPre,
			Collections.<String, AltLabelStructDecl>emptyMap()));
		lrPure.args = new org.antlr.v4.tool.AttributeDict();
		try {
			assertFalse((Boolean) mDefer.invoke(pureCtrl, purePf.getTarget(), lrPure, abEmptyPre, nonEmptyMap));
		}
		finally {
			lrPure.args = null;
		}

		// 4) PrecompiledSTGroup: load() when alreadyLoaded==true and resourcePath==null (L190),
		//    and compileToStream with empty non-null implicitlyDefinedTemplates (L448)
		STGroupString stg = new STGroupString("TestGrp", "t(x) ::= \"<x>\"\n", '<', '>');
		CompiledST cst = stg.getInstanceOf("t").impl;
		assertNotNull(cst);
		cst.implicitlyDefinedTemplates = Collections.<CompiledST>emptyList();
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("TestGrp", "TestGrp.stg", '<', '>',
			Collections.singletonMap("/t", cst), Collections.<String, Map<String, Object>>emptyMap(),
			new DataOutputStream(baos));
		PrecompiledSTGroup loaded = PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(baos.toByteArray()));
		loaded.load(); // alreadyLoaded == true (L190)
		assertEquals("ok", loaded.getInstanceOf("t").add("x", "ok").render());
		loaded.unload();
		loaded.load();
		assertNull(loaded.getInstanceOf("t"));

		// 5) TargetProviderDiscovery: consecutive SPI errors hitting MAX_CONSECUTIVE_SPI_ERRORS=64 (L211)
		StringBuilder badProviders = new StringBuilder();
		for (int i = 0; i < 70; i++) {
			badProviders.append("org.example.MissingTargetProvider").append(i).append('\n');
		}
		final byte[] spiBytes = badProviders.toString().getBytes(StandardCharsets.UTF_8);
		ClassLoader failingSpiLoader = new ClassLoader(TargetProviderDiscovery.class.getClassLoader()) {
			@Override
			public Enumeration<URL> getResources(String name) throws IOException {
				if ("META-INF/services/org.antlr.v4.codegen.TargetProvider".equals(name)) {
					URL synthetic = new URL("memory", "", -1, "/spi", new URLStreamHandler() {
						@Override
						protected URLConnection openConnection(URL u) {
							return new URLConnection(u) {
								@Override public void connect() { }
								@Override public InputStream getInputStream() {
									return new ByteArrayInputStream(spiBytes);
								}
							};
						}
					});
					return Collections.enumeration(Collections.singletonList(synthetic));
				}
				return super.getResources(name);
			}
		};
		assertTrue(TargetProviderDiscovery.discover(failingSpiLoader).isEmpty());
	}

	@Test
	public void testOutputModelControllerCodeGenPipelineAndSerializedAtnPass4() throws Exception {
		// 1) OutputModelController L489, L494, L502 (isDeferrableDirectLeftRecRule guards) & L155-156
		Grammar g = loadGrammar(new CapturingTool(),
			"grammar OmcPass4;\n" +
			"e : e '+' e #add | A #a | B #b ;\n" +
			"A:'a'; B:'b';\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		LeftRecursiveRule lr = (LeftRecursiveRule) g.getRule("e");
		assertNotNull(lr);
		org.antlr.v4.tool.ast.GrammarAST blk = (org.antlr.v4.tool.ast.GrammarAST)
			lr.ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		AltBlock ab = new AltBlock(pf, blk, Collections.<CodeBlockForAlt>emptyList());
		Map<String, AltLabelStructDecl> lblMap =
			Collections.singletonMap("a", new AltLabelStructDecl(pf, lr, "a"));
		java.lang.reflect.Method mDefer = OutputModelController.class.getDeclaredMethod(
			"isDeferrableDirectLeftRecRule", Target.class, LeftRecursiveRule.class, SrcOp.class, Map.class);
		mDefer.setAccessible(true);

		LeftRecursiveRule diffBaseLr = new LeftRecursiveRule(g, "e", lr.ast) {
			@Override public String getBaseContext() { return "otherBase"; }
		};
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), diffBaseLr, ab, lblMap));
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, null));
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, new CodeBlockForAlt(pf), lblMap));

		lr.locals = new org.antlr.v4.tool.AttributeDict();
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));
		lr.locals = null;
		lr.retvals = new org.antlr.v4.tool.AttributeDict();
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));
		lr.retvals = null;
		lr.namedActions.put("init", new org.antlr.v4.tool.ast.ActionAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}")));
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));
		lr.namedActions.remove("init");
		lr.finallyAction = new org.antlr.v4.tool.ast.ActionAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}"));
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));
		lr.finallyAction = null;
		lr.exceptions = Collections.<org.antlr.v4.tool.ast.GrammarAST>singletonList(blk);
		assertFalse((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));
		lr.exceptions = null;
		assertTrue((Boolean) mDefer.invoke(ctrl, pf.getTarget(), lr, ab, lblMap));

		// L155: g.sempreds == null
		java.util.LinkedHashMap<org.antlr.v4.tool.ast.PredAST, Integer> savedSempreds = g.sempreds;
		try {
			g.sempreds = null;
			assertNotNull(ctrl.buildParserOutputModel(false));
		}
		finally {
			g.sempreds = savedSempreds;
		}

		// 2) CodeGenPipeline with listener, visitor, and opt-in AST projection enabled
		final Tool tNoBase = new Tool();
		tNoBase.removeListeners();
		tNoBase.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		tNoBase.gen_listener = true;
		tNoBase.gen_visitor = true;
		tNoBase.gen_ast = true;
		MemoryToolFileSystem pipeFs = MemoryToolFileSystem.builder().build();
		tNoBase.setFileSystem(pipeFs);
		GrammarRootAST pipeAst = tNoBase.parseGrammarFromString("grammar PipeNoBase; s : A ; A : 'a' ;");
		Grammar pipeG = tNoBase.createGrammar(pipeAst);
		tNoBase.process(pipeG, false);
		new CodeGenPipeline(pipeG).process();
		assertTrue(pipeFs.exists("PipeNoBaseParser.java"));
		assertTrue(pipeFs.exists("PipeNoBaseListener.java"));
		assertTrue(pipeFs.exists("PipeNoBaseBaseListener.java"));
		assertTrue(pipeFs.exists("PipeNoBaseVisitor.java"));
		assertTrue(pipeFs.exists("PipeNoBaseBaseVisitor.java"));
		assertTrue(pipeFs.exists("PipeNoBaseAst.java"));

		// 3) SerializedATN L54, L73, L92, L111: raw containing -1 (EOF) in both legacy & lazy modes,
		//    and buildExactUtf8Segments hitting exact line-boundary segment split (L92) and empty trailing line (L111)
		org.antlr.v4.codegen.model.SerializedATN satn = new org.antlr.v4.codegen.model.SerializedATN(pf, g.atn, Arrays.asList(g.getRuleNames()));
		assertNotNull(satn.serialized);
		assertNotNull(satn.serialized.get(0));
		java.lang.reflect.Method buildSegs = org.antlr.v4.codegen.model.SerializedATN.class.getDeclaredMethod(
			"buildExactUtf8Segments", int[].class, Target.class);
		buildSegs.setAccessible(true);
		int[] bigRaw = new int[22000];
		Arrays.fill(bigRaw, 0x0800); // 3 modified-UTF-8 bytes each -> splits across >= 2 segments around index 21845
		bigRaw[0] = -1; // hits v == -1 -> Character.MAX_VALUE
		@SuppressWarnings("unchecked")
		List<String[]> segs = (List<String[]>) buildSegs.invoke(null, bigRaw, pf.getTarget());
		assertTrue(segs.size() >= 2);
		int[] exactLineEnd = new int[40];
		Arrays.fill(exactLineEnd, 1);
		@SuppressWarnings("unchecked")
		List<String[]> segsExactEnd = (List<String[]>) buildSegs.invoke(null, exactLineEnd, pf.getTarget());
		assertEquals(1, segsExactEnd.size());
		// Direct LazyEncodedATNList with -1 entry (L73)
		Class<?> lazyCls = Class.forName("org.antlr.v4.codegen.model.SerializedATN$LazyEncodedATNList");
		java.lang.reflect.Constructor<?> lazyCtor = lazyCls.getDeclaredConstructor(int[].class, Target.class);
		lazyCtor.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> lazy = (List<String>) lazyCtor.newInstance(new int[] { -1, 65 }, pf.getTarget());
		assertEquals(2, lazy.size());
		assertNotNull(lazy.get(0));
		assertNotNull(lazy.get(1));
	}
}
