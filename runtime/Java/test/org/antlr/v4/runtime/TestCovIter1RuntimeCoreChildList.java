/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link SmallChildList}, {@link SmallChildListOps},
 * {@link SmallChildListWalker}, and {@link ParserRuleContext}.
 */
public class TestCovIter1RuntimeCoreChildList {

	private static CommonToken tok(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static TerminalNodeImpl tn(String text) {
		return new TerminalNodeImpl(new CommonToken(1, text));
	}

	@Test
	public void testSmallChildListMaterializeCopyBoundsEqualsAndOpsGrowth() {
		// 1. materializeAllSlots when first is NOT raw token and third (s == 3) is NOT raw token (L208, L223)
		ParserRuleContext owner = new ParserRuleContext();
		owner.addChild(tn("first-mat"));
		owner.addRawTokenChild(tok(1, "second-raw", 1));
		owner.addChild(tn("third-mat"));
		SmallChildList scl = (SmallChildList) owner.children;
		scl.materializeAllSlots();
		assertEquals("first-mat", scl.get(0).getText());
		assertEquals("second-raw", scl.get(1).getText());
		assertEquals("third-mat", scl.get(2).getText());

		// copyInto with owner == null and s == 3 (L645 true) and s == 2 (L645 false)
		Object[] arr3 = scl.toArray();
		assertEquals(3, arr3.length);
		assertEquals("third-mat", ((ParseTree) arr3[2]).getText());

		// lastIndexOf found & not-found (L615)
		assertEquals(0, scl.lastIndexOf(scl.get(0)));
		assertEquals(-1, scl.lastIndexOf(tn("absent")));

		// Bounds checks: add(idx, e) L514, remove(idx) L525, addAll(idx, c) L668, listIterator(idx) L702
		try { scl.add(-1, tn("x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.add(4, tn("x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.remove(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.remove(3); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.addAll(-1, Collections.<ParseTree>emptyList()); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.addAll(4, Collections.<ParseTree>emptyList()); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.listIterator(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { scl.listIterator(4); fail(); } catch (IndexOutOfBoundsException expected) {}

		// ListIterator.hasPrevious() both false (cursor == 0) and true (cursor > 0) (L775)
		ListIterator<ParseTree> it = scl.listIterator(0);
		assertFalse(it.hasPrevious());
		it.next();
		assertTrue(it.hasPrevious());

		// copyForCopyFrom when src.size() > SIZE_MASK (L252-253)
		List<ParseTree> hugeFakeList = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int index) { return null; }
			@Override public int size() { return SmallChildList.SIZE_MASK + 1; }
		};
		try {
			SmallChildList.copyForCopyFrom(hugeFakeList, owner);
			fail("expected OutOfMemoryError for oversized source list");
		}
		catch (OutOfMemoryError expected) {
		}

		// equals against non-RandomAccess List whose iterator stops early (L730 !it.hasNext())
		// or has extra elements past reported size (L732 !it.hasNext() false)
		final List<ParseTree> elems = Arrays.<ParseTree>asList(scl.get(0), scl.get(1), scl.get(2));
		List<ParseTree> shortIterList = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int index) { return elems.get(index); }
			@Override public int size() { return 3; }
			@Override public Iterator<ParseTree> iterator() { return elems.subList(0, 2).iterator(); }
		};
		assertFalse(scl.equals(shortIterList));

		final List<ParseTree> fourElems = Arrays.<ParseTree>asList(scl.get(0), scl.get(1), scl.get(2), tn("extra"));
		List<ParseTree> longIterList = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int index) { return fourElems.get(index); }
			@Override public int size() { return 3; }
			@Override public Iterator<ParseTree> iterator() { return fourElems.iterator(); }
		};
		assertFalse(scl.equals(longIterList));
		assertNotEquals(scl, shortIterList);

		// SmallChildListOps L123: mid-list insert triggering growth at both oldCap < 16 (4->8) and oldCap >= 16 (16->24)
		SmallChildList med = new SmallChildList();
		for (int i = 0; i < 6; i++) {
			med.add(tn("m" + i));
		}
		med.add(0, tn("front-small")); // oldCap == 4 < 16 -> oldCap << 1 = 8
		assertEquals(7, med.size());

		SmallChildList big = new SmallChildList();
		// Fill 18 elements: 2 inline + 16 in thirdOrTail (oldCap == 16, full!)
		for (int i = 0; i < 18; i++) {
			big.add(tn("e" + i));
		}
		// Mid-list insert at index 0 with oldCap == 16 -> grows via oldCap + (oldCap >> 1) = 24 (L123)!
		big.add(0, tn("front"));
		assertEquals(19, big.size());
		assertEquals("front", big.get(0).getText());

		// SmallChildListOps L52-53 & L83-84: direct s >= SIZE_MASK OOM guards (append and insert)
		SmallChildList capList = new SmallChildList();
		capList.thirdOrTail = new Object[0];
		try {
			SmallChildListOps.addTailOrInsert(capList, tn("x"), SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK);
			fail();
		}
		catch (OutOfMemoryError expected) {
		}
		try {
			SmallChildListOps.addTailOrInsert(capList, tn("x"), SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK, 0);
			fail();
		}
		catch (OutOfMemoryError expected) {
		}
	}

