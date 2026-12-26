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
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive unit tests for {@code F01b} ({@link FlatLexerHopcroftMinimizer}
 * and its integration into {@link FlatLexerTableBuilder}): state-count
 * shrinkage and SHA-256 bit-identity on {@code > 128}-non-terminal lexers,
 * {@code EDGE_MISS} vs {@code EDGE_ERROR} non-merging soundness, metadata
 * separation ({@code FLAG_EOF_ERROR}, {@code KIND_*}, {@code KIND_PLAIN_KEYWORD},
 * channels, terminals vs non-terminals), strip &rarr; refine &rarr; re-partition
 * &rarr; recompute invariants ({@code ds0 == 1}, self-loops,
 * {@code FLAG_SEALED_EXIT}, {@code startTrans}, {@code fastHiddenEmitWord}),
 * and {@code numNonTerminal <= 128} zero-cost bypass.
 */
public class TestF01bFlatLexerHopcroftMinimizer {

	private static final class SyntheticLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;

		SyntheticLexer(ATN atn, CharStream input, String[] ruleNames, boolean useFlat) {
			super(input);
			this.atn = atn;
			this.ruleNames = ruleNames;
			this._interp = useFlat
				? new LexerATNSimulator(this, atn)
				: new LexerATNSimulator(this, atn) { };
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "SyntheticF01b.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static <T extends ATNState> T addState(ATN atn, T state, int ruleIndex) {
		state.ruleIndex = ruleIndex;
		atn.addState(state);
		return state;
	}

	private static void addLiteralRule(ATN atn, TokensStartState ms, int ruleIdx, int tokenType, String lit) {
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		ATNState cur = start;
		for (int i = 0; i < lit.length(); i++) {
			BasicState next = addState(atn, new BasicState(), ruleIdx);
			cur.addTransition(new AtomTransition(next, lit.charAt(i)));
			cur = next;
		}
		cur.addTransition(new EpsilonTransition(stop));
		ms.addTransition(new EpsilonTransition(start));
	}

	/**
	 * Adds a rule matching {@code prefix + tailLit + [0-9]+} where {@code prefix}
	 * is a 2-char literal; creating many such rules with the same {@code tokenType}
	 * and identical tail produces redundant equivalent DFA suffixes ideal for Hopcroft.
	 */
	private static void addPrefixedTailRule(ATN atn, TokensStartState ms, int ruleIdx, int tokenType,
											String prefix, String tailLit, IntervalSet tailLoop, int actionIdx)
	{
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		ATNState cur = start;
		for (int i = 0; i < prefix.length(); i++) {
			BasicState next = addState(atn, new BasicState(), ruleIdx);
			cur.addTransition(new AtomTransition(next, prefix.charAt(i)));
			cur = next;
		}
		for (int i = 0; i < tailLit.length(); i++) {
			BasicState next = addState(atn, new BasicState(), ruleIdx);
			cur.addTransition(new AtomTransition(next, tailLit.charAt(i)));
			cur = next;
		}
		if (tailLoop != null) {
			PlusBlockStartState blk = addState(atn, new PlusBlockStartState(), ruleIdx);
			BlockEndState end = addState(atn, new BlockEndState(), ruleIdx);
			PlusLoopbackState loop = addState(atn, new PlusLoopbackState(), ruleIdx);
			blk.loopBackState = loop;
			blk.endState = end;
			end.startState = blk;
			BasicState body = addState(atn, new BasicState(), ruleIdx);
			BasicState after = addState(atn, new BasicState(), ruleIdx);
			cur.addTransition(new EpsilonTransition(blk));
			blk.addTransition(new EpsilonTransition(body));
			body.addTransition(new SetTransition(after, tailLoop));
			after.addTransition(new EpsilonTransition(end));
			end.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			cur = loop;
		}
		if (actionIdx >= 0) {
			BasicState preAct = addState(atn, new BasicState(), ruleIdx);
			cur.addTransition(new EpsilonTransition(preAct));
			preAct.addTransition(new ActionTransition(stop, ruleIdx, actionIdx, false));
		}
		else {
			cur.addTransition(new EpsilonTransition(stop));
		}
		ms.addTransition(new EpsilonTransition(start));
	}

	private static void addPlusSetRule(ATN atn, TokensStartState ms, int ruleIdx, int tokenType,
									   IntervalSet first, IntervalSet rest, int actionIdx)
	{
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		BasicState afterFirst = addState(atn, new BasicState(), ruleIdx);
		start.addTransition(new SetTransition(afterFirst, first));
		StarLoopEntryState le = addState(atn, new StarLoopEntryState(), ruleIdx);
		StarBlockStartState body = addState(atn, new StarBlockStartState(), ruleIdx);
		BlockEndState be = addState(atn, new BlockEndState(), ruleIdx);
		StarLoopbackState lb = addState(atn, new StarLoopbackState(), ruleIdx);
		LoopEndState end = addState(atn, new LoopEndState(), ruleIdx);
		body.endState = be;
		end.loopBackState = lb;
		afterFirst.addTransition(new EpsilonTransition(le));
		le.addTransition(new EpsilonTransition(body));
		le.addTransition(new EpsilonTransition(end));
		body.addTransition(new SetTransition(be, rest));
		be.addTransition(new EpsilonTransition(lb));
		lb.addTransition(new EpsilonTransition(le));
		if (actionIdx >= 0) {
			BasicState preAct = addState(atn, new BasicState(), ruleIdx);
			end.addTransition(new EpsilonTransition(preAct));
			preAct.addTransition(new ActionTransition(stop, ruleIdx, actionIdx, false));
		}
		else {
			end.addTransition(new EpsilonTransition(stop));
		}
		ms.addTransition(new EpsilonTransition(start));
	}

