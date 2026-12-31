/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.AtnRepairSearchTable.ClosureResult;
import org.antlr.v4.runtime.AtnRepairSearchTable.PrecNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SearchNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SimConfig;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private read-only bounded ATN minimum-cost repair simulator
 * ({@code NG7}).
 *
 * <p>Executes a strictly deterministic best-first search over {@code (ATNState,
 * PredictionContext, precedenceStack)} configurations with bounded edit depth
 * ({@code <= maxEdits}), bounded shift validation horizon ({@code shiftHorizon}),
 * and hard node-expansion budgets ({@code maxExpandedNodes} per error,
 * {@code remainingParseBudget} per parse) without any wall-clock timers.</p>
 */
final class AtnRepairSimulator {
	private static final int MAX_RULE_DEPTH = 16;
	private static final int MAX_CONFIGS_PER_NODE = 32;
	private static final int MAX_INSERT_CANDIDATES_PER_NODE = 16;

	private AtnRepairSimulator() {
	}

	/**
	 * Immutable repair prefix executable on ANTLR 4's unmodified recursive-descent stack.
	 */
	static final class RepairPlan {
		final int deleteCount;
		@Nullable
		final int[] insertTypes;
		final int insertCount;
		final int totalCost;
		final int nodesExpanded;

		RepairPlan(int deleteCount, @Nullable int[] insertTypes, int insertCount, int totalCost, int nodesExpanded) {
			this.deleteCount = deleteCount;
			this.insertTypes = insertTypes;
			this.insertCount = insertCount;
			this.totalCost = totalCost;
			this.nodesExpanded = nodesExpanded;
		}
	}

	private static final class SearchState {
		final ATN atn;
		final Parser recognizer;
		final TokenStream input;
		final DelimiterRecoveryTable table;
		@Nullable final ATNStaticSummary summary;
		@Nullable final long[] unclosedClosers;
		final boolean forSyncOnly;
		final int maxEdits;
		final int shiftHorizon;
		SearchNode[] heap = new SearchNode[64];
		int heapSize;
		int nextSeq;
		final long[] visitedKeys = new long[AtnRepairSearchTable.VISITED_CAPACITY];
		final int[] visitedScores = new int[AtnRepairSearchTable.VISITED_CAPACITY];
		int visitedCount;
		final int[] candidateBuf = new int[MAX_INSERT_CANDIDATES_PER_NODE];

		SearchState(@NotNull ATN atn, @NotNull Parser recognizer, @NotNull TokenStream input,
					@NotNull DelimiterRecoveryTable table, boolean forSyncOnly, int maxEdits, int shiftHorizon)
		{
			this.atn = atn;
			this.recognizer = recognizer;
			this.input = input;
			this.table = table;
			this.summary = atn.getStaticSummary();
			this.unclosedClosers = ResilientErrorStrategy.collectUnclosedCloserBits(recognizer._ctx, table);
			this.forSyncOnly = forSyncOnly;
			this.maxEdits = maxEdits;
			this.shiftHorizon = shiftHorizon;
			Arrays.fill(visitedScores, Integer.MAX_VALUE);
		}

		void pushIfBetter(@NotNull SearchNode next) {
			long key = AtnRepairSearchTable.stateKey(next);
			int score = next.effectiveScore();
			int status = AtnRepairSearchTable.markVisited(visitedKeys, visitedScores, key, score, visitedCount);
			if (status == AtnRepairSearchTable.VISIT_REJECT) {
				return;
			}
			if (status == AtnRepairSearchTable.VISIT_INSERT && visitedCount < AtnRepairSearchTable.MAX_VISITED_ENTRIES) {
				visitedCount++;
			}
			heap = AtnRepairSearchTable.heapPush(heap, heapSize++, next);
		}
	}

