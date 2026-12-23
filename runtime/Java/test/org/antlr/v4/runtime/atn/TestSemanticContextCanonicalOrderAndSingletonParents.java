/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Canonical ordering of semantic predicates, and bounded equality of array
 * contexts whose parents are singleton call stacks.
 */
public class TestSemanticContextCanonicalOrderAndSingletonParents {

	@Test
	public void andAndOrMergeOperandsIntoCanonicalOrder() throws Exception {
		SemanticContext.Predicate low = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate mid = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate high = new SemanticContext.Predicate(1, 0, true);
		SemanticContext.PrecedencePredicate prec = new SemanticContext.PrecedencePredicate(2);

		SemanticContext and = SemanticContext.and(SemanticContext.and(high, mid), low);
		assertTrue(and instanceof SemanticContext.AND);
		SemanticContext.AND andNode = (SemanticContext.AND) and;
		assertEquals(3, andNode.opnds.length);
		assertTrue(andNode.opnds[0].equals(low) || andNode.opnds[0].hashCode() <= andNode.opnds[1].hashCode());

		SemanticContext withPrec = SemanticContext.and(and, prec);
		assertTrue(withPrec instanceof SemanticContext.AND);
		assertTrue(((SemanticContext.AND) withPrec).opnds.length >= 3);

		SemanticContext or = SemanticContext.or(SemanticContext.or(high, mid), low);
		assertTrue(or instanceof SemanticContext.OR);
		assertEquals(3, ((SemanticContext.OR) or).opnds.length);

		SemanticContext folded = SemanticContext.and(
			new SemanticContext.PrecedencePredicate(4),
			new SemanticContext.PrecedencePredicate(1));
		assertEquals(1, ((SemanticContext.PrecedencePredicate) folded).precedence);

		java.lang.reflect.Method sort = SemanticContext.class.getDeclaredMethod("sortCanonical", SemanticContext[].class);
		sort.setAccessible(true);
		java.lang.reflect.Method compareOrder = SemanticContext.class.getDeclaredMethod(
			"compareCanonical", SemanticContext.class, SemanticContext.class);
		compareOrder.setAccessible(true);
		SemanticContext[] reversed = ((Integer) compareOrder.invoke(null, high, low)).intValue() > 0
			? new SemanticContext[] { high, low }
			: new SemanticContext[] { low, high };
		SemanticContext expectedFirst = reversed[1];
		sort.invoke(null, (Object) reversed);
		assertEquals(expectedFirst, reversed[0]);

		java.lang.reflect.Method compare = SemanticContext.class.getDeclaredMethod(
			"compareCanonicalEqualHash", SemanticContext.class, SemanticContext.class);
		compare.setAccessible(true);
		assertTrue(((Integer) compare.invoke(null, low, mid)).intValue() < 0);
		assertTrue(((Integer) compare.invoke(null,
			new SemanticContext.Predicate(0, 1, false),
			new SemanticContext.Predicate(0, 1, true))).intValue() < 0);
		assertTrue(((Integer) compare.invoke(null,
			new SemanticContext.PrecedencePredicate(1),
			new SemanticContext.PrecedencePredicate(3))).intValue() < 0);
		SemanticContext andLeft = SemanticContext.and(low, mid);
		SemanticContext andRight = SemanticContext.and(low, high);
		assertTrue(((Integer) compare.invoke(null, andLeft, andRight)).intValue() != 0
			|| andLeft.equals(andRight));
		SemanticContext orLeft = SemanticContext.or(low, mid);
		SemanticContext orRight = SemanticContext.or(low, high);
		assertTrue(((Integer) compare.invoke(null, orLeft, orRight)).intValue() != 0
			|| orLeft.equals(orRight));
	}

	@Test
	public void boundedEqualityRejectsSingletonParentsThatDiffer() throws Exception {
		SingletonPredictionContext leftParent = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3);
		SingletonPredictionContext rightParent = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 4);
		SingletonPredictionContext sameParent = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3);
		ArrayPredictionContext left = new ArrayPredictionContext(
			new PredictionContext[] { leftParent, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });
		ArrayPredictionContext same = new ArrayPredictionContext(
			new PredictionContext[] { sameParent, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });
		ArrayPredictionContext differentReturn = new ArrayPredictionContext(
			new PredictionContext[] { rightParent, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });

		assertTrue(left.equals(same));
		assertFalse(left.equals(differentReturn));

		java.lang.reflect.Method bounded = ArrayPredictionContext.class.getDeclaredMethod(
			"equalsBounded", ArrayPredictionContext.class, ArrayPredictionContext.class, int.class);
		bounded.setAccessible(true);
		assertEquals(16, bounded.invoke(null, left, same, 17));
		assertEquals(0, bounded.invoke(null, left, differentReturn, 17));

		SingletonPredictionContext hashedLeft = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3, 7);
		SingletonPredictionContext hashedRight = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3, 8);
		ArrayPredictionContext hashLeft = new ArrayPredictionContext(
			new PredictionContext[] { hashedLeft, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 }, 11);
		ArrayPredictionContext hashRight = new ArrayPredictionContext(
			new PredictionContext[] { hashedRight, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 }, 11);
		assertEquals(0, bounded.invoke(null, hashLeft, hashRight, 17));

		ArrayPredictionContext mixed = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 }, 11);
		assertEquals(0, bounded.invoke(null, hashLeft, mixed, 17));
	}
}
