/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Matches immediate children that are terminal nodes of one token type.
 * A {@code !} operator sets {@link #invert} and matches the other terminals.
 */
public class XPathTokenElement extends XPathElement {
	/**
	 * Token type compared with the child's {@link org.antlr.v4.runtime.Token#getType()}.
	 */
	protected int tokenType;

	/**
	 * Creates an element that matches children of token type {@code tokenType}.
	 *
	 * @param tokenName display name stored as {@link #nodeName}
	 * @param tokenType token type to match
	 */
	public XPathTokenElement(String tokenName, int tokenType) {
		super(tokenName);
		this.tokenType = tokenType;
	}

	/**
	 * Returns the terminal children of {@code t} selected by {@link #tokenType}.
	 * Non-terminal children are ignored. When {@link #invert} is set, terminals
	 * of a different type are returned instead.
	 *
	 * @param t parent whose children are tested
	 * @return the matching child nodes
	 */
	@Override
	public Collection<ParseTree> evaluate(ParseTree t) {
		// return all children of t that match nodeName
		List<ParseTree> nodes = new ArrayList<>();
		for (Tree c : Trees.getChildren(t)) {
			if ( c instanceof TerminalNode ) {
				TerminalNode tnode = (TerminalNode)c;
				if ( (tnode.getSymbol().getType() == tokenType && !invert) ||
					 (tnode.getSymbol().getType() != tokenType && invert) )
				{
					nodes.add(tnode);
				}
			}
		}
		return nodes;
	}
}
