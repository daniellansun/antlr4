/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Objects;

/**
 * High-throughput mutable builder producing an immutable 4-column SoA
 * {@link FlatCst} ({@code 16 B/node}) while keeping {@link Parser},
 * {@link ParserRuleContext}, and {@link CommonTokenStream} untouched.
 *
 * <p>Opt-in generated flat parse entries obtain a builder via
 * {@link #begin(Parser)}, pass it to private rule methods, and finalize via
 * {@link #finish()} + {@link #end()} in a {@code try/finally} block.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCstBuilder implements FlatCstParserSupport.LeafSink {
	private static final int INITIAL_NODE_CAP = 64;
	private static final int INITIAL_STACK_CAP = 32;

	@Nullable final Parser parser;
	@Nullable final TokenStream tokens;
	@Nullable final CommonTokenStream fastCommon;
	@Nullable final String[] ruleNames;
	@Nullable private FlatCstParserSupport.SessionState sessionState;

	int[] kindAndPayload = new int[INITIAL_NODE_CAP];
	int[] parentIdx = new int[INITIAL_NODE_CAP];
	int[] firstChild = new int[INITIAL_NODE_CAP];
	int[] nextSibling = new int[INITIAL_NODE_CAP];
	int nodeCount;
	int rootIndex = FlatCst.NONE;

	int[] openNodes = new int[INITIAL_STACK_CAP];
	int[] openInvokingStates = new int[INITIAL_STACK_CAP];
	int[] openRuleIndices = new int[INITIAL_STACK_CAP];
	int[] openStartTok = new int[INITIAL_STACK_CAP];
	int[] openFirstLeafTok = new int[INITIAL_STACK_CAP];
	int[] openLastLeafTok = new int[INITIAL_STACK_CAP];
	int[] openLastChild = new int[INITIAL_STACK_CAP];
	int[] openRecPrevSib = new int[INITIAL_STACK_CAP];
	int depth;

	int lastConsumedTokIdx = FlatCst.NONE;
	@Nullable Token[] syntheticTokens;
	int syntheticCount;
	@Nullable int[] sparseRuleNodes, sparseStartTok, sparseStopTok;
	int sparseSpanCount;

	private FlatCstBuilder(@Nullable Parser parser, @Nullable TokenStream tokens,
						   @Nullable String[] ruleNames, @Nullable FlatCstParserSupport.SessionState sessionState) {
		this.parser = parser;
		this.tokens = tokens;
		this.fastCommon = FlatCstParserSupport.asFastCommonStream(tokens);
		this.ruleNames = ruleNames;
		this.sessionState = sessionState;
	}

	/**
	 * Begins a flat CST parse session bound to {@code parser}.
	 * @param parser active parser
	 * @return new builder (pair with {@link #end()} in {@code finally})
	 * @since 4.13.2.25
	 */
	@NotNull
	public static FlatCstBuilder begin(@NotNull Parser parser) {
		Objects.requireNonNull(parser, "parser");
		return new FlatCstBuilder(parser, parser.getInputStream(), parser.getRuleNames(),
			FlatCstParserSupport.beginSession(parser));
	}
	/**
	 * Creates a standalone builder unbound to a {@link Parser}.
	 * @param tokens optional token stream
	 * @param ruleNames optional grammar rule names
	 * @return new standalone builder
	 * @since 4.13.2.25
	 */
	@NotNull
	public static FlatCstBuilder create(@Nullable TokenStream tokens, @Nullable String[] ruleNames) {
		return new FlatCstBuilder(null, tokens, ruleNames != null ? ruleNames.clone() : null, null);
	}
	/**
	 * Finalizes and returns an immutable JLS §17.5 {@link FlatCst}.
	 * @return immutable flat CST
	 * @throws IllegalStateException if any rule frame remains open
	 * @since 4.13.2.25
	 */
	@NotNull public FlatCst finish() { return FlatCstBuilderOps.buildImmutable(this); }
	/**
	 * Restores parser state saved by {@link #begin(Parser)} (idempotent).
	 * @since 4.13.2.25
	 */
	public void end() {
		FlatCstParserSupport.SessionState snap = sessionState;
		if (parser != null && snap != null) {
			sessionState = null;
			FlatCstParserSupport.endSession(parser, snap);
		}
	}
	/**
	 * Enters a rule in standalone mode.
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int altNum) { return FlatCstBuilderOps.enterRule(this, ruleIndex, altNum, -1, -1, false); }
	/**
	 * Enters a rule on the bound parser with default alternative {@code 0}.
	 * @param ruleIndex grammar rule index
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int startState, int parentState) { return FlatCstBuilderOps.enterRule(this, ruleIndex, 0, startState, parentState, false); }
	/**
	 * Enters a rule on the bound parser with a known outer alternative.
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int altNum, int startState, int parentState) { return FlatCstBuilderOps.enterRule(this, ruleIndex, altNum, startState, parentState, false); }
	/**
	 * Sets the outer alternative number on the currently open rule node.
	 * @param altNum outer alternative number in {@code [0, 16383]}
	 * @since 4.13.2.25
	 */
	public void setAlt(int altNum) { FlatCstBuilderOps.setAlt(this, altNum); }
	/**
	 * Exits the current rule frame and restores the caller's ATN state.
	 * @since 4.13.2.25
	 */
	public void exitRule() { FlatCstBuilderOps.exitRule(this); }
	/**
	 * Enters a left-recursive rule and pushes {@code precedence}.
	 * @param ruleIndex grammar rule index
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @param precedence active precedence threshold
	 * @return frame marker for {@link #unrollRecursion(int)}
	 * @since 4.13.2.25
	 */
	public int enterRecursionRule(int ruleIndex, int startState, int parentState, int precedence) {
		if (parser != null) { FlatCstParserSupport.pushPrecedence(parser, precedence); }
		FlatCstBuilderOps.enterRule(this, ruleIndex, 0, startState, parentState, true);
		return depth - 1;
	}
	/**
	 * Performs {@code O(1)} left-recursion reparenting in standalone mode.
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @return newly allocated parent node index
	 * @since 4.13.2.25
	 */
	public int pushRecursion(int ruleIndex, int altNum) { return FlatCstBuilderOps.pushRecursion(this, ruleIndex, altNum, -1); }
	/**
	 * Performs {@code O(1)} left-recursion reparenting with {@code prevSibling} re-link.
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @param startState ATN start state (ignored if {@code < 0})
	 * @return newly allocated parent node index
	 * @since 4.13.2.25
	 */
	public int pushRecursion(int ruleIndex, int altNum, int startState) { return FlatCstBuilderOps.pushRecursion(this, ruleIndex, altNum, startState); }
	/**
	 * Unrolls a left-recursive rule frame and pops precedence.
	 * @param recMark marker returned by {@link #enterRecursionRule}
	 * @since 4.13.2.25
	 */
	public void unrollRecursion(int recMark) { FlatCstBuilderOps.unrollRecursion(this, recMark); }
	/**
	 * Returns {@code LA(1)} without allocating a {@code CommonToken}.
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public int la1() { return FlatCstParserSupport.la1(FlatCstBuilderOps.requireTokens(this), fastCommon); }
	/**
	 * Returns {@code LA(k)}.
	 * @param k lookahead offset
	 * @return {@code LA(k)} token type
	 * @since 4.13.2.25
	 */
	public int la(int k) { return k == 1 ? la1() : FlatCstBuilderOps.requireTokens(this).LA(k); }
	/**
	 * Sets ATN {@code state} and synchronizes the error strategy if needed.
	 * @param state ATN decision state
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public void sync(int state) throws RecognitionException { FlatCstBuilderOps.sync(this, state); }
	/**
	 * Synchronizes at {@code state} and returns {@code LA(1)}.
	 * @param state ATN decision state
	 * @return post-sync {@code LA(1)}
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int syncLa(int state) throws RecognitionException { FlatCstBuilderOps.sync(this, state); return la1(); }
	/**
	 * Sets {@code state} and returns {@code LA(1)} with deferred choice sync.
	 * @param state ATN choice state
	 * @return {@code LA(1)} token type
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int laAt(int state) throws RecognitionException { return FlatCstBuilderOps.laAt(this, state); }
	/**
	 * Runs deferred choice sync recovery on a choice miss.
	 * @return {@code true} if single-token deletion succeeded
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public boolean syncChoiceMiss() throws RecognitionException { return FlatCstBuilderOps.syncChoiceMiss(this); }
	/**
	 * Predicts an alternative using zero-alloc warm SLL, materializing the spine on miss/LL/error.
	 * @param decision ATN decision index
	 * @return predicted alternative ({@code >= 1})
	 * @since 4.13.2.25
	 */
	public int adaptivePredict(int decision) {
		int alt = FlatCstParserSupport.tryFastSll(FlatCstBuilderOps.requireParser(this), decision);
		return alt > 0 ? alt : FlatCstBuilderOps.predictSlow(this, decision);
	}
	/**
	 * Combined {@link #sync(int)} and {@link #adaptivePredict(int)}.
	 * @param state ATN decision state
	 * @param decision ATN decision index
	 * @return predicted alternative ({@code >= 1})
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int syncPredict(int state, int decision) throws RecognitionException { FlatCstBuilderOps.sync(this, state); return adaptivePredict(decision); }
	/**
	 * Returns whether direct precedence switch dispatch is eligible.
	 * @return {@code true} if eligible
	 * @since 4.13.2.25
	 */
	public boolean canDirectPrecSwitch() { return FlatCstParserSupport.canDirectPrecSwitch(FlatCstBuilderOps.requireParser(this)); }
	/**
	 * Evaluates a precedence predicate against the active precedence stack.
	 * @param precedence minimum required precedence
	 * @return {@code true} if satisfied
	 * @since 4.13.2.25
	 */
	public boolean precpred(int precedence) { return FlatCstBuilderOps.requireParser(this).precpred(null, precedence); }
	/**
	 * Evaluates a context-independent semantic predicate.
	 * @param ruleIndex rule index
	 * @param predIndex predicate index
	 * @return predicate result
	 * @since 4.13.2.25
	 */
	public boolean sempred(int ruleIndex, int predIndex) { return FlatCstBuilderOps.requireParser(this).sempred(null, ruleIndex, predIndex); }
	/**
	 * Matches {@code ttype} using packed consumption on the happy path.
	 * @param ttype expected token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void match(int ttype) throws RecognitionException { FlatCstBuilderOps.match(this, ttype); }
	/**
	 * Sets {@code state} and matches {@code ttype}.
	 * @param state ATN state
	 * @param ttype expected token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void match(int state, int ttype) throws RecognitionException { FlatCstBuilderOps.requireParser(this).setState(state); FlatCstBuilderOps.match(this, ttype); }
	/**
	 * Sets {@code state} and matches {@link Token#EOF}.
	 * @param state ATN state
	 * @throws RecognitionException on mismatch
	 * @since 4.13.2.25
	 */
	public void matchEOF(int state) throws RecognitionException { FlatCstBuilderOps.requireParser(this).setState(state); FlatCstBuilderOps.matchEOF(this); }
	/**
	 * Sets {@code state} and matches any non-EOF wildcard token.
	 * @param state ATN state
	 * @throws RecognitionException on mismatch
	 * @since 4.13.2.25
	 */
	public void matchWildcard(int state) throws RecognitionException { FlatCstBuilderOps.matchWildcard(this, state); }
	/**
	 * Sets {@code state} and consumes an already-verified non-EOF token.
	 * @param state ATN state
	 * @since 4.13.2.25
	 */
	public void consume(int state) { FlatCstBuilderOps.requireParser(this).setState(state); FlatCstBuilderOps.consumeMatchedNonEof(this); }
	/**
	 * Completes a non-EOF set or inverted-set match at {@code state}.
	 * @param state ATN state
	 * @param matched whether {@code LA(1)} matched
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSet(int state, boolean matched) throws RecognitionException { FlatCstBuilderOps.matchSet(this, state, matched, false); }
	/**
	 * Matches either {@code t1} or {@code t2} at {@code state}.
	 * @param state ATN state
	 * @param t1 first token type
	 * @param t2 second token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSet2(int state, int t1, int t2) throws RecognitionException { FlatCstBuilderOps.matchSet2(this, state, t1, t2); }
	/**
	 * Matches a single-word bitmask token set at {@code state}.
	 * @param state ATN state
	 * @param shift base token shift
	 * @param mask 64-bit token mask
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSetMask(int state, int shift, long mask) throws RecognitionException { FlatCstBuilderOps.matchSetMask(this, state, shift, mask); }
	/**
	 * Completes an EOF-capable set match at {@code state}.
	 * @param state ATN state
	 * @param matched whether {@code LA(1)} matched
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSetEOF(int state, boolean matched) throws RecognitionException { FlatCstBuilderOps.matchSet(this, state, matched, true); }
	/**
	 * Appends a normal terminal leaf referencing {@code tokenIndex}.
	 * @param tokenIndex stream token index ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addToken(int tokenIndex) { return FlatCstBuilderOps.appendLeaf(this, FlatCst.KIND_TERMINAL, tokenIndex); }
	/**
	 * Appends an error terminal leaf referencing {@code tokenIndex}.
	 * @param tokenIndex stream token index ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addErrorToken(int tokenIndex) { return FlatCstBuilderOps.appendLeaf(this, FlatCst.KIND_ERROR, tokenIndex); }
	/**
	 * Appends a synthetic missing token leaf.
	 * @param token synthetic missing token
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addMissingToken(@NotNull Token token) { return FlatCstBuilderOps.addMissingToken(this, token); }
	/**
	 * Reports and recovers from {@code re} using a materialized spine.
	 * @param re caught recognition exception
	 * @since 4.13.2.25
	 */
	public void recover(@NotNull RecognitionException re) { FlatCstBuilderOps.recoverException(this, re); }
	/**
	 * Throws a {@link org.antlr.v4.runtime.NoViableAltException} with a materialized spine.
	 * @param state ATN decision state
	 * @throws RecognitionException always
	 * @since 4.13.2.25
	 */
	public void throwNoViableAlt(int state) throws RecognitionException {
		FlatCstParserSupport.throwNoViableAlt(FlatCstBuilderOps.requireParser(this), state, materializeActiveSpine());
	}
	/**
	 * Throws a {@link org.antlr.v4.runtime.FailedPredicateException} with a materialized spine.
	 * @param state ATN predicate state
	 * @param predicate predicate text, or {@code null}
	 * @throws RecognitionException always
	 * @since 4.13.2.25
	 */
	public void throwFailedPredicate(int state, @Nullable String predicate) throws RecognitionException {
		throwFailedPredicate(state, predicate, null);
	}
	/**
	 * Throws a {@link org.antlr.v4.runtime.FailedPredicateException} with an optional message.
	 * @param state ATN predicate state
	 * @param predicate predicate text, or {@code null}
	 * @param message custom failure message, or {@code null}
	 * @throws RecognitionException always
	 * @since 4.13.2.25
	 */
	public void throwFailedPredicate(int state, @Nullable String predicate, @Nullable String message) throws RecognitionException {
		FlatCstParserSupport.throwFailedPredicate(FlatCstBuilderOps.requireParser(this), state, predicate, message, materializeActiveSpine());
	}
	/**
	 * Materializes the active open rule stack as a {@link ParserRuleContext} chain.
	 * @return materialized spine context
	 * @since 4.13.2.25
	 */
	@NotNull public ParserRuleContext materializeActiveSpine() { return FlatCstBuilderOps.materializeActiveSpine(this); }
	@Override public void acceptToken(int tokenIndex) { addToken(tokenIndex); }
	@Override public void acceptErrorToken(int tokenIndex) { addErrorToken(tokenIndex); }
	@Override public void acceptMissingToken(@NotNull Token token) { addMissingToken(token); }
}
