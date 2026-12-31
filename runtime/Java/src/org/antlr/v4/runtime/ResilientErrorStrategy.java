/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.Arrays;
import java.util.List;

/**
 * Opt-in error recovery strategy extending {@link DefaultErrorStrategy}.
 * {@link Parser} still constructs {@link DefaultErrorStrategy} by default, and
 * observable {@link DefaultErrorStrategy} recovery is unchanged.
 *
 * <p>Key capabilities:</p>
 * <ol>
 *   <li><strong>Configurable structural-anchor and unclosed-closer protection in
 *       {@link #singleTokenDeletion}:</strong> refuses to delete {@code LA(1)}
 *       when it is a closing delimiter with an unclosed matching opener on an
 *       active {@link ParserRuleContext} frame (including bounded 1-level
 *       subrule children via zero-materialization {@link SmallChildList} reads)
 *       or a registered anchor in {@link DelimiterRecoveryTable}.</li>
 *   <li><strong>Delimiter-scoped {@link #getErrorRecoverySet}:</strong> stops
 *       unioning outer {@code FOLLOW} sets at the innermost enclosing frame
 *       containing an unclosed structural opener.</li>
 *   <li><strong>Top-frame-only balanced {@link #consumeUntil}:</strong> tracks
 *       nested opener/closer depths during panic resynchronization, pops depth
 *       only on a matching closer, and halts at depth 0 on either {@code set}
 *       or any {@link DelimiterRecoveryTable#isPanicStopAnchor(int)} token.</li>
 *   <li><strong>Optional rule-condensed diagnostics and {@link ErrorMessageCatalog}:</strong>
 *       when configured, delegates cold diagnostic formatting to a compiled or
 *       custom {@link ErrorMessageCatalog} and optionally enforces a minimum
 *       token distance between consecutive reported errors.</li>
 *   <li><strong>Continuation-token {@link #reportNoViableAlternative}
 *       diagnostics (since 4.13.2.24)</strong> and <strong>ATN-inferred
 *       missing-separator diagnostics</strong> in {@link #sync} and
 *       {@link #reportInputMismatch}.</li>
 *   <li><strong>Non-precedence {@link ATNState#STAR_LOOP_ENTRY} loop-stay
 *       recovery (since 4.13.2.25):</strong> when a non-nullable star loop entry
 *       encounters multiple extraneous tokens before a loop element or follow
 *       token, synchronizes inside the loop rather than aborting the enclosing rule.</li>
 * </ol>
 *
 * @since 4.13.2.21
 */
public class ResilientErrorStrategy extends DefaultErrorStrategy {
	private static final int MAX_SUBRULE_SCAN_CHILDREN = 8;

	private final boolean condenseExpectedRules;
	@Nullable
	private final DelimiterRecoveryTable customDelimiterTable;
	@Nullable
	private ErrorMessageCatalog messageCatalog;
	private int minErrorDistance;
	private int lastReportedErrorIndex = Integer.MIN_VALUE / 2;
	private DelimiterRecoveryTable cachedDelimiterTable;
	private Vocabulary cachedVocab;
	private int cachedMaxTok = -1;
	/** Token stream index recorded when {@link #nextTokensContext} latched during {@link #sync}. */
	private int nextTokensInputIndex = -1;

	/**
	 * Creates a strategy that lists expected tokens without condensing them
	 * to rule names.
	 */
	public ResilientErrorStrategy() {
		this(false, null, null);
	}

	/**
	 * Creates a {@code ResilientErrorStrategy}.
	 *
	 * @param condenseExpectedRules if {@code true}, expected token lists covering
	 *                              a rule's {@code FIRST} set are condensed into
	 *                              rule names in error diagnostics
	 */
	public ResilientErrorStrategy(boolean condenseExpectedRules) {
		this(condenseExpectedRules, null, null);
	}

