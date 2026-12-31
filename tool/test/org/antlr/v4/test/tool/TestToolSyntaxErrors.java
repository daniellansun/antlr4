/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorType;
import org.junit.Assert;
import org.junit.Test;

public class TestToolSyntaxErrors extends BaseTest {

	private static String err(ErrorType type, String rest) {
		return "error(" + type.code + "): " + rest + "\n";
	}

	private static String warn(ErrorType type, String rest) {
		return "warning(" + type.code + "): " + rest + "\n";
	}

	@Test
	public void AllErrorCodesDistinct() {
		ErrorType[] errorTypes = ErrorType.class.getEnumConstants();
		for (int i = 0; i < errorTypes.length; i++) {
			for (int j = i + 1; j < errorTypes.length; j++) {
				Assert.assertNotEquals(errorTypes[i].code, errorTypes[j].code);
			}
		}
	}

	@Test
	public void testSyntaxAndStructureErrors() {
		String[] cases = {
			"grammar A;\n",
			err(ErrorType.NO_RULES, "A.g4::: grammar 'A' has no rules"),

			"lexer grammar A;\n",
			err(ErrorType.NO_RULES, "A.g4::: grammar 'A' has no rules"),

			"A;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:1:0: syntax error: 'A' came as a complete surprise to me"),

			"grammar ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:1:8: syntax error: ';' came as a complete surprise to me while looking for an identifier"),

