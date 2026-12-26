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

	private FlatCstRecoverySupport() {
	}

	static int syncAndDrain(@NotNull Parser parser,
							@NotNull ParserRuleContext spine,
							@NotNull FlatCstParserSupport.LeafSink sink)
		throws RecognitionException
	{
		boolean prevBuild = parser._buildParseTrees;
		parser._ctx = spine;
		parser._buildParseTrees = true;
		try {
			parser._errHandler.sync(parser);
			return drainChildren(spine, sink);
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
		parser._ctx = spine;
		parser._buildParseTrees = true;
		parser.lastConsumed = null;
		try {
			boolean recovered = parser._syncChoiceMiss();
			drainChildren(spine, sink);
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
		parser._ctx = spine;
		parser._buildParseTrees = true;
		try {
			Token t = parser._errHandler.recoverInline(parser);
			int lastIdx = drainChildren(spine, sink);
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
		parser._ctx = spine;
		spine.exception = re;
		parser._buildParseTrees = true;
		try {
			parser._errHandler.reportError(parser, re);
			parser._errHandler.recover(parser, re);
			return drainChildren(spine, sink);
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

	private static int drainChildren(@NotNull ParserRuleContext spine,
									 @NotNull FlatCstParserSupport.LeafSink sink)
	{
		int n = spine.getChildCount();
		int lastReal = -1;
		for (int i = 0; i < n; i++) {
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
