/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Base class of epsilon transitions that carry a semantic predicate.
 * Subclasses do not match input symbols.
 *
 * @author Sam Harwell
 */
public abstract class AbstractPredicateTransition extends Transition {

	/**
	 * Creates a predicate transition aimed at {@code target}.
	 *
	 * @param target state reached when the predicate succeeds
	 */
	public AbstractPredicateTransition(ATNState target) {
		super(target);
	}

}
