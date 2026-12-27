/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

/**
 * A stack of primitive {@code int} values backed by {@link IntegerList}.
 *
 * @author Sam Harwell
 */
public class IntegerStack extends IntegerList {

	/**
	 * Creates an empty stack.
	 */
	public IntegerStack() {
	}

	/**
	 * Creates an empty stack with room for {@code capacity} values.
	 *
	 * @param capacity initial capacity passed to {@link IntegerList}
	 * @throws IllegalArgumentException when {@code capacity} is negative
	 */
	public IntegerStack(int capacity) {
		super(capacity);
	}

	/**
	 * Creates a stack containing the values of {@code list}.
	 *
	 * @param list stack to copy
	 */
	public IntegerStack(@NotNull IntegerStack list) {
		super(list);
	}

	/**
	 * Pushes {@code value} onto this stack.
	 *
	 * @param value value to push
	 */
	public final void push(int value) {
		add(value);
	}

	/**
	 * Removes and returns the value most recently pushed.
	 *
	 * @return the removed value
	 */
	public final int pop() {
		return removeLast();
	}

	/**
	 * Returns the value most recently pushed, without removing it.
	 *
	 * @return the top value
	 */
	public final int peek() {
		return getLast();
	}

	/**
	 * Returns the top value of this stack, or {@code defaultValue} if empty,
	 * without throwing or allocating ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param defaultValue value returned when this stack is empty
	 * @return top stack element, or {@code defaultValue} if empty
	 * @since 4.13.2.24
	 */
	public final int peekOrDefault(int defaultValue) {
		return getLastOrDefault(defaultValue);
	}

}
