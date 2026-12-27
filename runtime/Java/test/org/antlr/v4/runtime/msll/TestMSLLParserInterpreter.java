/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.precPred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.wild;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for arena-backed {@link MSLLParserInterpreter}, {@link MSLLResult},
 * {@link ConflictDeathTrace}, CoStar++ {@link PureSemanticSpec}, and unified {@link ParserInterpreter}.
 */
public class TestMSLLParserInterpreter {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;
	private static final int T_INT = 4;
	private static final int T_PLUS = 5;
	private static final int T_STAR = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", null, "'+'", "'*'" },
		new String[] { null, "A", "B", "C", "INT", "PLUS", "STAR" });

	private static final List<String> RULE_S = Collections.singletonList("s");
	private static final List<String> RULES_S_P1_P2 = Arrays.asList("s", "p1", "p2");

	private static ATN finish(AtnBuilder b) {
		ATN atn = b.build();
		atn.getStaticSummary();
		return atn;
	}

	private static CommonToken tok(int type, String text) {
		return new CommonToken(type, text);
	}

	private static CommonTokenStream stream(Token... toks) {
		return new CommonTokenStream(new ListTokenSource(Arrays.asList(toks)));
	}

	private static MSLLParserInterpreter interp(String name, List<String> rules, ATN atn, Token... toks) {
		return new MSLLParserInterpreter(name, VOCAB, rules, atn, stream(toks));
	}

	private static MSLLParserInterpreter.PredicateEvaluator constPred(final boolean value) {
		return new MSLLParserInterpreter.PredicateEvaluator() {
			@Override
			public boolean eval(int ruleIndex, int predIndex, boolean isCtxDependent, Token lookahead) {
				return value;
			}
		};
	}

	/** s : (A B | A C) EOF ; */
	private static ATN buildForkAndPruneAtn() {
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState s = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		eps(s, dec);
		eps(dec, a1);
		eps(dec, a2);
		b.chainAtoms(0, a1, dec.endState, T_A, T_B);
		b.chainAtoms(0, a2, dec.endState, T_A, T_C);
		atom(dec.endState, s.stopState, Token.EOF);
		return finish(b);
	}

	/** s : (p1 | p2) EOF ; p1 : A B ; p2 : A B ; */
	private static ATN buildAmbiguousAtn() {
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState s = b.rule(0), p1 = b.rule(1), p2 = b.rule(2);
		BasicBlockStartState dec = b.block(0);
		BasicState c1 = b.basic(0), c2 = b.basic(0);
		eps(s, dec);
		eps(dec, c1);
		eps(dec, c2);
		call(c1, p1, 0, dec.endState);
		call(c2, p2, 0, dec.endState);
		atom(dec.endState, s.stopState, Token.EOF);
		b.chainAtoms(1, p1, p1.stopState, T_A, T_B);
		b.chainAtoms(2, p2, p2.stopState, T_A, T_B);
		return finish(b);
	}

	/** e[p] : INT ( {3 >= p}? '*' e[4] | {2 >= p}? '+' e[3] )* ; */
	private static ATN buildPrecedenceExprAtn() {
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState e = b.precRule(0);
		BasicState afterInt = b.basic(0);
		StarLoopEntryState loop = b.add(new StarLoopEntryState(), 0);
		loop.precedenceRuleDecision = true;
		StarBlockStartState star = b.add(new StarBlockStartState(), 0);
		org.antlr.v4.runtime.atn.BlockEndState starEnd = b.add(new org.antlr.v4.runtime.atn.BlockEndState(), 0);
		StarLoopbackState loopback = b.add(new StarLoopbackState(), 0);
		LoopEndState end = b.add(new LoopEndState(), 0);
		star.endState = starEnd;
		loop.loopBackState = loopback;
		end.loopBackState = loopback;
		b.atn.defineDecisionState(loop);
		b.atn.defineDecisionState(star);

		BasicState altMul = b.basic(0), mulTok = b.basic(0), mulRhs = b.basic(0);
		BasicState altAdd = b.basic(0), addTok = b.basic(0), addRhs = b.basic(0);
		atom(e, afterInt, T_INT);
		eps(afterInt, loop);
		eps(loop, star);
		eps(loop, end);
		eps(star, altMul);
		eps(star, altAdd);
		precPred(altMul, mulTok, 3);
		atom(mulTok, mulRhs, T_STAR);
		call(mulRhs, e, 4, starEnd);
		precPred(altAdd, addTok, 2);
		atom(addTok, addRhs, T_PLUS);
		call(addRhs, e, 3, starEnd);
		eps(starEnd, loopback);
		eps(loopback, loop);
		eps(end, e.stopState);
		return finish(b);
	}

	@Test
	public void testDeterministicForkPruningAndConflictDeathTrace() {
		ATN atn = buildForkAndPruneAtn();
		MSLLParserInterpreter ip = interp("Fork.g4", RULE_S, atn, tok(T_A, "a"), tok(T_C, "c"));
		assertEquals("Fork.g4", ip.getGrammarFileName());
		assertSame(VOCAB, ip.getVocabulary());
		assertSame(atn, ip.getATN());
		assertEquals(1, ip.getRuleNames().length);

		try {
			ip.setMaxActiveStacks(0);
			fail("Expected IllegalArgumentException for maxActiveStacks < 1");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		ip.setMaxActiveStacks(64);
		assertEquals(64, ip.getMaxActiveStacks());

		MSLLResult<Void> res = ip.parse(0);
		assertTrue(res.isSuccess());
		assertFalse(res.isAmbiguous());
		assertEquals(1, res.getTrees().size());
		assertTrue(res.getTotalForks() >= 1);
		assertTrue(res.getMaxActiveStacks() >= 2);
		assertTrue(res.getArenaEventCount() > 0);
		assertEquals("(s a c EOF)", res.getTrees().get(0).toStringTree(RULE_S));

		assertFalse(res.getConflictDeathTraces().isEmpty());
		ConflictDeathTrace trace = res.getConflictDeathTraces().get(0);
		assertEquals(0, trace.getDecision());
		assertEquals(0, trace.getRuleIndex());
		assertEquals(1, trace.getAlt());
		assertEquals(0, trace.getForkTokenIndex());
		assertEquals(1, trace.getDeathTokenIndex());
		assertNotNull(trace.getOffendingToken());
		assertEquals("c", trace.getOffendingToken().getText());
		assertNotNull(trace.getReason());
		assertTrue(trace.toString().contains("ConflictDeathTrace"));
	}

	@Test
	public void testAmbiguityDiscoveryPureSemanticValidationAndDuplicateDiamondMerge() {
		ATN atn = buildAmbiguousAtn();
		CommonTokenStream input = stream(tok(T_A, "a"), tok(T_B, "b"));
		MSLLParserInterpreter ip = new MSLLParserInterpreter("Amb.g4", VOCAB, RULES_S_P1_P2, atn, input);

		MSLLResult<Void> amb = ip.parse(0);
		assertTrue(amb.isSuccess());
		assertTrue(amb.isAmbiguous());
		assertEquals(2, amb.getTrees().size());
		assertEquals("(s (p1 a b) EOF)", amb.getTrees().get(0).toStringTree(RULES_S_P1_P2));
		assertEquals("(s (p2 a b) EOF)", amb.getTrees().get(1).toStringTree(RULES_S_P1_P2));

		// PureSemanticSpec rejecting rule p1 leaves p2 uniquely
		input.seek(0);
		MSLLResult<String> validated = ip.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token t) { return t.getType() == Token.EOF ? "" : t.getText(); }
			@Override public boolean validateAlt(int r, int alt, List<String> ch, List<Token> t) { return r != 1; }
			@Override public String reduceAlt(int r, int alt, List<String> ch, List<Token> t) {
				StringBuilder sb = new StringBuilder(r == 2 ? "P2:" : "");
				for (String v : ch) sb.append(v);
				return sb.toString();
			}
		});
		assertTrue(validated.isSuccess());
		assertFalse(validated.isAmbiguous());
		assertEquals(1, validated.getTrees().size());
		assertEquals(Collections.singletonList("P2:ab"), validated.getValues());

		// Distinct treeEventHead derivations must never merge even with identical semantic values
		input.seek(0);
		MSLLResult<String> sameVal = ip.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token t) { return "const"; }
			@Override public String reduceAlt(int r, int alt, List<String> ch, List<Token> t) { return "SAME"; }
		});
		assertTrue(sameVal.isSuccess());
		assertTrue(sameVal.isAmbiguous());
		assertEquals(2, sameVal.getTrees().size());
		assertEquals(Arrays.asList("SAME", "SAME"), sameVal.getValues());

		// Identical-derivation EOF diamond merges to 1 non-ambiguous tree
		AtnBuilder db = AtnBuilder.parser(T_STAR);
		RuleStartState ds = db.rule(0);
		BasicState afterA = db.basic(0), afterEof = db.basic(0), left = db.basic(0), right = db.basic(0), join = db.basic(0);
		atom(ds, afterA, T_A);
		atom(afterA, afterEof, Token.EOF);
		eps(afterEof, left);
		eps(afterEof, right);
		eps(left, join);
		eps(right, join);
		eps(join, ds.stopState);
		MSLLResult<Void> dRes = interp("EofDiamond.g4", RULE_S, finish(db), tok(T_A, "a")).parse(0);
		assertTrue(dRes.isSuccess());
		assertFalse(dRes.isAmbiguous());
		assertEquals(1, dRes.getTrees().size());
		assertEquals("(s a EOF)", dRes.getTrees().get(0).toStringTree(RULE_S));
	}

	@Test
	public void testLeftRecursivePrecedenceAndParserInterpreterUnifiedLoopAndPureEval() {
		ATN atn = buildPrecedenceExprAtn();
		List<String> rules = Collections.singletonList("e");
		Token[] exprToks = new Token[] {
			tok(T_INT, "1"), tok(T_PLUS, "+"), tok(T_INT, "2"), tok(T_STAR, "*"), tok(T_INT, "3")
		};
		PureSemanticSpec<Integer> evalSpec = new PureSemanticSpec<Integer>() {
			@Override public Integer onTerminal(Token t) { return t.getType() == T_INT ? Integer.valueOf(t.getText()) : null; }
			@Override public Integer reduceAlt(int r, int alt, List<Integer> vals, List<Token> toks) {
				if (vals.size() == 1) return vals.get(0);
				return toks.get(0).getType() == T_STAR ? vals.get(0) * vals.get(2) : vals.get(0) + vals.get(2);
			}
		};

		MSLLResult<Integer> msllEval = interp("Expr.g4", rules, atn, exprToks).parseAndEvaluate(0, evalSpec);
		assertTrue(msllEval.isSuccess());
		assertFalse(msllEval.isAmbiguous());
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", msllEval.getTrees().get(0).toStringTree(rules));
		assertEquals(Integer.valueOf(7), msllEval.getValues().get(0));

		CommonTokenStream piStream = stream(exprToks);
		ParserInterpreter pi = new ParserInterpreter("Expr.g4", VOCAB, rules, atn, piStream);
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", pi.parse(0).toStringTree(rules));
		piStream.seek(0);
		pi.reset();
		assertEquals(Integer.valueOf(7), pi.parseAndEvaluate(0, evalSpec));

		final int[] decisionVisits = new int[1];
		ParserInterpreter subPi = new ParserInterpreter("Expr.g4", VOCAB, rules, atn, stream(exprToks)) {
			@Override
			protected int visitDecisionState(DecisionState p) {
				decisionVisits[0]++;
				return super.visitDecisionState(p);
			}
		};
		assertEquals("(e (e 1) + (e (e 2) * (e 3)))", subPi.parse(0).toStringTree(rules));
		assertTrue(decisionVisits[0] > 0);
	}

	@Test
	public void testTrailingInputPrefixReductionAndMaxActiveStacksTruncation() {
		// s : A ;
		AtnBuilder b1 = AtnBuilder.parser(T_STAR);
		RuleStartState s1 = b1.rule(0);
		atom(s1, s1.stopState, T_A);
		ATN aOnly = finish(b1);

		MSLLResult<Void> failRes = interp("Prefix.g4", RULE_S, aOnly, tok(T_A, "a"), tok(T_B, "b")).parse(0);
		assertFalse(failRes.isSuccess());
		assertFalse(failRes.isTruncated());
		assertTrue(failRes.getTrees().isEmpty());
		assertEquals(1, failRes.getConflictDeathTraces().size());
		ConflictDeathTrace rootDeath = failRes.getFarthestDeathTrace();
		assertEquals(-1, rootDeath.getDecision());
		assertEquals(1, rootDeath.getDeathTokenIndex());
		assertEquals("b", rootDeath.getOffendingToken().getText());
		assertTrue(rootDeath.getReason().contains("EOF"));

		MSLLResult<Void> okRes = interp("Prefix.g4", RULE_S, aOnly, tok(T_A, "a")).parse(0);
		assertTrue(okRes.isSuccess());
		assertEquals("(s a)", okRes.getTrees().get(0).toStringTree(RULE_S));

		// Empty rule s : ;
		AtnBuilder bEmpty = AtnBuilder.parser(T_STAR);
		RuleStartState se = bEmpty.rule(0);
		eps(se, se.stopState);
		ATN emptyAtn = finish(bEmpty);

		MSLLResult<Void> emptyOk = interp("Empty.g4", RULE_S, emptyAtn).parse(0);
		assertTrue(emptyOk.isSuccess());
		assertEquals("s", emptyOk.getTrees().get(0).toStringTree(RULE_S));
		MSLLResult<Void> emptyFail = interp("Empty.g4", RULE_S, emptyAtn, tok(T_A, "a")).parse(0);
		assertFalse(emptyFail.isSuccess());
		assertEquals(0, emptyFail.getFarthestDeathTrace().getDeathTokenIndex());

		// s : A | A B ; on input A B -> alt 1 pruned at B, alt 2 survives uniquely
		AtnBuilder bPf = AtnBuilder.parser(T_STAR);
		RuleStartState sp = bPf.rule(0);
		BasicBlockStartState dec = bPf.block(0);
		BasicState a1 = bPf.basic(0), a2 = bPf.basic(0);
		eps(sp, dec);
		eps(dec, a1);
		eps(dec, a2);
		atom(a1, dec.endState, T_A);
		bPf.chainAtoms(0, a2, dec.endState, T_A, T_B);
		eps(dec.endState, sp.stopState);
		MSLLResult<Void> pfRes = interp("PF.g4", RULE_S, finish(bPf), tok(T_A, "a"), tok(T_B, "b")).parse(0);
		assertTrue(pfRes.isSuccess());
		assertFalse(pfRes.isAmbiguous());
		assertEquals("(s a b)", pfRes.getTrees().get(0).toStringTree(RULE_S));
		assertEquals(1, pfRes.getConflictDeathTraces().get(0).getAlt());
		assertEquals(1, pfRes.getConflictDeathTraces().get(0).getDeathTokenIndex());

		// Ambiguous grammar with maxActiveStacks == 1 truncates and forces isSuccess() == false
		MSLLParserInterpreter capIp = interp("Cap.g4", RULES_S_P1_P2, buildAmbiguousAtn(), tok(T_A, "a"), tok(T_B, "b"));
		capIp.setMaxActiveStacks(1);
		MSLLResult<Void> capRes = capIp.parse(0);
		assertTrue(capRes.isTruncated());
		assertFalse(capRes.isSuccess());
		assertEquals(1, capRes.getTrees().size());
		boolean sawCapTrace = false;
		for (ConflictDeathTrace t : capRes.getConflictDeathTraces()) {
			if (t.getReason().contains("maxActiveStacks")) {
				sawCapTrace = true;
			}
		}
		assertTrue(sawCapTrace);

		// Cap drop inside expandEofCompletions also marks truncated
		AtnBuilder bEofCap = AtnBuilder.parser(T_STAR);
		RuleStartState ec = bEofCap.rule(0);
		BasicState afterA = bEofCap.basic(0), afterEof = bEofCap.basic(0);
		atom(ec, afterA, T_A);
		atom(afterA, afterEof, Token.EOF);
		for (int i = 0; i < 3; i++) {
			BasicState br = bEofCap.basic(0);
			eps(afterEof, br);
			eps(br, ec.stopState);
		}
		MSLLParserInterpreter eofCapIp = interp("EofCap.g4", RULE_S, finish(bEofCap), tok(T_A, "a"));
		eofCapIp.setMaxActiveStacks(1);
		MSLLResult<Void> eofCapRes = eofCapIp.parse(0);
		assertTrue(eofCapRes.isTruncated());
		assertFalse(eofCapRes.isSuccess());
	}

	@Test
	public void testPredicateGateRefusalExplicitEvaluatorAndActionSkipping() {
		// s : {p0}? p1 | p2 ; p1 : A ; p2 : A ;
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState s = b.rule(0), p1 = b.rule(1), p2 = b.rule(2);
		BasicBlockStartState dec = b.block(0);
		BasicState alt1Pred = b.basic(0), alt1Call = b.basic(0), alt2Call = b.basic(0);
		eps(s, dec);
		eps(dec, alt1Pred);
		eps(dec, alt2Call);
		pred(alt1Pred, alt1Call, 0, 0, false);
		call(alt1Call, p1, 0, dec.endState);
		call(alt2Call, p2, 0, dec.endState);
		eps(dec.endState, s.stopState);
		atom(p1, p1.stopState, T_A);
		atom(p2, p2.stopState, T_A);
		ATN predAtn = finish(b);

		CommonTokenStream in1 = stream(tok(T_A, "a"));
		MSLLParserInterpreter ip = new MSLLParserInterpreter("Pred.g4", VOCAB, RULES_S_P1_P2, predAtn, in1);
		MSLLResult<Void> refused = ip.parse(0);
		assertFalse(refused.isSuccess());
		assertFalse(refused.isTruncated());
		assertEquals("semantic predicate not supported", refused.getConflictDeathTraces().get(0).getReason());
		assertSame(refused.getConflictDeathTraces().get(0), refused.getFarthestDeathTrace());
		assertEquals(0, in1.index());

		MSLLResult<Void> evalFalse = ip.parse(0, constPred(false));
		assertTrue(evalFalse.isSuccess());
		assertFalse(evalFalse.isAmbiguous());
		assertEquals("(s (p2 a))", evalFalse.getTrees().get(0).toStringTree(RULES_S_P1_P2));
		assertTrue(evalFalse.getConflictDeathTraces().get(0).getReason().contains("semantic predicate rejected"));

		in1.seek(0);
		MSLLResult<String> evalTrue = ip.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token t) { return t.getText(); }
			@Override public String reduceAlt(int r, int alt, List<String> ch, List<Token> t) {
				return r == 1 ? "p1:" + ch.get(0) : r == 2 ? "p2:" + ch.get(0) : ch.get(0);
			}
		}, constPred(true));
		assertTrue(evalTrue.isSuccess());
		assertTrue(evalTrue.isAmbiguous());
		assertEquals(Arrays.asList("p1:a", "p2:a"), evalTrue.getValues());

		// Predicate after explicit EOF atom
		AtnBuilder bEofP = AtnBuilder.parser(T_STAR);
		RuleStartState es = bEofP.rule(0);
		BasicState ea = bEofP.basic(0), eofAfter = bEofP.basic(0);
		atom(es, ea, T_A);
		atom(ea, eofAfter, Token.EOF);
		pred(eofAfter, es.stopState, 0, 0, false);
		CommonTokenStream eofIn = stream(tok(T_A, "a"));
		MSLLParserInterpreter eofIp = new MSLLParserInterpreter("EofPred.g4", VOCAB, RULE_S, finish(bEofP), eofIn);
		assertFalse(eofIp.parse(0).isSuccess());
		MSLLResult<Void> eofFalse = eofIp.parse(0, constPred(false));
		assertFalse(eofFalse.isSuccess());
		assertTrue(eofFalse.getConflictDeathTraces().get(0).getReason().contains("semantic predicate rejected at EOF"));
		eofIn.seek(0);
		assertTrue(eofIp.parse(0, constPred(true)).isSuccess());

		// ACTION transitions skipped before and after EOF
		AtnBuilder bAct = AtnBuilder.parser(T_STAR);
		RuleStartState as = bAct.rule(0);
		BasicState m1 = bAct.basic(0), m2 = bAct.basic(0), afterEof = bAct.basic(0);
		atom(as, m1, T_A);
		action(m1, m2, 0, 0, false);
		atom(m2, afterEof, Token.EOF);
		action(afterEof, as.stopState, 0, 1, false);
		MSLLResult<Void> actRes = interp("Act.g4", RULE_S, finish(bAct), tok(T_A, "a")).parse(0);
		assertTrue(actRes.isSuccess());
		assertEquals("(s a EOF)", actRes.getTrees().get(0).toStringTree(RULE_S));
	}

	@Test
	public void testHighRuleIndexLeftRecursionAndPrecedenceSiblingFallthrough() {
		// 70-rule grammar exercising BitSet left-recursion spine at indices >= 64
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState[] starts = new RuleStartState[70];
		List<String> names = new ArrayList<String>(70);
		for (int i = 0; i < 70; i++) {
			starts[i] = b.rule(i);
			names.add("r" + i);
			if (i >= 2 && (i < 64 || i > 67)) {
				eps(starts[i], starts[i].stopState);
			}
		}
		call(starts[0], starts[64], 0, starts[0].stopState);
		call(starts[1], starts[65], 0, starts[1].stopState);

		// r64 : r64 | A ;
		BasicBlockStartState d64 = b.block(64);
		BasicState b64Rec = b.basic(64), b64Tok = b.basic(64);
		eps(starts[64], d64);
		eps(d64, b64Rec);
		eps(d64, b64Tok);
		call(b64Rec, starts[64], 0, d64.endState);
		atom(b64Tok, d64.endState, T_A);
		eps(d64.endState, starts[64].stopState);

		// r65 : r66 | A ; r66 : r65 ; r67 : r67 ;
		BasicBlockStartState d65 = b.block(65);
		BasicState b65Call = b.basic(65), b65Tok = b.basic(65);
		eps(starts[65], d65);
		eps(d65, b65Call);
		eps(d65, b65Tok);
		call(b65Call, starts[66], 0, d65.endState);
		atom(b65Tok, d65.endState, T_A);
		eps(d65.endState, starts[65].stopState);
		call(starts[66], starts[65], 0, starts[66].stopState);
		call(starts[67], starts[67], 0, starts[67].stopState);
		ATN atn70 = finish(b);

		MSLLResult<Void> r0 = interp("High70.g4", names, atn70, tok(T_A, "a")).parse(0);
		assertTrue(r0.isSuccess());
		assertEquals("(r0 (r64 a))", r0.getTrees().get(0).toStringTree(names));
		assertTrue(r0.getConflictDeathTraces().get(0).getReason().contains("left-recursive cycle"));

		MSLLResult<Void> r1 = interp("High70.g4", names, atn70, tok(T_A, "a")).parse(1);
		assertTrue(r1.isSuccess());
		assertEquals("(r1 (r65 a))", r1.getTrees().get(0).toStringTree(names));

		MSLLResult<Void> r67 = interp("High70.g4", names, atn70, tok(T_A, "a")).parse(67);
		assertFalse(r67.isSuccess());
		assertEquals(-1, r67.getFarthestDeathTrace().getDecision());
		assertTrue(r67.getFarthestDeathTrace().getReason().contains("left-recursive cycle"));

		// Precedence sibling fallthrough on failed guard: c -> e[2] '+' INT; e -> INT ({1>=p}? '+' e[2] | eps)*
		AtnBuilder pb = AtnBuilder.parser(T_STAR);
		RuleStartState c = pb.rule(0), e = pb.precRule(1);
		BasicState afterE = pb.basic(0), afterInt = pb.basic(1), enterPlus = pb.basic(1), enterRhs = pb.basic(1);
		StarLoopEntryState loop = pb.add(new StarLoopEntryState(), 1);
		loop.precedenceRuleDecision = true;
		StarLoopbackState loopback = pb.add(new StarLoopbackState(), 1);
		LoopEndState loopEnd = pb.add(new LoopEndState(), 1);
		loop.loopBackState = loopback;
		loopEnd.loopBackState = loopback;
		pb.atn.defineDecisionState(loop);

		call(c, e, 2, afterE);
		pb.chainAtoms(0, afterE, c.stopState, T_PLUS, T_INT);
		atom(e, afterInt, T_INT);
		eps(afterInt, loop);
		precPred(loop, enterPlus, 1);
		eps(loop, loopEnd);
		atom(enterPlus, enterRhs, T_PLUS);
		call(enterRhs, e, 2, loopback);
		eps(loopback, loop);
		eps(loopEnd, e.stopState);
		ATN precAtn = finish(pb);
		assertEquals(1, precAtn.getStaticSummary().getStaticPrecedenceLl1Alt(loop.decision, 2, T_PLUS));

		List<String> ce = Arrays.asList("c", "e");
		MSLLResult<Void> fall = interp("PrecFall.g4", ce, precAtn, tok(T_INT, "1"), tok(T_PLUS, "+"), tok(T_INT, "2")).parse(0);
		assertTrue(fall.isSuccess());
		assertEquals("(c (e 1) + 2)", fall.getTrees().get(0).toStringTree(ce));
		assertTrue(fall.getConflictDeathTraces().get(0).getReason().contains("precedence 1 < 2"));
	}

	@Test
	public void testUnforkedRootFailuresFarthestDeathsAndEdgeMayPassPrecedence() {
		// s : A B C | A INT ;
		AtnBuilder b = AtnBuilder.parser(T_STAR);
		RuleStartState s = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		eps(s, dec);
		eps(dec, a1);
		eps(dec, a2);
		b.chainAtoms(0, a1, dec.endState, T_A, T_B, T_C);
		b.chainAtoms(0, a2, dec.endState, T_A, T_INT);
		eps(dec.endState, s.stopState);
		ATN atn = finish(b);

		MSLLResult<Void> failRes = interp("Far.g4", RULE_S, atn, tok(T_A, "a"), tok(T_B, "b"), tok(T_INT, "9")).parse(0);
		assertFalse(failRes.isSuccess());
		assertEquals(2, failRes.getConflictDeathTraces().size());
		assertEquals(1, failRes.getConflictDeathTraces().get(0).getDeathTokenIndex());
		assertEquals(2, failRes.getConflictDeathTraces().get(1).getDeathTokenIndex());
		assertEquals(1, failRes.getFarthestDeathTraces().size());
		assertSame(failRes.getConflictDeathTraces().get(1), failRes.getFarthestDeathTrace());

		MSLLResult<Void> tieRes = interp("Far.g4", RULE_S, atn, tok(T_A, "a"), tok(T_PLUS, "+")).parse(0);
		assertFalse(tieRes.isSuccess());
		assertEquals(2, tieRes.getFarthestDeathTraces().size());
		assertEquals(1, tieRes.getFarthestDeathTrace().getDeathTokenIndex());

		MSLLResult<Void> staticRej = interp("Far.g4", RULE_S, atn, tok(T_PLUS, "+")).parse(0);
		assertFalse(staticRej.isSuccess());
		assertEquals(-1, staticRej.getFarthestDeathTrace().getDecision());
		assertTrue(staticRej.getFarthestDeathTrace().getReason().contains("no viable alternative"));

		// Unforked root PureSemanticSpec rejection + legacy 6-arg MSLLResult
		AtnBuilder bSingle = AtnBuilder.parser(T_STAR);
		RuleStartState ss = bSingle.rule(0);
		atom(ss, ss.stopState, T_A);
		MSLLResult<String> valRej = interp("ValRej.g4", RULE_S, finish(bSingle), tok(T_A, "a"))
			.parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token t) { return t.getText(); }
				@Override public boolean validateAlt(int r, int alt, List<String> v, List<Token> t) { return false; }
				@Override public String reduceAlt(int r, int alt, List<String> v, List<Token> t) { return ""; }
			});
		assertFalse(valRej.isSuccess());
		assertEquals(-1, valRej.getFarthestDeathTrace().getDecision());
		assertTrue(valRej.getFarthestDeathTrace().getReason().contains("PureSemanticSpec.validateAlt"));

		MSLLResult<Void> emptyResult = new MSLLResult<Void>(Collections.<ParserRuleContext>emptyList(),
			Collections.<Void>emptyList(), Collections.<ConflictDeathTrace>emptyList(), 0, 0, 0);
		assertFalse(emptyResult.isSuccess());
		assertFalse(emptyResult.isTruncated());
		assertNull(emptyResult.getFarthestDeathTrace());
		assertTrue(emptyResult.getFarthestDeathTraces().isEmpty());

		// edgeMayPassPrecedence unit branches
		BasicState dummy = new BasicState();
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new AtomTransition(dummy, T_A), 5, 10, true));
		EpsilonTransition nullTarget = new EpsilonTransition(dummy);
		nullTarget.target = null;
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(nullTarget, 5, 10, true));

		StarBlockStartState starBlock = new StarBlockStartState();
		precPred(starBlock, new BasicState(), 2);
		precPred(starBlock, new BasicState(), 3);
		assertFalse(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(starBlock), 5, 10, true));
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(starBlock), 3, 10, true));
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(new StarBlockStartState()), 5, 10, true));

		StarBlockStartState outerStar = new StarBlockStartState(), innerStar = new StarBlockStartState();
		precPred(innerStar, dummy, 1);
		precPred(innerStar, dummy, 2);
		eps(outerStar, innerStar);
		precPred(outerStar, dummy, 1);
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(outerStar), 5, 10, true));

		BasicBlockStartState multiBasic = new BasicBlockStartState();
		eps(multiBasic, dummy);
		eps(multiBasic, new BasicState());
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(multiBasic), 5, 10, true));

		BasicState cycA = new BasicState(), cycB = new BasicState();
		eps(cycA, cycB);
		eps(cycB, cycA);
		assertTrue(MSLLParserInterpreter.edgeMayPassPrecedence(new EpsilonTransition(cycA), 5, 4, true));
	}

	@Test
	public void testEofRulePrecedenceStarLoopEmptySpineCyclesAndDispatchTransitions() {
		// 1. expandEofCompletions: precedence rule, passing/failing precPred, nullable RULE, null ATN state slot
		AtnBuilder bEof = AtnBuilder.parser(T_STAR);
		RuleStartState r0 = bEof.precRule(0), r1 = bEof.rule(1);
		BasicState afterInt = bEof.basic(0), afterEof = bEof.basic(0), afterPrec = bEof.basic(0), removed = bEof.basic(0);
		bEof.atn.removeState(removed);
		atom(r0, afterInt, T_INT);
		atom(afterInt, afterEof, Token.EOF);
		precPred(afterEof, afterPrec, 0);
		precPred(afterEof, afterPrec, -1);
		call(afterPrec, r1, 0, r0.stopState);
		eps(r1, r1.stopState);
		List<String> eofRules = Arrays.asList("e", "tail");
		MSLLResult<Void> eofRuleRes = interp("EofRule.g4", eofRules, finish(bEof), tok(T_INT, "7")).parse(0);
		assertTrue(eofRuleRes.isSuccess());
		assertEquals("(e 7 EOF tail)", eofRuleRes.getTrees().get(0).toStringTree(eofRules));
		assertTrue(eofRuleRes.getConflictDeathTraces().get(0).getReason().contains("precedence predicate rejected at EOF"));

		// 2. expandEofCompletions RULE cap truncation (3 rule edges after EOF, maxActiveStacks=1)
		AtnBuilder bRCap = AtnBuilder.parser(T_STAR);
		RuleStartState cs0 = bRCap.rule(0), cs1 = bRCap.rule(1);
		BasicState cAfterA = bRCap.basic(0), cAfterEof = bRCap.basic(0);
		atom(cs0, cAfterA, T_A);
		atom(cAfterA, cAfterEof, Token.EOF);
		for (int i = 0; i < 3; i++) call(cAfterEof, cs1, 0, cs0.stopState);
		eps(cs1, cs1.stopState);
		MSLLParserInterpreter rCapIp = interp("EofRCap.g4", Arrays.asList("s", "t"), finish(bRCap), tok(T_A, "a"));
		rCapIp.setMaxActiveStacks(1);
		MSLLResult<Void> rCapRes = rCapIp.parse(0);
		assertTrue(rCapRes.isTruncated());
		assertFalse(rCapRes.isSuccess());

		// 3. maxTokenType=-1 (null static summary), epsilon self-loop + dead-end state + valid alt
		AtnBuilder bNoSum = AtnBuilder.parser(-1);
		RuleStartState ns = bNoSum.rule(0);
		BasicBlockStartState nsDec = bNoSum.block(0);
		BasicState epsLoop = bNoSum.basic(0), deadEnd = bNoSum.basic(0), goodA = bNoSum.basic(0), goodB = bNoSum.basic(0);
		eps(ns, nsDec);
		eps(nsDec, epsLoop);
		eps(nsDec, deadEnd);
		eps(nsDec, goodA);
		eps(nsDec, goodB);
		eps(epsLoop, epsLoop);
		atom(goodA, nsDec.endState, T_A);
		atom(goodB, nsDec.endState, T_B);
		eps(nsDec.endState, ns.stopState);
		ATN noSumAtn = bNoSum.buildRaw();
		assertNull(noSumAtn.getStaticSummary());
		MSLLResult<Void> nsRes = interp("NoSum.g4", RULE_S, noSumAtn, tok(T_B, "b")).parse(0);
		assertTrue(nsRes.isSuccess());
		assertEquals("(s b)", nsRes.getTrees().get(0).toStringTree(RULE_S));

		// 4. Non-precedence StarLoopEntryState (s : A*)
		AtnBuilder bStar = AtnBuilder.parser(T_STAR);
		RuleStartState sl = bStar.rule(0);
		StarLoopEntryState slEntry = bStar.starLoop(0);
		StarBlockStartState slBlk = (StarBlockStartState) slEntry.transition(0).target;
		LoopEndState slEnd = (LoopEndState) slEntry.transition(1).target;
		eps(sl, slEntry);
		atom(slBlk, slBlk.endState, T_A);
		eps(slEnd, sl.stopState);
		MSLLResult<Void> slRes = interp("Star.g4", RULE_S, finish(bStar), tok(T_A, "a"), tok(T_A, "a")).parse(0);
		assertTrue(slRes.isSuccess());
		assertEquals("(s a a)", slRes.getTrees().get(0).toStringTree(RULE_S));

		// 5. cloneSpine null + non-null empty spine: r0 : A emptyRule (B C | B A)
		AtnBuilder bSp = AtnBuilder.parser(T_STAR);
		RuleStartState sp0 = bSp.rule(0), sp1 = bSp.rule(1);
		BasicState spAfterA = bSp.basic(0), b1 = bSp.basic(0), b2 = bSp.basic(0);
		BasicBlockStartState spDec = bSp.block(0);
		atom(sp0, spAfterA, T_A);
		call(spAfterA, sp1, 0, spDec);
		eps(sp1, sp1.stopState);
		eps(spDec, b1);
		eps(spDec, b2);
		bSp.chainAtoms(0, b1, spDec.endState, T_B, T_C);
		bSp.chainAtoms(0, b2, spDec.endState, T_B, T_A);
		eps(spDec.endState, sp0.stopState);
		List<String> spNames = Arrays.asList("r0", "empty");
		MSLLResult<Void> spRes = interp("Spine.g4", spNames, finish(bSp), tok(T_A, "a"), tok(T_B, "b"), tok(T_C, "c")).parse(0);
		assertTrue(spRes.isSuccess());
		assertEquals("(r0 a empty b c)", spRes.getTrees().get(0).toStringTree(spNames));

		// 6. Direct passing PrecedencePredicateTransition during fork
		AtnBuilder bPf = AtnBuilder.parser(T_STAR);
		RuleStartState pfs = bPf.precRule(0);
		BasicBlockStartState pfDec = bPf.block(0);
		BasicState pf1 = bPf.basic(0), pf2 = bPf.basic(0);
		eps(pfs, pfDec);
		precPred(pfDec, pf1, 2);
		eps(pfDec, pf2);
		atom(pf1, pfDec.endState, T_A);
		atom(pf2, pfDec.endState, T_A);
		eps(pfDec.endState, pfs.stopState);
		MSLLResult<Void> pfRes = interp("PrecPass.g4", Collections.singletonList("e"), finish(bPf), tok(T_A, "a")).parse(0);
		assertTrue(pfRes.isSuccess());
		assertTrue(pfRes.isAmbiguous());
		assertEquals(2, pfRes.getTrees().size());

		// 7. SET, RANGE, NOT_SET, WILDCARD (match, non-EOF mismatch, EOF mismatch) + unknown transition 99 + empty eval
		AtnBuilder bSet = AtnBuilder.parser(T_STAR);
		RuleStartState sts = bSet.rule(0);
		BasicState st1 = bSet.basic(0), st2 = bSet.basic(0), st3 = bSet.basic(0);
		set(sts, st1, IntervalSet.of(T_A, T_B));
		range(st1, st2, T_B, T_C);
		notSet(st2, st3, IntervalSet.of(T_A));
		wild(st3, sts.stopState);
		ATN setAtn = finish(bSet);
		MSLLResult<Void> setOk = interp("Set.g4", RULE_S, setAtn, tok(T_A, "a"), tok(T_B, "b"), tok(T_C, "c"), tok(T_INT, "9")).parse(0);
		assertTrue(setOk.isSuccess());
		assertEquals("(s a b c 9)", setOk.getTrees().get(0).toStringTree(RULE_S));
		MSLLResult<Void> setMis = interp("Set.g4", RULE_S, setAtn, tok(T_PLUS, "+")).parse(0);
		assertFalse(setMis.isSuccess());
		assertTrue(setMis.getFarthestDeathTrace().getReason().contains("set/wildcard"));
		assertFalse(interp("Set.g4", RULE_S, setAtn).parse(0).isSuccess());

		AtnBuilder bUnk = AtnBuilder.parser(-1);
		RuleStartState us = bUnk.rule(0);
		us.addTransition(new Transition(us.stopState) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		});
		assertFalse(interp("Unk.g4", RULE_S, bUnk.buildRaw()).parse(0).isSuccess());

		AtnBuilder bEmpEval = AtnBuilder.parser(T_STAR);
		RuleStartState ee = bEmpEval.rule(0);
		eps(ee, ee.stopState);
		MSLLResult<String> eeRes = interp("EmptyEval.g4", RULE_S, finish(bEmpEval)).parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token t) { return t.getText(); }
			@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) {
				assertTrue(vals.isEmpty());
				assertTrue(toks.isEmpty());
				return "EMPTY";
			}
		});
		assertTrue(eeRes.isSuccess());
		assertTrue(eeRes.isInputExhausted());
		assertEquals(Collections.singletonList("EMPTY"), eeRes.getValues());
	}

	@Test
	public void testInputExhaustedPostEofDrainDecisionAndResultConstructors() {
		ParserRuleContext dummyTree = new ParserRuleContext();
		MSLLResult<Void> partial = new MSLLResult<Void>(Collections.singletonList(dummyTree),
			Collections.<Void>emptyList(), Collections.<ConflictDeathTrace>emptyList(), 1, 0, 1, false, false);
		assertFalse(partial.isInputExhausted());
		assertFalse(partial.isSuccess());
		assertFalse(partial.isTruncated());

		MSLLResult<String> emptyTrunc = new MSLLResult<String>(Collections.<ParserRuleContext>emptyList(),
			Collections.<String>emptyList(), Collections.<ConflictDeathTrace>emptyList(), 1, 0, 0, true);
		assertTrue(emptyTrunc.isTruncated());
		assertFalse(emptyTrunc.isInputExhausted());

		MSLLResult<String> nonEmptyOk = new MSLLResult<String>(Collections.singletonList(dummyTree),
			Collections.<String>emptyList(), Collections.<ConflictDeathTrace>emptyList(), 1, 0, 0, false);
		assertFalse(nonEmptyOk.isTruncated());
		assertTrue(nonEmptyOk.isInputExhausted());

		// Multi-edge post-EOF ATOM/SET/EPSILON
		AtnBuilder bPost = AtnBuilder.parser(T_STAR);
		RuleStartState ps = bPost.rule(0);
		BasicState afterA = bPost.basic(0), postBranch = bPost.basic(0), deadAtom = bPost.basic(0), deadSet = bPost.basic(0);
		atom(ps, afterA, T_A);
		atom(afterA, postBranch, Token.EOF);
		atom(postBranch, deadAtom, T_B);
		set(postBranch, deadSet, IntervalSet.of(T_C, T_INT));
		eps(postBranch, ps.stopState);
		eps(deadAtom, ps.stopState);
		eps(deadSet, ps.stopState);
		ATN postAtn = finish(bPost);

		MSLLResult<Void> postOk = interp("PostOk.g4", RULE_S, postAtn, tok(T_A, "a")).parse(0);
		assertTrue(postOk.isInputExhausted());
		assertTrue(postOk.isSuccess());
		assertEquals("(s a EOF)", postOk.getTrees().get(0).toStringTree(RULE_S));

		MSLLResult<String> specRej = interp("PostSpec.g4", RULE_S, postAtn, tok(T_A, "a"))
			.parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token t) { return t.getText(); }
				@Override public boolean validateAlt(int r, int a, List<String> v, List<Token> t) { return false; }
				@Override public String reduceAlt(int r, int a, List<String> v, List<Token> t) { return ""; }
			});
		assertTrue(specRej.isInputExhausted());
		assertFalse(specRej.isSuccess());

		MSLLResult<Void> prefixFail = interp("Prefix.g4", RULE_S, postAtn, tok(T_A, "a"), tok(T_B, "b")).parse(0);
		assertFalse(prefixFail.isInputExhausted());
		assertFalse(prefixFail.isSuccess());

		// Single-edge unreachable ATOM after explicit EOF
		AtnBuilder bDead = AtnBuilder.parser(T_STAR);
		RuleStartState ds = bDead.rule(0);
		BasicState da = bDead.basic(0), dEof = bDead.basic(0);
		atom(ds, da, T_A);
		atom(da, dEof, Token.EOF);
		atom(dEof, ds.stopState, T_B);
		MSLLResult<Void> dsRes = interp("DeadAtom.g4", RULE_S, finish(bDead), tok(T_A, "a")).parse(0);
		assertFalse(dsRes.isInputExhausted());
		assertFalse(dsRes.isSuccess());

		// DecisionState after explicit EOF + single-edge precedence push-recursion state stopping ff
		AtnBuilder bDec = AtnBuilder.parser(T_STAR);
		RuleStartState rs = bDec.precRule(0);
		StarLoopEntryState loopDec = bDec.add(new StarLoopEntryState(), 0);
		loopDec.precedenceRuleDecision = true;
		BasicState rAfterA = bDec.basic(0), rAfterEof = bDec.basic(0), precSelf = bDec.basic(0);
		BasicBlockStartState postDec = bDec.add(new BasicBlockStartState(), 0);
		BasicBlockStartState entryDec = bDec.add(new BasicBlockStartState(), 0);
		bDec.atn.defineDecisionState(loopDec);
		bDec.atn.defineDecisionState(postDec);
		bDec.atn.defineDecisionState(entryDec);

		eps(rs, entryDec);
		eps(entryDec, rAfterA);
		eps(entryDec, precSelf);
		precSelf.addTransition(new RuleTransition(rs, 99, 0, rAfterA));
		atom(rAfterA, loopDec, T_A);
		precPred(loopDec, rAfterEof, 10);
		eps(loopDec, rAfterEof);
		atom(rAfterEof, postDec, Token.EOF);
		atom(postDec, rs.stopState, T_B);
		eps(postDec, rs.stopState);

		MSLLResult<Void> decRes = interp("PostEofDec.g4", RULE_S, finish(bDec), tok(T_A, "a")).parse(0);
		assertTrue(decRes.isSuccess());
		assertTrue(decRes.isInputExhausted());
		assertFalse(decRes.isTruncated());
		assertEquals(2, decRes.getTrees().size());
		assertTrue(decRes.getConflictDeathTraces().isEmpty());
	}
}