	/**
	 * Creates a {@code ResilientErrorStrategy} with a custom delimiter recovery table.
	 *
	 * @param condenseExpectedRules if {@code true}, condenses expected sets to rule names
	 * @param delimiterTable custom delimiter/anchor table, or {@code null} to derive from vocabulary
	 * @since 4.13.2.25
	 */
	public ResilientErrorStrategy(boolean condenseExpectedRules,
								  @Nullable DelimiterRecoveryTable delimiterTable)
	{
		this(condenseExpectedRules, delimiterTable, null);
	}

	/**
	 * Creates a {@code ResilientErrorStrategy} with optional delimiter table and
	 * compiled/custom {@link ErrorMessageCatalog}.
	 *
	 * @param condenseExpectedRules if {@code true}, condenses expected sets to rule names
	 * @param delimiterTable custom delimiter/anchor table, or {@code null} to derive from vocabulary
	 * @param messageCatalog optional diagnostic catalog queried on error paths
	 * @since 4.13.2.25
	 */
	public ResilientErrorStrategy(boolean condenseExpectedRules,
								  @Nullable DelimiterRecoveryTable delimiterTable,
								  @Nullable ErrorMessageCatalog messageCatalog)
	{
		ParserErrorDispatchSupport.anyResilientHandlerConstructed = true;
		this.condenseExpectedRules = condenseExpectedRules;
		this.customDelimiterTable = delimiterTable;
		this.messageCatalog = messageCatalog;
	}

	/**
	 * Returns whether rule-level expected-set condensation is enabled.
	 *
	 * @return {@code true} if expected token sets covering a rule's {@code FIRST}
	 *         set are condensed into rule names in diagnostics
	 */
	public boolean isCondenseExpectedRules() {
		return condenseExpectedRules;
	}

	/**
	 * Returns the custom {@link DelimiterRecoveryTable} supplied at construction,
	 * or {@code null} when vocabulary-derived defaults are used.
	 *
	 * @return custom delimiter recovery table, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public DelimiterRecoveryTable getDelimiterRecoveryTable() {
		return customDelimiterTable;
	}

	/**
	 * Installs or clears the {@link ErrorMessageCatalog} consulted on syntax errors.
	 *
	 * @param messageCatalog catalog to install, or {@code null} for default messages
	 * @since 4.13.2.25
	 */
	public void setMessageCatalog(@Nullable ErrorMessageCatalog messageCatalog) {
		this.messageCatalog = messageCatalog;
	}

	/**
	 * Returns the installed {@link ErrorMessageCatalog}, or {@code null}.
	 *
	 * @return active message catalog, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public ErrorMessageCatalog getMessageCatalog() {
		return messageCatalog;
	}

	/**
	 * Configures the minimum token index separation between consecutive reported
	 * diagnostics ({@code 0} disables distance suppression).
	 *
	 * @param minErrorDistance non-negative minimum token distance
	 * @throws IllegalArgumentException if {@code minErrorDistance < 0}
	 * @since 4.13.2.25
	 */
	public void setMinErrorDistance(int minErrorDistance) {
		if (minErrorDistance < 0) {
			throw new IllegalArgumentException("minErrorDistance must be >= 0: " + minErrorDistance);
		}
		this.minErrorDistance = minErrorDistance;
	}

