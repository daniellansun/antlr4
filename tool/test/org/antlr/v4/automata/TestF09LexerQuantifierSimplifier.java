/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializationOptions;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive unit tests for {@code F09-Lexer} ({@link LexerQuantifierSimplifier}
 * wired post-diagnostic inside {@link LexerATNFactory#createATN()}):
 * Error #153 preservation, {@code (A?)? -> A?} and {@code (A+)* -> A*} state
 * and decision reduction, multi-alt and transitive pure fragment handling,
 * non-greedy/action/predicate/recursive-fragment exclusions,
 * {@link ATNSerializer}/{@link ATNDeserializer} {@code verifyATN} round-trip,
 * and end-to-end {@link LexerInterpreter} token parity.
 */
public class TestF09LexerQuantifierSimplifier {

	private static LexerGrammar compileLexerGrammar(String text, ErrorQueue eq) throws Exception {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(eq);
		LexerGrammar g = new LexerGrammar(tool, tool.parseGrammarFromString(text));
		g.fileName = "TestF09.g4";
		tool.process(g, false);
		return g;
	}

	private static ATN roundTripVerify(LexerGrammar g) {
		assertNotNull("Expected non-null lexer ATN", g.atn);
		char[] serialized = ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames()));
		ATNDeserializationOptions opts = new ATNDeserializationOptions();
		opts.setVerifyATN(true);
		opts.setOptimize(true);
		ATN deserialized = new ATNDeserializer(opts).deserialize(serialized);
		assertEquals(g.atn.ruleToTokenType.length, deserialized.ruleToTokenType.length);
		assertArrayEquals(g.atn.ruleToTokenType, deserialized.ruleToTokenType);
		for (int i = 0; i < g.atn.decisionToState.size(); i++) {
			DecisionState d = g.atn.decisionToState.get(i);
			assertEquals("Decision numbering must be contiguous", i, d.decision);
			assertTrue(d.stateNumber >= 0 && d.stateNumber < g.atn.states.size());
			assertEquals(d, g.atn.states.get(d.stateNumber));
		}
		DFA[] dfas = g.atn.getDecisionToDFA();
		assertEquals("decisionToDFA length must match decisionToState size",
			g.atn.decisionToState.size(), dfas.length);
		for (int i = 0; i < dfas.length; i++) {
			assertEquals("DFA decision index must match", i, dfas[i].decision);
			assertEquals("DFA start state must match decisionToState",
				g.atn.decisionToState.get(i), dfas[i].atnStartState);
		}
		assertNotNull("getDfaStats must succeed cleanly under -ea", g.atn.getDfaStats());
		for (int i = 0; i < g.atn.states.size(); i++) {
			ATNState st = g.atn.states.get(i);
			assertNotNull("optimizeStates must compact null holes", st);
			assertEquals("optimizeStates must renumber stateNumber contiguously", i, st.stateNumber);
		}
		return deserialized;
	}

	private static List<String> lexAll(LexerGrammar g, ATN atn, String input) {
		LexerInterpreter lex = g.createLexerInterpreter(CharStreams.fromString(input));
		assertNotNull(atn);
		List<String> out = new ArrayList<String>();
		while (true) {
			Token tok = lex.nextToken();
			out.add(tok.getType() + ":" + tok.getStartIndex() + ":" + tok.getStopIndex()
				+ ":" + tok.getLine() + ":" + tok.getCharPositionInLine() + ":" + tok.getText());
			if (tok.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	private static List<String> lexWithDeserialized(LexerGrammar g, ATN deserialized, String input) {
		LexerInterpreter lex = new LexerInterpreter(
			g.fileName,
			g.getVocabulary(),
			Arrays.asList(g.getRuleNames()),
			Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN"),
			new ArrayList<String>(g.modes.keySet()),
			deserialized,
			CharStreams.fromString(input));
		List<String> out = new ArrayList<String>();
		while (true) {
			Token tok = lex.nextToken();
			out.add(tok.getType() + ":" + tok.getStartIndex() + ":" + tok.getStopIndex()
				+ ":" + tok.getLine() + ":" + tok.getCharPositionInLine() + ":" + tok.getText());
			if (tok.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	/**
	 * Verifies that {@code ErrorType.EPSILON_CLOSURE} (#153) still fires on
	 * {@code (A*)*}, {@code (A?)*}, {@code (A?)+}, and {@code ((A?)+)*} because
	 * {@link LexerQuantifierSimplifier} runs strictly after
	 * {@code checkEpsilonClosureBlocks}.
	 */
	@Test
	public void testError153EpsilonClosureNeverSuppressed() throws Exception {
		String[] badGrammars = {
			"lexer grammar E1;\nA : ('a'*)* 'b' ;\n",
			"lexer grammar E2;\nA : ('a'?)* 'b' ;\n",
			"lexer grammar E3;\nA : ('a'?)+ 'b' ;\n",
			"lexer grammar E4;\nA : (('a'?)+)* 'b' ;\n"
		};
		for (String src : badGrammars) {
			ErrorQueue eq = new ErrorQueue();
			compileLexerGrammar(src, eq);
			assertFalse("Expected Error #153 EPSILON_CLOSURE for:\n" + src, eq.errors.isEmpty());
			assertEquals(ErrorType.EPSILON_CLOSURE, eq.errors.get(0).getErrorType());
		}
	}

	/**
	 * Verifies that greedy, pure {@code (A?)? -> A?} (including triple-nested
	 * fixed-point and multi-alt blocks), {@code (A+)* -> A*} (including multi-alt
	 * {@code PlusBlockStartState} decision transfer onto {@code StarBlockStartState}),
	 * and transitive pure {@code fragment} callees all collapse to exact canonical
	 * state/decision counts, pass {@code verifyATN}, preserve {@code ruleToTokenType},
	 * and produce 100% bit-identical token streams.
	 */
	@Test
	public void testGreedyPureSimplificationsMatchCanonicalAtnAndTokens() throws Exception {
		String nestedSrc =
			"lexer grammar Nested;\n" +
			"OPT_SINGLE : 'x' ('a'?)? ;\n" +
			"OPT_MULTI  : 'm' (('a' | 'bc')?)? ;\n" +
			"OPT_TRIPLE : 't' ((('a'?)?)?) ;\n" +
			"PLUS_STAR_SINGLE : 'y' ('b'+)* ;\n" +
			"PLUS_STAR_MULTI  : 'z' (('ab' | 'cd')+)* ;\n" +
			"FRAG_CHAIN : 'f' PURE_FRAG ('a'?)? (PURE_FRAG+)* ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n" +
			"fragment PURE_FRAG : LEAF_A LEAF_B ;\n" +
			"fragment LEAF_A : 'p' ;\n" +
			"fragment LEAF_B : [0-9]+ ;\n";

		String canonicalSrc =
			"lexer grammar Canonical;\n" +
			"OPT_SINGLE : 'x' 'a'? ;\n" +
			"OPT_MULTI  : 'm' ('a' | 'bc')? ;\n" +
			"OPT_TRIPLE : 't' 'a'? ;\n" +
			"PLUS_STAR_SINGLE : 'y' 'b'* ;\n" +
			"PLUS_STAR_MULTI  : 'z' ('ab' | 'cd')* ;\n" +
			"FRAG_CHAIN : 'f' PURE_FRAG 'a'? (PURE_FRAG)* ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n" +
			"fragment PURE_FRAG : LEAF_A LEAF_B ;\n" +
			"fragment LEAF_A : 'p' ;\n" +
			"fragment LEAF_B : [0-9]+ ;\n";

		ErrorQueue eqNested = new ErrorQueue();
		ErrorQueue eqCanon = new ErrorQueue();
		LexerGrammar gNested = compileLexerGrammar(nestedSrc, eqNested);
		LexerGrammar gCanon = compileLexerGrammar(canonicalSrc, eqCanon);
		assertTrue("Unexpected errors in nested: " + eqNested.errors, eqNested.errors.isEmpty());
		assertTrue("Unexpected errors in canonical: " + eqCanon.errors, eqCanon.errors.isEmpty());

		ATN dNested = roundTripVerify(gNested);
		ATN dCanon = roundTripVerify(gCanon);

		// Post-simplification state count and decision count must match the hand-simplified canonical ATN!
		assertEquals("Simplified ATN state count should match canonical form",
			gCanon.atn.states.size(), gNested.atn.states.size());
		assertEquals("Simplified ATN decision count should match canonical form",
			gCanon.atn.decisionToState.size(), gNested.atn.decisionToState.size());
		assertArrayEquals("ruleToTokenType ABI must remain identical",
			gCanon.atn.ruleToTokenType, gNested.atn.ruleToTokenType);

		// Re-running simplify on the already-simplified ATN is a no-op (fixed point).
		assertEquals(0, LexerQuantifierSimplifier.simplify(gNested.atn));

		// End-to-end LexerInterpreter token parity across both live and deserialized ATNs.
		String corpus = "x xa m ma mbc t ta y yb ybbbb z zab zcd zabcdcdab fp12 fp34a fp56ap7p89 fp0p1\n";
		List<String> expected = lexAll(gCanon, dCanon, corpus);
		assertEquals(expected, lexAll(gNested, dNested, corpus));
		assertEquals(expected, lexWithDeserialized(gNested, dNested, corpus));
		assertEquals(expected, lexWithDeserialized(gCanon, dCanon, corpus));
	}

	/**
	 * Verifies that non-greedy quantifiers, embedded actions, semantic predicates,
	 * transitive fragment actions/predicates/non-greedy blocks, and direct or
	 * mutual recursive fragments are safely excluded (0 collapses) while remaining
	 * valid under {@code verifyATN} and token execution.
	 */
	@Test
	public void testNonGreedyActionsPredicatesAndRecursiveFragmentsExcluded() throws Exception {
		String excludedSrc =
			"lexer grammar Excluded;\n" +
			"NG_OPT_IN    : 'a' ('x'??)? ;\n" +
			"NG_OPT_OUT   : 'b' ('x'?)?? ;\n" +
			"NG_PS_IN     : 'c' ('x'+?)* ;\n" +
			"NG_PS_OUT    : 'd' ('x'+)*? ;\n" +
			"NG_DEEP      : 'e' (('x' .*? 'y')+)* ;\n" +
			"ACT_OPT      : 'f' (('x' { int a = 1; })?)? ;\n" +
			"ACT_PS       : 'g' (('x' { int b = 2; })+)* ;\n" +
			"PRED_OPT     : 'h' (({true}? 'x')?)? ;\n" +
			"PRED_PS      : 'i' (({true}? 'x')+)* ;\n" +
			"FACT_OPT     : 'j' (F_ACT?)? ;\n" +
			"FACT_PS      : 'k' (F_ACT+)* ;\n" +
			"FPRED_OPT    : 'l' (F_PRED?)? ;\n" +
			"FPRED_PS     : 'm' (F_PRED+)* ;\n" +
			"FNG_PS       : 'n' (F_NG+)* ;\n" +
			"FREC_OPT     : 'o' (F_REC_A?)? ;\n" +
			"FREC_PS      : 'p' (F_REC_A+)* ;\n" +
			"SELF_REC     : 'q' (SELF_REC?)? | 'r' ;\n" +
			"WS           : [ \\t\\r\\n]+ -> skip ;\n" +
			"fragment F_ACT   : 'x' { int c = 3; } ;\n" +
			"fragment F_PRED  : {true}? 'x' ;\n" +
			"fragment F_NG    : 'x' .*? 'y' ;\n" +
			"fragment F_REC_A : 'x' F_REC_B | 'y' ;\n" +
			"fragment F_REC_B : 'z' F_REC_A | 'w' ;\n";

		ErrorQueue eq = new ErrorQueue();
		LexerGrammar g = compileLexerGrammar(excludedSrc, eq);
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		ATN deserialized = roundTripVerify(g);

		// Confirm every excluded pattern remained uncollapsed:
		// - 4 outer/inner greedy (A?)? candidates with actions/preds/rec fragments still have nested optional blocks
		// - 5 outer/inner greedy (A+)* candidates with actions/preds/non-greedy/rec fragments still have PlusBlockStartState inside StarBlockStartState
		int nestedOptCount = 0;
		int plusInStarCount = 0;
		for (ATNState s : g.atn.states) {
			if (s instanceof BasicBlockStartState && !((BasicBlockStartState) s).nonGreedy
					&& s.getNumberOfTransitions() == 2
					&& s.transition(0).target instanceof BasicBlockStartState) {
				nestedOptCount++;
			}
			if (s instanceof StarBlockStartState && s.getNumberOfTransitions() == 1
					&& s.transition(0).target instanceof PlusBlockStartState) {
				plusInStarCount++;
			}
		}
		assertTrue("Expected action/pred/recursive (A?)? rules to stay uncollapsed, found " + nestedOptCount,
			nestedOptCount >= 6);
		assertTrue("Expected action/pred/non-greedy/recursive (A+)* rules to stay uncollapsed, found " + plusInStarCount,
			plusInStarCount >= 6);

		// Re-running simplify directly returns 0.
		assertEquals(0, LexerQuantifierSimplifier.simplify(g.atn));

		// Token execution remains valid on deserialized ATN.
		List<String> toks = lexWithDeserialized(g, deserialized, "ax bx cx dx exy oxxw pxw qr");
		assertTrue("Expected tokens produced", toks.size() >= 8);
	}

	/**
	 * Verifies zero-change fast-exit on unaffected grammars and exercises
	 * defensive structural guards in {@link LexerQuantifierSimplifier}
	 * (null/parser/empty ATN, shared fan-in isolation, {@code outerEnd} cycles,
	 * {@code RuleStopState} escape, cross-rule state, {@code PrecedencePredicateTransition},
	 * and malformed fragment references).
	 */
	@Test
	public void testUnaffectedGrammarAndDefensiveStructuralGuards() throws Exception {
		// 1. Unaffected normal lexer grammar hits zero-allocation fast exit.
		ErrorQueue eq = new ErrorQueue();
		LexerGrammar plain = compileLexerGrammar(
			"lexer grammar Plain;\nID : [a-zA-Z_][a-zA-Z0-9_]* ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		assertTrue(eq.errors.isEmpty());
		roundTripVerify(plain);
		assertEquals(0, LexerQuantifierSimplifier.simplify(plain.atn));

		// 2. Null, parser, and empty lexer ATN guards.
		assertEquals(0, LexerQuantifierSimplifier.simplify(null));
		ATN parserAtn = new ATN(ATNType.PARSER, 1);
		parserAtn.addState(new BasicState());
		assertEquals(0, LexerQuantifierSimplifier.simplify(parserAtn));
		assertEquals(0, LexerQuantifierSimplifier.simplify(new ATN(ATNType.LEXER, 1)));

		// 3. Shared fan-in on innerStart / outerEnd and outerEnd self-loop in synthetic (A?)? -> rejected safely.
		ATN optGuard = buildSyntheticNestedOptAtn(true, false, false, false, false);
		assertEquals(0, LexerQuantifierSimplifier.simplify(optGuard));
		ATN optSelfLoop = buildSyntheticNestedOptAtn(false, true, false, false, false);
		assertEquals(0, LexerQuantifierSimplifier.simplify(optSelfLoop));
		ATN optPrecPred = buildSyntheticNestedOptAtn(false, false, true, false, false);
		assertEquals(0, LexerQuantifierSimplifier.simplify(optPrecPred));
		ATN optBadFrag = buildSyntheticNestedOptAtn(false, false, false, true, false);
		assertEquals(0, LexerQuantifierSimplifier.simplify(optBadFrag));
		ATN optEscapeStop = buildSyntheticNestedOptAtn(false, false, false, false, true);
		assertEquals(0, LexerQuantifierSimplifier.simplify(optEscapeStop));

		// 4. Shared fan-in on starStart / plusEnd in synthetic (A+)* -> rejected safely.
		ATN psSharedStar = buildSyntheticPlusInStarAtn(true, false);
		assertEquals(0, LexerQuantifierSimplifier.simplify(psSharedStar));
		ATN psExtPlusEnd = buildSyntheticPlusInStarAtn(false, true);
		assertEquals(0, LexerQuantifierSimplifier.simplify(psExtPlusEnd));
	}

	private static <T extends ATNState> T add(ATN atn, T st, int ruleIdx) {
		st.ruleIndex = ruleIdx;
		atn.addState(st);
		return st;
	}

	private static ATN buildSyntheticNestedOptAtn(boolean extraInnerFanIn, boolean outerEndLoopToOuter,
												  boolean addPrecPred, boolean badFragRef, boolean escapeToStop)
	{
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState ms = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", ms);
		RuleStartState rs = add(atn, new RuleStartState(), 0);
		RuleStopState stop = add(atn, new RuleStopState(), 0);
		rs.stopState = stop;
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		ms.addTransition(new EpsilonTransition(rs));

		BasicBlockStartState outer = add(atn, new BasicBlockStartState(), 0);
		BlockEndState outerEnd = add(atn, new BlockEndState(), 0);
		outer.endState = outerEnd;
		atn.defineDecisionState(outer);

		BasicBlockStartState inner = add(atn, new BasicBlockStartState(), 0);
		BlockEndState innerEnd = add(atn, new BlockEndState(), 0);
		inner.endState = innerEnd;
		atn.defineDecisionState(inner);

		BasicState body = add(atn, new BasicState(), 0);
		rs.addTransition(new EpsilonTransition(outer));
		if (extraInnerFanIn) {
			BasicState stray = add(atn, new BasicState(), 0);
			stray.addTransition(new EpsilonTransition(inner));
		}
		outer.addTransition(new EpsilonTransition(inner));
		outer.addTransition(new EpsilonTransition(outerEnd));
		inner.addTransition(new EpsilonTransition(body));
		inner.addTransition(new EpsilonTransition(innerEnd));
		if (addPrecPred) {
			body.addTransition(new PrecedencePredicateTransition(innerEnd, 1));
		}
		else if (badFragRef) {
			body.addTransition(new RuleTransition(rs, 99, 0, innerEnd));
		}
		else if (escapeToStop) {
			body.addTransition(new AtomTransition(stop, 'a'));
		}
		else {
			body.addTransition(new AtomTransition(innerEnd, 'a'));
		}
		innerEnd.addTransition(new EpsilonTransition(outerEnd));
		outerEnd.addTransition(new EpsilonTransition(outerEndLoopToOuter ? outer : stop));
		return atn;
	}

	private static ATN buildSyntheticPlusInStarAtn(boolean extraStarFanIn, boolean externalEdgeToPlusEnd) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState ms = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", ms);
		RuleStartState rs = add(atn, new RuleStartState(), 0);
		RuleStopState stop = add(atn, new RuleStopState(), 0);
		rs.stopState = stop;
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		ms.addTransition(new EpsilonTransition(rs));

		StarLoopEntryState entry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState starStart = add(atn, new StarBlockStartState(), 0);
		BlockEndState starEnd = add(atn, new BlockEndState(), 0);
		StarLoopbackState starLoop = add(atn, new StarLoopbackState(), 0);
		LoopEndState starLoopEnd = add(atn, new LoopEndState(), 0);
		starStart.endState = starEnd;
		entry.loopBackState = starLoop;
		starLoopEnd.loopBackState = starLoop;
		atn.defineDecisionState(entry);

		PlusBlockStartState plusStart = add(atn, new PlusBlockStartState(), 0);
		BlockEndState plusEnd = add(atn, new BlockEndState(), 0);
		PlusLoopbackState plusLoop = add(atn, new PlusLoopbackState(), 0);
		LoopEndState plusLoopEnd = add(atn, new LoopEndState(), 0);
		plusStart.endState = plusEnd;
		plusStart.loopBackState = plusLoop;
		plusLoopEnd.loopBackState = plusLoop;
		atn.defineDecisionState(plusLoop);

		BasicState body = add(atn, new BasicState(), 0);
		rs.addTransition(new EpsilonTransition(entry));
		entry.addTransition(new EpsilonTransition(starStart));
		entry.addTransition(new EpsilonTransition(starLoopEnd));
		starStart.addTransition(new EpsilonTransition(plusStart));
		plusStart.addTransition(new EpsilonTransition(body));
		body.addTransition(new AtomTransition(plusEnd, 'a'));
		plusEnd.addTransition(new EpsilonTransition(plusLoop));
		plusLoop.addTransition(new EpsilonTransition(plusStart));
		plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
		plusLoopEnd.addTransition(new EpsilonTransition(starEnd));
		starEnd.addTransition(new EpsilonTransition(starLoop));
		starLoop.addTransition(new EpsilonTransition(entry));
		starLoopEnd.addTransition(new EpsilonTransition(stop));

		if (extraStarFanIn) {
			BasicState stray = add(atn, new BasicState(), 0);
			stray.addTransition(new EpsilonTransition(starStart));
		}
		if (externalEdgeToPlusEnd) {
			BasicState stray = add(atn, new BasicState(), 0);
			stray.addTransition(new EpsilonTransition(plusEnd));
		}
		return atn;
	}
}
