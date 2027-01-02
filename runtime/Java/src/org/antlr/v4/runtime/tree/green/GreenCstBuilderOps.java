/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Package-private engine implementing iterative pre-order slab linearization,
 * eager stub-to-stub {@link GreenSlab#KIND_SLICE_REF} flattening, exact
 * multi-hop logical node counting, and sparse sidecar packing for
 * {@link GreenCstBuilder} ({@code NG10}).
 */
final class GreenCstBuilderOps {
	private GreenCstBuilderOps() {
	}

	/**
	 * Iteratively linearizes the linked build buffer rooted at {@code rootBuildIdx}
	 * into a single immutable 5-column pre-order {@link GreenSlab} using strictly
	 * {@code O(tree_height)} auxiliary stack space and wraps it in a {@link GreenCst}
	 * (running automatic compaction if transitive pinned slab thresholds trigger).
	 */
	@NotNull
	static GreenCst linearizeAndFinish(@NotNull GreenCstBuilder b,
									   int rootBuildIdx,
									   @NotNull CharStream charStream,
									   @Nullable String[] ruleNames)
	{
		if (rootBuildIdx < 0 || b.nodeCount == 0) {
			GreenSlab empty = new GreenSlab(
				new int[0], new int[0], new int[0], new int[0], new int[0],
				null, null, null, null, null, null, null, null, null, null, null, null, null);
			return GreenCst.create(empty, GreenSlab.NONE, charStream, ruleNames, 0L);
		}
		LinearizeState st = new LinearizeState(b);
		st.run(rootBuildIdx);
		GreenSlab slab = st.buildSlab(b);
		return GreenCst.create(slab, 0, charStream, ruleNames, st.liveNodes);
	}

	private static final class LinearizeState {
		private final GreenCstBuilder b;
		int[] outKp;
		int[] outSub;
		int[] outCw;
		int[] outTw;
		int[] outMf;
		int outCount;
		long liveNodes;

		@Nullable GreenSlab lastRefSlab;
		int lastRefSlabId = -1;
		@Nullable List<GreenSlab> refSlabsList;
		@Nullable IdentityHashMap<GreenSlab, Integer> refSlabIds;
		@Nullable int[] refSlabIdxArr;
		@Nullable int[] refTargetIdxArr;
		@Nullable int[] sliceStubNodes;
		@Nullable long[] sliceStubPrefixExtra;
		long cumulativeStubExtra;
		int refCount;

		@Nullable int[] lrNodes;
		@Nullable int[] lrPrecs;
		int lrCount;
		@Nullable int[] ovNodes;
		@Nullable int[] ovDeltas;
		int ovCount;
		@Nullable int[] ctxNodes;
		@Nullable int[] ctxDepths;
		int ctxCount;

		int[] stackNode;
		int[] stackOut;
		int[] stackPhase;

		LinearizeState(@NotNull GreenCstBuilder b) {
			this.b = b;
			int est = b.nodeCount;
			this.outKp = new int[est];
			this.outSub = new int[est];
			this.outCw = new int[est];
			this.outTw = new int[est];
			this.outMf = new int[est];
			int stackCap = b.frameNode.length;
			if (stackCap >= 16
					&& b.frameMaxReadTok.length == stackCap
					&& b.frameStopTok.length == stackCap) {
				this.stackNode = b.frameNode;
				this.stackOut = b.frameMaxReadTok;
				this.stackPhase = b.frameStopTok;
			}
			else {
				this.stackNode = new int[64];
				this.stackOut = new int[64];
				this.stackPhase = new int[64];
			}
			if (b.sliceCount > 0) {
				this.refSlabIdxArr = new int[b.sliceCount];
				this.refTargetIdxArr = new int[b.sliceCount];
				this.sliceStubNodes = new int[b.sliceCount];
				this.sliceStubPrefixExtra = new long[b.sliceCount];
			}
			if (b.leftRecCount > 0) {
				this.lrNodes = new int[b.leftRecCount];
				this.lrPrecs = new int[b.leftRecCount];
			}
		}

		void run(int rootBuildIdx) {
			int[] sNode = this.stackNode;
			int[] sOut = this.stackOut;
			int[] sPhase = this.stackPhase;
			sNode[0] = rootBuildIdx;
			sOut[0] = -1;
			sPhase[0] = 0;
			int sp = 1;

			final int[] bKp = b.kindAndPayload;
			final int[] bFc = b.firstChild;
			final int[] bNs = b.nextSibling;
			final int[] bCw = b.charWidth;
			final int[] bTw = b.tokenWidth;
			final int[] bMf = b.metaFlags;
			final int[] bLk = b.lookaheadDelta;
			final int[] bEp = b.entryPrecedence;
			final int[] bRc = b.reqCtxDepth;

			int[] oKp = this.outKp;
			int[] oSub = this.outSub;
			int[] oCw = this.outCw;
			int[] oTw = this.outTw;
			int[] oMf = this.outMf;
			int outCnt = 0;
			long live = 0L;

			while (sp > 0) {
				int top = sp - 1;
				if (sPhase[top] == 1) {
					int nextChild = sNode[top];
					if (nextChild == GreenSlab.NONE) {
						int oi = sOut[top];
						oSub[oi] = outCnt - oi;
						sp--;
						continue;
					}
					sNode[top] = bNs[nextChild];
					if (sp == sNode.length) {
						int nc = sp << 1;
						sNode = Arrays.copyOf(sNode, nc);
						sOut = Arrays.copyOf(sOut, nc);
						sPhase = Arrays.copyOf(sPhase, nc);
					}
					sNode[sp] = nextChild;
					sOut[sp] = -1;
					sPhase[sp] = 0;
					sp++;
					continue;
				}
				int bi = sNode[top];
				int oi = outCnt++;
				if (oi == oKp.length) {
					growOut();
					oKp = this.outKp;
					oSub = this.outSub;
					oCw = this.outCw;
					oTw = this.outTw;
					oMf = this.outMf;
				}
				int kp = bKp[bi];
				int kind = kp >>> GreenSlab.KIND_SHIFT;
				int mf = bMf[bi];
				oCw[oi] = bCw[bi];
				oTw[oi] = bTw[bi];

				if (kind == GreenSlab.KIND_SLICE_REF) {
					this.liveNodes = live;
					emitSliceRef(oi, kp, mf);
					live = this.liveNodes;
					sp--;
					continue;
				}
				live++;
				oKp[oi] = kp;
				if (kind == GreenSlab.KIND_RULE) {
					int lk = bLk[bi];
					if (lk > GreenSlab.OVERFLOW_LOOKAHEAD_SENTINEL - 1) {
						mf = (mf & ~GreenSlab.META_PAYLOAD_MASK)
							| GreenSlab.FLAG_HAS_OVERFLOW_LOOKAHEAD
							| GreenSlab.OVERFLOW_LOOKAHEAD_SENTINEL;
						recordOverflowLookahead(oi, lk);
					}
					else {
						mf = (mf & ~GreenSlab.META_PAYLOAD_MASK) | (lk & GreenSlab.META_PAYLOAD_MASK);
					}
					if ((mf & GreenSlab.FLAG_IS_LEFT_REC_ROOT) != 0) {
						recordLeftRec(oi, bEp[bi]);
					}
					int reqCtx = bRc[bi];
					if (reqCtx > 0) {
						recordReqCtx(oi, reqCtx);
					}
					oMf[oi] = mf;
					int fc = bFc[bi];
					if (fc == GreenSlab.NONE) {
						oSub[oi] = 1;
						sp--;
					}
					else {
						sOut[top] = oi;
						sNode[top] = fc;
						sPhase[top] = 1;
					}
				}
				else {
					oSub[oi] = 1;
					oMf[oi] = mf;
					sp--;
				}
			}
			this.outCount = outCnt;
			this.liveNodes = live;
		}

		private void growOut() {
			int nc = outKp.length + (outKp.length >>> 1) + 8;
			outKp = Arrays.copyOf(outKp, nc);
			outSub = Arrays.copyOf(outSub, nc);
			outCw = Arrays.copyOf(outCw, nc);
			outTw = Arrays.copyOf(outTw, nc);
			outMf = Arrays.copyOf(outMf, nc);
		}

		private void emitSliceRef(int oi, int kp, int mf) {
			int rawRef = kp & GreenSlab.PAYLOAD_MASK;
			GreenSlab targetSlab = (GreenSlab) b.sliceSlabs[rawRef];
			int targetNode = b.sliceTargetNodes[rawRef];
			// Flatten stub-to-stub chains eagerly so derefSlab never lands on KIND_SLICE_REF.
			if (targetSlab.getKind(targetNode) == GreenSlab.KIND_SLICE_REF) {
				GreenSlab realSlab = targetSlab.derefSlab(targetNode);
				targetNode = targetSlab.derefTargetNode(targetNode);
				targetSlab = realSlab;
			}
			int sid = internRefSlab(targetSlab);
			ensureRefCapacity();
			int newRefId = refCount++;
			long logicalSubtree = targetSlab.getLogicalSubtreeCount(targetNode);
			cumulativeStubExtra += Math.max(0L, logicalSubtree - 1L);
			refSlabIdxArr[newRefId] = sid;
			refTargetIdxArr[newRefId] = targetNode;
			sliceStubNodes[newRefId] = oi;
			sliceStubPrefixExtra[newRefId] = cumulativeStubExtra;
			outKp[oi] = GreenSlab.packSliceRef(newRefId);
			outSub[oi] = 1;
			outMf[oi] = mf;
			liveNodes += logicalSubtree;
		}

		private int internRefSlab(@NotNull GreenSlab targetSlab) {
			if (targetSlab == lastRefSlab) {
				return lastRefSlabId;
			}
			int sid;
			if (refSlabsList == null) {
				refSlabsList = new ArrayList<GreenSlab>(4);
				refSlabsList.add(targetSlab);
				sid = 0;
			}
			else {
				if (refSlabIds == null) {
					refSlabIds = new IdentityHashMap<GreenSlab, Integer>(8);
					for (int k = 0; k < refSlabsList.size(); k++) {
						refSlabIds.put(refSlabsList.get(k), Integer.valueOf(k));
					}
				}
				Integer boxed = refSlabIds.get(targetSlab);
				if (boxed == null) {
					sid = refSlabsList.size();
					refSlabsList.add(targetSlab);
					refSlabIds.put(targetSlab, Integer.valueOf(sid));
				}
				else {
					sid = boxed.intValue();
				}
			}
			lastRefSlab = targetSlab;
			lastRefSlabId = sid;
			return sid;
		}

		private void ensureRefCapacity() {
			if (refSlabIdxArr == null) {
				refSlabIdxArr = new int[16];
				refTargetIdxArr = new int[16];
				sliceStubNodes = new int[16];
				sliceStubPrefixExtra = new long[16];
			}
			else if (refCount == refSlabIdxArr.length) {
				int nc = refCount << 1;
				refSlabIdxArr = Arrays.copyOf(refSlabIdxArr, nc);
				refTargetIdxArr = Arrays.copyOf(refTargetIdxArr, nc);
				sliceStubNodes = Arrays.copyOf(sliceStubNodes, nc);
				sliceStubPrefixExtra = Arrays.copyOf(sliceStubPrefixExtra, nc);
			}
		}

		private void recordOverflowLookahead(int oi, int lk) {
			if (ovNodes == null) {
				ovNodes = new int[8];
				ovDeltas = new int[8];
			}
			else if (ovCount == ovNodes.length) {
				ovNodes = Arrays.copyOf(ovNodes, ovCount << 1);
				ovDeltas = Arrays.copyOf(ovDeltas, ovCount << 1);
			}
			ovNodes[ovCount] = oi;
			ovDeltas[ovCount++] = lk;
		}

		private void recordLeftRec(int oi, int prec) {
			int idx = lrCount;
			if (lrNodes == null || idx == lrNodes.length) {
				growLeftRec(idx);
			}
			lrNodes[idx] = oi;
			lrPrecs[idx] = prec;
			lrCount = idx + 1;
		}

		private void growLeftRec(int idx) {
			if (lrNodes == null) {
				lrNodes = new int[8];
				lrPrecs = new int[8];
			}
			else {
				lrNodes = Arrays.copyOf(lrNodes, idx << 1);
				lrPrecs = Arrays.copyOf(lrPrecs, idx << 1);
			}
		}

		private void recordReqCtx(int oi, int depth) {
			if (ctxNodes == null) {
				ctxNodes = new int[8];
				ctxDepths = new int[8];
			}
			else if (ctxCount == ctxNodes.length) {
				ctxNodes = Arrays.copyOf(ctxNodes, ctxCount << 1);
				ctxDepths = Arrays.copyOf(ctxDepths, ctxCount << 1);
			}
			ctxNodes[ctxCount] = oi;
			ctxDepths[ctxCount++] = depth;
		}

		@NotNull
		GreenSlab buildSlab(@NotNull GreenCstBuilder builder) {
			return new GreenSlab(
				outCount == outKp.length ? outKp : Arrays.copyOf(outKp, outCount),
				outCount == outSub.length ? outSub : Arrays.copyOf(outSub, outCount),
				outCount == outCw.length ? outCw : Arrays.copyOf(outCw, outCount),
				outCount == outTw.length ? outTw : Arrays.copyOf(outTw, outCount),
				outCount == outMf.length ? outMf : Arrays.copyOf(outMf, outCount),
				builder.syntheticCount > 0 ? Arrays.copyOf(builder.syntheticTokens, builder.syntheticCount) : null,
				refSlabsList != null ? refSlabsList.toArray(new GreenSlab[refSlabsList.size()]) : null,
				refCount > 0 ? (refCount == refSlabIdxArr.length ? refSlabIdxArr : Arrays.copyOf(refSlabIdxArr, refCount)) : null,
				refCount > 0 ? (refCount == refTargetIdxArr.length ? refTargetIdxArr : Arrays.copyOf(refTargetIdxArr, refCount)) : null,
				refCount > 0 ? (refCount == sliceStubNodes.length ? sliceStubNodes : Arrays.copyOf(sliceStubNodes, refCount)) : null,
				refCount > 0 ? (refCount == sliceStubPrefixExtra.length ? sliceStubPrefixExtra : Arrays.copyOf(sliceStubPrefixExtra, refCount)) : null,
				builder.triviaCount > 0 ? Arrays.copyOf(builder.triviaRecords, builder.triviaCount) : null,
				lrCount > 0 ? (lrCount == lrNodes.length ? lrNodes : Arrays.copyOf(lrNodes, lrCount)) : null,
				lrCount > 0 ? (lrCount == lrPrecs.length ? lrPrecs : Arrays.copyOf(lrPrecs, lrCount)) : null,
				ovCount > 0 ? Arrays.copyOf(ovNodes, ovCount) : null,
				ovCount > 0 ? Arrays.copyOf(ovDeltas, ovCount) : null,
				ctxCount > 0 ? Arrays.copyOf(ctxNodes, ctxCount) : null,
				ctxCount > 0 ? Arrays.copyOf(ctxDepths, ctxCount) : null);
		}
	}
}
