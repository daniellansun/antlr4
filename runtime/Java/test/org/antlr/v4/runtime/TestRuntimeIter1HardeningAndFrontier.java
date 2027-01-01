/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.formatTok;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.LexerTestSupport.snapshotTokens;
import static org.antlr.v4.runtime.LexerTestSupport.warmDfa;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted regression and parity tests for Iteration 1 runtime hardening
 * ({@code R5}: {@link TokenListSupport#nextDirLen} overflow guard and
 * {@link SmallChildListWalker} Project Loom virtual-thread isolation) and
 * streaming frontier parity ({@code R2}: {@link Lexer#nextToken()} ABI
 * stamping, {@link CodePointByteFrontierScanner}, and inline LF/CRLF skip).
 */
public class TestRuntimeIter1HardeningAndFrontier {

	@Test
	public void testNextDirLenOverflowGuardAndValidPowers() {
		assertEquals(4, TokenListSupport.nextDirLen(4, 0));
		assertEquals(4, TokenListSupport.nextDirLen(4, 3));
		assertEquals(8, TokenListSupport.nextDirLen(4, 4));
		assertEquals(1 << 30, TokenListSupport.nextDirLen(4, (1 << 30) - 1));
		for (int[] bad : new int[][] {
				{ 4, 1 << 30 },
				{ 4, Integer.MAX_VALUE },
				{ 0, 4 },
				{ -4, 4 }
		}) {
			try {
				TokenListSupport.nextDirLen(bad[0], bad[1]);
				fail("Expected OutOfMemoryError for " + Arrays.toString(bad));
			}
			catch (OutOfMemoryError expected) {
				// Expected fail-fast guard against infinite shift overflow.
			}
		}
	}

	@Test(timeout = 15000)
	public void testSmallChildListWalkerPlatformAndVirtualThreadIsolation() throws Exception {
		ParserRuleContext root = new ParserRuleContext();
		ParserRuleContext child = new ParserRuleContext(root, 0);
		child.addRawTokenChild(new CommonToken(1, "x"));
		child.addRawTokenChild(new CommonToken(2, "y"));
		root.addAnyChild(child);
		root.addRawTokenChild(new CommonToken(3, ";"));

		final AtomicInteger entered = new AtomicInteger();
		final AtomicInteger terminals = new AtomicInteger();
		ParseTreeListener listener = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { terminals.incrementAndGet(); }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { entered.incrementAndGet(); }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};

		SmallChildListWalker.walkIterative(listener, root);
		assertEquals(2, entered.get());
		assertEquals(3, terminals.get());

		// On JDK 21+, verify virtual-thread walk produces identical counts and never populates WALK_POOL.
		Method startVirtual;
		try {
			startVirtual = Thread.class.getMethod("startVirtualThread", Runnable.class);
		}
		catch (NoSuchMethodException ignored) {
			return;
		}
		final Field poolField = SmallChildListWalker.class.getDeclaredField("WALK_POOL");
		poolField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final ThreadLocal<Object[]> walkPool = (ThreadLocal<Object[]>) poolField.get(null);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final AtomicInteger vEntered = new AtomicInteger();
		final AtomicInteger vTerms = new AtomicInteger();
		Runnable task = new Runnable() {
			@Override
			public void run() {
				try {
					assertTrue(RuntimeTreeSupport.isCurrentThreadVirtual());
					ParseTreeListener vListener = new ParseTreeListener() {
						@Override public void visitTerminal(TerminalNode node) { vTerms.incrementAndGet(); }
						@Override public void visitErrorNode(ErrorNode node) { }
						@Override public void enterEveryRule(ParserRuleContext ctx) { vEntered.incrementAndGet(); }
						@Override public void exitEveryRule(ParserRuleContext ctx) { }
					};
					SmallChildListWalker.walkIterative(vListener, root);
					// Touching WALK_POOL after walking: its slot must still be freshly null (never written).
					assertNull(walkPool.get()[0]);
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
			throw new AssertionError("Virtual thread walk failed", err.get());
		}
		assertEquals(2, vEntered.get());
		assertEquals(3, vTerms.get());

		// Second virtual-thread walk reuses VirtualWalkPoolHolder.SLOTS while leaving WALK_POOL empty.
		Thread vt2 = (Thread) startVirtual.invoke(null, task);
		vt2.join(15_000L);
		assertFalse("Second virtual thread timed out", vt2.isAlive());
		if (err.get() != null) {
			throw new AssertionError("Second virtual thread walk failed", err.get());
		}
		assertEquals(4, vEntered.get());
		assertEquals(6, vTerms.get());
	}

	@Test(timeout = 15000)
	public void testSmallChildListWalkerVirtualStripesOversizedAndDetector() throws Exception {
		// 1. computeVirtualPoolSize boundaries
		assertEquals(16, SmallChildListWalker.computeVirtualPoolSize(1));
		assertEquals(16, SmallChildListWalker.computeVirtualPoolSize(8));
		assertEquals(32, SmallChildListWalker.computeVirtualPoolSize(9));
		assertEquals(32, SmallChildListWalker.computeVirtualPoolSize(12));
		assertEquals(64, SmallChildListWalker.computeVirtualPoolSize(32));
		assertEquals(128, SmallChildListWalker.computeVirtualPoolSize(64));
		assertEquals(128, SmallChildListWalker.computeVirtualPoolSize(256));

		// 2. Deterministic stripe borrow/release: empty miss, reuse hit, cleared SoftReference eviction, full pool drop
		final int stride = 4;
		final int pad = 4;
		final int logical = 4;
		final AtomicReferenceArray<SoftReference<Object[]>> stripes =
			new AtomicReferenceArray<SoftReference<Object[]>>(pad + logical * stride);
		Object[] b1 = SmallChildListWalker.borrowFromStripes(stripes, stride, pad);
		assertNotNull(b1);
		SmallChildListWalker.releaseToStripes(stripes, b1, stride, pad);
		Object[] reused = SmallChildListWalker.borrowFromStripes(stripes, stride, pad);
		assertSame("Expected stripe reuse hit on same thread", b1, reused);

		// Cleared SoftReference in every stripe is evicted cleanly on borrow and overwritten on release
		for (int i = 0; i < logical; i++) {
			stripes.set(pad + i * stride, new SoftReference<Object[]>(null));
		}
		Object[] fresh = SmallChildListWalker.borrowFromStripes(stripes, stride, pad);
		assertNotNull(fresh);
		for (int i = 0; i < logical; i++) {
			assertNull("Cleared SoftReference must be evicted during borrow probe", stripes.get(pad + i * stride));
		}
		stripes.set(pad, new SoftReference<Object[]>(null));
		SmallChildListWalker.releaseToStripes(stripes, fresh, stride, pad);

		// Saturated pool (all 4 probe slots occupied with live bundles): release drops cleanly without error
		Object[] live0 = SmallChildListWalker.borrowFromStripes(stripes, stride, pad);
		for (int i = 0; i < logical; i++) {
			stripes.set(pad + i * stride, new SoftReference<Object[]>(live0));
		}
		SmallChildListWalker.releaseToStripes(stripes, fresh, stride, pad);

		// 3. Multi-threaded contention across 8 platform threads exercising borrowFromStripes/releaseToStripes
		final AtomicReferenceArray<SoftReference<Object[]>> sharedStripes =
			new AtomicReferenceArray<SoftReference<Object[]>>(32 + 16 * 32);
		final int nThreads = 8;
		final CyclicBarrier barrier = new CyclicBarrier(nThreads);
		final AtomicReference<Throwable> threadErr = new AtomicReference<Throwable>();
		Thread[] workers = new Thread[nThreads];
		for (int i = 0; i < nThreads; i++) {
			workers[i] = new Thread("stripe-worker-" + i) {
				@Override
				public void run() {
					try {
						barrier.await();
						for (int iter = 0; iter < 50; iter++) {
							Object[] b = SmallChildListWalker.borrowFromStripes(sharedStripes, 32, 32);
							assertNotNull(b);
							SmallChildListWalker.releaseToStripes(sharedStripes, b, 32, 32);
						}
					}
					catch (Throwable t) {
						threadErr.compareAndSet(null, t);
					}
				}
			};
			workers[i].start();
		}
		for (Thread w : workers) {
			w.join(15_000L);
			assertFalse("Worker thread timed out", w.isAlive());
		}
		if (threadErr.get() != null) {
			throw new AssertionError("Concurrent stripe stress failed", threadErr.get());
		}

		// 4. Oversized stack (> 256 depth) is dropped on release (not retained in WALK_POOL)
		ParserRuleContext deepRoot = new ParserRuleContext();
		ParserRuleContext cur = deepRoot;
		for (int d = 0; d < 270; d++) {
			ParserRuleContext next = new ParserRuleContext(cur, d);
			cur.addAnyChild(next);
			cur = next;
		}
		final AtomicInteger deepEntered = new AtomicInteger();
		SmallChildListWalker.walkIterative(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { deepEntered.incrementAndGet(); }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, deepRoot);
		assertEquals(271, deepEntered.get());

		// 5. RuntimeTreeSupport.isCurrentThreadVirtual() on plain Thread AND custom Thread subclass
		assertFalse(RuntimeTreeSupport.isCurrentThreadVirtual());
		final AtomicReference<Boolean> subIsVirtual = new AtomicReference<Boolean>();
		Thread subThread = new Thread("platform-subclass") {
			@Override
			public void run() {
				subIsVirtual.set(RuntimeTreeSupport.isCurrentThreadVirtual());
			}
		};
		subThread.start();
		subThread.join(15_000L);
		assertEquals(Boolean.FALSE, subIsVirtual.get());
	}

	private static ATN buildKeywordAndSkipAtn() {
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('A', 'Z');
		idChars.add('0', '9');
		idChars.add('_');
		return new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN))
			.literal(1, "if")
			.literal(2, "else")
			.literal(3, "return")
			.literal(4, "while")
			.plus(5, idChars)
			.literal(6, ";")
			.literal(7, "==")
			.delimited(8, "/*", setOf('*'), "*/", 1)
			.plus(9, setOf(' ', '\t', '\r', '\n'), 0)
			.build();
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testLexerNextTokenDirectFrontierAbiAndStateStamping() {
		ATN atn = buildKeywordAndSkipAtn();
		String sample = "if else\n    return foo;\r\n  while == bar /* c */ baz\n  \t";
		warmDfa(atn, sample);

		List<String> expected = new ArrayList<String>();
		TestLexer ref = new TestLexer(atn, new ANTLRInputStream(sample), true);
		for (Token t = ref.nextToken(); ; t = ref.nextToken()) {
			expected.add(formatTok(t) + "|s=" + ref._type + ":" + ref._channel + ":"
				+ ref._tokenStartCharIndex + ":" + ref._tokenStartLine + ":" + ref._tokenStartCharPositionInLine);
			if (t.getType() == Token.EOF) {
				break;
			}
		}

		for (CharStream cs : new CharStream[] {
				CharStreams.fromString(sample),
				bytesStream(sample),
				chars16Stream(sample)
		}) {
			TestLexer lex = new TestLexer(atn, cs, true);
			lex.setText("staleOverride");
			List<String> actual = new ArrayList<String>();
			while (true) {
				Token tok = lex.nextToken();
				assertSame(tok, lex._token);
				assertEquals(-1, tok.getTokenIndex());
				if (tok.getType() != Token.EOF) {
					assertEquals(tok.getType(), lex._type);
					assertEquals(tok.getChannel(), lex._channel);
					assertEquals(tok.getStartIndex(), lex._tokenStartCharIndex);
					assertEquals(tok.getLine(), lex._tokenStartLine);
					assertEquals(tok.getCharPositionInLine(), lex._tokenStartCharPositionInLine);
				}
				actual.add(formatTok(tok) + "|s=" + lex._type + ":" + lex._channel + ":"
					+ lex._tokenStartCharIndex + ":" + lex._tokenStartLine + ":" + lex._tokenStartCharPositionInLine);
				if (tok.getType() == Token.EOF) {
					break;
				}
			}
			assertEquals(expected, actual);
		}

		// Subclass overriding emit() must bypass frontier and still invoke custom emit().
		final AtomicInteger customEmits = new AtomicInteger();
		TestLexer custom = new TestLexer(atn, CharStreams.fromString("if foo;"), true) {
			@Override
			public Token emit() {
				customEmits.incrementAndGet();
				return super.emit();
			}
		};
		assertFalse(custom.isDefaultPackedSubclass());
		while (custom.nextToken().getType() != Token.EOF) {
			// drain
		}
		assertEquals(3, customEmits.get());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testByteFrontierScannerParityAcrossStreamsLookaheadAndEdgeCases() {
		ATN atn = buildKeywordAndSkipAtn();
		String[] inputs = {
			"if foo;\n    else\n\t\treturn bar == baz;",
			"  \r\n  while\r\n\tfoo;\rbar\r\r\n  ",
			"if /* multi\nline */ else;   /* c2 */ return;",
			"a",
			"   \n\t  ",
			"foo\u00E9bar;"
		};
		warmDfa(atn, "if else return while foo; == /* c */\n ");

		for (String src : inputs) {
			String refKeep = snapshotTokens(new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream(src), true)));
			String refDiscard = snapshotTokens(discardStream(new TestLexer(atn, new ANTLRInputStream(src), true)));

			// 1. CommonTokenStream consume/advanceNonEOF + nextOnChannelIndexAndType on byte[] & String
			for (boolean isBytes : new boolean[] { false, true }) {
				CharStream cs1 = isBytes ? bytesStream(src) : CharStreams.fromString(src);
				CommonTokenStream keepCts = new CommonTokenStream(new TestLexer(atn, cs1, true));
				assertEquals(refKeep, snapshotTokens(keepCts));

				CharStream cs2 = isBytes ? bytesStream(src) : CharStreams.fromString(src);
				CommonTokenStream discCts = discardStream(new TestLexer(atn, cs2, true));
				assertEquals(refDiscard, snapshotTokens(discCts));

				// Exercise nextOnChannelIndexAndType -> nextOnChannelFrontier on byte[] & String
				CharStream cs3 = isBytes ? bytesStream(src) : CharStreams.fromString(src);
				CommonTokenStream laCts = new CommonTokenStream(new TestLexer(atn, cs3, true));
				laCts.LT(1);
				int idx = laCts.index();
				while (laCts.LA(1) != Token.EOF) {
					long packed = laCts.nextOnChannelIndexAndType(idx);
					assertTrue(packed >= 0L);
					idx = (int) (packed >>> 32);
					laCts.consume();
					assertEquals((int) packed, laCts.LA(1));
				}
			}
		}

		// Cold DFA edge resolution directly via CodePointByteFrontierScanner
		ATN coldAtn = buildKeywordAndSkipAtn();
		TestLexer seed = new TestLexer(coldAtn, bytesStream("if"), true);
		seed.nextToken();
		DFAState ds0 = coldAtn.modeToDFA[0].s0.get();
		assertNotNull(ds0);
		CodePointCharStream.CodePoint8BitCharStream bStream =
			(CodePointCharStream.CodePoint8BitCharStream) bytesStream("  \n  ==\r\nreturn");
		TestLexer coldLex = new TestLexer(coldAtn, bStream, true);
		CommonToken eq = CodePointByteFrontierScanner.scanAsciiBytesToken(coldLex, bStream, ds0, -1, true);
		assertNotNull(eq);
		assertEquals("==", eq.getText());
		assertEquals(2, eq.getLine());
		assertEquals(2, eq.getCharPositionInLine());
		CommonToken ret = CodePointByteFrontierScanner.scanAsciiBytesToken(coldLex, bStream, ds0, -1, true);
		assertNotNull(ret);
		assertEquals("return", ret.getText());
		assertEquals(3, ret.getLine());
		assertEquals(0, ret.getCharPositionInLine());

		// Space/tab-only skip + hidden extended skip + non-ASCII/CR guards on byte[]
		ATN spTabAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE, new LexerChannelAction(1))
			.plus(1, IntervalSet.of('a')).plus(2, setOf(' ', '\t'), 0).plus(3, setOf('\n', '\f'), 1).build();
		warmDfa(spTabAtn, " \ta\n\fa");
		DFA spDfa = spTabAtn.modeToDFA[0];
		DFAState spDs0 = spDfa.s0.get();
		CodePointCharStream.CodePoint8BitCharStream bSp =
			(CodePointCharStream.CodePoint8BitCharStream) bytesStream("  \t a");
		CommonToken tokSp = CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(spTabAtn, bSp, true), bSp, spDs0, 0, true);
		assertNotNull(tokSp);
		assertEquals("a", tokSp.getText());
		assertEquals(4, tokSp.getCharPositionInLine());
		CodePointCharStream.CodePoint8BitCharStream bHid =
			(CodePointCharStream.CodePoint8BitCharStream) bytesStream("\n\fa");
		CommonToken tokHid = CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(spTabAtn, bHid, true), bHid, spDs0, 0, true);
		assertNotNull(tokHid);
		assertEquals("a", tokHid.getText());
		assertEquals(2, tokHid.getLine());
		CodePointCharStream.CodePoint8BitCharStream bNa =
			(CodePointCharStream.CodePoint8BitCharStream) bytesStream("\u00E9a");
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(spTabAtn, bNa, true), bNa, spDs0, 0, true));
	}

	private static CommonTokenStream discardStream(Lexer lex) {
		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.setDiscardOffChannelTokens(true);
		return cts;
	}
}
