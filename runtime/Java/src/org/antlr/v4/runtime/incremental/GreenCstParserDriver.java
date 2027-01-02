/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;

import java.util.Objects;

/**
 * Compiled-parser runtime driver for opt-in {@code -green-cst} methods
 * ({@code <rule>Green()} / {@code <rule>Green(IncrementalParseSession)},
 * {@code NG10}/{@code NG11}).
 *
 * <p>Bridges compiled recursive-descent parser methods onto {@link GreenCstBuilder}
 * with {@code <= 35 B} rule-entry {@link #tryReuseRule} probes, lossless
 * {@code TRAILING_TO_NEWLINE} packed trivia via {@link GreenTriviaPacker},
 * {@code O(1)} left-recursion reparenting, and {@code P-4} full-context depth
 * tracking through {@link IncrementalParserATNSimulator}.</p>
 *
 * @since 4.13.2.25
 */
public final class GreenCstParserDriver implements FlatCstParserSupport.LeafSink {
	@NotNull final Parser parser;
	@NotNull final TokenStream tokens;
	@Nullable final IncrementalTokenStream incTokens;
	@Nullable final CommonTokenStream fastCommon;
	@Nullable final CharStream charStream;
	final int syntaxChannel;
	@NotNull final GreenCstBuilder builder;
	@Nullable final IncrementalParseSession session;
	@NotNull final FlatCstParserSupport.SessionState savedState;
	@Nullable final ParserATNSimulator savedInterp;
	@Nullable final IncrementalParserATNSimulator incSim;
	final GreenCstDriverSupport.DeferredSyncTracker deferred = new GreenCstDriverSupport.DeferredSyncTracker();

	int[] ruleStack = new int[32];
	int[] invStateStack = new int[32];
	int depth;
	int nextUnattachedRaw;
	final long[] triviaScratch = new long[16];
	final int[] metaScratch = new int[4];
	boolean finished;
	boolean ended;

	private GreenCstParserDriver(@NotNull Parser parser, @Nullable IncrementalParseSession session) {
		this.parser = parser;
		this.tokens = Objects.requireNonNull(parser.getInputStream(), "parser.getInputStream()");
		this.incTokens = this.tokens instanceof IncrementalTokenStream ? (IncrementalTokenStream) this.tokens : null;
		this.fastCommon = this.incTokens == null ? FlatCstParserSupport.asFastCommonStream(this.tokens) : null;
		this.charStream = this.incTokens != null
			? this.incTokens.getCharStream() : GreenCstDriverSupport.resolveCharStream(this.tokens);
		this.syntaxChannel = this.incTokens != null ? this.incTokens.getSyntaxChannel() : Lexer.DEFAULT_TOKEN_CHANNEL;
		this.session = session;
		this.savedState = FlatCstParserSupport.beginSession(parser);
		this.savedInterp = parser.getInterpreter();
		boolean[] installedSim = new boolean[1];
		boolean initialized = false;
		try {
			this.incSim = GreenCstDriverSupport.installSimulatorIfNeeded(parser, this.savedInterp, session, installedSim);
			int initCap = GreenCstDriverSupport.prepareTokensAndInitCap(this.tokens, this.incTokens, session);
			this.builder = new GreenCstBuilder(initCap);
			if (session != null) {
				this.builder.setReuseHook(session);
			}
			initialized = true;
		}
		finally {
			if (!initialized) {
				if (installedSim[0] && this.savedInterp != null) {
					parser.setInterpreter(this.savedInterp);
				}
				FlatCstParserSupport.endSession(parser, this.savedState);
			}
		}
	}

	/**
	 * Begins a compiled {@code -green-cst} parse session on {@code parser}.
	 *
	 * @param parser active parser
	 * @param session optional incremental parse session (prepared via
	 *        {@link IncrementalParseSession#beginIncrementalParse}), or {@code null}
	 * @return active driver (pair with {@link #end()} in {@code finally})
	 * @throws NullPointerException if {@code parser} or its input stream is {@code null}
	 * @since 4.13.2.25
	 */
	@NotNull
	public static GreenCstParserDriver begin(@NotNull Parser parser, @Nullable IncrementalParseSession session) {
		Objects.requireNonNull(parser, "parser");
		return new GreenCstParserDriver(parser, session);
	}

