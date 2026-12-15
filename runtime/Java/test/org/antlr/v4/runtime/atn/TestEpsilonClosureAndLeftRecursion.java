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
	public void testFreshReturnTrackerStampedTablesWraparoundRehashShortCircuitsAndGcHygiene() {
		FreshReturnTracker wl = new FreshReturnTracker();
		BasicState dummyState = new BasicState(); dummyState.stateNumber = 1;

		// 1. EMPTY_FRESH and single push never report 2 fresh hits
		assertFalse(wl.hasTwoFresh(FreshReturnTracker.EMPTY_FRESH, 10));
		int p10 = wl.push(FreshReturnTracker.EMPTY_FRESH, 10);
		assertFalse(wl.hasTwoFresh(p10, 10));
		assertNull("Pure PUSH chain must never allocate memoStamp/workStack", wl.memoStamp);
		assertNull(wl.workStack);

		// 2. Pure PUSH chain with 2 occurrences of 77 short-circuits without DAG traversal
		int p77a = wl.push(p10, 77);
		int p77b = wl.push(p77a, 77);
		assertTrue(wl.hasTwoFresh(p77b, 77));
		assertFalse(wl.hasTwoFresh(p77b, 10));
		assertNull("Pure PUSH chain must not allocate memoStamp", wl.memoStamp);

		// 3. Union identities, structural PUSH dedup, immediate-child dedup, and pop algebra
		assertEquals(p10, wl.union(FreshReturnTracker.EMPTY_FRESH, p10));
		assertEquals(p10, wl.union(p10, FreshReturnTracker.EMPTY_FRESH));
		assertEquals(p10, wl.union(p10, p10));
		int p10Dup = wl.push(FreshReturnTracker.EMPTY_FRESH, 10);
		assertEquals("Structural PUSH equality collapses duplicate wave-0 pushes without UNION", p10, wl.union(p10, p10Dup));
		int u1 = wl.union(p10, p77a);
		assertEquals("Immediate-child dedup on left union operand", u1, wl.union(u1, p10));
		assertEquals("Immediate-child dedup on left union right-child", u1, wl.union(u1, p77a));
		assertEquals("Immediate-child dedup on right union operand", u1, wl.union(p10, u1));
		assertEquals("Immediate-child dedup on right union right-child", u1, wl.union(p77a, u1));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(FreshReturnTracker.EMPTY_FRESH, 10));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(p10, 10));
		assertEquals("Mismatched PUSH pop falls back safely to EMPTY_FRESH",
			FreshReturnTracker.EMPTY_FRESH, wl.pop(p10, 99));
		int popped10 = wl.pop(u1, 10);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, popped10);
		int popped77 = wl.pop(u1, 77); // matches p77a (-> p10)
		assertEquals(p10, popped77);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(u1, 999)); // no branch matches -> EMPTY_FRESH

		// 4. Genuine 2-hit UNION DAG exercises iterative post-order DP (both needed=2 and needed=1)
		int p10b = wl.push(p10, 10);
		int pOther = wl.push(FreshReturnTracker.EMPTY_FRESH, 55);
		int uTwo = wl.union(p10b, pOther);
		assertTrue(wl.hasTwoFresh(uTwo, 10));
		assertFalse(wl.hasTwoFresh(uTwo, 99));
		// prefixHits == 1 above UNION (needed == 1)
		int uOneAbove = wl.push(wl.union(p10, pOther), 10);
		assertTrue(wl.hasTwoFresh(uOneAbove, 10));
		assertFalse(wl.hasTwoFresh(uOneAbove, 99));

		// 5. StampedConfigTable waveA/waveB record/get/merge/advance/GC-safe clearAndTrim
		ATNConfig c1 = ATNConfig.create(dummyState, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c2 = ATNConfig.create(dummyState, 2, PredictionContext.EMPTY_LOCAL);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c1, true));
		wl.recordNextWaveFresh(c1, p10, true);
		wl.recordNextWaveFresh(c1, p10, true); // identical id no-op
		wl.recordNextWaveFresh(c1, p77a, true); // merges via union
		assertTrue(wl.getCurrentWaveFresh(c1, true) > 0);
		wl.recordNextWaveFresh(c2, p77b, false);
		assertEquals(p77b, wl.getCurrentWaveFresh(c2, false));
		wl.advanceWave(true);
		wl.advanceWave(true); // no-op when assigned == 0
		wl.advanceWave(false);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c1, true));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c2, false));

		ATNConfig[] retainedKeysA = wl.waveA.keys;
		ATNConfig[] retainedKeysB = wl.waveB.keys;
		wl.clearAndTrim();
		assertSame(retainedKeysA, wl.waveA.keys);
		assertSame(retainedKeysB, wl.waveB.keys);
		for (int i = 0; i < retainedKeysA.length; i++) {
			assertNull("clearAndTrim must null waveA key[" + i + "]", retainedKeysA[i]);
		}
		for (int i = 0; i < retainedKeysB.length; i++) {
			assertNull("clearAndTrim must null waveB key[" + i + "]", retainedKeysB[i]);
		}

		// 6. Stamp wraparound (-1 -> 0 -> reset stamps[] and set stamp = 1) never returns stale values
		wl.waveA.put(c1, 42);
		assertEquals(42, wl.waveA.get(c1));
		wl.waveA.put(c1, 43);
		assertEquals(43, wl.waveA.get(c1));
		wl.waveA.stamp = -1;
		wl.waveA.advanceStamp();
		assertEquals(1, wl.waveA.stamp);
		assertEquals(FreshReturnTracker.StampedConfigTable.NOT_FOUND, wl.waveA.get(c1));

		// 7. Deep iterative arena (> 1024 nodes -> grows past MAX_RETAINED_CAP=1024 without StackOverflowError)
		//    and clearAndTrim() drops oversized arena/stack/table arrays completely
		wl.reset();
		int chain = wl.push(FreshReturnTracker.EMPTY_FRESH, 100);
		int altBranch = wl.push(FreshReturnTracker.EMPTY_FRESH, 101);
		for (int i = 0; i < 650; i++) {
			int nextPush = wl.push(chain, 200 + i);
			chain = wl.union(nextPush, altBranch);
			wl.recordNextWaveFresh(ATNConfig.create(dummyState, i + 1, PredictionContext.EMPTY_LOCAL), chain, true);
		}
		assertFalse("Iterative 1300-node UNION/PUSH DAG must not overflow stack", wl.hasTwoFresh(chain, 99999));
		// Also test memoEpoch int rollover
		wl.memoEpoch = -1;
		assertFalse(wl.hasTwoFresh(chain, 99998));
		assertEquals(1, wl.memoEpoch);
		assertTrue(wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		wl.clearAndTrim();
		assertNull("Oversized arena must be dropped on clearAndTrim()", wl.nodeRs);
		assertNull("Oversized workStack must be dropped on clearAndTrim()", wl.workStack);
		assertNull("Oversized waveA must be dropped on clearAndTrim()", wl.waveA.keys);
		assertFalse(wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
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
		assertNull("SemanticContext.NONE entries must never allocate ctxSems", visited.ctxTable.sems);
		assertEquals(-1, visited.ctxTable.usedCount); // dense path after rehash
		visited.clear();
		assertEquals(0, visited.ctxTable.assigned);
		assertEquals(0, visited.ctxTable.usedCount);

		// Fast-key single-array sparse clear (usedCount < cap/4) and dense clear (usedCount >= cap/4)
		ClosureVisitedSet fastSparse = new ClosureVisitedSet(64);
		for (int i = 0; i < 5; i++) {
			assertTrue(fastSparse.addFast(ClosureVisitedSet.packKey(i + 1, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE)));
		}
		assertEquals(5, fastSparse.usedCount);
		fastSparse.clear();
		assertEquals(0, fastSparse.usedCount);
		fastSparse.clear();
		assertEquals(0, fastSparse.usedCount);
		for (int i = 0; i < 70; i++) {
			assertTrue(fastSparse.addFast(ClosureVisitedSet.packKey(i + 10, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE)));
		}
		assertEquals(-1, fastSparse.usedCount);
		fastSparse.clear();
		assertEquals(0, fastSparse.usedCount);

		// Medium insertion (70 entries <= cap >>> 1 with CTX_SPARSE_TRACK=256) takes sparse clear path!
		for (int i = 0; i < 70; i++) {
			long tag = ClosureVisitedSet.packKey(i + 500, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx2, SemanticContext.NONE));
		}
		assertEquals(70, visited.ctxTable.usedCount);
		visited.clear();
		assertEquals(0, visited.ctxTable.assigned);
		for (int i = 0; i < visited.ctxTable.tags.length; i++) {
			assertEquals(0L, visited.ctxTable.tags[i]);
			assertNull(visited.ctxTable.parents[i]);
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
		assertNotNull(visited.ctxTable.sems);
		assertTrue(visited.ctxTable.hasNonNoneSem);
		visited.clear();
		assertFalse(visited.ctxTable.hasNonNoneSem);
		for (int i = 0; i < visited.ctxTable.sems.length; i++) {
			assertNull(visited.ctxTable.sems[i]);
		}

		// Dense clear on retained <= 1024 table with non-NONE sem & rehash, plus oversized > 1024 drop
		for (int i = 0; i < 300; i++) {
			long tag = ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx1, (i == 0) ? predA1 : SemanticContext.NONE));
		}
		visited.clear();
		assertFalse(visited.ctxTable.hasNonNoneSem);
		for (int i = 0; i < 900; i++) {
			long tag = ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(visited.addWithContext(tag, ctx1, (i == 0) ? predA1 : SemanticContext.NONE));
		}
		assertTrue(visited.ctxTable.tags.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		assertTrue(visited.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		visited.clear();
		assertNull("Oversized ctxTable (>1024) must be dropped on clear()", visited.ctxTable);

		// 2. ClosureVisitedSet + FreshReturnTracker O(1) multi-wave return-state gate + stamp wraparound + trim
		FreshReturnTracker wl = new FreshReturnTracker();
		BasicState bs = new BasicState(); bs.stateNumber = 1;

		// Empty fresh handle and unallocated rsStamps guard
		assertFalse(wl.hasTwoFresh(FreshReturnTracker.EMPTY_FRESH, 10));
		visited.anyRepeatedReturnState = true;
		assertFalse(visited.wasReturnStateRepeated(10)); // rsStamps == null guard
		visited.anyRepeatedReturnState = false;

		// Single-wave push (even multiple pushes in the same wave 0) must NOT set anyRepeatedReturnState
		visited.recordQueuedReturnState(10, 0);
		visited.recordQueuedReturnState(10, 0);
		assertFalse(visited.anyRepeatedReturnState);
		assertFalse(visited.wasReturnStateRepeated(10));

		// Recording a second distinct wave (wave 1) flips anyRepeatedReturnState=true for state 10 ONLY
		visited.recordQueuedReturnState(10, 1);
		assertTrue(visited.anyRepeatedReturnState);
		assertFalse("Non-repeated returnState 20 stays gated out in O(1)",
			visited.wasReturnStateRepeated(20));
		for (int k = 100; k < 112; k++) {
			visited.recordQueuedReturnState(k, 0);
		}
		assertFalse(visited.wasReturnStateRepeated(99999));
		int f10a = wl.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int f10b = wl.push(f10a, 10);
		int fOther = wl.push(FreshReturnTracker.EMPTY_FRESH, 20);
		int uDepth2 = wl.union(f10b, fOther);
		assertTrue("Repeated returnState 10 runs exact DAG check and detects 2 fresh occurrences",
			visited.wasReturnStateRepeated(10) && wl.hasTwoFresh(uDepth2, 10));
		ATNConfig cfgSmall = ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL);
		wl.recordNextWaveFresh(cfgSmall, uDepth2, true);
		assertNotNull(wl.waveA.keys);
		assertEquals("Initial 32-slot table avoids eager usedSlots allocation", -1, wl.waveA.usedCount);
		visited.clear();
		wl.clearAndTrim();
		assertEquals(-1, wl.waveA.usedCount);
		assertFalse(visited.anyRepeatedReturnState);

		// Grow waveA to 256 slots (>= MIN_TRACK_TABLE_LEN): small wave takes sparse clear, >64 entries takes dense clear
		for (int i = 0; i < 100; i++) {
			wl.waveA.put(ATNConfig.create(bs, i + 1, PredictionContext.EMPTY_LOCAL), i);
		}
		wl.clearAndTrim(); // table now 256 slots, arms usedCount = 0
		assertEquals(0, wl.waveA.usedCount);
		wl.recordNextWaveFresh(cfgSmall, uDepth2, true);
		assertEquals("Small wave on 256-slot table populates sparse usedCount", 1, wl.waveA.usedCount);
		wl.clearAndTrim(); // O(k) sparse clear path!
		assertEquals(0, wl.waveA.usedCount);
		for (int i = 0; i < 70; i++) {
			wl.waveA.put(ATNConfig.create(bs, 1000 + i, PredictionContext.EMPTY_LOCAL), i);
		}
		assertEquals(-1, wl.waveA.usedCount);
		wl.clearAndTrim();
		assertEquals(0, wl.waveA.usedCount);

		// Diamond DAG sharing PUSH & UNION nodes in FreshReturnTracker
		wl.reset();
		int baseLow = wl.union(
			wl.push(FreshReturnTracker.EMPTY_FRESH, 7),
			wl.push(FreshReturnTracker.EMPTY_FRESH, 8));
		int altSide = wl.push(FreshReturnTracker.EMPTY_FRESH, 9);
		int sharedBranch = wl.union(wl.push(baseLow, 44), altSide);
		int sharedSingle = wl.push(sharedBranch, 44);
		int aboveShared = wl.push(sharedSingle, 44);
		int diamondTop = wl.union(
			wl.union(wl.push(baseLow, 9), wl.push(sharedSingle, 55)),
			wl.push(aboveShared, 56));
		assertTrue(wl.hasTwoFresh(diamondTop, 44));
		assertFalse(wl.hasTwoFresh(diamondTop, 777));
		// Shared UNION inside popUnion deduplicates repeated visits to sharedBranch
		int sharedPopUnion = wl.union(
			wl.union(sharedBranch, wl.push(baseLow, 9)),
			wl.union(sharedBranch, wl.push(baseLow, 11)));
		int poppedDiamond = wl.pop(sharedPopUnion, 44);
		assertEquals(baseLow, poppedDiamond);
		wl.clearAndTrim();

		// Idempotent clear() when ctxTable != null and assigned == 0
		assertTrue(visited.addWithContext(tagP, ctx1, SemanticContext.NONE));
		visited.clear();
		visited.clear();

		// Return-state tracker stamp wraparound (-1 -> 0 -> 1) and oversized (>1024) drop
		visited.recordQueuedReturnState(5, 0);
		visited.recordQueuedReturnState(5, 1);
		assertTrue(visited.anyRepeatedReturnState);
		visited.rsTable.stamp = -1;
		visited.resetReturnStates();
		assertEquals(1, visited.rsTable.stamp);
		assertFalse(visited.anyRepeatedReturnState);
		for (int i = 0; i < 600; i++) {
			visited.recordQueuedReturnState(i, 0);
		}
		assertTrue(visited.rsTable.keys.length > 1024);
		assertTrue(visited.isOversized(1024));
		visited.clear();
		assertNull("Oversized rsTable (>1024) must be dropped on clear()", visited.rsTable);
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

		// Rehash starting with pred then NONE triggering rehash + double clear and >1024 shrink on fast table
		ClosureVisitedSet r2 = new ClosureVisitedSet(64);
		assertTrue(r2.addFast(tag));
		r2.clear();
		r2.clear();
		for (int i = 0; i < 800; i++) {
			assertTrue(r2.addFast(ClosureVisitedSet.packKey(i, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE)));
		}
		assertTrue(r2.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		r2.clear(); // shrinks fastKeys back to DEFAULT_MAX_RETAINED_CAPACITY
		assertFalse(r2.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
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

		FreshReturnTracker trackerCheck = new FreshReturnTracker();
		assertFalse(trackerCheck.isOversized(8));
		BasicState checkSt = new BasicState(); checkSt.stateNumber = 1;
		ATNConfig cfg1 = ATNConfig.create(checkSt, 1, PredictionContext.EMPTY_LOCAL);
		trackerCheck.waveB.put(cfg1, 1);
		assertTrue(trackerCheck.waveB.isOversized(16));
		assertFalse(trackerCheck.waveB.isOversized(64));
		assertTrue(trackerCheck.isOversized(16));
		assertFalse(trackerCheck.isOversized(64));
		trackerCheck.waveA.put(cfg1, 1);
		assertTrue(trackerCheck.waveA.isOversized(16));
		assertTrue(trackerCheck.isOversized(16));
		trackerCheck.clearAndTrim();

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
		assertFalse("Acyclic 3-rule chain must be proven zero-token cycle free", summary.hasZeroTokenRuleCycle);
		Parser p = newStubParser(chainAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator sim = p.getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();

		// Run waves directly on ec so bufferA and bufferB are allocated and retained!
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dst = new ATNConfigSet();
		ec.curConfigs = dst;
		ec.curBusy = ec.retainedBusy();
		ec.curContextCache = cache;
		ec.curStates = chainAtn.statesSnapshot;
		ec.curSummary = summary;
		ec.curSummaryEpoch = summary.structuralEpoch;
		ec.curDirect = true;
		ec.runWaves(sim, src, dst, summary, false, cache, false, true);
		assertNotNull(ec.retainedBufferA());
		assertNotNull(ec.retainedBufferB());
		assertTrue(ec.isRetainedBufferAEmpty());
		// Add a config into bufferA to exercise isRetainedBufferAEmpty() == false
		ec.retainedBufferA().add(ATNConfig.create(leaf, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ec.isRetainedBufferAEmpty());
		// Grow bufferB larger than bufferA's capacity so bufferA.isOversized(capA)==false while bufferB.isOversized(capA)==true!
		int capA = 16;
		while (ec.retainedBufferA().isOversized(capA)) {
			capA <<= 1;
		}
		for (int i = 0; i < capA * 2; i++) {
			ec.retainedBufferB().add(ATNConfig.create(leaf, 1 + i, PredictionContext.EMPTY_LOCAL));
		}
		assertTrue(ec.isOversized(4)); // bufferA oversized
		assertFalse(ec.retainedBufferA().isOversized(capA));
		assertTrue(ec.retainedBufferB().isOversized(capA));
		assertTrue(ec.isOversized(capA)); // bufferA NOT oversized, bufferB IS oversized!
		assertFalse(ec.isOversized(1 << 20)); // none oversized
		ec.bfsWorklist.clearBuffers();

		// Stale epoch guard in runWaves: bump structuralEpoch after summary was built!
		chainAtn.bumpStructuralEpoch();
		ec.visited.clear();
		ATNConfigSet dstStale = new ATNConfigSet();
		ec.curConfigs = dstStale;
		ec.curSummaryEpoch = summary.structuralEpoch;
		ec.runWaves(sim, src, dstStale, summary, false, cache, false, true);
		assertTrue(dstStale.getStates().contains(leaf));
		// Check EpsilonClosure.isOversized when ONLY returnTracker is oversized (maxCap=32 so activePushReturns doesn't short-circuit!)
		EpsilonClosure cleanEc = new EpsilonClosure(sim);
		cleanEc.returnTracker = trackerCheck;
		for (int i = 0; i < 20; i++) {
			trackerCheck.waveA.put(ATNConfig.create(checkSt, 200 + i, PredictionContext.EMPTY_LOCAL), i);
		}
		assertTrue("returnTracker waveA=64 must make isOversized(32) true via returnTracker branch",
			cleanEc.isOversized(32));
		assertFalse(cleanEc.isOversized(1 << 20));
		trackerCheck.clearAndTrim();
		ec.unbind();

		// 2. Arena DAG edge branches (workStack growth in both popUnion and hasTwoFreshDag,
		//    memoVal lazy init after popUnion, both-children-ready UNION diamond, !aReady && bReady,
		//    early-exit hits, PUSH stack grow, workStack-only isOversized, and single-probe slot helpers)
		FreshReturnTracker dag = new FreshReturnTracker();
		// 2a. popUnion stack growth (> 32 nested unions on fresh workStack) + memoStamp without memoVal
		int deepUnion = dag.push(FreshReturnTracker.EMPTY_FRESH, 1);
		for (int i = 0; i < 40; i++) {
			deepUnion = dag.union(deepUnion, dag.push(FreshReturnTracker.EMPTY_FRESH, 100 + i));
		}
		assertEquals(FreshReturnTracker.EMPTY_FRESH, dag.pop(deepUnion, 1));
		assertNotNull(dag.memoStamp);
		assertNull(dag.memoVal);
		// Calling hasTwoFreshDag now exercises memoStamp != null && memoVal == null allocation
		assertFalse(dag.hasTwoFresh(deepUnion, 999));
		assertNotNull(dag.memoVal);
		// workStack-only oversized check: u_k = union(u_{k-1}, u_{k-3}) adds +2 stack entries per 1 node,
		// so 21 nodes keep nodeRs.length == 32 while growing workStack.length to 64!
		FreshReturnTracker wsOnly = new FreshReturnTracker();
		int[] fib = new int[21];
		fib[0] = wsOnly.push(FreshReturnTracker.EMPTY_FRESH, 10);
		fib[1] = wsOnly.push(FreshReturnTracker.EMPTY_FRESH, 11);
		fib[2] = wsOnly.push(FreshReturnTracker.EMPTY_FRESH, 12);
		for (int i = 3; i < fib.length; i++) {
			fib[i] = wsOnly.union(fib[i - 1], fib[i - 3]);
		}
		assertFalse(wsOnly.hasTwoFresh(fib[fib.length - 1], 888));
		assertEquals(32, wsOnly.nodeRs.length);
		assertEquals(64, wsOnly.workStack.length);
		assertTrue("workStack oversized while nodeRs is not", wsOnly.isOversized(32));
		assertFalse(wsOnly.isOversized(64));

		// 2b. Diamond where both children of a UNION are already computed (aReady && bReady),
		//     !aReady && bReady, early-exit hits, and PUSH stack growth
		FreshReturnTracker d2 = new FreshReturnTracker();
		int x = d2.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int y = d2.push(FreshReturnTracker.EMPTY_FRESH, 20);
		int z = d2.push(FreshReturnTracker.EMPTY_FRESH, 30);
		int uXY = d2.union(x, y); // left branch computes x and y
		int uYX = d2.union(y, x); // distinct UNION node whose both children are already ready after uXY!
		int uDupInner = d2.union(uXY, z);
		// Outer union evaluates uXY first (computing x, y, uXY), then visits uYX (aReady && bReady both true!)
		assertFalse(d2.hasTwoFresh(d2.union(uXY, uYX), 10));
		assertFalse(d2.hasTwoFresh(d2.union(d2.push(uXY, 40), uDupInner), 10));
		// !aReady && bReady: left child computes ry first, then right union(rx, ry) has aReady==false, bReady==true
		FreshReturnTracker dRightReady = new FreshReturnTracker();
		int rx = dRightReady.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int ry = dRightReady.push(FreshReturnTracker.EMPTY_FRESH, 20);
		assertFalse(dRightReady.hasTwoFresh(dRightReady.union(dRightReady.push(ry, 99), dRightReady.union(rx, ry)), 10));
		// Early-exit on both pre-order and post-order PUSH hits
		int x2 = d2.push(x, 10);
		assertTrue(d2.hasTwoFresh(d2.union(y, x2), 10));
		assertTrue(d2.hasTwoFresh(d2.union(d2.push(d2.push(d2.push(z, 44), 44), 44), y), 44));
		// PUSH stack growth inside hasTwoFreshDag (> 32 stack entries from deep PUSH chain inside UNION)
		FreshReturnTracker pushGrow = new FreshReturnTracker();
		int deepPush = pushGrow.push(FreshReturnTracker.EMPTY_FRESH, 50);
		for (int i = 0; i < 35; i++) {
			deepPush = pushGrow.push(deepPush, 60 + i);
		}
		int pgAlt = pushGrow.push(FreshReturnTracker.EMPTY_FRESH, 99);
		assertFalse(pushGrow.hasTwoFresh(pushGrow.union(deepPush, pgAlt), 777));
		assertTrue(pushGrow.workStack.length >= 64);

		// Exercise recordQueuedPush when slot == null (defensive guard)
		EpsilonClosureColdOps.recordQueuedPush(ec, null, 10, false, 0);

		// 2c. Exercise ATNConfigSet.addTransformedReturningSlot & addReturningSlot across base hit/miss,
		//     equal-copy sem, unmerged overflow (key skip, hit, miss), null cache, and OrderedATNConfigSet subclass!
		ATNConfigSet matchSet = new ATNConfigSet();
		SemanticContext pred1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext pred1Copy = new SemanticContext.Predicate(0, 1, false);
		SemanticContext pred2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext pred2Copy = new SemanticContext.Predicate(0, 2, false);
		SemanticContext pred3 = new SemanticContext.Predicate(0, 3, false);
		PredictionContext ctxA = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
		PredictionContext ctxB = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 6);
		ATNConfig tmpl1 = ATNConfig.create(leaf, 1, ctxA, pred1);
		ATNConfig slot1 = matchSet.addTransformedReturningSlot(leaf, tmpl1, ctxA, null);
		assertNotNull(slot1);
		assertSame(slot1, matchSet.addTransformedReturningSlot(leaf, tmpl1, ctxB, cache));
		assertSame(slot1, matchSet.addTransformedReturningSlot(leaf, ATNConfig.create(leaf, 1, ctxA, pred1Copy), ctxA, cache));
		// Add distinct (state, alt) into unmerged first so overflow loop exercises key != keyOf(...) skip
		ATNConfig mcOther1 = matchSet.addReturningSlot(ATNConfig.create(leaf2, 1, ctxA, pred1), null);
		ATNConfig mcOther2 = matchSet.addReturningSlot(ATNConfig.create(leaf2, 1, ctxA, pred2), cache);
		assertSame(mcOther1, matchSet.addReturningSlot(ATNConfig.create(leaf2, 1, ctxB, pred1Copy), cache));
		assertSame(mcOther2, matchSet.addReturningSlot(ATNConfig.create(leaf2, 1, ctxB, pred2Copy), cache));
		ATNConfig slot2 = matchSet.addTransformedReturningSlot(leaf, ATNConfig.create(leaf, 1, ctxA, pred2), ctxA, cache);
		assertSame(slot2, matchSet.addTransformedReturningSlot(leaf, ATNConfig.create(leaf, 1, ctxB, pred2Copy), ctxB, cache));
		ATNConfig slot3 = matchSet.addTransformedReturningSlot(leaf, ATNConfig.create(leaf, 1, ctxA, pred3), ctxA, cache);
		assertEquals(5, matchSet.size());
		assertTrue(slot3 != slot1 && slot3 != slot2);
		// Writable subclass (OrderedATNConfigSet): merges only on full equality (same context)
		OrderedATNConfigSet ordSet = new OrderedATNConfigSet();
		ATNConfig ord1 = ordSet.addTransformedReturningSlot(leaf, tmpl1, ctxA, cache);
		assertNotNull(ord1);
		assertSame(ord1, ordSet.addTransformedReturningSlot(leaf, tmpl1, ctxA, cache));
		ATNConfig ord1b = ordSet.addTransformedReturningSlot(leaf, tmpl1, ctxB, cache);
		assertNotNull(ord1b);
		assertTrue(ord1b != ord1);
		ATNConfig ord2 = ordSet.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred2), cache);
		assertNotNull(ord2);
		assertSame(ord2, ordSet.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred2Copy), cache));
		assertSame(ord1, ordSet.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred1Copy), cache));

		// Custom ATNConfigSet subclass inheriting default (state, alt) + semantic merge:
		// exercises custom addTransformedReturningSlot (same & distinct ctx) and findCustomMatchingSlot
		// across primary bucket hit, unmerged overflow skip/hit, and non-inserting override fallbacks.
		ATNConfigSet customSub = new ATNConfigSet() { };
		ATNConfig cs1 = customSub.addTransformedReturningSlot(leaf, tmpl1, ctxA, cache);
		assertSame(cs1, customSub.addTransformedReturningSlot(leaf, tmpl1, ctxB, cache));
		ATNConfig cs2 = customSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred2), cache);
		ATNConfig cs3 = customSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred3), cache);
		assertSame(cs2, customSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxB, pred2Copy), cache));
		assertSame(cs3, customSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxB, pred3), cache));

		// Non-inserting subclass exercises findCustomMatchingSlot defensive null returns
		final boolean[] allowAdd = { true };
		ATNConfigSet rejectingSub = new ATNConfigSet() {
			@Override
			public boolean add(ATNConfig e, PredictionContextCache contextCache) {
				return allowAdd[0] && super.add(e, contextCache);
			}
		};
		allowAdd[0] = false;
		assertNull(rejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred1), cache)); // mapIndex < 0
		allowAdd[0] = true;
		rejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred1), cache);
		allowAdd[0] = false;
		assertNull(rejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred2), cache)); // unmerged == null
		allowAdd[0] = true;
		rejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred2), cache);
		allowAdd[0] = false;
		assertNull(rejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred3), cache)); // unmerged miss
		ATNConfigSet readonlyRejectingSub = new ATNConfigSet(rejectingSub, true) {
			@Override
			public boolean add(ATNConfig e, PredictionContextCache contextCache) {
				return false;
			}
		};
		assertNull(readonlyRejectingSub.addReturningSlot(ATNConfig.create(leaf, 1, ctxA, pred1), cache)); // mergedConfigs == null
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
		// Grow rsKeys in a fresh EpsilonClosure with 40 distinct returnStates via visited.recordQueuedReturnState so rsKeys=128 > visited(32) & activePushReturns(32)!
		EpsilonClosure rsEc = new EpsilonClosure(wSim);
		for (int i = 0; i < 40; i++) {
			rsEc.visited.recordQueuedReturnState(100 + i, 0);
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

	@Test
	public void testStaticZeroTokenRuleCycleDetection() {
		// 1. Acyclic multi-rule grammar (with duplicate rule edges, >16 edges for CSR growth, and a nullable leaf rule) -> false
		ATN acyclic = new ATN(ATNType.PARSER, 3);
		int numRules = 10;
		RuleStartState[] starts = new RuleStartState[numRules];
		RuleStopState[] stops = new RuleStopState[numRules];
		for (int i = 0; i < numRules; i++) {
			starts[i] = new RuleStartState(); starts[i].ruleIndex = i;
			stops[i] = new RuleStopState(); stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			acyclic.addState(starts[i]);
			acyclic.addState(stops[i]);
		}
		acyclic.ruleToStartState = starts;
		acyclic.ruleToStopState = stops;
		// Last rule is nullable; every earlier rule calls later rules (>16 edges total + duplicate edges)
		starts[numRules - 1].addTransition(new EpsilonTransition(stops[numRules - 1]));
		for (int i = 0; i < numRules - 1; i++) {
			for (int j = i + 1; j < numRules; j++) {
				BasicState f = new BasicState(); f.ruleIndex = i;
				acyclic.addState(f);
				starts[i].addTransition(new RuleTransition(starts[j], j, 0, f));
				f.addTransition(new AtomTransition(stops[i], 1));
			}
			// Duplicate edge to exercise edgeSeen dedup
			BasicState dupF = new BasicState(); dupF.ruleIndex = i;
			acyclic.addState(dupF);
			starts[i].addTransition(new RuleTransition(starts[i + 1], i + 1, 0, dupF));
			dupF.addTransition(new AtomTransition(stops[i], 2));
		}
		for (ATNState st : acyclic.states) {
			st.freezeOptimizedTransitions();
		}
		acyclic.freezeStatesSnapshot();
		ATNStaticSummary acyclicSummary = acyclic.getStaticSummary();
		assertNotNull(acyclicSummary);
		assertFalse("Acyclic DAG with nullable leaf must report hasZeroTokenRuleCycle == false",
			acyclicSummary.hasZeroTokenRuleCycle);

		// 2. Direct left-recursion (r0 -> r0) -> true
		ATN directRec = new ATN(ATNType.PARSER, 2);
		RuleStartState dr0 = new RuleStartState(); dr0.ruleIndex = 0;
		RuleStopState dr0Stop = new RuleStopState(); dr0Stop.ruleIndex = 0; dr0.stopState = dr0Stop;
		BasicState dr0Follow = new BasicState(); dr0Follow.ruleIndex = 0;
		directRec.addState(dr0); directRec.addState(dr0Stop); directRec.addState(dr0Follow);
		directRec.ruleToStartState = new RuleStartState[] { dr0 };
		directRec.ruleToStopState = new RuleStopState[] { dr0Stop };
		dr0.addTransition(new RuleTransition(dr0, 0, 0, dr0Follow));
		dr0Follow.addTransition(new AtomTransition(dr0Stop, 1));
		directRec.freezeStatesSnapshot();
		assertTrue("Direct zero-token self-loop must set hasZeroTokenRuleCycle",
			directRec.getStaticSummary().hasZeroTokenRuleCycle);

		// 3. Hidden nullable-prefix left-recursion: r0 : opt r0 'a' | 'b' ; opt : ; -> true
		ATN hiddenRec = new ATN(ATNType.PARSER, 2);
		RuleStartState h0 = new RuleStartState(); h0.ruleIndex = 0;
		RuleStopState h0Stop = new RuleStopState(); h0Stop.ruleIndex = 0; h0.stopState = h0Stop;
		RuleStartState hOpt = new RuleStartState(); hOpt.ruleIndex = 1;
		RuleStopState hOptStop = new RuleStopState(); hOptStop.ruleIndex = 1; hOpt.stopState = hOptStop;
		BasicState afterOpt = new BasicState(); afterOpt.ruleIndex = 0;
		BasicState afterH0 = new BasicState(); afterH0.ruleIndex = 0;
		for (ATNState st : new ATNState[] { h0, h0Stop, hOpt, hOptStop, afterOpt, afterH0 }) {
			hiddenRec.addState(st);
		}
		hiddenRec.ruleToStartState = new RuleStartState[] { h0, hOpt };
		hiddenRec.ruleToStopState = new RuleStopState[] { h0Stop, hOptStop };
		h0.addTransition(new RuleTransition(hOpt, 1, 0, afterOpt));
		afterOpt.addTransition(new RuleTransition(h0, 0, 0, afterH0));
		afterH0.addTransition(new AtomTransition(h0Stop, 1));
		hOpt.addTransition(new EpsilonTransition(hOptStop));
		hiddenRec.freezeStatesSnapshot();
		assertTrue("Hidden nullable-prefix left-recursion must set hasZeroTokenRuleCycle",
			hiddenRec.getStaticSummary().hasZeroTokenRuleCycle);

		// 4. Mutual left-recursion (r0 -> r1 -> r0) -> true
		ATN mutual = new ATN(ATNType.PARSER, 2);
		RuleStartState m0 = new RuleStartState(); m0.ruleIndex = 0;
		RuleStopState m0Stop = new RuleStopState(); m0Stop.ruleIndex = 0; m0.stopState = m0Stop;
		RuleStartState m1 = new RuleStartState(); m1.ruleIndex = 1;
		RuleStopState m1Stop = new RuleStopState(); m1Stop.ruleIndex = 1; m1.stopState = m1Stop;
		BasicState mf0 = new BasicState(); mf0.ruleIndex = 0;
		BasicState mf1 = new BasicState(); mf1.ruleIndex = 1;
		for (ATNState st : new ATNState[] { m0, m0Stop, m1, m1Stop, mf0, mf1 }) {
			mutual.addState(st);
		}
		mutual.ruleToStartState = new RuleStartState[] { m0, m1 };
		mutual.ruleToStopState = new RuleStopState[] { m0Stop, m1Stop };
		m0.addTransition(new RuleTransition(m1, 1, 0, mf0));
		mf0.addTransition(new AtomTransition(m0Stop, 1));
		m1.addTransition(new RuleTransition(m0, 0, 0, mf1));
		mf1.addTransition(new AtomTransition(m1Stop, 2));
		mutual.freezeStatesSnapshot();
		assertTrue("Mutual zero-token rule cycle must set hasZeroTokenRuleCycle",
			mutual.getStaticSummary().hasZeroTokenRuleCycle);

		// 5. RuleStopState with outgoing RuleTransition falls back conservatively to true
		ATN stopRuleAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState sr0 = new RuleStartState(); sr0.ruleIndex = 0;
		RuleStopState sr0Stop = new RuleStopState(); sr0Stop.ruleIndex = 0; sr0.stopState = sr0Stop;
		RuleStartState sr1 = new RuleStartState(); sr1.ruleIndex = 1;
		RuleStopState sr1Stop = new RuleStopState(); sr1Stop.ruleIndex = 1; sr1.stopState = sr1Stop;
		for (ATNState st : new ATNState[] { sr0, sr0Stop, sr1, sr1Stop }) {
			stopRuleAtn.addState(st);
		}
		stopRuleAtn.ruleToStartState = new RuleStartState[] { sr0, sr1 };
		stopRuleAtn.ruleToStopState = new RuleStopState[] { sr0Stop, sr1Stop };
		sr0.addTransition(new EpsilonTransition(sr0Stop));
		sr0Stop.addTransition(new RuleTransition(sr1, 1, 0, sr0Stop));
		sr1.addTransition(new AtomTransition(sr1Stop, 1));
		stopRuleAtn.freezeStatesSnapshot();
		assertTrue("RuleTransition attached to RuleStopState must fall back conservatively",
			stopRuleAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 6. Null ruleStart / ruleStop slots and detached/unanalyzable states
		ATN nullSlotAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ns0 = new RuleStartState(); ns0.ruleIndex = 0;
		RuleStopState ns0Stop = new RuleStopState(); ns0Stop.ruleIndex = 0; ns0.stopState = ns0Stop;
		nullSlotAtn.addState(ns0);
		nullSlotAtn.addState(ns0Stop);
		nullSlotAtn.ruleToStartState = new RuleStartState[] { ns0, null };
		nullSlotAtn.ruleToStopState = new RuleStopState[] { ns0Stop, null };
		ns0.addTransition(new AtomTransition(ns0Stop, 1));
		nullSlotAtn.freezeStatesSnapshot();
		assertFalse(nullSlotAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// Detached RuleTransition target (not matching ruleStarts[callee]) -> conservative true
		ATN detachedTarget = new ATN(ATNType.PARSER, 2);
		RuleStartState dt0 = new RuleStartState(); dt0.ruleIndex = 0;
		RuleStopState dt0Stop = new RuleStopState(); dt0Stop.ruleIndex = 0; dt0.stopState = dt0Stop;
		RuleStartState rogue = new RuleStartState(); rogue.ruleIndex = 0;
		detachedTarget.addState(dt0); detachedTarget.addState(dt0Stop);
		detachedTarget.ruleToStartState = new RuleStartState[] { dt0 };
		detachedTarget.ruleToStopState = new RuleStopState[] { dt0Stop };
		dt0.addTransition(new RuleTransition(rogue, 0, 0, dt0Stop));
		detachedTarget.freezeStatesSnapshot();
		assertTrue(detachedTarget.getStaticSummary().hasZeroTokenRuleCycle);

		// 7. Synthetic optimizedTransition making a rule nullable exposes a hidden cycle via optNull fixed point
		ATN optNullCycle = new ATN(ATNType.PARSER, 2);
		RuleStartState on0 = new RuleStartState(); on0.ruleIndex = 0;
		RuleStopState on0Stop = new RuleStopState(); on0Stop.ruleIndex = 0; on0.stopState = on0Stop;
		RuleStartState on1 = new RuleStartState(); on1.ruleIndex = 1;
		RuleStopState on1Stop = new RuleStopState(); on1Stop.ruleIndex = 1; on1.stopState = on1Stop;
		BasicState onAfter1 = new BasicState(); onAfter1.ruleIndex = 0;
		for (ATNState st : new ATNState[] { on0, on0Stop, on1, on1Stop, onAfter1 }) {
			optNullCycle.addState(st);
		}
		optNullCycle.ruleToStartState = new RuleStartState[] { on0, on1 };
		optNullCycle.ruleToStopState = new RuleStopState[] { on0Stop, on1Stop };
		on0.addTransition(new RuleTransition(on1, 1, 0, onAfter1));
		onAfter1.addTransition(new RuleTransition(on0, 0, 0, on0Stop));
		on1.addTransition(new AtomTransition(on1Stop, 1));
		// Manually add an optimized epsilon shortcut to on1Stop (not present in unoptimized transitions!)
		on1.addOptimizedTransition(new AtomTransition(on1Stop, 1));
		on1.addOptimizedTransition(new EpsilonTransition(on1Stop));
		optNullCycle.freezeStatesSnapshot();
		assertTrue("Nullability introduced only on optimizedTransitions must still expose hidden cycle",
			optNullCycle.getStaticSummary().hasZeroTokenRuleCycle);

		// 8. Shared followState after two nullable calls (visited[fsn] == curStamp) -> acyclic false
		ATN sharedFollow = new ATN(ATNType.PARSER, 2);
		RuleStartState sf0 = new RuleStartState(); sf0.ruleIndex = 0;
		RuleStopState sf0Stop = new RuleStopState(); sf0Stop.ruleIndex = 0; sf0.stopState = sf0Stop;
		RuleStartState sf1 = new RuleStartState(); sf1.ruleIndex = 1;
		RuleStopState sf1Stop = new RuleStopState(); sf1Stop.ruleIndex = 1; sf1.stopState = sf1Stop;
		BasicState sfShared = new BasicState(); sfShared.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sf0, sf0Stop, sf1, sf1Stop, sfShared }) {
			sharedFollow.addState(st);
		}
		sharedFollow.ruleToStartState = new RuleStartState[] { sf0, sf1 };
		sharedFollow.ruleToStopState = new RuleStopState[] { sf0Stop, sf1Stop };
		sf0.addTransition(new RuleTransition(sf1, 1, 0, sfShared));
		sf0.addTransition(new RuleTransition(sf1, 1, 0, sfShared));
		sfShared.addTransition(new AtomTransition(sf0Stop, 1));
		sf1.addTransition(new EpsilonTransition(sf1Stop));
		sharedFollow.freezeStatesSnapshot();
		assertFalse(sharedFollow.getStaticSummary().hasZeroTokenRuleCycle);

		// 9. Nullable callee with null followState or detached followState -> conservative true
		ATN nullFollowAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState nf0 = new RuleStartState(); nf0.ruleIndex = 0;
		RuleStopState nf0Stop = new RuleStopState(); nf0Stop.ruleIndex = 0; nf0.stopState = nf0Stop;
		RuleStartState nf1 = new RuleStartState(); nf1.ruleIndex = 1;
		RuleStopState nf1Stop = new RuleStopState(); nf1Stop.ruleIndex = 1; nf1.stopState = nf1Stop;
		nullFollowAtn.addState(nf0); nullFollowAtn.addState(nf0Stop);
		nullFollowAtn.addState(nf1); nullFollowAtn.addState(nf1Stop);
		nullFollowAtn.ruleToStartState = new RuleStartState[] { nf0, nf1 };
		nullFollowAtn.ruleToStopState = new RuleStopState[] { nf0Stop, nf1Stop };
		nf0.addTransition(new RuleTransition(nf1, 1, 0, null));
		nf1.addTransition(new EpsilonTransition(nf1Stop));
		nullFollowAtn.freezeStatesSnapshot();
		assertTrue(nullFollowAtn.getStaticSummary().hasZeroTokenRuleCycle);

		ATN detachedFollowAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState df0 = new RuleStartState(); df0.ruleIndex = 0;
		RuleStopState df0Stop = new RuleStopState(); df0Stop.ruleIndex = 0; df0.stopState = df0Stop;
		RuleStartState df1 = new RuleStartState(); df1.ruleIndex = 1;
		RuleStopState df1Stop = new RuleStopState(); df1Stop.ruleIndex = 1; df1.stopState = df1Stop;
		BasicState rogueFollow = new BasicState(); rogueFollow.stateNumber = 999;
		detachedFollowAtn.addState(df0); detachedFollowAtn.addState(df0Stop);
		detachedFollowAtn.addState(df1); detachedFollowAtn.addState(df1Stop);
		detachedFollowAtn.ruleToStartState = new RuleStartState[] { df0, df1 };
		detachedFollowAtn.ruleToStopState = new RuleStopState[] { df0Stop, df1Stop };
		df0.addTransition(new RuleTransition(df1, 1, 0, rogueFollow));
		df1.addTransition(new EpsilonTransition(df1Stop));
		detachedFollowAtn.freezeStatesSnapshot();
		assertTrue(detachedFollowAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 10. Detached non-rule epsilon target -> conservative true
		ATN detachedEpsAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState de0 = new RuleStartState(); de0.ruleIndex = 0;
		RuleStopState de0Stop = new RuleStopState(); de0Stop.ruleIndex = 0; de0.stopState = de0Stop;
		BasicState rogueTarget = new BasicState(); rogueTarget.stateNumber = 999;
		detachedEpsAtn.addState(de0); detachedEpsAtn.addState(de0Stop);
		detachedEpsAtn.ruleToStartState = new RuleStartState[] { de0 };
		detachedEpsAtn.ruleToStopState = new RuleStopState[] { de0Stop };
		de0.addTransition(new EpsilonTransition(rogueTarget));
		detachedEpsAtn.freezeStatesSnapshot();
		assertTrue(detachedEpsAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 11. Detached RuleStartState -> conservative true
		ATN detachedStartAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ds0 = new RuleStartState(); ds0.ruleIndex = 0; ds0.stateNumber = 999;
		RuleStopState ds0Stop = new RuleStopState(); ds0Stop.ruleIndex = 0; ds0.stopState = ds0Stop;
		detachedStartAtn.addState(ds0Stop);
		detachedStartAtn.ruleToStartState = new RuleStartState[] { ds0 };
		detachedStartAtn.ruleToStopState = new RuleStopState[] { ds0Stop };
		detachedStartAtn.freezeStatesSnapshot();
		assertTrue(detachedStartAtn.getStaticSummary().hasZeroTokenRuleCycle);
	}

	@Test
	public void testDeepPreExistingContextDagWithCyclicClosureAndHeterogeneousDepths() {
		// Regression oracle for GROOVY-12898:
		// Build a mutually left-recursive ATN (so hasZeroTokenRuleCycle == true and
		// FreshReturnTracker runs actively on every BFS wave) with a nullable rule
		// that pops fresh frames, a tail-call rule merging with a non-tail push, and
		// feed a 2,000-deep pre-existing ArrayPredictionContext + SingletonPredictionContext
		// DAG (outer caller frames) alongside a depth-0 EMPTY_LOCAL config (heterogeneous source depths!).
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2.stopState = r2Stop;
		RuleStartState outer = new RuleStartState(); outer.ruleIndex = 3;
		RuleStopState outerStop = new RuleStopState(); outerStop.ruleIndex = 3; outer.stopState = outerStop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		BasicState r2Follow = new BasicState(); r2Follow.ruleIndex = 2;
		BasicState r0Leaf = new BasicState(); r0Leaf.ruleIndex = 0;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;
		BasicState r2AfterLeaf = new BasicState(); r2AfterLeaf.ruleIndex = 0;
		BasicState outerFollowA = new BasicState(); outerFollowA.ruleIndex = 3;
		BasicState outerFollowB = new BasicState(); outerFollowB.ruleIndex = 3;
		for (ATNState st : new ATNState[] {
			r0, r0Stop, r1, r1Stop, r2, r2Stop, outer, outerStop,
			r0Follow, r1Follow, r2Follow, r0Leaf, r1Leaf, r2AfterLeaf, outerFollowA, outerFollowB
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, outer };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop, outerStop };

		// r0 : r1 'a' | r2 (r0 'a' | 'd') | 'b' ; (mutual cycle with r1, plus nullable r2 that pops back to r2Follow)
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0.addTransition(new RuleTransition(r2, 2, 0, r2Follow));
		r0.addTransition(new EpsilonTransition(r0Leaf));
		r0Leaf.addTransition(new AtomTransition(r0Stop, 2));
		r0Follow.addTransition(new AtomTransition(r0Stop, 1));
		r2Follow.addTransition(new RuleTransition(r0, 0, 0, r0Follow));
		r2Follow.addTransition(new EpsilonTransition(r2AfterLeaf));
		r2AfterLeaf.addTransition(new AtomTransition(r0Stop, 4));
		// r1 : r0 'c' | 'a' | tail(r0) ;
		r1.addTransition(new RuleTransition(r0, 0, 0, r1Follow));
		RuleTransition tailToR0 = new RuleTransition(r0, 0, 0, r1Stop);
		tailToR0.optimizedTailCall = true;
		r1.addTransition(tailToR0);
		r1.addTransition(new EpsilonTransition(r1Leaf));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 1));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));
		// r2 : eps ; (nullable so BFS pops fresh r2Follow back into r0!)
		r2.addTransition(new EpsilonTransition(r2Stop));
		// outer : 'd' r0 'd' | 'd' r0 'c' ; (outer caller frames for the 2,000-deep pre-existing DAG)
		outer.addTransition(new AtomTransition(outerFollowA, 4));
		outerFollowA.addTransition(new AtomTransition(outerStop, 4));
		outerFollowB.addTransition(new AtomTransition(outerStop, 3));

		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		assertTrue(atn.getStaticSummary().hasZeroTokenRuleCycle);

		// Build a 2,000-deep pre-existing ArrayPredictionContext + SingletonPredictionContext DAG
		PredictionContext deep = PredictionContext.EMPTY_LOCAL;
		for (int i = 0; i < 1000; i++) {
			PredictionContext left = new SingletonPredictionContext(deep, outerFollowA.stateNumber);
			PredictionContext right = new SingletonPredictionContext(deep, outerFollowB.stateNumber);
			deep = new ArrayPredictionContext(
				new PredictionContext[] { left, right },
				new int[] { outerFollowA.stateNumber, outerFollowB.stateNumber });
		}

		// Heterogeneous sourceConfigs: depth-2000 config + depth-0 EMPTY_LOCAL config together!
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, deep));
		src.add(ATNConfig.create(r0, 2, PredictionContext.EMPTY_LOCAL));

		Parser parser = newStubParser(atn, Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b")));
		ParserATNSimulator directSim = parser.getInterpreter();
		directSim.optimize_tail_calls = true;
		directSim.tail_call_preserves_sll = false;
		EpsilonClosure directEc = new EpsilonClosure(directSim);
		PredictionContextCache cache = new PredictionContextCache();

		// Direct path: must NOT traverse the 2,000-deep pre-existing DAG and must NOT StackOverflowError!
		ATNConfigSet directOut = new ATNConfigSet();
		directEc.close(src, directOut, false, true, cache, false);
		assertTrue(directOut.getStates().contains(r0Leaf));
		assertTrue(directOut.getStates().contains(r1Leaf));
		assertTrue(directOut.getStates().contains(r2AfterLeaf));
		assertNotNull(directEc.returnTracker);
		assertTrue("Wave-fresh arena must stay tiny regardless of 2000-deep pre-existing DAG",
			directEc.returnTracker.nodeRs == null || directEc.returnTracker.nodeRs.length <= 256);

		// Virtual subclass path (direct == false, e.g. ProfilingATNSimulator): identical states & O(wave) work!
		ParserATNSimulator virtualSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts,
					contextCache, depth, treatEofAsEpsilon);
			}
		};
		virtualSim.optimize_tail_calls = true;
		virtualSim.tail_call_preserves_sll = false;
		ATNConfigSet virtualOut = new ATNConfigSet();
		virtualSim.closure(src, virtualOut, false, true, new PredictionContextCache(), false);
		assertEquals("Direct and virtual paths must discover identical reachable states",
			directOut.getStates(), virtualOut.getStates());
		EpsilonClosure virtualEc = virtualSim.epsilonClosure();
		assertNotNull(virtualEc.returnTracker);
		assertTrue("Virtual wave-fresh arena must stay tiny regardless of 2000-deep pre-existing DAG",
			virtualEc.returnTracker.nodeRs == null || virtualEc.returnTracker.nodeRs.length <= 256);
	}

	@Test(timeout = 3000)
	public void testP0BusySetSubstitutingSubclassOnCyclicAtnBfsAndRecursiveTerminates() {
		// Mutual left-recursive ATN:
		//   r0 : r1 'a' | 'b' ;
		//   r1 : r0 'c' | 'a' ;
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r0Leaf = new BasicState(); r0Leaf.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;
		for (ATNState st : new ATNState[] { r0, r0Stop, r1, r1Stop, r0Follow, r0Leaf, r1Follow, r1Leaf }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0.addTransition(new EpsilonTransition(r0Leaf));
		r0Follow.addTransition(new AtomTransition(r0Stop, 1));
		r0Leaf.addTransition(new AtomTransition(r0Stop, 2));
		r1.addTransition(new RuleTransition(r0, 0, 0, r1Follow));
		r1.addTransition(new EpsilonTransition(r1Leaf));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 1));
		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		Parser parser = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		final boolean[] nestedRan = new boolean[1];
		// Subclass substitutes closureBusy with a fresh HashSet on every call AND triggers an unrelated
		// nested closure once while inClose == true (must not corrupt outer waveA/waveB or disable cycle tracking).
		ParserATNSimulator busySwapSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				if (!nestedRan[0] && intermediate != null && !collectPredicates) {
					nestedRan[0] = true;
					ATNConfigSet sideConfigs = new ATNConfigSet();
					ATNConfigSet sideInter = new ATNConfigSet();
					super.closure(ATNConfig.create(r0Leaf, 1, PredictionContext.EMPTY_LOCAL),
						sideConfigs, sideInter, new HashSet<ATNConfig>(), false, true, contextCache, 0, false);
					assertTrue(sideConfigs.getStates().contains(r0Leaf));
				}
				Set<ATNConfig> swappedBusy = new HashSet<ATNConfig>(closureBusy);
				super.closure(config, configs, intermediate, swappedBusy, collectPredicates,
					hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};

		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet bfsOut = new ATNConfigSet();
		busySwapSim.closure(src, bfsOut, false, true, new PredictionContextCache(), false);
		assertTrue(nestedRan[0]);
		assertTrue("BFS with substituted closureBusy must terminate and reach r0Leaf", bfsOut.getStates().contains(r0Leaf));
		assertTrue("BFS with substituted closureBusy must terminate and reach r1Leaf", bfsOut.getStates().contains(r1Leaf));

		ATNConfigSet recOut = new ATNConfigSet();
		busySwapSim.closure(src, recOut, true, true, new PredictionContextCache(), false);
		assertEquals("BFS and recursive must agree under busy-set substitution", bfsOut.getStates(), recOut.getStates());

		// Also exercise external standalone closeOne (!inClose) with intermediate != null and collectPredicates=true with intermediate != null
		ATNConfigSet extOut = new ATNConfigSet();
		ATNConfigSet extInter = new ATNConfigSet();
		busySwapSim.closure(src.get(0), extOut, extInter, new HashSet<ATNConfig>(), false, true, new PredictionContextCache(), 0, false);
		assertFalse(extInter.isEmpty());
		ATNConfigSet extPredOut = new ATNConfigSet();
		busySwapSim.closure(src.get(0), extPredOut, new ATNConfigSet(), new HashSet<ATNConfig>(), true, true, new PredictionContextCache(), 0, false);
		assertTrue(extPredOut.getStates().contains(r1Leaf));
	}

	@Test(timeout = 3000)
	public void testP0MidRuleMalformedRuleTransitionAndSyntheticTailCallNullabilityFailClosed() {
		// 1. Mid-rule malformed RuleTransition placed AFTER a non-epsilon token 'x' (never reached from ruleStarts[0]):
		//    r0Start --'x'--> rogue --Rule(target=rogue, ruleIndex=0, follow=follow)-->
		ATN midRogue = new ATN(ATNType.PARSER, 2);
		RuleStartState mStart = new RuleStartState(); mStart.ruleIndex = 0;
		RuleStopState mStop = new RuleStopState(); mStop.ruleIndex = 0; mStart.stopState = mStop;
		RuleStartState rogue = new RuleStartState(); rogue.ruleIndex = 0; rogue.stopState = mStop;
		BasicState follow = new BasicState(); follow.ruleIndex = 0;
		for (ATNState st : new ATNState[] { mStart, mStop, rogue, follow }) {
			midRogue.addState(st);
		}
		midRogue.ruleToStartState = new RuleStartState[] { mStart };
		midRogue.ruleToStopState = new RuleStopState[] { mStop };
		mStart.addTransition(new AtomTransition(rogue, 1));
		rogue.addTransition(new RuleTransition(rogue, 0, 0, follow));
		follow.addTransition(new AtomTransition(mStop, 2));
		for (ATNState st : midRogue.states) {
			st.freezeOptimizedTransitions();
		}
		midRogue.freezeStatesSnapshot();
		assertTrue("Malformed mid-rule RuleTransition behind a token must fail closed to hasZeroTokenRuleCycle=true",
			midRogue.getStaticSummary().hasZeroTokenRuleCycle);
		Parser midParser = newStubParser(midRogue, Collections.<Token>singletonList(new CommonToken(2, "b")));
		ATNConfigSet midSrc = new ATNConfigSet();
		midSrc.add(ATNConfig.create(rogue, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet midDst = new ATNConfigSet();
		midParser.getInterpreter().epsilonClosure().close(midSrc, midDst, false, true, new PredictionContextCache(), false);
		assertNotNull("Malformed mid-rule cycle must engage FreshReturnTracker and terminate cleanly",
			midParser.getInterpreter().epsilonClosure().returnTracker);

		// 2. Synthetic optimizedTailCall whose followState hits an atom (never reaches r1Stop):
		//    r0 -> r1 -> r0After -> r0; r1 --tail(r2, follow=r1Atom)-->; r2 : eps ;
		ATN tailNullAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState t0 = new RuleStartState(); t0.ruleIndex = 0;
		RuleStopState t0Stop = new RuleStopState(); t0Stop.ruleIndex = 0; t0.stopState = t0Stop;
		RuleStartState t1 = new RuleStartState(); t1.ruleIndex = 1;
		RuleStopState t1Stop = new RuleStopState(); t1Stop.ruleIndex = 1; t1.stopState = t1Stop;
		RuleStartState t2 = new RuleStartState(); t2.ruleIndex = 2;
		RuleStopState t2Stop = new RuleStopState(); t2Stop.ruleIndex = 2; t2.stopState = t2Stop;
		BasicState t0After = new BasicState(); t0After.ruleIndex = 0;
		BasicState t0Leaf = new BasicState(); t0Leaf.ruleIndex = 0;
		BasicState t1Atom = new BasicState(); t1Atom.ruleIndex = 1;
		for (ATNState st : new ATNState[] { t0, t0Stop, t1, t1Stop, t2, t2Stop, t0After, t0Leaf, t1Atom }) {
			tailNullAtn.addState(st);
		}
		tailNullAtn.ruleToStartState = new RuleStartState[] { t0, t1, t2 };
		tailNullAtn.ruleToStopState = new RuleStopState[] { t0Stop, t1Stop, t2Stop };
		t0.addTransition(new RuleTransition(t1, 1, 0, t0After));
		t0.addTransition(new EpsilonTransition(t0Stop));
		t0After.addTransition(new RuleTransition(t0, 0, 0, t0Leaf));
		t0Leaf.addTransition(new AtomTransition(t0Stop, 1));
		RuleTransition syntheticTail = new RuleTransition(t2, 2, 0, t1Atom);
		syntheticTail.optimizedTailCall = true;
		t1.addTransition(syntheticTail);
		t1Atom.addTransition(new AtomTransition(t1Stop, 2));
		t2.addTransition(new EpsilonTransition(t2Stop));
		for (ATNState st : tailNullAtn.states) {
			st.freezeOptimizedTransitions();
		}
		tailNullAtn.freezeStatesSnapshot();
		assertTrue("Synthetic optimizedTailCall to nullable callee must propagate optNull and detect cycle",
			tailNullAtn.getStaticSummary().hasZeroTokenRuleCycle);
		Parser tailParser = newStubParser(tailNullAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		tailParser.getInterpreter().optimize_tail_calls = true;
		tailParser.getInterpreter().tail_call_preserves_sll = false;
		ATNConfigSet tSrc = new ATNConfigSet();
		tSrc.add(ATNConfig.create(t0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet tDst = new ATNConfigSet();
		tailParser.getInterpreter().epsilonClosure().close(tSrc, tDst, false, true, new PredictionContextCache(), false);
		assertTrue("Must terminate and reach t0Leaf", tDst.getStates().contains(t0Leaf));

		// 3. Remaining StaticLL1Analyzer.hasUnsafeRuleTransition & scanRuleZeroToken branches:
		//    (a) target.ruleIndex >= nRules
		ATN oobCallee = new ATN(ATNType.PARSER, 2);
		RuleStartState oc0 = new RuleStartState(); oc0.ruleIndex = 0;
		RuleStopState oc0Stop = new RuleStopState(); oc0Stop.ruleIndex = 0; oc0.stopState = oc0Stop;
		RuleStartState ocBogus = new RuleStartState(); ocBogus.ruleIndex = 5;
		oobCallee.addState(oc0); oobCallee.addState(oc0Stop); oobCallee.addState(ocBogus);
		oobCallee.ruleToStartState = new RuleStartState[] { oc0 };
		oobCallee.ruleToStopState = new RuleStopState[] { oc0Stop };
		oc0.addTransition(new RuleTransition(ocBogus, 5, 0, oc0Stop));
		oobCallee.freezeStatesSnapshot();
		assertTrue(oobCallee.getStaticSummary().hasZeroTokenRuleCycle);

		//    (b) followState.stateNumber < 0 AND states[fsn] != follow
		ATN badFollowNeg = new ATN(ATNType.PARSER, 2);
		RuleStartState bf0 = new RuleStartState(); bf0.ruleIndex = 0;
		RuleStopState bf0Stop = new RuleStopState(); bf0Stop.ruleIndex = 0; bf0.stopState = bf0Stop;
		RuleStartState bf1 = new RuleStartState(); bf1.ruleIndex = 1;
		RuleStopState bf1Stop = new RuleStopState(); bf1Stop.ruleIndex = 1; bf1.stopState = bf1Stop;
		badFollowNeg.addState(bf0); badFollowNeg.addState(bf0Stop); badFollowNeg.addState(bf1); badFollowNeg.addState(bf1Stop);
		badFollowNeg.ruleToStartState = new RuleStartState[] { bf0, bf1 };
		badFollowNeg.ruleToStopState = new RuleStopState[] { bf0Stop, bf1Stop };
		BasicState negFollow = new BasicState(); negFollow.stateNumber = -1;
		bf0.addTransition(new RuleTransition(bf1, 1, 0, negFollow));
		bf1.addTransition(new AtomTransition(bf1Stop, 1));
		badFollowNeg.freezeStatesSnapshot();
		assertTrue(badFollowNeg.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState wrongSlotFollow = new BasicState(); wrongSlotFollow.stateNumber = 0; // states[0] == bf0 != wrongSlotFollow!
		bf0.setTransition(0, new RuleTransition(bf1, 1, 0, wrongSlotFollow));
		badFollowNeg.freezeStatesSnapshot();
		assertTrue(badFollowNeg.getStaticSummary().hasZeroTokenRuleCycle);

		//    (c) states[startNum] != start AND non-rule epsilon target null / negative / wrong-slot
		ATN wrongStart = new ATN(ATNType.PARSER, 2);
		RuleStartState ws0 = new RuleStartState(); ws0.ruleIndex = 0;
		RuleStopState ws0Stop = new RuleStopState(); ws0Stop.ruleIndex = 0; ws0.stopState = ws0Stop;
		wrongStart.addState(ws0Stop); // stateNumber 0
		ws0.stateNumber = 0; // collides with ws0Stop -> states[0] != ws0!
		wrongStart.ruleToStartState = new RuleStartState[] { ws0 };
		wrongStart.ruleToStopState = new RuleStopState[] { ws0Stop };
		wrongStart.freezeStatesSnapshot();
		assertTrue(wrongStart.getStaticSummary().hasZeroTokenRuleCycle);

		ATN badEps = new ATN(ATNType.PARSER, 2);
		RuleStartState be0 = new RuleStartState(); be0.ruleIndex = 0;
		RuleStopState be0Stop = new RuleStopState(); be0Stop.ruleIndex = 0; be0.stopState = be0Stop;
		badEps.addState(be0); badEps.addState(be0Stop);
		badEps.ruleToStartState = new RuleStartState[] { be0 };
		badEps.ruleToStopState = new RuleStopState[] { be0Stop };
		EpsilonTransition nullTgtEps = new EpsilonTransition(be0Stop);
		nullTgtEps.target = null;
		be0.addTransition(nullTgtEps);
		badEps.freezeStatesSnapshot();
		assertTrue("Null non-rule epsilon target must fail closed", badEps.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState negTgt = new BasicState(); negTgt.stateNumber = -1;
		be0.setTransition(0, new EpsilonTransition(negTgt));
		badEps.freezeStatesSnapshot();
		assertTrue(badEps.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState wrongSlotTgt = new BasicState(); wrongSlotTgt.stateNumber = 0; // states[0] == be0 != wrongSlotTgt!
		be0.setTransition(0, new EpsilonTransition(wrongSlotTgt));
		badEps.freezeStatesSnapshot();
		assertTrue(badEps.getStaticSummary().hasZeroTokenRuleCycle);

		//    (d) 3-pass optNull acyclic convergence (r0 -> r1 -> r0Stop, r1 -> r2 -> r1Stop, r2 nullable ONLY in optimizedTransitions)
		//        + pureLeaf rule r3 (skipped cleanly in scanRuleZeroToken)
		ATN multiPassAcyclic = new ATN(ATNType.PARSER, 2);
		RuleStartState mp0 = new RuleStartState(); mp0.ruleIndex = 0;
		RuleStopState mp0Stop = new RuleStopState(); mp0Stop.ruleIndex = 0; mp0.stopState = mp0Stop;
		RuleStartState mp1 = new RuleStartState(); mp1.ruleIndex = 1;
		RuleStopState mp1Stop = new RuleStopState(); mp1Stop.ruleIndex = 1; mp1.stopState = mp1Stop;
		RuleStartState mp2 = new RuleStartState(); mp2.ruleIndex = 2;
		RuleStopState mp2Stop = new RuleStopState(); mp2Stop.ruleIndex = 2; mp2.stopState = mp2Stop;
		RuleStartState mp3 = new RuleStartState(); mp3.ruleIndex = 3;
		RuleStopState mp3Stop = new RuleStopState(); mp3Stop.ruleIndex = 3; mp3.stopState = mp3Stop;
		for (ATNState st : new ATNState[] { mp0, mp0Stop, mp1, mp1Stop, mp2, mp2Stop, mp3, mp3Stop }) {
			multiPassAcyclic.addState(st);
		}
		multiPassAcyclic.ruleToStartState = new RuleStartState[] { mp0, mp1, mp2, mp3 };
		multiPassAcyclic.ruleToStopState = new RuleStopState[] { mp0Stop, mp1Stop, mp2Stop, mp3Stop };
		mp0.addTransition(new RuleTransition(mp1, 1, 0, mp0Stop));
		mp1.addTransition(new RuleTransition(mp2, 2, 0, mp1Stop));
		mp2.addTransition(new AtomTransition(mp2Stop, 1));
		mp2.addOptimizedTransition(new EpsilonTransition(mp2Stop)); // nullable only on optimizedTransitions!
		mp3.addTransition(new AtomTransition(mp3Stop, 2)); // pureLeaf rule!
		for (ATNState st : multiPassAcyclic.states) {
			st.freezeOptimizedTransitions();
		}
		assertTrue(mp3.pureLeaf);
		multiPassAcyclic.freezeStatesSnapshot();
		assertFalse("3-pass optNull convergence on acyclic ATN must still prove acyclic",
			multiPassAcyclic.getStaticSummary().hasZeroTokenRuleCycle);

		//    (e) ZeroTokenCallGraph capacity overflow helpers and edgeTag rollover
		assertEquals(OpenTableBase.MAX_CAPACITY,
			StaticLL1Analyzer.ZeroTokenCallGraph.initialEdgeCapacity(OpenTableBase.MAX_CAPACITY));
		assertEquals(-1, StaticLL1Analyzer.ZeroTokenCallGraph.nextEdgeCapacity(OpenTableBase.MAX_CAPACITY));
		StaticLL1Analyzer.ZeroTokenCallGraph g = new StaticLL1Analyzer.ZeroTokenCallGraph(2);
		g.edgeTagBase = -1;
		assertEquals(1, g.nextEdgeTag());
		assertEquals(1, g.edgeTagBase);
	}

	@Test(timeout = 3000)
	public void testP1AtnStateOptimizedTransitionInvalidationOrderAndSummaryEpochConsistency() {
		// Acyclic ATN: r0 -> r1 -> 'a'
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		for (ATNState st : new ATNState[] { r0, r0Stop, r1, r1Stop, r0Follow, r1Follow }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(r0Stop, 2));
		r1.addTransition(new AtomTransition(r1Stop, 1));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));
		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		ATNStaticSummary s1 = atn.getStaticSummary();
		assertNotNull(s1);
		assertFalse(s1.hasZeroTokenRuleCycle);

		// Calling bumpStructuralEpoch() causes ATN.getStaticSummary() to rebuild cleanly at the new epoch
		atn.bumpStructuralEpoch();
		ATNStaticSummary s2 = atn.getStaticSummary();
		assertNotNull(s2);
		assertEquals(atn.structuralEpoch(), s2.structuralEpoch);

		// Out-of-bounds setOptimizedTransition / removeOptimizedTransition must NOT bump epoch before throwing
		r1.addOptimizedTransition(new AtomTransition(r1Stop, 1));
		int epochAfterAddOpt = atn.structuralEpoch();
		try {
			r1.setOptimizedTransition(99, new AtomTransition(r1Stop, 1));
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Out-of-bounds setOptimizedTransition must not invalidate before throwing",
				epochAfterAddOpt, atn.structuralEpoch());
		}
		try {
			r1.removeOptimizedTransition(99);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Out-of-bounds removeOptimizedTransition must not invalidate before throwing",
				epochAfterAddOpt, atn.structuralEpoch());
		}

		// Mutate acyclic ATN into cyclic ATN via addOptimizedTransition(RuleTransition(r0)) after summary was cached
		assertNotNull(atn.getStaticSummary());
		assertFalse(atn.getStaticSummary().hasZeroTokenRuleCycle);
		r1.addOptimizedTransition(new RuleTransition(r0, 0, 0, r1Follow));
		assertNull("addOptimizedTransition must invalidate cached staticSummary", atn.staticSummary);
		assertTrue("Rebuilt summary must detect newly introduced zero-token cycle",
			atn.getStaticSummary().hasZeroTokenRuleCycle);
		Parser p = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure ec = p.getInterpreter().epsilonClosure();
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dst = new ATNConfigSet();
		ec.close(src, dst, false, true, new PredictionContextCache(), false);
		assertTrue(dst.getStates().contains(r1));
		assertNotNull("Cyclic mutation must engage FreshReturnTracker", ec.returnTracker);

		// setOptimizedTransition / removeOptimizedTransition removing the cycle flips back to acyclic
		r1.setOptimizedTransition(1, new AtomTransition(r1Stop, 2));
		r1.removeOptimizedTransition(1);
		assertFalse(atn.getStaticSummary().hasZeroTokenRuleCycle);
	}

	@Test(timeout = 3000)
	public void testP1RuleStopRuleTransitionBfsOuterContextDepthAndTreatEofAsEpsilonCycle() {
		// 1. Synthetic ATN with RuleTransition attached to RuleStopState:
		//    BFS (both direct and virtual) must preserve dipsIntoOuterContext == true, matching recursive closure!
		ATN stopRuleAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;
		for (ATNState st : new ATNState[] { r0, r0Stop, r1, r1Stop, r1Leaf }) {
			stopRuleAtn.addState(st);
		}
		stopRuleAtn.ruleToStartState = new RuleStartState[] { r0, r1 };
		stopRuleAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0.addTransition(new EpsilonTransition(r0Stop));
		r0Stop.addTransition(new RuleTransition(r1, 1, 0, r0Stop));
		r1.addTransition(new EpsilonTransition(r1Leaf));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 1));
		for (ATNState st : stopRuleAtn.states) {
			st.freezeOptimizedTransitions();
		}
		stopRuleAtn.freezeStatesSnapshot();

		Parser srParser = newStubParser(stopRuleAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ATNConfigSet srSrc = new ATNConfigSet();
		srSrc.add(ATNConfig.create(r0Stop, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet srRec = new ATNConfigSet();
		srParser.getInterpreter().epsilonClosure().close(srSrc, srRec, true, true, new PredictionContextCache(), false);
		ATNConfigSet srBfs = new ATNConfigSet();
		srParser.getInterpreter().epsilonClosure().close(srSrc, srBfs, false, true, new PredictionContextCache(), false);
		assertTrue(srRec.getDipsIntoOuterContext());
		assertTrue("Direct BFS RuleTransition on RuleStopState must preserve dipsIntoOuterContext",
			srBfs.getDipsIntoOuterContext());
		assertEquals(srRec.getStates(), srBfs.getStates());

		ParserATNSimulator srVirt = new ParserATNSimulator(srParser, stopRuleAtn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache,
												 boolean treatEofAsEpsilon) {
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		ATNConfigSet srVirtBfs = new ATNConfigSet();
		srVirt.closure(srSrc, srVirtBfs, false, true, new PredictionContextCache(), false);
		assertTrue("Virtual BFS RuleTransition on RuleStopState must preserve dipsIntoOuterContext",
			srVirtBfs.getDipsIntoOuterContext());
		assertEquals(srRec.getStates(), srVirtBfs.getStates());

		// 2. Acyclic ATN with an EOF-gated rule cycle:
		//    r0 : r1 'a' | EOF r0 'b' | 'a' ;
		//    r1 : EOF r0 'c' | 'b' ;
		//    Under !treatEofAsEpsilon: hasZeroTokenRuleCycle == false -> bypasses FreshReturnTracker.
		//    Under treatEofAsEpsilon == true: EOF becomes epsilon -> activates FreshReturnTracker & terminates!
		ATN eofCycleAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState e0 = new RuleStartState(); e0.ruleIndex = 0;
		RuleStopState e0Stop = new RuleStopState(); e0Stop.ruleIndex = 0; e0.stopState = e0Stop;
		RuleStartState e1 = new RuleStartState(); e1.ruleIndex = 1;
		RuleStopState e1Stop = new RuleStopState(); e1Stop.ruleIndex = 1; e1.stopState = e1Stop;
		BasicState e0AfterR1 = new BasicState(); e0AfterR1.ruleIndex = 0;
		BasicState e0AfterEof = new BasicState(); e0AfterEof.ruleIndex = 0;
		BasicState e0FollowSelf = new BasicState(); e0FollowSelf.ruleIndex = 0;
		BasicState e0Leaf = new BasicState(); e0Leaf.ruleIndex = 0;
		BasicState e1AfterEof = new BasicState(); e1AfterEof.ruleIndex = 1;
		BasicState e1FollowR0 = new BasicState(); e1FollowR0.ruleIndex = 1;
		BasicState e1Leaf = new BasicState(); e1Leaf.ruleIndex = 1;
		for (ATNState st : new ATNState[] {
			e0, e0Stop, e1, e1Stop, e0AfterR1, e0AfterEof, e0FollowSelf, e0Leaf, e1AfterEof, e1FollowR0, e1Leaf
		}) {
			eofCycleAtn.addState(st);
		}
		eofCycleAtn.ruleToStartState = new RuleStartState[] { e0, e1 };
		eofCycleAtn.ruleToStopState = new RuleStopState[] { e0Stop, e1Stop };
		e0.addTransition(new RuleTransition(e1, 1, 0, e0AfterR1));
		e0.addTransition(new AtomTransition(e0AfterEof, Token.EOF));
		e0.addTransition(new EpsilonTransition(e0Leaf));
		e0AfterR1.addTransition(new AtomTransition(e0Stop, 1));
		e0AfterEof.addTransition(new RuleTransition(e0, 0, 0, e0FollowSelf));
		e0FollowSelf.addTransition(new AtomTransition(e0Stop, 2));
		e0Leaf.addTransition(new AtomTransition(e0Stop, 1));
		e1.addTransition(new AtomTransition(e1AfterEof, Token.EOF));
		e1.addTransition(new EpsilonTransition(e1Leaf));
		e1AfterEof.addTransition(new RuleTransition(e0, 0, 0, e1FollowR0));
		e1FollowR0.addTransition(new AtomTransition(e1Stop, 3));
		e1Leaf.addTransition(new AtomTransition(e1Stop, 2));
		for (ATNState st : eofCycleAtn.states) {
			st.freezeOptimizedTransitions();
		}
		eofCycleAtn.freezeStatesSnapshot();
		assertFalse("EOF atom transitions are non-epsilon, so !treatEofAsEpsilon ATN is statically acyclic",
			eofCycleAtn.getStaticSummary().hasZeroTokenRuleCycle);

		Parser eofParser = newStubParser(eofCycleAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure eofEc = new EpsilonClosure(eofParser.getInterpreter());
		ATNConfigSet eofSrc = new ATNConfigSet();
		eofSrc.add(ATNConfig.create(e0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet noEofOut = new ATNConfigSet();
		eofEc.close(eofSrc, noEofOut, false, true, new PredictionContextCache(), false);
		assertNull("Acyclic !treatEofAsEpsilon closure must bypass FreshReturnTracker completely", eofEc.returnTracker);
		assertTrue(noEofOut.getStates().contains(e0Leaf));
		assertTrue(noEofOut.getStates().contains(e1Leaf));

		ATNConfigSet eofBfsOut = new ATNConfigSet();
		eofEc.close(eofSrc, eofBfsOut, false, true, new PredictionContextCache(), true);
		assertNotNull("treatEofAsEpsilon=true must activate FreshReturnTracker and terminate cleanly", eofEc.returnTracker);
		ATNConfigSet eofRecOut = new ATNConfigSet();
		eofEc.close(eofSrc, eofRecOut, true, true, new PredictionContextCache(), true);
		assertEquals("BFS and recursive treatEofAsEpsilon closures must discover identical states",
			eofRecOut.getStates(), eofBfsOut.getStates());
	}

	@Test
	public void testFreshReturnTrackerPopUnionMultiBranchResizeMemoValGrowthOverflowAndPushDedup() {
		// 1. popUnion merging >= 2 distinct non-empty matching branches right at the 32 -> 64 arena resize boundary!
		FreshReturnTracker t = new FreshReturnTracker();
		int pA = t.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int pB = t.push(FreshReturnTracker.EMPTY_FRESH, 20);
		int b1 = t.push(pA, 50);
		int b2 = t.push(pB, 50);
		int merged = t.union(b1, b2);
		// Pad arena to nodeCount == 32 (exact INITIAL_NODE_CAP boundary) so union() inside popUnion triggers 32 -> 64 growth!
		while (t.nodeCount < FreshReturnTracker.INITIAL_NODE_CAP) {
			t.push(FreshReturnTracker.EMPTY_FRESH, 1000 + t.nodeCount);
		}
		assertEquals(32, t.nodeRs.length);
		int popped = t.pop(merged, 50);
		assertEquals("popUnion merging 2 non-empty branches must grow arena cleanly from 32 to 64",
			64, t.nodeRs.length);
		assertTrue("Popped UNION must preserve branch pA (10)", t.hasTwoFresh(t.push(popped, 10), 10));
		assertTrue("Popped UNION must preserve branch pB (20)", t.hasTwoFresh(t.push(popped, 20), 20));
		assertFalse("Popped UNION must not invent absent returnState 30", t.hasTwoFresh(t.push(popped, 30), 30));

		// 2. memoVal != null && memoVal.length < minLen sequence:
		//    (a) hasTwoFreshDag at cap 32 -> allocates memoStamp[32] & memoVal[32]
		//    (b) grow arena to 64
		//    (c) popUnion (needVals=false) -> grows memoStamp to 64 while leaving memoVal at 32!
		//    (d) hasTwoFreshDag (needVals=true) -> must reallocate memoVal from 32 to 64 without AIOOBE!
		FreshReturnTracker mv = new FreshReturnTracker();
		int mvU = mv.union(mv.push(FreshReturnTracker.EMPTY_FRESH, 1), mv.push(FreshReturnTracker.EMPTY_FRESH, 2));
		assertFalse(mv.hasTwoFresh(mvU, 99));
		assertEquals(32, mv.memoStamp.length);
		assertEquals(32, mv.memoVal.length);
		for (int i = 0; i < 16; i++) {
			mvU = mv.union(mvU, mv.push(FreshReturnTracker.EMPTY_FRESH, 100 + i));
		}
		assertEquals(64, mv.nodeRs.length);
		mv.pop(mvU, 1); // needVals=false: grows memoStamp to 64, leaves memoVal at 32!
		assertEquals(64, mv.memoStamp.length);
		assertEquals(32, mv.memoVal.length);
		assertFalse("hasTwoFreshDag must resize stale memoVal to match memoStamp", mv.hasTwoFresh(mvU, 99));
		assertEquals(64, mv.memoVal.length);

		// 3. ensureStack initial needed > 32 & overflow OOM + nextArenaCapacity OOM
		FreshReturnTracker freshStack = new FreshReturnTracker();
		int[] big = freshStack.ensureStack(50);
		assertEquals("Initial ensureStack(50) must allocate >= 50 (64), never undersized 32", 64, big.length);
		try {
			freshStack.ensureStack(-1);
			fail("Expected OutOfMemoryError for negative needed");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("work stack"));
		}
		try {
			freshStack.ensureStack(OpenTableBase.MAX_CAPACITY + 1);
			fail("Expected OutOfMemoryError for needed > MAX_CAPACITY");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("work stack"));
		}
		try {
			FreshReturnTracker.nextArenaCapacity(1 << 30);
			fail("Expected OutOfMemoryError on arena capacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}

		// 4. clearAndTrim drops oversized workStack (> 1024) while retaining small nodeRs (<= 1024)
		FreshReturnTracker wsTrim = new FreshReturnTracker();
		wsTrim.push(FreshReturnTracker.EMPTY_FRESH, 1);
		wsTrim.ensureStack(2048);
		assertEquals(32, wsTrim.nodeRs.length);
		assertEquals(2048, wsTrim.workStack.length);
		wsTrim.clearAndTrim();
		assertNotNull("Small nodeRs (32) must be retained", wsTrim.nodeRs);
		assertNull("Oversized workStack (2048 > 1024) must be dropped", wsTrim.workStack);

		// 5. Single-probe putOrMergePush pre-push structural dedup (0 extra arena nodes on duplicate wave pushes!)
		FreshReturnTracker dedup = new FreshReturnTracker();
		BasicState st = new BasicState(); st.stateNumber = 1;
		ATNConfig slot = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL);
		assertFalse(dedup.alreadyContainsPush(FreshReturnTracker.EMPTY_FRESH, 0, 10));
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		int countAfterFirst = dedup.nodeCount;
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		assertEquals("Duplicate PUSH(0, 10) on same slot must allocate 0 arena nodes", countAfterFirst, dedup.nodeCount);
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 20, false, true);
		int countAfterSecond = dedup.nodeCount;
		// Now slot holds UNION(PUSH(0,10), PUSH(0,20)): both left & right duplicate pushes allocate 0 arena nodes!
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 20, false, true);
		assertEquals("1-level UNION left/right PUSH dedup must allocate 0 arena nodes", countAfterSecond, dedup.nodeCount);
		// Tail push merging with existing handle
		int p30 = dedup.push(FreshReturnTracker.EMPTY_FRESH, 30);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		assertTrue(dedup.hasTwoFresh(dedup.push(dedup.getCurrentWaveFresh(slot, true), 30), 30));

		// 6. StampedConfigTable deterministic collision + multi-wave sparse-to-dense GC hygiene
		FreshReturnTracker.StampedConfigTable tbl = new FreshReturnTracker.StampedConfigTable();
		ATNConfig kA = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL);
		int targetBucket = OpenTableBase.mix32(System.identityHashCode(kA)) & 31;
		ATNConfig kB = null;
		for (int i = 0; i < 4096; i++) {
			ATNConfig cand = ATNConfig.create(st, 2 + i, PredictionContext.EMPTY_LOCAL);
			if ((OpenTableBase.mix32(System.identityHashCode(cand)) & 31) == targetBucket) {
				kB = cand;
				break;
			}
		}
		assertNotNull("Must find colliding identity hash bucket mod 32", kB);
		tbl.put(kA, 111);
		tbl.put(kB, 222);
		assertEquals(111, tbl.get(kA));
		assertEquals(222, tbl.get(kB));
		tbl.put(kB, 223); // overwrite at linear-probed slot
		assertEquals(223, tbl.get(kB));
		assertEquals(FreshReturnTracker.StampedConfigTable.NOT_FOUND,
			tbl.get(ATNConfig.create(st, 99999, PredictionContext.EMPTY_LOCAL)));
		// Grow to 64 slots, clear to arm sparse tracking, then span waves crossing usedCount -> -1
		for (int i = 0; i < 20; i++) {
			tbl.put(ATNConfig.create(st, 100 + i, PredictionContext.EMPTY_LOCAL), i);
		}
		tbl.clearAndTrim();
		assertEquals(64, tbl.keys.length);
		assertEquals(0, tbl.usedCount);
		for (int wave = 0; wave < 5; wave++) {
			for (int i = 0; i < 15; i++) {
				tbl.put(ATNConfig.create(st, 500 + wave * 20 + i, PredictionContext.EMPTY_LOCAL), i);
			}
			tbl.advanceStamp();
		}
		tbl.clearAndTrim();
		for (int i = 0; i < tbl.keys.length; i++) {
			assertNull("Multi-wave clearAndTrim must null every key slot[" + i + "]", tbl.keys[i]);
		}

		// 7. EpsilonClosure.shrinkActivePushReturns trims > 1024 activePushReturns on close() and unbind()
		ATN tinyAtn = new ATN(ATNType.PARSER, 1);
		BasicState leaf = new BasicState(); leaf.ruleIndex = 0;
		tinyAtn.addState(leaf);
		Parser tinyParser = newStubParser(tinyAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure shrinkEc = new EpsilonClosure(tinyParser.getInterpreter());
		for (int i = 0; i < 1050; i++) {
			shrinkEc.pushActiveReturn(i);
		}
		assertTrue(shrinkEc.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		shrinkEc.inClose = true;
		shrinkEc.unbind();
		assertFalse("unbindDirty must shrink oversized activePushReturns", shrinkEc.isOversized(64));
		// Also verify null-safe popFresh & isFreshBfsReturnCycle when returnTracker == null
		shrinkEc.rebind(tinyParser.getInterpreter());
		assertEquals(FreshReturnTracker.EMPTY_FRESH, shrinkEc.popFresh(1, 10));
		shrinkEc.curTrackReturnCycles = true;
		shrinkEc.curFreshId = 1;
		shrinkEc.visited.anyRepeatedReturnState = true;
		assertFalse(shrinkEc.isFreshBfsReturnCycle(10));
	}

	@Test(timeout = 5000)
	public void testDeepNestingLinearScalingDirectAndProfilingSimulator() {
		// End-to-end GROOVY-12898 deep-nesting regression:
		// Build nested call grammar: expr : ID '(' expr ')' | INT ;
		// Token types: 1 = ID ('a'), 2 = '(', 3 = ')', 4 = INT ('1')
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState alt1Id = new BasicState(); alt1Id.ruleIndex = 0;
		BasicState alt1Lp = new BasicState(); alt1Lp.ruleIndex = 0;
		BasicState alt1Call = new BasicState(); alt1Call.ruleIndex = 0;
		BasicState alt1Rp = new BasicState(); alt1Rp.ruleIndex = 0;
		BasicState alt2Int = new BasicState(); alt2Int.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, alt1Id, alt1Lp, alt1Call, alt1Rp, alt2Int }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1Id));
		dec.addTransition(new EpsilonTransition(alt2Int));
		alt1Id.addTransition(new AtomTransition(alt1Lp, 1));
		alt1Lp.addTransition(new AtomTransition(alt1Call, 2));
		alt1Call.addTransition(new RuleTransition(start, 0, 0, alt1Rp));
		alt1Rp.addTransition(new AtomTransition(end, 3));
		alt2Int.addTransition(new AtomTransition(end, 4));
		end.addTransition(new EpsilonTransition(stop));
		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		assertFalse("expr : ID '(' expr ')' | INT is statically acyclic",
			atn.getStaticSummary().hasZeroTokenRuleCycle);

		// Build deep outer ParserRuleContext chain of depth 600 + tokens for a(a(...1...))
		final int depth = 600;
		List<Token> tokens = new java.util.ArrayList<Token>(depth * 3 + 1);
		ParserRuleContext ctx = ParserRuleContext.emptyContext();
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(1, "a"));
			tokens.add(new CommonToken(2, "("));
			ctx = new ParserRuleContext(ctx, alt1Rp.stateNumber);
		}
		tokens.add(new CommonToken(4, "1"));
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(3, ")"));
		}

		// 1. Direct base simulator with LL full context at depth 600 (bypasses FreshReturnTracker)
		Parser pDirect = newStubParser(atn, tokens);
		pDirect.getInputStream().LA(1);
		ParserATNSimulator directSim = pDirect.getInterpreter();
		directSim.setPredictionMode(PredictionMode.LL);
		int directAlt = directSim.adaptivePredict(pDirect.getInputStream(), 0, ctx);
		assertEquals(1, directAlt);
		assertNull("Acyclic direct adaptivePredict must not allocate FreshReturnTracker",
			directSim.epsilonClosure().returnTracker);

		// 2. ProfilingATNSimulator (virtual subclass -> Layer 2 FreshReturnTracker active) at depth 600
		atn.clearDFA();
		Parser pProf = newStubParser(atn, tokens);
		pProf.getInputStream().LA(1);
		ProfilingATNSimulator profSim = new ProfilingATNSimulator(pProf);
		profSim.setPredictionMode(PredictionMode.LL);
		int profAlt = profSim.adaptivePredict(pProf.getInputStream(), 0, ctx);
		assertEquals("ProfilingATNSimulator must match direct prediction at depth 600", directAlt, profAlt);
		FreshReturnTracker profTracker = profSim.epsilonClosure().returnTracker;
		assertTrue("ProfilingATNSimulator FreshReturnTracker arena must stay O(wave), never O(depth)",
			profTracker == null || profTracker.nodeRs == null || profTracker.nodeRs.length <= 64);
	}

	@Test
	public void testRemainingBranchClosureForFreshReturnTrackerAndColdOps() {
		// 1. FreshReturnTracker unallocated guards (nodeRs == null with id > 0),
		//    alreadyContainsPush parent-mismatch & right-child branches, and putOrMergePush tail idempotency.
		FreshReturnTracker unalloc = new FreshReturnTracker();
		assertFalse(unalloc.alreadyContainsPush(1, 0, 10));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, unalloc.pop(1, 10));
		assertFalse(unalloc.hasTwoFresh(1, 10));

		FreshReturnTracker ft = new FreshReturnTracker();
		int p1 = ft.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int p2 = ft.push(p1, 20);
		int p3 = ft.push(FreshReturnTracker.EMPTY_FRESH, 20);
		assertFalse(ft.alreadyContainsPush(p2, FreshReturnTracker.EMPTY_FRESH, 20)); // same rs, different parent
		int u = ft.union(p2, p3);
		assertTrue(ft.alreadyContainsPush(u, FreshReturnTracker.EMPTY_FRESH, 20));  // left parent mismatch, right matches
		assertFalse(ft.alreadyContainsPush(u, p2, 20));                            // right same rs, different parent
		assertFalse(ft.alreadyContainsPush(u, FreshReturnTracker.EMPTY_FRESH, 99)); // neither child matches rs

		BasicState dummyState = new BasicState();
		dummyState.stateNumber = 1;
		ATNConfig dummyCfg = ATNConfig.create(dummyState, 1, PredictionContext.EMPTY_LOCAL);
		ft.recordNextWavePush(dummyCfg, p1, 99, true, true);
		ft.recordNextWavePush(dummyCfg, p1, 99, true, true); // isTail && existing == parentFresh (no-op)
		assertEquals(p1, ft.getCurrentWaveFresh(dummyCfg, true));

		// 2. EpsilonClosure.java:517 — direct RuleStopState return with depth < 0 and epsHops >= 16 hitting visited duplicate
		ATN epsAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r0Leaf = new BasicState(); r0Leaf.ruleIndex = 0;
		epsAtn.addState(r0Start);
		epsAtn.addState(r0Stop);
		epsAtn.addState(r0Follow);
		epsAtn.addState(r0Leaf);
		BasicState[] chain = new BasicState[17];
		for (int i = 0; i < chain.length; i++) {
			chain[i] = new BasicState();
			chain[i].ruleIndex = 0;
			epsAtn.addState(chain[i]);
		}
		BasicState branchA = new BasicState(); branchA.ruleIndex = 0; epsAtn.addState(branchA);
		BasicState branchB = new BasicState(); branchB.ruleIndex = 0; epsAtn.addState(branchB);
		epsAtn.ruleToStartState = new RuleStartState[] { r0Start };
		epsAtn.ruleToStopState = new RuleStopState[] { r0Stop };
		r0Start.addTransition(new EpsilonTransition(chain[0]));
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].addTransition(new EpsilonTransition(chain[i + 1]));
		}
		chain[chain.length - 1].addTransition(new EpsilonTransition(branchA));
		chain[chain.length - 1].addTransition(new EpsilonTransition(branchB));
		branchA.addTransition(new EpsilonTransition(r0Stop));
		branchB.addTransition(new EpsilonTransition(r0Stop));
		r0Follow.addTransition(new AtomTransition(r0Leaf, 1));
		for (ATNState st : epsAtn.states) {
			st.freezeOptimizedTransitions();
		}
		epsAtn.freezeStatesSnapshot();
		epsAtn.clearDFA();
		Parser epsParser = newStubParser(epsAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		PredictionContext retCtx = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, r0Follow.stateNumber);
		ATNConfigSet epsIn = new ATNConfigSet();
		epsIn.add(ATNConfig.create(chain[0], 1, retCtx));
		ATNConfigSet epsOut = new ATNConfigSet();
		epsParser.getInterpreter().epsilonClosure().close(epsIn, epsOut, true, false, new PredictionContextCache(), false);
		assertEquals(1, epsOut.size());

		// Also cover isFreshBfsReturnCycleSlow when curTrackReturnCycles == false
		EpsilonClosure ecFlag = epsParser.getInterpreter().epsilonClosure();
		ecFlag.curTrackReturnCycles = false;
		ecFlag.curFreshId = 1;
		ecFlag.visited.anyRepeatedReturnState = true;
		assertFalse(ecFlag.isFreshBfsReturnCycle(10));
		ecFlag.curFreshId = 0;
		ecFlag.visited.anyRepeatedReturnState = false;

		// 3. Acyclic parser ATN with RuleStopState -> RuleTransition to non-nullable callee:
		//    covers walkRuleStopTransitionSlow (!curTrackReturnCycles), closeOne nestedSameSession matrix,
		//    and walkVirtual (!curTrackReturnCycles during unrelated nested closeOne while inClose == true).
		ATN acycAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState a0Start = new RuleStartState(); a0Start.ruleIndex = 0;
		RuleStopState a0Stop = new RuleStopState(); a0Stop.ruleIndex = 0; a0Start.stopState = a0Stop;
		BasicState a0Follow = new BasicState(); a0Follow.ruleIndex = 0;
		BasicState a0After = new BasicState(); a0After.ruleIndex = 0;
		RuleStartState a1Start = new RuleStartState(); a1Start.ruleIndex = 1;
		RuleStopState a1Stop = new RuleStopState(); a1Stop.ruleIndex = 1; a1Start.stopState = a1Stop;
		BasicState a1Leaf = new BasicState(); a1Leaf.ruleIndex = 1;
		for (ATNState st : new ATNState[] { a0Start, a0Stop, a0Follow, a0After, a1Start, a1Stop, a1Leaf }) {
			acycAtn.addState(st);
		}
		acycAtn.ruleToStartState = new RuleStartState[] { a0Start, a1Start };
		acycAtn.ruleToStopState = new RuleStopState[] { a0Stop, a1Stop };
		a0Start.addTransition(new AtomTransition(a0Stop, 1));
		a0Stop.addTransition(new RuleTransition(a1Start, 1, 0, a0Follow));
		a0Follow.addTransition(new AtomTransition(a0After, 2));
		a1Start.addTransition(new AtomTransition(a1Leaf, 1));
		a1Leaf.addTransition(new EpsilonTransition(a1Stop));
		for (ATNState st : acycAtn.states) {
			st.freezeOptimizedTransitions();
		}
		acycAtn.freezeStatesSnapshot();
		acycAtn.clearDFA();
		assertTrue("RuleStopState with outgoing RuleTransition must fail closed (hasZeroTokenRuleCycle=true)",
			acycAtn.getStaticSummary().hasZeroTokenRuleCycle);

		Parser acycParser = newStubParser(acycAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ATNConfigSet stopIn = new ATNConfigSet();
		stopIn.add(ATNConfig.create(a0Stop, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet stopOut = new ATNConfigSet();
		acycParser.getInterpreter().epsilonClosure().close(stopIn, stopOut, false, true, new PredictionContextCache(), false);
		assertFalse(stopOut.isEmpty());

		// Direct simulator unrelated nested closeOne while inClose == true hits walkRuleStopTransitionSlow (!curTrackReturnCycles)
		EpsilonClosure directEc = acycParser.getInterpreter().epsilonClosure();
		directEc.inClose = true;
		try {
			ATNConfigSet directOut = new ATNConfigSet();
			ATNConfigSet directInter = new ATNConfigSet();
			EpsilonClosureColdOps.closeOne(
				directEc, ATNConfig.create(a0Stop, 1, PredictionContext.EMPTY_LOCAL),
				directOut, directInter, new HashSet<ATNConfig>(), false, true,
				new PredictionContextCache(), 0, false);
			assertFalse(directInter.isEmpty());
		}
		finally {
			directEc.inClose = false;
		}

		// Virtual subclass triggering unrelated nested closeOne while inClose == true (walkVirtual !curTrackReturnCycles)
		// plus all remaining nestedSameSession combinations in closeOne!
		final int[] reenterMode = { 0 };
		ParserATNSimulator nestedSim = new ParserATNSimulator(acycParser, acycAtn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache, boolean treatEofAsEpsilon) {
				if (reenterMode[0] == 1) {
					reenterMode[0] = 0;
					// Unrelated nested closeOne (different configs, while inClose == true) -> walkVirtual with curTrackReturnCycles == false
					ATNConfigSet otherOut = new ATNConfigSet();
					ATNConfigSet otherInter = new ATNConfigSet();
					EpsilonClosureColdOps.closeOne(
						epsilonClosure(), ATNConfig.create(a0Stop, 1, PredictionContext.EMPTY_LOCAL),
						otherOut, otherInter, new HashSet<ATNConfig>(), false, true,
						new PredictionContextCache(), 0, false);
					assertFalse(otherInter.isEmpty());
				}
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		reenterMode[0] = 1;
		ATNConfigSet virtOut = new ATNConfigSet();
		nestedSim.epsilonClosure().close(stopIn, virtOut, false, true, new PredictionContextCache(), false);
		assertFalse(virtOut.isEmpty());

		// Direct closeOne nestedSameSession matrix:
		// (a) prevConfigs == configs, prevIntermediate != intermediate, prevBusy == closureBusy (TRUE)
		// (b) prevConfigs == configs, prevIntermediate != intermediate, prevBusy != closureBusy (FALSE)
		final ATNConfigSet sharedOut = new ATNConfigSet();
		final Set<ATNConfig> sharedBusy = new HashSet<ATNConfig>();
		final int[] matrixStep = { 0 };
		ParserATNSimulator matrixSim = new ParserATNSimulator(acycParser, acycAtn) {
			@Override
			protected ATNConfig getEpsilonTarget(ATNConfig config, Transition t, boolean collectPredicates,
												 boolean inContext, PredictionContextCache contextCache, boolean treatEofAsEpsilon) {
				if (matrixStep[0] == 1) {
					matrixStep[0] = 2;
					// Same configs, different intermediate, SAME busy -> nestedSameSession == true
					EpsilonClosureColdOps.closeOne(
						epsilonClosure(), ATNConfig.create(a1Start, 1, PredictionContext.EMPTY_LOCAL),
						sharedOut, new ATNConfigSet(), sharedBusy, false, true,
						new PredictionContextCache(), 0, false);
					// Same configs, different intermediate, DIFFERENT busy -> nestedSameSession == false
					EpsilonClosureColdOps.closeOne(
						epsilonClosure(), ATNConfig.create(a1Start, 1, PredictionContext.EMPTY_LOCAL),
						sharedOut, new ATNConfigSet(), new HashSet<ATNConfig>(), false, true,
						new PredictionContextCache(), 0, false);
				}
				return super.getEpsilonTarget(config, t, collectPredicates, inContext, contextCache, treatEofAsEpsilon);
			}
		};
		matrixStep[0] = 1;
		EpsilonClosureColdOps.closeOne(
			matrixSim.epsilonClosure(), ATNConfig.create(a0Stop, 1, PredictionContext.EMPTY_LOCAL),
			sharedOut, new ATNConfigSet(), sharedBusy, false, true,
			new PredictionContextCache(), 0, false);
		assertFalse(sharedOut.isEmpty());

		// 4. ATN.getStaticSummary() when ruleToStartState == null (buildSummary returns null -> line 321)
		ATN emptyParserAtn = new ATN(ATNType.PARSER, 1);
		assertNull(emptyParserAtn.getStaticSummary());
	}
}
