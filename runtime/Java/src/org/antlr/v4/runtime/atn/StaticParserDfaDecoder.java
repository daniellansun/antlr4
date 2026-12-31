/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.ByteArrayOutputStream;
import java.util.Base64;

/**
 * Package-private streaming Base64 + RLE/zigzag-LEB128 decoder and cold-entry
 * dispatcher for opt-in {@code -static-parser-dfa} bounded hybrid parser SLL
 * and precedence cutoff-class tables ({@code EF9}).
 *
 * <p>Tables are decoded lazily once on first cold prediction, anchored on
 * {@link AtnOptRegistry}, retained across {@link ATN#clearDFA()}, and released
 * strictly on {@link ATN#invalidateClosureTables()}. All error and truncated
 * frontier transitions encode {@link FlatParserDfaTable#EDGE_BAIL} ({@code -1})
 * so {@code NoViableAltException.getDeadEndConfigs()},
 * {@link ProfilingATNSimulator}, {@code reportAmbiguities}, and
 * {@link PredictionMode#LL_EXACT_AMBIG_DETECTION} maintain 100% parity.</p>
 */
final class StaticParserDfaDecoder {

	static final byte MAGIC_0 = 0x41; // 'A'
	static final byte MAGIC_1 = 0x50; // 'P'
	static final byte FORMAT_VERSION = 1;

	private static final int MAX_DECODED_BYTES = 8 * 1024 * 1024;
	private static final int MAX_SEGMENTS = 256;
	private static final int MAX_SINGLE_SEGMENT_BASE64_CHARS = ((MAX_DECODED_BYTES / 3) + 2) * 4;
	private static final long MAX_EXPANDED_TABLE_BYTES = 16L * 1024L * 1024L;
	private static final int MAX_CUTOFFS = 64;

	/**
	 * Immutable per-decision precedence cutoff-class lookup entry mapping
	 * runtime {@code prec = parser._defaultPrecedence()} into a deduplicated
	 * {@link FlatParserDfaTable}.
	 */
	static final class PrecedenceAotEntry {
		/** Strictly descending precedence cutoffs ({@code cutoffs[0] > cutoffs[1] > ...}). */
		@NotNull final int[] cutoffs;
		/** Bucket-to-table index ({@code 1..tables.length}, or {@code 0} for bail). */
		@NotNull final byte[] bucketToTable;
		/** Deduplicated cutoff-class flat tables. */
		@NotNull final FlatParserDfaTable[] tables;

		PrecedenceAotEntry(@NotNull int[] cutoffs,
						   @NotNull byte[] bucketToTable,
						   @NotNull FlatParserDfaTable[] tables)
		{
			this.cutoffs = cutoffs;
			this.bucketToTable = bucketToTable;
			this.tables = tables;
		}

		@Nullable
		FlatParserDfaTable lookupForPrecedence(int prec) {
			final int[] c = this.cutoffs;
			int bucket = c.length;
			for (int i = 0; i < c.length; i++) {
				if (prec > c[i]) {
					bucket = i;
					break;
				}
			}
			int idx = this.bucketToTable[bucket] & 0xFF;
			return idx > 0 && idx <= this.tables.length ? this.tables[idx - 1] : null;
		}
	}

	/** Decoded bundle stored onto {@link AtnOptRegistry}. */
	static final class DecodedParserBundle {
		@NotNull final FlatParserDfaTable[] nonPrecTables;
		@NotNull final PrecedenceAotEntry[] precedenceEntries;

		DecodedParserBundle(@NotNull FlatParserDfaTable[] nonPrecTables,
							@NotNull PrecedenceAotEntry[] precedenceEntries)
		{
			this.nonPrecTables = nonPrecTables;
			this.precedenceEntries = precedenceEntries;
		}
	}

	private final byte[] buf;
	private int pos;
	private long expandedTableBytes;

	private StaticParserDfaDecoder(@NotNull byte[] buf) {
		this.buf = buf;
		this.pos = 0;
		this.expandedTableBytes = 0L;
	}

