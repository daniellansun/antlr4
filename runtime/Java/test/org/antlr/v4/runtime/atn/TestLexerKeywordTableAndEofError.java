/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted tests for {@link LexerKeywordTable} (split {@code int[] sigs},
 * {@code int[] keyOff}, and {@code short[] types} across small and large
 * keyword tables) and static {@link DFAState#isStaticEofError()}
 * zero-allocation warm EOF resolution.
 */
public class TestLexerKeywordTableAndEofError {

	@Test
	public void testPackedKeywordTableAllTypesAndOverflowPool() {
		String[] words = { "a", "if", "for", "else", "while", "return", "abstract", "synchronized" };
		int[] types = { 10, 11, 12, 13, 14, 15, 16, 17 };
		LexerKeywordTable tbl = new LexerKeywordTable(99, words, types, new long[1]);

		for (int i = 0; i < words.length; i++) {
			String w = words[i];
			String padded = "X" + w + "Y";
			byte[] bytes = padded.getBytes(StandardCharsets.ISO_8859_1);
			char[] chars = padded.toCharArray();
			int[] ints = new int[padded.length()];
			for (int j = 0; j < padded.length(); j++) {
				ints[j] = padded.charAt(j);
			}
			int end = 1 + w.length();
			assertEquals(types[i], tbl.classify(padded, 1, end));
			assertEquals(types[i], tbl.classify(bytes, 1, end));
			assertEquals(types[i], tbl.classify(chars, 1, end));
			assertEquals(types[i], tbl.classify(ints, 1, end));
			assertEquals(types[i], tbl.classify(CharStreams.fromString(padded), 1, end));
		}

		// Same (len, first, mid, last) signature mismatch + non-ASCII inner char + uppercase fast-reject
		for (String miss : new String[] { "exse", "wXile", "rXturn", "r\u00E9turn", "Return", "foo", "z" }) {
			assertEquals(99, tbl.classify(miss, 0, miss.length()));
			byte[] b = miss.getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(99, tbl.classify(b, 0, b.length));
		}

		// Empty / inverted slice bounds
		byte[] ifBytes = "if".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(99, tbl.classify("if", 2, 2));
		assertEquals(99, tbl.classify("if", 2, 1));
		assertEquals(99, tbl.classify(ifBytes, 2, 2));
		assertEquals(99, tbl.classify(ifBytes, 2, 1));

		// Exercise > 0x1FFFF (131071) totalChars overflowKeyOff fallback
		int count = 8200;
		String[] bigWords = new String[count];
		int[] bigTypes = new int[count];
		for (int i = 0; i < count; i++) {
			bigWords[i] = String.format("kw_%013d", i);
			bigTypes[i] = 100 + i;
		}
		LexerKeywordTable bigTbl = new LexerKeywordTable(999, bigWords, bigTypes, new long[1]);
		assertEquals(100, bigTbl.classify(bigWords[0], 0, bigWords[0].length()));
		assertEquals(100 + count - 1, bigTbl.classify(bigWords[count - 1], 0, bigWords[count - 1].length()));
		byte[] lastBytes = bigWords[count - 1].getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(100 + count - 1, bigTbl.classify(lastBytes, 0, lastBytes.length));
		assertEquals(999, bigTbl.classify("kw_9999999999999", 0, 16));
	}

	private static ATN buildSimpleLexerAtn(boolean withExplicitEofRule) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		modeStart.stateNumber = 0;
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.ruleToStartState = new RuleStartState[withExplicitEofRule ? 2 : 1];
		atn.ruleToStopState = new RuleStopState[withExplicitEofRule ? 2 : 1];
		atn.ruleToTokenType = withExplicitEofRule ? new int[] { 1, 2 } : new int[] { 1 };

		// Rule 0: [a-z]+
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = new RuleStopState();
		r0Start.stopState = r0Stop;
		r0Start.ruleIndex = 0;
		r0Stop.ruleIndex = 0;
		PlusBlockStartState pb = new PlusBlockStartState();
		BlockEndState be = new BlockEndState();
		PlusLoopbackState pl = new PlusLoopbackState();
		pb.endState = be;
		pb.loopBackState = pl;
		pl.ruleIndex = 0;
		pb.ruleIndex = 0;
		be.ruleIndex = 0;
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		for (ATNState s : new ATNState[] { r0Start, pb, mid, be, pl, r0Stop }) {
			s.stateNumber = atn.states.size();
			atn.addState(s);
		}
		r0Start.addTransition(new EpsilonTransition(pb));
		pb.addTransition(new EpsilonTransition(mid));
		mid.addTransition(new SetTransition(be, IntervalSet.of('a', 'z')));
		be.addTransition(new EpsilonTransition(pl));
		pl.addTransition(new EpsilonTransition(pb));
		pl.addTransition(new EpsilonTransition(r0Stop));
		modeStart.addTransition(new EpsilonTransition(r0Start));
		atn.ruleToStartState[0] = r0Start;
		atn.ruleToStopState[0] = r0Stop;

		if (withExplicitEofRule) {
			// Rule 1: 'z' EOF
			RuleStartState r1Start = new RuleStartState();
			RuleStopState r1Stop = new RuleStopState();
			r1Start.stopState = r1Stop;
			r1Start.ruleIndex = 1;
			r1Stop.ruleIndex = 1;
			BasicState afterZ = new BasicState();
			afterZ.ruleIndex = 1;
			for (ATNState s : new ATNState[] { r1Start, afterZ, r1Stop }) {
				s.stateNumber = atn.states.size();
				atn.addState(s);
			}
			r1Start.addTransition(new AtomTransition(afterZ, 'z'));
			afterZ.addTransition(new AtomTransition(r1Stop, IntStream.EOF));
			modeStart.addTransition(new EpsilonTransition(r1Start));
			atn.ruleToStartState[1] = r1Start;
			atn.ruleToStopState[1] = r1Stop;
		}

		atn.modeToDFA = new DFA[] { new DFA(modeStart) };
		return atn;
	}

	@Test
	public void testStaticEofErrorEliminatesWarmRetainedReachAndPreservesExplicitEofRule() {
		ATN noEof = buildSimpleLexerAtn(false);
		LexerInterpreter warm = new LexerInterpreter("NoEof.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("ID"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), noEof, CharStreams.fromString("abc"));
		new CommonTokenStream(warm).fill();

		DFAState s0 = noEof.modeToDFA[0].s0.get();
		assertNotNull(s0);
		assertTrue(s0.isStaticEofError());
		DFAState idState = s0.getLexerTarget('a');
		assertNotNull(idState);
		assertTrue(idState.isStaticEofError());

		// Warm pass must NOT allocate retainedReach on EOF for either String or byte[] streams
		for (CodePointCharStream cs : new CodePointCharStream[] {
				CharStreams.fromString("abc"),
				CodePointCharStream.fromBuffer(
					CodePointBuffer.withBytes(ByteBuffer.wrap("abc".getBytes(StandardCharsets.ISO_8859_1))), "b")
		}) {
			LexerInterpreter li = new LexerInterpreter("NoEof.g4", VocabularyImpl.EMPTY_VOCABULARY,
				Collections.singletonList("ID"), Collections.<String>emptyList(),
				Collections.singletonList("DEFAULT_MODE"), noEof, cs);
			CommonTokenStream cts = new CommonTokenStream(li);
			cts.fill();
			assertEquals(2, cts.size());
			assertEquals(1, cts.get(0).getType());
			assertEquals(Token.EOF, cts.get(1).getType());
			assertNull(li.getInterpreter().retainedReachBuffer());
		}

		// ModeStartSummary must preserve isStaticEofError() across clearDFA() cycles
		noEof.clearDFA();
		LexerInterpreter afterClear = new LexerInterpreter("NoEof.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("ID"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), noEof, CharStreams.fromString("abc"));
		new CommonTokenStream(afterClear).fill();
		assertTrue(noEof.modeToDFA[0].s0.get().isStaticEofError());

		// Explicit EOF rule ('z' EOF) must NOT mark the post-'z' state as static EOF error and must match type 2
		ATN withEof = buildSimpleLexerAtn(true);
		LexerInterpreter eofLex = new LexerInterpreter("WithEof.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "Z_EOF"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), withEof, CharStreams.fromString("z"));
		Token first = eofLex.nextToken();
		assertEquals(2, first.getType());
		DFAState postZ = withEof.modeToDFA[0].s0.get().getLexerTarget('z');
		assertNotNull(postZ);
		assertFalse(postZ.isStaticEofError());
	}
}
