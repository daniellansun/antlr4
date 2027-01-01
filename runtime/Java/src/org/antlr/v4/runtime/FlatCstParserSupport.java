/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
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
		@Nullable TokenList cursorList;
		@Nullable long[] curPageA;
		int curPageBase;
		int curPageLimit;
		int curPackedSize;
		int curModCount;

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
		int ruleIndex;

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
		return FlatCstRecoverySupport.beginSession(parser);
	}

	/**
	 * Restores parser state saved by {@link #beginSession}.
	 *
	 * @param parser active parser
	 * @param state saved state snapshot
	 * @since 4.13.2.25
	 */
	public static void endSession(@NotNull Parser parser, @NotNull SessionState state) {
		FlatCstRecoverySupport.endSession(parser, state);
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
	 * Estimates an initial SoA node capacity for {@code stream} in {@code O(1)}
	 * without allocating or lexing.
	 *
	 * @param stream token stream, or {@code null}
	 * @return suggested initial node array length ({@code >= 64})
	 * @since 4.13.2.25
	 */
	public static int estimateInitialNodeCap(@Nullable TokenStream stream) {
		return FlatCstRecoverySupport.estimateInitialNodeCap(stream);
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
			int idx = fastCommon.p;
			TokenList list = fastCommon.fastTokens;
			if (idx >= 0 && idx < list.size) {
				return list.typeAtFast(idx);
			}
		}
		return FlatCstRecoverySupport.la1Slow(stream, fastCommon);
	}

	/**
	 * Hot {@code <= 35 B} {@code LA(1)} lookup on an eligible
	 * {@link CommonTokenStream}.
	 *
	 * @param cts eligible {@link CommonTokenStream}
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public static int fastLa1(@NotNull CommonTokenStream cts) {
		int idx = cts.p;
		TokenList list = cts.fastTokens;
		if (idx >= 0 && idx < list.size) {
			return list.typeAtFast(idx);
		}
		return FlatCstRecoverySupport.la1Slow(cts, cts);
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
			int p = fastCommon.p;
			if (p >= 0) {
				return p;
			}
		}
		return FlatCstRecoverySupport.currentTokenIndexSlow(stream, fastCommon);
	}

	/**
	 * Hot {@code <= 35 B} current token-index lookup on an eligible
	 * {@link CommonTokenStream}.
	 *
	 * @param cts eligible {@link CommonTokenStream}
	 * @return current token index ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public static int fastCurrentTokenIndex(@NotNull CommonTokenStream cts) {
		int p = cts.p;
		return p >= 0 ? p : FlatCstRecoverySupport.currentTokenIndexSlow(cts, cts);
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
	 * Fused happy-path non-EOF token match and packed consumption reading
	 * {@code pageA[off]} and {@code pageA[off + 1]} directly from the same L1
	 * cache line when operating on pure compact packed pages.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param ttype expected non-EOF token type
	 * @return consumed token stream index ({@code >= 0}), or {@code -1} to fall
	 *         back to slow matching / recovery
	 * @since 4.13.2.25
	 */
	public static int tryMatchPacked(@NotNull Parser parser, @NotNull CommonTokenStream cts, int ttype) {
		if (ttype <= 0 || parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			return -1;
		}
		if (list.packedMode && list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
			int page = cur >>> TokenList.PACKED_SHIFT;
			if (list.packedMetaB[page] == null) {
				int off = cur & TokenList.PACKED_MASK;
				long[] pageA = list.packedMetaA[page];
				if ((((int) ((pageA[off] >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) != ttype) {
					return -1;
				}
				if (off < TokenList.PACKED_MASK && cur + 1 < sz
					&& ((int) ((pageA[off + 1] >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == cts.channel
					&& cts.cachedLT1 == null && cts.cachedLTMinus1 == null) {
					cts.p = cur + 1;
					return cur;
				}
				return FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, cur + 1, cts.channel, 0);
			}
		}
		return FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, cur + 1, cts.channel, ttype);
	}

	/**
	 * Fused happy-path verified non-EOF packed token consumption reading
	 * {@code pageA[off + 1]} directly on pure compact packed pages.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @return consumed token stream index ({@code >= 0}), or {@code -1} to fall
	 *         back to slow consumption
	 * @since 4.13.2.25
	 */
	public static int tryConsumePacked(@NotNull Parser parser, @NotNull CommonTokenStream cts) {
		if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			return -1;
		}
		if (list.packedMode && list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
			int page = cur >>> TokenList.PACKED_SHIFT;
			int off = cur & TokenList.PACKED_MASK;
			if (off < TokenList.PACKED_MASK && cur + 1 < sz && list.packedMetaB[page] == null
				&& ((int) ((list.packedMetaA[page][off + 1] >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == cts.channel
				&& cts.cachedLT1 == null && cts.cachedLTMinus1 == null) {
				cts.p = cur + 1;
				return cur;
			}
		}
		return FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, cur + 1, cts.channel, 0);
	}

	/**
	 * Fused happy-path 2-token set match and packed consumption.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param t1 first expected token type
	 * @param t2 second expected token type
	 * @return consumed token stream index ({@code >= 0}), or {@code -1} on miss/slow path
	 * @since 4.13.2.25
	 */
	public static int tryMatchSet2Packed(@NotNull Parser parser, @NotNull CommonTokenStream cts, int t1, int t2) {
		if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			return -1;
		}
		int la = list.typeAtFast(cur);
		if (la != t1 && la != t2) {
			return -1;
		}
		return advancePackedAt(cts, list, cur);
	}

	/**
	 * Fused happy-path single-word bitmask set match and packed consumption.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param shift base token type shift
	 * @param mask 64-bit token mask
	 * @return consumed token stream index ({@code >= 0}), or {@code -1} on miss/slow path
	 * @since 4.13.2.25
	 */
	public static int tryMatchSetMaskPacked(@NotNull Parser parser,
											@NotNull CommonTokenStream cts,
											int shift,
											long mask)
	{
		if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			return -1;
		}
		int d = list.typeAtFast(cur) - shift;
		if ((d & ~0x3f) != 0 || ((1L << d) & mask) == 0L) {
			return -1;
		}
		return advancePackedAt(cts, list, cur);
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
		return advancePackedAt(cts, cts.fastTokens, cts.p);
	}

	private static int advancePackedAt(@NotNull CommonTokenStream cts, @NotNull TokenList list, int consumed) {
		int next = consumed + 1;
		if (next < list.size && list.channelAtFast(next) == cts.channel) {
			cts.p = next;
			if (cts.cachedLT1 != null) {
				cts.cachedLT1 = null;
			}
			if (cts.cachedLTMinus1 != null) {
				cts.cachedLTMinus1 = null;
			}
			return consumed;
		}
		return FlatCstRecoverySupport.advancePackedSlow(cts, list, consumed, next, cts.channel, 0);
	}

	/**
	 * Consumes the current non-EOF token from an arbitrary {@link TokenStream}.
	 *
	 * @param stream active token stream
	 * @return consumed token index, or {@code -1} if unindexed
	 * @since 4.13.2.25
	 */
	public static int consumeGeneric(@NotNull TokenStream stream) {
		return FlatCstRecoverySupport.consumeGeneric(stream);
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
	 * Resets a reusable transient spine context in place for non-escaping
	 * full-context {@code adaptivePredict} calls.
	 *
	 * @param ctx existing spine context created by {@link #createSpineContext}
	 * @param ruleIndex grammar rule index
	 * @param parent parent context, or {@code null}
	 * @param invokingState invoking ATN state
	 * @since 4.13.2.25
	 */
	public static void resetSpineContext(@NotNull ParserRuleContext ctx,
										 int ruleIndex,
										 @Nullable ParserRuleContext parent,
										 int invokingState)
	{
		SpineContext sc = (SpineContext) ctx;
		sc.ruleIndex = ruleIndex;
		sc.parent = parent;
		sc.invokingState = invokingState;
	}

	/**
	 * Returns {@code true} when transient spine contexts passed to
	 * {@code adaptivePredict} are guaranteed not to escape into custom error
	 * listeners or custom simulator subclasses on normal return.
	 *
	 * @param parser active parser
	 * @return {@code true} if transient prediction spine reuse is sound
	 * @since 4.13.2.25
	 */
	public static boolean canReusePredictSpine(@NotNull Parser parser) {
		ANTLRErrorListener<?>[] snap = parser.getErrorListenersSnapshot();
		return (snap == Recognizer.DEFAULT_LISTENERS || snap.length == 0)
			&& parser._interp != null
			&& parser._interp.getClass() == ParserATNSimulator.class;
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
	 * Returns whether {@code parser} currently has any registered parse listeners
	 * without allocating or calling through an interface wrapper.
	 *
	 * @param parser active parser
	 * @return {@code true} if one or more parse listeners are attached
	 * @since 4.13.2.25
	 */
	public static boolean hasParseListeners(@NotNull Parser parser) {
		return parser._parseListeners != null && !parser._parseListeners.isEmpty();
	}

	/**
	 * Returns whether {@code parser}'s listener and error-handler state allows
	 * direct precedence switch dispatch (paired with a simulator eligibility check).
	 *
	 * @param parser active parser
	 * @return {@code true} when parser-level direct precedence preconditions hold
	 * @since 4.13.2.25
	 */
	public static boolean isDirectPrecParserEligible(@NotNull Parser parser) {
		return parser._parseListeners == null && parser._errHandler == parser.fastDirectPrecHandler;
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
	 * Zero-allocation sync probe for {@code (state, la)} returning:
	 * <ul>
	 *   <li>{@code 2}: sync is a no-op (preserve any deferred latch)</li>
	 *   <li>{@code 1}: {@code la} is directly expected (clear any deferred latch)</li>
	 *   <li>{@code 0}: state is nullable via epsilon and {@code nextTokensContext} is unset
	 *       (caller should latch deferred sync without allocating a spine)</li>
	 *   <li>{@code -1}: fall back to full sync / recovery</li>
	 * </ul>
	 *
	 * @param parser active parser
	 * @param state ATN decision state
	 * @param la pre-fetched {@code LA(1)} token type
	 * @return probe code in {@code {-1, 0, 1, 2}}
	 * @since 4.13.2.25
	 */
	public static int fastSyncProbe(@NotNull Parser parser, int state, int la) {
		ANTLRErrorStrategy h = parser._errHandler;
		if (h == parser.fastNoSyncHandler) {
			return 2;
		}
		DefaultErrorStrategy des = parser.fastErrorHandler;
		if (h == des) {
			if (des.errorRecoveryMode) {
				return 2;
			}
			ATNStaticSummary summary = parser.getATN().getStaticSummary();
			if (summary != null) {
				int probe = summary.probeStateSync(state, la);
				if (probe > 0) {
					des.clearNextTokensContext();
					return 1;
				}
				if (probe == 0) {
					return des.nextTokensContext != null ? 2 : (des.isBaseStrategy ? 0 : -1);
				}
			}
		}
		return -1;
	}

	/**
	 * Installs a lazily materialized epsilon-sync context onto
	 * {@link DefaultErrorStrategy} right before cold error recovery runs.
	 *
	 * @param parser active parser
	 * @param state latched ATN decision state
	 * @param spine materialized rule-context spine
	 * @since 4.13.2.25
	 */
	public static void installDeferredNextTokens(@NotNull Parser parser,
												 int state,
												 @Nullable ParserRuleContext spine)
	{
		DefaultErrorStrategy des = parser.fastErrorHandler;
		if (des != null && parser._errHandler == des && des.nextTokensContext == null) {
			des.nextTokensContext = spine;
			des.nextTokensState = state;
			if (!des.isBaseStrategy) {
				des.onLatchNextTokens(parser);
			}
		}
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
	 * <p>Callers mirror compiled {@link Parser} semantics: pass {@code true} for
	 * single-token, EOF, and wildcard misses ({@code Parser._matchRecover()}) and
	 * {@code false} for token-set misses ({@link Parser#_matchSet} /
	 * {@code _recoverInline()}, which do not attach synthetic missing error nodes).</p>
	 *
	 * @param parser active parser
	 * @param spine materialized spine
	 * @param sink leaf receiver
	 * @param recordMissingAsError whether to record {@code tokenIndex == -1}
	 *        as a missing error node ({@code true} for single-token/EOF/wildcard,
	 *        {@code false} for set misses)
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

	/**
	 * Fused happy-path soft-keyword match and packed consumption verifying both
	 * token type and exact text without allocating a {@link CommonToken} or
	 * {@link String} slice.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param ttype expected non-EOF token type
	 * @param literal expected soft-keyword surface text
	 * @return consumed token stream index ({@code >= 0}), or {@code -1} on miss/slow path
	 * @since 4.13.2.25
	 */
	public static int tryMatchKwPacked(@NotNull Parser parser,
									   @NotNull CommonTokenStream cts,
									   int ttype,
									   @NotNull String literal)
	{
		if (ttype <= 0 || parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= list.size
			|| list.typeAtFast(cur) != ttype
			|| !TokenListSupport.textEqualsAt(list, cur, literal)) {
			return -1;
		}
		return advancePackedAt(cts, list, cur);
	}

	/**
	 * Cold soft-keyword match and error recovery bridge draining matched, error,
	 * or missing tokens into {@code sink}.
	 *
	 * @param parser active parser
	 * @param state ATN state number
	 * @param ttype expected token type
	 * @param literal expected soft-keyword text
	 * @param spine materialized active spine
	 * @param sink flat-CST leaf sink
	 * @return last real non-EOF token index consumed, or {@code -1}
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public static int matchKwAndDrain(@NotNull Parser parser,
									  int state,
									  int ttype,
									  @NotNull String literal,
									  @NotNull ParserRuleContext spine,
									  @NotNull LeafSink sink)
		throws RecognitionException
	{
		return FlatCstRecoverySupport.matchKwAndDrain(parser, state, ttype, literal, spine, sink);
	}

	/**
	 * Cached active-page {@code LA(1)} lookup backed by {@code state}.
	 *
	 * @param cts eligible {@link CommonTokenStream}
	 * @param state active session state holding the cached packed page
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public static int fastLa1(@NotNull CommonTokenStream cts, @NotNull SessionState state) {
		return FlatCstPackedCursor.fastLa1(cts, state);
	}

	/**
	 * Cached active-page packed token match and advance backed by {@code state}.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param state active session state holding the cached packed page
	 * @param ttype expected non-EOF token type
	 * @return consumed token index ({@code >= 0}), or {@code -1} on miss/slow path
	 * @since 4.13.2.25
	 */
	public static int tryMatchPacked(@NotNull Parser parser,
									 @NotNull CommonTokenStream cts,
									 @NotNull SessionState state,
									 int ttype)
	{
		return FlatCstPackedCursor.tryMatchPacked(parser, cts, state, ttype);
	}

	/**
	 * Cached active-page packed token consume backed by {@code state}.
	 *
	 * @param parser active parser
	 * @param cts eligible {@link CommonTokenStream}
	 * @param state active session state holding the cached packed page
	 * @return consumed token index ({@code >= 0}), or {@code -1} on slow path
	 * @since 4.13.2.25
	 */
	public static int tryConsumePacked(@NotNull Parser parser,
									   @NotNull CommonTokenStream cts,
									   @NotNull SessionState state)
	{
		return FlatCstPackedCursor.tryConsumePacked(parser, cts, state);
	}

	/**
	 * Invalidates any cached active packed page on {@code state}.
	 *
	 * @param state active session state, or {@code null}
	 * @since 4.13.2.25
	 */
	public static void invalidateCursor(@Nullable SessionState state) {
		FlatCstPackedCursor.invalidate(state);
	}
}
