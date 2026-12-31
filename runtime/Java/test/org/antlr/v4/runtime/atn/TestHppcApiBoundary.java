/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.*;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ConcurrentMap;
import java.util.jar.*;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Architectural guard: verifies the runtime is pure-Java (zero HPPC or shaded
 * HPPC dependencies), never exposes internal open-addressed tables or
 * third-party collections on {@code public}/{@code protected} APIs, and
 * exports JPMS {@code Automatic-Module-Name: org.antlr.antlr4.runtime}.
 */
public class TestHppcApiBoundary {

	private static final String[] HPPC_PREFIXES = {
		"com.carrotsearch.hppc",
		"org.antlr.v4.runtime.shaded.com.carrotsearch.hppc",
	};
	private static final String RUNTIME_PREFIX = "org.antlr.v4.runtime";
	private static final Class<?> OBJECT_HASH_SET_CLASS = resolveHppc("ObjectHashSet");

	@Test
	public void publicAndProtectedApisNeverExposeHppcTypes() throws Exception {
		List<Class<?>> classes = loadRuntimeClasses();
		assertTrue("expected runtime classes on classpath", !classes.isEmpty());
		List<String> violations = new ArrayList<String>();
		for (Class<?> clazz : classes) {
			String cn = clazz.getName();
			if (isExported(clazz.getModifiers())) {
				checkType("class " + cn + " extends", clazz.getGenericSuperclass(), violations);
				checkTypes("class " + cn + " implements", clazz.getGenericInterfaces(), violations);
			}
			for (Field f : clazz.getDeclaredFields()) {
				if (isExported(f.getModifiers())) {
					checkType(cn + "#" + f.getName() + " field", f.getGenericType(), violations);
				}
			}
			for (Method m : clazz.getDeclaredMethods()) {
				if (isExported(m.getModifiers())) {
					String base = cn + "#" + m.getName();
					checkType(base + " return", m.getGenericReturnType(), violations);
					checkTypes(base + " param", m.getGenericParameterTypes(), violations);
					checkTypes(base + " throws", m.getGenericExceptionTypes(), violations);
				}
			}
			for (Constructor<?> c : clazz.getDeclaredConstructors()) {
				if (isExported(c.getModifiers())) {
					checkTypes(cn + "#<init> param", c.getGenericParameterTypes(), violations);
				}
			}
		}
		if (!violations.isEmpty()) {
			fail("HPPC types leaked into public/protected API: " + violations);
		}
	}

	@Test
	public void packagePrivateHotMapsStayNonPublicAndJdkFacadesHideHppc() throws Exception {
		Class<?>[] internalTypes = {
			OpenTableBase.class, ConfigMergeTable.class, ClosureVisitedSet.class,
			FreshReturnTracker.class, FreshReturnTracker.StampedConfigTable.class,
			ZeroTokenCycleAnalyzer.class, ZeroTokenCycleAnalyzer.CallGraph.class,
			ThreadScratchPool.class, ThreadScratchPool.ThreadScratch.class,
			ClearableIntObjectHashMap.class, OpenLongHashSet.class, OpenLongObjectMap.class,
			LexerClosureBusyMap.class, ConcurrentIntIntMapView.class, PrecedenceLL1Analyzer.class,
			ATNCacheSupport.class, ATNLl1TableSupport.class, InvokingReturnStateSupport.class,
			ParserSimulatorColdSupport.class, PredicateRuntimeSymbolResolver.class,
			PredicateAllowListParser.class, ParserPredicateSupport.class,
			ATNDeserializationColdSupport.class, ATNVarint32Deserializer.class,
			ATNVarint32Serializer.class, ATNv4Deserializer.class,
			AtnAotRegistrySupport.class,
			Class.forName("org.antlr.v4.runtime.CodePointStringSupport"),
			Class.forName("org.antlr.v4.runtime.ParserErrorDispatchSupport"),
			Class.forName("org.antlr.v4.runtime.TokenListSupport"),
			Class.forName("org.antlr.v4.runtime.SoftKeywordSupport"),
			Class.forName("org.antlr.v4.runtime.FlatCstTriviaBridge"),
			Class.forName("org.antlr.v4.runtime.AtnRepairSimulator"),
			Class.forName("org.antlr.v4.runtime.AtnRepairSearchTable"),
			Class.forName("org.antlr.v4.runtime.tree.green.GreenCstBuilderOps"),
			Class.forName("org.antlr.v4.runtime.tree.green.GreenCstBuilderScratch"),
			Class.forName("org.antlr.v4.runtime.tree.green.GreenSlabOps"),
			Class.forName("org.antlr.v4.runtime.incremental.IncrementalLexerWalker"),
			Class.forName("org.antlr.v4.runtime.incremental.IncrementalLexerStateTable"),
			Class.forName("org.antlr.v4.runtime.incremental.GreenCstDriverSupport"),
			Class.forName("org.antlr.v4.runtime.incremental.GreenTriviaPacker"),
			Class.forName("org.antlr.v4.runtime.dfa.DfaByteEstimator"),
			Class.forName("org.antlr.v4.runtime.dfa.FlatLexerByteLineFreeScanner"),
			Class.forName("org.antlr.v4.runtime.dfa.FlatLexerByteTableSupport"),
			Class.forName("org.antlr.v4.runtime.dfa.StaticLexerDfaDecoder"),
			Class.forName("org.antlr.v4.runtime.dfa.StaticLexerDfaV2Decoder"),
		};
		for (Class<?> c : internalTypes) {
			assertTrue("Expected package-private collaborator: " + c.getName(), !isExported(c.getModifiers()));
		}
		assertTrue(Set.class.isAssignableFrom(OpenAddressedHashSet.class));
		assertTrue(!OBJECT_HASH_SET_CLASS.isAssignableFrom(OpenAddressedHashSet.class));
	}

