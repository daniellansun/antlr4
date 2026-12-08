/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializationOptions;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.pattern.ParseTreePattern;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** This is all the parsing support code essentially; most of it is error recovery stuff. */
public abstract class Parser extends Recognizer<Token, ParserATNSimulator> {
	public class TraceListener implements ParseTreeListener {
		@Override
		public void enterEveryRule(ParserRuleContext ctx) {
			System.out.println("enter   " + getRuleNames()[ctx.getRuleIndex()] +
							   ", LT(1)=" + _input.LT(1).getText());
		}

		@Override
		public void exitEveryRule(ParserRuleContext ctx) {
			System.out.println("exit    "+getRuleNames()[ctx.getRuleIndex()]+
							   ", LT(1)="+_input.LT(1).getText());
		}

		@Override
		public void visitErrorNode(ErrorNode node) {
		}

		@Override
		public void visitTerminal(TerminalNode node) {
			ParserRuleContext parent = (ParserRuleContext)node.getParent().getRuleContext();
			Token token = node.getSymbol();
			System.out.println("consume "+token+" rule "+
							   getRuleNames()[parent.getRuleIndex()]);
		}
	}

	public static class TrimToSizeListener implements ParseTreeListener {
		public static final TrimToSizeListener INSTANCE = new TrimToSizeListener();

		@Override
		public void visitTerminal(TerminalNode node) {
		}

		@Override
		public void visitErrorNode(ErrorNode node) {
		}

		@Override
		public void enterEveryRule(ParserRuleContext ctx) {
		}

		@Override
		public void exitEveryRule(ParserRuleContext ctx) {
			if (ctx.children instanceof SmallChildList) {
				((SmallChildList) ctx.children).trimToSize();
			}
			else if (ctx.children instanceof ArrayList) {
				((ArrayList<?>)ctx.children).trimToSize();
			}
		}
	}

	/**
	 * The error handling strategy for the parser. The default value is a new
	 * instance of {@link DefaultErrorStrategy}.
	 *
	 * @see #getErrorHandler
	 * @see #setErrorHandler
	 */
	@NotNull
	protected ANTLRErrorStrategy _errHandler = new DefaultErrorStrategy();

	/**
	 * Cached {@link ANTLRErrorStrategy#isSyncRequired()} for the installed
	 * handler. {@link #_sync()} and {@link #_sync(int)} read this flag so the
	 * two-stage SLL path does not pay a virtual call when
	 * {@link BailErrorStrategy} is installed. Updated only by
	 * {@link #setErrorHandler}; do not assign {@code _errHandler} directly.
	 */
	protected boolean errorSyncEnabled = true;

	/**
	 * Cached {@link ANTLRErrorStrategy#inErrorRecoveryMode} flag. Updated by
	 * {@link DefaultErrorStrategy#beginErrorCondition} /
	 * {@link DefaultErrorStrategy#endErrorCondition} (and {@link #reset}).
	 * Generated match / {@link #consume(Token)} read this field when
	 * {@link #reportMatchRequired} is false, so the default strategy does not
	 * pay a virtual recovery check or {@code reportMatch} per token.
	 */
	protected boolean errorRecoveryMode;

	/**
	 * Cached {@link ANTLRErrorStrategy#isReportMatchRequired()} for the
	 * installed handler. {@code false} for {@link DefaultErrorStrategy} and
	 * its subclasses unless they opt in. Updated only by
	 * {@link #setErrorHandler}; do not assign {@code _errHandler} directly.
	 */
	protected boolean reportMatchRequired;

	/**
	 * Last symbol actually consumed by {@link #consume(Token)}. Used by
	 * {@link #exitRule} so rule-stop assignment does not walk
	 * {@link TokenStream#LT LT(-1)} (off-channel scan on
	 * {@link CommonTokenStream}). Prediction consumes the token stream
	 * directly and does not update this field.
	 */
	protected Token lastConsumed;

	/**
	 * The input stream.
	 *
	 * @see #getInputStream
	 * @see #setInputStream
	 */
	protected TokenStream _input;

	protected final IntegerStack _precedenceStack;
	{
		_precedenceStack = new IntegerStack(8);
		_precedenceStack.push(0);
	}
	/**
	 * The {@link ParserRuleContext} object for the currently executing rule.
	 * This is always non-null during the parsing process.
	 */
	protected ParserRuleContext _ctx;

	/**
	 * Specifies whether or not the parser should construct a parse tree during
	 * the parsing process. The default value is {@code true}.
	 *
	 * @see #getBuildParseTree
	 * @see #setBuildParseTree
	 */
	protected boolean _buildParseTrees = true;


