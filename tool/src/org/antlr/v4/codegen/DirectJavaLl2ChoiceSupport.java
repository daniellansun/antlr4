/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm;
import org.antlr.v4.codegen.model.DirectLL2Switch.DirectCase;
import org.antlr.v4.codegen.model.DirectLL2Switch.MaskCase;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch;
import org.antlr.v4.codegen.model.StarBlock.PrecCase;
import org.antlr.v4.codegen.model.StarBlock.PrecLl2Arm;
import org.antlr.v4.codegen.model.StarBlock.PrecMaskCase;

import java.io.IOException;
import java.util.List;

/**
 * Package-private single-author direct-Java emission helper for opt-in bounded
 * strong-{@code SLL(2)} {@link StarBlock} loops, {@link DirectLL2Switch}
 * helpers, and {@link DirectPrecSwitch} helpers (shared by standard Java, ST4
 * Architecture C bridge, {@code -split-parser}, and {@code -flat-cst} /
 * {@code -green-cst} emitters).
 */
final class DirectJavaLl2ChoiceSupport {

	private DirectJavaLl2ChoiceSupport() {
	}

	static void emitStarBlockLl2(DirectJavaWriter w, Parser parser, StarBlock c,
								 String tokenLabelType, JavaChildEmitter children) throws IOException {
		String helper = c.directLl2.helperName;
		w.s("_alt = ").s(helper).s("(").i(c.stateNumber).ln(");")
			.s("while (_alt==").i(c.continueAlt).ln(") {");
		if (c.iteration != null && !c.iteration.isEmpty()) {
			w.push("\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "iteration", c.iteration, false, children);
			w.pop().nl();
		}
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, false, children);
		w.nl().s("\t_alt = ").s(helper).s("(").i(c.loopBackStateNumber).ln(");").c('}');
	}

	static void emitDirectPrecSwitch(DirectJavaWriter w, DirectPrecSwitch dps) throws IOException {
		emitDirectPrecSwitch(w, dps, null, null, "_precSwitch", true);
	}

	static void emitDirectPrecSwitch(DirectJavaWriter w,
									 DirectPrecSwitch dps,
									 String driverTypeName,
									 String driverVar,
									 String precPrefix,
									 boolean emitStaticTable) throws IOException
	{
		final boolean flat = driverVar != null;
		final String canDirect = flat ? (driverVar + ".canDirectPrecSwitch()") : "_canDirectPrecSwitch()";
		final String syncLa = flat ? (driverVar + ".syncLa(_pstate)") : "_syncLa(_pstate)";
		final String la2Expr = flat ? (driverVar + ".la(2)") : "_input.LA(2)";
		final String fallbackExpr = (flat ? (driverVar + ".syncPredict(_pstate, ") : "_syncPredict(_pstate, ")
			+ dps.outerDecision + ") == " + dps.continueAlt + " ? -1 : 0";

		if (!dps.hasLl1Table()) {
			emitPrecSignature(w, precPrefix, dps.outerDecision, driverTypeName, driverVar, false);
			w.s("\tif (").s(canDirect).ln(") {")
				.s("\t\tswitch (").s(syncLa).ln(") {").push("\t\t");
			for (int i = 0, n = dps.cases.size(); i < n; i++) {
				if (i > 0) {
					w.nl();
				}
				emitPrecCaseLabels(w, dps.cases.get(i));
			}
			w.pop().nl()
				.ln("\t\tdefault: return 0;")
				.ln("\t\t}")
				.ln("\t}")
				.s("\treturn ").s(fallbackExpr).ln(";")
				.c('}');
			return;
		}

		String tblName = "_PREC_TBL_" + dps.outerDecision;
		if (emitStaticTable) {
			emitPrecTableArray(w, tblName, dps);
			w.nl();
		}
		emitPrecSignature(w, precPrefix, dps.outerDecision, driverTypeName, driverVar, false);
		w.s("\tif (").s(canDirect).ln(") {")
			.s("\t\tint _la = ").s(syncLa).ln(";")
			.s("\t\tif (_la >= 0 && _la < ").s(tblName).ln(".length) {")
			.s("\t\t\tint _e = ").s(tblName).ln("[_la];")
			.ln("\t\t\tif (_e > 0) return _p <= (_e >>> 8) ? (_e & 0xFF) : 0;")
			.ln("\t\t\tif (_e == 0) return 0;");
		if (!dps.ll2Arms.isEmpty()) {
			w.s("\t\t\treturn ").s(precPrefix).s("Ll2_").i(dps.outerDecision).c('(');
			if (flat) {
				w.s(driverVar).s(", ");
			}
			w.ln("_p, _la, _pstate);");
		}
		else {
			w.s("\t\t\treturn ").s(fallbackExpr).ln(";");
		}
		w.ln("\t\t}")
			.ln("\t\treturn 0;")
			.ln("\t}")
			.s("\treturn ").s(fallbackExpr).ln(";")
			.c('}');

		if (!dps.ll2Arms.isEmpty()) {
			w.nl();
			emitPrecLl2Helper(w, dps, driverTypeName, driverVar, precPrefix, la2Expr, fallbackExpr);
		}
	}

