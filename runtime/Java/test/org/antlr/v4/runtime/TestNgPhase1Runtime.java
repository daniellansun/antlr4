/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.StaticLexerDfaSupport;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;
import org.antlr.v4.runtime.tree.flat.FlatCstHybridSupport;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.antlr.v4.runtime.tree.flat.TriviaPolicy;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Phase P1 runtime verification suite covering {@code NG4} (AOT lexer Format v2
 * decompression-bomb &amp; malformed {@code EF2}/{@code EF8} security contract)
 * and {@code NG5} ({@link FlatCstTriviaIndex} bijective lossless round-trip
 * across all three {@link TriviaPolicy} modes, zero-allocation packed trivia
 * iteration, empty/non-EOF root tail trivia, skip/discard guards, and
 * {@link FlatCstHybridSupport} iterative subtree splicing).
 */
public class TestNgPhase1Runtime {

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int u = v;
		while ((u & ~0x7F) != 0) {
			out.write((u & 0x7F) | 0x80);
			u >>>= 7;
		}
		out.write(u);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeULong(ByteArrayOutputStream out, long v) {
		long u = v;
		while ((u & ~0x7FL) != 0L) {
			out.write((int) ((u & 0x7FL) | 0x80L));
			u >>>= 7;
		}
		out.write((int) u);
	}

	private static void writeRleRepeatByte(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		out.write(val & 0xFF);
	}

	private static void writeRleLiteralBytes(ByteArrayOutputStream out, byte... vals) {
		writeUInt(out, ((vals.length - 1) << 1) | 1);
		for (byte b : vals) {
			out.write(b & 0xFF);
		}
	}

	private static void writeRleRepeatShort(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		writeSInt(out, val);
	}

	private static void writeRleLiteralShorts(ByteArrayOutputStream out, int... vals) {
		writeUInt(out, ((vals.length - 1) << 1) | 1);
		for (int v : vals) {
			writeSInt(out, v);
		}
	}

	/**
	 * Builds a spec-accurate Format v2 mode payload for a 1-state self-looping
	 * token (state 1, KIND_PLAIN tokenType=1) with optional EF2 and EF8 sections.
	 */
	private static void writeValidV2Mode(ByteArrayOutputStream out,
										 boolean useDirect,
										 boolean withEf2,
										 long ef2DescOverride,
										 boolean withEf8,
										 boolean corruptEf8First)
	{
		// KIND_PLAIN=1 (<<16), FLAG_HAS_SELF_LOOP=(1<<28), FLAG_EOF_ERROR=(1<<31)
		int meta1 = (1 << 16) | 1 | (1 << 28) | (1 << 31);
		// JSON string body mask: ~["\\\u0000-\u001F] (lo excludes 0..31 and '"', hi excludes '\\')
		long loMask = (~0L) & ~((1L << 32) - 1L) & ~(1L << '"');
		long hiMask = (~0L) & ~(1L << ('\\' - 64));

		out.write(1); // present = 1
		writeUInt(out, 1); // numNonTerminal = 1
		writeUInt(out, 1); // numStates = 1
		out.write(0); // flagsRaw = 0
		writeSInt(out, 0); // fastHiddenChannel = 0
		writeUInt(out, 0); // fastHiddenEmitWord = 0
		writeULong(out, 0L); // fastSkipLo
		writeULong(out, 0L); // fastHiddenLo
		writeUInt(out, meta1); // stateMeta[1]
		writeULong(out, loMask); // selfMasks[1].lo
		writeULong(out, hiMask); // selfMasks[1].hi
		if (withEf2) {
			writeUInt(out, 1); // ef2Count = 1
			writeUInt(out, 1); // state = 1
			// Valid JSON DESC_NON_ASCII (1<<3) | DESC_STOPS_ON_CRLF (1<<4) | DESC_CTRL_RANGE (1<<5)
			// + stopCount=2 ('"', '\\') + lowStopMax=0x1F (<<40)
			long validDesc = 2L | (1L << 3) | (1L << 4) | (1L << 5)
				| (((long) '"') << 8) | (((long) '\\') << 16)
				| (((long) '"') << 24) | (((long) '"') << 32)
				| (0x1FL << 40);
			writeULong(out, ef2DescOverride != 0L ? ef2DescOverride : validDesc);
		}
		else {
			writeUInt(out, 0); // ef2Count = 0
		}
		// startTrans[128]: 'a' (97) -> state 1, all others -> EDGE_ERROR (0)
		writeRleRepeatShort(out, 97, 0);
		writeRleLiteralShorts(out, 1);
		writeRleRepeatShort(out, 30, 0);

		out.write(useDirect ? 1 : 0); // useDirect
		writeUInt(out, 1); // classShift = 1 (2 classes: 0=other, 1='a'..'d')
		writeUInt(out, 2); // numClasses = 2
		// cClass[128]: 0..96 -> 0, 97..100 -> 1 (literal run exercises literal branch), 101..127 -> 0
		writeRleRepeatByte(out, 97, 0);
		writeRleLiteralBytes(out, (byte) 1, (byte) 1, (byte) 1, (byte) 1);
		writeRleRepeatByte(out, 27, 0);

		writeUInt(out, 1); // numUniqueRows = 1
		writeRleRepeatShort(out, 1, 0); // rowOffset[0] = 0
		writeRleLiteralShorts(out, 0, 1); // uniqueRows[0]: cls 0 -> EDGE_ERROR (0), cls 1 -> state 1

		if (withEf8) {
			out.write(1); // hasEf8 = 1
			writeUInt(out, 2); // numMinterms = 2
			writeUInt(out, corruptEf8First ? 200 : 128); // first boundary = 128
			writeUInt(out, 128); // second boundary = 256 (delta=128)
			writeUInt(out, 1); // ef8UniqueRows = 1
			writeRleRepeatShort(out, 1, 0); // ef8RowOff[0] = 0
			writeRleLiteralShorts(out, 1, 0); // ef8HiTrans: [128..255]->state 1, [256..]->EDGE_ERROR (0)
		}
		else {
			out.write(0); // hasEf8 = 0
		}
	}