	@Test
	public void runtimeClasspathAndJarContainZeroHppcAndExposeAutomaticModuleName() throws Exception {
		assertTrue(Void.class.equals(OBJECT_HASH_SET_CLASS));
		ClassLoader cl = TestHppcApiBoundary.class.getClassLoader();
		String[] forbidden = {
			"com.carrotsearch.hppc.ObjectHashSet", "com.carrotsearch.hppc.LongHashSet",
			"com.carrotsearch.hppc.LongObjectHashMap", "com.carrotsearch.hppc.ObjectIntHashMap",
			"com.carrotsearch.hppc.ObjectByteHashMap",
			"org.antlr.v4.runtime.shaded.com.carrotsearch.hppc.ObjectHashSet",
		};
		for (String name : forbidden) {
			try {
				Class.forName(name, false, cl);
				fail("Forbidden HPPC class present on runtime classpath: " + name);
			}
			catch (ClassNotFoundException expected) {
			}
		}
		File targetDir = new File("target");
		File[] jars = targetDir.isDirectory() ? targetDir.listFiles() : null;
		if (jars != null) {
			for (File f : jars) {
				String n = f.getName();
				if (n.startsWith("antlr4-runtime-") && n.endsWith(".jar")
						&& !n.endsWith("-sources.jar") && !n.endsWith("-javadoc.jar") && !n.endsWith("-tests.jar")) {
					verifyRuntimeJar(f);
				}
			}
		}
	}

	@Test
	public void jdkFacadeSurfacesUseOnlyJdkCollectionTypes() throws Exception {
		Field ll1 = ATN.class.getDeclaredField("LL1Table");
		assertTrue(Modifier.isProtected(ll1.getModifiers())
			&& ConcurrentMap.class.isAssignableFrom(ll1.getType())
			&& !isHppcName(ll1.getType().getName()));
		assertTrue(Set.class.isAssignableFrom(ATNConfigSet.class));

		Method closure = null;
		for (Method m : ParserATNSimulator.class.getDeclaredMethods()) {
			if ("closure".equals(m.getName()) && m.getParameterTypes().length == 9) {
				closure = m;
				break;
			}
		}
		assertTrue(closure != null && Modifier.isProtected(closure.getModifiers())
			&& Set.class.equals(closure.getParameterTypes()[3]));
	}

	private static boolean isExported(int mods) {
		return Modifier.isPublic(mods) || Modifier.isProtected(mods);
	}

