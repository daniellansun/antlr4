/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.CodePointTransitions;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RangeAST;
import org.antlr.v4.unicode.UnicodeBinaryReader;

import java.util.List;

/**
 * Deterministic Unicode 16.0 case-folding, ATN transition construction, and
 * interval-overlap helper for {@code options { caseInsensitive = true; }}
 * lexer ATN construction.
 *
 * <p>Uses a unified 3-tier strategy:</p>
 * <ol>
 * <li><b>Tier 0 (universal shortcut):</b> {@code [0..MAX_CODE_POINT]} returns
 * immediately in O(1) without loading any table.</li>
 * <li><b>Tier 1 (pure ASCII, {@code to <= 0x7F}):</b> intersects with
 * {@code ['A'..'Z']} and {@code ['a'..'z']} in O(1) without loading any table
 * (provably exact because Unicode 16.0 has zero ASCII-to-non-ASCII case
 * mappings).</li>
 * <li><b>Tier 2 (unified non-ASCII):</b> binary-searches the compact ICU 77.1
 * constant-delta run tables lazily loaded from Section 2 of
 * {@code /org/antlr/v4/unicode/unicodedata.bin}, guaranteeing identical ATNs
 * across OpenJDK 8, 17, 21, and 25 without touching Section 1 property
 * tables.</li>
 * </ol>
 */
final class CaseInsensitiveRangeFolder {
	/**
	 * Longest consecutive cased code-point run in Unicode 16.0 is 166 code points
	 * (U+048A..U+052F); scanning at most 167 interior steps guarantees finding an
	 * uncased character in any wider range while bounding worst-case latency.
	 */
	private static final int MAX_INTERIOR_SCAN_STEPS = 167;
	private static final int MAX_REPORTED_UNIMPLIED_CHARS = 32;

	private CaseInsensitiveRangeFolder() {
	}

	private static final class RunTables {
		/**
		 * Instance of this run tables.
		 */
		static final RunTables INSTANCE = load();

		/**
		 * Lower starts of this run tables.
		 */
		final int[] lowerStarts;
		/**
		 * Lower ends of this run tables.
		 */
		final int[] lowerEnds;
		/**
		 * Lower deltas of this run tables.
		 */
		final int[] lowerDeltas;
		/**
		 * Upper starts of this run tables.
		 */
		final int[] upperStarts;
		/**
		 * Upper ends of this run tables.
		 */
		final int[] upperEnds;
		/**
		 * Upper deltas of this run tables.
		 */
		final int[] upperDeltas;

		private RunTables(int[] lowerStarts, int[] lowerEnds, int[] lowerDeltas,
						  int[] upperStarts, int[] upperEnds, int[] upperDeltas)
		{
			this.lowerStarts = lowerStarts;
			this.lowerEnds = lowerEnds;
			this.lowerDeltas = lowerDeltas;
			this.upperStarts = upperStarts;
			this.upperEnds = upperEnds;
			this.upperDeltas = upperDeltas;
		}

		private static RunTables load() {
			byte[] section = UnicodeBinaryReader.loadSection(UnicodeBinaryReader.SECTION_CASE_FOLD_RUNS);
			int[] cursor = new int[] { 0 };
			int limit = section.length;
			int[][] lower = decodeRuns(section, cursor, limit);
			int[][] upper = decodeRuns(section, cursor, limit);
			if (cursor[0] != limit) {
				throw new IllegalStateException(
					"Trailing bytes in unicodedata.bin case-fold section: expected " + limit + ", got " + cursor[0]);
			}
			return new RunTables(lower[0], lower[1], lower[2], upper[0], upper[1], upper[2]);
		}

