/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

/**
 * Renders opt-in {@code FlatCst} entry points ({@code <rule>Flat()}) and shared
 * private recursive workers ({@code _<rule>_flat} / {@code _<rule>_green}) plus
 * companion precedence, LL(2), and outlined-arm helpers parameterized by
 * {@link EmitContext} for both {@code -flat-cst} and {@code -green-cst}.
 */
final class FlatCstRuleEmitter {
	static final String FLAT_DRIVER_TYPE = "FlatCstBuilder";
	static final String GREEN_DRIVER_TYPE = "org.antlr.v4.runtime.incremental.GreenCstParserDriver";

	/**
	 * State shared while lowering one rule to compiled flat or green CST source.
	 */
	static final class EmitContext {
		/**
		 * Parser model being lowered.
		 */
		final Parser parser;
		/**
		 * Grammar that owns the rule.
		 */
		final Grammar grammar;
		/**
		 * Name of the rule being lowered.
		 */
		final String ruleName;
		/**
		 * ATN start-state number of the rule.
		 */
		final int startState;
		/**
		 * {@code true} when the rule is directly left-recursive.
		 */
		final boolean inLeftRecRule;
		/**
		 * Broad eligibility plan for expanded {@code -flat-cst} lowering, or {@code null} on strict pure grammars.
		 */
		final FlatCstBroadEligibilityHelper.Plan plan;
		/**
		 * Read-only single-token label names tracked as primitive node indices in this rule, or {@code null}.
		 */
		final java.util.Set<String> readOnlyTokenLabels;
		/**
		 * {@code true} when emitting incremental {@code GreenCst} worker/helper methods.
		 */
		final boolean greenMode;
		/**
		 * Driver parameter type name ({@value #FLAT_DRIVER_TYPE} or {@value #GREEN_DRIVER_TYPE}).
		 */
		final String driverTypeName;
		/**
		 * Local driver variable name ({@code "_fc"} for flat CST, {@code "_gc"} for green CST).
		 */
		final String driverVar;
		/**
		 * Suffix appended to private workers and helpers ({@code "_flat"} or {@code "_green"}).
		 */
		final String workerSuffix;
		/**
		 * Prefix for direct precedence switch helpers ({@code "_precSwitchFlat"} or {@code "_precSwitchGreen"}).
		 */
		final String precPrefix;
		/**
		 * {@code true} when the outermost alternative wrapper should not be emitted again.
		 */
		boolean skipRootOuterAlt;
		/**
		 * Operation already proved by the surrounding flat decision, or {@code null}.
		 */
		SrcOp flatVerifiedOp;

		EmitContext(Parser parser, Grammar grammar, RuleFunction rf, boolean inLeftRecRule) {
			this(parser, grammar, rf, inLeftRecRule, null, false);
		}

		EmitContext(Parser parser, Grammar grammar, RuleFunction rf, boolean inLeftRecRule,
					FlatCstBroadEligibilityHelper.Plan plan) {
			this(parser, grammar, rf, inLeftRecRule, plan, false);
		}

		EmitContext(Parser parser, Grammar grammar, RuleFunction rf, boolean inLeftRecRule,
					FlatCstBroadEligibilityHelper.Plan plan, boolean greenMode) {
			this.parser = parser;
			this.grammar = grammar;
			this.ruleName = rf.name;
			this.startState = rf.startState.stateNumber;
			this.inLeftRecRule = inLeftRecRule;
			this.plan = plan;
			this.readOnlyTokenLabels = plan != null ? plan.readOnlyTokenLabels.get(rf.name) : null;
			this.greenMode = greenMode;
			this.driverTypeName = greenMode ? GREEN_DRIVER_TYPE : FLAT_DRIVER_TYPE;
			this.driverVar = greenMode ? "_gc" : "_fc";
			this.workerSuffix = greenMode ? "_green" : "_flat";
			this.precPrefix = greenMode ? "_precSwitchGreen" : "_precSwitchFlat";
		}

		/**
		 * Returns a fresh copy with transient per-method state reset for outlined helpers.
		 *
		 * @return cloned {@link EmitContext} with transient per-method fields cleared
		 */
		EmitContext copyForHelper() {
			return new EmitContext(this);
		}