	/**
	 * Cold-entry AOT prediction hook called strictly when {@code warmS0 == null}
	 * in {@link ParserATNSimulator#adaptivePredictAfterLl1}. Callers pre-gate on
	 * {@link AtnOptRegistry#anyAotParserRegistered} so this class is never
	 * loaded when {@code -static-parser-dfa} is disabled.
	 *
	 * @return predicted alternative ({@code > 0}), or {@code 0} to fall back
	 *         to live ATN/DFA execution
	 */
	static int tryPredictCold(@NotNull ParserATNSimulator sim,
							  @NotNull DFA dfa,
							  @NotNull TokenStream input,
							  @Nullable ParserRuleContext outerContext,
							  int la,
							  int prec)
	{
		AtnOptRegistry reg = sim.atn.optRegistry;
		if (reg == null || !reg.isAotParserRegistered()) {
			return 0;
		}
		if (!sim.isBaseSimulator || sim.enable_global_context_dfa || sim.reportAmbiguities
				|| ParserATNSimulator.debug || ParserATNSimulator.dfa_debug
				|| sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION) {
			return 0;
		}
		final boolean precedence = dfa.isPrecedenceDfa();
		final FlatParserDfaTable tbl;
		if (!precedence) {
			tbl = reg.getOrDecodeAotParserTable(dfa.decision);
		}
		else {
			if (sim.parser == null || prec < 0
					|| outerContext == null || outerContext.isEmpty() || outerContext.getParent() == null) {
				return 0;
			}
			PrecedenceAotEntry entry = reg.getOrDecodeAotPrecedenceEntry(dfa.decision);
			tbl = entry != null ? entry.lookupForPrecedence(prec) : null;
		}
		if (tbl == null || tbl == FlatParserDfaTable.SKIP) {
			return 0;
		}
		boolean allowSllConflict = (outerContext == null || dfa.isSllDecision()
			|| sim.predictionMode == PredictionMode.SLL);
		return walkTable(tbl, input, la, allowSllConflict);
	}

	/**
	 * Warm-DFA cold-edge AOT hook called from cold
	 * {@link ParserATNSimulator#execDFASllWarmSlow} strictly when
	 * {@code target == null} and {@link AtnOptRegistry#anyAotParserRegistered}
	 * is {@code true}. Eliminates the cold-edge continuity cliff on both
	 * non-precedence and precedence decisions after an initial AOT bailout.
	 */
	static int tryPredictWarmMiss(@NotNull ParserATNSimulator sim,
								  @NotNull DFA dfa,
								  @NotNull TokenStream input,
								  @Nullable ParserRuleContext outerContext,
								  boolean ctxSensitive)
	{
		AtnOptRegistry reg = sim.atn.optRegistry;
		if (reg == null || !reg.isAotParserRegistered()) {
			return 0;
		}
		if (!sim.isBaseSimulator || sim.enable_global_context_dfa || sim.reportAmbiguities
				|| ParserATNSimulator.debug || ParserATNSimulator.dfa_debug
				|| sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION) {
			return 0;
		}
		final FlatParserDfaTable tbl;
		if (!dfa.isPrecedenceDfa()) {
			tbl = reg.getOrDecodeAotParserTable(dfa.decision);
		}
		else {
			if (sim.parser == null || outerContext == null || outerContext.isEmpty() || outerContext.getParent() == null) {
				return 0;
			}
			int prec = sim.parser._defaultPrecedence();
			if (prec < 0) {
				return 0;
			}
			PrecedenceAotEntry entry = reg.getOrDecodeAotPrecedenceEntry(dfa.decision);
			tbl = entry != null ? entry.lookupForPrecedence(prec) : null;
		}
		if (tbl == null || tbl == FlatParserDfaTable.SKIP) {
			return 0;
		}
		return walkTable(tbl, input, input.LA(1), !ctxSensitive || sim.predictionMode == PredictionMode.SLL || dfa.isSllDecision());
	}

