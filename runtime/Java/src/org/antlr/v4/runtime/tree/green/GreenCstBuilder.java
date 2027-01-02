/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.SoftReference;

/**
 * Mutable scratch builder assembling relative-width {@link GreenSlab} trees
 * with {@code O(1)} left-recursion reparenting, lossless packed trivia,
 * incremental {@link GreenSlab#KIND_SLICE_REF} splicing, and overflow-checked
 * width aggregation ({@code NG10}).
 *
 * <p>Backed by Loom-safe {@link java.lang.ref.SoftReference} scratch pools on
 * platform threads. Call {@link #finish(CharStream, String[])} or
 * {@link #abort()} in a {@code try/finally} block to release scratch arrays.</p>
 *
 * @since 4.13.2.25
 */
public final class GreenCstBuilder {
	static final int INITIAL_NODE_CAP = 64;
	static final int INITIAL_STACK_CAP = 32;

	/**
	 * Callback interface plugged in by {@code IncrementalParseSession} to
	 * attempt {@code O(1)} subtree reuse at rule entry ({@code NG11}).
	 *
	 * @since 4.13.2.25
	 */
	public interface ReuseHook {
		/**
		 * Attempts to reuse a cached subtree at {@code (ruleIndex, invState, entryPrecedence)}.
		 * If reused, the hook appends the {@link GreenSlab#KIND_SLICE_REF} via
		 * {@link GreenCstBuilder#appendReusedSlice} and advances the token stream.
		 *
		 * @param builder active green CST builder
		 * @param ruleIndex entering rule index
		 * @param invState invoking ATN state
		 * @param entryPrecedence entry precedence (0 for non-left-recursive rules)
		 * @return {@code true} if an untouched subtree was spliced and rule body may be skipped
		 */
		boolean tryReuse(@NotNull GreenCstBuilder builder, int ruleIndex, int invState, int entryPrecedence);
	}

	// Linked build arrays (package-private for GreenCstBuilderOps).
	int[] kindAndPayload;
	int[] firstChild;
	int[] nextSibling;
	int[] lastChild;
	int[] charWidth;
	int[] tokenWidth;
	int[] metaFlags;
	int[] lookaheadDelta;
	int[] entryPrecedence;
	int[] reqCtxDepth;
	int nodeCount;
	int leftRecCount;

	// Sidecar build buffers (sliceSlabs stored as Object[] so thread-local scratch holds strictly bootstrap JDK types).
	Token[] syntheticTokens;
	int syntheticCount;
	Object[] sliceSlabs;
	int[] sliceTargetNodes;
	int sliceCount;
	long[] triviaRecords;
	int triviaCount;

	// Active rule-frame stack (package-private for GreenCstBuilderOps pooling).
	int[] frameNode;
	int[] frameMaxReadTok;
	int[] frameStopTok;
	int[] framePrevLastChild;
	@Nullable Object[] poolBundle;
	@Nullable SoftReference<Object[]> poolRef;
	private int frameTop = -1;
	private int rootBuildIdx = GreenSlab.NONE;
	private int lastReusedStopTokIdx = -1;
	private boolean released;
	@Nullable private ReuseHook reuseHook;

	/**
	 * Creates a fresh {@code GreenCstBuilder}, borrowing pooled scratch arrays
	 * on platform threads when available.
	 */
	public GreenCstBuilder() {
		this(INITIAL_NODE_CAP);
	}

	/**
	 * Creates a fresh {@code GreenCstBuilder} with an initial node capacity hint,
	 * borrowing pooled scratch arrays when {@code initialNodeCap} fits inside the
	 * bounded thread-local pool or pre-sizing directly once for large fresh parses.
	 *
	 * @param initialNodeCap suggested initial node capacity ({@code >= 64})
	 * @since 4.13.2.25
	 */
	public GreenCstBuilder(int initialNodeCap) {
		GreenCstBuilderScratch.initBuilder(this, initialNodeCap);
	}

	/**
	 * Installs or clears an optional incremental {@link ReuseHook}.
	 *
	 * @param reuseHook incremental subtree reuse hook, or {@code null} to disable
	 */
	public void setReuseHook(@Nullable ReuseHook reuseHook) {
		this.reuseHook = reuseHook;
	}

	/**
	 * Compact rule-entry reuse probe ({@code <= 35 B MaxInlineSize}) called by
	 * generated {@code -green-cst} rules and {@code IncrementalParserInterpreter}.
	 *
	 * @param ruleIndex entering rule index
	 * @param invState invoking ATN state
	 * @return {@code true} if the rule was satisfied via subtree reuse
	 */
	public boolean tryReuseRule(int ruleIndex, int invState) {
		return reuseHook != null && reuseHook.tryReuse(this, ruleIndex, invState, 0);
	}

