/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests and Differential Prediction Oracle for Chunk 6 {@code D3}:
 * {@code D3.1} ({@code buildFullContextInitial} tail-call elision),
 * {@code D3.3} (transitive predicate-free short-circuit in {@link StaticLL1Analyzer}),
 * {@code D3.4} (single-edge non-epsilon fast path in {@code computeStateNextBits}),
 * and {@code D3.5} ({@link ATNStaticSummary.MemoScratch} reuse and leak-free clearing).
 */
public class TestChunk6ColdStartAndTailCallOracle {

	private static <T extends ATNState> T add(ATN atn, T state, int ruleIndex) {
		state.ruleIndex = ruleIndex;
		atn.addState(state);
		return state;
	}

	private static void wireRule(ATN atn, int idx, RuleStartState start, RuleStopState stop) {
		start.stopState = stop;
		atn.ruleToStartState[idx] = start;
		atn.ruleToStopState[idx] = stop;
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> toks = new ArrayList<>();
		for (int t : types) {
			toks.add(new CommonToken(t, "t" + t));
		}
		toks.add(new CommonToken(Token.EOF, "<EOF>"));
		return new CommonTokenStream(new ListTokenSource(toks));
	}

	private static final class OracleParser extends Parser {
		private final ATN atn;

		OracleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2", "r3" }; }
		@Override public String getGrammarFileName() { return "Oracle.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void testD31BuildFullContextInitialTailCallElisionAndMixedFlags() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];

		RuleStartState r0Start = add(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = add(atn, new RuleStopState(), 0);
		wireRule(atn, 0, r0Start, r0Stop);

		RuleStartState r1Start = add(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = add(atn, new RuleStopState(), 1);
		wireRule(atn, 1, r1Start, r1Stop);

		RuleStartState r2Start = add(atn, new RuleStartState(), 2);
		RuleStopState r2Stop = add(atn, new RuleStopState(), 2);
		wireRule(atn, 2, r2Start, r2Stop);

		// State A: non-tail call (tailCall=false, optimizedTailCall=false)
		BasicState callNonTail = add(atn, new BasicState(), 0);
		BasicState followNonTail = add(atn, new BasicState(), 0);
		RuleTransition rtNonTail = new RuleTransition(r1Start, 1, 0, followNonTail);
		rtNonTail.tailCall = false;
		rtNonTail.optimizedTailCall = false;
		callNonTail.addTransition(rtNonTail);
		followNonTail.addTransition(new AtomTransition(r0Stop, 1));

		// State B: tailCall=true, optimizedTailCall=false (MUST NOT be skipped!)
		BasicState callTailOnly = add(atn, new BasicState(), 1);
		BasicState followTailOnly = add(atn, new BasicState(), 1);
		RuleTransition rtTailOnly = new RuleTransition(r2Start, 2, 0, followTailOnly);
		rtTailOnly.tailCall = true;
		rtTailOnly.optimizedTailCall = false;
		callTailOnly.addTransition(rtTailOnly);
		followTailOnly.addTransition(new EpsilonTransition(r1Stop));

		// State C: tailCall=true, optimizedTailCall=true (MUST be skipped when optimize_tail_calls=true!)
		BasicState callOptTail = add(atn, new BasicState(), 2);
		BasicState followOptTail = add(atn, new BasicState(), 2);
		RuleTransition rtOptTail = new RuleTransition(r2Start, 2, 0, followOptTail);
		rtOptTail.tailCall = true;
		rtOptTail.optimizedTailCall = true;
		callOptTail.addTransition(rtOptTail);
		followOptTail.addTransition(new EpsilonTransition(r2Stop));

		// Build a deep chain: 1 non-tail + 1 tailCall-only + 40 optimized tail calls (exceeds initial 32 stack!)
		ParserRuleContext ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), callNonTail.stateNumber);
		ctx = new ParserRuleContext(ctx, callTailOnly.stateNumber);
		for (int i = 0; i < 40; i++) {
			ctx = new ParserRuleContext(ctx, callOptTail.stateNumber);
		}

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		PredictionContextCache cache = new PredictionContextCache();

		// With optimize_tail_calls=true: all 40 optimized tail calls skipped; non-tail AND tailCall-only preserved!
		sim.optimize_tail_calls = true;
		PredictionContext optCtx = sim.buildFullContextInitial(ctx, cache);
		assertEquals(followTailOnly.stateNumber, optCtx.getReturnState(0));
		PredictionContext parent = optCtx.getParent(0);
		assertEquals(followNonTail.stateNumber, parent.getReturnState(0));
		assertSame(PredictionContext.EMPTY_FULL, parent.getParent(0));

		// With optimize_tail_calls=false: ALL 42 frames preserved (triggers stack resize 32 -> 64)
		sim.optimize_tail_calls = false;
		PredictionContext fullCtx = sim.buildFullContextInitial(ctx, cache);
		int count = 0;
		PredictionContext cur = fullCtx;
		while (!cur.isEmpty()) {
			count++;
			cur = cur.getParent(0);
		}
		assertEquals(42, count);
		assertSame(PredictionContext.EMPTY_FULL, cur);
	}

