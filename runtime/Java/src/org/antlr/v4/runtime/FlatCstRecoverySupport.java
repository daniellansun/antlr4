/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

/**
 * Package-private cold error-recovery and spine-dispatch helpers for
 * {@link FlatCstParserSupport}. Isolates cold recovery paths so
 * {@link FlatCstParserSupport} stays focused and well below 1,000 LOC.
 */
final class FlatCstRecoverySupport {

	private static final int PACKED_REFILL_BATCH = 256;

	private FlatCstRecoverySupport() {
	}

	static int estimateInitialNodeCap(@Nullable TokenStream stream) {
		if (stream instanceof BufferedTokenStream) {
			BufferedTokenStream bts = (BufferedTokenStream) stream;
			TokenList list = bts.fastTokens;
			if (list != null && list.size > 0) {
				long est = list.size * 3L;
				if (est <= 64L) {
					return 64;
				}
				return est >= 32768L ? 32768 : (int) est;
			}
			TokenSource src = bts.getTokenSource();
			if (src != null) {
				CharStream cs = src.getInputStream();
				if (cs != null) {
					int chars = cs.size();
					if (chars > 0) {
						int est = (chars >>> 1) + 64;
						if (est < 256) {
							return 256;
						}
						return est > 32768 ? 32768 : est;
					}
				}
			}
		}
		return 64;
	}

	static int la1Slow(@NotNull TokenStream stream, @Nullable CommonTokenStream fastCommon) {
		if (fastCommon != null) {
			if (fastCommon.p == -1) {
				CommonTokenStreamCursor.setupOnChannelBase(fastCommon);
			}
			int idx = fastCommon.p;
			TokenList list = fastCommon.fastTokens;
			if (idx >= 0 && idx < list.size) {
				return list.typeAtFast(idx);
			}
		}
		return stream.LA(1);
	}

	static int currentTokenIndexSlow(@NotNull TokenStream stream, @Nullable CommonTokenStream fastCommon) {
		if (fastCommon != null) {
			if (fastCommon.p == -1) {
				CommonTokenStreamCursor.setupOnChannelBase(fastCommon);
			}
			return fastCommon.p;
		}
		Token t = stream.LT(1);
		return t != null ? t.getTokenIndex() : -1;
	}

	static int consumeGeneric(@NotNull TokenStream stream) {
		Token t = stream.LT(1);
		int idx = t != null ? t.getTokenIndex() : -1;
		if (t != null && t.getType() != Token.EOF) {
			stream.consume();
		}
		return idx;
	}

	/**
	 * Cold continuation of {@link FlatCstParserSupport#tryMatchPacked},
	 * {@link FlatCstParserSupport#tryConsumePacked}, and
	 * {@link FlatCstParserSupport#consumePacked} handling non-compact /
	 * materialized token verification, 256-slot page boundaries, off-channel
	 * scans, EOF boundaries, and 256-token packed frontier refills. Sized
	 * strictly above {@code 325 B} ({@code FreqInlineSize}) so hot packed
	 * matchers never trip OpenJDK 8 {@code InlineSmallCode}.
	 */
	static int advancePackedSlow(@NotNull CommonTokenStream cts,
								 @NotNull TokenList list,
								 int consumed,
								 int next,
								 int ch,
								 int expectedType)
	{
		if (expectedType > 0) {
			if (consumed < 0 || consumed >= list.size || list.typeAtFast(consumed) != expectedType) {
				return -1;
			}
		}
		if (cts.cachedLT1 != null) {
			cts.cachedLT1 = null;
		}
		if (cts.cachedLTMinus1 != null) {
			cts.cachedLTMinus1 = null;
		}
		int sz = list.size;
		if (next < sz) {
			if (list.channelAtFast(next) == ch || list.typeAtFast(next) == Token.EOF) {
				cts.p = next;
				return consumed;
			}
			int target = CommonTokenStreamCursor.scanBufferedOnChannelIndex(list, next + 1, sz, ch);
			if (target >= 0) {
				cts.p = target;
				return consumed;
			}
			next = sz;
		}
		if (cts.fetchedEOF) {
			cts.p = list.size - 1;
			return consumed;
		}
		Lexer lex = cts.fastPackedLexer;
		if (lex != null && lex.isDirectPackedTokenEligible() && (list.packedMode || list.size == 0)) {
			while (!cts.fetchedEOF) {
				int start = list.size;
				CodePointTokenBatcher.appendPackedBatch(
					cts, PACKED_REFILL_BATCH, lex, list, cts.discardOffChannelTokens, ch);
				int curSz = list.size;
				int scanFrom = next > start ? next : start;
				if (scanFrom < curSz && (list.channelAtFast(scanFrom) == ch || list.typeAtFast(scanFrom) == Token.EOF)) {
					cts.p = scanFrom;
					return consumed;
				}
				int found = CommonTokenStreamCursor.scanBufferedOnChannelIndex(list, scanFrom + 1, curSz, ch);
				if (found >= 0) {
					cts.p = found;
					return consumed;
				}
				next = curSz;
			}
			cts.p = list.size - 1;
			return consumed;
		}
		int pulled = CommonTokenStreamCursor.pullNextMatchIndex(cts, list, next, ch);
		cts.p = pulled >= 0 ? pulled : Math.max(0, list.size - 1);
		return consumed;
	}

