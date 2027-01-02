/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTreeListener;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;

/**
 * Package-private parser capability inspection, singleton error-dispatch,
 * error-handler synchronization, and leaf-listener reporting cache for
 * {@link Parser}.
 *
 * <p>Uses per-class {@link ClassValue} caches so dynamically loaded
 * {@link Parser} and {@link ParserErrorListener} subclasses remain freely
 * unloadable without global mutable cache-line contention, eliminates
 * per-parser {@link ProxyParserErrorListener} allocation on the default
 * {@link Recognizer#DEFAULT_LISTENERS} snapshot, and computes a 2-bit
 * reporting mask ({@link #REPORT_CONTEXT_SENSITIVITY}, {@link #REPORT_AMBIGUITY})
 * strictly on leaf {@link ParserErrorListener} runtime classes while treating
 * any user-supplied {@link ProxyParserErrorListener} (whose backing delegate
 * collection may be mutated externally) conservatively as {@link #REPORT_ALL}.</p>
 */
final class ParserErrorDispatchSupport {

	/** Bit flags for unmodified {@link Parser} fast-path hooks. */
	static final int FLAG_DEFAULT_EXPECTED_TOKENS = 1;
	static final int FLAG_DEFAULT_TERMINAL_FACTORY = 2;
	static final int FLAG_DEFAULT_ENTER_OUTER_ALT = 4;
	static final int FLAG_DEFAULT_ERROR_DISPATCH = 8;
	static final int FLAG_DEFAULT_PRECPRED = 16;

	static final ClassValue<Integer> PARSER_FAST_FLAGS = new ClassValue<Integer>() {
		/**
		 * Returns the fast-path flags for parser hooks that {@code type} still inherits from {@link Parser}.
		 * A reflective failure yields {@code 0}.
		 *
		 * @param type parser class to inspect
		 * @return the flag mask, or {@code 0} when the hooks cannot be read
		 */
		@Override
		protected Integer computeValue(Class<?> type) {
			int flags = 0;
			try {
				if (type.getMethod("getExpectedTokens").getDeclaringClass() == Parser.class) {
					flags |= FLAG_DEFAULT_EXPECTED_TOKENS;
				}
				if (type.getMethod("createTerminalNode", ParserRuleContext.class, Token.class).getDeclaringClass() == Parser.class) {
					flags |= FLAG_DEFAULT_TERMINAL_FACTORY;
				}
				if (type.getMethod("enterOuterAlt", ParserRuleContext.class, int.class).getDeclaringClass() == Parser.class) {
					flags |= FLAG_DEFAULT_ENTER_OUTER_ALT;
				}
				if (type.getMethod("getErrorListenerDispatch").getDeclaringClass() == Parser.class) {
					flags |= FLAG_DEFAULT_ERROR_DISPATCH;
				}
				if (type.getMethod("precpred", RuleContext.class, int.class).getDeclaringClass() == Parser.class) {
					flags |= FLAG_DEFAULT_PRECPRED;
				}
			}
			catch (NoSuchMethodException | SecurityException | LinkageError ex) {
				return 0;
			}
			return flags;
		}
	};

	/** Bitmask flag indicating at least one listener overrides {@code reportContextSensitivity}. */
	static final int REPORT_CONTEXT_SENSITIVITY = 1;

	/** Bitmask flag indicating at least one listener overrides {@code reportAmbiguity}. */
	static final int REPORT_AMBIGUITY = 2;

	/** Conservative mask enabling both context-sensitivity and ambiguity reporting. */
	static final int REPORT_ALL = REPORT_CONTEXT_SENSITIVITY | REPORT_AMBIGUITY;

	/** Shared no-op dispatch returned when a parser has zero error listeners. */
	static final ParserErrorListener EMPTY_PARSER_ERROR_LISTENER = new BaseErrorListener();

