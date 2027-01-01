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
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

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
}
