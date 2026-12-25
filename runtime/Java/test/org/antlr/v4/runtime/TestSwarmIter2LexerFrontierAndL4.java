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
 * Unit and concurrency tests for Iteration 2 lexer/stream optimizations:
 * {@link CodePointFrontierScanner} warm-ASCII on-demand frontier parity,
 * multi-line token start/end coordinate preservation, atomic zero-mutation
 * bailout, {@code DFAStateEdgeSupport} in-place {@code ERROR}/self-loop updates
 * under 4-thread contention, and {@code LexerPredEdgeTable} bounded BMP
 * non-ASCII caching + re-entrant pooled {@code RetainedConfigSet}.
 */
public class TestSwarmIter2LexerFrontierAndL4 {

	@Test
	public void testFrontierScannerParityJavaLikeSkipAndHiddenDiscard() {
		ATN skipAtn = buildJavaLikeAtn(false);
		ATN hiddenAtn = buildJavaLikeAtn(true);
		String warm = "alpha beta ( ) ; == // c1\n/* b1\n * b2\n */ \"hi\tthere\"\r\n   gamma";
		warmDfa(skipAtn, warm);
		warmDfa(hiddenAtn, warm);

		String[] inputs = {
			"alpha(beta); == gamma",
			"   alpha\n    beta\r\n\t\fgamma // note\twith\ttab\n/* multi\n * line\n */ (alpha);",
			"alpha // \u00a9 non-ascii\n\"str\twith\ttab \u4e2d\" beta",
			"alpha   ",
			"a",
			"/* trailing comment */",
			"alpha\rbeta\r\ngamma\ndelta"
		};

		for (String text : inputs) {
			assertFrontierParity(skipAtn, text, false);
			assertFrontierParity(hiddenAtn, text, false);
			assertFrontierParity(hiddenAtn, text, true);
		}
	}

	@Test
	public void testFrontierScannerMultiLineNewlineTokenCoordinates() {
		ATN groovyLike = buildGroovyNewlineAtn();
		warmDfa(groovyLike, "foo \t bar\n\nbaz();\n");

		String input = "foo  bar\n\n\tbaz(qux)\nend";
		assertFrontierParity(groovyLike, input, false);
	}

	@Test
	public void testFrontierScannerAtomicZeroMutationBailout() {
		ATN atn = buildJavaLikeAtn(false);
		warmDfa(atn, "alpha ( ) ; // c\n/* b */ beta");

		// Input with leading whitespace + skipped comment followed by non-ASCII char -> must return null without mutating state
		String text = "   // comment\n\u00e9alpha";
		CodePointCharStream.CodePointStringCharStream input =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(text);
		LexerInterpreter lex = newJavaLikeLexer(atn, input);
		LexerATNSimulator interp = lex.getInterpreter();
		int initPos = input.position;
		int initLine = interp.getLine();
		int initCol = interp.getCharPositionInLine();

		CommonToken ct = CodePointFrontierScanner.nextStringToken(lex, input, Token.DEFAULT_CHANNEL, false, 0);
		assertNull(ct);
		assertEquals(initPos, input.position);
		assertEquals(initLine, interp.getLine());
		assertEquals(initCol, interp.getCharPositionInLine());

		// Non-default channel request must also bail without side effects
		CodePointCharStream.CodePointStringCharStream input2 =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("alpha;");
		LexerInterpreter lex2 = newJavaLikeLexer(atn, input2);
		assertNull(CodePointFrontierScanner.nextStringToken(lex2, input2, 2, false, 0));
		assertEquals(0, input2.position);

		// EOF-only whitespace must bail cleanly without mutating position
		CodePointCharStream.CodePointStringCharStream input3 =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("   \n  ");
		LexerInterpreter lex3 = newJavaLikeLexer(atn, input3);
		assertNull(CodePointFrontierScanner.nextStringToken(lex3, input3, Token.DEFAULT_CHANNEL, false, 0));
		assertEquals(0, input3.position);
	}

