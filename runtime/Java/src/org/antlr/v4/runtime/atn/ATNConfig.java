/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.ObjectEqualityComparator;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Represents a location with context in an ATN. The location is identified by
 * the following values:
 *
 * <ul>
 * <li>The current ATN state</li>
 * <li>The predicted alternative</li>
 * <li>The semantic context which must be true for this configuration to be
 * enabled</li>
 * <li>The syntactic context, which is represented as a graph-structured stack
 * whose path(s) lead to the root of the rule invocations leading to this
 * state.</li>
 * </ul>
 *
 * <p>In addition to these values, {@link ATNConfig} stores several properties
 * about paths taken to get to the location which were added over time to help
 * with performance, correctness, and/or debugging.</p>
 *
 * <ul>
 * <li>{@link #getReachesIntoOuterContext()}: Used to ensure semantic predicates
 * are not evaluated in the wrong context.</li>
 * <li>{@link #hasPassedThroughNonGreedyDecision()}: Used for enabling
 * first-match-wins instead of longest-match-wins after crossing a non-greedy
 * decision.</li>
 * <li>{@link #getLexerActionExecutor()}: Used for tracking the lexer action(s)
 * to execute should this instance be selected during lexing.</li>
 * <li>{@link #isPrecedenceFilterSuppressed()}: A state variable for one of the
 * dynamic disambiguation strategies employed by
 * {@link ParserATNSimulator#applyPrecedenceFilter}.</li>
 * </ul>
 *
 * <p>Due to the use of a graph-structured stack, a single {@link ATNConfig} is
 * capable of representing many individual ATN configurations which reached the
 * same location in an ATN by following different paths.</p>
 *
 * <p>PERF: To conserve memory, {@link ATNConfig} is split into several
 * different concrete types. {@link ATNConfig} itself stores the minimum amount
 * of information typically used to define an {@link ATNConfig} instance.
 * Various derived types provide additional storage space for cases where a
 * non-default value is used for some of the object properties. The
 * {@link ATNConfig#create} and {@link ATNConfig#transform} methods
 * automatically select the smallest concrete type capable of representing the
 * unique information for any given {@link ATNConfig}.</p>
 */
public class ATNConfig {
	/**
	 * This field stores the bit mask for implementing the
	 * {@link #isPrecedenceFilterSuppressed} property as a bit within the
	 * existing {@link #altAndOuterContextDepth} field.
	 */
	private static final int SUPPRESS_PRECEDENCE_FILTER = 0x80000000;

	/** The ATN state associated with this configuration */
	@NotNull
	private final ATNState state;

	/**
	 * This is a bit-field currently containing the following values.
	 *
	 * <ul>
	 * <li>0x00FFFFFF: Alternative</li>
	 * <li>0x7F000000: Outer context depth</li>
	 * <li>0x80000000: Suppress precedence filter</li>
	 * </ul>
	 */
	private int altAndOuterContextDepth;

	/** The stack of invoking states leading to the rule/states associated
	 *  with this config.  We track only those contexts pushed during
	 *  execution of the ATN simulator.
	 */
	@NotNull
	private PredictionContext context;

	/**
	 * Creates a config at {@code state} predicting {@code alt} under {@code context}.
	 * Outer-context depth and precedence-filter suppression start clear.
	 * {@code alt} is stored in the low 24 bits.
	 *
	 * @param state ATN location of this configuration
	 * @param alt predicted alternative, or the lexer rule number
	 * @param context syntactic call stack for this configuration
	 */
	protected ATNConfig(@NotNull ATNState state,
						int alt,
						@NotNull PredictionContext context)
	{
		assert (alt & 0xFFFFFF) == alt;
		this.state = state;
		this.altAndOuterContextDepth = alt;
		this.context = context;
	}

	/**
	 * Copies alternative, outer-context depth, and precedence-filter suppression
	 * from {@code c}, and installs {@code state} and {@code context}.
	 *
	 * @param c configuration whose packed alternative word is copied
	 * @param state ATN location of the new configuration
	 * @param context syntactic call stack of the new configuration
	 */
	protected ATNConfig(@NotNull ATNConfig c, @NotNull ATNState state, @NotNull PredictionContext context)
    {
		this.state = state;
		this.altAndOuterContextDepth = c.altAndOuterContextDepth;
		this.context = context;
	}

	/**
	 * Creates a config with {@link SemanticContext#NONE} and no lexer actions.
	 *
	 * @param state ATN location
	 * @param alt predicted alternative
	 * @param context syntactic call stack, or {@code null}
	 * @return the smallest concrete config that stores those values
	 */
	public static ATNConfig create(@NotNull ATNState state, int alt, @Nullable PredictionContext context) {
		return create(state, alt, context, SemanticContext.NONE, null);
	}

	/**
	 * Creates a config with no lexer actions. A non-{@link SemanticContext#NONE} predicate selects {@code SemanticContextATNConfig}.
	 *
	 * @param state ATN location
	 * @param alt predicted alternative
	 * @param context syntactic call stack, or {@code null}
	 * @param semanticContext predicate that must be true for this config
	 * @return the smallest concrete config that stores those values
	 */
	public static ATNConfig create(@NotNull ATNState state, int alt, @Nullable PredictionContext context, @NotNull SemanticContext semanticContext) {
		return create(state, alt, context, semanticContext, null);
	}

	/**
	 * Creates the smallest config for the predicate and lexer actions. {@link SemanticContext#NONE} and a {@code null} executor use {@link ATNConfig}.
	 *
	 * @param state ATN location
	 * @param alt predicted alternative
	 * @param context syntactic call stack, or {@code null}
	 * @param semanticContext predicate that must be true for this config
	 * @param lexerActionExecutor lexer actions if this config is accepted, or {@code null}
	 * @return the smallest concrete config that stores those values
	 */
	public static ATNConfig create(@NotNull ATNState state, int alt, @Nullable PredictionContext context, @NotNull SemanticContext semanticContext, LexerActionExecutor lexerActionExecutor) {
		if (semanticContext != SemanticContext.NONE) {
			if (lexerActionExecutor != null) {
				return new ActionSemanticContextATNConfig(lexerActionExecutor, semanticContext, state, alt, context, false);
			}
			else {
				return new SemanticContextATNConfig(semanticContext, state, alt, context);
			}
		}
		else if (lexerActionExecutor != null) {
			return new ActionATNConfig(lexerActionExecutor, state, alt, context, false);
		}
		else {
			return new ATNConfig(state, alt, context);
		}
	}

	/**
	 * Gets the ATN state associated with this configuration.
	 *
	 * @return the ATN state of this configuration
	 */
	@NotNull
	public final ATNState getState() {
		return state;
	}

	/**
	 * Returns the alternative, or lexer rule, predicted by this configuration.
	 * The value is the low 24 bits of the packed alternative word.
	 *
	 * @return the predicted alternative
	 */
	public final int getAlt() {
		return altAndOuterContextDepth & 0x00FFFFFF;
	}

	/**
	 * Returns the syntactic call stack for this configuration.
	 *
	 * @return the prediction context
	 */
	@NotNull
	public final PredictionContext getContext() {
		return context;
	}

	/**
	 * Replaces the syntactic call stack.
	 *
	 * @param context prediction context to store
	 */
	public void setContext(@NotNull PredictionContext context) {
		this.context = context;
	}

	/**
	 * Replaces {@link #context} with a structurally equal canonical instance
	 * from {@link ATN#getCachedContext}.
	 *
	 * @param canonical context with the same hash code as {@link #getContext()}
	 */
	final void setCanonicalContext(@NotNull PredictionContext canonical) {
		assert canonical.hashCode() == this.context.hashCode();
		this.context = canonical;
	}

	/**
	 * Returns whether closure has stepped into the invoking context.
	 *
	 * @return {@code true} when {@link #getOuterContextDepth()} is not zero
	 */
	public final boolean getReachesIntoOuterContext() {
		return getOuterContextDepth() != 0;
	}

	/**
	 * We cannot execute predicates dependent upon local context unless
	 * we know for sure we are in the correct context. Because there is
	 * no way to do this efficiently, we simply cannot evaluate
	 * dependent predicates unless we are in the rule that initially
	 * invokes the ATN simulator.
	 *
	 * <p>
	 * closure() tracks the depth of how far we dip into the outer context:
	 * depth &gt; 0.  Note that it may not be totally accurate depth since I
	 * don't ever decrement. TODO: make it a boolean then</p>
	 *
	 * @return the saturated outer-context depth, from 0 through 127
	 */
	public final int getOuterContextDepth() {
		return (altAndOuterContextDepth >>> 24) & 0x7F;
	}

	/**
	 * Stores {@code outerContextDepth} in bits 24 through 30. Values below 0
	 * become 0 and values above 127 become 127, so the precedence-filter bit
	 * is left unchanged.
	 *
	 * @param outerContextDepth depth to store
	 */
	public void setOuterContextDepth(int outerContextDepth) {
		assert outerContextDepth >= 0;
		// clamp negative values and saturate at 0x7F so bit 31 (SUPPRESS_PRECEDENCE_FILTER) is never corrupted
		if (outerContextDepth < 0) {
			outerContextDepth = 0;
		}
		else if (outerContextDepth > 0x7F) {
			outerContextDepth = 0x7F;
		}
		this.altAndOuterContextDepth = (outerContextDepth << 24) | (altAndOuterContextDepth & ~0x7F000000);
	}

	/**
	 * Returns lexer actions to execute if this configuration is accepted.
	 * This implementation has none.
	 *
	 * @return {@code null}
	 */
	@Nullable
	public LexerActionExecutor getLexerActionExecutor() {
		return null;
	}

	/**
	 * Returns the predicate that must be true for this configuration.
	 * This implementation returns {@link SemanticContext#NONE}.
	 *
	 * @return {@link SemanticContext#NONE}
	 */
	@NotNull
	public SemanticContext getSemanticContext() {
		return SemanticContext.NONE;
	}

	/**
	 * Returns whether this configuration has crossed a non-greedy decision.
	 * This implementation has not.
	 *
	 * @return {@code false}
	 */
	public boolean hasPassedThroughNonGreedyDecision() {
		return false;
	}

	/**
	 * Returns a config with the same state, context, predicate, and lexer actions. A subclass non-greedy flag is kept only when a lexer-action executor is also present.
	 *
	 * @return the copied configuration
	 */
	@Override
	public final ATNConfig clone() {
		return transform(this.getState(), false);
	}

	/**
	 * Returns a config at {@code state} keeping this context, predicate, and lexer actions. When {@code checkNonGreedy} is true, a non-greedy pass is recorded if this config already has one or {@code state} is a non-greedy {@link DecisionState}.
	 *
	 * @param state ATN location of the result
	 * @param checkNonGreedy whether to record a non-greedy decision on {@code state}
	 * @return the smallest config that stores the result
	 */
	public final ATNConfig transform(@NotNull ATNState state, boolean checkNonGreedy) {
		return transform(state, this.context, this.getSemanticContext(), checkNonGreedy, this.getLexerActionExecutor());
	}

	/**
	 * Returns {@link #transform(ATNState, boolean)} with {@code semanticContext} replacing this config's predicate.
	 *
	 * @param state ATN location of the result
	 * @param semanticContext predicate stored on the result
	 * @param checkNonGreedy whether to record a non-greedy decision on {@code state}
	 * @return the smallest config that stores the result
	 */
	public final ATNConfig transform(@NotNull ATNState state, @NotNull SemanticContext semanticContext, boolean checkNonGreedy) {
		return transform(state, this.context, semanticContext, checkNonGreedy, this.getLexerActionExecutor());
	}

	/**
	 * Returns {@link #transform(ATNState, boolean)} with {@code context} replacing this config's call stack.
	 *
	 * @param state ATN location of the result
	 * @param context call stack stored on the result
	 * @param checkNonGreedy whether to record a non-greedy decision on {@code state}
	 * @return the smallest config that stores the result
	 */
	public final ATNConfig transform(@NotNull ATNState state, @Nullable PredictionContext context, boolean checkNonGreedy) {
		return transform(state, context, this.getSemanticContext(), checkNonGreedy, this.getLexerActionExecutor());
	}

	/**
	 * Returns {@link #transform(ATNState, boolean)} with {@code lexerActionExecutor} replacing this config's lexer actions.
	 *
	 * @param state ATN location of the result
	 * @param lexerActionExecutor lexer actions stored on the result, or {@code null}
	 * @param checkNonGreedy whether to record a non-greedy decision on {@code state}
	 * @return the smallest config that stores the result
	 */
	public final ATNConfig transform(@NotNull ATNState state, LexerActionExecutor lexerActionExecutor, boolean checkNonGreedy) {
		return transform(state, context, this.getSemanticContext(), checkNonGreedy, lexerActionExecutor);
	}

	/**
	 * Package-private parser-only config transitions used by
	 * {@link EpsilonClosure} and {@link ReachComputation}. Parser configs never
	 * carry a {@link LexerActionExecutor} or pass through non-greedy lexer
	 * decisions; keeping these helpers small and lexer-free ensures HotSpot C2
	 * inlines them cleanly into {@code walk} without dragging in
	 * {@link ActionATNConfig}.
	 */
	final ATNConfig transformParser(@NotNull ATNState state) {
		SemanticContext sem = getSemanticContext();
		return sem == SemanticContext.NONE
			? new ATNConfig(this, state, context)
			: new SemanticContextATNConfig(sem, this, state, context);
	}

	final ATNConfig transformParser(@NotNull ATNState state, @Nullable PredictionContext context) {
		SemanticContext sem = getSemanticContext();
		return sem == SemanticContext.NONE
			? new ATNConfig(this, state, context)
			: new SemanticContextATNConfig(sem, this, state, context);
	}

	final ATNConfig transformParser(@NotNull ATNState state, @NotNull SemanticContext semanticContext) {
		return transformParser(state, context, semanticContext);
	}

	final ATNConfig transformParser(@NotNull ATNState state, @Nullable PredictionContext context, @NotNull SemanticContext semanticContext) {
		return semanticContext == SemanticContext.NONE
			? new ATNConfig(this, state, context)
			: new SemanticContextATNConfig(semanticContext, this, state, context);
	}

	private ATNConfig transform(@NotNull ATNState state, @Nullable PredictionContext context, @NotNull SemanticContext semanticContext, boolean checkNonGreedy, LexerActionExecutor lexerActionExecutor) {
		boolean passedThroughNonGreedy = checkNonGreedy && checkNonGreedyDecision(this, state);
		if (semanticContext != SemanticContext.NONE) {
			if (lexerActionExecutor != null || passedThroughNonGreedy) {
				return new ActionSemanticContextATNConfig(lexerActionExecutor, semanticContext, this, state, context, passedThroughNonGreedy);
			}
			else {
				return new SemanticContextATNConfig(semanticContext, this, state, context);
			}
		}
		else if (lexerActionExecutor != null || passedThroughNonGreedy) {
			return new ActionATNConfig(lexerActionExecutor, this, state, context, passedThroughNonGreedy);
		}
		else {
			return new ATNConfig(this, state, context);
		}
	}

	private static boolean checkNonGreedyDecision(ATNConfig source, ATNState target) {
		return source.hasPassedThroughNonGreedyDecision()
			|| target instanceof DecisionState && ((DecisionState)target).nonGreedy;
	}

	/**
	 * Returns a config whose call stack is this stack with {@code context}
	 * appended through {@code contextCache}. The non-greedy flag is not
	 * re-evaluated.
	 *
	 * @param context return state appended above the current call stack
	 * @param contextCache cache that interns the appended context
	 * @return the config with the appended call stack
	 */
	public ATNConfig appendContext(int context, PredictionContextCache contextCache) {
		PredictionContext appendedContext = getContext().appendContext(context, contextCache);
		ATNConfig result = transform(getState(), appendedContext, false);
		return result;
	}

	/**
	 * Returns a config whose call stack is this stack with {@code context}
	 * appended through {@code contextCache}. The non-greedy flag is not
	 * re-evaluated.
	 *
	 * @param context suffix appended above the current call stack
	 * @param contextCache cache that interns the appended context
	 * @return the config with the appended call stack
	 */
	public ATNConfig appendContext(PredictionContext context, PredictionContextCache contextCache) {
		PredictionContext appendedContext = getContext().appendContext(context, contextCache);
		ATNConfig result = transform(getState(), appendedContext, false);
		return result;
	}

	/**
	 * Determines if this {@link ATNConfig} fully contains another
	 * {@link ATNConfig}.
	 *
	 * <p>An ATN configuration represents a position (including context) in an
	 * ATN during parsing. Since {@link ATNConfig} stores the context as a
	 * graph, a single {@link ATNConfig} instance is capable of representing
	 * many ATN configurations which are all in the same "location" but have
	 * different contexts. These {@link ATNConfig} instances are again merged
	 * when they are added to an {@link ATNConfigSet}. This method supports
	 * {@link ATNConfigSet#contains} by evaluating whether a particular
	 * {@link ATNConfig} contains all of the ATN configurations represented by
	 * another {@link ATNConfig}.</p>
	 *
	 * <p>An {@link ATNConfig} <em>a</em> contains another {@link ATNConfig}
	 * <em>b</em> if all of the following conditions are met:</p>
	 *
	 * <ul>
	 * <li>The configurations are in the same state ({@link #getState()})</li>
	 * <li>The configurations predict the same alternative
	 * ({@link #getAlt()})</li>
	 * <li>The semantic context of <em>a</em> implies the semantic context of
	 * <em>b</em> (this method performs a weaker equality check)</li>
	 * <li>Joining the prediction contexts of <em>a</em> and <em>b</em> results
	 * in the prediction context of <em>a</em></li>
	 * </ul>
	 *
	 * <p>This method implements a conservative approximation of containment. As
	 * a result, when this method returns {code true} it is known that parsing
	 * from {@code subconfig} can only recognize a subset of the inputs which
	 * can be recognized starting at the current {@link ATNConfig}. However, due
	 * to the imprecise evaluation of implication for the semantic contexts, no
	 * assumptions can be made about the relationship between the configurations
	 * when this method returns {@code false}.</p>
	 *
	 * @param subconfig The sub configuration.
	 * @return {@code true} if this configuration contains {@code subconfig};
	 * otherwise, {@code false}.
	 */
	public boolean contains(ATNConfig subconfig) {
		if (this.getState().stateNumber != subconfig.getState().stateNumber
			|| this.getAlt() != subconfig.getAlt()) {
			return false;
		}
		SemanticContext s1 = this.getSemanticContext();
		SemanticContext s2 = subconfig.getSemanticContext();
		if (s1 != s2 && !SemanticContext.equalsNonIdentical(s1, s2)) {
			return false;
		}

		PredictionContext left = getContext();
		PredictionContext right = subconfig.getContext();
		PredictionContext[] stack = null;
		int sp = 0;
		while (true) {
			if (left != right) {
				int rSize = right.size();
				if (left.size() < rSize) {
					return false;
				}
				if (right.isEmpty()) {
					if (!left.hasEmpty()) {
						return false;
					}
				}
				else if (rSize == 1) {
					int index = left.findReturnState(right.getReturnState(0));
					if (index < 0) {
						return false;
					}
					left = left.getParent(index);
					right = right.getParent(0);
					continue;
				}
				else {
					if (stack == null) {
						stack = new PredictionContext[Math.max(16, rSize << 2)];
					}
					for (int i = 0; i < rSize; i++) {
						int index = left.findReturnState(right.getReturnState(i));
						if (index < 0) {
							// assumes invokingStates has no duplicate entries
							return false;
						}
						if (sp + 2 > stack.length) {
							stack = Arrays.copyOf(stack, stack.length << 1);
						}
						stack[sp++] = left.getParent(index);
						stack[sp++] = right.getParent(i);
					}
				}
			}
			if (sp == 0) {
				return true;
			}
			right = stack[--sp];
			left = stack[--sp];
		}
	}

	/**
	 * Returns whether the precedence filter must not eliminate this configuration.
	 *
	 * @return {@code true} when the high bit of the packed alternative word is set
	 */
	public final boolean isPrecedenceFilterSuppressed() {
		return (altAndOuterContextDepth & SUPPRESS_PRECEDENCE_FILTER) != 0;
	}

	/**
	 * Sets or clears the precedence-filter suppression bit.
	 *
	 * @param value {@code true} to keep this configuration in the precedence filter
	 */
	public final void setPrecedenceFilterSuppressed(boolean value) {
		if (value) {
			this.altAndOuterContextDepth |= SUPPRESS_PRECEDENCE_FILTER;
		}
		else {
			this.altAndOuterContextDepth &= ~SUPPRESS_PRECEDENCE_FILTER;
		}
	}

	/**
	 * Returns whether {@code o} is an {@link ATNConfig} with the same state, alternative, outer-context reach, precedence suppression, non-greedy flag, contexts, and lexer actions.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o} is an equal {@link ATNConfig}
	 */
    @Override
    public boolean equals(Object o) {
		if (!(o instanceof ATNConfig)) {
			return false;
		}

		return this.equals((ATNConfig)o);
	}

	/**
	 * Compares state number, alternative, outer-context reach, precedence-filter
	 * suppression, the non-greedy flag, prediction context, semantic context,
	 * and lexer-action executor. Contexts and predicates may be equal without
	 * being the same instance.
	 *
	 * @param other configuration to compare, or {@code null}
	 * @return {@code true} when every compared property matches
	 */
	public boolean equals(ATNConfig other) {
		if (this == other) {
			return true;
		}
		else if (other == null) {
			return false;
		}

		if (this.getState().stateNumber != other.getState().stateNumber
			|| this.getAlt() != other.getAlt()
			|| this.getReachesIntoOuterContext() != other.getReachesIntoOuterContext()
			|| this.isPrecedenceFilterSuppressed() != other.isPrecedenceFilterSuppressed()
			|| this.hasPassedThroughNonGreedyDecision() != other.hasPassedThroughNonGreedyDecision()) {
			return false;
		}
		PredictionContext c1 = this.context;
		PredictionContext c2 = other.context;
		if (c1 != c2 && (c1.hashCode() != c2.hashCode() || !c1.equals(c2))) {
			return false;
		}
		SemanticContext s1 = this.getSemanticContext();
		SemanticContext s2 = other.getSemanticContext();
		if (s1 != s2 && !SemanticContext.equalsNonIdentical(s1, s2)) {
			return false;
		}
		return ObjectEqualityComparator.INSTANCE.equals(this.getLexerActionExecutor(), other.getLexerActionExecutor());
	}

	private static final int MURMUR_C1 = 0xCC9E2D51;
	private static final int MURMUR_C2 = 0x1B873593;
	private static final int MURMUR_N = 0xE6546B64;
	private static final int MURMUR_K_ONE = Integer.rotateLeft(MURMUR_C1, 15) * MURMUR_C2;
	private static final int MURMUR_K_SEMANTIC_NONE =
		Integer.rotateLeft(SemanticContext.NONE.hashCode() * MURMUR_C1, 15) * MURMUR_C2;

	private static int murmurStep(int h, int value) {
		int k = Integer.rotateLeft(value * MURMUR_C1, 15) * MURMUR_C2;
		return Integer.rotateLeft(h ^ k, 13) * 5 + MURMUR_N;
	}

	/**
	 * Returns a MurmurHash3 mix of state, alternative, outer-context reach, context, predicate, non-greedy flag, and lexer actions. Zero becomes 1.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		// Bit-exact MurmurHash3 matching the 7-word sequence:
		// (stateNumber, alt, reachesIntoOuterContext?1:0, context, semanticContext,
		//  passedThroughNonGreedyDecision?1:0, lexerActionExecutor) with seed 7.
		int h = murmurStep(7, state.stateNumber);
		int packed = altAndOuterContextDepth;
		h = murmurStep(h, packed & 0x00FFFFFF);
		h = (packed & 0x7F000000) != 0
			? Integer.rotateLeft(h ^ MURMUR_K_ONE, 13) * 5 + MURMUR_N
			: Integer.rotateLeft(h, 13) * 5 + MURMUR_N;
		PredictionContext ctx = this.context;
		h = ctx != null ? murmurStep(h, ctx.hashCode()) : Integer.rotateLeft(h, 13) * 5 + MURMUR_N;

		if (getClass() != ATNConfig.class) {
			return hashCodeSlow(h);
		}
		// Dominant parser config path: SemanticContext.NONE, nonGreedy=false, exec=null.
		h = Integer.rotateLeft(h ^ MURMUR_K_SEMANTIC_NONE, 13) * 5 + MURMUR_N;
		h = Integer.rotateLeft(h, 13) * 5 + MURMUR_N;
		h = Integer.rotateLeft(h, 13) * 5 + MURMUR_N;
		return finishHash(h);
	}

	private int hashCodeSlow(int h) {
		SemanticContext sem = getSemanticContext();
		h = sem == SemanticContext.NONE
			? Integer.rotateLeft(h ^ MURMUR_K_SEMANTIC_NONE, 13) * 5 + MURMUR_N
			: (sem != null ? murmurStep(h, sem.hashCode()) : Integer.rotateLeft(h, 13) * 5 + MURMUR_N);
		h = hasPassedThroughNonGreedyDecision()
			? Integer.rotateLeft(h ^ MURMUR_K_ONE, 13) * 5 + MURMUR_N
			: Integer.rotateLeft(h, 13) * 5 + MURMUR_N;
		LexerActionExecutor exec = getLexerActionExecutor();
		h = exec != null ? murmurStep(h, exec.hashCode()) : Integer.rotateLeft(h, 13) * 5 + MURMUR_N;
		return finishHash(h);
	}

	private static int finishHash(int h) {
		h ^= 28; // 7 * 4
		h ^= h >>> 16;
		h *= 0x85EBCA6B;
		h ^= h >>> 13;
		h *= 0xC2B2AE35;
		h ^= h >>> 16;
		return h == 0 ? 1 : h;
	}

	/**
	 * Returns a graphical representation of the current {@link ATNConfig} in
	 * Graphviz format. The graph can be stored to a <strong>.dot</strong> file
	 * and then rendered to an image using Graphviz.
	 *
	 * @return A Graphviz graph representing the current {@link ATNConfig}.
	 *
	 * @see <a href="https://www.graphviz.org/">Graphviz</a>
	 */
	public String toDotString() {
		StringBuilder builder = new StringBuilder();
		builder.append("digraph G {\n");
		builder.append("rankdir=LR;\n");

		Map<PredictionContext, PredictionContext> visited = new IdentityHashMap<>();
		Deque<PredictionContext> workList = new ArrayDeque<>();
		workList.add(getContext());
		visited.put(getContext(), getContext());
		while (!workList.isEmpty()) {
			PredictionContext current = workList.pop();
			for (int i = 0; i < current.size(); i++) {
				builder.append("  s").append(System.identityHashCode(current));
				builder.append("->");
				builder.append("s").append(System.identityHashCode(current.getParent(i)));
				builder.append("[label=\"").append(current.getReturnState(i)).append("\"];\n");
				if (visited.put(current.getParent(i), current.getParent(i)) == null) {
					workList.push(current.getParent(i));
				}
			}
		}

		builder.append("}\n");
		return builder.toString();
	}

	/**
	 * Returns {@code (state,alt,?)} for each context path, without expanding the call stack.
	 *
	 * @return the configuration text
	 */
	@Override
	public String toString() {
		return toString(null, true, false);
	}

	/**
	 * Returns the configuration text with the call stack expanded when
	 * {@code recog} can name the states.
	 *
	 * @param recog recognizer that supplies rule names, or {@code null}
	 * @param showAlt whether each tuple includes {@link #getAlt()}
	 * @return the configuration text
	 */
	public String toString(@Nullable Recognizer<?, ?> recog, boolean showAlt) {
		return toString(recog, showAlt, true);
	}

	/**
	 * Returns one parenthesized tuple per context path: state, optional alternative, context or {@code ?}, a non-{@link SemanticContext#NONE} predicate, and {@code up=} depth.
	 *
	 * @param recog recognizer that supplies rule names, or {@code null}
	 * @param showAlt whether each tuple includes {@link #getAlt()}
	 * @param showContext whether to expand the call stack; {@code false} prints {@code ?}
	 * @return the configuration text
	 */
	public String toString(@Nullable Recognizer<?, ?> recog, boolean showAlt, boolean showContext) {
		StringBuilder buf = new StringBuilder();
//		if ( state.ruleIndex>=0 ) {
//			if ( recog!=null ) buf.append(recog.getRuleNames()[state.ruleIndex]+":");
//			else buf.append(state.ruleIndex+":");
//		}
		String[] contexts;
		if (showContext) {
			contexts = getContext().toStrings(recog, this.getState().stateNumber);
		}
		else {
			contexts = new String[] { "?" };
		}
		boolean first = true;
		for (String contextDesc : contexts) {
			if ( first ) {
				first = false;
			}
			else {
				buf.append(", ");
			}

			buf.append('(');
			buf.append(getState());
			if ( showAlt ) {
				buf.append(",");
				buf.append(getAlt());
			}
			if ( getContext()!=null ) {
				buf.append(",");
				buf.append(contextDesc);
			}
			if ( getSemanticContext()!=null && getSemanticContext() != SemanticContext.NONE ) {
				buf.append(",");
				buf.append(getSemanticContext());
			}
			if ( getReachesIntoOuterContext() ) {
				buf.append(",up=").append(getOuterContextDepth());
			}
			buf.append(')');
		}
		return buf.toString();
    }

	/**
	 * This class was derived from {@link ATNConfig} purely as a memory
	 * optimization. It allows for the creation of an {@link ATNConfig} with a
	 * non-default semantic context.
	 *
	 * <p>See the {@link ATNConfig} documentation for more information about
	 * conserving memory through the use of several concrete types.</p>
	 */
	private static class SemanticContextATNConfig extends ATNConfig {

		@NotNull
		private final SemanticContext semanticContext;

		/**
		 * Creates a config that stores {@code semanticContext}.
		 *
		 * @param semanticContext predicate required by this configuration
		 * @param state ATN location
		 * @param alt predicted alternative
		 * @param context syntactic call stack, or {@code null}
		 */
		public SemanticContextATNConfig(SemanticContext semanticContext, @NotNull ATNState state, int alt, @Nullable PredictionContext context) {
			super(state, alt, context);
			this.semanticContext = semanticContext;
		}

		/**
		 * Copies the packed alternative word from {@code c} and stores
		 * {@code semanticContext}.
		 *
		 * @param semanticContext predicate required by this configuration
		 * @param c configuration whose alternative word is copied
		 * @param state ATN location
		 * @param context syntactic call stack, or {@code null}
		 */
		public SemanticContextATNConfig(SemanticContext semanticContext, @NotNull ATNConfig c, @NotNull ATNState state, @Nullable PredictionContext context) {
			super(c, state, context);
			this.semanticContext = semanticContext;
		}

		/**
		 * Returns the predicate stored by this configuration.
		 *
		 * @return {@code semanticContext}
		 */
		@Override
		public SemanticContext getSemanticContext() {
			return semanticContext;
		}

	}

	/**
	 * This class was derived from {@link ATNConfig} purely as a memory
	 * optimization. It allows for the creation of an {@link ATNConfig} with a
	 * lexer action or non-greedy decision flag.
	 *
	 * <p>See the {@link ATNConfig} documentation for more information about
	 * conserving memory through the use of several concrete types.</p>
	 */
	private static class ActionATNConfig extends ATNConfig {

		private final LexerActionExecutor lexerActionExecutor;
		private final boolean passedThroughNonGreedyDecision;

		/**
		 * Creates a config that stores lexer actions and the non-greedy flag.
		 *
		 * @param lexerActionExecutor lexer actions, or {@code null}
		 * @param state ATN location
		 * @param alt predicted alternative
		 * @param context syntactic call stack, or {@code null}
		 * @param passedThroughNonGreedyDecision whether a non-greedy decision was crossed
		 */
		public ActionATNConfig(LexerActionExecutor lexerActionExecutor, @NotNull ATNState state, int alt, @Nullable PredictionContext context, boolean passedThroughNonGreedyDecision) {
			super(state, alt, context);
			this.lexerActionExecutor = lexerActionExecutor;
			this.passedThroughNonGreedyDecision = passedThroughNonGreedyDecision;
		}

		/**
		 * Copies the packed alternative word from {@code c}. {@code c} must still
		 * report {@link SemanticContext#NONE}.
		 *
		 * @param lexerActionExecutor lexer actions, or {@code null}
		 * @param c configuration whose alternative word is copied
		 * @param state ATN location
		 * @param context syntactic call stack, or {@code null}
		 * @param passedThroughNonGreedyDecision whether a non-greedy decision was crossed
		 * @throws UnsupportedOperationException if {@code c} has a non-default predicate
		 */
		protected ActionATNConfig(LexerActionExecutor lexerActionExecutor, @NotNull ATNConfig c, @NotNull ATNState state, @Nullable PredictionContext context, boolean passedThroughNonGreedyDecision) {
			super(c, state, context);
			if (c.getSemanticContext() != SemanticContext.NONE) {
				throw new UnsupportedOperationException();
			}

			this.lexerActionExecutor = lexerActionExecutor;
			this.passedThroughNonGreedyDecision = passedThroughNonGreedyDecision;
		}

		/**
		 * Returns the lexer actions stored by this configuration.
		 *
		 * @return the lexer-action executor, or {@code null}
		 */
		@Override
		public LexerActionExecutor getLexerActionExecutor() {
			return lexerActionExecutor;
		}

		/**
		 * Returns whether this configuration has crossed a non-greedy decision.
		 *
		 * @return the flag stored by this configuration
		 */
		@Override
		public boolean hasPassedThroughNonGreedyDecision() {
			return passedThroughNonGreedyDecision;
		}
	}

	/**
	 * This class was derived from {@link SemanticContextATNConfig} purely as a memory
	 * optimization. It allows for the creation of an {@link ATNConfig} with
	 * both a lexer action (or non-greedy flag) and a non-default semantic context.
	 *
	 * <p>See the {@link ATNConfig} documentation for more information about
	 * conserving memory through the use of several concrete types.</p>
	 */
	private static class ActionSemanticContextATNConfig extends SemanticContextATNConfig {

		private final LexerActionExecutor lexerActionExecutor;
		private final boolean passedThroughNonGreedyDecision;

		/**
		 * Creates a config that stores a predicate, lexer actions, and the
		 * non-greedy flag.
		 *
		 * @param lexerActionExecutor lexer actions, or {@code null}
		 * @param semanticContext predicate required by this configuration
		 * @param state ATN location
		 * @param alt predicted alternative
		 * @param context syntactic call stack, or {@code null}
		 * @param passedThroughNonGreedyDecision whether a non-greedy decision was crossed
		 */
		public ActionSemanticContextATNConfig(LexerActionExecutor lexerActionExecutor, @NotNull SemanticContext semanticContext, @NotNull ATNState state, int alt, @Nullable PredictionContext context, boolean passedThroughNonGreedyDecision) {
			super(semanticContext, state, alt, context);
			this.lexerActionExecutor = lexerActionExecutor;
			this.passedThroughNonGreedyDecision = passedThroughNonGreedyDecision;
		}

		/**
		 * Copies the packed alternative word from {@code c} and stores the
		 * predicate, lexer actions, and non-greedy flag.
		 *
		 * @param lexerActionExecutor lexer actions, or {@code null}
		 * @param semanticContext predicate required by this configuration
		 * @param c configuration whose alternative word is copied
		 * @param state ATN location
		 * @param context syntactic call stack, or {@code null}
		 * @param passedThroughNonGreedyDecision whether a non-greedy decision was crossed
		 */
		public ActionSemanticContextATNConfig(LexerActionExecutor lexerActionExecutor, @NotNull SemanticContext semanticContext, @NotNull ATNConfig c, @NotNull ATNState state, @Nullable PredictionContext context, boolean passedThroughNonGreedyDecision) {
			super(semanticContext, c, state, context);
			this.lexerActionExecutor = lexerActionExecutor;
			this.passedThroughNonGreedyDecision = passedThroughNonGreedyDecision;
		}

		/**
		 * Returns the lexer actions stored by this configuration.
		 *
		 * @return the lexer-action executor, or {@code null}
		 */
		@Override
		public LexerActionExecutor getLexerActionExecutor() {
			return lexerActionExecutor;
		}

		/**
		 * Returns whether this configuration has crossed a non-greedy decision.
		 *
		 * @return the flag stored by this configuration
		 */
		@Override
		public boolean hasPassedThroughNonGreedyDecision() {
			return passedThroughNonGreedyDecision;
		}
	}

}
