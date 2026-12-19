/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private bridge extracting {@link ATN} table footprints for
 * {@link DfaStats} while keeping {@link ATN} compact.
 */
final class AtnStatsHelper {

	private static final long LL1_TABLE_WRAPPER_BYTES = 32L;
	private static final long PRECEDENCE_TABLE_WRAPPER_BYTES = 24L;

	private AtnStatsHelper() {
	}

	@NotNull
	static DfaStats collect(@NotNull ATN atn, @Nullable String[] names) {
		boolean lexer = atn.grammarType == ATNType.LEXER;
		DFA[] dfas = lexer ? atn.modeToDFA : atn.decisionToDFA;
		return DfaStats.fromDfas(dfas, lexer, names, atn.getContextCacheSize(),
			ll1TableBytes(atn), precedenceTableBytes(atn));
	}

	private static long ll1TableBytes(@NotNull ATN atn) {
		ATN.Ll1Table table = atn.ll1Table;
		if (table == null) {
			return 0L;
		}
		return LL1_TABLE_WRAPPER_BYTES + align8(16L + table.dense.length);
	}

	private static long precedenceTableBytes(@NotNull ATN atn) {
		ATN.PrecedenceTable[] tables = atn.precedenceLL1;
		if (tables == null) {
			return 0L;
		}
		long bytes = align8(16L + (long) tables.length * 4L);
		for (int i = 0; i < tables.length; i++) {
			ATN.PrecedenceTable t = tables[i];
			if (t != null) {
				bytes += PRECEDENCE_TABLE_WRAPPER_BYTES + align8(16L + t.data.length);
			}
		}
		return bytes;
	}

	private static long align8(long bytes) {
		return (bytes + 7L) & ~7L;
	}
}
