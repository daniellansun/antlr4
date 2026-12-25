/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A rule invocation record for parsing.
 *
 *  Contains all of the information about the current rule not stored in the
 *  RuleContext. It handles parse tree children list, Any ATN state
 *  tracing, and the default values available for rule invocations:
 *  start, stop, rule index, current alt number.
 *
 *  Subclasses made for each rule and grammar track the parameters,
 *  return values, locals, and labels specific to that rule. These
 *  are the objects that are returned from rules.
 *
 *  Note text is not an actual field of a rule return value; it is computed
 *  from start and stop using the input stream's toString() method.  I
 *  could add a ctor to this so that we can pass in and store the input
 *  stream, but I'm not sure we want to do that.  It would seem to be undefined
 *  to get the .text property anyway if the rule matches tokens from multiple
 *  input streams.
 *
 *  I do not use getters for fields of objects that are used simply to
 *  group values such as this aggregate.  The getters/setters are there to
 *  satisfy the superclass interface.
 */
public class ParserRuleContext extends RuleContext {
	/**
	 * Shared empty root {@link ParserRuleContext} sentinel (strict upstream
	 * {@code org.antlr:4.13.2} parity).
	 *
	 * @since 4.13.2.24
	 */
	@NotNull
	public static final ParserRuleContext EMPTY = new ParserRuleContext();

	/** If we are debugging or building a parse tree for a visitor,
	 *  we need to track all of the tokens and rule invocations associated
	 *  with this rule's context. This is empty for parsing w/o tree constr.
	 *  operation because we don't the need to track the details about
	 *  how we parse this rule.
	 */
	public List<ParseTree> children;

	/** For debugging/tracing purposes, we want to track all of the nodes in
	 *  the ATN traversed by the parser for a particular rule.
	 *  This list indicates the sequence of ATN nodes used to match
	 *  the elements of the children list. This list does not include
	 *  ATN nodes and other rules used to match rule invocations. It
	 *  traces the rule invocation node itself but nothing inside that
	 *  other rule's ATN submachine.
	 *
	 *  There is NOT a one-to-one correspondence between the children and
	 *  states list. There are typically many nodes in the ATN traversed
	 *  for each element in the children list. For example, for a rule
	 *  invocation there is the invoking state and the following state.
	 *
	 *  The parser setState() method updates field s and adds it to this list
	 *  if we are debugging/tracing.
	 *
	 *  This does not trace states visited during prediction.
	 */
//	public List<Integer> states;

	public Token start, stop;

	/**
	 * The exception that forced this rule to return. If the rule successfully
	 * completed, this is {@code null}.
	 */
	public RecognitionException exception;

	public ParserRuleContext() { }

	public static ParserRuleContext emptyContext() {
		return EMPTY;
	}

	/**
	 * COPY a ctx (I'm deliberately not using copy constructor) to avoid
	 * confusion with creating node with parent. Does not copy children
	 * (except error leaves).
	 *
	 * <p>This is used in the generated parser code to flip a generic XContext
	 * node for rule X to a YContext for alt label Y. In that sense, it is not
	 * really a generic copy function.</p>
	 *
	 * <p>If we do an error sync() at start of a rule, we might add error nodes
	 * to the generic XContext so this function must copy those nodes to the
	 * YContext as well else they are lost!</p>
	 */
	public void copyFrom(ParserRuleContext ctx) {
		this.parent = ctx.parent;
		this.invokingState = ctx.invokingState;

		this.start = ctx.start;
		this.stop = ctx.stop;

		// copy any error nodes to alt label node
		List<ParseTree> srcChildren = ctx.children;
		if ( srcChildren!=null ) {
			this.children = SmallChildList.copyForCopyFrom(srcChildren, this);
		}
	}

	public ParserRuleContext(@Nullable ParserRuleContext parent, int invokingStateNumber) {
		super(parent, invokingStateNumber);
	}

	// Double dispatch methods for listeners

	public void enterRule(ParseTreeListener listener) { }
	public void exitRule(ParseTreeListener listener) { }

	/**
	 * Initial list capacity for filtered query results ({@link #getTokens},
	 * {@link #getRuleContexts}).
	 */
	private static final int CHILDREN_INITIAL_CAPACITY = 4;

	/** Add a parse tree node to this as a child. Works for
	 *  internal and leaf nodes. Does not set parent link;
	 *  other add methods (such as {@link #addChild(TerminalNode)} and
	 *  {@link #addErrorNode(ErrorNode)}) link parent pointers before calling this.
	 *
	 *  @since 4.7
	 */
	public <T extends ParseTree> T addAnyChild(T t) {
		assertParentInvariant(t);
		List<ParseTree> c = children;
		if (c == null) {
			children = SmallChildList.of(t);
		}
		else {
			addAnyChildNonEmpty(c, t);
		}
		return t;
	}

