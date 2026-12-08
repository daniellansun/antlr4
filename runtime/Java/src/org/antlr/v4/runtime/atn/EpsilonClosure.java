/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.LongHashSet;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Set;

/**
 * Unified epsilon-closure engine for adaptive LL(*) prediction.
 *
 * <p>
 * Owns the retained busy set and double-buffered intermediate config sets for
 * breadth-first rule-transition merging. Both base {@link ParserATNSimulator}
 * (monomorphic direct transition resolution with lazy-state pure-epsilon
 * tail-looping) and overriding simulator subclasses (virtual
 * {@link ParserATNSimulator#getEpsilonTarget} / {@link ParserATNSimulator#closure}
 * dispatch) share a single closure walker ({@link #walk}) and shared rule-stop
 * / precedence-suppression core so the two paths cannot drift.</p>
 *
 * <p>
 * <strong>Ownership:</strong> One instance per {@link ParserATNSimulator},
 * used by a single parser thread at a time during {@code adaptivePredict}.
 * Cleanup runs in a single {@code try}/{@code finally} inside {@link #close},
 * dropping all config-graph references while preserving scratch capacity.</p>
 *
 * <p>
 * Package-private: not part of any {@code public} or {@code protected} API.
 * {@link #closureBusy} is typed as {@link Set}{@code <ATNConfig>} so the
 * protected simulator SPI stays free of HPPC types.</p>
 */
final class EpsilonClosure {

	/**
	 * Private primitive {@code long} set with O(k) slot-tracked sparse clear
	 * for deduplicating {@code (stateNumber, alt, suppressPrec)} rule-stop
	 * configs with {@code EMPTY_LOCAL} and {@code SemanticContext.NONE}
	 * <em>before</em> allocating throwaway {@link ATNConfig} objects.
	 */
	private static final class TrackedLongHashSet extends LongHashSet {
		private static final int MAX_SPARSE_TRACK = 64;
		private static final int MIN_TRACK_TABLE_LEN = 64;

		private int[] touchedSlots;
		private int trackedCount;

		TrackedLongHashSet(int expectedElements) {
			super(expectedElements);
		}

		@Override
		protected void allocateBuffers(int arraySize) {
			super.allocateBuffers(arraySize);
			trackedCount = isEmpty() ? 0 : -1;
			if (arraySize >= MIN_TRACK_TABLE_LEN && touchedSlots == null) {
				touchedSlots = new int[MAX_SPARSE_TRACK];
			}
		}

		@Override
		public boolean add(long key) {
			if (key == 0L) {
				boolean wasEmpty = !hasEmptyKey;
				hasEmptyKey = true;
				return wasEmpty;
			}
			final long[] k = this.keys;
			final int m = this.mask;
			int slot = hashKey(key) & m;
			long existing;
			while ((existing = k[slot]) != 0L) {
				if (existing == key) {
					return false;
				}
				slot = (slot + 1) & m;
			}
			if (assigned == resizeAt) {
				trackedCount = -1;
				allocateThenInsertThenRehash(slot, key);
			}
			else {
				k[slot] = key;
				int tc = trackedCount;
				int[] slots = touchedSlots;
				if (tc >= 0 && slots != null) {
					if (tc < slots.length) {
						slots[tc] = slot;
						trackedCount = tc + 1;
					}
					else {
						trackedCount = -1;
					}
				}
			}
			assigned++;
			return true;
		}

		@Override
		public void clear() {
			if (isEmpty()) {
				trackedCount = 0;
				return;
			}
			int tc = trackedCount;
			int[] slots = touchedSlots;
			if (tc >= 0 && slots != null
				&& (long) tc * ATNConfigSet.SPARSE_CLEAR_CAPACITY_FACTOR < keys.length) {
				final long[] k = this.keys;
				for (int i = 0; i < tc; i++) {
					k[slots[i]] = 0L;
				}
				hasEmptyKey = false;
				assigned = 0;
				trackedCount = 0;
				return;
			}
			super.clear();
			trackedCount = 0;
		}
	}

	@NotNull
	private final ParserATNSimulator simulator;

