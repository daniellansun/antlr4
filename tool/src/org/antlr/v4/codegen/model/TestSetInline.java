/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/** Output model expression testing the current lookahead token against an inlined lookahead set. */
public class TestSetInline extends SrcOp {
	/**
	 * Word size, in bits, used to split the set into inline bitsets.
	 */
	public int bitsetWordSize;
	/**
	 * Lookahead variable compared by the test. The constructors store {@code _la}.
	 */
	public String varName;
	/**
	 * Word-sized bitsets covering tokens that were not folded into {@link #ranges}.
	 */
	public Bitset[] bitsets;
	/**
	 * Contiguous user-token intervals folded into compact
	 * {@code (_la >= min && _la <= max)} comparisons when
	 * {@link Target#supportsCompactSwitchLowering()} is enabled.
	 *
	 * @since 4.13.2.25
	 */
	public Range[] ranges;
	/** Whether the active target supports compact multi-bit mask comparisons instead of single-value tests. */
	public final boolean compactBitmaskTests;
	/**
	 * Non-null when {@code HugeRuleOutliner} has deduplicated this expression
	 * into a {@code private static boolean <helperName>(int _la)} method.
	 *
	 * @since 4.13.2.25
	 */
	public String helperName;

	/**
	 * Splits {@code set} into bitsets and, when the target allows it, contiguous ranges.
	 *
	 * @param factory output-model factory building this test
	 * @param ast grammar node, or {@code null}
	 * @param set lookahead set to test
	 * @param wordSize inline bitset word size in bits
	 */
	public TestSetInline(OutputModelFactory factory, GrammarAST ast, IntervalSet set, int wordSize) {
		super(factory, ast);
		bitsetWordSize = wordSize;
		Target target = factory.getGenerator().getTarget();
		compactBitmaskTests = target.supportsCompactBitmaskTests();
		if (target.supportsCompactSwitchLowering() && set != null && !set.isNil()) {
			buildWithRangeFolding(factory, target, set, wordSize);
		}
		else {
			this.ranges = null;
			Bitset[] chosen = chooseBestBitsets(factory, set, wordSize);
			this.bitsets = compactBitmaskTests ? orderSmallInlineFirst(chosen) : chosen;
		}
		this.varName = "_la";
	}

	private TestSetInline(OutputModelFactory factory,
						  int wordSize,
						  boolean compactBitmaskTests,
						  Bitset[] bitsets,
						  Range[] ranges)
	{
		super(factory, null);
		this.bitsetWordSize = wordSize;
		this.compactBitmaskTests = compactBitmaskTests;
		this.bitsets = bitsets;
		this.ranges = ranges;
		this.varName = "_la";
	}

	/**
	 * Creates a detached copy of this expression with {@code varName = "_la"}
	 * and {@code helperName = null} for use as the body of an
	 * {@link InSetHelper}.
	 *
	 * @return detached copy rendering the inline test expression directly
	 * @since 4.13.2.25
	 */
	public TestSetInline copyForHelper() {
		return new TestSetInline(factory, bitsetWordSize, compactBitmaskTests, bitsets, ranges);
	}

	/**
	 * Returns total number of emitted test terms ({@code bitsets.length + ranges.length}).
	 *
	 * @return combined bitset and range term count
	 * @since 4.13.2.25
	 */
	public int getTermCount() {
		int b = bitsets != null ? bitsets.length : 0;
		int r = ranges != null ? ranges.length : 0;
		return b + r;
	}

	/**
	 * Returns {@code true} when both {@link #bitsets} and {@link #ranges} are
	 * non-empty, used by {@code Java.stg} to emit the {@code ||} separator
	 * without relying on ST4 empty-array truthiness.
	 *
	 * @return {@code true} if both bitset and range terms will be emitted
	 * @since 4.13.2.25
	 */
	public boolean isBothBitsetsAndRanges() {
		return bitsets != null && bitsets.length > 0 && ranges != null && ranges.length > 0;
	}