	@NotNull
	static FlatCstParserSupport.SessionState beginSession(@NotNull Parser parser) {
		FlatCstParserSupport.SessionState snap = new FlatCstParserSupport.SessionState(
			parser._ctx, parser.lastConsumed, parser.matchedEOF,
			parser._buildParseTrees, parser.getState(), parser._precedenceStack.size());
		parser._ctx = null;
		parser.matchedEOF = false;
		parser.lastConsumed = null;
		return snap;
	}

	static void endSession(@NotNull Parser parser, @NotNull FlatCstParserSupport.SessionState state) {
		FlatCstPackedCursor.clear(state);
		parser._ctx = state.prevCtx;
		parser.lastConsumed = state.prevLastConsumed;
		parser.matchedEOF = state.prevMatchedEOF;
		parser._buildParseTrees = state.prevBuildParseTrees;
		parser.setState(state.prevState);
		while (parser._precedenceStack.size() > state.prevPrecedenceDepth) {
			parser._precedenceStack.pop();
		}
	}

	static int syncAndDrain(@NotNull Parser parser,
							@NotNull ParserRuleContext spine,
							@NotNull FlatCstParserSupport.LeafSink sink)
		throws RecognitionException
	{
		boolean prevBuild = parser._buildParseTrees;
		int base = spine.getChildCount();
		parser._ctx = spine;
		parser._buildParseTrees = true;
		try {
			parser._errHandler.sync(parser);
			return drainChildren(spine, base, sink);
		}
		finally {
			parser._buildParseTrees = prevBuild;
			parser._ctx = null;
		}
	}

	static boolean syncChoiceMissAndDrain(@NotNull Parser parser,
										  @NotNull ParserRuleContext spine,
										  @NotNull FlatCstParserSupport.LeafSink sink)
		throws RecognitionException
	{
		boolean prevBuild = parser._buildParseTrees;
		int base = spine.getChildCount();
		parser._ctx = spine;
		parser._buildParseTrees = true;
		parser.lastConsumed = null;
		try {
			boolean recovered = parser._syncChoiceMiss();
			drainChildren(spine, base, sink);
			return recovered;
		}
		finally {
			parser._buildParseTrees = prevBuild;
			parser._ctx = null;
		}
	}

	static int recoverInlineAndDrain(@NotNull Parser parser,
									 @NotNull ParserRuleContext spine,
									 @NotNull FlatCstParserSupport.LeafSink sink,
									 boolean recordMissingAsError)
		throws RecognitionException
	{
		boolean prevBuild = parser._buildParseTrees;
		int base = spine.getChildCount();
		parser._ctx = spine;
		parser._buildParseTrees = true;
		try {
			Token t = parser._errHandler.recoverInline(parser);
			int lastIdx = drainChildren(spine, base, sink);
			if (recordMissingAsError && t != null && t.getTokenIndex() == -1) {
				sink.acceptMissingToken(t);
			}
			else if (t != null && t.getTokenIndex() >= 0 && lastIdx < 0) {
				sink.acceptToken(t.getTokenIndex());
				if (t.getType() != Token.EOF) {
					lastIdx = t.getTokenIndex();
				}
			}
			return lastIdx;
		}
		finally {
			parser._buildParseTrees = prevBuild;
			parser._ctx = null;
		}
	}