	/**
	 * Retained busy set for right-recursion / EOF* guards. Monomorphic private
	 * {@link OpenAddressedHashSet} avoids {@code invokeinterface} on hot closure
	 * paths while exposing only {@link Set} to package/SPI callers.
	 */
	private final OpenAddressedHashSet<ATNConfig> closureBusy =
		new OpenAddressedHashSet<>(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/**
	 * Companion primitive busy set for direct-path {@code EMPTY_LOCAL + NONE}
	 * configs that reach into outer context, eliminating throwaway
	 * {@link ATNConfig} allocations on rule-stop FOLLOW fan-outs.
	 */
	private final TrackedLongHashSet ruleStopBusyKeys =
		new TrackedLongHashSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/** True only while executing inside {@link #close} so {@link #ruleStopBusyKeys} is always cleared. */
	private boolean inClose;

	/**
	 * Double-buffer scratch sets for BFS rule-transition layering when
	 * {@code collectPredicates} is {@code false}.
	 */
	private ATNConfigSet bufferA;
	private ATNConfigSet bufferB;

	/**
	 * Call-scoped invariant closure state bound for the duration of a single
	 * {@link #close} / {@link #closeStartTransitions} / {@link #closeOne}
	 * traversal and cleared/restored in {@code finally}. Keeps {@link #walk}
	 * and its helpers within x86-64's 6 argument registers, eliminating 7 stack
	 * argument spills per recursive call while shrinking bytecode and source.
	 */
	private ATNConfigSet curConfigs;
	private ATNConfigSet curIntermediate;
	private Set<ATNConfig> curBusy;
	private PredictionContextCache curContextCache;
	private ATNState[] curStates;
	private boolean curHasMoreContexts;
	private boolean curTreatEofAsEpsilon;
	private boolean curDirect;

	EpsilonClosure(@NotNull ParserATNSimulator simulator) {
		this.simulator = simulator;
	}

	private static long packRuleStopBusyKey(int stateNumber, int alt, boolean suppressPrec) {
		return ((long) stateNumber << 25) | (alt & 0xFFFFFFL) | (suppressPrec ? (1L << 24) : 0L);
	}

	/**
	 * Compute the epsilon closure of every configuration in
	 * {@code sourceConfigs}, adding the resulting non-epsilon (or EOF-as-epsilon)
	 * configurations to {@code configs}.
	 */
	void close(@NotNull ATNConfigSet sourceConfigs,
			   @NotNull ATNConfigSet configs,
			   boolean collectPredicates,
			   boolean hasMoreContext,
			   @NotNull PredictionContextCache contextCache,
			   boolean treatEofAsEpsilon)
	{
		final int sourceSize = sourceConfigs.size();
		if (sourceSize == 0) {
			return;
		}

		final boolean direct = simulator.isBaseSimulator;
		inClose = true;
		curConfigs = configs;
		curIntermediate = null;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = simulator.atn.statesSnapshot;
		curHasMoreContexts = hasMoreContext;
		curTreatEofAsEpsilon = treatEofAsEpsilon;
		curDirect = direct;
		try {
			if (collectPredicates) {
				if (direct) {
					for (int i = 0; i < sourceSize; i++) {
						ATNConfig cfg = sourceConfigs.get(i);
						walk(cfg.getState(), cfg.getContext(), cfg, 0, true);
					}
				}
				else {
					for (int i = 0; i < sourceSize; i++) {
						simulator.closure(sourceConfigs.get(i), configs, null, closureBusy, true, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
					}
				}
				return;
			}

			final int hint = ATNConfigSet.scratchCapacity(sourceSize);
			if (bufferA == null) {
				bufferA = new ATNConfigSet(hint);
			}

			ATNConfigSet current = sourceConfigs;
			ATNConfigSet next = bufferA;
			boolean nextIsBufferA = true;
			next.clear();

			while (true) {
				curIntermediate = next;
				if (direct) {
					for (int i = 0, n = current.size(); i < n; i++) {
						ATNConfig cfg = current.get(i);
						walk(cfg.getState(), cfg.getContext(), cfg, 0, false);
					}
				}
				else {
					for (int i = 0, n = current.size(); i < n; i++) {
						simulator.closure(current.get(i), configs, next, closureBusy, false, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
					}
				}

				if (next.isEmpty()) {
					break;
				}

				current = next;
				if (nextIsBufferA) {
					if (bufferB == null) {
						bufferB = new ATNConfigSet(hint);
					}
					else {
						bufferB.clear();
					}
					next = bufferB;
					nextIsBufferA = false;
				}
				else {
					bufferA.clear();
					next = bufferA;
					nextIsBufferA = true;
				}
			}
		}
		finally {
			inClose = false;
			curConfigs = null;
			curIntermediate = null;
			curBusy = null;
			curContextCache = null;
			curStates = null;
			ruleStopBusyKeys.clear();
			closureBusy.clear();
			if (bufferA != null) {
				bufferA.clear();
			}
			if (bufferB != null) {
				bufferB.clear();
			}
		}
	}

	/**
	 * Direct-path start-state closure for {@link ParserATNSimulator#computeStartState},
	 * walking each outgoing transition of decision state {@code p} without
	 * hashing seed configs through an intermediate {@link ATNConfigSet}.
	 */
	void closeStartTransitions(@NotNull ATNState p,
							   @NotNull PredictionContext initialContext,
							   @NotNull ATNConfigSet configs,
							   boolean hasMoreContext,
							   @NotNull PredictionContextCache contextCache)
	{
		final int n = p.getNumberOfTransitions();
		if (n == 0) {
			return;
		}
		inClose = true;
		curConfigs = configs;
		curIntermediate = null;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = simulator.atn.statesSnapshot;
		curHasMoreContexts = hasMoreContext;
		curTreatEofAsEpsilon = false;
		curDirect = true;
		try {
			for (int ti = 0; ti < n; ti++) {
				ATNState target = p.transition(ti).target;
				ATNConfig seed = ATNConfig.create(target, ti + 1, initialContext);
				walk(target, initialContext, seed, 0, true);
			}
		}
		finally {
			inClose = false;
			curConfigs = null;
			curIntermediate = null;
			curBusy = null;
			curContextCache = null;
			curStates = null;
			ruleStopBusyKeys.clear();
			closureBusy.clear();
		}
	}

	boolean hasIntermediateBuffers() {
		return bufferA != null;
	}

	@NotNull
	Set<ATNConfig> retainedBusy() {
		return closureBusy;
	}

	@Nullable
	ATNConfigSet retainedBufferA() {
		return bufferA;
	}

	@Nullable
	ATNConfigSet retainedBufferB() {
		return bufferB;
	}

	boolean isRetainedBufferAEmpty() {
		return bufferA == null || bufferA.isEmpty();
	}

	/**
	 * Entry point called from {@link ParserATNSimulator#closure}. Saves and
	 * restores call-scoped fields to remain fully re-entrant when subclasses
	 * override {@link ParserATNSimulator#closure}.
	 */
	void closeOne(@NotNull ATNConfig config,
				  @NotNull ATNConfigSet configs,
				  @Nullable ATNConfigSet intermediate,
				  @NotNull Set<ATNConfig> closureBusy,
				  boolean collectPredicates,
				  boolean hasMoreContexts,
				  @NotNull PredictionContextCache contextCache,
				  int depth,
				  boolean treatEofAsEpsilon)
	{
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		final ATNConfigSet prevConfigs = curConfigs;
		final ATNConfigSet prevIntermediate = curIntermediate;
		final Set<ATNConfig> prevBusy = curBusy;
		final PredictionContextCache prevCache = curContextCache;
		final ATNState[] prevStates = curStates;
		final boolean prevHasMore = curHasMoreContexts;
		final boolean prevTreatEof = curTreatEofAsEpsilon;
		final boolean prevDirect = curDirect;

		curConfigs = configs;
		curIntermediate = intermediate;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = simulator.atn.statesSnapshot;
		curHasMoreContexts = hasMoreContexts;
		curTreatEofAsEpsilon = treatEofAsEpsilon;
		curDirect = simulator.isBaseSimulator;
		try {
			walk(config.getState(), config.getContext(), config, depth, collectPredicates);
		}
		finally {
			curConfigs = prevConfigs;
			curIntermediate = prevIntermediate;
			curBusy = prevBusy;
			curContextCache = prevCache;
			curStates = prevStates;
			curHasMoreContexts = prevHasMore;
			curTreatEofAsEpsilon = prevTreatEof;
			curDirect = prevDirect;
		}
	}

	/**
	 * Single unified closure walker shared by both base {@link ParserATNSimulator}
	 * ({@code curDirect == true}) and overriding subclasses ({@code curDirect == false}).
	 *
	 * <p>All 6 parameters ({@code this} plus 5 arguments) fit in x86-64's
	 * register calling convention with zero stack argument spills.</p>
	 */
	private void walk(@NotNull ATNState p,
					  @NotNull PredictionContext predictionContext,
					  @NotNull ATNConfig template,
					  int depth,
					  boolean collectPredicates)
	{
		final boolean direct = curDirect;
		outer:
		while (true) {
			int stateType = p.stateType;
			if (stateType == ATNState.RULE_STOP) {
				if (direct && predictionContext instanceof SingletonPredictionContext) {
					SingletonPredictionContext spc = (SingletonPredictionContext) predictionContext;
					ATNState[] snap = curStates;
					int rs = spc.returnState;
					p = (snap != null && rs >= 0 && rs < snap.length) ? snap[rs] : simulator.atn.getCachedState(rs);
					predictionContext = spc.parent;
					assert depth > Integer.MIN_VALUE;
					depth--;
					continue;
				}
				predictionContext = closeRuleStop(p, predictionContext, template, depth, collectPredicates);
				if (predictionContext == null) {
					return;
				}
			}

			if (direct ? !p.epsilonOnlyTransitions : !p.onlyHasEpsilonTransitions()) {
				addConfig(p, predictionContext, template);
			}

			final Transition[] frozen = p.frozenOptimizedTransitions();
			final int n = frozen != null ? frozen.length : p.getNumberOfOptimizedTransitions();
			if (n == 0) {
				return;
			}

			final boolean configAtRuleStop = stateType == ATNState.RULE_STOP;
			final boolean maybeSuppressPrecedenceEdge =
				stateType == ATNState.STAR_LOOP_ENTRY
				&& ((StarLoopEntryState) p).precedenceRuleDecision
				&& !predictionContext.hasEmpty();

			if (!direct) {
				walkVirtual(p, predictionContext, template, frozen, n, configAtRuleStop,
					maybeSuppressPrecedenceEdge, depth, collectPredicates);
				return;
			}

			if (configAtRuleStop) {
				walkRuleStopTransitions(p, predictionContext, template, frozen, n, depth, collectPredicates);
				return;
			}

			// Fast direct loop for non-RuleStopState: inline pure-epsilon tail-looping
			// and BFS rule deferral; outline rare predicate/action/EOF-as-epsilon edges.
			final int start = (maybeSuppressPrecedenceEdge
				&& shouldSuppressPrecedenceEdge((StarLoopEntryState) p, predictionContext)) ? 1 : 0;
			final boolean treatEof = curTreatEofAsEpsilon;
			for (int i = start; i < n; i++) {
				Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
				if (!treatEof && !t.epsilon) {
					continue;
				}

				final int transitionType = t.serializationType;
				if (transitionType == Transition.EPSILON) {
					if (i == n - 1) {
						p = t.target;
						continue outer;
					}
					walk(t.target, predictionContext, template, depth, collectPredicates);
				}
				else if (transitionType == Transition.RULE) {
					RuleTransition ruleTransition = (RuleTransition) t;
					boolean optimizeTailCalls = simulator.optimize_tail_calls;
					boolean tailCallPreservesSll = simulator.tail_call_preserves_sll;
					boolean tailCall = optimizeTailCalls
						&& ruleTransition.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));
					PredictionContext newContext = tailCall
						? predictionContext
						: curContextCache.getChild(predictionContext, ruleTransition.followState.stateNumber);
					if (!collectPredicates && curIntermediate != null) {
						curIntermediate.addTransformed(ruleTransition.target, template, newContext, curContextCache);
						continue;
					}
					walkRulePushImmediate(ruleTransition, predictionContext, newContext, template,
						tailCall, tailCallPreservesSll, depth, collectPredicates);
				}
				else {
					closeRareTransitionDirect(predictionContext, template, t, transitionType, false,
						depth, collectPredicates);
				}
			}
			return;
		}
	}

	private void walkRulePushImmediate(@NotNull RuleTransition ruleTransition,
									   @NotNull PredictionContext predictionContext,
									   @NotNull PredictionContext newContext,
									   @NotNull ATNConfig template,
									   boolean tailCall,
									   boolean tailCallPreservesSll,
									   int depth,
									   boolean collectPredicates)
	{
		int newDepth = depth;
		ATNConfig nextTemplate = template;
		if (tailCall) {
			if (newDepth == 0) {
				newDepth--;
				if (!tailCallPreservesSll && PredictionContext.isEmptyLocal(predictionContext)) {
					ATNConfig c = template.transformParser(ruleTransition.target, newContext);
					c.setOuterContextDepth(c.getOuterContextDepth() + 1);
					nextTemplate = c;
				}
			}
		}
		else if (newDepth >= 0) {
			newDepth++;
		}
		walk(ruleTransition.target, newContext, nextTemplate, newDepth, collectPredicates);
	}

	/**
	 * Direct-path FOLLOW transition loop for {@link RuleStopState}.
	 */
	private void walkRuleStopTransitions(@NotNull ATNState p,
										 @NotNull PredictionContext predictionContext,
										 @NotNull ATNConfig template,
										 @Nullable Transition[] frozen,
										 int n,
										 int depth,
										 boolean collectPredicates)
	{
		final boolean fastRuleStopBusy = inClose && curBusy == this.closureBusy
			&& predictionContext == PredictionContext.EMPTY_LOCAL
			&& template.getSemanticContext() == SemanticContext.NONE;
		final boolean templateSuppressed = template.isPrecedenceFilterSuppressed();
		final int precRuleIndex = templateSuppressed ? -1 : precRuleIndexForStop();
		final boolean treatEof = curTreatEofAsEpsilon;
		ATNConfig steppedNormal = null;
		ATNConfig steppedSuppressed = null;
		final int nextDepth = depth - 1;
		assert depth > Integer.MIN_VALUE;

		for (int i = 0; i < n; i++) {
			Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
			if (!treatEof && !t.epsilon) {
				continue;
			}
			int transitionType = t.serializationType;
			if (fastRuleStopBusy && transitionType == Transition.EPSILON) {
				boolean suppressPrec = templateSuppressed
					|| (precRuleIndex >= 0 && ((EpsilonTransition) t).outermostPrecedenceReturn() == precRuleIndex);
				if (!ruleStopBusyKeys.add(packRuleStopBusyKey(t.target.stateNumber, template.getAlt(), suppressPrec))) {
					continue;
				}
				ATNConfig stepped;
				if (suppressPrec && !templateSuppressed) {
					stepped = steppedSuppressed != null ? steppedSuppressed
						: (steppedSuppressed = createSteppedRuleStopTemplate(t.target, predictionContext, template, true));
				}
				else {
					stepped = steppedNormal != null ? steppedNormal
						: (steppedNormal = createSteppedRuleStopTemplate(t.target, predictionContext, template, false));
				}
				walk(t.target, predictionContext, stepped, nextDepth, collectPredicates);
				continue;
			}
			walkRuleStopTransitionSlow(t, transitionType, predictionContext, template,
				templateSuppressed, precRuleIndex, depth, collectPredicates);
		}
	}

	private int precRuleIndexForStop() {
		DFA dfaForStop = simulator.getDfaForClosure();
		return (dfaForStop != null && dfaForStop.isPrecedenceDfa())
			? dfaForStop.atnStartState.ruleIndex
			: -1;
	}

	private static ATNConfig createSteppedRuleStopTemplate(@NotNull ATNState target,
														   @NotNull PredictionContext predictionContext,
														   @NotNull ATNConfig template,
														   boolean suppressPrec)
	{
		ATNConfig stepped = template.transformParser(target, predictionContext);
		if (suppressPrec) {
			stepped.setPrecedenceFilterSuppressed(true);
		}
		stepped.setOuterContextDepth(stepped.getOuterContextDepth() + 1);
		return stepped;
	}

	private void walkRuleStopTransitionSlow(@NotNull Transition t,
											int transitionType,
											@NotNull PredictionContext predictionContext,
											@NotNull ATNConfig template,
											boolean templateSuppressed,
											int precRuleIndex,
											int depth,
											boolean collectPredicates)
	{
		if (transitionType == Transition.EPSILON) {
			boolean suppressPrec = templateSuppressed
				|| (precRuleIndex >= 0 && ((EpsilonTransition) t).outermostPrecedenceReturn() == precRuleIndex);
			ATNConfig c = createSteppedRuleStopTemplate(t.target, predictionContext, template, suppressPrec);
			if (!(curBusy == this.closureBusy ? this.closureBusy.add(c) : curBusy.add(c))) {
				return;
			}
			assert depth > Integer.MIN_VALUE;
			walk(t.target, predictionContext, c, depth - 1, collectPredicates);
		}
		else if (transitionType == Transition.RULE) {
			RuleTransition ruleTransition = (RuleTransition) t;
			boolean optimizeTailCalls = simulator.optimize_tail_calls;
			boolean tailCallPreservesSll = simulator.tail_call_preserves_sll;
			boolean tailCall = optimizeTailCalls
				&& ruleTransition.optimizedTailCall
				&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));
			PredictionContext newContext = tailCall
				? predictionContext
				: curContextCache.getChild(predictionContext, ruleTransition.followState.stateNumber);
			if (!collectPredicates && curIntermediate != null) {
				curIntermediate.addTransformed(ruleTransition.target, template, newContext, curContextCache);
				return;
			}
			if (inClose && curBusy == this.closureBusy
				&& newContext == PredictionContext.EMPTY_LOCAL
				&& template.getSemanticContext() == SemanticContext.NONE) {
				if (!ruleStopBusyKeys.add(packRuleStopBusyKey(
					ruleTransition.target.stateNumber, template.getAlt(), templateSuppressed))) {
					return;
				}
				ATNConfig stepped = createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
				assert depth > Integer.MIN_VALUE;
				walk(ruleTransition.target, newContext, stepped, depth - 1, collectPredicates);
				return;
			}
			ATNConfig c = createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
			if (!(curBusy == this.closureBusy ? this.closureBusy.add(c) : curBusy.add(c))) {
				return;
			}
			assert depth > Integer.MIN_VALUE;
			walk(ruleTransition.target, newContext, c, depth - 1, collectPredicates);
		}
		else {
			closeRareTransitionDirect(predictionContext, template, t, transitionType, true, depth, collectPredicates);
		}
	}

	/**
	 * Shared rule-stop handler used by both direct and subclass paths.
	 * Returns the {@link PredictionContext} to continue closing from
	 * {@code configState} (always {@link PredictionContext#EMPTY_LOCAL}), or
	 * {@code null} when no further closure from {@code configState} is needed.
	 */
	@Nullable
	private PredictionContext closeRuleStop(@NotNull ATNState configState,
											@NotNull PredictionContext predictionContext,
											@NotNull ATNConfig template,
											int depth,
											boolean collectPredicates)
	{
		if (curDirect && predictionContext instanceof ArrayPredictionContext) {
			ArrayPredictionContext apc = (ArrayPredictionContext) predictionContext;
			final int[] returnStates = apc.returnStates;
			final int len = returnStates.length;
			final boolean hasEmpty = returnStates[len - 1] == PredictionContext.EMPTY_FULL_STATE_KEY;
			final int nonEmptySize = hasEmpty ? len - 1 : len;
			final PredictionContext[] parents = apc.parents;
			final ATNState[] snap = curStates;
			final ATN atn = simulator.atn;
			final int nextDepth = depth - 1;
			assert depth > Integer.MIN_VALUE;
			if (snap != null) {
				final int snapLen = snap.length;
				for (int i = 0; i < nonEmptySize; i++) {
					int rs = returnStates[i];
					ATNState returnState = (rs >= 0 && rs < snapLen) ? snap[rs] : atn.getCachedState(rs);
					walk(returnState, parents[i], template, nextDepth, collectPredicates);
				}
			}
			else {
				for (int i = 0; i < nonEmptySize; i++) {
					walk(atn.getCachedState(returnStates[i]), parents[i], template, nextDepth, collectPredicates);
				}
			}
			return (hasEmpty && curHasMoreContexts) ? PredictionContext.EMPTY_LOCAL : null;
		}
		if (!predictionContext.isEmpty()) {
			boolean hasEmpty = predictionContext.hasEmpty();
			int nonEmptySize = predictionContext.size() - (hasEmpty ? 1 : 0);
			closeRuleStopFallback(predictionContext, nonEmptySize, template, depth, collectPredicates);
			return (hasEmpty && curHasMoreContexts) ? PredictionContext.EMPTY_LOCAL : null;
		}
		else if (!curHasMoreContexts) {
			addConfig(configState, predictionContext, template);
			return null;
		}
		else {
			if (predictionContext == PredictionContext.EMPTY_FULL) {
				return PredictionContext.EMPTY_LOCAL;
			}
			if (!template.getReachesIntoOuterContext() && PredictionContext.isEmptyLocal(predictionContext)) {
				addConfig(configState, predictionContext, template);
			}
			return predictionContext;
		}
	}

	private void closeRuleStopFallback(@NotNull PredictionContext predictionContext,
									   int nonEmptySize,
									   @NotNull ATNConfig template,
									   int depth,
									   boolean collectPredicates)
	{
		final ATN atn = simulator.atn;
		final boolean direct = curDirect;
		for (int i = 0; i < nonEmptySize; i++) {
			PredictionContext newContext = predictionContext.getParent(i);
			ATNState returnState = atn.getCachedState(predictionContext.getReturnState(i));
			assert depth > Integer.MIN_VALUE;
			if (direct) {
				walk(returnState, newContext, template, depth - 1, collectPredicates);
			}
			else {
				ATNConfig c = template.transform(returnState, newContext, false);
				simulator.closure(c, curConfigs, curIntermediate, curBusy, collectPredicates,
					curHasMoreContexts, curContextCache, depth - 1, curTreatEofAsEpsilon);
			}
		}
	}

	private void addConfig(@NotNull ATNState state,
						   @NotNull PredictionContext predictionContext,
						   @NotNull ATNConfig template)
	{
		if (curDirect) {
			curConfigs.addTransformed(state, template, predictionContext, curContextCache);
		}
		else {
			ATNConfig c = (template.getState() == state && template.getContext() == predictionContext)
				? template
				: template.transformParser(state, predictionContext);
			curConfigs.add(c, curContextCache);
		}
	}

	private static boolean shouldSuppressPrecedenceEdge(@NotNull StarLoopEntryState precedenceDecision,
														@NotNull PredictionContext predictionContext)
	{
		for (int j = 0, predictionContextSize = predictionContext.size(); j < predictionContextSize; j++) {
			if (!precedenceDecision.precedenceLoopbackStates.get(predictionContext.getReturnState(j))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Outlined cold handler for non-epsilon/non-rule direct transitions
	 * (predicates, actions, precedence predicates, and EOF-as-epsilon).
	 */
	private void closeRareTransitionDirect(@NotNull PredictionContext predictionContext,
										   @NotNull ATNConfig template,
										   @NotNull Transition t,
										   int transitionType,
										   boolean configAtRuleStop,
										   int depth,
										   boolean collectPredicates)
	{
		final boolean inContext = depth == 0;
		boolean continueCollecting = collectPredicates;
		ATNConfig nextTemplate = template;
		switch (transitionType) {
		case Transition.PREDICATE: {
			PredicateTransition pt = (PredicateTransition) t;
			if (collectPredicates && (!pt.isCtxDependent || inContext)) {
				SemanticContext curSem = template.getSemanticContext();
				SemanticContext newSemCtx = SemanticContext.and(curSem, pt.getPredicate());
				if (newSemCtx != curSem) {
					nextTemplate = template.transformParser(pt.target, predictionContext, newSemCtx);
				}
			}
			break;
		}

		case Transition.ACTION:
			continueCollecting = false;
			break;

		case Transition.PRECEDENCE: {
			PrecedencePredicateTransition pt = (PrecedencePredicateTransition) t;
			if (collectPredicates && inContext) {
				SemanticContext curSem = template.getSemanticContext();
				SemanticContext newSemCtx = SemanticContext.and(curSem, pt.getPredicate());
				if (newSemCtx != curSem) {
					nextTemplate = template.transformParser(pt.target, predictionContext, newSemCtx);
				}
			}
			break;
		}

		case Transition.ATOM:
		case Transition.RANGE:
		case Transition.SET:
			if (curTreatEofAsEpsilon && t.matches(Token.EOF, 0, 1)) {
				break;
			}
			return;

		default:
			return;
		}

		int newDepth = depth;
		if (configAtRuleStop) {
			ATNConfig c = nextTemplate == template
				? template.transformParser(t.target, predictionContext)
				: nextTemplate;
			c.setOuterContextDepth(c.getOuterContextDepth() + 1);
			if (!addDirectBusy(c)) {
				return;
			}
			assert newDepth > Integer.MIN_VALUE;
			newDepth--;
			nextTemplate = c;
		}
		else if (!t.epsilon) {
			ATNConfig c = nextTemplate == template
				? template.transformParser(t.target, predictionContext)
				: nextTemplate;
			if (!addDirectBusy(c)) {
				return;
			}
			nextTemplate = c;
		}

		walk(t.target, predictionContext, nextTemplate, newDepth, continueCollecting);
	}

	private boolean addDirectBusy(@NotNull ATNConfig c) {
		if (inClose && curBusy == this.closureBusy
			&& c.getReachesIntoOuterContext()
			&& c.getContext() == PredictionContext.EMPTY_LOCAL
			&& c.getSemanticContext() == SemanticContext.NONE) {
			return ruleStopBusyKeys.add(
				packRuleStopBusyKey(c.getState().stateNumber, c.getAlt(), c.isPrecedenceFilterSuppressed()));
		}
		return curBusy.add(c);
	}

	/**
	 * Outlined virtual-override edge walk for {@link ParserATNSimulator}
	 * subclasses. Materializes {@code config} at {@code (p, predictionContext)}
	 * before calling {@link ParserATNSimulator#getEpsilonTarget} and guards
	 * {@code outermostPrecedenceReturn} on {@link Transition#EPSILON}.
	 */
	private void walkVirtual(@NotNull ATNState p,
							 @NotNull PredictionContext predictionContext,
							 @NotNull ATNConfig template,
							 @Nullable Transition[] frozen,
							 int n,
							 boolean configAtRuleStop,
							 boolean maybeSuppressPrecedenceEdge,
							 int depth,
							 boolean collectPredicates)
	{
		final ATNConfig config = (template.getState() == p && template.getContext() == predictionContext)
			? template
			: template.transformParser(p, predictionContext);
		final DFA dfa = simulator.getDfaForClosure();
		final boolean optimizeTailCalls = simulator.optimize_tail_calls;
		final boolean tailCallPreservesSll = simulator.tail_call_preserves_sll;
		final boolean inContext = depth == 0;
		final boolean treatEof = curTreatEofAsEpsilon;

		for (int i = 0; i < n; i++) {
			if (i == 0 && maybeSuppressPrecedenceEdge
				&& shouldSuppressPrecedenceEdge((StarLoopEntryState) p, predictionContext)) {
				continue;
			}

			Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
			if (!treatEof && !t.epsilon) {
				continue;
			}

			final int transitionType = t.serializationType;
			boolean continueCollecting = transitionType != Transition.ACTION && collectPredicates;
			ATNConfig c = simulator.getEpsilonTarget(config, t, continueCollecting, inContext, curContextCache, treatEof);
			if (c != null) {
				if (transitionType == Transition.RULE && curIntermediate != null && !collectPredicates) {
					curIntermediate.add(c, curContextCache);
					continue;
				}

				int newDepth = depth;
				if (configAtRuleStop) {
					if (transitionType == Transition.EPSILON && dfa != null && dfa.isPrecedenceDfa()) {
						int outermostPrecedenceReturn = ((EpsilonTransition) t).outermostPrecedenceReturn();
						if (outermostPrecedenceReturn == dfa.atnStartState.ruleIndex) {
							c.setPrecedenceFilterSuppressed(true);
						}
					}
					c.setOuterContextDepth(c.getOuterContextDepth() + 1);
					if (!curBusy.add(c)) {
						continue;
					}
					assert newDepth > Integer.MIN_VALUE;
					newDepth--;
				}
				else if (transitionType == Transition.RULE) {
					RuleTransition ruleTransition = (RuleTransition) t;
					if (optimizeTailCalls && ruleTransition.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext))) {
						assert c.getContext() == predictionContext;
						if (newDepth == 0) {
							newDepth--;
							if (!tailCallPreservesSll && PredictionContext.isEmptyLocal(predictionContext)) {
								c.setOuterContextDepth(c.getOuterContextDepth() + 1);
							}
						}
					}
					else if (newDepth >= 0) {
						newDepth++;
					}
				}
				else if (!t.epsilon && !curBusy.add(c)) {
					continue;
				}

				simulator.closure(c, curConfigs, curIntermediate, curBusy, continueCollecting,
					curHasMoreContexts, curContextCache, newDepth, treatEof);
			}
		}
	}
}
