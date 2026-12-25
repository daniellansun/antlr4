/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.runtime.misc.RuleDependencyChecker;
import org.antlr.v4.runtime.tree.pattern.ParseTreeMatch;
import org.antlr.v4.runtime.tree.pattern.ParseTreePattern;
import org.antlr.v4.runtime.tree.pattern.ParseTreePatternMatcher;
import org.antlr.v4.runtime.tree.pattern.RuleTagToken;
import org.antlr.v4.runtime.tree.xpath.XPath;
import org.antlr.v4.runtime.tree.xpath.XPathLexer;
import org.antlr.v4.runtime.tree.xpath.XPathRuleElement;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@code org.antlr.v4.runtime.tree}, {@code tree.pattern},
 * {@code tree.xpath}, and cross-package {@link RuleDependencyChecker} access checks.
 */
public class TestCovIter1RuntimeTreeAndPattern {

	private static CommonToken tok(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static Parser stubParser(final String[] ruleNames, final Vocabulary vocab) {
		TokenStream ts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		return new Parser(ts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return null; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String[] getRuleNames() { return ruleNames; }
			@Override public String getGrammarFileName() { return "Stub.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
		};
	}

	private static Lexer stubLexer() {
		return new Lexer(CharStreams.fromString("")) {
			@Override public String[] getRuleNames() { return new String[]{"ID"}; }
			@Override public String getGrammarFileName() { return "Stub.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.LEXER, 1); }
		};
	}

	private static final class CustomRuleNode implements RuleNode {
		private final RuleContext ctx;
		private final List<ParseTree> children;
		private RuleNode parent;

		CustomRuleNode(int ruleIndex, List<ParseTree> children) {
			this.ctx = new RuleContext(null, -1) {
				@Override public int getRuleIndex() { return ruleIndex; }
			};
			this.children = children;
		}

		@Override public RuleContext getRuleContext() { return ctx; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext parent) { this.parent = parent; }
		@Override public Object getPayload() { return ctx; }
		@Override public ParseTree getChild(int i) { return children.get(i); }
		@Override public int getChildCount() { return children.size(); }
		@Override public String toStringTree() { return "custom"; }
		@Override public String toStringTree(Parser parser) { return "custom"; }
		@Override public String getText() { return "custom"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitChildren(this); }
	}

	private static final class PlainTree implements Tree {
		@Override public Tree getParent() { return null; }
		@Override public Object getPayload() { return "plain-payload"; }
		@Override public Tree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return "plain"; }
	}

	@Test
	public void testTreesNodeTextEnclosingRegionAndStripChildren() {
		Vocabulary vocab = new VocabularyImpl(new String[]{null, "'a'"}, new String[]{null, "ID"});
		Parser nullRulesParser = stubParser(null, vocab);
		Parser validRulesParser = stubParser(new String[]{"r0", "r1"}, vocab);

		// getNodeText(Tree, Parser) with parser returning null ruleNames (L68 false)
		PlainTree plain = new PlainTree();
		assertEquals("plain-payload", Trees.getNodeText(plain, nullRulesParser));
		assertEquals("plain-payload", Trees.getNodeText(plain, validRulesParser)); // L87 false (not Rule/Error/Terminal)

		// TerminalNode with null symbol (L89 false)
		TerminalNode nullSym = new TerminalNode() {
			@Override public Token getSymbol() { return null; }
			@Override public RuleNode getParent() { return null; }
			@Override public void setParent(RuleContext parent) { }
			@Override public Object getPayload() { return "null-sym-payload"; }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public String toStringTree() { return "null-sym"; }
			@Override public String toStringTree(Parser parser) { return "null-sym"; }
			@Override public String getText() { return "null-sym"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitTerminal(this); }
		};
		assertEquals("null-sym-payload", Trees.getNodeText(nullSym, Arrays.asList("r0")));

		// getRootOfSubtreeEnclosingRegion: stop == null (L222 true1), stop < stopTokenIndex (L222 false2), start > startTokenIndex (L221 false)
		ParserRuleContext noStop = new ParserRuleContext();
		noStop.start = tok(1, "a", 2);
		noStop.stop = null;
		assertSame(noStop, Trees.getRootOfSubtreeEnclosingRegion(noStop, 2, 10));
		assertNull(Trees.getRootOfSubtreeEnclosingRegion(noStop, 1, 10)); // startTokenIndex < r.start

		ParserRuleContext bounded = new ParserRuleContext();
		bounded.start = tok(1, "a", 2);
		bounded.stop = tok(1, "b", 5);
		assertSame(bounded, Trees.getRootOfSubtreeEnclosingRegion(bounded, 2, 5));
		assertNull(Trees.getRootOfSubtreeEnclosingRegion(bounded, 2, 6)); // stopTokenIndex > r.stop

		// stripChildrenOutOfRange: TerminalNode child, left out-of-range, in-range, right out-of-range
		ParserRuleContext parent = new ParserRuleContext();
		parent.start = tok(1, "s", 0);
		parent.stop = tok(1, "e", 20);

		TerminalNodeImpl termChild = new TerminalNodeImpl(tok(1, "t", 0));
		ParserRuleContext leftChild = new ParserRuleContext(parent, -1);
		leftChild.start = tok(1, "l", 1);
		leftChild.stop = tok(1, "l", 2);

		ParserRuleContext midChild = new ParserRuleContext(parent, -1);
		midChild.start = tok(1, "m", 5);
		midChild.stop = tok(1, "m", 7);

		ParserRuleContext rightChild = new ParserRuleContext(parent, -1);
		rightChild.start = tok(1, "r", 15);
		rightChild.stop = tok(1, "r", 18);

		ParserRuleContext rootChild = new ParserRuleContext(parent, -1);
		rootChild.start = tok(1, "x", 19);
		rootChild.stop = tok(1, "x", 20);
		ParserRuleContext grandchild = new ParserRuleContext(rootChild, -1);
		rootChild.addChild(grandchild);

		parent.addChild(termChild);
		parent.addChild(leftChild);
		parent.addChild(midChild);
		parent.addChild(rightChild);
		parent.addChild(rootChild);

		Trees.stripChildrenOutOfRange(parent, grandchild, 4, 10);
		assertSame(termChild, parent.getChild(0));
		assertSame(midChild, parent.getChild(2));
		assertEquals("...", parent.getChild(4).getText());
	}

	@Test
	public void testParseTreeWalkerIterativeGrowthAndSubclassAndVisitorBreak() {
		// Build depth-70 chain of ParserRuleContexts to force ParseTreeWalker.walkIterative stack resize (> 64)
		ParserRuleContext root = new ParserRuleContext();
		ParserRuleContext cur = root;
		for (int i = 0; i < 70; i++) {
			ParserRuleContext next = new ParserRuleContext(cur, -1);
			cur.addChild(next);
			cur = next;
		}
		cur.addChild(new TerminalNodeImpl(tok(1, "leaf", 0)));

		final int[] counts = new int[3];
		ParseTreeListener listener = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { counts[0]++; }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { counts[1]++; }
			@Override public void exitEveryRule(ParserRuleContext ctx) { counts[2]++; }
		};

		// Subclass of IterativeParseTreeWalker triggers L29 false (this.getClass() != IterativeParseTreeWalker.class)
		// AND calls walkIterative which grows nodeStack from 64 -> 128 (L165-168)!
		IterativeParseTreeWalker subWalker = new IterativeParseTreeWalker() {};
		subWalker.walk(listener, root);
		assertEquals(1, counts[0]);
		assertEquals(71, counts[1]);
		assertEquals(71, counts[2]);

		// AbstractParseTreeVisitor on non-ParserRuleContext RuleNode stopping early via shouldVisitNextChild (L60-61)
		CustomRuleNode custom = new CustomRuleNode(0, Arrays.<ParseTree>asList(
			new TerminalNodeImpl(tok(1, "a", 0)),
			new TerminalNodeImpl(tok(1, "b", 1))
		));
		final List<String> visited = new ArrayList<String>();
		AbstractParseTreeVisitor<String> visitor = new AbstractParseTreeVisitor<String>() {
			@Override
			protected boolean shouldVisitNextChild(RuleNode node, String currentResult) {
				return visited.isEmpty();
			}

			@Override
			public String visitTerminal(TerminalNode node) {
				visited.add(node.getText());
				return node.getText();
			}
		};
		assertEquals("a", visitor.visit(custom));
		assertEquals(Collections.singletonList("a"), visited);
	}

	private static final class ExposedPatternMatcher extends ParseTreePatternMatcher {
		ExposedPatternMatcher(Lexer lexer, Parser parser) {
			super(lexer, parser);
		}

		RuleTagToken callGetRuleTagToken(ParseTree t) {
			return getRuleTagToken(t);
		}
	}

	@Test
	public void testParseTreePatternMatchAndXPathEdges() {
		Vocabulary vocab = new VocabularyImpl(new String[]{null, "'a'"}, new String[]{null, "ID"});
		Parser parser = stubParser(new String[]{"r0", "r1"}, vocab);
		ExposedPatternMatcher matcher = new ExposedPatternMatcher(stubLexer(), parser);

		// getRuleTagToken on TerminalNode (L354 false) and RuleNode with 1 non-Terminal child (L356 false2)
		TerminalNodeImpl term = new TerminalNodeImpl(tok(1, "a", 0));
		assertNull(matcher.callGetRuleTagToken(term));
		ParserRuleContext ruleWithRuleChild = new ParserRuleContext();
		ruleWithRuleChild.addChild(new ParserRuleContext());
		assertNull(matcher.callGetRuleTagToken(ruleWithRuleChild));

		// ParseTreeMatch.get(label) when labels maps key to an empty list (L94 size() == 0)
		MultiMap<String, ParseTree> labels = new MultiMap<String, ParseTree>();
		labels.put("empty", new ArrayList<ParseTree>());
		ParseTreePattern pat = new ParseTreePattern(matcher, "a", 0, term);
		ParseTreeMatch match = new ParseTreeMatch(term, pat, labels, null);
		assertNull(match.get("empty"));
		assertNull(match.get("missing"));

		// ParseTreePattern.findAll where XPath matches a node that fails to match pattern (L105 false)
		ParserRuleContext tree = new ParserRuleContext() {
			@Override public int getRuleIndex() { return 0; }
		};
		tree.addChild(new TerminalNodeImpl(tok(1, "b", 0)));
		List<ParseTreeMatch> matches = pat.findAll(tree, "/r0/ID");
		assertTrue(matches.isEmpty());

		// XPath.evaluate encountering a leaf node with childCount == 0 before next path segment (L205 false)
		Collection<ParseTree> emptyRes = XPath.findAll(tree, "/r0/ID/r0", parser);
		assertTrue(emptyRes.isEmpty());

		// XPathRuleElement with invert=true encountering both matching and non-matching rule indices (L33)
		ParserRuleContext container = new ParserRuleContext() {
			@Override public int getRuleIndex() { return 0; }
		};
		ParserRuleContext childR0 = new ParserRuleContext(container, -1) {
			@Override public int getRuleIndex() { return 0; }
		};
		ParserRuleContext childR1 = new ParserRuleContext(container, -1) {
			@Override public int getRuleIndex() { return 1; }
		};
		container.addChild(childR0);
		container.addChild(childR1);

		Collection<ParseTree> inverted = XPath.findAll(container, "/r0/!r0", parser);
		assertEquals(1, inverted.size());
		assertSame(childR1, inverted.iterator().next());

		// XPathRuleElement direct test as well
		XPathRuleElement elem = new XPathRuleElement("r0", 0);
		Collection<ParseTree> direct = elem.evaluate(container);
		assertEquals(1, direct.size());
		assertSame(childR0, direct.iterator().next());

		// XPathLexer.action default branch (L51) leaves lexer state unchanged
		XPathLexer xlexer = new XPathLexer(CharStreams.fromString(""));
		int lineBefore = xlexer.getLine();
		int colBefore = xlexer.getCharPositionInLine();
		int typeBefore = xlexer._type;
		xlexer.action(null, 0, 99);
		assertEquals(lineBefore, xlexer.getLine());
		assertEquals(colBefore, xlexer.getCharPositionInLine());
		assertEquals(typeBefore, xlexer._type);
	}

	// Package-private recognizer in org.antlr.v4.runtime.tree (different package from RuleDependencyChecker)
	// so RuleDependencyChecker.getRuleVersions catches IllegalAccessException (L159-160).
	abstract static class CrossPkgHiddenRecognizer extends Parser {
		public static final String[] ruleNames = { "alpha" };
		public static final int RULE_alpha = 0;

		CrossPkgHiddenRecognizer(TokenStream input) {
			super(input);
		}

		@RuleVersion(1)
		public void alpha() {
		}
	}

	@RuleDependency(recognizer = CrossPkgHiddenRecognizer.class, rule = 0, version = 0)
	public static class CrossPkgHiddenDependent {
	}

	@Test
	public void testCrossPackageInaccessibleRecognizerTriggersIllegalAccessWarning() {
		Logger logger = Logger.getLogger(RuleDependencyChecker.class.getName());
		final List<LogRecord> records = new ArrayList<LogRecord>();
		Handler capture = new Handler() {
			@Override public void publish(LogRecord record) { records.add(record); }
			@Override public void flush() {}
			@Override public void close() {}
		};
		boolean prevUseParent = logger.getUseParentHandlers();
		logger.setUseParentHandlers(false);
		logger.addHandler(capture);
		try {
			try {
				RuleDependencyChecker.checkDependencies(CrossPkgHiddenDependent.class);
				fail("expected IllegalStateException when recognizer ruleNames is inaccessible");
			}
			catch (IllegalStateException expected) {
				assertTrue(expected.getMessage().contains("unknown rule 0@0"));
			}
			int illegalAccessCount = 0;
			for (LogRecord r : records) {
				if (r.getLevel() == Level.WARNING && r.getThrown() instanceof IllegalAccessException) {
					illegalAccessCount++;
				}
			}
			assertTrue("Expected WARNING logs with IllegalAccessException", illegalAccessCount >= 2);
		}
		finally {
			logger.removeHandler(capture);
			logger.setUseParentHandlers(prevUseParent);
		}
	}
}
