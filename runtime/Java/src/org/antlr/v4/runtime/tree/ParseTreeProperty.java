/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Associate a property with a parse tree node. Useful with parse tree listeners
 * that need to associate values with particular tree nodes, kind of like
 * specifying a return value for the listener event method that visited a
 * particular node. Example:
 *
 * <pre>
 * ParseTreeProperty&lt;Integer&gt; values = new ParseTreeProperty&lt;Integer&gt;();
 * values.put(tree, 36);
 * int x = values.get(tree);
 * values.removeFrom(tree);
 * </pre>
 *
 * You would make one decl (values here) in the listener and use lots of times
 * in your event methods.
 */
public class ParseTreeProperty<V> {
	/**
	 * Values stored by node identity.
	 */
	protected Map<ParseTree, V> annotations = new IdentityHashMap<>();

	/**
	 * Returns the value stored for {@code node}.
	 *
	 * @param node node whose value is requested
	 * @return the stored value, or {@code null} when {@code node} has none
	 */
	public V get(ParseTree node) { return annotations.get(node); }

	/**
	 * Stores {@code value} for {@code node}, replacing any previous value.
	 *
	 * @param node node to annotate
	 * @param value value to store
	 */
	public void put(ParseTree node, V value) { annotations.put(node, value); }

	/**
	 * Removes and returns the value stored for {@code node}.
	 *
	 * @param node node whose value is removed
	 * @return the removed value, or {@code null} when {@code node} had none
	 */
	public V removeFrom(ParseTree node) { return annotations.remove(node); }
}
