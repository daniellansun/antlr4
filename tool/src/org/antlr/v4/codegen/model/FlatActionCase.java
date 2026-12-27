/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;

/**
 * Single case entry for flat dense {@code switch (actionIndex)} dispatch in
 * generated {@code Lexer.action(RuleContext, int, int)}.
 */
public class FlatActionCase extends OutputModelObject {
	/**
	 * Global lexer action index used as the {@code case} label.
	 */
	public final int index;
	/**
	 * Action rendered as the body of this case.
	 */
	@ModelElement public final Action action;
	/**
	 * {@code true} when compact alt blocks are enabled and every chunk is
	 * a single-line {@link org.antlr.v4.codegen.model.chunk.ActionText} without a comment.
	 */
	public final boolean singleLine;

	/**
	 * Stores the action index and action, and records whether the action
	 * is safe to render on one line.
	 *
	 * @param factory output-model factory building this case
	 * @param index global lexer action index
	 * @param action action rendered for this case
	 */
	public FlatActionCase(OutputModelFactory factory, int index, Action action) {
		super(factory);
		this.index = index;
		this.action = action;
		this.singleLine = factory.getTarget().supportsCompactAltBlocks() && isSafeSingleLine(action);
	}

	private static boolean isSafeSingleLine(Action action) {
		if (action == null || action.chunks == null || action.chunks.isEmpty()) {
			return false;
		}
		for (ActionChunk chunk : action.chunks) {
			if (!(chunk instanceof ActionText)) {
				return false;
			}
			String text = ((ActionText) chunk).text;
			if (text == null || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0 || text.indexOf("//") >= 0) {
				return false;
			}
		}
		return true;
	}
}
