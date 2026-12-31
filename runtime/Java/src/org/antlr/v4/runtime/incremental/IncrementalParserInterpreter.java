/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.FailedPredicateException;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;

import java.util.Objects;

/**
 * Zero-codegen incremental {@code ALL(*)} parser interpreter producing
 * immutable relative-width {@link GreenCst} trees with lossless packed trivia
 * and {@code P-1}–{@code P-7} subtree reuse ({@code NG11}).
 *
 * <p>Ideal for dynamic {@code .g4} LSP servers and editor integrations, as well
 * as a reference oracle for compiled {@code -green-cst} parsers.</p>
 *
 * @since 4.13.2.25
 */
public final class IncrementalParserInterpreter {
	@NotNull private final ATN atn;
	@NotNull private final String[] ruleNames;
	@NotNull private final IncrementalLexerSession lexerSession;
	@NotNull private final IncrementalParseSession parseSession;
	@NotNull private final DriverParser driver;
	@NotNull private final IncrementalParserATNSimulator simulator;

	/**
	 * Creates an incremental parser interpreter combining {@code lexer} and
	 * parser {@code atn}.
	 *
	 * @param grammarFileName grammar filename for diagnostics
	 * @param vocabulary token vocabulary
	 * @param ruleNames parser rule names
	 * @param atn parser ATN
	 * @param lexer backing grammar lexer
	 */
	public IncrementalParserInterpreter(@NotNull String grammarFileName,
										@NotNull Vocabulary vocabulary,
										@NotNull String[] ruleNames,
										@NotNull ATN atn,
										@NotNull Lexer lexer)
	{
		Objects.requireNonNull(grammarFileName, "grammarFileName");
		Objects.requireNonNull(vocabulary, "vocabulary");
		Objects.requireNonNull(ruleNames, "ruleNames");
		this.atn = Objects.requireNonNull(atn, "atn");
		Objects.requireNonNull(lexer, "lexer");
		this.ruleNames = ruleNames.clone();
		this.lexerSession = new IncrementalLexerSession(lexer);
		this.driver = new DriverParser(grammarFileName, vocabulary, this.ruleNames, atn);
		this.simulator = new IncrementalParserATNSimulator(this.driver, atn);
		this.driver.setInterpreter(this.simulator);
		this.driver.removeErrorListeners();
		this.parseSession = new IncrementalParseSession(atn, this.driver);
	}

	/**
	 * Returns the underlying {@link IncrementalLexerSession}.
	 *
	 * @return underlying incremental lexer session
	 */
	@NotNull
	public IncrementalLexerSession getLexerSession() {
		return lexerSession;
	}

	/**
	 * Returns the underlying {@link IncrementalParseSession}.
	 *
	 * @return underlying incremental parse session
	 */
	@NotNull
	public IncrementalParseSession getParseSession() {
		return parseSession;
	}

	/**
	 * Performs an initial full lex and parse of {@code input} from {@code startRuleIndex}.
	 *
	 * @param input document char stream
	 * @param startRuleIndex entry parser rule index
	 * @return immutable {@link GreenCst}
	 */
	@NotNull
	public GreenCst parseInitial(@NotNull CharStream input, int startRuleIndex) {
		IncrementalLexerSession.LexResult lex = lexerSession.lexInitial(input);
		GreenCst cst = executeParse(input, lex, startRuleIndex, false, false);
		parseSession.commitParse(cst);
		return cst;
	}

	/**
	 * Incrementally re-lexes and re-parses {@code newInput} after {@code editMap}.
	 *
	 * @param newInput updated document char stream
	 * @param editMap validated code-point edit batch
	 * @param startRuleIndex entry parser rule index
	 * @return immutable {@link GreenCst} bit-identical to a fresh full parse of {@code newInput}
	 */
	@NotNull
	public GreenCst applyEdits(@NotNull CharStream newInput, @NotNull EditMap editMap, int startRuleIndex) {
		IncrementalLexerSession.LexResult lex = lexerSession.applyEdits(newInput, editMap);
		boolean eofTouched = editMap.getEditCount() > 0
			&& editMap.getEdit(editMap.getEditCount() - 1).getOldEnd() >= editMap.getOldDocLength();
		GreenCst cst = executeParse(newInput, lex, startRuleIndex, true, eofTouched);
		parseSession.commitParse(cst);
		return cst;
	}

	/**
	 * Stateless fresh full parse producing a {@link GreenCst} without modifying
	 * session reuse state (useful as a bit-identity verification oracle).
	 *
	 * @param input document char stream
	 * @param startRuleIndex entry parser rule index
	 * @return freshly built {@link GreenCst}
	 */
	@NotNull
	public GreenCst parseFresh(@NotNull CharStream input, int startRuleIndex) {
		IncrementalLexerSession.LexResult lex = lexerSession.lexStateless(input);
		return executeParse(input, lex, startRuleIndex, false, false);
	}

