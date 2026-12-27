/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.Token;
import org.antlr.v4.runtime.misc.ParseCancellationException;

/**
 * Legacy exception historically thrown when parsing ANTLR v3 {@code tree grammar}
 * headers.
 *
 * @deprecated Retained solely for binary compatibility; {@code tree grammar} is
 * no longer lexed as a reserved keyword.
 */
@Deprecated
public class v3TreeGrammarException extends ParseCancellationException {
	private static final long serialVersionUID = -8383611621498312969L;

	/**
	 * Token where the legacy {@code tree grammar} header was recognized.
	 */
	public Token location;

	/**
	 * Records the token where a legacy {@code tree grammar} header was seen.
	 *
	 * @param location token that anchors the exception
	 */
	public v3TreeGrammarException(Token location) {
		this.location = location;
	}
}
