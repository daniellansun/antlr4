/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Internal cross-package runtime bridges for opt-in lossless trivia indexing
 * ({@code NG5}), immutable Green/Red trees ({@code NG10}), and incremental
 * lexing/parsing ({@code NG11}).
 *
 * <p>Delegates all internal stream/lexer/line-index access to package-private
 * collaborators so {@link FlatCstParserSupport} stays lean and zero internal
 * arrays leak across package boundaries.</p>
 *
 * @since 4.13.2.25
 */
public final class RuntimeTreeSupport {

	private RuntimeTreeSupport() {
	}

	/**
	 * Returns whether {@code tokens} discards off-channel tokens.
	 *
	 * @param tokens token stream
	 * @return {@code true} if off-channel tokens were discarded
	 * @since 4.13.2.25
	 */
	public static boolean isDiscardOffChannelTokens(@NotNull TokenStream tokens) {
		return FlatCstTriviaBridge.isDiscardOffChannelTokens(tokens);
	}

	/**
	 * Returns the active syntax channel of {@code tokens}.
	 *
	 * @param tokens token stream
	 * @return active token channel ID
	 * @since 4.13.2.25
	 */
	public static int activeChannel(@NotNull TokenStream tokens) {
		return FlatCstTriviaBridge.activeChannel(tokens);
	}

	/**
	 * Ensures {@code tokens} is filled and returns its total raw token count.
	 *
	 * @param tokens token stream
	 * @return total raw token count
	 * @since 4.13.2.25
	 */
	public static int rawTokenCount(@NotNull TokenStream tokens) {
		return FlatCstTriviaBridge.rawTokenCount(tokens);
	}

	/**
	 * Returns the channel of raw token {@code index} without forcing allocation.
	 *
	 * @param tokens token stream
	 * @param index raw token index
	 * @return channel ID
	 * @since 4.13.2.25
	 */
	public static int tokenChannelAt(@NotNull TokenStream tokens, int index) {
		return FlatCstTriviaBridge.tokenChannelAt(tokens, index);
	}

	/**
	 * Returns the inclusive start code-point index of raw token {@code index}.
	 *
	 * @param tokens token stream
	 * @param index raw token index
	 * @return start char index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int tokenStartCharIndex(@NotNull TokenStream tokens, int index) {
		return FlatCstTriviaBridge.tokenStartCharIndex(tokens, index);
	}

	/**
	 * Returns the inclusive stop code-point index of raw token {@code index}.
	 *
	 * @param tokens token stream
	 * @param index raw token index
	 * @return stop char index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public static int tokenStopCharIndex(@NotNull TokenStream tokens, int index) {
		return FlatCstTriviaBridge.tokenStopCharIndex(tokens, index);
	}

	/**
	 * Iterates raw tokens in {@code [lo, hi)} using direct packed {@code TokenList}
	 * decoding without per-token {@code instanceof} checks or {@code CommonToken} allocation.
	 *
	 * @param tokens token stream
	 * @param lo inclusive start raw token index
	 * @param hi exclusive end raw token index
	 * @param visitor primitive callback receiving each token
	 * @since 4.13.2.25
	 */
	public static void visitTriviaRange(@NotNull TokenStream tokens,
										int lo,
										int hi,
										@NotNull org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex.TriviaVisitor visitor)
	{
		FlatCstTriviaBridge.visitTriviaRange(tokens, lo, hi, visitor);
	}

	/**
	 * Reads {@code (type, channel, startChar, stopChar)} for raw token {@code index}
	 * into {@code out4[0..3]} in a single packed {@code TokenList} lookup.
	 *
	 * @param tokens token stream
	 * @param index raw token index
	 * @param out4 scratch 4-int output array ({@code type, channel, start, stop})
	 * @since 4.13.2.25
	 */
	public static void readTokenMeta4(@NotNull TokenStream tokens, int index, @NotNull int[] out4) {
		FlatCstTriviaBridge.readTokenMeta4(tokens, index, out4);
	}

