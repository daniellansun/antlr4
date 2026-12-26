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
import java.util.Map;

/**
 * Direct Java emitter for rule functions ({@link RuleFunction},
 * {@link LeftRecursiveRuleFunction}, {@link LeftFactoredRuleFunction},
 * {@link LeftUnfactoredRuleFunction}) without ST4.
 */
final class DirectJavaRuleEmitter {
	private DirectJavaRuleEmitter() {
	}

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
			boolean first = true;
			for (AltLabelStructDecl altCtx : rf.altLabelCtxs.values()) {
				if (!first) w.nl();
				first = false;
				DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altCtx, tokenLabelType);
			}
			w.nl();
		}
	}

	static void emitRuleFunction(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
								 RuleFunction rf, String tokenLabelType, boolean includeContexts) throws IOException
	{
		if (rf instanceof LeftRecursiveRuleFunction) {
			emitLeftRecursiveRule(w, parser, contextSuperClass, (LeftRecursiveRuleFunction) rf, tokenLabelType, includeContexts);
		}
		else if (rf instanceof LeftFactoredRuleFunction) {
			emitLeftFactoredOrUnfactoredRule(w, parser, rf, tokenLabelType, true);
		}
		else if (rf instanceof LeftUnfactoredRuleFunction) {
			emitLeftFactoredOrUnfactoredRule(w, parser, rf, tokenLabelType, false);
		}
		else {
			emitNormalRule(w, parser, contextSuperClass, rf, tokenLabelType, includeContexts);
		}
	}

	private static void emitNormalRule(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
									   RuleFunction rf, String tokenLabelType, boolean includeContexts) throws IOException
	{
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		if (!parser.compactControlFlow) w.nl();
		if (includeContexts) {
			if (rf.ruleCtx != null) {
				DirectJavaStructEmitter.emitStructDecl(w, parser, contextSuperClass, rf.ruleCtx, tokenLabelType);
				w.nl();
			}
			if (rf.altLabelCtxs != null && !rf.altLabelCtxs.isEmpty()) {
				boolean first = true;
				for (AltLabelStructDecl altCtx : rf.altLabelCtxs.values()) {
					if (!first) w.nl();
					first = false;
					DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altCtx, tokenLabelType);
				}
				w.nl();
			}
		}
		if (!parser.compactControlFlow) w.nl();
		emitRuleHeader(w, parser, rf, tokenLabelType, ",");

		if (rf.deferredLL1Block != null) {
			emitDeferredLL1Body(w, parser, rf, tokenLabelType, ctxPrefix);
		}
		else if (rf.deferredAltBlock != null) {
			emitDeferredAltBody(w, parser, rf, tokenLabelType, ctxPrefix);
		}
		else {
			emitStandardRulePreamble(w, parser, rf, ctxPrefix);
			emitInitAndLocals(w, parser, rf, tokenLabelType);
			w.ln("\ttry {");
			if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
			// Java.stg:606: <endif>\t\t<code> -> literal "\t\t" on first line only (NOT pushIndent).
			w.s("\t\t");
			DirectJavaOpEmitter.emitSrcOps(w, parser, rf.code, tokenLabelType, false);
			w.nl();
			emitPostambleAndAfter(w, parser, rf, tokenLabelType);
			emitRuleTailStandard(w, parser, rf);
		}
		w.nl();
		DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, tokenLabelType, true);
	}

	private static void emitDeferredLL1Body(DirectJavaWriter w, Parser parser, RuleFunction rf,
											String tokenLabelType, String ctxPrefix) throws IOException
	{
		String initExpr = rf.directAltHasListener
			? ("_parseListeners != null ? new " + ctxPrefix + rf.ctxType + "(_ctx, _parentState) : null")
			: "null";
		if (parser.compactControlFlow) {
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
		emitLocalsDeferred(w, rf.locals, parser, tokenLabelType);
		w.ln("try {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.ln("\t\tfor (;;) {").push("\t\t\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, rf.code, tokenLabelType, false);
		w.pop().nl().ln("\t\t\tbreak;").ln("\t\t}");
		emitPostambleAndAfter(w, parser, rf, tokenLabelType);
		emitRuleTailDeferred(w, parser, rf);
	}

	private static void emitDeferredAltBody(DirectJavaWriter w, Parser parser, RuleFunction rf,
											String tokenLabelType, String ctxPrefix) throws IOException
	{
		String init = "_parseListeners != null ? new " + ctxPrefix + rf.ctxType + "(_ctx, _parentState) : null;";
		if (parser.compactControlFlow) {
			w.s("\tint _parentState = getState(); ").s(ctxPrefix).s(rf.ctxType).s(" _localctx = ").ln(init);
		}
		else {
			w.ln("\tint _parentState = getState();");
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = ").ln(init);
		}
		w.s("\tif (_localctx != null) enterRule(_localctx, ").i(rf.startState.stateNumber)
			.s(", RULE_").s(rf.name).ln(");");
		emitLocalsDeferred(w, rf.locals, parser, tokenLabelType);
		w.ln("try {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, rf.code, tokenLabelType, false);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType);
		emitRuleTailDeferred(w, parser, rf);
	}

	private static void emitStandardRulePreamble(DirectJavaWriter w, Parser parser, RuleFunction rf, String ctxPrefix)
			throws IOException {
		// Java.stg:592-600: \t<parser.ctxPrefix> uses ST4 INDENT-before-expr semantics.
		if (rf.directAltLabel != null) {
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
		else if (rf.compactSingleAltEntry) {
			w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = _enter1(new ").s(ctxPrefix).s(rf.ctxType)
				.s("(_ctx, getState()");
			emitRuleArgNames(w, rf.args);
			w.s("), ").i(rf.startState.stateNumber).s(", RULE_").s(rf.name).ln(");");
		}
		else if (rf.compactRuleEntry) {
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

	private static void emitLeftFactoredOrUnfactoredRule(DirectJavaWriter w, Parser parser, RuleFunction rf,
														 String tokenLabelType, boolean factored) throws IOException
	{
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		emitModifiers(w, rf.modifiers, "private final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		emitArgDecls(w, rf.args, parser, tokenLabelType, ",");
		w.ln(") throws RecognitionException {");
		w.indentExpr("\t", ctxPrefix).s(rf.ctxType).s(" _localctx = new ").s(ctxPrefix).s(rf.ctxType)
			.s("(_ctx, getState()");
		emitRuleArgNames(w, rf.args);
		w.ln(");").s(factored ? "\tenterLeftFactoredRule(_localctx, " : "\tenterRule(_localctx, ")
			.i(rf.startState.stateNumber).s(", RULE_").s(rf.variantOf).ln(");");
		emitInitAndLocals(w, parser, rf, tokenLabelType);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, rf.code, tokenLabelType, false);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType);
		emitRuleTailStandard(w, parser, rf);
		DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, tokenLabelType, false);
	}

	private static void emitLeftRecursiveRule(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
											  LeftRecursiveRuleFunction rf, String tokenLabelType,
											  boolean includeContexts) throws IOException
	{
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		if (!parser.compactControlFlow) w.nl();
		if (includeContexts) {
			if (rf.ruleCtx != null) {
				DirectJavaStructEmitter.emitStructDecl(w, parser, contextSuperClass, rf.ruleCtx, tokenLabelType);
			}
			w.nl();
			if (rf.altLabelCtxs != null && !rf.altLabelCtxs.isEmpty()) {
				boolean first = true;
				for (AltLabelStructDecl altCtx : rf.altLabelCtxs.values()) {
					if (!first) w.nl();
					first = false;
					DirectJavaStructEmitter.emitAltLabelStructDecl(w, parser, rf, altCtx, tokenLabelType);
				}
				w.nl();
			}
		}
		else {
			w.nl();
		}
		if (!parser.compactControlFlow) w.nl();
		w.s("@RuleVersion(");
		emitVersionAction(w, rf.namedActions, ctxPrefix);
		w.c(')').c(parser.compactControlFlow ? ' ' : '\n');
		emitModifiers(w, rf.modifiers, "public final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		emitArgDecls(w, rf.args, parser, tokenLabelType, ", ");
		w.s(") throws RecognitionException {");
		if (parser.compactControlFlow) {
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
		if (rf.args != null && !rf.args.isEmpty()) {
			for (Decl a : rf.args) {
				w.s(", ");
				DirectJavaStructEmitter.emitDecl(w, a, parser, tokenLabelType);
			}
		}
		w.ln(") throws RecognitionException {");

		if (parser.compactControlFlow) {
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

		emitInitAndLocals(w, parser, rf, tokenLabelType);
		w.ln("\ttry {");
		if (rf.hasLookaheadBlock) w.ln("\t\tint _alt;");
		w.s("\t\t");
		DirectJavaOpEmitter.emitSrcOps(w, parser, rf.code, tokenLabelType, false);
		w.nl();
		emitPostambleAndAfter(w, parser, rf, tokenLabelType);
		emitLeftRecTail(w, parser, rf, ctxPrefix);
		if (rf.directPrecSwitch != null) {
			emitDirectPrecSwitchHelper(w, rf.directPrecSwitch);
		}
		DirectJavaOpEmitter.emitOutlinedHelpers(w, parser, rf, tokenLabelType, false);
	}

	private static void emitLeftRecTail(DirectJavaWriter w, Parser parser, LeftRecursiveRuleFunction rf, String ctxPrefix)
			throws IOException {
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		if (parser.compactControlFlow && !hasExcs && !hasFinally) {
			w.s("\t} catch (RecognitionException re) { ");
			if (rf.deferredLeftRec) {
				if (parser.fusedDeferredAltEntry) {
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
			for (int i = 0, n = rf.exceptions.size(); i < n; i++) {
				if (i > 0) w.nl();
				DirectJavaActionEmitter.emitExceptionClause(w, rf.exceptions.get(i), ctxPrefix);
			}
			w.pop().nl();
		}
		else {
			w.ln("\tcatch (RecognitionException re) {");
			if (rf.deferredLeftRec) {
				if (parser.fusedDeferredAltEntry) {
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
			DirectJavaActionEmitter.emitAction(w, rf.finallyAction, ctxPrefix);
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
									   String tokenLabelType, String argSep) throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		w.s("@RuleVersion(");
		emitVersionAction(w, rf.namedActions, ctxPrefix);
		w.c(')').c(parser.compactControlFlow ? ' ' : '\n');
		emitModifiers(w, rf.modifiers, "public final ");
		w.s(ctxPrefix).s(rf.ctxType).c(' ').s(rf.name).c('(');
		emitArgDecls(w, rf.args, parser, tokenLabelType, argSep);
		w.ln(") throws RecognitionException {");
	}

	private static void emitModifiers(DirectJavaWriter w, Collection<String> mods, String fallback) throws IOException {
		if (mods != null && !mods.isEmpty()) {
			for (String m : mods) w.s(m).c(' ');
		}
		else {
			w.s(fallback);
		}
	}

	private static void emitVersionAction(DirectJavaWriter w, Map<String, Action> namedActions, String ctxPrefix)
			throws IOException {
		Action ver = namedActions != null ? namedActions.get("version") : null;
		if (ver != null) DirectJavaActionEmitter.emitAction(w, ver, ctxPrefix);
		else w.c('0');
	}

	private static void emitArgDecls(DirectJavaWriter w, Collection<? extends Decl> args,
									 Parser parser, String tokenLabelType, String sep) throws IOException {
		if (args == null || args.isEmpty()) return;
		boolean first = true;
		for (Decl a : args) {
			if (!first) w.s(sep);
			first = false;
			DirectJavaStructEmitter.emitDecl(w, a, parser, tokenLabelType);
		}
	}

	private static void emitRuleArgNames(DirectJavaWriter w, Collection<? extends Decl> args) throws IOException {
		if (args == null || args.isEmpty()) return;
		for (Decl a : args) w.s(", ").s(a.name);
	}

	private static void emitInitAndLocals(DirectJavaWriter w, Parser parser, RuleFunction rf, String tokenLabelType)
			throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		Action init = rf.namedActions != null ? rf.namedActions.get("init") : null;
		if (init != null) {
			w.c('\t');
			DirectJavaActionEmitter.emitAction(w, init, ctxPrefix);
			w.nl();
		}
		if (rf.locals != null && !rf.locals.isEmpty()) {
			w.c('\t');
			boolean first = true;
			for (Decl d : rf.locals) {
				if (!first) w.nl();
				first = false;
				DirectJavaStructEmitter.emitDecl(w, d, parser, tokenLabelType);
			}
			w.nl();
		}
	}

	private static void emitLocalsDeferred(DirectJavaWriter w, Collection<? extends Decl> locals,
										   Parser parser, String tokenLabelType) throws IOException {
		if (locals == null || locals.isEmpty()) return;
		w.push("\t");
		boolean first = true;
		for (Decl d : locals) {
			if (!first) w.nl();
			first = false;
			DirectJavaStructEmitter.emitDecl(w, d, parser, tokenLabelType);
		}
		w.pop().nl();
	}

	private static void emitPostambleAndAfter(DirectJavaWriter w, Parser parser, RuleFunction rf, String tokenLabelType)
			throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		if (rf.postamble != null && !rf.postamble.isEmpty()) {
			w.s("\t\t");
			DirectJavaOpEmitter.emitSrcOps(w, parser, rf.postamble, tokenLabelType, true);
			w.nl();
		}
		Action after = rf.namedActions != null ? rf.namedActions.get("after") : null;
		if (after != null) {
			w.s("\t\t");
			DirectJavaActionEmitter.emitAction(w, after, ctxPrefix);
			w.nl();
		}
	}

	private static void emitRuleTailStandard(DirectJavaWriter w, Parser parser, RuleFunction rf) throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		if (parser.compactControlFlow && !hasExcs && !hasFinally) {
			w.s("\t} catch (RecognitionException re) { _recover(_localctx, re); } finally { exitRule(); } return _localctx; }");
			return;
		}
		// Java.stg:523-529 uses <% ... %> (strips newlines and leading indentation inside the template).
		w.s("\t}");
		if (hasExcs) {
			for (int i = 0, n = rf.exceptions.size(); i < n; i++) {
				if (i > 0) w.nl();
				DirectJavaActionEmitter.emitExceptionClause(w, rf.exceptions.get(i), ctxPrefix);
			}
		}
		else if (parser.compactAltBlocks) {
			w.s("catch (RecognitionException re) { _recover(_localctx, re); }");
		}
		else {
			w.s("catch (RecognitionException re) {\t_recover(_localctx, re);}");
		}
		emitRuleFinally(w, parser, rf.finallyAction, false, ctxPrefix);
		w.s("return _localctx;}");
	}

	private static void emitRuleTailDeferred(DirectJavaWriter w, Parser parser, RuleFunction rf) throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		boolean hasExcs = rf.exceptions != null && !rf.exceptions.isEmpty();
		boolean hasFinally = rf.finallyAction != null;
		if (parser.compactControlFlow && !hasExcs && !hasFinally && parser.fusedDeferredAltEntry) {
			w.s("\t} catch (RecognitionException re) { if (_localctx == null) _localctx = _enterDeferredError(new ")
				.s(ctxPrefix).s(rf.ctxType).s("(_ctx, _parentState), ").i(rf.startState.stateNumber)
				.s(", RULE_").s(rf.name).s("); _recover(_localctx, re); } finally { if (_localctx != null) exitRule(); } return _localctx; }");
			return;
		}
		// Java.stg:531-537 uses <% ... %>.
		w.s("\t}");
		if (hasExcs) {
			for (int i = 0, n = rf.exceptions.size(); i < n; i++) {
				if (i > 0) w.nl();
				DirectJavaActionEmitter.emitExceptionClause(w, rf.exceptions.get(i), ctxPrefix);
			}
		}
		else {
			w.s("catch (RecognitionException re) {");
			if (parser.fusedDeferredAltEntry) {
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
		emitRuleFinally(w, parser, rf.finallyAction, true, ctxPrefix);
		w.s("return _localctx;}");
	}

	private static void emitRuleFinally(DirectJavaWriter w, Parser parser, Action finallyAction,
										boolean guardNull, String ctxPrefix) throws IOException {
		if (finallyAction == null && parser.compactAltBlocks) {
			w.s(guardNull ? "finally { if (_localctx != null) exitRule(); }" : "finally { exitRule(); }");
		}
		else {
			w.s("finally {");
			if (finallyAction != null) {
				DirectJavaActionEmitter.emitAction(w, finallyAction, ctxPrefix);
			}
			if (guardNull) w.s("\tif (_localctx != null) {\t\texitRule();\t}");
			else w.s("\texitRule();");
			w.c('}');
		}
	}
}
