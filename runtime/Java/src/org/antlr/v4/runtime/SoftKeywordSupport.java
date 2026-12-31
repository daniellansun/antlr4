/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple;

/**
 * Package-private zero-allocation soft-keyword equality and matching support
 * shared by {@link CommonToken#textEquals(String)}, {@link TokenListSupport},
 * {@link Parser#_kw(int, String)}, {@link Parser#_matchKw(int, int, String)},
 * and {@link FlatCstParserSupport}.
 */
final class SoftKeywordSupport {

	private SoftKeywordSupport() {
	}

	/**
	 * Zero-allocation equality check between {@code token}'s text and
	 * {@code expected}, matching {@code Objects.equals(token.getText(), expected)}
	 * across explicit text overrides, {@code null}, empty tokens, {@code "<EOF>"},
	 * BMP, and supplementary Unicode code points.
	 */
	static boolean textEqualsFromStream(@NotNull CommonToken token, @NotNull String expected) {
		CharStream input = token.getInputStream();
		if (input == null) {
			return false;
		}
		return textEqualsStreamRange(input, token.start, token.stop, expected);
	}

	/**
	 * Zero-allocation equality check between the slice {@code [start..stop]} of
	 * {@code input} and {@code expected} (including {@code null} handling for
	 * packed tokens where {@code CommonToken.text} is implicitly {@code null}).
	 */
	static boolean textEqualsStreamRange(@Nullable CharStream input, int start, int stop, @Nullable String expected) {
		if (input == null) {
			return expected == null;
		}
		if (expected == null) {
			if (input instanceof CodePointCharStream) {
				return false;
			}
			int n = input.size();
			if (start < n && stop < n) {
				return input.getText(Interval.of(start, stop)) == null;
			}
			return false;
		}
		if (input instanceof CodePointCharStream) {
			return textEqualsCodePoint((CodePointCharStream) input, start, stop, expected);
		}
		int n = input.size();
		if (start < n && stop < n) {
			return expected.equals(input.getText(Interval.of(start, stop)));
		}
		return "<EOF>".equals(expected);
	}

	static boolean textEqualsCodePoint(@NotNull CodePointCharStream cs, int start, int stop, @NotNull String expected) {
		int n = cs.size;
		if (start >= n || stop >= n) {
			return "<EOF>".equals(expected);
		}
		if (start < 0) {
			return expected.equals(cs.getText(start, stop));
		}
		if (stop < start) {
			return stop == start - 1 ? expected.isEmpty() : expected.equals(cs.getText(start, stop));
		}
		int len = stop - start + 1;
		if (cs instanceof CodePointCharStream.CodePointStringCharStream) {
			return matchStringSlice(((CodePointCharStream.CodePointStringCharStream) cs).str, start, len, expected);
		}
		if (cs instanceof CodePointCharStream.CodePoint8BitCharStream) {
			return match8BitSlice(((CodePointCharStream.CodePoint8BitCharStream) cs).byteArray, start, len, expected);
		}
		if (cs instanceof CodePointCharStream.CodePoint16BitCharStream) {
			return match16BitSlice(((CodePointCharStream.CodePoint16BitCharStream) cs).charArray, start, len, expected);
		}
		if (cs instanceof CodePointCharStream.CodePoint32BitCharStream) {
			return match32BitSlice(((CodePointCharStream.CodePoint32BitCharStream) cs).intArray, start, stop, expected);
		}
		return expected.equals(cs.getText(start, stop));
	}

