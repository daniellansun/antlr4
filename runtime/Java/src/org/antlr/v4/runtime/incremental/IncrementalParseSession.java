/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession.SpliceInterval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.runtime.tree.green.RedCursor;

import java.util.Objects;

/**
 * Formally sound incremental {@code ALL(*)} parse-session coordinator enforcing
 * Invariants {@code P-1}–{@code P-7} via a zero-allocation monotonic
 * {@link OldTreeCursor} over the previous {@link GreenCst} ({@code NG11}).
 *
 * @since 4.13.2.25
 */
public final class IncrementalParseSession implements GreenCstBuilder.ReuseHook {
	/** Minimum token width and subtree count required for subtree reuse ({@code P-6}). */
	public static final int MIN_REUSE_GRANULARITY = 4;

	@NotNull private final ATN atn;
	private final boolean atnPure;
	@Nullable private GreenCst previousCst;
	@Nullable private PredictionMode lastPredictionMode;
	private int lastAtnStructuralEpoch = Integer.MIN_VALUE;
	@Nullable private PredictionMode activePredictionMode;
	private int activeAtnStructuralEpoch;
	@Nullable private IncrementalTokenStream activeStream;
	@Nullable private Parser activeParser;
	@Nullable private SpliceInterval[] spliceIntervals;
	private int oldEofTokIdx = -1;
	private boolean eofAppended;
	private int nextUnattachedRawTok;
	@Nullable private OldTreeCursor cursor;

	// Telemetry counters for current parse.
	private int reusedSubtreeCount;
	private long reusedNodeCount;
	@Nullable private Parser cachedSimParser;
	@Nullable private IncrementalParserATNSimulator cachedSim;
	private int lastSpliceIdx;

	/**
	 * Creates an incremental parse session for parser {@code atn}.
	 *
	 * @param atn parser ATN
	 * @throws NullPointerException if {@code atn} is {@code null}
	 */
	public IncrementalParseSession(@NotNull ATN atn) {
		this(atn, null);
	}

	/**
	 * Creates an incremental parse session verifying static {@code P-1} purity
	 * against {@code atn} and optional {@code parser} predicate allow-list metadata.
	 *
	 * @param atn parser ATN
	 * @param parser optional parser supplying predicate allow-list text
	 * @throws NullPointerException if {@code atn} is {@code null}
	 */
	public IncrementalParseSession(@NotNull ATN atn, @Nullable Parser parser) {
		this.atn = Objects.requireNonNull(atn, "atn");
		this.atnPure = verifyAtnPurity(atn, parser);
	}

	@NotNull
	IncrementalParserATNSimulator getOrCreateSimulator(@NotNull Parser parser,
													   @Nullable ParserATNSimulator savedInterp)
	{
		IncrementalParserATNSimulator sim;
		if (cachedSimParser == parser && cachedSim != null) {
			sim = cachedSim;
		}
		else {
			sim = new IncrementalParserATNSimulator(parser, parser.getATN());
			cachedSimParser = parser;
			cachedSim = sim;
		}
		if (savedInterp != null && savedInterp != sim) {
			sim.copyConfigurationFrom(savedInterp);
		}
		return sim;
	}

	/**
	 * Returns {@code true} iff the parser ATN satisfied static Invariant {@code P-1}.
	 *
	 * @return {@code true} if the parser ATN is incremental-pure
	 */
	public boolean isAtnPure() {
		return atnPure;
	}

	/**
	 * Returns the latest completed {@link GreenCst}, or {@code null} before the first parse.
	 *
	 * @return latest committed green CST, or {@code null}
	 */
	@Nullable
	public GreenCst getPreviousCst() {
		return previousCst;
	}

	/**
	 * Returns the number of subtrees reused during the most recent incremental parse.
	 *
	 * @return reused subtree count
	 */
	public int getLastReusedSubtreeCount() {
		return reusedSubtreeCount;
	}

