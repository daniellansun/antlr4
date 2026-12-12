/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.InterpreterRuleContext;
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
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Arena-backed multi-stack LL(*) interactive parser interpreter grounded in
 * MSLL (Zhang, arXiv:2609.19063, 2026) and CoStar++ (Lasser et al., NFM 2023).
 *
 * <p>Key architectural properties:</p>
 * <ul>
 *   <li><strong>O(1)-fork append-only event arena:</strong> parse-tree
 *       construction events are recorded in a shared flat {@code int[]}
 *       persistent DAG ({@code 4 ints = 16 B} per event) rather than copying
 *       open parse-tree prefixes on fork, eliminating quadratic prefix-copying
 *       overhead on large inputs.</li>
 *   <li><strong>Full ANTLR 4 left-recursion support:</strong> persistent call
 *       and precedence stacks natively evaluate
 *       {@link PrecedencePredicateTransition} and left-recursive
 *       {@link StarLoopEntryState#precedenceRuleDecision} loops.</li>
 *   <li><strong>Deterministic-before-fork scheduling:</strong> consults
 *       {@link ATNStaticSummary#getStaticLl1Alt} and
 *       {@link ATNStaticSummary#getStaticPrecedenceLl1Alt} at every decision
 *       point to advance unambiguous LL(1) states in place with zero forking
 *       and prune proven-dead alternatives immediately.</li>
 *   <li><strong>Greedy-first ambiguity discovery &amp; diagnostics:</strong>
 *       explores ambiguous alternatives in grammar declaration order, records
 *       {@link ConflictDeathTrace} diagnostics for pruned branches, and lazily
 *       materializes {@link InterpreterRuleContext} parse trees (and optional
 *       {@link PureSemanticSpec} values) solely for surviving root stacks.</li>
 * </ul>
 *
 * @since 4.13.2.21
 */
public class MSLLParserInterpreter {
	private static final int EVT_ENTER_RULE = 1;
	private static final int EVT_PUSH_REC_RULE = 2;
	private static final int EVT_CONSUME_TOKEN = 3;
	private static final int EVT_EXIT_RULE = 4;
	private static final int EVT_UNROLL_REC = 5;
	private static final int EVT_SET_ALT = 6;

	private static final int EVENT_STRIDE = 4;
	private static final int CALL_STRIDE = 4;
	private static final int PREC_STRIDE = 2;

	private static final int DEFAULT_MAX_ACTIVE_STACKS = 4096;

	private final String grammarFileName;
	private final Vocabulary vocabulary;
	private final String[] ruleNames;
	private final ATN atn;
	private final TokenStream input;
	private final BitSet pushRecursionContextStates;
	private final int maxSym;
	private int maxActiveStacks = DEFAULT_MAX_ACTIVE_STACKS;

	// Persistent append-only arenas reset on each parse().
	private int[] treeEventArena;
	private int treeEventCount;
	private int[] callArena;
	private int callCount;
	private int[] precArena;
	private int precCount;

	/**
	 * Compact stack descriptor referencing persistent arena heads so
	 * forking is strictly O(1) with zero tree copying.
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
		long activeSpineLow;
		int branchId;

		StackState(int atnState, int callHead, int precHead, int treeEventHead,
				   int forkDecision, int forkRuleIndex, int forkAlt, int forkTokenIndex,
				   long activeSpineLow, int branchId) {
			this.atnState = atnState;
			this.callHead = callHead;
			this.precHead = precHead;
			this.treeEventHead = treeEventHead;
			this.forkDecision = forkDecision;
			this.forkRuleIndex = forkRuleIndex;
			this.forkAlt = forkAlt;
			this.forkTokenIndex = forkTokenIndex;
			this.activeSpineLow = activeSpineLow;
			this.branchId = branchId;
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

	public String getGrammarFileName() {
		return grammarFileName;
	}

	public Vocabulary getVocabulary() {
		return vocabulary;
	}

	public String[] getRuleNames() {
		return ruleNames;
	}

	public ATN getATN() {
		return atn;
	}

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
		return parseInternal(startRuleIndex, null);
	}

	/**
	 * Parses starting at {@code startRuleIndex} and evaluates all surviving
	 * parse trees with {@code spec}, pruning branches rejected by
	 * {@link PureSemanticSpec#validateAlt}.
	 */
	@NotNull
	public <V> MSLLResult<V> parseAndEvaluate(int startRuleIndex, @NotNull PureSemanticSpec<V> spec) {
		return parseInternal(startRuleIndex, spec);
	}

	private void initArenas() {
		treeEventArena = new int[256 * EVENT_STRIDE];
		treeEventCount = 0;
		callArena = new int[64 * CALL_STRIDE];
		callCount = 0;
		precArena = new int[32 * PREC_STRIDE];
		precCount = 0;
	}

	private int appendTreeEvent(int prevEvent, int kind, int payload, int w2, int w3) {
		int idx = treeEventCount;
		int off = idx * EVENT_STRIDE;
		if (off + EVENT_STRIDE > treeEventArena.length) {
			treeEventArena = Arrays.copyOf(treeEventArena, treeEventArena.length << 1);
		}
		treeEventArena[off] = prevEvent;
		treeEventArena[off + 1] = (kind << 28) | (payload & 0x0FFFFFFF);
		treeEventArena[off + 2] = w2;
		treeEventArena[off + 3] = w3;
		treeEventCount = idx + 1;
		return idx;
	}

	private int pushCallFrame(int parentCall, int returnState, int ruleIndex, boolean isPrecRule, int invokingState) {
		int idx = callCount;
		int off = idx * CALL_STRIDE;
		if (off + CALL_STRIDE > callArena.length) {
			callArena = Arrays.copyOf(callArena, callArena.length << 1);
		}
		callArena[off] = parentCall;
		callArena[off + 1] = returnState;
		callArena[off + 2] = (ruleIndex & 0x7FFFFFFF) | (isPrecRule ? 0x80000000 : 0);
		callArena[off + 3] = invokingState;
		callCount = idx + 1;
		return idx;
	}

	private int pushPrecFrame(int parentPrec, int prec) {
		int idx = precCount;
		int off = idx * PREC_STRIDE;
		if (off + PREC_STRIDE > precArena.length) {
			precArena = Arrays.copyOf(precArena, precArena.length << 1);
		}
		precArena[off] = parentPrec;
		precArena[off + 1] = prec;
		precCount = idx + 1;
		return idx;
	}

	private int currentPrecedence(int precHead) {
		return precHead >= 0 ? precArena[precHead * PREC_STRIDE + 1] : 0;
	}

	@NotNull
	private <V> MSLLResult<V> parseInternal(int startRuleIndex, @Nullable PureSemanticSpec<V> spec) {
		initArenas();
		final ATNStaticSummary summary = atn.getStaticSummary();
		final RuleStartState startState = atn.ruleToStartState[startRuleIndex];
		final List<Token> seenTokens = new ArrayList<Token>(64);
		final List<ConflictDeathTrace> deathTraces = new ArrayList<ConflictDeathTrace>();
		final List<CompletedStack> completed = new ArrayList<CompletedStack>();

		int rootCall = pushCallFrame(-1, -1, startRuleIndex, startState.isPrecedenceRule, ATNState.INVALID_STATE_NUMBER);
		int rootPrec = startState.isPrecedenceRule ? pushPrecFrame(-1, 0) : -1;
		int rootEvt = appendTreeEvent(-1, EVT_ENTER_RULE, startRuleIndex, ATNState.INVALID_STATE_NUMBER, 0);
		long initSpine = startRuleIndex < 64 ? (1L << startRuleIndex) : 0L;

		int nextBranchId = 1;
		List<StackState> active = new ArrayList<StackState>(8);
		active.add(new StackState(startState.stateNumber, rootCall, rootPrec, rootEvt, -1, -1, 0, -1, initSpine, nextBranchId++));

		int peakActive = 1;
		int totalForks = 0;
		int maxCompletedStep = -1;
		int stepIdx = 0;

		// Reusable per-step worklist and open-addressed (state, callHead, precHead, branchId) dedup table.
		ArrayList<StackState> worklist = new ArrayList<StackState>(16);
		ArrayList<ReadyTransition> ready = new ArrayList<ReadyTransition>(16);
		long[] stepVisited = new long[128];
		int stepVisitedCount = 0;

		while (!active.isEmpty()) {
			Token tok = input.LT(1);
			int ttype = tok.getType();
			seenTokens.add(tok);

			ready.clear();
			worklist.clear();
			if (stepVisitedCount > 0) {
				Arrays.fill(stepVisited, 0L);
				stepVisitedCount = 0;
			}

			// Push in reverse so LIFO preserves greedy-first grammar declaration order.
			for (int i = active.size() - 1; i >= 0; i--) {
				worklist.add(active.get(i));
			}

			while (!worklist.isEmpty()) {
				StackState st = worklist.remove(worklist.size() - 1);

				// Fast-forward single-edge non-branching epsilon transitions without touching dedup.
				ATNState p = atn.states.get(st.atnState);
				while (p.getStateType() != ATNState.RULE_STOP && p.getNumberOfTransitions() == 1) {
					Transition t0 = p.transition(0);
					if (t0.getSerializationType() != Transition.EPSILON) {
						break;
					}
					if (pushRecursionContextStates.get(p.stateNumber) && !(t0.target instanceof LoopEndState)) {
						int callOff = st.callHead * CALL_STRIDE;
						int recRule = callArena[callOff + 2] & 0x7FFFFFFF;
						int recInv = callArena[callOff + 3];
						st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_PUSH_REC_RULE, recRule, recInv, 0);
					}
					p = t0.target;
					st.atnState = p.stateNumber;
				}

				long visitKey = mixStepKey(st.atnState, st.callHead, st.precHead, st.branchId);
				if (stepVisitedCount * 2 >= stepVisited.length) {
					stepVisited = rehashStepVisited(stepVisited);
				}
				if (!addStepVisited(stepVisited, visitKey)) {
					if (st.forkDecision >= 0) {
						deathTraces.add(new ConflictDeathTrace(
							st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
							st.forkAlt, stepIdx, tok, "epsilon cycle / duplicate configuration"));
					}
					continue;
				}
				stepVisitedCount++;

				if (p.getStateType() == ATNState.RULE_STOP) {
					int callOff = st.callHead * CALL_STRIDE;
					int parentCall = callArena[callOff];
					int retState = callArena[callOff + 1];
					int meta = callArena[callOff + 2];
					int exitedRule = meta & 0x7FFFFFFF;
					boolean isPrec = (meta & 0x80000000) != 0;

					st.callHead = parentCall;
					if (isPrec) {
						st.precHead = precArena[st.precHead * PREC_STRIDE];
						st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_UNROLL_REC, exitedRule, stepIdx, 0);
					}
					else {
						st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_EXIT_RULE, exitedRule, stepIdx, 0);
					}
					if (exitedRule < 64) {
						st.activeSpineLow &= ~(1L << exitedRule);
					}
					if (retState < 0) {
						if (stepIdx > maxCompletedStep) {
							maxCompletedStep = stepIdx;
						}
						completed.add(new CompletedStack(st, stepIdx));
						continue;
					}
					st.atnState = retState;
					worklist.add(st);
					continue;
				}

				int nTrans = p.getNumberOfTransitions();
				if (nTrans == 0) {
					continue;
				}

				if (nTrans > 1) {
					DecisionState ds = (DecisionState) p;
					int chosenAlt = 0;
					if (summary != null) {
						if (p instanceof StarLoopEntryState && ((StarLoopEntryState) p).precedenceRuleDecision) {
							chosenAlt = summary.getStaticPrecedenceLl1Alt(ds.decision, currentPrecedence(st.precHead), ttype);
						}
						else {
							chosenAlt = summary.getStaticLl1Alt(ds.decision, ttype);
						}
					}
					if (chosenAlt == ATNStaticSummary.LL1_NO_VIABLE_ALT) {
						if (st.forkDecision >= 0) {
							deathTraces.add(new ConflictDeathTrace(
								st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
								st.forkAlt, stepIdx, tok, "static LL(1) no viable alternative"));
						}
						continue;
					}
					if (chosenAlt > 0 && chosenAlt <= nTrans) {
						st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_SET_ALT, chosenAlt, p.stateNumber, ds.decision);
						dispatchTransition(st, p, p.transition(chosenAlt - 1), ttype, stepIdx, tok,
							worklist, ready, deathTraces);
						continue;
					}
					// True local conflict / multi-token lookahead: fork in declaration order (push reverse for LIFO).
					totalForks += (nTrans - 1);
					for (int altIdx = nTrans - 1; altIdx >= 0; altIdx--) {
						if (worklist.size() + ready.size() >= maxActiveStacks) {
							deathTraces.add(new ConflictDeathTrace(
								ds.decision, p.ruleIndex, stepIdx, altIdx + 1, stepIdx, tok, "maxActiveStacks cap reached"));
							continue;
						}
						int altEvt = appendTreeEvent(st.treeEventHead, EVT_SET_ALT, altIdx + 1, p.stateNumber, ds.decision);
						StackState forked = new StackState(
							st.atnState, st.callHead, st.precHead, altEvt,
							ds.decision, p.ruleIndex, altIdx + 1, stepIdx, st.activeSpineLow, nextBranchId++);
						dispatchTransition(forked, p, p.transition(altIdx), ttype, stepIdx, tok,
							worklist, ready, deathTraces);
					}
					continue;
				}

				dispatchTransition(st, p, p.transition(0), ttype, stepIdx, tok,
					worklist, ready, deathTraces);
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
				st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_CONSUME_TOKEN, stepIdx, ttype, 0);
				st.atnState = rt.transition.target.stateNumber;
				st.activeSpineLow = 0L;
				active.add(st);
			}

			if (ttype == Token.EOF) {
				// Allow stacks that matched an explicit EOF atom to reach RULE_STOP on the next pass.
				stepIdx++;
				// Run one final completion expansion without advancing past EOF.
				expandEofCompletions(active, completed, deathTraces, seenTokens.get(seenTokens.size() - 1), stepIdx, nextBranchId);
				for (int i = 0, n = completed.size(); i < n; i++) {
					if (completed.get(i).tokenStep > maxCompletedStep) {
						maxCompletedStep = completed.get(i).tokenStep;
					}
				}
				break;
			}
			input.consume();
			stepIdx++;
		}

		// Filter to surviving stacks completing at the furthest token position (greedy-first order).
		List<ParserRuleContext> trees = new ArrayList<ParserRuleContext>();
		List<V> values = spec != null ? new ArrayList<V>() : Collections.<V>emptyList();
		for (int i = 0, n = completed.size(); i < n; i++) {
			CompletedStack cs = completed.get(i);
			if (cs.tokenStep < maxCompletedStep) {
				continue;
			}
			ParserRuleContext tree = materializeTree(cs.stack.treeEventHead, seenTokens);
			if (spec != null) {
				ValidationBox<V> box = new ValidationBox<V>();
				if (!evaluatePureTree(tree, spec, box)) {
					int fd = cs.stack.forkDecision;
					if (fd >= 0) {
						deathTraces.add(new ConflictDeathTrace(
							fd, cs.stack.forkRuleIndex, cs.stack.forkTokenIndex,
							cs.stack.forkAlt, cs.tokenStep, null, "PureSemanticSpec.validateAlt rejected"));
					}
					continue;
				}
				trees.add(tree);
				values.add(box.value);
			}
			else {
				trees.add(tree);
			}
		}

		return new MSLLResult<V>(trees, values, deathTraces, peakActive, totalForks, treeEventCount);
	}

	private void expandEofCompletions(List<StackState> active,
									  List<CompletedStack> completed,
									  List<ConflictDeathTrace> deathTraces,
									  Token eofTok,
									  int stepIdx,
									  int nextBranchId)
	{
		ArrayList<StackState> worklist = new ArrayList<StackState>(active.size());
		for (int i = active.size() - 1; i >= 0; i--) {
			worklist.add(active.get(i));
		}
		long[] visited = new long[64];
		int visitedCount = 0;
		while (!worklist.isEmpty()) {
			StackState st = worklist.remove(worklist.size() - 1);
			long key = mixStepKey(st.atnState, st.callHead, st.precHead, st.branchId);
			if (visitedCount * 2 >= visited.length) {
				visited = rehashStepVisited(visited);
			}
			if (!addStepVisited(visited, key)) {
				continue;
			}
			visitedCount++;
			ATNState p = atn.states.get(st.atnState);
			if (p.getStateType() == ATNState.RULE_STOP) {
				int callOff = st.callHead * CALL_STRIDE;
				int parentCall = callArena[callOff];
				int retState = callArena[callOff + 1];
				int meta = callArena[callOff + 2];
				int exitedRule = meta & 0x7FFFFFFF;
				boolean isPrec = (meta & 0x80000000) != 0;
				st.callHead = parentCall;
				if (isPrec) {
					st.precHead = precArena[st.precHead * PREC_STRIDE];
					st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_UNROLL_REC, exitedRule, stepIdx, 0);
				}
				else {
					st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_EXIT_RULE, exitedRule, stepIdx, 0);
				}
				if (retState < 0) {
					completed.add(new CompletedStack(st, stepIdx));
				}
				else {
					st.atnState = retState;
					worklist.add(st);
				}
				continue;
			}
			int n = p.getNumberOfTransitions();
			for (int i = n - 1; i >= 0; i--) {
				Transition tr = p.transition(i);
				int type = tr.getSerializationType();
				if (type == Transition.EPSILON || type == Transition.ACTION || type == Transition.PREDICATE) {
					StackState next = i == 0 ? st : new StackState(
						st.atnState, st.callHead, st.precHead, st.treeEventHead,
						st.forkDecision, st.forkRuleIndex, st.forkAlt, st.forkTokenIndex, st.activeSpineLow, nextBranchId++);
					next.atnState = tr.target.stateNumber;
					worklist.add(next);
				}
				else if (type == Transition.PRECEDENCE) {
					int req = ((PrecedencePredicateTransition) tr).precedence;
					if (req >= currentPrecedence(st.precHead)) {
						StackState next = i == 0 ? st : new StackState(
							st.atnState, st.callHead, st.precHead, st.treeEventHead,
							st.forkDecision, st.forkRuleIndex, st.forkAlt, st.forkTokenIndex, st.activeSpineLow, nextBranchId++);
						next.atnState = tr.target.stateNumber;
						worklist.add(next);
					}
					else if (st.forkDecision >= 0) {
						deathTraces.add(new ConflictDeathTrace(
							st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
							st.forkAlt, stepIdx, eofTok, "precedence predicate rejected at EOF"));
					}
				}
			}
		}
	}

	private void dispatchTransition(StackState st,
									ATNState p,
									Transition tr,
									int ttype,
									int stepIdx,
									Token tok,
									ArrayList<StackState> worklist,
									ArrayList<ReadyTransition> ready,
									List<ConflictDeathTrace> deathTraces)
	{
		switch (tr.getSerializationType()) {
		case Transition.EPSILON:
			if (pushRecursionContextStates.get(p.stateNumber) && !(tr.target instanceof LoopEndState)) {
				int callOff = st.callHead * CALL_STRIDE;
				int recRule = callArena[callOff + 2] & 0x7FFFFFFF;
				int recInv = callArena[callOff + 3];
				st.treeEventHead = appendTreeEvent(st.treeEventHead, EVT_PUSH_REC_RULE, recRule, recInv, 0);
			}
			st.atnState = tr.target.stateNumber;
			worklist.add(st);
			return;

		case Transition.RULE: {
			RuleTransition rt = (RuleTransition) tr;
			RuleStartState targetRule = (RuleStartState) rt.target;
			int ruleIdx = targetRule.ruleIndex;
			if (ruleIdx >= 0 && ruleIdx < 64 && (st.activeSpineLow & (1L << ruleIdx)) != 0L) {
				if (st.forkDecision >= 0) {
					deathTraces.add(new ConflictDeathTrace(
						st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
						st.forkAlt, stepIdx, tok, "zero-consumption left-recursive cycle"));
				}
				return;
			}
			long nextSpine = ruleIdx >= 0 && ruleIdx < 64 ? (st.activeSpineLow | (1L << ruleIdx)) : st.activeSpineLow;
			int newCall = pushCallFrame(st.callHead, rt.followState.stateNumber, ruleIdx, targetRule.isPrecedenceRule, p.stateNumber);
			int newPrec = targetRule.isPrecedenceRule ? pushPrecFrame(st.precHead, rt.precedence) : st.precHead;
			int newEvt = appendTreeEvent(st.treeEventHead, EVT_ENTER_RULE, ruleIdx, p.stateNumber, 0);
			st.callHead = newCall;
			st.precHead = newPrec;
			st.treeEventHead = newEvt;
			st.activeSpineLow = nextSpine;
			st.atnState = targetRule.stateNumber;
			worklist.add(st);
			return;
		}

		case Transition.PRECEDENCE: {
			int reqPrec = ((PrecedencePredicateTransition) tr).precedence;
			int curPrec = currentPrecedence(st.precHead);
			if (reqPrec >= curPrec) {
				st.atnState = tr.target.stateNumber;
				worklist.add(st);
			}
			else if (st.forkDecision >= 0) {
				deathTraces.add(new ConflictDeathTrace(
					st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
					st.forkAlt, stepIdx, tok, "precedence " + reqPrec + " < " + curPrec));
			}
			return;
		}

		case Transition.PREDICATE:
		case Transition.ACTION:
			// Interactive MSLL evaluates grammar structure without executing stateful actions.
			st.atnState = tr.target.stateNumber;
			worklist.add(st);
			return;

		case Transition.ATOM: {
			int label = ((AtomTransition) tr).label;
			if (ttype == label) {
				ready.add(new ReadyTransition(st, tr));
			}
			else if (st.forkDecision >= 0) {
				deathTraces.add(new ConflictDeathTrace(
					st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
					st.forkAlt, stepIdx, tok, "expected " + vocabulary.getDisplayName(label)));
			}
			return;
		}

		case Transition.RANGE:
		case Transition.SET:
		case Transition.NOT_SET:
		case Transition.WILDCARD: {
			if (ttype != IntStream.EOF && tr.matches(ttype, Token.MIN_USER_TOKEN_TYPE, maxSym)) {
				ready.add(new ReadyTransition(st, tr));
			}
			else if (st.forkDecision >= 0) {
				deathTraces.add(new ConflictDeathTrace(
					st.forkDecision, st.forkRuleIndex, st.forkTokenIndex,
					st.forkAlt, stepIdx, tok, "token mismatch at set/wildcard"));
			}
			return;
		}

		default:
			return;
		}
	}

	@NotNull
	private ParserRuleContext materializeTree(int eventHead, List<Token> seenTokens) {
		int len = 0;
		for (int cur = eventHead; cur >= 0; cur = treeEventArena[cur * EVENT_STRIDE]) {
			len++;
		}
		int[] chain = new int[len];
		int pos = len;
		for (int cur = eventHead; cur >= 0; cur = treeEventArena[cur * EVENT_STRIDE]) {
			chain[--pos] = cur;
		}

		ParserRuleContext root = null;
		ParserRuleContext cur = null;
		Token lastConsumed = null;
		int nextTokIdx = 0;

		for (int i = 0; i < len; i++) {
			int off = chain[i] * EVENT_STRIDE;
			int kindAndPayload = treeEventArena[off + 1];
			int kind = kindAndPayload >>> 28;
			int payload = kindAndPayload & 0x0FFFFFFF;
			int w2 = treeEventArena[off + 2];

			switch (kind) {
			case EVT_ENTER_RULE: {
				InterpreterRuleContext ctx = new InterpreterRuleContext(cur, w2, payload);
				if (nextTokIdx < seenTokens.size()) {
					ctx.start = seenTokens.get(nextTokIdx);
				}
				if (cur != null) {
					cur.addChild(ctx);
				}
				else {
					root = ctx;
				}
				cur = ctx;
				break;
			}

			case EVT_PUSH_REC_RULE: {
				ParserRuleContext parent = cur != null ? (ParserRuleContext) cur.parent : null;
				InterpreterRuleContext rec = new InterpreterRuleContext(parent, w2, payload);
				if (cur != null) {
					rec.start = cur.start;
					cur.stop = lastConsumed != null ? lastConsumed : cur.start;
					if (parent != null && parent.children != null && !parent.children.isEmpty()
						&& parent.children.get(parent.children.size() - 1) == cur) {
						parent.removeLastChild();
					}
					cur.parent = rec;
					rec.addChild(cur);
					if (parent != null) {
						parent.addChild(rec);
					}
					else {
						root = rec;
					}
				}
				cur = rec;
				break;
			}

			case EVT_SET_ALT:
				if (cur != null && cur.getAltNumber() == ATN.INVALID_ALT_NUMBER) {
					cur.setAltNumber(payload);
				}
				break;

			case EVT_CONSUME_TOKEN: {
				Token tok = seenTokens.get(payload);
				lastConsumed = tok;
				nextTokIdx = payload + 1;
				if (cur != null) {
					TerminalNodeImpl tn = new TerminalNodeImpl(tok);
					tn.setParent(cur);
					cur.addChild(tn);
				}
				break;
			}

			case EVT_EXIT_RULE:
			case EVT_UNROLL_REC:
				if (cur != null) {
					cur.stop = lastConsumed != null ? lastConsumed : cur.start;
					ParserRuleContext parent = (ParserRuleContext) cur.parent;
					if (parent == null) {
						root = cur;
					}
					cur = parent;
				}
				break;

			default:
				break;
			}
		}

		return root;
	}

	private static final class ValidationBox<V> {
		V value;
	}

	private static <V> boolean evaluatePureTree(@NotNull ParseTree node,
												@NotNull PureSemanticSpec<V> spec,
												@NotNull ValidationBox<V> out)
	{
		if (node instanceof TerminalNode) {
			out.value = spec.onTerminal(((TerminalNode) node).getSymbol());
			return true;
		}
		ParserRuleContext ctx = (ParserRuleContext) node;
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
				if (!evaluatePureTree(child, spec, childBox)) {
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

	private static long mixStepKey(int state, int callHead, int precHead, int branchId) {
		long h = (state + 1L) * 0x9E3779B97F4A7C15L;
		h ^= (callHead + 2L) * 0xBF58476D1CE4E5B9L;
		h ^= (precHead + 3L) * 0x94D049BB133111EBL;
		h ^= (branchId + 4L) * 0xD6E8FEB86659FD93L;
		h ^= (h >>> 30);
		return h == 0L ? 1L : h;
	}

	private static boolean addStepVisited(long[] table, long key) {
		int mask = table.length - 1;
		int slot = ((int) (key ^ (key >>> 32))) & mask;
		while (true) {
			long cur = table[slot];
			if (cur == 0L) {
				table[slot] = key;
				return true;
			}
			if (cur == key) {
				return false;
			}
			slot = (slot + 1) & mask;
		}
	}

	private static long[] rehashStepVisited(long[] old) {
		long[] next = new long[old.length << 1];
		for (int i = 0; i < old.length; i++) {
			long k = old[i];
			if (k != 0L) {
				addStepVisited(next, k);
			}
		}
		return next;
	}
}
