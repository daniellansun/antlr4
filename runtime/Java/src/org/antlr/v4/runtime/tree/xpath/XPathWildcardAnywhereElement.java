/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.Collection;

/**
 * Matches every descendant ({@code //*}). When {@link #invert} is set, matches nothing.
 */
public class XPathWildcardAnywhereElement extends XPathElement {
	/**
	 * Creates an anywhere-wildcard element.
	 */
	public XPathWildcardAnywhereElement() {
		super(XPath.WILDCARD);
	}

	/**
	 * Returns every descendant of {@code t}, or an empty list when {@link #invert} is set.
	 *
	 * @param t root of the search
	 * @return descendants of {@code t}, or an empty collection when inverted
	 */
	@Override
	public Collection<ParseTree> evaluate(ParseTree t) {
		if ( invert ) return new ArrayList<>(); // !* is weird but valid (empty)
		return Trees.getDescendants(t);
	}
}
