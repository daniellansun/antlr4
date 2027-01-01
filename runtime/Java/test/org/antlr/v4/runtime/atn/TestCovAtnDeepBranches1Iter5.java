/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 deep branch &amp; residual line tests across
 * {@link ATNStaticSummary}, {@link ContextFollowAnalyzer},
 * {@link ATNLl1TableSupport}, {@link ColdEdgeSingleFlight},
 * {@link PredicateAllowListMatcher}, {@link PredicateAllowListParser},
 * {@link PredicateRuntimeSymbolResolver}, {@link StaticParserDfaDecoder},
 * {@link PrecedenceLL1Analyzer}, {@link StaticLL1Analyzer}, and
 * {@link ParserPredicateSupport}.
 */
public class TestCovAtnDeepBranches1Iter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static void freezeAll(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
	}

	private static ATN buildSimpleParserAtn(int maxTok, boolean prec, final Runnable onHook) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);

		ATNState hook = new ATNState() {
			@Override
			public int getStateType() {
				return BASIC;
			}

			@Override
			public int getNumberOfTransitions() {
				if (onHook != null) {
					onHook.run();
				}
				return super.getNumberOfTransitions();
			}
		};
		addState(atn, hook, 0);

		DecisionState dec;
		if (prec) {
			StarLoopEntryState loop = new StarLoopEntryState();
			loop.precedenceRuleDecision = true;
			dec = loop;
		}
		else {
			BasicBlockStartState b = new BasicBlockStartState();
			BlockEndState end = new BlockEndState();
			b.endState = end;
			addState(atn, end, 0);
			dec = b;
		}
		addState(atn, dec, 0);
		atn.defineDecisionState(dec);

		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		addState(atn, a1, 0);
		addState(atn, a2, 0);

		r0.addTransition(new EpsilonTransition(hook));
		hook.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(s0, 1));
		a2.addTransition(new AtomTransition(s0, 2));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		freezeAll(atn);
		return atn;
	}

	@Test
	public void testHookEpochInvalidationSummaryContextFollowAndLl1Support() {
		// 1. ATNStaticSummary L447: bump structuralEpoch inside createLazyTable.
		final AtomicBoolean fired1 = new AtomicBoolean(false);
		final ATN[] ref1 = new ATN[1];
		ATN atn1 = buildSimpleParserAtn(4, false, new Runnable() {
			@Override
			public void run() {
				if (ref1[0] != null && fired1.compareAndSet(false, true)) {
					ref1[0].bumpStructuralEpoch();
				}
			}
		});
		ATNStaticSummary sum1 = atn1.getStaticSummary();
		assertNotNull(sum1);
		ref1[0] = atn1;
		assertNull(sum1.getOrCreateContextFollowTable(atn1));
		assertTrue(fired1.get());

		// 2. ContextFollowAnalyzer L133: bump structuralEpoch during analyzeDecision.
		final AtomicBoolean fired2 = new AtomicBoolean(false);
		final ATN[] ref2 = new ATN[1];
		ATN atn2 = buildSimpleParserAtn(4, false, new Runnable() {
			@Override
			public void run() {
				if (ref2[0] != null && fired2.compareAndSet(false, true)) {
					ref2[0].bumpStructuralEpoch();
				}
			}
		});
		ATNStaticSummary sum2 = atn2.getStaticSummary();
		assertNotNull(sum2);
		ContextFollowAnalyzer.ContextFollowTable cft2 = sum2.getOrCreateContextFollowTable(atn2);
		assertNotNull(cft2);
		ref2[0] = atn2;
		ParserATNSimulator sim2 = new ParserATNSimulator(null, atn2);
		assertEquals(ATN.INVALID_ALT_NUMBER, cft2.lookup(sim2, sum2, 0, ParserRuleContext.EMPTY, 1));
		assertTrue(fired2.get());

		// 3. ATNLl1TableSupport L279: bump structuralEpoch during StaticLL1Analyzer.buildSummary.
		final AtomicBoolean fired3 = new AtomicBoolean(false);
		final ATN[] ref3 = new ATN[1];
		ATN atn3 = buildSimpleParserAtn(4, false, new Runnable() {
			@Override
			public void run() {
				if (ref3[0] != null && fired3.compareAndSet(false, true)) {
					ref3[0].bumpStructuralEpoch();
				}
			}
		});
		atn3.staticSummary = null;
		ref3[0] = atn3;
		assertNull(ATNLl1TableSupport.computeStaticSummarySlow(atn3));
		assertTrue(fired3.get());

		// 4. ContextFollowAnalyzer L356-357 (pass-through caller + 2 competing local alts + nullable 3rd alt).
		ATN atn4 = new ATN(ATNType.PARSER, 4);
		RuleStartState rTop = new RuleStartState();
		RuleStopState sTop = new RuleStopState();
		rTop.stopState = sTop;
		RuleStartState rMid = new RuleStartState();
		RuleStopState sMid = new RuleStopState();
		rMid.stopState = sMid;
		RuleStartState rBot = new RuleStartState();
		RuleStopState sBot = new RuleStopState();
		rBot.stopState = sBot;
		addState(atn4, rTop, 0);
		addState(atn4, sTop, 0);
		addState(atn4, rMid, 1);
		addState(atn4, sMid, 1);
		addState(atn4, rBot, 2);
		addState(atn4, sBot, 2);

		BasicState callMid1 = new BasicState();
		BasicState followTop1 = new BasicState();
		BasicState callMid2 = new BasicState();
		BasicState followTop2 = new BasicState();
		BasicState callBot = new BasicState();
		addState(atn4, callMid1, 0);
		addState(atn4, followTop1, 0);
		addState(atn4, callMid2, 0);
		addState(atn4, followTop2, 0);
		addState(atn4, callBot, 1);

		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState blkEnd = new BlockEndState();
		dec.endState = blkEnd;
		addState(atn4, dec, 2);
		addState(atn4, blkEnd, 2);
		atn4.defineDecisionState(dec);
		// Extra decisions: nonGreedy, sll, precDfa, single-alt, out-of-range ruleIndex to hit L148-L156 branches.
		BasicBlockStartState decNg = new BasicBlockStartState();
		decNg.nonGreedy = true;
		addState(atn4, decNg, 2);
		atn4.defineDecisionState(decNg);
		BasicBlockStartState decSll = new BasicBlockStartState();
		decSll.sll = true;
		addState(atn4, decSll, 2);
		atn4.defineDecisionState(decSll);
		StarLoopEntryState decPrec = new StarLoopEntryState();
		decPrec.precedenceRuleDecision = true;
		addState(atn4, decPrec, 2);
		atn4.defineDecisionState(decPrec);
		BasicBlockStartState dec1Alt = new BasicBlockStartState();
		addState(atn4, dec1Alt, 2);
		dec1Alt.addTransition(new EpsilonTransition(sBot));
		atn4.defineDecisionState(dec1Alt);
		BasicBlockStartState decBadRule = new BasicBlockStartState();
		addState(atn4, decBadRule, 99);
		decBadRule.addTransition(new EpsilonTransition(sBot));
		decBadRule.addTransition(new EpsilonTransition(sBot));
		atn4.defineDecisionState(decBadRule);

		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		BasicState alt3 = new BasicState();
		addState(atn4, alt1, 2);
		addState(atn4, alt2, 2);
		addState(atn4, alt3, 2);

		// rTop calls rMid followed by token 1 (callMid1) OR token 2 (callMid2).
		rTop.addTransition(new EpsilonTransition(callMid1));
		rTop.addTransition(new EpsilonTransition(callMid2));
		callMid1.addTransition(new RuleTransition(rMid, 1, 0, followTop1));
		followTop1.addTransition(new AtomTransition(sTop, 1));
		callMid2.addTransition(new RuleTransition(rMid, 1, 0, followTop2));
		followTop2.addTransition(new AtomTransition(sTop, 2));
		sMid.addTransition(new EpsilonTransition(followTop1));
		sMid.addTransition(new EpsilonTransition(followTop2));

		// rMid pass-through calls rBot with follow = sMid!
		rMid.addTransition(new EpsilonTransition(callBot));
		callBot.addTransition(new RuleTransition(rBot, 2, 0, sMid));
		sBot.addTransition(new EpsilonTransition(sMid));

		// dec in rBot: alt1 matches 1, alt2 matches 1, alt3 is nullable -> unresolvedForSomePassCaller[tok=1] = true!
		rBot.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		dec.addTransition(new EpsilonTransition(alt3));
		alt1.addTransition(new AtomTransition(blkEnd, 1));
		alt2.addTransition(new AtomTransition(blkEnd, 1));
		alt3.addTransition(new EpsilonTransition(blkEnd));
		blkEnd.addTransition(new EpsilonTransition(sBot));

		atn4.ruleToStartState = new RuleStartState[] { rTop, rMid, rBot };
		atn4.ruleToStopState = new RuleStopState[] { sTop, sMid, sBot };
		atn4.decisionToDFA = new DFA[] {
			new DFA(dec, 0), new DFA(decNg, 1), new DFA(decSll, 2),
			new DFA(decPrec, 3), new DFA(dec1Alt, 4), new DFA(decBadRule, 5)
		};
		freezeAll(atn4);

		ATNStaticSummary sum4 = atn4.getStaticSummary();
		assertNotNull(sum4);
		ParserATNSimulator sim4 = new ParserATNSimulator(null, atn4);
		ParserRuleContext rootCtx = new ParserRuleContext();
		ParserRuleContext midCtx = new ParserRuleContext(rootCtx, callMid2.stateNumber);
		ParserRuleContext botCtx = new ParserRuleContext(midCtx, callBot.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim4, 0, botCtx, 1));
		for (int d = 1; d <= 5; d++) {
			assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim4, d, botCtx, 1));
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim4, 0, null, 1));
		// Also probe when staticSummary == null.
		atn4.staticSummary = null;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim4, 0, botCtx, 1));
	}

	@Test
	public void testColdEdgeSingleFlightDoubleCompleteAndInterrupt() {
		ATN atn = buildSimpleParserAtn(4, false, null);
		DFA dfa = atn.decisionToDFA[0];
		DFAState s1 = new DFAState(dfa, new ATNConfigSet());
		ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		int epoch = dfa.getClearEpoch();
		// Enter once from this thread (single-thread fast path), then from a second thread to activate slots.
		Object first = sf.enterOrJoin(dfa, null, -1, epoch);
		assertNull(first);

		final Object[] holder = new Object[1];
		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				holder[0] = sf.enterOrJoin(dfa, null, 1, epoch);
			}
		});
		t.start();
		try {
			t.join(15_000L);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ex);
		}
		assertFalse(t.isAlive());
		assertTrue(holder[0] instanceof ColdEdgeSingleFlight.InFlight);
		ColdEdgeSingleFlight.InFlight flight = (ColdEdgeSingleFlight.InFlight) holder[0];
		// Join same slot while already interrupted -> returns null immediately (L254).
		Thread.currentThread().interrupt();
		try {
			assertNull(sf.enterOrJoin(dfa, null, 1, epoch));
		}
		finally {
			assertTrue(Thread.interrupted());
		}
		// Double complete hits head == DONE_SENTINEL (L226 -> 100% line coverage on ColdEdgeSingleFlight!).
		sf.complete(flight, s1);
		sf.complete(flight, s1);
		// Different symbol in same slot hashes without matching existing entry (L201).
		Object nextTok = sf.enterOrJoin(dfa, s1, 2, epoch);
		assertTrue(nextTok instanceof ColdEdgeSingleFlight.InFlight);
		sf.complete((ColdEdgeSingleFlight.InFlight) nextTok, s1);
	}

	public static class MockSymbolLexer extends Lexer {
		public static final int TOK_A = 1;
		public static final int CUSTOM_CH = 2;
		public static final int BAD_CH = 99;
		public static final String[] channelNames = new String[] { "DEFAULT_TOKEN_CHANNEL", "HIDDEN", "CUSTOM_CH" };

		public MockSymbolLexer(CharStream input) {
			super(input);
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "A" };
		}

		@Override
		public String getGrammarFileName() {
			return "MockSymbolLexer.g4";
		}

		@Override
		public ATN getATN() {
			return new ATN(ATNType.LEXER, 1);
		}
	}

	public static class MockSymbolParser extends Parser {
		public static final int TOK_A = 1;
		private final ATN atn;
		private final Vocabulary vocab;

		public MockSymbolParser(ATN atn, TokenStream input, Vocabulary vocab) {
			super(input);
			this.atn = atn;
			this.vocab = vocab;
		}

		@Override
		public Vocabulary getVocabulary() {
			return vocab;
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() {
			return new String[] { "<INVALID>", "TOK_A" };
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "r0" };
		}

		@Override
		public String getGrammarFileName() {
			return "MockSymbolParser.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	@Test
	public void testPredicateAllowListMatcherParserAndSymbolResolverBranches() {
		Map<String, Integer> toks = Collections.singletonMap("ID", Integer.valueOf(1));
		Map<String, Integer> chans = Collections.singletonMap("HIDDEN", Integer.valueOf(1));
		List<String> quals = Collections.singletonList("MyLexer");

		// PredicateAllowListMatcher L144, L146: all null vs each non-null param combo.
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isAllowListed("foo()", null, null, null, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == ID", toks, null, null, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, chans, null, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, null, quals, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, null, null, "VocabLex"));

		// PredicateAllowListMatcher L207: isForwardOnlyAllowListed all null vs single non-null combos.
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 1", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(-1) == 1", toks, null, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 1", null, chans, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 1", null, null, quals, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 1", null, null, null, "VocabLex"));

		// PredicateAllowListMatcher L242, L305, L400, L409, L530, L546: evaluateAllowListed short-circuit & != branches.
		CommonToken t1 = new CommonToken(1, "foo");
		t1.setChannel(0);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(t1)));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == 1", null, null, null, cts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == ID", toks, null, null, cts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getChannel() == MyLexer.HIDDEN", null, chans, quals, cts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == 1", null, chans, null, cts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) != 2", null, null, quals, cts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) != 1", null, null, null, cts));
		// Short-circuit OR (exec && !left == false) and AND (exec && left == false) -> hits L400, L409, L530!
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"(_input.LA(1) == 1) || (_input.LA(1) == 2 && _input.LT(1).getType() == 3)", null, null, null, cts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"(_input.LA(1) == 9) && (_input.LA(1) == 1 || _input.LT(1).getChannel() == 0)", null, null, null, cts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"(_input.LA(1) == 9) && _kw(1, \"foo\")", null, null, null, cts));
		// Trailing garbage after valid expression hits L305 (parser.pos != end).
		assertNull(PredicateAllowListMatcher.canonicalize("_input.LA(1) == 1 trailing", null));
		assertNull(PredicateAllowListMatcher.canonicalize("_input.LA(1) == 1 /* unterminated", null));

		// PredicateAllowListParser L234, L244, L279, L375, L397, L548.
		assertNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"abc\")", null, false));
		assertNull(PredicateAllowListMatcher.canonicalize("_kw[1]", null, true));
		assertEquals("ELTX(1,3:foo)", PredicateAllowListMatcher.canonicalize("\"foo\".equals(_input.LT(1) .getText())", null));
		assertNull(PredicateAllowListMatcher.canonicalize("\"foo\".equals(_input.LT(1) /*", null));
		assertNull(PredicateAllowListMatcher.canonicalize("\"foo\".equals(_input.LT(1))", null));
		assertNull(PredicateAllowListMatcher.canonicalize("\"foo\" == 1", null));
		assertNull(PredicateAllowListMatcher.canonicalize("_input.LT(1) getType()", null));
		assertNull(PredicateAllowListMatcher.canonicalize("_input.LT(1).getText().equals[\"a\"]", null));
		assertNull(PredicateAllowListMatcher.canonicalize("_input.LT(1).getText().equals(\"\\u12\")", null));
		assertNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"\\u12\")", null, true));
		assertNotNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"\\u03B1\")", null, true));

		// PredicateRuntimeSymbolResolver L55, L59, L119, L128, L141, L184, L193.
		ATN pAtn = buildSimpleParserAtn(3, false, null);
		Vocabulary vocabWithEmpty = new VocabularyImpl(
			new String[] { null, "'a'", "'b'" },
			new String[] { null, "TOK_A", "" });
		MockSymbolParser mp = new MockSymbolParser(pAtn, cts, vocabWithEmpty);
		PredicateRuntimeSymbolResolver rAttached = new PredicateRuntimeSymbolResolver(
			mp, MockSymbolLexer.class, new String[] { "DEFAULT_TOKEN_CHANNEL", "HIDDEN", "CUSTOM_CH" });
		assertEquals(Integer.valueOf(1), rAttached.resolveToken(null, "TOK_A"));
		assertEquals(Integer.valueOf(1), rAttached.resolveToken("MockSymbolParser", "TOK_A"));
		assertEquals(Integer.valueOf(1), rAttached.resolveToken("MockSymbolLexer", "TOK_A"));
		assertEquals(Integer.valueOf(2), rAttached.resolveChannel("MockSymbolLexer", "CUSTOM_CH"));
		assertNull(rAttached.resolveChannel("MockSymbolLexer", "BAD_CH"));
		assertNull(rAttached.resolveChannel("MockSymbolLexer", "TOK_A"));

		// Without attached channel names: falls back to static MockSymbolLexer.channelNames reflection (L184/L193).
		PredicateRuntimeSymbolResolver rStatic = new PredicateRuntimeSymbolResolver(mp, null, null);
		assertEquals(Integer.valueOf(2), rStatic.resolveChannel("TestCovAtnDeepBranches1Iter5$MockSymbolLexer", "CUSTOM_CH"));
		assertNull(rStatic.resolveChannel("TestCovAtnDeepBranches1Iter5$MockSymbolLexer", "BAD_CH"));
		assertNull(rStatic.resolveChannel("NoSuchLexer", "CUSTOM_CH"));
		// Null ATN + null vocab branch (L55).
		MockSymbolParser mpNull = new MockSymbolParser(null, cts, null);
		PredicateRuntimeSymbolResolver rNull = new PredicateRuntimeSymbolResolver(mpNull, null, null);
		assertEquals(Integer.valueOf(Token.EOF), rNull.resolveToken(null, "EOF"));
	}

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int u = v;
		while ((u & ~0x7F) != 0) {
			out.write((u & 0x7F) | 0x80);
			u >>>= 7;
		}
		out.write(u);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static StaticParserDfaSupport.BlobSource b64Source(final byte[] raw) {
		final String enc = Base64.getEncoder().encodeToString(raw);
		return new StaticParserDfaSupport.BlobSource() {
			@Override
			public int getSegmentCount() {
				return 1;
			}

			@Override
			public String getSegment(int index) {
				return enc;
			}
		};
	}

	private static byte[] headerBytes(int maxTok, int decCount, int numNonPrec) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write('A');
		out.write('P');
		out.write(1);
		writeUInt(out, maxTok);
		writeUInt(out, decCount);
		writeUInt(out, numNonPrec);
		return out.toByteArray();
	}

	@Test
	public void testStaticParserDfaDecoderValidationAndColdEntryBranches() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicBlockStartState d0 = new BasicBlockStartState();
		BlockEndState e0 = new BlockEndState();
		d0.endState = e0;
		StarLoopEntryState d1 = new StarLoopEntryState();
		d1.precedenceRuleDecision = true;
		addState(atn, d0, 0);
		addState(atn, e0, 0);
		addState(atn, d1, 0);
		atn.defineDecisionState(d0);
		atn.defineDecisionState(d1);
		BasicState b1 = new BasicState();
		BasicState b2 = new BasicState();
		addState(atn, b1, 0);
		addState(atn, b2, 0);
		r0.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(b1));
		d0.addTransition(new EpsilonTransition(b2));
		b1.addTransition(new AtomTransition(e0, 1));
		b2.addTransition(new AtomTransition(e0, 2));
		e0.addTransition(new EpsilonTransition(d1));
		d1.addTransition(new EpsilonTransition(s0));
		d1.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0), new DFA(d1, 1) };
		freezeAll(atn);

		// 1. Base64 segment edge cases (L484, L488, L495).
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "QVA=" : null; }
		}));
		// Multi-segment valid Base64 decode of minimal empty bundle (numNonPrec=0, numPrec=0).
		ByteArrayOutputStream emptyBundle = new ByteArrayOutputStream();
		emptyBundle.write('A'); emptyBundle.write('P'); emptyBundle.write(1);
		writeUInt(emptyBundle, 3); writeUInt(emptyBundle, 2); writeUInt(emptyBundle, 0); writeUInt(emptyBundle, 0);
		final byte[] emptyRaw = emptyBundle.toByteArray();
		final String seg0 = Base64.getEncoder().encodeToString(Arrays.copyOfRange(emptyRaw, 0, 4));
		final String seg1 = Base64.getEncoder().encodeToString(Arrays.copyOfRange(emptyRaw, 4, emptyRaw.length));
		assertNotNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? seg0 : seg1; }
		}));

		// 2. Header validation failures (L255, L264, L269, L273, L285, L291, L304, L310, L315).
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(headerBytes(99, 2, 0)))); // wrong maxTok
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(headerBytes(3, 99, 0)))); // wrong decCount
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(headerBytes(3, 2, 5))));  // numNonPrec > decCount

		// nonPrec with d >= decCount & d pointing to prec decision d1.
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 5);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 1);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray()))); // d1 is prec decision!

		// numPrec > decCount.
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 5);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// prec decision with non-descending cutoffs (c > 0 && cutoffs[c] >= cutoffs[c-1]).
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 1); writeUInt(b, 2); writeSInt(b, 2); writeSInt(b, 2);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// prec decision with tableCount == 0 & bucketIdx > tableCount.
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 2); writeUInt(b, 0);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 2); writeUInt(b, 1); writeUInt(b, 9); writeUInt(b, 0);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// 3. Flat table & RLE failures (L342, L377, L381, L386, L420, L424, L471).
		// Invalid hasConflictsByte == 2.
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(2);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// RLE byte count > remaining len (alphaLen = 5, run count = 10 -> hdr = (9<<1)=18).
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0); writeUInt(b, 18); b.write(0);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// RLE byte class value >= numClasses.
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0); writeUInt(b, 8); b.write(5);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// RLE short count > len (alphaLen = 5, run count = 10).
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0); writeUInt(b, 8); b.write(0);
		writeUInt(b, 18); writeSInt(b, -1);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// RLE short invalid alt > numAlts (numAlts = 2, encode alt 5 = -(5+1) = -6 -> fails L471).
		b.reset();
		b.write('A'); b.write('P'); b.write(1); writeUInt(b, 3); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0); writeUInt(b, 8); b.write(0);
		writeUInt(b, 8); writeSInt(b, -6);
		assertNull(StaticParserDfaDecoder.decode(atn, b64Source(b.toByteArray())));

		// 4. Cold entry guards (L136, L177): register valid AOT source so prec-context guards run.
		atn.getOptRegistry().registerAotParserSource(new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? seg0 : seg1; }
		});
		CommonTokenStream cts = new CommonTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		ParserATNSimulator simNoParser = new ParserATNSimulator(null, atn);
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(simNoParser, atn.decisionToDFA[0], cts, 1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simNoParser, atn.decisionToDFA[1], cts, null, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simNoParser, atn.decisionToDFA[1], cts, null, false));
		MockSymbolParser mp = new MockSymbolParser(atn, cts, VocabularyImpl.EMPTY_VOCABULARY);
		ParserATNSimulator simWithParser = new ParserATNSimulator(mp, atn);
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simWithParser, atn.decisionToDFA[1], cts, null, 1, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simWithParser, atn.decisionToDFA[1], cts, null, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simWithParser, atn.decisionToDFA[1], cts, ParserRuleContext.EMPTY, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simWithParser, atn.decisionToDFA[1], cts, new ParserRuleContext(), 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simWithParser, atn.decisionToDFA[1], cts, null, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simWithParser, atn.decisionToDFA[1], cts, ParserRuleContext.EMPTY, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simWithParser, atn.decisionToDFA[1], cts, new ParserRuleContext(), false));
	}

	@Test
	public void testPrecedenceAndStaticLl1AnalyzerDeepBranches() {
		// Build a parser ATN covering PrecedenceLL1Analyzer + StaticLL1Analyzer uncovered branches:
		// - Rule 0: StarLoopEntryState with ActionTransition on enterTarget (noAction == false) + non-direct exitTarget (eStruct == false)
		// - Rule 1: Pure precedence BasicBlockStartState with direct RuleTransition to nullable Rule 2 & dead 0-trans arm & RuleStopState arm
		// - Rule 2: Nullable helper rule
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		r0.isPrecedenceRule = true;
		RuleStartState r1 = new RuleStartState();
		RuleStopState s1 = new RuleStopState();
		r1.stopState = s1;
		r1.isPrecedenceRule = true;
		RuleStartState r2 = new RuleStartState();
		RuleStopState s2 = new RuleStopState();
		r2.stopState = s2;
		addState(atn, r0, 0); addState(atn, s0, 0);
		addState(atn, r1, 1); addState(atn, s1, 1);
		addState(atn, r2, 2); addState(atn, s2, 2);

		// Rule 2: nullable (epsilon to s2 + atom 5).
		BasicState r2Opt = new BasicState();
		addState(atn, r2Opt, 2);
		r2.addTransition(new EpsilonTransition(r2Opt));
		r2.addTransition(new EpsilonTransition(s2));
		r2Opt.addTransition(new AtomTransition(s2, 5));

		// Rule 0: StarLoopEntryState with action on enterTarget + non-direct exitTarget (extra token 6 before s0).
		BasicState r0Atom = new BasicState();
		StarLoopEntryState loop = new StarLoopEntryState();
		loop.precedenceRuleDecision = true;
		BasicState actSt = new BasicState();
		BasicState precSt = new BasicState();
		BasicState tokSt = new BasicState();
		StarLoopbackState lb = new StarLoopbackState();
		LoopEndState le = new LoopEndState();
		le.loopBackState = lb;
		loop.loopBackState = lb;
		BasicState afterExit = new BasicState();
		addState(atn, r0Atom, 0); addState(atn, loop, 0); addState(atn, actSt, 0);
		addState(atn, precSt, 0); addState(atn, tokSt, 0); addState(atn, lb, 0);
		addState(atn, le, 0); addState(atn, afterExit, 0);
		atn.defineDecisionState(loop);

		r0.addTransition(new EpsilonTransition(r0Atom));
		r0Atom.addTransition(new AtomTransition(loop, 1));
		loop.addTransition(new EpsilonTransition(actSt));
		loop.addTransition(new EpsilonTransition(le));
		actSt.addTransition(new ActionTransition(precSt, 0, 0, false));
		precSt.addTransition(new PrecedencePredicateTransition(tokSt, 2));
		tokSt.addTransition(new AtomTransition(lb, 2));
		lb.addTransition(new EpsilonTransition(loop));
		le.addTransition(new EpsilonTransition(afterExit));
		afterExit.addTransition(new AtomTransition(s0, 6));

		// Rule 1: Pure precedence BasicBlockStartState with 4 arms:
		// alt 1: PrecedencePredicate(3) -> direct RuleTransition to nullable r2 -> token 3
		// alt 2: dead 0-transition BasicState (nt == 0 -> L598)
		// alt 3: direct EpsilonTransition to s1 (RuleStopState -> L598)
		// alt 4: PrecedencePredicate(1) -> SetTransition(empty IntervalSet) -> token 4
		BasicBlockStartState pBlk = new BasicBlockStartState();
		BlockEndState pBlkEnd = new BlockEndState();
		pBlk.endState = pBlkEnd;
		BasicState arm1Pred = new BasicState();
		BasicState arm1Call = new BasicState();
		BasicState arm1Fol = new BasicState();
		BasicState arm2Dead = new BasicState();
		BasicState arm4Pred = new BasicState();
		BasicState arm4Set = new BasicState();
		addState(atn, pBlk, 1); addState(atn, pBlkEnd, 1);
		addState(atn, arm1Pred, 1); addState(atn, arm1Call, 1); addState(atn, arm1Fol, 1);
		addState(atn, arm2Dead, 1); addState(atn, arm4Pred, 1); addState(atn, arm4Set, 1);
		atn.defineDecisionState(pBlk);

		r1.addTransition(new EpsilonTransition(pBlk));
		pBlk.addTransition(new EpsilonTransition(arm1Pred));
		pBlk.addTransition(new EpsilonTransition(arm2Dead));
		pBlk.addTransition(new EpsilonTransition(s1));
		pBlk.addTransition(new EpsilonTransition(arm4Pred));
		arm1Pred.addTransition(new PrecedencePredicateTransition(arm1Call, 3));
		arm1Call.addTransition(new RuleTransition(r2, 2, 0, arm1Fol));
		arm1Fol.addTransition(new AtomTransition(pBlkEnd, 3));
		s2.addTransition(new EpsilonTransition(arm1Fol));
		arm4Pred.addTransition(new PrecedencePredicateTransition(arm4Set, 1));
		arm4Set.addTransition(new SetTransition(pBlkEnd, new IntervalSet()));
		pBlkEnd.addTransition(new EpsilonTransition(s1));

		// Also an sll = true nullable decision to hit StaticLL1Analyzer L430.
		BasicBlockStartState sllDec = new BasicBlockStartState();
		sllDec.sll = true;
		addState(atn, sllDec, 2);
		atn.defineDecisionState(sllDec);
		sllDec.addTransition(new EpsilonTransition(s2));
		sllDec.addTransition(new EpsilonTransition(r2Opt));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2 };
		atn.decisionToDFA = new DFA[] { new DFA(loop, 0), new DFA(pBlk, 1), new DFA(sllDec, 2) };
		freezeAll(atn);

		ATNStaticSummary summary = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(summary);
		assertNotNull(summary.sharedPrecedenceTemplates());

		// StaticLL1Analyzer L138 guard checks (invalid maxTok/stride/dense).
		byte[] tiny = new byte[2];
		StaticLL1Analyzer.seed(atn, tiny, 2);
		StaticLL1Analyzer.seed(atn, tiny, 10);
		assertEquals(0, tiny[0]);
		// Out-of-budget check (L79).
		ATN hugeTok = new ATN(ATNType.PARSER, 1 << 20);
		hugeTok.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		hugeTok.ruleToStopState = new RuleStopState[] { new RuleStopState() };
		assertFalse(StaticLL1Analyzer.isWithinBudget(hugeTok));
	}

	@Test
	public void testParserPredicateSupportFastNoViableAltAndMemoBranches() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 0);
		addState(atn, end, 0);
		atn.defineDecisionState(dec);
		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		addState(atn, a1, 0);
		addState(atn, a2, 0);

		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new PredicateTransition(a1, 0, 0, false));
		dec.addTransition(new PredicateTransition(a2, 0, 1, false));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		freezeAll(atn);

		CommonTokenStream cts = new CommonTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(3, "c"))));
		assertEquals(3, cts.LA(1));
		Parser p = new MockSymbolParser(atn, cts, VocabularyImpl.EMPTY_VOCABULARY) {
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				return predIndex == 1;
			}
		};
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		// Build a SimulatorState with duplicate predicates & PrecedencePredicates for alt 1 and alt 2 on outer configs.
		ATNConfigSet cfgs = new ATNConfigSet();
		SemanticContext.Predicate pr0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate pr1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.PrecedencePredicate pp1 = new SemanticContext.PrecedencePredicate(1);
		SemanticContext.PrecedencePredicate pp2 = new SemanticContext.PrecedencePredicate(2);
		ATNConfig c1 = ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL, pr0);
		ATNConfig c1dup = ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false));
		c1dup.setOuterContextDepth(1);
		ATNConfig c2 = ATNConfig.create(s0, 2, PredictionContext.EMPTY_LOCAL, pr1);
		cfgs.add(c1);
		cfgs.add(c1dup);
		cfgs.add(c2);
		DFA dfa = atn.decisionToDFA[0];
		DFAState prevState = new DFAState(dfa, cfgs);
		SimulatorState prev = new SimulatorState(ParserRuleContext.EMPTY, prevState, false, ParserRuleContext.EMPTY);
		int chosen = ParserPredicateSupport.handleNoViableAlt(sim, cts, 0, prev);
		assertEquals(2, chosen);

		// Two distinct PrecedencePredicates on same alt forces absorption fallback (L560 -> L649-651).
		ATNConfigSet cfgs2 = new ATNConfigSet();
		cfgs2.add(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL, pp1));
		ATNConfig c1p2 = ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL, pp2);
		c1p2.setOuterContextDepth(1);
		cfgs2.add(c1p2);
		cfgs2.add(ATNConfig.create(s0, 2, PredictionContext.EMPTY_LOCAL, pr1));
		DFAState prevState2 = new DFAState(dfa, cfgs2);
		SimulatorState prev2 = new SimulatorState(ParserRuleContext.EMPTY, prevState2, false, ParserRuleContext.EMPTY);
		int chosen2 = ParserPredicateSupport.handleNoViableAlt(sim, cts, 0, prev2);
		assertEquals(1, chosen2);

		// High alt (>= 64) hits alt >= 64 false branch on L469 & non-base simulator hits L513.
		ATNConfigSet cfgsHigh = new ATNConfigSet();
		cfgsHigh.add(ATNConfig.create(s0, 65, PredictionContext.EMPTY_LOCAL, pr0));
		cfgsHigh.add(ATNConfig.create(s0, 2, PredictionContext.EMPTY_LOCAL, pr1));
		SimulatorState prevHigh = new SimulatorState(ParserRuleContext.EMPTY, new DFAState(dfa, cfgsHigh), false, ParserRuleContext.EMPTY);
		assertEquals(2, ParserPredicateSupport.handleNoViableAlt(sim, cts, 0, prevHigh));
		ParserATNSimulator subSim = new ParserATNSimulator(p, atn) {};
		assertEquals(2, ParserPredicateSupport.handleNoViableAlt(subSim, cts, 0, prev));

		// PurePredicateMemo capacity overflow (> CAPACITY = 8 -> L198) + crossCache hit (L197) + parent != null (L364).
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		PredicateCseSupport.CrossDecisionPredCache cross = new PredicateCseSupport.CrossDecisionPredCache();
		cross.prepare(PredicateCseSupport.PredicateCseTable.DISABLED, cts, cts.getTokenSource(), null, 0);
		memo.crossCache = cross;
		for (int i = 0; i < 12; i++) {
			SemanticContext.Predicate pi = new SemanticContext.Predicate(0, i, false);
			ParserPredicateSupport.evalWithMemo(p, pi, ParserRuleContext.EMPTY, memo);
		}
		assertFalse(ParserPredicateSupport.evalWithMemo(p, pr0, ParserRuleContext.EMPTY, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(p, pr1, ParserRuleContext.EMPTY, memo));
		ParserATNSimulator.PurePredicateMemo childMemo = new ParserATNSimulator.PurePredicateMemo();
		childMemo.parent = memo;
		childMemo.crossCache = cross;
		assertTrue(ParserPredicateSupport.evalWithMemo(p, pr1, ParserRuleContext.EMPTY, childMemo));
	}
}
