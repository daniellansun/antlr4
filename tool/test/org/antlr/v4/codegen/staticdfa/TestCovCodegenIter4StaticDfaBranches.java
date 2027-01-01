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
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-4 branch-completion sweep for {@link StaticLexerDfaBuilder},
 * {@link StaticLexerDfaV2Encoder}, {@link StaticParserDfaBuilder}, and
 * {@link StaticParserDfaClosure}.
 */
public class TestCovCodegenIter4StaticDfaBranches {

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
	public void testStaticLexerModeStateCapNullLexerActionsAndNonAsciiSkip() {
		// 1) Non-keyword tokens with digits/symbols so LexerKeywordTable cannot absorb them,
		//    forcing stateList.size() >= MAX_MODE_STATES (2048) -> hits StaticLexerDfaBuilder lines 208-209!
		StringBuilder hugeNonKw = new StringBuilder("lexer grammar HugeNonKw;\n");
		for (int k = 0; k < 25; k++) {
			hugeNonKw.append("P").append(k).append(" : '").append((char) ('a' + k)).append("0");
			for (int j = 0; j < 92; j++) {
				hugeNonKw.append((char) ('0' + ((k + j) % 10)));
			}
			hugeNonKw.append("' ;\n");
		}
		hugeNonKw.append("WS : [ \\t]+ -> skip ;\n");
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(hugeNonKw.toString()));
		assertNotNull(segs);
		assertFalse(segs.isEmpty());

