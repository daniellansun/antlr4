/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Package-private ANTLR 4 CLI argument-list builder extracted from
 * {@link Antlr4Mojo} ({@code NG0}) to keep {@link Antlr4Mojo} concise and
 * modular across opt-in codegen flags.
 */
final class Antlr4MojoArgsBuilder {

	private Antlr4MojoArgsBuilder() {
	}

	static List<String> buildCommandArguments(Antlr4Mojo mojo) {
		List<String> args = new ArrayList<String>();
		File outputDir = mojo.getOutputDirectory();
		if (outputDir != null) {
			appendOption(args, "-o", outputDir.getAbsolutePath());
		}
		File libDir = mojo.getLibDirectory();
		if (libDir != null && libDir.isDirectory()) {
			appendOption(args, "-lib", libDir.getAbsolutePath());
		}
		if (mojo.inputEncoding != null && !mojo.inputEncoding.isEmpty()) {
			if (mojo.outputEncoding == null || mojo.outputEncoding.isEmpty()) {
				mojo.outputEncoding = mojo.inputEncoding;
			}
			appendOption(args, "-encoding", mojo.inputEncoding);
		}
		appendFlag(args, mojo.atn, "-atn");
		args.add(mojo.listener ? "-listener" : "-no-listener");
		args.add(mojo.visitor ? "-visitor" : "-no-visitor");
		appendFlag(args, mojo.treatWarningsAsErrors, "-Werror");
		appendFlag(args, mojo.forceATN, "-Xforce-atn");
		appendFlag(args, mojo.exactOutputDir, "-Xexact-output-dir");
		String fmt = Antlr4MojoConfigFingerprint.trimmedOrEmpty(mojo.messageFormat);
		if (!fmt.isEmpty()) {
			appendOption(args, "-message-format", fmt);
		}
		appendFlag(args, mojo.longMessages, "-long-messages");
		appendFlag(args, mojo.splitParser, "-split-parser");
		appendFlag(args, mojo.staticLexerDfa, "-static-lexer-dfa");
		appendFlag(args, mojo.staticParserDfa, "-static-parser-dfa");
		appendFlag(args, mojo.boundedLl2, "-bounded-ll2");
		appendFlag(args, mojo.diagAmbiguity, "-diag-ambiguity");
		if (mojo.compileErrorMessages != null) {
			appendOption(args, "-compile-error-messages", mojo.compileErrorMessages.getAbsolutePath());
		}
		if (mojo.checkErrorMessages != null) {
			appendOption(args, "-check-error-messages", mojo.checkErrorMessages.getAbsolutePath());
		}
		appendFlag(args, mojo.requireFullCoverage, "-require-full-coverage");
		appendFlag(args, mojo.genAst, "-gen-ast");
		if (mojo.astSpec != null) {
			appendOption(args, "-ast-spec", mojo.astSpec.getAbsolutePath());
		}
		appendFlag(args, mojo.flatCst, "-flat-cst");
		appendFlag(args, mojo.perfLint, "-perf-lint");
		appendFlag(args, mojo.greenCst, "-green-cst");
		appendOptionsAndArguments(args, mojo.options, mojo.arguments);
		return args;
	}

	static void appendFlag(List<String> args, boolean enabled, String flag) {
		if (enabled) {
			args.add(flag);
		}
	}

	static void appendOption(List<String> args, String flag, String value) {
		args.add(flag);
		args.add(value);
	}

	private static void appendOptionsAndArguments(
		List<String> args,
		Map<String, String> options,
		List<String> arguments)
	{
		if (options != null) {
			for (Map.Entry<String, String> option : options.entrySet()) {
				if (option.getKey() != null) {
					args.add("-D" + option.getKey() + "=" + option.getValue());
				}
			}
		}
		if (arguments != null) {
			args.addAll(arguments);
		}
	}
}
