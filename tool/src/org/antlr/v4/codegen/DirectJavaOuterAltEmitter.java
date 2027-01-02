/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.Parser;

import java.io.IOException;

/**
 * Single-author Java emitter for {@link CodeBlockForOuterMostAlt} (all 12
 * outermost-alternative entry strategies) and {@link CodeBlockForAlt} blocks.
 */
final class DirectJavaOuterAltEmitter {
	private DirectJavaOuterAltEmitter() {
	}

	/**
	 * Writes an outermost alternative using the direct emitter.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param b outermost alternative
	 * @param tokenLabelType token type name
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitCodeBlockForOuterMostAlt(DirectJavaWriter w, Parser parser, CodeBlockForOuterMostAlt b,
											 String tokenLabelType) throws IOException
	{
		emitCodeBlockForOuterMostAlt(w, parser, b, tokenLabelType, null);
	}

	/**
	 * Writes an outermost alternative, delegating to {@code children} when present.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param b outermost alternative
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitCodeBlockForOuterMostAlt(DirectJavaWriter w, Parser parser, CodeBlockForOuterMostAlt b,
											 String tokenLabelType, JavaChildEmitter children) throws IOException
	{
		String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
		CodeBlockForOuterMostAlt.OuterAltEntryKind kind =
			b.entryKind != null ? b.entryKind : CodeBlockForOuterMostAlt.OuterAltEntryKind.STANDARD;
		String capAlt = b.altLabel != null ? DirectJavaWriter.capitalize(b.altLabel) : null;
		if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.MERGED_ALT1
				|| kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.HOISTED_ALT) {
			// Merged into _enter1(...) or hoisted before switch (_alt); no outer-alt prologue needed.
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.STANDARD) {
			if (capAlt != null) {
				w.s("_localctx = new ").s(ctxPrefix).s(capAlt).ln("Context(_localctx);");
			}
			w.s("enterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DIRECT_INIT) {
			if (b.directInitHasListener) {
				w.s("if (!(_localctx instanceof ").s(ctxPrefix).s(capAlt)
					.s("Context)) _localctx = new ").s(ctxPrefix).s(capAlt).ln("Context(_localctx);");
			}
			w.s("enterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_SYNC_FUSED) {
			w.s("_localctx = _enterDeferredSyncAlt(_localctx, new ").s(ctxPrefix).s(capAlt)
				.s("Context(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_ALT_FUSED) {
			w.s("_localctx = _enterDeferredAlt(_localctx, new ").s(ctxPrefix).s(capAlt)
				.s("Context(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_LEFT_REC) {
			w.s("if (_localctx != null) enterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_ALT_LABELED_TERNARY) {
			w.s("_localctx = _localctx == null ? _enterDeferredAlt(new ").s(ctxPrefix).s(capAlt)
				.s("Context(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum)
				.s(") : _swapOuterAlt(new ").s(ctxPrefix).s(capAlt).s("Context(_localctx), ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_ALT_LABELED) {
			w.ln("if (_localctx == null) {").s("\t_localctx = _enterDeferredAlt(new ").s(ctxPrefix).s(capAlt)
				.s("Context(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum).ln(");")
				.ln("}").ln("else {").s("\t_localctx = _swapOuterAlt(new ").s(ctxPrefix).s(capAlt)
				.s("Context(_localctx), ").i(b.alt.altNum).ln(");").ln("}");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_ALT_BASE) {
			w.ln("if (_localctx == null) {").s("\t_localctx = _enterDeferredAlt(new ").s(ctxPrefix)
				.s(b.deferredRule.ctxType).s("(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum).ln(");")
				.ln("}").ln("else {").s("\tenterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");").ln("}");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_SYNC_LABELED_FUSED) {
			w.s("_localctx = _localctx == null ? _enterDeferredSyncAlt(null, new ").s(ctxPrefix).s(capAlt)
				.s("Context(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum)
				.s(") : _swapOuterAlt(new ").s(ctxPrefix).s(capAlt).s("Context(_localctx), ").i(b.alt.altNum).ln(");");
		}
		else if (kind == CodeBlockForOuterMostAlt.OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED) {
			w.s("if (_localctx == null) _localctx = _enterDeferredSyncAlt(null, new ").s(ctxPrefix)
				.s(b.deferredRule.ctxType).s("(_ctx, _parentState), ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).s(", ").i(b.alt.altNum)
				.s("); else enterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");");
		}
		else {
			// DEFERRED_SYNC_LEGACY
			w.ln("if (_localctx == null) {").s("\t_localctx = new ").s(ctxPrefix)
				.s(capAlt != null ? (capAlt + "Context") : b.deferredRule.ctxType).ln("(_ctx, _parentState);")
				.s("\t_enterDeferred(_localctx, ").i(b.deferredRule.startState.stateNumber)
				.s(", RULE_").s(b.deferredRule.name).s(", ").i(b.deferredStateNumber).ln(");").c('}');
			if (capAlt != null) {
				w.ln(" else {").s("\t_localctx = new ").s(ctxPrefix).s(capAlt).ln("Context(_localctx);").c('}');
			}
			w.nl().s("enterOuterAlt(_localctx, ").i(b.alt.altNum).ln(");");
		}
		emitCodeBlockForAlt(w, parser, b, tokenLabelType, children);
	}

	/**
	 * Writes a nested alternative using the direct emitter.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param blk alternative block
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitCodeBlockForAlt(DirectJavaWriter w, Parser parser, CodeBlockForAlt blk, String tokenLabelType)
			throws IOException {
		emitCodeBlockForAlt(w, parser, blk, tokenLabelType, null);
	}

	/**
	 * Writes a nested alternative, delegating to {@code children} when present.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param blk alternative block
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitCodeBlockForAlt(DirectJavaWriter w, Parser parser, CodeBlockForAlt blk,
									String tokenLabelType, JavaChildEmitter children) throws IOException {
		boolean hasLocals = blk.locals != null && !blk.locals.isEmpty();
		boolean hasPreamble = blk.preamble != null && !blk.preamble.isEmpty();
		boolean hasOps = blk.ops != null && !blk.ops.isEmpty();
		if (blk.omitBraces && !hasLocals) {
			if (hasPreamble) {
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", blk.preamble, true, children);
				w.nl();
			}
			if (hasOps) {
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "ops", blk.ops, true, children);
			}
		}
		else {
			w.ln("{");
			if (hasLocals) {
				DirectJavaStructEmitter.emitDeclList(w, "locals", blk.locals, "\n", parser, tokenLabelType, children);
				w.nl();
			}
			if (hasPreamble) {
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "preamble", blk.preamble, true, children);
				w.nl();
			}
			if (hasOps) {
				DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "ops", blk.ops, true, children);
				w.nl();
			}
			w.c('}');
		}
	}
}
