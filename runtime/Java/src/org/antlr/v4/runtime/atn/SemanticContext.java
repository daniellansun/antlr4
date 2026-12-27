/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** A tree structure used to record the semantic context in which
 *  an ATN configuration is valid.  It's either a single predicate,
 *  a conjunction {@code p1&&p2}, or a sum of products {@code p1||p2}.
 *
 *  <p>I have scoped the {@link AND}, {@link OR}, and {@link Predicate} subclasses of
 *  {@link SemanticContext} within the scope of this outer class.</p>
 */
public abstract class SemanticContext {
	/**
	 * The default {@link SemanticContext}, which is semantically equivalent to
	 * a predicate of the form {@code {true}?}.
	 *
	 * <p>Uses a private stateless {@code None} subclass rather than
	 * {@link Predicate} so initializing {@link SemanticContext} never cycles
	 * through {@link Predicate}'s class initializer.</p>
	 */
	public static final SemanticContext NONE = new None();

	/**
	 * Equality check for two non-identical {@link SemanticContext} references
	 * ({@code a != b}) that short-circuits on {@link #NONE} without virtual
	 * dispatch.
	 */
	static boolean equalsNonIdentical(@Nullable SemanticContext a, @Nullable SemanticContext b) {
		return a != NONE && b != NONE && a != null && a.equals(b);
	}

	/**
	 * Stateless {@link #NONE} singleton avoiding a superclass/subclass
	 * {@code <clinit>} cycle with {@link Predicate} (and zero synthetic
	 * bridge class via its package-private constructor).
	 */
	private static final class None extends SemanticContext {
		// Exact MurmurHash3 value of new Predicate(-1, -1, false), preserving
		// ATNConfig.MURMUR_K_SEMANTIC_NONE without touching MurmurHash in <clinit>.
		private static final int HASH_CODE = 0x1D8713C1;

		None() {
		}

		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			return true;
		}

		@Override
		public int hashCode() {
			return HASH_CODE;
		}

		@Override
		public boolean equals(Object obj) {
			return obj == this;
		}

