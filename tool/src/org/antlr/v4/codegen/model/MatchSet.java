/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenTypeDecl;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Codegen AST node for a set match such as {@code (A|B|C)}.
 * The constructor builds an inline set test from the ATN set transition
 * and records compact two-token or bitmask forms when they apply.
 * This class does not write source text.
 */
public class MatchSet extends MatchToken {
	/**
	 * Inline set test built from the ATN set transition.
	 */
	@ModelElement public TestSetInline expr;
	/**
	 * Capture of the lookahead type tested by {@link #expr}.
	 */
	@ModelElement public CaptureNextTokenType capture;

	/**
	 * {@code true} when the matched set includes {@link Token#EOF}. Generated
	 * set-match skips the EOF {@code matchedEOF} store when this is false
	 * (the common operator / {@code sep} case).
	 */
	public final boolean setContainsEOF;

	/**
	 * First token label of a two-token non-EOF set, or {@code null}
	 * when {@code _matchSet2} does not apply.
	 */
	public final String compactSetT1;
	/**
	 * Second token label of a two-token non-EOF set, or {@code null}
	 * when {@code _matchSet2} does not apply.
	 */
	public final String compactSetT2;

	/** Compact single-word bitmask non-EOF set for {@code _matchSetMask(state, shift, mask)}. */
	public final TestSetInline.Bitset compactSetBitset;

	/**
	 * Builds the inline set test from the set transition on {@code ast},
	 * records EOF and compact two-token or bitmask forms, and adds a
	 * token-type local when neither compact form applies.
	 *
	 * @param factory output-model factory building this match
	 * @param ast grammar node whose ATN transition is a set
	 */
	public MatchSet(OutputModelFactory factory, GrammarAST ast) {
		super(factory, ast);
		SetTransition st = (SetTransition)ast.atnState.transition(0);
		int wordSize = factory.getGenerator().getTarget().getInlineTestSetWordSize();
		expr = new TestSetInline(factory, null, st.set, wordSize);
		setContainsEOF = st.set.contains(Token.EOF);
		String t1 = null;
		String t2 = null;
		TestSetInline.Bitset maskBitset = null;
		if (factory.getGenerator().getTarget().supportsFusedStateMatch()
				&& !setContainsEOF
				&& !(this instanceof MatchNotSet)
				&& expr.bitsets != null && expr.bitsets.length == 1
				&& (expr.ranges == null || expr.ranges.length == 0)) {
			TestSetInline.Bitset b = expr.bitsets[0];
			if (b.ttypes.size() == 2) {
				t1 = b.ttypes.get(0);
				t2 = b.ttypes.get(1);
			}
			else if (b.ttypes.size() >= 3) {
				maskBitset = b;
			}
		}
		compactSetT1 = t1;
		compactSetT2 = t2;
		compactSetBitset = maskBitset;
		if (t1 == null && maskBitset == null) {
			Decl d = new TokenTypeDecl(factory, expr.varName);
			factory.getCurrentRuleFunction().addLocalDecl(d);
		}
		capture = new CaptureNextTokenType(factory,expr.varName);
	}
}
