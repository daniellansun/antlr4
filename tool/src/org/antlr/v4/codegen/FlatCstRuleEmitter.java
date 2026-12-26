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
import java.util.Collection;
import java.util.List;

/**
 * Renders opt-in {@code FlatCst} entry points ({@code <rule>Flat()}),
 * private recursive workers ({@code _<rule>_flat(FlatCstBuilder _fc, int _inv[, int _p])}),
 * and companion flat precedence, LL(2), and outlined-arm helpers.
 */
final class FlatCstRuleEmitter {
	static final class EmitContext {
		final Parser parser;
		final Grammar grammar;
		final String ruleName;
		final int startState;
		final boolean inLeftRecRule;
		boolean skipRootOuterAlt;
		SrcOp flatVerifiedOp;

		EmitContext(Parser parser, Grammar grammar, RuleFunction rf, boolean inLeftRecRule) {
			this.parser = parser;
			this.grammar = grammar;
			this.ruleName = rf.name;
			this.startState = rf.startState.stateNumber;
			this.inLeftRecRule = inLeftRecRule;
		}
	}

	private static final class LocalNeeds {
		boolean needsLa;
		boolean needsAlt;
	}

	private FlatCstRuleEmitter() {
	}

	static void emitRule(Parser parser, Grammar g, RuleFunction rf, List<String> out) throws IOException {
		boolean isLeftRec = rf instanceof LeftRecursiveRuleFunction;
		out.add(renderPublicEntry(rf, isLeftRec));
		out.add(renderPrivateWorker(parser, g, rf, isLeftRec));

		if (isLeftRec) {
			StarBlock.DirectPrecSwitch dps = ((LeftRecursiveRuleFunction) rf).directPrecSwitch;
			if (dps != null) {
				out.add(renderDirectPrecSwitchFlat(dps));
			}
		}
		if (rf.outlinedAltHelpers != null && !rf.outlinedAltHelpers.isEmpty()) {
			for (int i = 0, n = rf.outlinedAltHelpers.size(); i < n; i++) {
				out.add(renderOutlinedAltHelperFlat(parser, g, rf, isLeftRec, rf.outlinedAltHelpers.get(i)));
			}
		}
		if (rf.directLl2Switches != null && !rf.directLl2Switches.isEmpty()) {
			for (int i = 0, n = rf.directLl2Switches.size(); i < n; i++) {
				out.add(renderDirectLl2SwitchFlat(rf.directLl2Switches.get(i)));
			}
		}
	}

