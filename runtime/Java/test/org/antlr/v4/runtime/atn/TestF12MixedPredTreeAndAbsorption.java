/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.junit.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.ToIntFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive tests for Phase P1 {@code F12-CSE} mixed-precedence
 * {@link PredDecisionTree} compilation (exact {@code p >= currentPrec} polarity,
 * {@link PredDecisionTree#EVAL_BAIL}, {@code <= 6} atoms, {@code <= 63} node
 * cap, canonical CSE atom merging, and pure-only variable ordering) and
 * {@link SemanticContext} lattice absorption.
 */
public class TestF12MixedPredTreeAndAbsorption {

	@Test
	public void testMixedPrecedencePredDecisionTreePolarityBailBudgetAndOrdering() {
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate p3 = new SemanticContext.Predicate(0, 3, false);
		SemanticContext.Predicate p4 = new SemanticContext.Predicate(0, 4, false);
		SemanticContext.Predicate p5 = new SemanticContext.Predicate(0, 5, false);
		SemanticContext.PrecedencePredicate prec2 = SemanticContext.PrecedencePredicate.of(2);
		SemanticContext.PrecedencePredicate prec5 = SemanticContext.PrecedencePredicate.of(5);

		// 1. Mixed PrecedencePredicate + Predicate exhaustive polarity check across prec = 0..6
		// alt 1: prec(2) && p0; alt 2: prec(5) && p1; alt 3: p0 || p1
		DFAState.PredPrediction[] mixedPreds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(prec2, p0), 1),
			new DFAState.PredPrediction(SemanticContext.and(prec5, p1), 2),
			new DFAState.PredPrediction(SemanticContext.or(p0, p1), 3)
		};
		PredDecisionTree mixedTree = PredDecisionTree.compile(mixedPreds);
		assertNotNull(mixedTree);
		assertFalse(mixedTree.usesPureCse());

		ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		for (int curPrec = 0; curPrec <= 6; curPrec++) {
			for (int mask = 0; mask < 4; mask++) {
				final boolean v0 = (mask & 1) != 0;
				final boolean v1 = (mask & 2) != 0;
				final int precVal = curPrec;
				CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
				Parser p = new Parser(ts) {
					{
						_precedenceStack.clear();
						_precedenceStack.push(precVal);
					}
					@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
					@Override public String[] getRuleNames() { return new String[] { "r0" }; }
					@Override public String getGrammarFileName() { return "Mixed.g4"; }
					@Override public ATN getATN() { return dummyAtn; }
					@Override public boolean sempred(RuleContext l, int r, int idx) { return idx == 0 ? v0 : v1; }
				};

				int expectedFirst = ATN.INVALID_ALT_NUMBER;
				int expectedUnique = ATN.INVALID_ALT_NUMBER;
				for (DFAState.PredPrediction pair : mixedPreds) {
					if (pair.pred.eval(p, null)) {
						if (expectedFirst == ATN.INVALID_ALT_NUMBER) {
							expectedFirst = pair.alt;
							expectedUnique = pair.alt;
						}
						else if (expectedUnique != pair.alt) {
							expectedUnique = -1;
						}
					}
				}
				assertEquals("prec=" + curPrec + " mask=" + mask + " needUnique=false",
					expectedFirst, mixedTree.eval(p, null, false));
				assertEquals("prec=" + curPrec + " mask=" + mask + " needUnique=true",
					expectedUnique, mixedTree.eval(p, null, true));
				assertEquals("BiPredicate overload prec=" + curPrec,
					expectedUnique, mixedTree.eval(p, true, new java.util.function.BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
						@Override public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate pred) {
							return pred.eval(r, null);
						}
					}));
			}
		}

		// 2. Overridden precpred -> EVAL_BAIL, and ParserPredicateSupport falls back cleanly!
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		Parser customPrecParser = new Parser(ts) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "CustPrec.g4"; }
			@Override public ATN getATN() { return dummyAtn; }
			@Override public boolean precpred(RuleContext localctx, int precedence) { return precedence == 5; }
			@Override public boolean sempred(RuleContext l, int r, int idx) { return true; }
		};
		assertEquals(Integer.MIN_VALUE, customPrecParser._defaultPrecedence());
		assertEquals(PredDecisionTree.EVAL_BAIL, mixedTree.eval(customPrecParser, null, false));
		assertEquals(PredDecisionTree.EVAL_BAIL, mixedTree.eval(customPrecParser, false,
			new java.util.function.BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
				@Override public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate pred) { return true; }
			}));
		// Non-Parser Recognizer -> EVAL_BAIL
		F12TopLevelTestLexer lex = new F12TopLevelTestLexer(CharStreams.fromString("a"));
		assertEquals(PredDecisionTree.EVAL_BAIL, mixedTree.eval(lex, null, false));
		// evalPredicatesFast falls back to overridden precpred (prec(2)=false, prec(5)=true -> alt 2!)
		ParserATNSimulator sim = new ParserATNSimulator(customPrecParser, dummyAtn);
		assertEquals(2, sim.evalPredicatesFast(mixedPreds, mixedTree, ts, ParserRuleContext.emptyContext(), false, null));

		// 3. Redundant PrecedencePredicate still preserves precThresholds so overridden precpred bails via EVAL_BAIL!
		PredDecisionTree redundantPrecTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(p0, prec2), 1),
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(p1, 2)
		});
		assertNotNull(redundantPrecTree);
		assertEquals("Redundant prec tree must still bail on overridden precpred",
			PredDecisionTree.EVAL_BAIL, redundantPrecTree.eval(customPrecParser, null, false));
		assertEquals("Redundant prec tree BiPredicate overload must still bail on overridden precpred",
			PredDecisionTree.EVAL_BAIL, redundantPrecTree.eval(customPrecParser, false,
				new java.util.function.BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
					@Override public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate pred) { return true; }
				}));
		assertEquals("Redundant prec tree must still bail on non-Parser Recognizer",
			PredDecisionTree.EVAL_BAIL, redundantPrecTree.eval(lex, null, false));
		// Multiple (>4) prec thresholds + duplicate prec threshold exercises precBuf growth & dedup
		PredDecisionTree multiPrecTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(1), p0), 1),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(2), p0), 2),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(3), p0), 3),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(4), p0), 4),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(5), p0), 5),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.PrecedencePredicate.of(1), p1), 6)
		});
		assertNotNull(multiPrecTree);

		// 4. 6 distinct atoms compile cleanly when <= 63 nodes
		PredDecisionTree sixAtomTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.and(p0, p1), p2), 1),
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.and(p3, p4), p5), 2)
		});
		assertNotNull("6 distinct atoms within 63-node cap must compile", sixAtomTree);

		// 5a. > 63 distinct PrecedencePredicate thresholds rejected cleanly in recordPrec
		DFAState.PredPrediction[] tooManyPrecs = new DFAState.PredPrediction[65];
		for (int i = 0; i < 65; i++) {
			tooManyPrecs[i] = new DFAState.PredPrediction(
				SemanticContext.and(SemanticContext.PrecedencePredicate.of(i + 1), p0), i + 1);
		}
		assertNull(PredDecisionTree.compile(tooManyPrecs));

		// 5b. > 63 node explosion inside buildSubtree / internLeaf (6 atoms, 64 distinct subset alts)
		SemanticContext.Predicate[] six = { p0, p1, p2, p3, p4, p5 };
		List<DFAState.PredPrediction> explodeList = new ArrayList<DFAState.PredPrediction>();
		for (int m = 63; m >= 1; m--) {
			SemanticContext sc = SemanticContext.NONE;
			for (int b = 0; b < 6; b++) {
				if ((m & (1 << b)) != 0) {
					sc = SemanticContext.and(sc, six[b]);
				}
			}
			explodeList.add(new DFAState.PredPrediction(sc, m + 1));
		}
		assertNull("Pure-atom tree exceeding 63-node cap must return null",
			PredDecisionTree.compile(explodeList.toArray(new DFAState.PredPrediction[0])));
		// Mixed-prec variant hitting node cap inside bucket loop
		explodeList.add(0, new DFAState.PredPrediction(SemanticContext.and(prec2, p0), 99));
		assertNull("Mixed-prec tree exceeding 63-node cap must return null",
			PredDecisionTree.compile(explodeList.toArray(new DFAState.PredPrediction[0])));

		// 6. Canonical CSE merges 8 duplicate PredASTs into 2 atoms (<= 6) with usesPureCse() == true!
		DFAState.PredPrediction[] eightDupPreds = new DFAState.PredPrediction[8];
		for (int i = 0; i < 8; i++) {
			eightDupPreds[i] = new DFAState.PredPrediction(new SemanticContext.Predicate(0, i, false), (i % 2) + 1);
		}
		ToIntFunction<SemanticContext.Predicate> twoCanon = new ToIntFunction<SemanticContext.Predicate>() {
			@Override public int applyAsInt(SemanticContext.Predicate pred) {
				return (pred.predIndex % 2) + 1;
			}
		};
		PredDecisionTree mergedTree = PredDecisionTree.compile(eightDupPreds, twoCanon);
		assertNotNull("8 duplicate PredASTs collapsing to 2 canonical IDs must compile", mergedTree);
		assertTrue(mergedTree.usesPureCse());

		// 7. Pure-only frequency ordering vs non-allow-listed strict source order (§8.3 BCR)
		// alt 1: p0 && p1; alt 2: p1 && p2; alt 3: p1  -> freq(p1)=3, freq(p0)=1, freq(p2)=1
		DFAState.PredPrediction[] orderPreds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(p0, p1), 1),
			new DFAState.PredPrediction(SemanticContext.and(p1, p2), 2),
			new DFAState.PredPrediction(p1, 3)
		};
		ToIntFunction<SemanticContext.Predicate> allPureMapper = new ToIntFunction<SemanticContext.Predicate>() {
			@Override public int applyAsInt(SemanticContext.Predicate pred) { return pred.predIndex + 10; }
		};
		ToIntFunction<SemanticContext.Predicate> mixedPureMapper = new ToIntFunction<SemanticContext.Predicate>() {
			@Override public int applyAsInt(SemanticContext.Predicate pred) { return pred.predIndex == 2 ? 0 : pred.predIndex + 10; }
		};
		PredDecisionTree pureOrderTree = PredDecisionTree.compile(orderPreds, allPureMapper);
		PredDecisionTree sourceOrderTree = PredDecisionTree.compile(orderPreds, mixedPureMapper);
		assertNotNull(pureOrderTree);
		assertNotNull(sourceOrderTree);
		assertTrue(pureOrderTree.usesPureCse());
		assertFalse(sourceOrderTree.usesPureCse());

		final List<Integer> pureEvalOrder = new ArrayList<Integer>();
		pureOrderTree.eval(customPrecParser, false, new java.util.function.BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
			@Override public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate pred) {
				pureEvalOrder.add(pred.predIndex);
				return false; // p1=false short-circuits immediately without testing p0 or p2!
			}
		});
		assertEquals("Pure tree must test most-frequent atom p1 first and short-circuit",
			Collections.singletonList(1), pureEvalOrder);

		final List<Integer> srcEvalOrder = new ArrayList<Integer>();
		sourceOrderTree.eval(customPrecParser, false, new java.util.function.BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
			@Override public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate pred) {
				srcEvalOrder.add(pred.predIndex);
				return false;
			}
		});
		assertEquals("Non-all-pure tree must preserve source discovery order (p0 before p1)",
			Integer.valueOf(0), srcEvalOrder.get(0));
	}

	@Test
	public void testSemanticContextLatticeAbsorption() {
		SemanticContext.Predicate a = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate b = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate c = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate d = new SemanticContext.Predicate(0, 3, false);
		SemanticContext.PrecedencePredicate prec2 = SemanticContext.PrecedencePredicate.of(2);
		SemanticContext.PrecedencePredicate prec5 = SemanticContext.PrecedencePredicate.of(5);

		// Basic 2-term absorption (both operand orders)
		SemanticContext aOrB = SemanticContext.or(a, b);
		SemanticContext aAndB = SemanticContext.and(a, b);
		assertSame(a, SemanticContext.and(a, aOrB));
		assertSame(a, SemanticContext.and(aOrB, a));
		assertSame(a, SemanticContext.or(a, aAndB));
		assertSame(a, SemanticContext.or(aAndB, a));

		// Multi-operand AND/OR absorption (both orders)
		SemanticContext aAndC = SemanticContext.and(a, c);
		assertSame(aAndC, SemanticContext.and(aAndC, aOrB));
		assertSame(aAndC, SemanticContext.and(aOrB, aAndC));

		SemanticContext aOrC = SemanticContext.or(a, c);
		assertSame(aOrC, SemanticContext.or(aOrC, aAndB));
		assertSame(aOrC, SemanticContext.or(aAndB, aOrC));

		// General mergeOperands absorption: (A && C) && (D && (A || B)) == A && C && D
		SemanticContext dAndAOrB = SemanticContext.and(d, aOrB);
		assertEquals(SemanticContext.and(aAndC, d), SemanticContext.and(aAndC, dAndAOrB));
		SemanticContext dOrAAndB = SemanticContext.or(d, aAndB);
		assertEquals(SemanticContext.or(aOrC, d), SemanticContext.or(aOrC, dOrAAndB));

		// Opposite-operator subset absorption: (A || B) && (A || B || C) == (A || B)
		SemanticContext aOrBOrC = SemanticContext.or(aOrB, c);
		assertSame(aOrB, SemanticContext.and(aOrB, aOrBOrC));
		assertSame(aOrB, SemanticContext.and(aOrBOrC, aOrB));

		// Opposite-operator subset absorption: (A && B) || (A && B && C) == (A && B)
		SemanticContext aAndBAndC = SemanticContext.and(aAndB, c);
		assertSame(aAndB, SemanticContext.or(aAndB, aAndBAndC));
		assertSame(aAndB, SemanticContext.or(aAndBAndC, aAndB));

		// Precedence implication polarity: Prec(2) => Prec(5) (smaller precedence is stronger!)
		SemanticContext prec5OrA = SemanticContext.or(prec5, a);
		assertSame("Prec(2) && (Prec(5) || A) == Prec(2)", prec2, SemanticContext.and(prec2, prec5OrA));
		assertSame("(Prec(5) || A) && Prec(2) == Prec(2)", prec2, SemanticContext.and(prec5OrA, prec2));

		SemanticContext prec2OrA = SemanticContext.or(prec2, a);
		SemanticContext prec5AndPrec2OrA = SemanticContext.and(prec5, prec2OrA);
		assertTrue("Prec(5) && (Prec(2) || A) MUST NOT absorb to Prec(5)", prec5AndPrec2OrA instanceof SemanticContext.AND);

		SemanticContext prec2AndA = SemanticContext.and(prec2, a);
		assertSame("Prec(5) || (Prec(2) && A) == Prec(5)", prec5, SemanticContext.or(prec5, prec2AndA));
		assertSame("(Prec(2) && A) || Prec(5) == Prec(5)", prec5, SemanticContext.or(prec2AndA, prec5));

		SemanticContext prec5AndA = SemanticContext.and(prec5, a);
		SemanticContext prec2OrPrec5AndA = SemanticContext.or(prec2, prec5AndA);
		assertTrue("Prec(2) || (Prec(5) && A) MUST NOT absorb to Prec(2)", prec2OrPrec5AndA instanceof SemanticContext.OR);

		// Non-absorbing shapes stay intact
		SemanticContext bOrC = SemanticContext.or(b, c);
		SemanticContext nonAbsAnd = SemanticContext.and(a, bOrC);
		assertTrue(nonAbsAnd instanceof SemanticContext.AND);
		assertEquals(2, ((SemanticContext.AND) nonAbsAnd).opnds.length);

		SemanticContext bAndC = SemanticContext.and(b, c);
		SemanticContext nonAbsOr = SemanticContext.or(a, bAndC);
		assertTrue(nonAbsOr instanceof SemanticContext.OR);
		assertEquals(2, ((SemanticContext.OR) nonAbsOr).opnds.length);

		// > 64-operand filterAbsorbed path (exercises droppedArr branch)
		SemanticContext bigAnd = SemanticContext.NONE;
		for (int i = 0; i < 66; i++) {
			bigAnd = SemanticContext.and(bigAnd, new SemanticContext.Predicate(0, i, false));
		}
		SemanticContext withRedundantOr = SemanticContext.and(
			new SemanticContext.Predicate(0, 100, false),
			SemanticContext.or(new SemanticContext.Predicate(0, 0, false), new SemanticContext.Predicate(0, 200, false)));
		SemanticContext bigMerged = SemanticContext.and(bigAnd, withRedundantOr);
		assertTrue(bigMerged instanceof SemanticContext.AND);
		assertEquals("Redundant OR(p0, p200) must be absorbed from 67-operand AND",
			67, ((SemanticContext.AND) bigMerged).opnds.length);
	}

	@Test
	public void testReflectionSecurityExceptionAndLinkageErrorFailSafely() throws Exception {
		final String targetName = F12ChildLoadedSecurityParser.class.getName();
		final String resPath = targetName.replace('.', '/') + ".class";
		final byte[] classBytes;
		try (java.io.InputStream in = TestF12MixedPredTreeAndAbsorption.class.getClassLoader().getResourceAsStream(resPath)) {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int read;
			while ((read = in.read(buf)) >= 0) {
				out.write(buf, 0, read);
			}
			classBytes = out.toByteArray();
		}
		ClassLoader childCl = new ClassLoader(TestF12MixedPredTreeAndAbsorption.class.getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.endsWith("DeniedLexer")) {
					throw new SecurityException("denied classload");
				}
				if (name.endsWith("BrokenLexer")) {
					throw new LinkageError("broken classload");
				}
				if (name.equals(targetName)) {
					Class<?> c = findLoadedClass(name);
					if (c == null) {
						c = defineClass(name, classBytes, 0, classBytes.length);
					}
					if (resolve) {
						resolveClass(c);
					}
					return c;
				}
				return super.loadClass(name, resolve);
			}
		};
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		Class<?> childCls = childCl.loadClass(targetName);
		Parser childParser = (Parser) childCls.getConstructor(TokenStream.class).newInstance(ts);

		// 1. SecurityException & LinkageError from Class.forName in resolveLexerClass fail safely on all JDKs (8/17/25)
		assertNull(PredicateCseSupport.canonicalizeForRecognizer(childParser, new SemanticContext.Predicate(0, 0, false)));
		assertNull(PredicateCseSupport.canonicalizeForRecognizer(childParser, new SemanticContext.Predicate(0, 1, false)));

		// 2. Under a restrictive SecurityManager (JDK 8), cross-ClassLoader getDeclaredField throws
		//    SecurityException and must fail safely without propagating SecurityException!
		SecurityManager prev = System.getSecurityManager();
		SecurityManager denyReflection = new SecurityManager() {
			@Override
			public void checkPermission(java.security.Permission perm) {
				if (perm != null && "accessDeclaredMembers".equals(perm.getName())) {
					throw new SecurityException("denied declared members");
				}
			}
		};
		try {
			System.setSecurityManager(denyReflection);
		}
		catch (UnsupportedOperationException jdk18Plus) {
			return;
		}
		try {
			PredicateCseSupport.PredicateCseTable tbl =
				PredicateCseSupport.buildTable(childParser, childParser.getATN(), childCls, F12ChildLoadedSecurityParser.channelNames);
			assertFalse("Unverifiable symbolic field under denied accessDeclaredMembers must fail safely", tbl.hasPurePreds);
			assertEquals("LA(1)==1", PredicateCseSupport.canonicalizeForRecognizer(childParser, new SemanticContext.Predicate(0, 3, false)));
			assertNull(PredicateCseSupport.canonicalizeForRecognizer(childParser, new SemanticContext.Predicate(0, 4, false)));
		}
		finally {
			System.setSecurityManager(prev);
		}
	}

	/** Generated-style parser with its own ClassPredPolicy to test WeakReference ATN GC & reload caching. */
	public static final class GcCollectableAtnStyleParser extends TestF12PredicateCseAndMixedTree.GeneratedStyleParser {
		public GcCollectableAtnStyleParser(TokenStream input, ATN atn, int[] calls) {
			super(input, atn, calls);
		}
		@Override public String getSerializedATN() { return ""; }
		@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return super.sempred(localctx, ruleIndex, predIndex);
		}
		@Override public String getSempredText(int ruleIndex, int predIndex) {
			return super.getSempredText(ruleIndex, predIndex);
		}
	}

	private static ATN buildSinglePurePredAtn() {
		ATN a = new ATN(ATNType.PARSER, 2);
		RuleStartState s = new RuleStartState(); s.ruleIndex = 0;
		RuleStopState e = new RuleStopState(); e.ruleIndex = 0; s.stopState = e;
		a.addState(s); a.addState(e);
		a.ruleToStartState = new RuleStartState[] { s };
		a.ruleToStopState = new RuleStopState[] { e };
		s.addTransition(new PredicateTransition(e, 0, 0, false));
		return a;
	}

	private static Object[] resolveCollectableAtn(CommonTokenStream ts) {
		ATN atn1 = buildSinglePurePredAtn();
		GcCollectableAtnStyleParser p1 = new GcCollectableAtnStyleParser(ts, atn1, new int[5]);
		PredicateCseSupport.PredicateCseTable t1 = PredicateCseSupport.resolveForRecognizer(p1);
		PredicateCseSupport.PredicateCseTable t1Again = PredicateCseSupport.resolveForRecognizer(p1);
		assertTrue(t1.hasPurePreds);
		assertSame("First ATN must be cached in ClassPredPolicy", t1, t1Again);
		return new Object[] { t1, new WeakReference<ATN>(atn1) };
	}

	@Test
	public void testClassPredPolicyDoesNotPinAtnOrParserClassAndReloadStaysCached() throws Exception {
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		// Allocate ATN and Parser inside a separate frame so neither can linger in a local slot during System.gc().
		Object[] resolved = resolveCollectableAtn(ts);
		PredicateCseSupport.PredicateCseTable t1 = (PredicateCseSupport.PredicateCseTable) resolved[0];
		@SuppressWarnings("unchecked")
		WeakReference<ATN> weakAtn1 = (WeakReference<ATN>) resolved[1];
		resolved = null;

		// Verify RuntimeSymbolResolver holds parserClass via WeakReference (prevents JDK-8136353 ClassValue leak)
		// and fails safely to null when parserClassRef is cleared.
		Field resolverField = PredicateCseSupport.PredicateCseTable.class.getDeclaredField("adHocResolver");
		resolverField.setAccessible(true);
		Object resolver = resolverField.get(t1);
		assertNotNull(resolver);
		Field parserRefField = resolver.getClass().getDeclaredField("parserClassRef");
		parserRefField.setAccessible(true);
		Object refObj = parserRefField.get(resolver);
		assertTrue("RuntimeSymbolResolver must retain parserClass via WeakReference", refObj instanceof WeakReference);

		// With strong references to ATN and Parser out of scope while keeping t1 alive, ATN must be GC-collectable!
		for (int i = 0; i < 40 && weakAtn1.get() != null; i++) {
			System.gc();
			if (weakAtn1.get() != null) {
				Thread.sleep(15L);
			}
		}
		assertNull("CLASS_POLICY/CachedEntry must NOT strongly retain ATN (Groovy12142/Groovy12332)", weakAtn1.get());

		// Reloading a replacement ATN for the same parser class after GC must CAS-refresh instead of poisoning to DYNAMIC!
		ATN atn2 = buildSinglePurePredAtn();
		GcCollectableAtnStyleParser p2 = new GcCollectableAtnStyleParser(ts, atn2, new int[5]);
		PredicateCseSupport.PredicateCseTable t2 = PredicateCseSupport.resolveForRecognizer(p2);
		PredicateCseSupport.PredicateCseTable t2Again = PredicateCseSupport.resolveForRecognizer(p2);
		assertTrue(t2.hasPurePreds);
		assertNotSame("Replacement ATN must build a fresh table", t1, t2);
		assertSame("Reloaded ATN after GC must remain cached in ClassPredPolicy (not DYNAMIC)", t2, t2Again);

		// Clearing parserClassRef on t1's detached resolver must fail safely to null on both token and channel lookup.
		((WeakReference<?>) refObj).clear();
		PredicateAllowListMatcher.SymbolResolver symRes = (PredicateAllowListMatcher.SymbolResolver) resolver;
		assertNull(symRes.resolveToken(null, "A"));
		assertNull(symRes.resolveChannel("F12TopLevelTestLexer", "COMMENTS"));
	}
}
