/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private deferred-sync frame tracker, spine builder, and cold/recovery
 * helpers supporting {@link GreenCstParserDriver} ({@code NG10}/{@code NG11}).
 */
final class GreenCstDriverSupport {
	private GreenCstDriverSupport() {
	}

	@Nullable
	static CharStream resolveCharStream(@Nullable TokenStream stream) {
		if (stream == null || stream.getTokenSource() == null) {
			return null;
		}
		return stream.getTokenSource().getInputStream();
	}

	@Nullable
	static IncrementalParserATNSimulator installSimulatorIfNeeded(@NotNull Parser parser,
																  @Nullable ParserATNSimulator savedInterp,
																  @Nullable IncrementalParseSession session,
																  @NotNull boolean[] installedOut)
	{
		if (session == null) {
			return savedInterp instanceof IncrementalParserATNSimulator
				? (IncrementalParserATNSimulator) savedInterp : null;
		}
		if (savedInterp instanceof IncrementalParserATNSimulator) {
			return (IncrementalParserATNSimulator) savedInterp;
		}
		IncrementalParserATNSimulator sim = session.getOrCreateSimulator(parser, savedInterp);
		parser.setInterpreter(sim);
		installedOut[0] = true;
		return sim;
	}

	static int prepareTokensAndInitCap(@NotNull TokenStream tokens,
									   @Nullable IncrementalTokenStream incTokens,
									   @Nullable IncrementalParseSession session)
	{
		if (incTokens != null) {
			incTokens.resetReadWatermark();
		}
		else if (tokens instanceof BufferedTokenStream) {
			((BufferedTokenStream) tokens).fill();
		}
		if (session != null) {
			return 64;
		}
		int tokCount = tokens.size();
		if (tokCount <= 32) {
			return FlatCstParserSupport.estimateInitialNodeCap(tokens);
		}
		long est = tokCount * 3L;
		if (tokCount <= 16_384 && est > 32_768L) {
			return 32_768;
		}
		return (int) Math.min(est, 1L << 20);
	}

	static void consume(@NotNull GreenCstParserDriver d, int state) {
		d.parser.setState(state);
		if (d.fastCommon != null) {
			int consumed = FlatCstParserSupport.tryConsumePacked(d.parser, d.fastCommon);
			if (consumed >= 0) {
				appendLeaf(d, consumed, false);
				return;
			}
		}
		FlatCstParserSupport.reportMatchIfNeeded(d.parser);
		int idx = d.tokens.index();
		boolean err = FlatCstParserSupport.isInErrorRecoveryMode(d.parser);
		if (err) {
			d.builder.markError();
		}
		appendLeaf(d, idx, err);
		d.tokens.consume();
	}

	static void match(@NotNull GreenCstParserDriver d, int state, int ttype) throws RecognitionException {
		d.parser.setState(state);
		if (d.fastCommon != null && ttype > 0) {
			int consumed = FlatCstParserSupport.tryMatchPacked(d.parser, d.fastCommon, ttype);
			if (consumed >= 0) {
				appendLeaf(d, consumed, false);
				return;
			}
		}
		if (d.la1() == ttype) {
			if (ttype == Token.EOF) {
				FlatCstParserSupport.markMatchedEOF(d.parser);
			}
			FlatCstParserSupport.reportMatchIfNeeded(d.parser);
			int idx = d.tokens.index();
			boolean err = FlatCstParserSupport.isInErrorRecoveryMode(d.parser);
			if (err) {
				d.builder.markError();
			}
			appendLeaf(d, idx, err);
			if (ttype != Token.EOF) {
				d.tokens.consume();
			}
			return;
		}
		// Mirrors Parser._match/_matchEOF -> _matchRecover(): record synthetic missing token as error leaf.
		recoverInlineAt(d, state, true);
	}

	static void matchKw(@NotNull GreenCstParserDriver d, int state, int ttype, @NotNull String literal)
		throws RecognitionException
	{
		d.parser.setState(state);
		if (d.fastCommon != null && ttype > 0) {
			int consumed = FlatCstParserSupport.tryMatchKwPacked(d.parser, d.fastCommon, ttype, literal);
			if (consumed >= 0) {
				appendLeaf(d, consumed, false);
				return;
			}
		}
		if (d.la1() == ttype) {
			Token t = d.tokens.LT(1);
			if (t != null && literal.equals(t.getText())) {
				FlatCstParserSupport.reportMatchIfNeeded(d.parser);
				int idx = d.tokens.index();
				boolean err = FlatCstParserSupport.isInErrorRecoveryMode(d.parser);
				if (err) {
					d.builder.markError();
				}
				appendLeaf(d, idx, err);
				d.tokens.consume();
				return;
			}
		}
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.builder.markError();
		FlatCstParserSupport.matchKwAndDrain(d.parser, state, ttype, literal, buildSpine(d.ruleStack, d.invStateStack, d.depth), d);
	}