	// Distinct standard ParserRuleContext subclasses to guarantee a direct-mapped cache slot collision in SmallChildListWalker (CACHE_SIZE=64)
	private static class StdC01 extends ParserRuleContext {}
	private static class StdC02 extends ParserRuleContext {}
	private static class StdC03 extends ParserRuleContext {}
	private static class StdC04 extends ParserRuleContext {}
	private static class StdC05 extends ParserRuleContext {}
	private static class StdC06 extends ParserRuleContext {}
	private static class StdC07 extends ParserRuleContext {}
	private static class StdC08 extends ParserRuleContext {}
	private static class StdC09 extends ParserRuleContext {}
	private static class StdC10 extends ParserRuleContext {}
	private static class StdC11 extends ParserRuleContext {}
	private static class StdC12 extends ParserRuleContext {}
	private static class StdC13 extends ParserRuleContext {}
	private static class StdC14 extends ParserRuleContext {}
	private static class StdC15 extends ParserRuleContext {}
	private static class StdC16 extends ParserRuleContext {}
	private static class StdC17 extends ParserRuleContext {}
	private static class StdC18 extends ParserRuleContext {}
	private static class StdC19 extends ParserRuleContext {}
	private static class StdC20 extends ParserRuleContext {}
	private static class StdC21 extends ParserRuleContext {}
	private static class StdC22 extends ParserRuleContext {}
	private static class StdC23 extends ParserRuleContext {}
	private static class StdC24 extends ParserRuleContext {}
	private static class StdC25 extends ParserRuleContext {}
	private static class StdC26 extends ParserRuleContext {}
	private static class StdC27 extends ParserRuleContext {}
	private static class StdC28 extends ParserRuleContext {}
	private static class StdC29 extends ParserRuleContext {}
	private static class StdC30 extends ParserRuleContext {}
	private static class StdC31 extends ParserRuleContext {}
	private static class StdC32 extends ParserRuleContext {}
	private static class StdC33 extends ParserRuleContext {}
	private static class StdC34 extends ParserRuleContext {}

	private static final class CustomChildCountCtx extends ParserRuleContext {
		@Override public int getChildCount() { return super.getChildCount(); }
	}

	private static final class CustomRuleCtxOverride extends ParserRuleContext {
		@Override public RuleContext getRuleContext() { return this; }
	}

	private static final class SubCommonToken extends CommonToken {
		SubCommonToken(int type, String text) { super(type, text); }
	}

	@Test
	public void testSmallChildListWalkerStandardChecksMutationsAndParserRuleContextEdges() {
		IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();
		final int[] visits = new int[2];
		ParseTreeListener noop = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { visits[0]++; }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { visits[1]++; }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};

		// 1. Custom non-standard contexts (L90 getChildCount override, L91 getRuleContext override, L139 dirty==0, L186 curScl==null)
		CustomChildCountCtx customCountRoot = new CustomChildCountCtx();
		customCountRoot.addChild(new CustomRuleCtxOverride());
		iterWalker.walk(noop, customCountRoot);
		assertEquals(2, visits[1]);

