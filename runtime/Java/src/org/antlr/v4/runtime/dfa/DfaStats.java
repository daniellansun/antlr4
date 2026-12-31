/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Immutable pull-based production DFA telemetry snapshot exposed by
 * {@link org.antlr.v4.runtime.atn.ATN#getDfaStats()},
 * {@link org.antlr.v4.runtime.Parser#getDfaStats()}, and
 * {@link org.antlr.v4.runtime.Lexer#getDfaStats()}.
 *
 * <p>Incurs {@code 0.00%} parse-thread overhead (no hot-path counters, no
 * locks): metrics are computed on demand from thread-safe DFA and ATN cache
 * snapshots and formatted for JMX, Micrometer, Prometheus, or OpenTelemetry
 * reporting.</p>
 *
 * @since 4.13.2.24
 */
public final class DfaStats {

	private static final Comparator<DecisionDfaStats> BY_STATES_DESC = new Comparator<DecisionDfaStats>() {
		@Override
		public int compare(DecisionDfaStats a, DecisionDfaStats b) {
			int cmp = Integer.compare(b.getStateCount(), a.getStateCount());
			if (cmp != 0) {
				return cmp;
			}
			cmp = Long.compare(b.getEstimatedBytes(), a.getEstimatedBytes());
			return cmp != 0 ? cmp : Integer.compare(a.getDecision(), b.getDecision());
		}
	};

	private static final Comparator<DecisionDfaStats> BY_BYTES_DESC = new Comparator<DecisionDfaStats>() {
		@Override
		public int compare(DecisionDfaStats a, DecisionDfaStats b) {
			int cmp = Long.compare(b.getEstimatedBytes(), a.getEstimatedBytes());
			if (cmp != 0) {
				return cmp;
			}
			cmp = Integer.compare(b.getStateCount(), a.getStateCount());
			return cmp != 0 ? cmp : Integer.compare(a.getDecision(), b.getDecision());
		}
	};

	private final int totalDecisions;
	private final int nonEmptyDecisions;
	private final int totalDfaStates;
	private final int canonicalAcceptStates;
	private final int shadowFullStates;
	private final int contextSensitiveDecisions;
	private final int fullContextStates;
	private final int acceptStates;
	private final int predicatedStates;
	private final int predDecisionTreeStates;
	private final int contextCacheSize;
	private final long ll1TableBytes;
	private final long precedenceTableBytes;
	private final long estimatedTotalDfaBytes;
	private final DecisionDfaStats[] decisions;
	private final List<DecisionDfaStats> decisionList;

	/**
	 * Stores collected counters and wraps {@code decisions} in an
	 * unmodifiable list.
	 *
	 * @param totalDecisions number of decision or mode slots inspected
	 * @param nonEmptyDecisions number of those slots that contain a DFA
	 * @param totalDfaStates total states across those DFAs
	 * @param canonicalAcceptStates total canonical accept states
	 * @param shadowFullStates total shadow full-context states
	 * @param contextSensitiveDecisions number of context-sensitive DFAs
	 * @param fullContextStates total full-context states
	 * @param acceptStates total accept states
	 * @param predicatedStates total states with predicates
	 * @param predDecisionTreeStates total states backed by a predicate
	 * decision tree
	 * @param contextCacheSize number of entries in the ATN context cache
	 * @param ll1TableBytes estimated retained bytes of the dense LL(1) table
	 * @param precedenceTableBytes estimated retained bytes of the precedence
	 * LL(1) tables
	 * @param estimatedTotalDfaBytes estimated retained bytes of the DFAs
	 * @param decisions per-decision snapshots; not {@code null}
	 */
	DfaStats(int totalDecisions,
			 int nonEmptyDecisions,
			 int totalDfaStates,
			 int canonicalAcceptStates,
			 int shadowFullStates,
			 int contextSensitiveDecisions,
			 int fullContextStates,
			 int acceptStates,
			 int predicatedStates,
			 int predDecisionTreeStates,
			 int contextCacheSize,
			 long ll1TableBytes,
			 long precedenceTableBytes,
			 long estimatedTotalDfaBytes,
			 @NotNull DecisionDfaStats[] decisions)
	{
		this.totalDecisions = totalDecisions;
		this.nonEmptyDecisions = nonEmptyDecisions;
		this.totalDfaStates = totalDfaStates;
		this.canonicalAcceptStates = canonicalAcceptStates;
		this.shadowFullStates = shadowFullStates;
		this.contextSensitiveDecisions = contextSensitiveDecisions;
		this.fullContextStates = fullContextStates;
		this.acceptStates = acceptStates;
		this.predicatedStates = predicatedStates;
		this.predDecisionTreeStates = predDecisionTreeStates;
		this.contextCacheSize = contextCacheSize;
		this.ll1TableBytes = ll1TableBytes;
		this.precedenceTableBytes = precedenceTableBytes;
		this.estimatedTotalDfaBytes = estimatedTotalDfaBytes;
		this.decisions = decisions;
		this.decisionList = Collections.unmodifiableList(Arrays.asList(decisions));
	}

	/**
	 * Collects an immutable {@link DfaStats} snapshot over {@code dfas} and
	 * accompanying ATN cache footprints.
	 *
	 * @param dfas array of decision or mode DFAs, or {@code null}
	 * @param lexer {@code true} for lexer mode DFAs, {@code false} for parser decision DFAs
	 * @param names rule names (parser) or mode names (lexer), or {@code null}
	 * @param contextCacheSize number of entries in {@code ATN.contextCache}
	 * @param ll1TableBytes estimated retained bytes of the dense LL(1) table
	 * @param precedenceTableBytes estimated retained bytes of the precedence LL(1) tables
	 * @return immutable {@link DfaStats} snapshot
	 */
	@NotNull
	public static DfaStats fromDfas(@Nullable DFA[] dfas,
									boolean lexer,
									@Nullable String[] names,
									int contextCacheSize,
									long ll1TableBytes,
									long precedenceTableBytes)
	{
		return DfaStatsCollector.collect(dfas, lexer, names, contextCacheSize, ll1TableBytes, precedenceTableBytes);
	}

	/**
	 * Returns the total number of DFA slots inspected (decisions for parser, modes for lexer).
	 *
	 * @return total decision or mode count
	 */
	public int getTotalDecisions() {
		return totalDecisions;
	}

	/**
	 * Returns the number of decisions/modes containing at least one DFA state.
	 *
	 * @return non-empty decision or mode count
	 */
	public int getNonEmptyDecisions() {
		return nonEmptyDecisions;
	}

	/**
	 * Returns the total materialized states across all inspected DFAs.
	 *
	 * @return total materialized DFA state count
	 */
	public int getTotalDfaStates() {
		return totalDfaStates;
	}

	/**
	 * Returns the total canonical accept flyweight states across all inspected DFAs.
	 *
	 * @return total canonical accept state count
	 */
	public int getCanonicalAcceptStates() {
		return canonicalAcceptStates;
	}

	/**
	 * Returns the total shadow full-context DFA states across all inspected DFAs.
	 *
	 * @return total shadow full-context state count
	 */
	public int getShadowFullStates() {
		return shadowFullStates;
	}

	/**
	 * Returns the number of decisions flagged as context-sensitive.
	 *
	 * @return context-sensitive decision count
	 */
	public int getContextSensitiveDecisions() {
		return contextSensitiveDecisions;
	}

	/**
	 * Returns the total full-context states across all inspected DFAs.
	 *
	 * @return total full-context state count
	 */
	public int getFullContextStates() {
		return fullContextStates;
	}

	/**
	 * Returns the total accepting states across all inspected DFAs.
	 *
	 * @return total accepting state count
	 */
	public int getAcceptStates() {
		return acceptStates;
	}

	/**
	 * Returns the total states carrying semantic predicate evaluation arrays.
	 *
	 * @return total predicated state count
	 */
	public int getPredicatedStates() {
		return predicatedStates;
	}

	/**
	 * Returns the total states backed by compiled predicate decision trees.
	 *
	 * @return total predicate decision-tree state count
	 */
	public int getPredDecisionTreeStates() {
		return predDecisionTreeStates;
	}

	/**
	 * Returns the number of interned {@code PredictionContext} entries in {@code ATN.contextCache}.
	 *
	 * @return context cache entry count
	 */
	public int getContextCacheSize() {
		return contextCacheSize;
	}

	/**
	 * Returns the estimated retained bytes of the dense LL(1) lookup table.
	 *
	 * @return dense LL(1) table footprint in bytes
	 */
	public long getLl1TableBytes() {
		return ll1TableBytes;
	}

	/**
	 * Returns the estimated retained bytes of the static/cached precedence LL(1) tables.
	 *
	 * @return precedence LL(1) table footprint in bytes
	 */
	public long getPrecedenceTableBytes() {
		return precedenceTableBytes;
	}

	/**
	 * Returns the JOL-calibrated total estimated retained heap bytes across DFAs, context cache, and LL(1) tables.
	 *
	 * @return total estimated retained heap bytes
	 */
	public long getEstimatedTotalDfaBytes() {
		return estimatedTotalDfaBytes;
	}

	/**
	 * Returns the unmodifiable per-decision/per-mode statistics list in decision order.
	 *
	 * @return unmodifiable list of per-decision statistics
	 */
	@NotNull
	public List<DecisionDfaStats> getDecisions() {
		return decisionList;
	}

	/**
	 * Returns up to {@code k} decisions ranked by descending {@link DecisionDfaStats#getStateCount()},
	 * breaking ties by descending estimated bytes and ascending decision index.
	 *
	 * @param k maximum number of decisions to return
	 * @return unmodifiable ranked list (empty when {@code k <= 0})
	 */
	@NotNull
	public List<DecisionDfaStats> topDecisionsByStates(int k) {
		return topK(k, BY_STATES_DESC);
	}

	/**
	 * Returns up to {@code k} decisions ranked by descending {@link DecisionDfaStats#getEstimatedBytes()},
	 * breaking ties by descending state count and ascending decision index.
	 *
	 * @param k maximum number of decisions to return
	 * @return unmodifiable ranked list (empty when {@code k <= 0})
	 */
	@NotNull
	public List<DecisionDfaStats> topDecisionsByBytes(int k) {
		return topK(k, BY_BYTES_DESC);
	}

	@NotNull
	private List<DecisionDfaStats> topK(int k, @NotNull Comparator<DecisionDfaStats> comparator) {
		if (k <= 0 || decisions.length == 0) {
			return Collections.emptyList();
		}
		DecisionDfaStats[] copy = decisions.clone();
		Arrays.sort(copy, comparator);
		int limit = Math.min(k, copy.length);
		return Collections.unmodifiableList(Arrays.asList(limit == copy.length ? copy : Arrays.copyOf(copy, limit)));
	}

	/**
	 * Returns a concise human- and log-friendly summary string for telemetry export.
	 *
	 * @return formatted telemetry summary
	 */
	@NotNull
	public String toSummaryString() {
		StringBuilder sb = new StringBuilder(224);
		sb.append("DfaStats{decisions=").append(nonEmptyDecisions).append('/').append(totalDecisions);
		sb.append(", states=").append(totalDfaStates);
		sb.append(", accept=").append(acceptStates);
		sb.append(", fullCtx=").append(fullContextStates);
		sb.append(", ctxSensDecisions=").append(contextSensitiveDecisions);
		sb.append(", pred=").append(predicatedStates);
		sb.append(", predTree=").append(predDecisionTreeStates);
		sb.append(", canonicalAccept=").append(canonicalAcceptStates);
		sb.append(", shadowFull=").append(shadowFullStates);
		sb.append(", ctxCache=").append(contextCacheSize);
		sb.append(", ll1Bytes=").append(ll1TableBytes);
		sb.append(", precBytes=").append(precedenceTableBytes);
		sb.append(", estTotalBytes=").append(estimatedTotalDfaBytes);
		sb.append('}');
		return sb.toString();
	}

	/**
	 * Estimates the retained heap footprint in bytes for a single {@link DFA}
	 * without acquiring locks or mutating state, excluding shared static empty
	 * edge arrays ({@code NG1}).
	 *
	 * @param dfa the DFA to estimate, or {@code null}
	 * @return estimated retained bytes ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public static long estimateBytes(@Nullable DFA dfa) {
		return DfaByteEstimator.estimateDfaBytes(dfa);
	}

	/**
	 * Estimates evictable retained heap bytes strictly for live
	 * {@link DFAState} entries in {@code dfa} (excluding the permanent empty
	 * {@link DFA} shell, returning {@code 0} when empty) ({@code NG1}).
	 *
	 * @param dfa the DFA to estimate, or {@code null}
	 * @return estimated evictable live-state bytes ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public static long estimateLiveStateBytes(@Nullable DFA dfa) {
		return DfaByteEstimator.estimateLiveStateBytes(dfa);
	}

	/**
	 * Returns {@link #toSummaryString()}.
	 *
	 * @return the telemetry summary
	 */
	@Override
	@NotNull
	public String toString() {
		return toSummaryString();
	}
}