	/**
	 * Returns the total logical nodes reused during the most recent incremental parse.
	 *
	 * @return reused node count
	 */
	public long getLastReusedNodeCount() {
		return reusedNodeCount;
	}

	/**
	 * Prepares this session for a new incremental parse pass over {@code tokenStream}
	 * using {@code lexResult}'s exported {@link SpliceInterval}s.
	 *
	 * <p>Automatically disables subtree reuse whenever {@link PredictionMode} or
	 * the {@link ATN}'s structural epoch changed since the committed baseline.</p>
	 *
	 * @param parser active parser
	 * @param tokenStream active incremental token stream
	 * @param lexResult lexer result containing untouched splice intervals
	 * @param eofAppended {@code true} if an edit appended or modified at document EOF
	 * @throws NullPointerException if {@code parser}, {@code tokenStream}, or {@code lexResult} is {@code null}
	 */
	public void beginIncrementalParse(@NotNull Parser parser,
									  @NotNull IncrementalTokenStream tokenStream,
									  @NotNull IncrementalLexerSession.LexResult lexResult,
									  boolean eofAppended)
	{
		Objects.requireNonNull(parser, "parser");
		Objects.requireNonNull(tokenStream, "tokenStream");
		Objects.requireNonNull(lexResult, "lexResult");
		this.activeParser = parser;
		this.activeStream = tokenStream;
		this.spliceIntervals = lexResult.spliceIntervals;
		this.oldEofTokIdx = lexResult.oldEofTokIdx;
		this.eofAppended = eofAppended;
		this.nextUnattachedRawTok = 0;
		this.lastSpliceIdx = 0;
		this.reusedSubtreeCount = 0;
		this.reusedNodeCount = 0;
		ParserATNSimulator interp = parser.getInterpreter();
		PredictionMode curMode = interp != null ? interp.getPredictionMode() : PredictionMode.LL;
		int curEpoch = org.antlr.v4.runtime.atn.ATNSimulator.getStructuralEpoch(atn);
		this.activePredictionMode = curMode;
		this.activeAtnStructuralEpoch = curEpoch;
		boolean configCompatible = (lastPredictionMode == null || lastPredictionMode == curMode)
			&& (lastAtnStructuralEpoch == Integer.MIN_VALUE || lastAtnStructuralEpoch == curEpoch);
		if (previousCst != null && atnPure && configCompatible && lexResult.incrementalUsed
			&& lexResult.spliceIntervals.length > 0 && previousCst.getRootIndex() != GreenSlab.NONE) {
			this.cursor = new OldTreeCursor(previousCst);
		}
		else {
			this.cursor = null;
		}
	}

	/**
	 * Updates the next unattached raw token index (leading trivia start boundary)
	 * maintained by the active green CST driver or interpreter.
	 *
	 * @param rawIdx next unattached raw stream token index ({@code >= 0})
	 * @throws IllegalArgumentException if {@code rawIdx < 0}
	 * @since 4.13.2.25
	 */
	public void setNextUnattachedRawToken(int rawIdx) {
		if (rawIdx < 0) {
			throw new IllegalArgumentException("rawIdx must be >= 0: " + rawIdx);
		}
		this.nextUnattachedRawTok = rawIdx;
	}

	/**
	 * Returns the current unattached raw token index tracked by this session.
	 *
	 * @return next unattached raw stream token index
	 * @since 4.13.2.25
	 */
	public int getNextUnattachedRawToken() {
		return nextUnattachedRawTok;
	}

	/**
	 * Commits {@code newCst} as the baseline for the next edit cycle and clears
	 * transient per-parse references so streams and parsers can be collected.
	 *
	 * @param newCst completed immutable green CST
	 * @throws NullPointerException if {@code newCst} is {@code null}
	 */
	public void commitParse(@NotNull GreenCst newCst) {
		this.previousCst = Objects.requireNonNull(newCst, "newCst");
		if (this.activePredictionMode != null) {
			this.lastPredictionMode = this.activePredictionMode;
			this.lastAtnStructuralEpoch = this.activeAtnStructuralEpoch;
		}
		else {
			this.lastAtnStructuralEpoch = org.antlr.v4.runtime.atn.ATNSimulator.getStructuralEpoch(atn);
		}
		clearActiveReferences();
	}

