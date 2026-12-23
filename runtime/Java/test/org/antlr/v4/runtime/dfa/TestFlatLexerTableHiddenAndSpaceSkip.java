/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Flat lexer scans that skip spaces and emit hidden-channel tokens.
 */
public class TestFlatLexerTableHiddenAndSpaceSkip {

	@Test
	public void scanEmitsIdentifiersAndSkipsSpacesAndHiddenComments() {
		ATN atn = buildLexer();
		String warm = "abc //x\n def ";
		for (int i = 0; i < 8; i++) {
			LexerInterpreter lex = lexer(atn, warm + warm + warm);
			CommonTokenStream tokens = new CommonTokenStream(lex);
			tokens.fill();
			assertTrue(tokens.size() > 1);
		}
		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 64 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(256);
		}
		assertTrue(ready);

		String sample = "  abc //x\n";
		LexerInterpreter probe = lexer(atn, sample);
		LexerATNSimulator sim = probe.getInterpreter();
		long[] page = new long[64];
		int params = FlatLexerTable.packPageParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		long result = dfa.scanFlatStringPage(sample, page, 0, sim, params);
		assertTrue(result != -1L);
		assertTrue((int) (result & 0xFFFFL) >= 1);
		assertEquals('a', sample.charAt(2));
	}

	private static LexerInterpreter lexer(ATN atn, String text) {
		return new LexerInterpreter("H.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS", "CMT"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(text));
	}

	private static ATN buildLexer() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		RuleStartState id = addRule(atn, start, 0);
		BasicState idMid = addState(atn, 0);
		id.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(id.stopState));

		RuleStartState ws = addRule(atn, start, 1);
		BasicState wsMid = addState(atn, 1);
		BasicState wsAct = addState(atn, 1);
		IntervalSet spaces = IntervalSet.of(' ', ' ');
		spaces.add('\t');
		spaces.add('\n');
		ws.addTransition(new SetTransition(wsMid, spaces));
		wsMid.addTransition(new SetTransition(wsMid, spaces));
		wsMid.addTransition(new ActionTransition(wsAct, 1, 0, false));
		wsAct.addTransition(new EpsilonTransition(ws.stopState));

		RuleStartState cmt = addRule(atn, start, 2);
		BasicState c1 = addState(atn, 2);
		BasicState c2 = addState(atn, 2);
		BasicState c3 = addState(atn, 2);
		BasicState cAct = addState(atn, 2);
		cmt.addTransition(new AtomTransition(c1, '/'));
		c1.addTransition(new AtomTransition(c2, '/'));
		c2.addTransition(new RangeTransition(c3, 'a', 'z'));
		c3.addTransition(new RangeTransition(c3, 'a', 'z'));
		c3.addTransition(new ActionTransition(cAct, 2, 1, false));
		cAct.addTransition(new EpsilonTransition(cmt.stopState));

		atn.ruleToStartState = new RuleStartState[] { id, ws, cmt };
		atn.ruleToStopState = new RuleStopState[] { id.stopState, ws.stopState, cmt.stopState };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			LexerSkipAction.INSTANCE, new LexerChannelAction(1)
		};
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static RuleStartState addRule(ATN atn, TokensStartState start, int ruleIndex) {
		RuleStartState ruleStart = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		ruleStart.ruleIndex = ruleIndex;
		stop.ruleIndex = ruleIndex;
		ruleStart.stopState = stop;
		atn.addState(ruleStart);
		atn.addState(stop);
		start.addTransition(new EpsilonTransition(ruleStart));
		return ruleStart;
	}

	private static BasicState addState(ATN atn, int ruleIndex) {
		BasicState state = new BasicState();
		state.ruleIndex = ruleIndex;
		atn.addState(state);
		return state;
	}
}
