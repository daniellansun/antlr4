/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;

import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.ParserTestSupport.HybridTokenParseTree;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated unit tests for {@link SmallChildList},
 * {@link SmallChildListOps}, lazy terminal leaf deforestation,
 * {@link ParserRuleContext#copyFrom}, and {@link ParserRuleContext#materializeAll}.
 */
public class TestSmallChildListAndLazyLeaves {

	private static final class CustomChildCtx extends ParserRuleContext {
		CustomChildCtx(ParserRuleContext parent, int state) {
			super(parent, state);
		}
	}

	private static final class CustomSubToken extends CommonToken {
		private static final long serialVersionUID = 1L;

		CustomSubToken(int type, String text) {
			super(type, text);
		}
	}

	private static final class HybridTreeToken extends CommonToken implements TerminalNode {
		private static final long serialVersionUID = 1L;

		HybridTreeToken(CommonToken backing) {
			super(backing);
		}

		@Override public Token getSymbol() { return this; }
		@Override public RuleNode getParent() { return null; }
		@Override public void setParent(RuleContext parent) { }
		@Override public Object getPayload() { return this; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitTerminal(this); }
		@Override public String getText() { return "hyb"; }
		@Override public String toStringTree(Parser parser) { return "hyb"; }
		@Override public String toStringTree() { return "hyb"; }
	}

	private static TerminalNodeImpl leaf(int type, String text) {
		return new TerminalNodeImpl(new CommonToken(type, text));
	}

	@Test
	public void testSmallChildListInlineStorageGrowthOpsAndFullListContract() {
		TerminalNodeImpl t0 = leaf(1, "a");
		TerminalNodeImpl t1 = leaf(2, "b");
		TerminalNodeImpl t2 = leaf(3, "c");
		TerminalNodeImpl t3 = leaf(4, "d");
		TerminalNodeImpl t4 = leaf(5, "e");
		TerminalNodeImpl t5 = leaf(6, "f");

		// 1. 0 -> 1 -> 2 -> 3 inline (zero tail array), 4 allocates INITIAL_TAIL_CAPACITY
		ParserRuleContext ctx = new ParserRuleContext();
		for (int i = 0; i < 4; i++) {
			TerminalNodeImpl lf = leaf(1, "c" + i);
			lf.setParent(ctx);
			ctx.addChild(lf);
			assertEquals(i + 1, ctx.getChildCount());
			assertSame(lf, ctx.getChild(i));
			int expectedCap = i < 3 ? 0 : SmallChildList.INITIAL_TAIL_CAPACITY;
			assertEquals(expectedCap, ((SmallChildList) ctx.children).tailArrayCapacity());
		}
		// Grow past initial capacity & TrimToSizeListener
		for (int i = 4; i < 12; i++) {
			TerminalNodeImpl lf = leaf(1, "c" + i);
			lf.setParent(ctx);
			ctx.addChild(lf);
		}
		Parser.TrimToSizeListener.INSTANCE.exitEveryRule(ctx);
		assertEquals(10, ((SmallChildList) ctx.children).tailArrayCapacity());
		List<ParseTree> copy = new ArrayList<ParseTree>(ctx.children);
		assertEquals(copy, ctx.children);
		assertEquals(copy.hashCode(), ctx.children.hashCode());

		// 2. Full state transitions on standalone SmallChildList
		SmallChildList list = new SmallChildList();
		assertTrue(list.isEmpty());
		assertEquals("[]", list.toString());
		assertNull(list.getOrNull(-1));
		assertNull(list.getOrNull(0));
		assertEquals(-1, list.indexOf(t0));
		assertEquals(-1, list.lastIndexOf(t0));
		assertFalse(list.contains(t0));
		assertFalse(list.remove(t0));
		assertArrayEquals(new Object[0], list.toArray());
		ParseTree[] oversz = new ParseTree[] { t0, t1 };
		assertSame(oversz, list.toArray(oversz));
		assertNull(oversz[0]);

		list.replaceLast(t0);
		assertSame(t0, list.get(0));
		assertSame(t0, list.getOrNull(0));
		assertNull(list.getOrNull(1));
		list.replaceLast(t1);
		assertSame(t1, list.get(0));
		assertArrayEquals(new Object[] { t1 }, list.toArray());

		list.add(t2);
		list.replaceLast(t3);
		assertSame(t3, list.set(1, t2));
		assertSame(t1, list.set(0, t0));
		assertArrayEquals(new Object[] { t0, t2 }, list.toArray());
		assertEquals(2, list.toArray(new ParseTree[0]).length);
		assertSame(t0, list.remove(0));
		list.add(0, t0);
		list.add(0, t1);
		assertEquals(Arrays.asList(t1, t0, t2), list);
		assertEquals(0, list.tailArrayCapacity());
		assertEquals(3, list.toArray().length);
		assertSame(t0, list.remove(1));
		list.add(1, t0);
		assertSame(t1, list.remove(0));
		list.add(t3);
		list.add(t4);
		list.add(t5);
		list.add(t1);
		assertEquals(6, list.size());
		assertSame(t1, list.getOrNull(5));
		list.replaceLast(t5);
		assertSame(t5, list.set(5, t1));
		list.add(t0);
		list.removeLast();
		list.trimToSize();
		assertEquals(list.size() - 2, list.tailArrayCapacity());
		list.trimToSize();
		list.add(0, t4);
		list.add(3, t3);
		assertSame(t4, list.remove(0));
		assertSame(t3, list.remove(2));
		assertTrue(list.remove(t5));
		while (!list.isEmpty()) {
			list.removeLast();
		}
		assertThrows(IndexOutOfBoundsException.class, () -> list.removeLast());

		// 3. Size 3 insert at 0/1/2 & size 4 remove at 0/1/2 (tail array demotion)
		for (int idx = 0; idx < 3; idx++) {
			SmallChildList s3 = new SmallChildList();
			s3.add(t0);
			s3.add(t1);
			s3.add(t2);
			s3.add(idx, t3);
			assertEquals(4, s3.size());
			assertEquals(SmallChildList.INITIAL_TAIL_CAPACITY, s3.tailArrayCapacity());
			assertSame(t3, s3.get(idx));

			SmallChildList s4 = new SmallChildList();
			s4.add(t0);
			s4.add(t1);
			s4.add(t2);
			s4.add(t3);
			ParseTree[] all = { t0, t1, t2, t3 };
			assertSame(all[idx], s4.remove(idx));
			assertEquals(3, s4.size());
			assertEquals(0, s4.tailArrayCapacity());
		}

		// 4. Growth past tail capacity 16 for both append (nextTailCapacity) and mid-insert (SmallChildListOps)
		SmallChildList growSmall = new SmallChildList();
		for (int i = 0; i < 8; i++) {
			growSmall.add(leaf(1, "s" + i));
		}
		growSmall.add(0, leaf(1, "ins-small")); // oldCap == 6 < 16
		assertEquals(9, growSmall.size());
		assertEquals("ins-small", growSmall.get(0).getText());

		SmallChildList growLarge = new SmallChildList();
		for (int i = 0; i < 26; i++) {
			growLarge.add(leaf(1, "l" + i));
		}
		growLarge.add(0, leaf(1, "ins-large")); // oldCap == 24 >= 16
		assertEquals(27, growLarge.size());
		assertEquals("ins-large", growLarge.get(0).getText());

		SmallChildList capList = new SmallChildList();
		capList.thirdOrTail = new Object[0];
		assertThrows(OutOfMemoryError.class,
			() -> SmallChildListOps.addTailOrInsert(capList, t0, SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK));
		assertThrows(OutOfMemoryError.class, () -> SmallChildListOps.addTailOrInsert(capList, t0, SmallChildList.SIZE_MASK, SmallChildList.SIZE_MASK, 0));

		// 5. addFast across sizes 0..5 + discardLast across 4->3->2->1->0
		SmallChildList plain = new SmallChildList();
		assertThrows(IndexOutOfBoundsException.class, () -> plain.get(0));
		ParserRuleContext[] rules = new ParserRuleContext[6];
		for (int i = 0; i < rules.length; i++) {
			rules[i] = new ParserRuleContext(null, i);
			plain.addFast(rules[i]);
			for (int k = 0; k <= i; k++) {
				assertSame(rules[k], plain.getOrNull(k));
				assertSame(rules[k], plain.get(k));
			}
			assertNull(plain.getOrNull(i + 1));
		}
		ParserRuleContext discCtx = new ParserRuleContext();
		discCtx.addChild(t0);
		discCtx.addChild(t1);
		discCtx.addChild(t2);
		discCtx.addChild(t3);
		assertEquals(4, discCtx.children.toArray().length);
		for (int rem = 3; rem >= 0; rem--) {
			discCtx.removeLastChild();
			assertEquals(rem, discCtx.getChildCount());
		}
		assertThrows(IndexOutOfBoundsException.class, () -> discCtx.removeLastChild());

		// Shrink-then-regrow on tail array
		ParserRuleContext shrunk = new ParserRuleContext();
		for (int i = 0; i < 6; i++) {
			shrunk.addChild(leaf(1, "s" + i));
		}
		shrunk.removeLastChild();
		shrunk.addChild(leaf(1, "s5b"));
		assertEquals(6, shrunk.getChildCount());
	}

	@Test
	public void testSmallChildListBulkOpsIteratorsSubListEqualsAndCopyForCopyFrom() {
		TerminalNodeImpl t0 = leaf(1, "a");
		TerminalNodeImpl t1 = leaf(2, "b");
		TerminalNodeImpl t2 = leaf(3, "c");
		TerminalNodeImpl t3 = leaf(4, "d");

		SmallChildList list = new SmallChildList(t0);
		assertFalse(list.addAll(Collections.<ParseTree>emptyList()));
		assertTrue(list.addAll(Arrays.<ParseTree>asList(t1, t2, t1)));
		assertTrue(list.addAll(1, Collections.<ParseTree>singletonList(t3)));
		assertEquals(Arrays.asList(t0, t3, t1, t2, t1), list);
		assertEquals(2, list.indexOf(t1));
		assertEquals(4, list.lastIndexOf(t1));
		assertEquals(-1, list.lastIndexOf(leaf(9, "absent")));
		assertTrue(list.containsAll(Arrays.asList(t0, t2)));
		assertFalse(list.containsAll(Arrays.asList(t0, leaf(9, "z"))));

		// equals/hashCode/toString vs RandomAccess, LinkedList, short/long custom iterators, and nulls
		List<ParseTree> arrList = new ArrayList<ParseTree>(list);
		List<ParseTree> linkedList = new LinkedList<ParseTree>(list);
		assertTrue(list.equals(list));
		assertFalse(list.equals("not-a-list"));
		assertFalse(list.equals(Collections.singletonList(t0)));
		assertTrue(list.equals(arrList));
		assertTrue(list.equals(linkedList));
		assertEquals(arrList.hashCode(), list.hashCode());
		assertEquals(arrList.toString(), list.toString());
		arrList.set(2, t0);
		linkedList.set(2, t0);
		assertFalse(list.equals(arrList));
		assertFalse(list.equals(linkedList));

		final List<ParseTree> five = Arrays.<ParseTree>asList(t0, t3, t1, t2, t1);
		List<ParseTree> shortIter = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int i) { return five.get(i); }
			@Override public int size() { return 5; }
			@Override public Iterator<ParseTree> iterator() { return five.subList(0, 3).iterator(); }
		};
		final List<ParseTree> six = Arrays.<ParseTree>asList(t0, t3, t1, t2, t1, t0);
		List<ParseTree> longIter = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int i) { return six.get(i); }
			@Override public int size() { return 5; }
			@Override public Iterator<ParseTree> iterator() { return six.iterator(); }
		};
		assertNotEquals(list, shortIter);
		assertFalse(list.equals(longIter));

		SmallChildList withNull = new SmallChildList();
		withNull.add(null);
		withNull.add(t0);
		assertEquals(Arrays.asList(null, t0).hashCode(), withNull.hashCode());
		assertEquals("[null, a]", withNull.toString());

		// retainAll / removeAll
		assertTrue(list.retainAll(Arrays.asList(t0, t1, t2)));
		assertFalse(list.retainAll(Arrays.asList(t0, t1, t2)));
		assertTrue(list.removeAll(Collections.singletonList(t1)));
		assertFalse(list.removeAll(Collections.singletonList(t3)));
		assertEquals(Arrays.asList(t0, t2), list);

		// Iterator & ListIterator + bounds + CME
		Iterator<ParseTree> it = list.iterator();
		assertThrows(IllegalStateException.class, () -> it.remove());
		assertSame(t0, it.next());
		it.remove();
		assertSame(t2, it.next());
		assertFalse(it.hasNext());
		assertThrows(NoSuchElementException.class, () -> it.next());

		Iterator<ParseTree> cmeIt = list.iterator();
		list.add(t1);
		assertThrows(ConcurrentModificationException.class, () -> cmeIt.next());
		list.removeLast();

		ListIterator<ParseTree> lit = list.listIterator();
		assertFalse(lit.hasPrevious());
		assertEquals(0, lit.nextIndex());
		assertEquals(-1, lit.previousIndex());
		assertThrows(NoSuchElementException.class, () -> lit.previous());
		assertThrows(IllegalStateException.class, () -> lit.set(t0));
		lit.add(t0);
		assertTrue(lit.hasPrevious());
		assertSame(t2, lit.next());
		lit.set(t3);
		assertSame(t3, lit.previous());
		lit.remove();
		assertEquals(Collections.singletonList(t0), list);

		// ListIterator at end & OOB message check
		list.add(t1);
		try {
			list.listIterator(3);
			fail();
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Index: 3, Size: 2", expected.getMessage());
		}
		ListIterator<ParseTree> endIt = list.listIterator(2);
		assertFalse(endIt.hasNext());
		assertEquals("b", endIt.previous().getText());

		// SubList + CME + all bounds checks
		list.addAll(Arrays.<ParseTree>asList(t2, t3));
		List<ParseTree> sub = list.subList(1, 3);
		assertEquals(2, sub.size());
		assertSame(t1, sub.get(0));
		assertSame(t2, sub.set(1, t0));
		Iterator<ParseTree> subIt = sub.iterator();
		sub.add(1, t3);
		assertThrows(ConcurrentModificationException.class, () -> subIt.next());
		assertSame(t3, sub.remove(1));
		assertThrows(IndexOutOfBoundsException.class, () -> sub.get(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> sub.get(2));
		list.add(t3);
		assertThrows(ConcurrentModificationException.class, () -> sub.get(0));
		list.removeLast();
		assertThrows(IndexOutOfBoundsException.class, () -> list.subList(-1, 1));
		assertThrows(IndexOutOfBoundsException.class, () -> list.subList(0, 99));
		assertThrows(IllegalArgumentException.class, () -> list.subList(2, 1));
		assertThrows(IndexOutOfBoundsException.class, () -> list.get(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> list.set(-1, t0));
		assertThrows(IndexOutOfBoundsException.class, () -> list.set(99, t0));
		assertThrows(IndexOutOfBoundsException.class, () -> list.add(-1, t0));
		assertThrows(IndexOutOfBoundsException.class, () -> list.add(99, t0));
		assertThrows(IndexOutOfBoundsException.class, () -> list.remove(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> list.remove(99));
		assertThrows(IndexOutOfBoundsException.class, () -> list.addAll(-1, Collections.<ParseTree>emptyList()));
		assertThrows(IndexOutOfBoundsException.class, () -> list.addAll(99, Collections.<ParseTree>emptyList()));
		assertThrows(IndexOutOfBoundsException.class, () -> list.listIterator(-1));

		// copyForCopyFrom sizes 0/1/2/4 & SIZE_MASK+1 OOM
		ParserRuleContext dst = new ParserRuleContext();
		assertEquals(0, SmallChildList.copyForCopyFrom(Collections.<ParseTree>emptyList(), dst).size());
		ErrorNodeImpl err0 = new ErrorNodeImpl(new CommonToken(1, "e0"));
		assertEquals(1, SmallChildList.copyForCopyFrom(Collections.<ParseTree>singletonList(err0), dst).size());
		assertSame(dst, err0.getParent());
		ErrorNodeImpl err1 = new ErrorNodeImpl(new CommonToken(2, "e1"));
		assertEquals(2, SmallChildList.copyForCopyFrom(Arrays.<ParseTree>asList(t0, err1), dst).size());
		assertSame(dst, err1.getParent());
		SmallChildList c4 = SmallChildList.copyForCopyFrom(Arrays.<ParseTree>asList(t0, t1, err1, t3), dst);
		assertEquals(4, c4.size());
		assertSame(t3, c4.get(3));

		List<ParseTree> hugeFake = new AbstractList<ParseTree>() {
			@Override public ParseTree get(int i) { return null; }
			@Override public int size() { return SmallChildList.SIZE_MASK + 1; }
		};
		assertThrows(OutOfMemoryError.class, () -> SmallChildList.copyForCopyFrom(hugeFake, dst));
		list.clear();
		assertTrue(list.isEmpty());
	}

	@Test
	public void testLazyTerminalChildListMaterializationAccessorsAndMutators() {
		CommonToken t0 = new CommonToken(1, "a");
		CommonToken t1 = new CommonToken(2, "b");
		CommonToken t2 = new CommonToken(1, "c");
		CommonToken t3 = new CommonToken(4, "d");

		// 1. Typed accessors, identity, parent linking, and non-materializing rule queries
		ParserRuleContext root = new ParserRuleContext();
		CustomChildCtx sub1 = new CustomChildCtx(root, 10);
		CustomChildCtx sub2 = new CustomChildCtx(root, 20);
		root.addRawTokenChild(t0);
		root.addAnyChild(sub1);
		root.addRawTokenChild(t1);
		root.addAnyChild(sub2);
		root.addRawTokenChild(t2);
		assertEquals(5, root.getChildCount());
		assertSame(sub1, root.getRuleContext(CustomChildCtx.class, 0));
		assertSame(sub2, root.getRuleContext(CustomChildCtx.class, 1));
		assertNull(root.getRuleContext(CustomChildCtx.class, 2));
		assertEquals(Arrays.asList(sub1, sub2), root.getRuleContexts(CustomChildCtx.class));
		// Rule-context query must leave raw token slots unmaterialized
		assertSame(t0, ((SmallChildList) root.children).rawGet(0, 5));

		TerminalNode tok1Second = root.getToken(1, 1);
		assertSame(t2, tok1Second.getSymbol());
		assertSame(root, tok1Second.getParent());
		assertSame(tok1Second, root.getChild(4));
		assertSame(tok1Second, root.children.get(4));
		List<? extends TerminalNode> type1 = root.getTokens(1);
		assertEquals(2, type1.size());
		assertSame(t0, type1.get(0).getSymbol());
		assertSame(tok1Second, type1.get(1));
		TerminalNode secondTerm = root.getChild(TerminalNode.class, 1);
		assertSame(t1, secondTerm.getSymbol());
		assertSame(secondTerm, root.getChild(2));
		assertNull(root.getChild(-1));
		assertNull(root.getChild(99));
		assertNull(root.getChild(TerminalNode.class, -1));
		assertNull(root.getChild(TerminalNode.class, 99));
		assertNull(root.getToken(1, -1));
		assertNull(root.getToken(99, 0));
		assertTrue(root.getTokens(99).isEmpty());

		// Fresh two-raw getTokens + materialized multiple matches
		ParserRuleContext mixed = new ParserRuleContext();
		mixed.addRawTokenChild(new CommonToken(5, "r0"));
		mixed.addRawTokenChild(new CommonToken(5, "r1"));
		TerminalNodeImpl m0 = new TerminalNodeImpl(new CommonToken(6, "m0"), mixed);
		TerminalNodeImpl m1 = new TerminalNodeImpl(new CommonToken(6, "m1"), mixed);
		mixed.addAnyChild(m0);
		mixed.addAnyChild(m1);
		assertEquals(2, mixed.getTokens(5).size());
		assertSame(m1, mixed.getToken(6, 1));
		assertEquals(2, mixed.getTokens(6).size());

		// 2. set(), remove(mid), remove(last), toArray(), subList(), fail-fast iterator
		ParserRuleContext owner = new ParserRuleContext();
		owner.addRawTokenChild(t0);
		owner.addRawTokenChild(t1);
		owner.addRawTokenChild(t2);
		owner.addRawTokenChild(t3);
		TerminalNodeImpl rep = new TerminalNodeImpl(new CommonToken(9, "rep"), owner);
		ParseTree old1 = owner.children.set(1, rep);
		assertSame(t1, ((TerminalNode) old1).getSymbol());
		assertNull(old1.getParent());
		assertSame(rep, owner.children.get(1));
		Object[] objArr = owner.children.toArray();
		ParseTree[] typedArr = owner.children.toArray(new ParseTree[0]);
		assertEquals(4, typedArr.length);
		assertSame(objArr[0], typedArr[0]);

		ParserRuleContext owner2 = new ParserRuleContext();
		owner2.addRawTokenChild(t0);
		owner2.addRawTokenChild(t1);
		owner2.addRawTokenChild(t2);
		ParseTree remMid = owner2.children.remove(1);
		assertSame(t1, ((TerminalNode) remMid).getSymbol());
		assertNull(remMid.getParent());
		ParseTree remLast = owner2.children.remove(1);
		assertSame(t2, ((TerminalNode) remLast).getSymbol());
		assertNull(remLast.getParent());
		owner2.addRawTokenChild(t1);
		owner2.addRawTokenChild(t3);
		assertEquals(3, owner2.getChildCount());
		owner2.removeLastChild();
		owner2.removeLastChild();
		owner2.removeLastChild();
		assertEquals(0, owner2.getChildCount());

		owner2.addRawTokenChild(t0);
		owner2.addRawTokenChild(t1);
		owner2.addRawTokenChild(t2);
		assertSame(t0, ((TerminalNode) owner2.children.subList(0, 2).get(0)).getSymbol());
		Iterator<ParseTree> it = owner2.children.iterator();
		owner2.addRawTokenChild(t3);
		assertThrows(ConcurrentModificationException.class, () -> it.next());

		// 3. Rule-first conversion across prior sizes 0/2/3/5 + active iterator safety during materialization
		for (int prior : new int[] { 0, 2, 3, 5 }) {
			ParserRuleContext parent = new ParserRuleContext();
			if (prior == 0) {
				parent.addAnyChild(new CustomChildCtx(parent, 1));
				parent.removeLastChild();
			}
			for (int i = 0; i < prior; i++) {
				parent.addAnyChild(new CustomChildCtx(parent, i));
			}
			assertNull(((SmallChildList) parent.children).owner);
			CommonToken op = new CommonToken(7, "op" + prior);
			parent.addRawTokenChild(op);
			assertSame(parent, ((SmallChildList) parent.children).owner);
			assertSame(op, ((SmallChildList) parent.children).rawGet(prior, prior + 1));
			Iterator<ParseTree> pit = parent.children.iterator();
			for (int i = 0; i < prior; i++) {
				assertSame(parent.getChild(i), pit.next());
			}
			ParseTree leaf = parent.getChild(prior);
			assertSame(op, ((TerminalNode) leaf).getSymbol());
			assertSame(parent, leaf.getParent());
			assertSame(leaf, pit.next());
		}

		// 4. Null, custom non-CommonToken, Token-implementing-ParseTree, HybridTreeToken (BLOCKER #6), ArrayList children
		ParserRuleContext edge = new ParserRuleContext();
		edge.addRawTokenChild(t0);
		edge.addRawTokenChild(null);
		HybridTokenParseTree hybPt = new HybridTokenParseTree(2, "hyb");
		edge.addRawTokenChild(hybPt);
		CustomSubToken subTok = new CustomSubToken(3, "sub");
		edge.addRawTokenChild(subTok);
		NonWritableToken ncTok = new NonWritableToken(4, Token.DEFAULT_CHANNEL, "nc", 0);
		edge.addRawTokenChild(ncTok);
		assertEquals(5, edge.getChildCount());
		assertNull(((TerminalNode) edge.getChild(1)).getSymbol());
		assertSame(hybPt, ((TerminalNode) edge.getChild(2)).getSymbol());
		assertSame(subTok, ((TerminalNode) edge.getChild(3)).getSymbol());
		assertSame(ncTok, ((TerminalNode) edge.getChild(4)).getSymbol());

		HybridTreeToken hybrid = new HybridTreeToken(new CommonToken(7, "hyb"));
		ParserRuleContext customListCtx = new ParserRuleContext();
		customListCtx.children = new ArrayList<ParseTree>(Collections.<ParseTree>singletonList(hybrid));
		assertSame(hybrid, customListCtx.getChild(HybridTreeToken.class, 0));
		assertSame(hybrid, customListCtx.getToken(7, 0));
		assertEquals(Collections.<TerminalNode>singletonList(hybrid), customListCtx.getTokens(7));

		ParserRuleContext sclHybridCtx = new ParserRuleContext();
		sclHybridCtx.addRawTokenChild(t0);
		sclHybridCtx.addAnyChild(hybrid);
		assertSame(hybrid, sclHybridCtx.getChild(HybridTreeToken.class, 0));
		assertSame(hybrid, sclHybridCtx.getToken(7, 0));
		assertEquals(Collections.<TerminalNode>singletonList(hybrid), sclHybridCtx.getTokens(7));
		((SmallChildList) sclHybridCtx.children).materializeAllSlots();
		assertSame(hybrid, sclHybridCtx.children.get(1));
		assertSame(hybrid, sclHybridCtx.children.set(1, hybrid));
		assertSame(hybrid, sclHybridCtx.children.remove(1));

		// Rule-only SmallChildList (owner == null): getChild(TerminalNode) & copyFrom; raw-token non-matching getChild
		ParserRuleContext ruleOnly = new ParserRuleContext();
		ruleOnly.addAnyChild(new CustomChildCtx(ruleOnly, 1));
		assertNull(ruleOnly.getChild(TerminalNode.class, 0));
		ParserRuleContext errOnly = new ParserRuleContext();
		ErrorNodeImpl eOnly = new ErrorNodeImpl(t0);
		errOnly.addErrorNode(eOnly);
		assertNull(((SmallChildList) errOnly.children).owner);
		ParserRuleContext errOnlyDst = new ParserRuleContext();
		errOnlyDst.copyFrom(errOnly);
		assertNull(((SmallChildList) errOnlyDst.children).owner);
		assertSame(errOnlyDst, eOnly.getParent());
		ParserRuleContext rawOnly = new ParserRuleContext();
		rawOnly.addRawTokenChild(t0);
		rawOnly.addRawTokenChild(t1);
		assertNull(rawOnly.getChild(CustomChildCtx.class, 0));
		assertSame(t1, rawOnly.getChild(TerminalNode.class, 1).getSymbol());

		// Plain ArrayList children accessors, replaceLastChild, addRawTokenChild, removeLastChild, null children
		ParserRuleContext plain = new ParserRuleContext();
		plain.replaceLastChild(leaf(1, "first"));
		plain.replaceLastChild(leaf(2, "second"));
		assertEquals("second", plain.getChild(0).getText());
		plain.children = new ArrayList<ParseTree>();
		plain.replaceLastChild(leaf(1, "a"));
		plain.replaceLastChild(leaf(2, "b"));
		plain.addRawTokenChild(new CommonToken(7, "t7a"));
		plain.addRawTokenChild(new CommonToken(7, "t7b"));
		CustomChildCtx rA = new CustomChildCtx(plain, 0);
		CustomChildCtx rB = new CustomChildCtx(plain, 1);
		plain.addAnyChild(rA);
		plain.addAnyChild(rB);
		assertSame(rA, plain.getChild(CustomChildCtx.class, 0));
		assertSame(rB, plain.getChild(CustomChildCtx.class, 1));
		assertNull(plain.getChild(CustomChildCtx.class, 2));
		assertEquals("t7b", plain.getToken(7, 1).getText());
		assertNull(plain.getToken(7, 2));
		assertEquals(2, plain.getTokens(7).size());
		assertTrue(plain.getTokens(999).isEmpty());
		assertEquals(2, plain.getRuleContexts(CustomChildCtx.class).size());
		assertNull(plain.getChild(-1));
		assertNull(plain.getChild(99));
		plain.removeLastChild();
		Parser.TrimToSizeListener.INSTANCE.exitEveryRule(plain);
		plain.children = new ArrayList<ParseTree>();
		assertNull(plain.getChild(CustomChildCtx.class, 0));
		assertNull(plain.getToken(7, 0));
		assertTrue(plain.getTokens(7).isEmpty());
		assertTrue(plain.getRuleContexts(CustomChildCtx.class).isEmpty());
		plain.children = null;
		plain.removeLastChild();
	}

	@Test
	public void testCopyFromMaterializeAllOwnerLifecycleAndParentAssertions() {
		CommonToken t0 = new CommonToken(1, "x");
		CommonToken t1 = new CommonToken(2, "y");

		// 1. copyFrom across sizes 0 (empty lazy), 1, 2, 3 (with ErrorNodeImpl) & self-copy
		ParserRuleContext emptyLazySrc = new ParserRuleContext();
		emptyLazySrc.addRawTokenChild(t0);
		emptyLazySrc.removeLastChild();
		ParserRuleContext emptyLazyDst = new ParserRuleContext();
		emptyLazyDst.copyFrom(emptyLazySrc);
		assertSame(emptyLazyDst, ((SmallChildList) emptyLazyDst.children).owner);
		assertEquals(0, emptyLazyDst.getChildCount());

		ParserRuleContext one = new ParserRuleContext();
		one.addRawTokenChild(t0);
		ParserRuleContext oneDst = new ParserRuleContext();
		oneDst.copyFrom(one);
		assertSame(oneDst, oneDst.getChild(0).getParent());

		ParserRuleContext two = new ParserRuleContext();
		two.addRawTokenChild(t0);
		two.addRawTokenChild(t1);
		ParserRuleContext twoDst = new ParserRuleContext();
		twoDst.copyFrom(two);
		assertSame(twoDst, twoDst.getChild(1).getParent());

		ParserRuleContext three = new ParserRuleContext(null, 4);
		ErrorNodeImpl err0 = new ErrorNodeImpl(new CommonToken(3, "bad0"));
		err0.setParent(three);
		ErrorNodeImpl err2 = new ErrorNodeImpl(new CommonToken(4, "bad2"));
		err2.setParent(three);
		three.addAnyChild(err0);
		three.addRawTokenChild(t0);
		three.addAnyChild(err2);
		ParserRuleContext threeDst = new ParserRuleContext();
		threeDst.copyFrom(three);
		assertEquals(4, threeDst.invokingState);
		assertSame(t0, ((SmallChildList) threeDst.children).rawGet(1, 3));
		assertSame(threeDst, threeDst.getChild(1).getParent());
		assertSame(threeDst, err0.getParent());
		assertSame(threeDst, err2.getParent());
		threeDst.copyFrom(threeDst);
		assertEquals(3, threeDst.getChildCount());

		// 2. materializeAllSlots clears owner across sizes 0/1/2/3/4/8 & restores on new raw token
		for (int n : new int[] { 0, 1, 2, 3, 4, 8 }) {
			ParserRuleContext ctx = new ParserRuleContext(null, n);
			SmallChildList scl = new SmallChildList();
			scl.owner = ctx;
			ctx.children = scl;
			for (int i = 0; i < n; i++) {
				ctx.addRawTokenChild(new CommonToken(1, "t" + i));
			}
			ctx.materializeAll();
			assertNull("owner must be cleared for size=" + n, scl.owner);
			for (int i = 0; i < n; i++) {
				assertSame(ctx, ctx.getChild(i).getParent());
				assertEquals("t" + i, ctx.getChild(i).getText());
			}
			ctx.addRawTokenChild(new CommonToken(2, "extra"));
			assertSame(ctx, scl.owner);
			assertEquals("extra", ctx.getChild(n).getText());
		}

		// materializeAllSlots when slot 0 & slot 2 are already materialized (s==3)
		ParserRuleContext mixed3 = new ParserRuleContext();
		mixed3.addChild(leaf(1, "m0"));
		mixed3.addRawTokenChild(new CommonToken(1, "raw1"));
		mixed3.addChild(leaf(1, "m2"));
		((SmallChildList) mixed3.children).materializeAllSlots();
		((SmallChildList) mixed3.children).materializeAllSlots();
		assertEquals("m0raw1m2", mixed3.getText());

		// materializeAll traverses nested SmallChildList, ArrayList, null children, and custom RuleNode
		final ParserRuleContext root = new ParserRuleContext(null, 1);
		ParserRuleContext underArr = new ParserRuleContext(root, 2);
		underArr.addRawTokenChild(new CommonToken(1, "arrTok"));
		ParserRuleContext arrParent = new ParserRuleContext(root, 3);
		arrParent.children = new ArrayList<ParseTree>(Arrays.<ParseTree>asList(underArr, leaf(1, "arrLeaf")));
		final ParserRuleContext underCustom = new ParserRuleContext(null, 4);
		underCustom.addRawTokenChild(new CommonToken(1, "customTok"));
		final List<ParseTree> customKids = Arrays.<ParseTree>asList(leaf(1, "lf"), underCustom);
		RuleNode customRn = new RuleNode() {
			@Override public RuleContext getRuleContext() { return new RuleContext(); }
			@Override public RuleNode getParent() { return root; }
			@Override public void setParent(RuleContext p) { }
			@Override public Object getPayload() { return this; }
			@Override public ParseTree getChild(int i) { return customKids.get(i); }
			@Override public int getChildCount() { return customKids.size(); }
			@Override public String toStringTree() { return "rn"; }
			@Override public String toStringTree(Parser p) { return "rn"; }
			@Override public String getText() { return "rn"; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitChildren(this); }
		};
		root.addChild(arrParent);
		root.addAnyChild(customRn);
		root.addChild(new ParserRuleContext(root, 5));
		root.materializeAll();
		assertFalse(((SmallChildList) underArr.children).rawGet(0, 1) instanceof Token);
		assertFalse(((SmallChildList) underCustom.children).rawGet(0, 1) instanceof Token);

		// 3. Parent-invariant assertions (-ea) in addAnyChild and copyRawForCopyFrom slots 0/1/2
		if (ParserRuleContext.class.desiredAssertionStatus()) {
			ParserRuleContext foreign = new ParserRuleContext();
			TerminalNodeImpl foreignNode = new TerminalNodeImpl(new CommonToken(1, "f"), foreign);
			assertThrows(AssertionError.class, () -> new ParserRuleContext().addAnyChild(foreignNode));
			for (int slot = 0; slot < 3; slot++) {
				ParserRuleContext src = new ParserRuleContext();
				for (int i = 0; i <= slot; i++) {
					src.addRawTokenChild(new CommonToken(1, "s" + i));
				}
				src.children.set(slot, foreignNode);
				assertThrows(AssertionError.class, () -> new ParserRuleContext().copyFrom(src));
			}
		}
	}

}
