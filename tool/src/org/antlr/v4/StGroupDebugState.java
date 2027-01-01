/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.stringtemplate.v4.STGroup;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Package-private bridge isolating {@link STGroup} debug-flag access so
 * standalone CLI runs launched directly via {@link Tool#main(String[])} never
 * trigger {@code org.stringtemplate.v4.*} classloading when ST4 inspection is
 * inactive.
 */
final class StGroupDebugState {
	private static final AtomicBoolean FIRST_MAIN_ENTRY = new AtomicBoolean(false);

	private StGroupDebugState() {
	}

	/**
	 * Claims the one-shot direct JVM CLI entry optimization when invoked
	 * directly from {@link Tool#main(String[])} with no enclosing Java caller
	 * frame and neither ST inspector flag enabled.
	 *
	 * @param tool tool instance created in {@link Tool#main(String[])}
	 * @return {@code true} only when STGroup defaults are guaranteed unmodified
	 */
	static boolean tryClaimDirectCliMain(Tool tool) {
		if (tool == null || tool.launch_ST_inspector || tool.ST_inspector_wait_for_close) {
			return false;
		}
		if (!FIRST_MAIN_ENTRY.compareAndSet(false, true)) {
			return false;
		}
		return isDirectMainStack(new Throwable().getStackTrace());
	}

	static boolean isDirectMainStack(StackTraceElement[] trace) {
		return trace != null
			&& trace.length == 2
			&& Tool.class.getName().equals(trace[1].getClassName())
			&& "main".equals(trace[1].getMethodName());
	}

	static boolean isDebugEnabled() {
		return StGroupBridge.isDebugEnabled();
	}

	static void enableCreationTracking() {
		StGroupBridge.enableCreationTracking();
	}

	/**
	 * Isolated holder ensuring {@link STGroup} is not referenced in
	 * {@link StGroupDebugState}'s constant pool during CLI startup.
	 */
	private static final class StGroupBridge {
		static boolean isDebugEnabled() {
			return STGroup.trackCreationEvents || STGroup.verbose;
		}

		static void enableCreationTracking() {
			STGroup.trackCreationEvents = true;
		}
	}
}