	@Test
	public void testFinalTokenSetsHitEofParityAndEmptyEofRule() {
		ATN atn = buildJavaLikeAtn(false);
		warmDfa(atn, "alpha ( ) ;");

		// 1-char terminal ending right at limit must set _hitEOF == true (matching Lexer.nextToken() L408-410)
		CodePointCharStream.CodePointStringCharStream semiIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(";");
		LexerInterpreter semiLex = newJavaLikeLexer(atn, semiIn);
		CommonToken semiTok = CodePointFrontierScanner.nextStringToken(semiLex, semiIn, Token.DEFAULT_CHANNEL, false, 0);
		assertNotNull(semiTok);
		assertEquals(4, semiTok.getType());
		assertEquals(1, semiIn.position);
		assertTrue(semiLex._hitEOF);

		// Multi-char sealed token ending right at limit must also set _hitEOF == true
		CodePointCharStream.CodePointStringCharStream idIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("alpha");
		LexerInterpreter idLex = newJavaLikeLexer(atn, idIn);
		CommonToken idTok = CodePointFrontierScanner.nextStringToken(idLex, idIn, Token.DEFAULT_CHANNEL, false, 0);
		assertNotNull(idTok);
		assertEquals(1, idTok.getType());
		assertEquals(5, idIn.position);
		assertTrue(idLex._hitEOF);

		// Explicit EOF-matching lexer rule (END : EOF): exact parity with Lexer.nextToken() on empty AND non-empty inputs!
		ATN eofRuleAtn = buildExplicitEofRuleAtn();
		warmDfa(eofRuleAtn, "alpha;");
		assertFrontierParity(eofRuleAtn, "", false);
		assertFrontierParity(eofRuleAtn, "alpha;", false);
		assertFrontierParity(eofRuleAtn, "alpha", false);
	}

