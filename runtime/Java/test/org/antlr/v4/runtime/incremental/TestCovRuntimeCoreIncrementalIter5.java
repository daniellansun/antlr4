/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.UnbufferedTokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerModeAction;
import org.antlr.v4.runtime.atn.LexerPopModeAction;
import org.antlr.v4.runtime.atn.LexerPushModeAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link IncrementalLexerSession},
 * {@link IncrementalParseSession}, {@link IncrementalParserInterpreter},
 * {@link IncrementalTokenStream}, {@link GreenCstDriverSupport},
 * {@link GreenTriviaPacker}, {@link TextEdit}, {@link EditMap}, and
 * {@link IncrementalLexerStateTable}.
 */
public class TestCovRuntimeCoreIncrementalIter5 {

	private static final int T_AB = 1;
	private static final int T_A = 2;
	private static final int T_B = 3;
	private static final int T_LP = 4;
	private static final int T_RP = 5;
	private static final int T_WS = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'ab'", "'a'", "'b'", "'('", "')'", "' '" },
		new String[] { null, "AB", "A", "B", "LP", "RP", "WS" }
	);

	private static final class TwoModeAbLexer extends Lexer {
		private final ATN lexAtn;
		private final String[] rules;
		private final String[] modes;

		TwoModeAbLexer(CharStream input, ATN lexAtn, String[] rules, String[] modes) {
			super(input);
			this.lexAtn = lexAtn;
			this.rules = rules;
			this.modes = modes;
			setInterpreter(new LexerATNSimulator(this, lexAtn));
			removeErrorListeners();
		}

		@Override public ATN getATN() { return lexAtn; }
		@Override public String[] getRuleNames() { return rules; }
		@Override public String[] getModeNames() { return modes; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "TwoModeAb.g4"; }
	}

	/**
	 * Mode 0: 'ab' -> T_AB, '(' -> T_LP (pushMode 1), ' ' -> T_WS, 'a' -> T_A, 'b' -> T_B
	 * Mode 1: 'a' -> T_A, 'b' -> T_B, ')' -> T_RP (popMode), ' ' -> T_WS
	 */
	private static ATN buildTwoModeAbLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState m0 = new TokensStartState();
		TokensStartState m1 = new TokensStartState();
		atn.addState(m0); atn.addState(m1);
		atn.defineDecisionState(m0); atn.defineDecisionState(m1);
		atn.modeToStartState.add(m0); atn.modeToStartState.add(m1);

		// Rule 0 (mode 0): "ab" -> T_AB
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicState r0mid = new BasicState(); r0mid.ruleIndex = 0;
		RuleStopState r0stop = new RuleStopState(); r0stop.ruleIndex = 0;
		r0.stopState = r0stop;
		atn.addState(r0); atn.addState(r0mid); atn.addState(r0stop);
		m0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(r0mid, 'a'));
		r0mid.addTransition(new AtomTransition(r0stop, 'b'));

		// Rule 1 (mode 0): "(" -> T_LP + pushMode(1)
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		BasicState r1a = new BasicState(); r1a.ruleIndex = 1;
		RuleStopState r1stop = new RuleStopState(); r1stop.ruleIndex = 1;
		r1.stopState = r1stop;
		atn.addState(r1); atn.addState(r1a); atn.addState(r1stop);
		m0.addTransition(new EpsilonTransition(r1));
		r1.addTransition(new AtomTransition(r1a, '('));
		r1a.addTransition(new ActionTransition(r1stop, 1, 0, false));

		// Rule 2 (mode 0): " " -> T_WS
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2stop = new RuleStopState(); r2stop.ruleIndex = 2;
		r2.stopState = r2stop;
		atn.addState(r2); atn.addState(r2stop);
		m0.addTransition(new EpsilonTransition(r2));
		r2.addTransition(new AtomTransition(r2stop, ' '));

		// Rule 3 (mode 0 & 1): "a" -> T_A
		RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3;
		RuleStopState r3stop = new RuleStopState(); r3stop.ruleIndex = 3;
		r3.stopState = r3stop;
		atn.addState(r3); atn.addState(r3stop);
		m0.addTransition(new EpsilonTransition(r3));
		m1.addTransition(new EpsilonTransition(r3));
		r3.addTransition(new AtomTransition(r3stop, 'a'));

		// Rule 4 (mode 0 & 1): "b" -> T_B
		RuleStartState r4 = new RuleStartState(); r4.ruleIndex = 4;
		RuleStopState r4stop = new RuleStopState(); r4stop.ruleIndex = 4;
		r4.stopState = r4stop;
		atn.addState(r4); atn.addState(r4stop);
		m0.addTransition(new EpsilonTransition(r4));
		m1.addTransition(new EpsilonTransition(r4));
		r4.addTransition(new AtomTransition(r4stop, 'b'));

		// Rule 5 (mode 1): ")" -> T_RP + popMode
		RuleStartState r5 = new RuleStartState(); r5.ruleIndex = 5;
		BasicState r5a = new BasicState(); r5a.ruleIndex = 5;
		RuleStopState r5stop = new RuleStopState(); r5stop.ruleIndex = 5;
		r5.stopState = r5stop;
		atn.addState(r5); atn.addState(r5a); atn.addState(r5stop);
		m1.addTransition(new EpsilonTransition(r5));
		r5.addTransition(new AtomTransition(r5a, ')'));
		r5a.addTransition(new ActionTransition(r5stop, 5, 1, false));

		// Rule 6 (mode 1): " " -> T_WS
		RuleStartState r6 = new RuleStartState(); r6.ruleIndex = 6;
		RuleStopState r6stop = new RuleStopState(); r6stop.ruleIndex = 6;
		r6.stopState = r6stop;
		atn.addState(r6); atn.addState(r6stop);
		m1.addTransition(new EpsilonTransition(r6));
		r6.addTransition(new AtomTransition(r6stop, ' '));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3, r4, r5, r6 };
		atn.ruleToStopState = new RuleStopState[] { r0stop, r1stop, r2stop, r3stop, r4stop, r5stop, r6stop };
		atn.ruleToTokenType = new int[] { T_AB, T_LP, T_WS, T_A, T_B, T_RP, T_WS };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			new LexerPushModeAction(1),
			LexerPopModeAction.INSTANCE
		};
		atn.modeToDFA = new DFA[] { new DFA(m0, 0), new DFA(m1, 1) };
		return atn;
	}

	@Test
	public void testIncrementalLexerSessionResyncFlattenAndEdgeLines() {
		ATN lexAtn = buildTwoModeAbLexerAtn();
		String[] rnames = new String[] { "AB", "LP", "WS", "A", "B", "RP", "WS1" };
		String[] mnames = new String[] { "DEFAULT_MODE", "M1" };

		// 1. Trigger findResyncToken first < 0 (L544) & mode/stack mismatch (L546-547):
		//    Old doc: "a ab ab" -> tokens: 'a'(0..1), ' '(1..2), 'ab'(2..4), ' '(4..5), 'ab'(5..7), EOF
		//    Edit [0..1 -> "("]: switches to mode 1! ' ' ends at oldPos=2 (mode mismatch L546),
		//    then 'a' in mode 1 ends at oldPos=3 (mid-'ab' -> first < 0 -> L544)!
		String base1 = "a ab ab";
		TwoModeAbLexer lex1 = new TwoModeAbLexer(CharStreams.fromString(base1), lexAtn, rnames, mnames);
		IncrementalLexerSession sess = new IncrementalLexerSession(lex1);
		assertEquals(6, sess.lexInitial(CharStreams.fromString(base1)).totalTokenCount);
		String edited1 = "( ab ab";
		IncrementalLexerSession.LexResult res1 = sess.applyEdits(
			CharStreams.fromString(edited1), EditMap.single(base1.length(), TextEdit.of(0, 1, "(")));
		assertTrue(res1.incrementalUsed);
		assertEquals(8, res1.totalTokenCount);

		// 2. Trigger L475-476 (oldPos <= clusterOldEnd via mapNewToOld == -1 inside Edit 1's inserted text!)
		//    Edit 0 [0..1 -> "("], Edit 1 [1..3 -> "aaaaa"] (0-char gap so after '(' at newPos=1, next 'a' ends at newPos=2 inside Edit 1 [1..6)!)
		String base2 = "a ab a b a b a b a b a b a b a b";
		sess.lexInitial(CharStreams.fromString(base2));
		String edited2 = "(aaaaab a b a b a b a b a b a b a b";
		EditMap adjEdits = EditMap.build(base2.length(), Arrays.asList(
			TextEdit.of(0, 1, "("),
			TextEdit.of(1, 3, "aaaaa")
		));
		IncrementalLexerSession.LexResult res2 = sess.applyEdits(CharStreams.fromString(edited2), adjEdits);
		assertTrue(res2.incrementalUsed);
		assertTrue(res2.totalTokenCount > 20);

		// 3. Trigger L497-498 (findFirstAffectedOldToken minIdx >= n):
		//    Edit 0 at [0..1 -> "("] switches to mode 1 and NEVER resyncs (relexes all the way to EOF -> oldCopiedUpTo == n),
		//    followed by Edit 1 at [len-1..len -> "a"] so loop enters processEditCluster for Edit 1 with minIdx == n!
		String base3 = "a b a b a b a b a b a b a b";
		sess.lexInitial(CharStreams.fromString(base3));
		String edited3 = "( b a b a b a b a b a b a a";
		EditMap tailEdits = EditMap.build(base3.length(), Arrays.asList(
			TextEdit.of(0, 1, "("),
			TextEdit.of(base3.length() - 1, base3.length(), "a")
		));
		IncrementalLexerSession.LexResult res3 = sess.applyEdits(CharStreams.fromString(edited3), tailEdits);
		assertTrue(res3.incrementalUsed);
		assertTrue(res3.totalTokenCount > 20);

		// 4. Trigger L377 (finalSegs.length > MAX_SEGMENTS_BEFORE_FLATTEN = 64 -> flattenSegments)
		//    and L454 (dirty.count == 0 on pure deletion resyncing cleanly)!
		StringBuilder bigSb = new StringBuilder();
		for (int i = 0; i < 80; i++) {
			bigSb.append("a b ");
		}
		String bigBase = bigSb.toString();
		sess.lexInitial(CharStreams.fromString(bigBase));
		List<TextEdit> manyEdits = new ArrayList<TextEdit>();
		StringBuilder bigEdited = new StringBuilder(bigBase);
		// Edit every 4th char ("a" -> "b") in 40 disjoint places separated by 8 chars so each creates 2 segments (> 64 segs)
		for (int i = 0; i < 40; i++) {
			int pos = i * 8;
			manyEdits.add(TextEdit.of(pos, pos + 1, "b"));
			bigEdited.setCharAt(pos, 'b');
		}
		IncrementalLexerSession.LexResult res4 = sess.applyEdits(
			CharStreams.fromString(bigEdited.toString()), EditMap.build(bigBase.length(), manyEdits));
		assertTrue(res4.incrementalUsed);
		assertEquals(321, res4.totalTokenCount);

		// Pure deletion of a single middle token ("a b a" -> "a  a") -> hits dirty.count == 0 (L454)
		String delBase = "a b a";
		sess.lexInitial(CharStreams.fromString(delBase));
		IncrementalLexerSession.LexResult delRes = sess.applyEdits(
			CharStreams.fromString("a  a"), EditMap.single(delBase.length(), TextEdit.of(2, 3, "")));
		assertTrue(delRes.incrementalUsed);
		assertEquals(5, delRes.totalTokenCount);
	}

	@Test
	public void testTextEditEditMapStateTableAndIncrementalTokenStreamBranches() {
		// 1. TextEdit.fromUtf16Offsets: unpaired high surrogate at start & end (L84, L86, L89, L91)
		String unpaired = "a\uD83Dx\uD83Dy";
		TextEdit te1 = TextEdit.fromUtf16Offsets(unpaired, 2, 4, "z"); // charAt(1) is high, charAt(2)='x' not low; charAt(3) is high, charAt(4)='y' not low
		assertEquals(2, te1.getOldStart());
		assertEquals(4, te1.getOldEnd());
		// Also utf16Start == len and utf16End == len
		TextEdit teEnd = TextEdit.fromUtf16Offsets("ab", 2, 2, "!");
		assertEquals(2, teEnd.getOldStart());
		assertEquals(2, teEnd.getOldEnd());

		// 2. EditMap.build: same oldStart with different oldEnd (L103: non-overlapping insert + replace!) + overflow checks (L110, L121)
		EditMap sameStartMap = EditMap.build(10, Arrays.asList(TextEdit.of(3, 3, "a"), TextEdit.of(3, 5, "b")));
		assertEquals(2, sameStartMap.getEditCount());
		try {
			EditMap.build(Integer.MAX_VALUE, Collections.singletonList(TextEdit.of(0, 0, "abc")));
			fail("expected overflow");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().length() > 0);
		}
		try {
			EditMap.build(Integer.MAX_VALUE, Collections.singletonList(TextEdit.of(Integer.MAX_VALUE, Integer.MAX_VALUE, "abc")));
			fail("expected end overflow");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().length() > 0);
		}

		// 3. IncrementalLexerStateTable.flattenSegments: start/stop < 0 and explicitTexts != null (L308-310)
		IncrementalTokenStream.TokenSegment segA = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, Token.EOF },
			new int[] { Token.DEFAULT_CHANNEL, Token.DEFAULT_CHANNEL },
			new int[] { 0, -1 },
			new int[] { 0, -1 },
			new String[] { "EXPLICIT_A", null },
			0, 2, 0
		);
		IncrementalLexerStateTable.LexSegment lseg = new IncrementalLexerStateTable.LexSegment(
			segA, new int[] { 0, 1 }, new int[] { 1, 1 }, new short[] { 0, 0 }, new short[] { 0, 0 });
		IncrementalLexerStateTable.LexSegment flat = IncrementalLexerStateTable.flattenSegments(
			new IncrementalLexerStateTable.LexSegment[] { lseg }, 2);
		assertEquals(-1, flat.tokSeg.starts[1]);
		assertEquals(-1, flat.tokSeg.stops[1]);
		assertEquals("EXPLICIT_A", flat.tokSeg.explicitTexts[0]);

		// 4. IncrementalTokenStream deep branches (L234, L316, L329, L408, L414, L429):
		//    Hidden EOF + interior EOF + null explicit text with negative start/stop + OOB rawTokenStartChar/StopChar
		IncrementalTokenStream.TokenSegment segNull = new IncrementalTokenStream.TokenSegment(
			new int[] { T_WS, Token.EOF, T_A },
			new int[] { Token.HIDDEN_CHANNEL, Token.HIDDEN_CHANNEL, Token.DEFAULT_CHANNEL },
			new int[] { 0, -1, 0 },
			new int[] { -1, -1, 0 },
			new String[] { null, null, "a" },
			0, 3, 0
		);
		IncrementalTokenStream its = new IncrementalTokenStream(
			CharStreams.fromString("a"),
			new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { segNull },
			Token.DEFAULT_CHANNEL);
		assertEquals(1, its.nextOnChannelIndex(0)); // stops at hidden EOF (L234)!
		assertEquals(1, its.rawTokenStartChar(-1)); // OOB returns charStream.size()
		assertEquals(1, its.rawTokenStartChar(3));
		assertEquals(0, its.rawTokenStopChar(-1));  // OOB returns charStream.size() - 1
		assertEquals(0, its.rawTokenStopChar(3));
		assertEquals("", its.getText(Interval.of(2, 1))); // a > b (L408)
		assertEquals("", its.getText(Interval.of(0, 0))); // txt == null (L414)!
		// Interior EOF reached by LA(2) before totalTokens - 1 (L429 returns totalTokens - 1 = T_A!)
		its.seek(1);
		assertEquals(Token.EOF, its.LA(1));
		assertEquals(T_A, its.LA(2));
	}

	@Test
	public void testIncrementalParserInterpreterAndParseSessionBranches() {
		// 1. IncrementalParserInterpreter: hit DriverParser.getTokenNames (L409), getGrammarFileName (L412),
		//    Recognizer.getSempredText (L546), non-precedence StarLoopEntryState, SetTransition missing token (L333).
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		StarLoopEntryState loop = new StarLoopEntryState(); loop.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		StarLoopbackState lb = new StarLoopbackState(); lb.ruleIndex = 0;
		BasicState afterLoop = new BasicState(); afterLoop.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		loop.loopBackState = lb;
		atn.addState(r0); atn.addState(loop); atn.addState(body); atn.addState(lb); atn.addState(afterLoop); atn.addState(stop0);
		atn.defineDecisionState(loop);
		r0.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(body));
		loop.addTransition(new EpsilonTransition(afterLoop));
		body.addTransition(new AtomTransition(lb, T_A));
		lb.addTransition(new EpsilonTransition(loop));
		afterLoop.addTransition(new SetTransition(stop0, IntervalSet.of(T_B, T_LP))); // SetTransition!
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };

		ATN lexAtn = buildTwoModeAbLexerAtn();
		TwoModeAbLexer lex = new TwoModeAbLexer(CharStreams.fromString("a)"), lexAtn,
			new String[] { "AB", "LP", "WS", "A", "B", "RP", "WS1" }, new String[] { "DEFAULT_MODE", "M1" });
		assertNull(lex.getSempredText(0, 0)); // hits Recognizer.java L546!
		IncrementalParserInterpreter interp = new IncrementalParserInterpreter(
			"Interp.g4", VOCAB, new String[] { "r0" }, atn, lex);
		// Input has T_A then T_RP (missing SetTransition {T_B..T_LP} -> hits L333!)
		GreenCst cst = interp.parseInitial(CharStreams.fromString("a)"), 0);
		assertNotNull(cst);
		IncrementalTokenStream.TokenSegment seg = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, T_RP, Token.EOF },
			new int[] { 0, 0, 0 },
			new int[] { 0, 1, 2 },
			new int[] { 0, 1, 1 },
			null, 0, 3, 0);
		IncrementalTokenStream ts = new IncrementalTokenStream(
			CharStreams.fromString("a)"), new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { seg }, 0);

		// 2. IncrementalParseSession.isSyntheticLeftRecPreambleAction with entry == null (L453) & empty BlockStartState
		ATN precNullEntry = new ATN(ATNType.PARSER, 10);
		RuleStartState prs = new RuleStartState(); prs.ruleIndex = 0; prs.isPrecedenceRule = true;
		BasicState actState = new BasicState(); actState.ruleIndex = 0;
		RuleStopState pstop = new RuleStopState(); pstop.ruleIndex = 0;
		prs.stopState = pstop;
		precNullEntry.addState(prs); precNullEntry.addState(actState); precNullEntry.addState(pstop);
		EpsilonTransition nullTargetTr = new EpsilonTransition(actState);
		nullTargetTr.target = null; // triggers L453 (entry == null -> return false)!
		prs.addTransition(nullTargetTr);
		actState.addTransition(new ActionTransition(pstop, 0, -1, false));
		precNullEntry.ruleToStartState = new RuleStartState[] { prs };
		precNullEntry.ruleToStopState = new RuleStopState[] { pstop };
		assertFalse(IncrementalParseSession.verifyAtnPurity(precNullEntry, null));

		// Empty BlockStartState as entry (entry.getNumberOfTransitions() == 0)
		BasicBlockStartState emptyBlk = new BasicBlockStartState(); emptyBlk.ruleIndex = 0;
		precNullEntry.addState(emptyBlk);
		nullTargetTr.target = emptyBlk;
		assertFalse(IncrementalParseSession.verifyAtnPurity(precNullEntry, null));

		// 3. IncrementalParseSession.tryReuse branches:
		//    cur == null, empty GreenCst (OldTreeCursor exhausted L471), parser == null, invState < 0,
		//    leading trivia reused cleanly (L333 false arm), eofAppended with oldEofTokIdx < 0 (L321),
		//    expectedOldFullStart < iv.oldTokStart / > oldSyntaxTokIdx (L272), ruleIndex OOB (L277).
		IncrementalParseSession ps = new IncrementalParseSession(atn, null);
		GreenCstBuilder b = new GreenCstBuilder();
		assertFalse(ps.tryReuse(b, 0, 0, 0)); // cur == null (L256)
		b.abort();

		// Empty old GreenCst -> OldTreeCursor exhausted immediately (L471)!
		Parser dummyP = new Parser(ts) {
			@Override public ATN getATN() { return atn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "D.g4"; }
		};
		dummyP.setInterpreter(new ParserATNSimulator(dummyP, atn));
		GreenCstBuilder emptyB = new GreenCstBuilder();
		GreenCst emptyCst = emptyB.finish(CharStreams.fromString(""), new String[] { "r0" });
		ps.commitParse(emptyCst);
		IncrementalLexerSession.SpliceInterval[] splices = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(0, 10, 0, 0)
		};
		ps.beginIncrementalParse(dummyP, ts,
			new IncrementalLexerSession.LexResult(ts, splices, 0, ts.size(), -1, true), false);
		GreenCstBuilder b2 = new GreenCstBuilder();
		assertFalse(ps.tryReuse(b2, 0, 0, 0));
		b2.abort();
		ps.abortParse();

		// Build reusable 5-token subtree WITH 1 leading hidden trivia token at idx 0 so mappedFullStart != newSyntaxTokIdx!
		IncrementalTokenStream.TokenSegment trivSeg = new IncrementalTokenStream.TokenSegment(
			new int[] { T_WS, T_A, T_A, T_A, T_A, Token.EOF },
			new int[] { Token.HIDDEN_CHANNEL, 0, 0, 0, 0, 0 },
			new int[] { 0, 1, 2, 3, 4, 5 },
			new int[] { 0, 1, 2, 3, 4, 4 },
			null, 0, 6, 0);
		CharStream trivCs = CharStreams.fromString(" aaaa");
		IncrementalTokenStream trivTs = new IncrementalTokenStream(
			trivCs, new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { trivSeg }, 0);

		GreenCstBuilder oldB = new GreenCstBuilder();
		oldB.enterRule(0, 1, 1);
		long[] scratch = new long[8];
		int nextRaw = 0;
		for (int tok = 1; tok <= 4; tok++) {
			nextRaw = GreenTriviaPacker.appendIncrementalToken(oldB, trivTs, trivCs, tok, false, nextRaw, scratch);
		}
		oldB.exitRule(4);
		GreenCst oldReusable = oldB.finish(trivCs, new String[] { "r0" });

		// Reuse with invState == -1, eofAppended == true & oldEofTokIdx == -1, leading trivia at 0!
		trivTs.seekRawWithoutWatermark(1); // syntax token at 1, nextUnattachedRawTok at 0!
		ps.commitParse(oldReusable);
		IncrementalLexerSession.SpliceInterval[] trivSplices = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(0, 6, 0, 0)
		};
		ps.beginIncrementalParse(dummyP, trivTs,
			new IncrementalLexerSession.LexResult(trivTs, trivSplices, 0, trivTs.size(), -1, true), true);
		GreenCstBuilder newB = new GreenCstBuilder();
		// First check expectedOldFullStart > oldSyntaxTokIdx (L272) without moving cursor!
		ps.setNextUnattachedRawToken(2);
		assertFalse(ps.tryReuse(newB, 0, -1, 0));
		ps.setNextUnattachedRawToken(0);
		// Reuse cleanly with leading trivia (mappedFullStart=0 != newSyntaxTokIdx=1, nextOnChannel(0)==1 -> L333)!
		assertTrue(ps.tryReuse(newB, 0, -1, 0));
		assertEquals(1, ps.getLastReusedSubtreeCount());
		newB.abort();
		ps.abortParse();

		// Separate incremental parse for ruleIndex OOB checks (L277) so monotonic cursor starts fresh!
		trivTs.seekRawWithoutWatermark(1);
		ps.beginIncrementalParse(dummyP, trivTs,
			new IncrementalLexerSession.LexResult(trivTs, trivSplices, 0, trivTs.size(), -1, true), true);
		GreenCstBuilder oobB = new GreenCstBuilder();
		assertFalse(ps.tryReuse(oobB, -1, -1, 0));
		assertFalse(ps.tryReuse(oobB, 99, -1, 0));
		oobB.abort();
		ps.abortParse();
	}

	@Test
	public void testGreenCstDriverSupportAndTriviaPackerDeepBranches() throws RecognitionException {
		// Build small parser ATN with decision 0
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0;
		BasicState alt1 = new BasicState(); alt1.ruleIndex = 0;
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		dec.endState = end; end.startState = dec;
		atn.addState(r0); atn.addState(dec); atn.addState(alt1); atn.addState(alt2); atn.addState(end); atn.addState(stop0);
		atn.defineDecisionState(dec);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		alt1.addTransition(new AtomTransition(end, T_A));
		alt2.addTransition(new AtomTransition(end, T_B));
		end.addTransition(new AtomTransition(stop0, Token.EOF));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };

		// 1. UnbufferedTokenStream (non-Incremental, non-Buffered) with >32 tokens + IncrementalParserATNSimulator with session==null (L46, L65)
		List<Token> manyToks = new ArrayList<Token>();
		for (int i = 0; i < 40; i++) {
			CommonToken ct = new CommonToken(T_A, "a");
			ct.setTokenIndex(i);
			ct.setStartIndex(i);
			ct.setStopIndex(i);
			manyToks.add(ct);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(40);
		manyToks.add(eof);

		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(manyToks));
		cts.fill();
		Parser p = new Parser(cts) {
			@Override public ATN getATN() { return atn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "D.g4"; }
		};
		IncrementalParserATNSimulator incSim = new IncrementalParserATNSimulator(p, atn);
		p.setInterpreter(incSim);
		DefaultErrorStrategy des1 = new DefaultErrorStrategy();
		p.setErrorHandler(des1);
		p.removeErrorListeners();

		// Driver with session == null & savedInterp instanceof IncrementalParserATNSimulator (L46) + SLL adaptivePredict (L236 false arm)
		GreenCstParserDriver d1 = GreenCstParserDriver.begin(p, null);
		try {
			d1.enterRule(0, 1, r0.stateNumber, -1);
			assertEquals(1, d1.adaptivePredict(0)); // SLL (not full context -> L236 false arm!)
			// Exercise packed fast paths & matchSet2/Mask/Kw (including fast-path miss -> slow path L81, L100, L129, L136, L138, L159, L165, L174, L180!)
			d1.matchSet2(alt1.stateNumber, T_B, T_A); // matches t2 (T_A)!
			d1.matchSetMask(alt1.stateNumber, T_A, 1L); // matches mask!
			d1.matchKw(alt1.stateNumber, T_A, "a");
			// Trigger fast-path miss (mismatch -> slow path) on matchSetMask (off < 0 & off >= 64 & bit 0), matchKw (wrong text & wrong type), matchSet2 (mismatch)!
			p.setErrorHandler(new DefaultErrorStrategy() {
				@Override public Token recoverInline(Parser recognizer) { return recognizer.consume(); }
			});
			d1.matchKw(alt1.stateNumber, -1, "a"); // ttype <= 0 (L129) & la1 != ttype (L136)!
			d1.matchKw(alt1.stateNumber, T_A, "WRONG_LIT"); // wrong literal (L138)!
			d1.matchSet2(alt1.stateNumber, T_B, T_LP); // mismatch (L165)!
			d1.matchSetMask(alt1.stateNumber, 50, 1L); // off < 0 (L180)!
			d1.matchSetMask(alt1.stateNumber, T_A, 2L); // off == 0, bit 0 (L180)!
			d1.matchSetEOF(alt1.stateNumber, true); // la1 != EOF -> consume()!
			d1.matchSetEOF(alt1.stateNumber, false); // mismatch -> recoverInlineAt!
			// Push >16 frames to grow ruleStack/invStateStack (L302)
			for (int k = 0; k < 20; k++) {
				d1.enterRule(0, 1, r0.stateNumber, k);
			}
			for (int k = 0; k < 20; k++) {
				d1.exitRule();
			}
			// Also test unrollRecursion when depth == mark & inv < 0 (L344, L347)
			int mark = d1.enterRecursionRule(0, r0.stateNumber, -1, 0);
			d1.unrollRecursion(mark);
			d1.unrollRecursion(mark); // depth == mark (L347 false arm)!
			d1.exitRule();
			d1.exitRule(); // depth == 0 no-op (L322)
		}
		finally {
			d1.end();
			d1.end(); // double end() idempotent guard!
		}

		// 2. Slow-path GreenCstDriverSupport on BufferedTokenStream (non-CommonTokenStream -> fastCommon == null -> L65)
		//    in error recovery mode -> hits L81, L100, L129, L136, L138, L159, L165, L174, L180, L201, L217, L269, L274, L283!
		List<Token> smallToks = Arrays.<Token>asList(
			new CommonToken(T_A, "a"),
			new CommonToken(T_A, "a"),
			new CommonToken(T_B, "b"),
			new CommonToken(T_A, "a"),
			new CommonToken(T_A, "a"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		for (int i = 0; i < smallToks.size(); i++) {
			((CommonToken) smallToks.get(i)).setTokenIndex(i);
		}
		org.antlr.v4.runtime.BufferedTokenStream bts = new org.antlr.v4.runtime.BufferedTokenStream(new ListTokenSource(smallToks));
		bts.fill();
		p.setInputStream(bts);
		p.setInterpreter(new ParserATNSimulator(p, atn));
		// Force fast path disabled via custom error strategy that keeps errorRecoveryMode true during slow path
		final class StickyErr extends DefaultErrorStrategy {
			@Override public void reportMatch(Parser recognizer) { /* keep errorRecoveryMode true for test */ }
			void forceError(Parser recognizer) { beginErrorCondition(recognizer); }
		}
		StickyErr stickyErr = new StickyErr();
		p.setErrorHandler(stickyErr);
		stickyErr.forceError(p);
		assertTrue(stickyErr.inErrorRecoveryMode(p));

		IncrementalParseSession sess = new IncrementalParseSession(atn, null);
		GreenCstParserDriver d2 = GreenCstParserDriver.begin(p, sess);
		try {
			d2.enterRule(0, 1, r0.stateNumber, -1);
			d2.consume(alt1.stateNumber); // slow consume with err == true (L81)!
			d2.match(alt1.stateNumber, T_A); // slow match with err == true (L100)!
			d2.matchSet2(alt2.stateNumber, T_A, T_B); // slow matchSet2 matching t2 (L159)!
			d2.matchKw(alt1.stateNumber, T_A, "a"); // slow matchKw with err == true (L136)!
			d2.matchSetMask(alt1.stateNumber, T_A, 1L); // slow matchSetMask matching (L174)!
			d2.matchSetEOF(end.stateNumber, true); // slow matchSetEOF at EOF with err == true (L201)!
			// Latch deferred sync while matchedEOF == true so end() hits L269 -> deferred.clear() and L274 -> session.abortParse()!
			d2.deferred.latchIfAbsent(end.stateNumber, 0);
		}
		finally {
			d2.end();
		}

		// 3. GreenTriviaPacker deep branches:
		//    - >8 trivia tokens overflowing scratch (L65, L130)
		//    - un-filled CommonTokenStream triggering stream.LA(2) in appendGenericToken (L110) with input == null (L114)
		//    - invalid channel (>0xFF) & huge charWidth (>0xFFFFFF) triggering packOk == false (L187)
		//    - out-of-range syntaxTokIdx in appendIncrementalToken (L47, L72, L73) & stop < start (L199)
		List<Token> trivToks = new ArrayList<Token>();
		for (int i = 0; i < 12; i++) {
			CommonToken ws = new CommonToken(T_WS, i == 11 ? "\n" : " ");
			ws.setChannel(i == 0 ? 300 : Token.HIDDEN_CHANNEL); // channel 300 > 0xFF -> state[2] = 0 (L187)!
			ws.setTokenIndex(i);
			ws.setStartIndex(i);
			ws.setStopIndex(i);
			trivToks.add(ws);
		}
		CommonToken mainT = new CommonToken(T_A, "a");
		mainT.setTokenIndex(12); mainT.setStartIndex(12); mainT.setStopIndex(12);
		trivToks.add(mainT);
		CommonToken trailWs = new CommonToken(T_WS, "\n");
		trailWs.setChannel(Token.HIDDEN_CHANNEL);
		trailWs.setTokenIndex(13); trailWs.setStartIndex(13); trailWs.setStopIndex(13);
		trivToks.add(trailWs);
		CommonToken endEof = new CommonToken(Token.EOF, "<EOF>");
		endEof.setTokenIndex(14);
		trivToks.add(endEof);

		CommonTokenStream lazyCts = new CommonTokenStream(new ListTokenSource(trivToks));
		lazyCts.seek(12); // do NOT call fill() so trailEnd >= total triggers stream.LA(2) (L110)!
		GreenCstBuilder tb = new GreenCstBuilder();
		tb.enterRule(0, 1, 12);
		int nxt = GreenTriviaPacker.appendGenericToken(
			tb, lazyCts, null, 12, Token.DEFAULT_CHANNEL, false, 0, new long[4], new int[4]);
		assertEquals(14, nxt);
		// Out-of-range syntaxTokIdx & negative syntaxTokIdx & recordTrivia overflow arms (L47, L72, L73, L187, L199)
		IncrementalTokenStream.TokenSegment badSeg = new IncrementalTokenStream.TokenSegment(
			new int[] { -2, GreenSlab.MAX_USER_TOKEN_TYPE + 5, T_WS, T_WS, Token.EOF },
			new int[] { 2, 2, -1, 2, 0 },
			new int[] { 0, 0, 0, 0, -1 },
			new int[] { 0, 0, 0, 0x1000000, -1 }, // cw > 0xFFFFFF + negative ch + tt < 0 + tt > MAX -> hits ALL L187 arms!
			null, 0, 5, 0);
		IncrementalTokenStream badIts = new IncrementalTokenStream(
			CharStreams.fromString("ab"), new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { badSeg }, 0);
		int nxt2 = GreenTriviaPacker.appendIncrementalToken(tb, badIts, CharStreams.fromString("ab"), 4, false, 0, new long[2]);
		assertEquals(5, nxt2);
		int nxtNeg = GreenTriviaPacker.appendIncrementalToken(tb, badIts, CharStreams.fromString("ab"), -1, false, 0, new long[2]);
		assertEquals(0, nxtNeg);
		tb.exitRule(14);
		tb.abort();
	}

	@Test
	public void testIncrementalEdgeBranchesModeStackResyncTriviaAndInterpreterAbort() {
		// 1. IncrementalLexerSession:
		//    - lexer error during applyEdits sets reusable=false (L378), next applyEdits falls back (L329 !old.reusable)
		//    - oldDocLength != currentDocLength & newDocLength != newInput.size() (L329)
		//    - nested pushMode(1) so resync matches mode==1 but fails stackId comparison (L548)!
		ATN lexAtn = buildTwoModeAbLexerAtn();
		// Allow '(' inside mode 1 to pushMode(1) again so we can test same mode == 1 with DIFFERENT stackId!
		RuleStartState rPushM1 = new RuleStartState(); rPushM1.ruleIndex = 7;
		BasicState rPushM1a = new BasicState(); rPushM1a.ruleIndex = 7;
		RuleStopState rPushM1Stop = new RuleStopState(); rPushM1Stop.ruleIndex = 7;
		rPushM1.stopState = rPushM1Stop;
		lexAtn.addState(rPushM1); lexAtn.addState(rPushM1a); lexAtn.addState(rPushM1Stop);
		lexAtn.modeToStartState.get(1).addTransition(new EpsilonTransition(rPushM1));
		rPushM1.addTransition(new AtomTransition(rPushM1a, '('));
		rPushM1a.addTransition(new ActionTransition(rPushM1Stop, 7, 0, false));
		lexAtn.ruleToStartState = Arrays.copyOf(lexAtn.ruleToStartState, 8);
		lexAtn.ruleToStartState[7] = rPushM1;
		lexAtn.ruleToStopState = Arrays.copyOf(lexAtn.ruleToStopState, 8);
		lexAtn.ruleToStopState[7] = rPushM1Stop;
		lexAtn.ruleToTokenType = Arrays.copyOf(lexAtn.ruleToTokenType, 8);
		lexAtn.ruleToTokenType[7] = T_LP;
		lexAtn.clearDFA();

		String[] rnames = new String[] { "AB", "LP", "WS", "A", "B", "RP", "WS1", "LP1" };
		String[] mnames = new String[] { "DEFAULT_MODE", "M1" };
		TwoModeAbLexer lex = new TwoModeAbLexer(CharStreams.fromString("(a a a)"), lexAtn, rnames, mnames);
		IncrementalLexerSession sess = new IncrementalLexerSession(lex);

		// Old doc "(a a a)": at index 2 ('a'), mode=1, stack=[0].
		// Edit [0..1 -> "(("]: now at old index 2 ('a'), mode=1, stack=[0, 1] -> SAME mode, DIFFERENT stackId (L548)!
		String base = "(a a a a a a)";
		sess.lexInitial(CharStreams.fromString(base));
		IncrementalLexerSession.LexResult nestRes = sess.applyEdits(
			CharStreams.fromString("((a a a a a a)"), EditMap.single(base.length(), TextEdit.of(0, 1, "((")));
		assertTrue(nestRes.incrementalUsed);

		// Trigger lexer error ('!' unrecognized) during applyEdits -> snapshot.reusable = false (L378),
		// then next applyEdits falls back via !old.reusable (L329)!
		String baseClean = "a b a b a b";
		sess.lexInitial(CharStreams.fromString(baseClean));
		IncrementalLexerSession.LexResult errRes = sess.applyEdits(
			CharStreams.fromString("! b a b a b"), EditMap.single(baseClean.length(), TextEdit.of(0, 1, "!")));
		assertTrue(errRes.incrementalUsed);
		IncrementalLexerSession.LexResult afterErr = sess.applyEdits(
			CharStreams.fromString("a b a b a b"), EditMap.single(baseClean.length(), TextEdit.of(0, 1, "a")));
		assertFalse(afterErr.incrementalUsed); // !old.reusable -> full re-lex!

		// Mismatched oldDocLength & newDocLength -> fallback (L329):
		assertFalse(sess.applyEdits(CharStreams.fromString("a b a b a b"),
			EditMap.single(99, TextEdit.of(0, 1, "a"))).incrementalUsed);
		assertFalse(sess.applyEdits(CharStreams.fromString("a b"),
			EditMap.single(baseClean.length(), TextEdit.of(0, 1, "a"))).incrementalUsed);

		// 2. TextEdit L89 (utf16End == 0):
		TextEdit zeroEnd = TextEdit.fromUtf16Offsets("ab", 0, 0, "x");
		assertEquals(0, zeroEnd.getOldStart());
		assertEquals(0, zeroEnd.getOldEnd());

		// 3. IncrementalTokenStream L316/L329 (LA/LT negative lookback past start) & L414 (true null token text):
		CharStream nullTextCs = new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return CharStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 2; }
			@Override public String getSourceName() { return "null-text"; }
		};
		IncrementalTokenStream.TokenSegment nullTxtSeg = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, T_WS },
			new int[] { Token.DEFAULT_CHANNEL, Token.HIDDEN_CHANNEL },
			new int[] { 0, 5 }, // start=0,stop=0 -> nullTextCs.getText()==null (L414)! start=5,stop=2 -> charWidthOf stop<start!
			new int[] { 0, 2 },
			null, 0, 2, 0);
		IncrementalTokenStream itsNull = new IncrementalTokenStream(
			nullTextCs, new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { nullTxtSeg }, 0);
		assertEquals(Token.EOF, itsNull.LA(-3)); // idx < 0 -> L316!
		assertNull(itsNull.LT(-3));              // idx < 0 -> L329!
		assertEquals("", itsNull.getText(Interval.of(0, 0))); // txt == null -> L414!

		// 4. GreenTriviaPacker L47/L110/L114/L199:
		//    - appendIncrementalToken where trailing trivia hits totalRaw without EOF (L47) & start<0/stop<start (L199)
		//    - appendGenericToken where trailEnd >= total && syntaxTokIdx != stream.index() (L110) and trailing hits total (L114)
		IncrementalTokenStream.TokenSegment negStartSeg = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, T_WS },
			new int[] { Token.DEFAULT_CHANNEL, Token.HIDDEN_CHANNEL },
			new int[] { -1, 5 }, // start=-1 -> charWidthOf start<0! start=5,stop=2 -> charWidthOf stop<start!
			new int[] { 0, 2 },
			null, 0, 2, 0);
		IncrementalTokenStream itsNegStart = new IncrementalTokenStream(
			CharStreams.fromString("ab"), new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { negStartSeg }, 0);
		GreenCstBuilder gb = new GreenCstBuilder();
		gb.enterRule(0, 0, 0);
		int afterInc = GreenTriviaPacker.appendIncrementalToken(gb, itsNegStart, CharStreams.fromString("ab"), 0, false, 0, new long[4]);
		assertEquals(2, afterInc); // scanned trailing T_WS all the way to totalRaw=2 (L47 & L199)!

		CommonToken t0 = new CommonToken(T_A, "a"); t0.setTokenIndex(0); t0.setStartIndex(0); t0.setStopIndex(0);
		CommonToken t1 = new CommonToken(T_WS, " "); t1.setChannel(Token.HIDDEN_CHANNEL); t1.setTokenIndex(1); t1.setStartIndex(1); t1.setStopIndex(1);
		CommonTokenStream noEofCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(t0, t1)));
		// Note: seek(0) without fill so stream.index()==0; pass syntaxTokIdx=1 (last tok) -> trailEnd(2)>=total && syntaxTokIdx!=index (L110)!
		noEofCts.fill();
		noEofCts.seek(0);
		assertEquals(2, GreenTriviaPacker.appendGenericToken(gb, noEofCts, CharStreams.fromString("a "), 1, 0, false, 1, new long[4], new int[4]));
		// Pass syntaxTokIdx=0 -> scans trailing T_WS at 1 and hits trailEnd==total(2) without EOF (L114)!
		assertEquals(2, GreenTriviaPacker.appendGenericToken(gb, noEofCts, CharStreams.fromString("a "), 0, 0, false, 0, new long[4], new int[4]));
		gb.exitRule(1);
		gb.abort();

		// 5. IncrementalParserInterpreter:
		//    - L181: exception during incremental applyEdits executes finally -> parseSession.abortParse()!
		//    - L240/L244: precedence rule with startState.transition(0).target instanceof DecisionState & precedence StarLoopEntryState exit (alt==2)!
		ATN precAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState pr0 = new RuleStartState(); pr0.ruleIndex = 0; pr0.isPrecedenceRule = true;
		BasicBlockStartState primaryDec = new BasicBlockStartState(); primaryDec.ruleIndex = 0;
		BasicState pAlt1 = new BasicState(); pAlt1.ruleIndex = 0;
		BasicState pAlt2 = new BasicState(); pAlt2.ruleIndex = 0;
		BlockEndState pEnd = new BlockEndState(); pEnd.ruleIndex = 0;
		primaryDec.endState = pEnd; pEnd.startState = primaryDec;
		StarLoopEntryState pLoop = new StarLoopEntryState(); pLoop.ruleIndex = 0; pLoop.precedenceRuleDecision = true;
		BasicState pLoopBody = new BasicState(); pLoopBody.ruleIndex = 0;
		StarLoopbackState pLoopBack = new StarLoopbackState(); pLoopBack.ruleIndex = 0;
		RuleStopState prStop = new RuleStopState(); prStop.ruleIndex = 0;
		pr0.stopState = prStop;
		pLoop.loopBackState = pLoopBack;
		precAtn.addState(pr0); precAtn.addState(primaryDec); precAtn.addState(pAlt1); precAtn.addState(pAlt2);
		precAtn.addState(pEnd); precAtn.addState(pLoop); precAtn.addState(pLoopBody); precAtn.addState(pLoopBack); precAtn.addState(prStop);
		precAtn.defineDecisionState(primaryDec);
		precAtn.defineDecisionState(pLoop);
		pr0.addTransition(new EpsilonTransition(primaryDec));
		primaryDec.addTransition(new EpsilonTransition(pAlt1));
		primaryDec.addTransition(new EpsilonTransition(pAlt2));
		pAlt1.addTransition(new AtomTransition(pEnd, T_A));
		pAlt2.addTransition(new AtomTransition(pEnd, T_B));
		pEnd.addTransition(new EpsilonTransition(pLoop));
		pLoop.addTransition(new EpsilonTransition(pLoopBody));
		pLoop.addTransition(new EpsilonTransition(prStop));
		pLoopBody.addTransition(new AtomTransition(pLoopBack, T_B));
		pLoopBack.addTransition(new EpsilonTransition(pLoop));
		precAtn.ruleToStartState = new RuleStartState[] { pr0 };
		precAtn.ruleToStopState = new RuleStopState[] { prStop };
		precAtn.clearDFA();

		IncrementalParserInterpreter precInterp = new IncrementalParserInterpreter(
			"Prec.g4", VOCAB, new String[] { "expr" }, precAtn, lex);
		GreenCst precCst = precInterp.parseInitial(CharStreams.fromString("bb"), 0);
		assertEquals(2, precCst.getRootSlab().getTokenWidth(precCst.getRootIndex())); // 'b' + 'b' consumed, loop exits alt 2!
		try {
			precInterp.applyEdits(CharStreams.fromString("aa"), EditMap.single(2, TextEdit.of(0, 2, "aa")), 99);
			fail("expected ArrayIndexOutOfBoundsException for invalid startRuleIndex");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			assertTrue(expected.getMessage().contains("99"));
		}
	}
}
