/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

/**
 * Package-private {@link SmallChildList} specialization that stores matched
 * terminal leaves as raw {@link Token} references and materializes
 * {@link TerminalNodeImpl} wrappers lazily on first observation (deforestation
 * of uninspected parse-tree leaves).
 *
 * <p>Base {@link SmallChildList} stays at 24 bytes for rule-only parents that
 * hold exclusively {@link ParserRuleContext} children, while
 * {@link LazyTerminalChildList} (32 bytes under CompressedOops) replaces a
 * 24-byte {@link SmallChildList} plus one or more 24-byte
 * {@link TerminalNodeImpl} objects whenever a rule context receives a raw
 * terminal child first (saving 16 bytes on a single-token leaf and 24 bytes
 * per additional terminal child).</p>
 *
 * <p><strong>Observable identity invariant:</strong> On first observation via
 * {@link #get(int)}, {@link #getOrNull(int)}, {@link #toArray()}, or typed
 * {@link ParserRuleContext} accessors, a raw {@link Token} slot is replaced in
 * place by {@code new TerminalNodeImpl(token, owner)} so repeated accesses
 * always return the identical {@link TerminalNodeImpl} instance with
 * {@code node.getParent() == owner}.</p>
 */
final class LazyTerminalChildList extends SmallChildList {
	private final ParserRuleContext owner;

	LazyTerminalChildList(ParserRuleContext owner) {
		this.owner = owner;
	}

	LazyTerminalChildList(ParserRuleContext owner, Token firstToken) {
		super(firstToken);
		this.owner = owner;
	}

	@Override
	ParseTree materializeAt(int index, int size, Token raw) {
		TerminalNodeImpl node = new TerminalNodeImpl(raw, owner);
		rawSet(index, size, node);
		return node;
	}

	@Override
	ParseTree materializeRaw(Token raw) {
		return new TerminalNodeImpl(raw, owner);
	}
}
