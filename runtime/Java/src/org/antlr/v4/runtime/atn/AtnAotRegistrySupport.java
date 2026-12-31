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

	/**
	 * Lazily allocated cold holder for opt-in {@code EF9} AOT lexer/parser
	 * sources and decoded tables. Keeps default {@link AtnOptRegistry}
	 * instances compact ({@code 80 B} COOPS) and loads zero AOT classes when
	 * AOT static DFAs are disabled.
	 */
	static final class AotState {
		volatile boolean aotLexerRegistered;
		volatile boolean aotParserRegistered;
		volatile Object aotLexerSource;
		volatile Object[] aotLexerTables;
		volatile Object[] aotNonAsciiSidecars;
		volatile Object aotParserSource;
		volatile FlatParserDfaTable[] aotParserTables;
		volatile StaticParserDfaDecoder.PrecedenceAotEntry[] aotPrecedenceTables;
	}

	private AtnAotRegistrySupport() {
	}

	private static AotState getOrCreateAotStateLocked(AtnOptRegistry reg) {
		Object cur = reg.aotState;
		if (cur instanceof AotState) {
			return (AotState) cur;
		}
		AotState created = new AotState();
		reg.aotState = created;
		return created;
	}

	static boolean isAotLexerRegistered(Object aotStateObj) {
		return aotStateObj instanceof AotState && ((AotState) aotStateObj).aotLexerRegistered;
	}

	static boolean isAotParserRegistered(Object aotStateObj) {
		return aotStateObj instanceof AotState && ((AotState) aotStateObj).aotParserRegistered;
	}

	static Object getAotLexerSource(Object aotStateObj) {
		return aotStateObj instanceof AotState ? ((AotState) aotStateObj).aotLexerSource : null;
	}

	static Object getAotLexerTable(Object aotStateObj, int mode) {
		if (!(aotStateObj instanceof AotState)) {
			return null;
		}
		Object[] arr = ((AotState) aotStateObj).aotLexerTables;
		return (arr != null && mode >= 0 && mode < arr.length) ? arr[mode] : null;
	}

	static Object getAotNonAsciiSidecar(Object aotStateObj, int mode) {
		if (!(aotStateObj instanceof AotState)) {
			return null;
		}
		Object[] arr = ((AotState) aotStateObj).aotNonAsciiSidecars;
		return (arr != null && mode >= 0 && mode < arr.length) ? arr[mode] : null;
	}

	static FlatParserDfaTable getAotParserTable(Object aotStateObj, int decision) {
		if (!(aotStateObj instanceof AotState)) {
			return null;
		}
		FlatParserDfaTable[] arr = ((AotState) aotStateObj).aotParserTables;
		return (arr != null && decision >= 0 && decision < arr.length) ? arr[decision] : null;
	}

	static Object[] seedNonAsciiOnClear(Object aotStateObj) {
		if (!(aotStateObj instanceof AotState)) {
			return null;
		}
		Object[] aot = ((AotState) aotStateObj).aotNonAsciiSidecars;
		return aot != null ? seedNonAsciiSidecarsFromAot(aot) : null;
	}

	static FlatParserDfaTable[] seedFlatTablesOnClear(Object aotStateObj) {
		if (!(aotStateObj instanceof AotState)) {
			return null;
		}
		FlatParserDfaTable[] aot = ((AotState) aotStateObj).aotParserTables;
		return aot != null ? seedFlatTablesFromAot(aot, null) : null;
	}

	static void registerAotLexerSource(AtnOptRegistry reg, Object source) {
		synchronized (reg) {
			if (reg.dropped || !reg.isCurrent()) {
				return;
			}
			AotState st = getOrCreateAotStateLocked(reg);
			st.aotLexerSource = source;
			st.aotLexerTables = null;
			st.aotNonAsciiSidecars = null;
			st.aotLexerRegistered = true;
		}
	}

	static void registerAotParserSource(AtnOptRegistry reg, Object source) {
		synchronized (reg) {
			if (reg.dropped || !reg.isCurrent()) {
				return;
			}
			AotState st = getOrCreateAotStateLocked(reg);
			st.aotParserSource = source;
			st.aotParserTables = null;
			st.aotPrecedenceTables = null;
			st.aotParserRegistered = true;
			AtnOptRegistry.anyAotParserRegistered = true;
		}
	}

	static FlatParserDfaTable getOrDecodeAotParserTable(AtnOptRegistry reg, Object stObj, int decision) {
		if (decision < 0 || !(stObj instanceof AotState)) {
			return null;
		}
		AotState st = (AotState) stObj;
		FlatParserDfaTable[] arr = st.aotParserTables;
		if (arr == null) {
			if (!st.aotParserRegistered) {
				return null;
			}
			ensureAotParserDecoded(reg);
			arr = st.aotParserTables;
		}
		return (arr != null && decision < arr.length) ? arr[decision] : null;
	}

	static StaticParserDfaDecoder.PrecedenceAotEntry getOrDecodeAotPrecedenceEntry(
			AtnOptRegistry reg, Object stObj, int decision) {
		if (decision < 0 || !(stObj instanceof AotState)) {
			return null;
		}
		AotState st = (AotState) stObj;
		StaticParserDfaDecoder.PrecedenceAotEntry[] arr = st.aotPrecedenceTables;
		if (arr == null) {
			if (!st.aotParserRegistered) {
				return null;
			}
			ensureAotParserDecoded(reg);
			arr = st.aotPrecedenceTables;
		}
		return (arr != null && decision < arr.length) ? arr[decision] : null;
	}

	static void ensureAotParserDecoded(AtnOptRegistry reg) {
		synchronized (reg) {
			if (!(reg.aotState instanceof AotState) || reg.dropped || !reg.isCurrent()) {
				return;
			}
			AotState st = (AotState) reg.aotState;
			if (st.aotParserTables != null) {
				return;
			}
			Object src = st.aotParserSource;
			st.aotParserSource = null;
			if (!(src instanceof StaticParserDfaSupport.BlobSource)) {
				st.aotPrecedenceTables = new StaticParserDfaDecoder.PrecedenceAotEntry[0];
				st.aotParserTables = new FlatParserDfaTable[0];
				st.aotParserRegistered = false;
				return;
			}
			StaticParserDfaDecoder.DecodedParserBundle bundle =
				StaticParserDfaDecoder.decode(reg.atn, (StaticParserDfaSupport.BlobSource) src);
			if (reg.dropped || !reg.isCurrent()) {
				return;
			}
			if (bundle == null) {
				st.aotPrecedenceTables = new StaticParserDfaDecoder.PrecedenceAotEntry[0];
				st.aotParserTables = new FlatParserDfaTable[0];
				st.aotParserRegistered = false;
				return;
			}
			// Always publish aotPrecedenceTables before aotParserTables so readers seeing
			// non-null aotParserTables are guaranteed a non-null aotPrecedenceTables.
			st.aotPrecedenceTables = bundle.precedenceEntries;
			st.aotParserTables = bundle.nonPrecTables;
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
		AotState st = getOrCreateAotStateLocked(reg);
		Object[] cur = st.aotNonAsciiSidecars;
		int n = Math.max(cur != null ? cur.length : 0,
			Math.max(mode + 1, reg.atn.modeToDFA != null ? reg.atn.modeToDFA.length : 0));
		Object[] next = cur != null ? java.util.Arrays.copyOf(cur, n) : new Object[n];
		next[mode] = sidecar;
		st.aotNonAsciiSidecars = next;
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
			AotState st = getOrCreateAotStateLocked(reg);
			Object[] cur = st.aotLexerTables;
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
			st.aotLexerTables = next;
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
			reg.flatAtnQuiescent = false;
			reg.flatGlobalWarmHits = 0;
			reg.flatTables = null;
			reg.flatParserGuards = null;
			fp = reg.flatParserState;
			reg.flatParserState = null;
			reg.dfaEvictor = null;
			reg.singleFlight = null;
			reg.lexerModePredFree = null;
			reg.lexerAllModesLineFree = 0;
			Object[] prevAotLexers = null;
			Object stObj = reg.aotState;
			reg.aotState = null;
			if (stObj instanceof AotState) {
				AotState st = (AotState) stObj;
				prevAotLexers = st.aotLexerTables;
				st.aotLexerRegistered = false;
				st.aotParserRegistered = false;
				st.aotLexerSource = null;
				st.aotLexerTables = null;
				st.aotNonAsciiSidecars = null;
				st.aotParserSource = null;
				st.aotParserTables = null;
				st.aotPrecedenceTables = null;
			}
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
