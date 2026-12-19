/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.Arrays;

/**
 * Opt-in error recovery strategy extending {@link DefaultErrorStrategy}.
 * {@link Parser} still constructs {@link DefaultErrorStrategy} by default, and
 * observable {@link DefaultErrorStrategy} recovery is unchanged.
 *
 * <p>Six targeted overrides address common recovery cascades and diagnostics:</p>
 * <ol>
 *   <li><strong>Structural-anchor and unclosed-closer protection in
 *       {@link #singleTokenDeletion}:</strong> refuses to delete {@code LA(1)}
 *       when it is a closing delimiter (<code>')'</code>, <code>'}'</code>,
 *       <code>']'</code>) with an unclosed matching opener directly on an active
 *       {@link ParserRuleContext} frame, or when it is in the fixed literal
 *       anchor set ({@code ;}, {@code then}, {@code else}, {@code elif},
 *       {@code elsif}, {@code elseif}, {@code end}, {@code catch},
 *       {@code finally}, {@code do}, {@code fi}, {@code done}). Unmatched
 *       closing delimiters with no open opener on the stack are not
 *       unconditional anchors and may still be deleted once.</li>
 *   <li><strong>Delimiter-scoped {@link #getErrorRecoverySet}:</strong> stops
 *       unioning outer {@code FOLLOW} sets at the innermost enclosing frame
 *       whose direct terminal children contain an unclosed structural opener
 *       (<code>'('</code>, <code>'{'</code>, <code>'['</code>).</li>
 *   <li><strong>Top-frame-only balanced {@link #consumeUntil}:</strong> tracks
 *       nested {@code ()}, {@code {}}, and {@code []} depths during panic
 *       resynchronization and pops depth only when a closer matches the top
 *       expected closer (never searching outward or altering depth on a
 *       mismatched closer).</li>
 *   <li><strong>Optional rule-condensed diagnostics:</strong> when constructed
 *       with {@code condenseExpectedRules = true}, collapses expected token sets
 *       that cover a rule's {@code FIRST} set into rule names via
 *       {@code ParserDiagnostics.formatExpectedSummary}.</li>
 *   <li><strong>Continuation-token {@link #reportNoViableAlternative}
 *       diagnostics ({@code @since 4.13.2.24}):</strong> appends expected
 *       continuations computed from static {@code 0xFF} certificates or
 *       predicate-filtered dead-end ATN configurations.</li>
 *   <li><strong>ATN-inferred missing-separator diagnostics in {@link #sync}
 *       and {@link #reportInputMismatch} ({@code @since 4.13.2.24}):</strong>
 *       recognizes missing separators in greedy non-precedence {@code (SEP elem)*}
 *       loops and emits {@code "missing <SEP> before <tok>"}.</li>
 * </ol>
 *
 * <p><strong>Residual limitations:</strong> This strategy is not a port of the
 * labeled-PEG recovery algorithm of Medeiros &amp; Mascarenhas (ACM SAC 2018);
 * it uses a fixed literal anchor list and does not implement {@code stmtb}
 * loop-stay rules, labeled failures, or PEG recovery expressions. An opener
 * that exists only as a child of a subrule (rather than a direct terminal child
 * of the enclosing rule frame) is invisible to the frame scan, and a recovery
 * set that stops at an inner frame can still omit an outer {@code FOLLOW}
 * token.</p>
 *
 * @since 4.13.2.21
 */
public class ResilientErrorStrategy extends DefaultErrorStrategy {
	private final boolean condenseExpectedRules;
	private StructuralTokens cachedStructTokens;
	private Vocabulary cachedVocab;
	private int cachedMaxTok = -1;
	/** Token stream index recorded when {@link #nextTokensContext} latched during {@link #sync}. */
	private int nextTokensInputIndex = -1;

	/** Creates a {@code ResilientErrorStrategy} with standard token-level expected formatting. */
	public ResilientErrorStrategy() {
		this(false);
	}

	/**
	 * Creates a {@code ResilientErrorStrategy}.
	 *
	 * @param condenseExpectedRules if {@code true}, expected token lists covering
	 *                              a rule's {@code FIRST} set are condensed into
	 *                              rule names in error diagnostics
	 */
	public ResilientErrorStrategy(boolean condenseExpectedRules) {
		this.condenseExpectedRules = condenseExpectedRules;
	}

	/** Returns {@code true} if rule-level expected-set condensation is enabled. */
	public boolean isCondenseExpectedRules() {
		return condenseExpectedRules;
	}

