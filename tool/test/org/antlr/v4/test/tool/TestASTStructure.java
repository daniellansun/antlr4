/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.Parser;
import org.antlr.runtime.RuleReturnScope;
import org.antlr.runtime.TokenSource;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.runtime.tree.TreeAdaptor;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;

public class TestASTStructure {
	String lexerClassName = "org.antlr.v4.parse.ANTLRLexer";
	String parserClassName = "org.antlr.v4.parse.ANTLRParser";
	String adaptorClassName = "org.antlr.v4.parse.GrammarASTAdaptor";

	public Object execParser(String ruleName, String input, int scriptLine) throws Exception {
		ANTLRStringStream is = new ANTLRStringStream(input);
		Class<? extends TokenSource> lexerClass = Class.forName(lexerClassName).asSubclass(TokenSource.class);
		Constructor<? extends TokenSource> lexConstructor = lexerClass.getConstructor(CharStream.class);
		TokenSource lexer = lexConstructor.newInstance(is);
		is.setLine(scriptLine);

		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Class<? extends Parser> parserClass = Class.forName(parserClassName).asSubclass(Parser.class);
		Constructor<? extends Parser> parConstructor = parserClass.getConstructor(TokenStream.class);
		Parser parser = parConstructor.newInstance(tokens);

		if (adaptorClassName != null) {
			Method m = parserClass.getMethod("setTreeAdaptor", TreeAdaptor.class);
			Class<? extends TreeAdaptor> adaptorClass = Class.forName(adaptorClassName).asSubclass(TreeAdaptor.class);
			m.invoke(parser, adaptorClass.newInstance());
		}

		Method ruleMethod = parserClass.getMethod(ruleName);
		return ruleMethod.invoke(parser);
	}

