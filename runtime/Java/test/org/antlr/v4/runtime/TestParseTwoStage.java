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
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive unit tests for {@link Parser#parseTwoStage(Supplier)} (Phase P0 B2 / D6)
 * covering Stage-1 SLL success, Stage-1 to Stage-2 LL failover, silent bail without
 * duplicate error notifications, user {@link ParseCancellationException} passthrough,
 * non-zero {@code startIdx} preservation, full Stage-2 state reset, unconditional
 * {@code finally} restoration, and every Stage-1 eligibility skip condition.
 */
public class TestParseTwoStage {

	/**
	 * Builds a parser ATN where SLL fails on valid input {@code [A, B, EOF]}
	 * while full LL succeeds:
	 * <pre>
	 *   s : x B EOF ;   (rule 0)
	 *   x : a ;         (rule 1)
	 *   a : A B | A ;   (rule 2, decision 0)
	 * </pre>
	 * Under SLL, {@code a} sees {@code A B}, predicts alt 1 ({@code A B}),
	 * consumes both, and then {@code s} fails trying to match {@code B} on {@code EOF}.
	 * Under LL, full caller context knows {@code B} follows {@code x}, so {@code a}
	 * predicts alt 2 ({@code A}) and {@code s} matches {@code B EOF} cleanly.
	 */
	private static ATN buildSllFailLlSucceedAtn() {
		ATN atn = new ATN(ATNType.PARSER, 2);

		// Rule 0: s : x B(2) EOF(-1) ;
		RuleStartState sStart = new RuleStartState();
		BasicState sCallX = new BasicState();
		BasicState sAfterX = new BasicState();
		BasicState sAfterB = new BasicState();
		RuleStopState sStop = new RuleStopState();
		for (ATNState st : new ATNState[] { sStart, sCallX, sAfterX, sAfterB, sStop }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		sStart.stopState = sStop;

		// Rule 1: x : a ;
		RuleStartState xStart = new RuleStartState();
		BasicState xCallA = new BasicState();
		RuleStopState xStop = new RuleStopState();
		for (ATNState st : new ATNState[] { xStart, xCallA, xStop }) {
			st.ruleIndex = 1;
			atn.addState(st);
		}
		xStart.stopState = xStop;

		// Rule 2: a : A(1) B(2) | A(1) ;
		RuleStartState aStart = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState alt1a = new BasicState();
		BasicState alt1b = new BasicState();
		BasicState alt2a = new BasicState();
		BlockEndState decEnd = new BlockEndState();
		RuleStopState aStop = new RuleStopState();
		for (ATNState st : new ATNState[] { aStart, dec, alt1a, alt1b, alt2a, decEnd, aStop }) {
			st.ruleIndex = 2;
			atn.addState(st);
		}
		aStart.stopState = aStop;
		dec.endState = decEnd;
		decEnd.startState = dec;

		sStart.addTransition(new EpsilonTransition(sCallX));
		sCallX.addTransition(new RuleTransition(xStart, 1, 0, sAfterX));
		sAfterX.addTransition(new AtomTransition(sAfterB, 2));
		sAfterB.addTransition(new AtomTransition(sStop, Token.EOF));

		xStart.addTransition(new EpsilonTransition(xCallA));
		xCallA.addTransition(new RuleTransition(aStart, 2, 0, xStop));

		aStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1a));
		alt1a.addTransition(new AtomTransition(alt1b, 1));
		alt1b.addTransition(new AtomTransition(decEnd, 2));
		dec.addTransition(new EpsilonTransition(alt2a));
		alt2a.addTransition(new AtomTransition(decEnd, 1));
		decEnd.addTransition(new EpsilonTransition(aStop));

		// RuleStop FOLLOW epsilons for SLL/LL reach
		aStop.addTransition(new EpsilonTransition(xStop));
		xStop.addTransition(new EpsilonTransition(sAfterX));

		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { sStart, xStart, aStart };
		atn.ruleToStopState = new RuleStopState[] { sStop, xStop, aStop };
		atn.clearDFA();
		return atn;
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> list = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], types[i] == 1 ? "A" : "B");
			t.setTokenIndex(i);
			list.add(t);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		list.add(eof);
		return new CommonTokenStream(new ListTokenSource(list));
	}

	private static ParserInterpreter createParser(ATN atn, TokenStream tokens) {
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'" },
			new String[] { null, "A", "B" });
		return new ParserInterpreter("TwoStageTest", vocab, Arrays.asList("s", "x", "a"), atn, tokens);
	}

	private static final class RecordingErrorListener extends BaseErrorListener {
		final List<String> messages = new ArrayList<String>();

		@Override
		public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line,
												  int charPositionInLine, String msg, RecognitionException e)
		{
			messages.add(msg);
		}
	}

	private static final class SpyErrorStrategy extends DefaultErrorStrategy {
		int resetCalls;

		@Override
		public void reset(Parser recognizer) {
			resetCalls++;
			super.reset(recognizer);
		}
	}

	private static final class NoOpListener implements ParseTreeListener {
		int enters;
		int exits;

		@Override public void visitTerminal(TerminalNode node) { }
		@Override public void visitErrorNode(ErrorNode node) { }
		@Override public void enterEveryRule(ParserRuleContext ctx) { enters++; }
		@Override public void exitEveryRule(ParserRuleContext ctx) { exits++; }
	}

	@Test
	public void stage1SllSuccessRunsOnceAndRestoresModeAndHandler() {
		ATN atn = buildSllFailLlSucceedAtn();
		// Input [A, B, B, EOF]: alt 1 (A B) in 'a', then B EOF in 's' -> SLL succeeds on pass 1.
		CommonTokenStream tokens = streamOf(1, 2, 2);
		final ParserInterpreter parser = createParser(atn, tokens);
		RecordingErrorListener errors = new RecordingErrorListener();
		parser.removeErrorListeners();
		parser.addErrorListener(errors);
		SpyErrorStrategy prevHandler = new SpyErrorStrategy();
		parser.setErrorHandler(prevHandler);

		final List<PredictionMode> seenModes = new ArrayList<PredictionMode>();
		final List<Boolean> seenSyncRequired = new ArrayList<Boolean>();
		ParserRuleContext tree = parser.parseTwoStage(new Supplier<ParserRuleContext>() {
			@Override
			public ParserRuleContext get() {
				seenModes.add(parser.getInterpreter().getPredictionMode());
				seenSyncRequired.add(parser.getErrorHandler().isSyncRequired());
				return parser.parse(0);
			}
		});

		assertNotNull(tree);
		assertEquals("Stage 1 should succeed without retrying", 1, seenModes.size());
		assertEquals(PredictionMode.SLL, seenModes.get(0));
		assertEquals(Boolean.FALSE, seenSyncRequired.get(0));
		assertEquals("mode must be restored to LL in finally", PredictionMode.LL, parser.getInterpreter().getPredictionMode());
		assertSame("error handler must be restored in finally", prevHandler, parser.getErrorHandler());
		assertEquals(0, prevHandler.resetCalls);
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		assertTrue(errors.messages.isEmpty());
	}

	@Test
	public void stage1SllFailureFailsOverSilentlyToStage2LLWithBitIdenticalTree() {
		ATN atn = buildSllFailLlSucceedAtn();
		// Input [A, B, EOF]: SLL picks alt 1 (A B) and fails on match(B); LL picks alt 2 (A) and succeeds.
		CommonTokenStream refTokens = streamOf(1, 2);
		ParserInterpreter refParser = createParser(atn, refTokens);
		refParser.removeErrorListeners();
		String expectedTree = refParser.parse(0).toStringTree(refParser);

		CommonTokenStream tokens = streamOf(1, 2);
		final ParserInterpreter parser = createParser(atn, tokens);
		RecordingErrorListener errors = new RecordingErrorListener();
		parser.removeErrorListeners();
		parser.addErrorListener(errors);
		SpyErrorStrategy prevHandler = new SpyErrorStrategy();
		parser.setErrorHandler(prevHandler);

		final List<PredictionMode> seenModes = new ArrayList<PredictionMode>();
		ParserRuleContext tree = parser.parseTwoStage(new Supplier<ParserRuleContext>() {
			@Override
			public ParserRuleContext get() {
				seenModes.add(parser.getInterpreter().getPredictionMode());
				return parser.parse(0);
			}
		});

		assertEquals(Arrays.asList(PredictionMode.SLL, PredictionMode.LL), seenModes);
		assertEquals(expectedTree, tree.toStringTree(parser));
		assertEquals("Stage 1 bail must not emit syntax errors", 0, errors.messages.size());
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		assertEquals(PredictionMode.LL, parser.getInterpreter().getPredictionMode());
		assertSame(prevHandler, parser.getErrorHandler());
		assertEquals("prevHandler.reset(parser) must run before Stage 2", 1, prevHandler.resetCalls);
	}

	@Test
	public void stage2FailoverOnUninitializedStreamWithLeadingHiddenTokens() {
		ATN atn = buildSllFailLlSucceedAtn();
		List<Token> raw = new ArrayList<Token>();
		CommonToken ws = new CommonToken(1, " ");
		ws.setChannel(Token.HIDDEN_CHANNEL);
		ws.setTokenIndex(0);
		raw.add(ws);
		CommonToken tokA = new CommonToken(1, "A");
		tokA.setTokenIndex(1);
		raw.add(tokA);
		CommonToken tokB = new CommonToken(2, "B");
		tokB.setTokenIndex(2);
		raw.add(tokB);
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(3);
		raw.add(eof);

		CommonTokenStream tokens = new CommonTokenStream(new ListTokenSource(raw));
		assertEquals("fresh CommonTokenStream starts at index -1", -1, tokens.index());
		final ParserInterpreter parser = createParser(atn, tokens);
		parser.removeErrorListeners();
		ParserRuleContext tree = parser.parseTwoStage(new Supplier<ParserRuleContext>() {
			@Override
			public ParserRuleContext get() {
				return parser.parse(0);
			}
		});
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		assertEquals("A", tree.start.getText());
	}

	@Test
	public void genuineSyntaxErrorReportsExactlyOnceInStage2() {
		ATN atn = buildSllFailLlSucceedAtn();
		// Input [B, EOF]: NoViableAltException in decision 0 triggers _recover (reportError + recover).
		CommonTokenStream tokens = streamOf(2);
		final ParserInterpreter parser = createParser(atn, tokens);
		RecordingErrorListener errors = new RecordingErrorListener();
		parser.removeErrorListeners();
		parser.addErrorListener(errors);

		final AtomicInteger attempts = new AtomicInteger();
		parser.parseTwoStage(new Supplier<ParserRuleContext>() {
			@Override
			public ParserRuleContext get() {
				attempts.incrementAndGet();
				return parser.parse(0);
			}
		});

		assertEquals(2, attempts.get());
		assertEquals("Stage 1 must suppress reportError; Stage 2 reports authentic errors once",
			parser.getNumberOfSyntaxErrors(), errors.messages.size());
		assertTrue("genuine invalid input must report at least one error in Stage 2",
			parser.getNumberOfSyntaxErrors() >= 1);
		assertEquals(PredictionMode.LL, parser.getInterpreter().getPredictionMode());
	}

	@Test
	public void stage2ResetPreservesNonZeroStartIndexAndResetsAllParserFields() {
		ATN atn = buildSllFailLlSucceedAtn();
		// Prefix [B, B] at indices 0..1; parse starts at non-zero startIdx = 2 ([A, B, EOF]).
		CommonTokenStream tokens = streamOf(2, 2, 1, 2);
		final ParserInterpreter parser = createParser(atn, tokens);
		parser.removeErrorListeners();
		SpyErrorStrategy prevHandler = new SpyErrorStrategy();
		parser.setErrorHandler(prevHandler);
		parser._syntaxErrors = 3; // pre-existing error count must be restored before Stage 2
		tokens.seek(2);

		final AtomicInteger attempt = new AtomicInteger();
		String result = parser.parseTwoStage(new Supplier<String>() {
			@Override
			public String get() {
				int n = attempt.incrementAndGet();
				if (n == 1) {
					// Dirty every parser field before bailing via recoverInline.
					parser._ctx = new ParserRuleContext();
					parser.matchedEOF = true;
					parser.errorRecoveryMode = true;
					parser.lastConsumed = parser._input.LT(1);
					parser._syntaxErrors = 99;
					parser.setState(42);
					parser._precedenceStack.push(7);
					parser._input.consume(); // advance past startIdx=2 to 3
					parser.getErrorHandler().recoverInline(parser);
					return "unreachable";
				}
				assertNull("_ctx must be reset to null", parser._ctx);
				assertFalse("matchedEOF must be reset", parser.matchedEOF);
				assertFalse("errorRecoveryMode must be reset", parser.errorRecoveryMode);
				assertNull("lastConsumed must be reset", parser.lastConsumed);
				assertEquals("_syntaxErrors must be restored to prevSyntaxErrors", 3, parser._syntaxErrors);
				assertEquals("state must be reset to -1", -1, parser.getState());
				assertEquals("_precedenceStack must be reset to [0]", 0, parser.getPrecedence());
				assertEquals("_input must seek back to non-zero startIdx (not 0!)", 2, parser._input.index());
				assertEquals(1, prevHandler.resetCalls);
				return parser.parse(0).toStringTree(parser);
			}
		});

		assertEquals(2, attempt.get());
		assertNotNull(result);
		assertEquals(PredictionMode.LL, parser.getInterpreter().getPredictionMode());
		assertSame(prevHandler, parser.getErrorHandler());
	}

	@Test
	public void userParseCancellationExceptionAndRuntimeExceptionPropagateWithoutRetry() {
		ATN atn = buildSllFailLlSucceedAtn();
		CommonTokenStream tokens = streamOf(1, 2, 2);
		final ParserInterpreter parser = createParser(atn, tokens);
		ANTLRErrorStrategy prevHandler = parser.getErrorHandler();

		final ParseCancellationException userPce = new ParseCancellationException("user-cancel");
		final AtomicInteger pceAttempts = new AtomicInteger();
		try {
			parser.parseTwoStage(new Supplier<String>() {
				@Override
				public String get() {
					pceAttempts.incrementAndGet();
					throw userPce;
				}
			});
			fail("user ParseCancellationException must propagate");
		}
		catch (ParseCancellationException caught) {
			assertSame(userPce, caught);
		}
		assertEquals("user ParseCancellationException must never trigger Stage-2 retry", 1, pceAttempts.get());
		assertEquals(PredictionMode.LL, parser.getInterpreter().getPredictionMode());
		assertSame(prevHandler, parser.getErrorHandler());

		final IllegalStateException userIse = new IllegalStateException("boom");
		try {
			parser.parseTwoStage(new Supplier<String>() {
				@Override
				public String get() {
					throw userIse;
				}
			});
			fail();
		}
		catch (IllegalStateException caught) {
			assertSame(userIse, caught);
		}
		assertEquals(PredictionMode.LL, parser.getInterpreter().getPredictionMode());
		assertSame(prevHandler, parser.getErrorHandler());
	}

	@Test
	public void stage1SkippedOnAllFiveEligibilityGuardsPlusNullChecks() {
		ATN atn = buildSllFailLlSucceedAtn();
		CommonTokenStream tokens = streamOf(1, 2, 2);
		final ParserInterpreter parser = createParser(atn, tokens);

		// 0. null supplier -> NullPointerException
		try {
			parser.parseTwoStage(null);
			fail("null entryRule must throw NPE");
		}
		catch (NullPointerException expected) {
			// expected
		}

		// 1. Re-entrant (_ctx != null)
		parser._ctx = new ParserRuleContext();
		assertStage1Skipped(parser, PredictionMode.LL);
		parser._ctx = null;

		// 2a. Active ParseTreeListener
		NoOpListener listener = new NoOpListener();
		parser.addParseListener(listener);
		assertStage1Skipped(parser, PredictionMode.LL);
		parser.removeParseListener(listener);
		// Now _parseListeners is empty: Stage 1 SHOULD engage!
		final List<PredictionMode> modesAfterRemove = new ArrayList<PredictionMode>();
		parser.parseTwoStage(new Supplier<String>() {
			@Override
			public String get() {
				modesAfterRemove.add(parser.getInterpreter().getPredictionMode());
				return "ok";
			}
		});
		assertEquals(Arrays.asList(PredictionMode.SLL), modesAfterRemove);

		// Empty non-null _parseListeners list: Stage 1 SHOULD engage!
		parser._parseListeners = new ArrayList<ParseTreeListener>();
		final List<PredictionMode> modesWithEmptyList = new ArrayList<PredictionMode>();
		parser.parseTwoStage(new Supplier<String>() {
			@Override
			public String get() {
				modesWithEmptyList.add(parser.getInterpreter().getPredictionMode());
				return "ok";
			}
		});
		assertEquals(Arrays.asList(PredictionMode.SLL), modesWithEmptyList);
		parser._parseListeners = null;

		// 2b. Active TraceListener (setTrace(true))
		parser.setTrace(true);
		assertStage1Skipped(parser, PredictionMode.LL);
		assertTrue("tracer must remain enabled", parser.isTrace());
		parser.setTrace(false);

		// 3. Non-base ParserATNSimulator (setProfile(true) installs ProfilingATNSimulator)
		parser.setProfile(true);
		assertStage1Skipped(parser, PredictionMode.LL);
		parser.setProfile(false);

		// 4. prevMode != PredictionMode.LL (SLL and LL_EXACT_AMBIG_DETECTION)
		parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
		assertStage1Skipped(parser, PredictionMode.SLL);
		parser.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertStage1Skipped(parser, PredictionMode.LL_EXACT_AMBIG_DETECTION);
		parser.getInterpreter().setPredictionMode(PredictionMode.LL);

		// 5. reportAmbiguities == true
		parser.getInterpreter().reportAmbiguities = true;
		assertStage1Skipped(parser, PredictionMode.LL);
		parser.getInterpreter().reportAmbiguities = false;

		// 6. _input == null and _interp == null
		parser.setInputStream(null);
		assertStage1Skipped(parser, PredictionMode.LL);
		parser.setInputStream(tokens);

		ParserATNSimulator savedInterp = parser.getInterpreter();
		parser.setInterpreter(null);
		assertEquals("direct", parser.parseTwoStage(new Supplier<String>() {
			@Override
			public String get() {
				assertNull(parser.getInterpreter());
				return "direct";
			}
		}));
		parser.setInterpreter(savedInterp);
	}

	@Test
	public void silentBailStrategyStatelessContractAndOffsetHelpers() {
		ATN atn = buildSllFailLlSucceedAtn();
		CommonTokenStream tokens = streamOf(1, 2, 2);
		ParserInterpreter parser = createParser(atn, tokens);

		ParserErrorDispatchSupport.SilentBailErrorStrategy strat =
			ParserErrorDispatchSupport.SilentBailErrorStrategy.INSTANCE;
		assertFalse(strat.isSyncRequired());
		assertFalse(strat.isReportMatchRequired());
		assertFalse(strat.inErrorRecoveryMode(parser));
		strat.reset(parser);
		strat.reportMatch(parser);
		strat.sync(parser);
		RecordingErrorListener errors = new RecordingErrorListener();
		parser.removeErrorListeners();
		parser.addErrorListener(errors);
		strat.reportError(parser, new InputMismatchException(parser));
		assertTrue(errors.messages.isEmpty());

		try {
			strat.recover(parser, new InputMismatchException(parser));
			fail();
		}
		catch (ParserErrorDispatchSupport.TwoStageBailException bail) {
			assertSame(bail, bail.fillInStackTrace());
			assertEquals(0, bail.getStackTrace().length);
		}

		// Verify extracted ParserErrorDispatchSupport helpers (reset, setInputStream, createErrorNode, listeners)
		NoOpListener listener = new NoOpListener();
		parser.addParseListener(listener);
		ParserRuleContext tree = parser.parse(0);
		assertTrue(listener.enters > 0);
		assertEquals(listener.enters, listener.exits);
		ErrorNode errNode = parser.createErrorNode(tree, tokens.get(0));
		assertSame(tree, errNode.getParent());
		parser.reset();
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		assertNull(parser.getContext());
	}

	private static void assertStage1Skipped(final ParserInterpreter parser, final PredictionMode expectedMode) {
		final ANTLRErrorStrategy expectedHandler = parser.getErrorHandler();
		assertEquals("direct", parser.parseTwoStage(new Supplier<String>() {
			@Override
			public String get() {
				assertEquals(expectedMode, parser.getInterpreter().getPredictionMode());
				assertSame(expectedHandler, parser.getErrorHandler());
				return "direct";
			}
		}));
	}
}
