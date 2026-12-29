/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.atn.LexerPredEdgeTable.PredNode;
import org.antlr.v4.runtime.atn.LexerPredEdgeTable.PredTrace;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.LexerPredEdgeTable.resolveFast;
import static org.antlr.v4.runtime.atn.LexerPredEdgeTable.resolveFastStartState;
import static org.antlr.v4.runtime.atn.TestLexerATNSimulator.cs;
import static org.antlr.v4.runtime.atn.TestLexerATNSimulator.freeze;
import static org.antlr.v4.runtime.atn.TestOpenTablesAndScratchPool.runPool;
import static org.junit.Assert.*;

/**
 * Consolidated unit tests for {@link LexerAction} implementations,
 * {@link LexerActionExecutor} compiled fast modes and offset/hash contracts,
 * and {@link LexerPredEdgeTable} / {@link PredTrace} bounded caching,
 * decision trees, and concurrency.
 */
public class TestLexerActionsAndPredEdges {

	private static LexerActionExecutor exec(LexerAction... actions) {
		return new LexerActionExecutor(actions);
	}

	private static DFAState dfaState(DFA dfa, ATNConfigSet cfgs, int num) {
		DFAState s = new DFAState(dfa, cfgs);
		s.stateNumber = num;
		return s;
	}

	private static DFAState dfaState(DFA dfa, int num) {
		return dfaState(dfa, new ATNConfigSet().clone(true), num);
	}

	private static void assertActionContract(LexerAction a, LexerAction equal, LexerAction diff,
			Object otherType, LexerActionType kind, boolean posDep, String strPart) {
		assertTrue(a.getActionType() == kind && a.isPositionDependent() == posDep
			&& (strPart == null || a.toString().contains(strPart))
			&& a.hashCode() == equal.hashCode() && a.equals(a) && a.equals(equal));
		assertTrue(!a.equals(diff) && !a.equals(null) && !a.equals(otherType));
	}

	@Test
	public void lexerActionTypesEqualityHashCodeAndDirectExecution() {
		assertTrue(LexerActionType.values().length >= 8
			&& LexerActionType.valueOf("CHANNEL") == LexerActionType.CHANNEL
			&& LexerActionType.valueOf("TYPE") == LexerActionType.TYPE);

		assertActionContract(LexerSkipAction.INSTANCE, LexerSkipAction.INSTANCE,
			LexerMoreAction.INSTANCE, "other", LexerActionType.SKIP, false, "skip");
		assertActionContract(LexerMoreAction.INSTANCE, LexerMoreAction.INSTANCE,
			LexerSkipAction.INSTANCE, "other", LexerActionType.MORE, false, "more");
		assertActionContract(LexerPopModeAction.INSTANCE, LexerPopModeAction.INSTANCE,
			LexerSkipAction.INSTANCE, "other", LexerActionType.POP_MODE, false, "popMode");

		LexerTypeAction type = new LexerTypeAction(5);
		LexerChannelAction ch = new LexerChannelAction(2);
		LexerModeAction mode = new LexerModeAction(1);
		LexerPushModeAction push = new LexerPushModeAction(3);
		LexerCustomAction custom = new LexerCustomAction(1, 2);
		LexerIndexedCustomAction indexed = new LexerIndexedCustomAction(4, custom);
		assertTrue(type.getType() == 5 && ch.getChannel() == 2 && mode.getMode() == 1 && push.getMode() == 3
			&& custom.getRuleIndex() == 1 && custom.getActionIndex() == 2
			&& indexed.getOffset() == 4 && indexed.getAction() == custom);
		assertActionContract(type, new LexerTypeAction(5), new LexerTypeAction(6),
			new LexerChannelAction(5), LexerActionType.TYPE, false, "5");
		assertActionContract(ch, new LexerChannelAction(2), new LexerChannelAction(3),
			new LexerTypeAction(2), LexerActionType.CHANNEL, false, "2");
		assertActionContract(mode, new LexerModeAction(1), new LexerModeAction(2),
			"mode", LexerActionType.MODE, false, "1");
		assertActionContract(push, new LexerPushModeAction(3), new LexerPushModeAction(4),
			"push", LexerActionType.PUSH_MODE, false, "3");
		assertActionContract(custom, new LexerCustomAction(1, 2), new LexerCustomAction(1, 3),
			"custom", LexerActionType.CUSTOM, true, null);
		assertActionContract(indexed, new LexerIndexedCustomAction(4, custom),
			new LexerIndexedCustomAction(5, custom), custom, LexerActionType.CUSTOM, true, null);
		assertTrue(!indexed.equals("other") && !indexed.equals(new LexerIndexedCustomAction(4, new LexerCustomAction(9, 9))));

		LexerInterpreter lexer = createLexer(buildLexerMatchA(), "a");
		LexerAction[] stateActions = {
			new LexerTypeAction(1), new LexerChannelAction(2), new LexerPushModeAction(0),
			LexerPopModeAction.INSTANCE, new LexerModeAction(0),
		};
		for (LexerAction a : stateActions) {
			a.execute(lexer);
		}
		assertTrue(lexer.getType() == 1 && lexer.getChannel() == 2 && lexer._mode == 0);
		for (LexerAction a : new LexerAction[] { LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE, new LexerCustomAction(0, 0), indexed }) {
			a.execute(lexer);
		}
	}