	private static void emitPrecTableArray(DirectJavaWriter w, String tblName, DirectPrecSwitch dps)
			throws IOException
	{
		w.s("private static final short[] ").s(tblName).s(" = {");
		int len = dps.getLl1TableLength();
		for (int i = 0; i < len; i++) {
			if (i > 0) {
				w.c(',');
			}
			if ((i & 15) == 0) {
				w.nl().c('\t');
			}
			else {
				w.c(' ');
			}
			w.i(dps.getLl1TableEntry(i));
		}
		w.nl().s("};");
	}

	private static void emitPrecSignature(DirectJavaWriter w,
										  String precPrefix,
										  int decision,
										  String driverTypeName,
										  String driverVar,
										  boolean ll2Helper) throws IOException
	{
		w.s("private int ").s(precPrefix);
		if (ll2Helper) {
			w.s("Ll2_");
		}
		w.i(decision).c('(');
		if (driverVar != null) {
			w.s(driverTypeName).c(' ').s(driverVar).s(", ");
		}
		w.s(ll2Helper ? "int _p, int _la, int _pstate)" : "int _p, int _pstate)");
		w.ln(driverVar != null ? " throws RecognitionException {" : " {");
	}

	private static void emitPrecLl2Helper(DirectJavaWriter w,
										  DirectPrecSwitch dps,
										  String driverTypeName,
										  String driverVar,
										  String precPrefix,
										  String la2Expr,
										  String fallbackExpr) throws IOException
	{
		emitPrecSignature(w, precPrefix, dps.outerDecision, driverTypeName, driverVar, true);
		w.ln("\tswitch (_la) {");
		for (int i = 0, n = dps.ll2Arms.size(); i < n; i++) {
			PrecLl2Arm arm = dps.ll2Arms.get(i);
			if (arm.innerMaskCases.isEmpty()) {
				w.s("\tcase ").s(arm.tokenName).ln(":")
					.s("\t\tswitch (").s(la2Expr).ln(") {");
				for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
					w.s("\t\t");
					emitPrecCaseLabels(w, arm.innerCases.get(j));
					w.nl();
				}
				w.ln("\t\t}")
					.ln("\t\tbreak;");
			}
			else {
				w.s("\tcase ").s(arm.tokenName).ln(": {")
					.s("\t\tint _la2 = ").s(la2Expr).ln(";");
				if (arm.innerCases.size() == 1 && arm.innerCases.get(0).tokenNames.size() <= 2) {
					w.s("\t\t");
					emitPrecEqualityReturn(w, "_la2", arm.innerCases.get(0));
					w.nl();
				}
				else if (!arm.innerCases.isEmpty()) {
					w.ln("\t\tswitch (_la2) {");
					for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
						w.s("\t\t");
						emitPrecCaseLabels(w, arm.innerCases.get(j));
						w.nl();
					}
					w.ln("\t\t}");
				}
				for (int j = 0, m = arm.innerMaskCases.size(); j < m; j++) {
					PrecMaskCase pmc = arm.innerMaskCases.get(j);
					w.s("\t\tif (");
					DirectJavaActionEmitter.emitTestSetInline(w, pmc.test);
					w.s(") return _p <= ").i(pmc.prec).s(" ? ").i(pmc.altNum).ln(" : 0;");
				}
				w.ln("\t\tbreak;")
					.ln("\t}");
			}
		}
		w.ln("\t}")
			.s("\treturn ").s(fallbackExpr).ln(";")
			.c('}');
	}

	private static void emitPrecCaseLabels(DirectJavaWriter w, PrecCase c) throws IOException {
		for (int j = 0, m = c.tokenNames.size(); j < m; j++) {
			if (j > 0) {
				w.c(' ');
			}
			w.s("case ").s(c.tokenNames.get(j)).c(':');
		}
		w.s(" return _p <= ").i(c.prec).s(" ? ").i(c.altNum).s(" : 0;");
	}

	private static void emitPrecEqualityReturn(DirectJavaWriter w, String varName, PrecCase c) throws IOException {
		w.s("if (");
		for (int i = 0, n = c.tokenNames.size(); i < n; i++) {
			if (i > 0) {
				w.s(" || ");
			}
			w.s(varName).s("==").s(c.tokenNames.get(i));
		}
		w.s(") return _p <= ").i(c.prec).s(" ? ").i(c.altNum).s(" : 0;");
	}

	static void emitDirectLl2Switch(DirectJavaWriter w, DirectLL2Switch s) throws IOException {
		emitDirectLl2Switch(w, s, null, null, null);
	}

	static void emitDirectLl2Switch(DirectJavaWriter w,
									DirectLL2Switch s,
									String driverTypeName,
									String driverVar,
									String workerSuffix) throws IOException
	{
		final boolean flat = driverVar != null;
		final String canDirect = flat ? (driverVar + ".canDirectPrecSwitch()") : "_canDirectPrecSwitch()";
		final String syncLaCall = flat
			? (s.parameterizedState ? (driverVar + ".syncLa(_s)") : (driverVar + ".syncLa(" + s.stateNumber + ")"))
			: (s.parameterizedState ? "_syncLa(_s)" : ("_syncLa(" + s.stateNumber + ")"));
		final String la2Expr = flat ? (driverVar + ".la(2)") : "_input.LA(2)";
		final String adaptCall = flat
			? (driverVar + ".adaptivePredict(" + s.decision + ")")
			: ("_adaptivePredict(" + s.decision + ")");
		final String syncPredictCall = flat
			? (s.parameterizedState
				? (driverVar + ".syncPredict(_s, " + s.decision + ")")
				: (driverVar + ".syncPredict(" + s.stateNumber + ", " + s.decision + ")"))
			: (s.parameterizedState
				? ("_syncPredict(_s, " + s.decision + ")")
				: ("_syncPredict(" + s.stateNumber + ", " + s.decision + ")"));

		emitSignature(w, s, driverTypeName, driverVar, workerSuffix);
		w.s("\tif (").s(canDirect).ln(") {");

		boolean hasDirectMasks = !s.directMaskCases.isEmpty();
		if (hasDirectMasks) {
			w.s("\t\tint _la = ").s(syncLaCall).ln(";");
			if (isCompactSingleIf(s.directCases, s.collisionArms)) {
				w.s("\t\t");
				emitEqualityReturn(w, "_la", s.directCases.get(0));
				w.nl();
			}
			else if (!s.directCases.isEmpty() || !s.collisionArms.isEmpty()) {
				w.ln("\t\tswitch (_la) {");
				emitSwitchArms(w, s.directCases, s.collisionArms, la2Expr, adaptCall);
				w.ln("\t\t}");
			}
			emitMaskReturns(w, "\t\t", "_la", s.directMaskCases);
		}
		else if (isCompactSingleIf(s.directCases, s.collisionArms)) {
			w.s("\t\tint _la = ").s(syncLaCall).ln(";")
				.s("\t\t");
			emitEqualityReturn(w, "_la", s.directCases.get(0));
			w.nl();
		}
		else {
			w.s("\t\tswitch (").s(syncLaCall).ln(") {");
			emitSwitchArms(w, s.directCases, s.collisionArms, la2Expr, null);
			w.ln("\t\t}");
		}

		w.s("\t\treturn ").s(adaptCall).ln(";")
			.ln("\t}")
			.s("\treturn ").s(syncPredictCall).ln(";")
			.c('}');
	}

	private static void emitSignature(DirectJavaWriter w,
									  DirectLL2Switch s,
									  String driverTypeName,
									  String driverVar,
									  String workerSuffix) throws IOException
	{
		if (driverVar != null) {
			w.s("private int ").s(s.helperName).s(workerSuffix).c('(')
				.s(driverTypeName).c(' ').s(driverVar);
			if (s.parameterizedState) {
				w.s(", int _s");
			}
			w.ln(") throws RecognitionException {");
		}
		else if (s.parameterizedState) {
			w.s("private int ").s(s.helperName).ln("(int _s) {");
		}
		else {
			w.s("private int ").s(s.helperName).ln("() {");
		}
	}

	private static boolean isCompactSingleIf(List<DirectCase> directCases, List<CollisionArm> collisionArms) {
		return collisionArms.isEmpty()
			&& directCases.size() == 1
			&& directCases.get(0).tokenNames.length <= 2;
	}

	private static void emitSwitchArms(DirectJavaWriter w,
									   List<DirectCase> directCases,
									   List<CollisionArm> collisionArms,
									   String la2Expr,
									   String directReturnFallback) throws IOException
	{
		for (int i = 0, n = directCases.size(); i < n; i++) {
			w.s("\t\t");
			DirectJavaOpEmitter.emitDirectLl2Case(w, directCases.get(i));
			w.nl();
		}
		for (int i = 0, n = collisionArms.size(); i < n; i++) {
			emitCollisionArm(w, collisionArms.get(i), la2Expr, directReturnFallback);
		}
	}

	private static void emitCollisionArm(DirectJavaWriter w,
										 CollisionArm arm,
										 String la2Expr,
										 String directReturnFallback) throws IOException {
		String missStmt = directReturnFallback != null ? ("return " + directReturnFallback + ";") : "break;";
		if (arm.innerMaskCases.isEmpty()) {
			w.s("\t\tcase ").s(arm.tokenName).ln(":")
				.s("\t\t\tswitch (").s(la2Expr).ln(") {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.s("\t\t\t").ln(missStmt);
			return;
		}
		w.s("\t\tcase ").s(arm.tokenName).ln(": {")
			.s("\t\t\tint _la2 = ").s(la2Expr).ln(";");
		if (arm.innerCases.size() == 1 && arm.innerCases.get(0).tokenNames.length <= 2) {
			w.s("\t\t\t");
			emitEqualityReturn(w, "_la2", arm.innerCases.get(0));
			w.nl();
		}
		else if (!arm.innerCases.isEmpty()) {
			w.ln("\t\t\tswitch (_la2) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}");
		}
		emitMaskReturns(w, "\t\t\t", "_la2", arm.innerMaskCases);
		w.s("\t\t\t").ln(missStmt)
			.ln("\t\t}");
	}

	private static void emitEqualityReturn(DirectJavaWriter w, String varName, DirectCase c) throws IOException {
		w.s("if (");
		for (int i = 0; i < c.tokenNames.length; i++) {
			if (i > 0) {
				w.s(" || ");
			}
			w.s(varName).s("==").s(c.tokenNames[i]);
		}
		w.s(") return ").i(c.altNum).c(';');
	}

	private static void emitMaskReturns(DirectJavaWriter w,
										String indent,
										String varName,
										List<MaskCase> masks) throws IOException
	{
		for (int i = 0, n = masks.size(); i < n; i++) {
			MaskCase mc = masks.get(i);
			w.s(indent).s("if (");
			if (mc.includeEof) {
				w.s(varName).s("==EOF || ");
			}
			DirectJavaActionEmitter.emitTestSetInline(w, mc.test);
			w.s(") return ").i(mc.altNum).ln(";");
		}
	}
}
