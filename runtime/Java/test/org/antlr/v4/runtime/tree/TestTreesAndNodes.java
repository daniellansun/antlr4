/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.RuntimeCoreTestSupport.LogCheckAction;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.runtime.misc.RuleDependencyChecker;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.assertThrowsContaining;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.withQuietLogger;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link TerminalNodeImpl}, {@link ErrorNodeImpl},
 * {@link ParseTreeProperty}, {@link ParseTreeWalker}, {@link IterativeParseTreeWalker},
 * {@link AbstractParseTreeVisitor}, {@link Trees}, and cross-package
 * {@link RuleDependencyChecker} illegal-access warning handling.
 */
public class TestTreesAndNodes {

	static class IndexedRuleContext extends ParserRuleContext {
		private final int ruleIndex;
		IndexedRuleContext(int ruleIndex) { this.ruleIndex = ruleIndex; }
		IndexedRuleContext(ParserRuleContext parent, int invokingState, int ruleIndex) {
			super(parent, invokingState);
			this.ruleIndex = ruleIndex;
		}
		@Override public int getRuleIndex() { return ruleIndex; }
	}

	private static CommonToken tok(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static TerminalNodeImpl term(int type, String text) {
		return new TerminalNodeImpl(new CommonToken(type, text));
	}

	private static ErrorNodeImpl err(int type, String text) {
		return new ErrorNodeImpl(new CommonToken(type, text));
	}

	private static Parser stubParser(final String[] ruleNames, final Vocabulary vocab) {
		TokenStream ts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		return new Parser(ts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String[] getRuleNames() { return ruleNames; }
			@Override public String getGrammarFileName() { return "Stub.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
		};
	}

	/** Builds: root(rule0) -> child(rule1) -> ID("x"), INT("1"); root also has ErrorNode("bad") and EOF. */
	private static IndexedRuleContext sampleTree() {
		IndexedRuleContext root = new IndexedRuleContext(0);
		IndexedRuleContext child = new IndexedRuleContext(root, 0, 1);
		child.setParent(root);
		child.addChild(term(1, "x"));
		child.addChild(term(2, "1"));
		child.start = tok(1, "x", 0);
		child.stop = tok(2, "1", 1);

		root.addAnyChild(child);
		root.addErrorNode(err(3, "bad"));
		root.addChild(new TerminalNodeImpl(new CommonToken(Token.EOF, "<EOF>")));
		root.start = tok(1, "x", 0);
		root.stop = tok(Token.EOF, "<EOF>", 2);
		return root;
	}

	@Test
	public void terminalErrorNodesAndParseTreeProperty() {
		CommonToken t = tok(5, "hello", 3);
		TerminalNodeImpl node = new TerminalNodeImpl(t);
		assertSame(t, node.getSymbol());
		assertSame(t, node.getPayload());
		assertEquals("hello", node.getText());
		assertEquals("hello", node.toString());
		assertEquals("hello", node.toStringTree());
		assertEquals("hello", node.toStringTree(null));
		assertNull(node.getParent());
		assertNull(node.getChild(0));
		assertEquals(0, node.getChildCount());
		assertEquals(new Interval(3, 3), node.getSourceInterval());

		ParserRuleContext parent = new ParserRuleContext();
		node.setParent(parent);
		assertSame(parent, node.getParent());

		assertEquals("<EOF>", new TerminalNodeImpl(new CommonToken(Token.EOF)).toString());
		TerminalNodeImpl nullSym = new TerminalNodeImpl(null);
		assertEquals("<null>", nullSym.toString());
		assertNull(nullSym.getText());
		assertEquals(Interval.INVALID, nullSym.getSourceInterval());

		ErrorNodeImpl e = err(9, "oops");
		assertEquals(Integer.valueOf(42), e.accept(new AbstractParseTreeVisitor<Integer>() {
			@Override public Integer visitErrorNode(ErrorNode errorNode) { return 42; }
		}));
		assertEquals("x", term(1, "x").accept(new AbstractParseTreeVisitor<String>() {
			@Override public String visitTerminal(TerminalNode terminalNode) { return terminalNode.getText(); }
		}));

		ParseTreeProperty<Integer> props = new ParseTreeProperty<Integer>();
		assertNull(props.get(parent));
		props.put(parent, 36);
		assertEquals(Integer.valueOf(36), props.get(parent));
		assertEquals(Integer.valueOf(36), props.removeFrom(parent));
		assertNull(props.get(parent));
	}

	@Test
	public void walkerIterativeGrowthAndAbstractVisitor() {
		IndexedRuleContext root = sampleTree();
		final List<String> events = new ArrayList<String>();
		ParseTreeWalker.DEFAULT.walk(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) { events.add("term:" + n.getText()); }
			@Override public void visitErrorNode(ErrorNode n) { events.add("err:" + n.getText()); }
			@Override public void enterEveryRule(ParserRuleContext ctx) { events.add("enter:" + ctx.getRuleIndex()); }
			@Override public void exitEveryRule(ParserRuleContext ctx) { events.add("exit:" + ctx.getRuleIndex()); }
		}, root);
		assertTrue(events.contains("enter:0") && events.contains("enter:1"));
		assertTrue(events.contains("exit:0") && events.contains("exit:1"));
		assertTrue(events.contains("term:x") && events.contains("term:1") && events.contains("err:bad"));
		assertTrue(events.indexOf("enter:0") < events.indexOf("exit:0"));

		// Deep chain (> 64) on IterativeParseTreeWalker subclass forces stack resize
		ParserRuleContext deepRoot = new ParserRuleContext();
		ParserRuleContext cur = deepRoot;
		for (int i = 0; i < 70; i++) {
			ParserRuleContext next = new ParserRuleContext(cur, -1);
			cur.addChild(next);
			cur = next;
		}
		cur.addChild(new TerminalNodeImpl(tok(1, "leaf", 0)));
		final int[] counts = new int[3];
		new IterativeParseTreeWalker() {}.walk(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) { counts[0]++; }
			@Override public void visitErrorNode(ErrorNode n) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) { counts[1]++; }
			@Override public void exitEveryRule(ParserRuleContext ctx) { counts[2]++; }
		}, deepRoot);
		assertEquals(1, counts[0]);
		assertEquals(71, counts[1]);
		assertEquals(71, counts[2]);

		// AbstractParseTreeVisitor default methods, aggregation, and short-circuit on RuleNode & CustomRuleNode
		AbstractParseTreeVisitor<Object> defaults = new AbstractParseTreeVisitor<Object>() {};
		assertNull(defaults.visitTerminal(term(1, "x")));
		assertNull(defaults.visitErrorNode(err(2, "bad")));
		IndexedRuleContext leafParent = new IndexedRuleContext(0);
		leafParent.addAnyChild(term(1, "x"));
		assertNull(defaults.visitChildren(leafParent));
		assertNull(defaults.visit(term(1, "x")));

		String agg = new AbstractParseTreeVisitor<String>() {
			@Override public String visitTerminal(TerminalNode n) { return n.getText() == null ? "" : n.getText(); }
			@Override public String visitErrorNode(ErrorNode n) { return "ERR"; }
			@Override protected String defaultResult() { return ""; }
			@Override protected String aggregateResult(String a, String b) { return a.isEmpty() ? b : a + "," + b; }
		}.visit(root);
		assertTrue(agg.contains("x") && agg.contains("1") && agg.contains("ERR"));

		IndexedRuleContext three = new IndexedRuleContext(0);
		three.addAnyChild(term(1, "a"));
		three.addAnyChild(term(1, "b"));
		three.addAnyChild(term(1, "c"));
		assertEquals("a", new AbstractParseTreeVisitor<String>() {
			@Override public String visitTerminal(TerminalNode n) { return n.getText(); }
			@Override protected boolean shouldVisitNextChild(RuleNode n, String res) { return res == null; }
		}.visitChildren(three));

		// Custom non-ParserRuleContext RuleNode short-circuit
		CustomRuleNode custom = new CustomRuleNode(0, Arrays.<ParseTree>asList(term(1, "a"), term(1, "b")));
		final List<String> visited = new ArrayList<String>();
		assertEquals("a", new AbstractParseTreeVisitor<String>() {
			@Override protected boolean shouldVisitNextChild(RuleNode n, String r) { return visited.isEmpty(); }
			@Override public String visitTerminal(TerminalNode n) {
				visited.add(n.getText());
				return n.getText();
			}
		}.visit(custom));
		assertEquals(Collections.singletonList("a"), visited);
	}

	@Test
	public void treesFormattingQueriesAncestorsAndStripChildren() {
		IndexedRuleContext root = sampleTree();
		List<String> ruleNames = Arrays.asList("prog", "stat");
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "ID" });

		String lisp = Trees.toStringTree(root, ruleNames);
		assertTrue(lisp.startsWith("(") && lisp.contains("prog") && lisp.contains("stat") && lisp.contains("x"));
		assertEquals(Trees.toStringTree(root), Trees.toStringTree(root, (List<String>) null));
		assertNotNull(Trees.getNodeText(root, (List<String>) null));
		assertEquals("prog", Trees.getNodeText(root, ruleNames));
		assertNotNull(Trees.getNodeText(root, (Parser) null));
		assertNotNull(Trees.toStringTree(root, (Parser) null));
		assertEquals("id", Trees.getNodeText(term(1, "id"), ruleNames));
		assertEquals("id", Trees.getNodeText(term(1, "id"), (List<String>) null));
		assertEquals("bad", Trees.getNodeText(err(1, "bad"), ruleNames));

		IndexedRuleContext withAlt = new IndexedRuleContext(0) {
			@Override public int getAltNumber() { return 2; }
		};
		assertEquals("r:2", Trees.getNodeText(withAlt, Collections.singletonList("r")));

		Parser nullRulesParser = stubParser(null, vocab);
		Parser validRulesParser = stubParser(new String[] { "r0", "r1" }, vocab);
		assertEquals("x", Trees.getNodeText(term(1, "x"), nullRulesParser));
		assertNotNull(Trees.toStringTree(root, nullRulesParser));
		assertTrue(Trees.toStringTree(root, validRulesParser).contains("r0"));
		assertNull(Trees.findNodeSuchThat(null, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return false; }
		}));
		PlainTree plain = new PlainTree();
		assertEquals("plain-payload", Trees.getNodeText(plain, nullRulesParser));
		assertEquals("plain-payload", Trees.getNodeText(plain, validRulesParser));
		assertEquals("null-sym-payload", Trees.getNodeText(new NullSymbolTerminal(), Collections.singletonList("r0")));

		TerminalNodeImpl pureLeaf = term(1, "42");
		PureSemanticSpec<String> spec = new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token token) { return token.getText(); }
			@Override public String reduceAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				return "r" + ruleIndex + ":" + childValues.get(0);
			}
		};
		assertEquals("42", Trees.evaluatePureTree(pureLeaf, spec));
		List<String> pureOut = new ArrayList<String>();
		assertTrue(Trees.tryEvaluatePureTree(pureLeaf, spec, pureOut));
		assertEquals(Collections.singletonList("42"), pureOut);
		assertEquals("r3:42", Trees.evaluatePureTree(new CustomRuleNode(3, Collections.<ParseTree>singletonList(pureLeaf)), spec));

		// Children, ancestors, isAncestorOf, findAll, descendants, findNodeSuchThat
		assertEquals(3, Trees.getChildren(root).size());
		ParseTree child = root.getChild(0);
		ParseTree grandchild = child.getChild(0);
		assertEquals(Arrays.<Tree>asList(root, child), Trees.getAncestors(grandchild));
		assertTrue(Trees.getAncestors(root).isEmpty());
		assertTrue(Trees.isAncestorOf(child, grandchild));
		assertFalse(Trees.isAncestorOf(grandchild, child) || Trees.isAncestorOf(null, child)
			|| Trees.isAncestorOf(root, null) || Trees.isAncestorOf(root, grandchild));

		Collection<ParseTree> toks = Trees.findAllTokenNodes(root, 1);
		assertEquals(1, toks.size());
		assertEquals("x", ((TerminalNode) toks.iterator().next()).getText());
		assertEquals(1, Trees.findAllRuleNodes(root, 1).size());
		List<ParseTree> desc = Trees.getDescendants(root);
		assertTrue(desc.size() >= 5 && desc.get(0) == root);
		@SuppressWarnings("deprecation")
		List<ParseTree> depDesc = Trees.descendants(root);
		assertEquals(desc.size(), depDesc.size());

		Tree found = Trees.findNodeSuchThat(root, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return t instanceof TerminalNode && "1".equals(((TerminalNode) t).getText()); }
		});
		assertEquals("1", ((TerminalNode) found).getText());
		assertNull(Trees.findNodeSuchThat(root, t -> false));

		// getRootOfSubtreeEnclosingRegion
		assertEquals(1, Trees.getRootOfSubtreeEnclosingRegion(root, 0, 1).getRuleIndex());
		assertNull(Trees.getRootOfSubtreeEnclosingRegion(term(1, "x"), 0, 0));
		ParserRuleContext noStop = new ParserRuleContext();
		noStop.start = tok(1, "a", 2);
		assertSame(noStop, Trees.getRootOfSubtreeEnclosingRegion(noStop, 2, 10));
		assertNull(Trees.getRootOfSubtreeEnclosingRegion(noStop, 1, 10));
		ParserRuleContext bounded = new ParserRuleContext();
		bounded.start = tok(1, "a", 2);
		bounded.stop = tok(1, "b", 5);
		assertSame(bounded, Trees.getRootOfSubtreeEnclosingRegion(bounded, 2, 5));
		assertNull(Trees.getRootOfSubtreeEnclosingRegion(bounded, 2, 6));

		// stripChildrenOutOfRange (null guard, sibling untouched, ancestor out-of-range replaced with "...")
		Trees.stripChildrenOutOfRange(null, bounded, 0, 1);
		ParserRuleContext parent = new ParserRuleContext();
		parent.start = tok(1, "s", 0);
		parent.stop = tok(1, "e", 20);
		TerminalNodeImpl termChild = new TerminalNodeImpl(tok(1, "t", 0));
		ParserRuleContext leftChild = rangeCtx(parent, 1, 2);
		ParserRuleContext midChild = rangeCtx(parent, 5, 7);
		ParserRuleContext rightChild = rangeCtx(parent, 15, 18);
		ParserRuleContext rootChild = rangeCtx(parent, 19, 20);
		ParserRuleContext gc = new ParserRuleContext(rootChild, -1);
		rootChild.addChild(gc);
		parent.addChild(termChild);
		parent.addChild(leftChild);
		parent.addChild(midChild);
		parent.addChild(rightChild);
		parent.addChild(rootChild);

		Trees.stripChildrenOutOfRange(parent, gc, 4, 10);
		assertSame(termChild, parent.getChild(0));
		assertSame(leftChild, parent.getChild(1));
		assertSame(midChild, parent.getChild(2));
		assertEquals("...", parent.getChild(4).getText());
	}

	private static ParserRuleContext rangeCtx(ParserRuleContext parent, int start, int stop) {
		ParserRuleContext c = new ParserRuleContext(parent, -1);
		c.start = tok(1, "x", start);
		c.stop = tok(1, "x", stop);
		return c;
	}

	// Cross-package inaccessible recognizer in org.antlr.v4.runtime.tree triggers IllegalAccessException
	// inside RuleDependencyChecker (which lives in org.antlr.v4.runtime.misc).
	abstract static class CrossPkgHiddenRecognizer extends Parser {
		public static final String[] ruleNames = { "alpha" };
		public static final int RULE_alpha = 0;
		CrossPkgHiddenRecognizer(TokenStream input) { super(input); }
		@RuleVersion(1) public void alpha() {}
	}

	@RuleDependency(recognizer = CrossPkgHiddenRecognizer.class, rule = 0, version = 0)
	public static class CrossPkgHiddenDependent {
	}

	@Test
	public void crossPackageInaccessibleRecognizerTriggersIllegalAccessWarning() throws Exception {
		withQuietLogger(RuleDependencyChecker.class.getName(), new LogCheckAction() {
			@Override
			public void run(List<LogRecord> records) {
				assertThrowsContaining(IllegalStateException.class, "unknown rule 0@0", () -> RuleDependencyChecker.checkDependencies(CrossPkgHiddenDependent.class));
				int illegalAccessCount = 0;
				for (LogRecord r : records) {
					if (r.getLevel() == Level.WARNING && r.getThrown() instanceof IllegalAccessException) {
						illegalAccessCount++;
					}
				}
				assertTrue("Expected >= 2 WARNING logs with IllegalAccessException", illegalAccessCount >= 2);
			}
		});
	}

	private static final class CustomRuleNode implements RuleNode {
		private final RuleContext ctx;
		private final List<ParseTree> children;
		private RuleNode parent;
		CustomRuleNode(final int ruleIndex, List<ParseTree> children) {
			this.ctx = new RuleContext(null, -1) {
				@Override public int getRuleIndex() { return ruleIndex; }
			};
			this.children = children;
		}
		@Override public RuleContext getRuleContext() { return ctx; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext p) { this.parent = p; }
		@Override public Object getPayload() { return ctx; }
		@Override public ParseTree getChild(int i) { return children.get(i); }
		@Override public int getChildCount() { return children.size(); }
		@Override public String toStringTree() { return "custom"; }
		@Override public String toStringTree(Parser p) { return "custom"; }
		@Override public String getText() { return "custom"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitChildren(this); }
	}

	private static final class PlainTree implements Tree {
		@Override public Tree getParent() { return null; }
		@Override public Object getPayload() { return "plain-payload"; }
		@Override public Tree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return "plain"; }
	}

	private static final class NullSymbolTerminal implements TerminalNode {
		@Override public Token getSymbol() { return null; }
		@Override public RuleNode getParent() { return null; }
		@Override public void setParent(RuleContext p) {}
		@Override public Object getPayload() { return "null-sym-payload"; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return "null-sym"; }
		@Override public String toStringTree(Parser p) { return "null-sym"; }
		@Override public String getText() { return "null-sym"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitTerminal(this); }
	}
}
