/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.Collection;

/**
 * Matches every descendant terminal of one token type ({@code //TOKEN}).
 */
public class XPathTokenAnywhereElement extends XPathElement {
	/**
	 * Token type passed to {@link Trees#findAllTokenNodes}.
	 */
	protected int tokenType;

	/**
	 * Creates an anywhere-element for token type {@code tokenType}.
	 *
	 * @param tokenName display name stored as {@link #nodeName}
	 * @param tokenType token type to find
	 */
	public XPathTokenAnywhereElement(String tokenName, int tokenType) {
		super(tokenName);
		this.tokenType = tokenType;
	}

	/**
	 * Returns every terminal node under {@code t} of this element's token type.
	 *
	 * {@inheritDoc}
	 *
	 * @param t root of the search
	 * @return the token nodes found by {@link Trees#findAllTokenNodes}
	 */
	@Override
	public Collection<ParseTree> evaluate(ParseTree t) {
		return Trees.findAllTokenNodes(t, tokenType);
	}
}