			"grammar A\na : ID ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:0: syntax error: missing SEMI at 'a'"),

			"grammar A;\na : ID ;;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:8: syntax error: ';' came as a complete surprise to me"),

			"grammar A;;\na : ID ;\n",
			err(ErrorType.SYNTAX_ERROR, "A;.g4:1:10: syntax error: ';' came as a complete surprise to me"),

			"grammar A;\na @init : ID ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:8: syntax error: mismatched input ':' expecting ACTION while matching rule preamble"),

			"grammar A;\na  ( A | B ) D ;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:3: syntax error: '(' came as a complete surprise to me while matching rule preamble") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:11: syntax error: mismatched input ')' expecting SEMI while matching a rule") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:15: syntax error: mismatched input ';' expecting COLON while matching a lexer rule"),

			"grammar A;\na : : A ;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:4: syntax error: ':' came as a complete surprise to me while matching alternative"),

			"grammar A;\na : A \nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:3:0: syntax error: unterminated rule (missing ';') detected at 'b :' while looking for rule element"),

			"lexer grammar A;\nA : 'a' \nB : 'b' ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:3:0: syntax error: unterminated rule (missing ';') detected at 'B :' while looking for lexer rule element"),

			"grammar A;\na : A \nb[int i] returns [int y] : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:3:9: syntax error: unterminated rule (missing ';') detected at 'returns int y' while looking for rule element"),

			"grammar A;\na : b \n  catch [Exception e] {...}\nb : B ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:4: syntax error: unterminated rule (missing ';') detected at 'b catch' while looking for rule element"),

			"grammar A;\na : A \n  catch [Exception e] {...}\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:4: syntax error: unterminated rule (missing ';') detected at 'A catch' while looking for rule element"),

			"grammar A;\na @ options {k=1;} : A ;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:4: syntax error: 'options {' came as a complete surprise to me while looking for an identifier"),

			"grammar A;\na } : A ;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:2: syntax error: '}' came as a complete surprise to me while matching rule preamble"),

			"grammar A;\na : A ;\nmode foo;\nb : B ;",
			err(ErrorType.SYNTAX_ERROR, "A.g4:4:0: syntax error: 'b' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:4:6: syntax error: mismatched input ';' expecting COLON while matching a lexer rule"),

			"grammar A;\na : 'x\n  ;\n",
			err(ErrorType.UNTERMINATED_STRING_LITERAL, "A.g4:2:4: unterminated string literal"),

			"grammar A;\n_a : 'x' ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:0: syntax error: '_' came as a complete surprise to me"),

			"grammar A;\noptions {}\na : 'x' ;\n", "",
			"grammar A;\na options{} : 'x' ;\n", "",
			"grammar A;\na : (options{} : 'x') ;\n", "",
			"grammar A;\ntokens {}\na : 'x' ;\n", "",

			"lexer grammar A;\nWHITESPACE : (\" \" | \"\\t\" | \"\\n\" | \"\\r\" | \"\\f\");\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:14: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:16: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:20: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:21: syntax error: '\\' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:23: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:27: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:28: syntax error: '\\' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:30: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:34: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:35: syntax error: '\\' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:37: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:41: syntax error: '\"' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:42: syntax error: '\\' came as a complete surprise to me") +
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:44: syntax error: '\"' came as a complete surprise to me"),
		};
		super.testErrors(cases, true);
	}

	@Test
	public void testLexerCommandsEscapesAndCharSets() {
		String[] cases = {
			"grammar A;\ntokens{Foo}\nb : Foo ;\nX : 'foo1' -> popmode;\nY : 'foo2' -> token(Foo);",
			err(ErrorType.INVALID_LEXER_COMMAND, "A.g4:4:14: lexer command 'popmode' does not exist or is not supported by the current target") +
			err(ErrorType.INVALID_LEXER_COMMAND, "A.g4:5:14: lexer command 'token' does not exist or is not supported by the current target"),

			"grammar A;\ntokens{Foo}\nb : Foo ;\nX : 'foo1' -> popMode(Foo);\nY : 'foo2' -> type;",
			err(ErrorType.UNWANTED_LEXER_COMMAND_ARGUMENT, "A.g4:4:14: lexer command 'popMode' does not take any arguments") +
			err(ErrorType.MISSING_LEXER_COMMAND_ARGUMENT, "A.g4:5:14: missing argument for lexer command 'type'"),

			"grammar A;\nstat : 'start' CharacterLiteral 'end' EOF;\n\n// Lexer\n\nCharacterLiteral\n" +
			"    :   '\\'' SingleCharacter '\\''\n" +
			"    |   '\\'' ~[\\r\\n] {notifyErrorListeners(\"unclosed character literal\");}\n    ;\n\n" +
			"fragment\nSingleCharacter\n    :   ~['\\\\\\r\\n]\n    ;\n\nWS   : [ \\r\\t\\n]+ -> skip ;\n",
			"",

			"lexer grammar A;\nSTRING : '\\\"' '\\\"' 'x' ;",
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "A.g4:2:10: invalid escape sequence '\\\"'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "A.g4:2:15: invalid escape sequence '\\\"'"),

			"lexer grammar A;\nNORMAL_ESCAPE : '\\b \\t \\n \\f \\r \\' \\\\';\nUNICODE_ESCAPE : '\\u0001 \\u00A1 \\u00a1 \\uaaaa \\uAAAA';\n",
			"",

			"lexer grammar A;\nRULE : 'Foo \\uAABG \\x \\u';\n",
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "A.g4:2:12: invalid escape sequence '\\uAABG'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "A.g4:2:19: invalid escape sequence '\\x'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "A.g4:2:22: invalid escape sequence '\\u'") +
			warn(ErrorType.EPSILON_TOKEN, "A.g4:2:0: non-fragment lexer rule 'RULE' can match the empty string"),

			"lexer grammar T;\nError0: '''test''';\nError1: '' 'test';\nError2: 'test' '';\nError3: '';\nNotError: ' ';",
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "T.g4:2:8: string literals and sets cannot be empty: ''") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "T.g4:2:16: string literals and sets cannot be empty: ''") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "T.g4:3:8: string literals and sets cannot be empty: ''") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "T.g4:4:15: string literals and sets cannot be empty: ''") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "T.g4:5:8: string literals and sets cannot be empty: ''"),

			"lexer grammar Test;\n" +
			"INVALID_STRING_LITERAL:       '\\\"' | '\\]' | '\\u24';\n" +
			"INVALID_STRING_LITERAL_RANGE: 'GH'..'LM';\n" +
			"INVALID_CHAR_SET:             [\\u24\\uA2][\\{];\n" +
			"EMPTY_STRING_LITERAL_RANGE:   'F'..'A' | 'Z';\n" +
			"EMPTY_CHAR_SET:               [f-az][];\n" +
			"START_HYPHEN_IN_CHAR_SET:     [-z];\n" +
			"END_HYPHEN_IN_CHAR_SET:       [a-];\n" +
			"SINGLE_HYPHEN_IN_CHAR_SET:    [-];\n" +
			"VALID_STRING_LITERALS:        '\\u1234' | '\\t' | '\\'';\n" +
			"VALID_CHAR_SET:               [`\\-=\\]];",
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:2:31: invalid escape sequence '\\\"'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:2:38: invalid escape sequence '\\]'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:2:45: invalid escape sequence '\\u24'") +
			err(ErrorType.INVALID_LITERAL_IN_LEXER_SET, "Test.g4:3:30: multi-character literals are not allowed in lexer sets: 'GH'") +
			err(ErrorType.INVALID_LITERAL_IN_LEXER_SET, "Test.g4:3:36: multi-character literals are not allowed in lexer sets: 'LM'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:4:30: invalid escape sequence '\\u24\\u'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:4:40: invalid escape sequence '\\{'") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "Test.g4:5:33: string literals and sets cannot be empty: 'F'..'A'") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "Test.g4:6:30: string literals and sets cannot be empty: 'f'..'a'") +
			err(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, "Test.g4:6:36: string literals and sets cannot be empty: []") +
			warn(ErrorType.EPSILON_TOKEN, "Test.g4:2:0: non-fragment lexer rule 'INVALID_STRING_LITERAL' can match the empty string") +
			warn(ErrorType.EPSILON_TOKEN, "Test.g4:3:0: non-fragment lexer rule 'INVALID_STRING_LITERAL_RANGE' can match the empty string"),

			"lexer grammar Test;\n" +
			"INVALID_EXTENDED_UNICODE_EMPTY: [\\u{}];\n" +
			"INVALID_EXTENDED_UNICODE_NOT_TERMINATED: [\\u{];\n" +
			"INVALID_EXTENDED_UNICODE_TOO_LONG: [\\u{110000}];\n" +
			"INVALID_UNICODE_PROPERTY_EMPTY: [\\p{}];\n" +
			"INVALID_UNICODE_PROPERTY_NOT_TERMINATED: [\\p{];\n" +
			"INVALID_INVERTED_UNICODE_PROPERTY_EMPTY: [\\P{}];\n" +
			"INVALID_UNICODE_PROPERTY_UNKNOWN: [\\p{NotAProperty}];\n" +
			"INVALID_INVERTED_UNICODE_PROPERTY_UNKNOWN: [\\P{NotAProperty}];\n" +
			"UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE: [\\p{Uppercase_Letter}-\\p{Lowercase_Letter}];\n" +
			"UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE_2: [\\p{Letter}-Z];\n" +
			"UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE_3: [A-\\p{Number}];\n" +
			"INVERTED_UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE: [\\P{Uppercase_Letter}-\\P{Number}];\n",
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:2:32: invalid escape sequence '\\u{}'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:3:41: invalid escape sequence '\\u{'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:4:35: invalid escape sequence '\\u{110'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:5:32: invalid escape sequence '\\p{}'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:6:41: invalid escape sequence '\\p{'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:7:41: invalid escape sequence '\\P{}'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:8:34: invalid escape sequence '\\p{NotAProperty}'") +
			warn(ErrorType.INVALID_ESCAPE_SEQUENCE, "Test.g4:9:43: invalid escape sequence '\\P{NotAProperty}'") +
			err(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE,
				"Test.g4:10:39: unicode property escapes not allowed in lexer charset range: [\\p{Uppercase_Letter}-\\p{Lowercase_Letter}]") +
			err(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE, "Test.g4:11:41: unicode property escapes not allowed in lexer charset range: [\\p{Letter}-Z]") +
			err(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE, "Test.g4:12:41: unicode property escapes not allowed in lexer charset range: [A-\\p{Number}]") +
			err(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE,
				"Test.g4:13:48: unicode property escapes not allowed in lexer charset range: [\\P{Uppercase_Letter}-\\P{Number}]"),
		};
		super.testErrors(cases, true);
	}

	@Test
	public void testSemanticEpsilonChannelsBaseContextAndTargetErrors() {
		String[] cases = {
			"grammar Oops;\n\nret_ty : A ;\nret_ty : B ;\n\nA : 'a' ;\nB : 'b' ;\n",
			err(ErrorType.RULE_REDEFINITION, "Oops.g4:4:0: rule 'ret_ty' redefinition; previous at line 3"),

			"grammar A;\nx : ;\ny1 : x+;\ny2 : x*;\nz1 : ('foo' | 'bar'? 'bar2'?)*;\nz2 : ('foo' | 'bar' 'bar2'? | 'bar2')*;\n",
			err(ErrorType.EPSILON_CLOSURE, "A.g4:3:0: rule 'y1' contains a closure with at least one alternative that can match an empty string") +
			err(ErrorType.EPSILON_CLOSURE, "A.g4:4:0: rule 'y2' contains a closure with at least one alternative that can match an empty string") +
			err(ErrorType.EPSILON_CLOSURE, "A.g4:5:0: rule 'z1' contains a closure with at least one alternative that can match an empty string"),

			"grammar T;\ns : (a a)* ;\na : 'foo'* ;\n",
			err(ErrorType.EPSILON_CLOSURE, "T.g4:2:0: rule 's' contains a closure with at least one alternative that can match an empty string"),

			"grammar T;\ns : (a a)? ;\na : 'foo'* ;\n",
			warn(ErrorType.EPSILON_OPTIONAL, "T.g4:2:0: rule 's' contains an optional block with at least one alternative that can match an empty string"),

			"grammar A;\nx : ;\ny  : x?;\nz1 : ('foo' | 'bar'? 'bar2'?)?;\nz2 : ('foo' | 'bar' 'bar2'? | 'bar2')?;\n",
			warn(ErrorType.EPSILON_OPTIONAL, "A.g4:3:0: rule 'y' contains an optional block with at least one alternative that can match an empty string") +
			warn(ErrorType.EPSILON_OPTIONAL, "A.g4:4:0: rule 'z1' contains an optional block with at least one alternative that can match an empty string"),

			"grammar A;\nx : 'x'\n  | x '+'<assoc=right> x   // warning 157\n  |<assoc=right> x '*' x   // ok\n  ;\n",
			warn(ErrorType.UNRECOGNIZED_ASSOC_OPTION, "A.g4:3:10: rule 'x' contains an 'assoc' terminal option in an unrecognized location"),

			"lexer grammar A;\nX1 : 'x' -> more\n   ;\nY1 : 'x' {more();}\n   ;\nfragment\nX2 : 'x' -> more\n   ;\nfragment\nY2 : 'x' {more();}\n   ;\n",
			warn(ErrorType.FRAGMENT_ACTION_IGNORED, "A.g4:7:12: fragment rule 'X2' contains an action or command which can never be executed") +
			warn(ErrorType.FRAGMENT_ACTION_IGNORED, "A.g4:10:9: fragment rule 'Y2' contains an action or command which can never be executed"),

			"lexer grammar A;\nWS : ' ';\n EOF : 'a';\n",
			err(ErrorType.RESERVED_RULE_NAME, "A.g4:3:1: cannot declare a rule with reserved name 'EOF'"),

			"grammar T;\noptions { language=Foo; }\nstart : 'T' EOF;\n",
			err(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, " ANTLR cannot generate 'org.antlr.v4.codegen.target.FooTarget' code as of version " + Tool.VERSION),

			"grammar T;\noptions { language=Foo; }\nstart : 'T' EOF;\nSomething : 'something' -> channel(CUSTOM);",
			err(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, " ANTLR cannot generate 'org.antlr.v4.codegen.target.FooTarget' code as of version " + Tool.VERSION) +
			warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, "T.g4:4:35: 'CUSTOM' is not a recognized channel name"),

			"lexer grammar T;\n\nchannels {\n\tWHITESPACE_CHANNEL,\n\tCOMMENT_CHANNEL\n}\n\n" +
			"COMMENT:    '//' ~[\\n]+ -> channel(COMMENT_CHANNEL);\nWHITESPACE: [ \\t]+      -> channel(WHITESPACE_CHANNEL);\n",
			"",

			"parser grammar T;\n\nchannels {\n\tWHITESPACE_CHANNEL,\n\tCOMMENT_CHANNEL\n}\n\nstart : EOF;\n",
			err(ErrorType.CHANNELS_BLOCK_IN_PARSER_GRAMMAR, "T.g4:3:0: custom channels are not supported in parser grammars"),

			"grammar T;\n\nchannels {\n\tWHITESPACE_CHANNEL,\n\tCOMMENT_CHANNEL\n}\n\nstart : EOF;\n\n" +
			"COMMENT:    '//' ~[\\n]+ -> channel(COMMENT_CHANNEL);\nWHITESPACE: [ \\t]+      -> channel(WHITESPACE_CHANNEL);\n",
			warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, "T.g4:10:35: 'COMMENT_CHANNEL' is not a recognized channel name") +
			warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, "T.g4:11:35: 'WHITESPACE_CHANNEL' is not a recognized channel name") +
			err(ErrorType.CHANNELS_BLOCK_IN_COMBINED_GRAMMAR, "T.g4:3:0: custom channels are not supported in combined grammars"),

			"lexer grammar T;\n\nchannels {\n\tWHITESPACE_CHANNEL,\n\tCOMMENT_CHANNEL\n}\n\n" +
			"COMMENT:    '//' ~[\\n]+ -> channel(COMMENT_CHANNEL);\nWHITESPACE: [ \\t]+      -> channel(WHITESPACE_CHANNEL);\n" +
			"NEWLINE:    '\\r'? '\\n' -> channel(NEWLINE_CHANNEL);",
			warn(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, "T.g4:10:34: 'NEWLINE_CHANNEL' is not a recognized channel name"),

			"grammar T;\ntokens { Foo1, Foo2 }\nstart options { baseContext = start2; }\n  : Foo1 EOF\n  ;\n" +
			"start2\n  : Foo1 EOF # labeled\n  | Foo2 EOF # labeled\n  ;\n",
			err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP, "T.g4:3:0: rule 'start': must label all alternatives in rules with the same base context, or none"),

			"grammar T;\ntokens { Foo1, Foo2 }\nstart options { baseContext = start2; }\n  : Foo1 EOF\n  ;\n" +
			"start2\n  : Foo1 EOF\n  | Foo2 EOF # labeled\n  ;\n",
			err(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS, "T.g4:6:0: rule 'start2': must label all alternatives or none"),

			"grammar T;\ntokens { Foo1, Foo2 }\nstart options { baseContext = start2; }\n  : Foo1 EOF\n  ;\n",
			err(ErrorType.BASE_CONTEXT_MUST_BE_RULE_NAME, "T.g4:3:30: rule 'start': baseContext option value must reference a rule"),

			"grammar T;\ntokens { Foo1, Foo2 }\nstart options { baseContext = start2; }\n  : Foo1 EOF\n  ;\n" +
			"start2 options { baseContext = start3; }\n  : Foo1 EOF\n  ;\nstart3\n  : Foo1 EOF\n  ;\n",
			err(ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE, "T.g4:3:30: rule 'start': base context must reference a rule that does not specify a base context"),

			"grammar T;\ntokens { Foo1 }\nstart options { baseContext = start; }\n  : Foo1 EOF\n  ;\n",
			err(ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE, "T.g4:3:30: rule 'start': base context must reference a rule that does not specify a base context"),

			"grammar T;\na:  'A'..'Z' ;\n",
			err(ErrorType.TOKEN_RANGE_IN_PARSER, "T.g4:2:4: token ranges not allowed in parser: 'A'..'Z'"),

			"grammar A;\na @init bad { int x; } : ID ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:8: syntax error: extraneous input 'bad' expecting ACTION while matching rule preamble"),

			"grammar A;\na @init ; : ID ;\n",
			err(ErrorType.SYNTAX_ERROR, "A.g4:2:8: syntax error: mismatched input ';' expecting ACTION while matching rule preamble"),
		};
		super.testErrors(cases, true);
	}

	@Test
	public void testAntlrParserReuseResetsParameterizedConstructFlag() throws Exception {
		Tool tool = new Tool();
		org.antlr.runtime.ANTLRStringStream s1 = new org.antlr.runtime.ANTLRStringStream(
			"grammar P;\np<X> : X ;\nr : p<ID> ;\nID : 'a' ;\n");
		org.antlr.v4.parse.ToolANTLRLexer lex1 = new org.antlr.v4.parse.ToolANTLRLexer(s1, tool);
		org.antlr.runtime.CommonTokenStream tok1 = new org.antlr.runtime.CommonTokenStream(lex1);
		lex1.tokens = tok1;
		org.antlr.v4.parse.ToolANTLRParser parser = new org.antlr.v4.parse.ToolANTLRParser(tok1, tool);
		parser.setTreeAdaptor(new org.antlr.v4.parse.GrammarASTAdaptor(s1));
		org.antlr.v4.tool.ast.GrammarRootAST root1 =
			(org.antlr.v4.tool.ast.GrammarRootAST) parser.grammarSpec().getTree();
		Assert.assertEquals(org.antlr.v4.tool.ast.GrammarRootAST.PARAM_PRESENT, root1.parameterizedState);

		org.antlr.runtime.ANTLRStringStream s2 = new org.antlr.runtime.ANTLRStringStream(
			"grammar Plain;\nr : ID ;\nID : 'a' ;\n");
		org.antlr.v4.parse.ToolANTLRLexer lex2 = new org.antlr.v4.parse.ToolANTLRLexer(s2, tool);
		org.antlr.runtime.CommonTokenStream tok2 = new org.antlr.runtime.CommonTokenStream(lex2);
		lex2.tokens = tok2;
		parser.setTokenStream(tok2);
		parser.setTreeAdaptor(new org.antlr.v4.parse.GrammarASTAdaptor(s2));
		org.antlr.v4.tool.ast.GrammarRootAST root2 =
			(org.antlr.v4.tool.ast.GrammarRootAST) parser.grammarSpec().getTree();
		Assert.assertEquals(org.antlr.v4.tool.ast.GrammarRootAST.PARAM_ABSENT, root2.parameterizedState);
	}
}