	@NotNull
	private StructuralTokens structuralTokens(@NotNull Parser recognizer) {
		ATN atn = recognizer.getATN();
		Vocabulary vocab = recognizer.getVocabulary();
		int maxTok = atn != null ? Math.max(0, atn.maxTokenType) : 0;
		if (cachedVocab == vocab && cachedMaxTok == maxTok && cachedStructTokens != null) {
			return cachedStructTokens;
		}
		StructuralTokens tokens = StructuralTokens.getCached(vocab, maxTok);
		cachedStructTokens = tokens;
		cachedVocab = vocab;
		cachedMaxTok = maxTok;
		return tokens;
	}

	@Nullable
	@Override
	protected Token singleTokenDeletion(@NotNull Parser recognizer) {
		int la1 = recognizer.getInputStream().LA(1);
		StructuralTokens st = structuralTokens(recognizer);
		if (st.isCloser(la1)) {
			int opener = st.matchingOpener(la1);
			if (hasUnclosedOpenerOnStack(recognizer._ctx, opener, la1)) {
				return null;
			}
		}
		if (st.isAnchor(la1)) {
			return null;
		}
		return super.singleTokenDeletion(recognizer);
	}

	@NotNull
	@Override
	protected IntervalSet getErrorRecoverySet(@NotNull Parser recognizer) {
		ATN atn = recognizer.getInterpreter().atn;
		StructuralTokens st = structuralTokens(recognizer);
		RuleContext ctx = recognizer._ctx;
		IntervalSet recoverSet = new IntervalSet();
		int numStates = atn.states.size();
		while (ctx != null) {
			if (ctx instanceof ParserRuleContext) {
				int unclosedCloser = findUnclosedCloserInFrame((ParserRuleContext) ctx, st);
				if (unclosedCloser != Token.INVALID_TYPE) {
					recoverSet.add(unclosedCloser);
					break;
				}
			}
			if (ctx.invokingState < 0 || ctx.invokingState >= numStates) {
				break;
			}
			ATNState invokingState = atn.states.get(ctx.invokingState);
			if (invokingState == null || invokingState.getNumberOfTransitions() == 0) {
				break;
			}
			RuleTransition rt = (RuleTransition) invokingState.transition(0);
			if (rt.followState != null) {
				recoverSet.addAll(atn.nextTokens(rt.followState));
			}
			ctx = ctx.parent;
		}
		recoverSet.remove(Token.EPSILON);
		return recoverSet;
	}

	@Override
	protected void consumeUntil(@NotNull Parser recognizer, @NotNull IntervalSet set) {
		StructuralTokens st = structuralTokens(recognizer);
		TokenStream input = recognizer.getInputStream();
		int ttype = input.LA(1);
		int depth = 0;
		int[] openStack = null;
		while (ttype != Token.EOF) {
			if (depth == 0 && set.contains(ttype)) {
				break;
			}
			if (st.isOpener(ttype)) {
				if (openStack == null) {
					openStack = new int[8];
				}
				else if (depth == openStack.length) {
					int[] grown = new int[depth << 1];
					System.arraycopy(openStack, 0, grown, 0, depth);
					openStack = grown;
				}
				openStack[depth++] = st.matchingCloser(ttype);
			}
			else if (depth > 0 && st.isCloser(ttype)) {
				if (openStack[depth - 1] == ttype) {
					depth--;
				}
			}
			recognizer.consume();
			ttype = input.LA(1);
		}
	}

	@Override
	public void reset(Parser recognizer) {
		super.reset(recognizer);
		nextTokensInputIndex = -1;
	}

	@Override
	protected void endErrorCondition(Parser recognizer) {
		super.endErrorCondition(recognizer);
		nextTokensInputIndex = -1;
	}