	/**
	 * When {@link #setTrace}{@code (true)} is called, a reference to the
	 * {@link TraceListener} is stored here so it can be easily removed in a
	 * later call to {@link #setTrace}{@code (false)}.
	 */
	TraceListener _tracer;

	/**
	 * The list of {@link ParseTreeListener} listeners registered to receive
	 * events during the parse.
	 *
	 * @see #addParseListener
	 */
	@Nullable
	protected List<ParseTreeListener> _parseListeners;

	/**
	 * The number of syntax errors reported during parsing. This value is
	 * incremented each time {@link #notifyErrorListeners} is called.
	 */
	protected int _syntaxErrors;

	/** Indicates parser has match()ed EOF token. See {@link #exitRule()}. */
	protected boolean matchedEOF;

	public Parser(TokenStream input) {
		setInputStream(input);
	}

	/** reset the parser's state */
	public void reset() {
		if ( getInputStream()!=null ) getInputStream().seek(0);
		_errHandler.reset(this);
		_ctx = null;
		_syntaxErrors = 0;
		matchedEOF = false;
		errorRecoveryMode = false;
		lastConsumed = null;
		setTrace(false);
		_precedenceStack.clear();
		_precedenceStack.push(0);
		ATNSimulator interpreter = getInterpreter();
		if (interpreter != null) {
			interpreter.reset();
		}
	}

	/**
	 * Match current input symbol against {@code ttype}. If the symbol type
	 * matches, {@link #consume} completes the match.
	 * {@link ANTLRErrorStrategy#reportMatch} runs on every success when
	 * {@link ANTLRErrorStrategy#isReportMatchRequired()} is true, and otherwise
	 * only while {@link #errorRecoveryMode} is set.
	 *
	 * <p>If the symbol type does not match,
	 * {@link ANTLRErrorStrategy#recoverInline} is called on the current error
	 * strategy to attempt recovery. If {@link #getBuildParseTree} is
	 * {@code true} and the token index of the symbol returned by
	 * {@link ANTLRErrorStrategy#recoverInline} is -1, the symbol is added to
	 * the parse tree by calling {@link #createErrorNode(ParserRuleContext, Token)} then
	 * {@link ParserRuleContext#addErrorNode(ErrorNode)}.</p>
	 *
	 * @param ttype the token type to match
	 * @return the matched symbol
	 * @throws RecognitionException if the current input symbol did not match
	 * {@code ttype} and the error strategy could not recover from the
	 * mismatched symbol
	 */
	@NotNull
	public Token match(int ttype) throws RecognitionException {
		return ttype == Token.EOF ? _matchEOF() : _match(ttype);
	}

	/**
	 * Match current input symbol as a wildcard. If the symbol type matches
	 * (i.e. has a value greater than 0), {@link #consume} completes the match.
	 * {@link ANTLRErrorStrategy#reportMatch} follows the same rule as
	 * {@link #match(int)}.
	 *
	 * @return the matched symbol
	 * @throws RecognitionException if the current input symbol did not match
	 * a wildcard and the error strategy could not recover from the mismatched
	 * symbol
	 */
	@NotNull
	public Token matchWildcard() throws RecognitionException {
		Token t = _input.LT(1);
		if (t.getType() > 0) {
			if (reportMatchRequired || errorRecoveryMode) {
				_errHandler.reportMatch(this);
			}
			consume(t);
			return t;
		}
		return _matchRecover();
	}