	/**
	 * Cold-entry AOT fast-SLL hook for {@code tryFastSll} / {@code -flat-cst}
	 * when {@code s0 == null} (non-precedence decisions only, since
	 * {@code tryFastSll} has no {@code outerContext} for precedence entry-frame
	 * validation).
	 */
	static int tryFastSllCold(@NotNull ParserATNSimulator sim,
							  @NotNull DFA dfa,
							  @NotNull TokenStream input,
							  int la)
	{
		AtnOptRegistry reg = sim.atn.optRegistry;
		if (reg == null || !reg.isAotParserRegistered() || dfa.isPrecedenceDfa()) {
			return 0;
		}
		if (!sim.isBaseSimulator || sim.enable_global_context_dfa || sim.reportAmbiguities
				|| ParserATNSimulator.debug || ParserATNSimulator.dfa_debug
				|| sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION) {
			return 0;
		}
		FlatParserDfaTable tbl = reg.getOrDecodeAotParserTable(dfa.decision);
		if (tbl == null || tbl == FlatParserDfaTable.SKIP) {
			return 0;
		}
		boolean allowSllConflict = (sim.predictionMode == PredictionMode.SLL || dfa.isSllDecision());
		return walkTable(tbl, input, la, allowSllConflict);
	}

	private static int walkTable(@NotNull FlatParserDfaTable tbl,
								 @NotNull TokenStream input,
								 int la,
								 boolean allowSllConflict)
	{
		if (input.getClass() == CommonTokenStream.class) {
			int res = tbl.walkMulti((CommonTokenStream) input, la, input.index(), allowSllConflict);
			return res > 0 ? res : 0;
		}
		final short[] stArr = tbl.startTrans;
		int idx = la + 1;
		if (idx < 0 || idx >= stArr.length) {
			return 0;
		}
		int st = stArr[idx];
		if (st <= -2) {
			if (st >= -FlatParserDfaTable.SLL_CONFLICT_BIAS) {
				return -(st + 1);
			}
			return allowSllConflict ? -(st + FlatParserDfaTable.SLL_CONFLICT_BIAS) : 0;
		}
		return 0;
	}

