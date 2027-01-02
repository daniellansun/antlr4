/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import java.util.Objects;

/**
 * Argument checks used by runtime utilities.
 *
 * @author Sam Harwell
 */
public final class Args {

	/**
	 * Throws when {@code value} is {@code null}.
	 *
	 * @param parameterName name included in the exception message
	 * @param value value that must not be {@code null}
	 * @throws NullPointerException if {@code value} is {@code null}
	 */
	public static void notNull(String parameterName, Object value) {
		if (value == null) {
			Objects.requireNonNull(value, parameterName + " cannot be null.");
		}
	}

	private Args() {
	}

}
