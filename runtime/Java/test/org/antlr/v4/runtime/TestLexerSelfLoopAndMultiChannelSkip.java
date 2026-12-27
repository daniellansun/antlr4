/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.ExplicitOptOutSim;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.allFourStreams;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.lexAllFormatted;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.LexerTestSupport.snapshotTokens;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit and concurrency tests for multi-line {@code lfSelfLoop}, static acyclic
 * flags, lossless CRLF/bare-CR/multi-channel hidden fast-skip, static self-loop
 * proofs, maximal-munch rollback parity, and concurrent {@link DFA#clear()} races.
 */
public class TestLexerSelfLoopAndMultiChannelSkip {

	private static final int T_ID = 1;
	private static final int T_SEMI = 2;
	private static final int T_WS = 3;
	private static final int T_COMMENT = 4;
	private static final int T_KW = 5;

	private enum WsMode {
		SKIP_CRLF, SKIP_SPACE_TAB, SKIP_PAIRED_CRLF, HIDDEN_CRLF, HIDDEN_SPACE_TAB
	}

	static ATN buildChunk5Atn(WsMode wsMode) {
		LexerAction wsAct = (wsMode == WsMode.HIDDEN_CRLF || wsMode == WsMode.HIDDEN_SPACE_TAB)
			? new LexerChannelAction(Lexer.HIDDEN) : LexerSkipAction.INSTANCE;
		AtnBuilder b = new AtnBuilder().actions(wsAct, new LexerChannelAction(Lexer.HIDDEN))
			.literal(T_KW, "if")
			.plusRange(T_ID, 'a', 'z')
			.atom(T_SEMI, ';');

		if (wsMode == WsMode.SKIP_PAIRED_CRLF) {
			RuleStartState r3 = b.beginRule(T_WS);
			PlusBlockStartState blk = b.add(new PlusBlockStartState(), r3.ruleIndex);
			BlockEndState end = b.add(new BlockEndState(), r3.ruleIndex);
			PlusLoopbackState loop = b.add(new PlusLoopbackState(), r3.ruleIndex);
			BasicState act = b.add(new BasicState(), r3.ruleIndex);
			BasicState crMid = b.add(new BasicState(), r3.ruleIndex);
			blk.endState = end;
			blk.loopBackState = loop;
			b.atn.defineDecisionState(loop);
			r3.addTransition(new EpsilonTransition(blk));
			blk.addTransition(new SetTransition(end, setOf(' ', '\t')));
			blk.addTransition(new AtomTransition(crMid, '\r'));
			crMid.addTransition(new AtomTransition(end, '\n'));
			end.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			loop.addTransition(new EpsilonTransition(act));
			act.addTransition(new ActionTransition(r3.stopState, r3.ruleIndex, 0, false));
		}
		else {
			IntervalSet ws = (wsMode == WsMode.SKIP_SPACE_TAB || wsMode == WsMode.HIDDEN_SPACE_TAB)
				? setOf(' ', '\t') : setOf(' ', '\t', '\r', '\n');
			b.plus(T_WS, ws, 0);
		}
		// Rule 4: '/' '*' (~'*')* '*' '/' -> channel(HIDDEN)
		b.delimited(T_COMMENT, "/*", IntervalSet.of('*'), "*/", 1);
		return b.build(true);
	}

	private static ATN buildSelfLoopStrAtn() {
		return new AtnBuilder()
			.plusRange(1, 'a', 'z')
			.delimited(2, "\"", setOf('"', '\n'), "\"")
			.plus(3, setOf(' ', '\t'))
			.range(4, 0, Character.MAX_CODE_POINT)
			.build();
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testL1aMultiLineLfSelfLoopAndStaticAcyclicAcrossAllStreams() {
		ATN atn = buildChunk5Atn(WsMode.SKIP_CRLF);
		String input = "if /* line1\nline2\n\nline4 */ foo; /* tail\n";
		String ref = snapshotTokens(new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream(input), true)));
		for (CodePointCharStream cs : allFourStreams(input)) {
			assertEquals(ref, snapshotTokens(new CommonTokenStream(new TestLexer(atn, cs, true))));
		}
		DFAState s0 = atn.modeToDFA[0].s0.get();
		DFAState semi = s0.getLexerTarget(';');
		assertEquals(DFAState.ACCEPT_TERMINAL, semi.getAcceptKind());
		assertTrue(semi.isStaticAcyclic());
		assertNull(semi.getRunnerAsciiSelfLoopSnapshot());

		DFAState body = s0.getLexerTarget('/').getLexerTarget('*');
		assertTrue(body.getAsciiSelfLoopSnapshot().lfSelfLoop);
		assertNotNull(body.getRunnerAsciiSelfLoopSnapshot());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testS2L2LosslessCrlfBareCrAndMultiChannelHiddenFastSkip() {
		String[] inputs = {
			"   \t  if; foo;", "\r\n  \r\nfoo\rbar\r\r\n\n \t ;",
			"  \r\n/* c1\nc2 */  \t if /* c3 */;   \r\n", "  \r", "\r\n", " \t\u00A0foo;", "foo   \t"
		};
		for (WsMode wsMode : WsMode.values()) {
			ATN atn = buildChunk5Atn(wsMode);
			new TestLexer(atn, CharStreams.fromString("if;"), true).nextToken();
			DFA dfa = atn.modeToDFA[0];
			DFAState s0 = dfa.s0.get();
			if (wsMode == WsMode.SKIP_CRLF) {
				assertTrue(s0.hasFastSkipAny() && dfa.hasFastSkipCrSelfLoops() && !dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.SKIP_SPACE_TAB) {
				assertTrue(s0.hasFastSkipSpaceTabOnly() && dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.SKIP_PAIRED_CRLF) {
				assertTrue(s0.hasFastSkipAny() && !dfa.hasFastSkipCrSelfLoops() && !dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.HIDDEN_CRLF) {
				assertTrue(s0.hasFastHiddenAny() && dfa.getFastHiddenChannel() == Lexer.HIDDEN && dfa.hasFastHiddenCrSelfLoops());
			}
			else {
				assertTrue(s0.hasFastHiddenSpaceTabOnly() && dfa.getFastHiddenChannel() == Lexer.HIDDEN && dfa.isFastHiddenCrFree());
			}

			for (String src : inputs) {
				String refDef = snapshotTokens(new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream(src), true)));
				String refHid = snapshotTokens(new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream(src), true), Lexer.HIDDEN));
				for (CodePointCharStream cs : allFourStreams(src)) {
					assertEquals(refDef, snapshotTokens(new CommonTokenStream(new TestLexer(atn, cs, true))));
					cs.seek(0);
					CommonTokenStream disc = new CommonTokenStream(new TestLexer(atn, cs, true));
					disc.setDiscardOffChannelTokens(true);
					assertEquals(refDef, snapshotTokens(disc));
					cs.seek(0);
					CommonTokenStream fill = new CommonTokenStream(new TestLexer(atn, cs, true));
					fill.setDiscardOffChannelTokens(true);
					fill.fill();
					assertEquals(refDef, snapshotTokens(fill));
					cs.seek(0);
					CommonTokenStream keepHid = new CommonTokenStream(new TestLexer(atn, cs, true), Lexer.HIDDEN);
					keepHid.setDiscardOffChannelTokens(true);
					keepHid.fill();
					assertEquals(refHid, snapshotTokens(keepHid));
				}
			}
		}

		// Custom setChannel override disables hidden fast-skip and preserves side effects
		ATN hidAtn = buildChunk5Atn(WsMode.HIDDEN_CRLF);
		final int[] calls = new int[1];
		TestLexer customCh = new TestLexer(hidAtn, CharStreams.fromString("  \r\n/* c */ foo;"), true) {
			@Override public void setChannel(int ch) {
				calls[0]++;
				super.setChannel(ch);
			}
		};
		assertFalse(customCh.isDefaultChannelEligible());
		CommonTokenStream cts = new CommonTokenStream(customCh);
		cts.setDiscardOffChannelTokens(true);
		cts.fill();
		assertEquals(3, cts.size());
		assertTrue(calls[0] >= 3);

		TestLexer modeLex = new TestLexer(hidAtn, CharStreams.fromString("foo"), true);
		modeLex._mode = 99;
		assertEquals(T_ID, CodePointLexerRunner.match(modeLex, (CodePointCharStream) modeLex._input, modeLex._interp, 0));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testM3CompetingCrlfDualSkipHiddenPureLfAndConcurrentClearStress() throws Exception {
		// 1. WS([ \t]+ -> skip) competing with CRLF([ \t]+ '\r' '\n')
		AtnBuilder b1 = new AtnBuilder().actions(LexerSkipAction.INSTANCE).plus(1, setOf(' ', '\t'), 0);
		RuleStartState cr1 = b1.beginRule(2);
		PlusBlockStartState blk = b1.add(new PlusBlockStartState(), 1);
		BlockEndState end = b1.add(new BlockEndState(), 1);
		PlusLoopbackState loop = b1.add(new PlusLoopbackState(), 1);
		BasicState crExit = b1.add(new BasicState(), 1);
		BasicState crMid = b1.add(new BasicState(), 1);
		blk.endState = end;
		blk.loopBackState = loop;
		b1.atn.defineDecisionState(loop);
		cr1.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new SetTransition(end, setOf(' ', '\t')));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(crExit));
		crExit.addTransition(new AtomTransition(crMid, '\r'));
		crMid.addTransition(new AtomTransition(cr1.stopState, '\n'));
		ATN crlfComp = b1.range(3, 'a', 'z').build(true);

		String s1 = "   \r\na   b";
		String ref1 = snapshotTokens(new CommonTokenStream(new TestLexer(crlfComp, new ANTLRInputStream(s1), true)));
		for (CodePointCharStream cs : allFourStreams(s1)) {
			assertEquals(ref1, snapshotTokens(new CommonTokenStream(new TestLexer(crlfComp, cs, true))));
		}
		assertFalse(crlfComp.modeToDFA[0].isFastSkipCrFree());
		assertFalse(crlfComp.modeToDFA[0].hasFastSkipCrSelfLoops());

		// 2. WS([ \t\r]+ -> skip) competing with WIN_NL('\r' '\n')
		ATN winNl = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, setOf(' ', '\t', '\r'), 0)
			.literal(2, "\r\n")
			.range(3, 'a', 'z')
			.build(true);
		for (String s2 : new String[] { "\r\na", "  \r\na" }) {
			String ref2 = snapshotTokens(new CommonTokenStream(new TestLexer(winNl, new ANTLRInputStream(s2), true)));
			for (CodePointCharStream cs : allFourStreams(s2)) {
				assertEquals(ref2, snapshotTokens(new CommonTokenStream(new TestLexer(winNl, cs, true))));
			}
		}
		assertFalse(winNl.modeToDFA[0].hasFastSkipCrSelfLoops());

		// 3. Simultaneous skip([ \t]+) + hidden('\f'+) + pure-LF('\n'+)
		ATN dualAtn = new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN))
			.plus(1, setOf(' ', '\t'), 0)
			.plus(2, IntervalSet.of('\f'), 1)
			.plus(3, IntervalSet.of('\n'))
			.range(4, 'a', 'z')
			.build(true);
		String s3 = "\f\f a \t\f\f\n\n b";
		String ref3 = snapshotTokens(new CommonTokenStream(new TestLexer(dualAtn, new ANTLRInputStream(s3), true)));
		for (CodePointCharStream cs : allFourStreams(s3)) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(dualAtn, cs, true));
			cts.setDiscardOffChannelTokens(true);
			cts.fill();
			assertEquals(ref3, snapshotTokens(cts));
		}
		DFAState dualS0 = dualAtn.modeToDFA[0].s0.get();
		assertTrue(dualS0.hasFastSkipSpaceTabOnly() && dualS0.hasFastHiddenAny());
		DFAState nlState = dualS0.getLexerTarget('\n');
		assertTrue(nlState.isStaticAcyclic() && nlState.getAsciiSelfLoopSnapshot().lfSelfLoop);

		// 4. 4-thread concurrent DFA.clear() + CodePointLexerRunner race stress test
		final ATN raceAtn = buildChunk5Atn(WsMode.HIDDEN_CRLF);
		final String raceInput = "  \r\n/* block\ncomment */  if   foo;  \r\n  bar; ";
		final String expected = snapshotTokens(new CommonTokenStream(new TestLexer(raceAtn, new ANTLRInputStream(raceInput), true)));
		final AtomicReference<Throwable> failRef = new AtomicReference<Throwable>();
		Thread[] threads = new Thread[4];
		for (int ti = 0; ti < threads.length; ti++) {
			final int tid = ti;
			threads[ti] = new Thread(new Runnable() {
				@Override public void run() {
					try {
						for (int iter = 0; iter < 150 && failRef.get() == null; iter++) {
							if (tid == 0 && (iter % 15 == 0)) {
								raceAtn.modeToDFA[0].clear();
							}
							CodePointCharStream cs = (iter % 2 == 0) ? CharStreams.fromString(raceInput) : bytesStream(raceInput);
							CommonTokenStream cts = new CommonTokenStream(new TestLexer(raceAtn, cs, true));
							cts.setDiscardOffChannelTokens((iter & 1) == 0);
							String actual = snapshotTokens(cts);
							if (!expected.equals(actual)) {
								failRef.compareAndSet(null, new AssertionError("Mismatch: " + actual));
								return;
							}
						}
					}
					catch (Throwable t) {
						failRef.compareAndSet(null, t);
					}
				}
			});
			threads[ti].start();
		}
		for (Thread th : threads) {
			th.join(15000);
			assertFalse("Worker timed out", th.isAlive());
		}
		if (failRef.get() != null) {
			throw new AssertionError("Concurrent DFA.clear race failure", failRef.get());
		}
	}

	@Test
	public void testStaticSelfLoopParityDeadHorizonRollbackRecoverAndLfSkip() {
		// 1. Multi-width stream parity + supplementary/unpaired surrogate + DFA fastSkipLo & sparse/dense edge maps
		ATN strAtn = buildSelfLoopStrAtn();
		String src = "hello \"world\" \t abc";
		List<String> expected = null;
		for (CodePointCharStream cs : allFourStreams(src)) {
			CommonTokenStream ts = new CommonTokenStream(new TestLexer(strAtn, cs));
			ts.fill();
			List<String> actual = new ArrayList<String>();
			for (Token t : ts.getTokens()) {
				actual.add(t.getType() + ":" + t.getText());
			}
			if (expected == null) {
				expected = actual;
				assertEquals(Arrays.asList("1:hello", "3: ", "2:\"world\"", "3: \t ", "1:abc", "-1:<EOF>"), expected);
			}
			else {
				assertEquals(expected, actual);
			}
		}
		CharStream emoji = CharStreams.fromString("ab\uD83D\uDE00cd");
		assertEquals(5, emoji.size());
		assertEquals(0x1F600, emoji.LA(3));
		CharStream unpaired = CharStreams.fromString("a\uD800b");
		assertEquals(3, unpaired.size());
		assertEquals(0xD800, unpaired.LA(2));

		// DFA.fastSkipLo lifecycle & DFAState sparse->dense & static proof unseal checks
		DFA dfa = strAtn.modeToDFA[0];
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'));
		assertTrue((dfa.getFastSkipLo() & (1L << ' ')) != 0L);
		assertEquals(0L, dfa.getFastSkipLo() & (1L << '\n'));
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\n'), dfa.getFastSkipLoWithLf());
		dfa.clear();
		assertEquals(0L, dfa.getFastSkipLo());
		assertEquals(0L, dfa.getFastSkipLoWithLf());

		EmptyEdgeMap<DFAState> empty = new EmptyEdgeMap<DFAState>(-1, 64);
		DFAState targetA = new DFAState(empty, empty, new ATNConfigSet());
		DFAState sparse = new DFAState(empty, empty, new ATNConfigSet());
		assertNull(sparse.getTarget(1));
		sparse.setTarget(10, targetA);
		assertSame(targetA, sparse.getTarget(10));
		assertNull(sparse.getTarget(11));
		sparse.setTarget(20, targetA);
		assertSame(targetA, sparse.getTarget(20));
		for (int i = 0; i < 32; i++) {
			sparse.setTarget(i, targetA);
		}
		assertSame(targetA, sparse.getTarget(15));

		DFAState lexSt = new DFAState(new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT), empty, new ATNConfigSet());
		lexSt.setAcceptState(new AcceptStateInfo(1, null));
		lexSt.initStaticAsciiSelfLoop(0L, (1L << ('a' - 64)) | (1L << ('b' - 64)), true);
		assertFalse(lexSt.hasAsciiSelfLoop());
		assertTrue(lexSt.isAsciiSelfComplete());
		assertFalse(lexSt.isSealedAsciiExit('a'));
		assertTrue(lexSt.isSealedAsciiExit(' '));
		assertTrue(lexSt.isSealedAsciiExit(IntStream.EOF));
		assertFalse(lexSt.isSealedAsciiExit(0x100));
		lexSt.setTarget('a', lexSt);
		assertEquals(1L << ('a' - 64), lexSt.getAsciiSelfLoopHi());
		DFAState unproven = new DFAState(new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT), empty, new ATNConfigSet());
		unproven.setAcceptState(new AcceptStateInfo(1, null));
		unproven.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), true);
		unproven.setTarget('z', unproven);
		assertFalse(unproven.isAsciiSelfComplete());
		lexSt.setTarget('c', targetA);
		assertFalse(lexSt.isAsciiSelfComplete());

		// 2. Verbatim long unclosed string rollback keeps maximal-munch exact & fastStringReady == true
		StringBuilder sb = new StringBuilder(1600);
		for (int i = 0; i < 60; i++) {
			sb.append("\"aaaaaaaaaa");
		}
		sb.append('"');
		for (int i = 0; i < 400; i++) {
			sb.append('a');
		}
		TestLexer rbLex = new TestLexer(strAtn, CharStreams.fromString(sb.toString()));
		CommonTokenStream rbTs = new CommonTokenStream(rbLex);
		rbTs.fill();
		List<Token> toks = rbTs.getTokens();
		assertEquals(63, toks.size());
		assertEquals(2, toks.get(0).getType());
		assertEquals(4, toks.get(60).getType());
		assertEquals("\"", toks.get(60).getText());
		assertEquals(400, toks.get(61).getText().length());
		assertEquals(Token.EOF, toks.get(62).getType());
		assertTrue(rbLex.getInterpreter().isFastStringReady());
		assertFalse(rbLex.getInterpreter().hasDeadHorizonState());
		assertEquals(0, rbLex.getInterpreter().getDeadHorizonMaxEnd());

		// 3. Accepting self-loop failed extension matches unguarded oracle & recordDeadHorizon is no-op
		ATN accAtn = buildAcceptingSelfLoopAtn();
		StringBuilder chain = new StringBuilder(220);
		for (int i = 0; i < 40; i++) chain.append("aaaa.");
		StringBuilder longFail = new StringBuilder("a.");
		for (int i = 0; i < 120; i++) longFail.append('b');

		for (String sample : new String[] { chain.toString(), longFail.toString() }) {
			final int[] steps = new int[1];
			final CharStream back = CharStreams.fromString(sample);
			CharStream counting = new CharStream() {
				@Override public String getText(Interval i) { return back.getText(i); }
				@Override public void consume() {
					steps[0]++;
					back.consume();
				}
				@Override public int LA(int i) { return back.LA(i); }
				@Override public int mark() { return back.mark(); }
				@Override public void release(int m) { back.release(m); }
				@Override public int index() { return back.index(); }
				@Override public void seek(int i) { back.seek(i); }
				@Override public int size() { return back.size(); }
				@Override public String getSourceName() { return back.getSourceName(); }
			};
			ATN refAtn = buildAcceptingSelfLoopAtn();
			TestLexer unguarded = new TestLexer(refAtn, counting);
			unguarded.setInterpreter(new ExplicitOptOutSim(unguarded, refAtn));
			List<String> exp = lexAllFormatted(unguarded);
			assertTrue(steps[0] > sample.length());

			for (CodePointCharStream cs : allFourStreams(sample)) {
				TestLexer fast = new TestLexer(accAtn, cs);
				assertEquals(exp, lexAllFormatted(fast));
				LexerATNSimulator fi = fast.getInterpreter();
				assertTrue(fi.isFastStringReady());
				assertFalse(fi.isDeadHorizon(cs, 0, 1, 5));
				fi.recordDeadHorizon(cs, 0, 1, 0, 200);
				assertTrue(fi.isFastStringReady());
				assertFalse(fi.hasDeadHorizonState());
				assertEquals(0, fi.getDeadHorizonMaxEnd());
			}
		}
		DFAState idSt = accAtn.modeToDFA[0].s0.get().getLexerTarget('a');
		assertTrue(idSt.isAcceptState() && idSt.getPrediction() == 1 && idSt.hasAsciiSelfLoop());

		// 4. No-accept long failure recover offsets match unguarded oracle
		ATN strOnlyFast = new AtnBuilder().delimited(1, "\"", setOf('"', '\n'), "\"").build();
		ATN strOnlyRef = new AtnBuilder().delimited(1, "\"", setOf('"', '\n'), "\"").build();
		StringBuilder unclosed = new StringBuilder(220);
		for (int g = 0; g < 2; g++) {
			unclosed.append('"');
			for (int i = 0; i < 90; i++) unclosed.append('a');
			unclosed.append('\n');
		}
		unclosed.append("\"ok\"");
		String unclosedSrc = unclosed.toString();

		final List<String> refErrs = new ArrayList<String>();
		final List<String> refRecs = new ArrayList<String>();
		TestLexer refLex = new TestLexer(strOnlyRef, CharStreams.fromString(unclosedSrc), true) {
			@Override public void recover(LexerNoViableAltException e) {
				refRecs.add(e.getStartIndex() + "@" + _input.index());
				super.recover(e);
			}
		};
		refLex.setInterpreter(new ExplicitOptOutSim(refLex, strOnlyRef));
		refLex.addErrorListener(new ANTLRErrorListener<Integer>() {
			@Override public <T extends Integer> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String m, RecognitionException e) {
				refErrs.add(l + ":" + c + ":" + m);
			}
		});
		List<String> refToks = lexAllFormatted(refLex);
		assertTrue(refErrs.size() >= 2 && refErrs.size() == refRecs.size());

		for (CodePointCharStream cs : new CodePointCharStream[] { CharStreams.fromString(unclosedSrc), bytesStream(unclosedSrc) }) {
			final List<String> fastErrs = new ArrayList<String>();
			final List<String> fastRecs = new ArrayList<String>();
			TestLexer fastLex = new TestLexer(strOnlyFast, cs, true) {
				@Override public void recover(LexerNoViableAltException e) {
					fastRecs.add(e.getStartIndex() + "@" + _input.index());
					super.recover(e);
				}
			};
			fastLex.addErrorListener(new ANTLRErrorListener<Integer>() {
				@Override public <T extends Integer> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String m, RecognitionException e) {
					fastErrs.add(l + ":" + c + ":" + m);
				}
			});
			assertEquals(refToks, lexAllFormatted(fastLex));
			assertEquals(refErrs, fastErrs);
			assertEquals(refRecs, fastRecs);
			assertTrue(fastLex.getInterpreter().isFastStringReady());
		}

		// 5. LF-inclusive skip pre-scan and exact line/column tracking
		ATN lfSkipAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plusRange(1, 'a', 'z')
			.plus(2, setOf(' ', '\t', '\n'), 0)
			.set(3, setOf('\r', '\u00E9', ';'))
			.build();
		String lfSample = "\n   ab\n\t cd  ;ef\n  \r\ngh\n  \u00E9 \n   ";
		List<String> expLf = lexAllFormatted(new TestLexer(lfSkipAtn, chars16Stream(lfSample)));
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\n'), lfSkipAtn.modeToDFA[0].getFastSkipLoWithLf());
		assertEquals(0L, lfSkipAtn.modeToDFA[0].getFastSkipLo() & (1L << '\n'));
		TestLexer strLfLex = new TestLexer(lfSkipAtn, CharStreams.fromString(lfSample));
		assertEquals(expLf, lexAllFormatted(strLfLex));
		Token eofTok = strLfLex.nextToken();
		assertEquals(Token.EOF, eofTok.getType());
		assertEquals(7, eofTok.getLine());
		assertEquals(3, eofTok.getCharPositionInLine());
	}

	private static ATN buildAcceptingSelfLoopAtn() {
		AtnBuilder b = new AtnBuilder().plusRange(1, 'a', 'z');
		// Rule 1: [a-z]+ ('.' [a-z]+)+ '!'
		RuleStartState s = b.beginRule(2);
		BasicState id1 = b.add(new BasicState(), 1);
		BasicState dot = b.add(new BasicState(), 1);
		BasicState id2 = b.add(new BasicState(), 1);
		s.addTransition(new RangeTransition(id1, 'a', 'z'));
		id1.addTransition(new RangeTransition(id1, 'a', 'z'));
		id1.addTransition(new AtomTransition(dot, '.'));
		dot.addTransition(new RangeTransition(id2, 'a', 'z'));
		id2.addTransition(new RangeTransition(id2, 'a', 'z'));
		id2.addTransition(new AtomTransition(dot, '.'));
		id2.addTransition(new AtomTransition(s.stopState, '!'));
		return b.atom(3, '.').build();
	}
}