	static int recoverExceptionAndDrain(@NotNull Parser parser,
										@NotNull RecognitionException re,
										@NotNull ParserRuleContext spine,
										@NotNull FlatCstParserSupport.LeafSink sink)
	{
		boolean prevBuild = parser._buildParseTrees;
		int base = spine.getChildCount();
		parser._ctx = spine;
		spine.exception = re;
		parser._buildParseTrees = true;
		try {
			parser._errHandler.reportError(parser, re);
			parser._errHandler.recover(parser, re);
			return drainChildren(spine, base, sink);
		}
		finally {
			parser._buildParseTrees = prevBuild;
			parser._ctx = null;
		}
	}

	static void throwNoViableAlt(@NotNull Parser parser,
								 int state,
								 @NotNull ParserRuleContext spine)
		throws NoViableAltException
	{
		parser.setState(state);
		parser._ctx = spine;
		try {
			throw new NoViableAltException(parser);
		}
		finally {
			parser._ctx = null;
		}
	}

	static void throwFailedPredicate(@NotNull Parser parser,
									 int state,
									 @Nullable String predicate,
									 @Nullable String message,
									 @NotNull ParserRuleContext spine)
		throws FailedPredicateException
	{
		parser.setState(state);
		parser._ctx = spine;
		try {
			throw new FailedPredicateException(parser, predicate, message);
		}
		finally {
			parser._ctx = null;
		}
	}

	static int matchKwAndDrain(@NotNull Parser parser,
							   int state,
							   int ttype,
							   @NotNull String literal,
							   @NotNull ParserRuleContext spine,
							   @NotNull FlatCstParserSupport.LeafSink sink)
		throws RecognitionException
	{
		boolean prevBuild = parser._buildParseTrees;
		int base = spine.getChildCount();
		parser._ctx = spine;
		parser._buildParseTrees = true;
		try {
			SoftKeywordSupport.matchKw(parser, state, ttype, literal);
			return drainChildren(spine, base, sink);
		}
		finally {
			parser._buildParseTrees = prevBuild;
			parser._ctx = null;
		}
	}

	static void drainSpineErrors(@NotNull ParserRuleContext spine,
								 int startChildIndex,
								 @NotNull FlatCstParserSupport.LeafSink sink)
	{
		int n = spine.getChildCount();
		for (int i = Math.max(0, startChildIndex); i < n; i++) {
			ParseTree child = spine.getChild(i);
			if (child instanceof ErrorNode) {
				Token tok = ((ErrorNode) child).getSymbol();
				if (tok != null) {
					int idx = tok.getTokenIndex();
					if (idx >= 0) {
						sink.acceptErrorToken(idx);
					}
					else {
						sink.acceptMissingToken(tok);
					}
				}
			}
		}
	}

	private static int drainChildren(@NotNull ParserRuleContext spine,
									 int startChildIndex,
									 @NotNull FlatCstParserSupport.LeafSink sink)
	{
		int n = spine.getChildCount();
		int lastReal = -1;
		for (int i = Math.max(0, startChildIndex); i < n; i++) {
			ParseTree child = spine.getChild(i);
			if (child instanceof ErrorNode) {
				Token tok = ((ErrorNode) child).getSymbol();
				if (tok != null) {
					int idx = tok.getTokenIndex();
					if (idx >= 0) {
						sink.acceptErrorToken(idx);
						if (tok.getType() != Token.EOF) {
							lastReal = idx;
						}
					}
					else {
						sink.acceptMissingToken(tok);
					}
				}
			}
			else if (child instanceof TerminalNode) {
				Token tok = ((TerminalNode) child).getSymbol();
				if (tok != null) {
					int idx = tok.getTokenIndex();
					if (idx >= 0) {
						sink.acceptToken(idx);
						if (tok.getType() != Token.EOF) {
							lastReal = idx;
						}
					}
					else {
						sink.acceptMissingToken(tok);
					}
				}
			}
		}
		return lastReal;
	}
}
