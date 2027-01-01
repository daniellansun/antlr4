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
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-4 deep tail-line and branch coverage tests for
 * {@link StaticLexerDfaBuilder}, {@link StaticLexerDfaV2Encoder},
 * {@link StaticLexerDfaMinimizer}, {@link StaticParserDfaBuilder}, and
 * {@link StaticParserDfaClosure}.
 */
public class TestCovCodegenIter4StaticDfaTail {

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

	private static ATN compileLexerAtn(String grammarText) {
		Tool tool = quietTool();
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		LexerGrammar g = (LexerGrammar) tool.createGrammar(root);
		tool.process(g, false);
		return new ATNDeserializer().deserialize(
			ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames())));
	}

	private static ATN compileParserAtn(String grammarText) {
		Tool tool = quietTool();
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		return new ATNDeserializer().deserialize(
			ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames())));
	}

	@Test
	public void testStaticLexerV2EncoderDirectPayloadAndBuilderTailPaths() {
		// 1) StaticLexerDfaBuilder: null modeStart (line 159), high tokenType > MAX_START_PLAIN_TYPE (lines 721-722, 764)
		ATN nullModeAtn = new ATN(ATNType.LEXER, 10);
		nullModeAtn.modeToStartState.add(null);
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(nullModeAtn));

		ATN highTypeLex = compileLexerAtn(
			"lexer grammar HighType;\n" +
			"NL : '\\n' ;\n" +
			"H  : ' '+ -> channel(HIDDEN) ;\n" +
			"ID : [a-z]+ ;\n");
		// Bump token types above MAX_START_PLAIN_TYPE (4094) to exercise TERM_NON_PLAIN_BASE (line 764)
		// and hiddenLo reset when type > MAX_START_PLAIN_TYPE (lines 721-722)!
		for (int i = 0; i < highTypeLex.ruleToTokenType.length; i++) {
			highTypeLex.ruleToTokenType[i] = 5000 + i;
		}
		List<String> highSegs = StaticLexerDfaBuilder.buildEncodedSegments(highTypeLex);
		assertNotNull(highSegs);
		assertFalse(highSegs.isEmpty());

		// 2) StaticLexerDfaBuilder: non-greedy lexer rule hitting currentAltReachedAcceptState && hasPassedThroughNonGreedyDecision (line 389)
		ATN ngLex = compileLexerAtn(
			"lexer grammar NgLex;\n" +
			"CMT : '/*' .*? '*/' ;\n" +
			"ANY : . ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(ngLex));

		// 3) StaticLexerDfaBuilder: deep fragment branching (>64 RULE transitions, non-chain so optimizer converges in 1 pass!)
		StringBuilder deepFrag = new StringBuilder("lexer grammar DeepFrag;\nTOK : F0 ;\n");
		for (int i = 0; i < 68; i++) {
			deepFrag.append("fragment F").append(i).append(" : 'x' | F").append(i + 1).append(" ;\n");
		}
		deepFrag.append("fragment F68 : 'a' ;\n");
		deepFrag.append("B : 'b' ;\n");
		StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(deepFrag.toString()));

		// 4) StaticLexerDfaV2Encoder direct unit coverage for:
		//    - prepareNonAscii when modeStart == null (lines 100, 437)
		//    - encodeModePayload with:
		//      * untouched minimized state in minBmpSelf (line 213)
		//      * startTrans[c] > START_SELF_LOOP_BASE downgraded when state is EF2-tagged (line 254!)
		//      * EF8 section with terminal target e <= -2 (lines 351-353!)
		//      * EF8 section with all-zero hiRaw -> anyNonZero == false (line 364!)
		//      * extractExclusionStops with 4 stops in stopLo (line 528!)
		ATN emptyLex = new ATN(ATNType.LEXER, 1);
		emptyLex.modeToStartState.add(null);
		StaticLexerDfaV2Encoder.PreMinNonAscii noBounds = StaticLexerDfaV2Encoder.prepareNonAscii(
			emptyLex, 0, new ATNConfigSet[2], new boolean[] { true, false },
			new int[2], 1, new HashMap<ATNConfigSet, Integer>());
		assertFalse(noBounds.hasNonAsciiTransitions);

		// Build compact 2-nonterm, 3-total mode where state 2 has a self-loop missing 4 low ASCII chars (0,1,2,3 -> k=0..3)
		// AND startTrans['a'] = START_SELF_LOOP_BASE + 2 (so EF2 tagging downgrades it to 2 -> line 254!),
		// AND state 1 is untouched in minStateRemap (so minBmpSelf[1] = false -> line 213!),
		// AND hiRaw has a terminal edge -4 (oldT=3 -> lines 351-353!)!
		int numNonTerm = 2;
		int total = 3;
		short[] raw = new short[(numNonTerm + 1) << 7];
		int[] meta = new int[total + 1];
		meta[2] = (1 << 28); // FLAG_HAS_SELF_LOOP
		long[] selfMasks = new long[(numNonTerm + 1) << 1];
		selfMasks[2 << 1] = ~0x0FL; // stops on 0, 1, 2, 3 -> 4 stops in stopLo -> k=0,1,2,3 (hits line 528!)
		selfMasks[(2 << 1) | 1] = ~0L; // 0 stops in hi
		short[] startTrans = new short[128];
		startTrans['a'] = (short) (4096 + 2); // START_SELF_LOOP_BASE + 2 -> downgraded to 2 (line 254!)

		// Case A: terminal edge e = -4 (oldT = 3) in hiRaw
		short[] hiWithTerm = new short[(numNonTerm + 1) * 2];
		hiWithTerm[2 * 2] = -4; // oldT = 3 -> -(minStateRemap[3] + 1)
		hiWithTerm[2 * 2 + 1] = 2;
		StaticLexerDfaV2Encoder.PreMinNonAscii preTerm = new StaticLexerDfaV2Encoder.PreMinNonAscii(
			new int[] { 128, 256 }, new boolean[] { false, true, true }, hiWithTerm, 2, true);
		int[] remapSkip1 = new int[] { 0, 0, 2, 3 }; // state 1 untouched -> line 213!
		byte[] payloadA = StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, numNonTerm, total,
			false, false, false, -1, 0, 0L, 0L, false, preTerm, remapSkip1, numNonTerm);
		assertNotNull(payloadA);
		assertTrue(startTrans['a'] == 2);

		// Case B: all-zero hiRaw -> buildOptionalEf8Section returns null (line 364!)
		short[] hiAllZero = new short[(numNonTerm + 1) * 2];
		StaticLexerDfaV2Encoder.PreMinNonAscii preZero = new StaticLexerDfaV2Encoder.PreMinNonAscii(
			new int[] { 128, 256 }, new boolean[] { false, false, false }, hiAllZero, 2, true);
		byte[] payloadB = StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, new short[128], numNonTerm, total,
			true, true, true, 1, 8, 1L, 2L, true, preZero, new int[] { 0, 1, 2, 3 }, numNonTerm);
		assertNotNull(payloadB);
	}

	@Test
	public void testStaticLexerMinimizerWorklistAndParserDfaMultiContextTailPaths() {
		// 1) StaticLexerDfaMinimizer: 300-state DFA with many partitions & transitions so symNext doubles (lines 247-249)
		//    and worklist ring buffer wraps (line 231)!
		StringBuilder bigLex = new StringBuilder("lexer grammar MinBig;\n");
		for (int i = 0; i < 45; i++) {
			bigLex.append("K").append(i).append(" : '");
			char c1 = (char) ('a' + (i % 26));
			char c2 = (char) ('a' + ((i / 26) % 26));
			bigLex.append(c1).append(c2);
			for (int j = 0; j < 8; j++) {
				bigLex.append((char) ('a' + ((i * 7 + j * 3) % 26)));
			}
			bigLex.append("' ;\n");
		}
		bigLex.append("ID : [a-z]+ ;\nWS : [ \\t]+ -> skip ;\n");
		List<String> minSegs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(bigLex.toString()));
		assertNotNull(minSegs);

		// 2) StaticParserDfaBuilder & StaticParserDfaClosure:
		//    Grammar with:
		//    - Precedence rule whose recursive call inside parens triggers StarLoopEntryState loopback suppression
		//      (startTransIdx = 1 at StaticParserDfaClosure:342!)
		//    - RuleStopState reached via both empty & non-empty return contexts (hasEmpty = true at lines 271-272, 284!)
		//    - Multi-context SLL conflict where minAlt and alt 2 have DIFFERENT non-empty return contexts on the same state
		//      (StaticParserDfaBuilder lines 534-535, 543-544, 571, 596!)
		String deepCtxG =
			"grammar ParserDeepTail;\n" +
			"start : precWrap multiCtx mixStop EOF ;\n" +
			"precWrap : pExpr ';' ;\n" +
			"pExpr : pExpr '*' pExpr\n" +
			"      | pExpr '+' pExpr\n" +
			"      | pExpr '(' pExpr ')'\n" +
			"      | A\n" +
			"      ;\n" +
			"multiCtx : c1 X | c2 X | c3 Y ;\n" +
			"c1 : sub B | sub C ;\n" +
			"c2 : sub D | sub C ;\n" +
			"c3 : sub E ;\n" +
			"sub : A ;\n" +
			"mixStop : mOpt A | mOpt B ;\n" +
			"mOpt : mInner? ;\n" +
			"mInner : A | mInner A ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; X:'x'; Y:'y';\n";
		ATN pAtn = compileParserAtn(deepCtxG);
		List<String> pSegs = StaticParserDfaBuilder.buildEncodedSegments(pAtn);
		assertNotNull(pSegs);

		// 3) StaticParserDfaBuilder: decision with >256 distinct token classes (compressAndPack line 634 -> null!)
		//    Build a synthetic 2-state decision where 260 distinct tokens map to 260 distinct alts!
		StringBuilder wideG = new StringBuilder("grammar Wide260;\nstart : dec EOF ;\ndec : ");
		for (int i = 0; i < 260; i++) {
			if (i > 0) wideG.append(" | ");
			wideG.append("T0 T").append(i + 1);
		}
		wideG.append(" ;\n");
		for (int i = 0; i <= 260; i++) {
			wideG.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		ATN wideAtn = compileParserAtn(wideG.toString());
		// Non-LL(1) decision on T0 followed by 260 distinct T1..T260 -> 260 distinct columns > MAX_CLASSES=256 -> null!
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(wideAtn));
	}
}
