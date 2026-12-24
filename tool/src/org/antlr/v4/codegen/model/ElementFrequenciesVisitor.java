/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.MutableInt;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.Arrays;
import java.util.Map;

public class ElementFrequenciesVisitor extends GrammarTreeVisitor {
	/**
	 * This special value means "no set", and is used by {@link #combineMin}
	 * to ensure that an empty set (all zeros) is not merged with the results
	 * of the first alternative.
	 */
	private static final FrequencySet<String> SENTINEL = new FrequencySet<String>();

	/**
	 * Immutable sentinel marker for the primitive minimum-frequency stack.
	 */
	private static final StringIntCounterMap MIN_SENTINEL = new StringIntCounterMap();

	final Grammar grammar;
	private StringIntCounterMap[] freqStack;
	private StringIntCounterMap[] minStack;
	private int top;
	private StringIntCounterMap[] freePool;
	private int freeSize;

	public ElementFrequenciesVisitor(Grammar grammar, TreeNodeStream input) {
		super(input);
		this.grammar = grammar;
		this.freqStack = new StringIntCounterMap[16];
		this.freqStack[0] = new StringIntCounterMap();
		this.minStack = new StringIntCounterMap[16];
		this.minStack[0] = MIN_SENTINEL;
		this.top = 0;
		this.freePool = new StringIntCounterMap[16];
		this.freeSize = 0;
	}

	int getFrequencyStackSize() {
		return top + 1;
	}

	FrequencySet<String> peekFrequencies() {
		return freqStack[top].toFrequencySet();
	}

	FrequencySet<String> getMinFrequencies() {
		assert top == 0;
		assert minStack[0] != MIN_SENTINEL;
		assert MIN_SENTINEL.isEmpty();

		return minStack[0].toFrequencySet();
	}

	private StringIntCounterMap acquireMap() {
		if (freeSize > 0) {
			StringIntCounterMap m = freePool[--freeSize];
			freePool[freeSize] = null;
			return m;
		}
		return new StringIntCounterMap();
	}

	private void releaseMap(StringIntCounterMap m) {
		m.clear();
		if (freeSize == freePool.length) {
			freePool = Arrays.copyOf(freePool, freePool.length << 1);
		}
		freePool[freeSize++] = m;
	}

	private void pushPair() {
		int next = ++top;
		if (next == freqStack.length) {
			int newCap = freqStack.length << 1;
			freqStack = Arrays.copyOf(freqStack, newCap);
			minStack = Arrays.copyOf(minStack, newCap);
		}
		freqStack[next] = acquireMap();
		minStack[next] = acquireMap();
	}

	private void popMergeMaxAndMin() {
		int cur = top--;
		StringIntCounterMap freqChild = freqStack[cur];
		freqStack[cur] = null;
		freqStack[top].mergeMaxInPlace(freqChild);
		releaseMap(freqChild);

		StringIntCounterMap minChild = minStack[cur];
		minStack[cur] = null;
		StringIntCounterMap minParent = minStack[top];
		if (minParent == MIN_SENTINEL) {
			minStack[top] = minChild;
		}
		else {
			minParent.mergeMinInPlace(minChild);
			releaseMap(minChild);
		}
	}

	private void popAddAndClipPair() {
		int cur = top--;
		StringIntCounterMap freqChild = freqStack[cur];
		freqStack[cur] = null;
		freqStack[top].addAndClipInPlace(freqChild, 2);
		releaseMap(freqChild);

		StringIntCounterMap minChild = minStack[cur];
		minStack[cur] = null;
		StringIntCounterMap minParent = minStack[top];
		if (minParent == MIN_SENTINEL) {
			StringIntCounterMap fresh = acquireMap();
			fresh.addAndClipInPlace(minChild, 2);
			minStack[top] = fresh;
			releaseMap(minChild);
		}
		else {
			minParent.addAndClipInPlace(minChild, 2);
			releaseMap(minChild);
		}
	}

	private void addCount(String name) {
		freqStack[top].increment(name);
		StringIntCounterMap minCur = minStack[top];
		if (minCur != MIN_SENTINEL) {
			minCur.increment(name);
		}
	}

	/*
	 * Common
	 */

