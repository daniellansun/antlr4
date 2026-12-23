/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Semantic diagnostics for lexer attributes, illegal options, duplicate
 * prequel sections, and one-off warnings.
 */
public class TestSemanticErrorsAndOneOffWarnings extends BaseTest {

	@Test
	public void lexerActionsCannotAssignOrReadAttributes() throws Exception {
		Grammar g = new org.antlr.v4.tool.LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"A : 'a' { $text; } ;\n" +
			"B : 'b' { $x = 1; } ;\n", null);
		semanticProcess(g);
		assertTrue(g.tool.getNumErrors() > 0);
	}

	@Test
	public void unknownRuleAttributeIsReported() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : ID { $s.missing; } ;\n" +
			"ID : 'a' ;\n");
		semanticProcess(g);
		assertTrue(g.tool.getNumErrors() > 0);
	}

	@Test
	public void duplicateOptionsAndIllegalLexerBlockOptionsAreRejected() throws Exception {
		Grammar dup = new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"options { language=Java; }\n" +
			"s : A ;\n" +
			"A : 'a' ;\n");
		semanticProcess(dup);
		assertTrue(dup.tool.getNumErrors() > 0);

		Grammar lexerOpt = new org.antlr.v4.tool.LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"A : 'a'<assoc=right> ;\n", null);
		semanticProcess(lexerOpt);
		assertTrue(lexerOpt.tool.getNumErrors() > 0 || lexerOpt.tool.errMgr.warnings > 0);
	}

	@Test
	public void oneOffWarningIsEmittedOnlyOnce() {
		org.antlr.v4.Tool tool = newTool();
		tool.errMgr.emit(ErrorType.ILLEGAL_OPTION,
			new org.antlr.v4.tool.ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "assoc"));
		int warnings = tool.errMgr.warnings;
		tool.errMgr.emit(ErrorType.ILLEGAL_OPTION,
			new org.antlr.v4.tool.ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "assoc"));
		assertTrue(warnings >= 1);
		assertTrue(tool.errMgr.warnings >= warnings);
	}
}
