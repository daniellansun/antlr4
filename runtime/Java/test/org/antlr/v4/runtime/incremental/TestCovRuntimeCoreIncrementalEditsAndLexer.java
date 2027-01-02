/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerPopModeAction;
import org.antlr.v4.runtime.atn.LexerPushModeAction;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession.LexResult;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession.SpliceInterval;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexBuf;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexSegment;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexSnapshot;
import org.antlr.v4.runtime.incremental.IncrementalTokenStream.TokenSegment;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link TextEdit}, {@link EditMap},
 * {@link IncrementalLexerStateTable}, {@link IncrementalTokenStream},
 * {@link IncrementalLexerSession}, and {@link GreenTriviaPacker}.
 */
public class TestCovRuntimeCoreIncrementalEditsAndLexer {

	private static final int T_ID = 1;    // [a-z]
	private static final int T_WS = 2;    // ' ' or '\n' on HIDDEN
	private static final int T_LBR = 3;   // '[' pushMode(1)
	private static final int T_RBR = 4;   // ']' popMode
	private static final int T_M1ID = 5;  // [a-z] in mode 1
	private static final int T_PAIR = 6;  // "ab" (2-char lookahead token)

	/**
	 * Builds a minimal pure (or optionally impure) multi-mode lexer ATN:
	 * Mode 0: T_PAIR ("ab"), T_ID ([a-z]), T_WS (' ' | '\n' -> HIDDEN), T_LBR ('[' -> pushMode(1))
	 * Mode 1: T_LBR ('[' -> pushMode(1)), T_RBR (']' -> popMode), T_M1ID ([a-z]), T_WS (' ' | '\n' -> HIDDEN)
	 */
	static ATN buildMiniLexerAtn(boolean impureCustomAction) {
		ATN atn = new ATN(ATNType.LEXER, T_PAIR);
		atn.lexerActions = impureCustomAction
			? new LexerAction[] {
				new LexerChannelAction(Lexer.HIDDEN),       // 0
				new LexerPushModeAction(1),                 // 1
				LexerPopModeAction.INSTANCE,                // 2
				new LexerCustomAction(0, 0)                 // 3 (impure)
			}
			: new LexerAction[] {
				new LexerChannelAction(Lexer.HIDDEN),       // 0
				new LexerPushModeAction(1),                 // 1
				LexerPopModeAction.INSTANCE                 // 2
			};

		TokensStartState m0 = new TokensStartState();
		TokensStartState m1 = new TokensStartState();
		addState(atn, m0, -1);
		addState(atn, m1, -1);
		m0.decision = 0;
		m1.decision = 1;
		atn.decisionToState.add(m0);
		atn.decisionToState.add(m1);
		atn.modeToStartState.add(m0);
		atn.modeToStartState.add(m1);

		RuleStartState[] starts = new RuleStartState[7];
		RuleStopState[] stops = new RuleStopState[7];
		int[] ruleToToken = new int[] { T_PAIR, T_ID, T_WS, T_LBR, T_RBR, T_M1ID, T_LBR };
		for (int r = 0; r < starts.length; r++) {
			starts[r] = new RuleStartState();
			stops[r] = new RuleStopState();
			starts[r].stopState = stops[r];
			addState(atn, starts[r], r);
			addState(atn, stops[r], r);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = ruleToToken;

		// Rule 0: "ab" -> T_PAIR
		BasicState r0Mid = new BasicState();
		addState(atn, r0Mid, 0);
		starts[0].addTransition(new AtomTransition(r0Mid, 'a'));
		r0Mid.addTransition(new AtomTransition(stops[0], 'b'));

		// Rule 1: [a-z] -> T_ID (optionally attaches impure custom action)
		BasicState r1Mid = new BasicState();
		addState(atn, r1Mid, 1);
		starts[1].addTransition(new RangeTransition(r1Mid, 'a', 'z'));
		if (impureCustomAction) {
			r1Mid.addTransition(new ActionTransition(stops[1], 1, 3, false));
		}
		else {
			r1Mid.addTransition(new EpsilonTransition(stops[1]));
		}

		// Rule 2: ' ' or '\n' -> HIDDEN T_WS
		BasicState r2Mid = new BasicState();
		addState(atn, r2Mid, 2);
		starts[2].addTransition(new AtomTransition(r2Mid, ' '));
		starts[2].addTransition(new AtomTransition(r2Mid, '\n'));
		r2Mid.addTransition(new ActionTransition(stops[2], 2, 0, false));

		// Rule 3: '[' -> pushMode(1) T_LBR
		BasicState r3Mid = new BasicState();
		addState(atn, r3Mid, 3);
		starts[3].addTransition(new AtomTransition(r3Mid, '['));
		r3Mid.addTransition(new ActionTransition(stops[3], 3, 1, false));

		// Rule 4: ']' -> popMode T_RBR
		BasicState r4Mid = new BasicState();
		addState(atn, r4Mid, 4);
		starts[4].addTransition(new AtomTransition(r4Mid, ']'));
		r4Mid.addTransition(new ActionTransition(stops[4], 4, 2, false));

		// Rule 5: [a-z] in mode 1 -> T_M1ID
		starts[5].addTransition(new RangeTransition(stops[5], 'a', 'z'));

		// Rule 6: '[' in mode 1 -> pushMode(1) T_LBR
		BasicState r6Mid = new BasicState();
		addState(atn, r6Mid, 6);
		starts[6].addTransition(new AtomTransition(r6Mid, '['));
		r6Mid.addTransition(new ActionTransition(stops[6], 6, 1, false));

		m0.addTransition(new EpsilonTransition(starts[0]));
		m0.addTransition(new EpsilonTransition(starts[1]));
		m0.addTransition(new EpsilonTransition(starts[2]));
		m0.addTransition(new EpsilonTransition(starts[3]));

		m1.addTransition(new EpsilonTransition(starts[6]));
		m1.addTransition(new EpsilonTransition(starts[4]));
		m1.addTransition(new EpsilonTransition(starts[5]));
		m1.addTransition(new EpsilonTransition(starts[2]));
		atn.clearDFA();
		return atn;
	}

	private static void addState(ATN atn, ATNState st, int ruleIndex) {
		st.stateNumber = atn.states.size();
		st.ruleIndex = ruleIndex;
		atn.addState(st);
	}

	@SuppressWarnings("deprecation")
	static Lexer createMiniLexer(final ATN atn, CharStream input) {
		Lexer lex = new Lexer(input) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "PAIR", "ID", "WS", "LBR", "RBR", "M1ID", "LBR1" }; }
			@Override public String[] getTokenNames() { return new String[] { null, "ID", "WS", "LBR", "RBR", "M1ID", "PAIR" }; }
			@Override public Vocabulary getVocabulary() {
				return new VocabularyImpl(new String[7], new String[] { null, "ID", "WS", "LBR", "RBR", "M1ID", "PAIR" });
			}
			@Override public String getGrammarFileName() { return "MiniInc.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		return lex;
	}

