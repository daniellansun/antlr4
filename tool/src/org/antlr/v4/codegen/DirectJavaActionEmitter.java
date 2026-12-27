/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.DirectJavaCodeEmitter.UnsupportedModelNode;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.FlatActionCase;
import org.antlr.v4.codegen.model.FlatSempredCase;
import org.antlr.v4.codegen.model.FlatSempredHelper;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LabelRef;
import org.antlr.v4.codegen.model.chunk.ListLabelRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.QRetValueRef;
import org.antlr.v4.codegen.model.chunk.RetValueRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_ctx;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_start;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_stop;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_text;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_ctx;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_start;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_stop;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_channel;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_int;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_line;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_pos;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.codegen.model.chunk.TokenRef;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Direct Java emitter for actions, action chunks, semantic predicates,
 * lookahead bitset tests, flat/rule dispatch tables, and synthetic
 * left-recursive rule actions.
 */
final class DirectJavaActionEmitter {
	private DirectJavaActionEmitter() {
	}

	/**
	 * Builds an action whose only chunk is synthetic template text.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the text
	 * @param text Java source snippet
	 * @return action holding that snippet
	 */
	static Action createDirectTemplateAction(OutputModelFactory factory, StructDecl ctx, String text) {
		Action action = new Action(factory, (org.antlr.v4.tool.ast.ActionAST) null);
		action.chunks = Collections.<ActionChunk>singletonList(new DirectJavaTemplateText(ctx, text));
		return action;
	}

	/**
	 * Builds the action that records the left-recursive stop token.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param fastRecStop {@code true} to call {@code _setRecStop()} instead of assigning {@code _ctx.stop}
	 * @return stop-token action
	 */
	static Action buildRecRuleSetStopToken(OutputModelFactory factory, StructDecl ctx, boolean fastRecStop) {
		return createDirectTemplateAction(factory, ctx,
			fastRecStop ? "_setRecStop();" : "_ctx.stop = _input.LT(-1);");
	}

	/**
	 * Builds the listener-exit action, including the {@code _prevctx} update unless it is omitted.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param omitPrevCtx {@code true} to skip {@code _prevctx = _localctx}
	 * @return previous-context action
	 */
	static Action buildRecRuleSetPrevCtx(OutputModelFactory factory, StructDecl ctx, boolean omitPrevCtx) {
		return createDirectTemplateAction(factory, ctx, omitPrevCtx
			? "if ( _parseListeners!=null ) triggerExitRuleEvent();"
			: "if ( _parseListeners!=null ) triggerExitRuleEvent();\n_prevctx = _localctx;");
	}

	/**
	 * Builds the action that replaces {@code _localctx} with a fresh context.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param ctxPrefix qualifier before the context type, or empty
	 * @param ctxName context type name
	 * @return context-replacement action
	 */
	static Action buildRecRuleReplaceContext(OutputModelFactory factory, StructDecl ctx, String ctxPrefix, String ctxName) {
		return createDirectTemplateAction(factory, ctx,
			"_localctx = new " + ctxPrefix + ctxName + "Context(_localctx);\n_ctx = _localctx;\n_prevctx = _localctx;");
	}

	/**
	 * Builds the action that allocates a deferred left-recursive alternative context.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param ctxPrefix qualifier before the context type
	 * @param ctxName context type name
	 * @param decState decision state number
	 * @param hasLabel {@code true} when the alternative is labeled
	 * @param useFusedRecAlt {@code true} to call {@code _enterRecAlt}
	 * @return initialization action
	 */
	static Action buildRecRuleDeferredAltInit(OutputModelFactory factory, StructDecl ctx, String ctxPrefix,
											  String ctxName, int decState, boolean hasLabel, boolean useFusedRecAlt)
	{
		String qName = ctxPrefix + ctxName;
		String text;
		if (hasLabel && useFusedRecAlt) {
			text = "_localctx = _prevctx = _enterRecAlt(_localctx, new " + qName + "(_parentctx, _parentState), " + decState + ");";
		}
		else if (hasLabel) {
			text = "_ctx = _prevctx = _localctx = _localctx == null ? _enterRecAlt(new " + qName
				+ "(_parentctx, _parentState), " + decState + ") : new " + qName + "(_localctx);";
		}
		else {
			text = "if (_localctx == null) {\n\t_localctx = _enterRecAlt(new " + qName
				+ "(_parentctx, _parentState), " + decState + ");\n\t_ctx = _prevctx = _localctx;\n}";
		}
		return createDirectTemplateAction(factory, ctx, text);
	}

