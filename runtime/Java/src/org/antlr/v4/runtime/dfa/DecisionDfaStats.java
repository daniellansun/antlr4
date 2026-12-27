/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Immutable per-decision (or per-lexer-mode) DFA telemetry snapshot produced by
 * {@link DfaStats}.
 *
 * <p>Collected strictly on demand via lock-free traversal of existing DFA state
 * tables with zero parse-thread overhead.</p>
 *
 * @since 4.13.2.24
 */
public final class DecisionDfaStats {
	private final int decision;
	@Nullable
	private final String name;
	private final boolean precedenceDfa;
	private final boolean contextSensitive;
	private final int stateCount;
	private final int canonicalAcceptStates;
	private final int shadowFullStates;
	private final int fullContextStates;
	private final int acceptStates;
	private final int predicatedStates;
	private final int predDecisionTreeStates;
	private final long estimatedBytes;

	/**
	 * Stores one decision or lexer-mode snapshot.
	 *
	 * @param decision zero-based decision index, or lexer mode index
	 * @param name rule or mode name, or {@code null} when unavailable
	 * @param precedenceDfa {@code true} when this DFA is a precedence DFA
	 * @param contextSensitive {@code true} when any state is context sensitive
	 * @param stateCount number of states in the DFA
	 * @param canonicalAcceptStates number of canonical accept flyweight states
	 * @param shadowFullStates number of shadow full-context states
	 * @param fullContextStates number of full-context states
	 * @param acceptStates number of accept states
	 * @param predicatedStates number of states with predicates
	 * @param predDecisionTreeStates number of states backed by a predicate
	 * decision tree
	 * @param estimatedBytes estimated retained heap size in bytes
	 */
	DecisionDfaStats(int decision,
					 @Nullable String name,
					 boolean precedenceDfa,
					 boolean contextSensitive,
					 int stateCount,
					 int canonicalAcceptStates,
					 int shadowFullStates,
					 int fullContextStates,
					 int acceptStates,
					 int predicatedStates,
					 int predDecisionTreeStates,
					 long estimatedBytes)
	{
		this.decision = decision;
		this.name = name;
		this.precedenceDfa = precedenceDfa;
		this.contextSensitive = contextSensitive;
		this.stateCount = stateCount;
		this.canonicalAcceptStates = canonicalAcceptStates;
		this.shadowFullStates = shadowFullStates;
		this.fullContextStates = fullContextStates;
		this.acceptStates = acceptStates;
		this.predicatedStates = predicatedStates;
		this.predDecisionTreeStates = predDecisionTreeStates;
		this.estimatedBytes = estimatedBytes;
	}

	/**
	 * Returns the decision index (parser ATN) or mode index (lexer ATN).
	 *
	 * @return zero-based decision or mode index
	 */
	public int getDecision() {
		return decision;
	}

	/**
	 * Returns the associated rule name (parser) or mode name (lexer).
	 *
	 * @return rule or mode name, or {@code null} if unavailable
	 */
	@Nullable
	public String getName() {
		return name;
	}

	/**
	 * Returns whether this decision is a left-recursive precedence DFA.
	 *
	 * @return {@code true} iff this decision is a precedence DFA
	 */
	public boolean isPrecedenceDfa() {
		return precedenceDfa;
	}

	/**
	 * Returns whether this DFA has recorded full-context sensitivity.
	 *
	 * @return {@code true} iff this DFA is context-sensitive
	 */
	public boolean isContextSensitive() {
		return contextSensitive;
	}

	/**
	 * Returns the number of materialized states currently stored in {@link DFA#states}.
	 *
	 * @return materialized state count
	 */
	public int getStateCount() {
		return stateCount;
	}

	/**
	 * Returns the number of canonical accept flyweight states for this decision.
	 *
	 * @return canonical accept state count
	 */
	public int getCanonicalAcceptStates() {
		return canonicalAcceptStates;
	}

	/**
	 * Returns the number of shadow full-context DFA states for this decision.
	 *
	 * @return shadow full-context state count
	 */
	public int getShadowFullStates() {
		return shadowFullStates;
	}

	/**
	 * Returns the number of states in {@link DFA#states} flagged as full-context states.
	 *
	 * @return full-context state count
	 */
	public int getFullContextStates() {
		return fullContextStates;
	}

	/**
	 * Returns the number of accepting states in {@link DFA#states}.
	 *
	 * @return accepting state count
	 */
	public int getAcceptStates() {
		return acceptStates;
	}

	/**
	 * Returns the number of states in {@link DFA#states} carrying semantic predicate arrays.
	 *
	 * @return predicated state count
	 */
	public int getPredicatedStates() {
		return predicatedStates;
	}

	/**
	 * Returns the number of states in {@link DFA#states} backed by a compiled predicate decision tree.
	 *
	 * @return predicate decision-tree state count
	 */
	public int getPredDecisionTreeStates() {
		return predDecisionTreeStates;
	}

	/**
	 * Returns the JOL-calibrated estimated retained heap footprint for this DFA.
	 *
	 * @return estimated retained heap footprint in bytes
	 */
	public long getEstimatedBytes() {
		return estimatedBytes;
	}

	/**
	 * Returns the decision index, the optional name, and the state, accept,
	 * full-context, predicate, and estimated-byte counts.
	 *
	 * @return a single-line summary of this snapshot
	 */
	@Override
	@NotNull
	public String toString() {
		StringBuilder sb = new StringBuilder(96);
		sb.append("decision=").append(decision);
		if (name != null) {
			sb.append('(').append(name).append(')');
		}
		sb.append(" states=").append(stateCount);
		sb.append(" accept=").append(acceptStates);
		sb.append(" fullCtx=").append(fullContextStates);
		sb.append(" pred=").append(predicatedStates);
		sb.append(" estBytes=").append(estimatedBytes);
		return sb.toString();
	}
}
