/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerModeAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EmptyStackException;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.ActionFn;
import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.ExplicitOptOutSim;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.buildFlexAtn;
import static org.antlr.v4.runtime.LexerTestSupport.buildRichLexerAtn;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link Lexer}, {@link LexerInterpreter}, {@link LexerDiagnostics},
 * {@link LexerNoViableAltException}, input-stream swapping, fast eligibility flags,
 * and {@link LexerActionExecutor#getSingleChannel()}.
 */
public class TestLexerCoreAndInterpreter {

	private static ATN buildTinyAbAtn() {
		return new AtnBuilder().atom(1, 'a').atom(2, 'b').build();
	}

	private static ATN buildSkipAtn() {
		return new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE)
			.atom(1, 'a')
			.atom(Token.INVALID_TYPE, ' ', 0)
			.build();
	}

	private static LexerInterpreter lexInterp(ATN atn, String input, String... rules) {
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'", "'b'" }, new String[] { null, "A", "B" });
		return new LexerInterpreter("L.g4", vocab, Arrays.asList(rules),
			Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN"),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(input));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testLexerInterpreterMetadataConstructorsAndErrors() {
		LexerInterpreter lexer = lexInterp(buildTinyAbAtn(), "ab", "A", "B");
		Token t1 = lexer.nextToken();
		assertEquals(1, t1.getType());
		assertEquals("a", t1.getText());
		assertEquals(1, t1.getLine());
		assertEquals(0, t1.getCharPositionInLine());
		Token t2 = lexer.nextToken();
		assertEquals(2, t2.getType());
		assertEquals("b", t2.getText());
		assertEquals(Token.EOF, lexer.nextToken().getType());

		assertEquals("L.g4", lexer.getGrammarFileName());
		assertEquals(2, lexer.getRuleNames().length);
		assertEquals("A", lexer.getRuleNames()[0]);
		assertEquals(1, lexer.getModeNames().length);
		assertEquals("DEFAULT_MODE", lexer.getModeNames()[0]);
		assertNotNull(lexer.getChannelNames());
		assertEquals("A", lexer.getVocabulary().getSymbolicName(1));
		assertEquals("B", lexer.getVocabulary().getSymbolicName(2));
		assertEquals(ATNType.LEXER, lexer.getATN().grammarType);
		assertTrue(lexer.getTokenNames().length >= 1);

		CommonTokenStream tokens = new CommonTokenStream(lexInterp(buildTinyAbAtn(), "ba", "A", "B"));
		tokens.fill();
		assertEquals("ba", tokens.getText());
		assertEquals(2, tokens.LT(1).getType());
		assertEquals(1, tokens.LT(2).getType());

		try {
			new LexerInterpreter("T.g4", VocabularyImpl.EMPTY_VOCABULARY, Collections.singletonList("R"),
				null, Collections.singletonList("DEFAULT_MODE"), new ATN(ATNType.PARSER, 1), CharStreams.fromString(""));
			fail("expected parser ATN rejection");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}

		// Deprecated constructors
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'", "'b'" }, new String[] { null, "A", "B" });
		LexerInterpreter dep1 = new LexerInterpreter("T.g4", vocab, Arrays.asList("A", "B"),
			Collections.singletonList("DEFAULT_MODE"), buildTinyAbAtn(), CharStreams.fromString("a"));
		assertEquals(1, dep1.nextToken().getType());

		LexerInterpreter dep2 = new LexerInterpreter("T.g4", Arrays.asList("EOF", "A", "B"), Arrays.asList("A", "B"),
			Collections.singletonList("DEFAULT_MODE"), buildTinyAbAtn(), CharStreams.fromString("b"));
		assertNotNull(dep2.getTokenNames());
		assertEquals(2, dep2.nextToken().getType());
	}

	@Test
	public void testLexerSkipMoreChannelTypeModesAccessorsAndRecover() {
		LexerInterpreter skipLex = lexInterp(buildSkipAtn(), "a a", "A", "WS");
		List<? extends Token> all = skipLex.getAllTokens();
		assertEquals(2, all.size());
		assertEquals(1, all.get(0).getType());
		assertEquals(1, all.get(1).getType());

		// MORE combines 'x' + 'y'
		ATN moreAtn = new AtnBuilder().actions(LexerMoreAction.INSTANCE)
			.atom(Token.INVALID_TYPE, 'x', 0).atom(1, 'y').build();
		LexerInterpreter moreLex = lexInterp(moreAtn, "xy", "X", "Y");
		Token xy = moreLex.nextToken();
		assertEquals(1, xy.getType());
		assertEquals("xy", xy.getText());
		assertEquals(Token.EOF, moreLex.nextToken().getType());

		// CHANNEL & TYPE actions
		ATN chAtn = new AtnBuilder().actions(new LexerChannelAction(Token.HIDDEN_CHANNEL)).atom(1, 'h', 0).build();
		Token chTok = lexInterp(chAtn, "h", "H").nextToken();
		assertEquals(1, chTok.getType());
		assertEquals(Token.HIDDEN_CHANNEL, chTok.getChannel());

		ATN typeAtn = new AtnBuilder().actions(new LexerTypeAction(7)).atom(1, 'q', 0).build();
		assertEquals(7, lexInterp(typeAtn, "q", "Q").nextToken().getType());

		// Modes, stack growth via IntegerList.ensureCapacity, empty-stack pop
		IntegerList list = new IntegerList();
		list.ensureCapacity(0);
		list.ensureCapacity(16);
		list.ensureCapacity(8);
		for (int i = 0; i < 20; i++) {
			list.add(i);
		}
		assertEquals(20, list.size());
		assertEquals(19, list.get(19));

		LexerInterpreter modeLex = lexInterp(buildSkipAtn(), "a", "A", "WS");
		assertEquals(0, modeLex._modeStack.size());
		for (int m = 1; m <= 20; m++) {
			modeLex.pushMode(m);
		}
		assertEquals(20, modeLex._mode);
		for (int m = 19; m >= 0; m--) {
			assertEquals(m, modeLex.popMode());
		}
		modeLex.mode(0);
		modeLex.skip();
		assertEquals(Lexer.SKIP, modeLex.getType());
		modeLex.more();
		assertEquals(Lexer.MORE, modeLex.getType());
		try {
			modeLex.popMode();
			fail("expected EmptyStackException");
		}
		catch (EmptyStackException expected) {
			assertNotNull(expected);
		}

		// Accessors, error display, emitEOF, null interpreter reset, null input error
		LexerInterpreter acc = lexInterp(buildSkipAtn(), "a", "A", "WS");
		assertEquals(1, acc.nextToken().getType());
		acc.setInputStream(CharStreams.fromString("a a"));
		assertEquals("a", acc.nextToken().getText());
		acc.reset();
		assertEquals(2, acc.getAllTokens().size());
		acc.setLine(5);
		assertEquals(5, acc.getLine());
		acc.setCharPositionInLine(3);
		assertEquals(3, acc.getCharPositionInLine());
		acc.setText("override");
		assertEquals("override", acc.getText());
		acc.setType(9);
		assertEquals(9, acc.getType());
		acc.setChannel(2);
		assertEquals(2, acc.getChannel());
		CommonToken custom = new CommonToken(1, "c");
		acc.setToken(custom);
		assertSame(custom, acc.getToken());
		acc.emit(custom);
		assertSame(custom, acc.getToken());
		assertTrue(acc.getCharIndex() >= 0);
		assertNotNull(acc.getSourceName());
		assertNotNull(acc.getInputStream());
		assertNotNull(acc.getTokenFactory());
		acc.setTokenFactory(CommonTokenFactory.DEFAULT);
		assertEquals("\\n", acc.getErrorDisplay('\n'));
		assertEquals("\\t", acc.getErrorDisplay('\t'));
		assertEquals("\\r", acc.getErrorDisplay('\r'));
		assertEquals("<EOF>", acc.getErrorDisplay(Token.EOF));
		assertEquals("'a'", acc.getCharErrorDisplay('a'));
		assertEquals("a\\nb", acc.getErrorDisplay("a\nb"));

		LexerInterpreter emptyLex = lexInterp(buildSkipAtn(), "", "A", "WS");
		assertEquals(Token.EOF, emptyLex.nextToken().getType());
		assertEquals(Token.EOF, emptyLex.nextToken().getType());
		emptyLex.setInterpreter(null);
		emptyLex.reset();

		LexerInterpreter noIn = lexInterp(buildSkipAtn(), "a", "A", "WS");
		noIn._input = null;
		try {
			noIn.nextToken();
			fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			// expected
		}

		// Recognition error recovery + GROOVY-12435 bare CR vs CRLF line tracking + EOF no-op
		LexerInterpreter errLex = lexInterp(buildSkipAtn(), "z", "A", "WS");
		errLex.removeErrorListeners();
		final List<String> msgs = new ArrayList<String>();
		errLex.addErrorListener(new ANTLRErrorListener<Object>() {
			@Override
			public <T> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
				msgs.add(msg);
			}
		});
		assertEquals(Token.EOF, errLex.nextToken().getType());
		assertTrue(msgs.size() >= 1 && msgs.get(0).contains("token recognition error"));

		LexerInterpreter rec1 = lexInterp(buildSkipAtn(), "ab", "A", "WS");
		rec1.recover(new RecognitionException(rec1, rec1.getInputStream()));
		assertEquals(1, rec1.getInputStream().index());
		assertEquals(1, rec1.getInterpreter().getCharPositionInLine());

		LexerInterpreter recNl = lexInterp(buildSkipAtn(), "\n", "A", "WS");
		recNl.recover(new RecognitionException(recNl, recNl.getInputStream()));
		assertEquals(2, recNl.getInterpreter().getLine());
		assertEquals(0, recNl.getInterpreter().getCharPositionInLine());

		LexerInterpreter bareCr = lexInterp(buildSkipAtn(), "\r", "A", "WS");
		bareCr.recover(new RecognitionException(bareCr, bareCr.getInputStream()));
		assertEquals(2, bareCr.getInterpreter().getLine());
		assertEquals(0, bareCr.getInterpreter().getCharPositionInLine());

		LexerInterpreter crlf = lexInterp(buildSkipAtn(), "\r\n", "A", "WS");
		crlf.recover(new RecognitionException(crlf, crlf.getInputStream()));
		assertEquals(1, crlf.getInterpreter().getLine());
		assertEquals(1, crlf.getInterpreter().getCharPositionInLine());
		crlf.recover(new RecognitionException(crlf, crlf.getInputStream()));
		assertEquals(2, crlf.getInterpreter().getLine());
		assertEquals(0, crlf.getInterpreter().getCharPositionInLine());

		TestLexer atEof = new TestLexer(buildFlexAtn(), CharStreams.fromString(""));
		atEof.recover(new RecognitionException((Recognizer<Token, ?>) null, atEof._input, null));
		assertEquals(0, atEof._input.index());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testMidMatchInputSwapFinishMoreGenericAndCustomOverrides() {
		final ATN atn = new AtnBuilder()
			.actions(new LexerCustomAction(0, 0), new LexerCustomAction(1, 1), LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE)
			.atom(3, 's', 0).atom(4, 'm', 1).atom(1, 'a').atom(2, 'b').atom(5, ' ', 2).atom(6, '+', 3)
			.build();

		// 1. CodePoint -> CodePoint swap on SKIP and MORE
		final CharStream[] cpTargets = { CharStreams.fromString("a"), CharStreams.fromString("b") };
		TestLexer cpSwap = new TestLexer(atn, CharStreams.fromString("s"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) {
				if (act == 0) {
					lex._input = cpTargets[0];
					lex.skip();
				}
				else if (act == 1) {
					lex._input = cpTargets[1];
					lex.more();
				}
			}
		}, null);
		assertEquals(1, cpSwap.nextToken().getType());
		assertEquals(Token.EOF, cpSwap.nextToken().getType());
		cpSwap.setInputStream(CharStreams.fromString("m"));
		cpTargets[1] = CharStreams.fromString("b");
		assertEquals(2, cpSwap.nextToken().getType());

		// 2. CodePoint -> Generic (ANTLRInputStream) swap on SKIP, MORE (finishMoreGeneric), and empty swap
		final CharStream[] genTargets = new CharStream[2];
		final int[] mode = new int[1];
		TestLexer genSwap = new TestLexer(atn, CharStreams.fromString("s"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) {
				if (act == 0) {
					lex._input = genTargets[0];
					if (mode[0] == 0) lex.skip();
				}
				else if (act == 1) {
					lex._input = genTargets[1];
					lex.more();
				}
			}
		}, null, true);
		genTargets[0] = new ANTLRInputStream(" a");
		assertEquals(1, genSwap.nextToken().getType());
		assertEquals(Token.EOF, genSwap.nextToken().getType());

		for (String[] pair : new String[][] { { "+!b", "2" }, { " b", "2" }, { "a", "1" } }) {
			genSwap.setInputStream(CharStreams.fromString("m"));
			genTargets[1] = new ANTLRInputStream(pair[0]);
			assertEquals(Integer.parseInt(pair[1]), genSwap.nextToken().getType());
		}
		mode[0] = 1;
		genSwap.setInputStream(CharStreams.fromString("s"));
		genTargets[0] = CharStreams.fromString("");
		assertEquals(3, genSwap.nextToken().getType());

		// 3. Pure nextTokenGeneric + custom emit + getCharIndex override + trailing skips to EOF
		TestLexer pureGen = new TestLexer(atn, new ANTLRInputStream(" +a!b"), true);
		assertEquals(1, pureGen.nextToken().getType());
		assertEquals(2, pureGen.nextToken().getType());
		assertEquals(Token.EOF, pureGen.nextToken().getType());
		pureGen.setText("customText");
		assertEquals("customText", pureGen.emit().getText());

		final Token wrappedEof = new CommonToken(Token.EOF, "WRAPPED_EOF");
		TestLexer customEmit = new TestLexer(atn, CharStreams.fromString("a")) {
			{ setTokenFactory(new CommonTokenFactory(true)); }
			@Override public void emit(Token token) { super.emit(token.getType() == Token.EOF ? wrappedEof : token); }
		};
		assertEquals("a", customEmit.nextToken().getText());
		assertSame(wrappedEof, customEmit.nextToken());

		TestLexer customIdx = new TestLexer(atn, CharStreams.fromString("a")) {
			@Override public int getCharIndex() { return super.getCharIndex() + 10; }
		};
		assertEquals(10, customIdx.nextToken().getStopIndex());
		assertEquals(Token.EOF, new TestLexer(atn, CharStreams.fromString("   ")).nextToken().getType());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testEligibilityFlagsSkipAndHiddenGuardsValidationAndSingleChannel() {
		ATN atn = buildFlexAtn();
		ATN richAtn = buildRichLexerAtn();

		// LEXER_FAST_FLAGS & isDirectPackedTokenEligible & isFastHiddenChannelEligible & isDirectPackedRuntimeReady
		TestLexer base = new TestLexer(atn, CharStreams.fromString(" a"));
		assertTrue(base.isFastHiddenChannelEligible());
		assertTrue(base.isDirectPackedRuntimeReady());
		assertTrue(base.isDirectPackedTokenEligible());
		base.setTokenFactory(new CommonTokenFactory(true));
		assertFalse(base.isFastHiddenChannelEligible());
		assertFalse(base.isDirectPackedTokenEligible());
		base.setTokenFactory(CommonTokenFactory.DEFAULT);
		base._input = new ANTLRInputStream("a");
		assertFalse(base.isDirectPackedTokenEligible());
		base._input = CharStreams.fromString(" a");
		base._interp = new ExplicitOptOutSim(base, atn);
		assertFalse(base.isDirectPackedTokenEligible());
		assertFalse(base.isDirectPackedRuntimeReady());
		base._interp = null;
		assertFalse(base.isDirectPackedTokenEligible());
		assertFalse(base.isDirectPackedRuntimeReady());
		base._interp = new LexerATNSimulator(base, atn);

		TestLexer ovNext = new TestLexer(richAtn, CharStreams.fromString("a")) {
			@Override public Token nextToken() { return super.nextToken(); }
		};
		assertFalse(ovNext.isDirectPackedTokenEligible());
		TestLexer ovEmitEof = new TestLexer(richAtn, CharStreams.fromString("a")) {
			@Override public Token emitEOF() { return super.emitEOF(); }
		};
		assertFalse(ovEmitEof.isDirectPackedTokenEligible());
		TestLexer ovCh = new TestLexer(atn, CharStreams.fromString(" a")) {
			@Override public void setChannel(int ch) { super.setChannel(ch); }
		};
		assertFalse(ovCh.isFastHiddenChannelEligible());
		TestLexer ovEmit = new TestLexer(atn, CharStreams.fromString(" a")) {
			@Override public Token emit() { return super.emit(); }
		};
		assertFalse(ovEmit.isFastHiddenChannelEligible());
		TestLexer ovSkip = new TestLexer(richAtn, CharStreams.fromString("  a")) {
			@Override public void skip() { super.skip(); }
		};
		assertFalse(ovSkip.isDefaultSkipEligible());

		// tryFastHiddenSkipAdvance & tryFastSkipAdvance guard matrices
		EmptyEdgeMap<DFAState> wideEmpty = new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		EmptyEdgeMap<DFAState> ctxEmpty = new EmptyEdgeMap<DFAState>(-1, 1);
		DFAState staticDs0 = new DFAState(wideEmpty, ctxEmpty, new ATNConfigSet());
		staticDs0.markStaticLexerStart();
		DFAState nonStaticDs0 = new DFAState(wideEmpty, ctxEmpty, new ATNConfigSet());
		DFAState acceptNorm = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		acceptNorm.setAcceptState(new AcceptStateInfo(6));
		DFAState acceptEof = new DFAState(atn.modeToDFA[0], new ATNConfigSet());
		acceptEof.setAcceptState(new AcceptStateInfo(Token.EOF));
		LexerActionExecutor skipExec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		LexerActionExecutor hidExec = new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(1) });

		resetClean(base);
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, skipExec, 0, 0, 1, 2, 1, 1));
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 1, 0, 1, 2, 1, 1));
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptEof, hidExec, 0, 0, 1, 2, 1, 1));
		assertFalse(ovCh.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 0, 1, 2, 1, 1));
		assertFalse(ovEmit.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 0, 1, 2, 1, 1));
		assertFalse(base.tryFastHiddenSkipAdvance(nonStaticDs0, acceptNorm, hidExec, 0, 0, 1, 2, 1, 1));
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 1, 1, 2, 1, 1));
		assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 0, 2, 2, 1, 1));

		assertFalse(ovSkip.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));
		assertFalse(base.tryFastSkipAdvance(nonStaticDs0, 0, 1, 3, 1, 1));
		assertFalse(base.tryFastSkipAdvance(staticDs0, 1, 1, 3, 1, 1));
		assertFalse(base.tryFastSkipAdvance(staticDs0, 0, 3, 3, 1, 3));

		for (int dirty = 0; dirty < 6; dirty++) {
			resetClean(base);
			if (dirty == 0) base._hitEOF = true;
			else if (dirty == 1) base._type = 5;
			else if (dirty == 2) base._token = new CommonToken(1, "t");
			else if (dirty == 3) base._channel = 2;
			else if (dirty == 4) base._text = "dirty";
			else base._tokenStartCharIndex = 9;
			assertFalse(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 0, 1, 2, 1, 1));
			assertFalse(base.tryFastSkipAdvance(staticDs0, 0, 1, 3, 1, 1));
		}
		resetClean(base);
		assertTrue(base.tryFastHiddenSkipAdvance(staticDs0, acceptNorm, hidExec, 0, 0, 1, 2, 1, 1));
		resetClean(base);
		assertTrue(base.tryFastSkipAdvance(staticDs0, 0, 1, 3, 2, 5));
		assertEquals(1, base._tokenStartCharIndex);
		assertEquals(2, base._tokenStartLine);
		assertEquals(5, base._tokenStartCharPositionInLine);

		// validateInputStream SMP guards
		ATN smpAtn = new ATN(ATNType.LEXER, 1);
		smpAtn.setHasUnicodeSMPTransitions(true);
		assertTrue(smpAtn.hasUnicodeSMPTransitions());
		base.validateInputStream(smpAtn, CharStreams.fromString("ok"));
		CharStream plainCs = new CharStream() {
			@Override public String getText(Interval i) { return ""; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int m) {}
			@Override public int index() { return 0; }
			@Override public void seek(int i) {}
			@Override public int size() { return 0; }
			@Override public String getSourceName() { return "plain"; }
		};
		assertThrows(UnsupportedOperationException.class, () -> base.validateInputStream(smpAtn, plainCs));
		assertThrows(UnsupportedOperationException.class, () -> base.validateInputStream(smpAtn, new ANTLRInputStream("ok")));

		// LexerActionExecutor.getSingleChannel strict filtering
		assertEquals(Lexer.HIDDEN, new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) }).getSingleChannel());
		assertEquals(7, new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(7) }).getSingleChannel());
		assertEquals(-1, new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(-1) }).getSingleChannel());
		assertEquals(-1, skipExec.getSingleChannel());
		assertEquals(-1, new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN), new LexerModeAction(1) }).getSingleChannel());
		assertEquals(-1, new LexerActionExecutor(new LexerAction[] { new LexerCustomAction(0, 0), new LexerChannelAction(Lexer.HIDDEN) }).getSingleChannel());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testFinishCodePointSlowSwapsExceptionsAndDiagnostics() throws Exception {
		ATN atn = buildFlexAtn();

		// 1. Custom _token on cold & warm DFA + EOF _hitEOF
		TestLexer tokLex = new TestLexer(atn, CharStreams.fromString("xx"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) { lex.setToken(new CommonToken(4, "custom")); }
		}, null);
		assertEquals("custom", tokLex.nextToken().getText());
		assertEquals("custom", tokLex.nextToken().getText());
		assertEquals(Token.EOF, tokLex.nextToken().getType());

		// 2. Direct finishCodePointSlowForPacked with INVALID_TYPE & null _token
		CodePointCharStream rawCs = CharStreams.fromString("aa");
		TestLexer directSlow = new TestLexer(atn, rawCs);
		resetClean(directSlow);
		directSlow._tokenStartLine = 1;
		directSlow._tokenStartCharPositionInLine = 0;
		rawCs.position = 1;
		assertEquals(1, directSlow.finishCodePointSlowForPacked(rawCs, 1).getType());

		// 3. finishCodePointSlow outer loop (via non-fused skip): swap+skip, swap+token, and throw NVA
		final boolean[] swappedOnce = { false };
		TestLexer swapOuter = new TestLexer(atn, CharStreams.fromString("sxa"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) {
				if (act == 0 && !swappedOnce[0]) {
					swappedOnce[0] = true;
					lex.setInputStream(CharStreams.fromString("ya"));
					lex.skip();
				}
				else if (act == 1) {
					lex.setInputStream(CharStreams.fromString("a"));
					lex.setType(5);
				}
			}
		}, null) {
			@Override public void skip() { super.skip(); }
		};
		assertEquals(5, swapOuter.nextToken().getType());

		TestLexer throwOuter = new TestLexer(atn, CharStreams.fromString("sxaa"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) {
				if (act == 0) {
					throw new LexerNoViableAltException(lex, lex._input, lex._tokenStartCharIndex, null);
				}
			}
		}, null, true) {
			@Override public void skip() { super.skip(); }
		};
		assertEquals(1, throwOuter.nextToken().getType());

		// 4. Custom _token after MORE, finishMoreGeneric, nextTokenGeneric, and initFallbackTokenState stale _text
		TestLexer moreTok = new TestLexer(atn, CharStreams.fromString("mx"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) { lex.setToken(new CommonToken(4, "more-custom")); }
		}, null);
		assertEquals("more-custom", moreTok.nextToken().getText());

		TestLexer moreSwapGen = new TestLexer(atn, CharStreams.fromString("x"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) {
				if (act == 0) {
					lex.setInputStream(new ANTLRInputStream("y"));
					lex.more();
				}
				else { lex.setToken(new CommonToken(5, "gen-more-custom")); }
			}
		}, null);
		assertEquals("gen-more-custom", moreSwapGen.nextToken().getText());

		TestLexer genTok = new TestLexer(atn, new ANTLRInputStream("x"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int act) { lex.setToken(new CommonToken(4, "gen-custom")); }
		}, null);
		assertEquals("gen-custom", genTok.nextToken().getText());

		ATN freshAtn = buildFlexAtn();
		TestLexer fbText = new TestLexer(freshAtn, CharStreams.fromString("a"));
		fbText._interp = new ExplicitOptOutSim(fbText, freshAtn);
		fbText._text = "stale";
		assertEquals("a", fbText.nextToken().getText());

		// 5. LexerDiagnostics & LexerNoViableAltException edge paths
		TestLexer diagLex = new TestLexer(atn, CharStreams.fromString("abc"));
		LexerNoViableAltException negStart = new LexerNoViableAltException(diagLex, diagLex._input, -1, null);
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("<unknown input>"));
		assertEquals("LexerNoViableAltException('')", negStart.toString());
		assertEquals("LexerNoViableAltException('')", new LexerNoViableAltException(diagLex, diagLex._input, 99, null).toString());
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, new LexerNoViableAltException(diagLex, null, 0, null)).contains("<unknown input>"));

		diagLex._mode = -1;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #-1]"));
		diagLex._mode = 5;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #5]"));
		diagLex.modeNamesOverride = new String[] { "DEFAULT", null };
		diagLex._mode = 1;
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode #1]"));
		diagLex.modeNamesOverride = new String[] { "DEFAULT", "IN_STR" };
		assertTrue(LexerDiagnostics.formatLexerError(diagLex, negStart).contains("[mode IN_STR]"));

		TestLexer nullModes = new TestLexer(atn, CharStreams.fromString("abc")) {
			@Override public String[] getModeNames() { return null; }
		};
		nullModes._mode = 1;
		assertTrue(LexerDiagnostics.formatLexerError(nullModes, negStart).contains("[mode #1]"));
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(-2));
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(0x110000));

		// 6. Bare Lexer default channel/mode/token names + LexerInterpreter null vocabulary fallback
		Lexer bareLex = new Lexer(CharStreams.fromString("a")) {
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "Bare.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		org.junit.Assert.assertNull(bareLex.getChannelNames());
		org.junit.Assert.assertNull(bareLex.getModeNames());
		org.junit.Assert.assertNull(bareLex.getTokenNames());

		LexerInterpreter nullVocabLi = new LexerInterpreter("NV.g4",
			new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" }),
			Collections.singletonList("A"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString("a"));
		RuntimeCoreTestSupport.setField(nullVocabLi, LexerInterpreter.class, "vocabulary", null);
		assertNotNull(nullVocabLi.getVocabulary());
	}

	private static void resetClean(Lexer lex) {
		lex._type = Token.INVALID_TYPE;
		lex._token = null;
		lex._channel = Token.DEFAULT_CHANNEL;
		lex._text = null;
		lex._hitEOF = false;
		lex._tokenStartCharIndex = 0;
	}
}