	@Test
	public void lexerActionExecutorFastModesSeekFixOffsetAndHashCollision() throws Exception {
		final List<String> log = new ArrayList<String>();
		StubRecognizers.StubLexer lexer = StubRecognizers.stubLexer(
			buildLexerMatchA(), cs("abcdef"), new String[] { "R" }, null);
		lexer.actionFn = (ctx, r, a) -> {
			log.add("act:" + r + ":" + a + "@" + lexer.getInputStream().index());
			if (a == 10) {
				lexer.getInputStream().seek(1);
			}
		};
		CharStream input = lexer.getInputStream();
		input.seek(4);

		LexerActionExecutor empty = exec();
		assertTrue(empty.getLexerActions().length == 0 && !empty.isSingleSkip() && empty.fixOffsetBeforeMatch(2) == empty
			&& empty.equals(exec()) && !empty.equals(null) && !empty.equals("x"));
		empty.execute(lexer, input, 0);

		LexerActionExecutor singleSkip = exec(LexerSkipAction.INSTANCE);
		assertTrue(singleSkip.isSingleSkip() && singleSkip.fixOffsetBeforeMatch(1) == singleSkip);
		singleSkip.execute(lexer, input, 0);
		assertEquals(Lexer.SKIP, lexer.getType());

		LexerActionExecutor singleMore = exec(LexerMoreAction.INSTANCE);
		assertFalse(singleMore.isSingleSkip());
		singleMore.execute(lexer, input, 0);
		assertEquals(Lexer.MORE, lexer.getType());

		exec(new LexerTypeAction(42)).execute(lexer, input, 0);
		exec(new LexerChannelAction(7)).execute(lexer, input, 0);
		exec(new LexerPushModeAction(2)).execute(lexer, input, 0);
		assertTrue(lexer.getType() == 42 && lexer.getChannel() == 7 && lexer._mode == 2);
		exec(new LexerModeAction(3)).execute(lexer, input, 0);
		assertEquals(3, lexer._mode);
		exec(LexerPopModeAction.INSTANCE).execute(lexer, input, 0);
		assertEquals(Lexer.DEFAULT_MODE, lexer._mode);

		runLogged(lexer, input, log, exec(new LexerCustomAction(1, 5)), "act:1:5@4");
		runLogged(lexer, input, log, exec(new LexerCustomAction(2, 6), LexerSkipAction.INSTANCE), "act:2:6@4");
		assertEquals(Lexer.SKIP, lexer.getType());
		runLogged(lexer, input, log, exec(new LexerCustomAction(2, 7), new LexerPushModeAction(5)), "act:2:7@4");
		assertEquals(5, lexer._mode);
		lexer.popMode();
		runLogged(lexer, input, log, exec(new LexerCustomAction(2, 8), new LexerTypeAction(77)), "act:2:8@4");
		assertEquals(77, lexer.getType());

		LexerActionExecutor multi = exec(new LexerTypeAction(11), new LexerChannelAction(2), LexerMoreAction.INSTANCE);
		assertFalse(multi.isSingleSkip());
		multi.execute(lexer, input, 0);
		assertTrue(lexer.getType() == Lexer.MORE && lexer.getChannel() == 2);
		exec(new LexerTypeAction(9), LexerSkipAction.INSTANCE).execute(lexer, input, 0);
		assertEquals(Lexer.SKIP, lexer.getType());
		exec(new LexerPushModeAction(4), new LexerModeAction(8), LexerPopModeAction.INSTANCE).execute(lexer, input, 0);
		assertEquals(Lexer.DEFAULT_MODE, lexer._mode);

		input.seek(4);
		runLogged(lexer, input, log, exec(new LexerTypeAction(33), new LexerCustomAction(0, 11)), "act:0:11@4");
		assertEquals(33, lexer.getType());

		input.seek(4);
		LexerActionExecutor twoCustom = exec(new LexerCustomAction(0, 10), new LexerCustomAction(0, 20), new LexerTypeAction(99));
		runLogged(lexer, input, log, twoCustom, "act:0:10@4", "act:0:20@4");
		assertEquals(99, lexer.getType());

		LexerActionExecutor indexed = twoCustom.fixOffsetBeforeMatch(2);
		assertSame(indexed, indexed.fixOffsetBeforeMatch(3));
		for (int pos : new int[] { 4, 2 }) {
			input.seek(pos);
			runLogged(lexer, input, log, indexed, "act:0:10@2", "act:0:20@2");
			assertEquals(pos, input.index());
		}

		LexerCustomAction raw = new LexerCustomAction(0, 7);
		LexerActionExecutor fixedSkip = exec(raw, LexerSkipAction.INSTANCE).fixOffsetBeforeMatch(3);
		assertTrue(((LexerIndexedCustomAction) fixedSkip.getLexerActions()[0]).getOffset() == 3
			&& fixedSkip.fixOffsetBeforeMatch(9) == fixedSkip);
		LexerActionExecutor mixed = exec(new LexerIndexedCustomAction(1, raw), raw).fixOffsetBeforeMatch(5);
		assertEquals(5, ((LexerIndexedCustomAction) mixed.getLexerActions()[1]).getOffset());

		final boolean[] ran = new boolean[1];
		exec(new LexerAction() {
			@Override public LexerActionType getActionType() { return LexerActionType.CUSTOM; }
			@Override public boolean isPositionDependent() { return true; }
			@Override public void execute(Lexer l) { ran[0] = true; }
		}).execute(lexer, input, 0);
		assertTrue(ran[0]);

		LexerActionExecutor app1 = LexerActionExecutor.append(null, LexerSkipAction.INSTANCE);
		assertTrue(app1.isSingleSkip() && singleSkip.equals(app1) && singleSkip.hashCode() == app1.hashCode());
		LexerActionExecutor app2 = LexerActionExecutor.append(app1, LexerMoreAction.INSTANCE);
		assertTrue(app2.equals(LexerActionExecutor.append(app1, LexerMoreAction.INSTANCE))
			&& app2.hashCode() == LexerActionExecutor.append(app1, LexerMoreAction.INSTANCE).hashCode()
			&& singleSkip.equals(singleSkip) && !singleSkip.equals(app2) && !singleSkip.equals("not-an-executor"));

		LexerActionExecutor sameOffset = exec(new LexerIndexedCustomAction(0, new LexerChannelAction(1)));
		input.seek(0);
		sameOffset.execute(lexer, input, 0);
		input.seek(3);
		sameOffset.execute(lexer, input, 0);
		assertEquals(sameOffset, exec(new LexerIndexedCustomAction(0, new LexerChannelAction(1))));

		LexerActionExecutor other = exec(LexerSkipAction.INSTANCE);
		Field hash = LexerActionExecutor.class.getDeclaredField("hashCode");
		hash.setAccessible(true);
		hash.setInt(other, sameOffset.hashCode());
		assertTrue(sameOffset.hashCode() == other.hashCode() && !sameOffset.equals(other));
	}