	private void buildWithRangeFolding(OutputModelFactory factory, Target target, IntervalSet set, int wordSize) {
		Grammar g = factory.getGrammar();
		List<Interval> intervals = set.getIntervals();
		List<Range> extracted = new ArrayList<Range>();
		IntervalSet remaining = new IntervalSet();
		List<Interval> mediumCandidates = new ArrayList<Interval>();

		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			int len = iv.b - iv.a + 1;
			if (iv.a >= Token.MIN_USER_TOKEN_TYPE && len >= Math.max(65, wordSize + 1)) {
				extracted.add(new Range(
					iv.a, iv.b,
					target.getTokenTypeAsTargetLabel(g, iv.a),
					target.getTokenTypeAsTargetLabel(g, iv.b)));
			}
			else {
				remaining.add(iv.a, iv.b);
				if (iv.a >= Token.MIN_USER_TOKEN_TYPE && len >= 4) {
					mediumCandidates.add(iv);
				}
			}
		}

		Bitset[] curBitsets = remaining.isNil() ? new Bitset[0] : chooseBestBitsets(factory, remaining, wordSize);
		if (!mediumCandidates.isEmpty() && curBitsets.length >= 2) {
			int curMaskWords = countMaskWords(curBitsets);
			for (int i = 0, n = mediumCandidates.size(); i < n; i++) {
				Interval iv = mediumCandidates.get(i);
				IntervalSet trialSet = subtractInterval(remaining, iv);
				Bitset[] trialBitsets = trialSet.isNil()
					? new Bitset[0]
					: chooseBestBitsets(factory, trialSet, wordSize);
				int trialMaskWords = countMaskWords(trialBitsets);
				if (trialBitsets.length + 1 < curBitsets.length && trialMaskWords < curMaskWords) {
					extracted.add(new Range(
						iv.a, iv.b,
						target.getTokenTypeAsTargetLabel(g, iv.a),
						target.getTokenTypeAsTargetLabel(g, iv.b)));
					remaining = trialSet;
					curBitsets = trialBitsets;
					curMaskWords = trialMaskWords;
				}
			}
		}

