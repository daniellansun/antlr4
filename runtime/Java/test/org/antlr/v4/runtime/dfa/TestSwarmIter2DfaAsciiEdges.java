/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * Unit and 4-thread concurrent stress tests for {@link DFAStateEdgeSupport}
 * in-place {@link ATNSimulator#ERROR} and self-loop ASCII edge updates while
 * preserving copy-on-write cloning for cross-state targets and removals.
 */
public class TestSwarmIter2DfaAsciiEdges {

	@Test
	public void testInPlaceErrorAndSelfLoopAndCopyOnWriteCrossAndNull() {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		DFA dfa = new DFA(start, 0);
		DFAState state = new DFAState(dfa, new ATNConfigSet());
		DFAState other = new DFAState(dfa, new ATNConfigSet());

		// First write allocates a fresh 128-slot array (never mutates emptyAsciiSentinel)
		state.setTarget('a', ATNSimulator.ERROR);
		DFAState[] arr1 = state.asciiEdges;
		assertSame(ATNSimulator.ERROR, state.getLexerTarget('a'));

		// Subsequent ERROR and self-loop writes mutate arr1 in place (zero clone)
		state.setTarget('b', ATNSimulator.ERROR);
		assertSame("ERROR update must mutate asciiEdges in place", arr1, state.asciiEdges);
		state.setTarget('c', state);
		assertSame("Self-loop update must mutate asciiEdges in place", arr1, state.asciiEdges);
		assertSame(ATNSimulator.ERROR, state.getLexerTarget('b'));
		assertSame(state, state.getLexerTarget('c'));

		// Cross-state target MUST still copy-on-write clone
		state.setTarget('d', other);
		DFAState[] arr2 = state.asciiEdges;
		assertNotSame("Cross-state target must copy-on-write clone", arr1, arr2);
		assertSame(other, state.getLexerTarget('d'));

		// Null removal MUST still copy-on-write clone
		state.setTarget('d', null);
		DFAState[] arr3 = state.asciiEdges;
		assertNotSame("Null removal must copy-on-write clone", arr2, arr3);
		assertNull(state.getLexerTarget('d'));
	}

	@Test
	public void testFourThreadConcurrentAsciiEdgeStress() throws Exception {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		DFA dfa = new DFA(start, 0);
		final DFAState shared = new DFAState(dfa, new ATNConfigSet());
		final DFAState[] crossTargets = new DFAState[32];
		for (int i = 0; i < crossTargets.length; i++) {
			crossTargets[i] = new DFAState(dfa, new ATNConfigSet());
		}

		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Callable<Void>> tasks = new ArrayList<Callable<Void>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				tasks.add(new Callable<Void>() {
					@Override
					public Void call() {
						for (int round = 0; round < 500; round++) {
							for (int c = 0; c < 128; c++) {
								int mod = c & 3;
								DFAState expected = mod == 0 ? ATNSimulator.ERROR
									: (mod == 1 ? shared : crossTargets[(c >>> 2) & 31]);
								if (((c + tid) & 1) == 0) {
									shared.setTarget(c, expected);
								}
								DFAState observed = shared.getLexerTarget(c);
								if (observed != null) {
									assertSame("Mismatch at c=" + c, expected, observed);
								}
							}
						}
						return null;
					}
				});
			}
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> f : futures) {
				f.get();
			}
			for (int c = 0; c < 128; c++) {
				int mod = c & 3;
				DFAState expected = mod == 0 ? ATNSimulator.ERROR
					: (mod == 1 ? shared : crossTargets[(c >>> 2) & 31]);
				assertSame(expected, shared.getLexerTarget(c));
			}
		}
		finally {
			pool.shutdownNow();
		}
	}
}
