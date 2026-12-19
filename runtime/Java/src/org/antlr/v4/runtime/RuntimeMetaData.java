/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.Properties;

/**
 * Provides runtime version metadata and version-compatibility checking matching
 * upstream {@code org.antlr:4.13.2} {@code RuntimeMetaData}.
 *
 * <p>The runtime {@link #VERSION} is resolved from JAR manifest implementation
 * metadata first, then from the build-filtered
 * {@code /META-INF/antlr4-runtime.properties} resource, with a safe fallback.</p>
 *
 * @since 4.13.2.24
 */
public class RuntimeMetaData {
	/**
	 * Last-resort version used only when neither the JAR manifest nor the
	 * build-filtered resource is available. Must equal {@code ${project.version}}
	 * (enforced by {@code TestChunk7ApiCompatibilityAndDiagnostics}).
	 */
	static final String FALLBACK_VERSION = "4.13.2.24-SNAPSHOT";
	private static final String VERSION_RESOURCE = "/META-INF/antlr4-runtime.properties";

	/**
	 * The current runtime version string.
	 */
	@NotNull
	public static final String VERSION = resolveRuntimeVersion();

	private RuntimeMetaData() {
	}

	@NotNull
	private static String resolveRuntimeVersion() {
		Package pkg = RuntimeMetaData.class.getPackage();
		if (pkg != null) {
			String implVersion = pkg.getImplementationVersion();
			if (isValidVersion(implVersion)) {
				return implVersion;
			}
		}
		String propVersion = loadVersionFromResource(VERSION_RESOURCE);
		return isValidVersion(propVersion) ? propVersion : FALLBACK_VERSION;
	}

	@Nullable
	static String loadVersionFromResource(@NotNull String resourcePath) {
		try (InputStream in = RuntimeMetaData.class.getResourceAsStream(resourcePath)) {
			if (in == null) {
				return null;
			}
			Properties props = new Properties();
			props.load(in);
			return props.getProperty("version");
		}
		catch (IOException ex) {
			return null;
		}
	}

	private static boolean isValidVersion(@Nullable String version) {
		return version != null && !version.trim().isEmpty() && version.indexOf("${") < 0;
	}

	/**
	 * Gets the currently executing version of the ANTLR 4 Java runtime.
	 *
	 * @return the current runtime version string
	 */
	@NotNull
	public static String getRuntimeVersion() {
		return VERSION;
	}

	/**
	 * Checks whether the ANTLR tool version used to generate a recognizer and
	 * the compile-time runtime version match the executing runtime's major and
	 * minor version, printing a warning to {@link System#err} on mismatch.
	 *
	 * @param generatingToolVersion the ANTLR tool version that generated the code, or {@code null}
	 * @param compileTimeVersion the runtime version compiled against, or {@code null}
	 */
	public static void checkVersion(@Nullable String generatingToolVersion, @Nullable String compileTimeVersion) {
		checkVersion(generatingToolVersion, compileTimeVersion, System.err);
	}

	static void checkVersion(@Nullable String generatingToolVersion,
							 @Nullable String compileTimeVersion,
							 @NotNull PrintStream err) {
		String runtimeVersion = VERSION;
		String runtimeMajorMinor = getMajorMinorVersion(runtimeVersion);
		boolean runtimeConflictsWithGeneratingTool =
			generatingToolVersion != null
				&& !runtimeVersion.equals(generatingToolVersion)
				&& !runtimeMajorMinor.equals(getMajorMinorVersion(generatingToolVersion));
		boolean runtimeConflictsWithCompileTimeTool =
			compileTimeVersion != null
				&& !runtimeVersion.equals(compileTimeVersion)
				&& !runtimeMajorMinor.equals(getMajorMinorVersion(compileTimeVersion));

		if (runtimeConflictsWithGeneratingTool) {
			err.printf("ANTLR Tool version %s used for code generation does not match the current runtime version %s%n",
				generatingToolVersion, runtimeVersion);
		}
		if (runtimeConflictsWithCompileTimeTool) {
			err.printf("ANTLR Runtime version %s used for parser compilation does not match the current runtime version %s%n",
				compileTimeVersion, runtimeVersion);
		}
	}

	/**
	 * Extracts the major and minor components of a version string (for example,
	 * {@code "4.13.2.24"} yields {@code "4.13"} and {@code "4.13-SNAPSHOT"}
	 * yields {@code "4.13"}).
	 *
	 * @param version the full version string
	 * @return the {@code major.minor} prefix of {@code version}
	 */
	@NotNull
	public static String getMajorMinorVersion(@NotNull String version) {
		int firstDot = version.indexOf('.');
		int secondDot = firstDot >= 0 ? version.indexOf('.', firstDot + 1) : -1;
		int firstDash = version.indexOf('-');
		int referenceLength = version.length();
		if (secondDot >= 0) {
			referenceLength = Math.min(referenceLength, secondDot);
		}
		if (firstDash >= 0) {
			referenceLength = Math.min(referenceLength, firstDash);
		}
		return version.substring(0, referenceLength);
	}
}
