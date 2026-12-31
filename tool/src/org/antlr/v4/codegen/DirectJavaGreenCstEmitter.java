/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.FlatCstRuleEmitter.LocalNeeds;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

/**
 * Pure Java 8 ST4-free emitter for compiled incremental {@code GreenCst} parser
 * entry methods ({@code <rule>Green()}, {@code <rule>Green(IncrementalParseSession)}),
 * private {@code _<rule>_green} workers with {@code <= 35 B} {@code tryReuseRule}
 * entry guards, and companion precedence/LL(2)/outlined helpers ({@code NG11}).
 *
 * <p>Uses fully-qualified runtime type names so no extra {@code import} lines
 * are needed in {@code Java.stg} ({@code 0} Δ LOC) or {@code JavaSplitParser.stg},
 * guaranteeing {@code 0}-byte ST4 parity automatically.</p>
 *
 * @since 4.13.2.25
 */
final class DirectJavaGreenCstEmitter {
	private static final String GREEN_CST = "org.antlr.v4.runtime.tree.green.GreenCst";
	private static final String INC_SESSION = "org.antlr.v4.runtime.incremental.IncrementalParseSession";
	private static final String GREEN_DRIVER = "org.antlr.v4.runtime.incremental.GreenCstParserDriver";

	private DirectJavaGreenCstEmitter() {
	}

	static void emitRule(Parser parser, Grammar g, RuleFunction rf, List<String> out) throws IOException {
		boolean isLeftRec = rf instanceof LeftRecursiveRuleFunction;
		out.add(renderPublicEntryNoArg(rf));
		out.add(renderPublicEntrySession(rf, isLeftRec));
		out.add(renderPrivateWorker(parser, g, rf, isLeftRec));

		if (isLeftRec) {
			StarBlock.DirectPrecSwitch dps = ((LeftRecursiveRuleFunction) rf).directPrecSwitch;
			if (dps != null) {
				out.add(renderDirectPrecSwitchGreen(dps));
			}
		}
		if (rf.outlinedAltHelpers != null && !rf.outlinedAltHelpers.isEmpty()) {
			for (int i = 0, n = rf.outlinedAltHelpers.size(); i < n; i++) {
				out.add(renderOutlinedAltHelperGreen(parser, g, rf, isLeftRec, rf.outlinedAltHelpers.get(i)));
			}
		}
		if (rf.directLl2Switches != null && !rf.directLl2Switches.isEmpty()) {
			for (int i = 0, n = rf.directLl2Switches.size(); i < n; i++) {
				out.add(renderDirectLl2SwitchGreen(rf.directLl2Switches.get(i)));
			}
		}
	}

	private static String renderPublicEntryNoArg(RuleFunction rf) throws IOException {
		StringWriter sw = new StringWriter(160);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		DirectJavaRuleEmitter.emitModifiers(w, rf.modifiers, "public final ");
		w.s(GREEN_CST).s(" ").s(rf.name).ln("Green() throws RecognitionException {")
			.s("\treturn ").s(rf.name).ln("Green(null);")
			.c('}');
		return sw.toString();
	}

