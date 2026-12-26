/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Verifies {@link CodePointLexerRunner#match} and {@code classifyBuffered}
 * across all {@link CodePointCharStream} storage representations—including
 * {@link CodePointCharStream.CodePointStringCharStream} from
 * {@link CharStreams#fromString(String)} and custom subclasses—on an
 * {@code F02-KW}-eligible lexer grammar.
 */
public class TestF02CodePointLexerRunnerKeywords {

	private static final int T_IF = 1;
	private static final int T_BOOL = 2;
	private static final int T_WHILE = 3;
	private static final int T_FILLER = 4;
	private static final int T_ID = 5;
	private static final int T_WS = 6;

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames = { "IF", "BOOL", "WHILE", "FILLER", "ID", "WS" };

		SimpleLexer(ATN atn, CharStream input) {
			super(input);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "RunnerKw.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static <T extends ATNState> T add(ATN atn, T s, int ruleIdx) {
		s.ruleIndex = ruleIdx;
		atn.addState(s);
		return s;
	}

	private static RuleStartState initRule(ATN atn, int ruleIdx, int tokenType) {
		RuleStartState start = add(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = add(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		return start;
	}

	private static void addLiteralRule(ATN atn, TokensStartState mode, int ruleIdx, int tokenType, String... lits) {
		RuleStartState start = initRule(atn, ruleIdx, tokenType);
		if (lits.length == 1) {
			ATNState cur = start;
			String w = lits[0];
			for (int i = 0; i < w.length(); i++) {
				BasicState next = add(atn, new BasicState(), ruleIdx);
				cur.addTransition(new AtomTransition(next, w.charAt(i)));
				cur = next;
			}
			cur.addTransition(new EpsilonTransition(start.stopState));
		}
		else {
			BasicBlockStartState blk = add(atn, new BasicBlockStartState(), ruleIdx);
			BlockEndState end = add(atn, new BlockEndState(), ruleIdx);
			blk.endState = end;
			end.startState = blk;
			start.addTransition(new EpsilonTransition(blk));
			for (String w : lits) {
				BasicState cur = add(atn, new BasicState(), ruleIdx);
				blk.addTransition(new EpsilonTransition(cur));
				for (int i = 0; i < w.length(); i++) {
					BasicState next = add(atn, new BasicState(), ruleIdx);
					cur.addTransition(new AtomTransition(next, w.charAt(i)));
					cur = next;
				}
				cur.addTransition(new EpsilonTransition(end));
			}
			end.addTransition(new EpsilonTransition(start.stopState));
		}
		mode.addTransition(new EpsilonTransition(start));
	}

	private static void addPlusSetRule(ATN atn, TokensStartState mode, int ruleIdx, int tokenType, IntervalSet set) {
		RuleStartState start = initRule(atn, ruleIdx, tokenType);
		PlusBlockStartState blk = add(atn, new PlusBlockStartState(), ruleIdx);
		BlockEndState end = add(atn, new BlockEndState(), ruleIdx);
		PlusLoopbackState loop = add(atn, new PlusLoopbackState(), ruleIdx);
		blk.loopBackState = loop;
		blk.endState = end;
		end.startState = blk;
		BasicState body = add(atn, new BasicState(), ruleIdx);
		BasicState after = add(atn, new BasicState(), ruleIdx);
		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(body));
		body.addTransition(new SetTransition(after, set));
		after.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(start.stopState));
		mode.addTransition(new EpsilonTransition(start));
	}

	private static ATN buildKeywordAtn() {
		ATN atn = new ATN(ATNType.LEXER, 12);
		atn.ruleToStartState = new RuleStartState[6];
		atn.ruleToStopState = new RuleStopState[6];
		atn.ruleToTokenType = new int[6];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		addLiteralRule(atn, m0, 0, T_IF, "if");
		addLiteralRule(atn, m0, 1, T_BOOL, "true", "false");
		addLiteralRule(atn, m0, 2, T_WHILE, "while");
		addLiteralRule(atn, m0, 3, T_FILLER, "zaa", "zab", "zac", "zad", "zae", "zaf", "zag", "zah");
		IntervalSet idSet = IntervalSet.of('a', 'z');
		idSet.add('\u00e9');
		addPlusSetRule(atn, m0, 4, T_ID, idSet);
		addPlusSetRule(atn, m0, 5, T_WS, IntervalSet.of(' ', ' '));
		atn.clearDFA();
		return atn;
	}

	private static List<Integer> matchAllViaRunner(ATN atn, CodePointCharStream input) {
		SimpleLexer lex = new SimpleLexer(atn, input);
		List<Integer> types = new ArrayList<Integer>();
		while (input.LA(1) != IntStream.EOF) {
			lex._tokenStartCharIndex = input.index();
			lex._tokenStartLine = lex._interp.getLine();
			lex._tokenStartCharPositionInLine = lex._interp.getCharPositionInLine();
			lex._text = null;
			lex._channel = Token.DEFAULT_CHANNEL;
			lex._type = Token.INVALID_TYPE;
			int t = CodePointLexerRunner.match(lex, input, lex._interp, 0);
			if (t != T_WS) {
				types.add(t);
			}
		}
		return types;
	}

	private static CodePointCharStream customSubclass(final String s) {
		return new CodePointCharStream(s.length(), "<custom>") {
			@Override
			Object getInternalStorage() {
				return s;
			}

			@Override
			public String getText(int start, int stop) {
				int startIdx = Math.min(start, size);
				int len = computeTextLength(start, stop, startIdx, size);
				return len <= 0 ? "" : s.substring(startIdx, startIdx + len);
			}

			@Override
			public int LA(int i) {
				return laSlow(i);
			}

			@Override
			int codePointAt(int index) {
				return s.charAt(index);
			}

			@Override
			boolean matchesExact(int start, String expected) {
				return s.regionMatches(start, expected, 0, expected.length());
			}

			@Override
			long hashBmpSlice(int start, int stop) {
				int h = 0;
				for (int i = start; i <= stop; i++) {
					h = 31 * h + s.charAt(i);
				}
				return h & 0xFFFFFFFFL;
			}

			@Override
			int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
				while (pos < limit) {
					int c = s.charAt(pos);
					if (c >= 128) {
						break;
					}
					long mask = c < 64 ? lo : hi;
					if (((mask >>> (c & 63)) & 1L) == 0L) {
						break;
					}
					pos++;
				}
				return pos;
			}
		};
	}

	@Test
	public void testMatchBufferedWithStringBytesCharsIntsAndCustomStream() {
		ATN atn = buildKeywordAtn();
		LexerKeywordTable kw = LexerKeywordTable.get(atn, 0);
		assertNotNull("Test ATN must produce a LexerKeywordTable", kw);
		assertEquals(T_ID, kw.getIdentifierType());
		assertEquals(T_IF, kw.classify("if", 0, 2));

		String src = "if foo true false while if\u00e9\u00e9\u00e9 if";
		List<Integer> expected = Arrays.asList(T_IF, T_ID, T_BOOL, T_BOOL, T_WHILE, T_ID, T_IF);

		// 1. CodePointStringCharStream (CharStreams.fromString) -> previously threw ClassCastException!
		assertEquals("CodePointStringCharStream via CodePointLexerRunner.match",
			expected, matchAllViaRunner(atn, CharStreams.fromString(src)));

		// 2. CodePoint8BitCharStream (Latin-1 bytes)
		assertEquals("CodePoint8BitCharStream via CodePointLexerRunner.match",
			expected, matchAllViaRunner(atn, CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(src.getBytes(StandardCharsets.ISO_8859_1))))));

		// 3. CodePoint16BitCharStream (char[])
		assertEquals("CodePoint16BitCharStream via CodePointLexerRunner.match",
			expected, matchAllViaRunner(atn, CodePointCharStream.fromBuffer(
				CodePointBuffer.withChars(CharBuffer.wrap(src.toCharArray())))));

		// 4. CodePoint32BitCharStream (int[])
		int[] cps = new int[src.length()];
		for (int i = 0; i < src.length(); i++) {
			cps[i] = src.charAt(i);
		}
		assertEquals("CodePoint32BitCharStream via CodePointLexerRunner.match",
			expected, matchAllViaRunner(atn, CodePointCharStream.fromBuffer(
				CodePointBuffer.withInts(IntBuffer.wrap(cps)))));

		// 5. Custom CodePointCharStream subclass -> CharStream fallback in classifyBuffered
		assertEquals("Custom CodePointCharStream fallback via CodePointLexerRunner.match",
			expected, matchAllViaRunner(atn, customSubclass(src)));
	}
}
