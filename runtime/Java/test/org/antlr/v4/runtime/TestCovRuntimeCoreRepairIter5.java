/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.AtnRepairSearchTable.ClosureResult;
import org.antlr.v4.runtime.AtnRepairSearchTable.PrecNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SearchNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SimConfig;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.SingletonPredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link DefaultErrorStrategy},
 * {@link AtnRepairSimulator}, {@link AtnRepairSearchTable},
 * {@link BoundedRepairErrorStrategy}, and {@link ResilientErrorStrategy}.
 */
public class TestCovRuntimeCoreRepairIter5 {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;
	private static final int T_D = 4;
	private static final int T_SEMI = 5;
	private static final int T_LP = 6;
	private static final int T_RP = 7;
	private static final int T_BAD = 8;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'d'", "';'", "'('", "')'", "'bad'" },
		new String[] { null, "A", "B", "C", "D", "SEMI", "LP", "RP", "BAD" }
	);

	private static class MiniParser extends Parser {
		ATN atn;
		Vocabulary vocab = VOCAB;
		boolean returnNullInput;
		boolean sempredResult = true;
		String sempredText;
		int extraConsumesOnConsume;
		final List<String> errors = new ArrayList<String>();

		MiniParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
			removeErrorListeners();
			addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T offending,
														  int line, int charPositionInLine,
														  String msg, RecognitionException e)
				{
					errors.add(msg);
				}
			});
		}

		@Override public ATN getATN() { return atn; }
		@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public TokenStream getInputStream() { return returnNullInput ? null : super.getInputStream(); }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return sempredText; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return sempredResult; }

		@Override
		public Token consume() {
			Token t = super.consume();
			if (extraConsumesOnConsume > 0 && _input != null) {
				int extra = extraConsumesOnConsume;
				extraConsumesOnConsume = 0;
				for (int i = 0; i < extra && _input.LA(1) != Token.EOF; i++) {
					super.consume();
				}
			}
			return t;
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String txt = t == Token.EOF ? "<EOF>" : ("t" + t);
			CommonToken ct = new CommonToken(t, txt);
			ct.setTokenIndex(i);
			ct.setLine(1);
			ct.setCharPositionInLine(i);
			toks.add(ct);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		toks.add(eof);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	/** Builds r0: A B C D EOF. */
	private static ATN buildLinearAtn(int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		BasicState s1 = new BasicState(); s1.ruleIndex = 0;
		BasicState s2 = new BasicState(); s2.ruleIndex = 0;
		BasicState s3 = new BasicState(); s3.ruleIndex = 0;
		BasicState s4 = new BasicState(); s4.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start); atn.addState(s1); atn.addState(s2); atn.addState(s3); atn.addState(s4); atn.addState(stop);
		start.addTransition(new AtomTransition(s1, T_A));
		s1.addTransition(new AtomTransition(s2, T_B));
		s2.addTransition(new AtomTransition(s3, T_C));
		s3.addTransition(new AtomTransition(s4, T_D));
		s4.addTransition(new AtomTransition(stop, Token.EOF));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	@Test
	public void testDefaultErrorStrategyHooksAndOutOfBoundsSingleTokenDeletion() throws RecognitionException {
		// Build ATN with an optional block so nextTokens(s) contains EPSILON and sync() latches nextTokensContext.
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		BasicBlockStartState opt = new BasicBlockStartState(); opt.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		opt.endState = end;
		end.startState = opt;
		atn.addState(start); atn.addState(opt); atn.addState(body); atn.addState(end); atn.addState(stop);
		atn.defineDecisionState(opt);
		start.addTransition(new EpsilonTransition(opt));
		opt.addTransition(new EpsilonTransition(body));
		opt.addTransition(new EpsilonTransition(end));
		body.addTransition(new AtomTransition(end, T_A));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		// Trivial subclass (isBaseStrategy == false) that inherits base onLatchNextTokens / onClearNextTokens!
		DefaultErrorStrategy subStrategy = new DefaultErrorStrategy() {};
		MiniParser p = new MiniParser(streamOf(T_B, T_A), atn);
		p.setErrorHandler(subStrategy);
		p._ctx = new ParserRuleContext();
		p.setState(opt.stateNumber);
		subStrategy.sync(p); // latches nextTokensContext -> invokes DefaultErrorStrategy.onLatchNextTokens (L377)
		assertNotNull(subStrategy.nextTokensContext);
		p.consume(); // advance from T_B to T_A
		subStrategy.sync(p); // LA(1)==T_A in nextTokens -> clears nextTokensContext -> invokes onClearNextTokens (L373)!
		assertNull(subStrategy.nextTokensContext);

		// Base DefaultErrorStrategy with atn.states.get(state) == null on 1st getATN() call, valid ATN on 2nd -> hits L710 (100% L / 100% B!)
		final ATN nullSlotAtn = new ATN(ATNType.PARSER, 10);
		nullSlotAtn.states.add(null);
		DefaultErrorStrategy base = new DefaultErrorStrategy();
		final int[] atnCalls = new int[1];
		MiniParser p2 = new MiniParser(streamOf(T_BAD, T_A), atn) {
			@Override
			public ATN getATN() {
				return (++atnCalls[0] == 1) ? nullSlotAtn : super.getATN();
			}
		};
		p2.setErrorHandler(base);
		p2._ctx = new ParserRuleContext();
		p2.setState(0);
		Token recovered = base.singleTokenDeletion(p2);
		assertNotNull(recovered);
		assertEquals(T_A, recovered.getType());
	}

	@Test
	public void testAtnRepairSimulatorMissingLinesAndDeepBranches() {
		// 1. panicStopAnchor & high editCost + expandedOut == null / empty array checks
		ATN lin = buildLinearAtn(10);
		MiniParser p1 = new MiniParser(streamOf(T_BAD, T_B, T_C, T_D), lin);
		p1._ctx = new ParserRuleContext();
		p1.setState(lin.ruleToStartState[0].stateNumber);
		DelimiterRecoveryTable maxCostTable = DelimiterRecoveryTable.builder()
			.panicStopAnchor(T_BAD)
			.editCost(T_A, 1000000, 1)
			.build();
		int[] exp = new int[1];
		assertNull(AtnRepairSimulator.findRepair(p1, maxCostTable, true, 2, 2, 32, 32, exp));
		assertTrue(exp[0] > 0);
		// Also test expandedOut == null and expandedOut = new int[0] on both null & accepted returns
		assertNull(AtnRepairSimulator.findRepair(p1, maxCostTable, false, 1, 2, 0, 10, null));
		assertNull(AtnRepairSimulator.findRepair(p1, maxCostTable, true, 1, 2, 8, 8, new int[0]));

		// 2. inserted == null (L275): T_A leads into state gated solely by failing PrecedencePredicateTransition(1)
		//    while active precedence is 10, and also ActionTransition + allow-listed PredicateTransition after shift.
		ATN precAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; r0.isPrecedenceRule = true;
		BasicBlockStartState r0blk = new BasicBlockStartState(); r0blk.ruleIndex = 0;
		BlockEndState r0end = new BlockEndState(); r0end.ruleIndex = 0;
		BasicState altA = new BasicState(); altA.ruleIndex = 0;
		BasicState altAct = new BasicState(); altAct.ruleIndex = 0;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicState afterPred = new BasicState(); afterPred.ruleIndex = 0;
		BasicState afterAct = new BasicState(); afterAct.ruleIndex = 0;
		BasicState afterB = new BasicState(); afterB.ruleIndex = 0;
		BasicState afterC = new BasicState(); afterC.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		r0blk.endState = r0end; r0end.startState = r0blk;
		precAtn.addState(r0); precAtn.addState(r0blk); precAtn.addState(r0end);
		precAtn.addState(altA); precAtn.addState(altAct);
		precAtn.addState(afterA); precAtn.addState(afterPred);
		precAtn.addState(afterAct); precAtn.addState(afterB); precAtn.addState(afterC); precAtn.addState(stop0);
		precAtn.defineDecisionState(r0blk);
		r0.addTransition(new EpsilonTransition(r0blk));
		r0blk.addTransition(new EpsilonTransition(altA));
		r0blk.addTransition(new EpsilonTransition(altAct));
		altA.addTransition(new AtomTransition(afterA, T_A));
		altAct.addTransition(new ActionTransition(afterAct, 0, 0, false));
		afterA.addTransition(new PrecedencePredicateTransition(r0end, 1)); // fails when prec == 10!
		afterAct.addTransition(new AtomTransition(afterB, T_B));
		afterB.addTransition(new PredicateTransition(afterPred, 0, 0, false)); // non-ctx pred evaluated after shift (allowLiveSempred=false -> opaque!)
		afterPred.addTransition(new AtomTransition(afterC, T_C));
		afterC.addTransition(new AtomTransition(r0end, T_D));
		r0end.addTransition(new EpsilonTransition(stop0));
		precAtn.ruleToStartState = new RuleStartState[] { r0 };
		precAtn.ruleToStopState = new RuleStopState[] { stop0 };

		MiniParser p2 = new MiniParser(streamOf(T_B, T_D), precAtn);
		p2._ctx = new ParserRuleContext();
		p2._precedenceStack.push(10);
		p2.sempredText = "true";
		p2.setState(r0.stateNumber);
		// Shift T_B first, then insert T_C after shifting (hits cur.hasShifted == true in expandInserts L285/L287!)
		// Also tries inserting T_A at root -> afterA has only PrecedencePredicate(1) < 10 -> stepToken returns null (L275)!
		AtnRepairSimulator.RepairPlan shiftedPlan = AtnRepairSimulator.findRepair(
			p2, DelimiterRecoveryTable.builder().build(), false, 2, 2, 64, 64, null);
		assertNull(shiftedPlan); // initialDeletes==0 && initialInsertCount==0 -> checkAccepted returns null!

		// Now start with missing T_B before T_B T_C T_D so shift happens AND ActionTransition + post-shift insert/delete!
		MiniParser p2b = new MiniParser(streamOf(T_BAD, T_B, T_BAD, T_C, T_D), precAtn);
		p2b._ctx = null; // hits recognizer._ctx == null (L167)!
		p2b._precedenceStack.push(10);
		p2b.setState(r0.stateNumber);
		AtnRepairSimulator.RepairPlan plan2b = AtnRepairSimulator.findRepair(
			p2b, DelimiterRecoveryTable.builder().build(), false, 3, 2, 128, 128, new int[0]);
		assertNotNull(plan2b);
		assertEquals(1, plan2b.deleteCount);

		// 3. closeRuleStop with retState == EMPTY_LOCAL_STATE_KEY and EMPTY_FULL_STATE_KEY (L423, L425-426),
		//    plus out-of-range ruleIndex / null ruleToStartState / null follow state (L417, L420, L428, L431),
		//    plus MAX_RULE_DEPTH (16) and null followState on RuleTransition (L481, L485).
		ATN callAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState cr0 = new RuleStartState(); cr0.ruleIndex = 0; cr0.isPrecedenceRule = true;
		RuleStopState cstop0 = new RuleStopState(); cstop0.ruleIndex = 0;
		cr0.stopState = cstop0;
		BasicState callSite = new BasicState(); callSite.ruleIndex = 0;
		BasicState fakeFollow = new BasicState(); fakeFollow.ruleIndex = 0;
		BasicState nullSlotTarget = new BasicState(); nullSlotTarget.ruleIndex = 0;
		RuleStartState cr1 = new RuleStartState(); cr1.ruleIndex = 1;
		RuleStopState cstop1 = new RuleStopState(); cstop1.ruleIndex = 1;
		cr1.stopState = cstop1;
		callAtn.addState(cr0); callAtn.addState(cstop0); callAtn.addState(callSite);
		callAtn.addState(fakeFollow); callAtn.addState(nullSlotTarget);
		callAtn.addState(cr1); callAtn.addState(cstop1);
		// Recursive rule call to trigger MAX_RULE_DEPTH >= 16 AND a RuleTransition with followState == null
		cr0.addTransition(new RuleTransition(cr0, 0, 0, fakeFollow));
		cr0.addTransition(new RuleTransition(cr1, 1, 0, null)); // null followState!
		callSite.addTransition(new RuleTransition(cr1, 1, 0, fakeFollow));
		cr1.addTransition(new AtomTransition(cstop1, T_A));
		// Out-of-range retState, s.ruleIndex < 0, null ATN state at retState, and prec == null in closeRuleStop (L417, L420, L428, L431)
		fakeFollow.stateNumber = 9999; // retState >= atn.states.size()
		callAtn.ruleToStartState = new RuleStartState[] { cr0, null }; // null slot at ruleIndex 1!
		callAtn.ruleToStopState = new RuleStopState[] { cstop0, cstop1 };

		MiniParser p3 = new MiniParser(streamOf(T_BAD), callAtn);
		ParserRuleContext parentCtx = new ParserRuleContext(null, -1);
		ParserRuleContext childCtx = new ParserRuleContext(parentCtx, callSite.stateNumber);
		p3._ctx = childCtx;
		p3.setState(cr1.stateNumber);
		cstop1.ruleIndex = -1; // s.ruleIndex < 0 -> L417 false arm
		AtnRepairSimulator.findRepair(p3, DelimiterRecoveryTable.builder().build(), false, 1, 2, 32, 32, exp);
		// Null ATN state at retState
		callAtn.states.set(nullSlotTarget.stateNumber, null);
		fakeFollow.stateNumber = nullSlotTarget.stateNumber;
		cstop1.ruleIndex = 0; // precedence rule stop with cfg.prec == null -> L420 false arm!
		p3._precedenceStack.clear();
		AtnRepairSimulator.findRepair(p3, DelimiterRecoveryTable.builder().build(), false, 1, 2, 32, 32, exp);

		// 4. DecisionState with 1 transition & single epsilon transition in isStraightLineMatch (L320, L323)
		//    plus MAX_CONFIGS_PER_NODE (32) saturation in stepToken & close (L336, L339, L366, L390)
		//    plus allow-listed sempred returning false at start (L497-500).
		ATN wideAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState wr0 = new RuleStartState(); wr0.ruleIndex = 0;
		BasicBlockStartState dec1 = new BasicBlockStartState(); dec1.ruleIndex = 0;
		RuleStopState wstop = new RuleStopState(); wstop.ruleIndex = 0;
		wr0.stopState = wstop;
		wideAtn.addState(wr0); wideAtn.addState(dec1); wideAtn.addState(wstop);
		wideAtn.defineDecisionState(dec1);
		dec1.addTransition(new AtomTransition(wstop, T_A)); // DecisionState with 1 non-epsilon transition -> isStraightLineMatch false!
		wr0.addTransition(new EpsilonTransition(dec1));
		// Add 35 parallel states matching T_B to saturate MAX_CONFIGS_PER_NODE (32) in both close and stepToken
		for (int i = 0; i < 35; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0;
			wideAtn.addState(bs);
			wr0.addTransition(new EpsilonTransition(bs));
			bs.addTransition(new AtomTransition(wstop, T_B));
			bs.addTransition(new AtomTransition(dec1, T_C));
		}
		// Add a failing PredicateTransition (allow-listed)
		BasicState predTarget = new BasicState(); predTarget.ruleIndex = 0;
		wideAtn.addState(predTarget);
		wr0.addTransition(new PredicateTransition(predTarget, 0, 0, false));
		predTarget.addTransition(new AtomTransition(wstop, T_D));
		wideAtn.ruleToStartState = new RuleStartState[] { wr0 };
		wideAtn.ruleToStopState = new RuleStopState[] { wstop };

		MiniParser p4 = new MiniParser(streamOf(T_B, T_A), wideAtn);
		p4._ctx = new ParserRuleContext();
		p4.sempredText = "true";
		p4.sempredResult = false;
		p4.setState(dec1.stateNumber);
		AtnRepairSimulator.findRepair(p4, DelimiterRecoveryTable.builder().build(), false, 1, 2, 32, 32, exp);
		p4.setState(wr0.stateNumber);
		AtnRepairSimulator.findRepair(p4, DelimiterRecoveryTable.builder().build(), false, 1, 2, 64, 64, exp);
		assertTrue(exp[0] > 0);
	}

	@Test
	public void testAtnRepairSearchTableBranches() {
		// isBitSet null, tok < 1, word >= bits.length
		long[] bits = new long[] { 1L << T_RP };
		assertFalse(AtnRepairSearchTable.isBitSet(null, T_RP));
		assertFalse(AtnRepairSearchTable.isBitSet(bits, 0));
		assertFalse(AtnRepairSearchTable.isBitSet(bits, 200));
		assertTrue(AtnRepairSearchTable.isBitSet(bits, T_RP));

		// markVisited: VISIT_INSERT, VISIT_UPDATE (better score), VISIT_REJECT (worse score), MAX_VISITED_ENTRIES cap
		long[] keys = new long[AtnRepairSearchTable.VISITED_CAPACITY];
		int[] scores = new int[AtnRepairSearchTable.VISITED_CAPACITY];
		Arrays.fill(scores, Integer.MAX_VALUE);
		assertEquals(AtnRepairSearchTable.VISIT_INSERT, AtnRepairSearchTable.markVisited(keys, scores, 42L, 10, 0));
		assertEquals(AtnRepairSearchTable.VISIT_UPDATE, AtnRepairSearchTable.markVisited(keys, scores, 42L, 5, 1));
		assertEquals(AtnRepairSearchTable.VISIT_REJECT, AtnRepairSearchTable.markVisited(keys, scores, 42L, 8, 1));
		assertEquals(AtnRepairSearchTable.VISIT_REJECT,
			AtnRepairSearchTable.markVisited(keys, scores, 99L, 1, AtnRepairSearchTable.MAX_VISITED_ENTRIES));

		// isBetter tie-breaker matrix: deleteCount, closesOpenCloser, editCount, seqId
		ATN atn = buildLinearAtn(40);
		SimConfig cfg = new SimConfig(atn.states.get(0), PredictionContext.EMPTY_FULL, null, 0, false);
		ClosureResult cr = new ClosureResult(new SimConfig[] { cfg }, 1, false, false, false);
		SearchNode n1 = new SearchNode(cr, 0, 5, 0, 1, 1, 0, 1, null, 0, false, false, false, 1);
		SearchNode n2 = new SearchNode(cr, 0, 5, 0, 1, 1, 0, 1, null, 0, false, false, true, 2);
		SearchNode n3 = new SearchNode(cr, 0, 5, 0, 2, 1, 0, 1, null, 0, false, false, true, 3);
		SearchNode n4 = new SearchNode(cr, 0, 5, 0, 2, 1, 0, 1, null, 0, false, false, true, 4);
		assertTrue(AtnRepairSearchTable.isBetter(n2, n1));  // closesOpenCloser true beats false
		assertFalse(AtnRepairSearchTable.isBetter(n1, n2));
		assertTrue(AtnRepairSearchTable.isBetter(n2, n3));  // lower editCount wins
		assertTrue(AtnRepairSearchTable.isBetter(n3, n4));  // lower seqId wins
		assertFalse(AtnRepairSearchTable.isBetter(n4, n3));

		// collectInsertCandidates: saturation at dst.length (16), duplicate token dedup, NotSet excluding unclosedCloser
		ATN candAtn = new ATN(ATNType.PARSER, 40);
		RuleStartState s0 = new RuleStartState(); s0.ruleIndex = 0;
		BasicState s1 = new BasicState(); s1.ruleIndex = 0;
		BasicState s2 = new BasicState(); s2.ruleIndex = 0;
		RuleStopState st = new RuleStopState(); st.ruleIndex = 0;
		s0.stopState = st;
		candAtn.addState(s0); candAtn.addState(s1); candAtn.addState(s2); candAtn.addState(st);
		// Range [1..20] fills dst(16), SetTransition + NotSetTransition + WildcardTransition hit count == dst.length & excluded closer
		s0.addTransition(new AtomTransition(s1, T_A));
		s0.addTransition(new AtomTransition(s1, T_A)); // duplicate -> addCandidate dedup (L417)
		s0.addTransition(new RangeTransition(s1, 1, 25)); // saturates dst.length in RangeTransition
		s1.addTransition(new SetTransition(st, IntervalSet.of(1, 25))); // saturates dst.length in SetTransition
		s2.addTransition(new NotSetTransition(st, IntervalSet.of(T_RP))); // excludes unclosedCloser T_RP!
		s2.addTransition(new WildcardTransition(st));
		candAtn.ruleToStartState = new RuleStartState[] { s0 };
		candAtn.ruleToStopState = new RuleStopState[] { st };

		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		int[] dst = new int[4];
		ClosureResult cRange = new ClosureResult(
			new SimConfig[] { new SimConfig(s0, PredictionContext.EMPTY_FULL, null, 0, false) }, 1, false, false, false);
		assertEquals(4, AtnRepairSearchTable.collectInsertCandidates(cRange, candAtn, null, bits, dt, dst));
		ClosureResult cSet = new ClosureResult(
			new SimConfig[] { new SimConfig(s1, PredictionContext.EMPTY_FULL, null, 0, false) }, 1, false, false, false);
		assertEquals(4, AtnRepairSearchTable.collectInsertCandidates(cSet, candAtn, null, bits, dt, dst));
		ClosureResult cNotSet = new ClosureResult(
			new SimConfig[] { new SimConfig(s2, PredictionContext.EMPTY_FULL, null, 0, false) }, 1, false, false, false);
		int gotNotSet = AtnRepairSearchTable.collectInsertCandidates(cNotSet, candAtn, null, bits, dt, dst);
		assertEquals(4, gotNotSet);
		// Multi-config closure where first config already fills dst -> exits outer loop on count < dst.length
		ClosureResult cTwo = new ClosureResult(
			new SimConfig[] {
				new SimConfig(s0, PredictionContext.EMPTY_FULL, null, 0, false),
				new SimConfig(s1, PredictionContext.EMPTY_FULL, null, 0, false)
			}, 2, false, false, false);
		assertEquals(4, AtnRepairSearchTable.collectInsertCandidates(cTwo, candAtn, null, bits, dt, dst));
	}

	@Test
	public void testBoundedRepairErrorStrategyDeepLinesAndBranches() throws RecognitionException {
		ATN lin = buildLinearAtn(10);

		// 1. sync() delete loop hitting input.LA(1) == EOF early (L311) via extraConsumesOnConsume
		//    Need a 2-delete sync plan: [BAD, BAD, A, B, C, D] at start state, consume() jumps to EOF on 1st delete!
		BoundedRepairErrorStrategy strat = new BoundedRepairErrorStrategy();
		strat.setMaxEdits(2);
		strat.setShiftHorizon(2);
		MiniParser pSyncEof = new MiniParser(streamOf(T_BAD, T_BAD, T_A, T_B, T_C, T_D), lin);
		pSyncEof.setErrorHandler(strat);
		pSyncEof._ctx = new ParserRuleContext();
		pSyncEof.setState(lin.ruleToStartState[0].stateNumber);
		pSyncEof.extraConsumesOnConsume = 10; // advances straight to EOF during 1st consume() -> 2nd iteration hits L311!
		strat.sync(pSyncEof);
		assertEquals(Token.EOF, pSyncEof.getInputStream().LA(1));

		// 2. Case B substitution delete loop hitting input.LA(1) == EOF early (L353)!
		//    Input [BAD, BAD, B, C, D]: plan = delete 2 BAD + insert A (total 3 edits), consume jumps to EOF -> L353!
		BoundedRepairErrorStrategy stratB = new BoundedRepairErrorStrategy();
		stratB.setMaxEdits(3);
		stratB.setShiftHorizon(2);
		MiniParser pCaseBEof = new MiniParser(streamOf(T_BAD, T_BAD, T_B, T_C, T_D), lin);
		pCaseBEof.setErrorHandler(stratB);
		pCaseBEof._ctx = new ParserRuleContext();
		pCaseBEof.setState(lin.ruleToStartState[0].stateNumber);
		pCaseBEof.extraConsumesOnConsume = 10;
		Token subTok = stratB.recoverInline(pCaseBEof);
		assertNotNull(subTok);
		assertEquals(T_A, subTok.getType());

		// 3. currentStateAccepts with tokenType == Token.INVALID_TYPE (L415) & Token.EOF (L414)
		//    AND summary == null fallback (L429) using an ATNType.LEXER ATN (StaticLL1Analyzer.isWithinBudget == false)!
		ATN lexTypedAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		BasicState ls1 = new BasicState(); ls1.ruleIndex = 0;
		BasicState ls2 = new BasicState(); ls2.ruleIndex = 0;
		RuleStopState lstop = new RuleStopState(); lstop.ruleIndex = 0;
		lr0.stopState = lstop;
		lexTypedAtn.addState(lr0); lexTypedAtn.addState(ls1); lexTypedAtn.addState(ls2); lexTypedAtn.addState(lstop);
		lr0.addTransition(new AtomTransition(ls1, T_A));
		ls1.addTransition(new AtomTransition(ls2, T_B));
		ls2.addTransition(new AtomTransition(lstop, T_C));
		lexTypedAtn.ruleToStartState = new RuleStartState[] { lr0 };
		lexTypedAtn.ruleToStopState = new RuleStopState[] { lstop };
		assertNull(lexTypedAtn.getStaticSummary());

		BoundedRepairErrorStrategy stratNoSum = new BoundedRepairErrorStrategy();
		stratNoSum.setMaxEdits(2);
		stratNoSum.setShiftHorizon(2);
		MiniParser pNoSum = new MiniParser(streamOf(T_B, T_C), lexTypedAtn) {
			@Override
			public IntervalSet getExpectedTokens() {
				return IntervalSet.of(T_A);
			}
		};
		pNoSum.setErrorHandler(stratNoSum);
		pNoSum._ctx = new ParserRuleContext();
		pNoSum.setState(lr0.stateNumber);
		// Missing T_A -> Case C -> currentStateAccepts -> summary == null -> L429!
		Token insNoSum = stratNoSum.recoverInline(pNoSum);
		assertEquals(T_A, insNoSum.getType());

		// Also hit L414-415 (tokenType == Token.INVALID_TYPE in Case A): once shift-horizon LA(3) has been queried during search,
		// return INVALID_TYPE on the subsequent realizeInlinePlan LA(2) call!
		final CommonTokenStream backing = streamOf(T_BAD, T_A, T_B, T_C, T_D);
		final boolean[] sawLa3 = new boolean[1];
		TokenStream trickyStream = new CommonTokenStream(new ListTokenSource(backing.getTokens())) {
			@Override
			public int LA(int i) {
				if (i == 3) {
					sawLa3[0] = true;
				}
				if (i == 2 && sawLa3[0]) {
					return Token.INVALID_TYPE;
				}
				return super.LA(i);
			}
		};
		((CommonTokenStream) trickyStream).fill();
		BoundedRepairErrorStrategy stratInv = new BoundedRepairErrorStrategy();
		stratInv.setMaxEdits(1);
		stratInv.setShiftHorizon(2);
		MiniParser pInv = new MiniParser(trickyStream, lin);
		pInv.setErrorHandler(stratInv);
		pInv._ctx = new ParserRuleContext();
		pInv.setState(lin.ruleToStartState[0].stateNumber);
		try {
			stratInv.recoverInline(pInv);
			fail("expected InputMismatchException");
		}
		catch (InputMismatchException expected) {
			assertSame(pInv, expected.getRecognizer());
		}

		// Also BoundedRepairErrorStrategy sync() with summary == null (L273) & atn == null (L271) & input == null (L223, L271)
		BoundedRepairErrorStrategy stratNull = new BoundedRepairErrorStrategy();
		MiniParser pNull = new MiniParser(streamOf(T_A, T_B), lexTypedAtn);
		pNull.setErrorHandler(stratNull);
		pNull._ctx = new ParserRuleContext();
		pNull.setState(lr0.stateNumber);
		stratNull.sync(pNull); // summary == null -> L273 false arm!
		pNull.atn = null;
		try {
			stratNull.sync(pNull); // atn == null -> L271 false arm!
			fail("expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		pNull.returnNullInput = true;
		try {
			stratNull.recoverInline(pNull);
			fail("expected RuntimeException");
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}

		// 4. Exhaust per-index repair attempts (!canAttemptRepairAt) & null input/ATN guards
		//    + custom ErrorMessageCatalog on Case A/B/C + createExactMissingSymbol with EOF & null input/LT(-1) IOOBE!
		BoundedRepairErrorStrategy stratBud = new BoundedRepairErrorStrategy();
		stratBud.setMaxEdits(1);
		stratBud.setShiftHorizon(2);
		stratBud.setMaxTotalRepairNodesPerParse(256);
		stratBud.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "CAT:" + ctx.getSiteKind() + ":" + ctx.getExpectedTokenType();
			}
		});
		MiniParser pBud = new MiniParser(streamOf(T_B, T_C, T_D), lin);
		pBud.setErrorHandler(stratBud);
		pBud._ctx = new ParserRuleContext();
		pBud.setState(lin.ruleToStartState[0].stateNumber);
		// Case C with catalog non-null + index 0 (LT(-1) returns null -> L525/L528)
		Token catIns = stratBud.recoverInline(pBud);
		assertEquals(T_A, catIns.getType());
		assertTrue(pBud.errors.get(0).startsWith("CAT:MATCH:"));

		// Second call at same index 0 hits !canAttemptRepairAt(0) (since repairsAtCurrentIndex == 1 == maxEdits)!
		Token fallbackIns = stratBud.recoverInline(pBud);
		assertEquals(T_A, fallbackIns.getType());
		// sync() with atn == null and input == null, plus exhausted budget
		pBud.atn = null;
		stratBud.sync(pBud); // inErrorRecoveryMode == true -> early return; clear first:
		stratBud.endErrorCondition(pBud);
		pBud.atn = lin;
		pBud.setState(lin.ruleToStartState[0].stateNumber);
		stratBud.sync(pBud); // !canAttemptRepairAt at index 0 -> falls to super.sync!

		// Case C with expectedTokenType == Token.EOF (EOF missing before EOF? No, at state s4 expecting EOF!)
		// Plus Case A with deleteCount == 1 & custom catalog & reportExtraneousRange while inErrorRecoveryMode
		BoundedRepairErrorStrategy stratCatA = new BoundedRepairErrorStrategy();
		stratCatA.setMaxEdits(2);
		stratCatA.setShiftHorizon(2);
		stratCatA.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "CAT_UNWANTED";
			}
		});
		MiniParser pCatA = new MiniParser(streamOf(T_BAD, T_A, T_B, T_C, T_D), lin);
		pCatA.setErrorHandler(stratCatA);
		pCatA._ctx = new ParserRuleContext();
		pCatA.setState(lin.ruleToStartState[0].stateNumber);
		Token matchedA = stratCatA.recoverInline(pCatA);
		assertEquals(T_A, matchedA.getType());
		assertEquals("CAT_UNWANTED", pCatA.errors.get(0));

		// Case B with catalog non-null + inErrorRecoveryMode == true on Case C (hits L494)
		BoundedRepairErrorStrategy stratRec = new BoundedRepairErrorStrategy();
		stratRec.setMaxEdits(2);
		stratRec.setShiftHorizon(2);
		stratRec.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "CAT_SUB";
			}
		});
		MiniParser pRec = new MiniParser(streamOf(T_BAD, T_B, T_C, T_D), lin);
		pRec.setErrorHandler(stratRec);
		pRec._ctx = new ParserRuleContext();
		pRec.setState(lin.ruleToStartState[0].stateNumber);
		Token subTok2 = stratRec.recoverInline(pRec);
		assertEquals(T_A, subTok2.getType());
		assertEquals("CAT_SUB", pRec.errors.get(0));
		// Now still inErrorRecoveryMode == true; advance to s1 and trigger Case C (missing T_B) -> hits L494!
		pRec.setState(lin.states.get(1).stateNumber);
		// Put input at T_C so T_B is missing while in error recovery mode
		pRec.setInputStream(streamOf(T_C, T_D));
		pRec.getInputStream().LA(1);
		stratRec.beginErrorCondition(pRec);
		Token insInRec = stratRec.recoverInline(pRec);
		assertEquals(T_B, insInRec.getType());
		assertEquals(1, pRec.errors.size()); // suppressed because inErrorRecoveryMode == true!
	}

	@Test
	public void testResilientErrorStrategyDeepBranches() throws RecognitionException {
		// 1. Build ATN with StarLoopEntryState, StarLoopbackState, and optional block for nextTokens latch
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		StarLoopEntryState loopEntry = new StarLoopEntryState(); loopEntry.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		StarLoopbackState loopBack = new StarLoopbackState(); loopBack.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		loopEntry.loopBackState = loopBack;
		atn.addState(start); atn.addState(loopEntry); atn.addState(body); atn.addState(loopBack); atn.addState(stop);
		atn.defineDecisionState(loopEntry);
		start.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(body));
		loopEntry.addTransition(new EpsilonTransition(stop));
		body.addTransition(new AtomTransition(loopBack, T_A));
		loopBack.addTransition(new EpsilonTransition(loopEntry));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		ResilientErrorStrategy res = new ResilientErrorStrategy();
		MiniParser p = new MiniParser(streamOf(T_B, T_A), atn); // LA(1)==T_B != T_A -> probe == 0 at loopEntry!
		p.setErrorHandler(res);
		p._ctx = new ParserRuleContext();

		// onLatchNextTokens with _input == null (L331)
		TokenStream savedIn = p._input;
		p._input = null;
		res.onLatchNextTokens(p);
		p._input = savedIn;

		// sync() at loopEntry (probe == 0) twice: 1st latches nextTokensContext, 2nd sees nextTokensContext != null (L356)
		p.setState(loopEntry.stateNumber);
		res.sync(p);
		assertNotNull(res.nextTokensContext);
		res.sync(p);
		// Also sync() when getInputStream() returns null on probe == 0 after clearing nextTokensContext
		res.clearResilientNextTokensContext();
		p.returnNullInput = true;
		res.sync(p);
		p.returnNullInput = false;

		// tryStarLoopEntryStay & findMissingSeparatorOnSync with state < 0 (L408, L436)
		p.setState(-1);
		assertEquals(Token.INVALID_TYPE, res.findMissingSeparatorOnSync(p));
		try {
			res.sync(p);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(-1, p.getState());
		}

		// reportFailedPredicate with offendingState == INVALID_STATE_NUMBER (L537) & formatWithCatalog branches (L567)
		BasicState predSt = new BasicState(); predSt.ruleIndex = 0;
		atn.addState(predSt);
		predSt.addTransition(new PredicateTransition(stop, 0, 0, false));
		res.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "FP:" + ctx.getRuleIndex() + ":" + ctx.getCallerRuleIndex() + ":" + ctx.getOffendingTokenType();
			}
		});
		p._ctx = null; // ctx == null in formatWithCatalog
		p.returnNullInput = true; // input == null in formatWithCatalog & shouldSuppressByDistance & recordReportedErrorIndex
		p.setState(predSt.stateNumber);
		FailedPredicateException fpe = new FailedPredicateException(p, "p", "msg") {
			private static final long serialVersionUID = 1L;
			@Override public IntervalSet getExpectedTokens() { return null; }
		};
		fpe.setOffendingState(ATNState.INVALID_STATE_NUMBER);
		res.reportFailedPredicate(p, fpe);
		assertTrue(p.errors.get(0).startsWith("FP:0:-1:"));

		// formatWithCatalog with ctx == null, atn == null, and LT(-1) throwing UnsupportedOperationException
		p.returnNullInput = false;
		p.atn = null;
		TokenStream uoeStream = new UnbufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_A, "a")))) {
			@Override
			public Token LT(int i) {
				if (i < 0) {
					throw new UnsupportedOperationException("no lookback");
				}
				return super.LT(i);
			}
		};
		p.setInputStream(uoeStream);
		String formatted = res.formatWithCatalog(p, 0, ErrorMessageContext.SiteKind.MATCH, T_A, null, null);
		assertEquals("FP:-1:-1:0", formatted);

		// collectUnclosedCloserBits & hasUnclosedOpenerOnStack:
		// ctx == null, empty table (maxTok <= 0), plain RuleContext (non-ParserRuleContext), subrule with 20 children (16 < n <= 64)
		// and >64 children, empty subrule, and non-token/non-TerminalNode child!
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(null, dt));
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(new ParserRuleContext(), DelimiterRecoveryTable.builder().build()));

		RuleContext plainRoot = new RuleContext();
		ParserRuleContext outer = new ParserRuleContext();
		outer.parent = plainRoot;
		// Subrule 1: empty children
		ParserRuleContext emptySub = new ParserRuleContext(outer, -1);
		emptySub.children = Collections.<ParseTree>emptyList();
		outer.addChild(emptySub);
		// Subrule 2: 20 children (16 < n <= 64) with an unclosed LP using ArrayList
		ParserRuleContext midSub = new ParserRuleContext(outer, -1);
		List<ParseTree> midKids = new ArrayList<ParseTree>();
		midKids.add(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		for (int i = 0; i < 19; i++) {
			midKids.add(new TerminalNodeImpl(new CommonToken(T_A, "a")));
		}
		midSub.children = midKids;
		outer.addChild(midSub);
		// Subrule 3: 66 children (> 64 -> skipped in both scanSubruleFull & scanSubrulePairBalance!)
		ParserRuleContext hugeSub = new ParserRuleContext(outer, -1);
		List<ParseTree> hugeKids = new ArrayList<ParseTree>();
		hugeKids.add(new TerminalNodeImpl(new CommonToken(T_RP, ")")));
		for (int i = 0; i < 65; i++) {
			hugeKids.add(new TerminalNodeImpl(new CommonToken(T_A, "a")));
		}
		hugeSub.children = hugeKids;
		outer.addChild(hugeSub);

		long[] bits = ResilientErrorStrategy.collectUnclosedCloserBits(outer, dt);
		assertNotNull(bits);
		assertTrue(AtnRepairSearchTable.isBitSet(bits, T_RP));
		assertTrue(ResilientErrorStrategy.hasUnclosedOpenerOnStack(outer, T_LP, T_RP));

		// Also resolveDelimiterTable cache miss on vocab & maxTok (L204), formatWithCatalog state OOB/null (L567),
		// hasUnclosedOpenerOnStack with null/empty children (L768) & stray closer balance==0 (L809)!
		p.atn = null;
		assertNotNull(res.resolveDelimiterTable(p));
		assertNotNull(res.resolveDelimiterTable(p)); // cache hit!
		p.atn = atn;
		assertNotNull(res.resolveDelimiterTable(p)); // cachedMaxTok mismatch!
		p.vocab = new VocabularyImpl(new String[0], new String[0]);
		assertNotNull(res.resolveDelimiterTable(p)); // cachedVocab mismatch!
		p._ctx = null;
		assertNotNull(res.formatWithCatalog(p, -1, ErrorMessageContext.SiteKind.MATCH, T_A, null, null));
		assertNotNull(res.formatWithCatalog(p, 9999, ErrorMessageContext.SiteKind.MATCH, T_A, null, null));
		ParserRuleContext emptyCtx = new ParserRuleContext();
		assertFalse(ResilientErrorStrategy.hasUnclosedOpenerOnStack(emptyCtx, T_LP, T_RP));
		ParserRuleContext strayCloser = new ParserRuleContext();
		ParserRuleContext subStray = new ParserRuleContext();
		subStray.addChild(new TerminalNodeImpl(new CommonToken(T_RP, ")"))); // closer with balance==0 -> L809!
		strayCloser.addChild(subStray);
		assertFalse(ResilientErrorStrategy.hasUnclosedOpenerOnStack(strayCloser, T_LP, T_RP));
	}

	@Test
	public void testBoundedAndResilientRemainingBranchesAndDiagnostics() {
		// 1. BoundedRepairErrorStrategy: sync() guards (L300: input==null, canAttemptRepairAt==false, remainingBudget<=0),
		// currentStateAccepts state<0 & state>=size (L422), reportExtraneousRange input==null (L450),
		// createExactMissingSymbol at EOF with lookback==null & input==null (L517, L525, L531).
		ATN seqAtn = buildLinearAtn(T_BAD);
		BoundedRepairErrorStrategy br = new BoundedRepairErrorStrategy();
		br.setMaxEdits(1);
		MiniParser pNull = new MiniParser(streamOf(T_BAD, T_A, T_B, T_C, T_D), seqAtn);
		pNull._ctx = new ParserRuleContext();
		pNull.setErrorHandler(br);
		pNull.setState(0);
		pNull.returnNullInput = true;
		br.sync(pNull); // curIdx == -1 -> L300 false; RuleStartState sync is a clean no-op
		assertEquals(0, br.getTotalNodesExpandedThisParse());
		pNull.returnNullInput = false;
		// Call sync twice at same curIdx with maxEdits==1 -> second call hits !canAttemptRepairAt(curIdx) (L300)
		MiniParser pRep = new MiniParser(streamOf(T_BAD, T_BAD, T_BAD, T_BAD), seqAtn);
		pRep._ctx = new ParserRuleContext();
		pRep.setErrorHandler(br);
		pRep.setState(0);
		br.sync(pRep);
		br.endErrorCondition(pRep);
		br.sync(pRep); // repairsAtCurrentIndex == 1 == maxEdits -> !canAttemptRepairAt!

		// sync() when remainingBudget <= 0 (L300)
		BoundedRepairErrorStrategy brZero = new BoundedRepairErrorStrategy();
		brZero.setMaxEdits(4);
		brZero.setMaxTotalRepairNodesPerParse(256);
		brZero.setMaxExpandedNodes(256);
		for (int i = 0; i < 120 && brZero.getTotalNodesExpandedThisParse() < 256; i++) {
			MiniParser pBurn = new MiniParser(streamOf(T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD), seqAtn);
			pBurn._ctx = new ParserRuleContext();
			pBurn.getInputStream().seek(i % 4);
			pBurn.setErrorHandler(brZero);
			pBurn.setState(0);
			brZero.sync(pBurn);
			brZero.endErrorCondition(pBurn);
		}
		assertTrue(brZero.getTotalNodesExpandedThisParse() >= 256);
		MiniParser pZero = new MiniParser(streamOf(T_BAD, T_BAD, T_BAD, T_BAD), seqAtn);
		pZero._ctx = new ParserRuleContext();
		pZero.setErrorHandler(brZero);
		pZero.setState(0);
		brZero.sync(pZero); // remainingBudget <= 0!

		// currentStateAccepts with state < 0 and state >= atn.states.size() (L422) via latched 2-token insert plan
		BoundedRepairErrorStrategy brPend = new BoundedRepairErrorStrategy();
		brPend.setMaxEdits(3);
		MiniParser pPend = new MiniParser(streamOf(T_C, T_D), seqAtn); // missing T_A, T_B
		pPend._ctx = new ParserRuleContext();
		pPend.setErrorHandler(brPend);
		pPend.setState(0);
		assertEquals(T_A, brPend.recoverInline(pPend).getType()); // latches T_B
		pPend.setState(-1);
		try {
			brPend.recoverInline(pPend);
			fail("expected exception with state -1");
		}
		catch (RuntimeException expected) {
			assertEquals(-1, pPend.getState());
		}
		MiniParser pPend2 = new MiniParser(streamOf(T_C, T_D), seqAtn);
		pPend2._ctx = new ParserRuleContext();
		brPend.reset(pPend2);
		pPend2.setErrorHandler(brPend);
		pPend2.setState(0);
		assertEquals(T_A, brPend.recoverInline(pPend2).getType()); // latches T_B
		pPend2.setState(9999);
		try {
			brPend.recoverInline(pPend2);
			fail("expected exception with OOB state");
		}
		catch (RuntimeException expected) {
			assertEquals(9999, pPend2.getState());
		}

		// createExactMissingSymbol at EOF with lookback==null (L525)
		BoundedRepairErrorStrategy brEof = new BoundedRepairErrorStrategy();
		MiniParser pEmpty = new MiniParser(streamOf(), seqAtn);
		pEmpty._ctx = new ParserRuleContext();
		pEmpty.setErrorHandler(brEof);
		pEmpty.setState(3);
		assertEquals(T_D, brEof.recoverInline(pEmpty).getType());

		// reportExtraneousRange with deleteCount > 1 && input == null (L450) via toggling getInputStream()
		final int[] getCalls = { 0 };
		MiniParser pToggle = new MiniParser(streamOf(T_BAD, T_BAD, T_A, T_B, T_C, T_D), seqAtn) {
			@Override public TokenStream getInputStream() {
				getCalls[0]++;
				// Call 4 is inside reportExtraneousRange (1: recoverInline, 2: findRepair, 3: realizeInlinePlan, 4: reportExtraneousRange)
				return getCalls[0] == 5 ? null : super.getInputStream();
			}
		};
		pToggle._ctx = new ParserRuleContext();
		BoundedRepairErrorStrategy brTog = new BoundedRepairErrorStrategy();
		brTog.setMaxEdits(2);
		pToggle.setErrorHandler(brTog);
		pToggle.setState(0);
		assertEquals(T_A, brTog.recoverInline(pToggle).getType());

		// 2. ResilientErrorStrategy: first resolveDelimiterTable with vocab==null & maxTok==0 (L204 cachedDelimiterTable==null),
		// tryStarLoopEntryStay when nextTokens contains EPSILON (L436)
		ResilientErrorStrategy freshRes = new ResilientErrorStrategy();
		MiniParser pNullVocab = new MiniParser(streamOf(T_A), seqAtn);
		pNullVocab.atn = null;
		pNullVocab.vocab = null;
		assertNotNull(freshRes.resolveDelimiterTable(pNullVocab));

		ATN epsLoopAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState eStart = new RuleStartState(); eStart.ruleIndex = 0;
		StarLoopEntryState eEntry = new StarLoopEntryState(); eEntry.ruleIndex = 0;
		BasicBlockStartState eBlk = new BasicBlockStartState(); eBlk.ruleIndex = 0;
		BasicState eBody = new BasicState(); eBody.ruleIndex = 0;
		BlockEndState eBlkEnd = new BlockEndState(); eBlkEnd.ruleIndex = 0;
		StarLoopbackState eBack = new StarLoopbackState(); eBack.ruleIndex = 0;
		LoopEndState eEnd = new LoopEndState(); eEnd.ruleIndex = 0;
		RuleStopState eStop = new RuleStopState(); eStop.ruleIndex = 0;
		eStart.stopState = eStop; eEntry.loopBackState = eBack; eBlk.endState = eBlkEnd; eEnd.loopBackState = eBack;
		for (ATNState st : new ATNState[] { eStart, eEntry, eBlk, eBody, eBlkEnd, eBack, eEnd, eStop }) {
			st.stateNumber = epsLoopAtn.states.size();
			epsLoopAtn.addState(st);
		}
		eEntry.decision = 0; epsLoopAtn.decisionToState.add(eEntry);
		eStart.addTransition(new EpsilonTransition(eEntry));
		eEntry.addTransition(new EpsilonTransition(eBlk));
		eEntry.addTransition(new EpsilonTransition(eEnd));
		eBlk.addTransition(new EpsilonTransition(eBody));
		eBody.addTransition(new AtomTransition(eBlkEnd, T_A));
		eBlkEnd.addTransition(new EpsilonTransition(eBack));
		eBack.addTransition(new EpsilonTransition(eEntry));
		eEnd.addTransition(new EpsilonTransition(eStop));
		epsLoopAtn.ruleToStartState = new RuleStartState[] { eStart };
		epsLoopAtn.ruleToStopState = new RuleStopState[] { eStop };
		MiniParser pEpsLoop = new MiniParser(streamOf(T_BAD), epsLoopAtn);
		pEpsLoop._ctx = new ParserRuleContext();
		ResilientErrorStrategy resEps = new ResilientErrorStrategy();
		pEpsLoop.setErrorHandler(resEps);
		pEpsLoop.setState(eEntry.stateNumber);
		resEps.sync(pEpsLoop); // nextTokens(eEntry) contains EPSILON -> L436 true!
	}
}
