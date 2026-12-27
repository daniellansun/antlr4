/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.Tool;
import org.stringtemplate.v4.ST;

/** Default {@link ANTLRToolListener} reporting tool messages to stdout/stderr. */
public class DefaultToolListener implements ANTLRToolListener {
	/**
	 * Tool whose message format and streams this listener uses.
	 */
	public Tool tool;

	/**
	 * Creates a listener that prints through {@code tool}'s error manager.
	 *
	 * @param tool tool that owns this run
	 */
	public DefaultToolListener(Tool tool) { this.tool = tool; }

	/**
	 * Prints {@code msg} to standard output, flattened to one line when the format requires it.
	 *
	 * @param msg message text
	 */
	@Override
	public void info(String msg) {
		if (tool.errMgr.formatWantsSingleLineMessage()) {
			msg = msg.replace('\n', ' ');
		}
		System.out.println(msg);
	}

	/**
	 * Renders {@code msg} and prints it to standard error.
	 *
	 * @param msg message text
	 */
	@Override
	public void error(ANTLRMessage msg) {
		ST msgST = tool.errMgr.getMessageTemplate(msg);
		String outputMsg = msgST.render();
		if (tool.errMgr.formatWantsSingleLineMessage()) {
			outputMsg = outputMsg.replace('\n', ' ');
		}
		System.err.println(outputMsg);
	}

	/**
	 * Renders {@code msg} and prints it to standard error.
	 *
	 * @param msg message text
	 */
	@Override
	public void warning(ANTLRMessage msg) {
		ST msgST = tool.errMgr.getMessageTemplate(msg);
		String outputMsg = msgST.render();
		if (tool.errMgr.formatWantsSingleLineMessage()) {
			outputMsg = outputMsg.replace('\n', ' ');
		}
		System.err.println(outputMsg);
	}
}
