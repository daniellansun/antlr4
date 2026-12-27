/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.tool.ast.AltAST;

/**
 * One alternative of a left-recursive rule after the left-recursion transformation.
 */
public class LeftRecursiveRuleAltInfo {
	/**
	 * Original alternative number, counting from 1.
	 */
	public int altNum; // original alt index (from 1)
	/**
	 * Label on the left-recursive rule reference, or {@code null} when the alternative has none.
	 */
	public String leftRecursiveRuleRefLabel;
	/**
	 * Label on this alternative, or {@code null} when it is unlabeled.
	 */
	public String altLabel;
	/**
	 * Whether the left-recursive rule reference uses a list label ({@code +=}).
	 */
	public final boolean isListLabel;
	/**
	 * Source text of the transformed alternative.
	 */
	public String altText;
	/**
	 * Transformed alternative AST. Filled in after the alternative is rewritten.
	 */
	public AltAST altAST; // transformed ALT
	/**
	 * Alternative AST before the left-recursion rewrite.
	 */
	public AltAST originalAltAST;
	/**
	 * Precedence argument passed to the recursive invocation of this alternative.
	 */
	public int nextPrec;

	/**
	 * Creates a left-recursive alternative from {@code altNum}, {@code altText}.
	 *
	 * @param altNum the alt num
	 * @param altText the alt text
	 */
	public LeftRecursiveRuleAltInfo(int altNum, String altText) {
		this(altNum, altText, null, null, false, null);
	}

	/**
	 * Creates a left-recursive alternative from {@code altNum}, {@code altText}, {@code leftRecursiveRuleRefLabel}, {@code altLabel}, {@code isListLabel}, {@code originalAltAST}.
	 *
	 * @param altNum the alt num
	 * @param altText the alt text
	 * @param leftRecursiveRuleRefLabel the left-recursive rule ref label
	 * @param altLabel the alt label
	 * @param isListLabel the is list label
	 * @param originalAltAST the original alt AST
	 */
	public LeftRecursiveRuleAltInfo(int altNum, String altText,
									String leftRecursiveRuleRefLabel,
									String altLabel,
									boolean isListLabel,
									AltAST originalAltAST)
	{
		this.altNum = altNum;
		this.altText = altText;
		this.leftRecursiveRuleRefLabel = leftRecursiveRuleRefLabel;
		this.altLabel = altLabel;
		this.isListLabel = isListLabel;
		this.originalAltAST = originalAltAST;
	}
}
