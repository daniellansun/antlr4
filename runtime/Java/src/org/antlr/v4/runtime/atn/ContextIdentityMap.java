/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.BitMixer;
import com.carrotsearch.hppc.ObjectObjectIdentityHashMap;

/**
 * Package-private identity map for {@link PredictionContext} DAG traversals
 * ({@link ArrayPredictionContext#appendContext}, {@link PredictionContext#getCachedContextInternal},
 * {@link ATNConfigSet#optimizeConfigs}).
 *
 * <p>PERF: Overrides {@link #hashKey} to mix the precomputed immutable
 * {@link PredictionContext#hashCode()} instead of calling
 * {@link System#identityHashCode}, avoiding identity-hash header-word
 * computation and lock-word inflation on freshly allocated contexts. Keeps
 * {@link #clear()} O(1) when empty. Never exposed in any public or protected
 * API.</p>
 */
final class ContextIdentityMap extends ObjectObjectIdentityHashMap<PredictionContext, PredictionContext> {

	ContextIdentityMap(int expectedElements) {
		super(expectedElements);
	}

	@Override
	public int hashKey(PredictionContext key) {
		return BitMixer.mixPhi(key.hashCode());
	}

	@Override
	public void clear() {
		if (isEmpty()) {
			return;
		}
		super.clear();
	}
}
