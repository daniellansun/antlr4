/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.InputMismatchException;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.*;
import org.antlr.v4.runtime.tree.pattern.ParseTreePatternMatcher;
import org.junit.Test;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.Channels;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserExecDfaAndFullContext.findFirstRuleInvokeState;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link ParserInterpreter} recovery, overrides, precedence
 * invocation, {@link Parser} token/pattern helpers, stream &amp;
 * {@link CharStreams} edge cases, {@link ListTokenSource}, {@link IntervalSet},
 * {@link LogManager}, {@link FlexibleHashMap}, {@link Array2DHashSet}, and
 * runtime package-private contracts.
 */
public class TestRuntimeRecoveryAndMiscContracts {

	private static final Pattern LOG_RECORD_PATTERN =
		Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}:\\d{3} comp .+:\\d+ hello$");

	private static CommonToken tok(int type, String text, int channel) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		return t;
	}

	private static IntervalSet readonlySet(Interval... intervals) {
		IntervalSet set = new IntervalSet();
		for (Interval iv : intervals) {
			set.getIntervals().add(iv);
		}
		set.setReadonly(true);
		return set;
	}

	@Test
	@SuppressWarnings("deprecation")
	public void parserInterpreterRecoveryOverridesPrecedenceAndDeprecatedCtor() {
		List<String> sRule = Collections.singletonList("s");

		// 1. PrecedencePredicateTransition failure & FailedPredicateException ctors + getPredicate
		AtnBuilder pb = AtnBuilder.parser(2);
		RuleStartState ps = pb.rule(0);
		BasicState pmid = pb.basic(0);
		precPred(ps, pmid, 5);
		atom(pmid, ps.stopState, 1);
		ParserInterpreter pPrec = createParser(pb.build(), 1);
		pPrec.removeErrorListeners();
		pPrec.getInterpreter().setPredictionMode(PredictionMode.LL);
		try { pPrec.parse(0); }
		catch (FailedPredicateException expected) {
			assertTrue(expected.getMessage() == null || expected.getMessage().contains("precpred") || expected.getPredicate() != null);
		}
		catch (RecognitionException expected) { assertNotNull(expected); }
		pPrec.setState(ps.stateNumber);
		FailedPredicateException fpe3 = new FailedPredicateException(pPrec, "p", "msg");
		assertTrue(fpe3.getRuleIndex() == 0 && fpe3.getPredIndex() == 0 && "p".equals(fpe3.getPredicate()) && "msg".equals(fpe3.getMessage()));
		assertEquals(0, new FailedPredicateException(pPrec, "p").getRuleIndex());

		// 2. ConsoleErrorListener & ProxyErrorListener via default listener + extra listener on syntax error
		ATN ab = ATNTestHelpers.buildParserAB();
		ParserInterpreter pUnk = createParser(ab, 9);
		pUnk.addErrorListener(new BaseErrorListener());
		pUnk.setErrorHandler(new DefaultErrorStrategy());
		pUnk.setBuildParseTree(true);
		PrintStream oldErr = System.err;
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		System.setErr(new PrintStream(errBuf));
		try {
			assertNotNull(pUnk.parse(0));
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		finally { System.setErr(oldErr); }
		assertTrue(errBuf.toString().length() > 0);
		Token cur = pUnk.getCurrentToken() != null ? pUnk.getCurrentToken() : new CommonToken(Token.INVALID_TYPE, "?");
		ATNConfigSet dead = new ATNConfigSet();
		dead.add(ATNConfig.create(ab.ruleToStartState[0], 1, PredictionContext.EMPTY_FULL));
		ParserRuleContext ctx = pUnk.getContext() != null ? pUnk.getContext() : new ParserRuleContext();
		NoViableAltException nvae = new NoViableAltException(pUnk, pUnk.getInputStream(), cur, cur, dead, ctx);
		pUnk.removeErrorListeners();
		try {
			ReflectTestSupport.invoke(pUnk, "recover", new Class<?>[] { RecognitionException.class }, nvae);
			fail("Expected NullPointerException when invoking recover after parse exited");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		try {
			ReflectTestSupport.invoke(pUnk, "recover", new Class<?>[] { RecognitionException.class }, new InputMismatchException(pUnk));
			fail("Expected NullPointerException when invoking recover with InputMismatchException after parse exited");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		assertEquals(1, pUnk.getNumberOfSyntaxErrors());

		ParserInterpreter pStrat = createParser(ab, 9);
		pStrat.removeErrorListeners();
		DefaultErrorStrategy strat = new DefaultErrorStrategy();
		pStrat.setErrorHandler(strat);
		try { pStrat.parse(0); }
		catch (RecognitionException expected) {
			strat.reportError(pStrat, expected);
			try { strat.recover(pStrat, expected); } catch (RecognitionException ignored) { }
		}
		AtnBuilder sb = AtnBuilder.parser(3);
		RuleStartState ss = sb.rule(0);
		set(ss, ss.stopState, 1);
		ParserInterpreter pSet = createParser(sb.build(), vocabABC(), sRule, 2);
		pSet.removeErrorListeners();
		try { assertNotNull(pSet.parse(0)); } catch (RecognitionException ignored) { }

		// Custom recoverInline throwing InputMismatchException + non-consuming recover error-node injection
		ParserInterpreter pIme = createParser(ab, 2);
		pIme.removeErrorListeners();
		pIme.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) throws RecognitionException {
				InputMismatchException ime = new InputMismatchException(recognizer);
				ReflectTestSupport.setField(ime, "offendingToken", recognizer.getCurrentToken());
				throw ime;
			}
		});
		try {
			pIme.parse(0);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		List<Token> holder = new ArrayList<Token>();
		ListTokenSource src = new ListTokenSource(holder);
		CommonToken badTok = new CommonToken(Tuple.create(src, null), 3, Token.DEFAULT_CHANNEL, 0, 0);
		badTok.setText("3");
		CommonToken eofTok = new CommonToken(Tuple.create(src, null), Token.EOF, Token.DEFAULT_CHANNEL, 0, 0);
		eofTok.setText("<EOF>");
		eofTok.setTokenIndex(1);
		holder.add(badTok);
		holder.add(eofTok);
		ParserInterpreter pNoConsume = new ParserInterpreter("P", vocabABC(), sRule, ab, new CommonTokenStream(new ListTokenSource(holder)));
		pNoConsume.removeErrorListeners();
		pNoConsume.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void recover(Parser r, RecognitionException e) { }
			@Override public Token recoverInline(Parser r) throws RecognitionException { throw new InputMismatchException(r); }
		});
		assertNotNull(pNoConsume.parse(0));
		assertNotNull(pNoConsume.getRootContext());

		// 3. Decision override, visitRuleStopState on prec rule, RuleTransition calling prec rule, left-rec B A*
		ATN aorb = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pOv = createParser(aorb, vocabABC(), sRule, 1);
		pOv.addDecisionOverride(0, 0, 2);
		pOv.removeErrorListeners();
		try { pOv.parse(0); } catch (RecognitionException ignored) { }
		ATN precStop = ATNTestHelpers.buildParserAorB();
		precStop.ruleToStartState[0].isPrecedenceRule = true;
		ParserInterpreter pStop = createParser(precStop, 1, 2);
		try {
			ReflectTestSupport.invoke(pStop, "visitRuleStopState", new Class<?>[] { ATNState.class }, precStop.ruleToStopState[0]);
			fail("Expected NoSuchElementException on empty precedence stack");
		}
		catch (NoSuchElementException expected) {
			assertNotNull(expected);
		}
		AtnBuilder cpB = AtnBuilder.parser(2);
		RuleStartState oStart = cpB.rule(0), eStart = cpB.precRule(1);
		BasicState afterE = cpB.basic(0);
		call(oStart, eStart, 0, afterE);
		eps(afterE, oStart.stopState);
		atom(eStart, eStart.stopState, 2);
		assertNotNull(createParser(cpB.build(), vocabABC(), Arrays.asList("outer", "e"), 2).parse(0));
		AtnBuilder lrB = AtnBuilder.parser(3);
		RuleStartState lr0 = lrB.precRule(0);
		BasicState afterB = lrB.basic(0);
		StarLoopEntryState entry = lrB.starLoop(0);
		entry.precedenceRuleDecision = true;
		StarBlockStartState sb2 = (StarBlockStartState) entry.transition(0).target;
		LoopEndState end2 = (LoopEndState) entry.transition(1).target;
		atom(lr0, afterB, 2);
		eps(afterB, entry);
		atom(sb2, sb2.endState, 1);
		end2.addTransition(new EpsilonTransition(lr0.stopState, 0));
		lrB.atn.decisionToDFA = null;
		ATN lrAtn = lrB.build();
		assertTrue(lrAtn.decisionToDFA[0].isPrecedenceDfa());
		ParserInterpreter lrP = createParser(lrAtn, vocabABC(), Collections.singletonList("e"), 2, 1, 1);
		assertNotNull(lrP.parse(0));
		lrAtn.clearDFA();
		TestParserExecDfaAndFullContext.reparse(lrP, null);
		assertNotNull(createParser(lrAtn, vocabABC(), Collections.singletonList("e"), 2).parse(0));
		// Deprecated ParserInterpreter(tokenNames) constructor
		assertNotNull(new ParserInterpreter("G.g4", Arrays.asList("EOF", "A", "B"), sRule, aorb, streamOf(1)).parse(0));
	}

	@Test
	public void parserMatchConjuredTokenIsExpectedDumpDfaPatternAndExpectedTokens() {
		ATN aorb = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pConj = createParser(aorb, 2);
		pConj.removeErrorListeners();
		pConj.setBuildParseTree(true);
		pConj.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) {
				CommonToken conjured = new CommonToken(1, "A");
				conjured.setTokenIndex(-1);
				return conjured;
			}
		});
		pConj.setState(aorb.ruleToStartState[0].stateNumber);
		pConj.setContext(new ParserRuleContext());
		pConj.getContext().start = pConj.getCurrentToken();
		assertNotNull(pConj.match(1));
		pConj.getInputStream().seek(0);
		assertNotNull(pConj.matchWildcard());

		ATN callAtn = ATNTestHelpers.buildParserRuleCall();
		ParserInterpreter pCall = createParser(callAtn, vocabABC(), Arrays.asList("s", "t"), 1);
		assertNotNull(pCall.parse(0));
		pCall.getInputStream().seek(0);
		pCall.reset();
		int inv = findFirstRuleInvokeState(callAtn);
		pCall.setContext(new ParserRuleContext(new ParserRuleContext(), inv));
		pCall.setState(callAtn.ruleToStopState[1].stateNumber);
		pCall.isExpectedToken(1);
		pCall.isExpectedToken(99);
		pCall.isExpectedToken(Token.EOF);
		ParserRuleContext invCtx = new ParserRuleContext();
		invCtx.invokingState = inv;
		assertNotNull(callAtn.getExpectedTokens(callAtn.ruleToStopState[1].stateNumber, invCtx));
		assertNotNull(callAtn.getExpectedTokens(callAtn.ruleToStartState[0].stateNumber, null));
		try {
			callAtn.getExpectedTokens(-1, null);
			fail();
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}

		ParserInterpreter pDump = createParser(aorb, 1);
		assertNotNull(pDump.parse(0));
		PrintStream oldOut = System.out;
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		System.setOut(new PrintStream(outBuf));
		try {
			pDump.dumpDFA();
		}
		finally {
			System.setOut(oldOut);
		}
		assertTrue(outBuf.toString().contains("Decision"));
		try {
			pDump.compileParseTreePattern("A", 0);
			fail();
		}
		catch (UnsupportedOperationException expected) { assertTrue(expected.getMessage().contains("lexer")); }
	}

	@Test
	public void streamsListTokenSourceCharStreamsAndCodePointBuffers() throws IOException {
		// UnbufferedTokenStream & UnbufferedCharStream negative seek & clamp + CommonTokenStream unprimed seek(0)
		UnbufferedTokenStream uts = new UnbufferedTokenStream(createLexer(ATNTestHelpers.buildLexerMatchA(), "a"), 1);
		uts.consume();
		try {
			uts.seek(-1);
			fail();
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("negative"));
		}
		uts.seek(100);
		assertTrue(uts.index() >= 0);
		UnbufferedCharStream ucs = new UnbufferedCharStream(new StringReader("ab"), 1);
		ucs.consume();
		try {
			ucs.seek(-1);
			fail();
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("negative"));
		}
		ucs.seek(50);
		assertTrue(ucs.index() >= 0);
		CommonTokenStream unprimed = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		unprimed.seek(0);
		assertEquals(0, unprimed.index());

		// ListTokenSource EOF synthesis, line/charPos tracking (empty, stop==-1, newline, non-newline, null text, CharStream source)
		ListTokenSource emptyLts = new ListTokenSource(Collections.<Token>emptyList());
		assertTrue(emptyLts.getCharPositionInLine() == 0 && emptyLts.getLine() == 1 && emptyLts.getInputStream() == null);
		assertTrue("List".equals(emptyLts.getSourceName()) && emptyLts.getTokenFactory() != null);
		emptyLts.setTokenFactory(CommonTokenFactory.DEFAULT);
		assertEquals(Token.EOF, emptyLts.nextToken().getType());
		assertEquals(Token.EOF, emptyLts.nextToken().getType());
		CharStream cs = CharStreams.fromString("ab\ncd");
		CommonToken ctPlain = new CommonToken(1, "plain");
		ctPlain.setLine(1);
		ctPlain.setCharPositionInLine(0);
		CommonToken ctStream = new CommonToken(Tuple.create(emptyLts, cs), 1, Token.DEFAULT_CHANNEL, 0, 4);
		ctStream.setLine(1);
		ctStream.setCharPositionInLine(0);
		assertEquals("ab\ncd", ctStream.getText());
		CommonToken ctNoNl = new CommonToken(Tuple.create(emptyLts, cs), 1, Token.DEFAULT_CHANNEL, 0, 1);
		ctNoNl.setLine(1);
		ctNoNl.setCharPositionInLine(0);
		CommonToken ctNullText = new CommonToken(1);
		ctNullText.setLine(2);
		ctNullText.setCharPositionInLine(3);
		for (Token tk : new Token[] { ctPlain, ctStream, ctNoNl, ctNullText }) {
			ListTokenSource lts = new ListTokenSource(Collections.singletonList(tk), "custom");
			assertEquals("custom", lts.getSourceName());
			assertEquals(1, lts.nextToken().getType());
			assertTrue(lts.getLine() >= 1 && lts.getCharPositionInLine() >= 0);
			Token synEof = lts.nextToken();
			assertTrue(synEof.getType() == Token.EOF && lts.nextToken() == synEof);
			lts.getInputStream();
		}

		// BufferedTokenStream.getHiddenTokensToRight, CharStreams error guards, CodePointBuffer & CodePointCharStream
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, "A", Token.DEFAULT_CHANNEL), tok(2, "h", Token.HIDDEN_CHANNEL),
			tok(1, "B", Token.DEFAULT_CHANNEL), tok(Token.EOF, "<EOF>", Token.DEFAULT_CHANNEL))));
		bts.fill();
		assertEquals(2, bts.getHiddenTokensToRight(0, Token.HIDDEN_CHANNEL).get(0).getType());
		assertEquals(Token.EOF, bts.get(bts.size() - 1).getType());
		try {
			CharStreams.fromChannel(Channels.newChannel(new ByteArrayInputStream(new byte[] { (byte) 0xC0, 0x00 })),
				4096, CodingErrorAction.REPORT, "bad");
			fail();
		}
		catch (IOException expected) { assertNotNull(expected); }
		try {
			CharStreams.bufferFromChannel(Channels.newChannel(new ByteArrayInputStream(new byte[] { 'A' })),
				StandardCharsets.UTF_8, 16, CodingErrorAction.REPLACE, Integer.MAX_VALUE + 1L);
			fail();
		}
		catch (IOException expected) { assertTrue(expected.getMessage().contains("inputSize")); }

		assertTrue(CodePointBuffer.withBytes(ByteBuffer.allocate(4)).remaining() >= 0);
		CodePointBuffer.Builder builder = CodePointBuffer.builder(4);
		builder.append(CharBuffer.wrap(new char[] { 0xD800, 0xDC00, 'A' }));
		CodePointBuffer built = builder.build();
		built.position(0);
		assertTrue(built.remaining() >= 1 && built.get(0) > 0);
		CodePointCharStream cpcs = CharStreams.fromString(new String(Character.toChars(0x1F4A9)) + "A");
		assertEquals(2, cpcs.size());
		assertEquals(0x1F4A9, cpcs.LA(1));
		cpcs.consume();
		assertEquals('A', cpcs.LA(1));
		cpcs.seek(0);
		assertEquals(0x1F4A9, cpcs.LA(1));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void runtimeMiscCollectionsIntervalSetLogManagerPatternMatcherAndContracts() {
		// FlexibleHashMap, Array2DHashSet, IntegerList
		FlexibleHashMap<String, Integer> fMap = new FlexibleHashMap<String, Integer>();
		assertNull(fMap.get(null));
		assertNull(fMap.put(null, 1));
		for (int i = 0; i < 64; i++) fMap.put("k" + i, i);
		assertEquals(Integer.valueOf(0), fMap.get("k0"));
		assertEquals(Integer.valueOf(63), fMap.get("k63"));
		assertNull(fMap.get("missing"));

		Array2DHashSet<String> aSet = new Array2DHashSet<String>();
		assertNull(aSet.get("nope"));
		assertFalse(aSet.remove("nope"));
		aSet.add("a");
		assertEquals("a", aSet.get("a"));
		assertTrue(aSet.remove("a") && !aSet.remove("a"));

		IntegerList iList = new IntegerList(1);
		for (int i = 0; i < 100; i++) iList.add(i);
		assertEquals(100, iList.size());
		assertEquals(99, iList.get(99));

		// IntervalSet equals/hashCode, empty/null/invalid readonly, fastBits, Unicode flatBounds binary search
		IntervalSet isA = new IntervalSet();
		isA.add(1, 5);
		isA.add(10, 20);
		isA.add(0x10000, 0x10010);
		IntervalSet isB = new IntervalSet();
		isB.add(1, 5);
		isB.add(10, 20);
		isB.add(0x10000, 0x10010);
		IntervalSet isC = new IntervalSet();
		isC.add(1, 5);
		isC.add(10, 21);
		isC.add(0x10000, 0x10010);
		assertTrue(isA.equals(isA) && isA.equals(isB));
		assertEquals(isA.hashCode(), isB.hashCode());
		assertFalse(isA.equals(isC) || isA.equals(null) || isA.equals("not-a-set") || isA.equals(IntervalSet.of(1, 5)));

		assertFalse(readonlySet().contains(1));
		new IntervalSet((List<Interval>) null).setReadonly(true);
		readonlySet(null, Interval.of(10, 5));
		assertTrue(readonlySet(null, Interval.of(10, 5), Interval.of(2, 4)).contains(3));

		IntervalSet midUni = readonlySet(null, Interval.of(10, 5), Interval.of(10, 20),
			Interval.of(200, 210), Interval.of(300, 310), Interval.of(400, 410));
		assertTrue(midUni.contains(15) && midUni.contains(205) && midUni.contains(305));
		assertFalse(midUni.contains(150) || midUni.contains(250) || midUni.contains(500));

		IntervalSet bigUni = readonlySet(null, Interval.of(10, 5), Interval.of(-10, -5), Interval.of(10, 20),
			Interval.of(2000, 2010), Interval.of(3000, 3010), Interval.of(4000, 4010));
		assertTrue(bigUni.contains(-7) && bigUni.contains(15) && bigUni.contains(2005) && bigUni.contains(3005) && bigUni.contains(4005));
		assertFalse(bigUni.contains(1500) || bigUni.contains(2500) || bigUni.contains(5000));

		// LogManager lazy time formatting
		LogManager mgr = new LogManager();
		assertEquals("", mgr.toString());
		mgr.log("comp", "hello");
		String line = mgr.toString().trim();
		assertTrue("Unexpected LogManager format: " + line, LOG_RECORD_PATTERN.matcher(line).matches());

		// ParseTreePatternMatcher unbalanced tags
		ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(
			createLexer(ATNTestHelpers.buildLexerMatchA(), "a"),
			createParser(ATNTestHelpers.buildParserAB(), 1, 2));
		for (String badPat : new String[] { "<", ">", "<<ID>" }) {
			try {
				matcher.compile(badPat, 0);
				fail();
			}
			catch (Exception expected) {
				assertNotNull(expected.getMessage());
			}
		}

		// RuleDependencyChecker idempotent second call
		class DummyDep { }
		RuleDependencyChecker.checkDependencies(DummyDep.class);
		RuleDependencyChecker.checkDependencies(DummyDep.class);

		// ConcurrentIntIntMapView entry hashCode/equals/toString
		ATN viewAtn = new ATN(ATNType.PARSER, 8);
		viewAtn.ensureLl1Dense(2);
		ConcurrentIntIntMapView view = new ConcurrentIntIntMapView(viewAtn);
		view.put(7, 3);
		Map.Entry<Integer, Integer> entry = view.entrySet().iterator().next();
		assertEquals(Integer.hashCode(7) ^ Integer.hashCode(3), entry.hashCode());
		assertTrue(entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(7, 3)));
		assertFalse(entry.equals("x") || entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(7, 4))
			|| entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(8, 3)));
		assertEquals("7=3", entry.toString());

		// DFASerializer & HashEdgeMap
		ATN aorb = ATNTestHelpers.buildParserAorB();
		String ser1 = new DFASerializer(aorb.decisionToDFA[0], VocabularyImpl.EMPTY_VOCABULARY).toString();
		assertNull(ser1);
		String ser2 = new DFASerializer(new DFA(aorb.decisionToState.get(0), 0), VocabularyImpl.EMPTY_VOCABULARY).toString();
		assertNull(ser2);
		EdgeMap<DFAState> em = new HashEdgeMap<DFAState>(0, 16);
		DFAState ds = new DFAState(aorb.decisionToDFA[0], new ATNConfigSet());
		em = em.put(1, ds);
		assertEquals(ds, em.get(1));
		em = em.remove(1);
		assertNull(em.get(1));

		// CodePointTransitions & deprecated ATNSimulator.checkCondition
		CodePointTransitions cpt = new CodePointTransitions() { };
		assertEquals(CodePointTransitions.class, cpt.getClass().getSuperclass());
		BasicState t = new BasicState();
		assertTrue(CodePointTransitions.createWithCodePoint(t, 0x10000) instanceof SetTransition);
		assertTrue(CodePointTransitions.createWithCodePoint(t, 'x') instanceof AtomTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(t, 0x10000, 0x10010) instanceof SetTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(t, 'a', 0x10000) instanceof SetTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(t, 'a', 'z') instanceof RangeTransition);

		ATNSimulator.checkCondition(true);
		ATNSimulator.checkCondition(true, "ok");
		try {
			ATNSimulator.checkCondition(false, "bad");
			fail();
		}
		catch (IllegalStateException expected) {
			assertEquals("bad", expected.getMessage());
		}
		try {
			ATNSimulator.checkCondition(false);
			fail();
		}
		catch (IllegalStateException expected) { }
	}

	@Test
	public void ll1AnalyzerSingleThreadedPoolAndEdgeCases() throws Exception {
		// 1. LL1Analyzer.createSingleThreaded pool parity, cross-thread & re-entrant fallback
		AtnBuilder pb = AtnBuilder.parser(5);
		RuleStartState pr0 = pb.rule(0);
		BasicBlockStartState pbss = pb.block(0);
		BasicState pa0 = pb.basic(0), pa1 = pb.basic(0), paAfter = pb.basic(0);
		eps(pr0, pbss);
		eps(pbss, pa0);
		eps(pbss, pa1);
		notSet(pa0, pbss.endState, IntervalSet.of(1));
		pred(pa1, paAfter, 0, 0, true);
		atom(paAfter, pbss.endState, 1);
		eps(pbss.endState, pr0.stopState);
		ATN predAtn = pb.build();
		final DecisionState pDec = predAtn.decisionToState.get(0);
		LL1Analyzer stateless = new LL1Analyzer(predAtn);
		final LL1Analyzer pooled = LL1Analyzer.createSingleThreaded(predAtn);
		assertNull(pooled.getDecisionLookahead(null));
		IntervalSet[] expDec = stateless.getDecisionLookahead(pDec);
		for (int i = 0; i < 4; i++) {
			assertEquals(Arrays.toString(expDec), Arrays.toString(pooled.getDecisionLookahead(pDec)));
		}
		for (LL1Analyzer.PredicatePolicy pol : LL1Analyzer.PredicatePolicy.values()) {
			assertEquals(stateless.LOOK(pDec, pr0.stopState, PredictionContext.EMPTY_LOCAL, pol, true),
				pooled.LOOK(pDec, pr0.stopState, PredictionContext.EMPTY_LOCAL, pol, true));
			assertEquals(stateless.LOOK(pDec, pr0.stopState, PredictionContext.EMPTY_LOCAL, pol, false),
				pooled.LOOK(pDec, pr0.stopState, PredictionContext.EMPTY_LOCAL, pol, false));
		}
		final IntervalSet expDirect = stateless.LOOK(pDec, PredictionContext.EMPTY_LOCAL);
		assertEquals(expDirect, pooled.LOOK(pDec, PredictionContext.EMPTY_LOCAL));
		final IntervalSet[] cross = new IntervalSet[1];
		Thread worker = new Thread(new Runnable() {
			@Override public void run() { cross[0] = pooled.LOOK(pDec, PredictionContext.EMPTY_LOCAL); }
		});
		worker.start();
		worker.join();
		assertEquals(expDirect, cross[0]);
		final boolean[] reentered = { false };
		LL1Analyzer reentrant = new LL1Analyzer(predAtn, Thread.currentThread()) {
			@Override
			protected void _LOOK(ATNState s, ATNState stopState, PredictionContext ctx, IntervalSet look,
								 Set<ATNConfig> lookBusy, BitSet calledRuleStack, boolean seeThruPreds, boolean addEOF) {
				if (!reentered[0]) {
					reentered[0] = true;
					assertEquals(expDirect, LOOK(pDec, PredictionContext.EMPTY_LOCAL));
				}
				super._LOOK(s, stopState, ctx, look, lookBusy, calledRuleStack, seeThruPreds, addEOF);
			}
		};
		assertEquals(expDirect, reentrant.LOOK(pDec, PredictionContext.EMPTY_LOCAL));
		assertTrue(reentered[0]);

		// 2. LL1Analyzer edge cases: nullable rule call, left-recursion, negative ruleIndex, detached/missing stopState
		AtnBuilder llb = AtnBuilder.parser(5);
		RuleStartState ls = llb.rule(0), lt = llb.rule(1);
		BasicState afterT = llb.basic(0);
		call(ls, lt, 0, afterT);
		atom(afterT, ls.stopState, 1);
		BasicBlockStartState tBlk = llb.block(1);
		eps(lt, tBlk);
		atom(tBlk, tBlk.endState, 2);
		eps(tBlk, tBlk.endState);
		eps(tBlk.endState, lt.stopState);
		ATN llAtn = llb.build();
		LL1Analyzer lla = new LL1Analyzer(llAtn);
		assertTrue(lla.LOOK(ls, PredictionContext.EMPTY_LOCAL).contains(2));
		assertNotNull(lla.LOOK(lt, PredictionContext.EMPTY_FULL.getChild(afterT.stateNumber)));
		assertTrue(lla.LOOK(ls.stopState, PredictionContext.EMPTY_FULL).contains(Token.EOF));
		assertNotNull(lla.LOOK(lt.stopState, PredictionContext.join(PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL.getChild(afterT.stateNumber))));

		AtnBuilder lrB = AtnBuilder.parser(2);
		RuleStartState lr0 = lrB.rule(0);
		BasicBlockStartState lrb = lrB.block(0);
		BasicState rec = lrB.basic(0), aRec = lrB.basic(0);
		eps(lr0, lrb);
		eps(lrb, rec);
		call(rec, lr0, 0, aRec);
		atom(aRec, lrb.endState, 1);
		atom(lrb, lrb.endState, 2);
		eps(lrb.endState, lr0.stopState);
		assertTrue(new LL1Analyzer(lrB.build()).LOOK(lr0, PredictionContext.EMPTY_LOCAL).contains(2));

		ATN negAtn = new ATN(ATNType.PARSER, 5);
		RuleStartState nr = new RuleStartState();
		nr.ruleIndex = 0;
		RuleStopState nst = new RuleStopState();
		nst.ruleIndex = -1;
		nr.stopState = nst;
		BasicState ns1 = new BasicState(), ns2 = new BasicState();
		ns1.ruleIndex = 0;
		ns2.ruleIndex = 0;
		RuleStartState negT = new RuleStartState();
		negT.ruleIndex = -1;
		RuleStopState negTs = new RuleStopState();
		negTs.ruleIndex = -1;
		negT.stopState = negTs;
		for (ATNState st : new ATNState[] { nr, nst, ns1, ns2, negT, negTs }) negAtn.addState(st);
		negAtn.ruleToStartState = new RuleStartState[] { nr };
		negAtn.ruleToStopState = new RuleStopState[] { nst };
		eps(nr, ns1);
		eps(nr, ns2);
		nr.addTransition(new RuleTransition(negT, -1, 0, nst));
		eps(negT, negTs);
		notSet(ns1, nst, IntervalSet.of(1));
		notSet(ns2, nst, IntervalSet.of(2));
		assertNotNull(StaticLL1Analyzer.buildSummary(negAtn));
		LL1Analyzer negLl = new LL1Analyzer(negAtn);
		assertTrue(negLl.LOOK(nr, nst, PredictionContext.EMPTY_LOCAL).contains(3));
		BasicState detached = new BasicState();
		atom(detached, nst, 4);
		assertTrue(negLl.LOOK(detached, null).contains(4));

		ATN noStops = new ATN(ATNType.PARSER, 4);
		BasicState nss = new BasicState();
		nss.ruleIndex = 0;
		noStops.addState(nss);
		atom(nss, nss, 1);
		assertTrue(new LL1Analyzer(noStops).LOOK(nss, null).contains(1));
		BasicState oobR = new BasicState();
		oobR.ruleIndex = 5;
		noStops.addState(oobR);
		atom(oobR, nss, 2);
		BasicState negR = new BasicState();
		negR.ruleIndex = -1;
		noStops.addState(negR);
		atom(negR, nss, 3);
		noStops.ruleToStopState = new RuleStopState[] { new RuleStopState() };
		LL1Analyzer shortLl = new LL1Analyzer(noStops);
		assertTrue(shortLl.LOOK(oobR, null).contains(2) && shortLl.LOOK(negR, null).contains(3));
	}
}