	private static String renderPublicEntrySession(RuleFunction rf, boolean isLeftRec) throws IOException {
		StringWriter sw = new StringWriter(280);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		DirectJavaRuleEmitter.emitModifiers(w, rf.modifiers, "public final ");
		w.s(GREEN_CST).s(" ").s(rf.name).s("Green(").s(INC_SESSION).ln(" _session) throws RecognitionException {")
			.s("\t").s(GREEN_DRIVER).s(" _gc = ").s(GREEN_DRIVER).ln(".begin(this, _session);")
			.ln("\ttry {")
			.s("\t\t_").s(rf.name).s("_green(_gc, getState()");
		if (isLeftRec) {
			w.s(", 0");
		}
		w.ln(");")
			.ln("\t\treturn _gc.finish();")
			.ln("\t}")
			.ln("\tfinally {")
			.ln("\t\t_gc.end();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static String renderPrivateWorker(Parser parser, Grammar g, RuleFunction rf, boolean isLeftRec)
		throws IOException
	{
		StringWriter sw = new StringWriter(512);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		EmitContext ctx = new EmitContext(parser, g, rf, isLeftRec, null, true);
		LocalNeeds locals = new LocalNeeds();
		FlatCstRuleEmitter.scanLocalNeeds(rf.code, locals);

		w.s("private void _").s(rf.name).s("_green(").s(GREEN_DRIVER).s(" _gc, int _inv");
		if (isLeftRec) {
			w.s(", int _p");
		}
		w.ln(") throws RecognitionException {");

		// Compact <= 35 B incremental subtree reuse guard (P-1..P-7).
		if (isLeftRec) {
			w.s("\tif (_gc.tryReuseRule(RULE_").s(rf.name).ln(", _inv, _p)) return;");
			w.s("\tint _recMark = _gc.enterRecursionRule(RULE_").s(rf.name).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv, _p);");
		}
		else {
			w.s("\tif (_gc.tryReuseRule(RULE_").s(rf.name).ln(", _inv)) return;");
			if (rf.code != null && rf.code.size() == 1 && rf.code.get(0) instanceof CodeBlockForOuterMostAlt) {
				CodeBlockForOuterMostAlt soleOuter = (CodeBlockForOuterMostAlt) rf.code.get(0);
				int altNum = soleOuter.alt != null ? soleOuter.alt.altNum : 1;
				w.s("\t_gc.enterRule(RULE_").s(rf.name).s(", ").i(altNum).s(", ")
					.i(rf.startState.stateNumber).ln(", _inv);");
				ctx.skipRootOuterAlt = true;
			}
			else {
				w.s("\t_gc.enterRule(RULE_").s(rf.name).s(", ")
					.i(rf.startState.stateNumber).ln(", _inv);");
			}
		}

		w.ln("\ttry {");
		if (locals.needsLa) {
			w.ln("\t\tint _la;");
		}
		if (locals.needsAlt) {
			w.ln("\t\tint _alt;");
		}
		w.push("\t\t");
		boolean emitted = FlatCstOpEmitter.emitSrcOps(w, ctx, rf.code, true);
		w.pop();
		if (emitted) {
			w.nl();
		}
		w.ln("\t}")
			.ln("\tcatch (RecognitionException re) {")
			.ln("\t\t_gc.recover(re);")
			.ln("\t}")
			.ln("\tfinally {")
			.ln(isLeftRec ? "\t\t_gc.unrollRecursion(_recMark);" : "\t\t_gc.exitRule();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static String renderDirectPrecSwitchGreen(StarBlock.DirectPrecSwitch dps) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		w.s("private int _precSwitchGreen").i(dps.outerDecision)
			.s("(").s(GREEN_DRIVER).ln(" _gc, int _p, int _pstate) throws RecognitionException {")
			.ln("\tif (_gc.canDirectPrecSwitch()) {")
			.ln("\t\tswitch (_gc.syncLa(_pstate)) {").push("\t\t");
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
			.s("\treturn _gc.syncPredict(_pstate, ").i(dps.outerDecision)
			.s(") == ").i(dps.continueAlt).ln(" ? -1 : 0;")
			.c('}');
		return sw.toString();
	}

	private static String renderOutlinedAltHelperGreen(Parser parser,
													   Grammar g,
													   RuleFunction rf,
													   boolean isLeftRec,
													   OutlinedAltHelper h) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		EmitContext ctx = new EmitContext(parser, g, rf, isLeftRec, null, true);
		LocalNeeds locals = new LocalNeeds();
		FlatCstRuleEmitter.scanLocalNeeds(h.ops, locals);

		w.s("private final void ").s(h.helperName).s("_green(").s(GREEN_DRIVER).s(" _gc");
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

	private static String renderDirectLl2SwitchGreen(DirectLL2Switch s) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		if (s.parameterizedState) {
			w.s("private int ").s(s.helperName).s("_green(").s(GREEN_DRIVER).ln(" _gc, int _s) throws RecognitionException {")
				.ln("\tif (_gc.canDirectPrecSwitch()) {")
				.ln("\t\tswitch (_gc.syncLa(_s)) {");
		}
		else {
			w.s("private int ").s(s.helperName).s("_green(").s(GREEN_DRIVER).ln(" _gc) throws RecognitionException {")
				.ln("\tif (_gc.canDirectPrecSwitch()) {")
				.s("\t\tswitch (_gc.syncLa(").i(s.stateNumber).ln(")) {");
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
				.ln("\t\t\tswitch (_gc.la(2)) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.ln("\t\t\tbreak;");
		}
		w.ln("\t\t}")
			.s("\t\treturn _gc.adaptivePredict(").i(s.decision).ln(");")
			.ln("\t}");
		if (s.parameterizedState) {
			w.s("\treturn _gc.syncPredict(_s, ").i(s.decision).ln(");").c('}');
		}
		else {
			w.s("\treturn _gc.syncPredict(").i(s.stateNumber).s(", ").i(s.decision).ln(");").c('}');
		}
		return sw.toString();
	}
}
