/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 surgical coverage tests closing remaining reachable lines across
 * {@link LexerATNSimulator}, {@link EpsilonClosure}, {@link LexerPredEdgeTable},
 * {@link PredicateCseSupport}, {@link ContextFollowAnalyzer},
 * {@link LexerKeywordRuleSim}, {@link LexerKeywordAnalyzer},
 * {@link LexerModeMintermsBuilder}, and {@link MultiHopContextGuard}.
 */
public class TestCovAtnLineKillersIter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildSimpleLexerAtn(boolean withPredicate) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState mode0 = new TokensStartState();
		addState(atn, mode0, -1);
		atn.modeToStartState.add(mode0);
		atn.defineDecisionState(mode0);

		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicState b0 = new BasicState();
		addState(atn, b0, 0);

		mode0.addTransition(new EpsilonTransition(r0));
		if (withPredicate) {
			BasicState predSt = new BasicState();
			addState(atn, predSt, 0);
			r0.addTransition(new PredicateTransition(predSt, 0, 0, false));
			predSt.addTransition(new RangeTransition(b0, 'a', 'z'));
		}
		else {
			r0.addTransition(new RangeTransition(b0, 'a', 'z'));
		}
		b0.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = new DFA[] { new DFA(mode0, 0) };
		atn.decisionToDFA = new DFA[] { atn.modeToDFA[0] };
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static final class DummyParser extends Parser {
		private final ATN atn;

		DummyParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() {
			return new String[] { "<INVALID>", "A", "B", "C", "D" };
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "r0", "r1", "r2" };
		}

		@Override
		public String getGrammarFileName() {
			return "Dummy.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	private static final class PurePredParser extends Parser {
		private final ATN atn;
		final AtomicInteger evalCalls = new AtomicInteger();
		boolean predValue = true;
		Runnable onEval;

		PurePredParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() {
			return new String[] { "<INVALID>", "A", "B" };
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "r0" };
		}

		@Override
		public String getGrammarFileName() {
			return "PurePred.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}

		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			return "_input.LA(1) == 1";
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			evalCalls.incrementAndGet();
			if (onEval != null) {
				onEval.run();
			}
			return predValue;
		}
	}

	@Test
	public void testLexerConsumeSyncsLazyLineDirty() {
		ATN atn = buildSimpleLexerAtn(false);
		LexerATNSimulator sim = new LexerATNSimulator(null, atn);
		CharStream input = CharStreams.fromString("ab\nc");
		sim.lazyLineDirty = true;
		sim.consume(input);
		assertFalse(sim.lazyLineDirty);
		assertEquals(1, input.index());
		assertEquals(1, sim.getLine());
		assertEquals(1, sim.getCharPositionInLine());
		assertEquals("EOF", sim.getTokenName(-1));
		assertEquals("'a'", sim.getTokenName('a'));
	}

	@Test
	public void testEpsilonClosureWalkRuleStopTailStopMemo() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		RuleStartState r1 = new RuleStartState();
		RuleStopState s1 = new RuleStopState();
		r1.stopState = s1;
		RuleStartState r2 = new RuleStartState();
		RuleStopState s2 = new RuleStopState();
		r2.stopState = s2;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		addState(atn, r1, 1);
		addState(atn, s1, 1);
		addState(atn, r2, 2);
		addState(atn, s2, 2);

		BasicState callR1 = new BasicState();
		BasicState callR2 = new BasicState();
		BasicState r0Follow = new BasicState();
		addState(atn, callR1, 0);
		addState(atn, callR2, 1);
		addState(atn, r0Follow, 0);

		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState blkEnd = new BlockEndState();
		dec.endState = blkEnd;
		addState(atn, dec, 2);
		addState(atn, blkEnd, 2);
		atn.defineDecisionState(dec);

		BasicState alt1A = new BasicState();
		BasicState alt2A = new BasicState();
		BasicState alt2B = new BasicState();
		addState(atn, alt1A, 2);
		addState(atn, alt2A, 2);
		addState(atn, alt2B, 2);

		r0.addTransition(new EpsilonTransition(callR1));
		callR1.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(s0, 3));
		s1.addTransition(new EpsilonTransition(r0Follow));

		r1.addTransition(new EpsilonTransition(callR2));
		callR2.addTransition(new RuleTransition(r2, 2, 0, s1));
		s2.addTransition(new EpsilonTransition(s1));

		r2.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1A));
		dec.addTransition(new EpsilonTransition(alt2A));
		alt1A.addTransition(new AtomTransition(blkEnd, 1));
		alt2A.addTransition(new AtomTransition(alt2B, 1));
		alt2B.addTransition(new AtomTransition(blkEnd, 2));
		blkEnd.addTransition(new EpsilonTransition(s2));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ATNStaticSummary.NoPredEpsilonSummary retSummary = summary.getSllEmptyReturn(s2);
		assertNotNull(retSummary);
		assertNull(retSummary.singleAdd);
		assertEquals(1, retSummary.ruleStopStates.length);
		assertSame(s1, retSummary.ruleStopStates[0]);

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(3, "c"), new CommonToken(Token.EOF, ""));
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(toks));
		DummyParser parser = new DummyParser(atn, stream);
		assertEquals(1, parser.getInterpreter().adaptivePredict(stream, 0, ParserRuleContext.EMPTY));

		List<Token> toks2 = Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, ""));
		CommonTokenStream stream2 = new CommonTokenStream(new ListTokenSource(toks2));
		assertEquals(2, parser.getInterpreter().adaptivePredict(stream2, 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void testLexerPredEdgeTableShorterLeafAndMismatchedPaths() {
		ATN atn = buildSimpleLexerAtn(true);
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState sA = new DFAState(dfa, new ATNConfigSet());
		DFAState sB = new DFAState(dfa, new ATNConfigSet());
		s0.stateNumber = 0;
		sA.stateNumber = 1;
		sB.stateNumber = 2;

		LexerPredEdgeTable tbl = atn.getOrCreateLexerPredEdgeTable(0, s0, dfa.getClearEpoch());
		assertNull(tbl.getRoot(-1, 'a'));
		assertNull(tbl.getRoot(0, 200));
		assertNull(tbl.getRoot(5, 'a'));
		assertNull(tbl.getNonAsciiRoot(-1, 0x0100));
		assertNull(tbl.getNonAsciiRoot(0, 65));
		assertNull(tbl.getNonAsciiRoot(0, 0x10000));

		// Shorter depth-1 path followed by deeper depth-2 merge hits !(next instanceof PredNode).
		tbl.put(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, sA);
		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, sB);
		tbl.put(0, 'a', new int[] { 1 }, new int[] { 9 }, new boolean[] { false }, 1, sB);
		tbl.put(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, sB);
		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { false, true }, 2, sB);

		LexerPredEdgeTable.PredNode root = tbl.getRoot(0, 'a');
		assertNotNull(root);
		assertSame(sA, root.onTrue);
		assertTrue(root.onFalse instanceof LexerPredEdgeTable.PredNode);
		assertSame(sB, ((LexerPredEdgeTable.PredNode) root.onFalse).onTrue);

		tbl.putNonAscii(0, 0x03B1, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, sA);
		tbl.putNonAscii(0, 0x03B1, new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, sB);
		assertSame(sA, tbl.getNonAsciiRoot(0, 0x03B1).onTrue);

		LexerATNSimulator simNoRecog = new LexerATNSimulator(null, atn);
		assertNull(LexerPredEdgeTable.resolveFastStartState(simNoRecog, CharStreams.fromString("a"), 0));
	}

	@Test
	public void testPredicateCseNonFastBufferedStreamAndCacheEdges() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 0);
		addState(atn, end, 0);
		atn.defineDecisionState(dec);
		BasicState p1 = new BasicState();
		BasicState p2 = new BasicState();
		addState(atn, p1, 0);
		addState(atn, p2, 0);

		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new PredicateTransition(p1, 0, 0, false));
		dec.addTransition(new PredicateTransition(p2, 1, 0, false));
		dec.addTransition(new PredicateTransition(p2, 1, 0, false));
		p1.addTransition(new AtomTransition(end, 1));
		p2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		atn.freezeStatesSnapshot();

		CommonTokenStream slowCts = new CommonTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		assertEquals(1, slowCts.LA(1));
		assertTrue(slowCts._isFastBufferedTokens());

		PurePredParser parser = new PurePredParser(atn, slowCts);
		PredicateCseSupport.PredicateCseTable table = PredicateCseSupport.buildTable(parser, atn, null, null);
		assertTrue(table.hasPurePreds);
		PredicateCseSupport.CrossDecisionPredCache prepared =
			PredicateCseSupport.prepareCrossCache(parser.getInterpreter(), slowCts, table);
		assertNotNull(prepared);
		// Non-exact CommonTokenStream subclass is rejected by prepareCrossCache.
		CommonTokenStream subCts = new CommonTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a")))) {};
		assertNull(PredicateCseSupport.prepareCrossCache(parser.getInterpreter(), subCts, table));

		ParserInterpreter pi = new ParserInterpreter(
			"P.g4", VocabularyImpl.EMPTY_VOCABULARY, Collections.singletonList("r0"), atn, slowCts);
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED, PredicateCseSupport.resolveForRecognizer(pi));

		final PredicateCseSupport.CrossDecisionPredCache cache = new PredicateCseSupport.CrossDecisionPredCache();
		SemanticContext.Predicate purePred = new SemanticContext.Predicate(0, 0, false);
		assertTrue(cache.evalUnmemoized(parser, purePred));
		assertEquals(1, parser.evalCalls.get());

		cache.prepare(table, slowCts, slowCts.getTokenSource(), null, 0);
		assertEquals(-1, cache.lookup(1));
		cache.store(1, true);
		assertEquals(1, cache.lookup(1));
		assertEquals(-1, cache.lookup(65));
		assertTrue(cache.evalUnmemoized(parser, purePred));
		assertEquals(1, parser.evalCalls.get());
		cache.store(1, false);
		assertFalse(cache.evalUnmemoized(parser, purePred));
		assertEquals(1, parser.evalCalls.get());

		cache.invalidate();
		parser.onEval = new Runnable() {
			@Override
			public void run() {
				cache.invalidate();
			}
		};
		assertTrue(cache.evalUnmemoized(parser, purePred));
		assertEquals(2, parser.evalCalls.get());
		assertEquals(-1, cache.lookup(1));
		parser.onEval = null;
	}

	@Test
	public void testContextFollowAnalyzerMalformedStateAndCompetingLocals() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		RuleStartState r1 = new RuleStartState();
		RuleStopState s1 = new RuleStopState();
		r1.stopState = s1;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		addState(atn, r1, 1);
		addState(atn, s1, 1);

		BasicState callR1 = new BasicState();
		BasicState followA = new BasicState();
		addState(atn, callR1, 0);
		addState(atn, followA, 0);

		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 1);
		addState(atn, end, 1);
		atn.defineDecisionState(dec);

		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		BasicState alt3 = new BasicState();
		addState(atn, alt1, 1);
		addState(atn, alt2, 1);
		addState(atn, alt3, 1);

		r0.addTransition(new EpsilonTransition(callR1));
		callR1.addTransition(new RuleTransition(r1, 1, 0, followA));
		followA.addTransition(new AtomTransition(s0, 1));
		s1.addTransition(new EpsilonTransition(followA));

		r1.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		dec.addTransition(new EpsilonTransition(alt3));
		alt1.addTransition(new AtomTransition(end, 1));
		alt2.addTransition(new AtomTransition(end, 1));
		alt3.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(s1));

		BasicState rogue = new BasicState();
		addState(atn, rogue, 0);

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		atn.freezeStatesSnapshot();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		rogue.stateNumber = 9999;
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		assertNotNull(cft);
		ParserATNSimulator sim = new ParserATNSimulator(null, atn);
		ParserRuleContext root = new ParserRuleContext();
		ParserRuleContext child = new ParserRuleContext(root, callR1.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, cft.lookup(sim, summary, 0, child, 1));
	}

	@Test
	public void testLexerKeywordRuleSimAndAnalyzerMissedLines() {
		// 1. LexerKeywordRuleSim L83 (tr.target == null).
		ATN atn1 = buildSimpleLexerAtn(false);
		BasicState mid1 = (BasicState) atn1.ruleToStartState[0].transition(0).target;
		mid1.getOptimizedTransition(0).target = null;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn1, atn1.ruleToStartState[0], atn1.states.size()));

		// 2. LexerKeywordRuleSim L315 (retSn == EMPTY_FULL_STATE_KEY) & L331 (tr.target == null in epsilonClose).
		ATN atn2 = new ATN(ATNType.LEXER, 2);
		RuleStartState rsMain = new RuleStartState();
		RuleStopState ssMain = new RuleStopState();
		rsMain.stopState = ssMain;
		RuleStartState rsFrag = new RuleStartState();
		RuleStopState ssFrag = new RuleStopState();
		rsFrag.stopState = ssFrag;
		addState(atn2, rsMain, 0);
		addState(atn2, ssMain, 0);
		addState(atn2, rsFrag, 1);
		addState(atn2, ssFrag, 1);

		BasicState fakeFollow = new BasicState();
		fakeFollow.stateNumber = 99999;
		BasicState nullTransState = new BasicState();
		addState(atn2, nullTransState, 1);
		Transition brokenEps = new EpsilonTransition(ssFrag);
		nullTransState.addTransition(brokenEps);
		brokenEps.target = null;

		rsMain.addTransition(new RuleTransition(rsFrag, 1, 0, fakeFollow));
		rsFrag.addTransition(new EpsilonTransition(nullTransState));
		rsFrag.addTransition(new EpsilonTransition(ssFrag));
		atn2.ruleToStartState = new RuleStartState[] { rsMain, rsFrag };
		atn2.ruleToStopState = new RuleStopState[] { ssMain, ssFrag };
		atn2.ruleToTokenType = new int[] { 1, 0 };
		atn2.lexerActions = new LexerAction[0];
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atn2, rsMain, "a", atn2.states.size()));

		// 3. LexerKeywordRuleSim L322 (worklist.size() > MAX_SIM_CONFIGS inside RULE_STOP return).
		ATN atn3 = new ATN(ATNType.LEXER, 2);
		RuleStartState rsBig = new RuleStartState();
		RuleStopState ssBig = new RuleStopState();
		rsBig.stopState = ssBig;
		RuleStartState rsCallee = new RuleStartState();
		RuleStopState ssCallee = new RuleStopState();
		rsCallee.stopState = ssCallee;
		addState(atn3, rsBig, 0);
		addState(atn3, ssBig, 0);
		addState(atn3, rsCallee, 1);
		addState(atn3, ssCallee, 1);
		rsCallee.addTransition(new EpsilonTransition(ssCallee));
		BasicState hub = new BasicState();
		addState(atn3, hub, 0);
		rsBig.addTransition(new EpsilonTransition(hub));
		for (int i = 0; i < 140; i++) {
			BasicState f1 = new BasicState();
			BasicState f2 = new BasicState();
			addState(atn3, f1, 0);
			addState(atn3, f2, 0);
			hub.addTransition(new RuleTransition(rsCallee, 1, 0, f1));
			f1.addTransition(new RuleTransition(rsCallee, 1, 0, f2));
			f2.addTransition(new AtomTransition(ssBig, 'a'));
		}
		atn3.ruleToStartState = new RuleStartState[] { rsBig, rsCallee };
		atn3.ruleToStopState = new RuleStopState[] { ssBig, ssCallee };
		atn3.ruleToTokenType = new int[] { 1, 0 };
		atn3.lexerActions = new LexerAction[0];
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atn3, rsBig, "a", atn3.states.size()));

		// 4. LexerKeywordAnalyzer L235 (tr.target == null) & L273 (lits == null for non-literal rule before ID).
		ATN atn4 = new ATN(ATNType.LEXER, 25);
		TokensStartState m4 = new TokensStartState();
		addState(atn4, m4, -1);
		atn4.modeToStartState.add(m4);
		atn4.defineDecisionState(m4);

		int totalRules = 21;
		RuleStartState[] starts = new RuleStartState[totalRules];
		RuleStopState[] stops = new RuleStopState[totalRules];
		int[] tokTypes = new int[totalRules];

		// Rule 0 has broken tr.target == null -> hits LexerKeywordAnalyzer L235 & makes ruleLiterals[0] == null -> hits L273!
		RuleStartState badStart = new RuleStartState();
		RuleStopState badStop = new RuleStopState();
		badStart.stopState = badStop;
		addState(atn4, badStart, 0);
		addState(atn4, badStop, 0);
		Transition badTr = new AtomTransition(badStop, 'x');
		badStart.addTransition(badTr);
		badTr.target = null;
		starts[0] = badStart;
		stops[0] = badStop;
		tokTypes[0] = 2;
		m4.addTransition(new EpsilonTransition(badStart));

		// Rules 1..19 are 19 valid 2-char keywords with strictly increasing ruleIndex < idStart.ruleIndex (20).
		for (int k = 1; k < 20; k++) {
			RuleStartState ks = new RuleStartState();
			RuleStopState ke = new RuleStopState();
			ks.stopState = ke;
			addState(atn4, ks, k);
			addState(atn4, ke, k);
			BasicState c1 = new BasicState();
			addState(atn4, c1, k);
			ks.addTransition(new AtomTransition(c1, 'a'));
			c1.addTransition(new AtomTransition(ke, 'a' + (k - 1)));
			starts[k] = ks;
			stops[k] = ke;
			tokTypes[k] = k + 2;
			m4.addTransition(new EpsilonTransition(ks));
		}

		// Rule 20 is ID ([a-z]+) with ruleIndex = 20 (strictly > all keyword rules) so selectContainedKeywords runs!
		RuleStartState idStart = new RuleStartState();
		RuleStopState idStop = new RuleStopState();
		idStart.stopState = idStop;
		addState(atn4, idStart, 20);
		addState(atn4, idStop, 20);
		BasicState idMid = new BasicState();
		addState(atn4, idMid, 20);
		idStart.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(idStart));
		idMid.addTransition(new EpsilonTransition(idStop));
		starts[20] = idStart;
		stops[20] = idStop;
		tokTypes[20] = 1;
		m4.addTransition(new EpsilonTransition(idStart));

		atn4.ruleToStartState = starts;
		atn4.ruleToStopState = stops;
		atn4.ruleToTokenType = tokTypes;
		atn4.lexerActions = new LexerAction[0];
		atn4.modeToDFA = new DFA[] { new DFA(m4, 0) };
		atn4.decisionToDFA = new DFA[] { atn4.modeToDFA[0] };
		assertNotNull(LexerKeywordAnalyzer.analyze(atn4, 0));
	}

	@Test
	public void testLexerModeMintermsBuilderOverflowCoalesceAndNullTransition() {
		// 1. L82: 16-bit binary SetTransition coding hitting MAX_MINTERMS (65535) on post-loop tail.
		ATN bigAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState bigMode = new TokensStartState();
		addState(bigAtn, bigMode, -1);
		bigAtn.modeToStartState.add(bigMode);
		RuleStartState bigRs = new RuleStartState();
		RuleStopState bigSs = new RuleStopState();
		bigRs.stopState = bigSs;
		addState(bigAtn, bigRs, 0);
		addState(bigAtn, bigSs, 0);
		bigMode.addTransition(new EpsilonTransition(bigRs));

		for (int bit = 0; bit < 16; bit++) {
			IntervalSet ivs = new IntervalSet();
			int step = 1 << bit;
			for (int base = step; base < 65536; base += step << 1) {
				int lo = 0x10000 + base;
				int hi = Math.min(0x1FFFD, lo + step - 1);
				if (lo <= hi) {
					ivs.add(lo, hi);
				}
			}
			ivs.add(0x1FFFE, LexerModeMinterms.MAX_CODE_POINT);
			bigRs.addTransition(new SetTransition(bigSs, ivs));
		}
		bigAtn.ruleToStartState = new RuleStartState[] { bigRs };
		bigAtn.ruleToStopState = new RuleStopState[] { bigSs };
		bigAtn.ruleToTokenType = new int[] { 1 };
		bigAtn.lexerActions = new LexerAction[0];
		assertNull(LexerModeMintermsBuilder.build(bigAtn, 0));

		// 2. L104-105 (adjacent segment coalescing) + L160 (null transition on ATNState).
		ATN coalAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState mode = new TokensStartState();
		addState(coalAtn, mode, -1);
		coalAtn.modeToStartState.add(mode);
		ATNState nullTransHost = new ATNState() {
			@Override
			public int getStateType() {
				return BASIC;
			}

			@Override
			public int getNumberOfOptimizedTransitions() {
				return super.getNumberOfOptimizedTransitions() + 1;
			}

			@Override
			public Transition getOptimizedTransition(int i) {
				return i == super.getNumberOfOptimizedTransitions() ? null : super.getOptimizedTransition(i);
			}
		};
		addState(coalAtn, nullTransHost, 0);
		RuleStartState crs = new RuleStartState();
		RuleStopState css = new RuleStopState();
		crs.stopState = css;
		addState(coalAtn, crs, 0);
		addState(coalAtn, css, 0);
		mode.addTransition(new EpsilonTransition(nullTransHost));
		nullTransHost.addTransition(new EpsilonTransition(crs));

		IntervalSet adjacentSet = new IntervalSet() {
			@Override
			public List<Interval> getIntervals() {
				return Arrays.asList(Interval.of(200, 205), Interval.of(206, 210));
			}
		};
		crs.addTransition(new SetTransition(css, adjacentSet));
		crs.addTransition(new RangeTransition(css, 0, LexerModeMinterms.MAX_CODE_POINT));
		crs.addTransition(new RangeTransition(css, 10, 5));
		coalAtn.ruleToStartState = new RuleStartState[] { crs };
		coalAtn.ruleToStopState = new RuleStopState[] { css };
		coalAtn.ruleToTokenType = new int[] { 1 };
		coalAtn.lexerActions = new LexerAction[0];
		LexerModeMinterms built = LexerModeMintermsBuilder.build(coalAtn, 0);
		assertNotNull(built);
		assertEquals(built.mintermOf(202), built.mintermOf(208));
	}

	@Test
	public void testMultiHopContextGuardHashCollisionInConstructorAndLookup() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		RuleStartState r1 = new RuleStartState();
		RuleStopState s1 = new RuleStopState();
		r1.stopState = s1;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		addState(atn, r1, 1);
		addState(atn, s1, 1);

		BasicState[] callers = new BasicState[4];
		BasicState[] follows = new BasicState[4];
		for (int i = 0; i < 4; i++) {
			callers[i] = new BasicState();
			addState(atn, callers[i], 0);
			follows[i] = new BasicState();
			addState(atn, follows[i], 0);
			addState(atn, new BasicState(), 0);
			addState(atn, new BasicState(), 0);
			r0.addTransition(new EpsilonTransition(callers[i]));
			callers[i].addTransition(new RuleTransition(r1, 1, 0, follows[i]));
			follows[i].addTransition(new AtomTransition(s0, i == 3 ? 1 : (3 + i)));
			s1.addTransition(new EpsilonTransition(follows[i]));
		}
		assertEquals(4, callers[0].stateNumber);
		assertEquals(8, callers[1].stateNumber);
		assertEquals(12, callers[2].stateNumber);
		assertEquals(16, callers[3].stateNumber);

		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 1);
		addState(atn, end, 1);
		atn.defineDecisionState(dec);
		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		addState(atn, a1, 1);
		addState(atn, a2, 1);
		r1.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(s1));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		atn.freezeStatesSnapshot();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		StaticLL1Analyzer analyzer = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);
		long[] exitBits = new long[summary.wordStride];
		summary.setBit(exitBits, 1);
		MultiHopContextGuard guard = MultiHopContextGuard.buildFromExitBits(
			summary, analyzer, ci, 1, 1, exitBits, false);
		assertNotNull(guard);
		int[] retTable = InvokingReturnStateSupport.buildInvokingReturnStates(atn);
		ParserATNSimulator sim = new ParserATNSimulator(null, atn);
		ParserRuleContext root = new ParserRuleContext();
		assertEquals(1, guard.eval(sim, retTable, new ParserRuleContext(root, 4)));
		assertEquals(1, guard.eval(sim, retTable, new ParserRuleContext(root, 8)));
		assertEquals(1, guard.eval(sim, retTable, new ParserRuleContext(root, 12)));
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, retTable, new ParserRuleContext(root, 16)));
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, retTable, new ParserRuleContext(root, 999)));
	}
}
