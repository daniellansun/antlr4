/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.analysis.MinDerivationTable;
import org.antlr.v4.analysis.WitnessSentenceBuilder;
import org.antlr.v4.runtime.ErrorMessageContext;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Enumerates reachable parser error sites for declarative {@code .messages}
 * catalogs ({@code NG8}), synthesizes shortest concrete witness sentences via
 * {@link MinDerivationTable}, and self-checks every witness against an isolated
 * {@link GrammarParserInterpreter} configured with {@link ResilientErrorStrategy}.
 *
 * @since 4.13.2.25
 */
public final class ErrorSiteEnumerator {

	private ErrorSiteEnumerator() {
	}

	/**
	 * Immutable descriptor of a single reachable parser error site.
	 *
	 * @since 4.13.2.25
	 */
	public static final class ErrorSite {
		/** 0-based grammar rule index containing this error site. */
		public final int ruleIndex;
		/** Parser rule name containing this error site. */
		public final String ruleName;
		/** Outer alternative label containing this site, or {@code null}. */
		public final String altLabel;
		/** 1-based outer alternative number, or {@code 0} if unassociated. */
		public final int altNumber;
		/** ATN state number of this error site. */
		public final int stateNumber;
		/** Start rule index used to reach this site during witness synthesis. */
		public final int startRuleIndex;
		/** Canonical site kind ({@code match}, {@code missing_sep}, {@code no_viable_alt}). */
		public final String siteKind;
		/** Expected token type for {@code match}/{@code missing_sep} sites, or {@link Token#INVALID_TYPE}. */
		public final int expectedTokenType;
		/** Display label of the expected token, or empty string. */
		public final String expectedDisplay;
		/** 1-based occurrence disambiguator within {@code (rule, altLabel, siteKind, expectedDisplay)}. */
		public final int occurrence;
		private final int[] witnessTokens;
		/** Human-readable token sequence for the synthesized witness. */
		public final String witnessDisplay;
		/** Chosen offending token type appended to the reaching prefix. */
		public final int offendingTokenType;
		/** Display label of {@link #offendingTokenType}. */
		public final String offendingDisplay;
		/** {@code true} when witness replay confirmed the exact {@link #stateNumber}. */
		public final boolean verified;
		/** {@code true} when a semantic predicate is reachable from {@link #startRuleIndex}. */
		public final boolean predicated;

		ErrorSite(int ruleIndex,
				  String ruleName,
				  String altLabel,
				  int altNumber,
				  int stateNumber,
				  int startRuleIndex,
				  String siteKind,
				  int expectedTokenType,
				  String expectedDisplay,
				  int occurrence,
				  int[] witnessTokens,
				  String witnessDisplay,
				  int offendingTokenType,
				  String offendingDisplay,
				  boolean verified,
				  boolean predicated)
		{
			this.ruleIndex = ruleIndex;
			this.ruleName = ruleName;
			this.altLabel = altLabel;
			this.altNumber = altNumber;
			this.stateNumber = stateNumber;
			this.startRuleIndex = startRuleIndex;
			this.siteKind = siteKind;
			this.expectedTokenType = expectedTokenType;
			this.expectedDisplay = expectedDisplay;
			this.occurrence = occurrence;
			this.witnessTokens = witnessTokens != null ? witnessTokens.clone() : new int[0];
			this.witnessDisplay = witnessDisplay;
			this.offendingTokenType = offendingTokenType;
			this.offendingDisplay = offendingDisplay;
			this.verified = verified;
			this.predicated = predicated;
		}

		/**
		 * Returns a defensive copy of the synthesized witness token types.
		 *
		 * @return cloned array of witness token types
		 */
		public int[] getWitnessTokens() {
			return witnessTokens.clone();
		}

		/**
		 * Renders the canonical symbolic {@code .messages} header line for this site.
		 *
		 * @return canonical symbolic key line
		 */
		public String toSymbolicHeader() {
			StringBuilder sb = new StringBuilder(64);
			sb.append(ruleName);
			if (altLabel != null && !"no_viable_alt".equals(siteKind)) {
				sb.append('#').append(altLabel);
			}
			sb.append(" @ ").append(siteKind);
			if (("match".equals(siteKind) || "missing_sep".equals(siteKind))
					&& expectedDisplay != null && !expectedDisplay.isEmpty()) {
				sb.append('(').append(expectedDisplay).append(')');
			}
			if (occurrence > 1) {
				sb.append('#').append(occurrence);
			}
			sb.append(" on *");
			return sb.toString();
		}
	}

