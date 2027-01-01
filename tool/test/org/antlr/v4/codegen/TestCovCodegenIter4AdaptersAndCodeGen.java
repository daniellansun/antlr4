/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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

		// 4) TargetProviderDiscovery.isNamedModule reflection path (lines 153-163 on JDK 8/17/25!)
		String savedSpec = System.getProperty("java.specification.version");
		String savedExt = System.getProperty("java.ext.dirs");
		String savedMp = System.getProperty("jdk.module.path");
		String savedUp = System.getProperty("jdk.module.upgrade.path");
		String savedBoot = System.getProperty("jdk.boot.class.path.append");
		try {
			System.clearProperty("java.ext.dirs");
			System.clearProperty("jdk.module.path");
			System.clearProperty("jdk.module.upgrade.path");
			System.clearProperty("jdk.boot.class.path.append");
			System.setProperty("java.specification.version", "17");
			// On JDK 8, getModule() throws NoSuchMethodException -> fail-closed returns null (lines 153, 161-163).
			// On JDK 17/25, getModule().isNamed() executes cleanly (lines 153-159).
			TargetProviderDiscovery.tryDiscoverBuiltInOnly(ClassLoader.getSystemClassLoader());
		}
		finally {
			restoreProp("java.specification.version", savedSpec);
			restoreProp("java.ext.dirs", savedExt);
			restoreProp("jdk.module.path", savedMp);
			restoreProp("jdk.module.upgrade.path", savedUp);
			restoreProp("jdk.boot.class.path.append", savedBoot);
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
}