	static void matchSet2(@NotNull GreenCstParserDriver d, int state, int t1, int t2) throws RecognitionException {
		if (d.fastCommon != null) {
			d.parser.setState(state);
			int consumed = FlatCstParserSupport.tryMatchSet2Packed(d.parser, d.fastCommon, t1, t2);
			if (consumed >= 0) {
				appendLeaf(d, consumed, false);
				return;
			}
		}
		int la = d.la1();
		matchSet(d, state, la == t1 || la == t2);
	}

	static void matchSetMask(@NotNull GreenCstParserDriver d, int state, int shift, long mask)
		throws RecognitionException
	{
		if (d.fastCommon != null) {
			d.parser.setState(state);
			int consumed = FlatCstParserSupport.tryMatchSetMaskPacked(d.parser, d.fastCommon, shift, mask);
			if (consumed >= 0) {
				appendLeaf(d, consumed, false);
				return;
			}
		}
		int off = d.la1() - shift;
		matchSet(d, state, (off & ~63) == 0 && ((1L << off) & mask) != 0L);
	}

	static void matchSet(@NotNull GreenCstParserDriver d, int state, boolean matched) throws RecognitionException {
		d.parser.setState(state);
		if (matched) {
			consume(d, state);
			return;
		}
		// Mirrors Parser._matchSet* -> _recoverInline() and FlatCstBuilderOps: omit synthetic missing token.
		recoverInlineAt(d, state, false);
	}

	static void matchSetEOF(@NotNull GreenCstParserDriver d, int state, boolean matched) throws RecognitionException {
		d.parser.setState(state);
		if (matched) {
			if (d.la1() == Token.EOF) {
				FlatCstParserSupport.markMatchedEOF(d.parser);
				FlatCstParserSupport.reportMatchIfNeeded(d.parser);
				int idx = d.tokens.index();
				boolean err = FlatCstParserSupport.isInErrorRecoveryMode(d.parser);
				if (err) {
					d.builder.markError();
				}
				appendLeaf(d, idx, err);
				return;
			}
			consume(d, state);
			return;
		}
		// Mirrors Parser._matchSetEOF -> _recoverInline() and FlatCstBuilderOps: omit synthetic missing token.
		recoverInlineAt(d, state, false);
	}

	static int syncLaSlow(@NotNull GreenCstParserDriver d, int state) throws RecognitionException {
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.parser.setState(state);
		if (!FlatCstParserSupport.tryFastSyncNoOp(d.parser, state)) {
			FlatCstParserSupport.syncAndDrain(d.parser, buildSpine(d.ruleStack, d.invStateStack, d.depth), d);
		}
		return d.la1();
	}

	static int adaptivePredict(@NotNull GreenCstParserDriver d, int decision) {
		if (d.incSim == null) {
			int fast = FlatCstParserSupport.tryFastSll(d.parser, decision);
			if (fast > 0) {
				return fast;
			}
			return FlatCstParserSupport.adaptivePredictWithSpine(
				d.parser, decision, buildSpine(d.ruleStack, d.invStateStack, d.depth));
		}
		// P-4 incremental invariant: when IncrementalParserATNSimulator is installed, bypass tryFastSll
		// and always pass the physical caller spine so full-context popped frame depth is recorded accurately.
		int alt = FlatCstParserSupport.adaptivePredictWithSpine(
			d.parser, decision, buildSpine(d.ruleStack, d.invStateStack, d.depth));
		if (d.incSim.wasLastPredictionFullContext()) {
			d.builder.recordFullContextDepth(d.incSim.getLastPoppedFrames());
		}
		return alt;
	}

	static void recoverInlineAt(@NotNull GreenCstParserDriver d,
								int state,
								boolean recordMissingAsError)
		throws RecognitionException
	{
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.builder.markError();
		d.parser.setState(state);
		FlatCstParserSupport.recoverInlineAndDrain(
			d.parser, buildSpine(d.ruleStack, d.invStateStack, d.depth), d, recordMissingAsError);
	}