	/** Shared singleton dispatch for {@link Recognizer#DEFAULT_LISTENERS} ({@link ConsoleErrorListener#INSTANCE}). */
	@SuppressWarnings("unchecked")
	static final ParserErrorListener DEFAULT_ERROR_DISPATCH = new ProxyParserErrorListener(
		Collections.unmodifiableList(Arrays.asList((ANTLRErrorListener<? super Token>[]) Recognizer.DEFAULT_LISTENERS)));

	/**
	 * Immutable JMM-safe cache entry pairing a listener snapshot with its
	 * resolved {@link ParserErrorListener} dispatcher and precomputed 2-bit
	 * reporting mask.
	 */
	static final class ErrorDispatchCache {
		final ANTLRErrorListener<?>[] snapshot;
		final ParserErrorListener dispatch;
		final int reportMask;

		ErrorDispatchCache(@NotNull ANTLRErrorListener<?>[] snapshot,
						   @NotNull ParserErrorListener dispatch,
						   int reportMask)
		{
			this.snapshot = snapshot;
			this.dispatch = dispatch;
			this.reportMask = reportMask;
		}
	}

	/**
	 * Per-leaf-class 2-bit mask caching whether a concrete
	 * {@link ParserErrorListener} class overrides
	 * {@code reportContextSensitivity} or {@code reportAmbiguity} beyond
	 * {@link BaseErrorListener}. Never invoked on {@link ProxyParserErrorListener}
	 * or its subclasses.
	 */
	private static final ClassValue<Integer> LEAF_LISTENER_REPORT_MASK = new ClassValue<Integer>() {
		/**
		 * Returns the reporting mask for a leaf listener class.
		 * A reflective failure yields {@link #REPORT_ALL}.
		 *
		 * @param cls listener class to inspect
		 * @return the mask of overridden report methods, or {@link #REPORT_ALL} when they cannot be read
		 */
		@Override
		protected Integer computeValue(Class<?> cls) {
			int mask = 0;
			try {
				if (cls.getMethod("reportContextSensitivity",
						Parser.class, DFA.class, int.class, int.class, int.class, SimulatorState.class)
					.getDeclaringClass() != BaseErrorListener.class) {
					mask |= REPORT_CONTEXT_SENSITIVITY;
				}
				if (cls.getMethod("reportAmbiguity",
						Parser.class, DFA.class, int.class, int.class, boolean.class, BitSet.class, ATNConfigSet.class)
					.getDeclaringClass() != BaseErrorListener.class) {
					mask |= REPORT_AMBIGUITY;
				}
			}
			catch (NoSuchMethodException | SecurityException | LinkageError ex) {
				return REPORT_ALL;
			}
			return mask;
		}
	};

	private ParserErrorDispatchSupport() {
	}

	/**
	 * Builds an immutable {@link ErrorDispatchCache} for a non-empty,
	 * non-default listener snapshot.
	 */
	@NotNull
	@SuppressWarnings("unchecked")
	static ErrorDispatchCache buildCache(@NotNull ANTLRErrorListener<?>[] snap) {
		ParserErrorListener dispatch;
		if (snap.length == 1 && snap[0] instanceof ParserErrorListener) {
			dispatch = (ParserErrorListener) snap[0];
		}
		else {
			dispatch = new ProxyParserErrorListener(
				Collections.unmodifiableList(Arrays.asList((ANTLRErrorListener<? super Token>[]) snap)));
		}
		return new ErrorDispatchCache(snap, dispatch, computeReportMask(snap));
	}

	/**
	 * Computes the conservative 2-bit reporting mask across all elements of
	 * {@code snap}. Non-{@link ParserErrorListener} entries (such as
	 * {@link ConsoleErrorListener#INSTANCE}) contribute {@code 0}; any
	 * {@link ProxyParserErrorListener} instance conservatively yields
	 * {@link #REPORT_ALL} because its backing collection is caller-owned.
	 */
	static int computeReportMask(@NotNull ANTLRErrorListener<?>[] snap) {
		int mask = 0;
		for (int i = 0; i < snap.length; i++) {
			ANTLRErrorListener<?> listener = snap[i];
			if (!(listener instanceof ParserErrorListener)) {
				continue;
			}
			if (listener instanceof ProxyParserErrorListener) {
				return REPORT_ALL;
			}
			mask |= LEAF_LISTENER_REPORT_MASK.get(listener.getClass());
			if (mask == REPORT_ALL) {
				return REPORT_ALL;
			}
		}
		return mask;
	}

