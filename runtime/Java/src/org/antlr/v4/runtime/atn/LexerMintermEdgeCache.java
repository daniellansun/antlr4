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

	static final int PUT_FAILED = 0;
	static final int PUT_EXISTING = 1;
	static final int PUT_INSERTED = 2;

	boolean put(@NotNull DFAState s, int t, @NotNull DFAState target) {
		return putStatus(s, t, target) != PUT_FAILED;
	}

	int putStatus(@NotNull DFAState s, int t, @NotNull DFAState target) {
		int sn = s.stateNumber;
		if (sn < 0 || sn == Integer.MAX_VALUE || t < 128 || t > LexerModeMinterms.MAX_CODE_POINT) {
			return PUT_FAILED;
		}
		int m = minterms.mintermOf(t);
		if (mintermCount <= MAX_DENSE_MINTERMS && sn < MAX_DENSE_STATES) {
			synchronized (this) {
				if (dfa.getClearEpoch() != clearEpoch || dfa.s0.get() != dfaS0) {
					return PUT_FAILED;
				}
				DFAState[][] r = this.rows;
				DFAState[] prev = (r != null && sn < r.length) ? r[sn] : null;
				if (prev != null) {
					if (prev[mintermCount] != s) {
						return PUT_FAILED;
					}
					if (prev[m] == target) {
						return PUT_EXISTING;
					}
				}
				else if (dfa.states.get(s) != s) {
					return PUT_FAILED;
				}
				boolean inserted = (prev == null || prev[m] == null);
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
				return inserted ? PUT_INSERTED : PUT_EXISTING;
			}
		}
		return LexerModeMinterms.putSparseEdgeStatus(this, s, m, target);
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

	/**
	 * Statically proves whether every BMP non-ASCII code point
	 * ({@code 0x0080..0xFFFF}) self-loops on {@code state} without semantic
	 * predicates or position-dependent lexer actions.
	 *
	 * @param dfa owning lexer mode DFA
	 * @param state DFA state to check
	 * @return {@code true} when all BMP non-ASCII code points provably self-loop on {@code state}
	 * @since 4.13.2.25
	 */
	public static boolean isBmpNonAsciiSelfLoop(@NotNull DFA dfa, @NotNull DFAState state) {
		return ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, state);
	}

	/**
	 * Internal runtime bridge: resolves the lexer mode index owning {@code dfa}
	 * via {@code dfa.atnStartState}, probing {@code dfa.decision} as a validated
	 * O(1) hint before falling back to scanning {@code atn.modeToStartState}.
	 *
	 * @param dfa lexer mode DFA
	 * @return 0-based lexer mode index, or {@code -1} if not a registered lexer mode DFA
	 * @since 4.13.2.25
	 */
	public static int resolveMode(@NotNull DFA dfa) {
		ATNState start = dfa.atnStartState;
		if (!(start instanceof TokensStartState) || start.atn == null) {
			return -1;
		}
		ATN atn = start.atn;
		if (atn.grammarType != ATNType.LEXER || atn.modeToStartState == null) {
			return -1;
		}
		int n = atn.modeToStartState.size();
		int hint = dfa.decision;
		if (hint >= 0 && hint < n && atn.modeToStartState.get(hint) == start) {
			return hint;
		}
		for (int m = 0; m < n; m++) {
			if (atn.modeToStartState.get(m) == start) {
				return m;
			}
		}
		return -1;
	}

	/**
	 * Internal runtime bridge: returns the already-created active minterm edge
	 * cache bound to {@code (dfa, ds0, clearEpoch)} without constructing one on
	 * pure-ASCII lexers.
	 *
	 * @param dfa lexer mode DFA
	 * @param ds0 start DFA state
	 * @param clearEpoch expected clear epoch
	 * @return active minterm edge cache if already populated, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static LexerMintermEdgeCache getForFlatBuild(@NotNull DFA dfa, @NotNull DFAState ds0, int clearEpoch) {
		int mode = resolveMode(dfa);
		if (mode < 0) {
			return null;
		}
		AtnOptRegistry reg = dfa.atnStartState.atn.optRegistry;
		if (reg == null) {
			return null;
		}
		return reg.getMintermEdgeCache(mode, dfa, ds0, clearEpoch);
	}

	/**
	 * Returns the number of Unicode minterm equivalence classes in this mode's partition.
	 *
	 * @return minterm class count
	 * @since 4.13.2.25
	 */
	public int getMintermCount() {
		return this.mintermCount;
	}

	/**
	 * Returns {@code true} if at least one non-ASCII minterm transition has
	 * been recorded in this cache.
	 *
	 * @return {@code true} when materialized non-ASCII transitions exist
	 * @since 4.13.2.25
	 */
	public boolean hasMaterializedNonAsciiEdges() {
		return this.rows != null || this.sparse != null;
	}

	/**
	 * Maps a BMP code point ({@code 0..0xFFFF}) to its minterm equivalence class ID.
	 *
	 * @param cp BMP code point
	 * @return minterm class ID in {@code [0, getMintermCount())}, or {@code -1} if out of range
	 * @since 4.13.2.25
	 */
	public int mintermOfBmp(int cp) {
		byte[] bp = this.bmpPagesByte;
		if ((cp >>> 16) == 0 && bp != null) {
			return bp[this.bmpPageBase[cp >>> 8] | (cp & 0xFF)] & 0xFF;
		}
		return this.minterms.mintermOf(cp);
	}

	/**
	 * Looks up the cached non-ASCII target state for {@code (state, mintermId)}
	 * without exposing internal backing arrays.
	 *
	 * @param state source DFA state
	 * @param mintermId minterm class ID in {@code [0, getMintermCount())}
	 * @return cached target {@link DFAState} (which may be {@link ATNSimulator#ERROR}), or {@code null} on miss
	 * @since 4.13.2.25
	 */
	@Nullable
	public DFAState getByMinterm(@NotNull DFAState state, int mintermId) {
		int sn = state.stateNumber;
		if (sn < 0 || sn == Integer.MAX_VALUE || mintermId < 0 || mintermId >= this.mintermCount) {
			return null;
		}
		if (this.mintermCount <= MAX_DENSE_MINTERMS && sn < MAX_DENSE_STATES) {
			DFAState[][] r = this.rows;
			DFAState[] row = (r != null && sn < r.length) ? r[sn] : null;
			return (row != null && row[this.mintermCount] == state) ? row[mintermId] : null;
		}
		ConcurrentHashMap<LexerModeMinterms.SparseKey, DFAState> sp = this.sparse;
		return sp != null ? sp.get(new LexerModeMinterms.SparseKey(state, mintermId)) : null;
	}

	/**
	 * Internal runtime bridge: lock-free read of the opaque non-ASCII flat-lexer
	 * sidecar registered for {@code dfa}'s lexer mode.
	 *
	 * @param dfa lexer mode DFA
	 * @return opaque sidecar instance, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Object getNonAsciiSidecar(@NotNull DFA dfa) {
		int mode = resolveMode(dfa);
		AtnOptRegistry reg;
		return (mode >= 0 && (reg = dfa.atnStartState.atn.optRegistry) != null)
			? reg.getNonAsciiSidecar(mode) : null;
	}

	/**
	 * Internal runtime bridge: publishes an opaque non-ASCII flat-lexer sidecar
	 * for {@code dfa}'s lexer mode into its owning {@code AtnOptRegistry}.
	 *
	 * @param dfa lexer mode DFA
	 * @param sidecar opaque immutable sidecar, or {@code null} to clear
	 * @return {@code true} if published into a current registry
	 * @since 4.13.2.25
	 */
	public static boolean publishNonAsciiSidecar(@NotNull DFA dfa, @Nullable Object sidecar) {
		if (!isValidNonAsciiSidecar(sidecar)) {
			return false;
		}
		int mode = resolveMode(dfa);
		if (mode < 0) {
			return false;
		}
		AtnOptRegistry reg = dfa.atnStartState.atn.optRegistry;
		return reg != null && reg.publishNonAsciiSidecar(mode, sidecar);
	}

	private static boolean isValidNonAsciiSidecar(@Nullable Object sidecar) {
		return sidecar == null
			|| ("org.antlr.v4.runtime.dfa.FlatLexerNonAsciiWalker$NonAsciiSidecar".equals(sidecar.getClass().getName())
				&& sidecar.getClass().getClassLoader() == LexerMintermEdgeCache.class.getClassLoader());
	}

	/**
	 * Internal runtime bridge: clears the non-ASCII flat-lexer sidecar for
	 * {@code dfa}'s lexer mode iff it currently equals {@code expected}.
	 *
	 * @param dfa lexer mode DFA
	 * @param expected expected sidecar instance
	 * @since 4.13.2.25
	 */
	public static void compareAndClearNonAsciiSidecar(@NotNull DFA dfa, @NotNull Object expected) {
		int mode = resolveMode(dfa);
		if (mode < 0) {
			return;
		}
		AtnOptRegistry reg = dfa.atnStartState.atn.optRegistry;
		if (reg != null) {
			reg.compareAndClearNonAsciiSidecar(mode, expected);
		}
	}

	/**
	 * Internal runtime bridge: clears any registered non-ASCII flat-lexer
	 * sidecar for {@code dfa}'s lexer mode on direct {@link DFA#clear()}.
	 *
	 * @param dfa lexer mode DFA
	 * @since 4.13.2.25
	 */
	public static void clearNonAsciiSidecar(@NotNull DFA dfa) {
		int mode = resolveMode(dfa);
		if (mode < 0) {
			return;
		}
		AtnOptRegistry reg = dfa.atnStartState.atn.optRegistry;
		if (reg != null) {
			reg.clearNonAsciiSidecar(mode);
		}
	}

	/** Fast-gate remaining {@code false} when no grammar registered an opt-in AOT lexer. */
	private static volatile boolean anyAotLexerRegistered;

	/**
	 * Internal runtime bridge: registers an opt-in {@code EF9} AOT lexer
	 * {@link org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource} on
	 * {@code atn}'s {@code AtnOptRegistry} without decoding it eagerly during
	 * recognizer {@code <clinit>}.
	 *
	 * @param atn lexer ATN
	 * @param source {@link org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource} instance
	 * @since 4.13.2.25
	 */
	public static void registerAotLexerSource(@NotNull ATN atn, @NotNull Object source) {
		if (atn == null || atn.grammarType != ATNType.LEXER
				|| !(source instanceof org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource)) {
			return;
		}
		atn.getOptRegistry().registerAotLexerSource(source);
		anyAotLexerRegistered = true;
	}

	/**
	 * Internal runtime bridge: lock-free {@code <= 35 B} check for whether the
	 * lexer {@link ATN} owning {@code atnStartState} has an opt-in {@code EF9}
	 * AOT lexer source registered.
	 *
	 * @param atnStartState lexer mode start state
	 * @return {@code true} iff an AOT lexer source is registered on the owning ATN
	 * @since 4.13.2.25
	 */
	public static boolean hasAotLexer(@Nullable ATNState atnStartState) {
		return anyAotLexerRegistered && hasAotLexerSlow(atnStartState);
	}

	private static boolean hasAotLexerSlow(@Nullable ATNState atnStartState) {
		ATN atn;
		AtnOptRegistry reg;
		return atnStartState != null && (atn = atnStartState.atn) != null
			&& (reg = atn.optRegistry) != null && reg.isAotLexerRegistered();
	}

	/**
	 * Internal runtime bridge: returns the registered opaque {@code EF9} AOT
	 * lexer blob source for {@code dfa}'s ATN, or {@code null} when disabled.
	 *
	 * @param dfa lexer mode DFA
	 * @return opaque blob source, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Object getAotLexerSource(@NotNull DFA dfa) {
		ATN atn = dfa.atnStartState != null ? dfa.atnStartState.atn : null;
		AtnOptRegistry reg = atn != null ? atn.optRegistry : null;
		return reg != null ? reg.getAotLexerSource() : null;
	}

	/**
	 * Internal runtime bridge: lock-free read of the cached decoded AOT lexer
	 * table for {@code dfa}'s mode ({@code null} if not yet decoded, sentinel
	 * if mode is ineligible, or the immutable {@code FlatLexerTable}).
	 *
	 * @param dfa lexer mode DFA
	 * @return cached slot value, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Object getAotLexerTable(@NotNull DFA dfa) {
		int mode = resolveMode(dfa);
		if (mode < 0) {
			return null;
		}
		AtnOptRegistry reg = dfa.atnStartState.atn.optRegistry;
		return reg != null ? reg.getAotLexerTable(mode) : null;
	}

	/**
	 * Internal runtime bridge: publishes the decoded AOT lexer table for
	 * {@code modeIndex} into {@code dfa}'s {@code AtnOptRegistry} and returns
	 * the canonical slot value.
	 *
	 * @param dfa lexer mode DFA
	 * @param modeIndex resolved mode index
	 * @param table decoded {@code FlatLexerTable} for {@code modeIndex}, or {@code null} if ineligible
	 * @return canonical published slot value for {@code modeIndex}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Object publishAotLexerTable(@NotNull DFA dfa, int modeIndex, @Nullable Object table) {
		if (dfa == null || (table != null && (!"org.antlr.v4.runtime.dfa.FlatLexerTable".equals(table.getClass().getName())
				|| table.getClass().getClassLoader() != LexerMintermEdgeCache.class.getClassLoader()))) {
			return null;
		}
		ATN atn = dfa.atnStartState != null ? dfa.atnStartState.atn : null;
		AtnOptRegistry reg = atn != null ? atn.optRegistry : null;
		return reg != null ? reg.publishAotLexerTable(modeIndex, table) : null;
	}

	/**
	 * Internal runtime bridge: returns {@code true} iff {@code slot} is the
	 * negative sentinel marking a lexer mode ineligible for AOT flat lexing.
	 *
	 * @param slot value returned by {@link #getAotLexerTable(DFA)} or
	 *             {@link #publishAotLexerTable(DFA, int, Object)}
	 * @return {@code true} when {@code slot} is the ineligible sentinel
	 * @since 4.13.2.25
	 */
	public static boolean isNoAotLexerTable(@Nullable Object slot) {
		return slot == AtnOptRegistry.NO_AOT_LEXER_TABLE;
	}

	/**
	 * Internal runtime bridge: creates a read-only {@link LexerMintermEdgeCache}
	 * from validated strictly-ascending AOT v2 non-ASCII minterm boundaries
	 * ({@code NG4}).
	 *
	 * @param dfa owning lexer mode DFA
	 * @param boundaries strictly ascending minterm starts with {@code boundaries[0] == 128}
	 * @return read-only minterm cache backed by compact BMP page tables
	 * @since 4.13.2.25
	 */
	@NotNull
	public static LexerMintermEdgeCache createAotMintermCache(@NotNull DFA dfa, @NotNull int[] boundaries) {
		if (dfa == null) {
			throw new IllegalArgumentException("dfa must not be null");
		}
		if (boundaries == null || boundaries.length < 1 || boundaries.length > 256 || boundaries[0] != 128) {
			throw new IllegalArgumentException("invalid AOT minterm boundaries");
		}
		for (int i = 0; i < boundaries.length; i++) {
			int b = boundaries[i];
			if (b < 128 || b > Character.MAX_CODE_POINT || (i > 0 && b <= boundaries[i - 1])) {
				throw new IllegalArgumentException("AOT minterm boundaries must be strictly ascending in [128..0x10FFFF]");
			}
		}
		LexerModeMinterms minterms = LexerModeMinterms.fromAotBoundaries(boundaries);
		return new LexerMintermEdgeCache(minterms, dfa, null, 0);
	}

	/**
	 * Internal runtime bridge: publishes an immutable AOT v2 {@code EF8}
	 * non-ASCII sidecar for {@code modeIndex} so it survives
	 * {@link ATN#clearDFA()} ({@code NG4}).
	 *
	 * @param dfa lexer mode DFA
	 * @param modeIndex resolved lexer mode index
	 * @param sidecar immutable {@code NonAsciiSidecar} instance
	 * @return {@code true} if published into a current registry
	 * @since 4.13.2.25
	 */
	public static boolean publishAotNonAsciiSidecar(@NotNull DFA dfa, int modeIndex, @Nullable Object sidecar) {
		if (!isValidNonAsciiSidecar(sidecar)) {
			return false;
		}
		ATN atn = dfa != null && dfa.atnStartState != null ? dfa.atnStartState.atn : null;
		AtnOptRegistry reg = atn != null ? atn.optRegistry : null;
		return reg != null && AtnAotRegistrySupport.publishAotNonAsciiSidecar(reg, modeIndex, sidecar);
	}

	/**
	 * Internal runtime bridge: atomically publishes a decoded AOT v2
	 * {@code FlatLexerTable} and its optional {@code EF8} non-ASCII sidecar
	 * under a single registry lock so concurrent readers never observe the
	 * table before its sidecar ({@code NG4}).
	 *
	 * @param dfa lexer mode DFA
	 * @param modeIndex resolved lexer mode index
	 * @param table decoded {@code FlatLexerTable}, or {@code null} if ineligible
	 * @param sidecar immutable {@code NonAsciiSidecar}, or {@code null}
	 * @return canonical published slot value for {@code modeIndex}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Object publishAotLexerTableAndSidecar(@NotNull DFA dfa,
														int modeIndex,
														@Nullable Object table,
														@Nullable Object sidecar)
	{
		if (dfa == null || !isValidNonAsciiSidecar(sidecar)
				|| (table != null && (!"org.antlr.v4.runtime.dfa.FlatLexerTable".equals(table.getClass().getName())
					|| table.getClass().getClassLoader() != LexerMintermEdgeCache.class.getClassLoader()))) {
			return null;
		}
		ATN atn = dfa.atnStartState != null ? dfa.atnStartState.atn : null;
		AtnOptRegistry reg = atn != null ? atn.optRegistry : null;
		return reg != null ? AtnAotRegistrySupport.publishAotLexerTableAndSidecar(reg, modeIndex, table, sidecar) : null;
	}

	/**
	 * Internal runtime bridge: statically proves whether lexer {@link DFAState}
	 * {@code state} cannot transition on {@link org.antlr.v4.runtime.IntStream#EOF},
	 * delegating to the single canonical proof in {@link ColdDfaSupport#isStaticEofError}.
	 *
	 * @param state lexer DFA state to inspect
	 * @return {@code true} iff {@code EOF} is statically guaranteed to reach
	 *         {@link ATNSimulator#ERROR}
	 * @since 4.13.2.25
	 */
	public static boolean isStaticEofError(@Nullable DFAState state) {
		return state != null && ColdDfaSupport.isStaticEofError(state);
	}
}