	@Test
	public void testTextEditAndEditMapValidationMappingAndApply() {
		// TextEdit.of validation & accessors
		assertThrows(IllegalArgumentException.class, () -> TextEdit.of(-1, 0, "x"));
		assertThrows(IllegalArgumentException.class, () -> TextEdit.of(3, 2, "x"));
		TextEdit e1 = TextEdit.of(1, 3, "a\uD83D\uDE00"); // 2 code points
		assertEquals(1, e1.getOldStart());
		assertEquals(3, e1.getOldEnd());
		assertEquals("a\uD83D\uDE00", e1.getNewText());
		assertEquals(2, e1.getNewCodePointLength());
		assertEquals(0, e1.getDelta());
		assertTrue(e1.toString().contains("1..3"));

		// TextEdit equals & hashCode all branches
		TextEdit eSame = TextEdit.of(1, 3, "a\uD83D\uDE00");
		assertEquals(e1, e1);
		assertEquals(e1, eSame);
		assertEquals(e1.hashCode(), eSame.hashCode());
		assertFalse(e1.equals("not-an-edit"));
		assertNotEquals(e1, TextEdit.of(2, 3, "a\uD83D\uDE00"));
		assertNotEquals(e1, TextEdit.of(1, 4, "a\uD83D\uDE00"));
		assertNotEquals(e1, TextEdit.of(1, 3, "abc"));
		assertNotEquals(e1, TextEdit.of(1, 3, "ab"));

		// TextEdit.fromUtf16Offsets: valid supplementary, out-of-bounds, surrogate splits
		String docWithEmoji = "x\uD83D\uDE00y"; // UTF-16 len=4, code-point len=3
		TextEdit conv = TextEdit.fromUtf16Offsets(docWithEmoji, 1, 3, "Z");
		assertEquals(TextEdit.of(1, 2, "Z"), conv);
		TextEdit convEdges = TextEdit.fromUtf16Offsets(docWithEmoji, 0, 4, "");
		assertEquals(TextEdit.of(0, 3, ""), convEdges);
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(docWithEmoji, -1, 1, "a"));
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(docWithEmoji, 3, 1, "a"));
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(docWithEmoji, 0, 5, "a"));
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(docWithEmoji, 2, 3, "a"));
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(docWithEmoji, 0, 2, "a"));

		// EditMap.build validation
		assertThrows(IllegalArgumentException.class, () -> EditMap.build(-1, Collections.<TextEdit>emptyList()));
		assertThrows(IllegalArgumentException.class, () -> EditMap.single(2, TextEdit.of(1, 3, "x")));
		assertThrows(IllegalArgumentException.class, () -> EditMap.build(10, Arrays.asList(TextEdit.of(2, 5, "a"), TextEdit.of(4, 6, "b"))));
		assertThrows(IllegalArgumentException.class, () -> EditMap.build(10, Arrays.asList(TextEdit.of(3, 3, "a"), TextEdit.of(3, 3, "b"))));
		// Int overflow on ne > MAX_VALUE and totalNew > MAX_VALUE
		try {
			EditMap.single(Integer.MAX_VALUE, TextEdit.of(Integer.MAX_VALUE, Integer.MAX_VALUE, "x"));
			fail();
		} catch (IllegalArgumentException expected) {}
		try {
			EditMap.single(Integer.MAX_VALUE, TextEdit.of(0, 0, "x"));
			fail();
		} catch (IllegalArgumentException expected) {}

		// Empty EditMap
		EditMap empty = EditMap.build(5, Collections.<TextEdit>emptyList());
		assertEquals(5, empty.getOldDocLength());
		assertEquals(5, empty.getNewDocLength());
		assertEquals(0, empty.getTotalDelta());
		assertEquals(0, empty.getEditCount());
		assertFalse(empty.shouldBypassIncremental());
		assertEquals(3, empty.mapNewToOld(3));
		assertEquals(-1, empty.mapNewToOld(-1));
		assertEquals(-1, empty.mapNewToOld(6));
		assertEquals(3, empty.mapOldToNew(3));
		assertEquals(-1, empty.mapOldToNew(-1));
		assertEquals(-1, empty.mapOldToNew(6));
		assertFalse(empty.intersectsAnyEdit(0, 4));
		assertSame("hello", empty.apply("hello"));

		// Multi-edit map: doc "0123456789" (len 10)
		// edit 0: [1, 2) -> "AA" (new [1,3), delta +1)
		// edit 1: [5, 7) -> ""   (new [6,6), delta -1)
		// edit 2: [9, 9) -> "BBB" (new [8,11), delta +2)
		EditMap multi = EditMap.build(10, Arrays.asList(
			TextEdit.of(1, 2, "AA"),
			TextEdit.of(5, 7, ""),
			TextEdit.of(9, 9, "BBB")));
		assertEquals(12, multi.getNewDocLength());
		assertEquals(2, multi.getTotalDelta());
		assertEquals(3, multi.getEditCount());
		assertEquals(1, multi.getNewStart(0));
		assertEquals(3, multi.getNewEnd(0));
		assertEquals(8, multi.getNewStart(2));
		assertEquals(11, multi.getNewEnd(2));
		assertTrue(multi.shouldBypassIncremental()); // dirty = 2+2+3 = 7 -> 7*2 > 10

		// mapNewToOld across all regions
		assertEquals(-1, multi.mapNewToOld(-1));
		assertEquals(-1, multi.mapNewToOld(13));
		assertEquals(0, multi.mapNewToOld(0));   // before edit 0
		assertEquals(-1, multi.mapNewToOld(1));  // inside edit 0
		assertEquals(-1, multi.mapNewToOld(2));  // inside edit 0
		assertEquals(2, multi.mapNewToOld(3));   // right after edit 0
		assertEquals(4, multi.mapNewToOld(5));   // before edit 1
		assertEquals(7, multi.mapNewToOld(6));   // right after deletion edit 1
		assertEquals(-1, multi.mapNewToOld(9));  // inside edit 2
		assertEquals(9, multi.mapNewToOld(11));  // after edit 2
		assertEquals(10, multi.mapNewToOld(12)); // EOF

		// mapOldToNew across all regions
		assertEquals(-1, multi.mapOldToNew(-1));
		assertEquals(-1, multi.mapOldToNew(11));
		assertEquals(0, multi.mapOldToNew(0));   // before edit 0
		assertEquals(-1, multi.mapOldToNew(1));  // inside edit 0
		assertEquals(3, multi.mapOldToNew(2));   // after edit 0
		assertEquals(-1, multi.mapOldToNew(5));  // inside edit 1
		assertEquals(-1, multi.mapOldToNew(6));  // inside edit 1
		assertEquals(6, multi.mapOldToNew(7));   // after edit 1
		assertEquals(11, multi.mapOldToNew(9));  // at zero-width edit 2
		assertEquals(12, multi.mapOldToNew(10)); // EOF

		// intersectsAnyEdit
		assertFalse(multi.intersectsAnyEdit(5, 3)); // inverted
		assertFalse(multi.intersectsAnyEdit(0, 0));
		assertTrue(multi.intersectsAnyEdit(0, 1));
		assertFalse(multi.intersectsAnyEdit(3, 4));
		assertTrue(multi.intersectsAnyEdit(6, 8));
		assertFalse(multi.intersectsAnyEdit(10, 10));

		// apply with supplementary code points
		EditMap supMap = EditMap.single(3, TextEdit.of(1, 2, "Z"));
		assertEquals("xZy", supMap.apply(docWithEmoji));

		// shouldBypassIncremental: > MAX_INCREMENTAL_EDITS & oldDocLength == 0
		List<TextEdit> storm = new ArrayList<TextEdit>(EditMap.MAX_INCREMENTAL_EDITS + 1);
		for (int i = 0; i <= EditMap.MAX_INCREMENTAL_EDITS; i++) {
			storm.add(TextEdit.of(i * 3, i * 3 + 1, "a"));
		}
		EditMap stormMap = EditMap.build(4000, storm);
		assertTrue(stormMap.shouldBypassIncremental());
		EditMap zeroDoc = EditMap.single(0, TextEdit.of(0, 0, "abc"));
		assertFalse(zeroDoc.shouldBypassIncremental());
	}

	@Test
	public void testIncrementalLexerStateTableTrieSegmentsAndLexBuf() {
		IncrementalLexerStateTable tbl = new IncrementalLexerStateTable();
		assertEquals(0, tbl.intern(null));
		IntegerStack st = new IntegerStack();
		assertEquals(0, tbl.intern(st));

		// Restore invalid IDs clears destination
		IntegerStack out = new IntegerStack();
		out.push(99);
		tbl.restore(0, out);
		assertTrue(out.isEmpty());
		out.push(99);
		tbl.restore(999, out);
		assertTrue(out.isEmpty());

		// Deep stack (> 16 -> triggers restoreScratch doubling + edge rehash + parentIds growth)
		for (int i = 1; i <= 24; i++) {
			st.push(i);
		}
		int deepId = tbl.intern(st);
		assertTrue(deepId > 0);
		assertEquals(deepId, tbl.intern(st)); // idempotent hash-cons hit
		tbl.restore(deepId, out);
		assertEquals(24, out.size());
		for (int i = 0; i < 24; i++) {
			assertEquals(i + 1, out.get(i));
		}

		// Depth cap > 256 -> OVERFLOW_STACK_ID
		IntegerStack tooDeep = new IntegerStack();
		for (int i = 0; i < IncrementalLexerStateTable.MAX_INCREMENTAL_MODE_STACK_DEPTH + 1; i++) {
			tooDeep.push(1);
		}
		assertEquals(IncrementalLexerStateTable.OVERFLOW_STACK_ID, tbl.intern(tooDeep));

		// Node cap overflow (MAX_STACK_NODES = 65534)
		IntegerStack one = new IntegerStack();
		int overflowId = 0;
		for (int m = 1; m <= IncrementalLexerStateTable.MAX_STACK_NODES + 5; m++) {
			one.clear();
			one.push(m);
			int id = tbl.intern(one);
			if (id == IncrementalLexerStateTable.OVERFLOW_STACK_ID) {
				overflowId = id;
				break;
			}
		}
		assertEquals(IncrementalLexerStateTable.OVERFLOW_STACK_ID, overflowId);
		tbl.reset();
		assertEquals(0, tbl.intern(null));

		// LexBuf growth (> 8 tokens, with explicit text & without) + multi-segment LexSnapshot & flattenSegments
		LexBuf buf = new LexBuf(4);
		for (int i = 0; i < 12; i++) {
			CommonToken t = new CommonToken(T_ID, "tok" + i);
			t.setStartIndex(i == 0 ? -1 : i * 2);
			t.setStopIndex(i == 0 ? -1 : i * 2 + 1);
			if (i == 3) {
				t.setText("explicit3");
			}
			buf.add(t, i * 2, i * 2 + 1, i % 3, i % 2);
		}
		LexSegment segAll = buf.toSegment();
		LexSegment s0 = segAll.slice(0, 4, 0);
		LexSegment s1 = segAll.slice(4, 4, 10);
		LexSegment s2 = segAll.slice(8, 4, 20);
		LexSnapshot snap = new LexSnapshot(new LexSegment[] { s0, s1, s2 }, 2, true);
		assertEquals(0, snap.findSeg(0));
		assertEquals(1, snap.findSeg(5));
		assertEquals(2, snap.findSeg(11));
		assertEquals(2, snap.findSeg(999)); // out-of-range fallback -> n - 1
		assertEquals(10 + 10, snap.readStart(5));
		assertEquals(11 + 10, snap.readEnd(5));
		assertEquals(5 % 3, snap.startMode(5));
		assertEquals(5 % 2, snap.startModeStackId(5));

		// appendSlice: empty range no-op + multi-segment slice
		List<LexSegment> sliced = new ArrayList<LexSegment>();
		snap.appendSlice(sliced, 5, 5, 0);
		assertTrue(sliced.isEmpty());
		snap.appendSlice(sliced, 2, 10, 5);
		assertEquals(3, sliced.size());
		LexSegment flat = IncrementalLexerStateTable.flattenSegments(
			sliced.toArray(new LexSegment[sliced.size()]), 8);
		assertEquals(8, flat.tokSeg.length);
		assertNotNull(flat.tokSeg.explicitTexts);
		assertEquals("explicit3", flat.tokSeg.explicitTexts[1]);
	}

	@Test
	public void testIncrementalTokenStreamEmptyMultiSegmentAndEdgeMethods() {
		CharStream cs = CharStreams.fromString("a b c");
		ListTokenSource src = new ListTokenSource(Collections.<Token>emptyList());

		// Empty stream (0 tokens)
		IncrementalTokenStream empty = new IncrementalTokenStream(
			cs, src, new TokenSegment[0], Lexer.DEFAULT_TOKEN_CHANNEL);
		assertSame(cs, empty.getCharStream());
		assertSame(src, empty.getTokenSource());
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, empty.getSyntaxChannel());
		assertEquals(0, empty.size());
		assertEquals(0, empty.nextOnChannelIndex(0));
		assertEquals(Token.EOF, empty.fastLa1());
		assertEquals(Token.INVALID_TYPE, empty.LA(0));
		assertEquals(Token.EOF, empty.LA(1));
		assertEquals(Token.EOF, empty.LA(2));
		assertEquals(Token.EOF, empty.LA(-1));
		assertEquals(Token.EOF, empty.LA(Integer.MIN_VALUE));
		assertNull(empty.LT(0));
		assertNull(empty.LT(1));
		assertNull(empty.LT(-1));
		empty.consume();
		empty.fill();
		assertTrue(empty.getTokens().isEmpty());
		assertTrue(empty.get(0, 1).isEmpty());
		assertEquals("", empty.getText(Interval.of(0, 1)));
		assertEquals("", empty.getText((Interval) null));
		assertEquals(Token.EOF, empty.rawTokenType(-1));
		assertEquals(Token.EOF, empty.rawTokenType(0));
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, empty.rawTokenChannel(-1));
		assertEquals(cs.size(), empty.rawTokenStartChar(-1));
		assertEquals(cs.size() - 1, empty.rawTokenStopChar(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> empty.get(0));

		// 3-segment stream: seg0=[WS(0), ID(1,"a")], seg1=[WS(2), ID(3,"b")], seg2=[ID(4,"c"), EOF(5)]
		TokenSegment t0 = new TokenSegment(
			new int[] { T_WS, T_ID }, new int[] { Lexer.HIDDEN, 0 },
			new int[] { 1, 0 }, new int[] { 1, 0 }, new String[] { null, "EXPLICIT_A" }, 0, 2, 0);
		TokenSegment t1 = new TokenSegment(
			new int[] { T_WS, T_ID }, new int[] { Lexer.HIDDEN, 0 },
			new int[] { 1, 2 }, new int[] { 1, 2 }, null, 0, 2, 0);
		TokenSegment t2 = new TokenSegment(
			new int[] { T_ID, Token.EOF }, new int[] { 0, 0 },
			new int[] { 4, -1 }, new int[] { 4, -1 }, null, 0, 2, 0);
		IncrementalTokenStream stream = new IncrementalTokenStream(
			cs, src, new TokenSegment[] { t0, t1, t2 }, Lexer.DEFAULT_TOKEN_CHANNEL);

		assertEquals(1, stream.index()); // skips leading HIDDEN at 0
		assertEquals(6, stream.size());
		assertEquals(5, stream.nextOnChannelIndex(5));
		assertEquals(5, stream.nextOnChannelIndex(99));
		assertEquals(1, stream.nextOnChannelIndex(-3));

		// LA / LT / watermark / lookback / negative & OOB
		assertEquals(T_ID, stream.LA(1));
		assertEquals(T_ID, stream.LA(2));
		assertEquals(Token.EOF, stream.LA(4));
		assertEquals(Token.EOF, stream.LA(10));
		assertEquals(Token.EOF, stream.LA(-1)); // no prior syntax token
		assertEquals(Token.INVALID_TYPE, stream.LA(0));
		assertNull(stream.LT(0));
		assertNull(stream.LT(-1));
		Token lt1 = stream.LT(1);
		assertNotNull(lt1);
		assertEquals("EXPLICIT_A", lt1.getText());
		assertEquals(1, lt1.getLine());
		assertEquals(0, lt1.getCharPositionInLine());

		// Consume across segments & check backward lookahead LT(-1), LA(-1), EOF consume idempotence
		stream.consume(); // -> idx 3 ("b")
		assertEquals(3, stream.index());
		assertEquals(T_ID, stream.LA(-1));
		assertEquals("EXPLICIT_A", stream.LT(-1).getText());
		stream.consume(); // -> idx 4 ("c")
		stream.consume(); // -> idx 5 (EOF)
		assertEquals(5, stream.index());
		assertEquals("<EOF>", stream.get(5).getText());
		stream.consume(); // on EOF: stays at 5
		assertEquals(5, stream.index());

		// seek, getTokens, get(start, stop), getText(Interval)
		stream.seek(0);
		assertEquals(0, stream.index());
		stream.seekRawWithoutWatermark(4);
		assertEquals(4, stream.index());
		assertEquals(6, stream.getTokens().size());
		assertTrue(stream.get(-1, 2).isEmpty());
		assertTrue(stream.get(0, -1).isEmpty());
		assertEquals(3, stream.get(0, 2).size());
		assertEquals("", stream.getText(Interval.of(4, 2)));
		assertTrue(stream.getText(Interval.of(0, 5)).contains("EXPLICIT_A"));
		assertThrows(IndexOutOfBoundsException.class, () -> stream.get(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> stream.get(6));
	}

	@Test
	public void testIncrementalLexerSessionMultiModeClustersFlattenAndOverflow() {
		ATN pureAtn = buildMiniLexerAtn(false);
		Lexer pureLex = createMiniLexer(pureAtn, CharStreams.fromString(""));
		IncrementalLexerSession sess = new IncrementalLexerSession(pureLex);
		assertTrue(sess.isLexerPure());

		// SpliceInterval equals/hashCode/toString/bounds
		SpliceInterval si1 = new SpliceInterval(2, 5, 1, 3);
		SpliceInterval si2 = new SpliceInterval(2, 5, 1, 3);
		assertEquals(3, si1.newTokStart());
		assertEquals(6, si1.newTokEndExclusive());
		assertEquals(si1, si1);
		assertEquals(si1, si2);
		assertEquals(si1.hashCode(), si2.hashCode());
		assertFalse(si1.equals("x"));
		assertNotEquals(si1, new SpliceInterval(1, 5, 1, 3));
		assertNotEquals(si1, new SpliceInterval(2, 6, 1, 3));
		assertNotEquals(si1, new SpliceInterval(2, 5, 2, 3));
		assertNotEquals(si1, new SpliceInterval(2, 5, 1, 4));
		assertTrue(si1.toString().contains("2..5"));

		// applyEdits before lexInitial -> falls back to full lex
		String doc0 = "a b c [x y] d e f g h";
		LexResult fb0 = sess.applyEdits(CharStreams.fromString(doc0), EditMap.build(doc0.length(), Collections.<TextEdit>emptyList()));
		assertFalse(fb0.incrementalUsed);

		// 0-edit applyEdits -> incremental reuse of whole stream
		LexResult zero = sess.applyEdits(CharStreams.fromString(doc0), EditMap.build(doc0.length(), Collections.<TextEdit>emptyList()));
		assertTrue(zero.incrementalUsed);
		assertEquals(0, zero.relexedTokenCount);
		assertEquals(1, zero.spliceIntervals.length);

		// Mismatched oldDocLength or newDocLength -> falls back to full lex
		LexResult mismatchOld = sess.applyEdits(CharStreams.fromString(doc0), EditMap.build(doc0.length() + 1, Collections.<TextEdit>emptyList()));
		assertFalse(mismatchOld.incrementalUsed);
		LexResult mismatchNew = sess.applyEdits(CharStreams.fromString(doc0 + " z"), EditMap.build(doc0.length(), Collections.<TextEdit>emptyList()));
		assertFalse(mismatchNew.incrementalUsed);

		// lexStateless does not overwrite snapshot
		LexResult stateless = sess.lexStateless(CharStreams.fromString("ab"));
		assertEquals(2, stateless.totalTokenCount); // PAIR + EOF

		// Multi-edit batch: close edits (2 chars apart) trigger cluster absorption & candidate resync collision + mode mismatch scan
		String longDoc = "a b c d [e f g] h i j k l m n o p q r s t u v w x y z";
		sess.lexInitial(CharStreams.fromString(longDoc));
		EditMap closeAndWide = EditMap.build(longDoc.length(), Arrays.asList(
			TextEdit.of(0, 1, "ab"),   // expands 'a' -> 'ab'
			TextEdit.of(2, 3, "b"),    // adjacent cluster / resync collides with next edit
			TextEdit.of(8, 9, "x"),    // replaces '[' with 'x' -> mode mismatch delays resync across e f g!
			TextEdit.of(14, 15, "y"),  // replaces ']' with 'y' so doc1 stays lexically valid!
			TextEdit.of(20, 21, "z")));
		String doc1 = closeAndWide.apply(longDoc);
		LexResult r1 = sess.applyEdits(CharStreams.fromString(doc1), closeAndWide);
		assertTrue(r1.incrementalUsed);
		assertTrue(r1.spliceIntervals.length >= 1);
		assertEquals(sess.lexStateless(CharStreams.fromString(doc1)).totalTokenCount, r1.totalTokenCount);

		// Two edits 1 char apart inside an "ab" token so relexUntilResync absorbs activeEditIdx + 1 directly!
		String abDoc = "x ab y z a b c d";
		sess.lexInitial(CharStreams.fromString(abDoc));
		EditMap absorbMap = EditMap.build(abDoc.length(), Arrays.asList(
			TextEdit.of(2, 3, "a"),
			TextEdit.of(3, 4, "b")));
		String abDoc2 = absorbMap.apply(abDoc);
		LexResult rAbsorb = sess.applyEdits(CharStreams.fromString(abDoc2), absorbMap);
		assertTrue(rAbsorb.incrementalUsed);
		assertEquals(sess.lexStateless(CharStreams.fromString(abDoc2)).totalTokenCount, rAbsorb.totalTokenCount);

		// Restore longDoc before end-edit test
		sess.lexInitial(CharStreams.fromString(doc1));

		// Edit at very end so relex runs all the way to EOF
		EditMap atEnd = EditMap.single(doc1.length(), TextEdit.of(doc1.length() - 1, doc1.length(), "ab"));
		String doc2 = atEnd.apply(doc1);
		LexResult rEnd = sess.applyEdits(CharStreams.fromString(doc2), atEnd);
		assertTrue(rEnd.incrementalUsed);

		// Trigger > 16 segments -> flattenSegments via 10 disjoint single-char edits on a wide document
		StringBuilder bigSb = new StringBuilder();
		for (int i = 0; i < 60; i++) {
			bigSb.append("a ");
		}
		String bigDoc = bigSb.toString();
		sess.lexInitial(CharStreams.fromString(bigDoc));
		List<TextEdit> manyEdits = new ArrayList<TextEdit>();
		for (int i = 0; i < 10; i++) {
			int pos = i * 10 + 2;
			manyEdits.add(TextEdit.of(pos, pos + 1, "c"));
		}
		EditMap manyMap = EditMap.build(bigDoc.length(), manyEdits);
		String bigDoc2 = manyMap.apply(bigDoc);
		LexResult flatRes = sess.applyEdits(CharStreams.fromString(bigDoc2), manyMap);
		assertTrue(flatRes.incrementalUsed);
		assertEquals(sess.lexStateless(CharStreams.fromString(bigDoc2)).totalTokenCount, flatRes.totalTokenCount);

		// Lexer error marks snapshot non-reusable -> next applyEdits falls back to full lex
		sess.lexInitial(CharStreams.fromString("a 9 b")); // '9' triggers lexer recognition error
		EditMap afterErr = EditMap.single(5, TextEdit.of(2, 3, "c"));
		LexResult afterErrRes = sess.applyEdits(CharStreams.fromString("a c b"), afterErr);
		assertFalse(afterErrRes.incrementalUsed);

		// Mode-stack depth > 256 triggers stackOverflow during lexInitial & applyEdits
		StringBuilder deepOpen = new StringBuilder("a ");
		for (int i = 0; i < 270; i++) {
			deepOpen.append('[');
		}
		deepOpen.append(" x");
		LexResult ovInit = sess.lexInitial(CharStreams.fromString(deepOpen.toString()));
		assertFalse(ovInit.incrementalUsed);

		// Normal initial with 250 '[' then edit inserting 20 more '[' -> stackOverflow during applyEdits!
		StringBuilder nearCap = new StringBuilder("a ");
		for (int i = 0; i < 250; i++) {
			nearCap.append('[');
		}
		nearCap.append(" x y z");
		String nearStr = nearCap.toString();
		sess.lexInitial(CharStreams.fromString(nearStr));
		EditMap pushOver = EditMap.single(nearStr.length(), TextEdit.of(250, 250, "[[[[[[[[[[[[[[[[[[[["));
		String overStr = pushOver.apply(nearStr);
		LexResult ovEdit = sess.applyEdits(CharStreams.fromString(overStr), pushOver);
		assertFalse(ovEdit.incrementalUsed);

		// Impure lexer always falls back to full lex
		Lexer impureLex = createMiniLexer(buildMiniLexerAtn(true), CharStreams.fromString(""));
		IncrementalLexerSession impureSess = new IncrementalLexerSession(impureLex);
		assertFalse(impureSess.isLexerPure());
		impureSess.lexInitial(CharStreams.fromString("a b c d e f"));
		LexResult impRes = impureSess.applyEdits(CharStreams.fromString("a c c d e f"),
			EditMap.single(11, TextEdit.of(2, 3, "c")));
		assertFalse(impRes.incrementalUsed);
	}

	private static void setSegEntry(int[] types, int[] chans, int[] starts, int[] stops,
									int idx, int type, int chan, int start, int stop) {
		types[idx] = type;
		chans[idx] = chan;
		starts[idx] = start;
		stops[idx] = stop;
	}

	private static CommonToken indexedTok(int type, String text, int chan, int start, int stop, int idx) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(chan);
		t.setStartIndex(start);
		t.setStopIndex(stop);
		t.setTokenIndex(idx);
		return t;
	}

	private static Lexer stubLexer(final ATN atn, CharStream cs, final String ruleName, final String grammarFile) {
		return new Lexer(cs) {
			{ setInterpreter(new LexerATNSimulator(this, atn)); }
			@Override public String[] getRuleNames() { return new String[] { ruleName }; }
			@Override public String getGrammarFileName() { return grammarFile; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			addState(atn, st, ruleIndex);
		}
	}

	@Test
	public void testGreenTriviaPackerIncrementalAndGenericEdgePaths() {
		// 1. Incremental path: > 16 trivia (overflows scratch), newline stop, invalid channel/width/type, EOF, OOB
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 18; i++) sb.append(' ');
		sb.append("x \n y");
		CharStream cs = CharStreams.fromString(sb.toString());
		int n = 23;
		int[] types = new int[n];
		int[] chans = new int[n];
		int[] starts = new int[n];
		int[] stops = new int[n];
		for (int i = 0; i < 18; i++) {
			setSegEntry(types, chans, starts, stops, i, T_WS, Lexer.HIDDEN, i, i);
		}
		setSegEntry(types, chans, starts, stops, 18, T_ID, 0, 18, 18); // "x"
		setSegEntry(types, chans, starts, stops, 19, T_WS, Lexer.HIDDEN, 19, 19); // ' '
		setSegEntry(types, chans, starts, stops, 20, T_WS, Lexer.HIDDEN, 20, 20); // '\n'
		setSegEntry(types, chans, starts, stops, 21, T_ID, 0, 22, 22); // "y"
		setSegEntry(types, chans, starts, stops, 22, Token.EOF, 0, -1, -1);

		IncrementalTokenStream inc = new IncrementalTokenStream(
			cs, new ListTokenSource(Collections.<Token>emptyList()),
			new TokenSegment[] { new TokenSegment(types, chans, starts, stops, null, 0, n, 0) }, 0);

		GreenCstBuilder b = new GreenCstBuilder();
		b.enterRule(0, 1, 0);
		long[] smallScratch = new long[4];
		int next = GreenTriviaPacker.appendIncrementalToken(b, inc, cs, 18, false, 0, smallScratch);
		assertEquals(21, next); // 18 leading + x + ' ' + '\n'
		next = GreenTriviaPacker.appendIncrementalToken(b, inc, cs, 21, true, next, smallScratch);
		assertEquals(22, next);
		next = GreenTriviaPacker.appendIncrementalToken(b, inc, cs, 22, false, next, smallScratch);
		assertEquals(23, next);
		// OOB syntaxTokIdx handled safely
		int oobNext = GreenTriviaPacker.appendIncrementalToken(b, inc, cs, 99, false, 23, smallScratch);
		assertEquals(100, oobNext);
		b.exitRule(23);
		GreenCst cst = b.finish(cs, new String[] { "r0" });
		assertTrue(cst.getRootSlab().hasFlag(1, GreenSlab.FLAG_HAS_TRIVIA));

		// Invalid trivia channel (> 255) disables trivia packing cleanly (packOk = false)
		int[] badTypes = new int[] { T_WS, T_ID, Token.EOF };
		int[] badChans = new int[] { 300, 0, 0 };
		int[] badStarts = new int[] { 0, 1, -1 };
		int[] badStops = new int[] { 0, 1, -1 };
		IncrementalTokenStream badInc = new IncrementalTokenStream(
			CharStreams.fromString(" x"), new ListTokenSource(Collections.<Token>emptyList()),
			new TokenSegment[] { new TokenSegment(badTypes, badChans, badStarts, badStops, null, 0, 3, 0) }, 0);
		GreenCstBuilder bBad = new GreenCstBuilder();
		bBad.enterRule(0, 1, 0);
		GreenTriviaPacker.appendIncrementalToken(bBad, badInc, CharStreams.fromString(" x"), 1, false, 0, smallScratch);
		bBad.exitRule(1);
		GreenCst badCst = bBad.finish(CharStreams.fromString(" x"), new String[] { "r0" });
		assertFalse(badCst.getRootSlab().hasFlag(1, GreenSlab.FLAG_HAS_TRIVIA));

		// 2. Generic TokenStream path: negative syntaxTokIdx, lazy LA(2), input == null (tokenContainsNewline), > scratch
		CommonToken t0 = indexedTok(T_ID, "a", 0, 0, 0, 0);
		List<Token> genToks = Arrays.<Token>asList(
			t0,
			indexedTok(T_WS, "\n", Lexer.HIDDEN, 1, 1, 1),
			indexedTok(T_WS, " ", Lexer.HIDDEN, 2, 2, 2),
			indexedTok(T_ID, "b", 0, 3, 3, 3),
			indexedTok(Token.EOF, "<EOF>", 0, -1, -1, 4));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(genToks));
		cts.LA(1); // fetch only first token so trailEnd >= total triggers lazy LA(2)!

		GreenCstBuilder bGen = new GreenCstBuilder();
		bGen.enterRule(0, 1, 0);
		int[] meta4 = new int[4];
		assertEquals(0, GreenTriviaPacker.appendGenericToken(bGen, cts, null, -1, 0, false, 0, smallScratch, meta4));
		int gNext = GreenTriviaPacker.appendGenericToken(bGen, cts, null, 0, 0, false, 0, smallScratch, meta4);
		assertEquals(2, gNext); // stopped after '\n' at idx 1 via tokenContainsNewline
		cts.fill();
		gNext = GreenTriviaPacker.appendGenericToken(bGen, cts, CharStreams.fromString("a\n b"), 3, 0, false, gNext, smallScratch, meta4);
		assertEquals(4, gNext);
		gNext = GreenTriviaPacker.appendGenericToken(bGen, cts, CharStreams.fromString("a\n b"), 4, 0, false, gNext, smallScratch, meta4);
		assertEquals(5, gNext);
		bGen.exitRule(4);
		GreenCst genCst = bGen.finish(CharStreams.fromString("a\n b"), new String[] { "r0" });
		assertEquals(4L, genCst.getLiveNodeCount());

		// 3. GreenTriviaPacker L110 & L114: trailEnd >= total with syntaxTokIdx != stream.index() and loop exit at trailEnd == total
		CommonTokenStream shortCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_ID, "x"))));
		shortCts.fill();
		GreenCstBuilder bTr = new GreenCstBuilder();
		bTr.enterRule(0, 1, 0);
		CommonTokenStream oneTokCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(t0))) {
			@Override public int size() { return 1; }
		};
		oneTokCts.fill();
		oneTokCts.seek(1);
		assertEquals(1, GreenTriviaPacker.appendGenericToken(bTr, oneTokCts, CharStreams.fromString("a"), 0, 0, false, 0, smallScratch, meta4));
		bTr.exitRule(1);
		bTr.abort();
	}

	@Test
	public void testEarlyEofLexerIncrementalInterpreterAndThreeArgReuse() {
		// 4. IncrementalLexerSession L512-513 & L517: lexer emitting early Token.EOF (-> type(EOF)) before editOldStart!
		ATN earlyEofAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState eTs = new TokensStartState();
		addState(earlyEofAtn, eTs, -1);
		RuleStartState er0 = new RuleStartState();
		BasicState em0 = new BasicState();
		BasicState ea0 = new BasicState();
		RuleStopState es0 = new RuleStopState();
		er0.stopState = es0;
		addStates(earlyEofAtn, 0, er0, em0, ea0, es0);
		eTs.addTransition(new EpsilonTransition(er0));
		er0.addTransition(new AtomTransition(em0, 'z'));
		em0.addTransition(new ActionTransition(ea0, 0, 0, false));
		ea0.addTransition(new EpsilonTransition(es0));
		earlyEofAtn.ruleToStartState = new RuleStartState[] { er0 };
		earlyEofAtn.ruleToStopState = new RuleStopState[] { es0 };
		earlyEofAtn.ruleToTokenType = new int[] { 1 };
		earlyEofAtn.lexerActions = new LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerTypeAction(Token.EOF)
		};
		earlyEofAtn.defineMode("DEFAULT_MODE", eTs);
		earlyEofAtn.clearDFA();
		Lexer earlyEofLex = stubLexer(earlyEofAtn, CharStreams.fromString("zabcdef"), "Z", "Early.g4");
		IncrementalLexerSession earlySess = new IncrementalLexerSession(earlyEofLex);
		LexResult initEarly = earlySess.lexInitial(CharStreams.fromString("zabcdef"));
		assertEquals(1, initEarly.totalTokenCount);
		EditMap lateEdit = EditMap.single(7, TextEdit.of(4, 5, "X"));
		LexResult afterEarly = earlySess.applyEdits(CharStreams.fromString("zabcXef"), lateEdit);
		assertEquals(1, afterEarly.totalTokenCount);

		// 5. IncrementalTokenStream L316 & L329: negative lookahead past start (idx < 0) on LA & LT
		assertEquals(Token.EOF, initEarly.tokenStream.LA(-5));
		assertNull(initEarly.tokenStream.LT(-5));

		// 6. IncrementalParserInterpreter L271-272 & L333
		ATN precFailAtn = new ATN(ATNType.PARSER, 1);
		RuleStartState pfStart = new RuleStartState();
		pfStart.isPrecedenceRule = true;
		BasicState pfMid = new BasicState();
		RuleStopState pfStop = new RuleStopState();
		pfStart.stopState = pfStop;
		addStates(precFailAtn, 0, pfStart, pfMid, pfStop);
		pfStart.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(pfMid, -1));
		pfMid.addTransition(new AtomTransition(pfStop, 1));
		precFailAtn.ruleToStartState = new RuleStartState[] { pfStart };
		precFailAtn.ruleToStopState = new RuleStopState[] { pfStop };
		ATN oneTokLexAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState oTs = new TokensStartState();
		RuleStartState or0 = new RuleStartState();
		RuleStopState os0 = new RuleStopState();
		or0.stopState = os0;
		addState(oneTokLexAtn, oTs, -1);
		addStates(oneTokLexAtn, 0, or0, os0);
		oTs.addTransition(new EpsilonTransition(or0));
		or0.addTransition(new AtomTransition(os0, 'a'));
		oneTokLexAtn.ruleToStartState = new RuleStartState[] { or0 };
		oneTokLexAtn.ruleToStopState = new RuleStopState[] { os0 };
		oneTokLexAtn.ruleToTokenType = new int[] { 1 };
		oneTokLexAtn.defineMode("DEFAULT_MODE", oTs);
		oneTokLexAtn.clearDFA();
		Lexer pfLex = stubLexer(oneTokLexAtn, CharStreams.fromString("a"), "A", "Pf.g4");
		IncrementalParserInterpreter pfInterp = new IncrementalParserInterpreter(
			"Pf.g4", VocabularyImpl.EMPTY_VOCABULARY, new String[] { "p" }, precFailAtn, pfLex);
		GreenCst pfCst = pfInterp.parseInitial(CharStreams.fromString("a"), 0);
		assertTrue(pfCst.getRootSlab().hasFlag(pfCst.getRootIndex(), GreenSlab.FLAG_HAS_ERROR));

		ATN wildInsAtn = new ATN(ATNType.PARSER, 1);
		RuleStartState wiStart = new RuleStartState();
		BasicState wiMid = new BasicState();
		RuleStopState wiStop = new RuleStopState();
		wiStart.stopState = wiStop;
		addStates(wildInsAtn, 0, wiStart, wiMid, wiStop);
		wiStart.addTransition(new org.antlr.v4.runtime.atn.WildcardTransition(wiMid));
		wiMid.addTransition(new AtomTransition(wiStop, Token.EOF));
		wildInsAtn.ruleToStartState = new RuleStartState[] { wiStart };
		wildInsAtn.ruleToStopState = new RuleStopState[] { wiStop };
		IncrementalParserInterpreter wiInterp = new IncrementalParserInterpreter(
			"Wi.g4", VocabularyImpl.EMPTY_VOCABULARY, new String[] { "w" }, wildInsAtn, pfLex);
		GreenCst wiCst = wiInterp.parseInitial(CharStreams.fromString(""), 0);
		assertTrue(wiCst.getRootSlab().hasFlag(wiCst.getRootIndex(), GreenSlab.FLAG_HAS_ERROR));

		// 7. GreenCstDriverSupport L283, L217, GreenCstParserDriver L128, & IncrementalParseSession L272
		ATN reuseAtn = new ATN(ATNType.PARSER, 1);
		RuleStartState rs0 = new RuleStartState();
		RuleStartState rs1 = new RuleStartState();
		rs1.isPrecedenceRule = true;
		org.antlr.v4.runtime.atn.BasicBlockStartState rDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState rEnd = new org.antlr.v4.runtime.atn.BlockEndState();
		RuleStopState rstop0 = new RuleStopState();
		RuleStopState rstop1 = new RuleStopState();
		rs0.stopState = rstop0;
		rs1.stopState = rstop1;
		rDec.endState = rEnd;
		addStates(reuseAtn, 0, rs0, rstop0);
		addStates(reuseAtn, 1, rs1, rstop1, rDec, rEnd);
		rDec.decision = 0;
		reuseAtn.decisionToState.add(rDec);
		rs0.addTransition(new EpsilonTransition(rstop0));
		rs1.addTransition(new EpsilonTransition(rDec));
		rDec.addTransition(new AtomTransition(rEnd, 1));
		rEnd.addTransition(new EpsilonTransition(rstop1));
		reuseAtn.ruleToStartState = new RuleStartState[] { rs0, rs1 };
		reuseAtn.ruleToStopState = new RuleStopState[] { rstop0, rstop1 };
		IncrementalLexerSession rLexSess = new IncrementalLexerSession(pfLex);
		LexResult rLex1 = rLexSess.lexInitial(CharStreams.fromString("aaaaa"));
		org.antlr.v4.runtime.Parser rParser = new org.antlr.v4.runtime.Parser(rLex1.tokenStream) {
			@Override public ATN getATN() { return reuseAtn; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VocabularyImpl.EMPTY_VOCABULARY; }
			@Override public String getGrammarFileName() { return "R.g4"; }
		};
		rParser.removeErrorListeners();
		IncrementalParseSession rSess = new IncrementalParseSession(reuseAtn, rParser);
		rParser.setInterpreter(null);
		GreenCstParserDriver dNullSaved = GreenCstParserDriver.begin(rParser, rSess);
		dNullSaved.end();
		IncrementalParserATNSimulator cachedSim = rSess.getOrCreateSimulator(rParser, null);
		rParser.setInterpreter(cachedSim);
		GreenCstParserDriver d1 = GreenCstParserDriver.begin(rParser, rSess);
		d1.enterRule(0, 0, -1);
		d1.enterRecursionRule(1, 0, 0, 0);
		for (int k = 0; k < 4; k++) {
			d1.consume(0);
		}
		d1.exitRule();
		d1.exitRule();
		GreenCst rCst1 = d1.finish();
		d1.end();
		rSess.commitParse(rCst1);
		LexResult rLex2 = rLexSess.applyEdits(
			CharStreams.fromString("aaaaa"), EditMap.build(5, Collections.<TextEdit>emptyList()));
		rParser.setTokenStream(rLex2.tokenStream);
		rSess.beginIncrementalParse(rParser, rLex2.tokenStream, rLex2, false);
		GreenCstParserDriver d2 = GreenCstParserDriver.begin(rParser, rSess);
		d2.enterRule(0, 0, -1);
		rSess.setNextUnattachedRawToken(3);
		assertFalse(d2.tryReuseRule(1, 0, 0));
		rSess.setNextUnattachedRawToken(0);
		assertTrue(d2.tryReuseRule(1, 0, 0));
		rParser.setErrorHandler(new org.antlr.v4.runtime.DefaultErrorStrategy() {});
		d2.consume(0);
		try {
			d2.laAt(rDec.stateNumber);
			fail("expected RecognitionException on unexpected EOF");
		}
		catch (org.antlr.v4.runtime.RecognitionException expected) {
			assertEquals(Token.EOF, expected.getOffendingToken().getType());
		}
		d2.exitRule();
		d2.end();
		rSess.abortParse();
	}
}