	@NotNull
	private GreenCst executeParse(@NotNull CharStream input,
								  @NotNull IncrementalLexerSession.LexResult lex,
								  int startRuleIndex,
								  boolean incremental,
								  boolean eofTouched)
	{
		IncrementalTokenStream stream = lex.tokenStream;
		stream.resetReadWatermark();
		driver.setTokenStream(stream);
		driver.setBuildParseTree(false);

		GreenCstBuilder builder = new GreenCstBuilder();
		boolean finished = false;
		if (incremental) {
			parseSession.beginIncrementalParse(driver, stream, lex, eofTouched);
			builder.setReuseHook(parseSession);
		}
		int[] nextUnattachedRaw = new int[] { 0 };
		long[] triviaScratch = new long[16];
		try {
			parseRule(builder, stream, input, startRuleIndex, -1, 0, nextUnattachedRaw, triviaScratch, null);
			GreenCst cst = builder.finish(input, ruleNames);
			finished = true;
			return cst;
		}
		finally {
			if (!finished) {
				builder.abort();
				if (incremental) {
					parseSession.abortParse();
				}
			}
		}
	}

	private void parseRule(GreenCstBuilder builder,
						   IncrementalTokenStream stream,
						   CharStream input,
						   int ruleIndex,
						   int invState,
						   int entryPrecedence,
						   int[] nextUnattachedRaw,
						   long[] triviaScratch,
						   @Nullable ParserRuleContext parentCtx)
	{
		// Attempt O(1) incremental subtree reuse before allocating rule frame (P-1..P-7).
		if (builder.tryReuseRule(ruleIndex, invState, entryPrecedence)) {
			// Sync nextUnattachedRaw to the exact raw token after the reused subtree's full span
			// (never stream.index(), which skips leading trivia of the next syntax token!).
			int nextRaw = builder.getLastReusedStopTokIdx() + 1;
			if (nextRaw > nextUnattachedRaw[0]) {
				nextUnattachedRaw[0] = nextRaw;
			}
			return;
		}

		RuleStartState startState = atn.ruleToStartState[ruleIndex];
		RuleStopState stopState = atn.ruleToStopState[ruleIndex];
		ParserRuleContext ctx = new InterpreterRuleCtx(parentCtx, invState, ruleIndex);
		ParserRuleContext prevCtx = driver.getContext();
		driver.setContext(ctx);
		driver.setState(startState.stateNumber);

		if (startState.isPrecedenceRule) {
			driver.pushPrecedence(entryPrecedence);
			builder.enterRecursionRule(ruleIndex, 0, entryPrecedence, stream.index());
		}
		else {
			builder.enterRule(ruleIndex, 0, stream.index());
		}

		ATNState p = startState;
		try {
			while (p != stopState) {
				driver.setState(p.stateNumber);
				if (p instanceof DecisionState) {
					DecisionState ds = (DecisionState) p;
					int alt;
					if (ds.getNumberOfTransitions() == 1) {
						alt = 1;
					}
					else {
						alt = simulator.adaptivePredict(stream, ds.decision, ctx);
						if (simulator.wasLastPredictionFullContext()) {
							builder.recordFullContextDepth(simulator.getLastPoppedFrames());
						}
					}
					if (p == startState.transition(0).target && !startState.isPrecedenceRule) {
						builder.setAltNumber(alt);
					}
					Transition tr = ds.transition(alt - 1);
					if (p instanceof StarLoopEntryState && ((StarLoopEntryState) p).precedenceRuleDecision && alt == 1) {
						builder.pushNewRecursionContext(ruleIndex, 0);
					}
					p = tr.target;
					continue;
				}

				if (p.getNumberOfTransitions() == 0) {
					break;
				}
				Transition t = p.transition(0);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					parseRule(builder, stream, input, rt.target.ruleIndex, p.stateNumber, rt.precedence,
						nextUnattachedRaw, triviaScratch, ctx);
					p = rt.followState;
				}
				else if (t instanceof PrecedencePredicateTransition) {
					PrecedencePredicateTransition ppt = (PrecedencePredicateTransition) t;
					if (!driver.precpred(ctx, ppt.precedence)) {
						throw new FailedPredicateException(driver, "precpred(_ctx, " + ppt.precedence + ")");
					}
					p = t.target;
				}
				else if (t instanceof PredicateTransition) {
					PredicateTransition pt = (PredicateTransition) t;
					builder.markPredicate();
					if (!driver.sempred(ctx, pt.ruleIndex, pt.predIndex)) {
						throw new FailedPredicateException(driver);
					}
					p = t.target;
				}
				else if (t instanceof ActionTransition || t.isEpsilon()) {
					p = t.target;
				}
				else {
					matchTerminalTransition(builder, stream, input, t, nextUnattachedRaw, triviaScratch);
					p = t.target;
				}
			}
		}
		catch (RecognitionException re) {
			builder.markError();
			driver.getErrorHandler().reportError(driver, re);
			int beforeIdx = stream.index();
			driver.getErrorHandler().recover(driver, re);
			int afterIdx = stream.index();
			drainErrorTokens(builder, stream, input, beforeIdx, afterIdx, nextUnattachedRaw, triviaScratch);
		}
		finally {
			builder.exitRule(stream.getMaxReadTokIdx());
			if (startState.isPrecedenceRule) {
				driver.popPrecedence();
			}
			driver.setContext(prevCtx);
			if (invState >= 0) {
				driver.setState(invState);
			}
		}
	}

	private void matchTerminalTransition(GreenCstBuilder builder,
										 IncrementalTokenStream stream,
										 CharStream input,
										 Transition t,
										 int[] nextUnattachedRaw,
										 long[] triviaScratch)
	{
		int la = stream.LA(1);
		boolean matched = t instanceof AtomTransition
			? ((AtomTransition) t).label == la
			: t.matches(la, Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType);
		if (matched) {
			int tokIdx = stream.index();
			appendTokenWithTrivia(builder, stream, input, tokIdx, false, nextUnattachedRaw, triviaScratch);
			stream.consume();
			if (driver.getErrorHandler().inErrorRecoveryMode(driver)) {
				driver.getErrorHandler().reportMatch(driver);
			}
			return;
		}
		builder.markError();
		int beforeIdx = stream.index();
		Token recovered = driver.getErrorHandler().recoverInline(driver);
		int recIdx = recovered.getTokenIndex();
		if (recIdx < 0) {
			drainErrorTokens(builder, stream, input, beforeIdx, stream.index(), nextUnattachedRaw, triviaScratch);
			// Mirrors Parser._matchRecover() vs _recoverInline(): record synthetic missing tokens on
			// atom/wildcard misses, while omitting them on set/not-set/range misses.
			if (t instanceof AtomTransition || t instanceof WildcardTransition) {
				builder.appendSynthetic(recovered);
			}
		}
		else {
			drainErrorTokens(builder, stream, input, beforeIdx, recIdx, nextUnattachedRaw, triviaScratch);
			appendTokenWithTrivia(builder, stream, input, recIdx, false, nextUnattachedRaw, triviaScratch);
		}
	}

	private void drainErrorTokens(GreenCstBuilder builder,
								  IncrementalTokenStream stream,
								  CharStream input,
								  int fromIdx,
								  int toExclIdx,
								  int[] nextUnattachedRaw,
								  long[] triviaScratch)
	{
		int syn = stream.getSyntaxChannel();
		for (int k = fromIdx; k < toExclIdx; k++) {
			if (stream.rawTokenChannel(k) == syn) {
				appendTokenWithTrivia(builder, stream, input, k, true, nextUnattachedRaw, triviaScratch);
			}
		}
	}

	private void appendTokenWithTrivia(GreenCstBuilder builder,
									   IncrementalTokenStream stream,
									   CharStream input,
									   int syntaxTokIdx,
									   boolean isError,
									   int[] nextUnattachedRaw,
									   long[] scratch)
	{
		int next = GreenTriviaPacker.appendIncrementalToken(
			builder, stream, input, syntaxTokIdx, isError, nextUnattachedRaw[0], scratch);
		nextUnattachedRaw[0] = next;
		parseSession.setNextUnattachedRawToken(next);
	}

	private static final class InterpreterRuleCtx extends ParserRuleContext {
		private final int ruleIdx;

		InterpreterRuleCtx(ParserRuleContext parent, int invState, int ruleIdx) {
			super(parent, invState);
			this.ruleIdx = ruleIdx;
		}

		@Override
		public int getRuleIndex() {
			return ruleIdx;
		}
	}

	private static final class DriverParser extends Parser {
		private final String grammarFileName;
		private final Vocabulary vocabulary;
		private final String[] ruleNames;
		private final ATN atn;

		DriverParser(String grammarFileName, Vocabulary vocabulary, String[] ruleNames, ATN atn) {
			super(null);
			this.grammarFileName = grammarFileName;
			this.vocabulary = vocabulary;
			this.ruleNames = ruleNames;
			this.atn = atn;
		}

		void pushPrecedence(int p) {
			_precedenceStack.push(p);
		}

		void popPrecedence() {
			_precedenceStack.pop();
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public Vocabulary getVocabulary() { return vocabulary; }
		@Override public String getGrammarFileName() { return grammarFileName; }
		@Override public ATN getATN() { return atn; }
	}
}
