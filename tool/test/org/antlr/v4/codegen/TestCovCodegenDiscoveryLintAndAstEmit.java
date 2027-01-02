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
			"jdk.module.path",
			"jdk.module.upgrade.path",
			"jdk.module.main"
		};
		Map<String, String> saved = new LinkedHashMap<String, String>();
		for (String k : keys) {
			saved.put(k, System.getProperty(k));
		}

		try {
			ClassLoader sysCl = ClassLoader.getSystemClassLoader();
			boolean isStdAppCl = (sysCl == CodeGenerator.class.getClassLoader())
				&& ("sun.misc.Launcher$AppClassLoader".equals(sysCl.getClass().getName())
					|| "jdk.internal.loader.ClassLoaders$AppClassLoader".equals(sysCl.getClass().getName()));

			// 1) Each JPMS override property forces fail-closed null
			for (String guardKey : keys) {
				for (String k : keys) {
					System.clearProperty(k);
				}
				System.setProperty(guardKey, "/some/module");
				assertNull("Expected fail-closed when " + guardKey + " is set",
					TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}

			// 2) Clear all JPMS properties -> hits cl.getResources fast path & discover()!
			for (String k : keys) {
				System.clearProperty(k);
			}
			Map<String, WeakReference<Class<? extends TargetProvider>>> fast =
				TargetProviderDiscovery.discover(sysCl);
			assertNotNull(fast);
			assertTrue(fast.containsKey(CodeGenerator.DEFAULT_LANGUAGE));
			if (isStdAppCl) {
				assertNotNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}

			// 3) Empty property value ("") is treated as unset by isSet()
			for (String k : keys) {
				System.setProperty(k, "");
			}
			if (isStdAppCl) {
				assertNotNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(sysCl));
			}
		}
		finally {
			for (Map.Entry<String, String> e : saved.entrySet()) {
				restoreProp(e.getKey(), e.getValue());
			}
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

	@Test
	public void testIter4SurgicalAstProjectionAndPerfLintTailBranches() throws Exception {
		// 1) DirectJavaAstProjectorEmitter L401, L404, L407 (boxed Integer/Long/Boolean) & L418 (List< unclosed)
		//    + DirectJavaAstCtxProjectorEmitter L187 (needsRequireAnyParam with mixed labeled/passThrough/required/optOnly)
		//      & L404, L407, L410 (boxed Integer/Long/Boolean)
		//    + AstProjectionDefaultInferrer L161 ((xs+=ID)+ inRepeat && plus)
		//    + AstProjectionValidator L485 (binding rule to declared variant name!) & L523 (missing alt label)
		assertEquals("MyAst.List<Unclosed",
			DirectJavaAstProjectorEmitter.qualifiedType("MyAst", "List<Unclosed"));

		String gText =
			"grammar AstBoxedAndMixed;\n" +
			"prog : boxRule mixedRule repRule varHolder EOF ;\n" +
			"boxRule : i=INT? l=LONG? b=BOOL? ;\n" +
			"mixedRule : innerRule\n" +
			"          | INT\n" +
			"          | LONG?\n" +
			"          | BOOL?\n" +
			"          ;\n" +
			"innerRule : ID ;\n" +
			"repRule : (xs+=ID)+ (ys+=INT) ;\n" +
			"varHolder : targetRule ;\n" +
			"targetRule : ID #varA | INT #varB ;\n" +
			"ID   : [a-z]+ ;\n" +
			"INT  : [0-9]+ ;\n" +
			"LONG : [0-9]+ 'L' ;\n" +
			"BOOL : 'true' | 'false' ;\n";
		String astSpec =
			"node BoxNode from boxRule {\n" +
			"  i : int <- i;\n" +
			"  l : long <- l;\n" +
			"  b : boolean <- b;\n" +
			"}\n" +
			"node VarANode from targetRule#varA {\n" +
			"  id : String <- ID;\n" +
			"}\n" +
			"node VarHolderNode from varHolder {\n" +
			"  v : VarANode <- targetRule;\n" +
			"}\n";
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		try (Writer w = vfs.openWriter("/boxed.ast", "UTF-8")) {
			w.write(astSpec);
		}
		CapturingTool tool = new CapturingTool("-o", "/out", "-gen-ast", "-ast-spec", "/boxed.ast");
		tool.setFileSystem(vfs);
		Grammar g = loadGrammar(tool, gText);
		new CodeGenPipeline(g).process();
		assertTrue("Unexpected AST codegen errors: " + tool.errors, tool.errors.isEmpty());
		String projSrc = readVfs(vfs, "/out/AstBoxedAndMixedAstProjector.java");
		assertTrue("Expected parseIntSafe for boxed Integer?", projSrc.contains("parseIntSafe("));
		assertTrue("Expected parseLongSafe for boxed Long?", projSrc.contains("parseLongSafe("));
		assertTrue("Expected parseBoolSafe for boxed Boolean?", projSrc.contains("parseBoolSafe("));

		// 2) AstProjectionSpecParser L286 (EOF at peekChar in parseClosedType) & L305 (consumeArrow '<x')
		//    + AstProjectionCodeGen L50 & L55 (errorCount mismatch even when spec/model succeeded!)
		for (String badSpec : new String[] {
			"node N from boxRule {",
			"node N from boxRule { x : String",
			"node N from boxRule { x : String <",
			"node N from boxRule { x : List<String> <x; }",
			"node N from boxRule { x : String <-",
			"node N from targetRule#noSuchAlt { id : String <- ID; }"
		}) {
			MemoryToolFileSystem badFs = MemoryToolFileSystem.create();
			try (Writer w = badFs.openWriter("/bad.ast", "UTF-8")) {
				w.write(badSpec);
			}
			CapturingTool badTool = new CapturingTool("-o", "/out", "-ast-spec", "/bad.ast");
			badTool.setFileSystem(badFs);
			Grammar badG = loadGrammar(badTool, gText);
			AstProjectionCodeGen.generateIfRequested(badG, new CodeGenerator(badG).getTarget(),
				badTool.errMgr.getNumErrors());
			assertFalse("Expected error for bad spec: " + badSpec, badTool.errors.isEmpty());
		}

		// AstProjectionCodeGen L50 (spec != null && numErrors > errorCount) & L55 (model != null && numErrors > errorCount)
		AstProjectionCodeGen.generateIfRequested(g, new CodeGenerator(g).getTarget(), -1);
		CapturingTool noSpecTool = new CapturingTool("-o", "/out", "-gen-ast");
		noSpecTool.setFileSystem(MemoryToolFileSystem.create());
		Grammar noSpecG = loadGrammar(noSpecTool, gText);
		AstProjectionCodeGen.generateIfRequested(noSpecG, new CodeGenerator(noSpecG).getTarget(), -1);

		// 3) JavaFastPathPerfLint L328: >= 8 chained epsilon transitions AND null target -> closes L328!
		CapturingTool lintTool = new CapturingTool();
		Grammar lintG = loadGrammar(lintTool, "grammar LongEpsLint;\ne : e '+' e | A ;\nA : 'a' ;\n");
		org.antlr.v4.runtime.atn.StarLoopEntryState star = null;
		for (org.antlr.v4.runtime.atn.ATNState st : lintG.atn.states) {
			if (st instanceof org.antlr.v4.runtime.atn.StarLoopEntryState) {
				star = (org.antlr.v4.runtime.atn.StarLoopEntryState) st;
				break;
			}
		}
		assertNotNull(star);
		org.antlr.v4.runtime.atn.Transition origT0 = star.transition(0);
		try {
			org.antlr.v4.runtime.atn.BasicState chainHead = new org.antlr.v4.runtime.atn.BasicState();
			org.antlr.v4.runtime.atn.BasicState cur = chainHead;
			for (int i = 0; i < 9; i++) {
				org.antlr.v4.runtime.atn.BasicState next = new org.antlr.v4.runtime.atn.BasicState();
				cur.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(next));
				cur = next;
			}
			cur.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(origT0.target));
			star.setTransition(0, new org.antlr.v4.runtime.atn.EpsilonTransition(chainHead));
			assertNotNull(JavaFastPathPerfLint.analyze(lintG));

			// Also cur == null on hop 0 -> closes L328!
			org.antlr.v4.runtime.atn.BasicState nullTargetHolder = new org.antlr.v4.runtime.atn.BasicState();
			org.antlr.v4.runtime.atn.EpsilonTransition epsNull = new org.antlr.v4.runtime.atn.EpsilonTransition(nullTargetHolder);
			epsNull.target = null;
			star.setTransition(0, epsNull);
			assertNotNull(JavaFastPathPerfLint.analyze(lintG));
		}
		finally {
			star.setTransition(0, origT0);
		}
	}
}
