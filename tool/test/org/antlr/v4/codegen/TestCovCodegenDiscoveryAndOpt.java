/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link TargetProviderDiscovery},
 * {@link BoundedLL2Optimizer}, and remaining edge branches in
 * {@link FlatCstBroadEligibilityHelper}.
 */
public class TestCovCodegenDiscoveryAndOpt {

	private static final class BuiltModel {
		final Tool tool;
		final Grammar g;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, Grammar g, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.g = g;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel buildModel(String grammarText, String... extraArgs) {
		Tool tool = new Tool(extraArgs);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, g, pf, file);
	}

	private static void writeZip(File file, Map<String, byte[]> entries) throws IOException {
		try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(file))) {
			for (Map.Entry<String, byte[]> e : entries.entrySet()) {
				zos.putNextEntry(new ZipEntry(e.getKey()));
				zos.write(e.getValue());
				zos.closeEntry();
			}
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

	@Test
	public void testTargetProviderDiscoveryClasspathJarAndFallback() throws Exception {
		// Null/empty/wildcard/empty-segment/over-cap classpath fail-closed checks
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(null));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(""));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly("a" + File.pathSeparator + File.pathSeparator + "b"));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly("/tmp/*"));
		StringBuilder overCap = new StringBuilder();
		for (int i = 0; i <= TargetProviderDiscovery.MAX_FAST_CLASSPATH_ENTRIES; i++) {
			if (i > 0) overCap.append(File.pathSeparator);
			overCap.append("/no/entry_").append(i);
		}
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(overCap.toString()));

		// Non-standard / null classloader
		assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(null));

		// Manifest Class-Path header detector & service file parser edge cases
		assertTrue(TargetProviderDiscovery.hasManifestClassPathHeader(
			"Manifest-Version: 1.0\r\nClass-Path: extra.jar\r\n".getBytes(StandardCharsets.UTF_8)));
		assertTrue(TargetProviderDiscovery.hasManifestClassPathHeader(
			"CLASS-PATH: a.jar\n".getBytes(StandardCharsets.UTF_8)));
		assertFalse(TargetProviderDiscovery.hasManifestClassPathHeader(
			"Manifest-Version: 1.0\nMain-Class: org.antlr.v4.Tool\n".getBytes(StandardCharsets.UTF_8)));

		assertEquals(0, TargetProviderDiscovery.parseServiceFile(
			"   \n# comment only\r\n".getBytes(StandardCharsets.UTF_8)));
		assertEquals(1, TargetProviderDiscovery.parseServiceFile(
			("  " + TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "  # inline comment\r\n")
				.getBytes(StandardCharsets.UTF_8)));
		assertEquals(-1, TargetProviderDiscovery.parseServiceFile(
			(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\ncom.example.CustomTargetProvider\n")
				.getBytes(StandardCharsets.UTF_8)));

		Path tmpDir = Files.createTempDirectory("tpd-cov");
		try {
			// Directory without service file -> foundBuiltIn=false -> null
			Path emptyDir = tmpDir.resolve("emptyDir");
			Files.createDirectories(emptyDir);
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(emptyDir.toString()));

			// Non-existent entry -> fail-closed null
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(tmpDir.resolve("nope").toString()));

			// Directory with built-in-only service file -> succeeds with Java singleton!
			Path goodDir = tmpDir.resolve("goodDir");
			Path svcFile = goodDir.resolve(TargetProviderDiscovery.SERVICE_RESOURCE);
			Files.createDirectories(svcFile.getParent());
			Files.write(svcFile,
				("# comment\n" + TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n")
					.getBytes(StandardCharsets.UTF_8));
			Map<String, WeakReference<Class<? extends TargetProvider>>> res =
				TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(
					emptyDir.toString() + File.pathSeparator + goodDir.toString());
			assertNotNull(res);
			assertTrue(res.containsKey(CodeGenerator.DEFAULT_LANGUAGE));

			// Directory where service entry is a directory -> fail-closed
			Path dirSvc = tmpDir.resolve("dirSvc");
			Files.createDirectories(dirSvc.resolve(TargetProviderDiscovery.SERVICE_RESOURCE));
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(dirSvc.toString()));

			// Directory with foreign provider -> fail-closed
			Path foreignDir = tmpDir.resolve("foreignDir");
			Path foreignSvc = foreignDir.resolve(TargetProviderDiscovery.SERVICE_RESOURCE);
			Files.createDirectories(foreignSvc.getParent());
			Files.write(foreignSvc, "com.example.OtherProvider\n".getBytes(StandardCharsets.UTF_8));
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(foreignDir.toString()));

			// Directory with oversized service file (>65536 bytes) -> fail-closed
			Path bigDir = tmpDir.resolve("bigDir");
			Path bigSvc = bigDir.resolve(TargetProviderDiscovery.SERVICE_RESOURCE);
			Files.createDirectories(bigSvc.getParent());
			byte[] oversized = new byte[70000];
			Arrays.fill(oversized, (byte) '#');
			Files.write(bigSvc, oversized);
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(bigDir.toString()));

			// JAR with valid manifest (no Class-Path) + built-in service -> succeeds!
			File okJar = tmpDir.resolve("ok.jar").toFile();
			Map<String, byte[]> okEntries = new java.util.LinkedHashMap<String, byte[]>();
			okEntries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n".getBytes(StandardCharsets.UTF_8));
			okEntries.put(TargetProviderDiscovery.SERVICE_RESOURCE,
				(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n").getBytes(StandardCharsets.UTF_8));
			writeZip(okJar, okEntries);
			Map<String, WeakReference<Class<? extends TargetProvider>>> jarRes =
				TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(okJar.getAbsolutePath());
			assertNotNull(jarRes);
			assertTrue(jarRes.containsKey(CodeGenerator.DEFAULT_LANGUAGE));

			// JAR with no service entry alongside okJar -> still succeeds!
			File plainJar = tmpDir.resolve("plain.jar").toFile();
			writeZip(plainJar, Collections.singletonMap("a.txt", "hi".getBytes(StandardCharsets.UTF_8)));
			assertNotNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(
				plainJar.getAbsolutePath() + File.pathSeparator + okJar.getAbsolutePath()));

			// JAR with Manifest Class-Path -> fail-closed
			File cpJar = tmpDir.resolve("cp.jar").toFile();
			Map<String, byte[]> cpEntries = new java.util.LinkedHashMap<String, byte[]>();
			cpEntries.put("META-INF/MANIFEST.MF",
				"Manifest-Version: 1.0\r\nClass-Path: other.jar\r\n".getBytes(StandardCharsets.UTF_8));
			cpEntries.put(TargetProviderDiscovery.SERVICE_RESOURCE,
				(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n").getBytes(StandardCharsets.UTF_8));
			writeZip(cpJar, cpEntries);
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(cpJar.getAbsolutePath()));

			// JAR with oversized manifest -> fail-closed
			File bigManifestJar = tmpDir.resolve("bigm.jar").toFile();
			writeZip(bigManifestJar, Collections.singletonMap("META-INF/MANIFEST.MF", oversized));
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(bigManifestJar.getAbsolutePath()));

			// JAR with oversized service file -> fail-closed
			File bigSvcJar = tmpDir.resolve("bigs.jar").toFile();
			writeZip(bigSvcJar, Collections.singletonMap(TargetProviderDiscovery.SERVICE_RESOURCE, oversized));
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(bigSvcJar.getAbsolutePath()));

			// Corrupt non-zip file -> IOException fail-closed
			File corrupt = tmpDir.resolve("corrupt.jar").toFile();
			Files.write(corrupt.toPath(), "not a zip".getBytes(StandardCharsets.UTF_8));
			assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(corrupt.getAbsolutePath()));

			// ServiceLoaderFallback via isolated URLClassLoader with broken + valid provider
			Path badSpiDir = tmpDir.resolve("badSpi");
			Path badSpiFile = badSpiDir.resolve(TargetProviderDiscovery.SERVICE_RESOURCE);
			Files.createDirectories(badSpiFile.getParent());
			Files.write(badSpiFile,
				("org.antlr.v4.codegen.NonExistentProviderClass\n" +
				 TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n").getBytes(StandardCharsets.UTF_8));
			try (URLClassLoader customCl = new URLClassLoader(
					new URL[] { badSpiDir.toUri().toURL() },
					CodeGenerator.class.getClassLoader())) {
				assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(customCl));
				Map<String, WeakReference<Class<? extends TargetProvider>>> fallbackRes =
					TargetProviderDiscovery.discover(customCl);
				assertNotNull(fallbackRes);
				assertTrue(fallbackRes.containsKey(CodeGenerator.DEFAULT_LANGUAGE));
			}

			// Isolated URLClassLoader with no parent -> emptyMap fallback path
			try (URLClassLoader emptyCl = new URLClassLoader(new URL[] { emptyDir.toUri().toURL() }, null)) {
				Map<String, WeakReference<Class<? extends TargetProvider>>> emptyRes =
					TargetProviderDiscovery.discover(emptyCl);
				assertTrue(emptyRes.isEmpty());
			}
		}
		finally {
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testBoundedLl2OptimizerGuardsMaskArmsAndResidualCases() {
		// Null / force_atn / superClass early-exit guards
		BoundedLL2Optimizer.optimize(null, null, null);
		BuiltModel forceAtn = buildModel("grammar ForceAtn; r : A B | A C ; A : 'a'; B : 'b'; C : 'c';", "-Xforce-atn");
		BoundedLL2Optimizer.optimize(forceAtn.file.parser.funcs.get(0), forceAtn.factory, forceAtn.g);
		assertNull(forceAtn.file.parser.funcs.get(0).directLl2Switches);

		BuiltModel superCls = buildModel(
			"grammar SuperCls; options { superClass = org.antlr.v4.runtime.Parser; } r : A B | A C ; A:'a'; B:'b'; C:'c';");
		BoundedLL2Optimizer.optimize(superCls.file.parser.funcs.get(0), superCls.factory, superCls.g);
		assertNull(superCls.file.parser.funcs.get(0).directLl2Switches);

		// Grammar exercising:
		// 1) @members mentioning _ll2Predict_0 (forces allocateHelperName collision suffix!)
		// 2) non-greedy optional & star (rejected by isStructuralCandidate)
		// 3) 2-alt greedy StarBlock single-alt fast-exit (small chosen alt 2 AND large directMaskCases)
		// 4) Residual k>2 collision with <2 unique non-EOF (SKIP) and >=2 unique non-EOF (mask-assisted arm)
		// 5) Two large inner arms (>MAX_SMALL_INNER_ARM_TOKENS) cleanly rejected
		StringBuilder tokDefs = new StringBuilder();
		for (int i = 0; i < 27; i++) {
			tokDefs.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String gText =
			"grammar Ll2Deep;\n" +
			"@members { int _ll2Predict_0() { return 0; } }\n" +
			"start : collideName ngRule fastExitSmall fastExitMask residualSkip residualAccept twoLarge ;\n" +
			"collideName : T0 T1 | T0 T2 | T3 ;\n" +
			"ngRule : (T0 T1 | T0 T2)*? (T3 T4)? T5 ;\n" +
			"fastExitSmall : (T0 T1)* (T0 T2 | T3) ;\n" +
			"fastExitMask : (T0 T1)* (T0 T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13) ;\n" +
			"residualSkip : T0 T1 T2 | T0 T1 T3 ;\n" +
			"residualAccept : T0 (T1 T2 | T3 | T4) | T0 (T1 T5 | T6 | T7) | T8 ;\n" +
			"twoLarge : T0 (T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13) " +
			"         | T0 (T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25) ;\n" +
			tokDefs;

		BuiltModel m = buildModel(gText, "-bounded-ll2");
		Target target = m.factory.getTarget();
		RuleFunction collideRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("collideName".equals(rf.name)) {
				collideRf = rf;
			}
		}
		assertNotNull(collideRf);
		assertNotNull(collideRf.directLl2Switches);
		assertFalse(collideRf.directLl2Switches.isEmpty());
		// Verify _ll2Predict_0 was avoided if decision 0 was in collideName or any helper name avoids collision
		for (RuleFunction rf : m.file.parser.funcs) {
			if (rf.directLl2Switches != null) {
				for (org.antlr.v4.codegen.model.DirectLL2Switch sw : rf.directLl2Switches) {
					assertFalse("_ll2Predict_0".equals(sw.helperName));
				}
			}
		}

		// Direct analyzeStrongSll2 calls across residualSkip, residualAccept, twoLarge, fastExitMask
		for (Rule r : m.g.rules.values()) {
			for (DecisionState ds : m.g.atn.decisionToState) {
				if (ds != null && ds.ruleIndex == r.index && ds.getNumberOfTransitions() >= 2) {
					BoundedLL2Optimizer.AnalysisResult res = BoundedLL2Optimizer.analyzeStrongSll2(
						m.factory, m.g, ds, target,
						BoundedLL2Lookahead.buildSyntheticEmptyActionRules(m.g), true);
					if ("twoLarge".equals(r.name)) {
						assertNull("Two large inner arms (>10 each) must be rejected", res);
					}
				}
			}
		}

		// tryBuildMaskCase with EOF + valid tokens, with only EOF (null), with invalid token (null)
		IntervalSet withEof = IntervalSet.of(Token.EOF);
		withEof.add(m.g.getTokenType("T0"));
		withEof.add(m.g.getTokenType("T1"));
		DirectLL2Switch.MaskCase mc = BoundedLL2Optimizer.tryBuildMaskCase(m.factory, withEof, 2, "_la");
		assertNotNull(mc);
		assertTrue(mc.includeEof);
		assertTrue(BoundedLL2Optimizer.estimateMaskCaseBytes(mc) > 10);

		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, IntervalSet.of(Token.EOF), 1, "_la"));
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, IntervalSet.of(-2), 1, "_la"));
		assertNull(BoundedLL2Optimizer.toTokenNames(m.g, target, IntervalSet.of(-2)));

		// estimateSwitchBytes: empty, dense tableswitch, sparse lookupswitch
		assertEquals(0, BoundedLL2Optimizer.estimateSwitchBytes(new IntervalSet()));
		IntervalSet dense = IntervalSet.of(1, 5);
		assertEquals(20 + 4 * 5, BoundedLL2Optimizer.estimateSwitchBytes(dense));
		IntervalSet sparse = IntervalSet.of(1);
		sparse.add(100);
		assertEquals(16 + 8 * 2, BoundedLL2Optimizer.estimateSwitchBytes(sparse));
	}

	@Test
	public void testFlatCstBroadEligibilityEdgeBranches() {
		// Grammar exercising:
		// - rule with throws clause (ineligible direct, candidate island)
		// - rule with @init / finally / catch inspecting getParent / _parentctx / (Context) (unsafe island!)
		// - transitive caller of unsafe island (ineligible island!)
		// - rule with ctx-dependent semantic predicate
		// - rule with reserved local name (_p)
		// - rule with $r.text (ruleRefsInActions)
		// - rule whose name+"Flat" already exists in grammar (cannot be entry, still worker)
		// - left-recursive rule with left-recursive rule ref label
		// - semantic predicate referencing _ctx / $
		String gText =
			"grammar BroadEdges;\n" +
			"root : okRule throwsRule safeIsland ;\n" +
			"okRule : ID ;\n" +
			"okRuleFlat : ID ;\n" +
			"throwsRule throws RuntimeException : ID ;\n" +
			"safeIsland locals [int _p] : ID ;\n" +
			"badParentInit @init { Object p = getParent(); } : ID ;\n" +
			"badParentFinally : ID ; finally { Object p = _parentctx; }\n" +
			"badParentCatch : ID ; catch [RecognitionException re] { Object p = (RootContext) _ctx; }\n" +
			"callsBadParent : badParentInit badParentFinally badParentCatch ;\n" +
			"ruleRefAct : r=okRule { String s = $r.text; } ;\n" +
			"ctxPred locals [int x] : {$x > 0}? ID ;\n" +
			"ctxDirectPred : {_ctx != null}? ID ;\n" +
			"lrLabeled : a=lrLabeled '+' ID | ID ;\n" +
			"ID : [a-z]+ ;\n";

		BuiltModel m = buildModel(gText, "-flat-cst");
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
		assertTrue(plan.hasAnyEntry());
		assertTrue(plan.entryEligible.contains("root"));
		assertFalse("okRuleFlat collision prevents okRule entry", plan.entryEligible.contains("okRule"));
		assertTrue("throwsRule is parent-safe island", plan.bridgeableIslands.contains("throwsRule"));
		assertTrue("safeIsland is parent-safe island", plan.bridgeableIslands.contains("safeIsland"));
		assertFalse("badParentInit inspects getParent()", plan.bridgeableIslands.contains("badParentInit"));
		assertFalse("badParentFinally inspects _parentctx", plan.bridgeableIslands.contains("badParentFinally"));
		assertFalse("badParentCatch casts Context)", plan.bridgeableIslands.contains("badParentCatch"));
		assertFalse("callsBadParent transitively inspects parent", plan.bridgeableIslands.contains("callsBadParent"));
		assertFalse("ruleRefAct has ruleRefsInActions", plan.directEligible.contains("ruleRefAct"));
		assertFalse("ctxPred has ctx-dep predicate", plan.directEligible.contains("ctxPred"));
		assertFalse("ctxDirectPred references _ctx", plan.directEligible.contains("ctxDirectPred"));
	}
}