	private static void runLogged(Lexer lexer, CharStream input, List<String> log,
			LexerActionExecutor executor, String... expected) {
		log.clear();
		executor.execute(lexer, input, 0);
		assertEquals(Arrays.asList(expected), log);
	}

	@Test
	public void lexerPredEdgeTableDecisionTreesNonAsciiCapAndConcurrency() throws Exception {
		ATN atn = buildLexerMatchA();
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = dfaState(dfa, 0), tTrue = dfaState(dfa, 1), tFalse = dfaState(dfa, 2), tDeep = dfaState(dfa, 3);

		assertTrue(atn.getLexerPredEdgeTable(0, s0) == null && atn.getLexerPredEdgeTable(-1, s0) == null);
		LexerPredEdgeTable table = atn.getOrCreateLexerPredEdgeTable(0, s0);
		assertTrue(table == atn.getOrCreateLexerPredEdgeTable(0, s0) && table == atn.getLexerPredEdgeTable(0, s0));
		DFAState otherS0 = new DFAState(dfa, new ATNConfigSet());
		assertNull(atn.getLexerPredEdgeTable(0, otherS0));
		assertSame(atn.getOrCreateLexerPredEdgeTable(0, otherS0), atn.getLexerPredEdgeTable(0, otherS0));
		table = atn.getOrCreateLexerPredEdgeTable(0, s0);

		// Defensive ASCII & non-ASCII guard rejections
		assertTrue(table.getRoot(-1, 'a') == null && table.getRoot(0, -1) == null
			&& table.getRoot(0, 128) == null && table.getRoot(100, 'a') == null);
		int overMax = LexerPredEdgeTable.MAX_PRED_DEPTH + 1;
		int[] r0 = { 0 };
		boolean[] t1 = { true }, f1 = { false };
		for (int[] g : new int[][] { { -1, 'a', 1 }, { 0, 'a', 0 }, { 0, 'a', overMax }, { 0, 128, 1 }, { 0, -1, 1 } }) {
			table.put(g[0], g[1], new int[g[2]], new int[g[2]], new boolean[g[2]], g[2], tTrue);
		}
		assertNull(table.getRoot(0, 'a'));

		assertTrue(table.getNonAsciiRoot(-1, 0x00E9) == null && table.getNonAsciiRoot(0, 'a') == null
			&& table.getNonAsciiRoot(0, 0x10000) == null);
		for (int[] g : new int[][] { { -1, 0x0100, 1 }, { 0, 'a', 1 }, { 0, 0x10000, 1 }, { 0, 0x0100, 0 }, { 0, 0x0100, overMax } }) {
			table.putNonAscii(g[0], g[1], new int[g[2]], new int[g[2]], new boolean[g[2]], g[2], tTrue);
		}
		assertNull(table.getNonAsciiRoot(0, 0x0100));

		// Single-depth, multi-depth (2 & 3), leaf-first conflict, prefix-share descent, row growth > 16
		table.put(0, '/', new int[] { 1 }, new int[] { 2 }, t1, 1, tTrue);
		table.put(0, '/', new int[] { 1 }, new int[] { 2 }, f1, 1, tFalse);
		table.put(0, '+', new int[] { 1 }, new int[] { 3 }, f1, 1, tFalse);
		assertTrue(table.getRoot(0, '/').onTrue == tTrue && table.getRoot(0, '/').onFalse == tFalse
			&& table.getRoot(0, '+').onFalse == tFalse);

		int[] r2 = { 0, 0 }, p2 = { 0, 1 }, r3 = { 0, 0, 0 }, p3 = { 0, 1, 2 };
		table.put(0, 'x', r0, r0, t1, 1, tTrue);
		table.put(0, 'x', r2, p2, new boolean[] { true, false }, 2, tFalse);
		table.put(0, 'y', r3, p3, new boolean[] { true, true, true }, 3, tTrue);
		table.put(0, 'y', r3, p3, new boolean[] { true, true, false }, 3, tFalse);
		assertTrue(table.getRoot(0, 'x') != null && table.getRoot(0, 'y') != null);

		int[] r123 = { 1, 2, 3 }, p012 = { 0, 1, 2 }, r12 = { 1, 2 }, p01 = { 0, 1 };
		table.put(25, '\'', r123, p012, new boolean[] { true, false, true }, 3, tDeep);
		table.put(25, '\'', r12, p01, new boolean[] { true, true }, 2, tTrue);
		table.put(25, '\'', r123, p012, new boolean[] { true, false, false }, 3, tFalse);
		table.put(25, '\'', new int[] { 1 }, r0, f1, 1, ATNSimulator.ERROR);
		table.put(25, '\'', new int[] { 99 }, r0, t1, 1, tTrue);
		table.put(25, '\'', r12, p01, new boolean[] { false, true }, 2, tTrue);
		table.put(25, '\'', r123, p012, new boolean[] { true, false, true }, 3, tFalse);
		PredNode n0 = table.getRoot(25, '\''), n1 = (PredNode) n0.onTrue, n2 = (PredNode) n1.onFalse;
		assertTrue(n0.onFalse == ATNSimulator.ERROR && n1.onTrue == tTrue && n2.onTrue == tDeep && n2.onFalse == tFalse);

		LexerPredEdgeTable chain = new LexerPredEdgeTable(s0);
		boolean[][] tf2 = { { true, true }, { true, false }, { false, true }, { false, false } };
		DFAState[] tgts = { tTrue, tFalse, tTrue, tFalse };
		for (int i = 0; i < 4; i++) {
			chain.put(0, 'a', r2, p2, tf2[i], 2, tgts[i]);
		}
		chain.put(0, 'z', p01, p01, tf2[0], 2, tTrue);
		chain.put(0, 'z', p01, p01, tf2[2], 2, tFalse);
		chain.put(0, 'y', p01, p01, tf2[3], 2, tTrue);
		chain.put(0, 'y', p01, p01, tf2[1], 2, tFalse);
		assertTrue(((PredNode) chain.getRoot(0, 'z').onTrue).onTrue == tTrue
			&& ((PredNode) chain.getRoot(0, 'z').onFalse).onTrue == tFalse
			&& ((PredNode) chain.getRoot(0, 'y').onTrue).onFalse == tFalse
			&& ((PredNode) chain.getRoot(0, 'y').onFalse).onFalse == tTrue);

		table.putNonAscii(0, 0x03BC, new int[] { 1 }, r0, t1, 1, tTrue);
		table.putNonAscii(0, 0x03BC, new int[] { 1 }, r0, f1, 1, tFalse);
		assertTrue(table.getNonAsciiRoot(0, 0x03BC).onTrue == tTrue && table.getNonAsciiRoot(0, 0x03BC).onFalse == tFalse);
		for (int i = 0; i < LexerPredEdgeTable.MAX_NON_ASCII_ENTRIES + 50; i++) {
			table.putNonAscii(1, 0x0400 + i, r0, r0, t1, 1, tTrue);
		}
		assertTrue(table.getNonAsciiRoot(1, 0x0400) != null
			&& table.getNonAsciiRoot(1, 0x0400 + LexerPredEdgeTable.MAX_NON_ASCII_ENTRIES + 10) == null);

		assertSame(atn.getOrCreateLexerPredEdgeTable(3, s0), atn.getLexerPredEdgeTable(3, s0));
		final CyclicBarrier barrier = new CyclicBarrier(4);
		final AtomicInteger nextId = new AtomicInteger();
		runPool(4, () -> {
			int tid = nextId.getAndIncrement();
			barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
			for (int i = 0; i < 100; i++) {
				LexerPredEdgeTable tbl = atn.getOrCreateLexerPredEdgeTable(0, s0);
				tbl.put(tid * 8 + (i & 7), 'a' + (i & 15), r0, r0, new boolean[] { (i & 1) == 0 }, 1, tTrue);
				tbl.getRoot(tid * 8 + (i & 7), 'a' + (i & 15));
			}
			return null;
		});
		atn.clearDFA();
		assertNull(atn.getLexerPredEdgeTable(0, s0));
	}

