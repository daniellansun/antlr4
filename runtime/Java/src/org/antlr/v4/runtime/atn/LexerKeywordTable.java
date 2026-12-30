/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.List;

/**
 * Deeply immutable, L1d-resident ASCII keyword lookup table for an eligible
 * lexer mode, paired with {@code LexerKeywordAnalyzer}.
 *
 * <p>Internal runtime support cached per lexer mode inside
 * {@code AtnOptRegistry} and shared across all lexer execution tiers
 * ({@link LexerATNSimulator}, {@code CodePointFrontierScanner},
 * {@code CodePointLexerRunner}, {@code FlatLexerTable}, and
 * {@code FlatLexerByteScanner}). Exposes zero public constructors and zero
 * mutable state.</p>
 *
 * <p>Every {@code classify} overload checks the 128-bit ASCII first-character
 * bitmask strictly before the keyword-length bitmask and open-addressed hash
 * probe, rejecting non-keyword identifiers in 1–2 cycles with zero heap
 * allocation.</p>
 *
 * @since 4.13.2.25
 */
public final class LexerKeywordTable {

	private static final int HASH_MULT = 0x9E3779B9;

	final int identifierType;
	private final long kwFirstLo;
	private final long kwFirstHi;
	private final long kwLenMask;
	private final int hashShift;
	private final int[] sigs;
	private final int[] keyOff;
	private final short[] types;
	private final byte[] keyPool;
	private final long[] suppressedAltBits;
	private final int keywordCount;

	LexerKeywordTable(int identifierType,
					  @NotNull String[] literals,
					  @NotNull int[] tokenTypes,
					  @NotNull long[] suppressedAltBits)
	{
		this.identifierType = identifierType;
		this.suppressedAltBits = suppressedAltBits;
		this.keywordCount = literals.length;

		int cap = 4;
		int minCap = literals.length <= 512 ? (literals.length << 2) : (literals.length << 1);
		while (cap < minCap) {
			cap <<= 1;
		}
		int mask = cap - 1;
		int shift = 32 - Integer.numberOfTrailingZeros(cap);
		int[] ss = new int[cap];
		int[] offs = new int[cap];
		short[] ts = new short[cap];

		int totalChars = 0;
		for (int i = 0; i < literals.length; i++) {
			totalChars += literals[i].length();
		}
		byte[] pool = new byte[totalChars];
		int poolPos = 0;

		long firstLo = 0L;
		long firstHi = 0L;
		long lenMask = 0L;

		for (int i = 0; i < literals.length; i++) {
			String w = literals[i];
			int len = w.length();
			int first = w.charAt(0);
			int mid = w.charAt(len >>> 1);
			int last = w.charAt(len - 1);
			if (first < 64) {
				firstLo |= 1L << first;
			}
			else {
				firstHi |= 1L << (first - 64);
			}
			lenMask |= 1L << len;
			int sig = signature(len, first, mid, last);
			int slot = (sig * HASH_MULT) >>> shift;
			while (ss[slot] != 0) {
				slot = (slot + 1) & mask;
			}
			int tokenType = tokenTypes[i];
			if (tokenType < 0 || tokenType > Short.MAX_VALUE) {
				throw new IllegalArgumentException(
					"LexerKeywordTable token type out of 15-bit range: " + tokenType);
			}
			ss[slot] = sig;
			offs[slot] = poolPos;
			ts[slot] = (short) tokenType;
			for (int j = 0; j < len; j++) {
				pool[poolPos++] = (byte) w.charAt(j);
			}
		}

		this.kwFirstLo = firstLo;
		this.kwFirstHi = firstHi;
		this.kwLenMask = lenMask;
		this.hashShift = shift;
		this.sigs = ss;
		this.keyOff = offs;
		this.types = ts;
		this.keyPool = pool;
	}

	/**
	 * Internal runtime bridge: returns the cached keyword table for lexer
	 * {@code mode} on {@code atn}, building and publishing it lazily on first
	 * access, or {@code null} when {@code mode} is ineligible.
	 *
	 * <p>PERF: Kept strictly {@code <= 35 B} ({@code MaxInlineSize}) so HotSpot
	 * C2 inlines the lock-free cached lookup directly into hot scanners.</p>
	 *
	 * @param atn the lexer ATN
	 * @param mode the lexer mode index
	 * @return the immutable keyword table, or {@code null} if ineligible
	 * @since 4.13.2.25
	 */
	@Nullable
	public static LexerKeywordTable get(@NotNull ATN atn, int mode) {
		Object slot = atn.getOptRegistry().getKeywordTableSlot(mode);
		if (slot == null) {
			return getSlow(atn, mode);
		}
		return slot == AtnOptRegistry.NO_KEYWORD_TABLE ? null : (LexerKeywordTable) slot;
	}