		private EmitContext(EmitContext src) {
			this.parser = src.parser;
			this.grammar = src.grammar;
			this.ruleName = src.ruleName;
			this.startState = src.startState;
			this.inLeftRecRule = src.inLeftRecRule;
			this.plan = src.plan;
			this.readOnlyTokenLabels = src.readOnlyTokenLabels;
			this.greenMode = src.greenMode;
			this.driverTypeName = src.driverTypeName;
			this.driverVar = src.driverVar;
			this.workerSuffix = src.workerSuffix;
			this.precPrefix = src.precPrefix;
		}
	}

	static final class LocalNeeds {
		boolean needsLa;
		boolean needsAlt;
	}

	private FlatCstRuleEmitter() {
	}

	static void emitRule(Parser parser, Grammar g, RuleFunction rf, List<String> out) throws IOException {
		emitRule(parser, g, rf, null, out);
	}

	static void emitRule(Parser parser, Grammar g, RuleFunction rf,
						 FlatCstBroadEligibilityHelper.Plan plan, List<String> out) throws IOException {
		boolean isLeftRec = rf instanceof LeftRecursiveRuleFunction;
		if (plan == null || plan.entryEligible.contains(rf.name)) {
			out.add(renderPublicEntry(rf, isLeftRec, plan));
		}
		EmitContext ctx = new EmitContext(parser, g, rf, isLeftRec, plan, false);
		emitWorkerAndHelpers(ctx, rf, out);
	}

	/**
	 * Renders the shared private worker and any direct precedence switch,
	 * outlined-alternative, and direct LL(2) helpers for either flat or green CST mode.
	 *
	 * @param ctx mode-parameterized rule emission context
	 * @param rf rule function model being lowered
	 * @param out destination list receiving rendered Java method declarations
	 * @throws IOException if writing to the underlying buffer fails
	 */
	static void emitWorkerAndHelpers(EmitContext ctx, RuleFunction rf, List<String> out) throws IOException {
		out.add(renderPrivateWorker(ctx, rf));
		if (ctx.inLeftRecRule) {
			StarBlock.DirectPrecSwitch dps = ((LeftRecursiveRuleFunction) rf).directPrecSwitch;
			if (dps != null) {
				out.add(renderDirectPrecSwitch(ctx, dps));
			}
		}
		if (rf.outlinedAltHelpers != null && !rf.outlinedAltHelpers.isEmpty()) {
			for (int i = 0, n = rf.outlinedAltHelpers.size(); i < n; i++) {
				out.add(renderOutlinedAltHelper(ctx.copyForHelper(), rf.outlinedAltHelpers.get(i)));
			}
		}
		if (rf.directLl2Switches != null && !rf.directLl2Switches.isEmpty()) {
			for (int i = 0, n = rf.directLl2Switches.size(); i < n; i++) {
				out.add(renderDirectLl2Switch(ctx, rf.directLl2Switches.get(i)));
			}
		}
	}

