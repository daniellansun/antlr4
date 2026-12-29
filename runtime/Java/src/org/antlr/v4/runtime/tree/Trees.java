/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Predicate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** A set of utility routines useful for all kinds of ANTLR trees. */
public class Trees {
	private static final int INITIAL_STACK_CAPACITY = 32;

	/** Print out a whole tree in LISP form. {@link #getNodeText} is used on the
	 *  node payloads to get the text for the nodes.  Detect
	 *  parse trees and extract data appropriately.
	 * @param t tree to print
	 * @return the LISP-style text
	 */
	public static String toStringTree(@NotNull Tree t) {
		return toStringTree(t, (List<String>)null);
	}

	/** Print out a whole tree in LISP form. {@link #getNodeText} is used on the
	 *  node payloads to get the text for the nodes.  Detect
	 *  parse trees and extract data appropriately.
	 * @param t tree to print
	 * @param recog parser whose rule names label rule nodes, or {@code null}
	 * @return the LISP-style text
	 */
	public static String toStringTree(@NotNull Tree t, @Nullable Parser recog) {
		String[] ruleNames = recog != null ? recog.getRuleNames() : null;
		List<String> ruleNamesList = ruleNames != null ? Arrays.asList(ruleNames) : null;
		return toStringTree(t, ruleNamesList);
	}

	/** Print out a whole tree in LISP form. {@link #getNodeText} is used on the
	 *  node payloads to get the text for the nodes.
	 * @param t tree to print
	 * @param ruleNames rule names indexed by rule index, or {@code null}
	 * @return the LISP-style text
	 */
	public static String toStringTree(@NotNull final Tree t, @Nullable final List<String> ruleNames) {
		String rootText = getNodeText(t, ruleNames);
		int rootChildCount = t.getChildCount();
		if (rootChildCount <= 0) {
			return escapeWhitespaceFast(rootText);
		}
		StringBuilder buf = new StringBuilder(64);
		buf.append('(');
		appendEscapedWhitespace(buf, rootText);
		Tree[] nodeStack = new Tree[INITIAL_STACK_CAPACITY];
		int[] idxStack = new int[INITIAL_STACK_CAPACITY];
		int[] countStack = new int[INITIAL_STACK_CAPACITY];
		int top = 0;
		nodeStack[0] = t;
		idxStack[0] = 0;
		countStack[0] = rootChildCount;
		while (top >= 0) {
			int idx = idxStack[top];
			int count = countStack[top];
			if (idx >= count) {
				buf.append(')');
				nodeStack[top] = null;
				top--;
				continue;
			}
			idxStack[top] = idx + 1;
			Tree child = nodeStack[top].getChild(idx);
			buf.append(' ');
			String childText = getNodeText(child, ruleNames);
			int childCount = child.getChildCount();
			if (childCount <= 0) {
				appendEscapedWhitespace(buf, childText);
			}
			else {
				buf.append('(');
				appendEscapedWhitespace(buf, childText);
				top++;
				if (top == nodeStack.length) {
					int nextCap = doubledStackCapacity(nodeStack.length, 1);
					nodeStack = Arrays.copyOf(nodeStack, nextCap);
					idxStack = Arrays.copyOf(idxStack, nextCap);
					countStack = Arrays.copyOf(countStack, nextCap);
				}
				nodeStack[top] = child;
				idxStack[top] = 0;
				countStack[top] = childCount;
			}
		}
		return buf.toString();
	}

	private static String escapeWhitespaceFast(String s) {
		int len = s.length();
		for (int i = 0; i < len; i++) {
			char c = s.charAt(i);
			if (c == '\t' || c == '\n' || c == '\r') {
				int cap = len > Integer.MAX_VALUE - 8 ? Integer.MAX_VALUE : (len + 8);
				StringBuilder buf = new StringBuilder(cap);
				buf.append(s, 0, i);
				appendEscapedFrom(buf, s, i, len);
				return buf.toString();
			}
		}
		return s;
	}

	private static void appendEscapedWhitespace(StringBuilder buf, String s) {
		int len = s.length();
		appendEscapedFrom(buf, s, 0, len);
	}

	private static void appendEscapedFrom(StringBuilder buf, String s, int from, int len) {
		int start = from;
		for (int i = from; i < len; i++) {
			char c = s.charAt(i);
			if (c == '\t') {
				buf.append(s, start, i).append("\\t");
				start = i + 1;
			}
			else if (c == '\n') {
				buf.append(s, start, i).append("\\n");
				start = i + 1;
			}
			else if (c == '\r') {
				buf.append(s, start, i).append("\\r");
				start = i + 1;
			}
		}
		if (start < len) {
			buf.append(s, start, len);
		}
	}

