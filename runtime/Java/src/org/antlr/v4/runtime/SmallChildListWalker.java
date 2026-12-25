/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.util.Arrays;
import java.util.List;

/**
 * Package-private direct-slot iterative {@link SmallChildList} parse-tree
 * walker invoked by unsubclassed
 * {@link org.antlr.v4.runtime.tree.IterativeParseTreeWalker} instances and by
 * {@link org.antlr.v4.runtime.tree.ParseTreeWalker} when recursion spills at
 * depth {@code 64}.
 *
 * <p>Eliminates per-child {@code invokeinterface} {@link RuleNode#getChildCount()}
 * and {@link RuleNode#getChild(int)} dispatch while preserving exact upstream
 * semantics:</p>
 * <ul>
 *   <li>Verifies unmodified {@code getChild(int)}, {@code getChildCount()},
 *       and {@code getRuleContext()} per concrete {@link ParserRuleContext}
 *       subclass via a leak-free {@link ClassValue} accelerated by a
 *       detach-on-borrow per-thread {@code Class<?>[]} table cleared to
 *       {@code null} in {@code finally}.</li>
 *   <li>Detects listener mutations to {@link ParserRuleContext#children} or
 *       {@link SmallChildList#sizeAndMod} mid-walk and transparently resumes
 *       via standard indexed {@code getChild(i)} traversal.</li>
 *   <li>Materializes raw {@link CommonToken} leaves in place without bumping
 *       {@code sizeAndMod}, performs zero writes on already-materialized
 *       {@link TerminalNodeImpl} leaves (safe for concurrent readers after
 *       {@link ParserRuleContext#materializeAll()}), tests {@link ErrorNode}
 *       strictly before {@link TerminalNode}, and stops at {@code null}
 *       children identically to {@code ParseTreeWalker}.</li>
 * </ul>
 */
final class SmallChildListWalker {
	private static final int CACHE_SIZE = 128;
	private static final int CACHE_MASK = CACHE_SIZE - 1;

	/**
	 * ClassLoader-safe per-thread scratch table (plain {@link ThreadLocal} holding
	 * only a bootstrap {@code Class<?>[]} array whose entries are always cleared to
	 * {@code null} in {@code finally} before returning to the thread slot).
	 */
	private static final ThreadLocal<Class<?>[]> VERIFIED_CACHE = new ThreadLocal<>();

	private static final ClassValue<Boolean> STANDARD_CONTEXT = new ClassValue<Boolean>() {
		@Override
		protected Boolean computeValue(Class<?> cls) {
			try {
				return cls.getMethod("getChild", int.class).getDeclaringClass() == ParserRuleContext.class
					&& cls.getMethod("getChildCount").getDeclaringClass() == ParserRuleContext.class
					&& cls.getMethod("getRuleContext").getDeclaringClass() == RuleContext.class;
			}
			catch (NoSuchMethodException | SecurityException | LinkageError ex) {
				return Boolean.FALSE;
			}
		}
	};

	private SmallChildListWalker() {
	}

	static void walkIterative(ParseTreeListener listener, ParserRuleContext root) {
		Class<?>[] cache = VERIFIED_CACHE.get();
		if (cache != null) {
			VERIFIED_CACHE.set(null);
		}
		else {
			cache = new Class<?>[CACHE_SIZE];
		}
		try {
			runIterative(listener, root, cache);
		}
		finally {
			Arrays.fill(cache, null);
			if (VERIFIED_CACHE.get() == null) {
				VERIFIED_CACHE.set(cache);
			}
		}
	}

	private static boolean verifyStandardSlow(Class<?> cls, Class<?>[] cache) {
		if (STANDARD_CONTEXT.get(cls) == Boolean.TRUE) {
			cache[cls.hashCode() & CACHE_MASK] = cls;
			return true;
		}
		return false;
	}