	/**
	 * Internal generated-parser hook: monomorphic non-EOF token match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _match(int ttype) throws RecognitionException {
		Token t = _input.LT(1);
		return t.getType() == ttype ? _consumeMatched(t) : _matchRecover();
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + non-EOF token match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _match(int state, int ttype) throws RecognitionException {
		setState(state);
		return _match(ttype);
	}

	/**
	 * Internal generated-parser hook: dedicated EOF token match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchEOF() throws RecognitionException {
		Token t = _input.LT(1);
		return t.getType() == EOF ? _consumeEOF(t) : _matchRecover();
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + EOF token match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchEOF(int state) throws RecognitionException {
		setState(state);
		return _matchEOF();
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + wildcard match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchWildcard(int state) throws RecognitionException {
		setState(state);
		return matchWildcard();
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + {@code _input.LT(1)} ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _lt1(int state) {
		setState(state);
		return _input.LT(1);
	}

	@NotNull
	private Token _consumeEOF(@NotNull Token t) {
		matchedEOF = true;
		return _consumeMatched(t);
	}

	/**
	 * Internal generated-parser hook: completes a non-EOF set or inverted-set match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSet(@NotNull Token t, boolean matched) throws RecognitionException {
		return matched ? _consumeMatched(t) : _recoverInline();
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + 2-token non-EOF set match.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSet2(int state, int t1, int t2) throws RecognitionException {
		setState(state);
		Token t = _input.LT(1);
		int la = t.getType();
		return _matchSet(t, la == t1 || la == t2);
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + single-word bitmask non-EOF set match.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSetMask(int state, int shift, long mask) throws RecognitionException {
		setState(state);
		Token t = _input.LT(1);
		int d = t.getType() - shift;
		return _matchSet(t, (d & ~0x3f) == 0 && ((1L << d) & mask) != 0L);
	}

	/**
	 * Internal generated-parser hook: completes a set match whose token set includes EOF ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSetEOF(@NotNull Token t, boolean matched) throws RecognitionException {
		if (!matched) return _recoverInline();
		if (t.getType() == EOF) matchedEOF = true;
		return _consumeMatched(t);
	}

	@NotNull
	private Token _consumeMatched(@NotNull Token t) {
		if (reportMatchRequired || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	private void _reportMatchSlow() {
		_errHandler.reportMatch(this);
	}

	@NotNull
	private Token _recoverInline() throws RecognitionException {
		return _errHandler.recoverInline(this);
	}

	@NotNull
	private Token _matchRecover() throws RecognitionException {
		Token t = _errHandler.recoverInline(this);
		if (_buildParseTrees && t.getTokenIndex() == -1) {
			_ctx.addErrorNode(createErrorNode(_ctx, t));
		}
		return t;
	}

	/**
	 * Internal generated-parser hook: monomorphic decision prediction via {@link #_interp} ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final int _adaptivePredict(int decision) {
		return _interp.adaptivePredict(_input, decision, _ctx);
	}

	/**
	 * Internal generated-parser hook: skips {@link ANTLRErrorStrategy#sync} when {@link #errorSyncEnabled} is false.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _sync() {
		if (errorSyncEnabled) _syncSlow();
	}

	/**
	 * Internal generated-parser hook: combined {@link #setState(int)} and {@link #_sync()}.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _sync(int state) {
		setState(state);
		if (errorSyncEnabled) _syncSlow();
	}

	/**
	 * Internal generated-parser hook: combined {@link #setState(int)}, {@link #_sync()}, and prediction ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final int _syncPredict(int state, int decision) {
		setState(state);
		if (errorSyncEnabled) _syncSlow();
		return _adaptivePredict(decision);
	}

	/**
	 * Internal generated-parser hook: zero-allocation LL(1) / warm-SLL prediction
	 * for deferred {@code AltBlock} and left-recursive rules ({@code <= 35 B MaxInlineSize}).
	 * Returns {@code 0} whenever error-sync, cold DFA build, semantic predicates,
	 * full-context conflict resolution, or error listeners require allocating the
	 * authentic rule context before invoking {@link #_syncPredict}.
	 *
	 * @since 4.13.2.20
	 */
	protected final int _syncPredictDeferred(int decState, int decision) {
		if (errorSyncEnabled && !_tryFastSync(decState)) {
			return 0;
		}
		return _interp.tryFastSll(_input, decision);
	}

	private boolean _tryFastSync(int decState) {
		return _errHandler.getClass() == DefaultErrorStrategy.class
			&& ((DefaultErrorStrategy) _errHandler).tryFastSync(this, decState);
	}

	private void _syncSlow() {
		_errHandler.sync(this);
	}

	/**
	 * Internal generated-parser hook: monomorphic precedence check.
	 *
	 * @since 4.13.2.20
	 */
	protected final boolean _prec(int p) {
		return p >= _precedenceStack.peek();
	}