		private static int[][] decodeRuns(byte[] buf, int[] cursor, int limit) {
			int count = UnicodeBinaryReader.readVarint(buf, cursor, limit);
			int[] starts = new int[count];
			int[] ends = new int[count];
			int[] deltas = new int[count];
			int prevEnd = 0;
			for (int i = 0; i < count; i++) {
				int deltaStart = UnicodeBinaryReader.readVarint(buf, cursor, limit);
				int span = UnicodeBinaryReader.readVarint(buf, cursor, limit);
				int zigzag = UnicodeBinaryReader.readVarint(buf, cursor, limit);
				int start = (i == 0) ? deltaStart : (prevEnd + deltaStart);
				int end = start + span;
				int delta = (zigzag >>> 1) ^ -(zigzag & 1);
				starts[i] = start;
				ends[i] = end;
				deltas[i] = delta;
				prevEnd = end;
			}
			return new int[][] { starts, ends, deltas };
		}
	}

	/**
	 * Adds {@code [from..to]} and all Unicode 16.0 {@code toLowerCase}/{@code toUpperCase}
	 * counterparts of code points in {@code [from..to]} into {@code out}.
	 *
	 * @param from start of an interval, or the dependency-graph source
	 * @param to the {@code int} value
	 * @param out the out
	 */
	static void foldRange(int from, int to, IntervalSet out) {
		if (from > to) {
			return;
		}
		// Tier 0: universal range shortcut.
		if (from <= 0 && to >= Character.MAX_CODE_POINT) {
			out.add(from, to);
			return;
		}
		out.add(from, to);
		// Tier 1: pure ASCII or permanently uncased surrogates/PUA fast path (zero table load).
		if (to <= 0x7F) {
			foldAsciiRange(from, to, out);
			return;
		}
		if (from >= 0xD800 && to <= 0xF8FF) {
			return;
		}
		// Tier 2: unified ICU 77.1 run-table binary search.
		RunTables tables = RunTables.INSTANCE;
		foldRuns(from, to, tables.lowerStarts, tables.lowerEnds, tables.lowerDeltas, out);
		foldRuns(from, to, tables.upperStarts, tables.upperEnds, tables.upperDeltas, out);
	}

	/**
	 * Adds {@code cp} and its Unicode 16.0 {@code toLowerCase}/{@code toUpperCase}
	 * counterparts into {@code out}.
	 *
	 * @param cp the {@code int} value
	 * @param out the out
	 */
	static void foldCodePoint(int cp, IntervalSet out) {
		out.add(cp);
		int lower = toLower(cp);
		if (lower != cp) {
			out.add(lower);
		}
		int upper = toUpper(cp);
		if (upper != cp) {
			out.add(upper);
		}
	}

	/**
	 * Returns lower for this case insensitive range folder.
	 *
	 * @param cp the {@code int} value
	 * @return lower for this case insensitive range folder
	 */
	static int toLower(int cp) {
		if (cp <= 0x7F) {
			return (cp >= 'A' && cp <= 'Z') ? (cp + 32) : cp;
		}
		if (cp >= 0xD800 && cp <= 0xF8FF) {
			return cp;
		}
		RunTables tables = RunTables.INSTANCE;
		return mapSingle(cp, tables.lowerStarts, tables.lowerEnds, tables.lowerDeltas);
	}

	/**
	 * Returns upper for this case insensitive range folder.
	 *
	 * @param cp the {@code int} value
	 * @return upper for this case insensitive range folder
	 */
	static int toUpper(int cp) {
		if (cp <= 0x7F) {
			return (cp >= 'a' && cp <= 'z') ? (cp - 32) : cp;
		}
		if (cp >= 0xD800 && cp <= 0xF8FF) {
			return cp;
		}
		RunTables tables = RunTables.INSTANCE;
		return mapSingle(cp, tables.upperStarts, tables.upperEnds, tables.upperDeltas);
	}