	/**
	 * Searches for a deterministic minimum-cost repair plan from the parser's
	 * current ATN state and call stack, recording expanded search nodes into
	 * {@code expandedOut[0]} even when no repair plan is found.
	 *
	 * @param recognizer active parser at an error site
	 * @param table delimiter and edit-cost table
	 * @param forSyncOnly {@code true} when invoked from {@code sync()} (deletes only at offset 0)
	 * @param maxEdits maximum total edits ({@code 1..4})
	 * @param shiftHorizon contiguous real shifts required to validate a repair ({@code 2..5})
	 * @param maxExpandedNodes per-error expansion cap
	 * @param remainingParseBudget remaining per-parse expansion budget
	 * @param expandedOut optional 1-element out-array receiving nodes expanded (always updated)
	 * @return validated repair plan, or {@code null} if none found within budget
	 */
	@Nullable
	static RepairPlan findRepair(@NotNull Parser recognizer,
								 @NotNull DelimiterRecoveryTable table,
								 boolean forSyncOnly,
								 int maxEdits,
								 int shiftHorizon,
								 int maxExpandedNodes,
								 int remainingParseBudget,
								 @Nullable int[] expandedOut)
	{
		if (expandedOut != null && expandedOut.length > 0) {
			expandedOut[0] = 0;
		}
		int budget = Math.min(maxExpandedNodes, remainingParseBudget);
		if (budget <= 0) {
			return null;
		}
		ATN atn = recognizer.getATN();
		TokenStream input = recognizer.getInputStream();
		if (atn == null || input == null) {
			return null;
		}
		int startStateNum = recognizer.getState();
		if (startStateNum < 0 || startStateNum >= atn.states.size()) {
			return null;
		}
		ATNState startState = atn.states.get(startStateNum);
		if (startState == null) {
			return null;
		}
		PredictionContext rootCtx = recognizer._ctx != null
			? PredictionContext.fromRuleContext(atn, recognizer._ctx)
			: PredictionContext.EMPTY_FULL;
		PrecNode rootPrec = AtnRepairSearchTable.snapshotPrecedence(recognizer._precedenceStack);
		SimConfig[] seed = new SimConfig[] { new SimConfig(startState, rootCtx, rootPrec, 0, false) };
		ClosureResult startClosure = close(atn, recognizer, seed, 1, true);
		if (startClosure.count == 0 && !startClosure.reachedRootStop) {
			return null;
		}

		SearchState st = new SearchState(atn, recognizer, input, table, forSyncOnly, maxEdits, shiftHorizon);
		boolean startStraightLine = !forSyncOnly && isStraightLineMatch(startClosure);
		SearchNode rootNode = new SearchNode(
			startClosure, 0, 0, 0, 0, 0, 0, 0, null, 0, false, startStraightLine, false, st.nextSeq++);
		st.heap = AtnRepairSearchTable.heapPush(st.heap, st.heapSize++, rootNode);

		int expanded = 0;
		while (st.heapSize > 0 && expanded < budget) {
			SearchNode cur = st.heap[0];
			st.heapSize = AtnRepairSearchTable.heapPop(st.heap, st.heapSize);
			expanded++;

			RepairPlan accepted = checkAccepted(st, cur, expanded);
			if (accepted != null) {
				if (expandedOut != null && expandedOut.length > 0) {
					expandedOut[0] = expanded;
				}
				return accepted;
			}
			expandShift(st, cur);
			if (cur.editCount < st.maxEdits) {
				expandDelete(st, cur);
				expandInserts(st, cur);
			}
		}
		if (expandedOut != null && expandedOut.length > 0) {
			expandedOut[0] = expanded;
		}
		return null;
	}

	@Nullable
	private static RepairPlan checkAccepted(@NotNull SearchState st, @NotNull SearchNode cur, int expanded) {
		if (cur.editCount <= 0 || (cur.initialDeletes <= 0 && cur.initialInsertCount <= 0)) {
			return null;
		}
		boolean horizonMet = cur.shiftStreak >= st.shiftHorizon;
		boolean eofMet = !horizonMet && st.input.LA(1 + cur.inputOffset) == Token.EOF && canAcceptEof(cur.closure);
		if (horizonMet || eofMet) {
			int[] insCopy = cur.initialInsertCount > 0
				? Arrays.copyOf(cur.initialInserts, cur.initialInsertCount) : null;
			return new RepairPlan(cur.initialDeletes, insCopy, cur.initialInsertCount, cur.totalCost, expanded);
		}
		return null;
	}

