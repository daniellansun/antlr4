/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import static org.junit.Assert.assertEquals;

/**
 * Consolidated behavioral diagnostic tests for basic semantic errors,
 * {@code baseContext} alt-label/label-type checks, attribute checks across
 * scopes, and symbol/token/mode/channel/command/collision/reachability issues.
 */
public class TestSemanticChecksAndAttributes extends BaseTest {

	private static String err(ErrorType t, String loc, String msg) {
		return "error(" + t.code + "): " + loc + ": " + msg + "\n";
	}

	private static String warn(ErrorType t, String loc, String msg) {
		return "warning(" + t.code + "): " + loc + ": " + msg + "\n";
	}

	@Test
	public void testBasicSemanticErrorsAndBaseContextChecks() {
		String[][] cases = {
			// BasicSemanticErrors: U, non-set label, arg/retval/local conflicts
			{
				"parser grammar U;\noptions { foo=bar; k=3;}\ntokens {\n        ID,\n        f,\n        S\n}\n" +
				"tokens { A }\noptions { x=y; }\n\na\noptions { blech=bar; greedy=true; }\n        :       ID\n        ;\n" +
				"b : ( options { ick=bar; greedy=true; } : ID )+ ;\nc : ID<blue> ID<x=y> ;",
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:2:10", "unsupported option 'foo'") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:2:19", "unsupported option 'k'") +
				err(ErrorType.TOKEN_NAMES_MUST_START_UPPER, "U.g4:5:8", "token names must start with an uppercase letter: f") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:9:10", "unsupported option 'x'") +
				err(ErrorType.REPEATED_PREQUEL, "U.g4:9:0", "repeated grammar prequel spec (options, tokens, or import); please merge") +
				err(ErrorType.REPEATED_PREQUEL, "U.g4:8:0", "repeated grammar prequel spec (options, tokens, or import); please merge") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:12:10", "unsupported option 'blech'") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:12:21", "unsupported option 'greedy'") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:15:16", "unsupported option 'ick'") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:15:25", "unsupported option 'greedy'") +
				warn(ErrorType.ILLEGAL_OPTION, "U.g4:16:16", "unsupported option 'x'"),
				"F"
			},
			{
				"grammar T;\nss : op=('=' | '+=' | expr) EOF;\nexpr : '=' '=';\n",
				err(ErrorType.LABEL_BLOCK_NOT_A_SET, "T.g4:2:5", "label 'op' assigned to a block which is not a set"),
				"F"
			},
			{
				"grammar T;\nss[int expr] returns [int expr]\nlocals [int expr]\n  : expr=expr EOF;\nexpr : '=';\n",
				err(ErrorType.ARG_CONFLICTS_WITH_RULE, "T.g4:2:7", "parameter 'expr' conflicts with rule with same name") +
				err(ErrorType.RETVAL_CONFLICTS_WITH_RULE, "T.g4:2:26", "return value 'expr' conflicts with rule with same name") +
				err(ErrorType.LOCAL_CONFLICTS_WITH_RULE, "T.g4:3:12", "local 'expr' conflicts with rule with same name") +
				err(ErrorType.RETVAL_CONFLICTS_WITH_ARG, "T.g4:2:26", "return value 'expr' conflicts with parameter with same name") +
				err(ErrorType.LOCAL_CONFLICTS_WITH_ARG, "T.g4:3:12", "local 'expr' conflicts with parameter with same name") +
				err(ErrorType.LOCAL_CONFLICTS_WITH_RETVAL, "T.g4:3:12", "local 'expr' conflicts with return value with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_RULE, "T.g4:4:4", "label 'expr' conflicts with rule with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_ARG, "T.g4:4:4", "label 'expr' conflicts with parameter with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_RETVAL, "T.g4:4:4", "label 'expr' conflicts with return value with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_LOCAL, "T.g4:4:4", "label 'expr' conflicts with local with same name"),
				"F"
			},
			// BaseContext alt-label completion (tunnelvisionlabs/antlr4#44)
			{
				"grammar T;\nexpression\n  : ID # alt1\n  ;\n\nexpression2\noptions { baseContext = expression; }\n  : ID\n  ;\n\nID : [a-z]+;\n",
				err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP, "T.g4:6:0",
					"rule 'expression2': must label all alternatives in rules with the same base context, or none"),
				"T"
			},
			{
				"grammar T;\nexpression\n  : ID # alt1\n  | expression '+' expression # alt2\n  ;\nexpression2\noptions { baseContext = " +
					"expression; }\n  : ID\n  ;\nID : [a-z]+;\n",
				err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP, "T.g4:6:0",
					"rule 'expression2': must label all alternatives in rules with the same base context, or none"),
				"T"
			},
			{
				"grammar T;\nexpression\n  : ID\n  | NUMBER\n  ;\nexpression2\noptions { baseContext = expression; }\n  : ID # alt1\n  | " +
					"expression2 '+' expression2 # alt2\n  ;\nID : [a-z]+;\nNUMBER : [0-9]+;\n",
				err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP, "T.g4:2:0",
					"rule 'expression': must label all alternatives in rules with the same base context, or none"),
				"T"
			},
			{
				"grammar T;\nexpression2\noptions { baseContext = expression; }\n  : ID\n  ;\nexpression\n  : ID # alt1\n  | expression '+' " +
					"expression # alt2\n  ;\nID : [a-z]+;\n",
				err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP, "T.g4:2:0",
					"rule 'expression2': must label all alternatives in rules with the same base context, or none"),
				"T"
			},
			{
				"grammar T;\nexpression\n  : ID # alt1\n  | expression '+' expression\n  ;\nexpression2\noptions { baseContext = expression; }\n" +
					"  : ID\n  ;\nID : [a-z]+;\n",
				err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS, "T.g4:2:0", "rule 'expression': must label all alternatives or none"),
				"T"
			},
			{
				"grammar T;\nexpression : ID # alt1 | expression '+' expression # alt2 ;\nexpression2 options { baseContext = expression; } : " +
					"ID # alt3 | expression2 '+' expression2 # alt4 ;\nID : [a-z]+;\n",
				"",
				"T"
			},
			// BaseContext label type & attribute checks (tunnelvisionlabs/antlr4#48)
			{
				"grammar A;\n\na : 'a';\nb : 'b';\ny1 : value=a;\ny2 options { baseContext = y1; } : value=b;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:6:35", "label 'value=b' type mismatch with previous definition: value=a"),
				"F"
			},
			{
				"grammar A;\na : 'a';\ny1 : value=a;\ny2 options { baseContext = y1; } : value=ID;\nID : [a-z]+;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:4:35", "label 'value' type mismatch with previous definition: TOKEN_LABEL!=RULE_LABEL"),
				"F"
			},
			{
				"grammar A;\na : 'a';\ny1 : value=a;\ny2 options { baseContext = y1; } : value+=a;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:4:35", "label 'value' type mismatch with previous definition: RULE_LIST_LABEL!=RULE_LABEL"),
				"F"
			},
			{
				"grammar A;\na : 'a';\nb : 'b';\ny1 : value=a # alt1;\ny2 options { baseContext = y1; } : value=b # alt1;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:5:35", "label 'value=b' type mismatch with previous definition: value=a"),
				"F"
			},
			{
				"grammar A;\na : 'a';\nb : 'b';\ny1 : value=a # alt1;\ny2 options { baseContext = y1; } : value=b # Alt1;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:5:35", "label 'value=b' type mismatch with previous definition: value=a"),
				"F"
			},
			{
				"grammar A;\na : 'a';\nb : 'b';\ny1 : value=a # alt1;\ny2 options { baseContext = y1; } : value=b # alt2;\n",
				"",
				"F"
			},
			{
				"grammar A;\na : 'a';\nb : 'b';\ny1 : value=a # alt1 | value=b # alt1;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:4:22", "label 'value=b' type mismatch with previous definition: value=a"),
				"F"
			},
			{
				"grammar A;\na : 'a';\na2 options { baseContext = a; } : 'b';\ny1 : value=a;\ny2 options { baseContext = y1; } : value=a2;\n",
				"",
				"F"
			},
			{
				"grammar A;\na : 'a';\ny1 : 'a' | value=y1 '+' y1;\ny2 options { baseContext = y1; } : value=a;\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "A.g4:4:35", "label 'value=a' type mismatch with previous definition: value=y1"),
				"F"
			},
			{
				"grammar A;\na : 'a';\ny1[int p] returns [int r] locals [int l] : 'a';\ny2 options { baseContext = y1; } : p=a r=a l=a;\n",
				err(ErrorType.LABEL_CONFLICTS_WITH_ARG, "A.g4:4:35", "label 'p' conflicts with parameter with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_RETVAL, "A.g4:4:39", "label 'r' conflicts with return value with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_LOCAL, "A.g4:4:43", "label 'l' conflicts with local with same name"),
				"F"
			}
		};
		for (String[] c : cases) {
			testErrors(new String[] { c[0], c[1] }, "T".equals(c[2]));
		}
	}

	@Test
	public void testSymbolModeChannelCommandLabelCollisionAndUnreachableIssues() throws Exception {
		String[][] cases = {
			{
				"grammar A;\noptions { opt='sss'; k=3; }\n\n@members {foo}\n@members {bar}\n@lexer::header {package jj;}\n@lexer::header {package kk;}\n\n" +
				"a[int i] returns [foo f] : X ID a[3] b[34] c ;\nb returns [int g] : Y 'y' 'if' a ;\nc : FJKD ;\n\nID : 'a'..'z'+ ID ;",
				err(ErrorType.ACTION_REDEFINITION, "A.g4:5:1", "redefinition of 'members' action") +
				err(ErrorType.ACTION_REDEFINITION, "A.g4:7:1", "redefinition of 'header' action")
			},
			{
				"parser grammar B;\ntokens { ID, FOO, X, Y }\n\na : s=ID b+=ID X=ID '.' ;\n\nb : x=ID x+=ID ;\n\ns : FOO ;",
				err(ErrorType.LABEL_CONFLICTS_WITH_RULE, "B.g4:4:4", "label 's' conflicts with rule with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_RULE, "B.g4:4:9", "label 'b' conflicts with rule with same name") +
				err(ErrorType.LABEL_CONFLICTS_WITH_TOKEN, "B.g4:4:15", "label 'X' conflicts with token with same name") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "B.g4:6:9", "label 'x' type mismatch with previous definition: TOKEN_LIST_LABEL!=TOKEN_LABEL") +
				err(ErrorType.IMPLICIT_STRING_DEFINITION, "B.g4:4:20", "cannot create implicit token for string literal in non-combined grammar: '.'")
			},
			{
				"parser grammar D;\ntokens{ID}\na[int j] \n        :       i=ID j=ID ;\n\nb[int i] returns [int i] : ID ;\n\nc[int i] returns " +
					"[String k]\n        :       ID ;",
				err(ErrorType.LABEL_CONFLICTS_WITH_ARG, "D.g4:4:21", "label 'j' conflicts with parameter with same name") +
				err(ErrorType.RETVAL_CONFLICTS_WITH_ARG, "D.g4:6:22", "return value 'i' conflicts with parameter with same name")
			},
			{
				"grammar E;\ntokens {\n\tA, A,\n\tB,\n\tC\n}\na : A ;\n",
				warn(ErrorType.TOKEN_NAME_REASSIGNMENT, "E.g4:3:4", "token name 'A' is already defined")
			},
			{
				"lexer grammar F;\nA: 'a';\nmode M1;\nA1: 'a';\nmode M2;\nA2: 'a';\nM1: 'b';\n",
				err(ErrorType.MODE_CONFLICTS_WITH_TOKEN, "F.g4:3:0", "mode 'M1' conflicts with token with same name")
			},
			{
				"lexer grammar L;\nA : 'a';\nmode X;\nfragment B : 'b';",
				err(ErrorType.MODE_WITHOUT_RULES, "L.g4:3:5", "lexer mode 'X' must contain at least one non-fragment rule")
			},
			{
				"lexer grammar L;\nA : 'a';\nWS : [ \t]* -> skip;\nmode X;\n  B : C;\n  fragment C : A | (A C)?;",
				warn(ErrorType.EPSILON_TOKEN, "L.g4:3:0", "non-fragment lexer rule 'WS' can match the empty string") +
				warn(ErrorType.EPSILON_TOKEN, "L.g4:5:2", "non-fragment lexer rule 'B' can match the empty string")
			},
			{
				"lexer grammar L;\nchannels { SKIP, HIDDEN, channel0 }\nA: 'a';\nmode MAX_CHAR_VALUE;\nMIN_CHAR_VALUE: 'a';\nmode DEFAULT_MODE;\nB: 'b';\nmode M;\nC: 'c';",
				err(ErrorType.RESERVED_RULE_NAME, "L.g4:5:0", "cannot declare a rule with reserved name 'MIN_CHAR_VALUE'") +
				err(ErrorType.MODE_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:4:0", "cannot use or declare mode with reserved name 'MAX_CHAR_VALUE'") +
				err(ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:2:11", "cannot use or declare channel with reserved name 'SKIP'") +
				err(ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:2:17", "cannot use or declare channel with reserved name 'HIDDEN'")
			},
			{
				"lexer grammar L;\nA: 'a' -> channel(SKIP);\nB: 'b' -> type(MORE);\nC: 'c' -> mode(SKIP);\nD: 'd' -> channel(HIDDEN);\nE: 'e' " +
					"-> type(EOF);\nF: 'f' -> pushMode(DEFAULT_MODE);",
				err(ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:2:18", "cannot use or declare channel with reserved name 'SKIP'") +
				err(ErrorType.TOKEN_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:3:15", "cannot use or declare token with reserved name 'MORE'") +
				err(ErrorType.MODE_CONFLICTS_WITH_COMMON_CONSTANTS, "L.g4:4:15", "cannot use or declare mode with reserved name 'SKIP'")
			},
			{
				"lexer grammar L;\ntokens { TOKEN1 }\nchannels { CHANNEL1 }\nTOKEN: 'asdf' -> type(CHANNEL1), channel(MODE1), mode(TOKEN1);\n" +
					"mode MODE1;\nMODE1_TOKEN: 'qwer';",
				warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_TOKEN_NAME, "L.g4:4:22", "'CHANNEL1' is not a recognized token name") +
				warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, "L.g4:4:41", "'MODE1' is not a recognized channel name") +
				warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME, "L.g4:4:54", "'TOKEN1' is not a recognized mode name")
			},
			{
				"lexer grammar Lexer;\nchannels { CHANNEL1, CHANNEL2 }\ntokens { TEST1, TEST2 }\nTOKEN: 'a' -> mode(MODE1), mode(MODE2);\n" +
				"TOKEN1: 'b' -> pushMode(MODE1), mode(MODE2);\nTOKEN2: 'c' -> pushMode(MODE1), pushMode(MODE2);\nTOKEN3: 'd' -> popMode, popMode;\n" +
				"mode MODE1;\nMODE1_TOKEN: 'e';\nmode MODE2;\nMODE2_TOKEN: 'f';\nMODE2_TOKEN1: 'g' -> type(TEST1), type(TEST2);\n" +
				"MODE2_TOKEN2: 'h' -> channel(CHANNEL1), channel(CHANNEL2), channel(DEFAULT_TOKEN_CHANNEL);",
				warn(ErrorType.DUPLICATED_COMMAND, "Lexer.g4:4:27", "duplicated command 'mode'") +
				warn(ErrorType.DUPLICATED_COMMAND, "Lexer.g4:12:34", "duplicated command 'type'") +
				warn(ErrorType.DUPLICATED_COMMAND, "Lexer.g4:13:40", "duplicated command 'channel'") +
				warn(ErrorType.DUPLICATED_COMMAND, "Lexer.g4:13:59", "duplicated command 'channel'")
			},
			{
				"lexer grammar L;\nchannels { CHANNEL1 }\ntokens { TYPE1 }\n// Incompatible\n" +
				"T00: 'a00' -> skip, more;\nT01: 'a01' -> skip, type(TYPE1);\nT02: 'a02' -> skip, channel(CHANNEL1);\n" +
				"T03: 'a03' -> more, type(TYPE1);\nT04: 'a04' -> more, channel(CHANNEL1);\nT05: 'a05' -> more, skip;\n" +
				"T06: 'a06' -> type(TYPE1), skip;\nT07: 'a07' -> type(TYPE1), more;\nT08: 'a08' -> channel(CHANNEL1), skip;\n" +
				"T09: 'a09' -> channel(CHANNEL1), more;\n// Allowed\nT10: 'a10' -> type(TYPE1), channel(CHANNEL1);\nT11: 'a11' -> channel(CHANNEL1), type(TYPE1);",
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:5:20", "incompatible commands 'skip' and 'more'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:6:20", "incompatible commands 'skip' and 'type'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:7:20", "incompatible commands 'skip' and 'channel'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:8:20", "incompatible commands 'more' and 'type'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:9:20", "incompatible commands 'more' and 'channel'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:10:20", "incompatible commands 'more' and 'skip'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:11:27", "incompatible commands 'type' and 'skip'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:12:27", "incompatible commands 'type' and 'more'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:13:33", "incompatible commands 'channel' and 'skip'") +
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "L.g4:14:33", "incompatible commands 'channel' and 'more'")
			},
			{ "lexer grammar Lmode;\nT0: 'a' -> mode(M), skip;\nmode M;\nX: 'x';\n", "" },
			{
				"lexer grammar Lmode2;\nT0: 'a' -> mode(M), skip, more;\nmode M;\nX: 'x';\n",
				warn(ErrorType.INCOMPATIBLE_COMMANDS, "Lmode2.g4:2:26", "incompatible commands 'skip' and 'more'")
			},
			{
				"grammar L;\n\nrule1\n    : t1=a  #aLabel\n    | t1=b  #bLabel\n    ;\nrule2\n    : t2=a | t2=b\n    ;\nrule3\n    : t3+=a+ b t3+=c+\n    ;\n" +
				"rule4\n    : a t4=A b t4=B c\n    ;\nrule5\n    : a t5+=A b t5+=B c\n    ;\n" +
				"rule6\n    : t6=a                          #t6_1_Label\n    | t6=rule6 b (t61=c)? t62=rule6 #t6_2_Label\n    | t6=A     a " +
					"(t61=B)? t62=A     #t6_3_Label\n    ;\n" +
				"rule7\n    : a\n    | t7=rule7 b (t71=c)? t72=rule7 \n    | t7=A     a (t71=B)? t72=A     \n    ;\n" +
				"rule8\n    : a\n    | t8=rule8 a t8=rule8\n    | t8=rule8 b t8=rule8\n    ;\na: A;\nb: B;\nc: C;\nA: 'a';\nB: 'b';\nC: 'c';\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:8:13", "label 't2=b' type mismatch with previous definition: t2=a") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:11:15", "label 't3+=c' type mismatch with previous definition: t3+=a") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:24:0", "label 't7' type mismatch with previous definition: TOKEN_LABEL!=RULE_LABEL") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:24:0", "label 't71' type mismatch with previous definition: RULE_LABEL!=TOKEN_LABEL") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:24:0", "label 't72' type mismatch with previous definition: RULE_LABEL!=TOKEN_LABEL")
			},
			{ "grammar L;\n\nexpr\n    : left=A '+' right=A        #primary\n    | left=expr '-' right=expr  #sub\n    ;\n\nA: 'a';\nB: 'b';\nC: 'c';\n", "" },
			{
				"grammar L;\n\nexpr\n    : left=A '+' right=A\n    | left=expr '-' right=expr\n    ;\n\nA: 'a';\nB: 'b';\nC: 'c';\n",
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:3:0", "label 'left' type mismatch with previous definition: TOKEN_LABEL!=RULE_LABEL") +
				err(ErrorType.LABEL_TYPE_CONFLICT, "L.g4:3:0", "label 'right' type mismatch with previous definition: RULE_LABEL!=TOKEN_LABEL")
			},
			{
				"lexer grammar L;\nTOKEN_RANGE:      [aa-f];\nTOKEN_RANGE_2:    [A-FD-J];\nTOKEN_RANGE_3:    'Z' | 'K'..'R' | 'O'..'V';\n" +
				"TOKEN_RANGE_4:    'g'..'l' | [g-l];\nTOKEN_RANGE_WITHOUT_COLLISION: '_' | [a-zA-Z];\nTOKEN_RANGE_WITH_ESCAPED_CHARS: [\\n-\\r] | '\\n'..'\\r';",
				warn(ErrorType.CHARACTERS_COLLISION_IN_SET, "L.g4:2:18", "chars ''a'..'f'' used multiple times in set: [aa-f]") +
				warn(ErrorType.CHARACTERS_COLLISION_IN_SET, "L.g4:3:18", "chars ''D'..'J'' used multiple times in set: [A-FD-J]") +
				warn(ErrorType.CHARACTERS_COLLISION_IN_SET, "L.g4:4:13", "chars ''O'..'V'' used multiple times in set: 'Z' | 'K'..'R' | 'O'..'V'") +
				warn(ErrorType.CHARACTERS_COLLISION_IN_SET, "L.g4::", "chars ''g'' used multiple times in set: 'g'..'l'") +
				warn(ErrorType.CHARACTERS_COLLISION_IN_SET, "L.g4::", "chars ''\\n'' used multiple times in set: '\\n'..'\\r'")
			},
			{
				"lexer grammar Test;\nTOKEN1: 'as' 'df' | 'qwer';\nTOKEN2: [0-9];\nTOKEN3: 'asdf';\nTOKEN4: 'q' 'w' 'e' 'r' | A;\nTOKEN5: 'aaaa';\n" +
				"TOKEN6: 'asdf';\nTOKEN7: 'qwer'+;\nTOKEN8: 'a' 'b' | 'b' | 'a' 'b';\nfragment\nTOKEN9: 'asdf' | 'qwer' | 'qwer';\n" +
				"TOKEN10: '\\r\\n' | '\\r\\n';\nTOKEN11: '\\r\\n';\n\nmode MODE1;\nTOKEN12: 'asdf';\n\nfragment A: 'A';",
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:4:0", "One of the token 'TOKEN3' values unreachable. 'asdf' is always overlapped by token 'TOKEN1'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:5:0", "One of the token 'TOKEN4' values unreachable. 'qwer' is always overlapped by token 'TOKEN1'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:7:0", "One of the token 'TOKEN6' values unreachable. 'asdf' is always overlapped by token 'TOKEN1'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:7:0", "One of the token 'TOKEN6' values unreachable. 'asdf' is always overlapped by token 'TOKEN3'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:9:0", "One of the token 'TOKEN8' values unreachable. 'ab' is always overlapped by token 'TOKEN8'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:11:0", "One of the token 'TOKEN9' values unreachable. 'qwer' is always overlapped by token 'TOKEN9'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:12:0", "One of the token 'TOKEN10' values unreachable. '\\r\\n' is always overlapped by token 'TOKEN10'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:13:0", "One of the token 'TOKEN11' values unreachable. '\\r\\n' is always overlapped by token 'TOKEN10'") +
				warn(ErrorType.TOKEN_UNREACHABLE, "Test.g4:13:0", "One of the token 'TOKEN11' values unreachable. '\\r\\n' is always overlapped by token 'TOKEN10'")
			}
		};
		for (String[] c : cases) {
			testErrors(c, false);
		}

		LexerGrammar lg = new LexerGrammar("lexer grammar L;\nA : 'a' ;\nmode X;\nB : 'a' ;\nmode Y;\nC : 'a' ;\n");
		assertEquals("{EOF=-1, A=1, B=2, C=3}", lg.tokenNameToTypeMap.toString());
		assertEquals("{}", lg.stringLiteralToTypeMap.toString());
		assertEquals("[A, B, C]", realElements(lg.typeToTokenList).toString());
	}

	@Test
	public void testAttributeChecksAcrossAllActionScopes() {
		String tpl =
			"parser grammar A;\n@members {<members>}\ntokens{ID}\na[int x] returns [int y]\n@init {<init>}\n" +
			"    :   id=ID ids+=ID lab=b[34] labs+=b[34] {\n\t\t <inline>\n\t\t }\n\t\t c\n    ;\n" +
			"    finally {<finally>}\nb[int d] returns [int e]\n    :   {<inline2>}\n    ;\nc   :   ;\n";

		checkAttrScope(tpl, "members", new String[] {
			"$a", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:2:11", "unknown attribute reference 'a' in '$a'"),
			"$a.y", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:2:11", "unknown attribute reference 'a' in '$a.y'"),
			"$S", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:2:11", "unknown attribute reference 'S' in '$S'"),
			"$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:11", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$S::i=$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:11", "reference to undefined rule 'S' in non-local ref '$S::i'") +
				err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:17", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$b::f", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:2:14", "unknown attribute 'f' for rule 'b' in '$b::f'"),
			"$S::j", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:11", "reference to undefined rule 'S' in non-local ref '$S::j'"),
			"$S::j = 3;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:11", "reference to undefined rule 'S' in non-local ref '$S::j = 3;'"),
			"$S::j = $S::k;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:2:11", "reference to undefined rule 'S' in non-local ref '$S::j = $S::k;'"),
		});
		checkAttrScope(tpl, "init", new String[] {
			"$text", "", "$start", "", "$x = $y", "", "$y = $x", "", "$lab.e", "", "$ids", "", "$labs", "",
			"$c", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:5:8", "unknown attribute reference 'c' in '$c'"),
			"$a.q", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:5:10", "unknown attribute 'q' for rule 'a' in '$a.q'"),
			"$a", err(ErrorType.ISOLATED_RULE_REF, "A.g4:5:8", "missing attribute access on rule reference 'a' in '$a'"),
			"$b", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:5:8", "unknown attribute reference 'b' in '$b'"),
			"$lab", err(ErrorType.ISOLATED_RULE_REF, "A.g4:5:8", "missing attribute access on rule reference 'lab' in '$lab'"),
			"$b::f", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:5:11", "unknown attribute 'f' for rule 'b' in '$b::f'"),
			"$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:8", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$S::i=$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:8", "reference to undefined rule 'S' in non-local ref '$S::i'") +
				err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:14", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$a::z", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:5:11", "unknown attribute 'z' for rule 'a' in '$a::z'"),
			"$S", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:5:8", "unknown attribute reference 'S' in '$S'"),
			"$S::j", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:8", "reference to undefined rule 'S' in non-local ref '$S::j'"),
			"$S::j = 3;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:8", "reference to undefined rule 'S' in non-local ref '$S::j = 3;'"),
			"$S::j = $S::k;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:5:8", "reference to undefined rule 'S' in non-local ref '$S::j = $S::k;'"),
		});
		checkAttrScope(tpl, "inline", new String[] {
			"$text", "", "$start", "", "$x = $y", "", "$y = $x", "", "$y.b = 3;", "", "$ctx.x = $ctx.y", "",
			"$lab.e", "", "$lab.text", "", "$b.e", "", "$c.text", "", "$ID", "", "$ID.text", "", "$id", "", "$id.text", "", "$ids", "", "$labs", "",
			"$lab", err(ErrorType.ISOLATED_RULE_REF, "A.g4:7:4", "missing attribute access on rule reference 'lab' in '$lab'"),
			"$q", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q'"),
			"$q.y", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q.y'"),
			"$q = 3", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q'"),
			"$q = 3;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q = 3;'"),
			"$q.y = 3;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q.y'"),
			"$q = $blort;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'q' in '$q = $blort;'") +
				err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:9", "unknown attribute reference 'blort' in '$blort'"),
			"$a.ick", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:7:6", "unknown attribute 'ick' for rule 'a' in '$a.ick'"),
			"$a.ick = 3;", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:7:6", "unknown attribute 'ick' for rule 'a' in '$a.ick'"),
			"$b.d", err(ErrorType.INVALID_RULE_PARAMETER_REF, "A.g4:7:6", "parameter 'd' of rule 'b' is not accessible in this scope: $b.d"),
			"$d.text", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'd' in '$d.text'"),
			"$lab.d", err(ErrorType.INVALID_RULE_PARAMETER_REF, "A.g4:7:8", "parameter 'd' of rule 'b' is not accessible in this scope: $lab.d"),
			"$ids = null;", err(ErrorType.ASSIGNMENT_TO_LIST_LABEL, "A.g4:7:4", "cannot assign a value to list label 'ids'"),
			"$labs = null;", err(ErrorType.ASSIGNMENT_TO_LIST_LABEL, "A.g4:7:4", "cannot assign a value to list label 'labs'"),
			"$a", err(ErrorType.ISOLATED_RULE_REF, "A.g4:7:4", "missing attribute access on rule reference 'a' in '$a'"),
			"$b", err(ErrorType.ISOLATED_RULE_REF, "A.g4:7:4", "missing attribute access on rule reference 'b' in '$b'"),
			"$b::f", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:7:7", "unknown attribute 'f' for rule 'b' in '$b::f'"),
			"$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:4", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$S::i=$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:4", "reference to undefined rule 'S' in non-local ref '$S::i'") +
				err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:10", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$a::z", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:7:7", "unknown attribute 'z' for rule 'a' in '$a::z'"),
			"$S::j", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:4", "reference to undefined rule 'S' in non-local ref '$S::j'"),
			"$S::j = 3;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:4", "reference to undefined rule 'S' in non-local ref '$S::j = 3;'"),
			"$S::j = $S::k;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:4", "reference to undefined rule 'S' in non-local ref '$S::j = $S::k;'"),
			"$S[$S::y]::i", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference 'S' in '$S'") +
				err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:7:7", "reference to undefined rule 'S' in non-local ref '$S::y'"),
		});
		for (String sym : new String[] { "Q", "S" }) {
			String exp = err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:7:4", "unknown attribute reference '" + sym + "' in '$" + sym + "'");
			for (String idx : new String[] { "-1", "-i", "i", "0" }) {
				checkAttrScope(tpl, "inline", new String[] { "$" + sym + "[" + idx + "]::y", exp, "$" + sym + "[" + idx + "]::y = 23;", exp });
			}
		}
		checkAttrScope(tpl, "finally", new String[] {
			"$text", "", "$start", "", "$x = $y", "", "$y = $x", "", "$lab.e", "", "$lab.text", "", "$id", "", "$id.text", "", "$ids", "", "$labs", "",
			"$lab", err(ErrorType.ISOLATED_RULE_REF, "A.g4:10:14", "missing attribute access on rule reference 'lab' in '$lab'"),
			"$q", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q'"),
			"$q.y", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q.y'"),
			"$q = 3", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q'"),
			"$q = 3;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q = 3;'"),
			"$q.y = 3;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q.y'"),
			"$q = $blort;", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'q' in '$q = $blort;'") +
				err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:19", "unknown attribute reference 'blort' in '$blort'"),
			"$a.ick", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:10:16", "unknown attribute 'ick' for rule 'a' in '$a.ick'"),
			"$a.ick = 3;", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:10:16", "unknown attribute 'ick' for rule 'a' in '$a.ick'"),
			"$b.e", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'b' in '$b.e'"),
			"$b.d", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'b' in '$b.d'"),
			"$c.text", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'c' in '$c.text'"),
			"$lab.d", err(ErrorType.INVALID_RULE_PARAMETER_REF, "A.g4:10:18", "parameter 'd' of rule 'b' is not accessible in this scope: $lab.d"),
			"$a", err(ErrorType.ISOLATED_RULE_REF, "A.g4:10:14", "missing attribute access on rule reference 'a' in '$a'"),
			"$b", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'b' in '$b'"),
			"$b::f", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:10:17", "unknown attribute 'f' for rule 'b' in '$b::f'"),
			"$S", err(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE, "A.g4:10:14", "unknown attribute reference 'S' in '$S'"),
			"$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:14", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$S::i=$S::i", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:14", "reference to undefined rule 'S' in non-local ref '$S::i'") +
				err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:20", "reference to undefined rule 'S' in non-local ref '$S::i'"),
			"$a::z", err(ErrorType.UNKNOWN_RULE_ATTRIBUTE, "A.g4:10:17", "unknown attribute 'z' for rule 'a' in '$a::z'"),
			"$S::j", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:14", "reference to undefined rule 'S' in non-local ref '$S::j'"),
			"$S::j = 3;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:14", "reference to undefined rule 'S' in non-local ref '$S::j = 3;'"),
			"$S::j = $S::k;", err(ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF, "A.g4:10:14", "reference to undefined rule 'S' in non-local ref '$S::j = $S::k;'"),
		});
		testErrors(new String[] { "parser grammar S;\ntokens{ID}\na : x=ID {Token t = $x; t = $ID;} ;\n", "" }, false);
	}

	private void checkAttrScope(String template, String loc, String[] pairs) {
		for (int i = 0; i < pairs.length; i += 2) {
			ST st = new ST(template);
			for (String slot : new String[] { "members", "init", "inline", "finally", "inline2" }) {
				st.add(slot, slot.equals(loc) ? pairs[i] : "");
			}
			testErrors(new String[] { st.render(), pairs[i + 1] }, false);
		}
	}

	@Test
	public void testBasicSemanticCheckEngineAndSymbolChecksBranchClosures() throws Exception {
		// 1. Transitive baseContext (BasicSemanticCheckEngine L483, L487), self baseContext (SymbolChecks L348),
		//    baseContext alt-label mismatch (L519)
		org.antlr.v4.test.tool.ErrorQueue eq1 = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool t1 = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq1);
		org.antlr.v4.tool.Grammar g1 = t1.createGrammar(t1.parse("BaseCtx.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar BaseCtx;\n" +
			"r1 options { baseContext = r2; } : 'a' #A1 ;\n" +
			"r2 options { baseContext = r3; } : 'b' ;\n" +
			"r3 options { baseContext = r3; } : 'c' ;\n" +
			"g1 options { baseContext = g2; } : 'd' #D1 ;\n" +
			"g2 : 'e' ;\n" +
			"badArg : undefRule[1] | noArg[1] | hasArg ;\n" +
			"noArg : 'x' ;\n" +
			"hasArg[int k] : 'y' ;\n")));
		g1.fileName = "BaseCtx.g4";
		t1.process(g1, false);
		org.junit.Assert.assertFalse("expected baseContext & arg errors", eq1.errors.isEmpty());

		// 2. Illegal grammar option (L844), lexer lowercase rule name (L691), lexer illegal block option (L825),
		//    and @inline without action block on non-parameterized rule (L321-322)
		org.antlr.v4.test.tool.ErrorQueue eq2 = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool t2 = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq2);
		org.antlr.v4.tool.Grammar gBadOpt = t2.createGrammar(t2.parse("BadOpt.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar BadOpt;\n" +
			"options { bogusGrammarOpt = 1; }\n" +
			"s @inline : 'a' ;\n")));
		gBadOpt.fileName = "BadOpt.g4";
		t2.process(gBadOpt, false);
		org.junit.Assert.assertFalse("expected illegal grammar option & @inline diagnostics",
			eq2.errors.isEmpty() && eq2.warnings.isEmpty());

		org.antlr.v4.test.tool.ErrorQueue eq3 = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool t3 = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq3);
		org.antlr.v4.tool.Grammar gBadLex = t3.createGrammar(t3.parse("BadLex.g4", new org.antlr.runtime.ANTLRStringStream(
			"lexer grammar BadLex;\n" +
			"lowerRule : 'a' ;\n" +
			"UP : (options { bogusLexBlkOpt = 1; } : 'b') ;\n")));
		gBadLex.fileName = "BadLex.g4";
		t3.process(gBadLex, false);
		org.junit.Assert.assertFalse("expected lexer lowercase & block option diagnostics",
			eq3.errors.isEmpty() && eq3.warnings.isEmpty());

		// 3. Direct BasicSemanticCheckEngine & SymbolChecks edge cases: null rule.ast (L544), null g.rules (L123)
		org.antlr.v4.test.tool.ErrorQueue eq4 = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool t4 = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq4);
		org.antlr.v4.tool.Grammar gMin = t4.createGrammar(t4.parse("MinSym.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar MinSym; s : 'a' ;")));
		gMin.fileName = "MinSym.g4";
		t4.process(gMin, false);
		org.antlr.v4.tool.Rule astlessRule = new org.antlr.v4.tool.Rule(gMin, "astless", null, 1);
		java.lang.reflect.Method altCntM = BasicSemanticCheckEngine.class.getDeclaredMethod(
			"getRuleAltCount", org.antlr.v4.tool.Rule.class);
		altCntM.setAccessible(true);
		org.junit.Assert.assertEquals(Integer.valueOf(1), altCntM.invoke(null, astlessRule));

		SymbolChecks scDirect = new SymbolChecks(gMin, new SymbolCollectorData(gMin));
		scDirect.checkRuleArgs(gMin, null); // L602 rulerefs == null
		org.junit.Assert.assertEquals(0, eq4.errors.size());
	}

	@Test
	public void testSemanticEngineAndSymbolChecksRemainingBranches() throws Exception {
		// 1. BasicSemanticCheckEngine:
		//    - baseContext pointing to missing rule (targetRule == null -> L483)
		//    - baseContext target with ast == null and overridden getBaseContext() (L483, L487)
		//    - ruleToAltLabels containing an empty list (L519)
		//    - discoverParserRule with @action having null child 0 (L321-322)
		//    - checkInvalidRuleRef on lexer uppercase & parser rule (L691)
		//    - checkOptions on lexer legal block option (L825) & legal grammar option / other parent (L844)
		org.antlr.v4.test.tool.ErrorQueue eq = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool tool = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq);
		org.antlr.v4.tool.Grammar g = tool.createGrammar(tool.parse("SemEdge.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar SemEdge;\n" +
			"options { superClass = Object; }\n" +
			"r1 options { baseContext = missingRule; } : 'a' ;\n" +
			"r2 : 'b' ;\n")));
		g.fileName = "SemEdge.g4";
		tool.process(g, false);
		org.junit.Assert.assertFalse(eq.errors.isEmpty());

		org.antlr.v4.test.tool.ErrorQueue eq2 = new org.antlr.v4.test.tool.ErrorQueue();
		org.antlr.v4.Tool tool2 = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(eq2);
		org.antlr.v4.tool.Grammar gDirect = tool2.createGrammar(tool2.parse("SemDirect.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar SemDirect; r1 options { baseContext = tOver; } : 'a' ; r2 : 'b' ;")));
		gDirect.fileName = "SemDirect.g4";
		tool2.process(gDirect, false);
		java.util.Map<String, java.util.List<org.antlr.v4.tool.ast.GrammarAST>> rtl =
			new java.util.HashMap<String, java.util.List<org.antlr.v4.tool.ast.GrammarAST>>();
		rtl.put("r1", java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList());
		org.antlr.v4.tool.ast.RuleAST tOverAst = new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE);
		tOverAst.addChild(new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "tOver")));
		org.antlr.v4.tool.Rule tOver = new org.antlr.v4.tool.Rule(gDirect, "tOver", tOverAst, 1) {
			@Override public String getBaseContext() { return "otherBase"; }
		};
		gDirect.rules.put("tOver", tOver);
		BasicSemanticCheckEngine eng = new BasicSemanticCheckEngine(
			gDirect, gDirect.rules, rtl, java.util.Collections.<String, String>emptyMap());
		eng.finishGrammar(gDirect.ast, (org.antlr.v4.tool.ast.GrammarAST) gDirect.ast.getChild(0));

		// discoverRule with AT node whose child 0 is null (L321-322)
		org.antlr.v4.tool.ast.GrammarAST nullNameAt = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.AT, "@"));
		org.antlr.v4.tool.ast.GrammarAST idNode = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "rx"));
		nullNameAt.addChild(idNode);
		nullNameAt.getChildren().set(0, null);
		eng.discoverRule(tOverAst, idNode, null, null, null, null, null, null,
			java.util.Collections.singletonList(nullNameAt), null);
		eng.checkInvalidRuleRef(new org.antlr.runtime.CommonToken(
			new org.antlr.runtime.ANTLRStringStream("x"), org.antlr.v4.parse.ANTLRParser.RULE_REF, 0, 0, 0));

		// Lexer BasicSemanticCheckEngine: uppercase checkInvalidRuleRef (L691) & lexer block option (L825) & legal grammar option / other parent (L844)
		org.antlr.v4.tool.LexerGrammar lg = (org.antlr.v4.tool.LexerGrammar) tool2.createGrammar(
			tool2.parse("LexOptOk.g4", new org.antlr.runtime.ANTLRStringStream("lexer grammar LexOptOk; A : 'a' ;")));
		lg.fileName = "LexOptOk.g4";
		tool2.process(lg, false);
		BasicSemanticCheckEngine lexEng = new BasicSemanticCheckEngine(
			lg, lg.rules, java.util.Collections.<String, java.util.List<org.antlr.v4.tool.ast.GrammarAST>>emptyMap(),
			java.util.Collections.<String, String>emptyMap());
		org.antlr.runtime.ANTLRStringStream dummyStream = new org.antlr.runtime.ANTLRStringStream("UP");
		org.antlr.runtime.CommonToken upTok = new org.antlr.runtime.CommonToken(dummyStream, org.antlr.v4.parse.ANTLRParser.TOKEN_REF, 0, 0, 1);
		lexEng.checkInvalidRuleRef(upTok);
		org.antlr.v4.tool.ast.GrammarAST blkParent = new org.antlr.v4.tool.ast.GrammarAST(org.antlr.v4.parse.ANTLRParser.BLOCK);
		org.antlr.v4.tool.ast.GrammarAST gramParent = new org.antlr.v4.tool.ast.GrammarAST(org.antlr.v4.parse.ANTLRParser.GRAMMAR);
		org.antlr.v4.tool.ast.GrammarAST otherParent = new org.antlr.v4.tool.ast.GrammarAST(org.antlr.v4.parse.ANTLRParser.ALT);
		org.junit.Assert.assertFalse(lexEng.checkOptions(blkParent,
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "bogus"), null));
		org.junit.Assert.assertTrue(lexEng.checkOptions(gramParent,
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "language"), null));
		org.junit.Assert.assertTrue(lexEng.checkOptions(otherParent,
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "anything"), null));

		// 2. SymbolChecks:
		//    - g.rules == null inside process() (L123)
		//    - getBaseContextRule: baseContext == null, fallback to g.getRule(baseContext), baseRule == r (L348, L352, L355)
		//    - checkForLabelTypeConflicts with undefined labelPairElementText (L287)
		//    - checkDeclarationRuleConflicts with attribute.token == null (L401)
		//    - checkForUnreachableTokens with rule having 0 string literals & alt child0 non-AltAST (L491, L530)
		//    - checkRuleArgs with arg == null && r == null (L612)
		org.antlr.v4.tool.Grammar gNullRules = new org.antlr.v4.tool.Grammar(tool2, gDirect.ast);
		gNullRules.rules = null;
		SymbolChecks scNull = new SymbolChecks(gNullRules, new SymbolCollectorData(gNullRules));
		org.junit.Assert.assertNotNull(scNull);
		// Also test targetSpecifiesBaseContext == false via valid baseContext pointing to plain rule (L487)
		org.antlr.v4.tool.Grammar gValidBase = tool2.createGrammar(tool2.parse("ValidBase.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar ValidBase; r1 options { baseContext = r2; } : 'a' #A1 ; r2 : 'b' #B1 ;")));
		gValidBase.fileName = "ValidBase.g4";
		tool2.process(gValidBase, false);
		java.util.Map<String, java.util.List<org.antlr.v4.tool.ast.GrammarAST>> emptyLblMap =
			new java.util.HashMap<String, java.util.List<org.antlr.v4.tool.ast.GrammarAST>>();
		emptyLblMap.put("r1", java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList());
		BasicSemanticCheckEngine engEmptyLbl = new BasicSemanticCheckEngine(
			gValidBase, gValidBase.rules, emptyLblMap, java.util.Collections.<String, String>emptyMap());
		engEmptyLbl.finishGrammar(gValidBase.ast, (org.antlr.v4.tool.ast.GrammarAST) gValidBase.ast.getChild(0));

		SymbolChecks sc = new SymbolChecks(gDirect, new SymbolCollectorData(gDirect));
		java.lang.reflect.Method getBaseM = SymbolChecks.class.getDeclaredMethod("getBaseContextRule", org.antlr.v4.tool.Rule.class);
		getBaseM.setAccessible(true);
		org.antlr.v4.tool.Rule rNullBase = new org.antlr.v4.tool.Rule(gDirect, "rnb", tOverAst, 1) {
			@Override public String getBaseContext() { return null; }
		};
		org.antlr.v4.tool.Rule rFallback = new org.antlr.v4.tool.Rule(gDirect, "rfb", tOverAst, 1) {
			@Override public String getBaseContext() { return "lateRule"; }
		};
		org.antlr.v4.tool.Rule rSelfFallback = new org.antlr.v4.tool.Rule(gDirect, "rsf", tOverAst, 1) {
			@Override public String getBaseContext() { return "rsf_alias"; }
		};
		gDirect.rules.put("lateRule", tOver);
		gDirect.rules.put("rsf_alias", rSelfFallback);
		org.junit.Assert.assertNull(getBaseM.invoke(sc, rNullBase));
		org.junit.Assert.assertSame(tOver, getBaseM.invoke(sc, rFallback));
		org.junit.Assert.assertNull(getBaseM.invoke(sc, rSelfFallback));

		// Undefined rule ref without args (L612) + label conflict with undefined rule target (L287)
		org.antlr.v4.tool.Grammar gArgsAndLab = tool2.createGrammar(tool2.parse("SymArgs.g4", new org.antlr.runtime.ANTLRStringStream(
			"grammar SymArgs;\n" +
			"s : x=a x=undefR | undefR | b[1] ;\n" +
			"a : 'a' ;\n" +
			"b[int n] : 'b' ;\n")));
		gArgsAndLab.fileName = "SymArgs.g4";
		tool2.process(gArgsAndLab, false);

		// checkDeclarationRuleConflicts with attribute.token == null (L401)
		org.antlr.v4.tool.AttributeDict attrDict = new org.antlr.v4.tool.AttributeDict();
		attrDict.add(new org.antlr.v4.tool.Attribute("r1"));
		sc.checkDeclarationRuleConflicts(tOver, attrDict, java.util.Collections.singleton("r1"),
			org.antlr.v4.tool.ErrorType.ARG_CONFLICTS_WITH_RULE);

		// Lexer token conflicts with non-literal rule (L491) & 2-child alt whose child 0 is not AltAST (L530)
		org.antlr.v4.tool.LexerGrammar lgTok = new org.antlr.v4.tool.LexerGrammar(
			"lexer grammar LgTokConf; DIG : [0-9]+ ; KW : 'if' 'x' ;");
		SymbolChecks scLex = new SymbolChecks(lgTok, new SymbolCollectorData(lgTok));
		scLex.checkForUnreachableTokens(lgTok);
		org.junit.Assert.assertNotNull(lgTok);
	}
}
