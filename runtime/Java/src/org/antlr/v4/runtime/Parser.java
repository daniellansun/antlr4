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
import org.antlr.v4.runtime.dfa.DfaStats;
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

import java.io.PrintStream;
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

	private final int parserFastFlags = ParserErrorDispatchSupport.PARSER_FAST_FLAGS.get(getClass());
	private final boolean defaultTerminalFactory = (parserFastFlags & ParserErrorDispatchSupport.FLAG_DEFAULT_TERMINAL_FACTORY) != 0;
	private final boolean defaultEnterOuterAlt = (parserFastFlags & ParserErrorDispatchSupport.FLAG_DEFAULT_ENTER_OUTER_ALT) != 0;

	final boolean isDefaultExpectedTokens() {
		return (parserFastFlags & ParserErrorDispatchSupport.FLAG_DEFAULT_EXPECTED_TOKENS) != 0;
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

	/** Sentinel indicating that {@link #_errHandler} requires the slow sync or reportMatch path. */
	private static final Object HANDLER_SLOW_SENTINEL = new Object();

	/**
	 * Last handler synchronized into {@link #errorSyncEnabled},
	 * {@link #reportMatchRequired}, and {@link #fastErrorHandler}.
	 */
	@NotNull
	private ANTLRErrorStrategy cachedErrorHandler = _errHandler;

	/**
	 * Equals {@link #_errHandler} iff {@code !errorSyncEnabled} and
	 * {@code _errHandler} has not been reassigned directly, collapsing both
	 * checks into one reference compare so {@link #_syncLa} and {@link #_laAt}
	 * stay strictly within HotSpot C2's 35-byte {@code MaxInlineSize}.
	 */
	private Object fastNoSyncHandler = HANDLER_SLOW_SENTINEL;

	/**
	 * Equals {@link #_errHandler} iff {@code !reportMatchRequired} and
	 * {@code _errHandler} has not been reassigned directly.
	 */
	private Object fastNoReportMatchHandler = _errHandler;

	/**
	 * Equals {@link #_errHandler} iff {@code !reportMatchRequired},
	 * {@link #defaultTerminalFactory} is {@code true}, and {@code _errHandler}
	 * has not been reassigned directly.
	 */
	private Object fastRawLeafHandler = defaultTerminalFactory ? _errHandler : HANDLER_SLOW_SENTINEL;

	/** Sentinel indicating that {@link #_errHandler} is not an exact {@link DefaultErrorStrategy}. */
	private static final DefaultErrorStrategy NO_FAST_DES = new DefaultErrorStrategy();

	/**
	 * Exact {@link DefaultErrorStrategy} reference cached for identity-guarded
	 * fast sync dispatch ({@code fastErrorHandler == _errHandler}), or
	 * {@link #NO_FAST_DES} when another strategy is installed so fast guards
	 * never need a separate null check.
	 */
	@NotNull
	private DefaultErrorStrategy fastErrorHandler = (DefaultErrorStrategy) _errHandler;

	/**
	 * Cached {@link ANTLRErrorStrategy#isSyncRequired()} for the installed
	 * handler. {@link #_sync()} and {@link #_sync(int)} read this flag so the
	 * two-stage SLL path does not pay a virtual call when
	 * {@link BailErrorStrategy} is installed. Updated by
	 * {@link #setErrorHandler} and lazily re-synced if {@link #_errHandler} is
	 * reassigned directly.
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

	/**
	 * Cached exact {@link CommonTokenStream} reference set in
	 * {@link #setInputStream(TokenStream)}. Checked by identity
	 * ({@code cts == _input}) so {@link #consume(Token)} avoids a
	 * per-token {@code getClass()} mirror load and {@code checkcast} while
	 * remaining immune to subclasses reassigning {@link #_input} directly.
	 */
	@Nullable
	private CommonTokenStream fastCommonInput;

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
		if (t.getType() <= 0) return _matchRecover();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: monomorphic non-EOF token match.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _match(int ttype) throws RecognitionException {
		Token t = _input.LT(1);
		if (t.getType() != ttype) return _matchRecover();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + non-EOF token match.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _match(int state, int ttype) throws RecognitionException {
		setState(state);
		Token t = _input.LT(1);
		if (t.getType() != ttype) return _matchRecover();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: fused {@link #setState} + unconditional
	 * non-EOF token consumption at a statically verified LL(1) match site where
	 * {@code LA(1)} was already checked against the expected non-EOF token(s)
	 * with no intervening consumption.
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final Token _consume(int state) {
		setState(state);
		Token t = _input.LT(1);
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: delegates to type-check-free
	 * {@link #_consume(int)} when {@link #enterOuterAlt(ParserRuleContext, int)}
	 * is inherited unmodified from {@link Parser}, and falls back to
	 * {@link #_match(int, int)} otherwise ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final Token _consumeVerified(int state, int ttype) throws RecognitionException {
		if (defaultEnterOuterAlt) {
			return _consume(state);
		}
		return _match(state, ttype);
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
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: completes a non-EOF set or inverted-set match.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSet(@NotNull Token t, boolean matched) throws RecognitionException {
		if (!matched) return _recoverInline();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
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
		if (la != t1 && la != t2) return _recoverInline();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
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
		if ((d & ~0x3f) != 0 || ((1L << d) & mask) == 0L) return _recoverInline();
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	/**
	 * Internal generated-parser hook: completes a set match whose token set includes EOF.
	 *
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final Token _matchSetEOF(@NotNull Token t, boolean matched) throws RecognitionException {
		if (!matched) return _recoverInline();
		if (t.getType() == EOF) matchedEOF = true;
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		return consume(t);
	}

	private void _consumeMatchedAt(int state, @NotNull Token t) {
		setState(state);
		if (_errHandler != fastNoReportMatchHandler || errorRecoveryMode) _reportMatchSlow();
		consume(t);
	}

	private void _reportMatchSlow() {
		ensureErrorHandlerSynced();
		if (reportMatchRequired || errorRecoveryMode) {
			_errHandler.reportMatch(this);
		}
	}

	final void ensureErrorHandlerSynced() {
		ANTLRErrorStrategy h = _errHandler;
		if (cachedErrorHandler != h && h != null) {
			setErrorHandler(h);
		}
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
		if (_errHandler != fastNoSyncHandler) _syncSlow();
	}

	/**
	 * Internal generated-parser hook: combined {@link #setState(int)} and {@link #_sync()}.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _sync(int state) {
		setState(state);
		if (_errHandler != fastNoSyncHandler) _syncSlow();
	}

	/**
	 * Internal generated-parser hook: combined {@link #_sync(int)} and
	 * {@code _input.LA(1)} ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	protected final int _syncLa(int state) {
		setState(state);
		return _errHandler == fastNoSyncHandler ? _input.LA(1) : _syncLaSlow();
	}

	/**
	 * Internal generated-parser hook (deferred choice sync, locked in P1.5):
	 * sets {@code state} and returns {@code _input.LA(1)} directly without
	 * invoking {@link DefaultErrorStrategy#sync} whenever sync is disabled or
	 * an exact {@link DefaultErrorStrategy} has no pending
	 * {@code nextTokensContext} ({@code <= 35 B MaxInlineSize}). Paired with
	 * {@link #_syncChoiceMiss()} exclusively in the {@code default:} /
	 * {@code else} arm of non-nullable {@code LL1AltBlock} choices whose case
	 * labels equal {@code atn.nextTokens(state)}; never extended to star, plus,
	 * optional, or epsilon blocks.
	 *
	 * @since 4.13.2.21
	 */
	protected final int _laAt(int state) {
		setState(state);
		return _errHandler == fastNoSyncHandler ? _input.LA(1) : _laAtSync();
	}

	private int _laAtSync() {
		DefaultErrorStrategy des = fastErrorHandler;
		return (des == _errHandler && des.nextTokensContext == null) ? _input.LA(1) : _syncLaSlow();
	}

	/**
	 * Cold fallback invoked in the {@code default:} / {@code else} arm of a
	 * deferred-sync non-nullable {@code LL1AltBlock} (locked in P1.5; never
	 * used for loops, optionals, or epsilon blocks). Runs
	 * {@link DefaultErrorStrategy#sync} at the current decision state if
	 * {@link #_laAt} deferred it; returns {@code true} iff single-token
	 * deletion advanced the input stream so the caller should re-dispatch the
	 * choice once (or throws {@link InputMismatchException} when deletion
	 * fails).
	 *
	 * @since 4.13.2.21
	 */
	protected final boolean _syncChoiceMiss() {
		ensureErrorHandlerSynced();
		DefaultErrorStrategy des = fastErrorHandler;
		if (!errorSyncEnabled || errorRecoveryMode || des != _errHandler || des.nextTokensContext != null) {
			return false;
		}
		int idx = _input.index();
		des.sync(this);
		return _input.index() != idx;
	}

	/**
	 * Internal generated-parser hook: compact zero-offset 64-bit lookahead
	 * bitmask test ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	protected static boolean _inMask(int la, long mask) {
		return (la & ~0x3f) == 0 && ((1L << la) & mask) != 0L;
	}

	/**
	 * Internal generated-parser hook: compact shifted 64-bit lookahead bitmask
	 * test ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	protected static boolean _inMask(int la, int shift, long mask) {
		int d = la - shift;
		return (d & ~0x3f) == 0 && ((1L << d) & mask) != 0L;
	}

	/**
	 * Internal generated-parser hook: combined {@link #setState(int)}, {@link #_sync()}, and prediction ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.20
	 */
	protected final int _syncPredict(int state, int decision) {
		setState(state);
		if (_errHandler != fastNoSyncHandler) _syncSlow();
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
		if (_errHandler != fastNoSyncHandler && !_tryFastSync(decState)) {
			return 0;
		}
		return _interp.tryFastSll(_input, decision);
	}

	private boolean _tryFastSync(int decState) {
		ensureErrorHandlerSynced();
		if (!errorSyncEnabled) {
			return true;
		}
		DefaultErrorStrategy des = fastErrorHandler;
		return des == _errHandler && des.tryFastSync(this, decState);
	}

	private void _syncSlow() {
		ensureErrorHandlerSynced();
		if (!errorSyncEnabled) {
			return;
		}
		DefaultErrorStrategy des = fastErrorHandler;
		if (des == _errHandler) {
			if (!errorRecoveryMode) {
				des.syncFast(this);
			}
		}
		else {
			_errHandler.sync(this);
		}
	}

	private int _syncLaSlow() {
		ensureErrorHandlerSynced();
		if (!errorSyncEnabled) {
			return _input.LA(1);
		}
		DefaultErrorStrategy des = fastErrorHandler;
		if (des == _errHandler) {
			return errorRecoveryMode
				? _input.LA(1)
				: des.syncFast(this);
		}
		_errHandler.sync(this);
		return _input.LA(1);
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
	 * @param localctx the active rule context whose {@link ParserRuleContext#exception} is recorded
	 * @param re the recognition exception to report and recover from
	 * @since 4.13.2.20
	 */
	protected final void _recover(@NotNull ParserRuleContext localctx, @NotNull RecognitionException re) {
		localctx.exception = re;
		_errHandler.reportError(this, re);
		_errHandler.recover(this, re);
	}

	/**
	 * Internal generated-parser hook: compact LL(1) zero-or-more single-token loop.
	 *
	 * @param startState the ATN decision state reached before testing the loop entry token
	 * @param matchState the ATN state before matching {@code ttype}
	 * @param loopBackState the ATN decision state reached on subsequent loop iterations
	 * @param ttype the expected token type to consume repeatedly
	 * @throws RecognitionException if error synchronization fails
	 * @since 4.13.2.20
	 */
	protected final void _matchStar(int startState, int matchState, int loopBackState, int ttype) throws RecognitionException {
		_sync(startState);
		Token t;
		if ((t = _input.LT(1)).getType() == ttype) _matchStarLoop(matchState, loopBackState, ttype, t);
	}

	private void _matchStarLoop(int matchState, int loopBackState, int ttype, @NotNull Token t) throws RecognitionException {
		do {
			_consumeMatchedAt(matchState, t);
			_sync(loopBackState);
			t = _input.LT(1);
		} while (t.getType() == ttype);
	}

	/**
	 * Internal generated-parser hook: compact LL(*) zero-or-more single-token loop
	 * ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param startState the ATN decision state reached before predicting loop entry
	 * @param matchState the ATN state before matching {@code ttype}
	 * @param loopBackState the ATN decision state reached on subsequent loop iterations
	 * @param decision the ATN decision number controlling loop continuation
	 * @param continueAlt the predicted alternative index that enters or continues the loop
	 * @param ttype the expected token type to consume on each iteration
	 * @throws RecognitionException if prediction or token matching fails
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
	 * Internal generated-parser hook: compact LL(1) single-token optional match
	 * ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param decState the ATN decision state reached before testing the optional token
	 * @param matchState the ATN state before consuming {@code ttype}
	 * @param ttype the optional token type to consume when present at {@code LT(1)}
	 * @throws RecognitionException if error synchronization fails
	 * @since 4.13.2.20
	 */
	protected final void _matchOpt(int decState, int matchState, int ttype) throws RecognitionException {
		_sync(decState);
		Token t;
		if ((t = _input.LT(1)).getType() == ttype) _consumeMatchedAt(matchState, t);
	}

	/**
	 * Internal generated-parser hook: compact LL(*) single-token optional match
	 * ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param decState the ATN decision state reached before predicting the optional branch
	 * @param matchState the ATN state before matching {@code ttype}
	 * @param decision the ATN decision number controlling the optional branch
	 * @param alt the predicted alternative index that matches {@code ttype}
	 * @param ttype the optional token type to match when {@code alt} is selected
	 * @throws RecognitionException if prediction or token matching fails
	 * @since 4.13.2.20
	 */
	protected final void _matchOptPredict(int decState, int matchState, int decision, int alt, int ttype) throws RecognitionException {
		if (_syncPredict(decState, decision) == alt) _match(matchState, ttype);
	}

	/**
	 * Internal generated-parser hook: enters a rule and returns its context
	 * ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param <T> the generated rule context type
	 * @param localctx the newly created rule context to enter
	 * @param state the entry ATN state number
	 * @param ruleIndex the grammar rule index
	 * @return {@code localctx}
	 * @since 4.13.2.20
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enter(@NotNull T localctx, int state, int ruleIndex) {
		enterRule(localctx, state, ruleIndex);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: enters a single-outer-alt rule and sets outer alt 1
	 * ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param <T> the generated rule context type
	 * @param localctx the newly created rule context to enter
	 * @param state the entry ATN state number
	 * @param ruleIndex the grammar rule index
	 * @return {@code localctx}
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
	 * Internal generated-parser hook: enters (when {@code current == null}) or
	 * swaps into a freshly constructed labeled-alt context for a deferred
	 * {@code AltBlock} rule ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterDeferredAlt(
			@Nullable ParserRuleContext current,
			@NotNull T altCtx,
			int startState,
			int ruleIndex,
			int decState,
			int altNum) {
		if (current == null) {
			return _enterDeferredAlt(altCtx, startState, ruleIndex, decState, altNum);
		}
		return _swapDeferredAltSlow(current, altCtx, altNum);
	}

	/**
	 * Internal generated-parser hook: enters (with {@link #_sync()} when
	 * {@code current == null}) or swaps into a freshly constructed labeled-alt
	 * context for a deferred {@code LL1AltBlock} rule.
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterDeferredSyncAlt(
			@Nullable ParserRuleContext current,
			@NotNull T altCtx,
			int startState,
			int ruleIndex,
			int decState,
			int altNum) {
		if (current == null) {
			enterRule(altCtx, startState, ruleIndex);
			setState(decState);
			if (_errHandler != fastNoSyncHandler) _syncDeferredEntered(altCtx);
			altCtx.setAltNumber(altNum);
			return altCtx;
		}
		return _swapDeferredAltSlow(current, altCtx, altNum);
	}

	@NotNull
	private <T extends ParserRuleContext> T _swapDeferredAltSlow(
			@NotNull ParserRuleContext current,
			@NotNull T altCtx,
			int altNum) {
		altCtx.copyFrom(current);
		enterOuterAlt(altCtx, altNum);
		return altCtx;
	}

	/**
	 * Internal generated-parser hook: initializes a fallback base context on
	 * {@code RecognitionException} in a deferred rule while preserving the
	 * failing ATN state number.
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterDeferredError(
			@NotNull T localctx, int startState, int ruleIndex) {
		int errState = getState();
		enterRule(localctx, startState, ruleIndex);
		setState(errState);
		return localctx;
	}

	private void _syncDeferredEntered(@NotNull ParserRuleContext entered) {
		try {
			_syncSlow();
		}
		catch (RuntimeException | Error t) {
			ParserDiagnostics.rollbackDeferredEnter(this, entered, !(t instanceof RecognitionException));
			throw t;
		}
	}

	/** Restores {@link #_ctx} to {@code parent}, clearing {@link #lastConsumed} on root exit. */
	final void _restoreContext(@Nullable ParserRuleContext parent) {
		_ctx = parent;
		if (parent == null) {
			lastConsumed = null;
		}
	}

	/** Initializes a deferred/fallback left-recursive rule context with root-hygiene cleanup. */
	private void _initRecContext(@NotNull ParserRuleContext ctx, int state) {
		setState(state);
		ctx.start = _input.LT(1);
		ctx.setAltNumber(1);
		_ctx = ctx;
		clearRootLastConsumed();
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
		_initRecContext(localctx, decState);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: enters (when {@code current == null}) or
	 * swaps into a freshly constructed primary-alt context for a deferred
	 * left-recursive rule ({@code <= 35 B MaxInlineSize}).
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterRecAlt(
			@Nullable ParserRuleContext current,
			@NotNull T altCtx,
			int decState) {
		if (current == null) {
			_initRecContext(altCtx, decState);
			return altCtx;
		}
		return _swapRecAltSlow(current, altCtx);
	}

	@NotNull
	private <T extends ParserRuleContext> T _swapRecAltSlow(
			@NotNull ParserRuleContext current,
			@NotNull T altCtx) {
		altCtx.copyFrom(current);
		_ctx = altCtx;
		return altCtx;
	}

	/**
	 * Internal generated-parser hook: initializes a fallback base context in a deferred left-recursive rule without re-pushing precedence.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _enterRecDeferred(@NotNull ParserRuleContext localctx, int startState, int ruleIndex) {
		_initRecContext(localctx, startState);
	}

	/**
	 * Internal generated-parser hook: initializes a fallback base context on
	 * {@code RecognitionException} in a deferred left-recursive rule while
	 * preserving the failing ATN state number.
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	protected final <T extends ParserRuleContext> T _enterRecDeferredError(
			@NotNull T localctx, int startState, int ruleIndex) {
		int errState = getState();
		_initRecContext(localctx, startState);
		setState(errState);
		return localctx;
	}

	/**
	 * Internal generated-parser hook: cleans up precedence stack and context when a deferred left-recursive rule exits before allocating {@code _localctx}.
	 *
	 * @since 4.13.2.20
	 */
	protected final void _unrollDeferredRec(@Nullable ParserRuleContext _parentctx) {
		_precedenceStack.pop();
		_restoreContext(_parentctx);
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
		ParserDiagnostics.setTrimParseTree(this, trimParseTrees);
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
		return listeners == null ? Collections.<ParseTreeListener>emptyList() : listeners;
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
	 * during the parse than after the parse. In addition, calls to certain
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
	 * @throws NullPointerException if {@code listener} is {@code null}
	 */
	public void addParseListener(@NotNull ParseTreeListener listener) {
		ParserDiagnostics.addParseListener(this, listener);
	}

	/**
	 * Remove {@code listener} from the list of parse listeners.
	 *
	 * <p>If {@code listener} is {@code null} or has not been added as a parse
	 * listener, this method does nothing.</p>
	 *
	 * @param listener the listener to remove
	 * @see #addParseListener
	 */
	public void removeParseListener(ParseTreeListener listener) {
		ParserDiagnostics.removeParseListener(this, listener);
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

	@Override
	public TokenFactory getTokenFactory() { return _input.getTokenSource().getTokenFactory(); }

	/**
	 * Sets the {@link TokenFactory} on the active token stream's source
	 * (requires non-null {@code _input}).
	 * @param factory token factory
	 * @since 4.13.2.24
	 */
	@Override
	public void setTokenFactory(TokenFactory factory) { _input.getTokenSource().setTokenFactory(factory); }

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
		this.cachedErrorHandler = handler;
		this.errorSyncEnabled = handler.isSyncRequired();
		this.reportMatchRequired = handler.isReportMatchRequired();
		this.fastNoSyncHandler = this.errorSyncEnabled ? HANDLER_SLOW_SENTINEL : handler;
		this.fastNoReportMatchHandler = this.reportMatchRequired ? HANDLER_SLOW_SENTINEL : handler;
		this.fastRawLeafHandler = (!this.reportMatchRequired && this.defaultTerminalFactory)
			? handler : HANDLER_SLOW_SENTINEL;
		this.errorRecoveryMode = !this.reportMatchRequired && handler.inErrorRecoveryMode(this);
		this.fastErrorHandler = handler.getClass() == DefaultErrorStrategy.class
			? (DefaultErrorStrategy) handler
			: NO_FAST_DES;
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
	public TokenStream getInputStream() { return _input; }

	/**
	 * Alias for {@link #getInputStream()}.
	 * @return active token stream
	 * @since 4.13.2.24
	 */
	public TokenStream getTokenStream() { return getInputStream(); }

	/**
	 * Alias for {@link #setInputStream(TokenStream)}.
	 * @param input token stream
	 * @since 4.13.2.24
	 */
	public void setTokenStream(TokenStream input) { setInputStream(input); }

	/** Set the token stream and reset the parser. */
	public void setInputStream(TokenStream input) {
		this._input = null;
		this.fastCommonInput = null;
		reset();
		this._input = input;
		this.fastCommonInput = (input != null && input.getClass() == CommonTokenStream.class)
			? (CommonTokenStream) input
			: null;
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
	 * Single unified consumption path shared by {@link #match}, generated
	 * matchers, and {@link #consume()}. Uses identity-guarded
	 * {@link CommonTokenStream#consumeNonEOF(Token)} and lazy parse-tree leaf
	 * storage ({@link SmallChildList}) when {@link #createTerminalNode}
	 * is unoverridden and no listeners or recovery hooks are active.
	 */
	protected Token consume(@NotNull Token current) {
		if (current.getType() != EOF) {
			CommonTokenStream cts = fastCommonInput;
			if (cts == _input) {
				cts.consumeNonEOF(current);
			}
			else {
				_input.consume();
			}
			lastConsumed = current;
		}
		// Common path: build parse trees with default terminal factory, no listeners,
		// and not in error recovery. Outlined slow path keeps consume() compact for C2.
		if (_buildParseTrees && !errorRecoveryMode && _parseListeners == null
				&& _errHandler == fastRawLeafHandler) {
			_ctx.addRawTokenChild(current);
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
		else {
			clearRootLastConsumed();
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
		else clearRootLastConsumed();
		if (_parseListeners != null) triggerEnterRuleEvent();
	}

	final void clearRootLastConsumed() {
		if (_ctx.parent == null && lastConsumed != null) {
			lastConsumed = null;
		}
	}

	public void enterLeftFactoredRule(ParserRuleContext localctx, int state, int ruleIndex) {
		ParserDiagnostics.enterLeftFactoredRule(this, localctx, state, ruleIndex);
	}

	public void exitRule() {
		Token stop = lastConsumed;
		if (!matchedEOF && _parseListeners == null && stop != null) {
			ParserRuleContext ctx = _ctx;
			if (ctx.parent != null) {
				finishFastExit(ctx, stop);
				return;
			}
		}
		ParserDiagnostics.exitRuleSlow(this);
	}

	private void finishFastExit(@NotNull ParserRuleContext ctx, @NotNull Token stop) {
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
		clearRootLastConsumed();
		if (_parseListeners != null) triggerEnterRuleEvent();
	}

	/** Like {@link #enterRule} but for recursive rules.
	 *  Make the current context the child of the incoming localctx.
	 */
	public void pushNewRecursionContext(ParserRuleContext localctx, int state, int ruleIndex) {
		ParserRuleContext previous = _ctx;
		previous.parent = localctx;
		previous.invokingState = state;
		Token stop = lastConsumed;
		previous.stop = stop != null ? stop : _ltMinus1Slow();
		_ctx = localctx;
		localctx.start = previous.start;
		if (_buildParseTrees) localctx.addChild(previous);
		if (_parseListeners != null) triggerEnterRuleEvent();
	}

	private Token _ltMinus1Slow() { return _input.LT(-1); }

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

		// hook into tree
		retctx.parent = _parentctx;

		if (_buildParseTrees && _parentctx != null) {
			_ctx = _parentctx;
			// add return ctx into invoking rule's tree
			_parentctx.addChild(retctx);
		}
		else {
			_restoreContext(_parentctx);
		}
	}

	public ParserRuleContext getInvokingContext(int ruleIndex) {
		return ParserDiagnostics.getInvokingContext(this, ruleIndex);
	}

	public ParserRuleContext getContext() { return _ctx; }
	public void setContext(ParserRuleContext ctx) { _ctx = ctx; }
	@Override public boolean precpred(@Nullable RuleContext localctx, int precedence) {
		return precedence >= _precedenceStack.peek();
	}

	private volatile ParserErrorDispatchSupport.ErrorDispatchCache cachedErrorDispatch;

	@Override
	void onErrorListenersChanged() {
		cachedErrorDispatch = null;
	}

	@NotNull
	private ParserErrorDispatchSupport.ErrorDispatchCache resolveErrorDispatchCache(@NotNull ANTLRErrorListener<?>[] snap) {
		ParserErrorDispatchSupport.ErrorDispatchCache cached = cachedErrorDispatch;
		if (cached != null && cached.snapshot == snap) {
			return cached;
		}
		ParserErrorDispatchSupport.ErrorDispatchCache built = ParserErrorDispatchSupport.buildCache(snap);
		cachedErrorDispatch = built;
		return built;
	}

	@Override
	public ParserErrorListener getErrorListenerDispatch() {
		ANTLRErrorListener<?>[] snap = getErrorListenersSnapshot();
		if (snap.length == 0) {
			return ParserErrorDispatchSupport.EMPTY_PARSER_ERROR_LISTENER;
		}
		if (snap == DEFAULT_LISTENERS) {
			return ParserErrorDispatchSupport.DEFAULT_ERROR_DISPATCH;
		}
		return resolveErrorDispatchCache(snap).dispatch;
	}

	private int resolveReportMaskSlow(@NotNull ANTLRErrorListener<?>[] snap) {
		if ((parserFastFlags & ParserErrorDispatchSupport.FLAG_DEFAULT_ERROR_DISPATCH) == 0) {
			return ParserErrorDispatchSupport.REPORT_ALL;
		}
		return snap.length == 0 ? 0 : resolveErrorDispatchCache(snap).reportMask;
	}

	/**
	 * Internal runtime hook returning the conservative 2-bit reporting mask for
	 * active error listeners ({@code 1} = {@code reportContextSensitivity},
	 * {@code 2} = {@code reportAmbiguity}). Kept {@code <= 35 B} for HotSpot C2
	 * {@code MaxInlineSize}.
	 *
	 * @return 2-bit reporting mask ({@code 0..3})
	 * @since 4.13.2.24
	 */
	public final int _getErrorListenerReportMask() {
		ANTLRErrorListener<?>[] snap = getErrorListenersSnapshot();
		if (snap == DEFAULT_LISTENERS
			&& (parserFastFlags & ParserErrorDispatchSupport.FLAG_DEFAULT_ERROR_DISPATCH) != 0) {
			return 0;
		}
		return resolveReportMaskSlow(snap);
	}

	/**
	 * Collects an immutable pull-based {@link DfaStats} snapshot with rule names attached.
	 *
	 * @return pull-based parser DFA statistics snapshot
	 * @since 4.13.2.24
	 */
	@NotNull
	public DfaStats getDfaStats() {
		ATN atn = getATN();
		return atn != null ? atn.getDfaStats(getRuleNames()) : DfaStats.fromDfas(null, false, null, 0, 0L, 0L);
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

	/**
	 * Dumps non-empty decision DFAs to {@link System#out} for debugging and
	 * diagnostic inspection.
	 */
	public void dumpDFA() {
		ParserDiagnostics.dumpDFA(this);
	}

	/**
	 * Dumps non-empty decision DFAs to {@code out}.
	 *
	 * @param out the target stream receiving formatted DFA descriptions
	 * @since 4.13.2.24
	 */
	public void dumpDFA(@NotNull PrintStream out) {
		ParserDiagnostics.dumpDFA(this, out);
	}

	public String getSourceName() {
		return _input.getSourceName();
	}

	@Override
	public ParseInfo getParseInfo() {
		return ParserDiagnostics.getParseInfo(this);
	}

	/**
	 * Enables or disables {@link org.antlr.v4.runtime.atn.ProfilingATNSimulator}
	 * decision profiling on this parser instance.
	 *
	 * @param profile {@code true} to enable profiling; {@code false} to restore
	 *                the standard {@link ParserATNSimulator}
	 * @since 4.3
	 */
	public void setProfile(boolean profile) {
		ParserDiagnostics.setProfile(this, profile);
	}

	/**
	 * Enables or disables a {@link TraceListener} for rule entry, rule exit,
	 * and token consumption tracing.
	 *
	 * @param trace {@code true} to attach a {@link TraceListener}; {@code false}
	 *              to detach any previously attached tracer
	 * @see #isTrace()
	 */
	public void setTrace(boolean trace) {
		ParserDiagnostics.setTrace(this, trace);
	}

	/**
	 * Gets whether a {@link TraceListener} is registered as a parse listener
	 * for the parser.
	 *
	 * @return {@code true} if tracing is currently enabled
	 * @see #setTrace(boolean)
	 */
	public boolean isTrace() {
		return ParserDiagnostics.isTrace(this);
	}
}
