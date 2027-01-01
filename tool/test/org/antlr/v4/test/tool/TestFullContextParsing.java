/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Data-driven full-context SLL/LL parsing, global context DFA, and ambiguity/context-sensitivity diagnostic tests. */
public class TestFullContextParsing extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String ID_INT_WS = "ID : 'a'..'z'+ ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\t'|'\\n')+ -> skip ;\n";
	private static final String ID_WS = "ID : 'a'..'z'+ ;\nWS : (' '|'\\t'|'\\n')+ -> skip ;\n";

	private void check(String grammar, String start, String input, String expOut, String expErr) {
		assertEquals(expOut, execParser("T.g4", grammar, "TParser", "TLexer", start, input, true));
		assertEquals(expErr, stderrDuringParse);
	}

	@Test
	public void testFullContextAndGlobalDfaMatrix() {
		String ctxBase = "a : e ID ;\nb : e INT ID ;\ne : INT | ;\n" + ID_INT_WS;
		String ctxNoDfa = "grammar T;\ns @after {dumpDFA();} : '$' a | '@' b ;\n" + ctxBase;
		String ctxWithDfa = "grammar T;\ns @init{getInterpreter().enable_global_context_dfa = true;} @after {dumpDFA();} : '$' a | '@' b ;\n" + ctxBase;
		String ifBody = " : '{' stat* '}' ;\nstat: 'if' ID 'then' stat ('else' ID)? | 'return' ;\n" + ID_WS;
		String ifNoDfa = "grammar T;\ns @init {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} @after {dumpDFA();}" + ifBody;
		String ifWithDfa = "grammar T;\ns @init {getInterpreter().enable_global_context_dfa = true; " +
			"_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} @after {dumpDFA();}" + ifBody;
		String exprG = "grammar T;\ns @init {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} : expr[0] " +
			"{System.out.println($expr.ctx.toStringTree(this));} ;\n" +
			"expr[int _p] : ID ( {5 >= $_p}? '*' expr[6] | {4 >= $_p}? '+' expr[5] )* ;\nID : [a-zA-Z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";

		String[][] cases = {
			// { grammar, start, input, expectedOut, expectedErr }
			{ "grammar T;\ns @init {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} @after {dumpDFA();} : ID | ID {;} ;\n" + ID_WS,
				"s", "abc", "Decision 0:\ns0-ID->:s1=>1\n", "line 1:0 reportAmbiguity d=0 (s): ambigAlts={1, 2}, input='abc'\n" },
			{ ctxNoDfa, "s", "$ 34 abc", "Decision 1:\ns0-INT->s1\ns1-ID->:s2=>1\n",
				"line 1:5 reportAttemptingFullContext d=1 (e), input='34abc'\nline 1:2 reportContextSensitivity d=1 (e), input='34'\n" },
			{ ctxNoDfa, "s", "@ 34 abc", "Decision 1:\ns0-INT->s1\ns1-ID->:s2=>1\n",
				"line 1:5 reportAttemptingFullContext d=1 (e), input='34abc'\nline 1:5 reportContextSensitivity d=1 (e), input='34abc'\n" },
			{ ctxWithDfa, "s", "$ 34 abc", "Decision 1:\ns0-INT->s1\ns1-ID->:s2=>1\ns3**-ctx:15(a)->s4\ns4-INT->:s5=>1\n",
				"line 1:5 reportAttemptingFullContext d=1 (e), input='34abc'\nline 1:2 reportContextSensitivity d=1 (e), input='34'\n" },
			{ ctxWithDfa, "s", "@ 34 abc", "Decision 1:\ns0-INT->s1\ns1-ID->:s2=>1\ns3**-ctx:18(b)->s4\ns4-INT->s5\ns5-ID->:s6=>2\n",
				"line 1:5 reportAttemptingFullContext d=1 (e), input='34abc'\nline 1:5 reportContextSensitivity d=1 (e), input='34abc'\n" },
			{ "grammar T;\ns @after {dumpDFA();} : ('$' a | '@' b)+ ;\n" + ctxBase, "s", "$ 34 abc @ 34 abc", "Decision 2:\ns0-INT->s1\ns1-ID->:s2=>1\n",
				"line 1:5 reportAttemptingFullContext d=2 (e), input='34abc'\nline 1:2 reportContextSensitivity d=2 (e), input='34'\nline 1:14 " +
					"reportAttemptingFullContext d=2 (e), input='34abc'\nline 1:14 reportContextSensitivity d=2 (e), input='34abc'\n" },
			{ "grammar T;\ns @init{getInterpreter().enable_global_context_dfa = true;} @after {dumpDFA();} : ('$' a | '@' b)+ ;\n" + ctxBase, "s",
				"$ 34 abc @ 34 abc",
				"Decision 2:\ns0-INT->s1\ns1-ID->:s2=>1\ns3**-ctx:17(a)->s4\ns3**-ctx:20(b)->s6\ns4-INT->:s5=>1\ns6-INT->s7\ns7-ID->:s8=>2\n",
				"line 1:5 reportAttemptingFullContext d=2 (e), input='34abc'\nline 1:2 reportContextSensitivity d=2 (e), input='34'\nline 1:14 " +
					"reportAttemptingFullContext d=2 (e), input='34abc'\nline 1:14 reportContextSensitivity d=2 (e), input='34abc'\n" },
			{ "grammar T;\ns @after {dumpDFA();} : a ;\n" + ctxBase, "s", "34 abc", "Decision 0:\ns0-INT->s1\ns1-ID->:s2=>1\n",
				"line 1:3 reportAttemptingFullContext d=0 (e), input='34abc'\nline 1:0 reportContextSensitivity d=0 (e), input='34'\n" },
			{ "grammar T;\ns @init{getInterpreter().enable_global_context_dfa = true;} @after {dumpDFA();} : a ;\n" + ctxBase, "s", "34 abc",
				"Decision 0:\ns0-INT->s1\ns1-ID->:s2=>1\ns3**-ctx:11(a)->s4\ns4-INT->:s5=>1\n",
				"line 1:3 reportAttemptingFullContext d=0 (e), input='34abc'\nline 1:0 reportContextSensitivity d=0 (e), input='34'\n" },
			// IF-THEN-ELSE without global context DFA
			{ ifNoDfa, "s", "{ if x then return }", "Decision 1:\ns0-'}'->:s1=>2\n", null },
			{ ifNoDfa, "s", "{ if x then return else foo }", "Decision 1:\ns0-'else'->:s1=>1\n",
				"line 1:19 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:19 reportContextSensitivity d=1 (stat), input='else'\n" },
			{ ifNoDfa, "s", "{ if x then if y then return else foo }", "Decision 1:\ns0-'}'->:s2=>2\ns0-'else'->:s1=>1\n",
				"line 1:29 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportAmbiguity d=1 (stat): ambigAlts={1, 2}, input='elsefoo}'\n" },
			{ ifNoDfa, "s", "{ if x then if y then return else foo else bar }", "Decision 1:\ns0-'else'->:s1=>1\n",
				"line 1:29 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportContextSensitivity d=1 (stat), " +
					"input='elsefooelse'\nline 1:38 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportContextSensitivity " +
					"d=1 (stat), input='else'\n" },
			{ ifNoDfa, "s", "{ if x then return else foo\nif x then if y then return else foo }", "Decision 1:\ns0-'}'->:s2=>2\ns0-'else'->:s1=>1\n",
				"line 1:19 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:19 reportContextSensitivity d=1 (stat), input='else'\n" +
					"line 2:27 reportAttemptingFullContext d=1 (stat), input='else'\nline 2:36 reportAmbiguity d=1 (stat): ambigAlts={1, 2}, " +
					"input='elsefoo}'\n" },
			// IF-THEN-ELSE with global context DFA
			{ ifWithDfa, "s", "{ if x then return }", "Decision 1:\ns0-'}'->:s1=>2\n", null },
			{ ifWithDfa, "s", "{ if x then return else foo }", "Decision 1:\ns0-'else'->:s1=>1\ns2**-ctx:7(s)->s3\ns3-'else'->:s4=>1\n",
				"line 1:19 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:19 reportContextSensitivity d=1 (stat), input='else'\n" },
			{ ifWithDfa, "s", "{ if x then if y then return else foo }",
				"Decision 1:\ns0-'}'->:s8=>2\ns0-'else'->:s1=>1\ns2**-ctx:19(stat)->s3**\ns3**-ctx:7(s)->s4\ns4-'else'->s5\ns5-ID->:s6=>1\n:s6=>1-'}'->:s7=>1\n",
				"line 1:29 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportAmbiguity d=1 (stat): ambigAlts={1, 2}, input='elsefoo}'\n" },
			{ ifWithDfa, "s", "{ if x then if y then return else foo else bar }",
				"Decision 1:\ns0-'else'->:s1=>1\ns2**-ctx:7(s)->s8\ns2**-ctx:19(stat)->s3**\ns3**-ctx:7(s)->s4\ns4-'else'->s5\ns5-ID->:s6=>1\n" +
					":s6=>1-'else'->:s7=>1\ns8-'else'->:s7=>1\n",
				"line 1:29 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportContextSensitivity d=1 (stat), " +
					"input='elsefooelse'\nline 1:38 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:38 reportContextSensitivity " +
					"d=1 (stat), input='else'\n" },
			{ ifWithDfa, "s", "{ if x then return else foo\nif x then if y then return else foo }",
				"Decision 1:\ns0-'}'->:s10=>2\ns0-'else'->:s1=>1\ns2**-ctx:7(s)->s3\ns2**-ctx:19(stat)->s5**\ns3-'else'->:s4=>1\n" +
					"s5**-ctx:7(s)->s6\ns6-'else'->s7\ns7-ID->:s8=>1\n:s8=>1-'}'->:s9=>1\n",
				"line 1:19 reportAttemptingFullContext d=1 (stat), input='else'\nline 1:19 reportContextSensitivity d=1 (stat), input='else'\n" +
					"line 2:27 reportAttemptingFullContext d=1 (stat), input='else'\nline 2:36 reportAmbiguity d=1 (stat): ambigAlts={1, 2}, " +
					"input='elsefoo}'\n" },
			// Loops simulating tail recursion, ambiguity without loop, and expr ambiguity
			{ "grammar T;\nprog @init {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} : expr_or_assign*;\nexpr_or_assign " +
				": expr '++' {System.out.println(\"fail.\");} | expr {System.out.println(\"pass: \"+$expr.text);} ;\nexpr: expr_primary ('<-' " +
				"ID)? ;\nexpr_primary : '(' ID ')' | ID '(' ID ')' | ID ;\nID : [a-z]+ ;\n",
				"prog", "a(i)<-x", "pass: a(i)<-x\n",
				"line 1:3 reportAttemptingFullContext d=3 (expr_primary), input='a(i)'\nline 1:7 reportAmbiguity d=3 (expr_primary): " +
					"ambigAlts={2, 3}, input='a(i)<-x'\n" },
			{ "grammar T;\nprog @init {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} : expr expr " +
				"{System.out.println(\"alt 1\");} | expr ;\nexpr: '@' | ID '@' | ID ;\nID : [a-z]+ ;\nWS : [ \\r\\n\\t]+ -> skip ;\n",
				"prog", "a@", "alt 1\n",
				"line 1:1 reportAttemptingFullContext d=0 (prog), input='a@'\nline 1:2 reportAmbiguity d=0 (prog): ambigAlts={1, 2}, " +
					"input='a@'\nline 1:1 reportAttemptingFullContext d=1 (expr), input='a@'\nline 1:2 reportContextSensitivity d=1 (expr), " +
					"input='a@'\n" },
			{ exprG, "s", "a+b", "(expr a + (expr b))\n",
				"line 1:1 reportAttemptingFullContext d=1 (expr), input='+'\nline 1:2 reportContextSensitivity d=1 (expr), input='+b'\n" },
			{ exprG, "s", "a+b*c", "(expr a + (expr b * (expr c)))\n",
				"line 1:1 reportAttemptingFullContext d=1 (expr), input='+'\nline 1:2 reportContextSensitivity d=1 (expr), input='+b'\nline " +
					"1:3 reportAttemptingFullContext d=1 (expr), input='*'\nline 1:5 reportAmbiguity d=1 (expr): ambigAlts={1, 2}, input='*c'\n" },
		};
		for (String[] c : cases) check(c[0], c[1], c[2], c[3], c[4]);
	}
}
