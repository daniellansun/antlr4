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
 * Direct Java emitter for LL(1) and LL(*) choice and loop blocks mirroring
 * {@code Java.stg} lines 810–1044.
 */
final class DirectJavaChoiceEmitter {
	private DirectJavaChoiceEmitter() {
	}

	static void emitLL1AltBlock(DirectJavaWriter w, Parser parser, LL1AltBlock c, String tokenLabelType)
			throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		boolean hasTests = c.altTests != null && !c.altTests.isEmpty();
		if (c.deferredSync) {
			w.ln("for (;;) {");
			if (hasTests) {
				w.s("\t_la = _laAt(").i(c.stateNumber).ln(");").s("\tif (");
				DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(0));
				w.ln(") {").push("\t\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
				w.pop().nl().s("\t}");
				for (int i = 1, n = c.altTests.size(); i < n; i++) {
					w.s(parser.compactControlFlow ? " " : "\n\t").s("else if (");
					DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(i));
					w.ln(") {").push("\t\t");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(i), tokenLabelType);
					w.pop().nl().s("\t}");
				}
				if (parser.compactControlFlow) {
					w.s(" else { if (_syncChoiceMiss()) continue; ");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
					w.ln(" } break;").c('}');
				}
				else {
					w.nl().ln("\telse {").ln("\t\tif (_syncChoiceMiss()) continue;").push("\t\t");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
					w.pop().nl().ln("\t}").ln("\tbreak;").c('}');
				}
			}
			else {
				w.s("\tswitch (");
				if (c.defaultArmTest != null) w.s("_la = ");
				w.s("_laAt(").i(c.stateNumber).ln(")) {").push("\t");
				emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t\t", tokenLabelType);
				w.pop().nl().s("\tdefault:");
				if (c.defaultArmTest != null) {
					w.nl().s("\t\tif (");
					DirectJavaActionEmitter.emitTestSetInline(w, c.defaultArmTest);
					w.ln(") {").push("\t\t\t");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.defaultArmAlt, tokenLabelType);
					w.pop().nl().ln("\t\t}");
					if (parser.compactControlFlow) {
						w.s("\t\telse { if (_syncChoiceMiss()) continue; ");
						DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
						w.ln(" }").ln("\t}").ln("\tbreak;").c('}');
					}
					else {
						w.ln("\t\telse {").ln("\t\t\tif (_syncChoiceMiss()) continue;").push("\t\t\t");
						DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
						w.pop().nl().ln("\t\t}").ln("\t}").ln("\tbreak;").c('}');
					}
				}
				else if (parser.compactControlFlow) {
					w.s(" if (_syncChoiceMiss()) continue; ");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
					// Java.stg:830-833: <endif>\n\t} eats newline after <error> in compactControlFlow.
					w.ln("}").ln("\tbreak;").c('}');
				}
				else {
					w.nl().ln("\t\tif (_syncChoiceMiss()) continue;").push("\t\t");
					DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
					w.pop().nl().ln("\t}").ln("\tbreak;").c('}');
				}
			}
			return;
		}

		boolean hasPreamble = c.preamble != null && !c.preamble.isEmpty();
		if (c.deferredRule != null) {
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
			if (hasTests) w.ln("_la = _input.LA(1);");
		}
		else if (c.label == null && !hasPreamble && parser.compactSyncLa) {
			if (hasTests) w.s("_la = _syncLa(").i(c.stateNumber).ln(");");
		}
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
			if (hasTests) w.ln("_la = _input.LA(1);");
		}

		if (hasTests) {
			w.s("if (");
			DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(0));
			w.ln(") {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
			w.pop().nl().c('}');
			for (int i = 1, n = c.altTests.size(); i < n; i++) {
				w.c(parser.compactControlFlow ? ' ' : '\n').s("else if (");
				DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(i));
				w.ln(") {").push("\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(i), tokenLabelType);
				w.pop().nl().c('}');
			}
			w.c(parser.compactControlFlow ? ' ' : '\n').ln("else {");
			emitDeferredRetry(w, parser, c.deferredRule, c.stateNumber, ctxPrefix);
			w.push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
			w.pop().nl().c('}');
		}
		else {
			w.s("switch (");
			if (c.defaultArmTest != null) w.s("_la = ");
			if (c.deferredRule == null && c.label == null && !hasPreamble && parser.compactSyncLa) {
				w.s("_syncLa(").i(c.stateNumber).c(')');
			}
			else w.s("_input.LA(1)");
			w.ln(") {");
			emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t", tokenLabelType);
			w.nl().ln("default:");
			if (c.defaultArmTest != null) {
				w.s("\tif (");
				DirectJavaActionEmitter.emitTestSetInline(w, c.defaultArmTest);
				w.ln(") {").push("\t\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.defaultArmAlt, tokenLabelType);
				w.pop().nl().ln("\t}").ln("\telse {").push("\t");
				emitDeferredRetry(w, parser, c.deferredRule, c.stateNumber, ctxPrefix);
				w.push("\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
				w.pop().pop().nl().ln("\t}").c('}');
			}
			else {
				emitDeferredRetry(w, parser, c.deferredRule, c.stateNumber, ctxPrefix);
				w.push("\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
				w.pop().nl().c('}');
			}
		}
	}

	private static void emitLL1SwitchArms(DirectJavaWriter w, Parser parser, List<String[]> altLook,
										  List<CodeBlockForAlt> alts, String armIndent, String tokenLabelType) throws IOException {
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) w.nl();
			emitCases(w, parser, altLook.get(i));
			w.nl().push(armIndent);
			DirectJavaOpEmitter.emitSrcOp(w, parser, alts.get(i), tokenLabelType);
			w.pop();
			if (parser.compactControlFlow && alts.get(i).inlineBreak) w.s(" break;");
			else w.nl().s(armIndent).s("break;");
		}
	}

	private static void emitDeferredRetry(DirectJavaWriter w, Parser parser, RuleFunction dr,
										  int stateNumber, String ctxPrefix) throws IOException {
		if (dr == null) return;
		if (parser.compactControlFlow) {
			w.s("\tif (!_synced) { _synced = true; _localctx = new ").s(ctxPrefix).s(dr.ctxType)
				.s("(_ctx, _parentState); _enterDeferred(_localctx, ").i(dr.startState.stateNumber)
				.s(", RULE_").s(dr.name).s(", ").i(stateNumber).ln("); continue; }");
		}
		else {
			w.ln("\tif (!_synced) {").ln("\t\t_synced = true;")
				.s("\t\t_localctx = new ").s(ctxPrefix).s(dr.ctxType).ln("(_ctx, _parentState);")
				.s("\t\t_enterDeferred(_localctx, ").i(dr.startState.stateNumber)
				.s(", RULE_").s(dr.name).s(", ").i(stateNumber).ln(");").ln("\t\tcontinue;").ln("\t}");
		}
	}

	static void emitLL1OptionalBlock(DirectJavaWriter w, Parser parser, LL1OptionalBlock c, String tokenLabelType)
			throws IOException {
		boolean hasTests = c.altTests != null && !c.altTests.isEmpty();
		if (hasTests) {
			if (parser.compactSyncLa) w.s("_la = _syncLa(").i(c.stateNumber).ln(");");
			else w.s("_sync(").i(c.stateNumber).ln(");").ln("_la = _input.LA(1);");
			w.s("if (");
			DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(0));
			w.ln(") {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
			w.pop().nl().c('}');
			for (int i = 1, n = c.altTests.size(); i < n; i++) {
				w.c(parser.compactControlFlow ? ' ' : '\n').s("else if (");
				DirectJavaActionEmitter.emitTestSetInline(w, c.altTests.get(i));
				w.ln(") {").push("\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(i), tokenLabelType);
				w.pop().nl().c('}');
			}
		}
		else {
			if (!parser.compactSyncLa) w.s("_sync(").i(c.stateNumber).ln(");");
			w.s("switch (").s(parser.compactSyncLa ? ("_syncLa(" + c.stateNumber + ")") : "_input.LA(1)").ln(") {");
			emitLL1SwitchArms(w, parser, c.altLook, c.alts, "\t", tokenLabelType);
			if (!parser.compactControlFlow) w.nl().ln("default:").s("\tbreak;");
			// Java.stg:895-898: <endif>\n} eats the newline after <endif> in both branches.
			w.c('}');
		}
	}

	static void emitLL1OptionalBlockSingleAlt(DirectJavaWriter w, Parser parser,
											  LL1OptionalBlockSingleAlt c, String tokenLabelType) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s("_matchOpt(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ").s(single.name).s(");");
			return;
		}
		String fusedVar = c.getFusedSyncLaVar();
		if (fusedVar != null) w.s(fusedVar).s(" = _syncLa(").i(c.stateNumber).ln(");");
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.preamble != null && !c.preamble.isEmpty()) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
		}
		w.s("if (");
		DirectJavaOpEmitter.emitSrcOp(w, parser, c.expr, tokenLabelType);
		w.ln(") {").push("\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, true);
		w.pop().nl().c('}');
	}

	static void emitLL1StarBlockSingleAlt(DirectJavaWriter w, Parser parser,
										  LL1StarBlockSingleAlt c, String tokenLabelType) throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		if (single != null) {
			w.s("_matchStar(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ")
				.i(c.loopBackStateNumber).s(", ").s(single.name).s(");");
			return;
		}
		if (parser.compactControlFlow && c.compactForLoop) {
			w.s("for (").s(c.getFusedSyncLaVar()).s(" = _syncLa(").i(c.stateNumber).s("); ");
			DirectJavaOpEmitter.emitSrcOp(w, parser, (SrcOp) c.loopExpr, tokenLabelType);
			w.s("; ").s(c.getFusedIterSyncLaVar()).s(" = _syncLa(").i(c.loopBackStateNumber).ln(")) {").push("\t");
			DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, true);
			w.pop().nl().c('}');
			return;
		}
		String fusedVar = c.getFusedSyncLaVar();
		if (fusedVar != null) w.s(fusedVar).s(" = _syncLa(").i(c.stateNumber).ln(");");
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.preamble != null && !c.preamble.isEmpty()) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
		}
		w.s("while (");
		DirectJavaOpEmitter.emitSrcOp(w, parser, (SrcOp) c.loopExpr, tokenLabelType);
		w.ln(") {").push("\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, true);
		w.pop().nl();
		String iterVar = c.getFusedIterSyncLaVar();
		if (iterVar != null) w.c('\t').s(iterVar).s(" = _syncLa(").i(c.loopBackStateNumber).ln(");");
		else {
			w.s("\t_sync(").i(c.loopBackStateNumber).ln(");");
			if (c.iteration != null && !c.iteration.isEmpty()) { w.push("\t"); DirectJavaOpEmitter.emitSrcOps(w, parser, c.iteration, tokenLabelType, false); w.pop().nl(); }
		}
		w.c('}');
	}

	static void emitLL1PlusBlockSingleAlt(DirectJavaWriter w, Parser parser,
										  LL1PlusBlockSingleAlt c, String tokenLabelType) throws IOException {
		w.s("_sync(").i(c.blockStartStateNumber).ln(");");
		if (c.preamble != null && !c.preamble.isEmpty()) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
		w.ln("do {").push("\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, true);
		w.pop().nl();
		String iterVar = c.getFusedIterSyncLaVar();
		if (iterVar != null) w.c('\t').s(iterVar).s(" = _syncLa(").i(c.stateNumber).ln(");");
		else {
			w.s("\t_sync(").i(c.stateNumber).ln(");");
			if (c.iteration != null && !c.iteration.isEmpty()) { w.push("\t"); DirectJavaOpEmitter.emitSrcOps(w, parser, c.iteration, tokenLabelType, false); w.pop().nl(); }
		}
		w.s("} while ( ");
		DirectJavaOpEmitter.emitSrcOp(w, parser, (SrcOp) c.loopExpr, tokenLabelType);
		w.s(" );");
	}

	static void emitAltBlock(DirectJavaWriter w, Parser parser, AltBlock c, String tokenLabelType) throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		boolean hasPreamble = c.preamble != null && !c.preamble.isEmpty();
		if (c.deferredRule != null || c.deferredLeftRecRule != null) {
			boolean isLr = c.deferredLeftRecRule != null;
			RuleFunction dr = isLr ? c.deferredLeftRecRule : c.deferredRule;
			w.s("int _dalt = _localctx == null ? _syncPredictDeferred(").i(c.stateNumber).s(", ").i(c.decision)
				.s(") : _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");");
			if (parser.compactControlFlow) {
				w.s("if (_dalt == 0) { _localctx = new ").s(ctxPrefix).s(dr.ctxType)
					.s(isLr ? "(_parentctx, _parentState); _prevctx = _localctx; _enterRecDeferred(_localctx, " : "(_ctx, _parentState); enterRule(_localctx, ")
					.i(dr.startState.stateNumber).s(", RULE_").s(dr.name)
					.s("); _dalt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).s("); }");
			}
			else {
				w.ln("if (_dalt == 0) {").s("\t_localctx = new ").s(ctxPrefix).s(dr.ctxType)
					.ln(isLr ? "(_parentctx, _parentState);" : "(_ctx, _parentState);");
				if (isLr) w.ln("\t_prevctx = _localctx;");
				w.s(isLr ? "\t_enterRecDeferred(_localctx, " : "\tenterRule(_localctx, ")
					.i(dr.startState.stateNumber).s(", RULE_").s(dr.name).ln(");")
					.s("\t_dalt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");").c('}');
			}
			emitAltDispatch(w, parser, c, "_dalt", tokenLabelType);
		}
		else if (c.compactTwoAlt) {
			w.s("if ((_alt = ");
			emitLl2OrSyncPredict(w, c);
			w.ln(") == 1) {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
			w.pop().nl().c('}');
			emitCompactTwoAltSecondArm(w, parser, "_alt", c.alts.get(c.alts.size() - 1), tokenLabelType);
		}
		else if (c.label == null && !hasPreamble) {
			w.s("switch ( ");
			emitLl2OrSyncPredict(w, c);
			w.ln(" ) {");
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType);
			w.nl().c('}');
		}
		else {
			w.s("_sync(").i(c.stateNumber).ln(");");
			if (c.label != null) { DirectJavaActionEmitter.emitLabelRef(w, c.label, ctxPrefix); w.ln(" = _input.LT(1);"); }
			if (hasPreamble) { DirectJavaOpEmitter.emitSrcOps(w, parser, c.preamble, tokenLabelType, true); w.nl(); }
			w.s("switch ( _adaptivePredict(").i(c.decision).ln(") ) {");
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType);
			w.nl().c('}');
		}
	}

	private static void emitAltDispatch(DirectJavaWriter w, Parser parser, AltBlock c, String varName, String tokenLabelType)
			throws IOException {
		if (c.compactTwoAlt) {
			w.s("if (").s(varName).ln(" == 1) {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
			w.pop().nl().c('}');
			emitCompactTwoAltSecondArm(w, parser, varName, c.alts.get(c.alts.size() - 1), tokenLabelType);
		}
		else {
			w.s("switch ( ").s(varName).ln(" ) {");
			emitNumberedSwitchArms(w, parser, c.alts, true, tokenLabelType);
			w.nl().c('}');
		}
	}

	private static void emitCompactTwoAltSecondArm(DirectJavaWriter w, Parser parser, String varName,
												   CodeBlockForAlt secondAlt, String tokenLabelType) throws IOException {
		if (parser.compactControlFlow) {
			// Java.stg:952, 969, 979: <endif>\n eats the newline before \t<last(alts)>.
			w.s(" else if (").s(varName).s(" == 2) {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, secondAlt, tokenLabelType);
			w.pop().nl().c('}');
		}
		else {
			w.nl().s("else if (").s(varName).ln(" == 2) {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, secondAlt, tokenLabelType);
			w.pop().nl().c('}');
		}
	}

	private static void emitNumberedSwitchArms(DirectJavaWriter w, Parser parser, List<CodeBlockForAlt> alts,
											   boolean greedy, String tokenLabelType) throws IOException {
		for (int i = 0, n = alts.size(); i < n; i++) {
			if (i > 0) w.nl();
			w.s("case ").i(i + 1).s(greedy ? ":" : "+1:").nl().push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, alts.get(i), tokenLabelType);
			w.pop();
			if (parser.compactControlFlow && alts.get(i).inlineBreak) w.s(" break;");
			else w.nl().s("\tbreak;");
		}
	}

	static void emitOptionalBlock(DirectJavaWriter w, Parser parser, OptionalBlock c, String tokenLabelType)
			throws IOException {
		MatchToken single = c.getSingleTokenMatch();
		boolean greedy = isGreedy(c.ast);
		if (single != null) {
			w.s("_matchOptPredict(").i(c.stateNumber).s(", ").i(single.stateNumber).s(", ")
				.i(c.decision).s(", ").s(greedy ? "1" : "2").s(", ").s(single.name).s(");");
		}
		else if (c.alts.size() <= 1) {
			w.s("if ( ");
			emitLl2OrSyncPredict(w, c);
			w.s("==").s(greedy ? "1" : "2").ln(" ) {").push("\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(0), tokenLabelType);
			w.pop().nl().c('}');
		}
		else {
			w.s("switch ( ");
			emitLl2OrSyncPredict(w, c);
			w.ln(" ) {");
			emitNumberedSwitchArms(w, parser, c.alts, greedy, tokenLabelType);
			w.nl().c('}');
		}
	}

	private static void emitLl2OrSyncPredict(DirectJavaWriter w, AltBlock c) throws IOException {
		if (c.directLl2 != null) {
			w.s(c.directLl2.helperName).s("()");
		}
		else {
			w.s("_syncPredict(").i(c.stateNumber).s(", ").i(c.decision).c(')');
		}
	}

	static void emitStarBlock(DirectJavaWriter w, Parser parser, StarBlock c, String tokenLabelType) throws IOException {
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
				DirectJavaOpEmitter.emitSrcOps(w, parser, c.iteration, tokenLabelType, false);
				w.pop().nl();
			}
			// Java.stg:1012: <endif>switch (...) sits at indent 0 relative to StarBlock.
			w.s("switch (_alt > 0 ? _alt : _syncPredict(").i(c.directPrecSwitch.innerStateNumber)
				.s(", ").i(c.directPrecSwitch.innerDecision).ln(")) {").push("\t");
			for (int i = 0, n = c.alts.size(); i < n; i++) {
				if (i > 0) w.nl();
				w.s("case ").i(i + 1).ln(":").push("\t\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(i), tokenLabelType);
				w.pop().nl().s("\t\tbreak;");
			}
			w.pop().nl().ln("\t}").c('}');
			return;
		}
		w.s("_alt = _syncPredict(").i(c.stateNumber).s(", ").i(c.decision).ln(");")
			.s("while (_alt==").i(c.continueAlt).ln(") {");
		if (c.iteration != null && !c.iteration.isEmpty()) {
			w.push("\t");
			DirectJavaOpEmitter.emitSrcOps(w, parser, c.iteration, tokenLabelType, false);
			w.pop().nl();
		}
		// Java.stg:1020: <endif><alts> sits at indent 0 relative to StarBlock.
		DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, false);
		w.nl().s("\t_alt = _syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");").c('}');
	}

	static void emitPlusBlock(DirectJavaWriter w, Parser parser, PlusBlock c, String tokenLabelType) throws IOException {
		boolean greedy = isGreedy(c.ast);
		w.s("_sync(").i(c.blockStartStateNumber).ln(");");
		if (c.alts.size() > 1) w.s("_alt = ").i(c.continueAlt).ln(";");
		w.ln("do {");
		if (c.alts.size() > 1) {
			w.ln("\tswitch (_alt) {").push("\t");
			for (int i = 0, n = c.alts.size(); i < n; i++) {
				if (i > 0) w.nl();
				w.s("case ").i(i + 1).s(greedy ? ":" : "+1:").nl().push("\t");
				DirectJavaOpEmitter.emitSrcOp(w, parser, c.alts.get(i), tokenLabelType);
				w.pop().nl().s("\tbreak;");
			}
			w.pop().nl().ln("\tdefault:").push("\t\t");
			DirectJavaOpEmitter.emitSrcOp(w, parser, c.error, tokenLabelType);
			w.pop().nl().ln("\t}");
		}
		else {
			w.push("\t");
			DirectJavaOpEmitter.emitSrcOps(w, parser, c.alts, tokenLabelType, false);
			w.pop().nl();
		}
		w.s("\t_alt = _syncPredict(").i(c.loopBackStateNumber).s(", ").i(c.decision).ln(");")
			.s("} while (_alt==").i(c.continueAlt).s(");");
	}

	private static void emitCases(DirectJavaWriter w, Parser parser, String[] ttypes) throws IOException {
		for (int i = 0; i < ttypes.length; i++) {
			if (i > 0) {
				if (parser.compactControlFlow) w.c(' ').wrapNl();
				else w.nl();
			}
			w.s("case ").s(ttypes[i]).c(':');
		}
	}

	private static boolean isGreedy(GrammarAST ast) {
		return !(ast instanceof QuantifierAST) || ((QuantifierAST) ast).isGreedy();
	}
}
