/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Lazily created per-{@link ATN} registry of cold, optional, ATN-derived
 * optimization caches, reached through the single
 * {@link ATN#getOptRegistry()} reference so new caches never add fields to
 * {@link ATN}, {@link DFA}, or {@link org.antlr.v4.runtime.dfa.DFAState}.
 *
 * <p><strong>Lifecycle.</strong> {@link ATNCacheSupport#getOrCreateOptRegistry}
 * constructs and installs the registry under {@code ATN.shadowFullDfaLock};
 * {@link ATN#invalidateClosureTables()} detaches it under the same lock via
 * {@link ATNCacheSupport#dropOptRegistry}. Registry identity is therefore the
 * staleness token: a slot build that started before a structural mutation
 * publishes only while {@link #isCurrent()} still holds, so an invalidated
 * registry can never repopulate the live {@link ATN}.</p>
 *
 * <p><strong>Slots.</strong> Every slot is a {@code volatile} field written
 * once per registry lifetime under this registry's monitor (winner takes all)
 * and read lock-free. Slots hold only ATN-static data that survives
 * {@link ATN#clearDFA()}:</p>
 * <ul>
 *   <li>{@link #fixedLiterals}: ATN-proved fixed lexer literal texts indexed
 *       by token type ({@code F22-TEXT}).</li>
 *   <li>{@link #modeKeywordTables}: per-mode keyword tables, or
 *       {@link #NO_KEYWORD_TABLE} for ineligible modes ({@code F02-KW}).
 *       Because mode DFAs built while a keyword table is active omit the
 *       factored keyword rules, {@link #resetKeywordModeDfas()} clears those
 *       mode DFAs when the registry is dropped.</li>
 * </ul>
 *
 * <p>Future slots follow the same protocol (one {@code volatile} field, a
 * lock-free getter, and an {@link #isCurrent()}-checked publisher); slots
 * derived from DFA contents must additionally be reset by
 * {@link ATN#clearDFA()}.</p>
 *
 * <p>Package-private internal runtime support; never exposed on any public or
 * protected signature.</p>
 */
final class AtnOptRegistry {
	/** Published keyword-table slot value for modes proven ineligible. */
	static final Object NO_KEYWORD_TABLE = new Object();

	private static final Object[] EMPTY_SLOTS = new Object[0];

	@NotNull
	final ATN atn;

	/** {@link ATN#structuralEpoch()} observed when this registry was installed. */
	final int structuralEpoch;

	/**
	 * Fixed literal text per token type, or {@code null} until first built.
	 * Never mutated after publication.
	 */
	@Nullable
	volatile String[] fixedLiterals;

	/**
	 * Copy-on-write per-mode keyword table slots: {@code null} (not computed),
	 * {@link #NO_KEYWORD_TABLE} (ineligible), or the published table.
	 */
	@NotNull
	volatile Object[] modeKeywordTables = EMPTY_SLOTS;

	/** Set under {@code synchronized (this)} once {@link #resetKeywordModeDfas()} has detached this registry. */
	private boolean dropped;

	AtnOptRegistry(@NotNull ATN atn, int structuralEpoch) {
		this.atn = atn;
		this.structuralEpoch = structuralEpoch;
	}

	/**
	 * Returns whether this registry is still installed on {@link #atn} for the
	 * structural epoch it was created in.
	 *
	 * @return {@code true} if slot publication remains visible through the ATN
	 */
	boolean isCurrent() {
		return atn.optRegistry == this && atn.structuralEpoch() == structuralEpoch;
	}

	/**
	 * Returns the ATN-proved fixed literal text for {@code tokenType}, building
	 * the literal table once on first use ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param tokenType the token type to look up
	 * @return the fixed literal text, or {@code null} if {@code tokenType} is
	 *         out of range or not a fixed literal
	 */
	@Nullable
	String getFixedLiteral(int tokenType) {
		String[] lits = fixedLiterals;
		if (lits == null) {
			lits = buildFixedLiterals();
		}
		return tokenType > 0 && tokenType < lits.length ? lits[tokenType] : null;
	}

	@NotNull
	private synchronized String[] buildFixedLiterals() {
		String[] cur = fixedLiterals;
		if (cur != null) {
			return cur;
		}
		String[] built = FixedLiteralAnalyzer.build(atn);
		if (isCurrent()) {
			fixedLiterals = built;
		}
		return built;
	}

	/**
	 * Returns the published keyword-table slot for {@code mode}.
	 *
	 * @param mode the lexer mode
	 * @return {@code null} if not yet computed (or {@code mode} is out of
	 *         range), {@link #NO_KEYWORD_TABLE} if the mode is ineligible, or
	 *         the published table
	 */
	@Nullable
	Object getKeywordTableSlot(int mode) {
		Object[] tables = modeKeywordTables;
		return mode >= 0 && mode < tables.length ? tables[mode] : null;
	}

	/**
	 * Publishes the keyword table for {@code mode} unless another thread won
	 * the race or this registry has been invalidated/dropped.
	 *
	 * @param mode the lexer mode ({@code >= 0})
	 * @param table the computed table, or {@code null} if the mode is ineligible
	 * @return the canonical slot value: {@link #NO_KEYWORD_TABLE} when this
	 *         registry is no longer {@linkplain #isCurrent() current} or has
	 *         already been dropped, the previously published value if one
	 *         exists, otherwise {@code table} (or {@link #NO_KEYWORD_TABLE} when
	 *         {@code table} is {@code null})
	 * @throws IllegalArgumentException if {@code mode < 0}
	 */
	@NotNull
	synchronized Object publishKeywordTable(int mode, @Nullable Object table) {
		if (mode < 0) {
			throw new IllegalArgumentException("mode must be non-negative");
		}
		if (dropped || !isCurrent()) {
			return NO_KEYWORD_TABLE;
		}
		Object[] cur = modeKeywordTables;
		if (mode < cur.length && cur[mode] != null) {
			return cur[mode];
		}
		Object value = table != null ? table : NO_KEYWORD_TABLE;
		Object[] next = Arrays.copyOf(cur, Math.max(cur.length, Math.max(mode + 1, atn.modeToDFA.length)));
		next[mode] = value;
		modeKeywordTables = next;
		return value;
	}

	/**
	 * Marks this registry dropped and clears every mode DFA whose keyword table
	 * was published as a real table, because such DFAs were built with the
	 * factored keyword rules suppressed. Synchronized with
	 * {@link #publishKeywordTable} (and always invoked outside
	 * {@code ATN.shadowFullDfaLock}) so a concurrent publication either lands
	 * before the clear and is wiped, or observes {@code dropped == true} and
	 * returns {@link #NO_KEYWORD_TABLE}.
	 */
	synchronized void resetKeywordModeDfas() {
		dropped = true;
		Object[] tables = modeKeywordTables;
		DFA[] dfas = atn.modeToDFA;
		for (int m = 0, n = Math.min(tables.length, dfas.length); m < n; m++) {
			Object table = tables[m];
			if (table != null && table != NO_KEYWORD_TABLE && dfas[m] != null) {
				dfas[m].clear();
			}
		}
	}
}
