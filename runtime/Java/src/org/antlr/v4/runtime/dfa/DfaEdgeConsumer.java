/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Zero-boxing visitor for outgoing {@link DFAState} symbol transitions.
 *
 * @since 4.13.2.25
 */
public interface DfaEdgeConsumer {
	/**
	 * Receives one outgoing edge {@code (symbol -> target)}.
	 *
	 * @param symbol the transition input symbol
	 * @param target the non-null target {@link DFAState}
	 */
	void accept(int symbol, @NotNull DFAState target);
}
