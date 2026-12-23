/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.analysis.LeftRecursiveRuleAnalyzer;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SymbolCollector;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.unicode.UnicodeDataTemplateController;
import org.junit.Test;

import java.lang.reflect.Modifier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Public and package-visible tool contracts that existing grammar tests
 * construct only as a side effect: AST accessors, generated-parser helpers,
 * codegen file names, and small model objects.
 */
public class TestToolPublicApiAndAstContracts extends BaseTest {

	@Test
	public void grammarAstChildrenAndTypeMutatorsRoundTrip() {
		GrammarAST node = new GrammarAST(new CommonToken(ANTLRParser.ID, "rule"));
		node.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "child")));
		GrammarAST[] children = node.getChildrenAsArray();
		assertEquals(1, children.length);
		assertEquals("child", children[0].getText());
		node.setType(ANTLRParser.RULE_REF);
		assertEquals(ANTLRParser.RULE_REF, node.getType());
	}

	@Test
	public void generatedParserAndLexerHelpersExposeAdaptorAndTokenNames() {
		ANTLRLexer lexer = new ANTLRLexer();
		assertNotNull(lexer);
		ANTLRParser parser = new ANTLRParser(new org.antlr.runtime.CommonTokenStream(lexer));
		assertNotNull(parser.getTokenNames());
		assertTrue(parser.getTokenNames().length > 0);
		assertNotNull(parser.getTreeAdaptor());
		parser.grammarError(org.antlr.v4.tool.ErrorType.SYNTAX_ERROR, new CommonToken(ANTLRParser.ID, "x"));
		lexer.grammarError(org.antlr.v4.tool.ErrorType.SYNTAX_ERROR, new CommonToken(ANTLRLexer.ID, "x"));
	}

	@Test
	public void scopeParserTypedArgListParsesJavaStyleArguments() {
		AttributeDict attrs = ScopeParser.parseTypedArgList(null, "int i, String s", null);
		assertEquals(2, attrs.size());
		assertEquals("int", attrs.get("i").type);
		assertEquals("String", attrs.get("s").type);
	}

	@Test
	public void codeGeneratorFileNameHelpersMatchTheJavaTarget() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : ID ;\n" +
			"ID : 'a' ;\n");
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		assertTrue(gen.getRecognizerFileName().endsWith(".java"));
		assertTrue(gen.getListenerFileName().endsWith("Listener.java"));
		assertTrue(gen.getVisitorFileName().endsWith("Visitor.java"));
		assertTrue(gen.getBaseListenerFileName().endsWith("BaseListener.java"));
		assertTrue(gen.getBaseVisitorFileName().endsWith("BaseVisitor.java"));
		assertEquals(g.getRecognizerName() + ".java", gen.getRecognizerFileName());
	}

	@Test
	public void graphNodeToStringUsesThePayload() {
		Graph<String> graph = new Graph<String>();
		graph.addEdge("a", "b");
		assertEquals("a", graph.getNode("a").toString());
		assertEquals("b", graph.getNode("b").toString());
	}

	@Test
	public void altLabelAndStructDeclContractsFollowRuleMetadata() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : a=ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		String parser = gen.generateParser(false).render();
		assertTrue(parser.length() > 0);
		assertTrue(parser.contains("s("));
		assertEquals("s", g.getRule("s").name);
		assertEquals(1, g.getRule("s").alt.length - 1);
	}

	@Test
	public void leftRecursiveRuleAnalyzerToStringListsCollectedAlts() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"e : e '*' e | e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n");
		semanticProcess(g);
		LeftRecursiveRuleAnalyzer analyzer =
			new LeftRecursiveRuleAnalyzer(g.getRule("e").ast, g.tool, "e", "Java");
		String text = analyzer.toString();
		assertTrue(text.contains("PrecRuleOperatorCollector"));
	}

	@Test
	public void collectorsAndEscapeParsingUtilityConstructorsAreUsable() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		assertNotNull(new RuleCollector(g).getErrorManager());
		assertNotNull(new SymbolCollector(g).getErrorManager());

		EscapeSequenceParsing.Result escape = EscapeSequenceParsing.parseEscape("\\n", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.CODE_POINT, escape.type);
		assertEquals('\n', escape.codePoint);
		assertTrue(Modifier.isAbstract(EscapeSequenceParsing.class.getModifiers()));
		assertTrue(Modifier.isAbstract(UnicodeDataTemplateController.class.getModifiers()));
	}

	@Test
	public void malformedGrammarStillProducesParserDiagnostics() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ");
		assertTrue(g.tool.getNumErrors() > 0);
		assertNotNull(g.ast);
	}
}