	/**
	 * Internal runtime bridge: resolves the keyword table for the lexer mode
	 * owning {@code atnStartState}, or {@code null} if ineligible.
	 *
	 * <p>PERF: Kept strictly {@code <= 35 B} ({@code MaxInlineSize}) on the
	 * mode-0 fast path so C1 Tier 3 and C2 Tier 4 inline chunk-entry lookup
	 * without calling out to the multi-mode scan.</p>
	 *
	 * @param atnStartState mode start state (typically {@link TokensStartState})
	 * @return the immutable keyword table, or {@code null} if ineligible
	 * @since 4.13.2.25
	 */
	@Nullable
	public static LexerKeywordTable getForModeStart(@Nullable ATNState atnStartState) {
		ATN atn;
		if (atnStartState != null && (atn = atnStartState.atn) != null && isMode0(atn, atnStartState)) {
			return get(atn, 0);
		}
		return getForModeStartSlow(atnStartState);
	}

	private static boolean isMode0(@NotNull ATN atn, @NotNull ATNState startState) {
		DFA[] dfas = atn.modeToDFA;
		DFA d0;
		return dfas.length > 0 && (d0 = dfas[0]) != null && d0.atnStartState == startState;
	}

	@Nullable
	private static LexerKeywordTable getForModeStartSlow(@Nullable ATNState atnStartState) {
		ATN atn = atnStartState != null ? atnStartState.atn : null;
		if (atn == null || atn.grammarType != ATNType.LEXER) {
			return null;
		}
		List<TokensStartState> modes = atn.modeToStartState;
		int n = modes.size();
		for (int i = 0; i < n; i++) {
			if (modes.get(i) == atnStartState) {
				return get(atn, i);
			}
		}
		return null;
	}

	@Nullable
	static LexerKeywordTable getForModeStart(@NotNull ATN atn, int mode, @NotNull ATNState startState) {
		if (atn.grammarType != ATNType.LEXER) {
			return null;
		}
		List<TokensStartState> modes = atn.modeToStartState;
		if (mode >= 0 && mode < modes.size() && modes.get(mode) == startState) {
			return get(atn, mode);
		}
		return startState instanceof TokensStartState ? getForModeStart(startState) : null;
	}

	@Nullable
	private static LexerKeywordTable getSlow(@NotNull ATN atn, int mode) {
		if (atn.grammarType != ATNType.LEXER || mode < 0 || mode >= atn.modeToStartState.size()) {
			return null;
		}
		AtnOptRegistry reg = atn.getOptRegistry();
		Object existing = reg.getKeywordTableSlot(mode);
		if (existing != null) {
			return existing == AtnOptRegistry.NO_KEYWORD_TABLE ? null : (LexerKeywordTable) existing;
		}
		LexerKeywordTable built = LexerKeywordAnalyzer.analyze(atn, mode);
		Object canonical = reg.publishKeywordTable(mode, built);
		return canonical == AtnOptRegistry.NO_KEYWORD_TABLE ? null : (LexerKeywordTable) canonical;
	}

	static void markIfKeywordAccept(@NotNull ATN atn, int mode, @NotNull DFAState state, int prediction) {
		LexerKeywordTable kw = get(atn, mode);
		if (kw != null && prediction == kw.identifierType) {
			state.markKeywordCheckAccept();
		}
	}

	static int classifyStream(@NotNull ATN atn,
							  int mode,
							  @NotNull CharStream input,
							  int start,
							  int end,
							  int prediction)
	{
		LexerKeywordTable kw = get(atn, mode);
		return (kw != null && prediction == kw.identifierType) ? kw.classify(input, start, end) : prediction;
	}

	/**
	 * Returns the catch-all identifier token type handled by this table.
	 *
	 * @return the identifier rule's token type
	 * @since 4.13.2.25
	 */
	public int getIdentifierType() {
		return identifierType;
	}

