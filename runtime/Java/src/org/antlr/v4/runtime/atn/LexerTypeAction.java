/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.Locale;

/**
 * Implements the {@code type} lexer action by calling {@link Lexer#setType}
 * with the assigned type.
 *
 * @author Sam Harwell
 * @since 4.2
 */
public class LexerTypeAction implements LexerAction {
	private final int type;

	/**
	 * Constructs a new {@code type} action with the specified token type value.
	 * @param type The type to assign to the token using {@link Lexer#setType}.
	 */
	public LexerTypeAction(int type) {
		this.type = type;
	}

	/**
	 * Gets the type to assign to a token created by the lexer.
	 * @return The type to assign to a token created by the lexer.
	 */
	public int getType() {
		return type;
	}

	/**
	 * {@inheritDoc}
	 * @return This method returns {@link LexerActionType#TYPE}.
	 */
	@Override
	public LexerActionType getActionType() {
		return LexerActionType.TYPE;
	}

	/**
	 * {@inheritDoc}
	 * @return This method returns {@code false}.
	 */
	@Override
	public boolean isPositionDependent() {
		return false;
	}

	/**
	 * {@inheritDoc}
	 *
	 * <p>This action is implemented by calling {@link Lexer#setType} with the
	 * value provided by {@link #getType}.</p>
	 *
	 * @param lexer lexer whose token type is set to {@link #getType()}
	 */
	@Override
	public void execute(@NotNull Lexer lexer) {
		lexer.setType(type);
	}

	/**
	 * Returns a MurmurHash of {@link LexerActionType#TYPE} and {@link #getType()}.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		hash = MurmurHash.update(hash, getActionType().ordinal());
		hash = MurmurHash.update(hash, type);
		return MurmurHash.finish(hash, 2);
	}

	/**
	 * Returns {@code true} when {@code obj} is a {@link LexerTypeAction} with
	 * the same token type.
	 *
	 * @param obj object to compare
	 * @return {@code true} when both actions assign the same type
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		else if (!(obj instanceof LexerTypeAction)) {
			return false;
		}

		return type == ((LexerTypeAction)obj).type;
	}

	/**
	 * Returns {@code type(n)}, where {@code n} is {@link #getType()}.
	 *
	 * @return the action text
	 */
	@Override
	public String toString() {
		return String.format(Locale.ROOT, "type(%d)", type);
	}
}
