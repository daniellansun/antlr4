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
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive chunk-boundary, overlong-token, CRLF-split, non-ASCII, line-free,
 * re-entrancy, and Project Loom virtual-thread isolation tests for
 * {@link FlatLexerCharChunkScanner}.
 */
public class TestFlatLexerCharChunkScanner {

	private static void addLiteralRule(ATNTestHelpers.AtnBuilder b, TokensStartState ts,
									   int ruleIdx, int tokenType, String lit)
	{
		RuleStartState r = b.lexerRule(ruleIdx, tokenType);
		eps(ts, r);
		ATNState cur = r;
		for (int i = 0; i < lit.length(); i++) {
			ATNState next = (i + 1 == lit.length()) ? r.stopState : b.basic(ruleIdx);
			atom(cur, next, lit.charAt(i));
			cur = next;
		}
	}

	private static void addDelimitedRule(ATNTestHelpers.AtnBuilder b, TokensStartState ts,
										 int ruleIdx, int tokenType, String open,
										 IntervalSet excluded, String close, int actionIdx)
	{
		RuleStartState r = b.lexerRule(ruleIdx, tokenType);
		eps(ts, r);
		ATNState cur = r;
		for (int i = 0; i < open.length(); i++) {
			BasicState next = b.basic(ruleIdx);
			atom(cur, next, open.charAt(i));
			cur = next;
		}
		StarLoopEntryState loop = b.starLoop(ruleIdx);
		eps(cur, loop);
		StarBlockStartState blkStart = (StarBlockStartState) loop.transition(0).target;
		notSet(blkStart, blkStart.endState, excluded);
		ATNState after = loop.transition(1).target;
		for (int i = 0; i < close.length(); i++) {
			BasicState next = b.basic(ruleIdx);
			atom(after, next, close.charAt(i));
			after = next;
		}
		if (actionIdx >= 0) {
			action(after, r.stopState, ruleIdx, actionIdx, false);
		}
		else {
			eps(after, r.stopState);
		}
	}

	/**
	 * Builds a lexer ATN large enough ({@code > 126} DFA states) to force the
	 * compressed {@code short[]} transition table ({@code directTrans == null})
	 * with extended whitespace skip, keywords, operators, comments, and identifiers.
	 */
	private static ATN buildCompressedLexerAtn() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(96)
			.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		TokensStartState ts = b.mode("DEFAULT_MODE");
		int rule = 0;
		int type = 1;
		// Distinct non-identifier multi-char symbol rules (> 150 DFA states) so FlatLexerTableBuilder selects compressed short[].
		for (int i = 0; i < 48; i++) {
			char c1 = (char) ('a' + (i % 26));
			char c2 = (char) ('0' + (i % 10));
			addLiteralRule(b, ts, rule++, type++, "@" + c1 + c2 + "!" + i);
		}
		addLiteralRule(b, ts, rule++, type++, "if");
		addLiteralRule(b, ts, rule++, type++, "else");
		addLiteralRule(b, ts, rule++, type++, "return");
		addLiteralRule(b, ts, rule++, type++, "==");
		addLiteralRule(b, ts, rule++, type++, "!=");
		addLiteralRule(b, ts, rule++, type++, ";");

		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('A', 'Z');
		idChars.add('0', '9');
		idChars.add('_');
		DfaTestHelpers.addPlusSetRule(b, ts, rule++, type++, idChars, -1);
		addDelimitedRule(b, ts, rule++, type++, "/*", IntervalSet.of('*'), "*/", 1);
		addDelimitedRule(b, ts, rule++, type++, "//", DfaTestHelpers.charsOf('\n', '\r'), "", 1);
		DfaTestHelpers.addPlusSetRule(b, ts, rule++, type++, DfaTestHelpers.charsOf(' ', '\t', '\r', '\n'), 0);

