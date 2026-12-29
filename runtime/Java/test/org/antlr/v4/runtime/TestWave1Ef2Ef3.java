/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive verification suite for Wave 1B ({@code EF3}: lazy {@link LineIndex}
 * and bit-63 line-free compact/wide {@link TokenList} packing) and Wave 1C
 * ({@code EF2}: 1–4-stop exclusion self-loop fast-scan, DFA-level BMP
 * {@code nonAsciiSelfLoops} proof, Hopcroft bit-28 partitioning, and
 * {@code NEEDS_META_BIT}).
 */
public class TestWave1Ef2Ef3 {

	@Test
	public void testLineIndexLfCrlfBareCrBytesAndRandomAccessParity() {
		String[] samples = {
			"",
			"single line without breaks",
			"a\nb\nc\n",
			"a\r\nb\r\nc\r\n",
			"a\rb\rc\r",
			"\n\r\n\r\n\r",
			"alpha\nbeta\r\ngamma\rdelta\r\n\r\nomega\r"
		};
		for (String s : samples) {
			LineIndex strIdx = LineIndex.build(CharStreams.fromString(s));
			byte[] raw = s.getBytes(StandardCharsets.ISO_8859_1);
			byte[] padded = new byte[raw.length + 16];
			System.arraycopy(raw, 0, padded, 0, raw.length);
			for (int i = raw.length; i < padded.length; i++) {
				padded[i] = '\n';
			}
			java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(padded, 0, raw.length);
			LineIndex byteIdx = LineIndex.build(CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(bb)));

			int[] expLine = new int[s.length() + 1];
			int[] expCol = new int[s.length() + 1];
			int line = 1;
			int col = 0;
			for (int i = 0; i <= s.length(); i++) {
				expLine[i] = line;
				expCol[i] = col;
				if (i < s.length()) {
					char c = s.charAt(i);
					if (c == '\n') {
						line++;
						col = 0;
					}
					else if (c == '\r') {
						if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
							col++;
						}
						else {
							line++;
							col = 0;
						}
					}
					else {
						col++;
					}
				}
			}