	@Override
	public void sync(Parser recognizer) throws RecognitionException {
		int missingSep = findMissingSeparatorOnSync(recognizer);
		if (missingSep != Token.INVALID_TYPE) {
			reportMissingSeparatorAndSync(recognizer, missingSep);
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

	private int findMissingSeparatorOnSync(@NotNull Parser recognizer) {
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

	private void reportMissingSeparatorAndSync(@NotNull Parser recognizer, int sepTokenType) {
		beginErrorCondition(recognizer);
		Token t = recognizer.getCurrentToken();
		String msg = "missing " + recognizer.getVocabulary().getDisplayName(sepTokenType)
			+ " before " + getTokenErrorDisplay(t);
		recognizer.notifyErrorListeners(t, msg, null);
		IntervalSet expecting = recognizer.getExpectedTokens();
		IntervalSet whatFollowsLoopIterationOrRule = expecting.or(getErrorRecoverySet(recognizer));
		consumeUntil(recognizer, whatFollowsLoopIterationOrRule);
	}

	@Override
	protected void reportNoViableAlternative(@NotNull Parser recognizer, @NotNull NoViableAltException e) {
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
		IntervalSet expected = ParserDiagnostics.getExpectedContinuationTokens(e);
		if (expected != null && !expected.isNil()) {
			String formatted = condenseExpectedRules
				? ParserDiagnostics.formatExpectedSummary(recognizer, expected)
				: expected.toString(recognizer.getVocabulary());
			msg.append(" expecting ").append(formatted);
		}
		notifyErrorListeners(recognizer, msg.toString(), e);
	}

	@Override
	protected void reportInputMismatch(@NotNull Parser recognizer, @NotNull InputMismatchException e) {
		int missingSep = detectMissingSeparatorForMismatch(recognizer, e);
		if (missingSep != Token.INVALID_TYPE) {
			String msg = "missing " + recognizer.getVocabulary().getDisplayName(missingSep)
				+ " before " + getTokenErrorDisplay(e.getOffendingToken(recognizer));
			notifyErrorListeners(recognizer, msg, e);
			return;
		}
		if (!condenseExpectedRules) {
			super.reportInputMismatch(recognizer, e);
			return;
		}
		String expected = ParserDiagnostics.formatExpectedSummary(recognizer, e.getExpectedTokens());
		String msg = "mismatched input " + getTokenErrorDisplay(e.getOffendingToken(recognizer))
			+ " expecting " + expected;
		notifyErrorListeners(recognizer, msg, e);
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
			// Stale nextTokensState (stream advanced since epsilon-sync): ignore it
			// even though DefaultErrorStrategy.recoverInline copied it into e.getOffendingState().
			return recognizer.getState();
		}
		int offending = e.getOffendingState();
		return offending != ATNState.INVALID_STATE_NUMBER ? offending : recognizer.getState();
	}

	@Override
	protected void reportUnwantedToken(@NotNull Parser recognizer) {
		if (!condenseExpectedRules) {
			super.reportUnwantedToken(recognizer);
			return;
		}
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		Token t = recognizer.getCurrentToken();
		String expected = ParserDiagnostics.formatExpectedSummary(recognizer, getExpectedTokens(recognizer));
		String msg = "extraneous input " + getTokenErrorDisplay(t) + " expecting " + expected;
		recognizer.notifyErrorListeners(t, msg, null);
	}

	@Override
	protected void reportMissingToken(@NotNull Parser recognizer) {
		if (!condenseExpectedRules) {
			super.reportMissingToken(recognizer);
			return;
		}
		if (inErrorRecoveryMode(recognizer)) {
			return;
		}
		beginErrorCondition(recognizer);
		Token t = recognizer.getCurrentToken();
		String expected = ParserDiagnostics.formatExpectedSummary(recognizer, getExpectedTokens(recognizer));
		String msg = "missing " + expected + " at " + getTokenErrorDisplay(t);
		recognizer.notifyErrorListeners(t, msg, null);
	}

	private static boolean hasUnclosedOpenerOnStack(@Nullable RuleContext ctx, int openerType, int closerType) {
		RuleContext cur = ctx;
		while (cur != null) {
			if (cur instanceof ParserRuleContext && hasUnclosedTokenPair((ParserRuleContext) cur, openerType, closerType)) {
				return true;
			}
			cur = cur.parent;
		}
		return false;
	}

	private static int findUnclosedCloserInFrame(@NotNull ParserRuleContext ctx,
												 @NotNull StructuralTokens st)
	{
		if (ctx.children == null || ctx.children.isEmpty()) {
			return Token.INVALID_TYPE;
		}
		int[] expectedClosers = null;
		int depth = 0;
		for (int i = 0, n = ctx.getChildCount(); i < n; i++) {
			int ttype = directChildTokenType(ctx, i);
			if (st.isOpener(ttype)) {
				int closer = st.matchingCloser(ttype);
				if (expectedClosers == null) {
					expectedClosers = new int[8];
				}
				else if (depth == expectedClosers.length) {
					expectedClosers = Arrays.copyOf(expectedClosers, depth << 1);
				}
				expectedClosers[depth++] = closer;
			}
			else if (depth > 0 && st.isCloser(ttype) && expectedClosers[depth - 1] == ttype) {
				depth--;
			}
		}
		return depth > 0 ? expectedClosers[depth - 1] : Token.INVALID_TYPE;
	}

	private static boolean hasUnclosedTokenPair(@NotNull ParserRuleContext ctx, int openerType, int closerType) {
		int balance = 0;
		for (int i = 0, n = ctx.getChildCount(); i < n; i++) {
			int ttype = directChildTokenType(ctx, i);
			if (ttype == openerType) {
				balance++;
			}
			else if (ttype == closerType && balance > 0) {
				balance--;
			}
		}
		return balance > 0;
	}

	private static int directChildTokenType(@NotNull ParserRuleContext ctx, int index) {
		ParseTree child = ctx.getChild(index);
		if (child instanceof TerminalNode) {
			Token sym = ((TerminalNode) child).getSymbol();
			return sym != null ? sym.getType() : Token.INVALID_TYPE;
		}
		return Token.INVALID_TYPE;
	}
}
