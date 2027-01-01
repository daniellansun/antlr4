/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unconditional Failsafe packaging integration test for both packaged tool
 * artifacts: the modular {@code antlr4.jar} and the shaded standalone CLI
 * {@code antlr4-complete.jar}.
 *
 * <p>Resolves JAR paths via {@code antlr4.tool.jar} and
 * {@code antlr4.complete.jar} system properties (falling back to locating the
 * packaged files under {@code target/} only when properties are unset) and
 * fails unconditionally if either artifact is absent.</p>
 */
public class ToolPackagingIT {

	private static final String TARGET_PROVIDER_SPI = "META-INF/services/org.antlr.v4.codegen.TargetProvider";
	private static final String NATIVE_IMAGE_PREFIX = "META-INF/native-image/me.sunlan/antlr4/";
	private static final Pattern POM_PROPERTIES_PATH =
		Pattern.compile("^META-INF/maven/([^/]+)/([^/]+)/pom\\.properties$");
	private static final Pattern LICENSE_COORDINATE =
		Pattern.compile("\\b([a-z][a-z0-9._-]*\\.[a-z0-9._-]+):([A-Za-z0-9._-]+):([0-9][A-Za-z0-9._-]*)\\b");

	@Test
	public void toolJarManifestResourcesIsolationAndBytecodeAreCompliant() throws Exception {
		File toolJar = resolvePackagedJar("antlr4.tool.jar", false);
		assertTrue("Packaged antlr4.jar must exist: " + toolJar.getAbsolutePath(), toolJar.isFile());

		int classCount = 0;
		Set<String> seenEntries = new HashSet<String>();
		try (JarFile jar = new JarFile(toolJar)) {
			Manifest manifest = jar.getManifest();
			assertNotNull("META-INF/MANIFEST.MF missing from " + toolJar.getName(), manifest);
			Attributes attrs = manifest.getMainAttributes();
			assertEquals("org.antlr.v4.Tool", attrs.getValue("Main-Class"));
			assertEquals("org.antlr.antlr4", attrs.getValue("Automatic-Module-Name"));
			verifyImplementationVersion(jar, attrs);

			assertNonEmptyEntry(jar, "META-INF/LICENSE.txt");
			assertNull("META-INF/THIRD-PARTY-LICENSES.txt must be absent from modular antlr4.jar",
				jar.getJarEntry("META-INF/THIRD-PARTY-LICENSES.txt"));
			assertEquals(
				Collections.singletonList("org.antlr.v4.codegen.target.JavaTargetProvider"),
				readNonEmptyLines(jar, TARGET_PROVIDER_SPI));

			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "reflect-config.json");
			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "resource-config.json");
			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "native-image.properties");

			assertNotNull("org/antlr/v4/Tool.class missing", jar.getJarEntry("org/antlr/v4/Tool.class"));
			assertNotNull("JavaTarget.class missing", jar.getJarEntry("org/antlr/v4/codegen/target/JavaTarget.class"));
			assertNotNull("unicodedata.bin missing", jar.getJarEntry("org/antlr/v4/unicode/unicodedata.bin"));

			Enumeration<JarEntry> entries = jar.entries();
			while (entries.hasMoreElements()) {
				JarEntry entry = entries.nextElement();
				String name = entry.getName();
				assertTrue("Duplicate JAR entry in antlr4.jar: " + name, seenEntries.add(name));
				assertFalse("Forbidden ICU4J entry in antlr4.jar: " + name, name.startsWith("com/ibm/icu/"));
				assertFalse("Forbidden HPPC entry in antlr4.jar: " + name, name.startsWith("com/carrotsearch/"));
				assertFalse("Forbidden fastutil entry in antlr4.jar: " + name, name.startsWith("it/unimi/dsi/fastutil/"));
				assertFalse("Duplicate runtime class in modular antlr4.jar: " + name,
					name.startsWith("org/antlr/v4/runtime/"));
				assertFalse("Forbidden module-info.class in antlr4.jar: " + name, isModuleInfo(name));
				assertFalse("Forbidden signature entry in antlr4.jar: " + name, isSignatureEntry(name));

				if (name.endsWith(".class")) {
					classCount++;
					int major = readClassMajorVersion(jar, entry);
					assertEquals("Expected Java 8 classfile major 52 for " + name, 52, major);
				}
			}
		}
		assertTrue("Expected > 100 tool classes in antlr4.jar, found " + classCount, classCount > 100);
	}

	@Test
	public void completeJarManifestShadedLicensesParityAndIsolationAreCompliant() throws Exception {
		File completeJar = resolvePackagedJar("antlr4.complete.jar", true);
		assertTrue("Packaged antlr4-complete.jar must exist: " + completeJar.getAbsolutePath(), completeJar.isFile());

		int antlrClassCount = 0;
		Set<String> seenEntries = new HashSet<String>();
		Map<String, String> pomVersions = new LinkedHashMap<String, String>();
		String thirdPartyLicenses;

		try (JarFile jar = new JarFile(completeJar)) {
			Manifest manifest = jar.getManifest();
			assertNotNull("META-INF/MANIFEST.MF missing from " + completeJar.getName(), manifest);
			Attributes attrs = manifest.getMainAttributes();
			assertEquals("org.antlr.v4.Tool", attrs.getValue("Main-Class"));
			assertEquals("org.antlr.antlr4.complete", attrs.getValue("Automatic-Module-Name"));
			verifyImplementationVersion(jar, attrs);

			assertNotNull("Tool.class missing", jar.getJarEntry("org/antlr/v4/Tool.class"));
			assertNotNull("JavaTarget.class missing", jar.getJarEntry("org/antlr/v4/codegen/target/JavaTarget.class"));
			assertNotNull("TestRig.class missing", jar.getJarEntry("org/antlr/v4/gui/TestRig.class"));
			assertNotNull("Runtime Parser.class missing", jar.getJarEntry("org/antlr/v4/runtime/Parser.class"));
			assertNotNull("Shaded ST.class missing", jar.getJarEntry("org/stringtemplate/v4/ST.class"));
			assertNotNull("Shaded ANTLR 3 runtime missing", jar.getJarEntry("org/antlr/runtime/ANTLRStringStream.class"));
			assertNotNull("Shaded TreeLayout missing", jar.getJarEntry("org/abego/treelayout/TreeLayout.class"));

			assertEquals(
				Collections.singletonList("org.antlr.v4.codegen.target.JavaTargetProvider"),
				readNonEmptyLines(jar, TARGET_PROVIDER_SPI));

			assertNonEmptyEntry(jar, "META-INF/LICENSE.txt");
			thirdPartyLicenses = readUtf8Entry(jar, "META-INF/THIRD-PARTY-LICENSES.txt");
			assertFalse("THIRD-PARTY-LICENSES.txt must not be empty", thirdPartyLicenses.trim().isEmpty());
			assertFalse("Unexpanded placeholder found in META-INF/THIRD-PARTY-LICENSES.txt:\n" + thirdPartyLicenses,
				thirdPartyLicenses.contains("${"));

			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "reflect-config.json");
			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "resource-config.json");
			assertNonEmptyEntry(jar, NATIVE_IMAGE_PREFIX + "native-image.properties");

			Enumeration<JarEntry> entries = jar.entries();
			while (entries.hasMoreElements()) {
				JarEntry entry = entries.nextElement();
				String name = entry.getName();
				assertTrue("Duplicate JAR entry in antlr4-complete.jar: " + name, seenEntries.add(name));
				assertFalse("Forbidden ICU4J entry in antlr4-complete.jar: " + name, name.startsWith("com/ibm/icu/"));
				assertFalse("Forbidden HPPC entry in antlr4-complete.jar: " + name, name.startsWith("com/carrotsearch/"));
				assertFalse("Forbidden fastutil entry in antlr4-complete.jar: " + name,
					name.startsWith("it/unimi/dsi/fastutil/"));
				assertFalse("Forbidden module-info.class in antlr4-complete.jar: " + name, isModuleInfo(name));
				assertFalse("Forbidden signature entry in antlr4-complete.jar: " + name, isSignatureEntry(name));

				Matcher pomMatcher = POM_PROPERTIES_PATH.matcher(name);
				if (pomMatcher.matches()) {
					Properties props = loadProperties(jar, entry);
					String groupId = props.getProperty("groupId");
					String artifactId = props.getProperty("artifactId");
					String version = props.getProperty("version");
					assertEquals("groupId mismatch in " + name, pomMatcher.group(1), groupId);
					assertEquals("artifactId mismatch in " + name, pomMatcher.group(2), artifactId);
					assertNotNull("version missing in " + name, version);
					assertFalse("version empty in " + name, version.trim().isEmpty());
					assertNull("Duplicate pom.properties coordinate: " + groupId + ":" + artifactId,
						pomVersions.put(groupId + ":" + artifactId, version.trim()));
				}

				if (name.endsWith(".class")) {
					int major = readClassMajorVersion(jar, entry);
					if (name.startsWith("org/antlr/v4/")) {
						antlrClassCount++;
						assertEquals("Expected Java 8 classfile major 52 for ANTLR class " + name, 52, major);
					}
					else {
						assertTrue("Shaded class exceeds Java 8 classfile major 52 (" + major + "): " + name,
							major <= 52);
					}
				}
			}
		}

		assertTrue("Expected > 300 ANTLR classes in antlr4-complete.jar, found " + antlrClassCount,
			antlrClassCount > 300);

		assertTrue("Expected ST4 pom.properties in complete JAR: " + pomVersions,
			pomVersions.containsKey("org.antlr:ST4"));
		assertTrue("Expected antlr-runtime pom.properties in complete JAR: " + pomVersions,
			pomVersions.containsKey("org.antlr:antlr-runtime"));
		assertTrue("Expected abego TreeLayout pom.properties in complete JAR: " + pomVersions,
			pomVersions.containsKey("org.abego.treelayout:org.abego.treelayout.core"));
		assertTrue("Expected me.sunlan:antlr4 pom.properties in complete JAR: " + pomVersions,
			pomVersions.containsKey("me.sunlan:antlr4"));
		assertTrue("Expected me.sunlan:antlr4-runtime pom.properties in complete JAR: " + pomVersions,
			pomVersions.containsKey("me.sunlan:antlr4-runtime"));

		Map<String, String> licenseVersions = parseLicenseCoordinates(thirdPartyLicenses);
		assertEquals("Every shaded pom.properties coordinate/version must match META-INF/THIRD-PARTY-LICENSES.txt",
			pomVersions, licenseVersions);

		assertTrue("Missing ANTLR Project copyright notice", thirdPartyLicenses.contains("The ANTLR Project"));
		assertTrue("Missing Terence Parr copyright notice", thirdPartyLicenses.contains("Terence Parr"));
		assertTrue("Missing abego Software GmbH copyright notice", thirdPartyLicenses.contains("abego Software GmbH"));
	}

	private static File resolvePackagedJar(String propertyName, boolean complete) {
		String configured = System.getProperty(propertyName);
		if (configured != null && !configured.isEmpty()) {
			File jar = new File(configured);
			assertTrue("Configured " + propertyName + " does not exist: " + jar.getAbsolutePath(), jar.isFile());
			return jar;
		}

		File targetDir = new File("target");
		if (!targetDir.isDirectory()) {
			targetDir = new File("tool/target");
		}
		File[] candidates = targetDir.listFiles();
		File found = null;
		if (candidates != null) {
			for (File c : candidates) {
				String name = c.getName();
				if (!c.isFile() || !name.startsWith("antlr4-") || !name.endsWith(".jar")) {
					continue;
				}
				if (complete) {
					if (name.endsWith("-complete.jar")) {
						assertNull("Multiple complete JARs found under " + targetDir.getAbsolutePath(), found);
						found = c;
					}
				}
				else if (!name.endsWith("-complete.jar")
					&& !name.endsWith("-tests.jar")
					&& !name.endsWith("-sources.jar")
					&& !name.endsWith("-javadoc.jar"))
				{
					assertNull("Multiple tool JARs found under " + targetDir.getAbsolutePath(), found);
					found = c;
				}
			}
		}
		assertNotNull("Unable to locate packaged " + (complete ? "antlr4-complete.jar" : "antlr4.jar")
			+ " under " + targetDir.getAbsolutePath(), found);
		assertTrue("Resolved JAR is not a regular file: " + found.getAbsolutePath(), found.isFile());
		return found;
	}

	private static void verifyImplementationVersion(JarFile jar, Attributes attrs) throws IOException {
		String implVersion = attrs.getValue("Implementation-Version");
		assertNotNull("Implementation-Version missing from manifest", implVersion);
		assertFalse("Implementation-Version must not be empty", implVersion.trim().isEmpty());
		assertFalse("Unexpanded macro in Implementation-Version: " + implVersion, implVersion.contains("$"));

		ZipEntry pomPropsEntry = jar.getEntry("META-INF/maven/me.sunlan/antlr4/pom.properties");
		assertNotNull("META-INF/maven/me.sunlan/antlr4/pom.properties missing", pomPropsEntry);
		Properties pomProps = loadProperties(jar, pomPropsEntry);
		assertEquals("Implementation-Version must match pom.properties version",
			pomProps.getProperty("version"), implVersion);

		String expectedVersion = System.getProperty("antlr4.project.version");
		if (expectedVersion != null && !expectedVersion.isEmpty()) {
			assertEquals("Implementation-Version must match antlr4.project.version",
				expectedVersion, implVersion);
		}
	}

	private static Map<String, String> parseLicenseCoordinates(String licenseText) {
		Map<String, String> coords = new LinkedHashMap<String, String>();
		Matcher m = LICENSE_COORDINATE.matcher(licenseText);
		while (m.find()) {
			String key = m.group(1) + ":" + m.group(2);
			String version = m.group(3);
			String prev = coords.put(key, version);
			if (prev != null) {
				assertEquals("Conflicting versions for " + key + " in THIRD-PARTY-LICENSES.txt", prev, version);
			}
		}
		return coords;
	}

	private static void assertNonEmptyEntry(JarFile jar, String entryName) throws IOException {
		String content = readUtf8Entry(jar, entryName);
		assertFalse("JAR entry must not be empty: " + entryName, content.trim().isEmpty());
	}

	private static String readUtf8Entry(JarFile jar, String entryName) throws IOException {
		ZipEntry entry = jar.getEntry(entryName);
		assertNotNull("Missing JAR entry: " + entryName, entry);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (InputStream is = jar.getInputStream(entry)) {
			byte[] buf = new byte[4096];
			int n;
			while ((n = is.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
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

	private static Properties loadProperties(JarFile jar, ZipEntry entry) throws IOException {
		Properties props = new Properties();
		try (InputStream is = jar.getInputStream(entry)) {
			props.load(is);
		}
		return props;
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

	private static boolean isModuleInfo(String name) {
		return "module-info.class".equals(name) || name.endsWith("/module-info.class");
	}

	private static boolean isSignatureEntry(String name) {
		if (!name.startsWith("META-INF/")) {
			return false;
		}
		String upper = name.toUpperCase(Locale.ROOT);
		return upper.endsWith(".SF")
			|| upper.endsWith(".DSA")
			|| upper.endsWith(".RSA")
			|| upper.endsWith(".EC");
	}
}
