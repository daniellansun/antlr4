/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.DecisionState;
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
 * Targeted Iteration-3 coverage tests for remaining edge branches in
 * {@link StaticLexerDfaBuilder}, {@link StaticLexerDfaV2Encoder},
 * {@link StaticParserDfaBuilder}, and {@link StaticParserDfaClosure}.
 */
public class TestCovCodegenStaticDfaIter3 {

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
	public void testStaticLexerDfaBuilderStartAcceptModeOverflowActionsChannelsAndFastConflicts() {
		// 1) Start state accepts empty string (s0Meta != KIND_NONE) -> returns null for that mode;
		//    second mode is valid so modePayloads[0]==null and modePayloads[1]!=null!
		String multiNullMode =
			"lexer grammar StartAcceptMulti;\n" +
			"OPT : 'a'? ;\n" +
			"mode GOOD;\n" +
			"G_ID : [a-z]+ ;\n" +
			"G_NL : '\\n' ;\n" +
			"G_WS : [ \\t]+ -> skip ;\n";
		List<String> multiSegs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(multiNullMode));
		assertNotNull("Second valid mode must still emit static lexer segments", multiSegs);
		assertFalse(multiSegs.isEmpty());

		// 2) Single mode where start state accepts -> entire buildEncodedSegments returns null!
		String onlyAccept = "lexer grammar OnlyStartAccept;\nOPT : 'a'? ;\n";
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(onlyAccept)));

		// 3) Conflicting fast-skip states (skipState = -1), conflicting fast-hidden states (hiddenState = -1),
		//    channel > 3 (ch=5), channel > META_CHANNEL_MASK (ch=300), multi-action executor (KIND_SLOW),
		//    recursive fragment (ctx.hasEmpty() in closure), and embedded custom lexer action (budget.escaped)!
		String edgeLex =
			"lexer grammar LexBuilderEdges;\n" +
			"WS1      : ' '+ -> skip ;\n" +
			"WS2      : '\\t'+ -> skip ;\n" +
			"H1       : '!' '!'* -> channel(HIDDEN) ;\n" +
			"H2       : '?' '?'* -> channel(HIDDEN) ;\n" +
			"H_CH5    : '@' '@'* -> channel(5) ;\n" +
			"H_CH300  : '#' '#'* -> channel(300) ;\n" +
			"MULTI_AC : '$' -> type(ID), channel(HIDDEN) ;\n" +
			"CUST_ACT : '%' { int k = 1; } ;\n" +
			"REC_TOK  : REC_FRAG ;\n" +
			"NL       : '\\n' ;\n" +
			"ID       : [a-z]+ ;\n" +
			"fragment REC_FRAG : 'z' REC_FRAG? ;\n";
		List<String> edgeSegs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(edgeLex));
		assertNotNull(edgeSegs);
		assertFalse(edgeSegs.isEmpty());

		// 4) Mode exceeding MAX_MODE_STATES (2048): 24 distinct 95-char keywords -> ~2280 states > 2048 -> EDGE_MISS!
		StringBuilder hugeMode = new StringBuilder("lexer grammar HugeModeStates;\n");
		for (int k = 0; k < 24; k++) {
			char lead = (char) ('a' + k);
			hugeMode.append("KW").append(k).append(" : '").append(lead);
			for (int j = 0; j < 94; j++) {
				hugeMode.append((char) ('a' + ((k + j) % 26)));
			}
			hugeMode.append("' ;\n");
		}
		hugeMode.append("WS : [ \\t]+ -> skip ;\n");
		List<String> hugeSegs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(hugeMode.toString()));
		assertNotNull(hugeSegs);
		assertFalse(hugeSegs.isEmpty());
	}

	@Test
	public void testStaticLexerDfaV2EncoderExclusionStopShapesAndNonAsciiTerminalOrEscape() {
		// Exercises every branch of StaticLexerDfaV2Encoder.extractExclusionStops & prepareNonAscii & EF8:
		// - stopCount == 0 (all 128 ASCII self-loop: [\u0000-\u007f]+) -> returns 0L
		// - stopCount > 4 with runLen == 0 (stops not starting at 0, e.g. ~['a'..'z']+) -> returns 0L
		// - stopCount > 4 with remCount > 4 (control 0..31 + 6 extra stops 'a'..'f') -> returns 0L
		// - 4 stops all in low 0..63 (~['0''1''2''3']+) -> hits k=0,1,2,3 in stopLo loop!
		// - 4 stops all in high 64..127 (~['A''B''C''D']+) -> hits k=0,1,2,3 in stopHi loop!
		// - Non-ASCII edge hitting budget.escaped via lexer predicate ({true}?) -> edge = -1
		// - Non-ASCII edge reaching terminal state (tid > numNonTerm -> e <= -2 in buildOptionalEf8Section)!
		String v2EdgeLex =
			"lexer grammar V2EncoderEdges;\n" +
			"ALL_ASCII : '1' [\\u0000-\\u007f]+ ;\n" +
			"NO_CTRL_6 : '2' ~[a-z]+ ;\n" +
			"CTRL_PLUS : '3' ~[\\u0000-\\u001fa-f]+ ;\n" +
			"FOUR_LO   : '4' ~['0''1''2''3']+ ;\n" +
			"FOUR_HI   : '5' ~['A''B''C''D']+ ;\n" +
			"HI_PRED   : '6' '\\u00E9' {true}? 'x' ;\n" +
			"HI_TERM   : '7' '\\u00EA' ;\n" +
			"WS        : [ \\t]+ -> skip ;\n";
		List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(compileLexerAtn(v2EdgeLex));
		assertNotNull(segs);
		assertFalse(segs.isEmpty());
	}

	@Test
	public void testStaticParserDfaBuilderMultiContextConflictsAndLowCoverageRejection() {
		// 1) Multi-context conflict (same non-stop state reached with two distinct return contexts on both
		//    minAlt and alt 2 -> exercises collectMinAltConfigs contextCache.join, classifyConflict joinedByStateAlt
		//    join + context mismatch returning CONFLICT_SLL, and verifyOtherAltsSubsumed non-subsumption)!
		String multiCtxG =
			"grammar MultiCtxConflict;\n" +
			"start : amb EOF ;\n" +
			"amb : wrapA B\n" +
			"    | wrapB B\n" +
			"    | wrapA C\n" +
			"    | D\n" +
			"    ;\n" +
			"wrapA : inner X | inner Y ;\n" +
			"wrapB : inner X | inner Z ;\n" +
			"inner : A ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; X:'x'; Y:'y'; Z:'z';\n";
		ATN multiAtn = compileParserAtn(multiCtxG);
		StaticParserDfaBuilder.buildEncodedSegments(multiAtn);

		// 2) Low start coverage (< 10%): 12 active start tokens where 11 bail on predicates and only 1 resolves!
		StringBuilder lowCov = new StringBuilder("grammar LowStartCov;\nstart : dec EOF ;\ndec : T0 T1 | T0 T2 ");
		for (int i = 1; i <= 11; i++) {
			lowCov.append("| {true}? T").append(i + 2).append(" T1 ");
		}
		lowCov.append(";\n");
		for (int i = 0; i <= 14; i++) {
			lowCov.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		ATN lowAtn = compileParserAtn(lowCov.toString());
		DecisionState ds = null;
		for (DecisionState cand : lowAtn.decisionToState) {
			if (cand != null && cand.getNumberOfTransitions() > 5) {
				ds = cand;
				break;
			}
		}
		assertNotNull(ds);
		// Test requireCoverage=true on a decision where only 1/12 start tokens is covered (<10%) -> returns null!
		StaticParserDfaBuilder.WorkBudget wb = new StaticParserDfaBuilder.WorkBudget();
		StaticParserDfaBuilder.TaintedState s0 = StaticParserDfaClosure.computeStartState(
			lowAtn, ds, false, 0, ds.ruleIndex, wb);
		// s0 may be null because predicates are at depth 0; also test predicates at depth 1 (after T_i)!
		StringBuilder lowCovD1 = new StringBuilder("grammar LowCovD1;\nstart : dec EOF ;\ndec : T0 T1 | T0 T2 ");
		for (int i = 1; i <= 11; i++) {
			lowCovD1.append("| T").append(i + 2).append(" {true}? T1 ");
		}
		lowCovD1.append(";\n");
		for (int i = 0; i <= 14; i++) {
			lowCovD1.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		ATN lowD1Atn = compileParserAtn(lowCovD1.toString());
		DecisionState ds1 = null;
		for (DecisionState cand : lowD1Atn.decisionToState) {
			if (cand != null && cand.getNumberOfTransitions() > 5) {
				ds1 = cand;
				break;
			}
		}
		assertNotNull(ds1);
		StaticParserDfaBuilder.WorkBudget wb1 = new StaticParserDfaBuilder.WorkBudget();
		StaticParserDfaBuilder.TaintedState s01 = StaticParserDfaClosure.computeStartState(
			lowD1Atn, ds1, false, 0, ds1.ruleIndex, wb1);
		assertNotNull(s01);
		assertNull("Coverage 1/12 (<10%) with requireCoverage=true must return null",
			StaticParserDfaBuilder.buildFromStartState(
				lowD1Atn, s01, lowD1Atn.maxTokenType + 2, 64, 4, false, 0, ds1.ruleIndex, true, wb1));
		// Zero accepts (only bail/EOF transitions) -> anyAccept==false -> returns null
		String allBailG =
			"grammar AllBail;\n" +
			"start : dec EOF ;\n" +
			"dec : A {true}? B | A {true}? C ;\n" +
			"A:'a'; B:'b'; C:'c';\n";
		ATN bailAtn = compileParserAtn(allBailG);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(bailAtn));
	}
}