	/**
	 * Builds the unlabeled recursive-alternative start action.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param ctxPrefix qualifier before the context type
	 * @param ruleName rule whose recursion context is pushed
	 * @param ctxName context type name
	 * @param label left-recursive label, or empty
	 * @param isListLabel {@code true} when {@code label} is a list
	 * @return start action
	 */
	static Action buildRecRuleAltStartAction(OutputModelFactory factory, StructDecl ctx, String ctxPrefix,
											 String ruleName, String ctxName, String label, boolean isListLabel)
	{
		StringBuilder sb = new StringBuilder(128);
		sb.append("_localctx = new ").append(ctxPrefix).append(ctxName).append("(_parentctx, _parentState);\n");
		if (label != null && !label.isEmpty()) {
			sb.append("_localctx.").append(label).append(isListLabel ? ".add(_prevctx);\n" : " = _prevctx;\n");
		}
		sb.append("pushNewRecursionContext(_localctx, _startState, RULE_").append(ruleName).append(");");
		return createDirectTemplateAction(factory, ctx, sb.toString());
	}

	/**
	 * Builds the labeled recursive-alternative start action.
	 *
	 * @param factory output-model factory
	 * @param ctx context that scopes the action
	 * @param ctxPrefix qualifier before the context type
	 * @param ruleName rule whose recursion context is pushed
	 * @param currentAltLabel alternative label
	 * @param label left-recursive label, or empty
	 * @param isListLabel {@code true} when {@code label} is a list
	 * @return start action
	 */
	static Action buildRecRuleLabeledAltStartAction(OutputModelFactory factory, StructDecl ctx, String ctxPrefix,
													String ruleName, String currentAltLabel, String label, boolean isListLabel)
	{
		String qAlt = ctxPrefix + DirectJavaWriter.capitalize(currentAltLabel) + "Context";
		StringBuilder sb = new StringBuilder(160);
		if (label != null && !label.isEmpty()) {
			sb.append(qAlt).append(" _altctx = new ").append(qAlt).append("(_parentctx, _parentState);\n");
			sb.append("_localctx = _altctx;\n");
			sb.append("_altctx.").append(label).append(isListLabel ? ".add(_prevctx);\n" : " = _prevctx;\n");
			sb.append("pushNewRecursionContext(_altctx, _startState, RULE_").append(ruleName).append(");");
		}
		else {
			sb.append("_localctx = new ").append(qAlt).append("(_parentctx, _parentState);\n");
			sb.append("pushNewRecursionContext(_localctx, _startState, RULE_").append(ruleName).append(");");
		}
		return createDirectTemplateAction(factory, ctx, sb.toString());
	}