	/**
	 * Returns the configured minimum token distance between reported errors.
	 *
	 * @return minimum error distance ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getMinErrorDistance() {
		return minErrorDistance;
	}

	@NotNull
	final DelimiterRecoveryTable resolveDelimiterTable(@NotNull Parser recognizer) {
		if (customDelimiterTable != null) {
			return customDelimiterTable;
		}
		ATN atn = recognizer.getATN();
		Vocabulary vocab = recognizer.getVocabulary();
		int maxTok = atn != null ? Math.max(0, atn.maxTokenType) : 0;
		if (cachedVocab == vocab && cachedMaxTok == maxTok && cachedDelimiterTable != null) {
			return cachedDelimiterTable;
		}
		DelimiterRecoveryTable table = DelimiterRecoveryTable.getCached(vocab, maxTok);
		cachedDelimiterTable = table;
		cachedVocab = vocab;
		cachedMaxTok = maxTok;
		return table;
	}

	@Nullable
	@Override
	protected Token singleTokenDeletion(@NotNull Parser recognizer) {
		int la1 = recognizer.getInputStream().LA(1);
		DelimiterRecoveryTable dt = resolveDelimiterTable(recognizer);
		if (dt.isCloser(la1)) {
			int opener = dt.matchingOpener(la1);
			if (hasUnclosedOpenerOnStack(recognizer._ctx, opener, la1)) {
				return null;
			}
		}
		if (dt.isAnchor(la1)) {
			return null;
		}
		return super.singleTokenDeletion(recognizer);
	}

	@NotNull
	@Override
	protected IntervalSet getErrorRecoverySet(@NotNull Parser recognizer) {
		return super.getErrorRecoverySet(recognizer);
	}

	@Override
	protected void reportUnwantedToken(@NotNull Parser recognizer) {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		Token t = recognizer.getCurrentToken();
		IntervalSet expecting = getExpectedTokens(recognizer);
		String custom = formatWithCatalog(recognizer, recognizer.getState(),
			ErrorMessageContext.SiteKind.UNWANTED, firstExpected(expecting), t, expecting);
		if (custom != null) {
			notifyAndTrack(recognizer, t, custom, null);
			return;
		}
		String msg = "extraneous input " + getTokenErrorDisplay(t) + " expecting "
			+ formatExpectedTokens(recognizer, expecting);
		notifyAndTrack(recognizer, t, msg, null);
	}

	@Override
	protected void reportMissingToken(@NotNull Parser recognizer) {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		Token t = recognizer.getCurrentToken();
		IntervalSet expecting = getExpectedTokens(recognizer);
		String custom = formatWithCatalog(recognizer, recognizer.getState(),
			ErrorMessageContext.SiteKind.MATCH, firstExpected(expecting), t, expecting);
		if (custom != null) {
			notifyAndTrack(recognizer, t, custom, null);
			return;
		}
		String msg = "missing " + formatExpectedTokens(recognizer, expecting)
			+ " at " + getTokenErrorDisplay(t);
		notifyAndTrack(recognizer, t, msg, null);
	}

	@Override
	protected int findRecoveryStopToken(@NotNull Parser recognizer, @NotNull RuleContext ctx) {
		if (ctx instanceof ParserRuleContext) {
			CloserStack stack = new CloserStack();
			collectUnclosedClosersInFrame((ParserRuleContext) ctx, resolveDelimiterTable(recognizer), stack);
			return stack.depth > 0 ? stack.expectedClosers[stack.depth - 1] : Token.INVALID_TYPE;
		}
		return Token.INVALID_TYPE;
	}

	@NotNull
	@Override
	protected String formatExpectedTokens(@NotNull Parser recognizer, @NotNull IntervalSet expected) {
		return condenseExpectedRules
			? ParserDiagnostics.formatExpectedSummary(recognizer, expected)
			: super.formatExpectedTokens(recognizer, expected);
	}

	@Override
	protected void consumeUntil(@NotNull Parser recognizer, @NotNull IntervalSet set) {
		DelimiterRecoveryTable dt = resolveDelimiterTable(recognizer);
		TokenStream input = recognizer.getInputStream();
		int ttype = input.LA(1);
		CloserStack stack = new CloserStack();
		while (ttype != Token.EOF) {
			if (stack.depth == 0 && (set.contains(ttype) || dt.isPanicStopAnchor(ttype))) {
				break;
			}
			stack.step(ttype, dt);
			recognizer.consume();
			ttype = input.LA(1);
		}
	}

	@Override
	public void reset(Parser recognizer) {
		super.reset(recognizer);
		nextTokensInputIndex = -1;
		lastReportedErrorIndex = Integer.MIN_VALUE / 2;
	}

	@Override
	protected void endErrorCondition(Parser recognizer) {
		super.endErrorCondition(recognizer);
		nextTokensInputIndex = -1;
	}

	void onLatchNextTokens(@NotNull Parser recognizer) {
		TokenStream in = recognizer._input;
		nextTokensInputIndex = in != null ? in.index() : -1;
	}

	final void clearResilientNextTokensContext() {
		if (nextTokensContext != null) {
			nextTokensContext = null;
			nextTokensState = ATNState.INVALID_STATE_NUMBER;
			nextTokensInputIndex = -1;
		}
	}

	final int syncResilientFast(Parser recognizer) throws RecognitionException {
		if (errorRecoveryMode) {
			return recognizer._input.LA(1);
		}
		TokenStream input = recognizer._input;
		int la = input.LA(1);
		ATN atn = recognizer.getATN();
		ATNStaticSummary summary = atn != null ? atn.getStaticSummary() : null;
		if (summary != null) {
			int state = recognizer.getState();
			int probe = summary.probeStateSync(state, la);
			if (probe > 0) {
				if (nextTokensContext != null) {
					nextTokensContext = null;
					nextTokensState = ATNState.INVALID_STATE_NUMBER;
					nextTokensInputIndex = -1;
				}
				return la;
			}
			if (probe == 0) {
				if (nextTokensContext == null) {
					nextTokensContext = recognizer.getContext();
					nextTokensState = state;
					nextTokensInputIndex = input.index();
				}
				return la;
			}
		}
		this.sync(recognizer);
		return input.LA(1);
	}

	@Override
	public void sync(Parser recognizer) throws RecognitionException {
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		ATN atn = recognizer.getATN();
		TokenStream input = recognizer._input;
		if (atn != null && input != null) {
			ATNStaticSummary summary = atn.getStaticSummary();
			if (summary != null) {
				int state = recognizer.getState();
				int probe = summary.probeStateSync(state, input.LA(1));
				if (probe > 0) {
					clearResilientNextTokensContext();
					return;
				}
				if (probe == 0) {
					if (nextTokensContext == null) {
						nextTokensContext = recognizer.getContext();
						nextTokensState = state;
						TokenStream in = recognizer.getInputStream();
						nextTokensInputIndex = in != null ? in.index() : -1;
					}
					return;
				}
			}
		}
		int missingSep = findMissingSeparatorOnSync(recognizer);
		if (missingSep != Token.INVALID_TYPE) {
			reportMissingSeparatorAndSync(recognizer, missingSep);
			return;
		}
		if (tryStarLoopEntryStay(recognizer)) {
			return;
		}
		boolean hadNextTokens = nextTokensContext != null;
		super.sync(recognizer);
		if (nextTokensContext == null) {
			nextTokensInputIndex = -1;
		}
		else if (!hadNextTokens) {
			TokenStream in = recognizer.getInputStream();
			nextTokensInputIndex = in != null ? in.index() : -1;
		}
	}

	private boolean tryStarLoopEntryStay(@NotNull Parser recognizer) {
		ATN atn = recognizer.getATN();
		if (atn == null) {
			return false;
		}
		int state = recognizer.getState();
		if (state < 0 || state >= atn.states.size()) {
			return false;
		}
		ATNState s = atn.states.get(state);
		if (!(s instanceof StarLoopEntryState) || ((StarLoopEntryState) s).precedenceRuleDecision) {
			return false;
		}
		int la = recognizer.getInputStream().LA(1);
		IntervalSet next = atn.nextTokens(s);
		if (next.contains(la) || next.contains(Token.EPSILON)) {
			return false;
		}
		if (singleTokenDeletion(recognizer) != null) {
			return true;
		}
		reportUnwantedToken(recognizer);
		IntervalSet expecting = recognizer.getExpectedTokens();
		IntervalSet stayOrExit = expecting.or(getErrorRecoverySet(recognizer));
		consumeUntil(recognizer, stayOrExit);
		return true;
	}

	final int findMissingSeparatorOnSync(@NotNull Parser recognizer) {
		if (inErrorRecoveryMode(recognizer)) {
			return Token.INVALID_TYPE;
		}
		ATN atn = recognizer.getInterpreter().atn;
		int state = recognizer.getState();
		if (state < 0 || state >= atn.states.size()) {
			return Token.INVALID_TYPE;
		}
		ATNState s = atn.states.get(state);
		if (s == null || s.getStateType() != ATNState.STAR_LOOP_BACK) {
			return Token.INVALID_TYPE;
		}
		int la = recognizer.getInputStream().LA(1);
		IntervalSet next = atn.nextTokens(s);
		if (next.contains(la) || next.contains(Token.EPSILON)) {
			return Token.INVALID_TYPE;
		}
		return ParserDiagnostics.detectMissingSeparator(recognizer, s);
	}

	final void reportMissingSeparatorAndSync(@NotNull Parser recognizer, int sepTokenType) {
		beginErrorCondition(recognizer);
		if (!shouldSuppressByDistance(recognizer)) {
			Token t = recognizer.getCurrentToken();
			IntervalSet sepSet = IntervalSet.of(sepTokenType);
			String custom = formatWithCatalog(recognizer, recognizer.getState(),
				ErrorMessageContext.SiteKind.MISSING_SEP, sepTokenType, t, sepSet);
			String msg = custom != null
				? custom
				: "missing " + recognizer.getVocabulary().getDisplayName(sepTokenType)
					+ " before " + getTokenErrorDisplay(t);
			notifyAndTrack(recognizer, t, msg, null);
		}
		IntervalSet expecting = recognizer.getExpectedTokens();
		IntervalSet whatFollowsLoopIterationOrRule = expecting.or(getErrorRecoverySet(recognizer));
		consumeUntil(recognizer, whatFollowsLoopIterationOrRule);
	}

	@Override
	protected void reportNoViableAlternative(@NotNull Parser recognizer, @NotNull NoViableAltException e) {
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		IntervalSet expected = ParserDiagnostics.getExpectedContinuationTokens(e);
		int state = e.getOffendingState() != ATNState.INVALID_STATE_NUMBER
			? e.getOffendingState() : recognizer.getState();
		Token offending = e.getOffendingToken(recognizer);
		String custom = formatWithCatalog(recognizer, state,
			ErrorMessageContext.SiteKind.NO_VIABLE_ALT, firstExpected(expected), offending, expected);
		if (custom != null) {
			notifyAndTrack(recognizer, offending, custom, e);
			return;
		}
		TokenStream tokens = recognizer.getInputStream();
		String input;
		if (tokens != null) {
			if (e.getStartToken().getType() == Token.EOF) {
				input = "<EOF>";
			}
			else {
				input = tokens.getText(e.getStartToken(), e.getOffendingToken());
			}
		}
		else {
			input = "<unknown input>";
		}
		StringBuilder msg = new StringBuilder();
		msg.append("no viable alternative at input ").append(escapeWSAndQuote(input));
		if (expected != null && !expected.isNil()) {
			String formatted = condenseExpectedRules
				? ParserDiagnostics.formatExpectedSummary(recognizer, expected)
				: expected.toString(recognizer.getVocabulary());
			msg.append(" expecting ").append(formatted);
		}
		notifyAndTrack(recognizer, offending, msg.toString(), e);
	}

	@Override
	protected void reportInputMismatch(@NotNull Parser recognizer, @NotNull InputMismatchException e) {
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		int missingSep = detectMissingSeparatorForMismatch(recognizer, e);
		Token offending = e.getOffendingToken(recognizer);
		if (missingSep != Token.INVALID_TYPE) {
			int stateNum = resolveMismatchState(recognizer, e);
			String custom = formatWithCatalog(recognizer, stateNum,
				ErrorMessageContext.SiteKind.MISSING_SEP, missingSep, offending, IntervalSet.of(missingSep));
			String msg = custom != null
				? custom
				: "missing " + recognizer.getVocabulary().getDisplayName(missingSep)
					+ " before " + getTokenErrorDisplay(offending);
			notifyAndTrack(recognizer, offending, msg, e);
			return;
		}
		if (messageCatalog != null) {
			IntervalSet expected = e.getExpectedTokens();
			int stateNum = resolveMismatchState(recognizer, e);
			String custom = formatWithCatalog(recognizer, stateNum,
				ErrorMessageContext.SiteKind.MATCH, firstExpected(expected), offending, expected);
			if (custom != null) {
				notifyAndTrack(recognizer, offending, custom, e);
				return;
			}
		}
		recordReportedErrorIndex(recognizer);
		super.reportInputMismatch(recognizer, e);
	}

	@Override
	protected void reportFailedPredicate(@NotNull Parser recognizer, @NotNull FailedPredicateException e) {
		if (shouldSuppressByDistance(recognizer)) {
			return;
		}
		if (messageCatalog != null) {
			int state = e.getOffendingState() != ATNState.INVALID_STATE_NUMBER
				? e.getOffendingState() : recognizer.getState();
			Token offending = e.getOffendingToken(recognizer);
			String custom = formatWithCatalog(recognizer, state,
				ErrorMessageContext.SiteKind.PREDICATE, Token.INVALID_TYPE, offending, e.getExpectedTokens());
			if (custom != null) {
				notifyAndTrack(recognizer, offending, custom, e);
				return;
			}
		}
		recordReportedErrorIndex(recognizer);
		super.reportFailedPredicate(recognizer, e);
	}

	@Nullable
	final String formatWithCatalog(@NotNull Parser recognizer,
								   int stateNumber,
								   @NotNull ErrorMessageContext.SiteKind siteKind,
								   int expectedTokenType,
								   @Nullable Token offending,
								   @Nullable IntervalSet expectedTokens)
	{
		ErrorMessageCatalog catalog = this.messageCatalog;
		if (catalog == null) {
			return null;
		}
		RuleContext ctx = recognizer._ctx;
		int ruleIdx = ctx != null ? ctx.getRuleIndex() : -1;
		if (ruleIdx < 0) {
			ATN atn = recognizer.getATN();
			if (atn != null && stateNumber >= 0 && stateNumber < atn.states.size() && atn.states.get(stateNumber) != null) {
				ruleIdx = atn.states.get(stateNumber).ruleIndex;
			}
		}
		int altNum = ctx != null ? ctx.getAltNumber() : 0;
		int callerIdx = (ctx != null && ctx.parent != null) ? ctx.parent.getRuleIndex() : -1;
		int offType = offending != null ? offending.getType() : Token.INVALID_TYPE;
		Token prev = null;
		TokenStream in = recognizer.getInputStream();
		if (in != null) {
			try {
				prev = in.LT(-1);
			}
			catch (UnsupportedOperationException | IndexOutOfBoundsException ignored) {
				// UnbufferedTokenStream or start-of-stream cannot look behind
				prev = null;
			}
		}
		ErrorMessageContext emCtx = new ErrorMessageContext(
			recognizer, ruleIdx, altNum, callerIdx, stateNumber, siteKind,
			expectedTokenType, offType, expectedTokens, prev, offending);
		return catalog.format(emCtx);
	}

	final boolean shouldSuppressByDistance(@NotNull Parser recognizer) {
		if (minErrorDistance <= 0) {
			return false;
		}
		TokenStream in = recognizer.getInputStream();
		if (in == null) {
			return false;
		}
		int idx = in.index();
		return idx - lastReportedErrorIndex < minErrorDistance;
	}

	final void recordReportedErrorIndex(@NotNull Parser recognizer) {
		TokenStream in = recognizer.getInputStream();
		if (in != null) {
			lastReportedErrorIndex = in.index();
		}
	}

	final void notifyAndTrack(@NotNull Parser recognizer,
							  @Nullable Token offending,
							  @NotNull String msg,
							  @Nullable RecognitionException e)
	{
		recordReportedErrorIndex(recognizer);
		if (e != null) {
			notifyErrorListeners(recognizer, msg, e);
		}
		else {
			recognizer.notifyErrorListeners(offending, msg, null);
		}
	}

	static int firstExpected(@Nullable IntervalSet expected) {
		return (expected != null && !expected.isNil()) ? expected.getMinElement() : Token.INVALID_TYPE;
	}

	private int detectMissingSeparatorForMismatch(@NotNull Parser recognizer, @NotNull InputMismatchException e) {
		ATN atn = recognizer.getATN();
		if (atn == null) {
			return Token.INVALID_TYPE;
		}
		int stateNum = resolveMismatchState(recognizer, e);
		if (stateNum < 0 || stateNum >= atn.states.size()) {
			return Token.INVALID_TYPE;
		}
		ATNState s = atn.states.get(stateNum);
		if (s == null || (s.getStateType() != ATNState.STAR_LOOP_ENTRY && s.getStateType() != ATNState.STAR_LOOP_BACK)) {
			return Token.INVALID_TYPE;
		}
		return ParserDiagnostics.detectMissingSeparator(recognizer, s);
	}

	private int resolveMismatchState(@NotNull Parser recognizer, @NotNull InputMismatchException e) {
		TokenStream input = recognizer.getInputStream();
		if (nextTokensContext != null && nextTokensState != ATNState.INVALID_STATE_NUMBER) {
			if (input != null && input.index() == nextTokensInputIndex) {
				return nextTokensState;
			}
			return recognizer.getState();
		}
		int offending = e.getOffendingState();
		return offending != ATNState.INVALID_STATE_NUMBER ? offending : recognizer.getState();
	}

	static boolean hasUnclosedOpenerOnStack(@Nullable RuleContext ctx, int openerType, int closerType) {
		RuleContext cur = ctx;
		while (cur != null) {
			if (cur instanceof ParserRuleContext && hasUnclosedTokenPair((ParserRuleContext) cur, openerType, closerType)) {
				return true;
			}
			cur = cur.parent;
		}
		return false;
	}

	/**
	 * Collects a compact bitmask of all closing delimiter token types that currently
	 * have an unclosed matching opener on {@code ctx}'s active frame spine.
	 */
	@Nullable
	static long[] collectUnclosedCloserBits(@Nullable RuleContext ctx, @NotNull DelimiterRecoveryTable dt) {
		int maxTok = dt.getMaxTokenType();
		if (ctx == null || maxTok <= 0) {
			return null;
		}
		long[] bits = null;
		CloserStack stack = new CloserStack();
		RuleContext cur = ctx;
		while (cur != null) {
			if (cur instanceof ParserRuleContext) {
				stack.depth = 0;
				collectUnclosedClosersInFrame((ParserRuleContext) cur, dt, stack);
				for (int j = 0; j < stack.depth; j++) {
					int closer = stack.expectedClosers[j];
					if (closer >= Token.MIN_USER_TOKEN_TYPE && closer <= maxTok) {
						if (bits == null) {
							bits = new long[((maxTok + 1) >>> 6) + 1];
						}
						bits[closer >>> 6] |= 1L << closer;
					}
				}
			}
			cur = cur.parent;
		}
		return bits;
	}