			// Forward sequential pass (exercises monotonic cursor)
			for (int i = 0; i <= s.length(); i++) {
				long sp = strIdx.lineAndCharPos(i);
				long bp = byteIdx.lineAndCharPos(i);
				assertEquals("str line @" + i + " in " + escape(s), expLine[i], (int) (sp >>> 32));
				assertEquals("str col @" + i + " in " + escape(s), expCol[i], (int) sp);
				assertEquals("byte line @" + i + " in " + escape(s), expLine[i], (int) (bp >>> 32));
				assertEquals("byte col @" + i + " in " + escape(s), expCol[i], (int) bp);
			}
			// Reverse + alternating random access pass (exercises binary search)
			for (int i = s.length(); i >= 0; i--) {
				long sp = strIdx.lineAndCharPos(i);
				assertEquals(expLine[i], (int) (sp >>> 32));
				assertEquals(expCol[i], (int) sp);
			}
			for (int i = 0; i <= s.length(); i += 3) {
				int rev = s.length() - i;
				long p1 = byteIdx.lineAndCharPos(rev);
				long p2 = byteIdx.lineAndCharPos(i);
				assertEquals(expLine[rev], (int) (p1 >>> 32));
				assertEquals(expCol[rev], (int) p1);
				assertEquals(expLine[i], (int) (p2 >>> 32));
				assertEquals(expCol[i], (int) p2);
			}
			// Defensive negative offset
			long neg = strIdx.lineAndCharPos(-5);
			assertEquals(1, (int) (neg >>> 32));
			assertEquals(0, (int) neg);
		}
	}

	@Test
	public void testTokenListLineFreeCompactAndWideNoTruncationBeyondLegacyCaps() {
		// Minified > 550 KiB single line with a 70 KiB token at the end (forces wide promotion, col > 4096, start > 512 KiB)
		StringBuilder sb = new StringBuilder(680_000);
		for (int i = 0; i < 60_000; i++) {
			sb.append("abcdefghi "); // 10 chars each -> 600,000 chars on line 1
		}
		int bigStart = sb.length();
		for (int i = 0; i < 70_000; i++) {
			sb.append('x');
		}
		int bigStop = sb.length() - 1;
		sb.append('\n');
		int postNlStart = sb.length();
		sb.append("tail");
		int postNlStop = sb.length() - 1;

		CodePointCharStream cs = CharStreams.fromString(sb.toString());
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> pair =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs);
		TokenList list = new TokenList();
		// Append line-free compact tokens beyond 512 KiB and col > 4096
		int off = 0;
		for (int i = 0; i < 60_000; i++) {
			list.appendPackedLineFree(pair, 1, Token.DEFAULT_CHANNEL, off, off + 8);
			off += 10;
		}
		// Now append a > 64 KiB token that spills to wide page (bit-63 wide)
		list.appendPackedLineFree(pair, 2, Token.DEFAULT_CHANNEL, bigStart, bigStop);
		// And a token on line 2
		list.appendPackedLineFree(pair, 3, Token.DEFAULT_CHANNEL, postNlStart, postNlStop);
		// EOF as line-free record (len == 0 -> stop == start - 1)
		list.appendPackedLineFree(pair, Token.EOF, Token.DEFAULT_CHANNEL, sb.length(), sb.length() - 1);

		// LineIndex must STILL be null before any token is materialized!
		assertNull("LineIndex must stay lazy until materialization", list.lineIndex);
		assertEquals(60_003, list.size());
		assertEquals(1, list.typeAtFast(59_999));
		assertEquals(2, list.typeAtFast(60_000));
		assertEquals(3, list.typeAtFast(60_001));
		assertEquals(Token.EOF, list.typeAtFast(60_002));
		assertNull("Type/channel lookahead must never build LineIndex", list.lineIndex);

		// Materializing tokens lazily builds LineIndex and preserves exact col > 599,990 without 10b/12b truncation!
		Token tLastCompact = list.get(59_999);
		assertNotNull(list.lineIndex);
		assertEquals(599_990, tLastCompact.getStartIndex());
		assertEquals(599_998, tLastCompact.getStopIndex());
		assertEquals(1, tLastCompact.getLine());
		assertEquals(599_990, tLastCompact.getCharPositionInLine());

		Token tBigWide = list.get(60_000);
		assertEquals(bigStart, tBigWide.getStartIndex());
		assertEquals(bigStop, tBigWide.getStopIndex());
		assertEquals(1, tBigWide.getLine());
		assertEquals(bigStart, tBigWide.getCharPositionInLine());
		assertEquals(2, tBigWide.getType());

		Token tLine2 = list.get(60_001);
		assertEquals(postNlStart, tLine2.getStartIndex());
		assertEquals(postNlStop, tLine2.getStopIndex());
		assertEquals(2, tLine2.getLine());
		assertEquals(0, tLine2.getCharPositionInLine());
		assertEquals("tail", tLine2.getText());

		Token tEof = list.get(60_002);
		assertEquals(Token.EOF, tEof.getType());
		assertEquals(sb.length(), tEof.getStartIndex());
		assertEquals(sb.length() - 1, tEof.getStopIndex());
		assertEquals(2, tEof.getLine());
		assertEquals(4, tEof.getCharPositionInLine());

		// Clearing TokenList releases LineIndex for GC
		list.clear();
		assertNull(list.lineIndex);
		assertEquals(0, list.lineFreeState);
	}

	@Test
	public void testZeroBuildEofAndMidStreamSetLineAndSplitCrlfSync() {
		ATN atn = buildRichCommentStringLexerAtn(false);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 1200; i++) {
			sb.append("id").append(i)
				.append(" /* block comment ").append(i).append("\n line2 \r\n line3 */ ")
				.append("// single line ").append(i).append("\r\n")
				.append("\"str\\\"val").append(i).append("\" 'chr").append(i).append("' ");
		}
		// Trailing whitespace at EOF (exercises FLAG_EOF_ERROR trailing skip in line-free mode)
		sb.append("   \n\t  ");
		String corpus = sb.toString();

		// 1. Warm up flat lexer table on eligible lexer via public warmup loop
		CommonTokenStream warmCts = new CommonTokenStream(newDirectLexer(atn, corpus));
		warmCts.fill();
		DFA dfa0 = atn.modeToDFA[0];
		for (int i = 0; i < 200 && !dfa0.ensureFlatLexerReady(256); i++) {
			// advance quiescence
		}
		assertTrue("Expected flat lexer table to become ready after warmup", dfa0.ensureFlatLexerReady(256));

		// 2. Fresh fill() on String and byte[] streams: LineIndex stays null on zero-build EOF!
		for (boolean useBytes : new boolean[] { false, true }) {
			CharStream cs = useBytes
				? CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(
					java.nio.ByteBuffer.wrap(corpus.getBytes(StandardCharsets.ISO_8859_1))))
				: CharStreams.fromString(corpus);
			Lexer lex = newDirectLexer(atn, cs);
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.fill();
			assertTrue(cts.tokens instanceof TokenList);
			TokenList tl = (TokenList) cts.tokens;
			assertEquals("Expected line-free mode active", (byte) 1, tl.lineFreeState);
			assertNull("Zero-build EOF must not allocate LineIndex (useBytes=" + useBytes + ")", tl.lineIndex);

			// Now verify 100% token-by-token parity against non-line-free reference lexer (custom factory disables line-free)
			Lexer refLex = newDirectLexer(atn, CharStreams.fromString(corpus));
			refLex.setTokenFactory(new CommonTokenFactory(true));
			List<Token> expected = new ArrayList<Token>();
			for (Token t = refLex.nextToken(); ; t = refLex.nextToken()) {
				expected.add(t);
				if (t.getType() == Token.EOF) {
					break;
				}
			}
			assertEquals(expected.size(), tl.size());
			for (int i = 0; i < expected.size(); i++) {
				Token e = expected.get(i);
				Token a = tl.get(i);
				assertEquals("type@" + i, e.getType(), a.getType());
				assertEquals("start@" + i, e.getStartIndex(), a.getStartIndex());
				assertEquals("stop@" + i, e.getStopIndex(), a.getStopIndex());
				assertEquals("line@" + i, e.getLine(), a.getLine());
				assertEquals("col@" + i, e.getCharPositionInLine(), a.getCharPositionInLine());
				assertEquals("ch@" + i, e.getChannel(), a.getChannel());
			}
			// Check Lexer.getLine()/getCharPositionInLine() at EOF matches refLex
			assertEquals(refLex.getLine(), lex.getLine());
			assertEquals(refLex.getCharPositionInLine(), lex.getCharPositionInLine());
		}

		// 3. Split-\r\n lazy sync parity + mid-stream setLine/setCharPositionInLine
		Lexer splitLex = newDirectLexer(atn, CharStreams.fromString("ab\r\ncd"));
		LexerATNSimulator sim = splitLex.getInterpreter();
		// Position cursor right after '\r' before '\n' (index 3) and mark dirty
		splitLex.getInputStream().seek(3);
		sim.markLazyLineDirty(3, 1);
		assertEquals("Split CRLF before \\n must remain on line 1", 1, sim.getLine());
		assertEquals("Split CRLF col after \\r must be 3", 3, sim.getCharPositionInLine());
		// Now setLine(42) mid-stream preserves charPositionInLine=3 and marks lineManuallyMutated
		sim.markLazyLineDirty(3, 1);
		sim.setLine(42);
		assertTrue(sim.isLineManuallyMutated());
		assertEquals(42, sim.getLine());
		assertEquals(3, sim.getCharPositionInLine());
		assertFalse(sim.isLineFreeStartEligible());
		// Reset clears manual mutation flag
		sim.reset();
		assertFalse(sim.isLineManuallyMutated());
		assertTrue(sim.isLineFreeStartEligible());
	}

	@Test
	public void testCustomActionAndExplicitEofRuleSafety() {
		// 1. Custom lexer action disables line-free eligibility across all modes
		ATN customAtn = buildRichCommentStringLexerAtn(true);
		Lexer customLex = newDirectLexer(customAtn, "abc def");
		CommonTokenStream customCts = new CommonTokenStream(customLex);
		customCts.fill();
		assertEquals(4, customCts.size()); // abc, ' ', def, EOF (custom action does not skip)
		assertEquals("Custom action ATN must disable line-free mode",
			(byte) -1, ((TokenList) customCts.tokens).lineFreeState);

		// 2. Explicit DONE : EOF; rule clears FLAG_EOF_ERROR -> trailing whitespace must NOT skip EOF rule!
		ATN eofRuleAtn = buildTrailingWsWithExplicitEofRuleAtn();
		String text = "ab   ";
		Lexer ref = newDirectLexer(eofRuleAtn, CharStreams.fromString(text));
		ref.setTokenFactory(new CommonTokenFactory(true));
		List<Token> expected = collectAll(ref);
		// Warm & publish flat lexer via public warmup
		Lexer warm = newDirectLexer(eofRuleAtn, CharStreams.fromString("ab ab ab ab "));
		collectAll(warm);
		DFA dfa = eofRuleAtn.modeToDFA[0];
		for (int i = 0; i < 200 && !dfa.ensureFlatLexerReady(256); i++) {
			// advance quiescence
		}
		assertTrue(dfa.ensureFlatLexerReady(256));

		CommonTokenStream cts = new CommonTokenStream(newDirectLexer(eofRuleAtn, CharStreams.fromString(text)));
		cts.fill();
		assertTokensEqual(expected, cts.getTokens());
	}

	private static ATN buildRichCommentStringLexerAtn(boolean includeCustomAction) {
		AtnBuilder b = AtnBuilder.lexer(6);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		b.lexerActions(includeCustomAction ? new LexerCustomAction(5, 0) : LexerSkipAction.INSTANCE);

		// Rule 0: '/*' (~'*')* '*/'
		RuleStartState r0 = b.lexerRule(0, 1);
		eps(ts, r0);
		BasicState r0a = b.basic(0), r0b = b.basic(0), r0c = b.basic(0);
		atom(r0, r0a, '/');
		atom(r0a, r0b, '*');
		org.antlr.v4.runtime.atn.StarLoopEntryState r0star = b.starLoop(0);
		StarBlockStartState r0blk = (StarBlockStartState) r0star.transition(0).target;
		eps(r0b, r0star);
		notSet(r0blk, r0blk.endState, IntervalSet.of('*'));
		ATNState r0after = r0star.transition(1).target;
		atom(r0after, r0c, '*');
		atom(r0c, r0.stopState, '/');

		// Rule 1: '//' (~[\r\n])*
		RuleStartState r1 = b.lexerRule(1, 2);
		eps(ts, r1);
		BasicState r1a = b.basic(1), r1b = b.basic(1);
		atom(r1, r1a, '/');
		atom(r1a, r1b, '/');
		org.antlr.v4.runtime.atn.StarLoopEntryState r1star = b.starLoop(1);
		StarBlockStartState r1blk = (StarBlockStartState) r1star.transition(0).target;
		eps(r1b, r1star);
		IntervalSet crlf = new IntervalSet();
		crlf.add('\r');
		crlf.add('\n');
		notSet(r1blk, r1blk.endState, crlf);
		eps(r1star.transition(1).target, r1.stopState);

		// Rule 2: '"' ('\\' ~[\r\n] | ~["\\\r\n])* '"'
		RuleStartState r2 = b.lexerRule(2, 3);
		eps(ts, r2);
		BasicState r2a = b.basic(2), r2esc = b.basic(2);
		atom(r2, r2a, '"');
		org.antlr.v4.runtime.atn.StarLoopEntryState r2star = b.starLoop(2);
		StarBlockStartState r2blk = (StarBlockStartState) r2star.transition(0).target;
		eps(r2a, r2star);
		IntervalSet dqStop = new IntervalSet();
		dqStop.add('"');
		dqStop.add('\\');
		dqStop.add('\r');
		dqStop.add('\n');
		BasicState r2alt1 = b.basic(2);
		eps(r2blk, r2alt1);
		notSet(r2alt1, r2blk.endState, dqStop);
		BasicState r2alt2 = b.basic(2);
		eps(r2blk, r2alt2);
		atom(r2alt2, r2esc, '\\');
		notSet(r2esc, r2blk.endState, crlf);
		atom(r2star.transition(1).target, r2.stopState, '"');

		// Rule 3: '\'' (~'\'')* '\''
		RuleStartState r3 = b.lexerRule(3, 4);
		eps(ts, r3);
		BasicState r3a = b.basic(3);
		atom(r3, r3a, '\'');
		org.antlr.v4.runtime.atn.StarLoopEntryState r3star = b.starLoop(3);
		StarBlockStartState r3blk = (StarBlockStartState) r3star.transition(0).target;
		eps(r3a, r3star);
		notSet(r3blk, r3blk.endState, IntervalSet.of('\''));
		atom(r3star.transition(1).target, r3.stopState, '\'');

		// Rule 4: ID : [a-zA-Z0-9]+
		RuleStartState r4 = b.lexerRule(4, 5);
		eps(ts, r4);
		PlusBlockStartState r4p = b.plusLoop(4);
		eps(r4, r4p);
		IntervalSet idSet = new IntervalSet();
		idSet.add('a', 'z');
		idSet.add('A', 'Z');
		idSet.add('0', '9');
		set(r4p, r4p.endState, idSet);
		eps(r4p.loopBackState.transition(1).target, r4.stopState);

		// Rule 5: WS : [ \t\r\n]+ -> skip (or custom)
		RuleStartState r5 = b.lexerRule(5, 6);
		eps(ts, r5);
		PlusBlockStartState r5p = b.plusLoop(5);
		eps(r5, r5p);
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		wsSet.add('\r');
		wsSet.add('\n');
		set(r5p, r5p.endState, wsSet);
		BasicState r5act = b.basic(5);
		eps(r5p.loopBackState.transition(1).target, r5act);
		action(r5act, r5.stopState, 5, 0, false);

		return b.build();
	}

	private static ATN buildTrailingWsWithExplicitEofRuleAtn() {
		// Rule 0 (type 1): [a-z]+
		// Rule 1 (type 2): ' '+ -> skip
		// Rule 2 (type 3): EOF
		AtnBuilder b = AtnBuilder.lexer(3);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		b.lexerActions(LexerSkipAction.INSTANCE);

		RuleStartState r0 = b.lexerRule(0, 1);
		eps(ts, r0);
		PlusBlockStartState r0p = b.plusLoop(0);
		eps(r0, r0p);
		range(r0p, r0p.endState, 'a', 'z');
		eps(r0p.loopBackState.transition(1).target, r0.stopState);

		RuleStartState r1 = b.lexerRule(1, 2);
		eps(ts, r1);
		PlusBlockStartState r1p = b.plusLoop(1);
		eps(r1, r1p);
		atom(r1p, r1p.endState, ' ');
		BasicState r1act = b.basic(1);
		eps(r1p.loopBackState.transition(1).target, r1act);
		action(r1act, r1.stopState, 1, 0, false);

		RuleStartState r2 = b.lexerRule(2, 3);
		eps(ts, r2);
		atom(r2, r2.stopState, Token.EOF);

		return b.build();
	}

	private static Lexer newDirectLexer(final ATN atn, String text) {
		return newDirectLexer(atn, CharStreams.fromString(text));
	}

	private static Lexer newDirectLexer(final ATN atn, CharStream cs) {
		return new Lexer(cs) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Ef2Ef3.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> collectAll(Lexer lex) {
		List<Token> out = new ArrayList<Token>();
		for (Token t = lex.nextToken(); ; t = lex.nextToken()) {
			out.add(t);
			if (t.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	private static void assertTokensEqual(List<Token> expected, List<Token> actual) {
		assertEquals("token count", expected.size(), actual.size());
		for (int i = 0; i < expected.size(); i++) {
			Token e = expected.get(i);
			Token a = actual.get(i);
			assertEquals("type@" + i, e.getType(), a.getType());
			assertEquals("start@" + i, e.getStartIndex(), a.getStartIndex());
			assertEquals("stop@" + i, e.getStopIndex(), a.getStopIndex());
			assertEquals("line@" + i, e.getLine(), a.getLine());
			assertEquals("col@" + i, e.getCharPositionInLine(), a.getCharPositionInLine());
		}
	}

	private static String escape(String s) {
		return s.replace("\r", "\\r").replace("\n", "\\n");
	}

	@Test
	public void testTokenListNegativeStartGuardStreamMismatchAndGenericNonBmpLineIndex() {
		// 1. TokenList.appendPacked with start == -1 must NOT collide with EF3 bit-63 wide tag
		CodePointCharStream cs1 = CharStreams.fromString("alpha\nbeta");
		CodePointCharStream cs2 = CharStreams.fromString("one\ntwo\nthree\nfour");
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> pair1 =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs1);
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> pair2 =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs2);
		TokenList list = new TokenList();
		list.appendPacked(pair1, 1, Token.DEFAULT_CHANNEL, -1, -1, 1, 0, null);
		list.appendPackedLineFree(pair1, 2, Token.DEFAULT_CHANNEL, 6, 9);
		// Materializing line-free record for pair1 caches LineIndex for cs1
		Token t1 = list.get(1);
		assertEquals(2, t1.getLine());
		assertEquals(0, t1.getCharPositionInLine());
		// Negative start token must retain exact start=-1, stop=-1, line=1, col=0 (not mis-decoded as EF3!)
		Token t0 = list.get(0);
		assertEquals(-1, t0.getStartIndex());
		assertEquals(-1, t0.getStopIndex());
		assertEquals(1, t0.getLine());
		assertEquals(0, t0.getCharPositionInLine());
		// Appending a line-free record for a DIFFERENT CharStream must resolve against cs2, not cached cs1!
		list.appendPackedLineFree(pair2, 3, Token.DEFAULT_CHANNEL, 14, 17);
		Token t2 = list.get(2);
		assertEquals(4, t2.getLine());
		assertEquals(0, t2.getCharPositionInLine());
		assertEquals("four", t2.getText());

		// 2. Generic (non-CodePointCharStream) CharStream with supplementary emoji U+1F600 before '\n':
		//    LineIndex must index by code-point offsets and preserve stream cursor!
		final int[] cps = new int[] { 'a', 0x1F600, '\n', 'b', 'c' };
		final int[] cursor = new int[] { 2 };
		CharStream generic = new CharStream() {
			@Override public String getText(org.antlr.v4.runtime.misc.Interval interval) { return ""; }
			@Override public void consume() {
				if (cursor[0] >= cps.length) {
					throw new IllegalStateException("EOF");
				}
				cursor[0]++;
			}
			@Override public int LA(int i) {
				int p = cursor[0] + i - 1;
				return (p >= 0 && p < cps.length) ? cps[p] : IntStream.EOF;
			}
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return cursor[0]; }
			@Override public void seek(int index) { cursor[0] = index; }
			@Override public int size() { return cps.length; }
			@Override public String getSourceName() { return UNKNOWN_SOURCE_NAME; }
		};
		LineIndex genIdx = LineIndex.build(generic);
		assertEquals("LineIndex.build must preserve caller cursor", 2, generic.index());
		assertEquals(1, (int) (genIdx.lineAndCharPos(0) >>> 32));
		assertEquals(1, (int) (genIdx.lineAndCharPos(1) >>> 32));
		assertEquals(1, (int) genIdx.lineAndCharPos(1));
		assertEquals(2, (int) (genIdx.lineAndCharPos(3) >>> 32));
		assertEquals(0, (int) genIdx.lineAndCharPos(3));
		assertEquals(2, (int) (genIdx.lineAndCharPos(4) >>> 32));
		assertEquals(1, (int) genIdx.lineAndCharPos(4));

		// 3. Line-free block comment starting immediately with '\n' exercises lineFree newline handoff in String & byte[]
		ATN atn = buildRichCommentStringLexerAtn(false);
		String nlCommentCorpus = "/*\n0123456789abcdef\r\nnext*/ id1 /*\r0123456789*/ id2 ";
		CommonTokenStream warm = new CommonTokenStream(newDirectLexer(atn, nlCommentCorpus));
		warm.fill();
		DFA dfa0 = atn.modeToDFA[0];
		for (int i = 0; i < 200 && !dfa0.ensureFlatLexerReady(256); i++) {
			// warm
		}
		List<Token> ref = collectAll(newDirectLexer(atn, CharStreams.fromString(nlCommentCorpus)));
		for (boolean useBytes : new boolean[] { false, true }) {
			CharStream cs = useBytes
				? CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(
					java.nio.ByteBuffer.wrap(nlCommentCorpus.getBytes(StandardCharsets.ISO_8859_1))))
				: CharStreams.fromString(nlCommentCorpus);
			CommonTokenStream cts = new CommonTokenStream(newDirectLexer(atn, cs));
			cts.fill();
			assertTokensEqual(ref, cts.getTokens());
		}
	}
}
