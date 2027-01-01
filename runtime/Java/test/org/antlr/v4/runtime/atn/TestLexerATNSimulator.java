/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.StringReader;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.*;
import static org.antlr.v4.runtime.atn.TestOpenTablesAndScratchPool.expectThrows;
import static org.antlr.v4.runtime.atn.TestOpenTablesAndScratchPool.runPool;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link LexerATNSimulator} hot paths, CR/LF line and
 * column tracking, reach-buffer retention, {@link LexerStaticFastPathAnalyzer},
 * {@link LexerAcyclicRuleAnalyzer}, deep cyclic closures, and concurrent
 * start-state CAS races.
 */
public class TestLexerATNSimulator {

	private static final class CustomNonEpsilonTransition extends Transition {
		private final int ch;
		CustomNonEpsilonTransition(ATNState target, int ch) {
			super(target);
			this.ch = ch;
		}
		@Override public int getSerializationType() { return 99; }
		@Override public boolean matches(int s, int min, int max) { return s == ch; }
	}

	private static final class CustomEpsilonTransition extends Transition {
		CustomEpsilonTransition(ATNState target) { super(target); }
		@Override public int getSerializationType() { return 98; }
		@Override public boolean isEpsilon() { return true; }
		@Override public boolean matches(int s, int min, int max) { return false; }
	}

