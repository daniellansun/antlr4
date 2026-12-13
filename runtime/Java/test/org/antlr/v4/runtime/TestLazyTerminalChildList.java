/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for parse-tree leaf deforestation via
 * {@link LazyTerminalChildList}, {@link SmallChildList}, and
 * {@link ParserRuleContext}: lazy {@link TerminalNodeImpl} materialization,
 * observable identity ({@code get(i) == get(i)}), parent invariants,
 * {@link ParserRuleContext#copyFrom} re-parenting, typed accessors, list
 * mutators, and custom {@link Parser#createTerminalNode} override fallback.
 */
public class TestLazyTerminalChildList {

	private static final class CustomChildCtx extends ParserRuleContext {
		CustomChildCtx(ParserRuleContext parent, int state) {
			super(parent, state);
		}
	}

	private static final class CustomToken extends CommonToken {
		CustomToken(int type, String text) {
			super(type, text);
		}
	}

	@Test
	public void testLazyMaterializationIdentityParentAndTypedAccessors() {
		ParserRuleContext root = new ParserRuleContext();
		CommonToken t1 = new CommonToken(1, "a");
		CommonToken t2 = new CommonToken(2, "b");
		CommonToken t3 = new CommonToken(1, "c");
		CustomChildCtx sub1 = new CustomChildCtx(root, 10);
		CustomChildCtx sub2 = new CustomChildCtx(root, 20);

		root.addRawTokenChild(t1);
		root.addAnyChild(sub1);
		root.addRawTokenChild(t2);
		root.addAnyChild(sub2);
		root.addRawTokenChild(t3);

		assertEquals(5, root.getChildCount());
		// Rule-context accessors skip raw Token slots cleanly without throwing
		assertSame(sub1, root.getRuleContext(CustomChildCtx.class, 0));
		assertSame(sub2, root.getRuleContext(CustomChildCtx.class, 1));
		assertNull(root.getRuleContext(CustomChildCtx.class, 2));
		assertEquals(Arrays.<CustomChildCtx>asList(sub1, sub2), root.getRuleContexts(CustomChildCtx.class));

		// getToken materializes and caches the matching leaf with exact parent & identity
		TerminalNode tok1Second = root.getToken(1, 1);
		assertNotNull(tok1Second);
		assertSame(t3, tok1Second.getSymbol());
		assertSame(root, tok1Second.getParent());
		assertSame(tok1Second, root.getChild(4));
		assertSame(tok1Second, root.children.get(4));

		List<? extends TerminalNode> type1Tokens = root.getTokens(1);
		assertEquals(2, type1Tokens.size());
		assertSame(t1, type1Tokens.get(0).getSymbol());
		assertSame(tok1Second, type1Tokens.get(1));
		assertSame(type1Tokens.get(0), root.getChild(0));
		assertSame(root, type1Tokens.get(0).getParent());

		// getChild(TerminalNode.class, i) materializes on demand with stable identity
		TerminalNode secondTerminal = root.getChild(TerminalNode.class, 1);
		assertNotNull(secondTerminal);
		assertSame(t2, secondTerminal.getSymbol());
		assertSame(secondTerminal, root.getChild(2));
		assertNull(root.getChild(-1));
		assertNull(root.getChild(99));
		assertNull(root.getToken(99, 0));
		assertTrue(root.getTokens(99).isEmpty());
	}

	@Test
	public void testCopyFromPreservesRawTokensAndReparentsErrorNodes() {
		ParserRuleContext orig = new ParserRuleContext();
		CommonToken t0 = new CommonToken(1, "x");
		CommonToken t1 = new CommonToken(2, "y");
		CommonToken errTok = new CommonToken(3, "bad");
		ErrorNodeImpl err = new ErrorNodeImpl(errTok);
		err.setParent(orig);

		orig.addRawTokenChild(t0);
		orig.addAnyChild(err);
		orig.addRawTokenChild(t1);

		ParserRuleContext dest = new ParserRuleContext();
		dest.copyFrom(orig);

		assertEquals(3, dest.getChildCount());
		ParseTree d0 = dest.getChild(0);
		assertTrue(d0 instanceof TerminalNodeImpl);
		assertSame(t0, ((TerminalNode) d0).getSymbol());
		assertSame("Materialized leaf in copied context must point to new parent", dest, d0.getParent());
		assertSame(err, dest.getChild(1));
		assertSame("ErrorNodeImpl must be re-parented to destination context", dest, err.getParent());
		ParseTree d2 = dest.getChild(2);
		assertSame(t1, ((TerminalNode) d2).getSymbol());
		assertSame(dest, d2.getParent());

		// Single-child and 2-child copyFrom paths
		ParserRuleContext one = new ParserRuleContext();
		one.addRawTokenChild(t0);
		ParserRuleContext oneCopy = new ParserRuleContext();
		oneCopy.copyFrom(one);
		assertEquals(1, oneCopy.getChildCount());
		assertSame(oneCopy, oneCopy.getChild(0).getParent());

		ParserRuleContext two = new ParserRuleContext();
		two.addRawTokenChild(t0);
		two.addRawTokenChild(t1);
		ParserRuleContext twoCopy = new ParserRuleContext();
		twoCopy.copyFrom(two);
		assertEquals(2, twoCopy.getChildCount());
		assertSame(twoCopy, twoCopy.getChild(1).getParent());
	}

	@Test
	public void testMutatorsIteratorsSubListAndEdgePaths() {
		ParserRuleContext owner = new ParserRuleContext();
		CommonToken t0 = new CommonToken(1, "t0");
		CommonToken t1 = new CommonToken(2, "t1");
		CommonToken t2 = new CommonToken(3, "t2");
		CommonToken t3 = new CommonToken(4, "t3");

		owner.addRawTokenChild(t0);
		owner.addRawTokenChild(t1);
		owner.addRawTokenChild(t2);
		owner.addRawTokenChild(t3);

		// set() returns previously unmaterialized leaf as a detached (parentless) TerminalNodeImpl
		TerminalNodeImpl replacement = new TerminalNodeImpl(new CommonToken(9, "rep"), owner);
		ParseTree old1 = owner.children.set(1, replacement);
		assertTrue(old1 instanceof TerminalNodeImpl);
		assertSame(t1, ((TerminalNode) old1).getSymbol());
		assertNull("set() of unmaterialized raw token must return parentless node", old1.getParent());
		assertSame(replacement, owner.children.get(1));

		// toArray() and typed toArray(T[]) materialize cleanly
		Object[] objArr = owner.children.toArray();
		assertEquals(4, objArr.length);
		assertTrue(objArr[0] instanceof TerminalNodeImpl);
		assertTrue(objArr[3] instanceof TerminalNodeImpl);
		ParseTree[] typedArr = owner.children.toArray(new ParseTree[0]);
		assertEquals(4, typedArr.length);
		assertSame(objArr[0], typedArr[0]);

		// remove(index) and remove(last) return detached (parentless) TerminalNodeImpl
		ParserRuleContext owner2 = new ParserRuleContext();
		owner2.addRawTokenChild(t0);
		owner2.addRawTokenChild(t1);
		owner2.addRawTokenChild(t2);
		ParseTree removed = owner2.children.remove(1);
		assertSame(t1, ((TerminalNode) removed).getSymbol());
		assertNull("remove(mid) of unmaterialized raw token must return parentless node", removed.getParent());
		assertEquals(2, owner2.getChildCount());
		ParseTree removedLast = owner2.children.remove(1);
		assertSame(t2, ((TerminalNode) removedLast).getSymbol());
		assertNull("remove(last) of unmaterialized raw token must return parentless node", removedLast.getParent());
		assertEquals(1, owner2.getChildCount());
		owner2.addRawTokenChild(t1);

		// removeLastChild across sizes 3 -> 2 -> 1 -> 0
		owner2.addRawTokenChild(t3);
		assertEquals(3, owner2.getChildCount());
		owner2.removeLastChild();
		assertEquals(2, owner2.getChildCount());
		owner2.removeLastChild();
		assertEquals(1, owner2.getChildCount());
		owner2.removeLastChild();
		assertEquals(0, owner2.getChildCount());

		// Fail-fast iterator & subList
		owner2.addRawTokenChild(t0);
		owner2.addRawTokenChild(t1);
		owner2.addRawTokenChild(t2);
		List<ParseTree> sub = owner2.children.subList(0, 2);
		assertEquals(2, sub.size());
		assertSame(t0, ((TerminalNode) sub.get(0)).getSymbol());
		ListIterator<ParseTree> lit = owner2.children.listIterator();
		assertTrue(lit.hasNext());
		assertSame(t0, ((TerminalNode) lit.next()).getSymbol());
		Iterator<ParseTree> it = owner2.children.iterator();
		owner2.addRawTokenChild(t3);
		try {
			it.next();
			fail("Expected ConcurrentModificationException");
		}
		catch (ConcurrentModificationException expected) {
			// expected
		}

		// Custom token subclass + SmallChildList conversion + ArrayList fallback paths
		ParserRuleContext slowRuleFirst = new ParserRuleContext();
		slowRuleFirst.addAnyChild(new CustomChildCtx(slowRuleFirst, 1));
		CustomToken customTok = new CustomToken(5, "ct");
		slowRuleFirst.addRawTokenChild(customTok);
		assertEquals(LazyTerminalChildList.class, slowRuleFirst.children.getClass());
		assertSame(customTok, ((SmallChildList) slowRuleFirst.children).rawGet(1, 2));
		assertEquals(2, slowRuleFirst.getChildCount());
		assertEquals("ct", slowRuleFirst.getChild(1).getText());

		ParserRuleContext customListOwner = new ParserRuleContext();
		customListOwner.children = new ArrayList<ParseTree>();
		customListOwner.addRawTokenChild(t0);
		assertEquals(1, customListOwner.getChildCount());
		assertSame(t0, ((TerminalNode) customListOwner.getChild(0)).getSymbol());

		// Null token falls back eagerly without storing a raw null slot
		ParserRuleContext nullTokOwner = new ParserRuleContext();
		nullTokOwner.addRawTokenChild(null);
		assertEquals(1, nullTokOwner.getChildCount());
		assertTrue(nullTokOwner.getChild(0) instanceof TerminalNodeImpl);
		assertNull(((TerminalNode) nullTokOwner.getChild(0)).getSymbol());
	}

	@Test
	public void testParserConsumeUsesLazyLeavesAndRespectsCustomCreateTerminalNodeOverride() {
		final ATN atn = new ATN(ATNType.PARSER, 2);
		CommonToken t1 = new CommonToken(1, "x");
		CommonToken t2 = new CommonToken(2, "y");

		// Default Parser: consume() attaches lazy leaves without calling overridden factory
		Parser defaultParser = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(t1, t2)))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "X", "Y" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "LazyLeaf.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		ParserRuleContext ctx = new ParserRuleContext();
		defaultParser._ctx = ctx;
		defaultParser.consume();
		defaultParser.consume();
		assertEquals(2, ctx.getChildCount());
		assertEquals("x", ctx.getChild(0).getText());
		assertEquals("y", ctx.getChild(1).getText());
		assertSame(ctx, ctx.getChild(0).getParent());

		// Overriding createTerminalNode must disable lazy bypass and invoke the override
		final int[] factoryCalls = new int[1];
		Parser customParser = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(t1)))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "X", "Y" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "CustomLeaf.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public TerminalNode createTerminalNode(ParserRuleContext parent, Token t) {
				factoryCalls[0]++;
				return new TerminalNodeImpl(t, parent);
			}
		};
		ParserRuleContext customCtx = new ParserRuleContext();
		customParser._ctx = customCtx;
		customParser.consume();
		assertEquals(1, factoryCalls[0]);
		assertEquals(1, customCtx.getChildCount());
		assertSame(t1, ((TerminalNode) customCtx.getChild(0)).getSymbol());
	}

	@Test
	public void testRuleChildFollowedByTerminalConvertsToLazyWithoutEagerMaterialization() {
		// 1. expr '+' expr: rule child first locks SmallChildList, '+' converts to LazyTerminalChildList
		ParserRuleContext expr = new ParserRuleContext();
		CustomChildCtx lhs = new CustomChildCtx(expr, 1);
		CustomChildCtx rhs = new CustomChildCtx(expr, 2);
		CommonToken plus = new CommonToken(1, "+");

		expr.addAnyChild(lhs);
		assertEquals("Rule-only context must stay 24-byte SmallChildList", SmallChildList.class, expr.children.getClass());
		expr.addRawTokenChild(plus);
		assertEquals("First terminal after rule child must convert to LazyTerminalChildList",
			LazyTerminalChildList.class, expr.children.getClass());
		expr.addAnyChild(rhs);
		assertEquals(3, expr.getChildCount());

		// Slot 1 must still hold raw CommonToken without allocating TerminalNodeImpl
		assertSame(lhs, ((SmallChildList) expr.children).rawGet(0, 3));
		assertSame(plus, ((SmallChildList) expr.children).rawGet(1, 3));
		assertSame(rhs, ((SmallChildList) expr.children).rawGet(2, 3));
		assertSame(expr, lhs.getParent());
		assertSame(expr, rhs.getParent());

		// Rule-context queries must NOT materialize the raw terminal slot
		assertEquals(Arrays.<CustomChildCtx>asList(lhs, rhs), expr.getRuleContexts(CustomChildCtx.class));
		assertSame(plus, ((SmallChildList) expr.children).rawGet(1, 3));

		// Materialization must NOT bump modCount on an active iterator
		Iterator<ParseTree> it = expr.children.iterator();
		assertSame(lhs, it.next());
		ParseTree plusNode = expr.getChild(1);
		assertTrue(plusNode instanceof TerminalNodeImpl);
		assertSame(plus, ((TerminalNode) plusNode).getSymbol());
		assertSame(expr, plusNode.getParent());
		assertSame(plusNode, expr.children.get(1));
		assertSame(plusNode, it.next());
		assertSame(rhs, it.next());
		assertFalse(it.hasNext());

		// 2. Conversion across all prior SmallChildList sizes: s=0, s=2, s=3, and s=5 (tail growth)
		int[] priorSizes = new int[] { 0, 2, 3, 5 };
		for (int prior : priorSizes) {
			ParserRuleContext parent = new ParserRuleContext();
			if (prior == 0) {
				parent.addAnyChild(new CustomChildCtx(parent, 1));
				parent.removeLastChild();
				assertEquals(SmallChildList.class, parent.children.getClass());
			}
			List<CustomChildCtx> rules = new ArrayList<CustomChildCtx>(prior);
			for (int i = 0; i < prior; i++) {
				CustomChildCtx rc = new CustomChildCtx(parent, i);
				rules.add(rc);
				parent.addAnyChild(rc);
			}
			CommonToken tok = new CommonToken(7, "op" + prior);
			parent.addRawTokenChild(tok);
			assertEquals(LazyTerminalChildList.class, parent.children.getClass());
			assertEquals(prior + 1, parent.getChildCount());
			assertSame(tok, ((SmallChildList) parent.children).rawGet(prior, prior + 1));
			for (int i = 0; i < prior; i++) {
				assertSame(rules.get(i), parent.getChild(i));
			}
			ParseTree leaf = parent.getChild(prior);
			assertTrue(leaf instanceof TerminalNodeImpl);
			assertSame(tok, ((TerminalNode) leaf).getSymbol());
			assertSame(parent, leaf.getParent());
			assertSame(leaf, parent.children.get(prior));
		}

		// 3. Listeners, error recovery, and overridden createTerminalNode stay eager after a rule child
		final ATN atn = new ATN(ATNType.PARSER, 2);
		CommonToken tokPlus = new CommonToken(1, "+");
		final int[] listenerTerminals = new int[1];
		Parser listenerParser = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tokPlus)))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "PLUS" }; }
			@Override public String[] getRuleNames() { return new String[] { "expr" }; }
			@Override public String getGrammarFileName() { return "Eager.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		listenerParser.addParseListener(new org.antlr.v4.runtime.tree.ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { listenerTerminals[0]++; }
			@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		});
		ParserRuleContext listenCtx = new ParserRuleContext();
		listenCtx.addAnyChild(new CustomChildCtx(listenCtx, 0));
		listenerParser._ctx = listenCtx;
		listenerParser.consume();
		assertEquals(1, listenerTerminals[0]);
		assertEquals(SmallChildList.class, listenCtx.children.getClass());
		assertTrue(((SmallChildList) listenCtx.children).rawGet(1, 2) instanceof TerminalNodeImpl);

		Parser errParser = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tokPlus)))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "PLUS" }; }
			@Override public String[] getRuleNames() { return new String[] { "expr" }; }
			@Override public String getGrammarFileName() { return "EagerErr.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		ParserRuleContext errCtx = new ParserRuleContext();
		errCtx.addAnyChild(new CustomChildCtx(errCtx, 0));
		errParser._ctx = errCtx;
		errParser.errorRecoveryMode = true;
		errParser.consume();
		assertEquals(SmallChildList.class, errCtx.children.getClass());
		assertTrue(((SmallChildList) errCtx.children).rawGet(1, 2) instanceof ErrorNodeImpl);

		// 4. copyFrom on converted LazyTerminalChildList preserves raw token and reparents error nodes
		ParserRuleContext src = new ParserRuleContext();
		ErrorNodeImpl err0 = new ErrorNodeImpl(new CommonToken(2, "bad0"));
		err0.setParent(src);
		ErrorNodeImpl err2 = new ErrorNodeImpl(new CommonToken(3, "bad2"));
		err2.setParent(src);
		src.addAnyChild(err0);
		assertEquals(SmallChildList.class, src.children.getClass());
		src.addRawTokenChild(plus);
		assertEquals(LazyTerminalChildList.class, src.children.getClass());
		src.addAnyChild(err2);
		ParserRuleContext dst = new ParserRuleContext();
		dst.copyFrom(src);
		assertEquals(LazyTerminalChildList.class, dst.children.getClass());
		assertSame(plus, ((SmallChildList) dst.children).rawGet(1, 3));
		assertSame(dst, dst.getChild(1).getParent());
		assertSame(dst, err0.getParent());
		assertSame(dst, err2.getParent());
	}
}