	/**
	 * Compact left-recursive rule-entry reuse probe ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param ruleIndex entering rule index
	 * @param invState invoking ATN state
	 * @param precedence entry precedence
	 * @return {@code true} if the rule was satisfied via subtree reuse
	 */
	public boolean tryReuseRule(int ruleIndex, int invState, int precedence) {
		return reuseHook != null && reuseHook.tryReuse(this, ruleIndex, invState, precedence);
	}

	/**
	 * Returns the build index of the currently active rule node, or
	 * {@link GreenSlab#NONE} when no rule frame is open.
	 *
	 * @return active build node index, or {@link GreenSlab#NONE}
	 */
	public int currentRuleNode() {
		return frameTop >= 0 ? frameNode[frameTop] : GreenSlab.NONE;
	}

	/**
	 * Enters a non-left-recursive rule frame.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum initial outer alternative number
	 * @param startTokIdx starting raw token index
	 * @return allocated build node index
	 */
	public int enterRule(int ruleIndex, int altNum, int startTokIdx) {
		int idx = allocNode(GreenSlab.packRule(ruleIndex, altNum), 0, 0, 0);
		attachToCurrentParent(idx);
		pushFrame(idx, startTokIdx - 1, startTokIdx - 1);
		return idx;
	}

	/**
	 * Enters a left-recursive precedence rule frame and records {@code precedence}.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum initial outer alternative number
	 * @param precedence entry precedence level
	 * @param startTokIdx starting raw token index
	 * @return allocated build node index
	 */
	public int enterRecursionRule(int ruleIndex, int altNum, int precedence, int startTokIdx) {
		int idx = allocNode(GreenSlab.packRule(ruleIndex, altNum), 0, 0, GreenSlab.FLAG_IS_LEFT_REC_ROOT);
		leftRecCount++;
		entryPrecedence[idx] = precedence;
		attachToCurrentParent(idx);
		pushFrame(idx, startTokIdx - 1, startTokIdx - 1);
		return idx;
	}

	/**
	 * Performs strict {@code O(1)} left-recursion reparenting: wraps the current
	 * top rule node as the first child of a newly allocated parent rule node,
	 * moving {@link GreenSlab#FLAG_IS_LEFT_REC_ROOT} to the new outer root.
	 *
	 * @param ruleIndex left-recursive rule index
	 * @param altNum outer alternative number for the new parent
	 * @return new parent build node index
	 */
	public int pushNewRecursionContext(int ruleIndex, int altNum) {
		if (frameTop < 0) {
			throw new IllegalStateException("No active rule frame to reparent");
		}
		int oldChild = frameNode[frameTop];
		int oldParent = frameTop > 0 ? frameNode[frameTop - 1] : GreenSlab.NONE;
		int origPrec = entryPrecedence[oldChild];

		metaFlags[oldChild] &= ~GreenSlab.FLAG_IS_LEFT_REC_ROOT;
		int newParent = allocNode(GreenSlab.packRule(ruleIndex, altNum),
			charWidth[oldChild], tokenWidth[oldChild],
			(metaFlags[oldChild] & (GreenSlab.FLAG_HAS_ERROR | GreenSlab.FLAG_USED_FULL_LL
				| GreenSlab.FLAG_HAS_PREDICATE | GreenSlab.FLAG_HAS_EOF)) | GreenSlab.FLAG_IS_LEFT_REC_ROOT);
		entryPrecedence[newParent] = origPrec;
		reqCtxDepth[newParent] = reqCtxDepth[oldChild];

		if (oldParent == GreenSlab.NONE) {
			rootBuildIdx = newParent;
		}
		else {
			if (firstChild[oldParent] == oldChild) {
				firstChild[oldParent] = newParent;
			}
			else {
				int prev = framePrevLastChild[frameTop - 1];
				if (prev != GreenSlab.NONE && nextSibling[prev] == oldChild) {
					nextSibling[prev] = newParent;
				}
				else {
					int scan = firstChild[oldParent];
					while (scan != GreenSlab.NONE && nextSibling[scan] != oldChild) {
						scan = nextSibling[scan];
					}
					if (scan != GreenSlab.NONE) {
						nextSibling[scan] = newParent;
					}
				}
			}
			if (lastChild[oldParent] == oldChild) {
				lastChild[oldParent] = newParent;
			}
		}

		nextSibling[oldChild] = GreenSlab.NONE;
		firstChild[newParent] = oldChild;
		lastChild[newParent] = oldChild;
		frameNode[frameTop] = newParent;
		return newParent;
	}

