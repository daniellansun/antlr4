/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.analysis.LeftRecursionDetector;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted tests for Wave B tool optimizations:
 * {@link OrderedHashMap} single-lookup overwrite/putIfAbsent/remove/putAll/clear,
 * {@link LeftRecursionDetector} generation-stamped & fallback paths, and
 * {@link org.antlr.v4.automata.ATNOptimizer} multi-interval collision checks.
 */
public class TestWaveABCollectionsTool {

	@Test
	public void testOrderedHashMapOverwritePutIfAbsentAndMissingRemove() {
		OrderedHashMap<String, Integer> map = new OrderedHashMap<String, Integer>() {
			private static final long serialVersionUID = 1L;
		};
		assertNull(map.put("a", 1));
		assertNull(map.put("b", 2));
		// Overwriting existing key must NOT duplicate it in elements
		assertEquals(Integer.valueOf(1), map.put("a", 10));
		assertEquals(2, map.size());
		assertEquals("a", map.getKey(0));
		assertEquals("b", map.getKey(1));
		assertEquals(Integer.valueOf(10), map.getElement(0));

		// putIfAbsent: absent adds to elements; present leaves elements unchanged
		assertNull(map.putIfAbsent("c", 3));
		assertEquals(Integer.valueOf(3), map.putIfAbsent("c", 30));
		assertEquals(3, map.size());
		assertEquals("c", map.getKey(2));
		// putIfAbsent when existing key maps to null updates value without duplicating elements
		map.put("n", null);
		assertNull(map.putIfAbsent("n", 99));
		assertEquals(Integer.valueOf(99), map.get("n"));
		assertEquals(4, map.size());
		assertEquals("n", map.getKey(3));

		// remove missing key is a no-op; remove present key updates elements
		assertNull(map.remove("missing"));
		assertEquals(4, map.size());
		assertEquals(Integer.valueOf(2), map.remove("b"));
		assertEquals(3, map.size());
		assertEquals("a", map.getKey(0));
		assertEquals("c", map.getKey(1));
		assertEquals("n", map.getKey(2));

		// putAll with overlapping and new keys keeps elements synchronized without duplicates
		Map<String, Integer> extra = new LinkedHashMap<String, Integer>();
		extra.put("a", 100);
		extra.put("d", 4);
		map.putAll(extra);
		assertEquals(4, map.size());
		assertEquals(Integer.valueOf(100), map.getElement(0));
		assertEquals("d", map.getKey(3));
		assertEquals(Integer.valueOf(4), map.getElement(3));

		// clear empties both map and elements
		map.clear();
		assertEquals(0, map.size());
		assertTrue(map.isEmpty());
		assertTrue(map.values().isEmpty());
	}

	@Test
	public void testLeftRecursionDetectorSubclassAndDetachedFallbacks() throws Exception {
		Grammar g = new Grammar(
			"grammar LR;\n"
			+ "a : b | 'x' ;\n"
			+ "b : c 'y' ;\n"
			+ "c : a | ;\n");
		ATN atn = g.atn;

		// Subclass takes legacy check() path
		LeftRecursionDetector sub = new LeftRecursionDetector(g, atn) {
			@Override
			public boolean check(Rule enclosingRule, ATNState s, Set<ATNState> visitedStates) {
				return super.check(enclosingRule, s, visitedStates);
			}
		};
		sub.check();
		assertFalseEmpty(sub.listOfRecursiveCycles);

		// Normal stamped detector detects identical indirect left-recursion cycle
		LeftRecursionDetector stamped = new LeftRecursionDetector(g, atn);
		stamped.check();
		assertFalseEmpty(stamped.listOfRecursiveCycles);

		// Detached / out-of-range ruleIndex & stateNumber trigger safe fallback without throwing
		ATN synthetic = new ATN(atn.grammarType, atn.maxTokenType);
		RuleStartState fakeStart = new RuleStartState();
		fakeStart.stateNumber = 0;
		fakeStart.ruleIndex = 0;
		BasicState detached = new BasicState();
		detached.stateNumber = 999; // >= states.size()
		detached.ruleIndex = 0;
		synthetic.addState(fakeStart);
		fakeStart.addTransition(new RuleTransition(fakeStart, 0, 0, detached));
		synthetic.ruleToStartState = new RuleStartState[] { fakeStart };
		LeftRecursionDetector fallbackDet = new LeftRecursionDetector(g, synthetic);
		fallbackDet.check();
		assertFalseEmpty(fallbackDet.listOfRecursiveCycles);
	}

	private static void assertFalseEmpty(java.util.List<Set<Rule>> cycles) {
		assertTrue("Expected at least one left-recursion cycle", !cycles.isEmpty());
	}

	@Test
	public void testAtnOptimizerMultiIntervalAndEnclosingIntervalCollisions() throws Exception {
		// Single lexer rule with sequential set alternatives:
		// 1) 16 disjoint small intervals building matchSet (triggers galloping advanceIntervalIndex)
		// 2) Enclosing interval [a-z] followed by multi-interval overlap [c-d|h-j|\u013c-\u013d] (stationary mi)
		// 3) Single-interval collision 'e' (sSize == 1) and disjoint past-end set (mi >= mSize break)
		StringBuilder alt1 = new StringBuilder();
		for (int i = 0; i < 16; i++) {
			if (i > 0) alt1.append(" | ");
			char c = (char) (0x0100 + i * 4);
			alt1.append(String.format("'\\u%04x'..'\\u%04x'", (int) c, c + 1));
		}
		String grammar =
			"lexer grammar Overlap;\n"
			+ "R1 : 'a'..'z'\n"
			+ "   | " + alt1 + "\n"
			+ "   | ('c'..'d' | 'h'..'j' | '\\u013c'..'\\u013d')\n"
			+ "   | 'e'\n"
			+ "   | ('\\u0300'..'\\u0302' | '\\u0310'..'\\u0312')\n"
			+ "   ;\n";
		LexerGrammar lg = new LexerGrammar(grammar);
		final List<String> collisionChars = new ArrayList<String>();
		org.antlr.v4.tool.ANTLRToolListener capture = new org.antlr.v4.tool.ANTLRToolListener() {
			@Override public void info(String msg) {}
			@Override public void error(org.antlr.v4.tool.ANTLRMessage msg) {}
			@Override public void warning(org.antlr.v4.tool.ANTLRMessage msg) {
				if (msg.getErrorType() == org.antlr.v4.tool.ErrorType.CHARACTERS_COLLISION_IN_SET) {
					collisionChars.add(String.valueOf(msg.getArgs()[0]));
				}
			}
		};
		lg.tool.addListener(capture);
		ATN atn = new org.antlr.v4.automata.LexerATNFactory(lg).createATN();
		org.antlr.v4.automata.ATNOptimizer.optimize(lg, atn);
		assertTrue(atn.states.size() > 0);
		assertEquals("Expected exact collision diagnostics for 'c', 'h', '\\u013C', 'e' (and 0 for disjoint set)",
			4, collisionChars.size());
		assertEquals("'c'", collisionChars.get(0));
		assertEquals("'h'", collisionChars.get(1));
		assertEquals("'\\u013C'", collisionChars.get(2));
		assertEquals("'e'", collisionChars.get(3));
	}
}
