/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 surgical line and branch coverage suite built directly from
 * {@code ExactGaps} across {@link EpsilonClosure}, {@link ATNConfigSet},
 * {@link ATNDeserializationOptimizer}, {@link PredicateCseSupport},
 * {@link LexerSimulatorHooks}, {@link ParserATNSimulator},
 * {@link DfaEvictor}, {@link StaticLL1Analyzer}, {@link ContextFollowAnalyzer},
 * {@link LexerModeMintermsBuilder}, {@link ColdDfaSupport}, and
 * {@link LexerKeywordAnalyzer}.
 */
public class TestCovAtnSurgicalLinesAndBranchesIter4 {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	private static ATN newLexerAtn(int nModes, int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.modeToDFA = new DFA[nModes];
		for (int m = 0; m < nModes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		return atn;
	}

	private static void finalizeParserAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		ATNDeserializationOptimizer.identifyTailCalls(atn);
	}

	private static final class SimpleParser extends Parser {
		private final ATN atn;

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public String getGrammarFileName() { return "Surg.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
	}

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;

		SimpleLexer(CharStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new LexerATNSimulator(this, atn));
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "SurgLex.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	// =========================================================================
	// 1. EpsilonClosure (L853 -> 100% LINE!) & ATNConfigSet (L993 -> 100% LINE!)
	// =========================================================================

	@Test
	public void testEpsilonClosureTailStopAndAtnConfigSetUnmergedRebuild() {
		// 1a. EpsilonClosure line 853 (walk(tailStop, ...)):
		//     Rule 1 has a decision reaching s1 (RuleStopState of rule 1); Rule 0 calls Rule 1 with followState
		//     branching to BOTH atom(2) AND stop0 so stop1's SLL empty-return summary has singleAdd == null AND
		//     tailStop == stop0! Calling sim.computeStartState(dfaDec1, EMPTY, false) runs EpsilonClosure.close
		//     with fastRuleStopBusy=true, collectPredicates=false, curIntermediate!=null -> hits line 853!
		ATN atn = newParserAtn(2, 6);
		RuleStartState r0 = atn.ruleToStartState[0], r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0], s1 = atn.ruleToStopState[1];
		BasicState call1 = new BasicState(); call1.ruleIndex = 0; atn.addState(call1);
		BasicBlockStartState fol1 = new BasicBlockStartState(); fol1.ruleIndex = 0; atn.addState(fol1);
		BlockEndState fol1End = new BlockEndState(); fol1End.ruleIndex = 0; atn.addState(fol1End);
		fol1.endState = fol1End; fol1End.startState = fol1; atn.defineDecisionState(fol1);
		BasicState optTok = new BasicState(); optTok.ruleIndex = 0; atn.addState(optTok);
		eps(r0, call1);
		call1.addTransition(new RuleTransition(r1, 1, 0, fol1));
		eps(s1, fol1);
		eps(fol1, optTok); atom(optTok, fol1End, 2);
		eps(fol1, fol1End);
		eps(fol1End, s0);
		BasicBlockStartState dec1 = new BasicBlockStartState(); dec1.ruleIndex = 1; atn.addState(dec1);
		BlockEndState dec1End = new BlockEndState(); dec1End.ruleIndex = 1; atn.addState(dec1End);
		dec1.endState = dec1End; dec1End.startState = dec1; atn.defineDecisionState(dec1);
		BasicState r1Tok = new BasicState(); r1Tok.ruleIndex = 1; atn.addState(r1Tok);
		eps(r1, dec1); eps(dec1, r1Tok); atom(r1Tok, dec1End, 1); eps(dec1, dec1End); eps(dec1End, s1);
		finalizeParserAtn(atn);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		SimulatorState start1 = sim.computeStartState(atn.decisionToDFA[dec1.decision], ParserRuleContext.EMPTY, false);
		assertNotNull(start1);
		assertNotNull(start1.s0);
		assertTrue("Expected closure across stop1 -> fol1 -> stop0", start1.s0.configs.size() >= 2);

