/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Memoizes serialized ATN data per {@link Grammar} so repeated serialization
 * during a single compilation (for example, {@code .interp} generation followed
 * by {@link org.antlr.v4.codegen.model.SerializedATN} code generation) runs
 * {@link ATNSerializer} only once.
 *
 * <p>Entries are weakly keyed by {@link Grammar} instance so compiled grammars
 * remain eligible for garbage collection. Every lookup validates ATN identity,
 * structural counts, and rule-name equality before returning a defensive copy.
 * Callers that mutate transitions or state flags in place without replacing
 * {@code g.atn} should invoke {@link #invalidate(Grammar)}.</p>
 *
 * @since 4.13.2.24
 */
public final class ATNSerializationCache {
	private static final Map<Grammar, CacheEntry> CACHE = new WeakHashMap<Grammar, CacheEntry>();

	private ATNSerializationCache() {
	}

	/**
	 * Removes any cached serialized ATN entry associated with {@code g}.
	 *
	 * @param g the grammar whose cache entry should be evicted, or {@code null}
	 */
	public static void invalidate(@Nullable Grammar g) {
		if (g != null) {
			synchronized (CACHE) {
				CACHE.remove(g);
			}
		}
	}

	/**
	 * Returns a defensive copy of the serialized ATN for {@code atn} and
	 * {@code ruleNames}, memoizing the result when {@code g != null && g.atn == atn}.
	 *
	 * @param g the owning grammar, or {@code null} to bypass caching
	 * @param atn the ATN to serialize
	 * @param ruleNames the rule names passed to {@link ATNSerializer}
	 * @return a fresh {@link IntegerList} containing the serialized ATN
	 */
	@NotNull
	public static IntegerList getSerialized(@Nullable Grammar g,
											@NotNull ATN atn,
											@Nullable List<String> ruleNames) {
		if (g == null || g.atn != atn) {
			return ATNSerializer.getSerialized(atn, ruleNames);
		}
		return new IntegerList(getOrCompute(g, atn, ruleNames));
	}

	/**
	 * Returns a fresh {@code int[]} containing the serialized ATN for
	 * {@code atn} and {@code ruleNames}, memoizing the result when
	 * {@code g != null && g.atn == atn}.
	 *
	 * @param g the owning grammar, or {@code null} to bypass caching
	 * @param atn the ATN to serialize
	 * @param ruleNames the rule names passed to {@link ATNSerializer}
	 * @return a fresh {@code int[]} containing the serialized ATN
	 */
	@NotNull
	public static int[] getSerializedArray(@Nullable Grammar g,
										   @NotNull ATN atn,
										   @Nullable List<String> ruleNames) {
		return getOrCompute(g, atn, ruleNames).toArray();
	}

	@NotNull
	private static IntegerList getOrCompute(@Nullable Grammar g,
											@NotNull ATN atn,
											@Nullable List<String> ruleNames) {
		if (g == null || g.atn != atn) {
			return ATNSerializer.getSerialized(atn, ruleNames);
		}

		int stateCount = atn.states.size();
		int decisionCount = atn.decisionToState.size();
		int modeCount = atn.modeToStartState.size();
		int ruleCount = atn.ruleToStartState != null ? atn.ruleToStartState.length : -1;
		int lexerActionCount = atn.lexerActions != null ? atn.lexerActions.length : -1;

		synchronized (CACHE) {
			CacheEntry entry = CACHE.get(g);
			if (entry != null && entry.matches(atn, stateCount, decisionCount, modeCount, ruleCount, lexerActionCount, ruleNames)) {
				return entry.serialized;
			}
		}

		IntegerList serialized = ATNSerializer.getSerialized(atn, ruleNames);
		List<String> ruleNamesCopy = ruleNames != null ? new ArrayList<String>(ruleNames) : null;
		CacheEntry entry = new CacheEntry(
			atn, stateCount, decisionCount, modeCount, ruleCount, lexerActionCount, ruleNamesCopy, serialized);
		synchronized (CACHE) {
			CACHE.put(g, entry);
		}
		return serialized;
	}

	private static final class CacheEntry {
		final ATN atn;
		final int stateCount;
		final int decisionCount;
		final int modeCount;
		final int ruleCount;
		final int lexerActionCount;
		final List<String> ruleNames;
		final IntegerList serialized;

		CacheEntry(ATN atn,
				   int stateCount,
				   int decisionCount,
				   int modeCount,
				   int ruleCount,
				   int lexerActionCount,
				   List<String> ruleNames,
				   IntegerList serialized) {
			this.atn = atn;
			this.stateCount = stateCount;
			this.decisionCount = decisionCount;
			this.modeCount = modeCount;
			this.ruleCount = ruleCount;
			this.lexerActionCount = lexerActionCount;
			this.ruleNames = ruleNames;
			this.serialized = serialized;
		}

		boolean matches(ATN candidate,
						int candidateStates,
						int candidateDecisions,
						int candidateModes,
						int candidateRules,
						int candidateLexerActions,
						@Nullable List<String> candidateRuleNames) {
			if (this.atn != candidate
					|| this.stateCount != candidateStates
					|| this.decisionCount != candidateDecisions
					|| this.modeCount != candidateModes
					|| this.ruleCount != candidateRules
					|| this.lexerActionCount != candidateLexerActions) {
				return false;
			}
			return this.ruleNames == null
				? candidateRuleNames == null
				: this.ruleNames.equals(candidateRuleNames);
		}
	}
}
