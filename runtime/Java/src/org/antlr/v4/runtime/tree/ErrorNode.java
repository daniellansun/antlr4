/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

/**
 * A parse-tree leaf created for a token consumed during error recovery
 * rather than during a valid match.
 */
public interface ErrorNode extends TerminalNode {
}
