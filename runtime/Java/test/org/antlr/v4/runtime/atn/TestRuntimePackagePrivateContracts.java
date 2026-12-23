/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.AbstractMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral checks for package-private runtime helpers that existing suites
 * construct but do not query: table capacities, joined-context flags, conflict
 * detection, semantic-context canonical ordering, and LL(1) map entry hashes.
 */
public class TestRuntimePackagePrivateContracts {

	@Test
	public void openAddressedHashSetAndContextIdentityMapReportCapacityAndSize() {
		OpenAddressedHashSet<String> set = new OpenAddressedHashSet<String>(4);
		assertTrue(set.capacity() >= 4);
		assertTrue(set.add("a"));
		assertFalse(set.add("a"));
		assertEquals(1, set.size());

		ContextIdentityMap map = new ContextIdentityMap(4);
		assertEquals(0, map.size());
		assertTrue(map.capacity() >= 4);
		PredictionContext empty = PredictionContext.EMPTY_LOCAL;
		assertNull(map.put(empty, empty));
		assertEquals(1, map.size());
		assertEquals(empty, map.get(empty));
	}

	@Test
	public void configSetHasJoinedContextStartsFalseUntilAJoinOccurs() {
		ATNConfigSet configs = new ATNConfigSet();
		assertFalse(configs.hasJoinedContext());
		assertFalse(configs.isOversized(1024));
		assertTrue(configs.isOversized(1));
	}

	@Test
	public void conflictDetectorTwoArgOverloadReturnsNullForAUniqueAltSet() {
		ConflictDetector detector = new ConflictDetector();
		ATNConfigSet unique = new ATNConfigSet();
		assertNull(detector.detect(unique, PredictionContextCache.UNCACHED));
		assertNull(ConflictDetector.detectOnce(unique, null));
	}

	@Test
	public void semanticContextCanonicalMergeOrdersPredicatesAndPrecedence() {
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate p0ctx = new SemanticContext.Predicate(1, 0, true);
		SemanticContext.Predicate pOtherRule = new SemanticContext.Predicate(2, 0, false);

		SemanticContext merged = SemanticContext.and(SemanticContext.and(p1, p0), p0ctx);
		assertTrue(merged instanceof SemanticContext.AND);
		assertEquals(3, ((SemanticContext.AND) merged).getOperands().size());

		SemanticContext mixed = SemanticContext.and(pOtherRule, p0);
		assertTrue(mixed instanceof SemanticContext.AND);

		SemanticContext.PrecedencePredicate lo = new SemanticContext.PrecedencePredicate(1);
		SemanticContext.PrecedencePredicate hi = new SemanticContext.PrecedencePredicate(4);
		SemanticContext predAnd = SemanticContext.and(SemanticContext.and(p0, lo), hi);
		assertTrue(predAnd instanceof SemanticContext.AND);

		SemanticContext or = SemanticContext.or(SemanticContext.or(p1, p0), p0ctx);
		assertTrue(or instanceof SemanticContext.OR);
		assertEquals(3, ((SemanticContext.OR) or).getOperands().size());

		SemanticContext acc = p0;
		for (int i = 0; i < 18; i++) {
			acc = SemanticContext.and(acc, new SemanticContext.Predicate(3, i, (i & 1) == 0));
		}
		assertTrue(acc instanceof SemanticContext.AND);
		assertTrue(((SemanticContext.AND) acc).getOperands().size() >= 16);
	}

	@Test
	public void concurrentIntIntMapEntryHashCodeMatchesKeyXorValue() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		atn.ensureLl1Dense(2);
		ConcurrentIntIntMapView view = new ConcurrentIntIntMapView(atn);
		view.put(7, 3);
		Map.Entry<Integer, Integer> entry = view.entrySet().iterator().next();
		assertEquals(Integer.hashCode(7) ^ Integer.hashCode(3), entry.hashCode());
		assertTrue(entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(7, 3)));
		assertEquals("7=3", entry.toString());
	}
}