		// 2. Cache collision in verifyStandardSlow (L159, L160 cache[idx] != null) with 34 distinct standard subclasses
		ParserRuleContext collRoot = new ParserRuleContext();
		ParserRuleContext[] stds = new ParserRuleContext[]{
			new StdC01(), new StdC02(), new StdC03(), new StdC04(), new StdC05(), new StdC06(),
			new StdC07(), new StdC08(), new StdC09(), new StdC10(), new StdC11(), new StdC12(),
			new StdC13(), new StdC14(), new StdC15(), new StdC16(), new StdC17(), new StdC18(),
			new StdC19(), new StdC20(), new StdC21(), new StdC22(), new StdC23(), new StdC24(),
			new StdC25(), new StdC26(), new StdC27(), new StdC28(), new StdC29(), new StdC30(),
			new StdC31(), new StdC32(), new StdC33(), new StdC34()
		};
		for (ParserRuleContext c : stds) {
			collRoot.addChild(c);
		}
		// Add a raw SubCommonToken (non-CommonToken.class Token) to hit visitIterativeLeaf L300 false1 -> L306!
		collRoot.addRawTokenChild(new SubCommonToken(1, "subtok"));
		iterWalker.walk(noop, collRoot);
		assertEquals(1, visits[0]);

		// 3. Listener mutates prc.children during walk (L194 prc.children != curScl & L207 nextChild >= getChildCount)
		final ParserRuleContext mutRoot = new ParserRuleContext();
		mutRoot.addChild(tn("t0"));
		mutRoot.addChild(tn("t1"));
		ParseTreeListener mutatingListener = new ParseTreeListener() {
			@Override
			public void visitTerminal(TerminalNode node) {
				// Replace SmallChildList with an empty ArrayList after visiting child 0 -> nextChild=1 >= 0 (L194 false1, L207 false!)
				mutRoot.children = new ArrayList<ParseTree>();
			}
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		iterWalker.walk(mutatingListener, mutRoot);
		assertTrue(mutRoot.children.isEmpty());

		// Also mutate sizeAndMod without replacing list -> L194 false2 (prc.children == curScl && curScl.sizeAndMod != curSm)
		final ParserRuleContext mutRoot2 = new ParserRuleContext();
		mutRoot2.addChild(tn("a"));
		mutRoot2.addChild(tn("b"));
		ParseTreeListener mutatingListener2 = new ParseTreeListener() {
			@Override
			public void visitTerminal(TerminalNode node) {
				if ("a".equals(node.getText())) {
					mutRoot2.children.add(tn("c"));
				}
			}
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		iterWalker.walk(mutatingListener2, mutRoot2);
		assertEquals(3, mutRoot2.getChildCount());

		// 4. ParserRuleContext edges:
		//    a) addErrorNode with custom ErrorNode NOT extending TerminalNodeImpl (L245 false)
		ParserRuleContext prc = new ParserRuleContext();
		ErrorNode customErr = new ErrorNode() {
			@Override public Token getSymbol() { return tok(Token.INVALID_TYPE, "err", 0); }
			@Override public RuleNode getParent() { return null; }
			@Override public void setParent(RuleContext parent) { }
			@Override public Object getPayload() { return getSymbol(); }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public String toStringTree() { return "err"; }
			@Override public String toStringTree(Parser parser) { return "err"; }
			@Override public String getText() { return "err"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitErrorNode(this); }
		};
		assertSame(customErr, prc.addErrorNode(customErr));

		//    b) materializeAll() traversing a custom non-ParserRuleContext RuleNode containing both a TerminalNode and a RuleNode (L515)
		final ParserRuleContext innerPrc = new ParserRuleContext();
		innerPrc.addRawTokenChild(tok(1, "inner", 0));
		final List<ParseTree> customKids = Arrays.<ParseTree>asList(tn("leaf"), innerPrc);
		RuleNode customRuleNode = new RuleNode() {
			@Override public RuleContext getRuleContext() { return new RuleContext(); }
			@Override public RuleNode getParent() { return prc; }
			@Override public void setParent(RuleContext parent) { }
			@Override public Object getPayload() { return this; }
			@Override public ParseTree getChild(int i) { return customKids.get(i); }
			@Override public int getChildCount() { return customKids.size(); }
			@Override public String toStringTree() { return "rn"; }
			@Override public String toStringTree(Parser parser) { return "rn"; }
			@Override public String getText() { return "rn"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitChildren(this); }
		};
		prc.addAnyChild(customRuleNode);
		prc.materializeAll();
		assertEquals("inner", innerPrc.getChild(0).getText());

		//    c) getSourceInterval when stop != null && stop.tokenIndex < start.tokenIndex (L537)
		prc.start = tok(1, "s", 5);
		prc.stop = tok(1, "e", 3);
		assertEquals(Interval.of(5, 4), prc.getSourceInterval());
	}
}