	@Test
	public void testAstStructureMatrix() throws Exception {
		Object[][] cases = {
			{ "grammarSpec", "parser grammar P; a : A;",
			  15, "(PARSER_GRAMMAR P (RULES (RULE a (BLOCK (ALT A)))))" },
			{ "grammarSpec", "\n    parser grammar P;\n    tokens { A, B }\n    @header {foo}\n    a : A;\n    ",
			  18, "(PARSER_GRAMMAR P (tokens { A B) (@ header {foo}) (RULES (RULE a (BLOCK (ALT A)))))" },
			{ "grammarSpec", "\n    parser grammar P;\n    @header {foo}\n    tokens { A,B }\n    a : A;\n    ",
			  30, "(PARSER_GRAMMAR P (@ header {foo}) (tokens { A B) (RULES (RULE a (BLOCK (ALT A)))))" },
			{ "grammarSpec", "\n    parser grammar P;\n    import A=B, C;\n    a : A;\n    ",
			  42, "(PARSER_GRAMMAR P (import (= A B) C) (RULES (RULE a (BLOCK (ALT A)))))" },
			{ "delegateGrammars", "import A;",
			  53, "(import A)" },
			{ "rule", "a : A<X,Y=a.b.c>;",
			  56, "(RULE a (BLOCK (ALT (A (ELEMENT_OPTIONS X (= Y a.b.c))))))" },
			{ "rule", "A : B+;",
			  58, "(RULE A (BLOCK (ALT (+ (BLOCK (ALT B))))))" },
			{ "rule", "\n    a[int i] returns [int y]\n    @init {blort}\n      : ID ;\n    ",
			  60, "(RULE a int i (returns int y) (@ init {blort}) (BLOCK (ALT ID)))" },
			{ "rule", "\n    a[int i] returns [int y]\n    @init {blort}\n    options {backtrack=true;}\n      : ID;\n    ",
			  75, "(RULE a int i (returns int y) (@ init {blort}) (OPTIONS (= backtrack true)) (BLOCK (ALT ID)))" },
			{ "rule", "\n    a : ID ;\n      catch[A b] {foo}\n      finally {bar}\n    ",
			  88, "(RULE a (BLOCK (ALT ID)) (catch A b {foo}) (finally {bar}))" },
			{ "rule", "\n    a : ID ;\n      catch[A a] {foo}\n      catch[B b] {fu}\n      finally {bar}\n    ",
			  97, "(RULE a (BLOCK (ALT ID)) (catch A a {foo}) (catch B b {fu}) (finally {bar}))" },
			{ "rule", "\n\ta[int i]\n\tlocals [int a, float b]\n\t\t:\tA\n\t\t;\n\t",
			  107, "(RULE a int i (locals int a, float b) (BLOCK (ALT A)))" },
			{ "rule", "\n\ta[int i] throws a.b.c\n\t\t:\tA\n\t\t;\n\t",
			  115, "(RULE a int i (throws a.b.c) (BLOCK (ALT A)))" },
			{ "ebnf", "(A|B)",
			  123, "(BLOCK (ALT A) (ALT B))" },
			{ "ebnf", "(A|B)?",
			  124, "(? (BLOCK (ALT A) (ALT B)))" },
			{ "ebnf", "(A|B)*",
			  125, "(* (BLOCK (ALT A) (ALT B)))" },
			{ "ebnf", "(A|B)+",
			  126, "(+ (BLOCK (ALT A) (ALT B)))" },
			{ "element", "~A",
			  129, "(~ (SET A))" },
			{ "element", "b+",
			  130, "(+ (BLOCK (ALT b)))" },
			{ "element", "(b)+",
			  131, "(+ (BLOCK (ALT b)))" },
			{ "element", "b?",
			  132, "(? (BLOCK (ALT b)))" },
			{ "element", "(b)?",
			  133, "(? (BLOCK (ALT b)))" },
			{ "element", "(b)*",
			  134, "(* (BLOCK (ALT b)))" },
			{ "element", "b*",
			  135, "(* (BLOCK (ALT b)))" },
			{ "element", "'while'*",
			  136, "(* (BLOCK (ALT 'while')))" },
			{ "element", "'a'+",
			  137, "(+ (BLOCK (ALT 'a')))" },
			{ "element", "a[3]",
			  138, "(a 3)" },
			{ "element", "'a'..'z'+",
			  139, "(+ (BLOCK (ALT (.. 'a' 'z'))))" },
			{ "element", "x=ID",
			  140, "(= x ID)" },
			{ "element", "x=ID?",
			  141, "(? (BLOCK (ALT (= x ID))))" },
			{ "element", "x=ID*",
			  142, "(* (BLOCK (ALT (= x ID))))" },
			{ "element", "x=b",
			  143, "(= x b)" },
			{ "element", "x=(A|B)",
			  144, "(= x (BLOCK (ALT A) (ALT B)))" },
			{ "element", "x=~(A|B)",
			  145, "(= x (~ (SET A B)))" },
			{ "element", "x+=~(A|B)",
			  146, "(+= x (~ (SET A B)))" },
			{ "element", "x+=~(A|B)+",
			  147, "(+ (BLOCK (ALT (+= x (~ (SET A B))))))" },
			{ "element", "x=b+",
			  148, "(+ (BLOCK (ALT (= x b))))" },
			{ "element", "x+=ID*",
			  149, "(* (BLOCK (ALT (+= x ID))))" },
			{ "element", "x+='int'*",
			  150, "(* (BLOCK (ALT (+= x 'int'))))" },
			{ "element", "x+=b+",
			  151, "(+ (BLOCK (ALT (+= x b))))" },
			{ "element", "({blort} 'x')*",
			  152, "(* (BLOCK (ALT {blort} 'x')))" },
		};
		for (Object[] c : cases) {
			String rule = (String) c[0];
			RuleReturnScope rstruct = (RuleReturnScope) execParser(rule, (String) c[1], (Integer) c[2]);
			assertEquals("testing rule " + rule, c[3], ((Tree) rstruct.getTree()).toStringTree());
		}
	}
}
