/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Zero-reflection unit tests for package-private {@link CodePointLexerRunner}
 * and {@link LexerATNSimulator#isFastDFAEligible()} / {@link LexerATNSimulator#fastDfaEligibleClass()}.
 */
public class TestCodePointLexerRunner {

	private static ATN buildRichLexerATN() {
		ATN atn = new ATN(ATNType.LEXER, 14);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		// Rule 0: '/' {pred(0,0)}? -> 10
		RuleStartState r0s = new RuleStartState(); r0s.ruleIndex = 0;
		BasicState r0m = new BasicState(); r0m.ruleIndex = 0;
		BasicState r0p = new BasicState(); r0p.ruleIndex = 0;
		RuleStopState r0e = new RuleStopState(); r0e.ruleIndex = 0; r0s.stopState = r0e;
		atn.addState(r0s); atn.addState(r0m); atn.addState(r0p); atn.addState(r0e);
		start.addTransition(new EpsilonTransition(r0s));
		r0s.addTransition(new AtomTransition(r0m, '/'));
		r0m.addTransition(new PredicateTransition(r0p, 0, 0, false));
		r0p.addTransition(new EpsilonTransition(r0e));

		// Rule 1: '/' -> 11
		RuleStartState r1s = new RuleStartState(); r1s.ruleIndex = 1;
		BasicState r1m = new BasicState(); r1m.ruleIndex = 1;
		RuleStopState r1e = new RuleStopState(); r1e.ruleIndex = 1; r1s.stopState = r1e;
		atn.addState(r1s); atn.addState(r1m); atn.addState(r1e);
		start.addTransition(new EpsilonTransition(r1s));
		r1s.addTransition(new AtomTransition(r1m, '/'));
		r1m.addTransition(new EpsilonTransition(r1e));

		// Rule 2: ' ' -> skip (12)
		RuleStartState r2s = new RuleStartState(); r2s.ruleIndex = 2;
		BasicState r2m = new BasicState(); r2m.ruleIndex = 2;
		BasicState r2a = new BasicState(); r2a.ruleIndex = 2;
		RuleStopState r2e = new RuleStopState(); r2e.ruleIndex = 2; r2s.stopState = r2e;
		atn.addState(r2s); atn.addState(r2m); atn.addState(r2a); atn.addState(r2e);
		start.addTransition(new EpsilonTransition(r2s));
		r2s.addTransition(new AtomTransition(r2m, ' '));
		r2m.addTransition(new ActionTransition(r2a, 2, 0, false));
		r2a.addTransition(new EpsilonTransition(r2e));

		// Rule 3: '\r' | '\n' -> 13
		RuleStartState r3s = new RuleStartState(); r3s.ruleIndex = 3;
		BasicState r3m = new BasicState(); r3m.ruleIndex = 3;
		RuleStopState r3e = new RuleStopState(); r3e.ruleIndex = 3; r3s.stopState = r3e;
		atn.addState(r3s); atn.addState(r3m); atn.addState(r3e);
		start.addTransition(new EpsilonTransition(r3s));
		r3s.addTransition(new SetTransition(r3m, IntervalSet.of('\n', '\r')));
		r3m.addTransition(new EpsilonTransition(r3e));

		// Rule 4: 'a' | '\u4e2d' | U+1F600 -> 14
		RuleStartState r4s = new RuleStartState(); r4s.ruleIndex = 4;
		BasicState r4m = new BasicState(); r4m.ruleIndex = 4;
		RuleStopState r4e = new RuleStopState(); r4e.ruleIndex = 4; r4s.stopState = r4e;
		atn.addState(r4s); atn.addState(r4m); atn.addState(r4e);
		start.addTransition(new EpsilonTransition(r4s));
		IntervalSet idSet = new IntervalSet();
		idSet.add('a');
		idSet.add('\u4e2d');
		idSet.add(0x1F600);
		r4s.addTransition(new SetTransition(r4m, idSet));
		r4m.addTransition(new EpsilonTransition(r4e));

		atn.ruleToStartState = new RuleStartState[] { r0s, r1s, r2s, r3s, r4s };
		atn.ruleToStopState = new RuleStopState[] { r0e, r1e, r2e, r3e, r4e };
		atn.ruleToTokenType = new int[] { 10, 11, 12, 13, 14 };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static Lexer newLexer(final ATN atn, CharStream input) {
		return new Lexer(input) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "REGEX", "DIV", "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "Rich.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	@SuppressWarnings("deprecation")
	@Test
	public void test8Bit16Bit32BitAndGenericLoopsWithPredSyncAndSkipFusion() {
		final ATN atn = buildRichLexerATN();
		final boolean[] predFlag = new boolean[] { true };
		final int[] observedLine = new int[1];
		final int[] observedCol = new int[1];

		Lexer lex = new Lexer(CharStreams.fromString("  /\r\n\r\na ")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "REGEX", "DIV", "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "Rich.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) {
				observedLine[0] = getLine();
				observedCol[0] = getCharPositionInLine();
				boolean cur = predFlag[0];
				predFlag[0] = !cur;
				return cur;
			}
		};
		lex.removeErrorListeners();

		// 1. 8-bit Latin-1 (cold ds0==null fallback + warm CodePointLexerRunner + pred line/col sync)
		for (int pass = 0; pass < 2; pass++) {
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString("  / / \r\n\r\n!a "));
			Token t0 = lex.nextToken();
			assertEquals(10, t0.getType());
			assertEquals(1, observedLine[0]);
			assertEquals(3, observedCol[0]); // speculative consume of '/' at col 2 -> col 3
			assertEquals(11, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(14, lex.nextToken().getType());
			assertEquals(Token.EOF, lex.nextToken().getType());
		}

		// 2. 16-bit BMP loop (exec16Bit): non-ASCII, pred, \r\n, \r, \n, NVA, trailing skip
		for (int pass = 0; pass < 2; pass++) {
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString("  \u4e2d / / \r\n\r!a "));
			assertEquals(14, lex.nextToken().getType());
			assertEquals(10, lex.nextToken().getType());
			assertEquals(11, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(14, lex.nextToken().getType());
			assertEquals(Token.EOF, lex.nextToken().getType());
		}

		// 3. 32-bit SMP loop (exec32Bit): skip fusion, \r\n, \r, \n, NVA, EOF
		for (int pass = 0; pass < 2; pass++) {
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString(" \uD83D\uDE00 / \r\n\r!a "));
			assertEquals(14, lex.nextToken().getType());
			assertEquals(10, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(13, lex.nextToken().getType());
			assertEquals(14, lex.nextToken().getType());
			assertEquals(Token.EOF, lex.nextToken().getType());
		}

		// 4. Generic CharStream (ANTLRInputStream)
		lex.setInputStream(new ANTLRInputStream(" / \r\n!a"));
		predFlag[0] = true;
		assertEquals(10, lex.nextToken().getType());
		assertEquals(13, lex.nextToken().getType());
		assertEquals(13, lex.nextToken().getType());
		assertEquals(14, lex.nextToken().getType());
		assertEquals(Token.EOF, lex.nextToken().getType());

		// 5. Standalone sim.match does not skip-fuse
		lex.setInputStream(CharStreams.fromString(" a"));
		assertEquals(12, lex.getInterpreter().match(lex.getInputStream(), Lexer.DEFAULT_MODE));
	}

	@Test
	public void testBacktrackEofAcceptAndDs0AcceptAcrossAllWidths() {
		ATN btAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState lStart = new TokensStartState(); lStart.ruleIndex = -1; btAtn.addState(lStart);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0; r0.stopState = e0;
		BasicState m0a = new BasicState(); m0a.ruleIndex = 0;
		BasicState m0b = new BasicState(); m0b.ruleIndex = 0;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1; RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1; r1.stopState = e1;
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2; RuleStopState e2 = new RuleStopState(); e2.ruleIndex = 2; r2.stopState = e2;
		BasicState m2 = new BasicState(); m2.ruleIndex = 2;
		RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3; RuleStopState e3 = new RuleStopState(); e3.ruleIndex = 3; r3.stopState = e3;
		BasicState m3 = new BasicState(); m3.ruleIndex = 3;
		RuleStartState r4 = new RuleStartState(); r4.ruleIndex = 4; RuleStopState e4 = new RuleStopState(); e4.ruleIndex = 4; r4.stopState = e4;
		BasicState m4 = new BasicState(); m4.ruleIndex = 4;
		for (ATNState st : new ATNState[] { r0, m0a, m0b, e0, r1, e1, r2, m2, e2, r3, m3, e3, r4, m4, e4 }) btAtn.addState(st);
		lStart.addTransition(new EpsilonTransition(r0));
		lStart.addTransition(new EpsilonTransition(r1));
		lStart.addTransition(new EpsilonTransition(r2));
		lStart.addTransition(new EpsilonTransition(r3));
		lStart.addTransition(new EpsilonTransition(r4));
		r0.addTransition(new AtomTransition(m0a, 'a'));
		m0a.addTransition(new AtomTransition(m0b, 'b'));
		m0b.addTransition(new AtomTransition(e0, 'c'));
		r1.addTransition(new AtomTransition(e1, 'a'));
		r2.addTransition(new AtomTransition(m2, 'a'));
		m2.addTransition(new AtomTransition(e2, '\u00e9'));
		r3.addTransition(new AtomTransition(m3, 'a'));
		m3.addTransition(new AtomTransition(e3, '\u4e2d'));
		r4.addTransition(new AtomTransition(m4, 'z'));
		m4.addTransition(new AtomTransition(e4, IntStream.EOF));
		btAtn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3, r4 };
		btAtn.ruleToStopState = new RuleStopState[] { e0, e1, e2, e3, e4 };
		btAtn.ruleToTokenType = new int[] { 1, 2, 3, 4, 5 };
		btAtn.modeToStartState.add(lStart);
		btAtn.clearDFA();

		Lexer btLex = new Lexer(CharStreams.fromString("abx")) {
			{ _interp = new LexerATNSimulator(this, btAtn); }
			@Override public String[] getRuleNames() { return new String[] { "ABC", "A", "A_LATIN1", "A_CJK", "Z_EOF" }; }
			@Override public String getGrammarFileName() { return "BT.g4"; }
			@Override public ATN getATN() { return btAtn; }
		};
		btLex.removeErrorListeners();

		for (int pass = 0; pass < 2; pass++) {
			btLex.setInputStream(CharStreams.fromString("abx"));
			assertEquals(2, btLex.nextToken().getType());
			assertEquals(Token.EOF, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("z"));
			assertEquals(5, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("a\u00e9"));
			assertEquals(3, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("a\u4e2dz"));
			assertEquals(4, btLex.nextToken().getType());
			assertEquals(5, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("\uD83D\uDE00z"));
			assertEquals(5, btLex.nextToken().getType());
		}

		// Empty CodePointCharStream returns EOF directly via handleFastNoViableAlt
		for (String s : new String[] { "", "\u4e2d", "\uD83D\uDE00" }) {
			CodePointCharStream cs = CharStreams.fromString(s);
			cs.seek(cs.size());
			btLex.setInputStream(cs);
			assertEquals(Token.EOF, btLex.nextToken().getType());
		}

		// ds0 accept state across 8-bit, 16-bit, 32-bit
		DFAState btS0 = btAtn.modeToDFA[0].s0.get();
		btS0.setAcceptState(new AcceptStateInfo(2));
		btLex.setInputStream(CharStreams.fromString("!"));
		assertEquals(2, btLex.nextToken().getType());
		btLex.setInputStream(CharStreams.fromString("!\u4e2d"));
		assertEquals(2, btLex.nextToken().getType());
		btLex.setInputStream(CharStreams.fromString("!\uD83D\uDE00"));
		assertEquals(2, btLex.nextToken().getType());
	}

	@Test
	public void testSkipFusionBailoutsForCustomSkipOverrides() {
		final ATN atn = buildRichLexerATN();
		// Warm DFA first
		Lexer warm = newLexer(atn, CharStreams.fromString(" a"));
		assertEquals(14, warm.nextToken().getType());

		// Case 1: skip() sets channel to HIDDEN instead of SKIP -> must emit hidden token
		Lexer hiddenSkip = new Lexer(CharStreams.fromString(" a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "REGEX", "DIV", "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "S1.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public void skip() { setChannel(Token.HIDDEN_CHANNEL); }
		};
		Token t1 = hiddenSkip.nextToken();
		assertEquals(12, t1.getType());
		assertEquals(Token.HIDDEN_CHANNEL, t1.getChannel());

		// Case 2: skip() keeps SKIP but mutates _text / _channel / _mode / _hitEOF / _token / input.position / line / col
		final int[] mode = new int[1];
		Lexer mutatingSkip = new Lexer(CharStreams.fromString(" a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "REGEX", "DIV", "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "S2.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public void skip() {
				super.skip();
				switch (mode[0]) {
				case 0: _channel = 1; break;
				case 1: _text = "mut"; break;
				case 2: _mode = 1; break;
				case 3: _hitEOF = true; break;
				case 4: _token = new CommonToken(99, "forced"); break;
				case 5: _input = CharStreams.fromString("a"); break;
				case 6: _input.seek(0); break;
				case 7: getInterpreter().setLine(99); break;
				case 8: getInterpreter().setCharPositionInLine(99); break;
				default: break;
				}
			}
		};
		for (int c = 0; c <= 8; c++) {
			mode[0] = c;
			mutatingSkip.setInputStream(CharStreams.fromString(" a"));
			mutatingSkip._mode = Lexer.DEFAULT_MODE;
			mutatingSkip._hitEOF = false;
			if (c == 2) {
				// Restore mode 0 on next pass; calling nextToken would index mode 1 otherwise
				mutatingSkip._tokenStartCharIndex = 0;
				mutatingSkip._type = Token.INVALID_TYPE;
				mutatingSkip._token = null;
				mutatingSkip._channel = Token.DEFAULT_CHANNEL;
				mutatingSkip._text = null;
				int res = CodePointLexerRunner.match(mutatingSkip, (CodePointCharStream) mutatingSkip.getInputStream(),
					mutatingSkip.getInterpreter(), Lexer.DEFAULT_MODE);
				assertEquals(12, res);
			}
			else if (c == 6) {
				mutatingSkip._tokenStartCharIndex = 0;
				mutatingSkip._type = Token.INVALID_TYPE;
				mutatingSkip._token = null;
				mutatingSkip._channel = Token.DEFAULT_CHANNEL;
				mutatingSkip._text = null;
				int res = CodePointLexerRunner.match(mutatingSkip, (CodePointCharStream) mutatingSkip.getInputStream(),
					mutatingSkip.getInterpreter(), Lexer.DEFAULT_MODE);
				assertEquals(12, res);
			}
			else {
				Token tok = mutatingSkip.nextToken();
				assertNotNull(tok);
			}
		}

		// Custom skip() override that counts skips and delegates cleanly to super.skip()
		// still fuses via finishCustomSkip() -> CONTINUE_SKIP without dropping side effects.
		final int[] skipCount = new int[1];
		Lexer countingSkip = new Lexer(CharStreams.fromString("  a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "REGEX", "DIV", "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "CountSkip.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public void skip() {
				skipCount[0]++;
				super.skip();
			}
		};
		assertEquals(14, countingSkip.nextToken().getType());
		assertEquals(2, skipCount[0]);
		assertEquals(Token.EOF, countingSkip.nextToken().getType());
	}

	static class HelperOnlySim extends LexerATNSimulator {
		HelperOnlySim(Lexer recog, ATN atn) { super(recog, atn); }
		void helperOnly() {}
		@SuppressWarnings("unused")
		private void accept(int unrelatedOverload) {}
	}

	static class HookOverridingSim extends LexerATNSimulator {
		HookOverridingSim(Lexer recog, ATN atn) { super(recog, atn); }
		@Override protected void addDFAEdge(DFAState p, int t, DFAState q) { super.addDFAEdge(p, t, q); }
	}

	static class ExplicitOptInSim extends LexerATNSimulator {
		ExplicitOptInSim(Lexer recog, ATN atn) { super(recog, atn); }
		@Override public void reset() { super.reset(); }
		@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return ExplicitOptInSim.class; }
	}

	static class SubOfOptInSim extends ExplicitOptInSim {
		SubOfOptInSim(Lexer recog, ATN atn) { super(recog, atn); }
	}

	static class ExplicitOptOutSim extends LexerATNSimulator {
		ExplicitOptOutSim(Lexer recog, ATN atn) { super(recog, atn); }
		@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return null; }
	}

	@Test
	public void testFastDfaEligibilityContract() {
		ATN atn = buildRichLexerATN();
		assertTrue(new LexerATNSimulator(atn).isFastDFAEligible());
		assertTrue("Helper-only subclass (like Groovy PositionAdjustingLexerATNSimulator) stays eligible",
			new HelperOnlySim(null, atn).isFastDFAEligible());
		assertFalse("Subclass overriding an ATN/DFA hook is excluded",
			new HookOverridingSim(null, atn).isFastDFAEligible());
		assertTrue("Explicit opt-in via fastDfaEligibleClass() is eligible",
			new ExplicitOptInSim(null, atn).isFastDFAEligible());
		assertFalse("Further subclass of an explicitly opted-in class is safely excluded",
			new SubOfOptInSim(null, atn).isFastDFAEligible());
		assertFalse("Explicit opt-out via returning null is excluded",
			new ExplicitOptOutSim(null, atn).isFastDFAEligible());
	}

	@Test
	public void testSelfLoopCompleteAndSkipReloadsAcrossAllStreams() {
		// Grammar:
		//   WS       : [ \t]+ -> skip ;      (asciiSelfComplete self-loop skip)
		//   BANGSKIP : '!' -> skip ;         (ACCEPT_TERMINAL single-char skip -> pos=-1 reload)
		//   LONGHASH : '#' 'x' 'y' -> skip ; (backtracking skip when input is "#xz")
		//   HASH     : '#' -> skip ;
		//   ID       : [a-z]+ | [a-z]+ '\u00E9' ; (asciiSelfComplete + non-ASCII >=128 fallthrough)
		//   SEMI     : ';' ;                 (ACCEPT_TERMINAL non-skip)
		ATN atn = new ATN(ATNType.LEXER, 6);
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		// Rule 0 (type 1): WS : [ \t]+ -> skip
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; atn.addState(r0);
		RuleStopState s0 = new RuleStopState(); s0.ruleIndex = 0; atn.addState(s0); r0.stopState = s0;
		BasicState wsLoop = new BasicState(); wsLoop.ruleIndex = 0; atn.addState(wsLoop);
		BasicState wsAct = new BasicState(); wsAct.ruleIndex = 0; atn.addState(wsAct);
		IntervalSet wsSet = IntervalSet.of(' ', ' '); wsSet.add('\t');
		r0.addTransition(new SetTransition(wsLoop, wsSet));
		wsLoop.addTransition(new SetTransition(wsLoop, wsSet));
		wsLoop.addTransition(new ActionTransition(wsAct, 0, 0, false));
		wsAct.addTransition(new EpsilonTransition(s0));
		modeStart.addTransition(new EpsilonTransition(r0));

		// Rule 1 (type 2): BANGSKIP : '!' -> skip (ACCEPT_TERMINAL)
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1; atn.addState(r1);
		RuleStopState s1 = new RuleStopState(); s1.ruleIndex = 1; atn.addState(s1); r1.stopState = s1;
		BasicState bAct = new BasicState(); bAct.ruleIndex = 1; atn.addState(bAct);
		r1.addTransition(new AtomTransition(bAct, '!'));
		bAct.addTransition(new ActionTransition(s1, 1, 0, false));
		modeStart.addTransition(new EpsilonTransition(r1));

		// Rule 2 (type 3): LONGHASH : '#' 'x' 'y' -> skip
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2; atn.addState(r2);
		RuleStopState s2 = new RuleStopState(); s2.ruleIndex = 2; atn.addState(s2); r2.stopState = s2;
		BasicState lh1 = new BasicState(); lh1.ruleIndex = 2; atn.addState(lh1);
		BasicState lh2 = new BasicState(); lh2.ruleIndex = 2; atn.addState(lh2);
		BasicState lh3 = new BasicState(); lh3.ruleIndex = 2; atn.addState(lh3);
		r2.addTransition(new AtomTransition(lh1, '#'));
		lh1.addTransition(new AtomTransition(lh2, 'x'));
		lh2.addTransition(new AtomTransition(lh3, 'y'));
		lh3.addTransition(new ActionTransition(s2, 2, 0, false));
		modeStart.addTransition(new EpsilonTransition(r2));

		// Rule 3 (type 4): HASH : '#' -> skip (matched by backtrack on "#xz")
		RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3; atn.addState(r3);
		RuleStopState s3 = new RuleStopState(); s3.ruleIndex = 3; atn.addState(s3); r3.stopState = s3;
		BasicState h1 = new BasicState(); h1.ruleIndex = 3; atn.addState(h1);
		r3.addTransition(new AtomTransition(h1, '#'));
		h1.addTransition(new ActionTransition(s3, 3, 0, false));
		modeStart.addTransition(new EpsilonTransition(r3));

		// Rule 4 (type 5): ID : [a-c]+ ('\u00E9')?
		RuleStartState r4 = new RuleStartState(); r4.ruleIndex = 4; atn.addState(r4);
		RuleStopState s4 = new RuleStopState(); s4.ruleIndex = 4; atn.addState(s4); r4.stopState = s4;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 4; atn.addState(idLoop);
		BasicState idUni = new BasicState(); idUni.ruleIndex = 4; atn.addState(idUni);
		r4.addTransition(new RangeTransition(idLoop, 'a', 'c'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'c'));
		idLoop.addTransition(new AtomTransition(idUni, 0x00E9));
		idLoop.addTransition(new EpsilonTransition(s4));
		idUni.addTransition(new EpsilonTransition(s4));
		modeStart.addTransition(new EpsilonTransition(r4));

		// Rule 5 (type 6): SEMI : ';'
		RuleStartState r5 = new RuleStartState(); r5.ruleIndex = 5; atn.addState(r5);
		RuleStopState s5 = new RuleStopState(); s5.ruleIndex = 5; atn.addState(s5); r5.stopState = s5;
		r5.addTransition(new AtomTransition(s5, ';'));
		modeStart.addTransition(new EpsilonTransition(r5));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3, r4, r5 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2, s3, s4, s5 };
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4, 5, 6 };
		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };

		// Warm DFA so ID ([a-c]+) self-loops all 3 ASCII chars and activates asciiSelfComplete
		String warm = "  \t\t ! #xa aabbcc; ";
		String bmpSample = " \t!#xa cab\u00E9;  \t abc \t ";
		String latinSample = " \t!#xa abc; \t bca  ";

		CodePointCharStream[] streams = new CodePointCharStream[] {
			CharStreams.fromString(warm),
			CharStreams.fromString(bmpSample),
			CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(java.nio.ByteBuffer.wrap(latinSample.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)))),
			CodePointCharStream.fromBuffer(CodePointBuffer.withChars(java.nio.CharBuffer.wrap(bmpSample.toCharArray()))),
			CodePointCharStream.fromBuffer(CodePointBuffer.withInts(java.nio.IntBuffer.wrap(bmpSample.codePoints().toArray())))
		};

		for (int i = 0; i < streams.length; i++) {
			final CodePointCharStream cs = streams[i];
			Lexer lx = new Lexer(cs) {
				{ _interp = new LexerATNSimulator(this, atn); }
				@Override public String[] getRuleNames() { return new String[] { "WS", "BANGSKIP", "LONGHASH", "HASH", "ID", "SEMI" }; }
				@Override public String getGrammarFileName() { return "SelfComplete.g4"; }
				@Override public ATN getATN() { return atn; }
			};
			lx.removeErrorListeners();
			java.util.List<String> texts = new java.util.ArrayList<String>();
			java.util.List<Integer> types = new java.util.ArrayList<Integer>();
			Token tok;
			while ((tok = lx.nextToken()).getType() != Token.EOF) {
				types.add(tok.getType());
				texts.add(tok.getText());
			}
			if (i == 0) {
				// "#xa": '#' matches HASH (skip), 'x' hits syntax error (recovered/skipped), 'a' matches ID
				assertEquals(java.util.Arrays.asList(5, 5, 6), types);
				assertEquals(java.util.Arrays.asList("a", "aabbcc", ";"), texts);
				DFAState idState = atn.modeToDFA[0].s0.get().getLexerTarget('a');
				assertNotNull(idState);
				assertTrue("ID state should achieve asciiSelfComplete after seeing all [a-c]", idState.isAsciiSelfComplete());
			}
			else if (i == 2) {
				assertEquals(java.util.Arrays.asList(5, 5, 6, 5), types);
				assertEquals(java.util.Arrays.asList("a", "abc", ";", "bca"), texts);
			}
			else {
				assertEquals(java.util.Arrays.asList(5, 5, 6, 5), types);
				assertEquals(java.util.Arrays.asList("a", "cab\u00E9", ";", "abc"), texts);
			}
		}
	}

	@Test
	public void testAsciiSelfCompleteSurvivesErrorEdgeAndTabFollowup() {
		// WS : [ \t]+ -> skip ; SEMI : ';' ; ID : [a-b]+ ;
		// Tests Expert #2/#3 Major #1: '\t' <= '\r' exits via non-self-loop branch and installs
		// an ERROR edge on ';', which MUST NOT wipe asciiSelfComplete on WS or ID.
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		RuleStartState wsStart = new RuleStartState(); wsStart.ruleIndex = 0;
		RuleStopState wsStop = new RuleStopState(); wsStop.ruleIndex = 0;
		wsStart.stopState = wsStop;
		BasicState wsLoop = new BasicState(); wsLoop.ruleIndex = 0;
		for (ATNState st : new ATNState[] { wsStart, wsLoop, wsStop }) {
			atn.addState(st);
		}
		modeStart.addTransition(new EpsilonTransition(wsStart));
		IntervalSet wsChars = new IntervalSet();
		wsChars.add(' ');
		wsChars.add('\t');
		wsStart.addTransition(new SetTransition(wsLoop, wsChars));
		wsLoop.addTransition(new SetTransition(wsLoop, wsChars));
		wsLoop.addTransition(new EpsilonTransition(wsStop));

		RuleStartState semiStart = new RuleStartState(); semiStart.ruleIndex = 1;
		RuleStopState semiStop = new RuleStopState(); semiStop.ruleIndex = 1;
		semiStart.stopState = semiStop;
		atn.addState(semiStart);
		atn.addState(semiStop);
		modeStart.addTransition(new EpsilonTransition(semiStart));
		semiStart.addTransition(new AtomTransition(semiStop, ';'));

		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 2;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 2;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 2;
		for (ATNState st : new ATNState[] { idStart, idLoop, idStop }) {
			atn.addState(st);
		}
		modeStart.addTransition(new EpsilonTransition(idStart));
		idStart.addTransition(new RangeTransition(idLoop, 'a', 'b'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'b'));
		idLoop.addTransition(new EpsilonTransition(idStop));

		atn.ruleToStartState = new RuleStartState[] { wsStart, semiStart, idStart };
		atn.ruleToStopState = new RuleStopState[] { wsStop, semiStop, idStop };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };

		// Warm WS (' ' and '\t') and ID ('a' and 'b'), then feed "\t;" so WS caches ERROR on ';'
		CodePointCharStream cs = CharStreams.fromString(" \t ab \t;ba;");
		Lexer lx = new Lexer(cs) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "SEMI", "ID" }; }
			@Override public String getGrammarFileName() { return "WsError.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		lx.removeErrorListeners();
		java.util.List<String> texts = new java.util.ArrayList<String>();
		Token tok;
		while ((tok = lx.nextToken()).getType() != Token.EOF) {
			texts.add(tok.getText());
		}
		assertEquals(java.util.Arrays.asList(" \t ", "ab", " \t", ";", "ba", ";"), texts);

		DFAState wsState = atn.modeToDFA[0].s0.get().getLexerTarget(' ');
		DFAState idState = atn.modeToDFA[0].s0.get().getLexerTarget('a');
		assertNotNull(wsState);
		assertNotNull(idState);
		assertTrue("WS state must keep asciiSelfComplete=true after '\\t;'", wsState.isAsciiSelfComplete());
		assertTrue("ID state must be asciiSelfComplete=true", idState.isAsciiSelfComplete());
		idState.setTarget('[', org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		assertTrue("ID state must keep asciiSelfComplete=true after installing ERROR edge", idState.isAsciiSelfComplete());
	}

	@Test
	public void testAsciiSelfLoopSnapshotConcurrentDemotionMatchesSingleThreaded() throws Exception {
		// ID : [a-z0-9]+ (self-loops in both lo [0-9] and hi [a-z]) ; ALT : '!' ;
		final ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 0;
		for (ATNState st : new ATNState[] { idStart, idLoop, idStop }) {
			atn.addState(st);
		}
		IntervalSet idChars = new IntervalSet();
		idChars.add('a', 'z');
		idChars.add('0', '9');
		modeStart.addTransition(new EpsilonTransition(idStart));
		idStart.addTransition(new SetTransition(idLoop, idChars));
		idLoop.addTransition(new SetTransition(idLoop, idChars));
		idLoop.addTransition(new EpsilonTransition(idStop));

		RuleStartState altStart = new RuleStartState(); altStart.ruleIndex = 1;
		RuleStopState altStop = new RuleStopState(); altStop.ruleIndex = 1;
		altStart.stopState = altStop;
		atn.addState(altStart);
		atn.addState(altStop);
		modeStart.addTransition(new EpsilonTransition(altStart));
		altStart.addTransition(new AtomTransition(altStop, '!'));

		atn.ruleToStartState = new RuleStartState[] { idStart, altStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, altStop };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };

		// Warm DFA so idState has materialized self-loops on both 'a' (hi) and '0' (lo)
		Lexer warm = new Lexer(CharStreams.fromString("aa00!")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "ID", "ALT" }; }
			@Override public String getGrammarFileName() { return "Demote.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		while (warm.nextToken().getType() != Token.EOF) { }

		final DFAState ds0 = atn.modeToDFA[0].s0.get();
		final DFAState idState = ds0.getLexerTarget('a');
		final DFAState altState = ds0.getLexerTarget('!');
		assertNotNull(idState);
		assertNotNull(altState);
		assertTrue(idState.hasAsciiSelfLoop());
		assertTrue(idState.getAsciiSelfLoopSnapshot().isActive());
		assertTrue(idState.isAsciiSelfComplete());

		// Part A: Two-thread demotion oracle across execString and execBuffered for both hi ('a') and lo ('0').
		// After writer finishes setTarget(demoted, altState), reader must never skip demoted via stale self-loop mask.
		final int cycles = 120;
		for (int c = 0; c < cycles; c++) {
			final char demoted = (c & 1) == 0 ? 'a' : '0';
			final String sample = demoted == 'a' ? "aaaa" : "0000";
			final boolean useBuffered = (c & 2) != 0;

			// Restore self-loop before this cycle's demotion; on every 3rd cycle clear the
			// opposite half first so demoting `demoted` drops (lo | hi) all the way to 0L.
			if (c % 3 == 2) {
				idState.setTarget(demoted == 'a' ? '0' : 'a', altState);
				idState.setTarget(demoted, idState);
			}
			else {
				idState.setTarget('a', idState);
				idState.setTarget('0', idState);
			}

			final java.util.concurrent.CountDownLatch demotedLatch = new java.util.concurrent.CountDownLatch(1);
			final java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();

			Thread writer = new Thread(new Runnable() {
				@Override
				public void run() {
					idState.setTarget(demoted, altState);
					demotedLatch.countDown();
				}
			});
			Thread reader = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						demotedLatch.await();
						CodePointCharStream cs = useBuffered
							? CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(
								java.nio.ByteBuffer.wrap(sample.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))))
							: CharStreams.fromString(sample);
						Lexer rx = new Lexer(cs) {
							{ _interp = new LexerATNSimulator(this, atn); }
							@Override public String[] getRuleNames() { return new String[] { "ID", "ALT" }; }
							@Override public String getGrammarFileName() { return "Demote.g4"; }
							@Override public ATN getATN() { return atn; }
						};
						Token t1 = rx.nextToken();
						Token t2 = rx.nextToken();
						Token t3 = rx.nextToken();
						// First char enters idState; second char takes demoted edge -> altState (type 2, ACCEPT_TERMINAL).
						assertEquals("Reader must observe demoted edge on first token", 2, t1.getType());
						assertEquals(sample.substring(0, 2), t1.getText());
						assertEquals("Reader must observe demoted edge on second token", 2, t2.getType());
						assertEquals(sample.substring(2, 4), t2.getText());
						assertEquals(Token.EOF, t3.getType());
					}
					catch (Throwable t) {
						failure.set(t);
					}
				}
			});
			reader.start();
			writer.start();
			writer.join(5000);
			reader.join(5000);
			if (failure.get() != null) {
				throw new AssertionError("Concurrent demotion failed on cycle " + c, failure.get());
			}
		}

		// Part B: Unsynchronized concurrent writer/reader hammer checking atomic snapshot invariants
		final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
		final java.util.concurrent.atomic.AtomicReference<Throwable> hammerErr = new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread hammerWriter = new Thread(new Runnable() {
			@Override
			public void run() {
				for (int i = 0; i < 2000; i++) {
					idState.setTarget('a', idState);
					idState.setTarget('0', idState);
					idState.setTarget('a', altState);
					idState.setTarget('0', altState);
					idState.setTarget('a', null);
				}
				running.set(false);
			}
		});
		Thread hammerReader = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					while (running.get()) {
						DFAState.AsciiSelfLoopSnapshot snap = idState.getAsciiSelfLoopSnapshot();
						assertEquals(snap.isActive(), (snap.lo | snap.hi) != 0L);
						assertEquals(0L, snap.lo & ((1L << '\n') | (1L << '\r')));
						if (snap.sealed) {
							assertTrue(snap.isSealedExit(' '));
							assertTrue(snap.isSealedExit(IntStream.EOF));
						}
					}
				}
				catch (Throwable t) {
					hammerErr.set(t);
				}
			}
		});
		hammerReader.start();
		hammerWriter.start();
		hammerWriter.join(5000);
		hammerReader.join(5000);
		if (hammerErr.get() != null) {
			throw new AssertionError("Snapshot invariant violated under concurrent mutation", hammerErr.get());
		}
	}

	@Test
	public void testAsciiSelfLoopSnapshotLifecycleAndUnsealEdges() {
		org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState> emptyLex =
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState> emptyCtx =
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(-1, 8);
		DFAState st = new DFAState(emptyLex, emptyCtx, new org.antlr.v4.runtime.atn.ATNConfigSet());
		DFAState other = new DFAState(emptyLex, emptyCtx, new org.antlr.v4.runtime.atn.ATNConfigSet());

		st.setAcceptState(new AcceptStateInfo(1, null));
		long aBit = 1L << ('a' - 64);
		long zeroBit = 1L << '0';
		st.initStaticAsciiSelfLoop(zeroBit | (1L << '\n') | (1L << '\r'), aBit, true);
		assertTrue(st.isAsciiSelfComplete());
		assertTrue(st.isSealedAsciiExit(' '));
		assertFalse(st.isSealedAsciiExit('0'));
		assertFalse(st.isSealedAsciiExit('a'));
		assertFalse(st.hasAsciiSelfLoop());

		// Materialize both lo and hi self-loops, then hit fast-path idempotent setTarget
		st.setTarget('0', st);
		st.setTarget('a', st);
		st.setTarget('0', st);
		st.setTarget('a', st);
		assertEquals(zeroBit, st.getAsciiSelfLoopLo());
		assertEquals(aBit, st.getAsciiSelfLoopHi());
		assertTrue(st.hasAsciiSelfLoop());
		assertTrue(st.isAsciiSelfComplete());

		// Clearing acceptState unseals snapshot while keeping materialized masks intact
		st.setAcceptState(null);
		assertFalse(st.isAsciiSelfComplete());
		assertFalse(st.isSealedAsciiExit(' '));
		assertEquals(zeroBit, st.getAsciiSelfLoopLo());
		assertEquals(aBit, st.getAsciiSelfLoopHi());

		// Re-accept and re-init static masks (idempotent repeat + newline non-ERROR edge unseals)
		st.setAcceptState(new AcceptStateInfo(1, null));
		st.initStaticAsciiSelfLoop(zeroBit, aBit, true);
		st.initStaticAsciiSelfLoop(zeroBit, aBit, true);
		assertTrue(st.isAsciiSelfComplete());
		st.setTarget('\n', other);
		assertFalse("Non-ERROR edge on '\\n' must unseal snapshot", st.isAsciiSelfComplete());

		// Clearing all self-loops and static masks reverts cleanly to inactive snapshot
		st.setTarget('0', null);
		st.setTarget('a', other);
		assertFalse(st.hasAsciiSelfLoop());
		assertEquals(0L, st.getAsciiSelfLoopLo());
		assertEquals(0L, st.getAsciiSelfLoopHi());
		st.initStaticAsciiSelfLoop(0L, 0L, false);
		assertFalse(st.isAsciiSelfComplete());
	}

	private static final class NonWritableToken implements Token {
		final int type;
		final int channel;
		final String text;
		NonWritableToken(int type, int channel, String text) {
			this.type = type;
			this.channel = channel;
			this.text = text;
		}
		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return -1; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	private static final TokenFactory NON_WRITABLE_FACTORY = new TokenFactory() {
		@Override
		public Token create(org.antlr.v4.runtime.misc.Tuple2<? extends TokenSource, CharStream> source,
							int type, String text, int channel, int start, int stop, int line, int charPositionInLine) {
			String resolved = text != null ? text
				: (type == Token.EOF ? "<EOF>" : source.getItem2().getText(org.antlr.v4.runtime.misc.Interval.of(start, stop)));
			return new NonWritableToken(type, channel, resolved);
		}
		@Override
		public Token create(int type, String text) {
			return new NonWritableToken(type, Token.DEFAULT_CHANNEL, text);
		}
	};

	private static ATN buildRunnerCoverageAtn(boolean predicatedStart) {
		// Rules:
		//   0: ID   : 'a' -> type 1
		//   1: WS   : ' ' -> channel(HIDDEN), type 2
		//   2: EEOF : '!' -> channel(HIDDEN), type(EOF)
		//   3: TXT  : '@' -> custom action setting _text = "override", type 4
		ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState modeStart = new TokensStartState(); modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0; r0.stopState = e0;
		atn.addState(r0); atn.addState(e0);
		r0.addTransition(new AtomTransition(e0, 'a'));

		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1; RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1; r1.stopState = e1;
		BasicState m1 = new BasicState(); m1.ruleIndex = 1;
		atn.addState(r1); atn.addState(m1); atn.addState(e1);
		if (predicatedStart) {
			BasicState p1 = new BasicState(); p1.ruleIndex = 1;
			atn.addState(p1);
			r1.addTransition(new PredicateTransition(p1, 1, 0, false));
			p1.addTransition(new AtomTransition(m1, ' '));
		}
		else {
			r1.addTransition(new AtomTransition(m1, ' '));
		}
		m1.addTransition(new ActionTransition(e1, 1, 0, false));

		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2; RuleStopState e2 = new RuleStopState(); e2.ruleIndex = 2; r2.stopState = e2;
		BasicState m2a = new BasicState(); m2a.ruleIndex = 2;
		BasicState m2b = new BasicState(); m2b.ruleIndex = 2;
		atn.addState(r2); atn.addState(m2a); atn.addState(m2b); atn.addState(e2);
		r2.addTransition(new AtomTransition(m2a, '!'));
		m2a.addTransition(new ActionTransition(m2b, 2, 0, false)); // channel(HIDDEN)
		m2b.addTransition(new ActionTransition(e2, 2, 1, false));  // type(EOF)

		RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3; RuleStopState e3 = new RuleStopState(); e3.ruleIndex = 3; r3.stopState = e3;
		BasicState m3 = new BasicState(); m3.ruleIndex = 3;
		atn.addState(r3); atn.addState(m3); atn.addState(e3);
		r3.addTransition(new AtomTransition(m3, '@'));
		m3.addTransition(new ActionTransition(e3, 3, 2, false)); // custom action sets _text

		modeStart.addTransition(new EpsilonTransition(r0));
		modeStart.addTransition(new EpsilonTransition(r1));
		modeStart.addTransition(new EpsilonTransition(r2));
		modeStart.addTransition(new EpsilonTransition(r3));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3 };
		atn.ruleToStopState = new RuleStopState[] { e0, e1, e2, e3 };
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		atn.lexerActions = new LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL),
			new org.antlr.v4.runtime.atn.LexerTypeAction(Token.EOF),
			new org.antlr.v4.runtime.atn.LexerCustomAction(3, 0)
		};
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();
		return atn;
	}

	private static Lexer newRunnerCoverageLexer(final ATN atn, CharStream input) {
		return new Lexer(input) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "ID", "WS", "EEOF", "TXT" }; }
			@Override public String getGrammarFileName() { return "RunnerCov.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return true; }
			@Override public void action(RuleContext ctx, int ruleIndex, int actionIndex) {
				if (ruleIndex == 3 && actionIndex == 0) {
					setText("override");
				}
			}
		};
	}

	@SuppressWarnings("deprecation")
	@Test
	public void testCodePointLexerRunnerPackedFrontierSlowAndObjectFallbacks() {
		ATN fastAtn = buildRunnerCoverageAtn(false);
		ATN predAtn = buildRunnerCoverageAtn(true);

		// 1. appendPackedNextToken on CodePointCharStream (NEEDS_EMIT discardOff=false/true, on-ch, hidden, explicit EOF-on-hidden, natural EOF)
		TokenList sink = new TokenList();
		Lexer fastLex = newRunnerCoverageLexer(fastAtn, CharStreams.fromString(" a !"));
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, false, Token.DEFAULT_CHANNEL)); // hidden kept
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL));  // on-channel kept
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL)); // skips ' ', returns explicit EOF on HIDDEN!
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL)); // HIT_EOF

		// 2. appendPackedNextToken on CodePointCharStream with non-fast sim -> matchAndPrepare returns FALLBACK_MATCH -> finishCodePointSlowForPacked (L213, L221, L224)
		TokenList predSink = new TokenList();
		Lexer predLex1 = newRunnerCoverageLexer(predAtn, CharStreams.fromString(" a !"));
		predLex1._interp = new ExplicitOptOutSim(predLex1, predAtn);
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(predLex1, predSink, false, Token.DEFAULT_CHANNEL));
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(predLex1, predSink, true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(predLex1, predSink, true, Token.DEFAULT_CHANNEL));
		// Same slow path with non-WritableToken factory
		Lexer predLexRo = newRunnerCoverageLexer(predAtn, CharStreams.fromString(" a"));
		predLexRo._interp = new ExplicitOptOutSim(predLexRo, predAtn);
		predLexRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(predLexRo, new TokenList(), true, Token.DEFAULT_CHANNEL));

		// 3. appendPackedNextToken on non-CodePointCharStream (ANTLRInputStream -> appendObjectFallback L195, L343, L346)
		Lexer antlrLex = newRunnerCoverageLexer(fastAtn, new ANTLRInputStream(" a !"));
		TokenList antlrSink = new TokenList();
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(antlrLex, antlrSink, false, Token.DEFAULT_CHANNEL));
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(antlrLex, antlrSink, true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(antlrLex, antlrSink, true, Token.DEFAULT_CHANNEL));
		Lexer antlrLexRo = newRunnerCoverageLexer(fastAtn, new ANTLRInputStream("a"));
		antlrLexRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(antlrLexRo, new TokenList(), true, Token.DEFAULT_CHANNEL));

		// 4. nextOnChannelFrontier + nextOnChannelFrontierLoop on CodePointCharStream:
		//    1-token fast hit (_text != null, _text == null, explicit HIDDEN EOF),
		//    HIT_EOF delegation, and loop NEEDS_EMIT off-channel packed/discard + _text + HIDDEN EOF
		Lexer frontFast = newRunnerCoverageLexer(fastAtn, CharStreams.fromString("@a!"));
		TokenList frontSink = new TokenList();
		Token txtTok = CodePointTokenBatcher.nextOnChannelFrontier(frontFast, frontSink, Token.DEFAULT_CHANNEL, false);
		assertEquals("override", txtTok.getText());
		Token idTok = CodePointTokenBatcher.nextOnChannelFrontier(frontFast, frontSink, Token.DEFAULT_CHANNEL, false);
		assertEquals("a", idTok.getText());
		Token hiddenEof = CodePointTokenBatcher.nextOnChannelFrontier(frontFast, frontSink, Token.DEFAULT_CHANNEL, false);
		assertEquals(Token.EOF, hiddenEof.getType());
		assertEquals(Token.HIDDEN_CHANNEL, hiddenEof.getChannel());
		// Already past EOF -> matchAndPrepare returns HIT_EOF directly into nextOnChannelFrontierLoop
		Lexer frontEofTail = newRunnerCoverageLexer(fastAtn, CharStreams.fromString("a"));
		TokenList eofTailSink = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(frontEofTail, eofTailSink, Token.DEFAULT_CHANNEL, false).getText());
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(frontEofTail, eofTailSink, Token.DEFAULT_CHANNEL, false).getType());

		// Loop off-channel fast NEEDS_EMIT paths: " @ !" (discardOff=false retains ' ', loop returns _text, then '!') & "  a" (discardOff=true drops ' ', loop returns 'a')
		Lexer frontLoopFalse = newRunnerCoverageLexer(fastAtn, CharStreams.fromString(" @ !"));
		TokenList loopSinkFalse = new TokenList();
		assertEquals("override", CodePointTokenBatcher.nextOnChannelFrontier(frontLoopFalse, loopSinkFalse, Token.DEFAULT_CHANNEL, false).getText());
		assertEquals(2, loopSinkFalse.size());
		Token loopEof = CodePointTokenBatcher.nextOnChannelFrontier(frontLoopFalse, loopSinkFalse, Token.DEFAULT_CHANNEL, false);
		assertEquals(Token.EOF, loopEof.getType());
		assertEquals(Token.HIDDEN_CHANNEL, loopEof.getChannel());

		Lexer frontLoopTrue = newRunnerCoverageLexer(fastAtn, CharStreams.fromString("  a"));
		TokenList loopSinkTrue = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(frontLoopTrue, loopSinkTrue, Token.DEFAULT_CHANNEL, true).getText());
		assertEquals(1, loopSinkTrue.size());

		// Slow path: discardOff=false retains hidden + returns null -> loops to 'a'; discardOff=true discards hidden + keeps 'a' + returns explicit EOF on HIDDEN; plus non-WritableToken
		Lexer frontPred1 = newRunnerCoverageLexer(predAtn, CharStreams.fromString(" a a !"));
		frontPred1._interp = new ExplicitOptOutSim(frontPred1, predAtn);
		TokenList fpSink1 = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(frontPred1, fpSink1, Token.DEFAULT_CHANNEL, false).getText());
		assertEquals(2, fpSink1.size()); // retained ' ' + 'a'
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(frontPred1, fpSink1, Token.DEFAULT_CHANNEL, true).getText()); // discardOff==true keeps on-channel 'a' (L302)!
		Token fpEof = CodePointTokenBatcher.nextOnChannelFrontier(frontPred1, fpSink1, Token.DEFAULT_CHANNEL, true);
		assertEquals(Token.EOF, fpEof.getType()); // skipped ' ', returned explicit EOF on HIDDEN!
		Lexer frontPredRo = newRunnerCoverageLexer(predAtn, CharStreams.fromString(" a"));
		frontPredRo._interp = new ExplicitOptOutSim(frontPredRo, predAtn);
		frontPredRo.setTokenFactory(NON_WRITABLE_FACTORY);
		Token roTok = CodePointTokenBatcher.nextOnChannelFrontier(frontPredRo, new TokenList(), Token.DEFAULT_CHANNEL, false);
		assertEquals("a", roTok.getText());
		assertFalse(roTok instanceof WritableToken);

		// 5. nextOnChannelFrontier on ANTLRInputStream -> nextOnChannelObjectFallback (L248, L322, L325, L329)
		Lexer fb1 = newRunnerCoverageLexer(fastAtn, new ANTLRInputStream(" a a !"));
		TokenList fbSink = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, Token.DEFAULT_CHANNEL, false).getText());
		assertEquals(2, fbSink.size());
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, Token.DEFAULT_CHANNEL, true).getText()); // discardOff==true keeps on-channel 'a' (L322)!
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, Token.DEFAULT_CHANNEL, true).getType());
		Lexer fbRo = newRunnerCoverageLexer(fastAtn, new ANTLRInputStream(" a"));
		fbRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fbRo, new TokenList(), Token.DEFAULT_CHANNEL, false).getText());

		// 6. execString fastSkipLo with '\t', non-default-skip subclass, and non-ASCII follow char (L403, L410)
		ATN skipAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState sms = new TokensStartState(); sms.ruleIndex = -1; skipAtn.addState(sms);
		RuleStartState wsS = new RuleStartState(); wsS.ruleIndex = 0; RuleStopState wsE = new RuleStopState(); wsE.ruleIndex = 0; wsS.stopState = wsE;
		BasicState wsL = new BasicState(); wsL.ruleIndex = 0;
		RuleStartState chS = new RuleStartState(); chS.ruleIndex = 1; RuleStopState chE = new RuleStopState(); chE.ruleIndex = 1; chS.stopState = chE;
		skipAtn.addState(wsS); skipAtn.addState(wsL); skipAtn.addState(wsE);
		skipAtn.addState(chS); skipAtn.addState(chE);
		IntervalSet wsChars = IntervalSet.of(' '); wsChars.add('\t');
		wsS.addTransition(new SetTransition(wsL, wsChars));
		wsL.addTransition(new SetTransition(wsL, wsChars));
		wsL.addTransition(new ActionTransition(wsE, 0, 0, false));
		IntervalSet idChars = IntervalSet.of('a'); idChars.add('\u4e2d');
		chS.addTransition(new SetTransition(chE, idChars));
		sms.addTransition(new EpsilonTransition(wsS));
		sms.addTransition(new EpsilonTransition(chS));
		skipAtn.ruleToStartState = new RuleStartState[] { wsS, chS };
		skipAtn.ruleToStopState = new RuleStopState[] { wsE, chE };
		skipAtn.ruleToTokenType = new int[] { 1, 2 };
		skipAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		skipAtn.defineMode("DEFAULT_MODE", sms);
		skipAtn.clearDFA();

		Lexer skipLex = new Lexer(CharStreams.fromString("\ta \u4e2d")) {
			{ _interp = new LexerATNSimulator(this, skipAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "CH" }; }
			@Override public String getGrammarFileName() { return "SkipEdge.g4"; }
			@Override public ATN getATN() { return skipAtn; }
		};
		assertEquals("a", skipLex.nextToken().getText());     // '\t' hits fastSkipLo
		assertEquals("\u4e2d", skipLex.nextToken().getText()); // ' ' followed by '\u4e2d' (>= 128) hits c < 128 false!
		assertEquals(Token.EOF, skipLex.nextToken().getType());

		// Lexer overriding skip() hits !recog.isDefaultSkipEligible() on L403
		Lexer customSkipLex = new Lexer(CharStreams.fromString(" \ta")) {
			{ _interp = new LexerATNSimulator(this, skipAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "CH" }; }
			@Override public String getGrammarFileName() { return "CustomSkipEdge.g4"; }
			@Override public ATN getATN() { return skipAtn; }
			@Override public void skip() { super.skip(); }
		};
		assertFalse(customSkipLex.isDefaultSkipEligible());
		assertEquals("a", customSkipLex.nextToken().getText());

		// 7. execBuffered (8-bit byte[] CodePointCharStream, NOT String) with trailing bare '\r' at EOF (L599 pos >= limit)
		ATN richAtn = buildRichLexerATN();
		byte[] crBytes = "\r\n\ra\n\r".getBytes();
		CodePointCharStream buf8 = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(java.nio.ByteBuffer.wrap(crBytes)));
		Lexer bufLex = newLexer(richAtn, buf8);
		assertEquals(13, bufLex.nextToken().getType()); // \r
		assertEquals(13, bufLex.nextToken().getType()); // \n
		assertEquals(13, bufLex.nextToken().getType()); // \r (followed by 'a')
		assertEquals(14, bufLex.nextToken().getType()); // a
		assertEquals(13, bufLex.nextToken().getType()); // \n
		assertEquals(13, bufLex.nextToken().getType()); // trailing \r at pos == limit!
		assertEquals(Token.EOF, bufLex.nextToken().getType());
	}

	@SuppressWarnings("deprecation")
	@Test
	public void testCodePointCharStreamAndLexerFastEligibilityCompleteBranches() {
		// 1. CodePointCharStream.fromStringNonAscii finishing loop without surrogate (char >= 0x8000, non-surrogate)
		CodePointCharStream hiBmp = CharStreams.fromString("ab\u8000\uFFFDcd");
		assertEquals(6, hiBmp.size());
		assertEquals(0x8000, hiBmp.LA(3));

		// 2. CodePointStringCharStream.scanAsciiSelfLoop (L350, L352) and CodePoint8BitCharStream.scanAsciiSelfLoop (L437)
		long loMask = (1L << '0') | (1L << '1');
		long hiMask = (1L << ('a' - 64)) | (1L << ('b' - 64));
		CodePointCharStream strStream = CharStreams.fromString("01ab\u00E9z");
		assertEquals(0, strStream.scanAsciiSelfLoop(0, 0, loMask, hiMask)); // pos >= limit
		assertEquals(4, strStream.scanAsciiSelfLoop(0, strStream.size(), loMask, hiMask)); // matches <64 & >=64, stops at \u00E9 (>= 128)
		assertEquals(4, strStream.scanAsciiSelfLoop(0, 4, loMask, hiMask)); // reaches limit
		CodePointCharStream strMiss = CharStreams.fromString("0!az");
		assertEquals(1, strMiss.scanAsciiSelfLoop(0, strMiss.size(), loMask, hiMask)); // stops at '!' (<64 miss)
		assertEquals(3, strMiss.scanAsciiSelfLoop(2, strMiss.size(), loMask, hiMask)); // stops at 'z' (>=64 miss)

		byte[] latin1 = new byte[] { '0', 'a', (byte) 0xE9, '!', 'z' };
		CodePointCharStream eightBit = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(java.nio.ByteBuffer.wrap(latin1)));
		assertEquals(2, eightBit.scanAsciiSelfLoop(0, eightBit.size(), loMask, hiMask)); // stops at 0xE9 ((c & ~0x7F) != 0)
		assertEquals(3, eightBit.scanAsciiSelfLoop(3, eightBit.size(), loMask, hiMask)); // stops at '!'
		assertEquals(4, eightBit.scanAsciiSelfLoop(4, eightBit.size(), loMask, hiMask)); // stops at 'z'

		// 3. Lexer.LEXER_FAST_FLAGS (L60, L63) and isDirectPackedTokenEligible (L110, L114)
		final ATN atn = buildRichLexerATN();
		Lexer ovNextToken = new Lexer(CharStreams.fromString("a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "R" }; }
			@Override public String getGrammarFileName() { return "O1.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public Token nextToken() { return super.nextToken(); }
		};
		assertFalse(ovNextToken.isDirectPackedTokenEligible());

		Lexer ovEmitEof = new Lexer(CharStreams.fromString("a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "R" }; }
			@Override public String getGrammarFileName() { return "O2.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public Token emitEOF() { return super.emitEOF(); }
		};
		assertFalse(ovEmitEof.isDirectPackedTokenEligible());

		Lexer baseLex = newLexer(atn, CharStreams.fromString("a"));
		assertTrue(baseLex.isDirectPackedTokenEligible());
		baseLex.setTokenFactory(new CommonTokenFactory(true));
		assertFalse(baseLex.isDirectPackedTokenEligible());
		baseLex.setTokenFactory(CommonTokenFactory.DEFAULT);
		baseLex._input = new ANTLRInputStream("a");
		assertFalse(baseLex.isDirectPackedTokenEligible());
		baseLex._input = CharStreams.fromString("a");
		baseLex._interp = new ExplicitOptOutSim(baseLex, atn);
		assertFalse(baseLex.isDirectPackedTokenEligible());
		baseLex._interp = null;
		assertFalse(baseLex.isDirectPackedTokenEligible());

		// 4. Lexer.tryFastSkipAdvance: exercise all 10 guard conditions false + all true (L126)
		DFAState staticDs0 = new DFAState(new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT),
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(-1, 1), new org.antlr.v4.runtime.atn.ATNConfigSet());
		DFAState nonStaticDs0 = new DFAState(new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT),
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(-1, 1), new org.antlr.v4.runtime.atn.ATNConfigSet());
		staticDs0.markStaticLexerStart();

		Lexer noSkipFlag = new Lexer(CharStreams.fromString("  a")) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "R" }; }
			@Override public String getGrammarFileName() { return "NS.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public void skip() { super.skip(); }
		};
		assertFalse(noSkipFlag.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1)); // !(FLAG_DEFAULT_SKIP)

		Lexer tfs = newLexer(atn, CharStreams.fromString("  a"));
		tfs._tokenStartCharIndex = 0;
		tfs._type = Token.INVALID_TYPE;
		tfs._token = null;
		tfs._channel = Token.DEFAULT_CHANNEL;
		tfs._text = null;
		tfs._hitEOF = false;
		assertFalse(tfs.tryFastSkipAdvance(nonStaticDs0, 0, 1, 3, 1, 1)); // !ds0.isStaticLexerStart()
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 1, 1, 3, 1, 1));    // !(acceptIndex > startIndex)
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 3, 3, 1, 3));    // !(acceptIndex < limit)
		tfs._hitEOF = true;
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _hitEOF
		tfs._hitEOF = false;
		tfs._type = 5;
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _type != INVALID_TYPE
		tfs._type = Token.INVALID_TYPE;
		tfs._token = new CommonToken(1, "x");
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _token != null
		tfs._token = null;
		tfs._channel = Token.HIDDEN_CHANNEL;
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _channel != DEFAULT_CHANNEL
		tfs._channel = Token.DEFAULT_CHANNEL;
		tfs._text = "x";
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _text != null
		tfs._text = null;
		tfs._tokenStartCharIndex = 99;
		assertFalse(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));    // _tokenStartCharIndex != startIndex
		tfs._tokenStartCharIndex = 0;
		assertTrue(tfs.tryFastSkipAdvance(staticDs0, 0, 1, 3, 2, 5));     // all true!
		assertEquals(1, tfs._tokenStartCharIndex);
		assertEquals(2, tfs._tokenStartLine);
		assertEquals(5, tfs._tokenStartCharPositionInLine);
	}

	@Test
	public void testFastSkipStartFlagsAndForwardJdk8ScanBranches() {
		// 1. CodePointCharStream.isCompactStringsSpecVersion, fromString(..., boolean), and forward len-7 fromStringJdk8Scan
		assertFalse(CodePointCharStream.isCompactStringsSpecVersion("1.8"));
		assertTrue(CodePointCharStream.isCompactStringsSpecVersion("25"));

		CodePointCharStream compactAscii = CodePointCharStream.fromString("abcdefghij", "compact-ascii", true);
		assertEquals(10, compactAscii.size());
		assertEquals('a', compactAscii.LA(1));
		CodePointCharStream compactSupp = CodePointCharStream.fromString("ab\uD83D\uDE00cd", "compact-supp", true);
		assertEquals(5, compactSupp.size());
		assertEquals(0x1F600, compactSupp.LA(3));

		String[] bmpSamples = new String[] {
			"",
			"abc",
			"abcdefgh",
			"abcdefghijk",
			"abcdefgh\u00E9\u4E2D\uD7FF",
			"\u5800\u8000abcdef" // high bits trigger (or & 0xD800) == 0xD800 false-positive fallback cleanly
		};
		for (int i = 0; i < bmpSamples.length; i++) {
			String sample = bmpSamples[i];
			CodePointCharStream cs = CodePointCharStream.fromString(sample, "bmp-" + i, false);
			assertEquals(sample.length(), cs.size());
			assertEquals(sample, cs.getText(org.antlr.v4.runtime.misc.Interval.of(0, sample.length() - 1)));
		}
		CodePointCharStream jdk8Supp = CodePointCharStream.fromString("abcdefgh\uD83D\uDE00z", "jdk8-supp", false);
		assertEquals(10, jdk8Supp.size());
		assertEquals(0x1F600, jdk8Supp.LA(9));

		// 2. DFAState fast-skip flags, idempotent markStaticLexerStart, and @NotNull asciiEdges boundaries
		final org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState> wideEmpty =
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		final org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState> ctxEmpty =
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(-1, 1);

		ATN dfaAtn = buildRichLexerATN();
		org.antlr.v4.runtime.atn.ATNConfigSet cfgA = new org.antlr.v4.runtime.atn.ATNConfigSet();
		cfgA.add(org.antlr.v4.runtime.atn.ATNConfig.create(dfaAtn.ruleToStartState[0], 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL));
		DFAState stateA = new DFAState(wideEmpty, ctxEmpty, cfgA);
		assertFalse(stateA.isStaticLexerStart());
		stateA.markStaticLexerStart();
		assertTrue(stateA.isStaticLexerStart());
		stateA.markStaticLexerStart(); // idempotent second call
		assertTrue(stateA.isStaticLexerStart());

		// Unpopulated lexer state holds EMPTY_FAST_EDGES (length 0); null target on unset slot is a no-op
		assertEquals(null, stateA.getLexerTarget(IntStream.EOF));
		assertEquals(null, stateA.getLexerTarget('a'));
		assertEquals(null, stateA.getLexerTarget(200));
		stateA.setTarget('a', null);
		assertEquals(null, stateA.getLexerTarget('a'));

		org.antlr.v4.runtime.atn.ATNConfigSet cfgB = new org.antlr.v4.runtime.atn.ATNConfigSet();
		cfgB.add(org.antlr.v4.runtime.atn.ATNConfig.create(dfaAtn.ruleToStartState[1], 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL));
		DFAState stateB = new DFAState(wideEmpty, ctxEmpty, cfgB);
		stateA.setTarget('a', stateB);
		assertEquals(stateB, stateA.getLexerTarget('a'));
		assertEquals(null, stateA.getLexerTarget('b'));
		stateA.setTarget('a', stateB); // fast-path repeat hit
		stateA.setTarget('b', null);   // populated asciiEdges (prev.length != 0) with prev[symbol] == target == null

		// 3. DFA.initStaticFastSkipLo + addState flag propagation (null s0, non-null s0, and putIfAbsent collisions)
		DFA testDfa = new DFA(dfaAtn.modeToStartState.get(0), 0);
		testDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t')); // s0 == null
		assertEquals((1L << ' ') | (1L << '\t'), testDfa.getFastSkipLo());
		DFAState dupNonStatic = new DFAState(wideEmpty, ctxEmpty, cfgB);
		assertEquals(stateB, testDfa.addState(stateB));        // non-static + skip != 0
		assertEquals(stateB, testDfa.addState(dupNonStatic));  // existing != null, incoming !isStaticLexerStart

		DFA zeroSkipDfa = new DFA(dfaAtn.modeToStartState.get(0), 0);
		zeroSkipDfa.initStaticFastSkipLo(0L);
		DFAState zState = new DFAState(wideEmpty, ctxEmpty, cfgA);
		zState.markStaticLexerStart();
		DFAState zDup = new DFAState(wideEmpty, ctxEmpty, cfgA);
		zDup.markStaticLexerStart();
		assertEquals(zState, zeroSkipDfa.addState(zState));    // static + skip == 0
		assertEquals(zState, zeroSkipDfa.addState(zDup));      // existing != null + skip == 0

		testDfa.s0.set(stateA);
		testDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'));
		assertTrue(stateA.hasFastSkipSpaceTabOnly());
		assertFalse(stateA.hasFastSkipAny());
		assertEquals(stateA, testDfa.addState(stateA));

		DFAState dupStatic = new DFAState(wideEmpty, ctxEmpty, cfgA);
		dupStatic.markStaticLexerStart();
		assertEquals(stateA, testDfa.addState(dupStatic));     // existing != null, static + skip != 0
		assertTrue(stateA.hasFastSkipSpaceTabOnly());

		testDfa.initStaticFastSkipLo(((1L << ' ') | (1L << '\t')) | (1L << '\r'));
		assertFalse(stateA.hasFastSkipSpaceTabOnly());
		assertTrue(stateA.hasFastSkipAny());

		testDfa.initStaticFastSkipLo(1L << ' ');
		assertFalse(stateA.hasFastSkipSpaceTabOnly());
		assertTrue(stateA.hasFastSkipAny());

		testDfa.initStaticFastSkipLo(0L);
		assertFalse(stateA.hasFastSkipSpaceTabOnly());
		assertFalse(stateA.hasFastSkipAny());

		// Cover non-lexer EMPTY_FAST_EDGES getLexerTarget fallthrough and getActiveAsciiSelfLoopSnapshot states
		DFAState nonLexerState = new DFAState(new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(-1, 10), ctxEmpty, cfgA);
		assertEquals(null, nonLexerState.getLexerTarget('a'));
		assertEquals(null, stateA.getActiveAsciiSelfLoopSnapshot());
		stateA.initStaticAsciiSelfLoop(1L << 'a', 0L, false);
		assertEquals(null, stateA.getActiveAsciiSelfLoopSnapshot());
		stateA.setTarget('a', stateA);
		assertNotNull(stateA.getActiveAsciiSelfLoopSnapshot());

		// 4. execString Grammar 1: WS : [ \t]+ -> skip ; NL : '\r'? '\n' ; ID : [a-z\u4e00-\u9fff]+ ;
		// Exercises hasFastSkipSpaceTabOnly() with ' ', '\t', non-ws ASCII, '\r', '\u4e2d', EOF, and !isDefaultSkipEligible()
		final ATN spaceTabAtn = new ATN(ATNType.LEXER, 3);
		TokensStartState stStart = new TokensStartState(); stStart.ruleIndex = -1; spaceTabAtn.addState(stStart);
		RuleStartState stWsS = new RuleStartState(); stWsS.ruleIndex = 0; RuleStopState stWsE = new RuleStopState(); stWsE.ruleIndex = 0; stWsS.stopState = stWsE;
		BasicState stWsL = new BasicState(); stWsL.ruleIndex = 0;
		RuleStartState stNlS = new RuleStartState(); stNlS.ruleIndex = 1; RuleStopState stNlE = new RuleStopState(); stNlE.ruleIndex = 1; stNlS.stopState = stNlE;
		BasicState stNlOpt = new BasicState(); stNlOpt.ruleIndex = 1;
		RuleStartState stIdS = new RuleStartState(); stIdS.ruleIndex = 2; RuleStopState stIdE = new RuleStopState(); stIdE.ruleIndex = 2; stIdS.stopState = stIdE;
		BasicState stIdL = new BasicState(); stIdL.ruleIndex = 2;
		spaceTabAtn.addState(stWsS); spaceTabAtn.addState(stWsL); spaceTabAtn.addState(stWsE);
		spaceTabAtn.addState(stNlS); spaceTabAtn.addState(stNlOpt); spaceTabAtn.addState(stNlE);
		spaceTabAtn.addState(stIdS); spaceTabAtn.addState(stIdL); spaceTabAtn.addState(stIdE);
		IntervalSet stWsSet = IntervalSet.of(' '); stWsSet.add('\t');
		stWsS.addTransition(new SetTransition(stWsL, stWsSet));
		stWsL.addTransition(new SetTransition(stWsL, stWsSet));
		stWsL.addTransition(new ActionTransition(stWsE, 0, 0, false));
		stNlS.addTransition(new AtomTransition(stNlOpt, '\r'));
		stNlS.addTransition(new EpsilonTransition(stNlOpt));
		stNlOpt.addTransition(new AtomTransition(stNlE, '\n'));
		IntervalSet stIdSet = IntervalSet.of('a', 'z'); stIdSet.add('\u4e00', '\u9fff');
		stIdS.addTransition(new SetTransition(stIdL, stIdSet));
		stIdL.addTransition(new SetTransition(stIdL, stIdSet));
		stIdL.addTransition(new EpsilonTransition(stIdE));
		stStart.addTransition(new EpsilonTransition(stWsS));
		stStart.addTransition(new EpsilonTransition(stNlS));
		stStart.addTransition(new EpsilonTransition(stIdS));
		spaceTabAtn.ruleToStartState = new RuleStartState[] { stWsS, stNlS, stIdS };
		spaceTabAtn.ruleToStopState = new RuleStopState[] { stWsE, stNlE, stIdE };
		spaceTabAtn.ruleToTokenType = new int[] { 1, 2, 3 };
		spaceTabAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		spaceTabAtn.defineMode("DEFAULT_MODE", stStart);
		spaceTabAtn.clearDFA();

		Lexer spaceTabLex = new Lexer(CharStreams.fromString("  \ta \t  b \t\r\n  \t\u4e2d\t c  \t")) {
			{ _interp = new LexerATNSimulator(this, spaceTabAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "SpaceTab.g4"; }
			@Override public ATN getATN() { return spaceTabAtn; }
		};
		assertEquals("a", spaceTabLex.nextToken().getText());
		DFAState spaceTabDs0 = spaceTabAtn.modeToDFA[0].s0.get();
		assertNotNull(spaceTabDs0);
		assertTrue(spaceTabDs0.hasFastSkipSpaceTabOnly());
		assertFalse(spaceTabDs0.hasFastSkipAny());
		assertEquals("b", spaceTabLex.nextToken().getText());
		assertEquals("\r\n", spaceTabLex.nextToken().getText());
		assertEquals("\u4e2d", spaceTabLex.nextToken().getText());
		assertEquals("c", spaceTabLex.nextToken().getText());
		assertEquals(Token.EOF, spaceTabLex.nextToken().getType());
		assertEquals(Token.EOF, spaceTabLex.nextToken().getType());

		Lexer spaceTabNoSkip = new Lexer(CharStreams.fromString("\t  a")) {
			{ _interp = new LexerATNSimulator(this, spaceTabAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "NL", "ID" }; }
			@Override public String getGrammarFileName() { return "SpaceTabNoSkip.g4"; }
			@Override public ATN getATN() { return spaceTabAtn; }
			@Override public void skip() { super.skip(); }
		};
		assertEquals("a", spaceTabNoSkip.nextToken().getText());

		// 5. execString Grammar 2: WS : [ \t\r\n]+ -> skip ; BANG : '!' ; ID : [a-z\u4e00-\u9fff]+ ;
		// Exercises hasFastSkipAny() + skipLeadingWhitespace() with EOF, '>= 64', '< 64 non-skip !', '\n', '\r', '\u4e2d', trailing WS, and !isDefaultSkipEligible()
		final ATN anySkipAtn = new ATN(ATNType.LEXER, 3);
		TokensStartState anyStart = new TokensStartState(); anyStart.ruleIndex = -1; anySkipAtn.addState(anyStart);
		RuleStartState anyWsS = new RuleStartState(); anyWsS.ruleIndex = 0; RuleStopState anyWsE = new RuleStopState(); anyWsE.ruleIndex = 0; anyWsS.stopState = anyWsE;
		BasicState anyWsL = new BasicState(); anyWsL.ruleIndex = 0;
		RuleStartState anyBangS = new RuleStartState(); anyBangS.ruleIndex = 1; RuleStopState anyBangE = new RuleStopState(); anyBangE.ruleIndex = 1; anyBangS.stopState = anyBangE;
		RuleStartState anyIdS = new RuleStartState(); anyIdS.ruleIndex = 2; RuleStopState anyIdE = new RuleStopState(); anyIdE.ruleIndex = 2; anyIdS.stopState = anyIdE;
		BasicState anyIdL = new BasicState(); anyIdL.ruleIndex = 2;
		anySkipAtn.addState(anyWsS); anySkipAtn.addState(anyWsL); anySkipAtn.addState(anyWsE);
		anySkipAtn.addState(anyBangS); anySkipAtn.addState(anyBangE);
		anySkipAtn.addState(anyIdS); anySkipAtn.addState(anyIdL); anySkipAtn.addState(anyIdE);
		IntervalSet anyWsSet = IntervalSet.of(' '); anyWsSet.add('\t'); anyWsSet.add('\r'); anyWsSet.add('\n');
		anyWsS.addTransition(new SetTransition(anyWsL, anyWsSet));
		anyWsL.addTransition(new SetTransition(anyWsL, anyWsSet));
		anyWsL.addTransition(new ActionTransition(anyWsE, 0, 0, false));
		anyBangS.addTransition(new AtomTransition(anyBangE, '!'));
		anyIdS.addTransition(new SetTransition(anyIdL, stIdSet));
		anyIdL.addTransition(new SetTransition(anyIdL, stIdSet));
		anyIdL.addTransition(new EpsilonTransition(anyIdE));
		anyStart.addTransition(new EpsilonTransition(anyWsS));
		anyStart.addTransition(new EpsilonTransition(anyBangS));
		anyStart.addTransition(new EpsilonTransition(anyIdS));
		anySkipAtn.ruleToStartState = new RuleStartState[] { anyWsS, anyBangS, anyIdS };
		anySkipAtn.ruleToStopState = new RuleStopState[] { anyWsE, anyBangE, anyIdE };
		anySkipAtn.ruleToTokenType = new int[] { 1, 2, 3 };
		anySkipAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		anySkipAtn.defineMode("DEFAULT_MODE", anyStart);
		anySkipAtn.clearDFA();

		Lexer anyLex = new Lexer(CharStreams.fromString("!\n  a \n!b\n\r\nc\n\u4e2d\n ")) {
			{ _interp = new LexerATNSimulator(this, anySkipAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "BANG", "ID" }; }
			@Override public String getGrammarFileName() { return "AnySkip.g4"; }
			@Override public ATN getATN() { return anySkipAtn; }
		};
		assertEquals("!", anyLex.nextToken().getText());
		DFAState anyDs0 = anySkipAtn.modeToDFA[0].s0.get();
		assertNotNull(anyDs0);
		assertFalse(anyDs0.hasFastSkipSpaceTabOnly());
		assertTrue(anyDs0.hasFastSkipAny());
		Token aTok = anyLex.nextToken();
		assertEquals("a", aTok.getText());
		assertEquals(2, aTok.getLine());
		assertEquals(2, aTok.getCharPositionInLine());
		Token bangTok = anyLex.nextToken();
		assertEquals("!", bangTok.getText());
		assertEquals(3, bangTok.getLine());
		assertEquals(0, bangTok.getCharPositionInLine());
		assertEquals("b", anyLex.nextToken().getText());
		Token cTok = anyLex.nextToken();
		assertEquals("c", cTok.getText());
		assertEquals(5, cTok.getLine());
		assertEquals("\u4e2d", anyLex.nextToken().getText());
		assertEquals(Token.EOF, anyLex.nextToken().getType());
		assertEquals(Token.EOF, anyLex.nextToken().getType());
		anyLex.setInputStream(CharStreams.fromString(""));
		assertEquals(Token.EOF, anyLex.nextToken().getType());

		Lexer anyNoSkip = new Lexer(CharStreams.fromString(" a")) {
			{ _interp = new LexerATNSimulator(this, anySkipAtn); }
			@Override public String[] getRuleNames() { return new String[] { "WS", "BANG", "ID" }; }
			@Override public String getGrammarFileName() { return "AnyNoSkip.g4"; }
			@Override public ATN getATN() { return anySkipAtn; }
			@Override public void skip() { super.skip(); }
		};
		assertEquals("a", anyNoSkip.nextToken().getText());
	}
}