	private static void runIterative(ParseTreeListener listener, RuleNode root, Class<?>[] cache) {
		RuleNode[] nodeStack = new RuleNode[64];
		int[] indexStack = new int[64];
		SmallChildList[] sclStack = new SmallChildList[64];
		int[] smStack = new int[64];
		int top = 0;

		RuleNode current = root;
		enterGeneric(listener, current);
		SmallChildList curScl = activeSmallChildList(current, cache);
		int curSm = curScl != null ? curScl.sizeAndMod : 0;
		int nextChild = 0;

		while (true) {
			Object raw = null;
			int curSize = 0;
			if (curScl != null) {
				ParserRuleContext prc = (ParserRuleContext) current;
				if (prc.children == curScl && curScl.sizeAndMod == curSm) {
					curSize = curSm & SmallChildList.SIZE_MASK;
					if (nextChild < curSize) {
						raw = curScl.rawGet(nextChild, curSize);
					}
				}
				else {
					curScl = null;
					raw = nextChild < current.getChildCount() ? current.getChild(nextChild) : null;
				}
			}
			else {
				raw = nextChild < current.getChildCount() ? current.getChild(nextChild) : null;
			}

			if (raw != null) {
				int slot = nextChild++;
				if (visitIterativeLeaf(listener, curScl, raw, slot, curSize)) {
					continue;
				}
				if (top == nodeStack.length) {
					int newCap = nodeStack.length << 1;
					nodeStack = Arrays.copyOf(nodeStack, newCap);
					indexStack = Arrays.copyOf(indexStack, newCap);
					sclStack = Arrays.copyOf(sclStack, newCap);
					smStack = Arrays.copyOf(smStack, newCap);
				}
				nodeStack[top] = current;
				indexStack[top] = nextChild;
				sclStack[top] = curScl;
				smStack[top] = curSm;
				top++;
				current = (RuleNode) raw;
				enterGeneric(listener, current);
				curScl = activeSmallChildList(current, cache);
				curSm = curScl != null ? curScl.sizeAndMod : 0;
				nextChild = 0;
				continue;
			}

			exitGeneric(listener, current);
			if (top == 0) {
				return;
			}
			top--;
			current = nodeStack[top];
			nodeStack[top] = null;
			nextChild = indexStack[top];
			curScl = sclStack[top];
			sclStack[top] = null;
			curSm = smStack[top];
		}
	}

	private static SmallChildList activeSmallChildList(RuleNode node, Class<?>[] cache) {
		if (node instanceof ParserRuleContext) {
			ParserRuleContext ctx = (ParserRuleContext) node;
			Class<?> cls = ctx.getClass();
			if (cache[cls.hashCode() & CACHE_MASK] == cls || verifyStandardSlow(cls, cache)) {
				List<ParseTree> c = ctx.children;
				if (c instanceof SmallChildList) {
					return (SmallChildList) c;
				}
			}
		}
		return null;
	}

	private static boolean visitIterativeLeaf(ParseTreeListener listener,
											  SmallChildList scl,
											  Object raw,
											  int slot,
											  int size)
	{
		if (raw instanceof ParserRuleContext) {
			return false;
		}
		if (raw.getClass() == TerminalNodeImpl.class) {
			listener.visitTerminal((TerminalNodeImpl) raw);
			return true;
		}
		if (scl != null) {
			if (raw.getClass() == CommonToken.class && scl.owner != null) {
				TerminalNodeImpl tn = new TerminalNodeImpl((CommonToken) raw, scl.owner);
				scl.rawSet(slot, size, tn);
				listener.visitTerminal(tn);
				return true;
			}
			if (scl.isRawToken(raw)) {
				listener.visitTerminal((TerminalNode) scl.materializeAt(slot, size, (Token) raw));
				return true;
			}
		}
		// ErrorNode MUST be tested strictly before TerminalNode (ErrorNodeImpl extends TerminalNodeImpl).
		if (raw instanceof ErrorNode) {
			listener.visitErrorNode((ErrorNode) raw);
			return true;
		}
		if (raw instanceof TerminalNode) {
			listener.visitTerminal((TerminalNode) raw);
			return true;
		}
		return false;
	}

	private static void enterGeneric(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		listener.enterEveryRule(ctx);
		ctx.enterRule(listener);
	}

	private static void exitGeneric(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		ctx.exitRule(listener);
		listener.exitEveryRule(ctx);
	}
}