		this.ranges = extracted.isEmpty() ? null : extracted.toArray(new Range[extracted.size()]);
		this.bitsets = compactBitmaskTests ? orderSmallInlineFirst(curBitsets) : curBitsets;
	}

	private static IntervalSet subtractInterval(IntervalSet src, Interval excluded) {
		IntervalSet out = new IntervalSet();
		List<Interval> intervals = src.getIntervals();
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			if (iv.a != excluded.a || iv.b != excluded.b) {
				out.add(iv.a, iv.b);
			}
		}
		return out;
	}

	private static int countMaskWords(Bitset[] bitsets) {
		int count = 0;
		for (int i = 0; i < bitsets.length; i++) {
			if (bitsets[i].ttypes.size() > 2) {
				count++;
			}
		}
		return count;
	}

	private static Bitset[] chooseBestBitsets(OutputModelFactory factory, IntervalSet set, int wordSize) {
		Bitset[] withZeroOffset = createBitsets(factory, set, wordSize, true);
		Bitset[] withoutZeroOffset = createBitsets(factory, set, wordSize, false);
		return withZeroOffset.length <= withoutZeroOffset.length ? withZeroOffset : withoutZeroOffset;
	}

	/**
	 * Stably partitions {@code bitsets} so small inline equality comparisons
	 * ({@code <= 2} tokens, e.g. {@code CapitalizedIdentifier || Identifier} in
	 * the TSQL grammar) render before bulk bitmask tests. This is a pure
	 * reordering of the existing {@code ||} chain and does not change the
	 * boolean result or short-circuit semantics.
	 *
	 * @param bitsets bitset words to partition
	 * @return the same words, with small sets ordered first
	 */
	private static Bitset[] orderSmallInlineFirst(Bitset[] bitsets) {
		if (bitsets.length <= 1) {
			return bitsets;
		}
		int smallCount = 0;
		boolean needsReorder = false;
		boolean sawBitmask = false;
		for (int i = 0; i < bitsets.length; i++) {
			if (bitsets[i].ttypes.size() <= 2) {
				smallCount++;
				if (sawBitmask) {
					needsReorder = true;
				}
			}
			else {
				sawBitmask = true;
			}
		}
		if (!needsReorder) {
			return bitsets;
		}
		Bitset[] ordered = new Bitset[bitsets.length];
		int smallIdx = 0;
		int maskIdx = smallCount;
		for (int i = 0; i < bitsets.length; i++) {
			Bitset b = bitsets[i];
			if (b.ttypes.size() <= 2) {
				ordered[smallIdx++] = b;
			}
			else {
				ordered[maskIdx++] = b;
			}
		}
		return ordered;
	}

	private static Bitset[] createBitsets(OutputModelFactory factory,
										  IntervalSet set,
										  int wordSize,
										  boolean useZeroOffset) {
		List<Bitset> bitsetList = new ArrayList<Bitset>();
		for (int ttype : set.toArray()) {
			Bitset current = !bitsetList.isEmpty() ? bitsetList.get(bitsetList.size() - 1) : null;
			if (current == null || ttype > (current.shift + wordSize-1)) {
				current = new Bitset();
				if (useZeroOffset && ttype >= 0 && ttype < wordSize) {
					current.shift = 0;
				}
				else {
					current.shift = ttype;
				}

				bitsetList.add(current);
			}

			current.calculated |= 1L << (ttype - current.shift);
			current.ttypes.add(factory.getTarget().getTokenTypeAsTargetLabel(factory.getGrammar(), ttype));
		}

		return bitsetList.toArray(new Bitset[0]);
	}

	/**
	 * Inclusive contiguous user-token interval {@code [min, max]} rendered as
	 * {@code (_la >= minLabel && _la <= maxLabel)}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Range {
		/** Inclusive lower token type bound ({@code >= Token.MIN_USER_TOKEN_TYPE}). */
		public final int min;
		/** Inclusive upper token type bound ({@code >= min}). */
		public final int max;
		/** Target-formatted label for {@link #min}. */
		public final String minLabel;
		/** Target-formatted label for {@link #max}. */
		public final String maxLabel;

		/**
		 * Creates a contiguous token range descriptor.
		 *
		 * @param min inclusive lower token type
		 * @param max inclusive upper token type
		 * @param minLabel target label for {@code min}
		 * @param maxLabel target label for {@code max}
		 */
		public Range(int min, int max, String minLabel, String maxLabel) {
			this.min = min;
			this.max = max;
			this.minLabel = minLabel;
			this.maxLabel = maxLabel;
		}
	}

	/**
	 * One word of an inline lookahead bitset: a shift and the token labels
	 * whose types fall in that word.
	 */
	public static final class Bitset {
		/**
		 * Token-type shift of this word. Bit {@code ttype - shift} belongs to the word.
		 */
		public int shift;
		/**
		 * Precomputed 64-bit mask of {@code 1L << (ttype - shift)} for all
		 * token types in this bitset word.
		 *
		 * @since 4.13.2.25
		 */
		public long calculated;
		/**
		 * Target token labels whose types fall in this word.
		 */
		public final List<String> ttypes = new ArrayList<String>();

		/**
		 * Returns {@link #calculated} formatted as a locale-independent Java
		 * hexadecimal {@code long} literal (e.g., {@code "0x8000000000000003L"}).
		 *
		 * @return Java hexadecimal {@code long} literal representing {@link #calculated}
		 * @since 4.13.2.25
		 */
		public String getHexMask() {
			return "0x" + Long.toHexString(calculated) + "L";
		}
	}
}