	/**
	 * Returns whether raw token {@code index} contains {@code '\n'} or {@code '\r'}.
	 *
	 * @param tokens token stream
	 * @param index raw token index
	 * @return {@code true} if token contains a line break
	 * @since 4.13.2.25
	 */
	public static boolean tokenContainsNewline(@NotNull TokenStream tokens, int index) {
		return FlatCstTriviaBridge.tokenContainsNewline(tokens, index);
	}

	/**
	 * Returns whether {@code input[start..stop]} contains {@code '\n'} or
	 * {@code '\r'} without allocating intermediate {@link String} or
	 * {@link org.antlr.v4.runtime.misc.Interval} objects on
	 * {@link CodePointCharStream} inputs.
	 *
	 * @param input backing char stream, or {@code null}
	 * @param start inclusive start code-point index
	 * @param stop inclusive stop code-point index
	 * @return {@code true} if the range contains a line break
	 * @since 4.13.2.25
	 */
	public static boolean charRangeContainsNewline(@Nullable CharStream input, int start, int stop) {
		return FlatCstTriviaBridge.charRangeContainsNewline(input, start, stop);
	}

	/**
	 * Returns the backing {@link CharStream} of {@code tokens}, or {@code null}.
	 *
	 * @param tokens token stream
	 * @return underlying {@link CharStream}, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static CharStream getCharStream(@NotNull TokenStream tokens) {
		return FlatCstTriviaBridge.getCharStream(tokens);
	}

	/**
	 * Verifies whether {@code tokens} has zero skip/custom lexer actions and
	 * contiguous character coverage.
	 *
	 * @param tokens token stream
	 * @param rawCount total raw token count
	 * @return {@code true} when bit-for-bit lossless source reconstruction is guaranteed
	 * @since 4.13.2.25
	 */
	public static boolean isLosslessSource(@NotNull TokenStream tokens, int rawCount) {
		return FlatCstTriviaBridge.isLosslessSource(tokens, rawCount);
	}

	/**
	 * Returns whether {@code parser} currently uses a {@link ResilientErrorStrategy}.
	 *
	 * @param parser active parser, or {@code null}
	 * @return {@code true} if {@code ResilientErrorStrategy} is installed
	 * @since 4.13.2.25
	 */
	public static boolean isResilientErrorHandler(@Nullable Parser parser) {
		return FlatCstTriviaBridge.isResilientErrorHandler(parser);
	}

	/**
	 * Appends a direct terminal leaf to {@code spine} for delimiter-scoped recovery.
	 *
	 * @param spine active spine context
	 * @param token terminal token
	 * @since 4.13.2.25
	 */
	public static void addTerminalChildToSpine(@NotNull ParserRuleContext spine, @NotNull Token token) {
		FlatCstTriviaBridge.addTerminalChildToSpine(spine, token);
	}

	/**
	 * Attaches delimiter opener/closer terminals from a flat-CST frame onto
	 * {@code spine} when a {@link ResilientErrorStrategy} is installed, avoiding
	 * full terminal materialization on non-delimiter tokens.
	 *
	 * @param parser active parser
	 * @param spine materialized spine context
	 * @param tokens token stream
	 * @param kp flat-CST {@code kindAndPayload} array
	 * @param firstChild first child node index of the frame
	 * @param nextSibling flat-CST {@code nextSibling} array
	 * @since 4.13.2.25
	 */
	public static void attachDelimiterOpenersToSpine(@NotNull Parser parser,
													 @NotNull ParserRuleContext spine,
													 @NotNull TokenStream tokens,
													 @NotNull int[] kp,
													 int firstChild,
													 @NotNull int[] nextSibling)
	{
		FlatCstTriviaBridge.attachDelimiterOpenersToSpine(parser, spine, tokens, kp, firstChild, nextSibling);
	}

	/**
	 * Drains only {@link org.antlr.v4.runtime.tree.ErrorNode} children appended
	 * to {@code spine} from {@code startChildIndex}.
	 *
	 * @param spine materialized spine context
	 * @param startChildIndex pre-call child count on {@code spine}
	 * @param sink target flat-CST leaf sink
	 * @since 4.13.2.25
	 */
	public static void drainSpineErrors(@NotNull ParserRuleContext spine,
										int startChildIndex,
										@NotNull FlatCstParserSupport.LeafSink sink)
	{
		FlatCstRecoverySupport.drainSpineErrors(spine, startChildIndex, sink);
	}

