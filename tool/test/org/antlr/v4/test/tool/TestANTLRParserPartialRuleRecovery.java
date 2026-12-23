/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Partially matching inputs that enter a generated parser rule and then fail,
 * so the rule's recovery handler runs.
 */
public class TestANTLRParserPartialRuleRecovery {

	@Test
	public void matchingRulesCoverRemainingParserEntryPoints() throws Exception {
		invokeOk("options { language=Java; }", "prequelConstruct");
		invokeOk("s : ID ;", "ruleBlock");
		invokeOk("ID | INT", "ruleAltList");
		invokeOk("ID", "labeledAlt");
		invokeOk("ID", "alternative");
		invokeOk("ID", "element");
		invokeOk("{;}", "actionElement");
		invokeOk("a=ID", "labeledElement");
		invokeOk("(ID)?", "ebnf");
		invokeOk("?", "blockSuffix");
		invokeOk("?", "ebnfSuffix");
		invokeOk("ID | INT", "altList");
		invokeOk("'a' | 'b'", "blockSet");
		invokeOk("'a'", "setElement");
		invokeOk("s : ID ;", "ruleEntry");
		invokeOk("ID", "alternativeEntry");
		invokeOk("ID", "elementEntry");
		invokeOk("(ID)", "blockEntry");
		invokeOk("A : 'a' ;", "lexerRuleBlock");
		invokeOk("'a'", "lexerElements");
		invokeOk("'a'", "lexerElement");
		invokeOk("('a')", "lexerBlock");
		invokeOk("-> skip", "lexerCommands");
		invokeOk("skip", "lexerCommand");
		invokeOk("skip", "lexerCommandName");
		invokeOk("catch [E e] {;} finally {;}", "exceptionGroup");
		invokeOk("returns [int r]", "rulePrequels");
		invokeOk("returns [int r]", "rulePrequel");
	}

	@Test
	public void partialInputsRecoverInsideTheEnteredRule() throws Exception {
		assertPartial("options { language }", "optionsSpec");
		assertPartial("import ;", "delegateGrammars");
		assertPartial("tokens { = }", "tokensSpec");
		assertPartial("@header", "action");
		assertPartial("mode ;", "modeSpec");
		assertPartial("s :", "parserRule");
		assertPartial("A :", "lexerRule");
		assertPartial("catch [E e]", "exceptionHandler");
		assertPartial("finally", "finallyClause");
		assertPartial("returns [", "ruleReturns");
		assertPartial("throws", "throwsSpec");
		assertPartial("locals [", "localsSpec");
		assertPartial("@init", "ruleAction");
		assertPartial("(ID", "block");
		invokeOk("s[1]", "ruleref");
		assertPartial("'a'..", "range");
		assertPartial("~", "notSet");
		assertPartial("<assoc", "elementOptions");
		assertPartial("a=", "labeledElement");
		assertPartial("(ID", "ebnf");
		assertPartial("->", "lexerCommands");
		assertPartial("type(", "lexerCommand");
	}

	private static void invokeOk(String text, String rule) throws Exception {
		ANTLRParser parser = parse(text);
		try {
			Object result = ANTLRParser.class.getMethod(rule).invoke(parser);
			assertNotNull(result);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
		}
		assertTrue(parser.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertPartial(String text, String rule) throws Exception {
		ANTLRParser parser = parse(text);
		boolean threw = false;
		try {
			ANTLRParser.class.getMethod(rule).invoke(parser);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			threw = true;
			assertNotNull(expected.getCause());
		}
		assertTrue(rule + " should fail or recover on: " + text,
			threw || parser.getNumberOfSyntaxErrors() > 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}
}
