/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated unit tests for {@link SemanticContext}, covering
 * {@link SemanticContext#NONE}, {@link SemanticContext.Predicate},
 * {@link SemanticContext.PrecedencePredicate}, {@link SemanticContext.AND},
 * {@link SemanticContext.OR}, precedence reduction, and canonical ordering.
 */
public class TestSemanticContext {

	private static final class StubRecognizer extends Recognizer<Token, ParserATNSimulator> {
		boolean semResult = true;
		boolean precResult = true;
		int lastRule = -1;
		int lastPred = -1;

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "stub"; }
		@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
		@Override public IntStream getInputStream() { return null; }

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			lastRule = ruleIndex;
			lastPred = predIndex;
			return semResult;
		}

		@Override
		public boolean precpred(RuleContext localctx, int precedence) {
			return precResult;
		}
	}

	/** Precedence eval that always transforms into a distinct context so AND/OR rebuild. */
	private static final class Flip extends SemanticContext {
		private final int n;

		Flip(int n) { this.n = n; }
		@Override public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) { return true; }
		@Override public SemanticContext evalPrecedence(Recognizer<?, ?> parser, RuleContext parserCallStack) { return new Flip(n + 1); }
		@Override public boolean equals(Object obj) { return obj instanceof Flip && ((Flip) obj).n == n; }
		@Override public int hashCode() { return n; }
	}

	@Test
	public void nonePredicateAndPrecedencePredicateContracts() {
		assertNotNull(SemanticContext.NONE);
		assertFalse(SemanticContext.NONE instanceof SemanticContext.Predicate);
		SemanticContext.Predicate def = new SemanticContext.Predicate();
		assertEquals(-1, def.ruleIndex);
		assertEquals(-1, def.predIndex);
		assertFalse(def.isCtxDependent);
		assertEquals(def.hashCode(), SemanticContext.NONE.hashCode());
		assertEquals(0x1D8713C1, SemanticContext.NONE.hashCode());
		assertEquals("{-1:-1}?", SemanticContext.NONE.toString());
		assertEquals(SemanticContext.NONE, SemanticContext.NONE);
		assertNotEquals(SemanticContext.NONE, def);
		assertNotEquals(def, SemanticContext.NONE);

		SemanticContext.Predicate p = new SemanticContext.Predicate(1, 2, true);
		assertEquals(1, p.ruleIndex);
		assertEquals(2, p.predIndex);
		assertTrue(p.isCtxDependent);
		assertEquals(p, new SemanticContext.Predicate(1, 2, true));
		assertNotEquals(p, new SemanticContext.Predicate(1, 3, true));
		assertEquals(p.hashCode(), new SemanticContext.Predicate(1, 2, true).hashCode());
		assertTrue(p.toString().contains("1:2"));

		StubRecognizer r = new StubRecognizer();
		assertTrue(p.eval(r, null));
		assertEquals(1, r.lastRule);
		assertEquals(2, r.lastPred);
		r.semResult = false;
		assertFalse(p.eval(r, null));

		// NONE eval never consults recognizer.sempred
		r.lastRule = -99;
		r.lastPred = -99;
		assertTrue(SemanticContext.NONE.eval(r, null));
		assertEquals(-99, r.lastRule);
		assertEquals(-99, r.lastPred);
		assertSame(SemanticContext.NONE, SemanticContext.NONE.evalPrecedence(r, null));

		SemanticContext.PrecedencePredicate pp = new SemanticContext.PrecedencePredicate(3);
		assertEquals(3, pp.precedence);
		assertEquals(pp, new SemanticContext.PrecedencePredicate(3));
		assertNotEquals(pp, new SemanticContext.PrecedencePredicate(4));
		assertEquals(0, pp.compareTo(new SemanticContext.PrecedencePredicate(3)));
		assertTrue(pp.compareTo(new SemanticContext.PrecedencePredicate(5)) < 0);
		assertTrue(pp.toString().contains("3"));
		r.precResult = true;
		assertTrue(pp.eval(r, null));
		assertSame(SemanticContext.NONE, pp.evalPrecedence(r, null));
		r.precResult = false;
		assertFalse(pp.eval(r, null));
		assertNull(pp.evalPrecedence(r, null));
	}

	@Test
	public void andOrFactoryEvalPrecedenceReductionAndEquality() {
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(1, 2, false);

		assertSame(p1, SemanticContext.and(null, p1));
		assertSame(p0, SemanticContext.and(p0, null));
		assertSame(p0, SemanticContext.and(SemanticContext.NONE, p0));
		assertSame(p1, SemanticContext.and(p1, SemanticContext.NONE));
		assertSame(p1, SemanticContext.or(null, p1));
		assertSame(p0, SemanticContext.or(p0, null));
		assertSame(SemanticContext.NONE, SemanticContext.or(SemanticContext.NONE, p0));
		assertSame(SemanticContext.NONE, SemanticContext.or(p0, SemanticContext.NONE));

		SemanticContext and = SemanticContext.and(p0, p1);
		assertTrue(and instanceof SemanticContext.AND && and.equals(and) && and.toString().contains("&&"));
		assertEquals(2, ((SemanticContext.AND) and).getOperands().size());
		assertEquals(and, new SemanticContext.AND(p0, p1));
		assertEquals(and.hashCode(), new SemanticContext.AND(p0, p1).hashCode());
		assertFalse(and.equals(null) || and.equals(p0) || and.equals(new SemanticContext.AND(p0, p0)));

		SemanticContext or = SemanticContext.or(p0, p1);
		assertTrue(or instanceof SemanticContext.OR && or.equals(or) && or.toString().contains("||"));
		assertEquals(2, ((SemanticContext.OR) or).getOperands().size());
		assertEquals(or, new SemanticContext.OR(p0, p1));
		assertEquals(or.hashCode(), new SemanticContext.OR(p0, p1).hashCode());
		assertFalse(or.equals(null) || or.equals(p0) || or.equals(new SemanticContext.OR(p0, p0)));

		StubRecognizer r = new StubRecognizer();
		r.semResult = true;
		assertTrue(and.eval(r, null));
		assertTrue(or.eval(r, null));
		r.semResult = false;
		assertFalse(and.eval(r, null));
		assertFalse(or.eval(r, null));

		// Single-operand collapse & nested flattening
		assertEquals(p0, SemanticContext.and(p0, p0));
		assertEquals(p0, SemanticContext.or(p0, p0));
		assertTrue(SemanticContext.and(and, p0) instanceof SemanticContext.AND);
		assertTrue(SemanticContext.or(or, p1) instanceof SemanticContext.OR);
		assertTrue(new SemanticContext.AND(new SemanticContext.AND(p0, p1), new SemanticContext.AND(p1, p2)) instanceof SemanticContext.AND);
		assertTrue(new SemanticContext.OR(new SemanticContext.OR(p0, p1), new SemanticContext.OR(p1, p2)) instanceof SemanticContext.OR);

		// Direct AND/OR precedence reduction in all 4 directions & 3+ operand collapse
		SemanticContext.PrecedencePredicate pr1 = SemanticContext.PrecedencePredicate.of(1);
		SemanticContext.PrecedencePredicate pr2 = SemanticContext.PrecedencePredicate.of(2);
		SemanticContext.PrecedencePredicate pr3 = SemanticContext.PrecedencePredicate.of(3);
		SemanticContext.PrecedencePredicate pr5 = SemanticContext.PrecedencePredicate.of(5);
		SemanticContext.PrecedencePredicate pr6 = SemanticContext.PrecedencePredicate.of(6);
		assertEquals(1, new SemanticContext.AND(p0, p0).opnds.length);
		assertEquals(pr1, new SemanticContext.AND(pr1, pr3).opnds[0]);
		assertEquals(pr1, new SemanticContext.AND(pr3, pr1).opnds[0]);
		assertEquals(pr3, new SemanticContext.OR(pr1, pr3).opnds[0]);
		assertEquals(pr3, new SemanticContext.OR(pr3, pr1).opnds[0]);
		assertEquals(pr1, SemanticContext.and(new SemanticContext.AND(pr5, pr2), pr1));
		assertEquals(pr6, SemanticContext.or(new SemanticContext.OR(pr2, pr5), pr6));
		assertEquals(SemanticContext.and(p0, pr1), SemanticContext.and(SemanticContext.and(p0, pr3), pr1));
		assertEquals(SemanticContext.and(p0, pr1), SemanticContext.and(SemanticContext.and(p0, pr1), pr3));
		assertEquals(SemanticContext.or(p0, pr5), SemanticContext.or(SemanticContext.or(p0, pr1), pr5));
		assertEquals(SemanticContext.or(p0, pr5), SemanticContext.or(SemanticContext.or(p0, pr5), pr1));
		assertNotNull(SemanticContext.and(new SemanticContext.AND(pr5, pr2), p0));

		// evalPrecedence on AND / OR (false, all-true, unchanged, partial reduction, Flip rebuild)
		r.precResult = false;
		assertNull(new SemanticContext.AND(pr2, p0).evalPrecedence(r, null));
		assertNull(new SemanticContext.OR(pr2, pr2).evalPrecedence(r, null));
		assertEquals(p0, new SemanticContext.OR(pr1, p0).evalPrecedence(r, null));
		r.precResult = true;
		assertSame(SemanticContext.NONE, new SemanticContext.AND(pr1, pr1).evalPrecedence(r, null));
		assertSame(SemanticContext.NONE, new SemanticContext.OR(pr1, p0).evalPrecedence(r, null));
		assertEquals(p0, new SemanticContext.AND(pr1, p0).evalPrecedence(r, null));
		assertSame(and, and.evalPrecedence(r, null));
		assertSame(or, or.evalPrecedence(r, null));
		assertNotNull(new SemanticContext.AND(new Flip(1), new Flip(2)).evalPrecedence(null, null));
		assertNotNull(new SemanticContext.OR(new Flip(3), new Flip(4)).evalPrecedence(null, null));
	}

	@Test
	public void canonicalOrderingHashCollisionsAndFullSortPastSixteen() {
		SemanticContext.Predicate low = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate mid = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate high = new SemanticContext.Predicate(1, 0, true);
		SemanticContext.PrecedencePredicate prec = new SemanticContext.PrecedencePredicate(2);

		SemanticContext.AND andNode = (SemanticContext.AND) SemanticContext.and(SemanticContext.and(high, mid), low);
		assertEquals(3, andNode.opnds.length);
		assertTrue(andNode.opnds[0].equals(low) || andNode.opnds[0].hashCode() <= andNode.opnds[1].hashCode());
		assertTrue(((SemanticContext.AND) SemanticContext.and(andNode, prec)).opnds.length >= 3);
		assertEquals(3, ((SemanticContext.OR) SemanticContext.or(SemanticContext.or(high, mid), low)).opnds.length);
		assertEquals(1, ((SemanticContext.PrecedencePredicate) SemanticContext.and(
			new SemanticContext.PrecedencePredicate(4), new SemanticContext.PrecedencePredicate(1))).precedence);

		// Reversed pair canonical ordering & hash-collision dedup in 3+ operands (both AND and OR)
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate p9 = new SemanticContext.Predicate(9, 0, false);
		SemanticContext.Predicate bigger = p1.hashCode() >= p9.hashCode() ? p1 : p9;
		SemanticContext.Predicate smaller = bigger == p1 ? p9 : p1;
		SemanticContext.AND pair = (SemanticContext.AND) SemanticContext.and(smaller, bigger);
		SemanticContext.AND reordered = (SemanticContext.AND) SemanticContext.and(bigger, pair);
		assertEquals(smaller, reordered.opnds[0]);
		assertEquals(bigger, reordered.opnds[1]);

		SemanticContext.Predicate probe = new SemanticContext.Predicate(4, 1, false);
		Flip sameHash = new Flip(probe.hashCode());
		SemanticContext.AND withProbe = (SemanticContext.AND) SemanticContext.and(
			probe, new SemanticContext.Predicate(8, 0, false));
		assertNotNull(SemanticContext.or(sameHash, withProbe));
		assertNotNull(SemanticContext.and(SemanticContext.and(low, probe), sameHash));

		// Full sort past 16 operands
		SemanticContext acc = low;
		for (int i = 1; i <= 16; i++) {
			acc = SemanticContext.and(acc, new SemanticContext.Predicate(i, 1, i % 2 == 0));
		}
		assertEquals(17, ((SemanticContext.AND) acc).opnds.length);

		// Direct reflective canonical sort & equal-hash comparator checks
		int cmpHL = ((Integer) invokeStatic(SemanticContext.class, "compareCanonical",
			new Class<?>[] { SemanticContext.class, SemanticContext.class }, high, low)).intValue();
		SemanticContext[] reversed = cmpHL > 0 ? new SemanticContext[] { high, low } : new SemanticContext[] { low, high };
		SemanticContext expectedFirst = reversed[1];
		invokeStatic(SemanticContext.class, "sortCanonical", new Class<?>[] { SemanticContext[].class }, (Object) reversed);
		assertEquals(expectedFirst, reversed[0]);

		Class<?>[] cmpSig = new Class<?>[] { SemanticContext.class, SemanticContext.class };
		assertTrue(((Integer) invokeStatic(SemanticContext.class, "compareCanonicalEqualHash", cmpSig, low, mid)).intValue() < 0);
		assertTrue(((Integer) invokeStatic(SemanticContext.class, "compareCanonicalEqualHash", cmpSig,
			new SemanticContext.Predicate(0, 1, false), new SemanticContext.Predicate(0, 1, true))).intValue() < 0);
		assertTrue(((Integer) invokeStatic(SemanticContext.class, "compareCanonicalEqualHash", cmpSig,
			new SemanticContext.PrecedencePredicate(1), new SemanticContext.PrecedencePredicate(3))).intValue() < 0);
		SemanticContext andL = SemanticContext.and(low, mid), andR = SemanticContext.and(low, high);
		assertTrue(((Integer) invokeStatic(SemanticContext.class, "compareCanonicalEqualHash", cmpSig, andL, andR)).intValue() != 0 || andL.equals(andR));
		SemanticContext orL = SemanticContext.or(low, mid), orR = SemanticContext.or(low, high);
		assertTrue(((Integer) invokeStatic(SemanticContext.class, "compareCanonicalEqualHash", cmpSig, orL, orR)).intValue() != 0 || orL.equals(orR));
	}
}