	/**
	 * Enumerates reachable parser error sites for {@code g}, assigning
	 * deterministic occurrence disambiguators and verifying shortest witnesses
	 * under {@link ResilientErrorStrategy}.
	 *
	 * @param g processed parser or combined grammar with built ATN
	 * @return ordered list of reachable parser error sites
	 */
	public static List<ErrorSite> enumerate(Grammar g) {
		List<ErrorSite> sites = new ArrayList<ErrorSite>();
		if (g == null || g.isLexer() || g.atn == null) {
			return sites;
		}
		ATN atn = g.atn;
		Vocabulary vocab = g.getVocabulary();
		MinDerivationTable minTable = MinDerivationTable.build(g);
		ATN isolatedAtn = deserializeIsolated(g);
		LL1Analyzer ll1 = new LL1Analyzer(atn);
		String[][] stateAltLabels = mapStateAltLabels(g, atn);
		int[] stateAltNums = mapStateAltNumbers(g, atn);
		Map<String, Integer> occCounters = new HashMap<String, Integer>();

		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null || s.ruleIndex < 0 || s.ruleIndex >= g.rules.size()) {
				continue;
			}
			Rule rule = g.getRule(s.ruleIndex);
			if (rule == null) {
				continue;
			}
			int[] prefix = minTable.getMinPrefixTokens(s.stateNumber);
			int startRule = minTable.getPrefixStartRule(s.stateNumber);
			if (prefix == null || startRule < 0) {
				continue;
			}
			String altLabel = stateAltLabels[s.stateNumber] != null ? stateAltLabels[s.stateNumber][0] : null;
			int altNum = stateAltNums[s.stateNumber];
			collectSiteForState(
				g, atn, vocab, isolatedAtn, ll1, rule, s, prefix, startRule, altLabel, altNum, occCounters, sites);
		}
		return sites;
	}

	private static void collectSiteForState(Grammar g,
											ATN atn,
											Vocabulary vocab,
											ATN isolatedAtn,
											LL1Analyzer ll1,
											Rule rule,
											ATNState s,
											int[] prefix,
											int startRule,
											String altLabel,
											int altNum,
											Map<String, Integer> occCounters,
											List<ErrorSite> sites)
	{
		// 1. Multi-alternative non-nullable decision -> no_viable_alt site.
		if (s instanceof DecisionState
			&& !((DecisionState) s).nonGreedy
			&& s.getNumberOfTransitions() >= 2
			&& !MinDerivationTable.isSyntheticPrecedenceStar(g, (DecisionState) s)) {
			IntervalSet look = ll1.LOOK(s, PredictionContext.EMPTY_LOCAL);
			if (!look.contains(Token.EPSILON)) {
				int badTok = pickOffendingToken(atn, look);
				int[] witness = appendIfValid(prefix, badTok);
				ReplayOutcome outcome = replayWitness(g, isolatedAtn, startRule, witness, s.stateNumber);
				int occ = nextOcc(occCounters, rule.name + "|no_viable_alt");
				sites.add(new ErrorSite(
					s.ruleIndex, rule.name, null, 0, s.stateNumber, startRule,
					"no_viable_alt", Token.INVALID_TYPE, "", occ,
					witness, WitnessSentenceBuilder.formatTokenDisplay(g, witness),
					badTok, formatToken(vocab, badTok),
					outcome.hitSite, outcome.predicated));
			}
			return;
		}

		// 2. Greedy non-precedence (SEP elem)* loop-back -> missing_sep site.
		if (s instanceof StarLoopbackState) {
			int sepTok = detectLoopSeparatorToken(s);
			if (sepTok >= Token.MIN_USER_TOKEN_TYPE) {
				int elemTok = detectLoopElementFirstToken(s, atn);
				if (elemTok >= Token.MIN_USER_TOKEN_TYPE && elemTok != sepTok) {
					int[] witness = appendIfValid(prefix, elemTok);
					ReplayOutcome outcome = replayWitness(g, isolatedAtn, startRule, witness, s.stateNumber);
					String sepDisp = formatToken(vocab, sepTok);
					int occ = nextOcc(occCounters, rule.name + "|" + altLabel + "|missing_sep|" + sepDisp);
					sites.add(new ErrorSite(
						s.ruleIndex, rule.name, altLabel, altNum, s.stateNumber, startRule,
						"missing_sep", sepTok, sepDisp, occ,
						witness, WitnessSentenceBuilder.formatTokenDisplay(g, witness),
						elemTok, formatToken(vocab, elemTok),
						outcome.hitSite, outcome.predicated));
				}
			}
			return;
		}

		// 3. Single non-epsilon match state -> match site.
		if (s.getNumberOfTransitions() == 1 && !s.transition(0).isEpsilon()) {
			Transition tr = s.transition(0);
			int expTok = Token.INVALID_TYPE;
			String expDisp = "";
			if (tr instanceof AtomTransition) {
				expTok = ((AtomTransition) tr).label;
				expDisp = formatToken(vocab, expTok);
			}
			else if (tr instanceof SetTransition) {
				IntervalSet lbl = tr.label();
				if (lbl != null && !lbl.isNil()) {
					expTok = lbl.getMinElement();
					expDisp = formatToken(vocab, expTok);
				}
			}
			if (expTok >= Token.MIN_USER_TOKEN_TYPE) {
				IntervalSet allowed = atn.nextTokens(s);
				int badTok = pickOffendingToken(atn, allowed);
				int[] witness = appendIfValid(prefix, badTok);
				ReplayOutcome outcome = replayWitness(g, isolatedAtn, startRule, witness, s.stateNumber);
				int occ = nextOcc(occCounters, rule.name + "|" + altLabel + "|match|" + expDisp);
				sites.add(new ErrorSite(
					s.ruleIndex, rule.name, altLabel, altNum, s.stateNumber, startRule,
					"match", expTok, expDisp, occ,
					witness, WitnessSentenceBuilder.formatTokenDisplay(g, witness),
					badTok, formatToken(vocab, badTok),
					outcome.hitSite, outcome.predicated));
			}
		}
	}

	/**
	 * Formats enumerated error sites as a valid declarative {@code .messages} file.
	 *
	 * @param g owning grammar
	 * @param sites enumerated error sites
	 * @return formatted {@code .messages} file contents
	 */
	public static String formatTemplate(Grammar g, List<ErrorSite> sites) {
		StringBuilder sb = new StringBuilder(Math.max(256, sites.size() * 128));
		sb.append("# Declarative error message catalog generated by ANTLR for grammar ")
			.append(g.name).append('\n');
		sb.append("# Format: <rule>[#<altLabel>] [in <callerRule>] @ <siteSelector>[#<occ>] on <tok | *>\n\n");
		for (ErrorSite site : sites) {
			sb.append(site.toSymbolicHeader()).append('\n');
			if (site.verified) {
				sb.append("# witness: ").append(site.witnessDisplay);
				if (site.predicated) {
					sb.append(" [predicated]");
				}
				sb.append('\n');
			}
			else {
				sb.append("# note: unverified synthetic witness: ").append(site.witnessDisplay).append('\n');
			}
			if ("missing_sep".equals(site.siteKind)) {
				sb.append("\"Missing ").append(escapeQuotes(site.expectedDisplay))
					.append(" before {found} in {rule}.\"\n\n");
			}
			else if ("no_viable_alt".equals(site.siteKind)) {
				sb.append("\"Unexpected {found} in {rule}; expected {expectedCondensed}.\"\n\n");
			}
			else {
				sb.append("\"Expected ").append(escapeQuotes(site.expectedDisplay))
					.append(" in {rule}, found {found}.\"\n\n");
			}
		}
		return sb.toString();
	}

	/**
	 * Replays a witness token stream against an isolated parser ATN copy using
	 * {@link ResilientErrorStrategy} and reports whether {@code expectedState}
	 * (or any error when {@code expectedState < 0}) was hit under a bounded
	 * replay budget.
	 *
	 * @param g grammar
	 * @param isolatedAtn isolated deserialized ATN
	 * @param startRuleIndex rule index to start parsing from
	 * @param witnessTokens concrete witness token types
	 * @param expectedState ATN state expected to fail, or {@code -1} to accept any error
	 * @return replay outcome
	 */
	public static ReplayOutcome replayWitness(Grammar g,
											  ATN isolatedAtn,
											  int startRuleIndex,
											  int[] witnessTokens,
											  int expectedState)
	{
		return replayWitness(g, isolatedAtn, startRuleIndex, witnessTokens, expectedState, null);
	}

	/**
	 * Replays a witness token stream under both per-witness and optional shared
	 * cumulative step budgets.
	 *
	 * @param g grammar
	 * @param isolatedAtn isolated deserialized ATN
	 * @param startRuleIndex rule index to start parsing from
	 * @param witnessTokens concrete witness token types
	 * @param expectedState ATN state expected to fail, or {@code -1} to accept any error
	 * @param cumulativeBudget optional single-element array tracking remaining global steps
	 * @return replay outcome
	 */
	public static ReplayOutcome replayWitness(Grammar g,
											  ATN isolatedAtn,
											  int startRuleIndex,
											  int[] witnessTokens,
											  final int expectedState,
											  final long[] cumulativeBudget)
	{
		return ErrorSiteWitnessReplay.replayWitness(
			g, isolatedAtn, startRuleIndex, witnessTokens, expectedState, cumulativeBudget);
	}

	/**
	 * Result of replaying a witness under {@link ResilientErrorStrategy}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class ReplayOutcome {
		/** {@code true} when replay triggered the expected error site (or any error when unconstrained). */
		public final boolean hitSite;
		/** {@code true} when a semantic predicate is reachable from the replay start rule. */
		public final boolean predicated;
		/** Offending ATN state number observed during replay, or {@code -1} if none. */
		public final int offendingState;
		/** Site kind observed at {@link #offendingState}, or {@code null}. */
		public final ErrorMessageContext.SiteKind siteKind;

		ReplayOutcome(boolean hitSite, boolean predicated, int offendingState, ErrorMessageContext.SiteKind siteKind) {
			this.hitSite = hitSite;
			this.predicated = predicated;
			this.offendingState = offendingState;
			this.siteKind = siteKind;
		}
	}

	/**
	 * Returns an isolated deserialized copy of {@code g.atn} suitable for
	 * side-effect-free witness replay.
	 *
	 * @param g grammar whose ATN to clone, or {@code null}
	 * @return isolated deserialized ATN, or {@code null}
	 */
	public static ATN deserializeIsolated(Grammar g) {
		return ErrorSiteWitnessReplay.deserializeIsolated(g);
	}

	/**
	 * Maps each ATN state to its outer labeled alternative name (if any).
	 *
	 * @param g grammar defining rule alternative labels
	 * @param atn ATN whose states to annotate
	 * @return array indexed by {@code stateNumber} holding single-element label arrays or {@code null}
	 */
	public static String[][] mapStateAltLabels(Grammar g, ATN atn) {
		return ErrorSiteWitnessReplay.mapStateAltLabels(g, atn);
	}

	static int[] mapStateAltNumbers(Grammar g, ATN atn) {
		return ErrorSiteWitnessReplay.mapStateAltNumbers(g, atn);
	}

	private static int detectLoopSeparatorToken(ATNState loopBack) {
		if (loopBack.getNumberOfTransitions() == 0) {
			return Token.INVALID_TYPE;
		}
		ATNState target = loopBack.transition(0).target;
		if (!(target instanceof StarLoopEntryState)) {
			return Token.INVALID_TYPE;
		}
		StarLoopEntryState entry = (StarLoopEntryState) target;
		if (entry.precedenceRuleDecision || entry.nonGreedy || entry.getNumberOfTransitions() < 2) {
			return Token.INVALID_TYPE;
		}
		ATNState bodyStart = entry.transition(0).target;
		if (!(bodyStart instanceof BlockStartState) || bodyStart.getNumberOfTransitions() != 1) {
			return Token.INVALID_TYPE;
		}
		ATNState first = bodyStart.transition(0).target;
		if (first.getNumberOfTransitions() == 1 && first.transition(0) instanceof AtomTransition) {
			return ((AtomTransition) first.transition(0)).label;
		}
		return Token.INVALID_TYPE;
	}

	private static int detectLoopElementFirstToken(ATNState loopBack, ATN atn) {
		StarLoopEntryState entry = (StarLoopEntryState) loopBack.transition(0).target;
		ATNState bodyStart = entry.transition(0).target;
		ATNState sepState = bodyStart.transition(0).target;
		ATNState elemStart = sepState.transition(0).target;
		IntervalSet look = new LL1Analyzer(atn).LOOK(elemStart, PredictionContext.EMPTY_LOCAL);
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= atn.maxTokenType; t++) {
			if (look.contains(t)) {
				return t;
			}
		}
		return Token.INVALID_TYPE;
	}

	private static int pickOffendingToken(ATN atn, IntervalSet allowed) {
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= atn.maxTokenType; t++) {
			if (!allowed.contains(t)) {
				return t;
			}
		}
		return Token.EOF;
	}

	private static int[] appendIfValid(int[] prefix, int badTok) {
		if (badTok <= 0) {
			return prefix;
		}
		int[] out = Arrays.copyOf(prefix, prefix.length + 1);
		out[prefix.length] = badTok;
		return out;
	}

	static boolean hasReachablePredicate(ATN atn, int startRuleIndex) {
		return ErrorSiteWitnessReplay.hasReachablePredicate(atn, startRuleIndex);
	}

	private static int nextOcc(Map<String, Integer> counters, String key) {
		Integer prev = counters.get(key);
		int next = prev == null ? 1 : prev.intValue() + 1;
		counters.put(key, Integer.valueOf(next));
		return next;
	}

	static String formatToken(Vocabulary vocab, int tokenType) {
		if (tokenType == Token.EOF) {
			return "EOF";
		}
		if (tokenType < Token.MIN_USER_TOKEN_TYPE || vocab == null) {
			return "*";
		}
		String lit = vocab.getLiteralName(tokenType);
		if (lit != null) {
			return lit;
		}
		String sym = vocab.getSymbolicName(tokenType);
		return sym != null ? sym : String.valueOf(tokenType);
	}

	private static String escapeQuotes(String s) {
		return s.replace("\\", "\\\\").replace("\"", "\\\"");
	}
}
