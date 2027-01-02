/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionType;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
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

	private static BasicState basic(int stateNumber, int ruleIndex) {
		BasicState s = new BasicState();
		s.stateNumber = stateNumber;
		s.ruleIndex = ruleIndex;
		return s;
	}

	private static RuleStopState stop(int stateNumber, int ruleIndex) {
		RuleStopState s = new RuleStopState();
		s.stateNumber = stateNumber;
		s.ruleIndex = ruleIndex;
		return s;
	}

	private static RuleStartState start(int stateNumber, int ruleIndex) {
		RuleStartState s = new RuleStartState();
		s.stateNumber = stateNumber;
		s.ruleIndex = ruleIndex;
		return s;
	}

	private static StarLoopEntryState precStar(int stateNumber, int ruleIndex) {
		StarLoopEntryState s = new StarLoopEntryState();
		s.stateNumber = stateNumber;
		s.precedenceRuleDecision = true;
		s.ruleIndex = ruleIndex;
		return s;
	}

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

	@Test
	public void testStaticLexerBuilderSyntheticEdgeClosureOverflowAndV2Stops() {
		// 1) Empty modeToStartState, maxTokenType overflow, empty modeStart, start-state predicate escape
		ATN emptyModes = new ATN(ATNType.LEXER, 10);
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(emptyModes));
		ATN hugeLexTok = new ATN(ATNType.LEXER, 70000);
		hugeLexTok.modeToStartState.add(new TokensStartState());
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(hugeLexTok));

		ATN emptyStart = new ATN(ATNType.LEXER, 10);
		TokensStartState msEmpty = new TokensStartState();
		msEmpty.stateNumber = 0;
		emptyStart.states.add(msEmpty);
		emptyStart.modeToStartState.add(msEmpty);
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(emptyStart));

		ATN predStart = new ATN(ATNType.LEXER, 10);
		TokensStartState msPred = new TokensStartState(); msPred.stateNumber = 0;
		BasicState ps1 = new BasicState(); ps1.stateNumber = 1;
		RuleStopState pStop = stop(2, 0);
		msPred.addTransition(new EpsilonTransition(ps1));
		ps1.addTransition(new PredicateTransition(pStop, 0, 0, false));
		predStart.states.addAll(Arrays.<ATNState>asList(msPred, ps1, pStop));
		predStart.modeToStartState.add(msPred);
		predStart.ruleToTokenType = new int[] { 1 };
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(predStart));

		// 2) Synthetic lexer ATN with mixed epsilon+atom state, epsilon cycle (!visited.add),
		//    bad/null lexerActions, custom SKIP action, out-of-range channel, duplicate actionSig,
		//    and type > MAX_START_PLAIN_TYPE with exec == null
		ATN synLex = new ATN(ATNType.LEXER, 1030);
		TokensStartState ms = new TokensStartState(); ms.stateNumber = 0;
		BasicState sMixed = new BasicState(); sMixed.stateNumber = 1;
		BasicState sCyc = new BasicState(); sCyc.stateNumber = 2;
		RuleStopState stopPlain = stop(3, 0);
		BasicState sBadAct1 = new BasicState(); sBadAct1.stateNumber = 4;
		BasicState sBadAct2 = new BasicState(); sBadAct2.stateNumber = 5;
		BasicState sNullAct = new BasicState(); sNullAct.stateNumber = 6;
		BasicState sCustomSkip = new BasicState(); sCustomSkip.stateNumber = 7;
		BasicState sBadChan = new BasicState(); sBadChan.stateNumber = 8;
		BasicState sDup1 = new BasicState(); sDup1.stateNumber = 9;
		BasicState sDup2 = new BasicState(); sDup2.stateNumber = 10;
		BasicState sBigTok = new BasicState(); sBigTok.stateNumber = 11;
		RuleStopState stopBig = stop(12, 1);
		RuleStopState stopSlow = stop(13, 2);
		BasicState sFollow = new BasicState(); sFollow.stateNumber = 14;
		BasicState sPre = new BasicState(); sPre.stateNumber = 15;
		synLex.states.addAll(Arrays.<ATNState>asList(
			ms, sMixed, sCyc, stopPlain, sBadAct1, sBadAct2, sNullAct, sCustomSkip,
			sBadChan, sDup1, sDup2, sBigTok, stopBig, stopSlow, sFollow, sPre));
		synLex.modeToStartState.add(ms);
		synLex.ruleToTokenType = new int[] { 1, 1025, 2 };
		synLex.lexerActions = new LexerAction[] {
			null,
			new LexerAction() {
				@Override public LexerActionType getActionType() { return LexerActionType.SKIP; }
				@Override public boolean isPositionDependent() { return false; }
				@Override public void execute(Lexer lexer) { }
			},
			new LexerChannelAction(300),
			LexerMoreAction.INSTANCE
		};
		// Alt 1: mixed epsilon+atom + epsilon cycle -> exercises isEpsilon() in all 5 helpers & !visited.add
		ms.addTransition(new EpsilonTransition(sMixed));
		ms.addTransition(new EpsilonTransition(sPre));
		sMixed.addTransition(new EpsilonTransition(sCyc));
		sCyc.addTransition(new EpsilonTransition(sMixed));
		addTransitionQuiet(sMixed, new AtomTransition(stopPlain, 'a'));
		// Alt 2 (via sPre): invalid action indices, null lexerAction, custom SKIP, out-of-range channel,
		// duplicate slow actionSig, and type > 1022
		sPre.addTransition(new AtomTransition(sBadAct1, 'b'));
		sBadAct1.addTransition(new ActionTransition(stopSlow, 2, -1, false));
		sPre.addTransition(new AtomTransition(sBadAct2, 'c'));
		sBadAct2.addTransition(new ActionTransition(stopSlow, 2, 99, false));
		sPre.addTransition(new AtomTransition(sNullAct, 'd'));
		sNullAct.addTransition(new ActionTransition(stopSlow, 2, 0, false));
		sPre.addTransition(new AtomTransition(sCustomSkip, 'e'));
		sCustomSkip.addTransition(new ActionTransition(stopSlow, 2, 1, false));
		sPre.addTransition(new AtomTransition(sBadChan, 'f'));
		sBadChan.addTransition(new ActionTransition(stopSlow, 2, 2, false));
		sPre.addTransition(new AtomTransition(sDup1, 'g'));
		sDup1.addTransition(new ActionTransition(stopSlow, 2, 3, false));
		sPre.addTransition(new AtomTransition(sDup2, 'h'));
		sDup2.addTransition(new ActionTransition(stopSlow, 2, 3, false));
		sPre.addTransition(new AtomTransition(sBigTok, 'i'));
		sBigTok.addTransition(new AtomTransition(stopBig, 'j'));
		sFollow.addTransition(new AtomTransition(stopPlain, 'z'));
		assertNotNull("Synthetic lexer ATN should still produce valid static segments",
			StaticLexerDfaBuilder.buildEncodedSegments(synLex));

		// Also test atn.lexerActions == null
		synLex.lexerActions = null;
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(synLex));

		// 3) computeReachableForV2 with ArrayPredictionContext mixing EMPTY_FULL / EMPTY_LOCAL + returnState
		//    (PredictionContext.EMPTY_LOCAL.getChild(...) joined with EMPTY_LOCAL yields EMPTY_LOCAL_STATE_KEY -> L 440!)
		PredictionContext retFull = PredictionContext.EMPTY_FULL.getChild(sFollow.stateNumber);
		PredictionContext retLocal = PredictionContext.EMPTY_LOCAL.getChild(sFollow.stateNumber);
		PredictionContext mixFull = PredictionContext.join(PredictionContext.EMPTY_FULL, retFull);
		PredictionContext mixLocal = PredictionContext.join(PredictionContext.EMPTY_LOCAL, retLocal);
		ATNConfigSet srcMix = new ATNConfigSet();
		srcMix.add(ATNConfig.create(sMixed, 1, mixFull));
		srcMix.add(ATNConfig.create(sMixed, 2, mixLocal));
		StaticLexerDfaBuilder.ClosureBudget bMix = new StaticLexerDfaBuilder.ClosureBudget();
		ATNConfigSet reachedMix = StaticLexerDfaBuilder.computeReachableForV2(synLex, srcMix, 'a', bMix);
		assertNotNull(reachedMix);
		assertFalse(bMix.escaped);

		// 3b) 127 distinct single-char terminal rules -> numNonTerm=1 <= 126 && total=128 > 126 (L 342 useDirect!)
		//     Plus non-ASCII SetTransition with iv.a > MAX_CODE_POINT (V2Encoder L 466-467!)
		ATN manyTermLex = new ATN(ATNType.LEXER, 130);
		TokensStartState mtStart = new TokensStartState(); mtStart.stateNumber = 0;
		manyTermLex.states.add(mtStart);
		manyTermLex.modeToStartState.add(mtStart);
		manyTermLex.ruleToTokenType = new int[127];
		for (int i = 0; i < 127; i++) {
			BasicState pre = basic(1 + i * 2, i);
			RuleStopState stp = stop(2 + i * 2, i);
			manyTermLex.states.add(pre);
			manyTermLex.states.add(stp);
			manyTermLex.ruleToTokenType[i] = i + 1;
			mtStart.addTransition(new EpsilonTransition(pre));
			pre.addTransition(new AtomTransition(stp, i));
		}
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(manyTermLex));

		ATN hiRangeLex = new ATN(ATNType.LEXER, 10);
		TokensStartState hrStart = new TokensStartState(); hrStart.stateNumber = 0;
		BasicState hrPre = basic(1, 0);
		RuleStopState hrStop = stop(2, 0);
		hrStart.addTransition(new EpsilonTransition(hrPre));
		IntervalSet hiSet = new IntervalSet();
		hiSet.add('a', 'z');
		hiSet.add(0x0100, 0x0110);
		hiSet.add(Character.MAX_CODE_POINT + 10, Character.MAX_CODE_POINT + 20);
		hrPre.addTransition(new SetTransition(hrStop, hiSet));
		hiRangeLex.states.addAll(Arrays.<ATNState>asList(hrStart, hrPre, hrStop));
		hiRangeLex.modeToStartState.add(hrStart);
		hiRangeLex.ruleToTokenType = new int[] { 1 };
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(hiRangeLex));

		// 4) State-count overflow (> MAX_MODE_STATES = 4096) & indirect encoding (> MAX_DIRECT_STATES = 126)
		ATN chainLex = new ATN(ATNType.LEXER, 10);
		TokensStartState chainStart = new TokensStartState(); chainStart.stateNumber = 0;
		chainLex.states.add(chainStart);
		chainLex.modeToStartState.add(chainStart);
		chainLex.ruleToTokenType = new int[] { 1 };
		ATNState prev = chainStart;
		for (int i = 1; i <= 4102; i++) {
			BasicState cur = new BasicState();
			cur.stateNumber = i;
			chainLex.states.add(cur);
			prev.addTransition(i == 1 ? new EpsilonTransition(cur) : new AtomTransition(cur, 'a'));
			prev = cur;
		}
		RuleStopState chainStop = new RuleStopState();
		chainStop.stateNumber = 4103;
		chainStop.ruleIndex = 0;
		chainLex.states.add(chainStop);
		prev.addTransition(new AtomTransition(chainStop, 'b'));
		assertNotNull("4102-state lexer chain must truncate via EDGE_MISS and encode indirectly",
			StaticLexerDfaBuilder.buildEncodedSegments(chainLex));

		// 5) Fast skip/hidden CR-transition & impure hidden self-loop + V2 mixed ASCII/non-ASCII & exclusion stops
		ATN fastSkipHiddenAtn = buildLexerAtn(
			"lexer grammar FastSkipHiddenAndV2;\n" +
			"CR_SKIP : '\\r' [ \\t]* -> skip ;\n" +
			"SP_SKIP : [ \\t]+ -> skip ;\n" +
			"CH0 : ';' [;]+ -> channel(0) ;\n" +
			"IMPURE_H : '!' '?'+ -> channel(1) ;\n" +
			"PURE_H : '?'+ -> channel(1) ;\n" +
			"MIX_UNI : [a-z\\u0100-\\u0200]+ ;\n" +
			"PRINT_CTRL : [\\u0020-\\u007F]+ ;\n" +
			"HI_STOPS : ~[\\u0000-\\u001F\"\\\\`z]+ ;\n" +
			"HI_ONLY : ~[\\u0040-\\u0042]+ ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(fastSkipHiddenAtn));

		ATN crHidAtn = buildLexerAtn(
			"lexer grammar CrHiddenOnly;\n" +
			"CR_H : '\\r' [ \\t]* -> channel(1) ;\n" +
			"SP_H : [ \\t]+ -> channel(1) ;\n" +
			"ID : [a-z]+ ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(crHidAtn));
	}

	@Test
	public void testStaticParserBuilderBlobCapDualStopJoinAndClosureEdgeBranches() {
		// 1) Non-greedy / 1-alt / null DecisionState skips + MAX_BLOB_BYTES cap (lines 218, 260, 270, 277)
		ATN nonGreedyAtn = buildParserAtn(
			"grammar NonGreedySkip;\n" +
			"start : (A | B)*? C | (A | B) D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n");
		nonGreedyAtn.decisionToState.add(null);
		ATNState oneAltTarget = nonGreedyAtn.states.get(0);
		org.antlr.v4.runtime.atn.BasicBlockStartState oneAlt = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		oneAlt.addTransition(new EpsilonTransition(oneAltTarget));
		nonGreedyAtn.decisionToState.add(oneAlt);
		assertNotNull(StaticParserDfaBuilder.buildEncodedSegments(nonGreedyAtn));

		// Build a parser ATN with a rich non-prec decision and a prec decision, then replicate to exceed 128 KiB
		StringBuilder bigG = new StringBuilder("grammar BlobCap;\nstart : e EOF | d EOF ;\n");
		bigG.append("e : e '+' e | e '*' e | ID ;\nd : ");
		for (int i = 0; i < 16; i++) {
			if (i > 0) bigG.append(" | ");
			bigG.append("T").append(i % 8).append(" T").append((i + 1) % 8).append(" T").append(i);
		}
		bigG.append(" ;\n");
		for (int i = 0; i < 16; i++) {
			bigG.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		bigG.append("ID : [a-z]+ ;\n");
		ATN capAtn = buildParserAtn(bigG.toString());
		org.antlr.v4.runtime.atn.DecisionState nonPrecDs = null;
		org.antlr.v4.runtime.atn.DecisionState precDs = null;
		for (org.antlr.v4.runtime.atn.DecisionState ds : capAtn.decisionToState) {
			if (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision) {
				precDs = ds;
			}
			else if (ds != null && ds.getNumberOfTransitions() >= 8) {
				nonPrecDs = ds;
			}
		}
		assertNotNull(nonPrecDs);
		assertNotNull(precDs);
		capAtn.decisionToState.clear();
		for (int i = 0; i < 200; i++) {
			capAtn.decisionToState.add(nonPrecDs);
		}
		capAtn.decisionToState.add(precDs);
		List<String> cappedSegs = StaticParserDfaBuilder.buildEncodedSegments(capAtn);
		assertNotNull("Capped parser blob should keep prefix entries that fit under 128 KiB", cappedSegs);

		// 2) Dual stop-state (no FOLLOW transitions -> dipsIntoOuterContext == false!) exact local conflict
		//    with distinct contexts on alt 2 (hits joinedByStateAlt L 534-535!) + alt == 0 & alt > MAX_SLL_CONFLICT_ALT
		ATN synP = new ATN(ATNType.PARSER, 5);
		BasicState beforeA1 = basic(0, 0);
		BasicState beforeA2 = basic(1, 1);
		RuleStopState stop1 = stop(2, 0);
		RuleStopState stop2 = stop(3, 1);
		BasicState follow = basic(4, 0);
		beforeA1.addTransition(new AtomTransition(stop1, 1));
		addTransitionQuiet(beforeA1, new EpsilonTransition(follow)); // mixed epsilon+atom -> hits L 203 in stepConfigSet!
		beforeA2.addTransition(new AtomTransition(stop2, 1));
		follow.addTransition(new AtomTransition(stop1, 2));
		synP.states.addAll(Arrays.<ATNState>asList(beforeA1, beforeA2, stop1, stop2, follow));

		ATNConfigSet s0JoinDiff = new ATNConfigSet();
		s0JoinDiff.add(ATNConfig.create(beforeA1, 1, PredictionContext.EMPTY_FULL));
		s0JoinDiff.add(ATNConfig.create(beforeA2, 1, PredictionContext.EMPTY_LOCAL));
		s0JoinDiff.add(ATNConfig.create(beforeA1, 2, PredictionContext.EMPTY_FULL));
		s0JoinDiff.add(ATNConfig.create(beforeA2, 2, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.EncodedFlatTable tJoinDiff = StaticParserDfaBuilder.buildFromStartState(
			synP,
			new StaticParserDfaBuilder.TaintedState(s0JoinDiff, new ATNConfigSet(), false, false, false),
			synP.maxTokenType + 2, 32, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull(tJoinDiff);
		assertFalse("Equal joined contexts across two stop states must be CONFLICT_EXACT_LOCAL", tJoinDiff.hasSllConflicts);

		// Same contexts on alt 2 (prev == cCtx false branch of L 534!)
		ATNConfigSet s0JoinSame = new ATNConfigSet();
		s0JoinSame.add(ATNConfig.create(beforeA1, 1, PredictionContext.EMPTY_LOCAL));
		s0JoinSame.add(ATNConfig.create(beforeA2, 1, PredictionContext.EMPTY_LOCAL));
		s0JoinSame.add(ATNConfig.create(beforeA1, 2, PredictionContext.EMPTY_LOCAL));
		s0JoinSame.add(ATNConfig.create(beforeA2, 2, PredictionContext.EMPTY_LOCAL));
		assertNotNull(StaticParserDfaBuilder.buildFromStartState(
			synP,
			new StaticParserDfaBuilder.TaintedState(s0JoinSame, new ATNConfigSet(), false, false, false),
			synP.maxTokenType + 2, 32, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));

		// minAlt == 0 conflict (L 476-477!) and minAlt > MAX_SLL_CONFLICT_ALT (L 479/482!)
		ATNConfigSet s0AltZero = new ATNConfigSet();
		s0AltZero.add(ATNConfig.create(beforeA1, 0, PredictionContext.EMPTY_LOCAL));
		s0AltZero.add(ATNConfig.create(beforeA1, 1, PredictionContext.EMPTY_LOCAL));
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			synP,
			new StaticParserDfaBuilder.TaintedState(s0AltZero, new ATNConfigSet(), false, false, false),
			synP.maxTokenType + 2, 32, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));

		ATNConfigSet s0HugeAlt = new ATNConfigSet();
		s0HugeAlt.add(ATNConfig.create(beforeA1, 20000, PredictionContext.EMPTY_LOCAL));
		s0HugeAlt.add(ATNConfig.create(beforeA1, 20001, PredictionContext.EMPTY_LOCAL));
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			synP,
			new StaticParserDfaBuilder.TaintedState(s0HugeAlt, new ATNConfigSet(), false, false, false),
			synP.maxTokenType + 2, 32, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));

		// 3) StaticParserDfaClosure: widened precedence start state (L 116-118!), PrecedencePredicate on alt 2 (L 374!),
		//    mixed EMPTY_LOCAL/EMPTY_FULL ArrayPredictionContext (L 269!), and collectActiveTokens NotSet(null)/tok 0 (L 435/449!)
		ATN deepPrecAtn = new ATN(ATNType.PARSER, 5);
		StarLoopEntryState pStart = precStar(0, 0);
		deepPrecAtn.states.add(pStart);
		RuleStartState[] chainStarts = new RuleStartState[8];
		BasicState[] chainFollows = new BasicState[8];
		for (int i = 0; i < 8; i++) {
			chainStarts[i] = start(1 + i * 2, i + 1);
			chainFollows[i] = basic(2 + i * 2, i);
			deepPrecAtn.states.add(chainStarts[i]);
			deepPrecAtn.states.add(chainFollows[i]);
		}
		BasicState deepLeaf = basic(17, 8);
		deepPrecAtn.states.add(deepLeaf);
		pStart.addTransition(new EpsilonTransition(chainStarts[0]));
		for (int i = 0; i < 7; i++) {
			chainStarts[i].addTransition(new RuleTransition(chainStarts[i + 1], i + 2, 0, chainFollows[i + 1]));
		}
		chainStarts[7].addTransition(new AtomTransition(deepLeaf, 1));
		assertNull("Widened precedence start state must return null (L 116-118)",
			StaticParserDfaClosure.computeStartState(
				deepPrecAtn, pStart, true, 1, 0, new StaticParserDfaBuilder.WorkBudget()));

		// PrecedencePredicateTransition on alt 2 without widening -> hits L 374 else branch -> flags[0] = true -> null
		StarLoopEntryState pAlt2 = precStar(18, 0);
		BasicState sAlt1 = new BasicState(); sAlt1.stateNumber = 20;
		BasicState sAlt2 = new BasicState(); sAlt2.stateNumber = 21;
		sAlt1.addTransition(new AtomTransition(deepLeaf, 1));
		sAlt2.addTransition(new PrecedencePredicateTransition(deepLeaf, 1));
		pAlt2.addTransition(new EpsilonTransition(sAlt1));
		pAlt2.addTransition(new EpsilonTransition(sAlt2));
		deepPrecAtn.states.add(pAlt2);
		deepPrecAtn.states.add(sAlt1);
		deepPrecAtn.states.add(sAlt2);
		assertNull(StaticParserDfaClosure.computeStartState(
			deepPrecAtn, pAlt2, true, 1, 0, new StaticParserDfaBuilder.WorkBudget()));

		// collectActiveTokens with NotSetTransition(null) and SetTransition containing token 0 (INVALID_TYPE)
		BasicState actState = new BasicState(); actState.stateNumber = 19;
		actState.addTransition(new NotSetTransition(deepLeaf, null));
		actState.addTransition(new SetTransition(deepLeaf, IntervalSet.of(0, 2)));
		ATNConfigSet actSet = new ATNConfigSet();
		actSet.add(ATNConfig.create(actState, 1, PredictionContext.EMPTY_LOCAL));
		java.util.BitSet active = StaticParserDfaClosure.collectActiveTokens(
			new StaticParserDfaBuilder.TaintedState(actSet, new ATNConfigSet(), false, false, false), 5);
		assertTrue(active.get(2)); // token 1 -> index 2

		// ArrayPredictionContext mixing EMPTY_LOCAL + returnState AND EMPTY_FULL + returnState in computeReachState
		PredictionContext pRet = PredictionContext.EMPTY_LOCAL.getChild(follow.stateNumber);
		ATNConfigSet mixP = new ATNConfigSet();
		mixP.add(ATNConfig.create(beforeA1, 1, PredictionContext.join(PredictionContext.EMPTY_LOCAL, pRet)));
		mixP.add(ATNConfig.create(beforeA2, 2, PredictionContext.join(PredictionContext.EMPTY_FULL, pRet)));
		assertNotNull(StaticParserDfaClosure.computeReachState(
			synP,
			new StaticParserDfaBuilder.TaintedState(mixP, new ATNConfigSet(), false, false, false),
			1, false, 0, 0, new StaticParserDfaBuilder.WorkBudget()));
	}

	private static void addTransitionQuiet(ATNState state, Transition transition) {
		java.io.PrintStream prevErr = System.err;
		System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream()));
		try {
			state.addTransition(transition);
		}
		finally {
			System.setErr(prevErr);
		}
	}
}
