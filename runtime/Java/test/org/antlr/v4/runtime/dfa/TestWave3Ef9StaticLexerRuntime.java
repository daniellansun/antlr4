/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Runtime unit tests for Wave 3 {@code EF9} AOT static lexer DFA registration,
 * direct &amp; compressed decoding, multi-segment Base64 streaming, corrupt-blob
 * fallback, {@link DfaFlatSupport#scanAotSingleStringToken}, {@link ATN#clearDFA()}
 * retention, and {@link ATN#invalidateClosureTables()} release.
 */
public class TestWave3Ef9StaticLexerRuntime {

	private static final int TOK_ID = 1;
	private static final int TOK_SEMI = 2;
	private static final int TOK_WS = 3;
	private static final int TOK_HID = 4;

	private static ATN buildSimpleLexerAtn(int numModes) {
		ATN atn = new ATN(ATNType.LEXER, 4);
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		atn.ruleToTokenType = new int[] { TOK_ID, TOK_SEMI, TOK_WS, TOK_HID };
		for (int m = 0; m < numModes; m++) {
			TokensStartState modeStart = new TokensStartState();
			modeStart.ruleIndex = -1;
			atn.addState(modeStart);
			atn.defineDecisionState(modeStart);
			atn.modeToStartState.add(modeStart);
			if (m == 0) {
				// Rule 0: ID = [a-z]+
				RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
				RuleStopState r0s = new RuleStopState(); r0s.ruleIndex = 0; r0.stopState = r0s;
				BasicState mid = new BasicState(); mid.ruleIndex = 0;
				atn.addState(r0); atn.addState(r0s); atn.addState(mid);
				atn.ruleToStartState[0] = r0; atn.ruleToStopState[0] = r0s;
				modeStart.addTransition(new EpsilonTransition(r0));
				r0.addTransition(new RangeTransition(mid, 'a', 'z'));
				mid.addTransition(new RangeTransition(mid, 'a', 'z'));
				mid.addTransition(new EpsilonTransition(r0s));
				// Rule 1: SEMI = ';'
				RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
				RuleStopState r1s = new RuleStopState(); r1s.ruleIndex = 1; r1.stopState = r1s;
				atn.addState(r1); atn.addState(r1s);
				atn.ruleToStartState[1] = r1; atn.ruleToStopState[1] = r1s;
				modeStart.addTransition(new EpsilonTransition(r1));
				r1.addTransition(new AtomTransition(r1s, ';'));
				// Rule 2: WS = [ \t\n]+
				RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
				RuleStopState r2s = new RuleStopState(); r2s.ruleIndex = 2; r2.stopState = r2s;
				atn.addState(r2); atn.addState(r2s);
				atn.ruleToStartState[2] = r2; atn.ruleToStopState[2] = r2s;
				modeStart.addTransition(new EpsilonTransition(r2));
				r2.addTransition(new AtomTransition(r2s, ' '));
				// Rule 3: HID = '#'
				RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3;
				RuleStopState r3s = new RuleStopState(); r3s.ruleIndex = 3; r3.stopState = r3s;
				atn.addState(r3); atn.addState(r3s);
				atn.ruleToStartState[3] = r3; atn.ruleToStopState[3] = r3s;
				modeStart.addTransition(new EpsilonTransition(r3));
				r3.addTransition(new AtomTransition(r3s, '#'));
			}
		}
		atn.modeToDFA = new DFA[numModes];
		for (int m = 0; m < numModes; m++) {
			atn.modeToDFA[m] = new DFA(atn.modeToStartState.get(m));
		}
		invokeAtn(atn, "freezeStatesSnapshot");
		return atn;
	}

	private static void invokeAtn(ATN atn, String methodName) {
		try {
			java.lang.reflect.Method m = ATN.class.getDeclaredMethod(methodName);
			m.setAccessible(true);
			m.invoke(atn);
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}
	}

	private static Lexer createLexer(final ATN atn, CharStream input) {
		return new Lexer(input) {
			{ _interp = new LexerATNSimulator(this, atn); }
			@Override public String[] getRuleNames() { return new String[] { "ID", "SEMI", "WS", "HID" }; }
			@Override public String getGrammarFileName() { return "Ef9Lex.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int cur = v;
		while ((cur & ~0x7F) != 0) {
			out.write((cur & 0x7F) | 0x80);
			cur >>>= 7;
		}
		out.write(cur);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeULong(ByteArrayOutputStream out, long v) {
		long cur = v;
		while ((cur & ~0x7FL) != 0L) {
			out.write((int) ((cur & 0x7FL) | 0x80L));
			cur >>>= 7;
		}
		out.write((int) cur);
	}

	private static void writeRleBytes(ByteArrayOutputStream out, byte[] data) {
		int i = 0;
		while (i < data.length) {
			int run = 1;
			while (i + run < data.length && data[i + run] == data[i]) {
				run++;
			}
			if (run >= 3) {
				writeUInt(out, (run - 1) << 1);
				out.write(data[i] & 0xFF);
				i += run;
			}
			else {
				int start = i;
				int lit = 0;
				while (i < data.length) {
					int ahead = 1;
					while (i + ahead < data.length && data[i + ahead] == data[i]) {
						ahead++;
					}
					if (ahead >= 3 && lit > 0) {
						break;
					}
					i++;
					lit++;
				}
				writeUInt(out, ((lit - 1) << 1) | 1);
				out.write(data, start, lit);
			}
		}
	}

	private static void writeRleShorts(ByteArrayOutputStream out, short[] data) {
		int i = 0;
		while (i < data.length) {
			int run = 1;
			while (i + run < data.length && data[i + run] == data[i]) {
				run++;
			}
			if (run >= 3) {
				writeUInt(out, (run - 1) << 1);
				writeSInt(out, data[i]);
				i += run;
			}
			else {
				int start = i;
				int lit = 0;
				while (i < data.length) {
					int ahead = 1;
					while (i + ahead < data.length && data[i + ahead] == data[i]) {
						ahead++;
					}
					if (ahead >= 3 && lit > 0) {
						break;
					}
					i++;
					lit++;
				}
				writeUInt(out, ((lit - 1) << 1) | 1);
				for (int k = 0; k < lit; k++) {
					writeSInt(out, data[start + k]);
				}
			}
		}
	}

	/**
	 * Builds a valid Format v2 AOT lexer blob with 2 modes (mode 0 present, mode 1 absent):
	 * states: 1=start, 2=ID([a-z]+ sealed self-loop), 3=WS([ \t\n]+ skip), 4=HID('#' channel 1),
	 * 5=terminal SEMI(';'), 6=terminal NL('\n' plain).
	 */
	private static byte[] buildValidLexerBlob(boolean direct) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		out.write(StaticLexerDfaDecoder.MAGIC_0);
		out.write(StaticLexerDfaDecoder.MAGIC_1);
		out.write(StaticLexerDfaDecoder.FORMAT_VERSION_V2);
		writeUInt(out, 2); // numModes = 2
		out.write(1);      // mode 0 present

		int numNonTerm = 4;
		int numStates = 6;
		writeUInt(out, numNonTerm);
		writeUInt(out, numStates);
		// flags: skipCrFree=true (1), skipSpaceTabOnly=false (0), hiddenCrFree=true (4)
		out.write(1 | 4);
		writeSInt(out, 1); // fastHiddenChannel = 1
		writeUInt(out, ((TOK_HID + 1) << 2) | 1); // fastHiddenEmitWord
		long skipLo = (1L << ' ') | (1L << '\t') | (1L << '\n');
		long hidLo = (1L << '#');
		writeULong(out, skipLo);
		writeULong(out, hidLo);

		int[] meta = new int[numStates + 1];
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR;
		meta[3] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		meta[4] = (1 << FlatLexerTable.META_CHANNEL_SHIFT)
			| (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | TOK_HID
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		meta[5] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_SEMI
			| FlatLexerTable.FLAG_EOF_ERROR;
		meta[6] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_WS
			| FlatLexerTable.FLAG_EOF_ERROR;
		for (int s = 1; s <= numStates; s++) {
			writeUInt(out, meta[s]);
		}
		// selfMasks for states 1..4 with FLAG_HAS_SELF_LOOP: state 2 ([a-z]), state 3 ([ \t]), state 4 ('#')
		long idHi = 0L;
		for (int c = 'a'; c <= 'z'; c++) idHi |= 1L << (c - 64);
		writeULong(out, 0L); writeULong(out, idHi);            // state 2
		writeULong(out, (1L << ' ') | (1L << '\t')); writeULong(out, 0L); // state 3
		writeULong(out, hidLo); writeULong(out, 0L);           // state 4
		writeUInt(out, 0); // ef2Count = 0

		short[] startTrans = new short[128];
		for (int c = 'a'; c <= 'z'; c++) startTrans[c] = (short) (2 + FlatLexerTable.START_SELF_LOOP_BASE);
		startTrans[' '] = 3; startTrans['\t'] = 3; startTrans['\n'] = 3;
		startTrans['#'] = 4;
		startTrans[';'] = (short) -(TOK_SEMI + 2);
		startTrans['!'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 5);
		startTrans['?'] = FlatLexerTable.EDGE_MISS;
		writeRleShorts(out, startTrans);

		out.write(direct ? 1 : 0);
		int numClasses = 5; // 0=other, 1=[a-z], 2=[ \t\n], 3='#', 4=';'
		int shift = 3;
		writeUInt(out, shift);
		writeUInt(out, numClasses);
		byte[] cc = new byte[128];
		for (int c = 'a'; c <= 'z'; c++) cc[c] = 1;
		cc[' '] = 2; cc['\t'] = 2; cc['\n'] = 2;
		cc['#'] = 3;
		cc[';'] = 4;
		writeRleBytes(out, cc);
		writeUInt(out, numNonTerm); // numUniqueRows = 4
		writeRleShorts(out, new short[] { 0, 1, 2, 3 });
		short[] uniqueRows = {
			0, 2, 3, 4, (short) -(5 + 1),
			0, 2, 0, 0, 0,
			0, 0, 3, 0, 0,
			0, 0, 0, 4, 0
		};
		writeRleShorts(out, uniqueRows);
		out.write(0); // hasEf8 = 0
		out.write(0); // mode 1 absent
		return out.toByteArray();
	}

	private static StaticLexerDfaSupport.BlobSource singleSegment(byte[] raw) {
		final String b64 = Base64.getEncoder().encodeToString(raw);
		return new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
		};
	}

	private static StaticLexerDfaSupport.BlobSource multiSegment(byte[] raw) {
		final int split = Math.max(3, (raw.length / 6) * 3); // 3-byte aligned -> 4-aligned Base64!
		byte[] p0 = new byte[split];
		byte[] p1 = new byte[raw.length - split];
		System.arraycopy(raw, 0, p0, 0, split);
		System.arraycopy(raw, split, p1, 0, p1.length);
		final String s0 = Base64.getEncoder().encodeToString(p0);
		final String s1 = Base64.getEncoder().encodeToString(p1);
		return new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? s0 : (index == 1 ? s1 : null); }
		};
	}

	@Test
	public void testDirectAndCompressedDecodeBatchAndSingleTokenStreaming() {
		for (int pass = 0; pass < 2; pass++) {
			boolean direct = (pass == 0);
			ATN atn = buildSimpleLexerAtn(2);
			byte[] raw = buildValidLexerBlob(direct);
			StaticLexerDfaSupport.register(atn, direct ? singleSegment(raw) : multiSegment(raw));

			DFA dfa0 = atn.modeToDFA[0];
			DFA dfa1 = atn.modeToDFA[1];
			assertTrue(LexerMintermEdgeCache.hasAotLexer(dfa0.atnStartState));

			// Cold batch fill attaches AOT table immediately with zero dynamic warmup
			Lexer lex = createLexer(atn, CharStreams.fromString("  \nfoo; ### bar;\t"));
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.fill();
			List<Token> toks = cts.getTokens();
			assertEquals(TOK_ID, toks.get(0).getType());
			assertEquals("foo", toks.get(0).getText());
			assertEquals(2, toks.get(0).getLine());
			assertEquals(0, toks.get(0).getCharPositionInLine());
			assertEquals(TOK_SEMI, toks.get(1).getType());
			assertEquals(TOK_HID, toks.get(2).getType());
			assertEquals(1, toks.get(2).getChannel());
			assertEquals(TOK_ID, toks.get(3).getType());
			assertEquals("bar", toks.get(3).getText());
			assertEquals(TOK_SEMI, toks.get(4).getType());

			FlatLexerTable tbl0 = dfa0.rawFlatLexer();
			assertNotNull(tbl0);
			assertTrue(tbl0.isAot());
			assertNull(DfaFlatSupport.tryAttachAotLexer(dfa1)); // mode 1 marked absent -> negative sentinel cached
			assertNull(DfaFlatSupport.tryAttachAotLexer(dfa1)); // second call hits cached sentinel

			// Direct single-token streaming API (CodePointFrontierScanner cold entry)
			Lexer streamLex = createLexer(atn, CharStreams.fromString(" \nabc; ### !?"));
			int flagsAll = ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 0;
			int flagsDef = ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1;
			long r1 = StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 0, flagsAll);
			assertFalse(r1 == Long.MIN_VALUE);
			assertEquals(TOK_ID, (int) ((r1 >>> 16) & 0xFFFFL));
			assertEquals(5, (int) (r1 >>> 32));
			long r2 = StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 5, flagsAll);
			assertEquals(TOK_SEMI, (int) ((r2 >>> 16) & 0xFFFFL));
			long r3 = StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 6, flagsAll);
			assertEquals(TOK_HID, (int) ((r3 >>> 16) & 0xFFFFL));
			assertEquals(1, (int) (r3 & 0xFFFFL));
			// Default-channel filter skips hidden '###' and lands on '!' non-plain terminal -> SEMI
			long r4 = StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 6, flagsDef);
			assertEquals(TOK_SEMI, (int) ((r4 >>> 16) & 0xFFFFL));
			// EDGE_MISS ('?') and out-of-bounds return Long.MIN_VALUE cleanly
			assertEquals(Long.MIN_VALUE,
				StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 12, flagsAll));
			assertEquals(Long.MIN_VALUE,
				StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, " \nabc; ### !?", 13, 13, flagsAll));
			assertEquals(Long.MIN_VALUE,
				StaticLexerDfaSupport.scanAotSingleStringToken(dfa0, streamLex, "\u00E9", 1, 0, flagsAll));

			// ATN.clearDFA() retains AOT table without re-decoding; invalidateClosureTables() drops it
			atn.clearDFA();
			assertSame(tbl0, dfa0.rawFlatLexer());
			assertTrue(dfa0.ensureFlatLexerReady(1));
			invokeAtn(atn, "invalidateClosureTables");
			assertNull(dfa0.rawFlatLexer());
		}
	}

	@Test
	public void testLegacyFormatV1BlobFailsClosed() {
		byte[] legacyV1 = buildValidLexerBlob(true);
		legacyV1[2] = 1; // legacy Format v1 header is retired -> must fail closed and fall back to dynamic DFA
		ATN atn = buildSimpleLexerAtn(2);
		StaticLexerDfaSupport.register(atn, singleSegment(legacyV1));
		assertNull("Retired Format v1 blob must fail closed",
			DfaFlatSupport.tryAttachAotLexer(atn.modeToDFA[0]));
		assertNull("Retired Format v1 must publish all modes absent",
			DfaFlatSupport.tryAttachAotLexer(atn.modeToDFA[1]));
	}

	@Test
	public void testMalformedAndTruncatedLexerBlobsDegradeGracefully() {
		byte[][] badBlobs = new byte[][] {
			new byte[0],
			new byte[] { 0x00, 0x4C, 2, 1 },                         // bad magic
			new byte[] { 0x41, 0x4C, 1, 1 },                         // retired v1 version
			new byte[] { 0x41, 0x4C, 9, 1 },                         // bad future version
			new byte[] { 0x41, 0x4C, 2, 99 },                        // numModes > actualModes
			new byte[] { 0x41, 0x4C, 2, 1 },                         // truncated before present flag
			new byte[] { 0x41, 0x4C, 2, 1, 2 },                      // invalid present byte (2)
			new byte[] { 0x41, 0x4C, 2, 1, 1, 0, 1 },                // numNonTerm == 0
			new byte[] { 0x41, 0x4C, 2, 1, 1, 2, 1 },                // numStates < numNonTerm
			new byte[] { 0x41, 0x4C, 2, 1, 1, 1, 1 },                // truncated before flags
			new byte[] { 0x41, 0x4C, 2, 1, 1, 1, 1, 0, 0, 0, 0 },    // truncated in header/meta
		};
		for (byte[] bad : badBlobs) {
			ATN atn = buildSimpleLexerAtn(1);
			StaticLexerDfaSupport.register(atn, singleSegment(bad));
			assertNull(DfaFlatSupport.tryAttachAotLexer(atn.modeToDFA[0]));
		}
		// Bad Base64, 0 segments, null segment
		ATN atn = buildSimpleLexerAtn(1);
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "!!!invalid!!!"; }
		}));
		// Truncated valid direct and compressed v2 payloads at multiple proportional cut points
		for (boolean direct : new boolean[] { true, false }) {
			byte[] valid = buildValidLexerBlob(direct);
			for (int cut : new int[] { 12, valid.length / 3, (valid.length * 2) / 3, valid.length - 3 }) {
				byte[] trunc = new byte[cut];
				System.arraycopy(valid, 0, trunc, 0, cut);
				ATN tAtn = buildSimpleLexerAtn(1);
				StaticLexerDfaSupport.register(tAtn, singleSegment(trunc));
				assertNull(DfaFlatSupport.tryAttachAotLexer(tAtn.modeToDFA[0]));
			}
		}
		// Null guards & publishAotLexerTable type guard
		StaticLexerDfaSupport.register(null, singleSegment(new byte[0]));
		StaticLexerDfaSupport.register(atn, null);
		assertNull("publishAotLexerTable must reject non-FlatLexerTable objects",
			LexerMintermEdgeCache.publishAotLexerTable(atn.modeToDFA[0], 0, "not-a-table"));

		// Trailing garbage byte after valid direct & compressed payloads must be rejected
		for (boolean direct : new boolean[] { true, false }) {
			byte[] valid = buildValidLexerBlob(direct);
			byte[] withTrailing = new byte[valid.length + 1];
			System.arraycopy(valid, 0, withTrailing, 0, valid.length);
			withTrailing[valid.length] = 0x7F;
			ATN tAtn = buildSimpleLexerAtn(2);
			StaticLexerDfaSupport.register(tAtn, singleSegment(withTrailing));
			assertNull("Trailing bytes must be rejected (direct=" + direct + ")",
				DfaFlatSupport.tryAttachAotLexer(tAtn.modeToDFA[0]));
		}

		// Segment count > MAX_SEGMENTS (256) and count == 1 oversized Base64 cap rejected
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 257; }
			@Override public String getSegment(int index) { return "AAAA"; }
		}));
		final StringBuilder hugeB64 = new StringBuilder(12_000_000);
		for (int i = 0; i < 3_000_000; i++) {
			hugeB64.append("AAAA");
		}
		final String hugeSeg = hugeB64.toString();
		assertNull("Single oversized Base64 segment > 8 MiB must be rejected",
			StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return hugeSeg; }
			}));

		// Targeted corrupted field tests on valid direct Format v2 blob builder
		assertNull("directTrans out-of-range positive byte must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 2, 0L, 0, 127)));
		assertNull("directTrans out-of-range negative terminal byte must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 2, 0L, 0, -128)));
		assertNull("startTrans=-2 (reserved sentinel) must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 2, 0L, -2, 0)));
		assertNull("startTrans=-1025 (zero type LF plain) must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 2, 0L, -1025, 0)));
		assertNull("startTrans out-of-range START_SELF_LOOP_BASE must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 2, 0L, FlatLexerTable.START_SELF_LOOP_BASE + 99, 0)));
		assertNull("FLAG_SEALED_EXIT without FLAG_HAS_SELF_LOOP must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(FlatLexerTable.FLAG_SEALED_EXIT, 0, 0L, 0, 0)));
		assertNull("KIND_PLAIN type > maxTokenType must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 1023, 0L, 0, 0)));
		assertNull("selfMasks with EXCLUSION_TAG_BIT (1L << '\\n') must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 1, FlatLexerExclusionScanner.EXCLUSION_TAG_BIT, 0, 0)));
		assertNull("selfMasks with '\\r' bit must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlob(0, 1, 1L << '\r', 0, 0)));
		// Security R2-B1: START_SELF_LOOP_BASE targeting KIND_NONE (or KIND_SKIP) with arbitrary meta type must be rejected
		assertNull("START_SELF_LOOP_BASE targeting KIND_NONE with 0xFFFF type must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR | 0xFFFF,
				0L, FlatLexerTable.START_SELF_LOOP_BASE + 2, 0, 0)));
		assertNull("Normal start edge targeting KIND_NONE with FLAG_SEALED_EXIT must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR,
				0L, 2, 0, 0)));
		assertNull("FLAG_LF_SELF_LOOP without FLAG_HAS_SELF_LOOP must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_LF_SELF_LOOP,
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR,
				0L, 2, 0, 0)));
		assertNull("FLAG_CR_SELF_LOOP without FLAG_HAS_SELF_LOOP must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_CR_SELF_LOOP,
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR,
				0L, 2, 0, 0)));
		assertFalse("Terminal state with FLAG_LF_SELF_LOOP must be rejected",
			StaticLexerDfaDecoder.isValidStateMeta(
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_LF_SELF_LOOP,
				false, TOK_HID));
		assertFalse("Terminal state with FLAG_CR_SELF_LOOP must be rejected",
			StaticLexerDfaDecoder.isValidStateMeta(
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_CR_SELF_LOOP,
				false, TOK_HID));
		assertNull("START_SELF_LOOP_BASE targeting KIND_SKIP must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				(FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT)
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR,
				0L, FlatLexerTable.START_SELF_LOOP_BASE + 2, 0, 0)));
		// FLAG_SEALED_EXIT without FLAG_EOF_ERROR must be rejected
		assertNull("FLAG_SEALED_EXIT without FLAG_EOF_ERROR must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT,
				0L, 0, 0, 0)));
		// fastHiddenEmitWord type out of [1, maxType] must be rejected
		assertNull("fastHiddenEmitWord with hType==0 must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR,
				0L, 0, 0, (1 << 2) | 1)));
		assertNull("fastHiddenEmitWord with hType > maxTokenType must be rejected",
			decodeCustomLexerBlob(buildCustomLexerBlobFull(
				FlatLexerTable.FLAG_EOF_ERROR,
				(FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
					| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR,
				0L, 0, 0, ((100 + 1) << 2) | 1)));

		// CodePointFrontierScanner nextAotStringToken must set _hitEOF, _type, _channel at EOF
		ATN eofAtn = buildSimpleLexerAtn(2);
		StaticLexerDfaSupport.register(eofAtn, singleSegment(buildValidLexerBlob(true)));
		Lexer eofLex = createLexer(eofAtn, CharStreams.fromString("abc"));
		CommonTokenStream eofCts = new CommonTokenStream(eofLex);
		Token first = eofCts.LT(1);
		assertEquals(TOK_ID, first.getType());
		assertEquals("abc", first.getText());
		assertTrue("AOT frontier scan reaching end of input must set _hitEOF", eofLex._hitEOF);
		assertEquals(TOK_ID, eofLex._type);
		assertEquals(Token.DEFAULT_CHANNEL, eofLex._channel);
	}

	private static FlatLexerTable decodeCustomLexerBlob(byte[] raw) {
		ATN atn = buildSimpleLexerAtn(1);
		StaticLexerDfaSupport.register(atn, singleSegment(raw));
		return DfaFlatSupport.tryAttachAotLexer(atn.modeToDFA[0]);
	}

	private static byte[] buildCustomLexerBlob(int extraMeta1Flags, int meta2Type, long selfMask2Lo,
											   int customStartEdge, int customDirectByte) {
		int m2 = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT)
			| (meta2Type & FlatLexerTable.META_TYPE_MASK)
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		return buildCustomLexerBlobFull(FlatLexerTable.FLAG_EOF_ERROR | extraMeta1Flags,
			m2, selfMask2Lo, customStartEdge, customDirectByte, 0);
	}

	private static byte[] buildCustomLexerBlobFull(int meta1, int meta2, long selfMask2Lo,
												   int customStartEdge, int customDirectByte,
												   int fastHiddenEmitWord) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		out.write(StaticLexerDfaDecoder.MAGIC_0);
		out.write(StaticLexerDfaDecoder.MAGIC_1);
		out.write(StaticLexerDfaDecoder.FORMAT_VERSION_V2);
		writeUInt(out, 1); // numModes = 1
		out.write(1);      // mode 0 present
		writeUInt(out, 2); // numNonTerm = 2
		writeUInt(out, 2); // numStates = 2
		out.write(0);      // flags
		writeSInt(out, fastHiddenEmitWord != 0 ? (fastHiddenEmitWord & 3) : 0); // fastHiddenChannel
		writeUInt(out, fastHiddenEmitWord);
		writeULong(out, 0L); // skipLo
		writeULong(out, fastHiddenEmitWord != 0 ? (1L << '#') : 0L); // hidLo
		writeUInt(out, meta1);
		writeUInt(out, meta2);
		// selfMasks for state 2
		writeULong(out, selfMask2Lo);
		writeULong(out, 1L << ('a' - 64));
		writeUInt(out, 0); // ef2Count = 0
		// startTrans[0..127]
		short[] startTrans = new short[128];
		startTrans['!'] = (short) customStartEdge;
		writeRleShorts(out, startTrans);
		// Format v2 directTrans encoded with 2 char classes (0=other, 1='x')
		out.write(1); // useDirect = 1
		writeUInt(out, 1); // classShift = 1
		writeUInt(out, 2); // numClasses = 2
		byte[] cc = new byte[128];
		cc['x'] = 1;
		writeRleBytes(out, cc);
		writeUInt(out, 2); // numUniqueRows = 2
		writeRleShorts(out, new short[] { 0, 1 });
		writeRleShorts(out, new short[] { 0, (short) customDirectByte, 0, 0 });
		out.write(0); // hasEf8 = 0
		return out.toByteArray();
	}
}