		@Override
		public String toString() {
			return "{-1:-1}?";
		}
	}

	/**
	 * For context independent predicates, we evaluate them without a local
	 * context (i.e., null context). That way, we can evaluate them without
	 * having to create proper rule-specific context during prediction (as
	 * opposed to the parser, which creates them naturally). In a practical
	 * sense, this avoids a cast exception from RuleContext to myruleContext.
	 *
	 * <p>For context dependent predicates, we must pass in a local context so that
	 * references such as $arg evaluate properly as _localctx.arg. We only
	 * capture context dependent predicates in the context in which we begin
	 * prediction, so we passed in the outer context here in case of context
	 * dependent predicate evaluation.</p>
	 *
	 * @param parser recognizer that evaluates the predicate
	 * @param parserCallStack local context for a context-dependent predicate; unused when the predicate is not context-dependent
	 * @return {@code true} when the predicate accepts the current configuration
	 */
	public abstract <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack);

	/**
	 * Evaluate the precedence predicates for the context and reduce the result.
	 *
	 * @param parser The parser instance.
	 * @param parserCallStack The outer rule invocation context used to resolve precedence.
	 * @return The simplified semantic context after precedence predicates are
	 * evaluated, which will be one of the following values.
	 * <ul>
	 * <li>{@link #NONE}: if the predicate simplifies to {@code true} after
	 * precedence predicates are evaluated.</li>
	 * <li>{@code null}: if the predicate simplifies to {@code false} after
	 * precedence predicates are evaluated.</li>
	 * <li>{@code this}: if the semantic context is not changed as a result of
	 * precedence predicate evaluation.</li>
	 * <li>A non-{@code null} {@link SemanticContext}: the new simplified
	 * semantic context after precedence predicates are evaluated.</li>
	 * </ul>
	 */
	public SemanticContext evalPrecedence(Recognizer<?, ?> parser, RuleContext parserCallStack) {
		return this;
	}

	/**
	 * One semantic predicate, identified by rule and predicate index.
	 */
	public static class Predicate extends SemanticContext {
		/**
		 * Index of the rule that contains the predicate.
		 */
		public final int ruleIndex;
		/**
		 * Index of the predicate within {@link #ruleIndex}.
		 */
		public final int predIndex;
		/**
		 * {@code true} when the predicate reads local context, such as {@code $i}.
		 */
		public final boolean isCtxDependent;  // e.g., $i ref in pred
		final int cachedHashCode;

		/**
		 * Creates the sentinel predicate {@code (-1, -1, false)}.
		 */
		protected Predicate() {
			this(-1, -1, false);
		}

		/**
		 * Creates a predicate and caches its MurmurHash.
		 *
		 * @param ruleIndex index of the rule that contains the predicate
		 * @param predIndex index of the predicate within the rule
		 * @param isCtxDependent {@code true} when evaluation needs {@code parserCallStack}
		 */
		public Predicate(int ruleIndex, int predIndex, boolean isCtxDependent) {
			this.ruleIndex = ruleIndex;
			this.predIndex = predIndex;
			this.isCtxDependent = isCtxDependent;
			int hashCode = MurmurHash.initialize();
			hashCode = MurmurHash.update(hashCode, ruleIndex);
			hashCode = MurmurHash.update(hashCode, predIndex);
			hashCode = MurmurHash.update(hashCode, isCtxDependent ? 1 : 0);
			this.cachedHashCode = MurmurHash.finish(hashCode, 3);
		}

		/**
		 * Calls {@link Recognizer#sempred}. The local context is {@code parserCallStack} only when {@link #isCtxDependent} is true.
		 *
		 * @param parser recognizer whose semantic predicate is invoked
		 * @param parserCallStack local context for a context-dependent predicate
		 * @return the result of {@code sempred}
		 */
		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			RuleContext localctx = isCtxDependent ? parserCallStack : null;
			return parser.sempred(localctx, ruleIndex, predIndex);
		}

		/**
		 * Returns the cached MurmurHash of the rule index, predicate index, and context flag.
		 *
		 * @return the cached hash code
		 */
		@Override
		public int hashCode() {
			return cachedHashCode;
		}

		/**
		 * Returns {@code true} when {@code obj} is a {@link Predicate} with the same indexes and context flag.
		 *
		 * @param obj object to compare
		 * @return {@code true} when the predicates name the same rule predicate
		 */
		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof Predicate)) return false;
			Predicate p = (Predicate) obj;
			return this.ruleIndex == p.ruleIndex &&
				   this.predIndex == p.predIndex &&
				   this.isCtxDependent == p.isCtxDependent;
		}

		/**
		 * Returns {@code {ruleIndex:predIndex}?}.
		 *
		 * @return the predicate text
		 */
		@Override
		public String toString() {
			return "{" + ruleIndex + ":" + predIndex + "}?";
		}
	}

	/**
	 * Precedence predicate {@code precedence >= prec}. Values 0 through 63 are interned.
	 */
	public static class PrecedencePredicate extends SemanticContext implements Comparable<PrecedencePredicate> {
		private static final PrecedencePredicate[] CACHE = new PrecedencePredicate[64];
		static {
			for (int i = 0; i < CACHE.length; i++) {
				CACHE[i] = new PrecedencePredicate(i);
			}
		}

		/**
		 * Precedence compared with the parser's current precedence.
		 */
		public final int precedence;

		/**
		 * Creates a predicate with precedence 0.
		 */
		protected PrecedencePredicate() {
			this.precedence = 0;
		}

		/**
		 * Creates a predicate for {@code precedence >= prec}.
		 *
		 * @param precedence value passed to {@code precpred} as {@code precedence >= prec}
		 */
		public PrecedencePredicate(int precedence) {
			this.precedence = precedence;
		}

		static PrecedencePredicate of(int precedence) {
			return (precedence >= 0 && precedence < CACHE.length)
				? CACHE[precedence]
				: new PrecedencePredicate(precedence);
		}

		/**
		 * Calls {@link Recognizer#precpred} with {@link #precedence}.
		 *
		 * @param parser recognizer whose precedence stack is tested
		 * @param parserCallStack outer context passed to {@code precpred}
		 * @return the result of {@link Recognizer#precpred} for {@link #precedence}
		 */
		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			return parser.precpred(parserCallStack, precedence);
		}

		/**
		 * Reduces this predicate to {@link #NONE} when {@code precpred} accepts it, and to {@code null} when {@code precpred} rejects it.
		 *
		 * @param parser recognizer whose precedence stack is tested
		 * @param parserCallStack outer context passed to {@code precpred}
		 * @return {@link #NONE}, or {@code null} when the predicate is false
		 */
		@Override
		public SemanticContext evalPrecedence(Recognizer<?, ?> parser, RuleContext parserCallStack) {
			if (parser.precpred(parserCallStack, precedence)) {
				return SemanticContext.NONE;
			}
			else {
				return null;
			}
		}

		/**
		 * Compares precedence values.
		 *
		 * @param o other precedence predicate
		 * @return negative, zero, or positive when this precedence is less than, equal to, or greater than {@code o}
		 */
		@Override
		public int compareTo(PrecedencePredicate o) {
			return Integer.compare(precedence, o.precedence);
		}

		/**
		 * Returns {@code 31 + precedence}.
		 *
		 * @return the hash code
		 */
		@Override
		public int hashCode() {
			return 31 + precedence;
		}

		/**
		 * Returns {@code true} when {@code obj} is a {@link PrecedencePredicate} with the same precedence.
		 *
		 * @param obj object to compare
		 * @return {@code true} when the precedences are equal
		 */
		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof PrecedencePredicate)) return false;
			PrecedencePredicate other = (PrecedencePredicate) obj;
			return this.precedence == other.precedence;
		}

		/**
		 * Returns {@code {precedence>=prec}?}.
		 *
		 * @return the predicate text
		 */
		@Override
		// precedence >= _precedenceStack.peek()
		public String toString() {
			return "{" + precedence + ">=prec}?";
		}
	}

	/**
	 * This is the base class for semantic context "operators", which operate on
	 * a collection of semantic context "operands".
	 *
	 * @since 4.3
	 */
	public static abstract class Operator extends SemanticContext {
		/**
		 * Gets the operands for the semantic context operator.
		 *
		 * @return a collection of {@link SemanticContext} operands for the
		 * operator.
		 *
		 * @since 4.3
		 */
		@NotNull
		public abstract Collection<SemanticContext> getOperands();
	}

	/**
	 * A semantic context which is true whenever none of the contained contexts
	 * is false.
	 */
	public static class AND extends Operator {
		private static final int HASH_SEED = AND.class.hashCode();

		@NotNull public final SemanticContext[] opnds;
		private final int cachedHashCode;

		public AND(@NotNull SemanticContext a, @NotNull SemanticContext b) {
			this(mergeOperands(a, b, true));
		}

		AND(@NotNull SemanticContext[] opnds) {
			this.opnds = opnds;
			this.cachedHashCode = opHashCode(HASH_SEED, opnds);
		}

		AND(@NotNull SemanticContext first, @NotNull SemanticContext second, int h1, int h2) {
			this.opnds = new SemanticContext[] { first, second };
			this.cachedHashCode = pairOpHashCode(HASH_SEED, h1, h2);
		}

		@Override
		public Collection<SemanticContext> getOperands() {
			return Arrays.asList(opnds);
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof AND)) return false;
			AND other = (AND) obj;
			return this.cachedHashCode == other.cachedHashCode && Arrays.equals(this.opnds, other.opnds);
		}

		@Override
		public int hashCode() {
			return cachedHashCode;
		}

		/**
		 * {@inheritDoc}
		 *
		 * <p>
		 * The evaluation of predicates by this context is short-circuiting, but
		 * unordered.</p>
		 *
		 * @param parser recognizer passed to each operand
		 * @param parserCallStack local context passed to each operand
		 * @return {@code true} when every operand evaluates to true
		 */
		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			for (SemanticContext opnd : opnds) {
				if (!opnd.eval(parser, parserCallStack)) return false;
			}
			return true;
		}

		@Override
		public SemanticContext evalPrecedence(Recognizer<?, ?> parser, RuleContext parserCallStack) {
			return evalPrecedenceOp(this, this.opnds, parser, parserCallStack, true);
		}

		@Override
		public String toString() {
			return Utils.join(opnds, "&&");
		}
	}

	/**
	 * A semantic context which is true whenever at least one of the contained
	 * contexts is true.
	 */
	public static class OR extends Operator {
		private static final int HASH_SEED = OR.class.hashCode();

		@NotNull public final SemanticContext[] opnds;
		private final int cachedHashCode;

		public OR(@NotNull SemanticContext a, @NotNull SemanticContext b) {
			this(mergeOperands(a, b, false));
		}

		OR(@NotNull SemanticContext[] opnds) {
			this.opnds = opnds;
			this.cachedHashCode = opHashCode(HASH_SEED, opnds);
		}

		OR(@NotNull SemanticContext first, @NotNull SemanticContext second, int h1, int h2) {
			this.opnds = new SemanticContext[] { first, second };
			this.cachedHashCode = pairOpHashCode(HASH_SEED, h1, h2);
		}

		@Override
		public Collection<SemanticContext> getOperands() {
			return Arrays.asList(opnds);
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof OR)) return false;
			OR other = (OR) obj;
			return this.cachedHashCode == other.cachedHashCode && Arrays.equals(this.opnds, other.opnds);
		}

		@Override
		public int hashCode() {
			return cachedHashCode;
		}

		/**
		 * {@inheritDoc}
		 *
		 * <p>
		 * The evaluation of predicates by this context is short-circuiting, but
		 * unordered.</p>
		 *
		 * @param parser recognizer passed to each operand
		 * @param parserCallStack local context passed to each operand
		 * @return {@code true} when any operand evaluates to true
		 */
		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			for (SemanticContext opnd : opnds) {
				if (opnd.eval(parser, parserCallStack)) return true;
			}
			return false;
		}

		@Override
		public SemanticContext evalPrecedence(Recognizer<?, ?> parser, RuleContext parserCallStack) {
			return evalPrecedenceOp(this, this.opnds, parser, parserCallStack, false);
		}

		@Override
		public String toString() {
			return Utils.join(opnds, "||");
		}
	}

	/**
	 * Fast Fibonacci-mixed operator hash consistent across {@link #opHashCode}
	 * and {@link #pairOpHashCode}.
	 */
	static int opHashCode(int seed, SemanticContext[] opnds) {
		int h = seed;
		for (int i = 0; i < opnds.length; i++) {
			SemanticContext op = opnds[i];
			h = (h * 0x9E3779B9) ^ (op != null ? op.hashCode() : 0);
		}
		return h ^ (h >>> 16);
	}

	static int pairOpHashCode(int seed, int h1, int h2) {
		int h = (((seed * 0x9E3779B9) ^ h1) * 0x9E3779B9) ^ h2;
		return h ^ (h >>> 16);
	}

	private static SemanticContext evalPrecedenceOp(SemanticContext self,
													SemanticContext[] arr,
													Recognizer<?, ?> parser,
													RuleContext parserCallStack,
													boolean isAnd)
	{
		final SemanticContext shortCircuit = isAnd ? null : NONE;
		final SemanticContext identity = isAnd ? NONE : null;
		boolean differs = false;
		List<SemanticContext> operands = null;
		for (int i = 0; i < arr.length; i++) {
			SemanticContext context = arr[i];
			SemanticContext evaluated = context.evalPrecedence(parser, parserCallStack);
			if (evaluated == shortCircuit) {
				return shortCircuit;
			}
			if (evaluated != context && !differs) {
				differs = true;
				operands = new ArrayList<>(arr.length);
				for (int j = 0; j < i; j++) {
					operands.add(arr[j]);
				}
			}
			if (differs && evaluated != identity) {
				operands.add(evaluated);
			}
		}

		if (!differs) {
			return self;
		}
		if (operands.isEmpty()) {
			return identity;
		}

		SemanticContext result = operands.get(0);
		for (int i = 1, n = operands.size(); i < n; i++) {
			result = isAnd ? SemanticContext.and(result, operands.get(i)) : SemanticContext.or(result, operands.get(i));
		}
		return result;
	}

	private static SemanticContext andMergeSame(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		if (a instanceof AND && !(b instanceof AND)) {
			SemanticContext[] aOps = ((AND) a).opnds;
			if (containsOperand(aOps, b, true)
				|| (b instanceof OR && isAbsorbedBySet(((OR) b).opnds, aOps, true))) {
				return a;
			}
		}
		else if (b instanceof AND && !(a instanceof AND)) {
			SemanticContext[] bOps = ((AND) b).opnds;
			if (containsOperand(bOps, a, true)
				|| (a instanceof OR && isAbsorbedBySet(((OR) a).opnds, bOps, true))) {
				return b;
			}
		}
		SemanticContext[] merged = mergeOperands(a, b, true);
		return merged.length == 1 ? merged[0] : new AND(merged);
	}

	private static SemanticContext andMergeSlow(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		if (a instanceof AND || b instanceof AND) {
			return andMergeSame(a, b);
		}
		if (a instanceof OR) {
			SemanticContext[] aOps = ((OR) a).opnds;
			if (b instanceof OR) {
				SemanticContext[] bOps = ((OR) b).opnds;
				if (subsumesOpposite(aOps, bOps, true)) {
					return a;
				}
				if (subsumesOpposite(bOps, aOps, true)) {
					return b;
				}
			}
			else if (isAbsorbedBySingle(aOps, b, true)) {
				return b;
			}
		}
		else if (b instanceof OR && isAbsorbedBySingle(((OR) b).opnds, a, true)) {
			return a;
		}
		return makeAndPair(a, b);
	}

	private static SemanticContext orMergeSame(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		if (a instanceof OR && !(b instanceof OR)) {
			SemanticContext[] aOps = ((OR) a).opnds;
			if (containsOperand(aOps, b, false)
				|| (b instanceof AND && isAbsorbedBySet(((AND) b).opnds, aOps, false))) {
				return a;
			}
		}
		else if (b instanceof OR && !(a instanceof OR)) {
			SemanticContext[] bOps = ((OR) b).opnds;
			if (containsOperand(bOps, a, false)
				|| (a instanceof AND && isAbsorbedBySet(((AND) a).opnds, bOps, false))) {
				return b;
			}
		}
		SemanticContext[] merged = mergeOperands(a, b, false);
		return merged.length == 1 ? merged[0] : new OR(merged);
	}

	private static SemanticContext orMergeSlow(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		if (a instanceof OR || b instanceof OR) {
			return orMergeSame(a, b);
		}
		if (a instanceof AND) {
			SemanticContext[] aOps = ((AND) a).opnds;
			if (b instanceof AND) {
				SemanticContext[] bOps = ((AND) b).opnds;
				if (subsumesOpposite(aOps, bOps, false)) {
					return a;
				}
				if (subsumesOpposite(bOps, aOps, false)) {
					return b;
				}
			}
			else if (isAbsorbedBySingle(aOps, b, false)) {
				return b;
			}
		}
		else if (b instanceof AND && isAbsorbedBySingle(((AND) b).opnds, a, false)) {
			return a;
		}
		return makeOrPair(a, b);
	}

	public static SemanticContext and(SemanticContext a, SemanticContext b) {
		if (a == null || a == NONE) return b;
		if (b == null || b == NONE) return a;
		if (a == b) return a;
		if (a instanceof PrecedencePredicate && b instanceof PrecedencePredicate) {
			return ((PrecedencePredicate) a).precedence <= ((PrecedencePredicate) b).precedence ? a : b;
		}
		if (a instanceof Operator || b instanceof Operator) {
			return andMergeSlow(a, b);
		}
		return makeAndPair(a, b);
	}

	private static SemanticContext makeAndPair(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		int ha = a.hashCode();
		int hb = b.hashCode();
		if (ha < hb) {
			return new AND(a, b, ha, hb);
		}
		if (ha > hb) {
			return new AND(b, a, hb, ha);
		}
		return andEqualHash(a, b, ha);
	}

	private static SemanticContext andEqualHash(@NotNull SemanticContext a, @NotNull SemanticContext b, int h) {
		if (a.equals(b)) return a;
		return compareCanonicalEqualHash(a, b) <= 0 ? new AND(a, b, h, h) : new AND(b, a, h, h);
	}

	/**
	 * Returns the disjunction of {@code a} and {@code b}. {@code null} is ignored, {@link #NONE} yields {@link #NONE}, and two precedence predicates keep the greater precedence.
	 * @param a first operand, or {@code null}
	 * @param b second operand, or {@code null}
	 * @return the reduced disjunction
	 * @see ParserATNSimulator#getPredsForAmbigAlts
	 */
	public static SemanticContext or(SemanticContext a, SemanticContext b) {
		if (a == null) return b;
		if (b == null) return a;
		if (a == NONE || b == NONE) return NONE;
		if (a == b) return a;
		if (a instanceof PrecedencePredicate && b instanceof PrecedencePredicate) {
			return ((PrecedencePredicate) a).precedence >= ((PrecedencePredicate) b).precedence ? a : b;
		}
		if (a instanceof Operator || b instanceof Operator) {
			return orMergeSlow(a, b);
		}
		return makeOrPair(a, b);
	}

	private static SemanticContext makeOrPair(@NotNull SemanticContext a, @NotNull SemanticContext b) {
		int ha = a.hashCode();
		int hb = b.hashCode();
		if (ha < hb) {
			return new OR(a, b, ha, hb);
		}
		if (ha > hb) {
			return new OR(b, a, hb, ha);
		}
		return orEqualHash(a, b, ha);
	}

	private static SemanticContext orEqualHash(@NotNull SemanticContext a, @NotNull SemanticContext b, int h) {
		if (a.equals(b)) return a;
		return compareCanonicalEqualHash(a, b) <= 0 ? new OR(a, b, h, h) : new OR(b, a, h, h);
	}

	private static boolean containsOperand(SemanticContext[] opnds, SemanticContext target, boolean isAnd) {
		if (target instanceof PrecedencePredicate) {
			int tp = ((PrecedencePredicate) target).precedence;
			for (int i = 0; i < opnds.length; i++) {
				SemanticContext c = opnds[i];
				if (c instanceof PrecedencePredicate) {
					int cp = ((PrecedencePredicate) c).precedence;
					return isAnd ? cp <= tp : cp >= tp;
				}
			}
			return false;
		}
		int th = target.hashCode();
		for (int i = 0; i < opnds.length; i++) {
			SemanticContext c = opnds[i];
			if (c == target || (!(c instanceof PrecedencePredicate) && c.hashCode() == th && c.equals(target))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAbsorbedBySingle(SemanticContext[] oppOpnds, SemanticContext single, boolean isAnd) {
		if (single instanceof PrecedencePredicate) {
			int sp = ((PrecedencePredicate) single).precedence;
			for (int i = 0; i < oppOpnds.length; i++) {
				SemanticContext c = oppOpnds[i];
				if (c instanceof PrecedencePredicate) {
					int wp = ((PrecedencePredicate) c).precedence;
					return isAnd ? sp <= wp : sp >= wp;
				}
			}
			return false;
		}
		int sh = single.hashCode();
		for (int i = 0; i < oppOpnds.length; i++) {
			SemanticContext c = oppOpnds[i];
			if (c == single || (!(c instanceof PrecedencePredicate) && c.hashCode() == sh && c.equals(single))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAbsorbedBySet(SemanticContext[] oppOpnds, SemanticContext[] outerOpnds, boolean isAnd) {
		for (int i = 0; i < oppOpnds.length; i++) {
			if (containsOperand(outerOpnds, oppOpnds[i], isAnd)) {
				return true;
			}
		}
		return false;
	}

	private static boolean subsumesOpposite(SemanticContext[] keeperOpnds, SemanticContext[] candidateOpnds, boolean isAnd) {
		if (keeperOpnds.length > candidateOpnds.length) {
			return false;
		}
		for (int i = 0; i < keeperOpnds.length; i++) {
			if (!isAbsorbedBySingle(candidateOpnds, keeperOpnds[i], isAnd)) {
				return false;
			}
		}
		return true;
	}

	private static int filterAbsorbed(SemanticContext[] buf, int count, boolean isAnd) {
		long dropMask = 0L;
		boolean[] droppedArr = count > 64 ? new boolean[count] : null;
		boolean anyDropped = false;
		for (int i = 0; i < count; i++) {
			SemanticContext cur = buf[i];
			SemanticContext[] oppOpnds = isAnd
				? (cur instanceof OR ? ((OR) cur).opnds : null)
				: (cur instanceof AND ? ((AND) cur).opnds : null);
			if (oppOpnds == null) {
				continue;
			}
			for (int j = 0; j < count; j++) {
				if (j == i || (droppedArr != null ? droppedArr[j] : ((dropMask & (1L << j)) != 0L))) {
					continue;
				}
				SemanticContext other = buf[j];
				SemanticContext[] otherOpp = isAnd
					? (other instanceof OR ? ((OR) other).opnds : null)
					: (other instanceof AND ? ((AND) other).opnds : null);
				boolean absorbed = (otherOpp == null)
					? isAbsorbedBySingle(oppOpnds, other, isAnd)
					: subsumesOpposite(otherOpp, oppOpnds, isAnd);
				if (absorbed) {
					if (droppedArr != null) {
						droppedArr[i] = true;
					}
					else {
						dropMask |= (1L << i);
					}
					anyDropped = true;
					break;
				}
			}
		}
		if (!anyDropped) {
			return count;
		}
		int kept = 0;
		for (int i = 0; i < count; i++) {
			if (droppedArr != null ? !droppedArr[i] : ((dropMask & (1L << i)) == 0L)) {
				buf[kept++] = buf[i];
			}
		}
		return kept;
	}

	/**
	 * Deduplicates and flattens operands of {@link AND} ({@code isAnd == true})
	 * or {@link OR} ({@code isAnd == false}), folding all
	 * {@link PrecedencePredicate} operands into their min (AND) or max (OR)
	 * and applying lattice absorption ({@code A && (A || B) = A},
	 * {@code A || (A && B) = A}) without allocating {@link java.util.HashSet}
	 * or iterators.
	 */
	private static SemanticContext[] mergeOperands(@NotNull SemanticContext a, @NotNull SemanticContext b, boolean isAnd) {
		final SemanticContext[] aArr = isAnd
			? (a instanceof AND ? ((AND) a).opnds : null)
			: (a instanceof OR ? ((OR) a).opnds : null);
		final SemanticContext[] bArr = isAnd
			? (b instanceof AND ? ((AND) b).opnds : null)
			: (b instanceof OR ? ((OR) b).opnds : null);

		// Common 2-operand leaf fast path: avoids scratch array allocation when distinct.
		if (aArr == null && bArr == null) {
			if (a == b || a.equals(b)) {
				return new SemanticContext[] { a };
			}
			if (a instanceof PrecedencePredicate && b instanceof PrecedencePredicate) {
				PrecedencePredicate pa = (PrecedencePredicate) a;
				PrecedencePredicate pb = (PrecedencePredicate) b;
				return new SemanticContext[] { (isAnd ? pa.precedence <= pb.precedence : pa.precedence >= pb.precedence) ? pa : pb };
			}
			return compareCanonical(a, b) <= 0
				? new SemanticContext[] { a, b }
				: new SemanticContext[] { b, a };
		}

		final int maxLen = (aArr != null ? aArr.length : 1) + (bArr != null ? bArr.length : 1);
		final SemanticContext[] buf = new SemanticContext[maxLen];
		final OpenAddressedHashSet<SemanticContext> seen = maxLen > 16 ? new OpenAddressedHashSet<>(maxLen) : null;
		int count = 0;
		PrecedencePredicate bestPrec = null;
		boolean hasOpposite = false;

		for (int side = 0; side < 2; side++) {
			SemanticContext[] arr = side == 0 ? aArr : bArr;
			int len = arr != null ? arr.length : 1;
			for (int i = 0; i < len; i++) {
				SemanticContext c = arr != null ? arr[i] : (side == 0 ? a : b);
				if (c instanceof PrecedencePredicate) {
					bestPrec = foldPrecedence(bestPrec, (PrecedencePredicate) c, isAnd);
				}
				else if (seen != null ? seen.add(c) : !containsLinear(buf, count, c)) {
					buf[count++] = c;
					if (isAnd ? c instanceof OR : c instanceof AND) {
						hasOpposite = true;
					}
				}
			}
		}

		if (bestPrec != null) {
			buf[count++] = bestPrec;
		}
		if (hasOpposite && count > 1) {
			count = filterAbsorbed(buf, count, isAnd);
		}

		SemanticContext[] result = count == maxLen ? buf : Arrays.copyOf(buf, count);
		sortCanonical(result);
		return result;
	}

	private static PrecedencePredicate foldPrecedence(PrecedencePredicate cur, PrecedencePredicate next, boolean isAnd) {
		if (cur == null) {
			return next;
		}
		return (isAnd ? next.precedence < cur.precedence : next.precedence > cur.precedence) ? next : cur;
	}

	private static boolean containsLinear(SemanticContext[] buf, int count, SemanticContext c) {
		int h = c.hashCode();
		for (int i = 0; i < count; i++) {
			SemanticContext existing = buf[i];
			if (existing == c || (existing.hashCode() == h && existing.equals(c))) {
				return true;
			}
		}
		return false;
	}

	private static void sortCanonical(SemanticContext[] arr) {
		final int n = arr.length;
		if (n <= 1) {
			return;
		}
		if (n == 2) {
			if (compareCanonical(arr[0], arr[1]) > 0) {
				SemanticContext tmp = arr[0];
				arr[0] = arr[1];
				arr[1] = tmp;
			}
			return;
		}
		if (n <= 16) {
			for (int i = 1; i < n; i++) {
				SemanticContext key = arr[i];
				int j = i - 1;
				while (j >= 0 && compareCanonical(arr[j], key) > 0) {
					arr[j + 1] = arr[j];
					j--;
				}
				arr[j + 1] = key;
			}
			return;
		}
		Arrays.sort(arr, CANONICAL_COMPARATOR);
	}

	private static final java.util.Comparator<SemanticContext> CANONICAL_COMPARATOR =
		new java.util.Comparator<SemanticContext>() {
			@Override
			public int compare(SemanticContext x, SemanticContext y) {
				return compareCanonical(x, y);
			}
		};

	private static int compareCanonical(SemanticContext x, SemanticContext y) {
		if (x == y) return 0;
		int cmp = Integer.compare(x.hashCode(), y.hashCode());
		return cmp != 0 ? cmp : compareCanonicalEqualHash(x, y);
	}

	private static int compareCanonicalEqualHash(SemanticContext x, SemanticContext y) {
		int rx = kindRank(x);
		int ry = kindRank(y);
		if (rx != ry) return Integer.compare(rx, ry);
		if (x instanceof Predicate) {
			Predicate px = (Predicate) x;
			Predicate py = (Predicate) y;
			int cmp = Integer.compare(px.ruleIndex, py.ruleIndex);
			if (cmp != 0) return cmp;
			cmp = Integer.compare(px.predIndex, py.predIndex);
			if (cmp != 0) return cmp;
			return Boolean.compare(px.isCtxDependent, py.isCtxDependent);
		}
		if (x instanceof PrecedencePredicate) {
			return Integer.compare(((PrecedencePredicate) x).precedence, ((PrecedencePredicate) y).precedence);
		}
		if (x instanceof AND) {
			return compareArrays(((AND) x).opnds, ((AND) y).opnds);
		}
		if (x instanceof OR) {
			return compareArrays(((OR) x).opnds, ((OR) y).opnds);
		}
		return x.getClass().getName().compareTo(y.getClass().getName());
	}

	private static int compareArrays(SemanticContext[] a, SemanticContext[] b) {
		int len = Math.min(a.length, b.length);
		for (int i = 0; i < len; i++) {
			int cmp = compareCanonical(a[i], b[i]);
			if (cmp != 0) return cmp;
		}
		return Integer.compare(a.length, b.length);
	}

	private static int kindRank(SemanticContext c) {
		if (c instanceof Predicate) return 0;
		if (c instanceof PrecedencePredicate) return 1;
		if (c instanceof AND) return 2;
		if (c instanceof OR) return 3;
		return 4;
	}
}
