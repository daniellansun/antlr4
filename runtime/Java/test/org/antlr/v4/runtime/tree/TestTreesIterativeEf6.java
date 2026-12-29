/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Predicate;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for Wave 0 {@code EF6}: iterative {@code O(N)} / {@code O(D)}
 * stack-safe {@link Trees} traversals, null-child hardening, and whitespace escaping.
 */
public class TestTreesIterativeEf6 {

	private static CommonToken tok(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static final class IndexedRuleCtx extends ParserRuleContext {
		private final int ruleIdx;

		IndexedRuleCtx(ParserRuleContext parent, int ruleIdx, int startIdx, int stopIdx) {
			super(parent, -1);
			this.ruleIdx = ruleIdx;
			this.start = tok(1, "s", startIdx);
			this.stop = tok(1, "e", stopIdx);
		}

		@Override
		public int getRuleIndex() {
			return ruleIdx;
		}
	}

	@Test
	public void deepChainTenThousandNodesIsStackSafeAcrossAllIterativeMethods() {
		final int depth = 10_000;
		List<String> ruleNames = Arrays.asList("r0", "r1");
		IndexedRuleCtx root = new IndexedRuleCtx(null, 0, 0, 10);
		IndexedRuleCtx cur = root;
		for (int i = 1; i < depth; i++) {
			IndexedRuleCtx next = new IndexedRuleCtx(cur, i & 1, 0, 10);
			cur.addChild(next);
			cur = next;
		}
		final TerminalNodeImpl leaf = new TerminalNodeImpl(tok(7, "leaf", 5));
		cur.addChild(leaf);

		// getDescendants: O(N), preorder, exact count
		List<ParseTree> descendants = Trees.getDescendants(root);
		assertEquals(depth + 1, descendants.size());
		assertSame(root, descendants.get(0));
		assertSame(leaf, descendants.get(depth));

		// getAncestors: O(D), root-first order
		List<? extends Tree> ancestors = Trees.getAncestors(leaf);
		assertEquals(depth, ancestors.size());
		assertSame(root, ancestors.get(0));
		assertSame(cur, ancestors.get(depth - 1));

		// toStringTree: O(N), exact nested LISP output
		String lisp = Trees.toStringTree(root, ruleNames);
		assertTrue(lisp.startsWith("(r0 (r1 (r0 "));
		assertTrue(lisp.endsWith(" leaf" + repeat(')', depth)));

		// findAllTokenNodes & findAllRuleNodes
		assertEquals(1, Trees.findAllTokenNodes(root, 7).size());
		assertEquals(depth / 2, Trees.findAllRuleNodes(root, 0).size());
		assertEquals(depth / 2, Trees.findAllRuleNodes(root, 1).size());

		// getRootOfSubtreeEnclosingRegion: postorder returns deepest enclosing rule node
		assertSame(cur, Trees.getRootOfSubtreeEnclosingRegion(root, 5, 5));

		// findNodeSuchThat: preorder finds deepest leaf
		Tree found = Trees.findNodeSuchThat(root, new Predicate<Tree>() {
			@Override
			public boolean eval(Tree t) {
				return t == leaf;
			}
		});
		assertSame(leaf, found);

		// evaluatePureTree & tryEvaluatePureTree: deep iterative postorder
		PureSemanticSpec<Integer> spec = new PureSemanticSpec<Integer>() {
			@Override public Integer onTerminal(Token token) { return 1; }
			@Override public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
				return childValues.get(0) + 1;
			}
		};
		assertEquals(Integer.valueOf(depth + 1), Trees.evaluatePureTree(root, spec));
		List<Integer> out = new ArrayList<Integer>();
		assertTrue(Trees.tryEvaluatePureTree(root, spec, out));
		assertEquals(Collections.singletonList(depth + 1), out);

		// Deep rejection (both throwOnReject=true and false)
		PureSemanticSpec<Integer> rejectRoot = new PureSemanticSpec<Integer>() {
			@Override public Integer onTerminal(Token token) { return 0; }
			@Override public boolean validateAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
				return childValues.get(0) < depth - 1;
			}
			@Override public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
				return childValues.get(0) + 1;
			}
		};
		List<Integer> rejectedOut = new ArrayList<Integer>();
		assertFalse(Trees.tryEvaluatePureTree(root, rejectRoot, rejectedOut));
		assertTrue(rejectedOut.isEmpty());
		try {
			Trees.evaluatePureTree(root, rejectRoot);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException ex) {
			assertTrue(ex.getMessage().contains("PureSemanticSpec rejected rule"));
		}
	}

	@Test
	public void nullHardeningAndWhitespaceEscapingParity() {
		assertTrue(Trees.getDescendants(null).isEmpty());
		List<ParseTree> foundList = new ArrayList<ParseTree>();
		Trees._findAllNodes(null, 1, true, foundList);
		assertTrue(foundList.isEmpty());

		// Node with null child + real sibling
		IndexedRuleCtx parent = new IndexedRuleCtx(null, 0, 0, 5);
		parent.children = new ArrayList<ParseTree>();
		parent.children.add(null);
		final TerminalNodeImpl sib = new TerminalNodeImpl(tok(3, "ok", 2));
		parent.children.add(sib);

		List<ParseTree> desc = Trees.getDescendants(parent);
		assertEquals(Arrays.<ParseTree>asList(parent, sib), desc);
		assertEquals(Collections.<ParseTree>singletonList(sib), new ArrayList<ParseTree>(Trees.findAllTokenNodes(parent, 3)));
		assertSame(parent, Trees.getRootOfSubtreeEnclosingRegion(parent, 1, 3));

		// findNodeSuchThat invokes pred.eval(null) on null children and continues when pred returns true for null
		final AtomicInteger nullChecks = new AtomicInteger();
		Tree matched = Trees.findNodeSuchThat(parent, new Predicate<Tree>() {
			@Override
			public boolean eval(Tree t) {
				if (t == null) {
					nullChecks.incrementAndGet();
					return true;
				}
				return t == sib;
			}
		});
		assertSame(sib, matched);
		assertEquals(1, nullChecks.get());
		assertNull(Trees.findNodeSuchThat(null, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return false; }
		}));

		// toStringTree whitespace escaping (\t, \n, \r escaped; spaces preserved) + single getNodeText call
		final AtomicInteger payloadCalls = new AtomicInteger();
		Tree countedRoot = new Tree() {
			final TerminalNodeImpl c0 = new TerminalNodeImpl(tok(1, "a\tb\nc\rd e", 0));
			final TerminalNodeImpl c1 = new TerminalNodeImpl(tok(1, "plain", 1));
			@Override public Tree getParent() { return null; }
			@Override public Object getPayload() {
				payloadCalls.incrementAndGet();
				return "root\tname";
			}
			@Override public Tree getChild(int i) { return i == 0 ? c0 : c1; }
			@Override public int getChildCount() { return 2; }
			@Override public String toStringTree() { return ""; }
		};
		assertEquals("(root\\tname a\\tb\\nc\\rd e plain)", Trees.toStringTree(countedRoot, (List<String>) null));
		// getPayload() called twice inside getNodeText (once for instanceof Token, once for .toString()),
		// proving getNodeText itself ran ONCE (not twice as in legacy toStringTree).
		assertEquals(2, payloadCalls.get());

		// Clean leaf zero-copy and escaped leaf
		TerminalNodeImpl cleanLeaf = new TerminalNodeImpl(tok(1, "hello world", 0));
		assertSame("hello world", Trees.toStringTree(cleanLeaf, (List<String>) null));
		TerminalNodeImpl wsLeaf = new TerminalNodeImpl(tok(1, "x\ny\rz\t", 0));
		assertEquals("x\\ny\\rz\\t", Trees.toStringTree(wsLeaf, (List<String>) null));

		// evaluatePureTree with empty children and null semantic values
		IndexedRuleCtx emptyRule = new IndexedRuleCtx(null, 0, 0, 0);
		PureSemanticSpec<String> nullSpec = new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token token) { return null; }
			@Override public String reduceAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				assertTrue(childValues.isEmpty() && tokens.isEmpty());
				return null;
			}
		};
		assertNull(Trees.evaluatePureTree(emptyRule, nullSpec));
	}

	private static String repeat(char c, int count) {
		char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}
}
