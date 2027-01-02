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
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.pattern.ParseTreePattern;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.ParserTestSupport.AB_VOCAB;
import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.RecordingParseListener;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildStarPairAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildTwoRuleChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTokens;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTypes;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureOut;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link ParserDiagnostics}, {@link LexerDiagnostics},
 * bypass-ATN caching, {@link NoViableAltException#getExpectedContinuationTokens()},
 * missing-separator inference, and source-caret formatting.
 */
public class TestParserAndLexerDiagnostics {

	private static ATN buildMiniLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState start = addState(atn, new TokensStartState(), -1);
		RuleStartState ra = addState(atn, new RuleStartState(), 0);
		RuleStopState ea = addState(atn, new RuleStopState(), 0);
		ra.stopState = ea;
		RuleStartState rb = addState(atn, new RuleStartState(), 1);
		RuleStopState eb = addState(atn, new RuleStopState(), 1);
		rb.stopState = eb;
		start.addTransition(new EpsilonTransition(ra));
		start.addTransition(new EpsilonTransition(rb));
		ra.addTransition(new AtomTransition(ea, 'a'));
		rb.addTransition(new AtomTransition(eb, 'b'));
		atn.ruleToStartState = new RuleStartState[] { ra, rb };
		atn.ruleToStopState = new RuleStopState[] { ea, eb };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static BaseErrorListener captureMsgs(final List<String> out) {
		return new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				out.add(msg);
			}
		};
	}

	@Test
	public void bypassCacheListenersVirtualDispatchDfaDumpAndContextHelpers() throws Exception {
		final ATN atn = buildTwoRuleChoiceAtn();
		final String ser1 = ATNSerializer.getSerializedAsString(atn, Arrays.asList("r0", "r1"));
		final String ser2 = new String(ser1.toCharArray());
		final String[] activeSer = { ser1 };

		MiniParser p = new MiniParser(streamOfTypes(1, 2), atn, AB_VOCAB, new String[] { "r0", "r1" }, false, true) {
			@Override public String getSerializedATN() { return activeSer[0]; }
		};
		ATN b1 = p.getATNWithBypassAlts();
		assertSame(b1, p.getATNWithBypassAlts());
		activeSer[0] = ser2;
		assertNotNull(p.getATNWithBypassAlts()); // distinct String identity -> markDynamic
		activeSer[0] = null;
		assertThrows(UnsupportedOperationException.class, () -> p.getATNWithBypassAlts());

		RecordingParseListener l1 = new RecordingParseListener();
		RecordingParseListener l2 = new RecordingParseListener();
		p.addParseListener(l1);
		p.addParseListener(l2);
		p.removeParseListener(new RecordingParseListener());
		p.removeParseListener(l1);
		assertEquals(1, p.getParseListeners().size());
		p.removeParseListener(l2);
		assertTrue(p.getParseListeners().isEmpty());

		ParserRuleContext ctx0 = new ParserRuleContext(null, -1) {
			@Override public int getRuleIndex() { return 0; }
		};
		ParserRuleContext ctx1 = new ParserRuleContext(ctx0, atn.ruleToStartState[0].stateNumber) {
			@Override public int getRuleIndex() { return 1; }
		};
		p.setContext(new ParserRuleContext(ctx1, -1));
		assertSame(ctx0, p.getInvokingContext(0));
		assertSame(ctx1, p.getInvokingContext(1));
		assertNull(p.getInvokingContext(99));
		assertEquals(0, p.getRuleIndex("r0"));
		assertEquals(1, p.getRuleIndex("r1"));
		assertEquals(-1, p.getRuleIndex("missing"));
		assertEquals(Arrays.asList("n/a", "r1", "r0"), p.getRuleInvocationStack());

		// Virtual dispatch preservation on compileParseTreePattern & getRuleInvocationStack
		final ATN lexAtn = buildMiniLexerAtn();
		Lexer lex = new Lexer(CharStreams.fromString("ab")) {
			{ _interp = new LexerATNSimulator(this, lexAtn); }
			@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
			@Override public Vocabulary getVocabulary() { return AB_VOCAB; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};
		final boolean[] dispatched = new boolean[2];
		MiniParser vSub = new MiniParser(new CommonTokenStream(lex), atn, AB_VOCAB, new String[] { "r0", "r1" }, true, true) {
			@Override public ParseTreePattern compileParseTreePattern(String pat, int idx, Lexer l) {
				dispatched[0] = true;
				return super.compileParseTreePattern(pat, idx, l);
			}
			@Override public List<String> getRuleInvocationStack(RuleContext rc) {
				dispatched[1] = true;
				return super.getRuleInvocationStack(rc);
			}
		};
		vSub.setContext(new ParserRuleContext());
		vSub.getRuleInvocationStack();
		try { vSub.compileParseTreePattern("a", 0); } catch (RuntimeException ignored) {}
		assertTrue(dispatched[0] && dispatched[1]);

		// Real compileParseTreePattern(String, int) and 3-arg with ParserInterpreter + LexerInterpreter
		ATN epsRuleA = new ATN(ATNType.PARSER, 1);
		RuleStartState rs = addState(epsRuleA, new RuleStartState(), 0);
		BasicState m = addState(epsRuleA, new BasicState(), 0);
		BasicState a = addState(epsRuleA, new BasicState(), 0);
		RuleStopState re = addState(epsRuleA, new RuleStopState(), 0);
		rs.stopState = re;
		rs.addTransition(new EpsilonTransition(m));
		m.addTransition(new AtomTransition(a, 1));
		a.addTransition(new EpsilonTransition(re));
		epsRuleA.ruleToStartState = new RuleStartState[] { rs };
		epsRuleA.ruleToStopState = new RuleStopState[] { re };
		epsRuleA.clearDFA();
		final String epsSer = ATNSerializer.getSerializedAsString(epsRuleA, Collections.singletonList("s"));
		LexerInterpreter lexInt = new LexerInterpreter("L.g4", AB_VOCAB, Arrays.asList("A", "B"), null,
			Collections.singletonList("DEFAULT_MODE"), lexAtn, CharStreams.fromString("a"));
		CommonTokenStream lexToks = new CommonTokenStream(lexInt);
		lexToks.fill();
		ParserInterpreter patPi = new ParserInterpreter("P.g4", AB_VOCAB, Collections.singletonList("s"), epsRuleA, lexToks) {
			@Override public String getSerializedATN() { return epsSer; }
		};
		assertNotNull(patPi.compileParseTreePattern("a", 0));
		assertNotNull(patPi.compileParseTreePattern("a", 0, lexInt));

		MiniParser noLex = new MiniParser(streamOfTypes(1), atn, true);
		assertThrows(UnsupportedOperationException.class, () -> noLex.compileParseTreePattern("a", 0));
		noLex.setInputStream(null);
		assertThrows(UnsupportedOperationException.class, () -> noLex.compileParseTreePattern("a", 0));

		// exitRuleSlow EOF lastConsumed + dumpDFA (multi-decision & PrintStream overload)
		MiniParser diagP = new MiniParser(streamOfTypes(1, 2), atn, AB_VOCAB, new String[] { "r0", "r1" }, false, true);
		ParserRuleContext diagRoot = new ParserRuleContext(null, -1);
		diagP.enterRule(diagRoot, 0, 0);
		diagP.lastConsumed = new CommonToken(Token.EOF, "<EOF>");
		diagP.exitRule();
		assertNull(diagRoot.stop);

		ATN twoDec = buildTwoRuleChoiceAtn();
		BasicBlockStartState d2 = addState(twoDec, new BasicBlockStartState(), 0);
		BlockEndState d2End = addState(twoDec, new BlockEndState(), 0);
		d2.endState = d2End;
		BasicState d2a1 = addState(twoDec, new BasicState(), 0), d2a1b = addState(twoDec, new BasicState(), 0);
		BasicState d2a2 = addState(twoDec, new BasicState(), 0), d2a2a = addState(twoDec, new BasicState(), 0);
		d2.addTransition(new EpsilonTransition(d2a1));
		d2.addTransition(new EpsilonTransition(d2a2));
		d2a1.addTransition(new AtomTransition(d2a1b, 1));
		d2a1b.addTransition(new AtomTransition(d2End, 2));
		d2a2.addTransition(new AtomTransition(d2a2a, 1));
		d2a2a.addTransition(new AtomTransition(d2End, 1));
		d2End.addTransition(new EpsilonTransition(twoDec.ruleToStopState[0]));
		twoDec.defineDecisionState(d2);
		twoDec.clearDFA();
		final MiniParser multiP = new MiniParser(streamOfTypes(1, 2), twoDec, AB_VOCAB, new String[] { "r0", "r1" }, false, true);
		multiP.getInterpreter().adaptivePredict(multiP.getInputStream(), 0, ParserRuleContext.emptyContext());
		multiP.getInterpreter().adaptivePredict(multiP.getInputStream(), 1, ParserRuleContext.emptyContext());
		assertEquals(2, multiP.getDFAStrings().size());
		String dumpedStdout = captureOut(() -> multiP.dumpDFA());
		assertTrue(dumpedStdout.contains("Decision 0:") && dumpedStdout.contains("Decision 1:"));
		ByteArrayOutputStream psOut = new ByteArrayOutputStream();
		multiP.dumpDFA(new PrintStream(psOut));
		assertTrue(psOut.toString().contains("Decision 0:") && psOut.toString().contains("Decision 1:"));

		// replaceOuterAltContext & unrollRecursionContextsSlow guards
		MiniParser ctxP = new MiniParser(streamOfTypes(), atn, true);
		ctxP._ctx = new ParserRuleContext();
		ctxP.setBuildParseTree(true);
		ParserDiagnostics.replaceOuterAltContext(ctxP, new ParserRuleContext());
		ctxP.setBuildParseTree(false);
		ParserDiagnostics.replaceOuterAltContext(ctxP, new ParserRuleContext());
		ParserRuleContext par = new ParserRuleContext();
		ctxP._ctx = par;
		ctxP.setBuildParseTree(true);
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, par, new ParserRuleContext());
		assertEquals(1, par.getChildCount());
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, null, new ParserRuleContext());
		ctxP.setBuildParseTree(false);
		ParserDiagnostics.unrollRecursionContextsSlow(ctxP, par, new ParserRuleContext());
	}

	@Test
	public void expectedContinuationsAndResilientReportNoViableAlt() {
		final int tLParen = 1, tSemi = 2, tComma = 3, tId = 4, tInt = 5, tStr = 6, tBool = 7;
		Vocabulary v = new VocabularyImpl(
			new String[] { null, "'('", "';'", "','", null, null, null, null },
			new String[] { null, "LP", "SEMI", "COMMA", "ID", "INT", "STR", "BOOL" });
		ATN atn = new ATN(ATNType.PARSER, tBool);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };

		BasicState callR1 = addState(atn, new BasicState(), 0), afterR1 = addState(atn, new BasicState(), 0);
		r0Start.addTransition(new AtomTransition(callR1, tLParen));
		callR1.addTransition(new RuleTransition(r1Start, 1, 0, afterR1));
		afterR1.addTransition(new AtomTransition(r0Stop, tSemi));

		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 1);
		BlockEndState end = addState(atn, new BlockEndState(), 1);
		dec.endState = end;
		r1Start.addTransition(new EpsilonTransition(dec));
		BasicState sId = addState(atn, new BasicState(), 1), sInt = addState(atn, new BasicState(), 1);
		BasicState sStr = addState(atn, new BasicState(), 1), sBool = addState(atn, new BasicState(), 1);
		for (ATNState b : new ATNState[] { sId, sInt, sStr, sBool }) dec.addTransition(new EpsilonTransition(b));
		sId.addTransition(new AtomTransition(end, tId));
		sInt.addTransition(new AtomTransition(end, tInt));
		sStr.addTransition(new AtomTransition(end, tStr));
		sBool.addTransition(new AtomTransition(end, tBool));
		end.addTransition(new EpsilonTransition(r1Stop));
		atn.defineDecisionState(dec);
		atn.clearDFA();
		atn.getStaticSummary();

		CommonTokenStream ts = streamOfTokens(new CommonToken(tComma, ","));
		Token badTok = ts.LT(1);
		final boolean[] sempredRes = { false };
		List<String> msgs = new ArrayList<String>();
		MiniParser parser = new MiniParser(ts, atn, v, new String[] { "stmt", "expr" }, false, true) {
			@Override public boolean sempred(RuleContext ctx, int ri, int ai) { return sempredRes[0]; }
		};
		parser.addErrorListener(captureMsgs(msgs));
		parser.setState(dec.stateNumber);
		ParserRuleContext r0Ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		ParserRuleContext r1Ctx = new ParserRuleContext(r0Ctx, callR1.stateNumber);
		parser._ctx = r1Ctx;

		// 1. Static certificate returned directly
		IntervalSet cert = IntervalSet.of(tId, tInt);
		NoViableAltException nvaeStatic = new NoViableAltException(parser, ts, badTok, badTok, null, r1Ctx, cert);
		assertSame(cert, nvaeStatic.getExpectedContinuationTokens());

		// 2. Dead-end configs: summary fast path + false/true sempred + RuleStopState caller FOLLOW
		ATNConfigSet deadEnds = new ATNConfigSet();
		deadEnds.add(ATNConfig.create(sId, 1, PredictionContext.EMPTY_LOCAL));
		deadEnds.add(ATNConfig.create(sInt, 2, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(1, 0, false)));
		deadEnds.add(ATNConfig.create(r1Stop, 3, PredictionContext.EMPTY_LOCAL));
		NoViableAltException nvaeDead = new NoViableAltException(parser, ts, badTok, badTok, deadEnds, r1Ctx);
		IntervalSet cont = nvaeDead.getExpectedContinuationTokens();
		assertTrue(cont.contains(tId) && !cont.contains(tInt) && cont.contains(tSemi));
		sempredRes[0] = true;
		assertTrue(nvaeDead.getExpectedContinuationTokens().contains(tInt));

		// 3. Null deadEnds fallback, B1 SLL callee subrule, B1 outermost EMPTY_FULL
		NoViableAltException nvaeNull = new NoViableAltException(parser, ts, badTok, badTok, null, r1Ctx);
		IntervalSet fb = nvaeNull.getExpectedContinuationTokens();
		assertTrue(fb.contains(tId) && fb.contains(tBool));

		RuleStartState r2Start = addState(atn, new RuleStartState(), 2);
		RuleStopState r2Stop = addState(atn, new RuleStopState(), 2);
		r2Start.stopState = r2Stop;
		ATNConfigSet sllSubDead = new ATNConfigSet();
		sllSubDead.add(ATNConfig.create(r2Stop, 1, PredictionContext.EMPTY_LOCAL.getChild(r1Stop.stateNumber)));
		assertTrue(new NoViableAltException(parser, ts, badTok, badTok, sllSubDead, r1Ctx)
			.getExpectedContinuationTokens().contains(tSemi));

		ATNConfigSet fullCtxDead = new ATNConfigSet();
		fullCtxDead.setOutermostConfigSet(true);
		fullCtxDead.add(ATNConfig.create(r0Stop, 1, PredictionContext.EMPTY_FULL));
		IntervalSet fullCont = new NoViableAltException(parser, ts, badTok, badTok, fullCtxDead, r1Ctx)
			.getExpectedContinuationTokens();
		assertTrue(fullCont.contains(Token.EOF) && !fullCont.contains(tSemi));

		// 4. reportNoViableAlternative across Default, Resilient raw/condensed, EOF, null input, null/empty expected
		new DefaultErrorStrategy().reportNoViableAlternative(parser, nvaeNull);
		assertEquals("no viable alternative at input ','", msgs.get(0));
		msgs.clear();
		new ResilientErrorStrategy(false).reportNoViableAlternative(parser, nvaeNull);
		assertTrue(msgs.get(0).contains("no viable alternative at input ',' expecting") && msgs.get(0).contains("ID"));
		msgs.clear();
		new ResilientErrorStrategy(true).reportNoViableAlternative(parser, nvaeNull);
		assertEquals("no viable alternative at input ',' expecting expr", msgs.get(0));
		msgs.clear();
		CommonToken eofTok = new CommonToken(Token.EOF, "<EOF>");
		new ResilientErrorStrategy(false).reportNoViableAlternative(parser,
			new NoViableAltException(parser, ts, eofTok, eofTok, null, r1Ctx));
		assertTrue(msgs.get(0).startsWith("no viable alternative at input '<EOF>'"));

		List<String> nullInMsgs = new ArrayList<String>();
		MiniParser nullInP = new MiniParser(null, atn, v, new String[] { "stmt", "expr" }, false, true);
		nullInP.addErrorListener(captureMsgs(nullInMsgs));
		new ResilientErrorStrategy(false).reportNoViableAlternative(nullInP, nvaeStatic);
		assertTrue(nullInMsgs.get(0).startsWith("no viable alternative at input '<unknown input>'"));

		msgs.clear();
		new ResilientErrorStrategy().reportNoViableAlternative(parser,
			new NoViableAltException(null, ts, badTok, badTok, null, null));
		assertTrue(msgs.get(0).contains("no viable alternative") && !msgs.get(0).contains("expecting"));

		BasicState zeroTrans = addState(atn, new BasicState(), 0);
		parser.setState(zeroTrans.stateNumber);
		msgs.clear();
		new ResilientErrorStrategy().reportNoViableAlternative(parser,
			new NoViableAltException(parser, ts, badTok, badTok, null, null));
		assertTrue(msgs.get(0).contains("no viable alternative") && !msgs.get(0).contains("expecting"));
	}

	@Test
	public void isExpectedTokenFormatSummaryContinuationsAndSeparatorEdges() {
		// 1. isExpectedToken with ATNStaticSummary & without ATNStaticSummary (maxTokenType < 0)
		ATN atn = buildTwoRuleChoiceAtn();
		ATNState removed = addState(atn, new BasicState(), 0);
		int removedNum = removed.stateNumber;
		atn.removeState(removed);
		BasicState epsCaller = addState(atn, new BasicState(), 0);
		epsCaller.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[0]));
		BasicState nullFollow = addState(atn, new BasicState(), 0);
		RuleTransition nfRt = new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[0]);
		nfRt.followState = null;
		nullFollow.addTransition(nfRt);
		assertNotNull(atn.getStaticSummary());

		RuleContext rootCtx = new RuleContext(null, -1);
		assertFalse(ParserDiagnostics.isExpectedToken(atn, 0, rootCtx, Token.EPSILON));
		assertFalse(ParserDiagnostics.isExpectedToken(atn, -1, rootCtx, 1));
		assertFalse(ParserDiagnostics.isExpectedToken(atn, 999, rootCtx, 1));
		assertFalse(ParserDiagnostics.isExpectedToken(atn, removedNum, rootCtx, 1));
		assertFalse(ParserDiagnostics.isExpectedToken(atn, atn.ruleToStartState[0], rootCtx, Token.EPSILON));

		BasicState negSt = new BasicState();
		negSt.atn = atn;
		negSt.addTransition(new AtomTransition(atn.ruleToStopState[0], 1));
		assertTrue(ParserDiagnostics.isExpectedToken(atn, negSt, rootCtx, 1));
		BasicState highSt = new BasicState();
		highSt.atn = atn;
		highSt.stateNumber = 999;
		highSt.addTransition(new AtomTransition(atn.ruleToStopState[0], 2));
		assertTrue(ParserDiagnostics.isExpectedToken(atn, highSt, rootCtx, 2));

		ATNState r1Stop = atn.ruleToStopState[1];
		RuleContext validPar = new RuleContext(null, atn.ruleToStartState[0].stateNumber);
		assertFalse(ParserDiagnostics.isExpectedToken(atn, r1Stop, new RuleContext(validPar, atn.ruleToStartState[0].stateNumber), 1));
		assertTrue(ParserDiagnostics.isExpectedToken(atn, r1Stop, new RuleContext(rootCtx, epsCaller.stateNumber), Token.EOF));
		assertTrue(ParserDiagnostics.isExpectedToken(atn, r1Stop, new RuleContext(null, epsCaller.stateNumber), Token.EOF));
		for (int bad : new int[] { 999, removedNum, atn.ruleToStopState[0].stateNumber, nullFollow.stateNumber }) {
			assertFalse(ParserDiagnostics.isExpectedToken(atn, r1Stop, new RuleContext(null, bad), 2));
		}

		ATN noSum = new ATN(ATNType.PARSER, -1);
		RuleStartState ns0 = addState(noSum, new RuleStartState(), 0), ns1 = addState(noSum, new RuleStartState(), 1);
		BasicState nsFol = addState(noSum, new BasicState(), 0);
		RuleStopState ns0Stop = addState(noSum, new RuleStopState(), 0), ns1Stop = addState(noSum, new RuleStopState(), 1);
		ns0.stopState = ns0Stop;
		ns1.stopState = ns1Stop;
		BasicState nsRem = addState(noSum, new BasicState(), 0), nsNf = addState(noSum, new BasicState(), 0), nsEps = addState(noSum, new BasicState(), 0);
		int nsRemNum = nsRem.stateNumber;
		noSum.removeState(nsRem);
		noSum.ruleToStartState = new RuleStartState[] { ns0, ns1 };
		noSum.ruleToStopState = new RuleStopState[] { ns0Stop, ns1Stop };
		ns0.addTransition(new RuleTransition(ns1, 1, 0, nsFol));
		nsFol.addTransition(new AtomTransition(ns0Stop, 2));
		ns1.addTransition(new AtomTransition(ns1Stop, 1));
		RuleTransition nsNfRt = new RuleTransition(ns1, 1, 0, ns0Stop);
		nsNfRt.followState = null;
		nsNf.addTransition(nsNfRt);
		nsEps.addTransition(new RuleTransition(ns1, 1, 0, ns0Stop));
		assertNull(noSum.getStaticSummary());
		RuleContext nsPar = new RuleContext(null, ns0.stateNumber);
		assertTrue(ParserDiagnostics.isExpectedToken(noSum, ns1, rootCtx, 1));
		assertFalse(ParserDiagnostics.isExpectedToken(noSum, ns1, rootCtx, 2));
		assertTrue(ParserDiagnostics.isExpectedToken(noSum, ns1Stop, new RuleContext(null, ns0.stateNumber), 2));
		assertFalse(ParserDiagnostics.isExpectedToken(noSum, ns1Stop, new RuleContext(nsPar, ns0.stateNumber), 1));
		assertTrue(ParserDiagnostics.isExpectedToken(noSum, ns1Stop, new RuleContext(rootCtx, nsEps.stateNumber), Token.EOF));
		assertTrue(ParserDiagnostics.isExpectedToken(noSum, ns1Stop, new RuleContext(null, nsEps.stateNumber), Token.EOF));
		for (int bad : new int[] { 999, nsRemNum, ns0Stop.stateNumber, nsNf.stateNumber }) {
			assertFalse(ParserDiagnostics.isExpectedToken(noSum, ns1Stop, new RuleContext(null, bad), 2));
		}

		// 2. formatExpectedSummary branches
		ATN fmtAtn = new ATN(ATNType.PARSER, 6);
		RuleStartState f0 = addState(fmtAtn, new RuleStartState(), 0), f1 = addState(fmtAtn, new RuleStartState(), 1);
		RuleStopState f0S = addState(fmtAtn, new RuleStopState(), 0), f1S = addState(fmtAtn, new RuleStopState(), 1);
		f0.stopState = f0S;
		f1.stopState = f1S;
		BasicBlockStartState f1Dec = addState(fmtAtn, new BasicBlockStartState(), 1);
		BlockEndState f1End = addState(fmtAtn, new BlockEndState(), 1);
		f1Dec.endState = f1End;
		fmtAtn.ruleToStartState = new RuleStartState[] { f0, f1 };
		fmtAtn.ruleToStopState = new RuleStopState[] { f0S, f1S };
		fmtAtn.defineDecisionState(f1Dec);
		f0.addTransition(new AtomTransition(f0S, 1));
		f1.addTransition(new EpsilonTransition(f1Dec));
		for (int t = 3; t <= 6; t++) {
			BasicState b = addState(fmtAtn, new BasicState(), 1);
			f1Dec.addTransition(new EpsilonTransition(b));
			b.addTransition(new AtomTransition(f1End, t));
		}
		f1End.addTransition(new EpsilonTransition(f1S));
		assertNotNull(fmtAtn.getStaticSummary());

		Vocabulary v6 = new VocabularyImpl(
			new String[] { null, "'a'", "'b'", "'c'", "'d'", "'e'", "'f'" },
			new String[] { null, "A", "B", "C", "D", "E", "F" });
		final ATN[] activeAtn = { null };
		final String[][] activeRules = { new String[] { "stmt", "expr" } };
		Parser fmtP = new MiniParser(streamOfTypes(1), null, v6, null, false, true) {
			@Override public ATN getATN() { return activeAtn[0]; }
			@Override public String[] getRuleNames() { return activeRules[0]; }
		};
		IntervalSet four = IntervalSet.of(3, 6);
		assertEquals("{'c', 'd', 'e', 'f'}", ParserDiagnostics.formatExpectedSummary(fmtP, four));
		activeAtn[0] = noSum;
		assertEquals("{'c', 'd', 'e', 'f'}", ParserDiagnostics.formatExpectedSummary(fmtP, four));
		activeAtn[0] = fmtAtn;
		activeRules[0] = null;
		assertEquals("{'c', 'd', 'e', 'f'}", ParserDiagnostics.formatExpectedSummary(fmtP, four));
		activeRules[0] = new String[] { "stmt", "expr" };
		assertEquals("{}", ParserDiagnostics.formatExpectedSummary(fmtP, IntervalSet.EMPTY_SET));
		assertEquals("{'a', 'b', 'c'}", ParserDiagnostics.formatExpectedSummary(fmtP, IntervalSet.of(1, 3)));
		assertEquals("{'a', 'b', 'c', 'd'}", ParserDiagnostics.formatExpectedSummary(fmtP, IntervalSet.of(1, 4)));
		assertEquals("expr", ParserDiagnostics.formatExpectedSummary(fmtP, four));
		IntervalSet mixed = new IntervalSet();
		mixed.add(Token.EOF);
		mixed.add(1);
		mixed.addAll(four);
		assertEquals("{expr, <EOF>, 'a'}", ParserDiagnostics.formatExpectedSummary(fmtP, mixed));
	}

	@Test
	public void deadEndContinuationsAndMissingSeparatorEdges() {
		// Dead-end continuations DAG / distinct alts / EMPTY_LOCAL / EMPTY_FULL / LEXER noSum / nullCtx
		ATN loopAtn = buildStarPairAtn(1, 2);
		String ser = ATNSerializer.getSerializedAsString(loopAtn, Collections.singletonList("start"));
		ATN deserAtn = new ATNDeserializer().deserialize(ser);
		CommonTokenStream eofTs = streamOfTypes();
		eofTs.fill();
		Token comma = tokAt(1, ",", 0);

		assertNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(null, eofTs, comma, comma, new ATNConfigSet(), null)));
		ATNConfigSet nonEmptyNullRec = new ATNConfigSet();
		nonEmptyNullRec.add(ATNConfig.create(deserAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		assertNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(null, eofTs, comma, comma, nonEmptyNullRec, null)));

		MiniParser pLoop = new MiniParser(eofTs, loopAtn, true);
		pLoop.setState(2);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(pLoop, eofTs, comma, comma, new ATNConfigSet(), new ParserRuleContext(), new IntervalSet())));

		ATNConfigSet failPred = new ATNConfigSet();
		failPred.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		MiniParser predFalseP = new MiniParser(eofTs, loopAtn, true) {
			@Override public boolean sempred(RuleContext c, int ri, int pi) { return false; }
		};
		predFalseP.setState(2);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(predFalseP, eofTs, comma, comma, failPred, new ParserRuleContext())));

		PredictionContext shared = PredictionContext.EMPTY_FULL.getChild(2);
		PredictionContext dag = PredictionContext.join(shared.getChild(3), shared.getChild(4));
		PredictionContext arrLocal = PredictionContext.join(PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL.getChild(2));
		PredictionContext arrFull = PredictionContext.join(PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL.getChild(2));
		ATNConfigSet rich = new ATNConfigSet();
		ATNState negS = new BasicState();
		negS.stateNumber = -1;
		ATNState oobS = new BasicState();
		oobS.stateNumber = 9999;
		rich.add(ATNConfig.create(deserAtn.states.get(2), 1, PredictionContext.EMPTY_FULL.getChild(2)));
		rich.add(ATNConfig.create(deserAtn.ruleToStopState[0], 1, dag));
		rich.add(ATNConfig.create(deserAtn.ruleToStopState[0], 2, arrFull));
		rich.add(ATNConfig.create(deserAtn.ruleToStopState[0], 3, arrLocal));
		rich.add(ATNConfig.create(negS, 1, PredictionContext.EMPTY_LOCAL));
		rich.add(ATNConfig.create(oobS, 1, PredictionContext.EMPTY_LOCAL));
		MiniParser sumP = new MiniParser(eofTs, deserAtn, true);
		sumP.setState(2);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(sumP, eofTs, comma, comma, rich, new ParserRuleContext())));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(sumP, eofTs, comma, comma, null, new ParserRuleContext())));

		ATN lexNoSum = new ATN(ATNType.LEXER, 2);
		BasicState lns0 = addState(lexNoSum, new BasicState(), 0), lns1 = addState(lexNoSum, new BasicState(), 0);
		lns0.addTransition(new AtomTransition(lns1, 1));
		MiniParser noSumP = new MiniParser(eofTs, lexNoSum, true);
		noSumP.setState(0);
		ATNConfigSet lnsSet = new ATNConfigSet();
		lnsSet.add(ATNConfig.create(lns0, 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(
			new NoViableAltException(noSumP, eofTs, comma, comma, lnsSet, new ParserRuleContext())));
		ATNConfigSet outerSet = new ATNConfigSet();
		outerSet.setOutermostConfigSet(true);
		outerSet.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(new NoViableAltException(pLoop, eofTs, comma, comma, outerSet, null)));
		ATNConfigSet nonOuter = new ATNConfigSet();
		nonOuter.add(ATNConfig.create(loopAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(new NoViableAltException(pLoop, eofTs, comma, comma, nonOuter, null)));

		// 4. findLineStart & detectMissingSeparator B2/negative/degenerate shapes
		assertEquals("", ParserDiagnostics.getSourceLine(CharStreams.fromString("\nabc"), 0));
		assertEquals("a", ParserDiagnostics.getSourceLine(CharStreams.fromString("a\nb"), 1));
		assertEquals("ab", ParserDiagnostics.getSourceLine(CharStreams.fromString("ab\r\nc"), 3));

		MiniParser pSep = new MiniParser(streamOfTypes(2), loopAtn, true);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, null));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, loopAtn.ruleToStartState[0]));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, new StarLoopEntryState()));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, new StarLoopbackState()));
		StarLoopbackState badBack = new StarLoopbackState();
		badBack.addTransition(new EpsilonTransition(new BasicState()));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, badBack));

		StarLoopEntryState nonGreedy = new StarLoopEntryState();
		nonGreedy.nonGreedy = true;
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, nonGreedy));
		StarLoopEntryState precLoop = new StarLoopEntryState();
		precLoop.precedenceRuleDecision = true;
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, precLoop));

		// B2: RuleTransition & PredicateTransition must never be crossed
		RuleStartState stmtS = addState(loopAtn, new RuleStartState(), 0);
		RuleStopState stmtE = addState(loopAtn, new RuleStopState(), 0);
		stmtS.stopState = stmtE;
		BasicState sAfter1 = addState(loopAtn, new BasicState(), 0);
		stmtS.addTransition(new AtomTransition(sAfter1, 1));
		sAfter1.addTransition(new AtomTransition(stmtE, 2));
		StarLoopEntryState ruleLoop = addState(loopAtn, new StarLoopEntryState(), 0);
		StarBlockStartState ruleBlk = addState(loopAtn, new StarBlockStartState(), 0);
		ruleBlk.endState = addState(loopAtn, new BlockEndState(), 0);
		ruleLoop.addTransition(new EpsilonTransition(ruleBlk));
		ruleBlk.addTransition(new RuleTransition(stmtS, 0, 0, ruleBlk.endState));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, ruleLoop));

		StarLoopEntryState predLoop = addState(loopAtn, new StarLoopEntryState(), 0);
		StarBlockStartState predBlk = addState(loopAtn, new StarBlockStartState(), 0);
		predBlk.endState = addState(loopAtn, new BlockEndState(), 0);
		BasicState afterPred = addState(loopAtn, new BasicState(), 0), afterPredSep = addState(loopAtn, new BasicState(), 0);
		predLoop.addTransition(new EpsilonTransition(predBlk));
		predBlk.addTransition(new PredicateTransition(afterPred, 0, 0, false));
		afterPred.addTransition(new AtomTransition(afterPredSep, 1));
		afterPredSep.addTransition(new AtomTransition(predBlk.endState, 2));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, predLoop));

		// Epsilon cycle, non-block, no endState, two transitions, hit end, neg stateNumber, deadEnd, EOF sep, unindexed self-loop
		StarLoopEntryState cycE = addState(loopAtn, new StarLoopEntryState(), 0);
		StarBlockStartState cycB = addState(loopAtn, new StarBlockStartState(), 0);
		cycB.endState = addState(loopAtn, new BlockEndState(), 0);
		BasicState cycN = addState(loopAtn, new BasicState(), 0);
		cycE.addTransition(new EpsilonTransition(cycB));
		cycB.addTransition(new EpsilonTransition(cycN));
		cycN.addTransition(new EpsilonTransition(cycN));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, cycE));

		StarLoopEntryState nonBlk = addState(loopAtn, new StarLoopEntryState(), 0);
		nonBlk.addTransition(new EpsilonTransition(loopAtn.ruleToStopState[0]));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, nonBlk));

		StarLoopEntryState noEnd = addState(loopAtn, new StarLoopEntryState(), 0);
		noEnd.addTransition(new EpsilonTransition(addState(loopAtn, new StarBlockStartState(), 0)));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, noEnd));

		StarLoopEntryState eTwo = new StarLoopEntryState();
		BasicBlockStartState bTwo = new BasicBlockStartState();
		bTwo.endState = new BlockEndState();
		bTwo.addTransition(new EpsilonTransition(bTwo.endState));
		bTwo.addTransition(new EpsilonTransition(bTwo.endState));
		eTwo.addTransition(new EpsilonTransition(bTwo));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, eTwo));

		StarLoopEntryState eHitEnd = new StarLoopEntryState();
		BasicBlockStartState bHit = new BasicBlockStartState();
		bHit.stateNumber = 1;
		BlockEndState beHit = new BlockEndState();
		beHit.stateNumber = 2;
		bHit.endState = beHit;
		bHit.addTransition(new EpsilonTransition(beHit));
		eHitEnd.addTransition(new EpsilonTransition(bHit));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, eHitEnd));

		StarLoopEntryState eNeg = new StarLoopEntryState();
		BasicBlockStartState bNeg = new BasicBlockStartState();
		bNeg.stateNumber = -1;
		bNeg.endState = new BlockEndState();
		bNeg.addTransition(new EpsilonTransition(bNeg.endState));
		eNeg.addTransition(new EpsilonTransition(bNeg));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, eNeg));

		StarLoopEntryState eDead = new StarLoopEntryState();
		BasicBlockStartState bDead = new BasicBlockStartState();
		bDead.stateNumber = 1;
		bDead.endState = new BlockEndState();
		BasicState dead = new BasicState();
		dead.stateNumber = 2;
		bDead.addTransition(new EpsilonTransition(dead));
		eDead.addTransition(new EpsilonTransition(bDead));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, eDead));

		StarLoopEntryState eofSep = addState(loopAtn, new StarLoopEntryState(), 0);
		StarBlockStartState eofBlk = addState(loopAtn, new StarBlockStartState(), 0);
		eofBlk.endState = addState(loopAtn, new BlockEndState(), 0);
		eofSep.addTransition(new EpsilonTransition(eofBlk));
		eofBlk.addTransition(new AtomTransition(eofBlk.endState, Token.EOF));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, eofSep));

		StarLoopEntryState unidx = new StarLoopEntryState();
		StarBlockStartState unidxBlk = new StarBlockStartState();
		unidxBlk.endState = new BlockEndState();
		unidx.addTransition(new EpsilonTransition(unidxBlk));
		unidxBlk.addTransition(new EpsilonTransition(unidxBlk));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, unidx));

		int loopDecSt = loopAtn.getDecisionState(0).stateNumber;
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(new MiniParser(null, loopAtn, true), loopAtn.states.get(loopDecSt)));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(new MiniParser(streamOfTypes(), loopAtn, true), loopAtn.states.get(loopDecSt)));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(new MiniParser(streamOfTypes(1), loopAtn, true), loopAtn.states.get(loopDecSt)));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(new MiniParser(streamOfTypes(3), loopAtn, true),
			((StarLoopEntryState) loopAtn.states.get(loopDecSt)).loopBackState));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void lexerDiagnosticsEscapingModesSourceLineAndCaret() throws Exception {
		assertEquals("<EOF>", LexerDiagnostics.escapeCodePoint(IntStream.EOF));
		assertEquals("\\n", LexerDiagnostics.escapeCodePoint('\n'));
		assertEquals("\\r", LexerDiagnostics.escapeCodePoint('\r'));
		assertEquals("\\t", LexerDiagnostics.escapeCodePoint('\t'));
		assertEquals("\\b", LexerDiagnostics.escapeCodePoint('\b'));
		assertEquals("\\f", LexerDiagnostics.escapeCodePoint('\f'));
		assertEquals("\\u0007", LexerDiagnostics.escapeCodePoint(0x07));
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(-2));
		assertEquals("\uD83D\uDE00", LexerDiagnostics.escapeCodePoint(0x1F600));
		assertEquals("a\\nb\uD83D\uDE00\\u0001", LexerDiagnostics.escapeText("a\nb\uD83D\uDE00\u0001"));

		CodePointCharStream cs = CharStreams.fromString("ab\uD83D\uDE00");
		cs.consume();
		cs.consume();
		final ATN lexAtn = buildMiniLexerAtn();
		Lexer lex = new Lexer(cs) {
			{ _interp = new LexerATNSimulator(this, lexAtn); }
			@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE", "STR_MODE" }; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};
		LexerNoViableAltException lne = new LexerNoViableAltException(lex, cs, 0, null);
		assertEquals("token recognition error at: 'ab' before '\uD83D\uDE00'", LexerDiagnostics.formatLexerError(lex, lne));
		lex._mode = 1;
		assertEquals("[mode STR_MODE] token recognition error at: 'ab' before '\uD83D\uDE00'", LexerDiagnostics.formatLexerError(lex, lne));
		lex._mode = -1;
		LexerNoViableAltException negStart = new LexerNoViableAltException(lex, cs, -1, null);
		assertTrue(LexerDiagnostics.formatLexerError(lex, negStart).contains("[mode #-1]"));
		lex._mode = 2;
		cs.consume();
		assertEquals("[mode #2] token recognition error at: <EOF>",
			LexerDiagnostics.formatLexerError(lex, new LexerNoViableAltException(lex, cs, 3, null)));
		assertTrue(LexerDiagnostics.formatLexerError(lex, new LexerNoViableAltException(lex, null, 0, null)).endsWith("<unknown input>"));

		CodePointCharStream crlf = CharStreams.fromString("ab\r\ncd\ref\n");
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 0));
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 2));
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 3));
		assertEquals("cd", LexerDiagnostics.getSourceLine(crlf, 4));
		assertEquals("cd", LexerDiagnostics.getSourceLine(crlf, 6));
		assertEquals("ef", LexerDiagnostics.getSourceLine(crlf, 7));
		assertEquals("", LexerDiagnostics.getSourceLine(crlf, 10));

		CodePointCharStream smp = CharStreams.fromString("\t\uD83D\uDE00x");
		assertEquals("\t\uD83D\uDE00x", LexerDiagnostics.getSourceLine(smp, 2));
		assertEquals("\t\uD83D\uDE00x\n     ^", LexerDiagnostics.formatSourceCaret(smp, 2, 0));
		assertEquals("\t\uD83D\uDE00x\n         ^", LexerDiagnostics.formatSourceCaret(smp, 2, 8));

		CodePointCharStream empty = CharStreams.fromString("");
		assertEquals("", LexerDiagnostics.getSourceLine(empty, 0));
		assertEquals("\n^", LexerDiagnostics.formatSourceCaret(empty, 0, 4));

		ANTLRInputStream legacy = new ANTLRInputStream("first\nsecond");
		assertEquals("second", LexerDiagnostics.getSourceLine(legacy, 8));
		assertEquals("second\n  ^", LexerDiagnostics.formatSourceCaret(legacy, 8, 4));

		UnbufferedCharStream unbuf = new UnbufferedCharStream(new StringReader("abc"));
		assertNull(LexerDiagnostics.getSourceLine(unbuf, 0));
		assertNull(LexerDiagnostics.formatSourceCaret(unbuf, 0, 4));
		assertNull(LexerDiagnostics.getSourceLine(null, 0));
		assertNull(LexerDiagnostics.getSourceLine(crlf, -1));
		assertNull(LexerDiagnostics.formatSourceCaret(null, 0, 4));
		assertNull(LexerDiagnostics.formatSourceCaret(crlf, -1, 4));

		// ParserDiagnostics: isExpectedToken followState match + getExpectedTokensWithinCurrentRule + dumpDFA empty/non-empty
		ATN twoRule = ParserTestSupport.buildTwoRuleChoiceAtn();
		MiniParser diagP = new MiniParser(ParserTestSupport.streamOfTypes(1, 2), twoRule, true);
		ParserRuleContext r0Ctx = new ParserRuleContext(null, -1);
		ParserRuleContext r1Ctx = new ParserRuleContext(r0Ctx, twoRule.ruleToStartState[0].stateNumber);
		diagP.setContext(r1Ctx);
		diagP.setState(twoRule.ruleToStopState[1].stateNumber);
		assertTrue(diagP.isExpectedToken(2));
		assertNotNull(diagP.getExpectedTokensWithinCurrentRule());

		// dumpDFA with 1 empty DFA + 1 populated DFA
		ATN twoDec = ParserTestSupport.buildChoiceAtn(2, 1, 2);
		org.antlr.v4.runtime.atn.BasicBlockStartState emptyDec = ParserTestSupport.addState(twoDec, new org.antlr.v4.runtime.atn.BasicBlockStartState(), 0);
		twoDec.defineDecisionState(emptyDec);
		twoDec.clearDFA();
		MiniParser dumpP = new MiniParser(ParserTestSupport.streamOfTypes(1), twoDec, true);
		dumpP.getInterpreter().adaptivePredict(dumpP.getTokenStream(), 0, new ParserRuleContext());
		final MiniParser fp = dumpP;
		String out = RuntimeCoreTestSupport.captureOut(new RuntimeCoreTestSupport.ThrowingAction() {
			@Override public void run() { fp.dumpDFA(); }
		});
		assertTrue(out.contains("Decision 0:"));
	}

	@Test
	public void testParserDiagnosticsContinuationEmptyLocalSeparatorAndDispatchCache() {
		// 1. ParserDiagnostics.getExpectedContinuationTokens -> reachesEmptyLocal (L598, L623-624, L627):
		//    Non-outermost ATNConfigSet with:
		//    (a) ArrayPredictionContext containing EMPTY_LOCAL_STATE_KEY -> hits L623-624 return true!
		//    (b) ArrayPredictionContext with diamond shared parent -> hits L627 seen.put != null!
		//    (c) EMPTY_FULL context -> hits L598 reachesEmptyLocal == false!
		ATN atn = ParserTestSupport.buildTwoRuleChoiceAtn();
		MiniParser p = new MiniParser(ParserTestSupport.streamOfTypes(1, 2), atn, true);
		ParserRuleContext outerCtx = new ParserRuleContext(null, -1);
		org.antlr.v4.runtime.atn.ATNConfigSet deadEnds = new org.antlr.v4.runtime.atn.ATNConfigSet();
		org.antlr.v4.runtime.atn.PredictionContext sharedParent =
			org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL.getChild(atn.ruleToStartState[0].stateNumber);
		org.antlr.v4.runtime.atn.PredictionContext diamondCtx = org.antlr.v4.runtime.atn.PredictionContext.join(
			sharedParent.getChild(1), sharedParent.getChild(2));
		org.antlr.v4.runtime.atn.PredictionContext arrWithEmptyLocal = org.antlr.v4.runtime.atn.PredictionContext.join(
			sharedParent.getChild(1), org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL);
		org.antlr.v4.runtime.atn.ATNState stopState = atn.ruleToStopState[1];
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(stopState, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL));
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(stopState, 1, diamondCtx));
		deadEnds.add(org.antlr.v4.runtime.atn.ATNConfig.create(stopState, 1, arrWithEmptyLocal));
		NoViableAltException nvae = new NoViableAltException(
			p, p.getTokenStream(), p.getTokenStream().LT(1), p.getTokenStream().LT(1), deadEnds, outerCtx);
		assertNotNull(ParserDiagnostics.getExpectedContinuationTokens(nvae));

		// 2. ParserDiagnostics.detectMissingSeparator & findLeadingAtomSeparator edge guards (L778, L810):
		//    - sep.label == Token.EOF (L778)
		//    - sep.target == null (L778)
		//    - cur == null (epsilon with null target), cur == blkEnd, cur.stateNumber < 0, cur.getNumberOfTransitions() != 1 (L810)
		ATN sepAtn = new ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 4);
		org.antlr.v4.runtime.atn.RuleStartState rs = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.RuleStopState stop = new org.antlr.v4.runtime.atn.RuleStopState();
		rs.stopState = stop;
		sepAtn.addState(rs); sepAtn.addState(stop);
		sepAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { rs };
		sepAtn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { stop };
		MiniParser pSep = new MiniParser(ParserTestSupport.streamOfTypes(2), sepAtn, false);

		// Case A: AtomTransition with EOF label (L778)
		org.antlr.v4.runtime.atn.StarLoopEntryState sleEof = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		org.antlr.v4.runtime.atn.StarBlockStartState blkEof = new org.antlr.v4.runtime.atn.StarBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState endEof = new org.antlr.v4.runtime.atn.BlockEndState();
		blkEof.endState = endEof; endEof.startState = blkEof;
		sepAtn.addState(sleEof); sepAtn.addState(blkEof); sepAtn.addState(endEof);
		sleEof.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(blkEof));
		blkEof.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(endEof, Token.EOF));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, sleEof));

		// Case B: AtomTransition with target == null (L778)
		org.antlr.v4.runtime.atn.StarLoopEntryState sleNullT = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		org.antlr.v4.runtime.atn.StarBlockStartState blkNullT = new org.antlr.v4.runtime.atn.StarBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState endNullT = new org.antlr.v4.runtime.atn.BlockEndState();
		blkNullT.endState = endNullT; endNullT.startState = blkNullT;
		sepAtn.addState(sleNullT); sepAtn.addState(blkNullT); sepAtn.addState(endNullT);
		sleNullT.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(blkNullT));
		org.antlr.v4.runtime.atn.AtomTransition nullTargetAtom = new org.antlr.v4.runtime.atn.AtomTransition(endNullT, 1);
		nullTargetAtom.target = null;
		blkNullT.addTransition(nullTargetAtom);
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, sleNullT));

		// Case C: Epsilon straight to blkEnd, epsilon to null target, epsilon to state with stateNumber < 0, epsilon to 0-transition state (L810)
		org.antlr.v4.runtime.atn.ATNState[] badTargets = new org.antlr.v4.runtime.atn.ATNState[] {
			null,
			new org.antlr.v4.runtime.atn.BasicState(), // stateNumber == -1 (< 0)!
			new org.antlr.v4.runtime.atn.BasicState()  // added to ATN with 0 transitions!
		};
		sepAtn.addState(badTargets[2]);
		for (int i = 0; i < badTargets.length + 1; i++) {
			org.antlr.v4.runtime.atn.StarLoopEntryState sle = new org.antlr.v4.runtime.atn.StarLoopEntryState();
			org.antlr.v4.runtime.atn.StarBlockStartState blk = new org.antlr.v4.runtime.atn.StarBlockStartState();
			org.antlr.v4.runtime.atn.BlockEndState end = new org.antlr.v4.runtime.atn.BlockEndState();
			blk.endState = end; end.startState = blk;
			sepAtn.addState(sle); sepAtn.addState(blk); sepAtn.addState(end);
			sle.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(blk));
			org.antlr.v4.runtime.atn.EpsilonTransition tr = new org.antlr.v4.runtime.atn.EpsilonTransition(end);
			if (i < badTargets.length) {
				tr.target = badTargets[i];
			}
			blk.addTransition(tr);
			assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pSep, sle));
		}

		// 3. ParserErrorDispatchSupport: syncChoiceMiss (L247 all 4 guard arms) & resolveErrorDispatchCache snapshot miss (L300):
		DefaultErrorStrategy des = new DefaultErrorStrategy();
		p.setErrorHandler(des);
		p.errorSyncEnabled = false;
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p));
		p.errorSyncEnabled = true;
		p.errorRecoveryMode = true;
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p));
		p.errorRecoveryMode = false;
		des.nextTokensContext = outerCtx;
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p));
		des.nextTokensContext = null;
		p._errHandler = new BailErrorStrategy();
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p));
		p.setErrorHandler(des);
		// All-false arm of syncChoiceMiss (L247): enabled && !errorRecoveryMode && des==_errHandler && nextTokensContext==null
		p.setState(atn.states.get(0).stateNumber);
		p._ctx = outerCtx;
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p));
		// Cache build then snapshot change while retaining cachedErrorDispatch -> cached != null && cached.snapshot != snap (L300)!
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener());
		ParserErrorListener disp1 = ParserErrorDispatchSupport.getErrorListenerDispatch(p);
		Object savedCache = p.cachedErrorDispatch;
		p.addErrorListener(new BaseErrorListener());
		p.cachedErrorDispatch = (ParserErrorDispatchSupport.ErrorDispatchCache) savedCache;
		ParserErrorListener disp2 = ParserErrorDispatchSupport.getErrorListenerDispatch(p);
		assertNotNull(disp1);
		assertNotNull(disp2);
	}
}
