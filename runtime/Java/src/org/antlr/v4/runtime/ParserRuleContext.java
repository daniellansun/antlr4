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

	/** Add a parse tree node to this as a child.  Works for
	 *  internal and leaf nodes. Does not set parent link;
	 *  other add methods must do that. Other addChild methods
	 *  call this.
	 *
	 *  We cannot set the parent pointer of the incoming node
	 *  because the existing interfaces do not have a setParent()
	 *  method and I don't want to break backward compatibility for this.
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
	 * {@link Token} leaves directly in {@link LazyTerminalChildList} without
	 * eagerly allocating a {@link TerminalNodeImpl} wrapper. Kept within
	 * HotSpot C2's 35-byte {@code MaxInlineSize} with exact-class
	 * {@link CommonToken} guards (avoiding {@code instanceof ParseTree}
	 * secondary-supers checks on the hot path).
	 */
	void addRawTokenChild(Token t) {
		List<ParseTree> c = children;
		if (t == null) {
			addRawTokenChildSlow(null, c);
			return;
		}
		if (c == null) {
			addFirstRawTokenChild(t);
			return;
		}
		addRawTokenChildNonEmpty(t, c);
	}

	private void addFirstRawTokenChild(Token t) {
		if (t.getClass() == CommonToken.class) {
			children = LazyTerminalChildList.of(this, t);
			return;
		}
		addRawTokenChildSlow(t, null);
	}

	private void addRawTokenChildNonEmpty(Token t, List<ParseTree> c) {
		if (c instanceof LazyTerminalChildList && t.getClass() == CommonToken.class) {
			((LazyTerminalChildList) c).addFast(t);
			return;
		}
		addRawTokenChildConvertOrSlow(t, c);
	}

	private void addRawTokenChildConvertOrSlow(Token t, List<ParseTree> c) {
		if (t.getClass() == CommonToken.class && c.getClass() == SmallChildList.class) {
			children = LazyTerminalChildList.fromSmall(this, (SmallChildList) c, t);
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
			children = LazyTerminalChildList.of(this, t);
		}
		else if (c.getClass() == LazyTerminalChildList.class) {
			((LazyTerminalChildList) c).addFast(t);
		}
		else if (c.getClass() == SmallChildList.class) {
			children = LazyTerminalChildList.fromSmall(this, (SmallChildList) c, t);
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

	/** Add a token leaf node child. */
	public void addChild(TerminalNode t) {
		addAnyChild(t);
	}

	/** Add an error node child.
	 *
	 * @since 4.7
	 */
	public ErrorNode addErrorNode(ErrorNode errorNode) {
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

	public <T extends ParseTree> T getChild(Class<? extends T> ctxType, int i) {
		List<ParseTree> c = children;
		if ( c==null || i < 0 ) {
			return null;
		}
		int n = c.size();
		if ( i >= n ) {
			return null;
		}
		if ( c instanceof SmallChildList ) {
			SmallChildList scl = (SmallChildList) c;
			boolean canMatchTerminal = ctxType.isAssignableFrom(TerminalNodeImpl.class);
			int j = -1;
			for (int k = 0; k < n; k++) {
				Object raw = scl.rawGet(k, n);
				if (raw instanceof Token) {
					if (canMatchTerminal && ++j == i) {
						return ctxType.cast(scl.materializeAt(k, n, (Token) raw));
					}
				}
				else if (ctxType.isInstance(raw)) {
					if (++j == i) {
						return ctxType.cast(raw);
					}
				}
			}
			return null;
		}

		int j = -1; // what element have we found with ctxType?
		for (int k = 0; k < n; k++) {
			ParseTree o = c.get(k);
			if ( ctxType.isInstance(o) ) {
				j++;
				if ( j == i ) {
					return ctxType.cast(o);
				}
			}
		}
		return null;
	}

	public TerminalNode getToken(int ttype, int i) {
		List<ParseTree> c = children;
		if ( c==null || i < 0 ) {
			return null;
		}
		int n = c.size();
		if ( i >= n ) {
			return null;
		}
		if ( c instanceof SmallChildList ) {
			SmallChildList scl = (SmallChildList) c;
			int j = -1;
			for (int k = 0; k < n; k++) {
				Object raw = scl.rawGet(k, n);
				if (raw instanceof Token) {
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

		int j = -1; // what token with ttype have we found?
		for (int k = 0; k < n; k++) {
			ParseTree o = c.get(k);
			if ( o instanceof TerminalNode ) {
				TerminalNode tnode = (TerminalNode)o;
				Token symbol = tnode.getSymbol();
				if ( symbol.getType()==ttype ) {
					j++;
					if ( j == i ) {
						return tnode;
					}
				}
			}
		}

		return null;
	}

	public List<? extends TerminalNode> getTokens(int ttype) {
		List<ParseTree> c = children;
		if ( c==null ) {
			return Collections.emptyList();
		}

		int n = c.size();
		List<TerminalNode> tokens = null;
		if ( c instanceof SmallChildList ) {
			SmallChildList scl = (SmallChildList) c;
			for (int k = 0; k < n; k++) {
				Object raw = scl.rawGet(k, n);
				if (raw instanceof Token) {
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
		}
		else {
			for (int k = 0; k < n; k++) {
				ParseTree o = c.get(k);
				if ( o instanceof TerminalNode ) {
					TerminalNode tnode = (TerminalNode)o;
					Token symbol = tnode.getSymbol();
					if ( symbol.getType()==ttype ) {
						if ( tokens==null ) {
							tokens = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
						}
						tokens.add(tnode);
					}
				}
			}
		}

		if ( tokens==null ) {
			return Collections.emptyList();
		}

		return tokens;
	}

	public <T extends ParserRuleContext> T getRuleContext(Class<? extends T> ctxType, int i) {
		return getChild(ctxType, i);
	}

	public <T extends ParserRuleContext> List<? extends T> getRuleContexts(Class<? extends T> ctxType) {
		List<ParseTree> c = children;
		if ( c==null ) {
			return Collections.emptyList();
		}

		int n = c.size();
		List<T> contexts = null;
		if ( c instanceof SmallChildList ) {
			SmallChildList scl = (SmallChildList) c;
			for (int k = 0; k < n; k++) {
				Object raw = scl.rawGet(k, n);
				if (ctxType.isInstance(raw)) {
					if (contexts == null) {
						contexts = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
					}
					contexts.add(ctxType.cast(raw));
				}
			}
		}
		else {
			for (int k = 0; k < n; k++) {
				ParseTree o = c.get(k);
				if ( ctxType.isInstance(o) ) {
					if ( contexts==null ) {
						contexts = new ArrayList<>(CHILDREN_INITIAL_CAPACITY);
					}

					contexts.add(ctxType.cast(o));
				}
			}
		}

		if ( contexts==null ) {
			return Collections.emptyList();
		}

		return contexts;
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
			if (c instanceof LazyTerminalChildList) {
				((LazyTerminalChildList) c).materializeAllSlots();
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
		if (c instanceof SmallChildList) {
			SmallChildList scl = (SmallChildList) c;
			int n = scl.size();
			for (int i = n - 1; i >= 0; i--) {
				Object raw = scl.rawGet(i, n);
				if (raw instanceof RuleNode) {
					worklist.add((RuleNode) raw);
				}
			}
			return;
		}
		for (int i = c.size() - 1; i >= 0; i--) {
			ParseTree child = c.get(i);
			if (child instanceof RuleNode) {
				worklist.add((RuleNode) child);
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

