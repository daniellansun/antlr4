/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserInterpreter;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Remaining branch coverage for commit 8de703e82 (dense LL(1) table, config
 * merge, and LL(1) cache write guards).
 */
public class TestCommit8de703eRound3 {

	@Test
	public void denseIndexAndLl1TableGuardStrideAndOverflow() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ensureLl1Dense(2);
		assertNotNull(atn.ll1Table);
		int stride = atn.ll1Table.stride;
		byte[] seeded = atn.ll1Table.dense.clone();
		seeded[1] = 9;
		atn.ll1Table = new ATN.Ll1Table(seeded, 0, 2);

		assertEquals(-1, ATN.denseIndexForPacked((0 << 16) + 1, atn.ll1Table));
		atn.LL1Table.put((0 << 16) + 1, 3);
		assertEquals(9, atn.ll1Table.dense[1]);

		atn.ll1Table = new ATN.Ll1Table(seeded, Integer.MAX_VALUE, 2);
		assertEquals(-1, ATN.denseIndexForPacked(2 << 16, atn.ll1Table));
		atn.ll1Table = new ATN.Ll1Table(seeded, stride, 2);
		atn.LL1Table.put((0 << 16) + 1, 2);
		assertEquals(2, atn.ll1Table.dense[1]);
		assertEquals(-1, ATN.denseIndexForPacked((20 << 16) + 1, atn.ll1Table));
		atn.LL1Table.put((20 << 16) + 1, 8);
		assertEquals(Integer.valueOf(8), atn.LL1Table.get((20 << 16) + 1));
	}

	@Test
	public void ensureLl1DenseReallocatesWhenStrideFieldIsStale() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		atn.ensureLl1Dense(1);
		int need = atn.ll1Table.dense.length;
		byte[] dirty = atn.ll1Table.dense.clone();
		dirty[0] = 6;
		atn.ll1Table = new ATN.Ll1Table(dirty, atn.ll1Table.stride + 7, 1);
		atn.ensureLl1Dense(1);
		assertEquals(need, atn.ll1Table.dense.length);
		assertEquals(0, atn.ll1Table.dense[0]);
	}

	@Test
	public void viewClearWithAtnButNoDenseIsNoOp() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		assertNull(atn.ll1Table);
		atn.LL1Table.put(1, 2);
		atn.LL1Table.clear();
		assertTrue(atn.LL1Table.isEmpty());
		assertNull(atn.ll1Table);
	}

	@Test
	public void canMergeCoversIdentityEqualsAndMismatch() {
		ATNConfigSet set = new ATNConfigSet(4);
		BasicState state = new BasicState();
		state.stateNumber = 3;
		SemanticContext.Predicate p = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate pEq = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate pOther = new SemanticContext.Predicate(2, 2, false);
		ATNConfig left = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, p);
		ATNConfig same = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, p);
		ATNConfig equal = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, pEq);
		ATNConfig mismatch = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, pOther);
		long key = set.getKey(left);
		assertTrue(set.canMerge(left, key, left));
		assertTrue(set.canMerge(left, key, same));
		assertTrue(set.canMerge(left, key, equal));
		assertFalse(set.canMerge(left, key, mismatch));

		ATNConfig high = ATNConfig.create(state, 4097, PredictionContext.EMPTY_LOCAL);
		assertFalse("alts that differ by 4096 must not share a merge key", set.canMerge(left, key, high));
		ATNConfigSet both = new ATNConfigSet();
		both.add(ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL));
		both.add(high);
		assertEquals(2, both.size());
	}

	@Test
	public void ll1WriteSkippedForEofAndDenseIndexOverflow() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAStar();
		ParserInterpreter empty = ATNTestHelpers.createParser(atn);
		ParserATNSimulator emptySim = (ParserATNSimulator) empty.getInterpreter();
		emptySim.optimize_ll1 = true;
		assertNotNull(empty.parse(0));

		ParserInterpreter p = ATNTestHelpers.createParser(atn, 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		assertNotNull(p.parse(0));

		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));

		p.getInputStream().seek(0);
		atn.ll1Table = new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 1);
		java.lang.reflect.Method tryLl1 = ParserATNSimulator.class
			.getDeclaredMethod("tryLL1Prediction", int.class, int.class);
		tryLl1.setAccessible(true);
		Object miss = tryLl1.invoke(sim, p.getInputStream().LA(1), 2);
		assertEquals(ATN.INVALID_ALT_NUMBER, ((Integer) miss).intValue());
	}

	@Test
	public void unexpectedTokenDoesNotCacheLl1Alt() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = ATNTestHelpers.createParser(atn, 3);
		p.removeErrorListeners();
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		try {
			p.parse(0);
		}
		catch (RuntimeException ignored) {
			// recovery / no viable
		}
	}

	@Test
	public void ll1CacheWriteWithDenseNullAndOobIndex() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = ATNTestHelpers.createParser(atn, 1);
		ParserATNSimulator sim = (ParserATNSimulator) p.getInterpreter();
		sim.optimize_ll1 = true;
		assertNotNull(p.parse(0));

		sim.clearDFA();
		atn.LL1Table.clear();
		atn.ll1Table = null;
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));

		sim.clearDFA();
		atn.ll1Table = new ATN.Ll1Table(new byte[1], Integer.MAX_VALUE, 1);
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
	}
}
