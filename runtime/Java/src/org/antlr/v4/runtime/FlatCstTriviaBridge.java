/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.lang.reflect.Method;

/**
 * Package-private runtime bridge backing {@link FlatCstParserSupport} for
 * opt-in {@code FlatCstTriviaIndex} ({@code NG5}), {@code GreenCst}/{@code RedNode}
 * ({@code NG10}), and {@code IncrementalLexerSession} ({@code NG11}).
 *
 * <p>Holds cross-package internal access to {@link BufferedTokenStream},
 * {@link CommonTokenStream}, {@link TokenList}, {@link LineIndex},
 * {@link ResilientErrorStrategy}, and {@link Lexer} without bloating
 * {@link FlatCstParserSupport} or exposing internal arrays on public APIs.</p>
 */
final class FlatCstTriviaBridge {

	private static final String[] PURE_LEXER_METHODS = {
		"nextToken", "emit", "emitEOF", "getCharIndex",
		"skip", "more", "mode", "pushMode", "popMode",
		"setType", "setText", "recover"
	};

	private static final ClassValue<Boolean> NO_PURE_LEXER_METHOD_OVERRIDES = new ClassValue<Boolean>() {
		@Override
		protected Boolean computeValue(Class<?> cls) {
			try {
				for (Class<?> cur = cls; cur != null && cur != Lexer.class; cur = cur.getSuperclass()) {
					Method[] declared = cur.getDeclaredMethods();
					for (int i = 0; i < declared.length; i++) {
						String name = declared[i].getName();
						for (int j = 0; j < PURE_LEXER_METHODS.length; j++) {
							if (PURE_LEXER_METHODS[j].equals(name)) {
								return Boolean.FALSE;
							}
						}
					}
				}
				return Boolean.TRUE;
			}
			catch (SecurityException | LinkageError ex) {
				return Boolean.FALSE;
			}
		}
	};

	private FlatCstTriviaBridge() {
	}

	static boolean isDiscardOffChannelTokens(@NotNull TokenStream tokens) {
		return tokens instanceof CommonTokenStream
			&& ((CommonTokenStream) tokens).discardOffChannelTokens;
	}

	static int activeChannel(@NotNull TokenStream tokens) {
		return tokens instanceof CommonTokenStream
			? ((CommonTokenStream) tokens).channel
			: Lexer.DEFAULT_TOKEN_CHANNEL;
	}

	static int rawTokenCount(@NotNull TokenStream tokens) {
		if (tokens instanceof BufferedTokenStream) {
			((BufferedTokenStream) tokens).fill();
		}
		return tokens.size();
	}

