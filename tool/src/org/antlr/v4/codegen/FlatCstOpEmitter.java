/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstCodeGenSupport.UnsupportedFlatOp;
import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutlinedAltCall;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;

import java.io.IOException;
import java.util.List;

/**
 * Renders leaf and block {@link SrcOp} rule-body operations for opt-in
 * {@code FlatCst} parsers targeting {@code org.antlr.v4.runtime.tree.flat.FlatCstBuilder},
 * delegating LL(1) and LL(*) choice/loop structures to {@link FlatCstChoiceEmitter}.
 */
final class FlatCstOpEmitter {
	private FlatCstOpEmitter() {
	}

	/**
	 * Returns whether flat CST ignores {@code op} because it is empty, synthetic, or label bookkeeping.
	 *
	 * @param op operation to test, or {@code null}
	 * @return {@code true} when the operation is not emitted
	 */
	static boolean isSkippedFlatOp(SrcOp op) {
		if (op == null || op instanceof AddToLabelList || op instanceof CaptureNextToken) {
			return true;
		}
		if (op.getClass() == Action.class) {
			return isSyntheticOrEmptyAction((Action) op);
		}
		if (op instanceof InlineOpGroup) {
			List<SrcOp> groupOps = ((InlineOpGroup) op).ops;
			if (groupOps == null || groupOps.isEmpty()) {
				return true;
			}
			for (int i = 0, n = groupOps.size(); i < n; i++) {
				if (!isSkippedFlatOp(groupOps.get(i))) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	private static boolean isSyntheticOrEmptyAction(Action act) {
		if (act.chunks == null || act.chunks.isEmpty()) {
			return true;
		}
		if (act.chunks.size() == 1) {
			ActionChunk ch = act.chunks.get(0);
			if (ch instanceof DirectJavaTemplateText || ch instanceof ActionTemplate) {
				return true;
			}
		}
		for (int i = 0, n = act.chunks.size(); i < n; i++) {
			ActionChunk ch = act.chunks.get(i);
			if (!(ch instanceof ActionText)) {
				return false;
			}
			String t = ((ActionText) ch).text;
			if (t != null && !t.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Returns whether {@code ops} contains an operation flat CST must emit.
	 *
	 * @param ops operations to test, or {@code null}
	 * @return {@code true} when any operation is not skipped
	 */
	static boolean hasNonSkippedOps(List<? extends SrcOp> ops) {
		if (ops == null || ops.isEmpty()) {
			return false;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			if (!isSkippedFlatOp(ops.get(i))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Writes the operations flat CST does not skip.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param ops operations to write, or {@code null}
	 * @param separateWithNewline {@code true} to put each operation on its own line
	 * @return {@code true} when any source was written
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static boolean emitSrcOps(DirectJavaWriter w, EmitContext ctx, List<? extends SrcOp> ops,
							  boolean separateWithNewline) throws IOException {
		if (ops == null) {
			return false;
		}
		boolean emitted = false;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (isSkippedFlatOp(op)) {
				continue;
			}
			if (emitted && separateWithNewline) {
				w.nl();
			}
			emitSrcOp(w, ctx, op);
			emitted = true;
		}
		return emitted;
	}

	/**
	 * Writes one flat-CST operation.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param op operation to write
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSrcOp(DirectJavaWriter w, EmitContext ctx, SrcOp op) throws IOException {
		if (isSkippedFlatOp(op)) {
			return;
		}
		if (op instanceof MatchToken) {
			if (op instanceof Wildcard) {
				w.s(ctx.driverVar).s(".matchWildcard(").i(((Wildcard) op).stateNumber).s(");");
			}
			else if (op instanceof MatchSet) {
				emitMatchSet(w, ctx, (MatchSet) op, op instanceof MatchNotSet);
			}
			else {
				emitMatchToken(w, ctx, (MatchToken) op);
			}
			FlatCstBroadEligibilityHelper.emitLabelCaptureIfNeeded(w, ctx, (MatchToken) op);
		}
		else if (op instanceof InvokeRule) {
			emitInvokeRule(w, ctx, (InvokeRule) op);
		}
		else if (op instanceof InlineOpGroup) {
			List<SrcOp> groupOps = ((InlineOpGroup) op).ops;
			boolean emitted = false;
			for (int i = 0, n = groupOps.size(); i < n; i++) {
				SrcOp gop = groupOps.get(i);
				if (isSkippedFlatOp(gop)) {
					continue;
				}
				if (emitted) {
					w.c(' ');
				}
				emitted = true;
				emitSrcOp(w, ctx, gop);
			}
		}
		else if (op instanceof CodeBlockForOuterMostAlt) {
			emitOuterAlt(w, ctx, (CodeBlockForOuterMostAlt) op);
		}
		else if (op instanceof CodeBlockForAlt) {
			emitCodeBlockForAlt(w, ctx, (CodeBlockForAlt) op);
		}
		else if (op instanceof LL1OptionalBlock) {
			FlatCstChoiceEmitter.emitLL1OptionalBlock(w, ctx, (LL1OptionalBlock) op);
		}
		else if (op instanceof LL1AltBlock) {
			FlatCstChoiceEmitter.emitLL1AltBlock(w, ctx, (LL1AltBlock) op);
		}
		else if (op instanceof LL1OptionalBlockSingleAlt) {
			FlatCstChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, ctx, (LL1OptionalBlockSingleAlt) op);
		}
		else if (op instanceof LL1StarBlockSingleAlt) {
			FlatCstChoiceEmitter.emitLL1StarBlockSingleAlt(w, ctx, (LL1StarBlockSingleAlt) op);
		}
		else if (op instanceof LL1PlusBlockSingleAlt) {
			FlatCstChoiceEmitter.emitLL1PlusBlockSingleAlt(w, ctx, (LL1PlusBlockSingleAlt) op);
		}
		else if (op instanceof OptionalBlock) {
			FlatCstChoiceEmitter.emitOptionalBlock(w, ctx, (OptionalBlock) op);
		}
		else if (op instanceof AltBlock) {
			FlatCstChoiceEmitter.emitAltBlock(w, ctx, (AltBlock) op);
		}
		else if (op instanceof StarBlock) {
			FlatCstChoiceEmitter.emitStarBlock(w, ctx, (StarBlock) op);
		}
		else if (op instanceof PlusBlock) {
			FlatCstChoiceEmitter.emitPlusBlock(w, ctx, (PlusBlock) op);
		}
		else if (op instanceof SemPred) {
			emitSemPred(w, ctx, (SemPred) op);
		}
		else if (op instanceof Action) {
			if (ctx.plan != null) {
				FlatCstBroadEligibilityHelper.emitFlatChunks(w, ((Action) op).chunks);
			}
			else {
				DirectJavaActionEmitter.emitChunks(w, ((Action) op).chunks, "");
			}
		}
		else if (op instanceof CaptureNextTokenType) {
			w.s(((CaptureNextTokenType) op).varName).s(" = ").s(ctx.driverVar).s(".la1();");
		}
		else if (op instanceof ThrowNoViableAlt) {
			if (op.ast != null && op.ast.atnState != null) {
				w.s(ctx.driverVar).s(".throwNoViableAlt(").i(op.ast.atnState.stateNumber).s(");");
			}
			else {
				w.s(ctx.driverVar).s(".throwNoViableAlt(getState());");
			}
		}
		else if (op instanceof OutlinedAltCall) {
			OutlinedAltCall call = (OutlinedAltCall) op;
			w.s(call.helperName).s(ctx.workerSuffix).s("(").s(ctx.driverVar);
			if (call.argExprs != null && call.argExprs.size() > 1) {
				w.s(", _p");
			}
			w.s(");");
		}
		else {
			throw UnsupportedFlatOp.INSTANCE;
		}
	}

	/**
	 * Writes one alternative body.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param alt alternative, or {@code null}
	 * @return {@code true} when any source was written
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static boolean emitArmBody(DirectJavaWriter w, EmitContext ctx, CodeBlockForAlt alt) throws IOException {
		if (alt == null) {
			return false;
		}
		if (alt instanceof CodeBlockForOuterMostAlt) {
			return emitOuterAlt(w, ctx, (CodeBlockForOuterMostAlt) alt);
		}
		if (!alt.omitBraces || alt.flatRecPrimaryAltNum > 0 || alt.flatRecOpAltNum > 0
				|| hasNonSkippedOps(alt.preamble) || hasNonSkippedOps(alt.ops)) {
			emitCodeBlockForAlt(w, ctx, alt);
			return true;
		}
		return false;
	}

	/**
	 * Writes a loop condition.
	 *
	 * @param w destination writer
	 * @param ctx emission context
	 * @param expr condition operation
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitConditionExpr(DirectJavaWriter w, EmitContext ctx, SrcOp expr) throws IOException {
		if (expr instanceof TestSetInline) {
			DirectJavaActionEmitter.emitTestSetInline(w, (TestSetInline) expr);
		}
		else {
			emitSrcOp(w, ctx, expr);
		}
	}

	private static boolean emitOuterAlt(DirectJavaWriter w, EmitContext ctx, CodeBlockForOuterMostAlt b)
			throws IOException {
		boolean skipAlt = ctx.inLeftRecRule || ctx.skipRootOuterAlt;
		if (ctx.skipRootOuterAlt) {
			ctx.skipRootOuterAlt = false;
		}
		boolean emittedAlt = false;
		if (!skipAlt && b.alt != null) {
			w.s(ctx.driverVar).s(".setAlt(").i(b.alt.altNum).s(");");
			emittedAlt = true;
		}
		boolean hasBody = !b.omitBraces || b.flatRecPrimaryAltNum > 0 || b.flatRecOpAltNum > 0
			|| hasNonSkippedOps(b.preamble) || hasNonSkippedOps(b.ops);
		if (hasBody) {
			if (emittedAlt) {
				w.nl();
			}
			emitCodeBlockForAlt(w, ctx, b);
			return true;
		}
		return emittedAlt;
	}

	private static void emitCodeBlockForAlt(DirectJavaWriter w, EmitContext ctx, CodeBlockForAlt blk)
			throws IOException {
		boolean emitRecHeader = blk.flatRecPrimaryAltNum > 0 || blk.flatRecOpAltNum > 0;
		boolean hasPreamble = hasNonSkippedOps(blk.preamble);
		boolean hasOps = hasNonSkippedOps(blk.ops);
		if (!blk.omitBraces) {
			w.ln("{").push("\t");
		}
		boolean emitted = false;
		if (emitRecHeader) {
			emitLeftRecHeader(w, ctx, blk);
			emitted = true;
		}
		if (hasPreamble) {
			if (emitted) w.nl();
			emitted |= emitSrcOps(w, ctx, blk.preamble, true);
		}
		if (hasOps) {
			if (emitted) w.nl();
			emitted |= emitSrcOps(w, ctx, blk.ops, true);
		}
		if (!blk.omitBraces) {
			w.pop();
			if (emitted) w.nl();
			w.c('}');
		}
	}

	private static void emitLeftRecHeader(DirectJavaWriter w, EmitContext ctx, CodeBlockForAlt blk)
			throws IOException {
		if (blk.flatRecPrimaryAltNum > 0) {
			w.s(ctx.driverVar).s(".setAlt(").i(blk.flatRecPrimaryAltNum).s(");");
		}
		else if (blk.flatRecOpAltNum > 0) {
			w.s(ctx.driverVar).s(".pushRecursion(RULE_").s(ctx.ruleName).s(", ").i(blk.flatRecOpAltNum)
				.s(", ").i(ctx.startState).s(");");
		}
	}

	private static void emitInvokeRule(DirectJavaWriter w, EmitContext ctx, InvokeRule r) throws IOException {
		if (ctx.plan != null && ctx.plan.bridgeableIslands.contains(r.name)) {
			FlatCstBroadEligibilityHelper.emitHybridIslandCall(w, r.name, r.stateNumber);
			return;
		}
		String worker = ctx.plan != null ? ctx.plan.workerName(r.name) : r.name;
		w.s("_").s(worker).s(ctx.workerSuffix).s("(").s(ctx.driverVar).s(", ").i(r.stateNumber);
		String precOpt = r.ast instanceof GrammarASTWithOptions
			? ((GrammarASTWithOptions) r.ast).getOptionString("p")
			: null;
		if (precOpt != null) {
			w.s(", ").s(precOpt);
		}
		else {
			Rule targetRule = ctx.grammar.getRule(r.name);
			if (targetRule instanceof LeftRecursiveRule) {
				w.s(", 0");
			}
		}
		if (ctx.plan != null && r.argExprsChunks != null && !r.argExprsChunks.isEmpty()) {
			w.s(", ");
			FlatCstBroadEligibilityHelper.emitFlatChunks(w, r.argExprsChunks);
		}
		w.s(");");
	}

	private static void emitMatchToken(DirectJavaWriter w, EmitContext ctx, MatchToken m) throws IOException {
		boolean verified = m.softKeywordText == null && (m.verifiedLL1 || ctx.flatVerifiedOp == m);
		if (ctx.flatVerifiedOp == m) {
			ctx.flatVerifiedOp = null;
		}
		if (m.softKeywordText != null) {
			w.s(ctx.driverVar).s(".matchKw(").i(m.stateNumber).s(", ").s(m.name).s(", ").s(m.softKeywordText).s(");");
		}
		else if (verified) {
			w.s(ctx.driverVar).s(".consume(").i(m.stateNumber).s(");");
		}
		else if (m.isEOF) {
			w.s(ctx.driverVar).s(".matchEOF(").i(m.stateNumber).s(");");
		}
		else {
			w.s(ctx.driverVar).s(".match(").i(m.stateNumber).s(", ").s(m.name).s(");");
		}
	}

	private static void emitMatchSet(DirectJavaWriter w, EmitContext ctx, MatchSet m, boolean invert) throws IOException {
		boolean verified = !invert && (m.verifiedLL1 || ctx.flatVerifiedOp == m);
		if (ctx.flatVerifiedOp == m) {
			ctx.flatVerifiedOp = null;
		}
		if (verified) {
			w.s(ctx.driverVar).s(".consume(").i(m.stateNumber).s(");");
		}
		else if (!invert && m.compactSetT1 != null) {
			w.s(ctx.driverVar).s(".matchSet2(").i(m.stateNumber).s(", ").s(m.compactSetT1).s(", ").s(m.compactSetT2).s(");");
		}
		else if (!invert && m.compactSetBitset != null) {
			w.s(ctx.driverVar).s(".matchSetMask(").i(m.stateNumber).s(", ").i(m.compactSetBitset.shift).s(", ")
				.s(m.compactSetBitset.getHexMask()).s(");");
		}
		else {
			w.s("_la = ").s(ctx.driverVar).s(".la1(); ").s(ctx.driverVar).s(".")
				.s((!invert && m.setContainsEOF) ? "matchSetEOF(" : "matchSet(")
				.i(m.stateNumber).s(", ");
			if (invert) {
				w.s("_la > 0 && !(");
				DirectJavaActionEmitter.emitTestSetInline(w, m.expr);
				w.c(')');
			}
			else {
				DirectJavaActionEmitter.emitTestSetInline(w, m.expr);
			}
			w.s(");");
		}
	}

	private static void emitSemPred(DirectJavaWriter w, EmitContext ctx, SemPred p) throws IOException {
		if (p.hasDirectPrecedence) {
			if (!p.deferSetState) {
				w.s("setState(").i(p.stateNumber).s("); ");
			}
			w.s("if (_p > ").i(p.directPrecedence).s(") ").s(ctx.driverVar)
				.s(".throwFailedPredicate(").i(p.stateNumber).s(", ");
		}
		else if (JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(p.ast)) {
			int prec = ((PrecedencePredicateTransition) p.ast.atnState.transition(0)).precedence;
			w.s("setState(").i(p.stateNumber).s("); if (!").s(ctx.driverVar).s(".precpred(").i(prec)
				.s(")) ").s(ctx.driverVar).s(".throwFailedPredicate(").i(p.stateNumber).s(", ");
		}
		else {
			w.s("setState(").i(p.stateNumber).s("); if (!(");
			DirectJavaActionEmitter.emitChunks(w, p.chunks, "");
			w.s(")) ").s(ctx.driverVar).s(".throwFailedPredicate(").i(p.stateNumber).s(", ");
		}
		w.w(p.predicate);
		if (p.failChunks != null && !p.failChunks.isEmpty()) {
			w.s(", ");
			DirectJavaActionEmitter.emitChunks(w, p.failChunks, "");
		}
		else if (p.msg != null && !p.msg.isEmpty()) {
			w.s(", ").w(p.msg);
		}
		w.s(");");
	}
}
