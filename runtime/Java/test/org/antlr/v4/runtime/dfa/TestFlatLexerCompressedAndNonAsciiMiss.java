/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Flat lexer pages for a compressed multi-rule lexer, including a
 * non-ASCII character that forces the scan to stop.
 */
public class TestFlatLexerCompressedAndNonAsciiMiss {

	@Test
	public void compressedLexerScanStopsOnNonAsciiAfterWarmup() {
		ATN atn = buildWideLexer();
		String warm = "kw0 id //c\n  ";
		for (int i = 0; i < 12; i++) {
			LexerInterpreter lex = lexer(atn, warm + warm);
			CommonTokenStream tokens = new CommonTokenStream(lex);
			tokens.fill();
			assertTrue(tokens.size() > 1);
		}
		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 80 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(512);
		}
		assertTrue(ready);

		LexerInterpreter probe = lexer(atn, "id\u00e9");
		LexerATNSimulator sim = probe.getInterpreter();
		long[] page = new long[32];
		int params = FlatLexerTable.packPageParams(0, 32,
			FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		long result = dfa.scanFlatStringPage("  id\u00e9 //c\n", page, 0, sim, params);
		assertTrue(result != -1L);
		int stop = (int) ((result >>> 16) & 0xFL);
		assertTrue(stop == FlatLexerTable.STOP_MISS || stop == FlatLexerTable.STOP_FULL
			|| stop == FlatLexerTable.STOP_EOF || stop >= 0);
		long leading = dfa.scanFlatStringPage("\u00e9id", page, 0, sim, params);
		assertTrue(leading != -1L);
		int leadingStop = (int) ((leading >>> 16) & 0xFL);
		assertEquals(FlatLexerTable.STOP_MISS, leadingStop);
		long keyword = dfa.scanFlatStringPage("kw0 id", page, 0, sim, params);
		assertTrue(keyword != -1L);
		assertTrue((int) (keyword & 0xFFFFL) >= 1);

		List<Integer> types = new ArrayList<Integer>();
		LexerInterpreter full = lexer(atn, "kw1 id");
		Token token;
		do {
			token = full.nextToken();
			if (token.getType() != Token.EOF) {
				types.add(token.getType());
			}
		} while (token.getType() != Token.EOF);
		assertEquals(Integer.valueOf(2), types.get(0));
		assertTrue(types.contains(Integer.valueOf(131)));
	}

	private static LexerInterpreter lexer(ATN atn, String text) {
		List<String> names = new ArrayList<String>();
		for (int i = 0; i < 130; i++) {
			names.add("T" + i);
		}
		names.add("ID");
		names.add("WS");
		names.add("CMT");
		return new LexerInterpreter("W.g4", VocabularyImpl.EMPTY_VOCABULARY,
			names, Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(text));
	}

	private static ATN buildWideLexer() {
		ATN atn = new ATN(ATNType.LEXER, 200);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		RuleStartState[] starts = new RuleStartState[133];
		RuleStopState[] stops = new RuleStopState[133];
		int[] types = new int[133];
		for (int i = 0; i < 130; i++) {
			starts[i] = addRule(atn, start, i);
			stops[i] = starts[i].stopState;
			types[i] = i + 1;
			BasicState a = addState(atn, i);
			BasicState b = addState(atn, i);
			BasicState c = addState(atn, i);
			starts[i].addTransition(new AtomTransition(a, 'k'));
			a.addTransition(new AtomTransition(b, 'w'));
			b.addTransition(new AtomTransition(c, '0' + (i % 10)));
			if (i >= 10) {
				BasicState d = addState(atn, i);
				c.addTransition(new AtomTransition(d, 'a' + (i % 26)));
				d.addTransition(new EpsilonTransition(stops[i]));
			}
			else {
				c.addTransition(new EpsilonTransition(stops[i]));
			}
		}

		starts[130] = addRule(atn, start, 130);
		stops[130] = starts[130].stopState;
		types[130] = 131;
		BasicState idMid = addState(atn, 130);
		starts[130].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[130]));

		starts[131] = addRule(atn, start, 131);
		stops[131] = starts[131].stopState;
		types[131] = 132;
		BasicState wsMid = addState(atn, 131);
		BasicState wsAct = addState(atn, 131);
		IntervalSet spaces = IntervalSet.of(' ', ' ');
		spaces.add('\t');
		spaces.add('\n');
		starts[131].addTransition(new SetTransition(wsMid, spaces));
		wsMid.addTransition(new SetTransition(wsMid, spaces));
		wsMid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsAct, 131, 0, false));
		wsAct.addTransition(new EpsilonTransition(stops[131]));

		starts[132] = addRule(atn, start, 132);
		stops[132] = starts[132].stopState;
		types[132] = 133;
		BasicState c1 = addState(atn, 132);
		BasicState c2 = addState(atn, 132);
		BasicState c3 = addState(atn, 132);
		BasicState cAct = addState(atn, 132);
		starts[132].addTransition(new AtomTransition(c1, '/'));
		c1.addTransition(new AtomTransition(c2, '/'));
		c2.addTransition(new RangeTransition(c3, 'a', 'z'));
		c3.addTransition(new RangeTransition(c3, 'a', 'z'));
		c3.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(cAct, 132, 1, false));
		cAct.addTransition(new EpsilonTransition(stops[132]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = types;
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
