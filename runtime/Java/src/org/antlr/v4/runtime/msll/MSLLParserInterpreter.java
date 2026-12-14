/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Interactive multi-stack ATN parser interpreter backed by a copy-free
 * append-only event arena ({@link MsllEventArena}), inspired by MSLL
 * (Zhang, arXiv:2609.19063, 2026).
 *
 * <p>This interpreter is an opt-in debugging/exploration tool; it is not the
 * generated-parser execution path and is not installed as
 * {@link org.antlr.v4.runtime.Parser}'s interpreter.</p>
 *
 * <p>Implemented semantics and boundaries:</p>
 * <ul>
 *   <li><strong>Copy-free event arena:</strong> parse-tree events, call frames,
 *       and precedence frames are stored in append-only {@code int[]} arenas so
 *       forking copies stack descriptors in O(1) without duplicating tree
 *       prefixes.</li>
 *   <li><strong>Input exhaustion and cap truncation:</strong>
 *       {@link MSLLResult#isSuccess()} is {@code true} only when the start rule
 *       reduces with {@code LT(1)} at {@link Token#EOF} (grammars need not
 *       declare an explicit {@code EOF} alternative) and {@code maxActiveStacks}
 *       did not drop any alternative. If the cap drops any branch,
 *       {@link MSLLResult#isTruncated()} is {@code true} and
 *       {@link MSLLResult#isSuccess()} is {@code false} (completed trees may
 *       still be inspected for debugging).</li>
 *   <li><strong>Semantic predicates and actions:</strong> this interpreter is
 *       not a {@link org.antlr.v4.runtime.Parser} and never calls
 *       {@code sempred}. Any ATN containing a {@link PredicateTransition} is
 *       refused before parsing starts unless the caller supplies an explicit
 *       {@link PredicateEvaluator}. {@link Transition#ACTION} edges are skipped
 *       without executing user code and do not refuse the grammar; consequently,
 *       an explicit {@link PredicateEvaluator} that reads state mutated by
 *       grammar actions can disagree with a generated parser.</li>
 *   <li><strong>Precedence predicates and visited-rule spine:</strong>
 *       {@link PrecedencePredicateTransition} edges are evaluated against the
 *       per-stack precedence stack (falling through to sibling forks when a
 *       static precedence byte selects a guard that fails at the current
 *       precedence). An arbitrary-size {@link BitSet} visited-rule spine prunes
 *       zero-consumption left-recursive re-entry across all rule indices.</li>
 *   <li><strong>Exact duplicate-stack merging:</strong> active stacks are merged
 *       strictly when all five derivation components match:
 *       {@code (atnState, callSpine, precedenceSpine, inputIndex, treeEventHead)}.
 *       Stacks with the same state and spines but distinct {@code treeEventHead}
 *       values represent distinct parse trees and both survive; stacks are
 *       never merged by semantic value.</li>
 *   <li><strong>Post-parse {@link PureSemanticSpec}:</strong> when supplied to
 *       {@link #parseAndEvaluate}, {@link PureSemanticSpec} runs strictly after
 *       surviving parse trees are materialized, with no parser-state snapshot
 *       or speculative rollback.</li>
 * </ul>
 *
 * @since 4.13.2.21
 */
public class MSLLParserInterpreter {
	/** Distinct refusal reason recorded when an ATN contains semantic predicates and no evaluator was passed. */
	static final String REASON_PREDICATE_UNSUPPORTED = "semantic predicate not supported";

	private static final int DEFAULT_MAX_ACTIVE_STACKS = 4096;

	/**
	 * Optional caller-supplied evaluator for grammar {@link PredicateTransition}s.
	 *
	 * <p>Returning {@code false} prunes only the stack traversing that predicate
	 * transition. Implementations should avoid mutating shared state across
	 * competing stacks.</p>
	 */
	public interface PredicateEvaluator {
		/**
		 * Evaluates the semantic predicate identified by {@code (ruleIndex, predIndex)}.
		 *
		 * @param ruleIndex enclosing parser rule index
		 * @param predIndex predicate index within the grammar
		 * @param isCtxDependent whether the predicate was marked context-dependent in the ATN
		 * @param lookahead current {@code LT(1)} lookahead token (may be {@code EOF})
		 * @return {@code true} if the predicate holds for this stack
		 */
		boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, @Nullable Token lookahead);
	}

	private final String grammarFileName;
	private final Vocabulary vocabulary;
	private final String[] ruleNames;
	private final ATN atn;
	private final TokenStream input;
	private final BitSet pushRecursionContextStates;
	private final int maxSym;
	private int maxActiveStacks = DEFAULT_MAX_ACTIVE_STACKS;

	// Persistent append-only arenas reset on each parse().
	private final MsllEventArena arena = new MsllEventArena();

	/**
	 * Compact stack descriptor referencing persistent arena heads so
	 * forking is O(1) in the parse tree.
	 */
	private static final class StackState {
		int atnState;
		int callHead;
		int precHead;
		int treeEventHead;
		int forkDecision;
		int forkRuleIndex;
		int forkAlt;
		int forkTokenIndex;
		@Nullable
		BitSet activeSpine;

		StackState(int atnState, int callHead, int precHead, int treeEventHead,
				   int forkDecision, int forkRuleIndex, int forkAlt, int forkTokenIndex,
				   @Nullable BitSet activeSpine) {
			this.atnState = atnState;
			this.callHead = callHead;
			this.precHead = precHead;
			this.treeEventHead = treeEventHead;
			this.forkDecision = forkDecision;
			this.forkRuleIndex = forkRuleIndex;
			this.forkAlt = forkAlt;
			this.forkTokenIndex = forkTokenIndex;
			this.activeSpine = activeSpine;
		}
	}

	private static final class ReadyTransition {
		final StackState stack;
		final Transition transition;

		ReadyTransition(StackState stack, Transition transition) {
			this.stack = stack;
			this.transition = transition;
		}
	}

	private static final class CompletedStack {
		final StackState stack;
		final int tokenStep;

		CompletedStack(StackState stack, int tokenStep) {
			this.stack = stack;
			this.tokenStep = tokenStep;
		}
	}

	/** Creates an MSLL interpreter bound to {@code atn} and token stream {@code input}. */
	public MSLLParserInterpreter(@NotNull String grammarFileName,
								 @NotNull Vocabulary vocabulary,
								 @NotNull Collection<String> ruleNames,
								 @NotNull ATN atn,
								 @NotNull TokenStream input)
	{
		this.grammarFileName = grammarFileName;
		this.vocabulary = vocabulary;
		this.ruleNames = ruleNames.toArray(new String[0]);
		this.atn = atn;
		this.input = input;
		this.maxSym = atn.maxTokenType > 0 ? atn.maxTokenType : 65535;
		this.pushRecursionContextStates = new BitSet(atn.states.size());
		for (ATNState state : atn.states) {
			if (state instanceof StarLoopEntryState && ((StarLoopEntryState) state).precedenceRuleDecision) {
				this.pushRecursionContextStates.set(state.stateNumber);
			}
		}
	}

	/** Returns the grammar source file name. */
	public String getGrammarFileName() {
		return grammarFileName;
	}

	/** Returns the token {@link Vocabulary} used during interpretation. */
	public Vocabulary getVocabulary() {
		return vocabulary;
	}

	/** Returns the ordered grammar rule names indexed by rule number. */
	public String[] getRuleNames() {
		return ruleNames;
	}

	/** Returns the interpreted parser {@link ATN}. */
	public ATN getATN() {
		return atn;
	}

	/** Returns the per-token-step cap on concurrently live MSLL stacks. */
	public int getMaxActiveStacks() {
		return maxActiveStacks;
	}

	/** Sets the upper bound on concurrently live stacks per token step (must be >= 1). */
	public void setMaxActiveStacks(int maxActiveStacks) {
		if (maxActiveStacks < 1) {
			throw new IllegalArgumentException("maxActiveStacks must be >= 1");
		}
		this.maxActiveStacks = maxActiveStacks;
	}

	/** Parses starting at {@code startRuleIndex} and returns all surviving parse trees and conflict traces. */
	@NotNull
	public MSLLResult<Void> parse(int startRuleIndex) {
		return parseInternal(startRuleIndex, null, null);
	}

	/**
	 * Parses starting at {@code startRuleIndex} using an optional caller-supplied
	 * {@link PredicateEvaluator} for grammar {@link PredicateTransition}s.
	 */
	@NotNull
	public MSLLResult<Void> parse(int startRuleIndex, @Nullable PredicateEvaluator predicateEvaluator) {
		return parseInternal(startRuleIndex, null, predicateEvaluator);
	}

	/**
	 * Parses starting at {@code startRuleIndex} and evaluates all surviving
	 * materialized parse trees post-parse with {@code spec}, filtering out trees
	 * rejected by {@link PureSemanticSpec#validateAlt} (no rollback).
	 */
	@NotNull
	public <V> MSLLResult<V> parseAndEvaluate(int startRuleIndex, @NotNull PureSemanticSpec<V> spec) {
		return parseInternal(startRuleIndex, spec, null);
	}

	/**
	 * Parses starting at {@code startRuleIndex} using an optional
	 * {@link PredicateEvaluator}, then evaluates surviving materialized parse
	 * trees post-parse with {@code spec}.
	 */
	@NotNull
	public <V> MSLLResult<V> parseAndEvaluate(int startRuleIndex,
											  @NotNull PureSemanticSpec<V> spec,
											  @Nullable PredicateEvaluator predicateEvaluator)
	{
		return parseInternal(startRuleIndex, spec, predicateEvaluator);
	}

	private static boolean hasSemanticPredicate(@NotNull ATN atn) {
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int j = 0, m = s.getNumberOfTransitions(); j < m; j++) {
				if (s.transition(j).getSerializationType() == Transition.PREDICATE) {
					return true;
				}
			}
		}
		return false;
	}

	@Nullable
	private static BitSet cloneSpine(@Nullable BitSet spine) {
		return spine == null || spine.isEmpty() ? null : (BitSet) spine.clone();
	}

	@NotNull
	private <V> MSLLResult<V> parseInternal(int startRuleIndex,
											@Nullable PureSemanticSpec<V> spec,
											@Nullable PredicateEvaluator predicateEvaluator)
	{
		// Upfront predicate gate: refuse semantic-predicate grammars before dispatchTransition
		// or stack reduction runs unless an explicit evaluator was supplied.
		if (predicateEvaluator == null && hasSemanticPredicate(atn)) {
			Token tok = input.LT(1);
			List<ConflictDeathTrace> refusal = Collections.singletonList(
				new ConflictDeathTrace(-1, startRuleIndex, 0, 0, 0, tok, REASON_PREDICATE_UNSUPPORTED));
			return new MSLLResult<V>(
				Collections.<ParserRuleContext>emptyList(),
				Collections.<V>emptyList(),
				refusal, 0, 0, 0, false, false);
		}

		arena.reset();
		final ATNStaticSummary summary = atn.getStaticSummary();
		final RuleStartState startState = atn.ruleToStartState[startRuleIndex];
		final int maxFfHops = atn.states.size() + 1;
		final List<Token> seenTokens = new ArrayList<Token>(64);
		final List<ConflictDeathTrace> deathTraces = new ArrayList<ConflictDeathTrace>();
		final List<CompletedStack> completed = new ArrayList<CompletedStack>();

		int rootCall = arena.pushCallFrame(-1, -1, startRuleIndex, startState.isPrecedenceRule, ATNState.INVALID_STATE_NUMBER);
		int rootPrec = startState.isPrecedenceRule ? arena.pushPrecFrame(-1, 0) : -1;
		int rootEvt = arena.appendTreeEvent(-1, MsllEventArena.EVT_ENTER_RULE, startRuleIndex, ATNState.INVALID_STATE_NUMBER);
		BitSet initSpine = new BitSet();
		initSpine.set(startRuleIndex);

		List<StackState> active = new ArrayList<StackState>(8);
		active.add(new StackState(startState.stateNumber, rootCall, rootPrec, rootEvt,
			-1, startRuleIndex, 0, -1, initSpine));

		int peakActive = 1;
		int[] totalForksBox = new int[1];
		int stepIdx = 0;
		boolean truncated = false;

		// Reusable per-step worklist and exact 5-component duplicate-stack merge table.
		ArrayList<StackState> worklist = new ArrayList<StackState>(16);
		ArrayList<ReadyTransition> ready = new ArrayList<ReadyTransition>(16);
		MsllStepMergeTable stepMerge = new MsllStepMergeTable(arena, 128);

		while (true) {
			Token tok = input.LT(1);
			int ttype = tok.getType();
			seenTokens.add(tok);

			if (runClosureStep(active, worklist, ready, stepMerge, summary, maxFfHops,
				ttype, stepIdx, tok, predicateEvaluator, completed, deathTraces, totalForksBox, false)) {
				truncated = true;
			}

			if (ready.isEmpty()) {
				break;
			}
			if (ready.size() > peakActive) {
				peakActive = ready.size();
			}

			active.clear();
			for (int i = 0, n = ready.size(); i < n; i++) {
				ReadyTransition rt = ready.get(i);
				StackState st = rt.stack;
				st.treeEventHead = arena.appendTreeEvent(
					st.treeEventHead, MsllEventArena.EVT_CONSUME_TOKEN, stepIdx, ttype);
				st.atnState = rt.transition.target.stateNumber;
				st.activeSpine = null;
				active.add(st);
			}

			if (ttype == Token.EOF) {
				// Allow stacks that matched an explicit EOF atom to reach RULE_STOP without advancing past EOF.
				stepIdx++;
				if (runClosureStep(active, worklist, ready, stepMerge, null, maxFfHops,
					ttype, stepIdx, tok, predicateEvaluator, completed, deathTraces, totalForksBox, true)) {
					truncated = true;
				}
				break;
			}
			input.consume();
			stepIdx++;
		}

		// Materialize trees strictly for EOF-exhausted completions (greedy-first order).
		boolean inputExhausted = !completed.isEmpty();
		List<ParserRuleContext> trees = new ArrayList<ParserRuleContext>();
		List<V> values = spec != null ? new ArrayList<V>() : Collections.<V>emptyList();
		for (int i = 0, n = completed.size(); i < n; i++) {
			CompletedStack cs = completed.get(i);
			ParserRuleContext tree = arena.materializeTree(cs.stack.treeEventHead, seenTokens);
			if (spec != null) {
				ValidationBox<V> box = new ValidationBox<V>();
				if (!evaluatePureTree(tree, spec, box)) {
					deathTraces.add(new ConflictDeathTrace(
						cs.stack.forkDecision, cs.stack.forkRuleIndex, cs.stack.forkTokenIndex,
						cs.stack.forkAlt, cs.tokenStep, null, "PureSemanticSpec.validateAlt rejected"));
					continue;
				}
				trees.add(tree);
				values.add(box.value);
			}
			else {
				trees.add(tree);
			}
		}

		return new MSLLResult<V>(
			trees, values, deathTraces, peakActive, totalForksBox[0], arena.getTreeEventCount(),
			truncated, inputExhausted);
	}

	/**
	 * Shared {@link ATNState#RULE_STOP} completion logic for {@link #runClosureStep}.
	 */
	private void handleRuleStop(StackState st, int stepIdx, boolean atEof, Token tok,
								ArrayList<StackState> worklist, List<CompletedStack> completed,
								List<ConflictDeathTrace> deathTraces)
	{
		int parentCall = arena.callParent(st.callHead);
		int retState = arena.callReturnState(st.callHead);
		int exitedRule = arena.callRuleIndex(st.callHead);
		boolean isPrec = arena.callIsPrecedence(st.callHead);

		st.callHead = parentCall;
		if (isPrec) {
			st.precHead = arena.precParent(st.precHead);
			st.treeEventHead = arena.appendTreeEvent(
				st.treeEventHead, MsllEventArena.EVT_UNROLL_REC, exitedRule, stepIdx);
		}
		else {
			st.treeEventHead = arena.appendTreeEvent(
				st.treeEventHead, MsllEventArena.EVT_EXIT_RULE, exitedRule, stepIdx);
		}
		if (st.activeSpine != null) {
			st.activeSpine.clear(exitedRule);
		}
		if (retState < 0) {
			// Only a completion at EOF is a survivor; a prefix reduction with
			// pending on-channel input is pruned and recorded.
			if (atEof) {
				completed.add(new CompletedStack(st, stepIdx));
			}
			else {
				deathTraces.add(new ConflictDeathTrace(
					st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
					st.forkAlt, stepIdx, tok, "start rule completed before EOF"));
			}
			return;
		}
		st.atnState = retState;
		worklist.add(st);
	}

	/**
	 * Shared {@link Transition#RULE} invocation with arbitrary-size {@link BitSet}
	 * zero-consumption left-recursion cycle guard.
	 */
	private void pushRuleTransition(StackState st, ATNState p, RuleTransition rt, int stepIdx, Token tok,
									ArrayList<StackState> worklist, List<ConflictDeathTrace> deathTraces)
	{
		RuleStartState targetRule = (RuleStartState) rt.target;
		int ruleIdx = targetRule.ruleIndex;
		if (st.activeSpine != null && st.activeSpine.get(ruleIdx)) {
			deathTraces.add(new ConflictDeathTrace(
				st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
				st.forkAlt, stepIdx, tok, "zero-consumption left-recursive cycle"));
			return;
		}
		if (st.activeSpine == null) {
			st.activeSpine = new BitSet();
		}
		st.activeSpine.set(ruleIdx);
		int newCall = arena.pushCallFrame(
			st.callHead, rt.followState.stateNumber, ruleIdx, targetRule.isPrecedenceRule, p.stateNumber);
		int newPrec = targetRule.isPrecedenceRule ? arena.pushPrecFrame(st.precHead, rt.precedence) : st.precHead;
		int newEvt = arena.appendTreeEvent(
			st.treeEventHead, MsllEventArena.EVT_ENTER_RULE, ruleIdx, p.stateNumber);
		st.callHead = newCall;
		st.precHead = newPrec;
		st.treeEventHead = newEvt;
		st.atnState = targetRule.stateNumber;
		worklist.add(st);
	}

	/**
	 * Checks whether the statically selected edge {@code tr} can pass its
	 * leading {@link PrecedencePredicateTransition} at {@code curPrec}.
	 *
	 * <p>Precondition: called only after {@code StaticLL1Analyzer} has already
	 * selected {@code chosenAlt} for the current lookahead token. Inspecting a
	 * {@link StarBlockStartState}'s branches conservatively returns {@code false}
	 * only when every branch is guaranteed to fail {@code curPrec}, triggering
	 * sibling fork fallback without losing soundness.</p>
	 */
	private boolean chosenEdgePassesPrecedenceGuard(@NotNull Transition tr, int curPrec) {
		return edgeMayPassPrecedence(tr, curPrec, atn.states.size() + 1, true);
	}

	static boolean edgeMayPassPrecedence(@NotNull Transition tr, int curPrec, int maxHops, boolean inspectStarBlock) {
		Transition cur = tr;
		int hops = 0;
		while (hops++ < maxHops) {
			int type = cur.getSerializationType();
			if (type == Transition.PRECEDENCE) {
				return ((PrecedencePredicateTransition) cur).precedence >= curPrec;
			}
			if (type != Transition.EPSILON) {
				return true;
			}
			ATNState target = cur.target;
			if (target == null) {
				return true;
			}
			int n = target.getNumberOfTransitions();
			if (n == 1) {
				cur = target.transition(0);
				continue;
			}
			if (inspectStarBlock && target instanceof StarBlockStartState && n > 1) {
				for (int i = 0; i < n; i++) {
					if (edgeMayPassPrecedence(target.transition(i), curPrec, maxHops - hops, false)) {
						return true;
					}
				}
				return false;
			}
			return true;
		}
		return true;
	}

	private boolean runClosureStep(List<StackState> active, ArrayList<StackState> worklist,
								   ArrayList<ReadyTransition> ready, MsllStepMergeTable stepMerge,
								   @Nullable ATNStaticSummary summary, int maxFfHops, int ttype,
								   int stepIdx, Token tok, @Nullable PredicateEvaluator predicateEvaluator,
								   List<CompletedStack> completed, List<ConflictDeathTrace> deathTraces,
								   int[] totalForksBox, boolean postEofDrain)
	{
		boolean stepTruncated = false;
		ready.clear();
		worklist.clear();
		stepMerge.clear();

		// Push in reverse so LIFO preserves greedy-first grammar declaration order.
		for (int i = active.size() - 1; i >= 0; i--) {
			worklist.add(active.get(i));
		}

		while (!worklist.isEmpty()) {
			StackState st = worklist.remove(worklist.size() - 1);

			// Fast-forward single-edge non-branching epsilon transitions without touching dedup.
			ATNState p = atn.states.get(st.atnState);
			int ffHops = 0;
			while (p.getStateType() != ATNState.RULE_STOP
				&& p.getNumberOfTransitions() == 1
				&& !pushRecursionContextStates.get(p.stateNumber)
				&& ffHops++ < maxFfHops) {
				Transition t0 = p.transition(0);
				if (t0.getSerializationType() != Transition.EPSILON) {
					break;
				}
				p = t0.target;
				st.atnState = p.stateNumber;
			}

			if (!stepMerge.addIfAbsent(st.atnState, st.callHead, st.precHead, stepIdx, st.treeEventHead)) {
				// Identical 5-component derivation already explored at this input index: merge duplicate stack.
				continue;
			}

			if (p.getStateType() == ATNState.RULE_STOP) {
				handleRuleStop(st, stepIdx, postEofDrain || ttype == Token.EOF, tok, worklist, completed, deathTraces);
				continue;
			}

			int nTrans = p.getNumberOfTransitions();
			if (nTrans == 0) {
				continue;
			}

			if (nTrans > 1) {
				DecisionState ds = (p instanceof DecisionState) ? (DecisionState) p : null;
				int curPrec = arena.currentPrecedence(st.precHead);
				if (ds != null && !postEofDrain && summary != null) {
					int chosenAlt = (p instanceof StarLoopEntryState && ((StarLoopEntryState) p).precedenceRuleDecision)
						? summary.getStaticPrecedenceLl1Alt(ds.decision, curPrec, ttype)
						: summary.getStaticLl1Alt(ds.decision, ttype);
					if (chosenAlt == ATNStaticSummary.LL1_NO_VIABLE_ALT) {
						deathTraces.add(new ConflictDeathTrace(
							st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
							st.forkAlt, stepIdx, tok, "static LL(1) no viable alternative"));
						continue;
					}
					if (chosenAlt > 0 && chosenAlt <= nTrans) {
						Transition chosenTr = p.transition(chosenAlt - 1);
						if (chosenEdgePassesPrecedenceGuard(chosenTr, curPrec)) {
							dispatchTransition(st, p, chosenTr,
								st.forkDecision, st.forkRuleIndex, st.forkAlt, st.forkTokenIndex,
								chosenAlt, false, false, ttype, stepIdx, tok,
								predicateEvaluator, worklist, ready, deathTraces, false);
							continue;
						}
					}
				}
				if (!postEofDrain) {
					totalForksBox[0] += (nTrans - 1);
				}
				int fDec = (!postEofDrain && ds != null) ? ds.decision : st.forkDecision;
				int fRule = postEofDrain ? st.forkRuleIndex : p.ruleIndex;
				int fTok = postEofDrain ? st.forkTokenIndex : stepIdx;
				for (int altIdx = nTrans - 1; altIdx >= 0; altIdx--) {
					int fAlt = postEofDrain ? st.forkAlt : (altIdx + 1);
					if (dispatchTransition(st, p, p.transition(altIdx),
						fDec, fRule, fAlt, fTok, altIdx + 1, altIdx > 0, !postEofDrain || altIdx > 0,
						ttype, stepIdx, tok, predicateEvaluator, worklist, ready, deathTraces, postEofDrain)) {
						stepTruncated = true;
					}
				}
				continue;
			}

			dispatchTransition(st, p, p.transition(0),
				st.forkDecision, st.forkRuleIndex, st.forkAlt, st.forkTokenIndex,
				st.forkAlt, false, false, ttype, stepIdx, tok,
				predicateEvaluator, worklist, ready, deathTraces, postEofDrain);
		}
		return stepTruncated;
	}

	private boolean dispatchTransition(StackState st, ATNState p, Transition tr,
									   int forkDecision, int forkRuleIndex, int forkAlt, int forkTokenIndex,
									   int capAlt, boolean forkOnPass, boolean checkCap,
									   int ttype, int stepIdx, Token tok, @Nullable PredicateEvaluator predicateEvaluator,
									   ArrayList<StackState> worklist, ArrayList<ReadyTransition> ready,
									   List<ConflictDeathTrace> deathTraces, boolean postEofDrain)
	{
		int type = tr.getSerializationType();
		switch (type) {
		case Transition.EPSILON:
		case Transition.RULE:
		case Transition.ACTION:
			break;
		case Transition.PRECEDENCE: {
			int reqPrec = ((PrecedencePredicateTransition) tr).precedence;
			int curPrec = arena.currentPrecedence(st.precHead);
			if (reqPrec < curPrec) {
				String reason = postEofDrain ? "precedence predicate rejected at EOF" : ("precedence " + reqPrec + " < " + curPrec);
				deathTraces.add(new ConflictDeathTrace(
					forkDecision, forkRuleIndex, forkTokenIndex, forkAlt, stepIdx, tok, reason));
				return false;
			}
			break;
		}
		case Transition.PREDICATE: {
			// Upfront hasSemanticPredicate(atn) gate guarantees predicateEvaluator != null here.
			PredicateTransition pt = (PredicateTransition) tr;
			if (!predicateEvaluator.eval(pt.ruleIndex, pt.predIndex, pt.isCtxDependent, tok)) {
				String reason = postEofDrain ? "semantic predicate rejected at EOF" : "semantic predicate rejected";
				deathTraces.add(new ConflictDeathTrace(
					forkDecision, forkRuleIndex, forkTokenIndex, forkAlt, stepIdx, tok, reason));
				return false;
			}
			break;
		}
		case Transition.ATOM:
			if (postEofDrain) {
				return false;
			}
			if (ttype != ((AtomTransition) tr).label) {
				deathTraces.add(new ConflictDeathTrace(
					forkDecision, forkRuleIndex, forkTokenIndex, forkAlt, stepIdx, tok,
					"expected " + vocabulary.getDisplayName(((AtomTransition) tr).label)));
				return false;
			}
			break;
		case Transition.RANGE:
		case Transition.SET:
		case Transition.NOT_SET:
		case Transition.WILDCARD:
			if (postEofDrain) {
				return false;
			}
			if (ttype == IntStream.EOF || !tr.matches(ttype, Token.MIN_USER_TOKEN_TYPE, maxSym)) {
				deathTraces.add(new ConflictDeathTrace(
					forkDecision, forkRuleIndex, forkTokenIndex, forkAlt, stepIdx, tok,
					"token mismatch at set/wildcard"));
				return false;
			}
			break;
		default:
			return false;
		}

		if (checkCap && worklist.size() + ready.size() >= maxActiveStacks) {
			deathTraces.add(new ConflictDeathTrace(
				forkDecision, p.ruleIndex, stepIdx, capAlt, stepIdx, tok, "maxActiveStacks cap reached"));
			return true;
		}

		StackState next;
		if (forkOnPass) {
			next = new StackState(
				st.atnState, st.callHead, st.precHead, st.treeEventHead,
				forkDecision, forkRuleIndex, forkAlt, forkTokenIndex, cloneSpine(st.activeSpine));
		}
		else {
			next = st;
			next.forkDecision = forkDecision;
			next.forkRuleIndex = forkRuleIndex;
			next.forkAlt = forkAlt;
			next.forkTokenIndex = forkTokenIndex;
		}

		if (type == Transition.ATOM || type == Transition.RANGE
			|| type == Transition.SET || type == Transition.NOT_SET || type == Transition.WILDCARD) {
			ready.add(new ReadyTransition(next, tr));
		}
		else if (type == Transition.RULE) {
			pushRuleTransition(next, p, (RuleTransition) tr, stepIdx, tok, worklist, deathTraces);
		}
		else {
			if (type == Transition.EPSILON
				&& pushRecursionContextStates.get(p.stateNumber)
				&& !(tr.target instanceof LoopEndState)) {
				int recRule = arena.callRuleIndex(next.callHead);
				int recInv = arena.callInvokingState(next.callHead);
				next.treeEventHead = arena.appendTreeEvent(
					next.treeEventHead, MsllEventArena.EVT_PUSH_REC_RULE, recRule, recInv);
			}
			next.atnState = tr.target.stateNumber;
			worklist.add(next);
		}
		return false;
	}

	private static final class ValidationBox<V> {
		V value;
	}

	private static <V> boolean evaluatePureTree(@NotNull ParserRuleContext ctx,
												@NotNull PureSemanticSpec<V> spec,
												@NotNull ValidationBox<V> out)
	{
		int count = ctx.getChildCount();
		List<V> childValues = count == 0 ? Collections.<V>emptyList() : new ArrayList<V>(count);
		List<Token> tokens = null;
		ValidationBox<V> childBox = new ValidationBox<V>();
		for (int i = 0; i < count; i++) {
			ParseTree child = ctx.getChild(i);
			if (child instanceof TerminalNode) {
				Token tok = ((TerminalNode) child).getSymbol();
				if (tokens == null) {
					tokens = new ArrayList<Token>(count);
				}
				tokens.add(tok);
				childValues.add(spec.onTerminal(tok));
			}
			else {
				if (!evaluatePureTree((ParserRuleContext) child, spec, childBox)) {
					return false;
				}
				childValues.add(childBox.value);
			}
		}
		List<Token> tokenList = tokens != null ? tokens : Collections.<Token>emptyList();
		int ruleIndex = ctx.getRuleIndex();
		int altNum = ctx.getAltNumber();
		if (!spec.validateAlt(ruleIndex, altNum, childValues, tokenList)) {
			return false;
		}
		out.value = spec.reduceAlt(ruleIndex, altNum, childValues, tokenList);
		return true;
	}
}