		// 2) ATN with ActionTransition when atn.lexerActions == null -> hits StaticLexerDfaBuilder lines 493-494!
		ATN actLex = compileLexerAtn(
			"lexer grammar NullLexActs;\n" +
			"A : 'a' -> skip ;\n" +
			"B : 'b' ;\n");
		LexerAction[] savedActs = actLex.lexerActions;
		try {
			actLex.lexerActions = null;
			assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(actLex));
		}
		finally {
			actLex.lexerActions = savedActs;
		}

		// 3) StaticLexerDfaV2Encoder lines 121 (!emitEf8 && !inBmp break!) & 467 (iv.b < 128 continue!):
		//    >128 non-ASCII minterms including supplementary code points > 0xFFFF AND ASCII range transitions!
		StringBuilder manyWithSupp = new StringBuilder("lexer grammar ManyWithSupp;\n");
		manyWithSupp.append("ASCII_ID : [a-z]+ ;\n");
		manyWithSupp.append("LINE : '//' ~[\\r\\n]* ;\n");
		for (int i = 0; i < 70; i++) {
			int cp = 0x0100 + i * 3;
			manyWithSupp.append("U").append(i).append(" : '\\u")
				.append(String.format("%04X", Integer.valueOf(cp))).append("' ;\n");
		}
		manyWithSupp.append("SUPP : '\\u{10000}'..'\\u{10010}' ;\n");
		manyWithSupp.append("WS : [ \\t]+ -> skip ;\n");
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(manyWithSupp.toString())));
	}

	@Test
	public void testStaticParserValueObjectEqualityBranchesAndMixedContexts() {
		// 1) Exhaustive field-by-field EncodedFlatTable.equals & TaintedState.equals branches (lines 107, 156!)
		byte[] tc1 = new byte[] { 0, 1 };
		byte[] tc2 = new byte[] { 1, 0 };
		short[] st1 = new short[] { -2, -3 };
		short[] st2 = new short[] { -3, -2 };
		short[] tr1 = new short[] { -2, -3, -2, -3 };
		short[] tr2 = new short[] { -2, -2, -2, -3 };
		StaticParserDfaBuilder.EncodedFlatTable base =
			new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 1, false, tc1, st1, tr1);
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(3, 2, 1, false, tc1, st1, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 3, 1, false, tc1, st1, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 2, false, tc1, st1, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 1, true, tc1, st1, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 1, false, tc2, st1, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 1, false, tc1, st2, tr1));
		assertNotEquals(base, new StaticParserDfaBuilder.EncodedFlatTable(2, 2, 1, false, tc1, st1, tr2));

		ATNConfigSet s0 = new ATNConfigSet();
		ATNConfigSet s1 = new ATNConfigSet();
		BasicState bs = new BasicState();
		bs.stateNumber = 1;
		s1.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState tBase =
			new StaticParserDfaBuilder.TaintedState(s0, s0, false, false, false);
		assertNotEquals(tBase, new StaticParserDfaBuilder.TaintedState(s0, s0, true, false, false));
		assertNotEquals(tBase, new StaticParserDfaBuilder.TaintedState(s0, s0, false, true, false));
		assertNotEquals(tBase, new StaticParserDfaBuilder.TaintedState(s0, s0, false, false, true));
		assertNotEquals(tBase, new StaticParserDfaBuilder.TaintedState(s1, s0, false, false, false));
		assertNotEquals(tBase, new StaticParserDfaBuilder.TaintedState(s0, s1, false, false, false));

		// 2) StaticParserDfaBuilder decisionToState containing null entry (line 218) + multi-alt conflicts
		ATN pAtn = compileParserAtn(
			"grammar NullDecSlot;\n" +
			"start : amb EOF ;\n" +
			"amb : A B | A C | D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n");
		pAtn.decisionToState.add(null);
		List<String> segs = StaticParserDfaBuilder.buildEncodedSegments(pAtn);
		assertNotNull(segs);
		assertFalse(segs.isEmpty());

		// 3) StaticParserDfaClosure: StarLoopEntryState precedence loopback suppression (line 342!)
		//    Occurs when a left-recursive rule calls itself from inside a recursive alt (e.g. e '+' e),
		//    so the inner e's StarLoopEntryState sees a return state in precedenceLoopbackStates!
		ATN loopBackAtn = compileParserAtn(
			"grammar PrecLoopBack;\n" +
			"start : dec EOF ;\n" +
			"dec : e ';' | e ',' ;\n" +
			"e : e '+' e | e '*' e | A ;\n" +
			"A : 'a' ;\n");
		List<String> lbSegs = StaticParserDfaBuilder.buildEncodedSegments(loopBackAtn);
		assertNotNull(lbSegs);
		assertFalse(lbSegs.isEmpty());

		// 4) StaticParserDfaBuilder: exact local vs SLL conflict where alt 1 & alt 2 reach the SAME
		//    rule state via DIFFERENT caller return contexts (hitting collectMinAltConfigs join line 571,
		//    joinedByStateAlt join lines 534-535, and minCtx != altCtx -> CONFLICT_SLL lines 543-544!)
		ATN joinConflictAtn = compileParserAtn(
			"grammar JoinConflict;\n" +
			"start : top EOF ;\n" +
			"top : (p1 | p2) X | (p1 | p3) X | Y ;\n" +
			"p1 : mid A ;\n" +
			"p2 : mid B ;\n" +
			"p3 : mid C ;\n" +
			"mid : Z ;\n" +
			"A:'a'; B:'b'; C:'c'; X:'x'; Y:'y'; Z:'z';\n");
		List<String> jcSegs = StaticParserDfaBuilder.buildEncodedSegments(joinConflictAtn);
		assertNotNull(jcSegs);
		assertFalse(jcSegs.isEmpty());

		// 5) StaticPrecedenceDfaBuilder tail paths:
		//    - empty cutoffSet (StarLoopEntryState with no PrecedencePredicateTransition -> lines 80-81!)
		//    - precedence rule containing a semantic predicate on one alt (lines 117-119, 176!)
		StarLoopEntryState emptyPrecStar = new StarLoopEntryState();
		emptyPrecStar.precedenceRuleDecision = true;
		emptyPrecStar.stateNumber = 0;
		ATN emptyPrecAtn = new ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 4);
		emptyPrecAtn.states.add(emptyPrecStar);
		assertTrue(StaticPrecedenceDfaBuilder.buildPrecedenceDecision(emptyPrecAtn, emptyPrecStar, 6) == null);

		ATN predPrecAtn = compileParserAtn(
			"grammar PredPrec;\n" +
			"start : e EOF ;\n" +
			"e : e '*' {true}? e | e '+' e | A ;\n" +
			"A : 'a' ;\n");
		StaticParserDfaBuilder.buildEncodedSegments(predPrecAtn);
	}
}
