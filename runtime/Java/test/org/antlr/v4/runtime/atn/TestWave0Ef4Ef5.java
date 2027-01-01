/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.UnbufferedCharStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for Wave 0 runtime optimizations:
 * {@code EF4} (early {@link DFAState#ACCEPT_TERMINAL} break in
 * {@link LexerATNSimulator#execATN}) and {@code EF5} (zero-allocation
 * single-pass predicated fallback in {@link ParserATNSimulator#handleNoViableAlt}).
 */
public class TestWave0Ef4Ef5 {

	private static ATN buildTerminalPlusAndIdLexerAtn() {
		AtnBuilder b = AtnBuilder.lexer();
		TokensStartState mode0 = b.mode("DEFAULT_MODE");
		// Rule 0 (type 1): '+' -> terminal accept state with zero outgoing edges
		RuleStartState rPlus = b.lexerRule(0, 1);
		eps(mode0, rPlus);
		BasicState plusMid = b.basic(0);
		atom(rPlus, plusMid, '+');
		eps(plusMid, rPlus.stopState);

		// Rule 1 (type 2): 'a'+ -> non-terminal self-looping accept state
		RuleStartState rA = b.lexerRule(1, 2);
		eps(mode0, rA);
		BasicState aLoop = b.basic(1);
		atom(rA, aLoop, 'a');
		atom(aLoop, aLoop, 'a');
		eps(aLoop, rA.stopState);
		return b.build();
	}

	private static final class CountingCharStream implements CharStream {
		private final CharStream delegate;
		int laCalls;

		CountingCharStream(CharStream delegate) {
			this.delegate = delegate;
		}

		@Override public String getText(Interval interval) { return delegate.getText(interval); }
		@Override public void consume() { delegate.consume(); }
		@Override public int LA(int i) {
			laCalls++;
			return delegate.LA(i);
		}
		@Override public int mark() { return delegate.mark(); }
		@Override public void release(int marker) { delegate.release(marker); }
		@Override public int index() { return delegate.index(); }
		@Override public void seek(int index) { delegate.seek(index); }
		@Override public int size() { return delegate.size(); }
		@Override public String getSourceName() { return delegate.getSourceName(); }
	}

	@Test
	public void ef4ExecAtnBreaksImmediatelyOnAcceptTerminalAndPreservesSubclassHooks() {
		ATN atn = buildTerminalPlusAndIdLexerAtn();
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		// Wrap CharStream so it is not a CodePointCharStream -> exercises generic execATN
		CountingCharStream cs = new CountingCharStream(CharStreams.fromString("+x"));
		assertEquals(1, sim.match(cs, Lexer.DEFAULT_MODE));
		// Only 1 LA(1) for '+' — must NOT read trailing 'x' after ACCEPT_TERMINAL
		assertEquals(1, cs.laCalls);
		assertEquals(1, cs.index());

		DFA dfa = sim.getDFA(Lexer.DEFAULT_MODE);
		DFAState s0 = dfa.s0.get();
		assertNotNull(s0);
		DFAState plusState = s0.getLexerTarget('+');
		assertNotNull(plusState);
		assertEquals(DFAState.ACCEPT_TERMINAL, plusState.getAcceptKind());
		assertTrue("Terminal state must have zero ERROR edges added", plusState.isEdgesEmpty());

		// Also verify UnbufferedCharStream stops without pulling next char
		UnbufferedCharStream ucs = new UnbufferedCharStream(new StringReader("+a"));
		assertEquals(1, sim.match(ucs, Lexer.DEFAULT_MODE));
		assertEquals(1, ucs.index());
		assertEquals(2, sim.match(ucs, Lexer.DEFAULT_MODE));

		// Demoting ACCEPT_TERMINAL via setTarget resumes normal lookahead scanning
		DFAState extra = new DFAState(dfa, new ATNConfigSet().clone(true));
		plusState.setTarget('x', extra);
		assertEquals(DFAState.ACCEPT_CONTINUE, plusState.getAcceptKind());
		CountingCharStream csDemoted = new CountingCharStream(CharStreams.fromString("+x"));
		assertEquals(1, sim.match(csDemoted, Lexer.DEFAULT_MODE));
		assertTrue("Demoted terminal must inspect trailing char", csDemoted.laCalls >= 2);

		// Subclass overriding getExistingTargetState sets useFastExec = false and keeps legacy loop
		ATN subAtn = buildTerminalPlusAndIdLexerAtn();
		final AtomicInteger hookCalls = new AtomicInteger();
		LexerATNSimulator customSim = new LexerATNSimulator(subAtn) {
			@Override
			protected DFAState getExistingTargetState(DFAState s, int t) {
				hookCalls.incrementAndGet();
				return super.getExistingTargetState(s, t);
			}
		};
		CountingCharStream subCs = new CountingCharStream(CharStreams.fromString("+x"));
		assertEquals(1, customSim.match(subCs, Lexer.DEFAULT_MODE));
		assertTrue("Hook-overriding subclass must not early-break before reading trailing char", subCs.laCalls >= 2);
		assertTrue("Overridden getExistingTargetState must be invoked on trailing char", hookCalls.get() >= 2);
	}

	@Test
	public void ef4ExecAtnExecutesLexerActionOnAcceptTerminal() {
		AtnBuilder b = AtnBuilder.lexer().lexerActions(LexerSkipAction.INSTANCE);
		TokensStartState mode0 = b.mode("DEFAULT_MODE");
		RuleStartState r = b.lexerRule(0, 5);
		eps(mode0, r);
		BasicState mid = b.basic(0);
		atom(r, mid, ';');
		mid.addTransition(new ActionTransition(r.stopState, 0, 0, false));
		ATN atn = b.build();

		LexerATNSimulator sim = new LexerATNSimulator(atn);
		CountingCharStream cs = new CountingCharStream(CharStreams.fromString(";x"));
		assertEquals(5, sim.match(cs, Lexer.DEFAULT_MODE));
		assertEquals(1, cs.laCalls);
		assertEquals(1, cs.index());
	}

	private static final class RecordingParser extends Parser {
		final List<Integer> evaluatedPreds = new ArrayList<Integer>();
		final List<Integer> observedStreamIndices = new ArrayList<Integer>();
		final List<Integer> evaluatedPrecs = new ArrayList<Integer>();
		int truePredIndex = -1;
		int throwOnPredIndex = -1;
		int minPassingPrec = Integer.MAX_VALUE;

		RecordingParser(TokenStream input) {
			super(input);
		}

		@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r" }; }
		@Override public String getGrammarFileName() { return "Recording.g4"; }
		@Override public ATN getATN() { return new ATN(ATNType.PARSER, 10); }

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			evaluatedPreds.add(predIndex);
			observedStreamIndices.add(getInputStream().index());
			if (predIndex == throwOnPredIndex) {
				throw new IllegalStateException("boom-" + predIndex);
			}
			return predIndex == truePredIndex;
		}

		@Override
		public boolean precpred(RuleContext localctx, int precedence) {
			evaluatedPrecs.add(precedence);
			return precedence >= minPassingPrec;
		}
	}

	private static CommonTokenStream threeTokenStream() {
		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	private static SimulatorState stateOf(ATNConfig... cfgs) {
		ATNConfigSet set = new ATNConfigSet();
		for (ATNConfig c : cfgs) {
			set.add(c);
		}
		EmptyEdgeMap<DFAState> empty = new EmptyEdgeMap<DFAState>(0, 10);
		DFAState dfaState = new DFAState(empty, empty, set);
		return new SimulatorState(ParserRuleContext.EMPTY, dfaState, false, ParserRuleContext.EMPTY);
	}

	private static ATNConfig outerCfg(ATNState state, int alt, SemanticContext sc) {
		ATNConfig c = ATNConfig.create(state, alt, EMPTY_LOCAL, sc);
		c.setOuterContextDepth(1);
		return c;
	}

	@Test
	public void ef5ZeroAllocFastPathAndAllSoundnessFallbacks() {
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStopState stop = new RuleStopState();
		stop.stateNumber = 1;
		stop.ruleIndex = 0;
		BasicState basic = new BasicState();
		basic.stateNumber = 2;
		basic.ruleIndex = 0;

		CommonTokenStream cts = threeTokenStream();
		cts.seek(2); // stopIndex = 2, startIndex = 0
		RecordingParser parser = new RecordingParser(cts);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);

		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext p3 = new SemanticContext.Predicate(0, 3, false);

		// 1. minUnpredicatedOuterAlt == minAlt -> 0 pred evals, stream index unchanged
		SimulatorState sUnpredMin = stateOf(
			outerCfg(stop, 1, SemanticContext.NONE),
			outerCfg(basic, 2, p2)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sUnpredMin));
		assertTrue(parser.evaluatedPreds.isEmpty());
		assertEquals(2, cts.index());

		// 2. Ascending short-circuit, dedup identical pred on alt 1, seek(0) & restore(2)
		parser.truePredIndex = 2;
		SimulatorState sShortCircuit = stateOf(
			outerCfg(stop, 1, p1),
			outerCfg(basic, 1, new SemanticContext.Predicate(0, 1, false)), // duplicate on alt 1
			outerCfg(stop, 2, p2),
			outerCfg(basic, 3, p3)
		);
		assertEquals(2, sim.handleNoViableAlt(cts, 0, sShortCircuit));
		assertEquals(Arrays.asList(1, 2), parser.evaluatedPreds);
		assertEquals(Arrays.asList(0, 0), parser.observedStreamIndices);
		assertEquals(2, cts.index());

		// 3. Fallback to minUnpredicatedOuterAlt (alt 2) when alt 1 fails; alt 3 never evaluated
		parser.evaluatedPreds.clear();
		parser.observedStreamIndices.clear();
		parser.truePredIndex = 3;
		SimulatorState sFallbackUnpred = stateOf(
			outerCfg(stop, 1, p1),
			outerCfg(stop, 2, SemanticContext.NONE),
			outerCfg(basic, 3, p3)
		);
		assertEquals(2, sim.handleNoViableAlt(cts, 0, sFallbackUnpred));
		assertEquals(Collections.singletonList(1), parser.evaluatedPreds);
		assertEquals(2, cts.index());

		// 4. All predicates false with no unpredicated outer alt -> returns minAlt (1)
		parser.evaluatedPreds.clear();
		parser.truePredIndex = -1;
		SimulatorState sAllFalse = stateOf(
			outerCfg(stop, 1, p1),
			outerCfg(stop, 2, p2)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sAllFalse));
		assertEquals(Arrays.asList(1, 2), parser.evaluatedPreds);
		assertEquals(2, cts.index());

		// 5. Exception during sempred still restores stopIndex (2)
		parser.evaluatedPreds.clear();
		parser.throwOnPredIndex = 1;
		try {
			sim.handleNoViableAlt(cts, 0, sAllFalse);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException ex) {
			assertEquals("boom-1", ex.getMessage());
		}
		assertEquals(2, cts.index());
		parser.throwOnPredIndex = -1;

		// 6. Bit-63 boundary: alt 62 predicated false, alt 63 unpredicated -> returns 63 (no mod-64 wrap!)
		parser.evaluatedPreds.clear();
		SimulatorState sAlt63 = stateOf(
			outerCfg(stop, 62, p1),
			outerCfg(stop, 63, SemanticContext.NONE)
		);
		assertEquals(63, sim.handleNoViableAlt(cts, 0, sAlt63));
		assertEquals(Collections.singletonList(1), parser.evaluatedPreds);

		// 7. Operator absorption parity: alt 1 has P1 and AND(P1, P2) -> falls back to slow path
		// SemanticContext.or(P1, AND(P1, P2)) absorbs to P1 so P2 must NOT be evaluated when P1 is false
		parser.evaluatedPreds.clear();
		parser.truePredIndex = 1;
		SemanticContext p1AndP2 = SemanticContext.and(p1, p2);
		SimulatorState sAbsorption = stateOf(
			outerCfg(stop, 1, p1AndP2),
			outerCfg(basic, 1, p1),
			outerCfg(stop, 2, p3)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sAbsorption));
		assertEquals(Collections.singletonList(1), parser.evaluatedPreds);

		// 8. Multiple distinct PrecedencePredicates on same alt -> falls back to slow path (or folds to max prec 5)
		parser.evaluatedPrecs.clear();
		parser.minPassingPrec = 5;
		SimulatorState sMultiPrec = stateOf(
			outerCfg(stop, 1, new SemanticContext.PrecedencePredicate(3)),
			outerCfg(basic, 1, new SemanticContext.PrecedencePredicate(5)),
			outerCfg(stop, 2, p2)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sMultiPrec));
		assertEquals(Collections.singletonList(5), parser.evaluatedPrecs);

		// 9. Single Operator stays on fast path
		parser.evaluatedPreds.clear();
		parser.truePredIndex = 2;
		SimulatorState sSingleOp = stateOf(
			outerCfg(stop, 1, SemanticContext.or(p1, p2)),
			outerCfg(stop, 2, p3)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sSingleOp));

		// 10. minAlt == 0 with unpredicated alt 0 + true alt 1 must fall back to slow path -> returns 1
		parser.evaluatedPreds.clear();
		parser.truePredIndex = 1;
		SimulatorState sAltZero = stateOf(
			outerCfg(stop, 0, SemanticContext.NONE),
			outerCfg(stop, 1, p1)
		);
		assertEquals(1, sim.handleNoViableAlt(cts, 0, sAltZero));

		// 11. maxAlt >= 64 triggers slow path cleanly
		parser.evaluatedPreds.clear();
		parser.truePredIndex = 2;
		SimulatorState sHighAlt = stateOf(
			outerCfg(stop, 1, p1),
			outerCfg(stop, 70, p2)
		);
		assertEquals(70, sim.handleNoViableAlt(cts, 0, sHighAlt));

		// 12. Non-base ParserATNSimulator subclass override is respected
		final AtomicInteger customEval = new AtomicInteger();
		ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected BitSet evalSemanticContext(DFAState.PredPrediction[] predPredictions,
												 ParserRuleContext outerContext,
												 boolean complete) {
				customEval.incrementAndGet();
				return super.evalSemanticContext(predPredictions, outerContext, complete);
			}
		};
		assertEquals(1, subSim.handleNoViableAlt(cts, 0, sUnpredMin));
		assertEquals(1, customEval.get());

		// 13. No outer configs -> throws NoViableAltException
		SimulatorState sNoOuter = new SimulatorState(ParserRuleContext.EMPTY, null, false, ParserRuleContext.EMPTY);
		try {
			sim.handleNoViableAlt(cts, 0, sNoOuter);
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException expected) {
			assertSame(cts, expected.getInputStream());
		}
	}
}
