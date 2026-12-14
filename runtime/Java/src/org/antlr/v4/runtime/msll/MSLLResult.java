/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable result of an interactive {@link MSLLParserInterpreter} parse,
 * containing surviving parse trees in greedy-first declaration order, optional
 * post-parse {@link org.antlr.v4.runtime.tree.PureSemanticSpec} values,
 * {@link ConflictDeathTrace} diagnostics, truncation status, and arena
 * telemetry.
 *
 * @param <V> semantic value type (or {@link Void} when parsing without a spec)
 * @since 4.13.2.21
 */
public final class MSLLResult<V> {
	@NotNull
	private final List<ParserRuleContext> trees;
	@NotNull
	private final List<V> values;
	@NotNull
	private final List<ConflictDeathTrace> conflictDeathTraces;
	private final int maxActiveStacks;
	private final int totalForks;
	private final int arenaEventCount;
	private final boolean truncated;
	private final boolean inputExhausted;

	/** Creates a non-truncated {@link MSLLResult} deriving {@code inputExhausted} from whether trees completed. */
	public MSLLResult(@NotNull List<ParserRuleContext> trees,
					  @NotNull List<V> values,
					  @NotNull List<ConflictDeathTrace> conflictDeathTraces,
					  int maxActiveStacks,
					  int totalForks,
					  int arenaEventCount)
	{
		this(trees, values, conflictDeathTraces, maxActiveStacks, totalForks, arenaEventCount, false);
	}

	/** Creates an {@link MSLLResult} deriving {@code inputExhausted} from {@code !trees.isEmpty()}. */
	public MSLLResult(@NotNull List<ParserRuleContext> trees,
					  @NotNull List<V> values,
					  @NotNull List<ConflictDeathTrace> conflictDeathTraces,
					  int maxActiveStacks,
					  int totalForks,
					  int arenaEventCount,
					  boolean truncated)
	{
		this(trees, values, conflictDeathTraces, maxActiveStacks, totalForks, arenaEventCount,
			 truncated, !trees.isEmpty());
	}

	/** Creates an {@link MSLLResult} capturing parse trees, values, death traces, telemetry, and completion flags. */
	public MSLLResult(@NotNull List<ParserRuleContext> trees,
					  @NotNull List<V> values,
					  @NotNull List<ConflictDeathTrace> conflictDeathTraces,
					  int maxActiveStacks,
					  int totalForks,
					  int arenaEventCount,
					  boolean truncated,
					  boolean inputExhausted)
	{
		this.trees = Collections.unmodifiableList(trees);
		this.values = Collections.unmodifiableList(values);
		this.conflictDeathTraces = Collections.unmodifiableList(conflictDeathTraces);
		this.maxActiveStacks = maxActiveStacks;
		this.totalForks = totalForks;
		this.arenaEventCount = arenaEventCount;
		this.truncated = truncated;
		this.inputExhausted = inputExhausted;
	}

	/**
	 * Returns {@code true} iff parsing was not truncated by {@code maxActiveStacks},
	 * the start rule reduced with {@code LT(1)} at {@link org.antlr.v4.runtime.Token#EOF},
	 * and at least one surviving parse tree completed (and passed post-parse
	 * {@code PureSemanticSpec} validation when supplied).
	 *
	 * <p>Success requires input exhaustion to {@code EOF}; it does not require
	 * the grammar to contain an explicit {@code EOF} alternative.</p>
	 */
	public boolean isSuccess() {
		return !truncated && inputExhausted && !trees.isEmpty();
	}

	/**
	 * Returns {@code true} iff parsing reached {@link org.antlr.v4.runtime.Token#EOF}
	 * at the completion of the start rule.
	 */
	public boolean isInputExhausted() {
		return inputExhausted;
	}

	/**
	 * Returns {@code true} iff the active-stack cap dropped at least one
	 * alternative during this parse. When {@code true}, {@link #isSuccess()} is
	 * always {@code false} and {@link #isAmbiguous()} is not authoritative,
	 * though any completed trees remain available via {@link #getTrees()} for
	 * debugging.
	 */
	public boolean isTruncated() {
		return truncated;
	}

	/**
	 * Returns {@code true} iff two or more distinct parse trees survived.
	 * Not authoritative when {@link #isTruncated()} is {@code true}.
	 */
	public boolean isAmbiguous() {
		return trees.size() > 1;
	}

	/** Surviving parse trees in greedy-first grammar declaration order. */
	@NotNull
	public List<ParserRuleContext> getTrees() {
		return trees;
	}

	/** Evaluated semantic values aligned with {@link #getTrees()} when evaluated with a {@code PureSemanticSpec}. */
	@NotNull
	public List<V> getValues() {
		return values;
	}

	/** Recorded failure traces in encounter order (never reordered), including unforked root failures. */
	@NotNull
	public List<ConflictDeathTrace> getConflictDeathTraces() {
		return conflictDeathTraces;
	}

	/**
	 * Returns the first {@link ConflictDeathTrace} achieving the maximum
	 * {@link ConflictDeathTrace#getDeathTokenIndex()}, or {@code null} if no
	 * traces were recorded. Does not reorder {@link #getConflictDeathTraces()}.
	 */
	@Nullable
	public ConflictDeathTrace getFarthestDeathTrace() {
		ConflictDeathTrace best = null;
		for (int i = 0, n = conflictDeathTraces.size(); i < n; i++) {
			ConflictDeathTrace trace = conflictDeathTraces.get(i);
			if (best == null || trace.getDeathTokenIndex() > best.getDeathTokenIndex()) {
				best = trace;
			}
		}
		return best;
	}

	/**
	 * Returns all {@link ConflictDeathTrace} records tied at the maximum
	 * {@link ConflictDeathTrace#getDeathTokenIndex()}, preserving original
	 * encounter order.
	 */
	@NotNull
	public List<ConflictDeathTrace> getFarthestDeathTraces() {
		if (conflictDeathTraces.isEmpty()) {
			return Collections.emptyList();
		}
		int maxIdx = Integer.MIN_VALUE;
		for (int i = 0, n = conflictDeathTraces.size(); i < n; i++) {
			int d = conflictDeathTraces.get(i).getDeathTokenIndex();
			if (d > maxIdx) {
				maxIdx = d;
			}
		}
		List<ConflictDeathTrace> farthest = new ArrayList<ConflictDeathTrace>(2);
		for (int i = 0, n = conflictDeathTraces.size(); i < n; i++) {
			ConflictDeathTrace trace = conflictDeathTraces.get(i);
			if (trace.getDeathTokenIndex() == maxIdx) {
				farthest.add(trace);
			}
		}
		return Collections.unmodifiableList(farthest);
	}

	/** Peak number of concurrently live stacks during the parse. */
	public int getMaxActiveStacks() {
		return maxActiveStacks;
	}

	/** Total number of multi-stack branch forks created across the parse. */
	public int getTotalForks() {
		return totalForks;
	}

	/** Total number of append-only tree events written into the shared event arena. */
	public int getArenaEventCount() {
		return arenaEventCount;
	}
}
