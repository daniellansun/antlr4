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
	public final int index;
	@ModelElement public final Action action;
	public final boolean singleLine;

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