	private static boolean matchStringSlice(@NotNull String str, int start, int len, @NotNull String expected) {
		if (expected.length() != len) {
			return false;
		}
		for (int i = 0; i < len; i++) {
			if (str.charAt(start + i) != expected.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static boolean match8BitSlice(@NotNull byte[] arr, int start, int len, @NotNull String expected) {
		if (expected.length() != len) {
			return false;
		}
		for (int i = 0; i < len; i++) {
			if ((arr[start + i] & 0xFF) != expected.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static boolean match16BitSlice(@NotNull char[] arr, int start, int len, @NotNull String expected) {
		if (expected.length() != len) {
			return false;
		}
		for (int i = 0; i < len; i++) {
			if (arr[start + i] != expected.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static boolean match32BitSlice(@NotNull int[] arr, int start, int stop, @NotNull String expected) {
		int cpLen = stop - start + 1;
		int utf16Len = expected.length();
		if (utf16Len < cpLen) {
			return false;
		}
		int pos = start;
		int i = 0;
		while (i < utf16Len) {
			if (pos > stop) {
				return false;
			}
			int cp = Character.codePointAt(expected, i);
			if (arr[pos++] != cp) {
				return false;
			}
			i += Character.charCount(cp);
		}
		return pos == stop + 1;
	}

	static boolean tokenTextEquals(@Nullable Token t, @Nullable String expected) {
		if (t == null) {
			return false;
		}
		if (t instanceof CommonToken) {
			return ((CommonToken) t).textEquals(expected);
		}
		String text = t.getText();
		return expected == null ? text == null : expected.equals(text);
	}

	/**
	 * Zero-allocation soft-keyword lookahead predicate matching {@code LT(k)}
	 * text against {@code literal} without materializing packed
	 * {@link CommonToken}s on base {@link CommonTokenStream}s.
	 */
	static boolean kw(@NotNull Parser parser, int k, @Nullable String literal) {
		TokenStream input = parser._input;
		if (input == null || k == 0) {
			return false;
		}
		if (k > 0 && input instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) input;
			if (cts.isBaseStream && cts.tokens == cts.fastTokens) {
				if (k == 1) {
					Token cached = cts.cachedLT1;
					if (cached != null) {
						return tokenTextEquals(cached, literal);
					}
					if (cts.p == -1) {
						CommonTokenStreamCursor.setupOnChannelBase(cts);
					}
					int idx = cts.p;
					TokenList list = cts.fastTokens;
					return idx >= 0 && idx < list.size && TokenListSupport.textEqualsAt(list, idx, literal);
				}
				return kwCommonStreamMulti(cts, k, literal);
			}
		}
		return tokenTextEquals(input.LT(k), literal);
	}

	private static boolean kwCommonStreamMulti(@NotNull CommonTokenStream cts, int k, @Nullable String literal) {
		int i = cts.p;
		if (i == -1) {
			CommonTokenStreamCursor.setupOnChannelBase(cts);
			i = cts.p;
		}
		final TokenList list = cts.fastTokens;
		final int ch = cts.channel;
		for (int n = 1; n < k; n++) {
			if (i < 0 || i >= list.size || list.typeAtFast(i) == Token.EOF) {
				break;
			}
			i = CommonTokenStreamCursor.pullNextMatchIndex(cts, list, i + 1, ch);
		}
		return i >= 0 && i < list.size && TokenListSupport.textEqualsAt(list, i, literal);
	}

	/**
	 * Matches a soft-keyword terminal with expected {@code tokenType} and exact
	 * surface text {@code literal}, consuming on match or executing bounded
	 * error reporting and recovery on type or text mismatch.
	 */
	@NotNull
	static Token matchKw(@NotNull Parser parser, int state, int tokenType, @NotNull String literal)
		throws RecognitionException
	{
		parser.setState(state);
		Token t = parser._input.LT(1);
		if (t.getType() == tokenType && tokenTextEquals(t, literal)) {
			if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
				parser._reportMatchSlow();
			}
			return parser.consume(t);
		}
		if (t.getType() != tokenType) {
			return parser._matchRecover();
		}
		return recoverWrongSoftKeywordText(parser, t, tokenType, literal);
	}

	@NotNull
	private static Token recoverWrongSoftKeywordText(@NotNull Parser parser,
													 @NotNull Token offending,
													 int tokenType,
													 @NotNull String literal)
	{
		ANTLRErrorStrategy errHandler = parser._errHandler;
		if (errHandler instanceof BailErrorStrategy) {
			InputMismatchException ex = new InputMismatchException(parser);
			for (ParserRuleContext ctx = parser._ctx; ctx != null; ctx = ctx.getParent()) {
				ctx.exception = ex;
			}
			throw new ParseCancellationException(ex);
		}
		boolean alreadyRecovering = errHandler.inErrorRecoveryMode(parser);
		if (!alreadyRecovering) {
			InputMismatchException ex = new InputMismatchException(parser);
			if (ParserErrorDispatchSupport.anyResilientHandlerConstructed
				&& errHandler instanceof ResilientErrorStrategy) {
				ResilientErrorStrategy res = (ResilientErrorStrategy) errHandler;
				res.beginErrorCondition(parser);
				if (!res.shouldSuppressByDistance(parser)) {
					org.antlr.v4.runtime.misc.IntervalSet expecting = org.antlr.v4.runtime.misc.IntervalSet.of(tokenType);
					String custom = res.formatWithCatalog(parser, parser.getState(),
						ErrorMessageContext.SiteKind.MATCH, tokenType, offending, expecting);
					String msg = custom != null
						? custom
						: "mismatched input " + res.getTokenErrorDisplay(offending)
							+ " expecting '" + literal + "'";
					res.notifyAndTrack(parser, offending, msg, ex);
				}
			}
			else if (errHandler instanceof DefaultErrorStrategy) {
				DefaultErrorStrategy des = (DefaultErrorStrategy) errHandler;
				des.beginErrorCondition(parser);
				String msg = "mismatched input " + des.getTokenErrorDisplay(offending)
					+ " expecting '" + literal + "'";
				parser.notifyErrorListeners(offending, msg, ex);
			}
			else {
				errHandler.reportError(parser, ex);
			}
		}
		else if (offending.getType() != Token.EOF) {
			// Failsafe forward progress if already inside error recovery.
			return parser.consume(offending);
		}
		Token missing = createMissingSoftKeyword(parser, offending, tokenType, literal);
		if (parser._buildParseTrees && parser._ctx != null) {
			parser._ctx.addErrorNode(parser.createErrorNode(parser._ctx, missing));
		}
		return missing;
	}

	@NotNull
	static Token createMissingSoftKeyword(@NotNull Parser parser,
										  @NotNull Token offending,
										  int tokenType,
										  @NotNull String literal)
	{
		return parser.getTokenFactory().create(
			Tuple.create(offending.getTokenSource(), offending.getInputStream()),
			tokenType,
			literal,
			Token.DEFAULT_CHANNEL,
			-1,
			-1,
			offending.getLine(),
			offending.getCharPositionInLine());
	}
}