	/**
	 * Returns a non-empty string of uncased interior characters when {@code [from..to]}
	 * mixes pure-lowercase and pure-uppercase endpoints and spans uncased interior
	 * code points (such as {@code [A-z]} spanning {@code [\]^_`}); returns {@code null}
	 * otherwise (including pure-cased mixed ranges such as Cyrillic {@code [А-я]} or
	 * Deseret, and titlecase/uncased endpoints such as {@code ǅ} or {@code ß}).
	 *
	 * @param from start of an interval, or the dependency-graph source
	 * @param to the {@code int} value
	 * @return a non-empty string of uncased interior characters when {@code [from..to]} mixes pure-lowercase and pure-uppercase endpoints and spans uncased interior code p...
	 */
	static String findUnimpliedCharacters(int from, int to) {
		if (from >= to) {
			return null;
		}
		int fromCase = classifyPureCase(from);
		if (fromCase == 0) {
			return null;
		}
		int toCase = classifyPureCase(to);
		if (toCase == 0 || fromCase == toCase) {
			return null;
		}
		int scanLimit = (to <= 0x7F) ? (to - 1) : Math.min(to - 1, from + MAX_INTERIOR_SCAN_STEPS);
		StringBuilder unimplied = new StringBuilder();
		int collected = 0;
		boolean truncated = false;
		for (int cp = from + 1; cp <= scanLimit; cp++) {
			if (!isCased(cp)) {
				if (to > 0x7F && collected >= MAX_REPORTED_UNIMPLIED_CHARS) {
					truncated = true;
					break;
				}
				unimplied.appendCodePoint(cp);
				collected++;
			}
		}
		if (unimplied.length() == 0) {
			return null;
		}
		if (truncated) {
			unimplied.append("...");
		}
		return unimplied.toString();
	}

