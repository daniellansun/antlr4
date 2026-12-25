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
import org.antlr.v4.runtime.misc.Tuple;

/**
 * Package-private cold error-recovery helpers extracted from
 * {@link DefaultErrorStrategy} to keep {@code DefaultErrorStrategy} well below
 * the 1,000-LOC maintainability ceiling while preserving every {@code public}
 * and {@code protected} override hook.
 */
final class DefaultErrorStrategySupport {

	private DefaultErrorStrategySupport() {
	}

	static void recover(@NotNull DefaultErrorStrategy strategy,
						@NotNull Parser recognizer,
						boolean isBaseStrategy)
	{
		TokenStream input = recognizer.getInputStream();
		int state = recognizer.getState();
		if (strategy.lastErrorIndex == input.index()
			&& strategy.lastErrorStates != null
			&& strategy.lastErrorStates.contains(state)) {
			// Failsafe: avoid infinite loop when LT(1) is already in the recovery set.
			recognizer.consume();
		}
		strategy.lastErrorIndex = input.index();
		if (strategy.lastErrorStates == null) {
			strategy.lastErrorStates = new IntervalSet();
		}
		strategy.lastErrorStates.add(state);
		if (isBaseStrategy
			&& ParserDiagnostics.consumeUntilRecoveryBits(
				recognizer, input, recognizer.getInterpreter().atn,
				recognizer._ctx, ATNState.INVALID_STATE_NUMBER, strategy)) {
			return;
		}
		IntervalSet followSet = strategy.getErrorRecoverySet(recognizer);
		strategy.consumeUntil(recognizer, followSet);
	}

	@NotNull
	static Token getMissingSymbol(@NotNull DefaultErrorStrategy strategy,
								  @NotNull Parser recognizer)
	{
		Token currentSymbol = recognizer.getCurrentToken();
		IntervalSet expecting = strategy.getExpectedTokens(recognizer);
		int expectedTokenType = Token.INVALID_TYPE;
		if (!expecting.isNil()) {
			expectedTokenType = expecting.getMinElement();
		}
		String tokenText = expectedTokenType == Token.EOF
			? "<missing EOF>"
			: "<missing " + recognizer.getVocabulary().getDisplayName(expectedTokenType) + ">";
		Token current = currentSymbol;
		Token lookback = recognizer.getInputStream().LT(-1);
		if (current.getType() == Token.EOF && lookback != null) {
			current = lookback;
		}
		return strategy.constructToken(
			recognizer.getInputStream().getTokenSource(), expectedTokenType, tokenText, current);
	}

	static Token constructToken(TokenSource tokenSource,
								int expectedTokenType,
								String tokenText,
								Token current)
	{
		TokenFactory factory = tokenSource != null ? tokenSource.getTokenFactory() : CommonTokenFactory.DEFAULT;
		CharStream inputStream = null;
		int line = 0;
		int charPositionInLine = -1;
		if (current != null) {
			TokenSource currentSource = current.getTokenSource();
			if (currentSource != null) {
				inputStream = currentSource.getInputStream();
			}
			else if (tokenSource != null) {
				inputStream = tokenSource.getInputStream();
			}
			line = current.getLine();
			charPositionInLine = current.getCharPositionInLine();
		}
		else if (tokenSource != null) {
			inputStream = tokenSource.getInputStream();
		}
		return factory.create(
			Tuple.create(tokenSource, inputStream), expectedTokenType, tokenText,
			Token.DEFAULT_CHANNEL, -1, -1, line, charPositionInLine);
	}

	@NotNull
	static IntervalSet getErrorRecoverySet(@NotNull DefaultErrorStrategy strategy,
										   @NotNull Parser recognizer)
	{
		ATN atn = recognizer.getInterpreter().atn;
		RuleContext ctx = recognizer._ctx;
		IntervalSet recoverSet = new IntervalSet();
		int numStates = atn.states.size();
		while (ctx != null) {
			int stopToken = strategy.findRecoveryStopToken(recognizer, ctx);
			if (stopToken != Token.INVALID_TYPE) {
				recoverSet.add(stopToken);
				break;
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
}
