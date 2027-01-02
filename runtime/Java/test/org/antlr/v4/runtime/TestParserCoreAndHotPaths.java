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
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.antlr.v4.runtime.ParserTestSupport.AB_VOCAB;
import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.RecordingParseListener;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildSequenceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildTwoRuleChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTokens;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTypes;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.ThrowingAction;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureOut;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link Parser} core APIs, match/consume/sync hot paths,
 * generated-parser hooks, deferred context rollback, trace/trim/profiling,
 * recursion-context management, and warm SLL/ShadowFullDFA parser-ATN paths.
 */
public class TestParserCoreAndHotPaths {

	private static ParserInterpreter simpleInterp(ATN atn, int... types) {
		ParserInterpreter p = new ParserInterpreter("P.g4", AB_VOCAB,
			Collections.singletonList("s"), atn, streamOfTypes(types));
		p.removeErrorListeners();
		return p;
	}

	private static ParserInterpreter initInterp(ATN atn, boolean buildTree, int... types) {
		ParserInterpreter p = simpleInterp(atn, types);
		p.setBuildParseTree(buildTree);
		p.setState(atn.ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		return p;
	}

	private static class ArmingStrategy extends DefaultErrorStrategy {
		int reportMatchCount;
		void arm(Parser rec) { beginErrorCondition(rec); }
		@Override public void reportMatch(Parser r) {
			reportMatchCount++;
			super.reportMatch(r);
		}
	}

	@Test
	public void consumeMatchWildcardEofAndReportMatchContracts() {
		ATN seqAtn = buildSequenceAtn(2, 1);

		// 1. consume(Token) reuses LT(1); cachedLT1 preserved across no-consume seek; exitRule uses lastConsumed or LT(-1)
		ParserInterpreter p1 = initInterp(seqAtn, false, 1, 2);
		ParserRuleContext ctx1 = p1.getContext();
		CommonTokenStream cts = (CommonTokenStream) p1.getInputStream();
		Token first = cts.LT(1);
		assertSame(first, cts.cachedLT1());
		cts.seek(cts.index());
		assertSame(first, cts.cachedLT1());
		assertSame(first, p1.consume(first));
		assertSame(first, p1.lastConsumed);
		assertEquals(2, cts.LA(1));
		p1.exitRule();
		assertSame(first, ctx1.stop);

		ParserInterpreter pFallback = initInterp(seqAtn, false, 1, 2);
		ParserRuleContext fbCtx = pFallback.getContext();
		pFallback.getInputStream().consume();
		assertNull(pFallback.lastConsumed);
		pFallback.exitRule();
		assertEquals(1, fbCtx.stop.getType());

		// 2. match(1) attaches TerminalNode; match(EOF) sets matchedEOF without advancing
		ParserInterpreter pMatch = initInterp(seqAtn, true, 1);
		Token matched = pMatch.match(1);
		assertEquals(1, matched.getType());
		assertSame(matched, ((TerminalNode) pMatch.getContext().getChild(0)).getSymbol());

		ParserInterpreter pEof = initInterp(buildSequenceAtn(2, Token.EOF), false);
		assertEquals(Token.EOF, pEof.match(Token.EOF).getType());
		assertTrue(pEof.isMatchedEOF());
		assertEquals(Token.EOF, pEof.getInputStream().LA(1));

		// 3. match/matchWildcard skip reportMatch on healthy path, invoke while recovering
		ParserInterpreter pClean = initInterp(seqAtn, false, 1, 1);
		ArmingStrategy arm = new ArmingStrategy();
		pClean.setErrorHandler(arm);
		assertFalse(pClean.errorRecoveryMode || pClean.reportMatchRequired);
		assertEquals(1, pClean.match(1).getType());
		assertEquals(1, pClean.matchWildcard().getType());
		assertEquals(0, arm.reportMatchCount);

		ParserInterpreter pRec = initInterp(seqAtn, false, 1, 1);
		ArmingStrategy arm2 = new ArmingStrategy();
		pRec.setErrorHandler(arm2);
		arm2.arm(pRec);
		assertEquals(1, pRec.match(1).getType());
		assertEquals(1, arm2.reportMatchCount);
		assertFalse(pRec.errorRecoveryMode);
		arm2.arm(pRec);
		assertEquals(1, pRec.matchWildcard().getType());
		assertEquals(2, arm2.reportMatchCount);
		assertFalse(pRec.errorRecoveryMode);

		// 4. Custom strategy (isReportMatchRequired=true) and interface-default ANTLRErrorStrategy
		ParserInterpreter pCustom = initInterp(seqAtn, true, 1);
		final int[] customRep = { 0 };
		pCustom.setErrorHandler(new DefaultErrorStrategy() {
			@Override public boolean isReportMatchRequired() { return true; }
			@Override public boolean inErrorRecoveryMode(Parser r) { return true; }
			@Override public void reportMatch(Parser r) { customRep[0]++; }
		});
		assertTrue(pCustom.reportMatchRequired);
		Token cm = pCustom.match(1);
		assertEquals(1, customRep[0]);
		assertSame(cm, ((ErrorNode) pCustom.getContext().getChild(0)).getSymbol());

		ParserInterpreter pIface = initInterp(seqAtn, false, 1);
		final int[] ifaceRep = { 0 };
		final DefaultErrorStrategy del = new DefaultErrorStrategy();
		pIface.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser r) { del.reset(r); }
			@Override public Token recoverInline(Parser r) { return del.recoverInline(r); }
			@Override public void recover(Parser r, RecognitionException e) { del.recover(r, e); }
			@Override public void sync(Parser r) { del.sync(r); }
			@Override public boolean inErrorRecoveryMode(Parser r) { return false; }
			@Override public void reportMatch(Parser r) { ifaceRep[0]++; }
			@Override public void reportError(Parser r, RecognitionException e) {}
		});
		assertTrue(pIface.reportMatchRequired);
		pIface.match(1);
		assertEquals(1, ifaceRep[0]);

		// 5. matchWildcard on EOF recovers inline; consume in recovery adds ErrorNode & notifies listeners
		ParserInterpreter pWRec = initInterp(seqAtn, true);
		pWRec.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) {
				CommonToken c = new CommonToken(1, "ins");
				c.setTokenIndex(-1);
				return c;
			}
		});
		assertEquals(-1, pWRec.matchWildcard().getTokenIndex());
		assertTrue(pWRec.getContext().getChild(0) instanceof ErrorNode);

		ParserInterpreter pLis = initInterp(seqAtn, true, 1, 2);
		RecordingParseListener recLis = new RecordingParseListener();
		pLis.addParseListener(recLis);
		pLis.consume();
		assertEquals(Collections.singletonList("T:a"), recLis.events);
		ArmingStrategy arm3 = new ArmingStrategy();
		pLis.setErrorHandler(arm3);
		arm3.arm(pLis);
		Token t2 = pLis.getInputStream().LT(1);
		assertSame(t2, pLis.consume(t2));
		assertEquals(Arrays.asList("T:a", "E:b"), recLis.events);
		assertTrue(pLis.getContext().getChild(1) instanceof ErrorNode);

		// 6. BailErrorStrategy disables generated sync unless subclass overrides isSyncRequired()
		assertTrue(pLis.errorSyncEnabled());
		pLis.setErrorHandler(new BailErrorStrategy());
		assertFalse(pLis.errorSyncEnabled());
		pLis.setErrorHandler(new BailErrorStrategy() {
			@Override public void sync(Parser r) {}
			@Override public boolean isSyncRequired() { return true; }
		});
		assertTrue(pLis.errorSyncEnabled());
	}

	@Test
	public void emptyRootLastConsumedHygieneAndConsumeVerified() {
		CommonToken tokA = tokAt(1, "a", 0), tokB = tokAt(2, "b", 1);
		CommonTokenStream stream = streamOfTokens(tokA, tokB);
		final MiniParser parser = new MiniParser(stream, buildSequenceAtn(2, 1), AB_VOCAB,
			new String[] { "nonEmpty", "emptyRoot", "recRoot" }, false, true);

		// 1. enterRule root entry clears lastConsumed (buildParseTrees=true & false)
		ParserRuleContext first = new ParserRuleContext(null, -1);
		parser.enterRule(first, 0, 0);
		assertSame(tokA, parser.consume());
		parser.exitRule();
		assertSame(tokA, first.stop);
		assertNull(parser.lastConsumed);

		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		assertSame(tokB, parser.lastConsumed);
		stream.seek(0);
		ParserRuleContext emptyOn = new ParserRuleContext(null, -1);
		parser.enterRule(emptyOn, 0, 1);
		assertNull(parser.lastConsumed);
		parser.exitRule();
		assertNull(emptyOn.stop);

		parser.setBuildParseTree(false);
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		stream.seek(0);
		ParserRuleContext emptyOff = new ParserRuleContext(null, -1);
		parser.enterRule(emptyOff, 0, 1);
		assertNull(parser.lastConsumed);
		parser.exitRule();
		assertNull(emptyOff.stop);

		// 2. enterRecursionRule / _enterRecAlt / _enterRecDeferred / enterLeftFactoredRule / reset()
		parser.setBuildParseTree(true);
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		stream.seek(0);
		final ParserRuleContext recRoot = new ParserRuleContext(null, -1);
		final boolean[] sawClean = { false };
		ParseTreeListener probe = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) {}
			@Override public void visitErrorNode(ErrorNode n) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {
				sawClean[0] = (parser.getContext() == recRoot && parser.lastConsumed == null);
			}
			@Override public void exitEveryRule(ParserRuleContext ctx) {}
		};
		parser.addParseListener(probe);
		parser.enterRecursionRule(recRoot, 0, 2, 0);
		assertTrue(sawClean[0]);
		parser.removeParseListener(probe);
		parser.unrollRecursionContexts(null);
		assertNull(recRoot.stop);

		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		stream.seek(0);
		ParserRuleContext recAlt = new ParserRuleContext(null, -1);
		parser._precedenceStack.push(0);
		parser._enterRecAlt(recAlt, 0);
		assertNull(parser.lastConsumed);
		parser.unrollRecursionContexts(null);
		assertNull(recAlt.stop);

		// Non-root _enterRecDeferred preserves open parent's lastConsumed
		ParserRuleContext openRoot = new ParserRuleContext(null, -1);
		parser.enterRule(openRoot, 0, 0);
		parser.consume();
		parser._enterRecDeferred(new ParserRuleContext(openRoot, 0), 0, 2);
		assertSame(tokA, parser.lastConsumed);
		parser._restoreContext(openRoot);
		assertSame(tokA, parser.lastConsumed);
		parser.exitRule();
		assertSame(tokA, openRoot.stop);

		parser.setBuildParseTree(false);
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		stream.seek(0);
		ParserRuleContext lfRoot = new ParserRuleContext(null, -1);
		parser.enterLeftFactoredRule(lfRoot, 0, 1);
		assertNull(parser.lastConsumed);
		parser.exitRule();
		assertNull(lfRoot.stop);

		parser._ctx = null;
		parser.lastConsumed = tokA;
		parser.reset();
		assertNull(parser._ctx);
		assertNull(parser.lastConsumed);

		// 3. _consumeVerified: default enterOuterAlt skips type check; overridden enterOuterAlt delegates to _match
		MiniParser defVer = new MiniParser(streamOfTokens(tokAt(2, "b", 0)), buildSequenceAtn(2, 1), true);
		defVer.setErrorHandler(new BailErrorStrategy());
		defVer.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(2, defVer._consumeVerified(0, 1).getType());

		MiniParser ovVer = new MiniParser(streamOfTokens(tokAt(1, "a", 0), tokAt(2, "b", 1)), buildSequenceAtn(2, 1), true) {
			@Override public void enterOuterAlt(ParserRuleContext localctx, int altNum) {
				super.enterOuterAlt(localctx, altNum);
			}
		};
		ovVer.setErrorHandler(new BailErrorStrategy());
		ovVer.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(1, ovVer._consumeVerified(0, 1).getType());
		try {
			ovVer._consumeVerified(0, 1);
			fail("expected ParseCancellationException");
		}
		catch (ParseCancellationException ex) {
			assertTrue(ex.getCause() instanceof InputMismatchException);
		}
	}

	@Test
	public void generatedHooksSyncDeferredRollbackAndDispatchCache() {
		final ATN atn = buildChoiceAtn(4, 1, 2);
		atn.getStaticSummary();
		final int decState = atn.getDecisionState(0).stateNumber;
		final int a1State = 4;

		// 1. Custom getExpectedTokens & createTerminalNode flags + BufferedTokenStream input
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tokAt(1, "a", 0), tokAt(2, "b", 1))));
		MiniParser customFlags = new MiniParser(bts, atn, true) {
			@Override public IntervalSet getExpectedTokens() { return super.getExpectedTokens(); }
			@Override public TerminalNode createTerminalNode(ParserRuleContext parent, Token t) {
				return new TerminalNodeImpl(t, parent);
			}
		};
		assertFalse(customFlags.isDefaultExpectedTokens());
		customFlags.setErrorHandler(new DefaultErrorStrategy());
		customFlags.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(1, customFlags.consume().getType());

		// 2. Sweep match/set/opt/star/EOF hooks across 3 error-handler modes
		for (int mode = 0; mode < 3; mode++) {
			MiniParser p = new MiniParser(streamOfTypes(1, 2, 1, 2, 1, 1, 2, 1, 2, 2, 1), atn, true);
			p.enterRule(new ParserRuleContext(null, -1), 0, 0);
			DefaultErrorStrategy h = (mode == 1)
				? new DefaultErrorStrategy() { @Override public boolean isReportMatchRequired() { return true; } }
				: new DefaultErrorStrategy();
			p.setErrorHandler(h);
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p.matchWildcard().getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(2, p._match(a1State, 2).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p._consume(a1State).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(2, p._matchSet(p.getInputStream().LT(1), true).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p._matchSet2(a1State, 1, 2).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p._matchSet2(a1State, 3, 1).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(2, p._matchSetMask(a1State, 1, 1L << 1).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p._matchSetEOF(p.getInputStream().LT(1), true).getType());
			if (mode == 2) h.beginErrorCondition(p);
			p._matchOpt(a1State, a1State, 2);
			if (mode == 2) h.beginErrorCondition(p);
			p._matchOpt(a1State, a1State, 4);
			if (mode == 2) h.beginErrorCondition(p);
			p._matchStar(a1State, a1State, a1State, 4);
			if (mode == 2) h.beginErrorCondition(p);
			p._matchStar(a1State, a1State, a1State, 2);
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(1, p._match(a1State, 1).getType());
			if (mode == 2) h.beginErrorCondition(p);
			assertEquals(Token.EOF, p._matchEOF().getType());
		}

		// 3. Mismatch arms, _matchSet/_matchSetEOF no-extra-ErrorNode, _matchRecover no-tree, _matchEOF mismatch, ensureErrorHandlerSynced(null)
		MiniParser pMis = new MiniParser(streamOfTypes(4, 1, 3, 1), atn, true);
		pMis.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pMis.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return r.consume(); }
		});
		assertEquals(4, pMis._match(a1State, 1).getType());
		assertEquals(1, pMis._matchSet2(a1State, 2, 3).getType());
		assertEquals(3, pMis._matchSetMask(a1State, 10, 1L).getType());
		assertEquals(1, pMis._matchSetMask(a1State, 1, 1L << 2).getType());
		pMis.setInputStream(streamOfTypes(1, 2));
		pMis.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pMis._errHandler = new DefaultErrorStrategy();
		assertEquals(1, pMis._match(1).getType());
		ANTLRErrorStrategy savedH = pMis._errHandler;
		pMis._errHandler = null;
		pMis.ensureErrorHandlerSynced();
		pMis._errHandler = savedH;

		MiniParser pSetNoErr = new MiniParser(streamOfTypes(1), atn, true);
		ParserRuleContext mCtx = new ParserRuleContext();
		pSetNoErr.enterRule(mCtx, 0, 0);
		pSetNoErr.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) {
				CommonToken c = new CommonToken(2, "conj");
				c.setTokenIndex(-1);
				return c;
			}
		});
		assertEquals(-1, pSetNoErr._matchSet(pSetNoErr.getInputStream().LT(1), false).getTokenIndex());
		assertEquals(0, mCtx.getChildCount());
		assertEquals(-1, pSetNoErr._matchSetEOF(pSetNoErr.getInputStream().LT(1), false).getTokenIndex());
		assertEquals(0, mCtx.getChildCount());
		assertEquals(-1, pSetNoErr._match(2).getTokenIndex());
		assertTrue(mCtx.getChild(0) instanceof ErrorNode);

		// _matchRecover with _buildParseTrees=false & _matchEOF mismatch on non-EOF
		MiniParser pNoTree = new MiniParser(streamOfTypes(3, 1), atn, true);
		pNoTree.setBuildParseTree(false);
		pNoTree._ctx = new ParserRuleContext();
		pNoTree.setState(a1State);
		assertEquals(1, pNoTree.match(1).getType());
		MiniParser pEofMis = new MiniParser(streamOfTypes(1), atn, true);
		pEofMis._ctx = new ParserRuleContext();
		pEofMis.setState(atn.ruleToStopState[0].stateNumber);
		assertNotNull(pEofMis._matchEOF());

		// 4. _inMask & _syncLa/_laAt/_syncChoiceMiss/_syncPredictDeferred across Bail, direct Bail, Resilient, Default
		assertFalse(Parser._inMask(-1, 1L) || Parser._inMask(64, 1L) || Parser._inMask(1, 1L << 2));
		assertTrue(Parser._inMask(2, 1L << 2));
		assertFalse(Parser._inMask(5, 10, 1L) || Parser._inMask(11, 10, 1L << 2));
		assertTrue(Parser._inMask(12, 10, 1L << 2));

		MiniParser pSync = new MiniParser(streamOfTypes(4, 1, 2), atn, true);
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync.setErrorHandler(new BailErrorStrategy());
		assertEquals(4, pSync._syncLa(decState));
		assertEquals(4, pSync._laAt(decState));
		assertFalse(pSync._syncChoiceMiss());
		pSync._syncPredictDeferred(decState, 0);

		for (int k = 0; k < 3; k++) {
			pSync.setErrorHandler(new DefaultErrorStrategy());
			pSync._errHandler = new BailErrorStrategy();
			if (k == 0) pSync._sync();
			else if (k == 1) assertEquals(4, pSync._syncLa(decState));
			else pSync._syncPredictDeferred(decState, 0);
		}
		pSync.setInputStream(streamOfTypes(1, 2));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync.setErrorHandler(new ResilientErrorStrategy());
		assertEquals(1, pSync._syncLa(decState));
		assertEquals(1, pSync._laAt(decState));
		assertFalse(pSync._syncChoiceMiss());
		assertEquals(0, pSync._syncPredictDeferred(decState, 0));

		DefaultErrorStrategy des = new DefaultErrorStrategy();
		pSync.setErrorHandler(des);
		des.beginErrorCondition(pSync);
		assertEquals(1, pSync._syncLa(decState));
		assertFalse(pSync._syncChoiceMiss());
		des.endErrorCondition(pSync);
		assertEquals(1, pSync._syncLa(decState));
		assertEquals(1, pSync._laAt(decState));
		des.nextTokensContext = pSync.getContext();
		assertEquals(1, pSync._laAt(decState));
		des.nextTokensContext = pSync.getContext();
		assertFalse(pSync._syncChoiceMiss());
		des.nextTokensContext = null;
		pSync.setState(decState);
		assertFalse(pSync._syncChoiceMiss());
		pSync.setInputStream(streamOfTypes(4, 1));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync.setState(decState);
		assertTrue(pSync._syncChoiceMiss());
		assertEquals(1, pSync.getInputStream().LA(1));
		pSync.setInputStream(streamOfTypes(1));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync._syncPredictDeferred(decState, 0);
		pSync.setInputStream(streamOfTypes(4));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(0, pSync._syncPredictDeferred(decState, 0));
	}

	@Test
	public void deferredAltEntryRollbackAndDispatchCache() {
		final ATN atn = buildChoiceAtn(4, 1, 2);
		atn.getStaticSummary();
		final int decState = atn.getDecisionState(0).stateNumber;

		// Deferred alt entry + ALL 6 _rollbackDeferredEnter cases A..F + ErrorDispatchCache snapshot mismatch
		MiniParser pDef = new MiniParser(streamOfTypes(1, 2, 4, 4), atn, true);
		ParserRuleContext defRoot = new ParserRuleContext(null, -1);
		pDef.enterRule(defRoot, 0, 0);
		ParserRuleContext c1 = pDef._enterDeferredAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1);
		ParserRuleContext c2 = pDef._enterDeferredAlt(c1, new ParserRuleContext(defRoot, 0), 0, 0, decState, 2);
		assertSame(c2, pDef.getContext());

		pDef._precedenceStack.push(0);
		ParserRuleContext r1 = pDef._enterRecAlt(null, new ParserRuleContext(defRoot, 0), decState);
		ParserRuleContext r2 = pDef._enterRecAlt(r1, new ParserRuleContext(defRoot, 0), decState);
		assertSame(r2, pDef.getContext());
		pDef._precedenceStack.pop();

		pDef.setContext(defRoot);
		pDef.setErrorHandler(new BailErrorStrategy());
		ParserRuleContext s1 = pDef._enterDeferredSyncAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1);
		ParserRuleContext s2 = pDef._enterDeferredSyncAlt(s1, new ParserRuleContext(defRoot, 0), 0, 0, decState, 2);
		assertSame(s2, pDef.getContext());
		pDef.setContext(defRoot);
		pDef.setErrorHandler(new DefaultErrorStrategy());
		assertNotNull(pDef._enterDeferredSyncAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1));

		// Case A: RecognitionException rollback
		pDef.setInputStream(streamOfTypes(4, 4));
		ParserRuleContext rbParent = new ParserRuleContext(null, -1);
		pDef.enterRule(rbParent, 0, 0);
		RecordingParseListener rbLis = new RecordingParseListener();
		pDef.addParseListener(rbLis);
		pDef.setErrorHandler(new DefaultErrorStrategy());
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 0), 0, 0, decState, 1);
			fail();
		}
		catch (InputMismatchException expected) {
			assertTrue(rbLis.events.contains("exit:0"));
			assertSame(rbParent, pDef.getContext());
			assertEquals(0, rbParent.getChildCount());
		}

		// Cases B..F: non-RecognitionException RuntimeException rollback arms
		pDef.removeParseListeners();
		pDef.setBuildParseTree(false);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) { throw new IllegalStateException("B"); }
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 7), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException ex) { assertEquals(7, pDef.getState()); }

		pDef.setBuildParseTree(true);
		pDef.addParseListener(rbLis);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				r.setContext(null);
				throw new IllegalStateException("C");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(null, 5), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException ex) { assertEquals(5, pDef.getState()); }

		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				((ParserRuleContext) r.getContext().parent).children = null;
				throw new IllegalStateException("D");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException ex) { assertSame(rbParent, pDef.getContext()); }

		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				((ParserRuleContext) r.getContext().parent).removeLastChild();
				throw new IllegalStateException("E");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException ex) { assertSame(rbParent, pDef.getContext()); }

		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser r) {
				ParserRuleContext par = (ParserRuleContext) r.getContext().parent;
				par.addChild(new TerminalNodeImpl(new CommonToken(1, "other"), par));
				throw new IllegalStateException("F");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException ex) { assertSame(rbParent, pDef.getContext()); }

		// ErrorDispatchCache stale snapshot replacement
		final boolean[] suppress = { false };
		MiniParser raceP = new MiniParser(streamOfTypes(1), atn, true) {
			@Override void onErrorListenersChanged() {
				if (!suppress[0]) super.onErrorListenersChanged();
			}
		};
		ParserErrorListener d1 = raceP.getErrorListenerDispatch();
		suppress[0] = true;
		raceP.addErrorListener(new BaseErrorListener());
		assertNotSame(d1, raceP.getErrorListenerDispatch());
	}

	@Test
	public void testParserLaAtSyncAndSoftKeywordEdgeBranches() throws RecognitionException {
		ATN atn = buildChoiceAtn(2, 1, 2);
		MiniParser p = new MiniParser(streamOfTypes(1, 2), atn, true);
		p.setContext(new ParserRuleContext());
		// _laAtSync: DefaultErrorStrategy with nextTokensContext != null -> takes _syncLaSlow() (Parser.java:580)
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		des.nextTokensContext = p.getContext();
		des.nextTokensState = 0;
		assertEquals(1, p._laAt(0));
		des.nextTokensContext = null;
		// Custom DefaultErrorStrategy subclass (isSyncRequired()==true, fastErrorHandler==NO_FAST_DES!=_errHandler) -> _laAtSync() false branch!
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void reportMatch(Parser recognizer) { super.reportMatch(recognizer); }
		});
		assertEquals(1, p._laAt(0));

		// SoftKeywordSupport.textEqualsStreamRange: non-CodePointCharStream with expected == null returning null vs non-null (L55)
		CharStream nullTextCs = new UnbufferedCharStream(new java.io.StringReader("ab")) {
			@Override public int size() { return 2; }
			@Override public String getText(Interval interval) { return null; }
		};
		CharStream nonNullTextCs = new UnbufferedCharStream(new java.io.StringReader("ab")) {
			@Override public int size() { return 2; }
			@Override public String getText(Interval interval) { return "ab"; }
		};
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 0, 1, null));
		assertFalse(SoftKeywordSupport.textEqualsStreamRange(nonNullTextCs, 0, 1, null));

		// SoftKeywordSupport.kw: k==1 and k>=2 with CommonTokenStream p out of bounds (L187, L204, L209)
		CommonTokenStream cts = streamOfTypes(1, 2);
		cts.fill();
		MiniParser pKw = new MiniParser(cts, atn, true);
		pKw.setContext(new ParserRuleContext());
		cts.cachedLT1 = null;
		cts.p = -2;
		assertFalse(SoftKeywordSupport.kw(pKw, 1, "t1"));
		assertFalse(SoftKeywordSupport.kw(pKw, 2, "t2"));
		cts.p = cts.fastTokens.size;
		assertFalse(SoftKeywordSupport.kw(pKw, 1, "t1"));
		assertFalse(SoftKeywordSupport.kw(pKw, 2, "t2"));

		// SoftKeywordSupport.matchKw: both _errHandler!=fastNoReportMatchHandler and errorRecoveryMode==true (L224)
		cts.seek(0);
		pKw.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser recognizer) {}
			@Override public Token recoverInline(Parser recognizer) { return recognizer.getCurrentToken(); }
			@Override public void recover(Parser recognizer, RecognitionException e) {}
			@Override public void sync(Parser recognizer) {}
			@Override public boolean inErrorRecoveryMode(Parser recognizer) { return false; }
			@Override public void reportMatch(Parser recognizer) {}
			@Override public void reportError(Parser recognizer, RecognitionException e) {}
		});
		Token matchedCustom = SoftKeywordSupport.matchKw(pKw, 0, 1, cts.LT(1).getText());
		assertEquals(1, matchedCustom.getType());
		cts.seek(0);
		DefaultErrorStrategy recDes = new DefaultErrorStrategy();
		pKw.setErrorHandler(recDes);
		pKw.ensureErrorHandlerSynced();
		recDes.beginErrorCondition(pKw);
		Token matched = SoftKeywordSupport.matchKw(pKw, 0, 1, cts.LT(1).getText());
		assertEquals(1, matched.getType());
		assertFalse(pKw.errorRecoveryMode);
	}

}
