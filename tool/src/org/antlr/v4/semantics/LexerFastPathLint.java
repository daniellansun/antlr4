/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Read-only lexer fast-path {@code -perf-lint} pass ({@code PL301}).
 *
 * <p>Reports lexer modes and rules that fall off {@code FlatLexerTable} or
 * {@code fastSkipLo}/{@code fastHiddenLo}:</p>
 * <ul>
 *   <li>leading semantic predicates (before consuming a character), which
 *       suppress start-state caching and disable {@code FlatLexerTable} and
 *       {@code fastSkipLo} for the entire mode;</li>
 *   <li>{@code -> more} commands, which emit {@code KIND_SLOW} and force a
 *       {@code FlatLexerTable} slow-path exit on every match;</li>
 *   <li>whitespace rules carrying a custom embedded action
 *       ({@link LexerCustomAction}), which disqualify the rule from
 *       {@code fastSkipLo}/{@code fastHiddenLo} and {@code FlatLexerTable}
 *       {@code KIND_SKIP}/{@code KIND_CHANNEL};</li>
 *   <li>unsealed CR/CRLF whitespace rules or multi-state whitespace skip/hidden
 *       rules that prevent {@code LexerStaticFastPathAnalyzer} from sealing
 *       {@code fastSkipLo}/{@code fastHiddenLo} (probed on a read-only
 *       deserialized copy of the lexer ATN).</li>
 * </ul>
 */
final class LexerFastPathLint implements PerfLintPass {
	private static final int[] FAST_SKIP_PROBES = { ' ', '\t', '\f' };
	private static final int[] ALL_WS_CHARS = { ' ', '\t', '\f', '\r', '\n' };

	/**
	 * Returns whether {@code g} is a lexer grammar with an ATN and a mode table.
	 *
	 * @param g grammar being processed
	 * @return {@code true} when {@code g} is a {@link org.antlr.v4.tool.LexerGrammar} with an ATN and modes
	 * @since 4.13.2.25
	 */
	@Override
	public boolean appliesTo(Grammar g) {
		return g instanceof LexerGrammar && g.atn != null && ((LexerGrammar) g).modes != null;
	}

	/**
	 * Run.
	 *
	 * @param g grammar being processed
	 * @param report the report
	 * @since 4.13.2.25
	 */
	@Override
	public void run(Grammar g, PerfLintReport report) {
		LexerGrammar lg = (LexerGrammar) g;
		ATN atn = lg.atn;
		ATN probeAtn = deserializeReadOnlyCopy(lg);
		LexerATNSimulator sim = new LexerATNSimulator(null, probeAtn);

		int modeIdx = 0;
		for (Map.Entry<String, List<Rule>> entry : lg.modes.entrySet()) {
			String modeName = entry.getKey();
			List<Rule> modeRules = entry.getValue();
			inspectMode(atn, probeAtn, sim, modeIdx, modeName, modeRules, report);
			modeIdx++;
		}
	}

