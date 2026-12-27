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

	@Override
	public void enterAlternative(AltAST tree) {
		pushPair();
	}

	@Override
	public void exitAlternative(AltAST tree) {
		popMergeMaxAndMin();
	}

	@Override
	public void enterElement(GrammarAST tree) {
		pushPair();
	}

	@Override
	public void exitElement(GrammarAST tree) {
		popAddAndClipPair();
	}

	@Override
	public void enterBlockSet(GrammarAST tree) {
		pushPair();
	}

	@Override
	public void exitBlockSet(GrammarAST tree) {
		freqStack[top].setAllTo(1);
		if (minStack[top].size() > 1) {
			minStack[top].clear();
		}
		popAddAndClipPair();
	}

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

	@Override
	public void enterLexerAlternative(GrammarAST tree) {
		pushPair();
	}

	@Override
	public void exitLexerAlternative(GrammarAST tree) {
		popMergeMaxAndMin();
	}

	@Override
	public void enterLexerElement(GrammarAST tree) {
		pushPair();
	}

	@Override
	public void exitLexerElement(GrammarAST tree) {
		popAddAndClipPair();
	}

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