	private static final class CloserStack {
		int[] expectedClosers;
		int depth;

		void step(int ttype, @NotNull DelimiterRecoveryTable dt) {
			if (dt.isOpener(ttype)) {
				if (expectedClosers == null) {
					expectedClosers = new int[8];
				}
				else if (depth == expectedClosers.length) {
					expectedClosers = Arrays.copyOf(expectedClosers, depth << 1);
				}
				expectedClosers[depth++] = dt.matchingCloser(ttype);
			}
			else if (depth > 0 && dt.isCloser(ttype) && expectedClosers[depth - 1] == ttype) {
				depth--;
			}
		}
	}

	private static void collectUnclosedClosersInFrame(@NotNull ParserRuleContext ctx,
													  @NotNull DelimiterRecoveryTable dt,
													  @NotNull CloserStack stack)
	{
		List<ParseTree> children = ctx.children;
		if (children == null || children.isEmpty()) {
			return;
		}
		int n = children.size();
		SmallChildList scl = children instanceof SmallChildList ? (SmallChildList) children : null;
		for (int i = 0; i < n; i++) {
			Object raw = scl != null ? scl.rawGet(i, n) : children.get(i);
			int ttype = extractRawTokenType(raw);
			if (ttype != Token.INVALID_TYPE) {
				stack.step(ttype, dt);
			}
			else if (raw instanceof ParserRuleContext) {
				scanSubruleFull((ParserRuleContext) raw, stack, dt);
			}
		}
	}