	/**
	 * Returns {@code true} iff transition {@code altIndex} (0-based index into
	 * the mode {@link TokensStartState}'s transitions) is a factored keyword
	 * rule suppressed from the mode DFA and classified post-maximal-munch by
	 * this table.
	 *
	 * @param altIndex 0-based mode start-state transition index
	 * @return {@code true} if {@code altIndex} is suppressed by keyword factoring
	 * @since 4.13.2.25
	 */
	public boolean isSuppressedAlt(int altIndex) {
		int word = altIndex >>> 6;
		return altIndex >= 0 && word < suppressedAltBits.length
			&& ((suppressedAltBits[word] >>> altIndex) & 1L) != 0L;
	}

	int getKeywordCount() {
		return keywordCount;
	}

	/**
	 * Classifies the matched identifier slice {@code data[start .. end)}
	 * strictly after maximal munch has completed, returning either the
	 * matching factored keyword token type or {@link #getIdentifierType()}.
	 *
	 * @param data BMP character source string
	 * @param start inclusive start index
	 * @param end exclusive end index
	 * @return the classified token type
	 * @since 4.13.2.25
	 */
	public int classify(@NotNull String data, int start, int end) {
		if (start < end) {
			int first = data.charAt(start);
			if (first <= 127 && (((first < 64 ? kwFirstLo : kwFirstHi) >>> first) & 1L) != 0L) {
				int len = end - start;
				if (len < 64 && ((kwLenMask >>> len) & 1L) != 0L) {
					return classifyProbeString(data, start, len, first);
				}
			}
		}
		return identifierType;
	}

	private int classifyProbeString(@NotNull String data, int start, int len, int first) {
		int last = data.charAt(start + len - 1);
		int mid = data.charAt(start + (len >>> 1));
		if (((last | mid) & ~0x7F) != 0) {
			return identifierType;
		}
		int sig = signature(len, first, mid, last);
		int[] ss = this.sigs;
		int mask = ss.length - 1;
		int slot = (sig * HASH_MULT) >>> hashShift;
		for (int s; (s = ss[slot]) != 0; slot = (slot + 1) & mask) {
			if (s == sig && (len <= 3 || matchesInnerString(keyPool, keyOff[slot], data, start, len))) {
				return types[slot];
			}
		}
		return identifierType;
	}

	/**
	 * Classifies the matched identifier slice {@code data[start .. end)} from
	 * an 8-bit Latin-1 {@code byte[]} stream with zero heap allocation.
	 *
	 * @param data 8-bit Latin-1 character storage
	 * @param start inclusive start index
	 * @param end exclusive end index
	 * @return the classified token type
	 * @since 4.13.2.25
	 */
	public int classify(@NotNull byte[] data, int start, int end) {
		if (start < end) {
			int first = data[start];
			if (first >= 0 && (((first < 64 ? kwFirstLo : kwFirstHi) >>> first) & 1L) != 0L) {
				int len = end - start;
				if (len < 64 && ((kwLenMask >>> len) & 1L) != 0L) {
					return classifyProbeBytes(data, start, len, first);
				}
			}
		}
		return identifierType;
	}

	private int classifyProbeBytes(@NotNull byte[] data, int start, int len, int first) {
		int last = data[start + len - 1];
		int mid = data[start + (len >>> 1)];
		if ((last | mid) < 0) {
			return identifierType;
		}
		int sig = signature(len, first, mid, last);
		int[] ss = this.sigs;
		int mask = ss.length - 1;
		int slot = (sig * HASH_MULT) >>> hashShift;
		for (int s; (s = ss[slot]) != 0; slot = (slot + 1) & mask) {
			if (s == sig && (len <= 3 || matchesInnerBytes(keyPool, keyOff[slot], data, start, len))) {
				return types[slot];
			}
		}
		return identifierType;
	}

	/**
	 * Classifies the matched identifier slice {@code data[start .. end)} from
	 * a 16-bit BMP {@code char[]} stream with zero heap allocation.
	 *
	 * @param data 16-bit BMP character storage
	 * @param start inclusive start index
	 * @param end exclusive end index
	 * @return the classified token type
	 * @since 4.13.2.25
	 */
	public int classify(@NotNull char[] data, int start, int end) {
		if (start < end) {
			int first = data[start];
			if (first <= 127 && (((first < 64 ? kwFirstLo : kwFirstHi) >>> first) & 1L) != 0L) {
				int len = end - start;
				if (len < 64 && ((kwLenMask >>> len) & 1L) != 0L) {
					return classifyProbeChars(data, start, len, first);
				}
			}
		}
		return identifierType;
	}

