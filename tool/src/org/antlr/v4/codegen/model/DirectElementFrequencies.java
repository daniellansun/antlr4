/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.Arrays;

/**
 * Direct {@link DirectGrammarAstWalker}-driven counterpart of
 * {@link ElementFrequenciesVisitor}, computing per-alternative minimum and
 * maximum element frequencies without allocating a
 * {@code CommonTreeNodeStream} or classloading {@code GrammarTreeVisitor}.
 */
final class DirectElementFrequencies extends DirectGrammarAstHandler {
	private static final StringIntCounterMap MIN_SENTINEL = new StringIntCounterMap();

	private final Grammar grammar;
	private StringIntCounterMap[] freqStack;
	private StringIntCounterMap[] minStack;
	private int top;
	private StringIntCounterMap[] freePool;
	private int freeSize;

	/**
	 * Creates empty maximum and minimum frequency stacks for {@code grammar}.
	 *
	 * @param grammar grammar whose token names label string literals
	 */
	DirectElementFrequencies(Grammar grammar) {
		this.grammar = grammar;
		this.freqStack = new StringIntCounterMap[16];
		this.freqStack[0] = new StringIntCounterMap();
		this.minStack = new StringIntCounterMap[16];
		this.minStack[0] = MIN_SENTINEL;
		this.top = 0;
		this.freePool = new StringIntCounterMap[16];
		this.freeSize = 0;
	}

	/**
	 * Returns the number of frames on the frequency stack.
	 *
	 * @return {@code top + 1}
	 */
	int getFrequencyStackSize() {
		return top + 1;
	}

	/**
	 * Returns the maximum frequencies of the current frame.
	 *
	 * @return a copy of the current maximum-frequency set
	 */
	FrequencySet<String> peekFrequencies() {
		return freqStack[top].toFrequencySet();
	}

	/**
	 * Returns the minimum frequencies of the outermost frame.
	 *
	 * @return a copy of the outermost minimum-frequency set
	 */
	FrequencySet<String> getMinFrequencies() {
		assert top == 0;
		assert minStack[0] != MIN_SENTINEL;
		assert MIN_SENTINEL.isEmpty();

		return minStack[0].toFrequencySet();
	}

	/**
	 * Walks {@code ast} and returns its minimum and maximum element frequencies.
	 *
	 * @param grammar grammar that owns {@code ast}
	 * @param ast alternative to measure
	 * @return minimum and maximum sets, or {@code null} when the walk does not finish on one frame
	 */
	static Tuple2<FrequencySet<String>, FrequencySet<String>> computeForAlt(Grammar grammar, AltAST ast) {
		DirectElementFrequencies visitor = new DirectElementFrequencies(grammar);
		DirectGrammarAstWalker.visitOuterAlternative(ast, visitor);
		if (visitor.top != 0 || visitor.minStack[0] == MIN_SENTINEL) {
			return null;
		}
		return Tuple.create(visitor.minStack[0].toFrequencySet(), visitor.freqStack[0].toFrequencySet());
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

	/**
	 * Counts one occurrence of the token reference.
	 *
	 * @param ref token reference being visited
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void tokenRef(TerminalAST ref) {
		addCount(ref.getText());
	}

	/**
	 * Counts one rule reference unless its {@code suppressAccessor} option is set.
	 *
	 * @param ref rule reference being visited
	 * @param arg argument action; not used by the count
	 *
	 * @since 4.13.2.25
	 */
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

	/**
	 * Counts a string literal that has a user-declared token name.
	 *
	 * @param ref string literal being visited
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void stringRef(TerminalAST ref) {
		String tokenName = ref.g.getTokenName(ref.getText());
		if (tokenName != null && !tokenName.startsWith("T__")) {
			addCount(tokenName);
		}
	}

	/**
	 * Pushes a frequency frame for a parser alternative.
	 *
	 * @param tree alternative being entered
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void enterAlternative(AltAST tree) {
		pushPair();
	}

	/**
	 * Pops the alternative frame and merges it with max and min into the parent.
	 *
	 * @param tree alternative being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitAlternative(AltAST tree) {
		popMergeMaxAndMin();
	}

	/**
	 * Pushes a frequency frame for a grammar element.
	 *
	 * @param tree element being entered
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void enterElement(GrammarAST tree) {
		pushPair();
	}

	/**
	 * Pops the element frame and adds its counts into the parent, clipped at 2.
	 *
	 * @param tree element being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitElement(GrammarAST tree) {
		popAddAndClipPair();
	}

	/**
	 * Pushes a frequency frame for a block set.
	 *
	 * @param tree block set being entered
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void enterBlockSet(GrammarAST tree) {
		pushPair();
	}

	/**
	 * Collapses the block-set frame to a single optional element and merges it.
	 *
	 * @param tree block set being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitBlockSet(GrammarAST tree) {
		freqStack[top].setAllTo(1);
		if (minStack[top].size() > 1) {
			minStack[top].clear();
		}
		popAddAndClipPair();
	}

	/**
	 * Marks closure and positive-closure counts as repeated, and clears
	 * minimum counts for closure and optional subrules.
	 *
	 * @param tree subrule being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitSubrule(GrammarAST tree) {
		int type = tree.getType();
		if (type == ANTLRParser.CLOSURE || type == ANTLRParser.POSITIVE_CLOSURE) {
			freqStack[top].setAllTo(2);
		}
		if (type == ANTLRParser.CLOSURE || type == ANTLRParser.OPTIONAL) {
			minStack[top].clear();
		}
	}

	/**
	 * Pushes a frequency frame for a lexer alternative.
	 *
	 * @param tree lexer alternative being entered
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void enterLexerAlternative(GrammarAST tree) {
		pushPair();
	}

	/**
	 * Pops the lexer alternative frame and merges it with max and min.
	 *
	 * @param tree lexer alternative being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitLexerAlternative(GrammarAST tree) {
		popMergeMaxAndMin();
	}

	/**
	 * Pushes a frequency frame for a lexer element.
	 *
	 * @param tree lexer element being entered
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void enterLexerElement(GrammarAST tree) {
		pushPair();
	}

	/**
	 * Pops the lexer element frame and adds its counts into the parent, clipped at 2.
	 *
	 * @param tree lexer element being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitLexerElement(GrammarAST tree) {
		popAddAndClipPair();
	}

	/**
	 * Marks lexer closure and positive closure as repeated, and clears
	 * minimum counts for a lexer closure.
	 *
	 * @param tree lexer subrule being left
	 *
	 * @since 4.13.2.25
	 */
	@Override
	public void exitLexerSubrule(GrammarAST tree) {
		int type = tree.getType();
		if (type == ANTLRParser.CLOSURE || type == ANTLRParser.POSITIVE_CLOSURE) {
			freqStack[top].setAllTo(2);
		}
		if (type == ANTLRParser.CLOSURE) {
			minStack[top].clear();
		}
	}
}
