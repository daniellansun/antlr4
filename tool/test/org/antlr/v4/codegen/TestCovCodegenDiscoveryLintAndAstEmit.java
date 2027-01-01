/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;

import java.awt.HeadlessException;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for {@link TargetProviderDiscovery} system-loader
 * / module / property gates, {@link JavaFastPathPerfLint},
 * {@link DirectJavaAstProjectorEmitter}, {@link CodeGenPipeline}, and
 * remaining {@link FlatCstBroadEligibilityHelper} collision/island paths.
 */
public class TestCovCodegenDiscoveryLintAndAstEmit {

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

	private static String readVfs(MemoryToolFileSystem fs, String path) throws IOException {
		try (InputStream in = fs.openInputStream(path)) {
			java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int r;
			while ((r = in.read(buf)) >= 0) {
				baos.write(buf, 0, r);
			}
			return new String(baos.toByteArray(), StandardCharsets.UTF_8);
		}
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		List<Path> paths = new ArrayList<Path>();
		java.util.stream.Stream<Path> walk = Files.walk(root);
		try {
			for (Path p : (Iterable<Path>) walk::iterator) {
				paths.add(p);
			}
		}
		finally {
			walk.close();
		}
		Collections.reverse(paths);
		for (Path p : paths) {
			Files.deleteIfExists(p);
		}
	}

	private static void restoreProp(String key, String oldVal) {
		if (oldVal == null) {
			System.clearProperty(key);
		}
		else {
			System.setProperty(key, oldVal);
		}
	}

