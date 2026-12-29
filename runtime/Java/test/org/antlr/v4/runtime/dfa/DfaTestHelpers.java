/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.junit.Assert.fail;

/**
 * Shared fixtures, fluent factories, bitmask helpers, and synthetic
 * {@link FlatLexerTable} builders for {@code org.antlr.v4.runtime.dfa} tests.
 */
final class DfaTestHelpers {
	private DfaTestHelpers() {
	}

	static <T extends Throwable> T assertThrows(Class<T> expected, Runnable action) {
		try {
			action.run();
		}
		catch (Throwable t) {
			if (expected.isInstance(t)) {
				return expected.cast(t);
			}
			throw new AssertionError("Expected " + expected.getName() + " but caught " + t, t);
		}
		fail("Expected " + expected.getName());
		return null;
	}

	static DFA createLexerDfa(int maxTokenType) {
		ATN atn = new ATN(ATNType.LEXER, maxTokenType);
		TokensStartState start = new TokensStartState();
		start.atn = atn;
		atn.addState(start);
		atn.modeToStartState.add(start);
		DFA dfa = new DFA(start, 0);
		atn.modeToDFA = new DFA[] { dfa };
		return dfa;
	}

	static DFA createParserDfa(int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		BasicState start = new BasicState();
		start.atn = atn;
		atn.addState(start);
		return new DFA(start, 0);
	}

	static DFA createPrecedenceDfa(int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		StarLoopEntryState start = new StarLoopEntryState();
		start.atn = atn;
		start.precedenceRuleDecision = true;
		atn.addState(start);
		atn.addState(new BasicState());
		return new DFA(start, 0);
	}

	static ATNConfigSet readonlyStopConfigs() {
		RuleStopState stop = new RuleStopState();
		stop.stateNumber = 1;
		ATNConfigSet set = new ATNConfigSet();
		set.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL));
		return set.clone(true);
	}

	static DFAState newParserState(int maxToken) {
		EmptyEdgeMap<DFAState> e = new EmptyEdgeMap<DFAState>(-1, maxToken);
		return new DFAState(e, e, new ATNConfigSet());
	}

	static DFAState newLexerState() {
		return new DFAState(new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT),
			new EmptyEdgeMap<DFAState>(-1, -2), readonlyStopConfigs());
	}

	static void setEdges(DFAState from, DFAState to, int... symbols) {
		for (int sym : symbols) {
			from.setTarget(sym, to);
		}
	}

	static IntervalSet charsOf(int... chars) {
		IntervalSet set = IntervalSet.of(chars[0]);
		for (int i = 1; i < chars.length; i++) {
			set.add(chars[i]);
		}
		return set;
	}

	/** Allocates distinct {@link DFAState} instances with unique ATN state IDs. */
	static final class DfaStateFactory {
		private int nextId;

		DfaStateFactory(int initialId) {
			this.nextId = initialId;
		}

		DFAState unindexedLexerState(DFA dfa, boolean terminal) {
			ATNConfigSet cfgs = new ATNConfigSet();
			ATNState st = terminal ? new RuleStopState() : new BasicState();
			st.stateNumber = nextId++;
			cfgs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
			return new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs.clone(true));
		}

		DFAState addLexerState(DFA dfa, int acceptType, LexerActionExecutor exec, boolean terminal) {
			DFAState s = unindexedLexerState(dfa, terminal);
			if (acceptType != 0) {
				s.setAcceptState(new AcceptStateInfo(acceptType, exec));
			}
			return dfa.addState(s);
		}
	}

	static int metaPlain(int type, int flags) {
		return (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | type | flags;
	}

	static int metaSkip(int flags) {
		return (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | flags;
	}

	static int metaChannel(int type, int ch, int flags) {
		return (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
			| ((ch & FlatLexerTable.META_CHANNEL_MASK) << FlatLexerTable.META_CHANNEL_SHIFT) | type | flags;
	}

	static int metaSlow(int flags) {
		return (FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT) | flags;
	}

	static int stopOf(long res) {
		return (int) ((res >>> 16) & 0xFL);
	}

	static int countOf(long res) {
		return (int) (res & 0xFFFFL);
	}

	static int packParams(int outLimit, int keepChannel, boolean skipElig, boolean hidElig) {
		int flags = (skipElig ? FlatLexerTable.FLAG_SKIP_ELIGIBLE : 0)
			| (hidElig ? FlatLexerTable.FLAG_HIDDEN_ELIGIBLE : 0);
		return FlatLexerTable.packPageParams(0, outLimit, flags, keepChannel);
	}

	static long scanStr(FlatLexerTable tbl, String s, int pos, LexerATNSimulator sim,
						int keepChannel, boolean skipElig, boolean hidElig, long[] out) {
		return tbl.scanPage(s, out, pos, sim, packParams(out.length, keepChannel, skipElig, hidElig));
	}

	static long scanBytes(FlatLexerTable tbl, byte[] data, int pos, int limit, LexerATNSimulator sim,
						  int keepChannel, boolean skipElig, boolean hidElig, long[] out) {
		return FlatLexerByteScanner.scanPage(tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL),
			out, sim, packParams(out.length, keepChannel, skipElig, hidElig));
	}

	static FlatLexerTable buildFlatTable(DFA dfa, DFAState s0, boolean direct, int stateCount,
										 short[] startTrans, short[] raw, int[] meta, long[] selfMasks,
										 long skipLo, boolean skipCrFree, boolean spaceTabOnly,
										 long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord) {
		if (direct) {
			byte[] directTrans = new byte[raw.length];
			for (int i = 0; i < raw.length; i++) {
				directTrans[i] = (byte) raw[i];
			}
			return new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), stateCount, 0,
				startTrans, directTrans, null, 0, null, meta, selfMasks,
				skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
		}
		byte[] charClass = new byte[128];
		for (int c = 0; c < 128; c++) {
			charClass[c] = (byte) c;
		}
		final int needsMetaMask = FlatLexerTable.FLAG_HAS_SELF_LOOP
			| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT);
		short[] stamped = new short[raw.length];
		for (int i = 0; i < raw.length; i++) {
			short e = raw[i];
			if (e > 0 && e < meta.length && (meta[e] & needsMetaMask) != 0) {
				e = (short) (e | FlatLexerTable.NEEDS_META_BIT);
			}
			stamped[i] = e;
		}
		return new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), stateCount, 0,
			startTrans, null, charClass, 7, stamped, meta, selfMasks,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
	}

	static void freezeOptimized(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
	}

	static void addPlusSetRule(ATNTestHelpers.AtnBuilder b, TokensStartState ts, int ruleIdx,
							   int tokenType, IntervalSet chars, int actionIdx) {
		RuleStartState r = b.lexerRule(ruleIdx, tokenType);
		PlusBlockStartState blk = b.plusLoop(ruleIdx);
		ATNState loopEnd = blk.loopBackState.transition(1).target;
		eps(ts, r);
		eps(r, blk);
		set(blk, blk.endState, chars);
		if (actionIdx >= 0) {
			BasicState act = b.basic(ruleIdx);
			eps(loopEnd, act);
			action(act, r.stopState, ruleIdx, actionIdx, false);
		}
		else {
			eps(loopEnd, r.stopState);
		}
	}

	static Lexer newDirectLexer(final ATN atn, String text, final boolean suppressErrors) {
		return new Lexer(CharStreams.fromString(text)) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				if (suppressErrors) {
					removeErrorListeners();
				}
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Synthetic.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	static String repeatChar(char c, int n) {
		char[] buf = new char[n];
		Arrays.fill(buf, c);
		return new String(buf);
	}
}
