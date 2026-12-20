/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

/**
 *
 * @author Sam Harwell
 */
public class IntegerStack extends IntegerList {

	public IntegerStack() {
	}

	public IntegerStack(int capacity) {
		super(capacity);
	}

	public IntegerStack(@NotNull IntegerStack list) {
		super(list);
	}

	public final void push(int value) {
		add(value);
	}

	public final int pop() {
		return removeLast();
	}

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
