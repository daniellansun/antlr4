/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.StarLoopEntryState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Clean-room tool-side AOT bounded hybrid parser SLL DFA builder
 * ({@code -static-parser-dfa}, {@code EF9}).
 *
 * <p>Builds compact, column-compressed, RLE-encoded {@code FlatParserDfaTable}
 * payloads for non-LL(1), non-predicated, greedy parser decisions (plus
 * per-cutoff-class precedence tables via {@link StaticPrecedenceDfaBuilder}).
 * Enforces every soundness invariant of {@code EF9}:</p>
 * <ul>
 *   <li>All {@code EDGE_ERROR} dead ends, {@code Token.EOF} lookahead edges,
 *       and truncated BFS frontiers emit {@code EDGE_BAIL (-1)}, never
 *       {@code EDGE_MISS (0)}, preserving 100%
 *       {@code NoViableAltException.getDeadEndConfigs()} and EOF stop-state
 *       parity;</li>
 *   <li>Two-sided widening taint rules: any conflict carrying widening taint
 *       emits {@code EDGE_BAIL}; a unique-alt accept carrying widening taint is
 *       accepted iff at least one untainted config for the winning alt survives
 *       ({@code C_exact != empty}), otherwise emits {@code EDGE_BAIL};</li>
 *   <li>Overflowing decisions fall back to a BFS-bounded Hybrid Prefix Table
 *       ({@code depth <= 4}, {@code states <= 64}, start coverage {@code >= 10%}).</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public final class StaticParserDfaBuilder {

	static final short EDGE_BAIL = -1;
	static final int MAX_DIRECT_ALT = 16383;
	static final int SLL_CONFLICT_BIAS = 16384;
	static final int MAX_SLL_CONFLICT_ALT = 8191;
	static final int MAX_FLAT_STATES = 512;
	static final int MAX_CLASSES = 256;
	static final int MAX_SUPPORTED_TOKEN_TYPE = 4094;

	private static final int MAX_STATES_FULL = 512;
	private static final int MAX_STATES_PREFIX = 64;
	private static final int MAX_DEPTH_PREFIX = 4;
	private static final int CONFLICT_NONE = 0;
	private static final int CONFLICT_SLL = 1;
	private static final int CONFLICT_EXACT_LOCAL = 2;

	private StaticParserDfaBuilder() {
	}

	/** Compact serialized form of a single flat parser table ready for RLE encoding. */
	static final class EncodedFlatTable {
		final int numNonTerm;
		final int numClasses;
		final int classShift;
		final boolean hasSllConflicts;
		final byte[] tokenClass;
		final short[] startTrans;
		final short[] trans; // rows 1..numNonTerm packed as numNonTerm << classShift

		EncodedFlatTable(int numNonTerm, int numClasses, int classShift, boolean hasSllConflicts,
						 byte[] tokenClass, short[] startTrans, short[] trans)
		{
			this.numNonTerm = numNonTerm;
			this.numClasses = numClasses;
			this.classShift = classShift;
			this.hasSllConflicts = hasSllConflicts;
			this.tokenClass = tokenClass;
			this.startTrans = startTrans;
			this.trans = trans;
		}

		void writeTo(StaticDfaEncoder enc) {
			enc.writeUInt(numNonTerm);
			enc.writeUInt(numClasses);
			enc.writeUInt(classShift);
			enc.writeByte(hasSllConflicts ? 1 : 0);
			enc.writeRleBytes(tokenClass, 0, tokenClass.length);
			enc.writeRleShorts(startTrans, 0, startTrans.length);
			enc.writeRleShorts(trans, 0, trans.length);
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof EncodedFlatTable)) return false;
			EncodedFlatTable o = (EncodedFlatTable) obj;
			return numNonTerm == o.numNonTerm && numClasses == o.numClasses
				&& classShift == o.classShift && hasSllConflicts == o.hasSllConflicts
				&& Arrays.equals(tokenClass, o.tokenClass)
				&& Arrays.equals(startTrans, o.startTrans)
				&& Arrays.equals(trans, o.trans);
		}

		@Override
		public int hashCode() {
			int h = numNonTerm * 31 + numClasses;
			h = h * 31 + classShift;
			h = h * 31 + (hasSllConflicts ? 1 : 0);
			h = h * 31 + Arrays.hashCode(tokenClass);
			h = h * 31 + Arrays.hashCode(startTrans);
			h = h * 31 + Arrays.hashCode(trans);
			return h;
		}
	}

	/** Taint-tracked static SLL configuration set. */
	static final class TaintedState {
		final ATNConfigSet exactConfigs;
		final ATNConfigSet widenedConfigs;
		final boolean hasPredicates;
		final boolean hasWideningTaint;
		final boolean dipsIntoOuterContext;
		final int hash;

		TaintedState(ATNConfigSet exactConfigs, ATNConfigSet widenedConfigs,
					 boolean hasPredicates, boolean hasWideningTaint, boolean dipsIntoOuterContext)
		{
			this.exactConfigs = exactConfigs;
			this.widenedConfigs = widenedConfigs;
			this.hasPredicates = hasPredicates;
			this.hasWideningTaint = hasWideningTaint;
			this.dipsIntoOuterContext = dipsIntoOuterContext;
			int h = exactConfigs.hashCode();
			h = 31 * h + widenedConfigs.hashCode();
			h = 31 * h + (hasPredicates ? 1 : 0);
			h = 31 * h + (hasWideningTaint ? 2 : 0);
			h = 31 * h + (dipsIntoOuterContext ? 4 : 0);
			this.hash = h;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof TaintedState)) return false;
			TaintedState o = (TaintedState) obj;
			return hash == o.hash
				&& hasPredicates == o.hasPredicates
				&& hasWideningTaint == o.hasWideningTaint
				&& dipsIntoOuterContext == o.dipsIntoOuterContext
				&& exactConfigs.equals(o.exactConfigs)
				&& widenedConfigs.equals(o.widenedConfigs);
		}

		@Override
		public int hashCode() {
			return hash;
		}
	}

	static final class BuildNode {
		final int id; // 1-based
		final int depth;
		final TaintedState state;
		final short[] edges;

		BuildNode(int id, int depth, TaintedState state, int alphaLen) {
			this.id = id;
			this.depth = depth;
			this.state = state;
			this.edges = new short[alphaLen];
			Arrays.fill(this.edges, EDGE_BAIL);
		}
	}

	static final class WorkBudget {
		int visits;
		boolean exhausted;
	}

	/**
	 * Builds and Base64-encodes AOT bounded hybrid parser SLL &amp; precedence
	 * cutoff-class DFA tables for eligible decisions of {@code atn}, or returns
	 * {@code null} when no decision benefits or fits within the blob cap.
	 *
	 * @param atn deserialized runtime parser ATN
	 * @return Base64-encoded segments within {@link StaticDfaEncoder#MAX_BLOB_BYTES}, or {@code null}
	 * @since 4.13.2.25
	 */
	public static List<String> buildEncodedSegments(ATN atn) {
		if (atn == null || atn.grammarType != ATNType.PARSER
				|| atn.decisionToState == null || atn.decisionToState.isEmpty()
				|| atn.maxTokenType < 0 || atn.maxTokenType > MAX_SUPPORTED_TOKEN_TYPE) {
			return null;
		}
		int maxTok = atn.maxTokenType;
		int alphaLen = maxTok + 2;
		int decCount = atn.decisionToState.size();

		List<Integer> nonPrecDecs = new ArrayList<Integer>();
		List<EncodedFlatTable> nonPrecTables = new ArrayList<EncodedFlatTable>();
		List<Integer> precDecs = new ArrayList<Integer>();
		List<StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry> precEntries =
			new ArrayList<StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry>();

		for (int d = 0; d < decCount; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy || ds.getNumberOfTransitions() <= 1) {
				continue;
			}
			boolean isPrec = (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision);
			if (isPrec) {
				StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry entry =
					StaticPrecedenceDfaBuilder.buildPrecedenceDecision(atn, (StarLoopEntryState) ds, alphaLen);
				if (entry != null) {
					precDecs.add(Integer.valueOf(d));
					precEntries.add(entry);
				}
				continue;
			}
			EncodedFlatTable tbl = buildNonPrecedenceDecision(atn, ds, alphaLen);
			if (tbl != null) {
				nonPrecDecs.add(Integer.valueOf(d));
				nonPrecTables.add(tbl);
			}
		}

		if (nonPrecDecs.isEmpty() && precDecs.isEmpty()) {
			return null;
		}

		// Encode with strict 128 KiB total blob budget (drop largest remaining entries if over cap)
		StaticDfaEncoder enc = new StaticDfaEncoder(4096);
		enc.writeByte(0x41); // 'A'
		enc.writeByte(0x50); // 'P'
		enc.writeByte(1);    // version 1
		enc.writeUInt(maxTok);
		enc.writeUInt(decCount);

		// Filter entries that fit within MAX_BLOB_BYTES
		List<Integer> keptNonPrecD = new ArrayList<Integer>();
		List<EncodedFlatTable> keptNonPrecT = new ArrayList<EncodedFlatTable>();
		List<Integer> keptPrecD = new ArrayList<Integer>();
		List<StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry> keptPrecE =
			new ArrayList<StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry>();
		int runningBytes = 32;
		for (int i = 0; i < nonPrecDecs.size(); i++) {
			StaticDfaEncoder probe = new StaticDfaEncoder(256);
			probe.writeUInt(nonPrecDecs.get(i).intValue());
			nonPrecTables.get(i).writeTo(probe);
			if (runningBytes + probe.size() <= StaticDfaEncoder.MAX_BLOB_BYTES) {
				keptNonPrecD.add(nonPrecDecs.get(i));
				keptNonPrecT.add(nonPrecTables.get(i));
				runningBytes += probe.size();
			}
		}
		for (int i = 0; i < precDecs.size(); i++) {
			StaticDfaEncoder probe = new StaticDfaEncoder(512);
			probe.writeUInt(precDecs.get(i).intValue());
			precEntries.get(i).writeTo(probe);
			if (runningBytes + probe.size() <= StaticDfaEncoder.MAX_BLOB_BYTES) {
				keptPrecD.add(precDecs.get(i));
				keptPrecE.add(precEntries.get(i));
				runningBytes += probe.size();
			}
		}
		if (keptNonPrecD.isEmpty() && keptPrecD.isEmpty()) {
			return null;
		}

		enc.writeUInt(keptNonPrecD.size());
		for (int i = 0; i < keptNonPrecD.size(); i++) {
			enc.writeUInt(keptNonPrecD.get(i).intValue());
			keptNonPrecT.get(i).writeTo(enc);
		}
		enc.writeUInt(keptPrecD.size());
		for (int i = 0; i < keptPrecD.size(); i++) {
			enc.writeUInt(keptPrecD.get(i).intValue());
			keptPrecE.get(i).writeTo(enc);
		}
		return StaticDfaEncoder.toBase64Segments(enc.toByteArray());
	}

	private static EncodedFlatTable buildNonPrecedenceDecision(ATN atn, DecisionState ds, int alphaLen) {
		WorkBudget budget = new WorkBudget();
		TaintedState s0 = StaticParserDfaClosure.computeStartState(atn, ds, false, 0, ds.ruleIndex, budget);
		if (s0 == null || s0.hasPredicates || budget.exhausted) {
			return null;
		}
		// Try full bounded SLL DFA first (max 512 states); if it overflows, fall back to Hybrid Prefix (depth<=4, states<=64)
		EncodedFlatTable full = buildFromStartState(
			atn, s0, alphaLen, MAX_STATES_FULL, Integer.MAX_VALUE, false, 0, ds.ruleIndex, false, budget);
		if (full != null) {
			return (full.numNonTerm == 1 && !full.hasSllConflicts) ? null : full;
		}
		WorkBudget prefixBudget = new WorkBudget();
		EncodedFlatTable prefix = buildFromStartState(
			atn, s0, alphaLen, MAX_STATES_PREFIX, MAX_DEPTH_PREFIX, false, 0, ds.ruleIndex, true, prefixBudget);
		return (prefix != null && prefix.numNonTerm == 1 && !prefix.hasSllConflicts) ? null : prefix;
	}

	static EncodedFlatTable buildFromStartState(ATN atn,
												TaintedState s0,
												int alphaLen,
												int maxStates,
												int maxDepth,
												boolean isPrecedence,
												int precCutoff,
												int decisionRuleIndex,
												boolean requireCoverage,
												WorkBudget budget)
	{
		Map<TaintedState, BuildNode> map = new HashMap<TaintedState, BuildNode>(32);
		List<BuildNode> nodes = new ArrayList<BuildNode>(32);
		BuildNode startNode = new BuildNode(1, 0, s0, alphaLen);
		map.put(s0, startNode);
		nodes.add(startNode);
		boolean hasSllConflicts = false;
		int startCovered = 0;
		int startTotalActive = 0;
		PredictionContextCache contextCache = new PredictionContextCache();

		for (int qi = 0; qi < nodes.size(); qi++) {
			BuildNode cur = nodes.get(qi);
			if (cur.depth >= maxDepth) {
				// Frontier truncated: edges stay EDGE_BAIL (-1)
				continue;
			}
			// Collect active token symbols from both exact and widened configs
			BitSet activeSyms = StaticParserDfaClosure.collectActiveTokens(cur.state, atn.maxTokenType);
			for (int symIdx = activeSyms.nextSetBit(0); symIdx >= 0; symIdx = activeSyms.nextSetBit(symIdx + 1)) {
				int tok = symIdx - 1; // 0 -> EOF (-1), 1..maxTok+1 -> 0..maxTok
				if (cur.id == 1) {
					startTotalActive++;
				}
				if (tok == Token.EOF) {
					// Conservatively bail on EOF lookahead so runtime skippedStopStates /
					// filterEofStopStates / treatEofAsEpsilon semantics stay 100% exact.
					cur.edges[symIdx] = EDGE_BAIL;
					continue;
				}
				TaintedState next = StaticParserDfaClosure.computeReachState(
					atn, cur.state, tok, isPrecedence, precCutoff, decisionRuleIndex, budget);
				if (budget.exhausted) {
					if (!requireCoverage) {
						return null;
					}
					cur.edges[symIdx] = EDGE_BAIL;
					continue;
				}
				if (next == null || next.hasPredicates) {
					cur.edges[symIdx] = EDGE_BAIL;
					continue;
				}
				short encoded = classifyState(next, contextCache);
				if (encoded != 0) {
					// Accept or bail (encoded == EDGE_BAIL or <= -2)
					cur.edges[symIdx] = encoded;
					if (encoded < -SLL_CONFLICT_BIAS) {
						hasSllConflicts = true;
					}
					if (cur.id == 1 && encoded <= -2) {
						startCovered++;
					}
					continue;
				}
				// Still ambiguous non-terminal state
				BuildNode target = map.get(next);
				if (target == null) {
					if (nodes.size() >= maxStates) {
						if (!requireCoverage) {
							return null;
						}
						cur.edges[symIdx] = EDGE_BAIL;
						continue;
					}
					target = new BuildNode(nodes.size() + 1, cur.depth + 1, next, alphaLen);
					map.put(next, target);
					nodes.add(target);
				}
				cur.edges[symIdx] = (short) target.id;
				if (cur.id == 1) {
					startCovered++;
				}
			}
		}
		// Require meaningful coverage (>= 10% of active start transitions, and at least one non-bail transition)
		if (startTotalActive == 0 || startCovered == 0) {
			return null;
		}
		if (requireCoverage && startCovered * 10 < startTotalActive) {
			return null;
		}
		// Verify at least one resolved accept cell exists in the entire table
		boolean anyAccept = false;
		for (int i = 0; i < nodes.size() && !anyAccept; i++) {
			short[] e = nodes.get(i).edges;
			for (int j = 0; j < alphaLen; j++) {
				if (e[j] <= -2) {
					anyAccept = true;
					break;
				}
			}
		}
		if (!anyAccept) {
			return null;
		}
		return compressAndPack(nodes, alphaLen, hasSllConflicts);
	}

	/**
	 * Classifies a reached {@link TaintedState} enforcing the strict two-sided
	 * widening soundness rules and exact {@code ConflictDetector} subsumption
	 * semantics:
	 * <ul>
	 *   <li>Returns {@code 0} if non-terminal (multiple unresolved non-conflicting alts);</li>
	 *   <li>Returns {@code EDGE_BAIL (-1)} on any predicate, widened conflict,
	 *       or widened unique-alt lacking an untainted config ({@code C_exact == empty});</li>
	 *   <li>Returns {@code -(alt + 1)} for unconflicted accepts or exact local conflicts;</li>
	 *   <li>Returns {@code -(minAlt + SLL_CONFLICT_BIAS)} for exact SLL-only conflicts.</li>
	 * </ul>
	 */
	private static short classifyState(TaintedState st, PredictionContextCache contextCache) {
		if (st.hasPredicates) {
			return EDGE_BAIL;
		}
		// Compute unique alt across union of exact and widened configs
		BitSet allAlts = new BitSet();
		for (int i = 0, n = st.exactConfigs.size(); i < n; i++) {
			allAlts.set(st.exactConfigs.get(i).getAlt());
		}
		for (int i = 0, n = st.widenedConfigs.size(); i < n; i++) {
			allAlts.set(st.widenedConfigs.get(i).getAlt());
		}
		int card = allAlts.cardinality();
		if (card == 0) {
			return EDGE_BAIL;
		}
		int minAlt = allAlts.nextSetBit(0);
		if (card == 1) {
			if (minAlt <= 0 || minAlt > MAX_DIRECT_ALT) {
				return EDGE_BAIL;
			}
			// Two-sided widening soundness rule (b): unique-alt accept with widening taint requires C_exact != empty!
			if (st.hasWideningTaint) {
				boolean exactHasWinner = false;
				for (int i = 0, n = st.exactConfigs.size(); i < n; i++) {
					if (st.exactConfigs.get(i).getAlt() == minAlt) {
						exactHasWinner = true;
						break;
					}
				}
				if (!exactHasWinner) {
					return EDGE_BAIL;
				}
			}
			return (short) -(minAlt + 1);
		}

		// Exact ConflictDetector minAlt-subsumption check across nonStopStateNumber
		int conflictKind = classifyConflict(st, allAlts, minAlt, contextCache);
		if (conflictKind != CONFLICT_NONE) {
			// Two-sided widening soundness rule (a): ANY widened conflict MUST emit EDGE_BAIL!
			if (st.hasWideningTaint) {
				return EDGE_BAIL;
			}
			if (minAlt <= 0) {
				return EDGE_BAIL;
			}
			if (conflictKind == CONFLICT_EXACT_LOCAL && minAlt <= MAX_DIRECT_ALT) {
				return (short) -(minAlt + 1);
			}
			return minAlt <= MAX_SLL_CONFLICT_ALT
				? (short) -(minAlt + SLL_CONFLICT_BIAS)
				: EDGE_BAIL;
		}
		return 0; // non-terminal: keep exploring
	}

	/**
	 * Mirrors runtime {@code ConflictDetector.resolveToMinAlt} exact
	 * {@code nonStopStateNumber} grouping and {@link PredictionContext#subsumes}
	 * semantics without hash-only key collisions.
	 */
	private static int classifyConflict(TaintedState st,
										BitSet allAlts,
										int minAlt,
										PredictionContextCache contextCache)
	{
		Map<Integer, PredictionContext> minCtxByState = new HashMap<Integer, PredictionContext>();
		Map<Integer, BitSet> altsByState = new HashMap<Integer, BitSet>();
		collectMinAltConfigs(st.exactConfigs, minAlt, minCtxByState, altsByState, contextCache);
		collectMinAltConfigs(st.widenedConfigs, minAlt, minCtxByState, altsByState, contextCache);
		if (minCtxByState.isEmpty()) {
			return CONFLICT_NONE;
		}
		if (!verifyOtherAltsSubsumed(st.exactConfigs, minAlt, minCtxByState, altsByState, contextCache)
				|| !verifyOtherAltsSubsumed(st.widenedConfigs, minAlt, minCtxByState, altsByState, contextCache)) {
			return CONFLICT_NONE;
		}
		if (st.hasWideningTaint || st.dipsIntoOuterContext) {
			return CONFLICT_SLL;
		}
		// Exact local conflict requires every non-stop state to carry all conflicting alts
		// and every (nonStopStateNumber, alt) joined context to equal minCtxByState.
		for (BitSet bs : altsByState.values()) {
			if (!bs.equals(allAlts)) {
				return CONFLICT_SLL;
			}
		}
		Map<Long, PredictionContext> joinedByStateAlt = new HashMap<Long, PredictionContext>();
		for (int i = 0, n = st.exactConfigs.size(); i < n; i++) {
			ATNConfig c = st.exactConfigs.get(i);
			int alt = c.getAlt();
			if (alt == minAlt) {
				continue;
			}
			int stateKey = c.getState().getNonStopStateNumber();
			Long pairKey = Long.valueOf((((long) stateKey) << 32) | (alt & 0xFFFFFFFFL));
			PredictionContext cCtx = c.getContext();
			PredictionContext prev = joinedByStateAlt.get(pairKey);
			if (prev == null) {
				joinedByStateAlt.put(pairKey, cCtx);
			}
			else if (prev != cCtx) {
				joinedByStateAlt.put(pairKey, contextCache.join(prev, cCtx));
			}
		}
		for (Map.Entry<Long, PredictionContext> entry : joinedByStateAlt.entrySet()) {
			int stateKey = (int) (entry.getKey().longValue() >>> 32);
			PredictionContext minCtx = minCtxByState.get(Integer.valueOf(stateKey));
			PredictionContext altCtx = entry.getValue();
			if (minCtx != altCtx
					&& (minCtx.hashCode() != altCtx.hashCode() || !minCtx.equals(altCtx))) {
				return CONFLICT_SLL;
			}
		}
		return CONFLICT_EXACT_LOCAL;
	}

	private static void collectMinAltConfigs(ATNConfigSet set,
											 int minAlt,
											 Map<Integer, PredictionContext> minCtxByState,
											 Map<Integer, BitSet> altsByState,
											 PredictionContextCache contextCache)
	{
		for (int i = 0, n = set.size(); i < n; i++) {
			ATNConfig c = set.get(i);
			if (c.getAlt() != minAlt) {
				continue;
			}
			Integer stateKey = Integer.valueOf(c.getState().getNonStopStateNumber());
			PredictionContext cCtx = c.getContext();
			PredictionContext existing = minCtxByState.get(stateKey);
			if (existing == null) {
				minCtxByState.put(stateKey, cCtx);
				BitSet bs = new BitSet();
				bs.set(minAlt);
				altsByState.put(stateKey, bs);
			}
			else if (existing != cCtx) {
				minCtxByState.put(stateKey, contextCache.join(existing, cCtx));
			}
		}
	}

	private static boolean verifyOtherAltsSubsumed(ATNConfigSet set,
												   int minAlt,
												   Map<Integer, PredictionContext> minCtxByState,
												   Map<Integer, BitSet> altsByState,
												   PredictionContextCache contextCache)
	{
		for (int i = 0, n = set.size(); i < n; i++) {
			ATNConfig c = set.get(i);
			int alt = c.getAlt();
			if (alt == minAlt) {
				continue;
			}
			Integer stateKey = Integer.valueOf(c.getState().getNonStopStateNumber());
			PredictionContext minCtx = minCtxByState.get(stateKey);
			if (minCtx == null) {
				return false;
			}
			PredictionContext cCtx = c.getContext();
			if (cCtx != minCtx && minCtx != PredictionContext.EMPTY_LOCAL) {
				if (cCtx == PredictionContext.EMPTY_LOCAL || minCtx == PredictionContext.EMPTY_FULL) {
					return false;
				}
				PredictionContext joined = contextCache.join(minCtx, cCtx);
				if (joined != minCtx
						&& (joined.hashCode() != minCtx.hashCode() || !minCtx.equals(joined))) {
					return false;
				}
			}
			altsByState.get(stateKey).set(alt);
		}
		return true;
	}

	private static EncodedFlatTable compressAndPack(List<BuildNode> nodes, int alphaLen, boolean hasSllConflicts) {
		int numNonTerm = nodes.size();
		int[] colHash = new int[alphaLen];
		Arrays.fill(colHash, 1);
		for (int s = 0; s < numNonTerm; s++) {
			short[] e = nodes.get(s).edges;
			for (int sym = 0; sym < alphaLen; sym++) {
				colHash[sym] = 31 * colHash[sym] + e[sym];
			}
		}
		byte[] tokenClass = new byte[alphaLen];
		int[] repSym = new int[MAX_CLASSES];
		int numClasses = 0;
		for (int sym = 0; sym < alphaLen; sym++) {
			int h = colHash[sym];
			int found = -1;
			for (int cls = 0; cls < numClasses; cls++) {
				int r = repSym[cls];
				if (colHash[r] == h && colsEqual(nodes, r, sym)) {
					found = cls;
					break;
				}
			}
			if (found < 0) {
				if (numClasses >= MAX_CLASSES) {
					return null;
				}
				found = numClasses;
				repSym[numClasses++] = sym;
			}
			tokenClass[sym] = (byte) found;
		}
		int shift = 0;
		while ((1 << shift) < numClasses) {
			shift++;
		}
		int stride = 1 << shift;
		short[] startTrans = Arrays.copyOf(nodes.get(0).edges, alphaLen);
		short[] trans = new short[numNonTerm * stride];
		Arrays.fill(trans, EDGE_BAIL);
		for (int s = 0; s < numNonTerm; s++) {
			short[] e = nodes.get(s).edges;
			int dstRow = s << shift;
			for (int cls = 0; cls < numClasses; cls++) {
				trans[dstRow | cls] = e[repSym[cls]];
			}
		}
		return new EncodedFlatTable(numNonTerm, numClasses, shift, hasSllConflicts, tokenClass, startTrans, trans);
	}

	private static boolean colsEqual(List<BuildNode> nodes, int s1, int s2) {
		for (int i = 0, n = nodes.size(); i < n; i++) {
			short[] e = nodes.get(i).edges;
			if (e[s1] != e[s2]) return false;
		}
		return true;
	}
}
