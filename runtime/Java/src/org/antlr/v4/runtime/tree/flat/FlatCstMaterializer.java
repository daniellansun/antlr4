/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.util.Arrays;

/**
 * Package-private iterative materializer, rule-span resolver, and LISP
 * formatter for {@link FlatCst}. Uses explicit primitive stacks rather than
 * JVM recursion so deeply nested trees never trigger {@link StackOverflowError}.
 */
final class FlatCstMaterializer {

	private static final class MaterializedRuleContext extends ParserRuleContext {
		private final int ruleIndex;

		MaterializedRuleContext(int ruleIndex, @Nullable ParserRuleContext parent) {
			super(parent, -1);
			this.ruleIndex = ruleIndex;
		}

		/**
		 * Returns the rule index stored for this materialized context.
		 *
		 * @return the rule index
		 * @since 4.13.2.25
		 */
		@Override
		public int getRuleIndex() {
			return ruleIndex;
		}
	}

	private FlatCstMaterializer() {
	}

	@Nullable
	static ParserRuleContext materialize(@NotNull FlatCst cst) {
		int root = cst.rootIndex;
		if (root == FlatCst.NONE || cst.kindAndPayload.length == 0) {
			return null;
		}
		if (!cst.isRule(root)) {
			throw new IllegalStateException("FlatCst root node is not a rule node: " + root);
		}
		TokenStream tokens = cst.tokens;
		MaterializedRuleContext rootCtx = new MaterializedRuleContext(cst.getRuleIndex(root), null);

		int cap = 64;
		int[] nodeStack = new int[cap];
		int[] nextChildStack = new int[cap];
		MaterializedRuleContext[] ctxStack = new MaterializedRuleContext[cap];
		int sp = 0;
		nodeStack[0] = root;
		nextChildStack[0] = cst.firstChild[root];
		ctxStack[0] = rootCtx;

		while (sp >= 0) {
			int child = nextChildStack[sp];
			if (child != FlatCst.NONE) {
				nextChildStack[sp] = cst.nextSibling[child];
				MaterializedRuleContext parentCtx = ctxStack[sp];
				int kind = cst.getKind(child);
				if (kind == FlatCst.KIND_RULE) {
					MaterializedRuleContext childCtx =
						new MaterializedRuleContext(cst.getRuleIndex(child), parentCtx);
					parentCtx.addChild(childCtx);
					sp++;
					if (sp == cap) {
						cap <<= 1;
						nodeStack = Arrays.copyOf(nodeStack, cap);
						nextChildStack = Arrays.copyOf(nextChildStack, cap);
						ctxStack = Arrays.copyOf(ctxStack, cap);
					}
					nodeStack[sp] = child;
					nextChildStack[sp] = cst.firstChild[child];
					ctxStack[sp] = childCtx;
				}
				else if (kind == FlatCst.KIND_TERMINAL) {
					Token tok = cst.getToken(child);
					parentCtx.addChild(new TerminalNodeImpl(tok, parentCtx));
				}
				else {
					Token tok = cst.getToken(child);
					parentCtx.addErrorNode(new ErrorNodeImpl(tok));
				}
			}
			else {
				int node = nodeStack[sp];
				MaterializedRuleContext ctx = ctxStack[sp];
				applyStartStop(cst, tokens, node, ctx);
				ctxStack[sp] = null;
				sp--;
			}
		}
		return rootCtx;
	}

	private static void applyStartStop(@NotNull FlatCst cst,
									   @Nullable TokenStream tokens,
									   int node,
									   @NotNull MaterializedRuleContext ctx)
	{
		int slot = cst.findSparseSpanSlot(node);
		if (slot >= 0) {
			int startIdx = cst.sparseStartTok[slot];
			int stopIdx = cst.sparseStopTok[slot];
			ctx.start = (tokens != null && startIdx >= 0) ? tokens.get(startIdx) : null;
			ctx.stop = (tokens != null && stopIdx >= 0) ? tokens.get(stopIdx) : null;
			return;
		}
		int childCount = ctx.getChildCount();
		if (childCount > 0) {
			ctx.start = extractFirstToken(ctx.getChild(0));
			ctx.stop = extractLastToken(ctx.getChild(childCount - 1));
		}
	}

	@Nullable
	private static Token extractFirstToken(@NotNull ParseTree child) {
		if (child instanceof TerminalNode) {
			return ((TerminalNode) child).getSymbol();
		}
		if (child instanceof ParserRuleContext) {
			return ((ParserRuleContext) child).start;
		}
		return null;
	}

	@Nullable
	private static Token extractLastToken(@NotNull ParseTree child) {
		if (child instanceof TerminalNode) {
			return ((TerminalNode) child).getSymbol();
		}
		if (child instanceof ParserRuleContext) {
			return ((ParserRuleContext) child).stop;
		}
		return null;
	}

