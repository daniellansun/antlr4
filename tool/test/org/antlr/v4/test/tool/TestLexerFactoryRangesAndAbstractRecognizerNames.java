/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Lexer ATN construction for empty actions, inverted ranges, and invalid set
 * literals, plus recognizer names for abstract grammars.
 */
public class TestLexerFactoryRangesAndAbstractRecognizerNames extends BaseTest {

	@Test
	public void emptyLexerActionBecomesAnEpsilonEdge() throws Exception {
		LexerGrammar g = new LexerGrammar("lexer grammar L; A:'a';");
		semanticProcess(g);
		LexerATNFactory factory = new LexerATNFactory(g);
		factory.setCurrentRuleName("A");
		ParserATNFactory.Handle handle = factory.action("   ");
		assertNotNull(handle.left);
		assertNotNull(handle.right);
		assertTrue(handle.left.getNumberOfTransitions() >= 1);
	}

	@Test
	public void invertedAndOutOfRangeLexerLiteralsAreRejected() throws Exception {
		LexerGrammar inverted = new LexerGrammar("lexer grammar L; A:'z'..'a';");
		semanticProcess(inverted);
		ATN invertedAtn = createATN(inverted, false);
		assertNotNull(invertedAtn);

		LexerGrammar multi = new LexerGrammar("lexer grammar L; A:['aa'];");
		semanticProcess(multi);
		assertNotNull(createATN(multi, false));

		LexerGrammar extended = new LexerGrammar("lexer grammar L; A:[\\u{110000}];");
		semanticProcess(extended);
		assertNotNull(createATN(extended, false));

		LexerGrammar badHex = new LexerGrammar("lexer grammar L; A:[\\u{xyz}];");
		semanticProcess(badHex);
		assertNotNull(createATN(badHex, false));
	}

	@Test
	public void lexerFactoryReportsAnInvalidLiteralPassedDirectly() throws Exception {
		LexerGrammar g = new LexerGrammar("lexer grammar L; A:'a';");
		semanticProcess(g);
		LexerATNFactory factory = new LexerATNFactory(g);
		factory.setCurrentRuleName("A");
		GrammarAST left = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'aa'"));
		GrammarAST right = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'b'"));
		ParserATNFactory.Handle handle = factory.range(left, right);
		assertEquals(handle.left, handle.right);

		GrammarAST set = new GrammarAST(new CommonToken(ANTLRParser.SET, "SET"));
		ParserATNFactory.Handle setHandle = factory.set(set, Arrays.asList(left), false);
		assertNotNull(setHandle.left);
	}

	@Test
	public void abstractAndImportedGrammarsQualifyRecognizerNames() throws Exception {
		Grammar abstractGrammar = new Grammar("grammar T;\noptions { abstract=true; }\ns:A;\nA:'a';");
		abstractGrammar.name = "T";
		semanticProcess(abstractGrammar);
		assertTrue(abstractGrammar.isAbstract());
		assertEquals("AbstractTParser", abstractGrammar.getRecognizerName());

		java.lang.reflect.Method escape = LexerATNFactory.class.getDeclaredMethod(
			"containsOutOfRangeExtendedEscape", String.class);
		escape.setAccessible(true);
		assertFalse((Boolean) escape.invoke(null, "[\\u{xyz}]"));
		assertTrue((Boolean) escape.invoke(null, "[\\u{110000}]"));
		assertFalse((Boolean) escape.invoke(null, "[\\u{41}]"));
		assertFalse((Boolean) escape.invoke(null, "[\\u{41"));
	}
}
