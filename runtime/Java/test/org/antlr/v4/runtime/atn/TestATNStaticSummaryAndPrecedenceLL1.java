/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.precPred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.cfgSet;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for {@link ATNStaticSummary}, bi-directional static LL(1)
 * certificates, static &amp; dynamic precedence LL(1) tables, and
 * {@link ParserATNSimulator#applyPrecedenceFilter}.
 */
public class TestATNStaticSummaryAndPrecedenceLL1 {

	static final int TOK_A = 1, TOK_B = 2, TOK_C = 3, TOK_PLUS = 4, TOK_STAR = 5, TOK_ID = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'+'", "'*'", "'id'" },
		new String[] { null, "A", "B", "C", "PLUS", "STAR", "ID" });

	static ATN finalizeAtn(ATN atn, boolean publishSummary) {
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		if (publishSummary) {
			atn.buildAndPublishStaticSummary();
		}
		return atn;
	}

	static ATN buildBlockAtn(int maxTok, boolean pred1, boolean hasAlt2,
									 boolean alt2Nullable, boolean pred2, boolean afterB) {
		AtnBuilder b = AtnBuilder.parser(maxTok);
		RuleStartState start = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState a1 = b.basic(0);
		eps(start, dec);
		eps(dec, a1);
		if (pred1) {
			BasicState a1After = b.basic(0);
			pred(a1, a1After, 0, 0, false);
			atom(a1After, dec.endState, TOK_A);
		} else {
			atom(a1, dec.endState, TOK_A);
		}
		if (hasAlt2) {
			BasicState a2 = b.basic(0);
			eps(dec, a2);
			if (pred2) {
				pred(a2, dec.endState, 0, 1, false);
			} else if (alt2Nullable) {
				eps(a2, dec.endState);
			} else {
				atom(a2, dec.endState, TOK_B);
			}
		}
		if (afterB) {
			BasicState after = b.basic(0);
			eps(dec.endState, after);
			atom(after, start.stopState, TOK_B);
		} else {
			eps(dec.endState, start.stopState);
		}
		return finalizeAtn(b.buildRaw(), true);
	}

	static ATN buildTwoAltLl1Atn(boolean nullableAlt2) {
		return buildBlockAtn(TOK_ID, false, true, nullableAlt2, false, false);
	}

	static StarLoopEntryState addPrecLoop(AtnBuilder b, RuleStartState r, int primaryTok,
												  boolean defineStarDec, int[][] precOps) {
		int ruleIdx = r.ruleIndex;
		BasicState afterPrim = b.basic(ruleIdx);
		StarLoopEntryState loop = b.starLoop(ruleIdx);
		loop.precedenceRuleDecision = true;
		StarBlockStartState star = (StarBlockStartState) loop.transition(0).target;
		LoopEndState end = (LoopEndState) loop.transition(1).target;
		if (defineStarDec) {
			b.atn.defineDecisionState(star);
		}
		atom(r, afterPrim, primaryTok);
		eps(afterPrim, loop);
		boolean hasSelfCall = false;
		for (int[] op : precOps) {
			ATNState gateSrc = precOps.length > 1 ? b.basic(ruleIdx) : star;
			if (gateSrc != star) {
				eps(star, gateSrc);
			}
			BasicState afterPrec = b.basic(ruleIdx);
			precPred(gateSrc, afterPrec, op[0]);
			if (op[2] > 0) {
				BasicState rhs = b.basic(ruleIdx);
				atom(afterPrec, rhs, op[1]);
				call(rhs, r, op[2], star.endState);
				hasSelfCall = true;
			}
			else {
				atom(afterPrec, star.endState, op[1]);
			}
		}
		eps(end, r.stopState);
		if (hasSelfCall) {
			eps(r.stopState, star.endState);
		}
		return loop;
	}

	static ATN buildPrecStarA(boolean withPrimaryB) {
		AtnBuilder b = AtnBuilder.parser(withPrimaryB ? 3 : TOK_ID);
		RuleStartState start = b.precRule(0);
		StarLoopEntryState entry = b.starLoop(0);
		entry.precedenceRuleDecision = true;
		StarBlockStartState body = (StarBlockStartState) entry.transition(0).target;
		LoopEndState end = (LoopEndState) entry.transition(1).target;
		if (withPrimaryB) {
			BasicState afterB = b.basic(0);
			atom(start, afterB, TOK_B);
			eps(afterB, entry);
			atom(body, body.endState, TOK_A);
			end.addTransition(new EpsilonTransition(start.stopState, 0));
			b.atn.decisionToDFA = null;
			return b.build();
		}
		eps(start, entry);
		atom(body, body.endState, TOK_A);
		eps(end, start.stopState);
		b.atn.decisionToDFA = null;
		b.atn.clearDFA();
		return finalizeAtn(b.buildRaw(), false);
	}

	private static ATN precTableAtn(int stride) {
		ATN atn = new ATN(ATNType.PARSER, 7);
		atn.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, stride, 0);
		return atn;
	}

	/** Preserves {@link Parser#precpred} default flag so {@code _defaultPrecedence()} fast paths run. */
	static Parser newStubParser(final ATN atn, List<Token> tokens, final boolean predValue) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser p = new Parser(stream) {
			@Override @Deprecated public String[] getTokenNames() { return null; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "StaticLl1Test.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return predValue; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		return p;
	}

	static Parser newStubParser(ATN atn, int tok) {
		List<Token> toks = tok == Token.EOF
			? Collections.<Token>emptyList()
			: Collections.<Token>singletonList(new CommonToken(tok, tok == TOK_C ? "c" : "t" + tok));
		return newStubParser(atn, toks, true);
	}

	static List<String> captureErrors(Parser p) {
		final List<String> msgs = new ArrayList<String>();
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> rec, T sym, int l, int c, String m, RecognitionException e) {
				msgs.add(m);
			}
		});
		return msgs;
	}

	static int predict(Parser p, int decision) {
		return p.getInterpreter().adaptivePredict(p.getInputStream(), decision, ParserRuleContext.emptyContext());
	}

	static void assertFastAndAdapt(ATN atn, int tok, int expFastSll, int expAdapt4) {
		Parser p = newStubParser(atn, tok);
		if (expFastSll >= 0) {
			assertEquals(expFastSll, p.getInterpreter().tryFastSll(p.getInputStream(), 0));
		}
		assertEquals(expAdapt4, p.getInterpreter().adaptivePredict(
			p.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
	}

	static NoViableAltException expectNva(Parser p, int decision, boolean use4Arg) {
		try {
			if (use4Arg) {
				p.getInterpreter().adaptivePredict(p.getInputStream(), decision, ParserRuleContext.emptyContext(), false);
			} else {
				predict(p, decision);
			}
			fail("Expected NoViableAltException");
			return null;
		} catch (NoViableAltException ex) {
			return ex;
		}
	}

	static ATN buildCalledRuleAtn(boolean withInnerDec) {
		AtnBuilder b = AtnBuilder.parser(TOK_PLUS);
		RuleStartState s = b.rule(0), r = b.rule(1);
		BasicState aft = b.basic(0), optSkip = b.basic(1), alt1 = b.basic(1);
		BasicBlockStartState optDec = b.block(1);
		call(s, r, 0, aft);
		atom(aft, s.stopState, withInnerDec ? TOK_PLUS : TOK_B);
		eps(r, optDec);
		eps(optDec, withInnerDec ? b.block(1) : alt1);
		eps(optDec, optSkip);
		if (withInnerDec) {
			BasicBlockStartState inner = (BasicBlockStartState) optDec.transition(0).target;
			BasicState alt2 = b.basic(1);
			eps(inner, alt1);
			eps(inner, alt2);
			atom(alt1, inner.endState, TOK_A);
			atom(alt2, inner.endState, TOK_B);
			eps(inner.endState, optDec.endState);
		} else {
			atom(alt1, optDec.endState, TOK_A);
		}
		eps(optSkip, optDec.endState);
		eps(optDec.endState, r.stopState);
		eps(r.stopState, aft);
		return finalizeAtn(b.buildRaw(), true);
	}

	private static int nonzeroPrec(ATN atn) {
		int n = 0;
		if (atn.precedenceLL1 != null) {
			for (ATN.PrecedenceTable table : atn.precedenceLL1) {
				if (table != null) {
					for (byte v : table.data) {
						n += v != 0 ? 1 : 0;
					}
				}
			}
		}
		return n;
	}

	private static String parsePrecTree(ATN atn, boolean opt, PredictionMode mode,
										boolean forceGlobal, boolean alwaysLocal, int... toks) {
		ParserInterpreter parser = ATNTestHelpers.createParser(
			atn, ATNTestHelpers.vocabABC(), Collections.singletonList("e"), toks);
		parser.removeErrorListeners();
		ParserATNSimulator sim = parser.getInterpreter();
		sim.optimize_ll1 = opt;
		sim.force_global_context = forceGlobal;
		sim.always_try_local_context = alwaysLocal;
		sim.setPredictionMode(mode);
		ParserRuleContext ctx = parser.parse(0);
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		return ctx.toStringTree(parser);
	}

	private static String parsePrecSll(ATN atn, boolean opt, int... toks) {
		return parsePrecTree(atn, opt, PredictionMode.SLL, false, true, toks);
	}

	static void addFan(AtnBuilder b, int ruleIndex, ATNState from, ATNState leaf, int count) {
		for (int i = 0; i < count; i++) {
			BasicState fb = b.basic(ruleIndex);
			eps(fb, leaf);
			eps(from, fb);
		}
	}

	static void assertLl1MatchesFullAdaptivePredict(ATN atn, int decision, int[] probeTokens, boolean predValue) {
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		atn.ensureStaticLl1Seeded();
		assertEquals(atn.maxTokenType + 1, atn.ll1Table.stride);
		assertEquals(0, sum.getStaticLl1Alt(decision, Token.EOF));

		for (int tok : probeTokens) {
			List<Token> toks = tok == Token.EOF
				? Collections.<Token>emptyList()
				: Collections.<Token>singletonList(new CommonToken(tok, "t" + tok));
			int[] outcomes = new int[2];
			for (int mode = 0; mode < 2; mode++) {
				Parser p = newStubParser(atn, toks, predValue);
				p.removeErrorListeners();
				p.getInterpreter().optimize_ll1 = (mode == 1);
				p.getInputStream().LA(1);
				try {
					outcomes[mode] = predict(p, decision);
				} catch (NoViableAltException e) {
					outcomes[mode] = -1;
				}
			}
			assertEquals("decision=" + decision + " tok=" + tok, outcomes[0], outcomes[1]);
			if (tok != Token.EOF && sum.getStaticLl1Alt(decision, tok) == ATNStaticSummary.LL1_NO_VIABLE_ALT) {
				assertEquals(-1, outcomes[0]);
			}
		}
	}

	@Test
	public void canonicalBitsetsStaticLl1CertificatesNullableBitsetHelpersAndOverflow() {
		ATN atn = buildTwoAltLl1Atn(false);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertEquals(TOK_ID, sum.getMaxTokenType());
		assertEquals(1, sum.getRuleCount());
		assertEquals(atn.states.size(), sum.getStateCount());
		assertTrue(sum.getWordStride() >= 1);
		for (int[] q : new int[][] { { TOK_A, TOK_A }, { Token.EOF, TOK_ID + 1 }, { 0, -1 }, { TOK_ID + 5, -1 } }) {
			assertEquals(q[1], sum.bitForToken(q[0]));
		}

		DecisionState dec = atn.getDecisionState(0);
		assertTrue(sum.stateAcceptsToken(dec.stateNumber, TOK_A) && sum.stateAcceptsToken(dec.stateNumber, TOK_B));
		assertFalse(sum.stateAcceptsToken(dec.stateNumber, TOK_C) || sum.stateAcceptsToken(-1, TOK_A)
			|| sum.stateAcceptsToken(9999, TOK_A) || sum.stateAcceptsToken(dec.stateNumber, 9999));
		assertFalse(sum.stateReachesEpsilon(dec.stateNumber) || sum.stateReachesEpsilon(-1) || sum.stateReachesEpsilon(9999));
		assertTrue(sum.stateReachesEpsilon(atn.ruleToStopState[0].stateNumber));

		for (int[] q : new int[][] {
				{ 0, TOK_A, 1 }, { 0, TOK_B, 2 }, { 0, TOK_C, ATNStaticSummary.LL1_NO_VIABLE_ALT },
				{ 0, Token.EOF, 0 }, { -1, TOK_A, 0 }, { 99, TOK_A, 0 }, { 0, 9999, 0 } }) {
			assertEquals(q[2], sum.getStaticLl1Alt(q[0], q[1]));
		}

		assertEquals(1, predict(newStubParser(atn, TOK_A), 0));
		assertEquals(2, predict(newStubParser(atn, TOK_B), 0));
		assertEquals(TOK_C, expectNva(newStubParser(atn, TOK_C), 0, false).getOffendingToken().getType());

		assertNull(atn.LL1Table.put(TOK_C, 300));
		assertEquals(Integer.valueOf(300), atn.LL1Table.get(TOK_C));
		assertEquals(300, atn.getLl1Overflow(0, TOK_C));
		atn.clearDFA();
		assertSame(sum, atn.getStaticSummary());
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.getLl1Overflow(0, TOK_C));
		assertEquals(IntervalSet.of(TOK_A, TOK_B), atn.getExpectedTokens(dec.stateNumber, null));
		assertEquals(2, predict(newStubParser(atn, TOK_B), 0));

		// Nullable decision & bitset helpers
		ATN nullAtn = buildTwoAltLl1Atn(true);
		ATNStaticSummary nSum = nullAtn.getStaticSummary();
		DecisionState nDec = nullAtn.getDecisionState(0);
		assertTrue(nSum.stateReachesEpsilon(nDec.stateNumber));
		for (int[] q : new int[][] { { TOK_A, 1 }, { TOK_C, 0 }, { Token.EOF, 0 } }) {
			assertEquals(q[1], nSum.getStaticLl1Alt(0, q[0]));
		}

		long[] bits = new long[nSum.getWordStride()];
		assertFalse(nSum.hasAnyBit(bits));
		assertTrue(nSum.orStateNextInto(nDec.stateNumber, bits));
		assertFalse(nSum.orStateNextInto(-1, bits) || nSum.orStateNextInto(nDec.stateNumber, new long[0]));
		assertTrue(nSum.hasAnyBit(bits) && nSum.testBit(bits, TOK_A) && !nSum.testBit(bits, TOK_C));
		nSum.setBit(bits, TOK_C);
		nSum.setBit(bits, 9999);
		assertTrue(nSum.testBit(bits, TOK_C) && !nSum.testBit(bits, 9999));
		assertEquals(1, nSum.ruleFirstSize(0));
		assertEquals(0, nSum.ruleFirstSize(-1) + nSum.ruleFirstSize(99));
		assertTrue(nSum.isRuleFirstSubsetOf(0, bits));
		assertFalse(nSum.isRuleFirstSubsetOf(-1, bits) || nSum.isRuleFirstSubsetOf(0, new long[0]));
		nSum.clearRuleFirstFrom(0, bits);
		assertTrue(!nSum.testBit(bits, TOK_A) && nSum.testBit(bits, TOK_C));
		nSum.clearRuleFirstFrom(-1, bits);
		nSum.clearRuleFirstFrom(0, new long[0]);
	}

	@Test
	public void staticPrecedenceLl1SeedingDirectTableApiAndRuntimeAgreement() throws Exception {
		// 1. Recursive expr rule + disjoint-FOLLOW rule u called by c
		AtnBuilder b = AtnBuilder.parser(TOK_ID);
		RuleStartState eStart = b.precRule(0), uStart = b.precRule(1), cStart = b.rule(2);
		StarLoopEntryState eLoop = addPrecLoop(b, eStart, TOK_ID, true, new int[][] { { 2, TOK_PLUS, 3 }, { 3, TOK_STAR, 4 } });
		StarLoopEntryState uLoop = addPrecLoop(b, uStart, TOK_ID, true, new int[][] { { 2, TOK_A, 0 } });
		BasicState cAfter = b.basic(2);
		call(cStart, uStart, 0, cAfter);
		atom(cAfter, cStart.stopState, TOK_B);
		eps(uStart.stopState, cAfter);

		b.atn.decisionToDFA = null;
		b.atn.clearDFA();
		ATN atn = finalizeAtn(b.buildRaw(), true);
		ATNStaticSummary sum = atn.getStaticSummary();
		for (int[] row : new int[][] {
			{ eLoop.decision, 2, TOK_PLUS, 1 }, { eLoop.decision, 3, TOK_PLUS, 2 },
			{ eLoop.decision, 3, TOK_STAR, 1 }, { eLoop.decision, 4, TOK_STAR, 2 },
			{ uLoop.decision, 0, TOK_A, 1 }, { uLoop.decision, 2, TOK_A, 1 },
			{ uLoop.decision, 3, TOK_A, 2 }, { uLoop.decision, 0, TOK_B, 2 }, { uLoop.decision, 3, TOK_B, 2 },
			{ -1, 0, TOK_PLUS, 0 }, { eLoop.decision, -1, TOK_PLUS, 0 },
			{ eLoop.decision, 999, TOK_PLUS, 0 }, { eLoop.decision, 1, 9999, 0 }
		}) {
			assertEquals(row[3], sum.getStaticPrecedenceLl1Alt(row[0], row[1], row[2]));
		}

		BasicState extra = new BasicState();
		atn.addState(extra);
		assertNull(atn.staticSummary);
		assertNotNull(atn.getStaticSummary());
		atn.removeState(extra);
		assertNull(atn.staticSummary);
		assertNotNull(atn.getStaticSummary());
		assertNull(new ATN(ATNType.LEXER, 10).getStaticSummary());

		// 2. Direct PrecedenceLL1 table API: stores, misses, growth, stride change, rejection, clearDFA, concurrency
		ATN t = precTableAtn(4);
		for (int[] bad : new int[][] { { 0, 1, 2, 0 }, { 0, 1, 2, -1 }, { 0, 1, 2, ATN.MAX_LL1_DENSE_ALT + 1 },
				{ -1, 1, 2, 4 }, { 0, -1, 2, 4 }, { 0, ATN.MAX_PRECEDENCE_LL1 + 1, 2, 4 }, { 0, 1, -1, 4 }, { 0, 1, 4, 4 } }) {
			t.cachePrecedenceAlt(bad[0], bad[1], bad[2], bad[3]);
		}
		assertEquals(0, nonzeroPrec(t));
		for (int[] ins : new int[][] { { 0, 1, 2, 3 }, { 0, 1, 3, ATN.MAX_LL1_DENSE_ALT },
				{ 0, 1, 4, ATN.LL1_NO_VIABLE_ALT }, { 0, ATN.MAX_PRECEDENCE_LL1, 3, 6 }, { 0, ATN.MAX_PRECEDENCE_LL1, 3, 9 } }) {
			t.cachePrecedenceAlt(ins[0], ins[1], ins[2], ins[3]);
		}
		for (int[] q : new int[][] {
				{ 0, 1, 2, 3 }, { 0, 1, 3, ATN.MAX_LL1_DENSE_ALT }, { 0, ATN.MAX_PRECEDENCE_LL1, 3, 6 },
				{ 0, 1, 4, 0 }, { 0, 1, 1, 0 }, { 0, 2, 2, 0 }, { 1, 1, 2, 0 },
				{ -1, 1, 2, 0 }, { 0, -1, 2, 0 }, { 0, ATN.MAX_PRECEDENCE_LL1 + 1, 2, 0 }, { 0, 1, -1, 0 } }) {
			assertEquals(q[3], t.cachedPrecedenceAlt(q[0], q[1], q[2]));
		}
		assertEquals(3, nonzeroPrec(t));

		t.cachePrecedenceAlt(3, 0, 1, 4);
		assertEquals(4, t.cachedPrecedenceAlt(3, 0, 1));
		assertEquals(0, t.cachedPrecedenceAlt(2, 0, 1));
		t.decisionToDFA = null;
		t.cachePrecedenceAlt(5, 1, 1, 8);
		assertEquals(8, t.cachedPrecedenceAlt(5, 1, 1));
		t.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 0, 0);
		t.cachePrecedenceAlt(0, 0, 0, 2);
		t.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 4097, 0);
		t.cachePrecedenceAlt(1, 0, 0, 2);
		assertEquals(0, t.cachedPrecedenceAlt(1, 0, 0));

		t.precedenceLL1 = new ATN.PrecedenceTable[] { null, new ATN.PrecedenceTable(new byte[0], 0, 0) };
		assertEquals(0, t.cachedPrecedenceAlt(0, 0, 0) + t.cachedPrecedenceAlt(1, 0, 0));
		t.clearDFA();
		assertEquals(0, nonzeroPrec(t));
		t.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 4, 0);
		t.cachePrecedenceAlt(0, 1, 2, 3);
		t.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 5, 0);
		t.cachePrecedenceAlt(0, 1, 2, 4);
		assertEquals(4, t.cachedPrecedenceAlt(0, 1, 2));
		assertEquals(0, t.cachedPrecedenceAlt(0, 1, 4));

		final ATN conc = precTableAtn(4);
		final AtomicInteger failures = new AtomicInteger();
		final java.util.concurrent.atomic.AtomicReference<Throwable> workerErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread[] threads = new Thread[4];
		for (int i = 0; i < threads.length; i++) {
			threads[i] = new Thread(() -> {
				try {
					for (int n = 0; n < 1000; n++) {
						conc.cachePrecedenceAlt(0, 3, 1, 7);
						if (conc.cachedPrecedenceAlt(0, 3, 1) != 7) {
							failures.incrementAndGet();
						}
					}
				}
				catch (Throwable err) {
					workerErr.compareAndSet(null, err);
				}
			});
			threads[i].start();
		}
		for (Thread th : threads) {
			th.join(10_000L);
			assertFalse(th.isAlive());
		}
		assertNull(workerErr.get());
		assertEquals(0, failures.get());
		assertEquals(7, conc.cachedPrecedenceAlt(0, 3, 1));

		// 3. Runtime precedence parse agreement, clearDFA re-warm, and full-context isolation
		for (int[] toks : new int[][] { { 2 }, { 2, 1 }, { 2, 1, 1 } }) {
			ATN cached = buildPrecStarA(true);
			String expected = parsePrecSll(buildPrecStarA(true), false, toks);
			assertEquals(expected, parsePrecSll(cached, true, toks));
			assertEquals(expected, parsePrecSll(cached, true, toks));
			cached.clearDFA();
			assertEquals(0, nonzeroPrec(cached));
			assertEquals(expected, parsePrecSll(cached, true, toks));
			if (toks.length == 2) {
				assertTrue(nonzeroPrec(cached) > 0);
				assertEquals(
					parsePrecTree(buildPrecStarA(true), false, PredictionMode.LL, true, true, toks),
					parsePrecTree(cached, true, PredictionMode.LL, true, true, toks));
				assertEquals(
					parsePrecTree(buildPrecStarA(true), false, PredictionMode.LL, false, false, toks),
					parsePrecTree(cached, true, PredictionMode.LL, false, false, toks));
			}
		}
	}

	@Test
	public void precedenceLl1AnalyzerBudgetZeroAltsBadCalleeNullTargetAndLoopbackEdges() throws Exception {
		// 1. Pure-prec block with bad callee (<0, >=nRules), nullable callee with followState==null,
		//    EpsilonTransition with target==null, colliding non-epsilon alt (L412 false),
		//    and predicate-blocked alt so buildPurePrecedenceBlockTable returns null (L324 false)!
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		RuleStartState rNull = b.rule(1); // nullable rule with predicate so reachesPred[1]==true
		BasicState pNode = b.basic(1);
		eps(rNull, pNode);
		pred(pNode, rNull.stopState, 0, 0, false);

		RuleStartState rPredNonNull = b.rule(2); // non-nullable rule with predicate (hits L729 !nullOver[callee])
		BasicState pNode2 = b.basic(2);
		BasicState aNode2 = b.basic(2);
		eps(rPredNonNull, pNode2);
		pred(pNode2, aNode2, 0, 1, false);
		atom(aNode2, rPredNonNull.stopState, 3);

		// Decision 0: pure-prec block where all alts collide or have bad callees / null target
		BasicBlockStartState dec0 = b.block(0);
		eps(r0, dec0);
		BasicState pAlt = b.basic(0);
		eps(dec0, pAlt);
		BasicState pAltEnd = b.basic(0);
		precPred(pAlt, pAltEnd, 2);
		atom(pAltEnd, dec0.endState, 1);
		dec0.addTransition(new RuleTransition(rNull, -1, 0, dec0.endState)); // callee < 0 (L339, L471)
		dec0.addTransition(new RuleTransition(rNull, 99, 0, dec0.endState)); // callee >= nRules (L339, L471)
		dec0.addTransition(new RuleTransition(rNull, 1, 0, null)); // nullOver & nullUnder, followState == null (L344, L473)
		dec0.addTransition(new RuleTransition(rPredNonNull, 2, 0, dec0.endState)); // L729 reachesPred && !nullOver
		EpsilonTransition nullEps = new EpsilonTransition(dec0.endState);
		ReflectTestSupport.setField(nullEps, "target", null);
		dec0.transitions.add(nullEps); // tr.target == null (L479)
		dec0.transitions.add(new AtomTransition(dec0.endState, 1)); // collides with pAlt on token 1 -> L412 false without stderr noise!
		eps(dec0.endState, r0.stopState);

		// Decision 1: 0-alt decision (L197 nAlts <= 0)
		BasicBlockStartState zeroAlt = b.block(0);
		// Decision 2: decision with > MAX_LL1_DENSE_ALT transitions (L197)
		BasicBlockStartState hugeAlt = b.block(0);
		for (int i = 0; i < ATN.MAX_LL1_DENSE_ALT + 2; i++) {
			atom(hugeAlt, hugeAlt.endState, 1);
		}
		// Decision 3: star-loop precedence with ruleStop == null (L257) and dead-end / RuleStop loopback (L598)
		StarLoopEntryState star = new StarLoopEntryState();
		star.ruleIndex = 0;
		star.precedenceRuleDecision = true;
		b.atn.addState(star);
		b.atn.defineDecisionState(star);
		BasicState enter = b.basic(0);
		LoopEndState exit = new LoopEndState(); exit.ruleIndex = 0; b.atn.addState(exit);
		eps(star, enter);
		eps(star, exit);
		BasicState afterPrec = b.basic(0);
		precPred(enter, afterPrec, 1);
		atom(afterPrec, r0.stopState, 2);
		eps(exit, r0.stopState);
		// Loopback from r0.stopState through dead-end state (nt == 0) and RuleStopState -> L598!
		BasicState deadEnd = b.basic(0);
		eps(r0.stopState, deadEnd);
		eps(r0.stopState, rNull.stopState);

		ATN atn = b.build();
		ATNStaticSummary sum = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(sum);

		// Pre-populated ll1Template slot != 0 && != 0xFD (L558) + EOF bit in seededTokens (L556)
		// + pushAux invalid stateNumber (L892) + blockedRoots out-of-range / duplicate (L756)
		StaticLL1Analyzer an = StaticLL1Analyzer.createForSummary(sum);
		PrecedenceLL1Analyzer pa = new PrecedenceLL1Analyzer(
			an, sum.ruleFirstOver, sum.nullableRules, sum.ruleFirstOver, sum.nullableRules,
			sum.ruleFollowOver, sum.ruleFollowOver, new boolean[sum.ruleCount], new boolean[sum.ruleCount]);
		byte[] ll1Tpl = new byte[sum.ll1Stride * atn.decisionToState.size()];
		ll1Tpl[2] = 7; // non-zero, non-0xFD -> L558 false!
		long[] seeded = (long[]) ReflectTestSupport.getField(pa, "seededTokens");
		seeded[0] = (1L << 2) | (1L << (sum.maxTokenType + 1)); // includes EOF bit > maxTok -> L556!
		invoke(pa, "markLl1TemplatePrecedenceSlots", new Class<?>[] { byte[].class, int.class, int.class },
			ll1Tpl, 0, sum.ll1Stride);
		assertEquals(7, ll1Tpl[2]);

		// pushAux with target.stateNumber < 0 and >= states.length (L892)
		BasicState badNeg = new BasicState(); badNeg.stateNumber = -1;
		BasicState badHi = new BasicState(); badHi.stateNumber = 99999;
		assertEquals(0, ((Integer) invoke(pa, "pushAux", new Class<?>[] { ATNState.class, int.class, int.class },
			badNeg, 1, 0)).intValue());
		assertEquals(0, ((Integer) invoke(pa, "pushAux", new Class<?>[] { ATNState.class, int.class, int.class },
			badHi, 1, 0)).intValue());

		// L257 ruleStop == null on buildStarLoopPrecedenceTable
		invoke(pa, "buildStarLoopPrecedenceTable",
			new Class<?>[] { DecisionState.class, RuleStopState.class, int.class, int.class, int.class, int.class, long.class, boolean.class },
			star, null, 0, 4, sum.ll1Stride, 1, 2L, false);

		// L183 budget cap: maxTok = 30000 with enough precedence decisions to exceed MAX_TOTAL_STATIC_PRECEDENCE_BYTES (2 MiB)
		AtnBuilder bigB = AtnBuilder.parser(30000);
		RuleStartState br0 = bigB.rule(0);
		for (int d = 0; d < 12; d++) {
			StarLoopEntryState sl = new StarLoopEntryState();
			sl.ruleIndex = 0;
			sl.precedenceRuleDecision = true;
			bigB.atn.addState(sl);
			bigB.atn.defineDecisionState(sl);
			BasicState en = bigB.basic(0);
			BasicState ap = bigB.basic(0);
			LoopEndState ex = new LoopEndState(); ex.ruleIndex = 0; bigB.atn.addState(ex);
			eps(br0, sl);
			eps(sl, en);
			eps(sl, ex);
			precPred(en, ap, 10);
			atom(ap, br0.stopState, 1);
			eps(ex, br0.stopState);
		}
		ATN bigAtn = bigB.build();
		ATNStaticSummary bigSum = StaticLL1Analyzer.buildSummary(bigAtn);
		assertNotNull(bigSum);
	}
}
