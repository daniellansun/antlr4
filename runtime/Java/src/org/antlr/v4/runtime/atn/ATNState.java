/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The following images show the relation of states and
 * {@link ATNState#transitions} for various grammar constructs.
 *
 * <ul>
 *
 * <li>Solid edges marked with an &#0949; indicate a required
 * {@link EpsilonTransition}.</li>
 *
 * <li>Dashed edges indicate locations where any transition derived from
 * {@link Transition} might appear.</li>
 *
 * <li>Dashed nodes are place holders for either a sequence of linked
 * {@link BasicState} states or the inclusion of a block representing a nested
 * construct in one of the forms below.</li>
 *
 * <li>Nodes showing multiple outgoing alternatives with a {@code ...} support
 * any number of alternatives (one or more). Nodes without the {@code ...} only
 * support the exact number of alternatives shown in the diagram.</li>
 *
 * </ul>
 *
 * <h2>Basic Blocks</h2>
 *
 * <h3>Rule</h3>
 *
 * <embed src="images/Rule.svg" type="image/svg+xml"/>
 *
 * <h3>Block of 1 or more alternatives</h3>
 *
 * <embed src="images/Block.svg" type="image/svg+xml"/>
 *
 * <h2>Greedy Loops</h2>
 *
 * <h3>Greedy Closure: {@code (...)*}</h3>
 *
 * <embed src="images/ClosureGreedy.svg" type="image/svg+xml"/>
 *
 * <h3>Greedy Positive Closure: {@code (...)+}</h3>
 *
 * <embed src="images/PositiveClosureGreedy.svg" type="image/svg+xml"/>
 *
 * <h3>Greedy Optional: {@code (...)?}</h3>
 *
 * <embed src="images/OptionalGreedy.svg" type="image/svg+xml"/>
 *
 * <h2>Non-Greedy Loops</h2>
 *
 * <h3>Non-Greedy Closure: {@code (...)*?}</h3>
 *
 * <embed src="images/ClosureNonGreedy.svg" type="image/svg+xml"/>
 *
 * <h3>Non-Greedy Positive Closure: {@code (...)+?}</h3>
 *
 * <embed src="images/PositiveClosureNonGreedy.svg" type="image/svg+xml"/>
 *
 * <h3>Non-Greedy Optional: {@code (...)??}</h3>
 *
 * <embed src="images/OptionalNonGreedy.svg" type="image/svg+xml"/>
 */
public abstract class ATNState {
	public static final int INITIAL_NUM_TRANSITIONS = 4;

	// constants for serialization
	public static final int INVALID_TYPE = 0;
	public static final int BASIC = 1;
	public static final int RULE_START = 2;
	public static final int BLOCK_START = 3;
	public static final int PLUS_BLOCK_START = 4;
	public static final int STAR_BLOCK_START = 5;
	public static final int TOKEN_START = 6;
	public static final int RULE_STOP = 7;
	public static final int BLOCK_END = 8;
	public static final int STAR_LOOP_BACK = 9;
	public static final int STAR_LOOP_ENTRY = 10;
	public static final int PLUS_LOOP_BACK = 11;
	public static final int LOOP_END = 12;

	public static final List<String> serializationNames =
		Collections.unmodifiableList(Arrays.asList(
			"INVALID",
			"BASIC",
			"RULE_START",
			"BLOCK_START",
			"PLUS_BLOCK_START",
			"STAR_BLOCK_START",
			"TOKEN_START",
			"RULE_STOP",
			"BLOCK_END",
			"STAR_LOOP_BACK",
			"STAR_LOOP_ENTRY",
			"PLUS_LOOP_BACK",
			"LOOP_END"
		));

	public static final int INVALID_STATE_NUMBER = -1;

    /** Which ATN are we in? */
   	public ATN atn = null;

	public int stateNumber = INVALID_STATE_NUMBER;

	public int ruleIndex; // at runtime, we don't have Rule objects

	public boolean epsilonOnlyTransitions = false;

	/**
	 * Cached {@link #getStateType()} value. All concrete {@link ATNState}
	 * subclasses return a compile-time constant, so reading this package-private
	 * field on hot closure/reach paths avoids megamorphic virtual dispatch.
	 */
	final int stateType = getStateType();

	/** Track the transitions emanating from this ATN state. */
	protected final List<Transition> transitions =
		new ArrayList<>(INITIAL_NUM_TRANSITIONS);

	protected List<Transition> optimizedTransitions = transitions;

	/**
	 * Optional array view of {@link #optimizedTransitions} for the prediction
	 * hot path. Populated by {@link #freezeOptimizedTransitions()} after ATN
	 * construction / deserialization finishes mutating transitions. Cleared
	 * automatically if optimized transitions are mutated again.
	 *
	 * <p>PERF: {@link #getOptimizedTransition(int)} and
	 * {@link #getNumberOfOptimizedTransitions()} prefer this array so epsilon
	 * closure and reach avoid {@link ArrayList#get} / {@link ArrayList#size}
	 * virtual calls and bounds-check overhead on every edge walk.</p>
	 */
	private Transition[] optimizedTransitionsArray;

	/**
	 * When {@link #freezeOptimizedTransitions()} finds exactly one non-epsilon
	 * optimized transition, caches it directly so {@link ReachComputation}
	 * skips array loading and iteration on the dominant single-edge parser
	 * state shape. Cleared on any transition mutation.
	 */
	Transition singleNonEpsilonTransition;

	/**
	 * {@code true} after {@link #freezeOptimizedTransitions()} when this state
	 * has zero non-epsilon optimized transitions (note: {@code inlineSetRules}
	 * can introduce non-epsilon optimized transitions on states whose raw
	 * {@link #epsilonOnlyTransitions} flag is {@code true}). Cleared on any
	 * transition mutation.
	 */
	boolean noNonEpsilonOptimizedTransitions;

	/**
	 * {@code true} after {@link #freezeOptimizedTransitions()} when this state
	 * is not a {@link RuleStopState}, has {@code !epsilonOnlyTransitions}, and
	 * has zero epsilon optimized transitions. Occupies existing boolean padding
	 * (+0 bytes instance size) so {@link EpsilonClosure} exits in O(1) when
	 * {@code !treatEofAsEpsilon}.
	 */
	boolean pureLeaf;

	/**
	 * Lazily populated mode-typed intra-rule {@link ATNStaticSummary.NoPredEpsilonSummary}
	 * (including epoch-bound uncacheable sentinels) cached directly on the state
	 * so {@link EpsilonClosure} avoids array indexing and bounds checks on every
	 * state visit. Validated against {@link ATN#structuralEpoch} and cleared on
	 * local transition mutations.
	 */
	ATNStaticSummary.NoPredEpsilonSummary noPredClosure;

	/**
	 * Frozen optimized-transition array after {@link #freezeOptimizedTransitions()},
	 * else {@code null}. Package-private so reach/closure can hoist the
	 * snapshot once per state.
	 */
	final Transition[] frozenOptimizedTransitions() {
		return optimizedTransitionsArray;
	}

	/** Used to cache lookahead during parsing, not used during construction */
    public volatile IntervalSet nextTokenWithinRule;

	/**
	 * Gets the state number.
	 *
	 * @return the state number
	 */
	public final int getStateNumber() {
		return stateNumber;
	}

	/**
	 * For all states except {@link RuleStopState}, this returns the state
	 * number. Returns -1 for stop states.
	 *
	 * @return -1 for {@link RuleStopState}, otherwise the state number
	 */
	public int getNonStopStateNumber() {
		return getStateNumber();
	}

	@Override
	public int hashCode() { return stateNumber; }

	@Override
	public boolean equals(Object o) {
		// are these states same object?
		if ( o instanceof ATNState ) return stateNumber==((ATNState)o).stateNumber;
		return false;
	}

	public boolean isNonGreedyExitState() {
		return false;
	}

	@Override
	public String toString() {
		return String.valueOf(stateNumber);
	}

	public Transition[] getTransitions() {
		return transitions.toArray(new Transition[0]);
	}

	public int getNumberOfTransitions() {
		return transitions.size();
	}

	public void addTransition(Transition e) {
		addTransition(transitions.size(), e);
	}

	public void addTransition(int index, Transition e) {
		if (transitions.isEmpty()) {
			epsilonOnlyTransitions = e.isEpsilon();
		}
		else if (epsilonOnlyTransitions != e.isEpsilon()) {
			System.err.format(Locale.getDefault(), "ATN state %d has both epsilon and non-epsilon transitions.\n", stateNumber);
			epsilonOnlyTransitions = false;
		}

		transitions.add(index, e);
		invalidateAfterTransitionMutation();
	}

	public Transition transition(int i) {
		return transitions.get(i);
	}

	public void setTransition(int i, Transition e) {
		transitions.set(i, e);
		invalidateAfterTransitionMutation();
	}

	public Transition removeTransition(int index) {
		Transition removed = transitions.remove(index);
		invalidateAfterTransitionMutation();
		return removed;
	}

	private void invalidateAfterTransitionMutation() {
		// When optimizedTransitions still aliases transitions, invalidate any
		// freeze snapshot so hot-path array views cannot miss the edit; otherwise
		// still advance the ATN's structural epoch in O(1).
		if (optimizedTransitions == transitions) {
			invalidateOptimizedSnapshot();
		}
		else {
			ATN owner = atn;
			if (owner != null) {
				owner.invalidateClosureTables();
			}
		}
	}

	public abstract int getStateType();

	public final boolean onlyHasEpsilonTransitions() {
		return epsilonOnlyTransitions;
	}

	public void setRuleIndex(int ruleIndex) { this.ruleIndex = ruleIndex; }

	public boolean isOptimized() {
		return optimizedTransitions != transitions;
	}

	public int getNumberOfOptimizedTransitions() {
		Transition[] arr = optimizedTransitionsArray;
		if (arr != null) {
			return arr.length;
		}
		return optimizedTransitions.size();
	}

	public Transition getOptimizedTransition(int i) {
		Transition[] arr = optimizedTransitionsArray;
		if (arr != null) {
			return arr[i];
		}
		return optimizedTransitions.get(i);
	}

	public void addOptimizedTransition(Transition e) {
		if (!isOptimized()) {
			List<Transition> list = new ArrayList<>();
			list.add(e);
			optimizedTransitions = list;
		}
		else {
			optimizedTransitions.add(e);
		}
		invalidateOptimizedSnapshot();
	}

	public void setOptimizedTransition(int i, Transition e) {
		if (!isOptimized()) {
			throw new IllegalStateException();
		}

		optimizedTransitions.set(i, e);
		invalidateOptimizedSnapshot();
	}

	public void removeOptimizedTransition(int i) {
		if (!isOptimized()) {
			throw new IllegalStateException();
		}

		optimizedTransitions.remove(i);
		invalidateOptimizedSnapshot();
	}

	private void invalidateOptimizedSnapshot() {
		optimizedTransitionsArray = null;
		singleNonEpsilonTransition = null;
		noNonEpsilonOptimizedTransitions = false;
		pureLeaf = false;
		noPredClosure = null;
		ATN owner = atn;
		if (owner != null) {
			owner.invalidateClosureTables();
		}
	}

	/**
	 * Snapshot {@link #optimizedTransitions} into a fixed array for hot-path
	 * reads. Safe to call multiple times. When the list is empty, the snapshot
	 * is the shared {@link Transition#EMPTY_ARRAY}.
	 *
	 * <p>Invoked once per state after ATN deserialization / optimization so
	 * runtime prediction never pays {@link ArrayList} dispatch on transition
	 * walks. Subsequent mutations of optimized transitions (or of
	 * {@link #transitions} while it is still aliased as the optimized list)
	 * invalidate the snapshot automatically.</p>
	 */
	public final void freezeOptimizedTransitions() {
		List<Transition> list = optimizedTransitions;
		int n = list.size();
		if (n == 0) {
			optimizedTransitionsArray = Transition.EMPTY_ARRAY;
			singleNonEpsilonTransition = null;
			noNonEpsilonOptimizedTransitions = true;
			pureLeaf = (stateType != RULE_STOP && !epsilonOnlyTransitions);
			return;
		}
		Transition[] arr = list.toArray(new Transition[n]);
		Transition onlyNonEps = null;
		int nonEpsCount = 0;
		boolean hasEps = false;
		for (int i = 0; i < n; i++) {
			Transition t = arr[i];
			if (!t.epsilon) {
				nonEpsCount++;
				if (nonEpsCount == 1) {
					onlyNonEps = t;
				}
				else {
					onlyNonEps = null;
				}
			}
			else {
				hasEps = true;
			}
		}
		optimizedTransitionsArray = arr;
		singleNonEpsilonTransition = onlyNonEps;
		noNonEpsilonOptimizedTransitions = (nonEpsCount == 0);
		pureLeaf = (stateType != RULE_STOP && !epsilonOnlyTransitions && !hasEps);
	}

}