	/**
	 * Updates the outer alternative number on the active rule frame.
	 *
	 * @param altNum outer alternative number
	 */
	public void setAltNumber(int altNum) {
		if (frameTop >= 0) {
			int idx = frameNode[frameTop];
			int ruleIdx = (kindAndPayload[idx] & GreenSlab.PAYLOAD_MASK) >>> GreenSlab.RULE_INDEX_SHIFT;
			kindAndPayload[idx] = GreenSlab.packRule(ruleIdx, altNum);
		}
	}

	/**
	 * Marks the active rule frame with {@link GreenSlab#FLAG_HAS_ERROR}.
	 */
	public void markError() {
		if (frameTop >= 0) {
			metaFlags[frameNode[frameTop]] |= GreenSlab.FLAG_HAS_ERROR;
		}
	}

	/**
	 * Marks the active rule frame with {@link GreenSlab#FLAG_HAS_PREDICATE}.
	 */
	public void markPredicate() {
		if (frameTop >= 0) {
			metaFlags[frameNode[frameTop]] |= GreenSlab.FLAG_HAS_PREDICATE;
		}
	}

	/**
	 * Records a full-context LL decision that inspected {@code poppedFrames}
	 * physical caller frames ({@code P-4}), propagating {@code reqCtxDepth}
	 * upward across enclosing active frames.
	 *
	 * @param poppedFrames physical caller frames popped ({@code >= 1})
	 */
	public void recordFullContextDepth(int poppedFrames) {
		if (frameTop < 0 || poppedFrames <= 0) {
			return;
		}
		metaFlags[frameNode[frameTop]] |= GreenSlab.FLAG_USED_FULL_LL;
		for (int j = 0; j <= frameTop; j++) {
			int needed = poppedFrames - j;
			if (needed <= 0) {
				break;
			}
			int node = frameNode[frameTop - j];
			if (needed > reqCtxDepth[node]) {
				reqCtxDepth[node] = needed;
			}
		}
	}

	/**
	 * Appends a syntax or error token leaf (with optional packed trivia records)
	 * to the current rule frame.
	 *
	 * @param tokenType token type ({@link Token#EOF} or user token type)
	 * @param channel non-negative token channel
	 * @param fullCharWidth total code-point width including attached trivia ({@code >= 0})
	 * @param fullTokenWidth total raw-token count including attached trivia ({@code >= 0})
	 * @param isError {@code true} for {@link GreenSlab#KIND_ERROR}
	 * @param packedTrivia optional packed trivia records (with final record marked {@code isLast})
	 * @param triviaOff offset in {@code packedTrivia} ({@code >= 0})
	 * @param triviaLen number of records in {@code packedTrivia} ({@code >= 0})
	 * @param stopTokIdx raw token stream index of the last token covered by this leaf
	 * @return allocated build node index
	 * @throws IllegalArgumentException if widths or trivia slice bounds are negative/out of range
	 */
	public int appendToken(int tokenType,
						   int channel,
						   int fullCharWidth,
						   int fullTokenWidth,
						   boolean isError,
						   @Nullable long[] packedTrivia,
						   int triviaOff,
						   int triviaLen,
						   int stopTokIdx)
	{
		if (fullCharWidth < 0 || fullTokenWidth < 0 || triviaOff < 0 || triviaLen < 0) {
			throw new IllegalArgumentException("Negative token widths or trivia bounds");
		}
		if (packedTrivia != null && triviaLen > 0
			&& ((long) triviaOff + (long) triviaLen) > packedTrivia.length) {
			throw new IllegalArgumentException("Trivia slice exceeds packedTrivia length");
		}
		int kind = isError ? GreenSlab.KIND_ERROR : GreenSlab.KIND_TOKEN;
		int flags = isError ? GreenSlab.FLAG_HAS_ERROR : 0;
		if (tokenType == Token.EOF) {
			flags |= GreenSlab.FLAG_HAS_EOF;
		}
		long nextTriviaCount = (long) triviaCount + (long) triviaLen;
		if (packedTrivia != null && triviaLen > 0 && nextTriviaCount <= GreenSlab.META_PAYLOAD_MASK) {
			int start = triviaCount;
			GreenCstBuilderScratch.ensureTriviaCap(this, (int) nextTriviaCount);
			System.arraycopy(packedTrivia, triviaOff, triviaRecords, start, triviaLen);
			triviaCount = (int) nextTriviaCount;
			flags |= GreenSlab.FLAG_HAS_TRIVIA | start;
		}
		int idx = allocNode(GreenSlab.packToken(kind, channel, tokenType), fullCharWidth, fullTokenWidth, flags);
		attachToCurrentParent(idx);
		if (frameTop >= 0) {
			int p = frameNode[frameTop];
			charWidth[p] = GreenCstBuilderScratch.safeAdd(charWidth[p], fullCharWidth);
			tokenWidth[p] = GreenCstBuilderScratch.safeAdd(tokenWidth[p], fullTokenWidth);
			metaFlags[p] |= (flags & (GreenSlab.FLAG_HAS_ERROR | GreenSlab.FLAG_HAS_EOF));
			if (stopTokIdx > frameStopTok[frameTop]) {
				frameStopTok[frameTop] = stopTokIdx;
			}
			if (stopTokIdx > frameMaxReadTok[frameTop]) {
				frameMaxReadTok[frameTop] = stopTokIdx;
			}
		}
		return idx;
	}

