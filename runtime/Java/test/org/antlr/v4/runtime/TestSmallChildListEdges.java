/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ListIterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

/** Bounds of the compact child list used by {@link ParserRuleContext}. */
public class TestSmallChildListEdges {

	@Test
	public void listIteratorRejectsAnIndexPastTheEnd() {
		ParserRuleContext ctx = new ParserRuleContext();
		ctx.addChild(new TerminalNodeImpl(new CommonToken(1, "a")));
		ctx.addChild(new TerminalNodeImpl(new CommonToken(1, "b")));
		try {
			ctx.children.listIterator(3);
			fail("index 3 is past size 2");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Index: 3, Size: 2", expected.getMessage());
		}
		ListIterator<ParseTree> end = ctx.children.listIterator(2);
		assertFalse(end.hasNext());
		assertEquals("b", end.previous().getText());
	}

	@Test
	public void discardLastAndToArraySizeBoundaries() {
		ParserRuleContext ctx = new ParserRuleContext();
		TerminalNodeImpl t0 = new TerminalNodeImpl(new CommonToken(1, "t0"));
		TerminalNodeImpl t1 = new TerminalNodeImpl(new CommonToken(1, "t1"));
		TerminalNodeImpl t2 = new TerminalNodeImpl(new CommonToken(1, "t2"));
		TerminalNodeImpl t3 = new TerminalNodeImpl(new CommonToken(1, "t3"));

		// Size 1 -> toArray() covers copyInto s==1 (s!=2 && !(s>=3))
		ctx.addChild(t0);
		Object[] arr1 = ctx.children.toArray();
		assertEquals(1, arr1.length);
		assertEquals(t0, arr1[0]);

		// Size 2 -> toArray()
		ctx.addChild(t1);
		Object[] arr2 = ctx.children.toArray();
		assertEquals(2, arr2.length);

		// Size 3 & 4 -> toArray() covers s>=3, then discardLast covers s==4, s==3, s==2, s==1, s==0
		ctx.addChild(t2);
		ctx.addChild(t3);
		Object[] arr4 = ctx.children.toArray();
		assertEquals(4, arr4.length);
		assertEquals(t3, arr4[3]);

		ctx.removeLastChild(); // 4 -> 3 (s != 3 branch in discardLast)
		assertEquals(3, ctx.getChildCount());
		ctx.removeLastChild(); // 3 -> 2 (s == 3 branch in discardLast)
		assertEquals(2, ctx.getChildCount());
		ctx.removeLastChild(); // 2 -> 1
		assertEquals(1, ctx.getChildCount());
		ctx.removeLastChild(); // 1 -> 0
		assertEquals(0, ctx.getChildCount());
		assertEquals(0, ctx.children.toArray().length);

		try {
			ctx.removeLastChild(); // s == 0 -> IndexOutOfBoundsException
			fail("Expected IndexOutOfBoundsException on empty discardLast");
		}
		catch (IndexOutOfBoundsException expected) {
		}

		// Grow past tail capacity 16 (4 -> 8 -> 16 -> 24) to cover both arms of nextTailCapacity (oldCap < 16 and >= 16)
		ParserRuleContext large = new ParserRuleContext();
		for (int i = 0; i < 20; i++) {
			large.addChild(new TerminalNodeImpl(new CommonToken(1, "k" + i)));
		}
		assertEquals(20, large.getChildCount());
		assertEquals("k19", large.getChild(19).getText());

		ParserRuleContext shrunk = new ParserRuleContext();
		for (int i = 0; i < 6; i++) {
			shrunk.addChild(new TerminalNodeImpl(new CommonToken(1, "s" + i)));
		}
		shrunk.removeLastChild();
		assertEquals(5, shrunk.getChildCount());
		shrunk.addChild(new TerminalNodeImpl(new CommonToken(1, "s5b")));
		assertEquals(6, shrunk.getChildCount());
	}
}
