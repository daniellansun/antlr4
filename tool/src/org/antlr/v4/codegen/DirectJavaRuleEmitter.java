/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.LeftFactoredRuleFunction;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.LeftUnfactoredRuleFunction;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.Decl;

import java.io.IOException;
import java.util.Collection;

/**
 * Single-author Java emitter for rule functions ({@link RuleFunction},
 * {@link LeftRecursiveRuleFunction}, {@link LeftFactoredRuleFunction},
 * {@link LeftUnfactoredRuleFunction}) shared by both the ST4-free direct path
 * and the ST4 {@code Java.stg} bridge.
 */
final class DirectJavaRuleEmitter {
	private DirectJavaRuleEmitter() {
	}

	/**
	 * Writes the context classes of {@code rf}, skipping left-factoring variants.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param contextSuperClass context superclass chunk, or {@code null}
	 * @param rf rule function
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitRuleFunctionContexts(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
										 RuleFunction rf, String tokenLabelType) throws IOException
	{
		if (rf instanceof LeftFactoredRuleFunction || rf instanceof LeftUnfactoredRuleFunction) {
			return;
		}
		if (rf.ruleCtx != null) {
			DirectJavaStructEmitter.emitStructDecl(w, parser, contextSuperClass, rf.ruleCtx, tokenLabelType);
			w.nl();
		}
		if (rf.altLabelCtxs != null && !rf.altLabelCtxs.isEmpty()) {
			emitAltLabelContexts(w, parser, rf, tokenLabelType);
		}
	}

	/**
	 * Writes one rule method, and its contexts when {@code includeContexts} is set.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param contextSuperClass context superclass chunk, or {@code null}
	 * @param rf rule function
	 * @param tokenLabelType token type name
	 * @param includeContexts {@code true} to write context classes with the method
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitRuleFunction(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
								 RuleFunction rf, String tokenLabelType, boolean includeContexts) throws IOException
	{
		if (rf instanceof LeftRecursiveRuleFunction) {
			emitLeftRecursiveRule(w, parser, contextSuperClass, (LeftRecursiveRuleFunction) rf,
				tokenLabelType, includeContexts);
		}
		else if (rf instanceof LeftFactoredRuleFunction) {
			emitLeftFactoredOrUnfactoredRuleBody(w, parser, rf, tokenLabelType, null, true);
		}
		else if (rf instanceof LeftUnfactoredRuleFunction) {
			emitLeftFactoredOrUnfactoredRuleBody(w, parser, rf, tokenLabelType, null, false);
		}
		else {
			emitNormalRule(w, parser, contextSuperClass, rf, tokenLabelType, includeContexts);
		}
	}

	private static void emitNormalRule(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
									   RuleFunction rf, String tokenLabelType, boolean includeContexts)
			throws IOException
	{
		if (!isCompactControlFlow(parser)) w.nl();
		if (includeContexts) {
			if (rf.ruleCtx != null) {
				DirectJavaStructEmitter.emitStructDecl(w, parser, contextSuperClass, rf.ruleCtx, tokenLabelType);
				w.nl();
			}
			if (rf.altLabelCtxs != null && !rf.altLabelCtxs.isEmpty()) {
				emitAltLabelContexts(w, parser, rf, tokenLabelType);
			}
		}
		if (!isCompactControlFlow(parser)) w.nl();
		emitNormalRuleBody(w, parser, rf, tokenLabelType, null);
	}

	/**
	 * Writes the body of an ordinary parser rule.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param rf rule function
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitNormalRuleBody(DirectJavaWriter w, Parser parser, RuleFunction rf,
								   String tokenLabelType, JavaChildEmitter children) throws IOException
	{
		String ctxPrefix = ctxPrefix(parser);
		emitRuleHeader(w, parser, rf, tokenLabelType, children, ",");

		RuleFunction.EntryKind entryKind = rf.resolveEntryKind();
		if (entryKind == RuleFunction.EntryKind.DEFERRED_LL1_BLOCK) {
			emitDeferredLL1Body(w, parser, rf, tokenLabelType, children, ctxPrefix);
		}
		else if (entryKind == RuleFunction.EntryKind.DEFERRED_ALT_BLOCK) {
			emitDeferredAltBody(w, parser, rf, tokenLabelType, children, ctxPrefix);
		}
		else {
			emitStandardRulePreamble(w, entryKind, rf, ctxPrefix);
			emitInitAndLocals(w, parser, rf, tokenLabelType, children, ctxPrefix);
			w.ln("\ttry {");
			if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
			w.s("\t\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "code", rf.code, false, children);
			w.nl();
			emitPostambleAndAfter(w, parser, rf, tokenLabelType, children, ctxPrefix);
			emitRuleTailStandard(w, parser, rf, children, ctxPrefix);
		}
		w.nl();
		emitOutlinedHelpers(w, parser, rf, tokenLabelType, true, children);
	}

	private static void emitDeferredLL1Body(DirectJavaWriter w, Parser parser, RuleFunction rf,
											String tokenLabelType, JavaChildEmitter children, String ctxPrefix)
			throws IOException
	{
		String initExpr = rf.directAltHasListener
			? ("_parseListeners != null ? new " + ctxPrefix + rf.ctxType + "(_ctx, _parentState) : null")
			: "null";
		if (isCompactControlFlow(parser)) {
			w.s("\tint _parentState = getState(); ").s(ctxPrefix).s(rf.ctxType).s(" _localctx = ")
				.s(initExpr).ln("; boolean _synced = false;");
			if (rf.directAltHasListener) {
				w.s("\tif (_localctx != null) { _enterDeferred(_localctx, ").i(rf.startState.stateNumber)
					.s(", RULE_").s(rf.name).s(", ").i(rf.deferredLL1Block.stateNumber).ln("); _synced = true; }");
			}
		}
		else {
			w.ln("\tint _parentState = getState();");
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = ").s(initExpr).ln(";");
			w.ln("\tboolean _synced = false;");
			if (rf.directAltHasListener) {
				w.ln("\tif (_localctx != null) {").s("\t\t_enterDeferred(_localctx, ").i(rf.startState.stateNumber)
					.s(", RULE_").s(rf.name).s(", ").i(rf.deferredLL1Block.stateNumber).ln(");")
					.ln("\t\t_synced = true;").ln("\t}");
			}
		}
		emitLocalsDeferred(w, parser, rf, tokenLabelType, children);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.ln("\t\tfor (;;) {").push("\t\t\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "code", rf.code, false, children);
		w.pop().nl().ln("\t\t\tbreak;").ln("\t\t}");
		emitPostambleAndAfter(w, parser, rf, tokenLabelType, children, ctxPrefix);
		emitRuleTailDeferred(w, parser, rf, children, ctxPrefix);
	}

	private static void emitDeferredAltBody(DirectJavaWriter w, Parser parser, RuleFunction rf,
											String tokenLabelType, JavaChildEmitter children, String ctxPrefix)
			throws IOException
	{
		String init = "_parseListeners != null ? new " + ctxPrefix + rf.ctxType + "(_ctx, _parentState) : null;";
		if (isCompactControlFlow(parser)) {
			w.s("\tint _parentState = getState(); ").s(ctxPrefix).s(rf.ctxType).s(" _localctx = ").ln(init);
		}
		else {
			w.ln("\tint _parentState = getState();");
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = ").ln(init);
		}
		w.s("\tif (_localctx != null) enterRule(_localctx, ").i(rf.startState.stateNumber)
			.s(", RULE_").s(rf.name).ln(");");
		emitLocalsDeferred(w, parser, rf, tokenLabelType, children);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "code", rf.code, false, children);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType, children, ctxPrefix);
		emitRuleTailDeferred(w, parser, rf, children, ctxPrefix);
	}

	private static void emitStandardRulePreamble(DirectJavaWriter w, RuleFunction.EntryKind entryKind,
												 RuleFunction rf, String ctxPrefix) throws IOException {
		if (entryKind == RuleFunction.EntryKind.DIRECT_ALT_LABEL) {
			String capAlt = DirectJavaWriter.capitalize(rf.directAltLabel);
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = ");
			if (rf.directAltHasListener) {
				w.s("_parseListeners == null ? new ").s(ctxPrefix).s(capAlt)
					.s("Context(_ctx, getState()) : new ").s(ctxPrefix).s(rf.ctxType).ln("(_ctx, getState());");
			}
			else {
				w.s("new ").s(ctxPrefix).s(capAlt).ln("Context(_ctx, getState());");
			}
			w.s("\tenterRule(_localctx, ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
		}
		else if (entryKind == RuleFunction.EntryKind.COMPACT_SINGLE_ALT_ENTRY) {
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = _enter1(new ").s(ctxPrefix).s(rf.ctxType)
				.s("(_ctx, getState()");
			emitRuleArgNames(w, rf.args);
			w.s("), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
		}
		else if (entryKind == RuleFunction.EntryKind.COMPACT_RULE_ENTRY) {
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = _enter(new ").s(ctxPrefix).s(rf.ctxType)
				.s("(_ctx, getState()");
			emitRuleArgNames(w, rf.args);
			w.s("), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
		}
		else {
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = new ").s(ctxPrefix).s(rf.ctxType)
				.s("(_ctx, getState()");
			emitRuleArgNames(w, rf.args);
			w.ln(");").s("\tenterRule(_localctx, ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
		}
	}

	/**
	 * Writes a private left-factored or unfactored rule variant.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param rf variant rule function
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 * @param factored {@code true} for the factored variant
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLeftFactoredOrUnfactoredRuleBody(DirectJavaWriter w, Parser parser, RuleFunction rf,
													 String tokenLabelType, JavaChildEmitter children,
													 boolean factored) throws IOException
	{
		String ctxPrefix = ctxPrefix(parser);
		emitModifiers(w, rf.modifiers, "private final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		DirectJavaStructEmitter.emitDeclList(w, "args", rf.args, ",", parser, tokenLabelType, children);
		w.ln(") throws RecognitionException {");
		w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = new ").s(ctxPrefix).s(rf.ctxType)
			.s("(_ctx, getState()");
		emitRuleArgNames(w, rf.args);
		w.ln(");").s(factored ? "\tenterLeftFactoredRule(_localctx, " : "\tenterRule(_localctx, ")
			.i(rf.startState.stateNumber).s(", RULE_").s(rf.variantOf).ln(");");
		emitInitAndLocals(w, parser, rf, tokenLabelType, children, ctxPrefix);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "code", rf.code, false, children);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType, children, ctxPrefix);
		emitRuleTailStandard(w, parser, rf, children, ctxPrefix);
		emitOutlinedHelpers(w, parser, rf, tokenLabelType, false, children);
	}

	private static void emitLeftRecursiveRule(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
											  LeftRecursiveRuleFunction rf, String tokenLabelType,
											  boolean includeContexts) throws IOException
	{
		if (!isCompactControlFlow(parser)) w.nl();
		if (includeContexts) {
			if (rf.ruleCtx != null) {
				DirectJavaStructEmitter.emitStructDecl(w, parser, contextSuperClass, rf.ruleCtx, tokenLabelType);
			}
			w.nl();
			if (rf.altLabelCtxs != null && !rf.altLabelCtxs.isEmpty()) {
				emitAltLabelContexts(w, parser, rf, tokenLabelType);
			}
		}
		else {
			w.nl();
		}
		if (!isCompactControlFlow(parser)) w.nl();
		emitLeftRecursiveRuleBody(w, parser, rf, tokenLabelType, null);
	}

	/**
	 * Writes a left-recursive rule method.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param rf left-recursive rule function
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLeftRecursiveRuleBody(DirectJavaWriter w, Parser parser, LeftRecursiveRuleFunction rf,
										  String tokenLabelType, JavaChildEmitter children) throws IOException
	{
		String ctxPrefix = ctxPrefix(parser);
		boolean compactCtrl = isCompactControlFlow(parser);
		w.s("@RuleVersion(");
		emitVersionAction(w, rf, ctxPrefix, children);
		w.c(')').c(compactCtrl ? ' ' : '\n');
		emitModifiers(w, rf.modifiers, "public final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		DirectJavaStructEmitter.emitDeclList(w, "args", rf.args, ", ", parser, tokenLabelType, children);
		w.s(") throws RecognitionException {");
		if (compactCtrl) {
			w.s(" return ").s(rf.name).s("(0");
			emitRuleArgNames(w, rf.args);
			w.s("); }");
		}
		else {
			w.nl().s("\treturn ").s(rf.name).s("(0");
			emitRuleArgNames(w, rf.args);
			w.ln(");").ln("}");
		}

		w.s("private ").s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).s("(int _p");
		DirectJavaStructEmitter.emitLeadingSepDeclList(w, "args", rf.args, ", ", parser, tokenLabelType, children);
		w.ln(") throws RecognitionException {");

		if (compactCtrl) {
			w.s("\tParserRuleContext _parentctx = _ctx; int _parentState = getState(); int _startState = ")
				.i(rf.startState.stateNumber).ln(";");
			if (rf.deferredLeftRec) {
				w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = _parseListeners != null ? new ")
					.s(ctxPrefix).s(rf.ctxType).s("(_ctx, _parentState) : null; ").s(ctxPrefix).s(rf.ctxType)
					.ln(" _prevctx = _localctx;");
				w.s("\tif (_localctx != null) enterRecursionRule(_localctx, ").i(rf.startState.stateNumber)
					.s(", RULE_").s(rf.name).ln(", _p); else _precedenceStack.push(_p);");
			}
			else {
				w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = new ").s(ctxPrefix).s(rf.ctxType)
					.s("(_ctx, _parentState");
				emitRuleArgNames(w, rf.args);
				w.s(");");
				if (!rf.omitPrevCtx) w.c(' ').s(ctxPrefix).s(rf.ctxType).s(" _prevctx = _localctx;");
				w.nl().s("\tenterRecursionRule(_localctx, ").i(rf.startState.stateNumber)
					.s(", RULE_").s(rf.name).ln(", _p);");
			}
		}
		else {
			w.ln("\tParserRuleContext _parentctx = _ctx;").ln("\tint _parentState = getState();");
			if (rf.deferredLeftRec) {
				w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = _parseListeners != null ? new ")
					.s(ctxPrefix).s(rf.ctxType).ln("(_ctx, _parentState) : null;");
				w.indentExpr("\t", ctxPrefix).s(rf.ctxType).ln(" _prevctx = _localctx;");
				w.s("\tint _startState = ").i(rf.startState.stateNumber).ln(";");
				w.ln("\tif (_localctx != null) {").s("\t\tenterRecursionRule(_localctx, ").i(rf.startState.stateNumber)
					.s(", RULE_").s(rf.name).ln(", _p);").ln("\t} else {").ln("\t\t_precedenceStack.push(_p);").ln("\t}");
			}
			else {
				w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = new ").s(ctxPrefix).s(rf.ctxType)
					.s("(_ctx, _parentState");
				emitRuleArgNames(w, rf.args);
				w.ln(");");
				if (!rf.omitPrevCtx) w.c('\t').s(ctxPrefix).s(rf.ctxType).ln(" _prevctx = _localctx;");
				w.s("\tint _startState = ").i(rf.startState.stateNumber).ln(";");
				w.s("\tenterRecursionRule(_localctx, ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(", _p);");
			}
		}

		emitInitAndLocals(w, parser, rf, tokenLabelType, children, ctxPrefix);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "code", rf.code, false, children);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType, children, ctxPrefix);
		emitLeftRecTail(w, parser, rf, children, ctxPrefix);
		if (rf.directPrecSwitch != null) {
			emitDirectPrecSwitchHelper(w, rf.directPrecSwitch);
		}
		emitOutlinedHelpers(w, parser, rf, tokenLabelType, false, children);
	}

	private static void emitLeftRecTail(DirectJavaWriter w, Parser parser, LeftRecursiveRuleFunction rf,
										JavaChildEmitter children, String ctxPrefix) throws IOException {
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		boolean compactCtrl = isCompactControlFlow(parser);
		boolean fusedDeferred = isFusedDeferredAltEntry(parser);
		if (compactCtrl && !hasExcs && !hasFinally) {
			w.s("\t} catch (RecognitionException re) { ");
			if (rf.deferredLeftRec) {
				if (fusedDeferred) {
					w.s("if (_localctx == null) _localctx = _enterRecDeferredError(new ").s(ctxPrefix).s(rf.ctxType)
						.s("(_parentctx, _parentState), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).s("); ");
				}
				else {
					w.s("if (_localctx == null) { int _errState = getState(); _localctx = new ").s(ctxPrefix).s(rf.ctxType)
						.s("(_parentctx, _parentState); _enterRecDeferred(_localctx, ").i(rf.startState.stateNumber)
						.s(", RULE_").s(rf.name).s("); setState(_errState); } ");
				}
			}
			w.s("_recover(_localctx, re); } finally { ");
			w.s(rf.deferredLeftRec ? "if (_localctx != null) unrollRecursionContexts(_parentctx); else _unrollDeferredRec(_parentctx);" : "unrollRecursionContexts(_parentctx);");
			w.s(" } return _localctx; }");
			return;
		}
		w.ln("\t}");
		if (hasExcs) {
			w.push("\t");
			DirectJavaActionEmitter.emitExceptions(w, rf.exceptions, ctxPrefix, children);
			w.pop().nl();
		}
		else {
			w.ln("\tcatch (RecognitionException re) {");
			if (rf.deferredLeftRec) {
				if (fusedDeferred) {
					w.s("\t\tif (_localctx == null) _localctx = _enterRecDeferredError(new ").s(ctxPrefix).s(rf.ctxType)
						.s("(_parentctx, _parentState), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
				}
				else {
					w.ln("\t\tif (_localctx == null) {").ln("\t\t\tint _errState = getState();")
						.s("\t\t\t_localctx = new ").s(ctxPrefix).s(rf.ctxType).ln("(_parentctx, _parentState);")
						.s("\t\t\t_enterRecDeferred(_localctx, ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");")
						.ln("\t\t\tsetState(_errState);").ln("\t\t}");
				}
			}
			w.ln("\t\t_recover(_localctx, re);").ln("\t}");
		}
		w.ln("\tfinally {");
		if (hasFinally) {
			w.push("\t\t");
			DirectJavaActionEmitter.emitFinallyAction(w, rf.finallyAction, ctxPrefix, children);
			w.pop().nl();
		}
		w.ln(rf.deferredLeftRec ? "\t\tif (_localctx != null) unrollRecursionContexts(_parentctx); else _unrollDeferredRec(_parentctx);" : "\t\tunrollRecursionContexts(_parentctx);");
		w.ln("\t}").ln("\treturn _localctx;").c('}');
	}

	private static void emitDirectPrecSwitchHelper(DirectJavaWriter w, StarBlock.DirectPrecSwitch dps) throws IOException {
		w.nl().s("private int _precSwitch").i(dps.outerDecision).ln("(int _p, int _pstate) {")
			.ln("\tif (_canDirectPrecSwitch()) {").ln("\t\tswitch (_syncLa(_pstate)) {").push("\t\t");
		for (int i = 0, n = dps.cases.size(); i < n; i++) {
			if (i > 0) w.nl();
			StarBlock.PrecCase c = dps.cases.get(i);
			for (int j = 0, m = c.tokenNames.size(); j < m; j++) {
				if (j > 0) w.c(' ');
				w.s("case ").s(c.tokenNames.get(j)).c(':');
			}
			w.s(" return _p <= ").i(c.prec).s(" ? ").i(c.altNum).s(" : 0;");
		}
		w.pop().nl().ln("\t\tdefault: return 0;").ln("\t\t}").ln("\t}")
			.s("\treturn _syncPredict(_pstate, ").i(dps.outerDecision).s(") == ").i(dps.continueAlt).ln(" ? -1 : 0;").c('}');
	}

	private static void emitRuleHeader(DirectJavaWriter w, Parser parser, RuleFunction rf,
									   String tokenLabelType, JavaChildEmitter children, String argSep)
			throws IOException {
		String ctxPrefix = ctxPrefix(parser);
		w.s("@RuleVersion(");
		emitVersionAction(w, rf, ctxPrefix, children);
		w.c(')').c(isCompactControlFlow(parser) ? ' ' : '\n');
		emitModifiers(w, rf.modifiers, "public final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		DirectJavaStructEmitter.emitDeclList(w, "args", rf.args, argSep, parser, tokenLabelType, children);
		w.ln(") throws RecognitionException {");
	}

	private static void emitAltLabelContexts(DirectJavaWriter w, Parser parser, RuleFunction rf,
											 String tokenLabelType) throws IOException {
		boolean first = true;
		for (AltLabelStructDecl altCtx : rf.altLabelCtxs.values()) {
			if (!first) w.nl();
			first = false;
			DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altCtx, tokenLabelType);
		}
		w.nl();
	}

	/**
	 * Writes rule modifiers, or {@code fallback} when the rule declares none.
	 *
	 * @param w destination writer
	 * @param mods modifiers from the grammar, or {@code null}
	 * @param fallback modifiers used when {@code mods} is empty
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitModifiers(DirectJavaWriter w, Collection<String> mods, String fallback) throws IOException {
		if (mods != null && !mods.isEmpty()) {
			for (String m : mods) w.s(m).c(' ');
		}
		else {
			w.s(fallback);
		}
	}

	private static void emitVersionAction(DirectJavaWriter w, RuleFunction rf, String ctxPrefix,
										  JavaChildEmitter children) throws IOException {
		Action ver = rf.namedActions != null ? rf.namedActions.get("version") : null;
		if (ver != null) DirectJavaActionEmitter.emitNamedAction(w, rf.namedActions, "version", ctxPrefix, children);
		else w.c('0');
	}

	private static void emitRuleArgNames(DirectJavaWriter w, Collection<? extends Decl> args) throws IOException {
		if (args == null || args.isEmpty()) return;
		for (Decl a : args) w.s(", ").s(a.name);
	}

	private static void emitInitAndLocals(DirectJavaWriter w, Parser parser, RuleFunction rf,
										  String tokenLabelType, JavaChildEmitter children, String ctxPrefix)
			throws IOException {
		Action init = rf.namedActions != null ? rf.namedActions.get("init") : null;
		if (init != null) {
			w.c('\t');
			DirectJavaActionEmitter.emitNamedAction(w, rf.namedActions, "init", ctxPrefix, children);
			w.nl();
		}
		if (rf.locals != null && !rf.locals.isEmpty()) {
			w.c('\t');
			DirectJavaStructEmitter.emitDeclList(w, "locals", rf.locals, "\n", parser, tokenLabelType, children);
			w.nl();
		}
	}

	private static void emitLocalsDeferred(DirectJavaWriter w, Parser parser, RuleFunction rf,
										   String tokenLabelType, JavaChildEmitter children) throws IOException {
		if (rf.locals == null || rf.locals.isEmpty()) return;
		w.push("\t");
		DirectJavaStructEmitter.emitDeclList(w, "locals", rf.locals, "\n", parser, tokenLabelType, children);
		w.pop().nl();
	}

	private static void emitPostambleAndAfter(DirectJavaWriter w, Parser parser, RuleFunction rf,
											  String tokenLabelType, JavaChildEmitter children, String ctxPrefix)
			throws IOException {
		if (rf.postamble != null && !rf.postamble.isEmpty()) {
			w.s("\t\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "postamble", rf.postamble, true, children);
			w.nl();
		}
		Action after = rf.namedActions != null ? rf.namedActions.get("after") : null;
		if (after != null) {
			w.s("\t\t");
			DirectJavaActionEmitter.emitNamedAction(w, rf.namedActions, "after", ctxPrefix, children);
			w.nl();
		}
	}

	private static void emitRuleTailStandard(DirectJavaWriter w, Parser parser, RuleFunction rf,
											 JavaChildEmitter children, String ctxPrefix) throws IOException {
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		if (isCompactControlFlow(parser) && !hasExcs && !hasFinally) {
			w.s("\t} catch (RecognitionException re) { _recover(_localctx, re); } finally { exitRule(); } return _localctx; }");
			return;
		}
		w.s("\t}");
		if (hasExcs) {
			DirectJavaActionEmitter.emitExceptions(w, rf.exceptions, ctxPrefix, children);
		}
		else if (isCompactAltBlocks(parser)) {
			w.s("catch (RecognitionException re) { _recover(_localctx, re); }");
		}
		else {
			w.s("catch (RecognitionException re) {\t_recover(_localctx, re);}");
		}
		emitRuleFinally(w, parser, rf.finallyAction, false, ctxPrefix, children);
		w.s("return _localctx;}");
	}

	private static void emitRuleTailDeferred(DirectJavaWriter w, Parser parser, RuleFunction rf,
											 JavaChildEmitter children, String ctxPrefix) throws IOException {
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		boolean fusedDeferred = isFusedDeferredAltEntry(parser);
		if (isCompactControlFlow(parser) && !hasExcs && !hasFinally && fusedDeferred) {
			w.s("\t} catch (RecognitionException re) { if (_localctx == null) _localctx = _enterDeferredError(new ")
				.s(ctxPrefix).s(rf.ctxType).s("(_ctx, _parentState), ").i(rf.startState.stateNumber)
				.s(", RULE_").s(rf.name).s("); _recover(_localctx, re); } finally { if (_localctx != null) exitRule(); } return _localctx; }");
			return;
		}
		w.s("\t}");
		if (hasExcs) {
			DirectJavaActionEmitter.emitExceptions(w, rf.exceptions, ctxPrefix, children);
		}
		else {
			w.s("catch (RecognitionException re) {");
			if (fusedDeferred) {
				w.s("\tif (_localctx == null) _localctx = _enterDeferredError(new ").s(ctxPrefix).s(rf.ctxType)
					.s("(_ctx, _parentState), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).s(");");
			}
			else {
				w.s("\tif (_localctx == null) {\t\tint _errState = getState();\t\t_localctx = new ")
					.s(ctxPrefix).s(rf.ctxType).s("(_ctx, _parentState);\t\tenterRule(_localctx, ")
					.i(rf.startState.stateNumber).s(", RULE_").s(rf.name).s(");\t\tsetState(_errState);\t}");
			}
			w.s("\t_recover(_localctx, re);}");
		}
		emitRuleFinally(w, parser, rf.finallyAction, true, ctxPrefix, children);
		w.s("return _localctx;}");
	}

	private static void emitRuleFinally(DirectJavaWriter w, Parser parser, Action finallyAction,
										boolean guardNull, String ctxPrefix, JavaChildEmitter children)
			throws IOException {
		if (finallyAction == null && isCompactAltBlocks(parser)) {
			w.s(guardNull ? "finally { if (_localctx != null) exitRule(); }" : "finally { exitRule(); }");
		}
		else {
			w.s("finally {");
			if (finallyAction != null) {
				DirectJavaActionEmitter.emitFinallyAction(w, finallyAction, ctxPrefix, children);
			}
			if (guardNull) w.s("\tif (_localctx != null) {\t\texitRule();\t}");
			else w.s("\texitRule();");
			w.c('}');
		}
	}

	private static void emitOutlinedHelpers(DirectJavaWriter w, Parser parser, RuleFunction rf,
											String tokenLabelType, boolean trailingNewline,
											JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitOutlinedHelpers(w, rf, trailingNewline);
			return;
		}
		DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, tokenLabelType, trailingNewline);
	}

	/**
	 * Returns the context-type qualifier for {@code parser}.
	 *
	 * @param parser parser being generated, or {@code null}
	 * @return context prefix, or an empty string
	 */
	static String ctxPrefix(Parser parser) {
		return parser != null ? parser.ctxPrefix : "";
	}

	/**
	 * Returns whether {@code parser} uses compact control flow.
	 *
	 * @param parser parser being generated, or {@code null}
	 * @return {@code true} when compact control flow is enabled
	 */
	static boolean isCompactControlFlow(Parser parser) {
		return parser != null && parser.compactControlFlow;
	}

	private static boolean isCompactAltBlocks(Parser parser) {
		return parser != null && parser.compactAltBlocks;
	}

	private static boolean isFusedDeferredAltEntry(Parser parser) {
		return parser != null && parser.fusedDeferredAltEntry;
	}
}
