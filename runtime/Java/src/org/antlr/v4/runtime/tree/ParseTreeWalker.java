/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.ParserRuleContext;

import java.util.Arrays;

/**
 * Traverses a {@link ParseTree} in depth-first order, firing listener callbacks
 * on {@link ParseTreeListener}.
 *
 * <p>Uses bounded single-frame recursion (up to depth {@code 64})
 * with class-first node dispatch for zero-allocation traversal of typical trees,
 * seamlessly spilling to an iterative heap stack for deeper subtrees to prevent
 * {@link StackOverflowError} even under small thread stacks ({@code -Xss256k}).</p>
 *
 * <p><strong>Concurrent read contract:</strong> Walking an unmaterialized parse
 * tree concurrently from multiple threads is unsafe because lazy
 * {@link TerminalNodeImpl} materialization writes back into child lists; call
 * {@link ParserRuleContext#materializeAll()} prior to safe publication when
 * sharing a parse tree across threads.</p>
 */
public class ParseTreeWalker {
	/**
	 * Shared walker. The instance has no mutable fields.
	 */
	public static final ParseTreeWalker DEFAULT = new ParseTreeWalker();

	/**
	 * Maximum native-stack recursion depth before spilling to iterative traversal.
	 * Sized to leave generous stack headroom even under {@code -Xss256k}.
	 */
	private static final int MAX_RECURSION_DEPTH = 64;

	/**
	 * Performs a depth-first walk of the given parse tree starting at {@code t}.
	 * On each rule node, {@link #enterRule} is invoked before descending into
	 * its children and {@link #exitRule} is invoked after all children have been
	 * visited.
	 *
	 * @param listener The listener used by the walker to process grammar rules
	 * @param t The parse tree to be walked on
	 */
	public void walk(ParseTreeListener listener, ParseTree t) {
		if (t == null) {
			return;
		}
		if (t instanceof ParserRuleContext) {
			walkRuleContext(listener, (ParserRuleContext) t, 0);
			return;
		}
		if (t.getClass() == TerminalNodeImpl.class) {
			listener.visitTerminal((TerminalNodeImpl) t);
			return;
		}
		walkNonStandard(listener, t, 0);
	}

	private void walkRuleContext(ParseTreeListener listener, ParserRuleContext ctx, int depth) {
		if (depth >= MAX_RECURSION_DEPTH) {
			if (this.getClass() == ParseTreeWalker.class) {
				ctx._walkSubtree(listener);
			}
			else {
				walkIterative(listener, ctx);
			}
			return;
		}
		enterRule(listener, ctx);
		if (ctx.getChildCount() == 0) {
			exitRule(listener, ctx);
			return;
		}
		ParseTree c0 = ctx.getChild(0);
		if (c0 == null) {
			exitRule(listener, ctx);
			return;
		}
		int nextDepth = depth + 1;
		if (c0 instanceof ParserRuleContext) {
			walkRuleContext(listener, (ParserRuleContext) c0, nextDepth);
		}
		else if (c0.getClass() == TerminalNodeImpl.class) {
			listener.visitTerminal((TerminalNodeImpl) c0);
		}
		else {
			walkNonStandard(listener, c0, nextDepth);
		}
		for (int i = 1; i < ctx.getChildCount(); i++) {
			ParseTree child = ctx.getChild(i);
			if (child == null) {
				break;
			}
			if (child instanceof ParserRuleContext) {
				walkRuleContext(listener, (ParserRuleContext) child, nextDepth);
			}
			else if (child.getClass() == TerminalNodeImpl.class) {
				listener.visitTerminal((TerminalNodeImpl) child);
			}
			else {
				walkNonStandard(listener, child, nextDepth);
			}
		}
		exitRule(listener, ctx);
	}

