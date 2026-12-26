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
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildSequenceAtn;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.ThrowingAction;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureErr;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link DefaultErrorStrategy},
 * {@link DefaultErrorStrategySupport}, and {@link BailErrorStrategy}: error
 * reporting, inline insertion/deletion, sync/tryFastSync/syncFast (with and
 * without {@code ATNStaticSummary}), recovery-set construction,
 * {@code reusableFollowBits} growth, custom hooks, and bail propagation.
 */
public class TestDefaultAndBailErrorStrategies {

	private static final String[] NAMES = { "NONE", "A", "B", "C", "D" };
	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'d'" },
		new String[] { null, "A", "B", "C", "D" });

	private static final class SeqParser extends Parser {
		final ATN atn;
		final String[] ruleNames;

		SeqParser(ATN atn, String[] ruleNames, int... types) {
			super(null);
			this.atn = atn;
			this.ruleNames = ruleNames;
			List<Token> raw = new ArrayList<Token>(types.length + 1);
			for (int i = 0; i < types.length; i++) {
				CommonToken t = new CommonToken(types[i], "t" + types[i]);
				t.setTokenIndex(i);
				raw.add(t);
			}
			CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
			eof.setTokenIndex(types.length);
			raw.add(eof);
			ListTokenSource tmpSrc = new ListTokenSource(raw);
			List<Token> bound = new ArrayList<Token>(raw.size());
			for (int i = 0; i < raw.size(); i++) {
				Token old = raw.get(i);
				CommonToken t = new CommonToken(Tuple.create(tmpSrc, (CharStream) null),
					old.getType(), Token.DEFAULT_CHANNEL, -1, -1);
				t.setText(old.getText());
				t.setTokenIndex(i);
				t.setLine(1);
				t.setCharPositionInLine(i);
				bound.add(t);
			}
			CommonTokenStream input = new CommonTokenStream(new ListTokenSource(bound));
			input.fill();
			setInputStream(input);
			_interp = new ParserATNSimulator(this, atn);
			_ctx = new InterpreterRuleContext(null, -1, 0);
			if (atn.ruleToStartState != null && atn.ruleToStartState.length > 0) {
				setState(atn.ruleToStartState[0].stateNumber);
			}
			removeErrorListeners();
		}

		@Override @Deprecated public String[] getTokenNames() { return NAMES; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "T.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
	}

	/** s : t C ; t : A B ; */
	private static ATN buildNestedRulesAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState sStart = addState(atn, new RuleStartState(), 0);
		RuleStartState tStart = addState(atn, new RuleStartState(), 1);
		BasicState tMid = addState(atn, new BasicState(), 1);
		RuleStopState tStop = addState(atn, new RuleStopState(), 1);
		BasicState afterT = addState(atn, new BasicState(), 0);
		RuleStopState sStop = addState(atn, new RuleStopState(), 0);
		sStart.stopState = sStop;
		tStart.stopState = tStop;
		sStart.addTransition(new RuleTransition(tStart, 1, 0, afterT));
		afterT.addTransition(new AtomTransition(sStop, 3));
		tStart.addTransition(new AtomTransition(tMid, 1));
		tMid.addTransition(new AtomTransition(tStop, 2));
		atn.ruleToStartState = new RuleStartState[] { sStart, tStart };
		atn.ruleToStopState = new RuleStopState[] { sStop, tStop };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildStarLoopAtn(int maxToken) {
		ATN atn = new ATN(ATNType.PARSER, maxToken);
		RuleStartState rs = addState(atn, new RuleStartState(), 0);
		StarLoopEntryState entry = addState(atn, new StarLoopEntryState(), 0);
		StarBlockStartState blk = addState(atn, new StarBlockStartState(), 0);
		BlockEndState blkEnd = addState(atn, new BlockEndState(), 0);
		StarLoopbackState loop = addState(atn, new StarLoopbackState(), 0);
		LoopEndState end = addState(atn, new LoopEndState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		rs.stopState = stop;
		blk.endState = blkEnd;
		blkEnd.startState = blk;
		entry.loopBackState = loop;
		end.loopBackState = loop;
		rs.addTransition(new EpsilonTransition(entry));
		entry.addTransition(new EpsilonTransition(blk));
		entry.addTransition(new EpsilonTransition(end));
		blk.addTransition(new AtomTransition(blkEnd, 1));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(entry));
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(entry);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildPlusLoopAtn(int maxToken, int trailingToken) {
		ATN atn = new ATN(ATNType.PARSER, maxToken);
		RuleStartState rs = addState(atn, new RuleStartState(), 0);
		PlusBlockStartState blk = addState(atn, new PlusBlockStartState(), 0);
		BlockEndState blkEnd = addState(atn, new BlockEndState(), 0);
		PlusLoopbackState loop = addState(atn, new PlusLoopbackState(), 0);
		LoopEndState end = addState(atn, new LoopEndState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		rs.stopState = stop;
		blk.endState = blkEnd;
		blkEnd.startState = blk;
		blk.loopBackState = loop;
		end.loopBackState = loop;
		rs.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new AtomTransition(blkEnd, 1));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(end));
		if (trailingToken > 0) {
			end.addTransition(new AtomTransition(stop, trailingToken));
		}
		else {
			end.addTransition(new EpsilonTransition(stop));
		}
		atn.defineDecisionState(loop);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static BaseErrorListener collectErrors(final List<String> out) {
		return new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) {
				out.add(m);
			}
		};
	}

	@Test
	public void testBailErrorStrategyAndBasicDefaultReportingAndDisplay() throws Exception {
		ATN ab = buildSequenceAtn(3, 1, 2);

		// 1. BailErrorStrategy: recover, recoverInline, sync, parent-context propagation
		SeqParser bp = new SeqParser(ab, new String[] { "r" }, 1);
		BailErrorStrategy bail = new BailErrorStrategy();
		assertFalse(bail.isSyncRequired());
		assertTrue(new DefaultErrorStrategy().isSyncRequired());
		bail.sync(bp);

		ParserRuleContext parent = new ParserRuleContext(null, -1);
		ParserRuleContext child = new ParserRuleContext(parent, 1);
		bp._ctx = child;
		RecognitionException cause = new InputMismatchException(bp);
		try {
			bail.recover(bp, cause);
			fail();
		}
		catch (ParseCancellationException e) {
			assertSame(cause, e.getCause());
			assertSame(cause, child.exception);
			assertSame(cause, parent.exception);
		}
		try {
			bail.recoverInline(bp);
			fail();
		}
		catch (ParseCancellationException e) {
			assertTrue(e.getCause() instanceof InputMismatchException);
			assertSame(e.getCause(), bp.getContext().exception);
		}

		// 2. DefaultErrorStrategy reportError dispatch, suppression in recovery, unknown exception (captured stderr)
		ATN predAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ps = addState(predAtn, new RuleStartState(), 0);
		RuleStopState pe = addState(predAtn, new RuleStopState(), 0);
		ps.stopState = pe;
		ps.addTransition(new PredicateTransition(pe, 0, 0, false));
		predAtn.ruleToStartState = new RuleStartState[] { ps };
		predAtn.ruleToStopState = new RuleStopState[] { pe };
		predAtn.clearDFA();

		final SeqParser rp = new SeqParser(predAtn, new String[] { "r" }, 1, 2);
		final List<String> msgs = new ArrayList<String>();
		rp.addErrorListener(collectErrors(msgs));
		final DefaultErrorStrategy strat = new DefaultErrorStrategy();
		assertFalse(strat.inErrorRecoveryMode(rp));
		for (int i = 0; i < 10; i++) strat.reportMatch(rp);
		strat.reset(rp);

		strat.reportError(rp, new NoViableAltException(rp));
		assertEquals(1, msgs.size());
		assertTrue(msgs.get(0).contains("no viable alternative"));
		strat.reportError(rp, new InputMismatchException(rp)); // suppressed while recovering
		assertEquals(1, msgs.size());
		strat.reportMatch(rp);
		strat.reportError(rp, new InputMismatchException(rp));
		assertEquals(2, msgs.size());
		assertTrue(msgs.get(1).contains("mismatched input"));
		strat.reportMatch(rp);
		strat.reportError(rp, new FailedPredicateException(rp, "pred", "failed"));
		assertEquals(3, msgs.size());
		strat.reportMatch(rp);
		String unknownErr = captureErr(new ThrowingAction() {
			@Override public void run() {
				strat.reportError(rp, new RecognitionException(rp, rp.getInputStream(), rp.getContext()) {});
			}
		});
		assertTrue(unknownErr.contains("unknown recognition error type"));
		assertEquals(4, msgs.size());

		// reportUnwantedToken / reportMissingToken idempotence in recovery
		msgs.clear();
		SeqParser up = new SeqParser(ab, new String[] { "r" }, 1, 2);
		up.addErrorListener(collectErrors(msgs));
		DefaultErrorStrategy us = new DefaultErrorStrategy();
		us.reportUnwantedToken(up);
		us.reportUnwantedToken(up);
		assertEquals(1, msgs.size());
		us.reportMatch(up);
		us.reportMissingToken(up);
		us.reportMissingToken(up);
		assertEquals(2, msgs.size());

		// Token display, escaping, EOF NoViableAlt, null input NoViableAlt, and getMissingSymbol expecting EOF
		class ExposedStrat extends DefaultErrorStrategy {
			String display(Token t) { return getTokenErrorDisplay(t); }
			String esc(String x) { return escapeWSAndQuote(x); }
			void reportNoViable(Parser p, NoViableAltException e) { reportNoViableAlternative(p, e); }
			void armContext(ParserRuleContext ctx, int st) {
				nextTokensContext = ctx;
				nextTokensState = st;
			}
		}
		ExposedStrat exp = new ExposedStrat();
		assertEquals("<no token>", exp.display(null));
		CommonToken eofNull = new CommonToken(Token.EOF);
		eofNull.setText(null);
		assertTrue(exp.display(eofNull).contains("EOF"));
		CommonToken noText = new CommonToken(5);
		noText.setText(null);
		assertNotNull(exp.display(noText));
		assertEquals("'\\n\\r\\t'", exp.esc("\n\r\t"));

		SeqParser eofP = new SeqParser(ab, new String[] { "r" });
		msgs.clear();
		eofP.addErrorListener(collectErrors(msgs));
		Token eofTok = eofP.getCurrentToken();
		new DefaultErrorStrategy().reportError(eofP, new NoViableAltException(eofP, eofP.getInputStream(), eofTok, eofTok, null, eofP.getContext()));
		assertTrue(msgs.get(0).contains("no viable alternative"));

		eofP.setInputStream(null);
		exp.reportNoViable(eofP, new NoViableAltException(eofP, null, eofTok, eofTok, null, eofP.getContext()));

		SeqParser armP = new SeqParser(ab, new String[] { "r" });
		exp.armContext(new ParserRuleContext(), 1);
		assertThrows(InputMismatchException.class, () -> exp.recoverInline(armP));
	}

	@Test
	public void testInlineRecoverySyncBlockLoopsAndRecoveryFailsafe() {
		ATN ab = buildSequenceAtn(3, 1, 2);

		// singleTokenDeletion, singleTokenInsertion, and unrecoverable recoverInline
		SeqParser pDel = new SeqParser(ab, new String[] { "r" }, 3, 1, 2);
		assertEquals(1, new DefaultErrorStrategy().recoverInline(pDel).getType());

		SeqParser pIns = new SeqParser(ab, new String[] { "r" }, 2);
		assertEquals(1, new DefaultErrorStrategy().recoverInline(pIns).getType());

		final SeqParser pFail = new SeqParser(ab, new String[] { "r" });
		assertThrows(InputMismatchException.class, () -> new DefaultErrorStrategy().recoverInline(pFail));

		// recover consumes until follow set + failsafe on second error at same index
		ATN nested = buildNestedRulesAtn();
		SeqParser pNested = new SeqParser(nested, new String[] { "s", "t" }, 4, 3);
		ParserRuleContext sCtx = new InterpreterRuleContext(null, -1, 0);
		pNested._ctx = new InterpreterRuleContext(sCtx, nested.ruleToStartState[0].stateNumber, 1);
		pNested.setState(nested.ruleToStartState[1].stateNumber);
		DefaultErrorStrategy sRec = new DefaultErrorStrategy();
		NoViableAltException nvae = new NoViableAltException(pNested);
		sRec.reportError(pNested, nvae);
		sRec.recover(pNested, nvae);
		assertEquals(3, pNested.getInputStream().LA(1));

		SeqParser pSafe = new SeqParser(ab, new String[] { "r" }, 3, 3, 3);
		DefaultErrorStrategy sSafe = new DefaultErrorStrategy();
		RecognitionException re = new InputMismatchException(pSafe);
		sSafe.beginErrorCondition(pSafe);
		sSafe.recover(pSafe, re);
		int idx = pSafe.getInputStream().index();
		sSafe.recover(pSafe, re);
		assertTrue(pSafe.getInputStream().index() >= idx);

		// sync at BLOCK_START (deletes 3 before 1; throws on 4, 4), STAR_LOOP_ENTRY, STAR_LOOP_BACK, PLUS_LOOP_BACK, RuleStopState
		ATN choice = buildChoiceAtn(4, 1, 2);
		int decSt = choice.getDecisionState(0).stateNumber;
		SeqParser pBlk1 = new SeqParser(choice, new String[] { "r" }, 3, 1);
		pBlk1.setState(decSt);
		new DefaultErrorStrategy().sync(pBlk1);
		assertEquals(1, pBlk1.getInputStream().LA(1));

		final SeqParser pBlk2 = new SeqParser(choice, new String[] { "r" }, 4, 4);
		pBlk2.setState(decSt);
		assertThrows(InputMismatchException.class, () -> new DefaultErrorStrategy().sync(pBlk2));

		ATN star = buildStarLoopAtn(3);
		StarLoopEntryState sEntry = (StarLoopEntryState) star.getDecisionState(0);
		SeqParser pStar = new SeqParser(star, new String[] { "r" }, 3, 1);
		pStar.setState(sEntry.stateNumber);
		DefaultErrorStrategy sLoop = new DefaultErrorStrategy();
		sLoop.sync(pStar);
		pStar.setState(sEntry.loopBackState.stateNumber);
		sLoop.reportMatch(pStar);
		sLoop.sync(pStar);
		pStar.setState(star.ruleToStopState[0].stateNumber);
		sLoop.sync(pStar);

		ATN plus = buildPlusLoopAtn(3, 0);
		PlusLoopbackState pBack = (PlusLoopbackState) plus.getDecisionState(0);
		SeqParser pPlus = new SeqParser(plus, new String[] { "r" }, 3, 1);
		pPlus.setState(pBack.stateNumber);
		sLoop.reportMatch(pPlus);
		sLoop.sync(pPlus);

		// sync accepting fast-path does not rewrite null nextTokensContext, and early-returns when recovering
		SeqParser pOk = new SeqParser(ab, new String[] { "r" }, 1, 2);
		DefaultErrorStrategy sOk = new DefaultErrorStrategy();
		assertNull(sOk.nextTokensContext);
		sOk.sync(pOk);
		assertNull(sOk.nextTokensContext);
		sOk.beginErrorCondition(pOk);
		assertTrue(sOk.inErrorRecoveryMode(pOk));
		sOk.sync(pOk);
		sOk.reportMatch(pOk);
		assertFalse(sOk.inErrorRecoveryMode(pOk));
	}

	@Test
	public void testDeepSyncNoSummaryTryFastSyncListenerMutationAndRecoveryBitsGrowth() {
		// 1. recover() failsafe arms (same index with lastErrorStates == null / different state)
		ATN nested = buildNestedRulesAtn();
		nested.getStaticSummary();
		SeqParser pFail = new SeqParser(nested, new String[] { "s", "t" }, 3, 1);
		ParserRuleContext sCtx = new InterpreterRuleContext(null, -1, 0);
		pFail._ctx = new InterpreterRuleContext(sCtx, nested.ruleToStartState[0].stateNumber, 1);
		pFail.setState(nested.ruleToStartState[1].stateNumber);
		DefaultErrorStrategy sFail = new DefaultErrorStrategy();
		RecognitionException dummyEx = new InputMismatchException(pFail);
		sFail.lastErrorIndex = pFail.getInputStream().index();
		sFail.lastErrorStates = null;
		sFail.recover(pFail, dummyEx);
		assertEquals(0, pFail.getInputStream().index());
		pFail.setState(nested.ruleToStopState[1].stateNumber);
		sFail.recover(pFail, dummyEx);
		assertEquals(0, pFail.getInputStream().index());

		// 2. syncFast (not recovering vs recovering), BufferedTokenStream & custom TokenStream subclass, findRecoveryStopToken / constructToken hooks
		ATN ab = buildSequenceAtn(3, 1, 2);
		ab.getStaticSummary();
		SeqParser pSf = new SeqParser(ab, new String[] { "r" }, 1, 2);
		DefaultErrorStrategy sSf = new DefaultErrorStrategy();
		assertEquals(1, sSf.syncFast(pSf));
		sSf.beginErrorCondition(pSf);
		assertEquals(1, sSf.syncFast(pSf));

		final int[] customLaCalls = new int[1];
		BufferedTokenStream customBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>")))) {
			@Override public int LA(int i) {
				customLaCalls[0]++;
				return super.LA(i);
			}
		};
		pSf.setInputStream(customBts);
		sSf.endErrorCondition(pSf);
		assertEquals(1, sSf.syncFast(pSf));
		assertTrue(sSf.tryFastSync(pSf, ab.ruleToStartState[0].stateNumber));
		assertEquals(2, customLaCalls[0]);

		final int[] hookHits = new int[2];
		DefaultErrorStrategy hookStrat = new DefaultErrorStrategy() {
			@Override protected int findRecoveryStopToken(Parser r, RuleContext ctx) {
				hookHits[0]++;
				return 77;
			}
			@Override protected Token constructToken(TokenSource ts, int tt, String txt, Token cur) {
				hookHits[1]++;
				return super.constructToken(ts, tt, txt, cur);
			}
		};
		assertEquals(IntervalSet.of(77), hookStrat.getErrorRecoverySet(pFail));
		assertEquals(1, hookStrat.getMissingSymbol(pSf).getType());
		assertEquals(1, hookHits[0]);
		assertEquals(1, hookHits[1]);

		// 3. ATN with null staticSummary (maxTokenType == -1): syncCore, tryFastSync, recover, PLUS_LOOP_BACK fallback
		ATN noSum = buildPlusLoopAtn(-1, 0);
		assertNull(noSum.getStaticSummary());
		int nsBlk = noSum.states.get(1).stateNumber;
		int nsLoop = noSum.getDecisionState(0).stateNumber;
		DefaultErrorStrategy sNs = new DefaultErrorStrategy();
		SeqParser pNsAcc = new SeqParser(noSum, new String[] { "r" }, 1, 2);
		pNsAcc.setState(nsBlk);
		sNs.sync(pNsAcc);
		sNs.nextTokensContext = pNsAcc.getContext();
		sNs.sync(pNsAcc);
		assertNull(sNs.nextTokensContext);

		SeqParser pNsEps = new SeqParser(noSum, new String[] { "r" }, 2);
		pNsEps.setState(nsLoop);
		sNs.sync(pNsEps);
		assertNotNull(sNs.nextTokensContext);
		sNs.sync(pNsEps);
		assertTrue(sNs.tryFastSync(pNsEps, nsLoop));
		assertFalse(sNs.tryFastSync(pNsEps, nsBlk));
		sNs.nextTokensContext = null;
		assertFalse(sNs.tryFastSync(pNsEps, nsLoop));
		assertTrue(sNs.tryFastSync(pNsAcc, nsBlk));
		sNs.nextTokensContext = pNsAcc.getContext();
		assertTrue(sNs.tryFastSync(pNsAcc, nsBlk));
		assertNull(sNs.nextTokensContext);

		final SeqParser pNsErr = new SeqParser(noSum, new String[] { "r" }, 4, 4);
		pNsErr.setState(nsBlk);
		assertThrows(InputMismatchException.class, () -> sNs.sync(pNsErr));
		sNs.recover(pNsErr, new InputMismatchException(pNsErr));
		assertEquals(Token.EOF, pNsErr.getInputStream().LA(1));

		ATN noSumNonNull = buildPlusLoopAtn(-1, 2);
		SeqParser pNlNs = new SeqParser(noSumNonNull, new String[] { "r" }, 4, 2);
		pNlNs.setState(noSumNonNull.getDecisionState(0).stateNumber);
		new DefaultErrorStrategy().sync(pNlNs);
		assertEquals(2, pNlNs.getInputStream().LA(1));

		// 4. tryFastSync with summary != null across all arms
		ATN starAtn = buildStarLoopAtn(3);
		starAtn.getStaticSummary();
		int starEntry = starAtn.getDecisionState(0).stateNumber;
		int abStart = ab.ruleToStartState[0].stateNumber;
		DefaultErrorStrategy sTry = new DefaultErrorStrategy();
		SeqParser pTry = new SeqParser(starAtn, new String[] { "r" }, 2);
		assertFalse(sTry.tryFastSync(pTry, starEntry));
		sTry.nextTokensContext = pTry.getContext();
		assertTrue(sTry.tryFastSync(pTry, starEntry));
		SeqParser pTryAb = new SeqParser(ab, new String[] { "r" }, 2);
		assertFalse(sTry.tryFastSync(pTryAb, abStart));
		SeqParser pTryAbOk = new SeqParser(ab, new String[] { "r" }, 1);
		assertTrue(sTry.tryFastSync(pTryAbOk, abStart));
		assertNull(sTry.nextTokensContext);
		sTry.beginErrorCondition(pTryAb);
		assertTrue(sTry.tryFastSync(pTryAb, abStart));
	}

	@Test
	public void testSyncRecoverListenerMutationInsertionDeletionAndRecoveryBits() {
		ATN ab = buildSequenceAtn(4, 1, 2);

		// syncRecover(PLUS_LOOP_BACK) with summary != null: subclass strategy, overridden getExpectedTokens,
		// and error listener mutating parser state to -1, 999, removed-null, accepting, and post-summary states
		final ATN plusNonNull = buildPlusLoopAtn(4, 2);
		BasicState pnRemoved = addState(plusNonNull, new BasicState(), 0);
		int pnRemovedNum = pnRemoved.stateNumber;
		plusNonNull.removeState(pnRemoved);
		BasicState pnAccepts4 = addState(plusNonNull, new BasicState(), 0);
		pnAccepts4.addTransition(new AtomTransition(plusNonNull.ruleToStopState[0], 4));
		assertNotNull(plusNonNull.getStaticSummary());
		BasicState pnPostSum = new BasicState();
		pnPostSum.ruleIndex = 0;
		pnPostSum.addTransition(new AtomTransition(plusNonNull.ruleToStopState[0], 2));
		pnPostSum.atn = plusNonNull;
		pnPostSum.stateNumber = plusNonNull.states.size();
		plusNonNull.states.add(pnPostSum);
		int pnLoopNum = plusNonNull.getDecisionState(0).stateNumber;
		int pnBlkNum = plusNonNull.states.get(1).stateNumber;

		SeqParser pSubStrat = new SeqParser(plusNonNull, new String[] { "r" }, 4, 2);
		pSubStrat.setState(pnLoopNum);
		new DefaultErrorStrategy() {}.sync(pSubStrat);
		assertEquals(2, pSubStrat.getInputStream().LA(1));

		Parser customExpP = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(4, "d"), new CommonToken(2, "b"))))) {
			@Override @Deprecated public String[] getTokenNames() { return NAMES; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "CustomExp.g4"; }
			@Override public ATN getATN() { return plusNonNull; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public IntervalSet getExpectedTokens() { return super.getExpectedTokens(); }
		};
		customExpP.setInterpreter(new ParserATNSimulator(customExpP, plusNonNull));
		customExpP.removeErrorListeners();
		customExpP._ctx = new InterpreterRuleContext(null, -1, 0);
		customExpP.setState(pnLoopNum);
		DefaultErrorStrategy baseForCustom = new DefaultErrorStrategy();
		baseForCustom.sync(customExpP);
		assertEquals(2, customExpP.getInputStream().LA(1));
		customExpP.setInputStream(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(4, "d"), new CommonToken(1, "a")))));
		customExpP._ctx = new InterpreterRuleContext(null, -1, 0);
		customExpP.setState(pnBlkNum);
		assertNotNull(baseForCustom.singleTokenDeletion(customExpP));

		for (final int targetState : new int[] { -1, 999, pnRemovedNum, pnAccepts4.stateNumber, pnPostSum.stateNumber }) {
			SeqParser pMut = new SeqParser(plusNonNull, new String[] { "r" }, 4, 2);
			pMut.addErrorListener(new BaseErrorListener() {
				@Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T s, int l, int c, String m, RecognitionException e) {
					((Parser) r).setState(targetState);
				}
			});
			pMut.setState(pnLoopNum);
			new DefaultErrorStrategy().sync(pMut);
		}

		// 6. singleTokenInsertion / singleTokenDeletion invalid states + constructToken combinations
		ATN insAtn = buildSequenceAtn(3, 1, 2);
		BasicState insRemoved = addState(insAtn, new BasicState(), 0);
		int insRemovedNum = insRemoved.stateNumber;
		insAtn.removeState(insRemoved);
		BasicState insNullTgt = addState(insAtn, new BasicState(), 0);
		EpsilonTransition nullTgtEdge = new EpsilonTransition(insAtn.ruleToStopState[0]);
		nullTgtEdge.target = null;
		insNullTgt.addTransition(nullTgtEdge);

		SeqParser pInsBad = new SeqParser(insAtn, new String[] { "r" }, 4, 2);
		DefaultErrorStrategy sIns = new DefaultErrorStrategy();
		for (int st : new int[] { -1, 999, insRemovedNum, insAtn.ruleToStopState[0].stateNumber, insNullTgt.stateNumber }) {
			pInsBad.setState(st);
			assertFalse(sIns.singleTokenInsertion(pInsBad));
		}
		for (int st : new int[] { -1, 999, insRemovedNum, Integer.MAX_VALUE }) {
			pInsBad.setState(st);
			assertThrows(RuntimeException.class, () -> sIns.singleTokenDeletion(pInsBad));
		}

		TokenSource src = new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a")));
		CommonToken noSrcTok = new CommonToken(1, "a");
		assertNotNull(sIns.constructToken(null, 1, "<missing A>", null));
		assertNotNull(sIns.constructToken(src, 1, "<missing A>", null));
		assertNotNull(sIns.constructToken(src, 1, "<missing A>", noSrcTok));
		assertNotNull(sIns.constructToken(null, 1, "<missing A>", noSrcTok));

		// 7. getErrorRecoverySet & consumeUntilRecoveryBits malformed contexts + reusableFollowBits >64 growth
		ATN recAtn = buildNestedRulesAtn();
		BasicState recRem = addState(recAtn, new BasicState(), 0);
		int recRemNum = recRem.stateNumber;
		recAtn.removeState(recRem);
		BasicState recNullF = addState(recAtn, new BasicState(), 0);
		RuleTransition rtNullF = new RuleTransition(recAtn.ruleToStartState[1], 1, 0, recAtn.ruleToStopState[0]);
		rtNullF.followState = null;
		recNullF.addTransition(rtNullF);
		BasicState recBadF = addState(recAtn, new BasicState(), 0);
		BasicState unadded = new BasicState();
		unadded.atn = recAtn;
		recBadF.addTransition(new RuleTransition(recAtn.ruleToStartState[1], 1, 0, unadded));
		recAtn.getStaticSummary();

		SeqParser pRec = new SeqParser(recAtn, new String[] { "s", "t" }, 4, 3);
		DefaultErrorStrategy sRec2 = new DefaultErrorStrategy();
		pRec._ctx = new InterpreterRuleContext(null, recAtn.ruleToStartState[0].stateNumber, 1);
		assertTrue(sRec2.getErrorRecoverySet(pRec).contains(3));
		for (int inv : new int[] { 999, recRemNum, recAtn.ruleToStopState[0].stateNumber, recNullF.stateNumber }) {
			pRec._ctx = new InterpreterRuleContext(null, inv, 1);
			assertTrue(sRec2.getErrorRecoverySet(pRec).isNil());
		}

		DefaultErrorStrategy reused = new DefaultErrorStrategy();
		for (int inv : new int[] {
				recAtn.ruleToStartState[0].stateNumber, 999, recRemNum,
				recAtn.ruleToStopState[0].stateNumber, recNullF.stateNumber, recBadF.stateNumber }) {
			SeqParser pr = new SeqParser(recAtn, new String[] { "s", "t" }, 4, 3);
			pr._ctx = new InterpreterRuleContext(null, inv, 1);
			reused.reset(pr);
			reused.recover(pr, new InputMismatchException(pr));
		}
		ATN wideAtn = buildSequenceAtn(70, 70);
		assertNotNull(wideAtn.getStaticSummary());
		SeqParser pWide = new SeqParser(wideAtn, new String[] { "r" }, 4, 3);
		reused.reset(pWide);
		reused.recover(pWide, new InputMismatchException(pWide));
		assertEquals(Token.EOF, pWide.getInputStream().LA(1));

		// 8. syncRecover default branch (BasicState) + getMissingSymbol empty expecting / EOF expecting
		SeqParser pBasic = new SeqParser(ab, new String[] { "r" }, 4);
		pBasic.setState(ab.states.get(1).stateNumber);
		new DefaultErrorStrategy().sync(pBasic);
		assertEquals(4, pBasic.getInputStream().LA(1));

		Parser emptyExpAtEof = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()))) {
			@Override @Deprecated public String[] getTokenNames() { return NAMES; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "EmptyExp.g4"; }
			@Override public ATN getATN() { return ab; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public IntervalSet getExpectedTokens() { return IntervalSet.EMPTY_SET; }
		};
		emptyExpAtEof.setInterpreter(new ParserATNSimulator(emptyExpAtEof, ab));
		assertEquals(Token.INVALID_TYPE, new DefaultErrorStrategy().getMissingSymbol(emptyExpAtEof).getType());

		DefaultErrorStrategy expectEofStrat = new DefaultErrorStrategy() {
			@Override protected IntervalSet getExpectedTokens(Parser r) { return IntervalSet.of(Token.EOF); }
		};
		assertEquals(Token.EOF, expectEofStrat.getMissingSymbol(pWide).getType());
	}
}