	private static void expandShift(@NotNull SearchState st, @NotNull SearchNode cur) {
		int la = st.input.LA(1 + cur.inputOffset);
		if (la < Token.MIN_USER_TOKEN_TYPE) {
			return;
		}
		ClosureResult shifted = stepToken(st.atn, st.recognizer, cur.closure, la, false);
		if (shifted == null) {
			return;
		}
		boolean closes = cur.closesOpenCloser || AtnRepairSearchTable.isBitSet(st.unclosedClosers, la);
		int penalty = AtnRepairSearchTable.saturatingAddCost(cur.opaquePenalty, shifted.anyOpaquePred ? 1 : 0);
		SearchNode next = new SearchNode(
			shifted, cur.inputOffset + 1, cur.totalCost, penalty,
			cur.editCount, cur.deleteCount, cur.shiftStreak + 1,
			cur.initialDeletes, cur.initialInserts, cur.initialInsertCount,
			true, false, closes, st.nextSeq++);
		st.pushIfBetter(next);
	}

	private static void expandDelete(@NotNull SearchState st, @NotNull SearchNode cur) {
		int la = st.input.LA(1 + cur.inputOffset);
		if (la < Token.MIN_USER_TOKEN_TYPE
			|| (!cur.hasShifted && cur.initialInsertCount != 0)
			|| AtnRepairSearchTable.isBitSet(st.unclosedClosers, la)
			|| st.table.isPanicStopAnchor(la)) {
			return;
		}
		int delCost = st.table.deleteCost(la);
		if (delCost >= Integer.MAX_VALUE) {
			return;
		}
		int newInitDel = cur.hasShifted ? cur.initialDeletes : (cur.initialDeletes + 1);
		int nextCost = AtnRepairSearchTable.saturatingAddCost(cur.totalCost, delCost);
		SearchNode next = new SearchNode(
			cur.closure, cur.inputOffset + 1, nextCost, cur.opaquePenalty,
			cur.editCount + 1, cur.deleteCount + 1, 0,
			newInitDel, cur.initialInserts, cur.initialInsertCount,
			cur.hasShifted, cur.canChainInsert, cur.closesOpenCloser, st.nextSeq++);
		st.pushIfBetter(next);
	}

	private static void expandInserts(@NotNull SearchState st, @NotNull SearchNode cur) {
		boolean allowInsert = cur.hasShifted
			|| (!st.forSyncOnly && (cur.initialInsertCount == 0 || cur.canChainInsert));
		if (!allowInsert) {
			return;
		}
		int candCount = AtnRepairSearchTable.collectInsertCandidates(
			cur.closure, st.atn, st.summary, st.unclosedClosers, st.table, st.candidateBuf);
		for (int i = 0; i < candCount; i++) {
			int t = st.candidateBuf[i];
			int insCost = st.table.insertCost(t);
			if (insCost >= Integer.MAX_VALUE) {
				continue;
			}
			// Post-insertion closure must never evaluate allow-listed predicates against un-shifted real input.
			ClosureResult inserted = stepToken(st.atn, st.recognizer, cur.closure, t, false);
			if (inserted == null) {
				continue;
			}
			int[] nextInitIns = cur.initialInserts;
			int nextInitCount = cur.initialInsertCount;
			boolean nextChain = false;
			if (!cur.hasShifted) {
				nextInitIns = cur.initialInserts == null
					? new int[st.maxEdits]
					: Arrays.copyOf(cur.initialInserts, st.maxEdits);
				nextInitIns[nextInitCount++] = t;
				nextChain = !inserted.crossedDecision && isStraightLineMatch(inserted);
			}
			boolean closes = cur.closesOpenCloser || AtnRepairSearchTable.isBitSet(st.unclosedClosers, t);
			int penalty = AtnRepairSearchTable.saturatingAddCost(cur.opaquePenalty, inserted.anyOpaquePred ? 1 : 0);
			int nextCost = AtnRepairSearchTable.saturatingAddCost(cur.totalCost, insCost);
			SearchNode next = new SearchNode(
				inserted, cur.inputOffset, nextCost, penalty,
				cur.editCount + 1, cur.deleteCount, 0,
				cur.initialDeletes, nextInitIns, nextInitCount,
				cur.hasShifted, nextChain, closes, st.nextSeq++);
			st.pushIfBetter(next);
		}
	}

