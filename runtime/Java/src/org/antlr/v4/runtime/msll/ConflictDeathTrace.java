/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Immutable diagnostic record describing why a forked candidate stack died
 * during {@link MSLLParserInterpreter} multi-stack execution.
 *
 * @since 4.13.2.21
 */
public final class ConflictDeathTrace {
	private final int decision;
	private final int ruleIndex;
	private final int forkTokenIndex;
	private final int alt;
	private final int deathTokenIndex;
	@Nullable
	private final Token offendingToken;
	@NotNull
	private final String reason;

	public ConflictDeathTrace(int decision,
							  int ruleIndex,
							  int forkTokenIndex,
							  int alt,
							  int deathTokenIndex,
							  @Nullable Token offendingToken,
							  @NotNull String reason)
	{
		this.decision = decision;
		this.ruleIndex = ruleIndex;
		this.forkTokenIndex = forkTokenIndex;
		this.alt = alt;
		this.deathTokenIndex = deathTokenIndex;
		this.offendingToken = offendingToken;
		this.reason = reason;
	}

	/** Decision number where the pruned branch forked. */
	public int getDecision() {
		return decision;
	}

	/** Enclosing rule index of the decision where the branch forked. */
	public int getRuleIndex() {
		return ruleIndex;
	}

	/** 0-based on-channel token step index where the branch forked. */
	public int getForkTokenIndex() {
		return forkTokenIndex;
	}

	/** 1-based alternative chosen when this branch forked. */
	public int getAlt() {
		return alt;
	}

	/** 0-based on-channel token step index where this branch failed. */
	public int getDeathTokenIndex() {
		return deathTokenIndex;
	}

	/** Offending lookahead token at the point of failure, if any. */
	@Nullable
	public Token getOffendingToken() {
		return offendingToken;
	}

	/** Human-readable pruning reason (mismatch, static reject, predicate, cycle, or validation). */
	@NotNull
	public String getReason() {
		return reason;
	}

	@Override
	public String toString() {
		String tokText = offendingToken != null ? offendingToken.getText() : "<none>";
		return "ConflictDeathTrace{decision=" + decision
			+ ", ruleIndex=" + ruleIndex
			+ ", alt=" + alt
			+ ", forkToken=" + forkTokenIndex
			+ ", deathToken=" + deathTokenIndex
			+ ", offending=" + tokText
			+ ", reason='" + reason + '\''
			+ '}';
	}
}