	private static void inspectMode(ATN atn,
									ATN probeAtn,
									LexerATNSimulator sim,
									int modeIdx,
									String modeName,
									List<Rule> modeRules,
									PerfLintReport report)
	{
		if (modeRules == null || modeRules.isEmpty()) {
			return;
		}
		List<Rule> leadingPredRules = new ArrayList<Rule>();
		Rule skipWsRule = null;
		Rule hiddenWsRule = null;
		boolean hasAnyTokenRule = false;

		for (int i = 0, n = modeRules.size(); i < n; i++) {
			Rule r = modeRules.get(i);
			if (r.isFragment() || r.ast == null) {
				continue;
			}
			hasAnyTokenRule = true;
			GrammarAST loc = PerfLintReport.ruleLocation(r);

			if (hasLeadingPredicate(atn, r.index)) {
				leadingPredRules.add(r);
			}
			ActionSummary actions = inspectRuleActions(atn, r.index);
			if (actions.hasMore) {
				report.add("PL301", loc, "mode " + modeName + ", rule " + r.name
					+ ": '-> more' emits KIND_SLOW and forces a FlatLexerTable slow-path exit on every match;"
					+ " prefer matching the full token in a single rule when possible");
			}
			boolean matchesAnyWs = matchesAnyLeadingChar(atn, r.index, ALL_WS_CHARS);
			if (matchesAnyWs && actions.hasCustom) {
				report.add("PL301", loc, "mode " + modeName + ", rule " + r.name
					+ ": whitespace rule uses a custom embedded action, disqualifying it from fastSkipLo/fastHiddenLo"
					+ " and FlatLexerTable KIND_SKIP/KIND_CHANNEL; prefer '-> skip' or '-> channel(HIDDEN)'");
			}
			else if (!actions.hasCustom && !actions.hasMore && matchesAnyLeadingChar(atn, r.index, FAST_SKIP_PROBES)) {
				if (actions.hasSkip && skipWsRule == null) {
					skipWsRule = r;
				}
				else if (actions.hasChannel && hiddenWsRule == null) {
					hiddenWsRule = r;
				}
			}
		}

		if (!hasAnyTokenRule) {
			return;
		}

		if (!leadingPredRules.isEmpty()) {
			report.add("PL301", PerfLintReport.ruleLocation(leadingPredRules.get(0)),
				"mode " + modeName + ": rule(s) " + ruleNames(leadingPredRules)
				+ " have leading semantic predicate(s) before consuming any character, disqualifying the entire mode"
				+ " from FlatLexerTable and fastSkipLo");
			return;
		}

		sim.match(CharStreams.fromString(""), modeIdx);
		DFA dfa = probeAtn.modeToDFA[modeIdx];
		DFAState ds0 = dfa.s0.get();
		if (ds0 == null || ds0.isAcceptState() || ds0.predicates != null || !ds0.isStaticLexerStart()) {
			report.add("PL301", PerfLintReport.ruleLocation(modeRules.get(0)), "mode " + modeName
				+ ": start state is not statically eligible for FlatLexerTable (nullable or predicated start closure)");
			return;
		}

		if (skipWsRule != null) {
			checkWhitespaceSealing(modeName, skipWsRule, "fastSkipLo", "-> skip",
				dfa.getFastSkipLoWithLf(), dfa.isFastSkipCrFree(), dfa.hasFastSkipCrSelfLoops(), report);
		}
		if (hiddenWsRule != null) {
			checkWhitespaceSealing(modeName, hiddenWsRule, "fastHiddenLo", "-> channel(...)",
				dfa.getFastHiddenLoWithLf(), dfa.isFastHiddenCrFree(), dfa.hasFastHiddenCrSelfLoops(), report);
		}
	}

	private static void checkWhitespaceSealing(String modeName,
											   Rule wsRule,
											   String maskName,
											   String cmdDesc,
											   long maskWithLf,
											   boolean crFree,
											   boolean crSelfLoops,
											   PerfLintReport report)
	{
		GrammarAST loc = PerfLintReport.ruleLocation(wsRule);
		if (maskWithLf == 0L) {
			report.add("PL301", loc, "mode " + modeName + ", rule " + wsRule.name
				+ ": whitespace " + cmdDesc + " rule is disqualified from " + maskName
				+ " (non-self-looping sequence such as '\\r\\n', single-char match without '+', or overlapping token rule);"
				+ " prefer a flat self-loop such as [ \\t\\r\\n]+ " + cmdDesc);
		}
		else if (!crFree && !crSelfLoops) {
			report.add("PL301", loc, "mode " + modeName + ", rule " + wsRule.name
				+ ": whitespace " + cmdDesc + " rule has unsealed CR/CRLF handling in " + maskName
				+ " ('\\r' is neither absent nor self-looping, preventing fast CRLF pre-scanning);"
				+ " prefer [ \\t\\r\\n]+ " + cmdDesc + " so '\\r' self-loops cleanly");
		}
	}

	private static ATN deserializeReadOnlyCopy(LexerGrammar lg) {
		char[] serialized = ATNSerializer.getSerializedAsChars(lg.atn, Arrays.asList(lg.getRuleNames()));
		return new ATNDeserializer().deserialize(serialized);
	}