	@Test
	public void testTargetProviderDiscoveryAppLoaderPropertyAndModuleGates() throws Exception {
		String[] keys = new String[] {
			"java.ext.dirs",
			"jdk.module.path",
			"jdk.module.upgrade.path",
			"jdk.boot.class.path.append",
			"java.class.path"
		};
		Map<String, String> saved = new LinkedHashMap<String, String>();
		for (String k : keys) {
			saved.put(k, System.getProperty(k));
		}

		Path tmpDir = Files.createTempDirectory("tpd-sysprops");
		try {
			Path svcFile = tmpDir.resolve(TargetProviderDiscovery.SERVICE_RESOURCE);
			Files.createDirectories(svcFile.getParent());
			Files.write(svcFile,
				(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n").getBytes(StandardCharsets.UTF_8));

			ClassLoader sysCl = ClassLoader.getSystemClassLoader();
			// Only assert fast-path hit when CodeGenerator was actually loaded by the standard AppClassLoader
			boolean isStdAppCl = (sysCl == CodeGenerator.class.getClassLoader())
				&& ("sun.misc.Launcher$AppClassLoader".equals(sysCl.getClass().getName())
					|| "jdk.internal.loader.ClassLoaders$AppClassLoader".equals(sysCl.getClass().getName()));

			// 1) Each override property forces fail-closed null
			System.setProperty("java.class.path", tmpDir.toString());
			for (String guardKey : new String[] {
				"java.ext.dirs", "jdk.module.path", "jdk.module.upgrade.path", "jdk.boot.class.path.append"
			}) {
				System.clearProperty("java.ext.dirs");
				System.clearProperty("jdk.module.path");
				System.clearProperty("jdk.module.upgrade.path");
				System.clearProperty("jdk.boot.class.path.append");
				System.setProperty(guardKey, "/some/override");
				assertNull("Expected fail-closed when " + guardKey + " is set",
					TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}

			// 2) Clear all override properties -> hits isNamedModule + fast classpath scan + discover fast return!
			System.clearProperty("java.ext.dirs");
			System.clearProperty("jdk.module.path");
			System.clearProperty("jdk.module.upgrade.path");
			System.clearProperty("jdk.boot.class.path.append");
			System.setProperty("java.class.path", tmpDir.toString());
			Map<String, WeakReference<Class<? extends TargetProvider>>> fast =
				TargetProviderDiscovery.discover(sysCl);
			assertNotNull(fast);
			assertTrue(fast.containsKey(CodeGenerator.DEFAULT_LANGUAGE));
			if (isStdAppCl) {
				assertNotNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}

			// 3) Empty property value ("") is treated as unset by isSet()
			System.setProperty("jdk.module.path", "");
			System.setProperty("jdk.module.upgrade.path", "");
			System.setProperty("jdk.boot.class.path.append", "");
			if (isStdAppCl) {
				assertNotNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}
		}
		finally {
			for (Map.Entry<String, String> e : saved.entrySet()) {
				restoreProp(e.getKey(), e.getValue());
			}
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testJavaFastPathPerfLintAllRulesPL201ThroughPL204() {
		assertTrue(JavaFastPathPerfLint.analyze(null).isEmpty());
		CapturingTool t = new CapturingTool();
		assertTrue(JavaFastPathPerfLint.analyze(loadGrammar(t, "lexer grammar PlLex; A : 'a' ;")).isEmpty());

		// Grammar triggering PL201 (superClass, precpred in @members, _p in rule, >24 ops, shared ops, FOLLOW overlap),
		// PL202 (args, locals, returns, @init, catch, finally, raw _ctx predicate >40 chars on non-LL1 labeled rule),
		// PL203 (approaching/huge bytecode size), and PL204 (FlatCst disqualifications)!
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 28; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		StringBuilder hugeBody = new StringBuilder();
		for (int i = 0; i < 950; i++) {
			hugeBody.append(" T0");
		}
		StringBuilder approachBody = new StringBuilder();
		for (int i = 0; i < 700; i++) {
			approachBody.append(" T0");
		}
		String gText =
			"grammar LintAll;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"@members { boolean check() { return precpred(_ctx, 1); } }\n" +
			"start : lrBad T0 defBad[1] hugeRule approachRule EOF ;\n" +
			"lrBad : lrBad (T0 | T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25) lrBad { int x = _p; }\n" +
			"      | lrBad T0 lrBad\n" +
			"      | T26\n" +
			"      ;\n" +
			"defBad[int a] returns [int c] locals [int b]\n" +
			"  @init { b = a; }\n" +
			"  : {_ctx != null && _ctx.getRuleIndex() >= 0 && _ctx.depth() >= 0}? T0 T1  #altA\n" +
			"  | T0 T2                                                                   #altB\n" +
			"  ;\n" +
			"  catch [RecognitionException re] { }\n" +
			"  finally { }\n" +
			"hugeRule :" + hugeBody + " ;\n" +
			"approachRule :" + approachBody + " ;\n" +
			toks;

		CapturingTool lintTool = new CapturingTool("-Xforce-atn");
		Grammar g = loadGrammar(lintTool, gText);
		List<JavaFastPathPerfLint.Finding> findings = JavaFastPathPerfLint.analyze(g);
		boolean saw201 = false, saw202 = false, saw203 = false, saw204 = false;
		for (JavaFastPathPerfLint.Finding f : findings) {
			if ("PL201".equals(f.code)) saw201 = true;
			if ("PL202".equals(f.code)) saw202 = true;
			if ("PL203".equals(f.code)) saw203 = true;
			if ("PL204".equals(f.code)) saw204 = true;
		}
		assertTrue("Expected PL201 finding", saw201);
		assertTrue("Expected PL202 finding", saw202);
		assertTrue("Expected PL203 finding", saw203);
		assertTrue("Expected PL204 finding", saw204);
	}

	@Test
	public void testDirectJavaAstProjectorEmitterAndCodeGenPipelinePaths() throws Exception {
		// Direct helper edge cases on DirectJavaAstProjectorEmitter
		assertEquals("0", DirectJavaAstProjectorEmitter.defaultValue("int"));
		assertEquals("0L", DirectJavaAstProjectorEmitter.defaultValue("long"));
		assertEquals("false", DirectJavaAstProjectorEmitter.defaultValue("boolean"));
		assertEquals("null", DirectJavaAstProjectorEmitter.defaultValue("String"));
		assertEquals("Rule", DirectJavaAstProjectorEmitter.capitalize(null));
		assertEquals("Rule", DirectJavaAstProjectorEmitter.capitalize(""));
		assertEquals("Expr", DirectJavaAstProjectorEmitter.capitalize("expr"));
		assertEquals("List<Token>", DirectJavaAstProjectorEmitter.qualifiedType("MyAst", "List<Token>"));
		assertEquals("List<MyAst.ExprAst>", DirectJavaAstProjectorEmitter.qualifiedType("MyAst", "List<ExprAst>"));

		// End-to-end CodeGenPipeline with -package, -gen-ast, -ast-spec (covering Token, int, long, boolean,
		// String, List<Token>, List<int>, List<long>, List<boolean>, optional-before-required, passThrough, inline)
		String gText =
			"grammar AstPipe;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : wrap ';' #wrapped\n" +
			"     | paren    #parenStmt\n" +
			"     ;\n" +
			"wrap : tok=ID n=INT l=LONG b=BOOL opt=ID? req=ID ;\n" +
			"paren : '(' paren ')' | ID ;\n" +
			"ID   : [a-z]+ ;\n" +
			"INT  : [0-9]+ ;\n" +
			"LONG : [0-9]+ 'L' ;\n" +
			"BOOL : 'true' | 'false' ;\n";
		String astSpec =
			"prune ';';\n" +
			"inline wrap;\n" +
			"node WrappedNode from stmt#wrapped {\n" +
			"  tok  : Token <- tok;\n" +
			"  n    : int <- n;\n" +
			"  l    : long <- l;\n" +
			"  b    : boolean <- b;\n" +
			"  opt  : String <- opt;\n" +
			"  req  : String <- req;\n" +
			"  toks : List<Token> <- tok;\n" +
			"  ns   : List<int> <- n;\n" +
			"  ls   : List<long> <- l;\n" +
			"  bs   : List<boolean> <- b;\n" +
			"}\n";

		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		try (Writer w = vfs.openWriter("/spec.ast", "UTF-8")) {
			w.write(astSpec);
		}
		CapturingTool tool = new CapturingTool(
			"-package", "com.example.ast",
			"-o", "/out",
			"-gen-ast",
			"-ast-spec", "/spec.ast");
		tool.setFileSystem(vfs);
		Grammar g = loadGrammar(tool, gText);
		CodeGenPipeline pipe = new CodeGenPipeline(g);
		pipe.process();
		assertTrue("Unexpected codegen errors: " + tool.errors, tool.errors.isEmpty());
		assertTrue(vfs.exists("/out/AstPipeAstProjector.java"));
		String projSrc = readVfs(vfs, "/out/AstPipeAstProjector.java");
		assertTrue(projSrc.contains("package com.example.ast;"));
		assertTrue(projSrc.contains("parseIntSafe("));
		assertTrue(projSrc.contains("parseLongSafe("));
		assertTrue(projSrc.contains("parseBoolSafe("));
		assertTrue(projSrc.contains(".getToken("));

		// CodeGenPipeline.writeRecognizer with launch_ST_inspector=true & null ST:
		// safely exercises reflective StVizBridge invocation + InvocationTargetException -> RuntimeException rethrow
		// without ever opening a GUI window (even on non-headless desktops)!
		// Save and restore global STGroup flags in try/finally so -XdbgST never leaks into other tests.
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			CapturingTool stTool = new CapturingTool("-XdbgST");
			Grammar stG = loadGrammar(stTool, "grammar StDbg; r : A ; A : 'a' ;");
			CodeGenerator stGen = new CodeGenerator(stG);
			CodeGenPipeline stPipe = new CodeGenPipeline(stG);
			try {
				stPipe.writeRecognizer(null, stGen, false);
				fail("Expected NullPointerException or HeadlessException from StVizBridge.inspect(null, ...)");
			}
			catch (NullPointerException | HeadlessException expected) {
				// expected: InvocationTargetException unwrapped RuntimeException cleanly
			}
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testFlatCstBroadEligibilityLeftFactorWorkerCollisionsAndOutlinedHelpers() {
		// Grammar with @leftfactor-style RULE_VARIANT_DELIMITER names colliding with existing rule names,
		// plus non-token list/rule labels (forbiddenLabels), getInvokingContext/_prevctx/parent checks,
		// and outlinedAltHelpers + locals rejection!
		String gText =
			"grammar BroadCol;\n" +
			"okEntry : foo foo_1 ;\n" +
			"root : foo foo_1 listLbl badInv badPrev ;\n" +
			"foo : ID ;\n" +
			"foo_1 : ID ;\n" +
			"listLbl locals [int k] : xs+=ID { k = 1; } ;\n" +
			"badInv : ID { Object c = getInvokingContext(0); } ;\n" +
			"badPrev : ID { Object p = _prevctx; } ;\n" +
			"ID : [a-z]+ ;\n";
		CapturingTool tool = new CapturingTool("-flat-cst");
		Grammar g = loadGrammar(tool, gText);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);

		// Rename foo to a @leftfactor-style variant "foo$1" (which sanitizes to "foo_1", colliding with existing "foo_1"!)
		Rule fooRule = g.getRule("foo");
		String variantName = "foo" + ATNSimulator.RULE_VARIANT_DELIMITER + "1";
		g.rules.remove("foo");
		fooRule.name = variantName;
		g.rules.put(variantName, fooRule);
		for (RuleFunction rf : file.parser.funcs) {
			if ("foo".equals(rf.name)) {
				rf.name = variantName;
			}
			// Attach an OutlinedAltHelper on listLbl to hit outlinedAltHelpers && !locals.isEmpty() check
			if ("listLbl".equals(rf.name)) {
				rf.outlinedAltHelpers = Collections.singletonList(
					new OutlinedAltHelper(pf, "_h0", "ListLblContext", false, false, false, Collections.<SrcOp>emptyList()));
			}
		}

		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(g, file.parser.funcs);
		assertNotNull(plan);
		assertTrue(plan.entryEligible.contains("okEntry"));
		assertFalse(plan.bridgeableIslands.contains("badInv"));
		assertFalse(plan.bridgeableIslands.contains("badPrev"));
		assertFalse(plan.directEligible.contains("listLbl"));
		assertTrue("Variant must be in reachable workerNames", plan.workerNames.containsKey(variantName));
		assertEquals("foo_1_1", plan.workerName(variantName));
	}
}
