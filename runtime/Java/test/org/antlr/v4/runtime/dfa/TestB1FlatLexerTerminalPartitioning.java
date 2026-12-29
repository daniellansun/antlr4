/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive unit tests for {@code B1} ({@link FlatLexerTableBuilder}
 * terminal-state ID partitioning, snapshot-once {@code terminalDemoted} race
 * safety, {@code walkDirect} {@code numStates <= 126} boundary preservation,
 * and SHA-256 parity) and {@code F02-KW} {@link FlatLexerTable#KIND_PLAIN_KEYWORD}
 * execution across all five flat chunk scanners and both complex-token handlers.
 */
public class TestB1FlatLexerTerminalPartitioning {

	private static final class SyntheticLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;

		SyntheticLexer(ATN atn, CharStream input, String[] ruleNames) {
			super(input);
			this.atn = atn;
			this.ruleNames = ruleNames;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "SyntheticB1.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static <T extends ATNState> T addState(ATN atn, T state, int ruleIndex) {
		state.ruleIndex = ruleIndex;
		atn.addState(state);
		return state;
	}

	private static final String[] FILLER_Z10 = {
		"zaa", "zab", "zac", "zad", "zae", "zaf", "zag", "zah", "zai", "zaj"
	};

	private static void addLiteralRule(ATN atn, TokensStartState modeStart, int ruleIdx, int tokenType, String... lits) {
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		if (lits.length == 1) {
			ATNState cur = start;
			String lit = lits[0];
			for (int i = 0; i < lit.length(); i++) {
				BasicState next = addState(atn, new BasicState(), ruleIdx);
				cur.addTransition(new AtomTransition(next, lit.charAt(i)));
				cur = next;
			}
			cur.addTransition(new EpsilonTransition(stop));
		}
		else {
			BasicBlockStartState blk = addState(atn, new BasicBlockStartState(), ruleIdx);
			BlockEndState end = addState(atn, new BlockEndState(), ruleIdx);
			blk.endState = end;
			end.startState = blk;
			start.addTransition(new EpsilonTransition(blk));
			for (String lit : lits) {
				BasicState cur = addState(atn, new BasicState(), ruleIdx);
				blk.addTransition(new EpsilonTransition(cur));
				for (int i = 0; i < lit.length(); i++) {
					BasicState next = addState(atn, new BasicState(), ruleIdx);
					cur.addTransition(new AtomTransition(next, lit.charAt(i)));
					cur = next;
				}
				cur.addTransition(new EpsilonTransition(end));
			}
			end.addTransition(new EpsilonTransition(stop));
		}
		modeStart.addTransition(new EpsilonTransition(start));
	}

	private static void addPlusSetRule(ATN atn, TokensStartState modeStart, int ruleIdx, int tokenType,
									   IntervalSet set, int actionIdx)
	{
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;

		PlusBlockStartState blk = addState(atn, new PlusBlockStartState(), ruleIdx);
		BlockEndState end = addState(atn, new BlockEndState(), ruleIdx);
		PlusLoopbackState loop = addState(atn, new PlusLoopbackState(), ruleIdx);
		blk.loopBackState = loop;
		blk.endState = end;
		end.startState = blk;
		BasicState body = addState(atn, new BasicState(), ruleIdx);
		BasicState afterBody = addState(atn, new BasicState(), ruleIdx);

		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(body));
		body.addTransition(new SetTransition(afterBody, set));
		afterBody.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		if (actionIdx >= 0) {
			BasicState preAct = addState(atn, new BasicState(), ruleIdx);
			loop.addTransition(new EpsilonTransition(preAct));
			preAct.addTransition(new ActionTransition(stop, ruleIdx, actionIdx, false));
		}
		else {
			loop.addTransition(new EpsilonTransition(stop));
		}
		modeStart.addTransition(new EpsilonTransition(start));
	}

	/**
	 * Builds a lexer ATN with 10 1-char terminals, 4 2-char operators, optional
	 * extra dummy rules to push {@code atnRules > 48} (forcing compressed table),
	 * keywords {@code "if"} / {@code "else"} / {@code "return"}, {@code ID},
	 * and either space/tab skip, extended skip, or hidden-channel whitespace.
	 */
	private static ATN buildPartitionTestAtn(boolean forceCompressed, boolean extendedWs, boolean hiddenWs) {
		int extraRules = forceCompressed ? 45 : 0;
		int baseRules = 20;
		int totalRules = baseRules + extraRules;
		ATN atn = new ATN(ATNType.LEXER, totalRules + 10);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN) };

		TokensStartState mode0 = addState(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", mode0);

		int r = 0;
		addLiteralRule(atn, mode0, r, r + 1, "if"); r++;       // 1
		addLiteralRule(atn, mode0, r, r + 1, "else"); r++;     // 2
		addLiteralRule(atn, mode0, r, r + 1, "return"); r++;   // 3
		addLiteralRule(atn, mode0, r, r + 1, FILLER_Z10); r++; // 4 (ensures >= MIN_FACTORED_KEYWORDS=12)
		String[] singles = { "(", ")", "{", "}", ";", ",", "[", "]", "+", "*" };
		for (int i = 0; i < singles.length; i++) {
			addLiteralRule(atn, mode0, r, r + 1, singles[i]); r++;
		}
		addLiteralRule(atn, mode0, r, r + 1, "=="); r++;
		addLiteralRule(atn, mode0, r, r + 1, "="); r++;
		addLiteralRule(atn, mode0, r, r + 1, "!="); r++;
		addLiteralRule(atn, mode0, r, r + 1, "!"); r++;

		IntervalSet idSet = new IntervalSet();
		idSet.add('a', 'z');
		idSet.add('A', 'Z');
		idSet.add('_');
		addPlusSetRule(atn, mode0, r, r + 1, idSet, -1); r++;

		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		if (extendedWs) {
			wsSet.add('\r');
			wsSet.add('\n');
		}
		addPlusSetRule(atn, mode0, r, r + 1, wsSet, hiddenWs ? 1 : 0); r++;

		for (int i = 0; i < extraRules; i++) {
			// Disjoint punctuation rules '@0'.. etc. to exceed DIRECT_BYTE_MAX_ATN_RULES
			addLiteralRule(atn, mode0, r, r + 1, "@" + (char) ('0' + (i % 10)) + (char) ('a' + (i / 10)));
			r++;
		}
		atn.clearDFA();
		return atn;
	}

	private static String lexSha256(ATN atn, String input, boolean useBytes, boolean forceSlowFallback, int keepChannel)
			throws Exception
	{
		CharStream cs;
		if (useBytes) {
			byte[] raw = input.getBytes(StandardCharsets.ISO_8859_1);
			CodePointBuffer buf = CodePointBuffer.withBytes(ByteBuffer.wrap(raw));
			cs = CodePointCharStream.fromBuffer(buf);
		}
		else {
			cs = CharStreams.fromString(input);
		}
		String[] names = new String[atn.ruleToTokenType.length];
		for (int i = 0; i < names.length; i++) {
			names[i] = "T" + (i + 1);
		}
		SyntheticLexer lex = new SyntheticLexer(atn, cs, names);
		List<Token> tokens;
		if (forceSlowFallback) {
			tokens = new ArrayList<Token>();
			LexerATNSimulator sim = new LexerATNSimulator(lex, atn) {
				@Override
				protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() {
					return null;
				}
			};
			lex.setInterpreter(sim);
			while (true) {
				Token tok = lex.nextToken();
				if (keepChannel < 0 || tok.getChannel() == keepChannel || tok.getType() == Token.EOF) {
					tokens.add(tok);
				}
				if (tok.getType() == Token.EOF) {
					break;
				}
			}
		}
		else {
			CommonTokenStream cts = keepChannel >= 0 ? new CommonTokenStream(lex, keepChannel) : new CommonTokenStream(lex);
			cts.fill();
			tokens = new ArrayList<Token>();
			for (int i = 0; i < cts.size(); i++) {
				Token tok = cts.get(i);
				if (keepChannel < 0 || tok.getChannel() == keepChannel || tok.getType() == Token.EOF) {
					tokens.add(tok);
				}
			}
		}
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		StringBuilder sb = new StringBuilder();
		for (Token tok : tokens) {
			sb.append(tok.getType()).append(':')
				.append(tok.getChannel()).append(':')
				.append(tok.getStartIndex()).append(':')
				.append(tok.getStopIndex()).append(':')
				.append(tok.getLine()).append(':')
				.append(tok.getCharPositionInLine()).append(':')
				.append(tok.getText()).append('\n');
		}
		byte[] digest = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder(digest.length * 2);
		for (byte b : digest) {
			hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
			hex.append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}

	@Test
	public void testDirectAndCompressedTerminalPartitioningSizingAndSha256Parity() throws Exception {
		String sample = "if (foo == bar) { return else_var + baz * [a, b]; } else if (!ok != x) { return y; } ";
		StringBuilder big = new StringBuilder(sample.length() * 64);
		for (int i = 0; i < 64; i++) {
			big.append(sample);
		}
		String corpus = big.toString();

		for (int mode = 0; mode < 2; mode++) {
			boolean compressed = (mode == 1);
			ATN atn = buildPartitionTestAtn(compressed, compressed, false);
			String refHash = lexSha256(atn, corpus, false, true, Token.DEFAULT_CHANNEL);

			// Warm up flat table via CommonTokenStream fill (String & byte[])
			String strHash = lexSha256(atn, corpus, false, false, Token.DEFAULT_CHANNEL);
			String byteHash = lexSha256(atn, corpus, true, false, Token.DEFAULT_CHANNEL);
			assertEquals("String flat parity (compressed=" + compressed + ")", refHash, strHash);
			assertEquals("byte[] flat parity (compressed=" + compressed + ")", refHash, byteHash);

			DFA dfa = atn.modeToDFA[0];
			DFAState ds0 = dfa.s0.get();
			assertNotNull(ds0);
			FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, ds0, dfa.getClearEpoch(), 0);
			assertNotNull(tbl);

			int totalStates = tbl.stateMeta.length - 1;
			int nonTermStates = (tbl.selfMasks.length >>> 1) - 1;
			assertTrue("Must have multiple ACCEPT_TERMINAL states partitioned out: total=" + totalStates
				+ ", nonTerm=" + nonTermStates, totalStates - nonTermStates >= 10);

			if (!compressed) {
				assertNotNull("Small ATN must use directTrans", tbl.directTrans);
				assertNull(tbl.trans);
				assertEquals("B1 directTrans sized strictly to (numNonTerminal+1)*128",
					(nonTermStates + 1) << 7, tbl.directTrans.length);
				for (int i = 128; i < tbl.directTrans.length; i++) {
					int edge = tbl.directTrans[i];
					if (edge > 0) {
						assertTrue("Positive direct edge must stay in 1..numNonTerminal", edge <= nonTermStates);
					}
					else if (edge <= -2) {
						int tId = -edge - 1;
						assertTrue("Terminal direct edge must point to numNonTerminal+1..numStates",
							tId > nonTermStates && tId <= totalStates);
					}
				}
			}
			else {
				assertNull("Large ATN (>48 rules) must use compressed trans", tbl.directTrans);
				assertNotNull(tbl.trans);
				assertEquals("B1 compactTrans sized strictly to (numNonTerminal+1)<<classShift",
					(nonTermStates + 1) << tbl.classShift, tbl.trans.length);
				for (int i = 1 << tbl.classShift; i < tbl.trans.length; i++) {
					int edge = tbl.trans[i];
					if (edge > 0) {
						int targetId = edge & FlatLexerTable.STATE_ID_MASK;
						assertTrue("Positive compact edge must stay in 1..numNonTerminal",
							targetId >= 1 && targetId <= nonTermStates);
						boolean stamped = (edge & FlatLexerTable.NEEDS_META_BIT) != 0;
						boolean expected = (tbl.stateMeta[targetId]
							& (FlatLexerTable.FLAG_HAS_SELF_LOOP
								| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT))) != 0;
						assertEquals("NEEDS_META_BIT must match accept/self-loop metadata", expected, stamped);
					}
					else if (edge <= -2) {
						int tId = -edge - 1;
						assertTrue("Terminal compact edge must point to numNonTerminal+1..numStates",
							tId > nonTermStates && tId <= totalStates);
					}
				}
			}
		}
	}

	@Test
	public void testWalkDirectBoundary126Vs127StatesPreserved() {
		// 1 non-terminal (ds0) + 125 terminals = 126 total states -> direct byte[]
		FlatLexerTable tbl126 = buildSyntheticTerminalFanoutTable(125);
		assertNotNull("numStates == 126 must stay on direct byte[]", tbl126.directTrans);
		assertNull(tbl126.trans);
		assertEquals("B1 must shrink directTrans to 2 rows (256 B) for 1 non-terminal + 125 terminals",
			2 << 7, tbl126.directTrans.length);
		assertEquals(127, tbl126.stateMeta.length);
		assertEquals(2 << 1, tbl126.selfMasks.length);

		// 1 non-terminal (ds0) + 126 terminals = 127 total states -> MUST switch to compressed short[]
		// because signed byte -(tId+1) for tId=127 would overflow -128!
		FlatLexerTable tbl127 = buildSyntheticTerminalFanoutTable(126);
		assertNull("numStates == 127 MUST NOT use direct byte[] even when numNonTerminal == 1", tbl127.directTrans);
		assertNotNull(tbl127.trans);
		assertEquals(128, tbl127.stateMeta.length);
		assertEquals(2 << 1, tbl127.selfMasks.length);
		assertEquals((1 + 1) << tbl127.classShift, tbl127.trans.length);

		// Verify scanning all 126 distinct terminal chars through tbl127 produces exact token types 1..126
		StringBuilder sb = new StringBuilder(126);
		for (int i = 0; i < 126; i++) {
			int ch = i;
			if (ch == '\r' || ch == '\n') {
				continue;
			}
			sb.append((char) ch);
		}
		String input = sb.toString();
		long[] out = new long[256];
		LexerATNSimulator sim = new LexerATNSimulator(tbl127.owner.atnStartState.atn);
		long res = tbl127.scanPage(input, out, 0, sim, FlatLexerTable.packPageParams(0, 256, 3, -1));
		int written = (int) (res & 0xFFFFL);
		assertEquals(input.length(), written);
		for (int i = 0; i < written; i++) {
			int ch = input.charAt(i);
			int type = (int) ((out[i] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1;
			assertEquals("Mismatch at char " + ch, ch + 1, type);
		}
	}

	private static FlatLexerTable buildSyntheticTerminalFanoutTable(int numTerminals) {
		ATN atn = new ATN(ATNType.LEXER, 128);
		atn.ruleToStartState = new RuleStartState[1];
		atn.ruleToStopState = new RuleStopState[1];
		atn.ruleToTokenType = new int[] { 1 };
		TokensStartState mode0 = addState(atn, new TokensStartState(), -1);
		RuleStartState rs = addState(atn, new RuleStartState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		rs.stopState = stop;
		atn.ruleToStartState[0] = rs;
		atn.ruleToStopState[0] = stop;
		mode0.addTransition(new EpsilonTransition(rs));
		atn.defineMode("DEFAULT_MODE", mode0);
		atn.clearDFA();

		DFA dfa = atn.modeToDFA[0];
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(rs, 1, PredictionContext.EMPTY_FULL));
		DFAState ds0 = new DFAState(dfa, s0Cfg.clone(true));
		ds0.markStaticLexerStart();
		dfa.addState(ds0);
		dfa.s0.set(ds0);

		ATNConfigSet stopCfg = new ATNConfigSet();
		stopCfg.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet roStop = stopCfg.clone(true);

		for (int c = 0; c < numTerminals; c++) {
			DFAState term = new DFAState(dfa, roStop);
			term.setAcceptState(new AcceptStateInfo(c + 1));
			assertEquals(DFAState.ACCEPT_TERMINAL, term.getAcceptKind());
			dfa.addState(term);
			ds0.setLexerAsciiTarget(c, term);
		}
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, ds0, dfa.getClearEpoch(), 0);
		assertNotNull(tbl);
		return tbl;
	}

	@Test
	public void testConcurrentTerminalDemotionRaceSafety() throws Exception {
		ATN atn = buildPartitionTestAtn(false, false, false);
		DFA dfa = atn.modeToDFA[0];
		ATNState stop = atn.ruleToStopState[3];
		ATNConfigSet stopCfg = new ATNConfigSet();
		stopCfg.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet roStop = stopCfg.clone(true);

		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		for (int round = 0; round < 30 && failure.get() == null; round++) {
			dfa.clear();
			ATNConfigSet s0Cfg = new ATNConfigSet();
			s0Cfg.add(ATNConfig.create(atn.ruleToStartState[3], 1, PredictionContext.EMPTY_FULL));
			final DFAState ds0 = new DFAState(dfa, s0Cfg.clone(true));
			ds0.markStaticLexerStart();
			dfa.addState(ds0);
			dfa.s0.set(ds0);

			final DFAState[] terms = new DFAState[16];
			final DFAState cont = new DFAState(dfa, s0Cfg.clone(true));
			cont.setAcceptState(new AcceptStateInfo(15));
			dfa.addState(cont);
			for (int i = 0; i < terms.length; i++) {
				terms[i] = new DFAState(dfa, roStop);
				terms[i].setAcceptState(new AcceptStateInfo(i + 1));
				dfa.addState(terms[i]);
				ds0.setLexerAsciiTarget('a' + i, terms[i]);
			}

			final CountDownLatch go = new CountDownLatch(1);
			final AtomicBoolean done = new AtomicBoolean(false);
			Thread mutator = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						go.await();
						for (int i = 0; i < terms.length; i++) {
							terms[i].setLexerAsciiTarget('x', cont);
							Thread.yield();
						}
					}
					catch (Throwable t) {
						failure.compareAndSet(null, t);
					}
					finally {
						done.set(true);
					}
				}
			});
			mutator.start();
			go.countDown();

			LexerATNSimulator sim = new LexerATNSimulator(atn);
			long[] out = new long[64];
			while (!done.get()) {
				FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, ds0, dfa.getClearEpoch(), 0);
				if (tbl != null) {
					int nonTerm = (tbl.selfMasks.length >>> 1) - 1;
					assertEquals((nonTerm + 1) << 7, tbl.directTrans.length);
					tbl.scanPage("abcdefg", out, 0, sim, FlatLexerTable.packPageParams(0, 64, 3, -1));
					FlatLexerByteScanner.scanPage(tbl, "abcdefg".getBytes(StandardCharsets.ISO_8859_1),
						(7L << 32), out, sim, FlatLexerTable.packPageParams(0, 64, 3, -1));
				}
			}
			mutator.join();
		}
		if (failure.get() != null) {
			throw new AssertionError("Concurrent terminalDemoted race failed", failure.get());
		}
	}

	@Test
	public void testKeywordFlatScannersAll5ChunksAndComplexHandlers() throws Exception {
		String input = "if else return foo BAR _id if\n  else\treturn\r\nfoo\n";
		StringBuilder repeated = new StringBuilder(input.length() * 40);
		for (int i = 0; i < 40; i++) {
			repeated.append(input);
		}
		String corpus = repeated.toString();
		byte[] corpusBytes = corpus.getBytes(StandardCharsets.ISO_8859_1);

		// 1. Compressed + hidden emit (scanChunkCompressedEmitHidden + scanChunkCompressedExt)
		// Use a fresh ATN for the slow oracle so compHidden's ds0 runs analyzeStaticStartState!
		String refKeepAll = lexSha256(buildPartitionTestAtn(true, true, true), corpus, false, true, -1);
		ATN compHidden = buildPartitionTestAtn(true, true, true);
		assertEquals(refKeepAll, lexSha256(compHidden, corpus, false, false, -1));
		assertEquals(refKeepAll, lexSha256(compHidden, corpus, true, false, -1));
		String refKeep0 = lexSha256(buildPartitionTestAtn(true, true, true), corpus, false, true, Token.DEFAULT_CHANNEL);
		assertEquals(refKeep0, lexSha256(compHidden, corpus, false, false, Token.DEFAULT_CHANNEL));
		assertEquals(refKeep0, lexSha256(compHidden, corpus, true, false, Token.DEFAULT_CHANNEL));

		// 2. Direct + extended skip (scanChunkGeneral + FlatLexerByteScanner.scanChunk)
		String refDirectExt = lexSha256(buildPartitionTestAtn(false, true, false), corpus, false, true, Token.DEFAULT_CHANNEL);
		ATN directExt = buildPartitionTestAtn(false, true, false);
		assertEquals(refDirectExt, lexSha256(directExt, corpus, false, false, Token.DEFAULT_CHANNEL));
		assertEquals(refDirectExt, lexSha256(directExt, corpus, true, false, Token.DEFAULT_CHANNEL));

		// Verify FlatLexerTable.hasKeywords() and stale-epoch STOP_SLOW guards across all scanners
		DFA dfa = compHidden.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl);
		assertTrue(tbl.hasKeywords());
		assertNotNull(tbl.resolveKeywordTable());
		// Directly drive scanChunkCompressedEmitHidden (keep=-1) & scanChunkCompressedExt (keep=0) on fresh table
		long[] liveOut = new long[256];
		LexerATNSimulator liveSim = new LexerATNSimulator(compHidden);
		long liveEmit = tbl.scanPage(input, liveOut, 0, liveSim, FlatLexerTable.packPageParams(0, 256, 3, -1));
		assertTrue((liveEmit & 0xFFFFL) > 5);
		liveSim.reset();
		long liveExt = tbl.scanPage(input, liveOut, 0, liveSim, FlatLexerTable.packPageParams(0, 256, 3, 0));
		assertTrue((liveExt & 0xFFFFL) > 5);

		// Also test scanChunkDirectSpaceTab, scanChunkCompressedExt, scanChunkCompressedEmitHidden,
		// scanChunkGeneral, and FlatLexerByteScanner.scanChunk directly on stale epoch (STOP_SLOW).
		DFA dfaDir = buildPartitionTestAtn(false, false, false).modeToDFA[0];
		lexSha256(dfaDir.atnStartState.atn, "if foo else bar return baz ", false, false, Token.DEFAULT_CHANNEL);
		FlatLexerTable dirTbl = FlatLexerTableBuilder.build(dfaDir, dfaDir.s0.get(), dfaDir.getClearEpoch(), 0);
		assertNotNull(dirTbl);
		assertTrue(dirTbl.hasKeywords());
		assertNotNull(dirTbl.directTrans);

		// Verify all keyword letters 'i','e','r' hit START_SELF_LOOP_BASE in dirTbl!
		short[] st = dirTbl.startTransTable();
		assertTrue("'i' must unlock START_SELF_LOOP_BASE", st['i'] > FlatLexerTable.START_SELF_LOOP_BASE);
		assertTrue("'e' must unlock START_SELF_LOOP_BASE", st['e'] > FlatLexerTable.START_SELF_LOOP_BASE);
		assertTrue("'r' must unlock START_SELF_LOOP_BASE", st['r'] > FlatLexerTable.START_SELF_LOOP_BASE);
		assertTrue("'f' must stay START_SELF_LOOP_BASE", st['f'] > FlatLexerTable.START_SELF_LOOP_BASE);

		// Bump DFA clearEpoch so tbl.resolveKeywordTable() returns null while hasKeywords() == true
		dfa.clear();
		assertNull(tbl.resolveKeywordTable());
		long[] out = new long[256];
		LexerATNSimulator sim = new LexerATNSimulator(compHidden);
		// CompressedExt (keep0)
		long rExt = tbl.scanPage(corpus, out, 0, sim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rExt >>> 16) & 0xFL));
		// CompressedEmitHidden (keep-1)
		long rEmit = tbl.scanPage(corpus, out, 0, sim, FlatLexerTable.packPageParams(0, 64, 3, -1));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rEmit >>> 16) & 0xFL));
		// General (flags = 0 disables fast ext/emit specializations)
		long rGen = tbl.scanPage(corpus, out, 0, sim, FlatLexerTable.packPageParams(0, 64, 0, 0));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rGen >>> 16) & 0xFL));
		// ByteScanner
		long rByte = FlatLexerByteScanner.scanPage(tbl, corpusBytes, ((long) corpusBytes.length) << 32, out, sim,
			FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rByte >>> 16) & 0xFL));

		dfaDir.clear();
		LexerATNSimulator dirSim = new LexerATNSimulator(dfaDir.atnStartState.atn);
		long rDir = dirTbl.scanPage("if foo", out, 0, dirSim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rDir >>> 16) & 0xFL));
	}

	@Test
	public void testComplexAndWalkKeywordPathsMultiLineAndNonSelfLoop() throws Exception {
		// Grammar where ID allows '\n' inside the token (multi-line KIND_PLAIN_KEYWORD -> handleComplexToken!)
		// AND has a 1-char '$' terminal branch plus 2-char [a-z][a-z]+ (so '$' hits TERM_NON_PLAIN_BASE
		// and [a-z] hits walkDirect/walkCompressed KIND_PLAIN_KEYWORD without START_SELF_LOOP_BASE!).
		ATN atn = new ATN(ATNType.LEXER, 12);
		atn.ruleToStartState = new RuleStartState[5];
		atn.ruleToStopState = new RuleStopState[5];
		atn.ruleToTokenType = new int[5];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState mode0 = addState(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", mode0);

		addLiteralRule(atn, mode0, 0, 1, "if");
		addLiteralRule(atn, mode0, 1, 2, "$");
		addLiteralRule(atn, mode0, 2, 5, FILLER_Z10);

		// Rule 3 (ID, type 3): '$' | [a-z\n]+  (multi-line + 1-char terminal '$')
		RuleStartState idStart = addState(atn, new RuleStartState(), 3);
		RuleStopState idStop = addState(atn, new RuleStopState(), 3);
		idStart.stopState = idStop;
		atn.ruleToStartState[3] = idStart;
		atn.ruleToStopState[3] = idStop;
		atn.ruleToTokenType[3] = 3;

		BasicBlockStartState choice = addState(atn, new BasicBlockStartState(), 3);
		BlockEndState choiceEnd = addState(atn, new BlockEndState(), 3);
		choice.endState = choiceEnd;
		choiceEnd.startState = choice;
		idStart.addTransition(new EpsilonTransition(choice));

		// Alt 1: '$' (1-char ACCEPT_TERMINAL -> KIND_PLAIN_KEYWORD!)
		BasicState dollarS = addState(atn, new BasicState(), 3);
		BasicState dollarE = addState(atn, new BasicState(), 3);
		choice.addTransition(new EpsilonTransition(dollarS));
		dollarS.addTransition(new AtomTransition(dollarE, '$'));
		dollarE.addTransition(new EpsilonTransition(choiceEnd));

		// Alt 2: [a-z\n]+ (multi-line -> LF self-loop -> NOT START_SELF_LOOP_BASE -> walkDirect + handleComplexToken!)
		PlusBlockStartState plus = addState(atn, new PlusBlockStartState(), 3);
		BlockEndState plusEnd = addState(atn, new BlockEndState(), 3);
		PlusLoopbackState loop = addState(atn, new PlusLoopbackState(), 3);
		plus.loopBackState = loop;
		plus.endState = plusEnd;
		plusEnd.startState = plus;
		BasicState body = addState(atn, new BasicState(), 3);
		BasicState after = addState(atn, new BasicState(), 3);
		IntervalSet idChars = new IntervalSet();
		idChars.add('a', 'z');
		idChars.add('\n');
		choice.addTransition(new EpsilonTransition(plus));
		plus.addTransition(new EpsilonTransition(body));
		body.addTransition(new SetTransition(after, idChars));
		after.addTransition(new EpsilonTransition(plusEnd));
		plusEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(plus));
		loop.addTransition(new EpsilonTransition(choiceEnd));
		choiceEnd.addTransition(new EpsilonTransition(idStop));
		mode0.addTransition(new EpsilonTransition(idStart));

		// Rule 4 (WS, type 4): ' '+ -> skip
		IntervalSet sp = new IntervalSet();
		sp.add(' ');
		addPlusSetRule(atn, mode0, 4, 4, sp, 0);
		atn.clearDFA();

		LexerKeywordTable kw = LexerKeywordTable.get(atn, 0);
		assertNotNull(kw);
		assertEquals(1, kw.classify("if", 0, 2));
		assertEquals(2, kw.classify("$", 0, 1));

		String sample = "$ if foo if\nbar $ if ";
		String ref = lexSha256(atn, sample, false, true, Token.DEFAULT_CHANNEL);
		assertEquals(ref, lexSha256(atn, sample, false, false, Token.DEFAULT_CHANNEL));
		assertEquals(ref, lexSha256(atn, sample, true, false, Token.DEFAULT_CHANNEL));

		// Build flat table directly and exercise walkDirect + handleComplexToken (String & byte[])
		DFA dfa = atn.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl);
		assertTrue(tbl.hasKeywords());
		// '$' is a 1-char KIND_PLAIN_KEYWORD terminal -> encoded via TERM_NON_PLAIN_BASE (< START_PLAIN_MIN)
		assertTrue(tbl.startTransTable()['$'] < FlatLexerTable.START_PLAIN_MIN);
		// 'i' has LF self-loop -> NOT START_SELF_LOOP_BASE -> routed through walkDirect
		assertTrue(tbl.startTransTable()['i'] > 0 && tbl.startTransTable()['i'] < FlatLexerTable.START_SELF_LOOP_BASE);

		long[] out = new long[64];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long rStr = tbl.scanPage(sample, out, 0, sim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		int wStr = (int) (rStr & 0xFFFFL);
		assertEquals(6, wStr);
		int[] expectedTypes = { 2, 1, 3, 3, 2, 1 };
		for (int i = 0; i < expectedTypes.length; i++) {
			int got = (int) ((out[i] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1;
			assertEquals("String token " + i, expectedTypes[i], got);
		}

		// Also verify General chunk scanner and byte[] scanner on the same table
		sim.reset();
		long rGen = tbl.scanPage(sample, out, 0, sim, FlatLexerTable.packPageParams(0, 64, 1, -1));
		assertEquals(6, (int) (rGen & 0xFFFFL));
		sim.reset();
		byte[] bytes = sample.getBytes(StandardCharsets.ISO_8859_1);
		long rByte = FlatLexerByteScanner.scanPage(tbl, bytes, ((long) bytes.length) << 32, out, sim,
			FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(6, (int) (rByte & 0xFFFFL));
		for (int i = 0; i < expectedTypes.length; i++) {
			int got = (int) ((out[i] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1;
			assertEquals("byte[] token " + i, expectedTypes[i], got);
		}

		// Exercise handleComplexToken with null kwTable (stale epoch) directly for String & byte[]
		dfa.clear();
		long cStr = FlatLexerTableSupport.handleComplexToken(tbl, "$ ", out, sim,
			(0L << 32) | FlatLexerTable.packPageParams(0, 64, 3, 0),
			FlatLexerTableSupport.encodeComplexInput(tbl.startTransTable()['$'], FlatLexerTable.WALK_LINE_BREAK));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((cStr >>> 16) & 0xFL));
		// Also exercise direct FlatLexerTableSupport.handleComplexToken on non-null kwTable + overflow (>255 len)
		StringBuilder longMultiLine = new StringBuilder(300);
		longMultiLine.append("if\n");
		for (int i = 0; i < 270; i++) {
			longMultiLine.append('a');
		}
		longMultiLine.append(' ');
		// Rebuild fresh table after clear
		lexSha256(atn, sample, false, false, Token.DEFAULT_CHANNEL);
		FlatLexerTable tbl2 = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl2);
		sim.reset();
		long ovfStr = tbl2.scanPage(longMultiLine.toString(), out, 0, sim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((ovfStr >>> 16) & 0xFL));
		sim.reset();
		byte[] ovfBytes = longMultiLine.toString().getBytes(StandardCharsets.ISO_8859_1);
		long ovfB = FlatLexerByteScanner.scanPage(tbl2, ovfBytes, ((long) ovfBytes.length) << 32, out, sim,
			FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((ovfB >>> 16) & 0xFL));
		// Verify byte[] handleComplexToken directly on stale epoch (kwTable == null -> STOP_SLOW << 16)
		dfa.clear();
		assertFalse(tbl2.resolveKeywordTable() != null);
		java.lang.reflect.Method byteComplex = FlatLexerByteScanner.class.getDeclaredMethod(
			"handleComplexToken", FlatLexerTable.class, byte[].class, long[].class,
			LexerATNSimulator.class, long.class, int.class, long.class);
		byteComplex.setAccessible(true);
		long staleByteComplex = ((Long) byteComplex.invoke(null, tbl2, "$ ".getBytes(StandardCharsets.ISO_8859_1),
			out, sim, (2L << 32), FlatLexerTable.packPageParams(0, 64, 3, 0),
			FlatLexerTableSupport.encodeComplexInput(tbl2.startTransTable()['$'], FlatLexerTable.WALK_LINE_BREAK))).longValue();
		assertEquals(((long) FlatLexerTable.STOP_SLOW) << 16, staleByteComplex);
	}

	@Test
	public void testNonSelfLoopWalkKeywordAcrossDirectCompressedExtAndEmitHidden() throws Exception {
		// ID : [a-z] [a-z]+ (first char lands in non-accepting state -> routes through walkDirect / walkCompressed
		// KIND_PLAIN_KEYWORD in scanChunkDirectSpaceTab, scanChunkCompressedExt, scanChunkCompressedEmitHidden,
		// scanChunkGeneral, and FlatLexerByteScanner.scanChunk!)
		String input = "if else foo bar if else baz ";
		StringBuilder big = new StringBuilder(input.length() * 40);
		for (int i = 0; i < 40; i++) {
			big.append(input);
		}
		String corpus = big.toString();

		// (a) Direct + space/tab skip -> scanChunkDirectSpaceTab walkDirect KIND_PLAIN_KEYWORD
		ATN dirAtn = buildTwoCharMinIdAtn(false, false, false);
		assertEquals(
			lexSha256(buildTwoCharMinIdAtn(false, false, false), corpus, false, true, Token.DEFAULT_CHANNEL),
			lexSha256(dirAtn, corpus, false, false, Token.DEFAULT_CHANNEL));
		assertEquals(
			lexSha256(buildTwoCharMinIdAtn(false, false, false), corpus, true, true, Token.DEFAULT_CHANNEL),
			lexSha256(dirAtn, corpus, true, false, Token.DEFAULT_CHANNEL));

		// (b) Compressed + hidden channel -> scanChunkCompressedExt (keep 0) & scanChunkCompressedEmitHidden (keep -1)
		ATN compAtn = buildTwoCharMinIdAtn(true, true, true);
		assertEquals(
			lexSha256(buildTwoCharMinIdAtn(true, true, true), corpus, false, true, Token.DEFAULT_CHANNEL),
			lexSha256(compAtn, corpus, false, false, Token.DEFAULT_CHANNEL));
		assertEquals(
			lexSha256(buildTwoCharMinIdAtn(true, true, true), corpus, false, true, -1),
			lexSha256(compAtn, corpus, false, false, -1));
		assertEquals(
			lexSha256(buildTwoCharMinIdAtn(true, true, true), corpus, true, true, -1),
			lexSha256(compAtn, corpus, true, false, -1));

		// Directly exercise walkDirect / walkCompressed KIND_PLAIN_KEYWORD in all 3 specialized String chunk loops
		long[] out = new long[64];
		DFA dirDfa = dirAtn.modeToDFA[0];
		FlatLexerTable dirTbl = FlatLexerTableBuilder.build(dirDfa, dirDfa.s0.get(), dirDfa.getClearEpoch(), 0);
		assertNotNull(dirTbl);
		assertNotNull(dirTbl.directTrans);
		LexerATNSimulator dirSim = new LexerATNSimulator(dirAtn);
		long rDir = dirTbl.scanPage(input, out, 0, dirSim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(7, (int) (rDir & 0xFFFFL));
		assertEquals(1, (int) ((out[0] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // if
		assertEquals(2, (int) ((out[1] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // else
		assertEquals(3, (int) ((out[2] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // foo

		DFA compDfa = compAtn.modeToDFA[0];
		FlatLexerTable compTbl = FlatLexerTableBuilder.build(compDfa, compDfa.s0.get(), compDfa.getClearEpoch(), 0);
		assertNotNull(compTbl);
		assertNull(compTbl.directTrans);
		LexerATNSimulator compSim = new LexerATNSimulator(compAtn);
		long rCompExt = compTbl.scanPage(input, out, 0, compSim, FlatLexerTable.packPageParams(0, 64, 3, 0));
		assertEquals(7, (int) (rCompExt & 0xFFFFL));
		assertEquals(1, (int) ((out[0] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1);
		assertEquals(2, (int) ((out[1] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1);
		assertEquals(3, (int) ((out[2] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1);
		compSim.reset();
		long rCompEmit = compTbl.scanPage(input, out, 0, compSim, FlatLexerTable.packPageParams(0, 64, 3, -1));
		assertEquals(14, (int) (rCompEmit & 0xFFFFL));
		assertEquals(1, (int) ((out[0] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // if
		assertEquals(4, (int) ((out[1] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // WS hidden
		assertEquals(2, (int) ((out[2] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1); // else
	}

	private static ATN buildTwoCharMinIdAtn(boolean forceCompressed, boolean extendedWs, boolean hiddenWs) {
		int extra = forceCompressed ? 45 : 0;
		int total = 5 + extra;
		ATN atn = new ATN(ATNType.LEXER, total + 10);
		atn.ruleToStartState = new RuleStartState[total];
		atn.ruleToStopState = new RuleStopState[total];
		atn.ruleToTokenType = new int[total];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN) };
		TokensStartState m0 = addState(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		addLiteralRule(atn, m0, 0, 1, "if");
		addLiteralRule(atn, m0, 1, 2, "else");
		addLiteralRule(atn, m0, 2, 5, FILLER_Z10);

		// Rule 3: ID : [a-z] [a-z]+ (length >= 2 -> 1st state is non-accepting -> forces walkDirect / walkCompressed!)
		RuleStartState idStart = addState(atn, new RuleStartState(), 3);
		RuleStopState idStop = addState(atn, new RuleStopState(), 3);
		idStart.stopState = idStop;
		atn.ruleToStartState[3] = idStart;
		atn.ruleToStopState[3] = idStop;
		atn.ruleToTokenType[3] = 3;
		BasicState afterFirst = addState(atn, new BasicState(), 3);
		PlusBlockStartState blk = addState(atn, new PlusBlockStartState(), 3);
		BlockEndState end = addState(atn, new BlockEndState(), 3);
		PlusLoopbackState loop = addState(atn, new PlusLoopbackState(), 3);
		blk.loopBackState = loop;
		blk.endState = end;
		end.startState = blk;
		BasicState body = addState(atn, new BasicState(), 3);
		BasicState after = addState(atn, new BasicState(), 3);
		idStart.addTransition(new RangeTransition(afterFirst, 'a', 'z'));
		afterFirst.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(body));
		body.addTransition(new RangeTransition(after, 'a', 'z'));
		after.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(idStop));
		m0.addTransition(new EpsilonTransition(idStart));

		IntervalSet ws = new IntervalSet();
		ws.add(' ');
		ws.add('\t');
		if (extendedWs) {
			ws.add('\r');
			ws.add('\n');
		}
		addPlusSetRule(atn, m0, 4, 4, ws, hiddenWs ? 1 : 0);
		for (int i = 0; i < extra; i++) {
			addLiteralRule(atn, m0, 5 + i, 6 + i, "@" + (char) ('0' + (i % 10)) + (char) ('a' + (i / 10)));
		}
		atn.clearDFA();
		return atn;
	}
}
