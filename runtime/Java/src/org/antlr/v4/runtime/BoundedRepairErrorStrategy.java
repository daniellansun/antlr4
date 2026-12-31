/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Opt-in deterministic, bounded minimum-cost error recovery strategy extending
 * {@link ResilientErrorStrategy}.
 *
 * <p>On valid inputs, {@code BoundedRepairErrorStrategy} participates in the
 * exact same fast-sync and direct-precedence dispatch paths as
 * {@link DefaultErrorStrategy} and never loads or invokes
 * {@link AtnRepairSimulator}. Upon encountering a syntax error, it runs a
 * strictly read-only, step-budgeted minimum-cost search over
 * {@code Shift}/{@code Insert}/{@code Delete} sequences validated by
 * {@code shiftHorizon} contiguous real shifts (or valid {@code EOF}), and
 * realizes the resulting prefix cleanly on ANTLR 4's unmodified recursive-descent
 * JVM call stack:</p>
 * <ul>
 *   <li><strong>Multi-delete + match ({@code [Delete × d, Shift(t)]}):</strong>
 *       reports the grouped extraneous tokens once, consumes {@code d} extraneous
 *       tokens as error nodes, calls {@link #endErrorCondition} strictly before
 *       consuming real {@code t}, and returns {@code t}.</li>
 *   <li><strong>Straight-line multi-insert ({@code [Insert(t1), Insert(t2), ...]}):</strong>
 *       latches remaining straight-line synthetic insertions in a fixed
 *       single-slot plan at the current token index and returns exact planned
 *       synthetic tokens without crossing a {@code DecisionState}.</li>
 *   <li><strong>Substitution / typo ({@code [Delete × d, Insert(t1), ...]}):</strong>
 *       reports the mismatch once, consumes bogus tokens while in error recovery
 *       mode, and returns exact synthetic {@code t1} while keeping
 *       {@link #errorRecoveryMode} set until the next real match.</li>
 *   <li><strong>Synchronizing {@link #sync} deletions:</strong> executes
 *       multi-token synchronizing deletions inside loops without abandoning the
 *       enclosing rule, sharing a per-index termination failsafe with
 *       {@link #recoverInline}.</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public class BoundedRepairErrorStrategy extends ResilientErrorStrategy {
	/** Default maximum edits explored per error site. */
	public static final int DEFAULT_MAX_EDITS = 3;
	/** Default contiguous real shifts required to validate a repair. */
	public static final int DEFAULT_SHIFT_HORIZON = 3;
	/** Default node expansion budget per individual error site. */
	public static final int DEFAULT_MAX_EXPANDED_NODES = 256;
	/** Default cumulative expansion budget across an entire parse. */
	public static final int DEFAULT_MAX_TOTAL_REPAIR_NODES_PER_PARSE = 16_384;

	private int maxEdits = DEFAULT_MAX_EDITS;
	private int shiftHorizon = DEFAULT_SHIFT_HORIZON;
	private int maxExpandedNodes = DEFAULT_MAX_EXPANDED_NODES;
	private int maxTotalRepairNodesPerParse = DEFAULT_MAX_TOTAL_REPAIR_NODES_PER_PARSE;

	// Per-parse counters reset in reset(Parser).
	private int totalNodesExpandedThisParse;
	private int repairsIndex = -1;
	private int repairsAtCurrentIndex;

	// Fixed single-slot straight-line PendingRepairPlan (never an unbounded queue).
	private int pendingExpectedInputIndex = -1;
	private final int[] pendingInsertTypes = new int[4];
	private int pendingInsertCount;
	private int pendingNextIdx;

	/**
	 * Creates a {@code BoundedRepairErrorStrategy} with default budgets and
	 * vocabulary-derived delimiter rules.
	 */
	public BoundedRepairErrorStrategy() {
		super(false, null, null);
	}

	/**
	 * Creates a {@code BoundedRepairErrorStrategy} with optional rule condensation.
	 *
	 * @param condenseExpectedRules if {@code true}, condenses expected token sets to rule names
	 */
	public BoundedRepairErrorStrategy(boolean condenseExpectedRules) {
		super(condenseExpectedRules, null, null);
	}

	/**
	 * Creates a {@code BoundedRepairErrorStrategy} with custom delimiter rules
	 * and optional {@link ErrorMessageCatalog}.
	 *
	 * @param condenseExpectedRules if {@code true}, condenses expected token sets to rule names
	 * @param delimiterTable custom delimiter/anchor/cost table, or {@code null} for defaults
	 * @param messageCatalog optional diagnostic message catalog
	 */
	public BoundedRepairErrorStrategy(boolean condenseExpectedRules,
									  @Nullable DelimiterRecoveryTable delimiterTable,
									  @Nullable ErrorMessageCatalog messageCatalog)
	{
		super(condenseExpectedRules, delimiterTable, messageCatalog);
	}

	/**
	 * Configures the maximum number of edits explored per repair ({@code 1..4}).
	 *
	 * @param maxEdits maximum edits in {@code [1, 4]}
	 * @throws IllegalArgumentException if outside {@code [1, 4]}
	 */
	public void setMaxEdits(int maxEdits) {
		if (maxEdits < 1 || maxEdits > 4) {
			throw new IllegalArgumentException("maxEdits must be in [1, 4]: " + maxEdits);
		}
		this.maxEdits = maxEdits;
	}

	/**
	 * Returns the configured maximum edits per repair.
	 *
	 * @return maximum edits ({@code 1..4})
	 */
	public int getMaxEdits() {
		return maxEdits;
	}

	/**
	 * Configures the contiguous real shift horizon required to validate a repair ({@code 2..5}).
	 *
	 * @param shiftHorizon shift horizon in {@code [2, 5]}
	 * @throws IllegalArgumentException if outside {@code [2, 5]}
	 */
	public void setShiftHorizon(int shiftHorizon) {
		if (shiftHorizon < 2 || shiftHorizon > 5) {
			throw new IllegalArgumentException("shiftHorizon must be in [2, 5]: " + shiftHorizon);
		}
		this.shiftHorizon = shiftHorizon;
	}

	/**
	 * Returns the configured validation shift horizon.
	 *
	 * @return shift horizon ({@code 2..5})
	 */
	public int getShiftHorizon() {
		return shiftHorizon;
	}

	/**
	 * Configures the per-error search-node expansion cap ({@code 16..4096}).
	 *
	 * @param maxExpandedNodes node budget per error site
	 * @throws IllegalArgumentException if outside {@code [16, 4096]}
	 */
	public void setMaxExpandedNodes(int maxExpandedNodes) {
		if (maxExpandedNodes < 16 || maxExpandedNodes > 4096) {
			throw new IllegalArgumentException("maxExpandedNodes must be in [16, 4096]: " + maxExpandedNodes);
		}
		this.maxExpandedNodes = maxExpandedNodes;
	}

	/**
	 * Returns the configured per-error search-node expansion cap.
	 *
	 * @return per-error node cap
	 */
	public int getMaxExpandedNodes() {
		return maxExpandedNodes;
	}

	/**
	 * Configures the cumulative per-parse search-node expansion budget.
	 *
	 * @param maxTotalRepairNodesPerParse cumulative parse budget ({@code >= 256})
	 * @throws IllegalArgumentException if {@code < 256}
	 */
	public void setMaxTotalRepairNodesPerParse(int maxTotalRepairNodesPerParse) {
		if (maxTotalRepairNodesPerParse < 256) {
			throw new IllegalArgumentException(
				"maxTotalRepairNodesPerParse must be >= 256: " + maxTotalRepairNodesPerParse);
		}
		this.maxTotalRepairNodesPerParse = maxTotalRepairNodesPerParse;
	}

	/**
	 * Returns the cumulative per-parse search-node expansion budget.
	 *
	 * @return cumulative per-parse node budget
	 */
	public int getMaxTotalRepairNodesPerParse() {
		return maxTotalRepairNodesPerParse;
	}

	/**
	 * Returns the number of repair search nodes expanded during the current parse.
	 *
	 * @return nodes expanded so far in the active parse
	 */
	public int getTotalNodesExpandedThisParse() {
		return totalNodesExpandedThisParse;
	}

	@Override
	public void reset(Parser recognizer) {
		super.reset(recognizer);
		totalNodesExpandedThisParse = 0;
		repairsIndex = -1;
		repairsAtCurrentIndex = 0;
		clearPendingPlan();
	}

	@Override
	protected void endErrorCondition(Parser recognizer) {
		super.endErrorCondition(recognizer);
		clearPendingPlan();
	}

	@Override
	public Token recoverInline(Parser recognizer) throws RecognitionException {
		TokenStream input = recognizer.getInputStream();
		if (input != null && input.index() < 0) {
			input.LA(1);
		}
		int curIdx = input != null ? input.index() : -1;

		// 1. Execute queued straight-line synthetic insertion if index and state match.
		if (pendingNextIdx < pendingInsertCount && curIdx == pendingExpectedInputIndex) {
			int plannedType = pendingInsertTypes[pendingNextIdx];
			if (currentStateAccepts(recognizer, plannedType)) {
				pendingNextIdx++;
				if (pendingNextIdx >= pendingInsertCount) {
					clearPendingPlan();
				}
				return createExactMissingSymbol(recognizer, plannedType);
			}
			clearPendingPlan();
		}
		else if (pendingInsertCount > 0) {
			clearPendingPlan();
		}

		// 2. Enforce shared per-index repair failsafe and per-parse node budget.
		int remainingBudget = maxTotalRepairNodesPerParse - totalNodesExpandedThisParse;
		if (curIdx >= 0 && canAttemptRepairAt(curIdx) && remainingBudget > 0) {
			DelimiterRecoveryTable table = resolveDelimiterTable(recognizer);
			int[] expandedOut = new int[1];
			AtnRepairSimulator.RepairPlan plan = AtnRepairSimulator.findRepair(
				recognizer, table, false, maxEdits, shiftHorizon, maxExpandedNodes, remainingBudget, expandedOut);
			totalNodesExpandedThisParse += expandedOut[0];
			recordRepairAttempt(curIdx);
			if (plan != null) {
				Token realized = realizeInlinePlan(recognizer, plan);
				if (realized != null) {
					return realized;
				}
			}
		}

		return super.recoverInline(recognizer);
	}

	@Override
	public void sync(Parser recognizer) throws RecognitionException {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		ATN atn = recognizer.getATN();
		TokenStream input = recognizer._input;
		if (atn != null && input != null) {
			ATNStaticSummary summary = atn.getStaticSummary();
			if (summary != null) {
				int state = recognizer.getState();
				int probe = summary.probeStateSync(state, input.LA(1));
				if (probe > 0) {
					clearResilientNextTokensContext();
					return;
				}
				if (probe == 0) {
					if (nextTokensContext == null) {
						nextTokensContext = recognizer.getContext();
						nextTokensState = state;
						onLatchNextTokens(recognizer);
					}
					return;
				}
			}
		}

		clearPendingPlan();
		int missingSep = findMissingSeparatorOnSync(recognizer);
		if (missingSep != Token.INVALID_TYPE) {
			reportMissingSeparatorAndSync(recognizer, missingSep);
			return;
		}

		int curIdx = input != null ? input.index() : -1;
		int remainingBudget = maxTotalRepairNodesPerParse - totalNodesExpandedThisParse;
		if (curIdx >= 0 && canAttemptRepairAt(curIdx) && remainingBudget > 0) {
			DelimiterRecoveryTable table = resolveDelimiterTable(recognizer);
			int[] expandedOut = new int[1];
			AtnRepairSimulator.RepairPlan plan = AtnRepairSimulator.findRepair(
				recognizer, table, true, maxEdits, shiftHorizon, maxExpandedNodes, remainingBudget, expandedOut);
			totalNodesExpandedThisParse += expandedOut[0];
			recordRepairAttempt(curIdx);
			if (plan != null && plan.deleteCount > 0 && plan.insertCount == 0) {
				reportExtraneousRange(recognizer, plan.deleteCount);
				for (int i = 0; i < plan.deleteCount; i++) {
					if (input.LA(1) == Token.EOF) {
						break;
					}
					recognizer.consume();
				}
				endErrorCondition(recognizer);
				return;
			}
		}

		super.sync(recognizer);
	}

	@Nullable
	private Token realizeInlinePlan(@NotNull Parser recognizer, @NotNull AtnRepairSimulator.RepairPlan plan) {
		TokenStream input = recognizer.getInputStream();
		// Case A: [Delete × d, Shift(t)]
		if (plan.deleteCount > 0 && plan.insertCount == 0) {
			int expectedLa = input.LA(1 + plan.deleteCount);
			if (!currentStateAccepts(recognizer, expectedLa)) {
				return null;
			}
			reportExtraneousRange(recognizer, plan.deleteCount);
			for (int i = 0; i < plan.deleteCount; i++) {
				recognizer.consume();
			}
			// Must exit error recovery strictly BEFORE consuming the real matched token t
			// so t is recorded as a normal TerminalNode / KIND_TOKEN rather than an ErrorNode.
			endErrorCondition(recognizer);
			Token matched = recognizer.getCurrentToken();
			recognizer.consume();
			return matched;
		}

		// Case B: [Delete × d, Insert(t1), ...] (substitution / typo)
		if (plan.deleteCount > 0 && plan.insertCount > 0 && plan.insertTypes != null) {
			int firstInsert = plan.insertTypes[0];
			if (!currentStateAccepts(recognizer, firstInsert)) {
				return null;
			}
			reportSubstitutionError(recognizer, firstInsert);
			for (int i = 0; i < plan.deleteCount; i++) {
				if (input.LA(1) == Token.EOF) {
					break;
				}
				recognizer.consume();
			}
			latchRemainingInserts(input.index(), plan.insertTypes, plan.insertCount);
			// Keep errorRecoveryMode == true until next real Shift (matching DefaultErrorStrategy.singleTokenInsertion).
			return createExactMissingSymbol(recognizer, firstInsert);
		}

		// Case C: [Insert(t1), Insert(t2), ...] (straight-line missing token(s))
		if (plan.deleteCount == 0 && plan.insertCount > 0 && plan.insertTypes != null) {
			int firstInsert = plan.insertTypes[0];
			if (!currentStateAccepts(recognizer, firstInsert)) {
				return null;
			}
			reportPlannedMissingToken(recognizer, firstInsert);
			latchRemainingInserts(input.index(), plan.insertTypes, plan.insertCount);
			return createExactMissingSymbol(recognizer, firstInsert);
		}

		return null;
	}

	private void latchRemainingInserts(int inputIndex, @NotNull int[] insertTypes, int insertCount) {
		if (insertCount <= 1) {
			clearPendingPlan();
			return;
		}
		int rem = Math.min(insertCount - 1, pendingInsertTypes.length);
		for (int i = 0; i < rem; i++) {
			pendingInsertTypes[i] = insertTypes[i + 1];
		}
		pendingExpectedInputIndex = inputIndex;
		pendingInsertCount = rem;
		pendingNextIdx = 0;
	}

	private void clearPendingPlan() {
		pendingExpectedInputIndex = -1;
		pendingInsertCount = 0;
		pendingNextIdx = 0;
	}

	private boolean canAttemptRepairAt(int curIdx) {
		if (curIdx != repairsIndex) {
			return true;
		}
		return repairsAtCurrentIndex < maxEdits;
	}

	private void recordRepairAttempt(int curIdx) {
		if (curIdx != repairsIndex) {
			repairsIndex = curIdx;
			repairsAtCurrentIndex = 1;
		}
		else {
			repairsAtCurrentIndex++;
		}
	}

	private static boolean currentStateAccepts(@NotNull Parser recognizer, int tokenType) {
		if (tokenType < Token.MIN_USER_TOKEN_TYPE && tokenType != Token.EOF) {
			return false;
		}
		ATN atn = recognizer.getATN();
		if (atn == null) {
			return false;
		}
		int state = recognizer.getState();
		if (state < 0 || state >= atn.states.size()) {
			return false;
		}
		ATNStaticSummary summary = atn.getStaticSummary();
		if (summary != null) {
			return summary.stateAcceptsToken(state, tokenType);
		}
		return recognizer.getExpectedTokens().contains(tokenType);
	}

	private void reportExtraneousRange(@NotNull Parser recognizer, int deleteCount) {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		Token first = recognizer.getCurrentToken();
		IntervalSet expecting = getExpectedTokens(recognizer);
		String custom = formatWithCatalog(recognizer, recognizer.getState(),
			ErrorMessageContext.SiteKind.UNWANTED, firstExpected(expecting), first, expecting);
		if (custom != null) {
			notifyAndTrack(recognizer, first, custom, null);
			return;
		}
		String foundText;
		TokenStream input = recognizer.getInputStream();
		if (deleteCount <= 1 || input == null) {
			foundText = getTokenErrorDisplay(first);
		}
		else {
			String range = null;
			try {
				Token last = input.LT(deleteCount);
				if (last != null) {
					range = input.getText(first, last);
				}
			}
			catch (UnsupportedOperationException | IndexOutOfBoundsException ignored) {
				range = null;
			}
			foundText = range != null ? escapeWSAndQuote(range) : getTokenErrorDisplay(first);
		}
		String msg = "extraneous input " + foundText + " expecting " + formatExpectedTokens(recognizer, expecting);
		notifyAndTrack(recognizer, first, msg, null);
	}

	private void reportSubstitutionError(@NotNull Parser recognizer, int expectedTokenType) {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		Token offending = recognizer.getCurrentToken();
		IntervalSet expecting = getExpectedTokens(recognizer);
		String custom = formatWithCatalog(recognizer, recognizer.getState(),
			ErrorMessageContext.SiteKind.MATCH, expectedTokenType, offending, expecting);
		if (custom != null) {
			notifyAndTrack(recognizer, offending, custom, null);
			return;
		}
		String msg = "mismatched input " + getTokenErrorDisplay(offending)
			+ " expecting " + formatExpectedTokens(recognizer, expecting);
		notifyAndTrack(recognizer, offending, msg, null);
	}

	private void reportPlannedMissingToken(@NotNull Parser recognizer, int expectedTokenType) {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		Token offending = recognizer.getCurrentToken();
		IntervalSet expecting = getExpectedTokens(recognizer);
		String custom = formatWithCatalog(recognizer, recognizer.getState(),
			ErrorMessageContext.SiteKind.MATCH, expectedTokenType, offending, expecting);
		if (custom != null) {
			notifyAndTrack(recognizer, offending, custom, null);
			return;
		}
		String display = recognizer.getVocabulary().getDisplayName(expectedTokenType);
		String msg = "missing " + display + " at " + getTokenErrorDisplay(offending);
		notifyAndTrack(recognizer, offending, msg, null);
	}

	@NotNull
	private Token createExactMissingSymbol(@NotNull Parser recognizer, int expectedTokenType) {
		Token current = recognizer.getCurrentToken();
		TokenStream input = recognizer.getInputStream();
		Token lookback = null;
		if (input != null) {
			try {
				lookback = input.LT(-1);
			}
			catch (UnsupportedOperationException | IndexOutOfBoundsException ignored) {
				lookback = null;
			}
		}
		if (current != null && current.getType() == Token.EOF && lookback != null) {
			current = lookback;
		}
		String tokenText = expectedTokenType == Token.EOF
			? "<missing EOF>"
			: "<missing " + recognizer.getVocabulary().getDisplayName(expectedTokenType) + ">";
		TokenSource source = input != null ? input.getTokenSource()
			: (current != null ? current.getTokenSource() : null);
		return constructToken(source, expectedTokenType, tokenText, current);
	}
}