	/**
	 * Process-wide volatile latch remaining {@code false} until a
	 * {@link ResilientErrorStrategy} (or subclass) is actually constructed,
	 * guaranteeing zero resilient-class loading on default and two-stage parses.
	 */
	static volatile boolean anyResilientHandlerConstructed;

	static void setErrorHandler(@NotNull Parser parser, @NotNull ANTLRErrorStrategy handler) {
		parser._errHandler = handler;
		parser.cachedErrorHandler = handler;
		parser.errorSyncEnabled = handler.isSyncRequired();
		parser.reportMatchRequired = handler.isReportMatchRequired();
		parser.fastNoSyncHandler = parser.errorSyncEnabled ? Parser.HANDLER_SLOW_SENTINEL : handler;
		parser.fastNoReportMatchHandler = parser.reportMatchRequired ? Parser.HANDLER_SLOW_SENTINEL : handler;
		parser.fastRawLeafHandler = (!parser.reportMatchRequired && parser.defaultTerminalFactory)
			? handler : Parser.HANDLER_SLOW_SENTINEL;
		parser.errorRecoveryMode = !parser.reportMatchRequired && handler.inErrorRecoveryMode(parser);
		boolean exactDefault = handler.getClass() == DefaultErrorStrategy.class;
		boolean exactFast = exactDefault
			|| (anyResilientHandlerConstructed && isExactResilientOrBounded(handler));
		parser.fastErrorHandler = exactFast
			? (DefaultErrorStrategy) handler
			: Parser.NO_FAST_DES;
		parser.fastDirectPrecHandler = (!parser.errorSyncEnabled || exactFast)
			? handler : Parser.HANDLER_SLOW_SENTINEL;
	}

	private static boolean isExactResilientOrBounded(@NotNull ANTLRErrorStrategy handler) {
		Class<?> c = handler.getClass();
		return c == ResilientErrorStrategy.class || c == BoundedRepairErrorStrategy.class;
	}

