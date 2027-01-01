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
 * Base class for states in an {@link ATN}.
 *
 * <p>The following summaries describe the relation of states and
 * {@link ATNState#transitions} for various grammar constructs, where
 * {@code ->} denotes a required {@link EpsilonTransition} and
 * {@code ...} denotes a sequence of linked {@link BasicState} states or a
 * nested construct built from {@link Transition} edges.</p>
 *
 * <h2>Basic Blocks</h2>
 *
 * <h3>Rule</h3>
 * <p>{@link RuleStartState} connects via an {@link EpsilonTransition} to the
 * rule body, which leads to {@link RuleStopState}.</p>
 *
 * <h3>Block of 1 or more alternatives</h3>
 * <p>{@link BasicBlockStartState} has one outgoing {@link EpsilonTransition}
 * per alternative ({@code alt 1} through {@code alt n}); each alternative body
 * leads to {@link BlockEndState}, which exits via an
 * {@link EpsilonTransition}.</p>
 *
 * <h2>Greedy Loops</h2>
 *
 * <h3>Greedy Closure: {@code (...)*}</h3>
 * <p>{@link StarLoopEntryState} has two outgoing {@link EpsilonTransition}s:
 * {@code alt 1} enters {@link StarBlockStartState} (one epsilon branch per
 * alternative leading to {@link BlockEndState}, which transitions via
 * {@link StarLoopbackState} back to {@link StarLoopEntryState}), and
 * {@code alt 2} exits to {@link LoopEndState}.</p>
 *
 * <h3>Greedy Positive Closure: {@code (...)+}</h3>
 * <p>{@link PlusBlockStartState} branches via {@link EpsilonTransition}s to
 * each alternative body leading to {@link BlockEndState} and then
 * {@link PlusLoopbackState}, whose {@code alt 1} loops back to
 * {@link PlusBlockStartState} and whose {@code alt 2} exits to
 * {@link LoopEndState}.</p>
 *
 * <h3>Greedy Optional: {@code (...)?}</h3>
 * <p>{@link BasicBlockStartState} has two outgoing {@link EpsilonTransition}s:
 * {@code alt 1} enters the optional body (leading to {@link BlockEndState})
 * and {@code alt 2} bypasses directly to {@link BlockEndState}.</p>
 *
 * <h2>Non-Greedy Loops</h2>
 *
 * <h3>Non-Greedy Closure: {@code (...)*?}</h3>
 * <p>Same state topology as greedy closure, except {@link StarLoopEntryState}
 * prefers exit on {@code alt 1} (to {@link LoopEndState}) and enters
 * {@link StarBlockStartState} on {@code alt 2}.</p>
 *
 * <h3>Non-Greedy Positive Closure: {@code (...)+?}</h3>
 * <p>Same state topology as greedy positive closure, except
 * {@link PlusLoopbackState} prefers exit on {@code alt 1} (to
 * {@link LoopEndState}) and loops back to {@link PlusBlockStartState} on
 * {@code alt 2}.</p>
 *
 * <h3>Non-Greedy Optional: {@code (...)??}</h3>
 * <p>Same state topology as greedy optional, except
 * {@link BasicBlockStartState} prefers the bypass to {@link BlockEndState} on
 * {@code alt 1} and enters the optional body on {@code alt 2}.</p>
 */
public abstract class ATNState {
	/**
	 * Initial capacity of {@link #transitions}.
	 */
	public static final int INITIAL_NUM_TRANSITIONS = 4;

	/**
	 * Serialization state kind {@code 0}. Not a real ATN state.
	 */
	public static final int INVALID_TYPE = 0;

	/**
	 * Serialization state kind of {@link BasicState}.
	 */
	public static final int BASIC = 1;

	/**
	 * Serialization state kind of {@link RuleStartState}.
	 */
	public static final int RULE_START = 2;

	/**
	 * Serialization state kind of {@link BasicBlockStartState}.
	 */
	public static final int BLOCK_START = 3;

	/**
	 * Serialization state kind of {@link PlusBlockStartState}.
	 */
	public static final int PLUS_BLOCK_START = 4;

	/**
	 * Serialization state kind of {@link StarBlockStartState}.
	 */
	public static final int STAR_BLOCK_START = 5;

	/**
	 * Serialization state kind of {@link TokensStartState}.
	 */
	public static final int TOKEN_START = 6;

	/**
	 * Serialization state kind of {@link RuleStopState}.
	 */
	public static final int RULE_STOP = 7;

	/**
	 * Serialization state kind of {@link BlockEndState}.
	 */
	public static final int BLOCK_END = 8;

	/**
	 * Serialization state kind of {@link StarLoopbackState}.
	 */
	public static final int STAR_LOOP_BACK = 9;

	/**
	 * Serialization state kind of {@link StarLoopEntryState}.
	 */
	public static final int STAR_LOOP_ENTRY = 10;

	/**
	 * Serialization state kind of {@link PlusLoopbackState}.
	 */
	public static final int PLUS_LOOP_BACK = 11;

	/**
	 * Serialization state kind of {@link LoopEndState}.
	 */
	public static final int LOOP_END = 12;

	/**
	 * Names of the serialization state kinds, indexed by those kinds.
	 * Index 0 is {@code INVALID}.
	 */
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

	/**
	 * State number used before {@link ATN#addState(ATNState)} assigns one.
	 */
	public static final int INVALID_STATE_NUMBER = -1;

	/**
	 * ATN that contains this state, or {@code null} before the state is added.
	 */
   	public ATN atn = null;

	/**
	 * Index of this state in {@link ATN#states}, or {@link #INVALID_STATE_NUMBER}
	 * before the state is added.
	 */
	public int stateNumber = INVALID_STATE_NUMBER;

	/**
	 * Index of the rule that contains this state. No rule object is available
	 * at runtime.
	 */
	public int ruleIndex; // at runtime, we don't have Rule objects

	/**
	 * {@code true} while every transition added to this state is an epsilon
	 * transition. Cleared when an epsilon and a non-epsilon transition are mixed.
	 */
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

	/**
	 * Transitions walked by prediction. Aliases {@link #transitions} until
	 * optimized edges are installed.
	 */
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
	 *
	 * @return the frozen array, or {@code null} when this state has not been
	 * frozen since the last mutation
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

	/**
	 * Returns {@link #stateNumber}.
	 *
	 * @return the state number, which may be {@link #INVALID_STATE_NUMBER}
	 */
	@Override
	public int hashCode() { return stateNumber; }

	/**
	 * Compares state numbers. Two {@link ATNState} instances are equal when
	 * their {@link #stateNumber} values are equal, even if they are not the
	 * same object.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o} is an {@link ATNState} with the same
	 * state number
	 */
	@Override
	public boolean equals(Object o) {
		// are these states same object?
		if ( o instanceof ATNState ) return stateNumber==((ATNState)o).stateNumber;
		return false;
	}

	/**
	 * Returns whether this state is a non-greedy exit. This implementation
	 * returns {@code false}.
	 *
	 * @return {@code false}
	 */
	public boolean isNonGreedyExitState() {
		return false;
	}

	/**
	 * Returns the decimal text of {@link #stateNumber}.
	 *
	 * @return the state number text
	 */
	@Override
	public String toString() {
		return String.valueOf(stateNumber);
	}

	/**
	 * Returns a copy of {@link #transitions}.
	 *
	 * @return a new array containing the transitions in list order
	 */
	public Transition[] getTransitions() {
		return transitions.toArray(new Transition[0]);
	}

	/**
	 * Returns the number of transitions in {@link #transitions}.
	 *
	 * @return {@code transitions.size()}
	 */
	public int getNumberOfTransitions() {
		return transitions.size();
	}

	/**
	 * Appends {@code e} to {@link #transitions}.
	 *
	 * @param e transition to add
	 */
	public void addTransition(Transition e) {
		addTransition(transitions.size(), e);
	}

	/**
	 * Inserts {@code e} at {@code index}. The first transition sets
	 * {@link #epsilonOnlyTransitions} from {@link Transition#isEpsilon()}.
	 * A later transition of the other kind clears that flag and reports the
	 * mixture on the standard error stream. Mutations invalidate a frozen
	 * optimized snapshot when the optimized list still aliases
	 * {@link #transitions}.
	 *
	 * @param index insertion index in {@link #transitions}
	 * @param e transition to insert
	 */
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

	/**
	 * Returns the transition at {@code i} in {@link #transitions}.
	 *
	 * @param i index in {@link #transitions}
	 * @return the transition at that index
	 */
	public Transition transition(int i) {
		return transitions.get(i);
	}

	/**
	 * Replaces the transition at {@code i} and invalidates a frozen optimized
	 * snapshot when the optimized list still aliases {@link #transitions}.
	 *
	 * @param i index in {@link #transitions}
	 * @param e replacement transition
	 */
	public void setTransition(int i, Transition e) {
		transitions.set(i, e);
		invalidateAfterTransitionMutation();
	}

	/**
	 * Removes and returns the transition at {@code index}. Invalidates a frozen
	 * optimized snapshot when the optimized list still aliases
	 * {@link #transitions}.
	 *
	 * @param index index in {@link #transitions}
	 * @return the removed transition
	 */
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

	/**
	 * Returns the serialization state kind implemented by this state.
	 * Concrete subclasses return one of the kind constants, such as
	 * {@link #BASIC} or {@link #RULE_STOP}.
	 *
	 * @return the state kind constant for this state
	 */
	public abstract int getStateType();

	/**
	 * Returns {@link #epsilonOnlyTransitions}.
	 *
	 * @return {@code true} when every transition added so far is an epsilon
	 * transition
	 */
	public final boolean onlyHasEpsilonTransitions() {
		return epsilonOnlyTransitions;
	}

	/**
	 * Sets {@link #ruleIndex}.
	 *
	 * @param ruleIndex index of the rule that contains this state
	 */
	public void setRuleIndex(int ruleIndex) { this.ruleIndex = ruleIndex; }

	/**
	 * Returns whether prediction walks a list other than {@link #transitions}.
	 *
	 * @return {@code true} when {@link #optimizedTransitions} is not the same
	 * list as {@link #transitions}
	 */
	public boolean isOptimized() {
		return optimizedTransitions != transitions;
	}

	/**
	 * Returns the number of optimized transitions. Uses the frozen array when
	 * {@link #freezeOptimizedTransitions()} has published one.
	 *
	 * @return the frozen array length, or {@code optimizedTransitions.size()}
	 * when no frozen array is present
	 */
	public int getNumberOfOptimizedTransitions() {
		Transition[] arr = optimizedTransitionsArray;
		if (arr != null) {
			return arr.length;
		}
		return optimizedTransitions.size();
	}

	/**
	 * Returns the optimized transition at {@code i}. Uses the frozen array when
	 * one is present.
	 *
	 * @param i index in the optimized transitions
	 * @return the transition at that index
	 */
	public Transition getOptimizedTransition(int i) {
		Transition[] arr = optimizedTransitionsArray;
		if (arr != null) {
			return arr[i];
		}
		return optimizedTransitions.get(i);
	}

	/**
	 * Adds an optimized transition. The first call replaces the alias of
	 * {@link #transitions} with a new list containing only {@code e}. Later
	 * calls append. Either call clears the frozen snapshot.
	 *
	 * @param e optimized transition to add
	 */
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

	/**
	 * Replaces the optimized transition at {@code i} and clears the frozen
	 * snapshot.
	 *
	 * @param i index in {@link #optimizedTransitions}
	 * @param e replacement transition
	 * @throws IllegalStateException if this state has no optimized list distinct
	 * from {@link #transitions}
	 */
	public void setOptimizedTransition(int i, Transition e) {
		if (!isOptimized()) {
			throw new IllegalStateException();
		}

		optimizedTransitions.set(i, e);
		invalidateOptimizedSnapshot();
	}

	/**
	 * Removes the optimized transition at {@code i} and clears the frozen
	 * snapshot.
	 *
	 * @param i index in {@link #optimizedTransitions}
	 * @throws IllegalStateException if this state has no optimized list distinct
	 * from {@link #transitions}
	 */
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
