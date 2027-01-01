/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link TargetProviderDiscovery} fail-closed classpath scanning
 * ({@code C5.1}) and {@link RuleFunction#getDeclsForAllElements(List)} BFS
 * order, {@code PredAST} pruning, and subclass-override safety ({@code C6}).
 */
public class TestTargetProviderDiscovery {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testTargetProviderDiscoveryFastPathAndFailClosedGuards() throws Exception {
		// 1. Directory with built-in JavaTargetProvider only (plus comments & whitespace)
		File okDir = tmp.newFolder("cp_ok_dir");
		File svcDir = new File(okDir, "META-INF/services");
		assertTrue(svcDir.mkdirs());
		Files.write(new File(svcDir, "org.antlr.v4.codegen.TargetProvider").toPath(),
			("# built-in provider\n  \n  " + TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "  # trailing\r\n")
				.getBytes(StandardCharsets.UTF_8));
		Map<String, WeakReference<Class<? extends TargetProvider>>> res =
			TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(okDir.getAbsolutePath());
		assertNotNull("Built-in-only directory classpath should match fast path", res);
		assertSame(JavaTargetProvider.class, res.get(CodeGenerator.DEFAULT_LANGUAGE).get());

		// 2. Directory without service entry alone fails closed (foundBuiltIn == false)
		File emptyDir = tmp.newFolder("cp_empty_dir");
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(emptyDir.getAbsolutePath()));

		// 3. Combined emptyDir + okDir succeeds
		String combinedCp = emptyDir.getAbsolutePath() + File.pathSeparator + okDir.getAbsolutePath();
		Map<String, WeakReference<Class<? extends TargetProvider>>> combined =
			TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(combinedCp);
		assertNotNull(combined);
		assertSame(JavaTargetProvider.class, combined.get(CodeGenerator.DEFAULT_LANGUAGE).get());

		// 4. Directory with custom provider fails closed
		File customDir = tmp.newFolder("cp_custom_dir");
		File customSvc = new File(customDir, "META-INF/services");
		assertTrue(customSvc.mkdirs());
		Files.write(new File(customSvc, "org.antlr.v4.codegen.TargetProvider").toPath(),
			(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\ncom.example.CustomTargetProvider\n")
				.getBytes(StandardCharsets.UTF_8));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(customDir.getAbsolutePath()));

		// 5. JAR with built-in provider and normal manifest matches fast path
		File okJar = new File(tmp.getRoot(), "builtin.jar");
		writeJar(okJar, "Manifest-Version: 1.0\r\nMain-Class: org.antlr.v4.Tool\r\n",
			TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n");
		Map<String, WeakReference<Class<? extends TargetProvider>>> jarRes =
			TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(okJar.getAbsolutePath());
		assertNotNull(jarRes);
		assertSame(JavaTargetProvider.class, jarRes.get(CodeGenerator.DEFAULT_LANGUAGE).get());

		// 6. JAR with Class-Path manifest attribute (any case) fails closed
		File cpJar = new File(tmp.getRoot(), "with-classpath.jar");
		writeJar(cpJar, "Manifest-Version: 1.0\r\nclass-path: extra.jar\r\n",
			TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n");
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(cpJar.getAbsolutePath()));
		assertTrue(TargetProviderDiscovery.hasManifestClassPathHeader("Class-Path: a.jar\n".getBytes(StandardCharsets.UTF_8)));
		assertTrue(TargetProviderDiscovery.hasManifestClassPathHeader("Foo: 1\r\nCLASS-PATH: b.jar".getBytes(StandardCharsets.UTF_8)));
		assertFalse(TargetProviderDiscovery.hasManifestClassPathHeader("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8)));

		// 7. Wildcards, empty, missing, and > 16 classpath entries fail closed
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(null));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(""));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(okDir.getAbsolutePath() + File.pathSeparator));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(okDir.getAbsolutePath() + "/*"));
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(new File(tmp.getRoot(), "missing.jar").getAbsolutePath()));
		StringBuilder tooMany = new StringBuilder(okDir.getAbsolutePath());
		for (int i = 0; i < TargetProviderDiscovery.MAX_FAST_CLASSPATH_ENTRIES; i++) {
			tooMany.append(File.pathSeparator).append(emptyDir.getAbsolutePath());
		}
		assertNull(TargetProviderDiscovery.tryScanClasspathForBuiltInOnly(tooMany.toString()));

		// 8. Custom / null ClassLoader fails closed in tryDiscoverBuiltInOnly and still works via discover()
		ClassLoader customCl = new ClassLoader(CodeGenerator.class.getClassLoader()) { };
		assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(null));
		assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(customCl));
		Map<String, WeakReference<Class<? extends TargetProvider>>> viaFallback = TargetProviderDiscovery.discover(customCl);
		assertSame(JavaTargetProvider.class, viaFallback.get(CodeGenerator.DEFAULT_LANGUAGE).get());
	}

	@Test
	public void testRuleFunctionGetDeclsForAllElementsOrderPredPruningAndSubclassSafety() throws Exception {
		File gFile = new File(tmp.newFolder("rf_g"), "DeclOrder.g4");
		Files.write(gFile.toPath(), (
			"grammar DeclOrder;\n" +
			"s : {true}? a b a ID 'kw' ID b\n" +
			"  | b a ID\n" +
			"  ;\n" +
			"a : ID ;\n" +
			"b : INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n"
		).getBytes(StandardCharsets.UTF_8));
		Grammar g = new Tool().loadGrammar(gFile.getAbsolutePath());
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);

		org.antlr.v4.tool.Rule sRule = g.getRule("s");
		List<AltAST> alts = g.getUnlabeledAlternatives(sRule.ast);
		RuleFunction rf = new RuleFunction(pf, sRule);
		Set<Decl> decls = rf.getDeclsForAllElements(alts);
		List<String> names = new ArrayList<String>();
		for (Decl d : decls) {
			names.add(d.getClass().getSimpleName() + ":" + d.name);
		}
		// Exact BFS order: a (list), b (list), ID (list); 'kw' is auto T__ and excluded, {true}? PredAST excluded.
		assertEquals(6, names.size());
		assertEquals("ContextRuleListGetterDecl:a", names.get(0));
		assertEquals("ContextRuleListIndexedGetterDecl:a", names.get(1));
		assertEquals("ContextRuleListGetterDecl:b", names.get(2));
		assertEquals("ContextRuleListIndexedGetterDecl:b", names.get(3));
		assertEquals("ContextTokenListGetterDecl:ID", names.get(4));
		assertEquals("ContextTokenListIndexedGetterDecl:ID", names.get(5));

		// Custom subclass overriding getDeclForAltElement must still receive every element call (no dedup skip).
		final int[] calls = new int[1];
		RuleFunction sub = new RuleFunction(pf, sRule) {
			@Override
			public List<Decl> getDeclForAltElement(GrammarAST t, String refLabelName, boolean needList, boolean optional) {
				calls[0]++;
				return super.getDeclForAltElement(t, refLabelName, needList, optional);
			}
		};
		Set<Decl> subDecls = sub.getDeclsForAllElements(alts);
		assertEquals(decls, subDecls);
		assertTrue("Subclass override should see every ref occurrence, saw " + calls[0], calls[0] >= 8);
	}

	private static void writeJar(File jarFile, String manifestText, String serviceText) throws Exception {
		try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(jarFile))) {
			if (manifestText != null) {
				zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
				zos.write(manifestText.getBytes(StandardCharsets.UTF_8));
				zos.closeEntry();
			}
			if (serviceText != null) {
				zos.putNextEntry(new ZipEntry(TargetProviderDiscovery.SERVICE_RESOURCE));
				zos.write(serviceText.getBytes(StandardCharsets.UTF_8));
				zos.closeEntry();
			}
		}
	}
}
