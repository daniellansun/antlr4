/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/** Output model expression testing the current lookahead token against an inlined lookahead set. */
public class TestSetInline extends SrcOp {
	public int bitsetWordSize;
	public String varName;
	public Bitset[] bitsets;
	/** Whether the active target supports compact multi-bit mask comparisons instead of single-value tests. */
	public final boolean compactBitmaskTests;

	public TestSetInline(OutputModelFactory factory, GrammarAST ast, IntervalSet set, int wordSize) {
		super(factory, ast);
		bitsetWordSize = wordSize;
		compactBitmaskTests = factory.getGenerator().getTarget().supportsCompactBitmaskTests();
		Bitset[] withZeroOffset = createBitsets(factory, set, wordSize, true);
		Bitset[] withoutZeroOffset = createBitsets(factory, set, wordSize, false);
		Bitset[] chosen = withZeroOffset.length <= withoutZeroOffset.length ? withZeroOffset : withoutZeroOffset;
		this.bitsets = compactBitmaskTests ? orderSmallInlineFirst(chosen) : chosen;
		this.varName = "_la";
	}

	/**
	 * Stably partitions {@code bitsets} so small inline equality comparisons
	 * ({@code <= 2} tokens, e.g. {@code CapitalizedIdentifier || Identifier} in
	 * Groovy's {@code identifier} rule) short-circuit before wider 64-bit
	 * bitmask checks.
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

	public static final class Bitset {
		public int shift;
		/**
		 * Precomputed 64-bit mask of {@code 1L << (ttype - shift)} for all
		 * token types in this bitset word.
		 *
		 * @since 4.13.2.25
		 */
		public long calculated;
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