	private void assertParentInvariant(ParseTree t) {
		assert checkParentInvariant(t);
	}

	private void addAnyChildNonEmpty(List<ParseTree> c, ParseTree t) {
		if (c instanceof SmallChildList) {
			((SmallChildList) c).addFast(t);
		}
		else {
			c.add(t);
		}
	}

	/**
	 * Package-private fast path used by {@link Parser#consume(Token)} when
	 * {@link Parser#createTerminalNode} is not overridden: stores raw
	 * {@link Token} leaves directly in {@link SmallChildList} without
	 * eagerly allocating a {@link TerminalNodeImpl} wrapper. Calls
	 * {@link SmallChildList#addFast(Object)} directly (depth 2 from
	 * {@link Parser#consume}) so JDK 8 C2 inlines the 1-&gt;2 and 2-&gt;3 paths.
	 */
	void addRawTokenChild(Token t) {
		if (t != null && t.getClass() == CommonToken.class) {
			addCommonTokenChild(t);
			return;
		}
		addRawTokenChildSlow(t, children);
	}

	private void addCommonTokenChild(Token t) {
		List<ParseTree> c = children;
		if (c == null) {
			children = new SmallChildList(this, t);
			return;
		}
		addCommonTokenChildNonEmpty(t, c);
	}

	private void addCommonTokenChildNonEmpty(Token t, List<ParseTree> c) {
		if (c instanceof SmallChildList) {
			((SmallChildList) c).addRawTokenFast(this, t);
			return;
		}
		addRawTokenChildSlow(t, c);
	}

	private void addRawTokenChildSlow(Token t, List<ParseTree> c) {
		if (t == null || t instanceof ParseTree) {
			addAnyChild(new TerminalNodeImpl(t, this));
			return;
		}
		if (c == null) {
			children = SmallChildList.ofRawToken(this, t);
		}
		else if (c instanceof SmallChildList) {
			SmallChildList scl = (SmallChildList) c;
			if (scl.owner == null) {
				scl.owner = this;
			}
			scl.addFast(t);
		}
		else {
			c.add(new TerminalNodeImpl(t, this));
		}
	}

	boolean checkParentInvariant(ParseTree t) {
		return t.getParent() == null || t.getParent() == this;
	}

	public void addChild(RuleContext ruleInvocation) {
		addAnyChild(ruleInvocation);
	}

	/** Add a token leaf node child, linking its parent when it is a {@link TerminalNodeImpl}. */
	public void addChild(TerminalNode t) {
		if (t instanceof TerminalNodeImpl) {
			((TerminalNodeImpl) t).setParent(this);
		}
		addAnyChild(t);
	}

	/** Add an error node child, linking its parent when it is a {@link TerminalNodeImpl}.
	 *
	 * @since 4.7
	 */
	public ErrorNode addErrorNode(ErrorNode errorNode) {
		if (errorNode instanceof TerminalNodeImpl) {
			((TerminalNodeImpl) errorNode).setParent(this);
		}
		return addAnyChild(errorNode);
	}

	/** Add a child to this node based upon matchedToken. It
	 *  creates a TerminalNodeImpl rather than using
	 *  {@link Parser#createTerminalNode(ParserRuleContext, Token)}. I'm leaving this
     *  in for compatibility but the parser doesn't use this anymore.
	 */
	@Deprecated
	public TerminalNode addChild(Token matchedToken) {
		TerminalNodeImpl t = new TerminalNodeImpl(matchedToken);
		addAnyChild(t);
		t.setParent(this);
		return t;
	}

	/** Add a child to this node based upon badToken.  It
	 *  creates a ErrorNodeImpl rather than using
	 *  {@link Parser#createErrorNode(ParserRuleContext, Token)}. I'm leaving this
	 *  in for compatibility but the parser doesn't use this anymore.
	 */
	@Deprecated
	public ErrorNode addErrorNode(Token badToken) {
		ErrorNodeImpl t = new ErrorNodeImpl(badToken);
		addAnyChild(t);
		t.setParent(this);
		return t;
	}

//	public void trace(int s) {
//		if ( states==null ) states = new ArrayList<Integer>();
//		states.add(s);
//	}

	/** Used by enterOuterAlt to toss out a RuleContext previously added as
	 *  we entered a rule. If we have # label, we will need to remove
	 *  generic ruleContext object.
	 */
	public void removeLastChild() {
		List<ParseTree> c = children;
		if ( c!=null ) {
			if ( c instanceof SmallChildList ) {
				((SmallChildList) c).discardLast();
			}
			else {
				c.remove(c.size()-1);
			}
		}
	}