	static void end(@NotNull GreenCstParserDriver d) {
		if (d.ended) {
			return;
		}
		d.ended = true;
		try {
			if (d.deferred.hasDeferredSync()) {
				if (!FlatCstParserSupport.isMatchedEOF(d.parser)) {
					d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
				}
				else {
					d.deferred.clear();
				}
			}
			d.builder.abort();
			if (!d.finished && d.session != null) {
				d.session.abortParse();
			}
		}
		finally {
			if (d.incSim != null && d.savedInterp != null && d.savedInterp != d.incSim) {
				d.parser.setInterpreter(d.savedInterp);
			}
			FlatCstParserSupport.endSession(d.parser, d.savedState);
		}
	}

	static void appendLeaf(@NotNull GreenCstParserDriver d, int syntaxTokIdx, boolean isError) {
		int next;
		if (d.incTokens != null && d.charStream != null) {
			next = GreenTriviaPacker.appendIncrementalToken(
				d.builder, d.incTokens, d.charStream, syntaxTokIdx, isError, d.nextUnattachedRaw, d.triviaScratch);
		}
		else {
			next = GreenTriviaPacker.appendGenericToken(
				d.builder, d.tokens, d.charStream, syntaxTokIdx, d.syntaxChannel, isError,
				d.nextUnattachedRaw, d.triviaScratch, d.metaScratch);
		}
		d.nextUnattachedRaw = next;
		if (d.session != null) {
			d.session.setNextUnattachedRawToken(next);
		}
	}

	static void pushFrameMeta(@NotNull GreenCstParserDriver d, int ruleIndex, int invState) {
		if (d.depth == d.ruleStack.length) {
			int nc = d.depth << 1;
			d.ruleStack = Arrays.copyOf(d.ruleStack, nc);
			d.invStateStack = Arrays.copyOf(d.invStateStack, nc);
		}
		d.ruleStack[d.depth] = ruleIndex;
		d.invStateStack[d.depth] = invState;
		d.depth++;
	}

	static void enterRule(@NotNull GreenCstParserDriver d, int ruleIndex, int altNum, int startState, int invState) {
		d.parser.setState(startState);
		pushFrameMeta(d, ruleIndex, invState);
		int startTok = d.fastCommon != null
			? FlatCstParserSupport.fastCurrentTokenIndex(d.fastCommon) : d.tokens.index();
		d.builder.enterRule(ruleIndex, altNum, startTok);
	}

	static int enterRecursionRule(@NotNull GreenCstParserDriver d, int ruleIndex, int startState, int invState, int prec) {
		d.parser.setState(startState);
		FlatCstParserSupport.pushPrecedence(d.parser, prec);
		int mark = d.depth;
		pushFrameMeta(d, ruleIndex, invState);
		int startTok = d.fastCommon != null
			? FlatCstParserSupport.fastCurrentTokenIndex(d.fastCommon) : d.tokens.index();
		d.builder.enterRecursionRule(ruleIndex, 0, prec, startTok);
		return mark;
	}

	static void exitRule(@NotNull GreenCstParserDriver d) {
		int maxRead = d.incTokens != null ? d.incTokens.getMaxReadTokIdx()
			: (d.fastCommon != null ? FlatCstParserSupport.fastCurrentTokenIndex(d.fastCommon) : d.tokens.index());
		d.builder.exitRule(maxRead);
		if (d.depth > 0) {
			int idx = --d.depth;
			int inv = d.invStateStack[idx];
			d.deferred.onFrameExit(idx, d.ruleStack[idx], inv);
			if (inv >= 0) {
				d.parser.setState(inv);
			}
		}
	}

	static void unrollRecursion(@NotNull GreenCstParserDriver d, int mark) {
		FlatCstParserSupport.popPrecedence(d.parser);
		int maxRead = d.incTokens != null ? d.incTokens.getMaxReadTokIdx()
			: (d.fastCommon != null ? FlatCstParserSupport.fastCurrentTokenIndex(d.fastCommon) : d.tokens.index());
		d.builder.exitRule(maxRead);
		if (d.depth > mark) {
			d.deferred.onUnroll(mark, d.depth, d.ruleStack, d.invStateStack);
			int inv = d.invStateStack[mark];
			d.depth = mark;
			if (inv >= 0) {
				d.parser.setState(inv);
			}
		}
	}

	static void throwNoViableAlt(@NotNull GreenCstParserDriver d, int state) throws RecognitionException {
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.builder.markError();
		FlatCstParserSupport.throwNoViableAlt(d.parser, state, buildSpine(d.ruleStack, d.invStateStack, d.depth));
	}

