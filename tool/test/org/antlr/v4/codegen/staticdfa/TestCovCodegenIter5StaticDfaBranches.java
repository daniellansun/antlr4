/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-5 branch-completion sweep across {@link StaticParserDfaClosure},
 * {@link StaticParserDfaBuilder}, {@link StaticLexerDfaBuilder}, and
 * {@link StaticLexerDfaV2Encoder}.
 */
public class TestCovCodegenIter5StaticDfaBranches {

	private static void addStates(ATN atn, ATNState... states) {
		for (ATNState s : states) {
			atn.addState(s);
		}
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	private static Tool quietTool() {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		return tool;
	}

	private static ATN compileParserAtn(String grammarText) {
		Tool tool = quietTool();
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		return new ATNDeserializer().deserialize(
			ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames())));
	}

	private static ATN compileLexerAtn(String grammarText) {
		Tool tool = quietTool();
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		LexerGrammar g = (LexerGrammar) tool.createGrammar(root);
		tool.process(g, false);
		return new ATNDeserializer().deserialize(
			ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames())));
	}

	@Test
	public void testStaticParserClosureMixedEmptyReturnAndDirectClassifyBranches() {
		// 1) StaticParserDfaClosure.computeReachState:
		//    - empty reach (exact.isEmpty() && widened.isEmpty() -> line 184 returns null!)
		//    - RuleStopState with ArrayPredictionContext mixing EMPTY_LOCAL and a real return state
		//      (hits lines 269, 271-272, 284 in StaticParserDfaClosure!)
		ATN pAtn = compileParserAtn(
			"grammar MixStop;\n" +
			"start : sub B EOF ;\n" +
			"sub : A ;\n" +
			"A:'a'; B:'b'; C:'c';\n");
		RuleStopState subStop = pAtn.ruleToStopState[1];
		ATNState beforeA = null;
		int tokA = -1;
		int tokC = -1;
		for (ATNState s : pAtn.states) {
			if (s != null && s.ruleIndex == 1 && s.getNumberOfTransitions() == 1
					&& s.transition(0) instanceof AtomTransition) {
				beforeA = s;
				tokA = ((AtomTransition) s.transition(0)).label;
				break;
			}
		}
		assertNotNull(beforeA);
		tokC = pAtn.maxTokenType; // token 'C' never matched in sub

		// Case A: token with zero matching transitions -> computeReachState returns null (line 184!)
		ATNConfigSet oneCfg = new ATNConfigSet();
		oneCfg.add(ATNConfig.create(beforeA, 1, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState srcNoMatch =
			new StaticParserDfaBuilder.TaintedState(oneCfg, new ATNConfigSet(), false, false, false);
		assertNull(StaticParserDfaClosure.computeReachState(
			pAtn, srcNoMatch, tokC, false, 0, 0, new StaticParserDfaBuilder.WorkBudget()));

		// Case B: mixed ArrayPredictionContext { EMPTY_LOCAL, retState } reaching RuleStopState -> hits lines 271-272 & 284!
		int retStateNum = subStop.transition(0).target.stateNumber;
		PredictionContext mixedCtx = PredictionContext.join(
			PredictionContext.EMPTY_FULL,
			PredictionContext.EMPTY_FULL.getChild(retStateNum));
		assertFalse(mixedCtx.isEmpty());
		assertTrue(mixedCtx.hasEmpty());
		ATNConfigSet mixSet = new ATNConfigSet();
		mixSet.add(ATNConfig.create(beforeA, 1, mixedCtx));
		StaticParserDfaBuilder.TaintedState srcMix =
			new StaticParserDfaBuilder.TaintedState(mixSet, new ATNConfigSet(), false, false, false);
		StaticParserDfaBuilder.TaintedState reachedMix = StaticParserDfaClosure.computeReachState(
			pAtn, srcMix, tokA, false, 0, 0, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull("Expected non-null reached state after popping mixed EMPTY_LOCAL + return state", reachedMix);

		// Case C: computeReachState with widened configs hitting exhausted budget -> line 181 returns null!
		StaticParserDfaBuilder.TaintedState srcWide =
			new StaticParserDfaBuilder.TaintedState(new ATNConfigSet(), oneCfg, false, true, false);
		StaticParserDfaBuilder.WorkBudget tightBudget = new StaticParserDfaBuilder.WorkBudget();
		tightBudget.visits = StaticParserDfaClosure.VISIT_BUDGET;
		assertNull(StaticParserDfaClosure.computeReachState(
			pAtn, srcWide, tokA, false, 0, 0, tightBudget));
		assertTrue(tightBudget.exhausted);

		// 2) StaticParserDfaBuilder.buildFromStartState with crafted TaintedState hitting:
		//    - multi-context minAlt join (line 571!) + multi-context alt2 join (lines 534-535!)
		//    - altCtx != minCtx -> CONFLICT_SLL (lines 543-544!)
		//    - verifyOtherAltsSubsumed false when minCtx == EMPTY_FULL / cCtx == EMPTY_LOCAL (line 596!)
		int ret1 = pAtn.ruleToStartState[0].stateNumber;
		int ret2 = subStop.transition(0).target.stateNumber;
		PredictionContext p1 = PredictionContext.EMPTY_LOCAL.getChild(ret1);
		PredictionContext p2 = PredictionContext.EMPTY_LOCAL.getChild(ret2);

		// Construct s0 where on tokA, alt 1 reaches subStop with BOTH p1 & p2 (triggers line 571 join!)
		// and alt 2 reaches subStop with ONLY p1 (triggers lines 543-544 altCtx != minCtx -> CONFLICT_SLL!)
		ATNConfigSet s0Multi = new ATNConfigSet();
		s0Multi.add(ATNConfig.create(beforeA, 1, p1));
		s0Multi.add(ATNConfig.create(beforeA, 1, p2));
		s0Multi.add(ATNConfig.create(beforeA, 2, p1));
		// Also add alt 2 with p2 on another config or alt 3 with EMPTY_LOCAL (triggers line 596 non-subsumption!)
		StaticParserDfaBuilder.TaintedState tsJoin =
			new StaticParserDfaBuilder.TaintedState(s0Multi, new ATNConfigSet(), false, false, false);
		StaticParserDfaBuilder.EncodedFlatTable tblJoin = StaticParserDfaBuilder.buildFromStartState(
			pAtn, tsJoin, pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());
		assertNotNull("Expected SLL conflict table from joined contexts", tblJoin);
		assertTrue(tblJoin.hasSllConflicts);

		// Also alt 2 having TWO distinct contexts p1 & p2 while alt 1 has EMPTY_LOCAL (triggers lines 534-535 join!)
		ATNConfigSet s0Alt2Join = new ATNConfigSet();
		s0Alt2Join.add(ATNConfig.create(beforeA, 1, PredictionContext.EMPTY_LOCAL));
		s0Alt2Join.add(ATNConfig.create(beforeA, 2, p1));
		s0Alt2Join.add(ATNConfig.create(beforeA, 2, p2));
		StaticParserDfaBuilder.TaintedState tsAlt2 =
			new StaticParserDfaBuilder.TaintedState(s0Alt2Join, new ATNConfigSet(), false, false, false);
		StaticParserDfaBuilder.buildFromStartState(
			pAtn, tsAlt2, pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());

		// Also minAlt with p1 and alt 2 with EMPTY_LOCAL (cCtx == EMPTY_LOCAL while minCtx != EMPTY_LOCAL -> line 596!)
		ATNConfigSet s0NonSub = new ATNConfigSet();
		s0NonSub.add(ATNConfig.create(beforeA, 1, p1));
		s0NonSub.add(ATNConfig.create(beforeA, 2, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState tsNonSub =
			new StaticParserDfaBuilder.TaintedState(s0NonSub, new ATNConfigSet(), false, false, false);
		StaticParserDfaBuilder.buildFromStartState(
			pAtn, tsNonSub, pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget());

		// Also minAlt > MAX_DIRECT_ALT (alt = 20000 -> line 451 EDGE_BAIL!)
		ATNConfigSet s0BigAlt = new ATNConfigSet();
		s0BigAlt.add(ATNConfig.create(beforeA, 20000, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState tsBigAlt =
			new StaticParserDfaBuilder.TaintedState(s0BigAlt, new ATNConfigSet(), false, false, false);
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			pAtn, tsBigAlt, pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));
	}

	@Test
	public void testStaticLexerV2AndBuilderRemainingGuardBranches() {
		// 1) StaticLexerDfaBuilder: null modeToStartState list, empty modeToStartState, lexer with only CR/LF self-loop
		ATN emptyModes = new ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 2);
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(emptyModes));

		// Lexer with LF-only self-loop & CR-only self-loop & mixed ASCII/non-ASCII rules (flips line 319 & 323 branches!)
		ATN crLfLex = compileLexerAtn(
			"lexer grammar CrLfLoops;\n" +
			"LF_RUN : '\\n'+ ;\n" +
			"CR_RUN : '\\r'+ ;\n" +
			"MIX_NL : [ \\t\\r\\n]+ -> skip ;\n" +
			"HID_CH2 : ';' ';'* -> channel(2) ;\n" +
			"ID : [a-z]+ ;\n");
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(crLfLex);
		assertNotNull(segs);
		assertFalse(segs.isEmpty());

		// 2) StaticLexerDfaV2Encoder: preNonAscii == null, hiRaw == null, boundaries == null, numMinterms == 0, >128
		int numNT = 1;
		short[] raw = new short[2 << 7];
		int[] meta = new int[2];
		long[] selfMasks = new long[4];
		short[] startTrans = new short[128];
		int[] remap = new int[] { 0, 1 };
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, numNT, 1,
			false, false, false, -1, 0, 0L, 0L, true, null, remap, 1));
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, numNT, 1,
			false, false, false, -1, 0, 0L, 0L, true,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(null, null, null, 0, false), remap, 1));
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, numNT, 1,
			false, false, false, -1, 0, 0L, 0L, true,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(new int[0], null, new short[2], 0, false), remap, 1));
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, numNT, 1,
			false, false, false, -1, 0, 0L, 0L, true,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(new int[129], null, new short[258], 129, false), remap, 1));
	}

	@Test
	public void testStaticLexerBuilderRecursiveContextEofChannelAndCrEntryBranches() {
		// 1) Guard branches: null, PARSER, maxTokenType > 0xFFFF
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(null));
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(new ATN(ATNType.PARSER, 2)));
		ATN hugeTokLex = new ATN(ATNType.LEXER, 70000);
		hugeTokLex.modeToStartState.add(new TokensStartState());
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(hugeTokLex));

		// 2) Non-greedy accept-pruning (L453), non-ASCII self-loop (L685), single-step channel(0)/(4)/dup-channel(1) (L698),
		//    and separate modes for '\r'-entry skip (L709) & '\r'-entry hidden (L717),
		//    plus exclusion loops: CTRL-only ~[\u0000-\u000F]+ (V2 L508) & >4 remainder ~[\u0000-\u0005a-z]+ (V2 L513)
		ATN richLex = compileLexerAtn(
			"lexer grammar RichLexBranches;\n" +
			"channels { CH1, CH2, CH3, CH4 }\n" +
			"NG : 'a' .+? ;\n" +
			"SK : ('\\r' | ' ') ' '* -> skip ;\n" +
			"NON_ASC : ('$' | '\\u0100')+ ;\n" +
			"HID_CH0 : '!'+ -> channel(0) ;\n" +
			"HID_CH4 : '@'+ -> channel(CH4) ;\n" +
			"HID_DUP1 : ('%' | '&')+ -> channel(CH1) ;\n" +
			"HID_DUP2 : '#'+ -> channel(CH1) ;\n" +
			"CTRL_EXCL : '[' ~[\\u0000-\\u000F]+ ']' ;\n" +
			"MANY_EXCL : '{' ~[\\u0000-\\u0005a-z]+ '}' ;\n" +
			"mode M_HID;\n" +
			"HID_CR : ('\\r' | '\\t') '\\t'* -> channel(HIDDEN) ;\n" +
			"M_ID : [a-z]+ ;\n");
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(richLex);
		assertNotNull(segs);
		assertFalse(segs.isEmpty());

		// 2b) Synthetic lexer ATN merging EMPTY_FULL + returnState into ArrayPredictionContext at RuleStopState (L438, L440!)
		ATN mergeCtxLex = new ATN(ATNType.LEXER, 2);
		TokensStartState mm0 = new TokensStartState();
		RuleStartState mr0 = new RuleStartState();
		RuleStopState ms0 = makeRulePair(mr0, 0);
		RuleStartState mr1 = new RuleStartState();
		RuleStopState ms1 = makeRulePair(mr1, 1);
		BasicState afterA = new BasicState();
		addStates(mergeCtxLex, mm0, mr0, ms0, mr1, ms1, afterA);
		mergeCtxLex.ruleToStartState = new RuleStartState[] { mr0, mr1 };
		mergeCtxLex.ruleToStopState = new RuleStopState[] { ms0, ms1 };
		mergeCtxLex.ruleToTokenType = new int[] { 1, 2 };
		mergeCtxLex.modeToStartState.add(mm0);
		mm0.addTransition(new EpsilonTransition(mr0));
		mr0.addTransition(new AtomTransition(afterA, 'a'));
		afterA.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(mr1, 1, 0, ms0));
		afterA.addTransition(new EpsilonTransition(mr1));
		mr1.addTransition(new AtomTransition(ms1, 'b'));
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(mergeCtxLex));

		// 3) Synthetic lexer ATN hitting:
		//    - EOF transition on self-looping accepting state (eofError == false -> L231, L323, L685)
		//    - LexerChannelAction with channel > 255 & < 0 (L633)
		//    - s0 accepting with LexerMoreAction -> recordActionSig(..., null) (L649)
		ATN eofLex = new ATN(ATNType.LEXER, 4);
		TokensStartState m0 = new TokensStartState();
		RuleStartState r1Start = new RuleStartState();
		RuleStopState r1Stop = makeRulePair(r1Start, 0);
		RuleStartState r2Start = new RuleStartState();
		RuleStopState r2Stop = makeRulePair(r2Start, 1);
		RuleStartState r3Start = new RuleStartState();
		RuleStopState r3Stop = makeRulePair(r3Start, 2);
		BasicState loopSt = new BasicState();
		BasicState eofDone = new BasicState();
		BasicState chHiSt = new BasicState();
		BasicState chNegSt = new BasicState();
		addStates(eofLex, m0, r1Start, r1Stop, r2Start, r2Stop, r3Start, r3Stop, loopSt, eofDone, chHiSt, chNegSt);
		eofLex.ruleToStartState = new RuleStartState[] { r1Start, r2Start, r3Start };
		eofLex.ruleToStopState = new RuleStopState[] { r1Stop, r2Stop, r3Stop };
		eofLex.ruleToTokenType = new int[] { 1, 2, 3 };
		eofLex.lexerActions = new LexerAction[] {
			new LexerChannelAction(300),
			new LexerChannelAction(-1),
			LexerMoreAction.INSTANCE
		};
		eofLex.modeToStartState.add(m0);
		m0.addTransition(new EpsilonTransition(r1Start));
		m0.addTransition(new EpsilonTransition(r2Start));
		m0.addTransition(new EpsilonTransition(r3Start));
		r1Start.addTransition(new AtomTransition(loopSt, '0'));
		BasicState loopAtomSt = new BasicState();
		eofLex.addState(loopAtomSt);
		loopSt.addTransition(new EpsilonTransition(loopAtomSt));
		loopSt.addTransition(new EpsilonTransition(r1Stop));
		loopAtomSt.addTransition(new AtomTransition(loopSt, '0'));
		loopAtomSt.addTransition(new AtomTransition(eofDone, IntStream.EOF));
		r2Start.addTransition(new AtomTransition(chHiSt, 'b'));
		chHiSt.addTransition(new ActionTransition(r2Stop, 1, 0, false));
		r3Start.addTransition(new AtomTransition(chNegSt, 'c'));
		chNegSt.addTransition(new ActionTransition(r3Stop, 2, 1, false));
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(eofLex));

		// s0 directly reaching accepting RuleStopState with LexerMoreAction -> actionSigMap == null (L649)
		ATN s0AcceptLex = new ATN(ATNType.LEXER, 2);
		TokensStartState mStart = new TokensStartState();
		RuleStartState rs0 = new RuleStartState();
		RuleStopState rt0 = makeRulePair(rs0, 0);
		addStates(s0AcceptLex, mStart, rs0, rt0);
		s0AcceptLex.ruleToStartState = new RuleStartState[] { rs0 };
		s0AcceptLex.ruleToStopState = new RuleStopState[] { rt0 };
		s0AcceptLex.ruleToTokenType = new int[] { 1 };
		s0AcceptLex.lexerActions = new LexerAction[] { LexerMoreAction.INSTANCE };
		s0AcceptLex.modeToStartState.add(mStart);
		mStart.addTransition(new EpsilonTransition(rs0));
		rs0.addTransition(new ActionTransition(rt0, 0, 0, false));
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(s0AcceptLex));

		// 4) StaticLexerDfaV2Encoder remaining branches:
		//    - prepareNonAscii with null modeToStartState[mode] (L99)
		//    - encodeModePayload with remap out-of-range/duplicate (L204, L338), startTrans EF2 bounds (L253),
		//      boundaries==null with non-null hiRaw (L328), and EF8 exceeding MAX_BLOB_BYTES (L313)
		ATN nullModeAtn = new ATN(ATNType.LEXER, 2);
		nullModeAtn.modeToStartState.add(null);
		StaticLexerDfaV2Encoder.PreMinNonAscii noBounds = StaticLexerDfaV2Encoder.prepareNonAscii(
			nullModeAtn, 0, new ATNConfigSet[2], new boolean[] { true, false }, new int[2], 1,
			Collections.<ATNConfigSet, Integer>emptyMap());
		assertFalse(noBounds.hasNonAsciiTransitions);

		short[] raw2 = new short[3 << 7];
		// State 1 self-loops on everything except '\n' and '"' -> EF2 tagged; state 2 has no EF2
		for (int c = 0; c < 128; c++) {
			if (c != '\n' && c != '"') raw2[(1 << 7) | c] = 1;
		}
		int[] meta2 = new int[] { 0, 1 | (1 << 16) | (1 << 28), 2 | (1 << 16) };
		long[] self2 = new long[6];
		self2[2] = ~((1L << '\n') | (1L << '"'));
		self2[3] = ~0L;
		short[] st2 = new short[128];
		st2['a'] = (short) (4096 + 1); // EF2 state -> downgraded
		st2['b'] = (short) (4096 + 2); // non-EF2 state -> kept (L253)
		st2['c'] = (short) (4096 + 5); // s > numNonTerm (L253)
		short[] hi3 = new short[] { 0, 1, 1, 2 };
		int[] remap3 = new int[] { 0, 0, 1, 1, 5 }; // newS < 1, duplicate populated[1], newS > numNonTerm (L204, L338)
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw2, meta2, self2, st2, 2, 2, false, false, false, -1, 0, 0L, 0L, true,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(new int[] { 128 }, new boolean[] { false, true, false, true, true }, hi3, 1, true),
			remap3, 4));
		assertNotNull(StaticLexerDfaV2Encoder.encodeModePayload(
			raw2, meta2, self2, st2, 2, 2, false, false, false, -1, 0, 0L, 0L, true,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(null, null, hi3, 1, true), new int[] { 0, 1, 2 }, 2));

		// EF8 section > MAX_BLOB_BYTES (L313): 600 non-terminal states x 128 distinct minterm values
		int bigNT = 600;
		int bigM = 128;
		short[] bigRaw = new short[(bigNT + 1) << 7];
		int[] bigMeta = new int[bigNT + 1];
		long[] bigSelf = new long[(bigNT + 1) << 1];
		short[] bigSt = new short[128];
		int[] bigRemap = new int[bigNT + 1];
		int[] bigBounds = new int[bigM];
		short[] bigHi = new short[(bigNT + 1) * bigM];
		for (int s = 1; s <= bigNT; s++) {
			bigRemap[s] = s;
			for (int k = 0; k < bigM; k++) {
				bigHi[s * bigM + k] = (short) (((s * 31 + k * 17) % bigNT) + 1);
			}
		}
		for (int k = 0; k < bigM; k++) {
			bigBounds[k] = 128 + k * 2;
		}
		byte[] bigMode = StaticLexerDfaV2Encoder.encodeModePayload(
			bigRaw, bigMeta, bigSelf, bigSt, bigNT, bigNT, false, false, false, -1, 0, 0L, 0L, false,
			new StaticLexerDfaV2Encoder.PreMinNonAscii(bigBounds, null, bigHi, bigM, true), bigRemap, bigNT);
		assertNotNull(bigMode);
		assertEquals("EF8 flag byte must be 0 when EF8 overflows MAX_BLOB_BYTES", 0, bigMode[bigMode.length - 1]);
	}

	@Test
	public void testStaticParserBuilderAndClosureDeepBranches() {
		// 1) buildEncodedSegments guards (L200)
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(null));
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(new ATN(ATNType.LEXER, 2)));
		ATN emptyP = new ATN(ATNType.PARSER, 2);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(emptyP));
		ATN negTokP = new ATN(ATNType.PARSER, -1);
		negTokP.decisionToState.add(new BasicBlockStartState());
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(negTokP));
		ATN hugeTokP = new ATN(ATNType.PARSER, StaticParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE + 1);
		hugeTokP.decisionToState.add(new BasicBlockStartState());
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(hugeTokP));

		// 2) TaintedState.equals branch sweep (L156) & non-identical equal PredictionContext in classifyConflict/verifySubsumed (L543, L600)
		ATN pAtn = compileParserAtn("grammar TsEq; start : sub B EOF ; sub : A ; A:'a'; B:'b';");
		ATNState beforeA = null;
		int tokA = -1;
		for (ATNState s : pAtn.states) {
			if (s != null && s.ruleIndex == 1 && s.getNumberOfTransitions() == 1 && s.transition(0) instanceof AtomTransition) {
				beforeA = s;
				tokA = ((AtomTransition) s.transition(0)).label;
				break;
			}
		}
		assertNotNull(beforeA);
		ATNConfigSet set1 = new ATNConfigSet();
		set1.add(ATNConfig.create(beforeA, 1, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState tBase = new StaticParserDfaBuilder.TaintedState(set1, new ATNConfigSet(), false, false, false);
		assertTrue(tBase.equals(tBase));
		assertFalse(tBase.equals("notATaintedState"));
		assertFalse(tBase.equals(new StaticParserDfaBuilder.TaintedState(set1, new ATNConfigSet(), true, false, false)));
		assertFalse(tBase.equals(new StaticParserDfaBuilder.TaintedState(set1, new ATNConfigSet(), false, true, false)));
		assertFalse(tBase.equals(new StaticParserDfaBuilder.TaintedState(set1, new ATNConfigSet(), false, false, true)));
		assertTrue(tBase.equals(new StaticParserDfaBuilder.TaintedState(set1, new ATNConfigSet(), false, false, false)));

		// Fresh distinct-identity but equal SingletonPredictionContext instances -> minCtx != altCtx && minCtx.equals(altCtx) (L543, L600)
		int retSt = pAtn.ruleToStopState[1].transition(0).target.stateNumber;
		PredictionContext ctxA = PredictionContext.EMPTY_LOCAL.getChild(retSt);
		PredictionContext ctxB = PredictionContext.EMPTY_LOCAL.getChild(retSt);
		ATNConfigSet eqCtxSet = new ATNConfigSet();
		eqCtxSet.add(ATNConfig.create(beforeA, 1, ctxA));
		eqCtxSet.add(ATNConfig.create(beforeA, 2, ctxB));
		StaticParserDfaBuilder.TaintedState tsEqCtx = new StaticParserDfaBuilder.TaintedState(eqCtxSet, new ATNConfigSet(), false, false, false);
		assertNotNull(StaticParserDfaBuilder.buildFromStartState(
			pAtn, tsEqCtx, pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));

		// minAlt == 0 -> L450 minAlt <= 0
		ATNConfigSet alt0Set = new ATNConfigSet();
		alt0Set.add(ATNConfig.create(beforeA, 0, PredictionContext.EMPTY_LOCAL));
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			pAtn, new StaticParserDfaBuilder.TaintedState(alt0Set, new ATNConfigSet(), false, false, false),
			pAtn.maxTokenType + 2, 64, 4, false, 0, 0, false, new StaticParserDfaBuilder.WorkBudget()));

		// 3) StaticParserDfaClosure remaining branches:
		//    - computeStartState budget.exhausted (L111)
		//    - computeReachState predicate from widenedConfigs (L180)
		//    - RuleStopState pop hitting predicate/budget (L279), isPrecedence non-epsilon / wrong outermostPrecedenceReturn (L305),
		//      FOLLOW hitting predicate (L312), transition loop hitting budget (L411)
		//    - collectActiveTokens with NotSetTransition(null) (L435) and custom Transition with label()==null (L442)
		ATN synP = new ATN(ATNType.PARSER, 6);
		BasicBlockStartState synDs = new BasicBlockStartState();
		BlockEndState synEnd = new BlockEndState();
		synDs.endState = synEnd;
		RuleStartState rs = new RuleStartState();
		RuleStopState rt = makeRulePair(rs, 0);
		BasicState predSt = new BasicState();
		BasicState popTarget = new BasicState();
		BasicState sink = new BasicState();
		addStates(synP, synDs, synEnd, rs, rt, predSt, popTarget, sink);
		synDs.addTransition(new EpsilonTransition(rs));
		rs.addTransition(new AtomTransition(predSt, 1));
		predSt.addTransition(new PredicateTransition(sink, 0, 0, false));
		popTarget.addTransition(new PredicateTransition(sink, 0, 0, false));
		RuleStopState rtNonEps = new RuleStopState();
		rtNonEps.ruleIndex = 0;
		synP.addState(rtNonEps);
		rtNonEps.addTransition(new AtomTransition(sink, 2)); // non-epsilon on RuleStopState (L305)
		rt.addTransition(new EpsilonTransition(predSt, 99)); // wrong outermostPrecedenceReturn (L305) + predicate FOLLOW (L312)

		StaticParserDfaBuilder.WorkBudget exh = new StaticParserDfaBuilder.WorkBudget();
		exh.visits = StaticParserDfaClosure.VISIT_BUDGET;
		assertNull(StaticParserDfaClosure.computeStartState(synP, synDs, false, 0, 0, exh));
		assertTrue(exh.exhausted);

		// Predicate reachable from widenedConfigs (L180)
		ATNConfigSet widePre = new ATNConfigSet();
		widePre.add(ATNConfig.create(rs, 1, PredictionContext.EMPTY_LOCAL));
		assertNull(StaticParserDfaClosure.computeReachState(
			synP, new StaticParserDfaBuilder.TaintedState(new ATNConfigSet(), widePre, false, true, false),
			1, false, 0, 0, new StaticParserDfaBuilder.WorkBudget()));

		// RuleStopState pop into popTarget (PredicateTransition -> L279) + budget.exhausted paths (L269, L279, L312, L411)
		BasicState beforeStop = new BasicState();
		synP.addState(beforeStop);
		beforeStop.addTransition(new AtomTransition(rt, 1));
		ATNConfigSet popSet = new ATNConfigSet();
		popSet.add(ATNConfig.create(beforeStop, 1, PredictionContext.EMPTY_LOCAL.getChild(popTarget.stateNumber)));
		assertNull(StaticParserDfaClosure.computeReachState(
			synP, new StaticParserDfaBuilder.TaintedState(popSet, new ATNConfigSet(), false, false, false),
			1, false, 0, 0, new StaticParserDfaBuilder.WorkBudget()));

		// ArrayPredictionContext mixing EMPTY_LOCAL + returnState (L269 EMPTY_LOCAL_STATE_KEY!) + budget.exhausted at L279/L312/L411
		BasicState safePopTarget = new BasicState();
		RuleStopState rtEpsFollow = new RuleStopState();
		rtEpsFollow.ruleIndex = 0;
		BasicState safeFollow = new BasicState();
		BasicState beforeEpsStop = new BasicState();
		addStates(synP, safePopTarget, rtEpsFollow, safeFollow, beforeEpsStop);
		rtEpsFollow.addTransition(new EpsilonTransition(safeFollow));
		beforeEpsStop.addTransition(new AtomTransition(rtEpsFollow, 1));
		PredictionContext mixLocalCtx = PredictionContext.join(
			PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL.getChild(safePopTarget.stateNumber));
		ATNConfigSet mixLocalSet = new ATNConfigSet();
		mixLocalSet.add(ATNConfig.create(beforeEpsStop, 1, mixLocalCtx));
		assertNotNull(StaticParserDfaClosure.computeReachState(
			synP, new StaticParserDfaBuilder.TaintedState(mixLocalSet, new ATNConfigSet(), false, false, false),
			1, false, 0, 0, new StaticParserDfaBuilder.WorkBudget()));

		// Exhaust budget cleanly during RuleStopState pop (L279), FOLLOW (L312), and epsilon loop (L411)
		for (int slack = 1; slack <= 3; slack++) {
			StaticParserDfaBuilder.WorkBudget b1 = new StaticParserDfaBuilder.WorkBudget();
			b1.visits = StaticParserDfaClosure.VISIT_BUDGET - slack;
			StaticParserDfaClosure.computeReachState(
				synP, new StaticParserDfaBuilder.TaintedState(mixLocalSet, new ATNConfigSet(), false, false, false),
				1, false, 0, 0, b1);
		}
		BasicState epsChain = new BasicState();
		BasicState epsStep = new BasicState();
		synP.addState(epsChain); synP.addState(epsStep);
		epsChain.addTransition(new EpsilonTransition(epsStep));
		epsStep.addTransition(new AtomTransition(sink, 1));
		ATNConfigSet epsStart = new ATNConfigSet();
		epsStart.add(ATNConfig.create(beforeEpsStop, 1, PredictionContext.EMPTY_LOCAL));
		safeFollow.addTransition(new EpsilonTransition(epsChain));
		for (int slack = 1; slack <= 4; slack++) {
			StaticParserDfaBuilder.WorkBudget b2 = new StaticParserDfaBuilder.WorkBudget();
			b2.visits = StaticParserDfaClosure.VISIT_BUDGET - slack;
			StaticParserDfaClosure.computeReachState(
				synP, new StaticParserDfaBuilder.TaintedState(epsStart, new ATNConfigSet(), false, false, false),
				1, false, 0, 0, b2);
		}

		// RuleStopState FOLLOW with isPrecedence=true hitting non-epsilon & wrong outermostPrecedenceReturn & FOLLOW predicate (L305, L312)
		ATNConfigSet followSet = new ATNConfigSet();
		followSet.add(ATNConfig.create(beforeStop, 1, PredictionContext.EMPTY_LOCAL));
		assertNull(StaticParserDfaClosure.computeReachState(
			synP, new StaticParserDfaBuilder.TaintedState(followSet, new ATNConfigSet(), false, false, false),
			1, true, 0, 0, new StaticParserDfaBuilder.WorkBudget()));
		BasicState beforeNonEpsStop = new BasicState();
		synP.addState(beforeNonEpsStop);
		beforeNonEpsStop.addTransition(new AtomTransition(rtNonEps, 1));
		ATNConfigSet followNonEps = new ATNConfigSet();
		followNonEps.add(ATNConfig.create(beforeNonEpsStop, 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(StaticParserDfaClosure.computeReachState(
			synP, new StaticParserDfaBuilder.TaintedState(followNonEps, new ATNConfigSet(), false, false, false),
			1, true, 0, 0, new StaticParserDfaBuilder.WorkBudget()));

		// collectActiveTokens with NotSetTransition(target, null) (L435) and label()==null custom Transition (L442)
		BasicState actHolder = new BasicState();
		synP.addState(actHolder);
		actHolder.addTransition(new NotSetTransition(sink, null));
		actHolder.addTransition(new Transition(sink) {
			@Override public int getSerializationType() { return Transition.ATOM; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
			@Override public IntervalSet label() { return null; }
		});
		ATNConfigSet actCfgs = new ATNConfigSet();
		actCfgs.add(ATNConfig.create(actHolder, 1, PredictionContext.EMPTY_LOCAL));
		BitSet syms = StaticParserDfaClosure.collectActiveTokens(
			new StaticParserDfaBuilder.TaintedState(actCfgs, new ATNConfigSet(), false, false, false), 6);
		assertTrue(syms.get(2));
	}

	@Test
	public void testStaticParserBuilderBlobOverflowAndHybridPrefixFallback() {
		// 4) Blob overflow (> MAX_BLOB_BYTES) dropping table so keptNonPrecD & keptPrecD empty -> L260, L276-277 return null!
		//    Construct 1 non-LL(1) decision with 252 classes x 360 states and 70 alts (alt 65..70 zigzag to 2-byte varints -> ~180 KiB!).
		int nTok = 252;
		int nDepthStates = 360;
		ATN blobAtn = new ATN(ATNType.PARSER, nTok);
		BasicBlockStartState bDs = new BasicBlockStartState();
		BlockEndState bEnd = new BlockEndState();
		bDs.endState = bEnd;
		bDs.decision = 0;
		bDs.ruleIndex = 0;
		blobAtn.addState(bDs);
		blobAtn.addState(bEnd);
		blobAtn.decisionToState.add(bDs);
		BasicState[] chain1 = new BasicState[nDepthStates];
		BasicState[] chain2 = new BasicState[nDepthStates];
		BasicState[] altDone = new BasicState[70];
		for (int a = 0; a < altDone.length; a++) {
			altDone[a] = new BasicState();
			blobAtn.addState(altDone[a]);
		}
		for (int i = 0; i < nDepthStates; i++) {
			chain1[i] = new BasicState();
			chain2[i] = new BasicState();
			blobAtn.addState(chain1[i]);
			blobAtn.addState(chain2[i]);
		}
		bDs.addTransition(new EpsilonTransition(chain1[0]));
		bDs.addTransition(new EpsilonTransition(chain2[0]));
		// Add 68 dummy alts 3..70 whose accept states give 2-byte varint encodings (-66..-71)
		BasicState[] extraChains = new BasicState[68];
		for (int a = 0; a < 68; a++) {
			extraChains[a] = new BasicState();
			blobAtn.addState(extraChains[a]);
			bDs.addTransition(new EpsilonTransition(extraChains[a]));
		}
		BasicState[] alt69Chain = new BasicState[nDepthStates];
		BasicState[] alt70Chain = new BasicState[nDepthStates];
		for (int i = 0; i < nDepthStates; i++) {
			alt69Chain[i] = new BasicState();
			alt70Chain[i] = new BasicState();
			blobAtn.addState(alt69Chain[i]);
			blobAtn.addState(alt70Chain[i]);
		}
		extraChains[66].addTransition(new EpsilonTransition(alt69Chain[0]));
		extraChains[67].addTransition(new EpsilonTransition(alt70Chain[0]));
		for (int i = 0; i < nDepthStates; i++) {
			int stepTok = (i % nTok) + 1;
			if (i + 1 < nDepthStates) {
				chain1[i].addTransition(new AtomTransition(chain1[i + 1], stepTok));
				chain2[i].addTransition(new AtomTransition(chain2[i + 1], stepTok));
				alt69Chain[i].addTransition(new AtomTransition(alt69Chain[i + 1], stepTok));
				alt70Chain[i].addTransition(new AtomTransition(alt70Chain[i + 1], stepTok));
			}
			for (int t = 1; t <= nTok; t++) {
				if (t == stepTok) continue;
				int mix = (i * 131 + t * 37) & 3;
				if (mix == 0) {
					alt69Chain[i].addTransition(new AtomTransition(altDone[68], t));
				}
				else if (mix == 1) {
					alt70Chain[i].addTransition(new AtomTransition(altDone[69], t));
				}
				else if (mix == 2) {
					chain1[i].addTransition(new AtomTransition(altDone[0], t));
				}
			}
		}
		assertNull("Oversized single-decision parser DFA table must drop cleanly (L260, L277)",
			StaticParserDfaBuilder.buildEncodedSegments(blobAtn));

		// 5) Full-DFA overflow (>512 states) triggering Hybrid Prefix fallback (L308)
		int ovStates = 520;
		ATN ovAtn = new ATN(ATNType.PARSER, 4);
		BasicBlockStartState ovDs = new BasicBlockStartState();
		BlockEndState ovEnd = new BlockEndState();
		ovDs.endState = ovEnd;
		ovDs.decision = 0;
		ovDs.ruleIndex = 0;
		ovAtn.addState(ovDs);
		ovAtn.addState(ovEnd);
		ovAtn.decisionToState.add(ovDs);
		BasicState[] ov1 = new BasicState[ovStates];
		BasicState[] ov2 = new BasicState[ovStates];
		BasicState ovDone1 = new BasicState();
		BasicState ovDone2 = new BasicState();
		ovAtn.addState(ovDone1); ovAtn.addState(ovDone2);
		for (int i = 0; i < ovStates; i++) {
			ov1[i] = new BasicState(); ov2[i] = new BasicState();
			ovAtn.addState(ov1[i]); ovAtn.addState(ov2[i]);
		}
		ovDs.addTransition(new EpsilonTransition(ov1[0]));
		ovDs.addTransition(new EpsilonTransition(ov2[0]));
		for (int i = 0; i < ovStates - 1; i++) {
			ov1[i].addTransition(new AtomTransition(ov1[i + 1], 1));
			ov2[i].addTransition(new AtomTransition(ov2[i + 1], 1));
			ov1[i].addTransition(new AtomTransition(ovDone1, 2));
			ov2[i].addTransition(new AtomTransition(ovDone2, 3));
		}
		ov1[ovStates - 1].addTransition(new AtomTransition(ovDone1, 2));
		ov2[ovStates - 1].addTransition(new AtomTransition(ovDone2, 3));
		assertNotNull("Overflowing >512-state decision must fall back to Hybrid Prefix (L308)",
			StaticParserDfaBuilder.buildEncodedSegments(ovAtn));

		// Also pure 520-step identical prefix with zero depth<=4 accepts -> prefix returns null (L308 prefix==null)
		ATN ovNullAtn = new ATN(ATNType.PARSER, 4);
		BasicBlockStartState ovNDs = new BasicBlockStartState();
		BlockEndState ovNEnd = new BlockEndState();
		ovNDs.endState = ovNEnd;
		ovNDs.decision = 0;
		ovNDs.ruleIndex = 0;
		ovNullAtn.addState(ovNDs);
		ovNullAtn.addState(ovNEnd);
		ovNullAtn.decisionToState.add(ovNDs);
		BasicState[] n1 = new BasicState[ovStates];
		BasicState[] n2 = new BasicState[ovStates];
		BasicState nd1 = new BasicState();
		BasicState nd2 = new BasicState();
		ovNullAtn.addState(nd1); ovNullAtn.addState(nd2);
		for (int i = 0; i < ovStates; i++) {
			n1[i] = new BasicState(); n2[i] = new BasicState();
			ovNullAtn.addState(n1[i]); ovNullAtn.addState(n2[i]);
		}
		ovNDs.addTransition(new EpsilonTransition(n1[0]));
		ovNDs.addTransition(new EpsilonTransition(n2[0]));
		for (int i = 0; i < ovStates - 1; i++) {
			n1[i].addTransition(new AtomTransition(n1[i + 1], 1));
			n2[i].addTransition(new AtomTransition(n2[i + 1], 1));
		}
		n1[ovStates - 1].addTransition(new AtomTransition(nd1, 2));
		n2[ovStates - 1].addTransition(new AtomTransition(nd2, 3));
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(ovNullAtn));
	}

	@Test
	public void testStaticDfaBuilderAndV2EncoderPass4Branches() throws Exception {
		// 1) StaticParserDfaBuilder L156 (TaintedState.equals field mismatches with identical hash)
		ATNConfigSet cs1 = new ATNConfigSet();
		BasicState bs1 = new BasicState();
		bs1.stateNumber = 1;
		BasicState bs2 = new BasicState();
		bs2.stateNumber = 2;
		cs1.add(ATNConfig.create(bs1, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet cs2 = new ATNConfigSet();
		cs2.add(ATNConfig.create(bs2, 2, PredictionContext.EMPTY_LOCAL));

		Class<?> tsCls = Class.forName("org.antlr.v4.codegen.staticdfa.StaticParserDfaBuilder$TaintedState");
		java.lang.reflect.Constructor<?> tsCtor = tsCls.getDeclaredConstructor(
			ATNConfigSet.class, ATNConfigSet.class, boolean.class, boolean.class, boolean.class);
		tsCtor.setAccessible(true);
		java.lang.reflect.Field hashField = tsCls.getDeclaredField("hash");
		hashField.setAccessible(true);

		Object baseTs = tsCtor.newInstance(cs1, cs1, false, false, false);
		int baseHash = hashField.getInt(baseTs);
		Object[] diffs = new Object[] {
			tsCtor.newInstance(cs1, cs1, true, false, false),
			tsCtor.newInstance(cs1, cs1, false, true, false),
			tsCtor.newInstance(cs1, cs1, false, false, true),
			tsCtor.newInstance(cs2, cs1, false, false, false),
			tsCtor.newInstance(cs1, cs2, false, false, false)
		};
		for (Object d : diffs) {
			hashField.setInt(d, baseHash);
			assertFalse(baseTs.equals(d));
		}
		assertTrue(baseTs.equals(tsCtor.newInstance(cs1, cs1, false, false, false)));

		// 2) StaticParserDfaBuilder L200 (maxTokenType<0, maxTokenType>32767)
		ATN badAtn = new ATN(ATNType.PARSER, -1);
		badAtn.decisionToState.add(new BasicBlockStartState());
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(badAtn));
		ATN hugeTokAtn = new ATN(ATNType.PARSER, 40000);
		hugeTokAtn.decisionToState.add(new BasicBlockStartState());
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(hugeTokAtn));

		// 3) StaticParserDfaBuilder L543 & L600: distinct-instance equal SingletonPredictionContexts
		java.lang.reflect.Constructor<?> spcCtor = org.antlr.v4.runtime.atn.SingletonPredictionContext.class
			.getDeclaredConstructor(PredictionContext.class, int.class);
		spcCtor.setAccessible(true);
		PredictionContext ctxA = (PredictionContext) spcCtor.newInstance(PredictionContext.EMPTY_LOCAL, 7);
		PredictionContext ctxB = (PredictionContext) spcCtor.newInstance(PredictionContext.EMPTY_LOCAL, 7);
		assertTrue(ctxA != ctxB && ctxA.equals(ctxB));
		ATNConfigSet eqExact = new ATNConfigSet();
		eqExact.add(ATNConfig.create(bs1, 1, ctxA));
		eqExact.add(ATNConfig.create(bs1, 2, ctxB));
		Object eqTs = tsCtor.newInstance(eqExact, new ATNConfigSet(), false, false, false);
		java.lang.reflect.Method classify = StaticParserDfaBuilder.class.getDeclaredMethod(
			"classifyState", tsCls, org.antlr.v4.runtime.atn.PredictionContextCache.class);
		classify.setAccessible(true);
		short kindEq = (Short) classify.invoke(null, eqTs, new org.antlr.v4.runtime.atn.PredictionContextCache());
		assertTrue(kindEq != 0);
		ATNConfigSet wideEq = new ATNConfigSet();
		wideEq.add(ATNConfig.create(bs1, 2, ctxB));
		Object wideTs = tsCtor.newInstance(eqExact, wideEq, false, true, false);
		assertTrue((Short) classify.invoke(null, wideTs, new org.antlr.v4.runtime.atn.PredictionContextCache()) != 0);

		// 4) StaticLexerDfaBuilder L698: two distinct hidden-channel ASCII<64 rules -> hiddenState != 0 && hiddenState != e
		ATN twoHidAtn = compileLexerAtn(
			"lexer grammar TwoHid;\n" +
			"H1 : '%' -> channel(HIDDEN) ;\n" +
			"H2 : '&' -> channel(HIDDEN) ;\n" +
			"ID : [a-z]+ ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(twoHidAtn));

		// 5) StaticLexerDfaV2Encoder L153 (supplementary-only non-ASCII -> sawBmp == false),
		//    L508 & L513 (control-char-only stop sets: ~[\u0000-\u001F]+ -> remCount==0 && runLen>=2,
		//    and ~[\u0000]+ -> remCount==0 && runLen==1 -> L513 remCount < 1!)
		ATN suppOnlyAtn = compileLexerAtn(
			"lexer grammar SuppOnly;\n" +
			"EMOJI : '\\u{1F600}'..'\\u{1F64F}' ;\n" +
			"ID : [a-z]+ ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(suppOnlyAtn));

		ATN ctrlOnlyAtn = compileLexerAtn(
			"lexer grammar CtrlStops;\n" +
			"S1 : '!' ~[\\u0000-\\u001F]+ ;\n" +
			"S2 : '@' ~[\\u0000]+ ;\n" +
			"S3 : ~[\\u0000-\\u001F]+ ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(ctrlOnlyAtn));

		// 6) StaticLexerDfaV2Encoder L253 (EF2-tagged state that ALSO had START_SELF_LOOP_BASE in startTrans)
		ATN ef2StartLoopAtn = compileLexerAtn(
			"lexer grammar Ef2StartLoop;\n" +
			"TEXT : ~[\\r\\n\"\\\\]+ ;\n" +
			"NL : [\\r\\n]+ ;\n" +
			"Q : '\"' | '\\\\' ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(ef2StartLoopAtn));
	}
}