	private static final class FastDfaOverrideSubSim extends LexerATNSimulator {
		FastDfaOverrideSubSim(ATN atn) { super(atn); }
		@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return FastDfaOverrideSubSim.class; }
	}

	static CharStream cs(String text) {
		return CharStreams.fromString(text);
	}

	private static ATNConfig cfg(ATNState s, int alt) {
		return ATNConfig.create(s, alt, EMPTY_FULL);
	}

	static ATN freeze(ATN atn) {
		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.clearDFA();
		return atn;
	}

	private static RuleStartState singleRule(AtnBuilder b, int tokType) {
		RuleStartState r = b.lexerRule(0, tokType);
		eps(b.mode("DEFAULT_MODE"), r);
		return r;
	}

	private static ATN buildTinyLexerAtn() {
		AtnBuilder b = AtnBuilder.lexer();
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState a = b.lexerRule(0, 1), br = b.lexerRule(1, 2);
		BasicState aMid = b.basic(0), bMid = b.basic(1);
		eps(ts, a);
		atom(a, aMid, 'a');
		eps(aMid, a.stopState);
		eps(ts, br);
		atom(br, bMid, 'b');
		eps(bMid, br.stopState);
		ATN atn = b.build();
		atn.lexerActions = null;
		return atn;
	}

	private static ATN buildSelfLoopLexer() {
		java.io.PrintStream origErr = muteErr();
		try {
			AtnBuilder b = AtnBuilder.lexer();
			TokensStartState ts = b.mode("DEFAULT_MODE");
			RuleStartState id = b.lexerRule(0, 1), ws = b.lexerRule(1, 2);
			BasicState idMid = b.basic(0), wsMid = b.basic(1);
			eps(ts, id);
			range(id, idMid, 'a', 'z');
			range(idMid, idMid, 'a', 'z');
			eps(idMid, id.stopState);
			eps(ts, ws);
			set(ws, wsMid, ' ', '\r', '\n');
			set(wsMid, wsMid, ' ', '\r', '\n');
			eps(wsMid, ws.stopState);
			return b.build();
		}
		finally {
			System.setErr(origErr);
		}
	}

	private static void checkConsume(LexerATNSimulator sim, String text, boolean unbuf, int[][] steps) {
		sim.reset();
		CharStream in = unbuf ? new UnbufferedCharStream(new StringReader(text), 1) : cs(text);
		for (int[] st : steps) {
			if (st[0] < 0) {
				sim.consume(in);
			}
			else {
				sim.consume(in, st[0]);
			}
			assertTrue(sim.getLine() == st[1] && sim.getCharPositionInLine() == st[2] && in.index() == st[3]);
		}
	}

	private static void checkSelfLoop(LexerATNSimulator sim, String text, int[][] matches) {
		sim.reset();
		CharStream in = cs(text);
		for (int[] m : matches) {
			assertTrue(sim.match(in, Lexer.DEFAULT_MODE) == m[0]
				&& sim.getLine() == m[1] && sim.getCharPositionInLine() == m[2] && in.index() == m[3]);
		}
	}

	@Test
	public void consumeAndSelfLoopLineColumnTrackingWithCrAndCrLf() {
		LexerATNSimulator sim = new LexerATNSimulator(buildTinyLexerAtn());
		checkConsume(sim, "\nab", false, new int[][] { { '\n', 2, 0, 1 }, { -1, 2, 1, 2 } });
		checkConsume(sim, "\rx", false, new int[][] { { '\r', 2, 0, 1 }, { -1, 2, 1, 2 } });
		checkConsume(sim, "\r", false, new int[][] { { '\r', 2, 0, 1 } });
		checkConsume(sim, "\r\r", false, new int[][] { { '\r', 2, 0, 1 }, { -1, 3, 0, 2 } });
		checkConsume(sim, "a\rb", false, new int[][] { { -1, 1, 1, 1 }, { '\r', 2, 0, 2 }, { -1, 2, 1, 3 } });
		checkConsume(sim, "\rx", true, new int[][] { { '\r', 2, 0, 1 } });
		checkConsume(sim, "\r", true, new int[][] { { '\r', 2, 0, 1 } });
		checkConsume(sim, "\r\n", false, new int[][] { { '\r', 1, 1, 1 }, { '\n', 2, 0, 2 } });
		checkConsume(sim, "\r\n\r", false, new int[][] { { -1, 1, 1, 1 }, { -1, 2, 0, 2 }, { '\r', 3, 0, 3 } });
		checkConsume(sim, "\n\r", false, new int[][] { { '\n', 2, 0, 1 }, { '\r', 3, 0, 2 } });
		checkConsume(sim, "\r\n", true, new int[][] { { '\r', 1, 1, 1 }, { '\n', 2, 0, 2 } });

		LexerATNSimulator loopSim = new LexerATNSimulator(buildSelfLoopLexer());
		for (int pass = 0; pass < 2; pass++) {
			checkSelfLoop(loopSim, "abcd", new int[][] { { 1, 1, 4, 4 } });
			checkSelfLoop(loopSim, "ab\ncd", new int[][] { { 1, 1, 2, 2 }, { 2, 2, 0, 3 }, { 1, 2, 2, 5 } });
			checkSelfLoop(loopSim, " \n ", new int[][] { { 2, 2, 1, 3 } });
			checkSelfLoop(loopSim, "a", new int[][] { { 1, 1, 1, 1 } });
			checkSelfLoop(loopSim, "\rx", new int[][] { { 2, 2, 0, 1 }, { 1, 2, 1, 2 } });
			checkSelfLoop(loopSim, "\r", new int[][] { { 2, 2, 0, 1 } });
			checkSelfLoop(loopSim, "\r\r", new int[][] { { 2, 3, 0, 2 } });
			checkSelfLoop(loopSim, "\r\nx", new int[][] { { 2, 2, 0, 2 }, { 1, 2, 1, 3 } });
		}

		Object[][][] tokCases = {
			{ { "\rx" }, { 2, "\r", 1, 0 }, { 1, "x", 2, 0 }, { Token.EOF, null, 2, 1 } },
			{ { "\r\nx" }, { 2, "\r\n", 1, 0 }, { 1, "x", 2, 0 }, { Token.EOF, null, 2, 1 } },
			{ { "\r" }, { 2, "\r", 1, 0 }, { Token.EOF, null, 2, 0 } },
			{ { "\r\r" }, { 2, "\r\r", 1, 0 }, { Token.EOF, null, 3, 0 } },
		};
		for (Object[][] tc : tokCases) {
			LexerInterpreter li = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
				Arrays.asList("ID", "WS"), null, Collections.singletonList("DEFAULT_MODE"),
				buildSelfLoopLexer(), cs((String) tc[0][0]));
			for (int i = 1; i < tc.length; i++) {
				Token t = li.nextToken();
				assertTrue(t.getType() == (Integer) tc[i][0]
					&& (tc[i][1] == null || tc[i][1].equals(t.getText()))
					&& t.getLine() == (Integer) tc[i][2] && t.getCharPositionInLine() == (Integer) tc[i][3]);
			}
		}
	}

	@Test
	public void reachRetentionEpsilonTargetsActionsTailCallsAndDeepCycles() throws Exception {
		ATN tiny = buildTinyLexerAtn();
		LexerATNSimulator sim = new LexerATNSimulator(tiny);
		assertNull(sim.retainedReachBuffer());
		assertEquals(1, sim.match(cs("a"), Lexer.DEFAULT_MODE));
		ATNConfigSet firstReach = sim.retainedReachBuffer();
		assertTrue(firstReach != null && firstReach.isEmpty());
		assertEquals(2, sim.match(cs("b"), Lexer.DEFAULT_MODE));
		assertSame(firstReach, sim.retainedReachBuffer());
		assertSame(ATNSimulator.ERROR, sim.computeTargetState(cs("z"), sim.getDFA(0).s0.get(), 'z'));
		assertTrue(sim.retainedReachBuffer().isEmpty());

		ATNConfigSet ret1 = sim.obtainRetainedReach(4);
		sim.releaseRetainedReach();
		assertSame(ret1, sim.obtainRetainedReach(4));
		sim.releaseRetainedReach();
		assertTrue(ATNConfigSet.scratchCapacity(0) == 16 && ATNConfigSet.scratchCapacity(1) == 16
			&& ATNConfigSet.scratchCapacity(16) == 32 && ATNConfigSet.scratchCapacity(32) == 64);

		ATN matchA = buildLexerMatchA();
		assertEquals(1, new FastDfaOverrideSubSim(matchA).match(cs("a"), 0));
		matchA.clearDFA();
		assertEquals(1, new LexerATNSimulator(matchA) {
			@Override protected void accept(CharStream in, LexerActionExecutor ex, int s, int i, int l, int p) {
				super.accept(in, ex, s, i, l, p);
			}
		}.match(cs("a"), 0));
		assertEquals("", invokeStatic(LexerATNSimulator.class, "packageName", new Class<?>[] { Class.class }, int[].class));

		DFAState p = new DFAState(matchA.modeToDFA[0], new ATNConfigSet().clone(true));
		ATNConfigSet mutQ = new ATNConfigSet();
		mutQ.add(new ATNConfig(matchA.ruleToStartState[0], 1, EMPTY_LOCAL));
		LexerATNSimulator mSim = new LexerATNSimulator(matchA);
		DFAState dfaQ = mSim.addDFAEdge(p, 'a', mutQ);
		assertNotNull(dfaQ);
		mSim.mode = -1;
		mSim.addDFAEdge(p, 'b', dfaQ);
		mSim.mode = 99;
		mSim.addDFAEdge(p, 'c', dfaQ);
		mSim.mode = 0;

		ATNState aMid = tiny.ruleToStartState[0].transition(0).target;
		ATNConfig cfg = cfg(aMid, 1);
		ATNConfigSet ord = new OrderedATNConfigSet(4);
		assertEquals(tiny.ruleToStopState[0], sim.getEpsilonTarget(cs(""), cfg, aMid.transition(0), ord, false, false).getState());
		assertNull(sim.getEpsilonTarget(cs(""), cfg, new AtomTransition(aMid, 'x'), ord, false, false));
		assertEquals(aMid, sim.getEpsilonTarget(cs(""), cfg, new AtomTransition(aMid, -1), ord, false, true).getState());

		AtnBuilder empB = AtnBuilder.lexer();
		RuleStartState empR = singleRule(empB, 1);
		eps(empR, empR.stopState);
		assertEquals(1, new LexerATNSimulator(empB.build()).match(cs(""), 0));

		AtnBuilder eofB = AtnBuilder.lexer();
		RuleStartState eofR = singleRule(eofB, 1);
		BasicState eofMid = eofB.basic(0);
		atom(eofR, eofMid, CharStream.EOF);
		eps(eofMid, eofR.stopState);
		wild(eofMid, eofB.basic(0));
		assertEquals(1, new LexerATNSimulator(eofB.build()).match(cs(""), 0));

		AtnBuilder actB = AtnBuilder.lexer().lexerActions(new LexerCustomAction(0, 1));
		RuleStartState actR = singleRule(actB, 4);
		BasicState actMid = actB.basic(0), actAfter = actB.basic(0), actPre = actB.basic(0);
		atom(actR, actMid, 'a');
		action(actMid, actAfter, 0, 0, false);
		atom(actAfter, actPre, 'b');
		eps(actPre, actR.stopState);
		assertEquals(4, new LexerATNSimulator(actB.build()).match(cs("ab"), 0));

		AtnBuilder paB = AtnBuilder.lexer(127).lexerActions(new LexerCustomAction(0, 0));
		RuleStartState paR = singleRule(paB, 1);
		BasicState paA = paB.basic(0), paP = paB.basic(0), paAct = paB.basic(0);
		atom(paR, paA, 'a');
		pred(paA, paP, 0, 0, false);
		action(paP, paAct, 0, 0, false);
		atom(paAct, paR.stopState, 'b');
		LexerInterpreter predLex = new LexerInterpreter("PredAct",
			new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" }),
			Collections.singletonList("A"), Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN"),
			Collections.singletonList("DEFAULT_MODE"), paB.build(), cs("ab")) {
			@Override public boolean sempred(RuleContext ctx, int r, int pIdx) { return true; }
			@Override public void action(RuleContext ctx, int r, int aIdx) { }
		};
		assertEquals(1, predLex.nextToken().getType());

		AtnBuilder tailB = AtnBuilder.lexer().lexerActions(new LexerCustomAction(1, 0));
		RuleStartState outer = singleRule(tailB, 7), mid = tailB.lexerRule(1, 0), inner = tailB.lexerRule(2, 0);
		BasicState outerAfter = tailB.basic(0), afterAct = tailB.basic(1), innerPre = tailB.basic(2);
		call(outer, mid, 0, outerAfter);
		eps(outerAfter, outer.stopState);
		action(mid, afterAct, 1, 0, false);
		call(afterAct, inner, 0, mid.stopState).optimizedTailCall = true;
		atom(inner, innerPre, 'a');
		eps(innerPre, inner.stopState);
		assertEquals(7, new LexerATNSimulator(tailB.build()).match(cs("a"), 0));

		AtnBuilder ngB = AtnBuilder.lexer(127);
		RuleStartState ngR0 = singleRule(ngB, 1), ngFrag = ngB.lexerRule(1, 0);
		StarLoopEntryState loop = ngB.starLoop(0);
		loop.nonGreedy = true;
		StarBlockStartState blk = (StarBlockStartState) loop.transition(0).target;
		ngB.atn.defineDecisionState(blk);
		BasicState chAny = ngB.basic(0), callFrag = ngB.basic(0);
		atom(ngR0, loop, '"');
		eps(blk, chAny);
		atom(chAny, blk.endState, 'x');
		atom(loop.transition(1).target, callFrag, '"');
		RuleTransition fragRt = call(callFrag, ngFrag, 0, ngR0.stopState);
		fragRt.tailCall = true;
		fragRt.optimizedTailCall = true;
		atom(ngFrag, ngFrag.stopState, '!');
		ATN ngAtn = ngB.build();
		LexerATNSimulator ngSim = new LexerATNSimulator(ngAtn);
		assertEquals(1, ngSim.match(cs("\"xx\"!"), 0));
		ngAtn.clearDFA();
		ngSim.optimize_tail_calls = false;
		assertEquals(1, ngSim.match(cs("\"x\"!"), 0));
		ngSim.optimize_tail_calls = true;

		// RuleStopState splitting ArrayPredictionContext + anonymous hookless subclass -> hasNoHookOverrides true
		ATN splitAtn = new ATN(ATNType.LEXER, 1);
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		BasicState follow = new BasicState();
		follow.ruleIndex = 0;
		splitAtn.addState(stop);
		splitAtn.addState(follow);
		splitAtn.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		splitAtn.ruleToStopState = new RuleStopState[] { stop };
		splitAtn.lexerActions = new LexerAction[0];
		PredictionContext arrCtx = new ArrayPredictionContext(
			new PredictionContext[] { EMPTY_FULL, EMPTY_FULL },
			new int[] { follow.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		ATNConfigSet stopCfgs = new ATNConfigSet();
		LexerATNSimulator subNoOverrides = new LexerATNSimulator(splitAtn) { };
		assertTrue(subNoOverrides.closure(cs(""), ATNConfig.create(stop, 1, arrCtx), stopCfgs, false, false, false)
			|| stopCfgs.size() >= 1);

		// Deep 75-state epsilon cycle (> 64 depth) using LexerClosureBusyMap + reset()
		AtnBuilder cycB = AtnBuilder.lexer(2);
		RuleStartState cycR = singleRule(cycB, 1);
		ATNState prev = cycR, loopEntry = null;
		for (int i = 0; i < 75; i++) {
			BasicState next = cycB.basic(0);
			eps(prev, next);
			if (i == 66) {
				loopEntry = next;
			}
			prev = next;
		}
		eps(prev, loopEntry);
		atom(prev, cycR.stopState, 'a');
		LexerATNSimulator cycSim = new LexerATNSimulator(cycB.build());
		assertEquals(1, cycSim.match(cs("a"), 0));
		cycSim.reset();
		assertTrue(cycSim.match(cs("a"), 0) == 1 && cycSim.match(cs(""), 0) == Token.EOF);
	}

	@Test
	public void staticStartFastSkipAndHiddenChannelBranches() {
		AtnBuilder b1 = AtnBuilder.lexer(1);
		RuleStartState r0 = singleRule(b1, 1);
		atom(r0, r0.stopState, 'a');
		LexerATNSimulator sim1 = new LexerATNSimulator(freeze(b1.buildRaw()));
		if (LexerATNSimulator.class.desiredAssertionStatus()) {
			expectThrows(AssertionError.class, () -> sim1.addStaticStartDFAState(
				ordOf(ATNConfig.create(r0, 1, EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)))));
		}
		assertSame(sim1.addStaticStartDFAState(ordOf()), sim1.addStaticStartDFAState(ordOf()));
		assertTrue(sim1.addStaticStartDFAState(ordOf(cfg(r0.stopState, 1))).isAcceptState());
		OrderedATNConfigSet clearedSem = ordOf(ATNConfig.create(r0, 1, EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		clearedSem.clearExplicitSemanticContext();
		assertNotNull(sim1.addStaticStartDFAState(clearedSem));
		for (LexerAction act : new LexerAction[] { LexerSkipAction.INSTANCE, new LexerCustomAction(0, 0) }) {
			assertNotNull(sim1.addStaticStartDFAState(ordOf(ATNConfig.create(
				r0, 1, EMPTY_FULL, SemanticContext.NONE, new LexerActionExecutor(new LexerAction[] { act })))));
		}

		// computeStaticFastSkipLo probe & rejection scenarios
		AtnBuilder b2 = AtnBuilder.lexer(3).lexerActions(LexerSkipAction.INSTANCE);
		TokensStartState ts2 = b2.mode("DEFAULT_MODE");
		RuleStartState p0 = b2.lexerRule(0, 1), p1 = b2.lexerRule(1, 2), p2 = b2.lexerRule(2, 3);
		BasicState pMid = b2.basic(0), tMid = b2.basic(1), fLoop = b2.basic(2);
		eps(ts2, p0);
		atom(p0, pMid, ' ');
		pred(pMid, p0.stopState, 0, 0, false);
		eps(ts2, p1);
		atom(p1, tMid, '\t');
		atom(tMid, p1.stopState, 'x');
		IntervalSet faSet = IntervalSet.of('\f');
		faSet.add('A');
		eps(ts2, p2);
		set(p2, fLoop, faSet);
		set(fLoop, fLoop, faSet);
		action(fLoop, p2.stopState, 2, 0, false);
		assertEquals(0L, analyzeFastSkip(b2, p0, p1, p2).getFastSkipLo());

		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { '\t' }, null).getFastSkipLo());
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\f'), buildSkip(new int[] { ' ', '\t', '\f' }, null, null).getFastSkipLo());
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ', '\t' }, (b, r1, l0) -> {
			BasicState m = b.basic(1);
			atom(r1, m, '\t');
			atom(m, r1.stopState, 'x');
		}).getFastSkipLo());
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ', '\t' }, (b, r1, l0) -> {
			BasicState m = b.basic(1);
			atom(r1, m, '\t');
			pred(m, r1.stopState, 1, 0, false);
		}).getFastSkipLo());
		DFA dfaSp = buildSkip(new int[] { ' ' }, null, null);
		assertTrue(dfaSp.getFastSkipLo() == (1L << ' ') && dfaSp.getFastSkipLoWithLf() == (1L << ' '));
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ' }, (b, r1, l0) -> {
			BasicState np = b.basic(0);
			atom(l0, np, '\n');
			pred(np, l0, 0, 0, false);
		}).getFastSkipLo());
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ' }, (b, r1, l0) -> {
			BasicState nr = b.basic(1);
			atom(r1, nr, ' ');
			atom(nr, nr, ' ');
			atom(nr, r1.stopState, '\n');
		}).getFastSkipLo());
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ', '\n' }, (b, r1, l0) -> {
			BasicState ps = b.basic(1);
			atom(r1, ps, '\n');
			pred(ps, r1.stopState, 1, 0, false);
		}).getFastSkipLo());
		assertEquals(0L, buildSkip(new int[] { ' ' }, new int[] { ' ', '\n' }, (b, r1, l0) -> atom(r1, r1.stopState, '\n')).getFastSkipLo());
		DFA dfaCrlf = buildSkip(new int[] { ' ', '\t', '\r', '\n' }, null, null);
		assertTrue(dfaCrlf.getFastSkipLo() == ((1L << ' ') | (1L << '\t'))
			&& dfaCrlf.getFastSkipLoWithLf() == ((1L << ' ') | (1L << '\t') | (1L << '\n')));
	}

	private interface SkipExtender {
		void extend(AtnBuilder b, RuleStartState r1, BasicState r0Loop);
	}

	private static OrderedATNConfigSet ordOf(ATNConfig... cfgs) {
		OrderedATNConfigSet s = new OrderedATNConfigSet();
		for (ATNConfig c : cfgs) {
			s.add(c);
		}
		return s;
	}

	private static void wireChars(ATNState from, ATNState to, int[] chars) {
		if (chars.length == 1) {
			atom(from, to, chars[0]);
		}
		else {
			set(from, to, chars);
		}
	}

	private static DFA buildSkip(int[] first, int[] loopChars, SkipExtender ext) {
		AtnBuilder b = AtnBuilder.lexer(ext != null ? 2 : 1).lexerActions(LexerSkipAction.INSTANCE);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState loop = b.basic(0);
		eps(ts, r0);
		wireChars(r0, loop, first);
		wireChars(loop, loop, loopChars != null ? loopChars : first);
		action(loop, r0.stopState, 0, 0, false);
		if (ext == null) {
			return analyzeFastSkip(b, r0);
		}
		RuleStartState r1 = b.lexerRule(1, 2);
		eps(ts, r1);
		ext.extend(b, r1, loop);
		return analyzeFastSkip(b, r0, r1);
	}

	private static DFA analyzeFastSkip(AtnBuilder b, RuleStartState... rules) {
		ATN atn = freeze(b.buildRaw());
		OrderedATNConfigSet s = new OrderedATNConfigSet();
		for (int i = 0; i < rules.length; i++) {
			s.add(cfg(rules[i], i + 1));
		}
		new LexerATNSimulator(atn).addStaticStartDFAState(s);
		return atn.modeToDFA[0];
	}

	private static DFAState addDfaOf(LexerATNSimulator sim, ATNState st, PredictionContext ctx) {
		DFAState d = sim.addDFAState(ordOf(ATNConfig.create(st, 1, ctx)));
		assertNotNull(d);
		return d;
	}

	@Test
	public void staticAsciiSelfLoopSignaturesClosureNoPredAndAcyclicAnalyzer() throws Exception {
		AtnBuilder fanB = AtnBuilder.lexer(1);
		RuleStartState fStart = singleRule(fanB, 1);
		for (int c = 0; c < 65; c++) {
			atom(fStart, fStart.stopState, c);
		}
		assertFalse(addDfaOf(new LexerATNSimulator(freeze(fanB.buildRaw())), fStart, EMPTY_FULL).isAsciiSelfComplete());

		AtnBuilder leafB = AtnBuilder.lexer(1);
		RuleStartState lStart = singleRule(leafB, 1);
		BasicState leafSelf = leafB.basic(0), leafNext = leafB.basic(0);
		atom(leafSelf, leafSelf, 'a');
		atom(leafNext, lStart.stopState, 'b');
		atom(lStart, leafNext, 'c');
		LexerATNSimulator leafSim = new LexerATNSimulator(freeze(leafB.buildRaw()));
		assertTrue(leafSelf.pureLeaf && leafNext.pureLeaf);
		addDfaOf(leafSim, leafSelf, EMPTY_FULL);
		addDfaOf(leafSim, lStart, EMPTY_FULL);
		OrderedATNConfigSet many = new OrderedATNConfigSet();
		for (int alt = 1; alt <= 9; alt++) {
			many.add(cfg(lStart, alt));
		}
		assertNotNull(leafSim.addDFAState(many));

		AtnBuilder eofB = AtnBuilder.lexer(1);
		RuleStartState es = singleRule(eofB, 1);
		BasicState eLoop = eofB.basic(0);
		atom(eLoop, eLoop, 'a');
		atom(eLoop, es.stopState, IntStream.EOF);
		eps(eLoop, es.stopState);
		assertFalse(new LexerATNSimulator(freeze(eofB.buildRaw()))
			.addDFAState(ordOf(cfg(eLoop, 1), cfg(es.stopState, 1))).isAsciiSelfComplete());

		AtnBuilder sigB = AtnBuilder.lexer(1);
		singleRule(sigB, 1);
		BasicState sigState = sigB.basic(0);
		IntervalSet span = IntervalSet.of(-1, 200);
		span.add(300, 310);
		range(sigState, sigState, -1, 200);
		set(sigState, sigState, new IntervalSet());
		set(sigState, sigState, span);
		notSet(sigState, sigState, new IntervalSet());
		notSet(sigState, sigState, span);
		wild(sigState, sigState);
		sigState.addTransition(new CustomNonEpsilonTransition(sigState, 'x'));
		addDfaOf(new LexerATNSimulator(sigB.build()), sigState, EMPTY_FULL);

		// staticClosureNoPred control-flow branches (Cases A-F)
		AtnBuilder cB = AtnBuilder.lexer(3).lexerActions(LexerSkipAction.INSTANCE);
		TokensStartState cTs = cB.mode("DEFAULT_MODE");
		RuleStartState r0 = cB.lexerRule(0, 1), r1 = cB.lexerRule(1, 2), r2 = cB.lexerRule(2, 3);
		eps(cTs, r0);
		eps(cTs, r1);
		eps(cTs, r2);
		BasicState epsCycle = cB.basic(0), toEpsCycle = cB.basic(0);
		atom(toEpsCycle, epsCycle, 'a');
		eps(epsCycle, epsCycle);
		BasicState fAcc = cB.basic(0), fNoAcc = cB.basic(0), fPred = cB.basic(0), fragAct = cB.basic(2);
		eps(fAcc, r0.stopState);
		atom(fNoAcc, r0.stopState, 'z');
		pred(fPred, r0.stopState, 0, 0, false);
		action(r2, fragAct, 2, 0, false);
		fragAct.addTransition(new CustomEpsilonTransition(r2.stopState));
		eps(fragAct, r2.stopState);
		call(r1, r2, 0, r1.stopState).optimizedTailCall = true;
		BasicState caller = cB.basic(0), afterCall = cB.basic(0);
		atom(caller, afterCall, 'a');
		call(afterCall, r1, 0, fAcc).optimizedTailCall = true;
		BasicBlockStartState ngDec = cB.blockNoDec(0);
		ngDec.nonGreedy = true;
		BasicState ngBody = cB.basic(0), ngEntry = cB.basic(0);
		atom(ngBody, ngBody, 'q');
		eps(ngDec, r0.stopState);
		eps(ngDec, ngBody);
		atom(ngEntry, ngDec, 'q');
		BasicState stopCaller = cB.basic(0), acceptOnQ = cB.basic(0), nonTailCaller = cB.basic(0), afterNonTail = cB.basic(0);
		atom(stopCaller, r1.stopState, 'a');
		atom(acceptOnQ, r0.stopState, 'q');
		atom(nonTailCaller, afterNonTail, 'a');
		call(afterNonTail, r2, 0, fAcc);

		ATN cAtn = freeze(cB.buildRaw());
		LexerATNSimulator cSim = new LexerATNSimulator(cAtn);
		for (ATNState st : new ATNState[] { toEpsCycle, caller, ngEntry, nonTailCaller }) {
			addDfaOf(cSim, st, EMPTY_FULL);
		}
		cSim.optimize_tail_calls = false;
		cAtn.clearDFA();
		addDfaOf(cSim, caller, EMPTY_FULL);
		cSim.optimize_tail_calls = true;
		PredictionContext childNoAcc = EMPTY_FULL.getChild(fNoAcc.stateNumber);
		addDfaOf(cSim, stopCaller, PredictionContext.join(EMPTY_FULL, childNoAcc));
		addDfaOf(cSim, stopCaller, PredictionContext.join(EMPTY_FULL, EMPTY_FULL.getChild(fPred.stateNumber)));
		addDfaOf(cSim, stopCaller, childNoAcc);
		ATNConfig ngMarked = cfg(ngBody, 1).transform(ngDec, true).transform(ngBody, true);
		assertTrue(ngMarked.hasPassedThroughNonGreedyDecision());
		assertNotNull(cSim.addDFAState(ordOf(cfg(acceptOnQ, 1), ngMarked)));

		// LexerStaticFastPathAnalyzer: EOF channel, ModeStartSummary, buildEpsilonTarget, mode guards, \n+\r diff
		AtnBuilder eofChB = AtnBuilder.lexer(127).lexerActions(new LexerChannelAction(1));
		RuleStartState eofChR = singleRule(eofChB, Token.EOF);
		BasicState sA = eofChB.basic(0), sAct = eofChB.basic(0);
		atom(eofChR, sA, ' ');
		action(sA, sAct, 0, 0, false);
		eps(sAct, eofChR.stopState);
		assertEquals(Token.EOF, new LexerATNSimulator(eofChB.build()).match(cs(" "), 0));

		AtnBuilder shB = AtnBuilder.lexer(127).lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(1));
		TokensStartState shTs = shB.mode("DEFAULT_MODE");
		RuleStartState shR0 = shB.lexerRule(0, 1), shR1 = shB.lexerRule(1, 2);
		BasicState shS0 = shB.basic(0), shS1 = shB.basic(1);
		eps(shTs, shR0);
		atom(shR0, shS0, ' ');
		action(shS0, shR0.stopState, 0, 0, false);
		eps(shTs, shR1);
		atom(shR1, shS1, '\t');
		action(shS1, shR1.stopState, 1, 1, false);
		ATN shAtn = shB.build();
		LexerATNSimulator shSim = new LexerATNSimulator(shAtn);
		assertEquals(1, shSim.match(cs(" "), 0));
		DFA shDfa = shAtn.modeToDFA[0];
		DFAState shS0Dfa = shDfa.s0.get();
		invokeStatic(LexerStaticFastPathAnalyzer.class, "computeStaticFastSkipAndHidden",
			new Class<?>[] { LexerATNSimulator.class, DFA.class, DFAState.class, long[].class }, shSim, shDfa, shS0Dfa, null);

		Class<?> sumCls = Class.forName("org.antlr.v4.runtime.atn.LexerStaticFastPathAnalyzer$ModeStartSummary");
		DFAState plainDs0 = new DFAState(shDfa, shS0Dfa.configs);
		Object sumObj = newInstance(sumCls,
			new Class<?>[] { int.class, ATNState.class, DFAState.class, long[].class, long[].class },
			shAtn.structuralEpoch(), shDfa.atnStartState, plainDs0,
			null, new long[] { 0L, 0L, 1L << '\t', -1L, 0L });
		Class<?>[] matchSig = { int.class, ATNState.class, ATNConfigSet.class };
		ATNConfigSet cfgOther = ordOf(new ATNConfig(shR0, 1, EMPTY_LOCAL));
		assertFalse((Boolean) invoke(sumObj, "matches", matchSig, shAtn.structuralEpoch() + 1, shDfa.atnStartState, shS0Dfa.configs));
		assertFalse((Boolean) invoke(sumObj, "matches", matchSig, shAtn.structuralEpoch(), shR0, shS0Dfa.configs));
		assertFalse((Boolean) invoke(sumObj, "matches", matchSig, shAtn.structuralEpoch(), shDfa.atnStartState, cfgOther));
		assertTrue((Boolean) invoke(sumObj, "matches", matchSig, shAtn.structuralEpoch(), shDfa.atnStartState, shS0Dfa.configs));
		invoke(sumObj, "applyTo", new Class<?>[] { DFA.class, DFAState.class }, shDfa, new DFAState(shDfa, shS0Dfa.configs));

		Class<?>[] epsSig = { LexerATNSimulator.class, ATNConfig.class, Transition.class };
		ATNConfig neCfg = new ATNConfig(shR0, 1, EMPTY_LOCAL.getChild(1));
		RuleTransition nonOptRt = new RuleTransition(shR0, 0, 0, shR0.stopState);
		assertNotNull(invokeStatic(LexerStaticFastPathAnalyzer.class, "buildEpsilonTarget", epsSig, shSim, neCfg, nonOptRt));
		shSim.optimize_tail_calls = false;
		nonOptRt.optimizedTailCall = true;
		assertNotNull(invokeStatic(LexerStaticFastPathAnalyzer.class, "buildEpsilonTarget", epsSig, shSim, neCfg, nonOptRt));
		shSim.optimize_tail_calls = true;

		ATN lexA = buildLexerMatchA();
		LexerATNSimulator aSim = new LexerATNSimulator(lexA);
		assertEquals(1, aSim.match(cs("a"), 0));
		DFA aDfa = lexA.modeToDFA[0];
		DFAState aDs0 = aDfa.s0.get();
		DFAState dupStart = new DFAState(aDfa, aDs0.configs);
		dupStart.markStaticLexerStart();
		assertSame(aDs0, aDfa.addState(dupStart));
		for (int m : new int[] { -1, 99, 0 }) {
			aSim.mode = m;
			LexerStaticFastPathAnalyzer.analyzeStaticStartState(aSim, aDfa, aDs0);
		}
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(aSim, aDfa, new DFAState(aDfa, new ATNConfigSet().clone(true)));
		invokeStatic(LexerStaticFastPathAnalyzer.class, "computeStaticAsciiSelfLoop",
			new Class<?>[] { LexerATNSimulator.class, DFAState.class, boolean.class, boolean.class }, aSim, aDs0, false, false);

		AtnBuilder crB = AtnBuilder.lexer(127).lexerActions(LexerSkipAction.INSTANCE);
		RuleStartState cr0 = singleRule(crB, 1);
		BasicState cLoop = crB.basic(0), cLf = crB.basic(0), cCr = crB.basic(0);
		atom(cr0, cLoop, '\n');
		eps(cLoop, cLf);
		eps(cLoop, cCr);
		eps(cLoop, cr0.stopState);
		atom(cLf, cLoop, '\n');
		atom(cCr, cr0.stopState, '\r');
		assertEquals(1, new LexerATNSimulator(crB.build()).match(cs("\n\r"), 0));

		// LexerAcyclicRuleAnalyzer edge branches & epoch invalidation
		ATN badLex = new ATN(ATNType.LEXER, 127);
		BasicState b0 = new BasicState(), b1 = new BasicState();
		BasicState negTarget = new BasicState();
		negTarget.stateNumber = -1;
		BasicState impostor = new BasicState();
		impostor.stateNumber = 0;
		badLex.addState(b0);
		badLex.addState(b1);
		eps(b0, negTarget);
		eps(b1, impostor);
		badLex.statesSnapshot = new ATNState[1];
		boolean[] acycRes = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(badLex);
		assertFalse(acycRes[0] || acycRes[1]);

		boolean[] acycFlags = { true, false };
		ATNConfigSet highOnly = ordOf(new ATNConfig(b1, 70, EMPTY_LOCAL),
			new ATNConfig(b0, 71, EMPTY_LOCAL), new ATNConfig(b0, 71, EMPTY_LOCAL));
		ATNConfigSet zeroNonAcyc = ordOf(new ATNConfig(b1, 0, EMPTY_LOCAL));
		ATNConfigSet mixHigh = ordOf(new ATNConfig(lexA.states.get(0), 70, EMPTY_LOCAL),
			new ATNConfig(lexA.states.get(1), 70, EMPTY_LOCAL));
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(highOnly, highOnly.size(), acycFlags));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(zeroNonAcyc, zeroNonAcyc.size(), acycFlags));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(mixHigh, mixHigh.size(), acycFlags));
		lexA.invalidateClosureTables();
		assertNotNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(lexA));
	}

	@Test
	public void concurrentLexerStartStateAndAcyclicCasRaces() throws Exception {
		runStartRace(buildLexerMatchA(), 4, 60, true);

		AtnBuilder hb = AtnBuilder.lexer(127);
		TokensStartState hts = hb.mode("DEFAULT_MODE");
		for (int i = 0; i < 60; i++) {
			RuleStartState r = hb.lexerRule(i, i + 1);
			BasicState mid = hb.basic(i);
			eps(hts, r);
			atom(r, mid, 'a' + (i % 26));
			eps(mid, r.stopState);
		}
		runStartRace(hb.build(), 6, 40, false);

		// Deterministic double-checked lock cache hit in LexerAcyclicRuleAnalyzer.getAcyclicLexerStates (L60-61)
		final ATN dclAtn = buildLexerMatchA();
		dclAtn.lexerAcyclicRules = null;
		final boolean[][] workerRes = new boolean[1][];
		final java.util.concurrent.atomic.AtomicReference<Throwable> waiterErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread waiter = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					workerRes[0] = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(dclAtn);
				}
				catch (Throwable t) {
					waiterErr.set(t);
				}
			}
		});
		boolean[] mainRes;
		synchronized (dclAtn.modeToPredEdgesLock) {
			waiter.start();
			long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
			while (waiter.getState() != Thread.State.BLOCKED && waiter.isAlive() && System.nanoTime() - deadline < 0L) {
				Thread.yield();
			}
			mainRes = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(dclAtn);
		}
		waiter.join(15_000L);
		assertFalse("DCL waiter thread hung", waiter.isAlive());
		if (waiterErr.get() != null) {
			throw new AssertionError("DCL waiter failed", waiterErr.get());
		}
		assertSame(mainRes, workerRes[0]);
	}

	private static void runStartRace(final ATN atn, int threads, final int rounds, final boolean alsoResolveFast) throws Exception {
		final DFA dfa = atn.modeToDFA[0];
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final AtomicInteger nextId = new AtomicInteger();
		runPool(threads, () -> {
			int idx = nextId.getAndIncrement();
			LexerATNSimulator localSim = new LexerATNSimulator(atn);
			LexerATNSimulator recogSim = alsoResolveFast
				? new LexerATNSimulator(StubRecognizers.stubLexer(atn, cs("a"), null, null), atn)
				: null;
			for (int r = 0; r < rounds; r++) {
				if (idx == 0) {
					dfa.s0.set(null);
					atn.lexerAcyclicRules = null;
				}
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
				assertEquals(1, localSim.match(cs("a"), 0));
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
				if (alsoResolveFast) {
					if (idx == 0) {
						dfa.s0.set(null);
					}
					barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
					assertNotNull(LexerPredEdgeTable.resolveFastStartState(recogSim, cs("a"), 0));
					barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
				}
			}
			return null;
		});
	}
}
