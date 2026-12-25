/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 coverage tests closing remaining reachable lines and branches in
 * {@link CommonTokenStreamCursor}, {@link TokenStreamCursor},
 * {@link BufferedTokenStream}, {@link LexerDiagnostics},
 * {@link SmallChildListOps}, {@link ParserDiagnostics},
 * {@link ParserInterpreter}, {@link CodePointTokenBatcher}, and
 * {@link CodePointFrontierScanner}.
 */
public class TestCovIter2RuntimeCoreEdges {

	private static CommonToken tok(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static CodePointCharStream bytesStream(String ascii) {
		byte[] bytes = ascii.getBytes(StandardCharsets.ISO_8859_1);
		return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)), "bytes");
	}

	private static final class ReadOnlyToken implements Token {
		private final int type;
		private final String text;

		ReadOnlyToken(int type, String text) {
			this.type = type;
			this.text = text;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
		@Override public int getTokenIndex() { return -1; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	private static void addPlusRule(ATN atn, TokensStartState modeStart, int r, IntervalSet set, int actIdx) {
		RuleStartState st = new RuleStartState();
		st.ruleIndex = r;
		RuleStopState sp = new RuleStopState();
		sp.ruleIndex = r;
		st.stopState = sp;
		BasicState ch = new BasicState();
		ch.ruleIndex = r;
		BasicState body = new BasicState();
		body.ruleIndex = r;
		atn.addState(st);
		atn.addState(ch);
		atn.addState(body);
		atn.addState(sp);
		atn.ruleToStartState[r] = st;
		atn.ruleToStopState[r] = sp;
		modeStart.addTransition(new EpsilonTransition(st));
		st.addTransition(new SetTransition(ch, set));
		ch.addTransition(new EpsilonTransition(body));
		if (actIdx >= 0) {
			ch.addTransition(new ActionTransition(sp, r, actIdx, false));
		}
		else {
			ch.addTransition(new EpsilonTransition(sp));
		}
		body.addTransition(new SetTransition(ch, set));
	}

	private static ATN buildSimpleLexerAtn(IntervalSet skipSet, IntervalSet hiddenSet) {
		int numRules = hiddenSet != null ? 3 : 2;
		ATN atn = new ATN(ATNType.LEXER, numRules);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.ruleToStartState = new RuleStartState[numRules];
		atn.ruleToStopState = new RuleStopState[numRules];
		atn.ruleToTokenType = new int[numRules];
		for (int i = 0; i < numRules; i++) {
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.lexerActions = hiddenSet != null
			? new LexerAction[]{ LexerSkipAction.INSTANCE, new LexerChannelAction(1) }
			: new LexerAction[]{ LexerSkipAction.INSTANCE };

		addPlusRule(atn, modeStart, 0, IntervalSet.of('a'), -1);
		addPlusRule(atn, modeStart, 1, skipSet, 0);
		if (hiddenSet != null) {
			addPlusRule(atn, modeStart, 2, hiddenSet, 1);
		}
		atn.modeToDFA = new DFA[]{ new DFA(modeStart, 0) };
		return atn;
	}

	private static class SimpleLexer extends Lexer {
		private final ATN atn;
		private final String[] modeNames;

		SimpleLexer(ATN atn, CharStream input, String[] modeNames) {
			super(input);
			this.atn = atn;
			this.modeNames = modeNames;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[]{ "A", "SKIP_WS", "HID_WS" }; }
		@Override public String getGrammarFileName() { return "Simple.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String[] getModeNames() { return modeNames; }
	}

	@Test
	public void testCommonTokenStreamCursorTokenStreamCursorAndBufferedFillEdges() {
		ATN lexAtn = buildSimpleLexerAtn(IntervalSet.of(' '), IntervalSet.of('\t'));

		// 1. CommonTokenStreamCursor.advanceNonEOFSlow L345-346:
		//    Null slot at index 1 in object-mode list -> advanceNonEOF delegates to advanceNonEOFSlow -> L344 t == null ->
		//    cts.consumeSuper() completes cleanly (via adjustSeekIndex skipping null slot 1 to index 2) and returns!
		CommonTokenStream ctsSkipNull = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(1, 0, "b", 1), tok(Token.EOF, 0, "<EOF>", 2)
		))) {
			@Override
			protected int adjustSeekIndex(int i) {
				return i == 1 ? 2 : super.adjustSeekIndex(i);
			}
		};
		ctsSkipNull.fill();
		Token t0 = ctsSkipNull.fastTokens.get(0);
		ctsSkipNull.fastTokens.set(1, null); // object mode + null slot at index 1
		ctsSkipNull.p = 0;
		ctsSkipNull.cachedLT1 = t0;
		CommonTokenStreamCursor.advanceNonEOF(ctsSkipNull, t0);
		assertEquals(2, ctsSkipNull.p);
		assertEquals(Token.EOF, ctsSkipNull.LT(1).getType());

		// 2. CommonTokenStreamCursor.advanceNonEOF L224 (ch == DEFAULT_CHANNEL && rawInput == null):
		//    Seed 1 token at index 0 so consumeNonEOF enters advanceNonEOF at next == sz (1 == 1) with lex._input == null!
		SimpleLexer nullInputLex = new SimpleLexer(lexAtn, null, null);
		CommonTokenStream ctsNullIn = new CommonTokenStream(nullInputLex);
		CommonToken seedTok = tok(1, 0, "a", 0);
		ctsNullIn.fastTokens.appendFast(seedTok);
		ctsNullIn.p = 0;
		ctsNullIn.cachedLT1 = seedTok;
		try {
			ctsNullIn.consumeNonEOF(seedTok);
			fail("expected IllegalStateException when lexer _input is null");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("non-null"));
		}

		// 3. CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold L471:
		//    Object-mode list (!list.packedMode) with buffered [on, hidden] backed by fast-ready Lexer ->
		//    scans past hidden slot 1, reaches L471 with lex != null && isDirectPackedRuntimeReady() && !list.packedMode!
		SimpleLexer readyLex = new SimpleLexer(lexAtn, bytesStream("a"), null);
		CommonTokenStream ctsObjReady = new CommonTokenStream(readyLex);
		ctsObjReady.fastTokens.appendFast(tok(1, 0, "init", 0));
		ctsObjReady.fastTokens.appendFast(tok(3, 1, "\t", 1));
		long packedHit = ctsObjReady.nextOnChannelIndexAndType(0);
		assertEquals(2, (int) (packedHit >>> 32));
		assertEquals(1, (int) packedHit);

		// 4. TokenStreamCursor.fetchBatch L95: tokens != fastTokens (ArrayList) with non-WritableToken!
		BufferedTokenStream arrRo = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new ReadOnlyToken(1, "ro"), new ReadOnlyToken(Token.EOF, "<EOF>")
		))) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		arrRo.fill();
		assertEquals(2, arrRo.size());
		assertEquals(-1, arrRo.get(0).getTokenIndex());

		// 5. TokenStreamCursor.prepareConsumeUncached L221 (!fetchedEOF && p >= sz) & L229 (p < 0 and p >= tokenCount())
		BufferedTokenStream bUnsynced = new BufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			tok(Token.EOF, 0, "<EOF>", 0)
		)));
		bUnsynced.fastTokens.appendFast(tok(1, 0, "a", 0));
		bUnsynced.p = 1; // p >= sz (1 >= 1) while fetchedEOF == false -> L221 false2 -> LA(1) syncs & returns EOF -> throws!
		bUnsynced.cachedLT1 = null;
		try {
			TokenStreamCursor.prepareConsumeUncached(bUnsynced);
			fail("expected IllegalStateException at EOF");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("EOF"));
		}

		BufferedTokenStream bFakeLa = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public int LA(int i) { return 1; }
		};
		bFakeLa.p = -1;
		assertNull(TokenStreamCursor.prepareConsumeUncached(bFakeLa)); // L229 p < 0 -> returns null
		bFakeLa.p = 5;
		assertNull(TokenStreamCursor.prepareConsumeUncached(bFakeLa)); // L229 p >= tokenCount() -> returns null

		// 6. BufferedTokenStream.fill() L759: alignedBase == true, TokenSource mutates bts.p = 0 during fetch -> finally sees p != -1!
		final BufferedTokenStream[] holder = new BufferedTokenStream[1];
		TokenSource mutatingSrc = new TokenSource() {
			private boolean emitted;
			@Override
			public Token nextToken() {
				if (!emitted) {
					emitted = true;
					holder[0].p = 0;
					return tok(1, 0, "a", 0);
				}
				return tok(Token.EOF, 0, "<EOF>", 1);
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "mut"; }
			@Override public void setTokenFactory(TokenFactory factory) { }
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		BufferedTokenStream bMutFill = new BufferedTokenStream(mutatingSrc);
		holder[0] = bMutFill;
		bMutFill.fill();
		assertEquals(0, bMutFill.p);
		assertEquals(2, bMutFill.size());
	}

	@Test
	public void testLexerDiagnosticsSmallChildListOpsParserDiagnosticsAndParserInterpreterEdges() {
		// 1. LexerDiagnostics L75: non-null getModeNames() with mode < 0 AND mode >= length (closes to 100% / 100%!)
		ATN lexAtn = buildSimpleLexerAtn(IntervalSet.of(' '), null);
		SimpleLexer namedModeLex = new SimpleLexer(lexAtn, CharStreams.fromString("a"), new String[]{ "DEFAULT", "M1" });
		LexerNoViableAltException lnv = new LexerNoViableAltException(namedModeLex, namedModeLex._input, -1, null);
		namedModeLex._mode = -1;
		assertTrue(LexerDiagnostics.formatLexerError(namedModeLex, lnv).contains("[mode #-1]"));
		namedModeLex._mode = 5;
		assertTrue(LexerDiagnostics.formatLexerError(namedModeLex, lnv).contains("[mode #5]"));
		namedModeLex._mode = 1;
		assertTrue(LexerDiagnostics.formatLexerError(namedModeLex, lnv).contains("[mode M1]"));

		// 2. SmallChildListOps L123: INITIAL_TAIL_CAPACITY == 6 -> 6->12 (oldCap < 16) AND 24->36 (oldCap >= 16)!
		SmallChildList growSmall = new SmallChildList();
		for (int i = 0; i < 8; i++) { // 2 inline + 6 tail (full, oldCap == 6 < 16)
			growSmall.add(new TerminalNodeImpl(tok(1, 0, "s" + i, i)));
		}
		growSmall.add(0, new TerminalNodeImpl(tok(1, 0, "ins-small", 99)));
		assertEquals(9, growSmall.size());
		assertEquals("ins-small", growSmall.get(0).getText());

		SmallChildList growLarge = new SmallChildList();
		for (int i = 0; i < 26; i++) { // 2 inline + 24 tail (full after 6->12->24, oldCap == 24 >= 16!)
			growLarge.add(new TerminalNodeImpl(tok(1, 0, "l" + i, i)));
		}
		growLarge.add(0, new TerminalNodeImpl(tok(1, 0, "ins-large", 99)));
		assertEquals(27, growLarge.size());
		assertEquals("ins-large", growLarge.get(0).getText());

		// 3. ParserDiagnostics L552 (non-empty deadEnds + recognizer == null -> atn == null)
		//    and L625 (distinct alts so ATNConfigSet does NOT merge: alt 1 DAG duplicate parent, alt 2 ArrayPredictionContext parent == null!)
		ATN pAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState rStart = new RuleStartState(); rStart.ruleIndex = 0;
		RuleStopState rStop = new RuleStopState(); rStop.ruleIndex = 0; rStart.stopState = rStop;
		StarLoopEntryState loopEntry = new StarLoopEntryState(); loopEntry.ruleIndex = 0; loopEntry.decision = 0;
		StarBlockStartState blkStart = new StarBlockStartState(); blkStart.ruleIndex = 0;
		BlockEndState blkEnd = new BlockEndState(); blkEnd.ruleIndex = 0;
		blkStart.endState = blkEnd; blkEnd.startState = blkStart;
		BasicState mid = new BasicState(); mid.ruleIndex = 0;
		StarLoopbackState loopBack = new StarLoopbackState(); loopBack.ruleIndex = 0;
		loopEntry.loopBackState = loopBack;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 0; loopEnd.loopBackState = loopBack;
		pAtn.addState(rStart); pAtn.addState(loopEntry); pAtn.addState(blkStart); pAtn.addState(mid);
		pAtn.addState(blkEnd); pAtn.addState(loopBack); pAtn.addState(loopEnd); pAtn.addState(rStop);
		pAtn.ruleToStartState = new RuleStartState[]{ rStart };
		pAtn.ruleToStopState = new RuleStopState[]{ rStop };
		pAtn.decisionToState.add(loopEntry);
		rStart.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(blkStart));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		blkStart.addTransition(new AtomTransition(mid, 1));
		mid.addTransition(new AtomTransition(blkEnd, 2));
		blkEnd.addTransition(new EpsilonTransition(loopBack));
		loopBack.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(rStop));
		pAtn.decisionToDFA = new DFA[]{ new DFA(loopEntry, 0) };

		String ser = new String(ATNSerializer.getSerializedAsChars(pAtn, Collections.singletonList("start")));
		ATN deserialized = new ATNDeserializer().deserialize(ser);
		CommonTokenStream eofStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok(Token.EOF, 0, "<EOF>", 0))));
		eofStream.fill();

		// L552: non-empty deadEnds with null recognizer -> atn == null
		ATNConfigSet nonEmptyDead = new ATNConfigSet();
		nonEmptyDead.add(ATNConfig.create(deserialized.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		NoViableAltException nvaNullRecNonEmpty = new NoViableAltException(null, eofStream,
			tok(1, 0, ",", 0), tok(1, 0, ",", 0), nonEmptyDead, null);
		assertNull(ParserDiagnostics.getExpectedContinuationTokens(nvaNullRecNonEmpty));

		// L625: distinct alts (alt 1 DAG with shared parent -> seen.put != null; alt 2 join(EMPTY_FULL, child) -> parent == null!)
		PredictionContext shared = PredictionContext.EMPTY_FULL.getChild(2);
		PredictionContext dagSharedParent = PredictionContext.join(shared.getChild(3), shared.getChild(4));
		PredictionContext arrWithNullParent = PredictionContext.join(PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL.getChild(2));
		ATNConfigSet distinctAlts = new ATNConfigSet();
		distinctAlts.add(ATNConfig.create(deserialized.ruleToStopState[0], 1, dagSharedParent));
		distinctAlts.add(ATNConfig.create(deserialized.ruleToStopState[0], 2, arrWithNullParent));
		assertEquals(2, distinctAlts.size());

		Parser miniP = new Parser(eofStream) {
			{ this._interp = new ParserATNSimulator(this, deserialized); }
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return null; }
			@Override public String[] getRuleNames() { return new String[]{ "start" }; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return deserialized; }
		};
		miniP.setState(2);
		NoViableAltException nvaDag = new NoViableAltException(miniP, eofStream,
			tok(1, 0, ",", 0), tok(1, 0, ",", 0), distinctAlts, new ParserRuleContext());
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvaDag));

		// 4. ParserInterpreter L332 (_input == null after enterRule) & L806 (recover at EOF with empty expectedTokens)
		ParserInterpreter nullInputAfterEnter = new ParserInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("start"), deserialized, eofStream) {
			@Override
			public void enterRule(ParserRuleContext localctx, int state, int ruleIndex) {
				super.enterRule(localctx, state, ruleIndex);
				this._input = null; // forces _input == null at L332!
			}
		};
		try {
			nullInputAfterEnter.parse(0);
			fail("expected NullPointerException after _input nulled in enterRule");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		// L806: stream already at EOF so recover() consumes 0 tokens (_input.index() == i) and enters L804-806 with isNil() == true!
		BasicState deadState = new BasicState();
		deserialized.addState(deadState);
		CommonTokenStream atEofStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok(Token.EOF, 0, "<EOF>", 0))));
		atEofStream.fill();
		ParserInterpreter recPi = new ParserInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("start"), deserialized, atEofStream);
		recPi._ctx = new ParserRuleContext();
		recPi.setState(deadState.stateNumber);
		recPi.recover(new InputMismatchException(recPi));
		assertEquals(1, recPi._ctx.getChildCount());
		assertEquals(Token.INVALID_TYPE, ((TerminalNodeImpl) recPi._ctx.getChild(0)).getSymbol().getType());
	}

	@Test
	public void testCodePointTokenBatcherExactPageBoundaryAndFrontierScannerEdgeMasks() {
		// 1. CodePointTokenBatcher L250 & L305:
		//    Exactly 256 tokens ending right at input limit with remaining=300 -> page 0 fills to STOP_FULL(0) at pos==limit,
		//    loop re-checks `totalWritten (256) < remaining (300) && pos (limit) < limit` -> exits via pos < limit FALSE!
		ATN flatAtn = buildSimpleLexerAtn(IntervalSet.of(' '), null);
		for (int i = 0; i < 6; i++) {
			CommonTokenStream w = new CommonTokenStream(new SimpleLexer(flatAtn, CharStreams.fromString("a a a "), null));
			w.fill();
		}
		DFA flatDfa = flatAtn.modeToDFA[0];
		for (int i = 0; i < 128 && !flatDfa.ensureFlatLexerReady(256); i++) {
			// warm flat table
		}
		assertTrue(flatDfa.ensureFlatLexerReady(256));

		StringBuilder exact256 = new StringBuilder(512);
		for (int i = 0; i < 256; i++) {
			if (i > 0) exact256.append(' ');
			exact256.append('a');
		}
		String exactStr = exact256.toString();

		SimpleLexer strExactLex = new SimpleLexer(flatAtn, CharStreams.fromString(exactStr), null);
		CommonTokenStream ctsExactStr = new CommonTokenStream(strExactLex);
		assertEquals(257, CodePointTokenBatcher.appendPackedBatch(ctsExactStr, 300, strExactLex, ctsExactStr.fastTokens, false, 0));
		assertTrue(ctsExactStr.fetchedEOF);

		SimpleLexer byteExactLex = new SimpleLexer(flatAtn, bytesStream(exactStr), null);
		CommonTokenStream ctsExactByte = new CommonTokenStream(byteExactLex);
		assertEquals(257, CodePointTokenBatcher.appendPackedBatch(ctsExactByte, 300, byteExactLex, ctsExactByte.fastTokens, false, 0));
		assertTrue(ctsExactByte.fetchedEOF);

		// 2. CodePointFrontierScanner L150/L475 (skipLo < 0L via bit 63 '?'), L486 (hiddenLo < 0L via bit 63 '?'),
		//    L150 ((skipLo >>> ' ') & 1L) == 0L, L189 (direct '\r'), L385 (target == null), L442 (crlf with '\n' in maskLo),
		//    and L456 (c == '\r' with crFree == true AND p >= 1 << 20)!

		// a) L150 ((skipLo >>> ' ') & 1L) == 0L & L189 (direct '\r') & L456 (c == '\r' with crFree == true):
		IntervalSet tabLfSet = new IntervalSet();
		tabLfSet.add('\t');
		tabLfSet.add('\n');
		ATN lfOnlySkipAtn = buildSimpleLexerAtn(tabLfSet, IntervalSet.of('\f'));
		SimpleLexer wLf = new SimpleLexer(lfOnlySkipAtn, CharStreams.fromString("\t\na\fa"), null);
		while (wLf.nextToken().getType() != Token.EOF) {}
		DFAState lfDs0 = lfOnlySkipAtn.modeToDFA[0].s0.get();
		lfOnlySkipAtn.modeToDFA[0].initStaticFastSkipLo((1L << '\t') | (1L << '\n'));
		assertTrue(lfDs0.hasFastSkipAny());
		assertTrue(lfOnlySkipAtn.modeToDFA[0].isFastSkipCrFree());

		// Input " a": t == ' ', skipLo >= 0L, bit ' ' is 0 -> L150 false3!
		CodePointCharStream.CodePointStringCharStream spNotSkipped =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(" a");
		SimpleLexer spLex = new SimpleLexer(lfOnlySkipAtn, spNotSkipped, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(spLex, spNotSkipped, lfDs0, 0, true));

		// Input "\u00E9a": direct non-ASCII start (t >= 128) hits L189 true1!
		CodePointCharStream.CodePointStringCharStream directNonAscii =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\u00E9a");
		SimpleLexer nonAsciiLex = new SimpleLexer(lfOnlySkipAtn, directNonAscii, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(nonAsciiLex, directNonAscii, lfDs0, 0, true));
		assertEquals(0, directNonAscii.index());

		// Input "\ra": t == '\r' directly at L189 (skips leading skip because '\r' not in mask) -> L189 true2!
		CodePointCharStream.CodePointStringCharStream directCr =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\ra");
		SimpleLexer crLex = new SimpleLexer(lfOnlySkipAtn, directCr, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(crLex, directCr, lfDs0, 0, true));

		// Input "\n\r": skipLeadingExtended skips '\n' with crFree == true, stops at c == '\r' ->
		// L456 (c != '\r' || crFree) TRUE2 -> returns packed with t == '\r' -> L189 true2!
		CodePointCharStream.CodePointStringCharStream lfThenCr =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\n\r");
		SimpleLexer lfCrLex = new SimpleLexer(lfOnlySkipAtn, lfThenCr, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(lfCrLex, lfThenCr, lfDs0, 0, true));

		// b) L442 (crlf == true with '\n' in maskLo AND without '\n' in maskLo, via crSelfLoops == true):
		IntervalSet crLfSet = new IntervalSet();
		crLfSet.add(' ');
		crLfSet.add('\r');
		crLfSet.add('\n');
		ATN crLfSkipAtn = buildSimpleLexerAtn(crLfSet, null);
		SimpleLexer wCrLf = new SimpleLexer(crLfSkipAtn, CharStreams.fromString("\r\na"), null);
		while (wCrLf.nextToken().getType() != Token.EOF) {}
		DFA crLfDfa = crLfSkipAtn.modeToDFA[0];
		DFAState crLfDs0 = crLfDfa.s0.get();
		// With '\n' in maskLo and crSelfLoops=true: consumes '\r\n' as single CRLF line break!
		crLfDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), true);
		CodePointCharStream.CodePointStringCharStream crLfIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\r\na");
		SimpleLexer crLfLex = new SimpleLexer(crLfSkipAtn, crLfIn, null);
		CommonToken crLfTok = CodePointFrontierScanner.scanAsciiToken(crLfLex, crLfIn, crLfDs0, -1, true);
		assertNotNull(crLfTok);
		assertEquals(1, crLfTok.getType());
		assertEquals("a", crLfTok.getText());
		assertEquals(2, crLfTok.getLine());
		assertEquals(0, crLfTok.getCharPositionInLine());

		// Without '\n' in maskLo and crSelfLoops=true: skips '\r' alone, stops at '\n' (L442 crlf && '\n' not in maskLo -> FALSE!)
		crLfDfa.initStaticFastSkipLo(1L << ' ', true);
		CodePointCharStream.CodePointStringCharStream crOnlyCrlfIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\r\na");
		SimpleLexer crOnlyCrlfLex = new SimpleLexer(crLfSkipAtn, crOnlyCrlfIn, null);
		CommonToken crOnlyTok = CodePointFrontierScanner.scanAsciiToken(crOnlyCrlfLex, crOnlyCrlfIn, crLfDs0, -1, true);
		assertNotNull(crOnlyTok);
		assertEquals(1, crOnlyTok.getType());
		assertEquals("a", crOnlyTok.getText());
		assertEquals(2, crOnlyTok.getLine());

		// c) L150/L475 (skipLo < 0L via bit 63) & L486 (hiddenLo < 0L via bit 63):
		ATN negMaskAtn = buildSimpleLexerAtn(IntervalSet.of(' '), IntervalSet.of('\t'));
		SimpleLexer wNeg = new SimpleLexer(negMaskAtn, CharStreams.fromString(" a\ta"), null);
		while (wNeg.nextToken().getType() != Token.EOF) {}
		DFA negDfa = negMaskAtn.modeToDFA[0];
		DFAState negDs0 = negDfa.s0.get();
		negDfa.initStaticFastSkipLo((1L << ' ') | (1L << 63)); // bit 63 sets sign bit -> skipLo < 0L!
		negDfa.initStaticFastHiddenLo((1L << '\t') | (1L << 63), 1, false); // bit 63 -> hiddenLo < 0L!
		CodePointCharStream.CodePointStringCharStream negSpIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(" a");
		SimpleLexer negSpLex = new SimpleLexer(negMaskAtn, negSpIn, null);
		CommonToken negSpTok = CodePointFrontierScanner.scanAsciiToken(negSpLex, negSpIn, negDs0, 0, true);
		assertNotNull(negSpTok);
		assertEquals(1, negSpTok.getType());
		assertEquals("a", negSpTok.getText());

		// d) L456 (p >= 1 << 20): 1,048,576 spaces followed by 'a' with hasFastSkipAny() == true!
		IntervalSet spNlSet = new IntervalSet();
		spNlSet.add(' ');
		spNlSet.add('\n');
		ATN bigRunAtn = buildSimpleLexerAtn(spNlSet, null);
		SimpleLexer wBig = new SimpleLexer(bigRunAtn, CharStreams.fromString(" \na"), null);
		while (wBig.nextToken().getType() != Token.EOF) {}
		DFAState bigDs0 = bigRunAtn.modeToDFA[0].s0.get();
		assertTrue(bigDs0.hasFastSkipAny());
		char[] millionSp = new char[(1 << 20) + 1];
		Arrays.fill(millionSp, 0, 1 << 20, ' ');
		millionSp[1 << 20] = 'a';
		CodePointCharStream.CodePointStringCharStream bigRunIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(new String(millionSp));
		SimpleLexer bigRunLex = new SimpleLexer(bigRunAtn, bigRunIn, null);
		CommonToken bigRunTok = CodePointFrontierScanner.scanAsciiToken(bigRunLex, bigRunIn, bigDs0, -1, true);
		assertNotNull(bigRunTok);
		assertEquals(1, bigRunTok.getType());
		assertEquals(1 << 20, bigRunTok.getStartIndex());
	}
}