	/**
	 * Returns the lowest code point in {@code [a..b]} already present in {@code set},
	 * or {@code -1} if {@code set} does not intersect {@code [a..b]}. Runs in
	 * {@code O(log I)} over {@code set.getIntervals()}.
	 *
	 * @param set the set
	 * @param a the {@code int} value
	 * @param b the {@code int} value
	 * @return the lowest code point in {@code [a..b]} already present in {@code set}, or {@code -1} if {@code set} does not intersect {@code [a..b]}
	 */
	static int firstOverlapCodePoint(IntervalSet set, int a, int b) {
		if (a > b || set == null || set.isNil()) {
			return -1;
		}
		List<Interval> intervals = set.getIntervals();
		int lo = 0;
		int hi = intervals.size() - 1;
		int firstCandidate = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			Interval iv = intervals.get(mid);
			if (iv.b >= a) {
				firstCandidate = mid;
				hi = mid - 1;
			}
			else {
				lo = mid + 1;
			}
		}
		if (firstCandidate < 0) {
			return -1;
		}
		Interval iv = intervals.get(firstCandidate);
		return iv.a <= b ? Math.max(a, iv.a) : -1;
	}

	/**
	 * Returns whether interval overlap is present.
	 *
	 * @param set the set
	 * @param a the {@code int} value
	 * @param b the {@code int} value
	 * @return {@code true} when interval overlap is present
	 */
	static boolean hasIntervalOverlap(IntervalSet set, int a, int b) {
		return firstOverlapCodePoint(set, a, b) >= 0;
	}

	private static void foldAsciiRange(int from, int to, IntervalSet out) {
		int upLo = Math.max(from, 'A');
		int upHi = Math.min(to, 'Z');
		if (upLo <= upHi) {
			out.add(upLo + 32, upHi + 32);
		}
		int lowLo = Math.max(from, 'a');
		int lowHi = Math.min(to, 'z');
		if (lowLo <= lowHi) {
			out.add(lowLo - 32, lowHi - 32);
		}
	}

	private static void foldRuns(int from, int to, int[] starts, int[] ends, int[] deltas, IntervalSet out) {
		int idx = findFirstRunEndingAtOrAfter(ends, from);
		for (int i = idx; i < starts.length && starts[i] <= to; i++) {
			int lo = Math.max(from, starts[i]);
			int hi = Math.min(to, ends[i]);
			int delta = deltas[i];
			out.add(lo + delta, hi + delta);
		}
	}

	private static int mapSingle(int cp, int[] starts, int[] ends, int[] deltas) {
		int idx = findFirstRunEndingAtOrAfter(ends, cp);
		if (idx < starts.length && starts[idx] <= cp) {
			return cp + deltas[idx];
		}
		return cp;
	}

	private static int findFirstRunEndingAtOrAfter(int[] ends, int target) {
		int lo = 0;
		int hi = ends.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (ends[mid] < target) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	/**
	 * Returns {@code 1} for pure lowercase ({@code toUpper != cp && toLower == cp}),
	 * {@code 2} for pure uppercase ({@code toLower != cp && toUpper == cp}), and
	 * {@code 0} for uncased or titlecase characters.
	 *
	 * @param cp the {@code int} value
	 * @return {@code 1} for pure lowercase ({@code toUpper != cp && toLower == cp}), {@code 2} for pure uppercase ({@code toLower != cp && toUpper == cp}), and {@code 0} f...
	 */
	private static int classifyPureCase(int cp) {
		int lo = toLower(cp);
		int up = toUpper(cp);
		if (up != cp && lo == cp) {
			return 1;
		}
		if (lo != cp && up == cp) {
			return 2;
		}
		return 0;
	}

	private static boolean isCased(int cp) {
		return toLower(cp) != cp || toUpper(cp) != cp;
	}

	/**
	 * Creates set or range transition.
	 *
	 * @param target state whose lookahead is computed
	 * @param set the set
	 * @return the resulting {@code Transition}
	 */
	static Transition createSetOrRangeTransition(ATNState target, IntervalSet set) {
		if (set.getIntervals().size() == 1) {
			Interval interval = set.getIntervals().get(0);
			return CodePointTransitions.createWithCodePointRange(target, interval.a, interval.b);
		}
		return new SetTransition(target, set);
	}

	/**
	 * Creates case insensitive code point transition.
	 *
	 * @param target state whose lookahead is computed
	 * @param codePoint Unicode code point, or an unused value when the escape is not a code point
	 * @return the resulting {@code Transition}
	 */
	static Transition createCaseInsensitiveCodePointTransition(ATNState target, int codePoint) {
		int lower = toLower(codePoint);
		int upper = toUpper(codePoint);
		if (lower == codePoint && upper == codePoint) {
			return CodePointTransitions.createWithCodePoint(target, codePoint);
		}
		IntervalSet set = new IntervalSet();
		set.add(codePoint);
		if (lower != codePoint) {
			set.add(lower);
		}
		if (upper != codePoint) {
			set.add(upper);
		}
		return createSetOrRangeTransition(target, set);
	}

	/**
	 * Adds the case-folded form of the inclusive range {@code a} through {@code b} to {@code set}.
	 *
	 * @param set the set
	 * @param a the {@code int} value
	 * @param b the {@code int} value
	 * @return {@code true} when that folded set already overlapped {@code set}
	 */
	static boolean addFoldedRangeCheckingOverlap(IntervalSet set, int a, int b) {
		IntervalSet folded = new IntervalSet();
		foldRange(a, b, folded);
		boolean collided = set.intersects(folded);
		set.addAll(folded);
		return collided;
	}

	/**
	 * Adds {@code cp} and its simple case folds to {@code set}.
	 *
	 * @param set the set
	 * @param cp the {@code int} value
	 * @return {@code true} when {@code cp} or a fold was already in {@code set}
	 */
	static boolean addFoldedCodePointCheckingOverlap(IntervalSet set, int cp) {
		int lower = toLower(cp);
		int upper = toUpper(cp);
		boolean collided = set.contains(cp)
			|| (lower != cp && set.contains(lower))
			|| (upper != cp && set.contains(upper));
		set.add(cp);
		if (lower != cp) {
			set.add(lower);
		}
		if (upper != cp) {
			set.add(upper);
		}
		return collided;
	}

	/**
	 * Formats set collision text.
	 *
	 * @param ast grammar AST to convert or walk
	 * @return the resulting {@code String}
	 */
	static String formatSetCollisionText(GrammarAST ast) {
		if (ast.getChildren() == null) {
			return ast.getText();
		}
		StringBuilder sb = new StringBuilder();
		for (Object child : ast.getChildren()) {
			if (child instanceof RangeAST) {
				sb.append(((RangeAST) child).getChild(0).getText());
				sb.append("..");
				sb.append(((RangeAST) child).getChild(1).getText());
			}
			else {
				sb.append(((GrammarAST) child).getText());
			}
			sb.append(" | ");
		}
		sb.replace(sb.length() - 3, sb.length(), "");
		return sb.toString();
	}
}
