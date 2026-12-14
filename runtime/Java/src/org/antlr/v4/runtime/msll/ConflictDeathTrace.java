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
 * Immutable diagnostic record describing why a candidate stack died (or why
 * parsing was refused) during {@link MSLLParserInterpreter} execution,
 * including both forked decision branches and unforked root failures
 * ({@code decision == -1}).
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

	/** Creates an immutable death-trace record for a pruned MSLL derivation branch. */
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

	/** Decision number where the pruned branch forked, or {@code -1} for an unforked root failure or upfront refusal. */
	public int getDecision() {
		return decision;
	}

	/** Enclosing rule index of the decision where the branch forked (or start rule index on unforked root failure). */
	public int getRuleIndex() {
		return ruleIndex;
	}

	/** 0-based on-channel token step index where the branch forked (or {@code -1} for an unforked root failure). */
	public int getForkTokenIndex() {
		return forkTokenIndex;
	}

	/** 1-based alternative chosen when this branch forked (or {@code 0} for an unforked root failure). */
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