	private static int doubledStackCapacity(int currentLen, int neededExtra) {
		if (neededExtra > Integer.MAX_VALUE - currentLen) {
			throw new OutOfMemoryError("Tree traversal stack size overflow");
		}
		int minCap = currentLen + neededExtra;
		int doubled = currentLen >= (Integer.MAX_VALUE >>> 1) ? Integer.MAX_VALUE : (currentLen << 1);
		return Math.max(doubled, minCap);
	}

	/**
	 * Returns the text of {@code t} using {@code recog}'s rule names when it is not {@code null}.
	 * @param t node to describe
	 * @param recog parser whose rule names label rule nodes, or {@code null}
	 * @return the node text
	 */
	public static String getNodeText(@NotNull Tree t, @Nullable Parser recog) {
		String[] ruleNames = recog != null ? recog.getRuleNames() : null;
		List<String> ruleNamesList = ruleNames != null ? Arrays.asList(ruleNames) : null;
		return getNodeText(t, ruleNamesList);
	}

	/**
	 * Returns the text of {@code t}.
	 * A rule node is its rule name, plus {@code :alt} when an alternative number is stored.
	 * A terminal is its symbol text. Otherwise the payload text is used.
	 * @param t node to describe
	 * @param ruleNames rule names indexed by rule index, or {@code null}
	 * @return the node text
	 */
	public static String getNodeText(@NotNull Tree t, @Nullable List<String> ruleNames) {
		if ( ruleNames!=null ) {
			if ( t instanceof RuleNode ) {
				RuleContext ruleContext = ((RuleNode)t).getRuleContext();
				int ruleIndex = ruleContext.getRuleIndex();
				String ruleName = ruleNames.get(ruleIndex);
				int altNumber = ruleContext.getAltNumber();
				if ( altNumber!=ATN.INVALID_ALT_NUMBER ) {
					return ruleName+":"+altNumber;
				}
				return ruleName;
			}
			else if ( t instanceof ErrorNode ) {
				return t.toString();
			}
			else if ( t instanceof TerminalNode) {
				Token symbol = ((TerminalNode)t).getSymbol();
				if (symbol != null) {
					String s = symbol.getText();
					return s;
				}
			}
		}
		// no recog for rule names
		Object payload = t.getPayload();
		if ( payload instanceof Token ) {
			return ((Token)payload).getText();
		}
		return t.getPayload().toString();
	}

	/**
	 * Return ordered list of all children of this node.
	 * @param t parent node
	 * @return the children
	 */
	public static List<Tree> getChildren(Tree t) {
		List<Tree> kids = new ArrayList<>();
		for (int i=0; i<t.getChildCount(); i++) {
			kids.add(t.getChild(i));
		}
		return kids;
	}

	/** Return a list of all ancestors of this node.  The first node of
	 *  list is the root and the last is the parent of this node.
	 *
	 * @param t node whose ancestors are collected
	 * @return the ancestors, or an empty list when {@code t} is the root
	 * @since 4.5.1
	 */
	@NotNull
	public static List<? extends Tree> getAncestors(@NotNull Tree t) {
		if ( t.getParent()==null ) return Collections.emptyList();
		List<Tree> ancestors = new ArrayList<>();
		t = t.getParent();
		while ( t!=null ) {
			ancestors.add(t);
			t = t.getParent();
		}
		Collections.reverse(ancestors);
		return ancestors;
	}

	/** Return true if t is u's parent or a node on path to root from u.
	 *  Use == not equals().
	 *
	 * @param t candidate ancestor
	 * @param u node whose parents are walked
	 * @return {@code true} when {@code t} is a parent of {@code u}
	 * @since 4.5.1
	 */
	public static boolean isAncestorOf(Tree t, Tree u) {
		if ( t==null || u==null || t.getParent()==null ) return false;
		Tree p = u.getParent();
		while ( p!=null ) {
			if ( t==p ) return true;
			p = p.getParent();
		}
		return false;
	}

	/**
	 * Returns every terminal under {@code t} whose token type is {@code ttype}.
	 * @param t root of the search
	 * @param ttype token type to find
	 * @return the matching terminals
	 */
	public static Collection<ParseTree> findAllTokenNodes(ParseTree t, int ttype) {
		return findAllNodes(t, ttype, true);
	}

