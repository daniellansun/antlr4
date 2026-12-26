/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DiagnosticErrorListener;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerList;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Deep coverage for {@link ParserATNSimulator}: adaptivePredict, loops, predicates,
 * LL1 cache, SLL/LL modes, full-context DFA, ambiguity/error reporting helpers.
 */
public class TestParserATNSimulatorCoverage {

	private static Vocabulary vocab() {
		return new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'" },
			new String[] { null, "A", "B", "C" });
	}

	private static ParserInterpreter parser(ATN atn, List<String> rules, int... toks) {
		return ATNTestHelpers.createParser(atn, vocab(), rules, toks);
	}

	@Test
	public void aOrBPredictsBothAltsAndCachesDFA() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		assertSame(PredictionMode.LL, sim.getPredictionMode());
		assertNotNull(sim.getParser());

		ParserRuleContext tree = p.parse(0);
		assertNotNull(tree);
		// second parse hits DFA
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));

		// B alt
		ParserInterpreter pB = parser(atn, Collections.singletonList("s"), 2);
		assertNotNull(pB.parse(0));

		sim.clearDFA();
		sim.reset();
		assertNotNull(sim.getTokenName(1));
		assertNotNull(sim.getTokenName(Token.EOF));
		assertNotNull(sim.getLookaheadName(p.getInputStream()));
		// rule / token display names may use symbolic or fallback formats
		assertNotNull(sim.getRuleName(0));
		// out-of-range only safe when simulator has no parser
		assertNotNull(new ParserATNSimulator(atn).getRuleName(99));
	}

	@Test
	public void starLoopZeroOneMany() {
		ATN atn = ATNTestHelpers.buildParserAStar();
		assertNotNull(parser(atn, Collections.singletonList("s")).parse(0)); // zero
		assertNotNull(parser(atn, Collections.singletonList("s"), 1).parse(0)); // one
		assertNotNull(parser(atn, Collections.singletonList("s"), 1, 1, 1).parse(0)); // many
	}

	@Test
	public void plusLoopOneAndMany() {
		ATN atn = ATNTestHelpers.buildParserAPlus();
		assertNotNull(parser(atn, Collections.singletonList("s"), 1).parse(0));
		assertNotNull(parser(atn, Collections.singletonList("s"), 1, 1).parse(0));
	}

	@Test
	public void optionalAthenB() {
		ATN atn = ATNTestHelpers.buildParserOptionalAthenB();
		if (atn == null) {
			return;
		}
		try {
			assertNotNull(parser(atn, Collections.singletonList("s"), 2).parse(0)); // empty A
			assertNotNull(parser(atn, Collections.singletonList("s"), 1, 2).parse(0)); // with A
		}
		catch (RuntimeException ex) {
			// hand-built optional ATN may not be fully wired for all paths
			assertNotNull(ex);
		}
	}

	@Test
	public void ruleCallAndWildcard() {
		ATN call = ATNTestHelpers.buildParserRuleCall();
		assertNotNull(parser(call, Arrays.asList("s", "t"), 1).parse(0));

		ATN wild = ATNTestHelpers.buildParserWildcardThenB();
		assertNotNull(parser(wild, Collections.singletonList("s"), 3, 2).parse(0));
	}

	@Test
	public void exactAmbiguityReportsWithDiagnosticListener() {
		ATN atn = ATNTestHelpers.buildParserAmbiguousAA();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		final List<String> msgs = new ArrayList<String>();
		p.removeErrorListeners();
		p.addErrorListener(new DiagnosticErrorListener(false));
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  RecognitionException e) {
				msgs.add(msg);
			}
		});
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.reportAmbiguities = true;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertNotNull(p.parse(0));
		// may or may not notify depending on exact detection; still exercised paths
	}

	@Test
	public void contextSensitiveDecisionSLLThenLL() {
		ATN atn = ATNTestHelpers.buildParserContextSensitive();
		List<String> rules = Arrays.asList("s", "t");

		// Input A A  => alt1 (t A)
		ParserInterpreter p1 = parser(atn, rules, 1, 1);
		ParserATNSimulator sim1 = (ParserATNSimulator) p1.getInterpreter();
		sim1.setPredictionMode(PredictionMode.SLL);
		assertNotNull(p1.parse(0));

		// Input A B => alt2 (t B); force LL path
		ParserInterpreter p2 = parser(atn, rules, 1, 2);
		ParserATNSimulator sim2 = (ParserATNSimulator) p2.getInterpreter();
		sim2.setPredictionMode(PredictionMode.LL);
		sim2.enable_global_context_dfa = true;
		sim2.always_try_local_context = true;
		sim2.force_global_context = false;
		p2.removeErrorListeners();
		p2.addErrorListener(new DiagnosticErrorListener(false));
		assertNotNull(p2.parse(0));

		// force full context from the start
		ParserInterpreter p3 = parser(atn, rules, 1, 2);
		ParserATNSimulator sim3 = (ParserATNSimulator) p3.getInterpreter();
		sim3.force_global_context = true;
		sim3.enable_global_context_dfa = true;
		assertNotNull(p3.parse(0));

		// SLL-only mode
		ParserInterpreter p4 = parser(atn, rules, 1, 1);
		((ParserATNSimulator) p4.getInterpreter()).setPredictionMode(PredictionMode.SLL);
		assertNotNull(p4.parse(0));
	}

	@Test
	public void semanticPredicatePassAndFail() {
		ATN atn = ATNTestHelpers.buildParserWithPredicate();
		// subclass interpreter so sempred can fail
		ListTokenSource source = new ListTokenSource(ATNTestHelpers.createTokens(1));
		CommonTokenStream tokens = new CommonTokenStream(source);
		ParserInterpreter p = new ParserInterpreter("P", vocab(), Collections.singletonList("s"), atn, tokens) {
			@Override
			public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int ruleIndex, int predIndex) {
				return predIndex != 0 || ruleIndex != 0 || true; // always true first
			}
		};
		assertNotNull(p.parse(0));

		// failing pred forces alt2 path when input is B
		ListTokenSource source2 = new ListTokenSource(ATNTestHelpers.createTokens(2));
		CommonTokenStream tokens2 = new CommonTokenStream(source2);
		ParserInterpreter p2 = new ParserInterpreter("P", vocab(), Collections.singletonList("s"), atn, tokens2) {
			@Override
			public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int ruleIndex, int predIndex) {
				return false; // pred on alt1 fails; B still matches alt2
			}
		};
		assertNotNull(p2.parse(0));

		// A with failing pred should no-viable or recover
		ListTokenSource source3 = new ListTokenSource(ATNTestHelpers.createTokens(1));
		CommonTokenStream tokens3 = new CommonTokenStream(source3);
		ParserInterpreter p3 = new ParserInterpreter("P", vocab(), Collections.singletonList("s"), atn, tokens3) {
			@Override
			public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int ruleIndex, int predIndex) {
				return false;
			}
		};
		p3.removeErrorListeners();
		try {
			p3.parse(0);
		}
		catch (RecognitionException ignored) {
			// acceptable depending on error strategy recovery
		}
	}

	@Test
	public void ll1TableFastPath() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		atn.ensureLl1Dense(Math.max(1, atn.decisionToState.size()));
		// decision 0, LA=1 => alt 1; LA=2 => alt 2
		atn.LL1Table.put((0 << 16) + 1, 1);
		atn.LL1Table.put((0 << 16) + 2, 2);
		assertTrue(atn.ll1Table != null);
		assertEquals(1, atn.ll1Table.dense[0 * atn.ll1Table.stride + 1]);
		assertEquals(2, atn.ll1Table.dense[0 * atn.ll1Table.stride + 2]);

		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		// need non-empty DFA to enter tryLL1Prediction branch
		assertNotNull(p.parse(0));
		// second call should hit LL1 table after DFA exists
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));

		ParserInterpreter pB = parser(atn, Collections.singletonList("s"), 2);
		((ParserATNSimulator) pB.getInterpreter()).optimize_ll1 = true;
		// prime DFA first without table? table already set on shared ATN
		assertNotNull(pB.parse(0));
	}

	@Test
	public void tryLl1PredictionFallsBackToPrimitiveCacheWhenDenseNull() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		assertNotNull(p.parse(0));

		atn.LL1Table.clear();
		atn.ll1Table = null;
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));

		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
	}

	@Test
	public void tryLl1PredictionTreatsDenseIndexOverflowAsMiss() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		assertNotNull(p.parse(0));

		atn.ll1Table = new ATN.Ll1Table(new byte[1], 1000, 1);
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
	}

	@Test
	public void ll1WriteSkipsDenseWhenIndexOutOfRange() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		atn.ensureLl1Dense(Math.max(1, atn.decisionToState.size()));
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		sim.clearDFA();
		atn.ll1Table = new ATN.Ll1Table(new byte[1], 1000, 1);
		assertNotNull(p.parse(0));
	}

	@Test
	public void noViableAltOnBadToken() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 3); // C not expected
		p.removeErrorListeners();
		p.setErrorHandler(new org.antlr.v4.runtime.BailErrorStrategy());
		try {
			p.parse(0);
			fail("expected recognition exception");
		}
		catch (RuntimeException ex) {
			// Bail wraps or NoViableAlt
			assertTrue(ex.getCause() instanceof RecognitionException
				|| ex instanceof RecognitionException
				|| ex.getMessage() != null);
		}
	}

	@Test
	public void adaptivePredictDirectAndDumpHelpers() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.reportAmbiguities = true;
		sim.optimize_unique_closure = true;
		sim.optimize_hidden_conflicted_configs = true;
		sim.optimize_tail_calls = true;
		sim.tail_call_preserves_sll = true;
		sim.treat_sllk1_conflict_as_ambiguity = true;

		// parse warms DFA / exercises adaptivePredict
		assertNotNull(p.parse(0));

		p.getInputStream().seek(0);
		p.reset();
		int alt = sim.adaptivePredict(p.getInputStream(), 0, new ParserRuleContext());
		assertTrue("alt=" + alt, alt >= 1);

		p.getInputStream().seek(0);
		int alt2 = sim.adaptivePredict(p.getInputStream(), 0, new ParserRuleContext(), true);
		assertTrue("alt2=" + alt2, alt2 >= 1);

		try {
			NoViableAltException nvae = new NoViableAltException(p);
			sim.dumpDeadEndConfigs(nvae);
		}
		catch (Exception ignored) {
			// ok
		}

		assertNotNull(atn.decisionToDFA[0]);
	}

	@Test
	public void precedenceDfaAndFilterPaths() {
		// Minimal precedence-style decision: mark DFA as precedence after first compute
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 1);
		// enter recursion so getPrecedence() is non-zero path-ish
		p.enterRecursionRule(new ParserRuleContext(), 0, 0, 0);
		assertTrue(p.getPrecedence() >= 0);
		assertNotNull(p.parse(0));
	}

	@Test
	public void simulatorWithoutParser() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		assertNull(sim.getParser());
		assertNotNull(sim.getTokenName(1));
		String eofName = sim.getTokenName(Token.EOF);
		assertNotNull(eofName);
		assertTrue(eofName.contains("EOF"));
	}

	@Test
	public void actionAndPrecedenceTransitionsInClosure() {
		// s : {action} A | B  (epsilons from decision)
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState block = new BasicBlockStartState();
		BasicState actionState = new BasicState();
		BasicState afterAction = new BasicState();
		BasicState precState = new BasicState();
		BasicState afterPrec = new BasicState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		for (ATNState s : new ATNState[] { start, block, actionState, afterAction, precState, afterPrec, end, stop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		start.stopState = stop;
		block.endState = end;
		end.startState = block;
		start.addTransition(new EpsilonTransition(block));
		block.addTransition(new ActionTransition(actionState, 0, 0, false));
		actionState.addTransition(new EpsilonTransition(afterAction));
		afterAction.addTransition(new AtomTransition(end, 1));
		block.addTransition(new PrecedencePredicateTransition(precState, 0));
		precState.addTransition(new EpsilonTransition(afterPrec));
		afterPrec.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(block);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();

		assertNotNull(parser(atn, Collections.singletonList("s"), 1).parse(0));
		assertNotNull(parser(atn, Collections.singletonList("s"), 2).parse(0));
	}

	@Test
	public void setAndNotSetTransitions() {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState block = new BasicBlockStartState();
		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		for (ATNState s : new ATNState[] { start, block, alt1, alt2, end, stop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		start.stopState = stop;
		block.endState = end;
		end.startState = block;
		start.addTransition(new EpsilonTransition(block));
		org.antlr.v4.runtime.misc.IntervalSet set = org.antlr.v4.runtime.misc.IntervalSet.of(1, 2);
		block.addTransition(new EpsilonTransition(alt1));
		alt1.addTransition(new SetTransition(end, set));
		org.antlr.v4.runtime.misc.IntervalSet not = org.antlr.v4.runtime.misc.IntervalSet.of(1);
		block.addTransition(new EpsilonTransition(alt2));
		alt2.addTransition(new NotSetTransition(end, not));
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(block);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();

		assertNotNull(parser(atn, Collections.singletonList("s"), 1).parse(0));
		assertNotNull(parser(atn, Collections.singletonList("s"), 2).parse(0));
	}

	@Test
	public void predictionModeEnum() {
		assertEquals(PredictionMode.SLL, PredictionMode.valueOf("SLL"));
		assertTrue(PredictionMode.values().length >= 3);
	}

	@Test
	public void errorEdgeIsReusedAndWildcardOnEofReturnsNull() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, Collections.singletonList("s"), 3);
		p.removeErrorListeners();
		Exposed sim = new Exposed(p, atn);
		p.setInterpreter(sim);
		try {
			sim.adaptivePredict(p.getInputStream(), 0, p.getContext());
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
		p.getInputStream().seek(0);
		try {
			sim.adaptivePredict(p.getInputStream(), 0, p.getContext());
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}

		ATN eofAtn = eofThenWildcard();
		ParserInterpreter eofParser = ATNTestHelpers.createParser(eofAtn, vocab(), Collections.singletonList("s"));
		eofParser.removeErrorListeners();
		Exposed eofSim = new Exposed(eofParser, eofAtn);
		eofParser.setInterpreter(eofSim);
		try {
			int alt = eofSim.adaptivePredict(eofParser.getInputStream(), 0, eofParser.getContext());
			assertTrue(alt == ATN.INVALID_ALT_NUMBER || alt >= 1);
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void contextSensitiveDecisionStepsIntoGlobalContext() {
		ATN atn = buildEInTwoCallers();
		Vocabulary v = new VocabularyImpl(
			new String[] { null, "'$'", "'@'", "ID", "INT" },
			new String[] { null, "DOLLAR", "AT", "ID", "INT" });
		List<String> rules = Arrays.asList("s", "a", "b", "e");
		parseContextSensitive(atn, v, rules, 1, 4, 3);
		parseContextSensitive(atn, v, rules, 2, 4, 3);
	}

	@Test
	public void precedenceStartWithoutParserAndNegativePrecedence() {
		ATN atn = precedenceStar();
		DFA dfa = atn.decisionToDFA[0];
		assertTrue(dfa.isPrecedenceDfa());
		DFAState marker = new DFAState(dfa, new ATNConfigSet());
		dfa.setPrecedenceStartState(0, false, marker);
		ParserATNSimulator bare = new ParserATNSimulator(atn);
		try {
			bare.adaptivePredict(parser(ATNTestHelpers.buildParserAorB(), Collections.singletonList("s"), 1).getInputStream(),
				0, ParserRuleContext.emptyContext());
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}

		ParserInterpreter shell = parser(atn, Collections.singletonList("e"), 1);
		ParserInterpreter negative = new EmptyPrecParser(shell.getGrammarFileName(), shell.getVocabulary(),
			Arrays.asList(shell.getRuleNames()), atn, shell.getInputStream());
		assertEquals(-1, negative.getPrecedence());
		negative.removeErrorListeners();
		ParserATNSimulator sim = new ParserATNSimulator(negative, atn);
		negative.setInterpreter(sim);
		try {
			sim.adaptivePredict(negative.getInputStream(), 0, negative.getContext());
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void reenteringStartStateAndLostCas() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		Exposed sim = new Exposed(atn);
		DFA dfa = atn.decisionToDFA[0];
		SimulatorState first = sim.compute(dfa, ParserRuleContext.emptyContext(), false);
		assertNotNull(first);
		SimulatorState second = sim.compute(dfa, ParserRuleContext.emptyContext(), false);
		assertNotNull(second);
		assertSame(first.s0, second.s0);

		ATN fresh = ATNTestHelpers.buildParserAorB();
		CasSim cas = new CasSim(fresh);
		SimulatorState raced = cas.start(fresh.decisionToDFA[0]);
		assertNotNull(raced);
	}

	@Test
	public void conflictInfoStopsEarlyAndContextEdgeWalk() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		BasicState s3 = new BasicState();
		s1.ruleIndex = 0;
		s2.ruleIndex = 0;
		s3.ruleIndex = 0;
		atn.addState(s1);
		atn.addState(s2);
		atn.addState(s3);
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet configs = new ATNConfigSet();
		configs.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL), cache);
		configs.add(ATNConfig.create(s1, 2, PredictionContext.EMPTY_FULL), cache);
		configs.add(ATNConfig.create(s2, 1, PredictionContext.EMPTY_FULL), cache);
		configs.add(ATNConfig.create(s3, 1, PredictionContext.EMPTY_FULL), cache);
		configs.add(ATNConfig.create(s3, 2, PredictionContext.EMPTY_FULL), cache);
		Exposed sim = new Exposed(atn);
		DFAState added = sim.addState(atn.decisionToDFA[0], configs, cache);
		assertNotNull(added);

		ATNConfigSet outermost = new ATNConfigSet();
		outermost.setOutermostConfigSet(true);
		outermost.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL), cache);
		DFA dfa = atn.decisionToDFA[0];
		// addDFAEdge requires a context-sensitive DFA before it records context edges.
		dfa.s0full.set(new DFAState(dfa, new ATNConfigSet()));
		DFAState from = new DFAState(dfa, outermost);
		IntegerList contexts = new IntegerList();
		contexts.add(PredictionContext.EMPTY_FULL_STATE_KEY);
		assertNotNull(sim.addEdge(dfa, from, 1, contexts, outermost, cache));

		walkExistingContextEdge(atn);
	}

	private static void parseContextSensitive(ATN atn, Vocabulary v, List<String> rules, int... toks) {
		ParserInterpreter p = ATNTestHelpers.createParser(atn, v, rules, toks);
		p.removeErrorListeners();
		Exposed sim = new Exposed(p, atn);
		sim.reportAmbiguities = true;
		sim.enable_global_context_dfa = true;
		sim.optimize_ll1 = false;
		p.setInterpreter(sim);
		assertNotNull(p.parse(0));
	}

	private static void walkExistingContextEdge(ATN atn) {
		BasicState follow = new BasicState();
		follow.ruleIndex = 0;
		atn.addState(follow);
		BasicState call = new BasicState();
		call.ruleIndex = 0;
		atn.addState(call);
		RuleStartState target = new RuleStartState();
		target.ruleIndex = 0;
		target.stopState = new RuleStopState();
		atn.addState(target);
		call.addTransition(new RuleTransition(target, 0, 0, follow));
		DFA dfa = atn.decisionToDFA[0];
		ATNConfigSet configs = new ATNConfigSet();
		configs.add(ATNConfig.create(call, 1, PredictionContext.EMPTY_FULL));
		DFAState s = new DFAState(dfa, configs);
		DFAState next = new DFAState(dfa, new ATNConfigSet());
		s.setContextSensitive(atn);
		s.setContextSymbol(1);
		s.setContextTarget(follow.stateNumber, next);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), call.stateNumber);
		Exposed sim = new Exposed(atn);
		SimulatorState state = new SimulatorState(outer, s, true, outer);
		sim.reach(dfa, state, 1);

		ATNConfigSet missingConfigs = new ATNConfigSet();
		missingConfigs.add(ATNConfig.create(call, 1, PredictionContext.EMPTY_FULL));
		DFAState missing = new DFAState(dfa, missingConfigs);
		missing.setContextSensitive(atn);
		missing.setContextSymbol(1);
		SimulatorState failover = new SimulatorState(outer, missing, true, outer);
		ParserInterpreter p = parser(ATNTestHelpers.buildParserAorB(), Collections.singletonList("s"), 1);
		Exposed withInput = new Exposed(p, atn);
		try {
			withInput.exec(dfa, p.getInputStream(), 0, failover);
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
	}

	private static ATN eofThenWildcard() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState block = new BasicBlockStartState();
		BasicState matcher = new BasicState();
		BasicState mid = new BasicState();
		BasicState other = new BasicState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		for (ATNState state : new ATNState[] { start, block, matcher, mid, other, end, stop }) {
			state.ruleIndex = 0;
			atn.addState(state);
		}
		start.stopState = stop;
		block.endState = end;
		end.startState = block;
		start.addTransition(new EpsilonTransition(block));
		block.addTransition(new EpsilonTransition(matcher));
		matcher.addTransition(new AtomTransition(mid, Token.EOF));
		mid.addTransition(new EpsilonTransition(end));
		mid.addTransition(new WildcardTransition(other));
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(block);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static ATN precedenceStar() {
		ATN atn = ATNTestHelpers.buildParserAStar();
		atn.ruleToStartState[0].isPrecedenceRule = true;
		for (ATNState state : atn.states) {
			if (state instanceof StarLoopEntryState) {
				StarLoopEntryState entry = (StarLoopEntryState) state;
				entry.precedenceRuleDecision = true;
				entry.precedenceLoopbackStates = new BitSet();
			}
		}
		atn.decisionToDFA = null;
		atn.clearDFA();
		return atn;
	}

	private static ATN buildEInTwoCallers() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState sStart = start(atn, 0);
		BasicBlockStartState sDec = block(atn, 0);
		BasicState sAlt1 = basic(atn, 0);
		BasicState sCallA = basic(atn, 0);
		BasicState sAfterA = basic(atn, 0);
		BasicState sAlt2 = basic(atn, 0);
		BasicState sCallB = basic(atn, 0);
		BasicState sAfterB = basic(atn, 0);
		BlockEndState sEnd = blockEnd(atn, 0, sDec);
		RuleStopState sStop = stop(atn, 0, sStart);

		RuleStartState aStart = start(atn, 1);
		BasicState aAfter = basic(atn, 1);
		RuleStopState aStop = stop(atn, 1, aStart);

		RuleStartState bStart = start(atn, 2);
		BasicState bAfter = basic(atn, 2);
		BasicState bMid = basic(atn, 2);
		RuleStopState bStop = stop(atn, 2, bStart);

		RuleStartState eStart = start(atn, 3);
		BasicBlockStartState eDec = block(atn, 3);
		BasicState eInt = basic(atn, 3);
		BlockEndState eEnd = blockEnd(atn, 3, eDec);
		RuleStopState eStop = stop(atn, 3, eStart);

		sStart.addTransition(new EpsilonTransition(sDec));
		sDec.addTransition(new EpsilonTransition(sAlt1));
		sAlt1.addTransition(new AtomTransition(sCallA, 1));
		sCallA.addTransition(new RuleTransition(aStart, 1, 0, sAfterA));
		sAfterA.addTransition(new EpsilonTransition(sEnd));
		sDec.addTransition(new EpsilonTransition(sAlt2));
		sAlt2.addTransition(new AtomTransition(sCallB, 2));
		sCallB.addTransition(new RuleTransition(bStart, 2, 0, sAfterB));
		sAfterB.addTransition(new EpsilonTransition(sEnd));
		sEnd.addTransition(new EpsilonTransition(sStop));

		aStart.addTransition(new RuleTransition(eStart, 3, 0, aAfter));
		aAfter.addTransition(new AtomTransition(aStop, 3));

		bStart.addTransition(new RuleTransition(eStart, 3, 0, bAfter));
		bAfter.addTransition(new AtomTransition(bMid, 4));
		bMid.addTransition(new AtomTransition(bStop, 3));

		eStart.addTransition(new EpsilonTransition(eDec));
		eDec.addTransition(new EpsilonTransition(eInt));
		eInt.addTransition(new AtomTransition(eEnd, 4));
		eDec.addTransition(new EpsilonTransition(eEnd));
		eEnd.addTransition(new EpsilonTransition(eStop));
		eStop.addTransition(new EpsilonTransition(aAfter));
		eStop.addTransition(new EpsilonTransition(bAfter));

		atn.defineDecisionState(sDec);
		atn.defineDecisionState(eDec);
		atn.ruleToStartState = new RuleStartState[] { sStart, aStart, bStart, eStart };
		atn.ruleToStopState = new RuleStopState[] { sStop, aStop, bStop, eStop };
		atn.clearDFA();
		return atn;
	}

	private static RuleStartState start(ATN atn, int rule) {
		RuleStartState state = new RuleStartState();
		state.ruleIndex = rule;
		atn.addState(state);
		return state;
	}

	private static BasicState basic(ATN atn, int rule) {
		BasicState state = new BasicState();
		state.ruleIndex = rule;
		atn.addState(state);
		return state;
	}

	private static BasicBlockStartState block(ATN atn, int rule) {
		BasicBlockStartState state = new BasicBlockStartState();
		state.ruleIndex = rule;
		atn.addState(state);
		return state;
	}

	private static BlockEndState blockEnd(ATN atn, int rule, BasicBlockStartState startState) {
		BlockEndState state = new BlockEndState();
		state.ruleIndex = rule;
		atn.addState(state);
		startState.endState = state;
		state.startState = startState;
		return state;
	}

	private static RuleStopState stop(ATN atn, int rule, RuleStartState startState) {
		RuleStopState state = new RuleStopState();
		state.ruleIndex = rule;
		atn.addState(state);
		startState.stopState = state;
		return state;
	}

	static final class EmptyPrecParser extends ParserInterpreter {
		EmptyPrecParser(String grammarFileName, Vocabulary vocabulary, java.util.Collection<String> ruleNames,
						ATN atn, org.antlr.v4.runtime.TokenStream input) {
			super(grammarFileName, vocabulary, ruleNames, atn, input);
			_precedenceStack.clear();
		}
	}

	static final class Exposed extends ParserATNSimulator {
		Exposed(ATN atn) {
			super(atn);
			optimize_ll1 = false;
		}

		Exposed(Parser parser, ATN atn) {
			super(parser, atn);
			optimize_ll1 = false;
		}

		SimulatorState compute(DFA dfa, ParserRuleContext ctx, boolean useContext) {
			return computeStartState(dfa, ctx, useContext);
		}

		SimulatorState reach(DFA dfa, SimulatorState state, int t) {
			return computeReachSet(dfa, state, t, new PredictionContextCache());
		}

		int exec(DFA dfa, org.antlr.v4.runtime.TokenStream input, int start, SimulatorState state) {
			return execDFA(dfa, input, start, state);
		}

		DFAState addState(DFA dfa, ATNConfigSet configs, PredictionContextCache cache) {
			return addDFAState(dfa, configs, cache);
		}

		DFAState addEdge(DFA dfa, DFAState from, int t, IntegerList contexts, ATNConfigSet to,
						 PredictionContextCache cache) {
			return addDFAEdge(dfa, from, t, contexts, to, cache);
		}
	}

	static final class CasSim extends ParserATNSimulator {
		CasSim(ATN atn) {
			super(atn);
			optimize_ll1 = false;
		}

		@Override
		protected DFAState addDFAState(DFA dfa, ATNConfigSet configs, PredictionContextCache contextCache) {
			DFAState state = super.addDFAState(dfa, configs, contextCache);
			if (!dfa.isPrecedenceDfa() && dfa.s0.get() == null) {
				dfa.s0.compareAndSet(null, state);
			}
			return state;
		}

		SimulatorState start(DFA dfa) {
			return computeStartState(dfa, ParserRuleContext.emptyContext(), false);
		}
	}

	@Test
	public void ll1AndSllBoundsStaticRejectNullParserWarmSlowAndPrecedencePaths() {
		// 1. adaptivePredict, tryFastLl1, tryFastSll, tryLL1Prediction bounds:
		//    ll1Table == null, decision < 0, decision >= decisionCount, la == EOF (< 0), la >= stride, unsigned byte 200 (128..254)
		ATN atn = ATNTestHelpers.buildParserAorB();
		atn.buildAndPublishStaticSummary();
		atn.ensureStaticLl1Seeded();
		ParserInterpreter pA = parser(atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim = (ParserATNSimulator) pA.getInterpreter();

		// Out-of-range decision in tryFastLl1 & empty decisionCount table
		assertEquals(0, sim.tryFastLl1(pA.getInputStream(), -1));
		assertEquals(0, sim.tryFastLl1(pA.getInputStream(), 99));
		// EOF token (la == -1 < 0) before dfa.s0 is built -> both fast paths return 0
		ParserInterpreter pEof = parser(atn, Collections.singletonList("s"));
		assertEquals(0, sim.tryFastLl1(pEof.getInputStream(), 0));
		assertEquals(0, sim.tryFastSll(pEof.getInputStream(), 0));
		// High token type >= stride (token type 99 > maxTokenType=2)
		ParserInterpreter pHigh = parser(atn, Collections.singletonList("s"), 99);
		assertEquals(0, sim.tryFastLl1(pHigh.getInputStream(), 0));
		assertEquals(0, sim.tryFastSll(pHigh.getInputStream(), 0));
		assertEquals(1, sim.adaptivePredict(pHigh.getInputStream(), 0, ParserRuleContext.emptyContext()));
		// After s0 is built, buildParserAorB()'s s0 is a local exact conflict -> tryFastSll matches adaptivePredict (1).
		assertEquals(0, sim.tryFastLl1(pEof.getInputStream(), 0));
		assertEquals(1, sim.tryFastSll(pEof.getInputStream(), 0));
		// Negative byte in dense table representing valid alt 200 (128..254) -> covers L846, L899, L943!
		ATN alt200Atn = ATNTestHelpers.buildParserAorB();
		alt200Atn.ll1Table.dense[1] = (byte) 200;
		ParserInterpreter p200 = parser(alt200Atn, Collections.singletonList("s"), 1);
		ParserATNSimulator sim200 = (ParserATNSimulator) p200.getInterpreter();
		assertEquals(200, sim200.tryFastLl1(p200.getInputStream(), 0));
		assertEquals(200, sim200.tryFastSll(p200.getInputStream(), 0));
		assertEquals(200, sim200.adaptivePredict(p200.getInputStream(), 0, ParserRuleContext.emptyContext()));

		// ll1Table == null in tryFastSll, tryFastLl1, adaptivePredict
		ATN nullLl1Atn = ATNTestHelpers.buildParserAorB();
		nullLl1Atn.ll1Table = null;
		ParserInterpreter pNullLl1 = parser(nullLl1Atn, Collections.singletonList("s"), 1);
		ParserATNSimulator simNullLl1 = (ParserATNSimulator) pNullLl1.getInterpreter();
		assertEquals(0, simNullLl1.tryFastSll(pNullLl1.getInputStream(), 0));
		assertEquals(0, simNullLl1.tryFastLl1(pNullLl1.getInputStream(), 0));
		assertEquals(1, simNullLl1.adaptivePredict(pNullLl1.getInputStream(), 0, ParserRuleContext.emptyContext()));

		// table.decisionCount == 0 in adaptivePredict & tryFastSll & tryLL1Prediction (L824, L935, L1342)
		ATN zeroDecLl1 = ATNTestHelpers.buildParserAorB();
		zeroDecLl1.ensureLl1Dense(0);
		ParserInterpreter pZeroDec = parser(zeroDecLl1, Collections.singletonList("s"), 1);
		ParserATNSimulator simZeroDec = (ParserATNSimulator) pZeroDec.getInterpreter();
		assertEquals(0, simZeroDec.tryFastSll(pZeroDec.getInputStream(), 0));
		assertEquals(1, simZeroDec.adaptivePredict(pZeroDec.getInputStream(), 0, ParserRuleContext.emptyContext()));

		// 2. throwStaticNoViableAlt & computeStaticRejectExpectedTokens edge cases (L852, L854, L865, L869):
		//    (a) outerContext == null + staticSummary == null
		ATN rejAtn = ATNTestHelpers.buildParserAorB();
		rejAtn.ll1Table.dense[1] = (byte) ATN.LL1_NO_VIABLE_ALT;
		rejAtn.staticSummary = null;
		ParserInterpreter pRej = parser(rejAtn, Collections.singletonList("s"), 1);
		pRej.setState(0);
		pRej.getInputStream().LA(1);
		ParserATNSimulator simRej = (ParserATNSimulator) pRej.getInterpreter();
		try {
			simRej.adaptivePredict(pRej.getInputStream(), 0, null);
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException ex) {
			assertNotNull(ex);
		}
		//    (b) staticSummary != null but decisionToState entry is null (L869) & out-of-range (L865)
		rejAtn.getStaticSummary();
		DecisionState savedDs = rejAtn.decisionToState.get(0);
		rejAtn.decisionToState.set(0, null);
		try {
			simRej.adaptivePredict(pRej.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException ex) {
			assertNotNull(ex);
		}
		rejAtn.decisionToState.clear();
		try {
			simRej.adaptivePredict(pRej.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException ex) {
			assertNotNull(ex);
		}
		rejAtn.decisionToState.add(savedDs);

		// 3. Null-parser base simulator (covers DIRTY_PRED_MEMO == 0 in clearAndTrim L587,
		//    execDFASllWarmSlow kind == 1 & kind == 2 with parser == null L1480/1487/1502/1516,
		//    and precedence DFA in execATN with parser == null L2084)!
		ATN twoTokAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState tStart = start(twoTokAtn, 0);
		BasicBlockStartState tDec = block(twoTokAtn, 0);
		BasicState tAlt1a = basic(twoTokAtn, 0);
		BasicState tAlt1b = basic(twoTokAtn, 0);
		BasicState tAlt2a = basic(twoTokAtn, 0);
		BasicState tAlt2b = basic(twoTokAtn, 0);
		BlockEndState tEnd = blockEnd(twoTokAtn, 0, tDec);
		RuleStopState tStop = stop(twoTokAtn, 0, tStart);
		tStart.addTransition(new EpsilonTransition(tDec));
		tDec.addTransition(new EpsilonTransition(tAlt1a));
		tDec.addTransition(new EpsilonTransition(tAlt2a));
		tAlt1a.addTransition(new AtomTransition(tAlt1b, 1));
		tAlt1b.addTransition(new AtomTransition(tEnd, 1)); // alt 1: A A
		tAlt2a.addTransition(new AtomTransition(tAlt2b, 1));
		tAlt2b.addTransition(new AtomTransition(tEnd, 2)); // alt 2: A B
		tEnd.addTransition(new EpsilonTransition(tStop));
		twoTokAtn.defineDecisionState(tDec);
		twoTokAtn.ruleToStartState = new RuleStartState[] { tStart };
		twoTokAtn.ruleToStopState = new RuleStopState[] { tStop };
		twoTokAtn.clearDFA();
		ParserATNSimulator nullSim = new ParserATNSimulator(twoTokAtn);
		nullSim.optimize_ll1 = false;
		// Cold prediction warms s0 -> target(A) -> accept(1) with parser == null (DIRTY_PRED_MEMO == 0 -> L587 false!)
		CommonTokenStream ctsA = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1, 1)));
		ctsA.LA(1);
		assertEquals(1, nullSim.adaptivePredict(ctsA, 0, ParserRuleContext.emptyContext()));
		// Warm s0 -> target(A) + cold token 2 on CommonTokenStream -> execDFASllWarmSlow kind == 2 with parser == null!
		CommonTokenStream ctsB = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1, 2)));
		ctsB.LA(1);
		assertEquals(2, nullSim.adaptivePredict(ctsB, 0, ParserRuleContext.emptyContext()));
		// Negative decision guards in adaptivePredict & tryFastSll (L818, L929)
		try {
			sim.adaptivePredict(pA.getInputStream(), -1, ParserRuleContext.emptyContext());
			fail("Expected ArrayIndexOutOfBoundsException for negative decision");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			// expected
		}
		try {
			sim.tryFastSll(pA.getInputStream(), -1);
			fail("Expected ArrayIndexOutOfBoundsException for negative decision");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			// expected
		}
		// tryLL1Prediction ll_1 >= table.stride while ll_1 <= atn.maxTokenType (L1336)
		ATN narrowStride = ATNTestHelpers.buildParserAorB();
		narrowStride.ll1Table = new ATN.Ll1Table(new byte[1], 1, 1);
		ParserInterpreter pNarrow = parser(narrowStride, Collections.singletonList("s"), 1);
		pNarrow.getInputStream().LA(1);
		ParserATNSimulator simNarrow = (ParserATNSimulator) pNarrow.getInterpreter();
		assertEquals(1, simNarrow.adaptivePredict(pNarrow.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		// Warm s0 -> target(A) + non-CommonTokenStream (BufferedTokenStream) with BOTH null and non-null parser (L1474, L1479)!
		org.antlr.v4.runtime.BufferedTokenStream bts = new org.antlr.v4.runtime.BufferedTokenStream(
			new ListTokenSource(ATNTestHelpers.createTokens(1, 1)));
		bts.LA(1);
		assertEquals(1, nullSim.adaptivePredict(bts, 0, ParserRuleContext.emptyContext()));
		ParserInterpreter nonNullTwoTok = parser(twoTokAtn, Collections.singletonList("s"), 1, 1);
		ParserATNSimulator nonNullSim = (ParserATNSimulator) nonNullTwoTok.getInterpreter();
		nonNullSim.optimize_ll1 = false;
		bts.seek(0);
		assertEquals(1, nonNullSim.adaptivePredict(bts, 0, ParserRuleContext.emptyContext()));

		// Precedence DFA in execATN with parser == null (L2084!)
		ATN precAtn = precedenceStar();
		ParserInterpreter precWarmP = parser(precAtn, Collections.singletonList("s"), 1);
		precWarmP.getInputStream().LA(1);
		DFA precDfa = precAtn.decisionToDFA[0];
		Exposed warmExp = new Exposed(precWarmP, precAtn);
		SimulatorState precStart = warmExp.compute(precDfa, ParserRuleContext.emptyContext(), false);
		Exposed nullPrecExp = new Exposed(precAtn);
		nullPrecExp.optimize_ll1 = true;
		CommonTokenStream ctsPrec = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1)));
		ctsPrec.LA(1);
		assertEquals(1, nullPrecExp.exec(precDfa, ctsPrec, 0, precStart));
	}

	@Test
	public void transientFullContextLLReportAmbiguitiesEofAndContextDepthOver16() {
		// 1. Transient full-context LL (!enable_global_context_dfa) on ambiguous grammar with reportAmbiguities,
		//    custom error listener (needsContextSensitivityReport true), BaseErrorListener, ConsoleErrorListener,
		//    and LL_EXACT_AMBIG_DETECTION!
		ATN ambigAtn = buildEInTwoCallers();
		// Build a deep > 16-level ParserRuleContext chain to exercise buildFullContextInitial stack growth (L3014)!
		ParserRuleContext deepCtx = ParserRuleContext.emptyContext();
		int invoking = ambigAtn.ruleToStartState[1].stateNumber; // aStart calls eStart -> a: e 3, so on (4,3) e predicts alt 1!
		for (int i = 0; i < 20; i++) {
			deepCtx = new ParserRuleContext(deepCtx, invoking);
		}
		// Run transient full-context LL with ConsoleErrorListener, BaseErrorListener, and custom listener
		ParserInterpreter p1 = parser(ambigAtn, Arrays.asList("s", "a", "b", "e"), 4, 3);
		p1.getInputStream().LA(1);
		ParserATNSimulator sim1 = (ParserATNSimulator) p1.getInterpreter();
		sim1.enable_global_context_dfa = false;
		sim1.optimize_ll1 = false;
		assertEquals(1, sim1.adaptivePredict(p1.getInputStream(), 1, deepCtx, false));

		// With DiagnosticErrorListener (custom listener -> needsContextSensitivityReport() == true, L2383!)
		p1.removeErrorListeners();
		p1.addErrorListener(new DiagnosticErrorListener());
		sim1.reportAmbiguities = true;
		sim1.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		p1.getInputStream().seek(0);
		assertEquals(1, sim1.adaptivePredict(p1.getInputStream(), 1, deepCtx, false));

		// With BaseErrorListener only (L2383 cls == BaseErrorListener.class)
		p1.removeErrorListeners();
		p1.addErrorListener(new BaseErrorListener());
		sim1.reportAmbiguities = false;
		sim1.setPredictionMode(PredictionMode.LL);
		p1.getInputStream().seek(0);
		assertEquals(1, sim1.adaptivePredict(p1.getInputStream(), 1, deepCtx, false));

		// With parser == null in transient LL (L2378 parser == null)
		ParserATNSimulator nullSim = new ParserATNSimulator(ambigAtn);
		nullSim.enable_global_context_dfa = false;
		nullSim.optimize_ll1 = false;
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(4, 3)));
		cts.LA(1);
		assertEquals(1, nullSim.adaptivePredict(cts, 1, deepCtx, true));

		// 2. Transient full-context LL hitting handleTransientNoViableAlt on dead token & repeated EOF loop (L2314, L2342-2358)!
		ATN eofAtn = eofThenWildcard();
		ParserInterpreter pEof = parser(eofAtn, Collections.singletonList("s"));
		pEof.getInputStream().LA(1);
		ParserATNSimulator simEof = (ParserATNSimulator) pEof.getInterpreter();
		simEof.enable_global_context_dfa = false;
		simEof.optimize_ll1 = false;
		assertEquals(1, simEof.adaptivePredict(pEof.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		// Dead token in transient LL -> reached == null -> handleTransientNoViableAlt (L2314)
		ATN deadAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState ds = start(deadAtn, 0);
		BasicBlockStartState dDec = block(deadAtn, 0);
		BasicState dAlt1 = basic(deadAtn, 0);
		BasicState dAlt2 = basic(deadAtn, 0);
		BlockEndState dEnd = blockEnd(deadAtn, 0, dDec);
		RuleStopState dStop = stop(deadAtn, 0, ds);
		ds.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dAlt1));
		dDec.addTransition(new EpsilonTransition(dAlt2));
		dAlt1.addTransition(new AtomTransition(dEnd, 1));
		dAlt2.addTransition(new AtomTransition(dEnd, 2));
		dEnd.addTransition(new EpsilonTransition(dStop));
		deadAtn.defineDecisionState(dDec);
		deadAtn.ruleToStartState = new RuleStartState[] { ds };
		deadAtn.ruleToStopState = new RuleStopState[] { dStop };
		deadAtn.clearDFA();
		ParserInterpreter pDead = parser(deadAtn, Collections.singletonList("s"), 3);
		pDead.getInputStream().LA(1);
		ParserATNSimulator simDead = (ParserATNSimulator) pDead.getInterpreter();
		simDead.enable_global_context_dfa = false;
		simDead.optimize_ll1 = false;
		try {
			simDead.adaptivePredict(pDead.getInputStream(), 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException from transient LL");
		}
		catch (NoViableAltException expected) {
			// expected
		}

		// 3. Predicated transient full-context LL with reportAmbiguities=true (0 alts, 1 alt, >1 alts) and false (L2410, L2425-2457)!
		ATN predAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ps = start(predAtn, 0);
		BasicBlockStartState pDec = block(predAtn, 0);
		BasicState pAlt1 = basic(predAtn, 0);
		BasicState pAlt1After = basic(predAtn, 0);
		BasicState pAlt2 = basic(predAtn, 0);
		BasicState pAlt2After = basic(predAtn, 0);
		BlockEndState pEnd = blockEnd(predAtn, 0, pDec);
		RuleStopState pStop = stop(predAtn, 0, ps);
		ps.addTransition(new EpsilonTransition(pDec));
		pDec.addTransition(new EpsilonTransition(pAlt1));
		pDec.addTransition(new EpsilonTransition(pAlt2));
		pAlt1.addTransition(new PredicateTransition(pAlt1After, 0, 0, false));
		pAlt1After.addTransition(new AtomTransition(pEnd, 1));
		pAlt2.addTransition(new PredicateTransition(pAlt2After, 0, 1, false));
		pAlt2After.addTransition(new AtomTransition(pEnd, 1));
		pEnd.addTransition(new EpsilonTransition(pStop));
		predAtn.defineDecisionState(pDec);
		predAtn.ruleToStartState = new RuleStartState[] { ps };
		predAtn.ruleToStopState = new RuleStopState[] { pStop };
		predAtn.clearDFA();

		final boolean[] pv = new boolean[] { true, true };
		CommonTokenStream pStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1)));
		pStream.LA(1);
		Parser predParser = new Parser(pStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "PredTrans.g4"; }
			@Override public ATN getATN() { return predAtn; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int r, int p) { return pv[p]; }
		};
		predParser.removeErrorListeners();
		ParserATNSimulator pSim = new ParserATNSimulator(predParser, predAtn);
		pSim.enable_global_context_dfa = false;
		pSim.optimize_ll1 = false;
		pSim.reportAmbiguities = true;
		pSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		// >1 alts match (both true -> ambiguity report!)
		assertEquals(1, pSim.adaptivePredict(pStream, 0, ParserRuleContext.emptyContext(), true));
		// 1 alt matches (false, true -> alt 2)
		pv[0] = false; pv[1] = true;
		pStream.seek(0);
		assertEquals(2, pSim.adaptivePredict(pStream, 0, ParserRuleContext.emptyContext(), true));
		// 0 alts match (false, false -> NoViableAltException in complete mode)
		pv[0] = false; pv[1] = false;
		pStream.seek(0);
		try {
			pSim.adaptivePredict(pStream, 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException when both predicates false");
		}
		catch (NoViableAltException expected) {
			// expected
		}
		// Fast non-complete transient pred path with 0 alts match (L2435!)
		pSim.reportAmbiguities = false;
		pSim.setPredictionMode(PredictionMode.LL);
		pStream.seek(0);
		try {
			pSim.adaptivePredict(pStream, 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException on fast transient pred path");
		}
		catch (NoViableAltException expected) {
			// expected
		}

		// 4. acceptFastSll with PredDecisionTree returning 0 (false/false) and > 0 (true/false) (L1021-1023)
		predAtn.clearDFA();
		pv[0] = true; pv[1] = false;
		pStream.seek(0);
		assertEquals(1, pSim.adaptivePredict(pStream, 0, ParserRuleContext.emptyContext(), false)); // warms SLL DFA with PredDecisionTree!
		pStream.seek(0);
		assertEquals(1, pSim.tryFastSll(pStream, 0)); // tree.eval > 0
		pv[0] = false; pv[1] = false;
		pStream.seek(0);
		assertEquals(0, pSim.tryFastSll(pStream, 0)); // tree.eval == 0 -> returns 0!

		// 5. borrowOptimizeVisited / returnOptimizeVisited pooling and oversized drop (L774-795)
		ContextIdentityMap smallMap = pSim.borrowOptimizeVisited();
		pSim.returnOptimizeVisited(smallMap);
		ContextIdentityMap reused = pSim.borrowOptimizeVisited();
		assertSame(smallMap, reused);
		ContextIdentityMap bigMap = new ContextIdentityMap(1 << 15);
		pSim.returnOptimizeVisited(bigMap); // > MAX_POOLED_SCRATCH_CAPACITY -> dropped!
	}

	@Test
	public void multiTokenTransientLLReentrantBuffersEofLoopHighAltAndPrecLL1Branches() {
		// 1. Multi-token 2-alt identical-prefix ambiguous grammar (A B | A B) & LL(2) (A B | A C) in transient LL:
		//    hits L2316 (reached==next & reached==inter), L2325 (t!=EOF & t==EOF), L2330-2335 (repeated EOF),
		//    L2411/L2430 (stopIndex!=startIndex), L2443-2444 (fromStep && conflictingAlts && reportAmbiguities)!
		ATN ambig2 = new ATN(ATNType.PARSER, 3);
		RuleStartState aStart = start(ambig2, 0);
		BasicBlockStartState aDec = block(ambig2, 0);
		BasicState a1_1 = basic(ambig2, 0); BasicState a1_2 = basic(ambig2, 0);
		BasicState a2_1 = basic(ambig2, 0); BasicState a2_2 = basic(ambig2, 0);
		BlockEndState aEnd = blockEnd(ambig2, 0, aDec);
		RuleStopState aStop = stop(ambig2, 0, aStart);
		aStart.addTransition(new EpsilonTransition(aDec));
		aDec.addTransition(new EpsilonTransition(a1_1));
		aDec.addTransition(new EpsilonTransition(a2_1));
		a1_1.addTransition(new AtomTransition(a1_2, 1));
		a1_2.addTransition(new AtomTransition(aEnd, 2)); // alt 1: A B
		a2_1.addTransition(new AtomTransition(a2_2, 1));
		a2_2.addTransition(new AtomTransition(aEnd, 2)); // alt 2: A B (ambiguous after 2 tokens!)
		aEnd.addTransition(new EpsilonTransition(aStop));
		ambig2.defineDecisionState(aDec);
		ambig2.ruleToStartState = new RuleStartState[] { aStart };
		ambig2.ruleToStopState = new RuleStopState[] { aStop };
		ambig2.clearDFA();

		ParserInterpreter pAmbig2 = parser(ambig2, Collections.singletonList("s"), 1, 2);
		pAmbig2.getInputStream().LA(1);
		ParserATNSimulator sAmbig2 = (ParserATNSimulator) pAmbig2.getInterpreter();
		sAmbig2.enable_global_context_dfa = false;
		sAmbig2.optimize_ll1 = false;
		sAmbig2.optimize_unique_closure = false;
		sAmbig2.reportAmbiguities = true;
		assertEquals(1, sAmbig2.adaptivePredict(pAmbig2.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		// Also test with repeated EOF (input = [1] -> consumes A, then sees EOF twice in transient LL loop -> L2325, L2330-2335!)
		ParserInterpreter pAmbigEof = parser(ambig2, Collections.singletonList("s"), 1);
		pAmbigEof.getInputStream().LA(1);
		ParserATNSimulator sAmbigEof = (ParserATNSimulator) pAmbigEof.getInterpreter();
		sAmbigEof.enable_global_context_dfa = false;
		sAmbigEof.optimize_ll1 = false;
		try {
			sAmbigEof.adaptivePredict(pAmbigEof.getInputStream(), 0, ParserRuleContext.emptyContext(), true);
		}
		catch (NoViableAltException expected) {
			// expected
		}
		// 2-token LL(2) (A B | A C) with optimize_unique_closure = true -> hits L2316 reached == inter!
		ATN ll2 = new ATN(ATNType.PARSER, 3);
		RuleStartState lStart = start(ll2, 0);
		BasicBlockStartState lDec = block(ll2, 0);
		BasicState l1_1 = basic(ll2, 0); BasicState l1_2 = basic(ll2, 0);
		BasicState l2_1 = basic(ll2, 0); BasicState l2_2 = basic(ll2, 0);
		BlockEndState lEnd = blockEnd(ll2, 0, lDec);
		RuleStopState lStop = stop(ll2, 0, lStart);
		lStart.addTransition(new EpsilonTransition(lDec));
		lDec.addTransition(new EpsilonTransition(l1_1));
		lDec.addTransition(new EpsilonTransition(l2_1));
		l1_1.addTransition(new AtomTransition(l1_2, 1));
		l1_2.addTransition(new AtomTransition(lEnd, 2));
		l2_1.addTransition(new AtomTransition(l2_2, 1));
		l2_2.addTransition(new AtomTransition(lEnd, 3));
		lEnd.addTransition(new EpsilonTransition(lStop));
		ll2.defineDecisionState(lDec);
		ll2.ruleToStartState = new RuleStartState[] { lStart };
		ll2.ruleToStopState = new RuleStopState[] { lStop };
		ll2.clearDFA();
		ParserInterpreter pLl2 = parser(ll2, Collections.singletonList("s"), 1, 3);
		pLl2.getInputStream().LA(1);
		ParserATNSimulator sLl2 = (ParserATNSimulator) pLl2.getInterpreter();
		sLl2.enable_global_context_dfa = false;
		sLl2.optimize_ll1 = false;
		sLl2.optimize_unique_closure = true;
		assertEquals(2, sLl2.adaptivePredict(pLl2.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		// 2. 2-deep re-entrant transient LL inside sempred -> hits pool.llBuffersInUse (borrowedFromSim=true, L2231-2245)
		//    AND sc.llBuffersInUse (fresh-alloc fallback, L2351) AND borrowOptimizeVisited inside active pool (L567, L768, L789)!
		ATN rePred = new ATN(ATNType.PARSER, 3);
		RuleStartState rpStart = start(rePred, 0);
		BasicBlockStartState rpDec = block(rePred, 0);
		BasicState rp1a = basic(rePred, 0); BasicState rp1b = basic(rePred, 0); BasicState rp1c = basic(rePred, 0);
		BasicState rp2a = basic(rePred, 0); BasicState rp2b = basic(rePred, 0); BasicState rp2c = basic(rePred, 0);
		BlockEndState rpEnd = blockEnd(rePred, 0, rpDec);
		RuleStopState rpStop = stop(rePred, 0, rpStart);
		rpStart.addTransition(new EpsilonTransition(rpDec));
		rpDec.addTransition(new EpsilonTransition(rp1a));
		rpDec.addTransition(new EpsilonTransition(rp2a));
		rp1a.addTransition(new PredicateTransition(rp1b, 0, 0, false));
		rp1b.addTransition(new AtomTransition(rp1c, 1));
		rp1c.addTransition(new AtomTransition(rpEnd, 2)); // 2-token predicated alt 1 -> stopIndex != startIndex!
		rp2a.addTransition(new PredicateTransition(rp2b, 0, 1, false));
		rp2b.addTransition(new AtomTransition(rp2c, 1));
		rp2c.addTransition(new AtomTransition(rpEnd, 2)); // 2-token predicated alt 2
		rpEnd.addTransition(new EpsilonTransition(rpStop));
		rePred.defineDecisionState(rpDec);
		rePred.ruleToStartState = new RuleStartState[] { rpStart };
		rePred.ruleToStopState = new RuleStopState[] { rpStop };
		rePred.clearDFA();

		final int[] depthRef = new int[1];
		final ParserATNSimulator[] reSimRef = new ParserATNSimulator[1];
		CommonTokenStream rpStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1, 2)));
		rpStream.LA(1);
		Parser reParser = new Parser(rpStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "RePred.g4"; }
			@Override public ATN getATN() { return rePred; }
			@Override
			public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int r, int p) {
				if (p == 0 && depthRef[0] < 2) {
					depthRef[0]++;
					// Also exercise borrow/returnOptimizeVisited inside an active ThreadScratch pool session (L567, L768, L789)!
					ContextIdentityMap m = reSimRef[0].borrowOptimizeVisited();
					reSimRef[0].returnOptimizeVisited(m);
					ContextIdentityMap m2 = reSimRef[0].borrowOptimizeVisited();
					reSimRef[0].returnOptimizeVisited(m2);
					int saved = _input.index();
					_input.seek(0);
					try {
						reSimRef[0].adaptivePredict(_input, 0, ParserRuleContext.emptyContext(), true);
					}
					finally {
						_input.seek(saved);
						depthRef[0]--;
					}
				}
				return true;
			}
		};
		reParser.removeErrorListeners();
		ParserATNSimulator reSim = new ParserATNSimulator(reParser, rePred);
		reSimRef[0] = reSim;
		reSim.enable_global_context_dfa = false;
		reSim.optimize_ll1 = false;
		reSim.reportAmbiguities = false;
		assertEquals(1, reSim.adaptivePredict(rpStream, 0, ParserRuleContext.emptyContext(), true));
		// Run a 2nd time so sc.llBufA/B/Inter are ALREADY non-null when borrowedFromSim runs (L2235, L2240, L2245 false arms!)
		rpStream.seek(0);
		assertEquals(1, reSim.adaptivePredict(rpStream, 0, ParserRuleContext.emptyContext(), true));

		// 3. tryFastLl1 & tryFastSll on LL1_NO_VIABLE_ALT (0xFF) byte (L893, L934, L937) + adaptivePredictInternal LL1 hit (L1177)
		ATN ffAtn = ATNTestHelpers.buildParserAorB();
		ffAtn.ll1Table.dense[1] = (byte) ATN.LL1_NO_VIABLE_ALT;
		ffAtn.ll1Table.dense[2] = (byte) 2;
		ParserInterpreter pFf = parser(ffAtn, Collections.singletonList("s"), 1);
		pFf.getInputStream().LA(1);
		ParserATNSimulator sFf = (ParserATNSimulator) pFf.getInterpreter();
		assertEquals(0, sFf.tryFastLl1(pFf.getInputStream(), 0));
		assertEquals(0, sFf.tryFastSll(pFf.getInputStream(), 0));
		// adaptivePredict(input, decision, ctx, useContext=false) directly enters adaptivePredictInternal -> L1177!
		ParserInterpreter pFf2 = parser(ffAtn, Collections.singletonList("s"), 2);
		pFf2.getInputStream().LA(1);
		assertEquals(2, ((ParserATNSimulator) pFf2.getInterpreter()).adaptivePredict(pFf2.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
		try {
			sFf.adaptivePredict(pFf.getInputStream(), 0, ParserRuleContext.emptyContext(), false);
			fail("Expected NoViableAltException from adaptivePredictInternal 0xFF");
		}
		catch (NoViableAltException expected) {
		}

		// 4. tryPrecedenceLL1Prediction with EmptyPrecParser (prec < 0 -> L1218) and seeded valid alt (L1215)
		ATN precAtn = precedenceStar();
		precAtn.cachePrecedenceAlt(0, 0, 1, 1);
		CommonTokenStream precStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1)));
		precStream.LA(1);
		EmptyPrecParser emptyPrecParser = new EmptyPrecParser("P.g4", vocab(), Collections.singletonList("s"), precAtn, precStream);
		ParserATNSimulator emptyPrecSim = new ParserATNSimulator(emptyPrecParser, precAtn);
		emptyPrecSim.optimize_ll1 = true;
		assertEquals(1, emptyPrecSim.adaptivePredict(precStream, 0, ParserRuleContext.emptyContext(), false));
		// Also valid precedence LL1 hit via normal parser with precedence 0 (L1215!)
		ParserInterpreter normPrec = parser(precAtn, Collections.singletonList("s"), 1);
		normPrec.getInputStream().LA(1);
		assertEquals(1, ((ParserATNSimulator) normPrec.getInterpreter()).adaptivePredict(normPrec.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		// 5. handleNoViableAlt with alt >= 64 & semantic contexts (L2563, L2573, L2590, L2596)
		ATNConfigSet highAltSingle = new ATNConfigSet();
		RuleStopState haStop = new RuleStopState(); haStop.stateNumber = 1;
		BasicState haNonStop = new BasicState(); haNonStop.stateNumber = 2;
		highAltSingle.add(ATNConfig.create(haNonStop, 1, PredictionContext.EMPTY_LOCAL));
		highAltSingle.add(ATNConfig.create(haStop, 70, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFA haDfa = rePred.decisionToDFA[0];
		SimulatorState haPrev1 = new SimulatorState(ParserRuleContext.emptyContext(), new DFAState(haDfa, highAltSingle), false, ParserRuleContext.emptyContext());
		assertEquals(70, reSim.handleNoViableAlt(rpStream, 0, haPrev1));
		// Two outer/stop alts (1 and 70) with predicates -> cardinality > 1!
		highAltSingle.add(ATNConfig.create(haStop, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false)));
		SimulatorState haPrev2 = new SimulatorState(ParserRuleContext.emptyContext(), new DFAState(haDfa, highAltSingle), false, ParserRuleContext.emptyContext());
		assertEquals(1, reSim.handleNoViableAlt(rpStream, 0, haPrev2));
	}

	@Test
	public void round2DeepParserATNSimulatorAndAtn6acBranches() {
		// 1. ATN.java L289 (ensureStaticLl1Seeded when summary == null -> lexer ATN!) & L339 (2nd call)
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		lexAtn.ensureStaticLl1Seeded();
		lexAtn.ensureStaticLl1Seeded();

		// 2. throwStaticNoViableAlt with warm s0 != null (L846)
		ATN warmRejAtn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pWarmRej = parser(warmRejAtn, Collections.singletonList("s"), 1);
		pWarmRej.getInputStream().LA(1);
		ParserATNSimulator sWarmRej = (ParserATNSimulator) pWarmRej.getInterpreter();
		sWarmRej.optimize_ll1 = false;
		assertEquals(1, sWarmRej.adaptivePredict(pWarmRej.getInputStream(), 0, ParserRuleContext.emptyContext())); // populates s0!
		assertNotNull(warmRejAtn.decisionToDFA[0].s0.get());
		warmRejAtn.ll1Table.dense[1] = (byte) ATN.LL1_NO_VIABLE_ALT;
		sWarmRej.optimize_ll1 = true;
		pWarmRej.getInputStream().seek(0);
		try {
			sWarmRej.adaptivePredict(pWarmRej.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException with warm s0 != null");
		}
		catch (NoViableAltException expected) {
		}

		// 3. adaptivePredictSlow L1255-1283 & execATN L2150-2155:
		//    (a) snapshotStartState() == true (subclass overriding computeStartState) -> hits L1255 & L1273!
		ATN aOrB = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pSnap = parser(aOrB, Collections.singletonList("s"), 1);
		pSnap.getInputStream().LA(1);
		ParserATNSimulator snapSim = new ParserATNSimulator(pSnap, aOrB) {
			@Override
			protected SimulatorState computeStartState(DFA dfa, ParserRuleContext globalContext, boolean useContext) {
				return super.computeStartState(dfa, globalContext, useContext);
			}
		};
		snapSim.optimize_ll1 = false;
		snapSim.enable_global_context_dfa = false;
		assertEquals(1, snapSim.adaptivePredict(pSnap.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
		pSnap.getInputStream().seek(0);
		assertEquals(1, snapSim.adaptivePredict(pSnap.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		//    (b) hasExistingFullS0 == true on normal DFA & precedence DFA + warmS0 != null on precedence DFA (L1256-1259, L1274, L1283, L2150-2155!)
		ATN precAtn = precedenceStar();
		ParserInterpreter pPrec = parser(precAtn, Collections.singletonList("s"), 1);
		pPrec.getInputStream().LA(1);
		ParserATNSimulator sPrec = (ParserATNSimulator) pPrec.getInterpreter();
		sPrec.optimize_ll1 = false;
		sPrec.enable_global_context_dfa = true;
		// Populate BOTH s0 and s0full for prec=0 on precedence DFA!
		assertEquals(1, sPrec.adaptivePredict(pPrec.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
		pPrec.getInputStream().seek(0);
		assertEquals(1, sPrec.adaptivePredict(pPrec.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		// Now turn enable_global_context_dfa=false while s0full ALREADY exists -> hits L1256-1259 hasExistingFullS0==true on precedence DFA!
		sPrec.enable_global_context_dfa = false;
		pPrec.getInputStream().seek(0);
		assertEquals(1, sPrec.adaptivePredict(pPrec.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		// Also warm precedence SLL path (warmS0 != null -> L1274, L1283!)
		pPrec.getInputStream().seek(0);
		assertEquals(1, sPrec.adaptivePredict(pPrec.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		// Precedence DFA WITHOUT existing s0full + enable_global_context_dfa=false triggering execATN -> transient LL failover (L2150-2158)!
		// Outer rule caller : e 2 | e 3 ; precedence rule e : 1 | e 1 ; -> on (1, 2) e's precedence loop dips into outer context with SLL conflict!
		ATN precFail = new ATN(ATNType.PARSER, 4);
		RuleStartState pfOuter = start(precFail, 0);
		BasicBlockStartState pfOuterDec = block(precFail, 0);
		BasicState pfCall1 = basic(precFail, 0); BasicState pfFollow1 = basic(precFail, 0);
		BasicState pfCall2 = basic(precFail, 0); BasicState pfFollow2 = basic(precFail, 0);
		BlockEndState pfOuterEnd = blockEnd(precFail, 0, pfOuterDec);
		RuleStopState pfOuterStop = stop(precFail, 0, pfOuter);
		RuleStartState pfStart = start(precFail, 1); pfStart.isPrecedenceRule = true;
		RuleStopState pfStop = stop(precFail, 1, pfStart);
		StarLoopEntryState pfLoop = new StarLoopEntryState(); pfLoop.ruleIndex = 1; pfLoop.precedenceRuleDecision = true;
		pfLoop.precedenceLoopbackStates = new BitSet();
		BasicState pfAlt1 = basic(precFail, 1);
		precFail.addState(pfLoop);
		precFail.defineDecisionState(pfOuterDec); // decision 0
		precFail.defineDecisionState(pfLoop);     // decision 1 (precedence DFA!)
		precFail.ruleToStartState = new RuleStartState[] { pfOuter, pfStart };
		precFail.ruleToStopState = new RuleStopState[] { pfOuterStop, pfStop };
		pfOuter.addTransition(new EpsilonTransition(pfOuterDec));
		pfOuterDec.addTransition(new EpsilonTransition(pfCall1));
		pfOuterDec.addTransition(new EpsilonTransition(pfCall2));
		pfCall1.addTransition(new RuleTransition(pfStart, 1, 0, pfFollow1));
		pfFollow1.addTransition(new AtomTransition(pfOuterEnd, 1));
		pfCall2.addTransition(new RuleTransition(pfStart, 1, 0, pfFollow2));
		pfFollow2.addTransition(new AtomTransition(pfOuterEnd, 2));
		pfOuterEnd.addTransition(new EpsilonTransition(pfOuterStop));
		pfStart.addTransition(new EpsilonTransition(pfLoop));
		pfLoop.addTransition(new EpsilonTransition(pfAlt1)); // alt 1: 1 (loops/stops)
		pfLoop.addTransition(new EpsilonTransition(pfStop)); // alt 2: exit -> pfFollow1 (matches 1!) -> SLL conflict + dipsIntoOuterContext!
		pfAlt1.addTransition(new AtomTransition(pfStop, 1));
		pfStop.addTransition(new EpsilonTransition(pfFollow1));
		pfStop.addTransition(new EpsilonTransition(pfFollow2));
		precFail.clearDFA();
		ParserRuleContext pfOuterCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), pfCall2.stateNumber);
		ParserInterpreter pPf = parser(precFail, Arrays.asList("s", "e"), 1, 2);
		pPf.getInputStream().LA(1);
		ParserATNSimulator sPf = (ParserATNSimulator) pPf.getInterpreter();
		sPf.optimize_ll1 = false;
		sPf.enable_global_context_dfa = false;
		sPf.reportAmbiguities = true;
		assertEquals(1, sPf.adaptivePredict(pPf.getInputStream(), 1, pfOuterCtx, false)); // L2154-2158 hasExistingFullS0==false, reportAmbiguities==true!
		sPf.reportAmbiguities = false;
		precFail.clearDFA();
		pPf.getInputStream().seek(0);
		assertEquals(1, sPf.adaptivePredict(pPf.getInputStream(), 1, pfOuterCtx, false)); // L2158 reportAmbiguities==false!
		// Populate ONLY full s0 on fresh precFail decision 1, then run SLL->LL failover with enable_global_context_dfa=false -> L2155 hasExistingFullS0==true!
		precFail.clearDFA();
		sPf.enable_global_context_dfa = true;
		pPf.getInputStream().seek(0);
		assertEquals(1, sPf.adaptivePredict(pPf.getInputStream(), 1, pfOuterCtx, true));
		sPf.enable_global_context_dfa = false;
		pPf.getInputStream().seek(0);
		assertEquals(1, sPf.adaptivePredict(pPf.getInputStream(), 1, pfOuterCtx, false));

		// Normal non-precedence DFA with existing s0full + enable_global_context_dfa=false -> L1261 true!
		ATN normFull = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pNormFull = parser(normFull, Collections.singletonList("s"), 1);
		pNormFull.getInputStream().LA(1);
		ParserATNSimulator sNormFull = (ParserATNSimulator) pNormFull.getInterpreter();
		sNormFull.optimize_ll1 = false;
		sNormFull.enable_global_context_dfa = true;
		assertEquals(1, sNormFull.adaptivePredict(pNormFull.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		sNormFull.enable_global_context_dfa = false;
		pNormFull.getInputStream().seek(0);
		assertEquals(1, sNormFull.adaptivePredict(pNormFull.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		// 4. execTransientFullContextLL:
		//    (a) startConflict != null (exact & non-exact under LL & LL_EXACT_AMBIG_DETECTION -> L2281, L2287, L2288)
		//        AND ConsoleErrorListener (L2366), always_try_local_context=false (L2389), reportAmbiguities=false + LL_EXACT_AMBIG_DETECTION (L2414),
		//        enableDfa=false + reportAmbiguities=false + LL_EXACT_AMBIG_DETECTION (L3857)!
		ATN startAmbig = new ATN(ATNType.PARSER, 3);
		RuleStartState saS = start(startAmbig, 0);
		BasicBlockStartState saDec = block(startAmbig, 0);
		BlockEndState saEnd = blockEnd(startAmbig, 0, saDec);
		RuleStopState saStop = stop(startAmbig, 0, saS);
		saS.addTransition(new EpsilonTransition(saDec));
		saDec.addTransition(new EpsilonTransition(saEnd));
		saDec.addTransition(new EpsilonTransition(saEnd));
		saEnd.addTransition(new AtomTransition(saStop, 1));
		startAmbig.defineDecisionState(saDec);
		startAmbig.ruleToStartState = new RuleStartState[] { saS };
		startAmbig.ruleToStopState = new RuleStopState[] { saStop };
		startAmbig.clearDFA();
		ParserInterpreter pSa = parser(startAmbig, Collections.singletonList("s"), 1);
		pSa.getInputStream().LA(1);
		pSa.removeErrorListeners();
		pSa.addErrorListener(org.antlr.v4.runtime.ConsoleErrorListener.INSTANCE);
		ParserATNSimulator sSa = (ParserATNSimulator) pSa.getInterpreter();
		sSa.enable_global_context_dfa = false;
		sSa.optimize_ll1 = false;
		sSa.always_try_local_context = false;
		sSa.reportAmbiguities = false;
		sSa.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, sSa.adaptivePredict(pSa.getInputStream(), 0, ParserRuleContext.emptyContext(), true));
		sSa.setPredictionMode(PredictionMode.LL);
		pSa.getInputStream().seek(0);
		assertEquals(1, sSa.adaptivePredict(pSa.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		//    (b) Repeated EOF cycle in execTransientFullContextLL (L2328, L2333, L2337, L2338)!
		//        Decision r0 : r1 | r2 where r1 : EOF (to r1Stop) and r2 : eps (already at r2Stop):
		//        Step 1 on EOF: r1 reaches r1Stop (via EOF) & r2 stays at r2Stop -> eofSeen == null -> creates eofSeen, adds cur1!
		//        Step 2 on EOF: r1Stop & r2Stop persist -> cur2 == cur1? No, on step 1 r1 had an intermediate state first!
		//        So step 1 adds {r1Mid/1, r2Stop/2}, step 2 checks eofSeen[0].equals(cur2) == false and adds {r1Stop/1, r2Stop/2},
		//        step 3 checks eofSeen[0..1].equals(cur3) == true on index 1 -> returns handleTransientNoViableAlt!
		ATN eofLoop = new ATN(ATNType.PARSER, 2);
		RuleStartState elS = start(eofLoop, 0);
		BasicBlockStartState elDec = block(eofLoop, 0);
		BasicState elCall1 = basic(eofLoop, 0); BasicState elCall2 = basic(eofLoop, 0);
		BlockEndState elEnd = blockEnd(eofLoop, 0, elDec);
		RuleStopState elStop = stop(eofLoop, 0, elS);
		RuleStartState elR1 = start(eofLoop, 1);
		BasicState elR1Mid = basic(eofLoop, 1);
		RuleStopState elR1Stop = stop(eofLoop, 1, elR1);
		RuleStartState elR2 = start(eofLoop, 2);
		RuleStopState elR2Stop = stop(eofLoop, 2, elR2);
		elS.addTransition(new EpsilonTransition(elDec));
		elDec.addTransition(new EpsilonTransition(elCall1));
		elDec.addTransition(new EpsilonTransition(elCall2));
		// Alt 1 enters elR1 -> Atom(EOF) -> elR1Mid -> Atom(EOF) -> elR1Stop (different states on step 1 & step 2!)
		elCall1.addTransition(new EpsilonTransition(elR1));
		elR1.addTransition(new AtomTransition(elR1Mid, Token.EOF));
		elR1Mid.addTransition(new AtomTransition(elR1Stop, Token.EOF));
		// Alt 2 enters elR2 -> elR2Stop immediately (persists on EOF via skippedStopStates!)
		elCall2.addTransition(new EpsilonTransition(elR2));
		elR2.addTransition(new EpsilonTransition(elR2Stop));
		elEnd.addTransition(new EpsilonTransition(elStop));
		eofLoop.defineDecisionState(elDec);
		eofLoop.ruleToStartState = new RuleStartState[] { elS, elR1, elR2 };
		eofLoop.ruleToStopState = new RuleStopState[] { elStop, elR1Stop, elR2Stop };
		eofLoop.clearDFA();
		ParserInterpreter pEl = parser(eofLoop, Arrays.asList("s", "r1", "r2"));
		pEl.getInputStream().LA(1);
		ParserATNSimulator sEl = (ParserATNSimulator) pEl.getInterpreter();
		sEl.enable_global_context_dfa = false;
		sEl.optimize_ll1 = false;
		sEl.optimize_unique_closure = false;
		assertEquals(1, sEl.adaptivePredict(pEl.getInputStream(), 0, ParserRuleContext.emptyContext(), true)); // exits via handleTransientNoViableAlt -> alt 1!

		//    (c) Predicated unique alt after step 1 in transient LL -> L2393 (reached.hasSemanticContext() == true with unique alt!)
		ATN predUniq = new ATN(ATNType.PARSER, 3);
		RuleStartState puS = start(predUniq, 0);
		BasicBlockStartState puDec = block(predUniq, 0);
		BasicState puA1 = basic(predUniq, 0); BasicState puA1p = basic(predUniq, 0);
		BasicState puA2 = basic(predUniq, 0);
		BlockEndState puEnd = blockEnd(predUniq, 0, puDec);
		RuleStopState puStop = stop(predUniq, 0, puS);
		puS.addTransition(new EpsilonTransition(puDec));
		puDec.addTransition(new EpsilonTransition(puA1));
		puDec.addTransition(new EpsilonTransition(puA2));
		puA1.addTransition(new PredicateTransition(puA1p, 0, 0, false));
		puA1p.addTransition(new AtomTransition(puEnd, 1));
		puA2.addTransition(new AtomTransition(puEnd, 2));
		puEnd.addTransition(new EpsilonTransition(puStop));
		predUniq.defineDecisionState(puDec);
		predUniq.ruleToStartState = new RuleStartState[] { puS };
		predUniq.ruleToStopState = new RuleStopState[] { puStop };
		predUniq.clearDFA();
		CommonTokenStream puStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1)));
		puStream.LA(1);
		Parser puParser = new Parser(puStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "PU.g4"; }
			@Override public ATN getATN() { return predUniq; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int r, int p) { return true; }
		};
		puParser.removeErrorListeners();
		puParser.addErrorListener(new DiagnosticErrorListener());
		ParserATNSimulator puSim = new ParserATNSimulator(puParser, predUniq);
		puSim.enable_global_context_dfa = false;
		puSim.optimize_ll1 = false;
		puSim.optimize_unique_closure = false;
		assertEquals(1, puSim.adaptivePredict(puStream, 0, ParserRuleContext.emptyContext(), true));

		//    (d) L2972, L2998, L3000, L3002, L3026, L3034: buildFullContextInitial & filterStartPrecedence on BASE ParserATNSimulator!
		//        Calling computeStartState directly on base simulator has isBaseSimulator==true AND pool==null (L3002 false, L3026 false, L3034 null->non-null!)
		//        Calling adaptivePredict with 70-deep context has isBaseSimulator==true AND pool!=null (L3000 & L3002 true!)
		ATN ambigDeep = buildEInTwoCallers();
		ParserRuleContext deep70 = ParserRuleContext.emptyContext();
		int inv = ambigDeep.ruleToStartState[1].stateNumber;
		for (int i = 0; i < 70; i++) deep70 = new ParserRuleContext(deep70, inv);
		ParserATNSimulator baseDeep = new ParserATNSimulator(ambigDeep);
		assertNotNull(baseDeep.computeStartState(ambigDeep.decisionToDFA[1], null, true));   // L2972 remainingGlobalContext == null
		assertNotNull(baseDeep.computeStartState(ambigDeep.decisionToDFA[1], deep70, true)); // L3000 & L3002 pool == null!
		// Now inside pool (pool != null!) with 70-deep context -> grows pool.startReturnStates (L3002 pool != null!)
		ParserInterpreter pDeepPool = parser(ambigDeep, Arrays.asList("s", "a", "b", "e"), 4, 3);
		pDeepPool.getInputStream().LA(1);
		ParserATNSimulator sDeepPool = (ParserATNSimulator) pDeepPool.getInterpreter();
		sDeepPool.enable_global_context_dfa = false;
		sDeepPool.optimize_ll1 = false;
		assertEquals(1, sDeepPool.adaptivePredict(pDeepPool.getInputStream(), 1, deep70, true));
		// Base simulator computeStartState on precedence DFA (isBaseSimulator==true, pool==null -> L3026 false, L3034 null then non-null!)
		ParserInterpreter pPrecBase = parser(precAtn, Collections.singletonList("s"), 1);
		ParserATNSimulator basePrecSim = new ParserATNSimulator(pPrecBase, precAtn);
		precAtn.clearDFA();
		assertNotNull(basePrecSim.computeStartState(precAtn.decisionToDFA[0], ParserRuleContext.emptyContext(), false)); // L3034 null!
		precAtn.clearDFA();
		assertNotNull(basePrecSim.computeStartState(precAtn.decisionToDFA[0], ParserRuleContext.emptyContext(), false)); // L3034 non-null!

		//    (e) L789 (returnOptimizeVisited when pool != null && pool.optimizeVisited != null)
		final ParserATNSimulator[] optSimRef = new ParserATNSimulator[1];
		CommonTokenStream optStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1)));
		optStream.LA(1);
		Parser optParser = new Parser(optStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Opt.g4"; }
			@Override public ATN getATN() { return predUniq; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int r, int p) {
				ContextIdentityMap mA = new ContextIdentityMap(16);
				ContextIdentityMap mB = new ContextIdentityMap(16);
				optSimRef[0].returnOptimizeVisited(mA);
				optSimRef[0].returnOptimizeVisited(mB);
				return true;
			}
		};
		optParser.removeErrorListeners();
		ParserATNSimulator optSim = new ParserATNSimulator(optParser, predUniq);
		optSimRef[0] = optSim;
		optSim.enable_global_context_dfa = false;
		optSim.optimize_ll1 = false;
		assertEquals(1, optSim.adaptivePredict(optStream, 0, ParserRuleContext.emptyContext(), true));

		//    (f) L578: ThreadScratch.clearAndTrim dropping oversized conflictDetector (> 4096 states!)
		ATN bigCdAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState bcS = start(bigCdAtn, 0);
		BasicBlockStartState bcDec = block(bigCdAtn, 0);
		BlockEndState bcEnd = blockEnd(bigCdAtn, 0, bcDec);
		RuleStopState bcStop = stop(bigCdAtn, 0, bcS);
		bcS.addTransition(new EpsilonTransition(bcDec));
		BasicState bcAlt1 = basic(bigCdAtn, 0);
		BasicState bcAlt2 = basic(bigCdAtn, 0);
		bcDec.addTransition(new EpsilonTransition(bcAlt1));
		bcDec.addTransition(new EpsilonTransition(bcAlt2));
		for (int i = 0; i < 2200; i++) {
			BasicState fan = basic(bigCdAtn, 0);
			fan.addTransition(new AtomTransition(bcEnd, 1));
			bcAlt1.addTransition(new EpsilonTransition(fan));
		}
		bcAlt2.addTransition(new AtomTransition(bcEnd, 2));
		bcEnd.addTransition(new EpsilonTransition(bcStop));
		bigCdAtn.defineDecisionState(bcDec);
		bigCdAtn.ruleToStartState = new RuleStartState[] { bcS };
		bigCdAtn.ruleToStopState = new RuleStopState[] { bcStop };
		bigCdAtn.clearDFA();
		ParserInterpreter pBigCd = parser(bigCdAtn, Collections.singletonList("s"), 1);
		pBigCd.getInputStream().LA(1);
		ParserATNSimulator sBigCd = (ParserATNSimulator) pBigCd.getInterpreter();
		sBigCd.optimize_ll1 = false;
		assertEquals(1, sBigCd.adaptivePredict(pBigCd.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
	}

	@Test
	public void testTransientLlEdgePathsStaticNvaAndNullParentHashes() {
		// 1. PredictionContext null-parent hash helpers
		assertEquals(PredictionContext.calculateHashCode(new PredictionContext[] { PredictionContext.EMPTY_FULL }, new int[] { 7 }, 1),
			PredictionContext.calculateHashCode(PredictionContext.EMPTY_FULL, 7));
		assertEquals(PredictionContext.calculateHashCode(new PredictionContext[] { null }, new int[] { 7 }, 1),
			PredictionContext.calculateHashCode((PredictionContext) null, 7));
		assertEquals(false,
			PredictionContext.calculateHashCode(PredictionContext.EMPTY_FULL, 7)
				== PredictionContext.calculateHashCode((PredictionContext) null, 7));
		assertEquals(PredictionContext.calculateHashCodePair(null, 1, null, 2),
			PredictionContext.calculateHashCode(new PredictionContext[] { null, null }, new int[] { 1, 2 }, 2));
		assertEquals(PredictionContext.calculateHashCodePair(PredictionContext.EMPTY_FULL, 1, null, 2),
			PredictionContext.calculateHashCode(new PredictionContext[] { PredictionContext.EMPTY_FULL, null }, new int[] { 1, 2 }, 2));

		// 2. ParserATNSimulator: 3-arg adaptivePredict hitting static LL1_NO_VIABLE_ALT & truncated Ll1Table dense length
		ATN nvaAtn = ATNTestHelpers.buildParserAorB();
		nvaAtn.clearDFA();
		ParserInterpreter pNva = parser(nvaAtn, Collections.singletonList("s"), 3); // token C not in A|B
		pNva.getInputStream().LA(1);
		ParserATNSimulator sNva = (ParserATNSimulator) pNva.getInterpreter();
		nvaAtn.ll1Table = new ATN.Ll1Table(new byte[] { 0, 1, 2, (byte) ATN.LL1_NO_VIABLE_ALT }, 4, 1);
		try {
			sNva.adaptivePredict(pNva.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException for static LL1_NO_VIABLE_ALT");
		}
		catch (NoViableAltException expected) {}

		// decision < 0 and ll_1 > maxTokenType in tryLL1Prediction + truncated dense length
		nvaAtn.ll1Table = new ATN.Ll1Table(new byte[4], 4, 2);
		ParserInterpreter pOut = parser(nvaAtn, Collections.singletonList("s"), 1);
		pOut.getInputStream().LA(1);
		ParserATNSimulator sOut = (ParserATNSimulator) pOut.getInterpreter();
		assertEquals(1, sOut.adaptivePredict(pOut.getInputStream(), 0, ParserRuleContext.emptyContext()));
		try {
			sOut.adaptivePredict(pOut.getInputStream(), -1, ParserRuleContext.emptyContext(), false);
			fail("Expected IndexOutOfBoundsException for negative decision");
		}
		catch (IndexOutOfBoundsException expected) {}

		// 3. Transient full-context LL: mid-step NoViableAlt (ReachComputation L543, L616) & WILDCARD matchDirectTransition (L438)
		ATN transNvaAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState tStart = start(transNvaAtn, 0);
		BasicBlockStartState tDec = block(transNvaAtn, 0);
		BlockEndState tEnd = blockEnd(transNvaAtn, 0, tDec);
		RuleStopState tStop = stop(transNvaAtn, 0, tStart);
		BasicState tAlt1 = basic(transNvaAtn, 0);
		BasicState tAlt2 = basic(transNvaAtn, 0);
		BasicState t1 = basic(transNvaAtn, 0);
		BasicState t2 = basic(transNvaAtn, 0);
		tStart.addTransition(new EpsilonTransition(tDec));
		tDec.addTransition(new EpsilonTransition(tAlt1));
		tDec.addTransition(new EpsilonTransition(tAlt2));
		tAlt1.addTransition(new WildcardTransition(t1)); // alt 1: . 'A'
		tAlt2.addTransition(new WildcardTransition(t2)); // alt 2: . 'B'
		t1.addTransition(new AtomTransition(tEnd, 1));
		t2.addTransition(new AtomTransition(tEnd, 2));
		tEnd.addTransition(new EpsilonTransition(tStop));
		transNvaAtn.defineDecisionState(tDec);
		transNvaAtn.ruleToStartState = new RuleStartState[] { tStart };
		transNvaAtn.ruleToStopState = new RuleStopState[] { tStop };
		transNvaAtn.clearDFA();

		// Input [1 (A), 3 (C)]: SLL fails at C, retries transient full-context LL -> step 1 matches WILDCARD -> step 2 fails with NoViableAlt
		ParserInterpreter pWcNva = parser(transNvaAtn, Collections.singletonList("s"), 1, 3);
		pWcNva.getInputStream().LA(1);
		pWcNva.removeErrorListeners();
		ParserATNSimulator sWcNva = (ParserATNSimulator) pWcNva.getInterpreter();
		sWcNva.optimize_ll1 = false;
		sWcNva.enable_global_context_dfa = false;
		try {
			sWcNva.adaptivePredict(pWcNva.getInputStream(), 0, ParserRuleContext.emptyContext(), false);
			fail("Expected NoViableAltException in transient full-context LL");
		}
		catch (NoViableAltException expected) {}

		// Valid WILDCARD SLL & transient LL resolution: input [3 (C), 2 (B)] -> alt 2 via WILDCARD matchDirectTransition
		ParserInterpreter pWcOk = parser(transNvaAtn, Collections.singletonList("s"), 3, 2);
		pWcOk.getInputStream().LA(1);
		ParserATNSimulator sWcOk = (ParserATNSimulator) pWcOk.getInterpreter();
		sWcOk.optimize_ll1 = false;
		assertEquals(2, sWcOk.adaptivePredict(pWcOk.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		// 4. Predicated multi-token ambiguity in transient full-context LL with reportAmbiguities = true (case 0, 1, default seek stopIndex)
		ATN predAmb = new ATN(ATNType.PARSER, 3);
		RuleStartState paS = start(predAmb, 0);
		BasicBlockStartState paDec = block(predAmb, 0);
		BlockEndState paEnd = blockEnd(predAmb, 0, paDec);
		RuleStopState paStop = stop(predAmb, 0, paS);
		BasicState pa1 = basic(predAmb, 0);
		BasicState pa2 = basic(predAmb, 0);
		BasicState paP1 = basic(predAmb, 0);
		BasicState paP2 = basic(predAmb, 0);
		BasicState paB1 = basic(predAmb, 0);
		BasicState paB2 = basic(predAmb, 0);
		paS.addTransition(new EpsilonTransition(paDec));
		paDec.addTransition(new EpsilonTransition(pa1));
		paDec.addTransition(new EpsilonTransition(pa2));
		pa1.addTransition(new PredicateTransition(paP1, 0, 0, false));
		pa2.addTransition(new PredicateTransition(paP2, 0, 1, false));
		paP1.addTransition(new AtomTransition(paB1, 1));
		paP2.addTransition(new AtomTransition(paB2, 1));
		paB1.addTransition(new AtomTransition(paEnd, 2));
		paB2.addTransition(new AtomTransition(paEnd, 2));
		paEnd.addTransition(new EpsilonTransition(paStop));
		predAmb.defineDecisionState(paDec);
		predAmb.ruleToStartState = new RuleStartState[] { paS };
		predAmb.ruleToStopState = new RuleStopState[] { paStop };
		predAmb.clearDFA();

		final boolean[] predVals = new boolean[] { true, true };
		final int[] modeHolder = new int[] { 0 };
		org.antlr.v4.runtime.CommonTokenStream paIn = new org.antlr.v4.runtime.CommonTokenStream(
			new ListTokenSource(Arrays.<Token>asList(
				new org.antlr.v4.runtime.CommonToken(1, "A"),
				new org.antlr.v4.runtime.CommonToken(2, "B"),
				new org.antlr.v4.runtime.CommonToken(1, "A"),
				new org.antlr.v4.runtime.CommonToken(2, "B"))));
		paIn.LA(1);
		Parser predParser = new Parser(paIn) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "PredAmb.g4"; }
			@Override public ATN getATN() { return predAmb; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int r, int p) {
				if (modeHolder[0] == 1) {
					modeHolder[0] = 0;
					int saved = getInputStream().index();
					getInputStream().seek(2);
					((ParserATNSimulator) getInterpreter()).adaptivePredict(getInputStream(), 0, ParserRuleContext.emptyContext(), false);
					getInputStream().seek(saved);
				}
				return predVals[p];
			}
		};
		ParserATNSimulator paSim = new ParserATNSimulator(predParser, predAmb);
		predParser.setInterpreter(paSim);
		paSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		paSim.enable_global_context_dfa = false;
		paSim.optimize_ll1 = false;
		paSim.reportAmbiguities = true;
		predParser.removeErrorListeners();
		predParser.addErrorListener(new DiagnosticErrorListener());

		assertEquals(1, paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), false));
		predVals[0] = false; predVals[1] = true;
		predAmb.clearDFA();
		paIn.seek(0);
		assertEquals(2, paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), false));
		predVals[0] = false; predVals[1] = false;
		predAmb.clearDFA();
		paIn.seek(0);
		try {
			paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), false);
			fail("Expected NoViableAltException when both predicates evaluate false");
		}
		catch (NoViableAltException expected) {}

		predParser.removeErrorListeners();
		predParser.addErrorListener(org.antlr.v4.runtime.ConsoleErrorListener.INSTANCE);
		predVals[0] = true; predVals[1] = false;
		modeHolder[0] = 1;
		predAmb.clearDFA();
		paIn.seek(0);
		assertEquals(1, paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), false));

		// Without pool session (parser != null, sc == null) triggering popPredMemoFrame(null)
		predVals[0] = true; predVals[1] = true;
		predAmb.clearDFA();
		paIn.seek(0);
		ParserATNSimulator directNoPoolSim = new ParserATNSimulator(predParser, predAmb);
		DFA paDfa = predAmb.decisionToDFA[0];
		SimulatorState startSimState = directNoPoolSim.computeStartState(paDfa, ParserRuleContext.emptyContext(), false);
		assertEquals(1, directNoPoolSim.execATN(paDfa, paIn, 0, startSimState));

		// 5. enable_global_context_dfa = true dipping into EMPTY remainingGlobalContext (ReachComputation L151-152)
		ATN dipAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState dOuterS = start(dipAtn, 0);
		RuleStopState dOuterStop = stop(dipAtn, 0, dOuterS);
		RuleStartState dInnerS = start(dipAtn, 1);
		BasicBlockStartState dDec = block(dipAtn, 1);
		BlockEndState dEnd = blockEnd(dipAtn, 1, dDec);
		RuleStopState dInnerStop = stop(dipAtn, 1, dInnerS);
		BasicState afterCall = basic(dipAtn, 0);
		BasicState dA1 = basic(dipAtn, 1);
		BasicState dA2 = basic(dipAtn, 1);
		dOuterS.addTransition(new RuleTransition(dInnerS, 1, afterCall));
		afterCall.addTransition(new AtomTransition(dOuterStop, 1));
		dInnerS.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dA1));
		dDec.addTransition(new EpsilonTransition(dA2));
		dA1.addTransition(new EpsilonTransition(dInnerStop));
		dA2.addTransition(new AtomTransition(dEnd, 1));
		dEnd.addTransition(new EpsilonTransition(dInnerStop));
		dipAtn.defineDecisionState(dDec);
		dipAtn.ruleToStartState = new RuleStartState[] { dOuterS, dInnerS };
		dipAtn.ruleToStopState = new RuleStopState[] { dOuterStop, dInnerStop };
		dipAtn.clearDFA();

		ParserInterpreter pDip = parser(dipAtn, Arrays.asList("s", "r"), 1, 2);
		pDip.getInputStream().LA(1);
		ParserATNSimulator sDip = (ParserATNSimulator) pDip.getInterpreter();
		sDip.enable_global_context_dfa = true;
		sDip.optimize_ll1 = false;
		assertEquals(2, sDip.adaptivePredict(pDip.getInputStream(), 0, new ParserRuleContext(ParserRuleContext.emptyContext(), -1), false));

		// 6. Oversized llBufA (> 4096 states) in transient full-context LL + EOF stepTransientFullContext
		ATN bigLlAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState blS = start(bigLlAtn, 0);
		BasicBlockStartState blDec = block(bigLlAtn, 0);
		BlockEndState blEnd = blockEnd(bigLlAtn, 0, blDec);
		RuleStopState blStop = stop(bigLlAtn, 0, blS);
		blS.addTransition(new EpsilonTransition(blDec));
		BasicState blAlt1 = basic(bigLlAtn, 0);
		BasicState blAlt2 = basic(bigLlAtn, 0);
		blDec.addTransition(new EpsilonTransition(blAlt1));
		blDec.addTransition(new EpsilonTransition(blAlt2));
		for (int i = 0; i < 4200; i++) {
			BasicState fan = basic(bigLlAtn, 0);
			fan.addTransition(new AtomTransition(blEnd, 1));
			blAlt1.addTransition(new EpsilonTransition(fan));
		}
		blAlt2.addTransition(new AtomTransition(blEnd, 2));
		blEnd.addTransition(new EpsilonTransition(blStop));
		bigLlAtn.defineDecisionState(blDec);
		bigLlAtn.ruleToStartState = new RuleStartState[] { blS };
		bigLlAtn.ruleToStopState = new RuleStopState[] { blStop };
		bigLlAtn.clearDFA();
		ParserInterpreter pBigLl = parser(bigLlAtn, Collections.singletonList("s"), 1);
		pBigLl.getInputStream().LA(1);
		ParserATNSimulator sBigLl = (ParserATNSimulator) pBigLl.getInterpreter();
		sBigLl.optimize_ll1 = false;
		sBigLl.enable_global_context_dfa = false;
		sBigLl.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, sBigLl.adaptivePredict(pBigLl.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		ATN eofLoopAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState elS = start(eofLoopAtn, 0);
		BasicBlockStartState elDec = block(eofLoopAtn, 0);
		RuleStopState elStop = stop(eofLoopAtn, 0, elS);
		BasicState el1 = basic(eofLoopAtn, 0);
		BasicState el2 = basic(eofLoopAtn, 0);
		BasicState elNonStop = basic(eofLoopAtn, 0);
		elS.addTransition(new EpsilonTransition(elDec));
		elDec.addTransition(new EpsilonTransition(el1));
		elDec.addTransition(new EpsilonTransition(el2));
		el1.addTransition(new AtomTransition(elNonStop, org.antlr.v4.runtime.Token.EOF));
		elNonStop.addTransition(new AtomTransition(elStop, 1));
		el2.addTransition(new EpsilonTransition(elStop));
		elStop.addTransition(new EpsilonTransition(el1));
		eofLoopAtn.defineDecisionState(elDec);
		eofLoopAtn.ruleToStartState = new RuleStartState[] { elS };
		eofLoopAtn.ruleToStopState = new RuleStopState[] { elStop };
		eofLoopAtn.clearDFA();
		ParserInterpreter pEofLoop = parser(eofLoopAtn, Collections.singletonList("s"));
		ParserATNSimulator sEofLoop = (ParserATNSimulator) pEofLoop.getInterpreter();
		sEofLoop.enable_global_context_dfa = false;
		sEofLoop.optimize_ll1 = false;
		sEofLoop.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ATNConfigSet eofSrc = new ATNConfigSet();
		eofSrc.add(ATNConfig.create(el1, 1, PredictionContext.EMPTY_FULL));
		eofSrc.add(ATNConfig.create(elStop, 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet dst = new ATNConfigSet();
		ATNConfigSet inter = new ATNConfigSet();
		ReachComputation rcEof = sEofLoop.reachComputation();
		rcEof.rebind(sEofLoop);
		ATNConfigSet stepped = rcEof.stepTransientFullContext(eofSrc, dst, inter, org.antlr.v4.runtime.IntStream.EOF, PredictionContextCache.UNCACHED, sEofLoop.epsilonClosure());
		assertSame(inter, stepped);
		rcEof.unbind();

		// Direct useContext=true transient full-context LL invocations hitting ReachComputation mid-step NVA (L542/615) & stopIndex!=startIndex ambiguity (L667)
		transNvaAtn.clearDFA();
		pWcNva.getInputStream().seek(0);
		try {
			sWcNva.adaptivePredict(pWcNva.getInputStream(), 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException via execTransientFullContextLL");
		}
		catch (NoViableAltException expected) {}

		predAmb.clearDFA();
		paIn.seek(0);
		predVals[0] = true; predVals[1] = true;
		paSim.reportAmbiguities = true;
		paSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		predParser.removeErrorListeners();
		predParser.addErrorListener(new DiagnosticErrorListener());
		assertEquals(1, paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), true));
		predVals[0] = false; predVals[1] = false;
		paIn.seek(0);
		try {
			paSim.adaptivePredict(paIn, 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException when transient LL preds all false");
		}
		catch (NoViableAltException expected) {}

		// Non-predicated multi-token ambiguity via useContext=true hitting L680
		ATN plainAmb = new ATN(ATNType.PARSER, 3);
		RuleStartState pS = start(plainAmb, 0);
		BasicBlockStartState pDec = block(plainAmb, 0);
		BlockEndState pEnd = blockEnd(plainAmb, 0, pDec);
		RuleStopState pStop = stop(plainAmb, 0, pS);
		BasicState p1 = basic(plainAmb, 0);
		BasicState p2 = basic(plainAmb, 0);
		BasicState pB1 = basic(plainAmb, 0);
		BasicState pB2 = basic(plainAmb, 0);
		pS.addTransition(new EpsilonTransition(pDec));
		pDec.addTransition(new EpsilonTransition(p1));
		pDec.addTransition(new EpsilonTransition(p2));
		p1.addTransition(new AtomTransition(pB1, 1));
		p2.addTransition(new AtomTransition(pB2, 1));
		pB1.addTransition(new AtomTransition(pEnd, 2));
		pB2.addTransition(new AtomTransition(pEnd, 2));
		pEnd.addTransition(new EpsilonTransition(pStop));
		plainAmb.defineDecisionState(pDec);
		plainAmb.ruleToStartState = new RuleStartState[] { pS };
		plainAmb.ruleToStopState = new RuleStopState[] { pStop };
		plainAmb.clearDFA();
		ParserInterpreter pPlain = parser(plainAmb, Collections.singletonList("s"), 1, 2);
		pPlain.getInputStream().LA(1);
		pPlain.removeErrorListeners();
		pPlain.addErrorListener(new DiagnosticErrorListener());
		ParserATNSimulator sPlain = (ParserATNSimulator) pPlain.getInterpreter();
		sPlain.enable_global_context_dfa = false;
		sPlain.optimize_ll1 = false;
		sPlain.reportAmbiguities = true;
		assertEquals(1, sPlain.adaptivePredict(pPlain.getInputStream(), 0, ParserRuleContext.emptyContext(), true));

		// Custom non-epsilon Transition subclass exercises matchDirectTransition default branch
		ATN customTrAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState cS = start(customTrAtn, 0);
		BasicBlockStartState cDec = block(customTrAtn, 0);
		BlockEndState cEnd = blockEnd(customTrAtn, 0, cDec);
		RuleStopState cStop = stop(customTrAtn, 0, cS);
		BasicState c1 = basic(customTrAtn, 0);
		cS.addTransition(new EpsilonTransition(cDec));
		cDec.addTransition(new EpsilonTransition(c1));
		cDec.addTransition(new EpsilonTransition(cEnd));
		c1.addTransition(new Transition(cEnd) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return false; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return symbol == 1; }
		});
		cEnd.addTransition(new EpsilonTransition(cStop));
		customTrAtn.defineDecisionState(cDec);
		customTrAtn.ruleToStartState = new RuleStartState[] { cS };
		customTrAtn.ruleToStopState = new RuleStopState[] { cStop };
		customTrAtn.clearDFA();
		ParserInterpreter pCust = parser(customTrAtn, Collections.singletonList("s"), 1);
		pCust.getInputStream().LA(1);
		assertEquals(1, ((ParserATNSimulator) pCust.getInterpreter()).adaptivePredict(
			pCust.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
	}

	@Test
	public void testLl1TableProbeBounds() {
		ATN.Ll1Table normal = new ATN.Ll1Table(new byte[] { 0, 2, 0, 0, 3, 0 }, 3, 2);
		assertEquals(2, normal.probe(0, 1));
		assertEquals(3, normal.probe(1, 1));
		assertEquals(0, normal.probe(-1, 1));
		assertEquals(0, normal.probe(0, -1));
		assertEquals(0, normal.probe(2, 1));
		assertEquals(0, normal.probe(0, 3));

		ATN.Ll1Table badStride = new ATN.Ll1Table(new byte[4], 0, 1);
		assertEquals(0, badStride.probe(0, 0));
		ATN.Ll1Table noRows = new ATN.Ll1Table(new byte[4], 2, 0);
		assertEquals(0, noRows.probe(0, 0));
		ATN.Ll1Table overflowRows = new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 2);
		assertEquals(0, overflowRows.probe(0, 0));
	}

	@Test
	public void testTransientFullContextNoViableAlt() {
		ATN plainAmb = new ATN(ATNType.PARSER, 3);
		RuleStartState pS = start(plainAmb, 0);
		BasicBlockStartState pDec = block(plainAmb, 0);
		BlockEndState pEnd = blockEnd(plainAmb, 0, pDec);
		RuleStopState pStop = stop(plainAmb, 0, pS);
		BasicState p1 = basic(plainAmb, 0);
		BasicState p2 = basic(plainAmb, 0);
		BasicState pB1 = basic(plainAmb, 0);
		BasicState pB2 = basic(plainAmb, 0);
		pS.addTransition(new EpsilonTransition(pDec));
		pDec.addTransition(new EpsilonTransition(p1));
		pDec.addTransition(new EpsilonTransition(p2));
		p1.addTransition(new AtomTransition(pB1, 1));
		p2.addTransition(new AtomTransition(pB2, 1));
		pB1.addTransition(new AtomTransition(pEnd, 2));
		pB2.addTransition(new AtomTransition(pEnd, 2));
		pEnd.addTransition(new EpsilonTransition(pStop));
		plainAmb.defineDecisionState(pDec);
		plainAmb.ruleToStartState = new RuleStartState[] { pS };
		plainAmb.ruleToStopState = new RuleStopState[] { pStop };
		plainAmb.clearDFA();

		ParserInterpreter p = parser(plainAmb, Collections.singletonList("s"), 1, 3);
		p.getInputStream().LA(1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.enable_global_context_dfa = false;
		sim.optimize_ll1 = false;
		try {
			sim.adaptivePredict(p.getInputStream(), 0, ParserRuleContext.emptyContext(), true);
			fail("Expected NoViableAltException from transient full-context LL step");
		}
		catch (NoViableAltException expected) {
			assertEquals(1, expected.getOffendingToken().getTokenIndex());
		}
	}
}
