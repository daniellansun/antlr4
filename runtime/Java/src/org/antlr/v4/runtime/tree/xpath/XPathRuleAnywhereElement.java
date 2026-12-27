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
 * Either {@code ID} at start of path or {@code ...//ID} in middle of path.
 */
public class XPathRuleAnywhereElement extends XPathElement {
	/**
	 * Rule index passed to {@link Trees#findAllRuleNodes}.
	 */
	protected int ruleIndex;

	/**
	 * Creates an anywhere-element for rule {@code ruleIndex}.
	 *
	 * @param ruleName display name stored as {@link #nodeName}
	 * @param ruleIndex rule index to find
	 */
	public XPathRuleAnywhereElement(String ruleName, int ruleIndex) {
		super(ruleName);
		this.ruleIndex = ruleIndex;
	}

	/**
	 * Returns every rule node under {@code t} with this element's rule index.
	 *
	 * {@inheritDoc}
	 *
	 * @param t root of the search
	 * @return the rule nodes found by {@link Trees#findAllRuleNodes}
	 */
	@Override
	public Collection<ParseTree> evaluate(ParseTree t) {
		return Trees.findAllRuleNodes(t, ruleIndex);
	}
}