	/**
	 * Returns every rule node under {@code t} whose rule index is {@code ruleIndex}.
	 * @param t root of the search
	 * @param ruleIndex rule index to find
	 * @return the matching rule nodes
	 */
	public static Collection<ParseTree> findAllRuleNodes(ParseTree t, int ruleIndex) {
		return findAllNodes(t, ruleIndex, false);
	}

	/**
	 * Returns every node under {@code t} of token type or rule index {@code index}.
	 * @param t root of the search
	 * @param index token type or rule index
	 * @param findTokens {@code true} to match terminals, {@code false} to match rule nodes
	 * @return the matching nodes
	 */
	public static List<ParseTree> findAllNodes(ParseTree t, int index, boolean findTokens) {
		List<ParseTree> nodes = new ArrayList<>();
		_findAllNodes(t, index, findTokens, nodes);
		return nodes;
	}

	/**
	 * Adds matching nodes under {@code t} to {@code nodes}, including {@code t} itself.
	 * @param t node to test, then its children
	 * @param index token type or rule index
	 * @param findTokens {@code true} to match terminals, {@code false} to match rule nodes
	 * @param nodes list that receives matches
	 */
	public static void _findAllNodes(ParseTree t, int index, boolean findTokens,
									 List<? super ParseTree> nodes)
	{
		if (t == null) {
			return;
		}
		ParseTree[] stack = new ParseTree[INITIAL_STACK_CAPACITY];
		int top = 0;
		stack[0] = t;
		while (top >= 0) {
			ParseTree cur = stack[top];
			stack[top] = null;
			top--;
			if (findTokens && cur instanceof TerminalNode) {
				TerminalNode tnode = (TerminalNode) cur;
				if (tnode.getSymbol().getType() == index) {
					nodes.add(cur);
				}
			}
			else if (!findTokens && cur instanceof ParserRuleContext) {
				ParserRuleContext ctx = (ParserRuleContext) cur;
				if (ctx.getRuleIndex() == index) {
					nodes.add(cur);
				}
			}
			int n = cur.getChildCount();
			if (n > 0) {
				if (n > stack.length - (top + 1)) {
					stack = Arrays.copyOf(stack, doubledStackCapacity(stack.length, n - (stack.length - (top + 1))));
				}
				for (int i = n - 1; i >= 0; i--) {
					ParseTree child = cur.getChild(i);
					if (child != null) {
						stack[++top] = child;
					}
				}
			}
		}
	}

	/** Get all descendents; includes t itself.
	 *
	 * @param t root included in the result
	 * @return {@code t} and every node under it
	 * @since 4.5.1
	 */
	public static List<ParseTree> getDescendants(ParseTree t) {
		List<ParseTree> nodes = new ArrayList<>();
		if (t == null) {
			return nodes;
		}
		ParseTree[] stack = new ParseTree[INITIAL_STACK_CAPACITY];
		int top = 0;
		stack[0] = t;
		while (top >= 0) {
			ParseTree cur = stack[top];
			stack[top] = null;
			top--;
			nodes.add(cur);
			int n = cur.getChildCount();
			if (n > 0) {
				if (n > stack.length - (top + 1)) {
					stack = Arrays.copyOf(stack, doubledStackCapacity(stack.length, n - (stack.length - (top + 1))));
				}
				for (int i = n - 1; i >= 0; i--) {
					ParseTree child = cur.getChild(i);
					if (child != null) {
						stack[++top] = child;
					}
				}
			}
		}
		return nodes;
	}

	/**
	 * Returns a flat list of all descendant nodes rooted at {@code t}.
	 *
	 * @param t the root parse-tree node
	 * @return all nodes in the subtree rooted at {@code t}
	 * @deprecated Use {@link #getDescendants(ParseTree)} instead.
	 */
	@Deprecated
	public static List<ParseTree> descendants(ParseTree t) {
		return getDescendants(t);
	}

