/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuntimeCoreTestSupport.ThrowingAction;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureErr;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link XPath}, {@link XPathElement} subclasses,
 * {@link XPathLexer}, and {@link XPathLexerErrorListener}.
 */
public class TestXPath {

	private static class IndexedRuleContext extends ParserRuleContext {
		private final int ruleIndex;
		IndexedRuleContext(int ruleIndex) { this.ruleIndex = ruleIndex; }
		IndexedRuleContext(ParserRuleContext parent, int ruleIndex) {
			super(parent, -1);
			this.ruleIndex = ruleIndex;
		}
		@Override public int getRuleIndex() { return ruleIndex; }
	}

	private static class StubParser extends Parser {
		private final String[] ruleNames;
		private final Vocabulary vocabulary;
		private final ATN atn;

		StubParser(String[] ruleNames, String[] tokenNames, int maxTokenType) {
			super(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())));
			this.ruleNames = ruleNames;
			this.vocabulary = VocabularyImpl.fromTokenNames(tokenNames);
			this.atn = new ATN(ATNType.PARSER, maxTokenType);
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
		@Override public Vocabulary getVocabulary() { return vocabulary; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	/** Tree: prog(0) -> [stat(1) -> [ID("x"), INT("42")], ID("y")]. */
	private static IndexedRuleContext sampleTree() {
		IndexedRuleContext prog = new IndexedRuleContext(0);
		IndexedRuleContext stat = new IndexedRuleContext(prog, 1);
		stat.addChild(new TerminalNodeImpl(new CommonToken(1, "x")));
		stat.addChild(new TerminalNodeImpl(new CommonToken(2, "42")));
		prog.addChild(stat);
		prog.addChild(new TerminalNodeImpl(new CommonToken(1, "y")));
		return prog;
	}

	private static StubParser stubParser() {
		return new StubParser(new String[] { "prog", "stat" }, new String[] { null, "ID", "INT" }, 2);
	}

	@Test
	public void xpathElementsDirectEvaluationAndToString() {
		IndexedRuleContext root = sampleTree();

		XPathTokenElement tok = new XPathTokenElement("ID", 1);
		assertEquals("XPathTokenElement[ID]", tok.toString());
		Collection<ParseTree> ids = tok.evaluate(root);
		assertEquals(1, ids.size());
		assertEquals("y", ((TerminalNodeImpl) ids.iterator().next()).getText());
		tok.invert = true;
		assertEquals("XPathTokenElement[!ID]", tok.toString());
		assertEquals(0, tok.evaluate(root).size());

		XPathTokenElement intTok = new XPathTokenElement("INT", 2);
		assertEquals(1, intTok.evaluate(root.getChild(0)).size());
		intTok.invert = true;
		assertEquals(1, intTok.evaluate(root.getChild(0)).size());

		XPathRuleElement stat = new XPathRuleElement("stat", 1);
		assertTrue(stat.toString().contains("stat"));
		assertEquals(1, stat.evaluate(root).size());
		stat.invert = true;
		assertEquals(0, stat.evaluate(root).size());
		assertEquals(0, new XPathRuleElement("prog", 0).evaluate(root).size());

		// Rule invert with mixed rule children
		IndexedRuleContext container = new IndexedRuleContext(0);
		IndexedRuleContext c0 = new IndexedRuleContext(container, 0);
		IndexedRuleContext c1 = new IndexedRuleContext(container, 1);
		container.addChild(c0);
		container.addChild(c1);
		assertSame(c0, new XPathRuleElement("prog", 0).evaluate(container).iterator().next());
		Collection<ParseTree> inv = XPath.findAll(container, "/prog/!prog", stubParser());
		assertEquals(1, inv.size());
		assertSame(c1, inv.iterator().next());

		// Anywhere & wildcard elements
		assertEquals(2, new XPathTokenAnywhereElement("ID", 1).evaluate(root).size());
		assertEquals(1, new XPathRuleAnywhereElement("stat", 1).evaluate(root).size());
		assertEquals(1, new XPathRuleAnywhereElement("prog", 0).evaluate(root).size());

		XPathWildcardElement star = new XPathWildcardElement();
		assertEquals("XPathWildcardElement[*]", star.toString());
		assertEquals(2, star.evaluate(root).size());
		star.invert = true;
		assertTrue(star.evaluate(root).isEmpty());

		XPathWildcardAnywhereElement all = new XPathWildcardAnywhereElement();
		assertEquals("XPathWildcardAnywhereElement[*]", all.toString());
		assertTrue(all.evaluate(root).size() >= 4);
		all.invert = true;
		assertTrue(all.evaluate(root).isEmpty());
	}

	@Test
	public void xpathFindAllSplitAndErrorValidation() {
		IndexedRuleContext root = sampleTree();
		final StubParser parser = stubParser();

		assertEquals(1, XPath.findAll(root, "/*", parser).size());
		assertEquals(2, XPath.findAll(root, "/*/*", parser).size());
		assertTrue(XPath.findAll(root, "//*", parser).size() >= 4);
		assertEquals(2, XPath.findAll(root, "//ID", parser).size());
		assertEquals(1, XPath.findAll(root, "//stat", parser).size());
		assertEquals(1, XPath.findAll(root, "/prog", parser).size());
		assertEquals("x", XPath.findAll(root, "/prog/stat/ID", parser).iterator().next().getText());
		assertEquals(0, XPath.findAll(root, "/!ID", parser).size());
		assertTrue(XPath.findAll(root, "/prog/ID/prog", parser).isEmpty()); // leaf before next segment
		assertNotNull(XPath.findAll(root, "//!*", parser));

		XPath direct = new XPath(parser, "//INT");
		assertEquals("42", direct.evaluate(root).iterator().next().getText());
		assertEquals(1, direct.split("//ID").length);
		assertEquals(1, direct.split("ID").length);

		XPathElement[] invAny = new XPath(parser, "//!ID").split("//!ID");
		assertEquals(1, invAny.length);
		assertTrue(invAny[0].invert);

		XPathElement[] multiInv = new XPath(parser, "/prog/!stat").split("/prog/!stat");
		assertEquals(2, multiInv.length);
		assertTrue(multiInv[1].invert);

		// Invalid XPath syntax / unknown symbols
		String[] badPaths = { "/", "//", "//NOT_A_TOKEN", "//notARule", "\u0001", "//'x'", "'abc'" };
		for (final String bad : badPaths) {
			IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> new XPath(parser, bad));
			assertNotNull(ex.getMessage());
		}
	}

