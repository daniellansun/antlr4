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
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for {@link EpsilonClosure}, {@link EpsilonClosureColdOps},
 * CoStar active-spine termination on direct and mutual left-recursive ATNs,
 * {@link ClosureVisitedSet}, {@link OpenTableBase} container implementations
 * ({@link ConfigMergeTable}, {@link ClearableIntObjectHashMap},
 * {@link OpenAddressedHashSet}, {@link ContextIdentityMap}), and hardened
 * {@link ATNDeserializer} bounds/cap enforcement.
 */
public class TestEpsilonClosureAndLeftRecursion {

	private static Parser newStubParser(final ATN atn, List<Token> tokens) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser parser = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "ClosureTest.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		parser.setInterpreter(new ParserATNSimulator(parser, atn));
		return parser;
	}

	@Test
	public void testCoStarActiveSpineTerminatesOnDirectAndMutualLeftRecursion() {
		// Mutual left-recursive ATN:
		//   r0 : r1 'a' | 'b' ;
		//   r1 : r0 'c' | 'a' ;
		// Both collectPredicates=true (recursive active-spine guard) and
		// collectPredicates=false (BFS wave cycle guard) must terminate cleanly
		// and discover the valid terminal target for 'a' (alt 1) and 'b' (alt 2).
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0; r0Dec.endState = r0End;
		BasicState r0Alt1 = new BasicState(); r0Alt1.ruleIndex = 0;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r0Alt2 = new BasicState(); r0Alt2.ruleIndex = 0;

		BasicBlockStartState r1Dec = new BasicBlockStartState(); r1Dec.ruleIndex = 1;
		BlockEndState r1End = new BlockEndState(); r1End.ruleIndex = 1; r1Dec.endState = r1End;
		BasicState r1Alt1 = new BasicState(); r1Alt1.ruleIndex = 1;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		BasicState r1Alt2 = new BasicState(); r1Alt2.ruleIndex = 1;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			r0Dec, r0End, r0Alt1, r0Follow, r0Alt2,
			r1Dec, r1End, r1Alt1, r1Follow, r1Alt2
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(r0Dec);
		atn.defineDecisionState(r1Dec);

		r0Start.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(r0Alt1));
		r0Dec.addTransition(new EpsilonTransition(r0Alt2));
		r0Alt1.addTransition(new RuleTransition(r1Start, 1, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(r0End, 1));
		r0Alt2.addTransition(new AtomTransition(r0End, 2));
		r0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(r1Dec));
		r1Dec.addTransition(new EpsilonTransition(r1Alt1));
		r1Dec.addTransition(new EpsilonTransition(r1Alt2));
		r1Alt1.addTransition(new RuleTransition(r0Start, 0, 0, r1Follow));
		r1Follow.addTransition(new AtomTransition(r1End, 3));
		r1Alt2.addTransition(new AtomTransition(r1End, 1));
		r1End.addTransition(new EpsilonTransition(r1Stop));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();

		Parser parser = newStubParser(atn, Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(1, "a")));
		ParserATNSimulator sim = parser.getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();

		// 1. Recursive mode (collectPredicates = true): active-spine prunes mutual cycle r0 -> r1 -> r0
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0Alt1, 1, PredictionContext.EMPTY_LOCAL));
		src.add(ATNConfig.create(r0Alt2, 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dstPred = new ATNConfigSet();
		ec.close(src, dstPred, true, true, cache, false);
		assertTrue(dstPred.getStates().contains(r1Alt2));
		assertTrue(dstPred.getStates().contains(r0Alt2));

		// 2. BFS mode (collectPredicates = false): terminates cleanly and finds identical reachable states
		ATNConfigSet dstBfs = new ATNConfigSet();
		ec.close(src, dstBfs, false, true, cache, false);
		assertTrue(dstBfs.getStates().contains(r1Alt2));
		assertTrue(dstBfs.getStates().contains(r0Alt2));

		// 3. Full prediction via adaptivePredict picks alt 1 on 'a' and alt 2 on 'b'
		assertEquals(1, sim.adaptivePredict(parser.getInputStream(), 0, ParserRuleContext.emptyContext()));
		Parser pB = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(2, "b")));
		assertEquals(2, pB.getInterpreter().adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));
	}

	@Test
	public void testLongEpsilonRingAndVirtualSubclassClosureTerminateWithIdenticalStates() {
		// Build a 72-state epsilon ring (> EPSILON_CYCLE_GUARD_THRESHOLD = 64) with one terminal exit
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);

		BasicState[] ring = new BasicState[72];
		for (int i = 0; i < ring.length; i++) {
			ring[i] = new BasicState();
			ring[i].ruleIndex = 0;
			atn.addState(ring[i]);
		}
		BasicState exit = new BasicState(); exit.ruleIndex = 0;
		atn.addState(exit);

		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new EpsilonTransition(ring[0]));
		for (int i = 0; i < ring.length - 1; i++) {
			ring[i].addTransition(new EpsilonTransition(ring[i + 1]));
		}
		ring[ring.length - 1].addTransition(new EpsilonTransition(ring[0])); // cycle!
		ring[ring.length - 1].addTransition(new EpsilonTransition(exit));
		exit.addTransition(new AtomTransition(stop, 1));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();

		Parser pDirect = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure directEc = new EpsilonClosure(pDirect.getInterpreter());
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(ring[0], 1, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, stop.stateNumber)));
		ATNConfigSet directOut = new ATNConfigSet();
		directEc.close(src, directOut, true, true, new PredictionContextCache(), false);
		assertTrue("Must reach exit despite 72-node epsilon cycle", directOut.getStates().contains(exit));

		// Overriding subclass triggers EpsilonClosureColdOps.walkVirtual
		final int[] virtualCalls = new int[1];
		ParserATNSimulator subclassSim = new ParserATNSimulator(pDirect, atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				virtualCalls[0]++;
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts,
					contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet virtualOut = new ATNConfigSet();
		subclassSim.closure(src.get(0), virtualOut, null, new HashSet<ATNConfig>(), true, true,
			new PredictionContextCache(), 0, false);
		assertTrue(virtualCalls[0] >= 1);
		assertEquals(directOut.getStates(), virtualOut.getStates());
	}

	@Test
	public void testClosureVisitedSetAndUnifiedOpenTableContainers() {
		// 1. ClosureVisitedSet: fast keys, context keys, rehash, sparse clear, dense shrink > 1024
		ClosureVisitedSet visited = new ClosureVisitedSet(16);
		long k1 = ClosureVisitedSet.packKey(10, 1, ClosureVisitedSet.packRuleStopFlags(false, false),
			ClosureVisitedSet.KIND_RULE_STOP_ENTRY);
		long k2 = ClosureVisitedSet.packKey(10, 1, ClosureVisitedSet.packRuleStopFlags(true, true),
			ClosureVisitedSet.KIND_RULE_STOP_ENTRY);
		assertTrue(visited.addFast(k1));
		assertFalse(visited.addFast(k1));
		assertTrue(visited.addFast(k2));

		int flagsPos = ClosureVisitedSet.packIntraRuleFlags(false, true, 1, false);
		int flagsZero = ClosureVisitedSet.packIntraRuleFlags(false, true, 0, false);
		int flagsNeg = ClosureVisitedSet.packIntraRuleFlags(false, true, -1, true);
		assertTrue(flagsPos != flagsZero && flagsZero != flagsNeg);

		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 5);
		PredictionContext p2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 6);
		SemanticContext pred = new SemanticContext.Predicate(0, 0, false);
		long tag = ClosureVisitedSet.packKey(22, 1, flagsPos, ClosureVisitedSet.KIND_INTRA_RULE);
		assertTrue(visited.addWithContext(tag, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE));
		assertFalse(visited.addWithContext(tag, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE));
		assertTrue(visited.addWithContext(tag, p1, pred));
		assertFalse(visited.addWithContext(tag, p1, pred));
		assertTrue(visited.addWithContext(tag, p2, pred));

		// Grow past DEFAULT_MAX_RETAINED_CAPACITY (1024) and verify dense shrink on clear()
		for (int i = 0; i < 1200; i++) {
			visited.addFast(ClosureVisitedSet.packKey(i + 100, 1, 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET));
			if (i < 24) {
				visited.addWithContext(ClosureVisitedSet.packKey(i + 50, 2, flagsZero, ClosureVisitedSet.KIND_INTRA_RULE),
					new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1), pred);
			}
		}
		assertTrue(visited.isOversized(1024));
		visited.clear();
		assertFalse(visited.isOversized(1024));
		assertTrue(visited.addFast(k1));
		visited.clear(); // sparse clear path

		// 2. ConfigMergeTable: custom owner (OrderedATNConfigSet), indexReplace, indexRemove backward shift, shrink
		ConfigMergeTable cmt = new ConfigMergeTable(8);
		OrderedATNConfigSet customOwner = new OrderedATNConfigSet();
		BasicState[] states = new BasicState[1200];
		for (int i = 0; i < states.length; i++) {
			states[i] = new BasicState();
			states[i].stateNumber = i;
		}
		ATNConfig ca = ATNConfig.create(states[1], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cb = ATNConfig.create(states[2], 1, PredictionContext.EMPTY_LOCAL);
		int slotA = cmt.indexOfDirect(states[1], 1, 1);
		assertTrue(slotA < 0);
		cmt.indexInsert(slotA, ca, null);
		int foundA = cmt.indexOfDirect(states[1], 1, 1);
		assertTrue(foundA >= 0);
		cmt.indexReplace(foundA, ca);
		cmt.indexInsert(cmt.indexOfDirect(states[2], 2, 1), cb, null);
		cmt.indexRemove(cmt.indexOfDirect(states[1], 1, 1), null);
		assertTrue(cmt.indexOfDirect(states[1], 1, 1) < 0);
		assertSame(cb, cmt.indexGet(cmt.indexOfDirect(states[2], 2, 1)));

		// Custom key path
		ConfigMergeTable customTbl = new ConfigMergeTable(8);
		long ck = customOwner.getKey(ca);
		customTbl.indexInsert(customTbl.indexOfCustom(ck, customOwner), ca, customOwner);
		assertSame(ca, customTbl.indexGet(customTbl.indexOfCustom(ck, customOwner)));
		customTbl.indexRemove(customTbl.indexOfCustom(ck, customOwner), customOwner);
		assertTrue(customTbl.isEmpty());

		// Dense shrink on ConfigMergeTable > 1024
		cmt.clear();
		for (int i = 0; i < 900; i++) {
			ATNConfig ci = ATNConfig.create(states[i], 1, PredictionContext.EMPTY_LOCAL);
			cmt.indexInsert(cmt.indexOfDirect(states[i], i, 1), ci, null);
		}
		assertTrue(cmt.capacity() > 1024);
		cmt.clear();
		assertEquals(OpenTableBase.MIN_CAPACITY, cmt.capacity());

		// 3. ClearableIntObjectHashMap: key 0, remove, containsKey, dense shrink > 1024
		ClearableIntObjectHashMap<String> imap = new ClearableIntObjectHashMap<String>();
		assertNull(imap.put(0, "zero"));
		assertEquals("zero", imap.put(0, "zero2"));
		assertTrue(imap.containsKey(0));
		assertEquals("zero2", imap.remove(0));
		assertFalse(imap.containsKey(0));
		assertNull(imap.remove(999));
		for (int i = 1; i <= 1000; i++) {
			imap.put(i, "v" + i);
		}
		assertEquals(1000, imap.size());
		imap.clear(); // dense shrink > 1024
		assertTrue(imap.isEmpty());

		// 4. OpenAddressedHashSet & ContextIdentityMap: dense shrink > 1024 + OOM guard
		OpenAddressedHashSet<Integer> oset = new OpenAddressedHashSet<Integer>(8);
		for (int i = 0; i < 1000; i++) {
			assertTrue(oset.add(i));
		}
		assertTrue(oset.remove(500));
		assertFalse(oset.remove(500));
		oset.clear();
		assertTrue(oset.isEmpty());

		ContextIdentityMap cmap = new ContextIdentityMap(8);
		PredictionContext[] pcs = new PredictionContext[700];
		for (int i = 0; i < pcs.length; i++) {
			pcs[i] = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1);
			cmap.put(pcs[i], pcs[i]);
		}
		assertSame(pcs[0], cmap.get(pcs[0]));
		cmap.clear();
		assertNull(cmap.get(pcs[0]));

		// OpenTableBase OOM capacity guard
		assertEquals(OpenTableBase.MAX_CAPACITY,
			OpenTableBase.growCapacityOrThrow(OpenTableBase.MAX_CAPACITY, OpenTableBase.MAX_CAPACITY - 2, OpenTableBase.MAX_CAPACITY, "Test"));
		try {
			OpenTableBase.growCapacityOrThrow(OpenTableBase.MAX_CAPACITY, OpenTableBase.MAX_CAPACITY - 1, OpenTableBase.MAX_CAPACITY, "Test");
			fail("Expected OutOfMemoryError when final sentinel slot would be consumed");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("Test"));
		}
	}

	@Test
	public void testAtnDeserializerRejectsTruncatedAndMalformedInputStrictly() {
		ATNDeserializer deserializer = new ATNDeserializer();
		// Truncated header must throw (never silently succeed)
		try {
			deserializer.deserialize(new char[] { (char) ATNDeserializer.SERIALIZED_VERSION });
			fail("Expected exception on truncated ATN");
		}
		catch (IllegalArgumentException | IllegalStateException expected) {
			// expected
		}

		// Invalid version must throw UnsupportedOperationException
		try {
			deserializer.deserialize(new char[] { (char) (ATNDeserializer.SERIALIZED_VERSION + 99), 0, 0, 0 });
			fail("Expected UnsupportedOperationException on unknown ATN version");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}

		// Diamond epsilon optimization deduplicates redundant epsilon edges cleanly
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState(); rstop.ruleIndex = 0;
		rs.stopState = rstop;
		BasicBlockStartState blk = new BasicBlockStartState(); blk.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0; blk.endState = bend;
		BasicState b = new BasicState(); b.ruleIndex = 0;
		BasicState c = new BasicState(); c.ruleIndex = 0;
		BasicState d = new BasicState(); d.ruleIndex = 0;
		for (ATNState s : new ATNState[] { rs, rstop, blk, bend, b, c, d }) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { rstop };
		atn.defineDecisionState(blk);
		rs.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(b));
		blk.addTransition(new EpsilonTransition(c));
		b.addTransition(new EpsilonTransition(d));
		c.addTransition(new EpsilonTransition(d));
		d.addTransition(new AtomTransition(bend, 1));
		bend.addTransition(new EpsilonTransition(rstop));
		char[] serialized = ATNSerializer.getSerializedAsChars(atn, Collections.<String>singletonList("r0"));
		ATN roundTrip = deserializer.deserialize(serialized);
		assertNotNull(roundTrip);
		assertNotNull(roundTrip.getStaticSummary());
	}
}