	static void throwFailedPredicate(@NotNull GreenCstParserDriver d, int state, @Nullable String pred, @Nullable String msg)
		throws RecognitionException
	{
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.builder.markError();
		FlatCstParserSupport.throwFailedPredicate(
			d.parser, state, pred, msg, buildSpine(d.ruleStack, d.invStateStack, d.depth));
	}

	static void recover(@NotNull GreenCstParserDriver d, @NotNull RecognitionException re) {
		d.deferred.flush(d.parser, d.ruleStack, d.invStateStack);
		d.builder.markError();
		FlatCstParserSupport.recoverExceptionAndDrain(
			d.parser, re, buildSpine(d.ruleStack, d.invStateStack, d.depth), d);
	}

	@NotNull
	static org.antlr.v4.runtime.tree.green.GreenCst finish(@NotNull GreenCstParserDriver d) {
		CharStream cs = d.charStream != null ? d.charStream : org.antlr.v4.runtime.CharStreams.fromString("");
		org.antlr.v4.runtime.tree.green.GreenCst cst = d.builder.finish(cs, d.parser.getRuleNames());
		d.finished = true;
		if (d.session != null) {
			d.session.commitParse(cst);
		}
		return cst;
	}

	@NotNull
	static ParserRuleContext buildSpine(int[] ruleStack, int[] invStateStack, int depth) {
		ParserRuleContext cur = null;
		for (int i = 0; i < depth; i++) {
			cur = FlatCstParserSupport.createSpineContext(ruleStack[i], cur, invStateStack[i]);
		}
		return cur != null ? cur : FlatCstParserSupport.createSpineContext(0, null, -1);
	}

	/**
	 * Tracks deferred epsilon {@code nextTokensContext} latching with zero
	 * heap allocation on valid parses.
	 *
	 * <p>Reads parallel {@code ruleStack}/{@code invStateStack} arrays rather than
	 * {@code FlatCstBuilder}'s stride-8 packed {@code frameStack}, terminating at
	 * the shared {@link FlatCstParserSupport#installDeferredNextTokens} entry.</p>
	 */
	static final class DeferredSyncTracker {
		private int state = -1;
		private int depth;
		private int livePrefix;
		@Nullable private int[] savedFrames;

		boolean hasDeferredSync() {
			return state >= 0;
		}

		void clear() {
			state = -1;
			livePrefix = 0;
		}

		void latchIfAbsent(int syncState, int currentDepth) {
			if (state < 0) {
				state = syncState;
				depth = currentDepth;
				livePrefix = currentDepth;
			}
		}

		void onFrameExit(int poppedDepth, int ruleIdx, int invState) {
			if (poppedDepth < livePrefix) {
				saveFrame(poppedDepth, ruleIdx, invState);
			}
		}

		void onUnroll(int mark, int currentDepth, int[] ruleStack, int[] invStateStack) {
			if (mark < livePrefix) {
				for (int d = Math.min(currentDepth - 1, livePrefix - 1); d >= mark; d--) {
					saveFrame(d, ruleStack[d], invStateStack[d]);
				}
			}
		}

		void flush(@NotNull Parser parser, int[] ruleStack, int[] invStateStack) {
			int latState = state;
			if (latState < 0) {
				return;
			}
			state = -1;
			int d = depth;
			int live = livePrefix;
			livePrefix = 0;
			ParserRuleContext cur = d <= 0 ? ParserRuleContext.EMPTY : null;
			int[] df = savedFrames;
			for (int i = 0; i < d; i++) {
				int ruleIdx;
				int invState;
				if (i < live) {
					ruleIdx = ruleStack[i];
					invState = invStateStack[i];
				}
				else {
					int off = i << 1;
					ruleIdx = df[off];
					invState = df[off + 1];
				}
				cur = FlatCstParserSupport.createSpineContext(ruleIdx, cur, invState);
			}
			FlatCstParserSupport.installDeferredNextTokens(parser, latState, cur);
		}

		private void saveFrame(int frameIdx, int ruleIdx, int invState) {
			int off = frameIdx << 1;
			int[] df = savedFrames;
			if (df == null) {
				df = new int[Math.max(64, off + 2)];
				savedFrames = df;
			}
			else if (off + 1 >= df.length) {
				df = Arrays.copyOf(df, Math.max(df.length << 1, off + 2));
				savedFrames = df;
			}
			df[off] = ruleIdx;
			df[off + 1] = invState;
			livePrefix = frameIdx;
		}
	}
}
