/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.ANTLRErrorListener;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.msll.MSLLParserInterpreter;
import org.antlr.v4.runtime.msll.MSLLResult;
import org.antlr.v4.runtime.tree.Trees;
import org.antlr.v4.semantics.GrammarPredicateAllowList;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Constructive runtime verifier for static ATN conflict witnesses ({@code NG6}
 * Part A), enforcing a strict {@code 0.00%} false-positive guarantee on
 * {@link Verdict#VERIFIED_AMBIGUITY} ({@code PL106}) and
 * {@link Verdict#VERIFIED_SLL_TO_LL_CONFLICT} ({@code PL107}).
 *
 * <p>Replays candidate witnesses on an isolated deserialized copy of
 * {@code g.atn} under deterministic parse-step budgets, evaluates allow-listed
 * predicates directly against the witness token stream, downgrades any witness
 * traversing an un-allow-listed or unevaluable predicate to
 * {@link Verdict#UNVERIFIED_PREDICATED_CONFLICT}, validates lexer realizability
 * on combined grammars, and confirms {@code >= 2} distinct error-free parse
 * trees (capped at {@code maxTrees = 2}) via {@link MSLLParserInterpreter}.</p>
 *
 * @since 4.13.2.25
 */
public final class ConflictWitnessVerifier {

	private static final int MAX_PARSE_DECISIONS = 20_000;
	private static final int MAX_MSLL_STACKS = 64;
	private static final int MAX_TREES = 2;

	private ConflictWitnessVerifier() {
	}

	/**
	 * Classification verdict assigned to a candidate static conflict witness.
	 *
	 * @since 4.13.2.25
	 */
	public enum Verdict {
		/**
		 * Verified genuine ambiguity ({@code PL106}): passed predicate &amp; lexer
		 * gates with {@code >= 2} distinct error-free trees.
		 */
		VERIFIED_AMBIGUITY,
		/**
		 * Verified SLL-to-LL context-sensitivity failover ({@code PL107}) under
		 * production {@link PredictionMode#LL}.
		 */
		VERIFIED_SLL_TO_LL_CONFLICT,
		/**
		 * Downgraded because an un-allow-listed or statically unevaluable
		 * semantic predicate was traversed during verification.
		 */
		UNVERIFIED_PREDICATED_CONFLICT,
		/**
		 * Candidate could not be constructively confirmed (lexer unrealizable,
		 * budget exceeded, or syntax error).
		 */
		UNVERIFIED_SLL_CONFLICT
	}

	/**
	 * Immutable verification report for one candidate conflict witness.
	 *
	 * @since 4.13.2.25
	 */
	public static final class VerificationResult {
		/** The candidate conflict witness verified to produce this report. */
		public final AtnConflictWitnessFinder.CandidateWitness candidate;
		/** The final classification verdict for {@link #candidate}. */
		public final Verdict verdict;
		/** {@code true} when verified at the token level without an implicit lexer. */
		public final boolean tokenLevelOnly;
		/** Human-readable token sequence display of the witness sentence. */
		public final String witnessDisplay;
		/** Unmodifiable list of distinct confirmed parse trees (up to 2). */
		public final List<String> derivationTrees;

		VerificationResult(AtnConflictWitnessFinder.CandidateWitness candidate,
						   Verdict verdict,
						   boolean tokenLevelOnly,
						   String witnessDisplay,
						   List<String> derivationTrees)
		{
			this.candidate = candidate;
			this.verdict = verdict;
			this.tokenLevelOnly = tokenLevelOnly;
			this.witnessDisplay = witnessDisplay;
			this.derivationTrees = (derivationTrees == null || derivationTrees.isEmpty())
				? Collections.<String>emptyList()
				: Collections.unmodifiableList(new ArrayList<String>(derivationTrees));
		}
	}

	/**
	 * Verifies all {@code candidates} against an isolated deserialized copy of
	 * {@code g.atn}.
	 *
	 * @param g owning parser or combined grammar
	 * @param candidates candidates produced by {@link AtnConflictWitnessFinder}
	 * @return ordered verification results
	 * @since 4.13.2.25
	 */
	public static List<VerificationResult> verifyAll(Grammar g, List<AtnConflictWitnessFinder.CandidateWitness> candidates) {
		if (g == null || g.atn == null || candidates == null || candidates.isEmpty()) {
			return Collections.emptyList();
		}
		ATN isolatedAtn = new ATNDeserializer().deserialize(
			ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames())));
		GrammarPredicateAllowList allowList = GrammarPredicateAllowList.forGrammar(g);
		Map<Integer, String> predTextMap = buildPredTextMap(g);
		boolean hasRealLexer = g.implicitLexer != null && g.implicitLexer.atn != null;
		List<VerificationResult> results = new ArrayList<VerificationResult>(candidates.size());
		for (int i = 0, n = candidates.size(); i < n; i++) {
			results.add(verifyOne(g, isolatedAtn, allowList, predTextMap, hasRealLexer, candidates.get(i)));
		}
		return results;
	}

	private static VerificationResult verifyOne(Grammar g,
												ATN isolatedAtn,
												GrammarPredicateAllowList allowList,
												Map<Integer, String> predTextMap,
												boolean hasRealLexer,
												AtnConflictWitnessFinder.CandidateWitness cw)
	{
		String display = WitnessSentenceBuilder.formatTokenDisplay(g, cw.fullWitness);
		if (cw.fullWitness == null || cw.fullWitness.length == 0
				|| cw.fullWitness.length > WitnessSentenceBuilder.MAX_WITNESS_TOKENS) {
			return new VerificationResult(cw, Verdict.UNVERIFIED_SLL_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
		}

		// Lexer realizability gate for combined grammars
		if (hasRealLexer && !isLexerRealizable(g, cw.fullWitness)) {
			return new VerificationResult(cw, Verdict.UNVERIFIED_SLL_CONFLICT, false, display, Collections.<String>emptyList());
		}

		// Guard empty EOF-only streams against GrammarParserInterpreter stopIndex = -1 underflow
		CommonTokenStream cts = WitnessSentenceBuilder.toTokenStream(g, cw.fullWitness);
		if (cts.size() <= 1) {
			return new VerificationResult(cw, Verdict.UNVERIFIED_SLL_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
		}

		// Pass 1: Run under PredictionMode.LL_EXACT_AMBIG_DETECTION with BailErrorStrategy & hard predicate gate
		ReplayOutcome exactOutcome = replay(g, isolatedAtn, cts, cw.startRuleIndex,
			cw.decision.decision, PredictionMode.LL_EXACT_AMBIG_DETECTION, allowList, predTextMap);
		if (exactOutcome.sawUnallowListedPredicate) {
			return new VerificationResult(cw, Verdict.UNVERIFIED_PREDICATED_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
		}
		if (exactOutcome.cleanEof && exactOutcome.reportedAmbiguityAtDecision) {
			// Confirm >= 2 distinct error-free parse trees via MSLLParserInterpreter (capped at maxTrees = 2)
			boolean[] msllUnallowed = new boolean[1];
			List<String> twoTrees = confirmDualParseTrees(
				g, isolatedAtn, cw.fullWitness, cw.startRuleIndex, allowList, predTextMap, msllUnallowed);
			if (msllUnallowed[0]) {
				return new VerificationResult(cw, Verdict.UNVERIFIED_PREDICATED_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
			}
			if (twoTrees != null && twoTrees.size() >= 2) {
				return new VerificationResult(cw, Verdict.VERIFIED_AMBIGUITY, !hasRealLexer, display, twoTrees);
			}
		}

		// Pass 2: Check VERIFIED_SLL_TO_LL_CONFLICT under production PredictionMode.LL
		cts.seek(0);
		ReplayOutcome llOutcome = replay(g, isolatedAtn, cts, cw.startRuleIndex,
			cw.decision.decision, PredictionMode.LL, allowList, predTextMap);
		if (llOutcome.sawUnallowListedPredicate) {
			return new VerificationResult(cw, Verdict.UNVERIFIED_PREDICATED_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
		}
		if (llOutcome.cleanEof && llOutcome.reportedFullContextAtDecision && !llOutcome.reportedAmbiguityAtDecision) {
			return new VerificationResult(cw, Verdict.VERIFIED_SLL_TO_LL_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
		}
		return new VerificationResult(cw, Verdict.UNVERIFIED_SLL_CONFLICT, !hasRealLexer, display, Collections.<String>emptyList());
	}

	private static boolean isLexerRealizable(Grammar g, int[] expectedTypes) {
		try {
			String text = WitnessSentenceBuilder.toConcreteSourceText(g, expectedTypes);
			LexerInterpreter lex = g.implicitLexer.createLexerInterpreter(CharStreams.fromString(text));
			lex.removeErrorListeners();
			final boolean[] lexError = new boolean[1];
			lex.addErrorListener(new ANTLRErrorListener<Integer>() {
				@Override
				public <T extends Integer> void syntaxError(org.antlr.v4.runtime.Recognizer<T, ?> r, T o, int l, int c,
															String m, org.antlr.v4.runtime.RecognitionException e) {
					lexError[0] = true;
				}
			});
			CommonTokenStream ts = new CommonTokenStream(lex);
			ts.fill();
			if (lexError[0]) {
				return false;
			}
			List<Integer> actual = new ArrayList<Integer>(expectedTypes.length);
			for (int i = 0, n = ts.size(); i < n; i++) {
				Token tok = ts.get(i);
				if (tok.getType() == Token.EOF) {
					break;
				}
				if (tok.getChannel() == Token.DEFAULT_CHANNEL) {
					actual.add(Integer.valueOf(tok.getType()));
				}
			}
			int expectedCount = 0;
			for (int t : expectedTypes) {
				if (t > 0) {
					expectedCount++;
				}
			}
			if (actual.size() != expectedCount) {
				return false;
			}
			int idx = 0;
			for (int t : expectedTypes) {
				if (t <= 0) {
					continue;
				}
				if (actual.get(idx++).intValue() != t) {
					return false;
				}
			}
			return true;
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	private static final class ReplayOutcome {
		boolean cleanEof;
		boolean reportedAmbiguityAtDecision;
		boolean reportedFullContextAtDecision;
		boolean sawUnallowListedPredicate;
	}

	private static ReplayOutcome replay(Grammar g,
										ATN isolatedAtn,
										CommonTokenStream cts,
										int startRuleIndex,
										final int targetDecision,
										PredictionMode mode,
										final GrammarPredicateAllowList allowList,
										final Map<Integer, String> predTextMap)
	{
		final ReplayOutcome out = new ReplayOutcome();
		cts.seek(0);
		final int[] budget = new int[] { MAX_PARSE_DECISIONS };
		ParserInterpreter parser = new ParserInterpreter(
			g.fileName, g.getVocabulary(), Arrays.asList(g.getRuleNames()), isolatedAtn, cts)
		{
			@Override
			public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				String predText = predTextMap.get(Integer.valueOf(predIndex));
				Boolean val = allowList.evaluate(predText, getInputStream());
				if (val == null) {
					out.sawUnallowListedPredicate = true;
					return false;
				}
				return val.booleanValue();
			}

			@Override
			protected int visitDecisionState(org.antlr.v4.runtime.atn.DecisionState p) {
				if (--budget[0] <= 0) {
					throw new ParseCancellationException("Witness replay budget exceeded");
				}
				return super.visitDecisionState(p);
			}
		};
		parser.setErrorHandler(new BailErrorStrategy());
		parser.removeErrorListeners();
		parser.getInterpreter().setPredictionMode(mode);
		parser.getInterpreter().reportAmbiguities = true;
		BaseErrorListener listener = new BaseErrorListener() {
			@Override
			public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
										boolean exact, BitSet ambigAlts, ATNConfigSet configs) {
				if (dfa != null && dfa.decision == targetDecision) {
					out.reportedAmbiguityAtDecision = true;
				}
			}

			@Override
			public void reportAttemptingFullContext(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
													BitSet conflictingAlts,
													org.antlr.v4.runtime.atn.SimulatorState conflictState) {
				if (dfa != null && dfa.decision == targetDecision) {
					out.reportedFullContextAtDecision = true;
				}
			}
		};
		parser.addErrorListener(listener);
		try {
			parser.parse(startRuleIndex);
			out.cleanEof = (cts.LA(1) == Token.EOF) && parser.getNumberOfSyntaxErrors() == 0;
		}
		catch (RuntimeException ex) {
			out.cleanEof = false;
		}
		return out;
	}

	private static List<String> confirmDualParseTrees(Grammar g,
													  ATN isolatedAtn,
													  int[] witnessTokens,
													  int startRuleIndex,
													  final GrammarPredicateAllowList allowList,
													  final Map<Integer, String> predTextMap,
													  final boolean[] unallowedPred)
	{
		try {
			CommonTokenStream cts = WitnessSentenceBuilder.toTokenStream(g, witnessTokens);
			final CommonTokenStream evalStream = WitnessSentenceBuilder.toTokenStream(g, witnessTokens);
			MSLLParserInterpreter msll = new MSLLParserInterpreter(
				g.fileName, g.getVocabulary(), Arrays.asList(g.getRuleNames()), isolatedAtn, cts);
			msll.setMaxActiveStacks(MAX_MSLL_STACKS);
			MSLLResult<Void> res = msll.parse(startRuleIndex, new MSLLParserInterpreter.PredicateEvaluator() {
				@Override
				public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
					if (isCtxDependent) {
						unallowedPred[0] = true;
						return false;
					}
					String predText = predTextMap.get(Integer.valueOf(predIndex));
					int tokIdx = (lookahead != null && lookahead.getTokenIndex() >= 0)
						? lookahead.getTokenIndex()
						: Math.max(0, evalStream.size() - 1);
					if (tokIdx >= evalStream.size()) {
						tokIdx = Math.max(0, evalStream.size() - 1);
					}
					evalStream.seek(tokIdx);
					Boolean val = allowList.evaluate(predText, evalStream);
					if (val == null) {
						unallowedPred[0] = true;
						return false;
					}
					return val.booleanValue();
				}
			});
			if (unallowedPred[0] || res == null || !res.isSuccess()) {
				return null;
			}
			List<ParserRuleContext> trees = res.getTrees();
			if (trees == null || trees.size() < 2) {
				return null;
			}
			List<String> ruleNames = Arrays.asList(g.getRuleNames());
			List<String> distinct = new ArrayList<String>(MAX_TREES);
			for (int i = 0, n = trees.size(); i < n && distinct.size() < MAX_TREES; i++) {
				String rendered = Trees.toStringTree(trees.get(i), ruleNames);
				if (!distinct.contains(rendered)) {
					distinct.add(rendered);
				}
			}
			return distinct.size() >= 2 ? distinct : null;
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	private static Map<Integer, String> buildPredTextMap(Grammar g) {
		Map<Integer, String> map = new HashMap<Integer, String>();
		if (g.sempreds == null || g.sempreds.isEmpty()) {
			return map;
		}
		for (Map.Entry<PredAST, Integer> e : g.sempreds.entrySet()) {
			PredAST ast = e.getKey();
			Integer idx = e.getValue();
			if (ast != null && idx != null) {
				map.put(idx, ast.getText());
			}
		}
		return map;
	}
}