	/**
	 * Returns {@code true} if rule {@code ruleIndex} can reach a
	 * {@link PredicateTransition} from its {@link RuleStartState} along pure
	 * epsilon/fragment transitions without consuming any character.
	 *
	 * @param atn the ATN
	 * @param ruleIndex the rule index
	 * @return {@code true} if rule {@code ruleIndex} can reach a {@link PredicateTransition} from its {@link RuleStartState} along pure epsilon/fragment transitions withou...
	 */
	private static boolean hasLeadingPredicate(ATN atn, int ruleIndex) {
		RuleStartState start = atn.ruleToStartState[ruleIndex];
		BitSet visited = new BitSet(atn.states.size());
		Deque<ATNState> stack = new ArrayDeque<ATNState>();
		visited.set(start.stateNumber);
		stack.push(start);
		while (!stack.isEmpty()) {
			ATNState s = stack.pop();
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr instanceof PredicateTransition) {
					return true;
				}
				if (!tr.isEpsilon()) {
					continue;
				}
				ATNState tgt = tr.target;
				if (!visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					stack.push(tgt);
				}
				if (tr instanceof RuleTransition) {
					ATNState follow = ((RuleTransition) tr).followState;
					if (canReachStopOnEpsilon(atn, tgt) && !visited.get(follow.stateNumber)) {
						visited.set(follow.stateNumber);
						stack.push(follow);
					}
				}
			}
		}
		return false;
	}

	private static boolean canReachStopOnEpsilon(ATN atn, ATNState start) {
		BitSet visited = new BitSet(atn.states.size());
		Deque<ATNState> stack = new ArrayDeque<ATNState>();
		visited.set(start.stateNumber);
		stack.push(start);
		while (!stack.isEmpty()) {
			ATNState s = stack.pop();
			if (s instanceof RuleStopState) {
				return true;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr.isEpsilon() && !(tr instanceof RuleTransition) && !visited.get(tr.target.stateNumber)) {
					visited.set(tr.target.stateNumber);
					stack.push(tr.target);
				}
			}
		}
		return false;
	}

	private static boolean matchesAnyLeadingChar(ATN atn, int ruleIndex, int[] chars) {
		RuleStartState start = atn.ruleToStartState[ruleIndex];
		BitSet visited = new BitSet(atn.states.size());
		Deque<ATNState> stack = new ArrayDeque<ATNState>();
		visited.set(start.stateNumber);
		stack.push(start);
		while (!stack.isEmpty()) {
			ATNState s = stack.pop();
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr.isEpsilon()) {
					ATNState tgt = tr.target;
					if (!visited.get(tgt.stateNumber)) {
						visited.set(tgt.stateNumber);
						stack.push(tgt);
					}
					if (tr instanceof RuleTransition) {
						ATNState follow = ((RuleTransition) tr).followState;
						if (canReachStopOnEpsilon(atn, tgt) && !visited.get(follow.stateNumber)) {
							visited.set(follow.stateNumber);
							stack.push(follow);
						}
					}
				}
				else {
					for (int c = 0; c < chars.length; c++) {
						if (tr.matches(chars[c], Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static ActionSummary inspectRuleActions(ATN atn, int ruleIndex) {
		ActionSummary summary = new ActionSummary();
		RuleStartState start = atn.ruleToStartState[ruleIndex];
		if (atn.lexerActions == null || atn.lexerActions.length == 0) {
			return summary;
		}
		BitSet visited = new BitSet(atn.states.size());
		Deque<ATNState> stack = new ArrayDeque<ATNState>();
		visited.set(start.stateNumber);
		stack.push(start);
		while (!stack.isEmpty()) {
			ATNState s = stack.pop();
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr instanceof ActionTransition) {
					int idx = ((ActionTransition) tr).actionIndex;
					if (idx >= 0 && idx < atn.lexerActions.length) {
						LexerAction act = atn.lexerActions[idx];
						if (act instanceof LexerMoreAction) {
							summary.hasMore = true;
						}
						else if (act instanceof LexerCustomAction) {
							summary.hasCustom = true;
						}
						else if (act instanceof LexerSkipAction) {
							summary.hasSkip = true;
						}
						else if (act instanceof LexerChannelAction) {
							summary.hasChannel = true;
						}
					}
				}
				ATNState tgt = tr.target;
				if (!visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					stack.push(tgt);
				}
				if (tr instanceof RuleTransition) {
					ATNState follow = ((RuleTransition) tr).followState;
					if (!visited.get(follow.stateNumber)) {
						visited.set(follow.stateNumber);
						stack.push(follow);
					}
				}
			}
		}
		return summary;
	}

	private static String ruleNames(List<Rule> rules) {
		StringBuilder sb = new StringBuilder();
		sb.append('[');
		for (int i = 0, n = rules.size(); i < n; i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(rules.get(i).name);
		}
		sb.append(']');
		return sb.toString();
	}

	private static final class ActionSummary {
		/**
		 * Creates an empty action summary.
		 */
		ActionSummary() {
		}

		/**
		 * Whether has more is enabled.
		 */
		boolean hasMore;
		/**
		 * Whether has custom is enabled.
		 */
		boolean hasCustom;
		/**
		 * Whether has skip is enabled.
		 */
		boolean hasSkip;
		/**
		 * Whether has channel is enabled.
		 */
		boolean hasChannel;
	}
}
