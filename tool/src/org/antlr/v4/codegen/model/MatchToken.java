/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.List;

/** Output model operation matching a single terminal token. */
public class MatchToken extends RuleElement implements LabeledOp {
	/**
	 * Target label for {@link #ttype}, set from the terminal text.
	 */
	public String name;
	/**
	 * Token type of the matched terminal, or {@code 0} when this object
	 * was built from a non-terminal AST.
	 */
	public int ttype;
	/**
	 * {@code true} when {@link #ttype} is {@link org.antlr.v4.runtime.Token#EOF}.
	 */
	public boolean isEOF;
	/**
	 * {@code true} when an immediately enclosing LL(1) choice or loop already
	 * proved {@code LA(1)} matches this non-EOF token/set with no intervening
	 * input consumption, allowing {@code _consumeVerified(state, ttype)} for
	 * {@link MatchToken} or {@code _consume(state)} for inner {@link MatchSet}
	 * sites where no {@code enterOuterAlt} call intervenes.
	 */
	public boolean verifiedLL1;
	/**
	 * Target-escaped string literal for soft keywords ({@code ID<text='...'>}),
	 * or {@code null} for ordinary token matches.
	 *
	 * @since 4.13.2.25
	 */
	public String softKeywordText;
	/**
	 * Labels attached to this token match.
	 */
	public List<Decl> labels = new ArrayList<Decl>();

	/**
	 * Stores the token type, EOF flag, and target token-type label for {@code ast}.
	 *
	 * @param factory output-model factory building this match
	 * @param ast terminal being matched
	 */
	public MatchToken(OutputModelFactory factory, TerminalAST ast) {
		super(factory, ast);
		Grammar g = factory.getGrammar();
		ttype = g.getTokenType(ast.getText());
		isEOF = (ttype == Token.EOF);
		name = factory.getTarget().getTokenTypeAsTargetLabel(g, ttype);
		if (ast.getOptions() != null && factory.getTarget().supportsSoftKeywords()) {
			String decodedSoft = ast.getOptionString("text");
			if (decodedSoft != null && !decodedSoft.isEmpty() && !isEOF) {
				softKeywordText = factory.getTarget().getTargetStringLiteralFromString(decodedSoft, true);
			}
		}
	}

	/**
	 * Stores {@code ast} without resolving a token type. Subclasses fill in
	 * the match details.
	 *
	 * @param factory output-model factory building this match
	 * @param ast grammar node for this match
	 */
	public MatchToken(OutputModelFactory factory, GrammarAST ast) {
		super(factory, ast);
	}

	/**
	 * Returns the labels attached to this token match.
	 *
	 * @return {@link #labels}
	 */
	@Override
	public List<Decl> getLabels() { return labels; }
}
