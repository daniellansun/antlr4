/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.LexerTestSupport.ActionFn;
import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.ExplicitOptOutSim;
import static org.antlr.v4.runtime.LexerTestSupport.PredFn;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.buildFlexAtn;
import static org.antlr.v4.runtime.LexerTestSupport.buildRichLexerAtn;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.ints32Stream;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit and concurrency tests for {@link CodePointLexerRunner},
 * {@link LexerATNSimulator#isFastDFAEligible()} / {@link LexerATNSimulator#fastDfaEligibleClass()},
 * {@link DFAState.AsciiSelfLoopSnapshot}, and fast-skip start flags.
 */
public class TestCodePointLexerRunner {

	@Test
	@SuppressWarnings("deprecation")
	public void test8Bit16Bit32BitAndGenericLoopsWithPredSyncAndSkipFusion() {
		ATN atn = buildRichLexerAtn();
		final boolean[] predFlag = { true };
		final int[] obsLine = new int[1];
		final int[] obsCol = new int[1];

		TestLexer lex = new TestLexer(atn, CharStreams.fromString("  /\r\n\r\na "), null, new PredFn() {
			@Override public boolean test(TestLexer l, int r, int p) {
				obsLine[0] = l.getLine();
				obsCol[0] = l.getCharPositionInLine();
				boolean cur = predFlag[0];
				predFlag[0] = !cur;
				return cur;
			}
		}, true);

		// 1. 8-bit Latin-1 (cold + warm + pred line/col sync)
		for (int pass = 0; pass < 2; pass++) {
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString("  / / \r\n\r\n!a "));
			assertEquals(10, lex.nextToken().getType());
			assertEquals(1, obsLine[0]);
			assertEquals(3, obsCol[0]);
			assertTypes(lex, 11, 13, 13, 13, 13, 14, Token.EOF);
		}
		// 2. 16-bit BMP & 32-bit SMP loops
		for (int pass = 0; pass < 2; pass++) {
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString("  \u4e2d / / \r\n\r!a "));
			assertTypes(lex, 14, 10, 11, 13, 13, 13, 14, Token.EOF);
			predFlag[0] = true;
			lex.setInputStream(CharStreams.fromString(" \uD83D\uDE00 / \r\n\r!a "));
			assertTypes(lex, 14, 10, 13, 13, 13, 14, Token.EOF);
		}
		// 3. Generic CharStream (ANTLRInputStream) + standalone sim.match (no skip-fusion)
		lex.setInputStream(new ANTLRInputStream(" / \r\n!a"));
		predFlag[0] = true;
		assertTypes(lex, 10, 13, 13, 14, Token.EOF);

		lex.setInputStream(CharStreams.fromString(" a"));
		assertEquals(12, lex.getInterpreter().match(lex.getInputStream(), Lexer.DEFAULT_MODE));

		// 4. execBuffered (8-bit byte[] stream) with trailing bare '\r' at EOF
		TestLexer bufLex = new TestLexer(atn, bytesStream("\r\n\ra\n\r"));
		assertTypes(bufLex, 13, 13, 13, 14, 13, 13, Token.EOF);
	}

	@Test
	public void testBacktrackEofAcceptAndDs0AcceptAcrossAllWidths() {
		AtnBuilder b = new AtnBuilder();
		b.literal(1, "abc").atom(2, 'a').literal(3, "a\u00e9").literal(4, "a\u4e2d");
		RuleStartState r4 = b.beginRule(5);
		BasicState m4 = b.add(new BasicState(), r4.ruleIndex);
		r4.addTransition(new AtomTransition(m4, 'z'));
		m4.addTransition(new AtomTransition(r4.stopState, IntStream.EOF));
		ATN btAtn = b.build();

		TestLexer btLex = new TestLexer(btAtn, CharStreams.fromString("abx"), true);
		for (int pass = 0; pass < 2; pass++) {
			btLex.setInputStream(CharStreams.fromString("abx"));
			assertTypes(btLex, 2, Token.EOF);
			btLex.setInputStream(CharStreams.fromString("z"));
			assertEquals(5, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("a\u00e9"));
			assertEquals(3, btLex.nextToken().getType());
			btLex.setInputStream(CharStreams.fromString("a\u4e2dz"));
			assertTypes(btLex, 4, 5);
			btLex.setInputStream(CharStreams.fromString("\uD83D\uDE00z"));
			assertEquals(5, btLex.nextToken().getType());
		}

		// Empty CodePointCharStream at EOF across 8/16/32-bit representations
		for (String s : new String[] { "", "\u4e2d", "\uD83D\uDE00" }) {
			CodePointCharStream cs = CharStreams.fromString(s);
			cs.seek(cs.size());
			btLex.setInputStream(cs);
			assertEquals(Token.EOF, btLex.nextToken().getType());
		}

		// ds0 accept state across 8-bit, 16-bit, 32-bit
		btAtn.modeToDFA[0].s0.get().setAcceptState(new AcceptStateInfo(2));
		for (String s : new String[] { "!", "!\u4e2d", "!\uD83D\uDE00" }) {
			btLex.setInputStream(CharStreams.fromString(s));
			assertEquals(2, btLex.nextToken().getType());
		}
	}

	@Test
	public void testSkipFusionBailoutsForCustomSkipOverrides() {
		ATN atn = buildRichLexerAtn();
		assertEquals(14, new TestLexer(atn, CharStreams.fromString(" a")).nextToken().getType());

		// Case 1: skip() sets channel to HIDDEN instead of SKIP -> emits hidden token
		TestLexer hiddenSkip = new TestLexer(atn, CharStreams.fromString(" a")) {
			@Override public void skip() { setChannel(Token.HIDDEN_CHANNEL); }
		};
		Token t1 = hiddenSkip.nextToken();
		assertEquals(12, t1.getType());
		assertEquals(Token.HIDDEN_CHANNEL, t1.getChannel());

		// Case 2: skip() keeps SKIP but mutates lexer/stream/simulator state
		final int[] mode = new int[1];
		TestLexer mutSkip = new TestLexer(atn, CharStreams.fromString(" a")) {
			@Override public void skip() {
				super.skip();
				switch (mode[0]) {
				case 0:
					_channel = 1;
					break;
				case 1:
					_text = "mut";
					break;
				case 2:
					_mode = 1;
					break;
				case 3:
					_hitEOF = true;
					break;
				case 4:
					_token = new CommonToken(99, "forced");
					break;
				case 5:
					_input = CharStreams.fromString("a");
					break;
				case 6:
					_input.seek(0);
					break;
				case 7:
					getInterpreter().setLine(99);
					break;
				case 8:
					getInterpreter().setCharPositionInLine(99);
					break;
				default:
					break;
				}
			}
		};
		for (int c = 0; c <= 8; c++) {
			mode[0] = c;
			mutSkip.setInputStream(CharStreams.fromString(" a"));
			mutSkip._mode = Lexer.DEFAULT_MODE;
			mutSkip._hitEOF = false;
			if (c == 2 || c == 6) {
				mutSkip._tokenStartCharIndex = 0;
				mutSkip._type = Token.INVALID_TYPE;
				mutSkip._token = null;
				mutSkip._channel = Token.DEFAULT_CHANNEL;
				mutSkip._text = null;
				assertEquals(12, CodePointLexerRunner.match(mutSkip,
					(CodePointCharStream) mutSkip.getInputStream(), mutSkip.getInterpreter(), Lexer.DEFAULT_MODE));
			}
			else {
				assertNotNull(mutSkip.nextToken());
			}
		}

		// Case 3: counting skip() delegating cleanly to super.skip() preserves side effects
		final int[] skipCount = new int[1];
		TestLexer countingSkip = new TestLexer(atn, CharStreams.fromString("  a")) {
			@Override
			public void skip() {
				skipCount[0]++;
				super.skip();
			}
		};
		assertEquals(14, countingSkip.nextToken().getType());
		assertEquals(2, skipCount[0]);
		assertEquals(Token.EOF, countingSkip.nextToken().getType());
	}

	static class HelperOnlySim extends LexerATNSimulator {
		HelperOnlySim(Lexer recog, ATN atn) { super(recog, atn); }
		void helperOnly() {}
		@SuppressWarnings("unused")
		private void accept(int unrelatedOverload) {}
	}

	static class HookOverridingSim extends LexerATNSimulator {
		HookOverridingSim(Lexer recog, ATN atn) { super(recog, atn); }
		@Override protected void addDFAEdge(DFAState p, int t, DFAState q) { super.addDFAEdge(p, t, q); }
	}

	static class ExplicitOptInSim extends LexerATNSimulator {
		ExplicitOptInSim(Lexer recog, ATN atn) { super(recog, atn); }
		@Override public void reset() { super.reset(); }
		@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return ExplicitOptInSim.class; }
	}

	static class SubOfOptInSim extends ExplicitOptInSim {
		SubOfOptInSim(Lexer recog, ATN atn) { super(recog, atn); }
	}

	@Test
	public void testFastDfaEligibilityContract() {
		ATN atn = buildRichLexerAtn();
		assertTrue(new LexerATNSimulator(atn).isFastDFAEligible());
		assertTrue(new HelperOnlySim(null, atn).isFastDFAEligible());
		assertFalse(new HookOverridingSim(null, atn).isFastDFAEligible());
		assertTrue(new ExplicitOptInSim(null, atn).isFastDFAEligible());
		assertFalse(new SubOfOptInSim(null, atn).isFastDFAEligible());
		assertFalse(new ExplicitOptOutSim(null, atn).isFastDFAEligible());
	}

	@Test
	public void testSelfLoopCompleteSkipReloadsAndErrorEdgeSurvival() {
		// Grammar: WS([ \t]+ -> skip), BANG('!' -> skip), LONGHASH("#xy" -> skip), HASH('#' -> skip),
		// ID([a-c]+ ('\u00E9')?), SEMI(';')
		AtnBuilder b = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, setOf(' ', '\t'), 0)
			.atom(2, '!', 0)
			.literal(3, "#xy", 0)
			.atom(4, '#', 0);
		RuleStartState r4 = b.beginRule(5);
		BasicState ch = b.add(new BasicState(), r4.ruleIndex);
		BasicState body = b.add(new BasicState(), r4.ruleIndex);
		BasicState uni = b.add(new BasicState(), r4.ruleIndex);
		r4.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(ch, 'a', 'c'));
		ch.addTransition(new EpsilonTransition(body));
		ch.addTransition(new EpsilonTransition(uni));
		ch.addTransition(new EpsilonTransition(r4.stopState));
		body.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(ch, 'a', 'c'));
		uni.addTransition(new AtomTransition(r4.stopState, 0x00E9));
		b.atom(6, ';');
		ATN atn = b.build();

		String warm = "  \t\t ! #xa aabbcc; ";
		String bmp = " \t!#xa cab\u00E9;  \t abc \t ";
		String latin = " \t!#xa abc; \t bca  ";
		CodePointCharStream[] streams = {
			CharStreams.fromString(warm), CharStreams.fromString(bmp),
			bytesStream(latin), chars16Stream(bmp), ints32Stream(bmp)
		};
		for (int i = 0; i < streams.length; i++) {
			TestLexer lx = new TestLexer(atn, streams[i], true);
			List<String> texts = new ArrayList<String>();
			List<Integer> types = new ArrayList<Integer>();
			Token tok;
			while ((tok = lx.nextToken()).getType() != Token.EOF) {
				types.add(tok.getType());
				texts.add(tok.getText());
			}
			if (i == 0) {
				assertEquals(Arrays.asList(5, 5, 6), types);
				assertEquals(Arrays.asList("a", "aabbcc", ";"), texts);
				DFAState idState = atn.modeToDFA[0].s0.get().getLexerTarget('a');
				assertTrue(idState.isAsciiSelfComplete());
			}
			else if (i == 2) {
				assertEquals(Arrays.asList(5, 5, 6, 5), types);
				assertEquals(Arrays.asList("a", "abc", ";", "bca"), texts);
			}
			else {
				assertEquals(Arrays.asList(5, 5, 6, 5), types);
				assertEquals(Arrays.asList("a", "cab\u00E9", ";", "abc"), texts);
			}
		}

		// WS([ \t]+) + SEMI(';') + ID([a-b]+): ERROR edge after '\t;' must not clear asciiSelfComplete
		ATN wsErrAtn = new AtnBuilder()
			.plus(1, setOf(' ', '\t'))
			.atom(2, ';')
			.plusRange(3, 'a', 'b')
			.build();
		TestLexer lx = new TestLexer(wsErrAtn, CharStreams.fromString(" \t ab \t;ba;"), true);
		List<String> texts = new ArrayList<String>();
		for (Token tok = lx.nextToken(); tok.getType() != Token.EOF; tok = lx.nextToken()) {
			texts.add(tok.getText());
		}
		assertEquals(Arrays.asList(" \t ", "ab", " \t", ";", "ba", ";"), texts);
		DFAState wsState = wsErrAtn.modeToDFA[0].s0.get().getLexerTarget(' ');
		DFAState idState = wsErrAtn.modeToDFA[0].s0.get().getLexerTarget('a');
		assertTrue(wsState.isAsciiSelfComplete());
		assertTrue(idState.isAsciiSelfComplete());
		idState.setTarget('[', ATNSimulator.ERROR);
		assertTrue(idState.isAsciiSelfComplete());
	}

	@Test
	public void testAsciiSelfLoopSnapshotConcurrentDemotionLifecycleAndCrSymmetry() throws Exception {
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		final ATN atn = new AtnBuilder().plus(1, idChars).atom(2, '!').build();
		TestLexer warm = new TestLexer(atn, CharStreams.fromString("aa00!"));
		while (warm.nextToken().getType() != Token.EOF) {}

		final DFAState ds0 = atn.modeToDFA[0].s0.get();
		final DFAState idState = ds0.getLexerTarget('a');
		final DFAState altState = ds0.getLexerTarget('!');
		assertTrue(idState.hasAsciiSelfLoop());
		assertTrue(idState.getAsciiSelfLoopSnapshot().isActive());
		assertTrue(idState.isAsciiSelfComplete());

		// Part A: 120-cycle two-thread demotion oracle across execString & execBuffered for hi ('a') and lo ('0')
		for (int c = 0; c < 120; c++) {
			final char demoted = (c & 1) == 0 ? 'a' : '0';
			final String sample = demoted == 'a' ? "aaaa" : "0000";
			final boolean useBuffered = (c & 2) != 0;
			if (c % 3 == 2) {
				idState.setTarget(demoted == 'a' ? '0' : 'a', altState);
				idState.setTarget(demoted, idState);
			}
			else {
				idState.setTarget('a', idState);
				idState.setTarget('0', idState);
			}
			final CountDownLatch latch = new CountDownLatch(1);
			final AtomicReference<Throwable> failRef = new AtomicReference<Throwable>();
			Thread writer = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						idState.setTarget(demoted, altState);
					}
					catch (Throwable t) {
						failRef.compareAndSet(null, t);
					}
					finally {
						latch.countDown();
					}
				}
			});
			Thread reader = new Thread(new Runnable() {
				@Override public void run() {
					try {
						assertTrue("writer latch timed out", latch.await(15, TimeUnit.SECONDS));
						CodePointCharStream cs = useBuffered ? bytesStream(sample) : CharStreams.fromString(sample);
						TestLexer rx = new TestLexer(atn, cs);
						Token t1 = rx.nextToken();
						Token t2 = rx.nextToken();
						assertEquals(2, t1.getType());
						assertEquals(sample.substring(0, 2), t1.getText());
						assertEquals(2, t2.getType());
						assertEquals(sample.substring(2, 4), t2.getText());
						assertEquals(Token.EOF, rx.nextToken().getType());
					}
					catch (Throwable t) {
						failRef.compareAndSet(null, t);
					}
				}
			});
			boolean writerHung = false;
			boolean readerHung = false;
			try {
				reader.start();
				writer.start();
				writer.join(15_000L);
				reader.join(15_000L);
				writerHung = writer.isAlive();
				readerHung = reader.isAlive();
			}
			finally {
				latch.countDown();
				boolean interrupted = false;
				if (writer.isAlive()) writer.interrupt();
				if (reader.isAlive()) reader.interrupt();
				try {
					writer.join(5_000L);
				}
				catch (InterruptedException ie) {
					interrupted = true;
				}
				try {
					reader.join(5_000L);
				}
				catch (InterruptedException ie) {
					interrupted = true;
				}
				if (interrupted) Thread.currentThread().interrupt();
			}
			assertFalse("writer must terminate on cycle " + c, writerHung || writer.isAlive());
			assertFalse("reader must terminate on cycle " + c, readerHung || reader.isAlive());
			if (failRef.get() != null) {
				throw new AssertionError("Concurrent demotion failed on cycle " + c, failRef.get());
			}
		}

		// Part B: 2000-iter unsynchronized writer/reader hammer
		final AtomicBoolean running = new AtomicBoolean(true);
		final AtomicReference<Throwable> hammerErr = new AtomicReference<Throwable>();
		Thread hw = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 2000; i++) {
						idState.setTarget('a', idState);
						idState.setTarget('0', idState);
						idState.setTarget('a', altState);
						idState.setTarget('0', altState);
						idState.setTarget('a', null);
					}
				}
				catch (Throwable t) {
					hammerErr.compareAndSet(null, t);
				}
				finally {
					running.set(false);
				}
			}
		});
		Thread hr = new Thread(new Runnable() {
			@Override public void run() {
				try {
					int spins = 0;
					while (running.get()) {
						DFAState.AsciiSelfLoopSnapshot snap = idState.getAsciiSelfLoopSnapshot();
						assertEquals(snap.isActive(), (snap.lo | snap.hi) != 0L);
						assertEquals(0L, snap.lo & ((1L << '\n') | (1L << '\r')));
						if (snap.sealed) {
							assertTrue(snap.isSealedExit(' '));
							assertTrue(snap.isSealedExit(IntStream.EOF));
						}
						if ((++spins & 0xFF) == 0) {
							Thread.yield();
						}
					}
				}
				catch (Throwable t) {
					hammerErr.compareAndSet(null, t);
				}
			}
		});
		boolean hwHung = false;
		boolean hrHung = false;
		try {
			hr.start();
			hw.start();
			hw.join(15_000L);
			hwHung = hw.isAlive();
			running.set(false);
			hr.join(15_000L);
			hrHung = hr.isAlive();
		}
		finally {
			running.set(false);
			boolean interrupted = false;
			if (hw.isAlive()) hw.interrupt();
			if (hr.isAlive()) hr.interrupt();
			try {
				hw.join(5_000L);
			}
			catch (InterruptedException ie) {
				interrupted = true;
			}
			try {
				hr.join(5_000L);
			}
			catch (InterruptedException ie) {
				interrupted = true;
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		assertFalse("writer must terminate", hwHung || hw.isAlive());
		assertFalse("reader must terminate", hrHung || hr.isAlive());
		if (hammerErr.get() != null) {
			throw new AssertionError("Snapshot invariant violated", hammerErr.get());
		}

		// Part C: Lifecycle, unseal edges, and CR symmetry
		EmptyEdgeMap<DFAState> emptyLex = new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		EmptyEdgeMap<DFAState> emptyCtx = new EmptyEdgeMap<DFAState>(-1, 8);
		DFAState st = new DFAState(emptyLex, emptyCtx, new ATNConfigSet());
		DFAState other = new DFAState(emptyLex, emptyCtx, new ATNConfigSet());
		st.setAcceptState(new AcceptStateInfo(1, null));
		long aBit = 1L << ('a' - 64);
		long zeroBit = 1L << '0';
		st.initStaticAsciiSelfLoop(zeroBit | (1L << '\n') | (1L << '\r'), aBit, true);
		assertTrue(st.isAsciiSelfComplete());
		assertTrue(st.isSealedAsciiExit(' '));
		assertFalse(st.isSealedAsciiExit('0'));
		assertFalse(st.isSealedAsciiExit('a'));
		assertFalse(st.hasAsciiSelfLoop());

		st.setTarget('0', st);
		st.setTarget('a', st);
		st.setTarget('0', st);
		st.setTarget('a', st);
		assertEquals(zeroBit, st.getAsciiSelfLoopLo());
		assertEquals(aBit, st.getAsciiSelfLoopHi());
		assertTrue(st.isAsciiSelfComplete());
		st.setAcceptState(null);
		assertFalse(st.isAsciiSelfComplete());
		assertFalse(st.isSealedAsciiExit(' '));
		st.setAcceptState(new AcceptStateInfo(1, null));
		st.initStaticAsciiSelfLoop(zeroBit, aBit, true);
		st.initStaticAsciiSelfLoop(zeroBit, aBit, true);
		st.setTarget('\n', other);
		assertFalse(st.isAsciiSelfComplete());
		st.setTarget('0', null);
		st.setTarget('a', other);
		assertFalse(st.hasAsciiSelfLoop());
		st.initStaticAsciiSelfLoop(0L, 0L, false);
		assertFalse(st.isAsciiSelfComplete());

		// CR self-loop symmetry blocks static sealing
		DFAState crSt = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		crSt.setAcceptState(new AcceptStateInfo(1, null));
		crSt.setTarget(' ', crSt);
		assertTrue(crSt.getActiveAsciiSelfLoopSnapshot().isActive());
		assertFalse(crSt.getActiveAsciiSelfLoopSnapshot().hasLineSelfLoop());
		crSt.setTarget('\r', crSt);
		DFAState.AsciiSelfLoopSnapshot crSnap = crSt.getActiveAsciiSelfLoopSnapshot();
		assertTrue(crSnap.crSelfLoop && !crSnap.lfSelfLoop && crSnap.hasLineSelfLoop());
		crSt.initStaticAsciiSelfLoop(1L << ' ', 0L, true);
		assertFalse(crSt.isAsciiSelfComplete());
		assertTrue(crSt.getActiveAsciiSelfLoopSnapshot().crSelfLoop);
	}

	@Test
	public void testFastSkipStartFlagsColdPreparedAndLineSelfLoopEdges() {
		// 1. DFAState fast-skip flags, EMPTY_FAST_EDGES, and DFA.initStaticFastSkipLo/addState propagation
		EmptyEdgeMap<DFAState> wideEmpty = new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		EmptyEdgeMap<DFAState> ctxEmpty = new EmptyEdgeMap<DFAState>(-1, 1);
		ATN dfaAtn = buildRichLexerAtn();
		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(dfaAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet cfgB = new ATNConfigSet();
		cfgB.add(ATNConfig.create(dfaAtn.ruleToStartState[1], 2, PredictionContext.EMPTY_FULL));
		DFAState stateA = new DFAState(wideEmpty, ctxEmpty, cfgA);
		assertFalse(stateA.isStaticLexerStart());
		stateA.markStaticLexerStart();
		stateA.markStaticLexerStart();
		assertTrue(stateA.isStaticLexerStart());
		assertNull(stateA.getLexerTarget(IntStream.EOF));
		assertNull(stateA.getLexerTarget('a'));
		assertNull(stateA.getLexerTarget(200));
		stateA.setTarget('a', null);

		DFAState stateB = new DFAState(wideEmpty, ctxEmpty, cfgB);
		stateA.setTarget('a', stateB);
		assertEquals(stateB, stateA.getLexerTarget('a'));
		assertNull(stateA.getLexerTarget('b'));
		stateA.setTarget('a', stateB);
		stateA.setTarget('b', null);

		DFA testDfa = new DFA(dfaAtn.modeToStartState.get(0), 0);
		testDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'));
		assertEquals((1L << ' ') | (1L << '\t'), testDfa.getFastSkipLo());
		assertEquals(stateB, testDfa.addState(stateB));
		assertEquals(stateB, testDfa.addState(new DFAState(wideEmpty, ctxEmpty, cfgB)));

		DFA zeroDfa = new DFA(dfaAtn.modeToStartState.get(0), 0);
		zeroDfa.initStaticFastSkipLo(0L);
		DFAState zState = new DFAState(wideEmpty, ctxEmpty, cfgA);
		zState.markStaticLexerStart();
		DFAState zDup = new DFAState(wideEmpty, ctxEmpty, cfgA);
		zDup.markStaticLexerStart();
		assertEquals(zState, zeroDfa.addState(zState));
		assertEquals(zState, zeroDfa.addState(zDup));

		testDfa.s0.set(stateA);
		testDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'));
		assertTrue(stateA.hasFastSkipSpaceTabOnly());
		assertFalse(stateA.hasFastSkipAny());
		assertEquals(stateA, testDfa.addState(stateA));
		DFAState dupStatic = new DFAState(wideEmpty, ctxEmpty, cfgA);
		dupStatic.markStaticLexerStart();
		assertEquals(stateA, testDfa.addState(dupStatic));

		testDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\r'));
		assertFalse(stateA.hasFastSkipSpaceTabOnly());
		assertTrue(stateA.hasFastSkipAny());
		testDfa.initStaticFastSkipLo(1L << ' ');
		assertTrue(stateA.hasFastSkipAny());
		testDfa.initStaticFastSkipLo(0L);
		assertFalse(stateA.hasFastSkipAny());

		assertNull(new DFAState(new EmptyEdgeMap<DFAState>(-1, 10), ctxEmpty, cfgA).getLexerTarget('a'));
		assertNull(stateA.getActiveAsciiSelfLoopSnapshot());
		stateA.initStaticAsciiSelfLoop(1L << 'a', 0L, false);
		assertNull(stateA.getActiveAsciiSelfLoopSnapshot());
		stateA.setTarget('a', stateA);
		assertNotNull(stateA.getActiveAsciiSelfLoopSnapshot());

		// 2. execString spaceTabOnly & fastSkipAny grammars (including '\t', non-ASCII, !isDefaultSkipEligible)
		IntervalSet idBmp = IntervalSet.of('a', 'z');
		idBmp.add('\u4e00', '\u9fff');
		AtnBuilder stB = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, setOf(' ', '\t'), 0);
		RuleStartState nlStart = stB.beginRule(2);
		BasicState nlOpt = stB.add(new BasicState(), nlStart.ruleIndex);
		BasicState nlCr = stB.add(new BasicState(), nlStart.ruleIndex);
		nlStart.addTransition(new EpsilonTransition(nlCr));
		nlStart.addTransition(new EpsilonTransition(nlOpt));
		nlCr.addTransition(new AtomTransition(nlOpt, '\r'));
		nlOpt.addTransition(new AtomTransition(nlStart.stopState, '\n'));
		ATN spaceTabAtn = stB.plus(3, idBmp).build();

		TestLexer stLex = new TestLexer(spaceTabAtn, CharStreams.fromString("  \ta \t  b \t\r\n  \t\u4e2d\t c  \t"));
		assertEquals("a", stLex.nextToken().getText());
		DFAState stDs0 = spaceTabAtn.modeToDFA[0].s0.get();
		assertTrue(stDs0.hasFastSkipSpaceTabOnly() && !stDs0.hasFastSkipAny());
		assertEquals("b", stLex.nextToken().getText());
		assertEquals("\r\n", stLex.nextToken().getText());
		assertEquals("\u4e2d", stLex.nextToken().getText());
		assertEquals("c", stLex.nextToken().getText());
		assertTypes(stLex, Token.EOF, Token.EOF);
		assertEquals("a", new TestLexer(spaceTabAtn, CharStreams.fromString("\t  a")) {
			@Override public void skip() { super.skip(); }
		}.nextToken().getText());

		ATN anySkipAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, setOf(' ', '\t', '\r', '\n'), 0)
			.atom(2, '!')
			.plus(3, idBmp)
			.build();
		TestLexer anyLex = new TestLexer(anySkipAtn, CharStreams.fromString("!\n  a \n!b\n\r\nc\n\u4e2d\n "));
		assertEquals("!", anyLex.nextToken().getText());
		assertTrue(anySkipAtn.modeToDFA[0].s0.get().hasFastSkipAny());
		Token aTok = anyLex.nextToken();
		assertEquals("a", aTok.getText());
		assertEquals(2, aTok.getLine());
		assertEquals(2, aTok.getCharPositionInLine());
		Token bangTok = anyLex.nextToken();
		assertEquals("!", bangTok.getText());
		assertEquals(3, bangTok.getLine());
		assertEquals(0, bangTok.getCharPositionInLine());
		assertEquals("b", anyLex.nextToken().getText());
		Token cTok = anyLex.nextToken();
		assertEquals("c", cTok.getText());
		assertEquals(5, cTok.getLine());
		assertEquals("\u4e2d", anyLex.nextToken().getText());
		assertTypes(anyLex, Token.EOF, Token.EOF);
		anyLex.setInputStream(CharStreams.fromString(""));
		assertEquals(Token.EOF, anyLex.nextToken().getType());
		assertEquals("a", new TestLexer(anySkipAtn, CharStreams.fromString(" a")) {
			@Override public void skip() { super.skip(); }
		}.nextToken().getText());

		// 3. Cold prepared, CodePointLexerRunner.match guards, non-accept EOF, line self-loops, isCleanTokenStart
		ATN flexAtn = buildFlexAtn();
		TestLexer skipEof = new TestLexer(flexAtn, CharStreams.fromString("x"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int act) {
				l.skip();
				l.setToken(new CommonToken(9, "skip-tok"));
			}
		}, null);
		skipEof._text = "dirty-before-cold";
		assertEquals(Token.EOF, skipEof.nextToken().getType());
		skipEof.setInputStream(CharStreams.fromString("x"));
		assertEquals(Token.EOF, skipEof.nextToken().getType());

		ATN matchAtn = buildFlexAtn();
		CodePointCharStream cs2 = bytesStream("aa");
		TestLexer mLex = new TestLexer(matchAtn, cs2);
		assertEquals(1, CodePointLexerRunner.match(mLex, cs2, mLex._interp, 0));
		mLex._mode = 1;
		assertEquals(1, CodePointLexerRunner.match(mLex, cs2, mLex._interp, 0));
		mLex._mode = 0;

		ATN nullStartAtn = buildFlexAtn();
		CodePointCharStream cs3 = bytesStream("a");
		TestLexer nsLex = new TestLexer(nullStartAtn, cs3);
		nsLex._interp.optimize_tail_calls = false;
		assertEquals(1, CodePointLexerRunner.match(nsLex, cs3, nsLex._interp, 0));
		assertEquals(1, CodePointLexerRunner.match(nsLex, bytesStream("a"), new ExplicitOptOutSim(nsLex, nullStartAtn), 0));

		ATN coldNullAtn = buildFlexAtn();
		TestLexer coldNullLex = new TestLexer(coldNullAtn, CharStreams.fromString("a"));
		coldNullLex._interp.optimize_tail_calls = false;
		assertEquals(1, coldNullLex.nextToken().getType());

		// Non-accept EOF state ('e' rule expects EOF 'z') on both String and byte[]
		ATN eofAtn = buildFlexAtn();
		assertEquals(Token.EOF, new TestLexer(eofAtn, CharStreams.fromString("e"), true).nextToken().getType());
		assertEquals(Token.EOF, new TestLexer(eofAtn, bytesStream("e"), true).nextToken().getType());

		// CR-only and LF-only line self-loops + execBuffered spaceTabSkipOnly + isCleanTokenStart dirty fields
		ATN crOnlyAtn = buildLineSelfLoopAtn(true, false, true);
		TestLexer crLex = new TestLexer(crOnlyAtn, CharStreams.fromString("aa\raa aa\naa"), true);
		assertTypes(crLex, 1, 1);
		crLex.setInputStream(CharStreams.fromString("aa\r\u00E9"));
		assertEquals(1, crLex.nextToken().getType());
		assertEquals(1, new TestLexer(crOnlyAtn, bytesStream("\t a")) {
			@Override public void skip() { super.skip(); }
		}.nextToken().getType());
		TestLexer bufSkip = new TestLexer(crOnlyAtn, bytesStream("a \ta"));
		assertTypes(bufSkip, 1, 1);

		ATN lfOnlyAtn = buildLineSelfLoopAtn(false, true, false);
		TestLexer lfLex = new TestLexer(lfOnlyAtn, bytesStream("aa\naa aa\raa"), true);
		assertTypes(lfLex, 1, 2, 1);
		DFAState lfDs0 = lfOnlyAtn.modeToDFA[0].s0.get();
		CodePointCharStream hidCs = bytesStream(" a");
		TestLexer dirtyLex = new TestLexer(lfOnlyAtn, hidCs);
		dirtyLex._tokenStartCharIndex = 99;
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hidCs, dirtyLex._interp, 0, lfDs0));
		hidCs.seek(0);
		dirtyLex._tokenStartCharIndex = 0;
		dirtyLex._channel = 2;
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hidCs, dirtyLex._interp, 0, lfDs0));
		hidCs.seek(0);
		dirtyLex._channel = Token.DEFAULT_CHANNEL;
		dirtyLex._text = "dirty";
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hidCs, dirtyLex._interp, 0, lfDs0));

		// Deterministic resolveHiddenMask (L224): hCh != keepChannel, hCh == keepChannel, and hCh < 0 (stale ds0 after clear)
		assertEquals(Lexer.HIDDEN, lfOnlyAtn.modeToDFA[0].getFastHiddenChannel());
		CodePointCharStream cleanCs = bytesStream(" a");
		TestLexer cleanLex = new TestLexer(lfOnlyAtn, cleanCs);
		cleanLex._tokenStartCharIndex = 0;
		assertEquals(1, CodePointLexerRunner.execBuffered(cleanLex, cleanCs, cleanLex._interp, Token.DEFAULT_CHANNEL, lfDs0));
		cleanCs.seek(0);
		cleanLex._tokenStartCharIndex = 0;
		cleanLex._channel = Token.DEFAULT_CHANNEL;
		assertEquals(2, CodePointLexerRunner.execBuffered(cleanLex, cleanCs, cleanLex._interp, Lexer.HIDDEN, lfDs0));
		lfOnlyAtn.modeToDFA[0].clear();
		assertEquals(-1, lfOnlyAtn.modeToDFA[0].getFastHiddenChannel());
		cleanCs.seek(0);
		cleanLex._tokenStartCharIndex = 0;
		cleanLex._channel = Token.DEFAULT_CHANNEL;
		assertEquals(1, CodePointLexerRunner.execBuffered(cleanLex, cleanCs, cleanLex._interp, Token.DEFAULT_CHANNEL, lfDs0));
	}

	private static ATN buildLineSelfLoopAtn(boolean includeCr, boolean includeLf, boolean spaceTabSkipOnly) {
		IntervalSet loopSet = IntervalSet.of('a');
		if (includeCr) loopSet.add('\r');
		if (includeLf) loopSet.add('\n');
		AtnBuilder b = new AtnBuilder().actions(
			spaceTabSkipOnly ? LexerSkipAction.INSTANCE : new LexerChannelAction(Lexer.HIDDEN));
		RuleStartState s0 = b.beginRule(1);
		BasicState ch = b.add(new BasicState(), 0);
		BasicState body = b.add(new BasicState(), 0);
		s0.addTransition(new AtomTransition(ch, 'a'));
		ch.addTransition(new EpsilonTransition(body));
		ch.addTransition(new EpsilonTransition(s0.stopState));
		body.addTransition(new org.antlr.v4.runtime.atn.SetTransition(ch, loopSet));
		b.plus(2, setOf(' ', '\t'), 0);
		return b.build();
	}

	private static void assertTypes(Lexer lex, int... expected) {
		for (int type : expected) {
			assertEquals(type, lex.nextToken().getType());
		}
	}
}
