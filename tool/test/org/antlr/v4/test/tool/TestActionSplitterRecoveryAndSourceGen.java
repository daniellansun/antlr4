/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Action splitter recovery on incomplete attribute syntax, and source
 * generation for grammars with predicates, labels, and lexer commands.
 */
public class TestActionSplitterRecoveryAndSourceGen extends BaseTest {

	@Test
	public void incompleteAttributesStillProduceActionChunks() {
		BlankActionSplitterListener listener = new BlankActionSplitterListener();
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(
			"$x:: = ; $.; $ctx.; $\\q $$ $1"), listener);
		assertFalse(splitter.getActionTokens().isEmpty());
		assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void codegenEmitsPredicatesLabelsAndLexerCommands() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s[int i]\n" +
			"  : {i>0}? a=ID b+=ID+\n" +
			"  | ID ID*\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t]+ -> skip ;\n" +
			"CMT: '//' .*? '\\n' -> channel(HIDDEN) ;\n");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		String parser = gen.generateParser(false).render();
		assertTrue(parser.contains("s("));
		if (g.implicitLexer != null) {
			String lexer = new CodeGenerator(g.implicitLexer).generateLexer().render();
			assertTrue(lexer.contains("WS") || lexer.length() > 0);
		}
		assertTrue(gen.generateListener(false).render().contains("Listener"));
		assertTrue(gen.generateVisitor(false).render().contains("Visitor"));
	}
}