	/** Find smallest subtree of t enclosing range startTokenIndex..stopTokenIndex
	 *  inclusively using iterative postorder depth-first search.
	 *
	 * @param t tree to search
	 * @param startTokenIndex inclusive start token index
	 * @param stopTokenIndex inclusive stop token index
	 * @return the smallest enclosing rule context, or {@code null} when none contains the range
	 * @since 4.5
	 */
	@Nullable
	public static ParserRuleContext getRootOfSubtreeEnclosingRegion(@NotNull ParseTree t,
																	int startTokenIndex, // inclusive
																	int stopTokenIndex)  // inclusive
	{
		ParseTree[] nodeStack = new ParseTree[INITIAL_STACK_CAPACITY];
		int[] idxStack = new int[INITIAL_STACK_CAPACITY];
		int[] countStack = new int[INITIAL_STACK_CAPACITY];
		int top = 0;
		nodeStack[0] = t;
		idxStack[0] = 0;
		countStack[0] = t.getChildCount();
		while (top >= 0) {
			int idx = idxStack[top];
			int count = countStack[top];
			if (idx < count) {
				idxStack[top] = idx + 1;
				ParseTree child = nodeStack[top].getChild(idx);
				if (child != null) {
					top++;
					if (top == nodeStack.length) {
						int nextCap = doubledStackCapacity(nodeStack.length, 1);
						nodeStack = Arrays.copyOf(nodeStack, nextCap);
						idxStack = Arrays.copyOf(idxStack, nextCap);
						countStack = Arrays.copyOf(countStack, nextCap);
					}
					nodeStack[top] = child;
					idxStack[top] = 0;
					countStack[top] = child.getChildCount();
				}
				continue;
			}
			ParseTree cur = nodeStack[top];
			nodeStack[top] = null;
			top--;
			if (cur instanceof ParserRuleContext) {
				ParserRuleContext r = (ParserRuleContext) cur;
				if (startTokenIndex >= r.getStart().getTokenIndex()
						&& (r.getStop() == null || stopTokenIndex <= r.getStop().getTokenIndex())) {
					// note: r.getStop()==null likely implies that we bailed out of parser and there's nothing to the right
					return r;
				}
			}
		}
		return null;
	}

	/** Replace any subtree siblings of root that are completely to left
	 *  or right of lookahead range with a CommonToken(Token.INVALID_TYPE,"...")
	 *  node. The source interval for t is not altered to suit smaller range!
	 *
	 *  WARNING: destructive to t.
	 *
	 * @param t parent whose children may be replaced
	 * @param root subtree that must not be replaced
	 * @param startIndex first token index of the kept range
	 * @param stopIndex last token index of the kept range
	 * @since 4.5.1
	 */
	public static void stripChildrenOutOfRange(ParserRuleContext t,
											   ParserRuleContext root,
											   int startIndex,
											   int stopIndex)
	{
		if ( t==null ) return;
		for (int i = 0; i < t.getChildCount(); i++) {
			ParseTree child = t.getChild(i);
			Interval range = child.getSourceInterval();
			if ( child instanceof ParserRuleContext && (range.b < startIndex || range.a > stopIndex) ) {
				if ( isAncestorOf(child, root) ) { // replace only if subtree doesn't have displayed root
					CommonToken abbrev = new CommonToken(Token.INVALID_TYPE, "...");
					t.children.set(i, new TerminalNodeImpl(abbrev));
				}
			}
		}
	}

	/** Return first node satisfying the pred
	 *
	 * @param t node to test, then its children
	 * @param pred test applied to each node
	 * @return the first node for which {@code pred} returns {@code true}, or {@code null}
	 * @since 4.5.1
	 */
	public static Tree findNodeSuchThat(Tree t, Predicate<Tree> pred) {
		if (pred.eval(t)) {
			return t;
		}
		if (t == null) {
			return null;
		}
		int rootCount = t.getChildCount();
		if (rootCount == 0) {
			return null;
		}
		Tree[] stack = new Tree[Math.max(INITIAL_STACK_CAPACITY, rootCount)];
		int top = -1;
		for (int i = rootCount - 1; i >= 0; i--) {
			stack[++top] = t.getChild(i);
		}
		while (top >= 0) {
			Tree cur = stack[top];
			stack[top] = null;
			top--;
			if (pred.eval(cur)) {
				if (cur != null) {
					return cur;
				}
				continue;
			}
			if (cur == null) {
				continue;
			}
			int n = cur.getChildCount();
			if (n > 0) {
				if (n > stack.length - (top + 1)) {
					stack = Arrays.copyOf(stack, doubledStackCapacity(stack.length, n - (stack.length - (top + 1))));
				}
				for (int i = n - 1; i >= 0; i--) {
					stack[++top] = cur.getChild(i);
				}
			}
		}
		return null;
	}

	private static final Object PURE_SEMANTIC_REJECTED = new Object();

