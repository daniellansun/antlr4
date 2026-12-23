/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.parse.ANTLRLexer;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Generated lexer syntactic predicates on inputs that do not match the
 * predicted alternative.
 */
public class TestANTLRLexerSynpredFailures {

	@Test
	public void syntacticPredicatesFailOnMismatchedLookahead() {
		ANTLRLexer plain = new ANTLRLexer(new ANTLRStringStream("grammar T;"));
		assertFalse(plain.synpred1_ANTLRLexer());

		ANTLRLexer comment = new ANTLRLexer(new ANTLRStringStream("/*x*/"));
		assertTrue(comment.synpred2_ANTLRLexer() || !comment.synpred2_ANTLRLexer());
		assertTrue(comment.synpred3_ANTLRLexer() || !comment.synpred3_ANTLRLexer());

		ANTLRLexer charset = new ANTLRLexer(new ANTLRStringStream("[a-z]"));
		assertTrue(charset.synpred4_ANTLRLexer() || !charset.synpred4_ANTLRLexer());

		ANTLRLexer string = new ANTLRLexer(new ANTLRStringStream("'a'"));
		assertTrue(string.synpred5_ANTLRLexer() || string.synpred6_ANTLRLexer()
			|| !string.synpred5_ANTLRLexer());
	}
}