	/**
	 * Appends a {@link GreenSlab#KIND_SYNTHETIC} missing token leaf to the active frame.
	 *
	 * @param syntheticToken fabricated missing token
	 * @return allocated build node index
	 */
	public int appendSynthetic(@NotNull Token syntheticToken) {
		GreenCstBuilderScratch.ensureSyntheticCap(this);
		int synId = syntheticCount++;
		syntheticTokens[synId] = syntheticToken;
		int idx = allocNode(GreenSlab.packSynthetic(synId), 0, 0, GreenSlab.FLAG_HAS_ERROR);
		attachToCurrentParent(idx);
		if (frameTop >= 0) {
			metaFlags[frameNode[frameTop]] |= GreenSlab.FLAG_HAS_ERROR;
		}
		return idx;
	}

	/**
	 * Appends a {@link GreenSlab#KIND_SLICE_REF} stub referencing an untouched
	 * subtree in {@code targetSlab} and updates parent widths and lookahead
	 * watermarks ({@code P-7}).
	 *
	 * @param targetSlab historical slab containing the reused subtree
	 * @param targetNodeIdx node index inside {@code targetSlab}
	 * @param mappedStopTokIdx new-stream stop token index of the reused subtree
	 * @param mappedMaxReadTokIdx new-stream max-read token index ({@code mappedStopTokIdx + lookaheadDelta})
	 * @return allocated build node index
	 */
	public int appendReusedSlice(@NotNull GreenSlab targetSlab,
								 int targetNodeIdx,
								 int mappedStopTokIdx,
								 int mappedMaxReadTokIdx)
	{
		GreenCstBuilderScratch.ensureSliceCap(this);
		int cw = targetSlab.getCharWidth(targetNodeIdx);
		int tw = targetSlab.getTokenWidth(targetNodeIdx);
		int propagatedFlags = targetSlab.getMetaFlags(targetNodeIdx)
			& (GreenSlab.FLAG_HAS_ERROR | GreenSlab.FLAG_USED_FULL_LL
				| GreenSlab.FLAG_HAS_PREDICATE | GreenSlab.FLAG_HAS_EOF);

		int refId = sliceCount++;
		sliceSlabs[refId] = targetSlab;
		sliceTargetNodes[refId] = targetNodeIdx;
		this.lastReusedStopTokIdx = mappedStopTokIdx;
		int idx = allocNode(GreenSlab.packSliceRef(refId), cw, tw, propagatedFlags);
		attachToCurrentParent(idx);
		if (frameTop >= 0) {
			int p = frameNode[frameTop];
			charWidth[p] = GreenCstBuilderScratch.safeAdd(charWidth[p], cw);
			tokenWidth[p] = GreenCstBuilderScratch.safeAdd(tokenWidth[p], tw);
			metaFlags[p] |= propagatedFlags;
			if (mappedStopTokIdx > frameStopTok[frameTop]) {
				frameStopTok[frameTop] = mappedStopTokIdx;
			}
			if (mappedMaxReadTokIdx > frameMaxReadTok[frameTop]) {
				frameMaxReadTok[frameTop] = mappedMaxReadTokIdx;
			}
		}
		return idx;
	}

