/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.junit.Test;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 deterministic concurrency test exercising CAS retry loops in
 * {@link Recognizer#addErrorListener} (L358, L362) and
 * {@link Recognizer#removeErrorListener} (L393, L397).
 */
public class TestCovIter3RuntimeRecognizer {

	private static final class StubRecognizer extends Recognizer<Token, ATNSimulator> {
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return null; }
		@Override public IntStream getInputStream() { return null; }
		@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		@Override public void setTokenFactory(TokenFactory input) { }
	}

	/**
	 * Listener whose {@link #equals} hook injects a concurrent mutation on the
	 * first scan of {@link Recognizer#removeErrorListener}, guaranteeing the
	 * CAS at L393 fails and loops through L397 deterministically on every run.
	 */
	private static final class CasMutatingListener extends BaseErrorListener {
		private final StubRecognizer owner;
		private final ANTLRErrorListener<? super Token> extra;
		private boolean mutated;

		CasMutatingListener(StubRecognizer owner, ANTLRErrorListener<? super Token> extra) {
			this.owner = owner;
			this.extra = extra;
		}

		@Override
		public boolean equals(Object obj) {
			if (!mutated && obj == this) {
				mutated = true;
				owner.addErrorListener(extra);
			}
			return obj == this;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(this);
		}
	}

	@Test
	public void testRemoveErrorListenerCasRetryDeterministicAndConcurrentAddCasRetry() throws Exception {
		// 1. Deterministic CAS retry on removeErrorListener (L393 false -> L397 -> retry succeeds)
		StubRecognizer rec = new StubRecognizer();
		rec.removeErrorListeners();
		BaseErrorListener extra = new BaseErrorListener();
		CasMutatingListener target = new CasMutatingListener(rec, extra);
		rec.addErrorListener(target);
		assertEquals(1, rec.getErrorListeners().size());

		rec.removeErrorListener(target);
		assertEquals(1, rec.getErrorListeners().size());
		assertTrue(rec.getErrorListeners().contains(extra));

		// 2. Concurrent add/remove contention across 4 threads to hit addErrorListener CAS retry (L358/L362)
		final StubRecognizer shared = new StubRecognizer();
		shared.removeErrorListeners();
		final int threadCount = 4;
		final int iters = 400;
		final CyclicBarrier start = new CyclicBarrier(threadCount);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		Thread[] threads = new Thread[threadCount];
		for (int t = 0; t < threadCount; t++) {
			final BaseErrorListener listener = new BaseErrorListener();
			threads[t] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						for (int i = 0; i < iters; i++) {
							shared.addErrorListener(listener);
							shared.removeErrorListener(listener);
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			}, "recognizer-cas-" + t);
			threads[t].start();
		}
		for (Thread th : threads) {
			th.join(10000L);
		}
		assertNull("Unexpected worker exception: " + failure.get(), failure.get());
		assertEquals(0, shared.getErrorListeners().size());
	}
}
