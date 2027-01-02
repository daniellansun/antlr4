/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link DirectUtf8FileWriter} and {@link InterpreterDataGenerator}
 * direct-streaming parity across ASCII, non-ASCII promotion, charsets, and edge cases.
 */
public class TestDirectUtf8FileWriterAndInterp {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testPureAsciiAllMethodsAndWriteIntAndBounds() throws Exception {
		File out = tmp.newFile("pure_ascii.txt");
		StringBuilder expected = new StringBuilder();

		try (FileOutputStream fos = new FileOutputStream(out);
			 Writer w = DirectUtf8FileWriter.open(fos, StandardCharsets.UTF_8, 1024)) {
			assertTrue(w instanceof DirectUtf8FileWriter);
			DirectUtf8FileWriter dw = (DirectUtf8FileWriter) w;

			dw.write('A');
			expected.append('A');
			// High 16 bits must be ignored just like java.io.Writer.write(int)
			dw.write(0x10042);
			expected.append('B');

			char[] arr = "0123456789abcdef".toCharArray();
			dw.write(arr, 2, 5);
			expected.append(arr, 2, 5);
			dw.write(arr, 0, 0); // zero-length no-op

			dw.write("hello world", 3, 5);
			expected.append("hello world", 3, 8);
			dw.write("hello", 0, 0); // zero-length no-op

			dw.append(null);
			expected.append("null");
			dw.append((CharSequence) null, 1, 3);
			expected.append("ul");
			dw.append("empty", 2, 2); // zero-length no-op
			dw.append(CharBuffer.wrap("charbuf-seq"), 4, 11);
			expected.append("buf-seq");

			int[] nums = { 0, 1, 9, 10, 42, -1, -9, -10, -12345, Integer.MAX_VALUE, Integer.MIN_VALUE };
			for (int n : nums) {
				dw.writeInt(n);
				dw.write(',');
				expected.append(n).append(',');
			}

			// Exceed internal 1024-byte buffer across multiple flushes
			StringBuilder chunk = new StringBuilder();
			for (int i = 0; i < 1500; i++) {
				chunk.append((char) ('a' + (i % 26)));
			}
			dw.write(chunk.toString());
			expected.append(chunk);
			dw.write(chunk.toString().toCharArray(), 0, chunk.length());
			expected.append(chunk);
			dw.append(chunk);
			expected.append(chunk);

			dw.flush();

			// Bulk writeBracketedInts: empty, single MIN_VALUE, and >200 ints exceeding 1024-byte buf
			dw.writeBracketedInts(new int[0]);
			expected.append("[]");
			dw.writeBracketedInts(new int[] { Integer.MIN_VALUE });
			expected.append("[-2147483648]");
			int[] many = new int[260];
			expected.append('[');
			for (int i = 0; i < many.length; i++) {
				int v = (i == 0) ? Integer.MIN_VALUE : (i == 1 ? Integer.MAX_VALUE : ((i % 2 == 0) ? i * 13 : -i * 7));
				many[i] = v;
				if (i > 0) expected.append(", ");
				expected.append(v);
			}
			expected.append(']');
			dw.writeBracketedInts(many);

			// Exact buffer-boundary flushes covering DirectUtf8FileWriter L93, L206, L238-240, L256-257, L383-384 & L180
			// 1) write(int) when pos == buf.length (1024): write 1025 single ASCII chars
			dw.flush();
			for (int i = 0; i < 1025; i++) {
				dw.write('a');
				expected.append('a');
			}
			// 2) writeInt when buf.length - pos < 12: fill 1020 bytes, then writeInt(123)
			dw.flush();
			for (int i = 0; i < 1020; i++) {
				dw.write('b');
				expected.append('b');
			}
			dw.writeInt(123);
			expected.append(123);
			// 3) writeBracketedInts when cap - p < 14 BEFORE '[': fill 1016 bytes, then writeBracketedInts
			dw.flush();
			for (int i = 0; i < 1016; i++) {
				dw.write('c');
				expected.append('c');
			}
			dw.writeBracketedInts(new int[] { 1 });
			expected.append("[1]");
			// 4) writeBracketedInts when p == cap right BEFORE ']': fill 1020 bytes -> '['(1) + '1'(1) + ', '(2) = 1024 -> flush before ']'!
			dw.flush();
			for (int i = 0; i < 1019; i++) {
				dw.write('d');
				expected.append('d');
			}
			dw.writeBracketedInts(new int[] { 1234 }); // '[' + "1234" = 5 bytes -> 1019+5=1024 -> p==cap before ']'!
			expected.append("[1234]");
			// 5) writeAsciiSequence > 1024-char CharBuffer hits avail == 0 flush inside loop
			dw.flush();
			StringBuilder cbData = new StringBuilder(1100);
			for (int i = 0; i < 1100; i++) {
				cbData.append('z');
			}
			dw.append(CharBuffer.wrap(cbData.toString()));
			expected.append(cbData);
			// 6) Short (< 128) String & StringBuilder append branches
			dw.append("shortS", 0, 6);
			expected.append("shortS");
			dw.append(new StringBuilder("shortSb"), 0, 7);
			expected.append("shortSb");

			// Bounds and null validation
			assertThrowsIobe(() -> dw.write(arr, -1, 1));
			assertThrowsIobe(() -> dw.write(arr, 0, -1));
			assertThrowsIobe(() -> dw.write(arr, arr.length, 1));
			assertThrowsIobe(() -> dw.write("abc", -1, 1));
			assertThrowsIobe(() -> dw.write("abc", 0, -1));
			assertThrowsIobe(() -> dw.write("abc", 2, 5));
			assertThrowsIobe(() -> dw.append("abc", -1, 1));
			assertThrowsIobe(() -> dw.append("abc", 2, 1));
			assertThrowsIobe(() -> dw.append("abc", 0, 5));

			dw.close();
			dw.close(); // idempotent close

			assertThrowsIo(() -> dw.write('x'));
			assertThrowsIo(() -> dw.write(arr, 0, 1));
			assertThrowsIo(() -> dw.write("x", 0, 1));
			assertThrowsIo(() -> dw.append("x"));
			assertThrowsIo(() -> dw.writeInt(1));
			assertThrowsIo(() -> dw.writeBracketedInts(new int[] { 1 }));
			assertThrowsIo(dw::flush);
		}