	/**
	 * Hot {@code <= 35 B MaxInlineSize} non-left-recursive rule-entry reuse probe.
	 *
	 * @param ruleIndex entering rule index
	 * @param invState invoking ATN state
	 * @return {@code true} when an untouched subtree was spliced
	 * @since 4.13.2.25
	 */
	public boolean tryReuseRule(int ruleIndex, int invState) {
		return session != null && tryReuseSlow(ruleIndex, invState, 0);
	}

	/**
	 * Hot {@code <= 35 B MaxInlineSize} left-recursive rule-entry reuse probe.
	 *
	 * @param ruleIndex entering rule index
	 * @param invState invoking ATN state
	 * @param precedence entry precedence
	 * @return {@code true} when an untouched subtree was spliced
	 * @since 4.13.2.25
	 */
	public boolean tryReuseRule(int ruleIndex, int invState, int precedence) {
		return session != null && tryReuseSlow(ruleIndex, invState, precedence);
	}

	private boolean tryReuseSlow(int ruleIndex, int invState, int precedence) {
		if (deferred.hasDeferredSync() || !builder.tryReuseRule(ruleIndex, invState, precedence)) {
			return false;
		}
		int nextRaw = builder.getLastReusedStopTokIdx() + 1;
		if (nextRaw > nextUnattachedRaw) {
			nextUnattachedRaw = nextRaw;
		}
		return true;
	}

	/**
	 * Enters a non-left-recursive rule with default alternative {@code 0}.
	 *
	 * @param ruleIndex entering rule index
	 * @param startState ATN start state of the rule
	 * @param invState invoking ATN state
	 */
	public void enterRule(int ruleIndex, int startState, int invState) {
		enterRule(ruleIndex, 0, startState, invState);
	}

	/**
	 * Enters a non-left-recursive rule with known outer alternative {@code altNum}.
	 *
	 * @param ruleIndex entering rule index
	 * @param altNum initial outer alternative number
	 * @param startState ATN start state of the rule
	 * @param invState invoking ATN state
	 */
	public void enterRule(int ruleIndex, int altNum, int startState, int invState) {
		GreenCstDriverSupport.enterRule(this, ruleIndex, altNum, startState, invState);
	}

	/**
	 * Enters a left-recursive precedence rule and returns its frame mark.
	 *
	 * @param ruleIndex entering rule index
	 * @param startState ATN start state of the rule
	 * @param invState invoking ATN state
	 * @param precedence entry precedence level
	 * @return stack depth mark for {@link #unrollRecursion(int)}
	 */
	public int enterRecursionRule(int ruleIndex, int startState, int invState, int precedence) {
		return GreenCstDriverSupport.enterRecursionRule(this, ruleIndex, startState, invState, precedence);
	}

	/**
	 * Reparents the current left-recursive frame in {@code O(1)}.
	 *
	 * @param ruleIndex left-recursive rule index
	 * @param altNum outer alternative number for the new parent
	 * @param startState ATN state for the recursive step
	 */
	public void pushRecursion(int ruleIndex, int altNum, int startState) {
		parser.setState(startState);
		builder.pushNewRecursionContext(ruleIndex, altNum);
	}

	/**
	 * Sets the outer alternative number on the active rule frame.
	 *
	 * @param altNum outer alternative number
	 */
	public void setAlt(int altNum) {
		builder.setAltNumber(altNum);
	}

	/**
	 * Exits a non-left-recursive rule frame and restores caller state.
	 */
	public void exitRule() {
		GreenCstDriverSupport.exitRule(this);
	}

	/**
	 * Unrolls a left-recursive rule frame back to {@code mark}.
	 *
	 * @param mark frame depth mark returned by {@link #enterRecursionRule}
	 */
	public void unrollRecursion(int mark) {
		GreenCstDriverSupport.unrollRecursion(this, mark);
	}

