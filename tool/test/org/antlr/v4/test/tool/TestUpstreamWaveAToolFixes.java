/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Regression tests for Wave A Tool fixes ({@code U3}, {@code U4}, {@code U5},
 * {@code U6}, and {@code U8}).
 */
public class TestUpstreamWaveAToolFixes extends BaseTest {

	@Test
	public void visitorFileFiltersScopedNamedActionsAndActionAstDupCopiesScope() throws Exception {
		ActionAST action = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{int x;}"));
		GrammarAST scope = new GrammarAST(new CommonToken(ANTLRParser.ID, "parser"));
		action.setScope(scope);
		ActionAST dup = action.dupNode();
		assertSame(scope, dup.getScope());

		String grammar =
			"grammar T;\n" +
			"@header { /* unscoped */ }\n" +
			"@parser::members { int p; }\n" +
			"@lexer::members { int l; }\n" +
			"a : ID ;\n" +
			"ID : [a-z]+ ;\n";
		Grammar g = new Grammar(grammar);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);

		ListenerFile lf = new ListenerFile(factory, "TListener.java");
		VisitorFile vf = new VisitorFile(factory, "TVisitor.java");

		assertTrue(lf.namedActions.containsKey("header"));
		assertFalse(lf.namedActions.containsKey("members"));
		assertTrue(vf.namedActions.containsKey("header"));
		assertFalse(vf.namedActions.containsKey("members"));
	}

	@Test
	public void emptyUnicodePropertyIsRejectedForBothPositiveAndNegatedEscapes() {
		EscapeSequenceParsing.Result positive = EscapeSequenceParsing.parseEscape("\\p{Emoji_Keycap_Sequence}", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, positive.type);

		EscapeSequenceParsing.Result negated = EscapeSequenceParsing.parseEscape("\\P{Emoji_Keycap_Sequence}", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, negated.type);

		EscapeSequenceParsing.Result emptyScript = EscapeSequenceParsing.parseEscape("\\p{sc=Blis}", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, emptyScript.type);

		EscapeSequenceParsing.Result valid = EscapeSequenceParsing.parseEscape("\\p{L}", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.PROPERTY, valid.type);
	}

	@Test
	public void lexerReportsEpsilonClosureErrorButAllowsEpsilonOptional() throws Exception {
		String badStar =
			"lexer grammar LStar;\n" +
			"A : ('a'?)* 'b' ;\n";
		testErrors(new String[] {
			badStar,
			"error(" + ErrorType.EPSILON_CLOSURE.code + "): LStar.g4:2:0: rule 'A' contains a closure with at least one alternative that can match an empty string\n"
		}, false);

		String badPlus =
			"lexer grammar LPlus;\n" +
			"A : ('a'?)+ 'b' ;\n";
		testErrors(new String[] {
			badPlus,
			"error(" + ErrorType.EPSILON_CLOSURE.code + "): LPlus.g4:2:0: rule 'A' contains a closure with at least one alternative that can match an empty string\n"
		}, false);

		// Lexers must NOT emit EPSILON_OPTIONAL(154) for optional-inside-optional
		String okOpt =
			"lexer grammar LOpt;\n" +
			"A : ('a'?)? 'b' ;\n";
		testErrors(new String[] { okOpt, "" }, false);
	}

	@Test
	public void parserAndLexerAtnFactoryNullSafetyGuards() throws Exception {
		Grammar g = new Grammar("grammar P; a : 'x';");
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();

		// Direct null guards on elemList, block, makeBlock, rule, epsilon
		assertNull(pf.elemList(Collections.<ATNFactory.Handle>emptyList()));
		assertNull(pf.elemList(Arrays.asList((ATNFactory.Handle) null)));
		ATNState s1 = new BasicState();
		ATNState s2 = new BasicState();
		ATNFactory.Handle valid = new ATNFactory.Handle(s1, s2);
		assertNull(pf.elemList(Arrays.asList(valid, null)));
		assertNull(pf.elemList(Arrays.asList(null, valid)));
		assertNotNull(pf.elemList(Arrays.asList(valid, null, valid)));

		BlockAST blkAST = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		assertNull(pf.block(blkAST, null, Collections.<ATNFactory.Handle>singletonList(null)));
		ATNFactory.Handle twoAlt = pf.block(blkAST, null, Arrays.asList(null, new ATNFactory.Handle(null, null), valid));
		assertNotNull(twoAlt);

		GrammarAST ruleAST = g.getRule("a").ast;
		assertNotNull(pf.rule(ruleAST, "a", null));

		// LexerATNFactory.lexerAltCommands null guards
		LexerGrammar lg = new LexerGrammar("lexer grammar L; A : 'a';");
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		assertSame(valid, lf.lexerAltCommands(null, valid));
		assertSame(valid, lf.lexerAltCommands(valid, null));
		assertNull(lf.lexerAltCommands(null, null));
	}

	@Test
	public void windowsBackslashGrammarFileNameIsNormalizedForCrossOsCodegen() throws Exception {
		String grammar =
			"grammar T;\n" +
			"a : 'x' ;\n";
		Grammar g = new Grammar(grammar);
		g.fileName = "C:\\users\\dev\\u0001\\T.g4";
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);

		ParserFile pf = new ParserFile(factory, "TParser.java");
		assertEquals("C:/users/dev/u0001/T.g4", pf.grammarFileName);
		Recognizer rec = new org.antlr.v4.codegen.model.Parser(factory, pf);
		assertEquals("T.g4", rec.grammarFileName);

		// Also verify UNC-like backslash path with leading \\u0001 normalizes cleanly on Linux
		g.fileName = "\\\\u0001\\T.g4";
		ParserFile pf2 = new ParserFile(factory, "TParser.java");
		assertEquals("//u0001/T.g4", pf2.grammarFileName);
		assertEquals("T.g4", new org.antlr.v4.codegen.model.Parser(factory, pf2).grammarFileName);
		assertNotNull(new Tool());
	}
}
