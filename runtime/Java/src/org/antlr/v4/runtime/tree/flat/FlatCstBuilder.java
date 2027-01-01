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
	static final int FRAME_SHIFT = 3;
	static final int FRAME_STRIDE = 1 << FRAME_SHIFT;
	static final int OFF_NODE = 0;
	static final int OFF_INV_STATE = 1;
	static final int OFF_START_TOK = 2;
	static final int OFF_FIRST_LEAF = 3;
	static final int OFF_LAST_LEAF = 4;
	static final int OFF_LAST_CHILD = 5;
	static final int OFF_REC_PREV_SIB = 6;

	@Nullable final Parser parser;
	@Nullable final TokenStream tokens;
	@Nullable final CommonTokenStream fastCommon;
	@Nullable final String[] ruleNames;
	@Nullable FlatCstParserSupport.SessionState sessionState;
	@Nullable Object[] poolSlot;
	@Nullable Object[] poolBundle;

	int[] kindAndPayload;
	int[] parentIdx;
	int[] firstChild;
	int[] nextSibling;
	int nodeCount;
	int rootIndex = FlatCst.NONE;

	int[] frameStack;
	int depth;

	int lastConsumedTokIdx = FlatCst.NONE;
	int deferredSyncState = -1;
	int deferredSyncDepth;
	int deferredLivePrefix;
	@Nullable int[] deferredFrames;
	@Nullable ParserRuleContext[] predictSpine;

	@Nullable Token[] syntheticTokens;
	int syntheticCount;
	@Nullable int[] sparseRuleNodes, sparseStartTok, sparseStopTok;
	int sparseSpanCount;

	private FlatCstBuilder(@Nullable Parser parser,
						   @Nullable TokenStream tokens,
						   @Nullable String[] ruleNames,
						   @Nullable FlatCstParserSupport.SessionState sessionState,
						   boolean usePool)
	{
		this.parser = parser;
		this.tokens = tokens;
		this.fastCommon = FlatCstParserSupport.asFastCommonStream(tokens);
		this.ruleNames = ruleNames;
		this.sessionState = sessionState;
		FlatCstBuilderOps.initBuffers(this, usePool);
	}

	/**
	 * Begins a flat CST parse session bound to {@code parser}.
	 *
	 * @param parser active parser
	 * @return new builder (pair with {@link #end()} in {@code finally})
	 * @since 4.13.2.25
	 */
	@NotNull
	public static FlatCstBuilder begin(@NotNull Parser parser) {
		Objects.requireNonNull(parser, "parser");
		FlatCstParserSupport.SessionState state = FlatCstParserSupport.beginSession(parser);
		try {
			return new FlatCstBuilder(parser, parser.getInputStream(), parser.getRuleNames(), state, true);
		}
		catch (RuntimeException | Error ex) {
			FlatCstParserSupport.endSession(parser, state);
			throw ex;
		}
	}

	/**
	 * Creates a standalone builder unbound to a {@link Parser}.
	 *
	 * @param tokens optional token stream
	 * @param ruleNames optional grammar rule names
	 * @return new standalone builder
	 * @since 4.13.2.25
	 */
	@NotNull
	public static FlatCstBuilder create(@Nullable TokenStream tokens, @Nullable String[] ruleNames) {
		return new FlatCstBuilder(null, tokens, ruleNames != null ? ruleNames.clone() : null, null, false);
	}

	/**
	 * Finalizes and returns an immutable JLS §17.5 {@link FlatCst}.
	 *
	 * @return immutable flat CST
	 * @throws IllegalStateException if any rule frame remains open
	 * @since 4.13.2.25
	 */
	@NotNull
	public FlatCst finish() {
		return FlatCstBuilderOps.buildImmutable(this);
	}

	/**
	 * Restores parser state saved by {@link #begin(Parser)} and releases
	 * thread-pooled scratch buffers (idempotent).
	 *
	 * @since 4.13.2.25
	 */
	public void end() {
		try {
			FlatCstParserSupport.SessionState snap = sessionState;
			if (parser != null && snap != null) {
				sessionState = null;
				try {
					if (deferredSyncState >= 0) {
						if (!FlatCstParserSupport.isMatchedEOF(parser)) {
							FlatCstBuilderOps.flushDeferredSync(this);
						}
						else {
							deferredSyncState = -1;
							deferredLivePrefix = 0;
						}
					}
				}
				finally {
					FlatCstParserSupport.endSession(parser, snap);
				}
			}
		}
		finally {
			predictSpine = null;
			if (poolSlot != null) {
				FlatCstBuilderOps.releaseScratch(this);
			}
		}
	}

	/**
	 * Enters a rule in standalone mode.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int altNum) {
		return FlatCstBuilderOps.enterRuleSlow(this, ruleIndex, altNum, -1, -1);
	}

	/**
	 * Enters a rule on the bound parser with default alternative {@code 0}.
	 *
	 * @param ruleIndex grammar rule index
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int startState, int parentState) {
		return enterRule(ruleIndex, 0, startState, parentState);
	}

	/**
	 * Enters a rule on the bound parser with a known outer alternative.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int enterRule(int ruleIndex, int altNum, int startState, int parentState) {
		int d = depth;
		CommonTokenStream cts = fastCommon;
		Parser p = parser;
		int n = nodeCount;
		int[] kp = kindAndPayload;
		int base = d << FRAME_SHIFT;
		int[] fs = frameStack;
		if (d <= 0 || cts == null || p == null || startState < 0 || n == kp.length || base >= fs.length
			|| ((ruleIndex & ~FlatCst.MAX_RULE_INDEX) | (altNum & ~FlatCst.ALT_NUM_MASK)) != 0) {
			return FlatCstBuilderOps.enterRuleSlow(this, ruleIndex, altNum, startState, parentState);
		}
		p.setState(startState);
		kp[n] = (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
		firstChild[n] = FlatCst.NONE;
		nextSibling[n] = FlatCst.NONE;
		nodeCount = n + 1;
		int pBase = base - FRAME_STRIDE;
		int parent = fs[pBase + OFF_NODE];
		parentIdx[n] = parent;
		int prevSib = fs[pBase + OFF_LAST_CHILD];
		if (prevSib == FlatCst.NONE) {
			firstChild[parent] = n;
		}
		else {
			nextSibling[prevSib] = n;
		}
		fs[pBase + OFF_LAST_CHILD] = n;
		fs[base + OFF_NODE] = n;
		fs[base + OFF_INV_STATE] = parentState;
		fs[base + OFF_START_TOK] = FlatCstParserSupport.fastCurrentTokenIndex(cts);
		fs[base + OFF_FIRST_LEAF] = FlatCst.NONE;
		fs[base + OFF_LAST_LEAF] = FlatCst.NONE;
		fs[base + OFF_LAST_CHILD] = FlatCst.NONE;
		fs[base + OFF_REC_PREV_SIB] = prevSib;
		depth = d + 1;
		return n;
	}

	/**
	 * Sets the outer alternative number on the currently open rule node.
	 *
	 * @param altNum outer alternative number in {@code [0, 16383]}
	 * @since 4.13.2.25
	 */
	public void setAlt(int altNum) {
		int d = depth - 1;
		if (d >= 0 && (altNum >>> 14) == 0) {
			int node = frameStack[d << FRAME_SHIFT];
			int[] kp = kindAndPayload;
			kp[node] = (kp[node] & ~FlatCst.ALT_NUM_MASK) | altNum;
			return;
		}
		FlatCstBuilderOps.throwBadSetAlt(d + 1, altNum);
	}

	/**
	 * Exits the current rule frame and restores the caller's ATN state.
	 *
	 * @since 4.13.2.25
	 */
	public void exitRule() {
		int d = depth - 1;
		Parser p = parser;
		int stopTok = lastConsumedTokIdx;
		if (d < 0 || p == null || tokens == null || stopTok < 0 || FlatCstParserSupport.isMatchedEOF(p)) {
			FlatCstBuilderOps.exitRuleSlow(this, false, 0);
			return;
		}
		int base = d << FRAME_SHIFT;
		int[] fs = frameStack;
		int startTok = fs[base + OFF_START_TOK];
		if (fs[base + OFF_FIRST_LEAF] != startTok || fs[base + OFF_LAST_LEAF] != stopTok) {
			FlatCstBuilderOps.exitRuleSlow(this, false, 0);
			return;
		}
		depth = d;
		int invState = fs[base + OFF_INV_STATE];
		if (d < deferredLivePrefix) {
			FlatCstBuilderOps.saveDeferredFrame(this, d, fs[base + OFF_NODE], invState);
		}
		p.setState(invState);
		if (d > 0) {
			int pBase = base - FRAME_STRIDE;
			if (fs[base + OFF_REC_PREV_SIB] == FlatCst.NONE) {
				fs[pBase + OFF_FIRST_LEAF] = startTok;
			}
			fs[pBase + OFF_LAST_LEAF] = stopTok;
		}
	}

	/**
	 * Enters a left-recursive rule and pushes {@code precedence}.
	 *
	 * @param ruleIndex grammar rule index
	 * @param startState ATN rule start state
	 * @param parentState caller invoking state
	 * @param precedence active precedence threshold
	 * @return frame marker for {@link #unrollRecursion(int)}
	 * @since 4.13.2.25
	 */
	public int enterRecursionRule(int ruleIndex, int startState, int parentState, int precedence) {
		if (parser != null) {
			FlatCstParserSupport.pushPrecedence(parser, precedence);
		}
		enterRule(ruleIndex, 0, startState, parentState);
		return depth - 1;
	}

	/**
	 * Performs {@code O(1)} left-recursion reparenting in standalone mode.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @return newly allocated parent node index
	 * @since 4.13.2.25
	 */
	public int pushRecursion(int ruleIndex, int altNum) {
		return FlatCstBuilderOps.pushRecursionSlow(this, ruleIndex, altNum, -1);
	}

	/**
	 * Performs {@code O(1)} left-recursion reparenting with {@code prevSibling} re-link.
	 *
	 * @param ruleIndex grammar rule index
	 * @param altNum outer alternative number
	 * @param startState ATN start state (ignored if {@code < 0})
	 * @return newly allocated parent node index
	 * @since 4.13.2.25
	 */
	public int pushRecursion(int ruleIndex, int altNum, int startState) {
		int idx = depth - 1;
		int n = nodeCount;
		int[] kp = kindAndPayload;
		Parser p = parser;
		int stopTok = lastConsumedTokIdx;
		if (idx <= 0 || n == kp.length || p == null || startState < 0 || stopTok < 0
			|| idx < deferredLivePrefix || FlatCstParserSupport.isMatchedEOF(p)
			|| ((ruleIndex & ~FlatCst.MAX_RULE_INDEX) | (altNum & ~FlatCst.ALT_NUM_MASK)) != 0) {
			return FlatCstBuilderOps.pushRecursionSlow(this, ruleIndex, altNum, startState);
		}
		int base = idx << FRAME_SHIFT;
		int[] fs = frameStack;
		int startTok = fs[base + OFF_START_TOK];
		if (fs[base + OFF_FIRST_LEAF] != startTok || fs[base + OFF_LAST_LEAF] != stopTok) {
			return FlatCstBuilderOps.pushRecursionSlow(this, ruleIndex, altNum, startState);
		}
		int prev = fs[base + OFF_NODE];
		int[] par = parentIdx;
		int[] ns = nextSibling;
		int parent = par[prev];
		int prevSib = fs[base + OFF_REC_PREV_SIB];
		nodeCount = n + 1;
		kp[n] = (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
		par[n] = parent;
		firstChild[n] = prev;
		ns[n] = ns[prev];
		par[prev] = n;
		ns[prev] = FlatCst.NONE;
		if (prevSib >= 0) {
			ns[prevSib] = n;
		}
		else {
			firstChild[parent] = n;
		}
		int pLastOff = base - FRAME_STRIDE + OFF_LAST_CHILD;
		if (fs[pLastOff] == prev) {
			fs[pLastOff] = n;
		}
		fs[base + OFF_NODE] = n;
		fs[base + OFF_LAST_CHILD] = prev;
		p.setState(startState);
		return n;
	}

	/**
	 * Unrolls a left-recursive rule frame and pops precedence.
	 *
	 * @param recMark marker returned by {@link #enterRecursionRule}
	 * @since 4.13.2.25
	 */
	public void unrollRecursion(int recMark) {
		int d = depth - 1;
		Parser p = parser;
		int stopTok = lastConsumedTokIdx;
		if (p == null || d < 0 || d != recMark || tokens == null || stopTok < 0
			|| FlatCstParserSupport.isMatchedEOF(p)) {
			FlatCstBuilderOps.exitRuleSlow(this, true, recMark);
			return;
		}
		int base = d << FRAME_SHIFT;
		int[] fs = frameStack;
		int startTok = fs[base + OFF_START_TOK];
		if (fs[base + OFF_FIRST_LEAF] != startTok || fs[base + OFF_LAST_LEAF] != stopTok) {
			FlatCstBuilderOps.exitRuleSlow(this, true, recMark);
			return;
		}
		FlatCstParserSupport.popPrecedence(p);
		depth = d;
		if (d < deferredLivePrefix) {
			FlatCstBuilderOps.saveDeferredFrame(this, d, fs[base + OFF_NODE], fs[base + OFF_INV_STATE]);
		}
		if (d > 0) {
			int pBase = base - FRAME_STRIDE;
			if (fs[base + OFF_REC_PREV_SIB] == FlatCst.NONE) {
				fs[pBase + OFF_FIRST_LEAF] = startTok;
			}
			fs[pBase + OFF_LAST_LEAF] = stopTok;
		}
	}

	/**
	 * Returns {@code LA(1)} without allocating a {@code CommonToken}.
	 *
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public int la1() {
		CommonTokenStream cts = fastCommon;
		if (cts != null) {
			FlatCstParserSupport.SessionState st = sessionState;
			return st != null ? FlatCstParserSupport.fastLa1(cts, st) : FlatCstParserSupport.fastLa1(cts);
		}
		return FlatCstBuilderOps.la1Generic(this);
	}

	/**
	 * Returns {@code LA(k)}.
	 *
	 * @param k lookahead offset
	 * @return {@code LA(k)} token type
	 * @since 4.13.2.25
	 */
	public int la(int k) {
		return k == 1 ? la1() : FlatCstBuilderOps.requireTokens(this).LA(k);
	}

	/**
	 * Sets ATN {@code state} and synchronizes the error strategy if needed.
	 *
	 * @param state ATN decision state
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public void sync(int state) throws RecognitionException {
		syncLa(state);
	}

	/**
	 * Synchronizes at {@code state} and returns {@code LA(1)} with a single
	 * lookahead probe and zero-allocation deferred epsilon-sync latching.
	 *
	 * @param state ATN decision state
	 * @return post-sync {@code LA(1)}
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int syncLa(int state) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		FlatCstParserSupport.SessionState st = sessionState;
		if (p != null && cts != null && st != null) {
			p.setState(state);
			int la = FlatCstParserSupport.fastLa1(cts, st);
			int res = FlatCstParserSupport.fastSyncProbe(p, state, la);
			if (res > 0) {
				if (res == 1) {
					deferredSyncState = -1;
					deferredLivePrefix = 0;
				}
				return la;
			}
			if (res == 0) {
				if (deferredSyncState < 0) {
					deferredSyncState = state;
					deferredSyncDepth = depth;
					deferredLivePrefix = depth;
				}
				return la;
			}
		}
		return FlatCstBuilderOps.syncOrRecoverSlow(this, FlatCstBuilderOps.SYNC_LA, state, null);
	}

	/**
	 * Sets {@code state} and returns {@code LA(1)} with deferred choice sync.
	 *
	 * @param state ATN choice state
	 * @return {@code LA(1)} token type
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int laAt(int state) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		FlatCstParserSupport.SessionState st = sessionState;
		if (p != null && cts != null && st != null && deferredSyncState < 0 && FlatCstParserSupport.canDeferSyncLa(p)) {
			p.setState(state);
			return FlatCstParserSupport.fastLa1(cts, st);
		}
		return syncLa(state);
	}

	/**
	 * Runs deferred choice sync recovery on a choice miss.
	 *
	 * @return {@code true} if single-token deletion succeeded
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public boolean syncChoiceMiss() throws RecognitionException {
		return FlatCstBuilderOps.syncOrRecoverSlow(this, FlatCstBuilderOps.SYNC_CHOICE_MISS, 0, null) != 0;
	}

	/**
	 * Predicts an alternative using zero-alloc warm SLL, reusing a transient
	 * spine on non-escaping LL/conflict paths.
	 *
	 * @param decision ATN decision index
	 * @return predicted alternative ({@code >= 1})
	 * @since 4.13.2.25
	 */
	public int adaptivePredict(int decision) {
		Parser p = parser;
		if (p == null) {
			p = FlatCstBuilderOps.requireParser(this);
		}
		int alt = FlatCstParserSupport.tryFastSll(p, decision);
		return alt > 0 ? alt : FlatCstBuilderOps.predictSlow(this, decision);
	}

	/**
	 * Combined {@link #sync(int)} and {@link #adaptivePredict(int)}.
	 *
	 * @param state ATN decision state
	 * @param decision ATN decision index
	 * @return predicted alternative ({@code >= 1})
	 * @throws RecognitionException on sync failure
	 * @since 4.13.2.25
	 */
	public int syncPredict(int state, int decision) throws RecognitionException {
		syncLa(state);
		int alt = FlatCstParserSupport.tryFastSll(parser, decision);
		return alt > 0 ? alt : FlatCstBuilderOps.predictSlow(this, decision);
	}

	/**
	 * Returns whether direct precedence switch dispatch is eligible.
	 *
	 * @return {@code true} if eligible
	 * @since 4.13.2.25
	 */
	public boolean canDirectPrecSwitch() {
		return FlatCstParserSupport.canDirectPrecSwitch(FlatCstBuilderOps.requireParser(this));
	}

	/**
	 * Evaluates a precedence predicate against the active precedence stack.
	 *
	 * @param precedence minimum required precedence
	 * @return {@code true} if satisfied
	 * @since 4.13.2.25
	 */
	public boolean precpred(int precedence) {
		return FlatCstBuilderOps.requireParser(this).precpred(null, precedence);
	}

	/**
	 * Evaluates a context-independent semantic predicate.
	 *
	 * @param ruleIndex rule index
	 * @param predIndex predicate index
	 * @return predicate result
	 * @since 4.13.2.25
	 */
	public boolean sempred(int ruleIndex, int predIndex) {
		return FlatCstBuilderOps.requireParser(this).sempred(null, ruleIndex, predIndex);
	}

	/**
	 * Matches {@code ttype} using packed consumption on the happy path.
	 *
	 * @param ttype expected token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void match(int ttype) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		FlatCstParserSupport.SessionState st = sessionState;
		if (p != null && cts != null && st != null) {
			int tokIdx = FlatCstParserSupport.tryMatchPacked(p, cts, st, ttype);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH, -1, ttype, 0, 0L);
	}

	/**
	 * Sets {@code state} and matches {@code ttype}.
	 *
	 * @param state ATN state
	 * @param ttype expected token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void match(int state, int ttype) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		FlatCstParserSupport.SessionState st = sessionState;
		if (p != null && cts != null && st != null) {
			p.setState(state);
			int tokIdx = FlatCstParserSupport.tryMatchPacked(p, cts, st, ttype);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_STATE, state, ttype, 0, 0L);
	}

	/**
	 * Sets {@code state} and matches soft-keyword {@code ttype} with exact text
	 * {@code literal} using zero-allocation packed verification on the happy path.
	 *
	 * @param state ATN state
	 * @param ttype expected token type
	 * @param literal expected soft-keyword surface text
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchKw(int state, int ttype, @NotNull String literal) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		if (p != null && cts != null) {
			p.setState(state);
			int tokIdx = FlatCstParserSupport.tryMatchKwPacked(p, cts, ttype, literal);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.matchKwSlow(this, state, ttype, literal);
	}

	/**
	 * Sets {@code state} and matches {@link Token#EOF}.
	 *
	 * @param state ATN state
	 * @throws RecognitionException on mismatch
	 * @since 4.13.2.25
	 */
	public void matchEOF(int state) throws RecognitionException {
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_EOF, state, 0, 0, 0L);
	}

	/**
	 * Sets {@code state} and matches any non-EOF wildcard token.
	 *
	 * @param state ATN state
	 * @throws RecognitionException on mismatch
	 * @since 4.13.2.25
	 */
	public void matchWildcard(int state) throws RecognitionException {
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_WILDCARD, state, 0, 0, 0L);
	}

	/**
	 * Sets {@code state} and consumes an already-verified non-EOF token.
	 *
	 * @param state ATN state
	 * @since 4.13.2.25
	 */
	public void consume(int state) {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		FlatCstParserSupport.SessionState st = sessionState;
		if (p != null && cts != null && st != null) {
			p.setState(state);
			int tokIdx = FlatCstParserSupport.tryConsumePacked(p, cts, st);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.consumeSlow(this, state);
	}

	/**
	 * Compact LL(1) single-token optional match mirroring {@code Parser._matchOpt}.
	 *
	 * @param decState ATN decision state reached before testing the optional token
	 * @param matchState ATN state before consuming {@code ttype}
	 * @param ttype optional token type to consume when present at {@code LA(1)}
	 * @throws RecognitionException if error synchronization fails
	 * @since 4.13.2.25
	 */
	public void matchOpt(int decState, int matchState, int ttype) throws RecognitionException {
		if (syncLa(decState) == ttype) {
			consume(matchState);
		}
	}

	/**
	 * Compact LL(1) zero-or-more single-token loop mirroring {@code Parser._matchStar}.
	 *
	 * @param startState ATN decision state reached before testing loop entry
	 * @param matchState ATN state before consuming {@code ttype}
	 * @param loopBackState ATN decision state reached on subsequent iterations
	 * @param ttype expected token type to consume repeatedly
	 * @throws RecognitionException if error synchronization fails
	 * @since 4.13.2.25
	 */
	public void matchStar(int startState, int matchState, int loopBackState, int ttype) throws RecognitionException {
		if (syncLa(startState) == ttype) {
			matchStarLoop(matchState, loopBackState, ttype);
		}
	}

	private void matchStarLoop(int matchState, int loopBackState, int ttype) throws RecognitionException {
		do {
			consume(matchState);
		}
		while (syncLa(loopBackState) == ttype);
	}

	/**
	 * Compact LL(*) single-token optional match mirroring {@code Parser._matchOptPredict}.
	 *
	 * @param decState ATN decision state reached before predicting the optional branch
	 * @param matchState ATN state before matching {@code ttype}
	 * @param decision ATN decision number controlling the optional branch
	 * @param alt predicted alternative index that matches {@code ttype}
	 * @param ttype optional token type to match when {@code alt} is selected
	 * @throws RecognitionException if prediction or token matching fails
	 * @since 4.13.2.25
	 */
	public void matchOptPredict(int decState, int matchState, int decision, int alt, int ttype)
		throws RecognitionException
	{
		if (syncPredict(decState, decision) == alt) {
			match(matchState, ttype);
		}
	}

	/**
	 * Compact LL(*) zero-or-more single-token loop mirroring {@code Parser._matchStarPredict}.
	 *
	 * @param startState ATN decision state reached before predicting loop entry
	 * @param matchState ATN state before matching {@code ttype}
	 * @param loopBackState ATN decision state reached on subsequent iterations
	 * @param decision ATN decision number controlling loop continuation
	 * @param continueAlt predicted alternative index that enters or continues the loop
	 * @param ttype expected token type to consume on each iteration
	 * @throws RecognitionException if prediction or token matching fails
	 * @since 4.13.2.25
	 */
	public void matchStarPredict(int startState, int matchState, int loopBackState,
								 int decision, int continueAlt, int ttype)
		throws RecognitionException
	{
		if (syncPredict(startState, decision) == continueAlt) {
			matchStarPredictLoop(matchState, loopBackState, decision, continueAlt, ttype);
		}
	}

	private void matchStarPredictLoop(int matchState, int loopBackState, int decision, int continueAlt, int ttype)
		throws RecognitionException
	{
		do {
			match(matchState, ttype);
		}
		while (syncPredict(loopBackState, decision) == continueAlt);
	}

	/**
	 * Completes a non-EOF set or inverted-set match at {@code state}.
	 *
	 * @param state ATN state
	 * @param matched whether {@code LA(1)} matched
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSet(int state, boolean matched) throws RecognitionException {
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_SET, state, matched ? 1 : 0, 0, 0L);
	}

	/**
	 * Matches either {@code t1} or {@code t2} at {@code state}.
	 *
	 * @param state ATN state
	 * @param t1 first token type
	 * @param t2 second token type
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSet2(int state, int t1, int t2) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		if (p != null && cts != null) {
			p.setState(state);
			int tokIdx = FlatCstParserSupport.tryMatchSet2Packed(p, cts, t1, t2);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_SET2, state, t1, t2, 0L);
	}

	/**
	 * Matches a single-word bitmask token set at {@code state}.
	 *
	 * @param state ATN state
	 * @param shift base token shift
	 * @param mask 64-bit token mask
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSetMask(int state, int shift, long mask) throws RecognitionException {
		Parser p = parser;
		CommonTokenStream cts = fastCommon;
		if (p != null && cts != null) {
			p.setState(state);
			int tokIdx = FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, shift, mask);
			if (tokIdx >= 0) {
				appendTerminalFast(tokIdx);
				return;
			}
		}
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_SET_MASK, state, shift, 0, mask);
	}

	/**
	 * Completes an EOF-capable set match at {@code state}.
	 *
	 * @param state ATN state
	 * @param matched whether {@code LA(1)} matched
	 * @throws RecognitionException on unrecoverable mismatch
	 * @since 4.13.2.25
	 */
	public void matchSetEOF(int state, boolean matched) throws RecognitionException {
		FlatCstBuilderOps.matchSlowDispatch(this, FlatCstBuilderOps.OP_MATCH_SET_EOF, state, matched ? 1 : 0, 0, 0L);
	}

	/**
	 * Appends a normal terminal leaf referencing {@code tokenIndex}.
	 *
	 * @param tokenIndex stream token index ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addToken(int tokenIndex) {
		return FlatCstBuilderOps.appendLeaf(this, FlatCst.KIND_TERMINAL, tokenIndex);
	}

	/**
	 * Appends an error terminal leaf referencing {@code tokenIndex}.
	 *
	 * @param tokenIndex stream token index ({@code >= 0})
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addErrorToken(int tokenIndex) {
		return FlatCstBuilderOps.appendLeaf(this, FlatCst.KIND_ERROR, tokenIndex);
	}

	/**
	 * Appends a synthetic missing token leaf.
	 *
	 * @param token synthetic missing token
	 * @return allocated node index
	 * @since 4.13.2.25
	 */
	public int addMissingToken(@NotNull Token token) {
		return FlatCstBuilderOps.addMissingToken(this, token);
	}

	/**
	 * Reports and recovers from {@code re} using a materialized spine.
	 *
	 * @param re caught recognition exception
	 * @since 4.13.2.25
	 */
	public void recover(@NotNull RecognitionException re) {
		FlatCstBuilderOps.syncOrRecoverSlow(this, FlatCstBuilderOps.RECOVER_EXCEPTION, 0, re);
	}

	/**
	 * Throws a {@link org.antlr.v4.runtime.NoViableAltException} with a materialized spine.
	 *
	 * @param state ATN decision state
	 * @throws RecognitionException always
	 * @since 4.13.2.25
	 */
	public void throwNoViableAlt(int state) throws RecognitionException {
		FlatCstBuilderOps.flushDeferredSync(this);
		FlatCstParserSupport.throwNoViableAlt(FlatCstBuilderOps.requireParser(this), state, materializeActiveSpine());
	}

	/**
	 * Throws a {@link org.antlr.v4.runtime.FailedPredicateException} with a materialized spine.
	 *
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
	 *
	 * @param state ATN predicate state
	 * @param predicate predicate text, or {@code null}
	 * @param message custom failure message, or {@code null}
	 * @throws RecognitionException always
	 * @since 4.13.2.25
	 */
	public void throwFailedPredicate(int state, @Nullable String predicate, @Nullable String message)
		throws RecognitionException
	{
		FlatCstBuilderOps.flushDeferredSync(this);
		FlatCstParserSupport.throwFailedPredicate(
			FlatCstBuilderOps.requireParser(this), state, predicate, message, materializeActiveSpine());
	}

	/**
	 * Materializes the active open rule stack as a {@link ParserRuleContext} chain.
	 *
	 * @return materialized spine context
	 * @since 4.13.2.25
	 */
	@NotNull
	public ParserRuleContext materializeActiveSpine() {
		return FlatCstBuilderOps.materializeActiveSpine(this);
	}

	private void appendTerminalFast(int tokIdx) {
		lastConsumedTokIdx = tokIdx;
		int n = nodeCount;
		int[] kp = kindAndPayload;
		if (n == kp.length) {
			FlatCstBuilderOps.growNodes(this);
			kp = kindAndPayload;
		}
		kp[n] = (FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | tokIdx;
		firstChild[n] = FlatCst.NONE;
		nextSibling[n] = FlatCst.NONE;
		nodeCount = n + 1;
		int d = depth;
		if (d > 0) {
			int pBase = (d - 1) << FRAME_SHIFT;
			int[] fs = frameStack;
			int parent = fs[pBase + OFF_NODE];
			parentIdx[n] = parent;
			int prev = fs[pBase + OFF_LAST_CHILD];
			if (prev == FlatCst.NONE) {
				firstChild[parent] = n;
				fs[pBase + OFF_FIRST_LEAF] = tokIdx;
			}
			else {
				nextSibling[prev] = n;
			}
			fs[pBase + OFF_LAST_CHILD] = n;
			fs[pBase + OFF_LAST_LEAF] = tokIdx;
		}
		else {
			parentIdx[n] = FlatCst.NONE;
			rootIndex = n;
		}
	}

	@Override
	public void acceptToken(int tokenIndex) {
		addToken(tokenIndex);
	}

	@Override
	public void acceptErrorToken(int tokenIndex) {
		addErrorToken(tokenIndex);
	}

	@Override
	public void acceptMissingToken(@NotNull Token token) {
		addMissingToken(token);
	}
}