	/**
	 * Returns {@code LA(1)} token type.
	 *
	 * @return current lookahead token type
	 */
	public int la1() {
		if (incTokens != null) {
			return incTokens.fastLa1();
		}
		return fastCommon != null ? FlatCstParserSupport.fastLa1(fastCommon) : tokens.LA(1);
	}

	/**
	 * Returns {@code LA(k)} token type.
	 *
	 * @param k lookahead offset
	 * @return token type at offset {@code k}
	 */
	public int la(int k) {
		return k == 1 ? la1() : tokens.LA(k);
	}

	/**
	 * Consumes a previously verified non-EOF token at {@code state}.
	 *
	 * @param state ATN state of the match site
	 */
	public void consume(int state) {
		GreenCstDriverSupport.consume(this, state);
	}

	/**
	 * Matches expected token type {@code ttype} at {@code state}.
	 *
	 * @param state ATN state of the match site
	 * @param ttype expected token type
	 * @throws RecognitionException if recovery fails
	 */
	public void match(int state, int ttype) throws RecognitionException {
		GreenCstDriverSupport.match(this, state, ttype);
	}

	/**
	 * Matches {@link Token#EOF} at {@code state}.
	 *
	 * @param state ATN state of the EOF match site
	 * @throws RecognitionException if recovery fails
	 */
	public void matchEOF(int state) throws RecognitionException {
		GreenCstDriverSupport.match(this, state, Token.EOF);
	}

	/**
	 * Matches a contextual soft keyword {@code (ttype, literal)} at {@code state}.
	 *
	 * @param state ATN state of the match site
	 * @param ttype expected token type
	 * @param literal expected soft-keyword surface text
	 * @throws RecognitionException if recovery fails
	 */
	public void matchKw(int state, int ttype, @NotNull String literal) throws RecognitionException {
		GreenCstDriverSupport.matchKw(this, state, ttype, literal);
	}

	/**
	 * Matches any non-EOF token at {@code state}.
	 *
	 * @param state ATN state of the wildcard site
	 * @throws RecognitionException if recovery fails
	 */
	public void matchWildcard(int state) throws RecognitionException {
		parser.setState(state);
		if (la1() > 0) {
			GreenCstDriverSupport.consume(this, state);
			return;
		}
		// Mirrors Parser.matchWildcard() -> _matchRecover(): record synthetic missing token as error leaf.
		GreenCstDriverSupport.recoverInlineAt(this, state, true);
	}

	/**
	 * Matches either {@code t1} or {@code t2} at {@code state}.
	 *
	 * @param state ATN state of the set site
	 * @param t1 first accepted token type
	 * @param t2 second accepted token type
	 * @throws RecognitionException if recovery fails
	 */
	public void matchSet2(int state, int t1, int t2) throws RecognitionException {
		GreenCstDriverSupport.matchSet2(this, state, t1, t2);
	}

	/**
	 * Matches a compact bitset token predicate at {@code state}.
	 *
	 * @param state ATN state of the set site
	 * @param shift bitset shift offset
	 * @param mask 64-bit acceptance bitmask
	 * @throws RecognitionException if recovery fails
	 */
	public void matchSetMask(int state, int shift, long mask) throws RecognitionException {
		GreenCstDriverSupport.matchSetMask(this, state, shift, mask);
	}

	/**
	 * Matches a token set predicate at {@code state}.
	 *
	 * @param state ATN state of the set site
	 * @param matched whether {@code LA(1)} satisfied the set predicate
	 * @throws RecognitionException if recovery fails
	 */
	public void matchSet(int state, boolean matched) throws RecognitionException {
		GreenCstDriverSupport.matchSet(this, state, matched);
	}

	/**
	 * Matches a token set predicate that may accept {@link Token#EOF}.
	 *
	 * @param state ATN state of the set site
	 * @param matched whether {@code LA(1)} satisfied the set predicate
	 * @throws RecognitionException if recovery fails
	 */
	public void matchSetEOF(int state, boolean matched) throws RecognitionException {
		GreenCstDriverSupport.matchSetEOF(this, state, matched);
	}

	/**
	 * Runs error-handler {@code sync} at {@code state} with zero-allocation deferred epsilon latching.
	 *
	 * @param state ATN decision state
	 * @throws RecognitionException if recovery fails
	 */
	public void sync(int state) throws RecognitionException {
		syncLa(state);
	}

