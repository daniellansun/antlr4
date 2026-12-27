/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.DirectJavaCodeEmitter.UnsupportedModelNode;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.ArgAction;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.InSetHelper;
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
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * Direct Java emitter dispatching rule-body {@link SrcOp} nodes and emitting
 * leaf operations ({@link InvokeRule}, {@link MatchToken}, {@link MatchSet},
 * {@link Wildcard}, {@link InlineOpGroup}, and label/capture ops).
 */
final class DirectJavaOpEmitter {
	private DirectJavaOpEmitter() {
	}

	/**
	 * Writes a list of operations, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 * @param attrName model attribute name used by the child emitter
	 * @param ops operations to write
	 * @param separateWithNewline {@code true} to put each operation on its own line
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOpList(DirectJavaWriter w, Parser parser, String tokenLabelType,
						   String attrName, List<? extends SrcOp> ops, boolean separateWithNewline,
						   JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitOpList(w, attrName, ops, separateWithNewline);
			return;
		}
		emitSrcOps(w, parser, ops, tokenLabelType, separateWithNewline);
	}

	/**
	 * Writes the operation at {@code index}, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 * @param attrName model attribute name used by the child emitter
	 * @param ops operation list
	 * @param index index to write
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOpAt(DirectJavaWriter w, Parser parser, String tokenLabelType,
						 String attrName, List<? extends SrcOp> ops, int index,
						 JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitOpAt(w, attrName, ops, index);
			return;
		}
		emitSrcOp(w, parser, ops.get(index), tokenLabelType);
	}

	/**
	 * Writes one operation, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 * @param attrName model attribute name used by the child emitter
	 * @param op operation to write
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSingleOp(DirectJavaWriter w, Parser parser, String tokenLabelType,
							 String attrName, SrcOp op, JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitSingleOp(w, attrName, op);
			return;
		}
		emitSrcOp(w, parser, op, tokenLabelType);
	}

	/**
	 * Writes {@code ops}, skipping null and empty actions.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param ops operations to write, or {@code null}
	 * @param tokenLabelType token type name
	 * @param separateWithNewline {@code true} to put each operation on its own line
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSrcOps(DirectJavaWriter w, Parser parser, List<? extends SrcOp> ops,
						   String tokenLabelType, boolean separateWithNewline) throws IOException
	{
		if (ops == null) {
			return;
		}
		boolean emitted = false;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			boolean empty = isEmptyOp(op);
			if (!emitted && empty) {
				continue;
			}
			if (emitted && separateWithNewline) {
				w.nl();
			}
			if (!empty) {
				emitSrcOp(w, parser, op, tokenLabelType);
				emitted = true;
			}
		}
	}

	/**
	 * Returns whether {@code op} writes no source.
	 *
	 * @param op operation to test, or {@code null}
	 * @return {@code true} for {@code null} or an action with no chunks
	 */
	static boolean isEmptyOp(SrcOp op) {
		if (op == null) {
			return true;
		}
		if (op.getClass() == Action.class) {
			List<org.antlr.v4.codegen.model.chunk.ActionChunk> chunks = ((Action) op).chunks;
			if (chunks == null || chunks.isEmpty()) {
				return true;
			}
			for (int i = 0, n = chunks.size(); i < n; i++) {
				org.antlr.v4.codegen.model.chunk.ActionChunk ch = chunks.get(i);
				if (!(ch instanceof org.antlr.v4.codegen.model.chunk.ActionText)) {
					return false;
				}
				String t = ((org.antlr.v4.codegen.model.chunk.ActionText) ch).text;
				if (t != null && !t.isEmpty()) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * Writes one operation.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param op operation to write, or {@code null}
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSrcOp(DirectJavaWriter w, Parser parser, SrcOp op, String tokenLabelType) throws IOException {
		if (op == null) {
			return;
		}
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		if (op instanceof MatchToken) {
			if (op instanceof Wildcard) emitWildcard(w, parser, (Wildcard) op, ctxPrefix);
			else if (op instanceof MatchSet) emitMatchSet(w, parser, (MatchSet) op, op instanceof MatchNotSet, ctxPrefix);
			else emitMatchToken(w, parser, (MatchToken) op, ctxPrefix);
		}
		else if (op instanceof InvokeRule) {
			emitInvokeRule(w, parser, (InvokeRule) op, ctxPrefix);
		}
		else if (op instanceof InlineOpGroup) {
			List<SrcOp> groupOps = ((InlineOpGroup) op).ops;
			boolean emitted = false;
			for (int i = 0, n = groupOps.size(); i < n; i++) {
				SrcOp gop = groupOps.get(i);
				if (gop == null) continue;
				if (emitted) w.c(' ');
				emitted = true;
				emitSrcOp(w, parser, gop, tokenLabelType);
			}
		}
		else if (op instanceof CodeBlockForOuterMostAlt) {
			DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, (CodeBlockForOuterMostAlt) op, tokenLabelType, null);
		}
		else if (op instanceof CodeBlockForAlt) {
			DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, (CodeBlockForAlt) op, tokenLabelType, null);
		}
		else if (op instanceof LL1OptionalBlock) {
			DirectJavaChoiceEmitter.emitLL1OptionalBlock(w, parser, (LL1OptionalBlock) op, tokenLabelType, null);
		}
		else if (op instanceof LL1AltBlock) {
			DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, (LL1AltBlock) op, tokenLabelType, null);
		}
		else if (op instanceof LL1OptionalBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, parser, (LL1OptionalBlockSingleAlt) op, tokenLabelType, null);
		}
		else if (op instanceof LL1StarBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt(w, parser, (LL1StarBlockSingleAlt) op, tokenLabelType, null);
		}
		else if (op instanceof LL1PlusBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1PlusBlockSingleAlt(w, parser, (LL1PlusBlockSingleAlt) op, tokenLabelType, null);
		}
		else if (op instanceof OptionalBlock) {
			DirectJavaChoiceEmitter.emitOptionalBlock(w, parser, (OptionalBlock) op, tokenLabelType, null);
		}
		else if (op instanceof AltBlock) {
			DirectJavaChoiceEmitter.emitAltBlock(w, parser, (AltBlock) op, tokenLabelType, null);
		}
		else if (op instanceof StarBlock) {
			DirectJavaChoiceEmitter.emitStarBlock(w, parser, (StarBlock) op, tokenLabelType, null);
		}
		else if (op instanceof PlusBlock) {
			DirectJavaChoiceEmitter.emitPlusBlock(w, parser, (PlusBlock) op, tokenLabelType, null);
		}
		else if (op instanceof SemPred) {
			DirectJavaActionEmitter.emitSemPred(w, (SemPred) op, ctxPrefix);
		}
		else if (op instanceof ArgAction) {
			DirectJavaActionEmitter.emitChunks(w, ((ArgAction) op).chunks, ctxPrefix);
		}
		else if (op instanceof Action) {
			DirectJavaActionEmitter.emitChunks(w, ((Action) op).chunks, ctxPrefix);
		}
		else if (op instanceof AddToLabelList) {
			AddToLabelList a = (AddToLabelList) op;
			DirectJavaActionEmitter.emitTypedContext(w, a.label.ctx, ctxPrefix).c('.').s(a.listName).s(".add(");
			DirectJavaActionEmitter.emitLabelRef(w, a.label, ctxPrefix);
			w.s(");");
		}
		else if (op instanceof CaptureNextToken) {
			w.s(((CaptureNextToken) op).varName).s(" = _input.LT(1);");
		}
		else if (op instanceof CaptureNextTokenType) {
			w.s(((CaptureNextTokenType) op).varName).s(" = _input.LA(1);");
		}
		else if (op instanceof ThrowNoViableAlt) {
			w.s("throw new NoViableAltException(this);");
		}
		else if (op instanceof TestSetInline) {
			DirectJavaActionEmitter.emitTestSetInline(w, (TestSetInline) op);
		}
		else if (op instanceof OutlinedAltCall) {
			emitOutlinedAltCall(w, (OutlinedAltCall) op);
		}
		else if (op instanceof Sync) {
			throw UnsupportedModelNode.INSTANCE;
		}
		else {
			throw UnsupportedModelNode.INSTANCE;
		}
	}

	private static void emitInvokeRule(DirectJavaWriter w, Parser parser, InvokeRule r, String ctxPrefix)
			throws IOException {
		w.s("setState(").i(r.stateNumber).w(parser.compactAltBlocks ? "); " : ");\n");
		emitLabelAssignments(w, r.getLabels(), ctxPrefix);
		w.s(r.name).c('(');
		String precOpt = r.ast instanceof GrammarASTWithOptions ? ((GrammarASTWithOptions) r.ast).getOptionString("p") : null;
		boolean hasArgs = r.argExprsChunks != null && !r.argExprsChunks.isEmpty();
		if (precOpt != null) {
			w.s(precOpt);
			if (hasArgs) w.c(',');
		}
		if (hasArgs) DirectJavaActionEmitter.emitChunks(w, r.argExprsChunks, ctxPrefix);
		w.s(");");
	}

	private static void emitMatchToken(DirectJavaWriter w, Parser parser, MatchToken m, String ctxPrefix)
			throws IOException {
		if (m.verifiedLL1) {
			emitLabelAssignments(w, m.labels, ctxPrefix);
			w.s("_consumeVerified(").i(m.stateNumber).s(", ").s(m.name).s(");");
		}
		else if (parser.fusedStateMatch) {
			emitLabelAssignments(w, m.labels, ctxPrefix);
			if (m.isEOF) w.s("_matchEOF(").i(m.stateNumber).s(");");
			else w.s("_match(").i(m.stateNumber).s(", ").s(m.name).s(");");
		}
		else {
			w.s("setState(").i(m.stateNumber).ln(");");
			emitLabelAssignments(w, m.labels, ctxPrefix);
			if (m.isEOF) w.s("_matchEOF();");
			else w.s("_match(").s(m.name).s(");");
		}
	}

	private static void emitMatchSet(DirectJavaWriter w, Parser parser, MatchSet m, boolean invert, String ctxPrefix)
			throws IOException {
		if (!invert && m.verifiedLL1) {
			emitLabelAssignments(w, m.labels, ctxPrefix);
			w.s("_consume(").i(m.stateNumber).s(");");
		}
		else if (!invert && m.compactSetT1 != null) {
			emitLabelAssignments(w, m.labels, ctxPrefix);
			w.s("_matchSet2(").i(m.stateNumber).s(", ").s(m.compactSetT1).s(", ").s(m.compactSetT2).s(");");
		}
		else if (!invert && m.compactSetBitset != null) {
			emitLabelAssignments(w, m.labels, ctxPrefix);
			w.s("_matchSetMask(").i(m.stateNumber).s(", ").i(m.compactSetBitset.shift).s(", ");
			if (m.expr.compactBitmaskTests) w.s(m.compactSetBitset.getHexMask());
			else {
				List<String> ttypes = m.compactSetBitset.ttypes;
				for (int i = 0, n = ttypes.size(); i < n; i++) {
					if (i > 0) w.s(" | ");
					w.s("(1L << ");
					DirectJavaActionEmitter.emitOffsetShift(w, ttypes.get(i), m.compactSetBitset.shift);
					w.c(')');
				}
			}
			w.s(");");
		}
		else if (parser.fusedStateMatch && parser.compactControlFlow) {
			w.s("{ Token _st = _lt1(").i(m.stateNumber).s("); _la = _st.getType(); ");
			emitSetCall(w, m, invert, ctxPrefix);
			w.s(" }");
		}
		else if (parser.fusedStateMatch) {
			w.s("{Token _st = _lt1(").i(m.stateNumber).s(");_la = _st.getType();\t");
			emitSetCall(w, m, invert, ctxPrefix);
			w.c('}');
		}
		else {
			w.s("setState(").i(m.stateNumber).s(");{Token _st = _input.LT(1);_la = _st.getType();\t");
			emitSetCall(w, m, invert, ctxPrefix);
			w.c('}');
		}
	}

	private static void emitSetCall(DirectJavaWriter w, MatchSet m, boolean invert, String ctxPrefix) throws IOException {
		emitLabelAssignments(w, m.labels, ctxPrefix);
		w.s((!invert && m.setContainsEOF) ? "_matchSetEOF(_st, " : "_matchSet(_st, ");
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

	private static void emitWildcard(DirectJavaWriter w, Parser parser, Wildcard wd, String ctxPrefix) throws IOException {
		if (parser.fusedStateMatch) {
			emitLabelAssignments(w, wd.labels, ctxPrefix);
			w.s("_matchWildcard(").i(wd.stateNumber).s(");");
		}
		else {
			w.s("setState(").i(wd.stateNumber).ln(");");
			emitLabelAssignments(w, wd.labels, ctxPrefix);
			w.s("matchWildcard();");
		}
	}

	private static void emitOutlinedAltCall(DirectJavaWriter w, OutlinedAltCall c) throws IOException {
		w.s(c.helperName).c('(');
		for (int i = 0, n = c.argExprs.size(); i < n; i++) {
			if (i > 0) w.s(", ");
			w.s(c.argExprs.get(i));
		}
		w.s(");");
	}

	/**
	 * Writes outlined set tests, switch-arm helpers, and bounded LL(2) helpers.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param rf rule that owns the helpers
	 * @param tokenLabelType token type name
	 * @param trailingNewline {@code true} when a newline already precedes the helpers
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOutlinedHelpers(DirectJavaWriter w, Parser parser, RuleFunction rf,
									String tokenLabelType, boolean trailingNewline) throws IOException
	{
		if (rf.outlinedInSetHelpers != null && !rf.outlinedInSetHelpers.isEmpty()) {
			for (int i = 0, n = rf.outlinedInSetHelpers.size(); i < n; i++) {
				InSetHelper h = rf.outlinedInSetHelpers.get(i);
				if (!trailingNewline) w.nl();
				w.s("private static boolean ").s(h.helperName).ln("(int _la) {").s("\treturn ");
				DirectJavaActionEmitter.emitTestSetInline(w, h.expr);
				w.ln(";").c('}');
				if (trailingNewline) w.nl();
			}
		}
		if (rf.outlinedAltHelpers != null && !rf.outlinedAltHelpers.isEmpty()) {
			String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
			for (int i = 0, n = rf.outlinedAltHelpers.size(); i < n; i++) {
				OutlinedAltHelper h = rf.outlinedAltHelpers.get(i);
				if (!trailingNewline) w.nl();
				w.s("private final void ").s(h.helperName).c('(').s(ctxPrefix).s(h.ctxType).s(" _localctx");
				if (h.needsPrecParam) w.s(", int _p");
				w.ln(") throws RecognitionException {");
				if (h.needsLaLocal) w.ln("\tint _la;");
				if (h.needsAltLocal) w.ln("\tint _alt;");
				w.push("\t");
				emitSrcOps(w, parser, h.ops, tokenLabelType, true);
				w.pop().nl().c('}');
				if (trailingNewline) w.nl();
			}
		}
		if (rf.directLl2Switches != null && !rf.directLl2Switches.isEmpty()) {
			for (int i = 0, n = rf.directLl2Switches.size(); i < n; i++) {
				DirectLL2Switch s = rf.directLl2Switches.get(i);
				if (!trailingNewline) w.nl();
				emitDirectLl2Switch(w, s);
				if (trailingNewline) w.nl();
			}
		}
	}

	/**
	 * Writes one bounded LL(2) prediction helper.
	 *
	 * @param w destination writer
	 * @param s helper model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitDirectLl2Switch(DirectJavaWriter w, DirectLL2Switch s) throws IOException {
		w.s("private int ").s(s.helperName).ln("() {")
			.ln("\tif (_canDirectPrecSwitch()) {")
			.s("\t\tswitch (_syncLa(").i(s.stateNumber).ln(")) {");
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
				.ln("\t\t\tswitch (_input.LA(2)) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.ln("\t\t\tbreak;");
		}
		w.ln("\t\t}")
			.s("\t\treturn _adaptivePredict(").i(s.decision).ln(");")
			.ln("\t}")
			.s("\treturn _syncPredict(").i(s.stateNumber).s(", ").i(s.decision).ln(");")
			.c('}');
	}

	/**
	 * Writes the case labels and return of one LL(2) arm.
	 *
	 * @param w destination writer
	 * @param c case arm
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitDirectLl2Case(DirectJavaWriter w, DirectLL2Switch.DirectCase c) throws IOException {
		for (int i = 0; i < c.tokenNames.length; i++) {
			if (i > 0) w.c(' ');
			w.s("case ").s(c.tokenNames[i]).c(':');
		}
		w.s(" return ").i(c.altNum).c(';');
	}

	private static void emitLabelAssignments(DirectJavaWriter w, Collection<Decl> labels, String ctxPrefix)
			throws IOException {
		if (labels == null || labels.isEmpty()) return;
		for (Decl l : labels) {
			DirectJavaActionEmitter.emitLabelRef(w, l, ctxPrefix);
			w.s(" = ");
		}
	}
}
