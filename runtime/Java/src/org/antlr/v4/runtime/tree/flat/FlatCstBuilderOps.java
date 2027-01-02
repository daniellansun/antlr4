/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.SoftReference;
import java.util.Arrays;
import java.util.Objects;

/**
 * Package-private engine implementing {@link FlatCstBuilder} thread-pooled
 * scratch lifecycle, deferred epsilon-sync materialization, transient
 * prediction-spine reuse, {@code O(1)} left-recursion reparenting, and
 * consolidated cold slow/recovery dispatchers ({@code > 325 B}) so
 * {@link FlatCstBuilder}'s hot entry points stay compact for OpenJDK 8/17/25
 * C2 inlining.
 */
final class FlatCstBuilderOps {
	static final int FORCE_SPARSE = -2;
	static final int OP_MATCH = 0;
	static final int OP_MATCH_STATE = 1;
	static final int OP_MATCH_EOF = 2;
	static final int OP_MATCH_WILDCARD = 3;
	static final int OP_MATCH_SET = 4;
	static final int OP_MATCH_SET_EOF = 5;
	static final int OP_MATCH_SET2 = 6;
	static final int OP_MATCH_SET_MASK = 7;

	static final int SYNC_LA = 0;
	static final int SYNC_CHOICE_MISS = 1;
	static final int RECOVER_EXCEPTION = 2;
	static final int FLUSH_DEFERRED = 3;

	private static final int INITIAL_STACK_FRAMES = 32;
	private static final int INITIAL_STACK_INTS = INITIAL_STACK_FRAMES << FlatCstBuilder.FRAME_SHIFT;
	private static final int MAX_POOLED_NODE_CAP = 32768;
	private static final int MAX_POOLED_STACK_INTS = 256 << FlatCstBuilder.FRAME_SHIFT;
	private static final int MAX_POOLED_DEFERRED_INTS = 512;
	private static final int GROWTH_1_5X_NODE_THRESHOLD = 65536;

	/**
	 * ClassLoader-safe bootstrap-type scratch pool storing a single
	 * {@code SoftReference<Object[]>} per platform thread:
	 * {@code [0..3]} SoA node arrays, {@code [4]} stride-8 frame stack,
	 * {@code [5]} nullable deferred-sync frame stack, {@code [6]} self-ref.
	 */
	private static final ThreadLocal<Object[]> SCRATCH_POOL = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	private FlatCstBuilderOps() {
	}

	static boolean isCurrentThreadVirtual() {
		return org.antlr.v4.runtime.RuntimeTreeSupport.isCurrentThreadVirtual();
	}

	@SuppressWarnings("unchecked")
	static void initBuffers(@NotNull FlatCstBuilder b, boolean usePool) {
		int cap = FlatCstParserSupport.estimateInitialNodeCap(b.tokens);
		if (usePool && !isCurrentThreadVirtual()) {
			Object[] slot = SCRATCH_POOL.get();
			SoftReference<Object[]> ref = (SoftReference<Object[]>) slot[0];
			Object[] bundle = ref != null ? ref.get() : null;
			if (bundle != null) {
				slot[0] = null;
				b.poolSlot = slot;
				b.poolBundle = bundle;
				int[] pooledKp = (int[]) bundle[0];
				if (pooledKp.length >= cap) {
					b.kindAndPayload = pooledKp;
					b.parentIdx = (int[]) bundle[1];
					b.firstChild = (int[]) bundle[2];
					b.nextSibling = (int[]) bundle[3];
				}
				else {
					b.kindAndPayload = new int[cap];
					b.parentIdx = new int[cap];
					b.firstChild = new int[cap];
					b.nextSibling = new int[cap];
				}
				b.frameStack = (int[]) bundle[4];
				b.deferredFrames = (int[]) bundle[5];
				return;
			}
			int[] kp = new int[cap];
			int[] par = new int[cap];
			int[] fc = new int[cap];
			int[] ns = new int[cap];
			int[] fs = new int[INITIAL_STACK_INTS];
			b.kindAndPayload = kp;
			b.parentIdx = par;
			b.firstChild = fc;
			b.nextSibling = ns;
			b.frameStack = fs;
			if (cap <= MAX_POOLED_NODE_CAP) {
				Object[] fresh = new Object[] { kp, par, fc, ns, fs, null, null };
				fresh[6] = new SoftReference<>(fresh);
				b.poolSlot = slot;
				b.poolBundle = fresh;
			}
			return;
		}
		b.kindAndPayload = new int[cap];
		b.parentIdx = new int[cap];
		b.firstChild = new int[cap];
		b.nextSibling = new int[cap];
		b.frameStack = new int[INITIAL_STACK_INTS];
	}

