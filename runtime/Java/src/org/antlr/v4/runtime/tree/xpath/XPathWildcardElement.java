/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Matches every immediate child ({@code /*}). When {@link #invert} is set, matches nothing.
 */
public class XPathWildcardElement extends XPathElement {
	/**
	 * Creates a child-wildcard element.
	 */
	public XPathWildcardElement() {
		super(XPath.WILDCARD);
	}

	/**
	 * Returns the immediate children of {@code t}, or an empty list when
	 * {@link #invert} is set.
	 *
	 * @param t parent whose children are returned
	 * @return the children of {@code t}, or an empty collection when inverted
	 */
	@Override
	public Collection<ParseTree> evaluate(final ParseTree t) {
		if ( invert ) return new ArrayList<>(); // !* is weird but valid (empty)
		List<ParseTree> kids = new ArrayList<>();
		for (Tree c : Trees.getChildren(t)) {
			kids.add((ParseTree)c);
		}
		return kids;
	}
}