	/**
	 * Builds an immutable opaque line-index handle for {@code input} that can be
	 * cached and queried thread-safely in {@code O(log L)} via
	 * {@link #resolveLineAndCharPosCached(Object, int)}.
	 *
	 * @param input backing char stream
	 * @return opaque immutable line-index handle
	 * @since 4.13.2.25
	 */
	@NotNull
	public static Object buildLineIndex(@NotNull CharStream input) {
		return FlatCstTriviaBridge.buildLineIndex(input);
	}

	/**
	 * Resolves {@code (line, charPosInLine)} packed into a {@code long} from an
	 * opaque handle previously returned by {@link #buildLineIndex(CharStream)}.
	 *
	 * @param lineIndexHandle opaque handle from {@link #buildLineIndex(CharStream)}
	 * @param cpIndex 0-based code-point offset
	 * @return packed {@code (((long) line) << 32) | (charPos & 0xFFFFFFFFL)}
	 * @since 4.13.2.25
	 */
	public static long resolveLineAndCharPosCached(@NotNull Object lineIndexHandle, int cpIndex) {
		return FlatCstTriviaBridge.resolveLineAndCharPosCached(lineIndexHandle, cpIndex);
	}

	/**
	 * Resolves {@code (line, charPosInLine)} packed into a {@code long} via
	 * {@code LineIndex}.
	 *
	 * @param input backing char stream
	 * @param cpIndex code-point offset
	 * @return packed {@code (((long) line) << 32) | (charPos & 0xFFFFFFFFL)}
	 * @since 4.13.2.25
	 */
	public static long resolveLineAndCharPos(@NotNull CharStream input, int cpIndex) {
		return FlatCstTriviaBridge.resolveLineAndCharPos(input, cpIndex);
	}

	private static final class VirtualThreadDetector {
		@Nullable
		private static final java.lang.invoke.MethodHandle IS_VIRTUAL_MH = resolveIsVirtualHandle();

		@Nullable
		private static java.lang.invoke.MethodHandle resolveIsVirtualHandle() {
			try {
				return java.lang.invoke.MethodHandles.publicLookup().findVirtual(
					Thread.class, "isVirtual", java.lang.invoke.MethodType.methodType(boolean.class));
			}
			catch (NoSuchMethodException | IllegalAccessException e) {
				return null;
			}
		}

		static boolean isVirtual(@NotNull Thread current) {
			java.lang.invoke.MethodHandle mh = IS_VIRTUAL_MH;
			if (mh == null) {
				return false;
			}
			try {
				return (boolean) mh.invokeExact(current);
			}
			catch (Throwable t) {
				if (t instanceof Error) {
					throw (Error) t;
				}
				return false;
			}
		}
	}

	/**
	 * Returns whether the current thread is a JDK 21+ virtual thread, keeping
	 * scratch pools safe under Project Loom on JDK 8 through JDK 25+ with zero
	 * extra classloads and zero exception handlers on plain platform threads.
	 *
	 * @return {@code true} if the current thread is virtual
	 * @since 4.13.2.25
	 */
	public static boolean isCurrentThreadVirtual() {
		Thread current = Thread.currentThread();
		return current.getClass() != Thread.class && VirtualThreadDetector.isVirtual(current);
	}

	/**
	 * Returns explicitly overridden token text without slicing the backing
	 * {@link CharStream} for standard {@link CommonToken} instances.
	 *
	 * @param token token to inspect, or {@code null}
	 * @return explicit text override if present, or {@code null} when backed by input slice
	 * @since 4.13.2.25
	 */
	@Nullable
	public static String getExplicitTokenText(@Nullable Token token) {
		return FlatCstTriviaBridge.getExplicitTokenText(token);
	}

	/**
	 * Verifies Invariant {@code L-0} complete incremental lexer purity.
	 *
	 * @param lexer lexer instance to verify
	 * @return {@code true} iff {@code lexer} satisfies {@code L-0}
	 * @since 4.13.2.25
	 */
	public static boolean isLexerIncrementalPure(@Nullable Lexer lexer) {
		return FlatCstTriviaBridge.isLexerIncrementalPure(lexer);
	}
}