	static void releaseScratch(@NotNull FlatCstBuilder b) {
		Object[] slot = b.poolSlot;
		Object[] bundle = b.poolBundle;
		b.poolSlot = null;
		b.poolBundle = null;
		if (slot == null || bundle == null) {
			return;
		}
		int[] kp = b.kindAndPayload;
		int[] par = b.parentIdx;
		int[] fc = b.firstChild;
		int[] ns = b.nextSibling;
		if (kp != null && par != null && fc != null && ns != null
				&& kp.length <= MAX_POOLED_NODE_CAP
				&& par.length == kp.length && fc.length == kp.length && ns.length == kp.length) {
			bundle[0] = kp;
			bundle[1] = par;
			bundle[2] = fc;
			bundle[3] = ns;
		}
		if (b.frameStack != null && b.frameStack.length <= MAX_POOLED_STACK_INTS) {
			bundle[4] = b.frameStack;
		}
		if (b.deferredFrames != null && b.deferredFrames.length <= MAX_POOLED_DEFERRED_INTS) {
			bundle[5] = b.deferredFrames;
		}
		slot[0] = bundle[6];
	}

	static int enterRuleSlow(@NotNull FlatCstBuilder b,
							 int ruleIndex,
							 int altNum,
							 int startState,
							 int parentState)
	{
		if (ruleIndex < 0 || ruleIndex > FlatCst.MAX_RULE_INDEX) {
			throw new IllegalArgumentException("ruleIndex out of range: " + ruleIndex);
		}
		if (altNum < 0 || altNum > FlatCst.ALT_NUM_MASK) {
			throw new IllegalArgumentException("altNum out of range: " + altNum);
		}
		if (b.parser != null && startState >= 0) {
			b.parser.setState(startState);
		}
		int n = allocNode(b);
		b.kindAndPayload[n] = (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
		int d = b.depth;
		int base = d << FlatCstBuilder.FRAME_SHIFT;
		int[] fs = b.frameStack;
		if (base >= fs.length) {
			fs = growStack(b);
		}
		int prevSib;
		if (d > 0) {
			int pBase = base - FlatCstBuilder.FRAME_STRIDE;
			int parent = fs[pBase + FlatCstBuilder.OFF_NODE];
			b.parentIdx[n] = parent;
			prevSib = fs[pBase + FlatCstBuilder.OFF_LAST_CHILD];
			if (prevSib == FlatCst.NONE) {
				b.firstChild[parent] = n;
			}
			else {
				b.nextSibling[prevSib] = n;
			}
			fs[pBase + FlatCstBuilder.OFF_LAST_CHILD] = n;
		}
		else {
			b.parentIdx[n] = FlatCst.NONE;
			b.rootIndex = n;
			prevSib = FlatCst.NONE;
		}
		int startTok = b.tokens != null
			? FlatCstParserSupport.currentTokenIndex(b.tokens, b.fastCommon)
			: FlatCst.NONE;
		fs[base + FlatCstBuilder.OFF_NODE] = n;
		fs[base + FlatCstBuilder.OFF_INV_STATE] = parentState;
		fs[base + FlatCstBuilder.OFF_START_TOK] = startTok;
		fs[base + FlatCstBuilder.OFF_FIRST_LEAF] = FlatCst.NONE;
		fs[base + FlatCstBuilder.OFF_LAST_LEAF] = FlatCst.NONE;
		fs[base + FlatCstBuilder.OFF_LAST_CHILD] = FlatCst.NONE;
		fs[base + FlatCstBuilder.OFF_REC_PREV_SIB] = prevSib;
		b.depth = d + 1;
		return n;
	}

	static void throwBadSetAlt(int depth, int altNum) {
		if (depth <= 0) {
			throw new IllegalStateException("No active rule frame");
		}
		throw new IllegalArgumentException("altNum out of range: " + altNum);
	}

	static int encodeToken(int kind, int tokenIndex) {
		if ((tokenIndex & ~FlatCst.PAYLOAD_MASK) != 0) {
			throw new IllegalArgumentException("tokenIndex out of range: " + tokenIndex);
		}
		return (kind << FlatCst.KIND_SHIFT) | tokenIndex;
	}

	static void saveDeferredFrame(@NotNull FlatCstBuilder b, int frameIdx, int node, int invState) {
		int off = frameIdx << 1;
		int[] df = b.deferredFrames;
		if (df == null || off + 1 >= df.length) {
			df = growDeferredFrames(b, off + 2);
		}
		df[off] = (b.kindAndPayload[node] & FlatCst.PAYLOAD_MASK) >>> FlatCst.RULE_INDEX_SHIFT;
		df[off + 1] = invState;
		b.deferredLivePrefix = frameIdx;
	}

	@NotNull
	private static int[] growDeferredFrames(@NotNull FlatCstBuilder b, int minLen) {
		int[] df = b.deferredFrames;
		int cap = df == null ? Math.max(64, minLen) : doubledCapacity(df.length, minLen);
		int[] grown = df == null ? new int[cap] : Arrays.copyOf(df, cap);
		b.deferredFrames = grown;
		return grown;
	}

	static void flushDeferredSync(@NotNull FlatCstBuilder b) {
		if (b.deferredSyncState >= 0) {
			try {
				syncOrRecoverSlow(b, FLUSH_DEFERRED, 0, null);
			}
			catch (RecognitionException impossible) {
				throw new IllegalStateException(impossible);
			}
		}
	}

	/**
	 * Consolidated cold exit/unroll handler ({@code > 325 B} with sparse-span
	 * recording so C2 never bloats {@link FlatCstBuilder#exitRule()} past
	 * OpenJDK 8 {@code InlineSmallCode}).
	 */
	static void exitRuleSlow(@NotNull FlatCstBuilder b, boolean isUnroll, int recMark) {
		if (isUnroll) {
			if (b.depth <= 0 || b.depth - 1 != recMark) {
				throw new IllegalStateException("Mismatched unrollRecursion mark: " + recMark);
			}
			if (b.parser != null) {
				FlatCstParserSupport.popPrecedence(b.parser);
			}
		}
		else if (b.depth <= 0) {
			throw new IllegalStateException("Unbalanced exitRule()");
		}
		int d = --b.depth;
		int base = d << FlatCstBuilder.FRAME_SHIFT;
		int[] fs = b.frameStack;
		int node = fs[base + FlatCstBuilder.OFF_NODE];
		int invState = fs[base + FlatCstBuilder.OFF_INV_STATE];
		if (d < b.deferredLivePrefix) {
			saveDeferredFrame(b, d, node, invState);
		}
		if (!isUnroll && b.parser != null) {
			b.parser.setState(invState);
		}
		int startTok = fs[base + FlatCstBuilder.OFF_START_TOK];
		int stopTok = currentStopTokenIndex(b);
		if (b.tokens != null && (b.firstChild[node] == FlatCst.NONE
			|| fs[base + FlatCstBuilder.OFF_FIRST_LEAF] != startTok
			|| fs[base + FlatCstBuilder.OFF_LAST_LEAF] != stopTok)) {
			int spN = b.sparseSpanCount;
			int[] spNodes = b.sparseRuleNodes;
			if (spNodes == null) {
				b.sparseRuleNodes = new int[8];
				b.sparseStartTok = new int[8];
				b.sparseStopTok = new int[8];
			}
			else if (spN == spNodes.length) {
				int cap = doubledCapacity(spN);
				b.sparseRuleNodes = Arrays.copyOf(spNodes, cap);
				b.sparseStartTok = Arrays.copyOf(b.sparseStartTok, cap);
				b.sparseStopTok = Arrays.copyOf(b.sparseStopTok, cap);
			}
			b.sparseRuleNodes[spN] = node;
			b.sparseStartTok[spN] = startTok;
			b.sparseStopTok[spN] = stopTok;
			b.sparseSpanCount = spN + 1;
		}
		if (d > 0) {
			int pBase = base - FlatCstBuilder.FRAME_STRIDE;
			if (fs[base + FlatCstBuilder.OFF_REC_PREV_SIB] == FlatCst.NONE) {
				fs[pBase + FlatCstBuilder.OFF_FIRST_LEAF] = startTok;
			}
			fs[pBase + FlatCstBuilder.OFF_LAST_LEAF] = stopTok;
		}
	}

	static int pushRecursionSlow(@NotNull FlatCstBuilder b, int ruleIndex, int altNum, int startState) {
		int d = b.depth;
		if (d <= 0) {
			throw new IllegalStateException("No active recursion frame");
		}
		if (ruleIndex < 0 || ruleIndex > FlatCst.MAX_RULE_INDEX) {
			throw new IllegalArgumentException("ruleIndex out of range: " + ruleIndex);
		}
		if (altNum < 0 || altNum > FlatCst.ALT_NUM_MASK) {
			throw new IllegalArgumentException("altNum out of range: " + altNum);
		}
		int idx = d - 1;
		int base = idx << FlatCstBuilder.FRAME_SHIFT;
		int[] fs = b.frameStack;
		int prev = fs[base + FlatCstBuilder.OFF_NODE];
		if (idx < b.deferredLivePrefix) {
			saveDeferredFrame(b, idx, prev, fs[base + FlatCstBuilder.OFF_INV_STATE]);
		}
		int prevStop = currentStopTokenIndex(b);
		int startTok = fs[base + FlatCstBuilder.OFF_START_TOK];
		if (b.tokens != null && (b.firstChild[prev] == FlatCst.NONE
			|| fs[base + FlatCstBuilder.OFF_FIRST_LEAF] != startTok
			|| fs[base + FlatCstBuilder.OFF_LAST_LEAF] != prevStop)) {
			recordSparseSpan(b, prev, startTok, prevStop);
		}
		int recIdx = allocNode(b);
		int parent = b.parentIdx[prev];
		int prevSib = fs[base + FlatCstBuilder.OFF_REC_PREV_SIB];
		b.kindAndPayload[recIdx] = (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
		b.parentIdx[recIdx] = parent;
		b.firstChild[recIdx] = prev;
		b.nextSibling[recIdx] = b.nextSibling[prev];
		b.parentIdx[prev] = recIdx;
		b.nextSibling[prev] = FlatCst.NONE;
		if (parent >= 0) {
			if (prevSib >= 0) {
				b.nextSibling[prevSib] = recIdx;
			}
			else {
				b.firstChild[parent] = recIdx;
			}
			if (idx > 0 && fs[base - FlatCstBuilder.FRAME_STRIDE + FlatCstBuilder.OFF_LAST_CHILD] == prev) {
				fs[base - FlatCstBuilder.FRAME_STRIDE + FlatCstBuilder.OFF_LAST_CHILD] = recIdx;
			}
		}
		else {
			b.rootIndex = recIdx;
		}
		fs[base + FlatCstBuilder.OFF_NODE] = recIdx;
		fs[base + FlatCstBuilder.OFF_LAST_CHILD] = prev;
		fs[base + FlatCstBuilder.OFF_FIRST_LEAF] = startTok;
		fs[base + FlatCstBuilder.OFF_LAST_LEAF] = prevStop;
		if (b.parser != null && startState >= 0) {
			b.parser.setState(startState);
		}
		return recIdx;
	}

	static int appendLeaf(@NotNull FlatCstBuilder b, int kind, int tokenIndex) {
		int encoded = encodeToken(kind, tokenIndex);
		int node = allocNode(b);
		b.kindAndPayload[node] = encoded;
		attachNode(b, node, tokenIndex);
		return node;
	}

	static int addMissingToken(@NotNull FlatCstBuilder b, @NotNull Token token) {
		Objects.requireNonNull(token, "token");
		int synIdx = appendSyntheticToken(b, token);
		int node = allocNode(b);
		b.kindAndPayload[node] = encodeToken(FlatCst.KIND_SYNTHETIC, synIdx);
		attachNode(b, node, FORCE_SPARSE);
		return node;
	}

	static int la1Generic(@NotNull FlatCstBuilder b) {
		return FlatCstParserSupport.la1(requireTokens(b), b.fastCommon);
	}

	/**
	 * Consolidated cold matcher/recovery dispatcher intentionally sized above
	 * {@code 325 B} ({@code FreqInlineSize}) so C2 never inlines cold recovery
	 * or EOF/generic paths into {@link FlatCstBuilder#match},
	 * {@link FlatCstBuilder#matchSet2}, or {@link FlatCstBuilder#matchSetMask}.
	 */
	static void matchSlowDispatch(@NotNull FlatCstBuilder b, int op, int state, int a1, int a2, long mask)
		throws RecognitionException
	{
		FlatCstParserSupport.invalidateCursor(b.sessionState);
		Parser p = requireParser(b);
		if (state >= 0) {
			p.setState(state);
		}
		boolean matched;
		// Standard ANTLR 4 contract: single-token/EOF/wildcard misses record synthetic missing tokens
		// (Parser._matchRecover), whereas set misses omit them (Parser._matchSet* -> _recoverInline).
		boolean recordMissingAsError = true;
		switch (op) {
		case OP_MATCH:
		case OP_MATCH_STATE:
			if (a1 == Token.EOF) {
				if (b.la1() == Token.EOF) {
					finishMatchEof(b, p);
					return;
				}
				matched = false;
			}
			else {
				matched = b.la1() == a1;
			}
			break;
		case OP_MATCH_EOF:
			if (b.la1() == Token.EOF) {
				finishMatchEof(b, p);
				return;
			}
			matched = false;
			break;
		case OP_MATCH_WILDCARD:
			matched = b.la1() > 0;
			break;
		case OP_MATCH_SET:
			matched = a1 != 0;
			recordMissingAsError = false;
			break;
		case OP_MATCH_SET_EOF:
			if (a1 != 0) {
				if (b.la1() == Token.EOF) {
					finishMatchEof(b, p);
					return;
				}
				matched = true;
			}
			else {
				matched = false;
				recordMissingAsError = false;
			}
			break;
		case OP_MATCH_SET2: {
			int la = b.la1();
			matched = la == a1 || la == a2;
			recordMissingAsError = false;
			break;
		}
		case OP_MATCH_SET_MASK: {
			int d = b.la1() - a1;
			matched = (d & ~0x3f) == 0 && ((1L << d) & mask) != 0L;
			recordMissingAsError = false;
			break;
		}
		default:
			throw new IllegalStateException("Unknown match op: " + op);
		}
		if (!matched) {
			flushDeferredSync(b);
			try {
				int lastReal = FlatCstParserSupport.recoverInlineAndDrain(
					p, materializeActiveSpine(b), b, recordMissingAsError);
				if (lastReal >= 0) {
					b.lastConsumedTokIdx = lastReal;
				}
			}
			finally {
				FlatCstParserSupport.invalidateCursor(b.sessionState);
			}
			return;
		}
		consumeMatchedNonEof(b, p);
	}

	private static void finishMatchEof(@NotNull FlatCstBuilder b, @NotNull Parser p) {
		FlatCstParserSupport.markMatchedEOF(p);
		FlatCstParserSupport.reportMatchIfNeeded(p);
		int eofIdx = FlatCstParserSupport.currentTokenIndex(requireTokens(b), b.fastCommon);
		if (eofIdx >= 0) {
			int kind = FlatCstParserSupport.isInErrorRecoveryMode(p) ? FlatCst.KIND_ERROR : FlatCst.KIND_TERMINAL;
			appendLeaf(b, kind, eofIdx);
		}
	}

	static void consumeSlow(@NotNull FlatCstBuilder b, int state) {
		FlatCstParserSupport.invalidateCursor(b.sessionState);
		Parser p = requireParser(b);
		p.setState(state);
		consumeMatchedNonEof(b, p);
		FlatCstParserSupport.invalidateCursor(b.sessionState);
	}

	static void matchKwSlow(@NotNull FlatCstBuilder b, int state, int ttype, @NotNull String literal)
		throws RecognitionException
	{
		FlatCstParserSupport.invalidateCursor(b.sessionState);
		Parser p = requireParser(b);
		flushDeferredSync(b);
		try {
			int lastReal = FlatCstParserSupport.matchKwAndDrain(p, state, ttype, literal, materializeActiveSpine(b), b);
			if (lastReal >= 0) {
				b.lastConsumedTokIdx = lastReal;
			}
		}
		finally {
			FlatCstParserSupport.invalidateCursor(b.sessionState);
		}
	}

	private static void consumeMatchedNonEof(@NotNull FlatCstBuilder b, @NotNull Parser p) {
		FlatCstParserSupport.reportMatchIfNeeded(p);
		int tokIdx = b.fastCommon != null
			? FlatCstParserSupport.consumePacked(b.fastCommon)
			: FlatCstParserSupport.consumeGeneric(requireTokens(b));
		if (tokIdx >= 0) {
			b.lastConsumedTokIdx = tokIdx;
			int kind = FlatCstParserSupport.isInErrorRecoveryMode(p) ? FlatCst.KIND_ERROR : FlatCst.KIND_TERMINAL;
			appendLeaf(b, kind, tokIdx);
		}
	}

	/**
	 * Consolidated cold sync, choice-miss, deferred-flush, and recovery handler
	 * intentionally kept strictly above {@code 325 B} so C2 never bloats
	 * {@link FlatCstBuilder#syncLa} or {@link FlatCstBuilder#syncPredict} past
	 * OpenJDK 8 {@code InlineSmallCode}.
	 */
	static int syncOrRecoverSlow(@NotNull FlatCstBuilder b,
								 int op,
								 int state,
								 @Nullable RecognitionException re)
		throws RecognitionException
	{
		if (op == FLUSH_DEFERRED) {
			// Reads FlatCstBuilder's inline stride-8 frameStack/kindAndPayload directly (unlike
			// GreenCstDriverSupport.DeferredSyncTracker's parallel stacks) and finishes at
			// FlatCstParserSupport.installDeferredNextTokens.
			int latState = b.deferredSyncState;
			if (latState >= 0) {
				b.deferredSyncState = -1;
				int d = b.deferredSyncDepth;
				int live = b.deferredLivePrefix;
				b.deferredLivePrefix = 0;
				Parser p = b.parser;
				if (p != null) {
					ParserRuleContext cur = d <= 0 ? ParserRuleContext.EMPTY : null;
					int[] fs = b.frameStack;
					int[] kp = b.kindAndPayload;
					int[] df = b.deferredFrames;
					for (int i = 0; i < d; i++) {
						int ruleIdx;
						int invState;
						if (i < live) {
							int base = i << FlatCstBuilder.FRAME_SHIFT;
							ruleIdx = (kp[fs[base + FlatCstBuilder.OFF_NODE]] & FlatCst.PAYLOAD_MASK) >>> FlatCst.RULE_INDEX_SHIFT;
							invState = fs[base + FlatCstBuilder.OFF_INV_STATE];
						}
						else {
							int off = i << 1;
							ruleIdx = df[off];
							invState = df[off + 1];
						}
						cur = FlatCstParserSupport.createSpineContext(ruleIdx, cur, invState);
					}
					FlatCstParserSupport.installDeferredNextTokens(p, latState, cur);
				}
			}
			return 0;
		}
		Parser p = requireParser(b);
		if (op == RECOVER_EXCEPTION) {
			FlatCstParserSupport.invalidateCursor(b.sessionState);
			flushDeferredSync(b);
			try {
				int lastReal = FlatCstParserSupport.recoverExceptionAndDrain(
					p, Objects.requireNonNull(re, "re"), materializeActiveSpine(b), b);
				if (lastReal >= 0) {
					b.lastConsumedTokIdx = lastReal;
				}
			}
			finally {
				FlatCstParserSupport.invalidateCursor(b.sessionState);
			}
			return 0;
		}
		if (op == SYNC_CHOICE_MISS) {
			FlatCstParserSupport.invalidateCursor(b.sessionState);
			flushDeferredSync(b);
			try {
				boolean recovered = FlatCstParserSupport.syncChoiceMissAndDrain(p, materializeActiveSpine(b), b);
				int lastReal = FlatCstParserSupport.lastConsumedTokenIndex(p);
				if (lastReal >= 0) {
					b.lastConsumedTokIdx = lastReal;
				}
				return recovered ? 1 : 0;
			}
			finally {
				FlatCstParserSupport.invalidateCursor(b.sessionState);
			}
		}
		p.setState(state);
		int la = b.la1();
		int probe = FlatCstParserSupport.fastSyncProbe(p, state, la);
		if (probe > 0) {
			if (probe == 1) {
				b.deferredSyncState = -1;
				b.deferredLivePrefix = 0;
			}
			return la;
		}
		if (probe == 0) {
			if (b.deferredSyncState < 0) {
				b.deferredSyncState = state;
				b.deferredSyncDepth = b.depth;
				b.deferredLivePrefix = b.depth;
			}
			return la;
		}
		flushDeferredSync(b);
		if (!FlatCstParserSupport.tryFastSyncNoOp(p, state)) {
			FlatCstParserSupport.invalidateCursor(b.sessionState);
			try {
				int lastReal = FlatCstParserSupport.syncAndDrain(p, materializeActiveSpine(b), b);
				if (lastReal >= 0) {
					b.lastConsumedTokIdx = lastReal;
				}
			}
			finally {
				FlatCstParserSupport.invalidateCursor(b.sessionState);
			}
			return b.la1();
		}
		return la;
	}

	static int predictSlow(@NotNull FlatCstBuilder b, int decision) {
		Parser p = requireParser(b);
		FlatCstParserSupport.invalidateCursor(b.sessionState);
		try {
			if (FlatCstParserSupport.canReusePredictSpine(p)) {
				ParserRuleContext spine = prepareReusablePredictSpine(b);
				try {
					return FlatCstParserSupport.adaptivePredictWithSpine(p, decision, spine);
				}
				catch (RuntimeException ex) {
					b.predictSpine = null;
					throw ex;
				}
			}
			return FlatCstParserSupport.adaptivePredictWithSpine(p, decision, materializeActiveSpine(b));
		}
		finally {
			FlatCstParserSupport.invalidateCursor(b.sessionState);
		}
	}

	@NotNull
	private static ParserRuleContext prepareReusablePredictSpine(@NotNull FlatCstBuilder b) {
		int d = b.depth;
		if (d <= 0) {
			return ParserRuleContext.EMPTY;
		}
		ParserRuleContext[] pool = b.predictSpine;
		if (pool == null) {
			pool = new ParserRuleContext[Math.max(32, d)];
			b.predictSpine = pool;
		}
		else if (d > pool.length) {
			pool = Arrays.copyOf(pool, doubledCapacity(pool.length, d));
			b.predictSpine = pool;
		}
		int[] fs = b.frameStack;
		int[] kp = b.kindAndPayload;
		ParserRuleContext cur = null;
		for (int i = 0; i < d; i++) {
			int base = i << FlatCstBuilder.FRAME_SHIFT;
			int ruleIdx = (kp[fs[base + FlatCstBuilder.OFF_NODE]] & FlatCst.PAYLOAD_MASK) >>> FlatCst.RULE_INDEX_SHIFT;
			int invState = fs[base + FlatCstBuilder.OFF_INV_STATE];
			ParserRuleContext slot = pool[i];
			if (slot == null) {
				slot = FlatCstParserSupport.createSpineContext(ruleIdx, cur, invState);
				pool[i] = slot;
			}
			else {
				FlatCstParserSupport.resetSpineContext(slot, ruleIdx, cur, invState);
			}
			cur = slot;
		}
		return cur;
	}

	@NotNull
	static ParserRuleContext materializeActiveSpine(@NotNull FlatCstBuilder b) {
		int d = b.depth;
		if (d <= 0) {
			return ParserRuleContext.EMPTY;
		}
		int[] fs = b.frameStack;
		int[] kp = b.kindAndPayload;
		boolean attachOpeners = org.antlr.v4.runtime.RuntimeTreeSupport.isResilientErrorHandler(b.parser) && b.tokens != null;
		ParserRuleContext cur = null;
		for (int i = 0; i < d; i++) {
			int base = i << FlatCstBuilder.FRAME_SHIFT;
			int frameNode = fs[base + FlatCstBuilder.OFF_NODE];
			int ruleIdx = (kp[frameNode] & FlatCst.PAYLOAD_MASK) >>> FlatCst.RULE_INDEX_SHIFT;
			cur = FlatCstParserSupport.createSpineContext(ruleIdx, cur, fs[base + FlatCstBuilder.OFF_INV_STATE]);
			if (attachOpeners) {
				org.antlr.v4.runtime.RuntimeTreeSupport.attachDelimiterOpenersToSpine(
					b.parser, cur, b.tokens, kp, b.firstChild[frameNode], b.nextSibling);
			}
		}
		return cur;
	}

	@NotNull
	static FlatCst buildImmutable(@NotNull FlatCstBuilder b) {
		if (b.depth != 0) {
			throw new IllegalStateException("Cannot finish FlatCst with " + b.depth + " open rule frames");
		}
		int n = b.nodeCount;
		int[] kp = Arrays.copyOf(b.kindAndPayload, n);
		int[] par = Arrays.copyOf(b.parentIdx, n);
		int[] fc = Arrays.copyOf(b.firstChild, n);
		int[] ns = Arrays.copyOf(b.nextSibling, n);
		Token[] syn = b.syntheticCount > 0 ? Arrays.copyOf(b.syntheticTokens, b.syntheticCount) : null;
		int[] spNodes = null;
		int[] spStarts = null;
		int[] spStops = null;
		int spCount = b.sparseSpanCount;
		if (spCount > 0) {
			spNodes = Arrays.copyOf(b.sparseRuleNodes, spCount);
			spStarts = Arrays.copyOf(b.sparseStartTok, spCount);
			spStops = Arrays.copyOf(b.sparseStopTok, spCount);
			if (spCount > 1) {
				sortSparseSpans(spNodes, spStarts, spStops, spCount);
			}
		}
		return new FlatCst(kp, par, fc, ns, b.rootIndex, b.tokens, b.ruleNames, syn, spNodes, spStarts, spStops);
	}

	@NotNull
	static Parser requireParser(@NotNull FlatCstBuilder b) {
		if (b.parser == null) {
			throw new IllegalStateException("FlatCstBuilder is not bound to a Parser");
		}
		return b.parser;
	}

	@NotNull
	static TokenStream requireTokens(@NotNull FlatCstBuilder b) {
		if (b.tokens == null) {
			throw new IllegalStateException("FlatCstBuilder has no TokenStream");
		}
		return b.tokens;
	}

	static int currentStopTokenIndex(@NotNull FlatCstBuilder b) {
		if (b.tokens == null) {
			return FlatCst.NONE;
		}
		if (b.parser != null && FlatCstParserSupport.isMatchedEOF(b.parser)) {
			return FlatCstParserSupport.currentTokenIndex(b.tokens, b.fastCommon);
		}
		if (b.lastConsumedTokIdx >= 0) {
			return b.lastConsumedTokIdx;
		}
		return FlatCstParserSupport.ltMinus1Index(b.tokens, b.fastCommon);
	}

	private static int allocNode(@NotNull FlatCstBuilder b) {
		int n = b.nodeCount;
		if (n == b.kindAndPayload.length) {
			growNodes(b);
		}
		b.firstChild[n] = FlatCst.NONE;
		b.nextSibling[n] = FlatCst.NONE;
		b.nodeCount = n + 1;
		return n;
	}

	private static void attachNode(@NotNull FlatCstBuilder b, int node, int leafTokIdx) {
		int d = b.depth;
		if (d == 0) {
			b.parentIdx[node] = FlatCst.NONE;
			b.rootIndex = node;
			return;
		}
		int pBase = (d - 1) << FlatCstBuilder.FRAME_SHIFT;
		int[] fs = b.frameStack;
		int parent = fs[pBase + FlatCstBuilder.OFF_NODE];
		b.parentIdx[node] = parent;
		int prev = fs[pBase + FlatCstBuilder.OFF_LAST_CHILD];
		if (prev == FlatCst.NONE) {
			b.firstChild[parent] = node;
			fs[pBase + FlatCstBuilder.OFF_FIRST_LEAF] = leafTokIdx;
		}
		else {
			b.nextSibling[prev] = node;
		}
		fs[pBase + FlatCstBuilder.OFF_LAST_CHILD] = node;
		fs[pBase + FlatCstBuilder.OFF_LAST_LEAF] = leafTokIdx;
	}

	static void growNodes(@NotNull FlatCstBuilder b) {
		int oldCap = b.kindAndPayload.length;
		int newCap = oldCap < GROWTH_1_5X_NODE_THRESHOLD ? (oldCap << 1) : (oldCap + (oldCap >>> 1));
		if (newCap <= oldCap) {
			throw new OutOfMemoryError("FlatCstBuilder exceeded maximum node capacity");
		}
		int[] kp = Arrays.copyOf(b.kindAndPayload, newCap);
		int[] par = Arrays.copyOf(b.parentIdx, newCap);
		int[] fc = Arrays.copyOf(b.firstChild, newCap);
		int[] ns = Arrays.copyOf(b.nextSibling, newCap);
		b.kindAndPayload = kp;
		b.parentIdx = par;
		b.firstChild = fc;
		b.nextSibling = ns;
	}

	static int doubledCapacity(int oldCap) {
		int newCap = oldCap << 1;
		if (newCap <= oldCap) {
			throw new OutOfMemoryError("FlatCstBuilder exceeded maximum array capacity");
		}
		return newCap;
	}

	static int doubledCapacity(int oldCap, int minCap) {
		int newCap = oldCap << 1;
		if (newCap < minCap) {
			newCap = minCap;
		}
		if (minCap < 0 || newCap <= oldCap) {
			throw new OutOfMemoryError("FlatCstBuilder exceeded maximum array capacity");
		}
		return newCap;
	}

	@NotNull
	static int[] growStack(@NotNull FlatCstBuilder b) {
		int newCap = doubledCapacity(b.frameStack.length);
		int[] grown = Arrays.copyOf(b.frameStack, newCap);
		b.frameStack = grown;
		return grown;
	}

	static void recordSparseSpan(@NotNull FlatCstBuilder b, int nodeIdx, int startTok, int stopTok) {
		int n = b.sparseSpanCount;
		int[] nodes = b.sparseRuleNodes;
		if (nodes == null) {
			b.sparseRuleNodes = new int[8];
			b.sparseStartTok = new int[8];
			b.sparseStopTok = new int[8];
		}
		else if (n == nodes.length) {
			int cap = doubledCapacity(n);
			b.sparseRuleNodes = Arrays.copyOf(nodes, cap);
			b.sparseStartTok = Arrays.copyOf(b.sparseStartTok, cap);
			b.sparseStopTok = Arrays.copyOf(b.sparseStopTok, cap);
		}
		b.sparseRuleNodes[n] = nodeIdx;
		b.sparseStartTok[n] = startTok;
		b.sparseStopTok[n] = stopTok;
		b.sparseSpanCount = n + 1;
	}

	private static int appendSyntheticToken(@NotNull FlatCstBuilder b, @NotNull Token token) {
		int idx = b.syntheticCount;
		Token[] arr = b.syntheticTokens;
		if (arr == null) {
			arr = new Token[4];
			b.syntheticTokens = arr;
		}
		else if (idx == arr.length) {
			arr = Arrays.copyOf(arr, doubledCapacity(idx));
			b.syntheticTokens = arr;
		}
		arr[idx] = token;
		b.syntheticCount = idx + 1;
		return idx;
	}

	static void sortSparseSpans(int[] nodes, int[] starts, int[] stops, int count) {
		for (int i = (count >>> 1) - 1; i >= 0; i--) {
			siftDown(nodes, starts, stops, count, i);
		}
		for (int end = count - 1; end > 0; end--) {
			int tmpN = nodes[0];
			int tmpS = starts[0];
			int tmpE = stops[0];
			nodes[0] = nodes[end];
			starts[0] = starts[end];
			stops[0] = stops[end];
			nodes[end] = tmpN;
			starts[end] = tmpS;
			stops[end] = tmpE;
			siftDown(nodes, starts, stops, end, 0);
		}
	}

	private static void siftDown(int[] nodes, int[] starts, int[] stops, int size, int root) {
		int movedN = nodes[root];
		int movedS = starts[root];
		int movedE = stops[root];
		int half = size >>> 1;
		int idx = root;
		while (idx < half) {
			int child = (idx << 1) + 1;
			int right = child + 1;
			if (right < size && nodes[right] > nodes[child]) {
				child = right;
			}
			if (movedN >= nodes[child]) {
				break;
			}
			nodes[idx] = nodes[child];
			starts[idx] = starts[child];
			stops[idx] = stops[child];
			idx = child;
		}
		nodes[idx] = movedN;
		starts[idx] = movedS;
		stops[idx] = movedE;
	}
}