		assertArrayEquals(expected.toString().getBytes(StandardCharsets.UTF_8), Files.readAllBytes(out.toPath()));
	}

	@Test
	public void testBulkChunkedSimdAndSplitSurrogateParityAcrossCharsets() throws Exception {
		// Null charset -> platform default & small bufSize clamped to 1024
		File defFile = tmp.newFile("default_cs.txt");
		try (FileOutputStream fos = new FileOutputStream(defFile);
			 Writer w = DirectUtf8FileWriter.open(fos, null, 64)) {
			w.write("hello");
		}
		assertEquals("hello", new String(Files.readAllBytes(defFile.toPath()), Charset.defaultCharset()));

		Charset[] charsets = { StandardCharsets.UTF_8, StandardCharsets.US_ASCII, StandardCharsets.ISO_8859_1 };
		// Build > 65536-char payload with surrogate pair straddling exact 65536 boundary + trailing split surrogate
		StringBuilder big = new StringBuilder(66000);
		for (int i = 0; i < 65535; i++) {
			big.append((char) ('a' + (i % 26)));
		}
		big.append("\uD83D\uDE00"); // high at 65535, low at 65536 -> crosses 65536 boundary!
		big.append("tail-\u00e9-\u4e2d-end");
		String bigStr = big.toString();

		StringBuilder splitHead = new StringBuilder(140);
		for (int i = 0; i < 135; i++) {
			splitHead.append('x');
		}
		splitHead.append('\uD83D'); // trailing high surrogate across separate write calls!

		for (Charset cs : charsets) {
			// 1. Bulk String + StringBuilder across 65536 boundary + subranges
			File f1 = tmp.newFile("bulk_" + cs.name() + ".txt");
			ByteArrayOutputStream ref1 = new ByteArrayOutputStream();
			try (FileOutputStream fos = new FileOutputStream(f1);
				 Writer dw = DirectUtf8FileWriter.open(fos, cs, 1024);
				 OutputStreamWriter rw = new OutputStreamWriter(ref1, cs)) {
				dw.write("hdr:"); rw.write("hdr:");
				dw.write(bigStr); rw.write(bigStr);
				dw.write(bigStr, 10, 300); rw.write(bigStr, 10, 300);
				dw.append(big); rw.append(big);
				dw.append(big, 5, 250); rw.append(big, 5, 250);
				// Short String (< 128) with non-ASCII promotes via writeAsciiString
				dw.write("short-\u00e9"); rw.write("short-\u00e9");
				if (dw instanceof DirectUtf8FileWriter) {
					((DirectUtf8FileWriter) dw).writeBracketedInts(new int[0]); rw.write("[]");
					((DirectUtf8FileWriter) dw).writeBracketedInts(new int[] { 7, -42, Integer.MIN_VALUE });
					rw.write("[7, -42, -2147483648]");
				}
			}
			assertArrayEquals("bulk parity mismatch for " + cs, ref1.toByteArray(), Files.readAllBytes(f1.toPath()));

			// 2. Split surrogate pair across two separate bulk writes (must match OutputStreamWriter!)
			File f2 = tmp.newFile("split_surr_" + cs.name() + ".txt");
			ByteArrayOutputStream ref2 = new ByteArrayOutputStream();
			try (FileOutputStream fos = new FileOutputStream(f2);
				 Writer dw = DirectUtf8FileWriter.open(fos, cs, 1024);
				 OutputStreamWriter rw = new OutputStreamWriter(ref2, cs)) {
				dw.write(splitHead.toString()); rw.write(splitHead.toString());
				dw.write("\uDE00-after"); rw.write("\uDE00-after");
			}
			assertArrayEquals("split surrogate mismatch for " + cs, ref2.toByteArray(), Files.readAllBytes(f2.toPath()));

			// 3. Trailing unpaired high surrogate at EOF via StringBuilder append
			File f3 = tmp.newFile("unpaired_eof_" + cs.name() + ".txt");
			ByteArrayOutputStream ref3 = new ByteArrayOutputStream();
			try (FileOutputStream fos = new FileOutputStream(f3);
				 Writer dw = DirectUtf8FileWriter.open(fos, cs, 1024);
				 OutputStreamWriter rw = new OutputStreamWriter(ref3, cs)) {
				dw.append(splitHead); rw.append(splitHead);
			}
			assertArrayEquals("unpaired trailing surrogate mismatch for " + cs,
				ref3.toByteArray(), Files.readAllBytes(f3.toPath()));
		}
	}

