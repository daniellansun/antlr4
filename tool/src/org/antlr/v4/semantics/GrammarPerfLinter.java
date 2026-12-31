/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.codegen.JavaFastPathPerfLint;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Strictly opt-in ({@code -perf-lint}) read-only grammar performance linter.
 *
 * <p>Runs a composable list of read-only {@link PerfLintPass}es over a
 * processed, error-free grammar and emits every advisory exclusively through
 * {@link org.antlr.v4.tool.ErrorManager#info(String)}, which increments
 * neither error nor warning counts so {@code -Werror} never fails on a
 * performance advisory. {@link org.antlr.v4.Tool} references this class only
 * behind its {@code perf_lint} flag, so default runs never load it.</p>
 *
 * <p>Diagnostic families:</p>
 * <ul>
 *   <li>{@code PL101}&ndash;{@code PL109}: non-LL(1) decisions with colliding
 *       token witnesses ({@code SLL(2)}-resolvable, shared-prefix
 *       {@code @leftfactor} candidates, or unbounded ALL(*)), right-recursive
 *       list rules, ambiguous nested closures, zero-token rule-call cycles,
 *       un-allow-listed semantic predicates in multi-alt decisions, verified
 *       static ambiguity / SLL-to-LL counterexamples ({@code PL106}/{@code PL107}),
 *       and CoStar++ inter-procedural post-predicate / action-mutated
 *       predicate diagnostics ({@code PL108}/{@code PL109});</li>
 *   <li>{@code PL201}&ndash;{@code PL204}: Java code generation fast-path
 *       disqualification reasons ({@code JavaPrecedenceSwitchOptimizer},
 *       {@code deferredAltBlock}), rules approaching HotSpot's
 *       {@code DontCompileHugeMethods} ({@code 8,000 B}) cliff, and opt-in
 *       {@code -flat-cst} ({@code FlatCst}) disqualification reasons;</li>
 *   <li>{@code PL301}&ndash;{@code PL304}: lexer modes/rules disqualified from
 *       {@code FlatLexerTable} or {@code fastSkipLo}/{@code fastHiddenLo},
 *       redundant nested lexer quantifiers, unused fragment rules, and sound
 *       minterm-DFA complete lexer rule-shadowing diagnostics
 *       ({@code PL304}).</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public final class GrammarPerfLinter {
	private GrammarPerfLinter() {
	}

	/**
	 * Lints {@code g} and emits each advisory, followed by a one-line summary,
	 * through {@code g.tool.errMgr.info(String)}.
	 *
	 * @param g a processed grammar whose semantic analysis, ATN construction,
	 *          and decision analysis completed without errors
	 * @return the number of advisories emitted (excluding the summary line)
	 */
	public static int lint(Grammar g) {
		if (g == null) {
			return 0;
		}
		List<String> lines = analyze(g);
		if (g.tool != null && g.tool.errMgr != null) {
			for (String line : lines) {
				g.tool.errMgr.info(line);
			}
		}
		return Math.max(0, lines.size() - 1);
	}

	/**
	 * Runs every applicable built-in pass over {@code g} without emitting
	 * output to {@link org.antlr.v4.tool.ErrorManager}.
	 *
	 * @param g a processed grammar whose ATN has been built
	 * @return the rendered advisories sorted by location, followed by one
	 *         summary line
	 */
	public static List<String> analyze(Grammar g) {
		return analyze(g, defaultPasses());
	}

	/**
	 * Runs the supplied passes over {@code g} and returns the rendered
	 * advisories followed by one summary line. Package-private extension point
	 * for composing additional passes (such as future lexer rule-shadowing
	 * diagnostics) and unit testing.
	 *
	 * @param g the processed grammar to analyze
	 * @param passes ordered passes to run
	 * @return rendered advisories followed by one summary line
	 */
	static List<String> analyze(Grammar g, List<PerfLintPass> passes) {
		if (g == null) {
			return Collections.emptyList();
		}
		PerfLintReport report = new PerfLintReport(g);
		for (PerfLintPass pass : passes) {
			if (pass == null || !pass.appliesTo(g)) {
				continue;
			}
			pass.run(g, report);
		}
		List<String> lines = report.render();
		List<String> result = new ArrayList<String>(lines.size() + 1);
		result.addAll(lines);
		String file = g.fileName != null ? g.fileName : g.name;
		result.add("perf-lint: " + file + ": " + lines.size()
			+ (lines.size() == 1 ? " advisory" : " advisories")
			+ " for " + g.getTypeString() + " grammar " + g.name);
		return Collections.unmodifiableList(result);
	}

	/**
	 * Returns the ordered list of built-in {@link PerfLintPass} instances.
	 *
	 * @return built-in passes
	 */
	static List<PerfLintPass> defaultPasses() {
		return Arrays.<PerfLintPass>asList(
			new StructuralCliffLint(),
			new LookaheadCliffLint(),
			new ZeroTokenCycleLint(),
			new ActionPredicatePurityLint(),
			new AmbiguityCounterexampleLint(),
			new JavaFastPathPassAdapter(),
			new LexerFastPathLint(),
			new LexerRuleShadowingAnalyzer()
		);
	}

	/**
	 * Bridges {@link JavaFastPathPerfLint} in {@code org.antlr.v4.codegen}
	 * into the {@link PerfLintPass} pipeline without leaking package-private
	 * semantics types across packages.
	 */
	private static final class JavaFastPathPassAdapter implements PerfLintPass {
		/**
		 * Creates an empty java fast path pass adapter.
		 */
		JavaFastPathPassAdapter() {
		}

		/**
		 * Returns whether {@code g} is a parser grammar, with an ATN and rules, that targets Java.
		 *
		 * @param g grammar being processed
		 * @return {@code true} when {@code g} is not a lexer, has an ATN and rules, and targets Java or sets no language
		 * @since 4.13.2.25
		 */
		@Override
		public boolean appliesTo(Grammar g) {
			if (g.isLexer() || g.atn == null || g.rules == null) {
				return false;
			}
			String lang = g.getOptionString("language");
			return lang == null || "Java".equals(lang);
		}

		/**
		 * Run.
		 *
		 * @param g grammar being processed
		 * @param report the report
		 * @since 4.13.2.25
		 */
		@Override
		public void run(Grammar g, PerfLintReport report) {
			List<JavaFastPathPerfLint.Finding> findings = JavaFastPathPerfLint.analyze(g);
			for (JavaFastPathPerfLint.Finding f : findings) {
				report.add(f.code, f.location, f.message);
			}
		}
	}
}