	static boolean tryFastSync(@NotNull Parser parser, int decState) {
		parser.ensureErrorHandlerSynced();
		if (!parser.errorSyncEnabled) {
			return true;
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		return des == parser._errHandler && des.tryFastSync(parser, decState);
	}

	static boolean syncChoiceMiss(@NotNull Parser parser) {
		parser.ensureErrorHandlerSynced();
		DefaultErrorStrategy des = parser.fastErrorHandler;
		if (!parser.errorSyncEnabled || parser.errorRecoveryMode
				|| des != parser._errHandler || des.nextTokensContext != null) {
			return false;
		}
		int idx = parser._input.index();
		des.sync(parser);
		return parser._input.index() != idx;
	}

	static void syncSlowFallback(@NotNull Parser parser) {
		parser.ensureErrorHandlerSynced();
		if (!parser.errorSyncEnabled) {
			return;
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		if (des == parser._errHandler) {
			if (!parser.errorRecoveryMode) {
				des.syncFast(parser);
			}
		}
		else {
			parser._errHandler.sync(parser);
		}
	}

	static int syncLaSlowFallback(@NotNull Parser parser) {
		parser.ensureErrorHandlerSynced();
		if (!parser.errorSyncEnabled) {
			return parser._input.LA(1);
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		if (des == parser._errHandler) {
			return parser.errorRecoveryMode
				? parser._input.LA(1)
				: des.syncFast(parser);
		}
		parser._errHandler.sync(parser);
		return parser._input.LA(1);
	}

	static void syncDeferredEntered(@NotNull Parser parser, @NotNull ParserRuleContext entered) {
		try {
			parser._syncSlow();
		}
		catch (RuntimeException | Error t) {
			ParserDiagnostics.rollbackDeferredEnter(parser, entered, !(t instanceof RecognitionException));
			throw t;
		}
	}

	@NotNull
	static <T extends ParserRuleContext> T swapDeferredAltSlow(@NotNull Parser parser,
															   @NotNull ParserRuleContext current,
															   @NotNull T altCtx,
															   int altNum)
	{
		altCtx.copyFrom(current);
		parser.enterOuterAlt(altCtx, altNum);
		return altCtx;
	}

	@NotNull
	static <T extends ParserRuleContext> T enterDeferredError(@NotNull Parser parser,
															  @NotNull T localctx,
															  int startState,
															  int ruleIndex)
	{
		int errState = parser.getState();
		parser.enterRule(localctx, startState, ruleIndex);
		parser.setState(errState);
		return localctx;
	}

	@NotNull
	static <T extends ParserRuleContext> T swapRecAltSlow(@NotNull Parser parser,
														  @NotNull ParserRuleContext current,
														  @NotNull T altCtx)
	{
		altCtx.copyFrom(current);
		parser._ctx = altCtx;
		return altCtx;
	}

	@NotNull
	private static ErrorDispatchCache resolveErrorDispatchCache(@NotNull Parser parser, @NotNull ANTLRErrorListener<?>[] snap) {
		ErrorDispatchCache cached = parser.cachedErrorDispatch;
		if (cached != null && cached.snapshot == snap) {
			return cached;
		}
		ErrorDispatchCache built = buildCache(snap);
		parser.cachedErrorDispatch = built;
		return built;
	}

	@NotNull
	static ParserErrorListener getErrorListenerDispatch(@NotNull Parser parser) {
		ANTLRErrorListener<?>[] snap = parser.getErrorListenersSnapshot();
		if (snap.length == 0) {
			return EMPTY_PARSER_ERROR_LISTENER;
		}
		if (snap == Recognizer.DEFAULT_LISTENERS) {
			return DEFAULT_ERROR_DISPATCH;
		}
		return resolveErrorDispatchCache(parser, snap).dispatch;
	}

	static int resolveReportMaskSlow(@NotNull Parser parser, @NotNull ANTLRErrorListener<?>[] snap) {
		if ((parser.parserFastFlags & FLAG_DEFAULT_ERROR_DISPATCH) == 0) {
			return REPORT_ALL;
		}
		return snap.length == 0 ? 0 : resolveErrorDispatchCache(parser, snap).reportMask;
	}

	static void reset(@NotNull Parser parser) {
		if (parser.getInputStream() != null) {
			parser.getInputStream().seek(0);
		}
		parser._errHandler.reset(parser);
		parser._ctx = null;
		parser._syntaxErrors = 0;
		parser.matchedEOF = false;
		parser.errorRecoveryMode = false;
		parser.lastConsumed = null;
		parser.setTrace(false);
		parser._precedenceStack.clear();
		parser._precedenceStack.push(0);
		ATNSimulator interpreter = parser.getInterpreter();
		if (interpreter != null) {
			interpreter.reset();
		}
	}

	static void triggerEnterRuleEvent(@NotNull Parser parser) {
		for (ParseTreeListener listener : parser._parseListeners) {
			listener.enterEveryRule(parser._ctx);
			parser._ctx.enterRule(listener);
		}
	}

	static void triggerExitRuleEvent(@NotNull Parser parser) {
		for (int i = parser._parseListeners.size() - 1; i >= 0; i--) {
			ParseTreeListener listener = parser._parseListeners.get(i);
			parser._ctx.exitRule(listener);
			listener.exitEveryRule(parser._ctx);
		}
	}

	static void setInputStream(@NotNull Parser parser, @Nullable TokenStream input) {
		parser._input = null;
		parser.fastCommonInput = null;
		parser.reset();
		parser._input = input;
		parser.fastCommonInput = (input != null && input.getClass() == CommonTokenStream.class)
			? (CommonTokenStream) input
			: null;
	}

	@NotNull
	static ErrorNode createErrorNode(@Nullable ParserRuleContext parent, @Nullable Token t) {
		ErrorNodeImpl node = new ErrorNodeImpl(t);
		node.setParent(parent);
		return node;
	}

	/**
	 * Stackless bail signal that distinguishes an internal Stage-1 abort from a user
	 * {@link ParseCancellationException}.
	 *
	 * @since 4.13.2.25
	 */
	static final class TwoStageBailException extends ParseCancellationException {
		private static final long serialVersionUID = 1L;

		TwoStageBailException() {
		}

		/**
		 * Returns this exception without recording a stack trace.
		 *
		 * @return this exception
		 * @since 4.13.2.25
		 */
		@Override
		public Throwable fillInStackTrace() {
			return this;
		}
	}

	/**
	 * Stage-1 error strategy that suppresses reporting and synchronization, then bails
	 * with {@link TwoStageBailException}.
	 *
	 * @since 4.13.2.25
	 */
	static final class SilentBailErrorStrategy extends BailErrorStrategy {
		static final SilentBailErrorStrategy INSTANCE = new SilentBailErrorStrategy();

		SilentBailErrorStrategy() {
		}

		/**
		 * Does nothing.
		 *
		 * @param recognizer parser whose error state would otherwise be cleared
		 * @since 4.13.2.25
		 */
		@Override
		public void reset(Parser recognizer) {
		}

		/**
		 * Reports that this strategy is not recovering.
		 *
		 * @param recognizer parser being queried
		 * @return {@code false}
		 * @since 4.13.2.25
		 */
		@Override
		public boolean inErrorRecoveryMode(Parser recognizer) {
			return false;
		}

		/**
		 * Does nothing.
		 *
		 * @param recognizer parser that matched a token
		 * @since 4.13.2.25
		 */
		@Override
		public void reportMatch(Parser recognizer) {
		}

		/**
		 * Does nothing.
		 *
		 * @param recognizer parser that detected the error
		 * @param e recognition exception that would otherwise be reported
		 * @since 4.13.2.25
		 */
		@Override
		public void reportError(Parser recognizer, RecognitionException e) {
		}

		/**
		 * Aborts the Stage-1 attempt.
		 *
		 * @param recognizer parser that failed
		 * @param e recognition exception that triggered recovery
		 * @throws TwoStageBailException always
		 * @since 4.13.2.25
		 */
		@Override
		public void recover(Parser recognizer, RecognitionException e) {
			throw new TwoStageBailException();
		}

		/**
		 * Aborts the Stage-1 attempt instead of inserting or deleting a token.
		 *
		 * @param recognizer parser that failed to match a token
		 * @return unused; this method always throws
		 * @throws TwoStageBailException always
		 * @since 4.13.2.25
		 */
		@Override
		public Token recoverInline(Parser recognizer) throws RecognitionException {
			throw new TwoStageBailException();
		}
	}

	static void traceEnter(@NotNull Parser parser, @NotNull ParserRuleContext ctx) {
		System.out.println("enter   " + parser.getRuleNames()[ctx.getRuleIndex()]
			+ ", LT(1)=" + parser._input.LT(1).getText());
	}

	static void traceExit(@NotNull Parser parser, @NotNull ParserRuleContext ctx) {
		System.out.println("exit    " + parser.getRuleNames()[ctx.getRuleIndex()]
			+ ", LT(1)=" + parser._input.LT(1).getText());
	}

	static void traceTerminal(@NotNull Parser parser, @NotNull org.antlr.v4.runtime.tree.TerminalNode node) {
		ParserRuleContext parent = (ParserRuleContext) node.getParent().getRuleContext();
		System.out.println("consume " + node.getSymbol() + " rule "
			+ parser.getRuleNames()[parent.getRuleIndex()]);
	}

	static void trimChildren(@NotNull ParserRuleContext ctx) {
		if (ctx.children instanceof SmallChildList) {
			((SmallChildList) ctx.children).trimToSize();
		}
		else if (ctx.children instanceof java.util.ArrayList) {
			((java.util.ArrayList<?>) ctx.children).trimToSize();
		}
	}
}