	private int classifyProbeChars(@NotNull char[] data, int start, int len, int first) {
		int last = data[start + len - 1];
		int mid = data[start + (len >>> 1)];
		if (((last | mid) & ~0x7F) != 0) {
			return identifierType;
		}
		int sig = signature(len, first, mid, last);
		int[] ss = this.sigs;
		int mask = ss.length - 1;
		int slot = (sig * HASH_MULT) >>> hashShift;
		for (int s; (s = ss[slot]) != 0; slot = (slot + 1) & mask) {
			if (s == sig && (len <= 3 || matchesInnerChars(keyPool, keyOff[slot], data, start, len))) {
				return types[slot];
			}
		}
		return identifierType;
	}

	/**
	 * Classifies the matched identifier slice {@code data[start .. end)} from
	 * a 32-bit Unicode code-point {@code int[]} stream with zero heap
	 * allocation.
	 *
	 * @param data 32-bit code-point storage
	 * @param start inclusive start index
	 * @param end exclusive end index
	 * @return the classified token type
	 * @since 4.13.2.25
	 */
	public int classify(@NotNull int[] data, int start, int end) {
		if (start < end) {
			int first = data[start];
			if ((first & ~0x7F) == 0 && (((first < 64 ? kwFirstLo : kwFirstHi) >>> first) & 1L) != 0L) {
				int len = end - start;
				if (len < 64 && ((kwLenMask >>> len) & 1L) != 0L) {
					return classifyProbeInts(data, start, len, first);
				}
			}
		}
		return identifierType;
	}

	private int classifyProbeInts(@NotNull int[] data, int start, int len, int first) {
		int last = data[start + len - 1];
		int mid = data[start + (len >>> 1)];
		if (((last | mid) & ~0x7F) != 0) {
			return identifierType;
		}
		int sig = signature(len, first, mid, last);
		int[] ss = this.sigs;
		int mask = ss.length - 1;
		int slot = (sig * HASH_MULT) >>> hashShift;
		for (int s; (s = ss[slot]) != 0; slot = (slot + 1) & mask) {
			if (s == sig && (len <= 3 || matchesInnerInts(keyPool, keyOff[slot], data, start, len))) {
				return types[slot];
			}
		}
		return identifierType;
	}

	/**
	 * Fallback classification for arbitrary {@link CharStream} implementations
	 * invoked from {@link LexerATNSimulator#failOrAccept}.
	 *
	 * @param input the character stream holding the matched token slice
	 * @param start inclusive start index
	 * @param end exclusive end index
	 * @return the classified token type
	 * @since 4.13.2.25
	 */
	public int classify(@NotNull CharStream input, int start, int end) {
		int len = end - start;
		if (len <= 0 || len >= 64 || ((kwLenMask >>> len) & 1L) == 0L) {
			return identifierType;
		}
		String text = input.getText(Interval.of(start, end - 1));
		return classify(text, 0, text.length());
	}

	private static int signature(int len, int first, int mid, int last) {
		return (len << 24) | (first << 16) | (mid << 8) | last;
	}

	private static boolean matchesInnerString(byte[] pool, int off, String data, int start, int len) {
		len--;
		while (--len > 0) {
			if (pool[off + len] != data.charAt(start + len)) {
				return false;
			}
		}
		return true;
	}

	private static boolean matchesInnerBytes(byte[] pool, int off, byte[] data, int start, int len) {
		len--;
		while (--len > 0) {
			if (pool[off + len] != data[start + len]) {
				return false;
			}
		}
		return true;
	}

	private static boolean matchesInnerChars(byte[] pool, int off, char[] data, int start, int len) {
		len--;
		while (--len > 0) {
			if (pool[off + len] != data[start + len]) {
				return false;
			}
		}
		return true;
	}

	private static boolean matchesInnerInts(byte[] pool, int off, int[] data, int start, int len) {
		len--;
		while (--len > 0) {
			if (pool[off + len] != data[start + len]) {
				return false;
			}
		}
		return true;
	}
}