	/**
	 * Generate a frequency set as the union of two input sets. If an
	 * element is contained in both sets, the value for the output will be
	 * the maximum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set.
	 * @return The union of the two sets, with the maximum value chosen
	 * whenever both sets contain the same key.
	 */
	protected static FrequencySet<String> combineMax(FrequencySet<String> a, FrequencySet<String> b) {
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			result.put(entry.getKey(), new MutableInt(entry.getValue().v));
		}

		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			MutableInt slot = result.get(entry.getKey());
			if (slot == null) {
				result.put(entry.getKey(), new MutableInt(entry.getValue().v));
			}
			else if (entry.getValue().v > slot.v) {
				slot.v = entry.getValue().v;
			}
		}

		return result;
	}

	/**
	 * Generate a frequency set as the union of two input sets. If an
	 * element is contained in both sets, the value for the output will be
	 * the minimum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set. If this set is {@link #SENTINEL}, it is treated
	 * as though no second set were provided.
	 * @return The union of the two sets, with the minimum value chosen
	 * whenever both sets contain the same key.
	 */
	protected static FrequencySet<String> combineMin(FrequencySet<String> a, FrequencySet<String> b) {
		if (b == SENTINEL) {
			return a;
		}

		assert a != SENTINEL;
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			int countA = entry.getValue().v;
			if (countA > 0) {
				String key = entry.getKey();
				result.put(key, new MutableInt(Math.min(countA, b.count(key))));
			}
		}
		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			int countB = entry.getValue().v;
			if (countB > 0) {
				String key = entry.getKey();
				if (!result.containsKey(key)) {
					result.put(key, new MutableInt(Math.min(a.count(key), countB)));
				}
			}
		}

		return result;
	}

	/**
	 * Generate a frequency set as the union of two input sets, with the
	 * values clipped to a specified maximum value. If an element is
	 * contained in both sets, the value for the output, prior to clipping,
	 * will be the sum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set.
	 * @param clip The maximum value to allow for any output.
	 * @return The sum of the two sets, with the individual elements clipped
	 * to the maximum value given by {@code clip}.
	 */
	protected static FrequencySet<String> combineAndClip(FrequencySet<String> a, FrequencySet<String> b, int clip) {
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			int count = entry.getValue().v;
			if (count > 0) {
				result.put(entry.getKey(), new MutableInt(Math.min(count, clip)));
			}
		}

		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			int count = entry.getValue().v;
			if (count <= 0) {
				continue;
			}
			String key = entry.getKey();
			MutableInt slot = result.get(key);
			if (slot == null) {
				result.put(key, new MutableInt(Math.min(count, clip)));
			}
			else {
				slot.v = (int) Math.min((long) slot.v + (long) count, (long) clip);
			}
		}

		return result;
	}

	@Override
	public void tokenRef(TerminalAST ref) {
		addCount(ref.getText());
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		if (ref instanceof GrammarASTWithOptions) {
			GrammarASTWithOptions grammarASTWithOptions = (GrammarASTWithOptions)ref;
			if (Boolean.parseBoolean(grammarASTWithOptions.getOptionString(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR))) {
				return;
			}
		}

		addCount(RuleFunction.getLabelName(grammar, ref));
	}

	@Override
	public void stringRef(TerminalAST ref) {
		String tokenName = ref.g.getTokenName(ref.getText());

		if (tokenName != null && !tokenName.startsWith("T__")) {
			addCount(tokenName);
		}
	}

	/*
	 * Parser rules
	 */

	@Override
	protected void enterAlternative(AltAST tree) {
		pushPair();
	}

	@Override
	protected void exitAlternative(AltAST tree) {
		popMergeMaxAndMin();
	}

	@Override
	protected void enterElement(GrammarAST tree) {
		pushPair();
	}

	@Override
	protected void exitElement(GrammarAST tree) {
		popAddAndClipPair();
	}

	@Override
	protected void enterBlockSet(GrammarAST tree) {
		pushPair();
	}

	@Override
	protected void exitBlockSet(GrammarAST tree) {
		// This visitor counts a block set as a sequence of elements, not a
		// sequence of alternatives of elements. Reset the count back to 1
		// for all items when leaving the set to ensure duplicate entries in
		// the set are treated as a maximum of one item.
		freqStack[top].setAllTo(1);

		if (minStack[top].size() > 1) {
			// Everything is optional
			minStack[top].clear();
		}

		popAddAndClipPair();
	}

	@Override
	protected void exitSubrule(GrammarAST tree) {
		int type = tree.getType();
		if (type == CLOSURE || type == POSITIVE_CLOSURE) {
			freqStack[top].setAllTo(2);
		}

		if (type == CLOSURE || type == OPTIONAL) {
			// Everything inside a closure is optional, so the minimum
			// number of occurrences for all elements is 0.
			minStack[top].clear();
		}
	}

	/*
	 * Lexer rules
	 */

	@Override
	protected void enterLexerAlternative(GrammarAST tree) {
		pushPair();
	}

	@Override
	protected void exitLexerAlternative(GrammarAST tree) {
		popMergeMaxAndMin();
	}

	@Override
	protected void enterLexerElement(GrammarAST tree) {
		pushPair();
	}

	@Override
	protected void exitLexerElement(GrammarAST tree) {
		popAddAndClipPair();
	}

	@Override
	protected void exitLexerSubrule(GrammarAST tree) {
		int type = tree.getType();
		if (type == CLOSURE || type == POSITIVE_CLOSURE) {
			freqStack[top].setAllTo(2);
		}

		if (type == CLOSURE) {
			// Everything inside a closure is optional, so the minimum
			// number of occurrences for all elements is 0.
			minStack[top].clear();
		}
	}
}
