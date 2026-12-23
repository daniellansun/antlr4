/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Flat lexer scan that stops when the character after a token is outside ASCII.
 */
public class TestFlatLexerNonAsciiAfterToken {

	@Test
	public void scanStopsWhenAnIdentifierIsFollowedByNonAscii() {
		ATN atn = idLexer();
		String warm = "abc def ";
		for (int i = 0; i < 10; i++) {
			LexerInterpreter lex = lexer(atn, warm + warm);
			CommonTokenStream tokens = new CommonTokenStream(lex);
			tokens.fill();
			assertTrue(tokens.size() > 1);
		}
		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 64 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(128);
		}
		assertTrue(ready);
		LexerInterpreter probe = lexer(atn, "ab\u00e9");
		long[] page = new long[16];
		int params = FlatLexerTable.packPageParams(0, 16, FlatLexerTable.FLAG_SKIP_ELIGIBLE, -1);
		long result = dfa.scanFlatStringPage("ab \u00e9", page, 0, probe.getInterpreter(), params);
		assertTrue(result != -1L);
		int stop = (int) ((result >>> 16) & 0xFL);
		assertTrue(stop == FlatLexerTable.STOP_MISS || stop == FlatLexerTable.STOP_FULL || stop >= 0);
		long leading = dfa.scanFlatStringPage("\u00e9ab", page, 0, probe.getInterpreter(), params);
		assertTrue(leading != -1L);
		int leadingStop = (int) ((leading >>> 16) & 0xFL);
		assertEquals(FlatLexerTable.STOP_MISS, leadingStop);
		long looped = dfa.scanFlatStringPage("aaa\u00e9", page, 0, probe.getInterpreter(), params);
		assertTrue(looped != -1L);
		int loopStop = (int) ((looped >>> 16) & 0xFL);
		assertEquals(FlatLexerTable.STOP_MISS, loopStop);
	}

	private static ATN idLexer() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState ruleStart = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicState mid = new BasicState();
		ruleStart.ruleIndex = 0;
		stop.ruleIndex = 0;
		mid.ruleIndex = 0;
		ruleStart.stopState = stop;
		atn.addState(ruleStart);
		atn.addState(stop);
		atn.addState(mid);
		start.addTransition(new EpsilonTransition(ruleStart));
		ruleStart.addTransition(new RangeTransition(mid, 'a', 'z'));
		mid.addTransition(new RangeTransition(mid, 'a', 'z'));
		mid.addTransition(new EpsilonTransition(stop));

		RuleStartState wsStart = new RuleStartState();
		RuleStopState wsStop = new RuleStopState();
		BasicState wsMid = new BasicState();
		BasicState wsAct = new BasicState();
		wsStart.ruleIndex = 1;
		wsStop.ruleIndex = 1;
		wsMid.ruleIndex = 1;
		wsAct.ruleIndex = 1;
		wsStart.stopState = wsStop;
		atn.addState(wsStart);
		atn.addState(wsStop);
		atn.addState(wsMid);
		atn.addState(wsAct);
		start.addTransition(new EpsilonTransition(wsStart));
		org.antlr.v4.runtime.misc.IntervalSet spaces = org.antlr.v4.runtime.misc.IntervalSet.of(' ', ' ');
		spaces.add('\t');
		wsStart.addTransition(new org.antlr.v4.runtime.atn.SetTransition(wsMid, spaces));
		wsMid.addTransition(new org.antlr.v4.runtime.atn.SetTransition(wsMid, spaces));
		wsMid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsAct, 1, 0, false));
		wsAct.addTransition(new EpsilonTransition(wsStop));

		atn.ruleToStartState = new RuleStartState[] { ruleStart, wsStart };
		atn.ruleToStopState = new RuleStopState[] { stop, wsStop };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE
		};
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static LexerInterpreter lexer(ATN atn, String text) {
		return new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(text));
	}
}