	@Nullable
	static DecodedParserBundle decode(@NotNull ATN atn, @NotNull StaticParserDfaSupport.BlobSource source) {
		byte[] raw = decodeBase64Segments(source);
		if (raw == null || raw.length < 4 || raw[0] != MAGIC_0 || raw[1] != MAGIC_1 || raw[2] != FORMAT_VERSION) {
			return null;
		}
		StaticParserDfaDecoder dec = new StaticParserDfaDecoder(raw);
		dec.pos = 3;
		int maxTok = dec.readUInt();
		int decCount = dec.readUInt();
		if (dec.pos > raw.length || maxTok != atn.maxTokenType || decCount != atn.decisionToState.size()
				|| maxTok < 0 || maxTok > FlatParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE) {
			return null;
		}
		int alphaLen = maxTok + 2;
		FlatParserDfaTable[] nonPrec = new FlatParserDfaTable[decCount];
		PrecedenceAotEntry[] precEntries = new PrecedenceAotEntry[decCount];

		int numNonPrec = dec.readUInt();
		if (dec.pos > raw.length || numNonPrec < 0 || numNonPrec > decCount) {
			return null;
		}
		for (int i = 0; i < numNonPrec; i++) {
			int d = dec.readUInt();
			if (dec.pos > raw.length || d < 0 || d >= decCount || nonPrec[d] != null) {
				return null;
			}
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision)) {
				return null;
			}
			int numAlts = ds.getNumberOfTransitions();
			FlatParserDfaTable tbl = dec.decodeFlatTable(alphaLen, numAlts);
			if (tbl == null) {
				return null;
			}
			nonPrec[d] = tbl;
		}

		int numPrec = dec.readUInt();
		if (dec.pos > raw.length || numPrec < 0 || numPrec > decCount) {
			return null;
		}
		for (int i = 0; i < numPrec; i++) {
			int d = dec.readUInt();
			int numCutoffs = dec.readUInt();
			if (dec.pos > raw.length || d < 0 || d >= decCount
					|| nonPrec[d] != null || precEntries[d] != null
					|| numCutoffs < 1 || numCutoffs > MAX_CUTOFFS) {
				return null;
			}
			DecisionState ds = atn.decisionToState.get(d);
			if (!(ds instanceof StarLoopEntryState) || !((StarLoopEntryState) ds).precedenceRuleDecision) {
				return null;
			}
			int numAlts = ds.getNumberOfTransitions();
			int[] cutoffs = new int[numCutoffs];
			for (int c = 0; c < numCutoffs; c++) {
				cutoffs[c] = dec.readSInt();
				if (dec.pos > dec.buf.length || (c > 0 && cutoffs[c] >= cutoffs[c - 1])) {
					return null;
				}
			}
			byte[] bucketToTable = new byte[numCutoffs + 1];
			int tableCount = dec.readUInt();
			if (dec.pos > raw.length || tableCount < 1 || tableCount > MAX_CUTOFFS) {
				return null;
			}
			for (int b = 0; b <= numCutoffs; b++) {
				int idx = dec.readUInt();
				if (dec.pos > raw.length || idx < 0 || idx > tableCount) {
					return null;
				}
				bucketToTable[b] = (byte) idx;
			}
			FlatParserDfaTable[] tables = new FlatParserDfaTable[tableCount];
			for (int t = 0; t < tableCount; t++) {
				FlatParserDfaTable tbl = dec.decodeFlatTable(alphaLen, numAlts);
				if (tbl == null) {
					return null;
				}
				tables[t] = tbl;
			}
			precEntries[d] = new PrecedenceAotEntry(cutoffs, bucketToTable, tables);
		}
		if (dec.pos != raw.length) {
			return null;
		}
		return new DecodedParserBundle(nonPrec, precEntries);
	}

	@Nullable
	private FlatParserDfaTable decodeFlatTable(int alphaLen, int numAlts) {
		int numNonTerm = readUInt();
		int numClasses = readUInt();
		int classShift = readUInt();
		int hasConflictsByte = readByte();
		if (pos > buf.length || numNonTerm < 1 || numNonTerm > FlatParserDfaBuilder.MAX_FLAT_STATES
				|| numClasses < 1 || numClasses > FlatParserDfaBuilder.MAX_CLASSES
				|| classShift < 0 || classShift > 8 || numClasses > (1 << classShift)
				|| (hasConflictsByte != 0 && hasConflictsByte != 1)) {
			return null;
		}
		int stride = 1 << classShift;
		long tableBytes = (long) alphaLen + 2L * alphaLen + 2L * ((long) (numNonTerm + 1) * stride);
		if (tableBytes > MAX_EXPANDED_TABLE_BYTES - expandedTableBytes) {
			return null;
		}
		expandedTableBytes += tableBytes;

		byte[] tokenClass = readRleBytes(alphaLen, numClasses);
		if (tokenClass == null) {
			return null;
		}
		short[] startTrans = readRleShorts(alphaLen, numNonTerm, numAlts);
		if (startTrans == null) {
			return null;
		}
		short[] trans = new short[(numNonTerm + 1) << classShift];
		if (!readRleShortsInto(trans, stride, numNonTerm * stride, numNonTerm, numAlts)) {
			return null;
		}
		return new FlatParserDfaTable(tokenClass, startTrans, trans, classShift,
			numNonTerm, numClasses, hasConflictsByte == 1, true);
	}

	@Nullable
	private byte[] readRleBytes(int len, int numClasses) {
		byte[] out = new byte[len];
		int i = 0;
		while (i < len) {
			int hdr = readUInt();
			if (hdr < 0 || pos > buf.length) {
				return null;
			}
			int count = (hdr >>> 1) + 1;
			if (count <= 0 || count > len - i) {
				return null;
			}
			if ((hdr & 1) == 0) {
				int v = readByte();
				if (v < 0 || v >= numClasses) {
					return null;
				}
				byte bv = (byte) v;
				for (int k = 0; k < count; k++) {
					out[i++] = bv;
				}
			}
			else {
				if (count > buf.length - pos) {
					return null;
				}
				for (int k = 0; k < count; k++) {
					int v = buf[pos++] & 0xFF;
					if (v >= numClasses) {
						return null;
					}
					out[i++] = (byte) v;
				}
			}
		}
		return out;
	}

	@Nullable
	private short[] readRleShorts(int len, int numNonTerm, int numAlts) {
		short[] out = new short[len];
		return readRleShortsInto(out, 0, len, numNonTerm, numAlts) ? out : null;
	}

	private boolean readRleShortsInto(@NotNull short[] out, int off, int len, int numNonTerm, int numAlts) {
		int i = 0;
		while (i < len) {
			int hdr = readUInt();
			if (hdr < 0 || pos > buf.length) {
				return false;
			}
			int count = (hdr >>> 1) + 1;
			if (count <= 0 || count > len - i) {
				return false;
			}
			if ((hdr & 1) == 0) {
				int v = readSInt();
				if (!isValidParserEdge(v, numNonTerm, numAlts)) {
					return false;
				}
				short sv = (short) v;
				for (int k = 0; k < count; k++) {
					out[off + i++] = sv;
				}
			}
			else {
				for (int k = 0; k < count; k++) {
					int v = readSInt();
					if (!isValidParserEdge(v, numNonTerm, numAlts)) {
						return false;
					}
					out[off + i++] = (short) v;
				}
			}
		}
		return true;
	}

	private boolean isValidParserEdge(int v, int numNonTerm, int numAlts) {
		if (pos > buf.length || v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
			return false;
		}
		if (v == FlatParserDfaTable.EDGE_MISS) {
			// AOT parser tables must emit EDGE_BAIL (-1), never EDGE_MISS (0).
			return false;
		}
		if (v == FlatParserDfaTable.EDGE_BAIL) {
			return true;
		}
		if (v > 0) {
			return v <= numNonTerm;
		}
		// Reject Band-2 EF7 guard cells unconditionally (AOT blobs never carry dynamic guards).
		if (v <= -FlatParserDfaTable.GUARD_CELL_BIAS) {
			return false;
		}
		int alt = v >= -FlatParserDfaTable.SLL_CONFLICT_BIAS
			? -(v + 1)
			: -(v + FlatParserDfaTable.SLL_CONFLICT_BIAS);
		return alt >= 1 && alt <= numAlts;
	}

	@Nullable
	private static byte[] decodeBase64Segments(@NotNull StaticParserDfaSupport.BlobSource source) {
		int count = source.getSegmentCount();
		if (count <= 0 || count > MAX_SEGMENTS) {
			return null;
		}
		Base64.Decoder decoder = Base64.getDecoder();
		try {
			if (count == 1) {
				String seg = source.getSegment(0);
				if (seg == null || seg.length() > MAX_SINGLE_SEGMENT_BASE64_CHARS) {
					return null;
				}
				byte[] single = decoder.decode(seg);
				return single.length <= MAX_DECODED_BYTES ? single : null;
			}
			int initCap = (int) Math.min((long) count * 49152L, 262144L);
			ByteArrayOutputStream out = new ByteArrayOutputStream(initCap);
			int total = 0;
			for (int i = 0; i < count; i++) {
				String seg = source.getSegment(i);
				if (seg == null || seg.length() > MAX_SINGLE_SEGMENT_BASE64_CHARS) {
					return null;
				}
				byte[] chunk = decoder.decode(seg);
				if (chunk.length > MAX_DECODED_BYTES - total) {
					return null;
				}
				total += chunk.length;
				out.write(chunk, 0, chunk.length);
			}
			return out.toByteArray();
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private int readByte() {
		return pos < buf.length ? (buf[pos++] & 0xFF) : -1;
	}

	private int readUInt() {
		int result = 0;
		int shift = 0;
		while (shift < 35) {
			if (pos >= buf.length) {
				pos = buf.length + 1;
				return -1;
			}
			int b = buf[pos++] & 0xFF;
			result |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return result;
			}
			shift += 7;
		}
		pos = buf.length + 1;
		return -1;
	}

	private int readSInt() {
		int u = readUInt();
		return (u >>> 1) ^ -(u & 1);
	}
}