	/**
	 * Internal generated-parser hook: compact {@code catch (RecognitionException)} recovery.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _recover(@NotNull ParserRuleContext localctx, @NotNull RecognitionException re) {
		localctx.exception = re;
		_errHandler.reportError(this, re);
		_errHandler.recover(this, re);
	}

	/**
	 * Internal generated-parser hook: compact LL(1) zero-or-more single-token loop ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final void _matchStar(int startState, int matchState, int loopBackState, int ttype) throws RecognitionException {
		_sync(startState);
		if (_input.LA(1) == ttype) {
			_matchStarLoop(matchState, loopBackState, ttype);
		}
	}

	private void _matchStarLoop(int matchState, int loopBackState, int ttype) throws RecognitionException {
		do {
			_match(matchState, ttype);
			_sync(loopBackState);
		} while (_input.LA(1) == ttype);
	}

	/**
	 * Internal generated-parser hook: compact LL(*) zero-or-more single-token loop ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final void _matchStarPredict(int startState, int matchState, int loopBackState, int decision, int continueAlt, int ttype) throws RecognitionException {
		if (_syncPredict(startState, decision) == continueAlt) {
			_matchStarPredictLoop(matchState, loopBackState, decision, continueAlt, ttype);
		}
	}

	private void _matchStarPredictLoop(int matchState, int loopBackState, int decision, int continueAlt, int ttype) throws RecognitionException {
		do {
			_match(matchState, ttype);
		} while (_syncPredict(loopBackState, decision) == continueAlt);
	}

	/**
	 * Internal generated-parser hook: compact LL(1) single-token optional match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final void _matchOpt(int decState, int matchState, int ttype) throws RecognitionException {
		_sync(decState);
		if (_input.LA(1) == ttype) {
			_match(matchState, ttype);
		}
	}

	/**
	 * Internal generated-parser hook: compact LL(*) single-token optional match ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final void _matchOptPredict(int decState, int matchState, int decision, int alt, int ttype) throws RecognitionException {
		if (_syncPredict(decState, decision) == alt) {
			_match(matchState, ttype);
		}
	}

	/**
	 * Internal generated-parser hook: enters a rule and returns its context ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enter(@NotNull T localctx, int state, int ruleIndex) {
		enterRule(localctx, state, ruleIndex);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: enters a single-outer-alt rule and sets outer alt 1 ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enter1(@NotNull T localctx, int state, int ruleIndex) {
		enterRule(localctx, state, ruleIndex);
		enterOuterAlt(localctx, 1);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: deferred rule entry for LL(1) labeled-alt rules.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _enterDeferred(@NotNull ParserRuleContext localctx, int startState, int ruleIndex, int decState) {
		enterRule(localctx, startState, ruleIndex);
		setState(decState);
		_sync();
	}

	/**
	 * Internal generated-parser hook: direct labeled-alt entry for deferred {@code AltBlock} rules.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterDeferredAlt(@NotNull T localctx, int startState, int ruleIndex, int decState, int altNum) {
		enterRule(localctx, startState, ruleIndex);
		setState(decState);
		localctx.setAltNumber(altNum);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: swaps to a labeled-alt context and returns it.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _swapOuterAlt(@NotNull T localctx, int altNum) {
		enterOuterAlt(localctx, altNum);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: direct primary-alt initialization for deferred left-recursive rules ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterRecAlt(@NotNull T localctx, int decState) {
		setState(decState);
		localctx.start = _input.LT(1);
		localctx.setAltNumber(1);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: initializes a fallback base context in a deferred left-recursive rule without re-pushing precedence.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _enterRecDeferred(@NotNull ParserRuleContext localctx, int startState, int ruleIndex) {
		setState(startState);
		localctx.start = _input.LT(1);
		localctx.setAltNumber(1);
		_ctx = localctx;
	}

	/**
	 * Internal generated-parser hook: cleans up precedence stack and context when a deferred left-recursive rule exits before allocating {@code _localctx}.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _unrollDeferredRec(@Nullable ParserRuleContext _parentctx) {
		_precedenceStack.pop();
		_ctx = _parentctx;
	}

	/**
	 * Track the {@link ParserRuleContext} objects during the parse and hook
	 * them up using the {@link ParserRuleContext#children} list so that it
	 * forms a parse tree. The {@link ParserRuleContext} returned from the start
	 * rule represents the root of the parse tree.
	 *
	 * <p>Note that if we are not building parse trees, rule contexts only point
	 * upwards. When a rule exits, it returns the context but that gets garbage
	 * collected if nobody holds a reference. It points upwards but nobody
	 * points at it.</p>
	 *
	 * <p>When we build parse trees, we are adding all of these contexts to
	 * {@link ParserRuleContext#children} list. Contexts are then not candidates
	 * for garbage collection.</p>
	 */
	public void setBuildParseTree(boolean buildParseTrees) {
		this._buildParseTrees = buildParseTrees;
	}

	/**
	 * Gets whether or not a complete parse tree will be constructed while
	 * parsing. This property is {@code true} for a newly constructed parser.
	 *
	 * @return {@code true} if a complete parse tree will be constructed while
	 * parsing, otherwise {@code false}
	 */
	public boolean getBuildParseTree() {
		return _buildParseTrees;
	}

