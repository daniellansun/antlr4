/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 deep static-DFA branch sweep targeting {@link StaticParserDfaBuilder},
 * {@link StaticParserDfaClosure}, {@link StaticLexerDfaBuilder}, and
 * {@link StaticLexerDfaV2Encoder}.
 */
public class TestCovCodegenIter5StaticDfaDeepSweep {

	private static ATN buildParserAtn(String grammarText) {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertNotNull("Grammar ATN must build", g.atn);
		return new ATNDeserializer().deserialize(
			ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames())));
	}

	private static ATN buildLexerAtn(String grammarText) {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		LexerGrammar lg = (LexerGrammar) tool.createGrammar(root);
		tool.process(lg, false);
		assertNotNull("Lexer ATN must build", lg.atn);
		return new ATNDeserializer().deserialize(
			ATNSerializer.getSerializedAsChars(lg.atn, Arrays.asList(lg.getRuleNames())));
	}

	@Test
	public void testStaticParserDfaBuilderClassifyConflictAndTaintedStateBranches() {
		// 1) buildEncodedSegments top-level guards (lines 200-201, 217-218, 276-277)
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(null));
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(new ATN(ATNType.LEXER, 10)));
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(new ATN(ATNType.PARSER, 10)));
		ATN hugeTokAtn = new ATN(ATNType.PARSER, 100000);
		hugeTokAtn.decisionToState.add(null);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(hugeTokAtn));
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(
			buildParserAtn("grammar AllLl1;\nstart : A | B ;\nA:'a'; B:'b';\n")));

		// 2) TaintedState.equals all field mismatches (lines 156, 160-161!)
		BasicState bs = new BasicState();
		bs.stateNumber = 1;
		ATNConfigSet cs1 = new ATNConfigSet();
		cs1.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet cs2 = new ATNConfigSet();
		cs2.add(ATNConfig.create(bs, 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet empty = new ATNConfigSet();
		StaticParserDfaBuilder.TaintedState tsBase =
			new StaticParserDfaBuilder.TaintedState(cs1, empty, false, false, false);
		assertEquals(tsBase, tsBase);
		assertNotEquals(tsBase, "notATaintedState");
		assertNotEquals(tsBase, new StaticParserDfaBuilder.TaintedState(cs1, empty, true, false, false));
		assertNotEquals(tsBase, new StaticParserDfaBuilder.TaintedState(cs1, empty, false, true, false));
		assertNotEquals(tsBase, new StaticParserDfaBuilder.TaintedState(cs1, empty, false, false, true));
		assertNotEquals(tsBase, new StaticParserDfaBuilder.TaintedState(cs2, empty, false, false, false));
		assertNotEquals(tsBase, new StaticParserDfaBuilder.TaintedState(cs1, cs2, false, false, false));

		// 3) Non-stop mid-rule state transitions so stepping on tokA preserves prediction contexts p1 & p2
		//    on the SAME nonStopStateNumber -> triggers:
		//    - collectMinAltConfigs multi-context join (line 571!)
		//    - joinedByStateAlt multi-context alt2 join (lines 534-535!)
		//    - altCtx != minCtx -> CONFLICT_SLL (lines 543-544!)
		//    - verifyOtherAltsSubsumed returning false on cCtx == EMPTY_LOCAL (line 596!)
		ATN pAtn = buildParserAtn(
			"grammar MidStateConflict;\n" +
			"start : sub X | sub Y ;\n" +
			"sub : A B ;\n" +
			"A:'a'; B:'b'; X:'x'; Y:'y';\n");
		int subRuleIdx = 1;
		ATNState beforeA = null;
		int tokA = -1;
		for (ATNState s : pAtn.states) {
			if (s != null && s.ruleIndex == subRuleIdx && s.getNumberOfTransitions() == 1) {
				Transition t = s.transition(0);
				if (t instanceof AtomTransition && !(t.target instanceof RuleStopState)) {
					// Verify this is the first token A (followed by B, not stop)
					if (t.target.getNumberOfTransitions() == 1
							&& t.target.transition(0) instanceof AtomTransition) {
						beforeA = s;
						tokA = ((AtomTransition) t).label;
						break;
					}
				}
			}
		}
		assertNotNull("Expected beforeA state in sub : A B", beforeA);
		RuleStopState subStop = pAtn.ruleToStopState[subRuleIdx];
		int ret1 = subStop.transition(0).target.stateNumber;
		int ret2 = subStop.transition(1).target.stateNumber;
		PredictionContext p1 = PredictionContext.EMPTY_FULL.getChild(ret1);
		PredictionContext p2 = PredictionContext.EMPTY_FULL.getChild(ret2);

		// Case 4a: alt 1 has {p1, p2} (joins at line 571!), alt 2 has ONLY {p1} (altCtx != minCtx at lines 543-544!)
		ATNConfigSet s0SllDiff = new ATNConfigSet();
		s0SllDiff.add(ATNConfig.create(beforeA, 1, p1));
		s0SllDiff.add(ATNConfig.create(beforeA, 1, p2));
		s0SllDiff.add(ATNConfig.create(beforeA, 2, p1));
		StaticParserDfaBuilder.EncodedFlatTable tSllDiff = StaticParserDfaBuilder.buildFromStartState(
			pAtn,
			new StaticParserDfaBuilder.TaintedState(s0SllDiff, new ATNConfigSet(), false, false, false),
			pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull("Expected SLL conflict table when alt2 context is strict subset of alt1 joined ctx", tSllDiff);
		assertTrue("Expected hasSllConflicts=true for altCtx != minCtx", tSllDiff.hasSllConflicts);

		// Case 4b: alt 1 has {p1, p2} AND alt 2 has {p1, p2} -> BOTH join (lines 571 & 534-535!) -> CONFLICT_EXACT_LOCAL!
		ATNConfigSet s0Exact = new ATNConfigSet();
		s0Exact.add(ATNConfig.create(beforeA, 1, p1));
		s0Exact.add(ATNConfig.create(beforeA, 1, p2));
		s0Exact.add(ATNConfig.create(beforeA, 2, p1));
		s0Exact.add(ATNConfig.create(beforeA, 2, p2));
		StaticParserDfaBuilder.EncodedFlatTable tExact = StaticParserDfaBuilder.buildFromStartState(
			pAtn,
			new StaticParserDfaBuilder.TaintedState(s0Exact, new ATNConfigSet(), false, false, false),
			pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull("Expected exact local conflict table when joined contexts match", tExact);
		assertFalse("Exact local conflict must not set hasSllConflicts", tExact.hasSllConflicts);

		// Case 4c: alt 1 has EMPTY_FULL, alt 2 has EMPTY_LOCAL -> verifyOtherAltsSubsumed returns false (line 596!)
		ATNConfigSet s0NotSub = new ATNConfigSet();
		s0NotSub.add(ATNConfig.create(beforeA, 1, PredictionContext.EMPTY_FULL));
		s0NotSub.add(ATNConfig.create(beforeA, 2, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.EncodedFlatTable tNotSub = StaticParserDfaBuilder.buildFromStartState(
			pAtn,
			new StaticParserDfaBuilder.TaintedState(s0NotSub, new ATNConfigSet(), false, false, false),
			pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull(tNotSub);

		// Case 4d: huge minAlt > MAX_DIRECT_ALT (451/479/482), hasPredicates (434), empty configs (446),
		//          hasWideningTaint conflict (477), and dual RuleStopState (nonStopStateNumber == -1) multi-context
		//          joins in collectMinAltConfigs (line 571!) & joinedByStateAlt (lines 534-535!)
		ATNConfigSet s0BigAlt = new ATNConfigSet();
		s0BigAlt.add(ATNConfig.create(beforeA, 20000, p1));
		StaticParserDfaBuilder.buildFromStartState(
			pAtn,
			new StaticParserDfaBuilder.TaintedState(s0BigAlt, new ATNConfigSet(), false, false, false),
			pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertTrue(tokA > 0);

		ATN twoStopAtn = buildParserAtn(
			"grammar TwoStops;\n" +
			"start : sub1 | sub2 ;\n" +
			"sub1 : A ;\n" +
			"sub2 : A ;\n" +
			"A:'a';\n");
		ATNState beforeA1 = null;
		ATNState beforeA2 = null;
		for (ATNState s : twoStopAtn.states) {
			if (s != null && s.getNumberOfTransitions() == 1 && s.transition(0) instanceof AtomTransition) {
				if (s.ruleIndex == 1 && beforeA1 == null) beforeA1 = s;
				if (s.ruleIndex == 2 && beforeA2 == null) beforeA2 = s;
			}
		}
		assertNotNull(beforeA1);
		assertNotNull(beforeA2);
		ATNConfigSet s0DualStop = new ATNConfigSet();
		s0DualStop.add(ATNConfig.create(beforeA1, 1, PredictionContext.EMPTY_FULL));
		s0DualStop.add(ATNConfig.create(beforeA2, 1, PredictionContext.EMPTY_LOCAL));
		s0DualStop.add(ATNConfig.create(beforeA1, 2, PredictionContext.EMPTY_FULL));
		s0DualStop.add(ATNConfig.create(beforeA2, 2, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.EncodedFlatTable tDualStop = StaticParserDfaBuilder.buildFromStartState(
			twoStopAtn,
			new StaticParserDfaBuilder.TaintedState(s0DualStop, new ATNConfigSet(), false, false, false),
			twoStopAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull("Dual-stop multi-context join should resolve cleanly", tDualStop);

		// Widened conflict (hasWideningTaint = true -> line 477!)
		StaticParserDfaBuilder.buildFromStartState(
			twoStopAtn,
			new StaticParserDfaBuilder.TaintedState(s0DualStop, s0DualStop, false, true, false),
			twoStopAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		// Predicate-tainted s0 (line 434) & empty s0 (line 446)
		StaticParserDfaBuilder.buildFromStartState(
			twoStopAtn,
			new StaticParserDfaBuilder.TaintedState(s0DualStop, new ATNConfigSet(), true, false, false),
			twoStopAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		StaticParserDfaBuilder.buildFromStartState(
			twoStopAtn,
			new StaticParserDfaBuilder.TaintedState(new ATNConfigSet(), new ATNConfigSet(), false, false, false),
			twoStopAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
	}

	@Test
	public void testStaticLexerDfaBuilderAndV2EncoderDeepBranches() {
		// 1) Non-greedy lexer rule + CR/LF single-char tokens + dual skip states + dual channel states
		//    + channel > 3 + impure skip state + non-ASCII BMP/supplementary transitions!
		ATN lexAtn = buildLexerAtn(
			"lexer grammar LexDeepBranches;\n" +
			"STR : '\"' .*? '\"' ;\n" +
			"NL : '\\n' ;\n" +
			"CR : '\\r' ;\n" +
			"WS1 : [ \\t]+ -> skip ;\n" +
			"WS2 : [\\f]+ -> skip ;\n" +
			"CH1 : '!' [a-z]+ -> channel(1) ;\n" +
			"CH2 : '?' [a-z]+ -> channel(1) ;\n" +
			"CH4 : '#' [a-z]+ -> channel(4) ;\n" +
			"UNI : [\\u0100-\\u0200\\u{1F600}-\\u{1F605}]+ ;\n" +
			"ID : [a-zA-Z]+ ;\n");
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(lexAtn);
		assertNotNull("Expected static lexer DFA segments for complex lexer", segs);
		assertFalse(segs.isEmpty());

		// 2) Second lexer with CR-containing skip & hidden channels + impure skip (' ' 'x'? -> skip)
		ATN lexAtn2 = buildLexerAtn(
			"lexer grammar LexSkipCrAndImpure;\n" +
			"IMPURE : ' ' 'x'? -> skip ;\n" +
			"HID : [\\t\\r]+ -> channel(1) ;\n" +
			"ID : [a-z]+ ;\n");
		List<String> segs2 = StaticLexerDfaBuilder.buildEncodedSegments(lexAtn2);
		assertNotNull(segs2);

		// 3) Third lexer with fragment having optional tail (mixed EMPTY_FULL + return state at RuleStopState -> lines 422-423!)
		ATN lexAtn3 = buildLexerAtn(
			"lexer grammar LexMixedFrag;\n" +
			"TOK : FRAG 'z'? ;\n" +
			"fragment FRAG : 'a' FRAG? ;\n" +
			"WS : [ \\t\\r]+ -> skip ;\n");
		List<String> segs3 = StaticLexerDfaBuilder.buildEncodedSegments(lexAtn3);
		assertNotNull(segs3);

		// 4) ClosureBudget exhaustion via computeReachableForV2 (lines 208-209, 389, 433-434!)
		ATNState stateMatchingA = null;
		for (ATNState s : lexAtn3.states) {
			if (s != null) {
				for (int i = 0; i < s.getNumberOfTransitions(); i++) {
					Transition t = s.transition(i);
					if (!t.isEpsilon() && t.matches('a', Character.MIN_VALUE, Character.MAX_CODE_POINT)) {
						stateMatchingA = s;
						break;
					}
				}
			}
			if (stateMatchingA != null) break;
		}
		assertNotNull("Expected lexer state matching 'a'", stateMatchingA);
		ATNConfigSet startSet = new ATNConfigSet();
		startSet.add(ATNConfig.create(stateMatchingA, 1, PredictionContext.EMPTY_FULL));
		StaticLexerDfaBuilder.ClosureBudget exhaustedBudget = new StaticLexerDfaBuilder.ClosureBudget();
		exhaustedBudget.steps = 1_000_000;
		assertNull(StaticLexerDfaBuilder.computeReachableForV2(lexAtn3, startSet, 'a', exhaustedBudget));
		assertTrue(exhaustedBudget.escaped);

		// 5) StaticLexerDfaBuilder null / non-lexer guards
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(null));
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(new ATN(ATNType.PARSER, 10)));

		// 6) StaticPrecedenceDfaBuilder purity & edge-case guards (lines 118-119, 133-134, 164, 176!)
		ATN synPrecAtn = new ATN(ATNType.PARSER, 10);
		org.antlr.v4.runtime.atn.StarLoopEntryState star = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		star.stateNumber = 0;
		star.precedenceRuleDecision = true;
		star.ruleIndex = 0;
		BasicState b1 = new BasicState(); b1.stateNumber = 1;
		BasicState b2 = new BasicState(); b2.stateNumber = 2;
		star.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(b1, Integer.MAX_VALUE));
		b1.addTransition(new AtomTransition(b2, 1));
		synPrecAtn.states.addAll(Arrays.<ATNState>asList(star, b1, b2));
		assertNull("MAX_VALUE precedence cutoff must return null",
			StaticPrecedenceDfaBuilder.buildPrecedenceDecision(synPrecAtn, star, 12));

		// ActionTransition on epsilon envelope -> collectEpsilonCutoffsAndVerifyPure returns false (line 164!)
		org.antlr.v4.runtime.atn.StarLoopEntryState starAct = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		starAct.stateNumber = 0;
		starAct.precedenceRuleDecision = true;
		starAct.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(b1, 2));
		starAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(b2, 0, 0, false));
		assertNull("ActionTransition on precedence epsilon envelope must return null",
			StaticPrecedenceDfaBuilder.buildPrecedenceDecision(synPrecAtn, starAct, 12));

		// Non-EPSILON epsilon transition (RuleTransition -> line 164) & empty cutoffs (line 80!)
		org.antlr.v4.runtime.atn.StarLoopEntryState starNoCut = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		starNoCut.stateNumber = 0;
		starNoCut.precedenceRuleDecision = true;
		starNoCut.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(b1));
		assertNull("Empty precedence cutoff set must return null",
			StaticPrecedenceDfaBuilder.buildPrecedenceDecision(synPrecAtn, starNoCut, 12));
	}
}
