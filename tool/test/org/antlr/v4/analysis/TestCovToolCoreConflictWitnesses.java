/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link MinDerivationTable},
 * {@link WitnessSentenceBuilder}, {@link AtnConflictWitnessFinder},
 * {@link AtnConflictSuffixFinder}, and {@link ConflictWitnessVerifier}.
 */
public class TestCovToolCoreConflictWitnesses {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("Witness.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Witness.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testMinDerivationTableEdgeCasesAndHelpers() {
		// Helper static array operations
		assertArrayEquals(new int[] { 2 }, MinDerivationTable.concat(null, new int[] { 2 }));
		assertArrayEquals(new int[] { 2 }, MinDerivationTable.concat(new int[0], new int[] { 2 }));
		assertArrayEquals(new int[0], MinDerivationTable.concat(null, null));
		assertArrayEquals(new int[] { 1 }, MinDerivationTable.concat(new int[] { 1 }, null));
		assertArrayEquals(new int[] { 1 }, MinDerivationTable.concat(new int[] { 1 }, new int[0]));
		assertArrayEquals(new int[] { 1, 2 }, MinDerivationTable.concat(new int[] { 1 }, new int[] { 2 }));
		assertArrayEquals(new int[] { 7 }, MinDerivationTable.prepend(7, null));
		assertArrayEquals(new int[] { 7, 8 }, MinDerivationTable.prepend(7, new int[] { 8 }));
		assertArrayEquals(new int[] { 9 }, MinDerivationTable.append(null, 9));
		assertArrayEquals(new int[] { 8, 9 }, MinDerivationTable.append(new int[] { 8 }, 9));

		// firstNonEofToken across epsilon, NotSetTransition, SetTransition, WildcardTransition
		BasicState tgt = new BasicState();
		assertEquals(Token.INVALID_TYPE, MinDerivationTable.firstNonEofToken(new EpsilonTransition(tgt), 5));
		assertEquals(2, MinDerivationTable.firstNonEofToken(new NotSetTransition(tgt, IntervalSet.of(1)), 5));
		assertEquals(Token.INVALID_TYPE, MinDerivationTable.firstNonEofToken(new NotSetTransition(tgt, IntervalSet.of(1, 5)), 5));
		IntervalSet eofAnd3 = new IntervalSet();
		eofAnd3.add(Token.EOF);
		eofAnd3.add(3);
		assertEquals(3, MinDerivationTable.firstNonEofToken(new SetTransition(tgt, eofAnd3), 5));
		assertEquals(Token.INVALID_TYPE, MinDerivationTable.firstNonEofToken(new SetTransition(tgt, IntervalSet.of(Token.EOF)), 5));
		assertEquals(1, MinDerivationTable.firstNonEofToken(new WildcardTransition(tgt), 5));
		assertEquals(Token.INVALID_TYPE, MinDerivationTable.firstNonEofToken(new WildcardTransition(tgt), 0));

		// Build MinDerivationTable on grammar with EOF, ~set, wildcard, left-recursion, and cyclic rules
		ErrorQueue eq = new ErrorQueue();
		Grammar g = process(
			"grammar MinDeriv;\n" +
			"prog : e EOF | ~'a' | . ;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		MinDerivationTable tbl = MinDerivationTable.build(g);
		assertSame(g.atn, tbl.getATN());
		assertTrue(tbl.getStartRules().length >= 1);
		assertNotNull(tbl.getMinRuleTokens(0));
		assertNull(tbl.getMinRuleTokens(-1));
		assertNull(tbl.getMinRuleTokens(999));
		assertNotNull(tbl.getMinSuffixTokens(g.atn.ruleToStartState[0].stateNumber));
		assertNull(tbl.getMinSuffixTokens(-1));
		assertNull(tbl.getMinSuffixTokens(99999));
		assertNotNull(tbl.getMinPrefixTokens(g.atn.ruleToStartState[0].stateNumber));
		assertNull(tbl.getMinPrefixTokens(-1));
		assertNull(tbl.getMinPrefixTokens(99999));
		assertEquals(0, tbl.getPrefixStartRule(g.atn.ruleToStartState[0].stateNumber));
		assertEquals(-1, tbl.getPrefixStartRule(-1));
		assertEquals(-1, tbl.getPrefixStartRule(99999));

		// isSyntheticPrecedenceStar checks
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(null, null));
		boolean sawPrecStar = false;
		for (DecisionState ds : g.atn.decisionToState) {
			if (MinDerivationTable.isSyntheticPrecedenceStar(g, ds)) {
				sawPrecStar = true;
			}
		}
		assertTrue("left-recursive rule 'e' should have synthetic precedence star", sawPrecStar);
		StarLoopEntryState nonLrStar = new StarLoopEntryState();
		nonLrStar.ruleIndex = 0; // prog is not LeftRecursiveRule
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(g, nonLrStar));

		// Mutual cycle where every rule has in-degree >= 1 falls back to start rule 0
		Grammar cyc = process("grammar CycMin; a : 'x' b | 'y'; b : 'z' a;", eq);
		MinDerivationTable cycTbl = MinDerivationTable.build(cyc);
		assertArrayEquals(new int[] { 0 }, cycTbl.getStartRules());
		assertNotNull(cycTbl.getMinRuleTokens(0));

