/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Package-private cold utilities extracted from {@link ATNConfigSet}
 * (lexer-only shadowed-stop pruning, diagnostic formatting, and rare indexed
 * removal) so {@link ATNConfigSet} stays compact without altering hot
 * {@code add}/{@code addTransformed}/{@code equals}/{@code hashCode} bytecode
 * or JOL layout.
 */
final class ATNConfigSetColdSupport {

	private static final Comparator<ATNConfig> TO_STRING_COMPARATOR = new Comparator<ATNConfig>() {
		@Override
		public int compare(ATNConfig o1, ATNConfig o2) {
			int cmp = Integer.compare(o1.getAlt(), o2.getAlt());
			if (cmp != 0) {
				return cmp;
			}
			cmp = Integer.compare(o1.getState().stateNumber, o2.getState().stateNumber);
			if (cmp != 0) {
				return cmp;
			}
			return o1.getSemanticContext().toString().compareTo(o2.getSemanticContext().toString());
		}
	};

	private ATNConfigSetColdSupport() {
	}

	static void pruneShadowedLexerStops(@NotNull ATNConfigSet set) {
		set.ensureWritable();
		final int n = set.size;
		if (n < 2) {
			return;
		}
		final ATNConfig[] arr = set.elements;
		int firstStop = -1;
		int dropIdx = -1;
		for (int i = 0; i < n; i++) {
			ATNConfig c = arr[i];
			ATNState st = c.getState();
			if (st.stateType == ATNState.RULE_STOP
				&& c.getContext().isEmpty()
				&& st.noNonEpsilonOptimizedTransitions
				&& st.getNumberOfOptimizedTransitions() == 0) {
				if (firstStop < 0) {
					firstStop = i;
				}
				else {
					dropIdx = i;
					break;
				}
			}
		}
		if (dropIdx < 0) {
			return;
		}
		int write = dropIdx;
		for (int i = dropIdx + 1; i < n; i++) {
			ATNConfig c = arr[i];
			ATNState st = c.getState();
			if (st.stateType == ATNState.RULE_STOP
				&& c.getContext().isEmpty()
				&& st.noNonEpsilonOptimizedTransitions
				&& st.getNumberOfOptimizedTransitions() == 0) {
				continue;
			}
			arr[write++] = c;
		}
		for (int i = write; i < n; i++) {
			arr[i] = null;
		}
		set.size = write;
		set.mergedConfigs.clear();
		if (set.unmerged != null) {
			set.unmerged.clear();
		}
		int rebuiltUniqueAlt = ATN.INVALID_ALT_NUMBER;
		final boolean isBase = set.getClass() == ATNConfigSet.class;
		final ATNConfigSet customOwner = isBase ? null : set;
		for (int i = 0; i < write; i++) {
			ATNConfig c = arr[i];
			int alt = c.getAlt();
			if (i == 0) {
				rebuiltUniqueAlt = alt;
			}
			else if (rebuiltUniqueAlt != alt) {
				rebuiltUniqueAlt = ATN.INVALID_ALT_NUMBER;
			}
			int idx = isBase
				? set.mergedConfigs.indexOfStateAlt(c.getState().stateNumber, alt)
				: set.mergedConfigs.indexOfCustom(set.getKey(c), set);
			if (idx < 0) {
				set.mergedConfigs.indexInsert(idx, c, customOwner);
			}
			else {
				if (set.unmerged == null) {
					set.unmerged = new ArrayList<ATNConfig>();
				}
				set.unmerged.add(c);
			}
		}
		set.uniqueAlt = rebuiltUniqueAlt;
		set.invalidateHash();
	}

	@NotNull
	static String formatToString(@NotNull ATNConfigSet set, boolean showContext) {
		StringBuilder buf = new StringBuilder();
		ATNConfig[] sortedConfigs = Arrays.copyOf(set.elements, set.size);
		Arrays.sort(sortedConfigs, TO_STRING_COMPARATOR);

		buf.append("[");
		for (int i = 0; i < sortedConfigs.length; i++) {
			if (i > 0) {
				buf.append(", ");
			}
			buf.append(sortedConfigs[i].toString(null, true, showContext));
		}
		buf.append("]");

		if (set.hasSemanticContext()) {
			buf.append(",hasSemanticContext=").append(set.hasSemanticContext());
		}
		if (set.getUniqueAlt() != ATN.INVALID_ALT_NUMBER) {
			buf.append(",uniqueAlt=").append(set.getUniqueAlt());
		}
		ConflictInfo ci = set.getConflictInfo();
		if (ci != null) {
			buf.append(",conflictingAlts=").append(ci.getConflictedAlts());
			if (!ci.isExact()) {
				buf.append("*");
			}
		}
		if (set.getDipsIntoOuterContext()) {
			buf.append(",dipsIntoOuterContext");
		}
		return buf.toString();
	}

	static void removeAt(@NotNull ATNConfigSet set, int index) {
		set.ensureWritable();
		if (index < 0 || index >= set.size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + set.size);
		}
		final ATNConfig[] arr = set.elements;
		final ATNConfig config = arr[index];
		int numMoved = set.size - index - 1;
		if (numMoved > 0) {
			System.arraycopy(arr, index + 1, arr, index, numMoved);
		}
		arr[--set.size] = null;
		set.invalidateHash();
		final boolean isBase = set.getClass() == ATNConfigSet.class;
		final ATNConfigSet customOwner = isBase ? null : set;
		long key = set.getKey(config);
		int mapIndex = isBase
			? set.mergedConfigs.indexOfStateAlt(config.getState().stateNumber, config.getAlt())
			: set.mergedConfigs.indexOfCustom(key, set);
		if (mapIndex >= 0 && set.mergedConfigs.indexGet(mapIndex) == config) {
			if (set.unmerged != null) {
				for (int i = 0, n = set.unmerged.size(); i < n; i++) {
					ATNConfig candidate = set.unmerged.get(i);
					if (set.getKey(candidate) == key) {
						set.mergedConfigs.indexReplace(mapIndex, candidate);
						set.unmerged.remove(i);
						return;
					}
				}
			}
			set.mergedConfigs.indexRemove(mapIndex, customOwner);
		}
		else if (set.unmerged != null) {
			for (int i = 0, n = set.unmerged.size(); i < n; i++) {
				if (set.unmerged.get(i) == config) {
					set.unmerged.remove(i);
					return;
				}
			}
		}
	}
}