	/**
	 * Returns {@code LA(1)} after setting parser state for deferred-sync choices.
	 *
	 * @param state ATN decision state
	 * @return current lookahead token type
	 * @throws RecognitionException if synchronization fails
	 */
	public int laAt(int state) throws RecognitionException {
		if (!deferred.hasDeferredSync() && FlatCstParserSupport.canDeferSyncLa(parser)) {
			parser.setState(state);
			return la1();
		}
		return syncLa(state);
	}

	/**
	 * Attempts single-token deletion on a deferred-sync choice miss.
	 *
	 * @return {@code true} if a single unwanted token was deleted
	 * @throws RecognitionException if synchronization fails
	 */
	public boolean syncChoiceMiss() throws RecognitionException {
		deferred.flush(parser, ruleStack, invStateStack);
		builder.markError();
		return FlatCstParserSupport.syncChoiceMissAndDrain(
			parser, GreenCstDriverSupport.buildSpine(ruleStack, invStateStack, depth), this);
	}

	/**
	 * Matches an optional single token at {@code (choiceState, tokState, ttype)}.
	 *
	 * @param choiceState optional block decision state
	 * @param tokState token match state
	 * @param ttype expected optional token type
	 * @throws RecognitionException if recovery fails
	 */
	public void matchOpt(int choiceState, int tokState, int ttype) throws RecognitionException {
		if (syncLa(choiceState) == ttype) {
			GreenCstDriverSupport.consume(this, tokState);
		}
	}

	/**
	 * Matches zero or more occurrences of {@code ttype}.
	 *
	 * @param choiceState star entry state
	 * @param tokState token match state
	 * @param loopBackState star loop-back state
	 * @param ttype repeated token type
	 * @throws RecognitionException if recovery fails
	 */
	public void matchStar(int choiceState, int tokState, int loopBackState, int ttype) throws RecognitionException {
		for (int la = syncLa(choiceState); la == ttype; la = syncLa(loopBackState)) {
			GreenCstDriverSupport.consume(this, tokState);
		}
	}

	/**
	 * Predicts an optional single token via ATN simulator.
	 *
	 * @param choiceState optional block decision state
	 * @param tokState token match state
	 * @param decision ATN decision index
	 * @param enterAlt alternative index entering the optional token
	 * @param ttype expected optional token type
	 * @throws RecognitionException if recovery fails
	 */
	public void matchOptPredict(int choiceState, int tokState, int decision, int enterAlt, int ttype)
		throws RecognitionException
	{
		if (syncPredict(choiceState, decision) == enterAlt) {
			GreenCstDriverSupport.match(this, tokState, ttype);
		}
	}

	/**
	 * Predicts a star loop over a single token via ATN simulator.
	 *
	 * @param choiceState star entry state
	 * @param tokState token match state
	 * @param loopBackState star loop-back state
	 * @param decision ATN decision index
	 * @param continueAlt alternative index continuing the loop
	 * @param ttype repeated token type
	 * @throws RecognitionException if recovery fails
	 */
	public void matchStarPredict(int choiceState, int tokState, int loopBackState,
								 int decision, int continueAlt, int ttype)
		throws RecognitionException
	{
		for (int alt = syncPredict(choiceState, decision); alt == continueAlt; alt = syncPredict(loopBackState, decision)) {
			GreenCstDriverSupport.match(this, tokState, ttype);
		}
	}

	/**
	 * Syncs at {@code state} and returns {@code LA(1)} with zero-allocation deferred epsilon latching.
	 *
	 * @param state ATN decision state
	 * @return current lookahead token type
	 * @throws RecognitionException if synchronization fails
	 */
	public int syncLa(int state) throws RecognitionException {
		parser.setState(state);
		int la = la1();
		int probe = FlatCstParserSupport.fastSyncProbe(parser, state, la);
		if (probe > 0) {
			if (probe == 1) {
				deferred.clear();
			}
			return la;
		}
		if (probe == 0) {
			deferred.latchIfAbsent(state, depth);
			return la;
		}
		return GreenCstDriverSupport.syncLaSlow(this, state);
	}