	@Test
	public void xpathLexerMetadataSempredActionAndErrorListener() throws Exception {
		new XPathLexerErrorListener().syntaxError(null, null, 1, 0, "msg", null);

		// Run tokenization under captureErr so spaces in sample inputs exercise default error path cleanly
		captureErr(new ThrowingAction() {
			@Override
			public void run() {
				XPathLexer uniLex = new XPathLexer(CharStreams.fromString("//\u03B1\u03B2 /!\u4E2D*"));
				assertEquals("XPathLexer.g4", uniLex.getGrammarFileName());
				assertFalse(uniLex.getSerializedATN().isEmpty());
				List<Token> toks = drain(uniLex);
				assertTrue(toks.size() >= 2);

				XPathLexer opLex = new XPathLexer(CharStreams.fromString("//ID / prog ! * 'str'"));
				assertTrue(drain(opLex).size() >= 4);
				assertNotNull(opLex.getVocabulary());
				assertNotNull(opLex.getRuleNames());
				assertNotNull(opLex.getModeNames());
				assertNotNull(opLex.getChannelNames());
				@SuppressWarnings("deprecation")
				String[] tokenNames = opLex.getTokenNames();
				assertNotNull(tokenNames);
				assertNotNull(XPathLexer.VOCABULARY);
			}
		});

		// Direct sempred & action default branches
		XPathLexer lex2 = new XPathLexer(CharStreams.fromString("aZ"));
		lex2.nextToken();
		assertTrue(lex2.sempred(null, 5, 0));
		assertTrue(lex2.sempred(null, 6, 1));
		assertTrue(lex2.sempred(null, 0, 0));
		assertTrue(lex2.sempred(null, 5, 99));
		assertTrue(lex2.sempred(null, 6, 99));

		XPathLexer actLex = new XPathLexer(CharStreams.fromString(""));
		int lineBefore = actLex.getLine();
		int colBefore = actLex.getCharPositionInLine();
		actLex.action(null, 0, 99);
		assertEquals(lineBefore, actLex.getLine());
		assertEquals(colBefore, actLex.getCharPositionInLine());

		// Invalid char error recovery with XPathLexerErrorListener
		XPathLexer errLex = new XPathLexer(CharStreams.fromString("@"));
		errLex.removeErrorListeners();
		errLex.addErrorListener(new XPathLexerErrorListener());
		assertNotNull(errLex.nextToken());
	}

	private static List<Token> drain(XPathLexer lexer) {
		List<Token> out = new ArrayList<Token>();
		Token t;
		while ((t = lexer.nextToken()).getType() != Token.EOF) {
			out.add(t);
		}
		return out;
	}
}