	/**
	 * Trim the internal lists of the parse tree during parsing to conserve memory.
	 * This property is set to {@code false} by default for a newly constructed parser.
	 *
	 * @param trimParseTrees {@code true} to trim the capacity of the {@link ParserRuleContext#children}
	 * list to its size after a rule is parsed.
	 */
	public void setTrimParseTree(boolean trimParseTrees) {
		if (trimParseTrees) {
			if (getTrimParseTree()) {
				return;
			}

			addParseListener(TrimToSizeListener.INSTANCE);
		}
		else {
			removeParseListener(TrimToSizeListener.INSTANCE);
		}
	}

	/**
	 * @return {@code true} if the {@link ParserRuleContext#children} list is trimmed
	 * using the default {@link Parser.TrimToSizeListener} during the parse process.
	 */
	public boolean getTrimParseTree() {
		return getParseListeners().contains(TrimToSizeListener.INSTANCE);
	}

	@NotNull
    public List<ParseTreeListener> getParseListeners() {
		List<ParseTreeListener> listeners = _parseListeners;
		if (listeners == null) {
			return Collections.emptyList();
		}

		return listeners;
	}

	/**
	 * Registers {@code listener} to receive events during the parsing process.
	 *
	 * <p>To support output-preserving grammar transformations (including but not
	 * limited to left-recursion removal, automated left-factoring, and
	 * optimized code generation), calls to listener methods during the parse
	 * may differ substantially from calls made by
	 * {@link ParseTreeWalker#DEFAULT} used after the parse is complete. In
	 * particular, rule entry and exit events may occur in a different order
	 * during the parse than after the parser. In addition, calls to certain
	 * rule entry methods may be omitted.</p>
	 *
	 * <p>With the following specific exceptions, calls to listener events are
	 * <em>deterministic</em>, i.e. for identical input the calls to listener
	 * methods will be the same.</p>
	 *
	 * <ul>
	 * <li>Alterations to the grammar used to generate code may change the
	 * behavior of the listener calls.</li>
	 * <li>Alterations to the command line options passed to ANTLR 4 when
	 * generating the parser may change the behavior of the listener calls.</li>
	 * <li>Changing the version of the ANTLR Tool used to generate the parser
	 * may change the behavior of the listener calls.</li>
	 * </ul>
	 *
	 * @param listener the listener to add
	 *
	 * @throws NullPointerException if {@code} listener is {@code null}
	 */
	public void addParseListener(@NotNull ParseTreeListener listener) {
		if (listener == null) {
			throw new NullPointerException("listener");
		}

		if (_parseListeners == null) {
			_parseListeners = new ArrayList<>();
		}

		this._parseListeners.add(listener);
	}

	/**
	 * Remove {@code listener} from the list of parse listeners.
	 *
	 * <p>If {@code listener} is {@code null} or has not been added as a parse
	 * listener, this method does nothing.</p>
	 *
	 * @see #addParseListener
	 *
	 * @param listener the listener to remove
	 */
	public void removeParseListener(ParseTreeListener listener) {
		if (_parseListeners != null) {
			if (_parseListeners.remove(listener)) {
				if (_parseListeners.isEmpty()) {
					_parseListeners = null;
				}
			}
		}
	}

	/**
	 * Remove all parse listeners.
	 *
	 * @see #addParseListener
	 */
	public void removeParseListeners() {
		_parseListeners = null;
	}

	/**
	 * Notify any parse listeners of an enter rule event.
	 *
	 * @see #addParseListener
	 */
	protected void triggerEnterRuleEvent() {
		for (ParseTreeListener listener : _parseListeners) {
			listener.enterEveryRule(_ctx);
			_ctx.enterRule(listener);
		}
	}

	/**
	 * Notify any parse listeners of an exit rule event.
	 *
	 * @see #addParseListener
	 */
	protected void triggerExitRuleEvent() {
		// reverse order walk of listeners
		for (int i = _parseListeners.size()-1; i >= 0; i--) {
			ParseTreeListener listener = _parseListeners.get(i);
			_ctx.exitRule(listener);
			listener.exitEveryRule(_ctx);
		}
	}

	/**
	 * Gets the number of syntax errors reported during parsing. This value is
	 * incremented each time {@link #notifyErrorListeners} is called.
	 *
	 * @see #notifyErrorListeners
	 */
	public int getNumberOfSyntaxErrors() {
		return _syntaxErrors;
	}

	public TokenFactory getTokenFactory() {
		return _input.getTokenSource().getTokenFactory();
	}

