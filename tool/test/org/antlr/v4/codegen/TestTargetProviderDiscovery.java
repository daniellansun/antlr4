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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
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
		try (URLClassLoader okCl = new URLClassLoader(new URL[] { okDir.toURI().toURL() }, null)) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> res =
				TargetProviderDiscovery.inspectServiceResources(okCl);
			assertNotNull("Built-in-only directory loader should match fast path", res);
			assertSame(JavaTargetProvider.class, res.get(CodeGenerator.DEFAULT_LANGUAGE).get());
		}

		// 2. Directory without service entry alone fails closed (foundBuiltIn == false)
		File emptyDir = tmp.newFolder("cp_empty_dir");
		try (URLClassLoader emptyCl = new URLClassLoader(new URL[] { emptyDir.toURI().toURL() }, null)) {
			assertNull(TargetProviderDiscovery.inspectServiceResources(emptyCl));
		}

		// 3. Combined emptyDir + okDir succeeds
		try (URLClassLoader combCl = new URLClassLoader(
				new URL[] { emptyDir.toURI().toURL(), okDir.toURI().toURL() }, null)) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> combined =
				TargetProviderDiscovery.inspectServiceResources(combCl);
			assertNotNull(combined);
			assertSame(JavaTargetProvider.class, combined.get(CodeGenerator.DEFAULT_LANGUAGE).get());
		}

		// 4. Directory with custom provider fails closed
		File customDir = tmp.newFolder("cp_custom_dir");
		File customSvc = new File(customDir, "META-INF/services");
		assertTrue(customSvc.mkdirs());
		Files.write(new File(customSvc, "org.antlr.v4.codegen.TargetProvider").toPath(),
			(TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\ncom.example.CustomTargetProvider\n")
				.getBytes(StandardCharsets.UTF_8));
		try (URLClassLoader customSpiCl = new URLClassLoader(new URL[] { customDir.toURI().toURL() }, null)) {
			assertNull(TargetProviderDiscovery.inspectServiceResources(customSpiCl));
		}

		// 5. JAR with built-in provider matches fast path
		File okJar = new File(tmp.getRoot(), "builtin.jar");
		writeJar(okJar, "Manifest-Version: 1.0\r\nMain-Class: org.antlr.v4.Tool\r\n",
			TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\n");
		try (URLClassLoader jarCl = new URLClassLoader(new URL[] { okJar.toURI().toURL() }, null)) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> jarRes =
				TargetProviderDiscovery.inspectServiceResources(jarCl);
			assertNotNull(jarRes);
			assertSame(JavaTargetProvider.class, jarRes.get(CodeGenerator.DEFAULT_LANGUAGE).get());
		}
		assertTrue("Inspected JAR must not retain cached JarURLConnection handles after close", okJar.delete());

		// 6. Non-file/jar protocol URL (e.g., jrt: or custom handler), null URL, and setUseCaches(false) guard
		byte[] buf = new byte[128];
		assertEquals(-1, TargetProviderDiscovery.inspectServiceUrl(null, buf));
		final boolean[] usedCaches = new boolean[] { true };
		URL cacheProbe = new URL("file", "", -1, "/synthetic/META-INF/services/org.antlr.v4.codegen.TargetProvider",
			new URLStreamHandler() {
				@Override
				protected URLConnection openConnection(URL u) {
					return new URLConnection(u) {
						@Override public void connect() { }
						@Override public InputStream getInputStream() {
							usedCaches[0] = getUseCaches();
							return new ByteArrayInputStream(
								TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS.getBytes(StandardCharsets.UTF_8));
						}
					};
				}
			});
		assertEquals(1, TargetProviderDiscovery.inspectServiceUrl(cacheProbe, buf));
		assertFalse("inspectServiceUrl must disable URLConnection caches to avoid Windows JAR locks", usedCaches[0]);
		URL jrtLike = new URL("jrt", "", -1, "/mod/META-INF/services/org.antlr.v4.codegen.TargetProvider",
			new URLStreamHandler() {
				@Override
				protected URLConnection openConnection(URL u) {
					return new URLConnection(u) {
						@Override public void connect() { }
						@Override public InputStream getInputStream() {
							return new ByteArrayInputStream(
								TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS.getBytes(StandardCharsets.UTF_8));
						}
					};
				}
			});
		assertEquals(-1, TargetProviderDiscovery.inspectServiceUrl(jrtLike, buf));

		// 7. Exceeding MAX_SERVICE_RESOURCES cap fails closed
		final URL okSvcUrl = new File(svcDir, "org.antlr.v4.codegen.TargetProvider").toURI().toURL();
		ClassLoader tooManyUrlsCl = new ClassLoader(null) {
			@Override
			public Enumeration<URL> getResources(String name) {
				List<URL> list = Collections.nCopies(TargetProviderDiscovery.MAX_SERVICE_RESOURCES + 1, okSvcUrl);
				return Collections.enumeration(list);
			}
		};
		assertNull(TargetProviderDiscovery.inspectServiceResources(tooManyUrlsCl));

		// 8. Oversized service resource (> MAX_SPI_BYTES) and IOException fail closed
		File bigDir = tmp.newFolder("cp_big_dir");
		File bigSvc = new File(bigDir, TargetProviderDiscovery.SERVICE_RESOURCE);
		assertTrue(bigSvc.getParentFile().mkdirs());
		byte[] oversized = new byte[TargetProviderDiscovery.MAX_SPI_BYTES + 16];
		Arrays.fill(oversized, (byte) '#');
		Files.write(bigSvc.toPath(), oversized);
		assertEquals(-1, TargetProviderDiscovery.inspectServiceUrl(bigSvc.toURI().toURL(), new byte[512]));

		ClassLoader ioFailCl = new ClassLoader(null) {
			@Override
			public Enumeration<URL> getResources(String name) throws IOException {
				throw new IOException("simulated resource read failure");
			}
		};
		assertNull(TargetProviderDiscovery.inspectServiceResources(ioFailCl));

		// 9. Custom / null ClassLoader fails closed in tryDiscoverBuiltInOnly and still works via discover()
		ClassLoader customCl = new ClassLoader(CodeGenerator.class.getClassLoader()) { };
		assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(null));
		assertNull(TargetProviderDiscovery.tryDiscoverBuiltInOnly(customCl));
		assertTrue(TargetProviderDiscovery.isStandardAppLoaderName("sun.misc.Launcher$AppClassLoader"));
		assertTrue(TargetProviderDiscovery.isStandardAppLoaderName("jdk.internal.loader.ClassLoaders$AppClassLoader"));
		assertFalse(TargetProviderDiscovery.isStandardAppLoaderName("com.example.CustomClassLoader"));
		Map<String, WeakReference<Class<? extends TargetProvider>>> viaFallback = TargetProviderDiscovery.discover(customCl);
		assertSame(JavaTargetProvider.class, viaFallback.get(CodeGenerator.DEFAULT_LANGUAGE).get());

		// 10. ServiceLoaderFallback stops cleanly after MAX_CONSECUTIVE_SPI_ERRORS broken entries
		File brokenDir = tmp.newFolder("cp_broken_spi");
		File brokenSvc = new File(brokenDir, TargetProviderDiscovery.SERVICE_RESOURCE);
		assertTrue(brokenSvc.getParentFile().mkdirs());
		StringBuilder badLines = new StringBuilder();
		for (int i = 0; i < 20; i++) {
			badLines.append("com.example.nonexistent.BrokenProvider").append(i).append('\n');
		}
		Files.write(brokenSvc.toPath(), badLines.toString().getBytes(StandardCharsets.UTF_8));
		try (URLClassLoader brokenCl = new URLClassLoader(new URL[] { brokenDir.toURI().toURL() }, null)) {
			assertTrue(TargetProviderDiscovery.discover(brokenCl).isEmpty());
		}
	}

	@Test
	public void testCodeGeneratorJavaTargetAndTargetSupportEdgeGuards() throws Exception {
		List<org.antlr.v4.tool.ANTLRMessage> errors = new ArrayList<org.antlr.v4.tool.ANTLRMessage>();
		Map<String, String> written = new java.util.LinkedHashMap<String, String>();
		Tool memTool = CodegenTestSupport.memoryTool(written, errors);
		Grammar g = CodegenTestSupport.parseAndProcess(memTool, "grammar CgEdge; s : A 'x' ; A : 'a' ;");

		// CodeGenerator: unknown language -> target == null -> UnsupportedOperationException in walk & writeVocabFile
		CodeGenerator noTargetGen = new CodeGenerator(memTool, g, "NoSuchLanguage");
		assertNull(noTargetGen.getTarget());
		org.junit.Assert.assertThrows(UnsupportedOperationException.class, () -> noTargetGen.generateParser());
		org.junit.Assert.assertThrows(UnsupportedOperationException.class, () -> noTargetGen.writeVocabFile());
		try {
			CodegenTestSupport.invoke(noTargetGen, "walk",
				new Class<?>[]{org.antlr.v4.codegen.model.OutputModelObject.class, boolean.class},
				new org.antlr.v4.codegen.model.OutputModelObject(null) { }, Boolean.FALSE);
			org.junit.Assert.fail("Expected UnsupportedOperationException from walk() with null target");
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof UnsupportedOperationException);
		}

		// CodeGenerator: writeVocabFile via direct path & subclass path with non-user token type in stringLiteralToTypeMap
		g.stringLiteralToTypeMap.put("'<EOF>'", Integer.valueOf(org.antlr.v4.runtime.Token.EOF));
		new CodeGenerator(g).writeVocabFile();
		assertNotNull(written.get("CgEdge.tokens"));
		assertFalse(written.get("CgEdge.tokens").contains("<EOF>"));
		written.clear();
		CodeGenerator subGen = new CodeGenerator(g) { };
		subGen.writeVocabFile();
		assertNotNull(written.get("CgEdge.tokens"));
		assertFalse(written.get("CgEdge.tokens").contains("<EOF>"));
		g.stringLiteralToTypeMap.remove("'<EOF>'");

		// JavaTarget: encodeIntAsCharEscape & appendIntAsCharEscape out-of-range, unclosed/invalid unicode escapes, null g.tool feature flags
		org.antlr.v4.codegen.target.JavaTarget jt = new org.antlr.v4.codegen.target.JavaTarget(new CodeGenerator(g));
		org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> jt.encodeIntAsCharEscape(-1));
		org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> jt.encodeIntAsCharEscape(0x10000));
		org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> jt.appendIntAsCharEscape(new StringBuilder(), -1));
		org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> jt.appendIntAsCharEscape(new StringBuilder(), 0x10000));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(null, "'\\u{1234'", true));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(null, "'\\u{110000}'", true));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(null, "'\\u{ZZZZ}'", true));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(null, "'\\u12'", true));
		assertTrue(jt.shouldUseUnicodeEscapeForCodePointInDoubleQuotedString(0x01));
		assertFalse(jt.shouldUseUnicodeEscapeForCodePointInDoubleQuotedString('A'));

		Tool savedTool = g.tool;
		try {
			CodegenTestSupport.setField(g, "tool", null);
			assertFalse(jt.supportsFlatCst());
			assertFalse(jt.supportsStaticLexerDfa());
			assertFalse(jt.supportsStaticParserDfa());
		}
		finally {
			CodegenTestSupport.setField(g, "tool", savedTool);
		}

		// JavaTargetSupport.reportInvalidAccessLevel: null g, null tool, grammar option vs cmdLine option vs missing token
		Class<?> supportCls = Class.forName("org.antlr.v4.codegen.target.JavaTargetSupport");
		Class<?>[] sig = new Class<?>[] { org.antlr.v4.codegen.target.JavaTarget.class, Grammar.class, String.class };
		CodegenTestSupport.invokeStatic(supportCls, "reportInvalidAccessLevel", sig, jt, null, "bad");
		try {
			CodegenTestSupport.setField(g, "tool", null);
			CodegenTestSupport.invokeStatic(supportCls, "reportInvalidAccessLevel", sig, jt, g, "bad");
		}
		finally {
			CodegenTestSupport.setField(g, "tool", savedTool);
		}
		errors.clear();
		CodegenTestSupport.invokeStatic(supportCls, "reportInvalidAccessLevel", sig, jt, g, "bad");
		assertEquals(1, errors.size());
		errors.clear();
		g.ast.cmdLineOptions = Collections.singletonMap("accessLevel", "bad");
		CodegenTestSupport.invokeStatic(supportCls, "reportInvalidAccessLevel", sig, jt, g, "bad");
		assertEquals(1, errors.size());
		g.ast.cmdLineOptions = null;

		Grammar optG = CodegenTestSupport.parseAndProcess(memTool,
			"grammar AccessOpt; options { accessLevel = private; } s : A ; A : 'a' ;");
		errors.clear();
		CodegenTestSupport.invokeStatic(supportCls, "reportInvalidAccessLevel", sig,
			new org.antlr.v4.codegen.target.JavaTarget(new CodeGenerator(optG)), optG, "private");
		assertEquals(1, errors.size());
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