	/**
	 * Writes the chunks of {@code action}.
	 *
	 * @param w destination writer
	 * @param action action to write, or {@code null}
	 * @param ctxPrefix qualifier used for context types
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitAction(DirectJavaWriter w, Action action, String ctxPrefix) throws IOException {
		if (action != null && action.chunks != null) {
			emitChunks(w, action.chunks, ctxPrefix);
		}
	}

	/**
	 * Writes each chunk in order.
	 *
	 * @param w destination writer
	 * @param chunks chunks to write, or {@code null}
	 * @param ctxPrefix qualifier used for context types
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitChunks(DirectJavaWriter w, List<ActionChunk> chunks, String ctxPrefix) throws IOException {
		if (chunks == null) {
			return;
		}
		for (int i = 0, n = chunks.size(); i < n; i++) {
			emitChunk(w, chunks.get(i), ctxPrefix);
		}
	}

	/**
	 * Writes one action chunk. An {@link org.antlr.v4.codegen.model.chunk.ActionTemplate} is rejected.
	 *
	 * @param w destination writer
	 * @param chunk chunk to write, or {@code null}
	 * @param ctxPrefix qualifier used for context types
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitChunk(DirectJavaWriter w, ActionChunk chunk, String ctxPrefix) throws IOException {
		if (chunk == null) {
			return;
		}
		if (chunk instanceof ActionText) {
			w.w(((ActionText) chunk).text);
		}
		else if (chunk instanceof ActionTemplate) {
			throw UnsupportedModelNode.INSTANCE;
		}
		else if (chunk instanceof ArgRef) {
			w.s("_localctx.").s(((ArgRef) chunk).name);
		}
		else if (chunk instanceof LocalRef) {
			w.s("_localctx.").s(((LocalRef) chunk).name);
		}
		else if (chunk instanceof QRetValueRef) {
			QRetValueRef q = (QRetValueRef) chunk;
			emitTypedContext(w, q.ctx, ctxPrefix).c('.').s(q.dict).c('.').s(q.name);
		}
		else if (chunk instanceof RetValueRef) {
			w.s("_localctx.").s(((RetValueRef) chunk).name);
		}
		else if (chunk instanceof TokenRef) {
			emitTypedContext(w, chunk.ctx, ctxPrefix).c('.').s(((TokenRef) chunk).name);
		}
		else if (chunk instanceof ListLabelRef) {
			emitTypedContext(w, chunk.ctx, ctxPrefix).c('.').s(((ListLabelRef) chunk).name);
		}
		else if (chunk instanceof LabelRef) {
			emitTypedContext(w, chunk.ctx, ctxPrefix).c('.').s(((LabelRef) chunk).name);
		}
		else if (chunk instanceof SetNonLocalAttr) {
			SetNonLocalAttr s = (SetNonLocalAttr) chunk;
			w.s("((").s(ctxPrefix).s(DirectJavaWriter.capitalize(s.ruleName))
				.s("Context)getInvokingContext(").i(s.ruleIndex).s(")).").s(s.name).s(" = ");
			emitChunks(w, s.rhsChunks, ctxPrefix);
			w.c(';');
		}
		else if (chunk instanceof SetAttr) {
			SetAttr s = (SetAttr) chunk;
			emitTypedContext(w, s.ctx, ctxPrefix).c('.').s(s.name).s(" = ");
			emitChunks(w, s.rhsChunks, ctxPrefix);
			w.c(';');
		}
		else if (chunk instanceof NonLocalAttrRef) {
			NonLocalAttrRef s = (NonLocalAttrRef) chunk;
			w.s("((").s(ctxPrefix).s(DirectJavaWriter.capitalize(s.ruleName))
				.s("Context)getInvokingContext(").i(s.ruleIndex).s(")).").s(s.name);
		}
		else if (chunk instanceof TokenPropertyRef_text) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_text) chunk).label, ".getText():null)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_type) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_type) chunk).label, ".getType():0)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_line) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_line) chunk).label, ".getLine():0)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_pos) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_pos) chunk).label, ".getCharPositionInLine():0)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_channel) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_channel) chunk).label, ".getChannel():0)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_index) {
			emitTokenProp(w, chunk.ctx, ((TokenPropertyRef_index) chunk).label, ".getTokenIndex():0)", ctxPrefix);
		}
		else if (chunk instanceof TokenPropertyRef_int) {
			TokenPropertyRef_int t = (TokenPropertyRef_int) chunk;
			w.c('(');
			emitTypedContext(w, t.ctx, ctxPrefix).c('.').s(t.label).s("!=null?Integer.valueOf(");
			emitTypedContext(w, t.ctx, ctxPrefix).c('.').s(t.label).s(".getText()):0)");
		}
		else if (chunk instanceof ThisRulePropertyRef_start) {
			w.s("_localctx.start");
		}
		else if (chunk instanceof ThisRulePropertyRef_stop) {
			w.s("_localctx.stop");
		}
		else if (chunk instanceof ThisRulePropertyRef_text) {
			w.s("_input.getText(_localctx.start, _input.LT(-1))");
		}
		else if (chunk instanceof ThisRulePropertyRef_ctx) {
			w.s("_localctx");
		}
		else if (chunk instanceof ThisRulePropertyRef_parser) {
			w.s("this");
		}
		else if (chunk instanceof RulePropertyRef_start) {
			emitRulePropParen(w, chunk.ctx, ((RulePropertyRef_start) chunk).label, ".start):null)", ctxPrefix);
		}
		else if (chunk instanceof RulePropertyRef_stop) {
			emitRulePropParen(w, chunk.ctx, ((RulePropertyRef_stop) chunk).label, ".stop):null)", ctxPrefix);
		}
		else if (chunk instanceof RulePropertyRef_text) {
			RulePropertyRef_text r = (RulePropertyRef_text) chunk;
			w.c('(');
			emitTypedContext(w, r.ctx, ctxPrefix).c('.').s(r.label).s("!=null?_input.getText(");
			emitTypedContext(w, r.ctx, ctxPrefix).c('.').s(r.label).s(".start,");
			emitTypedContext(w, r.ctx, ctxPrefix).c('.').s(r.label).s(".stop):null)");
		}
		else if (chunk instanceof RulePropertyRef_ctx) {
			emitTypedContext(w, chunk.ctx, ctxPrefix).c('.').s(((RulePropertyRef_ctx) chunk).label);
		}
		else if (chunk instanceof RulePropertyRef_parser) {
			w.s("this");
		}
		else {
			throw UnsupportedModelNode.INSTANCE;
		}
	}

	private static void emitTokenProp(DirectJavaWriter w, StructDecl ctx, String label, String tail, String ctxPrefix)
			throws IOException {
		w.c('(');
		emitTypedContext(w, ctx, ctxPrefix).c('.').s(label).s("!=null?");
		emitTypedContext(w, ctx, ctxPrefix).c('.').s(label).s(tail);
	}

	private static void emitRulePropParen(DirectJavaWriter w, StructDecl ctx, String label, String tail, String ctxPrefix)
			throws IOException {
		w.c('(');
		emitTypedContext(w, ctx, ctxPrefix).c('.').s(label).s("!=null?(");
		emitTypedContext(w, ctx, ctxPrefix).c('.').s(label).s(tail);
	}

	/**
	 * Writes {@code _localctx}, cast to {@code ctx} when that context provides {@code copyFrom}.
	 *
	 * @param w destination writer
	 * @param ctx context type, or {@code null}
	 * @param ctxPrefix qualifier before the context type
	 * @return {@code w}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static DirectJavaWriter emitTypedContext(DirectJavaWriter w, StructDecl ctx, String ctxPrefix) throws IOException {
		if (ctx != null && ctx.provideCopyFrom) {
			return w.s("((").s(ctxPrefix).s(ctx.name).s(")_localctx)");
		}
		return w.s("_localctx");
	}

	/**
	 * Writes a label, qualified by its context when the declaration is not local.
	 *
	 * @param w destination writer
	 * @param x declaration to write
	 * @param ctxPrefix qualifier used for the context cast
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLabelRef(DirectJavaWriter w, Decl x, String ctxPrefix) throws IOException {
		if (!x.isLocal) {
			emitTypedContext(w, x.ctx, ctxPrefix).c('.');
		}
		w.s(x.name);
	}

	/**
	 * Writes a semantic predicate, or a direct {@code _p} comparison when one was proved.
	 *
	 * @param w destination writer
	 * @param p predicate to write
	 * @param ctxPrefix qualifier used inside the predicate
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSemPred(DirectJavaWriter w, SemPred p, String ctxPrefix) throws IOException {
		if (p.hasDirectPrecedence) {
			if (p.deferSetState) {
				w.s("if (_p > ").i(p.directPrecedence).s(") { setState(").i(p.stateNumber)
					.s("); throw createFailedPredicateException(");
				emitSemPredFailArgs(w, p, ctxPrefix);
				w.s("); }");
			}
			else {
				w.s("setState(").i(p.stateNumber).s("); if (_p > ").i(p.directPrecedence)
					.s(") throw createFailedPredicateException(");
				emitSemPredFailArgs(w, p, ctxPrefix);
				w.s(");");
			}
		}
		else {
			w.s("setState(").i(p.stateNumber).ln(");").s("if (!(");
			emitChunks(w, p.chunks, ctxPrefix);
			w.s(")) throw createFailedPredicateException(");
			emitSemPredFailArgs(w, p, ctxPrefix);
			w.s(");");
		}
	}

	private static void emitSemPredFailArgs(DirectJavaWriter w, SemPred p, String ctxPrefix) throws IOException {
		w.w(p.predicate);
		if (p.failChunks != null && !p.failChunks.isEmpty()) {
			w.s(", ");
			emitChunks(w, p.failChunks, ctxPrefix);
		}
		else if (p.msg != null && !p.msg.isEmpty()) {
			w.s(", ").w(p.msg);
		}
	}

	/**
	 * Writes one {@code catch} clause.
	 *
	 * @param w destination writer
	 * @param e catch clause
	 * @param ctxPrefix qualifier used in the catch body
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitExceptionClause(DirectJavaWriter w, ExceptionClause e, String ctxPrefix) throws IOException {
		w.s("catch (");
		emitAction(w, e.catchArg, ctxPrefix);
		w.ln(") {").push("\t");
		emitAction(w, e.catchAction, ctxPrefix);
		w.pop().nl().c('}');
	}

	/**
	 * Writes the named action {@code key}, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param namedActions named actions, or {@code null}
	 * @param key action name
	 * @param ctxPrefix qualifier used in the action
	 * @param children child emitter, or {@code null} to write directly
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitNamedAction(DirectJavaWriter w, Map<String, Action> namedActions, String key,
								String ctxPrefix, JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitNamedAction(w, namedActions, key);
			return;
		}
		emitAction(w, namedActions.get(key), ctxPrefix);
	}

	/**
	 * Writes every catch clause, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param exceptions catch clauses
	 * @param ctxPrefix qualifier used in the clauses
	 * @param children child emitter, or {@code null} to write directly
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitExceptions(DirectJavaWriter w, List<ExceptionClause> exceptions,
							   String ctxPrefix, JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitExceptions(w, exceptions);
			return;
		}
		for (int i = 0, n = exceptions.size(); i < n; i++) {
			if (i > 0) w.nl();
			emitExceptionClause(w, exceptions.get(i), ctxPrefix);
		}
	}

	/**
	 * Writes a {@code finally} action, or delegates to {@code children}.
	 *
	 * @param w destination writer
	 * @param finallyAction finally action
	 * @param ctxPrefix qualifier used in the action
	 * @param children child emitter, or {@code null} to write directly
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitFinallyAction(DirectJavaWriter w, Action finallyAction,
								  String ctxPrefix, JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitFinallyAction(w, finallyAction);
			return;
		}
		emitAction(w, finallyAction, ctxPrefix);
	}

	/**
	 * Writes an inline lookahead test, or a call to its outlined helper.
	 *
	 * @param w destination writer
	 * @param s set test
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitTestSetInline(DirectJavaWriter w, TestSetInline s) throws IOException {
		if (s.helperName != null) {
			w.s(s.helperName).c('(').s(s.varName).c(')');
			return;
		}
		TestSetInline.Bitset[] bitsets = s.bitsets;
		int bitsetLen = bitsets != null ? bitsets.length : 0;
		for (int i = 0; i < bitsetLen; i++) {
			if (i > 0) w.s(" || ");
			TestSetInline.Bitset bits = bitsets[i];
			if (bits.ttypes.size() > 2) {
				emitBitsetBitfieldComparison(w, s, bits);
			}
			else {
				for (int j = 0, m = bits.ttypes.size(); j < m; j++) {
					if (j > 0) w.s(" || ");
					w.s(s.varName).s("==").s(bits.ttypes.get(j));
				}
			}
		}
		TestSetInline.Range[] ranges = s.ranges;
		int rangeLen = ranges != null ? ranges.length : 0;
		if (bitsetLen > 0 && rangeLen > 0) {
			w.s(" || ");
		}
		for (int i = 0; i < rangeLen; i++) {
			if (i > 0) w.s(" || ");
			TestSetInline.Range r = ranges[i];
			w.c('(').s(s.varName).s(" >= ").s(r.minLabel).s(" && ").s(s.varName).s(" <= ").s(r.maxLabel).c(')');
		}
	}

	/**
	 * Writes one word of an inline bitset test.
	 *
	 * @param w destination writer
	 * @param s set test that owns the word
	 * @param bits word to write
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitBitsetBitfieldComparison(DirectJavaWriter w, TestSetInline s, TestSetInline.Bitset bits)
			throws IOException {
		if (s.compactBitmaskTests) {
			w.s("_inMask(").s(s.varName).s(", ");
			if (bits.shift != 0) w.i(bits.shift).s(", ");
			w.s(bits.getHexMask()).c(')');
		}
		else {
			w.s("(((");
			emitOffsetShift(w, s.varName, bits.shift);
			w.s(") & ~0x3f) == 0 && ((1L << ");
			emitOffsetShift(w, s.varName, bits.shift);
			w.s(") & (");
			for (int i = 0, n = bits.ttypes.size(); i < n; i++) {
				if (i > 0) w.s(" | ");
				w.s("(1L << ");
				emitOffsetShift(w, bits.ttypes.get(i), bits.shift);
				w.c(')');
			}
			w.s(")) != 0)");
		}
	}

	/**
	 * Writes {@code shiftAmount}, subtracting {@code offset} when it is not zero.
	 *
	 * @param w destination writer
	 * @param shiftAmount shift expression
	 * @param offset amount to subtract
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitOffsetShift(DirectJavaWriter w, String shiftAmount, int offset) throws IOException {
		if (offset != 0) w.c('(').s(shiftAmount).s(" - ").i(offset).c(')');
		else w.s(shiftAmount);
	}

	/**
	 * Writes the lexer {@code action} and {@code sempred} methods.
	 *
	 * @param w destination writer
	 * @param lexer lexer model
	 * @param ctxPrefix qualifier used in the actions
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitDumpActions(DirectJavaWriter w, Lexer lexer, String ctxPrefix) throws IOException {
		boolean hasFlatActions = lexer.flatActions != null && !lexer.flatActions.isEmpty();
		boolean hasActionFuncs = lexer.actionFuncs != null && !lexer.actionFuncs.isEmpty();
		boolean hasSempreds = (lexer.flatSempreds != null && !lexer.flatSempreds.isEmpty())
			|| (lexer.sempredFuncs != null && !lexer.sempredFuncs.isEmpty());
		if (hasFlatActions) {
			w.ln("@Override").ln("public void action(RuleContext _localctx, int _ruleIndex, int actionIndex) {")
				.ln("\tswitch (actionIndex) {").push("\t");
			for (int i = 0, n = lexer.flatActions.size(); i < n; i++) {
				if (i > 0) w.nl();
				FlatActionCase c = lexer.flatActions.get(i);
				if (c.singleLine) {
					w.s("case ").i(c.index).s(": { ");
					emitAction(w, c.action, ctxPrefix);
					w.s(" } break;");
				}
				else {
					w.s("case ").i(c.index).ln(": {").push("\t");
					emitAction(w, c.action, ctxPrefix);
					w.pop().nl().ln("\t}").s("\tbreak;");
				}
			}
			w.pop().nl().ln("\t}").c('}');
			if (hasSempreds) w.nl();
		}
		else if (hasActionFuncs) {
			w.ln("@Override").ln("public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {")
				.ln("\tswitch (ruleIndex) {").push("\t");
			boolean first = true;
			for (RuleActionFunction f : lexer.actionFuncs.values()) {
				if (!first) w.nl();
				first = false;
				w.s("case ").i(f.ruleIndex).ln(":").s("\t").s(f.name).s("_action(");
				if (lexer.modes == null || lexer.modes.isEmpty()) w.c('(').s(f.qualifiedCtxType).c(')');
				w.ln("_localctx, actionIndex);").s("\tbreak;");
			}
			w.pop().nl().ln("\t}").ln("}");
			first = true;
			for (RuleActionFunction f : lexer.actionFuncs.values()) {
				if (!first) w.nl();
				first = false;
				emitRuleActionFunction(w, f, ctxPrefix);
			}
			if (hasSempreds) w.nl();
		}
		if (hasSempreds) {
			emitSempredDispatch(w, lexer, lexer.modes != null && !lexer.modes.isEmpty(), ctxPrefix);
		}
	}

	/**
	 * Writes the recognizer {@code sempred} method.
	 *
	 * @param w destination writer
	 * @param recog recognizer that owns the predicates
	 * @param isLexer {@code true} for a lexer
	 * @param ctxPrefix qualifier used in the predicates
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSempredDispatch(DirectJavaWriter w, Recognizer recog, boolean isLexer, String ctxPrefix)
			throws IOException {
		boolean hasFlat = recog.flatSempreds != null && !recog.flatSempreds.isEmpty();
		boolean hasFuncs = recog.sempredFuncs != null && !recog.sempredFuncs.isEmpty();
		if (hasFlat) {
			w.ln("@Override").ln("public boolean sempred(RuleContext _localctx, int _ruleIndex, int predIndex) {")
				.ln("\tswitch (predIndex) {").push("\t");
			for (int i = 0, n = recog.flatSempreds.size(); i < n; i++) {
				if (i > 0) w.nl();
				FlatSempredCase c = recog.flatSempreds.get(i);
				w.s("case ").i(c.index).s(": return ");
				if (c.outlined) {
					w.s("_sempred_").i(c.index).c('(');
					if (c.needsTypedCtx) w.c('(').s(c.qualifiedCtxType).c(')');
					w.s("_localctx)");
				}
				else {
					emitAction(w, c.action, ctxPrefix);
				}
				w.c(';');
			}
			w.pop().nl().ln("\t}").ln("\treturn true;").c('}');
			if (recog.flatSempredHelpers != null && !recog.flatSempredHelpers.isEmpty()) {
				w.nl();
				for (int i = 0, n = recog.flatSempredHelpers.size(); i < n; i++) {
					if (i > 0) w.nl();
					FlatSempredHelper h = recog.flatSempredHelpers.get(i);
					w.s("private boolean _sempred_").i(h.index).c('(').s(h.qualifiedCtxType).s(" _localctx) { return ");
					emitAction(w, h.action, ctxPrefix);
					w.s("; }");
				}
			}
		}
		else if (hasFuncs) {
			w.ln("@Override").ln("public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {")
				.ln("\tswitch (ruleIndex) {").push("\t");
			boolean first = true;
			for (RuleSempredFunction f : recog.sempredFuncs.values()) {
				if (!first) w.nl();
				first = false;
				w.s("case ").i(f.ruleIndex).ln(":").s("\treturn ").s(f.name).s("_sempred(");
				if (!isLexer) w.c('(').s(f.qualifiedCtxType).c(')');
				w.s("_localctx, predIndex);");
			}
			w.pop().nl().ln("\t}").ln("\treturn true;").ln("}");
			first = true;
			for (RuleSempredFunction f : recog.sempredFuncs.values()) {
				if (!first) w.nl();
				first = false;
				emitRuleSempredFunction(w, f, ctxPrefix);
			}
		}
	}

	private static void emitRuleActionFunction(DirectJavaWriter w, RuleActionFunction r, String ctxPrefix)
			throws IOException {
		w.s("private void ").s(r.name).s("_action(").s(r.qualifiedCtxType).ln(" _localctx, int actionIndex) {")
			.ln("\tswitch (actionIndex) {").push("\t");
		boolean first = true;
		for (Map.Entry<Integer, Action> entry : r.actions.entrySet()) {
			if (!first) w.nl();
			first = false;
			w.s("case ").i(entry.getKey().intValue()).ln(":").push("\t");
			emitAction(w, entry.getValue(), ctxPrefix);
			w.pop().nl().s("\tbreak;");
		}
		w.pop().nl().ln("\t}").c('}');
	}

	private static void emitRuleSempredFunction(DirectJavaWriter w, RuleSempredFunction r, String ctxPrefix)
			throws IOException {
		w.s("private boolean ").s(r.name).s("_sempred(").s(r.qualifiedCtxType).ln(" _localctx, int predIndex) {")
			.ln("\tswitch (predIndex) {").push("\t");
		boolean first = true;
		for (Map.Entry<Integer, Action> entry : r.actions.entrySet()) {
			if (!first) w.nl();
			first = false;
			w.s("case ").i(entry.getKey().intValue()).ln(":").s("\treturn ");
			emitAction(w, entry.getValue(), ctxPrefix);
			w.c(';');
		}
		w.pop().nl().ln("\t}").ln("\treturn true;").c('}');
	}
}
