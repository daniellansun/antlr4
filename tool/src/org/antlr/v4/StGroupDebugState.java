/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.stringtemplate.v4.STGroup;

/**
 * Package-private cold class-loading wall isolating {@link STGroup} debug-flag
 * access so standalone CLI runs launched via {@link Tool#main(String[])} never
 * load {@code org.stringtemplate.v4.*} when ST4 inspection flags are inactive.
 */
final class StGroupDebugState {
	private StGroupDebugState() {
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
