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
 * {@link TerminalNodeImpl} objects whenever a rule context receives its first
 * raw terminal child (either as the first child or by converting an existing
 * plain {@link SmallChildList} after earlier rule children).</p>
 *
 * <p><strong>Observable identity invariant:</strong> On first observation via
 * {@link #get(int)}, {@link #getOrNull(int)}, {@link #toArray()}, or typed
 * {@link ParserRuleContext} accessors, a raw {@link Token} slot is replaced in
 * place by {@code new TerminalNodeImpl(token, owner)} (without bumping
 * {@code modCount}) so repeated accesses always return the identical
 * {@link TerminalNodeImpl} instance with {@code node.getParent() == owner}.
 * Detached nodes returned from {@link #set(int, ParseTree)} or
 * {@link #remove(int)} are materialized with a {@code null} parent.</p>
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

	LazyTerminalChildList(ParserRuleContext owner, SmallChildList existing, Token token) {
		super(existing, token);
		this.owner = owner;
	}

	static LazyTerminalChildList of(ParserRuleContext owner, Token firstToken) {
		return new LazyTerminalChildList(owner, firstToken);
	}

	static LazyTerminalChildList fromSmall(ParserRuleContext owner, SmallChildList existing, Token token) {
		return new LazyTerminalChildList(owner, existing, token);
	}

	@Override
	ParseTree getOrNull(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) {
			return null;
		}
		Object raw = rawGet(index, s);
		if (raw instanceof ParserRuleContext) {
			return (ParserRuleContext) raw;
		}
		return materializeOrResolveSlot(raw, index, s);
	}

	@Override
	public ParseTree get(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) {
			throw oob(index);
		}
		Object raw = rawGet(index, s);
		if (raw instanceof ParserRuleContext) {
			return (ParserRuleContext) raw;
		}
		return materializeOrResolveSlot(raw, index, s);
	}

	private ParseTree materializeOrResolveSlot(Object raw, int index, int s) {
		if (raw != null && raw.getClass() == CommonToken.class) {
			TerminalNodeImpl node = new TerminalNodeImpl((CommonToken) raw, owner);
			if (index == 0) {
				first = node;
			}
			else if (s == 2) {
				tail = node;
			}
			else {
				((Object[]) tail)[index - 1] = node;
			}
			return node;
		}
		if (raw instanceof Token) {
			return materializeAt(index, s, (Token) raw);
		}
		return (ParseTree) raw;
	}

	/** Eagerly materializes every raw {@link Token} slot in place without bumping {@code modCount}. */
	void materializeAllSlots() {
		int s = sizeAndMod & SIZE_MASK;
		if (s == 0) {
			return;
		}
		Object f = first;
		if (f instanceof Token) {
			first = new TerminalNodeImpl((Token) f, owner);
		}
		if (s == 1) {
			return;
		}
		if (s == 2) {
			Object t = tail;
			if (t instanceof Token) {
				tail = new TerminalNodeImpl((Token) t, owner);
			}
			return;
		}
		Object[] arr = (Object[]) tail;
		for (int i = 0, n = s - 1; i < n; i++) {
			Object elem = arr[i];
			if (elem instanceof Token) {
				arr[i] = new TerminalNodeImpl((Token) elem, owner);
			}
		}
	}

	@Override
	ParseTree materializeAt(int index, int size, Token raw) {
		TerminalNodeImpl node = new TerminalNodeImpl(raw, owner);
		rawSet(index, size, node);
		return node;
	}

	@Override
	ParseTree materializeRaw(Token raw) {
		return new TerminalNodeImpl(raw);
	}
}
