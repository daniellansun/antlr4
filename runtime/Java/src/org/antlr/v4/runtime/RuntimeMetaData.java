/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.PrintStream;

/**
 * Provides runtime version metadata and version-compatibility checking matching
 * upstream {@code org.antlr:4.13.2} {@code RuntimeMetaData}.
 *
 * <p>{@link #VERSION} is declared as a compile-time constant string literal
 * synchronized with {@code ${project.version}} (verified by unit tests against
 * the Maven-filtered {@code /META-INF/antlr4-runtime.properties} resource) so
 * callers invoking {@link #checkVersion(String, String)} inline the compile-time
 * version per JLS &sect;4.12.4 without performing classpath I/O during class
 * initialization.</p>
 *
 * @since 4.13.2.24
 */
public class RuntimeMetaData {
	/**
	 * The current runtime version string. Must equal {@code ${project.version}}
	 * (enforced by {@code TestChunk7ApiCompatibilityAndDiagnostics}).
	 */
	@NotNull
	public static final String VERSION = "4.13.2.25-SNAPSHOT";

	private RuntimeMetaData() {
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