	static int resolveRuleStartTokenIndex(@NotNull FlatCst cst, int nodeIndex) {
		if (!cst.isRule(nodeIndex)) {
			return cst.getTokenIndex(nodeIndex);
		}
		int cur = nodeIndex;
		while (true) {
			int slot = cst.findSparseSpanSlot(cur);
			if (slot >= 0) {
				return cst.sparseStartTok[slot];
			}
			int first = cst.firstChild[cur];
			if (first == FlatCst.NONE) {
				return FlatCst.NONE;
			}
			if (!cst.isRule(first)) {
				return cst.getTokenIndex(first);
			}
			cur = first;
		}
	}

	static int resolveRuleStopTokenIndex(@NotNull FlatCst cst, int nodeIndex) {
		if (!cst.isRule(nodeIndex)) {
			return cst.getTokenIndex(nodeIndex);
		}
		int cur = nodeIndex;
		while (true) {
			int slot = cst.findSparseSpanSlot(cur);
			if (slot >= 0) {
				return cst.sparseStopTok[slot];
			}
			int child = cst.firstChild[cur];
			if (child == FlatCst.NONE) {
				return FlatCst.NONE;
			}
			int last = child;
			while (cst.nextSibling[last] != FlatCst.NONE) {
				last = cst.nextSibling[last];
			}
			if (!cst.isRule(last)) {
				return cst.getTokenIndex(last);
			}
			cur = last;
		}
	}

	@NotNull
	static String getRuleText(@NotNull FlatCst cst, int ruleNode) {
		int first = cst.firstChild[ruleNode];
		if (first == FlatCst.NONE) {
			return "";
		}
		if (cst.nextSibling[first] == FlatCst.NONE && !cst.isRule(first)) {
			Token t = cst.getToken(first);
			String s = t != null ? t.getText() : null;
			return s != null ? s : "null";
		}
		StringBuilder sb = new StringBuilder();
		int cap = 32;
		int[] stack = new int[cap];
		int sp = 0;
		stack[0] = first;
		while (sp >= 0) {
			int n = stack[sp];
			int sib = cst.nextSibling[n];
			if (sib != FlatCst.NONE) {
				stack[sp] = sib;
			}
			else {
				sp--;
			}
			if (cst.isRule(n)) {
				int fc = cst.firstChild[n];
				if (fc != FlatCst.NONE) {
					sp++;
					if (sp == cap) {
						cap <<= 1;
						stack = Arrays.copyOf(stack, cap);
					}
					stack[sp] = fc;
				}
			}
			else {
				Token t = cst.getToken(n);
				String s = t != null ? t.getText() : null;
				sb.append(s != null ? s : "null");
			}
		}
		return sb.toString();
	}

	@NotNull
	static String toStringTree(@NotNull FlatCst cst) {
		int root = cst.rootIndex;
		if (root == FlatCst.NONE || cst.kindAndPayload.length == 0) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		int cap = 64;
		int[] nextChildStack = new int[cap];
		int sp = 0;

		if (cst.firstChild[root] == FlatCst.NONE) {
			return Utils.escapeWhitespace(nodeLabel(cst, root), false);
		}
		sb.append('(').append(Utils.escapeWhitespace(nodeLabel(cst, root), false));
		nextChildStack[0] = cst.firstChild[root];

		while (sp >= 0) {
			int child = nextChildStack[sp];
			if (child != FlatCst.NONE) {
				nextChildStack[sp] = cst.nextSibling[child];
				sb.append(' ');
				if (cst.firstChild[child] == FlatCst.NONE) {
					sb.append(Utils.escapeWhitespace(nodeLabel(cst, child), false));
				}
				else {
					sb.append('(').append(Utils.escapeWhitespace(nodeLabel(cst, child), false));
					sp++;
					if (sp == cap) {
						cap <<= 1;
						nextChildStack = Arrays.copyOf(nextChildStack, cap);
					}
					nextChildStack[sp] = cst.firstChild[child];
				}
			}
			else {
				sb.append(')');
				sp--;
			}
		}
		return sb.toString();
	}

	@NotNull
	private static String nodeLabel(@NotNull FlatCst cst, int node) {
		if (cst.isRule(node)) {
			int ruleIdx = cst.getRuleIndex(node);
			String[] names = cst.ruleNames;
			if (names != null && ruleIdx >= 0 && ruleIdx < names.length) {
				return names[ruleIdx];
			}
			return "rule#" + ruleIdx;
		}
		Token t = cst.getToken(node);
		if (t == null) {
			return "<null>";
		}
		if (t.getType() == Token.EOF) {
			return "<EOF>";
		}
		String text = t.getText();
		return text != null ? text : "<null>";
	}
}
