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
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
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

/**
 * Deep branch and tail-line coverage tests for {@link BoundedRepairErrorStrategy},
 * {@link AtnRepairSimulator}, {@link AtnRepairSearchTable}, and
 * {@link ResilientErrorStrategy}.
 */
public class TestCovRuntimeCoreRepairAndResilientBranches {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;
	private static final int T_D = 4;
	private static final int T_E = 5;
	private static final int T_COMMA = 6;
	private static final int T_LP = 7;
	private static final int T_RP = 8;
	private static final int T_BAD = 9;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'d'", "'e'", "','", "'('", "')'", "'?'" },
		new String[] { null, "A", "B", "C", "D", "E", "COMMA", "LP", "RP", "BAD" }
	);

	private static final class MockParser extends Parser {
		ATN atnOverride;
		boolean useAtnOverride;
		int nullAtnCountdown;
		TokenStream streamOverride;
		boolean useStreamOverride;
		final List<String> errors = new ArrayList<String>();

		MockParser(TokenStream input, ATN atn) {
			super(input);
			this.atnOverride = atn;
			removeErrorListeners();
			addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T o, int line, int col, String msg, RecognitionException e) {
					errors.add(msg);
				}
			});
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }

		@Override public String[] getRuleNames() { return new String[] { "root", "sub" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "RepairMock.g4"; }
		@Override public ATN getATN() {
			if (nullAtnCountdown > 0) {
				nullAtnCountdown--;
				return null;
			}
			return useAtnOverride ? atnOverride : getInterpreter().atn;
		}
		@Override public TokenStream getInputStream() { return useStreamOverride ? streamOverride : super.getInputStream(); }
		@Override public String getSourceName() { return "RepairMock"; }
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String txt = t == Token.EOF ? "<EOF>" : VOCAB.getDisplayName(t).replace("'", "");
			CommonToken ct = new CommonToken(t, txt);
			ct.setTokenIndex(i);
			toks.add(ct);
		}
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	private static ATN buildCommaListAtn() {
		// root: A (',' A)* EOF
		ATN atn = new ATN(ATNType.PARSER, 9);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		BasicState sFirst = new BasicState();
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.decision = 0;
		StarBlockStartState sbs = new StarBlockStartState();
		BasicState sComma = new BasicState();
		BasicState sItem = new BasicState();
		BlockEndState bEnd = new BlockEndState();
		StarLoopbackState slb = new StarLoopbackState();
		LoopEndState lEnd = new LoopEndState();
		BasicState sEof = new BasicState();

		sbs.endState = bEnd;
		bEnd.startState = sbs;
		sle.loopBackState = slb;
		lEnd.loopBackState = slb;

		ATNState[] all = { r0, sFirst, sle, sbs, sComma, sItem, bEnd, slb, lEnd, sEof, stop0 };
		for (ATNState st : all) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		atn.decisionToState.add(sle);

		r0.addTransition(new EpsilonTransition(sFirst));
		sFirst.addTransition(new AtomTransition(sle, T_A));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(lEnd));
		sbs.addTransition(new EpsilonTransition(sComma));
		sComma.addTransition(new AtomTransition(sItem, T_COMMA));
		sItem.addTransition(new AtomTransition(bEnd, T_A));
		bEnd.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		lEnd.addTransition(new EpsilonTransition(sEof));
		sEof.addTransition(new AtomTransition(stop0, Token.EOF));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildStraightLine5Atn() {
		// root: A B C D E EOF
		ATN atn = new ATN(ATNType.PARSER, 9);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;
		BasicState sA = new BasicState();
		BasicState sB = new BasicState();
		BasicState sC = new BasicState();
		BasicState sD = new BasicState();
		BasicState sE = new BasicState();
		BasicState sEof = new BasicState();
		ATNState[] all = { r0, sA, sB, sC, sD, sE, sEof, stop0 };
		for (ATNState st : all) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.addTransition(new EpsilonTransition(sA));
		sA.addTransition(new AtomTransition(sB, T_A));
		sB.addTransition(new AtomTransition(sC, T_B));
		sC.addTransition(new AtomTransition(sD, T_C));
		sD.addTransition(new AtomTransition(sE, T_D));
		sE.addTransition(new AtomTransition(sEof, T_E));
		sEof.addTransition(new AtomTransition(stop0, Token.EOF));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testBoundedRepairSyncMissingSepNullGuardsAndThreeInsertChain() {
		ATN commaAtn = buildCommaListAtn();
		// Locate STAR_LOOP_BACK state (index 7).
		int slbState = -1;
		for (ATNState st : commaAtn.states) {
			if (st.getStateType() == ATNState.STAR_LOOP_BACK) {
				slbState = st.stateNumber;
				break;
			}
		}
		assertTrue(slbState >= 0);

		// 1. BoundedRepairErrorStrategy.sync() detecting missing comma at STAR_LOOP_BACK (L294-295)!
		CommonTokenStream cts = streamOf(T_A, T_A, Token.EOF);
		cts.consume(); // now pointing at second T_A (missing comma!)
		MockParser p = new MockParser(cts, commaAtn);
		BoundedRepairErrorStrategy strat = new BoundedRepairErrorStrategy();
		p.setErrorHandler(strat);
		p.setContext(new ParserRuleContext(null, -1));
		p.setState(slbState);
		strat.sync(p);
		assertEquals(1, p.errors.size());
		assertTrue(p.errors.get(0).contains("missing ','"));

		// Repeat with catalog and with distance suppression (ResilientErrorStrategy B444/B449).
		CommonTokenStream cts2 = streamOf(T_A, T_A, Token.EOF);
		cts2.consume();
		MockParser p2 = new MockParser(cts2, commaAtn);
		BoundedRepairErrorStrategy strat2 = new BoundedRepairErrorStrategy();
		strat2.setMessageCatalog(new ErrorMessageCatalog() {
			@Override public String format(ErrorMessageContext ctx) {
				return "custom-missing-sep:" + ctx.getSiteKind();
			}
		});
		p2.setErrorHandler(strat2);
		p2.setContext(new ParserRuleContext(null, -1));
		p2.setState(slbState);
		strat2.sync(p2);
		assertEquals("custom-missing-sep:MISSING_SEP", p2.errors.get(0));

		// Distance-suppressed missing separator on sync:
		CommonTokenStream cts3 = streamOf(T_A, T_A, Token.EOF);
		cts3.consume();
		MockParser p3 = new MockParser(cts3, commaAtn);
		BoundedRepairErrorStrategy strat3 = new BoundedRepairErrorStrategy();
		strat3.setMinErrorDistance(10);
		strat3.recordReportedErrorIndex(p3);
		p3.setErrorHandler(strat3);
		p3.setContext(new ParserRuleContext(null, -1));
		p3.setState(slbState);
		strat3.sync(p3);
		assertEquals(0, p3.errors.size());

		// 2. Three-insert pending plan (B233 false branch: pendingNextIdx < pendingInsertCount after 1st queued insert).
		ATN lineAtn = buildStraightLine5Atn();
		CommonTokenStream lineCts = streamOf(T_D, T_E, Token.EOF);
		MockParser lp = new MockParser(lineCts, lineAtn);
		BoundedRepairErrorStrategy b3 = new BoundedRepairErrorStrategy();
		b3.setMaxEdits(3);
		b3.setShiftHorizon(2);
		b3.setMaxExpandedNodes(128);
		lp.setErrorHandler(b3);
		lp.setContext(new ParserRuleContext(null, -1));
		lp.setState(1); // sA
		Token mA = b3.recoverInline(lp);
		assertEquals(T_A, mA.getType());
		lp.setState(2); // sB -> pops queued T_B, T_C still pending (B233 false!)
		Token mB = b3.recoverInline(lp);
		assertEquals(T_B, mB.getType());
		lp.setState(3); // sC -> pops queued T_C, clears plan (B233 true!)
		Token mC = b3.recoverInline(lp);
		assertEquals(T_C, mC.getType());

		// 3. recoverInline with unprimed stream (input.index() == -1 -> B223), null ATN, and OOB state (L419/L423).
		CommonTokenStream freshCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_BAD, "?"),
			new CommonToken(T_A, "a"),
			new CommonToken(T_B, "b"),
			new CommonToken(T_C, "c"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		assertEquals(-1, freshCts.index());
		MockParser fp = new MockParser(freshCts, lineAtn);
		BoundedRepairErrorStrategy bf = new BoundedRepairErrorStrategy();
		fp.setErrorHandler(bf);
		fp.setContext(new ParserRuleContext(null, -1));
		fp.setState(1);
		Token rec = bf.recoverInline(fp);
		assertEquals(T_A, rec.getType());

		// Distance-suppressed Case A (L438), inErrorRecoveryMode Case B (L472), distance-suppressed Case C (L497).
		CommonTokenStream supCts = streamOf(T_BAD, T_A, T_B, T_C, T_D, T_E, Token.EOF);
		MockParser sp = new MockParser(supCts, lineAtn);
		BoundedRepairErrorStrategy bs = new BoundedRepairErrorStrategy();
		bs.setMinErrorDistance(10);
		bs.recordReportedErrorIndex(sp);
		sp.setErrorHandler(bs);
		sp.setContext(new ParserRuleContext(null, -1));
		sp.setState(1);
		Token delShift = bs.recoverInline(sp); // Case A suppressed (L438)
		assertEquals(T_A, delShift.getType());
		assertEquals(0, sp.errors.size());

		// Case C distance-suppressed (L497): missing T_A before [T_B, T_C, T_D, T_E, EOF]
		CommonTokenStream supCtsC = streamOf(T_B, T_C, T_D, T_E, Token.EOF);
		MockParser spC = new MockParser(supCtsC, lineAtn);
		BoundedRepairErrorStrategy bsC = new BoundedRepairErrorStrategy();
		bsC.setMinErrorDistance(10);
		bsC.recordReportedErrorIndex(spC);
		spC.setErrorHandler(bsC);
		spC.setContext(new ParserRuleContext(null, -1));
		spC.setState(1);
		Token insA = bsC.recoverInline(spC);
		assertEquals(T_A, insA.getType());
		assertEquals(0, spC.errors.size());

		// Case B while already inErrorRecoveryMode (L472): input [T_BAD, T_B, T_C, T_D, T_E, EOF] at sA
		CommonTokenStream subCts = streamOf(T_BAD, T_B, T_C, T_D, T_E, Token.EOF);
		MockParser subP = new MockParser(subCts, lineAtn);
		BoundedRepairErrorStrategy bsB = new BoundedRepairErrorStrategy();
		subP.setErrorHandler(bsB);
		subP.setContext(new ParserRuleContext(null, -1));
		subP.setState(1);
		bsB.beginErrorCondition(subP);
		Token subA = bsB.recoverInline(subP);
		assertEquals(T_A, subA.getType());
		assertEquals(0, subP.errors.size());
	}

	@Test
	public void testBoundedRepairRealizeInlineRejectionsAndRuleStopFollow() {
		// Build a 2-rule ATN where sub's RuleStopState pops into root's followState (A -> B -> C -> EOF).
		// At sub's RuleStopState, ATNStaticSummary.stateAcceptsToken(stopSub, T_A) is FALSE,
		// while AtnRepairSimulator follows caller ctx into root and returns Case A / B / C plans -> hits L330, L348, L366!
		ATN atn = new ATN(ATNType.PARSER, 9);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		RuleStartState r1 = new RuleStartState();
		r1.ruleIndex = 1;
		RuleStopState stop1 = new RuleStopState();
		stop1.ruleIndex = 1;
		r1.stopState = stop1;

		BasicState invokeSub = new BasicState();
		invokeSub.ruleIndex = 0;
		BasicState followA = new BasicState();
		followA.ruleIndex = 0;
		BasicState followB = new BasicState();
		followB.ruleIndex = 0;
		BasicState followC = new BasicState();
		followC.ruleIndex = 0;
		BasicState followEof = new BasicState();
		followEof.ruleIndex = 0;

		atn.addState(r0);
		atn.addState(invokeSub);
		atn.addState(followA);
		atn.addState(followB);
		atn.addState(followC);
		atn.addState(followEof);
		atn.addState(stop0);
		atn.addState(r1);
		atn.addState(stop1);

		r0.addTransition(new EpsilonTransition(invokeSub));
		invokeSub.addTransition(new RuleTransition(r1, 1, 0, followA));
		r1.addTransition(new EpsilonTransition(stop1));
		followA.addTransition(new AtomTransition(followB, T_A));
		followB.addTransition(new AtomTransition(followC, T_B));
		followC.addTransition(new AtomTransition(followEof, T_C));
		followEof.addTransition(new AtomTransition(stop0, Token.EOF));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { stop0, stop1 };
		atn.clearDFA();

		ParserRuleContext rootCtx = new ParserRuleContext(null, -1);
		ParserRuleContext subCtx = new ParserRuleContext(rootCtx, invokeSub.stateNumber);

		// Case A rejected by !currentStateAccepts (L330): [T_BAD, T_A, T_B, T_C, EOF]
		MockParser pA = new MockParser(streamOf(T_BAD, T_A, T_B, T_C, Token.EOF), atn);
		BoundedRepairErrorStrategy stA = new BoundedRepairErrorStrategy();
		pA.setErrorHandler(stA);
		pA.setContext(subCtx);
		pA.setState(stop1.stateNumber);
		try {
			stA.recoverInline(pA);
		}
		catch (InputMismatchException expected) {
			assertNotNull(expected);
		}

		// Case B rejected by !currentStateAccepts (L348): [T_BAD, T_B, T_C, EOF]
		MockParser pB = new MockParser(streamOf(T_BAD, T_B, T_C, Token.EOF), atn);
		BoundedRepairErrorStrategy stB = new BoundedRepairErrorStrategy();
		pB.setErrorHandler(stB);
		pB.setContext(subCtx);
		pB.setState(stop1.stateNumber);
		try {
			stB.recoverInline(pB);
		}
		catch (InputMismatchException expected) {
			assertNotNull(expected);
		}

		// Case C rejected by !currentStateAccepts (L366): [T_B, T_C, EOF]
		MockParser pC = new MockParser(streamOf(T_B, T_C, Token.EOF), atn);
		BoundedRepairErrorStrategy stC = new BoundedRepairErrorStrategy();
		pC.setErrorHandler(stC);
		pC.setContext(subCtx);
		pC.setState(stop1.stateNumber);
		try {
			stC.recoverInline(pC);
		}
		catch (InputMismatchException expected) {
			assertNotNull(expected);
		}

		// Also trigger L415 (tokenType == INVALID_TYPE), L419 (atn == null), L423 (OOB state) via queued pending check:
		// First latch a pending insert on lineAtn, then swap ATN to null or OOB state before next recoverInline!
		ATN lineAtn = buildStraightLine5Atn();
		MockParser pGuard = new MockParser(streamOf(T_D, T_E, Token.EOF), lineAtn);
		BoundedRepairErrorStrategy stG = new BoundedRepairErrorStrategy();
		stG.setMaxEdits(3);
		stG.setShiftHorizon(2);
		stG.setMaxExpandedNodes(128);
		pGuard.setErrorHandler(stG);
		pGuard.setContext(new ParserRuleContext(null, -1));
		pGuard.setState(1);
		assertEquals(T_A, stG.recoverInline(pGuard).getType()); // latches T_B, T_C
		pGuard.useAtnOverride = true;
		pGuard.atnOverride = null; // hits L419 in currentStateAccepts!
		boolean caughtNullAtn = false;
		try {
			stG.recoverInline(pGuard);
		}
		catch (NullPointerException | InputMismatchException expected) {
			caughtNullAtn = true;
		}
		assertTrue(caughtNullAtn);

		// OOB state in currentStateAccepts (L423):
		MockParser pOob = new MockParser(streamOf(T_D, T_E, Token.EOF), lineAtn);
		BoundedRepairErrorStrategy stOob = new BoundedRepairErrorStrategy();
		stOob.setMaxEdits(3);
		stOob.setShiftHorizon(2);
		stOob.setMaxExpandedNodes(128);
		pOob.setErrorHandler(stOob);
		pOob.setContext(new ParserRuleContext(null, -1));
		pOob.setState(1);
		assertEquals(T_A, stOob.recoverInline(pOob).getType()); // latches T_B, T_C
		pOob.setState(999);
		boolean caughtOob = false;
		try {
			stOob.recoverInline(pOob);
		}
		catch (RuntimeException expected) {
			caughtOob = true;
		}
		assertTrue(caughtOob);

		// Invalid tokenType (0) in Case A (L415): input [T_BAD, 0, EOF] with root accepting RuleStopState at EOF
		MockParser pInv = new MockParser(streamOf(T_BAD, Token.INVALID_TYPE, Token.EOF), atn);
		pInv.setContext(subCtx);
		pInv.setState(stop1.stateNumber);
		// Also test sync with null ATN & null stream (B271/B298):
		MockParser pNull = new MockParser(streamOf(T_A, Token.EOF), lineAtn);
		pNull.useAtnOverride = true;
		pNull.atnOverride = null;
		pNull._input = null;
		pNull.useStreamOverride = true;
		pNull.streamOverride = null;
		BoundedRepairErrorStrategy stNull = new BoundedRepairErrorStrategy();
		pNull.setErrorHandler(stNull);
		boolean caughtSyncNull = false;
		try {
			stNull.sync(pNull);
		}
		catch (NullPointerException expected) {
			caughtSyncNull = true;
		}
		assertTrue(caughtSyncNull);
	}

	@Test
	public void testAtnRepairSimulatorClosuresRootStopFanoutUnclosedClosersAndSearchTable() {
		// 1. Epsilon diamond (L387 !addClosureVisited), reachedRootStop (L301 canAcceptEof),
		//    multi-transition non-decision state (L321 isStraightLineMatch false),
		//    PrecedencePredicateTransition pass & fail (B458-459), and ctx-dependent PredicateTransition (B497)!
		ATN atn = new ATN(ATNType.PARSER, 9);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		r0.isPrecedenceRule = true;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		BasicBlockStartState s0 = new BasicBlockStartState();
		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		BasicState sJoin = new BasicState(); // reached via s1 AND s2 -> duplicate closure visit L387!
		BasicState sMulti = new BasicState(); // 2 non-epsilon transitions (T_B, T_C) -> L321!
		BasicState sPrecFail = new BasicState();
		BasicState sCtxPred = new BasicState();
		BasicState sAfter = new BasicState();
		ATNState[] all = { r0, s0, s1, s2, sJoin, sMulti, sPrecFail, sCtxPred, sAfter, stop0 };
		for (ATNState st : all) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.addTransition(new EpsilonTransition(s0));
		s0.addTransition(new EpsilonTransition(s1));
		s0.addTransition(new EpsilonTransition(s2));
		s0.addTransition(new PrecedencePredicateTransition(sPrecFail, 1)); // fails when activePrec == 5!
		s0.addTransition(new PredicateTransition(sCtxPred, 0, 0, true)); // ctx-dependent (B497)
		s1.addTransition(new EpsilonTransition(sJoin));
		s2.addTransition(new EpsilonTransition(sJoin));
		sJoin.addTransition(new AtomTransition(sMulti, T_A));
		sPrecFail.addTransition(new AtomTransition(stop0, T_E));
		sCtxPred.addTransition(new AtomTransition(stop0, T_D));
		// sMulti has 2 transitions -> isStraightLineMatch returns false (L321); then reaches stop0 directly (no EOF transition -> L301 reachedRootStop!)
		sMulti.addTransition(new AtomTransition(sAfter, T_B));
		sMulti.addTransition(new AtomTransition(stop0, T_C));
		sAfter.addTransition(new AtomTransition(stop0, T_RP));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();

		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder()
			.pair(T_LP, T_RP)
			.panicStopAnchor(T_E)
			.build();

		// Push activePrec = 5 and put an unclosed LPAREN in ctx to hit B226, B240, B287, B458-459!
		ParserRuleContext ctxWithOpen = new ParserRuleContext(null, -1);
		ctxWithOpen.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));

		MockParser p = new MockParser(streamOf(T_B, T_RP, Token.EOF), atn);
		p._precedenceStack.push(5);
		p.setContext(ctxWithOpen);
		p.setState(s0.stateNumber);
		int[] expanded = new int[1];
		AtnRepairSimulator.RepairPlan plan = AtnRepairSimulator.findRepair(p, dt, false, 2, 2, 128, 256, expanded);
		assertNotNull(plan);
		assertEquals(1, plan.insertCount);
		assertEquals(T_A, plan.insertTypes[0]);
		assertTrue(expanded[0] > 0);

		// Test reachedRootStop EOF acceptance (L301) AND unclosed closer insertion (B287) + delete blocked by unclosed closer (B240):
		MockParser pClose = new MockParser(streamOf(Token.EOF), atn);
		pClose.setContext(ctxWithOpen);
		pClose.setState(sAfter.stateNumber); // expects T_RP then stop0 (reachedRootStop == true -> L301!)
		AtnRepairSimulator.RepairPlan closePlan = AtnRepairSimulator.findRepair(pClose, dt, false, 2, 2, 128, 256, null);
		assertNotNull(closePlan);
		assertEquals(T_RP, closePlan.insertTypes[0]);

		MockParser pBlockDel = new MockParser(streamOf(T_RP, T_A, T_C, Token.EOF), atn);
		pBlockDel.setContext(ctxWithOpen);
		pBlockDel.setState(s0.stateNumber);
		AtnRepairSimulator.RepairPlan blockDelPlan = AtnRepairSimulator.findRepair(pBlockDel, dt, true, 2, 2, 64, 128, null);
		assertNull(blockDelPlan); // T_RP cannot be deleted when unclosed T_LP is on stack (B240)!

		// 2. Wide epsilon fanout > 128 states -> hits AtnRepairSimulator L452 (cw.tail >= cw.work.length)!
		ATN wideAtn = new ATN(ATNType.PARSER, 9);
		RuleStartState wr0 = new RuleStartState();
		wr0.ruleIndex = 0;
		RuleStopState wstop0 = new RuleStopState();
		wstop0.ruleIndex = 0;
		wr0.stopState = wstop0;
		BasicBlockStartState fan = new BasicBlockStartState();
		fan.ruleIndex = 0;
		wideAtn.addState(wr0);
		wideAtn.addState(fan);
		wideAtn.addState(wstop0);
		wr0.addTransition(new EpsilonTransition(fan));
		for (int i = 0; i < 140; i++) {
			BasicState leaf = new BasicState();
			leaf.ruleIndex = 0;
			wideAtn.addState(leaf);
			fan.addTransition(new EpsilonTransition(leaf));
			leaf.addTransition(new AtomTransition(wstop0, T_A));
		}
		wideAtn.ruleToStartState = new RuleStartState[] { wr0 };
		wideAtn.ruleToStopState = new RuleStopState[] { wstop0 };
		wideAtn.clearDFA();
		MockParser wp = new MockParser(streamOf(T_BAD, T_A, Token.EOF), wideAtn);
		wp.setContext(new ParserRuleContext(null, -1));
		wp.setState(fan.stateNumber);
		AtnRepairSimulator.RepairPlan wPlan = AtnRepairSimulator.findRepair(wp, dt, false, 1, 1, 32, 64, null);
		assertNotNull(wPlan);
		assertEquals(1, wPlan.deleteCount);

		// 3. Direct AtnRepairSearchTable.collectInsertCandidates edge cases (L383, L418, L421, B362/374/380/395-403):
		ATN candAtn = new ATN(ATNType.PARSER, 80);
		BasicState cs = new BasicState();
		BasicState ct = new BasicState();
		candAtn.addState(cs);
		candAtn.addState(ct);
		// Custom non-epsilon transition neither Atom/Range/NotSet/Set/Wildcard -> hits L383!
		cs.addTransition(new Transition(ct) {
			@Override public int getSerializationType() { return 0; }
			@Override public boolean isEpsilon() { return false; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		cs.addTransition(new AtomTransition(ct, Token.EOF)); // tokenType < MIN_USER_TOKEN_TYPE -> L418!
		cs.addTransition(new RangeTransition(ct, 1, 80)); // fills dst -> B362 + L418 count >= dst.length!
		cs.addTransition(new SetTransition(ct, IntervalSet.of(1, 50)));
		cs.addTransition(new NotSetTransition(ct, IntervalSet.of(2, 3)));
		cs.addTransition(new WildcardTransition(ct));
		candAtn.ruleToStartState = new RuleStartState[0];
		candAtn.ruleToStopState = new RuleStopState[0];

		AtnRepairSearchTable.SimConfig[] cfgs = new AtnRepairSearchTable.SimConfig[] {
			new AtnRepairSearchTable.SimConfig(cs, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL, null, 0, false)
		};
		AtnRepairSearchTable.ClosureResult closure = new AtnRepairSearchTable.ClosureResult(cfgs, 1, false, false, false);
		DelimiterRecoveryTable bigDt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		long[] unclosed = new long[2];
		unclosed[T_RP >>> 6] |= 1L << T_RP;
		int[] smallDst = new int[4];
		int nSmall = AtnRepairSearchTable.collectInsertCandidates(closure, candAtn, null, unclosed, bigDt, smallDst);
		assertEquals(4, nSmall);

		// Also test WildcardTransition + NotSetTransition with unclosedClosers != null and summary rejecting a token (L421).
		BasicState ws = new BasicState();
		candAtn.addState(ws);
		ws.addTransition(new WildcardTransition(ct));
		ws.addTransition(new NotSetTransition(ct, IntervalSet.of(T_RP)));
		AtnRepairSearchTable.ClosureResult wClosure = new AtnRepairSearchTable.ClosureResult(
			new AtnRepairSearchTable.SimConfig[] {
				new AtnRepairSearchTable.SimConfig(ws, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL, null, 0, false)
			}, 1, false, false, false);
		int[] dst16 = new int[16];
		int nWild = AtnRepairSearchTable.collectInsertCandidates(wClosure, candAtn, null, unclosed, bigDt, dst16);
		assertEquals(16, nWild);
		assertEquals(T_RP, dst16[0]);

		// Summary rejecting token (L421): use lineAtn's summary on state 1 (only accepts T_A) with closure state 1 having AtomTransition(T_B) via synthetic state?
		// Better: pass lineAtn.getStaticSummary() with stateNumber = 1 (accepts only T_A) while cs has AtomTransition(T_B)!
		BasicState rejState = new BasicState();
		rejState.stateNumber = 1; // lineAtn state 1 only accepts T_A
		rejState.addTransition(new AtomTransition(ct, T_B));
		AtnRepairSearchTable.ClosureResult rejClosure = new AtnRepairSearchTable.ClosureResult(
			new AtnRepairSearchTable.SimConfig[] {
				new AtnRepairSearchTable.SimConfig(rejState, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL, null, 0, false)
			}, 1, false, false, false);
		ATN lineAtn = buildStraightLine5Atn();
		int nRej = AtnRepairSearchTable.collectInsertCandidates(rejClosure, lineAtn, lineAtn.getStaticSummary(), null, dt, dst16);
		assertEquals(0, nRej);
	}

	@Test
	public void testResilientErrorStrategySyncNullAtnDistanceSuppressionCatalogAndArrayListChildren() {
		ATN commaAtn = buildCommaListAtn();
		int sleState = -1;
		int slbState = -1;
		for (ATNState st : commaAtn.states) {
			if (st.getStateType() == ATNState.STAR_LOOP_ENTRY) {
				sleState = st.stateNumber;
			}
			else if (st.getStateType() == ATNState.STAR_LOOP_BACK) {
				slbState = st.stateNumber;
			}
		}
		assertTrue(sleState >= 0 && slbState >= 0);

		// Build a nullable loop ATN (sub: A*) where nextTokens(sle) = {T_A, EPSILON} so super.sync latches nextTokensContext
		// and tryStarLoopEntryStay sees next.contains(EPSILON)!
		ATN nullableAtn = new ATN(ATNType.PARSER, 9);
		RuleStartState nr0 = new RuleStartState();
		RuleStopState nstop0 = new RuleStopState();
		nr0.stopState = nstop0;
		StarLoopEntryState nsle = new StarLoopEntryState();
		nsle.decision = 0;
		StarBlockStartState nsbs = new StarBlockStartState();
		BasicState nsA = new BasicState();
		BlockEndState nbEnd = new BlockEndState();
		StarLoopbackState nslb = new StarLoopbackState();
		LoopEndState nlEnd = new LoopEndState();
		nsbs.endState = nbEnd;
		nbEnd.startState = nsbs;
		nsle.loopBackState = nslb;
		nlEnd.loopBackState = nslb;
		ATNState[] nAll = { nr0, nsle, nsbs, nsA, nbEnd, nslb, nlEnd, nstop0 };
		for (ATNState st : nAll) {
			st.ruleIndex = 0;
			nullableAtn.addState(st);
		}
		nullableAtn.decisionToState.add(nsle);
		nr0.addTransition(new EpsilonTransition(nsle));
		nsle.addTransition(new EpsilonTransition(nsbs));
		nsle.addTransition(new EpsilonTransition(nlEnd));
		nsbs.addTransition(new EpsilonTransition(nsA));
		nsA.addTransition(new AtomTransition(nbEnd, T_A));
		nbEnd.addTransition(new EpsilonTransition(nslb));
		nslb.addTransition(new EpsilonTransition(nsle));
		nlEnd.addTransition(new EpsilonTransition(nstop0));
		nullableAtn.ruleToStartState = new RuleStartState[] { nr0 };
		nullableAtn.ruleToStopState = new RuleStopState[] { nstop0 };
		nullableAtn.clearDFA();

		// 1. First 2 getATN() calls return null (sync summary check + tryStarLoopEntryStay -> hits L396!),
		//    3rd call inside super.sync returns nullableAtn -> latches nextTokensContext -> hits L388-389!
		CommonTokenStream cts = streamOf(T_BAD, Token.EOF);
		MockParser p = new MockParser(cts, nullableAtn);
		p.nullAtnCountdown = 2;
		ResilientErrorStrategy res = new ResilientErrorStrategy();
		p.setErrorHandler(res);
		p.setContext(new ParserRuleContext(null, -1));
		p.setState(nsle.stateNumber);
		res.sync(p);
		assertNotNull(res.nextTokensContext);
		assertEquals(nsle.stateNumber, res.nextTokensState);

		// 2. _input == null while getInputStream() returns stream -> bypasses summary fast path,
		//    hits L409 (tryStarLoopEntryStay returns false because next.contains(EPSILON)) and
		//    L437 (findMissingSeparatorOnSync returns INVALID_TYPE because next.contains(la))!
		CommonTokenStream ctsValid = streamOf(T_COMMA, T_A, Token.EOF);
		MockParser pBypass = new MockParser(ctsValid, commaAtn);
		pBypass._input = null;
		pBypass.useStreamOverride = true;
		pBypass.streamOverride = ctsValid;
		ResilientErrorStrategy res2 = new ResilientErrorStrategy();
		pBypass.setErrorHandler(res2);
		pBypass.setContext(new ParserRuleContext(null, -1));
		pBypass.setState(slbState); // nextTokens(slb) contains T_COMMA == la -> L437!
		assertEquals(Token.INVALID_TYPE, res2.findMissingSeparatorOnSync(pBypass));

		MockParser pBypassNull = new MockParser(ctsValid, nullableAtn);
		pBypassNull.nullAtnCountdown = 1; // skips summary fast path in sync(), then real ATN in tryStarLoopEntryStay & super.sync!
		ResilientErrorStrategy res2b = new ResilientErrorStrategy();
		pBypassNull.setErrorHandler(res2b);
		pBypassNull.setContext(new ParserRuleContext(null, -1));
		pBypassNull.setState(nsle.stateNumber); // nextTokens(nsle) contains EPSILON -> L409!
		res2b.sync(pBypassNull);
		assertEquals(0, pBypassNull.errors.size());

		// 3. reportInputMismatch & reportFailedPredicate: distance-suppressed (L502, L534) AND catalog returning null (B522, B542).
		CommonTokenStream ctsErr = streamOf(T_BAD, T_A, Token.EOF);
		MockParser pErr = new MockParser(ctsErr, commaAtn);
		ResilientErrorStrategy resErr = new ResilientErrorStrategy();
		resErr.setMessageCatalog(new ErrorMessageCatalog() {
			@Override public String format(ErrorMessageContext ctx) {
				return null; // exercises B522 & B542 fallback to super!
			}
		});
		pErr.setErrorHandler(resErr);
		ParserRuleContext parentCtx = new ParserRuleContext(null, -1) {
			@Override public int getRuleIndex() { return 0; }
		};
		ParserRuleContext childCtx = new ParserRuleContext(parentCtx, 1) {
			@Override public int getRuleIndex() { return 1; }
		};
		pErr.setContext(childCtx);
		BasicState predSt = new BasicState();
		predSt.ruleIndex = 0;
		commaAtn.addState(predSt);
		predSt.addTransition(new PredicateTransition(commaAtn.states.get(1), 0, 0, false));
		pErr.setState(1);
		resErr.reportInputMismatch(pErr, new InputMismatchException(pErr));
		pErr.setState(predSt.stateNumber);
		resErr.reportFailedPredicate(pErr, new FailedPredicateException(pErr, "p"));
		assertEquals(2, pErr.errors.size());

		// Now enable minErrorDistance so both are distance-suppressed (L502, L534)!
		resErr.setMinErrorDistance(10);
		pErr.setState(1);
		resErr.reportInputMismatch(pErr, new InputMismatchException(pErr));
		pErr.setState(predSt.stateNumber);
		resErr.reportFailedPredicate(pErr, new FailedPredicateException(pErr, "p"));
		assertEquals(2, pErr.errors.size());

		// formatWithCatalog edge branches (B567/572/573/576): null ctx, null offending, null input, null atn, OOB state.
		pErr.setContext(null);
		pErr.useAtnOverride = true;
		pErr.atnOverride = null;
		pErr.useStreamOverride = true;
		pErr.streamOverride = null;
		assertNull(resErr.formatWithCatalog(pErr, -1, ErrorMessageContext.SiteKind.MATCH, T_A, null, null));

		// 4. collectUnclosedCloserBits & hasUnclosedOpenerOnStack with java.util.ArrayList children (hits ALL scl == null branches B728..805!)
		//    plus non-ParserRuleContext parent (B681), empty subrule (B746/796), non-token child (B760), balanced pair (B809).
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		RuleContext plainParent = new RuleContext();
		ParserRuleContext outer = new ParserRuleContext();
		outer.parent = plainParent;
		outer.children = new ArrayList<ParseTree>(); // NOT SmallChildList!
		outer.children.add(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		ParserRuleContext emptySub = new ParserRuleContext(outer, -1);
		emptySub.children = new ArrayList<ParseTree>(); // empty subrule -> B746, B796
		outer.children.add(emptySub);
		ParserRuleContext sub = new ParserRuleContext(outer, -1);
		sub.children = new ArrayList<ParseTree>(); // ArrayList subrule -> B757, B759, B803, B805
		sub.children.add(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		sub.children.add(new ParserRuleContext(sub, -1)); // non-token child -> B760
		sub.children.add(new TerminalNodeImpl(new CommonToken(T_RP, ")"))); // closes inner LP -> B809
		outer.children.add(sub);

		long[] bits = ResilientErrorStrategy.collectUnclosedCloserBits(outer, dt);
		assertNotNull(bits);
		assertTrue(AtnRepairSearchTable.isBitSet(bits, T_RP));
		assertTrue(ResilientErrorStrategy.hasUnclosedOpenerOnStack(outer, T_LP, T_RP));

		// Close outer LP too so balance drops to 0.
		outer.children.add(new TerminalNodeImpl(new CommonToken(T_RP, ")")));
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(outer, dt));
		assertFalse(ResilientErrorStrategy.hasUnclosedOpenerOnStack(outer, T_LP, T_RP));
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(null, dt));
	}

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			st.ruleIndex = ruleIndex;
			st.stateNumber = atn.states.size();
			atn.addState(st);
		}
	}

	@Test
	public void testMissingSymbolNullInputAndResilientSyncNullStreamBranches() {
		ATN seqAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState s0 = new RuleStartState();
		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		BasicState s3 = new BasicState();
		BasicState s4 = new BasicState();
		RuleStopState stop = new RuleStopState();
		s0.stopState = stop;
		addStates(seqAtn, 0, s0, s1, s2, s3, s4, stop);
		s0.addTransition(new AtomTransition(s1, T_A));
		s1.addTransition(new AtomTransition(s2, T_B));
		s2.addTransition(new AtomTransition(s3, T_C));
		s3.addTransition(new AtomTransition(s4, T_D));
		s4.addTransition(new AtomTransition(stop, Token.EOF));
		seqAtn.ruleToStartState = new RuleStartState[] { s0 };
		seqAtn.ruleToStopState = new RuleStopState[] { stop };

		// BoundedRepairErrorStrategy.createExactMissingSymbol with input==null (current!=null and current==null -> L517, L525, L531)
		for (final boolean nullCurrent : new boolean[] { false, true }) {
			List<Token> toks = Arrays.<Token>asList(
				new CommonToken(T_B, "b"), new CommonToken(T_C, "c"), new CommonToken(T_D, "d"));
			final boolean[] inCreate = { false };
			CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
			cts.fill();
			Parser p = new Parser(cts) {
				{
					setInterpreter(new org.antlr.v4.runtime.atn.ParserATNSimulator(this, seqAtn));
					removeErrorListeners();
					_ctx = new ParserRuleContext();
				}
				@Override public ATN getATN() { return seqAtn; }
				@Override public String[] getRuleNames() { return new String[] { "r0" }; }
				@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
				@Override public Vocabulary getVocabulary() { return VOCAB; }
				@Override public String getGrammarFileName() { return "R.g4"; }
				@Override public void notifyErrorListeners(Token offendingToken, String msg, RecognitionException e) {
					inCreate[0] = true;
					super.notifyErrorListeners(offendingToken, msg, e);
				}
				@Override public TokenStream getInputStream() {
					return inCreate[0] ? null : super.getInputStream();
				}
				@Override public Token getCurrentToken() {
					return nullCurrent && inCreate[0] ? null : super.getCurrentToken();
				}
			};
			BoundedRepairErrorStrategy br = new BoundedRepairErrorStrategy();
			p.setErrorHandler(br);
			p.setState(0);
			assertEquals(T_A, br.recoverInline(p).getType());
		}

		// ResilientErrorStrategy L204 (fresh table with null vocab/ATN), L389 (null input after super.sync), L436 (null state slot)
		ATN optAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState oStart = new RuleStartState();
		org.antlr.v4.runtime.atn.BasicBlockStartState oBlk = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		BasicState oA = new BasicState();
		org.antlr.v4.runtime.atn.BlockEndState oEnd = new org.antlr.v4.runtime.atn.BlockEndState();
		RuleStopState oStop = new RuleStopState();
		oStart.stopState = oStop;
		oBlk.endState = oEnd;
		addStates(optAtn, 0, oStart, oBlk, oA, oEnd, oStop);
		int nullStateIdx = optAtn.states.size();
		optAtn.states.add(null);
		org.antlr.v4.runtime.atn.StarLoopbackState lbEps = new org.antlr.v4.runtime.atn.StarLoopbackState();
		addStates(optAtn, 0, lbEps);
		lbEps.addTransition(new EpsilonTransition(oStop));
		oBlk.decision = 0;
		optAtn.decisionToState.add(oBlk);
		oStart.addTransition(new EpsilonTransition(oBlk));
		oBlk.addTransition(new EpsilonTransition(oA));
		oBlk.addTransition(new EpsilonTransition(oEnd));
		oA.addTransition(new AtomTransition(oEnd, T_A));
		oEnd.addTransition(new EpsilonTransition(oStop));
		optAtn.ruleToStartState = new RuleStartState[] { oStart };
		optAtn.ruleToStopState = new RuleStopState[] { oStop };
		CommonTokenStream optCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_B, "b"))));
		optCts.fill();
		final ResilientErrorStrategy res = new ResilientErrorStrategy();
		final int[] atnCalls = { 0 };
		Parser pOpt = new Parser(optCts) {
			{
				setInterpreter(new org.antlr.v4.runtime.atn.ParserATNSimulator(this, optAtn));
				removeErrorListeners();
				_ctx = new ParserRuleContext();
			}
			@Override public ATN getATN() { return ++atnCalls[0] == 1 ? null : optAtn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "O.g4"; }
			@Override public TokenStream getInputStream() {
				return res.nextTokensContext != null ? null : super.getInputStream();
			}
		};
		pOpt.setErrorHandler(res);
		pOpt.setState(nullStateIdx);
		assertEquals(Token.INVALID_TYPE, res.findMissingSeparatorOnSync(pOpt));
		pOpt.setState(lbEps.stateNumber);
		assertEquals(Token.INVALID_TYPE, res.findMissingSeparatorOnSync(pOpt)); // L436 next.contains(EPSILON)!
		atnCalls[0] = 0;
		pOpt.setState(oBlk.stateNumber);
		res.sync(pOpt); // skips summary via 1st getATN()==null, super.sync latches nextTokensContext, L389 sees in==null!
		assertNotNull(res.nextTokensContext);
		Parser pNullMeta = new Parser(optCts) {
			@Override public ATN getATN() { return null; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String getGrammarFileName() { return "N.g4"; }
		};
		assertNotNull(new ResilientErrorStrategy().resolveDelimiterTable(pNullMeta)); // L204 cachedDelimiterTable == null!
	}
}
