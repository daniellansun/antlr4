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
}
