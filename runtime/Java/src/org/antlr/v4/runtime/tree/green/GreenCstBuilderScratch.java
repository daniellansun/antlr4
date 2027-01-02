/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.SoftReference;
import java.util.Arrays;

/**
 * Package-private Loom-safe {@link SoftReference} scratch pool and cold
 * array-growth helpers for {@link GreenCstBuilder} ({@code NG10}).
 */
final class GreenCstBuilderScratch {
	private static final int MAX_POOLED_NODE_CAP = 32_768;
	private static final int MAX_POOLED_SLICE_CAP = 32_768;
	private static final int MAX_POOLED_TRIVIA_CAP = 65_536;
	private static final int MAX_POOLED_STACK_CAP = 256;
	private static final int BUNDLE_LEN = 17;

	/**
	 * ClassLoader-safe bootstrap-type scratch pool storing a single
	 * {@code SoftReference<Object[]>} per platform thread:
	 * {@code [0..9]} node int arrays, {@code [10..12]} frame stacks,
	 * {@code [13]} cleared {@code Object[]} sliceSlabs, {@code [14]} sliceTargetNodes,
	 * {@code [15]} triviaRecords, {@code [16]} framePrevLastChild.
	 */
	private static final ThreadLocal<Object[]> SCRATCH_POOL = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	private GreenCstBuilderScratch() {
	}

	static void initBuilder(@NotNull GreenCstBuilder b, int initialNodeCap) {
		int cap = Math.max(GreenCstBuilder.INITIAL_NODE_CAP, initialNodeCap);
		Object[] pooled = cap <= MAX_POOLED_NODE_CAP ? borrowScratch(b) : null;
		b.poolBundle = pooled;
		if (pooled != null && ((int[]) pooled[0]).length >= cap) {
			b.kindAndPayload = (int[]) pooled[0];
			b.firstChild = (int[]) pooled[1];
			b.nextSibling = (int[]) pooled[2];
			b.lastChild = (int[]) pooled[3];
			b.charWidth = (int[]) pooled[4];
			b.tokenWidth = (int[]) pooled[5];
			b.metaFlags = (int[]) pooled[6];
			b.lookaheadDelta = (int[]) pooled[7];
			b.entryPrecedence = (int[]) pooled[8];
			b.reqCtxDepth = (int[]) pooled[9];
			initPooledStacksAndSidecars(b, pooled);
		}
		else {
			b.kindAndPayload = new int[cap];
			b.firstChild = new int[cap];
			b.nextSibling = new int[cap];
			b.lastChild = new int[cap];
			b.charWidth = new int[cap];
			b.tokenWidth = new int[cap];
			b.metaFlags = new int[cap];
			b.lookaheadDelta = new int[cap];
			b.entryPrecedence = new int[cap];
			b.reqCtxDepth = new int[cap];
			if (pooled != null) {
				initPooledStacksAndSidecars(b, pooled);
			}
			else {
				b.frameNode = new int[GreenCstBuilder.INITIAL_STACK_CAP];
				b.frameMaxReadTok = new int[GreenCstBuilder.INITIAL_STACK_CAP];
				b.frameStopTok = new int[GreenCstBuilder.INITIAL_STACK_CAP];
				b.framePrevLastChild = new int[GreenCstBuilder.INITIAL_STACK_CAP];
			}
		}
	}

	private static void initPooledStacksAndSidecars(@NotNull GreenCstBuilder b, @NotNull Object[] pooled) {
		int[] fn = (int[]) pooled[10];
		int[] fm = (int[]) pooled[11];
		int[] fs = (int[]) pooled[12];
		int[] fp = pooled.length > 16 ? (int[]) pooled[16] : null;
		if (fn != null && fm != null && fs != null && fp != null
			&& fn.length == fm.length && fn.length == fs.length && fn.length == fp.length) {
			b.frameNode = fn;
			b.frameMaxReadTok = fm;
			b.frameStopTok = fs;
			b.framePrevLastChild = fp;
		}
		else {
			b.frameNode = new int[GreenCstBuilder.INITIAL_STACK_CAP];
			b.frameMaxReadTok = new int[GreenCstBuilder.INITIAL_STACK_CAP];
			b.frameStopTok = new int[GreenCstBuilder.INITIAL_STACK_CAP];
			b.framePrevLastChild = new int[GreenCstBuilder.INITIAL_STACK_CAP];
		}
		b.sliceSlabs = (Object[]) pooled[13];
		b.sliceTargetNodes = (int[]) pooled[14];
		b.triviaRecords = (long[]) pooled[15];
	}

