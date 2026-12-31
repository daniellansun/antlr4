/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstCodeGenSupport.UnsupportedFlatOp;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Package-private action-chunk validator, hybrid-island bridge emitter, and
 * read-only token-label capture helper for {@link FlatCstBroadEligibilityHelper}
 * ({@code NG5}).
 *
 * @since 4.13.2.25
 */
final class FlatCstActionLoweringHelper {

	private static final String HYBRID_CLASS = "org.antlr.v4.runtime.tree.flat.FlatCstHybridSupport";
	private static final String BRIDGE_CLASS = "org.antlr.v4.runtime.RuntimeTreeSupport";

	private static final String[] RESERVED_LOCALS = {
		"_fc", "_inv", "_p", "_la", "_alt", "_recMark", "_sp", "_spBase", "_prevCtx"
	};

	private FlatCstActionLoweringHelper() {
	}

	static boolean validateModelOps(List<? extends SrcOp> ops,
									Set<String> localAndArgNames,
									Set<String> singleTokenLabels,
									Set<String> forbiddenLabels,
									Set<String> usedRoOut)
	{
		if (ops == null) {
			return true;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			if (!validateOneOp(ops.get(i), localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)) {
				return false;
			}
		}
		return true;
	}

	private static boolean validateOneOp(SrcOp op,
										 Set<String> localAndArgNames,
										 Set<String> singleTokenLabels,
										 Set<String> forbiddenLabels,
										 Set<String> usedRoOut)
	{
		if (op == null) {
			return true;
		}
		if (op.getClass() == Action.class) {
			return FlatCstOpEmitter.isSkippedFlatOp(op)
				|| validateAction((Action) op, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
		}
		if (op instanceof InvokeRule) {
			InvokeRule ir = (InvokeRule) op;
			return ir.argExprsChunks == null
				|| validateChunks(ir.argExprsChunks, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
		}
		if (op instanceof InlineOpGroup) {
			return validateModelOps(((InlineOpGroup) op).ops,
				localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
		}
		if (op instanceof CodeBlockForAlt) {
			CodeBlockForAlt blk = (CodeBlockForAlt) op;
			return validateModelOps(blk.preamble, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)
				&& validateModelOps(blk.ops, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
		}
		if (op instanceof Choice) {
			return validateChoiceOp((Choice) op, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
		}
		return true;
	}

	private static boolean validateChoiceOp(Choice c,
											Set<String> localAndArgNames,
											Set<String> singleTokenLabels,
											Set<String> forbiddenLabels,
											Set<String> usedRoOut)
	{
		if (!validateModelOps(c.preamble, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)) {
			return false;
		}
		if (c instanceof LL1AltBlock) {
			CodeBlockForAlt def = ((LL1AltBlock) c).defaultArmAlt;
			if (def != null && !validateModelOps(def.ops, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)) {
				return false;
			}
		}
		if (c.alts != null) {
			for (int a = 0, an = c.alts.size(); a < an; a++) {
				CodeBlockForAlt alt = c.alts.get(a);
				if (alt != null
						&& (!validateModelOps(alt.preamble, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)
							|| !validateModelOps(alt.ops, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut))) {
					return false;
				}
			}
		}
		return true;
	}

	static boolean validateAction(Action act,
								  Set<String> localAndArgNames,
								  Set<String> singleTokenLabels,
								  Set<String> forbiddenLabels,
								  Set<String> usedRoOut)
	{
		if (act == null || act.chunks == null || act.chunks.isEmpty()) {
			return true;
		}
		return validateChunks(act.chunks, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut);
	}

	static boolean validateChunks(List<ActionChunk> chunks,
								  Set<String> localAndArgNames,
								  Set<String> singleTokenLabels,
								  Set<String> forbiddenLabels,
								  Set<String> usedRoOut)
	{
		for (int i = 0, n = chunks.size(); i < n; i++) {
			ActionChunk ch = chunks.get(i);
			if (ch == null || ch instanceof DirectJavaTemplateText || ch instanceof ActionTemplate) {
				continue;
			}
			if (ch instanceof ActionText) {
				String t = ((ActionText) ch).text;
				if (t != null && !t.isEmpty()
						&& (JavaIdentifierScanner.containsIdentifier(t, "return")
							|| JavaIdentifierScanner.referencesParserContext(t, true)
							|| containsAnyReserved(t)
							|| referencesAny(t, forbiddenLabels))) {
					return false;
				}
			}
			else if (ch instanceof LocalRef) {
				if (!localAndArgNames.contains(((LocalRef) ch).name)) {
					return false;
				}
			}
			else if (ch instanceof ArgRef) {
				if (!localAndArgNames.contains(((ArgRef) ch).name)) {
					return false;
				}
			}
			else if (ch instanceof SetAttr) {
				SetAttr sa = (SetAttr) ch;
				if (!localAndArgNames.contains(sa.name)
						|| !validateChunks(sa.rhsChunks, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoOut)) {
					return false;
				}
			}
			else if (ch instanceof TokenPropertyRef_type) {
				String lbl = ((TokenPropertyRef_type) ch).label;
				if (!singleTokenLabels.contains(lbl)) {
					return false;
				}
				usedRoOut.add(lbl);
			}
			else if (ch instanceof TokenPropertyRef_text) {
				String lbl = ((TokenPropertyRef_text) ch).label;
				if (!singleTokenLabels.contains(lbl)) {
					return false;
				}
				usedRoOut.add(lbl);
			}
			else if (ch instanceof TokenPropertyRef_index) {
				String lbl = ((TokenPropertyRef_index) ch).label;
				if (!singleTokenLabels.contains(lbl)) {
					return false;
				}
				usedRoOut.add(lbl);
			}
			else {
				return false;
			}
		}
		return true;
	}

	/**
	 * Emits flat-CST action chunks translating {@link LocalRef}/{@link ArgRef}/{@link SetAttr}
	 * onto JVM locals and read-only token properties onto {@code FlatCstHybridSupport}.
	 */
	static void emitFlatChunks(DirectJavaWriter w, List<ActionChunk> chunks) throws IOException {
		if (chunks == null) {
			return;
		}
		for (int i = 0, n = chunks.size(); i < n; i++) {
			ActionChunk ch = chunks.get(i);
			if (ch == null || ch instanceof DirectJavaTemplateText || ch instanceof ActionTemplate) {
				continue;
			}
			if (ch instanceof ActionText) {
				w.w(((ActionText) ch).text);
			}
			else if (ch instanceof LocalRef) {
				w.s(((LocalRef) ch).name);
			}
			else if (ch instanceof ArgRef) {
				w.s(((ArgRef) ch).name);
			}
			else if (ch instanceof SetAttr) {
				SetAttr sa = (SetAttr) ch;
				w.s(sa.name).s(" = ");
				emitFlatChunks(w, sa.rhsChunks);
				w.c(';');
			}
			else if (ch instanceof TokenPropertyRef_type) {
				String lbl = ((TokenPropertyRef_type) ch).label;
				w.s("(_lbl_").s(lbl).s(">=0?").s(HYBRID_CLASS).s(".nodeTokenType(_fc, _lbl_").s(lbl).s("):0)");
			}
			else if (ch instanceof TokenPropertyRef_text) {
				String lbl = ((TokenPropertyRef_text) ch).label;
				w.s("(_lbl_").s(lbl).s(">=0?").s(HYBRID_CLASS).s(".nodeTokenText(_fc, _lbl_").s(lbl).s("):null)");
			}
			else if (ch instanceof TokenPropertyRef_index) {
				String lbl = ((TokenPropertyRef_index) ch).label;
				w.s("(_lbl_").s(lbl).s(">=0?").s(HYBRID_CLASS).s(".nodeTokenIndex(_fc, _lbl_").s(lbl).s("):0)");
			}
			else {
				throw UnsupportedFlatOp.INSTANCE;
			}
		}
	}

	static void emitHybridIslandCall(DirectJavaWriter w, String calleeName, int stateNumber) throws IOException {
		w.s("{ ParserRuleContext _sp = _fc.materializeActiveSpine(); int _spBase = _sp.getChildCount(); ")
			.s("ParserRuleContext _prevCtx = _ctx; _ctx = _sp; setState(").i(stateNumber).s("); ")
			.s("try { ").s(HYBRID_CLASS).s(".spliceSubtree(_fc, ").s(calleeName).s("()); } ")
			.s("finally { ").s(BRIDGE_CLASS).s(".drainSpineErrors(_sp, _spBase, _fc); _ctx = _prevCtx; } }");
	}

	static void emitLabelCaptureIfNeeded(DirectJavaWriter w,
										 FlatCstRuleEmitter.EmitContext ctx,
										 LabeledOp op) throws IOException {
		if (ctx.readOnlyTokenLabels == null || ctx.readOnlyTokenLabels.isEmpty() || op == null) {
			return;
		}
		List<Decl> lbls = op.getLabels();
		if (lbls == null || lbls.isEmpty()) {
			return;
		}
		for (int i = 0, n = lbls.size(); i < n; i++) {
			String name = lbls.get(i).name;
			if (ctx.readOnlyTokenLabels.contains(name)) {
				w.s(" _lbl_").s(name).s(" = ").s(HYBRID_CLASS).s(".lastAppendedNodeIndex(_fc);");
			}
		}
	}

	static boolean isReservedLocal(String name) {
		if (name.startsWith("_lbl_")) {
			return true;
		}
		for (int i = 0; i < RESERVED_LOCALS.length; i++) {
			if (RESERVED_LOCALS[i].equals(name)) {
				return true;
			}
		}
		return false;
	}

	static boolean containsAnyReserved(String text) {
		if (text.contains("_lbl_")) {
			return true;
		}
		for (int i = 0; i < RESERVED_LOCALS.length; i++) {
			if (JavaIdentifierScanner.containsIdentifier(text, RESERVED_LOCALS[i])) {
				return true;
			}
		}
		return false;
	}

	static boolean referencesAny(String text, Set<String> names) {
		for (String name : names) {
			if (JavaIdentifierScanner.containsIdentifier(text, name)) {
				return true;
			}
		}
		return false;
	}

	static boolean hasUnsafeElementOption(GrammarAST node, Set<String> forbiddenLabels) {
		if (node instanceof GrammarASTWithOptions) {
			for (GrammarAST optVal : ((GrammarASTWithOptions) node).getOptions().values()) {
				String text = optVal != null ? optVal.getText() : null;
				if (text != null && (text.indexOf('$') >= 0
						|| JavaIdentifierScanner.referencesParserContext(text, true)
						|| containsAnyReserved(text)
						|| referencesAny(text, forbiddenLabels))) {
					return true;
				}
			}
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			Object ch = node.getChild(i);
			if (ch instanceof GrammarAST && hasUnsafeElementOption((GrammarAST) ch, forbiddenLabels)) {
				return true;
			}
		}
		return false;
	}
}