	private static String renderPublicEntry(RuleFunction rf, boolean isLeftRec) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		emitModifiers(w, rf.modifiers, "public final ");
		w.s("FlatCst ").s(rf.name).ln("Flat() throws RecognitionException {")
			.ln("\tFlatCstBuilder _fc = FlatCstBuilder.begin(this);")
			.ln("\ttry {")
			.s("\t\t_").s(rf.name).s("_flat(_fc, getState()").s(isLeftRec ? ", 0);" : ");").nl()
			.ln("\t\treturn _fc.finish();")
			.ln("\t}")
			.ln("\tfinally {")
			.ln("\t\t_fc.end();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static String renderPrivateWorker(Parser parser, Grammar g, RuleFunction rf, boolean isLeftRec)
			throws IOException {
		StringWriter sw = new StringWriter(512);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		EmitContext ctx = new EmitContext(parser, g, rf, isLeftRec);
		LocalNeeds locals = new LocalNeeds();
		scanLocalNeeds(rf.code, locals);

		w.s("private void _").s(rf.name).s("_flat(FlatCstBuilder _fc, int _inv");
		if (isLeftRec) {
			w.s(", int _p");
		}
		w.ln(") throws RecognitionException {");

		if (isLeftRec) {
			w.s("\tint _recMark = _fc.enterRecursionRule(RULE_").s(rf.name).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv, _p);");
		}
		else if (rf.code != null && rf.code.size() == 1 && rf.code.get(0) instanceof CodeBlockForOuterMostAlt) {
			CodeBlockForOuterMostAlt soleOuter = (CodeBlockForOuterMostAlt) rf.code.get(0);
			int altNum = soleOuter.alt != null ? soleOuter.alt.altNum : 1;
			w.s("\t_fc.enterRule(RULE_").s(rf.name).s(", ").i(altNum).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv);");
			ctx.skipRootOuterAlt = true;
		}
		else {
			w.s("\t_fc.enterRule(RULE_").s(rf.name).s(", ")
				.i(rf.startState.stateNumber).ln(", _inv);");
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
			.ln("\t\t_fc.recover(re);")
			.ln("\t}")
			.ln("\tfinally {")
			.ln(isLeftRec ? "\t\t_fc.unrollRecursion(_recMark);" : "\t\t_fc.exitRule();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}

	private static String renderDirectPrecSwitchFlat(StarBlock.DirectPrecSwitch dps) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		w.s("private int _precSwitchFlat").i(dps.outerDecision)
			.ln("(FlatCstBuilder _fc, int _p, int _pstate) throws RecognitionException {")
			.ln("\tif (_fc.canDirectPrecSwitch()) {")
			.ln("\t\tswitch (_fc.syncLa(_pstate)) {").push("\t\t");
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
			.s("\treturn _fc.syncPredict(_pstate, ").i(dps.outerDecision)
			.s(") == ").i(dps.continueAlt).ln(" ? -1 : 0;")
			.c('}');
		return sw.toString();
	}

	private static String renderOutlinedAltHelperFlat(Parser parser,
													  Grammar g,
													  RuleFunction rf,
													  boolean isLeftRec,
													  OutlinedAltHelper h) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		EmitContext ctx = new EmitContext(parser, g, rf, isLeftRec);
		LocalNeeds locals = new LocalNeeds();
		scanLocalNeeds(h.ops, locals);

		w.s("private final void ").s(h.helperName).s("_flat(FlatCstBuilder _fc");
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

	private static String renderDirectLl2SwitchFlat(DirectLL2Switch s) throws IOException {
		StringWriter sw = new StringWriter(256);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		w.s("private int ").s(s.helperName).ln("_flat(FlatCstBuilder _fc) throws RecognitionException {")
			.ln("\tif (_fc.canDirectPrecSwitch()) {")
			.s("\t\tswitch (_fc.syncLa(").i(s.stateNumber).ln(")) {");
		if (s.directCases != null && !s.directCases.isEmpty()) {
			for (int i = 0, n = s.directCases.size(); i < n; i++) {
				w.s("\t\t");
				emitDirectLl2Case(w, s.directCases.get(i));
				w.nl();
			}
		}
		for (int i = 0, n = s.collisionArms.size(); i < n; i++) {
			DirectLL2Switch.CollisionArm arm = s.collisionArms.get(i);
			w.s("\t\tcase ").s(arm.tokenName).ln(":")
				.ln("\t\t\tswitch (_fc.la(2)) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.ln("\t\t\tbreak;");
		}
		w.ln("\t\t}")
			.s("\t\treturn _fc.adaptivePredict(").i(s.decision).ln(");")
			.ln("\t}")
			.s("\treturn _fc.syncPredict(").i(s.stateNumber).s(", ").i(s.decision).ln(");")
			.c('}');
		return sw.toString();
	}

	private static void emitDirectLl2Case(DirectJavaWriter w, DirectLL2Switch.DirectCase c) throws IOException {
		for (int i = 0; i < c.tokenNames.length; i++) {
			if (i > 0) {
				w.c(' ');
			}
			w.s("case ").s(c.tokenNames[i]).c(':');
		}
		w.s(" return ").i(c.altNum).c(';');
	}

	private static void emitModifiers(DirectJavaWriter w, Collection<String> mods, String fallback) throws IOException {
		if (mods != null && !mods.isEmpty()) {
			for (String m : mods) {
				w.s(m).c(' ');
			}
		}
		else {
			w.s(fallback);
		}
	}

	private static void scanLocalNeeds(List<? extends SrcOp> ops, LocalNeeds needs) {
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
			Choice c = (Choice) op;
			scanLocalNeeds(c.preamble, needs);
			if (c instanceof LL1AltBlock) {
				LL1AltBlock ll1 = (LL1AltBlock) c;
				if ((ll1.altTests != null && !ll1.altTests.isEmpty()) || ll1.defaultArmTest != null) {
					needs.needsLa = true;
				}
				if (ll1.defaultArmAlt != null) {
					scanOpNeeds(ll1.defaultArmAlt, needs);
				}
			}
			else if (c instanceof LL1OptionalBlock) {
				LL1OptionalBlock opt = (LL1OptionalBlock) c;
				if (opt.altTests != null && !opt.altTests.isEmpty()) {
					needs.needsLa = true;
				}
			}
			else if (c instanceof LL1OptionalBlockSingleAlt) {
				if (((LL1OptionalBlockSingleAlt) c).getSingleTokenMatch() == null) {
					needs.needsLa = true;
				}
			}
			else if (c instanceof LL1StarBlockSingleAlt) {
				if (((LL1StarBlockSingleAlt) c).getSingleTokenMatch() == null) {
					needs.needsLa = true;
				}
			}
			else if (c instanceof LL1PlusBlockSingleAlt) {
				needs.needsLa = true;
			}
			else if (c instanceof AltBlock && !(c instanceof OptionalBlock)) {
				if (((AltBlock) c).compactTwoAlt) {
					needs.needsAlt = true;
				}
			}
			else if (c instanceof StarBlock) {
				if (((StarBlock) c).getSingleTokenMatch() == null) {
					needs.needsAlt = true;
				}
			}
			else if (c instanceof PlusBlock) {
				needs.needsAlt = true;
			}
			scanLocalNeeds(c.alts, needs);
		}
	}
}
