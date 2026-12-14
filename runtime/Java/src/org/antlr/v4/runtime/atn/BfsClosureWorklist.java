/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Retained double-buffered BFS wave worklist for {@link EpsilonClosure}
 * under {@code !collectPredicates}.
 *
 * <p>Package-private; never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class BfsClosureWorklist {
	@Nullable
	private ATNConfigSet bufferA;
	@Nullable
	private ATNConfigSet bufferB;

	@NotNull
	ATNConfigSet prepareFirstNext(int hint) {
		if (bufferA == null) {
			bufferA = new ATNConfigSet(hint);
		}
		else {
			bufferA.clear();
		}
		return bufferA;
	}

	@NotNull
	ATNConfigSet swapNext(boolean currentNextIsBufferA, int hint) {
		if (currentNextIsBufferA) {
			if (bufferB == null) {
				bufferB = new ATNConfigSet(hint);
			}
			else {
				bufferB.clear();
			}
			return bufferB;
		}
		bufferA.clear();
		return bufferA;
	}

	void clearBuffers() {
		if (bufferA != null) {
			bufferA.clear();
		}
		if (bufferB != null) {
			bufferB.clear();
		}
	}

	boolean isOversized(int maxCap) {
		return (bufferA != null && bufferA.isOversized(maxCap))
			|| (bufferB != null && bufferB.isOversized(maxCap));
	}

	boolean hasIntermediateBuffers() {
		return bufferA != null;
	}

	@Nullable
	ATNConfigSet retainedBufferA() {
		return bufferA;
	}

	@Nullable
	ATNConfigSet retainedBufferB() {
		return bufferB;
	}

	boolean isRetainedBufferAEmpty() {
		return bufferA == null || bufferA.isEmpty();
	}
}