	@Test
	public void predTraceReplayMismatchResolveFastAndNonFastStartState() {
		AtnBuilder b = AtnBuilder.lexer(2);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState prev = b.basic(0);
		eps(ts, r0);
		atom(r0, prev, 'p');
		for (int i = 0; i < LexerPredEdgeTable.MAX_PRED_DEPTH + 2; i++) {
			BasicState next = b.basic(0);
			pred(prev, next, 0, i, false);
			prev = next;
		}
		eps(prev, r0.stopState);

		RuleStartState r1 = b.lexerRule(1, 2);
		BasicState r1m = b.basic(1), r1p = b.basic(1);
		eps(ts, r1);
		atom(r1, r1m, '/');
		pred(r1m, r1p, 1, 0, false);
		eps(r1p, r1.stopState);
		ATN atn = b.build();

		final boolean[] allowSlash = { true };
		StubRecognizers.StubLexer lex = StubRecognizers.stubLexer(atn, cs("p//"), new String[] { "P", "S" }, null);
		lex.sempredFn = (ctx, ruleIndex, predIndex) -> ruleIndex != 1 || allowSlash[0];
		lex.removeErrorListeners();

		assertTrue(lex.nextToken().getType() == 1 && lex.nextToken().getType() == 2 && lex.nextToken().getType() == 2);
		allowSlash[0] = false;
		lex.setInputStream(cs("/"));
		assertEquals(Token.EOF, lex.nextToken().getType());

		LexerATNSimulator sim = lex.getInterpreter();
		DFA dfa = atn.modeToDFA[0];
		DFAState ds0 = dfa.s0.get();
		assertSame(ATNSimulator.ERROR, resolveFast(sim, cs("\u00e9"), ds0, ds0, '\u00e9'));
		assertNotNull(resolveFast(sim, cs("/"), ds0, dfaState(dfa, ds0.configs, -1), '/'));
		sim.optimize_tail_calls = false;
		assertNotNull(resolveFast(sim, cs("/"), ds0, ds0, '/'));
		assertNull(resolveFastStartState(sim, cs("/"), 0));
		sim.optimize_tail_calls = true;

		atn.clearDFA();
		lex.setInputStream(cs("/"));
		allowSlash[0] = true;
		assertEquals(2, lex.nextToken().getType());
		DFAState freshDs0 = atn.modeToDFA[0].s0.get();
		LexerPredEdgeTable tbl = atn.getOrCreateLexerPredEdgeTable(0, freshDs0);
		tbl.put(8, '/', new int[] { 1, 1 }, new int[] { 0, 1 }, new boolean[] { true, true }, 2, freshDs0);
		assertSame(freshDs0, resolveFast(sim, cs("/"), freshDs0, dfaState(atn.modeToDFA[0], freshDs0.configs, 8), '/'));
		tbl.put(7, '/', new int[] { 99 }, new int[] { 99 }, new boolean[] { false }, 1, ATNSimulator.ERROR);
		assertNotNull(resolveFast(sim, cs("/"), freshDs0, dfaState(atn.modeToDFA[0], freshDs0.configs, 7), '/'));

		LexerATNSimulator noRecogSim = new LexerATNSimulator(atn);
		assertNotNull(resolveFast(noRecogSim, cs("/"), freshDs0, freshDs0, '/'));
		assertNull(resolveFastStartState(noRecogSim, cs("/"), 0));

		PredTrace pt = new PredTrace();
		pt.ensureBuffers();
		pt.captureActive = true;
		pt.recordAbort = false;
		assertTrue(pt.evaluateOrReplay(sim, cs("/"), 0, 0, false));
		assertTrue(replay(pt, sim, 1, 99) && pt.recordAbort);
		assertTrue(replay(pt, sim, 2, 0));

		ATN simpleAtn = freeze(buildLexerMatchA());
		StubRecognizers.StubLexer nonFastLex = StubRecognizers.stubLexer(simpleAtn, cs("a"), new String[] { "A" }, null);
		LexerATNSimulator nonFastSim = new LexerATNSimulator(nonFastLex, simpleAtn) {
			@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return null; }
		};
		nonFastLex.setInterpreter(nonFastSim);
		assertFalse(nonFastSim.isFastDFAEligible());
		DFAState staticS0 = nonFastSim.resolveFastStartState(nonFastLex.getInputStream(), Lexer.DEFAULT_MODE);
		assertTrue(staticS0 != null && staticS0.isStaticLexerStart()
			&& nonFastSim.match(nonFastLex.getInputStream(), Lexer.DEFAULT_MODE) == 1);
	}

	private static boolean replay(PredTrace pt, LexerATNSimulator sim, int replayLen, int predIdx) {
		ReflectTestSupport.setField(pt, "replayLen", Integer.valueOf(replayLen));
		ReflectTestSupport.setField(pt, "step", Integer.valueOf(0));
		return pt.evaluateOrReplay(sim, cs("/"), 0, predIdx, false);
	}
}