	@Test
	public void testD31DifferentialPredictionOracleTailCallTrueVsFalse() {
		// Grammar:
		//   r0: r1 'c' ;        (non-tail)
		//   r1: r2 ;            (optimized tail call)
		//   r2: r3 ;            (tailCall=true, optimizedTailCall=false synthetic)
		//   r3: 'a' | 'a' 'b' ; (decision 0; context-sensitive when r0 vs alt caller follows)
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			wireRule(atn, r, add(atn, new RuleStartState(), r), add(atn, new RuleStopState(), r));
		}
		BasicState r0Follow = add(atn, new BasicState(), 0);
		RuleTransition rt0 = new RuleTransition(atn.ruleToStartState[1], 1, 0, r0Follow);
		atn.ruleToStartState[0].addTransition(rt0);
		r0Follow.addTransition(new AtomTransition(atn.ruleToStopState[0], 3)); // 'c'

		BasicState r1Follow = add(atn, new BasicState(), 1);
		RuleTransition rt1 = new RuleTransition(atn.ruleToStartState[2], 2, 0, r1Follow);
		rt1.tailCall = true;
		rt1.optimizedTailCall = true;
		atn.ruleToStartState[1].addTransition(rt1);
		r1Follow.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));

		BasicState r2Follow = add(atn, new BasicState(), 2);
		RuleTransition rt2 = new RuleTransition(atn.ruleToStartState[3], 3, 0, r2Follow);
		rt2.tailCall = true;
		rt2.optimizedTailCall = false; // deliberately divergent tailCall != optimizedTailCall
		atn.ruleToStartState[2].addTransition(rt2);
		r2Follow.addTransition(new EpsilonTransition(atn.ruleToStopState[2]));

		BasicBlockStartState dec = add(atn, new BasicBlockStartState(), 3);
		BlockEndState end = add(atn, new BlockEndState(), 3);
		dec.endState = end;
		BasicState alt1 = add(atn, new BasicState(), 3);
		BasicState alt2a = add(atn, new BasicState(), 3);
		BasicState alt2b = add(atn, new BasicState(), 3);
		atn.ruleToStartState[3].addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2a));
		alt1.addTransition(new AtomTransition(end, 1));
		alt2a.addTransition(new AtomTransition(alt2b, 1));
		alt2b.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(atn.ruleToStopState[3]));

		// Alternate caller path allowing 'b' after r3 in SLL so SLL conflicts on "a b"
		BasicState altCallerFollow = add(atn, new BasicState(), 0);
		altCallerFollow.addTransition(new AtomTransition(atn.ruleToStopState[0], 2));
		atn.ruleToStopState[3].addTransition(new EpsilonTransition(r2Follow));
		atn.ruleToStopState[3].addTransition(new EpsilonTransition(altCallerFollow));
		atn.ruleToStopState[2].addTransition(new EpsilonTransition(r1Follow));
		atn.ruleToStopState[1].addTransition(new EpsilonTransition(r0Follow));

		atn.defineDecisionState(dec);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		for (ATNState s : atn.states) {
			s.onlyHasEpsilonTransitions();
		}

		// Stack: r0 -> r1 (opt tail) -> r2 (tail-only)
		ParserRuleContext c0 = new ParserRuleContext(ParserRuleContext.emptyContext(), atn.ruleToStartState[0].stateNumber);
		ParserRuleContext c1 = new ParserRuleContext(c0, atn.ruleToStartState[1].stateNumber);
		ParserRuleContext c2 = new ParserRuleContext(c1, atn.ruleToStartState[2].stateNumber);

		int[][] inputs = new int[][] { { 1, 3 }, { 1, 2, 3 } };
		for (int[] inp : inputs) {
			CommonTokenStream tsTrue = streamOf(inp);
			OracleParser pTrue = new OracleParser(tsTrue, atn);
			pTrue.getInterpreter().optimize_tail_calls = true;
			pTrue.getInterpreter().enable_global_context_dfa = false;
			int altTrue = pTrue.getInterpreter().adaptivePredict(tsTrue, 0, c2);

			atn.clearDFA();
			CommonTokenStream tsFalse = streamOf(inp);
			OracleParser pFalse = new OracleParser(tsFalse, atn);
			pFalse.getInterpreter().optimize_tail_calls = false;
			pFalse.getInterpreter().enable_global_context_dfa = false;
			int altFalse = pFalse.getInterpreter().adaptivePredict(tsFalse, 0, c2);

			assertEquals("Differential oracle mismatch for input " + Arrays.toString(inp), altFalse, altTrue);
		}
	}

	@Test
	public void testD33AndD34StaticLL1AnalyzerTransitivePredicatesAndSingleEdgeFastPath() {
		// Build a parser ATN covering:
		// - rule 0 (pred-free): calls rule 1 (transitive pred!) or matches RangeTransition(2..3)
		// - rule 1 (no direct pred, calls rule 2 which HAS a direct PredicateTransition!)
		// - rule 2 (direct PredicateTransition after ActionTransition): {p}? '4' | '5'
		// - rule 3 (completely pred-free, single-edge non-epsilon transitions of EVERY kind:
		//           Atom(1), Atom(EOF), Range(2..3), Wildcard, Set(4,5), NotSet(1))
		ATN atn = new ATN(ATNType.PARSER, 8);
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			wireRule(atn, r, add(atn, new RuleStartState(), r), add(atn, new RuleStopState(), r));
		}

		// rule 0: decision 0: alt1 -> rule1 ; alt2 -> Range(2..3) ; alt3 -> rule3
		BasicBlockStartState d0 = add(atn, new BasicBlockStartState(), 0);
		BlockEndState e0 = add(atn, new BlockEndState(), 0);
		d0.endState = e0;
		BasicState r0a1 = add(atn, new BasicState(), 0);
		BasicState r0a2 = add(atn, new BasicState(), 0);
		BasicState r0a3 = add(atn, new BasicState(), 0);
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(r0a1));
		d0.addTransition(new EpsilonTransition(r0a2));
		d0.addTransition(new EpsilonTransition(r0a3));
		r0a1.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, e0));
		r0a2.addTransition(new RangeTransition(e0, 2, 3));
		r0a3.addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, e0));
		e0.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));

		// rule 1: calls rule 2 (transitive predicate propagation: rule 0 -> rule 1 -> rule 2)
		BasicState r1Follow = add(atn, new BasicState(), 1);
		atn.ruleToStartState[1].addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, r1Follow));
		r1Follow.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));

		// rule 2: decision 1: alt1 -> Action -> Predicate -> Atom(4) ; alt2 -> Atom(5)
		BasicBlockStartState d1 = add(atn, new BasicBlockStartState(), 2);
		BlockEndState e1 = add(atn, new BlockEndState(), 2);
		d1.endState = e1;
		BasicState r2a1Act = add(atn, new BasicState(), 2);
		BasicState r2a1Pred = add(atn, new BasicState(), 2);
		BasicState r2a1Tok = add(atn, new BasicState(), 2);
		BasicState r2a2Tok = add(atn, new BasicState(), 2);
		atn.ruleToStartState[2].addTransition(new EpsilonTransition(d1));
		d1.addTransition(new EpsilonTransition(r2a1Act));
		d1.addTransition(new EpsilonTransition(r2a2Tok));
		r2a1Act.addTransition(new ActionTransition(r2a1Pred, 2, 0, false));
		r2a1Pred.addTransition(new PredicateTransition(r2a1Tok, 2, 0, false));
		r2a1Tok.addTransition(new AtomTransition(e1, 4));
		r2a2Tok.addTransition(new AtomTransition(e1, 5));
		e1.addTransition(new EpsilonTransition(atn.ruleToStopState[2]));

		// rule 3: pred-free chain exercising D3.4 single-edge non-epsilon fast path on every Transition subclass
		BasicState sAtom = add(atn, new BasicState(), 3);
		BasicState sRange = add(atn, new BasicState(), 3);
		BasicState sWild = add(atn, new BasicState(), 3);
		BasicState sSet = add(atn, new BasicState(), 3);
		BasicState sNotSet = add(atn, new BasicState(), 3);
		BasicState sEof = add(atn, new BasicState(), 3);
		atn.ruleToStartState[3].addTransition(new EpsilonTransition(sAtom));
		sAtom.addTransition(new AtomTransition(sRange, 6));
		sRange.addTransition(new RangeTransition(sWild, 7, 8));
		sWild.addTransition(new WildcardTransition(sSet));
		sSet.addTransition(new SetTransition(sNotSet, IntervalSet.of(4, 5)));
		sNotSet.addTransition(new NotSetTransition(sEof, IntervalSet.of(1)));
		sEof.addTransition(new AtomTransition(atn.ruleToStopState[3], Token.EOF));

		atn.defineDecisionState(d0);
		atn.defineDecisionState(d1);
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0), new DFA(d1, 1) };

		ATNStaticSummary summary = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(summary);

		// Decision 1: tok 4 is gated by predicate -> NOT seeded in ll1SeedTemplate! tok 5 IS unique & pred-free -> alt 2!
		assertEquals(0, summary.ll1SeedTemplate[1 * 9 + 4] & 0xFF);
		assertEquals(2, summary.ll1SeedTemplate[1 * 9 + 5] & 0xFF);

		// Decision 0: tok 4 reaches rule 1 -> rule 2 -> Predicate -> MUST NOT be seeded (transitive reachesPred!)
		assertEquals(0, summary.ll1SeedTemplate[0 * 9 + 4] & 0xFF);
		// tok 5 is unpredicated in rule 2 (via rule 1) -> alt 1!
		assertEquals(1, summary.ll1SeedTemplate[0 * 9 + 5] & 0xFF);
		// tok 2, 3 -> alt 2! tok 6 -> alt 3!
		assertEquals(2, summary.ll1SeedTemplate[0 * 9 + 2] & 0xFF);
		assertEquals(2, summary.ll1SeedTemplate[0 * 9 + 3] & 0xFF);
		assertEquals(3, summary.ll1SeedTemplate[0 * 9 + 6] & 0xFF);
		// tok 1 is impossible in decision 0 -> negative reject certificate 0xFF!
		assertEquals(ATN.LL1_NO_VIABLE_ALT, summary.ll1SeedTemplate[0 * 9 + 1] & 0xFF);

		// Verify D3.4 stateNextBits matches exact expected tokens for every single-edge transition type
		assertTrue(summary.stateAcceptsToken(sAtom.stateNumber, 6));
		assertFalse(summary.stateAcceptsToken(sAtom.stateNumber, 5));
		assertTrue(summary.stateAcceptsToken(sRange.stateNumber, 7));
		assertTrue(summary.stateAcceptsToken(sRange.stateNumber, 8));
		assertFalse(summary.stateAcceptsToken(sRange.stateNumber, 6));
		assertTrue(summary.stateAcceptsToken(sWild.stateNumber, 1));
		assertTrue(summary.stateAcceptsToken(sWild.stateNumber, 8));
		assertTrue(summary.stateAcceptsToken(sSet.stateNumber, 4));
		assertTrue(summary.stateAcceptsToken(sSet.stateNumber, 5));
		assertFalse(summary.stateAcceptsToken(sSet.stateNumber, 3));
		assertFalse(summary.stateAcceptsToken(sNotSet.stateNumber, 1));
		assertTrue(summary.stateAcceptsToken(sNotSet.stateNumber, 2));
		assertTrue(summary.stateAcceptsToken(sNotSet.stateNumber, 8));
		assertTrue(summary.stateAcceptsToken(sEof.stateNumber, Token.EOF));
		assertFalse(summary.stateAcceptsToken(sEof.stateNumber, 1));

		// Verify StaticLL1Analyzer.seed() path matches positive entries of ll1SeedTemplate
		byte[] seedOnly = new byte[2 * 9];
		StaticLL1Analyzer.seed(atn, seedOnly, 9);
		assertEquals(0, seedOnly[0 * 9 + 4] & 0xFF);
		assertEquals(1, seedOnly[0 * 9 + 5] & 0xFF);
		assertEquals(2, seedOnly[0 * 9 + 2] & 0xFF);
		assertEquals(3, seedOnly[0 * 9 + 6] & 0xFF);
		assertEquals(0, seedOnly[0 * 9 + 1] & 0xFF); // seedOnly does not emit negative certificates

		// Also verify M2 AtnStatsHelper ll1TableBytes and precedenceTableBytes when populated
		StarLoopEntryState precDec = add(atn, new StarLoopEntryState(), 3);
		precDec.precedenceRuleDecision = true;
		int precIdx = atn.defineDecisionState(precDec);
		atn.clearDFA();
		atn.learnLl1Alt(0, 2, 2);
		atn.cachePrecedenceAlt(precIdx, 0, 5, 2);
		DfaStats tableStats = atn.getDfaStats();
		assertTrue(tableStats.getLl1TableBytes() > 0L);
		assertTrue(tableStats.getPrecedenceTableBytes() > 0L);
		assertTrue(tableStats.getEstimatedTotalDfaBytes() >= tableStats.getLl1TableBytes() + tableStats.getPrecedenceTableBytes());
	}

	@Test
	public void testD33PurePredicateFreeZeroUnderPassAndCallEdgeResize() {
		// 12 pred-free rules with > 24 cross-rule edges to exercise predRuleCount == 0 AND recordCallEdge array growth!
		final int nRules = 12;
		ATN atn = new ATN(ATNType.PARSER, 16);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int r = 0; r < nRules; r++) {
			wireRule(atn, r, add(atn, new RuleStartState(), r), add(atn, new RuleStopState(), r));
		}
		for (int r = 0; r < nRules; r++) {
			BasicBlockStartState blk = add(atn, new BasicBlockStartState(), r);
			BlockEndState end = add(atn, new BlockEndState(), r);
			blk.endState = end;
			atn.ruleToStartState[r].addTransition(new EpsilonTransition(blk));

			BasicState leaf = add(atn, new BasicState(), r);
			blk.addTransition(new EpsilonTransition(leaf));
			leaf.addTransition(new AtomTransition(end, r + 1));
			// Add 3 callee transitions per rule (36 edges > initial 24 cap -> resizes callCaller/callCallee!)
			for (int c = 1; c <= 3 && r + c < nRules; c++) {
				BasicState call = add(atn, new BasicState(), r);
				blk.addTransition(new EpsilonTransition(call));
				call.addTransition(new RuleTransition(atn.ruleToStartState[r + c], r + c, 0, end));
			}
			end.addTransition(new EpsilonTransition(atn.ruleToStopState[r]));
			atn.defineDecisionState(blk);
		}
		atn.decisionToDFA = new DFA[nRules];
		for (int r = 0; r < nRules; r++) {
			atn.decisionToDFA[r] = new DFA(atn.decisionToState.get(r), r);
		}
		ATNStaticSummary summary = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(summary);
		// Rule 0 alt 1 matches token 1 uniquely
		assertEquals(1, summary.ll1SeedTemplate[0 * 17 + 1] & 0xFF);
		// Last rule (11) has only 1 alt matching token 12
		assertEquals(1, summary.ll1SeedTemplate[11 * 17 + 12] & 0xFF);
	}

	@Test
	public void testD35MemoScratchReuseClearingAndOversizedDetection() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		wireRule(atn, 0, add(atn, new RuleStartState(), 0), add(atn, new RuleStopState(), 0));
		wireRule(atn, 1, add(atn, new RuleStartState(), 1), add(atn, new RuleStopState(), 1));

		// Fan-out of 36 epsilon transitions from rule 0 start to genuinely exercise MemoScratch.stack resize (32 -> 64)
		BasicState fanJoin = add(atn, new BasicState(), 0);
		for (int i = 0; i < 36; i++) {
			BasicState branch = add(atn, new BasicState(), 0);
			atn.ruleToStartState[0].addTransition(new EpsilonTransition(branch));
			branch.addTransition(new EpsilonTransition(fanJoin));
		}
		BasicState callSite = add(atn, new BasicState(), 0);
		BasicState afterCall = add(atn, new BasicState(), 0);
		fanJoin.addTransition(new EpsilonTransition(callSite));
		callSite.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, afterCall));
		afterCall.addTransition(new AtomTransition(atn.ruleToStopState[0], 2));

		// rule 1: single-leaf callee resolved via resolveDirectSingleLeaf using the SAME MemoScratch!
		BasicState r1Mid = add(atn, new BasicState(), 1);
		BasicState r1Leaf = add(atn, new BasicState(), 1);
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(r1Mid));
		r1Mid.addTransition(new EpsilonTransition(r1Leaf));
		r1Leaf.addTransition(new AtomTransition(atn.ruleToStopState[1], 1));

		// Caller-FOLLOW edge from r1Stop -> afterCall for getSllEmptyReturn
		atn.ruleToStopState[1].addTransition(new EpsilonTransition(afterCall));

		for (ATNState s : atn.states) {
			s.onlyHasEpsilonTransitions();
			s.freezeOptimizedTransitions();
		}

		ATNStaticSummary summary = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(summary);

		ATNStaticSummary.MemoScratch scratch = new ATNStaticSummary.MemoScratch();
		ATNStaticSummary.NoPredEpsilonSummary closure = summary.getNoPredClosure(atn.ruleToStartState[0], scratch);
		assertNotNull(closure);
		assertTrue("Expected MemoScratch.stack to grow past 32 on 36-way fan-out", scratch.stack.length >= 64);
		assertEquals(1, closure.directRuleCount);
		assertSame(r1Leaf, closure.ruleTargets[0]);
		assertScratchClean(scratch);

		// Reusing the SAME scratch for getSllEmptyReturn
		ATNStaticSummary.NoPredEpsilonSummary ret = summary.getSllEmptyReturn(atn.ruleToStopState[1], scratch);
		assertNotNull(ret);
		assertSame(afterCall, ret.singleAdd);
		assertScratchClean(scratch);

		// Calling 1-arg overloads (null scratch fallback) hits cache cleanly
		assertSame(closure, summary.getNoPredClosure(atn.ruleToStartState[0]));
		assertSame(ret, summary.getSllEmptyReturn(atn.ruleToStopState[1]));

		// Mid-loop abort in pushMemoTransitions: 2 valid pushes followed by an unsupported epsilon transition -> MUST clear stack!
		BasicState midAbort = new BasicState();
		midAbort.stateNumber = 500; // larger than initial visited[]
		BasicState validA = new BasicState();
		validA.stateNumber = 1;
		BasicState validB = new BasicState();
		validB.stateNumber = 2;
		midAbort.addTransition(new EpsilonTransition(validA));
		midAbort.addTransition(new EpsilonTransition(validB));
		midAbort.addTransition(new Transition(validA) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		midAbort.onlyHasEpsilonTransitions();
		midAbort.freezeOptimizedTransitions();
		assertNull(summary.getNoPredClosure(midAbort, scratch));
		assertScratchClean(scratch);

		// Null transition target inside pushMemoTransitions must return null cleanly without NPE or stack leak
		BasicState nullTargetState = new BasicState();
		nullTargetState.stateNumber = 501;
		EpsilonTransition nullTargetTrans = new EpsilonTransition(validA);
		nullTargetTrans.target = null;
		nullTargetState.addTransition(new EpsilonTransition(validA));
		nullTargetState.addTransition(nullTargetTrans);
		nullTargetState.onlyHasEpsilonTransitions();
		nullTargetState.freezeOptimizedTransitions();
		assertNull(summary.getNoPredClosure(nullTargetState, scratch));
		assertScratchClean(scratch);

		// computeSllEmptyReturn mid-loop abort on null target (ruleIndex=0 is uncached in sllEmptyReturns) -> MUST clear stack!
		RuleStopState badStop = new RuleStopState();
		badStop.ruleIndex = 0;
		badStop.stateNumber = 502;
		badStop.addTransition(new EpsilonTransition(validA));
		badStop.addTransition(nullTargetTrans);
		badStop.onlyHasEpsilonTransitions();
		badStop.freezeOptimizedTransitions();
		assertNull(summary.getSllEmptyReturn(badStop, scratch));
		assertScratchClean(scratch);

		// Callee whose single-leaf probe hits a null transition target -> falls back to RuleStartState cleanly without stack leak
		BasicState callerWithBadCallee = new BasicState();
		callerWithBadCallee.stateNumber = 503;
		RuleStartState badCallee = new RuleStartState();
		badCallee.stateNumber = 504;
		badCallee.addTransition(new EpsilonTransition(validA));
		badCallee.addTransition(nullTargetTrans);
		badCallee.onlyHasEpsilonTransitions();
		badCallee.freezeOptimizedTransitions();
		callerWithBadCallee.addTransition(new RuleTransition(badCallee, 1, 0, afterCall));
		callerWithBadCallee.onlyHasEpsilonTransitions();
		callerWithBadCallee.freezeOptimizedTransitions();
		ATNStaticSummary.NoPredEpsilonSummary badCalleeSummary = summary.getNoPredClosure(callerWithBadCallee, scratch);
		assertNotNull(badCalleeSummary);
		assertEquals(0, badCalleeSummary.directRuleCount);
		assertSame(badCallee, badCalleeSummary.ruleTargets[0]);
		assertScratchClean(scratch);

		// Oversized check on MemoScratch (independent visited & stack limits)
		assertTrue(scratch.isOversized(100, 4096));
		assertTrue(scratch.isOversized(4096, 32));
		assertFalse(scratch.isOversized(4096, 4096));
	}

	@Test
	public void testD35EpsilonClosureMemoScratchRetentionAndIndependentTrim() {
		EpsilonClosure ec = new EpsilonClosure(null);
		ATNStaticSummary.MemoScratch ms = ec.memoScratch();
		// Large grammar (6,000 states > 4,096): MUST NOT evict EpsilonClosure and MUST retain memoScratch!
		int stamp1 = ms.nextVisitedStamp(6000);
		assertTrue(ms.markVisited(5999, stamp1));
		ms.clearAll();
		assertFalse("Large grammar memoScratch must not cause EpsilonClosure eviction", ec.isOversized(4096));
		ec.unbind();
		assertSame("memoScratch <= 32768 states should be retained across unbind()", ms, ec.memoScratch);

		// Extreme grammar (40,000 states > 32,768): drops ONLY memoScratch on unbind(), still does not evict EpsilonClosure!
		int stamp2 = ms.nextVisitedStamp(40000);
		assertTrue(ms.markVisited(39999, stamp2));
		ms.clearAll();
		assertFalse(ec.isOversized(4096));
		ec.unbind();
		assertNull("memoScratch > 32768 states must be trimmed independently on unbind()", ec.memoScratch);

		// Dirty unbind (exception during close) must drop memoScratch unconditionally
		ATNStaticSummary.MemoScratch ms2 = ec.memoScratch();
		assertNotNull(ms2);
		ec.inClose = true;
		ec.unbind();
		assertFalse(ec.inClose);
		assertNull("unbindDirty() must clear memoScratch", ec.memoScratch);
	}

	private static void assertScratchClean(ATNStaticSummary.MemoScratch scratch) {
		for (int i = 0; i < scratch.stack.length; i++) {
			assertNull("MemoScratch.stack[" + i + "] leaked reference", scratch.stack[i]);
		}
		assertTrue(scratch.adds.isEmpty());
		assertTrue(scratch.rules.isEmpty());
		assertTrue(scratch.precLoops.isEmpty());
		assertTrue(scratch.stops.isEmpty());
	}
}
