/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Coordinator for opt-in data-oriented {@code FlatCst} parser code generation
 * ({@link Target#supportsFlatCst()}, {@code -flat-cst}).
 *
 * <p>Loaded lazily only when {@link Target#supportsFlatCst()} returns
 * {@code true}, ensuring zero classloading and {@code 0.00%} Cold Tool
 * overhead for default parser generation. When the grammar satisfies
 * {@link FlatCstEligibilityAnalyzer}, populates {@link Parser#flatCstEnabled}
 * and {@link Parser#flatCstMethods} once on the shared output model so both
 * StringTemplate 4 ({@code Java.stg} / {@code JavaSplitParser.stg}) and
 * {@link DirectJavaMetadataEmitter} render byte-identical output.</p>
 */
final class FlatCstCodeGenSupport {
	/**
	 * Internal signal indicating an unsupported custom {@link org.antlr.v4.codegen.model.SrcOp}
	 * node was encountered while lowering a rule body to flat CST code.
	 */
	static final class UnsupportedFlatOp extends RuntimeException {
		private static final long serialVersionUID = 1L;
		/**
		 * Shared signal that a flat-CST walk hit an operation it cannot lower.
		 */
		static final UnsupportedFlatOp INSTANCE = new UnsupportedFlatOp();

		private UnsupportedFlatOp() {
			super(null, null, false, false);
		}
	}

	private FlatCstCodeGenSupport() {
	}

	/**
	 * Populates opt-in {@code FlatCst} entry methods on {@code parser} if
	 * {@code g} passes static eligibility analysis.
	 *
	 * @param factory active output-model factory
	 * @param g processed parser or combined grammar
	 * @param parser parser output model being built
	 */
	static void populateFlatCst(OutputModelFactory factory, Grammar g, Parser parser) {
		if (factory == null || g == null || parser == null || g.isLexer() || parser.funcs == null) {
			return;
		}
		FlatCstEligibilityAnalyzer.Result eligibility = FlatCstEligibilityAnalyzer.analyze(g);
		FlatCstBroadEligibilityHelper.Plan plan = null;
		if (!eligibility.eligible) {
			plan = resolveBroadPlan(g, parser, eligibility);
			if (plan == null) {
				return;
			}
		}
		List<String> methods = emitFlatCstMethods(g, parser, plan);
		if (methods != null && !methods.isEmpty()) {
			appendFlatCstMethods(parser, methods);
		}
	}

	private static FlatCstBroadEligibilityHelper.Plan resolveBroadPlan(Grammar g,
																	   Parser parser,
																	   FlatCstEligibilityAnalyzer.Result eligibility)
	{
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(g, parser.funcs);
		if (plan.hasAnyEntry()) {
			return plan;
		}
		logSkipReason(g, eligibility);
		return null;
	}

	private static void logSkipReason(Grammar g, FlatCstEligibilityAnalyzer.Result eligibility) {
		if (g.tool != null && !eligibility.reasons.isEmpty()) {
			FlatCstEligibilityAnalyzer.Reason first = eligibility.reasons.get(0);
			String where = first.ruleName != null ? ("rule " + first.ruleName + ": ") : "";
			g.tool.info("Skipping -flat-cst for grammar " + g.name + " (" + where + first.detail + ")");
		}
	}

	private static List<String> emitFlatCstMethods(Grammar g, Parser parser,
												   FlatCstBroadEligibilityHelper.Plan plan)
	{
		List<String> methods = new ArrayList<String>(parser.funcs.size() * 2);
		try {
			for (int i = 0, n = parser.funcs.size(); i < n; i++) {
				RuleFunction rf = parser.funcs.get(i);
				if (plan == null) {
					FlatCstRuleEmitter.emitRule(parser, g, rf, methods);
				}
				else if (plan.reachableWorkers.contains(rf.name)) {
					FlatCstRuleEmitter.emitRule(parser, g, rf, plan, methods);
				}
			}
			return methods;
		}
		catch (UnsupportedFlatOp ex) {
			if (g.tool != null) {
				g.tool.info("Skipping -flat-cst for grammar " + g.name + " (unsupported custom codegen operation)");
			}
			return null;
		}
		catch (IOException ex) {
			throw new IllegalStateException("Unexpected IOException rendering FlatCst methods", ex);
		}
	}

	private static void appendFlatCstMethods(Parser parser, List<String> methods) {
		parser.flatCstEnabled = true;
		if (parser.flatCstMethods == null) {
			parser.flatCstMethods = methods;
		}
		else {
			parser.flatCstMethods.addAll(methods);
		}
	}
}