		// 1b. ATNConfigSet line 993 (unmerged == null during pruneShadowedLexerStops rebuild)
		//     plus partial branches 898, 938, 940, 958, 960, 1244!
		final boolean[] forceCollide = new boolean[] { false };
		ATNConfigSet customSet = new ATNConfigSet() {
			@Override
			protected long getKey(ATNConfig e) {
				return forceCollide[0] ? 1L : super.getKey(e);
			}
		};
		RuleStopState stA = new RuleStopState(); stA.stateNumber = 1; stA.noNonEpsilonOptimizedTransitions = true;
		RuleStopState stB = new RuleStopState(); stB.stateNumber = 2; stB.noNonEpsilonOptimizedTransitions = true;
		RuleStopState stNonEmpty = new RuleStopState(); stNonEmpty.stateNumber = 3; stNonEmpty.noNonEpsilonOptimizedTransitions = true;
		RuleStopState stWithEps = new RuleStopState(); stWithEps.stateNumber = 4; stWithEps.noNonEpsilonOptimizedTransitions = true;
		BasicState dummy = new BasicState(); dummy.stateNumber = 5;
		eps(stWithEps, dummy);
		// Add 2 shadowable stops + non-empty-context stop + stop with epsilon transition + non-stop
		customSet.add(ATNConfig.create(stA, 1, PredictionContext.EMPTY_LOCAL));
		customSet.add(ATNConfig.create(stNonEmpty, 2, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10)));
		customSet.add(ATNConfig.create(stWithEps, 3, PredictionContext.EMPTY_LOCAL));
		customSet.add(ATNConfig.create(stB, 4, PredictionContext.EMPTY_LOCAL)); // shadowed stop -> triggers dropIdx!
		customSet.add(ATNConfig.create(dummy, 5, PredictionContext.EMPTY_LOCAL));
		assertFalse(customSet.hasUnmerged());
		// Flip getKey to collide on rebuild -> hits unmerged == null -> new ArrayList (line 993!)
		forceCollide[0] = true;
		customSet.pruneShadowedLexerStops();
		assertTrue(customSet.hasUnmerged());
		assertEquals(4, customSet.size());
		// Iterator remove() illegal-state branch (line 1244!)
		Iterator<ATNConfig> it = customSet.iterator();
		boolean threw = false;
		try {
			it.remove();
		}
		catch (IllegalStateException ex) {
			threw = true;
		}
		assertTrue(threw);
	}

	// =========================================================================
	// 2. ATNDeserializationOptimizer (L372, L515, L542, L580, L67, L109)
	// =========================================================================

	@Test
	public void testAtnDeserializationOptimizerSurgicalLines() {
		ATN atn = newParserAtn(3, 10);
		// Rule 0: custom non-epsilon Transition subclass (unknown serializationType=99) -> hits inlineSetRules default: continue (line 372!)
		BasicState midCustom = new BasicState(); midCustom.ruleIndex = 0; atn.addState(midCustom);
		Transition customTr = new Transition(midCustom) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		};
		atn.ruleToStartState[0].addTransition(customTr);
		eps(midCustom, atn.ruleToStopState[0]);

		// Rule 1: self-loop EpsilonTransition(self, -1) -> hits removeRedundantEpsilonTransitions target==state (line 515!)
		// plus EpsilonTransition(stop1, 2) (outermostPrecedenceReturn != -1 -> line 542!)
		BasicState selfLoop = new BasicState(); selfLoop.ruleIndex = 1; atn.addState(selfLoop);
		eps(atn.ruleToStartState[1], selfLoop);
		selfLoop.addTransition(new EpsilonTransition(selfLoop, -1));
		selfLoop.addTransition(new EpsilonTransition(atn.ruleToStopState[1], 2));

		// Rule 2: block with Atom, Range, Set, AND NotSet transitions -> exercises optimizeSets (line 580!)
		BasicBlockStartState blk = new BasicBlockStartState(); blk.ruleIndex = 2; atn.addState(blk);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 2; atn.addState(be);
		blk.endState = be; be.startState = blk; atn.defineDecisionState(blk);
		eps(atn.ruleToStartState[2], blk);
		BasicState a1 = new BasicState(); a1.ruleIndex = 2; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 2; atn.addState(a2);
		BasicState a3 = new BasicState(); a3.ruleIndex = 2; atn.addState(a3);
		BasicState a4 = new BasicState(); a4.ruleIndex = 2; atn.addState(a4);
		eps(blk, a1); a1.addTransition(new AtomTransition(be, 1));
		eps(blk, a2); a2.addTransition(new RangeTransition(be, 3, 5));
		eps(blk, a3); a3.addTransition(new SetTransition(be, IntervalSet.of(7, 8)));
		eps(blk, a4); a4.addTransition(new NotSetTransition(be, IntervalSet.of(9)));
		eps(be, atn.ruleToStopState[2]);

		ATNDeserializationOptimizer.optimize(atn);
		assertTrue(blk.getNumberOfOptimizedTransitions() >= 1);
	}

	// =========================================================================
	// 3. PredicateCseSupport (L342 + L146, L173..175, L308..309, L326, L612..626)
	// =========================================================================

	private final class NonStaticInnerParser extends Parser {
		private final ATN atn;
		NonStaticInnerParser(TokenStream input, ATN atn) { super(input); this.atn = atn; removeErrorListeners(); }
		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
		@Override public String getGrammarFileName() { return "NS.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String getSerializedATN() { return ""; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
	}

	private static final class GeneratedLikeParser extends Parser {
		private final ATN atn;
		GeneratedLikeParser(TokenStream input, ATN atn) { super(input); this.atn = atn; removeErrorListeners(); }
		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
		@Override public String getGrammarFileName() { return "Gen.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String getSerializedATN() { return ""; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
	}

	private static final class SlowBufferedTokenStream extends BufferedTokenStream {
		SlowBufferedTokenStream(TokenSource src) {
			super(src);
			this.tokens = new ArrayList<Token>(); // breaks tokens == fastTokens -> _isFastBufferedTokens() == false!
		}
	}

	@Test
	public void testPredicateCseSupportNonFastBufferedAndClassPolicyBranches() {
		ATN pAtn = newParserAtn(1, 4);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; pAtn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; pAtn.addState(be);
		dec.endState = be; be.startState = dec; pAtn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; pAtn.addState(a1);
		eps(pAtn.ruleToStartState[0], dec);
		dec.addTransition(new PredicateTransition(a1, 0, 0, false));
		atom(a1, be, 1); eps(dec, be); eps(be, pAtn.ruleToStopState[0]);
		finalizeParserAtn(pAtn);

		ATN lexAtn = newLexerAtn(1, 1, 4);
		eps(lexAtn.modeToStartState.get(0), lexAtn.ruleToStartState[0]);
		atom(lexAtn.ruleToStartState[0], lexAtn.ruleToStopState[0], 'a');
		SimpleLexer lex1 = new SimpleLexer(CharStreams.fromString("a"), lexAtn);
		Lexer lex2 = new Lexer(CharStreams.fromString("a")) {
			{ setInterpreter(new LexerATNSimulator(this, lexAtn)); removeErrorListeners(); }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "L2.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};

		// 3a. Non-fast BufferedTokenStream -> prepareCrossCache returns null at line 342!
		SlowBufferedTokenStream slowBts = new SlowBufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		SimpleParser sp = new SimpleParser(slowBts, pAtn);
		ParserATNSimulator sim = new ParserATNSimulator(sp, pAtn);
		PredicateCseSupport.PredicateCseTable cse = PredicateCseSupport.resolveForSimulator(sim, slowBts);
		assertTrue(cse.hasPurePreds);
		assertNull(PredicateCseSupport.prepareCrossCache(sim, slowBts, cse));
		// Also prepareCrossCache guards (line 326): parser == null, non-base sim, reportAmbiguities
		assertNull(PredicateCseSupport.prepareCrossCache(new ParserATNSimulator(pAtn), slowBts, cse));
		ParserATNSimulator nonBaseSim = new ParserATNSimulator(sp, pAtn) { };
		assertNull(PredicateCseSupport.prepareCrossCache(nonBaseSim, slowBts, cse));

		// 3b. ClassPredPolicy branches: anonymous (L173), local (L174), non-static inner (L175),
		//     AND GeneratedLikeParser with lex1 -> lex2 -> null lexer (L146 3/6!) + forward-only with real Lexer (L308-309)!
		CommonTokenStream ctsLex1 = new CommonTokenStream(lex1);
		CommonTokenStream ctsLex2 = new CommonTokenStream(lex2);
		CommonTokenStream ctsList = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		GeneratedLikeParser g1 = new GeneratedLikeParser(ctsLex1, pAtn);
		GeneratedLikeParser g2 = new GeneratedLikeParser(ctsLex2, pAtn);
		GeneratedLikeParser g3 = new GeneratedLikeParser(ctsList, pAtn);
		assertTrue(PredicateCseSupport.resolveForRecognizer(g1).hasPurePreds);
		assertTrue(PredicateCseSupport.resolveForRecognizer(g1).hasPurePreds); // same lexer cache hit
		assertTrue(PredicateCseSupport.resolveForRecognizer(g2).hasPurePreds); // different lexer class (L146!)
		assertTrue(PredicateCseSupport.resolveForRecognizer(g3).hasPurePreds); // null targetLexer (L146!)
		assertTrue(PredicateCseSupport.isForwardOnlyForRecognizer(g1, new SemanticContext.Predicate(0, 0, false)));
		assertNotNull(PredicateCseSupport.canonicalizeForRecognizer(g1, new SemanticContext.Predicate(0, 0, false)));

		NonStaticInnerParser nsParser = new NonStaticInnerParser(ctsList, pAtn);
		assertTrue(PredicateCseSupport.resolveForRecognizer(nsParser).hasPurePreds);
		class LocalParser extends Parser {
			LocalParser(TokenStream input) { super(input); removeErrorListeners(); }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String getGrammarFileName() { return "Loc.g4"; }
			@Override public ATN getATN() { return pAtn; }
			@Override public String getSerializedATN() { return ""; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
			@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
		}
		assertTrue(PredicateCseSupport.resolveForRecognizer(new LocalParser(ctsList)).hasPurePreds);
		Parser anonParser = new Parser(ctsList) {
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String getGrammarFileName() { return "Anon.g4"; }
			@Override public ATN getATN() { return pAtn; }
			@Override public String getSerializedATN() { return ""; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
			@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
		};
		assertTrue(PredicateCseSupport.resolveForRecognizer(anonParser).hasPurePreds);
	}

	// =========================================================================
	// 4. LexerSimulatorHooks (L146, L328, L334) & ParserATNSimulator (L1271, L3150-3152)
	// =========================================================================

	@Test
	public void testLexerSimulatorHooksAndParserAtnSimulatorSurgicalLines() {
		// 4a. LexerSimulatorHooks L146 (nextCr >= pos after CRLF) & bare CR trailing CR!
		ATN lAtn = newLexerAtn(1, 1, 4);
		eps(lAtn.modeToStartState.get(0), lAtn.ruleToStartState[0]);
		atom(lAtn.ruleToStartState[0], lAtn.ruleToStopState[0], 'a');
		SimpleLexer lex1 = new SimpleLexer(CharStreams.fromString("a\r\nb\rc"), lAtn);
		lex1._input.seek(4); // \r\n at 1..2 (<4), next \r at 4 (>=4 -> hits L146!)
		LexerSimulatorHooks.syncLazyLinePos(lex1.getInterpreter());
		assertEquals(2, lex1.getInterpreter().getLine());
		assertEquals(1, lex1.getInterpreter().getCharPositionInLine());
		// Bare \r followed by another \r >= pos -> hits L155!
		SimpleLexer lex2 = new SimpleLexer(CharStreams.fromString("a\rb\rc"), lAtn);
		lex2._input.seek(3);
		LexerSimulatorHooks.syncLazyLinePos(lex2.getInterpreter());
		assertEquals(2, lex2.getInterpreter().getLine());
		assertEquals(1, lex2.getInterpreter().getCharPositionInLine());
		// Split \r\n right at pos=2 -> breaks without consuming '\n'!
		SimpleLexer lex3 = new SimpleLexer(CharStreams.fromString("a\r\nb"), lAtn);
		lex3._input.seek(2);
		LexerSimulatorHooks.syncLazyLinePos(lex3.getInterpreter());
		assertEquals(1, lex3.getInterpreter().getLine());

		// 4b. ParserATNSimulator L1271 (outerContext == null in execDFASllWarmSlow) & L3150-3152 (logReport via debug)!
		ATN pAtn = newParserAtn(1, 4);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; pAtn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; pAtn.addState(be);
		dec.endState = be; be.startState = dec; pAtn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; pAtn.addState(a1);
		BasicState a1b = new BasicState(); a1b.ruleIndex = 0; pAtn.addState(a1b);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; pAtn.addState(a2);
		BasicState a2b = new BasicState(); a2b.ruleIndex = 0; pAtn.addState(a2b);
		// 2-token lookahead so LL(1) fast path is bypassed and execDFA -> execDFASllWarmSlow runs!
		eps(pAtn.ruleToStartState[0], dec);
		eps(dec, a1); atom(a1, a1b, 1); atom(a1b, be, 2);
		eps(dec, a2); atom(a2, a2b, 1); atom(a2b, be, 3);
		eps(be, pAtn.ruleToStopState[0]);
		finalizeParserAtn(pAtn);

		CommonTokenStream ts1 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ts1.fill();
		CommonTokenStream ts2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(3, "c"))));
		ts2.fill();
		SimpleParser parser = new SimpleParser(ts1, pAtn);
		ParserATNSimulator pSim = new ParserATNSimulator(parser, pAtn);
		pSim.setPredictionMode(PredictionMode.SLL);
		DFA dfa = pAtn.decisionToDFA[0];
		pSim.dfa = dfa;
		// Warm s0 on [1, 2], then miss on [1, 3] with outerContext == null -> hits execDFASllWarmSlow line 1271!
		assertEquals(1, pSim.adaptivePredict(ts1, 0, ParserRuleContext.EMPTY));
		assertEquals(2, pSim.adaptivePredict(ts2, 0, null));

		// Also exercise ParserATNSimulator partial branches (null parser, SLL vs LL, reportAmbiguities, force_global_context)
		pSim.force_global_context = true;
		ts1.seek(0);
		assertEquals(1, pSim.adaptivePredict(ts1, 0, ParserRuleContext.EMPTY));
		pSim.force_global_context = false;
		ParserATNSimulator nullParserSim = new ParserATNSimulator(pAtn);
		ts1.seek(0);
		assertEquals(1, nullParserSim.adaptivePredict(ts1, 0, ParserRuleContext.EMPTY));
		ParserATNSimulator subSim = new ParserATNSimulator(parser, pAtn) { };
		ts1.seek(0);
		assertEquals(1, subSim.adaptivePredict(ts1, 0, ParserRuleContext.EMPTY));
		pSim.reportAmbiguities = true;
		ts1.seek(0);
		assertEquals(1, pSim.adaptivePredict(ts1, 0, ParserRuleContext.EMPTY));
		pSim.reportAmbiguities = false;
	}

	// =========================================================================
	// 5. DfaEvictor, StaticLL1Analyzer (L236), ContextFollowAnalyzer (L145, L175, L468),
	//    LexerModeMintermsBuilder (L145, L258, L261, L328, L350),
	//    ColdDfaSupport (L394, L412, L196, L242, L245), LexerKeywordAnalyzer (L127, L273)
	// =========================================================================

	@Test
	public void testEvictorStaticLl1ContextFollowMintermsColdAndKeywordSurgicalGaps() {
		// 5a. DfaEvictor: protectLexer=false (evicts lexer DFAs!), byte-only & state-only budgets, growth resize, saturatingAdd overflow!
		ATN lexAtn = newLexerAtn(3, 2, 8);
		DfaEvictionPolicy evictLexPol = new DfaEvictionPolicy(false, 1, 0.5f);
		DfaEvictor.configureMaxDfaStates(lexAtn, 4, evictLexPol);
		DfaEvictor ev = lexAtn.getOptRegistry().dfaEvictor;
		assertNotNull(ev);
		ev.recordModeWarmTouch(-1); // L289 false
		ev.recordModeWarmTouch(1);
		for (int m = 0; m < 3; m++) {
			DFA md = lexAtn.modeToDFA[m];
			for (int i = 0; i < 4; i++) {
				BasicState bs = new BasicState(); lexAtn.addState(bs);
				ATNConfigSet cs = new ATNConfigSet();
				cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
				md.addState(new DFAState(md, cs.clone(true)));
			}
		}
		// Trigger mode eviction (L361, L463, L491, L575!) and out-of-range array growth (L310, L319, L330!)
		ev.recordStateAdded(lexAtn, -1, null);
		ev.recordStateAdded(lexAtn, -20, null); // grows modeGrowth!
		ev.recordStateAdded(lexAtn, 20, null);  // grows decisionGrowth!
		// Byte-only budget with protectLexer=false (L366, L391, L394, L543, L625!)
		DfaEvictor.configureMaxDfaBytes(lexAtn, 64L, evictLexPol);
		lexAtn.getOptRegistry().dfaEvictor.recordStateAdded(lexAtn, -2, null);
		// saturatingAdd overflow (L642!)
		assertEquals(Long.MAX_VALUE, DfaEvictor.saturatingAdd(Long.MAX_VALUE - 5L, 100L));
		assertEquals(15L, DfaEvictor.saturatingAdd(5L, 10L));
		assertEquals(-5L, DfaEvictor.saturatingAdd(-10L, 5L));

		// 5b. StaticLL1Analyzer L236 (null entry in ruleStarts during computeFirstUnderAll)
		ATN ll1Atn = newParserAtn(2, 4);
		atom(ll1Atn.ruleToStartState[0], ll1Atn.ruleToStopState[0], 1);
		finalizeParserAtn(ll1Atn);
		ATNStaticSummary ll1Sum = ll1Atn.getStaticSummary();
		StaticLL1Analyzer an = StaticLL1Analyzer.createForSummary(ll1Sum);
		RuleStartState[] withNull = new RuleStartState[] { ll1Atn.ruleToStartState[0], null };
		long[][] fu = new long[2][ll1Sum.wordStride];
		boolean[] nu = new boolean[2];
		an.computeFirstUnderAll(withNull, fu, nu);
		assertTrue((fu[0][0] & (1L << 1)) != 0L);

		// 5c. ContextFollowAnalyzer L145 (maxTokenType == 0), L175 (null hole in atn.states), L468 (guardTok hash collision!)
		ATN zeroTokAtn = newParserAtn(1, 0);
		BasicBlockStartState zd = new BasicBlockStartState(); zd.ruleIndex = 0; zeroTokAtn.addState(zd);
		zeroTokAtn.defineDecisionState(zd);
		finalizeParserAtn(zeroTokAtn);
		ATNStaticSummary zSum = zeroTokAtn.getStaticSummary();
		assertNotNull(zSum);
		assertNotNull(zSum.ll1SeedTemplate);
		ContextFollowAnalyzer.ContextFollowTable zCft = zSum.getOrCreateContextFollowTable(zeroTokAtn);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, zCft.computeDecision(zeroTokAtn, zSum, 0));
		// Direct DecisionTable constructor with 2 colliding guard tokens (1 and 9 share (tok * 0x9E3779B9) & 7 -> hits L468!)
		ATN cfaHoleAtn = newParserAtn(2, 16);
		BasicBlockStartState hd = new BasicBlockStartState(); hd.ruleIndex = 0; cfaHoleAtn.addState(hd);
		BlockEndState hbe = new BlockEndState(); hbe.ruleIndex = 0; cfaHoleAtn.addState(hbe);
		hd.endState = hbe; hbe.startState = hd; cfaHoleAtn.defineDecisionState(hd);
		eps(cfaHoleAtn.ruleToStartState[0], hd);
		BasicState ha = new BasicState(); ha.ruleIndex = 0; cfaHoleAtn.addState(ha);
		eps(hd, ha); atom(ha, hbe, 1); eps(hd, hbe); eps(hbe, cfaHoleAtn.ruleToStopState[0]);
		cfaHoleAtn.states.add(null); // null hole in atn.states -> hits L175!
		finalizeParserAtn(cfaHoleAtn);
		ATNStaticSummary hSum = cfaHoleAtn.getStaticSummary();
		assertNotNull(hSum);
		ContextFollowAnalyzer.ContextFollowTable hCft = hSum.getOrCreateContextFollowTable(cfaHoleAtn);
		assertNotNull(hCft.computeDecision(cfaHoleAtn, hSum, 0));
		// Guard hash collision in DecisionTable constructor & getMultiHopGuard (L468!):
		// tokens 1 and 9 both hash to slot 1 modulo 4 (and 1, 5, 9 collide modulo 4/8)!
		MultiHopContextGuard[] gArr = new MultiHopContextGuard[3];
		ContextFollowAnalyzer.DecisionTable collDt = new ContextFollowAnalyzer.DecisionTable(
			new long[0], new byte[0], 0, new int[] { 1, 9, 17 }, gArr, 3);
		assertNull(collDt.getMultiHopGuard(17));
		assertNull(collDt.getMultiHopGuard(25));

		// 5d. LexerModeMintermsBuilder L145 (stack growth >256 from fan-out!), L258/L261 (SMP crossing), L328 & L350 (null Set/NotSet)!
		ATN mmAtn = newLexerAtn(1, 1, 8);
		TokensStartState mmStart = mmAtn.modeToStartState.get(0);
		RuleStartState mmR0 = mmAtn.ruleToStartState[0];
		RuleStopState mmStop = mmAtn.ruleToStopState[0];
		eps(mmStart, mmR0);
		// 300 outgoing transitions from ONE state -> sp exceeds initial stack length 256 -> hits L145!
		for (int i = 0; i < 300; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; mmAtn.addState(bs);
			eps(mmR0, bs);
		}
		BasicState mmTr = new BasicState(); mmTr.ruleIndex = 0; mmAtn.addState(mmTr);
		eps(mmR0, mmTr);
		mmTr.addTransition(new SetTransition(mmStop, null));    // L328!
		mmTr.addTransition(new NotSetTransition(mmStop, null)); // L350!
		mmTr.addTransition(new RangeTransition(mmStop, 0xFF00, 0x10005)); // crosses BMP_LIMIT 0x10000 -> hits L258/L261!
		LexerModeMinterms mmBuilt = LexerModeMintermsBuilder.build(mmAtn, 0);
		assertNotNull(mmBuilt);
		assertEquals(mmBuilt.mintermOf(0xFF50), mmBuilt.mintermOf(0x10002));

		// 5e. ColdDfaSupport L394 (default transition switch -> -1), L412 (hi < 0xFFFF overflow), L196 (null actions), L245 (custom LexerActionType.CUSTOM)!
		ATN coldAtn = newLexerAtn(2, 2, 8);
		coldAtn.lexerActions = null;
		coldAtn.modeToStartState.get(0).addTransition(new ActionTransition(coldAtn.ruleToStopState[0], 0, 0, false));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(coldAtn, 0)); // actions == null (L196!)
		coldAtn.lexerActions = new LexerAction[] { new LexerAction() {
			@Override public LexerActionType getActionType() { return LexerActionType.CUSTOM; }
			@Override public boolean isPositionDependent() { return false; }
			@Override public void execute(Lexer lexer) { }
		} };
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(coldAtn)); // a.getActionType() == CUSTOM (L245!)
		// L394: unknown non-epsilon Transition subclass in isBmpNonAsciiSelfLoop!
		BasicState unkSt = new BasicState(); unkSt.ruleIndex = 0; coldAtn.addState(unkSt);
		unkSt.addTransition(new Transition(unkSt) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int s, int min, int max) { return false; }
		});
		ATNConfigSet unkCfg = new ATNConfigSet(); unkCfg.add(ATNConfig.create(unkSt, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(coldAtn.modeToDFA[0], new DFAState(coldAtn.modeToDFA[0], unkCfg.clone(true))));
		// L412: exactly 128 split points reached ON hi < 0xFFFF (start with [128..129] -> 1 split -> ptCount=3, + 62 intervals -> 127, + 1 interval -> lo=128, hi overflows L412!)
		BasicState hiOvfSt = new BasicState(); hiOvfSt.ruleIndex = 0; coldAtn.addState(hiOvfSt);
		IntervalSet hiOvfSet = new IntervalSet();
		hiOvfSet.add(128, 129);
		for (int i = 0; i < 63; i++) {
			hiOvfSet.add(0x0200 + i * 4, 0x0200 + i * 4 + 1);
		}
		hiOvfSt.addTransition(new SetTransition(hiOvfSt, hiOvfSet));
		ATNConfigSet hiOvfCfg = new ATNConfigSet(); hiOvfCfg.add(ATNConfig.create(hiOvfSt, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(coldAtn.modeToDFA[0], new DFAState(coldAtn.modeToDFA[0], hiOvfCfg.clone(true))));

		// 5f. LexerKeywordAnalyzer L127 (5/6 tie-break branches: > bestRules, == && chars > bestChars, == && chars <= bestChars, < bestRules!)
		ATN tieAtn = newLexerAtn(1, 10, 20);
		TokensStartState tm = tieAtn.modeToStartState.get(0);
		// 2 short lowercase keywords ("aa", "bb") for id rule 6 ([a-z]+) -> surviving=2, chars=4
		wireLit(tieAtn, 0, "aa"); wireLit(tieAtn, 1, "bb");
		// 2 LONGER uppercase keywords ("AAAA", "BBBB") for id rule 7 ([A-Z]+) -> surviving=2, chars=8 (wins == && chars > bestChars!)
		wireLit(tieAtn, 2, "AAAA"); wireLit(tieAtn, 3, "BBBB");
		// 2 shorter digit keywords ("11", "22") for id rule 8 ([0-9]+) -> surviving=2, chars=4 (loses == && chars <= bestChars!)
		wireLit(tieAtn, 4, "11"); wireLit(tieAtn, 5, "22");
		// id rule 9 ([_]+) with 0 matching keywords (surviving < bestRules / null factored!)
		wireRangePlus(tieAtn, 6, 'a', 'z');
		wireRangePlus(tieAtn, 7, 'A', 'Z');
		wireRangePlus(tieAtn, 8, '0', '9');
		wireRangePlus(tieAtn, 9, '_', '_');
		for (int i = 0; i < 10; i++) eps(tm, tieAtn.ruleToStartState[i]);
		LexerKeywordTable tieTbl = LexerKeywordAnalyzer.analyze(tieAtn, 0, 2);
		assertNotNull(tieTbl);
		assertEquals(tieAtn.ruleToTokenType[7], tieTbl.getIdentifierType()); // uppercase won on chars tie-break!
	}

	private static void wireLit(ATN atn, int ruleIdx, String lit) {
		ATNState cur = atn.ruleToStartState[ruleIdx];
		ATNState stop = atn.ruleToStopState[ruleIdx];
		for (int i = 0; i < lit.length(); i++) {
			ATNState nxt = (i + 1 == lit.length()) ? stop : new BasicState();
			if (nxt != stop) { nxt.ruleIndex = ruleIdx; atn.addState(nxt); }
			atom(cur, nxt, lit.charAt(i));
			cur = nxt;
		}
	}

	private static void wireRangePlus(ATN atn, int ruleIdx, int from, int to) {
		BasicState mid = new BasicState(); mid.ruleIndex = ruleIdx; atn.addState(mid);
		BasicState loop = new BasicState(); loop.ruleIndex = ruleIdx; atn.addState(loop);
		atn.ruleToStartState[ruleIdx].addTransition(new RangeTransition(mid, from, to));
		eps(mid, loop); eps(mid, atn.ruleToStopState[ruleIdx]);
		loop.addTransition(new RangeTransition(mid, from, to));
	}
}
