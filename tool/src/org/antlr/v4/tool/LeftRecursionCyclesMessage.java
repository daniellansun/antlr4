/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.Token;

import java.util.Collection;

/**
 * Diagnostic listing the rule cycles that are left recursive.
 */
public class LeftRecursionCyclesMessage extends ANTLRMessage {
	/**
	 * Creates a left-recursion diagnostic for {@code cycles} in {@code fileName}.
	 *
	 * @param fileName path of the file to read or write
	 * @param cycles left-recursion cycles to report
	 */
	public LeftRecursionCyclesMessage(String fileName, Collection<? extends Collection<Rule>> cycles) {
		super(ErrorType.LEFT_RECURSION_CYCLES, getStartTokenOfFirstRule(cycles), cycles);
		this.fileName = fileName;
	}

	/**
	 * Returns the start token of the first rule in {@code cycles}, or {@code null} when no rule has an AST.
	 *
	 * @param cycles left-recursion cycles to report
	 * @return the start token of the first rule in {@code cycles}, or {@code null} when no rule has an AST
	 */
	protected static Token getStartTokenOfFirstRule(Collection<? extends Collection<Rule>> cycles) {
	    if (cycles == null) {
	        return null;
	    }

	    for (Collection<Rule> collection : cycles) {
	        if (collection == null) {
	            return null;
	        }

	        for (Rule rule : collection) {
	            if (rule.ast != null) {
	                return rule.ast.getToken();
	            }
	        }
	    }
		return null;
	}
}