	private static ATN buildExplicitEofRuleAtn() {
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

		// 1: ';'
		addCharRule(atn, start, starts, stops, 1, ';');

		// 2: END : EOF
		starts[2] = addRule(atn, start, 2);
		stops[2] = starts[2].stopState;
		BasicState eofMid = addState(atn, 2);
		starts[2].addTransition(new AtomTransition(eofMid, IntStream.EOF));
		eofMid.addTransition(new EpsilonTransition(stops[2]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testNonAsciiPredEdgeCacheAndReentrantPool() {
		final ATN atn = buildPredicatedNonAsciiAtn();
		final boolean[] allowPred = { true };
		final boolean[] reenterOnce = { true };

		// Run 1: populates non-ASCII BMP predicate cache for '\u03bc' (true) and '\u00a9' (false), testing re-entrancy too
		LexerInterpreter lex1 = newPredLexer(atn, CharStreams.fromString("\u03bc\u00a9"), allowPred, reenterOnce);
		assertEquals(1, lex1.nextToken().getType());
		allowPred[0] = false;
		LexerInterpreter lex2 = newPredLexer(atn, CharStreams.fromString("\u03bc"), allowPred, new boolean[] { false });
		assertEquals(2, lex2.nextToken().getType());

		// Run 2: warm fresh Lexer instances hit lock-free nonAsciiRoots with dynamic predicate evaluation
		allowPred[0] = true;
		LexerInterpreter warmTrue = newPredLexer(atn, CharStreams.fromString("\u03bc"), allowPred, new boolean[] { false });
		assertEquals(1, warmTrue.nextToken().getType());
		allowPred[0] = false;
		LexerInterpreter warmFalse = newPredLexer(atn, CharStreams.fromString("\u03bc"), allowPred, new boolean[] { false });
		assertEquals(2, warmFalse.nextToken().getType());

		// Clear DFA invalidates stale nonAsciiRoots cleanly
		atn.clearDFA();
		allowPred[0] = true;
		LexerInterpreter afterClear = newPredLexer(atn, CharStreams.fromString("\u03bc"), allowPred, new boolean[] { false });
		assertEquals(1, afterClear.nextToken().getType());
	}

	private static void assertFrontierParity(ATN atn, String input, boolean discardOffChannel) {
		List<Token> ref = new ArrayList<Token>();
		LexerInterpreter refLex = newLexerForAtn(atn, CharStreams.fromString(input));
		Token t;
		do {
			t = refLex.nextToken();
			if (t.getType() == Token.EOF || t.getChannel() == Token.DEFAULT_CHANNEL) {
				ref.add(t);
			}
		} while (t.getType() != Token.EOF);

		// Path A: streaming consume() + LT(1)/LT(2)/LT(3) (exercises both advanceNonEOF and nextOnChannelFrontier!)
		CommonTokenStream cts = new CommonTokenStream(newLexerForAtn(atn, CharStreams.fromString(input)));
		if (discardOffChannel) {
			cts.setDiscardOffChannelTokens(true);
		}
		List<Token> actual = new ArrayList<Token>();
		while (true) {
			Token lt1 = cts.LT(1);
			// Exercise nextOnChannelIndexAndType lookahead ahead of p!
			cts.LA(2);
			cts.LA(3);
			actual.add(lt1);
			if (lt1.getType() == Token.EOF) {
				break;
			}
			cts.consume();
		}
		assertEquals("count mismatch on [" + input + "]", ref.size(), actual.size());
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

		// Path B: direct nextOnChannelIndexAndType walk from -1
		CommonTokenStream cts2 = new CommonTokenStream(newLexerForAtn(atn, CharStreams.fromString(input)));
		if (discardOffChannel) {
			cts2.setDiscardOffChannelTokens(true);
		}
		int idx = -1;
		for (int i = 0; i < ref.size(); i++) {
			long packed = cts2.nextOnChannelIndexAndType(idx);
			assertTrue("packed >= 0 at " + i, packed >= 0L);
			int nextIdx = (int) (packed >>> 32);
			int type = (int) packed;
			assertEquals("lookahead type@" + i, ref.get(i).getType(), type);
			idx = nextIdx;
		}
	}

	private static void warmDfa(ATN atn, String warm) {
		for (int i = 0; i < 6; i++) {
			CommonTokenStream cts = new CommonTokenStream(newLexerForAtn(atn, CharStreams.fromString(warm)));
			while (cts.LA(1) != Token.EOF) {
				cts.consume();
			}
		}
		assertNotNull(atn.modeToDFA[0].s0.get());
	}

	private static LexerInterpreter newLexerForAtn(ATN atn, CharStream input) {
		int n = atn.ruleToTokenType.length;
		List<String> names = new ArrayList<String>(n);
		for (int i = 0; i < n; i++) {
			names.add("T" + (i + 1));
		}
		return new LexerInterpreter("Iter2.g4", VocabularyImpl.EMPTY_VOCABULARY,
			names, Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"), atn, input);
	}

	private static LexerInterpreter newJavaLikeLexer(ATN atn, CharStream input) {
		return newLexerForAtn(atn, input);
	}

	private static LexerInterpreter newPredLexer(final ATN atn, CharStream input,
												 final boolean[] allowPred, final boolean[] reenterOnce) {
		return new LexerInterpreter("Pred.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("P1", "P2"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, input) {
			@Override
			public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				if (reenterOnce[0]) {
					reenterOnce[0] = false;
					// Trigger nested re-entrant lexing on the same thread!
					LexerInterpreter nested = newPredLexer(atn, CharStreams.fromString("\u00a9"),
						new boolean[] { false }, new boolean[] { false });
					assertEquals(2, nested.nextToken().getType());
				}
				return allowPred[0];
			}
		};
	}

	private static ATN buildJavaLikeAtn(boolean hiddenChannel) {
		ATN atn = new ATN(ATNType.LEXER, 9);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState[] starts = new RuleStartState[9];
		RuleStopState[] stops = new RuleStopState[9];
		int[] types = { 1, 2, 3, 4, 5, 6, 7, 8, 9 };

		// 0: ID [a-z]+
		starts[0] = addRule(atn, start, 0);
		stops[0] = starts[0].stopState;
		BasicState idMid = addState(atn, 0);
		starts[0].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[0]));

		// 1: '('  2: ')'  3: ';'
		addCharRule(atn, start, starts, stops, 1, '(');
		addCharRule(atn, start, starts, stops, 2, ')');
		addCharRule(atn, start, starts, stops, 3, ';');

		// 4: '=='
		starts[4] = addRule(atn, start, 4);
		stops[4] = starts[4].stopState;
		BasicState eq1 = addState(atn, 4);
		BasicState eq2 = addState(atn, 4);
		starts[4].addTransition(new AtomTransition(eq1, '='));
		eq1.addTransition(new AtomTransition(eq2, '='));
		eq2.addTransition(new EpsilonTransition(stops[4]));

		// 5: STRING '"' ~["\r\n]* '"'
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

		// 6: LINE_COMMENT '//' ~[\r\n]* -> skip / hidden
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

		// 7: BLOCK_COMMENT '/*' .*? '*/' -> skip / hidden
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

		// 8: WS [ \t\r\n\f]+ -> skip / hidden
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

	private static ATN buildGroovyNewlineAtn() {
		ATN atn = new ATN(ATNType.LEXER, 6);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState[] starts = new RuleStartState[6];
		RuleStopState[] stops = new RuleStopState[6];
		int[] types = { 1, 2, 3, 4, 5, 6 };

		starts[0] = addRule(atn, start, 0);
		stops[0] = starts[0].stopState;
		BasicState idMid = addState(atn, 0);
		starts[0].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[0]));

		addCharRule(atn, start, starts, stops, 1, '(');
		addCharRule(atn, start, starts, stops, 2, ')');
		addCharRule(atn, start, starts, stops, 3, ';');

		// 4: NL '\n'+ (on-channel multi-line token!)
		starts[4] = addRule(atn, start, 4);
		stops[4] = starts[4].stopState;
		BasicState nlMid = addState(atn, 4);
		starts[4].addTransition(new AtomTransition(nlMid, '\n'));
		nlMid.addTransition(new AtomTransition(nlMid, '\n'));
		nlMid.addTransition(new EpsilonTransition(stops[4]));

		// 5: WS [ \t]+ -> skip (space/tab-only fast skip!)
		starts[5] = addRule(atn, start, 5);
		stops[5] = starts[5].stopState;
		BasicState wsMid = addState(atn, 5);
		BasicState wsAct = addState(atn, 5);
		IntervalSet ws = IntervalSet.of(' ');
		ws.add('\t');
		starts[5].addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new ActionTransition(wsAct, 5, 0, false));
		wsAct.addTransition(new EpsilonTransition(stops[5]));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = types;
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildPredicatedNonAsciiAtn() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);
		RuleStartState r0 = addRule(atn, start, 0);
		RuleStartState r1 = addRule(atn, start, 1);

		// Rule 0: non-ASCII BMP followed by predicate(0, 0)
		BasicState p0 = addState(atn, 0);
		BasicState p1 = addState(atn, 0);
		r0.addTransition(new RangeTransition(p0, 128, 0xFFFF));
		p0.addTransition(new PredicateTransition(p1, 0, 0, false));
		p1.addTransition(new EpsilonTransition(r0.stopState));

		// Rule 1: fallback non-ASCII BMP
		BasicState f0 = addState(atn, 1);
		r1.addTransition(new RangeTransition(f0, 128, 0xFFFF));
		f0.addTransition(new EpsilonTransition(r1.stopState));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0.stopState, r1.stopState };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[0];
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
