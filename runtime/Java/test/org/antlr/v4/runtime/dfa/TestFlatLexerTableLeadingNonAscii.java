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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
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
 * Flat lexer scans that stop when the next character is outside ASCII.
 */
public class TestFlatLexerTableLeadingNonAscii {

	@Test
	public void scanStopsOnALeadingNonAsciiCharacter() {
		ATN atn = buildIdLexer();
		String warm = "abc def ";
		for (int i = 0; i < 8; i++) {
			LexerInterpreter lex = new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
				Arrays.asList("ID"), Collections.<String>emptyList(),
				Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(warm + warm));
			CommonTokenStream tokens = new CommonTokenStream(lex);
			tokens.fill();
			assertTrue(tokens.size() > 1);
		}
		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 64 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(64);
		}
		LexerInterpreter probe = new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString("\u00e9abc"));
		if (ready) {
			LexerATNSimulator sim = probe.getInterpreter();
			long[] page = new long[16];
			int params = FlatLexerTable.packPageParams(0, 16, 0, -1);
			long result = dfa.scanFlatStringPage("\u00e9abc", page, 0, sim, params);
			assertTrue(result != -1L);
			assertEquals(FlatLexerTable.STOP_MISS, (int) ((result >>> 16) & 0xFL));
		}
		else {
			assertEquals(-1L, dfa.scanFlatStringPage("abc", new long[16], 0, probe.getInterpreter(),
				FlatLexerTable.packPageParams(0, 16, 0, -1)));
		}
	}

	private static ATN buildIdLexer() {
		ATN atn = new ATN(ATNType.LEXER, 1);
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
		atn.addState(mid);
		atn.addState(stop);
		start.addTransition(new EpsilonTransition(ruleStart));
		ruleStart.addTransition(new RangeTransition(mid, 'a', 'z'));
		mid.addTransition(new RangeTransition(mid, 'a', 'z'));
		mid.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { ruleStart };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}
}
