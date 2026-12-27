/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@code F22-TEXT} unit tests covering:
 * <ul>
 *   <li>{@link CodePointCharStream#matchesExact} and {@code hashBmpSlice} across
 *       all 4 concrete stream subclasses;</li>
 *   <li>read-only fixed-literal resolution in {@link CommonToken#getText()} and
 *       {@link CommonTokenFactory#create} (including all 5 soundness traps);</li>
 *   <li>standalone opt-in {@link TokenTextCache}.</li>
 * </ul>
 */
public class TestF22TokenTextAndCache {
	private static CodePointCharStream stringStream(String s) {
		CodePointCharStream cs = CharStreams.fromString(s);
		assertEquals(CodePointCharStream.CodePointStringCharStream.class, cs.getClass());
		return cs;
	}

	private static CodePointCharStream byteStream(String latin1) {
		byte[] bytes = latin1.getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream cs = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)));
		assertEquals(CodePointCharStream.CodePoint8BitCharStream.class, cs.getClass());
		return cs;
	}

	private static CodePointCharStream charStream(String bmp) {
		char[] chars = bmp.toCharArray();
		CodePointCharStream cs = CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(chars)));
		assertEquals(CodePointCharStream.CodePoint16BitCharStream.class, cs.getClass());
		return cs;
	}

	private static CodePointCharStream intStream(int... cps) {
		CodePointCharStream cs = CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)));
		assertEquals(CodePointCharStream.CodePoint32BitCharStream.class, cs.getClass());
		return cs;
	}

	@Test
	public void matchesExactAndHashBmpSliceAcrossAllFourStreamTypes() {
		CodePointCharStream[] streams = new CodePointCharStream[] {
			stringStream("ab\u00E9cd"),
			byteStream("ab\u00E9cd"),
			charStream("ab\u00E9cd"),
			intStream('a', 'b', 0x00E9, 'c', 'd')
		};
		for (CodePointCharStream cs : streams) {
			String name = cs.getClass().getSimpleName();
			assertTrue(name, cs.matchesExact(0, "ab"));
			assertTrue(name, cs.matchesExact(1, "b\u00E9c"));
			assertTrue(name, cs.matchesExact(3, "cd"));
			assertTrue(name, cs.matchesExact(5, ""));
			assertFalse(name, cs.matchesExact(0, "ax"));
			assertFalse(name, cs.matchesExact(1, "b\u00E8c"));
			assertFalse(name, cs.matchesExact(3, "ce"));
			assertFalse(name, cs.matchesExact(-1, "ab"));
			assertFalse(name, cs.matchesExact(4, "cd"));
			assertFalse(name, cs.matchesExact(6, ""));
			assertFalse(name, cs.matchesExact(Integer.MAX_VALUE, "a"));

			assertEquals(name, "ab\u00E9".hashCode() & 0xFFFFFFFFL, cs.hashBmpSlice(0, 2));
			assertEquals(name, "b\u00E9cd".hashCode() & 0xFFFFFFFFL, cs.hashBmpSlice(1, 4));
		}

		// 16-bit non-Latin1 BMP & 32-bit SMP / negative code point edges
		CodePointCharStream cjk = charStream("\u4E2D\u6587ab");
		assertTrue(cjk.matchesExact(0, "\u4E2D\u6587"));
		assertFalse(cjk.matchesExact(0, "\u4E2D\u6588"));
		assertEquals("\u4E2D\u6587".hashCode() & 0xFFFFFFFFL, cjk.hashBmpSlice(0, 1));

		CodePointCharStream smp = intStream('a', 0x1F600, 'b', -1);
		assertTrue(smp.matchesExact(0, "a"));
		assertFalse(smp.matchesExact(1, "\uD83D"));
		assertEquals(-1L, smp.hashBmpSlice(0, 1));
		assertEquals(-1L, smp.hashBmpSlice(2, 3));
		assertEquals('b' & 0xFFFFFFFFL, smp.hashBmpSlice(2, 2));
	}

	@Test
	public void commonTokenGetTextSharesCanonicalLiteralReadOnlyAcrossAllStreams() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "public");
		b.literal(2, "caf\u00E9");
		b.literal(3, "==");
		b.literal(4, " ");
		ATN atn = b.build();

		CodePointCharStream[] streams = new CodePointCharStream[] {
			stringStream("public public caf\u00E9 =="),
			byteStream("public public caf\u00E9 =="),
			charStream("public public caf\u00E9 =="),
			intStream('p', 'u', 'b', 'l', 'i', 'c', ' ', 'p', 'u', 'b', 'l', 'i', 'c', ' ',
				'c', 'a', 'f', 0x00E9, ' ', '=', '=')
		};
		for (CodePointCharStream cs : streams) {
			LexerInterpreter lexer = LexerAtnTestBuilder.lexer(atn, cs);
			assertSame(CommonTokenFactory.DEFAULT, lexer.getTokenFactory());
			CommonToken t1 = (CommonToken) lexer.nextToken();
			lexer.nextToken(); // space
			CommonToken t2 = (CommonToken) lexer.nextToken();
			lexer.nextToken(); // space
			CommonToken t3 = (CommonToken) lexer.nextToken();
			lexer.nextToken(); // space
			CommonToken t4 = (CommonToken) lexer.nextToken();

			assertNull("read-only getText must not mutate CommonToken.text", t1.text);
			String s1 = t1.getText();
			String s2 = t2.getText();
			assertEquals("public", s1);
			assertSame("repeated fixed literals must share canonical String", s1, s2);
			assertNull("CommonToken.text must remain null after getText()", t1.text);
			assertNull("CommonToken.text must remain null after getText()", t2.text);
			assertEquals("caf\u00E9", t3.getText());
			assertEquals("==", t4.getText());
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void commonTokenGetTextSoundnessAllFiveTrapsAndBounds() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "if");
		// Trap 1: caseInsensitive ('IF' / 'if') -> SetTransition
		b.sets(2, IntervalSet.of('I').or(IntervalSet.of('i')), IntervalSet.of('F').or(IntervalSet.of('f')));
		// Trap 2: -> type(3) aliases 'bar' to type 3
		b.literal(3, "foo");
		b.literal(4, "bar", new LexerTypeAction(3));
		// Trap 5: ANTLR escaped literal (stored unescaped in ATN)
		b.literal(5, "\r\n");
		// Extra exclusions: -> more, custom action, SMP emoji
		b.literal(6, "mr", LexerMoreAction.INSTANCE);
		b.literal(7, "cu", new LexerCustomAction(0, 0));
		b.chain(8, new int[] { 0x1F600, 0x1F601 });
		ATN atn = b.build();

		// Trap 1: case-insensitive input "IF"
		CodePointCharStream cs = byteStream("IF if foo bar \r\n xy");
		LexerInterpreter lex = LexerAtnTestBuilder.lexer(atn, cs);

		CommonToken ciTok = new CommonToken(Tuple.create(lex, cs), 2, 0, 0, 1);
		assertEquals("IF", ciTok.getText());

		// Trap 2: -> type(3) excludes type 3; both "foo" and "bar" read actual text
		CommonToken fooTok = new CommonToken(Tuple.create(lex, cs), 3, 0, 6, 8);
		CommonToken barTok = new CommonToken(Tuple.create(lex, cs), 3, 0, 10, 12);
		assertEquals("foo", fooTok.getText());
		assertEquals("bar", barTok.getText());
		assertNotSame(fooTok.getText(), new CommonToken(Tuple.create(lex, cs), 3, 0, 6, 8).getText());

		// Trap 3: setText(...) followed by setText(null)
		CommonToken ifTok = new CommonToken(Tuple.create(lex, cs), 1, 0, 3, 4);
		String canonicalIf = ifTok.getText();
		assertEquals("if", canonicalIf);
		ifTok.setText("override");
		assertEquals("override", ifTok.getText());
		ifTok.setText(null);
		assertSame(canonicalIf, ifTok.getText());
		assertNull(ifTok.text);

		// Trap 4: WritableToken mutation (setType / setStartIndex / setStopIndex)
		// Mutate "IF" token's type to fixed-literal type 1 ("if") -> matchesExact rejects!
		ciTok.setType(1);
		assertEquals("IF", ciTok.getText());
		// Mutate ifTok's indices to point to "foo" (different length) -> length check rejects!
		ifTok.setStartIndex(6);
		ifTok.setStopIndex(8);
		assertEquals("foo", ifTok.getText());
		// Mutate ifTok's indices to point to "xy" (same length, different chars) -> matchesExact rejects!
		ifTok.setStartIndex(17);
		ifTok.setStopIndex(18);
		assertEquals("xy", ifTok.getText());
		// Mutate back to "if" -> matchesExact accepts canonical literal again
		ifTok.setStartIndex(3);
		ifTok.setStopIndex(4);
		assertSame(canonicalIf, ifTok.getText());

		// Trap 5: escaped literal '\r\n'
		CommonToken crlfTok = new CommonToken(Tuple.create(lex, cs), 5, 0, 14, 15);
		assertEquals("\r\n", crlfTok.getText());
		assertSame(crlfTok.getText(), new CommonToken(Tuple.create(lex, cs), 5, 0, 14, 15).getText());

		// SMP emoji token (2 code points, 4 UTF-16 chars)
		CodePointCharStream emojiCs = intStream(0x1F600, 0x1F601);
		CommonToken emojiTok = new CommonToken(Tuple.create(lex, emojiCs), 8, 0, 0, 1);
		assertEquals(new String(new int[] { 0x1F600, 0x1F601 }, 0, 2), emojiTok.getText());

		// Bounds & guard branches in fixedLiteral / getText
		assertNull(CommonToken.fixedLiteral(lex, 1, cs, 4, 3)); // stop < start
		assertNull(CommonToken.fixedLiteral(lex, 1, cs, 3, 3)); // stop == start
		assertNull(CommonToken.fixedLiteral(lex, 1, cs, -1, 1)); // start < 0
		assertNull(CommonToken.fixedLiteral(lex, 0, cs, 3, 4)); // type <= 0
		assertNull(CommonToken.fixedLiteral(lex, 1, cs, 3, cs.size())); // stop >= size
		assertNull(CommonToken.fixedLiteral(null, 1, cs, 3, 4)); // null source
		assertNull(CommonToken.fixedLiteral(new ListTokenSource(Collections.<Token>emptyList()), 1, cs, 3, 4)); // non-Lexer source

		// Lexer with null _interp and Lexer with null atn inside _interp
		Lexer nullInterpLexer = new Lexer(cs) {
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "NullInterp.g4"; }
			@Override public ATN getATN() { return null; }
		};
		assertNull(CommonToken.fixedLiteral(nullInterpLexer, 1, cs, 3, 4));
		nullInterpLexer.setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(nullInterpLexer, null));
		assertNull(CommonToken.fixedLiteral(nullInterpLexer, 1, cs, 3, 4));

		// Non-CodePointCharStream fallback
		ANTLRInputStream legacy = new ANTLRInputStream("if");
		CommonToken legacyTok = new CommonToken(Tuple.create(lex, legacy), 1, 0, 0, 1);
		assertEquals("if", legacyTok.getText());

		// Out-of-bounds stop returns "<EOF>"
		CommonToken oob = new CommonToken(Tuple.create(lex, cs), 1, 0, 0, cs.size());
		assertEquals("<EOF>", oob.getText());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void commonTokenFactoryCopyTextUsesFixedLiteralsAndPreservesSemantics() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "while");
		b.literal(2, " ");
		ATN atn = b.build();

		CodePointCharStream cs = byteStream("while while other");
		LexerInterpreter lex = LexerAtnTestBuilder.lexer(atn, cs);
		CommonTokenFactory copyFactory = new CommonTokenFactory(true);

		CommonToken t1 = copyFactory.create(Tuple.create(lex, cs), 1, null, 0, 0, 4, 1, 0);
		CommonToken t2 = copyFactory.create(Tuple.create(lex, cs), 1, null, 0, 6, 10, 1, 6);
		assertNotNull("copyText=true must populate CommonToken.text", t1.text);
		assertSame("copyText=true must share canonical fixed literal", t1.text, t2.text);
		assertEquals("while", t1.getText());

		// Non-literal or mismatched slice with copyText=true falls back to cs.getText(start, stop)
		CommonToken other = copyFactory.create(Tuple.create(lex, cs), 1, null, 0, 12, 16, 1, 12);
		assertEquals("other", other.text);
		assertEquals("other", other.getText());

		// Explicit text overrides copyText
		CommonToken explicit = copyFactory.create(Tuple.create(lex, cs), 1, "manual", 0, 0, 4, 1, 0);
		assertEquals("manual", explicit.text);

		// Non-CodePointCharStream with copyText=true
		ANTLRInputStream legacy = new ANTLRInputStream("while");
		CommonToken legacyCopied = copyFactory.create(Tuple.create(lex, legacy), 1, null, 0, 0, 4, 1, 0);
		assertEquals("while", legacyCopied.text);

		// Null input stream with copyText=true
		CommonToken nullInput = copyFactory.create(Tuple.create(lex, (CharStream) null), 1, null, 0, 0, 4, 1, 0);
		assertNull(nullInput.text);
	}

	@Test
	public void tokenTextCacheConstructorsAndValidation() {
		TokenTextCache def = new TokenTextCache();
		assertEquals(TokenTextCache.DEFAULT_CAPACITY, def.getCapacity());
		assertEquals(TokenTextCache.MAX_LENGTH, def.getMaxLength());

		assertEquals(512, new TokenTextCache(1, 10).getCapacity());
		assertEquals(512, new TokenTextCache(512, 10).getCapacity());
		assertEquals(1024, new TokenTextCache(513, 10).getCapacity());
		assertEquals(1024, new TokenTextCache(1024, 10).getCapacity());
		assertEquals(2048, new TokenTextCache(1025, 10).getCapacity());
		assertEquals(2048, new TokenTextCache(100000, 100).getCapacity());
		assertEquals(TokenTextCache.MAX_LENGTH, new TokenTextCache(100000, 100).getMaxLength());
		assertEquals(8, new TokenTextCache(512, 8).getMaxLength());

		int[][] badArgs = { { 0, 10 }, { -5, 10 }, { 512, 0 }, { 512, -1 } };
		for (int[] bad : badArgs) {
			try {
				new TokenTextCache(bad[0], bad[1]);
				fail("expected IllegalArgumentException for (" + bad[0] + ", " + bad[1] + ")");
			}
			catch (IllegalArgumentException expected) {
				assertNotNull(expected.getMessage());
			}
		}
	}

	@Test
	public void tokenTextCacheHitsEvictionClearAndBoundaries() {
		TokenTextCache cache = new TokenTextCache(512, 8);

		// All 4 stream subclasses: repeated slices share exact String instance
		CodePointCharStream[] streams = new CodePointCharStream[] {
			stringStream("alpha beta alpha"),
			byteStream("alpha beta alpha"),
			charStream("alpha beta alpha"),
			intStream('a', 'l', 'p', 'h', 'a', ' ', 'b', 'e', 't', 'a', ' ', 'a', 'l', 'p', 'h', 'a')
		};
		for (CodePointCharStream cs : streams) {
			cache.clear();
			String first = cache.getText(cs, 0, 4);
			String second = cache.getText(cs, 11, 15);
			assertEquals("alpha", first);
			assertSame(cs.getClass().getSimpleName(), first, second);
		}

		// clear() evicts cached strings (verified on byteStream which allocates per miss)
		CodePointCharStream bytes = byteStream("ident ident");
		cache.clear();
		String beforeClear = cache.getText(bytes, 0, 4);
		assertSame(beforeClear, cache.getText(bytes, 6, 10));
		cache.clear();
		String afterClear = cache.getText(bytes, 0, 4);
		assertEquals("ident", afterClear);
		assertNotSame(beforeClear, afterClear);

		// 1-char ASCII uses CodePointCharStream.ASCII_STRINGS without polluting 2-way slots;
		// 1-char non-ASCII BMP IS cached in the 2-way table
		CodePointCharStream bmp = charStream("a\u4E2Da\u4E2D");
		assertSame(cache.getText(bmp, 0, 0), cache.getText(bmp, 2, 2));
		String cjk1 = cache.getText(bmp, 1, 1);
		String cjk2 = cache.getText(bmp, 3, 3);
		assertEquals("\u4E2D", cjk1);
		assertSame(cjk1, cjk2);

		// Supplementary code points (1-char and multi-char) & negative code points bypass cache
		CodePointCharStream smp = intStream(0x1F600, 'x', 0x1F600, 'y', -1);
		assertEquals(new String(new int[] { 0x1F600 }, 0, 1), cache.getText(smp, 0, 0));
		assertEquals("x" + new String(new int[] { 0x1F600 }, 0, 1) + "y", cache.getText(smp, 1, 3));
		try {
			cache.getText(smp, 4, 4);
			fail("negative code point must delegate to input.getText");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}

		// maxLength exact (8) cached vs over maxLength (9) bypassed
		CodePointCharStream lenCs = byteStream("12345678 12345678 123456789 123456789");
		cache.clear();
		assertSame(cache.getText(lenCs, 0, 7), cache.getText(lenCs, 9, 16));
		String long1 = cache.getText(lenCs, 18, 26);
		String long2 = cache.getText(lenCs, 28, 36);
		assertEquals("123456789", long1);
		assertNotSame(long1, long2);

		// Empty (stop < start), negative start, and stop >= size delegate cleanly
		assertEquals("", cache.getText(lenCs, 2, 1));
		assertEquals("123456789", cache.getText(lenCs, 28, 100));
		try {
			cache.getText(lenCs, -1, 2);
			fail("negative start must delegate to input.getText");
		}
		catch (StringIndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void tokenTextCacheTwoWayBucketCollisionsPromotionAndEviction() {
		TokenTextCache cache = new TokenTextCache(512, 32);
		// Bucket count = 256, bucketShift = 24, multiplier = 0x9E3779B9
		int targetBucket = 7;
		List<String> sameBucketSameLen = new ArrayList<>();
		String sameBucketDiffLen = null;
		for (int i = 0; i < 100000 && (sameBucketSameLen.size() < 3 || sameBucketDiffLen == null); i++) {
			String s3 = String.format("k%02d", i % 100) + (char) ('a' + (i / 100) % 26);
			int b3 = (s3.hashCode() * 0x9E3779B9) >>> 24;
			if (b3 == targetBucket && !sameBucketSameLen.contains(s3) && sameBucketSameLen.size() < 3) {
				sameBucketSameLen.add(s3);
			}
			if (sameBucketDiffLen == null) {
				String s5 = "p" + s3;
				if (((s5.hashCode() * 0x9E3779B9) >>> 24) == targetBucket) {
					sameBucketDiffLen = s5;
				}
			}
		}
		assertEquals(3, sameBucketSameLen.size());
		assertNotNull(sameBucketDiffLen);

		String a = sameBucketSameLen.get(0);
		String b = sameBucketSameLen.get(1);
		String c = sameBucketSameLen.get(2);
		String d = sameBucketDiffLen;
		String joined = a + " " + b + " " + c + " " + d + " " + a + " " + b;
		CodePointCharStream cs = byteStream(joined);
		int offA1 = 0;
		int offB1 = a.length() + 1;
		int offC = offB1 + b.length() + 1;
		int offD = offC + c.length() + 1;
		int offA2 = offD + d.length() + 1;
		int offB2 = offA2 + a.length() + 1;

		String refA = cache.getText(cs, offA1, offA1 + a.length() - 1);
		String refB = cache.getText(cs, offB1, offB1 + b.length() - 1);
		// Now bucket has [slot0=b, slot1=a]. Hit 'a' in slot1 -> promotes 'a' to slot0, moves 'b' to slot1!
		assertSame(refA, cache.getText(cs, offA2, offA2 + a.length() - 1));
		// Hit 'b' in slot1 -> promotes 'b' to slot0, moves 'a' to slot1
		assertSame(refB, cache.getText(cs, offB2, offB2 + b.length() - 1));
		// Insert 'c' -> bucket becomes [slot0=c, slot1=b], evicting 'a'!
		String refC = cache.getText(cs, offC, offC + c.length() - 1);
		assertEquals(c, refC);
		// 'b' is still in slot1 -> hit!
		assertSame(refB, cache.getText(cs, offB1, offB1 + b.length() - 1));
		// 'a' was evicted -> miss allocates new String
		String refA2 = cache.getText(cs, offA1, offA1 + a.length() - 1);
		assertEquals(a, refA2);
		assertNotSame(refA, refA2);
		// Different-length collision in same bucket ('d') hits length-mismatch check cleanly
		String refD = cache.getText(cs, offD, offD + d.length() - 1);
		assertEquals(d, refD);
		assertSame(refD, cache.getText(cs, offD, offD + d.length() - 1));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void tokenTextCacheGetTextTokenBranches() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "return");
		b.literal(2, " ");
		ATN atn = b.build();

		TokenTextCache cache = new TokenTextCache();
		assertNull(cache.getText((Token) null));

		// Explicit CommonToken.text returned directly
		String explicit = new String("explicit");
		CommonToken explicitTok = new CommonToken(9, explicit);
		assertSame(explicit, cache.getText(explicitTok));

		// Fixed literal CommonToken returns canonical fixed literal
		CodePointCharStream cs = byteStream("return ident ident");
		LexerInterpreter lex = LexerAtnTestBuilder.lexer(atn, cs);
		CommonToken kw1 = new CommonToken(Tuple.create(lex, cs), 1, 0, 0, 5);
		assertSame(kw1.getText(), cache.getText(kw1));

		// Identifier CommonTokens share cached String via TokenTextCache
		CommonToken id1 = new CommonToken(Tuple.create(lex, cs), 99, 0, 7, 11);
		CommonToken id2 = new CommonToken(Tuple.create(lex, cs), 99, 0, 13, 17);
		assertSame(cache.getText(id1), cache.getText(id2));
		assertEquals("ident", cache.getText(id1));

		// EOF / out-of-bounds / negative / empty CommonTokens delegate to token.getText()
		CommonToken eof = new CommonToken(Tuple.create(lex, cs), Token.EOF, 0, cs.size(), cs.size() - 1);
		assertEquals("<EOF>", cache.getText(eof));
		CommonToken emptyInBounds = new CommonToken(Tuple.create(lex, cs), 99, 0, 2, 1);
		assertEquals("", cache.getText(emptyInBounds));
		CommonToken negStart = new CommonToken(Tuple.create(lex, cs), 99, 0, -1, 1);
		try {
			cache.getText(negStart);
			fail("negative start must delegate to CommonToken.getText()");
		}
		catch (StringIndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		CommonToken stopPastSize = new CommonToken(Tuple.create(lex, cs), 99, 0, 0, cs.size());
		assertEquals("<EOF>", cache.getText(stopPastSize));

		// CommonToken with null input or non-CodePointCharStream
		CommonToken noInput = new CommonToken(99);
		assertNull(cache.getText(noInput));
		CommonToken legacyInput = new CommonToken(Tuple.create(lex, new ANTLRInputStream("abc")), 99, 0, 0, 2);
		assertEquals("abc", cache.getText(legacyInput));

		// CommonToken subclass with overridden getText()
		CommonToken sub = new CommonToken(Tuple.create(lex, cs), 99, 0, 7, 11) {
			@Override
			public String getText() {
				return "sub-override";
			}
		};
		assertEquals("sub-override", cache.getText(sub));

		// Non-CommonToken Token implementation
		Token custom = new Token() {
			@Override public String getText() { return "custom"; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 5; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		assertEquals("custom", cache.getText(custom));
		assertEquals(Collections.singletonList("custom").get(0), cache.getText(custom));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void commonTokenGetTextFastPathsAndConcreteStreamBranches() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "public");
		b.literal(2, "==");
		b.literal(3, " ");
		ATN atn = b.build();

		// All 4 concrete stream subclasses: 1-char ASCII (canonical ASCII_STRINGS),
		// 1-char non-ASCII, multi-char fixed-literal exact/first/last/inner/length mismatches,
		// CRLF vs \rX vs non-CRLF 2-char vs >=3-char slices, and EOF/negative/empty bounds.
		String sample = "a\u00E9public pubXic xublic publix == \r\n \rX xy";
		int iPub = sample.indexOf("public");
		int iInner = sample.indexOf("pubXic");
		int iFirst = sample.indexOf("xublic");
		int iLast = sample.indexOf("publix");
		int iEq = sample.indexOf("==");
		int iCrlf = sample.indexOf("\r\n");
		int iCrX = sample.indexOf("\rX");
		int iXy = sample.indexOf("xy");
		CodePointCharStream[] streams = new CodePointCharStream[] {
			stringStream(sample),
			byteStream(sample),
			charStream(sample),
			intStream(sample.codePoints().toArray())
		};
		for (CodePointCharStream cs : streams) {
			String name = cs.getClass().getSimpleName();
			LexerInterpreter lex = LexerAtnTestBuilder.lexer(atn, cs);

			// 1-char ASCII fast path returns shared ASCII_STRINGS entry without mutating text
			CommonToken ascii1 = new CommonToken(Tuple.create(lex, cs), 99, 0, 0, 0);
			assertSame(name, CodePointCharStream.ASCII_STRINGS['a'], ascii1.getText());
			assertNull(ascii1.text);

			// 1-char non-ASCII falls through cleanly
			CommonToken nonAscii1 = new CommonToken(Tuple.create(lex, cs), 99, 0, 1, 1);
			assertEquals(name, "\u00E9", nonAscii1.getText());

			// Fixed literal exact matches (len 6 and len 2)
			CommonToken pub = new CommonToken(Tuple.create(lex, cs), 1, 0, iPub, iPub + 5);
			String canonicalPub = pub.getText();
			assertEquals(name, "public", canonicalPub);
			assertSame(name, canonicalPub, new CommonToken(Tuple.create(lex, cs), 1, 0, iPub, iPub + 5).getText());
			CommonToken eq = new CommonToken(Tuple.create(lex, cs), 2, 0, iEq, iEq + 1);
			assertEquals(name, "==", eq.getText());

			// Fixed literal mismatches: inner char ("pubXic"), first char ("xublic"),
			// last char ("publix"), and wrong length ("xy")
			assertEquals(name, "pubXic", new CommonToken(Tuple.create(lex, cs), 1, 0, iInner, iInner + 5).getText());
			assertEquals(name, "xublic", new CommonToken(Tuple.create(lex, cs), 1, 0, iFirst, iFirst + 5).getText());
			assertEquals(name, "publix", new CommonToken(Tuple.create(lex, cs), 1, 0, iLast, iLast + 5).getText());
			assertEquals(name, "xy", new CommonToken(Tuple.create(lex, cs), 1, 0, iXy, iXy + 1).getText());

			// Non-fixed multi-char slices: CRLF, \rX, xy, and >=3-char
			CommonToken crlf = new CommonToken(Tuple.create(lex, cs), 99, 0, iCrlf, iCrlf + 1);
			assertEquals(name, "\r\n", crlf.getText());
			if (!(cs instanceof CodePointCharStream.CodePoint32BitCharStream)) {
				assertSame(name, "\r\n", crlf.getText());
			}
			assertEquals(name, "\rX", new CommonToken(Tuple.create(lex, cs), 99, 0, iCrX, iCrX + 1).getText());
			assertEquals(name, "xy", new CommonToken(Tuple.create(lex, cs), 99, 0, iXy, iXy + 1).getText());
			assertEquals(name, "pubXic", new CommonToken(Tuple.create(lex, cs), 99, 0, iInner, iInner + 5).getText());

			// Bounds: s == e == size ("<EOF>"), s >= size with s != e ("<EOF>"),
			// s < size && e >= size ("<EOF>"), s == e == -1 (SIOOBE), empty slice (s > e)
			assertEquals(name, "<EOF>", new CommonToken(Tuple.create(lex, cs), 99, 0, cs.size(), cs.size()).getText());
			assertEquals(name, "<EOF>", new CommonToken(Tuple.create(lex, cs), 99, 0, cs.size(), cs.size() - 1).getText());
			assertEquals(name, "<EOF>", new CommonToken(Tuple.create(lex, cs), 99, 0, 0, cs.size()).getText());
			assertEquals(name, "", new CommonToken(Tuple.create(lex, cs), 99, 0, 5, 4).getText());
			try {
				new CommonToken(Tuple.create(lex, cs), 99, 0, -1, -1).getText();
				fail(name + ": expected StringIndexOutOfBoundsException for (-1, -1)");
			}
			catch (StringIndexOutOfBoundsException expected) {
				assertNotNull(expected);
			}

			// Non-positive type, non-Lexer source, null _interp, null ATN inside resolveMultiOrNonAsciiText
			assertEquals(name, "public", new CommonToken(Tuple.create(lex, cs), 0, 0, iPub, iPub + 5).getText());
			assertEquals(name, "public", new CommonToken(Tuple.create(new ListTokenSource(Collections.<Token>emptyList()), cs), 1, 0, iPub, iPub + 5).getText());
			Lexer nullInterp = new Lexer(cs) {
				@Override public String[] getRuleNames() { return new String[0]; }
				@Override public String getGrammarFileName() { return "NullInterp2.g4"; }
				@Override public ATN getATN() { return null; }
			};
			assertEquals(name, "public", new CommonToken(Tuple.create(nullInterp, cs), 1, 0, iPub, iPub + 5, 1, 0).getText());
			nullInterp.setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(nullInterp, null));
			assertEquals(name, "public", new CommonToken(Tuple.create(nullInterp, cs), 1, 0, iPub, iPub + 5, 1, 0).getText());
		}

		// CommonTokenFactory(true) 1-char ASCII, 1-char non-ASCII, negative, and OOB EOF bounds
		CodePointCharStream cs = byteStream("a\u00E9public");
		LexerInterpreter lex = LexerAtnTestBuilder.lexer(atn, cs);
		CommonTokenFactory copyFactory = new CommonTokenFactory(true);
		CommonToken cAscii = copyFactory.create(Tuple.create(lex, cs), 99, null, 0, 0, 0, 1, 0);
		assertSame(CodePointCharStream.ASCII_STRINGS['a'], cAscii.text);
		CommonToken cNonAscii = copyFactory.create(Tuple.create(lex, cs), 99, null, 0, 1, 1, 1, 1);
		assertEquals("\u00E9", cNonAscii.text);
		CommonToken cOobSame = copyFactory.create(Tuple.create(lex, cs), 99, null, 0, cs.size(), cs.size(), 1, 0);
		assertEquals("", cOobSame.text);
		CommonToken cOobMulti = copyFactory.create(Tuple.create(lex, cs), 1, null, 0, 2, cs.size(), 1, 2);
		assertEquals("public", cOobMulti.text);
		try {
			copyFactory.create(Tuple.create(lex, cs), 99, null, 0, -1, -1, 1, 0);
			fail("expected SIOOBE for copyText (-1, -1)");
		}
		catch (StringIndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}

		// Non-CodePointCharStream generic fallback: in-bounds, start >= size, stop >= size,
		// and CommonToken subclass overriding getInputStream()
		ANTLRInputStream legacy = new ANTLRInputStream("ab");
		assertEquals("ab", new CommonToken(Tuple.create(lex, legacy), 1, 0, 0, 1).getText());
		assertEquals("<EOF>", new CommonToken(Tuple.create(lex, legacy), 1, 0, 2, 1).getText());
		assertEquals("<EOF>", new CommonToken(Tuple.create(lex, legacy), 1, 0, 0, 2).getText());
		CommonToken overridingInput = new CommonToken(Tuple.create(lex, (CharStream) null), 99, 0, 0, 0) {
			@Override
			public CharStream getInputStream() {
				return cs;
			}
		};
		assertSame(CodePointCharStream.ASCII_STRINGS['a'], overridingInput.getText());

		// Direct coverage of both compactStrings=false (JDK 8) and compactStrings=true (JDK 9+) helpers
		assertTrue(CommonToken.matchStringLiteral("public", 0, 5, "public", 6, false));
		assertFalse(CommonToken.matchStringLiteral("pubXic", 0, 5, "public", 6, false));
		assertTrue(CommonToken.matchStringLiteral("public", 0, 5, "public", 6, true));
		assertTrue(CommonToken.matchStringLiteral("==", 0, 1, "==", 2, true));
		assertFalse(CommonToken.matchStringLiteral("xublic", 0, 5, "public", 6, true));
		assertFalse(CommonToken.matchStringLiteral("publix", 0, 5, "public", 6, true));
		assertFalse(CommonToken.matchStringLiteral("pubXic", 0, 5, "public", 6, true));

		byte[] latin1 = "caf\u00E9".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals("caf\u00E9", CommonToken.slice8Bit(latin1, 0, 4, true));
		assertEquals("caf\u00E9", CommonToken.slice8Bit(latin1, 0, 4, false));
	}
}
