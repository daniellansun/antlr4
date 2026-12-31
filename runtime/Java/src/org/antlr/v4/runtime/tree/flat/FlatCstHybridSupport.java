/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.Arrays;

/**
 * Runtime support helpers for expanded {@code -flat-cst} codegen ({@code NG5}):
 * zero-allocation read-only token-label queries over {@link FlatCstBuilder}
 * (including synthetic missing tokens) and iterative explicit-stack splicing of
 * hybrid-island {@link ParserRuleContext} subtrees into {@link FlatCstBuilder}.
 *
 * @since 4.13.2.25
 */
public final class FlatCstHybridSupport {

	private FlatCstHybridSupport() {
	}

	/**
	 * Returns the index of the most recently appended node in {@code builder},
	 * or {@link FlatCst#NONE} if empty.
	 *
	 * @param builder active flat CST builder
	 * @return last appended node index, or {@link FlatCst#NONE}
	 * @since 4.13.2.25
	 */
	public static int lastAppendedNodeIndex(@NotNull FlatCstBuilder builder) {
		return builder.nodeCount - 1;
	}

	/**
	 * Returns the token type of a leaf node recorded in {@code builder}
	 * (resolving {@link FlatCst#KIND_SYNTHETIC} missing tokens cleanly), or
	 * {@link Token#INVALID_TYPE} if {@code nodeIndex} is out of bounds or not a leaf.
	 *
	 * @param builder active flat CST builder
	 * @param nodeIndex recorded leaf node index
	 * @return leaf token type, or {@link Token#INVALID_TYPE}
	 * @since 4.13.2.25
	 */
	public static int nodeTokenType(@NotNull FlatCstBuilder builder, int nodeIndex) {
		if (nodeIndex < 0 || nodeIndex >= builder.nodeCount) {
			return Token.INVALID_TYPE;
		}
		int kp = builder.kindAndPayload[nodeIndex];
		int kind = kp >>> FlatCst.KIND_SHIFT;
		int payload = kp & FlatCst.PAYLOAD_MASK;
		if (kind == FlatCst.KIND_SYNTHETIC) {
			Token t = payload < builder.syntheticCount ? builder.syntheticTokens[payload] : null;
			return t != null ? t.getType() : Token.INVALID_TYPE;
		}
		if ((kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) && builder.tokens != null) {
			return FlatCstParserSupport.tokenTypeAt(builder.tokens, payload);
		}
		return Token.INVALID_TYPE;
	}

	/**
	 * Returns the text of a leaf node recorded in {@code builder} (resolving
	 * {@link FlatCst#KIND_SYNTHETIC} missing tokens cleanly), or {@code null}
	 * if absent.
	 *
	 * @param builder active flat CST builder
	 * @param nodeIndex recorded leaf node index
	 * @return leaf token text, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static String nodeTokenText(@NotNull FlatCstBuilder builder, int nodeIndex) {
		Token t = nodeToken(builder, nodeIndex);
		return t != null ? t.getText() : null;
	}

	/**
	 * Returns the token stream index of a leaf node recorded in {@code builder}
	 * (returning {@code -1} for synthetic missing tokens or absent nodes).
	 *
	 * @param builder active flat CST builder
	 * @param nodeIndex recorded leaf node index
	 * @return token stream index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int nodeTokenIndex(@NotNull FlatCstBuilder builder, int nodeIndex) {
		if (nodeIndex < 0 || nodeIndex >= builder.nodeCount) {
			return -1;
		}
		int kp = builder.kindAndPayload[nodeIndex];
		int kind = kp >>> FlatCst.KIND_SHIFT;
		if (kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) {
			return kp & FlatCst.PAYLOAD_MASK;
		}
		return -1;
	}

	@Nullable
	private static Token nodeToken(@NotNull FlatCstBuilder builder, int nodeIndex) {
		if (nodeIndex < 0 || nodeIndex >= builder.nodeCount) {
			return null;
		}
		int kp = builder.kindAndPayload[nodeIndex];
		int kind = kp >>> FlatCst.KIND_SHIFT;
		int payload = kp & FlatCst.PAYLOAD_MASK;
		if (kind == FlatCst.KIND_SYNTHETIC) {
			return payload < builder.syntheticCount ? builder.syntheticTokens[payload] : null;
		}
		if ((kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) && builder.tokens != null) {
			return builder.tokens.get(payload);
		}
		return null;
	}

	/**
	 * Iteratively splices a standard {@link ParserRuleContext} subtree produced
	 * by a parent-safe hybrid island rule into {@code builder} using an explicit
	 * heap stack (zero JVM recursion / zero {@link StackOverflowError}).
	 *
	 * @param builder target flat CST builder
	 * @param subtree root context returned by the bridged standard rule, or {@code null}
	 * @since 4.13.2.25
	 */
	public static void spliceSubtree(@NotNull FlatCstBuilder builder, @Nullable ParserRuleContext subtree) {
		if (subtree == null) {
			return;
		}
		int cap = 32;
		ParserRuleContext[] ctxStack = new ParserRuleContext[cap];
		int[] childIdxStack = new int[cap];

		enterRuleContext(builder, subtree);
		ctxStack[0] = subtree;
		childIdxStack[0] = 0;
		int sp = 1;

		while (sp > 0) {
			ParserRuleContext cur = ctxStack[sp - 1];
			int ci = childIdxStack[sp - 1];
			int cc = cur.getChildCount();
			if (ci >= cc) {
				builder.exitRule();
				ctxStack[sp - 1] = null;
				sp--;
				continue;
			}
			childIdxStack[sp - 1] = ci + 1;
			ParseTree child = cur.getChild(ci);
			if (child instanceof ParserRuleContext) {
				ParserRuleContext prc = (ParserRuleContext) child;
				enterRuleContext(builder, prc);
				if (sp == cap) {
					cap <<= 1;
					ctxStack = Arrays.copyOf(ctxStack, cap);
					childIdxStack = Arrays.copyOf(childIdxStack, cap);
				}
				ctxStack[sp] = prc;
				childIdxStack[sp] = 0;
				sp++;
			}
			else if (child instanceof ErrorNode) {
				Token tok = ((ErrorNode) child).getSymbol();
				if (tok != null) {
					int idx = tok.getTokenIndex();
					if (idx >= 0) {
						builder.addErrorToken(idx);
					}
					else {
						builder.addMissingToken(tok);
					}
				}
			}
			else if (child instanceof TerminalNode) {
				Token tok = ((TerminalNode) child).getSymbol();
				if (tok != null) {
					int idx = tok.getTokenIndex();
					if (idx >= 0) {
						builder.addToken(idx);
					}
					else {
						builder.addMissingToken(tok);
					}
				}
			}
		}
	}

	private static void enterRuleContext(@NotNull FlatCstBuilder builder, @NotNull ParserRuleContext ctx) {
		int ruleIdx = ctx.getRuleIndex();
		if (ruleIdx < 0) {
			ruleIdx = 0;
		}
		int startState = ctx.invokingState;
		if (builder.parser != null) {
			org.antlr.v4.runtime.atn.ATN atn = builder.parser.getATN();
			if (atn != null && atn.ruleToStartState != null
					&& ruleIdx < atn.ruleToStartState.length && atn.ruleToStartState[ruleIdx] != null) {
				startState = atn.ruleToStartState[ruleIdx].stateNumber;
			}
		}
		int altNum = ctx.getAltNumber();
		if (altNum > 0) {
			builder.enterRule(ruleIdx, altNum, startState, ctx.invokingState);
		}
		else {
			builder.enterRule(ruleIdx, startState, ctx.invokingState);
		}
	}
}