	@Test
	public void testLazyPromotionAndCharsetParityAgainstOutputStreamWriter() throws Exception {
		Charset[] charsets = {
			StandardCharsets.UTF_8,
			StandardCharsets.US_ASCII,
			StandardCharsets.ISO_8859_1,
			StandardCharsets.UTF_16BE
		};
		// Covers pure ASCII prefix, BMP non-ASCII, astral surrogate pair, and unpaired high surrogate
		final String sample = "prefix-\u00e9-\u4e2d-\uD83D\uDE00-\uD800-tail";
		for (Charset cs : charsets) {
			for (int mode = 0; mode < 4; mode++) {
				File f = tmp.newFile("promo_" + cs.name() + "_" + mode + ".txt");
				ByteArrayOutputStream refBytes = new ByteArrayOutputStream();
				try (FileOutputStream fos = new FileOutputStream(f);
					 Writer dw = DirectUtf8FileWriter.open(fos, cs, 1024);
					 OutputStreamWriter ref = new OutputStreamWriter(refBytes, cs)) {
					if (mode == 0) {
						// Promote via write(int)
						for (int i = 0; i < sample.length(); i++) {
							dw.write(sample.charAt(i));
							ref.write(sample.charAt(i));
						}
					}
					else if (mode == 1) {
						// Promote via write(char[], int, int)
						char[] c = sample.toCharArray();
						dw.write(c, 0, c.length);
						ref.write(c, 0, c.length);
					}
					else if (mode == 2) {
						// Promote via write(String, int, int)
						dw.write(sample, 0, sample.length());
						ref.write(sample, 0, sample.length());
					}
					else {
						// Promote via append(CharSequence, int, int)
						dw.append(CharBuffer.wrap(sample), 0, sample.length());
						ref.append(CharBuffer.wrap(sample), 0, sample.length());
					}
					// Post-promotion writes via all methods including writeInt & flush
					dw.write('!');
					ref.write('!');
					dw.write("after".toCharArray(), 0, 5);
					ref.write("after".toCharArray(), 0, 5);
					dw.write("str", 0, 3);
					ref.write("str", 0, 3);
					dw.append("app", 0, 3);
					ref.append("app", 0, 3);
					if (dw instanceof DirectUtf8FileWriter) {
						((DirectUtf8FileWriter) dw).writeInt(-98765);
						ref.write("-98765");
					}
					dw.flush();
					ref.flush();
				}
				assertArrayEquals("Mismatch for charset=" + cs + " mode=" + mode,
					refBytes.toByteArray(), Files.readAllBytes(f.toPath()));
			}
		}
	}

