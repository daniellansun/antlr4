/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.LogManager;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Chunk 8 runtime startup optimizations ({@link LogManager},
 * {@link ATNSerializer}, and {@link LL1Analyzer#createSingleThreaded(ATN)}).
 */
public class TestChunk8StartupAndLL1Pool {
	private static final Pattern LOG_RECORD_PATTERN =
		Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}:\\d{3} comp .+:\\d+ hello$");

	@Test
	public void testLogManagerLazyTimeFormatting() {
		LogManager mgr = new LogManager();
		assertEquals("", mgr.toString());
		mgr.log("comp", "hello");
		String line = mgr.toString().trim();
		assertTrue("Unexpected LogManager format: " + line, LOG_RECORD_PATTERN.matcher(line).matches());
	}

	@Test
	public void testAtnSerializerHasZeroInvokeDynamicAndRoundTripsBmpAndSmp() throws Exception {
		assertEquals(0, countInvokeDynamic(ATNSerializer.class));

		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		BasicState mid = new BasicState();
		r0.stopState = s0;
		r0.ruleIndex = 0;
		s0.ruleIndex = 0;
		mid.ruleIndex = 0;
		atn.addState(modeStart);
		atn.addState(r0);
		atn.addState(mid);
		atn.addState(s0);
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];

		modeStart.addTransition(new EpsilonTransition(r0));
		IntervalSet bmp = IntervalSet.of('a', 'z');
		IntervalSet smp = IntervalSet.of(0x10400, 0x10427);
		r0.addTransition(new SetTransition(mid, bmp));
		mid.addTransition(new SetTransition(s0, smp));

		List<String> rules = Collections.singletonList("ID");
		IntegerList serialized = ATNSerializer.getSerialized(atn, rules);
		assertNotNull(serialized);
		ATN restored = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(atn, rules));
		assertEquals(ATNType.LEXER, restored.grammarType);
		assertEquals(atn.states.size(), restored.states.size());
		Transition t1 = restored.states.get(r0.stateNumber).transition(0);
		Transition t2 = restored.states.get(mid.stateNumber).transition(0);
		assertEquals(bmp, t1.label());
		assertEquals(smp, t2.label());
	}

	@Test
	public void testSingleThreadedLl1AnalyzerMatchesStatelessAndFallsBackAcrossThreads() throws Exception {
		ATN atn = buildParserAtnWithNotSetAndPredicate();
		DecisionState dec = atn.decisionToState.get(0);

		LL1Analyzer stateless = new LL1Analyzer(atn);
		final LL1Analyzer pooled = LL1Analyzer.createSingleThreaded(atn);

		assertNull(pooled.getDecisionLookahead(null));

		IntervalSet[] expectedDec = stateless.getDecisionLookahead(dec);
		for (int i = 0; i < 4; i++) {
			IntervalSet[] actual = pooled.getDecisionLookahead(dec);
			assertEquals(Arrays.toString(expectedDec), Arrays.toString(actual));
		}

		for (LL1Analyzer.PredicatePolicy policy : LL1Analyzer.PredicatePolicy.values()) {
			IntervalSet expTrue = stateless.LOOK(dec, atn.ruleToStopState[0], PredictionContext.EMPTY_LOCAL, policy, true);
			IntervalSet actTrue = pooled.LOOK(dec, atn.ruleToStopState[0], PredictionContext.EMPTY_LOCAL, policy, true);
			assertEquals("Policy mismatch (addEOF=true): " + policy, expTrue, actTrue);

			IntervalSet expFalse = stateless.LOOK(dec, atn.ruleToStopState[0], PredictionContext.EMPTY_LOCAL, policy, false);
			IntervalSet actFalse = pooled.LOOK(dec, atn.ruleToStopState[0], PredictionContext.EMPTY_LOCAL, policy, false);
			assertEquals("Policy mismatch (addEOF=false): " + policy, expFalse, actFalse);
		}

		IntervalSet expDirect = stateless.LOOK(dec, PredictionContext.EMPTY_LOCAL);
		assertEquals(expDirect, pooled.LOOK(dec, PredictionContext.EMPTY_LOCAL));
		assertFalse(expDirect.isNil());

		// Calling from another thread must safely fall back to unpooled local scratch.
		ExecutorService exec = Executors.newSingleThreadExecutor();
		try {
			Future<IntervalSet> f = exec.submit(new Callable<IntervalSet>() {
				@Override
				public IntervalSet call() {
					return pooled.LOOK(dec, PredictionContext.EMPTY_LOCAL);
				}
			});
			assertEquals(expDirect, f.get());
		}
		finally {
			exec.shutdownNow();
		}

		// Same-thread re-entrant LOOK call must safely fall back without corrupting active scratch.
		final boolean[] reentered = { false };
		LL1Analyzer reentrant = new LL1Analyzer(atn, Thread.currentThread()) {
			@Override
			protected void _LOOK(ATNState s, ATNState stopState, PredictionContext ctx, IntervalSet look,
								 java.util.Set<ATNConfig> lookBusy, java.util.BitSet calledRuleStack,
								 boolean seeThruPreds, boolean addEOF) {
				if (!reentered[0]) {
					reentered[0] = true;
					IntervalSet nested = LOOK(dec, PredictionContext.EMPTY_LOCAL);
					assertEquals(expDirect, nested);
				}
				super._LOOK(s, stopState, ctx, look, lookBusy, calledRuleStack, seeThruPreds, addEOF);
			}
		};
		assertEquals(expDirect, reentrant.LOOK(dec, PredictionContext.EMPTY_LOCAL));
		assertTrue(reentered[0]);
	}

	private static ATN buildParserAtnWithNotSetAndPredicate() {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		BasicBlockStartState bss = new BasicBlockStartState();
		BlockEndState bes = new BlockEndState();
		BasicState alt0 = new BasicState();
		BasicState alt1 = new BasicState();
		BasicState afterPred = new BasicState();

		r0.stopState = s0;
		bss.endState = bes;
		for (ATNState st : new ATNState[] { r0, bss, alt0, alt1, afterPred, bes, s0 }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.defineDecisionState(bss);

		r0.addTransition(new EpsilonTransition(bss));
		bss.addTransition(new EpsilonTransition(alt0));
		bss.addTransition(new EpsilonTransition(alt1));
		alt0.addTransition(new NotSetTransition(bes, IntervalSet.of(1)));
		alt1.addTransition(new PredicateTransition(afterPred, 0, 0, true));
		afterPred.addTransition(new AtomTransition(bes, 1));
		bes.addTransition(new EpsilonTransition(s0));
		return atn;
	}

	private static int countInvokeDynamic(Class<?> clazz) throws Exception {
		String res = "/" + clazz.getName().replace('.', '/') + ".class";
		byte[] bytes;
		try (InputStream in = clazz.getResourceAsStream(res)) {
			assertNotNull("Missing class resource " + res, in);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) != -1) {
				bos.write(buf, 0, n);
			}
			bytes = bos.toByteArray();
		}
		DataInputStream dis = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
		assertEquals(0xCAFEBABE, dis.readInt());
		dis.readUnsignedShort(); // minor
		dis.readUnsignedShort(); // major
		int cpCount = dis.readUnsignedShort();
		int indyCount = 0;
		for (int i = 1; i < cpCount; i++) {
			int tag = dis.readUnsignedByte();
			switch (tag) {
				case 1:
					dis.skipBytes(dis.readUnsignedShort());
					break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 17:
					dis.skipBytes(4);
					break;
				case 18:
					indyCount++;
					dis.skipBytes(4);
					break;
				case 5: case 6:
					dis.skipBytes(8);
					i++;
					break;
				case 7: case 8: case 16: case 19: case 20:
					dis.skipBytes(2);
					break;
				case 15:
					dis.skipBytes(3);
					break;
				default:
					throw new AssertionError("Unknown constant pool tag " + tag);
			}
		}
		return indyCount;
	}
}
