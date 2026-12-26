/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.AbstractParseTreeVisitor;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.ParserTestSupport.HybridTokenParseTree;
import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.newInstance;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated unit tests for {@link RuleContext}, {@link ParserRuleContext},
 * {@link RuleContextWithAltNum}, {@link InterpreterRuleContext},
 * {@link Parser#consume} leaf attachment, and {@link AbstractParseTreeVisitor}.
 */
public class TestRuleContextAndParserRuleContext {

	private static final class CustomChildCtx extends ParserRuleContext {
		CustomChildCtx(ParserRuleContext parent, int state) {
			super(parent, state);
		}
	}

	private static final class RuleContextWithIndex extends RuleContext {
		private final int ruleIndex;

		RuleContextWithIndex(RuleContext parent, int invokingState, int ruleIndex) {
			super(parent, invokingState);
			this.ruleIndex = ruleIndex;
		}

		@Override
		public int getRuleIndex() {
			return ruleIndex;
		}
	}

	private static TerminalNodeImpl leaf(int type, String text) {
		return new TerminalNodeImpl(new CommonToken(type, text));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testRuleContextCoreToStringTreeIntervalsAndSubclasses() throws Exception {
		// 1. depth, isEmpty, getChildContext, defaults, setParent
		RuleContext root = new RuleContext();
		assertTrue(root.isEmpty());
		assertEquals(1, root.depth());
		assertEquals(-1, root.invokingState);
		assertEquals(0, root.getChildCount());
		assertNull(root.getChild(0));
		assertEquals("", root.getText());
		assertEquals(-1, root.getRuleIndex());
		assertEquals(ATN.INVALID_ALT_NUMBER, root.getAltNumber());
		root.setAltNumber(2);
		assertEquals(ATN.INVALID_ALT_NUMBER, root.getAltNumber());
		assertSame(Interval.INVALID, root.getSourceInterval());
		assertSame(root, root.getRuleContext());
		assertSame(root, root.getPayload());

		RuleContext child = new RuleContext(root, 5);
		assertFalse(child.isEmpty());
		assertEquals(2, child.depth());
		assertEquals(5, child.invokingState);
		assertSame(root, child.parent);
		assertEquals(3, RuleContext.getChildContext(child, 9).depth());

		RuleContext reparented = new RuleContext();
		reparented.setParent(root);
		assertSame(root, reparented.getParent());

		// 2. toString overloads (without names, with Recognizer, with stop, out-of-bounds ruleIndex)
		RuleContext gchild = new RuleContext(new RuleContext(new RuleContext(), 3), 7);
		assertEquals("[]", new RuleContext().toString());
		assertEquals("[3]", new RuleContext(new RuleContext(), 3).toString());
		assertEquals("[7 3]", gchild.toString());

		List<String> names = Arrays.asList("s", "expr", "atom");
		RuleContextWithIndex idxRoot = new RuleContextWithIndex(null, -1, 0);
		RuleContextWithIndex idxChild = new RuleContextWithIndex(idxRoot, 1, 1);
		assertEquals("[s]", idxRoot.toString(names));
		assertEquals("[expr s]", idxChild.toString(names));
		assertEquals("[expr ]", idxChild.toString(names, idxRoot));
		assertEquals("[-1]", new RuleContextWithIndex(null, -1, -1).toString(names));
		assertEquals("[99]", new RuleContextWithIndex(null, -1, 99).toString(names));

		MiniParser parser = new MiniParser(null, new ATN(ATNType.PARSER, 2), null, new String[] { "s", "expr" }, false, true);
		assertEquals("[expr s]", idxChild.toString(parser));
		assertEquals("[expr ]", idxChild.toString(parser, idxRoot));
		assertEquals("[7 3]", gchild.toString((Recognizer<?, ?>) null));
		assertEquals("[7 ]", gchild.toString((Recognizer<?, ?>) null, gchild.parent));
		assertEquals("[]", root.toStringTree());
		assertEquals("[]", root.toStringTree((List<String>) null));
		assertEquals("s", new InterpreterRuleContext(null, -1, 0).toStringTree(Arrays.asList("s", "expr")));

		// 3. ParseTree.setParent default UOE, ParserRuleContext.EMPTY, and IterativeParseTreeWalker declared walk
		assertSame(ParserRuleContext.EMPTY, ParserRuleContext.emptyContext());
		Method walkMethod = IterativeParseTreeWalker.class.getDeclaredMethod("walk", ParseTreeListener.class, ParseTree.class);
		assertEquals(IterativeParseTreeWalker.class, walkMethod.getDeclaringClass());
		ParseTree bareTree = new ParseTree() {
			@Override public ParseTree getParent() { return null; }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public Object getPayload() { return null; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public String getText() { return ""; }
			@Override public String toStringTree() { return ""; }
			@Override public String toStringTree(Parser p) { return ""; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return null; }
		};
		assertThrows(UnsupportedOperationException.class, () -> bareTree.setParent(new RuleContext()));

		// 4. accept() calls visitChildren
		final boolean[] visited = { false };
		root.accept(new ParseTreeVisitor<Void>() {
			@Override public Void visit(ParseTree tree) { return null; }
			@Override public Void visitChildren(RuleNode node) {
				visited[0] = true;
				return null;
			}
			@Override public Void visitTerminal(TerminalNode node) { return null; }
			@Override public Void visitErrorNode(ErrorNode node) { return null; }
		});
		assertTrue(visited[0]);

		// 5. ParserRuleContext empty lookups, toInfoString, source intervals, deprecated addChild/addErrorNode
		ParserRuleContext emptyPrc = new ParserRuleContext();
		assertNull(emptyPrc.getChild(0));
		assertNull(emptyPrc.getChild(ParserRuleContext.class, 0));
		assertNull(emptyPrc.getToken(1, 0));
		assertTrue(emptyPrc.getTokens(1).isEmpty());
		assertNull(emptyPrc.getRuleContext(ParserRuleContext.class, 0));
		assertTrue(emptyPrc.getRuleContexts(ParserRuleContext.class).isEmpty());
		assertSame(Interval.INVALID, emptyPrc.getSourceInterval());

		ParserRuleContext infoCtx = new ParserRuleContext(null, -1);
		infoCtx.start = tokAt(1, "s", 2);
		infoCtx.stop = tokAt(1, "e", 5);
		assertEquals(Interval.of(2, 5), infoCtx.getSourceInterval());
		assertSame(infoCtx.start, infoCtx.getStart());
		assertSame(infoCtx.stop, infoCtx.getStop());
		assertTrue(infoCtx.toInfoString(parser).contains("start="));
		infoCtx.stop = null;
		assertEquals(Interval.of(2, 1), infoCtx.getSourceInterval());
		infoCtx.stop = tokAt(1, "before", 0);
		assertEquals(Interval.of(2, 1), infoCtx.getSourceInterval());

		ParserRuleContext depCtx = new ParserRuleContext();
		depCtx.addChild(new CommonToken(1, "hello"));
		depCtx.addChild(new CommonToken(2, "world"));
		assertEquals("helloworld", depCtx.getText());
		assertEquals("hello", depCtx.getToken(1, 0).getText());
		assertEquals(1, depCtx.getTokens(1).size());
		assertNull(depCtx.getToken(99, 0));
		depCtx.addErrorNode(new CommonToken(9, "!"));
		assertTrue(depCtx.getChild(2) instanceof ErrorNode);
		depCtx.removeLastChild();
		assertEquals(2, depCtx.getChildCount());

		// addChild(TerminalNode) & addErrorNode(ErrorNode) link parent; custom ErrorNode accepted
		ParserRuleContext otherParent = new ParserRuleContext();
		TerminalNodeImpl repLeaf = new TerminalNodeImpl(new CommonToken(1, "x"));
		repLeaf.setParent(otherParent);
		depCtx.addChild((TerminalNode) repLeaf);
		assertSame(depCtx, repLeaf.getParent());
		ErrorNodeImpl repErr = new ErrorNodeImpl(new CommonToken(1, "bad"));
		repErr.setParent(otherParent);
		assertSame(repErr, depCtx.addErrorNode(repErr));
		assertSame(depCtx, repErr.getParent());
		ErrorNode customErr = new ErrorNode() {
			@Override public Token getSymbol() { return tokAt(Token.INVALID_TYPE, "err", 0); }
			@Override public RuleNode getParent() { return null; }
			@Override public void setParent(RuleContext p) { }
			@Override public Object getPayload() { return getSymbol(); }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public String toStringTree() { return "err"; }
			@Override public String toStringTree(Parser p) { return "err"; }
			@Override public String getText() { return "err"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitErrorNode(this); }
		};
		assertSame(customErr, depCtx.addErrorNode(customErr));
		depCtx.addChild((TerminalNode) customErr);
		assertEquals("s", idxRoot.toStringTree(parser));

		// 6. RuleContextWithAltNum & InterpreterRuleContext constructors
		RuleContextWithAltNum altCtx = new RuleContextWithAltNum();
		assertEquals(ATN.INVALID_ALT_NUMBER, altCtx.getAltNumber());
		altCtx.setAltNumber(3);
		assertEquals(3, altCtx.getAltNumber());
		RuleContextWithAltNum altChild = new RuleContextWithAltNum(depCtx, 7);
		assertSame(depCtx, altChild.getParent());
		assertEquals(7, altChild.invokingState);

		assertEquals(-1, new InterpreterRuleContext().getRuleIndex());
		InterpreterRuleContext irc = new InterpreterRuleContext(depCtx, 5, 12);
		assertEquals(12, irc.getRuleIndex());
		assertEquals(5, irc.invokingState);
		assertSame(depCtx, irc.getParent());
		InterpreterRuleContext privIrc = newInstance(InterpreterRuleContext.class, new Class<?>[] { int.class }, 7);
		assertEquals(7, privIrc.getRuleIndex());
	}

	@Test
	public void testParserConsumeAttachTokenVariantsAndVisitorEdgeCases() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		CommonToken t1 = new CommonToken(1, "x");
		CommonToken t2 = new CommonToken(2, "y");

		// 1. Default Parser uses lazy leaves; overridden createTerminalNode forces eager factory
		MiniParser defP = new MiniParser(ParserTestSupport.streamOfTokens(t1, t2), atn, true);
		ParserRuleContext defCtx = new ParserRuleContext();
		defP._ctx = defCtx;
		defP.consume();
		defP.consume();
		assertEquals("xy", defCtx.getText());
		assertSame(defCtx, defCtx.getChild(0).getParent());

		final int[] factoryCalls = new int[1];
		MiniParser customFactoryP = new MiniParser(ParserTestSupport.streamOfTokens(t1), atn, true) {
			@Override
			public TerminalNode createTerminalNode(ParserRuleContext parent, Token t) {
				factoryCalls[0]++;
				return new TerminalNodeImpl(t, parent);
			}
		};
		ParserRuleContext customCtx = new ParserRuleContext();
		customFactoryP._ctx = customCtx;
		customFactoryP.consume();
		assertEquals(1, factoryCalls[0]);
		assertSame(t1, ((TerminalNode) customCtx.getChild(0)).getSymbol());

		// 2. Listener & errorRecoveryMode stay eager after rule child; tree-off with listener fires visitTerminal
		final List<String> visited = new ArrayList<String>();
		ParseTreeListener rec = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { visited.add(node.getText()); }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		MiniParser lisP = new MiniParser(ParserTestSupport.streamOfTokens(t1, t2), atn, true);
		lisP.addParseListener(rec);
		ParserRuleContext lisCtx = new ParserRuleContext();
		lisCtx.addAnyChild(new CustomChildCtx(lisCtx, 0));
		lisP._ctx = lisCtx;
		lisP.consume();
		assertTrue(((SmallChildList) lisCtx.children).rawGet(1, 2) instanceof TerminalNodeImpl);
		lisP.setBuildParseTree(false);
		lisP.consume();
		assertEquals(Arrays.asList("x", "y"), visited);

		MiniParser errP = new MiniParser(ParserTestSupport.streamOfTokens(t1), atn, true);
		ParserRuleContext errCtx = new ParserRuleContext();
		errCtx.addAnyChild(new CustomChildCtx(errCtx, 0));
		errP._ctx = errCtx;
		errP.errorRecoveryMode = true;
		errP.consume();
		assertTrue(((SmallChildList) errCtx.children).rawGet(1, 2) instanceof ErrorNodeImpl);

		// 3. ParserDiagnostics.attachConsumedToken via consume(Token): CustomToken, ArrayList, ParseTreeToken, unowned SmallChildList
		List<Token> seed = new ArrayList<Token>();
		for (int i = 0; i < 20; i++) {
			seed.add(new CommonToken(1, "s" + i));
		}
		MiniParser attachP = new MiniParser(new CommonTokenStream(new ListTokenSource(seed)), atn, true);
		ParserRuleContext c1 = new ParserRuleContext();
		attachP._ctx = c1;
		for (int i = 1; i <= 4; i++) {
			attachP.consume(new NonWritableToken(i, Token.DEFAULT_CHANNEL, "c" + i, 0));
		}
		assertEquals(4, c1.getChildCount());
		assertEquals("c4", c1.getChild(3).getText());

		ParserRuleContext c2 = new ParserRuleContext();
		c2.children = new ArrayList<ParseTree>();
		attachP._ctx = c2;
		attachP.consume(new CommonToken(5, "std"));
		attachP.consume(new NonWritableToken(1, Token.DEFAULT_CHANNEL, "nc", 0));
		assertEquals("stdnc", c2.getText());

		ParserRuleContext c3 = new ParserRuleContext();
		attachP._ctx = c3;
		HybridTokenParseTree ptTok = new HybridTokenParseTree(6, "pt");
		attachP.consume(ptTok);
		assertSame(ptTok, ((TerminalNode) c3.getChild(0)).getSymbol());

		ParserRuleContext c4 = new ParserRuleContext();
		SmallChildList unowned = new SmallChildList(null, new CommonToken(7, "u0"));
		c4.children = unowned;
		attachP._ctx = c4;
		attachP.consume(new CommonToken(8, "u1"));
		attachP.consume(new CommonToken(9, "u2"));
		attachP.consume(new CommonToken(10, "u3"));
		assertSame(c4, unowned.owner);
		assertEquals(4, c4.getChildCount());

		// Tree-ON growth past initial tail capacity + Tree-OFF without listeners
		ParserRuleContext bigCtx = new ParserRuleContext();
		attachP._ctx = bigCtx;
		for (int i = 0; i < 18; i++) {
			attachP.consume();
		}
		assertEquals(18, bigCtx.getChildCount());
		List<ParseTree> extra = new ArrayList<ParseTree>();
		for (int i = 0; i < 20; i++) {
			extra.add(leaf(1, "x" + i));
		}
		assertTrue(bigCtx.children.addAll(extra));
		assertEquals(38, bigCtx.getChildCount());

		attachP.setBuildParseTree(false);
		ParserRuleContext offCtx = new ParserRuleContext();
		attachP._ctx = offCtx;
		attachP.consume();
		assertEquals(0, offCtx.getChildCount());

		// 4. RuleContext.getText() null-text leaf & AbstractParseTreeVisitor.visitChildren edge cases
		ParserRuleContext singleNullText = new ParserRuleContext();
		singleNullText.addChild(new TerminalNodeImpl(new CommonToken(1), singleNullText));
		assertEquals("null", singleNullText.getText());

		AbstractParseTreeVisitor<String> visitor = new AbstractParseTreeVisitor<String>() {
			@Override protected String defaultResult() { return ""; }
			@Override protected String aggregateResult(String agg, String next) { return agg + next; }
			@Override public String visitTerminal(TerminalNode node) { return node.getText(); }
			@Override protected boolean shouldVisitNextChild(RuleNode node, String currentResult) {
				return currentResult.length() < 1;
			}
		};
		assertEquals("", visitor.visitChildren(new ParserRuleContext()));
		assertEquals("x", visitor.visitChildren(defCtx));
		final TerminalNodeImpl zLeaf = leaf(1, "Z");
		RuleNode nonPrc = new RuleNode() {
			@Override public RuleContext getRuleContext() { return null; }
			@Override public RuleNode getParent() { return null; }
			@Override public Object getPayload() { return null; }
			@Override public ParseTree getChild(int i) { return i == 0 ? zLeaf : null; }
			@Override public int getChildCount() { return 1; }
			@Override public String toStringTree() { return "Z"; }
			@Override public String toStringTree(Parser p) { return "Z"; }
			@Override public String getText() { return "Z"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitChildren(this); }
		};
		assertEquals("Z", visitor.visitChildren(nonPrc));
	}
}