	/**
	 * The ATN with bypass alternatives is expensive to create so we create it
	 * lazily.
	 *
	 * @throws UnsupportedOperationException if the current parser does not
	 * implement the {@link #getSerializedATN()} method.
	 * @see ATNDeserializationOptions#isGenerateRuleBypassTransitions()
	 */
	@NotNull
	public ATN getATNWithBypassAlts() {
		return ParserDiagnostics.getATNWithBypassAlts(this);
	}

	/**
	 * The preferred method of getting a tree pattern. For example, here's a
	 * sample use:
	 *
	 * <pre>
	 * ParseTree t = parser.expr();
	 * ParseTreePattern p = parser.compileParseTreePattern("&lt;ID&gt;+0", MyParser.RULE_expr);
	 * ParseTreeMatch m = p.match(t);
	 * String id = m.get("ID");
	 * </pre>
	 */
	public ParseTreePattern compileParseTreePattern(String pattern, int patternRuleIndex) {
		return ParserDiagnostics.compileParseTreePattern(this, pattern, patternRuleIndex);
	}

	/**
	 * The same as {@link #compileParseTreePattern(String, int)} but specify a
	 * {@link Lexer} rather than trying to deduce it from this parser.
	 */
	public ParseTreePattern compileParseTreePattern(String pattern, int patternRuleIndex, Lexer lexer) {
		return ParserDiagnostics.compileParseTreePattern(this, pattern, patternRuleIndex, lexer);
	}

	@NotNull
	public ANTLRErrorStrategy getErrorHandler() {
		return _errHandler;
	}

	public void setErrorHandler(@NotNull ANTLRErrorStrategy handler) {
		this._errHandler = handler;
		this.errorSyncEnabled = handler.isSyncRequired();
		this.reportMatchRequired = handler.isReportMatchRequired();
		this.errorRecoveryMode = !this.reportMatchRequired && handler.inErrorRecoveryMode(this);
	}

	/**
	 * Whether generated decision/loop sites should call
	 * {@link ANTLRErrorStrategy#sync}. {@code false} when the installed
	 * handler reports {@link ANTLRErrorStrategy#isSyncRequired()} is false.
	 */
	protected final boolean errorSyncEnabled() {
		return errorSyncEnabled;
	}

	@Override
	public TokenStream getInputStream() {
		return _input;
	}

	/** Set the token stream and reset the parser. */
	public void setInputStream(TokenStream input) {
		this._input = null;
		reset();
		this._input = input;
	}

    /** Match needs to return the current input symbol, which gets put
     *  into the label for the associated token ref; e.g., x=ID.
     */
	@NotNull
    public Token getCurrentToken() {
		return _input.LT(1);
	}

	public final void notifyErrorListeners(@NotNull String msg)	{
		notifyErrorListeners(getCurrentToken(), msg, null);
	}

	public void notifyErrorListeners(@NotNull Token offendingToken, @NotNull String msg,
									 @Nullable RecognitionException e)
	{
		ParserDiagnostics.notifyErrorListeners(this, offendingToken, msg, e);
	}

	/**
	 * Consume and return the {@linkplain #getCurrentToken current symbol}.
	 *
	 * <p>E.g., given the following input with {@code A} being the current
	 * lookahead symbol, this function moves the cursor to {@code B} and returns
	 * {@code A}.</p>
	 *
	 * <pre>
	 *  A B
	 *  ^
	 * </pre>
	 *
	 * If the parser is not in error recovery mode, the consumed symbol is added
	 * to the parse tree using {@link ParserRuleContext#addChild(TerminalNode)}, and
	 * {@link ParseTreeListener#visitTerminal} is called on any parse listeners.
	 * If the parser <em>is</em> in error recovery mode, the consumed symbol is
	 * added to the parse tree using {@link #createErrorNode(ParserRuleContext, Token)} then
     * {@link ParserRuleContext#addErrorNode(ErrorNode)} and
	 * {@link ParseTreeListener#visitErrorNode} is called on any parse
	 * listeners.
	 */
	public Token consume() {
		return consume(_input.LT(1));
	}

	/**
	 * Consume {@code current}, which must be the current {@code LT(1)} symbol.
	 * Used by {@link #match} and generated set-match so the success path does
	 * not look up the same token twice. Not a new public API: generated
	 * parsers (subclasses) call this from the same compilation unit family.
	 */
	protected Token consume(@NotNull Token current) {
		if (current.getType() != EOF) {
			_input.consume();
			lastConsumed = current;
		}
		// Common path: build parse trees with no listeners and not in error recovery.
		// Cold error-recovery and listener notification paths are outlined so this
		// hot method stays compact for inlining into match() and generated matchers.
		if (_buildParseTrees && !reportMatchRequired && !errorRecoveryMode && _parseListeners == null) {
			_ctx.addChild(createTerminalNode(_ctx, current));
		}
		else {
			consumeSlow(current);
		}
		return current;
	}