	/**
	 * Returns {@code true} when direct precedence switch dispatch is eligible.
	 *
	 * @return {@code true} when direct precedence dispatch is sound
	 */
	public boolean canDirectPrecSwitch() {
		return incSim == null ? FlatCstParserSupport.canDirectPrecSwitch(parser)
			: (FlatCstParserSupport.isDirectPrecParserEligible(parser) && incSim.isIncrementalDirectPrecEligible());
	}

	/**
	 * Evaluates {@code precpred(_ctx, prec)} against the parser precedence stack.
	 *
	 * @param precedence minimum required operator precedence
	 * @return {@code true} if current precedence is {@code >= precedence}
	 */
	public boolean precpred(int precedence) {
		return parser.precpred(null, precedence);
	}

	/**
	 * Syncs at {@code state} and predicts {@code decision} via ATN simulator.
	 *
	 * @param state ATN decision state
	 * @param decision ATN decision index
	 * @return predicted 1-based alternative
	 * @throws RecognitionException if synchronization fails
	 */
	public int syncPredict(int state, int decision) throws RecognitionException {
		syncLa(state);
		return GreenCstDriverSupport.adaptivePredict(this, decision);
	}

	/**
	 * Predicts {@code decision} via the active ATN simulator and propagates
	 * {@code P-4} full-context caller depth when an incremental simulator is active.
	 *
	 * @param decision ATN decision index
	 * @return predicted 1-based alternative
	 */
	public int adaptivePredict(int decision) {
		return GreenCstDriverSupport.adaptivePredict(this, decision);
	}

	/**
	 * Throws {@link org.antlr.v4.runtime.NoViableAltException} at {@code state}.
	 *
	 * @param state ATN offending state
	 * @throws RecognitionException always thrown
	 */
	public void throwNoViableAlt(int state) throws RecognitionException {
		GreenCstDriverSupport.throwNoViableAlt(this, state);
	}

	/**
	 * Throws {@link org.antlr.v4.runtime.FailedPredicateException} at {@code state}.
	 *
	 * @param state ATN offending state
	 * @param predicate failed predicate text
	 * @throws RecognitionException always thrown
	 */
	public void throwFailedPredicate(int state, @Nullable String predicate) throws RecognitionException {
		GreenCstDriverSupport.throwFailedPredicate(this, state, predicate, null);
	}

	/**
	 * Throws {@link org.antlr.v4.runtime.FailedPredicateException} with a custom message.
	 *
	 * @param state ATN offending state
	 * @param predicate failed predicate text
	 * @param message custom diagnostic message
	 * @throws RecognitionException always thrown
	 */
	public void throwFailedPredicate(int state, @Nullable String predicate, @Nullable String message)
		throws RecognitionException
	{
		GreenCstDriverSupport.throwFailedPredicate(this, state, predicate, message);
	}

	/**
	 * Reports and recovers from {@code re}, draining skipped tokens as errors.
	 *
	 * @param re caught recognition exception
	 */
	public void recover(@NotNull RecognitionException re) {
		GreenCstDriverSupport.recover(this, re);
	}

	/**
	 * Finalizes and returns the immutable {@link GreenCst}, committing it to
	 * {@code session} when installed.
	 *
	 * @return immutable {@link GreenCst}
	 * @since 4.13.2.25
	 */
	@NotNull
	public GreenCst finish() {
		return GreenCstDriverSupport.finish(this);
	}

	/**
	 * Restores parser state and interpreter saved in {@link #begin} (idempotent),
	 * aborting any uncommitted incremental session state.
	 */
	public void end() {
		GreenCstDriverSupport.end(this);
	}

	@Override
	public void acceptToken(int tokenIndex) {
		GreenCstDriverSupport.appendLeaf(this, tokenIndex, false);
	}

	@Override
	public void acceptErrorToken(int tokenIndex) {
		builder.markError();
		GreenCstDriverSupport.appendLeaf(this, tokenIndex, true);
	}

	@Override
	public void acceptMissingToken(@NotNull Token token) {
		builder.markError();
		builder.appendSynthetic(token);
	}
}