	private static boolean canAcceptEof(@NotNull ClosureResult closure) {
		if (closure.reachedRootStop) {
			return true;
		}
		for (int i = 0; i < closure.count; i++) {
			ATNState s = closure.configs[i].state;
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (!tr.isEpsilon() && tr.matches(Token.EOF, 0, 0)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isStraightLineMatch(@NotNull ClosureResult closure) {
		if (closure.count != 1) {
			return false;
		}
		ATNState s = closure.configs[0].state;
		if (s instanceof DecisionState || s.getNumberOfTransitions() != 1) {
			return false;
		}
		return !s.transition(0).isEpsilon();
	}

	@Nullable
	private static ClosureResult stepToken(@NotNull ATN atn,
										   @NotNull Parser recognizer,
										   @NotNull ClosureResult cur,
										   int tokenType,
										   boolean allowLiveSempred)
	{
		SimConfig[] nextSeed = new SimConfig[MAX_CONFIGS_PER_NODE];
		int seedCount = 0;
		int maxTok = Math.max(1, atn.maxTokenType);
		for (int i = 0; i < cur.count && seedCount < MAX_CONFIGS_PER_NODE; i++) {
			SimConfig cfg = cur.configs[i];
			ATNState s = cfg.state;
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt && seedCount < MAX_CONFIGS_PER_NODE; ti++) {
				Transition tr = s.transition(ti);
				if (!tr.isEpsilon() && tr.matches(tokenType, Token.MIN_USER_TOKEN_TYPE, maxTok)) {
					nextSeed[seedCount++] = new SimConfig(
						tr.target, cfg.ctx, cfg.prec, cfg.ruleDepth, cfg.opaquePred);
				}
			}
		}
		if (seedCount == 0) {
			return null;
		}
		ClosureResult res = close(atn, recognizer, nextSeed, seedCount, allowLiveSempred);
		return (res.count > 0 || res.reachedRootStop) ? res : null;
	}

	private static final class ClosureWork {
		final SimConfig[] work = new SimConfig[MAX_CONFIGS_PER_NODE * 4];
		int head;
		int tail;
		final SimConfig[] out = new SimConfig[MAX_CONFIGS_PER_NODE];
		int outCount;
		final long[] seen = new long[256];
		boolean reachedRootStop;
		boolean crossedDecision;
		boolean anyOpaque;

		void enqueue(@NotNull SimConfig cfg) {
			if (tail < work.length) {
				work[tail++] = cfg;
			}
		}
	}

	@NotNull
	private static ClosureResult close(@NotNull ATN atn,
									   @NotNull Parser recognizer,
									   @NotNull SimConfig[] seeds,
									   int seedCount,
									   boolean allowLiveSempred)
	{
		ClosureWork cw = new ClosureWork();
		for (int i = 0; i < seedCount; i++) {
			cw.enqueue(seeds[i]);
		}
		while (cw.head < cw.tail) {
			SimConfig cfg = cw.work[cw.head++];
			long vKey = AtnRepairSearchTable.configVisitKey(cfg.state.stateNumber, cfg.ctx, cfg.prec);
			if (!AtnRepairSearchTable.addClosureVisited(cw.seen, vKey)) {
				continue;
			}
			ATNState s = cfg.state;
			if (s instanceof DecisionState && s.getNumberOfTransitions() > 1) {
				cw.crossedDecision = true;
			}
			if (s instanceof RuleStopState) {
				closeRuleStop(atn, s, cfg, cw);
				continue;
			}
			boolean hasNonEpsilon = expandEpsilonEdges(recognizer, s, cfg, allowLiveSempred, cw);
			if (hasNonEpsilon && cw.outCount < MAX_CONFIGS_PER_NODE) {
				cw.out[cw.outCount++] = cfg;
				if (cfg.opaquePred) {
					cw.anyOpaque = true;
				}
			}
		}
		return new ClosureResult(cw.out, cw.outCount, cw.reachedRootStop, cw.crossedDecision, cw.anyOpaque);
	}

	private static void closeRuleStop(@NotNull ATN atn,
									  @NotNull ATNState s,
									  @NotNull SimConfig cfg,
									  @NotNull ClosureWork cw)
	{
		if (cfg.ctx.isEmpty()) {
			cw.reachedRootStop = true;
			return;
		}
		boolean popPrec = s.ruleIndex >= 0 && s.ruleIndex < atn.ruleToStartState.length
			&& atn.ruleToStartState[s.ruleIndex] != null
			&& atn.ruleToStartState[s.ruleIndex].isPrecedenceRule;
		PrecNode nextPrec = (popPrec && cfg.prec != null) ? cfg.prec.parent : cfg.prec;
		for (int ci = 0, cn = cfg.ctx.size(); ci < cn; ci++) {
			int retState = cfg.ctx.getReturnState(ci);
			if (retState == PredictionContext.EMPTY_FULL_STATE_KEY
				|| retState == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
				cw.reachedRootStop = true;
				continue;
			}
			if (retState >= 0 && retState < atn.states.size()) {
				ATNState follow = atn.states.get(retState);
				PredictionContext parent = cfg.ctx.getParent(ci);
				if (follow != null && parent != null) {
					cw.enqueue(new SimConfig(follow, parent, nextPrec, Math.max(0, cfg.ruleDepth - 1), cfg.opaquePred));
				}
			}
		}
	}

	private static boolean expandEpsilonEdges(@NotNull Parser recognizer,
											  @NotNull ATNState s,
											  @NotNull SimConfig cfg,
											  boolean allowLiveSempred,
											  @NotNull ClosureWork cw)
	{
		boolean hasNonEpsilon = false;
		for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
			Transition tr = s.transition(ti);
			if (!tr.isEpsilon()) {
				hasNonEpsilon = true;
				continue;
			}
			if (cw.tail >= cw.work.length) {
				continue;
			}
			if (tr instanceof RuleTransition) {
				enqueueRuleTransition((RuleTransition) tr, cfg, cw);
			}
			else if (tr instanceof PrecedencePredicateTransition) {
				int activePrec = cfg.prec != null ? cfg.prec.prec : 0;
				if (((PrecedencePredicateTransition) tr).precedence >= activePrec) {
					cw.enqueue(new SimConfig(tr.target, cfg.ctx, cfg.prec, cfg.ruleDepth, cfg.opaquePred));
				}
			}
			else if (tr instanceof PredicateTransition) {
				enqueuePredicateTransition(recognizer, (PredicateTransition) tr, cfg, allowLiveSempred, cw);
			}
			else if (tr instanceof ActionTransition) {
				// Strictly read-only: traverse without executing user action.
				cw.enqueue(new SimConfig(tr.target, cfg.ctx, cfg.prec, cfg.ruleDepth, cfg.opaquePred));
			}
			else {
				cw.enqueue(new SimConfig(tr.target, cfg.ctx, cfg.prec, cfg.ruleDepth, cfg.opaquePred));
			}
		}
		return hasNonEpsilon;
	}

	private static void enqueueRuleTransition(@NotNull RuleTransition rt,
											  @NotNull SimConfig cfg,
											  @NotNull ClosureWork cw)
	{
		if (cfg.ruleDepth >= MAX_RULE_DEPTH || rt.followState == null || rt.target == null) {
			return;
		}
		PredictionContext nextCtx = cfg.ctx.getChild(rt.followState.stateNumber);
		PrecNode nextPrec = (rt.target instanceof RuleStartState && ((RuleStartState) rt.target).isPrecedenceRule)
			? new PrecNode(rt.precedence, cfg.prec)
			: cfg.prec;
		cw.enqueue(new SimConfig(rt.target, nextCtx, nextPrec, cfg.ruleDepth + 1, cfg.opaquePred));
	}

	private static void enqueuePredicateTransition(@NotNull Parser recognizer,
												   @NotNull PredicateTransition pt,
												   @NotNull SimConfig cfg,
												   boolean allowLiveSempred,
												   @NotNull ClosureWork cw)
	{
		boolean allowListed = allowLiveSempred && !pt.isCtxDependent
			&& PredicateAllowListMatcher.isAllowListed(recognizer, pt.getPredicate());
		if (allowListed) {
			if (recognizer.sempred(null, pt.ruleIndex, pt.predIndex)) {
				cw.enqueue(new SimConfig(pt.target, cfg.ctx, cfg.prec, cfg.ruleDepth, cfg.opaquePred));
			}
		}
		else {
			cw.anyOpaque = true;
			cw.enqueue(new SimConfig(pt.target, cfg.ctx, cfg.prec, cfg.ruleDepth, true));
		}
	}
}