	private void consumeSlow(@NotNull Token current) {
		List<ParseTreeListener> listeners = _parseListeners;
		if (_buildParseTrees || listeners != null) {
			ParserDiagnostics.consumeBuildTreeSlow(this, current, listeners);
		}
	}

	/** How to create a token leaf node associated with a parent.
	 *  Typically, the terminal node to create is not a function of the parent.
	 *
	 * @since 4.7
	 */
	public TerminalNode createTerminalNode(ParserRuleContext parent, Token t) {
		return new TerminalNodeImpl(t, parent);
	}

	/** How to create an error node, given a token, associated with a parent.
	 *  Typically, the error node to create is not a function of the parent.
	 *
	 * @since 4.7
	 */
	public ErrorNode createErrorNode(ParserRuleContext parent, Token t) {
		ErrorNodeImpl node = new ErrorNodeImpl(t);
		node.setParent(parent);
		return node;
	}

	protected void addContextToParseTree() {
		ParserRuleContext parent = (ParserRuleContext)_ctx.parent;
		// add current context to parent if we have a parent
		if ( parent!=null )	{
			parent.addChild(_ctx);
		}
	}

	/**
	 * Always called by generated parsers upon entry to a rule. Access field
	 * {@link #_ctx} get the current context.
	 */
	public void enterRule(@NotNull ParserRuleContext localctx, int state, int ruleIndex) {
		setState(state);
		localctx.start = _input.LT(1);
		_ctx = localctx;
		enterRuleAttach();
	}

	private void enterRuleAttach() {
		if (_buildParseTrees) addContextToParseTree();
		if (_parseListeners != null) triggerEnterRuleEvent();
	}

	public void enterLeftFactoredRule(ParserRuleContext localctx, int state, int ruleIndex) {
		ParserDiagnostics.enterLeftFactoredRule(this, localctx, state, ruleIndex);
	}

	public void exitRule() {
		Token stop = lastConsumed;
		if (!matchedEOF && _parseListeners == null && stop != null) {
			finishFastExit(stop);
			return;
		}
		ParserDiagnostics.exitRuleSlow(this);
	}

	private void finishFastExit(@NotNull Token stop) {
		ParserRuleContext ctx = _ctx;
		ctx.stop = stop;
		setState(ctx.invokingState);
		_ctx = (ParserRuleContext) ctx.parent;
	}

	public void enterOuterAlt(ParserRuleContext localctx, int altNum) {
		localctx.setAltNumber(altNum);
		// if we have new localctx, make sure we replace existing ctx
		// that is previous child of parse tree
		if ( _ctx != localctx ) {
			replaceOuterAltContext(localctx);
		}
	}

	private void replaceOuterAltContext(ParserRuleContext localctx) {
		if ( _buildParseTrees ) {
			ParserRuleContext parent = (ParserRuleContext)_ctx.parent;
			if ( parent!=null )	{
				parent.replaceLastChild(localctx);
			}
		}
		_ctx = localctx;
	}

	/**
	 * Get the precedence level for the top-most precedence rule.
	 *
	 * @return The precedence level for the top-most precedence rule, or -1 if
	 * the parser context is not nested within a precedence rule.
	 */
	public final int getPrecedence() {
		if (_precedenceStack.isEmpty()) {
			return -1;
		}

		return _precedenceStack.peek();
	}

	/**
	 * @deprecated Use
	 * {@link #enterRecursionRule(ParserRuleContext, int, int, int)} instead.
	 */
	@Deprecated
	public void enterRecursionRule(ParserRuleContext localctx, int ruleIndex) {
		enterRecursionRule(localctx, getATN().ruleToStartState[ruleIndex].stateNumber, ruleIndex, 0);
	}

	public void enterRecursionRule(ParserRuleContext localctx, int state, int ruleIndex, int precedence) {
		setState(state);
		_precedenceStack.push(precedence);
		localctx.start = _input.LT(1);
		_ctx = localctx;
		if (_parseListeners != null) {
			triggerEnterRuleEvent(); // simulates rule entry for left-recursive rules
		}
	}

	/** Like {@link #enterRule} but for recursive rules.
	 *  Make the current context the child of the incoming localctx.
	 */
	public void pushNewRecursionContext(ParserRuleContext localctx, int state, int ruleIndex) {
		ParserRuleContext previous = _ctx;
		previous.parent = localctx;
		previous.invokingState = state;
		Token stop = lastConsumed;
		previous.stop = stop != null ? stop : _input.LT(-1);

		_ctx = localctx;
		_ctx.start = previous.start;
		if (_buildParseTrees) {
			_ctx.addChild(previous);
		}

		if ( _parseListeners != null ) {
			triggerEnterRuleEvent(); // simulates rule entry for left-recursive rules
		}
	}