	/**
	 * Aborts an in-progress parse without overwriting {@link #getPreviousCst()},
	 * releasing transient parser, stream, splice-interval, and cursor references.
	 *
	 * @since 4.13.2.25
	 */
	public void abortParse() {
		clearActiveReferences();
	}

	private void clearActiveReferences() {
		this.activeParser = null;
		this.activeStream = null;
		this.spliceIntervals = null;
		this.cursor = null;
		this.activePredictionMode = null;
	}

	@Override
	public boolean tryReuse(@NotNull GreenCstBuilder builder, int ruleIndex, int invState, int entryPrecedence) {
		OldTreeCursor cur = this.cursor;
		IncrementalTokenStream stream = this.activeStream;
		Parser parser = this.activeParser;
		SpliceInterval[] intervals = this.spliceIntervals;
		if (cur == null || stream == null || intervals == null || intervals.length == 0) {
			return false;
		}
		// P-1 & P-5: forbid reuse when listeners attached or parser is recovering from error.
		if (parser != null && (FlatCstParserSupport.hasParseListeners(parser)
			|| FlatCstParserSupport.isInErrorRecoveryMode(parser))) {
			return false;
		}

		int newSyntaxTokIdx = stream.index();
		SpliceInterval iv = findSpliceForNewToken(intervals, newSyntaxTokIdx);
		if (iv == null) {
			return false;
		}
		int oldSyntaxTokIdx = newSyntaxTokIdx - iv.deltaTok;
		int expectedOldFullStart = nextUnattachedRawTok - iv.deltaTok;
		if (oldSyntaxTokIdx < iv.oldTokStart || oldSyntaxTokIdx >= iv.oldTokEndExclusive
			|| expectedOldFullStart < iv.oldTokStart || expectedOldFullStart > oldSyntaxTokIdx) {
			return false;
		}

		boolean isPrecRule = ruleIndex >= 0 && ruleIndex < atn.ruleToStartState.length
			&& atn.ruleToStartState[ruleIndex] != null
			&& atn.ruleToStartState[ruleIndex].isPrecedenceRule;

		if (!cur.seekCandidate(expectedOldFullStart, oldSyntaxTokIdx, ruleIndex, entryPrecedence, isPrecRule)) {
			return false;
		}

		GreenSlab slab = cur.getSlab();
		int nodeIdx = cur.getNodeIndex();
		int flags = slab.getMetaFlags(nodeIdx);

		// P-5: exclude error-recovered and EOF-containing subtrees.
		if ((flags & (GreenSlab.FLAG_HAS_ERROR | GreenSlab.FLAG_HAS_EOF)) != 0) {
			cur.descendOrSkip();
			return false;
		}
		// P-4: refuse reuse when decision required caller context (reqCtxDepth > 0).
		if (slab.getRequiredContextDepth(nodeIdx) > 0) {
			cur.descendOrSkip();
			return false;
		}
		// P-6: granularity floor avoids overhead on tiny leaf rules.
		int subCount = slab.getSubtreeCount(nodeIdx);
		int tokWidth = slab.getTokenWidth(nodeIdx);
		if (subCount < MIN_REUSE_GRANULARITY || tokWidth < MIN_REUSE_GRANULARITY) {
			cur.descendOrSkip();
			return false;
		}

		// P-3: verify full token span + lookahead delta + trailing boundary stay strictly inside ONE SpliceInterval.
		int oldFullStart = cur.getAbsTokStart();
		int oldFullStop = oldFullStart + tokWidth - 1;
		int lkDelta = slab.getLookaheadTokDelta(nodeIdx);
		if (lkDelta == Integer.MAX_VALUE) {
			cur.descendOrSkip();
			return false;
		}
		long reqStopLong = Math.max((long) oldFullStop + (long) lkDelta, (long) oldFullStop + 1L);
		if (reqStopLong >= iv.oldTokEndExclusive || oldFullStart < iv.oldTokStart) {
			cur.descendOrSkip();
			return false;
		}
		int reqStop = (int) reqStopLong;
		if (eofAppended && oldEofTokIdx >= 0 && reqStop >= oldEofTokIdx) {
			cur.descendOrSkip();
			return false;
		}

		// Verify mapped leading trivia start aligns strictly with next unattached raw token (bijective trivia).
		int mappedFullStart = oldFullStart + iv.deltaTok;
		if (mappedFullStart != nextUnattachedRawTok) {
			cur.descendOrSkip();
			return false;
		}
		if (mappedFullStart != newSyntaxTokIdx
			&& stream.nextOnChannelIndex(mappedFullStart) != newSyntaxTokIdx) {
			cur.descendOrSkip();
			return false;
		}

		// P-7: splice KIND_SLICE_REF, advance stream cursor & watermark, restore parser state.
		int mappedStopTok = oldFullStop + iv.deltaTok;
		int mappedMaxRead = oldFullStop + lkDelta + iv.deltaTok;
		builder.appendReusedSlice(slab, nodeIdx, mappedStopTok, mappedMaxRead);
		this.nextUnattachedRawTok = mappedStopTok + 1;
		int nextSyntax = stream.nextOnChannelIndex(mappedStopTok + 1);
		stream.seekRawWithoutWatermark(nextSyntax);
		stream.recordReadWatermark(mappedMaxRead);
		if (parser != null && invState >= 0) {
			parser.setState(invState);
		}
		cur.skipCurrent();
		reusedSubtreeCount++;
		reusedNodeCount += subCount;
		return true;
	}

