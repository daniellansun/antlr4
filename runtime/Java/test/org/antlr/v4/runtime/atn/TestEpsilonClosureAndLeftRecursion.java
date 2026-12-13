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

	@Test(timeout = 2000)
	public void testP012IndirectLeftRecursionMergingIntoArrayPredictionContextTerminates() {
		// r0 : r1 'x' ;
		// r1 : r2 'y' | r2 'z' ;   (two call sites to r2 merge contexts into ArrayPredictionContext!)
		// r2 : r1 'w' | 'a' ;
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicState r0FollowX = new BasicState(); r0FollowX.ruleIndex = 0;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1Start.stopState = r1Stop;
		BasicBlockStartState r1Dec = new BasicBlockStartState(); r1Dec.ruleIndex = 1;
		BlockEndState r1End = new BlockEndState(); r1End.ruleIndex = 1; r1Dec.endState = r1End;
		BasicState r1Call1 = new BasicState(); r1Call1.ruleIndex = 1;
		BasicState r1FollowY = new BasicState(); r1FollowY.ruleIndex = 1;
		BasicState r1Call2 = new BasicState(); r1Call2.ruleIndex = 1;
		BasicState r1FollowZ = new BasicState(); r1FollowZ.ruleIndex = 1;

		RuleStartState r2Start = new RuleStartState(); r2Start.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2Start.stopState = r2Stop;
		BasicBlockStartState r2Dec = new BasicBlockStartState(); r2Dec.ruleIndex = 2;
		BlockEndState r2End = new BlockEndState(); r2End.ruleIndex = 2; r2Dec.endState = r2End;
		BasicState r2CallR1 = new BasicState(); r2CallR1.ruleIndex = 2;
		BasicState r2FollowW = new BasicState(); r2FollowW.ruleIndex = 2;
		BasicState r2AltA = new BasicState(); r2AltA.ruleIndex = 2;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r0FollowX,
			r1Start, r1Stop, r1Dec, r1End, r1Call1, r1FollowY, r1Call2, r1FollowZ,
			r2Start, r2Stop, r2Dec, r2End, r2CallR1, r2FollowW, r2AltA
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, r2Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		atn.defineDecisionState(r1Dec);
		atn.defineDecisionState(r2Dec);

		r0Start.addTransition(new RuleTransition(r1Start, 1, 0, r0FollowX));
		r0FollowX.addTransition(new AtomTransition(r0Stop, 1)); // 'x'
		r1Start.addTransition(new EpsilonTransition(r1Dec));
		r1Dec.addTransition(new EpsilonTransition(r1Call1));
		r1Dec.addTransition(new EpsilonTransition(r1Call2));
		r1Call1.addTransition(new RuleTransition(r2Start, 2, 0, r1FollowY));
		r1FollowY.addTransition(new AtomTransition(r1End, 2)); // 'y'
		r1Call2.addTransition(new RuleTransition(r2Start, 2, 0, r1FollowZ));
		r1FollowZ.addTransition(new AtomTransition(r1End, 3)); // 'z'
		r1End.addTransition(new EpsilonTransition(r1Stop));
		r2Start.addTransition(new EpsilonTransition(r2Dec));
		r2Dec.addTransition(new EpsilonTransition(r2CallR1));
		r2Dec.addTransition(new EpsilonTransition(r2AltA));
		r2CallR1.addTransition(new RuleTransition(r1Start, 1, 0, r2FollowW));
		r2FollowW.addTransition(new AtomTransition(r2End, 4)); // 'w'
		r2AltA.addTransition(new AtomTransition(r2End, 5)); // 'a'
		r2End.addTransition(new EpsilonTransition(r2Stop));

		for (ATNState s : atn.states) {
			if (s != null) s.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(5, "a")));
		EpsilonClosure ec = new EpsilonClosure(parser.getInterpreter());
		PredictionContextCache cache = new PredictionContextCache();

		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0Start, 1, PredictionContext.EMPTY_FULL));

		ATNConfigSet dstBfs = new ATNConfigSet();
		ec.close(src, dstBfs, false, false, cache, false);
		assertTrue("BFS closure must terminate and reach 'a' under ArrayPredictionContext cycle",
			dstBfs.getStates().contains(r2AltA));

		ATNConfigSet dstRec = new ATNConfigSet();
		ec.close(src, dstRec, true, false, cache, false);
		assertTrue("Recursive closure must terminate and reach 'a'",
			dstRec.getStates().contains(r2AltA));

		// Nullable r2 with non-nullable r1: FIRST(r0) = {'y', 'z'} ('w' requires consuming 'y' or 'z' first)
		r2AltA.removeTransition(0);
		r2AltA.addTransition(new EpsilonTransition(r2End));
		r2AltA.freezeOptimizedTransitions();
		atn.freezeStatesSnapshot();

		ATNConfigSet dstNullBfs = new ATNConfigSet();
		ec.close(src, dstNullBfs, false, false, cache, false);
		assertTrue("Must reach 'y'", dstNullBfs.getStates().contains(r1FollowY));
		assertTrue("Must reach 'z'", dstNullBfs.getStates().contains(r1FollowZ));
		assertTrue("Non-nullable r1 cannot reach 'w' without consuming a token", !dstNullBfs.getStates().contains(r2FollowW));

		// Nullable r1 variant (r1 : r2 'y'? | r2 'z'): now r1 derives epsilon so 'w' and 'x' ARE in FIRST(r0)
		// via 2nd entry through the merged ArrayPredictionContext!
		r1FollowY.addTransition(new EpsilonTransition(r1End));
		r1FollowY.freezeOptimizedTransitions();
		atn.freezeStatesSnapshot();

		ATNConfigSet dstNullR1Bfs = new ATNConfigSet();
		ec.close(src, dstNullR1Bfs, false, false, cache, false);
		assertTrue("Must reach 'x'", dstNullR1Bfs.getStates().contains(r0FollowX));
		assertTrue("Must reach 'y'", dstNullR1Bfs.getStates().contains(r1FollowY));
		assertTrue("Must reach 'z'", dstNullR1Bfs.getStates().contains(r1FollowZ));
		assertTrue("Must reach 'w' via second entry through merged ArrayPredictionContext", dstNullR1Bfs.getStates().contains(r2FollowW));
	}

	@Test(timeout = 2000)
	public void testP012NullableLeftPrefixFullContextClosurePreservesSecondEntryFollowsAndTailCallCycles() {
		// 1. Full-context closure of A : B A | 'a' ; B : ; (and nullable follow variant S : A 's' ; A : B A 'c' | ; B : ;)
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState aStart = new RuleStartState(); aStart.ruleIndex = 0;
		RuleStopState aStop = new RuleStopState(); aStop.ruleIndex = 0; aStart.stopState = aStop;
		BasicBlockStartState aDec = new BasicBlockStartState(); aDec.ruleIndex = 0;
		BlockEndState aEnd = new BlockEndState(); aEnd.ruleIndex = 0; aDec.endState = aEnd;
		BasicState aCallB = new BasicState(); aCallB.ruleIndex = 0;
		BasicState aAfterB = new BasicState(); aAfterB.ruleIndex = 0;
		BasicState aFollowC = new BasicState(); aFollowC.ruleIndex = 0;
		BasicState aAlt2 = new BasicState(); aAlt2.ruleIndex = 0;

		RuleStartState bStart = new RuleStartState(); bStart.ruleIndex = 1;
		RuleStopState bStop = new RuleStopState(); bStop.ruleIndex = 1; bStart.stopState = bStop;

		RuleStartState sStart = new RuleStartState(); sStart.ruleIndex = 2;
		RuleStopState sStop = new RuleStopState(); sStop.ruleIndex = 2; sStart.stopState = sStop;
		BasicState sFollowS = new BasicState(); sFollowS.ruleIndex = 2;

		for (ATNState st : new ATNState[] {
			aStart, aStop, aDec, aEnd, aCallB, aAfterB, aFollowC, aAlt2,
			bStart, bStop, sStart, sStop, sFollowS
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { aStart, bStart, sStart };
		atn.ruleToStopState = new RuleStopState[] { aStop, bStop, sStop };
		atn.defineDecisionState(aDec);

		aStart.addTransition(new EpsilonTransition(aDec));
		aDec.addTransition(new EpsilonTransition(aCallB));
		aDec.addTransition(new EpsilonTransition(aAlt2));
		aCallB.addTransition(new RuleTransition(bStart, 1, 0, aAfterB));
		aAfterB.addTransition(new RuleTransition(aStart, 0, 0, aFollowC));
		aFollowC.addTransition(new AtomTransition(aEnd, 2)); // 'c'
		aAlt2.addTransition(new AtomTransition(aEnd, 1));    // 'a'
		aEnd.addTransition(new EpsilonTransition(aStop));
		bStart.addTransition(new EpsilonTransition(bStop));  // B : ;
		sStart.addTransition(new RuleTransition(aStart, 0, 0, sFollowS));
		sFollowS.addTransition(new AtomTransition(sStop, 3)); // 's'

		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure ec = new EpsilonClosure(parser.getInterpreter());
		PredictionContextCache cache = new PredictionContextCache();

		// Full-context closure of A : B A 'c' | 'a' ; B : ; must contain 'a'
		ATNConfigSet srcA = new ATNConfigSet();
		srcA.add(ATNConfig.create(aCallB, 1, PredictionContext.EMPTY_FULL));
		srcA.add(ATNConfig.create(aAlt2, 2, PredictionContext.EMPTY_FULL));
		ATNConfigSet dstFull = new ATNConfigSet();
		ec.close(srcA, dstFull, true, false, cache, false);
		assertTrue("Full-context closure of A : B A | 'a' ; B : ; must contain 'a'", dstFull.getStates().contains(aAlt2));

		// Nullable variant: A : B A 'c' | ; B : ; invoked from S : A 's' ;
		// Second entry to A must NOT be dropped: both 's' (1st entry) and 'c' (2nd entry follow) must be reached!
		aAlt2.removeTransition(0);
		aAlt2.addTransition(new EpsilonTransition(aEnd));
		aAlt2.freezeOptimizedTransitions();
		atn.freezeStatesSnapshot();

		ATNConfigSet srcS = new ATNConfigSet();
		srcS.add(ATNConfig.create(sStart, 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet dstNullRec = new ATNConfigSet();
		ec.close(srcS, dstNullRec, true, false, cache, false);
		assertTrue("Recursive full-context closure must reach outer follow 's'", dstNullRec.getStates().contains(sFollowS));
		assertTrue("Recursive full-context closure must preserve 2nd-entry nullable follow 'c'", dstNullRec.getStates().contains(aFollowC));

		ATNConfigSet dstNullBfs = new ATNConfigSet();
		ec.close(srcS, dstNullBfs, false, false, cache, false);
		assertTrue("BFS full-context closure must reach outer follow 's'", dstNullBfs.getStates().contains(sFollowS));
		assertTrue("BFS full-context closure must preserve 2nd-entry nullable follow 'c'", dstNullBfs.getStates().contains(aFollowC));

		// 2. Tail-call cycle terminates cleanly in both BFS wave 0 and recursive modes via KIND_RULE_PUSH busy set
		ATN tailAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState tStart = new RuleStartState(); tStart.ruleIndex = 0;
		RuleStopState tStop = new RuleStopState(); tStop.ruleIndex = 0; tStart.stopState = tStop;
		BasicState tLeaf = new BasicState(); tLeaf.ruleIndex = 0;
		tailAtn.addState(tStart);
		tailAtn.addState(tStop);
		tailAtn.addState(tLeaf);
		tailAtn.ruleToStartState = new RuleStartState[] { tStart };
		tailAtn.ruleToStopState = new RuleStopState[] { tStop };
		RuleTransition selfTail = new RuleTransition(tStart, 0, 0, tStop);
		selfTail.optimizedTailCall = true;
		tStart.addTransition(selfTail);
		tStart.addTransition(new EpsilonTransition(tLeaf));
		tLeaf.addTransition(new AtomTransition(tStop, 1));
		for (ATNState st : tailAtn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		tailAtn.freezeStatesSnapshot();

		Parser tailParser = newStubParser(tailAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure tailEc = new EpsilonClosure(tailParser.getInterpreter());
		ATNConfigSet tailSrc = new ATNConfigSet();
		tailSrc.add(ATNConfig.create(tStart, 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet tailBfs = new ATNConfigSet();
		tailEc.close(tailSrc, tailBfs, false, false, cache, false);
		assertTrue(tailBfs.getStates().contains(tLeaf));
		ATNConfigSet tailRec = new ATNConfigSet();
		tailEc.close(tailSrc, tailRec, true, false, cache, false);
		assertTrue(tailRec.getStates().contains(tLeaf));
	}

	@Test
	public void testP016StructuralEditInvalidatesNoPredClosureEpochAndAddStateIsLinear() {
		// Chain: s0 -> s1 -> s2 (Atom 1 -> stop)
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicState s0 = new BasicState(); s0.ruleIndex = 0;
		BasicState s1 = new BasicState(); s1.ruleIndex = 0;
		BasicState s2 = new BasicState(); s2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, s0, s1, s2 }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new EpsilonTransition(s0));
		s0.addTransition(new EpsilonTransition(s1));
		s1.addTransition(new EpsilonTransition(s2));
		s2.addTransition(new AtomTransition(stop, 1));
		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure ec = new EpsilonClosure(parser.getInterpreter());
		PredictionContextCache cache = new PredictionContextCache();

		// 1. First close caches s0.noPredClosure at epoch E1
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet first = new ATNConfigSet();
		ec.close(src, first, false, true, cache, false);
		assertEquals(Collections.singleton(s2), first.getStates());
		assertNotNull(s0.noPredClosure);
		int epoch1 = s0.noPredClosure.epoch;
		assertEquals(atn.structuralEpoch(), epoch1);

		// 2. Exact stale-memo bug reproduction: addState(s3) nulls staticSummary FIRST,
		//    then s1.addTransition(s3) runs while staticSummary == null!
		BasicState s3 = new BasicState(); s3.ruleIndex = 0;
		atn.addState(s3);
		assertNull(atn.staticSummary);
		s3.addTransition(new AtomTransition(stop, 2));
		s1.addTransition(new EpsilonTransition(s3));
		assertTrue("Structural edit must increment structuralEpoch", atn.structuralEpoch() > epoch1);

		// Second close must NOT apply stale s0.noPredClosure; must discover BOTH s2 and s3!
		ATNConfigSet second = new ATNConfigSet();
		ec.close(src, second, false, true, cache, false);
		assertTrue("Edited graph must reach original target s2", second.getStates().contains(s2));
		assertTrue("Edited graph must reach newly added target s3", second.getStates().contains(s3));

		// 3. Remove edge to s2 and removeState(s2), freeze, and close again -> must reach ONLY s3!
		s1.removeTransition(0); // remove s1 -> s2
		atn.removeState(s2);
		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		ATNConfigSet third = new ATNConfigSet();
		ec.close(src, third, false, true, cache, false);
		assertEquals(Collections.singleton(s3), third.getStates());
		assertNotNull(s0.noPredClosure);
		assertEquals(atn.structuralEpoch(), s0.noPredClosure.epoch);

		// 4. defineDecisionState also bumps structuralEpoch in O(1)
		int epochBeforeDec = atn.structuralEpoch();
		BasicBlockStartState extraDec = new BasicBlockStartState(); extraDec.ruleIndex = 0;
		atn.addState(extraDec);
		atn.defineDecisionState(extraDec);
		assertTrue(atn.structuralEpoch() >= epochBeforeDec + 2);

		// 5. Deserialization addState scaling: O(1) per state (strictly proportional to N, not N^2)
		ATN smallAtomChain = buildLinearAtomChainAtn(20);
		ATN largeAtomChain = buildLinearAtomChainAtn(80);
		ATNDeserializationOptions opts = new ATNDeserializationOptions();
		opts.setOptimize(false);
		ATN dSmall = new ATNDeserializer(opts).deserialize(
			ATNSerializer.getSerializedAsChars(smallAtomChain, Collections.<String>singletonList("r0")));
		ATN dLarge = new ATNDeserializer(opts).deserialize(
			ATNSerializer.getSerializedAsChars(largeAtomChain, Collections.<String>singletonList("r0")));
		// Each state adds 1 in addState + 1 transition -> ~2*N epoch bumps, strictly linear (ratio ~4x, never ~16x)
		assertTrue("Deserialization epoch must scale linearly with state count (small="
			+ dSmall.structuralEpoch() + ", large=" + dLarge.structuralEpoch() + ")",
			dLarge.structuralEpoch() < dSmall.structuralEpoch() * 5);
		// Direct addState increments epoch by exactly 1 per state without scanning ATN.states
		ATN counterAtn = new ATN(ATNType.PARSER, 2);
		int e0 = counterAtn.structuralEpoch();
		for (int i = 0; i < 100; i++) {
			counterAtn.addState(new BasicState());
		}
		assertEquals(e0 + 100, counterAtn.structuralEpoch());
	}

	private static ATN buildLinearAtomChainAtn(int atoms) {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		ATNState prev = start;
		for (int i = 0; i < atoms; i++) {
			BasicState mid = new BasicState(); mid.ruleIndex = 0;
			atn.addState(mid);
			prev.addTransition(new AtomTransition(mid, 1));
			prev = mid;
		}
		prev.addTransition(new AtomTransition(stop, 2));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	@Test
	public void testBfsClosureWorklistStampedTablesWraparoundRehashShortCircuitsAndGcHygiene() {
		BfsClosureWorklist wl = new BfsClosureWorklist();
		ATNConfigSet emptySrc = new ATNConfigSet();

		// 1. Short-circuit depth - maxSrc < 2: hitsTable must NOT even be allocated!
		ArrayPredictionContext depth1Arr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 10, 20 });
		assertFalse(wl.isFreshReturnCycle(emptySrc, depth1Arr, 10));
		assertNotNull("depthTable caches ArrayPredictionContext depth", wl.depthTable.keys);
		assertNull("depth - maxSrc < 2 must short-circuit without touching hitsTable", wl.hitsTable.keys);

		// 2. Short-circuit prefixHits >= 2 above ArrayPredictionContext without allocating hitsTable
		PredictionContext twoFreshPrefix = new SingletonPredictionContext(
			new SingletonPredictionContext(depth1Arr, 77), 77);
		assertTrue(wl.isFreshReturnCycle(emptySrc, twoFreshPrefix, 77));
		assertNull("prefixHits >= 2 must short-circuit without touching hitsTable", wl.hitsTable.keys);

		// 3. Short-circuit tailDepth <= maxSrc (2 fresh distinct singletons above source ArrayPredictionContext -> fresh==2, tailDepth<=maxSrc)
		BasicState dummyState = new BasicState(); dummyState.stateNumber = 1;
		ATNConfigSet srcWithArr = new ATNConfigSet();
		srcWithArr.add(ATNConfig.create(dummyState, 1, depth1Arr)); // maxSrc = 1
		wl.resetCallState();
		PredictionContext twoAboveSrc = new SingletonPredictionContext(
			new SingletonPredictionContext(depth1Arr, 55), 66);
		assertFalse(wl.isFreshReturnCycle(srcWithArr, twoAboveSrc, 10));
		assertNull("tailDepth <= maxSrc with <2 prefix hits must short-circuit without touching hitsTable", wl.hitsTable.keys);

		// 4. Genuine 2-hit ArrayPredictionContext DAG populates hitsTable and caches depth across queries
		wl.resetCallState();
		ArrayPredictionContext depth2Arr = new ArrayPredictionContext(
			new PredictionContext[] { depth1Arr, PredictionContext.EMPTY_FULL },
			new int[] { 10, PredictionContext.EMPTY_FULL_STATE_KEY });
		assertTrue(wl.isFreshReturnCycle(emptySrc, depth2Arr, 10));
		assertNotNull(wl.hitsTable.keys);
		assertFalse(wl.isFreshReturnCycle(emptySrc, depth2Arr, 99));

		// 5. Retained clearBuffers() nulls ALL PredictionContext[] key references while keeping <= 1024 array
		PredictionContext[] retainedDepthKeys = wl.depthTable.keys;
		PredictionContext[] retainedHitsKeys = wl.hitsTable.keys;
		wl.clearBuffers();
		assertTrue(wl.depthTable.keys == retainedDepthKeys);
		assertTrue(wl.hitsTable.keys == retainedHitsKeys);
		for (int i = 0; i < retainedDepthKeys.length; i++) {
			assertNull("clearBuffers must null depthTable key[" + i + "]", retainedDepthKeys[i]);
		}
		for (int i = 0; i < retainedHitsKeys.length; i++) {
			assertNull("clearBuffers must null hitsTable key[" + i + "]", retainedHitsKeys[i]);
		}
		assertEquals(BfsClosureWorklist.ContextIntTable.NOT_FOUND, wl.depthTable.get(depth2Arr));
		assertEquals(BfsClosureWorklist.ContextIntTable.NOT_FOUND, wl.hitsTable.get(depth2Arr));

		// 6. Stamp wraparound (-1 -> 0 -> reset stamps[] and set stamp = 1) never returns stale values
		wl.depthTable.put(depth1Arr, 42);
		assertEquals(42, wl.depthTable.get(depth1Arr));
		wl.depthTable.put(depth1Arr, 43); // overwrite same key in same epoch
		assertEquals(43, wl.depthTable.get(depth1Arr));
		wl.depthTable.stamp = -1;
		wl.depthTable.advanceStamp();
		assertEquals(1, wl.depthTable.stamp);
		assertEquals(BfsClosureWorklist.ContextIntTable.NOT_FOUND, wl.depthTable.get(depth1Arr));

		// 7. Large DAG (> 600 distinct nodes -> grows past MAX_RETAINED_CAP=1024 to 2048) rehashes cleanly
		//    and clearBuffers() drops oversized table arrays completely (isOversized == true before trim, null after)
		PredictionContext chain = depth1Arr;
		for (int i = 0; i < 600; i++) {
			chain = new ArrayPredictionContext(
				new PredictionContext[] { chain, PredictionContext.EMPTY_FULL },
				new int[] { 100 + i, PredictionContext.EMPTY_FULL_STATE_KEY });
		}
		wl.resetCallState();
		assertFalse(wl.isFreshReturnCycle(emptySrc, chain, 99999));
		assertTrue("600+ distinct ArrayPredictionContext nodes must grow table past MAX_RETAINED_CAP",
			wl.depthTable.keys.length > BfsClosureWorklist.ContextIntTable.MAX_RETAINED_CAP);
		assertTrue(wl.isOversized(BfsClosureWorklist.ContextIntTable.MAX_RETAINED_CAP));
		wl.clearBuffers();
		assertNull("Oversized depthTable must be dropped on clearBuffers()", wl.depthTable.keys);
		assertNull("Oversized hitsTable must be dropped on clearBuffers()", wl.hitsTable.keys);
		assertFalse(wl.isOversized(BfsClosureWorklist.ContextIntTable.MAX_RETAINED_CAP));
	}

	@Test
	public void testClosureVisitedSetCtxSparseDenseClearAndBfsMultiWaveReturnStateGate() {
		// 1. ClosureVisitedSet ctx sparse-clear with lazy ctxSems (NONE never allocates ctxSems)
		ClosureVisitedSet visited = new ClosureVisitedSet(16);
		PredictionContext ctx1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext ctx2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20);
		// Grow ctxTags to 256 so sparse threshold (cap >>> 1 == 128) activates cleanly
		for (int i = 0; i < 150; i++) {
			long tag = ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx1, SemanticContext.NONE));
			assertFalse(visited.addWithContext(tag, ctx1, SemanticContext.NONE));
		}
		assertNull("SemanticContext.NONE entries must never allocate ctxSems", visited.ctxSems);
		assertEquals(-1, visited.ctxUsedCount); // dense path after rehash
		visited.clear();
		assertEquals(0, visited.ctxSize);
		assertEquals(0, visited.ctxUsedCount);

		// Medium insertion (70 entries <= cap >>> 1 with CTX_SPARSE_TRACK=256) takes sparse clear path!
		for (int i = 0; i < 70; i++) {
			long tag = ClosureVisitedSet.packKey(i + 500, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx2, SemanticContext.NONE));
		}
		assertEquals(70, visited.ctxUsedCount);
		visited.clear();
		assertEquals(0, visited.ctxSize);
		for (int i = 0; i < visited.ctxTags.length; i++) {
			assertEquals(0L, visited.ctxTags[i]);
			assertNull(visited.ctxParents[i]);
		}

		// Non-NONE SemanticContext lazily allocates ctxSems and handles equal/distinct predicates on same (tag, ctx)
		SemanticContext.Predicate predA1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate predA2 = new SemanticContext.Predicate(0, 1, false); // equal, non-identical!
		SemanticContext.Predicate predB = new SemanticContext.Predicate(0, 2, false);
		long tagP = ClosureVisitedSet.packKey(99, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
		assertTrue(visited.addWithContext(tagP, ctx1, SemanticContext.NONE));
		assertTrue(visited.addWithContext(tagP, ctx1, predA1));
		assertFalse(visited.addWithContext(tagP, ctx1, predA1));
		assertFalse(visited.addWithContext(tagP, ctx1, predA2));
		assertTrue(visited.addWithContext(tagP, ctx1, predB));
		assertFalse(visited.addWithContext(tagP, ctx1, SemanticContext.NONE));
		assertNotNull(visited.ctxSems);
		assertTrue(visited.ctxHasNonNoneSem);
		visited.clear();
		assertFalse(visited.ctxHasNonNoneSem);
		for (int i = 0; i < visited.ctxSems.length; i++) {
			assertNull(visited.ctxSems[i]);
		}

		// Dense clear on retained <= 1024 table with non-NONE sem & rehash, plus oversized > 1024 drop
		for (int i = 0; i < 300; i++) {
			long tag = ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx1, (i == 0) ? predA1 : SemanticContext.NONE));
		}
		visited.clear();
		assertFalse(visited.ctxHasNonNoneSem);
		for (int i = 0; i < 900; i++) {
			long tag = ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx1, (i == 0) ? predA1 : SemanticContext.NONE));
		}
		assertTrue(visited.ctxTags.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		assertTrue(visited.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		visited.clear();
		assertNull("Oversized ctxTags (>1024) must be dropped on clear()", visited.ctxTags);
		assertNull(visited.ctxSems);

		// 2. BfsClosureWorklist O(1) multi-wave return-state gate + stamp wraparound + table growth/trim + edge coverage
		BfsClosureWorklist wl = new BfsClosureWorklist();
		ATNConfigSet emptySrc = new ATNConfigSet();
		ArrayPredictionContext depth1Arr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 10, 20 });
		ArrayPredictionContext depth2Arr = new ArrayPredictionContext(
			new PredictionContext[] { depth1Arr, PredictionContext.EMPTY_FULL },
			new int[] { 10, PredictionContext.EMPTY_FULL_STATE_KEY });

		// Empty context, null sourceConfigs, pure singleton with fresh < 2, and unallocated rsStamps guard
		assertFalse(wl.isFreshReturnCycle(null, PredictionContext.EMPTY_LOCAL, 10));
		assertFalse(wl.isFreshReturnCycle(null, ctx1, 10));
		wl.anyRepeatedReturnState = true;
		assertFalse(wl.isFreshReturnCycleGated(emptySrc, depth2Arr, 10)); // rsStamps == null guard
		wl.anyRepeatedReturnState = false;

		// Single-wave push (even multiple pushes in the same wave 0) must NOT set anyRepeatedReturnState
		wl.recordQueuedReturnState(10, 0);
		wl.recordQueuedReturnState(10, 0);
		assertFalse(wl.anyRepeatedReturnState);
		assertFalse("Gate must short-circuit in O(1) without allocating depthTable when no state repeated across waves",
			wl.isFreshReturnCycleGated(emptySrc, depth2Arr, 10));
		assertNull("O(1) gate must not even allocate depthTable on non-repeated closures", wl.depthTable.keys);

		// Recording a second distinct wave (wave 1) flips anyRepeatedReturnState=true for state 10 ONLY
		wl.recordQueuedReturnState(10, 1);
		assertTrue(wl.anyRepeatedReturnState);
		assertFalse("Non-repeated returnState 20 stays gated out in O(1)",
			wl.isFreshReturnCycleGated(emptySrc, depth2Arr, 20));
		// Also probe across hash collisions in rsKeys (add 12 keys into 32-slot table)
		for (int k = 100; k < 112; k++) {
			wl.recordQueuedReturnState(k, 0);
		}
		assertFalse(wl.isFreshReturnCycleGated(emptySrc, depth2Arr, 99999));
		assertNull(wl.depthTable.keys);
		assertTrue("Repeated returnState 10 runs exact DAG check and detects 2 fresh occurrences",
			wl.isFreshReturnCycleGated(emptySrc, depth2Arr, 10));
		assertNotNull(wl.depthTable.keys);
		assertTrue("Small DAG populates sparse trackedCount (<64)", wl.depthTable.trackedCount > 0);
		wl.clearBuffers();
		assertEquals(0, wl.depthTable.trackedCount);
		assertFalse(wl.anyRepeatedReturnState);

		// ContextIntTable > 64 entries on a retained 256-slot table trips trackedCount=-1 and dense Arrays.fill clear
		for (int i = 0; i < 100; i++) {
			wl.depthTable.put(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i), i);
		}
		wl.clearBuffers(); // table now 256 slots, trackedCount = 0
		for (int i = 0; i < 70; i++) {
			wl.depthTable.put(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1000 + i), i);
		}
		assertEquals(-1, wl.depthTable.trackedCount);
		wl.clearBuffers();
		assertEquals(0, wl.depthTable.trackedCount);

		// Diamond DAG sharing SingletonPredictionContext & ArrayPredictionContext nodes + sourceConfigs singleton/dup
		BasicState bs = new BasicState(); bs.stateNumber = 1;
		ATNConfigSet srcWithSingleton = new ATNConfigSet();
		PredictionContext srcS = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 5);
		srcWithSingleton.add(ATNConfig.create(bs, 1, srcS));
		srcWithSingleton.add(ATNConfig.create(bs, 2, srcS)); // exercises c == prev skip
		// Shared intermediate singleton & array nodes above maxSrc=1:
		// sharedArr (depth 2) -> sharedSingle (depth 3, rs=44) -> topArr (depth 4, two branches to sharedSingle!)
		ArrayPredictionContext baseLow = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 7, 8 }); // depth 1 (<= maxSrc=1 -> branchDepth <= maxSrc branch!)
		ArrayPredictionContext sharedArr = new ArrayPredictionContext(
			new PredictionContext[] { baseLow, PredictionContext.EMPTY_FULL },
			new int[] { 44, PredictionContext.EMPTY_FULL_STATE_KEY }); // depth 2, 1 hit of 44
		PredictionContext sharedSingle = new SingletonPredictionContext(sharedArr, 44); // depth 3, 2 hits of 44
		PredictionContext aboveShared = new SingletonPredictionContext(sharedSingle, 44); // hits curCached + hits > 2 clamp!
		ArrayPredictionContext diamondTop = new ArrayPredictionContext(
			new PredictionContext[] { baseLow, sharedSingle, aboveShared },
			new int[] { 9, 55, 56 });
		wl.resetCallState();
		assertTrue(wl.isFreshReturnCycle(srcWithSingleton, diamondTop, 44));
		assertFalse(wl.isFreshReturnCycle(srcWithSingleton, diamondTop, 777)); // exercises shared cache hits on 2nd query
		wl.clearBuffers();

		// Return-state tracker stamp wraparound (-1 -> 0 -> 1) and oversized (>1024) drop
		wl.recordQueuedReturnState(5, 0);
		wl.recordQueuedReturnState(5, 1);
		assertTrue(wl.anyRepeatedReturnState);
		wl.rsStamp = -1;
		wl.resetCallState();
		assertEquals(1, wl.rsStamp);
		assertFalse(wl.anyRepeatedReturnState);
		for (int i = 0; i < 600; i++) {
			wl.recordQueuedReturnState(i, 0);
		}
		assertTrue(wl.rsKeys.length > 1024);
		assertTrue(wl.isOversized(1024));
		wl.clearBuffers();
		assertNull("Oversized rsKeys (>1024) must be dropped on clearBuffers()", wl.rsKeys);
	}

	@Test(timeout = 2000)
	public void testBlocker1ActivePushReturnsPreservedAcrossNullableContinuationCallAndDeepRecursion() {
		// Grammar:
		//   A : B C ;
		//   B : /* eps */ | B 'x' ;
		//   C : D 'z' ;
		//   D : 'y' ;
		// In recursive closure (collectPredicates=true):
		//   A pushes B (rsB). B alt 1 (nullable) pops rsB and enters C (which pushes D -> overwrites slot top!).
		//   When B alt 1 returns to B's decision, activePushReturns[top] MUST be restored to rsB so B alt 2
		//   properly bounds B 'x' (2-fresh-occurrence) without corrupting activePushReturns!
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState aStart = new RuleStartState(); aStart.ruleIndex = 0;
		RuleStopState aStop = new RuleStopState(); aStop.ruleIndex = 0; aStart.stopState = aStop;
		BasicState aAfterB = new BasicState(); aAfterB.ruleIndex = 0;

		RuleStartState bStart = new RuleStartState(); bStart.ruleIndex = 1;
		RuleStopState bStop = new RuleStopState(); bStop.ruleIndex = 1; bStart.stopState = bStop;
		BasicBlockStartState bDec = new BasicBlockStartState(); bDec.ruleIndex = 1;
		BlockEndState bEnd = new BlockEndState(); bEnd.ruleIndex = 1; bDec.endState = bEnd;
		BasicState bAltEps = new BasicState(); bAltEps.ruleIndex = 1;
		BasicState bAltRec = new BasicState(); bAltRec.ruleIndex = 1;
		BasicState bFollowX = new BasicState(); bFollowX.ruleIndex = 1;

		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 2;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 2; cStart.stopState = cStop;
		BasicState cFollowZ = new BasicState(); cFollowZ.ruleIndex = 2;

		RuleStartState dStart = new RuleStartState(); dStart.ruleIndex = 3;
		RuleStopState dStop = new RuleStopState(); dStop.ruleIndex = 3; dStart.stopState = dStop;
		BasicState dLeafY = new BasicState(); dLeafY.ruleIndex = 3;

		for (ATNState st : new ATNState[] {
			aStart, aStop, aAfterB,
			bStart, bStop, bDec, bEnd, bAltEps, bAltRec, bFollowX,
			cStart, cStop, cFollowZ,
			dStart, dStop, dLeafY
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { aStart, bStart, cStart, dStart };
		atn.ruleToStopState = new RuleStopState[] { aStop, bStop, cStop, dStop };
		atn.defineDecisionState(bDec);

		aStart.addTransition(new RuleTransition(bStart, 1, 0, aAfterB));
		aAfterB.addTransition(new RuleTransition(cStart, 2, 0, aStop));
		bStart.addTransition(new EpsilonTransition(bDec));
		bDec.addTransition(new EpsilonTransition(bAltEps));
		bDec.addTransition(new EpsilonTransition(bAltRec));
		bAltEps.addTransition(new EpsilonTransition(bEnd));
		bAltRec.addTransition(new RuleTransition(bStart, 1, 0, bFollowX));
		bFollowX.addTransition(new AtomTransition(bEnd, 1)); // 'x'
		bEnd.addTransition(new EpsilonTransition(bStop));
		cStart.addTransition(new RuleTransition(dStart, 3, 0, cFollowZ));
		cFollowZ.addTransition(new AtomTransition(cStop, 3)); // 'z'
		dStart.addTransition(new EpsilonTransition(dLeafY));
		dLeafY.addTransition(new AtomTransition(dStop, 2)); // 'y'

		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "x")));
		EpsilonClosure ec = new EpsilonClosure(parser.getInterpreter());
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(aStart, 1, PredictionContext.EMPTY_FULL));

		ATNConfigSet dstRec = new ATNConfigSet();
		ec.close(src, dstRec, true, false, cache, false);
		assertTrue("Must reach 'y' through nullable B -> C -> D", dstRec.getStates().contains(dLeafY));
		assertTrue("Must reach 'x' through sibling B alt 2 after restoring rsB", dstRec.getStates().contains(bFollowX));

		// Also verify MAJOR-1: subclassed ParserATNSimulator (walkVirtual) terminates cleanly in BOTH BFS and recursive modes!
		ParserATNSimulator virtualSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		ATNConfigSet vDstRec = new ATNConfigSet();
		virtualSim.closure(src, vDstRec, true, false, cache, false);
		assertTrue("Virtual subclass recursive closure must reach 'y'", vDstRec.getStates().contains(dLeafY));
		assertTrue("Virtual subclass recursive closure must reach 'x' and terminate", vDstRec.getStates().contains(bFollowX));

		ATNConfigSet vDstBfs = new ATNConfigSet();
		virtualSim.closure(src, vDstBfs, false, false, cache, false);
		assertTrue("Virtual subclass BFS closure must reach 'y'", vDstBfs.getStates().contains(dLeafY));
		assertTrue("Virtual subclass BFS closure must reach 'x' and terminate", vDstBfs.getStates().contains(bFollowX));

		// Also verify BFS pushRuleTransition cycle drop & duplicate push when summary is bypassed (treatEofAsEpsilon=true)
		ATNConfigSet dstBfsNoSummary = new ATNConfigSet();
		ec.close(src, dstBfsNoSummary, false, false, cache, true);
		assertTrue(dstBfsNoSummary.getStates().contains(dLeafY));
		assertTrue(dstBfsNoSummary.getStates().contains(bFollowX));

		// Deep > 32-level non-tail rule call chain exercises activePushReturns growth (32 -> 64)
		// plus direct-single-leaf summary rule push (directRuleCount > 0) and duplicate recursive rule push!
		ATN deepAtn = new ATN(ATNType.PARSER, 2);
		int depth = 36;
		RuleStartState[] starts = new RuleStartState[depth];
		RuleStopState[] stops = new RuleStopState[depth];
		for (int i = 0; i < depth; i++) {
			starts[i] = new RuleStartState(); starts[i].ruleIndex = i;
			stops[i] = new RuleStopState(); stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			deepAtn.addState(starts[i]);
			deepAtn.addState(stops[i]);
		}
		BasicState leaf = new BasicState(); leaf.ruleIndex = depth - 1;
		deepAtn.addState(leaf);
		// Duplicate branches at r0 calling r1 with identical followState exercises duplicate pushRuleTransition!
		BasicState r0Branch1 = new BasicState(); r0Branch1.ruleIndex = 0;
		BasicState r0Branch2 = new BasicState(); r0Branch2.ruleIndex = 0;
		deepAtn.addState(r0Branch1);
		deepAtn.addState(r0Branch2);
		starts[0].addTransition(new EpsilonTransition(r0Branch1));
		starts[0].addTransition(new EpsilonTransition(r0Branch2));
		r0Branch1.addTransition(new RuleTransition(starts[1], 1, 0, stops[0]));
		r0Branch2.addTransition(new RuleTransition(starts[1], 1, 0, stops[0]));
		for (int i = 1; i < depth - 1; i++) {
			starts[i].addTransition(new RuleTransition(starts[i + 1], i + 1, 0, stops[i]));
		}
		starts[depth - 1].addTransition(new EpsilonTransition(leaf));
		leaf.addTransition(new AtomTransition(stops[depth - 1], 1));
		deepAtn.ruleToStartState = starts;
		deepAtn.ruleToStopState = stops;
		for (ATNState st : deepAtn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		deepAtn.freezeStatesSnapshot();
		deepAtn.buildAndPublishStaticSummary();

		Parser deepParser = newStubParser(deepAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure deepEc = new EpsilonClosure(deepParser.getInterpreter());
		ATNConfigSet deepSrc = new ATNConfigSet();
		deepSrc.add(ATNConfig.create(starts[0], 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet deepRec = new ATNConfigSet();
		deepEc.close(deepSrc, deepRec, true, false, cache, false);
		assertTrue(deepRec.getStates().contains(leaf));
		ATNConfigSet deepBfs = new ATNConfigSet();
		deepEc.close(deepSrc, deepBfs, false, false, cache, false);
		assertTrue(deepBfs.getStates().contains(leaf));
		// Also close starting right at starts[depth - 2] (calling single-leaf starts[depth - 1]) via applyNoPredSummary direct leaf!
		ATNConfigSet directLeafSrc = new ATNConfigSet();
		directLeafSrc.add(ATNConfig.create(starts[depth - 2], 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet directLeafDst = new ATNConfigSet();
		deepEc.close(directLeafSrc, directLeafDst, false, true, cache, false);
		assertTrue(directLeafDst.getStates().contains(leaf));
	}

	@Test
	public void testAtnStateTransitionMutationsAdvanceStructuralEpochForOptimizedAndUnoptimizedStates() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		BasicState s0 = new BasicState();
		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		atn.addState(s0);
		atn.addState(s1);
		atn.addState(s2);

		// 1. Unoptimized state (optimizedTransitions == transitions), attached to ATN
		s0.addTransition(new EpsilonTransition(s1));
		s0.freezeOptimizedTransitions();
		int e1 = atn.structuralEpoch();
		s0.addTransition(new AtomTransition(s2, 1));
		assertTrue(atn.structuralEpoch() > e1);
		int e2 = atn.structuralEpoch();
		s0.setTransition(1, new AtomTransition(s2, 2));
		assertTrue(atn.structuralEpoch() > e2);
		int e3 = atn.structuralEpoch();
		s0.removeTransition(1);
		assertTrue(atn.structuralEpoch() > e3);

		// 2. Optimized state (optimizedTransitions != transitions), attached to ATN
		s0.addOptimizedTransition(new EpsilonTransition(s1));
		assertTrue(s0.isOptimized());
		int e4 = atn.structuralEpoch();
		s0.addTransition(new AtomTransition(s2, 1));
		assertTrue("addTransition on optimized state must bump structuralEpoch", atn.structuralEpoch() > e4);
		int e5 = atn.structuralEpoch();
		s0.setTransition(1, new AtomTransition(s2, 2));
		assertTrue("setTransition on optimized state must bump structuralEpoch", atn.structuralEpoch() > e5);
		int e6 = atn.structuralEpoch();
		s0.removeTransition(1);
		assertTrue("removeTransition on optimized state must bump structuralEpoch", atn.structuralEpoch() > e6);

		// 3. Detached optimized state (atn == null) mutates cleanly without NPE
		BasicState detached = new BasicState();
		detached.addTransition(new EpsilonTransition(s1));
		detached.addOptimizedTransition(new EpsilonTransition(s1));
		detached.addTransition(new AtomTransition(s2, 1));
		detached.setTransition(1, new AtomTransition(s2, 2));
		detached.removeTransition(1);
		assertEquals(1, detached.getNumberOfTransitions());
	}
}
