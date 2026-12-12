/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.Collections;
import java.util.List;

/**
 * Immutable result of an interactive {@link MSLLParserInterpreter} parse,
 * containing all surviving parse trees in greedy-first declaration order,
 * optional {@link org.antlr.v4.runtime.tree.PureSemanticSpec} semantic values,
 * pruned-branch {@link ConflictDeathTrace} diagnostics, and arena telemetry.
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

	public MSLLResult(@NotNull List<ParserRuleContext> trees,
					  @NotNull List<V> values,
					  @NotNull List<ConflictDeathTrace> conflictDeathTraces,
					  int maxActiveStacks,
					  int totalForks,
					  int arenaEventCount)
	{
		this.trees = Collections.unmodifiableList(trees);
		this.values = Collections.unmodifiableList(values);
		this.conflictDeathTraces = Collections.unmodifiableList(conflictDeathTraces);
		this.maxActiveStacks = maxActiveStacks;
		this.totalForks = totalForks;
		this.arenaEventCount = arenaEventCount;
	}

	/** Returns {@code true} iff at least one surviving parse tree completed. */
	public boolean isSuccess() {
		return !trees.isEmpty();
	}

	/** Returns {@code true} iff two or more distinct parse trees survived. */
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

	/** Recorded failure traces for forked candidate branches pruned during parsing. */
	@NotNull
	public List<ConflictDeathTrace> getConflictDeathTraces() {
		return conflictDeathTraces;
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
