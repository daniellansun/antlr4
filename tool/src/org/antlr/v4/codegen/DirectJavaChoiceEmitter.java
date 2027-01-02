/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.QuantifierAST;

import java.io.IOException;
import java.util.List;

/**
 * Single-author Java emitter for all LL(1) and LL(*) choice and loop blocks
 * shared by both the ST4-free direct path and the ST4 {@code Java.stg} bridge.
 */
final class DirectJavaChoiceEmitter {
	private DirectJavaChoiceEmitter() {
	}

	/**
	 * Writes an LL(1) alternative block.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c choice to write
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1AltBlock(DirectJavaWriter w, Parser parser, LL1AltBlock c,
								String tokenLabelType, JavaChildEmitter children) throws IOException {
		String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		boolean compactSyncLa = isCompactSyncLa(parser);
		boolean hasTests = c.altTests != null && !c.altTests.isEmpty();
		if (c.deferredSync) {
			w.ln("for (;;) {");
			if (hasTests) {
				w.s("\t_la = _laAt(").i(c.stateNumber).ln(");");
				emitIfElseTestChain(w, parser, c, tokenLabelType, children, "\t", "\t\t");
				emitDeferredSyncMiss(w, parser, c, tokenLabelType, children, "\t", true);
			}
			else {
				w.s("\tswitch (");
				if (c.defaultArmTest != null) w.s("_la = ");
				w.s("_laAt(").i(c.stateNumber).ln(")) {").push("\t");
				emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t\t", tokenLabelType, children);
				w.pop().nl().s("\tdefault:");
				if (c.defaultArmTest != null) {
					w.nl().s("\t\tif (");
					DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "defaultArmTest", c.defaultArmTest, children);
					w.ln(") {").push("\t\t\t");
					DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "defaultArmAlt", c.defaultArmAlt, children);
					w.pop().nl().ln("\t\t}");
					emitDeferredSyncMiss(w, parser, c, tokenLabelType, children, "\t\t", false);
				}
				else if (compactCtrl) {
					w.s(" if (_syncChoiceMiss()) continue; ");
					DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
					w.nl();
				}
				else {
					w.nl().ln("\t\tif (_syncChoiceMiss()) continue;").push("\t\t");
					DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
					w.pop().nl();
				}
				w.ln("\t}");
			}
			w.ln("\tbreak;").c('}');
			return;
		}

		boolean hasPreamble = c.preamble != null && !c.preamble.isEmpty();
		if (c.deferredRule != null) {
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", c.preamble, true, children); w.nl(); }
			if (hasTests) w.ln("_la = _input.LA(1);");
		}
		else if (c.label == null && !hasPreamble && compactSyncLa) {
			if (hasTests) w.s("_la = _syncLa(").i(c.stateNumber).ln(");");
		}
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", c.preamble, true, children); w.nl(); }
			if (hasTests) w.ln("_la = _input.LA(1);");
		}

		if (hasTests) {
			emitIfElseTestChain(w, parser, c, tokenLabelType, children, "", "\t");
			w.c(compactCtrl ? ' ' : '\n').ln("else {");
			emitDeferredRetryAndError(w, parser, c, tokenLabelType, children, ctxPrefix);
			w.c('}');
		}
		else {
			w.s("switch (");
			if (c.defaultArmTest != null) w.s("_la = ");
			if (c.deferredRule == null && c.label == null && !hasPreamble && compactSyncLa) {
				w.s("_syncLa(").i(c.stateNumber).c(')');
			}
			else w.s("_input.LA(1)");
			w.ln(") {");
			emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t", tokenLabelType, children);
			w.nl().ln("default:");
			if (c.defaultArmTest != null) {
				w.s("\tif (");
				DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "defaultArmTest", c.defaultArmTest, children);
				w.ln(") {").push("\t\t");
				DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "defaultArmAlt", c.defaultArmAlt, children);
				w.pop().nl().ln("\t}").ln("\telse {").push("\t");
				emitDeferredRetryAndError(w, parser, c, tokenLabelType, children, ctxPrefix);
				w.pop().ln("\t}").c('}');
			}
			else {
				emitDeferredRetryAndError(w, parser, c, tokenLabelType, children, ctxPrefix);
				w.c('}');
			}
		}
	}

	private static void emitDeferredSyncMiss(DirectJavaWriter w, Parser parser, LL1AltBlock c,
											 String tokenLabelType, JavaChildEmitter children,
											 String indent, boolean cuddleElse) throws IOException {
		if (DirectJavaRuleEmitter.isCompactControlFlow(parser)) {
			w.s(cuddleElse ? " else { if (_syncChoiceMiss()) continue; " : (indent + "else { if (_syncChoiceMiss()) continue; "));
			DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
			w.ln(" }");
		}
		else {
			if (cuddleElse) w.nl();
			w.s(indent).ln("else {").s(indent).ln("\tif (_syncChoiceMiss()) continue;").push(indent + "\t");
			DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
			w.pop().nl().s(indent).ln("}");
		}
	}

	private static void emitIfElseTestChain(DirectJavaWriter w, Parser parser, LL1AltBlock c,
											String tokenLabelType, JavaChildEmitter children,
											String lineIndent, String bodyIndent) throws IOException {
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		for (int i = 0, n = c.altTests.size(); i < n; i++) {
			if (i == 0) {
				w.s(lineIndent).s("if (");
			}
			else if (compactCtrl) {
				w.s(" else if (");
			}
			else {
				w.nl().s(lineIndent).s("else if (");
			}
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "altTests", c.altTests, i, children);
			w.ln(") {").push(bodyIndent);
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, i, children);
			w.pop().nl().s(lineIndent).c('}');
		}
	}

	private static void emitDeferredRetryAndError(DirectJavaWriter w, Parser parser, LL1AltBlock c,
												  String tokenLabelType, JavaChildEmitter children,
												  String ctxPrefix) throws IOException {
		RuleFunction dr = c.deferredRule;
		if (dr != null) {
			if (DirectJavaRuleEmitter.isCompactControlFlow(parser)) {
				w.s("\tif (!_synced) { _synced = true; _localctx = new ").s(ctxPrefix).s(dr.ctxType)
					.s("(_ctx, _parentState); _enterDeferred(_localctx, ").i(dr.startState.stateNumber)
					.s(", RULE_").s(dr.name).s(", ").i(c.stateNumber).ln("); continue; }");
			}
			else {
				w.ln("\tif (!_synced) {").ln("\t\t_synced = true;")
					.s("\t\t_localctx = new ").s(ctxPrefix).s(dr.ctxType).ln("(_ctx, _parentState);")
					.s("\t\t_enterDeferred(_localctx, ").i(dr.startState.stateNumber)
					.s(", RULE_").s(dr.name).s(", ").i(c.stateNumber).ln(");").ln("\t\tcontinue;").ln("\t}");
			}
		}
		w.push("\t");
		DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
		w.pop().nl();
	}

	private static void emitLL1SwitchArms(DirectJavaWriter w, Parser parser, List<String[]> altLook,
										  List<CodeBlockForAlt> alts, String armIndent,
										  String tokenLabelType, JavaChildEmitter children) throws IOException {
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) w.nl();
			emitCases(w, compactCtrl, altLook.get(i), children);
			w.nl().push(armIndent);
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", alts, i, children);
			w.pop();
			if (compactCtrl && alts.get(i).inlineBreak) w.s(" break;");
			else w.nl().s(armIndent).s("break;");
		}
	}

	/**
	 * Writes an LL(1) optional block.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c optional block
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1OptionalBlock(DirectJavaWriter w, Parser parser, LL1OptionalBlock c,
									 String tokenLabelType, JavaChildEmitter children) throws IOException {
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		boolean compactSyncLa = isCompactSyncLa(parser);
		boolean hasTests = c.altTests != null && !c.altTests.isEmpty();
		if (hasTests) {
			if (compactSyncLa) w.s("_la = _syncLa(").i(c.stateNumber).ln(");");
			else w.s("_sync(").i(c.stateNumber).ln(");").ln("_la = _input.LA(1);");
			emitIfElseTestChain(w, parser, c, tokenLabelType, children, "", "\t");
		}
		else {
			if (!compactSyncLa) w.s("_sync(").i(c.stateNumber).ln(");");
			w.s("switch (").s(compactSyncLa ? ("_syncLa(" + c.stateNumber + ")") : "_input.LA(1)").ln(") {");
			emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t", tokenLabelType, children);
			if (!compactCtrl) w.nl().ln("default:").s("\tbreak;");
			w.nl().c('}');
		}
	}

	/**
	 * Writes a single-alternative LL(1) optional, using a compact match when one applies.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c optional block
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1OptionalBlockSingleAlt(DirectJavaWriter w, Parser parser, LL1OptionalBlockSingleAlt c,
											  String tokenLabelType, JavaChildEmitter children) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s("_matchOpt(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ").s(single.name).s(");");
			return;
		}
		emitFusedOrSyncPreamble(w, parser, c.stateNumber, c.getFusedSyncLaVar(), c.preamble, tokenLabelType, children);
		w.s("if (");
		DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "expr", c.expr, children);
		w.ln(") {").push("\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, true, children);
		w.pop().nl().c('}');
	}

	/**
	 * Writes a single-alternative LL(1) star loop.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c star loop
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1StarBlockSingleAlt(DirectJavaWriter w, Parser parser, LL1StarBlockSingleAlt c,
										  String tokenLabelType, JavaChildEmitter children) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s("_matchStar(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ")
				.i(c.loopBackStateNumber).s(", ").s(single.name).s(");");
			return;
		}
		if (DirectJavaRuleEmitter.isCompactControlFlow(parser) && c.compactForLoop) {
			w.s("for (").s(c.getFusedSyncLaVar()).s(" = _syncLa(").i(c.stateNumber).s("); ");
			DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "loopExpr", (SrcOp) c.loopExpr, children);
			w.s("; ").s(c.getFusedIterSyncLaVar()).s(" = _syncLa(").i(c.loopBackStateNumber).ln(")) {").push("\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, true, children);
			w.pop().nl().c('}');
			return;
		}
		emitFusedOrSyncPreamble(w, parser, c.stateNumber, c.getFusedSyncLaVar(), c.preamble, tokenLabelType, children);
		w.s("while (");
		DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "loopExpr", (SrcOp) c.loopExpr, children);
		w.ln(") {").push("\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, true, children);
		w.pop().nl();
		emitFusedOrSyncIteration(w, parser, c.loopBackStateNumber, c.getFusedIterSyncLaVar(), c.iteration, tokenLabelType, children);
		w.c('}');
	}

	/**
	 * Writes a single-alternative LL(1) plus loop.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c plus loop
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLL1PlusBlockSingleAlt(DirectJavaWriter w, Parser parser, LL1PlusBlockSingleAlt c,
										  String tokenLabelType, JavaChildEmitter children) throws IOException {
		w.s("_sync(").i(c.blockStartStateNumber).ln(");");
		if (c.preamble != null && !c.preamble.isEmpty()) {
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", c.preamble, true, children);
			w.nl();
		}
		w.ln("do {").push("\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, true, children);
		w.pop().nl();
		emitFusedOrSyncIteration(w, parser, c.stateNumber, c.getFusedIterSyncLaVar(), c.iteration, tokenLabelType, children);
		w.s("} while ( ");
		DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "loopExpr", (SrcOp) c.loopExpr, children);
		w.s(" );");
	}

	private static void emitFusedOrSyncPreamble(DirectJavaWriter w, Parser parser, int stateNumber, String fusedVar,
												List<SrcOp> preamble, String tokenLabelType, JavaChildEmitter children)
			throws IOException {
		if (fusedVar != null) {
			w.s(fusedVar).s(" = _syncLa(").i(stateNumber).ln(");");
		}
		else {
			w.s("_sync(").i(stateNumber).ln(");");
			if (preamble != null && !preamble.isEmpty()) {
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", preamble, true, children);
				w.nl();
			}
		}
	}

	private static void emitFusedOrSyncIteration(DirectJavaWriter w, Parser parser, int stateNumber, String iterVar,
												 List<SrcOp> iteration, String tokenLabelType,
												 JavaChildEmitter children) throws IOException {
		if (iterVar != null) {
			w.c('\t').s(iterVar).s(" = _syncLa(").i(stateNumber).ln(");");
		}
		else {
			w.s("\t_sync(").i(stateNumber).ln(");");
			if (iteration != null && !iteration.isEmpty()) {
				w.push("\t");
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "iteration", iteration, false, children);
				w.pop().nl();
			}
		}
	}

	/**
	 * Writes a full-ATN alternative block.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c alternative block
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitAltBlock(DirectJavaWriter w, Parser parser, AltBlock c,
							 String tokenLabelType, JavaChildEmitter children) throws IOException {
		String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		boolean hasPreamble = c.preamble != null && !c.preamble.isEmpty();
		if (c.deferredRule != null || c.deferredLeftRecRule != null) {
			boolean isLr = c.deferredLeftRecRule != null;
			RuleFunction dr = isLr ? c.deferredLeftRecRule : c.deferredRule;
			w.s("int _dalt = _localctx == null ? _syncPredictDeferred(").i(c.stateNumber).s(", ").i(c.decision)
				.s(") : _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");");
			if (compactCtrl) {
				w.s("if (_dalt == 0) { _localctx = new ").s(ctxPrefix).s(dr.ctxType)
					.s(isLr ? "(_parentctx, _parentState); _prevctx = _localctx; _enterRecDeferred(_localctx, " : "(_ctx, _parentState); enterRule(_localctx, ")
					.i(dr.startState.stateNumber).s(", RULE_").s(dr.name)
					.s("); _dalt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln("); }");
			}
			else {
				w.ln("if (_dalt == 0) {").s("\t_localctx = new ").s(ctxPrefix).s(dr.ctxType)
					.ln(isLr ? "(_parentctx, _parentState);" : "(_ctx, _parentState);");
				if (isLr) w.ln("\t_prevctx = _localctx;");
				w.s(isLr ? "\t_enterRecDeferred(_localctx, " : "\tenterRule(_localctx, ")
					.i(dr.startState.stateNumber).s(", RULE_").s(dr.name).ln(");")
					.s("\t_dalt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");").ln("}");
			}
			emitAltDispatch(w, parser, c, "_dalt", tokenLabelType, children);
		}
		else if (c.compactTwoAlt) {
			w.s("if ((_alt = ");
			emitChoicePredict(w, c);
			w.ln(") == 1) {").push("\t");
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, 0, children);
			w.pop().nl().c('}');
			emitCompactTwoAltSecondArm(w, parser, "_alt", c.alts, tokenLabelType, children);
		}
		else if (c.label == null && !hasPreamble) {
			if (c.hoistedRecRuleName != null) {
				w.s("_alt = ");
				emitChoicePredict(w, c);
				w.ln(";");
				emitHoistedRecPush(w, "", ctxPrefix, c.hoistedRecCtxType, c.hoistedRecRuleName);
				w.ln("switch ( _alt ) {");
			}
			else if (c.hoistedOuterAlt) {
				w.s("_alt = ");
				emitChoicePredict(w, c);
				w.ln(";");
				w.ln("enterOuterAlt(_localctx, _alt);");
				w.ln("switch ( _alt ) {");
			}
			else {
				w.s("switch ( ");
				emitChoicePredict(w, c);
				w.ln(" ) {");
			}
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType, children);
			w.nl().c('}');
		}
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", c.preamble, true, children); w.nl(); }
			w.s("switch ( _adaptivePredict(").i(c.decision).ln(") ) {");
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType, children);
			w.nl().c('}');
		}
	}

	private static void emitChoicePredict(DirectJavaWriter w, org.antlr.v4.codegen.model.Choice c) throws IOException {
		if (c.directLl2 != null) { w.s(c.directLl2.helperName).s("()"); }
		else { w.s("_syncPredict(").i(c.stateNumber).s(", ").i(c.decision).c(')'); }
	}

	private static void emitAltDispatch(DirectJavaWriter w, Parser parser, AltBlock c,
										String varName, String tokenLabelType, JavaChildEmitter children)
			throws IOException {
		if (c.compactTwoAlt) {
			w.s("if (").s(varName).ln(" == 1) {").push("\t");
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, 0, children);
			w.pop().nl().c('}');
			emitCompactTwoAltSecondArm(w, parser, varName, c.alts, tokenLabelType, children);
		}
		else {
			w.s("switch ( ").s(varName).ln(" ) {");
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType, children);
			w.nl().c('}');
		}
	}

	private static void emitCompactTwoAltSecondArm(DirectJavaWriter w, Parser parser,
												   String varName, List<CodeBlockForAlt> alts,
												   String tokenLabelType, JavaChildEmitter children)
			throws IOException {
		if (DirectJavaRuleEmitter.isCompactControlFlow(parser)) {
			w.s(" else if (");
		}
		else {
			w.nl().s("else if (");
		}
		w.s(varName).ln(" == 2) {").push("\t");
		DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", alts, alts.size() - 1, children);
		w.pop().nl().c('}');
	}

	private static void emitNumberedSwitchArms(DirectJavaWriter w, Parser parser,
											   List<CodeBlockForAlt> alts, boolean greedy,
											   String tokenLabelType, JavaChildEmitter children) throws IOException {
		boolean compactCtrl = DirectJavaRuleEmitter.isCompactControlFlow(parser);
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) w.nl();
			w.s("case ").i(i + 1).s(greedy ? ":" : "+1:").nl().push("\t");
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", alts, i, children);
			w.pop();
			if (compactCtrl && alts.get(i).inlineBreak) w.s(" break;");
			else w.nl().s("\tbreak;");
		}
	}

	/**
	 * Writes a full-ATN optional.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c optional block
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOptionalBlock(DirectJavaWriter w, Parser parser, OptionalBlock c,
								  String tokenLabelType, JavaChildEmitter children) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		boolean greedy = isGreedy(c.ast);
		if (single != null) {
			w.s("_matchOptPredict(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ")
				.i(c.decision).s(", ").s(greedy ? "1" : "2").s(", ").s(single.name).s(");");
		}
		else if (c.alts.size() <= 1) {
			w.s("if ( ");
			emitChoicePredict(w, c);
			w.s("==").s(greedy ? "1" : "2").ln(" ) {").push("\t");
			DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, 0, children);
			w.pop().nl().c('}');
		}
		else {
			w.s("switch ( ");
			emitChoicePredict(w, c);
			w.ln(" ) {");
			emitNumberedSwitchArms(w, parser, c.alts, greedy, tokenLabelType, children);
			w.nl().c('}');
		}
	}

	/**
	 * Writes a full-ATN star loop, including a direct precedence or LL(2) switch when attached.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c star loop
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitStarBlock(DirectJavaWriter w, Parser parser, StarBlock c,
							  String tokenLabelType, JavaChildEmitter children) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s("_matchStarPredict(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ")
				.i(c.loopBackStateNumber).s(", ").i(c.decision).s(", ").i(c.continueAlt).s(", ").s(single.name).s(");");
			return;
		}
		if (c.directPrecSwitch != null) {
			w.s("for (int _pstate = ").i(c.stateNumber).s("; (_alt = _precSwitch").i(c.decision)
				.s("(_p, _pstate)) != 0; _pstate = ").i(c.loopBackStateNumber).ln(") {");
			if (c.iteration != null && !c.iteration.isEmpty()) {
				w.push("\t");
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "iteration", c.iteration, false, children);
				w.pop().nl();
			}
			if (c.hoistedRecRuleName != null) {
				String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
				w.s("\tif (_alt < 0) _alt = _syncPredict(").i(c.directPrecSwitch.innerStateNumber)
					.s(", ").i(c.directPrecSwitch.innerDecision).ln(");");
				emitHoistedRecPush(w, "\t", ctxPrefix, c.hoistedRecCtxType, c.hoistedRecRuleName);
				w.ln("\tswitch (_alt) {").push("\t");
			}
			else {
				w.s("switch (_alt > 0 ? _alt : _syncPredict(").i(c.directPrecSwitch.innerStateNumber)
					.s(", ").i(c.directPrecSwitch.innerDecision).ln(")) {").push("\t");
			}
			for (int i = 0, n = c.alts.size(); i < n; i++) {
				if (i > 0) w.nl();
				w.s("case ").i(i + 1).ln(":").push("\t\t");
				DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, i, children);
				w.pop().nl().s("\t\tbreak;");
			}
			w.pop().nl().ln("\t}").c('}');
			return;
		}
		if (c.directLl2 != null) {
			DirectJavaLl2ChoiceSupport.emitStarBlockLl2(w, parser, c, tokenLabelType, children);
			return;
		}
		w.s("_alt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");")
			.s("while (_alt==").i(c.continueAlt).ln(") {");
		if (c.iteration != null && !c.iteration.isEmpty()) {
			w.push("\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "iteration", c.iteration, false, children);
			w.pop().nl();
		}
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, false, children);
		w.nl().s("\t_alt = _syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");").c('}');
	}

	/**
	 * Writes a full-ATN plus loop.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param c plus loop
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitPlusBlock(DirectJavaWriter w, Parser parser, PlusBlock c,
							  String tokenLabelType, JavaChildEmitter children) throws IOException {
		boolean greedy = isGreedy(c.ast);
		w.s("_sync(").i(c.blockStartStateNumber).ln(");");
		if (c.alts.size() > 1) w.s("_alt = ").i(c.continueAlt).ln(";");
		w.ln("do {");
		if (c.alts.size() > 1) {
			w.ln("\tswitch (_alt) {").push("\t");
			for (int i = 0, n = c.alts.size(); i < n; i++) {
				if (i > 0) w.nl();
				w.s("case ").i(i + 1).s(greedy ? ":" : "+1:").nl().push("\t");
				DirectJavaOpEmitter.emitOpAt(w, parser, tokenLabelType, "alts", c.alts, i, children);
				w.pop().nl().s("\tbreak;");
			}
			w.pop().nl().ln("\tdefault:").push("\t\t");
			DirectJavaOpEmitter.emitSingleOp(w, parser, tokenLabelType, "error", c.error, children);
			w.pop().nl().ln("\t}");
		}
		else {
			w.push("\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, false, children);
			w.pop().nl();
		}
		w.s("\t_alt = _syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");")
			.s("} while (_alt==").i(c.continueAlt).s(");");
	}

	private static void emitCases(DirectJavaWriter w, boolean compactCtrl, String[] ttypes,
								  JavaChildEmitter children) throws IOException {
		if (compactCtrl) {
			if (children != null) {
				children.emitCompactCases(w, ttypes);
				return;
			}
			for (int i = 0; i < ttypes.length; i++) {
				if (i > 0) {
					w.c(' ').wrapNl();
				}
				w.s("case ").s(ttypes[i]).c(':');
			}
			return;
		}
		for (int i = 0; i < ttypes.length; i++) {
			if (i > 0) w.nl();
			w.s("case ").s(ttypes[i]).c(':');
		}
	}

	/**
	 * Returns whether {@code ast} is a greedy quantifier. A non-quantifier is treated as greedy.
	 *
	 * @param ast subrule root
	 * @return {@code false} only for a nongreedy quantifier
	 */
	static boolean isGreedy(GrammarAST ast) {
		return !(ast instanceof QuantifierAST) || ((QuantifierAST) ast).isGreedy();
	}

	private static void emitHoistedRecPush(DirectJavaWriter w, String indent,
										   String ctxPrefix, String ctxType, String ruleName) throws IOException {
		w.s(indent).s("_localctx = new ").s(ctxPrefix).s(ctxType).ln("(_parentctx, _parentState);");
		w.s(indent).s("pushNewRecursionContext(_localctx, _startState, RULE_").s(ruleName).ln(");");
	}

	private static boolean isCompactSyncLa(Parser parser) {
		return parser != null && parser.compactSyncLa;
	}
}
