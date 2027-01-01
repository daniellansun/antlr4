/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep branch sweep across {@link SemanticContext},
 * {@link ParserATNSimulator}, {@link ParserSimulatorColdSupport},
 * {@link ShadowFullDFA}, {@link ReachComputation},
 * {@link ATNVarint32Deserializer}, {@link ATNSerializer},
 * {@link ATNDeserializer}, {@link ATNDeserializationOptimizer}, and
 * {@link ATNDeserializationColdSupport}.
 */
public class TestCovAtnParserSimAndSerializerBranchesIter5 {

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

	private static final class SimpleParser extends Parser {
		private final ATN atn;
		boolean predResult = true;

		SimpleParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() {
			return new String[] { "<INVALID>", "A", "B", "C", "D" };
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "r0", "r1" };
		}

		@Override
		public String getGrammarFileName() {
			return "Simple.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return predResult;
		}
	}

	@Test
	public void testSemanticContextExhaustiveLatticeAbsorptionAndMergeBranches() {
		SemanticContext.Predicate a = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate b = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate c = new SemanticContext.Predicate(0, 3, false);
		SemanticContext.Predicate d = new SemanticContext.Predicate(0, 4, false);
		SemanticContext.Predicate aDup = new SemanticContext.Predicate(0, 1, false);

		SemanticContext andAC = SemanticContext.and(a, c);
		SemanticContext orAB = SemanticContext.or(a, b);
		SemanticContext orCD = SemanticContext.or(c, d);
		SemanticContext andBD = SemanticContext.and(b, d);

		// L561, L564: b instanceof AND && !(a instanceof AND), with a being OR absorbed by bOps AND non-absorbed!
		assertSame(andAC, SemanticContext.and(orAB, andAC));
		assertTrue(SemanticContext.and(orCD, SemanticContext.and(a, b)) instanceof SemanticContext.AND);
		// L591: b instanceof OR && isAbsorbedBySingle(b.opnds, a, true) + non-absorbed!
		assertSame(a, SemanticContext.and(a, orAB));
		assertTrue(SemanticContext.and(c, orAB) instanceof SemanticContext.AND);

		// L601: a instanceof OR && !(b instanceof OR), b is AND absorbed by aOps!
		assertSame(orAB, SemanticContext.or(orAB, andAC));
		// L605, L608: b instanceof OR && !(a instanceof OR), a is AND absorbed by bOps & non-absorbed!
		assertSame(orAB, SemanticContext.or(andAC, orAB));
		assertTrue(SemanticContext.or(SemanticContext.and(c, d), orAB) instanceof SemanticContext.OR);
		// L635: b instanceof AND && isAbsorbedBySingle(b.opnds, a, false) + non-absorbed!
		assertSame(a, SemanticContext.or(a, andAC));
		assertTrue(SemanticContext.or(b, andAC) instanceof SemanticContext.OR);

		// L892: foldPrecedence for AND (min) and OR (max) in both ascending & descending order!
		SemanticContext.PrecedencePredicate p2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate p5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext andA2 = SemanticContext.and(a, p2);
		SemanticContext andB5 = SemanticContext.and(b, p5);
		assertEquals(SemanticContext.and(andA2, andB5), SemanticContext.and(andB5, andA2));
		SemanticContext orA2 = SemanticContext.or(a, p2);
		SemanticContext orB5 = SemanticContext.or(b, p5);
		assertEquals(SemanticContext.or(orA2, orB5), SemanticContext.or(orB5, orA2));

		// L899: duplicate equal non-identical Predicate in containsLinear (existing != c && hashCode == h && equals).
		assertEquals(andAC, SemanticContext.and(andAC, SemanticContext.and(aDup, c)));
		assertEquals(orAB, SemanticContext.or(orAB, SemanticContext.or(aDup, b)));

		// L787, L791, L879: filterAbsorbed with > 64 operands (droppedArr != null) & multiple absorbed opposite terms!
		SemanticContext bigAnd = a;
		for (int i = 10; i < 82; i++) {
			bigAnd = SemanticContext.and(bigAnd, new SemanticContext.Predicate(0, i, false));
		}
		SemanticContext orSub1 = SemanticContext.or(a, new SemanticContext.Predicate(1, 1, false));
		SemanticContext orSub2 = SemanticContext.or(orSub1, new SemanticContext.Predicate(1, 2, false));
		SemanticContext rhs = SemanticContext.and(orSub1, orSub2);
		SemanticContext bigMerged = SemanticContext.and(bigAnd, rhs);
		assertEquals(bigAnd, bigMerged);

		// Also filterAbsorbed with <= 64 operands (dropMask) where two opposite terms are absorbed by another opposite & by atom!
		SemanticContext orXY = SemanticContext.or(new SemanticContext.Predicate(2, 1, false), new SemanticContext.Predicate(2, 2, false));
		SemanticContext orXYZ = SemanticContext.or(orXY, new SemanticContext.Predicate(2, 3, false));
		SemanticContext small = SemanticContext.and(SemanticContext.and(orXYZ, orXY), SemanticContext.and(andBD, orAB));
		assertNotNull(small);
		// OR-side filterAbsorbed with AND opposites!
		SemanticContext andXY = SemanticContext.and(new SemanticContext.Predicate(3, 1, false), new SemanticContext.Predicate(3, 2, false));
		SemanticContext andXYZ = SemanticContext.and(andXY, new SemanticContext.Predicate(3, 3, false));
		SemanticContext orSmall = SemanticContext.or(SemanticContext.or(andXYZ, andXY), SemanticContext.or(orCD, andAC));
		assertNotNull(orSmall);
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

	private static StaticParserDfaSupport.BlobSource validAotParserBlob(int maxTok, int decCount, int targetDecision, int alt) {
		// Encode a minimal valid 1-state flat table returning `alt` on token 1 (-(alt+1)), EDGE_BAIL (-1) elsewhere.
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, maxTok);
		writeUInt(b, decCount);
		writeUInt(b, 1); // numNonPrec = 1
		writeUInt(b, targetDecision);
		int alphaLen = maxTok + 2; // [-1..maxTok]
		writeUInt(b, 1); // numNonTerm = 1
		writeUInt(b, 1); // numClasses = 1
		writeUInt(b, 0); // classShift = 0
		b.write(0);      // hasConflicts = 0
		// tokenClass[alphaLen] = all 0
		writeUInt(b, (alphaLen - 1) << 1); b.write(0);
		// startTrans[alphaLen]: literal run of alphaLen shorts (hdr = ((alphaLen-1)<<1)|1)
		writeUInt(b, ((alphaLen - 1) << 1) | 1);
		for (int i = 0; i < alphaLen; i++) {
			int tok = i - 1;
			writeSInt(b, tok == 1 ? -(alt + 1) : -1);
		}
		// trans[1] = EDGE_BAIL (-1)
		writeUInt(b, 0); writeSInt(b, -1);
		writeUInt(b, 0); // numPrec = 0
		final String enc = Base64.getEncoder().encodeToString(b.toByteArray());
		return new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return enc; }
		};
	}

	@Test
	public void testParserATNSimulatorFastSllAotShadowAndConflictBranches() {
		// Build a 2-rule parser ATN with:
		// - Decision 0 (normal LL(2)): alt 1 = A B, alt 2 = A C
		// - Decision 1 (sll = true): alt 1 = A B, alt 2 = A C
		// - Decision 2 (precedence StarLoopEntryState): expr : A (prec(2) B | prec(1) C)*
		// - Decision 3 (ambiguous LL(1)): alt 1 = A, alt 2 = A (triggers reportAmbiguities & LL_EXACT_AMBIG_DETECTION)
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		RuleStartState rPrec = new RuleStartState();
		RuleStopState sPrec = new RuleStopState();
		rPrec.stopState = sPrec;
		rPrec.isPrecedenceRule = true;
		addState(atn, r0, 0); addState(atn, s0, 0);
		addState(atn, rPrec, 1); addState(atn, sPrec, 1);

		BasicBlockStartState dec0 = new BasicBlockStartState();
		BlockEndState end0 = new BlockEndState();
		dec0.endState = end0;
		addState(atn, dec0, 0); addState(atn, end0, 0);
		atn.defineDecisionState(dec0);
		BasicState d0a1 = new BasicState(); BasicState d0a1b = new BasicState();
		BasicState d0a2 = new BasicState(); BasicState d0a2c = new BasicState();
		addState(atn, d0a1, 0); addState(atn, d0a1b, 0);
		addState(atn, d0a2, 0); addState(atn, d0a2c, 0);
		r0.addTransition(new EpsilonTransition(dec0));
		dec0.addTransition(new EpsilonTransition(d0a1));
		dec0.addTransition(new EpsilonTransition(d0a2));
		d0a1.addTransition(new AtomTransition(d0a1b, 1));
		d0a1b.addTransition(new AtomTransition(end0, 2));
		d0a2.addTransition(new AtomTransition(d0a2c, 1));
		d0a2c.addTransition(new AtomTransition(end0, 3));
		end0.addTransition(new EpsilonTransition(s0));

		BasicBlockStartState dec1 = new BasicBlockStartState();
		dec1.sll = true;
		BlockEndState end1 = new BlockEndState();
		dec1.endState = end1;
		addState(atn, dec1, 0); addState(atn, end1, 0);
		atn.defineDecisionState(dec1);
		BasicState d1a1 = new BasicState(); BasicState d1a1b = new BasicState();
		BasicState d1a2 = new BasicState(); BasicState d1a2c = new BasicState();
		addState(atn, d1a1, 0); addState(atn, d1a1b, 0);
		addState(atn, d1a2, 0); addState(atn, d1a2c, 0);
		dec1.addTransition(new EpsilonTransition(d1a1));
		dec1.addTransition(new EpsilonTransition(d1a2));
		d1a1.addTransition(new AtomTransition(d1a1b, 1));
		d1a1b.addTransition(new AtomTransition(end1, 2));
		d1a2.addTransition(new AtomTransition(d1a2c, 1));
		d1a2c.addTransition(new AtomTransition(end1, 3));
		end1.addTransition(new EpsilonTransition(s0));

		StarLoopEntryState dec2 = new StarLoopEntryState();
		dec2.precedenceRuleDecision = true;
		StarBlockStartState blk2 = new StarBlockStartState();
		BlockEndState blkEnd2 = new BlockEndState();
		blk2.endState = blkEnd2;
		StarLoopbackState lb2 = new StarLoopbackState();
		LoopEndState le2 = new LoopEndState();
		le2.loopBackState = lb2;
		dec2.loopBackState = lb2;
		BasicState pAtom = new BasicState(); BasicState pPred = new BasicState(); BasicState pTok = new BasicState();
		addState(atn, dec2, 1); addState(atn, blk2, 1); addState(atn, blkEnd2, 1);
		addState(atn, lb2, 1); addState(atn, le2, 1);
		addState(atn, pAtom, 1); addState(atn, pPred, 1); addState(atn, pTok, 1);
		atn.defineDecisionState(dec2);
		rPrec.addTransition(new EpsilonTransition(pAtom));
		pAtom.addTransition(new AtomTransition(dec2, 1));
		dec2.addTransition(new EpsilonTransition(blk2));
		dec2.addTransition(new EpsilonTransition(le2));
		blk2.addTransition(new EpsilonTransition(pPred));
		pPred.addTransition(new PrecedencePredicateTransition(pTok, 2));
		pTok.addTransition(new AtomTransition(blkEnd2, 2));
		blkEnd2.addTransition(new EpsilonTransition(lb2));
		lb2.addTransition(new EpsilonTransition(dec2));
		le2.addTransition(new EpsilonTransition(sPrec));

		BasicBlockStartState dec3 = new BasicBlockStartState();
		BlockEndState end3 = new BlockEndState();
		dec3.endState = end3;
		addState(atn, dec3, 0); addState(atn, end3, 0);
		atn.defineDecisionState(dec3);
		BasicState d3a1 = new BasicState(); BasicState d3a2 = new BasicState();
		addState(atn, d3a1, 0); addState(atn, d3a2, 0);
		dec3.addTransition(new EpsilonTransition(d3a1));
		dec3.addTransition(new EpsilonTransition(d3a2));
		d3a1.addTransition(new AtomTransition(end3, 1));
		d3a2.addTransition(new AtomTransition(end3, 1));
		end3.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0, rPrec };
		atn.ruleToStopState = new RuleStopState[] { s0, sPrec };
		atn.decisionToDFA = new DFA[] {
			new DFA(dec0, 0), new DFA(dec1, 1), new DFA(dec2, 2), new DFA(dec3, 3)
		};
		freezeAll(atn);

		// 1. Register valid AOT parser table on decision 0 -> hits tryFastSll L735, adaptivePredictAfterLl1 L924, tryPredictWarmMiss L1309!
		atn.getOptRegistry().registerAotParserSource(validAotParserBlob(4, 4, 0, 1));
		List<Token> abToks = Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, ""));
		CommonTokenStream abCts = new CommonTokenStream(new ListTokenSource(abToks));
		SimpleParser parser = new SimpleParser(atn, abCts);
		ParserATNSimulator sim = parser.getInterpreter();

		assertEquals(1, sim.tryFastSll(abCts, 0)); // cold AOT fast-SLL hit (L735)!
		assertEquals(1, sim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY)); // cold AOT hit (L924)!
		// Warm-miss AOT hit (L1309): install empty s0 with no edge on token 1!
		DFAState emptyS0 = new DFAState(atn.decisionToDFA[0], new ATNConfigSet().clone(true));
		atn.decisionToDFA[0].s0.set(emptyS0);
		assertEquals(1, sim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY));
		// Clear AOT for normal DFA warming tests.
		atn.invalidateClosureTables();
		atn.clearDFA();

		// 2. tryFastSll guard rejections (L676, L687, L723, L741, L825, L827).
		sim.always_try_local_context = false;
		assertEquals(0, sim.tryFastSll(abCts, 0));
		sim.always_try_local_context = true;
		sim.force_global_context = true;
		assertEquals(0, sim.tryFastSll(abCts, 0));
		sim.force_global_context = false;
		sim.reportAmbiguities = true;
		assertEquals(0, sim.tryFastSll(abCts, 0));
		sim.reportAmbiguities = false;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, sim.tryFastSll(abCts, 0));
		sim.setPredictionMode(PredictionMode.LL);
		ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {};
		assertEquals(0, subSim.tryFastSll(abCts, 0));

		// Warm decision 0 & decision 1 (sll = true) + enable evictor -> hits L741, L825, L904, L985!
		atn.setMaxDfaStates(500, DfaEvictionPolicy.DEFAULT);
		assertEquals(1, sim.adaptivePredict(abCts, 0, null));
		assertEquals(1, sim.adaptivePredict(abCts, 1, null));
		assertEquals(1, sim.tryFastSll(abCts, 0));
		assertEquals(1, sim.tryFastSll(abCts, 1));
		// Precedence decision with parser == null (L687, L723, L1054, L2250).
		ParserATNSimulator noParserSim = new ParserATNSimulator(null, atn);
		assertEquals(0, noParserSim.tryFastSll(abCts, 2));
		assertEquals(1, noParserSim.adaptivePredict(abCts, 0, null));
		// Precedence decision warmed with real parser + tryFastSll on precDfa (L723, L827).
		List<Token> precToks = Arrays.<Token>asList(new CommonToken(2, "b"), new CommonToken(Token.EOF, ""));
		CommonTokenStream precCts = new CommonTokenStream(new ListTokenSource(precToks));
		assertEquals(1, sim.adaptivePredict(precCts, 2, ParserRuleContext.EMPTY));
		assertEquals(1, sim.tryFastSll(precCts, 2));

		// 3. optimize_ll1 == false & snapshotStartState() == true & force_global_context & s0full != null (L1043, L1145, L1159, L1194, L1356, L1868, L1915, L1929).
		sim.optimize_ll1 = false;
		assertEquals(1, sim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY));
		sim.optimize_ll1 = true;

		// Ambiguous decision 3 with reportAmbiguities = true & LL_EXACT_AMBIG_DETECTION & enable_global_context_dfa = true!
		List<Token> ambToks = Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(Token.EOF, ""));
		CommonTokenStream ambCts = new CommonTokenStream(new ListTokenSource(ambToks));
		SimpleParser ambParser = new SimpleParser(atn, ambCts);
		ambParser.removeErrorListeners();
		ParserATNSimulator ambSim = ambParser.getInterpreter();
		ambSim.reportAmbiguities = true;
		ambSim.enable_global_context_dfa = true;
		ambSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, ambSim.adaptivePredict(ambCts, 3, ParserRuleContext.EMPTY));
		// Second call sees s0full != null (L1194, L1362)!
		ambSim.enable_global_context_dfa = false;
		ambSim.force_global_context = true;
		assertEquals(1, ambSim.adaptivePredict(ambCts, 3, ParserRuleContext.EMPTY));
		// Subclass overriding getStartState forces snapshotStartState() == true (L1145, L1159, ShadowFullDFA L269)!
		ParserATNSimulator snapSim = new ParserATNSimulator(ambParser, atn) {
			@Override
			protected SimulatorState getStartState(DFA dfa, TokenStream input, ParserRuleContext outerContext, boolean useContext) {
				return super.getStartState(dfa, input, outerContext, useContext);
			}
		};
		assertEquals(1, snapSim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY));
		assertEquals(1, snapSim.adaptivePredict(ambCts, 3, ParserRuleContext.EMPTY));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(snapSim, atn.decisionToDFA[3], ambCts, 0, ParserRuleContext.EMPTY, false));

		// 4. warmS0.isAcceptState() == true in adaptivePredictAfterLl1 -> hits execDFASllWarmSlow kind==0 (L1278, L1281)!
		DFA d0 = atn.decisionToDFA[0];
		ATNConfigSet confCs = new ATNConfigSet();
		confCs.add(ATNConfig.create(d0a1, 1, PredictionContext.EMPTY_LOCAL));
		confCs.add(ATNConfig.create(d0a2, 2, PredictionContext.EMPTY_LOCAL));
		BitSet confBits = new BitSet();
		confBits.set(1); confBits.set(2);
		confCs.setConflictInfo(new ConflictInfo(confBits, true));
		DFAState acceptStart = new DFAState(d0, confCs.clone(true));
		acceptStart.setAcceptState(new AcceptStateInfo(1));
		d0.s0.set(acceptStart);
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY)); // !ctxSensitive && predicates == null (L1281)
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, sim.adaptivePredict(abCts, 0, ParserRuleContext.EMPTY)); // ctxSensitive && conflicted -> completeAccept!
	}

	@Test
	public void testSerializerDeserializerOptimizerAndVarint32Branches() {
		// 1. ATNVarint32Deserializer.isSmpTransition (L349, L352 — 5 branches in 9 calls!).
		assertTrue(ATNVarint32Deserializer.isSmpTransition(Transition.ATOM, 0x10000, 0, 0));
		assertFalse(ATNVarint32Deserializer.isSmpTransition(Transition.ATOM, 0x10000, 0, 1));
		assertFalse(ATNVarint32Deserializer.isSmpTransition(Transition.ATOM, 65, 0, 0));
		assertTrue(ATNVarint32Deserializer.isSmpTransition(Transition.RANGE, 0x10000, 0x10001, 0));
		assertTrue(ATNVarint32Deserializer.isSmpTransition(Transition.RANGE, 0x10000, 0x10001, 1));
		assertTrue(ATNVarint32Deserializer.isSmpTransition(Transition.RANGE, 65, 0x10000, 0));
		assertFalse(ATNVarint32Deserializer.isSmpTransition(Transition.RANGE, 65, 90, 0));
		assertFalse(ATNVarint32Deserializer.isSmpTransition(Transition.RANGE, 0x10000, 90, 1));
		assertFalse(ATNVarint32Deserializer.isSmpTransition(Transition.EPSILON, 0, 0, 0));

		// 2. ATNSerializer & ATNVarint32Serializer branches (L314, L398, L847, L878; Varint32 L140, L182, L332).
		ATN bigTokAtn = new ATN(ATNType.LEXER, 0x10001); // maxTokenType > 0xFFFF -> early varint32 promotion (L398)!
		TokensStartState m0 = new TokensStartState();
		addState(bigTokAtn, m0, -1);
		bigTokAtn.modeToStartState.add(m0);
		bigTokAtn.defineDecisionState(m0);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(bigTokAtn, r0, 0);
		addState(bigTokAtn, s0, 0);
		BasicState b0 = new BasicState();
		addState(bigTokAtn, b0, 0);
		m0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new NotSetTransition(b0, IntervalSet.of('a', 'b')));
		b0.addTransition(new RangeTransition(s0, 0x10000, 0x10010));
		bigTokAtn.ruleToStartState = new RuleStartState[] { r0 };
		bigTokAtn.ruleToStopState = new RuleStopState[] { s0 };
		bigTokAtn.ruleToTokenType = new int[] { 1 };
		bigTokAtn.lexerActions = new LexerAction[0];

		char[] serialized = ATNSerializer.getSerializedAsChars(bigTokAtn, Collections.<String>emptyList());
		assertTrue(serialized.length > 0);
		ATN decoded = new ATNDeserializer().deserialize(serialized);
		assertEquals(0x10001, decoded.maxTokenType);

		// getDecoded formatting with null ruleNames / short ruleNames / lexer ATN (L314, L847, L878).
		ATN smallLex = new ATN(ATNType.LEXER, 2);
		TokensStartState sm0 = new TokensStartState();
		addState(smallLex, sm0, -1);
		smallLex.modeToStartState.add(sm0);
		smallLex.defineDecisionState(sm0);
		RuleStartState sr0 = new RuleStartState();
		RuleStopState ss0 = new RuleStopState();
		sr0.stopState = ss0;
		addState(smallLex, sr0, 0);
		addState(smallLex, ss0, 0);
		sm0.addTransition(new EpsilonTransition(sr0));
		sr0.addTransition(new AtomTransition(ss0, 'x'));
		smallLex.ruleToStartState = new RuleStartState[] { sr0 };
		smallLex.ruleToStopState = new RuleStopState[] { ss0 };
		smallLex.ruleToTokenType = new int[] { 1 };
		smallLex.lexerActions = new LexerAction[0];
		String decStr1 = ATNSerializer.getDecoded(smallLex, null, null);
		String decStr2 = ATNSerializer.getDecoded(smallLex, Collections.<String>emptyList(), Collections.<String>emptyList());
		assertNotNull(decStr1);
		assertNotNull(decStr2);
		// ATNVarint32Serializer with null & empty ruleNames + LOOP_END state (L182, L332).
		ATN loopAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState lr0 = new RuleStartState();
		RuleStopState ls0 = new RuleStopState();
		lr0.stopState = ls0;
		LoopEndState le = new LoopEndState();
		StarLoopbackState lb = new StarLoopbackState();
		le.loopBackState = lb;
		addState(loopAtn, lr0, 0); addState(loopAtn, ls0, 0);
		addState(loopAtn, le, 0); addState(loopAtn, lb, 0);
		lr0.addTransition(new EpsilonTransition(le));
		le.addTransition(new EpsilonTransition(ls0));
		lb.addTransition(new EpsilonTransition(le));
		loopAtn.ruleToStartState = new RuleStartState[] { lr0 };
		loopAtn.ruleToStopState = new RuleStopState[] { ls0 };
		IntegerList v32 = ATNVarint32Serializer.serialize(loopAtn, null);
		assertTrue(v32.size() > 0);
		assertTrue(ATNVarint32Serializer.serialize(loopAtn, Collections.<String>emptyList()).size() > 0);

		// 3. ATNDeserializer non-ArrayList atn.states branch (L361) & ATNDeserializationOptimizer / ColdSupport branches!
		ATN optAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState or0 = new RuleStartState();
		RuleStopState os0 = new RuleStopState();
		or0.stopState = os0;
		addState(optAtn, or0, 0);
		addState(optAtn, os0, 0);
		// State with ruleIndex out of range (Optimizer L67) + RuleTransition with bad ruleIndex (L109) + self-loop chain (L336, L345).
		BasicState badRuleSt = new BasicState();
		addState(optAtn, badRuleSt, 99);
		BasicState chain1 = new BasicState();
		BasicState chain2 = new BasicState();
		addState(optAtn, chain1, 0);
		addState(optAtn, chain2, 0);
		chain1.addTransition(new EpsilonTransition(chain2));
		chain2.addTransition(new EpsilonTransition(chain1)); // cycle in chain!
		or0.addTransition(new EpsilonTransition(chain1));
		or0.addTransition(new EpsilonTransition(os0));
		optAtn.ruleToStartState = new RuleStartState[] { or0 };
		optAtn.ruleToStopState = new RuleStopState[] { os0 };
		ATNDeserializationOptimizer.wireRuleStopStates(optAtn);
		ATNDeserializationOptimizer.identifyTailCalls(optAtn);
		try {
			ATNDeserializationOptimizer.optimize(optAtn);
			fail("expected IllegalStateException when optimize does not converge");
		}
		catch (IllegalStateException ex) {
			assertNotNull(ex.getMessage());
			assertTrue(ex.getMessage().contains("did not converge"));
		}
		assertNotNull(optAtn.states);

		// ATNDeserializationColdSupport L79 (ruleIndex out of range), L191 (optimized state), L288/L311 (null target), L367 (non-canonical follow).
		ATN coldAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState cr0 = new RuleStartState();
		RuleStopState cs0 = new RuleStopState();
		cr0.stopState = cs0;
		BasicState cMid = new BasicState();
		addState(coldAtn, cr0, 0); addState(coldAtn, cs0, 0); addState(coldAtn, cMid, 0);
		BasicState strayFollow = new BasicState();
		strayFollow.stateNumber = 999; // non-canonical follow (L367)
		cr0.addTransition(new RuleTransition(cr0, 0, 0, strayFollow));
		Transition nullTr = new EpsilonTransition(cs0);
		cMid.addTransition(nullTr);
		nullTr.target = null; // null target (L288/L311)
		coldAtn.ruleToStartState = new RuleStartState[] { cr0 };
		coldAtn.ruleToStopState = new RuleStopState[] { cs0 };
		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(coldAtn);
		assertFalse(((RuleTransition) cr0.transition(0)).optimizedTailCall);
	}
}
