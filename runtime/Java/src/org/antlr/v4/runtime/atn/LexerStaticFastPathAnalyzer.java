/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Package-private pure-ATN static analyzer for lexer DFA states prior to safe
 * publication: discovers non-CR/LF ASCII self-loop masks, statically acyclic
 * states ({@link DFAState#markStaticAcyclic()}), and sealed leading whitespace
 * {@code -> skip} / {@code -> channel(c)} fast-skip masks (including lossless
 * Windows CRLF / bare-CR self-loop proofs).
 */
final class LexerStaticFastPathAnalyzer {

	private static final int[] FAST_SKIP_PROBE_CHARS = { ' ', '\t', '\f' };

	/** Result codes for {@link #preScanLoopCandidates}. */
	private static final int PRESCAN_BAILOUT = -1;
	private static final int PRESCAN_ACYCLIC = 0;
	private static final int PRESCAN_CANDIDATE = 1;

	/** Bit flags tracking which fast-skip categories have been published in a scan. */
	private static final int FOUND_SKIP = 1;
	private static final int FOUND_HIDDEN = 2;

	/**
	 * Immutable per-mode snapshot of pure-ATN static start-state analysis
	 * cached on {@link ATN#lexerModeStartSummaries} across {@link ATN#clearDFA()}
	 * cycles. Keyed by structural epoch, mode start state, and start closure so
	 * synthetic test closures never collide with authentic mode start states.
	 */
	static final class ModeStartSummary {
		final int structuralEpoch;
		final ATNState atnStartState;
		final ATNConfigSet startConfigs;
		final boolean startAcyclic;
		final boolean startEofError;
		final long startSelfLo;
		final long startSelfHi;
		final boolean startSelfSealed;
		final long fastSkipPublishLo;
		final boolean fastSkipCrSelfLoops;
		final long fastHiddenPublishLo;
		final int fastHiddenChannel;
		final boolean fastHiddenCrSelfLoops;

		/**
		 * Copies the epoch and closure and unpacks {@code startSelfMasks} and {@code fastMasks}.
		 *
		 * @param structuralEpoch ATN epoch this snapshot belongs to
		 * @param atnStartState mode start state, or {@code null}
		 * @param startConfigs closure that keys the snapshot
		 * @param startAcyclic whether the start state is statically acyclic
		 * @param startSelfMasks two-word ASCII self-loop mask, or {@code null}
		 * @param startSelfSealed whether that self-loop mask is complete
		 * @param fastMasks five words: skip mask, skip CR flag, hidden mask, channel, hidden CR flag
		 */
		ModeStartSummary(int structuralEpoch,
						 @Nullable ATNState atnStartState,
						 @NotNull ATNConfigSet startConfigs,
						 boolean startAcyclic,
						 @Nullable long[] startSelfMasks,
						 boolean startSelfSealed,
						 @NotNull long[] fastMasks)
		{
			this.structuralEpoch = structuralEpoch;
			this.atnStartState = atnStartState;
			this.startConfigs = startConfigs;
			this.startAcyclic = startAcyclic;
			this.startEofError = (fastMasks[1] & 2L) != 0L;
			this.startSelfLo = startSelfMasks != null ? startSelfMasks[0] : 0L;
			this.startSelfHi = startSelfMasks != null ? startSelfMasks[1] : 0L;
			this.startSelfSealed = startSelfSealed;
			this.fastSkipPublishLo = fastMasks[0];
			this.fastSkipCrSelfLoops = (fastMasks[1] & 1L) != 0L;
			this.fastHiddenPublishLo = fastMasks[2];
			this.fastHiddenChannel = (int) fastMasks[3];
			this.fastHiddenCrSelfLoops = fastMasks[4] != 0L;
		}

		/**
		 * Returns whether this snapshot is for {@code epoch}, {@code startState}, and {@code configs}.
		 *
		 * @param epoch ATN structural epoch
		 * @param startState mode start state, or {@code null}
		 * @param configs start closure to compare
		 * @return {@code true} when epoch, state identity, and closure equality all match
		 */
		boolean matches(int epoch, @Nullable ATNState startState, @NotNull ATNConfigSet configs) {
			return structuralEpoch == epoch && atnStartState == startState && startConfigs.equals(configs);
		}

		/**
		 * Copies this snapshot's acyclic, self-loop, skip, and hidden masks onto {@code dfa} and {@code ds0}.
		 *
		 * @param dfa mode DFA that receives skip and hidden masks
		 * @param ds0 start state that receives the acyclic or self-loop mark
		 */
		void applyTo(@NotNull DFA dfa, @NotNull DFAState ds0) {
			if (startEofError) {
				ds0.markStaticEofError();
			}
			if (startAcyclic) {
				ds0.markStaticAcyclic();
			}
			else if ((startSelfLo | startSelfHi) != 0L || startSelfSealed) {
				ds0.initStaticAsciiSelfLoop(startSelfLo, startSelfHi, startSelfSealed);
			}
			if (fastSkipPublishLo != 0L) {
				dfa.initStaticFastSkipLo(fastSkipPublishLo, fastSkipCrSelfLoops);
			}
			if (fastHiddenPublishLo != 0L && fastHiddenChannel >= 0) {
				dfa.initStaticFastHiddenLo(fastHiddenPublishLo, fastHiddenChannel, fastHiddenCrSelfLoops);
			}
		}
	}

	private LexerStaticFastPathAnalyzer() {
	}

	/**
	 * Analyzes a newly constructed lexer {@link DFAState} prior to publication,
	 * installing static ASCII self-loop masks or marking the state statically
	 * acyclic with respect to non-CR/LF ASCII self-loops ({@code (lo | hi) == 0L})
	 * when zero bailouts prove no such self-loop can exist.
	 *
	 * @param sim lexer simulator that owns the ATN
	 * @param state DFA state about to be published
	 */
	static void analyzeState(@NotNull LexerATNSimulator sim, @NotNull DFAState state) {
		if (state.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
			state.markStaticAcyclic();
			state.markStaticEofError();
			return;
		}
		if (ColdDfaSupport.isStaticEofError(state)) {
			state.markStaticEofError();
		}
		computeStaticAsciiSelfLoop(sim, state, false, true);
	}

	/**
	 * Analyzes a non-predicated lexer mode start state ({@link DFA#s0}) prior
	 * to publication, installing static ASCII self-loop metadata and discovering
	 * sealed {@code -> skip} / {@code -> channel(c)} leading whitespace masks.
	 * Reuses the immutable per-mode {@link ATN#lexerModeStartSummaries} snapshot
	 * in O(1) across {@link ATN#clearDFA()} cycles.
	 *
	 * @param sim lexer simulator that owns the mode
	 * @param dfa mode DFA being published
	 * @param ds0 mode start state
	 */
	static void analyzeStaticStartState(@NotNull LexerATNSimulator sim,
										@NotNull DFA dfa,
										@NotNull DFAState ds0)
	{
		final ATN atn = sim.atn;
		final int mode = sim.mode;
		final int epoch = atn.structuralEpoch();
		ModeStartSummary[] cache = atn.lexerModeStartSummaries;
		if (cache != null && mode >= 0 && mode < cache.length) {
			ModeStartSummary cached = cache[mode];
			if (cached != null && cached.matches(epoch, dfa.atnStartState, ds0.configs)) {
				cached.applyTo(dfa, ds0);
				return;
			}
		}
		long[] startSelfMasks = null;
		if (ds0.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
			ds0.markStaticAcyclic();
			ds0.markStaticEofError();
		}
		else {
			if (ColdDfaSupport.isStaticEofError(ds0)) {
				ds0.markStaticEofError();
			}
			startSelfMasks = computeStaticAsciiSelfLoop(sim, ds0, false, true);
		}
		long[] fastMasks = new long[] { 0L, 0L, 0L, -1L, 0L };
		computeStaticFastSkipAndHidden(sim, dfa, ds0, fastMasks);
		if (mode >= 0 && mode < atn.modeToStartState.size() && !ds0.configs.isEmpty()) {
			if (ds0.isStaticEofError()) {
				fastMasks[1] |= 2L;
			}
			publishModeStartSummary(atn, mode, new ModeStartSummary(
				epoch, dfa.atnStartState, ds0.configs,
				ds0.isStaticAcyclic(), startSelfMasks, ds0.isAsciiSelfComplete(), fastMasks));
		}
	}

	private static void publishModeStartSummary(@NotNull ATN atn, int mode, @NotNull ModeStartSummary summary) {
		synchronized (atn.modeToPredEdgesLock) {
			if (atn.structuralEpoch() != summary.structuralEpoch) {
				return;
			}
			int count = Math.max(atn.modeToStartState.size(), mode + 1);
			ModeStartSummary[] existing = atn.lexerModeStartSummaries;
			ModeStartSummary[] updated = existing != null
				? Arrays.copyOf(existing, count)
				: new ModeStartSummary[count];
			updated[mode] = summary;
			atn.lexerModeStartSummaries = updated;
		}
	}

	static void computeStaticFastSkipAndHidden(@NotNull LexerATNSimulator sim,
											   @NotNull DFA dfa,
											   @NotNull DFAState ds0)
	{
		computeStaticFastSkipAndHidden(sim, dfa, ds0, null);
	}

	private static int availableFastCategories(@NotNull ATN atn) {
		LexerAction[] actions = atn.lexerActions;
		if (actions == null || actions.length == 0) {
			return FOUND_SKIP | FOUND_HIDDEN;
		}
		int avail = 0;
		for (int i = 0; i < actions.length; i++) {
			LexerAction a = actions[i];
			if (a instanceof LexerSkipAction) {
				avail |= FOUND_SKIP;
			}
			else if (a instanceof LexerChannelAction) {
				avail |= FOUND_HIDDEN;
			}
			if (avail == (FOUND_SKIP | FOUND_HIDDEN)) {
				break;
			}
		}
		return avail;
	}

	private static void computeStaticFastSkipAndHidden(@NotNull LexerATNSimulator sim,
													   @NotNull DFA dfa,
													   @NotNull DFAState ds0,
													   @Nullable long[] publishedOut)
	{
		final ATNConfigSet src = ds0.configs;
		if (ds0.isAcceptState() || !isPredicateAndOffsetFree(src)) {
			return;
		}
		final int targetMask = availableFastCategories(sim.atn);
		if (targetMask == 0) {
			return;
		}
		OrderedATNConfigSet reach = new OrderedATNConfigSet(8);
		OrderedATNConfigSet verify = new OrderedATNConfigSet(8);
		int foundMask = 0;
		long coveredChars = 0L;
		for (int pi = 0; pi < FAST_SKIP_PROBE_CHARS.length && (foundMask & targetMask) != targetMask; pi++) {
			int ch = FAST_SKIP_PROBE_CHARS[pi];
			if (((coveredChars >>> ch) & 1L) != 0L) {
				continue;
			}
			long published = probeFastSkipOrHiddenChar(sim, dfa, src, reach, verify, ch, foundMask, publishedOut);
			if (published != 0L) {
				coveredChars |= published;
				foundMask |= (published < 0L ? FOUND_HIDDEN : FOUND_SKIP);
			}
		}
	}

	/**
	 * Probes {@code ch} for a sealed leading {@code -> skip} or single-channel
	 * {@code -> channel(c)} whitespace fast-skip mask. Returns {@code 0L} when
	 * nothing is published; otherwise returns the covered low-ASCII bitmask
	 * (with sign bit set for {@link #FOUND_HIDDEN} and clear for
	 * {@link #FOUND_SKIP}; bit 63 is never a valid whitespace probe char).
	 */
	private static long probeFastSkipOrHiddenChar(@NotNull LexerATNSimulator sim,
												  @NotNull DFA dfa,
												  @NotNull ATNConfigSet src,
												  @NotNull OrderedATNConfigSet reach,
												  @NotNull OrderedATNConfigSet verify,
												  int ch,
												  int foundMask,
												  @Nullable long[] publishedOut)
	{
		reach.clear();
		if (!computeStaticReachNoPred(sim, src, ch, reach) || reach.isEmpty()) {
			return 0L;
		}
		ATNConfig winner = findFirstRuleStop(reach);
		if (winner == null) {
			return 0L;
		}
		LexerActionExecutor exec = winner.getLexerActionExecutor();
		if (exec == null) {
			return 0L;
		}
		boolean isSkip = exec.isSingleSkip();
		int singleCh = isSkip ? -1 : exec.getSingleChannel();
		int categoryBit = isSkip ? FOUND_SKIP : FOUND_HIDDEN;
		if ((!isSkip && singleCh < 0) || (foundMask & categoryBit) != 0) {
			return 0L;
		}
		int tokenType = sim.atn.ruleToTokenType[winner.getState().ruleIndex];
		if (!isSkip && tokenType == Token.EOF) {
			return 0L;
		}
		long publishedMask = tryPublishFastSkipOrHidden(
			sim, dfa, src, reach, verify, ch, tokenType, exec, isSkip, singleCh, publishedOut);
		if (publishedMask == 0L) {
			return 0L;
		}
		return isSkip ? (publishedMask & ~(1L << 63)) : (publishedMask | (1L << 63));
	}

	private static long tryPublishFastSkipOrHidden(@NotNull LexerATNSimulator sim,
												   @NotNull DFA dfa,
												   @NotNull ATNConfigSet src,
												   @NotNull OrderedATNConfigSet reach,
												   @NotNull OrderedATNConfigSet verify,
												   int ch,
												   int tokenType,
												   @NotNull LexerActionExecutor exec,
												   boolean isSkip,
												   int singleCh,
												   @Nullable long[] publishedOut)
	{
		DFAState probe = new DFAState(dfa, reach);
		probe.setAcceptState(new AcceptStateInfo(tokenType, exec));
		probe.initStaticAsciiSelfLoop(0L, 0L, false);
		final long[] sig = new long[128];
		final long[] uniqSigs = new long[128];
		final int[] uniqRep = new int[128];
		boolean crLfSealed = true;
		long[] proven = computeStaticAsciiSelfLoop(sim, probe, false, false, sig, uniqSigs, uniqRep);
		if (proven == null || !probe.isAsciiSelfComplete()) {
			crLfSealed = false;
			probe.initStaticAsciiSelfLoop(0L, 0L, false);
			Arrays.fill(sig, 0L);
			proven = computeStaticAsciiSelfLoop(sim, probe, true, false, sig, uniqSigs, uniqRep);
		}
		if (proven == null || !probe.isAsciiSelfComplete() || proven[1] != 0L) {
			return 0L;
		}
		long maskLo = proven[0];
		if (((maskLo >>> ch) & 1L) == 0L || !allMaskBitsReachTarget(sim, src, reach, verify, maskLo, ch)) {
			return 0L;
		}
		long updatedMask = extendMaskWithLf(sim, src, reach, verify, maskLo);
		if (updatedMask == -1L) {
			return 0L;
		}
		boolean crSelfLoops = !crLfSealed && provesCrSelfLoop(sim, src, reach, verify);
		long publishLo = crLfSealed ? updatedMask : (updatedMask | (1L << '\r'));
		if (isSkip) {
			dfa.initStaticFastSkipLo(publishLo, crSelfLoops);
			if (publishedOut != null) {
				publishedOut[0] = publishLo;
				publishedOut[1] = crSelfLoops ? 1L : 0L;
			}
		}
		else {
			dfa.initStaticFastHiddenLo(publishLo, singleCh, crSelfLoops);
			if (publishedOut != null) {
				publishedOut[2] = publishLo;
				publishedOut[3] = singleCh;
				publishedOut[4] = crSelfLoops ? 1L : 0L;
			}
		}
		return updatedMask;
	}

	private static boolean allMaskBitsReachTarget(@NotNull LexerATNSimulator sim,
												  @NotNull ATNConfigSet src,
												  @NotNull OrderedATNConfigSet reach,
												  @NotNull OrderedATNConfigSet verify,
												  long maskLo,
												  int alreadyVerifiedChar)
	{
		long rem = maskLo;
		while (rem != 0L) {
			int bit = Long.numberOfTrailingZeros(rem);
			rem &= rem - 1L;
			if (bit == alreadyVerifiedChar) {
				continue;
			}
			verify.clear();
			if (!computeStaticReachNoPred(sim, src, bit, verify) || !verify.equals(reach)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Verifies {@code '\n'} behavior on {@code reach}: returns {@code maskLo}
	 * unchanged if {@code '\n'} transitions to ERROR, {@code maskLo | (1L << '\n')}
	 * if {@code '\n'} deterministically self-loops from both {@code src} and
	 * {@code reach}, or {@code -1L} if {@code '\n'} transitions elsewhere or aborts.
	 */
	private static long extendMaskWithLf(@NotNull LexerATNSimulator sim,
										 @NotNull ATNConfigSet src,
										 @NotNull OrderedATNConfigSet reach,
										 @NotNull OrderedATNConfigSet verify,
										 long maskLo)
	{
		verify.clear();
		if (!computeStaticReachNoPred(sim, reach, '\n', verify)) {
			return -1L;
		}
		if (verify.isEmpty()) {
			return maskLo;
		}
		if (!verify.equals(reach)) {
			return -1L;
		}
		verify.clear();
		if (!computeStaticReachNoPred(sim, src, '\n', verify) || !verify.equals(reach)) {
			return -1L;
		}
		return maskLo | (1L << '\n');
	}

	private static boolean provesCrSelfLoop(@NotNull LexerATNSimulator sim,
											@NotNull ATNConfigSet src,
											@NotNull OrderedATNConfigSet reach,
											@NotNull OrderedATNConfigSet verify)
	{
		verify.clear();
		if (!computeStaticReachNoPred(sim, reach, '\r', verify) || !verify.equals(reach)) {
			return false;
		}
		verify.clear();
		return computeStaticReachNoPred(sim, src, '\r', verify) && verify.equals(reach);
	}

	private static boolean isPredicateAndOffsetFree(@NotNull ATNConfigSet src) {
		if (src.isEmpty()) {
			return false;
		}
		for (int i = 0, n = src.size(); i < n; i++) {
			ATNConfig c = src.get(i);
			if (c.getSemanticContext() != SemanticContext.NONE) {
				return false;
			}
			LexerActionExecutor exec = c.getLexerActionExecutor();
			if (exec != null && exec.fixOffsetBeforeMatch(0) != exec) {
				return false;
			}
		}
		return true;
	}

	@Nullable
	private static ATNConfig findFirstRuleStop(@NotNull ATNConfigSet configs) {
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getState().stateType == ATNState.RULE_STOP) {
				return c;
			}
		}
		return null;
	}

	@Nullable
	static long[] computeStaticAsciiSelfLoop(@NotNull LexerATNSimulator sim,
											 @NotNull DFAState state,
											 boolean ignoreCrLfForSeal,
											 boolean markAcyclicIfZeroBailout)
	{
		return computeStaticAsciiSelfLoop(sim, state, ignoreCrLfForSeal, markAcyclicIfZeroBailout, null, null, null);
	}

	@Nullable
	private static long[] computeStaticAsciiSelfLoop(@NotNull LexerATNSimulator sim,
													 @NotNull DFAState state,
													 boolean ignoreCrLfForSeal,
													 boolean markAcyclicIfZeroBailout,
													 @Nullable long[] sigBuf,
													 @Nullable long[] uniqSigBuf,
													 @Nullable int[] uniqRepBuf)
	{
		final ATNConfigSet src = state.configs;
		final int nConfigs = src.size();
		if (nConfigs == 0) {
			return null;
		}
		int preScan = preScanLoopCandidates(sim.atn, src, nConfigs);
		if (preScan != PRESCAN_CANDIDATE) {
			if (preScan == PRESCAN_ACYCLIC && markAcyclicIfZeroBailout) {
				state.markStaticAcyclic();
			}
			return null;
		}

		final long[] sig = sigBuf != null ? sigBuf : new long[128];
		boolean sealedCandidate = buildAsciiSignatures(src, nConfigs, state.isAcceptState(), ignoreCrLfForSeal, sig);
		final long[] uniqSigs = uniqSigBuf != null ? uniqSigBuf : new long[128];
		final int[] uniqRep = uniqRepBuf != null ? uniqRepBuf : new int[128];
		int uniqCount = collectUniqueSignatures(sig, uniqSigs, uniqRep);
		if (uniqCount == 0) {
			if (markAcyclicIfZeroBailout) {
				state.markStaticAcyclic();
			}
			return null;
		}

		long[] masks = evaluateSelfLoopClasses(sim, src, nConfigs, sig, uniqSigs, uniqRep, uniqCount);
		long selfLo = masks[0];
		long selfHi = masks[1];
		boolean allMatched = masks[2] == 1L;
		boolean anyAborted = masks[3] == 1L;
		if ((selfLo | selfHi) == 0L) {
			if (markAcyclicIfZeroBailout && !anyAborted) {
				state.markStaticAcyclic();
			}
			return null;
		}
		state.initStaticAsciiSelfLoop(selfLo, selfHi, sealedCandidate && allMatched);
		return new long[] { selfLo, selfHi };
	}

	/**
	 * Evaluates each unique ASCII transition signature equivalence class and
	 * returns {@code {selfLo, selfHi, allMatched (0/1), anyAborted (0/1)}}.
	 */
	private static long[] evaluateSelfLoopClasses(@NotNull LexerATNSimulator sim,
												  @NotNull ATNConfigSet src,
												  int nConfigs,
												  @NotNull long[] sig,
												  @NotNull long[] uniqSigs,
												  @NotNull int[] uniqRep,
												  int uniqCount)
	{
		long[] result = new long[] { 0L, 0L, 1L, 0L };
		OrderedATNConfigSet reach = new OrderedATNConfigSet(Math.max(4, nConfigs));
		for (int u = 0; u < uniqCount; u++) {
			reach.clear();
			boolean ok = computeStaticReachNoPred(sim, src, uniqRep[u], reach);
			if (!ok) {
				result[2] = 0L;
				result[3] = 1L;
			}
			else if (reach.equals(src)) {
				accumulateMatchingChars(sig, uniqSigs[u], result);
			}
			else {
				result[2] = 0L;
			}
		}
		return result;
	}

	private static void accumulateMatchingChars(@NotNull long[] sig, long matchSig, @NotNull long[] masks) {
		long lo = masks[0];
		for (int ch = 0; ch < 64; ch++) {
			if (ch != '\n' && ch != '\r' && sig[ch] == matchSig) {
				lo |= (1L << ch);
			}
		}
		long hi = masks[1];
		for (int ch = 64; ch < 128; ch++) {
			if (sig[ch] == matchSig) {
				hi |= (1L << (ch - 64));
			}
		}
		masks[0] = lo;
		masks[1] = hi;
	}

	private static int preScanLoopCandidates(@NotNull ATN atn, @NotNull ATNConfigSet src, int nConfigs) {
		final boolean[] acyclicStates = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(atn);
		int totalTrans = 0;
		boolean anyLoopCandidate = false;
		boolean hasAcyclicRootConfig = false;
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNConfig c = src.get(ci);
			if (c.getSemanticContext() != SemanticContext.NONE) {
				return PRESCAN_BAILOUT;
			}
			ATNState st = c.getState();
			if (acyclicStates != null && !hasAcyclicRootConfig
					&& LexerAcyclicRuleAnalyzer.isRootAcyclic(c, acyclicStates)) {
				hasAcyclicRootConfig = true;
			}
			if (st.stateType == ATNState.RULE_STOP && st.getNumberOfOptimizedTransitions() == 0) {
				continue;
			}
			LexerActionExecutor exec = c.getLexerActionExecutor();
			if (exec != null && exec.fixOffsetBeforeMatch(0) != exec) {
				return PRESCAN_BAILOUT;
			}
			int scan = scanStateTransitions(src, nConfigs, st, totalTrans, anyLoopCandidate);
			if (scan < 0) {
				return PRESCAN_BAILOUT;
			}
			totalTrans = scan & 0xFF;
			anyLoopCandidate = (scan & 0x100) != 0;
		}
		if (totalTrans == 0 || !anyLoopCandidate) {
			return PRESCAN_ACYCLIC;
		}
		if (hasAcyclicRootConfig && LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(src, nConfigs, acyclicStates)) {
			return PRESCAN_ACYCLIC;
		}
		return PRESCAN_CANDIDATE;
	}

	/**
	 * Scans non-epsilon transitions of {@code st}, returning
	 * {@code (anyLoopCandidate ? 0x100 : 0) | totalTrans}, or {@code -1} on >64 bailout.
	 */
	private static int scanStateTransitions(@NotNull ATNConfigSet src,
											int nConfigs,
											@NotNull ATNState st,
											int totalTrans,
											boolean anyLoopCandidate)
	{
		Transition[] frozen = st.frozenOptimizedTransitions();
		int tn = frozen != null ? frozen.length : st.getNumberOfOptimizedTransitions();
		for (int ti = 0; ti < tn; ti++) {
			Transition tr = frozen != null ? frozen[ti] : st.getOptimizedTransition(ti);
			if (tr.epsilon) {
				continue;
			}
			if (++totalTrans > 64) {
				return -1;
			}
			if (!anyLoopCandidate && isPotentialSelfLoopTarget(src, nConfigs, tr.target)) {
				anyLoopCandidate = true;
			}
		}
		return (anyLoopCandidate ? 0x100 : 0) | totalTrans;
	}

	private static boolean isPotentialSelfLoopTarget(@NotNull ATNConfigSet src, int nConfigs, @NotNull ATNState target) {
		if (target.stateType == ATNState.RULE_STOP || !target.pureLeaf || nConfigs > 8) {
			return true;
		}
		for (int k = 0; k < nConfigs; k++) {
			if (src.get(k).getState() == target) {
				return true;
			}
		}
		return false;
	}

	private static boolean buildAsciiSignatures(@NotNull ATNConfigSet src,
												int nConfigs,
												boolean sealedCandidate,
												boolean ignoreCrLfForSeal,
												@NotNull long[] sig)
	{
		int transIdx = 0;
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNState st = src.get(ci).getState();
			if (st.stateType == ATNState.RULE_STOP && st.getNumberOfOptimizedTransitions() == 0) {
				continue;
			}
			int res = markStateAsciiSignatures(st, transIdx, sealedCandidate, sig);
			transIdx = res & 0xFF;
			sealedCandidate = (res & 0x100) != 0;
		}
		if (!ignoreCrLfForSeal && (sig['\n'] != 0L || sig['\r'] != 0L)) {
			sealedCandidate = false;
		}
		return sealedCandidate;
	}

	private static int markStateAsciiSignatures(@NotNull ATNState st,
												int transIdx,
												boolean sealedCandidate,
												@NotNull long[] sig)
	{
		Transition[] frozen = st.frozenOptimizedTransitions();
		int tn = frozen != null ? frozen.length : st.getNumberOfOptimizedTransitions();
		for (int ti = 0; ti < tn; ti++) {
			Transition tr = frozen != null ? frozen[ti] : st.getOptimizedTransition(ti);
			if (tr.epsilon) {
				continue;
			}
			if (sealedCandidate && tr.matches(IntStream.EOF, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
				sealedCandidate = false;
			}
			markAsciiTransitionSignature(tr, 1L << transIdx++, sig);
		}
		return (sealedCandidate ? 0x100 : 0) | transIdx;
	}

	private static int collectUniqueSignatures(@NotNull long[] sig, @NotNull long[] uniqSigs, @NotNull int[] uniqRep) {
		int uniqCount = 0;
		for (int ch = 0; ch < 128; ch++) {
			if (ch == '\n' || ch == '\r') {
				continue;
			}
			long s = sig[ch];
			if (s != 0L && !containsSignature(uniqSigs, uniqCount, s)) {
				uniqSigs[uniqCount] = s;
				uniqRep[uniqCount] = ch;
				uniqCount++;
			}
		}
		return uniqCount;
	}

	private static boolean containsSignature(@NotNull long[] uniqSigs, int uniqCount, long s) {
		for (int u = 0; u < uniqCount; u++) {
			if (uniqSigs[u] == s) {
				return true;
			}
		}
		return false;
	}

	private static void markAsciiTransitionSignature(@NotNull Transition tr, long bit, @NotNull long[] sig) {
		switch (tr.serializationType) {
		case Transition.ATOM: {
			int a = ((AtomTransition) tr).label;
			if ((a & ~0x7F) == 0) {
				sig[a] |= bit;
			}
			break;
		}
		case Transition.RANGE: {
			RangeTransition rt = (RangeTransition) tr;
			markCharRange(rt.from, rt.to, bit, sig);
			break;
		}
		case Transition.SET:
			markSetTransitionSignature(((SetTransition) tr).set, bit, sig);
			break;
		case Transition.NOT_SET:
			markNotSetTransitionSignature(((SetTransition) tr).set, bit, sig);
			break;
		case Transition.WILDCARD:
			markCharRange(0, 127, bit, sig);
			break;
		default:
			for (int ch = 0; ch < 128; ch++) {
				if (tr.matches(ch, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
					sig[ch] |= bit;
				}
			}
			break;
		}
	}

	private static void markCharRange(int from, int to, long bit, @NotNull long[] sig) {
		int lo = from < 0 ? 0 : from;
		int hi = to > 127 ? 127 : to;
		for (int ch = lo; ch <= hi; ch++) {
			sig[ch] |= bit;
		}
	}

	private static void markSetTransitionSignature(@NotNull IntervalSet label, long bit, @NotNull long[] sig) {
		if (label.isNil()) {
			return;
		}
		List<Interval> ivs = label.getIntervals();
		for (int i = 0, n = ivs.size(); i < n; i++) {
			Interval iv = ivs.get(i);
			if (iv.a > 127) {
				break;
			}
			markCharRange(iv.a, iv.b, bit, sig);
		}
	}

	private static void markNotSetTransitionSignature(@NotNull IntervalSet label, long bit, @NotNull long[] sig) {
		long[] exc = collectAsciiExclusionMasks(label);
		long excLo = exc[0];
		long excHi = exc[1];
		for (int ch = 0; ch < 64; ch++) {
			if (((excLo >>> ch) & 1L) == 0L) {
				sig[ch] |= bit;
			}
		}
		for (int ch = 64; ch < 128; ch++) {
			if (((excHi >>> (ch - 64)) & 1L) == 0L) {
				sig[ch] |= bit;
			}
		}
	}

	private static long[] collectAsciiExclusionMasks(@NotNull IntervalSet label) {
		long excLo = 0L;
		long excHi = 0L;
		if (!label.isNil()) {
			List<Interval> ivs = label.getIntervals();
			for (int i = 0, n = ivs.size(); i < n; i++) {
				Interval iv = ivs.get(i);
				if (iv.a > 127) {
					break;
				}
				int lo = iv.a < 0 ? 0 : iv.a;
				int hi = iv.b > 127 ? 127 : iv.b;
				for (int ch = lo; ch <= hi; ch++) {
					if (ch < 64) {
						excLo |= (1L << ch);
					}
					else {
						excHi |= (1L << (ch - 64));
					}
				}
			}
		}
		return new long[] { excLo, excHi };
	}

	static boolean computeStaticReachNoPred(@NotNull LexerATNSimulator sim,
											@NotNull ATNConfigSet source,
											int ch,
											@NotNull OrderedATNConfigSet reach)
	{
		int skipAlt = ATN.INVALID_ALT_NUMBER;
		for (int ci = 0, cn = source.size(); ci < cn; ci++) {
			ATNConfig c = source.get(ci);
			boolean currentAltReachedAcceptState = c.getAlt() == skipAlt;
			if (currentAltReachedAcceptState && c.hasPassedThroughNonGreedyDecision()) {
				continue;
			}
			ATNState state = c.getState();
			if (state.noNonEpsilonOptimizedTransitions) {
				continue;
			}
			int res = stepConfigTransitions(sim, c, state, ch, reach, currentAltReachedAcceptState);
			if (res < 0) {
				return false;
			}
			if (res == 1) {
				skipAlt = c.getAlt();
			}
		}
		reach.pruneShadowedLexerStops();
		return true;
	}

	private static int stepConfigTransitions(@NotNull LexerATNSimulator sim,
											 @NotNull ATNConfig c,
											 @NotNull ATNState state,
											 int ch,
											 @NotNull OrderedATNConfigSet reach,
											 boolean currentAltReachedAcceptState)
	{
		Transition single = state.singleNonEpsilonTransition;
		if (single != null) {
			if (single.matches(ch, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
				return staticClosureNoPred(sim, c.transform(single.target, c.getLexerActionExecutor(), true), reach, currentAltReachedAcceptState, 0);
			}
			return 0;
		}
		Transition[] frozen = state.frozenOptimizedTransitions();
		int tn = frozen != null ? frozen.length : state.getNumberOfOptimizedTransitions();
		for (int ti = 0; ti < tn; ti++) {
			Transition trans = frozen != null ? frozen[ti] : state.getOptimizedTransition(ti);
			if (!trans.epsilon && trans.matches(ch, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
				int res = staticClosureNoPred(sim, c.transform(trans.target, c.getLexerActionExecutor(), true), reach, currentAltReachedAcceptState, 0);
				if (res != 0) {
					return res;
				}
			}
		}
		return 0;
	}

	/**
	 * Pure-ATN epsilon closure for static self-loop discovery: returns
	 * {@code 1} if an accept state was reached, {@code 0} if not, or {@code -1}
	 * if aborted on a predicate, position-dependent action, unknown epsilon
	 * transition, or cycle depth cap.
	 */
	private static int staticClosureNoPred(@NotNull LexerATNSimulator sim,
										   @NotNull ATNConfig config,
										   @NotNull OrderedATNConfigSet configs,
										   boolean currentAltReachedAcceptState,
										   int depth)
	{
		if (depth > LexerATNSimulator.CLOSURE_BUSY_DEPTH) {
			return -1;
		}
		final ATNState configState = config.getState();
		if (configState.stateType == ATNState.RULE_STOP) {
			return closeRuleStop(sim, config, configState, configs, currentAltReachedAcceptState, depth);
		}
		if (!configState.onlyHasEpsilonTransitions()
			&& (!currentAltReachedAcceptState || !config.hasPassedThroughNonGreedyDecision())) {
			configs.add(config);
		}
		return closeEpsilonTransitions(sim, config, configState, configs, currentAltReachedAcceptState, depth);
	}

	private static int closeEpsilonTransitions(@NotNull LexerATNSimulator sim,
											   @NotNull ATNConfig config,
											   @NotNull ATNState configState,
											   @NotNull OrderedATNConfigSet configs,
											   boolean currentAltReachedAcceptState,
											   int depth)
	{
		Transition[] frozen = configState.frozenOptimizedTransitions();
		int n = frozen != null ? frozen.length : configState.getNumberOfOptimizedTransitions();
		for (int i = 0; i < n; i++) {
			Transition t = frozen != null ? frozen[i] : configState.getOptimizedTransition(i);
			if (!t.epsilon) {
				continue;
			}
			ATNConfig next = buildEpsilonTarget(sim, config, t);
			if (next == null) {
				return -1;
			}
			int sub = staticClosureNoPred(sim, next, configs, currentAltReachedAcceptState, depth + 1);
			if (sub < 0) {
				return -1;
			}
			currentAltReachedAcceptState = sub == 1;
		}
		return currentAltReachedAcceptState ? 1 : 0;
	}

	private static int closeRuleStop(@NotNull LexerATNSimulator sim,
									 @NotNull ATNConfig config,
									 @NotNull ATNState configState,
									 @NotNull OrderedATNConfigSet configs,
									 boolean currentAltReachedAcceptState,
									 int depth)
	{
		PredictionContext context = config.getContext();
		if (context.isEmpty()) {
			configs.add(config);
			return 1;
		}
		if (context.hasEmpty()) {
			configs.add(config.transform(configState, PredictionContext.EMPTY_FULL, true));
			currentAltReachedAcceptState = true;
		}
		for (int i = 0, n = context.size(); i < n; i++) {
			int returnStateNumber = context.getReturnState(i);
			if (returnStateNumber == PredictionContext.EMPTY_FULL_STATE_KEY) {
				continue;
			}
			PredictionContext newContext = context.getParent(i);
			ATNState returnState = sim.atn.getCachedState(returnStateNumber);
			int sub = staticClosureNoPred(sim, config.transform(returnState, newContext, false), configs, currentAltReachedAcceptState, depth + 1);
			if (sub < 0) {
				return -1;
			}
			currentAltReachedAcceptState = sub == 1;
		}
		return currentAltReachedAcceptState ? 1 : 0;
	}

	@Nullable
	private static ATNConfig buildEpsilonTarget(@NotNull LexerATNSimulator sim,
												@NotNull ATNConfig config,
												@NotNull Transition t)
	{
		switch (t.serializationType) {
		case Transition.EPSILON:
			return config.transform(t.target, true);
		case Transition.RULE: {
			RuleTransition rt = (RuleTransition) t;
			if (sim.optimize_tail_calls && rt.optimizedTailCall && !config.getContext().hasEmpty()) {
				return config.transform(t.target, true);
			}
			return config.transform(t.target, config.getContext().getChild(rt.followState.stateNumber), true);
		}
		case Transition.ACTION:
			if (config.getContext().hasEmpty()) {
				LexerAction action = sim.atn.lexerActions[((ActionTransition) t).actionIndex];
				if (action.isPositionDependent()) {
					return null;
				}
				LexerActionExecutor exec = LexerActionExecutor.append(config.getLexerActionExecutor(), action);
				return config.transform(t.target, exec, true);
			}
			return config.transform(t.target, true);
		default:
			return null;
		}
	}
}
