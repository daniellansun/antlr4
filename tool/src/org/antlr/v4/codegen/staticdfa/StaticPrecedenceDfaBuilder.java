/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Clean-room tool-side AOT precedence cutoff-class DFA builder ({@code EF9}).
 *
 * <p>Extracts all distinct {@link PrecedencePredicateTransition#precedence}
 * cutoffs reachable via intra-rule epsilon paths from a precedence
 * {@link StarLoopEntryState}, verifies {@code !hasActionOnEpsilonPath} and zero
 * semantic predicates on the decision epsilon envelope, builds per-cutoff-class
 * bounded SLL tables via {@link StaticParserDfaBuilder}, and deduplicates
 * identical tables across precedence buckets.</p>
 */
final class StaticPrecedenceDfaBuilder {

	private static final int MAX_CUTOFFS = 64;
	private static final int MAX_PREC_STATES = 128;
	private static final int MAX_PREC_DEPTH = 4;

	private StaticPrecedenceDfaBuilder() {
	}

	static final class EncodedPrecedenceEntry {
		final int[] cutoffs; // strictly descending
		final byte[] bucketToTable; // length cutoffs.length + 1; 1..tables.size() or 0
		final List<StaticParserDfaBuilder.EncodedFlatTable> tables;

		EncodedPrecedenceEntry(int[] cutoffs,
							   byte[] bucketToTable,
							   List<StaticParserDfaBuilder.EncodedFlatTable> tables)
		{
			this.cutoffs = cutoffs;
			this.bucketToTable = bucketToTable;
			this.tables = tables;
		}

		void writeTo(StaticDfaEncoder enc) {
			enc.writeUInt(cutoffs.length);
			for (int i = 0; i < cutoffs.length; i++) {
				enc.writeSInt(cutoffs[i]);
			}
			enc.writeUInt(tables.size());
			for (int b = 0; b < bucketToTable.length; b++) {
				enc.writeUInt(bucketToTable[b] & 0xFF);
			}
			for (int t = 0; t < tables.size(); t++) {
				tables.get(t).writeTo(enc);
			}
		}
	}

	static EncodedPrecedenceEntry buildPrecedenceDecision(ATN atn, StarLoopEntryState ds, int alphaLen) {
		Set<Integer> cutoffSet = new HashSet<Integer>();
		Set<ATNState> visited = new HashSet<ATNState>();
		if (!collectEpsilonCutoffsAndVerifyPure(ds, visited, cutoffSet)) {
			return null;
		}
		if (cutoffSet.isEmpty() || cutoffSet.size() > MAX_CUTOFFS) {
			return null;
		}
		int[] cutoffs = new int[cutoffSet.size()];
		int ci = 0;
		for (Integer v : cutoffSet) {
			cutoffs[ci++] = v.intValue();
		}
		Arrays.sort(cutoffs);
		// Reverse into strictly descending order: cutoffs[0] > cutoffs[1] > ...
		for (int l = 0, r = cutoffs.length - 1; l < r; l++, r--) {
			int tmp = cutoffs[l];
			cutoffs[l] = cutoffs[r];
			cutoffs[r] = tmp;
		}

		if (cutoffs[0] == Integer.MAX_VALUE) {
			return null;
		}

		// Strictly descending cutoffs[0] > cutoffs[1] > ... > cutoffs[k-1] partition
		// runtime precedence p into k + 1 exact equivalence classes for (c[j] >= p):
		//   bucket 0:      p > cutoffs[0]                -> repPrec = cutoffs[0] + 1 (none satisfy)
		//   bucket b (1..k-1): cutoffs[b] < p <= cutoffs[b-1] -> repPrec = cutoffs[b - 1]
		//   bucket k:      p <= cutoffs[k - 1]           -> repPrec = cutoffs[k - 1] (all satisfy)
		int numBuckets = cutoffs.length + 1;
		byte[] bucketToTable = new byte[numBuckets];
		Map<StaticParserDfaBuilder.EncodedFlatTable, Integer> dedup =
			new HashMap<StaticParserDfaBuilder.EncodedFlatTable, Integer>();
		List<StaticParserDfaBuilder.EncodedFlatTable> uniqueTables =
			new ArrayList<StaticParserDfaBuilder.EncodedFlatTable>();

		for (int b = 0; b < numBuckets; b++) {
			int repPrec = (b == 0) ? (cutoffs[0] + 1) : cutoffs[b - 1];
			StaticParserDfaBuilder.WorkBudget budget = new StaticParserDfaBuilder.WorkBudget();
			StaticParserDfaBuilder.TaintedState s0 = StaticParserDfaClosure.computeStartState(
				atn, ds, true, repPrec, ds.ruleIndex, budget);
			if (s0 == null || s0.hasPredicates || s0.hasWideningTaint || budget.exhausted) {
				bucketToTable[b] = 0;
				continue;
			}
			StaticParserDfaBuilder.EncodedFlatTable tbl = StaticParserDfaBuilder.buildFromStartState(
				atn, s0, alphaLen, MAX_PREC_STATES, MAX_PREC_DEPTH, true, repPrec, ds.ruleIndex, true, budget);
			if (tbl == null) {
				bucketToTable[b] = 0;
				continue;
			}
			Integer existing = dedup.get(tbl);
			if (existing != null) {
				bucketToTable[b] = (byte) existing.intValue();
			}
			else {
				if (uniqueTables.size() >= MAX_CUTOFFS) {
					bucketToTable[b] = 0;
					continue;
				}
				uniqueTables.add(tbl);
				int idx = uniqueTables.size(); // 1-based
				dedup.put(tbl, Integer.valueOf(idx));
				bucketToTable[b] = (byte) idx;
			}
		}
		if (uniqueTables.isEmpty()) {
			return null;
		}
		return new EncodedPrecedenceEntry(cutoffs, bucketToTable, uniqueTables);
	}

	/**
	 * Walks intra-rule epsilon closure from {@code state} verifying zero
	 * {@link ActionTransition}, {@link PredicateTransition}, or nested
	 * {@link Transition#RULE} calls on the epsilon envelope, while collecting
	 * all {@link PrecedencePredicateTransition#precedence} cutoffs.
	 */
	private static boolean collectEpsilonCutoffsAndVerifyPure(ATNState state,
															  Set<ATNState> visited,
															  Set<Integer> cutoffs)
	{
		if (!visited.add(state) || state instanceof RuleStopState) {
			return true;
		}
		int nt = state.getNumberOfTransitions();
		for (int i = 0; i < nt; i++) {
			Transition t = state.transition(i);
			if (t instanceof ActionTransition || t instanceof PredicateTransition
					|| t.getSerializationType() == Transition.RULE) {
				return false;
			}
			if (t instanceof PrecedencePredicateTransition) {
				cutoffs.add(Integer.valueOf(((PrecedencePredicateTransition) t).precedence));
				if (!collectEpsilonCutoffsAndVerifyPure(t.target, visited, cutoffs)) {
					return false;
				}
			}
			else if (t.isEpsilon()) {
				if (t.getSerializationType() != Transition.EPSILON) {
					return false;
				}
				if (!collectEpsilonCutoffsAndVerifyPure(t.target, visited, cutoffs)) {
					return false;
				}
			}
		}
		return true;
	}
}
