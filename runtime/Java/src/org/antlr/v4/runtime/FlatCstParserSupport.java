/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Runtime collaborator bridging {@link Parser} and {@link CommonTokenStream}
 * internals to {@code org.antlr.v4.runtime.tree.flat} without adding fields to
 * {@link Parser}, {@link ParserRuleContext}, or {@link CommonTokenStream}.
 *
 * <p>Provides zero-{@link CommonToken}-allocation packed {@link TokenList}
 * consumption and lookahead on standard {@link CommonTokenStream} pipelines,
 * fast sync checks via {@link DefaultErrorStrategy#tryFastSync}, and cold
 * error-recovery draining.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCstParserSupport {
	private static final int PACKED_REFILL_BATCH = 256;

	/**
	 * Callback receiving terminal, error, and synthetic missing tokens drained
	 * during cold error recovery.
	 *
	 * @since 4.13.2.25
	 */
	public interface LeafSink {
		/**
		 * Appends a matched terminal token index.
		 *
		 * @param tokenIndex stream token index ({@code >= 0})
		 * @since 4.13.2.25
		 */
		void acceptToken(int tokenIndex);

		/**
		 * Appends an extraneous or resynchronized error token index.
		 *
		 * @param tokenIndex stream token index ({@code >= 0})
		 * @since 4.13.2.25
		 */
		void acceptErrorToken(int tokenIndex);

		/**
		 * Appends a synthetic missing token ({@code tokenIndex == -1}).
		 *
		 * @param token synthetic missing token
		 * @since 4.13.2.25
		 */
		void acceptMissingToken(@NotNull Token token);
	}

	/**
	 * Opaque snapshot of {@link Parser} state saved by {@link #beginSession}
	 * and restored by {@link #endSession}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class SessionState {
		@Nullable final ParserRuleContext prevCtx;
		@Nullable final Token prevLastConsumed;
		final boolean prevMatchedEOF;
		final boolean prevBuildParseTrees;
		final int prevState;
		final int prevPrecedenceDepth;

		SessionState(@Nullable ParserRuleContext prevCtx,
					 @Nullable Token prevLastConsumed,
					 boolean prevMatchedEOF,
					 boolean prevBuildParseTrees,
					 int prevState,
					 int prevPrecedenceDepth)
		{
			this.prevCtx = prevCtx;
			this.prevLastConsumed = prevLastConsumed;
			this.prevMatchedEOF = prevMatchedEOF;
			this.prevBuildParseTrees = prevBuildParseTrees;
			this.prevState = prevState;
			this.prevPrecedenceDepth = prevPrecedenceDepth;
		}
	}

	private static final class SpineContext extends ParserRuleContext {
		private final int ruleIndex;

		SpineContext(int ruleIndex, @Nullable ParserRuleContext parent, int invokingState) {
			super(parent, invokingState);
			this.ruleIndex = ruleIndex;
		}

		@Override
		public int getRuleIndex() {
			return ruleIndex;
		}
	}

	private FlatCstParserSupport() {
	}

	/**
	 * Begins a flat CST parse session and returns the saved parser state.
	 *
	 * @param parser active parser
	 * @return saved state snapshot
	 * @since 4.13.2.25
	 */
	@NotNull
	public static SessionState beginSession(@NotNull Parser parser) {
		SessionState snap = new SessionState(
			parser._ctx, parser.lastConsumed, parser.matchedEOF,
			parser._buildParseTrees, parser.getState(), parser._precedenceStack.size());
		parser._ctx = null;
		parser.matchedEOF = false;
		parser.lastConsumed = null;
		return snap;
	}

	/**
	 * Restores parser state saved by {@link #beginSession}.
	 *
	 * @param parser active parser
	 * @param state saved state snapshot
	 * @since 4.13.2.25
	 */
	public static void endSession(@NotNull Parser parser, @NotNull SessionState state) {
		parser._ctx = state.prevCtx;
		parser.lastConsumed = state.prevLastConsumed;
		parser.matchedEOF = state.prevMatchedEOF;
		parser._buildParseTrees = state.prevBuildParseTrees;
		parser.setState(state.prevState);
		while (parser._precedenceStack.size() > state.prevPrecedenceDepth) {
			parser._precedenceStack.pop();
		}
	}

	/**
	 * Returns {@code stream} as a fast base {@link CommonTokenStream}, or
	 * {@code null} if not eligible for packed consumption.
	 *
	 * @param stream token stream
	 * @return eligible {@link CommonTokenStream}, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static CommonTokenStream asFastCommonStream(@Nullable TokenStream stream) {
		if (stream instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) stream;
			if (cts.isBaseStream && cts.tokens == cts.fastTokens) {
				return cts;
			}
		}
		return null;
	}

	/**
	 * Returns {@code LA(1)} without materializing a {@link CommonToken} on a
	 * packed {@link CommonTokenStream}.
	 *
	 * @param stream active token stream
	 * @param fastCommon result of {@link #asFastCommonStream}, or {@code null}
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public static int la1(@NotNull TokenStream stream, @Nullable CommonTokenStream fastCommon) {
		if (fastCommon != null) {
			if (fastCommon.p == -1) {
				CommonTokenStreamCursor.setupOnChannelBase(fastCommon);
			}
			Token cached = fastCommon.cachedLT1;
			if (cached != null) {
				return cached.getType();
			}
			int idx = fastCommon.p;
			TokenList list = fastCommon.fastTokens;
			if (idx >= 0 && idx < list.size) {
				return list.typeAtFast(idx);
			}
		}
		return stream.LA(1);
	}

	/**
	 * Returns the current {@code LT(1)} stream index without materializing a
	 * {@link CommonToken} on a packed {@link CommonTokenStream}.
	 *
	 * @param stream active token stream
	 * @param fastCommon result of {@link #asFastCommonStream}, or {@code null}
	 * @return current token index ({@code >= 0}), or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int currentTokenIndex(@NotNull TokenStream stream, @Nullable CommonTokenStream fastCommon) {
		if (fastCommon != null) {
			if (fastCommon.p == -1) {
				CommonTokenStreamCursor.setupOnChannelBase(fastCommon);
			}
			return fastCommon.p;
		}
		Token t = stream.LT(1);
		return t != null ? t.getTokenIndex() : -1;
	}

	/**
	 * Returns the token index of {@code LT(-1)} without materializing a
	 * {@link CommonToken} on a packed {@link CommonTokenStream}.
	 *
	 * @param stream active token stream
	 * @param fastCommon result of {@link #asFastCommonStream}, or {@code null}
	 * @return {@code LT(-1)} token index, or {@code -1} if none
	 * @since 4.13.2.25
	 */
	public static int ltMinus1Index(@NotNull TokenStream stream, @Nullable CommonTokenStream fastCommon) {
		if (fastCommon != null) {
			int cur = fastCommon.p;
			return cur > 0 ? fastCommon.previousTokenOnChannel(cur - 1, fastCommon.channel) : -1;
		}
		Token prev = stream.LT(-1);
		return prev != null ? prev.getTokenIndex() : -1;
	}

	/**
	 * Consumes the current non-EOF token from a fast {@link CommonTokenStream}
	 * without allocating a {@link CommonToken}, refilling packed 256-token
	 * pages directly across the frontier.
	 *
	 * @param cts eligible {@link CommonTokenStream}
	 * @return consumed token stream index
	 * @since 4.13.2.25
	 */
	public static int consumePacked(@NotNull CommonTokenStream cts) {
		if (cts.p == -1) {
			CommonTokenStreamCursor.setupOnChannelBase(cts);
		}
		final int consumed = cts.p;
		final TokenList list = cts.fastTokens;
		final int ch = cts.channel;
		int next = consumed + 1;
		int sz = list.size;
		if (next < sz) {
			int target = (list.channelAtFast(next) == ch || list.typeAtFast(next) == Token.EOF)
				? next
				: CommonTokenStreamCursor.scanBufferedOnChannelIndex(list, next + 1, sz, ch);
			if (target >= 0) {
				cts.p = target;
				clearCachedTokens(cts);
				return consumed;
			}
			next = sz;
		}
		advancePackedFrontier(cts, list, next, ch);
		return consumed;
	}

	private static void clearCachedTokens(@NotNull CommonTokenStream cts) {
		if (cts.cachedLT1 != null) {
			cts.cachedLT1 = null;
		}
		if (cts.cachedLTMinus1 != null) {
			cts.cachedLTMinus1 = null;
		}
	}

	private static void advancePackedFrontier(@NotNull CommonTokenStream cts,
											  @NotNull TokenList list,
											  int next,
											  int ch)
	{
		clearCachedTokens(cts);
		if (cts.fetchedEOF) {
			cts.p = list.size - 1;
			return;
		}
		Lexer lex = cts.fastPackedLexer;
		if (lex != null && lex.isDirectPackedTokenEligible() && (list.packedMode || list.size == 0)) {
			while (!cts.fetchedEOF) {
				int start = list.size;
				CodePointTokenBatcher.appendPackedBatch(
					cts, PACKED_REFILL_BATCH, lex, list, cts.discardOffChannelTokens, ch);
				int found = CommonTokenStreamCursor.scanBufferedOnChannelIndex(
					list, Math.max(next, start), list.size, ch);
				if (found >= 0) {
					cts.p = found;
					return;
				}
				next = list.size;
			}
			cts.p = list.size - 1;
			return;
		}
		cts.p = CommonTokenStreamCursor.pullNextMatchIndex(cts, list, next, ch);
	}

	/**
	 * Consumes the current non-EOF token from an arbitrary {@link TokenStream}.
	 *
	 * @param stream active token stream
	 * @return consumed token index, or {@code -1} if unindexed
	 * @since 4.13.2.25
	 */
	public static int consumeGeneric(@NotNull TokenStream stream) {
		Token t = stream.LT(1);
		int idx = t != null ? t.getTokenIndex() : -1;
		if (t != null && t.getType() != Token.EOF) {
			stream.consume();
		}
		return idx;
	}

	/**
	 * Reads token type at {@code tokenIndex} without materializing a
	 * {@link CommonToken} when backed by a packed {@link TokenList}.
	 *
	 * @param stream token stream
	 * @param tokenIndex raw token index ({@code >= 0})
	 * @return token type
	 * @since 4.13.2.25
	 */
	public static int tokenTypeAt(@NotNull TokenStream stream, int tokenIndex) {
		if (stream instanceof BufferedTokenStream) {
			BufferedTokenStream bts = (BufferedTokenStream) stream;
			TokenList list = bts.fastTokens;
			if (bts.tokens == list && tokenIndex >= 0 && tokenIndex < list.size) {
				return list.typeAtFast(tokenIndex);
			}
		}
		return stream.get(tokenIndex).getType();
	}

	/**
	 * Creates a materialized spine context node for full-context LL or recovery.
	 *
	 * @param ruleIndex grammar rule index
	 * @param parent parent context, or {@code null}
	 * @param invokingState invoking ATN state
	 * @return spine {@link ParserRuleContext}
	 * @since 4.13.2.25
	 */
	@NotNull
	public static ParserRuleContext createSpineContext(int ruleIndex,
													   @Nullable ParserRuleContext parent,
													   int invokingState)
	{
		return new SpineContext(ruleIndex, parent, invokingState);
	}

	/**
	 * Pushes {@code precedence} onto {@code parser}'s precedence stack.
	 *
	 * @param parser active parser
	 * @param precedence precedence value
	 * @since 4.13.2.25
	 */
	public static void pushPrecedence(@NotNull Parser parser, int precedence) {
		parser._precedenceStack.add(precedence);
	}

	/**
	 * Pops the top precedence value from {@code parser}'s precedence stack.
	 *
	 * @param parser active parser
	 * @since 4.13.2.25
	 */
	public static void popPrecedence(@NotNull Parser parser) {
		parser._precedenceStack.pop();
	}

	/**
	 * Returns whether direct precedence switch dispatch is eligible on {@code parser}.
	 *
	 * @param parser active parser
	 * @return {@code true} if direct precedence dispatch is eligible
	 * @since 4.13.2.25
	 */
	public static boolean canDirectPrecSwitch(@NotNull Parser parser) {
		return parser._canDirectPrecSwitch();
	}

	/**
	 * Records that {@code parser} matched {@link Token#EOF}.
	 *
	 * @param parser active parser
	 * @since 4.13.2.25
	 */
	public static void markMatchedEOF(@NotNull Parser parser) {
		parser.matchedEOF = true;
	}

	/**
	 * Returns whether {@code parser} has matched {@link Token#EOF}.
	 *
	 * @param parser active parser
	 * @return {@code true} if EOF was matched
	 * @since 4.13.2.25
	 */
	public static boolean isMatchedEOF(@NotNull Parser parser) {
		return parser.matchedEOF;
	}

	/**
	 * Invokes {@link ANTLRErrorStrategy#reportMatch} only when required.
	 *
	 * @param parser active parser
	 * @since 4.13.2.25
	 */
	public static void reportMatchIfNeeded(@NotNull Parser parser) {
		if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			parser.ensureErrorHandlerSynced();
			if (parser.reportMatchRequired || parser.errorRecoveryMode) {
				parser._errHandler.reportMatch(parser);
			}
		}
	}

	/**
	 * Returns whether {@code parser} is currently in error-recovery mode
	 * (matching {@code ParserDiagnostics.consumeBuildTreeSlow}).
	 *
	 * @param parser active parser
	 * @return {@code true} if newly consumed tokens should be recorded as errors
	 * @since 4.13.2.25
	 */
	public static boolean isInErrorRecoveryMode(@NotNull Parser parser) {
		if (parser.errorRecoveryMode) {
			return true;
		}
		if (parser.reportMatchRequired) {
			return parser._errHandler.inErrorRecoveryMode(parser);
		}
		return false;
	}

	/**
	 * Returns the stream index of {@code parser.lastConsumed} if it is a
	 * non-EOF token, or {@code -1} otherwise.
	 *
	 * @param parser active parser
	 * @return non-EOF last consumed token index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int lastConsumedTokenIndex(@NotNull Parser parser) {
		Token last = parser.lastConsumed;
		return (last != null && last.getType() != Token.EOF) ? last.getTokenIndex() : -1;
	}

	/**
	 * Returns {@code true} when {@code sync(state)} is a context-free no-op.
	 *
	 * @param parser active parser
	 * @param state ATN decision state
	 * @return {@code true} if sync requires no work
	 * @since 4.13.2.25
	 */
	public static boolean tryFastSyncNoOp(@NotNull Parser parser, int state) {
		ANTLRErrorStrategy h = parser._errHandler;
		if (h == parser.fastNoSyncHandler) {
			return true;
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		return h == des && des.tryFastSync(parser, state);
	}

	/**
	 * Returns {@code true} when deferred {@code laAt(state)} can bypass sync.
	 *
	 * @param parser active parser
	 * @return {@code true} if deferred sync can be skipped
	 * @since 4.13.2.25
	 */
	public static boolean canDeferSyncLa(@NotNull Parser parser) {
		ANTLRErrorStrategy h = parser._errHandler;
		if (h == parser.fastNoSyncHandler) {
			return true;
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		return h == des && des.nextTokensContext == null;
	}

	/**
	 * Zero-allocation warm LL(1)/SLL prediction probe.
	 *
	 * @param parser active parser
	 * @param decision ATN decision index
	 * @return predicted alternative ({@code >= 1}), or {@code 0} on miss
	 * @since 4.13.2.25
	 */
	public static int tryFastSll(@NotNull Parser parser, int decision) {
		return parser._interp.tryFastSll(parser._input, decision);
	}

	/**
	 * Runs full {@code adaptivePredict} with a materialized {@code spine}.
	 *
	 * @param parser active parser
	 * @param decision ATN decision index
	 * @param spine materialized active rule-context spine
	 * @return predicted alternative ({@code >= 1})
	 * @since 4.13.2.25
	 */
	public static int adaptivePredictWithSpine(@NotNull Parser parser,
											   int decision,
											   @NotNull ParserRuleContext spine)
	{
		parser._ctx = spine;
		try {
			return parser._interp.adaptivePredict(parser._input, decision, spine);
		}
		finally {
			parser._ctx = null;
		}
	}

	/**
	 * Runs {@link ANTLRErrorStrategy#sync} with {@code spine} and drains leaves.
	 *
	 * @param parser active parser
	 * @param spine materialized spine
	 * @param sink leaf receiver
	 * @return last non-EOF consumed token index during sync, or {@code -1}
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public static int syncAndDrain(@NotNull Parser parser,
								   @NotNull ParserRuleContext spine,
								   @NotNull LeafSink sink)
		throws RecognitionException
	{
		return FlatCstRecoverySupport.syncAndDrain(parser, spine, sink);
	}

	/**
	 * Runs deferred choice {@link Parser#_syncChoiceMiss()} with {@code spine}.
	 *
	 * @param parser active parser
	 * @param spine materialized spine
	 * @param sink leaf receiver
	 * @return {@code true} if single-token deletion succeeded
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public static boolean syncChoiceMissAndDrain(@NotNull Parser parser,
												 @NotNull ParserRuleContext spine,
												 @NotNull LeafSink sink)
		throws RecognitionException
	{
		return FlatCstRecoverySupport.syncChoiceMissAndDrain(parser, spine, sink);
	}

	/**
	 * Runs {@link ANTLRErrorStrategy#recoverInline} with {@code spine} and
	 * drains recovered leaves into {@code sink}.
	 *
	 * @param parser active parser
	 * @param spine materialized spine
	 * @param sink leaf receiver
	 * @param recordMissingAsError whether to record {@code tokenIndex == -1}
	 *        as a missing error node
	 * @return last real consumed token index, or {@code -1}
	 * @throws RecognitionException if inline recovery fails
	 * @since 4.13.2.25
	 */
	public static int recoverInlineAndDrain(@NotNull Parser parser,
											@NotNull ParserRuleContext spine,
											@NotNull LeafSink sink,
											boolean recordMissingAsError)
		throws RecognitionException
	{
		return FlatCstRecoverySupport.recoverInlineAndDrain(parser, spine, sink, recordMissingAsError);
	}

	/**
	 * Reports and recovers from {@code re} with {@code spine} and drains leaves.
	 *
	 * @param parser active parser
	 * @param re caught recognition exception
	 * @param spine materialized spine
	 * @param sink leaf receiver
	 * @return last real consumed token index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int recoverExceptionAndDrain(@NotNull Parser parser,
											   @NotNull RecognitionException re,
											   @NotNull ParserRuleContext spine,
											   @NotNull LeafSink sink)
	{
		return FlatCstRecoverySupport.recoverExceptionAndDrain(parser, re, spine, sink);
	}

	/**
	 * Throws a {@link NoViableAltException} bound to {@code spine} at {@code state}.
	 *
	 * @param parser active parser
	 * @param state ATN decision state
	 * @param spine materialized spine
	 * @throws NoViableAltException always
	 * @since 4.13.2.25
	 */
	public static void throwNoViableAlt(@NotNull Parser parser,
										int state,
										@NotNull ParserRuleContext spine)
		throws NoViableAltException
	{
		FlatCstRecoverySupport.throwNoViableAlt(parser, state, spine);
	}

	/**
	 * Throws a {@link FailedPredicateException} bound to {@code spine}.
	 *
	 * @param parser active parser
	 * @param state ATN predicate state
	 * @param predicate predicate text, or {@code null}
	 * @param message optional custom failure message, or {@code null}
	 * @param spine materialized spine
	 * @throws FailedPredicateException always
	 * @since 4.13.2.25
	 */
	public static void throwFailedPredicate(@NotNull Parser parser,
											int state,
											@Nullable String predicate,
											@Nullable String message,
											@NotNull ParserRuleContext spine)
		throws FailedPredicateException
	{
		FlatCstRecoverySupport.throwFailedPredicate(parser, state, predicate, message, spine);
	}
}