	private static void scanSubruleFull(@NotNull ParserRuleContext sub,
										@NotNull CloserStack stack,
										@NotNull DelimiterRecoveryTable dt)
	{
		List<ParseTree> children = sub.children;
		if (children == null || children.isEmpty()) {
			return;
		}
		int n = children.size();
		if (n > MAX_SUBRULE_SCAN_CHILDREN) {
			// Scan balanced subrule locally from index 0 only up to a safe bound;
			// never slice away its opening delimiter and feed a trailing closer into parent.
			if (n > 64) {
				return;
			}
		}
		SmallChildList scl = children instanceof SmallChildList ? (SmallChildList) children : null;
		for (int i = 0; i < n; i++) {
			int ttype = extractRawTokenType(scl != null ? scl.rawGet(i, n) : children.get(i));
			if (ttype != Token.INVALID_TYPE) {
				stack.step(ttype, dt);
			}
		}
	}

	private static boolean hasUnclosedTokenPair(@NotNull ParserRuleContext ctx, int openerType, int closerType) {
		List<ParseTree> children = ctx.children;
		if (children == null || children.isEmpty()) {
			return false;
		}
		int balance = 0;
		int n = children.size();
		SmallChildList scl = children instanceof SmallChildList ? (SmallChildList) children : null;
		for (int i = 0; i < n; i++) {
			Object raw = scl != null ? scl.rawGet(i, n) : children.get(i);
			int ttype = extractRawTokenType(raw);
			if (ttype == openerType) {
				balance++;
			}
			else if (ttype == closerType && balance > 0) {
				balance--;
			}
			else if (raw instanceof ParserRuleContext) {
				balance = scanSubrulePairBalance((ParserRuleContext) raw, openerType, closerType, balance);
			}
		}
		return balance > 0;
	}

	private static int scanSubrulePairBalance(@NotNull ParserRuleContext sub,
											  int openerType,
											  int closerType,
											  int balance)
	{
		List<ParseTree> children = sub.children;
		if (children == null || children.isEmpty()) {
			return balance;
		}
		int n = children.size();
		if (n > 64) {
			return balance;
		}
		SmallChildList scl = children instanceof SmallChildList ? (SmallChildList) children : null;
		for (int i = 0; i < n; i++) {
			int ttype = extractRawTokenType(scl != null ? scl.rawGet(i, n) : children.get(i));
			if (ttype == openerType) {
				balance++;
			}
			else if (ttype == closerType && balance > 0) {
				balance--;
			}
		}
		return balance;
	}

	private static int extractRawTokenType(@Nullable Object raw) {
		if (raw instanceof Token) {
			return ((Token) raw).getType();
		}
		if (raw instanceof TerminalNode) {
			Token sym = ((TerminalNode) raw).getSymbol();
			return sym != null ? sym.getType() : Token.INVALID_TYPE;
		}
		return Token.INVALID_TYPE;
	}
}
