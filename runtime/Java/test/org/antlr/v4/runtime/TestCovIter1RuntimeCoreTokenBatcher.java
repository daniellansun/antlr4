/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link CodePointTokenBatcher} and {@link CodePointFrontierScanner}.
 */
public class TestCovIter1RuntimeCoreTokenBatcher {

	private static CodePointCharStream bytesStream(String ascii) {
		byte[] bytes = ascii.getBytes(StandardCharsets.ISO_8859_1);
		return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)), "bytes");
	}

	private static CodePointCharStream chars16Stream(String bmp) {
		return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(bmp.toCharArray())), "chars16");
	}

	private interface BatchAction {
		void run(BatchLexer lex, int actionIndex);
	}

	private interface PredFn {
		boolean test(BatchLexer lex, int predIndex);
	}

	private static class BatchLexer extends Lexer {
		private final ATN atn;
		private final BatchAction action;
		private final PredFn pred;

		BatchLexer(ATN atn, CharStream input, BatchAction action, PredFn pred) {
			super(input);
			this.atn = atn;
			this.action = action;
			this.pred = pred;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[]{ "ID", "WS", "HID", "X", "Y", "EOF_RULE", "TWO_ACT" }; }
		@Override public String getGrammarFileName() { return "Batch.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
			if (action != null) {
				action.run(this, actionIndex);
			}
		}

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			return pred == null || pred.test(this, predIndex);
		}
	}

	/**
	 * Clean ATN for flat & batch tests:
	 *   r0 (type 1): 'a'+ (supports >= 256 char tokens)
	 *   r1 (type 2): '\n' (or [ \n] -> skip / hidden depending on flags)
	 *   r2 (type 3): ' ' -> channel(1)
	 *   r3 (type 4): 'x' -> custom action 0
	 *   r4 (type 5): 'y' -> custom action 1
	 */
	private static ATN buildBatchAtn(boolean includeSpaceSkip, boolean includeLfSkip, boolean includeCrSkip,
									 boolean includeHiddenTab, boolean includeMultiAct) {
		int numRules = includeMultiAct ? 7 : 6;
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
		atn.lexerActions = new LexerAction[]{
			LexerSkipAction.INSTANCE,         // 0
			new LexerChannelAction(1),        // 1
			new LexerCustomAction(3, 0),      // 2
			new LexerCustomAction(4, 1),      // 3
			new LexerChannelAction(2)         // 4
		};

		// r0: 'a'+
		addPlusRule(atn, modeStart, 0, IntervalSet.of('a'), -1, -1);

		// r1: skip set (e.g. [ \t] or [ \r\n] or [\r] or [\n])
		IntervalSet skipSet = new IntervalSet();
		if (includeSpaceSkip) skipSet.add(' ');
		if (includeLfSkip) skipSet.add('\n');
		if (includeCrSkip) skipSet.add('\r');
		if (skipSet.isNil()) skipSet.add('\f');
		addPlusRule(atn, modeStart, 1, skipSet, 0, -1);

		// r2: hidden channel(1) set ('\t' or ' ')
		IntervalSet hidSet = IntervalSet.of(includeHiddenTab ? '\t' : ' ');
		addPlusRule(atn, modeStart, 2, hidSet, 1, -1);

		// r3: 'x' -> custom action 0
		addSingleCharRule(atn, modeStart, 3, 'x', 2, -1);
		// r4: 'y' -> custom action 1
		addSingleCharRule(atn, modeStart, 4, 'y', 3, -1);
		// r5: 'b'+ (second normal token)
		addPlusRule(atn, modeStart, 5, IntervalSet.of('b'), -1, -1);

		if (includeMultiAct) {
			// r6: 'm' -> channel(1) + custom action 0 (2 actions -> actions.length == 2!)
			addSingleCharRule(atn, modeStart, 6, 'm', 1, 2);
		}

		atn.modeToDFA = new DFA[]{ new DFA(modeStart, 0) };
		return atn;
	}

	private static void addPlusRule(ATN atn, TokensStartState modeStart, int r, IntervalSet set, int act1, int act2) {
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
		if (act1 >= 0) {
			ch.addTransition(new ActionTransition(sp, r, act1, false));
		}
		else {
			ch.addTransition(new EpsilonTransition(sp));
		}
		body.addTransition(new SetTransition(ch, set));
	}

	private static void addSingleCharRule(ATN atn, TokensStartState modeStart, int r, int c, int act1, int act2) {
		RuleStartState st = new RuleStartState();
		st.ruleIndex = r;
		RuleStopState sp = new RuleStopState();
		sp.ruleIndex = r;
		st.stopState = sp;
		BasicState m1 = new BasicState();
		m1.ruleIndex = r;
		atn.addState(st);
		atn.addState(m1);
		atn.addState(sp);
		atn.ruleToStartState[r] = st;
		atn.ruleToStopState[r] = sp;
		modeStart.addTransition(new EpsilonTransition(st));
		st.addTransition(new AtomTransition(m1, c));
		if (act1 >= 0 && act2 >= 0) {
			BasicState m2 = new BasicState();
			m2.ruleIndex = r;
			atn.addState(m2);
			m1.addTransition(new ActionTransition(m2, r, act1, false));
			m2.addTransition(new ActionTransition(sp, r, act2, false));
		}
		else if (act1 >= 0) {
			m1.addTransition(new ActionTransition(sp, r, act1, false));
		}
		else {
			m1.addTransition(new EpsilonTransition(sp));
		}
	}

	private static void warmFlat(ATN atn, String sample) {
		for (int i = 0; i < 6; i++) {
			CommonTokenStream w = new CommonTokenStream(new BatchLexer(atn, CharStreams.fromString(sample), null, null));
			w.fill();
		}
		DFA dfa = atn.modeToDFA[0];
		for (int i = 0; i < 128 && !dfa.ensureFlatLexerReady(256); i++) {
			// promote to flat
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testCodePointTokenBatcherFlatPagesLimitsMutationsAndFallbacks() {
		ATN atn = buildBatchAtn(true, true, false, true, false);
		warmFlat(atn, "a b a\nb\ta ");

		// 1. appendPackedBatch fallback when !(rawInput instanceof CodePointCharStream) or !isDirectPackedTokenEligible (L51)
		CommonTokenStream ctsAis = new CommonTokenStream(new BatchLexer(atn, new ANTLRInputStream("a b"), null, null));
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsAis, 10, (Lexer) ctsAis.tokenSource, ctsAis.fastTokens, false, 0));

		BatchLexer nonDefaultFac = new BatchLexer(atn, CharStreams.fromString("a b"), null, null);
		nonDefaultFac.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsFac = new CommonTokenStream(nonDefaultFac);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsFac, 10, nonDefaultFac, ctsFac.fastTokens, false, 0));

		// 2. appendFlatStringPages & appendFlatBytePages with pos >= limit (empty input -> L238-239 & L292-293)
		CommonTokenStream emptyStrCts = new CommonTokenStream(new BatchLexer(atn, CharStreams.fromString(""), null, null));
		emptyStrCts.fill();
		assertEquals(1, emptyStrCts.size());

		CommonTokenStream emptyByteCts = new CommonTokenStream(new BatchLexer(atn, bytesStream(""), null, null));
		emptyByteCts.fill();
		assertEquals(1, emptyByteCts.size());

		// 3. Flat page loop exiting via totalWritten >= remaining (L250, L305) AND via pos >= limit while totalWritten < remaining
		CommonTokenStream partialStr = new CommonTokenStream(new BatchLexer(atn, CharStreams.fromString("a b a b a b a b"), null, null));
		assertEquals(2, CodePointTokenBatcher.appendPackedBatch(partialStr, 2, (Lexer) partialStr.tokenSource, partialStr.fastTokens, false, 0));
		CommonTokenStream shortStr = new CommonTokenStream(new BatchLexer(atn, CharStreams.fromString("a b"), null, null));
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(shortStr, 100, (Lexer) shortStr.tokenSource, shortStr.fastTokens, false, 0));
		CommonTokenStream partialByte = new CommonTokenStream(new BatchLexer(atn, bytesStream("a b a b a b a b"), null, null));
		assertEquals(2, CodePointTokenBatcher.appendPackedBatch(partialByte, 2, (Lexer) partialByte.tokenSource, partialByte.fastTokens, false, 0));
		CommonTokenStream shortByte = new CommonTokenStream(new BatchLexer(atn, bytesStream("a b"), null, null));
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(shortByte, 100, (Lexer) shortByte.tokenSource, shortByte.fastTokens, false, 0));

		// pos >= (1 << 19) on flat byte[] stream (L296) and crossing 1 << 19 during flat scan (L353)
		char[] bigBuf = new char[(1 << 19) + 4];
		java.util.Arrays.fill(bigBuf, ' ');
		bigBuf[(1 << 19) - 2] = 'a';
		bigBuf[(1 << 19) + 1] = 'b';
		String bigStr = new String(bigBuf);
		CodePointCharStream bigByteIn = bytesStream(bigStr);
		bigByteIn.seek(1 << 19);
		CommonTokenStream ctsBigPosByte = new CommonTokenStream(new BatchLexer(atn, bigByteIn, null, null));
		ctsBigPosByte.fill();
		assertEquals(2, ctsBigPosByte.size());
		CodePointCharStream crossPosStr = CharStreams.fromString(bigStr);
		crossPosStr.seek((1 << 19) - 2);
		CommonTokenStream ctsCrossPos = new CommonTokenStream(new BatchLexer(atn, crossPosStr, null, null));
		ctsCrossPos.fill();
		assertEquals(3, ctsCrossPos.size());

		// keepChannel < -1 in tryAppendFlatStringPages (L203)
		BatchLexer negChLex = new BatchLexer(atn, CharStreams.fromString("a b"), null, null);
		CommonTokenStream ctsNegCh = new CommonTokenStream(negChLex);
		assertTrue(CodePointTokenBatcher.appendPackedBatch(ctsNegCh, 10, negChLex, ctsNegCh.fastTokens, true, -2) >= 1);
		assertTrue(ctsNegCh.fetchedEOF);

		// 4. Flat page line/pos limit guards (L242, L296, L353) + buildFlatKeepBits with custom skip & channel (L191-192)
		BatchLexer highLineStr = new BatchLexer(atn, CharStreams.fromString("a b"), null, null);
		highLineStr._interp.setLine(1 << 14);
		CommonTokenStream ctsHighStr = new CommonTokenStream(highLineStr);
		ctsHighStr.fill();
		assertEquals(3, ctsHighStr.size());

		BatchLexer highLineByte = new BatchLexer(atn, bytesStream("a b"), null, null);
		highLineByte._interp.setLine(1 << 14);
		CommonTokenStream ctsHighByte = new CommonTokenStream(highLineByte);
		ctsHighByte.fill();
		assertEquals(3, ctsHighByte.size());

		// Trigger finishFlatScan L353 (line crosses 1 << 14 during flat scan!)
		BatchLexer crossLine = new BatchLexer(atn, CharStreams.fromString("a\nb a"), null, null);
		crossLine._interp.setLine((1 << 14) - 1);
		CommonTokenStream ctsCrossLine = new CommonTokenStream(crossLine);
		ctsCrossLine.fill();
		assertTrue(ctsCrossLine.size() >= 3);

		// buildFlatKeepBits L191-192: lexer overriding skip() and setChannel(int) on warm flat DFA
		BatchLexer customSkipAndCh = new BatchLexer(atn, CharStreams.fromString("a b\ta"), null, null) {
			@Override public void skip() { super.skip(); }
			@Override public void setChannel(int c) { super.setChannel(c); }
		};
		CommonTokenStream ctsFlatCustom = new CommonTokenStream(customSkipAndCh);
		ctsFlatCustom.fill();
		assertTrue(ctsFlatCustom.size() >= 4);

		// tryAppendFlatStringPages L203 (_hitEOF), keepChannel > 0, and L206 (!isFastStringReady)
		BatchLexer hitEofLex = new BatchLexer(atn, CharStreams.fromString("a"), null, null);
		hitEofLex._hitEOF = true;
		CommonTokenStream ctsHitEof = new CommonTokenStream(hitEofLex);
		assertEquals(1, CodePointTokenBatcher.appendPackedBatch(ctsHitEof, 4, hitEofLex, ctsHitEof.fastTokens, false, 0));

		BatchLexer ch1Lex = new BatchLexer(atn, CharStreams.fromString("\ta\tb"), null, null);
		CommonTokenStream ctsCh1 = new CommonTokenStream(ch1Lex, 1);
		ctsCh1.setDiscardOffChannelTokens(true);
		ctsCh1.fill();
		assertEquals(3, ctsCh1.size()); // two '\t' + EOF

		BatchLexer nonFastInterpLex = new BatchLexer(atn, CharStreams.fromString("a b"), null, null);
		nonFastInterpLex._interp = new LexerATNSimulator(nonFastInterpLex, atn) {
			@Override public int match(CharStream input, int mode) { return super.match(input, mode); }
		};
		CommonTokenStream ctsNonFast = new CommonTokenStream(nonFastInterpLex);
		ctsNonFast.fill();
		assertEquals(3, ctsNonFast.size());

		// 5. canReenableFlat (L185-187): 260 tokens on 16-bit stream (supportsFlatScan == false) and on high-line String stream (line >= 1<<14)
		StringBuilder many = new StringBuilder();
		for (int i = 0; i < 270; i++) {
			many.append("a ");
		}
		CommonTokenStream cts16 = new CommonTokenStream(new BatchLexer(atn, chars16Stream(many.toString()), null, null));
		cts16.fill();
		assertEquals(271, cts16.size());

		BatchLexer highLineMany = new BatchLexer(atn, CharStreams.fromString(many.toString()), null, null);
		highLineMany._interp.setLine(1 << 14);
		CommonTokenStream ctsHighMany = new CommonTokenStream(highLineMany);
		ctsHighMany.fill();
		assertEquals(271, ctsHighMany.size());

		// 6. appendPackedBatch NEEDS_EMIT returning Token.EOF on hidden channel with discardOffChannel=true (L85, L93-95)
		//    + emitMatchedPackedAfterFlat with text != null (L172) on a 260-char token
		StringBuilder longToken = new StringBuilder();
		for (int i = 0; i < 260; i++) longToken.append('a');
		BatchLexer textOverrideLong = new BatchLexer(atn, CharStreams.fromString("x"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setChannel(1);
				lex.setType(Token.EOF);
			}
		}, null);
		CommonTokenStream ctsEofEmit = new CommonTokenStream(textOverrideLong);
		ctsEofEmit.setDiscardOffChannelTokens(true);
		ctsEofEmit.fill();
		assertEquals(1, ctsEofEmit.size());
		assertEquals(Token.EOF, ctsEofEmit.get(0).getType());

		// Long >= 256-char token with _text override (L172 text != null): 1-rule ATN 'a'+ -> custom action 0
		ATN actLongAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState ms = new TokensStartState();
		actLongAtn.addState(ms);
		actLongAtn.modeToStartState.add(ms);
		actLongAtn.ruleToStartState = new RuleStartState[1];
		actLongAtn.ruleToStopState = new RuleStopState[1];
		actLongAtn.ruleToTokenType = new int[]{ 1 };
		actLongAtn.lexerActions = new LexerAction[]{ new LexerCustomAction(0, 0) };
		addPlusRule(actLongAtn, ms, 0, IntervalSet.of('a'), 0, -1);
		actLongAtn.modeToDFA = new DFA[]{ new DFA(ms, 0) };
		BatchLexer longActLex = new BatchLexer(actLongAtn, bytesStream(longToken.toString()), new BatchAction() {
			@Override public void run(BatchLexer lex, int actionIndex) { lex.setText("override-long"); }
		}, null);
		CommonTokenStream ctsLongAct = new CommonTokenStream(longActLex);
		ctsLongAct.fill();
		assertEquals("override-long", ctsLongAct.get(0).getText());

		// 7. isBatchStateMutated (_interp replaced, L374), finishBatchFallback (rem == 0, L386),
		//    handleBatchNonEmit (L423-424: slow token + state mutated ineligible AND eligible)
		BatchLexer interpSwapLex = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex._interp = new LexerATNSimulator(lex, atn);
			}
		}, null);
		CommonTokenStream ctsInterpSwap = new CommonTokenStream(interpSwapLex);
		ctsInterpSwap.fill();
		assertEquals(3, ctsInterpSwap.size());

		// finishBatchFallback with rem == 0 (n == 1, token 1 mutates factory)
		BatchLexer rem0Lex = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override public void run(BatchLexer lex, int actionIndex) { lex.setTokenFactory(new CommonTokenFactory(true)); }
		}, null);
		CommonTokenStream ctsRem0 = new CommonTokenStream(rem0Lex);
		assertEquals(1, CodePointTokenBatcher.appendPackedBatch(ctsRem0, 1, rem0Lex, ctsRem0.fastTokens, false, 0));

		// handleBatchNonEmit L423-424: action sets custom _token (slow path!) AND mutates _factory (ineligible) vs _input (eligible)
		BatchLexer slowIneligLex = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setToken(new CommonToken(4, "slow-x"));
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		}, null);
		CommonTokenStream ctsSlowInelig = new CommonTokenStream(slowIneligLex);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsSlowInelig, 10, slowIneligLex, ctsSlowInelig.fastTokens, false, 0));

		BatchLexer slowEligLex = new BatchLexer(atn, bytesStream("x"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setToken(new CommonToken(4, "slow-x2"));
				lex.setInputStream(bytesStream("a"));
			}
		}, null);
		CommonTokenStream ctsSlowElig = new CommonTokenStream(slowEligLex);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsSlowElig, 10, slowEligLex, ctsSlowElig.fastTokens, false, 0));
	}

	@Test
	public void testCodePointTokenBatcherNextTokenAndFrontierSlowPaths() {
		ATN atn = buildBatchAtn(false, false, false, true, false);

		// 1. appendPackedNextToken L458-460 (discardOffChannel=true, hidden token with: no mutation, _input mutated, _interp mutated, _factory mutated)
		//    a) no mutation -> L459 false -> continue to 'a'
		BatchLexer hidNoMut = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override public void run(BatchLexer lex, int actionIndex) { lex.setChannel(1); }
		}, null);
		TokenList sink1 = new TokenList();
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(hidNoMut, sink1, true, 0));

		//    b) _input mutated on discarded off-channel token -> L459 true1 -> L460
		BatchLexer hidSwapIn = new BatchLexer(atn, bytesStream("x"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setChannel(1);
				lex._input = bytesStream("a");
			}
		}, null);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(hidSwapIn, new TokenList(), true, 0));

		//    c) _interp mutated on discarded off-channel token -> L459 true2 -> L460
		BatchLexer hidSwapInterp = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setChannel(1);
				lex._interp = new LexerATNSimulator(lex, atn);
			}
		}, null);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(hidSwapInterp, new TokenList(), true, 0));

		//    d) _factory mutated on discarded off-channel token -> L459 true3 -> L460
		BatchLexer hidSwapFac = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				lex.setChannel(1);
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		}, null);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(hidSwapFac, new TokenList(), true, 0));

		// 2. appendPackedNextToken L477/L480 & handlePackedSlowToken L494:
		//    discardOffChannel=true, slow token (custom _token) on hidden channel with: no mutation (loops -> L477 false, L480),
		//    _input mutated, _interp mutated, _factory mutated!
		BatchLexer slowHidNoMut = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				CommonToken h = new CommonToken(4, "hx");
				h.setChannel(1);
				lex.setToken(h);
			}
		}, null);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(slowHidNoMut, new TokenList(), true, 0));

		BatchLexer slowHidSwapInterp = new BatchLexer(atn, bytesStream("xa"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				CommonToken h = new CommonToken(4, "hx");
				h.setChannel(1);
				lex.setToken(h);
				lex._interp = new LexerATNSimulator(lex, atn);
			}
		}, null);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(slowHidSwapInterp, new TokenList(), true, 0));

		// 3. nextOnChannelFrontier L527 (rawInput == null -> throws in nextTokenSlow)
		BatchLexer nullInLex = new BatchLexer(atn, null, null, null);
		try {
			CodePointTokenBatcher.nextOnChannelFrontier(nullInLex, new TokenList(), 0, false);
			fail("expected IllegalStateException for null input stream");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("non-null"));
		}

		// 4. finishOnChannelFrontier L625: slow token (custom _token) on hidden channel (!discardOff) -> appends & continues,
		//    followed by slow token with type == Token.EOF on hidden channel -> returns!
		BatchLexer frontierSlow = new BatchLexer(atn, bytesStream("xy"), new BatchAction() {
			@Override
			public void run(BatchLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					CommonToken h = new CommonToken(4, "hx");
					h.setChannel(1);
					lex.setToken(h);
				}
				else {
					CommonToken heof = new CommonToken(Token.EOF, "<EOF>");
					heof.setChannel(1);
					lex.setToken(heof);
				}
			}
		}, null);
		TokenList fSink = new TokenList();
		Token fRes = CodePointTokenBatcher.nextOnChannelFrontier(frontierSlow, fSink, 0, false);
		assertEquals(Token.EOF, fRes.getType());
		assertEquals(2, fSink.size());
	}

	@Test
	public void testCodePointFrontierScannerAllLeadingSkipColdEdgeAndDiscardBranches() {
		// 1. scanAsciiToken early guards (L112-114) & nextStringToken discardOffChannel true/false (L70)
		ATN spTabAtn = buildBatchAtn(true, false, false, true, true);
		// Warm spTabAtn (skip ' ', hidden '\t', multi-act 'm')
		BatchLexer warmLex = new BatchLexer(spTabAtn, CharStreams.fromString(" a\tb m x y"), null, null);
		while (warmLex.nextToken().getType() != Token.EOF) {}
		DFAState ds0 = spTabAtn.modeToDFA[0].s0.get();
		assertNotNull(ds0);

		CodePointCharStream.CodePointStringCharStream strIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(" a b");
		// L70 both discardOffChannel=true and false
		BatchLexer nstLex = new BatchLexer(spTabAtn, strIn, null, null);
		assertEquals(1, CodePointFrontierScanner.nextStringToken(nstLex, strIn, 0, true, 0).getType());
		assertEquals(6, CodePointFrontierScanner.nextStringToken(nstLex, strIn, 0, false, 1).getType());

		// L112-114: !isFastStringReady, ds0.isAcceptState(), !ds0.isStaticLexerStart() using fresh non-EOF lexer & stream
		CodePointCharStream.CodePointStringCharStream freshStrIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("a b");
		BatchLexer freshGuardLex = new BatchLexer(spTabAtn, freshStrIn, null, null);
		BatchLexer slowInterpLex = new BatchLexer(spTabAtn, freshStrIn, null, null);
		slowInterpLex._interp = new LexerATNSimulator(slowInterpLex, spTabAtn) {
			@Override public int match(CharStream input, int mode) { return super.match(input, mode); }
		};
		assertNull(CodePointFrontierScanner.scanAsciiToken(slowInterpLex, freshStrIn, ds0, -1, true));

		DFAState acceptDs0 = new DFAState(spTabAtn.modeToDFA[0], new ATNConfigSet());
		acceptDs0.setAcceptState(new AcceptStateInfo(1));
		acceptDs0.markStaticLexerStart();
		assertNull(CodePointFrontierScanner.scanAsciiToken(freshGuardLex, freshStrIn, acceptDs0, -1, true));

		DFAState nonStaticDs0 = new DFAState(spTabAtn.modeToDFA[0], new ATNConfigSet());
		assertNull(CodePointFrontierScanner.scanAsciiToken(freshGuardLex, freshStrIn, nonStaticDs0, -1, true));

		// L131 (spaceTabSkipOnly with '\n' and with !isDefaultSkipEligible)
		ATN pureSpTabAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState ms2 = new TokensStartState();
		pureSpTabAtn.addState(ms2);
		pureSpTabAtn.modeToStartState.add(ms2);
		pureSpTabAtn.ruleToStartState = new RuleStartState[2];
		pureSpTabAtn.ruleToStopState = new RuleStopState[2];
		pureSpTabAtn.ruleToTokenType = new int[]{ 1, 2 };
		pureSpTabAtn.lexerActions = new LexerAction[]{ LexerSkipAction.INSTANCE };
		addPlusRule(pureSpTabAtn, ms2, 0, IntervalSet.of('a'), -1, -1);
		IntervalSet spTab = new IntervalSet();
		spTab.add(' ');
		spTab.add('\t');
		addPlusRule(pureSpTabAtn, ms2, 1, spTab, 0, -1);
		pureSpTabAtn.modeToDFA = new DFA[]{ new DFA(ms2, 0) };
		BatchLexer wSt = new BatchLexer(pureSpTabAtn, CharStreams.fromString(" \ta"), null, null);
		while (wSt.nextToken().getType() != Token.EOF) {}
		DFAState stDs0 = pureSpTabAtn.modeToDFA[0].s0.get();
		assertTrue(stDs0.hasFastSkipSpaceTabOnly());

		// Non-space/tab <= ' ' ('\n') and !isDefaultSkipEligible (override skip) -> L131!
		CodePointCharStream.CodePointStringCharStream sNl =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\na");
		BatchLexer stBase = new BatchLexer(pureSpTabAtn, sNl, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(stBase, sNl, stDs0, -1, true));
		CodePointCharStream.CodePointStringCharStream sSp =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(" a");
		BatchLexer stNoSkip = new BatchLexer(pureSpTabAtn, sSp, null, null) {
			@Override public void skip() { super.skip(); }
		};
		assertNull(CodePointFrontierScanner.scanAsciiToken(stNoSkip, sSp, stDs0, -1, true));

		// 2. Extended skip (L146, L150-151, L189, L442, L456, L470, L475, L481, L486, L504-506):
		//    ATN with skip=[ \n] and hidden(ch=1)=[\t] and multi-act 'm' and custom-act 'x'
		ATN extAtn = buildBatchAtn(true, true, false, true, true);
		BatchLexer wExt = new BatchLexer(extAtn, CharStreams.fromString(" \na\tb m x"), null, null);
		while (wExt.nextToken().getType() != Token.EOF) {}
		DFAState extDs0 = extAtn.modeToDFA[0].s0.get();
		assertTrue(extDs0.hasFastSkipAny());

		// L146 & L470: !isDefaultSkipEligible on hasFastSkipAny
		CodePointCharStream.CodePointStringCharStream extIn1 =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(" a");
		BatchLexer extNoSkip = new BatchLexer(extAtn, extIn1, null, null) {
			@Override public void skip() { super.skip(); }
		};
		assertNull(CodePointFrontierScanner.scanAsciiToken(extNoSkip, extIn1, extDs0, 0, true));

		// L150-151 & L189 & L504-506: single space peel & extended skip / non-discardable action edge cases
		// Inputs expected to bail out (return null): trailing space at EOF, non-ASCII after space/newline, '\r', trailing hidden, multi-action 'm', custom-action 'x'
		String[] bailInputs = { " ", " \u00E9", " \r", " \n\u00E9", " \t", "ma", "xa" };
		for (String inp : bailInputs) {
			CodePointCharStream.CodePointStringCharStream ci =
				(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(inp);
			BatchLexer bl = new BatchLexer(extAtn, ci, null, null);
			assertNull("Expected scanAsciiToken bailout for input: " + inp,
				CodePointFrontierScanner.scanAsciiToken(bl, ci, extDs0, 0, true));
		}
		// Input starting on hidden '\t' followed by 'a' with keepChannel=0 discards '\t' via hiddenLo (L486) and scans 'a' (type 1)
		CodePointCharStream.CodePointStringCharStream tabGoodIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\ta");
		BatchLexer tabGoodLex = new BatchLexer(extAtn, tabGoodIn, null, null);
		CommonToken tabGoodTok = CodePointFrontierScanner.scanAsciiToken(tabGoodLex, tabGoodIn, extDs0, 0, true);
		assertNotNull(tabGoodTok);
		assertEquals(1, tabGoodTok.getType());
		assertEquals("a", tabGoodTok.getText());
		assertEquals(1, tabGoodTok.getStartIndex());
		assertEquals(2, tabGoodIn.index());

		// keepChannel == 1 == hCh -> hits L481 (hCh == keepChannel) AND L506 (channel == keepChannel)
		CodePointCharStream.CodePointStringCharStream tabIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\ta");
		BatchLexer tabLex = new BatchLexer(extAtn, tabIn, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(tabLex, tabIn, extDs0, 1, true));
		// Input starting on '\f' (neither skipLo nor hiddenLo -> L475 false, L486 false!)
		CodePointCharStream.CodePointStringCharStream ffIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\fa");
		BatchLexer ffLex = new BatchLexer(extAtn, ffIn, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(ffLex, ffIn, extDs0, 0, true));

		// 16385 newlines -> lineDelta >= (1 << 14) at L456!
		StringBuilder manyNl = new StringBuilder(16390);
		for (int i = 0; i < 16385; i++) manyNl.append('\n');
		manyNl.append('a');
		CodePointCharStream.CodePointStringCharStream nlIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(manyNl.toString());
		BatchLexer nlLex = new BatchLexer(extAtn, nlIn, null, null);
		CommonToken nlTok = CodePointFrontierScanner.scanAsciiToken(nlLex, nlIn, extDs0, 0, true);
		assertNotNull(nlTok);
		assertEquals(1, nlTok.getType());
		assertEquals(16386, nlTok.getLine());

		// L442 crlf with '\r' in maskLo and '\n' NOT in maskLo -> '\r' skipped, stops at unmatched '\n' -> returns null
		ATN crOnlySkipAtn = buildBatchAtn(false, false, true, true, false);
		BatchLexer wCr = new BatchLexer(crOnlySkipAtn, CharStreams.fromString("\ra\tb"), null, null);
		while (wCr.nextToken().getType() != Token.EOF) {}
		DFAState crDs0 = crOnlySkipAtn.modeToDFA[0].s0.get();
		CodePointCharStream.CodePointStringCharStream crlfIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\r\na");
		BatchLexer crlfLex = new BatchLexer(crOnlySkipAtn, crlfIn, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(crlfLex, crlfIn, crDs0, 0, true));
		assertEquals(0, crlfIn.index());

		// L327 acceptIndex == limit on discardable skip/hidden token ("m" or "\t" at EOF)
		CodePointCharStream.CodePointStringCharStream eofHidIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("\t");
		BatchLexer eofHidLex = new BatchLexer(extAtn, eofHidIn, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(eofHidLex, eofHidIn, extDs0, 0, true));

		// 3. L260/L268 (t == EOF inside DFA loop) & L365-366 (stale ds0 in resolveColdEdge)
		ATN eofEdgeAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState msEof = new TokensStartState();
		eofEdgeAtn.addState(msEof);
		eofEdgeAtn.modeToStartState.add(msEof);
		eofEdgeAtn.ruleToStartState = new RuleStartState[1];
		eofEdgeAtn.ruleToStopState = new RuleStopState[1];
		eofEdgeAtn.ruleToTokenType = new int[]{ 1 };
		eofEdgeAtn.lexerActions = new LexerAction[0];
		RuleStartState sE = new RuleStartState();
		sE.ruleIndex = 0;
		RuleStopState pE = new RuleStopState();
		pE.ruleIndex = 0;
		sE.stopState = pE;
		BasicState mE1 = new BasicState();
		mE1.ruleIndex = 0;
		BasicState mE2 = new BasicState();
		mE2.ruleIndex = 0;
		eofEdgeAtn.addState(sE);
		eofEdgeAtn.addState(mE1);
		eofEdgeAtn.addState(mE2);
		eofEdgeAtn.addState(pE);
		eofEdgeAtn.ruleToStartState[0] = sE;
		eofEdgeAtn.ruleToStopState[0] = pE;
		msEof.addTransition(new EpsilonTransition(sE));
		sE.addTransition(new AtomTransition(mE1, 'e'));
		mE1.addTransition(new AtomTransition(mE2, IntStream.EOF));
		mE2.addTransition(new AtomTransition(pE, 'z'));
		eofEdgeAtn.modeToDFA = new DFA[]{ new DFA(msEof, 0) };
		BatchLexer wEofEdge = new BatchLexer(eofEdgeAtn, CharStreams.fromString("e"), null, null);
		wEofEdge.removeErrorListeners();
		wEofEdge.nextToken(); // builds ds0 and edge 'e' -> mE1 and EOF -> mE2!
		DFAState eofDs0 = eofEdgeAtn.modeToDFA[0].s0.get();
		CodePointCharStream.CodePointStringCharStream eOnly =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("e");
		BatchLexer eofScanLex = new BatchLexer(eofEdgeAtn, eOnly, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(eofScanLex, eOnly, eofDs0, -1, true)); // hits L260/L268!

		// Stale ds0 in resolveColdEdge (L365-366): clear DFA so modeToDFA[0].s0.get() != staleDs0!
		DFAState staleDs0 = new DFAState(extAtn.modeToDFA[0], new ATNConfigSet());
		staleDs0.markStaticLexerStart();
		CodePointCharStream.CodePointStringCharStream staleIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("a");
		BatchLexer staleLex = new BatchLexer(extAtn, staleIn, null, null);
		assertNull(CodePointFrontierScanner.scanAsciiToken(staleLex, staleIn, staleDs0, -1, true));

		// 4. resolveColdEdge L295-296, L385 (all side-effect bailouts!), L397 (recog._input != input):
		//    ATN with rule 'a' {pred}? 'b' so resolving cold edge 'b' from state after 'a' invokes sempred!
		for (int kind = 0; kind < 8; kind++) {
			final int mutKind = kind;
			ATN predAtn = new ATN(ATNType.LEXER, 1);
			TokensStartState msP = new TokensStartState();
			predAtn.addState(msP);
			predAtn.modeToStartState.add(msP);
			predAtn.ruleToStartState = new RuleStartState[1];
			predAtn.ruleToStopState = new RuleStopState[1];
			predAtn.ruleToTokenType = new int[]{ 1 };
			predAtn.lexerActions = new LexerAction[0];
			RuleStartState sP = new RuleStartState();
			sP.ruleIndex = 0;
			RuleStopState eP = new RuleStopState();
			eP.ruleIndex = 0;
			sP.stopState = eP;
			BasicState mP1 = new BasicState();
			mP1.ruleIndex = 0;
			BasicState mP2 = new BasicState();
			mP2.ruleIndex = 0;
			predAtn.addState(sP);
			predAtn.addState(mP1);
			predAtn.addState(mP2);
			predAtn.addState(eP);
			predAtn.ruleToStartState[0] = sP;
			predAtn.ruleToStopState[0] = eP;
			msP.addTransition(new EpsilonTransition(sP));
			sP.addTransition(new AtomTransition(mP1, 'a'));
			mP1.addTransition(new PredicateTransition(mP2, 0, 0, false));
			mP2.addTransition(new AtomTransition(eP, 'b'));
			predAtn.modeToDFA = new DFA[]{ new DFA(msP, 0) };

			// Build ds0 only (do not resolve 'b' yet) by resolving ds0 via 'z' miss
			BatchLexer initPred = new BatchLexer(predAtn, CharStreams.fromString("z"), null, null);
			initPred.removeErrorListeners();
			initPred.nextToken();
			DFAState predDs0 = predAtn.modeToDFA[0].s0.get();
			assertNotNull(predDs0);

			CodePointCharStream.CodePointStringCharStream predIn =
				(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("ab");
			BatchLexer predLex = new BatchLexer(predAtn, predIn, null, new PredFn() {
				@Override
				public boolean test(BatchLexer lex, int predIndex) {
					switch (mutKind) {
					case 0: lex._input = CharStreams.fromString("other"); break; // recog._input != input (L386 & L397!)
					case 1: lex._mode = 1; break;                                // recog._mode != mode
					case 2: lex._token = new CommonToken(1, "t"); break;         // recog._token != null
					case 3: lex._text = "dirty"; break;                          // recog._text != null
					case 4: lex._type = 9; break;                                // recog._type != INVALID_TYPE
					case 5: lex._channel = 2; break;                             // recog._channel != DEFAULT_CHANNEL
					case 6: lex._hitEOF = true; break;                           // recog._hitEOF
					case 7: predIn.position++; break;                            // input.position != pos
					}
					return true;
				}
			});
			CommonToken res = CodePointFrontierScanner.scanAsciiToken(predLex, predIn, predDs0, -1, true);
			if (mutKind < 7) {
				assertNull("Expected bailout for mutKind=" + mutKind, res);
			}
			else {
				assertNotNull(res);
				assertEquals(1, res.getType());
			}
		}

		// Specifically hit L295-296 (resolveColdEdge returns null INSIDE the DFA loop after step 1!):
		ATN loopPredAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState msLP = new TokensStartState();
		loopPredAtn.addState(msLP);
		loopPredAtn.modeToStartState.add(msLP);
		loopPredAtn.ruleToStartState = new RuleStartState[1];
		loopPredAtn.ruleToStopState = new RuleStopState[1];
		loopPredAtn.ruleToTokenType = new int[]{ 1 };
		loopPredAtn.lexerActions = new LexerAction[0];
		RuleStartState sLP = new RuleStartState();
		sLP.ruleIndex = 0;
		RuleStopState eLP = new RuleStopState();
		eLP.ruleIndex = 0;
		sLP.stopState = eLP;
		BasicState mLP1 = new BasicState();
		mLP1.ruleIndex = 0;
		BasicState mLP2 = new BasicState();
		mLP2.ruleIndex = 0;
		BasicState mLP3 = new BasicState();
		mLP3.ruleIndex = 0;
		loopPredAtn.addState(sLP);
		loopPredAtn.addState(mLP1);
		loopPredAtn.addState(mLP2);
		loopPredAtn.addState(mLP3);
		loopPredAtn.addState(eLP);
		loopPredAtn.ruleToStartState[0] = sLP;
		loopPredAtn.ruleToStopState[0] = eLP;
		msLP.addTransition(new EpsilonTransition(sLP));
		sLP.addTransition(new AtomTransition(mLP1, 'a'));
		mLP1.addTransition(new AtomTransition(mLP2, 'b'));
		mLP2.addTransition(new PredicateTransition(mLP3, 0, 0, false));
		mLP3.addTransition(new AtomTransition(eLP, 'c'));
		loopPredAtn.modeToDFA = new DFA[]{ new DFA(msLP, 0) };

		BatchLexer initLP = new BatchLexer(loopPredAtn, CharStreams.fromString("az"), null, null);
		initLP.removeErrorListeners();
		initLP.nextToken(); // resolves ds0 and 'a' edge only!
		DFAState lpDs0 = loopPredAtn.modeToDFA[0].s0.get();
		CodePointCharStream.CodePointStringCharStream lpIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("abc");
		BatchLexer lpLex = new BatchLexer(loopPredAtn, lpIn, null, new PredFn() {
			@Override
			public boolean test(BatchLexer lex, int predIndex) {
				lex._text = "mutated-in-loop";
				return true;
			}
		});
		assertNull(CodePointFrontierScanner.scanAsciiToken(lpLex, lpIn, lpDs0, -1, true)); // hits L295-296!
	}
}
