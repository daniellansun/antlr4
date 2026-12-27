/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

/**
 * A function of one argument.
 *
 * @author Sam Harwell
 * @param <T1> the argument type
 * @param <Result> the type returned by {@link #eval(Object)}
 */
public interface Func1<T1, Result> {

	/**
	 * Evaluates this function on {@code arg1}.
	 *
	 * @param arg1 the argument
	 * @return the function result
	 */
	Result eval(T1 arg1);

}
