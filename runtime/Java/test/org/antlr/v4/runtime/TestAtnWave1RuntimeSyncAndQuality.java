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
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Args;
import org.antlr.v4.runtime.misc.InterpreterDataReader;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;
import org.junit.Test;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 verification suite for runtime-atn slices in package
 * {@code org.antlr.v4.runtime}: fused {@code _syncPredict} ({@code ATN-P1}),
 * {@code _syncPredictDeferred}/{@code _initRecContext} ({@code ATN-P3}),
 * weak/soft {@code IdentityCacheSlot} &amp; {@code bypassAltsClassCache}
 * ({@code ATN-Q1}), and {@code Utils}/{@code InterpreterDataReader}/
 * {@code Args}/{@code ProxyErrorListener}/{@code ResilientErrorStrategy}/
 * {@code BoundedRepairErrorStrategy} hardening ({@code ATN-Q2}).
 */
public class TestAtnWave1RuntimeSyncAndQuality {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'" },
		new String[] { null, "A", "B", "C" });
	private static final String[] RULE_NAMES = { "r" };

	/**
	 * Builds a parser ATN with:
	 * - Decision 0: non-nullable choice {@code 'a' | 'b'}
	 * - Decision 1: nullable star loop {@code ('a')*} followed by {@code 'c' EOF}
	 */
	private static ATN buildSyncTestAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState rStart = new RuleStartState();
		rStart.ruleIndex = 0;
		RuleStopState rStop = new RuleStopState();
		rStop.ruleIndex = 0;
		rStart.stopState = rStop;
		atn.addState(rStart); // 0
		atn.addState(rStop);  // 1

		// Decision 0: non-nullable ('a' | 'b')
		BasicBlockStartState d0 = new BasicBlockStartState();
		d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState();
		d0End.ruleIndex = 0;
		d0.endState = d0End;
		d0End.startState = d0;
		BasicState a1 = new BasicState();
		a1.ruleIndex = 0;
		BasicState a2 = new BasicState();
		a2.ruleIndex = 0;
		atn.addState(d0);    // 2
		atn.addState(a1);    // 3
		atn.addState(a2);    // 4
		atn.addState(d0End); // 5
		atn.defineDecisionState(d0); // decision 0

		// Decision 1: nullable ('a')* followed by 'c'
		StarLoopEntryState d1 = new StarLoopEntryState();
		d1.ruleIndex = 0;
		StarBlockStartState sb = new StarBlockStartState();
		sb.ruleIndex = 0;
		BlockEndState sbEnd = new BlockEndState();
		sbEnd.ruleIndex = 0;
		sb.endState = sbEnd;
		sbEnd.startState = sb;
		StarLoopbackState lb = new StarLoopbackState();
		lb.ruleIndex = 0;
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		d1.loopBackState = lb;
		le.loopBackState = lb;
		BasicState loopBody = new BasicState();
		loopBody.ruleIndex = 0;
		BasicState afterLoop = new BasicState();
		afterLoop.ruleIndex = 0;
		atn.addState(d1);        // 6
		atn.addState(sb);        // 7
		atn.addState(loopBody);  // 8
		atn.addState(sbEnd);     // 9
		atn.addState(lb);        // 10
		atn.addState(le);        // 11
		atn.addState(afterLoop); // 12
		atn.defineDecisionState(d1); // decision 1

		rStart.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1));
		d0.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(d0End, TOK_A));
		a2.addTransition(new AtomTransition(d0End, TOK_B));
		d0End.addTransition(new EpsilonTransition(d1));

		d1.addTransition(new EpsilonTransition(sb));
		d1.addTransition(new EpsilonTransition(le));
		sb.addTransition(new EpsilonTransition(loopBody));
		loopBody.addTransition(new AtomTransition(sbEnd, TOK_A));
		sbEnd.addTransition(new EpsilonTransition(lb));
		lb.addTransition(new EpsilonTransition(d1));
		le.addTransition(new EpsilonTransition(rStop));

		atn.ruleToStartState = new RuleStartState[] { rStart };
		atn.ruleToStopState = new RuleStopState[] { rStop };
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0), new DFA(d1, 1) };
		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.clearDFA();
		return atn;
	}

	private static CommonTokenStream streamOf(int... types) {
		final List<Token> tokens = new ArrayList<Token>();
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], VOCAB.getDisplayName(types[i]));
			t.setTokenIndex(i);
			tokens.add(t);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		tokens.add(eof);
		return new CommonTokenStream(new ListTokenSource(tokens));
	}

	private static final class MiniParser extends Parser {
		private final ATN atn;
		private final Vocabulary vocab;
		private final String[] rules;
		private String serialized;

		MiniParser(ATN atn, TokenStream input) {
			this(atn, input, VOCAB, RULE_NAMES, null);
		}

		MiniParser(ATN atn, TokenStream input, Vocabulary vocab, String[] rules, String serialized) {
			super(input);
			this.atn = atn;
			this.vocab = vocab;
			this.rules = rules;
			this.serialized = serialized;
			this._interp = new ParserATNSimulator(this, atn);
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() { return new String[] { null, "'a'", "'b'", "'c'" }; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String[] getRuleNames() { return rules; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String getSerializedATN() { return serialized; }
	}

	@Test
	public void testSyncPredictDefaultResilientBailAndCustomParity() {
		ATN atn = buildSyncTestAtn();
		int d0State = atn.decisionToState.get(0).stateNumber;
		int d1State = atn.decisionToState.get(1).stateNumber;

		// 1. Seed LL(1) table via initial slow prediction, then exercise LL sync paths
		MiniParser p = new MiniParser(atn, streamOf(TOK_A, TOK_C));
		p.removeErrorListeners();
		ParserRuleContext ctx = new ParserRuleContext();
		p.enterRule(ctx, 0, 0);

		// Decision 0 non-nullable hit (alt 1) clears pre-latched nextTokensContext
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		des.nextTokensContext = ctx;
		des.nextTokensState = d1State;
		assertEquals(1, p._syncPredict(d0State, 0));
		assertNull(des.nextTokensContext);
		assertEquals(ATNState.INVALID_STATE_NUMBER, des.nextTokensState);

		// Second call after static LL(1) seeds are published hits the non-nullable b > 0 fast path
		des.nextTokensContext = ctx;
		des.nextTokensState = d1State;
		assertEquals(1, p._syncPredict(d0State, 0));
		assertNull(des.nextTokensContext);

		// Nullable decision 1 exit on 'c' latches nextTokensContext = ctx, nextTokensState = d1State
		p.setInputStream(streamOf(TOK_C));
		p.enterRule(ctx, 0, 0);
		assertEquals(2, p._syncPredict(d1State, 1));
		assertSame(ctx, des.nextTokensContext);
		assertEquals(d1State, des.nextTokensState);

		// Subsequent nullable exit preserves already-latched context
		ParserRuleContext childCtx = new ParserRuleContext(ctx, d1State);
		p.enterRule(childCtx, 0, 0);
		assertEquals(2, p._syncPredict(d1State, 1));
		assertSame(ctx, des.nextTokensContext);

		// Nullable decision 1 enter on 'a' clears nextTokensContext
		p.setInputStream(streamOf(TOK_A, TOK_C));
		p.enterRule(ctx, 0, 0);
		des.nextTokensContext = ctx;
		des.nextTokensState = d1State;
		assertEquals(1, p._syncPredict(d1State, 1));
		assertNull(des.nextTokensContext);

		// Syntax error on non-nullable decision 0 ('c' followed by 'a') triggers single-token deletion
		// via des.syncFast BEFORE adaptivePredict runs!
		p.setInputStream(streamOf(TOK_C, TOK_A));
		p.enterRule(ctx, 0, 0);
		assertEquals(1, p._syncPredict(d0State, 0));
		assertEquals(TOK_A, p._input.LA(1));

		// Unrecoverable syntax error on non-nullable decision 0 ('c', 'c') throws InputMismatchException
		p.setInputStream(streamOf(TOK_C, TOK_C));
		p.enterRule(ctx, 0, 0);
		try {
			p._syncPredict(d0State, 0);
			fail("Expected InputMismatchException from syncFast");
		}
		catch (InputMismatchException expected) {
			assertEquals(TOK_C, expected.getOffendingToken().getType());
		}

		// ResilientErrorStrategy (!des.isBaseStrategy) must preserve onLatchNextTokens/onClearNextTokens
		MiniParser rp = new MiniParser(atn, streamOf(TOK_C));
		rp.removeErrorListeners();
		ResilientErrorStrategy res = new ResilientErrorStrategy();
		rp.setErrorHandler(res);
		rp.enterRule(ctx, 0, 0);
		assertEquals(2, rp._syncPredict(d1State, 1));
		assertSame(ctx, res.nextTokensContext);
		assertEquals(d1State, res.nextTokensState);

		// BailErrorStrategy (two-stage SLL fastNoSyncHandler) bypasses syncPredictSlow completely
		MiniParser bp = new MiniParser(atn, streamOf(TOK_B));
		bp.setErrorHandler(new BailErrorStrategy());
		bp.enterRule(ctx, 0, 0);
		assertEquals(2, bp._syncPredict(d0State, 0));

		// Error recovery mode bypasses fused sync probe cleanly
		p.setInputStream(streamOf(TOK_A));
		p.enterRule(ctx, 0, 0);
		des.beginErrorCondition(p);
		assertEquals(1, p._syncPredict(d0State, 0));
		des.endErrorCondition(p);

		// Custom non-DefaultErrorStrategy fallback (syncSlowFallback)
		final int[] syncCalls = { 0 };
		p.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser recognizer) {}
			@Override public Token recoverInline(Parser recognizer) { return recognizer.getCurrentToken(); }
			@Override public void recover(Parser recognizer, RecognitionException e) {}
			@Override public void sync(Parser recognizer) { syncCalls[0]++; }
			@Override public boolean inErrorRecoveryMode(Parser recognizer) { return false; }
			@Override public void reportMatch(Parser recognizer) {}
			@Override public void reportError(Parser recognizer, RecognitionException e) {}
		});
		p.setInputStream(streamOf(TOK_A));
		p.enterRule(ctx, 0, 0);
		assertEquals(1, p._syncPredict(d0State, 0));
		assertEquals(1, syncCalls[0]);
	}

	@Test
	public void testSyncPredictDeferredInitRecAndDeferredSwapHelpers() {
		ATN atn = buildSyncTestAtn();
		int d0State = atn.decisionToState.get(0).stateNumber;
		int d1State = atn.decisionToState.get(1).stateNumber;

		MiniParser p = new MiniParser(atn, streamOf(TOK_A, TOK_C));
		p.removeErrorListeners();
		ParserRuleContext root = new ParserRuleContext();
		p.enterRule(root, 0, 0);
		// Seed LL(1)
		assertEquals(1, p._syncPredict(d0State, 0));

		// _syncPredictDeferred with DefaultErrorStrategy (fast sync OK -> returns alt)
		assertEquals(1, p._syncPredictDeferred(d0State, 0));
		// _syncPredictDeferred with syntax error (fast sync fails -> returns 0)
		p.setInputStream(streamOf(TOK_C));
		assertEquals(0, p._syncPredictDeferred(d0State, 0));
		// _syncPredictDeferred with BailErrorStrategy (fastNoSyncHandler)
		p.setErrorHandler(new BailErrorStrategy());
		p.setInputStream(streamOf(TOK_B));
		assertEquals(2, p._syncPredictDeferred(d0State, 0));

		// _initRecContext clears lastConsumed at root (parent == null) and preserves it at child (parent != null)
		p.setInputStream(streamOf(TOK_A, TOK_B));
		Token tokA = p._input.LT(1);
		p.lastConsumed = tokA;
		ParserRuleContext recRoot = new ParserRuleContext();
		p._enterRecAlt(recRoot, d0State);
		assertNull(p.lastConsumed);
		assertSame(recRoot, p._ctx);

		p.lastConsumed = tokA;
		ParserRuleContext recChild = new ParserRuleContext(recRoot, d0State);
		p._enterRecAlt(recChild, d0State);
		assertSame(tokA, p.lastConsumed);
		assertSame(recChild, p._ctx);

		// Deferred swap & error helpers routed through ParserErrorDispatchSupport
		ParserRuleContext swapped = p._enterRecAlt(recChild, new ParserRuleContext(recRoot, d0State), d0State);
		assertSame(swapped, p._ctx);
		RuleContextWithAltNum defAlt = p._enterDeferredAlt(null, new RuleContextWithAltNum(recRoot, d0State), 0, 0, d0State, 2);
		assertEquals(2, defAlt.getAltNumber());
		RuleContextWithAltNum defSwapped = p._enterDeferredAlt(defAlt, new RuleContextWithAltNum(recRoot, d0State), 0, 0, d0State, 1);
		assertEquals(1, defSwapped.getAltNumber());
		p.setState(d1State);
		ParserRuleContext errCtx = p._enterDeferredError(new ParserRuleContext(recRoot, d0State), 0, 0);
		assertEquals(d1State, p.getState());
		assertSame(errCtx, p._ctx);
	}

	@Test
	public void testWeakSoftIdentityCacheSlotAndBypassAtnCache() {
		ATN atn = buildSyncTestAtn();
		String serialized = org.antlr.v4.runtime.atn.ATNSerializer.getSerializedAsString(atn, Collections.singletonList("r"));

		// 1. Verify weak key/value IdentityCacheSlot CAS-refreshes cleared refs without degrading to DYNAMIC
		Recognizer.IdentityCacheSlot slot = new Recognizer.IdentityCacheSlot(null);
		Object keyA = new Object();
		Object valA = new Object();
		slot.publishOrRefresh(null, keyA, valA, false);
		assertTrue(slot.state instanceof Recognizer.IdentityCacheSlot.Entry);
		Recognizer.IdentityCacheSlot.Entry e1 = (Recognizer.IdentityCacheSlot.Entry) slot.state;
		assertTrue(e1.keyRef instanceof WeakReference);
		assertTrue(e1.valueRef instanceof WeakReference);
		assertSame(keyA, e1.keyRef.get());
		assertSame(valA, e1.valueRef.get());

		// Simulate GC clearing valueRef -> publishOrRefresh with same key replaces entry instead of DYNAMIC
		e1.valueRef.clear();
		Object valA2 = new Object();
		slot.publishOrRefresh(e1, keyA, valA2, true);
		assertTrue(slot.state instanceof Recognizer.IdentityCacheSlot.Entry);
		Recognizer.IdentityCacheSlot.Entry e2 = (Recognizer.IdentityCacheSlot.Entry) slot.state;
		assertTrue(e2.valueRef instanceof SoftReference);
		assertSame(valA2, e2.valueRef.get());

		// Simulate GC clearing keyRef -> publishOrRefresh replaces entry instead of DYNAMIC
		e2.keyRef.clear();
		Object keyB = new Object();
		slot.publishOrRefresh(e2, keyB, valA2, false);
		assertTrue(slot.state instanceof Recognizer.IdentityCacheSlot.Entry);
		assertSame(keyB, ((Recognizer.IdentityCacheSlot.Entry) slot.state).keyRef.get());

		// Same live key in markDynamicIfDistinctKey preserves Entry (does not degrade to DYNAMIC)
		slot.markDynamicIfDistinctKey(slot.state, keyB);
		assertTrue(slot.state instanceof Recognizer.IdentityCacheSlot.Entry);

		// Distinct live key transitions monotonically to DYNAMIC
		Object keyC = new Object();
		slot.markDynamicIfDistinctKey(slot.state, keyC);
		assertSame(Recognizer.IdentityCacheSlot.DYNAMIC, slot.state);
		slot.markDynamicIfDistinctKey(slot.state, keyC);
		assertSame(Recognizer.IdentityCacheSlot.DYNAMIC, slot.state);
		slot.publishOrRefresh(slot.state, keyC, valA2, false);
		assertSame(Recognizer.IdentityCacheSlot.DYNAMIC, slot.state);

		// 2. End-to-end Recognizer.getTokenTypeMap / getRuleIndexMap / Parser.getATNWithBypassAlts
		MiniParser p1 = new MiniParser(atn, streamOf(TOK_A), VOCAB, RULE_NAMES, serialized);
		Map<String, Integer> tt1 = p1.getTokenTypeMap();
		Map<String, Integer> tt2 = p1.getTokenTypeMap();
		assertSame(tt1, tt2);
		assertEquals(Integer.valueOf(TOK_A), tt1.get("A"));

		Map<String, Integer> ri1 = p1.getRuleIndexMap();
		Map<String, Integer> ri2 = p1.getRuleIndexMap();
		assertSame(ri1, ri2);
		assertEquals(Integer.valueOf(0), ri1.get("r"));

		ATN bypass1 = p1.getATNWithBypassAlts();
		ATN bypass2 = p1.getATNWithBypassAlts();
		assertSame(bypass1, bypass2);
		assertNotNull(bypass1.ruleToTokenType);

		// Different serialized ATN string with same parser class triggers dynamic bypass cache path
		MiniParser p2 = new MiniParser(atn, streamOf(TOK_A), VOCAB, RULE_NAMES, serialized + "");
		ATN bypass3 = p2.getATNWithBypassAlts();
		assertSame(bypass1, bypass3);
	}

	@Test
	public void testUtilsWriteFileInterpreterDataReaderAndNullChecks() throws Exception {
		File tmpDir = Files.createTempDirectory("antlr4-wave1-q2-").toFile();
		try {
			// Utils.writeFile valid + unsupported charset (no FD leak, file still deletable)
			File okFile = new File(tmpDir, "ok.txt");
			Utils.writeFile(okFile.getPath(), "hello-utf8", "UTF-8");
			assertEquals("hello-utf8", new String(Files.readAllBytes(okFile.toPath()), StandardCharsets.UTF_8));

			File defFile = new File(tmpDir, "def.txt");
			Utils.writeFile(defFile.getPath(), "default-enc", null);
			assertEquals("default-enc", new String(Files.readAllBytes(defFile.toPath())));

			File badEnc = new File(tmpDir, "bad-enc.txt");
			try {
				Utils.writeFile(badEnc.getPath(), "x", "NO_SUCH_CHARSET_XYZ");
				fail("Expected UnsupportedEncodingException");
			}
			catch (UnsupportedEncodingException expected) {
				// fos must be closed even on OutputStreamWriter constructor throw
			}
			assertTrue(badEnc.delete());

			// InterpreterDataReader null-safety on empty & truncated .interp files
			String[] badPayloads = {
				"",
				"token literal names:\n'a'\n",
				"token literal names:\n'a'\n\ntoken symbolic names:\nA\n",
				"token literal names:\n'a'\n\ntoken symbolic names:\nA\n\nrule names:\nr\n",
				"token literal names:\n'a'\n\ntoken symbolic names:\nA\n\nrule names:\nr\n\nchannel names:\nDEFAULT\n",
				"token literal names:\n'a'\n\ntoken symbolic names:\nA\n\nrule names:\nr\n\n\natn:\n"
			};
			for (int i = 0; i < badPayloads.length; i++) {
				File f = new File(tmpDir, "bad-" + i + ".interp");
				Files.write(f.toPath(), badPayloads[i].getBytes(StandardCharsets.UTF_8));
				try {
					InterpreterDataReader.parseFile(f.getPath());
					fail("Expected RuntimeException for truncated payload #" + i);
				}
				catch (NullPointerException npe) {
					fail("Must throw RuntimeException('Unexpected data entry'), not NPE for payload #" + i);
				}
				catch (RuntimeException expected) {
					assertEquals("Unexpected data entry", expected.getMessage());
				}
			}

			// Args.notNull / ProxyErrorListener / ParserDiagnostics requireNonNull checks
			Args.notNull("ok", "non-null");
			try {
				Args.notNull("paramX", null);
				fail("Expected NPE");
			}
			catch (NullPointerException expected) {
				assertEquals("paramX cannot be null.", expected.getMessage());
			}
			try {
				new ProxyErrorListener<Token>(null);
				fail("Expected NPE");
			}
			catch (NullPointerException expected) {
				assertEquals("delegates", expected.getMessage());
			}
			MiniParser p = new MiniParser(buildSyncTestAtn(), streamOf(TOK_A));
			try {
				p.addParseListener(null);
				fail("Expected NPE");
			}
			catch (NullPointerException expected) {
				assertEquals("listener", expected.getMessage());
			}
			try {
				p.parseTwoStage(null);
				fail("Expected NPE");
			}
			catch (NullPointerException expected) {
				assertEquals("entryRule", expected.getMessage());
			}
		}
		finally {
			File[] files = tmpDir.listFiles();
			if (files != null) {
				for (File f : files) {
					f.delete();
				}
			}
			tmpDir.delete();
		}
	}

	@Test
	public void testResilientAndBoundedRepairDeduplicatedSyncAndReporting() {
		ATN atn = buildSyncTestAtn();
		int d0State = atn.decisionToState.get(0).stateNumber;
		int d1State = atn.decisionToState.get(1).stateNumber;

		final List<String> messages = new ArrayList<String>();
		BaseErrorListener capture = new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg, RecognitionException e) {
				messages.add(msg);
			}
		};

		// BoundedRepairErrorStrategy.sync fast path (probe > 0 clear & probe == 0 latch) + catalog reporting
		BoundedRepairErrorStrategy br = new BoundedRepairErrorStrategy(false, null, new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "CAT:" + ctx.getSiteKind();
			}
		});
		MiniParser p = new MiniParser(atn, streamOf(TOK_A, TOK_C));
		p.removeErrorListeners();
		p.addErrorListener(capture);
		p.setErrorHandler(br);
		ParserRuleContext ctx = new ParserRuleContext();
		p.enterRule(ctx, d1State, 0);

		// probe == 0 on 'c' at nullable d1 latches nextTokensContext (and preserves when already latched)
		p.setInputStream(streamOf(TOK_C));
		p.enterRule(ctx, d1State, 0);
		br.sync(p);
		assertSame(ctx, br.nextTokensContext);
		assertEquals(d1State, br.nextTokensState);
		br.sync(p);
		assertSame(ctx, br.nextTokensContext);

		// probe > 0 on 'a' at d0 clears nextTokensContext
		p.setInputStream(streamOf(TOK_A));
		p.enterRule(ctx, d0State, 0);
		br.sync(p);
		assertNull(br.nextTokensContext);

		// ResilientErrorStrategy.sync covers tryResilientFastSync probe == 0, probe > 0, and probe < 0
		ResilientErrorStrategy rs = new ResilientErrorStrategy();
		p.setErrorHandler(rs);
		p.setInputStream(streamOf(TOK_C));
		p.enterRule(ctx, d1State, 0);
		rs.sync(p);
		assertSame(ctx, rs.nextTokensContext);
		p.setInputStream(streamOf(TOK_A));
		p.enterRule(ctx, d0State, 0);
		rs.sync(p);
		assertNull(rs.nextTokensContext);
		p.setInputStream(streamOf(TOK_C, TOK_A));
		p.enterRule(ctx, d0State, 0);
		rs.sync(p);
		assertEquals(TOK_A, p._input.LA(1));
		p.setErrorHandler(br);

		// Catalog returning null falls back to default message cleanly
		br.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext mctx) {
				return null;
			}
		});
		messages.clear();
		p.setInputStream(streamOf(TOK_C));
		p.enterRule(ctx, d0State, 0);
		br.reportMissingToken(p);
		assertEquals(1, messages.size());
		assertTrue(messages.get(0).startsWith("missing "));
		br.endErrorCondition(p);

		// Restore non-null catalog for shared reportUnwantedToken / reportMissingToken tests
		br.setMessageCatalog(new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext mctx) {
				return "CAT:" + mctx.getSiteKind();
			}
		});

		// Shared reportUnwantedToken / reportMissingToken catalog & distance-suppression path
		messages.clear();
		p.setInputStream(streamOf(TOK_C));
		p.enterRule(ctx, d0State, 0);
		br.reportUnwantedToken(p);
		assertEquals(1, messages.size());
		assertEquals("CAT:UNWANTED", messages.get(0));
		// While in error recovery mode, beginReportableError returns false (no duplicate report)
		br.reportMissingToken(p);
		assertEquals(1, messages.size());
		br.endErrorCondition(p);

		br.setMessageCatalog(null);
		br.reportMissingToken(p);
		assertEquals(2, messages.size());
		assertTrue(messages.get(1).startsWith("missing "));
		br.endErrorCondition(p);

		// BoundedRepairErrorStrategy.sync on miss invokes syncAfterMissingSeparatorCheck without double-probing
		p.setInputStream(streamOf(TOK_C, TOK_A));
		p.enterRule(ctx, d0State, 0);
		br.sync(p);
		assertEquals(TOK_A, p._input.LA(1));
		assertFalse(br.inErrorRecoveryMode(p));
	}
}
