/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.v4.runtime.tree.Tree;

/**
 * Supplies the label drawn for one parse-tree node.
 */
public interface TreeTextProvider {
	/**
	 * Returns the label to draw for {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 * @return the label to draw for {@code node}
	 */
	String getText(Tree node);
}
