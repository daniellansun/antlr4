/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link ParserDiagnostics}, {@link ResilientErrorStrategy},
 * {@link ParserErrorDispatchSupport}, {@link ParserInterpreter}, {@link Parser},
 * {@link DefaultErrorStrategy}, {@link DiagnosticErrorListener},
 * {@link RecognitionException}, {@link Recognizer}, {@link RuleContext}, and
 * {@link VocabularyImpl}.
 */
public class TestCovIter1RuntimeCoreParserDiagnostics {

	private static CommonToken tok(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static CommonTokenStream streamOf(Token... tokens) {
		List<Token> list = Arrays.asList(tokens);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(list));
		cts.fill();
		return cts;
	}

	/**
	 * Builds a simple parser ATN for rule 0: {@code ( ',' ID )* EOF} with
	 * explicit StarLoopEntryState, BlockStartState, AtomTransition(','), AtomTransition(ID),
	 * BlockEndState, StarLoopbackState, LoopEndState.
	 */
	private static ATN buildLoopParserAtn(int sepType, int elemType) {
		ATN atn = new ATN(ATNType.PARSER, Math.max(sepType, elemType));
		RuleStartState rStart = new RuleStartState();
		rStart.ruleIndex = 0;
		RuleStopState rStop = new RuleStopState();
		rStop.ruleIndex = 0;
		rStart.stopState = rStop;

		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.ruleIndex = 0;
		loopEntry.decision = 0;

		org.antlr.v4.runtime.atn.StarBlockStartState blkStart = new org.antlr.v4.runtime.atn.StarBlockStartState();
		blkStart.ruleIndex = 0;
		BlockEndState blkEnd = new BlockEndState();
		blkEnd.ruleIndex = 0;
		blkStart.endState = blkEnd;
		blkEnd.startState = blkStart;

		BasicState afterSep = new BasicState();
		afterSep.ruleIndex = 0;
		StarLoopbackState loopBack = new StarLoopbackState();
		loopBack.ruleIndex = 0;
		loopEntry.loopBackState = loopBack;
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		loopEnd.loopBackState = loopBack;

		atn.addState(rStart);
		atn.addState(loopEntry);
		atn.addState(blkStart);
		atn.addState(afterSep);
		atn.addState(blkEnd);
		atn.addState(loopBack);
		atn.addState(loopEnd);
		atn.addState(rStop);

		atn.ruleToStartState = new RuleStartState[]{ rStart };
		atn.ruleToStopState = new RuleStopState[]{ rStop };
		atn.decisionToState.add(loopEntry);

		rStart.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(blkStart));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		blkStart.addTransition(new AtomTransition(afterSep, sepType));
		afterSep.addTransition(new AtomTransition(blkEnd, elemType));
		blkEnd.addTransition(new EpsilonTransition(loopBack));
		loopBack.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(rStop));

		atn.decisionToDFA = new DFA[]{ new DFA(loopEntry, 0) };
		return atn;
	}

	private static class MiniParser extends Parser {
		ATN atn;
		String serializedAtn;
		String[] ruleNames = { "start" };
		Vocabulary vocab = new VocabularyImpl(new String[]{ null, "','", "'a'", "';'" }, new String[]{ null, "COMMA", "ID", "SEMI" });

		MiniParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			if (atn != null) {
				this._interp = new ParserATNSimulator(this, atn);
			}
		}

		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return null; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String getSerializedATN() { return serializedAtn; }

		void callMatchStarPredict(int startState, int matchState, int loopBackState, int decision, int continueAlt, int ttype) {
			_matchStarPredict(startState, matchState, loopBackState, decision, continueAlt, ttype);
		}
	}

	@Test
	public void testParserDiagnosticsBypassCacheListenersContinuationsLineStartAndSeparators() {
		ATN loopAtn = buildLoopParserAtn(1, 2);
		String ser1 = new String(ATNSerializer.getSerializedAsChars(loopAtn, Collections.singletonList("start")));
		String ser2 = new String(ser1.toCharArray()); // distinct String identity, equal content!

		// 1. getATNWithBypassAlts: same concrete class with two distinct String identities -> hits L82 false & L91-92 markDynamic!
		MiniParser p1 = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), loopAtn);
		p1.serializedAtn = ser1;
		assertNotNull(p1.getATNWithBypassAlts());
		p1.serializedAtn = ser2;
		assertNotNull(p1.getATNWithBypassAlts()); // L82 false -> L91-92!

		// 2. addParseListener & removeParseListener (L245, L253-254)
		ParseTreeListener l1 = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		ParseTreeListener l2 = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		p1.addParseListener(l1);
		p1.addParseListener(l2); // L245 _parseListeners != null
		p1.removeParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}); // L253 remove() == false
		p1.removeParseListener(l1); // L254 isEmpty() == false
		p1.removeParseListener(l2); // L254 isEmpty() == true -> null

		// 3. getExpectedContinuationTokens, collectDeadEndContinuations, reachesEmptyLocal, canUseSummaryNextTokens
		//    a) recognizer == null (L551 false, L552 atn == null)
		NoViableAltException nvaNullRec = new NoViableAltException(null, p1.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), new ATNConfigSet(), null);
		assertNull(ParserDiagnostics.getExpectedContinuationTokens(nvaNullRec));

		//    b) staticExpected non-null but empty (L546 false2) + empty deadEnds (L552 true2)
		p1.setState(2);
		NoViableAltException nvaEmptyStatic = new NoViableAltException(p1, p1.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), new ATNConfigSet(), new ParserRuleContext(), new IntervalSet());
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvaEmptyStatic));

		//    c) All configs fail semantic predicate -> expected.isNil() == true (L556 true)
		ATNConfigSet failPredSet = new ATNConfigSet();
		failPredSet.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL,
			new SemanticContext.Predicate(0, 0, false)));
		MiniParser predFalseParser = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), loopAtn) {
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return false; }
		};
		predFalseParser.setState(2);
		NoViableAltException nvaFailPred = new NoViableAltException(predFalseParser, predFalseParser.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), failPredSet, new ParserRuleContext());
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvaFailPred));

		//    d) reachesEmptyLocal:
		//       - non-empty context reaching EMPTY_FULL only -> returns false (L630!)
		//       - ArrayPredictionContext with EMPTY_LOCAL_STATE_KEY directly (L621-622) & duplicate parent in seen (L625 false2)!
		//       - Two non-summary configs so ll1 != null on 2nd iteration (L581 false)
		//       - Plus outermostConfigSet == true & ruleCtx == null (L567)
		PredictionContext fullOnlyCtx = PredictionContext.EMPTY_FULL.getChild(loopAtn.states.get(2).stateNumber);
		PredictionContext sharedChild = PredictionContext.EMPTY_FULL.getChild(loopAtn.states.get(3).stateNumber);
		PredictionContext dagCtx = PredictionContext.join(sharedChild.getChild(4), sharedChild.getChild(5));
		PredictionContext arrWithEmptyLocal = PredictionContext.join(
			PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL.getChild(loopAtn.states.get(2).stateNumber));
		PredictionContext arrWithEmptyFull = PredictionContext.join(
			PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL.getChild(loopAtn.states.get(2).stateNumber));

		ATNConfigSet multiCfg = new ATNConfigSet();
		ATNState negState = new BasicState();
		negState.stateNumber = -1; // L636 stateNumber < 0
		ATNState oobState = new BasicState();
		oobState.stateNumber = 9999; // L637 stateNumber >= summary.getStateCount()
		multiCfg.add(ATNConfig.create(loopAtn.states.get(1), 1, fullOnlyCtx)); // StarLoopEntry reaches epsilon (L638) + EMPTY_FULL (L630!)
		multiCfg.add(ATNConfig.create(loopAtn.states.get(7), 1, dagCtx));      // RuleStopState (L635) + DAG shared parent (L625 false2) + ll1 != null (L581!)
		multiCfg.add(ATNConfig.create(loopAtn.states.get(7), 1, arrWithEmptyLocal)); // RuleStopState -> reachesEmptyLocal hits L621-622!
		multiCfg.add(ATNConfig.create(loopAtn.states.get(7), 1, arrWithEmptyFull));  // RuleStopState -> reachesEmptyLocal hits L625 parent==null!
		multiCfg.add(ATNConfig.create(negState, 1, PredictionContext.EMPTY_LOCAL));
		multiCfg.add(ATNConfig.create(oobState, 1, PredictionContext.EMPTY_LOCAL));
		// Trigger ATN static summary build via deserialize!
		ATN summarizedAtn = new org.antlr.v4.runtime.atn.ATNDeserializer().deserialize(ser1);
		MiniParser sumParser = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), summarizedAtn);
		sumParser.setState(2);
		NoViableAltException nvaRich = new NoViableAltException(sumParser, sumParser.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), multiCfg, new ParserRuleContext());
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvaRich));

		// L552 deadEnds == null with non-null recognizer
		NoViableAltException nvaNullDeadEnds = new NoViableAltException(sumParser, sumParser.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), null, new ParserRuleContext());
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvaNullDeadEnds));

		// L634 summary == null (ATN with grammarType == LEXER returns null from getStaticSummary())
		ATN noSumAtn = new ATN(ATNType.LEXER, 2);
		BasicState ns0 = new BasicState();
		BasicState ns1 = new BasicState();
		noSumAtn.addState(ns0);
		noSumAtn.addState(ns1);
		ns0.addTransition(new AtomTransition(ns1, 1));
		MiniParser noSumParser = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), noSumAtn);
		noSumParser.setState(0);
		ATNConfigSet noSumCfg = new ATNConfigSet();
		noSumCfg.add(ATNConfig.create(ns0, 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(noSumParser, noSumParser.getInputStream(), tok(1, ",", 0), tok(1, ",", 0), noSumCfg, new ParserRuleContext())));

		// Also with ruleCtx == null (L567 false2) and outermostConfigSet == true (L567 false1) and non-summarized ATN (L634 summary == null)
		ATNConfigSet outerSet = new ATNConfigSet();
		outerSet.setOutermostConfigSet(true);
		outerSet.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(p1, p1.getInputStream(), tok(1, ",", 0), tok(1, ",", 0), outerSet, null)));
		ATNConfigSet nonOuterNullCtx = new ATNConfigSet();
		nonOuterNullCtx.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(p1, p1.getInputStream(), tok(1, ",", 0), tok(1, ",", 0), nonOuterNullCtx, null)));

		// 4. findLineStart (L715-716): '\n' at charIndex 0 (startScan < 0) and '\n' after 'a' (not '\r')
		assertEquals("", ParserDiagnostics.getSourceLine(CharStreams.fromString("\nabc"), 0));
		assertEquals("a", ParserDiagnostics.getSourceLine(CharStreams.fromString("a\nb"), 1));
		assertEquals("ab", ParserDiagnostics.getSourceLine(CharStreams.fromString("ab\r\nc"), 3));

		// 5. detectMissingSeparator, resolveGreedyLoopEntry, findLeadingAtomSeparator (L763-808)
		MiniParser nullAtnP = new MiniParser(streamOf(tok(2, "a", 0), tok(Token.EOF, "<EOF>", 1)), null);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(nullAtnP, loopAtn.states.get(1))); // L763 atn == null

		StarLoopEntryState emptyEntry = new StarLoopEntryState();
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, emptyEntry)); // L763 numTransitions == 0

		StarLoopbackState emptyBack = new StarLoopbackState();
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, emptyBack)); // L792 numTransitions == 0
		StarLoopbackState badTargetBack = new StarLoopbackState();
		badTargetBack.addTransition(new EpsilonTransition(new BasicState()));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, badTargetBack)); // L794 target !instanceof StarLoopEntryState

		// blkEnd == null & blkStart.getNumberOfTransitions() != 1 (L772)
		StarLoopEntryState eNullEnd = new StarLoopEntryState();
		BasicBlockStartState blkNullEnd = new BasicBlockStartState();
		blkNullEnd.endState = null;
		eNullEnd.addTransition(new EpsilonTransition(blkNullEnd));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, eNullEnd));

		StarLoopEntryState eTwoTrans = new StarLoopEntryState();
		BasicBlockStartState blkTwo = new BasicBlockStartState();
		blkTwo.endState = new BlockEndState();
		blkTwo.addTransition(new EpsilonTransition(blkTwo.endState));
		blkTwo.addTransition(new EpsilonTransition(blkTwo.endState));
		eTwoTrans.addTransition(new EpsilonTransition(blkTwo));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, eTwoTrans));

		// findLeadingAtomSeparator L808 exits: cur == blkEnd, cur.stateNumber < 0, cur.getNumberOfTransitions() != 1
		StarLoopEntryState eHitEnd = new StarLoopEntryState();
		BasicBlockStartState bHitEnd = new BasicBlockStartState();
		bHitEnd.stateNumber = 1;
		BlockEndState beHitEnd = new BlockEndState();
		beHitEnd.stateNumber = 2;
		bHitEnd.endState = beHitEnd;
		bHitEnd.addTransition(new EpsilonTransition(beHitEnd));
		eHitEnd.addTransition(new EpsilonTransition(bHitEnd));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, eHitEnd));

		StarLoopEntryState eNegNum = new StarLoopEntryState();
		BasicBlockStartState bNegNum = new BasicBlockStartState();
		bNegNum.stateNumber = -1;
		bNegNum.endState = new BlockEndState();
		bNegNum.addTransition(new EpsilonTransition(bNegNum.endState));
		eNegNum.addTransition(new EpsilonTransition(bNegNum));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, eNegNum));

		StarLoopEntryState eZeroNext = new StarLoopEntryState();
		BasicBlockStartState bZeroNext = new BasicBlockStartState();
		bZeroNext.stateNumber = 1;
		BasicState deadEnd = new BasicState();
		deadEnd.stateNumber = 2; // 0 transitions!
		bZeroNext.endState = new BlockEndState();
		bZeroNext.addTransition(new EpsilonTransition(deadEnd));
		eZeroNext.addTransition(new EpsilonTransition(bZeroNext));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p1, eZeroNext));

		// sep.label == Token.EOF (L776)
		ATN eofSepAtn = buildLoopParserAtn(Token.EOF, 2);
		MiniParser eofSepP = new MiniParser(streamOf(tok(2, "a", 0), tok(Token.EOF, "<EOF>", 1)), eofSepAtn);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(eofSepP, eofSepAtn.states.get(1)));

		// L780-782: input == null (la1 == EOF), input at EOF (la1 == EOF), input at sep.label (la1 == 1)
		MiniParser nullInputP = new MiniParser(null, loopAtn);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(nullInputP, loopAtn.states.get(1)));
		MiniParser atEofP = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), loopAtn);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(atEofP, loopAtn.states.get(1)));
		MiniParser atSepP = new MiniParser(streamOf(tok(1, ",", 0), tok(Token.EOF, "<EOF>", 1)), loopAtn);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(atSepP, loopAtn.states.get(1)));

		// 6. replaceOuterAltContext (L874, L876) & unrollRecursionContextsSlow (L894-896)
		MiniParser ctxP = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), loopAtn);
		ctxP._ctx = new ParserRuleContext();
		ctxP.setBuildParseTree(true);
		ParserDiagnostics.replaceOuterAltContext(ctxP, new ParserRuleContext()); // parent == null (L876 false)
		ctxP.setBuildParseTree(false);
		ParserDiagnostics.replaceOuterAltContext(ctxP, new ParserRuleContext()); // _buildParseTrees == false (L874 false)

		ParserRuleContext parentCtx = new ParserRuleContext();
		ParserRuleContext retCtx = new ParserRuleContext();
		ctxP._ctx = parentCtx;
		ctxP.setBuildParseTree(true);
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, parentCtx, retCtx); // L894 true -> L895-896!
		assertEquals(1, parentCtx.getChildCount());
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, null, new ParserRuleContext()); // parentctx == null (L894 false2)
		ctxP.setBuildParseTree(false);
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, parentCtx, new ParserRuleContext()); // !buildParseTrees (L894 false1)
	}

	@Test
	public void testResilientErrorStrategyAndParserErrorDispatchSupportEdges() {
		ATN loopAtn = buildLoopParserAtn(1, 2);
		ResilientErrorStrategy res = new ResilientErrorStrategy();

		// 1. structuralTokens cache miss when maxTok changes with same vocab (L109)
		ATN otherMaxAtn = buildLoopParserAtn(1, 5);
		MiniParser p1 = new MiniParser(streamOf(tok(2, "a", 0), tok(Token.EOF, "<EOF>", 1)), loopAtn);
		p1.removeErrorListeners();
		p1.setErrorHandler(res);
		p1.setState(2);
		assertNull(res.singleTokenDeletion(p1)); // populates cachedVocab & cachedMaxTok=2
		p1.atn = otherMaxAtn;
		p1._interp = new ParserATNSimulator(p1, otherMaxAtn);
		assertNull(res.singleTokenDeletion(p1)); // same vocab, different maxTok=5 -> L109 false2!
		p1.atn = loopAtn;
		p1._interp = new ParserATNSimulator(p1, loopAtn);

		// 2. sync() with nextTokensContext already non-null (L203, L208 false) and getInputStream() returning null (L210 false)
		p1._ctx = new ParserRuleContext();
		p1.setState(1); // StarLoopEntryState (reaches epsilon, so super.sync sets nextTokensContext!)
		final CommonTokenStream semiStream = streamOf(tok(3, ";", 0), tok(Token.EOF, "<EOF>", 1));
		final int[] calls = { 0 };
		MiniParser nullAfterSyncParser = new MiniParser(semiStream, loopAtn) {
			@Override
			public TokenStream getInputStream() {
				// super.sync calls getInputStream() once (for LT(1)), then ResilientErrorStrategy L209 calls it!
				calls[0]++;
				return calls[0] >= 2 ? null : super.getInputStream();
			}
		};
		nullAfterSyncParser._ctx = new ParserRuleContext();
		nullAfterSyncParser.removeErrorListeners();
		nullAfterSyncParser.setErrorHandler(res);
		nullAfterSyncParser.setState(1);
		res.nextTokensContext = null;
		res.sync(nullAfterSyncParser); // sets nextTokensContext != null, L210 in == null -> -1!
		assertSame(nullAfterSyncParser._ctx, res.nextTokensContext);
		assertEquals(1, res.nextTokensState);
		// Call sync again while nextTokensContext != null -> hadNextTokens == true -> L208 false!
		res.sync(p1);
		assertSame(nullAfterSyncParser._ctx, res.nextTokensContext);

		// 3. findMissingSeparatorOnSync: state < 0, state >= size, s == null, STAR_LOOP_BACK with epsilon in nextTokens (L220, L224, L229)
		res.reset(p1);
		ATN withNullState = buildLoopParserAtn(1, 2);
		withNullState.states.add(null);
		MiniParser pNullSt = new MiniParser(streamOf(tok(3, ";", 0), tok(Token.EOF, "<EOF>", 1)), withNullState);
		pNullSt._ctx = new ParserRuleContext();
		pNullSt.removeErrorListeners();
		pNullSt.setErrorHandler(res);
		pNullSt.setState(-1);
		try {
			res.sync(pNullSt); // findMissingSeparatorOnSync returns INVALID_TYPE on state < 0, then super.sync throws IOOBE
			fail("expected IndexOutOfBoundsException for state -1");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		pNullSt.setState(999);
		try {
			res.sync(pNullSt); // findMissingSeparatorOnSync returns INVALID_TYPE on state >= size, then super.sync throws IOOBE
			fail("expected IndexOutOfBoundsException for state 999");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		pNullSt.setState(withNullState.states.size() - 1); // null state slot!
		try {
			res.sync(pNullSt); // findMissingSeparatorOnSync sees s == null, then super.sync throws NPE
			fail("expected NullPointerException for null ATN state");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		// STAR_LOOP_BACK state (index 5) whose loopEntry reaches epsilon -> atn.nextTokens(loopBack) contains EPSILON (L229 true2)!
		pNullSt.setState(5);
		res.sync(pNullSt);
		assertFalse(res.inErrorRecoveryMode(pNullSt));
		assertEquals(0, pNullSt.getNumberOfSyntaxErrors());

		// 4. reportNoViableAlternative when expected == null and when expected.isNil() (L264)
		final List<String> p1Errors = new java.util.ArrayList<String>();
		p1.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
				p1Errors.add(msg);
			}
		});
		NoViableAltException nvaNullExp = new NoViableAltException(null, p1.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), null, null);
		res.reportNoViableAlternative(p1, nvaNullExp);
		assertEquals(1, p1Errors.size());
		assertTrue(p1Errors.get(0).contains("no viable alternative"));
		assertFalse(p1Errors.get(0).contains("expecting"));

		// Zero-transition ATN state yields empty expected IntervalSet -> expected.isNil() == true!
		ATN emptyExpAtn = buildLoopParserAtn(1, 2);
		BasicState deadZeroState = new BasicState();
		emptyExpAtn.addState(deadZeroState);
		MiniParser emptyExpP = new MiniParser(streamOf(tok(1, ",", 0), tok(Token.EOF, "<EOF>", 1)), emptyExpAtn);
		emptyExpP.removeErrorListeners();
		final List<String> emptyExpErrors = new java.util.ArrayList<String>();
		emptyExpP.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
				emptyExpErrors.add(msg);
			}
		});
		emptyExpP.setState(deadZeroState.stateNumber);
		NoViableAltException nvaEmptyExp = new NoViableAltException(emptyExpP, emptyExpP.getInputStream(),
			tok(1, ",", 0), tok(1, ",", 0), null, null);
		res.reportNoViableAlternative(emptyExpP, nvaEmptyExp);
		assertEquals(1, emptyExpErrors.size());
		assertTrue(emptyExpErrors.get(0).contains("no viable alternative"));
		assertFalse(emptyExpErrors.get(0).contains("expecting"));

		// 5. detectMissingSeparatorForMismatch & resolveMismatchState (L291-292, L295, L303-304, L312)
		res.reset(pNullSt);
		// a) nextTokensContext == null, offendingState == -1 -> falls back to recognizer.getState() (L312 false),
		//    then super.reportInputMismatch calls imeNoState.getExpectedTokens() which throws IllegalArgumentException on offendingState == -1!
		InputMismatchException imeNoState = new InputMismatchException(pNullSt);
		imeNoState.setOffendingState(ATNState.INVALID_STATE_NUMBER);
		int[] mismatchStates = { -1, 999, withNullState.states.size() - 1, 1, 5 };
		for (int st : mismatchStates) {
			pNullSt.setState(st);
			try {
				res.reportInputMismatch(pNullSt, imeNoState);
				fail("expected IllegalArgumentException from imeNoState.getExpectedTokens() for state " + st);
			}
			catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains("Invalid state number"));
			}
		}

		// b) nextTokensContext != null with nextTokensState == INVALID_STATE_NUMBER (L303 false2)
		res.nextTokensContext = new ParserRuleContext();
		res.nextTokensState = ATNState.INVALID_STATE_NUMBER;
		try {
			res.reportInputMismatch(pNullSt, imeNoState);
			fail("expected IllegalArgumentException from imeNoState.getExpectedTokens()");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid state number"));
		}

		// c) nextTokensContext != null && nextTokensState != INVALID_STATE_NUMBER with input == null (L304 false1)
		res.nextTokensState = 1;
		MiniParser nullInMismatchP = new MiniParser(null, loopAtn);
		nullInMismatchP.removeErrorListeners();
		nullInMismatchP.setState(1);
		try {
			res.reportInputMismatch(nullInMismatchP, imeNoState);
			fail("expected IllegalArgumentException from imeNoState.getExpectedTokens()");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid state number"));
		}

		// 6. ParserErrorDispatchSupport: syncSlowFallback (L228-230), syncLaSlowFallback (L245, L247), resolveErrorDispatchCache (L266)
		MiniParser dispP = new MiniParser(streamOf(tok(1, ",", 0), tok(Token.EOF, "<EOF>", 1)), loopAtn);
		dispP.setState(1);
		dispP.errorRecoveryMode = false;
		ParserErrorDispatchSupport.syncSlowFallback(dispP); // L228 true, L229 true -> L230!
		assertEquals(1, ParserErrorDispatchSupport.syncLaSlowFallback(dispP)); // L245 false -> L247!
		dispP.errorRecoveryMode = true;
		ParserErrorDispatchSupport.syncSlowFallback(dispP); // L229 false!
		assertEquals(1, ParserErrorDispatchSupport.syncLaSlowFallback(dispP)); // L245 true!

		// resolveErrorDispatchCache L266: hit cached (cached != null && snapshot == snap) AND miss (snapshot != snap)!
		dispP.removeErrorListeners();
		dispP.addErrorListener(new BaseErrorListener());
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP));
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP)); // cache hit!
		dispP.addErrorListener(new BaseErrorListener());
		assertNotNull(ParserErrorDispatchSupport.getErrorListenerDispatch(dispP)); // cache miss!
	}

	@Test
	public void testParserInterpreterParserDefaultErrorAndTinyRecognizerClasses() {
		// 1. ParserInterpreter:
		//    a) _input == null at L332
		ATN loopAtn = buildLoopParserAtn(1, 2);
		ParserInterpreter nullInPi = new ParserInterpreter("T.g4",
			new VocabularyImpl(new String[]{ null, "','", "'a'" }, new String[]{ null, "COMMA", "ID" }),
			Collections.singletonList("start"), loopAtn, null);
		try {
			nullInPi.parse(0);
			fail("expected NullPointerException on null TokenStream");
		}
		catch (NullPointerException expected) {
		}

		//    b) 66-rule ATN: rule 0 calls rule 65 (matching token 1):
		//       - Subclass overriding visitState (!directLoop) exits rule 65 with activeSpineHigh == null (L382 false2)!
		//       - Direct ParserInterpreter with 1-element ruleNames hits zero-consumption cycle on rule 1 >= ruleNames.length (L462 false2)!
		ATN bigAtn = new ATN(ATNType.PARSER, 1);
		bigAtn.ruleToStartState = new RuleStartState[66];
		bigAtn.ruleToStopState = new RuleStopState[66];
		String[] bigNames = new String[66];
		for (int i = 0; i < 66; i++) {
			bigNames[i] = "r" + i;
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState re = new RuleStopState();
			re.ruleIndex = i;
			rs.stopState = re;
			bigAtn.addState(rs);
			bigAtn.addState(re);
			bigAtn.ruleToStartState[i] = rs;
			bigAtn.ruleToStopState[i] = re;
			if (i != 0 && i != 65) {
				rs.addTransition(new EpsilonTransition(re));
			}
		}
		BasicState follow0 = new BasicState();
		follow0.ruleIndex = 0;
		bigAtn.addState(follow0);
		bigAtn.ruleToStartState[0].addTransition(new RuleTransition(bigAtn.ruleToStartState[65], 65, 0, follow0));
		follow0.addTransition(new EpsilonTransition(bigAtn.ruleToStopState[0]));
		bigAtn.ruleToStartState[65].addTransition(new AtomTransition(bigAtn.ruleToStopState[65], 1));

		// !directLoop subclass: visits rule 0 -> calls rule 65 -> exits rule 65 while activeSpineHigh == null (L382 false2)!
		ParserInterpreter nonDirectPi = new ParserInterpreter("Big.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList(bigNames), bigAtn, streamOf(tok(1, "a", 0), tok(Token.EOF, "<EOF>", 1))) {
			@Override
			protected void visitState(ATNState p) {
				super.visitState(p);
			}
		};
		assertNotNull(nonDirectPi.parse(0));

		// Direct ParserInterpreter starting at rule 0 calling rule 65 -> sets activeSpineHigh and clears on exit (L382 true)
		ParserInterpreter directPi65 = new ParserInterpreter("Big.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList(bigNames), bigAtn, streamOf(tok(1, "a", 0), tok(Token.EOF, "<EOF>", 1)));
		assertNotNull(directPi65.parse(0));

		// Zero-consumption cycle on rule 1 where ruleNames only has 1 entry (L462 ruleIndex >= ruleNames.length)!
		ATN cycAtn = new ATN(ATNType.PARSER, 1);
		cycAtn.ruleToStartState = new RuleStartState[2];
		cycAtn.ruleToStopState = new RuleStopState[2];
		for (int i = 0; i < 2; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState re = new RuleStopState();
			re.ruleIndex = i;
			rs.stopState = re;
			cycAtn.addState(rs);
			cycAtn.addState(re);
			cycAtn.ruleToStartState[i] = rs;
			cycAtn.ruleToStopState[i] = re;
		}
		BasicState cf0 = new BasicState(); cf0.ruleIndex = 0; cycAtn.addState(cf0);
		BasicState cf1 = new BasicState(); cf1.ruleIndex = 1; cycAtn.addState(cf1);
		cycAtn.ruleToStartState[0].addTransition(new RuleTransition(cycAtn.ruleToStartState[1], 1, 0, cf0));
		cf0.addTransition(new EpsilonTransition(cycAtn.ruleToStopState[0]));
		cycAtn.ruleToStartState[1].addTransition(new RuleTransition(cycAtn.ruleToStartState[1], 1, 0, cf1));
		cf1.addTransition(new EpsilonTransition(cycAtn.ruleToStopState[1]));
		ParserInterpreter cycPi = new ParserInterpreter("Cyc.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("onlyRule0"), cycAtn, streamOf(tok(Token.EOF, "<EOF>", 0)));
		try {
			cycPi.parse(0);
			fail("expected IllegalStateException for zero-consumption left recursion");
		}
		catch (IllegalStateException ex) {
			assertTrue(ex.getMessage().contains("rule#1"));
		}

		// ParserInterpreter.recover(InputMismatchException) when expectedTokens.isNil() == true (L806 false)
		ATN deadPiAtn = buildLoopParserAtn(1, 2);
		BasicState deadPiSt = new BasicState();
		deadPiAtn.addState(deadPiSt);
		ParserInterpreter recPi = new ParserInterpreter("R.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("start"), deadPiAtn, streamOf(tok(1, ",", 0), tok(Token.EOF, "<EOF>", 1)));
		recPi._ctx = new ParserRuleContext();
		recPi.setState(deadPiSt.stateNumber);
		recPi.recover(new InputMismatchException(recPi));
		assertEquals(1, recPi.getCurrentToken().getTokenIndex());
		assertEquals(Token.EOF, recPi.getCurrentToken().getType());

		// 2. Parser edges: TrimToSizeListener L79 (LinkedList children), _matchEOF L390 (non-EOF),
		//    _matchRecover L510 (tokenIndex != -1 AND _buildParseTrees == false), _matchStarPredict L734 & L742,
		//    enterRecursionRule L1451 (parent != null with & without _parseListeners)
		ParserRuleContext linkedCtx = new ParserRuleContext();
		linkedCtx.children = new LinkedList<ParseTree>();
		Parser.TrimToSizeListener.INSTANCE.exitEveryRule(linkedCtx); // L79 false
		assertTrue(linkedCtx.children.isEmpty());

		// _matchEOF when LT(1) != EOF (L390 false -> _matchRecover) & _matchRecover L510
		MiniParser matchP = new MiniParser(streamOf(tok(3, ";", 0), tok(1, ",", 1), tok(Token.EOF, "<EOF>", 2)), loopAtn);
		matchP.removeErrorListeners();
		matchP._ctx = new ParserRuleContext();
		matchP.setState(2);
		Token deletedMatched = matchP.match(1);
		assertEquals(1, deletedMatched.getType());
		assertEquals(1, deletedMatched.getTokenIndex());

		MiniParser matchNoTree = new MiniParser(streamOf(tok(3, ";", 0), tok(1, ",", 1), tok(Token.EOF, "<EOF>", 2)), loopAtn);
		matchNoTree.removeErrorListeners();
		matchNoTree.setBuildParseTree(false);
		matchNoTree._ctx = new ParserRuleContext();
		matchNoTree.setState(2);
		assertEquals(1, matchNoTree.match(1).getType()); // L510 _buildParseTrees == false!

		MiniParser eofMismatchP = new MiniParser(streamOf(tok(1, ",", 0), tok(Token.EOF, "<EOF>", 1)), loopAtn);
		eofMismatchP.removeErrorListeners();
		eofMismatchP._ctx = new ParserRuleContext();
		eofMismatchP.setState(7); // RuleStopState
		assertNotNull(eofMismatchP._matchEOF()); // L390 LT(1) != EOF -> _matchRecover!

		// _matchStarPredict L734 (0 iterations -> false) & L742 (2 iterations -> true then false)
		ATN oneTokStar = new ATN(ATNType.PARSER, 1);
		RuleStartState ss = new RuleStartState(); ss.ruleIndex = 0;
		RuleStopState se = new RuleStopState(); se.ruleIndex = 0; ss.stopState = se;
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; sle.decision = 0;
		BasicBlockStartState sbs = new BasicBlockStartState(); sbs.ruleIndex = 0;
		BlockEndState sbe = new BlockEndState(); sbe.ruleIndex = 0; sbs.endState = sbe;
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 0;
		LoopEndState slend = new LoopEndState(); slend.ruleIndex = 0; slend.loopBackState = slb;
		oneTokStar.addState(ss); oneTokStar.addState(sle); oneTokStar.addState(sbs);
		oneTokStar.addState(sbe); oneTokStar.addState(slb); oneTokStar.addState(slend); oneTokStar.addState(se);
		oneTokStar.ruleToStartState = new RuleStartState[]{ ss };
		oneTokStar.ruleToStopState = new RuleStopState[]{ se };
		oneTokStar.decisionToState.add(sle);
		ss.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(slend));
		sbs.addTransition(new AtomTransition(sbe, 1));
		sbe.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		slend.addTransition(new EpsilonTransition(se));
		oneTokStar.decisionToDFA = new DFA[]{ new DFA(sle, 0) };

		MiniParser star0 = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), oneTokStar);
		star0._ctx = new ParserRuleContext();
		star0.callMatchStarPredict(sle.stateNumber, sbs.stateNumber, slb.stateNumber, 0, 1, 1); // 0 iterations -> L734 false!
		assertEquals(0, star0.getCurrentToken().getTokenIndex());
		assertEquals(Token.EOF, star0.getCurrentToken().getType());

		MiniParser star2 = new MiniParser(streamOf(tok(1, ",", 0), tok(1, ",", 1), tok(Token.EOF, "<EOF>", 2)), oneTokStar);
		star2._ctx = new ParserRuleContext();
		star2.callMatchStarPredict(sle.stateNumber, sbs.stateNumber, slb.stateNumber, 0, 1, 1); // 2 iterations -> L742 true & false!
		assertEquals(2, star2.getCurrentToken().getTokenIndex());
		assertEquals(Token.EOF, star2.getCurrentToken().getType());

		// enterRecursionRule L1451: localctx.parent != null with _parseListeners == null AND != null
		ParserRuleContext recParent = new ParserRuleContext();
		ParserRuleContext recChild = new ParserRuleContext(recParent, 0);
		star0._parseListeners = null;
		star0.enterRecursionRule(recChild, 0, 0, 0);
		assertSame(recChild, star0._ctx);
		star0.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		});
		ParserRuleContext recChild2 = new ParserRuleContext(recParent, 0);
		star0.enterRecursionRule(recChild2, 0, 0, 0); // parent != null && _parseListeners != null -> L1451 true2!
		assertSame(recChild2, star0._ctx);

		// 3. DefaultErrorStrategy.singleTokenDeletion L687 (state out of bounds)
		DefaultErrorStrategy des = new DefaultErrorStrategy();
		MiniParser desOobP = new MiniParser(streamOf(tok(1, ",", 0), tok(2, "a", 1), tok(Token.EOF, "<EOF>", 2)), loopAtn);
		desOobP.setState(-1);
		try {
			des.singleTokenDeletion(desOobP);
			fail("expected IllegalArgumentException for invalid state -1");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid state number"));
		}

		// 4. Tiny 1-2B classes:
		//    a) DiagnosticErrorListener L127 (ruleName == null AND ruleName.isEmpty())
		DiagnosticErrorListener diagEl = new DiagnosticErrorListener();
		MiniParser emptyRuleNameP = new MiniParser(streamOf(tok(Token.EOF, "<EOF>", 0)), loopAtn);
		emptyRuleNameP.ruleNames = new String[]{ "" };
		assertEquals("0", diagEl.getDecisionDescription(emptyRuleNameP, loopAtn.decisionToDFA[0]));
		emptyRuleNameP.ruleNames = new String[]{ null };
		assertEquals("0", diagEl.getDecisionDescription(emptyRuleNameP, loopAtn.decisionToDFA[0]));

		//    b) RecognitionException L55 (recognizer == null) & L152 (setOffendingToken with different recognizer)
		RecognitionException reNull = new RecognitionException((Recognizer<Token, ?>) null, null, null);
		assertEquals(-1, reNull.getOffendingState());
		reNull.setOffendingToken(emptyRuleNameP, tok(1, ",", 0)); // recognizer != this.recognizer -> L152 false!
		assertNull(reNull.getOffendingToken());

		//    c) Recognizer L77 (LexerInterpreter subclass) & L371 (removeErrorListener(null))
		ATN emptyLexAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState lms = new TokensStartState();
		emptyLexAtn.addState(lms);
		emptyLexAtn.modeToStartState.add(lms);
		emptyLexAtn.ruleToStartState = new RuleStartState[0];
		emptyLexAtn.ruleToStopState = new RuleStopState[0];
		emptyLexAtn.ruleToTokenType = new int[0];
		emptyLexAtn.modeToDFA = new DFA[]{ new DFA(lms, 0) };
		LexerInterpreter lexInterpSub = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"),
			emptyLexAtn, CharStreams.fromString("")) {};
		assertNotNull(lexInterpSub.getTokenTypeMap()); // triggers IdentityCacheSlot computeValue for LexerInterpreter subclass (L77!)
		lexInterpSub.removeErrorListener(null); // L371 listener == null with non-null ConsoleErrorListener!

		//    d) RuleContext.toString L247 (ruleIndex < 0 AND ruleIndex >= ruleNames.size())
		RuleContext rcNeg = new RuleContext() { @Override public int getRuleIndex() { return -1; } };
		RuleContext rcOob = new RuleContext() { @Override public int getRuleIndex() { return 5; } };
		assertEquals("[-1]", rcNeg.toString(Collections.singletonList("r0")));
		assertEquals("[5]", rcOob.toString(Collections.singletonList("r0")));

		//    e) VocabularyImpl.fromTokenNames L112 (empty token name "")
		@SuppressWarnings("deprecation")
		Vocabulary vEmpty = VocabularyImpl.fromTokenNames(new String[]{ "", "'a'", "ID" });
		assertNull(vEmpty.getLiteralName(0));
		assertNull(vEmpty.getSymbolicName(0));
	}
}
