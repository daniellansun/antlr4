/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.analysis.WitnessSentenceBuilder;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ErrorMessageCatalog;
import org.antlr.v4.runtime.ErrorMessageContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ast.AltAST;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private isolated witness replay, reachability, and outer-alternative
 * state annotation companion for {@link ErrorSiteEnumerator} ({@code NG8}).
 *
 * @since 4.13.2.25
 */
final class ErrorSiteWitnessReplay {

	private static final long MAX_WITNESS_REPLAY_STEPS = 100_000L;

	private ErrorSiteWitnessReplay() {
	}

	static ErrorSiteEnumerator.ReplayOutcome replayWitness(Grammar g,
														   ATN isolatedAtn,
														   int startRuleIndex,
														   int[] witnessTokens,
														   final int expectedState,
														   final long[] cumulativeBudget)
	{
		if (isolatedAtn == null || startRuleIndex < 0 || startRuleIndex >= isolatedAtn.ruleToStartState.length) {
			return new ErrorSiteEnumerator.ReplayOutcome(false, false, -1, null);
		}
		if (cumulativeBudget != null && cumulativeBudget[0] <= 0L) {
			return new ErrorSiteEnumerator.ReplayOutcome(false, false, -1, null);
		}
		CommonTokenStream cts = WitnessSentenceBuilder.toTokenStream(g, witnessTokens);
		final long[] remainingSteps = { MAX_WITNESS_REPLAY_STEPS };
		GrammarParserInterpreter parser = new GrammarParserInterpreter(g, isolatedAtn, cts) {
			@Override
			protected void visitState(ATNState p) {
				if (--remainingSteps[0] <= 0L) {
					throw new ParseCancellationException("Witness replay step budget exceeded");
				}
				if (cumulativeBudget != null && --cumulativeBudget[0] <= 0L) {
					throw new ParseCancellationException("Cumulative witness replay step budget exceeded");
				}
				super.visitState(p);
			}
		};
		parser.removeErrorListeners();
		final boolean[] anyError = { false };
		final int[] hitState = { -1 };
		final boolean[] matchedExpected = { false };
		final ErrorMessageContext.SiteKind[] hitKind = { null };
		ResilientErrorStrategy strat = new ResilientErrorStrategy(false);
		strat.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				anyError[0] = true;
				int st = ctx.getStateNumber();
				if (hitState[0] < 0) {
					hitState[0] = st;
					hitKind[0] = ctx.getSiteKind();
				}
				if (expectedState >= 0 && st == expectedState) {
					matchedExpected[0] = true;
					hitState[0] = st;
					hitKind[0] = ctx.getSiteKind();
				}
				return null;
			}
		});
		parser.setErrorHandler(strat);
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				anyError[0] = true;
			}
		});
		boolean predicated = hasReachablePredicate(isolatedAtn, startRuleIndex);
		try {
			parser.parse(startRuleIndex);
		}
		catch (ParseCancellationException ignored) {
			// Budget exhaustion cleanly terminates witness replay.
		}
		boolean matched = anyError[0] && (expectedState < 0 || matchedExpected[0]);
		return new ErrorSiteEnumerator.ReplayOutcome(matched, predicated, hitState[0], hitKind[0]);
	}

	static ATN deserializeIsolated(Grammar g) {
		if (g == null || g.atn == null) {
			return null;
		}
		char[] serialized = ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames()));
		return new ATNDeserializer().deserialize(serialized);
	}

	static String[][] mapStateAltLabels(Grammar g, ATN atn) {
		String[][] res = new String[atn.states.size()][];
		for (Rule r : g.rules.values()) {
			Map<String, List<Tuple2<Integer, AltAST>>> labels = r.getAltLabels();
			if (labels == null || labels.isEmpty()) {
				continue;
			}
			Map<Integer, String> altToLabel = new HashMap<Integer, String>();
			for (Map.Entry<String, List<Tuple2<Integer, AltAST>>> entry : labels.entrySet()) {
				for (Tuple2<Integer, AltAST> p : entry.getValue()) {
					altToLabel.put(p.getItem1(), entry.getKey());
				}
			}
			markRuleAltStates(atn, r.index, altToLabel, res, null);
		}
		return res;
	}

	static int[] mapStateAltNumbers(Grammar g, ATN atn) {
		int[] altNums = new int[atn.states.size()];
		for (Rule r : g.rules.values()) {
			markRuleAltStates(atn, r.index, null, null, altNums);
		}
		return altNums;
	}

	private static void markRuleAltStates(ATN atn,
										  int ruleIndex,
										  Map<Integer, String> altToLabel,
										  String[][] labelsOut,
										  int[] altNumsOut)
	{
		if (ruleIndex < 0 || ruleIndex >= atn.ruleToStartState.length) {
			return;
		}
		RuleStartState start = atn.ruleToStartState[ruleIndex];
		if (start == null || start.getNumberOfTransitions() == 0) {
			return;
		}
		ATNState first = start.transition(0).target;
		if (!(first instanceof BlockStartState)) {
			return;
		}
		BlockStartState bss = (BlockStartState) first;
		int nAlts = bss.getNumberOfTransitions();
		for (int alt = 1; alt <= nAlts; alt++) {
			String lbl = altToLabel != null ? altToLabel.get(Integer.valueOf(alt)) : null;
			ATNState altStart = bss.transition(alt - 1).target;
			ArrayDeque<ATNState> q = new ArrayDeque<ATNState>();
			BitSet visited = new BitSet(atn.states.size());
			q.add(altStart);
			visited.set(altStart.stateNumber);
			while (!q.isEmpty()) {
				ATNState cur = q.poll();
				if (cur == bss.endState || cur instanceof RuleStopState || cur.ruleIndex != ruleIndex) {
					continue;
				}
				if (labelsOut != null && lbl != null && labelsOut[cur.stateNumber] == null) {
					labelsOut[cur.stateNumber] = new String[] { lbl };
				}
				if (altNumsOut != null && altNumsOut[cur.stateNumber] == 0) {
					altNumsOut[cur.stateNumber] = alt;
				}
				for (int ti = 0, nt = cur.getNumberOfTransitions(); ti < nt; ti++) {
					Transition tr = cur.transition(ti);
					ATNState next = tr instanceof RuleTransition
						? ((RuleTransition) tr).followState
						: tr.target;
					if (next != null && next.ruleIndex == ruleIndex && !visited.get(next.stateNumber)) {
						visited.set(next.stateNumber);
						q.add(next);
					}
				}
			}
		}
	}

	/**
	 * Performs BFS strictly from {@code atn.ruleToStartState[startRuleIndex]}
	 * to determine whether any {@link PredicateTransition} is reachable from
	 * that start rule.
	 */
	static boolean hasReachablePredicate(ATN atn, int startRuleIndex) {
		if (atn == null || startRuleIndex < 0 || startRuleIndex >= atn.ruleToStartState.length) {
			return false;
		}
		RuleStartState start = atn.ruleToStartState[startRuleIndex];
		if (start == null) {
			return false;
		}
		BitSet visited = new BitSet(atn.states.size());
		ArrayDeque<ATNState> queue = new ArrayDeque<ATNState>(32);
		visited.set(start.stateNumber);
		queue.add(start);
		while (!queue.isEmpty()) {
			ATNState s = queue.poll();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof PredicateTransition) {
					return true;
				}
				ATNState tgt = tr.target;
				if (tgt != null && !visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					queue.add(tgt);
				}
				if (tr instanceof RuleTransition) {
					ATNState follow = ((RuleTransition) tr).followState;
					if (follow != null && !visited.get(follow.stateNumber)) {
						visited.set(follow.stateNumber);
						queue.add(follow);
					}
				}
			}
		}
		return false;
	}
}
