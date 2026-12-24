/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.channels.Channels;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted correctness and branch-coverage tests for {@link CharStreams},
 * {@link CodePointBuffer.Builder#appendChunk(char[], int, int)},
 * {@link TokenStreamRewriter} primitive {@code OpIndexMap}, and
 * {@link Recognizer} lock-free {@code ClassValue} caches.
 */
public class TestCharStreamsAndRewriterCollections {

	@Test
	public void testCharStreamsIso88591AsciiFastUtf8Utf16AndEdgeCases() throws Exception {
		// ISO-8859-1: empty, exact size, growth from inputSize=0, high bytes 0x80..0xFF
		byte[] isoBytes = new byte[5000];
		for (int i = 0; i < isoBytes.length; i++) {
			isoBytes[i] = (byte) (i & 0xFF);
		}
		assertEquals("", CharStreams.fromStream(
			new ByteArrayInputStream(new byte[0]), StandardCharsets.ISO_8859_1, "empty-iso", 0).toString());
		CharStream isoExact = CharStreams.fromStream(
			new ByteArrayInputStream(isoBytes), StandardCharsets.ISO_8859_1, "exact-iso", isoBytes.length);
		assertEquals(isoBytes.length, isoExact.size());
		assertEquals(0xFF, isoExact.LA(256));
		CharStream isoZeroHint = CharStreams.fromStream(
			new ByteArrayInputStream(isoBytes), StandardCharsets.ISO_8859_1, "zero-iso", 0);
		assertEquals(isoBytes.length, isoZeroHint.size());

		// UTF-8 pure ASCII > 8192 bytes, exact size, and inputSize=0 growth
		StringBuilder asciiSb = new StringBuilder(10000);
		for (int i = 0; i < 10000; i++) {
			asciiSb.append((char) ('a' + (i % 26)));
		}
		String bigAscii = asciiSb.toString();
		byte[] bigAsciiBytes = bigAscii.getBytes(StandardCharsets.UTF_8);
		assertEquals("", CharStreams.fromStream(
			new ByteArrayInputStream(new byte[0]), StandardCharsets.UTF_8, "empty-utf8", 0).toString());
		assertEquals(bigAscii, CharStreams.fromStream(
			new ByteArrayInputStream(bigAsciiBytes), StandardCharsets.UTF_8, "exact-utf8", bigAsciiBytes.length).toString());
		assertEquals(bigAscii, CharStreams.fromStream(
			new ByteArrayInputStream(bigAsciiBytes), StandardCharsets.UTF_8, "zero-utf8", 0).toString());

		// Non-ASCII at byte 0 with inputSize=0 (pos == buf.length non-ASCII probe)
		String leadingUni = "\u4e2d\u6587\uD83D\uDE00abc";
		assertEquals(leadingUni, CharStreams.fromStream(
			new ByteArrayInputStream(leadingUni.getBytes(StandardCharsets.UTF_8)),
			StandardCharsets.UTF_8, "lead-uni", 0).toString());

		// Non-ASCII right at EOF-probe byte (pos == initialSize)
		String tailProbeUni = "abcdef\u00E9!";
		assertEquals(tailProbeUni, CharStreams.fromStream(
			new ByteArrayInputStream(tailProbeUni.getBytes(StandardCharsets.UTF_8)),
			StandardCharsets.UTF_8, "tail-probe", 6).toString());

		// Non-ASCII inside SWAR chunk + US_ASCII malformed replacement
		String midUni = bigAscii.substring(0, 50) + "\uD83D\uDE00" + bigAscii.substring(0, 50);
		assertEquals(midUni, CharStreams.fromStream(
			new ByteArrayInputStream(midUni.getBytes(StandardCharsets.UTF_8)),
			StandardCharsets.UTF_8, "mid-uni", -1).toString());
		byte[] badAscii = new byte[] { 'a', 'b', (byte) 0xFF, 'c' };
		assertEquals("ab\uFFFDc", CharStreams.fromStream(
			new ByteArrayInputStream(badAscii), StandardCharsets.US_ASCII).toString());

		// Non-ASCII-fast-path charset (UTF-16BE) via decodeRemainingStream
		String utf16Str = "hello \u4e2d\u6587 \uD83D\uDE00 world";
		assertEquals(utf16Str, CharStreams.fromStream(
			new ByteArrayInputStream(utf16Str.getBytes(StandardCharsets.UTF_16BE)),
			StandardCharsets.UTF_16BE).toString());

		// Untrusted inflated inputSize (> 1 MiB, <= MAX_ARRAY_SIZE) is capped safely without OOM
		assertEquals("tiny", CharStreams.fromStream(
			new ByteArrayInputStream("tiny".getBytes(StandardCharsets.UTF_8)),
			StandardCharsets.UTF_8, "huge-hint", 10L << 20).toString());
		// inputSize > MAX_ARRAY_SIZE throws IOException
		try {
			CharStreams.fromStream(
				new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8)),
				StandardCharsets.UTF_8, "overflow-hint", Long.MAX_VALUE);
			fail("Expected IOException on inputSize > MAX_ARRAY_SIZE");
		}
		catch (IOException expected) {
		}

		// Custom stream returning 0 bytes once and verifying close() on IOException
		final AtomicBoolean zeroReturned = new AtomicBoolean(false);
		final byte[] payload = "0123456789\u00E9".getBytes(StandardCharsets.UTF_8);
		InputStream zeroChunkStream = new InputStream() {
			int idx = 0;
			@Override public int read() { return idx < payload.length ? (payload[idx++] & 0xFF) : -1; }
			@Override public int read(byte[] b, int off, int len) {
				if (zeroReturned.compareAndSet(false, true)) {
					return 0;
				}
				if (idx >= payload.length) {
					return -1;
				}
				int n = Math.min(len, Math.min(3, payload.length - idx));
				System.arraycopy(payload, idx, b, off, n);
				idx += n;
				return n;
			}
		};
		assertEquals("0123456789\u00E9", CharStreams.fromStream(zeroChunkStream, StandardCharsets.UTF_8).toString());

		final AtomicBoolean closedOnErr = new AtomicBoolean(false);
		InputStream failingStream = new InputStream() {
			@Override public int read() throws IOException { throw new IOException("boom"); }
			@Override public int read(byte[] b, int off, int len) throws IOException { throw new IOException("boom"); }
			@Override public void close() { closedOnErr.set(true); }
		};
		try {
			CharStreams.fromStream(failingStream, StandardCharsets.UTF_8);
			fail("Expected IOException");
		}
		catch (IOException expected) {
		}
		assertTrue("InputStream must be closed in finally on IOException", closedOnErr.get());

		// Real File / Path / FileInputStream auto-size detection
		Path tmp = Files.createTempFile("antlr4-charstreams-", ".txt");
		try {
			Files.write(tmp, midUni.getBytes(StandardCharsets.UTF_8));
			assertEquals(midUni, CharStreams.fromPath(tmp).toString());
			assertEquals(midUni, CharStreams.fromFile(tmp.toFile()).toString());
			assertEquals(midUni, CharStreams.fromFileName(tmp.toString()).toString());
			try (FileInputStream fis = new FileInputStream(tmp.toFile())) {
				assertEquals(midUni, CharStreams.fromStream(fis, StandardCharsets.UTF_8).toString());
			}
		}
		finally {
			Files.deleteIfExists(tmp);
		}
	}

	@Test
	public void testCrossChunkSurrogatePairsInReaderChannelAndBuilder() throws Exception {
		// Place a supplementary code point across the 4096-char Reader chunk boundary (4095=high, 4096=low)
		StringBuilder sb = new StringBuilder(4105);
		for (int i = 0; i < 4095; i++) {
			sb.append('x');
		}
		sb.append("\uD83D\uDE00");
		sb.append("tail");
		String expected = sb.toString();

		CharStream fromReader = CharStreams.fromReader(new StringReader(expected), "split-reader");
		assertEquals(4095 + 1 + 4, fromReader.size());
		assertEquals(0x1F600, fromReader.LA(4096));
		assertEquals(expected, fromReader.toString());

		// Split UTF-8 supplementary code point across tiny bufferSize=8 channel decode
		byte[] utf8 = expected.getBytes(StandardCharsets.UTF_8);
		CharStream fromChan = CharStreams.fromChannel(
			Channels.newChannel(new ByteArrayInputStream(utf8)),
			StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, "split-chan", utf8.length);
		assertEquals(4095 + 1 + 4, fromChan.size());
		assertEquals(0x1F600, fromChan.LA(4096));
		assertEquals(expected, fromChan.toString());

		// CodePointBuffer.Builder.appendChunk length <= 0 no-op + split pair + trailing lone high flush
		CodePointBuffer.Builder b = CodePointBuffer.builder(4);
		b.appendChunk(new char[0], 0, 0);
		b.appendChunk(new char[] { 'a', '\uD83D' }, 0, 2);
		b.appendChunk(new char[] { '\uDE00', 'b', '\uD800' }, 0, 3);
		CodePointBuffer cpb = b.build();
		CodePointCharStream cs = CodePointCharStream.fromBuffer(cpb);
		assertEquals(4, cs.size());
		assertEquals('a', cs.LA(1));
		assertEquals(0x1F600, cs.LA(2));
		assertEquals('b', cs.LA(3));
		assertEquals(0xD800, cs.LA(4));
	}

	@Test
	public void testTokenStreamRewriterOpIndexMapGrowthDeletionAndSubclassOverride() {
		// Create 60 tokens so OpIndexMap grows past 16/32 and exercises probe-chain backward-shift delete
		List<Token> toks = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			CommonToken t = new CommonToken(1, "t" + i);
			t.setTokenIndex(i);
			toks.add(t);
		}
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(toks));
		stream.fill();

		TokenStreamRewriter rw = new TokenStreamRewriter(stream);
		// Populate colliding indices modulo 16 and 32, plus overlapping deletes and insertBefore/insertAfter
		for (int i = 0; i < 40; i += 2) {
			rw.replace(i, i, "R" + i);
		}
		rw.insertBefore(4, "B4:");
		rw.insertAfter(4, ":A4");
		rw.delete(10, 14);
		rw.delete(12, 16);
		String out = rw.getText();
		assertTrue(out.contains("B4:R4:A4"));
		assertFalse(out.contains("R10"));
		assertFalse(out.contains("R14"));
		assertTrue(out.contains("R38"));
		assertTrue(out.contains("t59"));

		// Subclass overriding protected reduceToSingleOperationPerIndex takes legacy Map path
		final AtomicBoolean overrideCalled = new AtomicBoolean(false);
		TokenStreamRewriter subRw = new TokenStreamRewriter(stream) {
			@Override
			protected Map<Integer, RewriteOperation> reduceToSingleOperationPerIndex(List<RewriteOperation> rewrites) {
				overrideCalled.set(true);
				return super.reduceToSingleOperationPerIndex(rewrites);
			}
		};
		subRw.replace(0, 0, "SUB0");
		subRw.insertBefore(0, "PRE:");
		String subOut = subRw.getText();
		assertTrue(overrideCalled.get());
		assertTrue(subOut.startsWith("PRE:SUB0t1"));

		// Duplicate surviving op at same index triggers Error in both OpIndexMap and protected Map
		TokenStreamRewriter dupRw = new TokenStreamRewriter(stream);
		List<TokenStreamRewriter.RewriteOperation> dupList = new ArrayList<>();
		dupList.add(new TokenStreamRewriter.RewriteOperation(stream, 3, "a"));
		dupList.add(new TokenStreamRewriter.RewriteOperation(stream, 3, "b"));
		try {
			dupRw.reduceToSingleOperationPerIndex(dupList);
			fail("Expected Error on duplicate op per index");
		}
		catch (Error expected) {
		}
	}

	private static class StaticNamesRecognizer extends Parser {
		private static final String[] RULES = { "r0", "r1" };
		private static final Vocabulary VOCAB = new VocabularyImpl(
			new String[] { null, "'a'" }, new String[] { null, "A" });
		StaticNamesRecognizer() { super(null); }
		@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A" }; }
		@Override public String[] getRuleNames() { return RULES; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "Static.g4"; }
		@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
	}

	private static class DynamicNamesRecognizer extends StaticNamesRecognizer {
		private final String[] dynamicRules;
		DynamicNamesRecognizer(String[] rules) { this.dynamicRules = rules; }
		@Override public String[] getRuleNames() { return dynamicRules; }
	}

	private static class CustomParserInterpreter extends ParserInterpreter {
		CustomParserInterpreter(Vocabulary vocab, List<String> ruleNames, ATN atn) {
			super("CustomInterp.g4", vocab, ruleNames, atn, null);
		}
	}

	@Test
	public void testRecognizerClassValueIdentityCacheAndDynamicFallback() {
		StaticNamesRecognizer r1 = new StaticNamesRecognizer();
		StaticNamesRecognizer r2 = new StaticNamesRecognizer();
		Map<String, Integer> tok1 = r1.getTokenTypeMap();
		Map<String, Integer> tok2 = r2.getTokenTypeMap();
		assertSame(tok1, tok2);
		assertEquals(Integer.valueOf(1), tok1.get("A"));
		assertEquals(Integer.valueOf(1), tok1.get("'a'"));

		Map<String, Integer> rule1 = r1.getRuleIndexMap();
		Map<String, Integer> rule2 = r2.getRuleIndexMap();
		assertSame(rule1, rule2);
		assertEquals(Integer.valueOf(1), rule1.get("r1"));

		// Dynamic distinct arrays with same class fall back to WeakHashMap seamlessly
		DynamicNamesRecognizer d1 = new DynamicNamesRecognizer(new String[] { "x" });
		DynamicNamesRecognizer d2 = new DynamicNamesRecognizer(new String[] { "y", "z" });
		assertEquals(Integer.valueOf(0), d1.getRuleIndexMap().get("x"));
		assertEquals(Integer.valueOf(1), d2.getRuleIndexMap().get("z"));
		assertNotNull(d1.getTokenTypeMap());

		// ParserInterpreter subclass (such as GrammarParserInterpreter) must start in DYNAMIC mode
		ATN interpAtn = new ATN(ATNType.PARSER, 2);
		Vocabulary vA = new VocabularyImpl(new String[] { null, "'x'" }, new String[] { null, "X" });
		Vocabulary vB = new VocabularyImpl(new String[] { null, "'y'" }, new String[] { null, "Y" });
		CustomParserInterpreter pi1 = new CustomParserInterpreter(vA, java.util.Collections.singletonList("p1"), interpAtn);
		CustomParserInterpreter pi2 = new CustomParserInterpreter(vB, java.util.Collections.singletonList("p2"), interpAtn);
		assertEquals(Integer.valueOf(1), pi1.getTokenTypeMap().get("X"));
		assertEquals(Integer.valueOf(1), pi2.getTokenTypeMap().get("Y"));
		assertEquals(Integer.valueOf(0), pi1.getRuleIndexMap().get("p1"));
		assertEquals(Integer.valueOf(0), pi2.getRuleIndexMap().get("p2"));
		// Verify ClassValue slot for CustomParserInterpreter started in DYNAMIC mode without pinning
		ClassValue<Recognizer.IdentityCacheSlot> cv = Recognizer.IdentityCacheSlot.newClassCache();
		assertSame(Recognizer.IdentityCacheSlot.DYNAMIC, cv.get(CustomParserInterpreter.class).state);
	}
}
