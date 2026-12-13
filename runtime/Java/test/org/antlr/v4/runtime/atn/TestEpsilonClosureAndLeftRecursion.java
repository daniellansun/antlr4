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

	@Test
	public void testOpenTableBaseAndClosureVisitedSetAllContextCollisionAndClearBranches() {
		// OpenTableBase capacityFor edge cases (expectedElements <= 0 and cap >= maxCap clamp)
		assertEquals(OpenTableBase.MIN_CAPACITY, OpenTableBase.capacityFor(0, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(OpenTableBase.MIN_CAPACITY, OpenTableBase.capacityFor(-5, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(32, OpenTableBase.capacityFor(100, false, 32));

		// ClosureVisitedSet.packIntraRuleFlags across all boolean & depthClass combinations
		for (int mask = 0; mask < 8; mask++) {
			boolean sup = (mask & 1) != 0;
			boolean col = (mask & 2) != 0;
			boolean outer = (mask & 4) != 0;
			int fNeg = ClosureVisitedSet.packIntraRuleFlags(sup, col, -1, outer);
			int fZero = ClosureVisitedSet.packIntraRuleFlags(sup, col, 0, outer);
			int fPos = ClosureVisitedSet.packIntraRuleFlags(sup, col, 2, outer);
			assertTrue(fNeg != fZero && fZero != fPos);
		}

		// ClosureVisitedSet.addWithContext: EMPTY_LOCAL with non-NONE sem goes to ctx table (L149)
		ClosureVisitedSet set = new ClosureVisitedSet(16);
		long tag = ClosureVisitedSet.packKey(5, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE);
		SemanticContext.Predicate pA = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate pACopy = new SemanticContext.Predicate(0, 1, false);
		assertTrue(set.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pA));
		assertFalse(set.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pA));
		assertFalse(set.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pACopy));

		// Exact slot collision tests in ctx table (cap=16, mask=15):
		// Find a Predicate whose slot with (tag, ctx1) collides with NONE (semHash=1)
		PredictionContext ctx1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext ctx1Copy = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext ctx2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 11);
		SemanticContext.Predicate collidingPred1 = null;
		SemanticContext.Predicate collidingPred2 = null;
		int baseMix = (OpenTableBase.mix64(tag) ^ (ctx1.hashCode() * 0x9E3779B9) ^ 1);
		int targetSlot = (baseMix ^ (baseMix >>> 16)) & 15;
		for (int idx = 0; idx < 256 && collidingPred2 == null; idx++) {
			SemanticContext.Predicate cand = new SemanticContext.Predicate(0, idx, false);
			int m = OpenTableBase.mix64(tag) ^ (ctx1.hashCode() * 0x9E3779B9) ^ cand.hashCode();
			if (((m ^ (m >>> 16)) & 15) == targetSlot) {
				if (collidingPred1 == null) {
					collidingPred1 = cand;
				}
				else {
					collidingPred2 = cand;
				}
			}
		}
		assertNotNull(collidingPred1);
		assertNotNull(collidingPred2);
		// Also find a ctx2 colliding on the same slot with NONE
		PredictionContext collidingCtx = null;
		for (int rs = 12; rs < 512; rs++) {
			PredictionContext cand = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, rs);
			int m = OpenTableBase.mix64(tag) ^ (cand.hashCode() * 0x9E3779B9) ^ 1;
			if (((m ^ (m >>> 16)) & 15) == targetSlot) {
				collidingCtx = cand;
				break;
			}
		}
		assertNotNull(collidingCtx);

		// Case A: NONE inserted first (ss == null), then colliding pred inserted (L177 ss == null!)
		ClosureVisitedSet colA = new ClosureVisitedSet(16);
		assertTrue(colA.addWithContext(tag, ctx1, SemanticContext.NONE));
		assertFalse(colA.addWithContext(tag, ctx1Copy, SemanticContext.NONE)); // equal-but-distinct ctx
		assertTrue(colA.addWithContext(tag, collidingCtx, SemanticContext.NONE)); // same tag, diff ctx collision
		assertTrue(colA.addWithContext(tag, ctx1, collidingPred1)); // ss == null on probe!
		assertTrue(colA.addWithContext(tag, ctx1, collidingPred2)); // ss != null, es == null on slot 0, es != sem on slot 1!
		assertFalse(colA.addWithContext(tag, ctx1Copy, new SemanticContext.Predicate(0, collidingPred1.predIndex, false)));

		// Case B: pred inserted first (ss != null), then colliding NONE inserted (L173 ss[slot] != null!)
		ClosureVisitedSet colB = new ClosureVisitedSet(16);
		assertTrue(colB.addWithContext(tag, ctx1, collidingPred1));
		assertTrue(colB.addWithContext(tag, ctx1, SemanticContext.NONE)); // hits ss[slot] != null
		assertFalse(colB.addWithContext(tag, ctx1, SemanticContext.NONE)); // hits ss[slot] == null

		// Case C: Rehash variants (NONE-only -> needSems=false; NONE+triggering pred -> !ctxHasNonNoneSem && !isNoneSem; pred+NONE)
		ClosureVisitedSet r1 = new ClosureVisitedSet(16);
		for (int i = 0; i < 12; i++) {
			assertTrue(r1.addWithContext(tag, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 100 + i), SemanticContext.NONE));
		}
		// 13th entry triggers rehash with isNoneSem == false (while ctxHasNonNoneSem was false)
		assertTrue(r1.addWithContext(tag, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 200), pA));
		// Dense clear with ctxHasNonNoneSem == true
		r1.clear();
		// Sparse clear with ctxHasNonNoneSem == false then true
		assertTrue(r1.addWithContext(tag, ctx1, SemanticContext.NONE));
		r1.clear();
		assertTrue(r1.addWithContext(tag, ctx1, pA));
		r1.clear();
		// Dense clear with ctxHasNonNoneSem == false
		for (int i = 0; i < 20; i++) {
			assertTrue(r1.addWithContext(tag, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 300 + i), SemanticContext.NONE));
		}
		r1.clear();

		// Rehash starting with pred then NONE triggering rehash + double clear on fast table (L318)
		ClosureVisitedSet r2 = new ClosureVisitedSet(64);
		assertTrue(r2.addFast(tag));
		r2.clear(); // allocates usedSlots (cap >= 64)
		r2.clear(); // assigned == 0 && usedSlots != null (L318)
		assertTrue(r2.addWithContext(tag, ctx2, pA));
		for (int i = 0; i < 15; i++) {
			r2.addWithContext(tag, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 400 + i), SemanticContext.NONE);
		}
		r2.clear();
	}

	@Test
	public void testBfsClosureWorklistOversizedBufferCheckAndDagEdgeBranches() {
		BfsClosureWorklist wl = new BfsClosureWorklist();
		// 1. Fresh worklist: all buffers null -> isOversized false, isRetainedBufferAEmpty true
		assertFalse(wl.isOversized(8));
		assertTrue(wl.isRetainedBufferAEmpty());
		assertFalse(wl.depthTable.isOversized(8));
		assertFalse(wl.hitsTable.isOversized(8));

		// Populate hitsTable only -> hits L515 hitsTable.isOversized true & L247 true/false
		PredictionContext s1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1);
		wl.hitsTable.put(s1, 1);
		assertTrue(wl.hitsTable.isOversized(16));
		assertFalse(wl.hitsTable.isOversized(64));
		assertTrue(wl.isOversized(16));
		assertFalse(wl.isOversized(64));

		// Populate depthTable -> depthTable.isOversized
		wl.depthTable.put(s1, 1);
		assertTrue(wl.depthTable.isOversized(16));
		assertTrue(wl.isOversized(16));

		// Populate rsKeys -> rsKeys.length > maxCap
		wl.recordQueuedReturnState(7, 0);
		assertTrue(wl.isOversized(16));
		assertFalse(wl.isOversized(64));
		wl.clearBuffers();

		// Exercise bufferA and bufferB oversized & non-empty bufferA via 3-wave BFS
		ATN chainAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2.stopState = r2Stop;
		BasicState leaf = new BasicState(); leaf.ruleIndex = 2;
		BasicState leaf2 = new BasicState(); leaf2.ruleIndex = 2;
		for (ATNState st : new ATNState[] { r0, r0Stop, r1, r1Stop, r2, r2Stop, leaf, leaf2 }) {
			chainAtn.addState(st);
		}
		chainAtn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		chainAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Stop));
		r1.addTransition(new RuleTransition(r2, 2, 0, r1Stop));
		r2.addTransition(new EpsilonTransition(leaf));
		r2.addTransition(new EpsilonTransition(leaf2));
		leaf.addTransition(new AtomTransition(r2Stop, 1));
		leaf2.addTransition(new AtomTransition(r2Stop, 2));
		for (ATNState st : chainAtn.states) {
			st.freezeOptimizedTransitions();
		}
		chainAtn.freezeStatesSnapshot();
		ATNStaticSummary summary = chainAtn.getStaticSummary();
		Parser p = newStubParser(chainAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator sim = p.getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();

		// Run waves directly on wl so bufferA and bufferB are allocated and retained!
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dst = new ATNConfigSet();
		ec.curConfigs = dst;
		ec.curSourceConfigs = src;
		ec.curBusy = ec.retainedBusy();
		ec.curContextCache = cache;
		ec.curStates = chainAtn.statesSnapshot;
		ec.curSummary = summary;
		ec.curSummaryEpoch = summary.structuralEpoch;
		ec.curDirect = true;
		wl.runWaves(ec, sim, src, dst, summary, false, cache, false, true);
		assertNotNull(wl.retainedBufferA());
		assertNotNull(wl.retainedBufferB());
		assertTrue(wl.isRetainedBufferAEmpty());
		// Add a config into bufferA to exercise isRetainedBufferAEmpty() == false
		wl.retainedBufferA().add(ATNConfig.create(leaf, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(wl.isRetainedBufferAEmpty());
		// Grow bufferB larger than bufferA's capacity so bufferA.isOversized(capA)==false while bufferB.isOversized(capA)==true!
		int capA = 16;
		while (wl.retainedBufferA().isOversized(capA)) {
			capA <<= 1;
		}
		for (int i = 0; i < capA * 2; i++) {
			wl.retainedBufferB().add(ATNConfig.create(leaf, 1 + i, PredictionContext.EMPTY_LOCAL));
		}
		assertTrue(wl.isOversized(4)); // bufferA oversized
		assertFalse(wl.retainedBufferA().isOversized(capA));
		assertTrue(wl.retainedBufferB().isOversized(capA));
		assertTrue(wl.isOversized(capA)); // bufferA NOT oversized, bufferB IS oversized (L508)!
		assertFalse(wl.isOversized(1 << 20)); // none oversized
		wl.clearBuffers();

		// Stale epoch guard in runWaves (L431): bump structuralEpoch after summary was built!
		chainAtn.bumpStructuralEpoch();
		ec.visited.clear();
		ATNConfigSet dstStale = new ATNConfigSet();
		ec.curConfigs = dstStale;
		ec.curSummaryEpoch = summary.structuralEpoch;
		wl.runWaves(ec, sim, src, dstStale, summary, false, cache, false, true);
		assertTrue(dstStale.getStates().contains(leaf));
		ec.unbind();

		// 2. DAG edge branches in isFreshReturnCycle / computeMaxSourceContextDepth / computeNodeDepth / computeMaxFreshHits / computeArrayFreshHits:
		BfsClosureWorklist dag = new BfsClosureWorklist();
		// Source configs with deeper context BEFORE shallower context -> covers L631 (d <= max)
		PredictionContext d1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 50);
		PredictionContext d2 = new SingletonPredictionContext(d1, 51);
		PredictionContext d3 = new SingletonPredictionContext(d2, 52);
		ATNConfigSet srcDepths = new ATNConfigSet();
		srcDepths.add(ATNConfig.create(leaf, 1, d3)); // depth 3 first -> max=3
		srcDepths.add(ATNConfig.create(leaf, 2, d1)); // depth 1 second -> d <= max (L631 false!)
		assertFalse(dag.isFreshReturnCycle(srcDepths, d3, 10));

		// maxSrc = 1 via source config of depth 1
		ATNConfigSet srcDepth1 = new ATNConfigSet();
		srcDepth1.add(ATNConfig.create(leaf, 1, d1)); // maxSrc = 1

		// L662: computeNodeDepth hitting arrCached != NOT_FOUND via singleton over already-cached ArrayPredictionContext
		dag.resetCallState();
		ArrayPredictionContext cachedArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, d1 },
			new int[] { 20, 21 }); // depth = 2
		PredictionContext wrapArr = new SingletonPredictionContext(cachedArr, 99);
		ATNConfigSet srcCacheArr = new ATNConfigSet();
		srcCacheArr.add(ATNConfig.create(leaf, 1, cachedArr)); // caches cachedArr in depthTable
		srcCacheArr.add(ATNConfig.create(leaf, 2, wrapArr));   // peels wrapArr -> hits arrCached != NOT_FOUND (L662)!
		// Also L750 (branchDepth <= maxSrc): branch 0 depth 1 <= maxSrc(3), branch 1 parent depth 5 (> maxSrc=3 by 2 frames of 10)!
		PredictionContext ten4 = new SingletonPredictionContext(
			new SingletonPredictionContext(new SingletonPredictionContext(new SingletonPredictionContext(d1, 10), 10), 10), 10);
		ArrayPredictionContext mixedDepthArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, ten4 },
			new int[] { 30, 31 });
		assertTrue(dag.isFreshReturnCycle(srcCacheArr, new SingletonPredictionContext(mixedDepthArr, 99), 10));

		// L705 & L724: singleton chain stopping at curDepth == maxSrc while still Singleton, AND stopping at ArrayPredictionContext at curDepth == maxSrc!
		dag.resetCallState();
		PredictionContext chainToSingletonAtMaxSrc = new SingletonPredictionContext(
			new SingletonPredictionContext(d1, 88), 89); // depth 3, maxSrc=1, rs!=10 -> stops at d1 (Singleton, curDepth==1)
		ArrayPredictionContext arrDepth1 = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL },
			new int[] { 60, 61 }); // depth 1 == maxSrc
		PredictionContext singOverArrAtMaxSrc = new SingletonPredictionContext(
			new SingletonPredictionContext(arrDepth1, 88), 89); // depth 3 -> stops at arrDepth1 (Array, curDepth==1 <= maxSrc!)
		ArrayPredictionContext topL705 = new ArrayPredictionContext(
			new PredictionContext[] { chainToSingletonAtMaxSrc, singOverArrAtMaxSrc },
			new int[] { 70, 71 });
		assertFalse(dag.isFreshReturnCycle(srcDepth1, topL705, 10));

		// L709 (res > 2), L716 (++hits >= 2), L729 (total > 2), L738 (arrCached != NOT_FOUND):
		// Construct with maxSrc = 0 (sourceConfigs == null):
		dag.resetCallState();
		// (a) s2 hits 2 occurrences of rs=10 in singleton peel (L716) -> caches hitsTable[s2] = 2
		PredictionContext s10a = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext s10b = new SingletonPredictionContext(s10a, 10); // 2 hits -> cached as 2
		PredictionContext s10c = new SingletonPredictionContext(s10b, 10); // peel 1 hit + curCached(s10b)=2 -> res=3 > 2 (L709!)
		// Note: order branches so branch 0 visits s10b (with rs!=10 so branch 0 total is 1? No, if branch 0 returns 2, loop breaks!
		// To prevent break on branch 0, use an inner Array where branch 0 has 1 hit and branch 1 triggers cached hit, OR put s10b in a separate query?
		// hitsTable advances stamp per isFreshReturnCycle, so within ONE query:
		// Wait: if branch 0 has rs=99 and parent=s10b, branch 0 gets 0 + 2 = 2 and breaks BEFORE branch 1!
		// To get hitsTable[s10b]=1? No, to get res=3 > 2, curCached MUST be 2 AND hits >= 1!
		// Wait: how can hitsTable have a node with value 2 without already breaking the outer loop?
		// Easy! Suppose inner Array `innerArr` has parent=s10b (so innerArr returns 2 and caches s10b=2), AND innerArr itself is under outerArr where innerArr was reached with hits=0 -> wait if innerArr returns 2, outerArr breaks.
		// UNLESS `s10b` is populated when `computeMaxFreshHits` evaluates a node inside `outerArr`? No, if ANY child of `outerArr` returns 2, `computeArrayFreshHits` breaks because `best >= 2`!
		// Wait: what if `computeMaxFreshHits` evaluates `s10a` (cached = 1), and above it are TWO 10s? Wait: `++hits >= 2` returns immediately on the 2nd 10 before reaching `s10a`!
		// What if `s10b` has `hits == 2` from a DIFFERENT branch? Only if `best` didn't break! Let's check L757: `if (best >= 2) { best = 2; break; }`!
		// Wait: inside `computeArrayFreshHits(outer)`:
		// Branch 0 has `rss[0] = 99`, `parent = innerArr0` where `innerArr0` returns 1 (say `s10a` cached=1), NO that's 1.
		// What if `innerArr` has `rss[0] = 10` (so `1 + computeMaxFreshHits(p) == 1 + 1 == 2`, breaking `innerArr`, so `innerArr` caches `best = 2`!)? Still `innerArr` returned 2 to `outer`, breaking `outer`!
		// Wait: what about L729 (`total > 2`)?
		// `total = hits + tailHits`!
		// If `ctx` is `Singleton(innerArr, 10)` (where `innerArr` returns `tailHits = 2`) -> `hits = 1`, `tailHits = 2`, `total = 3 > 2`!! That DOES NOT need `hitsTable` to already have 2!
		ArrayPredictionContext innerTwoHits = new ArrayPredictionContext(
			new PredictionContext[] { s10b, PredictionContext.EMPTY_LOCAL },
			new int[] { 77, 78 });
		PredictionContext wrapInnerTwo = new SingletonPredictionContext(innerTwoHits, 10); // hits=1 + tailHits=2 -> total=3 > 2 (L729!)
		ArrayPredictionContext outerForL729 = new ArrayPredictionContext(
			new PredictionContext[] { wrapInnerTwo, PredictionContext.EMPTY_LOCAL },
			new int[] { 80, 81 });
		assertTrue(dag.isFreshReturnCycle(null, outerForL729, 10));

		// L738 (arrCached != NOT_FOUND in computeArrayFreshHits):
		// Shared `sharedOneHit` returns 1 (does NOT break outer loop!), reached on branch 0 AND branch 1 (wrapped in non-matching singleton)!
		dag.resetCallState();
		ArrayPredictionContext sharedOneHit = new ArrayPredictionContext(
			new PredictionContext[] { s10a, PredictionContext.EMPTY_LOCAL },
			new int[] { 77, 78 }); // returns 1 and caches hitsTable[sharedOneHit] = 1
		PredictionContext wrapShared = new SingletonPredictionContext(sharedOneHit, 99);
		ArrayPredictionContext outerForL738 = new ArrayPredictionContext(
			new PredictionContext[] { sharedOneHit, wrapShared },
			new int[] { 80, 81 });
		// Branch 0 evaluates sharedOneHit -> returns 1 (best=1, no break);
		// Branch 1 evaluates wrapShared -> peels 99 (hits=0) -> calls computeArrayFreshHits(sharedOneHit) -> HITS arrCached != NOT_FOUND (L738)!
		assertFalse(dag.isFreshReturnCycle(null, outerForL738, 10));
	}

	@Test
	public void testEpsilonClosureAndColdOpsTailCallSummaryRuleStopAndVirtualBranches() {
		// 1. Custom non-empty PredictionContext subclass to exercise closeRuleStopFallback with direct == true (ColdOps L138/L140)
		final PredictionContext customCtx = new PredictionContext(12345) {
			@Override public int size() { return 1; }
			@Override public PredictionContext getParent(int index) { return PredictionContext.EMPTY_LOCAL; }
			@Override public int getReturnState(int index) { return 2; }
			@Override public int findReturnState(int returnState) { return returnState == 2 ? 0 : -1; }
			@Override protected PredictionContext addEmptyContext() { return this; }
			@Override protected PredictionContext removeEmptyContext() { return this; }
			@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) { return this; }
			@Override public boolean isEmpty() { return false; }
			@Override public boolean hasEmpty() { return false; }
			@Override public boolean equals(Object o) { return this == o; }
		};

		// Build parser ATN with:
		// - r0 calling r1 via BOTH optimizedTailCall=true and optimizedTailCall=false
		// - r1 having a StarLoopEntryState with precedenceRuleDecision=true (exercises applyNoPredPrecLoops & precLoopStates > 0!)
		// - r1 having multiple RuleStopStates reachable from a single summary (ruleStopStates.length > 1)
		// - r1Stop having outgoing EPSILON, RULE (tail & non-tail), PREDICATE, PRECEDENCE, ACTION, and ATOM(EOF) transitions!
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0; // stateNumber == 2 (used by customCtx!)
		BasicState r0CallTail = new BasicState(); r0CallTail.ruleIndex = 0;
		BasicState r0CallNormal = new BasicState(); r0CallNormal.ruleIndex = 0;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1Start.stopState = r1Stop;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;

		RuleStartState r2Start = new RuleStartState(); r2Start.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2Start.stopState = r2Stop;
		BasicState r2Leaf = new BasicState(); r2Leaf.ruleIndex = 2;
		StarLoopEntryState precLoop = new StarLoopEntryState(); precLoop.ruleIndex = 2; precLoop.precedenceRuleDecision = true;
		precLoop.precedenceLoopbackStates = new java.util.BitSet();
		BasicState precBody = new BasicState(); precBody.ruleIndex = 2;
		BasicState precAfterPred = new BasicState(); precAfterPred.ruleIndex = 2;

		for (ATNState st : new ATNState[] {
			r0Start, r0Stop, r0Follow, r0CallTail, r0CallNormal,
			r1Start, r1Stop, r1Leaf,
			r2Start, r2Stop, r2Leaf, precLoop, precBody, precAfterPred
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, r2Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		atn.defineDecisionState(precLoop);

		RuleTransition rtTail = new RuleTransition(r1Start, 1, 0, r0Stop);
		rtTail.optimizedTailCall = true;
		RuleTransition rtNormal = new RuleTransition(r1Start, 1, 0, r0Follow);
		rtNormal.optimizedTailCall = false;

		r0Start.addTransition(new EpsilonTransition(r0CallTail));
		r0Start.addTransition(new EpsilonTransition(r0CallNormal));
		r0CallTail.addTransition(rtTail);
		r0CallNormal.addTransition(rtNormal);
		r0Follow.addTransition(new AtomTransition(r0Stop, 1));

		r1Start.addTransition(new EpsilonTransition(r1Leaf));
		r1Start.addTransition(new EpsilonTransition(r1Stop));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 2));

		// r2Start reaches BOTH precLoop AND r2Stop AND r1Stop (triggers precLoopStates.length > 0 && ruleStopStates.length > 1!)
		r2Start.addTransition(new EpsilonTransition(precLoop));
		r2Start.addTransition(new EpsilonTransition(r2Stop));
		r2Start.addTransition(new EpsilonTransition(r1Stop));
		precLoop.addTransition(new EpsilonTransition(precBody));
		precLoop.addTransition(new EpsilonTransition(r2Leaf));
		precBody.addTransition(new PrecedencePredicateTransition(precAfterPred, 1));
		precAfterPred.addTransition(new AtomTransition(r2Stop, 3));
		r2Leaf.addTransition(new AtomTransition(r2Stop, 4));

		// Outgoing transitions from r1Stop: EPSILON (with outermostPrecedenceReturn), RULE (tail & non-tail), PREDICATE, ACTION, ATOM(EOF)
		r1Stop.addTransition(new EpsilonTransition(r0Follow, 2)); // outermostPrecedenceReturn == 2
		r1Stop.addTransition(new EpsilonTransition(r0Follow, 0)); // duplicate target + different outermostPrecedenceReturn
		RuleTransition stopTailRule = new RuleTransition(r2Start, 2, 0, r0Stop);
		stopTailRule.optimizedTailCall = true;
		RuleTransition stopNormalRule = new RuleTransition(r2Start, 2, 0, r0Follow);
		r1Stop.addTransition(stopTailRule);
		r1Stop.addTransition(stopNormalRule);
		r1Stop.addTransition(new PredicateTransition(r2Leaf, 1, 0, false));
		r1Stop.addTransition(new ActionTransition(r2Leaf, 1, 0, false));
		r1Stop.addTransition(new AtomTransition(r2Leaf, Token.EOF));

		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator sim = parser.getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();

		// A. Test applyNoPredSummary applyTail all 4 combinations + precLoopStates + ruleStopStates > 1
		ATNConfigSet srcTail = new ATNConfigSet();
		srcTail.add(ATNConfig.create(r0Start, 1, PredictionContext.EMPTY_LOCAL));
		srcTail.add(ATNConfig.create(r0Start, 2, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, r0Follow.stateNumber)));
		srcTail.add(ATNConfig.create(r2Start, 3, PredictionContext.EMPTY_LOCAL));

		sim.optimize_tail_calls = false;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, false);
		sim.optimize_tail_calls = true;
		sim.tail_call_preserves_sll = true;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, false);
		sim.tail_call_preserves_sll = false;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, false);

		// B. Test pushRuleTransition directly (summary bypassed via treatEofAsEpsilon=true) for tail/non-tail/duplicate + recursive depth < 0 + curIntermediate == null
		sim.optimize_tail_calls = true;
		sim.tail_call_preserves_sll = false;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, true); // BFS without summary!
		sim.tail_call_preserves_sll = true;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, true);
		sim.optimize_tail_calls = false;
		ec.close(srcTail, new ATNConfigSet(), false, true, cache, true);

		// Recursive (collectPredicates = true) with tailCall at depth==0, !tailCallPreservesSll, non-EMPTY_LOCAL ctx (L672) and depth < 0 rule push (L691, L696)!
		sim.optimize_tail_calls = true;
		sim.tail_call_preserves_sll = false;
		ATNConfigSet srcRec = new ATNConfigSet();
		srcRec.add(ATNConfig.create(r0Start, 1, PredictionContext.EMPTY_FULL));
		srcRec.add(ATNConfig.create(r0Start, 2, PredictionContext.EMPTY_LOCAL));
		srcRec.add(ATNConfig.create(r1Stop, 3, PredictionContext.EMPTY_LOCAL)); // RuleStop -> RULE/PRED/ACTION/EOF transitions in ColdOps!
		srcRec.add(ATNConfig.create(r1Stop, 4, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false))); // !fastRuleStopBusy!
		srcRec.add(ATNConfig.create(r1Stop, 5, customCtx)); // closeRuleStopFallback direct == true!
		ec.close(srcRec, new ATNConfigSet(), true, true, cache, true);
		sim.tail_call_preserves_sll = true;
		ec.close(srcRec, new ATNConfigSet(), true, true, cache, false);

		// Direct closeOne with !collectPredicates && intermediate == null (L652)
		sim.closure(ATNConfig.create(r0Start, 1, PredictionContext.EMPTY_LOCAL),
			new ATNConfigSet(), null, new HashSet<ATNConfig>(), false, true, cache, 0, false);

		// C. closeStartTransitions with filterPrecedence=true and parser==null (L347)
		ParserATNSimulator nullParserSim = new ParserATNSimulator(atn);
		EpsilonClosure nullEc = new EpsilonClosure(nullParserSim);
		nullEc.closeStartTransitions(precLoop, PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), true, cache, true, ParserRuleContext.emptyContext());

		// D. EpsilonClosure.isOversized (visited, bfsWorklist, activePushReturns) & unbind() while inClose == true
		assertTrue(ec.isOversized(4));
		assertFalse(ec.isOversized(1 << 20));
		EpsilonClosure freshEc = new EpsilonClosure(sim);
		assertTrue(freshEc.isOversized(16)); // activePushReturns.length == 32 > 16 while visited(16)<=16 and bfsWorklist==null!
		freshEc.inClose = true;
		freshEc.unbind();
		assertFalse(freshEc.inClose);

		// E. Close with stale ATNStaticSummary epoch (L161)
		ATN staleAtn = ATNTestHelpers.buildParserAorB();
		for (ATNState st : staleAtn.states) {
			st.freezeOptimizedTransitions();
		}
		staleAtn.freezeStatesSnapshot();
		assertNotNull(staleAtn.getStaticSummary());
		staleAtn.bumpStructuralEpoch(); // staticSummary remains cached with old epoch!
		Parser staleParser = newStubParser(staleAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure staleEc = new EpsilonClosure(staleParser.getInterpreter());
		ATNConfigSet staleSrc = new ATNConfigSet();
		staleSrc.add(ATNConfig.create(staleAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet staleDst = new ATNConfigSet();
		staleEc.close(staleSrc, staleDst, false, false, cache, false);
		assertFalse(staleDst.isEmpty());

		// F. Virtual subclass simulator (curDirect == false) exercising EpsilonClosureColdOps.walkVirtual & closeRuleStopFallback (!direct)!
		atn.clearDFA();
		Parser precParser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(4, "d")));
		ParserATNSimulator virtualSim = new ParserATNSimulator(precParser, atn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		assertEquals(2, virtualSim.adaptivePredict(precParser.getInputStream(), 0, ParserRuleContext.emptyContext()));
		EpsilonClosure vEc = virtualSim.epsilonClosure();
		// BFS on virtual simulator with optimize_tail_calls true/false & tail_call_preserves_sll true/false
		virtualSim.optimize_tail_calls = true;
		virtualSim.tail_call_preserves_sll = false;
		vEc.close(srcTail, new ATNConfigSet(), false, true, cache, false);
		virtualSim.tail_call_preserves_sll = true;
		vEc.close(srcTail, new ATNConfigSet(), false, true, cache, false);
		virtualSim.optimize_tail_calls = false;
		vEc.close(srcTail, new ATNConfigSet(), false, true, cache, false);
		// Recursive on virtual simulator (depth < 0 rule push, tail call at depth 0, precedence DFA rule-stop return)
		virtualSim.optimize_tail_calls = true;
		virtualSim.tail_call_preserves_sll = false;
		vEc.close(srcRec, new ATNConfigSet(), true, true, cache, true);
		virtualSim.tail_call_preserves_sll = true;
		vEc.close(srcRec, new ATNConfigSet(), true, true, cache, false);

		// Also run mutual left-recursive ATN through virtualSim in BFS to hit ColdOps L299/L303/L306 (wave >= 2 fresh return cycle)!
		ATN lrAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState lrStart = new RuleStartState(); lrStart.ruleIndex = 0;
		RuleStopState lrStop = new RuleStopState(); lrStop.ruleIndex = 0; lrStart.stopState = lrStop;
		BasicState lrFollow = new BasicState(); lrFollow.ruleIndex = 0;
		BasicState lrDup1 = new BasicState(); lrDup1.ruleIndex = 0;
		BasicState lrDup2 = new BasicState(); lrDup2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { lrStart, lrStop, lrFollow, lrDup1, lrDup2 }) {
			lrAtn.addState(st);
		}
		lrAtn.ruleToStartState = new RuleStartState[] { lrStart };
		lrAtn.ruleToStopState = new RuleStopState[] { lrStop };
		lrStart.addTransition(new EpsilonTransition(lrDup1));
		lrStart.addTransition(new EpsilonTransition(lrDup2));
		lrDup1.addTransition(new RuleTransition(lrStart, 0, 0, lrFollow));
		lrDup2.addTransition(new RuleTransition(lrStart, 0, 0, lrFollow)); // duplicate rule push!
		lrFollow.addTransition(new AtomTransition(lrStop, 1));
		lrStart.addTransition(new AtomTransition(lrStop, 2));
		lrStart.addTransition(new EpsilonTransition(lrStop));
		// Also attach a RuleTransition on lrStop itself to hit walkRuleStopTransitionSlow BFS cycle drop & dup!
		lrStop.addTransition(new RuleTransition(lrStart, 0, 0, lrFollow));
		lrStop.addTransition(new RuleTransition(lrStart, 0, 0, lrFollow));
		lrAtn.freezeStatesSnapshot();

		Parser lrParser = newStubParser(lrAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		// Base simulator BFS on unfrozen lrAtn hits pushRuleTransition BFS wave>=2 cycle drop & duplicate push (L653, L657) + ColdOps L78, L84!
		ATNConfigSet lrSrc = new ATNConfigSet();
		lrSrc.add(ATNConfig.create(lrStart, 1, PredictionContext.EMPTY_LOCAL));
		lrSrc.add(ATNConfig.create(lrStop, 2, PredictionContext.EMPTY_LOCAL));
		EpsilonClosure lrEc = lrParser.getInterpreter().epsilonClosure();
		ATNConfigSet lrDst = new ATNConfigSet();
		lrEc.close(lrSrc, lrDst, false, true, cache, false);
		assertTrue(lrDst.getStates().contains(lrFollow));

		// Virtual simulator BFS & recursive on lrAtn hits ColdOps L299, L303, L352!
		ParserATNSimulator lrVirtual = new ParserATNSimulator(lrParser, lrAtn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		EpsilonClosure lrVEc = lrVirtual.epsilonClosure();
		ATNConfigSet lrVDst = new ATNConfigSet();
		lrVEc.close(lrSrc, lrVDst, false, true, cache, false);
		assertTrue(lrVDst.getStates().contains(lrFollow));
		ATNConfigSet lrVRecDst = new ATNConfigSet();
		lrVEc.close(lrSrc, lrVRecDst, true, true, cache, false);
		assertTrue(lrVRecDst.getStates().contains(lrFollow));
	}

	@Test
	public void testFinalEpsilonClosureAndColdOpsRemainingEdgeBranches() {
		// 1. BfsClosureWorklist.isOversized when bufferA != null (small) and bufferB == null (L508)
		//    plus EpsilonClosure.isOversized when visited is small but bfsWorklist IS oversized (L117)!
		ATN oneWaveAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState w0 = new RuleStartState(); w0.ruleIndex = 0;
		RuleStopState w0Stop = new RuleStopState(); w0Stop.ruleIndex = 0; w0.stopState = w0Stop;
		RuleStartState w1 = new RuleStartState(); w1.ruleIndex = 1;
		RuleStopState w1Stop = new RuleStopState(); w1Stop.ruleIndex = 1; w1.stopState = w1Stop;
		BasicState w1Leaf1 = new BasicState(); w1Leaf1.ruleIndex = 1;
		BasicState w1Leaf2 = new BasicState(); w1Leaf2.ruleIndex = 1;
		for (ATNState st : new ATNState[] { w0, w0Stop, w1, w1Stop, w1Leaf1, w1Leaf2 }) {
			oneWaveAtn.addState(st);
		}
		oneWaveAtn.ruleToStartState = new RuleStartState[] { w0, w1 };
		oneWaveAtn.ruleToStopState = new RuleStopState[] { w0Stop, w1Stop };
		w0.addTransition(new RuleTransition(w1, 1, 0, w0Stop));
		w1.addTransition(new EpsilonTransition(w1Leaf1));
		w1.addTransition(new EpsilonTransition(w1Leaf2));
		w1Leaf1.addTransition(new AtomTransition(w1Stop, 1));
		w1Leaf2.addTransition(new AtomTransition(w1Stop, 2));
		oneWaveAtn.freezeStatesSnapshot();

		Parser wp = newStubParser(oneWaveAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator wSim = wp.getInterpreter();
		EpsilonClosure wEc = new EpsilonClosure(wSim);
		PredictionContextCache cache = new PredictionContextCache();
		// Zero-wave BFS (no rule push) allocates bufferA and leaves bufferB == null -> hits L508 bufferB == null!
		ATNConfigSet zeroWaveSrc = new ATNConfigSet();
		zeroWaveSrc.add(ATNConfig.create(w1, 1, PredictionContext.EMPTY_LOCAL));
		wEc.close(zeroWaveSrc, new ATNConfigSet(), false, false, cache, false);
		assertFalse(wEc.isOversized(1024));
		// Single wave allocates bufferA and bufferB
		ATNConfigSet wSrc = new ATNConfigSet();
		wSrc.add(ATNConfig.create(w0, 1, PredictionContext.EMPTY_LOCAL));
		wEc.close(wSrc, new ATNConfigSet(), false, false, cache, false);
		assertFalse(wEc.isOversized(1024));
		// Now grow bfsWorklist's bufferA > 64 while visited (32) and activePushReturns (32) stay <= 64!
		ATNConfigSet bigSrc = new ATNConfigSet();
		for (int i = 0; i < 80; i++) {
			bigSrc.add(ATNConfig.create(w0, 1 + i, PredictionContext.EMPTY_LOCAL));
		}
		// Run with a large source set -> bfsWorklist bufferA gets capacity >= 128, then clear visited/keep bufferA!
		wEc.close(bigSrc, new ATNConfigSet(), false, false, cache, false);
		// Grow rsKeys in a fresh EpsilonClosure with 40 distinct returnStates via recordBfsQueuedReturnState so rsKeys=128 > visited(32) & activePushReturns(32)!
		EpsilonClosure rsEc = new EpsilonClosure(wSim);
		for (int i = 0; i < 40; i++) {
			rsEc.recordBfsQueuedReturnState(100 + i);
		}
		assertTrue("bfsWorklist oversized while visited and activePushReturns are <= 64", rsEc.isOversized(64));
		assertFalse(rsEc.isOversized(256));

		// 2. EpsilonClosure L543 (activePushTop > 0 && activePushReturns[top-1] != rs) & L731 (popIfActiveReturnTop false/true)
		rsEc.pushActiveReturn(10);
		assertFalse(rsEc.popIfActiveReturnTop(20));
		assertTrue(rsEc.popIfActiveReturnTop(10));
		assertFalse(rsEc.popIfActiveReturnTop(10));

		// 3. PushRuleTransition at depth < 0 (EpsilonClosure L691, L696):
		//    r0 calls r1 (depth 0 -> 1); start directly at r1Stop with EMPTY_LOCAL (depth 0 -> -1 via EPSILON to r0Follow),
		//    where r0Follow has a non-tail RuleTransition to r2!
		//    Also test duplicate predicate (newSemCtx == curSem) & ctx-dependent pred at depth != 0 & >64 epsHops cycle guards!
		ATN depAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState d0Start = new RuleStartState(); d0Start.ruleIndex = 0;
		RuleStopState d0Stop = new RuleStopState(); d0Stop.ruleIndex = 0; d0Start.stopState = d0Stop;
		BasicState d0Follow = new BasicState(); d0Follow.ruleIndex = 0;
		BasicState d0AfterR2 = new BasicState(); d0AfterR2.ruleIndex = 0;

		RuleStartState d1Start = new RuleStartState(); d1Start.ruleIndex = 1;
		RuleStopState d1Stop = new RuleStopState(); d1Stop.ruleIndex = 1; d1Start.stopState = d1Stop;

		RuleStartState d2Start = new RuleStartState(); d2Start.ruleIndex = 2;
		RuleStopState d2Stop = new RuleStopState(); d2Stop.ruleIndex = 2; d2Start.stopState = d2Stop;
		BasicState d2Pred1 = new BasicState(); d2Pred1.ruleIndex = 2;
		BasicState d2Pred2 = new BasicState(); d2Pred2.ruleIndex = 2;
		BasicState d2CtxPred = new BasicState(); d2CtxPred.ruleIndex = 2;
		BasicState d2Prec1 = new BasicState(); d2Prec1.ruleIndex = 2;
		BasicState d2Prec2 = new BasicState(); d2Prec2.ruleIndex = 2;
		BasicState d2Leaf = new BasicState(); d2Leaf.ruleIndex = 2;

		for (ATNState st : new ATNState[] {
			d0Start, d0Stop, d0Follow, d0AfterR2,
			d1Start, d1Stop,
			d2Start, d2Stop, d2Pred1, d2Pred2, d2CtxPred, d2Prec1, d2Prec2, d2Leaf
		}) {
			depAtn.addState(st);
		}
		depAtn.ruleToStartState = new RuleStartState[] { d0Start, d1Start, d2Start };
		depAtn.ruleToStopState = new RuleStopState[] { d0Stop, d1Stop, d2Stop };

		d0Start.addTransition(new RuleTransition(d1Start, 1, 0, d0Follow));
		d0Follow.addTransition(new RuleTransition(d2Start, 2, 0, d0AfterR2)); // non-tail rule push at depth == -1!
		d0AfterR2.addTransition(new AtomTransition(d0Stop, 1));
		d1Start.addTransition(new EpsilonTransition(d1Stop));
		d1Stop.addTransition(new EpsilonTransition(d0Follow));
		// Duplicate predicate (same ruleIndex/predIndex -> newSemCtx == curSem in ColdOps L180!) + ctxDep pred at depth != 0 (L177) + duplicate PrecedencePredicate (L200)
		d2Start.addTransition(new PredicateTransition(d2Pred1, 2, 0, false));
		d2Pred1.addTransition(new PredicateTransition(d2Pred2, 2, 0, false)); // idempotent AND -> newSemCtx == curSem!
		d2Pred2.addTransition(new PredicateTransition(d2CtxPred, 2, 1, true));  // isCtxDependent=true at depth != 0!
		d2CtxPred.addTransition(new PrecedencePredicateTransition(d2Prec1, 2));
		d2Prec1.addTransition(new PrecedencePredicateTransition(d2Prec2, 2));   // idempotent prec -> newSemCtx == curSem!
		d2Prec2.addTransition(new AtomTransition(d2Leaf, 2));
		d2Leaf.addTransition(new EpsilonTransition(d2Stop));
		for (ATNState st : depAtn.states) {
			st.freezeOptimizedTransitions();
		}
		depAtn.freezeStatesSnapshot();
		ATNStaticSummary depSum = depAtn.getStaticSummary();

		Parser dp = newStubParser(depAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator dSim = dp.getInterpreter();
		EpsilonClosure dEc = new EpsilonClosure(dSim);
		// Close starting at d1Stop with EMPTY_LOCAL in collectPredicates=true -> steps out (depth=-1) -> d0Follow -> pushRuleTransition(d2Start) at depth=-1 (L691, L696)!
		ATNConfigSet depSrc = new ATNConfigSet();
		depSrc.add(ATNConfig.create(d1Stop, 1, PredictionContext.EMPTY_LOCAL));
		// Also close starting at d2Start at depth=0 so inContext==true evaluates duplicate PrecedencePredicate (ColdOps L200)
		depSrc.add(ATNConfig.create(d2Start, 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet depDst = new ATNConfigSet();
		dEc.close(depSrc, depDst, true, true, cache, false);
		assertTrue(depDst.getStates().contains(d2Prec2));

		// Also trigger L543 mismatch (activePushTop > 0 && activePushReturns[top-1] != rs) directly via walk():
		dEc.inClose = true;
		dEc.curConfigs = new ATNConfigSet();
		dEc.curBusy = dEc.retainedBusy();
		dEc.curContextCache = cache;
		dEc.curStates = null; // also exercises snap == null fallback on L530 & L934!
		dEc.curDirect = true;
		dEc.curHasMoreContexts = true;
		dEc.curSummary = depSum;
		dEc.curSummaryEpoch = depSum.structuralEpoch;
		dEc.curIntermediate = new ATNConfigSet();
		dEc.pushActiveReturn(999); // top != d0Follow.stateNumber!
		try {
			dEc.walk(d1Stop, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, d0Follow.stateNumber),
				ATNConfig.create(d1Stop, 1, PredictionContext.EMPTY_LOCAL), 0, false);
			// Also walk with ArrayPredictionContext while curStates == null (L934)
			ArrayPredictionContext arrForStop = new ArrayPredictionContext(
				new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
				new int[] { d0Follow.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
			dEc.walk(d1Stop, arrForStop, ATNConfig.create(d1Stop, 2, arrForStop), 0, false);
			// Now bump structural epoch -> walk d1Stop (EMPTY_LOCAL) hits L836 retSummary.epoch != structuralEpoch
			// and walk d0Start hits L507 pec.epoch != structuralEpoch!
			depAtn.bumpStructuralEpoch();
			dEc.visited.clear();
			dEc.walk(d1Stop, PredictionContext.EMPTY_LOCAL, ATNConfig.create(d1Stop, 3, PredictionContext.EMPTY_LOCAL), 0, false);
			dEc.walk(d0Start, PredictionContext.EMPTY_LOCAL, ATNConfig.create(d0Start, 4, PredictionContext.EMPTY_LOCAL), 0, false);
		}
		finally {
			dEc.popActiveReturn();
			dEc.unbind();
		}

		// 4. Non-cyclic wave >= 2 RuleTransition on RuleStopState -> covers ColdOps L78 (isFreshBfsReturnCycle == false at curBfsWave >= 2)!
		ATN wave3Atn = new ATN(ATNType.PARSER, 2);
		RuleStartState sA = new RuleStartState(); sA.ruleIndex = 0;
		RuleStopState sAStop = new RuleStopState(); sAStop.ruleIndex = 0; sA.stopState = sAStop;
		RuleStartState sB = new RuleStartState(); sB.ruleIndex = 1;
		RuleStopState sBStop = new RuleStopState(); sBStop.ruleIndex = 1; sB.stopState = sBStop;
		RuleStartState sC = new RuleStartState(); sC.ruleIndex = 2;
		RuleStopState sCStop = new RuleStopState(); sCStop.ruleIndex = 2; sC.stopState = sCStop;
		RuleStartState sD = new RuleStartState(); sD.ruleIndex = 3;
		RuleStopState sDStop = new RuleStopState(); sDStop.ruleIndex = 3; sD.stopState = sDStop;
		BasicState sDLeaf = new BasicState(); sDLeaf.ruleIndex = 3;
		for (ATNState st : new ATNState[] { sA, sAStop, sB, sBStop, sC, sCStop, sD, sDStop, sDLeaf }) {
			wave3Atn.addState(st);
		}
		wave3Atn.ruleToStartState = new RuleStartState[] { sA, sB, sC, sD };
		wave3Atn.ruleToStopState = new RuleStopState[] { sAStop, sBStop, sCStop, sDStop };
		sA.addTransition(new RuleTransition(sB, 1, 0, sAStop));
		sB.addTransition(new RuleTransition(sC, 2, 0, sBStop));
		sC.addTransition(new EpsilonTransition(sCStop));
		// Wave 2 pops sBStop then sAStop to EMPTY_LOCAL -> sAStop non-tail RuleTransition(sD) at curBfsWave == 2 with !isFreshBfsReturnCycle!
		sAStop.addTransition(new RuleTransition(sD, 3, 0, sCStop));
		RuleTransition sATail = new RuleTransition(sD, 3, 0, sAStop);
		sATail.optimizedTailCall = true;
		sAStop.addTransition(sATail);
		sD.addTransition(new EpsilonTransition(sDLeaf));
		sDLeaf.addTransition(new AtomTransition(sDStop, 1));
		wave3Atn.freezeStatesSnapshot();

		Parser w3p = newStubParser(wave3Atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		w3p.getInterpreter().optimize_tail_calls = true;
		w3p.getInterpreter().tail_call_preserves_sll = false;
		EpsilonClosure w3Ec = w3p.getInterpreter().epsilonClosure();
		ATNConfigSet w3Src = new ATNConfigSet();
		w3Src.add(ATNConfig.create(sA, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet w3Dst = new ATNConfigSet();
		w3Ec.close(w3Src, w3Dst, false, true, cache, false);
		assertTrue(w3Dst.getStates().contains(sDLeaf));

		// 5. EpsilonClosure.isOversized hitting activePushReturns.length > maxCap while visited & bfsWorklist <= maxCap (L117)
		EpsilonClosure pushEc = new EpsilonClosure(wSim);
		for (int i = 0; i < 33; i++) {
			pushEc.pushActiveReturn(i);
		}
		assertTrue(pushEc.isOversized(32)); // visited=32<=32, bfsWorklist=null, activePushReturns=64>32!
		assertFalse(pushEc.isOversized(64));
		for (int i = 0; i < 33; i++) {
			pushEc.popActiveReturn();
		}
	}

	@Test
	public void testRound2EpsilonClosureAndColdOpsDeep6acBranches() {
		PredictionContextCache cache = new PredictionContextCache();

		// 1. 68-hop epsilon chains hitting ALL EPSILON_CYCLE_GUARD_THRESHOLD (64) guards:
		//    - EpsilonClosure L535/536 (Singleton RuleStop pop >= 64 hops!)
		//    - EpsilonClosure L614 (intra-rule EPSILON >= 64 hops!)
		//    - EpsilonClosure L929/935/936 (ArrayPredictionContext RuleStop pop at depth < 0 >= 64 hops!)
		//    - EpsilonClosureColdOps L40/41 (applyNoPredPrecLoops >= 64 hops!)
		//    - EpsilonClosureColdOps L242/243 (closeRareTransitionDirect >= 64 hops!)
		ATN hopAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState hStart = new RuleStartState(); hStart.ruleIndex = 0; hStart.isPrecedenceRule = true;
		RuleStopState hStop = new RuleStopState(); hStop.ruleIndex = 0; hStart.stopState = hStop;
		hopAtn.addState(hStart);
		hopAtn.addState(hStop);
		BasicState[] chain = new BasicState[70];
		for (int i = 0; i < chain.length; i++) {
			chain[i] = new BasicState(); chain[i].ruleIndex = 0;
			hopAtn.addState(chain[i]);
		}
		hStart.addTransition(new EpsilonTransition(chain[0]));
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].addTransition(new EpsilonTransition(chain[i + 1]));
		}
		// At hop 69 (>= 64!):
		//   (a) self-loop back to chain[65] -> L614 visited true & false!
		//   (b) PredicateTransition looping back to chain[66] -> ColdOps L242/243 true & false!
		//   (c) RuleStopState with 70-deep Singleton ctx & Array ctx -> L535/536 & L929/935/936!
		//   (d) Precedence StarLoopEntryState reached via NoPredEpsilonSummary at hop >= 64 -> ColdOps L40/41!
		StarLoopEntryState hPrecLoop = new StarLoopEntryState(); hPrecLoop.ruleIndex = 0; hPrecLoop.precedenceRuleDecision = true;
		hPrecLoop.precedenceLoopbackStates = new java.util.BitSet();
		BasicState hPrecEntry = new BasicState(); hPrecEntry.ruleIndex = 0;
		BasicState hLeaf = new BasicState(); hLeaf.ruleIndex = 0;
		hopAtn.addState(hPrecLoop); hopAtn.addState(hPrecEntry); hopAtn.addState(hLeaf);
		hopAtn.ruleToStartState = new RuleStartState[] { hStart };
		hopAtn.ruleToStopState = new RuleStopState[] { hStop };
		hopAtn.defineDecisionState(hPrecLoop);

		chain[69].addTransition(new EpsilonTransition(chain[65])); // intra-rule cycle at hop >= 64 (L614!)
		chain[69].addTransition(new PredicateTransition(chain[66], 0, 0, false)); // rare transition cycle at hop >= 64 (ColdOps L242/243!)
		chain[69].addTransition(new EpsilonTransition(hPrecEntry));
		chain[69].addTransition(new EpsilonTransition(hStop));      // reaches hStop at hop >= 64 -> L535/536, L935/936 & applyNoPredPrecLoops L40/41!
		hStop.addTransition(new EpsilonTransition(hPrecLoop));     // sllEmptyReturn.precLoopStates=[hPrecLoop] -> applyNoPredPrecLoops at savedEps>=64!
		hPrecEntry.addTransition(new EpsilonTransition(hPrecLoop));
		hPrecLoop.addTransition(new EpsilonTransition(hLeaf));
		hLeaf.addTransition(new AtomTransition(hStop, 1));
		// Freeze ONLY hStop, hPrecLoop, hLeaf so chain[0..69] walk hop-by-hop (epsHops reaches 69 >= 64!)
		// while hStop STILL gets a valid sllEmptyReturn summary with precLoopStates=[hPrecLoop]!
		hStop.freezeOptimizedTransitions();
		hPrecLoop.freezeOptimizedTransitions();
		hLeaf.freezeOptimizedTransitions();
		hopAtn.freezeStatesSnapshot();

		Parser hopParser = newStubParser(hopAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure hopEc = hopParser.getInterpreter().epsilonClosure();
		// Build a 3-deep Singleton ctx returning to chain[65] (which cycles back to hStop at hop >= 64!)
		PredictionContext singCycleCtx = new SingletonPredictionContext(
			new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, chain[65].stateNumber),
			chain[65].stateNumber);
		// Build an ArrayPredictionContext returning to chain[65] twice (depth < 0 -> childEps >= 64 -> L929/935/936!)
		PredictionContext arrCycleCtx = new ArrayPredictionContext(
			new PredictionContext[] { singCycleCtx, PredictionContext.EMPTY_FULL },
			new int[] { chain[65].stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		// Run in BFS (hits applyNoPredPrecLoops ColdOps L40/41 at savedEps>=64!) AND recursive (hits L536/929/936!)
		ATNConfigSet hopSrc = new ATNConfigSet();
		hopSrc.add(ATNConfig.create(hStart, 1, singCycleCtx));
		hopSrc.add(ATNConfig.create(hStart, 2, arrCycleCtx));
		ATNConfigSet hopDstBfs = new ATNConfigSet();
		hopEc.close(hopSrc, hopDstBfs, false, true, cache, false);
		assertTrue(hopDstBfs.getStates().contains(hLeaf));
		ATNConfigSet hopDstRec = new ATNConfigSet();
		hopEc.close(hopSrc, hopDstRec, true, true, cache, false);
		assertTrue(hopDstRec.getStates().contains(hLeaf));

		ATN negDepthHop = new ATN(ATNType.PARSER, 2);
		RuleStartState nStart = new RuleStartState(); nStart.ruleIndex = 0;
		RuleStopState nStop = new RuleStopState(); nStop.ruleIndex = 0; nStart.stopState = nStop;
		negDepthHop.addState(nStart); negDepthHop.addState(nStop);
		BasicState[] nc = new BasicState[68];
		for (int i = 0; i < nc.length; i++) {
			nc[i] = new BasicState(); nc[i].ruleIndex = 0;
			negDepthHop.addState(nc[i]);
		}
		negDepthHop.ruleToStartState = new RuleStartState[] { nStart };
		negDepthHop.ruleToStopState = new RuleStopState[] { nStop };
		nStart.addTransition(new EpsilonTransition(nc[0]));
		for (int i = 0; i < nc.length - 1; i++) nc[i].addTransition(new EpsilonTransition(nc[i + 1]));
		nc[67].addTransition(new EpsilonTransition(nStop));
		nc[67].addTransition(new AtomTransition(nStop, 1));
		nStop.addTransition(new EpsilonTransition(nc[0]));
		// Leave nc[0..67] unfrozen so walk increments epsHops across all 68 hops to hit L929/935/936!
		negDepthHop.freezeStatesSnapshot();
		Parser negP = newStubParser(negDepthHop, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure negEc = negP.getInterpreter().epsilonClosure();
		PredictionContext arrNeg = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { nc[0].stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		negEc.closeOne(ATNConfig.create(nc[0], 1, arrNeg), new ATNConfigSet(), null, negEc.retainedBusy(), false, true, cache, -1, false);
		negEc.closeOne(ATNConfig.create(nc[0], 2, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, nc[0].stateNumber)),
			new ATNConfigSet(), null, negEc.retainedBusy(), false, true, cache, -1, false);

		// 2. Comprehensive RuleStop / Precedence / TailStop / DirectBusy / CustomBusy / Virtual / RareTransition matrix:
		ATN mat = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; r0.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		StarLoopEntryState r0Prec = new StarLoopEntryState(); r0Prec.ruleIndex = 0; r0Prec.precedenceRuleDecision = true;
		r0Prec.precedenceLoopbackStates = new java.util.BitSet();
		BasicState r0PrecBody = new BasicState(); r0PrecBody.ruleIndex = 0;
		BasicState r0PrecAfter = new BasicState(); r0PrecAfter.ruleIndex = 0;

		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2.stopState = r2Stop;
		BasicState r0TwoStops = new BasicState(); r0TwoStops.ruleIndex = 0;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;
		BasicState r1ActionTarget = new BasicState(); r1ActionTarget.ruleIndex = 1;
		BasicState r1TailFollow = new BasicState(); r1TailFollow.ruleIndex = 1;

		for (ATNState st : new ATNState[] {
			r0, r0Stop, r0Prec, r0PrecBody, r0PrecAfter,
			r1, r1Stop, r2, r2Stop, r0TwoStops, r1Leaf, r1ActionTarget, r1TailFollow
		}) {
			mat.addState(st);
		}
		mat.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		mat.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		mat.defineDecisionState(r0Prec);

		r0.addTransition(new EpsilonTransition(r0Prec));
		r0Prec.addTransition(new EpsilonTransition(r0PrecBody));
		r0Prec.addTransition(new EpsilonTransition(r0Stop));
		r0PrecBody.addTransition(new PrecedencePredicateTransition(r0PrecAfter, 5));
		r0PrecAfter.addTransition(new AtomTransition(r0Stop, 1));
		r0TwoStops.addTransition(new EpsilonTransition(r1Stop));
		r0TwoStops.addTransition(new EpsilonTransition(r2Stop));
		r1.addTransition(new EpsilonTransition(r1Leaf));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 2));
		r1ActionTarget.addTransition(new AtomTransition(r1Stop, 3));
		r1TailFollow.addTransition(new AtomTransition(r1Stop, 4));
		r2Stop.addTransition(new EpsilonTransition(r0Stop));
		r1Stop.addTransition(new EpsilonTransition(r1Leaf, 0));
		r1Stop.addTransition(new EpsilonTransition(r1Leaf, 2));
		r1Stop.addTransition(new ActionTransition(r1ActionTarget, 1, 0, false));
		r1Stop.addTransition(new ActionTransition(r1ActionTarget, 1, 0, false));
		r1Stop.addTransition(new PrecedencePredicateTransition(r1Leaf, 1));
		r1Stop.addTransition(new AtomTransition(r1Leaf, 2));
		r1Stop.addTransition(new SetTransition(r1Leaf, org.antlr.v4.runtime.misc.IntervalSet.of(2)));
		RuleTransition r1StopRule = new RuleTransition(r1, 1, 0, r1TailFollow);
		r1StopRule.optimizedTailCall = true;
		r1Stop.addTransition(r1StopRule);
		for (ATNState st : mat.states) st.freezeOptimizedTransitions();
		mat.freezeStatesSnapshot();
		mat.clearDFA();

		// Override precpred on matP so our callback fires WHILE matSim.dfa == mat.decisionToDFA[0] (zero reflection!)
		final boolean[] ranBase = new boolean[1];
		final ParserATNSimulator[] matSimRef = new ParserATNSimulator[1];
		CommonTokenStream matStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		matStream.LA(1);
		Parser matP = new Parser(matStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "Mat.g4"; }
			@Override public ATN getATN() { return mat; }
			@Override
			public boolean precpred(org.antlr.v4.runtime.RuleContext localctx, int precedence) {
				if (!ranBase[0] && matSimRef[0] != null) {
					ranBase[0] = true;
					ParserATNSimulator sim = matSimRef[0];
					EpsilonClosure ec = new EpsilonClosure(sim);
					ATNConfigSet matSrc = new ATNConfigSet();
					matSrc.add(ATNConfig.create(r0TwoStops, 1, PredictionContext.EMPTY_LOCAL));
					matSrc.add(ATNConfig.create(r2Stop, 2, PredictionContext.EMPTY_LOCAL));
					matSrc.add(ATNConfig.create(r1Stop, 1, PredictionContext.EMPTY_LOCAL));
					ATNConfig r1SupCfg = ATNConfig.create(r1Stop, 2, PredictionContext.EMPTY_LOCAL);
					r1SupCfg.setPrecedenceFilterSuppressed(true);
					matSrc.add(r1SupCfg);
					matSrc.add(ATNConfig.create(r1Stop, 3, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
					ATNConfig r1PredSup = ATNConfig.create(r1Stop, 4, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false));
					r1PredSup.setPrecedenceFilterSuppressed(true);
					matSrc.add(r1PredSup);
					ec.close(matSrc, new ATNConfigSet(), false, true, cache, false);
					ec.close(matSrc, new ATNConfigSet(), false, true, cache, true);
					ec.close(matSrc, new ATNConfigSet(), true, true, cache, true);

					java.util.Set<ATNConfig> customBusy = new java.util.HashSet<ATNConfig>();
					sim.closure(ATNConfig.create(r1Stop, 1, PredictionContext.EMPTY_LOCAL),
						new ATNConfigSet(), null, customBusy, false, true, cache, 0, true);
					sim.closure(ATNConfig.create(r1Stop, 1, PredictionContext.EMPTY_LOCAL),
						new ATNConfigSet(), null, customBusy, true, true, cache, 1, false);

					ATNConfigSet precFilterDst = new ATNConfigSet();
					ec.closeStartTransitions(r0Prec, PredictionContext.EMPTY_LOCAL, precFilterDst, true, cache, true, ParserRuleContext.emptyContext());
				}
				return false;
			}
		};
		ParserATNSimulator matSim = new ParserATNSimulator(matP, mat);
		matSimRef[0] = matSim;
		matSim.optimize_tail_calls = true;
		matSim.tail_call_preserves_sll = false;
		matSim.optimize_ll1 = false;
		matP.setInterpreter(matSim);
		matSim.adaptivePredict(matStream, 0, ParserRuleContext.emptyContext());
		assertTrue(ranBase[0]);

		// Virtual subclass simulator invoked during adaptivePredict while matVirt.dfa == mat.decisionToDFA[0] -> hits ColdOps L317 & L334!
		final boolean[] ranVirt = new boolean[1];
		ParserATNSimulator matVirt = new ParserATNSimulator(matP, mat) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				if (!ranVirt[0]) {
					ranVirt[0] = true;
					this.closure(ATNConfig.create(r1Stop, 1, PredictionContext.EMPTY_LOCAL),
						new ATNConfigSet(), null, new java.util.HashSet<ATNConfig>(), false, true, cache, 0, false);
					this.closure(ATNConfig.create(r1Stop, 1, PredictionContext.EMPTY_LOCAL),
						new ATNConfigSet(), null, new java.util.HashSet<ATNConfig>(), true, true, cache, 1, false);
				}
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		matVirt.optimize_tail_calls = true;
		matVirt.tail_call_preserves_sll = false;
		matVirt.optimize_ll1 = false;
		mat.clearDFA();
		matStream.seek(0);
		matVirt.adaptivePredict(matStream, 0, ParserRuleContext.emptyContext());
		assertTrue(ranVirt[0]);
	}
}
