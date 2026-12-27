/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

/**
 * A boolean test of one argument.
 *
 * @author Sam Harwell
 * @param <T> the argument type
 */
public interface Predicate<T> {

	/**
	 * Tests {@code arg}.
	 *
	 * @param arg the value to test
	 * @return {@code true} when {@code arg} satisfies this predicate
	 */
	boolean eval(T arg);

}
