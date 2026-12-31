/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.gui.STViz;

/**
 * Isolated AWT/Swing {@link STViz} bridge ({@code NG0}) loaded reflectively
 * only when {@code -XdbgST} is passed, keeping {@code java.awt} and
 * {@code javax.swing} out of headless GraalVM Native Image reachability graphs.
 */
final class StVizBridge {

	private StVizBridge() {
	}

	/**
	 * Opens {@link STViz} for {@code template} and optionally blocks until closed.
	 *
	 * @param template rendered StringTemplate instance to inspect
	 * @param waitForClose whether to block until the inspector window closes
	 * @param errMgr error manager for reporting interruption failures
	 */
	public static void inspect(ST template, boolean waitForClose, ErrorManager errMgr) {
		STViz viz = template.inspect();
		if (waitForClose) {
			try {
				viz.waitForClose();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				errMgr.toolError(ErrorType.INTERNAL_ERROR, ex);
			}
		}
	}
}
