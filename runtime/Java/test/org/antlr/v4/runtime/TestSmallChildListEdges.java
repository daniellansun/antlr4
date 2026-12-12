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
}
