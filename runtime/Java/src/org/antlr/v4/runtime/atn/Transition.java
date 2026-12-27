/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An ATN transition between any two ATN states.  Subclasses define
 *  atom, set, epsilon, action, predicate, rule transitions.
 *
 *  <p>This is a one way link.  It emanates from a state (usually via a list of
 *  transitions) and has a target state.</p>
 *
 *  <p>Since we never have to change the ATN transitions once we construct it,
 *  we can fix these transitions as specific classes. The DFA transitions
 *  on the other hand need to update the labels as it adds transitions to
 *  the states. We'll use the term Edge for the DFA to distinguish them from
 *  ATN transitions.</p>
 */
public abstract class Transition {
	/**
	 * Shared empty array for {@link ATNState#freezeOptimizedTransitions()} when
	 * a state has no optimized transitions. Avoids per-state empty allocations.
	 */
	static final Transition[] EMPTY_ARRAY = new Transition[0];

	/**
	 * Serialization type code for {@link EpsilonTransition}.
	 */
	public static final int EPSILON			= 1;

	/**
	 * Serialization type code for {@link RangeTransition}.
	 */
	public static final int RANGE			= 2;

	/**
	 * Serialization type code for {@link RuleTransition}.
	 */
	public static final int RULE			= 3;

	/**
	 * Serialization type code for {@link PredicateTransition}.
	 */
	public static final int PREDICATE		= 4; // e.g., {isType(input.LT(1))}?

	/**
	 * Serialization type code for {@link AtomTransition}.
	 */
	public static final int ATOM			= 5;

	/**
	 * Serialization type code for {@link ActionTransition}.
	 */
	public static final int ACTION			= 6;

	/**
	 * Serialization type code for {@link SetTransition}.
	 */
	public static final int SET				= 7; // ~(A|B) or ~atom, wildcard, which convert to next 2

	/**
	 * Serialization type code for {@link NotSetTransition}.
	 */
	public static final int NOT_SET			= 8;

	/**
	 * Serialization type code for {@link WildcardTransition}.
	 */
	public static final int WILDCARD		= 9;

	/**
	 * Serialization type code for {@link PrecedencePredicateTransition}.
	 */
	public static final int PRECEDENCE		= 10;


	/**
	 * Names of the serialization type codes, indexed by those codes.
	 * Index 0 is {@code INVALID}.
	 */
	public static final List<String> serializationNames =
		Collections.unmodifiableList(Arrays.asList(
			"INVALID",
			"EPSILON",
			"RANGE",
			"RULE",
			"PREDICATE",
			"ATOM",
			"ACTION",
			"SET",
			"NOT_SET",
			"WILDCARD",
			"PRECEDENCE"
		));

	/**
	 * Serialization type code for each concrete {@link Transition} class.
	 */
	@SuppressWarnings("serial")
	public static final Map<Class<? extends Transition>, Integer> serializationTypes =
		Collections.unmodifiableMap(new HashMap<Class<? extends Transition>, Integer>() {{
			put(EpsilonTransition.class, EPSILON);
			put(RangeTransition.class, RANGE);
			put(RuleTransition.class, RULE);
			put(PredicateTransition.class, PREDICATE);
			put(AtomTransition.class, ATOM);
			put(ActionTransition.class, ACTION);
			put(SetTransition.class, SET);
			put(NotSetTransition.class, NOT_SET);
			put(WildcardTransition.class, WILDCARD);
			put(PrecedencePredicateTransition.class, PRECEDENCE);
		}});

	/** The target of this transition. */
	@NotNull
	public ATNState target;

	/**
	 * Cached {@link #getSerializationType()} and {@link #isEpsilon()} flags.
	 * Every concrete {@link Transition} subclass returns compile-time constants
	 * for both, so reading these package-private fields avoids megamorphic
	 * virtual dispatch inside epsilon-closure and reach loops.
	 */
	final int serializationType;

	/**
	 * Cached {@link #isEpsilon()} value. {@code true} when traversing this
	 * transition does not consume an input symbol.
	 */
	final boolean epsilon;

	/**
	 * Creates a transition to {@code target} and caches
	 * {@link #getSerializationType()} and {@link #isEpsilon()}.
	 *
	 * @param target destination state
	 * @throws NullPointerException if {@code target} is {@code null}
	 */
	protected Transition(@NotNull ATNState target) {
		if (target == null) {
			throw new NullPointerException("target cannot be null.");
		}

		this.target = target;
		this.serializationType = getSerializationType();
		this.epsilon = isEpsilon();
	}

	/**
	 * Returns the serialization type code of this transition.
	 * Concrete subclasses return one of {@link #EPSILON}, {@link #RANGE},
	 * {@link #RULE}, {@link #PREDICATE}, {@link #ATOM}, {@link #ACTION},
	 * {@link #SET}, {@link #NOT_SET}, {@link #WILDCARD}, or {@link #PRECEDENCE}.
	 *
	 * @return the serialization type code
	 */
	public abstract int getSerializationType();

	/**
	 * Determines if the transition is an "epsilon" transition.
	 *
	 * <p>The default implementation returns {@code false}.</p>
	 *
	 * @return {@code true} if traversing this transition in the ATN does not
	 * consume an input symbol; otherwise, {@code false} if traversing this
	 * transition consumes (matches) an input symbol.
	 */
	public boolean isEpsilon() {
		return false;
	}

	/**
	 * Returns the symbol set matched by this transition.
	 * The default implementation matches nothing and returns {@code null}.
	 *
	 * @return the matched symbols, or {@code null} when this transition has no
	 * symbol label
	 */
	@Nullable
	public IntervalSet label() { return null; }

	/**
	 * Returns whether {@code symbol} takes this transition.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest symbol in the vocabulary; used by transitions
	 * whose match is bounded by the vocabulary
	 * @param maxVocabSymbol highest symbol in the vocabulary; used by transitions
	 * whose match is bounded by the vocabulary
	 * @return {@code true} when {@code symbol} takes this transition
	 */
	public abstract boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol);
}