	private static void verifyRuntimeJar(File jar) throws IOException {
		try (JarFile jf = new JarFile(jar)) {
			Manifest mf = jf.getManifest();
			assertTrue("Missing manifest in " + jar.getName(), mf != null);
			String autoMod = mf.getMainAttributes().getValue("Automatic-Module-Name");
			assertTrue("Expected Automatic-Module-Name org.antlr.antlr4.runtime, got: " + autoMod,
				"org.antlr.antlr4.runtime".equals(autoMod));
			Enumeration<JarEntry> entries = jf.entries();
			while (entries.hasMoreElements()) {
				String e = entries.nextElement().getName();
				if (e.startsWith("com/carrotsearch/") || e.startsWith("org/antlr/v4/runtime/shaded/")
						|| e.startsWith("it/unimi/dsi/fastutil/")) {
					fail("Forbidden third-party collection entry in " + jar.getName() + ": " + e);
				}
			}
		}
	}

	private static Class<?> resolveHppc(String simpleName) {
		for (String prefix : HPPC_PREFIXES) {
			try {
				return Class.forName(prefix + "." + simpleName);
			}
			catch (ClassNotFoundException ignored) {
			}
		}
		return Void.class;
	}

	private static void checkTypes(String where, Type[] types, List<String> violations) {
		for (int i = 0; i < types.length; i++) {
			checkType(where + i, types[i], violations);
		}
	}

	private static void checkType(String where, Type type, List<String> violations) {
		if (type instanceof Class) {
			Class<?> c = (Class<?>) type;
			if (c.isArray()) {
				checkType(where, c.getComponentType(), violations);
			}
			else if (isHppcName(c.getName())) {
				violations.add(where + " -> " + c.getName());
			}
		}
		else if (type instanceof ParameterizedType) {
			ParameterizedType pt = (ParameterizedType) type;
			checkType(where, pt.getRawType(), violations);
			checkTypes(where + "<", pt.getActualTypeArguments(), violations);
		}
		else if (type instanceof TypeVariable) {
			checkTypes(where + ":", ((TypeVariable<?>) type).getBounds(), violations);
		}
		else if (type instanceof WildcardType) {
			WildcardType wt = (WildcardType) type;
			checkTypes(where + "?+", wt.getUpperBounds(), violations);
			checkTypes(where + "?-", wt.getLowerBounds(), violations);
		}
	}

	private static boolean isHppcName(String name) {
		for (String prefix : HPPC_PREFIXES) {
			if (name != null && (name.equals(prefix) || name.startsWith(prefix + "."))) {
				return true;
			}
		}
		return false;
	}

	private static List<Class<?>> loadRuntimeClasses() throws IOException {
		List<Class<?>> result = new ArrayList<Class<?>>();
		ClassLoader cl = TestHppcApiBoundary.class.getClassLoader();
		Enumeration<URL> roots = cl.getResources("org/antlr/v4/runtime");
		while (roots.hasMoreElements()) {
			URL url = roots.nextElement();
			if ("file".equals(url.getProtocol())) {
				collectFromDirectory(new File(url.getPath()), RUNTIME_PREFIX, cl, result);
			}
			else if ("jar".equals(url.getProtocol())) {
				String path = url.getPath();
				String jarPath = path.substring(5, path.indexOf('!'));
				if (jarPath.startsWith("/") && jarPath.length() > 2 && jarPath.charAt(2) == ':') {
					jarPath = jarPath.substring(1);
				}
				try (JarFile jar = new JarFile(jarPath)) {
					Enumeration<JarEntry> entries = jar.entries();
					while (entries.hasMoreElements()) {
						String n = entries.nextElement().getName();
						if (n.startsWith("org/antlr/v4/runtime/") && n.endsWith(".class")
								&& !n.startsWith("org/antlr/v4/runtime/shaded/")) {
							tryLoad(n.substring(0, n.length() - 6).replace('/', '.'), cl, result);
						}
					}
				}
			}
		}
		return result;
	}

	private static void collectFromDirectory(File dir, String pkg, ClassLoader cl, List<Class<?>> out) {
		File[] files = dir != null && dir.isDirectory() ? dir.listFiles() : null;
		if (files == null) {
			return;
		}
		for (File f : files) {
			if (f.isDirectory()) {
				collectFromDirectory(f, pkg + "." + f.getName(), cl, out);
			}
			else if (f.getName().endsWith(".class")) {
				tryLoad(pkg + "." + f.getName().substring(0, f.getName().length() - 6), cl, out);
			}
		}
	}

	private static void tryLoad(String binaryName, ClassLoader cl, List<Class<?>> out) {
		try {
			out.add(Class.forName(binaryName, false, cl));
		}
		catch (ClassNotFoundException | NoClassDefFoundError ignored) {
		}
	}
}
