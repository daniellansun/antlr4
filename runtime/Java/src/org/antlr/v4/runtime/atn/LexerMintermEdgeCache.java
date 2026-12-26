/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-mode, epoch-bound side cache mapping unpredicated non-ASCII
 * {@code (stateNumber, mintermId)} transitions to target {@link DFAState}
 * instances ({@code F01a}).
 *
 * <p>Internal runtime support hosted lazily inside {@code AtnOptRegistry} and
 * shared across {@link LexerATNSimulator} and {@code CodePointLexerRunner}
 * without adding fields to {@link DFAState} or {@link DFA} and without writing
 * per-code-point entries into {@code DFAState.edges}. Exposes zero public
 * constructors and zero mutable state.</p>
 *
 * <p>Entries are recorded strictly when {@code !reach.hasSemanticContext()} so
 * predicate-bearing Unicode transitions (such as {@code JavaLetter}) fall back
 * to exact per-code-point evaluation. Cleared on {@link ATN#clearDFA()}, direct
 * {@link DFA#clear()}, and {@link ATN#invalidateClosureTables()}.</p>
 *
 * @since 4.13.2.25
 */
public final class LexerMintermEdgeCache {

	static final int MAX_DENSE_MINTERMS = 512;
	static final int MAX_DENSE_STATES_SHIFT = 10;
	static final int MAX_DENSE_STATES = 1 << MAX_DENSE_STATES_SHIFT;
	static final int MAX_SPARSE_ENTRIES = 16384;

	@NotNull final LexerModeMinterms minterms;
	@NotNull final DFA dfa;
	@Nullable final DFAState dfaS0;
	final int clearEpoch;
	final int mintermCount;
	@Nullable private final byte[] bmpPagesByte;
	@NotNull private final char[] bmpPageBase;
	@Nullable volatile DFAState[][] rows;
	@Nullable volatile ConcurrentHashMap<LexerModeMinterms.SparseKey, DFAState> sparse;

	LexerMintermEdgeCache(@NotNull LexerModeMinterms minterms, @NotNull DFA dfa,
						  @Nullable DFAState dfaS0, int clearEpoch)
	{
		this.minterms = minterms;
		this.dfa = dfa;
		this.dfaS0 = dfaS0;
		this.clearEpoch = clearEpoch;
		this.mintermCount = minterms.mintermCount;
		this.bmpPagesByte = minterms.bmpPagesByte;
		this.bmpPageBase = minterms.bmpPageBase;
	}

	/**
	 * Internal runtime bridge: returns the active non-ASCII minterm edge cache
	 * for lexer {@code mode} and start state {@code ds0}, building and
	 * publishing it lazily on first non-ASCII use, or {@code null} when
	 * ineligible or stale.
	 *
	 * @param sim the active lexer simulator
	 * @param mode the lexer mode index
	 * @param ds0 the start DFA state being executed
	 * @return the active minterm edge cache, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static LexerMintermEdgeCache getForRunner(@NotNull LexerATNSimulator sim, int mode, @NotNull DFAState ds0) {
		if (!sim.isFastDFAEligible() || mode < 0 || mode >= sim.atn.modeToDFA.length) {
			return null;
		}
		DFA dfa = sim.atn.modeToDFA[mode];
		if (dfa == null) {
			return null;
		}
		DFAState anchor = dfa.s0.get();
		if (ds0.isStaticLexerStart() && anchor != ds0) {
			return null;
		}
		return LexerModeMinterms.getOrCreateEdgeCache(sim.atn, mode, dfa, anchor, dfa.getClearEpoch());
	}

	/**
	 * Looks up the cached unpredicated non-ASCII target state for {@code (s, t)}.
	 *
	 * @param s source DFA state
	 * @param t non-ASCII input code point ({@code >= 128})
	 * @return cached target {@link DFAState} (which may be
	 *         {@link ATNSimulator#ERROR}), or {@code null} on miss
	 * @since 4.13.2.25
	 */
	@Nullable
	public DFAState get(@NotNull DFAState s, int t) {
		int sn = s.stateNumber;
		byte[] bp = this.bmpPagesByte;
		if ((sn >>> MAX_DENSE_STATES_SHIFT) == 0 && t >= 128 && (t >>> 16) == 0 && bp != null) {
			DFAState[][] r = this.rows;
			if (r != null && sn < r.length) {
				DFAState[] row = r[sn];
				if (row != null && row[this.mintermCount] == s) {
					return row[bp[this.bmpPageBase[t >>> 8] | (t & 0xFF)] & 0xFF];
				}
			}
			return null;
		}
		return getSlow(s, t);
	}

	@Nullable
	private DFAState getSlow(@NotNull DFAState s, int t) {
		int sn = s.stateNumber;
		if (sn < 0 || sn == Integer.MAX_VALUE || t < 128 || t > LexerModeMinterms.MAX_CODE_POINT) {
			return null;
		}
		int m = minterms.mintermOf(t);
		if (mintermCount <= MAX_DENSE_MINTERMS && sn < MAX_DENSE_STATES) {
			DFAState[][] r = this.rows;
			DFAState[] row = (r != null && sn < r.length) ? r[sn] : null;
			return (row != null && row[this.mintermCount] == s) ? row[m] : null;
		}
		ConcurrentHashMap<LexerModeMinterms.SparseKey, DFAState> sp = this.sparse;
		return sp != null ? sp.get(new LexerModeMinterms.SparseKey(s, m)) : null;
	}

	boolean put(@NotNull DFAState s, int t, @NotNull DFAState target) {
		int sn = s.stateNumber;
		if (sn < 0 || sn == Integer.MAX_VALUE || t < 128 || t > LexerModeMinterms.MAX_CODE_POINT) {
			return false;
		}
		int m = minterms.mintermOf(t);
		if (mintermCount <= MAX_DENSE_MINTERMS && sn < MAX_DENSE_STATES) {
			synchronized (this) {
				if (dfa.getClearEpoch() != clearEpoch || dfa.s0.get() != dfaS0) {
					return false;
				}
				DFAState[][] r = this.rows;
				DFAState[] prev = (r != null && sn < r.length) ? r[sn] : null;
				if (prev != null) {
					if (prev[mintermCount] != s) {
						return false;
					}
					if (prev[m] == target) {
						return true;
					}
				}
				else if (dfa.states.get(s) != s) {
					return false;
				}
				DFAState[] next = prev != null ? prev.clone() : new DFAState[mintermCount + 1];
				next[mintermCount] = s;
				next[m] = target;
				int newLen = r != null ? r.length : 16;
				while (newLen <= sn) {
					newLen <<= 1;
				}
				if (newLen > MAX_DENSE_STATES) {
					newLen = MAX_DENSE_STATES;
				}
				DFAState[][] nextRows = r != null ? Arrays.copyOf(r, newLen) : new DFAState[newLen][];
				nextRows[sn] = next;
				this.rows = nextRows;
				return true;
			}
		}
		return LexerModeMinterms.putSparseEdge(this, s, m, target);
	}

	@Nullable
	private DFAState[] selfLoopRow(int sn) {
		DFAState[][] r = this.rows;
		return (r != null && sn >= 0 && sn < r.length) ? r[sn] : null;
	}

	/**
	 * Advances {@code pos} over contiguous non-ASCII BMP characters in
	 * {@code data[pos..limit)} whose cached minterm edge self-loops on {@code s}.
	 *
	 * @param data BMP character string
	 * @param pos starting index
	 * @param limit exclusive upper index
	 * @param s current self-looping DFA state
	 * @return updated index after contiguous self-looping non-ASCII characters
	 * @since 4.13.2.25
	 */
	public int scanBmpSelfLoop(@NotNull String data, int pos, int limit, @NotNull DFAState s) {
		byte[] bp = this.bmpPagesByte;
		DFAState[] row = bp != null ? selfLoopRow(s.stateNumber) : null;
		if (row != null && row[this.mintermCount] == s) {
			char[] base = this.bmpPageBase;
			while (pos < limit) {
				int c = data.charAt(pos);
				if (c < 128 || row[bp[base[c >>> 8] | (c & 0xFF)] & 0xFF] != s) {
					break;
				}
				pos++;
			}
		}
		return pos;
	}

	/**
	 * Advances {@code pos} over contiguous non-ASCII Latin-1 bytes ({@code 128..255})
	 * in {@code data[pos..limit)} self-looping on {@code s}.
	 *
	 * @param data 8-bit Latin-1 storage
	 * @param pos starting index
	 * @param limit exclusive upper index
	 * @param s current self-looping DFA state
	 * @return updated index
	 * @since 4.13.2.25
	 */
	public int scanBytesSelfLoop(@NotNull byte[] data, int pos, int limit, @NotNull DFAState s) {
		byte[] bp = this.bmpPagesByte;
		DFAState[] row = bp != null ? selfLoopRow(s.stateNumber) : null;
		if (row != null && row[this.mintermCount] == s) {
			int page0 = this.bmpPageBase[0];
			while (pos < limit) {
				int c = data[pos];
				if (c >= 0 || row[bp[page0 | (c & 0xFF)] & 0xFF] != s) {
					break;
				}
				pos++;
			}
		}
		return pos;
	}

	/**
	 * Advances {@code pos} over contiguous non-ASCII BMP {@code char[]} units
	 * in {@code data[pos..limit)} self-looping on {@code s}.
	 *
	 * @param data 16-bit BMP storage
	 * @param pos starting index
	 * @param limit exclusive upper index
	 * @param s current self-looping DFA state
	 * @return updated index
	 * @since 4.13.2.25
	 */
	public int scanCharsSelfLoop(@NotNull char[] data, int pos, int limit, @NotNull DFAState s) {
		byte[] bp = this.bmpPagesByte;
		DFAState[] row = bp != null ? selfLoopRow(s.stateNumber) : null;
		if (row != null && row[this.mintermCount] == s) {
			char[] base = this.bmpPageBase;
			while (pos < limit) {
				int c = data[pos];
				if (c < 128 || row[bp[base[c >>> 8] | (c & 0xFF)] & 0xFF] != s) {
					break;
				}
				pos++;
			}
		}
		return pos;
	}

	/**
	 * Advances {@code pos} over contiguous non-ASCII Unicode code points
	 * (BMP and supplementary) in {@code data[pos..limit)} self-looping on {@code s}.
	 *
	 * @param data 32-bit Unicode code-point storage
	 * @param pos starting index
	 * @param limit exclusive upper index
	 * @param s current self-looping DFA state
	 * @return updated index
	 * @since 4.13.2.25
	 */
	public int scanIntsSelfLoop(@NotNull int[] data, int pos, int limit, @NotNull DFAState s) {
		DFAState[] row = mintermCount <= MAX_DENSE_MINTERMS ? selfLoopRow(s.stateNumber) : null;
		if (row != null && row[this.mintermCount] == s) {
			byte[] bp = this.bmpPagesByte;
			char[] base = this.bmpPageBase;
			LexerModeMinterms mt = this.minterms;
			while (pos < limit) {
				int c = data[pos];
				if (c < 128 || c > LexerModeMinterms.MAX_CODE_POINT) {
					break;
				}
				int m = ((c >>> 16) == 0 && bp != null) ? (bp[base[c >>> 8] | (c & 0xFF)] & 0xFF) : mt.mintermOf(c);
				if (row[m] != s) {
					break;
				}
				pos++;
			}
		}
		return pos;
	}
}
