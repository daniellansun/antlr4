/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.tree.ParseTree;

import java.util.Collection;

/**
 * One step of an XPath over a parse tree, such as a rule name, a token name,
 * or {@code *}.
 */
public abstract class XPathElement {
	/**
	 * Name of the node this element matches, or {@link XPath#WILDCARD}.
	 */
	protected String nodeName;

	/**
	 * When {@code true}, the element matches nodes that fail the name test.
	 */
	protected boolean invert;

	/**
	 * Creates an element that matches {@code nodeName}.
	 *
	 * @param nodeName token name, rule name, or {@link XPath#WILDCARD}
	 */
	public XPathElement(String nodeName) {
		this.nodeName = nodeName;
	}

	/**
	 * Returns the nodes matched by this path element under {@code t}.
	 *
	 * @param t tree whose matching nodes are collected
	 * @return the nodes matched by this element
	 */
	public abstract Collection<ParseTree> evaluate(ParseTree t);

	/**
	 * Returns the element class, invert flag, and node name.
	 *
	 * @return a debug description of this element
	 */
	@Override
	public String toString() {
		String inv = invert ? "!" : "";
		return getClass().getSimpleName()+"["+inv+nodeName+"]";
	}
}
