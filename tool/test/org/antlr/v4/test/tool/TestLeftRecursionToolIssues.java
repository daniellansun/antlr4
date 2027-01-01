/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TestLeftRecursionToolIssues extends BaseTest {
	protected boolean debug = false;

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String TREE_S = "s @after {System.out.println($ctx.toStringTree(this));} : ";
	private static final String ID_WS = "ID : 'a'..'z'+ ;\nWS : (' '|'\\n') -> skip ;\n";
	private static final String ID_INT_WS = "ID : 'a'..'z'+ ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n";

	public void runTests(String grammar, String[] tests, String startRule) {
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", grammar, "TParser", "TLexer"));
		writeRecognizerAndCompile("TParser", "TLexer", startRule, debug, false);
		for (int i = 0; i < tests.length; i += 2) {
			writeInputFile(tests[i]);
			assertEquals(tests[i + 1] + "\n", execRecognizer());
		}
	}

	@Test
	public void testSimpleDirectCallAndPredicates() throws Exception {
		runTests("grammar T;\n" + TREE_S + "a ;\na : a ID | ID ;\n" + ID_WS, new String[] {
			"x", "(s (a x))", "x y", "(s (a (a x) y))", "x y z", "(s (a (a (a x) y) z))"
		}, "s");

		// Issue #161: direct call to left-recursive rule
		runTests("grammar T;\na @after {System.out.println($ctx.toStringTree(this));} : a ID | ID ;\n" + ID_WS, new String[] {
			"x", "(a x)", "x y", "(a (a x) y)", "x y z", "(a (a (a x) y) z)"
		}, "a");

		runTests("grammar T;\n" + TREE_S + "a ;\na : a {true}? ID | ID ;\n" + ID_WS, new String[] {
			"x y z", "(s (a (a (a x) y) z))"
		}, "s");

		String failG = "grammar T;\n" + TREE_S + "a ;\na : a ID {false}?<fail='custom message'> | ID ;\n" + ID_WS;
		assertEquals("(s (a (a x) y z))\n", execParser("T.g4", failG, "TParser", "TLexer", "s", "x y z", debug));
		assertEquals("line 1:4 rule a custom message\n", stderrDuringParse);

		// Issue #509: precedence filter considers context
		String ctxG = "grammar T;\nprog @after {System.out.println($ctx.toStringTree(this));} : statement* EOF {};\n" +
			"statement: letterA | statement letterA 'b' ;\nletterA: 'a';\n";
		assertEquals("(prog (statement (letterA a)) (statement (letterA a)) <EOF>)\n",
			execParser("T.g4", ctxG, "TParser", "TLexer", "prog", "aa", false));
	}

	@Test
	public void testTernaryJavaExpressionsAndDeclarations() throws Exception {
		String[] ternaryTests = {
			"a", "(s (e a) <EOF>)",
			"a+b", "(s (e (e a) + (e b)) <EOF>)",
			"a*b", "(s (e (e a) * (e b)) <EOF>)",
			"a?b:c", "(s (e (e a) ? (e b) : (e c)) <EOF>)",
			"a=b=c", "(s (e (e a) = (e (e b) = (e c))) <EOF>)",
			"a?b+c:d", "(s (e (e a) ? (e (e b) + (e c)) : (e d)) <EOF>)",
			"a?b=c:d", "(s (e (e a) ? (e (e b) = (e c)) : (e d)) <EOF>)",
			"a? b?c:d : e", "(s (e (e a) ? (e (e b) ? (e c) : (e d)) : (e e)) <EOF>)",
			"a?b: c?d:e", "(s (e (e a) ? (e b) : (e (e c) ? (e d) : (e e))) <EOF>)",
		};
		runTests("grammar T;\n" + TREE_S + "e EOF ;\n" +
			"e : e '*' e | e '+' e |<assoc=right> e '?' e ':' e |<assoc=right> e '=' e | ID ;\n" + ID_WS, ternaryTests, "s");
		// Issue #542: first alternative right-associative
		runTests("grammar T;\n" + TREE_S + "e EOF ;\n" +
			"e :<assoc=right> e '*' e |<assoc=right> e '+' e |<assoc=right> e '?' e ':' e |<assoc=right> e '=' e | ID ;\n" + ID_WS, ternaryTests, "s");

		runTests("grammar T;\n" + TREE_S + "e EOF ;\n" +
			"e : e '.' ID | e '.' 'this' | '-' e | e '*' e | e ('+'|'-') e | INT | ID ;\n" + ID_INT_WS, new String[] {
			"a", "(s (e a) <EOF>)", "1", "(s (e 1) <EOF>)", "a-1", "(s (e (e a) - (e 1)) <EOF>)",
			"a.b", "(s (e (e a) . b) <EOF>)", "a.this", "(s (e (e a) . this) <EOF>)",
			"-a", "(s (e - (e a)) <EOF>)", "-a+b", "(s (e (e - (e a)) + (e b)) <EOF>)",
		}, "s");

		String javaExpr = "grammar T;\n" + TREE_S + "e EOF ;\n" +
			"expressionList : e (',' e)* ;\n" +
			"e : '(' e ')' | 'this' | 'super' | INT | ID | type '.' 'class'\n" +
			"  | e '.' ID | e '.' 'this' | e '.' 'super' '(' expressionList? ')' | e '.' 'new' ID '(' expressionList? ')'\n" +
			"  | 'new' type ( '(' expressionList? ')' | ('[' e ']')+) | e '[' e ']' | '(' type ')' e\n" +
			"  | e ('++' | '--') | e '(' expressionList? ')' | ('+'|'-'|'++'|'--') e | ('~'|'!') e\n" +
			"  | e ('*'|'/'|'%') e | e ('+'|'-') e | e ('<<' | '>>>' | '>>') e | e ('<=' | '>=' | '>' | '<') e\n" +
			"  | e 'instanceof' e | e ('==' | '!=') e | e '&' e |<assoc=right> e '^' e | e '|' e\n" +
			"  | e '&&' e | e '||' e | e '?' e ':' e\n" +
			"  |<assoc=right> e ('='|'+='|'-='|'*='|'/='|'&='|'|='|'^='|'>>='|'>>>='|'<<='|'%=') e ;\n" +
			"type : ID | ID '[' ']' | 'int' | 'int' '[' ']' ;\n" +
			"ID : ('a'..'z'|'A'..'Z'|'_'|'$')+;\nINT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n";
		runTests(javaExpr, new String[] {
			"a|b&c", "(s (e (e a) | (e (e b) & (e c))) <EOF>)",
			"(a|b)&c", "(s (e (e ( (e (e a) | (e b)) )) & (e c)) <EOF>)",
			"a > b", "(s (e (e a) > (e b)) <EOF>)",
			"a >> b", "(s (e (e a) >> (e b)) <EOF>)",
			"a=b=c", "(s (e (e a) = (e (e b) = (e c))) <EOF>)",
			"a^b^c", "(s (e (e a) ^ (e (e b) ^ (e c))) <EOF>)",
			"(T)x", "(s (e ( (type T) ) (e x)) <EOF>)",
			"new A().b", "(s (e (e new (type A) ( )) . b) <EOF>)",
			"(T)t.f()", "(s (e (e ( (type T) ) (e (e t) . f)) ( )) <EOF>)",
			"a.f(x)==T.c", "(s (e (e (e (e a) . f) ( (expressionList (e x)) )) == (e (e T) . c)) <EOF>)",
			"a.f().g(x,1)", "(s (e (e (e (e (e a) . f) ( )) . g) ( (expressionList (e x) , (e 1)) )) <EOF>)",
			"new T[((n-1) * x) + 1]", "(s (e new (type T) [ (e (e ( (e (e ( (e (e n) - (e 1)) )) * (e x)) )) + (e 1)) ]) <EOF>)",
		}, "s");

		runTests("grammar T;\n" + TREE_S + "declarator EOF ;\n" +
			"declarator : declarator '[' e ']' | declarator '[' ']' | declarator '(' ')' | '*' declarator | '(' declarator ')' | ID ;\n" +
			"e : INT ;\n" + ID_INT_WS, new String[] {
			"a", "(s (declarator a) <EOF>)", "*a", "(s (declarator * (declarator a)) <EOF>)",
			"**a", "(s (declarator * (declarator * (declarator a))) <EOF>)", "a[3]", "(s (declarator (declarator a) [ (e 3) ]) <EOF>)",
			"b[]", "(s (declarator (declarator b) [ ]) <EOF>)", "(a)", "(s (declarator ( (declarator a) )) <EOF>)",
			"a[]()", "(s (declarator (declarator (declarator a) [ ]) ( )) <EOF>)",
			"a[][]", "(s (declarator (declarator (declarator a) [ ]) [ ]) <EOF>)",
			"*a[]", "(s (declarator * (declarator (declarator a) [ ])) <EOF>)",
			"(*a)[]", "(s (declarator (declarator ( (declarator * (declarator a)) )) [ ]) <EOF>)",
		}, "s");
	}

	@Test
	public void testActionsLabelsReturnValuesAndAmbiguity() throws Exception {
		runTests("grammar T;\ns : e {System.out.println($e.v);} ;\n" +
			"e returns [int v, List<String> ignored]\n" +
			"  : a=e '*' b=e {$v = $a.v * $b.v;} | a=e '+' b=e {$v = $a.v + $b.v;}\n" +
			"  | INT {$v = $INT.int;} | '(' x=e ')' {$v = $x.v;} ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n",
			new String[] { "4", "4", "1+2", "3", "1+2*3", "7", "(1+2)*3", "9" }, "s");

		// Issue #677: list labels
		String listLexer = "ID : ('a'..'z'|'A'..'Z'|'_')('a'..'z'|'A'..'Z'|'0'..'9'|'_')*;\nWS : [ \\t\\n]+ -> skip ;\n";
		runTests("grammar T;\n" + TREE_S + "expr EOF;\nexpr : a=expr '*' a=expr #Factor | b+=expr (',' b+=expr)* '>>' c=expr #Send | ID #JustId ;\n" + listLexer,
			new String[] {
				"a*b", "(s (expr (expr a) * (expr b)) <EOF>)",
				"a,c>>x", "(s (expr (expr a) , (expr c) >> (expr x)) <EOF>)",
				"x", "(s (expr x) <EOF>)",
				"a*b,c,x*y>>r", "(s (expr (expr (expr a) * (expr b)) , (expr c) , (expr (expr x) * (expr y)) >> (expr r)) <EOF>)"
			}, "s");
		runTests("grammar T;\n" + TREE_S + "expr EOF;\nexpr : a=expr '*' a=expr #Factor | b+=expr ',' b+=expr #Comma | b+=expr '>>' c=expr " +
			"#Send | ID #JustId ;\n" + listLexer,
			new String[] {
				"a*b", "(s (expr (expr a) * (expr b)) <EOF>)",
				"a,c>>x", "(s (expr (expr (expr a) , (expr c)) >> (expr x)) <EOF>)",
				"x", "(s (expr x) <EOF>)",
				"a*b,c,x*y>>r", "(s (expr (expr (expr (expr (expr a) * (expr b)) , (expr c)) , (expr (expr x) * (expr y))) >> (expr r)) <EOF>)"
			}, "s");

		// Labels on op subrules and issue #625 multiple actions/predicates/options
		String[] opTests = { "4", "(s (e 4))", "1*2/3", "(s (e (e (e 1) * (e 2)) / (e 3)))", "(1/2)*3", "(s (e (e ( (e (e 1) / (e 2)) )) * (e 3)))" };
		String intWs = "INT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n";
		runTests("grammar T;\n" + TREE_S + "e ;\ne : a=e op=('*'|'/') b=e {} | INT {} | '(' x=e ')' {} ;\n" + intWs, opTests, "s");
		runTests("grammar T;\n" + TREE_S + "e ;\ne : a=e op=('*'|'/') b=e {}{} | INT {}{} | '(' x=e ')' {}{} ;\n" + intWs, opTests, "s");
		runTests("grammar T;\n" + TREE_S + "e ;\ne : a=e op=('*'|'/') b=e {}{true}? | a=e op=('+'|'-') b=e {}<p=3>{true}?<fail='Message'> | " +
			"INT {}{} | '(' x=e ')' {}{} ;\n" + intWs,
			opTests, "s");

		runTests("grammar T;\ns : q=e {System.out.println($e.v);} ;\ne returns [int v]\n" +
			"  : a=e op='*' b=e {$v = $a.v * $b.v;} # mult | a=e '+' b=e {$v = $a.v + $b.v;} # add\n" +
			"  | INT {$v = $INT.int;} # anInt | '(' x=e ')' {$v = $x.v;} # parens\n" +
			"  | x=e '++' {$v = $x.v+1;} # inc | e '--' # dec | ID {$v = 3;} # anID ;\n" + ID_INT_WS,
			new String[] { "4", "4", "1+2", "3", "1+2*3", "7", "i++*3", "12" }, "s");

		// Issue #433: common alt labels
		runTests("grammar T;\ns : e {System.out.println($e.v);} ;\ne returns [int v]\n" +
			"  : e '*' e {$v = ((BinaryContext)$ctx).e(0).v * ((BinaryContext)$ctx).e(1).v;} # binary\n" +
			"  | e '+' e {$v = ((BinaryContext)$ctx).e(0).v + ((BinaryContext)$ctx).e(1).v;} # binary\n" +
			"  | INT {$v = $INT.int;} # anInt | '(' e ')' {$v = $e.v;} # parens\n" +
			"  | left=e INC {assert(((UnaryContext)$ctx).INC() != null); $v = $left.v + 1;} # unary\n" +
			"  | left=e DEC {assert(((UnaryContext)$ctx).DEC() != null); $v = $left.v - 1;} # unary\n" +
			"  | ID {$v = 3;} # anID ;\n" + ID_INT_WS + "INC : '++' ;\nDEC : '--' ;\n",
			new String[] { "4", "4", "1+2", "3", "1+2*3", "7", "i++*3", "12" }, "s");

		runTests("grammar T;\ns : e {System.out.println($e.result);} ;\ne returns [String result]\n" +
			"  : ID '=' e1=e { $result = \"(\" + $ID.getText() + \"=\" + $e1.result + \")\"; }\n" +
			"  | ID { $result = $ID.getText(); }\n" +
			"  | e1=e '+' e2=e { $result = \"(\" + $e1.result + \"+\" + $e2.result + \")\"; } ;\n" + ID_INT_WS,
			new String[] { "a", "a", "a+b", "(a+b)", "a=b+c", "((a=b)+c)" }, "s");

		// Ambiguity check (debug = true)
		String ambigG = "grammar Expr;\nprog: stat ;\n" +
			"stat: expr NEWLINE # printExpr | ID '=' expr NEWLINE # assign | NEWLINE # blank ;\n" +
			"expr: expr ('*'|'/') expr # MulDiv | expr ('+'|'-') expr # AddSub | INT # int | ID # id | '(' expr ')' # parens ;\n" +
			"MUL:'*'; DIV:'/'; ADD:'+'; SUB:'-'; ID:[a-zA-Z]+; INT:[0-9]+; NEWLINE:'\\r'? '\\n'; WS:[ \\t]+ -> skip;\n";
		assertTrue(rawGenerateAndBuildRecognizer("Expr.g4", ambigG, "ExprParser", "ExprLexer"));
		writeRecognizerAndCompile("ExprParser", "ExprLexer", "prog", true, false);
		for (String inp : new String[] { "1\n", "a = 5\n", "b = 6\n", "a+b*2\n", "(1+2)*3\n" }) {
			writeInputFile(inp);
			execRecognizer();
			assertNull(stderrDuringParse);
		}

		// Issue #239: whitespace influence
		String wsG = "grammar Expr;\nprog : expression EOF;\nexpression\n" +
			"  : ID '(' expression (',' expression)* ')' # doFunction | '(' expression ')' # doParenthesis\n" +
			"  | '!' expression # doNot | '-' expression # doNegate | '+' expression # doPositiv\n" +
			"  | expression '^' expression # doPower | expression '*' expression # doMultipy\n" +
			"  | expression '/' expression # doDivide | expression '%' expression # doModulo\n" +
			"  | expression '-' expression # doMinus | expression '+' expression # doPlus\n" +
			"  | expression '=' expression # doEqual | expression '!=' expression # doNotEqual\n" +
			"  | expression '>' expression # doGreather | expression '>=' expression # doGreatherEqual\n" +
			"  | expression '<' expression # doLesser | expression '<=' expression # doLesserEqual\n" +
			"  | expression K_IN '(' expression (',' expression)* ')' # doIn\n" +
			"  | expression ('&'|K_AND) expression # doAnd | expression ('|'|K_OR) expression # doOr\n" +
			"  | '[' expression (',' expression)* ']' # newArray | K_TRUE # newTrueBoolean | K_FALSE # newFalseBoolean\n" +
			"  | NUMBER # newNumber | DATE # newDateTime | ID # newIdentifier | SQ_STRING # newString | K_NULL # newNull ;\n" +
			"fragment DIGIT:'0'..'9'; fragment UPPER:'A'..'Z'; fragment LOWER:'a'..'z'; fragment LETTER:LOWER|UPPER;\n" +
			"fragment WORD:LETTER|'_'|'$'|'#'|'.'; fragment ALPHANUM:WORD|DIGIT;\n" +
			"ID:LETTER ALPHANUM*; NUMBER:DIGIT+ ('.' DIGIT+)? (('e'|'E')('+'|'-')? DIGIT+)?;\n" +
			"DATE:'\\'' DIGIT DIGIT DIGIT DIGIT '-' DIGIT DIGIT '-' DIGIT DIGIT (' ' DIGIT DIGIT ':' DIGIT DIGIT ':' DIGIT DIGIT ('.' DIGIT+)?)? '\\'';\n" +
			"SQ_STRING:'\\'' ('\\'\\''|~'\\'')* '\\''; DQ_STRING:'\"' ('\\\\\"'|~'\"')* '\"';\n" +
			"WS:[ \\t\\n\\r]+ -> skip; COMMENTS:('/*' .*? '*/' | '//' ~'\\n'* '\\n') -> skip;\n";
		assertTrue(rawGenerateAndBuildRecognizer("Expr.g4", wsG, "ExprParser", "ExprLexer"));
		writeRecognizerAndCompile("ExprParser", "ExprLexer", "prog", false, false);
		for (String inp : new String[] { "Test(1,3)", "Test(1, 3)" }) {
			writeInputFile(inp);
			assertEquals("", execRecognizer());
			assertNull(stderrDuringParse);
		}
	}

	@Test
	public void testLeftRecursionSemanticErrors() {
		String[] cases = {
			"grammar T;\n" + TREE_S + "a ;\na : a ID\n  ;\n" + ID_WS,
			"error(" + ErrorType.NO_NON_LR_ALTS.code + "): T.g4:3:0: left recursive rule 'a' must contain an alternative which is not left recursive\n",

			"grammar T;\n" + TREE_S + "a ;\na : a ID?\n  | ID\n  ;\n" + ID_WS,
			"error(" + ErrorType.EPSILON_LR_FOLLOW.code + "): T.g4:3:0: left recursive rule 'a' contains a left recursive alternative which " +
				"can be followed by the empty string\n",

			// Issues #855 & #822
			"grammar T;\nstatement\nlocals[Scope scope]\n    : expressionA[$scope] ';'\n    ;\n" +
			"expressionA[Scope scope]\n    : atom[$scope]\n    | expressionA[$scope] '[' expressionA[$scope] ']'\n    ;\n" +
			"atom[Scope scope]\n    : 'dummy'\n    ;\n",
			"error(" + ErrorType.NONCONFORMING_LR_RULE.code + "): T.g4:6:0: rule 'expressionA' is left recursive but doesn't conform to a pattern ANTLR can handle\n",

			"grammar T;\na[int i] : 'x'\n  | a[3] 'y'\n  ;",
			"error(" + ErrorType.NONCONFORMING_LR_RULE.code + "): T.g4:2:0: rule 'a' is left recursive but doesn't conform to a pattern ANTLR can handle\n",

			"grammar T;\na : 'x'\n  | a[3] 'y'\n  ;",
			"error(" + ErrorType.NONCONFORMING_LR_RULE.code + "): T.g4:2:0: rule 'a' is left recursive but doesn't conform to a pattern ANTLR can handle\n",

			"grammar T;\na : a | b ;\nb : 'B' ;\n",
			"error(" + ErrorType.NONCONFORMING_LR_RULE.code + "): T.g4:2:0: rule 'a' is left recursive but doesn't conform to a pattern ANTLR can handle\n",
		};
		testErrors(cases, false);
	}
}
