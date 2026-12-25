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
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link Lexer}, {@link CodePointLexerRunner},
 * {@link LexerDiagnostics}, and {@link LexerNoViableAltException}.
 */
public class TestCovIter1RuntimeCoreLexerRunner {

	private static CodePointCharStream bytesStream(String ascii) {
		byte[] bytes = ascii.getBytes(StandardCharsets.ISO_8859_1);
		return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)), "bytes");
	}

	private interface ActionFn {
		void run(FlexLexer lex, int actionIndex);
	}

	/**
	 * Rules:
	 *   r0 (type 1): 'a'
	 *   r1 (type 2): 's' -> skip
	 *   r2 (type 3): 'm' -> more
	 *   r3 (type 4): 'x' -> custom action 0
	 *   r4 (type 5): 'y' -> custom action 1
	 *   r5 (type 6): ' ' -> channel(1)
	 *   r6 (type 7): 'e' EOF 'z' (EOF transition into non-accept state!)
	 */
	private static ATN buildFlexAtn() {
		ATN atn = new ATN(ATNType.LEXER, 7);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		atn.ruleToStartState = new RuleStartState[7];
		atn.ruleToStopState = new RuleStopState[7];
		atn.ruleToTokenType = new int[]{ 1, 2, 3, 4, 5, 6, 7 };
		atn.lexerActions = new LexerAction[]{
			LexerSkipAction.INSTANCE,
			LexerMoreAction.INSTANCE,
			new LexerCustomAction(3, 0),
			new LexerCustomAction(4, 1),
			new LexerChannelAction(Lexer.HIDDEN)
		};

		char[] chars = { 'a', 's', 'm', 'x', 'y', ' ' };
		int[] actIdx = { -1, 0, 1, 2, 3, 4 };
		for (int r = 0; r < 6; r++) {
			RuleStartState st = new RuleStartState();
			st.ruleIndex = r;
			RuleStopState sp = new RuleStopState();
			sp.ruleIndex = r;
			st.stopState = sp;
			BasicState mid = new BasicState();
			mid.ruleIndex = r;
			atn.addState(st);
			atn.addState(mid);
			atn.addState(sp);
			atn.ruleToStartState[r] = st;
			atn.ruleToStopState[r] = sp;
			modeStart.addTransition(new EpsilonTransition(st));
			st.addTransition(new AtomTransition(mid, chars[r]));
			if (actIdx[r] >= 0) {
				mid.addTransition(new ActionTransition(sp, r, actIdx[r], false));
			}
			else {
				mid.addTransition(new EpsilonTransition(sp));
			}
		}

		// Rule 6: 'e' followed by EOF transition to non-accepting BasicState then 'z'
		RuleStartState st6 = new RuleStartState();
		st6.ruleIndex = 6;
		RuleStopState sp6 = new RuleStopState();
		sp6.ruleIndex = 6;
		st6.stopState = sp6;
		BasicState m6a = new BasicState();
		m6a.ruleIndex = 6;
		BasicState m6b = new BasicState();
		m6b.ruleIndex = 6;
		atn.addState(st6);
		atn.addState(m6a);
		atn.addState(m6b);
		atn.addState(sp6);
		atn.ruleToStartState[6] = st6;
		atn.ruleToStopState[6] = sp6;
		modeStart.addTransition(new EpsilonTransition(st6));
		st6.addTransition(new AtomTransition(m6a, 'e'));
		m6a.addTransition(new AtomTransition(m6b, IntStream.EOF));
		m6b.addTransition(new AtomTransition(sp6, 'z'));

		atn.modeToDFA = new DFA[]{ new DFA(modeStart, 0) };
		return atn;
	}

	private static class FlexLexer extends Lexer {
		private final ATN atn;
		private final ActionFn fn;
		private String[] modeNamesOverride;

		FlexLexer(ATN atn, CharStream input, ActionFn fn) {
			super(input);
			this.atn = atn;
			this.fn = fn;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[]{ "A", "S", "M", "X", "Y", "WS", "E" }; }
		@Override public String getGrammarFileName() { return "Flex.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public String[] getModeNames() {
			return modeNamesOverride != null ? modeNamesOverride : super.getModeNames();
		}

		@Override
		public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
			if (fn != null) {
				fn.run(this, actionIndex);
			}
		}
	}

	/**
	 * Builds a lexer ATN with space/tab-only skip OR self-loop rules supporting
	 * only '\r' (not '\n') or only '\n' (not '\r').
	 */
	private static ATN buildLineSelfLoopAtn(boolean includeCr, boolean includeLf, boolean spaceTabSkipOnly) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[]{ 1, 2 };
		atn.lexerActions = new LexerAction[]{
			spaceTabSkipOnly ? LexerSkipAction.INSTANCE : new LexerChannelAction(Lexer.HIDDEN)
		};

		// Rule 0: 'a' [a (\r)? (\n)?]* using clean BasicState + Loop states (no mixed epsilon/non-epsilon)
		RuleStartState s0 = new RuleStartState();
		s0.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState();
		e0.ruleIndex = 0;
		s0.stopState = e0;
		BasicState choice = new BasicState();
		choice.ruleIndex = 0;
		BasicState body = new BasicState();
		body.ruleIndex = 0;
		atn.addState(s0);
		atn.addState(choice);
		atn.addState(body);
		atn.addState(e0);
		atn.ruleToStartState[0] = s0;
		atn.ruleToStopState[0] = e0;
		modeStart.addTransition(new EpsilonTransition(s0));
		s0.addTransition(new AtomTransition(choice, 'a'));
		IntervalSet loopSet = IntervalSet.of('a');
		if (includeCr) loopSet.add('\r');
		if (includeLf) loopSet.add('\n');
		choice.addTransition(new EpsilonTransition(body));
		choice.addTransition(new EpsilonTransition(e0));
		body.addTransition(new SetTransition(choice, loopSet));

		// Rule 1: [ \t]+ -> skip (or channel(1))
		RuleStartState s1 = new RuleStartState();
		s1.ruleIndex = 1;
		RuleStopState e1 = new RuleStopState();
		e1.ruleIndex = 1;
		s1.stopState = e1;
		BasicState wsChoice = new BasicState();
		wsChoice.ruleIndex = 1;
		BasicState wsBody = new BasicState();
		wsBody.ruleIndex = 1;
		atn.addState(s1);
		atn.addState(wsChoice);
		atn.addState(wsBody);
		atn.addState(e1);
		atn.ruleToStartState[1] = s1;
		atn.ruleToStopState[1] = e1;
		modeStart.addTransition(new EpsilonTransition(s1));
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		s1.addTransition(new SetTransition(wsChoice, wsSet));
		wsChoice.addTransition(new EpsilonTransition(wsBody));
		wsChoice.addTransition(new ActionTransition(e1, 1, 0, false));
		wsBody.addTransition(new SetTransition(wsChoice, wsSet));

		atn.modeToDFA = new DFA[]{ new DFA(modeStart, 0) };
		return atn;
	}

	@Test
	public void testLexerEligibilityHiddenSkipGuardsValidationAndRecover() {
		ATN atn = buildFlexAtn();
		FlexLexer base = new FlexLexer(atn, CharStreams.fromString(" a"), null);
		assertTrue(base.isFastHiddenChannelEligible());
		assertTrue(base.isDirectPackedRuntimeReady());
		// Custom TokenFactory makes isFastHiddenChannelEligible() == false (L102)
		base.setTokenFactory(new CommonTokenFactory(true));
		assertFalse(base.isFastHiddenChannelEligible());
		base.setTokenFactory(CommonTokenFactory.DEFAULT);

		// Subclass overriding setChannel -> FLAG_DEFAULT_CHANNEL unset (L102, L181)
		FlexLexer customCh = new FlexLexer(atn, CharStreams.fromString(" a"), null) {
			@Override public void setChannel(int channel) { super.setChannel(channel); }
		};
		assertFalse(customCh.isFastHiddenChannelEligible());

		// Subclass overriding emit -> FLAG_DEFAULT_PACKED unset (L102)
		FlexLexer customEmit = new FlexLexer(atn, CharStreams.fromString(" a"), null) {
			@Override public Token emit() { return super.emit(); }
		};
		assertFalse(customEmit.isFastHiddenChannelEligible());

		// _interp == null and non-fastDFA _interp in isDirectPackedRuntimeReady (L125)
		FlexLexer noInterp = new FlexLexer(atn, CharStreams.fromString("a"), null);
		noInterp._interp = null;
		assertFalse(noInterp.isDirectPackedRuntimeReady());
		noInterp._interp = new LexerATNSimulator(noInterp, atn) {
			@Override public int match(CharStream input, int mode) { return super.match(input, mode); }
		};
		assertFalse(noInterp.isDirectPackedRuntimeReady());

		// tryFastHiddenSkipAdvance: systematically exercise all guards (L178-192)
		DFAState staticDs0 = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		staticDs0.markStaticLexerStart();
		DFAState nonStaticDs0 = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		DFAState acceptNormal = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		acceptNormal.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(6));
		DFAState acceptEof = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		acceptEof.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(Token.EOF));

		LexerActionExecutor skipExec = new LexerActionExecutor(new LexerAction[]{ LexerSkipAction.INSTANCE });
		LexerActionExecutor hidExec = new LexerActionExecutor(new LexerAction[]{ new LexerChannelAction(1) });

		base._type = Token.INVALID_TYPE;
		base._token = null;
		base._channel = Token.DEFAULT_CHANNEL;
		base._text = null;
		base._hitEOF = false;
		base._tokenStartCharIndex = 0;

		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, skipExec, 0, 0, 1, 2, 1, 1)); // singleCh < 0
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 1, 0, 1, 2, 1, 1));  // singleCh == keepChannel
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptEof, hidExec, 0, 0, 1, 2, 1, 1));     // prediction == EOF
		assertFalse(customCh.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1)); // !isDefaultChannelEligible
		assertFalse(customEmit.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1)); // !isDirectPackedTokenEligible
		assertFalse(base.tryFastHiddenSkipAdvance(nonStaticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1)); // !isStaticLexerStart
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 1, 1, 2, 1, 1));    // acceptIndex <= startIndex
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 2, 2, 1, 1));    // acceptIndex >= limit
		base._hitEOF = true;
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._hitEOF = false;
		base._type = 5;
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._type = Token.INVALID_TYPE;
		base._token = new CommonToken(1, "t");
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._token = null;
		base._channel = 2;
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._channel = Token.DEFAULT_CHANNEL;
		base._text = "dirty";
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._text = null;
		base._tokenStartCharIndex = 9;
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));
		base._tokenStartCharIndex = 0;
		assertTrue(base.tryFastHiddenSkipAdvance(staticDs0, acceptNormal, hidExec, 0, 0, 1, 2, 1, 1));

		// validateInputStream with SMP transitions (L610-613)
		ATN smpAtn = new ATN(ATNType.LEXER, 1);
		smpAtn.setHasUnicodeSMPTransitions(true);
		assertTrue(smpAtn.hasUnicodeSMPTransitions());

		// 1. CodePointCharStream supports Unicode code points -> passes (L613)
		base.validateInputStream(smpAtn, CharStreams.fromString("ok"));
		// 2. Plain CharStream (not UnicodeCharStream) -> throws (L610 true1)
		CharStream plainCs = new CharStream() {
			@Override public String getText(Interval interval) { return ""; }
			@Override public void consume() { }
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return 0; }
			@Override public void seek(int index) { }
			@Override public int size() { return 0; }
			@Override public String getSourceName() { return "plain"; }
		};
		try { base.validateInputStream(smpAtn, plainCs); fail(); } catch (UnsupportedOperationException expected) {}
		// 3. UnicodeCharStream returning false -> throws (L610 true2)
		@SuppressWarnings("deprecation")
		CharStream legacyCs = new ANTLRInputStream("ok");
		try { base.validateInputStream(smpAtn, legacyCs); fail(); } catch (UnsupportedOperationException expected) {}

		// recover(RecognitionException) at EOF does not consume (L840 false)
		FlexLexer atEof = new FlexLexer(atn, CharStreams.fromString(""), null);
		atEof.recover(new RecognitionException((Recognizer<Token, ?>) null, atEof._input, null));
		assertEquals(0, atEof._input.index());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testLexerFinishCodePointSlowSwapsExceptionsAndMorePaths() {
		ATN atn = buildFlexAtn();

		// 1. Action sets custom _token on cold DFA (ds0 == null -> finalizePrepared L141) AND warm DFA (L95),
		//    and at EOF sets _hitEOF = true (L338-349)!
		FlexLexer tokLex = new FlexLexer(atn, CharStreams.fromString("xx"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				lex.setToken(new CommonToken(4, "custom"));
			}
		});
		Token t1 = tokLex.nextToken(); // cold ds0 == null, position < size (L338 false, L344-348)
		assertEquals("custom", t1.getText());
		Token t2 = tokLex.nextToken(); // warm ds0 != null, position >= size -> sets _hitEOF (L338-339, L344-348)
		assertEquals("custom", t2.getText());
		assertEquals(Token.EOF, tokLex.nextToken().getType());

		// 2. Direct finishCodePointSlowForPacked with _type == INVALID_TYPE and _token == null -> hits L341-342 & L345-346!
		CodePointCharStream rawCs = CharStreams.fromString("aa");
		FlexLexer directSlow = new FlexLexer(atn, rawCs, null);
		directSlow._type = Token.INVALID_TYPE;
		directSlow._token = null;
		directSlow._tokenStartCharIndex = 0;
		directSlow._tokenStartLine = 1;
		directSlow._tokenStartCharPositionInLine = 0;
		rawCs.position = 1;
		Token emitted = directSlow.finishCodePointSlowForPacked(rawCs, 1);
		assertEquals(1, emitted.getType());

		// 3. Inside finishCodePointSlow outer loop (entered via 's' SKIP):
		//    a) 'x' swaps _input to a new CodePointCharStream + calls skip() -> L398 false, L402-403!
		//    b) 'y' swaps _input to a new CodePointCharStream + returns normal token -> L398-399!
		final boolean[] swappedOnce = { false };
		// Bypass fast-skip fusion by overriding skip() so 's' enters finishCodePointSlow outer loop!
		FlexLexer swapOuterNonFused = new FlexLexer(atn, CharStreams.fromString("sxa"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				if (actionIndex == 0 && !swappedOnce[0]) {
					swappedOnce[0] = true;
					lex.setInputStream(CharStreams.fromString("ya"));
					lex.skip();
				}
				else if (actionIndex == 1) {
					lex.setInputStream(CharStreams.fromString("a"));
					lex.setType(5);
				}
			}
		}) {
			@Override public void skip() { super.skip(); }
		};
		Token swapRes = swapOuterNonFused.nextToken();
		assertEquals(5, swapRes.getType());

		// 4. Inside finishCodePointSlow outer loop, action throws LexerNoViableAltException (L374-375)!
		FlexLexer throwInOuter = new FlexLexer(atn, CharStreams.fromString("sxaa"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					throw new LexerNoViableAltException(lex, lex._input, lex._tokenStartCharIndex, null);
				}
			}
		}) {
			@Override public void skip() { super.skip(); }
		};
		throwInOuter.removeErrorListeners();
		Token afterErr = throwInOuter.nextToken();
		assertEquals(1, afterErr.getType());

		// 5. initFallbackTokenState with _text != null (L433-434) + finishCodePointSlow L419 (_token != null after MORE)
		//    + finishMoreGeneric L484 (_token != null) + nextTokenGeneric L532 (_token != null)
		FlexLexer moreSetTok = new FlexLexer(atn, CharStreams.fromString("mx"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				lex.setToken(new CommonToken(4, "more-custom"));
			}
		});
		assertEquals("more-custom", moreSetTok.nextToken().getText());

		// finishMoreGeneric with _token != null (swap from CodePointCharStream to ANTLRInputStream on MORE!)
		FlexLexer moreSwapGen = new FlexLexer(atn, CharStreams.fromString("x"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					lex.setInputStream(new ANTLRInputStream("y"));
					lex.more();
				}
				else {
					lex.setToken(new CommonToken(5, "gen-more-custom"));
				}
			}
		});
		assertEquals("gen-more-custom", moreSwapGen.nextToken().getText());

		// nextTokenGeneric with _token != null (L532)
		FlexLexer genSetTok = new FlexLexer(atn, new ANTLRInputStream("x"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				lex.setToken(new CommonToken(4, "gen-custom"));
			}
		});
		assertEquals("gen-custom", genSetTok.nextToken().getText());

		// initFallbackTokenState with _text != null (L433-434): use non-fast-string interp so matchAndPrepare returns FALLBACK_MATCH without clearing _text!
		ATN freshAtn = buildFlexAtn();
		FlexLexer fallbackText = new FlexLexer(freshAtn, CharStreams.fromString("a"), null);
		fallbackText._interp = new LexerATNSimulator(fallbackText, freshAtn) {
			@Override public int match(CharStream input, int mode) { return super.match(input, mode); }
		};
		fallbackText._text = "stale";
		Token fbTok = fallbackText.nextToken();
		assertEquals("a", fbTok.getText());
	}

	@Test
	public void testCodePointLexerRunnerColdPreparedLineLoopsAndDiagnostics() {
		// 1. matchPreparedSlow with _text != null (L120-121), resolveFastStartState == null (L125-126),
		//    SKIP at EOF with _token != null on both cold (L144) and warm (L98) DFA!
		ATN atn1 = buildFlexAtn();
		FlexLexer skipAtEof = new FlexLexer(atn1, CharStreams.fromString("x"), new ActionFn() {
			@Override
			public void run(FlexLexer lex, int actionIndex) {
				lex.skip();
				lex.setToken(new CommonToken(9, "skip-tok"));
			}
		});
		skipAtEof._text = "dirty-before-cold";
		Token sCold = skipAtEof.nextToken(); // cold ds0==null: L120-121, L144 (_token != null)
		assertEquals(Token.EOF, sCold.getType());
		// Second run on warm DFA (ds0 != null): L98 (_token != null)
		skipAtEof.setInputStream(CharStreams.fromString("x"));
		Token sWarm = skipAtEof.nextToken();
		assertEquals(Token.EOF, sWarm.getType());

		// 2. CodePointLexerRunner.match (L178, L180-181, L183):
		ATN atn2 = buildFlexAtn();
		CodePointCharStream cs2 = bytesStream("aa");
		FlexLexer matchLex = new FlexLexer(atn2, cs2, null);
		// Cold ds0 == null -> L180-181!
		assertEquals(1, CodePointLexerRunner.match(matchLex, cs2, matchLex._interp, 0));
		// mode != recog._mode -> L178 false1
		matchLex._mode = 1;
		assertEquals(1, CodePointLexerRunner.match(matchLex, cs2, matchLex._interp, 0));
		matchLex._mode = 0;
		// ds0 == null and resolveFastStartState returns null (optimize_tail_calls = false) -> L183 false!
		ATN atn3 = buildFlexAtn();
		CodePointCharStream cs3 = bytesStream("a");
		FlexLexer nullStartLex = new FlexLexer(atn3, cs3, null);
		nullStartLex._interp.optimize_tail_calls = false;
		assertEquals(1, CodePointLexerRunner.match(nullStartLex, cs3, nullStartLex._interp, 0));
		// !interp.isFastDFAEligible() -> L178 false2
		LexerATNSimulator slowInterp = new LexerATNSimulator(nullStartLex, atn3) {
			@Override public int match(CharStream input, int mode) { return super.match(input, mode); }
		};
		CodePointCharStream cs3b = bytesStream("a");
		assertEquals(1, CodePointLexerRunner.match(nullStartLex, cs3b, slowInterp, 0));

		// 3. execString (L536) and execBuffered (L689) hitting EOF on non-accept state ('e' at EOF)
		ATN atnEof = buildFlexAtn();
		FlexLexer eofStrLex = new FlexLexer(atnEof, CharStreams.fromString("e"), null);
		eofStrLex.removeErrorListeners();
		assertEquals(Token.EOF, eofStrLex.nextToken().getType()); // L536 target.isAcceptState() == false
		FlexLexer eofBufLex = new FlexLexer(atnEof, bytesStream("e"), null);
		eofBufLex.removeErrorListeners();
		assertEquals(Token.EOF, eofBufLex.nextToken().getType()); // L689 target.isAcceptState() == false

		// 4. advanceLineSelfLoopString L324-325 (crLoop=true, lfLoop=false encountering '\n') + L353 non-ASCII
		//    advanceLineSelfLoopBuffered L392-393 (lfLoop=true, crLoop=false encountering '\r')
		//    execBuffered L606 (spaceTabSkipOnly with '\t', non-ws 'a', and !isDefaultSkipEligible)
		//    isCleanTokenStart L207 / L233 (hidden leading skip with dirty _tokenStartCharIndex / _channel / _text)
		ATN crOnlyAtn = buildLineSelfLoopAtn(true, false, true);
		// Warm DFA self-loop on String stream, then run "aa\naa" (L324-325 !lfLoop) and "aa\r\u00E9" (L353 non-ASCII)
		FlexLexer crLex = new FlexLexer(crOnlyAtn, CharStreams.fromString("aa\raa aa\naa"), null);
		crLex.removeErrorListeners();
		assertEquals(1, crLex.nextToken().getType()); // warms crOnly self-loop
		assertEquals(1, crLex.nextToken().getType()); // hits '\n' with !lfLoop -> L324-325!
		crLex.setInputStream(CharStreams.fromString("aa\r\u00E9"));
		assertEquals(1, crLex.nextToken().getType()); // after '\r', hits non-ASCII '\u00E9' -> L353!

		// execBuffered L606: spaceTabSkipOnly with 'a' (not space/tab), '\t', and !isDefaultSkipEligible (override skip)
		FlexLexer bufSkipSub = new FlexLexer(crOnlyAtn, bytesStream("\t a"), null) {
			@Override public void skip() { super.skip(); }
		};
		assertEquals(1, bufSkipSub.nextToken().getType()); // '\t' with !isDefaultSkipEligible -> L606!
		FlexLexer bufSkipBase = new FlexLexer(crOnlyAtn, bytesStream("a \ta"), null);
		assertEquals(1, bufSkipBase.nextToken().getType()); // starts on 'a' (not space/tab)
		assertEquals(1, bufSkipBase.nextToken().getType()); // starts on ' ' then '\t'

		// advanceLineSelfLoopBuffered L392-393 (lfLoop=true, crLoop=false encountering '\r' on byte[] stream)
		ATN lfOnlyAtn = buildLineSelfLoopAtn(false, true, false);
		FlexLexer lfLex = new FlexLexer(lfOnlyAtn, bytesStream("aa\naa aa\raa"), null);
		lfLex.removeErrorListeners();
		assertEquals(1, lfLex.nextToken().getType()); // warms lfOnly self-loop
		lfLex.nextToken(); // hidden ' '
		assertEquals(1, lfLex.nextToken().getType()); // hits '\r' with !crLoop -> L392-393!

		// isCleanTokenStart L207 & resolveHiddenMask L233: invoke execBuffered directly with keepChannel=0 and dirty fields
		DFAState lfDs0 = lfOnlyAtn.modeToDFA[0].s0.get();
		assertNotNull(lfDs0);
		CodePointCharStream hiddenCs = bytesStream(" a");
		FlexLexer dirtyLex = new FlexLexer(lfOnlyAtn, hiddenCs, null);
		dirtyLex._tokenStartCharIndex = 99; // != pos (0) -> L207 false1: skips pre-scan, matches WS token (type 2) at index 1
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hiddenCs, dirtyLex._interp, 0, lfDs0));
		assertEquals(1, hiddenCs.index());
		hiddenCs.seek(0);
		dirtyLex._tokenStartCharIndex = 0;
		dirtyLex._channel = 2; // != DEFAULT_CHANNEL -> L207 false2
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hiddenCs, dirtyLex._interp, 0, lfDs0));
		assertEquals(1, hiddenCs.index());
		hiddenCs.seek(0);
		dirtyLex._channel = Token.DEFAULT_CHANNEL;
		dirtyLex._text = "dirty"; // != null -> L207 false3
		assertEquals(2, CodePointLexerRunner.execBuffered(dirtyLex, hiddenCs, dirtyLex._interp, 0, lfDs0));
		assertEquals(1, hiddenCs.index());

		// Cold ds0 == null with optimize_tail_calls == false -> matchPreparedSlow L125-126 (resolveFastStartState == null)
		ATN atnColdNull = buildFlexAtn();
		FlexLexer coldNullLex = new FlexLexer(atnColdNull, CharStreams.fromString("a"), null);
		coldNullLex._interp.optimize_tail_calls = false;
		assertEquals(1, coldNullLex.nextToken().getType());

		// 5. LexerDiagnostics (L50, L75, L104) & LexerNoViableAltException (L53)
		FlexLexer diagLex = new FlexLexer(atn1, CharStreams.fromString("abc"), null);
		LexerNoViableAltException negStart = new LexerNoViableAltException(diagLex, diagLex._input, -1, null);
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("<unknown input>")); // L50 startIdx < 0
		assertEquals("LexerNoViableAltException('')", negStart.toString()); // L53 startIndex < 0

		LexerNoViableAltException oobStart = new LexerNoViableAltException(diagLex, diagLex._input, 99, null);
		assertEquals("LexerNoViableAltException('')", oobStart.toString()); // L53 startIndex >= size

		LexerNoViableAltException nullInput = new LexerNoViableAltException(diagLex, null, 0, null);
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, nullInput).contains("<unknown input>")); // L50 input == null

		// resolveNonDefaultModeName L75: modeNames == null, mode < 0, mode >= len, modeNames[mode] == null, and valid modeNames[mode]
		diagLex._mode = -1;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #-1]"));
		diagLex._mode = 5;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #5]"));
		diagLex.modeNamesOverride = new String[]{ "DEFAULT", null };
		diagLex._mode = 1;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #1]"));
		diagLex.modeNamesOverride = new String[]{ "DEFAULT", "IN_STR" };
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode IN_STR]"));
		diagLex.modeNamesOverride = null;
		FlexLexer nullModeNamesLex = new FlexLexer(atn1, CharStreams.fromString("abc"), null) {
			@Override public String[] getModeNames() { return null; }
		};
		nullModeNamesLex._mode = 1;
		assertTrue(LexerDiagnostics.formatLexerError(nullModeNamesLex, negStart).contains("[mode #1]"));

		// escapeCodePoint L104: negative non-EOF & > MAX_CODE_POINT
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(-2));
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(0x110000));
	}
}