	static void growNodes(@NotNull GreenCstBuilder b, int currentLen) {
		int nc = safeGrowCap(currentLen, 8);
		int[] nKp = Arrays.copyOf(b.kindAndPayload, nc);
		int[] nFc = Arrays.copyOf(b.firstChild, nc);
		int[] nNs = Arrays.copyOf(b.nextSibling, nc);
		int[] nLc = Arrays.copyOf(b.lastChild, nc);
		int[] nCw = Arrays.copyOf(b.charWidth, nc);
		int[] nTw = Arrays.copyOf(b.tokenWidth, nc);
		int[] nMf = Arrays.copyOf(b.metaFlags, nc);
		int[] nLd = Arrays.copyOf(b.lookaheadDelta, nc);
		int[] nEp = Arrays.copyOf(b.entryPrecedence, nc);
		int[] nRc = Arrays.copyOf(b.reqCtxDepth, nc);
		b.kindAndPayload = nKp;
		b.firstChild = nFc;
		b.nextSibling = nNs;
		b.lastChild = nLc;
		b.charWidth = nCw;
		b.tokenWidth = nTw;
		b.metaFlags = nMf;
		b.lookaheadDelta = nLd;
		b.entryPrecedence = nEp;
		b.reqCtxDepth = nRc;
	}

	static void growFrames(@NotNull GreenCstBuilder b) {
		int nc = safeGrowCap(b.frameNode.length, 1);
		int[] nFn = Arrays.copyOf(b.frameNode, nc);
		int[] nFm = Arrays.copyOf(b.frameMaxReadTok, nc);
		int[] nFs = Arrays.copyOf(b.frameStopTok, nc);
		int[] nFp = Arrays.copyOf(b.framePrevLastChild, nc);
		b.frameNode = nFn;
		b.frameMaxReadTok = nFm;
		b.frameStopTok = nFs;
		b.framePrevLastChild = nFp;
	}

	static void ensureTriviaCap(@NotNull GreenCstBuilder b, int needed) {
		if (b.triviaRecords == null) {
			b.triviaRecords = new long[Math.max(32, needed)];
		}
		else if (needed > b.triviaRecords.length) {
			b.triviaRecords = Arrays.copyOf(b.triviaRecords, Math.max(safeGrowCap(b.triviaRecords.length, 1), needed));
		}
	}

	static void ensureSliceCap(@NotNull GreenCstBuilder b) {
		if (b.sliceSlabs == null || b.sliceTargetNodes == null) {
			b.sliceSlabs = new Object[16];
			b.sliceTargetNodes = new int[16];
		}
		else if (b.sliceCount == b.sliceSlabs.length) {
			int nc = safeGrowCap(b.sliceCount, 1);
			Object[] oldSlabs = b.sliceSlabs;
			Object[] nextSlabs = Arrays.copyOf(oldSlabs, nc);
			int[] nextTargets = Arrays.copyOf(b.sliceTargetNodes, nc);
			Arrays.fill(oldSlabs, 0, b.sliceCount, null);
			b.sliceSlabs = nextSlabs;
			b.sliceTargetNodes = nextTargets;
		}
	}

	static void ensureSyntheticCap(@NotNull GreenCstBuilder b) {
		if (b.syntheticTokens == null) {
			b.syntheticTokens = new Token[8];
		}
		else if (b.syntheticCount == b.syntheticTokens.length) {
			b.syntheticTokens = Arrays.copyOf(b.syntheticTokens, safeGrowCap(b.syntheticCount, 1));
		}
	}

	static int safeGrowCap(int cur, int minPad) {
		long grown = (long) cur + (cur >>> 1) + minPad;
		if (grown > Integer.MAX_VALUE - 8) {
			if (cur >= Integer.MAX_VALUE - 8) {
				throw new OutOfMemoryError("GreenCstBuilder capacity overflow");
			}
			return Integer.MAX_VALUE - 8;
		}
		return (int) grown;
	}

	static int safeAdd(int a, int b) {
		long sum = (long) a + (long) b;
		if (sum > Integer.MAX_VALUE) {
			throw new ArithmeticException("GreenSlab width overflow: " + sum);
		}
		return (int) sum;
	}

	@Nullable
	@SuppressWarnings("unchecked")
	private static Object[] borrowScratch(@NotNull GreenCstBuilder b) {
		if (RuntimeTreeSupport.isCurrentThreadVirtual()) {
			return null;
		}
		Object[] holder = SCRATCH_POOL.get();
		Object ref = holder[0];
		if (ref instanceof SoftReference) {
			SoftReference<Object[]> softRef = (SoftReference<Object[]>) ref;
			Object[] arrays = softRef.get();
			if (arrays != null && arrays.length >= BUNDLE_LEN) {
				holder[0] = null;
				b.poolRef = softRef;
				return arrays;
			}
		}
		return null;
	}