	@Nullable
	private SpliceInterval findSpliceForNewToken(@NotNull SpliceInterval[] intervals, int newTokIdx) {
		int idx = lastSpliceIdx;
		if (idx < intervals.length) {
			SpliceInterval cur = intervals[idx];
			if (newTokIdx >= cur.newTokStart() && newTokIdx < cur.newTokEndExclusive()) {
				return cur;
			}
			int next = idx + 1;
			if (next < intervals.length) {
				SpliceInterval nxt = intervals[next];
				if (newTokIdx >= nxt.newTokStart() && newTokIdx < nxt.newTokEndExclusive()) {
					lastSpliceIdx = next;
					return nxt;
				}
			}
		}
		int lo = 0;
		int hi = intervals.length - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			SpliceInterval iv = intervals[mid];
			if (newTokIdx < iv.newTokStart()) {
				hi = mid - 1;
			}
			else if (newTokIdx >= iv.newTokEndExclusive()) {
				lo = mid + 1;
			}
			else {
				lastSpliceIdx = mid;
				return iv;
			}
		}
		return null;
	}

	/**
	 * Static Invariant {@code P-1} verifier: proves the parser ATN has zero
	 * user {@link ActionTransition}s and zero context-dependent, lookbehind
	 * ({@code k <= 0}), or un-allow-listed {@link PredicateTransition}s.
	 *
	 * @param atn parser ATN to verify
	 * @param parser optional parser supplying predicate allow-list metadata
	 * @return {@code true} iff {@code atn} satisfies static incremental purity
	 */
	public static boolean verifyAtnPurity(@NotNull ATN atn, @Nullable Parser parser) {
		Objects.requireNonNull(atn, "atn");
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof ActionTransition) {
					if (isSyntheticLeftRecPreambleAction(atn, s, (ActionTransition) tr)) {
						continue;
					}
					return false;
				}
				if (tr instanceof PredicateTransition) {
					PredicateTransition pt = (PredicateTransition) tr;
					if (pt.isCtxDependent) {
						return false;
					}
					if (parser == null
						|| !PredicateAllowListMatcher.isForwardOnlyAllowListed(parser, pt.getPredicate())) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/**
	 * Identifies strictly the single empty {@code {}} preamble action inserted
	 * by {@code LeftRecursiveRules.stg} at the entry of a precedence rule's
	 * primary block. Any user action—even at the start of primary alt 0—lives
	 * at a distinct downstream ATN state and is rejected.
	 */
	private static boolean isSyntheticLeftRecPreambleAction(@NotNull ATN atn,
															@NotNull ATNState state,
															@NotNull ActionTransition at)
	{
		if (at.actionIndex != -1 || at.isCtxDependent) {
			return false;
		}
		int r = state.ruleIndex;
		if (r < 0 || atn.ruleToStartState == null || r >= atn.ruleToStartState.length) {
			return false;
		}
		RuleStartState rs = atn.ruleToStartState[r];
		if (rs == null || !rs.isPrecedenceRule || rs.getNumberOfTransitions() == 0) {
			return false;
		}
		ATNState entry = rs.transition(0).target;
		if (entry == null) {
			return false;
		}
		if (entry instanceof org.antlr.v4.runtime.atn.BlockStartState) {
			return entry.getNumberOfTransitions() > 0 && entry.transition(0).target == state;
		}
		return entry == state;
	}

	/**
	 * Monotonic zero-hash-table cursor over {@code G_0} skipping preceding
	 * subtrees in {@code O(1)} and descending only into dirty ancestors ({@code P-7}).
	 */
	private static final class OldTreeCursor {
		private final RedCursor red;
		private boolean exhausted;

		OldTreeCursor(@NotNull GreenCst oldCst) {
			this.red = oldCst.newRedCursor();
			this.exhausted = !red.isValid();
		}

		GreenSlab getSlab() {
			return red.getSlab();
		}

		int getNodeIndex() {
			return red.getNodeIndex();
		}

		int getAbsTokStart() {
			return red.getAbsTokStart();
		}

		boolean seekCandidate(int expectedOldFullStart,
							  int targetOldSyntaxTok,
							  int ruleIndex,
							  int entryPrec,
							  boolean isPrecRule)
		{
			while (!exhausted) {
				int tokStart = red.getAbsTokStart();
				int tokWidth = red.getTokenWidth();
				int tokEnd = tokStart + tokWidth;

				// 1. Subtree ends at or before targetOldSyntaxTok -> skip entire subtree in O(1).
				if (tokEnd <= targetOldSyntaxTok) {
					skipCurrent();
					continue;
				}
				// 2. Subtree starts strictly AFTER expectedOldFullStart -> no descendant can start at expectedOldFullStart.
				if (tokStart > expectedOldFullStart) {
					return false;
				}
				// 3. Subtree covers targetOldSyntaxTok with tokStart <= expectedOldFullStart.
				if (red.getKind() == GreenSlab.KIND_RULE) {
					if (tokStart == expectedOldFullStart) {
						GreenSlab slab = red.getSlab();
						int idx = red.getNodeIndex();
						boolean ruleMatch = slab.getRuleIndex(idx) == ruleIndex
							&& slab.getEntryPrecedence(idx) == entryPrec
							&& (!isPrecRule || slab.hasFlag(idx, GreenSlab.FLAG_IS_LEFT_REC_ROOT));
						if (ruleMatch) {
							return true;
						}
					}
					// Descend into enclosing ancestor rule (including same-rule outer ancestors starting earlier).
					if (red.moveToFirstChild()) {
						continue;
					}
					skipCurrent();
					continue;
				}
				// Leaf covering targetOldSyntaxTok (not a rule): cannot match a rule entry.
				return false;
			}
			return false;
		}

		void descendOrSkip() {
			if (!exhausted && !red.moveToFirstChild()) {
				skipCurrent();
			}
		}

		void skipCurrent() {
			if (exhausted) {
				return;
			}
			while (!red.moveToNextSibling()) {
				if (!red.moveToParent()) {
					exhausted = true;
					return;
				}
			}
		}
	}
}
