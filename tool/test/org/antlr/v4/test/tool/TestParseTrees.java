/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TestParseTrees extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private void assertTree(String rules, String input, String expected) {
		String grammar =
			"grammar T;\n" +
			"s @init {setBuildParseTree(true);} @after {System.out.println($r.ctx.toStringTree(this));} : r=a ;\n" +
			rules + "\n";
		assertEquals(expected, execParser("T.g4", grammar, "TParser", "TLexer", "s", input, false));
	}

	@Test public void testTokenAndRuleContextString() {
		assertTree("a : 'x' {System.out.println(getRuleInvocationStack());} ;", "x", "[a, s]\n(a x)\n");
	}

	@Test public void testToken2() {
		assertTree("a : 'x' 'y' ;", "xy", "(a x y)\n");
	}

	@Test public void test2Alts() {
		assertTree("a : 'x' | 'y' ;", "y", "(a y)\n");
	}

	@Test public void test2AltLoop() {
		assertTree("a : ('x' | 'y')* 'z' ;", "xyyxyxz", "(a x y y x y x z)\n");
	}

	@Test public void testRuleRef() {
		assertTree("a : b 'x' ;\nb : 'y' ;", "yx", "(a (b y) x)\n");
	}

	@Test public void testExtraToken() {
		assertTree("a : 'x' 'y' ;\nZ : 'z';", "xzy", "(a x z y)\n");
	}

	@Test public void testNoViableAlt() {
		assertTree("a : 'x' | 'y' ;\nZ : 'z';", "z", "(a z)\n");
	}

	@Test public void testSync() {
		assertTree("a : 'x' 'y'* '!' ;\nZ : 'z';", "xzyy!", "(a x z y y !)\n");
	}
}