	private static void storePoolRef(@NotNull Object[] arrays, @Nullable SoftReference<Object[]> prevRef) {
		SoftReference<Object[]> ref = (prevRef != null && prevRef.get() == arrays)
			? prevRef
			: new SoftReference<Object[]>(arrays);
		SCRATCH_POOL.get()[0] = ref;
	}

	static void releaseScratch(@NotNull GreenCstBuilder b) {
		Object[] slices = b.sliceSlabs;
		if (slices != null && b.sliceCount > 0) {
			int clearEnd = Math.min(b.sliceCount, slices.length);
			Arrays.fill(slices, 0, clearEnd, null);
		}
		Object[] prevBundle = b.poolBundle;
		SoftReference<Object[]> prevRef = b.poolRef;
		b.poolBundle = null;
		b.poolRef = null;
		if (prevBundle != null && prevBundle.length > 13
			&& prevBundle[13] instanceof Object[] && prevBundle[13] != slices) {
			Arrays.fill((Object[]) prevBundle[13], null);
		}
		if (RuntimeTreeSupport.isCurrentThreadVirtual()) {
			return;
		}
		if (!hasUniformNodeArrays(b) || b.kindAndPayload.length > MAX_POOLED_NODE_CAP) {
			if (prevBundle != null && prevBundle.length >= BUNDLE_LEN) {
				storePoolRef(prevBundle, prevRef);
			}
			return;
		}
		Object[] pooledSlices = (slices != null && slices.length <= MAX_POOLED_SLICE_CAP)
			? slices : (prevBundle != null ? (Object[]) prevBundle[13] : null);
		int[] pooledSliceTargets = (slices != null && slices.length <= MAX_POOLED_SLICE_CAP
			&& b.sliceTargetNodes != null && b.sliceTargetNodes.length == slices.length)
			? b.sliceTargetNodes : (prevBundle != null ? (int[]) prevBundle[14] : null);
		if (pooledSlices == null || pooledSliceTargets == null || pooledSlices.length != pooledSliceTargets.length) {
			pooledSlices = null;
			pooledSliceTargets = null;
		}
		long[] pooledTrivia = (b.triviaRecords != null && b.triviaRecords.length <= MAX_POOLED_TRIVIA_CAP)
			? b.triviaRecords : (prevBundle != null ? (long[]) prevBundle[15] : null);
		boolean uniformFrames = hasUniformFrameArrays(b) && b.frameNode.length <= MAX_POOLED_STACK_CAP;
		Object[] arrays = (prevBundle != null && prevBundle.length >= BUNDLE_LEN) ? prevBundle : new Object[BUNDLE_LEN];
		arrays[0] = b.kindAndPayload;
		arrays[1] = b.firstChild;
		arrays[2] = b.nextSibling;
		arrays[3] = b.lastChild;
		arrays[4] = b.charWidth;
		arrays[5] = b.tokenWidth;
		arrays[6] = b.metaFlags;
		arrays[7] = b.lookaheadDelta;
		arrays[8] = b.entryPrecedence;
		arrays[9] = b.reqCtxDepth;
		arrays[10] = uniformFrames ? b.frameNode : null;
		arrays[11] = uniformFrames ? b.frameMaxReadTok : null;
		arrays[12] = uniformFrames ? b.frameStopTok : null;
		arrays[13] = pooledSlices;
		arrays[14] = pooledSliceTargets;
		arrays[15] = pooledTrivia;
		arrays[16] = uniformFrames ? b.framePrevLastChild : null;
		storePoolRef(arrays, prevRef);
	}

	private static boolean hasUniformNodeArrays(@NotNull GreenCstBuilder b) {
		int len = b.kindAndPayload.length;
		return b.firstChild.length == len
			&& b.nextSibling.length == len
			&& b.lastChild.length == len
			&& b.charWidth.length == len
			&& b.tokenWidth.length == len
			&& b.metaFlags.length == len
			&& b.lookaheadDelta.length == len
			&& b.entryPrecedence.length == len
			&& b.reqCtxDepth.length == len;
	}

	private static boolean hasUniformFrameArrays(@NotNull GreenCstBuilder b) {
		int len = b.frameNode.length;
		return b.frameMaxReadTok.length == len
			&& b.frameStopTok.length == len
			&& b.framePrevLastChild.length == len;
	}
}
