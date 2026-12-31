/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Immutable document-level Green CST root pairing a {@link GreenSlab} DAG with
 * the current document's {@link CharStream} ({@code NG10}).
 *
 * <p>{@code CharStream} ownership lives strictly on {@code GreenCst} (never on
 * {@link GreenSlab}) so historical reused slabs never pin previous document
 * text buffers. Automatically runs an iterative anti-pinning compaction pass
 * whenever transitive {@code totalPinnedSlabNodes > 2L * liveNodeCount} or
 * transitive referenced slabs exceed
 * {@value #MAX_REFERENCED_SLABS_BEFORE_COMPACT}.</p>
 *
 * @since 4.13.2.25
 */
public final class GreenCst {
	/** Maximum referenced historical slabs before automatic iterative compaction triggers. */
	public static final int MAX_REFERENCED_SLABS_BEFORE_COMPACT = 64;

	@NotNull private final GreenSlab rootSlab;
	private final int rootIndex;
	@NotNull private final CharStream charStream;
	@Nullable private final String[] ruleNames;
	private final long liveNodeCount;
	private final long totalPinnedSlabNodes;
	@Nullable private volatile Object cachedLineIndex;

	private GreenCst(@NotNull GreenSlab rootSlab,
					 int rootIndex,
					 @NotNull CharStream charStream,
					 @Nullable String[] ruleNames,
					 long liveNodeCount,
					 long totalPinnedSlabNodes)
	{
		this.rootSlab = rootSlab;
		this.rootIndex = rootIndex;
		this.charStream = charStream;
		this.ruleNames = ruleNames;
		this.liveNodeCount = liveNodeCount;
		this.totalPinnedSlabNodes = totalPinnedSlabNodes;
	}

	/**
	 * Creates a {@link GreenCst} and automatically compacts its slab DAG if
	 * transitive pinned historical slab volume exceeds {@code 2 * liveNodeCount}
	 * or {@value #MAX_REFERENCED_SLABS_BEFORE_COMPACT} transitively referenced
	 * slabs.
	 *
	 * @param rootSlab root green slab
	 * @param rootIndex root node index inside {@code rootSlab} (or {@link GreenSlab#NONE})
	 * @param charStream current document char stream
	 * @param ruleNames optional parser rule names (defensively copied)
	 * @param liveNodeCount live logical node count (expanding slice refs)
	 * @return immutable {@code GreenCst}
	 * @throws NullPointerException if {@code rootSlab} or {@code charStream} is {@code null}
	 * @throws IllegalArgumentException if {@code rootIndex} is out of bounds for {@code rootSlab}
	 */
	@NotNull
	public static GreenCst create(@NotNull GreenSlab rootSlab,
								  int rootIndex,
								  @NotNull CharStream charStream,
								  @Nullable String[] ruleNames,
								  long liveNodeCount)
	{
		Objects.requireNonNull(rootSlab, "rootSlab");
		Objects.requireNonNull(charStream, "charStream");
		if (rootIndex != GreenSlab.NONE && (rootIndex < 0 || rootIndex >= rootSlab.getNodeCount())) {
			throw new IllegalArgumentException(
				"rootIndex out of range: " + rootIndex + " (nodeCount=" + rootSlab.getNodeCount() + ")");
		}
		String[] copiedRuleNames = ruleNames != null ? ruleNames.clone() : null;
		long[] retention = new long[2];
		rootSlab.computeTransitiveRetention(retention);
		long pinned = retention[0];
		long transitiveRefSlabs = retention[1];
		GreenCst cst = new GreenCst(rootSlab, rootIndex, charStream, copiedRuleNames, liveNodeCount, pinned);
		if (transitiveRefSlabs > 0L
			&& (pinned > 2L * Math.max(1L, liveNodeCount)
				|| transitiveRefSlabs > MAX_REFERENCED_SLABS_BEFORE_COMPACT)) {
			return cst.compact();
		}
		return cst;
	}

	/**
	 * Returns the root {@link GreenSlab}.
	 *
	 * @return root green slab
	 */
	@NotNull
	public GreenSlab getRootSlab() {
		return rootSlab;
	}

	/**
	 * Returns the root node index inside {@link #getRootSlab()}, or
	 * {@link GreenSlab#NONE} when the tree is empty.
	 *
	 * @return root node index or {@link GreenSlab#NONE}
	 */
	public int getRootIndex() {
		return rootIndex;
	}

	/**
	 * Returns the current document {@link CharStream}.
	 *
	 * @return backing char stream
	 */
	@NotNull
	public CharStream getCharStream() {
		return charStream;
	}

	/**
	 * Returns a defensive copy of the grammar rule names, or {@code null} if
	 * no rule names were supplied.
	 *
	 * @return defensive copy of rule names, or {@code null}
	 */
	@Nullable
	public String[] getRuleNames() {
		return ruleNames != null ? ruleNames.clone() : null;
	}

	@Nullable
	String getRuleNameInternal(int ruleIndex) {
		return (ruleNames != null && ruleIndex >= 0 && ruleIndex < ruleNames.length) ? ruleNames[ruleIndex] : null;
	}

	/**
	 * Returns the live logical node count across the tree (expanding reused slices).
	 *
	 * @return live logical node count
	 */
	public long getLiveNodeCount() {
		return liveNodeCount;
	}

	/**
	 * Returns total nodes pinned across the root slab and all transitively
	 * referenced historical slabs.
	 *
	 * @return total pinned slab node count
	 */
	public long getTotalPinnedSlabNodes() {
		return totalPinnedSlabNodes;
	}

	/**
	 * Lazily builds and caches an immutable {@code LineIndex} handle for this
	 * document and resolves {@code (line, charPosInLine)} thread-safely in
	 * {@code O(log L)} without re-scanning {@link #charStream}.
	 */
	long resolveLineAndCharPos(int absCharStart) {
		Object idx = cachedLineIndex;
		if (idx == null) {
			synchronized (this) {
				idx = cachedLineIndex;
				if (idx == null) {
					idx = RuntimeTreeSupport.buildLineIndex(charStream);
					cachedLineIndex = idx;
				}
			}
		}
		return RuntimeTreeSupport.resolveLineAndCharPosCached(idx, absCharStart);
	}

	/**
	 * Slices {@code [absCharStart, absCharStart + charWidth - 1]} from the
	 * current document's {@link CharStream}.
	 *
	 * @param absCharStart inclusive start code-point offset
	 * @param charWidth code-point length ({@code >= 0})
	 * @return text slice (empty string when {@code charWidth <= 0})
	 */
	@NotNull
	public String getText(int absCharStart, int charWidth) {
		if (charWidth <= 0) {
			return "";
		}
		int max = charStream.size();
		if (absCharStart < 0 || absCharStart >= max) {
			return "";
		}
		long stopLong = (long) absCharStart + (long) charWidth - 1L;
		int stop = stopLong >= max ? (max - 1) : (int) stopLong;
		return charStream.getText(Interval.of(absCharStart, stop));
	}

	/**
	 * Creates a zero-allocation {@link RedCursor} positioned at the root node.
	 *
	 * @return cursor at root
	 */
	@NotNull
	public RedCursor newRedCursor() {
		return new RedCursor(this);
	}

	/**
	 * Materializes an ephemeral {@link RedNode} facade for the root node, or
	 * {@code null} if this tree is empty.
	 *
	 * @return root {@link RedNode}, or {@code null}
	 */
	@Nullable
	public RedNode getRootRedNode() {
		if (rootIndex == GreenSlab.NONE || rootSlab.getNodeCount() == 0) {
			return null;
		}
		if (rootSlab.getKind(rootIndex) == GreenSlab.KIND_SLICE_REF) {
			return new RedNode(null, rootSlab.derefSlab(rootIndex), this, rootSlab.derefTargetNode(rootIndex), 0);
		}
		return new RedNode(null, rootSlab, this, rootIndex, 0);
	}

	/**
	 * Copies all live slices iteratively (zero JVM recursion) into a single
	 * fresh {@link GreenSlab} containing zero {@link GreenSlab#KIND_SLICE_REF}
	 * stubs, releasing all referenced historical slabs to GC.
	 *
	 * @return compacted {@link GreenCst}
	 */
	@NotNull
	public GreenCst compact() {
		if (rootIndex == GreenSlab.NONE || rootSlab.getNodeCount() == 0 || rootSlab.getReferencedSlabCount() == 0) {
			return this;
		}
		int estCap = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(16L, liveNodeCount));
		CompactSink sink = new CompactSink(estCap);

		// Explicit iterative pre-order stack: (slab, nodeIdx, endIdx, outParentIdx)
		GreenSlab[] sSlab = new GreenSlab[64];
		int[] sCur = new int[64];
		int[] sEnd = new int[64];
		int[] sOutRule = new int[64];
		int sp = 0;

		GreenSlab startSlab = rootSlab;
		int startIdx = rootIndex;
		if (startSlab.getKind(startIdx) == GreenSlab.KIND_SLICE_REF) {
			startSlab = rootSlab.derefSlab(startIdx);
			startIdx = rootSlab.derefTargetNode(startIdx);
		}
		sSlab[0] = startSlab;
		sCur[0] = startIdx;
		sEnd[0] = startIdx + startSlab.getSubtreeCount(startIdx);
		sOutRule[0] = -1;
		sp = 1;

		while (sp > 0) {
			int top = sp - 1;
			GreenSlab curSlab = sSlab[top];
			int curIdx = sCur[top];
			int endIdx = sEnd[top];
			if (curIdx >= endIdx) {
				int outRule = sOutRule[top];
				if (outRule >= 0) {
					sink.subtreeCount[outRule] = sink.count - outRule;
				}
				sp--;
				continue;
			}
			int kind = curSlab.getKind(curIdx);
			if (kind == GreenSlab.KIND_SLICE_REF) {
				// Advance current frame past stub, push referenced subtree.
				sCur[top] = curIdx + 1;
				GreenSlab targetSlab = curSlab.derefSlab(curIdx);
				int targetIdx = curSlab.derefTargetNode(curIdx);
				if (sp == sSlab.length) {
					int nextCap = sp << 1;
					sSlab = Arrays.copyOf(sSlab, nextCap);
					sCur = Arrays.copyOf(sCur, nextCap);
					sEnd = Arrays.copyOf(sEnd, nextCap);
					sOutRule = Arrays.copyOf(sOutRule, nextCap);
				}
				sSlab[sp] = targetSlab;
				sCur[sp] = targetIdx;
				sEnd[sp] = targetIdx + targetSlab.getSubtreeCount(targetIdx);
				sOutRule[sp] = -1;
				sp++;
				continue;
			}
			int outIdx = sink.copyNode(curSlab, curIdx);
			if (kind == GreenSlab.KIND_RULE) {
				int sub = curSlab.getSubtreeCount(curIdx);
				sCur[top] = curIdx + sub;
				if (sub > 1) {
					if (sp == sSlab.length) {
						int nextCap = sp << 1;
						sSlab = Arrays.copyOf(sSlab, nextCap);
						sCur = Arrays.copyOf(sCur, nextCap);
						sEnd = Arrays.copyOf(sEnd, nextCap);
						sOutRule = Arrays.copyOf(sOutRule, nextCap);
					}
					sSlab[sp] = curSlab;
					sCur[sp] = curIdx + 1;
					sEnd[sp] = curIdx + sub;
					sOutRule[sp] = outIdx;
					sp++;
				}
				else {
					sink.subtreeCount[outIdx] = 1;
				}
			}
			else {
				sink.subtreeCount[outIdx] = 1;
				sCur[top] = curIdx + 1;
			}
		}

		GreenSlab flat = sink.finish();
		return new GreenCst(flat, 0, charStream, ruleNames, flat.getNodeCount(), flat.getNodeCount());
	}

	/**
	 * Formats this tree in LISP parse-tree notation for debugging and bit-identity checks.
	 *
	 * @return LISP tree representation
	 */
	@NotNull
	public String toStringTree() {
		if (rootIndex == GreenSlab.NONE || rootSlab.getNodeCount() == 0) {
			return "";
		}
		StringBuilder sb = new StringBuilder(128);
		RedCursor c = newRedCursor();
		appendSubtree(c, sb);
		return sb.toString();
	}

	private void appendSubtree(RedCursor c, StringBuilder sb) {
		int[] closeCounts = new int[64];
		int depth = 0;
		while (true) {
			int kind = c.getKind();
			if (kind == GreenSlab.KIND_RULE) {
				String rn = getRuleNameInternal(c.getRuleIndex());
				String label = rn != null ? rn : ("rule_" + c.getRuleIndex());
				if (c.moveToFirstChild()) {
					sb.append('(').append(label).append(' ');
					if (depth == closeCounts.length) {
						closeCounts = Arrays.copyOf(closeCounts, depth << 1);
					}
					closeCounts[depth++] = 1;
					continue;
				}
				else {
					sb.append(label);
				}
			}
			else if (kind == GreenSlab.KIND_SYNTHETIC) {
				Token t = c.getSlab().getSyntheticToken(c.getNodeIndex());
				sb.append(t != null && t.getText() != null ? t.getText() : "<missing>");
			}
			else {
				String txt = c.getSyntaxText();
				sb.append(txt.isEmpty() && c.getTokenType() == Token.EOF ? "<EOF>" : txt);
			}

			while (depth > 0) {
				if (c.moveToNextSibling()) {
					sb.append(' ');
					break;
				}
				sb.append(')');
				c.moveToParent();
				depth--;
			}
			if (depth == 0) {
				break;
			}
		}
	}

	private static final class CompactSink {
		int[] kindAndPayload;
		int[] subtreeCount;
		int[] charWidth;
		int[] tokenWidth;
		int[] metaFlags;
		int count;

		List<Token> synthetics;
		long[] trivia;
		int triviaCount;
		int[] lrNodes;
		int[] lrPrecs;
		int lrCount;
		int[] ovNodes;
		int[] ovDeltas;
		int ovCount;
		int[] ctxNodes;
		int[] ctxDepths;
		int ctxCount;

		CompactSink(int cap) {
			this.kindAndPayload = new int[cap];
			this.subtreeCount = new int[cap];
			this.charWidth = new int[cap];
			this.tokenWidth = new int[cap];
			this.metaFlags = new int[cap];
		}

		int copyNode(GreenSlab src, int srcIdx) {
			int out = count++;
			if (out == kindAndPayload.length) {
				int nc = kindAndPayload.length + (kindAndPayload.length >>> 1) + 8;
				kindAndPayload = Arrays.copyOf(kindAndPayload, nc);
				subtreeCount = Arrays.copyOf(subtreeCount, nc);
				charWidth = Arrays.copyOf(charWidth, nc);
				tokenWidth = Arrays.copyOf(tokenWidth, nc);
				metaFlags = Arrays.copyOf(metaFlags, nc);
			}
			int kp = src.kindAndPayload[srcIdx];
			int kind = kp >>> GreenSlab.KIND_SHIFT;
			int mf = src.metaFlags[srcIdx];
			if (kind == GreenSlab.KIND_SYNTHETIC) {
				if (synthetics == null) {
					synthetics = new ArrayList<Token>(4);
				}
				int synId = synthetics.size();
				synthetics.add(src.getSyntheticToken(srcIdx));
				kp = GreenSlab.packSynthetic(synId);
			}
			else if ((kind == GreenSlab.KIND_TOKEN || kind == GreenSlab.KIND_ERROR)
				&& (mf & GreenSlab.FLAG_HAS_TRIVIA) != 0) {
				int tStart = src.getTriviaStartIndex(srcIdx);
				int tCnt = src.getTriviaCount(srcIdx);
				if (tStart >= 0 && tCnt > 0 && triviaCount + tCnt <= GreenSlab.META_PAYLOAD_MASK) {
					int newStart = triviaCount;
					if (trivia == null) {
						trivia = new long[Math.max(16, tCnt)];
					}
					else if (triviaCount + tCnt > trivia.length) {
						trivia = Arrays.copyOf(trivia, Math.max(trivia.length << 1, triviaCount + tCnt));
					}
					System.arraycopy(src.triviaRecords, tStart, trivia, newStart, tCnt);
					triviaCount += tCnt;
					mf = (mf & ~GreenSlab.META_PAYLOAD_MASK) | newStart;
				}
				else {
					mf &= ~(GreenSlab.FLAG_HAS_TRIVIA | GreenSlab.META_PAYLOAD_MASK);
				}
			}
			else if (kind == GreenSlab.KIND_RULE) {
				if ((mf & GreenSlab.FLAG_IS_LEFT_REC_ROOT) != 0) {
					addLr(out, src.getEntryPrecedence(srcIdx));
				}
				if ((mf & GreenSlab.FLAG_HAS_OVERFLOW_LOOKAHEAD) != 0) {
					addOv(out, src.getLookaheadTokDelta(srcIdx));
				}
				int reqCtx = src.getRequiredContextDepth(srcIdx);
				if (reqCtx > 0) {
					addReqCtx(out, reqCtx);
				}
			}
			kindAndPayload[out] = kp;
			charWidth[out] = src.charWidth[srcIdx];
			tokenWidth[out] = src.tokenWidth[srcIdx];
			metaFlags[out] = mf;
			return out;
		}

		private void addLr(int nodeIdx, int prec) {
			if (lrNodes == null) { lrNodes = new int[8]; lrPrecs = new int[8]; }
			else if (lrCount == lrNodes.length) {
				lrNodes = Arrays.copyOf(lrNodes, lrCount << 1);
				lrPrecs = Arrays.copyOf(lrPrecs, lrCount << 1);
			}
			lrNodes[lrCount] = nodeIdx;
			lrPrecs[lrCount++] = prec;
		}

		private void addOv(int nodeIdx, int delta) {
			if (ovNodes == null) { ovNodes = new int[8]; ovDeltas = new int[8]; }
			else if (ovCount == ovNodes.length) {
				ovNodes = Arrays.copyOf(ovNodes, ovCount << 1);
				ovDeltas = Arrays.copyOf(ovDeltas, ovCount << 1);
			}
			ovNodes[ovCount] = nodeIdx;
			ovDeltas[ovCount++] = delta;
		}

		private void addReqCtx(int nodeIdx, int depth) {
			if (ctxNodes == null) { ctxNodes = new int[8]; ctxDepths = new int[8]; }
			else if (ctxCount == ctxNodes.length) {
				ctxNodes = Arrays.copyOf(ctxNodes, ctxCount << 1);
				ctxDepths = Arrays.copyOf(ctxDepths, ctxCount << 1);
			}
			ctxNodes[ctxCount] = nodeIdx;
			ctxDepths[ctxCount++] = depth;
		}

		GreenSlab finish() {
			return new GreenSlab(
				Arrays.copyOf(kindAndPayload, count),
				Arrays.copyOf(subtreeCount, count),
				Arrays.copyOf(charWidth, count),
				Arrays.copyOf(tokenWidth, count),
				Arrays.copyOf(metaFlags, count),
				synthetics != null ? synthetics.toArray(new Token[synthetics.size()]) : null,
				null, null, null, null, null,
				trivia != null ? Arrays.copyOf(trivia, triviaCount) : null,
				lrNodes != null ? Arrays.copyOf(lrNodes, lrCount) : null,
				lrPrecs != null ? Arrays.copyOf(lrPrecs, lrCount) : null,
				ovNodes != null ? Arrays.copyOf(ovNodes, ovCount) : null,
				ovDeltas != null ? Arrays.copyOf(ovDeltas, ovCount) : null,
				ctxNodes != null ? Arrays.copyOf(ctxNodes, ctxCount) : null,
				ctxDepths != null ? Arrays.copyOf(ctxDepths, ctxCount) : null);
		}
	}
}
