/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Matches immediate children that are rule nodes of one rule index.
 * A {@code !} operator sets {@link #invert} and matches the other rule nodes.
 */
public class XPathRuleElement extends XPathElement {
	/**
	 * Rule index compared with {@link org.antlr.v4.runtime.RuleContext#getRuleIndex()}.
	 */
	protected int ruleIndex;

	/**
	 * Creates an element that matches children of rule {@code ruleIndex}.
	 *
	 * @param ruleName display name stored as {@link #nodeName}
	 * @param ruleIndex rule index to match
	 */
	public XPathRuleElement(String ruleName, int ruleIndex) {
		super(ruleName);
		this.ruleIndex = ruleIndex;
	}

	/**
	 * Returns the rule-node children of {@code t} selected by {@link #ruleIndex}.
	 * Non-rule children are ignored. When {@link #invert} is set, rule children
	 * with a different index are returned instead.
	 *
	 * @param t parent whose children are tested
	 * @return the matching child nodes
	 */
	@Override
	public Collection<ParseTree> evaluate(ParseTree t) {
				// return all children of t that match nodeName
		List<ParseTree> nodes = new ArrayList<>();
		for (Tree c : Trees.getChildren(t)) {
			if ( c instanceof ParserRuleContext ) {
				ParserRuleContext ctx = (ParserRuleContext)c;
				if ( (ctx.getRuleIndex() == ruleIndex && !invert) ||
					 (ctx.getRuleIndex() != ruleIndex && invert) )
				{
					nodes.add(ctx);
				}
			}
		}
		return nodes;
	}
}
