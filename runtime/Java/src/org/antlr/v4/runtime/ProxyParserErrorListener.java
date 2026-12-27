/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.dfa.DFA;

import java.util.BitSet;
import java.util.Collection;

/**
 * Forwards parser error-listener calls to delegates that implement
 * {@link ParserErrorListener}. Other delegates are skipped.
 *
 * @author Sam Harwell
 */
public class ProxyParserErrorListener extends ProxyErrorListener<Token> implements ParserErrorListener {
	/**
	 * Creates a listener that forwards to {@code delegates}.
	 *
	 * @param delegates listeners passed to {@link ProxyErrorListener}
	 */
	public ProxyParserErrorListener(Collection<? extends ANTLRErrorListener<? super Token>> delegates) {
		super(delegates);
	}

	/**
	 * Forwards the ambiguity to each delegate that implements {@link ParserErrorListener}.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that found the ambiguity
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param exact whether {@code ambigAlts} is the exact ambiguous set
	 * @param ambigAlts ambiguous alternatives
	 * @param configs configuration set at the ambiguity
	 */
	@Override
	public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex, boolean exact, BitSet ambigAlts, ATNConfigSet configs) {
		for (ANTLRErrorListener<? super Token> listener : getDelegates()) {
			if (!(listener instanceof ParserErrorListener)) {
				continue;
			}

			ParserErrorListener parserErrorListener = (ParserErrorListener)listener;
			parserErrorListener.reportAmbiguity(recognizer, dfa, startIndex, stopIndex, exact, ambigAlts, configs);
		}
	}

	/**
	 * Forwards the full-context attempt to each delegate that implements
	 * {@link ParserErrorListener}.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that is falling back to full context
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param conflictingAlts alternatives that conflicted
	 * @param conflictState simulator state at the conflict
	 */
	@Override
	public void reportAttemptingFullContext(Parser recognizer, DFA dfa, int startIndex, int stopIndex, BitSet conflictingAlts, SimulatorState conflictState) {
		for (ANTLRErrorListener<? super Token> listener : getDelegates()) {
			if (!(listener instanceof ParserErrorListener)) {
				continue;
			}

			ParserErrorListener parserErrorListener = (ParserErrorListener)listener;
			parserErrorListener.reportAttemptingFullContext(recognizer, dfa, startIndex, stopIndex, conflictingAlts, conflictState);
		}
	}

	/**
	 * Forwards the context sensitivity to each delegate that implements
	 * {@link ParserErrorListener}.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that resolved a context-sensitive decision
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param prediction alternative chosen by full-context prediction
	 * @param acceptState simulator state that accepted {@code prediction}
	 */
	@Override
	public void reportContextSensitivity(Parser recognizer, DFA dfa, int startIndex, int stopIndex, int prediction, SimulatorState acceptState) {
		for (ANTLRErrorListener<? super Token> listener : getDelegates()) {
			if (!(listener instanceof ParserErrorListener)) {
				continue;
			}

			ParserErrorListener parserErrorListener = (ParserErrorListener)listener;
			parserErrorListener.reportContextSensitivity(recognizer, dfa, startIndex, stopIndex, prediction, acceptState);
		}
	}
}
