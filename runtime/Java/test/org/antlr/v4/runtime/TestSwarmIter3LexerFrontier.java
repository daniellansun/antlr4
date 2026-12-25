/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Iteration 3 {@link CodePointFrontierScanner} cold-DFA in-place
 * edge resolution, {@code readyStartState} gating, atomic rollback after cold
 * edge installation, inline single-space / multi-line leading skip soundness,
 * and semantic-predicate coordinate visibility.
 */
public class TestSwarmIter3LexerFrontier {

	@Test
	public void testNextStringTokenRejectsColdClearDfaAndIneligibleStates() {
		ATN atn = buildJavaLikeAtn(false);
		CodePointCharStream.CodePointStringCharStream cs =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("alpha;");
		LexerInterpreter lex = newLexer(atn, cs);
		// Cold cleared DFA has s0 == null -> nextStringToken returns null without mutating position
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0));
		assertEquals(0, cs.position);

		// Warm 1 token so s0 exists
		assertEquals(1, lex.nextToken().getType());
		DFAState ds0 = atn.modeToDFA[0].s0.get();
		assertNotNull(ds0);

		// Non-default channel, _hitEOF, _token != null, _text != null all return null
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, 1, false, 0));
		lex._hitEOF = true;
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0));
		lex._hitEOF = false;
		lex._token = new CommonToken(1);
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0));
		lex._token = null;
		lex._text = "override";
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0));
		lex._text = null;

		// clearDFA() resets s0 == null -> nextStringToken returns null again
		atn.clearDFA();
		assertNull(CodePointFrontierScanner.nextStringToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0));
	}

	@Test
	public void testColdDfaInPlaceResolutionMatchesReferenceFromScratchForStreamingAndFill() {
		ATN skipAtn = buildJavaLikeAtn(false);
		ATN hiddenAtn = buildJavaLikeAtn(true);

		String sample = "alpha beta (gamma); == \"hello\tworld\"\n    delta // line \u00a9\r\n/* multi\n * block */\n  omega";
		// Start completely cold (zero pre-warming!) for both streaming and cts.fill() cold batching
		assertParityFromCold(skipAtn, sample, false, false);
		skipAtn.clearDFA();
		assertParityFromCold(skipAtn, sample, false, true);
		skipAtn.clearDFA();
		// Seed only ds0 with a single ';' token so ds0 is non-null with almost all edges cold!
		newLexer(skipAtn, CharStreams.fromString(";")).nextToken();
		assertParityFromCold(skipAtn, sample, false, false);

		// Same cold-start parity for hidden-channel discard (both streaming and fill())
		assertParityFromCold(hiddenAtn, sample, true, false);
		hiddenAtn.clearDFA();
		assertParityFromCold(hiddenAtn, sample, true, true);
	}

	@Test
	public void testAtomicRollbackAfterColdEdgeFollowedByNonAsciiBailout() {
		ATN atn = buildJavaLikeAtn(false);
		// Seed ONLY ds0 with ';' so '/' and '*' are cold edges!
		newLexer(atn, CharStreams.fromString(";")).nextToken();
		DFAState ds0 = atn.modeToDFA[0].s0.get();
		assertNotNull(ds0);
		assertNull(ds0.getLexerTarget('/'));

		String text = "   /* cold \u00e9 */ alpha";
		CodePointCharStream.CodePointStringCharStream input =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(text);
		LexerInterpreter lex = newLexer(atn, input);
		LexerATNSimulator interp = lex.getInterpreter();

		// scanAsciiToken resolves cold edges for ' ', '/', '*' then hits '\u00e9' -> MUST bail atomically!
		CommonToken ct = CodePointFrontierScanner.scanAsciiToken(lex, input, ds0, -1, true);
		assertNull(ct);
		assertEquals("input.position must remain untouched after cold-edge + non-ASCII bailout", 0, input.position);
		assertEquals("interp line must remain untouched", 1, interp.getLine());
		assertEquals("interp col must remain untouched", 0, interp.getCharPositionInLine());
		// Cold edge for '/' WAS installed into the DFA during resolveColdEdge
		assertNotNull(ds0.getLexerTarget('/'));

		// Subsequent CommonTokenStream parse produces exact parity
		assertParityFromCold(atn, text, false, false);

		// >=256-char token on emitToken=false populates recog for emitMatchedPackedAfterFlat (preserving L3 compact overflow)
		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 300; i++) {
			longId.append('a');
		}
		CommonTokenStream longFill = new CommonTokenStream(
			newLexer(atn, CharStreams.fromString("alpha " + longId.toString() + " beta")));
		longFill.fill();
		assertTrue("Page 0 must remain compact despite >=256-char token in cold fill()",
			longFill.fastTokens.isCompactPackedPage(0));
		assertEquals(300, longFill.get(1).getStopIndex() - longFill.get(1).getStartIndex() + 1);
	}

	@Test
	public void testColdEdgePredicateObservesExactTokenStartAndBailsOnMutation() {
		ATN atn = buildPredicatedAsciiAtn();
		// Seed ds0 with 'a' so 'p' is a cold predicated edge
		final int[] observedStart = { -1, -1, -1 };
		final boolean[] mutateText = { false };
		LexerInterpreter seeder = newPredLexer(atn, CharStreams.fromString("a"), observedStart, mutateText);
		assertEquals(1, seeder.nextToken().getType());

		// Advance 2 lines + 3 spaces before 'p' -> predicate must see startIndex=5, line=2, col=3!
		String input = "a\n   px";
		CodePointCharStream.CodePointStringCharStream cs =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(input);
		LexerInterpreter lex = newPredLexer(atn, cs, observedStart, mutateText);
		CommonTokenStream cts = new CommonTokenStream(lex);
		assertEquals(1, cts.LT(1).getType());
		cts.consume();
		assertEquals(2, cts.LT(1).getType());
		assertEquals(5, observedStart[0]);
		assertEquals(2, observedStart[1]);
		assertEquals(3, observedStart[2]);

		// If a predicate mutates recog._text, _type, _channel, or _hitEOF during resolveColdEdge, scanAsciiToken must bail atomically
		atn.clearDFA();
		newPredLexer(atn, CharStreams.fromString("a"), observedStart, new boolean[] { false }).nextToken();
		mutateText[0] = true;
		CodePointCharStream.CodePointStringCharStream cs2 =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("   px");
		LexerInterpreter lex2 = newPredLexer(atn, cs2, observedStart, mutateText);
		DFAState ds0 = atn.modeToDFA[0].s0.get();
		assertNotNull(ds0);
		assertNull(CodePointFrontierScanner.scanAsciiToken(lex2, cs2, ds0, -1, true));
		assertEquals(0, cs2.position);

		// Space followed by CRLF blank lines ("  \r\n\r\n    foo") must resolve directly via skipLeadingRun with exact coordinates
		ATN javaAtn = buildJavaLikeAtn(false);
		for (int i = 0; i < 4; i++) {
			CommonTokenStream w = new CommonTokenStream(newLexer(javaAtn, CharStreams.fromString("foo \r\n bar\n")));
			while (w.LA(1) != Token.EOF) {
				w.consume();
			}
		}
		CodePointCharStream.CodePointStringCharStream crlfIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("  \r\n\r\n    foo");
		LexerInterpreter crlfLex = newLexer(javaAtn, crlfIn);
		CommonToken crlfTok = CodePointFrontierScanner.nextStringToken(crlfLex, crlfIn, Token.DEFAULT_CHANNEL, false, 0);
		assertNotNull("Space-then-CRLF whitespace run must be handled directly by nextStringToken", crlfTok);
		assertEquals(1, crlfTok.getType());
		assertEquals(10, crlfTok.getStartIndex());
		assertEquals(3, crlfTok.getLine());
		assertEquals(4, crlfTok.getCharPositionInLine());
		assertParityFromCold(javaAtn, "  \r\n\r\n    foo  \r\n  bar", false, false);
	}

	@Test
	public void testTabOnlySkipGrammarDoesNotFalselySkipSpace() {
		ATN tabOnly = buildTabOnlySkipAtn();
		// Warm DFA
		for (int i = 0; i < 4; i++) {
			CommonTokenStream w = new CommonTokenStream(newLexer(tabOnly, CharStreams.fromString("\tabc def\t")));
			while (w.LA(1) != Token.EOF) {
				w.consume();
			}
		}
		assertParityFromCold(tabOnly, "\t alpha beta \t\tgamma ", false, false);
		assertParityFromCold(tabOnly, "\t alpha beta \t\tgamma ", false, true);
	}

	private static void assertParityFromCold(ATN atn, String input, boolean discardOffChannel, boolean useFill) {
		List<Token> ref = new ArrayList<Token>();
		LexerInterpreter refLex = newLexer(atn, CharStreams.fromString(input));
		Token t;
		do {
			t = refLex.nextToken();
			if (t.getType() == Token.EOF || t.getChannel() == Token.DEFAULT_CHANNEL) {
				ref.add(t);
			}
		} while (t.getType() != Token.EOF);

		CommonTokenStream cts = new CommonTokenStream(newLexer(atn, CharStreams.fromString(input)));
		if (discardOffChannel) {
			cts.setDiscardOffChannelTokens(true);
		}
		if (useFill) {
			cts.fill();
		}
		List<Token> actual = new ArrayList<Token>();
		while (true) {
			Token lt1 = cts.LT(1);
			cts.LA(2);
			actual.add(lt1);
			if (lt1.getType() == Token.EOF) {
				break;
			}
			cts.consume();
		}
		assertEquals(ref.size(), actual.size());
		for (int i = 0; i < ref.size(); i++) {
			Token a = ref.get(i);
			Token b = actual.get(i);
			assertEquals("type@" + i, a.getType(), b.getType());
			assertEquals("ch@" + i, a.getChannel(), b.getChannel());
			assertEquals("start@" + i, a.getStartIndex(), b.getStartIndex());
			assertEquals("stop@" + i, a.getStopIndex(), b.getStopIndex());
			assertEquals("line@" + i, a.getLine(), b.getLine());
			assertEquals("col@" + i, a.getCharPositionInLine(), b.getCharPositionInLine());
			assertEquals("text@" + i, a.getText(), b.getText());
		}
	}

	private static LexerInterpreter newLexer(ATN atn, CharStream input) {
		int n = atn.ruleToTokenType.length;
		List<String> names = new ArrayList<String>(n);
		for (int i = 0; i < n; i++) {
			names.add("T" + (i + 1));
		}
		return new LexerInterpreter("Iter3.g4", VocabularyImpl.EMPTY_VOCABULARY,
			names, Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"), atn, input);
	}

	private static LexerInterpreter newPredLexer(ATN atn, CharStream input,
												 final int[] observedStart, final boolean[] mutateText) {
		return new LexerInterpreter("Pred3.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("A", "PX", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, input) {
			@Override
			public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				observedStart[0] = _tokenStartCharIndex;
				observedStart[1] = _tokenStartLine;
				observedStart[2] = _tokenStartCharPositionInLine;
				if (mutateText[0]) {
					_text = "mutated";
				}
				return true;
			}
		};
	}

	private static ATN buildPredicatedAsciiAtn() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];

		// 0: 'a'
		starts[0] = addRule(atn, start, 0);
		stops[0] = starts[0].stopState;
		BasicState aMid = addState(atn, 0);
		starts[0].addTransition(new AtomTransition(aMid, 'a'));
		aMid.addTransition(new EpsilonTransition(stops[0]));

		// 1: 'p' {pred}? 'x'
		starts[1] = addRule(atn, start, 1);
		stops[1] = starts[1].stopState;
		BasicState p1 = addState(atn, 1);
		BasicState p2 = addState(atn, 1);
		BasicState p3 = addState(atn, 1);
		starts[1].addTransition(new AtomTransition(p1, 'p'));
		p1.addTransition(new PredicateTransition(p2, 1, 0, false));
		p2.addTransition(new AtomTransition(p3, 'x'));
		p3.addTransition(new EpsilonTransition(stops[1]));

		// 2: WS [ \n]+ -> skip
		starts[2] = addRule(atn, start, 2);
		stops[2] = starts[2].stopState;
		BasicState wsMid = addState(atn, 2);
		BasicState wsAct = addState(atn, 2);
		IntervalSet ws = IntervalSet.of(' ');
		ws.add('\n');
		starts[2].addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new ActionTransition(wsAct, 2, 0, false));
		wsAct.addTransition(new EpsilonTransition(stops[2]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildTabOnlySkipAtn() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];

		// 0: ID [a-z]+
		starts[0] = addRule(atn, start, 0);
		stops[0] = starts[0].stopState;
		BasicState idMid = addState(atn, 0);
		starts[0].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[0]));

		// 1: SPACE ' ' (significant token!)
		starts[1] = addRule(atn, start, 1);
		stops[1] = starts[1].stopState;
		BasicState spMid = addState(atn, 1);
		starts[1].addTransition(new AtomTransition(spMid, ' '));
		spMid.addTransition(new EpsilonTransition(stops[1]));

		// 2: TAB '\t'+ -> skip
		starts[2] = addRule(atn, start, 2);
		stops[2] = starts[2].stopState;
		BasicState tMid = addState(atn, 2);
		BasicState tAct = addState(atn, 2);
		starts[2].addTransition(new AtomTransition(tMid, '\t'));
		tMid.addTransition(new AtomTransition(tMid, '\t'));
		tMid.addTransition(new ActionTransition(tAct, 2, 0, false));
		tAct.addTransition(new EpsilonTransition(stops[2]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildJavaLikeAtn(boolean hiddenChannel) {
		ATN atn = new ATN(ATNType.LEXER, 9);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState[] starts = new RuleStartState[9];
		RuleStopState[] stops = new RuleStopState[9];
		int[] types = { 1, 2, 3, 4, 5, 6, 7, 8, 9 };

		starts[0] = addRule(atn, start, 0);
		stops[0] = starts[0].stopState;
		BasicState idMid = addState(atn, 0);
		starts[0].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[0]));

		addCharRule(atn, start, starts, stops, 1, '(');
		addCharRule(atn, start, starts, stops, 2, ')');
		addCharRule(atn, start, starts, stops, 3, ';');

		starts[4] = addRule(atn, start, 4);
		stops[4] = starts[4].stopState;
		BasicState eq1 = addState(atn, 4);
		BasicState eq2 = addState(atn, 4);
		starts[4].addTransition(new AtomTransition(eq1, '='));
		eq1.addTransition(new AtomTransition(eq2, '='));
		eq2.addTransition(new EpsilonTransition(stops[4]));

		starts[5] = addRule(atn, start, 5);
		stops[5] = starts[5].stopState;
		BasicState stBody = addState(atn, 5);
		BasicState stEnd = addState(atn, 5);
		starts[5].addTransition(new AtomTransition(stBody, '"'));
		IntervalSet strExcl = IntervalSet.of('"');
		strExcl.add('\r');
		strExcl.add('\n');
		stBody.addTransition(new NotSetTransition(stBody, strExcl));
		stBody.addTransition(new AtomTransition(stEnd, '"'));
		stEnd.addTransition(new EpsilonTransition(stops[5]));

		starts[6] = addRule(atn, start, 6);
		stops[6] = starts[6].stopState;
		BasicState lc1 = addState(atn, 6);
		BasicState lc2 = addState(atn, 6);
		BasicState lcAct = addState(atn, 6);
		starts[6].addTransition(new AtomTransition(lc1, '/'));
		lc1.addTransition(new AtomTransition(lc2, '/'));
		IntervalSet nlExcl = IntervalSet.of('\r');
		nlExcl.add('\n');
		lc2.addTransition(new NotSetTransition(lc2, nlExcl));
		lc2.addTransition(new ActionTransition(lcAct, 6, 0, false));
		lcAct.addTransition(new EpsilonTransition(stops[6]));

		starts[7] = addRule(atn, start, 7);
		stops[7] = starts[7].stopState;
		BasicState bc1 = addState(atn, 7);
		BasicState bcBody = addState(atn, 7);
		BasicState bcStar = addState(atn, 7);
		BasicState bcEnd = addState(atn, 7);
		BasicState bcAct = addState(atn, 7);
		starts[7].addTransition(new AtomTransition(bc1, '/'));
		bc1.addTransition(new AtomTransition(bcBody, '*'));
		bcBody.addTransition(new AtomTransition(bcStar, '*'));
		bcBody.addTransition(new NotSetTransition(bcBody, IntervalSet.of('*')));
		bcStar.addTransition(new AtomTransition(bcEnd, '/'));
		bcStar.addTransition(new AtomTransition(bcStar, '*'));
		IntervalSet starSlash = IntervalSet.of('*');
		starSlash.add('/');
		bcStar.addTransition(new NotSetTransition(bcBody, starSlash));
		bcEnd.addTransition(new ActionTransition(bcAct, 7, 0, false));
		bcAct.addTransition(new EpsilonTransition(stops[7]));

		starts[8] = addRule(atn, start, 8);
		stops[8] = starts[8].stopState;
		BasicState wsMid = addState(atn, 8);
		BasicState wsAct = addState(atn, 8);
		IntervalSet ws = IntervalSet.of(' ');
		ws.add('\t');
		ws.add('\r');
		ws.add('\n');
		ws.add('\f');
		starts[8].addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new ActionTransition(wsAct, 8, 0, false));
		wsAct.addTransition(new EpsilonTransition(stops[8]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = types;
		atn.lexerActions = new LexerAction[] {
			hiddenChannel ? new LexerChannelAction(Token.HIDDEN_CHANNEL) : LexerSkipAction.INSTANCE
		};
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static RuleStartState addRule(ATN atn, TokensStartState start, int ruleIndex) {
		RuleStartState rs = new RuleStartState();
		RuleStopState rp = new RuleStopState();
		rs.ruleIndex = ruleIndex;
		rp.ruleIndex = ruleIndex;
		rs.stopState = rp;
		atn.addState(rs);
		atn.addState(rp);
		start.addTransition(new EpsilonTransition(rs));
		return rs;
	}

	private static BasicState addState(ATN atn, int ruleIndex) {
		BasicState s = new BasicState();
		s.ruleIndex = ruleIndex;
		atn.addState(s);
		return s;
	}

	private static void addCharRule(ATN atn, TokensStartState start, RuleStartState[] starts,
									RuleStopState[] stops, int idx, char ch) {
		starts[idx] = addRule(atn, start, idx);
		stops[idx] = starts[idx].stopState;
		BasicState mid = addState(atn, idx);
		starts[idx].addTransition(new AtomTransition(mid, ch));
		mid.addTransition(new EpsilonTransition(stops[idx]));
	}
}
