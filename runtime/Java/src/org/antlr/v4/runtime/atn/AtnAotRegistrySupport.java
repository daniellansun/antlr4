/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;

/**
 * Cold AOT parser-DFA decode and ATN invalidation teardown helper extracted
 * from {@link AtnOptRegistry} ({@code NG0}) so {@link AtnOptRegistry} remains
 * well below 1,000 LOC and default runs without AOT parser tables load zero
 * extra classes.
 */
final class AtnAotRegistrySupport {

	private AtnAotRegistrySupport() {
	}

	static void ensureAotParserDecoded(AtnOptRegistry reg) {
		synchronized (reg) {
			if (reg.aotParserTables != null || reg.dropped || !reg.isCurrent()) {
				return;
			}
			Object src = reg.aotParserSource;
			reg.aotParserSource = null;
			if (!(src instanceof StaticParserDfaSupport.BlobSource)) {
				reg.aotPrecedenceTables = new StaticParserDfaDecoder.PrecedenceAotEntry[0];
				reg.aotParserTables = new FlatParserDfaTable[0];
				reg.aotParserRegistered = false;
				return;
			}
			StaticParserDfaDecoder.DecodedParserBundle bundle =
				StaticParserDfaDecoder.decode(reg.atn, (StaticParserDfaSupport.BlobSource) src);
			if (reg.dropped || !reg.isCurrent()) {
				return;
			}
			if (bundle == null) {
				reg.aotPrecedenceTables = new StaticParserDfaDecoder.PrecedenceAotEntry[0];
				reg.aotParserTables = new FlatParserDfaTable[0];
				reg.aotParserRegistered = false;
				return;
			}
			// Always publish aotPrecedenceTables before aotParserTables so readers seeing
			// non-null aotParserTables are guaranteed a non-null aotPrecedenceTables.
			reg.aotPrecedenceTables = bundle.precedenceEntries;
			reg.aotParserTables = bundle.nonPrecTables;
			reg.flatTables = seedFlatTablesFromAot(bundle.nonPrecTables, reg.flatTables);
		}
	}

	static FlatParserDfaTable[] seedFlatTablesFromAot(FlatParserDfaTable[] aot, FlatParserDfaTable[] existing) {
		if (aot == null || aot.length == 0) {
			return existing;
		}
		boolean any = false;
		for (int i = 0; i < aot.length; i++) {
			if (aot[i] != null) {
				any = true;
				break;
			}
		}
		if (!any) {
			return existing;
		}
		if (existing == null) {
			return java.util.Arrays.copyOf(aot, aot.length);
		}
		int len = Math.max(existing.length, aot.length);
		FlatParserDfaTable[] next = java.util.Arrays.copyOf(existing, len);
		for (int i = 0; i < aot.length; i++) {
			if (next[i] == null && aot[i] != null) {
				next[i] = aot[i];
			}
		}
		return next;
	}

	static boolean publishAotNonAsciiSidecar(AtnOptRegistry reg, int mode, Object sidecar) {
		synchronized (reg) {
			if (mode < 0 || reg.dropped || !reg.isCurrent()) {
				return false;
			}
			return publishAotNonAsciiSidecarLocked(reg, mode, sidecar);
		}
	}

	private static boolean publishAotNonAsciiSidecarLocked(AtnOptRegistry reg, int mode, Object sidecar) {
		Object[] cur = reg.aotNonAsciiSidecars;
		int n = Math.max(cur != null ? cur.length : 0,
			Math.max(mode + 1, reg.atn.modeToDFA != null ? reg.atn.modeToDFA.length : 0));
		Object[] next = cur != null ? java.util.Arrays.copyOf(cur, n) : new Object[n];
		next[mode] = sidecar;
		reg.aotNonAsciiSidecars = next;
		return reg.publishNonAsciiSidecar(mode, sidecar);
	}

