/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Package-private configuration-fingerprint builder extracted from
 * {@link Antlr4Mojo} ({@code NG0}) so {@link Antlr4Mojo} maintains ample LOC
 * headroom for opt-in Next-Gen codegen parameters and spec-file SHA-256
 * invalidation.
 */
final class Antlr4MojoConfigFingerprint {

	private Antlr4MojoConfigFingerprint() {
	}

	static String compute(Antlr4Mojo mojo) throws IOException {
		StringBuilder sb = new StringBuilder(256);
		appendProperty(sb, "version", Tool.VERSION);
		appendProperty(sb, "atn", mojo.atn);
		appendProperty(sb, "listener", mojo.listener);
		appendProperty(sb, "visitor", mojo.visitor);
		appendProperty(sb, "treatWarningsAsErrors", mojo.treatWarningsAsErrors);
		appendProperty(sb, "forceATN", mojo.forceATN);
		appendProperty(sb, "exactOutputDir", mojo.exactOutputDir);
		appendProperty(sb, "messageFormat", trimmedOrEmpty(mojo.messageFormat));
		appendProperty(sb, "longMessages", mojo.longMessages);
		appendProperty(sb, "splitParser", mojo.splitParser);
		if (mojo.staticLexerDfa) {
			appendProperty(sb, "staticLexerDfa", true);
		}
		if (mojo.staticParserDfa) {
			appendProperty(sb, "staticParserDfa", true);
		}
		if (mojo.boundedLl2) {
			appendProperty(sb, "boundedLl2", true);
		}
		if (mojo.diagAmbiguity) {
			appendProperty(sb, "diagAmbiguity", true);
		}
		if (mojo.compileErrorMessages != null) {
			appendFileDigest(sb, "compileErrorMessages", mojo.compileErrorMessages);
		}
		if (mojo.checkErrorMessages != null) {
			appendFileDigest(sb, "checkErrorMessages", mojo.checkErrorMessages);
		}
		if (mojo.requireFullCoverage) {
			appendProperty(sb, "requireFullCoverage", true);
		}
		if (mojo.genAst) {
			appendProperty(sb, "genAst", true);
		}
		if (mojo.astSpec != null) {
			appendFileDigest(sb, "astSpec", mojo.astSpec);
		}
		if (mojo.flatCst) {
			appendProperty(sb, "flatCst", true);
		}
		if (mojo.perfLint) {
			appendProperty(sb, "perfLint", true);
		}
		if (mojo.greenCst) {
			appendProperty(sb, "greenCst", true);
		}
		appendProperty(sb, "inputEncoding", trimmedOrEmpty(mojo.inputEncoding));
		appendProperty(sb, "outputEncoding", trimmedOrEmpty(mojo.outputEncoding));
		appendProperty(sb, "outputDir", MojoUtils.normalizedPathString(mojo.getOutputDirectory()));
		appendProperty(sb, "libDir", MojoUtils.normalizedPathString(mojo.getLibDirectory()));
		appendSortedOptions(sb, mojo.options);
		appendArguments(sb, mojo, mojo.arguments);
		return MojoUtils.sha256Hex(sb.toString());
	}

	static void appendFileDigest(StringBuilder sb, String key, File file) throws IOException {
		if (file == null) {
			return;
		}
		appendProperty(sb, key + ".path", MojoUtils.normalizedPathString(file));
		if (file.isFile()) {
			appendProperty(sb, key + ".sha256", MojoUtils.sha256Hex(file));
		}
	}

	static void appendProperty(StringBuilder sb, String key, Object value) {
		sb.append(key).append('=').append(value).append('\n');
	}

	static String trimmedOrEmpty(String value) {
		return value != null ? value.trim() : "";
	}

	private static void appendSortedOptions(StringBuilder sb, Map<String, String> options) {
		if (options == null || options.isEmpty()) {
			return;
		}
		Map<String, String> sorted = new TreeMap<String, String>();
		for (Map.Entry<String, String> entry : options.entrySet()) {
			if (entry.getKey() != null) {
				sorted.put(entry.getKey(), entry.getValue());
			}
		}
		for (Map.Entry<String, String> entry : sorted.entrySet()) {
			appendProperty(sb, "opt:" + entry.getKey(), entry.getValue());
		}
	}

	private static void appendArguments(StringBuilder sb, Antlr4Mojo mojo, List<String> arguments) throws IOException {
		if (arguments == null) {
			return;
		}
		File baseDir = mojo.project != null ? mojo.project.getBasedir() : null;
		for (int i = 0, n = arguments.size(); i < n; i++) {
			String arg = arguments.get(i);
			sb.append("arg:").append(arg).append('\n');
			if (i + 1 < n && ("-compile-error-messages".equals(arg)
				|| "-check-error-messages".equals(arg)
				|| "-ast-spec".equals(arg))) {
				String pathArg = arguments.get(i + 1);
				if (pathArg != null && !pathArg.isEmpty()) {
					File specFile = new File(pathArg);
					if (!specFile.isAbsolute() && baseDir != null) {
						specFile = new File(baseDir, pathArg);
					}
					appendFileDigest(sb, "argFile:" + arg + ":" + i, specFile);
				}
			}
		}
	}
}