	public void unrollRecursionContexts(ParserRuleContext _parentctx) {
		_precedenceStack.pop();
		Token stop = lastConsumed;
		_ctx.stop = stop != null ? stop : _input.LT(-1);
		ParserRuleContext retctx = _ctx; // save current ctx (return value)

		// unroll so _ctx is as it was before call to recursive method
		if ( _parseListeners != null ) {
			while ( _ctx != _parentctx ) {
				triggerExitRuleEvent();
				_ctx = (ParserRuleContext)_ctx.parent;
			}
		}
		else {
			_ctx = _parentctx;
		}

		// hook into tree
		retctx.parent = _parentctx;

		if (_buildParseTrees && _parentctx != null) {
			// add return ctx into invoking rule's tree
			_parentctx.addChild(retctx);
		}
	}

	public ParserRuleContext getInvokingContext(int ruleIndex) {
		return ParserDiagnostics.getInvokingContext(this, ruleIndex);
	}

	public ParserRuleContext getContext() {
		return _ctx;
	}

	public void setContext(ParserRuleContext ctx) {
		_ctx = ctx;
	}

	@Override
	public boolean precpred(@Nullable RuleContext localctx, int precedence) {
		return precedence >= _precedenceStack.peek();
	}

	private static final ParserErrorListener EMPTY_PARSER_ERROR_LISTENER = new BaseErrorListener();

	@Override
	public ParserErrorListener getErrorListenerDispatch() {
		if (hasNoErrorListeners()) {
			return EMPTY_PARSER_ERROR_LISTENER;
		}
		return new ProxyParserErrorListener(getErrorListeners());
	}

	public boolean inContext(String context) {
		// TODO: useful in parser?
		return false;
	}

	/**
	 * Checks whether or not {@code symbol} can follow the current state in the
	 * ATN without constructing the complete context-sensitive follow set.
	 */
	public boolean isExpectedToken(int symbol) {
		return ParserDiagnostics.isExpectedToken(this, symbol);
	}

	public boolean isMatchedEOF() {
		return matchedEOF;
	}

	/**
	 * Computes the set of input symbols which could follow the current parser
	 * state and context.
	 *
	 * @see ATN#getExpectedTokens(int, RuleContext)
	 */
	@NotNull
	public IntervalSet getExpectedTokens() {
		return ParserDiagnostics.getExpectedTokens(this);
	}

	@NotNull
	public IntervalSet getExpectedTokensWithinCurrentRule() {
		return ParserDiagnostics.getExpectedTokensWithinCurrentRule(this);
	}

	/** Get a rule's index (i.e., {@code RULE_ruleName} field) or -1 if not found. */
	public int getRuleIndex(String ruleName) {
		return ParserDiagnostics.getRuleIndex(this, ruleName);
	}

	public ParserRuleContext getRuleContext() { return _ctx; }

	/**
	 * Return {@code List<String>} of the rule names in this parser instance
	 * leading up to a call to the current rule.
	 */
	public List<String> getRuleInvocationStack() {
		return ParserDiagnostics.getRuleInvocationStack(this);
	}

	public List<String> getRuleInvocationStack(RuleContext p) {
		return ParserDiagnostics.getRuleInvocationStack(this, p);
	}

	/** For debugging and other purposes. */
	public List<String> getDFAStrings() {
		return ParserDiagnostics.getDFAStrings(this);
	}

	/** For debugging and other purposes. */
	public void dumpDFA() {
		ParserDiagnostics.dumpDFA(this);
	}

	public String getSourceName() {
		return _input.getSourceName();
	}

	@Override
	public ParseInfo getParseInfo() {
		return ParserDiagnostics.getParseInfo(this);
	}

	/** @since 4.3 */
	public void setProfile(boolean profile) {
		ParserDiagnostics.setProfile(this, profile);
	}

	/** Enable or disable a {@link TraceListener} for rule/token tracing. */
	public void setTrace(boolean trace) {
		ParserDiagnostics.setTrace(this, trace);
	}

	/**
	 * Gets whether a {@link TraceListener} is registered as a parse listener
	 * for the parser.
	 *
	 * @see #setTrace(boolean)
	 */
	public boolean isTrace() {
		return ParserDiagnostics.isTrace(this);
	}
}
