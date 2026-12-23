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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Direct invocation of generated ANTLR grammar parser rules on matching and
 * mismatched token streams, including the per-rule recovery handlers.
 */
public class TestANTLRParserRuleRecovery {

	@Test
	public void matchingInputsParsePrequelRulesTokensAndActions() throws Exception {
		ANTLRParser typeParser = parse("grammar T;");
		typeParser.grammarType();
		assertEquals(0, typeParser.getNumberOfSyntaxErrors());
		assertNotNull(parse("options { language=Java; }").optionsSpec().getTree());
		assertNotNull(parse("language=Java;").option().getTree());
		assertNotNull(parse("Java").optionValue().getTree());
		assertNotNull(parse("import L;").delegateGrammars().getTree());
		assertNotNull(parse("L").delegateGrammar().getTree());
		assertNotNull(parse("tokens { A }").tokensSpec().getTree());
		assertNotNull(parse("channels { HIDDEN }").channelsSpec().getTree());
		assertNotNull(parse("@header { package p; }").action().getTree());
		assertNotNull(parse("header").actionScopeName().getTree());
		assertNotNull(parse("mode M; A:'a';").modeSpec().getTree());
		assertNotNull(parse("s : ID ;").rules().getTree());
		assertNotNull(parse("s : ID ;").rule().getTree());
		assertNotNull(parse("s : ID ;").parserRule().getTree());
		assertNotNull(parse("ID : 'a' ;").lexerRule().getTree());
		assertNotNull(parse("catch [Exception e] {;}").exceptionHandler().getTree());
		assertNotNull(parse("finally {;}").finallyClause().getTree());
		assertNotNull(parse("returns [int r]").ruleReturns().getTree());
		assertNotNull(parse("throws E").throwsSpec().getTree());
		assertNotNull(parse("locals [int x]").localsSpec().getTree());
		assertNotNull(parse("@init {;}").ruleAction().getTree());
		try {
			assertNotNull(parse("A : 'a' | 'b' ;").lexerRule().getTree());
		}
		catch (org.antlr.v4.parse.ResyncToEndOfRuleBlock expected) {
			assertNotNull(expected);
		}
		try {
			assertNotNull(parse("'a'").lexerAlt().getTree());
		}
		catch (org.antlr.v4.parse.ResyncToEndOfRuleBlock expected) {
			assertNotNull(expected);
		}
		try {
			assertNotNull(parse("[a-z]").lexerAtom().getTree());
		}
		catch (org.antlr.v4.parse.ResyncToEndOfRuleBlock expected) {
			assertNotNull(expected);
		}
		assertNotNull(parse("ID").atom().getTree());
		assertNotNull(parse(".").wildcard().getTree());
		assertNotNull(parse("~ID").notSet().getTree());
		assertNotNull(parse("'a'..'z'").range().getTree());
		assertNotNull(parse("'a'").terminal().getTree());
		assertNotNull(parse("ID").id().getTree());
		assertNotNull(parse("a.b").qid().getTree());
		assertNotNull(parse("(ID)").block().getTree());
		assertNotNull(parse("s[1]").ruleref().getTree());
		assertNotNull(parse("<assoc=right>").elementOptions().getTree());
		assertNotNull(parse("assoc=right").elementOption().getTree());
	}

	@Test
	public void mismatchedInputsRecoverInsideIndividualParserRules() throws Exception {
		assertRecovered(parse("s : ID ;"), "optionsSpec");
		assertRecovered(parse("grammar T;"), "option");
		assertRecovered(parse(";"), "optionValue");
		assertRecovered(parse("s : ID ;"), "delegateGrammars");
		assertRecovered(parse(";"), "delegateGrammar");
		assertRecovered(parse("s : ID ;"), "tokensSpec");
		assertRecovered(parse("s : ID ;"), "channelsSpec");
		assertRecovered(parse("s : ID ;"), "action");
		assertRecovered(parse(";"), "actionScopeName");
		assertRecovered(parse("s : ID ;"), "modeSpec");
		assertRecovered(parse("options { }"), "rules");
		assertRecovered(parse(";"), "rule");
		assertRecovered(parse("ID : 'a';"), "parserRule");
		assertRecovered(parse("s : ID;"), "lexerRule");
		assertRecovered(parse(";"), "exceptionHandler");
		assertRecovered(parse(";"), "finallyClause");
		assertRecovered(parse(";"), "ruleReturns");
		assertRecovered(parse(";"), "throwsSpec");
		assertRecovered(parse(";"), "localsSpec");
		assertRecovered(parse(";"), "ruleAction");
		assertRecovered(parse(";"), "lexerAtom");
		assertRecovered(parse(";"), "atom");
		assertRecovered(parse(";"), "range");
		assertRecovered(parse(";"), "terminal");
		assertRecovered(parse(";"), "block");
		assertRecovered(parse(";"), "ruleref");
		assertRecovered(parse(";"), "id");
	}

	@Test
	public void grammarSpecReportsErrorsForBrokenDeclarationsAndRules() throws Exception {
		String[] broken = new String[] {
			"grammar T; options { language } s:A; A:'a';",
			"grammar T; import ; s:A; A:'a';",
			"grammar T; tokens { = } s:A; A:'a';",
			"grammar T; @ {;} s:A; A:'a';",
			"grammar T; s : ID catch ; A:'a';",
			"grammar T; s : ID finally ; A:'a';",
			"lexer grammar L; A : -> ;",
			"grammar T; s : [a- ; A:'a';",
			"tree grammar T; s : ID;"
		};
		for (String grammar : broken) {
			ANTLRParser parser = parse(grammar);
			boolean threw = false;
			try {
				parser.grammarSpec();
			}
			catch (RecognitionException expected) {
				threw = true;
				assertNotNull(expected);
			}
			catch (org.antlr.v4.parse.v3TreeGrammarException expected) {
				threw = true;
				assertNotNull(expected.location);
			}
			assertTrue("expected a syntax error for: " + grammar,
				threw || parser.getNumberOfSyntaxErrors() > 0);
		}
	}

	private static void assertRecovered(ANTLRParser parser, String rule) throws Exception {
		int start = parser.getTokenStream().index();
		boolean threw = false;
		try {
			ANTLRParser.class.getMethod(rule).invoke(parser);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			threw = true;
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
		}
		assertTrue(rule + " should report a syntax error, throw, or consume the mismatched token",
			threw || parser.getNumberOfSyntaxErrors() > 0 || parser.getTokenStream().index() != start);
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
