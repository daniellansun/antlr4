/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.io.IOException;
import java.util.List;

/**
 * Renders LL(1) and LL(*) choice and loop blocks for opt-in {@code FlatCst}
 * parsers targeting {@code org.antlr.v4.runtime.tree.flat.FlatCstBuilder}.
 */
final class FlatCstChoiceEmitter {
	private FlatCstChoiceEmitter() {
	}

	/**
	 * Writes a flat-CST LL(1) alternative block.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c choice to write
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1AltBlock(DirectJavaWriter w, EmitContext ctx, LL1AltBlock c) throws IOException {
		boolean deferred = c.deferredSync;
		String dv = ctx.driverVar;
		String fetchCall = deferred ? (dv + ".laAt(" + c.stateNumber + ")") : (dv + ".syncLa(" + c.stateNumber + ")");
		String missStmt = deferred
			? ("if (" + dv + ".syncChoiceMiss()) continue; " + dv + ".throwNoViableAlt(" + c.stateNumber + ");")
			: (dv + ".throwNoViableAlt(" + c.stateNumber + ");");
		IntervalSet[] altLookSets = getFlatVerifiedLookSets(ctx, c, c.defaultArmTest != null);

		if (deferred) {
			w.ln("for (;;) {").push("\t");
		}
		if (c.altTests != null && !c.altTests.isEmpty()) {
			w.s("_la = ").s(fetchCall).ln(";");
			emitTestIfChain(w, ctx, c.altTests, c.alts, altLookSets, missStmt);
		}
		else {
			w.s("switch (");
			if (c.defaultArmTest != null) {
				w.s("_la = ");
			}
			w.s(fetchCall).ln(") {");
			emitLL1SwitchArms(w, ctx, c.altLook, c.alts, altLookSets);
			w.nl().s("default:");
			if (c.defaultArmTest != null) {
				w.nl().s("\tif (");
				DirectJavaActionEmitter.emitTestSetInline(w, c.defaultArmTest);
				w.ln(") {").push("\t\t");
				if (FlatCstOpEmitter.emitArmBody(w, ctx, c.defaultArmAlt)) {
					w.nl();
				}
				w.pop().s("\t} else { ").s(missStmt).ln(" }").c('}');
			}
			else {
				w.c(' ').s(missStmt).nl().c('}');
			}
		}
		if (deferred) {
			w.nl().ln("break;").pop().c('}');
		}
	}

	/**
	 * Writes a flat-CST LL(1) optional block.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c optional block
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1OptionalBlock(DirectJavaWriter w, EmitContext ctx, LL1OptionalBlock c) throws IOException {
		IntervalSet[] altLookSets = getFlatVerifiedLookSets(ctx, c, false);
		if (c.altTests != null && !c.altTests.isEmpty()) {
			w.s("_la = ").s(ctx.driverVar).s(".syncLa(").i(c.stateNumber).ln(");");
			emitTestIfChain(w, ctx, c.altTests, c.alts, altLookSets, null);
		}
		else {
			w.s("switch (").s(ctx.driverVar).s(".syncLa(").i(c.stateNumber).ln(")) {");
			emitLL1SwitchArms(w, ctx, c.altLook, c.alts, altLookSets);
			w.nl().c('}');
		}
	}

	/**
	 * Writes a flat-CST single-alternative LL(1) optional.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c optional block
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1OptionalBlockSingleAlt(DirectJavaWriter w, EmitContext ctx,
											  LL1OptionalBlockSingleAlt c) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s(ctx.driverVar).s(".matchOpt(").i(c.stateNumber).s(", ").i(single.stateNumber)
				.s(", ").s(single.name).s(");");
			return;
		}
		w.s("_la = ").s(ctx.driverVar).s(".syncLa(").i(c.stateNumber).ln(");").s("if (");
		FlatCstOpEmitter.emitConditionExpr(w, ctx, c.expr);
		w.ln(") {").push("\t");
		if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
			w.nl();
		}
		w.pop().c('}');
	}

	/**
	 * Writes a flat-CST single-alternative LL(1) star loop.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c star loop
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1StarBlockSingleAlt(DirectJavaWriter w, EmitContext ctx,
										  LL1StarBlockSingleAlt c) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s(ctx.driverVar).s(".matchStar(").i(c.stateNumber).s(", ").i(single.stateNumber)
				.s(", ").i(c.loopBackStateNumber).s(", ").s(single.name).s(");");
			return;
		}
		w.s("for (_la = ").s(ctx.driverVar).s(".syncLa(").i(c.stateNumber).s("); ");
		FlatCstOpEmitter.emitConditionExpr(w, ctx, (SrcOp) c.loopExpr);
		w.s("; _la = ").s(ctx.driverVar).s(".syncLa(").i(c.loopBackStateNumber).ln(")) {").push("\t");
		if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
			w.nl();
		}
		w.pop().c('}');
	}

	/**
	 * Writes a flat-CST single-alternative LL(1) plus loop.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c plus loop
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1PlusBlockSingleAlt(DirectJavaWriter w, EmitContext ctx,
										  LL1PlusBlockSingleAlt c) throws IOException {
		w.s(ctx.driverVar).s(".sync(").i(c.blockStartStateNumber).ln(");").ln("do {").push("\t");
		if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
			w.nl();
		}
		w.s("_la = ").s(ctx.driverVar).s(".syncLa(").i(c.stateNumber).ln(");").pop().s("} while (");
		FlatCstOpEmitter.emitConditionExpr(w, ctx, (SrcOp) c.loopExpr);
		w.s(");");
	}

	/**
	 * Writes a flat-CST full-ATN alternative block.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c alternative block
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitAltBlock(DirectJavaWriter w, EmitContext ctx, AltBlock c) throws IOException {
		if (c.compactTwoAlt) {
			w.s("if ((_alt = ");
			emitPredictExpr(w, ctx, c);
			w.ln(") == 1) {").push("\t");
			if (FlatCstOpEmitter.emitArmBody(w, ctx, c.alts.get(0))) {
				w.nl();
			}
			w.pop().ln("} else if (_alt == 2) {").push("\t");
			if (FlatCstOpEmitter.emitArmBody(w, ctx, c.alts.get(c.alts.size() - 1))) {
				w.nl();
			}
			w.pop().c('}');
		}
		else {
			w.s("switch (");
			emitPredictExpr(w, ctx, c);
			w.ln(") {");
			emitNumberedSwitchArms(w, ctx, c.alts, true);
			w.nl().c('}');
		}
	}

	/**
	 * Writes a flat-CST optional.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c optional block
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOptionalBlock(DirectJavaWriter w, EmitContext ctx, OptionalBlock c) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		boolean greedy = DirectJavaChoiceEmitter.isGreedy(c.ast);
		if (single != null) {
			w.s(ctx.driverVar).s(".matchOptPredict(").i(c.stateNumber).s(", ").i(single.stateNumber)
				.s(", ").i(c.decision).s(", ").s(greedy ? "1" : "2").s(", ").s(single.name).s(");");
		}
		else if (c.alts.size() <= 1) {
			w.s("if (");
			emitPredictExpr(w, ctx, c);
			w.s(" == ").s(greedy ? "1" : "2").ln(") {").push("\t");
			if (FlatCstOpEmitter.emitArmBody(w, ctx, c.alts.get(0))) {
				w.nl();
			}
			w.pop().c('}');
		}
		else {
			w.s("switch (");
			emitPredictExpr(w, ctx, c);
			w.ln(") {");
			emitNumberedSwitchArms(w, ctx, c.alts, greedy);
			w.nl().c('}');
		}
	}

	/**
	 * Writes a flat-CST star loop.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c star loop
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitStarBlock(DirectJavaWriter w, EmitContext ctx, StarBlock c) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s(ctx.driverVar).s(".matchStarPredict(").i(c.stateNumber).s(", ").i(single.stateNumber)
				.s(", ").i(c.loopBackStateNumber).s(", ").i(c.decision)
				.s(", ").i(c.continueAlt).s(", ").s(single.name).s(");");
			return;
		}
		if (c.directPrecSwitch != null) {
			w.s("for (int _pstate = ").i(c.stateNumber).s("; (_alt = ").s(ctx.precPrefix).i(c.decision)
				.s("(").s(ctx.driverVar).s(", _p, _pstate)) != 0; _pstate = ").i(c.loopBackStateNumber).ln(") {")
				.s("\tswitch (_alt > 0 ? _alt : ").s(ctx.driverVar).s(".syncPredict(").i(c.directPrecSwitch.innerStateNumber)
				.s(", ").i(c.directPrecSwitch.innerDecision).ln(")) {").push("\t");
			emitNumberedSwitchArms(w, ctx, c.alts, true);
			w.pop().nl().ln("\t}").c('}');
			return;
		}
		if (c.directLl2 != null) {
			String helper = c.directLl2.helperName;
			w.s("_alt = ").s(helper).s(ctx.workerSuffix).s("(").s(ctx.driverVar).s(", ").i(c.stateNumber).ln(");")
				.s("while (_alt == ").i(c.continueAlt).ln(") {").push("\t");
			if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
				w.nl();
			}
			w.s("_alt = ").s(helper).s(ctx.workerSuffix).s("(").s(ctx.driverVar).s(", ").i(c.loopBackStateNumber).ln(");")
				.pop().c('}');
			return;
		}
		w.s("_alt = ").s(ctx.driverVar).s(".syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");")
			.s("while (_alt == ").i(c.continueAlt).ln(") {").push("\t");
		if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
			w.nl();
		}
		w.s("_alt = ").s(ctx.driverVar).s(".syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");")
			.pop().c('}');
	}

	/**
	 * Writes a flat-CST plus loop.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param c plus loop
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitPlusBlock(DirectJavaWriter w, EmitContext ctx, PlusBlock c) throws IOException {
		boolean greedy = DirectJavaChoiceEmitter.isGreedy(c.ast);
		w.s(ctx.driverVar).s(".sync(").i(c.blockStartStateNumber).ln(");");
		if (c.alts.size() > 1) {
			w.s("_alt = ").i(c.continueAlt).ln(";");
		}
		w.ln("do {");
		if (c.alts.size() > 1) {
			w.ln("\tswitch (_alt) {").push("\t");
			emitNumberedSwitchArms(w, ctx, c.alts, greedy);
			w.pop().nl()
				.s("\tdefault: ").s(ctx.driverVar).s(".throwNoViableAlt(").i(c.blockStartStateNumber).ln(");")
				.ln("\t}");
		}
		else {
			w.push("\t");
			if (FlatCstOpEmitter.emitSrcOps(w, ctx, c.alts, true)) {
				w.nl();
			}
			w.pop();
		}
		w.s("\t_alt = ").s(ctx.driverVar).s(".syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");")
			.s("} while (_alt == ").i(c.continueAlt).s(");");
	}

	private static void emitTestIfChain(DirectJavaWriter w,
										EmitContext ctx,
										List<TestSetInline> tests,
										List<CodeBlockForAlt> alts,
										IntervalSet[] altLookSets,
										String missStmt) throws IOException {
		for (int i = 0, n = tests.size(); i < n; i++) {
			w.s(i == 0 ? "if (" : " else if (");
			DirectJavaActionEmitter.emitTestSetInline(w, tests.get(i));
			w.ln(") {").push("\t");
			IntervalSet look = (altLookSets != null && i < altLookSets.length) ? altLookSets[i] : null;
			if (emitVerifiedArmBody(w, ctx, alts.get(i), look)) {
				w.nl();
			}
			w.pop().c('}');
		}
		if (missStmt != null) {
			w.s(" else { ").s(missStmt).s(" }");
		}
	}

	private static void emitPredictExpr(DirectJavaWriter w, EmitContext ctx, AltBlock c) throws IOException {
		if (c.directLl2 != null) {
			w.s(c.directLl2.helperName).s(ctx.workerSuffix).s("(").s(ctx.driverVar).c(')');
		}
		else {
			w.s(ctx.driverVar).s(".syncPredict(").i(c.stateNumber).s(", ").i(c.decision).c(')');
		}
	}

	private static void emitLL1SwitchArms(DirectJavaWriter w, EmitContext ctx, List<String[]> altLook,
										  List<CodeBlockForAlt> alts, IntervalSet[] altLookSets) throws IOException {
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) {
				w.nl();
			}
			emitCases(w, altLook.get(i));
			w.nl().push("\t");
			IntervalSet look = (altLookSets != null && i < altLookSets.length) ? altLookSets[i] : null;
			if (emitVerifiedArmBody(w, ctx, alts.get(i), look)) {
				w.nl();
			}
			w.pop().s("\tbreak;");
		}
	}

	private static boolean emitVerifiedArmBody(DirectJavaWriter w, EmitContext ctx,
											   CodeBlockForAlt alt, IntervalSet verifiedLook) throws IOException {
		SrcOp prev = ctx.flatVerifiedOp;
		ctx.flatVerifiedOp = findFlatVerifiedFirstOp(alt, verifiedLook);
		try {
			return FlatCstOpEmitter.emitArmBody(w, ctx, alt);
		}
		finally {
			ctx.flatVerifiedOp = prev;
		}
	}

	private static IntervalSet[] getFlatVerifiedLookSets(EmitContext ctx, Choice c, boolean hasExtractedArm) {
		if (hasExtractedArm || ctx.grammar == null || ctx.grammar.tool == null
				|| ctx.grammar.tool.force_atn || ctx.grammar.decisionLOOK == null) {
			return null;
		}
		if (c.decision < 0 || c.decision >= ctx.grammar.decisionLOOK.size()) {
			return null;
		}
		return ctx.grammar.decisionLOOK.get(c.decision);
	}

	private static SrcOp findFlatVerifiedFirstOp(CodeBlockForAlt alt, IntervalSet verifiedLook) {
		if (alt == null || verifiedLook == null || verifiedLook.isNil() || verifiedLook.getMinElement() <= 0) {
			return null;
		}
		SrcOp cur = alt;
		while (cur instanceof CodeBlockForAlt || cur instanceof InlineOpGroup) {
			List<SrcOp> ops;
			if (cur instanceof CodeBlockForAlt) {
				CodeBlockForAlt blk = (CodeBlockForAlt) cur;
				if (blk.flatRecOpAltNum > 0 || FlatCstOpEmitter.hasNonSkippedOps(blk.preamble)) {
					return null;
				}
				ops = blk.ops;
			}
			else {
				ops = ((InlineOpGroup) cur).ops;
			}
			if (ops == null) {
				return null;
			}
			SrcOp first = null;
			for (int i = 0, n = ops.size(); i < n; i++) {
				SrcOp op = ops.get(i);
				if (!FlatCstOpEmitter.isSkippedFlatOp(op)) {
					first = op;
					break;
				}
			}
			if (first == null) {
				return null;
			}
			cur = first;
		}
		if (cur.getClass() == MatchToken.class) {
			MatchToken mt = (MatchToken) cur;
			if (!mt.isEOF && mt.ttype > 0 && mt.softKeywordText == null
					&& verifiedLook.size() == 1 && verifiedLook.getMinElement() == mt.ttype) {
				return mt;
			}
		}
		else if (cur.getClass() == MatchSet.class) {
			MatchSet ms = (MatchSet) cur;
			if (!ms.setContainsEOF && ms.ast != null && ms.ast.atnState != null
					&& ms.ast.atnState.getNumberOfTransitions() > 0
					&& ms.ast.atnState.transition(0) instanceof SetTransition) {
				IntervalSet set = ((SetTransition) ms.ast.atnState.transition(0)).set;
				if (set != null && set.containsAll(verifiedLook)) {
					return ms;
				}
			}
		}
		return null;
	}

	private static void emitNumberedSwitchArms(DirectJavaWriter w, EmitContext ctx,
											   List<CodeBlockForAlt> alts, boolean greedy) throws IOException {
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) {
				w.nl();
			}
			w.s("case ").i(greedy ? (i + 1) : (i + 2)).ln(":").push("\t");
			if (FlatCstOpEmitter.emitArmBody(w, ctx, alts.get(i))) {
				w.nl();
			}
			w.pop().s("\tbreak;");
		}
	}

	private static void emitCases(DirectJavaWriter w, String[] ttypes) throws IOException {
		for (int i = 0; i < ttypes.length; i++) {
			if (i > 0) {
				w.c((i & 7) == 0 ? '\n' : ' ');
			}
			w.s("case ").s(ttypes[i]).c(':');
		}
	}
}