	/**
	 * Replaces the most recently added child in place. Used by
	 * {@link Parser#enterOuterAlt} when swapping a base rule context for a
	 * labeled-alternative subclass, avoiding a remove followed by an add.
	 */
	void replaceLastChild(ParseTree t) {
		assert checkParentInvariant(t);
		List<ParseTree> c = children;
		if ( c instanceof SmallChildList ) {
			((SmallChildList) c).replaceLast(t);
			return;
		}
		replaceLastChildSlow(c, t);
	}

	private void replaceLastChildSlow(List<ParseTree> c, ParseTree t) {
		if ( c == null ) {
			children = new SmallChildList(t);
		}
		else if ( !c.isEmpty() ) {
			c.set(c.size() - 1, t);
		}
		else {
			c.add(t);
		}
	}

	/**
	 * Internal direct-slot iterative parse-tree traversal entry point used by
	 * unsubclassed {@link org.antlr.v4.runtime.tree.IterativeParseTreeWalker}
	 * instances and deep-tree spills from
	 * {@link org.antlr.v4.runtime.tree.ParseTreeWalker}.
	 *
	 * @param listener the parse-tree listener receiving enter/exit and leaf callbacks
	 * @since 4.13.2.25
	 */
	public final void _walkSubtree(@NotNull ParseTreeListener listener) {
		SmallChildListWalker.walkIterative(listener, this);
	}

	@Override
	/** Override to make type more specific */
	public ParserRuleContext getParent() {
		return (ParserRuleContext)super.getParent();
	}

	@Override
	public ParseTree getChild(int i) {
		List<ParseTree> c = children;
		if (c instanceof SmallChildList) {
			return ((SmallChildList) c).getOrNull(i);
		}
		return getChildSlow(c, i);
	}

	private static ParseTree getChildSlow(List<ParseTree> c, int i) {
		return c != null && i >= 0 && i < c.size() ? c.get(i) : null;
	}

	private static Object rawChild(List<ParseTree> c, SmallChildList scl, int k, int n) {
		return scl != null ? scl.rawGet(k, n) : c.get(k);
	}

	public <T extends ParseTree> T getChild(Class<? extends T> ctxType, int i) {
		List<ParseTree> c = children;
		if (c == null || i < 0) {
			return null;
		}
		int n = c.size();
		if (i >= n) {
			return null;
		}
		SmallChildList scl = c instanceof SmallChildList ? (SmallChildList) c : null;
		boolean canMatchTerminal = scl != null && scl.owner != null && ctxType.isAssignableFrom(TerminalNodeImpl.class);
		int j = -1;
		for (int k = 0; k < n; k++) {
			Object raw = rawChild(c, scl, k, n);
			if (scl != null && scl.isRawToken(raw)) {
				if (canMatchTerminal && ++j == i) {
					return ctxType.cast(scl.materializeAt(k, n, (Token) raw));
				}
			}
			else if (ctxType.isInstance(raw) && ++j == i) {
				return ctxType.cast(raw);
			}
		}
		return null;
	}

	public TerminalNode getToken(int ttype, int i) {
		List<ParseTree> c = children;
		if (c == null || i < 0) {
			return null;
		}
		int n = c.size();
		if (i >= n) {
			return null;
		}
		SmallChildList scl = c instanceof SmallChildList ? (SmallChildList) c : null;
		int j = -1;
		for (int k = 0; k < n; k++) {
			Object raw = rawChild(c, scl, k, n);
			if (scl != null && scl.isRawToken(raw)) {
				Token tok = (Token) raw;
				if (tok.getType() == ttype && ++j == i) {
					return (TerminalNode) scl.materializeAt(k, n, tok);
				}
			}
			else if (raw instanceof TerminalNode) {
				TerminalNode tnode = (TerminalNode) raw;
				if (tnode.getSymbol().getType() == ttype && ++j == i) {
					return tnode;
				}
			}
		}
		return null;
	}

	public List<? extends TerminalNode> getTokens(int ttype) {
		List<ParseTree> c = children;
		if (c == null) {
			return Collections.emptyList();
		}
		int n = c.size();
		SmallChildList scl = c instanceof SmallChildList ? (SmallChildList) c : null;
		List<TerminalNode> tokens = null;
		for (int k = 0; k < n; k++) {
			Object raw = rawChild(c, scl, k, n);
			if (scl != null && scl.isRawToken(raw)) {
				Token tok = (Token) raw;
				if (tok.getType() == ttype) {
					if (tokens == null) {
						tokens = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
					}
					tokens.add((TerminalNode) scl.materializeAt(k, n, tok));
				}
			}
			else if (raw instanceof TerminalNode) {
				TerminalNode tnode = (TerminalNode) raw;
				if (tnode.getSymbol().getType() == ttype) {
					if (tokens == null) {
						tokens = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
					}
					tokens.add(tnode);
				}
			}
		}
		return tokens == null ? Collections.emptyList() : tokens;
	}