	private static String renderPublicEntry(RuleFunction rf, boolean isLeftRec,
											FlatCstBroadEligibilityHelper.Plan plan) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		DirectJavaRuleEmitter.emitModifiers(w, rf.modifiers, "public final ");
		String worker = plan != null ? plan.workerName(rf.name) : rf.name;
		w.s("FlatCst ").s(rf.name).ln("Flat() throws RecognitionException {")
			.ln("\tFlatCstBuilder _fc = FlatCstBuilder.begin(this);")
			.ln("\ttry {")
			.s("\t\t_").s(worker).s("_flat(_fc, getState()");
		if (isLeftRec) {
			w.s(", 0");
		}
		w.ln(");")
			.ln("\t\treturn _fc.finish();")
			.ln("\t}")
			.ln("\tfinally {")
			.ln("\t\t_fc.end();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static String renderPrivateWorker(EmitContext ctx, RuleFunction rf) throws IOException {
		StringWriter sw = new StringWriter(512);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		LocalNeeds locals = new LocalNeeds();
		scanLocalNeeds(rf.code, locals);

		String worker = ctx.plan != null ? ctx.plan.workerName(rf.name) : rf.name;
		w.s("private void _").s(worker).s(ctx.workerSuffix)
			.s("(").s(ctx.driverTypeName).s(" ").s(ctx.driverVar).s(", int _inv");
		if (ctx.inLeftRecRule) {
			w.s(", int _p");
		}
		emitBroadArgs(w, ctx, rf);
		w.ln(") throws RecognitionException {");

		emitWorkerEntry(w, ctx, rf);
		emitBroadLocals(w, ctx, rf);

		w.ln("\ttry {");
		if (locals.needsLa) {
			w.ln("\t\tint _la;");
		}
		if (locals.needsAlt) {
			w.ln("\t\tint _alt;");
		}
		emitNamedAction(w, ctx, rf, "init");
		w.push("\t\t");
		boolean emitted = FlatCstOpEmitter.emitSrcOps(w, ctx, rf.code, true);
		w.pop();
		if (emitted) {
			w.nl();
		}
		emitNamedAction(w, ctx, rf, "after");
		w.ln("\t}");
		emitCatchBlock(w, ctx, rf);
		w.ln("\tfinally {");
		if (ctx.plan != null && rf.finallyAction != null && !FlatCstOpEmitter.isSkippedFlatOp(rf.finallyAction)) {
			w.push("\t\t");
			FlatCstBroadEligibilityHelper.emitFlatChunks(w, rf.finallyAction.chunks);
			w.pop().nl();
		}
		w.s("\t\t").s(ctx.driverVar)
			.ln(ctx.inLeftRecRule ? ".unrollRecursion(_recMark);" : ".exitRule();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static void emitWorkerEntry(DirectJavaWriter w, EmitContext ctx, RuleFunction rf) throws IOException {
		String dv = ctx.driverVar;
		if (ctx.greenMode) {
			w.s("\tif (").s(dv).s(".tryReuseRule(RULE_").s(rf.name)
				.ln(ctx.inLeftRecRule ? ", _inv, _p)) return;" : ", _inv)) return;");
		}
		if (ctx.inLeftRecRule) {
			w.s("\tint _recMark = ").s(dv).s(".enterRecursionRule(RULE_").s(rf.name).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv, _p);");
		}
		else if (rf.code != null && rf.code.size() == 1 && rf.code.get(0) instanceof CodeBlockForOuterMostAlt) {
			CodeBlockForOuterMostAlt soleOuter = (CodeBlockForOuterMostAlt) rf.code.get(0);
			int altNum = soleOuter.alt != null ? soleOuter.alt.altNum : 1;
			w.s("\t").s(dv).s(".enterRule(RULE_").s(rf.name).s(", ").i(altNum).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv);");
			ctx.skipRootOuterAlt = true;
		}
		else {
			w.s("\t").s(dv).s(".enterRule(RULE_").s(rf.name).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv);");
		}
	}

	private static void emitBroadArgs(DirectJavaWriter w, EmitContext ctx, RuleFunction rf) throws IOException {
		if (ctx.plan != null && rf.rule != null && rf.rule.args != null) {
			for (org.antlr.v4.tool.Attribute a : rf.rule.args.attributes.values()) {
				w.s(", ").s(a.decl);
			}
		}
	}

	private static void emitBroadLocals(DirectJavaWriter w, EmitContext ctx, RuleFunction rf) throws IOException {
		if (ctx.plan != null && rf.rule != null && rf.rule.locals != null) {
			for (org.antlr.v4.tool.Attribute a : rf.rule.locals.attributes.values()) {
				w.s("\t").s(a.decl);
				if (a.initValue == null) {
					w.s(" = ").s(defaultZeroExpr(a.type));
				}
				w.ln(";");
			}
		}
		if (ctx.readOnlyTokenLabels != null) {
			for (String lbl : ctx.readOnlyTokenLabels) {
				w.s("\tint _lbl_").s(lbl).ln(" = -1;");
			}
		}
	}

	private static void emitNamedAction(DirectJavaWriter w, EmitContext ctx, RuleFunction rf, String name)
		throws IOException
	{
		org.antlr.v4.codegen.model.Action act = (ctx.plan != null && rf.namedActions != null)
			? rf.namedActions.get(name) : null;
		if (act != null && !FlatCstOpEmitter.isSkippedFlatOp(act)) {
			w.push("\t\t");
			FlatCstBroadEligibilityHelper.emitFlatChunks(w, act.chunks);
			w.pop().nl();
		}
	}

	private static void emitCatchBlock(DirectJavaWriter w, EmitContext ctx, RuleFunction rf) throws IOException {
		if (ctx.plan != null && rf.exceptions != null && !rf.exceptions.isEmpty()) {
			for (int i = 0, n = rf.exceptions.size(); i < n; i++) {
				org.antlr.v4.codegen.model.ExceptionClause ec = rf.exceptions.get(i);
				if (ec == null) {
					continue;
				}
				w.s("\tcatch (");
				FlatCstBroadEligibilityHelper.emitFlatChunks(w, ec.catchArg.chunks);
				w.ln(") {").push("\t\t");
				FlatCstBroadEligibilityHelper.emitFlatChunks(w, ec.catchAction.chunks);
				w.pop().nl().ln("\t}");
			}
			return;
		}
		w.ln("\tcatch (RecognitionException re) {")
			.s("\t\t").s(ctx.driverVar).ln(".recover(re);")
			.ln("\t}");
	}

	private static String defaultZeroExpr(String type) {
		if ("boolean".equals(type)) return "false";
		if ("byte".equals(type) || "short".equals(type) || "int".equals(type)
				|| "long".equals(type) || "char".equals(type)
				|| "float".equals(type) || "double".equals(type)) {
			return "0";
		}
		return "null";
	}

	private static String renderDirectPrecSwitch(EmitContext ctx, StarBlock.DirectPrecSwitch dps) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		String dv = ctx.driverVar;
		w.s("private int ").s(ctx.precPrefix).i(dps.outerDecision)
			.s("(").s(ctx.driverTypeName).s(" ").s(dv).ln(", int _p, int _pstate) throws RecognitionException {")
			.s("\tif (").s(dv).ln(".canDirectPrecSwitch()) {")
			.s("\t\tswitch (").s(dv).ln(".syncLa(_pstate)) {").push("\t\t");
		for (int i = 0, n = dps.cases.size(); i < n; i++) {
			if (i > 0) {
				w.nl();
			}
			StarBlock.PrecCase c = dps.cases.get(i);
			for (int j = 0, m = c.tokenNames.size(); j < m; j++) {
				if (j > 0) {
					w.c(' ');
				}
				w.s("case ").s(c.tokenNames.get(j)).c(':');
			}
			w.s(" return _p <= ").i(c.prec).s(" ? ").i(c.altNum).s(" : 0;");
		}
		w.pop().nl()
			.ln("\t\tdefault: return 0;")
			.ln("\t\t}")
			.ln("\t}")
			.s("\treturn ").s(dv).s(".syncPredict(_pstate, ").i(dps.outerDecision)
			.s(") == ").i(dps.continueAlt).ln(" ? -1 : 0;")
			.c('}');
		return sw.toString();
	}

	private static String renderOutlinedAltHelper(EmitContext ctx, OutlinedAltHelper h) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		LocalNeeds locals = new LocalNeeds();
		scanLocalNeeds(h.ops, locals);

		w.s("private final void ").s(h.helperName).s(ctx.workerSuffix)
			.s("(").s(ctx.driverTypeName).s(" ").s(ctx.driverVar);
		if (h.needsPrecParam) {
			w.s(", int _p");
		}
		w.ln(") throws RecognitionException {");
		if (locals.needsLa) {
			w.ln("\tint _la;");
		}
		if (locals.needsAlt) {
			w.ln("\tint _alt;");
		}
		w.push("\t");
		boolean emitted = FlatCstOpEmitter.emitSrcOps(w, ctx, h.ops, true);
		w.pop();
		if (emitted) {
			w.nl();
		}
		w.c('}');
		return sw.toString();
	}

	private static String renderDirectLl2Switch(EmitContext ctx, DirectLL2Switch s) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		String dv = ctx.driverVar;
		if (s.parameterizedState) {
			w.s("private int ").s(s.helperName).s(ctx.workerSuffix)
				.s("(").s(ctx.driverTypeName).s(" ").s(dv).ln(", int _s) throws RecognitionException {")
				.s("\tif (").s(dv).ln(".canDirectPrecSwitch()) {")
				.s("\t\tswitch (").s(dv).ln(".syncLa(_s)) {");
		}
		else {
			w.s("private int ").s(s.helperName).s(ctx.workerSuffix)
				.s("(").s(ctx.driverTypeName).s(" ").s(dv).ln(") throws RecognitionException {")
				.s("\tif (").s(dv).ln(".canDirectPrecSwitch()) {")
				.s("\t\tswitch (").s(dv).s(".syncLa(").i(s.stateNumber).ln(")) {");
		}
		if (s.directCases != null && !s.directCases.isEmpty()) {
			for (int i = 0, n = s.directCases.size(); i < n; i++) {
				w.s("\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, s.directCases.get(i));
				w.nl();
			}
		}
		for (int i = 0, n = s.collisionArms.size(); i < n; i++) {
			DirectLL2Switch.CollisionArm arm = s.collisionArms.get(i);
			w.s("\t\tcase ").s(arm.tokenName).ln(":")
				.s("\t\t\tswitch (").s(dv).ln(".la(2)) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.ln("\t\t\tbreak;");
		}
		w.ln("\t\t}")
			.s("\t\treturn ").s(dv).s(".adaptivePredict(").i(s.decision).ln(");")
			.ln("\t}");
		if (s.parameterizedState) {
			w.s("\treturn ").s(dv).s(".syncPredict(_s, ").i(s.decision).ln(");").c('}');
		}
		else {
			w.s("\treturn ").s(dv).s(".syncPredict(").i(s.stateNumber).s(", ").i(s.decision).ln(");").c('}');
		}
		return sw.toString();
	}

	static void scanLocalNeeds(List<? extends SrcOp> ops, LocalNeeds needs) {
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			scanOpNeeds(ops.get(i), needs);
		}
	}

	private static void scanOpNeeds(SrcOp op, LocalNeeds needs) {
		if (op == null || FlatCstOpEmitter.isSkippedFlatOp(op)) {
			return;
		}
		if (op instanceof MatchSet) {
			MatchSet m = (MatchSet) op;
			if (op instanceof MatchNotSet
					|| (!m.verifiedLL1 && m.compactSetT1 == null && m.compactSetBitset == null)) {
				needs.needsLa = true;
			}
		}
		else if (op instanceof CaptureNextTokenType) {
			if ("_la".equals(((CaptureNextTokenType) op).varName)) {
				needs.needsLa = true;
			}
		}
		else if (op instanceof InlineOpGroup) {
			scanLocalNeeds(((InlineOpGroup) op).ops, needs);
		}
		else if (op instanceof CodeBlockForAlt) {
			CodeBlockForAlt blk = (CodeBlockForAlt) op;
			scanLocalNeeds(blk.preamble, needs);
			scanLocalNeeds(blk.ops, needs);
		}
		else if (op instanceof Choice) {
			scanChoiceNeeds((Choice) op, needs);
		}
	}

	private static void scanChoiceNeeds(Choice c, LocalNeeds needs) {
		scanLocalNeeds(c.preamble, needs);
		if (!scanLl1ChoiceNeeds(c, needs)) {
			scanGeneralChoiceNeeds(c, needs);
		}
		scanLocalNeeds(c.alts, needs);
	}

	private static boolean scanLl1ChoiceNeeds(Choice c, LocalNeeds needs) {
		if (c instanceof LL1AltBlock) {
			scanLl1AltBlockNeeds((LL1AltBlock) c, needs);
			return true;
		}
		if (c instanceof LL1OptionalBlock) {
			if (hasNonEmpty(((LL1OptionalBlock) c).altTests)) {
				needs.needsLa = true;
			}
			return true;
		}
		if (c instanceof LL1OptionalBlockSingleAlt) {
			needs.needsLa |= ((LL1OptionalBlockSingleAlt) c).getSingleTokenMatch() == null;
			return true;
		}
		if (c instanceof LL1StarBlockSingleAlt) {
			needs.needsLa |= ((LL1StarBlockSingleAlt) c).getSingleTokenMatch() == null;
			return true;
		}
		if (c instanceof LL1PlusBlockSingleAlt) {
			needs.needsLa = true;
			return true;
		}
		return false;
	}

	private static void scanLl1AltBlockNeeds(LL1AltBlock ll1, LocalNeeds needs) {
		if (hasNonEmpty(ll1.altTests) || ll1.defaultArmTest != null) {
			needs.needsLa = true;
		}
		if (ll1.defaultArmAlt != null) {
			scanOpNeeds(ll1.defaultArmAlt, needs);
		}
	}

	private static boolean hasNonEmpty(List<?> list) {
		return list != null && !list.isEmpty();
	}

	private static void scanGeneralChoiceNeeds(Choice c, LocalNeeds needs) {
		if (c instanceof AltBlock && !(c instanceof OptionalBlock)) {
			needs.needsAlt |= ((AltBlock) c).compactTwoAlt;
		}
		else if (c instanceof StarBlock) {
			needs.needsAlt |= ((StarBlock) c).getSingleTokenMatch() == null;
		}
		else if (c instanceof PlusBlock) {
			needs.needsAlt = true;
		}
	}
}
