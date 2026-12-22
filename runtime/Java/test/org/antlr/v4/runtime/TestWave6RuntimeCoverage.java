/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests for Wave 6 runtime optimizations covering:
 * {@link CodePointCharStream#scanLeadingMask}, {@link CodePointCharStream#packLeadingMaskResult},
 * {@link CodePointCharStream#fromStringJdk8Scan}, {@link ParserDiagnostics#attachConsumedToken},
 * {@link SmallChildListOps}, {@link MurmurHash#update(int, int)},
 * {@link PredictionContextCache} stride-4 {@code JoinContextMap} and exact-array
 * interning, {@link PredictionContext#join} large-array insertion, and
 * {@link SemanticContext} Fibonacci operator hashing.
 */
public class TestWave6RuntimeCoverage {

	private static final class CustomToken implements Token {
		private final int type;
		private final int channel;
		private final String text;

		CustomToken(int type, int channel, String text) {
			this.type = type;
			this.channel = channel;
			this.text = text;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return 0; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	private static final class ParseTreeToken extends CommonToken implements ParseTree {
		ParseTreeToken(int type, String text) {
			super(type, text);
		}

		@Override public ParseTree getParent() { return null; }
		@Override public void setParent(RuleContext parent) { }
		@Override public Object getPayload() { return this; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return null; }
		@Override public String toStringTree(Parser parser) { return getText(); }
		@Override public String toStringTree() { return getText(); }
		@Override public org.antlr.v4.runtime.misc.Interval getSourceInterval() {
			return org.antlr.v4.runtime.misc.Interval.INVALID;
		}
	}

	private static final class StubParser extends Parser {
		StubParser(TokenStream input) {
			super(input);
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return null; }
	}

	@Test
	public void testPackLeadingMaskResultAndCrlfSoundnessAcrossCharStreamImplementations() {
		// Overflow checks in packLeadingMaskResult
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 1 << 28, 0, 0));
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 10, 1 << 14, 0));
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 20000, 1, 100));
		long ok = CodePointCharStream.packLeadingMaskResult('x', 12, 2, 9);
		assertTrue(ok >= 0L);
		assertEquals('x', (int) (ok >>> 56));
		assertEquals(3, (int) ((ok >>> 42) & 0x3FFFL));
		assertEquals(2, (int) ((ok >>> 28) & 0x3FFFL));
		assertEquals(12, (int) (ok & 0x0FFFFFFFL));

		long wsCrLf = (1L << ' ') | (1L << '\t') | (1L << '\r') | (1L << '\n');
		long wsCrOnly = (1L << ' ') | (1L << '\t') | (1L << '\r');
		String sample = " \r\n\t \nx";
		String crlfStop = "\r\nx";
		String crAlone = "\r x";

		CodePointCharStream sStr = CodePointCharStream.fromString(sample, "str");
		CodePointCharStream s8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(sample.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))), "b8");
		CodePointCharStream s16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap((sample + "\u0100").toCharArray())), "b16");

		// All three implementations agree identically on fused CRLF + LF runs
		long rStr = sStr.scanLeadingMask(0, wsCrLf, true);
		long r8 = s8.scanLeadingMask(0, wsCrLf, true);
		long r16 = s16.scanLeadingMask(0, wsCrLf, true);
		assertEquals(rStr, r8);
		assertEquals(rStr, r16);
		assertEquals('x', (int) (rStr >>> 56));
		assertEquals(6, (int) (rStr & 0x0FFFFFFFL));
		assertEquals(2, (int) ((rStr >>> 28) & 0x3FFFL));
		assertEquals(0, (int) ((rStr >>> 42) & 0x3FFFL));

		// When '\r' is in maskLo but '\n' is NOT, '\r' before '\n' stops at '\n' with lineDelta == 0
		CodePointCharStream cStr = CodePointCharStream.fromString(crlfStop, "cStr");
		CodePointCharStream c8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(crlfStop.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))), "c8");
		CodePointCharStream c16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap((crlfStop + "\u0100").toCharArray())), "c16");
		for (CodePointCharStream cs : new CodePointCharStream[] { cStr, c8, c16 }) {
			long r = cs.scanLeadingMask(0, wsCrOnly, true);
			assertEquals('\n', (int) (r >>> 56));
			assertEquals(1, (int) (r & 0x0FFFFFFFL));
			assertEquals(0, (int) ((r >>> 28) & 0x3FFFL));
		}

		// Standalone '\r' not followed by '\n' increments lineDelta even when '\n' is excluded
		CodePointCharStream aStr = CodePointCharStream.fromString(crAlone, "aStr");
		CodePointCharStream a8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(crAlone.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))), "a8");
		CodePointCharStream a16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap((crAlone + "\u0100").toCharArray())), "a16");
		for (CodePointCharStream cs : new CodePointCharStream[] { aStr, a8, a16 }) {
			long r = cs.scanLeadingMask(0, wsCrOnly, true);
			assertEquals('x', (int) (r >>> 56));
			assertEquals(2, (int) (r & 0x0FFFFFFFL));
			assertEquals(1, (int) ((r >>> 28) & 0x3FFFL));
			assertEquals(1, (int) ((r >>> 42) & 0x3FFFL));
		}

		// crFree == false rejecting terminating '\r' returns -1L
		long wsSpaceOnly = (1L << ' ');
		CodePointCharStream spCr = CodePointCharStream.fromString(" \r", "spCr");
		assertEquals(-1L, spCr.scanLeadingMask(0, wsSpaceOnly, false));
		assertTrue(spCr.scanLeadingMask(0, wsSpaceOnly, true) >= 0L);

		// Running to EOF returns -1L
		assertEquals(-1L, CodePointCharStream.fromString("   ", "eof").scanLeadingMask(0, wsSpaceOnly, true));
	}

	@Test
	public void testFromStringJdk8ReverseScanAllLengthRemaindersAndSurrogates() {
		int[] lengths = { 0, 1, 2, 7, 8, 9, 15, 16, 17, 63, 64, 65 };
		for (int len : lengths) {
			StringBuilder sb = new StringBuilder(len);
			for (int i = 0; i < len; i++) {
				sb.append((char) ('a' + (i % 26)));
			}
			String src = sb.toString();
			CodePointCharStream cs = CodePointCharStream.fromStringJdk8Scan(src, "len" + len);
			assertEquals(len, cs.size());
			assertEquals(src, cs.getText(0, len - 1));
		}

		// BMP non-ASCII (e.g., CJK U+4E2D, Latin-1 U+00E9) stays zero-copy CodePointStringCharStream
		String bmp = "abcdefgh" + "\u4E2D\u00E9" + "ijklmnop";
		CodePointCharStream bmpStream = CodePointCharStream.fromStringJdk8Scan(bmp, "bmp");
		assertEquals(bmp.length(), bmpStream.size());
		assertEquals(bmp, bmpStream.toString());

		// Supplementary code point triggers 32-bit storage
		String supp = "01234567\uD83D\uDE0089abcdef";
		CodePointCharStream suppStream = CodePointCharStream.fromStringJdk8Scan(supp, "supp");
		assertEquals(supp.codePointCount(0, supp.length()), suppStream.size());
		assertEquals(0x1F600, suppStream.codePointAt(8));
	}

	@Test
	public void testAttachConsumedTokenCustomAndParseTreeTokenVariants() {
		List<Token> seed = new ArrayList<Token>();
		for (int i = 0; i < 16; i++) {
			seed.add(new CommonToken(1, "s" + i));
		}
		ListTokenSource src = new ListTokenSource(seed);
		CommonTokenStream cts = new CommonTokenStream(src);
		StubParser parser = new StubParser(cts);
		parser.setBuildParseTree(true);

		// 1. Custom non-CommonToken into null children, SmallChildList (s=1,2,3+), and custom List<ParseTree>
		ParserRuleContext ctx1 = new ParserRuleContext();
		parser._ctx = ctx1;
		CustomToken ct1 = new CustomToken(1, Token.DEFAULT_CHANNEL, "c1");
		CustomToken ct2 = new CustomToken(2, Token.DEFAULT_CHANNEL, "c2");
		CustomToken ct3 = new CustomToken(3, Token.DEFAULT_CHANNEL, "c3");
		CustomToken ct4 = new CustomToken(4, Token.DEFAULT_CHANNEL, "c4");
		parser.consume(ct1);
		parser.consume(ct2);
		parser.consume(ct3);
		parser.consume(ct4);
		assertEquals(4, ctx1.getChildCount());
		assertEquals("c4", ctx1.getChild(3).getText());

		// 2. Non-SmallChildList backing list (ArrayList) for both CommonToken and CustomToken
		ParserRuleContext ctx2 = new ParserRuleContext();
		ctx2.children = new ArrayList<ParseTree>();
		parser._ctx = ctx2;
		parser.consume(new CommonToken(5, "std"));
		parser.consume(ct1);
		assertEquals(2, ctx2.getChildCount());
		assertEquals("std", ctx2.getChild(0).getText());
		assertEquals("c1", ctx2.getChild(1).getText());

		// 3. Token that also implements ParseTree must be wrapped in TerminalNodeImpl
		ParserRuleContext ctx3 = new ParserRuleContext();
		parser._ctx = ctx3;
		ParseTreeToken ptTok = new ParseTreeToken(6, "pt");
		parser.consume(ptTok);
		assertEquals(1, ctx3.getChildCount());
		assertTrue(ctx3.getChild(0) instanceof TerminalNodeImpl);
		assertSame(ptTok, ((TerminalNode) ctx3.getChild(0)).getSymbol());

		// 4. SmallChildList with null owner adopts ctx on consume
		ParserRuleContext ctx4 = new ParserRuleContext();
		SmallChildList unowned = new SmallChildList(null, new CommonToken(7, "t0"));
		ctx4.children = unowned;
		parser._ctx = ctx4;
		parser.consume(new CommonToken(8, "t1"));
		parser.consume(new CommonToken(9, "t2"));
		parser.consume(new CommonToken(10, "t3"));
		assertSame(ctx4, unowned.owner);
		assertEquals(4, ctx4.getChildCount());
	}

	@Test
	public void testMurmurHashUpdateBitIdentity() {
		int[] inputs = { 0, 1, -1, 42, 0x55AA55AA, Integer.MIN_VALUE, Integer.MAX_VALUE, 0xDEADBEEF };
		for (int h : inputs) {
			for (int v : inputs) {
				int k = v * 0xCC9E2D51;
				k = ((k << 15) | (k >>> 17)) * 0x1B873593;
				int expected = h ^ k;
				expected = ((expected << 13) | (expected >>> 19)) * 5 + 0xE6546B64;
				assertEquals(expected, MurmurHash.update(h, v));
			}
		}
	}

	@Test
	public void testPredictionContextJoinLargeArrayAndStride4JoinMap() {
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext root = PredictionContext.EMPTY_FULL.getChild(10);

		// Build a 6-element ArrayPredictionContext so joining a 7th singleton hits insertSingletonIntoArrayLarge (len > 4)
		PredictionContext arr = cache.join(root.getChild(100), root.getChild(200));
		arr = cache.join(arr, root.getChild(300));
		arr = cache.join(arr, root.getChild(400));
		arr = cache.join(arr, root.getChild(500));
		arr = cache.join(arr, root.getChild(600));
		assertEquals(6, arr.size());

		PredictionContext sMid = root.getChild(350);
		PredictionContext uncached7 = PredictionContextCache.UNCACHED.join(arr, sMid);
		assertEquals(7, uncached7.size());
		PredictionContext cached7 = cache.join(arr, sMid);
		assertEquals(uncached7, cached7);

		// Exact-order hit and commutative swapped-order hit on stride-4 JoinContextMap
		assertSame(cached7, cache.join(arr, sMid));
		assertSame(cached7, cache.join(sMid, arr));

		// Trigger rehash across > 64 entries and verify exact + swapped hits survive rehash
		List<PredictionContext> singles = new ArrayList<PredictionContext>();
		for (int i = 0; i < 40; i++) {
			singles.add(root.getChild(1000 + i));
		}
		for (int i = 0; i < 36; i++) {
			PredictionContext joined = cache.join(singles.get(i), singles.get(i + 1));
			assertNotNull(joined);
			assertSame(joined, cache.join(singles.get(i + 1), singles.get(i)));
		}
		assertSame(cached7, cache.join(arr, sMid));
		assertSame(cached7, cache.join(sMid, arr));
		try {
			java.lang.reflect.Method clearMethod = PredictionContextCache.class.getDeclaredMethod("clear");
			clearMethod.setAccessible(true);
			clearMethod.invoke(cache);
		}
		catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
		assertEquals(uncached7, cache.join(arr, sMid));
	}

	@Test
	public void testSemanticContextFibonacciOpHashConsistencyAndCanonicalOrder() {
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(2, 1, false);
		SemanticContext.Predicate p3 = new SemanticContext.Predicate(3, 2, true);
		SemanticContext.PrecedencePredicate pp1 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate pp2 = new SemanticContext.PrecedencePredicate(5);

		// Consistency between SemanticContext.and/or pair fast paths and public AND/OR constructors
		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext and21 = SemanticContext.and(p2, p1);
		SemanticContext.AND ctorAnd12 = new SemanticContext.AND(p1, p2);
		assertEquals(and12, and21);
		assertEquals(and12.hashCode(), and21.hashCode());
		assertEquals(and12, ctorAnd12);
		assertEquals(and12.hashCode(), ctorAnd12.hashCode());

		SemanticContext or12 = SemanticContext.or(p1, p2);
		SemanticContext or21 = SemanticContext.or(p2, p1);
		SemanticContext.OR ctorOr12 = new SemanticContext.OR(p1, p2);
		assertEquals(or12, or21);
		assertEquals(or12.hashCode(), or21.hashCode());
		assertEquals(or12, ctorOr12);
		assertEquals(or12.hashCode(), ctorOr12.hashCode());

		// 3-operand AND/OR hash consistency and commutativity
		SemanticContext and3a = SemanticContext.and(and12, p3);
		SemanticContext and3b = SemanticContext.and(p3, and21);
		assertEquals(and3a, and3b);
		assertEquals(and3a.hashCode(), and3b.hashCode());

		SemanticContext or3a = SemanticContext.or(or12, pp1);
		SemanticContext or3b = SemanticContext.or(pp1, or21);
		assertEquals(or3a, or3b);
		assertEquals(or3a.hashCode(), or3b.hashCode());

		// Equal-hash tie-breaking in andEqualHash / orEqualHash via PrecedencePredicate colliding with p1.hashCode()
		SemanticContext.PrecedencePredicate colliding = new SemanticContext.PrecedencePredicate(p1.hashCode() - 31);
		assertEquals(p1.hashCode(), colliding.hashCode());
		SemanticContext eqAndA = SemanticContext.and(p1, colliding);
		SemanticContext eqAndB = SemanticContext.and(colliding, p1);
		assertEquals(eqAndA, eqAndB);
		assertEquals(eqAndA.hashCode(), eqAndB.hashCode());

		SemanticContext eqOrA = SemanticContext.or(p1, colliding);
		SemanticContext eqOrB = SemanticContext.or(colliding, p1);
		assertEquals(eqOrA, eqOrB);
		assertEquals(eqOrA.hashCode(), eqOrB.hashCode());

		// PrecedencePredicate folding
		assertSame(pp1, SemanticContext.and(pp1, pp2));
		assertSame(pp2, SemanticContext.or(pp1, pp2));
	}
}
