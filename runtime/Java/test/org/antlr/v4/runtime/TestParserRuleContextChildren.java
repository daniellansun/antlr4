/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Coverage for compact {@link ParserRuleContext#children} allocation via
 * {@link SmallChildList}.
 */
public class TestParserRuleContextChildren {

	@Test
	public void firstTwoChildrenAvoidBackingArray() {
		ParserRuleContext ctx = new ParserRuleContext();
		TerminalNodeImpl leaf0 = new TerminalNodeImpl(new CommonToken(1, "a"));
		leaf0.setParent(ctx);
		ctx.addChild(leaf0);
		assertEquals(1, ctx.getChildCount());
		assertTrue(ctx.children instanceof SmallChildList);
		assertEquals(0, ((SmallChildList) ctx.children).tailArrayCapacity());

		TerminalNodeImpl leaf1 = new TerminalNodeImpl(new CommonToken(1, "b"));
		leaf1.setParent(ctx);
		ctx.addChild(leaf1);
		assertEquals(2, ctx.getChildCount());
		assertEquals(0, ((SmallChildList) ctx.children).tailArrayCapacity());
		assertSame(leaf0, ctx.getChild(0));
		assertSame(leaf1, ctx.getChild(1));

		TerminalNodeImpl leaf2 = new TerminalNodeImpl(new CommonToken(1, "c"));
		leaf2.setParent(ctx);
		ctx.addChild(leaf2);
		assertEquals(3, ctx.getChildCount());
		assertEquals(0, ((SmallChildList) ctx.children).tailArrayCapacity());
		assertSame(leaf2, ctx.getChild(2));

		TerminalNodeImpl leaf3 = new TerminalNodeImpl(new CommonToken(1, "d"));
		leaf3.setParent(ctx);
		ctx.addChild(leaf3);
		assertEquals(4, ctx.getChildCount());
		assertEquals(SmallChildList.INITIAL_TAIL_CAPACITY, ((SmallChildList) ctx.children).tailArrayCapacity());
		assertSame(leaf3, ctx.getChild(3));
	}

	@Test
	public void manyChildrenGrowPastInitialCapacity() {
		ParserRuleContext ctx = new ParserRuleContext();
		for (int i = 0; i < 12; i++) {
			TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(1, "t" + i));
			leaf.setParent(ctx);
			ctx.addChild(leaf);
		}
		assertEquals(12, ctx.getChildCount());
		assertEquals("t11", ctx.getChild(11).getText());
		Parser.TrimToSizeListener.INSTANCE.exitEveryRule(ctx);
		assertEquals(10, ((SmallChildList) ctx.children).tailArrayCapacity());
		List<ParseTree> copy = new ArrayList<>(ctx.children);
		assertEquals(copy, ctx.children);
		assertEquals(copy.hashCode(), ctx.children.hashCode());
	}

	@Test
	public void copyFromPreservesErrorChildrenAndInlineStorage() {
		ParserRuleContext src = new ParserRuleContext();
		ErrorNodeImpl err = new ErrorNodeImpl(new CommonToken(1, "x"));
		err.setParent(src);
		src.addErrorNode(err);
		ParserRuleContext dest = new ParserRuleContext();
		dest.copyFrom(src);
		assertEquals(1, dest.getChildCount());
		assertSame(err, dest.getChild(0));
		assertSame(dest, err.getParent());
		assertTrue(dest.children instanceof SmallChildList);
		assertEquals(0, ((SmallChildList) dest.children).tailArrayCapacity());
	}
}