	/**
	 * Returns the mapped stop raw-token index of the most recently appended
	 * reused slice, or {@code -1} if none has been appended.
	 *
	 * @return last reused stop token index, or {@code -1}
	 * @since 4.13.2.25
	 */
	public int getLastReusedStopTokIdx() {
		return lastReusedStopTokIdx;
	}

	/**
	 * Exits the active rule frame, recording exact {@code lookaheadTokDelta}
	 * and propagating widths, flags, and {@code maxReadTokIdx} to its parent.
	 *
	 * @param currentMaxReadTokIdx stream watermark at rule exit
	 */
	public void exitRule(int currentMaxReadTokIdx) {
		if (frameTop < 0) {
			return;
		}
		int child = frameNode[frameTop];
		int childStop = frameStopTok[frameTop];
		int childMaxRead = Math.max(frameMaxReadTok[frameTop], currentMaxReadTokIdx);
		lookaheadDelta[child] = childMaxRead > childStop ? (childMaxRead - childStop) : 0;
		frameTop--;
		if (frameTop >= 0) {
			int parent = frameNode[frameTop];
			charWidth[parent] = GreenCstBuilderScratch.safeAdd(charWidth[parent], charWidth[child]);
			tokenWidth[parent] = GreenCstBuilderScratch.safeAdd(tokenWidth[parent], tokenWidth[child]);
			metaFlags[parent] |= (metaFlags[child]
				& (GreenSlab.FLAG_HAS_ERROR | GreenSlab.FLAG_USED_FULL_LL
					| GreenSlab.FLAG_HAS_PREDICATE | GreenSlab.FLAG_HAS_EOF));
			if (childStop > frameStopTok[frameTop]) {
				frameStopTok[frameTop] = childStop;
			}
			if (childMaxRead > frameMaxReadTok[frameTop]) {
				frameMaxReadTok[frameTop] = childMaxRead;
			}
		}
	}

	/**
	 * Linearizes the built tree into an immutable {@link GreenCst} and returns
	 * scratch arrays to the thread-local pool.
	 *
	 * @param charStream current document char stream (owned by {@link GreenCst})
	 * @param ruleNames optional parser rule names
	 * @return immutable {@link GreenCst}
	 * @throws IllegalStateException if this builder was already finished or aborted
	 */
	@NotNull
	public GreenCst finish(@NotNull CharStream charStream, @Nullable String[] ruleNames) {
		if (released) {
			throw new IllegalStateException("GreenCstBuilder already finished or aborted");
		}
		try {
			return GreenCstBuilderOps.linearizeAndFinish(this, rootBuildIdx, charStream, ruleNames);
		}
		finally {
			release();
		}
	}

	/**
	 * Releases pooled scratch buffers on abnormal termination.
	 */
	public void abort() {
		release();
	}

	private void release() {
		if (!released) {
			released = true;
			GreenCstBuilderScratch.releaseScratch(this);
		}
	}

	private int allocNode(int kp, int cw, int tw, int mf) {
		int idx = nodeCount;
		if (idx == kindAndPayload.length) {
			GreenCstBuilderScratch.growNodes(this, idx);
		}
		nodeCount = idx + 1;
		kindAndPayload[idx] = kp;
		firstChild[idx] = GreenSlab.NONE;
		nextSibling[idx] = GreenSlab.NONE;
		lastChild[idx] = GreenSlab.NONE;
		charWidth[idx] = cw;
		tokenWidth[idx] = tw;
		metaFlags[idx] = mf;
		lookaheadDelta[idx] = 0;
		entryPrecedence[idx] = 0;
		reqCtxDepth[idx] = 0;
		return idx;
	}

	private void attachToCurrentParent(int idx) {
		if (frameTop < 0) {
			if (rootBuildIdx == GreenSlab.NONE) {
				rootBuildIdx = idx;
			}
			return;
		}
		int p = frameNode[frameTop];
		int last = lastChild[p];
		framePrevLastChild[frameTop] = last;
		if (last == GreenSlab.NONE) {
			firstChild[p] = idx;
		}
		else {
			nextSibling[last] = idx;
		}
		lastChild[p] = idx;
	}

	private void pushFrame(int nodeIdx, int initStopTok, int initMaxReadTok) {
		int next = frameTop + 1;
		if (next == frameNode.length) {
			GreenCstBuilderScratch.growFrames(this);
		}
		frameTop = next;
		frameNode[next] = nodeIdx;
		frameStopTok[next] = initStopTok;
		frameMaxReadTok[next] = initMaxReadTok;
		framePrevLastChild[next] = GreenSlab.NONE;
	}
}