	/**
	 * Evaluates a materialized parse tree bottom-up using {@link PureSemanticSpec},
	 * throwing {@link IllegalStateException} if {@link PureSemanticSpec#validateAlt}
	 * rejects any rule node.
	 *
	 * @param node root parse-tree node
	 * @param spec post-parse semantic callback
	 * @param <V> semantic value type
	 * @return reduced semantic value for {@code node}
	 * @throws IllegalStateException if {@link PureSemanticSpec#validateAlt} rejects any rule node
	 * @since 4.13.2.24
	 */
	@Nullable
	@SuppressWarnings("unchecked")
	public static <V> V evaluatePureTree(@NotNull ParseTree node, @NotNull PureSemanticSpec<V> spec) {
		return (V) evaluatePureTreeInternal(node, spec, true);
	}

	/**
	 * Evaluates a materialized parse tree bottom-up using {@link PureSemanticSpec}
	 * without throwing on validation rejection: appends the reduced root value to
	 * {@code out} and returns {@code true} on success, or leaves {@code out}
	 * unmodified and returns {@code false} if any node is rejected.
	 *
	 * @param node root parse-tree node
	 * @param spec post-parse semantic callback
	 * @param out destination list receiving the root value on acceptance
	 * @param <V> semantic value type
	 * @return {@code true} if accepted, {@code false} if rejected
	 * @since 4.13.2.24
	 */
	@SuppressWarnings("unchecked")
	public static <V> boolean tryEvaluatePureTree(@NotNull ParseTree node,
												  @NotNull PureSemanticSpec<V> spec,
												  @NotNull List<V> out) {
		Object value = evaluatePureTreeInternal(node, spec, false);
		if (value == PURE_SEMANTIC_REJECTED) {
			return false;
		}
		out.add((V) value);
		return true;
	}

	private static final class PureEvalFrame<V> {
		final RuleNode ruleNode;
		final int childCount;
		final List<V> childValues;
		List<Token> tokens;
		int nextChild;

		PureEvalFrame(RuleNode ruleNode) {
			this.ruleNode = ruleNode;
			int count = ruleNode.getChildCount();
			this.childCount = count;
			this.childValues = count == 0 ? Collections.<V>emptyList() : new ArrayList<V>(count);
		}
	}

	@SuppressWarnings("unchecked")
	private static <V> Object evaluatePureTreeInternal(@NotNull ParseTree node,
													   @NotNull PureSemanticSpec<V> spec,
													   boolean throwOnReject) {
		if (node instanceof TerminalNode) {
			return spec.onTerminal(((TerminalNode) node).getSymbol());
		}
		PureEvalFrame<V>[] stack = (PureEvalFrame<V>[]) new PureEvalFrame<?>[INITIAL_STACK_CAPACITY];
		int top = 0;
		stack[0] = new PureEvalFrame<V>((RuleNode) node);
		while (true) {
			PureEvalFrame<V> frame = stack[top];
			if (frame.nextChild < frame.childCount) {
				ParseTree child = frame.ruleNode.getChild(frame.nextChild++);
				if (child instanceof TerminalNode) {
					Token tok = ((TerminalNode) child).getSymbol();
					if (frame.tokens == null) {
						frame.tokens = new ArrayList<Token>(frame.childCount);
					}
					frame.tokens.add(tok);
					frame.childValues.add(spec.onTerminal(tok));
				}
				else {
					top++;
					if (top == stack.length) {
						stack = Arrays.copyOf(stack, doubledStackCapacity(stack.length, 1));
					}
					stack[top] = new PureEvalFrame<V>((RuleNode) child);
				}
				continue;
			}
			Object reduced = reducePureFrame(frame, spec, throwOnReject);
			stack[top] = null;
			top--;
			if (reduced == PURE_SEMANTIC_REJECTED || top < 0) {
				return reduced;
			}
			stack[top].childValues.add((V) reduced);
		}
	}

	private static <V> Object reducePureFrame(PureEvalFrame<V> frame,
											  PureSemanticSpec<V> spec,
											  boolean throwOnReject) {
		RuleContext ctx = frame.ruleNode.getRuleContext();
		List<Token> tokenList = frame.tokens != null ? frame.tokens : Collections.<Token>emptyList();
		int ruleIndex = ctx.getRuleIndex();
		int altNum = ctx.getAltNumber();
		if (!spec.validateAlt(ruleIndex, altNum, frame.childValues, tokenList)) {
			if (throwOnReject) {
				throw new IllegalStateException("PureSemanticSpec rejected rule " + ruleIndex + " alt " + altNum);
			}
			return PURE_SEMANTIC_REJECTED;
		}
		return spec.reduceAlt(ruleIndex, altNum, frame.childValues, tokenList);
	}

	private Trees() {
	}
}