	static int tokenChannelAt(@NotNull TokenStream tokens, int index) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && index >= 0 && index < list.size) {
				return list.channelAtFast(index);
			}
		}
		Token t = tokens.get(index);
		return t != null ? t.getChannel() : Lexer.DEFAULT_TOKEN_CHANNEL;
	}

	@Nullable
	static String getExplicitTokenText(@Nullable Token token) {
		if (token == null || token.getType() == Token.EOF) {
			return null;
		}
		if (token instanceof CommonToken) {
			return ((CommonToken) token).text;
		}
		return token.getText();
	}

	private static long packedStartStop(@NotNull TokenList list, int index) {
		int pIdx = list.packedIndexOf(index >>> TokenList.CHUNK_SHIFT, index & TokenList.CHUNK_MASK);
		int page = pIdx >>> TokenList.PACKED_SHIFT;
		int pOff = pIdx & TokenList.PACKED_MASK;
		long mA = list.packedMetaA[page][pOff];
		long[] pageB = list.packedMetaB[page];
		int start;
		int stop;
		if (pageB == null) {
			if (mA < 0L) {
				start = TokenListSupport.lineFreeStart(mA);
				stop = start + TokenListSupport.lineFreeLen(mA) - 1;
			}
			else {
				start = (int) (mA >>> TokenList.COMPACT_START_SHIFT);
				int len = (int) ((mA >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL);
				stop = start + len - 1;
			}
		}
		else {
			start = (int) (mA >>> 32) & 0x7FFFFFFF;
			stop = (int) (pageB[pOff] >>> 32);
		}
		return (((long) start) << 32) | (stop & 0xFFFFFFFFL);
	}

	static int tokenStartCharIndex(@NotNull TokenStream tokens, int index) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && index >= 0 && index < list.size && list.packedMode) {
				Token existing = list.getExistingObject(index);
				if (existing != null) {
					return existing.getStartIndex();
				}
				return (int) (packedStartStop(list, index) >>> 32);
			}
		}
		Token t = tokens.get(index);
		return t != null ? t.getStartIndex() : -1;
	}

	static int tokenStopCharIndex(@NotNull TokenStream tokens, int index) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && index >= 0 && index < list.size && list.packedMode) {
				Token existing = list.getExistingObject(index);
				if (existing != null) {
					return existing.getStopIndex();
				}
				return (int) packedStartStop(list, index);
			}
		}
		Token t = tokens.get(index);
		return t != null ? t.getStopIndex() : -1;
	}

	static void visitTriviaRange(@NotNull TokenStream tokens,
								 int lo,
								 int hi,
								 @NotNull org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex.TriviaVisitor visitor)
	{
		if (lo < 0) {
			lo = 0;
		}
		if (lo >= hi) {
			return;
		}
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && list.packedMode
					&& list.packedDeltaChunks == null && list.size == list.packedSize && hi <= list.size) {
				long[][] metaA = list.packedMetaA;
				long[][] metaB = list.packedMetaB;
				Token[][] dir = list.chunks;
				for (int i = lo; i < hi; i++) {
					int page = i >>> TokenList.PACKED_SHIFT;
					int off = i & TokenList.PACKED_MASK;
					Token existing = (dir != null && page < dir.length && dir[page] != null) ? dir[page][off] : null;
					if (existing != null) {
						visitor.visit(i, existing.getType(), existing.getChannel(),
							existing.getStartIndex(), existing.getStopIndex());
						continue;
					}
					long mA = metaA[page][off];
					long[] pageB = metaB[page];
					if (pageB == null) {
						int type = ((int) ((mA >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
						int ch = (int) ((mA >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
						int start;
						int stop;
						if (mA < 0L) {
							start = TokenListSupport.lineFreeStart(mA);
							stop = start + TokenListSupport.lineFreeLen(mA) - 1;
						}
						else {
							start = (int) (mA >>> TokenList.COMPACT_START_SHIFT);
							stop = start + ((int) ((mA >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL)) - 1;
						}
						visitor.visit(i, type, ch, start, stop);
					}
					else {
						int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
						int ch = (int) (mA & 0xFFFFL);
						int start = (int) (mA >>> 32) & 0x7FFFFFFF;
						int stop = (int) (pageB[off] >>> 32);
						visitor.visit(i, type, ch, start, stop);
					}
				}
				return;
			}
		}
		for (int i = lo; i < hi; i++) {
			int type = FlatCstParserSupport.tokenTypeAt(tokens, i);
			int ch = tokenChannelAt(tokens, i);
			int s = tokenStartCharIndex(tokens, i);
			int e = tokenStopCharIndex(tokens, i);
			visitor.visit(i, type, ch, s, e);
		}
	}

	static void readTokenMeta4(@NotNull TokenStream tokens, int index, @NotNull int[] out4) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && list.packedMode && list.chunks == null
					&& list.packedDeltaChunks == null) {
				int sz = list.size;
				if (sz == list.packedSize && index >= 0 && index < sz) {
					int page = index >>> TokenList.PACKED_SHIFT;
					if (list.packedMetaB[page] == null) {
						unpackCompactMeta4(list.packedMetaA[page][index & TokenList.PACKED_MASK], out4);
						return;
					}
				}
			}
		}
		readTokenMeta4Slow(tokens, index, out4);
	}

	private static void unpackCompactMeta4(long mA, int[] out4) {
		out4[0] = ((int) ((mA >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
		out4[1] = (int) ((mA >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
		int start;
		int len;
		if (mA < 0L) {
			start = TokenListSupport.lineFreeStart(mA);
			len = TokenListSupport.lineFreeLen(mA);
		}
		else {
			start = (int) (mA >>> TokenList.COMPACT_START_SHIFT);
			len = (int) ((mA >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL);
		}
		out4[2] = start;
		out4[3] = start + len - 1;
	}

	/**
	 * Cold fallback for {@link #readTokenMeta4} handling partially materialized
	 * packed streams ({@code list.chunks != null}), wide 16-byte pages
	 * ({@code pageB != null}), and generic {@link TokenStream} implementations.
	 * Intentionally kept strictly {@code > 325 B} ({@code FreqInlineSize}) so
	 * HotSpot C2 never force-inlines this slow path into {@link #readTokenMeta4}
	 * and trips {@code NodeCountInliningCutoff} inside {@code GreenTriviaPacker}.
	 */
	private static void readTokenMeta4Slow(@NotNull TokenStream tokens, int index, @NotNull int[] out4) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && list.packedMode
					&& list.packedDeltaChunks == null && list.size == list.packedSize
					&& index >= 0 && index < list.size) {
				Token existing = list.getExistingObject(index);
				if (existing != null) {
					out4[0] = existing.getType();
					out4[1] = existing.getChannel();
					out4[2] = existing.getStartIndex();
					out4[3] = existing.getStopIndex();
					return;
				}
				int page = index >>> TokenList.PACKED_SHIFT;
				int off = index & TokenList.PACKED_MASK;
				long mA = list.packedMetaA[page][off];
				long[] pageB = list.packedMetaB[page];
				if (pageB == null) {
					out4[0] = ((int) ((mA >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
					out4[1] = (int) ((mA >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
					if (mA < 0L) {
						int start = TokenListSupport.lineFreeStart(mA);
						out4[2] = start;
						out4[3] = start + TokenListSupport.lineFreeLen(mA) - 1;
					}
					else {
						int start = (int) (mA >>> TokenList.COMPACT_START_SHIFT);
						out4[2] = start;
						out4[3] = start + ((int) ((mA >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL)) - 1;
					}
					return;
				}
				out4[0] = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
				out4[1] = (int) (mA & 0xFFFFL);
				out4[2] = (int) (mA >>> 32) & 0x7FFFFFFF;
				out4[3] = (int) (pageB[off] >>> 32);
				return;
			}
		}
		out4[0] = FlatCstParserSupport.tokenTypeAt(tokens, index);
		out4[1] = tokenChannelAt(tokens, index);
		out4[2] = tokenStartCharIndex(tokens, index);
		out4[3] = tokenStopCharIndex(tokens, index);
	}

	static boolean tokenContainsNewline(@NotNull TokenStream tokens, int index) {
		if (tokens instanceof CommonTokenStream) {
			CommonTokenStream cts = (CommonTokenStream) tokens;
			TokenList list = cts.fastTokens;
			if (list != null && cts.tokens == list && index >= 0 && index < list.size && list.packedMode
					&& list.getExistingObject(index) == null) {
				long span = packedStartStop(list, index);
				int start = (int) (span >>> 32);
				int stop = (int) span;
				if (stop < start || start < 0) {
					return false;
				}
				CharStream cs = list.packedSource != null ? list.packedSource.getItem2() : null;
				if (cs instanceof CodePointCharStream) {
					return codePointRangeContainsNewline((CodePointCharStream) cs, start, stop);
				}
				if (cs != null) {
					String text = cs.getText(Interval.of(start, stop));
					return stringContainsNewline(text);
				}
			}
		}
		Token t = tokens.get(index);
		return t != null && stringContainsNewline(t.getText());
	}

	static boolean charRangeContainsNewline(@Nullable CharStream cs, int start, int stop) {
		if (cs == null || start < 0 || stop < start) {
			return false;
		}
		if (cs instanceof CodePointCharStream) {
			return codePointRangeContainsNewline((CodePointCharStream) cs, start, stop);
		}
		if (stop >= cs.size()) {
			return false;
		}
		return stringContainsNewline(cs.getText(Interval.of(start, stop)));
	}

	private static boolean codePointRangeContainsNewline(@NotNull CodePointCharStream cs, int start, int stop) {
		int size = cs.size();
		if (start < 0 || stop >= size || stop < start) {
			return false;
		}
		if (cs instanceof CodePointCharStream.CodePointStringCharStream) {
			String data = ((CodePointCharStream.CodePointStringCharStream) cs).str;
			for (int i = start; i <= stop; i++) {
				char c = data.charAt(i);
				if (c == '\n' || c == '\r') {
					return true;
				}
			}
			return false;
		}
		if (cs instanceof CodePointCharStream.CodePoint8BitCharStream) {
			byte[] data = ((CodePointCharStream.CodePoint8BitCharStream) cs).byteArray;
			for (int i = start; i <= stop; i++) {
				byte b = data[i];
				if (b == '\n' || b == '\r') {
					return true;
				}
			}
			return false;
		}
		if (cs instanceof CodePointCharStream.CodePoint16BitCharStream) {
			char[] data = ((CodePointCharStream.CodePoint16BitCharStream) cs).charArray;
			for (int i = start; i <= stop; i++) {
				char c = data[i];
				if (c == '\n' || c == '\r') {
					return true;
				}
			}
			return false;
		}
		if (cs instanceof CodePointCharStream.CodePoint32BitCharStream) {
			int[] data = ((CodePointCharStream.CodePoint32BitCharStream) cs).intArray;
			for (int i = start; i <= stop; i++) {
				int cp = data[i];
				if (cp == '\n' || cp == '\r') {
					return true;
				}
			}
			return false;
		}
		return stringContainsNewline(cs.getText(Interval.of(start, stop)));
	}

	private static boolean stringContainsNewline(@Nullable String s) {
		if (s == null) {
			return false;
		}
		for (int i = 0, n = s.length(); i < n; i++) {
			char c = s.charAt(i);
			if (c == '\n' || c == '\r') {
				return true;
			}
		}
		return false;
	}

	@Nullable
	static CharStream getCharStream(@NotNull TokenStream tokens) {
		TokenSource src = tokens.getTokenSource();
		return src != null ? src.getInputStream() : null;
	}

	static boolean isLosslessSource(@NotNull TokenStream tokens, int rawCount) {
		if (isDiscardOffChannelTokens(tokens)) {
			return false;
		}
		TokenSource src = tokens.getTokenSource();
		if (!(src instanceof Lexer)) {
			return false;
		}
		Lexer lexer = (Lexer) src;
		ATN atn = lexer.getATN();
		if (atn != null && atn.lexerActions != null) {
			for (int i = 0; i < atn.lexerActions.length; i++) {
				LexerAction act = atn.lexerActions[i];
				if (act instanceof LexerSkipAction || act instanceof LexerCustomAction) {
					return false;
				}
			}
		}
		CharStream cs = src.getInputStream();
		if (cs == null) {
			return false;
		}
		int totalChars = cs.size();
		int expectedChar = 0;
		for (int i = 0; i < rawCount; i++) {
			int type = FlatCstParserSupport.tokenTypeAt(tokens, i);
			if (type == Token.EOF) {
				continue;
			}
			int start = tokenStartCharIndex(tokens, i);
			int stop = tokenStopCharIndex(tokens, i);
			if (stop < start) {
				// Zero-length token: must align with expectedChar without skipping chars
				if (start != expectedChar) {
					return false;
				}
				continue;
			}
			if (start != expectedChar || stop >= totalChars) {
				return false;
			}
			expectedChar = stop + 1;
		}
		return expectedChar == totalChars;
	}

	static boolean isResilientErrorHandler(@Nullable Parser parser) {
		return ParserErrorDispatchSupport.anyResilientHandlerConstructed
			&& parser != null && isResilientInstance(parser._errHandler);
	}

	private static boolean isResilientInstance(@Nullable ANTLRErrorStrategy handler) {
		return handler instanceof ResilientErrorStrategy;
	}

	static void addTerminalChildToSpine(@NotNull ParserRuleContext spine, @NotNull Token token) {
		spine.addChild(new TerminalNodeImpl(token));
	}

	/**
	 * Attaches only delimiter opener/closer terminals from a flat-CST rule
	 * frame onto {@code spine}, bounded at {@code 64} terminals so broken inputs
	 * never incur {@code O(E * N)} full token materialization.
	 */
	static void attachDelimiterOpenersToSpine(@NotNull Parser parser,
											  @NotNull ParserRuleContext spine,
											  @NotNull TokenStream tokens,
											  @NotNull int[] kp,
											  int firstChild,
											  @NotNull int[] nextSibling)
	{
		if (!isResilientErrorHandler(parser)) {
			return;
		}
		DelimiterRecoveryTable dt = ((ResilientErrorStrategy) parser._errHandler).resolveDelimiterTable(parser);
		int attached = 0;
		for (int c = firstChild; c != org.antlr.v4.runtime.tree.flat.FlatCst.NONE && attached < 64; c = nextSibling[c]) {
			int ckp = kp[c];
			if ((ckp >>> 29) == org.antlr.v4.runtime.tree.flat.FlatCst.KIND_TERMINAL) {
				int tokIdx = ckp & 0x1FFFFFFF;
				int ttype = FlatCstParserSupport.tokenTypeAt(tokens, tokIdx);
				if (dt.isOpener(ttype) || dt.isCloser(ttype)) {
					Token tok = tokens.get(tokIdx);
					if (tok != null) {
						spine.addChild(new TerminalNodeImpl(tok));
						attached++;
					}
				}
			}
		}
	}

	/**
	 * Builds an immutable {@link LineIndex} handle for caching by cross-package
	 * CST/stream owners ({@code NG10}/{@code NG11}).
	 */
	@NotNull
	static Object buildLineIndex(@NotNull CharStream input) {
		return LineIndex.build(input);
	}

	/**
	 * Resolves {@code (line, charPositionInLine)} packed as
	 * {@code (((long) line) << 32) | (charPos & 0xFFFFFFFFL)} via a cached
	 * {@link LineIndex} handle using its thread-safe stateless binary search.
	 */
	static long resolveLineAndCharPosCached(@NotNull Object lineIndexHandle, int cpIndex) {
		int clamped = Math.max(0, cpIndex);
		return ((LineIndex) lineIndexHandle).lineAndCharPosStateless(clamped);
	}

	/**
	 * Resolves {@code (line, charPositionInLine)} packed as
	 * {@code (((long) line) << 32) | (charPos & 0xFFFFFFFFL)} via
	 * {@link LineIndex#lineAndCharPosStateless} ({@code NG10}).
	 */
	static long resolveLineAndCharPos(@NotNull CharStream input, int cpIndex) {
		int clamped = Math.max(0, Math.min(cpIndex, input.size()));
		return LineIndex.build(input).lineAndCharPosStateless(clamped);
	}

	/**
	 * Invariant {@code L-0} complete lexer purity gate ({@code NG11}): checks
	 * that {@code lexer} overrides none of the 12 core token/mode/recovery
	 * methods, passes {@link LexerATNSimulator#isFastDFAEligible()}, and has
	 * zero {@link LexerCustomAction}s and zero {@link PredicateTransition}s.
	 */
	static boolean isLexerIncrementalPure(@Nullable Lexer lexer) {
		if (lexer == null) {
			return false;
		}
		LexerATNSimulator interp = lexer.getInterpreter();
		if (interp == null || !interp.isFastDFAEligible()) {
			return false;
		}
		if (!NO_PURE_LEXER_METHOD_OVERRIDES.get(lexer.getClass()).booleanValue()) {
			return false;
		}
		ATN atn = lexer.getATN();
		if (atn == null) {
			return false;
		}
		if (atn.lexerActions != null) {
			for (int i = 0; i < atn.lexerActions.length; i++) {
				if (atn.lexerActions[i] instanceof LexerCustomAction) {
					return false;
				}
			}
		}
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int ti = 0, tn = s.getNumberOfTransitions(); ti < tn; ti++) {
				Transition t = s.transition(ti);
				if (t instanceof PredicateTransition) {
					return false;
				}
			}
		}
		return true;
	}
}
