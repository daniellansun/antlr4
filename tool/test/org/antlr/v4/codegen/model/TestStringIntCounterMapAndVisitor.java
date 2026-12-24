/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.MutableInt;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests for {@link StringIntCounterMap} and
 * {@link ElementFrequenciesVisitor} pooled stack growth and protected static
 * {@link FrequencySet} combiners.
 */
public class TestStringIntCounterMapAndVisitor {

	@Test
	public void testStringIntCounterMapOperationsNullKeyRehashAndClipping() {
		StringIntCounterMap map = new StringIntCounterMap();
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertEquals(0, map.count(null));
		assertEquals(0, map.count("missing"));

		// Null key increments past 2 (sets uncapped)
		map.increment(null);
		map.increment(null);
		map.increment(null);
		assertFalse(map.isEmpty());
		assertEquals(1, map.size());
		assertEquals(3, map.count(null));
		assertEquals(0, map.count("absent"));

		// Insert 20 distinct keys to force multiple rehashes and collision probing
		for (int i = 0; i < 20; i++) {
			String k = "k" + i;
			map.increment(k);
			map.increment(k);
			map.increment(k); // uncapped
		}
		assertEquals(21, map.size());
		assertEquals(3, map.count("k0"));
		assertEquals(3, map.count("k19"));
		assertEquals(0, map.count("k999"));

		// addAndClipInPlace clips existing uncapped entries + null key + child entries + clip < 2
		StringIntCounterMap child = new StringIntCounterMap();
		child.increment(null);
		child.increment("k0");
		child.increment("newKey");
		map.addAndClipInPlace(child, 2);
		assertEquals(2, map.count(null));
		assertEquals(2, map.count("k0"));
		assertEquals(2, map.count("k19"));
		assertEquals(1, map.count("newKey"));

		// Clip below 2 triggers clipExisting even when !uncapped
		StringIntCounterMap emptyChild = new StringIntCounterMap();
		map.addAndClipInPlace(emptyChild, 1);
		assertEquals(1, map.count(null));
		assertEquals(1, map.count("k0"));

		// setAllTo updates both null key and non-null keys
		map.setAllTo(5);
		assertEquals(5, map.count(null));
		assertEquals(5, map.count("k5"));

		// mergeMaxInPlace merges null key and higher/new keys
		StringIntCounterMap maxChild = new StringIntCounterMap();
		maxChild.increment(null);
		maxChild.setAllTo(7);
		maxChild.increment("k5"); // 1 < 5 -> keep 5
		maxChild.increment("freshMax");
		maxChild.increment("freshMax");
		maxChild.increment("freshMax"); // 3 > 2 -> uncapped
		map.mergeMaxInPlace(maxChild);
		assertEquals(7, map.count(null));
		assertEquals(5, map.count("k5"));
		assertEquals(3, map.count("freshMax"));

		// mergeMinInPlace reduces counts to min (0 when absent in child)
		StringIntCounterMap minChild = new StringIntCounterMap();
		minChild.increment("k5");
		minChild.increment("k5");
		map.mergeMinInPlace(minChild);
		assertEquals(0, map.count(null));
		assertEquals(2, map.count("k5"));
		assertEquals(0, map.count("freshMax"));

		// toFrequencySet omits <= 0 entries so mergeMinInPlace is symmetric across alternative order
		FrequencySet<String> fs = map.toFrequencySet();
		assertFalse(fs.containsKey(null));
		assertFalse(fs.containsKey("freshMax"));
		assertEquals(0, fs.count(null));
		assertEquals(2, fs.count("k5"));

		StringIntCounterMap ab = new StringIntCounterMap();
		ab.increment("A");
		StringIntCounterMap ba = new StringIntCounterMap();
		ba.increment("B");
		StringIntCounterMap abCopy = new StringIntCounterMap();
		abCopy.increment("A");
		StringIntCounterMap baCopy = new StringIntCounterMap();
		baCopy.increment("B");
		ab.mergeMinInPlace(ba);
		baCopy.mergeMinInPlace(abCopy);
		assertEquals(ab.toFrequencySet().keySet(), baCopy.toFrequencySet().keySet());

		// clear resets both keys and null key
		map.clear();
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertEquals(0, map.count(null));
	}

	@Test
	public void testElementFrequenciesVisitorDeepNestingAndStaticCombiners() throws Exception {
		Grammar g = new Grammar("grammar T;\na : 'x' ;\n");
		ElementFrequenciesVisitor v = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));

		// Push 20 nested levels to force freqStack, minStack, and freePool array growth (> 16)
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "alt"));
		GrammarAST elem = new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "el"));
		TerminalAST tok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		for (int i = 0; i < 20; i++) {
			v.enterAlternative(alt);
			v.enterElement(elem);
		}
		v.tokenRef(tok);
		for (int i = 0; i < 20; i++) {
			v.exitElement(elem);
			v.exitAlternative(alt);
		}
		assertEquals(1, v.getFrequencyStackSize());
		assertEquals(1, v.peekFrequencies().count("ID"));
		assertEquals(0, v.getMinFrequencies().count("ID"));

		// Direct exitElement on initial MIN_SENTINEL root preserves empty combineAndClip semantics
		ElementFrequenciesVisitor vSentinel = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));
		vSentinel.tokenRef(tok); // ignores MIN_SENTINEL without mutating it
		vSentinel.enterElement(elem);
		vSentinel.tokenRef(tok);
		vSentinel.exitElement(elem);
		assertEquals(1, vSentinel.getMinFrequencies().count("ID"));

		// Test protected static FrequencySet combiners directly
		FrequencySet<String> a = new FrequencySet<String>();
		a.put("x", new MutableInt(3));
		a.put("y", new MutableInt(1));
		a.put("zero", new MutableInt(0));
		FrequencySet<String> b = new FrequencySet<String>();
		b.put("x", new MutableInt(1));
		b.put("y", new MutableInt(4));
		b.put("z", new MutableInt(2));
		b.put("zeroB", new MutableInt(0));

		FrequencySet<String> max = ElementFrequenciesVisitor.combineMax(a, b);
		assertEquals(3, max.count("x"));
		assertEquals(4, max.count("y"));
		assertEquals(2, max.count("z"));

		FrequencySet<String> min = ElementFrequenciesVisitor.combineMin(a, b);
		assertEquals(1, min.count("x"));
		assertEquals(1, min.count("y"));
		assertEquals(0, min.count("z"));
		assertTrue(min.containsKey("z"));
		assertFalse(min.containsKey("zero"));
		assertFalse(min.containsKey("zeroB"));

		FrequencySet<String> clipped = ElementFrequenciesVisitor.combineAndClip(a, b, 2);
		assertEquals(2, clipped.count("x"));
		assertEquals(2, clipped.count("y"));
		assertEquals(2, clipped.count("z"));
		assertFalse(clipped.containsKey("zero"));
		assertFalse(clipped.containsKey("zeroB"));
	}
}
