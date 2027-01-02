/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.tool.ATNSerializationCache;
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
 * Deep behavioral coverage tests for {@link StaticParserDfaBuilder},
 * {@link StaticParserDfaClosure}, {@link StaticLexerDfaV2Encoder}, and
 * {@link StaticLexerDfaBuilder}, exercising widening taint rules, conflict
 * classification, hybrid prefix fallback, precedence filter elimination,
 * non-ASCII EF8/BMP self-loop encoding, {@code DESC_CTRL_RANGE}, and
 * multi-mode lexer fast paths.
 */
public class TestCovCodegenStaticDfaDeep {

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
	public void testParserDfaGuardsValueTypesConflictsWildcardNotSetAndPrecedence() {
		// Null, lexer, empty, and >MAX_SUPPORTED_TOKEN_TYPE guards
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(null));
		ATN lexAtn = compileLexerAtn("lexer grammar LexOnly; A : 'a' ;");
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(lexAtn));

		ATN emptyParserAtn = new ATN(ATNType.PARSER, 10);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(emptyParserAtn));

		ATN tooManyToks = new ATN(ATNType.PARSER, StaticParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE + 1);
		tooManyToks.decisionToState.add(null);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(tooManyToks));

		// EncodedFlatTable equals/hashCode contract
		StaticParserDfaBuilder.EncodedFlatTable t1 = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, false, new byte[] { 0, 1 }, new short[] { -2, -3 }, new short[] { -2, -3, -2, -3 });
		StaticParserDfaBuilder.EncodedFlatTable t2 = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, false, new byte[] { 0, 1 }, new short[] { -2, -3 }, new short[] { -2, -3, -2, -3 });
		StaticParserDfaBuilder.EncodedFlatTable t3 = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, true, new byte[] { 0, 1 }, new short[] { -2, -3 }, new short[] { -2, -3, -2, -3 });
		assertEquals(t1, t1);
		assertEquals(t1, t2);
		assertEquals(t1.hashCode(), t2.hashCode());
		assertNotEquals(t1, t3);
		assertNotEquals(t1, "other");

		// TaintedState equals/hashCode contract
		ATNConfigSet sA = new ATNConfigSet();
		ATNConfigSet sB = new ATNConfigSet();
		StaticParserDfaBuilder.TaintedState ts1 = new StaticParserDfaBuilder.TaintedState(sA, sB, false, false, false);
		StaticParserDfaBuilder.TaintedState ts2 = new StaticParserDfaBuilder.TaintedState(sA, sB, false, false, false);
		StaticParserDfaBuilder.TaintedState ts3 = new StaticParserDfaBuilder.TaintedState(sA, sB, true, true, true);
		assertEquals(ts1, ts1);
		assertEquals(ts1, ts2);
		assertEquals(ts1.hashCode(), ts2.hashCode());
		assertNotEquals(ts1, ts3);
		assertNotEquals(ts1, "other");

		// Rich parser grammar covering:
		// - non-LL(1) exact local conflict (ambiguous alts with identical contexts)
		// - SLL-only conflict dipping into outer context (dipsIntoOuterContext=true)
		// - WILDCARD (.) and NOT_SET (~A) in non-LL(1) decision
		// - non-greedy loop (skipped)
		// - semantic predicate (bails cleanly)
		// - action transition inside non-precedence decision vs inside precedence decision
		// - left-recursive precedence rule with multiple precedence levels + nested parens (loopback suppression + Pass 2 filter)
		// - deep call chain (> MAX_EXACT_DEPTH=4) triggering context widening & taint rules (a) and (b)!
		String parserG =
			"grammar StaticParserRich;\n" +
			"start : localAmb outerAmb wildNot predDec actionDec ngDec deepWrap precExpr EOF ;\n" +
			"localAmb : A B C | A B C | D ;\n" +
			"outerAmb : dipRule C | dipRule D ;\n" +
			"dipRule  : A B | A B ;\n" +
			"wildNot  : A . B | A ~B C ;\n" +
			"predDec  : {true}? A B | A C ;\n" +
			"actionDec : A {} B | A {} C ;\n" +
			"ngDec    : (A | B)*? C ;\n" +
			"deepWrap : d1 B | d1 C | A d1 D ;\n" +
			"d1 : d2 ;\n" +
			"d2 : d3 ;\n" +
			"d3 : d4 ;\n" +
			"d4 : d5 ;\n" +
			"d5 : d6 ;\n" +
			"d6 : A ;\n" +
			"precExpr : precExpr '*' precExpr\n" +
			"         | precExpr '+' precExpr\n" +
			"         | precExpr '?' precExpr ':' precExpr\n" +
			"         | '(' precExpr ')'\n" +
			"         | A\n" +
			"         ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n";
		ATN pAtn = compileParserAtn(parserG);
		List<String> segs = StaticParserDfaBuilder.buildEncodedSegments(pAtn);
		assertNotNull("Expected static parser DFA segments", segs);
		assertFalse(segs.isEmpty());

		// Also test precedence rule containing an action transition (bails in closure case Transition.ACTION when isPrecedence)
		String precActG =
			"grammar PrecAct;\n" +
			"e : e '+' {} e | e '*' e | A ;\n" +
			"A : 'a' ;\n";
		ATN precActAtn = compileParserAtn(precActG);
		StaticParserDfaBuilder.buildEncodedSegments(precActAtn);

		// Deep widened conflict (rule (a) -> EDGE_BAIL) and deep widened unique-alt with no exact winner (rule (b) -> EDGE_BAIL)
		String deepWidenedG =
			"grammar DeepWidened;\n" +
			"s : w1 B | w1 B | C ;\n" +
			"w1 : w2 ; w2 : w3 ; w3 : w4 ; w4 : w5 ; w5 : w6 ; w6 : A | A A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		ATN deepAtn = compileParserAtn(deepWidenedG);
		StaticParserDfaBuilder.buildEncodedSegments(deepAtn);
	}

	@Test
	public void testParserDfaHybridPrefixFallbackAndBudgetExhaustion() {
		// Build a grammar whose decision explodes beyond 64/512 states (k-bounded branching prefix),
		// triggering full DFA overflow -> Hybrid Prefix Table fallback (depth<=4, states<=64)!
		StringBuilder g = new StringBuilder();
		g.append("grammar HugePrefix;\n");
		g.append("start : dec EOF ;\n");
		// Two alternatives that both accept an arbitrary sequence of 12 tokens before diverging at the end:
		// Subset construction over pairs tracks exponential combinations -> overflows 512 states quickly
		// while depth<=4 hybrid prefix resolves short disambiguators (X0 vs X1).
		g.append("dec : X0 | pseq A | pseq B ;\n");
		g.append("pseq : (T0 | T1 | T2 | T3 | T4 | T5 | T6 | T7) pseq | C ;\n");
		g.append("A : 'a'; B : 'b'; C : 'c'; X0 : 'x';\n");
		for (int i = 0; i < 8; i++) {
			g.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		ATN atn = compileParserAtn(g.toString());
		// Direct call with tight state cap and tight WorkBudget to exercise budget.exhausted & requireCoverage paths
		DecisionState ds = null;
		for (DecisionState cand : atn.decisionToState) {
			if (cand != null && cand.getNumberOfTransitions() == 3) {
				ds = cand;
				break;
			}
		}
		assertNotNull(ds);
		int alphaLen = atn.maxTokenType + 2;
		StaticParserDfaBuilder.WorkBudget okBudget = new StaticParserDfaBuilder.WorkBudget();
		StaticParserDfaBuilder.TaintedState s0 = StaticParserDfaClosure.computeStartState(
			atn, ds, false, 0, ds.ruleIndex, okBudget);
		assertNotNull(s0);

		// Tight maxStates=2 with requireCoverage=false -> returns null (overflow)
		StaticParserDfaBuilder.WorkBudget b1 = new StaticParserDfaBuilder.WorkBudget();
		StaticParserDfaBuilder.EncodedFlatTable overflow = StaticParserDfaBuilder.buildFromStartState(
			atn, s0, alphaLen, 2, 10, false, 0, ds.ruleIndex, false, b1);
		assertNull(overflow);

		// Tight maxStates=2, maxDepth=2 with requireCoverage=true -> hybrid prefix succeeds because X0 accepts at start!
		StaticParserDfaBuilder.WorkBudget b2 = new StaticParserDfaBuilder.WorkBudget();
		StaticParserDfaBuilder.EncodedFlatTable prefix = StaticParserDfaBuilder.buildFromStartState(
			atn, s0, alphaLen, 2, 2, false, 0, ds.ruleIndex, true, b2);
		assertNotNull("Expected hybrid prefix table with start coverage >= 10%", prefix);

		// Exhausted work budget on non-coverage and coverage modes
		StaticParserDfaBuilder.WorkBudget exhausted1 = new StaticParserDfaBuilder.WorkBudget();
		exhausted1.visits = StaticParserDfaClosure.VISIT_BUDGET;
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			atn, s0, alphaLen, 64, 4, false, 0, ds.ruleIndex, false, exhausted1));
		assertTrue(exhausted1.exhausted);

		StaticParserDfaBuilder.WorkBudget exhausted2 = new StaticParserDfaBuilder.WorkBudget();
		exhausted2.visits = StaticParserDfaClosure.VISIT_BUDGET;
		assertNull(StaticParserDfaBuilder.buildFromStartState(
			atn, s0, alphaLen, 64, 4, false, 0, ds.ruleIndex, true, exhausted2));

		// Also run top-level buildEncodedSegments on the grammar
		StaticParserDfaBuilder.buildEncodedSegments(atn);
	}

	@Test
	public void testLexerDfaV2NonAsciiEf8CtrlRangeMultiModeAndFastSkipHidden() {
		// 1) Rich lexer grammar with:
		// - BMP non-ASCII self-loop string literal (~["\\\r\n]*) -> EF2 DESC_NON_ASCII + DESC_STOPS_ON_CRLF
		// - Control-range exclusion (~[\u0000-\u001f"\\]+) -> NG3 DESC_CTRL_RANGE (stopCount > 4)
		// - Control-range-only exclusion (~[\u0000-\u001f]+) -> remCount==0 && runLen>=2 adjustment
		// - Direct non-ASCII EF8 minterm transitions (Latin-1, Greek, CJK, supplementary plane)
		// - Line comment (~[\r\n]*) and block comment with CR/LF self-loop
		// - Fast skip space/tab-only AND separate mode with hidden channel + CR-free + KIND_SLOW (pushMode, more, type, pred)
		String lexG =
			"lexer grammar RichV2Lex;\n" +
			"STR      : '\"' (~[\"\\\\\\r\\n] | '\\\\' .)* '\"' ;\n" +
			"CTRL_STR : '\\'' (~[\\u0000-\\u001f'\\\\])* '\\'' ;\n" +
			"PRINT_RUN: (~[\\u0000-\\u001f])+ ;\n" +
			"LATIN_ID : [a-zA-Z\\u00C0-\\u00FF\\u0370-\\u03FF\\u4E00-\\u4E20]+ ;\n" +
			"SUPP_ID  : '\\u{10000}'..'\\u{100FF}'+ ;\n" +
			"LINE_CMT : '//' ~[\\r\\n]* -> channel(HIDDEN) ;\n" +
			"BLK_CMT  : '/*' .*? '*/' -> skip ;\n" +
			"ENTER_M  : '{{' -> pushMode(INNER) ;\n" +
			"WS       : [ \\t]+ -> skip ;\n" +
			"NL       : [\\r\\n]+ -> channel(HIDDEN) ;\n" +
			"mode INNER;\n" +
			"IN_PRED  : {true}? 'p' ;\n" +
			"IN_MORE  : 'm' -> more ;\n" +
			"IN_TYPE  : 't' -> type(LATIN_ID) ;\n" +
			"IN_EXIT  : '}}' -> popMode ;\n" +
			"IN_WS    : [ \\t]+ -> channel(HIDDEN) ;\n" +
			"IN_ID    : [a-z]+ ;\n";
		ATN lexAtn = compileLexerAtn(lexG);
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(lexAtn);
		assertNotNull("Expected static lexer v2 segments", segs);
		assertFalse(segs.isEmpty());

		// 2) Lexer grammar with >128 distinct non-ASCII minterms so emitEf8=false while bmpSelfLoop still runs!
		StringBuilder manyMinterms = new StringBuilder();
		manyMinterms.append("lexer grammar ManyNonAscii;\n");
		manyMinterms.append("LINE : '//' ~[\\r\\n]* ;\n");
		for (int i = 0; i < 70; i++) {
			int cp = 0x0100 + i * 3;
			manyMinterms.append("U").append(i).append(" : '\\u")
				.append(String.format("%04X", Integer.valueOf(cp))).append("' ;\n");
		}
		manyMinterms.append("WS : [ \\t]+ -> skip ;\n");
		ATN manyAtn = compileLexerAtn(manyMinterms.toString());
		List<String> manySegs = StaticLexerDfaBuilder.buildEncodedSegments(manyAtn);
		assertNotNull("Expected static lexer v2 segments when numMinterms > 128", manySegs);
		assertFalse(manySegs.isEmpty());

		// 3) Pure ASCII-only lexer (nonAsciiAllErr=true for every state -> prepareNonAscii fast return!)
		String asciiOnly =
			"lexer grammar AsciiOnly;\n" +
			"ID : [a-z]+ ;\n" +
			"NUM : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ATN asciiAtn = compileLexerAtn(asciiOnly);
		List<String> asciiSegs = StaticLexerDfaBuilder.buildEncodedSegments(asciiAtn);
		assertNotNull(asciiSegs);

		// 4) Non-ASCII character that transitions to a non-ASCII-only target (tidObj == null -> EDGE_MISS)
		//    and a non-ASCII character reaching a terminal state (tid > numNonTerm -> -(tid+1))
		String nonAsciiTarget =
			"lexer grammar NonAsciiEdgeCases;\n" +
			"TWO_HI : '\\u00E9' '\\u00EA' ;\n" +
			"ONE_HI : 'a' '\\u00EB' ;\n" +
			"ONLY_HI : '\\u00EC' ;\n" +
			"WS : [ ]+ -> skip ;\n";
		ATN natAtn = compileLexerAtn(nonAsciiTarget);
		List<String> natSegs = StaticLexerDfaBuilder.buildEncodedSegments(natAtn);
		assertNotNull(natSegs);
	}

	@Test
	public void testStaticParserClosurePrecedenceAndBuilderDeepEdges() throws Exception {
		ATN pAtn = compileParserAtn(
			"grammar SpEdges;\n" +
			"start : amb1 | amb2 | c1 | c2 ;\n" +
			"amb1 : A B | A B ;\n" +
			"amb2 : A C | A D ;\n" +
			"c1 : sub C ; c2 : sub D ; sub : A B | A B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n");

		// 1. EncodedFlatTable.hashCode with hasSllConflicts = true & TaintedState.equals per-field diffs
		StaticParserDfaBuilder.EncodedFlatTable sllTbl = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, true, new byte[]{0, 1}, new short[]{-2, -3}, new short[]{-2, -3, -2, -3});
		assertTrue(sllTbl.hashCode() != 0);

		org.antlr.v4.runtime.atn.ATNState st0 = pAtn.states.get(0);
		org.antlr.v4.runtime.atn.ATNState st1 = pAtn.states.get(1);
		ATNConfigSet ex1 = new ATNConfigSet();
		ex1.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		ATNConfigSet ex2 = new ATNConfigSet();
		ex2.add(org.antlr.v4.runtime.atn.ATNConfig.create(st1, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		ATNConfigSet wi1 = new ATNConfigSet();
		ATNConfigSet wi2 = new ATNConfigSet();
		wi2.add(org.antlr.v4.runtime.atn.ATNConfig.create(st1, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState baseTs = new StaticParserDfaBuilder.TaintedState(ex1, wi1, false, false, false);
		assertNotEquals(baseTs, new StaticParserDfaBuilder.TaintedState(ex1, wi1, true, false, false));
		assertNotEquals(baseTs, new StaticParserDfaBuilder.TaintedState(ex1, wi1, false, true, false));
		assertNotEquals(baseTs, new StaticParserDfaBuilder.TaintedState(ex1, wi1, false, false, true));
		assertNotEquals(baseTs, new StaticParserDfaBuilder.TaintedState(ex2, wi1, false, false, false));
		assertNotEquals(baseTs, new StaticParserDfaBuilder.TaintedState(ex1, wi2, false, false, false));
		// Forced hash collision with differing flags/configs to exercise every && term in TaintedState.equals
		StaticParserDfaBuilder.TaintedState colTs = new StaticParserDfaBuilder.TaintedState(ex2, wi2, false, false, false);
		org.antlr.v4.codegen.CodegenTestSupport.setField(colTs, "hash", Integer.valueOf(baseTs.hash));
		assertNotEquals(baseTs, colTs);
		StaticParserDfaBuilder.TaintedState colTsW = new StaticParserDfaBuilder.TaintedState(ex1, wi2, false, false, false);
		org.antlr.v4.codegen.CodegenTestSupport.setField(colTsW, "hash", Integer.valueOf(baseTs.hash));
		assertNotEquals(baseTs, colTsW);
		StaticParserDfaBuilder.TaintedState colTsF = new StaticParserDfaBuilder.TaintedState(ex1, wi1, true, false, false);
		org.antlr.v4.codegen.CodegenTestSupport.setField(colTsF, "hash", Integer.valueOf(baseTs.hash));
		assertNotEquals(baseTs, colTsF);

		// 2. StaticParserDfaBuilder: negative maxTokenType, classifyState edges (hasPredicates, card==0, minAlt>MAX_DIRECT_ALT,
		//    widened with mixed exact alts), classifyConflict empty minCtx, verifyOtherAltsSubsumed EMPTY_FULL/EMPTY_LOCAL,
		//    and compressAndPack colHash collision!
		ATN negTokAtn = new ATN(ATNType.PARSER, -1);
		negTokAtn.decisionToState.add(new org.antlr.v4.runtime.atn.BasicBlockStartState());
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(negTokAtn));

		org.antlr.v4.runtime.atn.PredictionContextCache pcc = new org.antlr.v4.runtime.atn.PredictionContextCache();
		Class<?>[] clsSig = new Class<?>[]{StaticParserDfaBuilder.TaintedState.class, org.antlr.v4.runtime.atn.PredictionContextCache.class};
		// hasPredicates == true -> EDGE_BAIL (-1)
		assertEquals((short) -1, ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(ex1, wi1, true, false, false), pcc)).shortValue());
		// card == 0 -> EDGE_BAIL (-1)
		assertEquals((short) -1, ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(new ATNConfigSet(), new ATNConfigSet(), false, false, false), pcc)).shortValue());
		// minAlt > MAX_DIRECT_ALT (20000) -> EDGE_BAIL (-1)
		ATNConfigSet bigAlt = new ATNConfigSet();
		bigAlt.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 20000, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		assertEquals((short) -1, ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(bigAlt, new ATNConfigSet(), false, false, false), pcc)).shortValue());
		// classifyConflict with empty minCtxByState -> CONFLICT_NONE (0)
		java.util.BitSet allAlts = new java.util.BitSet();
		allAlts.set(1);
		allAlts.set(2);
		assertEquals(0, ((Integer) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyConflict",
			new Class<?>[]{StaticParserDfaBuilder.TaintedState.class, java.util.BitSet.class, int.class,
				org.antlr.v4.runtime.atn.PredictionContextCache.class},
			new StaticParserDfaBuilder.TaintedState(wi2, new ATNConfigSet(), false, false, false),
			allAlts, Integer.valueOf(1), pcc)).intValue());

		// verifyOtherAltsSubsumed: minCtx == EMPTY_FULL vs cCtx == EMPTY_LOCAL vs joined != minCtx
		org.antlr.v4.runtime.atn.PredictionContext ctxA =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.appendContext(5, pcc);
		org.antlr.v4.runtime.atn.PredictionContext ctxB =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL.appendContext(6, pcc);
		ATNConfigSet subSet1 = new ATNConfigSet();
		subSet1.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL));
		subSet1.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 2, ctxA));
		assertEquals((short) 0, ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(subSet1, new ATNConfigSet(), false, false, false), pcc)).shortValue());

		ATNConfigSet subSet2 = new ATNConfigSet();
		subSet2.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, ctxA));
		subSet2.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		assertEquals((short) 0, ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(subSet2, new ATNConfigSet(), false, false, false), pcc)).shortValue());

		// minCtx = join(ctxA, ctxB), alt 2 has ctxA -> subsumed (joined.equals(minCtx)), but minCtx != altCtx -> CONFLICT_SLL
		ATNConfigSet subSet3 = new ATNConfigSet();
		subSet3.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, ctxA));
		subSet3.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, ctxB));
		subSet3.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 2, ctxA));
		short sllRes = ((Short) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaBuilder.class, "classifyState", clsSig,
			new StaticParserDfaBuilder.TaintedState(subSet3, new ATNConfigSet(), false, false, false), pcc)).shortValue();
		assertTrue("Expected SLL conflict encoding (< -16384), got " + sllRes, sllRes < -16384);

		// compressAndPack colHash collision: 2 nodes, sym 0 = [-1, 1] -> 31*(31-1)+1 = 931; sym 1 = [0, -30] -> 31*31-30 = 931!
		StaticParserDfaBuilder.BuildNode bn0 = new StaticParserDfaBuilder.BuildNode(1, 0, baseTs, 3);
		StaticParserDfaBuilder.BuildNode bn1 = new StaticParserDfaBuilder.BuildNode(2, 1, baseTs, 3);
		bn0.edges[0] = -1; bn1.edges[0] = 1;
		bn0.edges[1] = 0;  bn1.edges[1] = -30;
		bn0.edges[2] = -2; bn1.edges[2] = -2;
		StaticParserDfaBuilder.EncodedFlatTable packedCol = (StaticParserDfaBuilder.EncodedFlatTable)
			org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
				StaticParserDfaBuilder.class, "compressAndPack",
				new Class<?>[]{List.class, int.class, boolean.class},
				Arrays.asList(bn0, bn1), Integer.valueOf(3), Boolean.FALSE);
		assertNotNull(packedCol);
		assertNotEquals(packedCol.tokenClass[0], packedCol.tokenClass[1]);

		// 3. StaticParserDfaClosure.VisitKey.equals all field branches & applyPrecedenceFilter ctx mismatch
		Class<?> vkCls = Class.forName("org.antlr.v4.codegen.staticdfa.StaticParserDfaClosure$VisitKey");
		Class<?>[] vkSig = new Class<?>[]{org.antlr.v4.runtime.atn.ATNConfig.class, int.class, boolean.class, boolean.class, boolean.class};
		org.antlr.v4.runtime.atn.ATNConfig cfg1 = org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, ctxA);
		org.antlr.v4.runtime.atn.ATNConfig cfg2 = org.antlr.v4.runtime.atn.ATNConfig.create(st1, 1, ctxA);
		Object vk0 = org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg1, Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
		assertEquals(vk0, vk0);
		assertNotEquals(vk0, "not-a-key");
		int h0 = vk0.hashCode();
		Object[] diffs = {
			org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg1, Integer.valueOf(1), Boolean.FALSE, Boolean.FALSE, Boolean.FALSE),
			org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg1, Integer.valueOf(0), Boolean.TRUE, Boolean.FALSE, Boolean.FALSE),
			org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg1, Integer.valueOf(0), Boolean.FALSE, Boolean.TRUE, Boolean.FALSE),
			org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg1, Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE, Boolean.TRUE),
			org.antlr.v4.codegen.CodegenTestSupport.newInstance(vkCls, vkSig, cfg2, Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE, Boolean.FALSE)
		};
		for (Object d : diffs) {
			assertNotEquals(vk0, d);
			org.antlr.v4.codegen.CodegenTestSupport.setField(d, "hash", Integer.valueOf(h0));
			assertNotEquals(vk0, d);
		}

		// applyPrecedenceFilter: alt 1 and alt 2 on same state with different contexts -> alt 2 preserved!
		ATNConfigSet pfIn = new ATNConfigSet();
		pfIn.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 1, ctxA));
		pfIn.add(org.antlr.v4.runtime.atn.ATNConfig.create(st0, 2, ctxB));
		ATNConfigSet pfOut = (ATNConfigSet) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticParserDfaClosure.class, "applyPrecedenceFilter", new Class<?>[]{ATNConfigSet.class}, pfIn);
		assertEquals(2, pfOut.size());

		// 4. StaticPrecedenceDfaBuilder:
		//    - >64 cutoffs rejected (L80)
		//    - custom isEpsilon() non-EPSILON transition rejected (L175-176)
		//    - widened s0 -> bucketToTable[b] = 0 (L117-119)
		//    - 64 distinct cutoffs -> 65 unique buckets -> bucket 64 hits uniqueTables.size() >= MAX_CUTOFFS (L132-134)!
		org.antlr.v4.runtime.atn.StarLoopEntryState tooManyCutoffs = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		tooManyCutoffs.precedenceRuleDecision = true;
		for (int c = 1; c <= 65; c++) {
			org.antlr.v4.runtime.atn.BasicState bs = new org.antlr.v4.runtime.atn.BasicState();
			tooManyCutoffs.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(bs, c));
		}
		assertNull(StaticPrecedenceDfaBuilder.buildPrecedenceDecision(pAtn, tooManyCutoffs, 10));

		org.antlr.v4.runtime.atn.StarLoopEntryState weirdEps = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		weirdEps.precedenceRuleDecision = true;
		weirdEps.addTransition(new org.antlr.v4.runtime.atn.Transition(new org.antlr.v4.runtime.atn.BasicState()) {
			@Override public int getSerializationType() { return org.antlr.v4.runtime.atn.Transition.ATOM; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		assertNull(StaticPrecedenceDfaBuilder.buildPrecedenceDecision(pAtn, weirdEps, 10));

		// Build synthetic ATN with 64 cutoffs (1..64) where every cutoff bucket produces a distinct table -> 65th bucket capped!
		ATN cap64Atn = new ATN(ATNType.PARSER, 70);
		org.antlr.v4.runtime.atn.RuleStartState rStart = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.RuleStopState rStop = new org.antlr.v4.runtime.atn.RuleStopState();
		rStart.stopState = rStop;
		rStart.ruleIndex = 0;
		rStop.ruleIndex = 0;
		cap64Atn.addState(rStart);
		cap64Atn.addState(rStop);
		org.antlr.v4.runtime.atn.StarLoopEntryState sle64 = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		sle64.precedenceRuleDecision = true;
		sle64.ruleIndex = 0;
		cap64Atn.addState(sle64);
		org.antlr.v4.runtime.atn.BasicState alt1Hub = new org.antlr.v4.runtime.atn.BasicState();
		alt1Hub.ruleIndex = 0;
		cap64Atn.addState(alt1Hub);
		org.antlr.v4.runtime.atn.BasicState alt2End = new org.antlr.v4.runtime.atn.BasicState();
		alt2End.ruleIndex = 0;
		cap64Atn.addState(alt2End);
		sle64.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(alt1Hub));
		sle64.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(alt2End));
		// alt 2 accepts token 66 (so even bucket 0 where no prec satisfies has an accept cell on tok 66!)
		org.antlr.v4.runtime.atn.BasicState alt2After = new org.antlr.v4.runtime.atn.BasicState();
		alt2After.ruleIndex = 0;
		cap64Atn.addState(alt2After);
		alt2End.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(alt2After, 66));
		for (int c = 1; c <= 64; c++) {
			org.antlr.v4.runtime.atn.BasicState pTarget = new org.antlr.v4.runtime.atn.BasicState();
			org.antlr.v4.runtime.atn.BasicState afterTok = new org.antlr.v4.runtime.atn.BasicState();
			pTarget.ruleIndex = 0;
			afterTok.ruleIndex = 0;
			cap64Atn.addState(pTarget);
			cap64Atn.addState(afterTok);
			alt1Hub.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(pTarget, c));
			pTarget.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(afterTok, c));
		}
		cap64Atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[]{rStart};
		cap64Atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[]{rStop};
		StaticPrecedenceDfaBuilder.EncodedPrecedenceEntry capEntry =
			StaticPrecedenceDfaBuilder.buildPrecedenceDecision(cap64Atn, sle64, 72);
		assertNotNull(capEntry);
		assertEquals(64, capEntry.tables.size());
		assertEquals(0, capEntry.bucketToTable[64]);

		// Precedence bucket whose start state fails computeStartState (returns null due to deep rule-call widening)
		ATN widePrecAtn = compileParserAtn(
			"grammar WidePrec;\n" +
			"e : e '+' e | e '-' e | A ;\n" +
			"r1 : r2 ; r2 : r3 ; r3 : r4 ; r4 : r5 ; r5 : r6 ; r6 : A ;\n" +
			"A : 'a' ;\n");
		// Connect a synthetic StarLoopEntryState -> PrecedencePredicateTransition(1) -> RuleTransition chain of depth 6
		org.antlr.v4.runtime.atn.StarLoopEntryState wideSle = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		wideSle.precedenceRuleDecision = true;
		wideSle.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BasicState p1 = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.BasicState follow1 = new org.antlr.v4.runtime.atn.BasicState();
		wideSle.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(p1, 1));
		// Use existing RuleStartState of r1 (index 1), which chains r1->r2->r3->r4->r5->r6 (> MAX_EXACT_DEPTH=4)!
		p1.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(widePrecAtn.ruleToStartState[1], 1, 0, follow1));
		assertNull(StaticPrecedenceDfaBuilder.buildPrecedenceDecision(widePrecAtn, wideSle, widePrecAtn.maxTokenType + 2));
	}
}