		ATN atn = b.build();
		DfaTestHelpers.freezeOptimized(atn);
		return atn;
	}

	private static Lexer newLexer(final ATN atn, CharStream cs) {
		return new Lexer(cs) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Compressed.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static FlatLexerTable buildCompressedTable(ATN atn, String warmInput) {
		StringBuilder all = new StringBuilder(warmInput);
		for (int i = 0; i < 48; i++) {
			char c1 = (char) ('a' + (i % 26));
			char c2 = (char) ('0' + (i % 10));
			all.append(" @").append(c1).append(c2).append('!').append(i);
		}
		CommonTokenStream cts = new CommonTokenStream(newLexer(atn, CharStreams.fromString(all.toString())));
		cts.fill();
		DFA dfa = atn.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull("Expected FlatLexerTable to build", tbl);
		assertNull("Expected compressed short[] table (directTrans == null)", tbl.directTrans);
		return tbl;
	}

	private static List<String> scanAllPages(FlatLexerTable tbl, String input, boolean useCharChunk, boolean lineFree) {
		List<String> out = new ArrayList<String>();
		LexerATNSimulator interp = new LexerATNSimulator(tbl.owner.atnStartState.atn);
		interp.syncFastLinePos(1, 0);
		long[] buf = new long[256];
		int pos = 0;
		int limit = input.length();
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int keepEnc = 1; // keepChannel == 0 (DEFAULT_CHANNEL)
		int fm = tbl.resolveFastModeByte(flags, keepEnc);
		int baseHeader = ((0 & 0xFF) << 23) | ((256 & 0x1FF) << 14) | (flags << 12) | keepEnc
			| (lineFree ? FlatLexerTable.CHUNK_LINE_FREE : 0)
			| ((fm & 0x7) << 8);

		while (pos < limit) {
			long res;
			if (useCharChunk) {
				res = lineFree
					? FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tbl, input, buf, pos, interp, baseHeader)
					: FlatLexerCharChunkScanner.scanPageCompressedExt(tbl, input, buf, pos, interp, baseHeader);
			}
			else {
				res = lineFree
					? FlatLexerLineFreeScanner.scanPageCompressedExtDirect(tbl, input, buf, pos, interp, baseHeader)
					: FlatLexerTableSupport.scanPageCompressedExt(tbl, input, buf, pos, interp, baseHeader);
			}
			int count = (int) (res & 0xFFFFL);
			int stop = (int) ((res >>> 16) & 0xFL);
			int nextPos = (int) (res >>> 32);
			for (int i = 0; i < count; i++) {
				long rec = buf[i];
				if (lineFree) {
					int start = (int) ((rec >>> 36) & 0x7FFFFFFL);
					int len = (int) (rec & 0xFFFFFFL);
					int typeCh = (int) ((rec >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL);
					out.add(typeCh + "@" + start + "+" + len);
				}
				else {
					int start = (int) ((rec >>> FlatLexerTable.COMPACT_START_SHIFT) & 0x7FFFFL);
					int len = (int) ((rec >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL);
					int typeCh = (int) ((rec >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL);
					int line = (int) ((rec >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL);
					int col = (int) (rec & 0x3FFL);
					out.add(typeCh + "@" + start + "+" + len + ":" + line + ":" + col);
				}
			}
			if (stop == FlatLexerTable.STOP_EOF) {
				pos = nextPos;
				break;
			}
			if (stop != FlatLexerTable.STOP_FULL) {
				out.add("STOP:" + stop + "@" + nextPos + ":" + interp.getLine() + ":" + interp.getCharPositionInLine());
				break;
			}
			pos = nextPos;
		}
		out.add("END@" + pos + ":" + interp.getLine() + ":" + interp.getCharPositionInLine());
		return out;
	}

	private static String repeatStr(String s, int n) {
		StringBuilder sb = new StringBuilder(s.length() * n);
		for (int i = 0; i < n; i++) {
			sb.append(s);
		}
		return sb.toString();
	}

	private static List<String> snapshotTokens(CommonTokenStream cts) {
		cts.fill();
		List<String> out = new ArrayList<String>(cts.size());
		for (int i = 0; i < cts.size(); i++) {
			Token t = cts.get(i);
			out.add(t.getType() + "/" + t.getChannel() + "@" + t.getStartIndex() + ".." + t.getStopIndex()
				+ ":" + t.getLine() + ":" + t.getCharPositionInLine() + "=" + t.getText());
		}
		return out;
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testChunkBoundaryExact2048CrlfSplitOverlongAndNonAsciiParity() {
		ATN atn = buildCompressedLexerAtn();
		String warm = "if else return == != ; foo /* c\nx */ // lc\n\r\n ";
		FlatLexerTable tbl = buildCompressedTable(atn, warm);

		String[] cases = {
			// 1. Identifier straddling 2047/2048 (must NOT prematurely accept at 2048!)
			DfaTestHelpers.repeatChar(' ', 2044) + "foobar; return;",
			// 2. Keyword prefix "ret" at 2045..2047 + "urn" at 2048..2050
			DfaTestHelpers.repeatChar(' ', 2045) + "return else;",
			// 3. Two-char operator "==" straddling 2047/2048
			DfaTestHelpers.repeatChar(' ', 2047) + "== foo;",
			// 4. Exact 2048-char input ending in identifier (isFinalChunk == true -> EOF accept!)
			DfaTestHelpers.repeatChar(' ', 2040) + "abcdefgh",
			// 5. CRLF split across 2047 ('\r') and 2048 ('\n')
			DfaTestHelpers.repeatChar(' ', 2047) + "\r\nfoo; bar;\r\n  return;",
			// 6. Leading whitespace run straddling 2047/2048 followed by token
			"if " + DfaTestHelpers.repeatChar(' ', 2050) + "else;",
			// 7. Overlong > 2048-char whitespace run starting at index 0
			DfaTestHelpers.repeatChar(' ', 2200) + "return;",
			// 8. Overlong > 2048-char multiline block comment starting at index 0 and mid-stream
			"/*" + DfaTestHelpers.repeatChar('x', 2200) + "\n*/ if; /*" + DfaTestHelpers.repeatChar('y', 2100) + "*/ else;",
			// 9. Overlong > 2048-char single-line comment straddling boundary
			"if //" + DfaTestHelpers.repeatChar('z', 2200) + "\nreturn;",
			// 10. Non-ASCII char after chunk boundary (must trigger exact same stop/fallback)
			DfaTestHelpers.repeatChar(' ', 2046) + "if \u00E9 else;",
			// 11. Exact 2048 chars ending in trailing whitespace at EOF
			"abcdefghij" + DfaTestHelpers.repeatChar(' ', 2038),
			// 12. Multi-page (> 600 tokens, > 4500 chars) dense mixed code with CRLF + comments
			repeatStr("if foo == bar; /* a\nb */\r\n  return else != baz; // hi\n", 95)
		};

		for (int i = 0; i < cases.length; i++) {
			String src = cases[i];
			assertEquals("Eager parity mismatch on case " + i,
				scanAllPages(tbl, src, false, false),
				scanAllPages(tbl, src, true, false));
			assertEquals("Line-free parity mismatch on case " + i,
				scanAllPages(tbl, src, false, true),
				scanAllPages(tbl, src, true, true));

			// End-to-end CommonTokenStream parity vs ANTLRInputStream
			CommonTokenStream ref = new CommonTokenStream(newLexer(atn, new org.antlr.v4.runtime.ANTLRInputStream(src)));
			CommonTokenStream actual = new CommonTokenStream(newLexer(atn, CharStreams.fromString(src)));
			assertEquals("End-to-end parity mismatch on case " + i,
				snapshotTokens(ref),
				snapshotTokens(actual));
		}
	}

	@Test(timeout = 15000)
	public void testReentrancyAndVirtualThreadPoolIsolation() throws Exception {
		ATN atn = buildCompressedLexerAtn();
		FlatLexerTable tbl = buildCompressedTable(atn, "if else return == != ; foo /* c\nx */ // lc\n ");
		final String sample = repeatStr("if foo == bar;\r\n  return else; ", 80);
		final List<String> expected = scanAllPages(tbl, sample, false, false);

		// Re-entrancy: borrow CHAR_CHUNK_POOL slot externally, run scan, verify no corruption & clean restore
		Field poolField = FlatLexerCharChunkScanner.class.getDeclaredField("CHAR_CHUNK_POOL");
		poolField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final ThreadLocal<Object[]> pool = (ThreadLocal<Object[]>) poolField.get(null);
		Object[] slot = pool.get();
		Object outerRef = slot[0];
		slot[0] = null;
		try {
			assertEquals(expected, scanAllPages(tbl, sample, true, false));
		}
		finally {
			slot[0] = outerRef;
		}

		// Project Loom JDK 21+: virtual thread must bypass CHAR_CHUNK_POOL and leave slot[0] null.
		Method startVirtual;
		try {
			startVirtual = Thread.class.getMethod("startVirtualThread", Runnable.class);
		}
		catch (NoSuchMethodException ignored) {
			return;
		}
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		Runnable task = new Runnable() {
			@Override
			public void run() {
				try {
					assertEquals(expected, scanAllPages(tbl, sample, true, false));
					assertEquals(scanAllPages(tbl, sample, false, true), scanAllPages(tbl, sample, true, true));
					assertNull("Virtual thread must not populate CHAR_CHUNK_POOL", pool.get()[0]);
				}
				catch (Throwable t) {
					err.set(t);
				}
			}
		};
		Thread vt = (Thread) startVirtual.invoke(null, task);
		vt.join(15_000L);
		assertFalse("Virtual thread timed out", vt.isAlive());
		if (err.get() != null) {
			throw new AssertionError("Virtual thread scan failed", err.get());
		}
	}

	@Test
	public void testJvmFeatureVersionGate() {
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion("1.8"));
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion("1.8.0_402"));
		assertEquals(11, FlatLexerCharChunkScanner.parseJvmFeatureVersion("11"));
		assertEquals(17, FlatLexerCharChunkScanner.parseJvmFeatureVersion("17"));
		assertEquals(20, FlatLexerCharChunkScanner.parseJvmFeatureVersion("20.0.1"));
		assertEquals(21, FlatLexerCharChunkScanner.parseJvmFeatureVersion("21"));
		assertEquals(25, FlatLexerCharChunkScanner.parseJvmFeatureVersion("25-ea"));
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion(null));
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion(""));
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion("invalid"));
		assertEquals(8, FlatLexerCharChunkScanner.parseJvmFeatureVersion("99999999"));

		assertFalse(FlatLexerCharChunkScanner.isCharChunkPreferred("1.8"));
		assertFalse(FlatLexerCharChunkScanner.isCharChunkPreferred("17"));
		assertFalse(FlatLexerCharChunkScanner.isCharChunkPreferred("20"));
		assertTrue(FlatLexerCharChunkScanner.isCharChunkPreferred("21"));
		assertTrue(FlatLexerCharChunkScanner.isCharChunkPreferred("25"));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testMultilineChunkWalkerBoundariesCrlfNonAsciiAndOverflow() {
		// Warm up both LF-only (crLoop=false on COMMENT) and CRLF (crLoop=true on COMMENT) tables.
		ATN atnLf = buildCompressedLexerAtn();
		FlatLexerTable tblLf = buildCompressedTable(atnLf, "if else return == != ; foo /* a\n b\n */ // lc\n ");
		ATN atnCrlf = buildCompressedLexerAtn();
		// Warm WS transitions on '\n', '\r', and trailing 'f' via standard ANTLRInputStream so DFA edges populate.
		Lexer wsWarm = newLexer(atnCrlf, new org.antlr.v4.runtime.ANTLRInputStream("\n\r\n \t foo"));
		while (wsWarm.nextToken().getType() != Token.EOF) {
			// drain
		}
		FlatLexerTable tblCrlf = buildCompressedTable(atnCrlf, "if else return == != ; foo /* a\r\n b\r\n */\r\n// lc\n ");

		// 1. Exact CRLF split across buf[2047] ('\r') and buf[0] ('\n') inside /* ... */
		String crlfSplitInComment = "/*" + DfaTestHelpers.repeatChar('a', 2045) + "\r\n tail\r\n */ if; else;";
		// 2. Exact CRLF split across buf[2047]/buf[0] inside multiline WS
		String crlfSplitInWs = "if " + DfaTestHelpers.repeatChar(' ', 2044) + "\r\n  return;";
		// 3. > 5,000-char block comment spanning 4 windows with LF, CRLF, bare CR, then tokens
		String over5kComment = "/*"
			+ repeatStr(" line of javadoc text\n", 120)
			+ repeatStr(" crlf line\r\n", 110)
			+ " bare\rcr " + DfaTestHelpers.repeatChar('b', 2100) + " end */ return == foo;";
		// 4. Non-ASCII (>= 128) inside block comment before and after 2048 boundary
		String nonAsciiComment = "/* \u00A9 \u2014 \u4E2D\u6587 " + DfaTestHelpers.repeatChar('x', 2050)
			+ " \u00E9 \u20AC\n next */ else;";
		// 5. Unterminated block comment at EOF (< 2048 and > 2048)
		String unterminatedShort = "if /* unterminated\n line";
		String unterminatedLong = "if /* " + DfaTestHelpers.repeatChar('z', 2500) + "\n eof";
		// 6. Multiline block comment with > 16384 newlines (coordinate overflow -> WALK_SLOW fallback)
		String manyLinesComment = "/*" + DfaTestHelpers.repeatChar('\n', 16400) + "*/ return;";

		String[] cases = {
			crlfSplitInComment,
			crlfSplitInWs,
			over5kComment,
			nonAsciiComment,
			unterminatedShort,
			unterminatedLong,
			manyLinesComment
		};

		for (int i = 0; i < cases.length; i++) {
			String src = cases[i];
			assertEquals("LF-table chunk multiline mismatch on case " + i,
				scanAllPages(tblLf, src, false, false),
				scanAllPages(tblLf, src, true, false));
			assertEquals("CRLF-table chunk multiline mismatch on case " + i,
				scanAllPages(tblCrlf, src, false, false),
				scanAllPages(tblCrlf, src, true, false));

			CommonTokenStream ref = new CommonTokenStream(newLexer(atnCrlf, new org.antlr.v4.runtime.ANTLRInputStream(src)));
			CommonTokenStream actual = new CommonTokenStream(newLexer(atnCrlf, CharStreams.fromString(src)));
			assertEquals("End-to-end multiline parity mismatch on case " + i,
				snapshotTokens(ref),
				snapshotTokens(actual));
		}

		// Direct walkWithLineBreaksChars parity vs FlatLexerLineBreakWalker on CRLF-split + >5k + WALK_MISS + WALK_SLOW
		char[] scratch = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		int slashEdge = tblCrlf.startTrans['/'];
		long refWalk = FlatLexerLineBreakWalker.walkWithLineBreaks(
			tblCrlf, crlfSplitInComment, crlfSplitInComment.length(), 0, slashEdge);
		assertTrue("Expected positive walk result for CRLF-split comment", refWalk > 0L);
		crlfSplitInComment.getChars(0, FlatLexerCharChunkScanner.CHUNK_CHARS, scratch, 0);
		long chunkWalk = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tblCrlf, crlfSplitInComment, scratch, FlatLexerCharChunkScanner.CHUNK_CHARS, 0, slashEdge);
		assertTrue("Expected non-negative walk result", chunkWalk > 0L);
		assertTrue("Expected refill flag on >2048 comment",
			(chunkWalk & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) != 0L);
		assertEquals(refWalk, chunkWalk & ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED);

		// Short comment fitting completely inside window 0 must NOT set FLAG_BUF_REFILLED
		String shortComment = "/* hello\r\n world */ if;";
		shortComment.getChars(0, shortComment.length(), scratch, 0);
		long shortRef = FlatLexerLineBreakWalker.walkWithLineBreaks(
			tblCrlf, shortComment, shortComment.length(), 0, slashEdge);
		long shortChunk = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tblCrlf, shortComment, scratch, shortComment.length(), 0, slashEdge);
		assertEquals(0L, shortChunk & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED);
		assertEquals(shortRef, shortChunk);

		// Multiline WS (> 2048 spaces + CRLF split across buf[2047]/buf[0]) exercises scanSelfLoopChars + lineSelfLoopStepChars
		String longWs = "\n" + DfaTestHelpers.repeatChar(' ', 2046) + "\r\n  \r\nfoo";
		int wsEdge = tblCrlf.startTrans['\n'];
		assertTrue("Expected positive WS start edge, got " + wsEdge, wsEdge > 0 && wsEdge <= 0xFFF);
		long wsRef = FlatLexerLineBreakWalker.walkWithLineBreaks(tblCrlf, longWs, longWs.length(), 0, wsEdge);
		long wsChunk = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tblCrlf, longWs, scratch, 0L, 0, wsEdge);
		assertEquals("WS walk parity mismatch (wsRef=" + wsRef + ", wsChunk=" + wsChunk + ")",
			wsRef, wsChunk >= 0L ? (wsChunk & ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) : wsChunk);
		assertTrue("Expected positive WS walk result (wsRef=" + wsRef + ", wsChunk=" + wsChunk + ")",
			wsRef > 0L && wsChunk > 0L);

		long overflowWalk = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tblCrlf, manyLinesComment, scratch, 0L, 0, slashEdge);
		assertEquals(FlatLexerTable.WALK_SLOW, overflowWalk);

		// Unseen '\r' on LF-only table triggers WALK_MISS parity
		long missWalk = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tblLf, crlfSplitInComment, scratch, 0L, 0, tblLf.startTrans['/']);
		assertEquals(FlatLexerLineBreakWalker.walkWithLineBreaks(
			tblLf, crlfSplitInComment, crlfSplitInComment.length(), 0, tblLf.startTrans['/']), missWalk);
	}

	@Test
	public void charChunkScannerOverflowRefillAndLeadingRunEdgeBranches() throws Exception {
		// Build a compact flat table with plain, skip, and channel rules
		ATN atn = buildCompressedLexerAtn();
		FlatLexerTable tbl = buildCompressedTable(atn, "ab if ; ");
		Lexer lex = newLexer(atn, CharStreams.fromString("ab"));
		assertNotNull(tbl);
		LexerATNSimulator sim = lex.getInterpreter();
		long[] out = new long[16];
		char[] buf = "ab".toCharArray();

		// 1. scanChunkLineFree L654-656: !safeCoords && (globalPos >>> 27) != 0 -> STOP_OVERFLOW (0 MB allocation!)
		Method lfM = FlatLexerCharChunkScanner.class.getDeclaredMethod("scanChunkLineFree",
			FlatLexerTable.class, char[].class, long[].class, LexerATNSimulator.class, long.class, int.class);
		lfM.setAccessible(true);
		long overflowCoords = Long.MIN_VALUE | (((long) (1 << 27)) << 32) | (2L << 16) | 0L;
		int unsafeParams = (0 << 23) | (16 << 14) | ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1;
		long lfRes = (Long) lfM.invoke(null, tbl, buf, out, sim, overflowCoords, unsafeParams);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((lfRes >>> 8) & 0xFL));

		// 2. scanChunkEager L345: p >= chunkLen with isFinalChunk == false -> STOP_REFILL!
		Method egM = FlatLexerCharChunkScanner.class.getDeclaredMethod("scanChunkEager",
			FlatLexerTable.class, char[].class, long[].class, LexerATNSimulator.class, long.class, int.class);
		egM.setAccessible(true);
		long nonFinalAtEnd = (0L << 32) | (2L << 16) | 2L; // bit 63 = 0 (non-final), p == chunkLen == 2
		long egRefill = (Long) egM.invoke(null, tbl, buf, out, sim, nonFinalAtEnd, unsafeParams);
		int stopRefill = (Integer) org.antlr.v4.runtime.atn.ReflectTestSupport.getStaticField(
			FlatLexerCharChunkScanner.class, "STOP_REFILL");
		assertEquals(stopRefill, (int) ((egRefill >>> 8) & 0xFL));

		// 3. scanLeadingRunChars L837: c == '\r' with crFree=true vs false, c >= 128, and lineDelta >= (1 << 14)
		Method leadEager = FlatLexerCharChunkScanner.class.getDeclaredMethod("scanLeadingRunChars",
			char[].class, int.class, int.class, long.class, boolean.class);
		leadEager.setAccessible(true);
		long spaceLfMask = (1L << ' ') | (1L << '\n');
		char[] crStop = new char[] { ' ', '\r' };
		assertTrue(((Long) leadEager.invoke(null, crStop, 2, 0, spaceLfMask, true)) >= 0L);
		assertEquals(-1L, ((Long) leadEager.invoke(null, crStop, 2, 0, spaceLfMask, false)).longValue());
		char[] nonAsciiStop = new char[] { ' ', '\u00E9' };
		assertEquals(-1L, ((Long) leadEager.invoke(null, nonAsciiStop, 2, 0, spaceLfMask, true)).longValue());
		char[] manyLf = new char[(1 << 14) + 2];
		java.util.Arrays.fill(manyLf, 0, (1 << 14) + 1, '\n');
		manyLf[(1 << 14) + 1] = 'a';
		assertEquals(-1L, ((Long) leadEager.invoke(null, manyLf, manyLf.length, 0, spaceLfMask, true)).longValue());

		// 4. scanLeadingRunLineFreeChars L875: c == '\r' with crFree=true vs false and c >= 128
		Method leadLf = FlatLexerCharChunkScanner.class.getDeclaredMethod("scanLeadingRunLineFreeChars",
			char[].class, int.class, int.class, long.class, boolean.class, boolean.class);
		leadLf.setAccessible(true);
		assertTrue(((Long) leadLf.invoke(null, crStop, 2, 0, spaceLfMask, true, true)) >= 0L);
		assertEquals(Long.MIN_VALUE, ((Long) leadLf.invoke(null, crStop, 2, 0, spaceLfMask, false, true)).longValue());
		assertEquals(Long.MIN_VALUE, ((Long) leadLf.invoke(null, nonAsciiStop, 2, 0, spaceLfMask, true, true)).longValue());
	}
}