	@Test
	public void testInterpreterDataGeneratorDirectMatchesGenerateAcrossEncodings() throws Exception {
		for (String enc : new String[] { "UTF-8", "UTF-16BE" }) {
			File outDir = tmp.newFolder("interp_" + enc);
			ErrorQueue eq = new ErrorQueue();
			Tool tool = ToolTestSupport.newQuietTool(eq, "-o", outDir.getAbsolutePath(), "-encoding", enc);
			Grammar g = tool.createGrammar(tool.parse("Calc.g4", new ANTLRStringStream(
				"grammar Calc;\n"
				+ "options { language = Java; }\n"
				+ "expr : expr '+' expr | INT ;\n"
				+ "INT : [0-9]+ ;\n"
				+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n")));
			g.fileName = "Calc.g4";
			tool.process(g, true);
			assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());

			File parserInterp = new File(outDir, "Calc.interp");
			File lexerInterp = new File(outDir, "CalcLexer.interp");
			assertTrue(parserInterp.isFile());
			assertTrue(lexerInterp.isFile());

			Charset cs = Charset.forName(enc);
			assertArrayEquals(
				InterpreterDataGenerator.generate(g).getBytes(cs),
				Files.readAllBytes(parserInterp.toPath()));
			assertArrayEquals(
				InterpreterDataGenerator.generate(g.implicitLexer).getBytes(cs),
				Files.readAllBytes(lexerInterp.toPath()));

			// Separate lexer grammar with custom channels & modes exercises writeDirect lexer sections
			Grammar lg = tool.createGrammar(tool.parse("ChLex.g4", new ANTLRStringStream(
				"lexer grammar ChLex;\n"
				+ "channels { CUSTOM_CH }\n"
				+ "A : 'a' -> pushMode(M1) ;\n"
				+ "WS : [ \\t]+ -> channel(CUSTOM_CH) ;\n"
				+ "mode M1;\n"
				+ "B : 'b' -> popMode ;\n")));
			lg.fileName = "ChLex.g4";
			tool.process(lg, true);
			File lexOnlyInterp = new File(outDir, "ChLex.interp");
			assertTrue(lexOnlyInterp.isFile());
			assertArrayEquals(
				InterpreterDataGenerator.generate(lg).getBytes(cs),
				Files.readAllBytes(lexOnlyInterp.toPath()));
		}
	}

	private interface IoAction {
		void run() throws IOException;
	}

	private static void assertThrowsIobe(IoAction action) {
		try {
			action.run();
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void assertThrowsIo(IoAction action) {
		try {
			action.run();
			fail("expected IOException on closed writer");
		}
		catch (IOException expected) {
			// expected
		}
	}
}