	private static void addLineCommentRule(ATN atn, TokensStartState ms, int ruleIdx, int tokenType, int actionIdx) {
		RuleStartState start = addState(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = addState(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		BasicState s1 = addState(atn, new BasicState(), ruleIdx);
		BasicState s2 = addState(atn, new BasicState(), ruleIdx);
		StarLoopEntryState le = addState(atn, new StarLoopEntryState(), ruleIdx);
		StarBlockStartState body = addState(atn, new StarBlockStartState(), ruleIdx);
		BlockEndState be = addState(atn, new BlockEndState(), ruleIdx);
		StarLoopbackState lb = addState(atn, new StarLoopbackState(), ruleIdx);
		LoopEndState end = addState(atn, new LoopEndState(), ruleIdx);
		body.endState = be;
		end.loopBackState = lb;
		start.addTransition(new AtomTransition(s1, '/'));
		s1.addTransition(new AtomTransition(s2, '/'));
		s2.addTransition(new EpsilonTransition(le));
		le.addTransition(new EpsilonTransition(body));
		le.addTransition(new EpsilonTransition(end));
		IntervalSet nl = new IntervalSet();
		nl.add('\r');
		nl.add('\n');
		body.addTransition(new NotSetTransition(be, nl));
		be.addTransition(new EpsilonTransition(lb));
		lb.addTransition(new EpsilonTransition(le));
		BasicState preAct = addState(atn, new BasicState(), ruleIdx);
		end.addTransition(new EpsilonTransition(preAct));
		preAct.addTransition(new ActionTransition(stop, ruleIdx, actionIdx, false));
		ms.addTransition(new EpsilonTransition(start));
	}

	private static void finalizeAtn(ATN atn, TokensStartState ms) {
		atn.defineDecisionState(ms);
		for (ATNState st : atn.states) {
			if (st instanceof org.antlr.v4.runtime.atn.DecisionState && st != ms) {
				atn.defineDecisionState((org.antlr.v4.runtime.atn.DecisionState) st);
			}
		}
		atn.modeToDFA = new DFA[] { new DFA(ms, 0) };
	}

	private static CodePointCharStream byteStream(String s) {
		byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
		CodePointBuffer buf = CodePointBuffer.withBytes(ByteBuffer.wrap(bytes));
		return CodePointCharStream.fromBuffer(buf);
	}

	private static String digestTokens(ATN atn, String[] ruleNames, CharStream input,
									   boolean useFlat, int keepChannel) throws Exception
	{
		SyntheticLexer lexer = new SyntheticLexer(atn, input, ruleNames, useFlat);
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		if (keepChannel >= 0) {
			CommonTokenStream cts = new CommonTokenStream(lexer, keepChannel);
			cts.fill();
			for (Token tok : cts.getTokens()) {
				String rec = tok.getType() + "|" + tok.getChannel() + "|" + tok.getStartIndex() + "|"
					+ tok.getStopIndex() + "|" + tok.getLine() + "|" + tok.getCharPositionInLine() + "|"
					+ tok.getText() + "\n";
				md.update(rec.getBytes(StandardCharsets.UTF_8));
			}
		}
		else {
			while (true) {
				Token tok = lexer.nextToken();
				String rec = tok.getType() + "|" + tok.getChannel() + "|" + tok.getStartIndex() + "|"
					+ tok.getStopIndex() + "|" + tok.getLine() + "|" + tok.getCharPositionInLine() + "|"
					+ tok.getText() + "\n";
				md.update(rec.getBytes(StandardCharsets.UTF_8));
				if (tok.getType() == Token.EOF) {
					break;
				}
			}
		}
		byte[] hash = md.digest();
		StringBuilder hex = new StringBuilder(64);
		for (byte b : hash) {
			hex.append(String.format("%02x", b & 0xFF));
		}
		return hex.toString();
	}

	/**
	 * Builds a realistic large lexer ATN whose warmed DFA has {@code > 128}
	 * non-terminal states with redundant equivalent suffixes, duplicate terminals,
	 * factored keywords ({@code KIND_PLAIN_KEYWORD}), hidden channel whitespace
	 * ({@code resolveFastHiddenEmitWord}), skip comments, and a {@code KIND_SLOW}
	 * high-type token, and verifies Hopcroft shrinkage plus 100% SHA-256 parity
	 * across String and byte[] streams and both keepChannel modes.
	 */
	@Test
	public void testLargeRedundantLexerShrinksAndMatchesUnminimizedSha256() throws Exception {
		// 14 keywords + ID + 36 redundant-suffix code rules (each 5 states -> ~180 redundant states)
		// + 10 duplicate-terminal tag rules + WS(hidden) + COMMENT(skip) + SLOW(type 1100) + SEMI
		final String[] keywords = {
			"if", "else", "while", "for", "return", "break", "continue",
			"class", "void", "public", "private", "static", "final", "true"
		};
		final int numCodeRules = 36;
		final int numTagRules = 10;
		final int totalRules = keywords.length + 1 + numCodeRules + numTagRules + 4;
		final int T_ID = keywords.length + 1;
		final int T_CODE = T_ID + 1;
		final int T_TAG = T_ID + 2;
		final int T_WS = T_ID + 3;
		final int T_COMMENT = T_ID + 4;
		final int T_SLOW = 1100; // > MAX_COMPACT_PLAIN_TYPE -> KIND_SLOW
		final int T_SEMI = T_ID + 5;

		ATN atn = new ATN(ATNType.LEXER, T_SLOW);
		TokensStartState ms = addState(atn, new TokensStartState(), -1);
		atn.modeToStartState.add(ms);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		atn.lexerActions = new LexerAction[] {
			new LexerChannelAction(Token.HIDDEN_CHANNEL),
			LexerSkipAction.INSTANCE
		};

		String[] ruleNames = new String[totalRules];
		int r = 0;
		for (int i = 0; i < keywords.length; i++, r++) {
			addLiteralRule(atn, ms, r, i + 1, keywords[i]);
			ruleNames[r] = "KW_" + i;
		}
		IntervalSet idStart = new IntervalSet();
		idStart.add('a', 'z');
		idStart.add('A', 'Z');
		idStart.add('_');
		IntervalSet idPart = new IntervalSet(idStart);
		idPart.add('0', '9');
		addPlusSetRule(atn, ms, r, T_ID, idStart, idPart, -1);
		ruleNames[r++] = "ID";

		// 36 distinct 2-char prefixes "@a".."@z", "@0".."@9" each followed by ":xyz" + [0-9]+
		// -> all 36 suffixes are completely equivalent non-terminal chains!
		IntervalSet digits = IntervalSet.of('0', '9');
		String prefixChars = "abcdefghijklmnopqrstuvwxyz0123456789";
		for (int i = 0; i < numCodeRules; i++, r++) {
			addPrefixedTailRule(atn, ms, r, T_CODE, "@" + prefixChars.charAt(i), ":xyz", digits, -1);
			ruleNames[r] = "CODE_" + i;
		}

		// 10 distinct 2-char terminal literals "$0!" .. "$9!" all yielding T_TAG terminal states!
		for (int i = 0; i < numTagRules; i++, r++) {
			addLiteralRule(atn, ms, r, T_TAG, "$" + i + "!");
			ruleNames[r] = "TAG_" + i;
		}

		// WS -> channel(HIDDEN) (tests resolveFastHiddenEmitWord + LF/CR self-loop recomputation)
		IntervalSet ws = new IntervalSet();
		ws.add(' ');
		ws.add('\t');
		ws.add('\r');
		ws.add('\n');
		addPlusSetRule(atn, ms, r, T_WS, ws, ws, 0);
		ruleNames[r++] = "WS";

		// COMMENT -> skip
		addLineCommentRule(atn, ms, r, T_COMMENT, 1);
		ruleNames[r++] = "COMMENT";

		// SLOW -> type 1100
		addPrefixedTailRule(atn, ms, r, T_SLOW, "#", "", digits, -1);
		ruleNames[r++] = "SLOW";

		// SEMI
		addLiteralRule(atn, ms, r, T_SEMI, ";");
		ruleNames[r++] = "SEMI";

		finalizeAtn(atn, ms);

		// Build a comprehensive corpus exercising every branch, keywords, IDs, CRLF/LF/CR, Unicode boundary, and EOF.
		StringBuilder sb = new StringBuilder(8192);
		for (int i = 0; i < numCodeRules; i++) {
			sb.append('@').append(prefixChars.charAt(i)).append(":xyz").append(100 + i).append("; ");
		}
		for (int i = 0; i < numTagRules; i++) {
			sb.append('$').append(i).append("! ");
		}
		for (String kw : keywords) {
			sb.append(kw).append(' ').append(kw).append("Var ");
		}
		sb.append("#42; // comment body\r\n");
		sb.append("alpha123\t\r\nwhile\nreturn\r@a:xyz7; $3! #999");
		String asciiCorpus = sb.toString();

		// Warm up the DFA thoroughly (live DFA builds > 128 non-terminal states).
		DFA dfa = atn.modeToDFA[0];
		String oracleAllStr = digestTokens(atn, ruleNames, CharStreams.fromString(asciiCorpus), false, -1);
		String oracleCh0Str = digestTokens(atn, ruleNames, CharStreams.fromString(asciiCorpus), false, 0);
		String oracleAllBytes = digestTokens(atn, ruleNames, byteStream(asciiCorpus), false, -1);

		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);
		int rawDfaStates = dfa.stateCount();
		assertTrue("Expected > 160 raw DFA states to trigger Hopcroft (> 128 non-terminals), got " + rawDfaStates,
			rawDfaStates > 160);

		// Build minimized FlatLexerTable directly and verify dramatic shrinkage + B1/ds0/hidden invariants.
		FlatLexerTable flat = FlatLexerTableBuilder.build(dfa, ds0, dfa.getClearEpoch(), 0);
		assertNotNull(flat);
		int minTotalStates = flat.stateMeta.length - 1;
		int minNonTerminal = (flat.selfMasks.length >> 1) - 1;
		assertTrue("Expected Hopcroft to shrink states dramatically: raw=" + rawDfaStates + " min=" + minTotalStates,
			minTotalStates < rawDfaStates / 2);
		assertTrue("Expected non-terminal count < 60 after merging 36 equivalent 5-state suffixes, got " + minNonTerminal,
			minNonTerminal < 60);
		assertEquals("ds0 must remain pinned at id=1 with KIND_NONE",
			FlatLexerTable.KIND_NONE,
			(flat.stateMeta[1] >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK);
		assertTrue("Expected KIND_PLAIN_KEYWORD preserved after Hopcroft", flat.hasKeywords());
		assertNotEquals("Expected resolveFastHiddenEmitWord recomputed after Hopcroft", 0, flat.fastHiddenEmitWord);
		for (int tId = minNonTerminal + 1; tId <= minTotalStates; tId++) {
			assertTrue("Every terminal state must carry FLAG_EOF_ERROR",
				(flat.stateMeta[tId] & FlatLexerTable.FLAG_EOF_ERROR) != 0);
		}

		// Verify 100% SHA-256 bit-identity running through FlatLexerTable (String + byte[], keepChannel -1 & 0).
		// Repeat enough runs to ensure FlatLexerTable is built and active inside DFA.
		for (int i = 0; i < 4; i++) {
			assertEquals(oracleAllStr, digestTokens(atn, ruleNames, CharStreams.fromString(asciiCorpus), true, -1));
			assertEquals(oracleCh0Str, digestTokens(atn, ruleNames, CharStreams.fromString(asciiCorpus), true, 0));
			assertEquals(oracleAllBytes, digestTokens(atn, ruleNames, byteStream(asciiCorpus), true, -1));
		}

		// Also verify Unicode boundary ("if\u00e9" must not misclassify as keyword; bails cleanly to live DFA).
		String uniCorpus = asciiCorpus + " if\u00e9 @a:xyz5";
		assertEquals(
			digestTokens(atn, ruleNames, CharStreams.fromString(uniCorpus), false, -1),
			digestTokens(atn, ruleNames, CharStreams.fromString(uniCorpus), true, -1));
		assertEquals(
			digestTokens(atn, ruleNames, byteStream(uniCorpus), false, -1),
			digestTokens(atn, ruleNames, byteStream(uniCorpus), true, -1));
	}

	/**
	 * Verifies that {@code EDGE_MISS} and {@code EDGE_ERROR} are strictly distinct
	 * sink classes in Hopcroft refinement, both at the unit level and end-to-end
	 * on a partially warmed {@code > 128}-non-terminal DFA where a cold edge is
	 * encountered only after minimization.
	 */
	@Test
	public void testEdgeMissVsEdgeErrorNeverMerged() throws Exception {
		// 1. Direct table test: states 2 and 3 have identical metadata and 127 identical
		// transitions, differing ONLY on 'z' (state 2 -> EDGE_ERROR, state 3 -> EDGE_MISS).
		int numNonTerm = 4;
		int numStates = 4;
		short[] raw = new short[(numNonTerm + 1) << 7];
		int[] meta = new int[numStates + 1];
		int plain1 = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		meta[1] = FlatLexerTable.KIND_NONE;
		meta[2] = plain1;
		meta[3] = plain1;
		meta[4] = plain1; // exact duplicate of state 2 -> MUST merge with state 2 (not state 3)
		raw[(1 << 7) | 'a'] = 2;
		raw[(1 << 7) | 'b'] = 3;
		raw[(1 << 7) | 'c'] = 4;
		raw[(2 << 7) | 'z'] = FlatLexerTable.EDGE_ERROR;
		raw[(3 << 7) | 'z'] = FlatLexerTable.EDGE_MISS;
		raw[(4 << 7) | 'z'] = FlatLexerTable.EDGE_ERROR;

		FlatLexerHopcroftMinimizer.Result res = FlatLexerHopcroftMinimizer.minimize(raw, meta, numNonTerm, numStates);
		assertNotNull("Expected states 2 and 4 to merge", res);
		assertEquals("States 2 and 4 merge, while state 3 (EDGE_MISS) MUST remain distinct", 3, res.numNonTerminal);
		int idA = res.raw[(1 << 7) | 'a'];
		int idB = res.raw[(1 << 7) | 'b'];
		int idC = res.raw[(1 << 7) | 'c'];
		assertEquals("Equivalent EDGE_ERROR states 'a' and 'c' should merge", idA, idC);
		assertNotEquals("EDGE_ERROR state 'a' and EDGE_MISS state 'b' MUST NOT merge", idA, idB);
		assertEquals(FlatLexerTable.EDGE_ERROR, res.raw[(idA << 7) | 'z']);
		assertEquals(FlatLexerTable.EDGE_MISS, res.raw[(idB << 7) | 'z']);
		assertEquals("State with EDGE_MISS must not gain FLAG_SEALED_EXIT",
			0, res.meta[idB] & FlatLexerTable.FLAG_SEALED_EXIT);

		// 2. End-to-end live DFA (> 128 non-terminals): build rules where prefix "@a".."@z"
		// match ":xyz" (type 1) EXCEPT "@m" ALSO has a longer rule "@m:xyz!" (type 2).
		// Warm ONLY ":xyz" without '!' so "@m:xyz" has EDGE_MISS on '!' while "@a:xyz"
		// sees "@a:xyz " -> ERROR on ' ' (and we warm '!' on "@a:xyz!" to materialize EDGE_ERROR on '!' for "@a"!).
		final int numPrefixes = 36;
		final int totalRules = numPrefixes + 3; // 36 code rules + special "@m:xyz!" + WS + BANG
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState ms = addState(atn, new TokensStartState(), -1);
		atn.modeToStartState.add(ms);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		String[] ruleNames = new String[totalRules];
		String pChars = "abcdefghijklmnopqrstuvwxyz0123456789";
		int r = 0;
		for (int i = 0; i < numPrefixes; i++, r++) {
			addPrefixedTailRule(atn, ms, r, 1, "@" + pChars.charAt(i), ":xyz", null, -1);
			ruleNames[r] = "C_" + i;
		}
		addLiteralRule(atn, ms, r, 2, "@m:xyz!");
		ruleNames[r++] = "SPECIAL_M";
		addLiteralRule(atn, ms, r, 3, "!");
		ruleNames[r++] = "BANG";
		IntervalSet ws = IntervalSet.of(' ');
		addPlusSetRule(atn, ms, r, 4, ws, ws, 0);
		ruleNames[r++] = "WS";
		finalizeAtn(atn, ms);

		// Warm all 36 prefixes with ' ' AND materialize EDGE_ERROR on '!' for "@a:xyz" ONLY
		// (never showing '!' after "@m:xyz" so "@m:xyz" retains EDGE_MISS on '!'!).
		StringBuilder warm = new StringBuilder();
		for (int i = 0; i < numPrefixes; i++) {
			warm.append('@').append(pChars.charAt(i)).append(":xyz ");
		}
		warm.append("@a:xyz! ");
		digestTokens(atn, ruleNames, CharStreams.fromString(warm.toString()), false, -1);

		DFA dfa = atn.modeToDFA[0];
		FlatLexerTable flat = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(flat);
		assertTrue("Expected Hopcroft shrinkage on > 128-non-terminal partial DFA",
			flat.stateMeta.length - 1 < dfa.stateCount());

		// Now feed the unseen cold input "@m:xyz! @a:xyz!": "@m:xyz!" MUST bail on EDGE_MISS
		// and produce token type 2 (NOT type 1 + type 3!).
		String coldProbe = "@m:xyz! @a:xyz!";
		String oracle = digestTokens(atn, ruleNames, CharStreams.fromString(coldProbe), false, -1);
		// Build a fresh partial DFA and install/run flat scanner before coldProbe sees "@m:xyz!"
		ATN atn2 = new ATN(ATNType.LEXER, 10);
		TokensStartState ms2 = addState(atn2, new TokensStartState(), -1);
		atn2.modeToStartState.add(ms2);
		atn2.ruleToStartState = new RuleStartState[totalRules];
		atn2.ruleToStopState = new RuleStopState[totalRules];
		atn2.ruleToTokenType = new int[totalRules];
		atn2.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		r = 0;
		for (int i = 0; i < numPrefixes; i++, r++) {
			addPrefixedTailRule(atn2, ms2, r, 1, "@" + pChars.charAt(i), ":xyz", null, -1);
		}
		addLiteralRule(atn2, ms2, r++, 2, "@m:xyz!");
		addLiteralRule(atn2, ms2, r++, 3, "!");
		addPlusSetRule(atn2, ms2, r++, 4, ws, ws, 0);
		finalizeAtn(atn2, ms2);
		for (int i = 0; i < 4; i++) {
			digestTokens(atn2, ruleNames, CharStreams.fromString(warm.toString()), true, -1);
		}
		assertEquals("Cold EDGE_MISS after Hopcroft must match unminimized oracle bit-for-bit",
			oracle, digestTokens(atn2, ruleNames, CharStreams.fromString(coldProbe), true, -1));
	}

	/**
	 * Verifies every semantic metadata axis ({@code FLAG_EOF_ERROR}, {@code KIND_*},
	 * {@code type}, {@code channel}, terminal vs non-terminal disjointness),
	 * terminal deduplication, {@code ds0 == 1} pinning (even when merged with
	 * another {@code KIND_NONE} state), and stripping of stale self-loop/sealed flags.
	 */
	@Test
	public void testMetadataSeparationTerminalMergeDs0PinAndStaleFlagStrip() {
		int numNonTerm = 10;
		int numStates = 13; // terminals: 11, 12, 13 (11 & 12 identical, 13 distinct)
		short[] raw = new short[(numNonTerm + 1) << 7];
		int[] meta = new int[numStates + 1];

		int plain1Eof = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		int plain1NoEof = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;
		int plain2Eof = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 2 | FlatLexerTable.FLAG_EOF_ERROR;
		int kw1Eof = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		int ch1Eof = (1 << FlatLexerTable.META_CHANNEL_SHIFT) | (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		int ch2Eof = (2 << FlatLexerTable.META_CHANNEL_SHIFT) | (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		int skip1Eof = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		int slowEof = (FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR;

		meta[1] = FlatLexerTable.KIND_NONE; // ds0
		meta[2] = FlatLexerTable.KIND_NONE; // equivalent to ds0 -> merges with ds0 and stays pinned at id=1!
		meta[3] = plain1Eof | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_LF_SELF_LOOP; // stale flags stripped
		meta[4] = plain1Eof | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP; // merges with 3!
		meta[5] = plain1NoEof; // differs ONLY in FLAG_EOF_ERROR -> distinct!
		meta[6] = plain2Eof;   // differs ONLY in type -> distinct!
		meta[7] = kw1Eof;      // differs ONLY in KIND_PLAIN_KEYWORD -> distinct!
		meta[8] = ch1Eof;      // channel 1 -> distinct!
		meta[9] = ch2Eof;      // channel 2 -> distinct!
		meta[10] = slowEof;    // KIND_SLOW -> distinct!
		// Terminals 11, 12 (identical plain1Eof — MUST merge with each other, NEVER with non-terminal 3/4!),
		// Terminal 13 (skip1Eof — distinct terminal)
		meta[11] = plain1Eof;
		meta[12] = plain1Eof;
		meta[13] = skip1Eof;

		// Give states 1 & 2 identical transitions to every state & terminal
		for (int id : new int[] { 1, 2 }) {
			raw[(id << 7) | '0'] = 2;  // becomes self-loop on id=1 after merging 1 & 2!
			raw[(id << 7) | 'a'] = 3;
			raw[(id << 7) | 'b'] = 4;
			raw[(id << 7) | 'c'] = 5;
			raw[(id << 7) | 'd'] = 6;
			raw[(id << 7) | 'e'] = 7;
			raw[(id << 7) | 'f'] = 8;
			raw[(id << 7) | 'g'] = 9;
			raw[(id << 7) | 'h'] = 10;
			raw[(id << 7) | 'x'] = (short) -(11 + 1);
			raw[(id << 7) | 'y'] = (short) -(12 + 1);
			raw[(id << 7) | 'z'] = (short) -(13 + 1);
		}
		// Give 3 & 4 identical transitions (3 -'p'-> 4, 4 -'p'-> 4, plus 'Q' >= 64 -> 3)
		// so merging 3 & 4 creates a brand-new sealed self-loop on 'p' (hi) & '1' (lo)!
		raw[(3 << 7) | '1'] = 4;
		raw[(4 << 7) | '1'] = 3;
		raw[(3 << 7) | 'p'] = 4;
		raw[(4 << 7) | 'p'] = 4;
		// State 8 has '\n' self-loop (LF), state 9 has '\r' self-loop (CR), state 10 has 's' self-loop (KIND_SLOW)
		raw[(8 << 7) | '\n'] = 8;
		raw[(9 << 7) | '\r'] = 9;
		raw[(10 << 7) | 's'] = 10;
		// State 5 has '5' self-loop without FLAG_EOF_ERROR -> must NOT be sealed!
		raw[(5 << 7) | '5'] = 5;

		FlatLexerHopcroftMinimizer.Result res = FlatLexerHopcroftMinimizer.minimize(raw, meta, numNonTerm, numStates);
		assertNotNull(res);
		// Non-terminals: {1,2}, {3,4}, {5}, {6}, {7}, {8}, {9}, {10} -> 8 non-terminals
		// Terminals: {11,12}, {13} -> 2 terminals; total = 10 states
		assertEquals(8, res.numNonTerminal);
		assertEquals(10, res.numStates);

		// ds0 pinned to id=1, self-loops on '0', KIND_NONE so NOT FLAG_SEALED_EXIT
		assertEquals(1, res.raw[(1 << 7) | '0']);
		assertTrue((res.meta[1] & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0);
		assertEquals(0, res.meta[1] & FlatLexerTable.FLAG_SEALED_EXIT);
		assertEquals(1L << '0', res.selfMasks[1 << 1]);

		// States 3 & 4 merged into one sealed state with '1' in lo and 'p' in hi
		int id34 = res.raw[(1 << 7) | 'a'];
		assertEquals(id34, res.raw[(1 << 7) | 'b']);
		assertTrue(id34 > 0 && id34 <= res.numNonTerminal);
		assertEquals(1L << '1', res.selfMasks[id34 << 1]);
		assertEquals(1L << ('p' - 64), res.selfMasks[(id34 << 1) | 1]);
		assertTrue("Merged {3,4} must gain FLAG_HAS_SELF_LOOP", (res.meta[id34] & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0);
		assertTrue("Merged {3,4} must gain FLAG_SEALED_EXIT", (res.meta[id34] & FlatLexerTable.FLAG_SEALED_EXIT) != 0);
		assertEquals("Stale LF/CR bits must stay cleared",
			0, res.meta[id34] & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP));

		// State 5 (no FLAG_EOF_ERROR), 6 (type 2), 7 (keyword), 8 (LF), 9 (CR), 10 (KIND_SLOW) all remain distinct
		int id5 = res.raw[(1 << 7) | 'c'];
		int id6 = res.raw[(1 << 7) | 'd'];
		int id7 = res.raw[(1 << 7) | 'e'];
		int id8 = res.raw[(1 << 7) | 'f'];
		int id9 = res.raw[(1 << 7) | 'g'];
		int id10 = res.raw[(1 << 7) | 'h'];
		int[] distinct = { 1, id34, id5, id6, id7, id8, id9, id10 };
		for (int i = 0; i < distinct.length; i++) {
			for (int j = i + 1; j < distinct.length; j++) {
				assertNotEquals("Expected distinct non-terminal IDs at " + i + " and " + j, distinct[i], distinct[j]);
			}
		}
		assertEquals("No FLAG_EOF_ERROR -> no FLAG_SEALED_EXIT", 0, res.meta[id5] & FlatLexerTable.FLAG_SEALED_EXIT);
		assertTrue("LF self-loop recomputed", (res.meta[id8] & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0);
		assertEquals("LF self-loop -> no FLAG_SEALED_EXIT", 0, res.meta[id8] & FlatLexerTable.FLAG_SEALED_EXIT);
		assertTrue("CR self-loop recomputed", (res.meta[id9] & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0);
		assertEquals("CR self-loop -> no FLAG_SEALED_EXIT", 0, res.meta[id9] & FlatLexerTable.FLAG_SEALED_EXIT);
		assertEquals("KIND_SLOW -> no FLAG_SEALED_EXIT", 0, res.meta[id10] & FlatLexerTable.FLAG_SEALED_EXIT);

		// Terminals 11 & 12 merged to one negative terminal edge (distinct from non-terminal id34 and terminal 13)
		short tX = res.raw[(1 << 7) | 'x'];
		short tY = res.raw[(1 << 7) | 'y'];
		short tZ = res.raw[(1 << 7) | 'z'];
		assertTrue(tX <= -2 && tY <= -2 && tZ <= -2);
		assertEquals("Identical terminals 11 and 12 must merge", tX, tY);
		assertNotEquals("Distinct terminal 13 must stay separate", tX, tZ);
		int tIdXY = -tX - 1;
		int tIdZ = -tZ - 1;
		assertTrue(tIdXY > res.numNonTerminal && tIdXY <= res.numStates);
		assertTrue(tIdZ > res.numNonTerminal && tIdZ <= res.numStates);
		assertEquals(plain1Eof, res.meta[tIdXY]);
		assertEquals(skip1Eof, res.meta[tIdZ]);
	}

	/**
	 * Verifies that {@link FlatLexerTableBuilder#build} bypasses Hopcroft
	 * completely when {@code numNonTerminal <= 128} (zero cost on small lexers),
	 * and exercises Hopcroft's suffix-smaller split, hash-bucket probing,
	 * already-minimal early return, defensive guards, and post-minimization
	 * {@code useDirect} ({@code <= 126} states) promotion.
	 */
	@Test
	public void testThresholdBypassDefensiveAlreadyMinimalAndDirectPromotion() throws Exception {
		// 1. Threshold bypass: 10 redundant 4-state suffixes -> ~45 non-terminal states (<= 128).
		// FlatLexerTableBuilder MUST NOT run Hopcroft, preserving the exact unminimized state count.
		ATN smallAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState sms = addState(smallAtn, new TokensStartState(), -1);
		smallAtn.modeToStartState.add(sms);
		smallAtn.ruleToStartState = new RuleStartState[11];
		smallAtn.ruleToStopState = new RuleStopState[11];
		smallAtn.ruleToTokenType = new int[11];
		smallAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		String[] smallNames = new String[11];
		for (int i = 0; i < 10; i++) {
			addPrefixedTailRule(smallAtn, sms, i, 1, "@" + (char) ('a' + i), ":xy", null, -1);
			smallNames[i] = "S_" + i;
		}
		addPlusSetRule(smallAtn, sms, 10, 2, IntervalSet.of(' '), IntervalSet.of(' '), 0);
		smallNames[10] = "WS";
		finalizeAtn(smallAtn, sms);

		StringBuilder smallWarm = new StringBuilder();
		for (int i = 0; i < 10; i++) {
			smallWarm.append('@').append((char) ('a' + i)).append(":xy ");
		}
		digestTokens(smallAtn, smallNames, CharStreams.fromString(smallWarm.toString()), false, -1);
		DFA smallDfa = smallAtn.modeToDFA[0];
		int smallCount = smallDfa.stateCount();
		assertTrue("Expected small DFA <= 128 states, got " + smallCount,
			smallCount > 30 && smallCount <= FlatLexerHopcroftMinimizer.MINIMIZE_MIN_NON_TERMINAL);
		FlatLexerTable smallFlat = FlatLexerTableBuilder.build(
			smallDfa, smallDfa.s0.get(), smallDfa.getClearEpoch(), 0);
		assertNotNull(smallFlat);
		assertEquals("numNonTerminal <= 128 must bypass Hopcroft completely",
			smallCount, smallFlat.stateMeta.length - 1);

		// 2. Direct-byte promotion after Hopcroft: small ATN (<= 48 rules, <= 512 ATN states)
		// with > 128 non-terminal DFA states shrinking to <= 126 states -> directTrans != null!
		ATN promoAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState pms = addState(promoAtn, new TokensStartState(), -1);
		promoAtn.modeToStartState.add(pms);
		int pBranches = 26;
		int pRules = pBranches + 1; // 26 redundant 6-char branches -> > 128 non-terminals, <= 48 rules & <= 512 ATN states
		promoAtn.ruleToStartState = new RuleStartState[pRules];
		promoAtn.ruleToStopState = new RuleStopState[pRules];
		promoAtn.ruleToTokenType = new int[pRules];
		promoAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		String[] pNames = new String[pRules];
		for (int i = 0; i < pBranches; i++) {
			addPrefixedTailRule(promoAtn, pms, i, 1, "@" + (char) ('a' + i), ":vwxyz", null, -1);
			pNames[i] = "P_" + i;
		}
		addPlusSetRule(promoAtn, pms, pBranches, 2, IntervalSet.of(' '), IntervalSet.of(' '), 0);
		pNames[pBranches] = "WS";
		finalizeAtn(promoAtn, pms);
		assertTrue("ATN must stay within direct-byte ATN limits",
			promoAtn.ruleToStartState.length <= FlatLexerTableBuilder.DIRECT_BYTE_MAX_ATN_RULES
				&& promoAtn.states.size() <= FlatLexerTableBuilder.DIRECT_BYTE_MAX_ATN_STATES);
		StringBuilder promoText = new StringBuilder();
		for (int i = 0; i < pBranches; i++) {
			promoText.append('@').append((char) ('a' + i)).append(":vwxyz ");
		}
		String promoOracle = digestTokens(promoAtn, pNames, CharStreams.fromString(promoText.toString()), false, -1);
		DFA promoDfa = promoAtn.modeToDFA[0];
		assertTrue("Expected > 160 DFA states (> 128 non-terminals) before Hopcroft, got " + promoDfa.stateCount(),
			promoDfa.stateCount() > 160);
		FlatLexerTable promoFlat = FlatLexerTableBuilder.build(
			promoDfa, promoDfa.s0.get(), promoDfa.getClearEpoch(), 0);
		assertNotNull(promoFlat);
		assertTrue("Expected Hopcroft shrinkage <= 126 states, got " + (promoFlat.stateMeta.length - 1),
			promoFlat.stateMeta.length - 1 <= 126);
		assertNotNull("Expected direct byte[] table promotion after Hopcroft", promoFlat.directTrans);
		for (int i = 0; i < 4; i++) {
			assertEquals(promoOracle, digestTokens(promoAtn, pNames, CharStreams.fromString(promoText.toString()), true, -1));
			assertEquals(promoOracle, digestTokens(promoAtn, pNames, byteStream(promoText.toString()), true, -1));
		}

		// 3. Defensive guards, terminal-only merge (numNonTerminal == 1), already-minimal return null,
		// and multi-round prefix-smaller + suffix-smaller splits with > 16 metadata groups (hash resize).
		assertNull(FlatLexerHopcroftMinimizer.minimize(new short[128], new int[1], 0, 0));
		assertNull(FlatLexerHopcroftMinimizer.minimize(new short[256], new int[2], 2, 1));
		assertNull(FlatLexerHopcroftMinimizer.minimize(new short[256], new int[3], 1, 2));

		// Single non-terminal + 2 identical terminals -> merges terminals!
		short[] termOnlyRaw = new short[2 << 7];
		int[] termOnlyMeta = new int[4];
		termOnlyMeta[1] = FlatLexerTable.KIND_NONE;
		termOnlyMeta[2] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		termOnlyMeta[3] = termOnlyMeta[2];
		termOnlyRaw[(1 << 7) | 'a'] = (short) -(2 + 1);
		termOnlyRaw[(1 << 7) | 'b'] = (short) -(3 + 1);
		FlatLexerHopcroftMinimizer.Result termOnlyRes = FlatLexerHopcroftMinimizer.minimize(termOnlyRaw, termOnlyMeta, 1, 3);
		assertNotNull(termOnlyRes);
		assertEquals(1, termOnlyRes.numNonTerminal);
		assertEquals(2, termOnlyRes.numStates);
		assertEquals(termOnlyRes.raw[(1 << 7) | 'a'], termOnlyRes.raw[(1 << 7) | 'b']);

		// Already-minimal table with 20 distinct non-terminals (triggers tableCap > 16 + linear probe)
		// and 0 terminals -> returns null!
		int nMin = 20;
		short[] minRaw = new short[(nMin + 1) << 7];
		int[] minMeta = new int[nMin + 1];
		minMeta[1] = FlatLexerTable.KIND_NONE;
		for (int i = 2; i <= nMin; i++) {
			minMeta[i] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | i | FlatLexerTable.FLAG_EOF_ERROR;
			minRaw[(1 << 7) | ('a' + i - 2)] = (short) i;
		}
		assertNull("Already minimal table should return null",
			FlatLexerHopcroftMinimizer.minimize(minRaw, minMeta, nMin, nMin));

		// Asymmetric split: 5 states of same KIND_NONE where 4 hit splitter and 1 misses (mc=4 > size-mc=1)
		// -> exercises suffix-smaller split (mc > size - mc) AND multi-round refinement!
		int nAsym = 8;
		short[] asymRaw = new short[(nAsym + 1) << 7];
		int[] asymMeta = new int[nAsym + 1];
		int acc1 = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 | FlatLexerTable.FLAG_EOF_ERROR;
		for (int i = 1; i <= 6; i++) {
			asymMeta[i] = FlatLexerTable.KIND_NONE;
		}
		asymMeta[7] = acc1;
		asymMeta[8] = acc1; // duplicate of 7
		// State 1 dispatches to 2,3,4,5,6; states 2,3,4,5 all go on 'x' -> 7 (4 marked out of 6 -> mc > size-mc!),
		// state 6 goes on 'x' -> ERROR; states 2,3 go on 'y' -> 8 while 4,5 go on 'y' -> ERROR (splits {2,3} from {4,5}).
		asymRaw[(1 << 7) | 'a'] = 2;
		asymRaw[(1 << 7) | 'b'] = 3;
		asymRaw[(1 << 7) | 'c'] = 4;
		asymRaw[(1 << 7) | 'd'] = 5;
		asymRaw[(1 << 7) | 'e'] = 6;
		for (int s : new int[] { 2, 3, 4, 5 }) {
			asymRaw[(s << 7) | 'x'] = 7;
		}
		asymRaw[(2 << 7) | 'y'] = 8;
		asymRaw[(3 << 7) | 'y'] = 8;
		// Give state 1 a distinct 'z' edge -> 7 so state 1 doesn't merge with 6
		asymRaw[(1 << 7) | 'z'] = 7;
		FlatLexerHopcroftMinimizer.Result asymRes = FlatLexerHopcroftMinimizer.minimize(asymRaw, asymMeta, nAsym, nAsym);
		assertNotNull(asymRes);
		// Final blocks: {1}, {2,3}, {4,5}, {6}, {7,8} -> 5 non-terminal states!
		assertEquals(5, asymRes.numNonTerminal);
		assertEquals(asymRes.raw[(1 << 7) | 'a'], asymRes.raw[(1 << 7) | 'b']);
		assertEquals(asymRes.raw[(1 << 7) | 'c'], asymRes.raw[(1 << 7) | 'd']);
		assertNotEquals(asymRes.raw[(1 << 7) | 'a'], asymRes.raw[(1 << 7) | 'c']);
		assertNotEquals(asymRes.raw[(1 << 7) | 'a'], asymRes.raw[(1 << 7) | 'e']);
	}
}
