/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.packaging;

import org.junit.Test;
import org.osgi.framework.Version;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Gate G1: Zero-dependency structural manifest, class-isolation, bytecode-floor,
 * Gradle/SPI metadata, and reproducible-timestamp integration test for the
 * packaged {@code antlr4-runtime} JAR.
 */
public class RuntimePackagingManifestIT {

	private static final Set<String> EXPECTED_EXPORTS = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
		"org.antlr.v4.runtime",
		"org.antlr.v4.runtime.atn",
		"org.antlr.v4.runtime.dfa",
		"org.antlr.v4.runtime.incremental",
		"org.antlr.v4.runtime.misc",
		"org.antlr.v4.runtime.msll",
		"org.antlr.v4.runtime.tree",
		"org.antlr.v4.runtime.tree.flat",
		"org.antlr.v4.runtime.tree.green",
		"org.antlr.v4.runtime.tree.pattern",
		"org.antlr.v4.runtime.tree.xpath"
	)));

	private static final Set<String> ALLOWED_IMPORTS = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
		"org.antlr.v4.gui",
		"javax.annotation.processing",
		"javax.lang.model",
		"javax.lang.model.element",
		"javax.lang.model.type",
		"javax.lang.model.util",
		"javax.tools"
	)));

	private static final List<String> FORBIDDEN_HEADERS = Arrays.asList(
		"Bnd-LastModified",
		"Built-By",
		"Build-Jdk",
		"Include-Resource",
		"Private-Package",
		"Ignore-Package"
	);

	static File resolveRuntimeJar() {
		String configured = System.getProperty("antlr4.runtime.jar");
		if (configured != null && !configured.isEmpty()) {
			File f = new File(configured);
			if (!f.isFile()) {
				throw new AssertionError("Configured antlr4.runtime.jar does not exist: " + f.getAbsolutePath());
			}
			return f;
		}
		File targetDir = new File("target");
		if (!targetDir.isDirectory()) {
			targetDir = new File("runtime/Java/target");
		}
		File[] candidates = targetDir.listFiles();
		if (candidates != null) {
			for (File c : candidates) {
				String name = c.getName();
				if (name.startsWith("antlr4-runtime-") && name.endsWith(".jar")
						&& !name.endsWith("-sources.jar")
						&& !name.endsWith("-javadoc.jar")
						&& !name.endsWith("-tests.jar")) {
					return c;
				}
			}
		}
		throw new AssertionError("Unable to locate packaged antlr4-runtime JAR under " + targetDir.getAbsolutePath());
	}

	@Test
	public void manifestHeadersAndOsgiClausesConformToSpecification() throws Exception {
		File jarFile = resolveRuntimeJar();
		try (JarFile jar = new JarFile(jarFile)) {
			Manifest manifest = jar.getManifest();
			assertNotNull("META-INF/MANIFEST.MF missing", manifest);
			Attributes attrs = manifest.getMainAttributes();

			assertEquals("2", attrs.getValue("Bundle-ManifestVersion"));
			assertEquals("me.sunlan.antlr4-runtime", attrs.getValue("Bundle-SymbolicName"));
			assertEquals("org.antlr.antlr4.runtime", attrs.getValue("Automatic-Module-Name"));
			assertEquals("https://www.antlr.org/license.html", attrs.getValue("Bundle-License"));
			assertNotNull("Build-Jdk-Spec should remain Maven-standard", attrs.getValue("Build-Jdk-Spec"));

			String bundleVersion = attrs.getValue("Bundle-Version");
			assertNotNull("Bundle-Version missing", bundleVersion);
			assertFalse("Unexpanded macro in Bundle-Version: " + bundleVersion, bundleVersion.contains("$"));
			Version parsedBundleVersion = Version.parseVersion(bundleVersion);

			String projectVersion = System.getProperty("antlr4.project.version");
			if (projectVersion != null && !projectVersion.isEmpty()) {
				assertEquals("Implementation-Version must match project.version",
					projectVersion, attrs.getValue("Implementation-Version"));
				String expectedOsgi = (projectVersion.split("\\.").length == 3 && projectVersion.contains("-"))
					? projectVersion.replaceFirst("-", ".")
					: projectVersion;
				assertEquals("Bundle-Version must match project.version",
					Version.parseVersion(expectedOsgi), parsedBundleVersion);
			}

			String requireCap = attrs.getValue("Require-Capability");
			assertNotNull("Require-Capability missing", requireCap);
			Map<String, String> reqCaps = parseOsgiClauses(requireCap);
			assertEquals("Expected single osgi.ee Require-Capability: " + requireCap,
				Collections.singleton("osgi.ee"), reqCaps.keySet());
			assertTrue("Expected JavaSE 1.8 filter in Require-Capability: " + reqCaps.get("osgi.ee"),
				reqCaps.get("osgi.ee").contains("(&(osgi.ee=JavaSE)(version=1.8))"));

			String provideCap = attrs.getValue("Provide-Capability");
			assertNotNull("Provide-Capability missing", provideCap);
			assertFalse("Unexpanded macro in Provide-Capability: " + provideCap, provideCap.contains("$"));
			Map<String, String> provCaps = parseOsgiClauses(provideCap);
			assertEquals("Expected single me.sunlan.antlr4.runtime Provide-Capability: " + provideCap,
				Collections.singleton("me.sunlan.antlr4.runtime"), provCaps.keySet());
			assertTrue("Unexpected Provide-Capability version parameter: " + provCaps.get("me.sunlan.antlr4.runtime"),
				provCaps.get("me.sunlan.antlr4.runtime").contains("version:Version=\"" + bundleVersion + "\""));

			for (String forbidden : FORBIDDEN_HEADERS) {
				assertNull("Forbidden manifest header present: " + forbidden, attrs.getValue(forbidden));
			}

			String exportHeader = attrs.getValue("Export-Package");
			assertNotNull("Export-Package missing", exportHeader);
			Map<String, String> exports = parseOsgiClauses(exportHeader);
			assertEquals("Exact 11 exported packages expected", EXPECTED_EXPORTS, exports.keySet());
			for (Map.Entry<String, String> entry : exports.entrySet()) {
				assertFalse("Internal package leaked: " + entry.getKey(),
					entry.getKey().contains(".internal") || entry.getKey().contains(".impl"));
				assertTrue("Export missing version attribute for " + entry.getKey() + ": " + entry.getValue(),
					entry.getValue().contains("version=\""));
				assertTrue("Export missing uses:= directive for " + entry.getKey() + ": " + entry.getValue(),
					entry.getValue().contains("uses:=\""));
			}

			String importHeader = attrs.getValue("Import-Package");
			assertNotNull("Import-Package missing", importHeader);
			Map<String, String> imports = parseOsgiClauses(importHeader);
			assertFalse("Import-Package must not be empty", imports.isEmpty());
			for (Map.Entry<String, String> entry : imports.entrySet()) {
				String pkg = entry.getKey();
				String params = entry.getValue();
				assertFalse("Substitutable runtime self-import forbidden: " + pkg, pkg.startsWith("org.antlr.v4.runtime"));
				assertTrue("Unexpected Import-Package outside allowlist: " + pkg, ALLOWED_IMPORTS.contains(pkg));
				assertTrue("Import-Package must be optional for " + pkg + ": " + params,
					params.contains("resolution:=optional"));
			}
		}
	}

	@Test
	public void jarContentsBytecodeFloorMetadataAndTimestampsAreCompliant() throws Exception {
		File jarFile = resolveRuntimeJar();
		String outputTimestamp = System.getProperty("antlr4.output.timestamp");
		Instant expectedInstant = (outputTimestamp != null && !outputTimestamp.isEmpty())
			? Instant.parse(outputTimestamp)
			: null;
		long expectedLocalMillis = expectedInstant != null
			? LocalDateTime.ofInstant(expectedInstant, ZoneOffset.UTC)
				.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
			: -1L;
		long bndFixedLocalMillis = LocalDateTime.of(1980, 2, 1, 0, 0)
			.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

		int classCount = 0;
		Long firstFileMillis = null;
		try (JarFile jar = new JarFile(jarFile)) {
			assertNotNull("NotNull.class missing", jar.getEntry("org/antlr/v4/runtime/misc/NotNull.class"));
			assertNotNull("Nullable.class missing", jar.getEntry("org/antlr/v4/runtime/misc/Nullable.class"));
			assertNotNull("NullUsageProcessor.class missing", jar.getEntry("org/antlr/v4/runtime/misc/NullUsageProcessor.class"));
			assertNotNull("RuleDependencyProcessor.class missing", jar.getEntry("org/antlr/v4/runtime/misc/RuleDependencyProcessor.class"));
			assertNotNull("META-INF/LICENSE.txt missing", jar.getEntry("META-INF/LICENSE.txt"));

			List<String> spiLines = readNonEmptyLines(jar, "META-INF/services/javax.annotation.processing.Processor");
			assertEquals(Collections.singletonList("org.antlr.v4.runtime.misc.RuleDependencyProcessor"), spiLines);

			List<String> gradleLines = readNonEmptyLines(jar, "META-INF/gradle/incremental.annotation.processors");
			assertEquals(Collections.singletonList("org.antlr.v4.runtime.misc.RuleDependencyProcessor,aggregating"), gradleLines);

			Enumeration<JarEntry> entries = jar.entries();
			while (entries.hasMoreElements()) {
				JarEntry entry = entries.nextElement();
				String name = entry.getName();
				assertFalse("Forbidden HPPC class: " + name, name.startsWith("com/carrotsearch/"));
				assertFalse("Forbidden shaded class: " + name, name.startsWith("org/antlr/v4/runtime/shaded/"));
				assertFalse("Forbidden fastutil class: " + name, name.startsWith("it/unimi/dsi/fastutil/"));
				assertFalse("Forbidden ICU class: " + name, name.startsWith("com/ibm/icu/"));

				if (!entry.isDirectory()) {
					long entryMillis = entry.getTime();
					if (firstFileMillis == null) {
						firstFileMillis = entryMillis;
					}
					else {
						assertEquals("Non-uniform ZIP timestamp on " + name, firstFileMillis.longValue(), entryMillis);
					}
					assertFalse("Bnd 1980-02-01 timestamp leaked onto " + name,
						Math.abs(entryMillis - bndFixedLocalMillis) < 86400_000L);
					if (expectedInstant != null) {
						// DOS ZIP timestamps carry exact 2-second precision once mapped to system default zone
						long deltaMillis = Math.abs(entryMillis - expectedLocalMillis);
						assertTrue("Timestamp mismatch on " + name + ": actual=" + Instant.ofEpochMilli(entryMillis)
							+ " expectedLocal=" + Instant.ofEpochMilli(expectedLocalMillis), deltaMillis <= 2000L);
					}
				}

				if (name.endsWith(".class")) {
					classCount++;
					int major = readClassMajorVersion(jar, entry);
					assertEquals("Expected Java 8 classfile major 52 for " + name, 52, major);
				}
			}
		}
		assertTrue("Expected > 200 runtime classes, found " + classCount, classCount > 200);

		// When -Prelease attaches -sources.jar and -javadoc.jar, verify 100% parity for moved annotation types
		String basePath = jarFile.getAbsolutePath();
		File sourcesJar = new File(basePath.substring(0, basePath.length() - 4) + "-sources.jar");
		if (sourcesJar.isFile()) {
			try (JarFile sj = new JarFile(sourcesJar)) {
				assertNotNull("NotNull.java missing from -sources.jar", sj.getEntry("org/antlr/v4/runtime/misc/NotNull.java"));
				assertNotNull("Nullable.java missing from -sources.jar", sj.getEntry("org/antlr/v4/runtime/misc/Nullable.java"));
				assertNotNull("NullUsageProcessor.java missing from -sources.jar", sj.getEntry("org/antlr/v4/runtime/misc/NullUsageProcessor.java"));
			}
		}
		File javadocJar = new File(basePath.substring(0, basePath.length() - 4) + "-javadoc.jar");
		if (javadocJar.isFile()) {
			try (JarFile jj = new JarFile(javadocJar)) {
				assertNotNull("NotNull.html missing from -javadoc.jar", jj.getEntry("org/antlr/v4/runtime/misc/NotNull.html"));
				assertNotNull("Nullable.html missing from -javadoc.jar", jj.getEntry("org/antlr/v4/runtime/misc/Nullable.html"));
				assertNotNull("NullUsageProcessor.html missing from -javadoc.jar", jj.getEntry("org/antlr/v4/runtime/misc/NullUsageProcessor.html"));
			}
		}
	}

	private static int readClassMajorVersion(JarFile jar, ZipEntry entry) throws IOException {
		try (InputStream is = jar.getInputStream(entry);
			 DataInputStream dis = new DataInputStream(is)) {
			int magic = dis.readInt();
			assertEquals("Invalid class magic for " + entry.getName(), 0xCAFEBABE, magic);
			dis.readUnsignedShort(); // minor
			return dis.readUnsignedShort(); // major
		}
	}

	private static List<String> readNonEmptyLines(JarFile jar, String entryName) throws IOException {
		ZipEntry entry = jar.getEntry(entryName);
		assertNotNull("Missing JAR entry: " + entryName, entry);
		List<String> lines = new ArrayList<String>();
		try (InputStream is = jar.getInputStream(entry);
			 BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				String trimmed = line.trim();
				if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
					lines.add(trimmed);
				}
			}
		}
		return lines;
	}

	/**
	 * Parses OSGi comma-separated header clauses while respecting quoted parameter values
	 * (e.g. {@code uses:="pkg1,pkg2"}).
	 */
	static Map<String, String> parseOsgiClauses(String header) {
		Map<String, String> result = new LinkedHashMap<String, String>();
		List<String> clauses = splitRespectingQuotes(header, ',');
		for (String clause : clauses) {
			List<String> parts = splitRespectingQuotes(clause, ';');
			List<String> targets = new ArrayList<String>();
			StringBuilder params = new StringBuilder();
			for (String part : parts) {
				String trimmed = part.trim();
				if (trimmed.isEmpty()) {
					continue;
				}
				if (trimmed.indexOf('=') >= 0) {
					if (params.length() > 0) {
						params.append(';');
					}
					params.append(trimmed);
				}
				else {
					targets.add(trimmed);
				}
			}
			String paramStr = params.toString();
			for (String target : targets) {
				assertNull("Duplicate OSGi clause for " + target, result.put(target, paramStr));
			}
		}
		return result;
	}

	private static List<String> splitRespectingQuotes(String input, char delimiter) {
		List<String> parts = new ArrayList<String>();
		StringBuilder current = new StringBuilder();
		boolean inQuotes = false;
		for (int i = 0; i < input.length(); i++) {
			char c = input.charAt(i);
			if (c == '"') {
				inQuotes = !inQuotes;
				current.append(c);
			}
			else if (c == delimiter && !inQuotes) {
				parts.add(current.toString());
				current.setLength(0);
			}
			else {
				current.append(c);
			}
		}
		if (current.length() > 0) {
			parts.add(current.toString());
		}
		return parts;
	}
}