	public <T extends ParserRuleContext> T getRuleContext(Class<? extends T> ctxType, int i) {
		return getChild(ctxType, i);
	}

	public <T extends ParserRuleContext> List<? extends T> getRuleContexts(Class<? extends T> ctxType) {
		List<ParseTree> c = children;
		if (c == null) {
			return Collections.emptyList();
		}
		int n = c.size();
		SmallChildList scl = c instanceof SmallChildList ? (SmallChildList) c : null;
		List<T> contexts = null;
		for (int k = 0; k < n; k++) {
			Object raw = rawChild(c, scl, k, n);
			if (ctxType.isInstance(raw)) {
				if (contexts == null) {
					contexts = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
				}
				contexts.add(ctxType.cast(raw));
			}
		}
		return contexts == null ? Collections.emptyList() : contexts;
	}

	@Override
	public int getChildCount() {
		List<ParseTree> c = children;
		if (c instanceof SmallChildList) {
			return ((SmallChildList) c).size();
		}
		return c != null ? c.size() : 0;
	}

	/**
	 * Eagerly materializes all lazily stored terminal leaves in this subtree
	 * in place (iteratively, stack-safe to arbitrary depth) so the parse tree
	 * can be safely published and read concurrently by multiple threads.
	 *
	 * <p>Walking an unmaterialized tree concurrently without first calling
	 * {@code materializeAll()} (followed by safe publication) is unsafe because
	 * lazy {@link TerminalNodeImpl} creation writes back into child lists.</p>
	 *
	 * @since 4.13.2.24
	 */
	public void materializeAll() {
		ArrayList<RuleNode> worklist = new ArrayList<>(32);
		worklist.add(this);
		while (!worklist.isEmpty()) {
			RuleNode cur = worklist.remove(worklist.size() - 1);
			if (!(cur instanceof ParserRuleContext)) {
				collectCustomRuleNodeChildren(cur, worklist);
				continue;
			}
			List<ParseTree> c = ((ParserRuleContext) cur).children;
			if (c == null) {
				continue;
			}
			if (c instanceof SmallChildList) {
				((SmallChildList) c).materializeAllSlots();
			}
			collectChildRuleNodes(c, worklist);
		}
	}

	private static void collectCustomRuleNodeChildren(RuleNode cur, ArrayList<RuleNode> worklist) {
		for (int i = cur.getChildCount() - 1; i >= 0; i--) {
			ParseTree child = cur.getChild(i);
			if (child instanceof RuleNode) {
				worklist.add((RuleNode) child);
			}
		}
	}

	private static void collectChildRuleNodes(List<ParseTree> c, ArrayList<RuleNode> worklist) {
		SmallChildList scl = c instanceof SmallChildList ? (SmallChildList) c : null;
		int n = c.size();
		for (int i = n - 1; i >= 0; i--) {
			Object raw = rawChild(c, scl, i, n);
			if (raw instanceof RuleNode) {
				worklist.add((RuleNode) raw);
			}
		}
	}

	@Override
	public Interval getSourceInterval() {
		if ( start == null ) {
			return Interval.INVALID;
		}
		if ( stop==null || stop.getTokenIndex()<start.getTokenIndex() ) {
			return Interval.of(start.getTokenIndex(), start.getTokenIndex()-1); // empty
		}
		return Interval.of(start.getTokenIndex(), stop.getTokenIndex());
	}

	/**
	 * Get the initial token in this context.
	 * Note that the range from start to stop is inclusive, so for rules that do not consume anything
	 * (for example, zero length or error productions) this token may exceed stop.
	 */
	public Token getStart() { return start; }
	/**
	 * Get the final token in this context.
	 * Note that the range from start to stop is inclusive, so for rules that do not consume anything
	 * (for example, zero length or error productions) this token may precede start.
	 */
	public Token getStop() { return stop; }

	/** Used for rule context info debugging during parse-time, not so much for ATN debugging */
	public String toInfoString(Parser recognizer) {
		List<String> rules = recognizer.getRuleInvocationStack(this);
		Collections.reverse(rules);
		return "ParserRuleContext"+rules+"{" +
			"start=" + start +
			", stop=" + stop +
			'}';
	}
}