	private static StaticLexerDfaSupport.BlobSource singleBlob(final String b64) {
		return new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return b64; }
		};
	}

	private static Lexer newDummyLexer(final ATN atn) {
		Lexer lex = new Lexer(CharStreams.fromString("a")) {
			@Override public String[] getRuleNames() { return new String[] { "T" }; }
			@Override public String getGrammarFileName() { return "Dummy.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		lex.setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(lex, atn));
		return lex;
	}

	private static ATN newMinimalLexerAtn(int modes) {
		ATN atn = new ATN(ATNType.LEXER, 16);
		for (int m = 0; m < modes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.stateNumber = m;
			atn.addState(ts);
			atn.defineMode("M" + m, ts);
		}
		atn.clearDFA();
		return atn;
	}

	@Test
	public void ng4StaticLexerV2DecodeDirectCompressedEf2Ef8AndSecurityRejections() {
		// 1. Valid direct v2 blob with EF2 (DESC_CTRL_RANGE) + EF8 non-ASCII minterms decodes and scans!
		ByteArrayOutputStream validDirect = new ByteArrayOutputStream();
		validDirect.write('A');
		validDirect.write('L');
		validDirect.write(2);
		writeUInt(validDirect, 2); // 2 modes: mode 0 present, mode 1 absent
		writeValidV2Mode(validDirect, true, true, 0L, true, false);
		validDirect.write(0); // mode 1 absent
		ATN directAtn = newMinimalLexerAtn(2);
		StaticLexerDfaSupport.register(directAtn, singleBlob(Base64.getEncoder().encodeToString(validDirect.toByteArray())));
		long directRes = StaticLexerDfaSupport.scanAotSingleStringToken(
			directAtn.modeToDFA[0], newDummyLexer(directAtn), "abcd", 4, 0, 0);
		assertTrue("Valid v2 direct+EF2+EF8 blob must decode and match token", directRes != Long.MIN_VALUE);

		// 2. Valid compressed (useDirect=0) v2 blob decodes and scans!
		ByteArrayOutputStream validComp = new ByteArrayOutputStream();
		validComp.write('A');
		validComp.write('L');
		validComp.write(2);
		writeUInt(validComp, 1);
		writeValidV2Mode(validComp, false, false, 0L, false, false);
		ATN compAtn = newMinimalLexerAtn(1);
		StaticLexerDfaSupport.register(compAtn, singleBlob(Base64.getEncoder().encodeToString(validComp.toByteArray())));
		long compRes = StaticLexerDfaSupport.scanAotSingleStringToken(
			compAtn.modeToDFA[0], newDummyLexer(compAtn), "abc", 3, 0, 0);
		assertTrue("Valid v2 compressed blob must decode and match token", compRes != Long.MIN_VALUE);

		// 3. True >16 MiB cumulative decompression bomb (3 modes * 25000 non-terminal compressed rows w/ shift=7 -> ~19.2 MiB)
		ByteArrayOutputStream multiBomb = new ByteArrayOutputStream();
		multiBomb.write('A');
		multiBomb.write('L');
		multiBomb.write(2);
		writeUInt(multiBomb, 3);
		for (int m = 0; m < 3; m++) {
			multiBomb.write(1);
			writeUInt(multiBomb, 25000); // numNonTerminal
			writeUInt(multiBomb, 25000); // numStates
			multiBomb.write(0); // flagsRaw
			writeSInt(multiBomb, 0);
			writeUInt(multiBomb, 0);
			writeULong(multiBomb, 0L);
			writeULong(multiBomb, 0L);
			for (int s = 1; s <= 25000; s++) {
				writeUInt(multiBomb, 0); // non-accepting stateMeta (1 byte each)
			}
			writeUInt(multiBomb, 0); // ef2Count = 0
			writeRleRepeatShort(multiBomb, 128, -1); // startTrans
			multiBomb.write(0); // useDirect = 0
			writeUInt(multiBomb, 7); // classShift = 7 -> 25001 * 128 * 2 = 6.4 MB/mode (> 16 MiB across 3 modes)
			writeUInt(multiBomb, 1); // numClasses = 1
			writeRleRepeatByte(multiBomb, 128, 0); // cClass
			writeUInt(multiBomb, 1); // numUniqueRows = 1
			writeRleRepeatShort(multiBomb, 25000, 0); // rowOffset
			writeRleRepeatShort(multiBomb, 1, -1); // uniqueRows
			multiBomb.write(0); // hasEf8 = 0
		}
		ATN bombAtn = newMinimalLexerAtn(3);
		StaticLexerDfaSupport.register(bombAtn, singleBlob(Base64.getEncoder().encodeToString(multiBomb.toByteArray())));
		assertEquals("True >16 MiB v2 decompression bomb must be rejected cleanly without OOM",
			Long.MIN_VALUE,
			StaticLexerDfaSupport.scanAotSingleStringToken(bombAtn.modeToDFA[0], newDummyLexer(bombAtn), "a", 1, 0, 0));

		// 4. Malformed EF2 descriptors (all isValidEf2Descriptor failure modes!)
		long[] badEf2Descs = {
			2L | (1L << 4) | (1L << 5) | (40L << 40) | (((long) '"') << 8) | (((long) '\\') << 16)
				| (((long) '"') << 24) | (((long) '"') << 32), // lowStopMax=40 > 32
			2L | (1L << 4) | (0x1FL << 40) | (((long) '"') << 8) | (((long) '\\') << 16)
				| (((long) '"') << 24) | (((long) '"') << 32), // lowStopMax!=0 without DESC_CTRL_RANGE
			2L | (1L << 4) | (1L << 5) | (0x1FL << 40) | (200L << 8) | (((long) '\\') << 16)
				| (((long) '"') << 24) | (((long) '"') << 32), // stop char >= 128
			0L | (1L << 4) | (1L << 5) | (0x1FL << 40),        // stopCount == 0
			2L | (1L << 5) | (0x1FL << 40) | (((long) '"') << 8) | (((long) '\\') << 16)
				| (((long) '"') << 24) | (((long) '"') << 32), // DESC_STOPS_ON_CRLF mismatch
			2L | (1L << 4) | (1L << 5) | (0x1FL << 40) | (((long) 'x') << 8) | (((long) '\\') << 16)
				| (((long) 'x') << 24) | (((long) 'x') << 32), // wrong stop vs selfMasks
			2L | (1L << 4) | (1L << 5) | (1L << 63) | (0x1FL << 40) | (((long) '"') << 8)
				| (((long) '\\') << 16) | (((long) '"') << 24) | (((long) '"') << 32) // unknown flag bit 63
		};
		for (int i = 0; i < badEf2Descs.length; i++) {
			ByteArrayOutputStream badEf2 = new ByteArrayOutputStream();
			badEf2.write('A');
			badEf2.write('L');
			badEf2.write(2);
			writeUInt(badEf2, 1);
			writeValidV2Mode(badEf2, true, true, badEf2Descs[i], false, false);
			ATN ef2Atn = newMinimalLexerAtn(1);
			StaticLexerDfaSupport.register(ef2Atn, singleBlob(Base64.getEncoder().encodeToString(badEf2.toByteArray())));
			assertEquals("Malformed EF2 case #" + i + " must be rejected",
				Long.MIN_VALUE,
				StaticLexerDfaSupport.scanAotSingleStringToken(ef2Atn.modeToDFA[0], newDummyLexer(ef2Atn), "a", 1, 0, 0));
		}

		// 5. Malformed EF8 (first boundary != 128) & trailing garbage bytes & unknown format version 99
		ByteArrayOutputStream badEf8 = new ByteArrayOutputStream();
		badEf8.write('A');
		badEf8.write('L');
		badEf8.write(2);
		writeUInt(badEf8, 1);
		writeValidV2Mode(badEf8, true, false, 0L, true, true);
		ATN ef8Atn = newMinimalLexerAtn(1);
		StaticLexerDfaSupport.register(ef8Atn, singleBlob(Base64.getEncoder().encodeToString(badEf8.toByteArray())));
		assertEquals("Malformed EF8 first boundary must be rejected",
			Long.MIN_VALUE,
			StaticLexerDfaSupport.scanAotSingleStringToken(ef8Atn.modeToDFA[0], newDummyLexer(ef8Atn), "a", 1, 0, 0));

		ByteArrayOutputStream trailing = new ByteArrayOutputStream();
		trailing.write('A');
		trailing.write('L');
		trailing.write(2);
		writeUInt(trailing, 1);
		writeValidV2Mode(trailing, true, false, 0L, false, false);
		trailing.write(0x7F); // trailing byte
		ATN trailAtn = newMinimalLexerAtn(1);
		StaticLexerDfaSupport.register(trailAtn, singleBlob(Base64.getEncoder().encodeToString(trailing.toByteArray())));
		assertEquals("Trailing bytes after v2 payload must be rejected",
			Long.MIN_VALUE,
			StaticLexerDfaSupport.scanAotSingleStringToken(trailAtn.modeToDFA[0], newDummyLexer(trailAtn), "a", 1, 0, 0));

		ATN badVerAtn = newMinimalLexerAtn(1);
		StaticLexerDfaSupport.register(badVerAtn, singleBlob(
			Base64.getEncoder().encodeToString(new byte[] { 'A', 'L', 99, 1, 0 })));
		assertEquals(Long.MIN_VALUE,
			StaticLexerDfaSupport.scanAotSingleStringToken(badVerAtn.modeToDFA[0], newDummyLexer(badVerAtn), "a", 1, 0, 0));
	}

	private static CommonTokenStream buildPackedLosslessStream(String source, int[][] tokenSpecs) {
		final CodePointCharStream cs = CharStreams.fromString(source);
		final Lexer fakeLexer = new Lexer(cs) {
			@Override public String[] getRuleNames() { return new String[] { "T" }; }
			@Override public String getGrammarFileName() { return "Fake.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.LEXER, 16); }
		};
		CommonTokenStream cts = new CommonTokenStream(fakeLexer);
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(fakeLexer, cs);
		for (int i = 0; i < tokenSpecs.length; i++) {
			int[] spec = tokenSpecs[i];
			cts.fastTokens.appendPackedLineFree(src, spec[0], spec[1], spec[2], spec[3]);
		}
		cts.fetchedEOF = true;
		return cts;
	}

	@Test
	public void ng5FlatCstTriviaIndexBijectiveLosslessAcrossAllPoliciesAndZeroMaterialization() {
		// Source: "/*lead*/ foo  //c1\n  bar  /*tail*/"
		String src = "/*lead*/ foo  //c1\n  bar  /*tail*/";
		int[][] specs = {
			{ 2, Token.HIDDEN_CHANNEL, 0, 7 },
			{ 3, Token.HIDDEN_CHANNEL, 8, 8 },
			{ 1, Token.DEFAULT_CHANNEL, 9, 11 },
			{ 3, Token.HIDDEN_CHANNEL, 12, 13 },
			{ 2, Token.HIDDEN_CHANNEL, 14, 18 },
			{ 3, Token.HIDDEN_CHANNEL, 19, 20 },
			{ 1, Token.DEFAULT_CHANNEL, 21, 23 },
			{ 3, Token.HIDDEN_CHANNEL, 24, 25 },
			{ 2, Token.HIDDEN_CHANNEL, 26, 33 },
			{ Token.EOF, Token.DEFAULT_CHANNEL, 34, 33 }
		};
		CommonTokenStream cts = buildPackedLosslessStream(src, specs);

		FlatCstBuilder b = FlatCstBuilder.create(cts, new String[] { "root" });
		b.enterRule(0, 0);
		int fooNode = b.addToken(2);
		int barNode = b.addToken(6);
		b.exitRule();
		FlatCst cst = b.finish();

		for (TriviaPolicy policy : TriviaPolicy.values()) {
			FlatCstTriviaIndex idx = FlatCstTriviaIndex.build(cst, policy);
			assertTrue("Must detect lossless source for " + policy, idx.isLosslessSource());
			assertEquals(2, idx.getSyntaxTokenCount());
			assertEquals("Root full text must reproduce source bit-for-bit under " + policy,
				src, idx.getFullText(cst.getRootIndex()));

			int lead0S = idx.getLeadingTriviaStart(fooNode), lead0E = idx.getLeadingTriviaEnd(fooNode);
			int trail0S = idx.getTrailingTriviaStart(fooNode), trail0E = idx.getTrailingTriviaEnd(fooNode);
			int lead1S = idx.getLeadingTriviaStart(barNode), lead1E = idx.getLeadingTriviaEnd(barNode);
			int trail1S = idx.getTrailingTriviaStart(barNode), trail1E = idx.getTrailingTriviaEnd(barNode);
			int tailS = idx.getRootTailTriviaStart(), tailE = idx.getRootTailTriviaEnd();
			assertEquals(0, lead0S);
			assertEquals(2, lead0E);
			assertEquals(3, trail0S);
			assertEquals("Adjacent trailing/leading split must be contiguous", trail0E, lead1S);
			assertEquals(6, lead1E);
			assertEquals(7, trail1S);
			assertEquals("Tail must start right after last trailing trivia", trail1E, tailS);
			assertEquals("Tail must reach rawLimit=9 (excluding unattached EOF)", 9, tailE);

			if (policy == TriviaPolicy.TRAILING_TO_NEWLINE) {
				assertEquals("TRAILING_TO_NEWLINE splits right after '//c1\\n'", 5, trail0E);
				assertEquals("/*lead*/ foo  //c1\n", idx.getFullText(fooNode));
				assertEquals("  bar  /*tail*/", idx.getFullText(barNode));
			}
			else if (policy == TriviaPolicy.ALL_LEADING) {
				assertEquals(3, trail0E);
				assertEquals("/*lead*/ foo", idx.getFullText(fooNode));
				assertEquals("  //c1\n  bar", idx.getFullText(barNode));
				assertEquals(7, tailS);
				assertEquals(9, tailE);
			}
			else {
				assertEquals(6, trail0E);
				assertEquals("/*lead*/ foo  //c1\n  ", idx.getFullText(fooNode));
				assertEquals("bar  /*tail*/", idx.getFullText(barNode));
			}

			final List<Integer> visited = new ArrayList<Integer>();
			idx.forEachTrivia(lead0S, lead0E, new FlatCstTriviaIndex.TriviaVisitor() {
				@Override
				public void visit(int tokenIndex, int tokenType, int channel, int startChar, int stopChar) {
					visited.add(Integer.valueOf(tokenIndex));
				}
			});
			assertEquals(2, visited.size());
			assertEquals(0, visited.get(0).intValue());
			assertEquals(1, visited.get(1).intValue());

			final List<Integer> directLead = new ArrayList<Integer>();
			final List<Integer> directTrail = new ArrayList<Integer>();
			idx.forEachLeadingTrivia(fooNode, new FlatCstTriviaIndex.TriviaVisitor() {
				@Override
				public void visit(int tokenIndex, int tokenType, int channel, int startChar, int stopChar) {
					directLead.add(Integer.valueOf(tokenIndex));
				}
			});
			idx.forEachTrailingTrivia(fooNode, new FlatCstTriviaIndex.TriviaVisitor() {
				@Override
				public void visit(int tokenIndex, int tokenType, int channel, int startChar, int stopChar) {
					directTrail.add(Integer.valueOf(tokenIndex));
				}
			});
			assertEquals(visited, directLead);
			assertEquals(trail0E - trail0S, directTrail.size());
			int[] meta4 = new int[4];
			RuntimeTreeSupport.readTokenMeta4(cts, 2, meta4);
			assertEquals(1, meta4[0]);
			assertEquals(Token.DEFAULT_CHANNEL, meta4[1]);
			assertEquals(9, meta4[2]);
			assertEquals(11, meta4[3]);
		}

		// Prove ZERO CommonTokens were materialized across all 3 policy builds & queries!
		for (int i = 0; i < specs.length; i++) {
			assertNull("Packed token " + i + " must remain unmaterialized", cts.fastTokens.getExistingObject(i));
		}

		// Empty tree (comment-only file) captures all trivia in rootTail
		String commentOnly = "/*only*/  ";
		CommonTokenStream emptyTs = buildPackedLosslessStream(commentOnly, new int[][] {
			{ 2, Token.HIDDEN_CHANNEL, 0, 7 },
			{ 3, Token.HIDDEN_CHANNEL, 8, 9 },
			{ Token.EOF, Token.DEFAULT_CHANNEL, 10, 9 }
		});
		FlatCstBuilder eb = FlatCstBuilder.create(emptyTs, new String[] { "root" });
		eb.enterRule(0, 0);
		eb.exitRule();
		FlatCst emptyCst = eb.finish();
		FlatCstTriviaIndex eIdx = FlatCstTriviaIndex.build(emptyCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertTrue(eIdx.isLosslessSource());
		assertEquals(0, eIdx.getSyntaxTokenCount());
		assertEquals(0, eIdx.getRootTailTriviaStart());
		assertEquals(2, eIdx.getRootTailTriviaEnd());
		assertEquals(commentOnly, eIdx.getFullText(emptyCst.getRootIndex()));

		// Discarded off-channel tokens MUST reject build with IllegalStateException
		cts.setDiscardOffChannelTokens(true);
		try {
			FlatCstTriviaIndex.build(cst, TriviaPolicy.TRAILING_TO_NEWLINE);
			fail("Expected IllegalStateException when off-channel tokens were discarded");
		}
		catch (IllegalStateException expected) {
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void ng5FlatCstHybridSupportSpliceSubtreeAndSyntheticResolution() {
		CommonTokenStream cts = buildPackedLosslessStream("ab", new int[][] {
			{ 1, Token.DEFAULT_CHANNEL, 0, 0 },
			{ 2, Token.DEFAULT_CHANNEL, 1, 1 },
			{ Token.EOF, Token.DEFAULT_CHANNEL, 2, 1 }
		});
		ParserRuleContext island = new ParserRuleContext();
		island.setAltNumber(2);
		island.addChild(cts.get(0));
		CommonToken syn = new CommonToken(9, "<missing>");
		syn.setTokenIndex(-1);
		island.addErrorNode(syn);

		FlatCstBuilder b = FlatCstBuilder.create(cts, new String[] { "root" });
		int root = b.enterRule(0, 0);
		FlatCstHybridSupport.spliceSubtree(b, island);
		int lastIdx = FlatCstHybridSupport.lastAppendedNodeIndex(b);
		assertTrue(lastIdx > 0);
		int leafNode = b.addToken(1);
		assertEquals(2, FlatCstHybridSupport.nodeTokenType(b, leafNode));
		assertEquals("b", FlatCstHybridSupport.nodeTokenText(b, leafNode));
		assertEquals(1, FlatCstHybridSupport.nodeTokenIndex(b, leafNode));

		int synNode = b.addMissingToken(syn);
		assertEquals(9, FlatCstHybridSupport.nodeTokenType(b, synNode));
		assertEquals("<missing>", FlatCstHybridSupport.nodeTokenText(b, synNode));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(b, synNode));

		b.exitRule();
		FlatCst cst = b.finish();
		assertNotNull(cst);
		assertEquals(FlatCst.KIND_RULE, cst.getKind(cst.getFirstChild(root)));
	}
}