	private void walkNonStandard(ParseTreeListener listener, ParseTree t, int depth) {
		// ErrorNode MUST be tested strictly before TerminalNode (ErrorNodeImpl extends TerminalNodeImpl).
		if (t instanceof ErrorNode) {
			listener.visitErrorNode((ErrorNode) t);
			return;
		}
		if (t instanceof TerminalNode) {
			listener.visitTerminal((TerminalNode) t);
			return;
		}
		if (depth >= MAX_RECURSION_DEPTH) {
			walkIterative(listener, t);
			return;
		}
		RuleNode r = (RuleNode) t;
		enterRule(listener, r);
		int nextDepth = depth + 1;
		for (int i = 0; i < r.getChildCount(); i++) {
			ParseTree child = r.getChild(i);
			if (child == null) {
				break;
			}
			if (child instanceof ParserRuleContext) {
				walkRuleContext(listener, (ParserRuleContext) child, nextDepth);
			}
			else if (child.getClass() == TerminalNodeImpl.class) {
				listener.visitTerminal((TerminalNodeImpl) child);
			}
			else {
				walkNonStandard(listener, child, nextDepth);
			}
		}
		exitRule(listener, r);
	}

	/**
	 * Iterative heap-stack traversal used both when recursion reaches
	 * {@link #MAX_RECURSION_DEPTH} and by {@link IterativeParseTreeWalker}.
	 */
	final void walkIterative(ParseTreeListener listener, ParseTree root) {
		if (root == null || visitLeaf(listener, root)) {
			return;
		}
		RuleNode[] nodeStack = new RuleNode[64];
		int[] indexStack = new int[64];
		int top = 0;
		RuleNode current = (RuleNode) root;
		enterRule(listener, current);
		int nextChild = 0;
		while (true) {
			ParseTree child = nextChildOrNull(current, nextChild);
			if (child != null) {
				nextChild++;
				if (visitLeaf(listener, child)) {
					continue;
				}
				if (top == nodeStack.length) {
					int newCap = nodeStack.length << 1;
					nodeStack = Arrays.copyOf(nodeStack, newCap);
					indexStack = Arrays.copyOf(indexStack, newCap);
				}
				nodeStack[top] = current;
				indexStack[top] = nextChild;
				top++;
				current = (RuleNode) child;
				enterRule(listener, current);
				nextChild = 0;
				continue;
			}
			exitRule(listener, current);
			if (top == 0) {
				return;
			}
			top--;
			current = nodeStack[top];
			nodeStack[top] = null;
			nextChild = indexStack[top];
		}
	}

	private static ParseTree nextChildOrNull(RuleNode node, int index) {
		return index < node.getChildCount() ? node.getChild(index) : null;
	}

	private static boolean visitLeaf(ParseTreeListener listener, ParseTree node) {
		if (node instanceof ParserRuleContext) {
			return false;
		}
		if (node.getClass() == TerminalNodeImpl.class) {
			listener.visitTerminal((TerminalNodeImpl) node);
			return true;
		}
		if (node instanceof ErrorNode) {
			listener.visitErrorNode((ErrorNode) node);
			return true;
		}
		if (node instanceof TerminalNode) {
			listener.visitTerminal((TerminalNode) node);
			return true;
		}
		return false;
	}

	/**
	 * Enters a grammar rule by first triggering the generic event {@link ParseTreeListener#enterEveryRule}
	 * then by triggering the event specific to the given parse tree node.
	 *
	 * @param listener The listener responding to the trigger events
	 * @param r The grammar rule containing the rule context
	 */
	protected void enterRule(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		listener.enterEveryRule(ctx);
		ctx.enterRule(listener);
	}

	/**
	 * Exits a grammar rule by first triggering the event specific to the given parse tree node
	 * then by triggering the generic event {@link ParseTreeListener#exitEveryRule}.
	 *
	 * @param listener The listener responding to the trigger events
	 * @param r The grammar rule containing the rule context
	 */
	protected void exitRule(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		ctx.exitRule(listener);
		listener.exitEveryRule(ctx);
	}
}