	static Object publishAotLexerTableAndSidecar(AtnOptRegistry reg, int mode, Object table, Object sidecar) {
		if (mode < 0) {
			return null;
		}
		Object value = table != null ? table : AtnOptRegistry.NO_AOT_LEXER_TABLE;
		synchronized (reg) {
			if (reg.dropped || !reg.isCurrent()) {
				return null;
			}
			Object[] cur = reg.aotLexerTables;
			if (cur != null && mode < cur.length && cur[mode] != null) {
				return cur[mode];
			}
			// Publish EF8 sidecar strictly before publishing aotLexerTables so concurrent
			// readers attaching the table immediately observe its non-ASCII sidecar.
			if (table != null && sidecar != null) {
				publishAotNonAsciiSidecarLocked(reg, mode, sidecar);
			}
			int newLen = Math.max(mode + 1, cur != null ? cur.length : reg.atn.modeToStartState.size());
			Object[] next = cur != null ? java.util.Arrays.copyOf(cur, newLen) : new Object[newLen];
			next[mode] = value;
			reg.aotLexerTables = next;
			return value;
		}
	}

	static Object[] seedNonAsciiSidecarsFromAot(Object[] aot) {
		if (aot == null || aot.length == 0) {
			return AtnOptRegistry.EMPTY_SLOTS;
		}
		return java.util.Arrays.copyOf(aot, aot.length);
	}

	static void resetKeywordModeDfas(AtnOptRegistry reg) {
		FlatParserDfaTable.FlatParserState fp;
		synchronized (reg) {
			reg.dropped = true;
			reg.modeMintermEdges = AtnOptRegistry.EMPTY_MINTERM_EDGES;
			reg.nonAsciiTables = AtnOptRegistry.EMPTY_SLOTS;
			reg.aotNonAsciiSidecars = null;
			reg.flatAtnQuiescent = false;
			reg.flatGlobalWarmHits = 0;
			reg.flatTables = null;
			reg.flatParserGuards = null;
			fp = reg.flatParserState;
			reg.flatParserState = null;
			if (reg.dfaEvictor != null) {
				reg.dfaEvictor = null;
				DfaEvictor.updateActiveEvictorCount(true, false);
			}
			reg.singleFlight = null;
			reg.lexerModePredFree = null;
			reg.lexerAllModesLineFree = 0;
			Object[] prevAotLexers = reg.aotLexerTables;
			reg.aotLexerRegistered = false;
			reg.aotParserRegistered = false;
			reg.aotLexerSource = null;
			reg.aotLexerTables = null;
			reg.aotParserSource = null;
			reg.aotParserTables = null;
			reg.aotPrecedenceTables = null;
			clearModeDfas(reg, prevAotLexers);
		}
		if (fp != null) {
			fp.clearAll();
		}
	}

	private static void clearModeDfas(AtnOptRegistry reg, Object[] prevAotLexers) {
		Object[] tables = reg.modeKeywordTables;
		DFA[] dfas = reg.atn.modeToDFA;
		if (dfas == null) {
			return;
		}
		boolean[] cleared = new boolean[dfas.length];
		Object m0 = reg.mode0KeywordTable;
		if (m0 != null && m0 != AtnOptRegistry.NO_KEYWORD_TABLE && dfas.length > 0 && dfas[0] != null) {
			dfas[0].clear();
			cleared[0] = true;
		}
		for (int m = 0, n = Math.min(tables.length, dfas.length); m < n; m++) {
			Object table = tables[m];
			if (!cleared[m] && table != null && table != AtnOptRegistry.NO_KEYWORD_TABLE && dfas[m] != null) {
				dfas[m].clear();
				cleared[m] = true;
			}
		}
		if (prevAotLexers != null) {
			for (int m = 0, n = Math.min(prevAotLexers.length, dfas.length); m < n; m++) {
				Object t = prevAotLexers[m];
				if (!cleared[m] && t != null && t != AtnOptRegistry.NO_AOT_LEXER_TABLE && dfas[m] != null) {
					dfas[m].clear();
					cleared[m] = true;
				}
			}
		}
	}
}
