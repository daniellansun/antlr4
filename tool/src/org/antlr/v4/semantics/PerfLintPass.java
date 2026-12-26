/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.tool.Grammar;

/**
 * Package-private extension hook for a single read-only analysis pass of the
 * opt-in {@code -perf-lint} grammar performance linter
 * ({@link GrammarPerfLinter}).
 *
 * <p>Passes must never mutate the grammar, its AST, or its ATN, and must never
 * report through {@link org.antlr.v4.tool.ErrorManager} error or warning
 * channels; all findings go to the supplied {@link PerfLintReport}, which the
 * linter emits solely as informational messages. Future diagnostic families
 * (such as lexer regex-shadowing diagnostics) plug in by implementing this
 * interface and registering in {@link GrammarPerfLinter#defaultPasses()}.</p>
 */
interface PerfLintPass {
	/**
	 * Returns whether this pass applies to {@code g} (for example only to
	 * lexer grammars, or only to parser grammars targeting Java).
	 *
	 * @param g the processed grammar about to be linted
	 * @return {@code true} if {@link #run} should be invoked for {@code g}
	 */
	boolean appliesTo(Grammar g);

	/**
	 * Analyzes {@code g} and records every finding in {@code report}.
	 *
	 * @param g the processed, error-free grammar (AST, rules, and ATN built)
	 * @param report the sink collecting advisories for {@code g}
	 */
	void run(Grammar g, PerfLintReport report);
}