		// Empty ATN (0 rules) produces empty startRules
		Grammar emptyG = process("grammar EmptyMin; a : 'x';", eq);
		emptyG.atn = new ATN(ATNType.PARSER, 1);
		emptyG.atn.ruleToStartState = new RuleStartState[0];
		emptyG.atn.ruleToStopState = new RuleStopState[0];
		assertEquals(0, MinDerivationTable.build(emptyG).getStartRules().length);
	}

	@Test
	public void testWitnessSentenceBuilderMintermCompressionAndTokenSampling() {
		// Null / 0-token ATN -> empty representatives
		assertEquals(0, WitnessSentenceBuilder.computeParserTokenRepresentatives(null).length);
		assertEquals(0, WitnessSentenceBuilder.computeParserTokenRepresentatives(new ATN(ATNType.PARSER, 0)).length);

		// Grammar with > 16 tokens triggers minterm compression across Atom, Set, NotSet, Wildcard
		ErrorQueue eq = new ErrorQueue();
		StringBuilder bigTokG = new StringBuilder("grammar Minterm;\ns : T1 | (T2 | T3) | ~T4 | . ;\n");
		for (int i = 1; i <= 20; i++) {
			bigTokG.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		bigTokG.append("NUM_TOK : [0-9]+ ;\nSYM_BANG : '!' ;\n");
		Grammar g = process(bigTokG.toString(), eq);
		int[] reps = WitnessSentenceBuilder.computeParserTokenRepresentatives(g.atn);
		assertTrue("minterm compression must collapse unused equivalent tokens", reps.length > 0 && reps.length < g.atn.maxTokenType);

		// Formatting, token stream, and concrete text with null, empty, <=0 tokens, and > MAX_WITNESS_TOKENS
		assertEquals("<empty>", WitnessSentenceBuilder.formatTokenDisplay(g, null));
		assertEquals("<empty>", WitnessSentenceBuilder.formatTokenDisplay(g, new int[0]));
		assertEquals("<empty>", WitnessSentenceBuilder.formatTokenDisplay(g, new int[] { 0, -1 }));
		assertEquals("", WitnessSentenceBuilder.toConcreteSourceText(g, null));
		assertEquals("", WitnessSentenceBuilder.toConcreteSourceText(g, new int[0]));
		assertEquals("", WitnessSentenceBuilder.toConcreteSourceText(g, new int[] { 0, -1 }));
		CommonTokenStream emptyTs = WitnessSentenceBuilder.toTokenStream(g, null);
		assertEquals(1, emptyTs.size()); // only EOF

		int[] overCap = new int[WitnessSentenceBuilder.MAX_WITNESS_TOKENS + 10];
		for (int i = 0; i < overCap.length; i++) overCap[i] = 1;
		assertEquals(WitnessSentenceBuilder.MAX_WITNESS_TOKENS + 1, WitnessSentenceBuilder.toTokenStream(g, overCap).size());

		// sampleTextForToken via implicitLexer (a..z, 0..9, punctuation '!') + fallback unnamed token
		int numType = g.getTokenType("NUM_TOK");
		int bangType = g.getTokenType("SYM_BANG");
		assertEquals("0", WitnessSentenceBuilder.sampleTextForToken(g, numType));
		assertEquals("!", WitnessSentenceBuilder.sampleTextForToken(g, bangType));
		assertEquals("t999", WitnessSentenceBuilder.sampleTextForToken(g, 999));
		assertEquals("T999", WitnessSentenceBuilder.formatTokenDisplay(g, new int[] { 999 }));

		// Pure parser grammar (no implicitLexer) hits symbolic heuristics: INT/NUM/DIGIT, STR, generic
		Grammar parserOnly = process(
			"parser grammar PureP;\n" +
			"tokens { MY_INT, MY_STR, IDENT }\n" +
			"s : MY_INT MY_STR IDENT ;\n", eq);
		assertEquals("1", WitnessSentenceBuilder.sampleTextForToken(parserOnly, parserOnly.getTokenType("MY_INT")));
		assertEquals("\"s\"", WitnessSentenceBuilder.sampleTextForToken(parserOnly, parserOnly.getTokenType("MY_STR")));
		assertEquals("ident", WitnessSentenceBuilder.sampleTextForToken(parserOnly, parserOnly.getTokenType("IDENT")));
	}

	@Test
	public void testConflictWitnessFinderAndVerifierAllVerdicts() {
		ErrorQueue eq = new ErrorQueue();
		// Guard exits
		assertTrue(AtnConflictWitnessFinder.findCandidates(null, null).isEmpty());
		assertTrue(ConflictWitnessVerifier.verifyAll(null, null).isEmpty());
		Grammar lex = process("lexer grammar CLex; A : 'a';", eq);
		assertTrue(AtnConflictWitnessFinder.findCandidates(lex, null).isEmpty());

		// 1. Genuine ambiguity in combined grammar -> VERIFIED_AMBIGUITY with >= 2 distinct trees
		Grammar ambigG = process(
			"grammar Ambig;\n" +
			"s : a | b ;\n" +
			"a : 'x' ID ;\n" +
			"b : 'x' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		MinDerivationTable ambigTbl = MinDerivationTable.build(ambigG);
		List<AtnConflictWitnessFinder.CandidateWitness> ambigCands =
			AtnConflictWitnessFinder.findCandidates(ambigG, ambigTbl);
		assertFalse("expected ambiguity candidate", ambigCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> ambigResults =
			ConflictWitnessVerifier.verifyAll(ambigG, ambigCands);
		assertEquals(1, ambigResults.size());
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, ambigResults.get(0).verdict);
		assertFalse(ambigResults.get(0).tokenLevelOnly);
		assertTrue(ambigResults.get(0).derivationTrees.size() >= 2);

		// 2. Context-sensitive SLL->LL failover -> VERIFIED_SLL_TO_LL_CONFLICT
		Grammar sllG = process(
			"grammar SllToLl;\n" +
			"s : '(' r '+' ';' | '[' r ';' ;\n" +
			"r : ID '+' | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> sllCands =
			AtnConflictWitnessFinder.findCandidates(sllG, MinDerivationTable.build(sllG));
		assertFalse("expected SLL->LL candidate", sllCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> sllResults =
			ConflictWitnessVerifier.verifyAll(sllG, sllCands);
		boolean sawSllToLl = false;
		for (ConflictWitnessVerifier.VerificationResult vr : sllResults) {
			if (vr.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_SLL_TO_LL_CONFLICT) {
				sawSllToLl = true;
			}
		}
		assertTrue("expected VERIFIED_SLL_TO_LL_CONFLICT", sawSllToLl);

		// 3. Un-allow-listed predicate downgrades to UNVERIFIED_PREDICATED_CONFLICT
		Grammar predG = process(
			"grammar PredAmbig;\n" +
			"s : {ok()}? 'x' ID | 'x' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> predCands =
			AtnConflictWitnessFinder.findCandidates(predG, MinDerivationTable.build(predG));
		assertFalse(predCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> predResults =
			ConflictWitnessVerifier.verifyAll(predG, predCands);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_PREDICATED_CONFLICT, predResults.get(0).verdict);

		// 4. Allow-listed predicate evaluates cleanly in both replay and MSLL -> VERIFIED_AMBIGUITY
		Grammar allowG = process(
			"grammar AllowAmbig;\n" +
			"s : {_kw(1, \"a\")}? a1 | a2 ;\n" +
			"a1 : ID ;\n" +
			"a2 : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> allowCands =
			AtnConflictWitnessFinder.findCandidates(allowG, MinDerivationTable.build(allowG));
		assertFalse(allowCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> allowResults =
			ConflictWitnessVerifier.verifyAll(allowG, allowCands);
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, allowResults.get(0).verdict);

		// 5. Pure parser grammar (tokenLevelOnly == true) + synthetic invalid/empty/EOF/unrealizable witnesses
		Grammar pureAmbig = process(
			"parser grammar PureAmbig;\n" +
			"tokens { A, B }\n" +
			"s : a1 | a2 ;\n" +
			"a1 : A B ;\n" +
			"a2 : A B ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> pureCands =
			AtnConflictWitnessFinder.findCandidates(pureAmbig, MinDerivationTable.build(pureAmbig));
		assertFalse(pureCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> pureResults =
			ConflictWitnessVerifier.verifyAll(pureAmbig, pureCands);
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, pureResults.get(0).verdict);
		assertTrue(pureResults.get(0).tokenLevelOnly);

		// Synthetic edge candidates for verifyOne: empty witness, EOF-only witness, lexer-unrealizable witness
		DecisionState dec0 = ambigG.atn.decisionToState.get(0);
		BitSet alts = new BitSet();
		alts.set(1);
		alts.set(2);
		AtnConflictWitnessFinder.CandidateWitness emptyW =
			new AtnConflictWitnessFinder.CandidateWitness(dec0, 0, new int[0], new int[0], new int[0], alts, false, false);
		AtnConflictWitnessFinder.CandidateWitness eofOnlyW =
			new AtnConflictWitnessFinder.CandidateWitness(dec0, 0, new int[] { Token.EOF }, new int[0], new int[0], alts, false, false);
		AtnConflictWitnessFinder.CandidateWitness badLexW =
			new AtnConflictWitnessFinder.CandidateWitness(dec0, 0, new int[] { 999 }, new int[0], new int[0], alts, false, false);
		List<ConflictWitnessVerifier.VerificationResult> edgeRes =
			ConflictWitnessVerifier.verifyAll(ambigG, java.util.Arrays.asList(emptyW, eofOnlyW, badLexW));
		for (ConflictWitnessVerifier.VerificationResult r : edgeRes) {
			assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, r.verdict);
		}

		// Lexer-realizable failure due to token shadowing (different token type or count)
		Grammar shadowG = process(
			"grammar Shadow;\n" +
			"s : a1 | a2 ;\n" +
			"a1 : 'a' ID ;\n" +
			"a2 : 'a' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> shadowCands =
			AtnConflictWitnessFinder.findCandidates(shadowG, MinDerivationTable.build(shadowG));
		assertFalse(shadowCands.isEmpty());
		// Sample text for ID is "a" which lexes as literal 'a' instead of ID -> UNVERIFIED_SLL_CONFLICT
		List<ConflictWitnessVerifier.VerificationResult> shadowRes =
			ConflictWitnessVerifier.verifyAll(shadowG, shadowCands);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, shadowRes.get(0).verdict);

		// Context-dependent predicate downgraded during verification -> UNVERIFIED_PREDICATED_CONFLICT
		Grammar ctxPredG = process(
			"grammar CtxPredAmbig;\n" +
			"s[int x] : {$x > 0}? a1 | a2 ;\n" +
			"a1 : 'k' ID ;\n" +
			"a2 : 'k' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> ctxCands =
			AtnConflictWitnessFinder.findCandidates(ctxPredG, MinDerivationTable.build(ctxPredG));
		assertFalse(ctxCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> ctxRes =
			ConflictWitnessVerifier.verifyAll(ctxPredG, ctxCands);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_PREDICATED_CONFLICT, ctxRes.get(0).verdict);
	}

	@Test
	public void testSuffixFinderAndWitnessFinderDeepLookaheadAndClosureGuards() {
		ErrorQueue eq = new ErrorQueue();
		// 1. Deep non-conflicting lookahead (> MAX_LOOKAHEAD_DEPTH = 12) returns no candidates
		Grammar deepNonAmbig = process(
			"grammar DeepK;\n" +
			"s : '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' 'a'\n" +
			"  | '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' 'b' ;\n", eq);
		assertTrue("lookahead > MAX_LOOKAHEAD_DEPTH without conflict yields empty",
			AtnConflictWitnessFinder.findCandidates(deepNonAmbig, MinDerivationTable.build(deepNonAmbig)).isEmpty());

		// 2. Direct AtnConflictSuffixFinder tests:
		//    - distinct states unifying after 1 token
		//    - distinct states unifying via epsilonReach
		//    - RuleStopState same-rule convergence
		//    - completeConfigToStop with SingletonPredictionContext chain
		//    - non-unifying states returning null
		Grammar sufG = process(
			"grammar SufTest;\n" +
			"top : mid 'z' ;\n" +
			"mid : 'a' 'x' | 'b' 'x' ;\n", eq);
		MinDerivationTable tbl = MinDerivationTable.build(sufG);
		int[] reps = WitnessSentenceBuilder.computeParserTokenRepresentatives(sufG.atn);
		int xTok = sufG.getTokenType("'x'");
		ATNState s1 = new BasicState();
		ATNState s2 = new BasicState();
		ATNState join = sufG.atn.ruleToStopState[sufG.getRule("mid").index];
		s1.ruleIndex = sufG.getRule("mid").index;
		s2.ruleIndex = sufG.getRule("mid").index;
		sufG.atn.addState(s1);
		sufG.atn.addState(s2);
		s1.addTransition(new AtomTransition(join, xTok));
		s2.addTransition(new AtomTransition(join, xTok));

		org.antlr.v4.runtime.atn.ATNConfig c1 = org.antlr.v4.runtime.atn.ATNConfig.create(
			s1, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL);
		org.antlr.v4.runtime.atn.ATNConfig c2 = org.antlr.v4.runtime.atn.ATNConfig.create(
			s2, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL);
		int[] unified = AtnConflictSuffixFinder.findUnifyingSuffix(sufG.atn, c1, c2, tbl, reps, new int[] { 500 });
		assertNotNull("should unify on token 'x'", unified);
		assertEquals(1, unified.length);
		assertEquals(xTok, unified[0]);

		// Epsilon-reach unification
		ATNState e1 = new BasicState();
		ATNState e2 = new BasicState();
		sufG.atn.addState(e1);
		sufG.atn.addState(e2);
		e1.addTransition(new EpsilonTransition(join));
		e2.addTransition(new EpsilonTransition(join));
		int[] epsUnif = AtnConflictSuffixFinder.findUnifyingSuffix(
			sufG.atn,
			org.antlr.v4.runtime.atn.ATNConfig.create(e1, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(e2, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			tbl, reps, new int[] { 500 });
		assertNotNull(epsUnif);
		assertEquals(0, epsUnif.length);

		// completeConfigToStop with SingletonPredictionContext returning to top's follow state ('z')
		ATNState topFollow = null;
		for (ATNState st : sufG.atn.states) {
			if (st != null && st.ruleIndex == sufG.getRule("top").index) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					if (st.transition(i) instanceof RuleTransition) {
						topFollow = ((RuleTransition) st.transition(i)).followState;
					}
				}
			}
		}
		assertNotNull(topFollow);
		org.antlr.v4.runtime.atn.PredictionContext ctx =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(topFollow.stateNumber);
		org.antlr.v4.runtime.atn.ATNConfig withCtx =
			org.antlr.v4.runtime.atn.ATNConfig.create(join, 1, ctx);
		int[] completed = AtnConflictSuffixFinder.completeConfigToStop(withCtx, tbl);
		assertNotNull(completed);
		assertEquals(1, completed.length);
		assertEquals(sufG.getTokenType("'z'"), completed[0]);

		// Unreachable state returns null from completeConfigToStop
		ATNState dead = new BasicState();
		sufG.atn.addState(dead);
		assertNull(AtnConflictSuffixFinder.completeConfigToStop(
			org.antlr.v4.runtime.atn.ATNConfig.create(dead, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL), tbl));

		// Non-unifying distinct states return null
		ATNState d1 = new BasicState();
		ATNState d2 = new BasicState();
		sufG.atn.addState(d1);
		sufG.atn.addState(d2);
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(
			sufG.atn,
			org.antlr.v4.runtime.atn.ATNConfig.create(d1, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(d2, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			tbl, reps, new int[] { 500 }));

		// Zero-token ATN -> reps.length == 0 early exit
		Grammar zeroTok = process("grammar ZeroTok; s : 'a' ;", eq);
		zeroTok.atn = new ATN(ATNType.PARSER, 0);
		zeroTok.atn.ruleToStartState = new RuleStartState[0];
		zeroTok.atn.ruleToStopState = new RuleStopState[0];
		assertTrue(AtnConflictWitnessFinder.findCandidates(zeroTok, MinDerivationTable.build(zeroTok)).isEmpty());
	}

	@Test
	public void testVerifierIdenticalTreesMultiDecisionSuffixLoopsAndUnreachablePrefix() {
		ErrorQueue eq = new ErrorQueue();

		// 1. Same-rule identical-tree ambiguity ('a' 'b' | 'a' 'b'): Pass 1 detects ambiguity,
		//    confirmDualParseTrees gets identical rendered trees -> distinct.size() < 2 -> returns null (L191, L382)
		Grammar sameTreeG = process(
			"grammar SameTreeAmbig;\n" +
			"s : 'a' 'b' | 'a' 'b' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> sameCands =
			AtnConflictWitnessFinder.findCandidates(sameTreeG, MinDerivationTable.build(sameTreeG));
		assertFalse(sameCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> sameRes =
			ConflictWitnessVerifier.verifyAll(sameTreeG, sameCands);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, sameRes.get(0).verdict);

		// 2. Two ambiguous decisions along the same witness path -> dfa.decision != targetDecision (L311, L320)
		Grammar twoDecG = process(
			"grammar TwoDecAmbig;\n" +
			"s : (a1 | a2) (b1 | b2) ;\n" +
			"a1 : 'a' ; a2 : 'a' ;\n" +
			"b1 : 'b' ; b2 : 'b' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> twoCands =
			AtnConflictWitnessFinder.findCandidates(twoDecG, MinDerivationTable.build(twoDecG));
		assertTrue("expected >= 2 candidate decisions", twoCands.size() >= 2);
		List<ConflictWitnessVerifier.VerificationResult> twoRes =
			ConflictWitnessVerifier.verifyAll(twoDecG, twoCands);
		assertEquals(twoCands.size(), twoRes.size());

		// 3. Ambiguous grammar with allow-listed predicate evaluated inside confirmDualParseTrees (L358, L373)
		Grammar allowPredAmbig = process(
			"grammar AllowPredAmbig;\n" +
			"s : {_input.LA(1) == A}? p1 | p2 ;\n" +
			"p1 : A ; p2 : A ;\n" +
			"A : 'a' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> allowCands =
			AtnConflictWitnessFinder.findCandidates(allowPredAmbig, MinDerivationTable.build(allowPredAmbig));
		assertFalse(allowCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> allowRes =
			ConflictWitnessVerifier.verifyAll(allowPredAmbig, allowCands);
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, allowRes.get(0).verdict);

		// 4. Witness with trailing unconsumed token -> cleanEof == false (L328)
		AtnConflictWitnessFinder.CandidateWitness extraTokCw = new AtnConflictWitnessFinder.CandidateWitness(
			sameTreeG.atn.decisionToState.get(0), 0,
			new int[] { sameTreeG.getTokenType("'a'") },
			new int[] { sameTreeG.getTokenType("'a'") },
			new int[0], new java.util.BitSet(), true, false);
		List<ConflictWitnessVerifier.VerificationResult> trailRes =
			ConflictWitnessVerifier.verifyAll(sameTreeG, java.util.Collections.singletonList(extraTokCw));
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, trailRes.get(0).verdict);

		// 5. Unreachable decision after uninhabited right-rec rule -> prefix == null, startRule == -1 (Finder L229)
		Grammar unreachDec = process(
			"grammar UnreachDec;\n" +
			"s : dead target | 'q' ;\n" +
			"dead : 'x' dead ;\n" +
			"target : 'a' 'b' | 'a' 'b' ;\n", eq);
		assertFalse(AtnConflictWitnessFinder.findCandidates(unreachDec, MinDerivationTable.build(unreachDec)).isEmpty());

		// 6. AtnConflictSuffixFinder: loop revisiting (n1, n2) (L93 false), tight budget in reps loop (L81),
		//    uninhabited state tail == null (L68 & L78), and completeConfigToStop length cap > 128 (L113)
		Grammar loopSufG = process("grammar LoopSuf; s : 'a' 'b' ;", eq);
		MinDerivationTable loopTbl = MinDerivationTable.build(loopSufG);
		ATN loopAtn = new ATN(ATNType.PARSER, 4);
		BasicState la = new BasicState(); la.ruleIndex = 0; loopAtn.addState(la);
		BasicState lb = new BasicState(); lb.ruleIndex = 0; loopAtn.addState(lb);
		BasicState lm = new BasicState(); lm.ruleIndex = 0; loopAtn.addState(lm);
		la.addTransition(new AtomTransition(la, 1)); // self-loop revisits (la, lb) -> visited.add == false (L93!)
		lb.addTransition(new AtomTransition(lb, 1));
		// Also test tight stepBudget=2 hitting stepBudget[0] <= 0 inside reps loop (L81!)
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(
			loopAtn,
			org.antlr.v4.runtime.atn.ATNConfig.create(la, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(lb, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			loopTbl, new int[] { 1, 2 }, new int[] { 100 }));
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(
			loopAtn,
			org.antlr.v4.runtime.atn.ATNConfig.create(la, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(lb, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			loopTbl, new int[] { 1, 2 }, new int[] { 2 }));
		// Converging on state with null minSuffix -> L68 & L78 tail == null!
		BasicState deadA = new BasicState(); deadA.stateNumber = 999;
		BasicState deadB = new BasicState(); deadB.stateNumber = 998;
		BasicState deadJoin = new BasicState(); deadJoin.stateNumber = 997;
		deadA.addTransition(new AtomTransition(deadJoin, 1));
		deadB.addTransition(new AtomTransition(deadJoin, 1));
		int[] nullTailRes = AtnConflictSuffixFinder.findUnifyingSuffix(
			loopAtn,
			org.antlr.v4.runtime.atn.ATNConfig.create(deadA, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(deadB, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			loopTbl, new int[] { 1 }, new int[] { 100 });
		assertNotNull(nullTailRes);
		assertEquals(1, nullTailRes.length);
		BasicState epsDeadA = new BasicState(); epsDeadA.stateNumber = 996;
		BasicState epsDeadB = new BasicState(); epsDeadB.stateNumber = 995;
		epsDeadA.addTransition(new EpsilonTransition(deadJoin));
		epsDeadB.addTransition(new EpsilonTransition(deadJoin));
		int[] nullEpsTailRes = AtnConflictSuffixFinder.findUnifyingSuffix(
			loopAtn,
			org.antlr.v4.runtime.atn.ATNConfig.create(epsDeadA, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			org.antlr.v4.runtime.atn.ATNConfig.create(epsDeadB, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL),
			loopTbl, new int[] { 1 }, new int[] { 100 });
		assertNotNull(nullEpsTailRes);
		assertEquals(0, nullEpsTailRes.length);

		// completeConfigToStop with seq.length + retTail.length > MAX_MIN_DERIVATION_LEN (L113!)
		StringBuilder long100 = new StringBuilder("grammar Long100; s : ");
		for (int i = 0; i < 80; i++) {
			long100.append("'a' ");
		}
		long100.append(";");
		Grammar longG = process(long100.toString(), eq);
		MinDerivationTable longTbl = MinDerivationTable.build(longG);
		RuleStartState longStart = longG.atn.ruleToStartState[0];
		org.antlr.v4.runtime.atn.PredictionContext longCtx =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(longStart.stateNumber);
		int[] cappedSeq = AtnConflictSuffixFinder.completeConfigToStop(
			org.antlr.v4.runtime.atn.ATNConfig.create(longStart, 1, longCtx), longTbl);
		assertNotNull(cappedSeq);
		assertEquals("80 + 80 = 160 > 128 must skip appending retTail", 80, cappedSeq.length);
	}

	@Test
	public void testConflictWitnessVerifierRemainingBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. 3-way ambiguous grammar -> trees.size() >= 3 hits distinct.size() < MAX_TREES false (L382)
		Grammar triG = process(
			"grammar TriAmbig;\n" +
			"s : a1 | a2 | a3 ;\n" +
			"a1 : 'a' ; a2 : 'a' ; a3 : 'a' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> triCands =
			AtnConflictWitnessFinder.findCandidates(triG, MinDerivationTable.build(triG));
		List<ConflictWitnessVerifier.VerificationResult> triRes = ConflictWitnessVerifier.verifyAll(triG, triCands);
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, triRes.get(0).verdict);
		assertEquals(2, triRes.get(0).derivationTrees.size());

		// 2. Direct confirmDualParseTrees edge branches:
		//    - non-ambiguous witness -> trees.size() == 1 < 2 -> returns null (L377)
		//    - unparseable witness -> !res.isSuccess() -> returns null (L373)
		//    - EOF semantic predicate -> exercises lookahead at EOF in PredicateEvaluator (L358, L361)
		java.lang.reflect.Method confirmM = ConflictWitnessVerifier.class.getDeclaredMethod(
			"confirmDualParseTrees", Grammar.class, ATN.class, int[].class, int.class,
			org.antlr.v4.semantics.GrammarPredicateAllowList.class, java.util.Map.class, boolean[].class);
		confirmM.setAccessible(true);
		Grammar unambG = process("grammar Unamb; s : 'a' ;", eq);
		ATN unambIso = new org.antlr.v4.runtime.atn.ATNDeserializer().deserialize(
			org.antlr.v4.runtime.atn.ATNSerializer.getSerializedAsChars(
				unambG.atn, java.util.Arrays.asList(unambG.getRuleNames())));
		int aTok = unambG.getTokenType("'a'");
		boolean[] unallowed = new boolean[1];
		assertNull(confirmM.invoke(null, unambG, unambIso, new int[] { aTok }, 0,
			org.antlr.v4.semantics.GrammarPredicateAllowList.forGrammar(unambG),
			java.util.Collections.<Integer, String>emptyMap(), unallowed));
		assertNull(confirmM.invoke(null, unambG, unambIso, new int[] { aTok, aTok }, 0,
			org.antlr.v4.semantics.GrammarPredicateAllowList.forGrammar(unambG),
			java.util.Collections.<Integer, String>emptyMap(), unallowed));

		// 3. Ambiguous grammar with allow-listed predicate evaluated at EOF
		Grammar eofPredG = process(
			"grammar EofPredAmbig;\n" +
			"s : p1 | p2 ;\n" +
			"p1 : A {_input.LA(1) == EOF}? ;\n" +
			"p2 : A ;\n" +
			"A : 'a' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> eofCands =
			AtnConflictWitnessFinder.findCandidates(eofPredG, MinDerivationTable.build(eofPredG));
		assertFalse(eofCands.isEmpty());
		List<ConflictWitnessVerifier.VerificationResult> eofRes = ConflictWitnessVerifier.verifyAll(eofPredG, eofCands);
		assertEquals(ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY, eofRes.get(0).verdict);

		// 4. Two SLL->LL failover decisions along same witness -> reportAttemptingFullContext dfa.decision != targetDecision (L320)
		Grammar twoSllG = process(
			"grammar TwoSll;\n" +
			"s : ('a' b 'x' | 'b' b 'y') ('c' d 'p' | 'd' d 'q') ;\n" +
			"b : 'k' 'm' | 'k' ;\n" +
			"d : 'r' 's' | 'r' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> twoSllCands =
			AtnConflictWitnessFinder.findCandidates(twoSllG, MinDerivationTable.build(twoSllG));
		List<ConflictWitnessVerifier.VerificationResult> twoSllRes = ConflictWitnessVerifier.verifyAll(twoSllG, twoSllCands);
		assertEquals(twoSllCands.size(), twoSllRes.size());
	}

	@Test
	public void testIter4WitnessBuilderVerifierAndMinDerivBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. WitnessSentenceBuilder L216 (malformed literal names), L250 (ruleIdx >= ruleToStartState.length),
		//    L265 (BFS > 256 states), L274 (null transition target), L284 (lexeme length >= 32), L303 (punctuation & control-only)
		final org.antlr.v4.runtime.VocabularyImpl weirdVocab = new org.antlr.v4.runtime.VocabularyImpl(
			new String[] { null, "'", "ab", "'a" },
			new String[] { null, "T1", "T2", "T3" });
		Tool vTool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST vRoot = vTool.parse("WeirdVoc.g4", new ANTLRStringStream("grammar WeirdVoc; s : 'a' ;"));
		Grammar weirdG = new Grammar(vTool, vRoot) {
			@Override
			public org.antlr.v4.runtime.Vocabulary getVocabulary() {
				return weirdVocab;
			}
		};
		assertNotNull(WitnessSentenceBuilder.sampleTextForToken(weirdG, 1));
		assertNotNull(WitnessSentenceBuilder.sampleTextForToken(weirdG, 2));
		assertNotNull(WitnessSentenceBuilder.sampleTextForToken(weirdG, 3));

		// Lexer with: 35-char token (L284 cur.length() >= 32), punctuation-only token '!' (L303 true),
		// control-only token '\u0001' (L303 false -> -1)
		StringBuilder lex35 = new StringBuilder();
		for (int i = 0; i < 35; i++) {
			lex35.append("'a' ");
		}
		Grammar synthG = process(
			"grammar SynthLex;\n" +
			"s : LONG | BANG | CTRL ;\n" +
			"LONG : " + lex35 + ";\n" +
			"BANG : '!' | '?' ;\n" +
			"CTRL : '\\u0001' | '\\u0002' ;\n", eq);
		assertEquals("long", WitnessSentenceBuilder.sampleTextForToken(synthG, synthG.getTokenType("LONG")));
		assertEquals("!", WitnessSentenceBuilder.sampleTextForToken(synthG, synthG.getTokenType("BANG")));
		assertEquals("ctrl", WitnessSentenceBuilder.sampleTextForToken(synthG, synthG.getTokenType("CTRL")));

		// Lexer ATN with > 256 states before stop (L265), null transition target (L274), and ruleIdx >= ruleToStartState.length (L250)
		java.lang.reflect.Method synthM = WitnessSentenceBuilder.class.getDeclaredMethod(
			"synthesizeShortestLexeme", org.antlr.v4.tool.LexerGrammar.class, int.class);
		synthM.setAccessible(true);
		org.antlr.v4.tool.LexerGrammar chainLg = new org.antlr.v4.tool.LexerGrammar("lexer grammar ChainL; A : 'a' ;");
		ATN chainAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 0;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 0; cStart.stopState = cStop;
		chainAtn.addState(cStart);
		ATNState prev = cStart;
		EpsilonTransition nullTgt = new EpsilonTransition(cStop);
		nullTgt.target = null;
		prev.addTransition(nullTgt); // tgt == null -> L274!
		for (int i = 0; i < 270; i++) {
			BasicState next = new BasicState(); next.ruleIndex = 0; chainAtn.addState(next);
			prev.addTransition(new EpsilonTransition(next));
			prev = next;
		}
		chainAtn.addState(cStop);
		prev.addTransition(new EpsilonTransition(cStop));
		chainAtn.ruleToStartState = new RuleStartState[] { cStart };
		chainAtn.ruleToStopState = new RuleStopState[] { cStop };
		chainAtn.ruleToTokenType = new int[] { 1, 2 }; // ruleIdx 1 >= ruleToStartState.length (1) -> L250!
		chainLg.atn = chainAtn;
		assertNull(synthM.invoke(null, chainLg, 1)); // hits steps++ >= 256 -> L265!
		assertNull(synthM.invoke(null, chainLg, 2)); // hits ruleIdx >= ruleToStartState.length -> L250!

		// 2. ConflictWitnessVerifier L311 (reportAmbiguity dfa.decision != targetDecision),
		//    L328 (cleanEof false due to unconsumed trailing token with 0 syntax errors),
		//    L191 / L388 (two identical string trees from s : 'a' | 'a')
		Grammar twoAmbigG = process(
			"grammar TwoAmbig;\n" +
			"s : x y ;\n" +
			"x : x1 | x2 ;\n" +
			"x1 : 'a' ; x2 : 'a' ;\n" +
			"y : y1 | y2 ;\n" +
			"y1 : 'b' ; y2 : 'b' ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> twoAmbigCands =
			AtnConflictWitnessFinder.findCandidates(twoAmbigG, MinDerivationTable.build(twoAmbigG));
		List<ConflictWitnessVerifier.VerificationResult> twoAmbigRes =
			ConflictWitnessVerifier.verifyAll(twoAmbigG, twoAmbigCands);
		assertEquals(twoAmbigCands.size(), twoAmbigRes.size());

		Grammar sameTreeG = process("grammar SameTree; s : 'a' | 'a' ;", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> sameCands =
			AtnConflictWitnessFinder.findCandidates(sameTreeG, MinDerivationTable.build(sameTreeG));
		List<ConflictWitnessVerifier.VerificationResult> sameRes = ConflictWitnessVerifier.verifyAll(sameTreeG, sameCands);
		assertEquals(sameCands.size(), sameRes.size());

		// Witness with extra trailing token -> parser finishes startRule with 0 errors but cts.LA(1) != EOF (L328!)
		Grammar trailG = process("grammar TrailG;\ns : a1 | a2 ;\na1 : 'a' ;\na2 : 'a' ;\n", eq);
		int tokA = trailG.getTokenType("'a'");
		java.util.BitSet alts12 = new java.util.BitSet(); alts12.set(1); alts12.set(2);
		AtnConflictWitnessFinder.CandidateWitness trailingCw = new AtnConflictWitnessFinder.CandidateWitness(
			trailG.atn.decisionToState.get(0), 0, new int[0], new int[] { tokA }, new int[] { tokA }, alts12, true, false);
		List<ConflictWitnessVerifier.VerificationResult> trailRes =
			ConflictWitnessVerifier.verifyAll(trailG, java.util.Collections.singletonList(trailingCw));
		assertEquals(1, trailRes.size());

		// 3. AtnConflictSuffixFinder L111 (SingletonPredictionContext with negative returnState)
		Grammar sufG = process("grammar SufNeg; s : 'a' ;", eq);
		MinDerivationTable sufTbl = MinDerivationTable.build(sufG);
		org.antlr.v4.runtime.atn.PredictionContext negRetCtx =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.getChild(-1);
		int[] negRetSeq = AtnConflictSuffixFinder.completeConfigToStop(
			org.antlr.v4.runtime.atn.ATNConfig.create(sufG.atn.ruleToStartState[0], 1, negRetCtx), sufTbl);
		assertNotNull(negRetSeq);

		// 4. MinDerivationTable L249 (duplicate startRule / null ruleToStartState) & L477 (WildcardTransition maxTok == 0 and >= 1)
		assertEquals(org.antlr.v4.runtime.Token.INVALID_TYPE,
			MinDerivationTable.firstNonEofToken(new org.antlr.v4.runtime.atn.WildcardTransition(new BasicState()), 0));
		assertEquals(1,
			MinDerivationTable.firstNonEofToken(new org.antlr.v4.runtime.atn.WildcardTransition(new BasicState()), 5));

		java.lang.reflect.Method prefM = MinDerivationTable.class.getDeclaredMethod(
			"computeMinPrefixes", ATN.class, int[].class, int[].class, int[][].class, int[][].class, int[].class);
		prefM.setAccessible(true);
		int nStates = sufG.atn.states.size();
		int[][] pTok = new int[nStates][];
		int[] pSr = new int[nStates];
		prefM.invoke(null, sufG.atn, new int[] { 0, 0 }, // duplicate start rule 0 -> prefLen[rs] != INF (L249!)
			new int[] { 1 }, new int[][] { new int[] { 1 } }, pTok, pSr);
		assertEquals(0, pSr[sufG.atn.ruleToStartState[0].stateNumber]);
	}
}
