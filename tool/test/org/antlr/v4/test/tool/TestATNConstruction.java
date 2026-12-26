/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNPrinter;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class TestATNConstruction extends BaseTest {

	private static String lines(String... rows) {
		StringBuilder sb = new StringBuilder();
		for (String r : rows) {
			sb.append(r).append('\n');
		}
		return sb.toString();
	}

	private void checkParserRule(String grammar, String rule, String... expected) throws Exception {
		checkRuleATN(new Grammar(grammar), rule, lines(expected));
	}

	void checkTokensRule(LexerGrammar g, String modeName, String expecting) {
		if (modeName == null) {
			modeName = "DEFAULT_MODE";
		}
		if (g.modes.get(modeName) == null) {
			return;
		}
		ATN nfa = new LexerATNFactory(g).createATN();
		assertEquals(expecting, new ATNPrinter(g, nfa.modeNameToStartState.get(modeName)).asString());
	}

	@Test
	public void testParserRulesAndClosures() throws Exception {
		checkParserRule("parser grammar P;\na : A;", "a",
			"RuleStart_a_0->s2", "s2-A->s3", "s3->RuleStop_a_1", "RuleStop_a_1-EOF->s4");

		checkParserRule("parser grammar P;\na : A B ;", "a",
			"RuleStart_a_0->s2", "s2-A->s3", "s3-B->s4", "s4->RuleStop_a_1", "RuleStop_a_1-EOF->s5");

		checkParserRule("parser grammar P;\na : A | B {;} ;", "a",
			"RuleStart_a_0->BlockStart_5", "BlockStart_5->s2", "BlockStart_5->s3",
			"s2-A->BlockEnd_6", "s3-B->s4", "BlockEnd_6->RuleStop_a_1", "s4-action_0:-1->BlockEnd_6", "RuleStop_a_1-EOF->s7");

		checkParserRule("parser grammar P;\na : A | B ;", "a",
			"RuleStart_a_0->s2", "s2-{A, B}->s3", "s3->RuleStop_a_1", "RuleStop_a_1-EOF->s4");

		checkParserRule("grammar P;\na : A|'b' ;", "a",
			"RuleStart_a_0->s2", "s2-{'b', A}->s3", "s3->RuleStop_a_1", "RuleStop_a_1-EOF->s4");

		checkParserRule("parser grammar P;\na : A B | C D;", "a",
			"RuleStart_a_0->BlockStart_6", "BlockStart_6->s2", "BlockStart_6->s4",
			"s2-A->s3", "s4-C->s5", "s3-B->BlockEnd_7", "s5-D->BlockEnd_7", "BlockEnd_7->RuleStop_a_1", "RuleStop_a_1-EOF->s8");

		Grammar g = new Grammar("parser grammar P;\na : b A ;\nb : B ;");
		checkRuleATN(g, "a", lines("RuleStart_a_0->s4", "s4-b->RuleStart_b_2", "s5-A->s6", "s6->RuleStop_a_1", "RuleStop_a_1-EOF->s9"));
		checkRuleATN(g, "b", lines("RuleStart_b_2->s7", "s7-B->s8", "s8->RuleStop_b_3", "RuleStop_b_3->s5"));

		checkParserRule("parser grammar P;\na : b A ;\nb : B ;\nc : b C;", "b",
			"RuleStart_b_2->s9", "s9-B->s10", "s10->RuleStop_b_3", "RuleStop_b_3->s7", "RuleStop_b_3->s12");

		checkParserRule("parser grammar P;\na : A | ;", "a",
			"RuleStart_a_0->BlockStart_4", "BlockStart_4->s2", "BlockStart_4->s3",
			"s2-A->BlockEnd_5", "s3->BlockEnd_5", "BlockEnd_5->RuleStop_a_1", "RuleStop_a_1-EOF->s6");

		checkParserRule("parser grammar P;\na : A?;", "a",
			"RuleStart_a_0->BlockStart_3", "BlockStart_3->s2", "BlockStart_3->BlockEnd_4",
			"s2-A->BlockEnd_4", "BlockEnd_4->RuleStop_a_1", "RuleStop_a_1-EOF->s5");

		checkParserRule("parser grammar P;\na : (A{;}|B)?;", "a",
			"RuleStart_a_0->BlockStart_5", "BlockStart_5->s2", "BlockStart_5->s4", "BlockStart_5->BlockEnd_6",
			"s2-A->s3", "s4-B->BlockEnd_6", "BlockEnd_6->RuleStop_a_1", "s3-action_0:-1->BlockEnd_6", "RuleStop_a_1-EOF->s7");

		checkParserRule("parser grammar P;\na : (A|B)?;", "a",
			"RuleStart_a_0->BlockStart_3", "BlockStart_3->s2", "BlockStart_3->BlockEnd_4",
			"s2-{A, B}->BlockEnd_4", "BlockEnd_4->RuleStop_a_1", "RuleStop_a_1-EOF->s5");

		checkParserRule("parser grammar P;\na : (A | B) C;", "a",
			"RuleStart_a_0->s2", "s2-{A, B}->s3", "s3-C->s4", "s4->RuleStop_a_1", "RuleStop_a_1-EOF->s5");

		checkParserRule("parser grammar P;\na : A+;", "a",
			"RuleStart_a_0->PlusBlockStart_3", "PlusBlockStart_3->s2", "s2-A->BlockEnd_4",
			"BlockEnd_4->PlusLoopBack_5", "PlusLoopBack_5->PlusBlockStart_3", "PlusLoopBack_5->s6",
			"s6->RuleStop_a_1", "RuleStop_a_1-EOF->s7");

		checkParserRule("parser grammar P;\na : (A|B{;})+;", "a",
			"RuleStart_a_0->PlusBlockStart_5", "PlusBlockStart_5->s2", "PlusBlockStart_5->s3",
			"s2-A->BlockEnd_6", "s3-B->s4", "BlockEnd_6->PlusLoopBack_7", "s4-action_0:-1->BlockEnd_6",
			"PlusLoopBack_7->PlusBlockStart_5", "PlusLoopBack_7->s8", "s8->RuleStop_a_1", "RuleStop_a_1-EOF->s9");

		checkParserRule("parser grammar P;\na : (A | B | )+ ;", "a",
			"RuleStart_a_0->PlusBlockStart_5", "PlusBlockStart_5->s2", "PlusBlockStart_5->s3", "PlusBlockStart_5->s4",
			"s2-A->BlockEnd_6", "s3-B->BlockEnd_6", "s4->BlockEnd_6", "BlockEnd_6->PlusLoopBack_7",
			"PlusLoopBack_7->PlusBlockStart_5", "PlusLoopBack_7->s8", "s8->RuleStop_a_1", "RuleStop_a_1-EOF->s9");

		checkParserRule("parser grammar P;\na : | ;", "a",
			"RuleStart_a_0->BlockStart_4", "BlockStart_4->s2", "BlockStart_4->s3",
			"s2->BlockEnd_5", "s3->BlockEnd_5", "BlockEnd_5->RuleStop_a_1", "RuleStop_a_1-EOF->s6");

		checkParserRule("parser grammar P;\na : A*;", "a",
			"RuleStart_a_0->StarLoopEntry_5", "StarLoopEntry_5->StarBlockStart_3", "StarLoopEntry_5->s6",
			"StarBlockStart_3->s2", "s6->RuleStop_a_1", "s2-A->BlockEnd_4",
			"RuleStop_a_1-EOF->s8", "BlockEnd_4->StarLoopBack_7", "StarLoopBack_7->StarLoopEntry_5");

		checkParserRule("parser grammar P;\na : (COMMA ID*)*;", "a",
			"RuleStart_a_0->StarLoopEntry_11", "StarLoopEntry_11->StarBlockStart_9", "StarLoopEntry_11->s12",
			"StarBlockStart_9->s2", "s12->RuleStop_a_1", "s2-COMMA->StarLoopEntry_6", "RuleStop_a_1-EOF->s14",
			"StarLoopEntry_6->StarBlockStart_4", "StarLoopEntry_6->s7", "StarBlockStart_4->s3",
			"s7->BlockEnd_10", "s3-ID->BlockEnd_5", "BlockEnd_10->StarLoopBack_13", "BlockEnd_5->StarLoopBack_8",
			"StarLoopBack_13->StarLoopEntry_11", "StarLoopBack_8->StarLoopEntry_6");

		checkParserRule("parser grammar P;\na : (A | B{;})* ;", "a",
			"RuleStart_a_0->StarLoopEntry_7", "StarLoopEntry_7->StarBlockStart_5", "StarLoopEntry_7->s8",
			"StarBlockStart_5->s2", "StarBlockStart_5->s3", "s8->RuleStop_a_1", "s2-A->BlockEnd_6",
			"s3-B->s4", "RuleStop_a_1-EOF->s10", "BlockEnd_6->StarLoopBack_9", "s4-action_0:-1->BlockEnd_6",
			"StarLoopBack_9->StarLoopEntry_7");

		checkParserRule("parser grammar P;\na : {p1}? A | {p2}? B ;", "a",
			"RuleStart_a_0->BlockStart_6", "BlockStart_6->s2", "BlockStart_6->s4",
			"s2-pred_0:0->s3", "s4-pred_0:1->s5", "s3-A->BlockEnd_7", "s5-B->BlockEnd_7",
			"BlockEnd_7->RuleStop_a_1", "RuleStop_a_1-EOF->s8");
	}

	@Test
	public void testAplusASTMappingAndRepeatedStopTransitions() throws Exception {
		Grammar g = new Grammar("parser grammar P;\ns : a B ;\na : A+;");
		checkRuleATN(g, "a", lines(
			"RuleStart_a_2->PlusBlockStart_8", "PlusBlockStart_8->s7", "s7-A->BlockEnd_9",
			"BlockEnd_9->PlusLoopBack_10", "PlusLoopBack_10->PlusBlockStart_8", "PlusLoopBack_10->s11",
			"s11->RuleStop_a_3", "RuleStop_a_3->s5"));
		RuleAST a = (RuleAST) g.ast.getNodesWithType(ANTLRParser.RULE).get(1);
		Map<GrammarAST, ATNState> covered = new LinkedHashMap<GrammarAST, ATNState>();
		for (GrammarAST node : a.getNodesWithType(null)) {
			if (node.atnState != null) {
				covered.put(node, node.atnState);
			}
		}
		assertEquals("{RULE=2, BLOCK=8, +=10, BLOCK=8, A=7}", covered.toString());

		// Issue #1369: no repeated edges to stop state
		Grammar lr = new Grammar(
			"grammar T;\n" +
			"s : e EOF;\n" +
			"e :<assoc=right> e '*' e |<assoc=right> e '+' e |<assoc=right> e '?' e ':' e |<assoc=right> e '=' e | ID ;\n" +
			"ID : 'a'..'z'+ ;\n" +
			"WS : (' '|'\\n') -> skip ;");
		checkRuleATN(lr, "e", lines(
			"RuleStart_e_2->s7", "s7-action_1:-1->s8", "s8-ID->s9", "s9->StarLoopEntry_27",
			"StarLoopEntry_27->StarBlockStart_25", "StarLoopEntry_27->s28",
			"StarBlockStart_25->s10", "StarBlockStart_25->s13", "StarBlockStart_25->s16", "StarBlockStart_25->s22",
			"s28->RuleStop_e_3", "s10-5 >= _p->s11", "s13-4 >= _p->s14", "s16-3 >= _p->s17", "s22-2 >= _p->s23",
			"RuleStop_e_3->s5", "RuleStop_e_3->BlockEnd_26", "RuleStop_e_3->s19", "RuleStop_e_3->s21",
			"s11-'*'->s12", "s14-'+'->s15", "s17-'?'->s18", "s23-'='->s24",
			"s12-e->RuleStart_e_2", "s15-e->RuleStart_e_2", "s18-e->RuleStart_e_2", "s24-e->RuleStart_e_2",
			"BlockEnd_26->StarLoopBack_29", "s19-':'->s20", "StarLoopBack_29->StarLoopEntry_27",
			"s20-e->RuleStart_e_2", "s21->BlockEnd_26"));
	}

	@Test
	public void testLexerCharSetsRangesAndModes() throws Exception {
		String[][] singleAtomCases = {
			{ "'a'..'c'", "'a'..'c'" },
			{ "[abc]", "{97..99}" },
			{ "[a-c]", "{97..99}" },
			{ "[\\uABCD]", "43981" },
			{ "[a-c\\uABCD-\\uABFF]", "{97..99, 43981..44031}" },
			{ "[\\u{10ABCD}]", "1092557" },
			{ "[a-c\\u{10ABCD}-\\u{10ABFF}]", "{97..99, 1092557..1092607}" },
			{ "[\\p{Gothic}]", "{66352..66378}" },
			{ "[\\P{Gothic}]", "{0..66351, 66379..1114111}" },
			{ "[\\p{Gothic}\\p{Mahajani}]", "{66352..66378, 69968..70006}" },
			{ "[\\p{ASCII_Hex_Digit}\\p{Hex_Digit}]", "{48..57, 65..70, 97..102, 65296..65305, 65313..65318, 65345..65350}" },
		};
		for (String[] c : singleAtomCases) {
			checkTokensRule(new LexerGrammar("lexer grammar P;\nA : " + c[0] + " ;"), null,
				lines("s0->RuleStart_A_1", "RuleStart_A_1->s3", "s3-" + c[1] + "->s4", "s4->RuleStop_A_2"));
		}

		checkTokensRule(new LexerGrammar("lexer grammar P;\nA : ('0x' | '0X') ;"), null, lines(
			"s0->RuleStart_A_1", "RuleStart_A_1->BlockStart_7", "BlockStart_7->s3", "BlockStart_7->s5",
			"s3-'0'->s4", "s5-'0'->s6", "s4-'x'->BlockEnd_8", "s6-'X'->BlockEnd_8", "BlockEnd_8->RuleStop_A_2"));

		checkTokensRule(new LexerGrammar("lexer grammar P;\nA : ('a'..'c' 'h' | 'q' 'j'..'l') ;"), null, lines(
			"s0->RuleStart_A_1", "RuleStart_A_1->BlockStart_7", "BlockStart_7->s3", "BlockStart_7->s5",
			"s3-'a'..'c'->s4", "s5-'q'->s6", "s4-'h'->BlockEnd_8", "s6-'j'..'l'->BlockEnd_8", "BlockEnd_8->RuleStop_A_2"));

		LexerGrammar multiMode = new LexerGrammar("lexer grammar L;\nA : 'a' ;\nX : 'x' ;\nmode FOO;\nB : 'b' ;\nC : 'c' ;\n");
		checkTokensRule(multiMode, "DEFAULT_MODE", lines(
			"s0->RuleStart_A_2", "s0->RuleStart_X_4", "RuleStart_A_2->s10", "RuleStart_X_4->s12",
			"s10-'a'->s11", "s12-'x'->s13", "s11->RuleStop_A_3", "s13->RuleStop_X_5"));
		checkTokensRule(multiMode, "FOO", lines(
			"s1->RuleStart_B_6", "s1->RuleStart_C_8", "RuleStart_B_6->s14", "RuleStart_C_8->s16",
			"s14-'b'->s15", "s16-'c'->s17", "s15->RuleStop_B_7", "s17->RuleStop_C_9"));
	}

	@Test
	public void testParserRuleRefInLexerRule() throws Exception {
		ErrorQueue errorQueue = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(errorQueue);
		assertEquals(0, errorQueue.size());
		GrammarRootAST root = tool.parseGrammarFromString("grammar U;\na : A;\nA : a;\n");
		assertEquals(0, errorQueue.size());
		Grammar g = tool.createGrammar(root);
		assertEquals(0, errorQueue.size());
		g.fileName = "<string>";
		tool.process(g, false);
		assertEquals(1, errorQueue.errors.size());
		assertEquals(ErrorType.PARSER_RULE_REF_IN_LEXER_RULE, errorQueue.errors.get(0).getErrorType());
		assertEquals("[a, A]", Arrays.toString(errorQueue.errors.get(0).getArgs()));
	}
}
