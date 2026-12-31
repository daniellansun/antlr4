/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Opt-in compiled or programmatic error-message catalog consulted by
 * {@link ResilientErrorStrategy} and {@link BoundedRepairErrorStrategy}
 * solely on syntax error paths.
 *
 * <p>Returning {@code null} falls back to the strategy's standard diagnostic
 * formatter.</p>
 *
 * @since 4.13.2.25
 */
public interface ErrorMessageCatalog {
	/**
	 * Formats a custom syntax error message for {@code ctx}, or returns
	 * {@code null} to fall back to the default diagnostic message.
	 *
	 * @param ctx immutable diagnostic context describing the error site
	 * @return formatted error message, or {@code null} for default formatting
	 */
	@Nullable
	String format(@NotNull ErrorMessageContext ctx);
}
