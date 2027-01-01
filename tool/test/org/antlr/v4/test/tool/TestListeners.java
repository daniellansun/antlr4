/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TestListeners extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String LEXER_RULES =
		"MULT: '*' ; ADD : '+' ; INT : [0-9]+ ; ID : [a-z]+ ; WS : [ \\t\\n]+ -> skip ;\n";

	private void assertListener(String header, String listenerBody, String rootRule,
								String rules, String input, String expected) {
		String grammar =
			"grammar T;\n" + header +
			"@parser::members {\n  public static class LeafListener extends TBaseListener {\n" + listenerBody + "\n  }\n}\n" +
			"s @after { System.out.println($r.ctx.toStringTree(this)); new ParseTreeWalker().walk(new LeafListener(), $r.ctx); }\n" +
			"  : r=" + rootRule + " ;\n" + rules + "\n" + LEXER_RULES;
		assertEquals(expected, execParser("T.g4", grammar, "TParser", "TLexer", "s", input, false));
	}

	@Test
	public void testBasic() {
		assertListener("@header {import org.antlr.v4.runtime.tree.TerminalNode;}\n",
			"public void visitTerminal(TerminalNode node) { System.out.println(node.getSymbol().getText()); }",
			"a", "a : INT INT | ID ;", "1 2", "(a 1 2)\n1\n2\n");
	}

	@Test
	public void testTokenGetters() {
		String body =
			"public void exitA(TParser.AContext ctx) {\n" +
			"  if (ctx.getChildCount()==2) System.out.printf(\"%s %s %s\",ctx.INT(0).getSymbol().getText(),ctx.INT(1).getSymbol().getText(),ctx.INT());\n" +
			"  else System.out.println(ctx.ID().getSymbol());\n}";
		assertListener("", body, "a", "a : INT INT | ID ;", "1 2", "(a 1 2)\n1 2 [1, 2]\n");
		assertListener("", body, "a", "a : INT INT | ID ;", "abc", "(a abc)\n[@0,0:2='abc',<4>,1:0]\n");
	}

	@Test
	public void testRuleGetters() {
		String body =
			"public void exitA(TParser.AContext ctx) {\n" +
			"  if (ctx.getChildCount()==2) System.out.printf(\"%s %s %s\",ctx.b(0).start.getText(),ctx.b(1).start.getText(),ctx.b().get(0).start.getText());\n" +
			"  else System.out.println(ctx.b(0).start.getText());\n}";
		String rules = "a : b b | b ;\nb : ID | INT ;";
		assertListener("", body, "a", rules, "1 2", "(a (b 1) (b 2))\n1 2 1\n");
		assertListener("", body, "a", rules, "abc", "(a (b abc))\nabc\n");
	}

	@Test
	public void testLR() {
		String body =
			"public void exitE(TParser.EContext ctx) {\n" +
			"  if (ctx.getChildCount()==3) System.out.printf(\"%s %s %s\\n\",ctx.e(0).start.getText(),ctx.e(1).start.getText(),ctx.e().get(0).start.getText());\n" +
			"  else System.out.println(ctx.INT().getSymbol().getText());\n}";
		assertListener("", body, "e", "e : e op='*' e | e op='+' e | INT ;",
			"1+2*3", "(e (e 1) + (e (e 2) * (e 3)))\n1\n2\n3\n2 3 2\n1 2 1\n");
	}

	@Test
	public void testLRWithLabels() {
		String body =
			"public void exitCall(TParser.CallContext ctx) { System.out.printf(\"%s %s\",ctx.e().start.getText(),ctx.eList()); }\n" +
			"public void exitInt(TParser.IntContext ctx) { System.out.println(ctx.INT().getSymbol().getText()); }";
		assertListener("", body, "e", "e : e '(' eList ')' # Call | INT # Int ;\neList : e (',' e)* ;",
			"1(2,3)", "(e (e 1) ( (eList (e 2) , (e 3)) ))\n1\n2\n3\n1 [13 6]\n");
	}
}
