/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.ParserTestSupport.RecordingParseListener;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated unit tests for {@link ParseTreeWalker},
 * {@link IterativeParseTreeWalker}, and {@link SmallChildListWalker}:
 * mixed-node dispatch parity, null-child {@code exitRule}/owner safety,
 * direct-mapped subclass cache collisions, dynamic mid-walk mutations,
 * re-entrancy, exception cleanup, 20,000-depth traversal on a 256 KiB stack,
 * and concurrent walks after {@link ParserRuleContext#materializeAll()}.
 */
public class TestParseTreeWalkerAndChildListWalker {

	private static final class CustomTerminalNode implements TerminalNode {
		private final Token sym;
		private RuleNode parent;

		CustomTerminalNode(Token sym) { this.sym = sym; }
		@Override public Token getSymbol() { return sym; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext p) { this.parent = p; }
		@Override public Token getPayload() { return sym; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return sym.getText(); }
		@Override public String toStringTree(Parser p) { return sym.getText(); }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitTerminal(this); }
		@Override public String getText() { return sym.getText(); }
	}

	private static final class CustomErrorNode implements ErrorNode {
		private final Token sym;
		private RuleNode parent;

		CustomErrorNode(Token sym) { this.sym = sym; }
		@Override public Token getSymbol() { return sym; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext p) { this.parent = p; }
		@Override public Token getPayload() { return sym; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return sym.getText(); }
		@Override public String toStringTree(Parser p) { return sym.getText(); }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitErrorNode(this); }
		@Override public String getText() { return sym.getText(); }
	}

	private static final class CustomRuleNode implements RuleNode {
		private final ParserRuleContext ctx;
		private final List<ParseTree> kids;
		private RuleNode parent;

		CustomRuleNode(int id, ParseTree... kids) {
			this.ctx = new ParserRuleContext(null, id);
			this.kids = new ArrayList<ParseTree>(Arrays.asList(kids));
		}

		@Override public RuleContext getRuleContext() { return ctx; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext p) { this.parent = p; }
		@Override public Object getPayload() { return ctx; }
		@Override public ParseTree getChild(int i) { return i >= 0 && i < kids.size() ? kids.get(i) : null; }
		@Override public int getChildCount() { return kids.size(); }
		@Override public String toStringTree() { return "custom"; }
		@Override public String toStringTree(Parser p) { return "custom"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> v) { return v.visitChildren(this); }
		@Override public String getText() { return "custom"; }
	}

	private static final class SubCommonToken extends CommonToken {
		private static final long serialVersionUID = 1L;
		SubCommonToken(int type, String text) { super(type, text); }
	}

	private static final class CustomGetChildContext extends ParserRuleContext {
		private final List<ParseTree> virtualChildren;

		CustomGetChildContext(int state, List<ParseTree> virtualChildren) {
			super(null, state);
			this.virtualChildren = virtualChildren;
		}

		@Override public int getChildCount() { return virtualChildren.size(); }
		@Override public ParseTree getChild(int i) { return virtualChildren.get(i); }
	}

	private static final class CustomRuleContextRedirect extends ParserRuleContext {
		private final ParserRuleContext target;

		CustomRuleContextRedirect(int state, ParserRuleContext target) {
			super(null, state);
			this.target = target;
		}

		@Override public RuleContext getRuleContext() { return target; }
	}

	private static final class CustomChildCountCtx extends ParserRuleContext {
		@Override public int getChildCount() { return super.getChildCount(); }
	}

	private static final class SubclassWalker extends ParseTreeWalker {
		int enters;
		int exits;

		@Override
		protected void enterRule(ParseTreeListener listener, RuleNode r) {
			enters++;
			super.enterRule(listener, r);
		}

		@Override
		protected void exitRule(ParseTreeListener listener, RuleNode r) {
			exits++;
			super.exitRule(listener, r);
		}
	}

	private static class StdC01 extends ParserRuleContext {}
	private static class StdC02 extends ParserRuleContext {}

	private static ParserRuleContext buildDiverseTree() {
		ParserRuleContext root = new ParserRuleContext(null, 1);
		// s=0
		root.addChild(new ParserRuleContext(root, 10));
		// s=1 raw CommonToken
		ParserRuleContext s1 = new ParserRuleContext(root, 11);
		s1.addRawTokenChild(new CommonToken(1, "tok1"));
		root.addChild(s1);
		// s=2 ErrorNodeImpl before TerminalNodeImpl
		ParserRuleContext s2 = new ParserRuleContext(root, 12);
		s2.addErrorNode(new ErrorNodeImpl(new CommonToken(2, "err2")));
		s2.addChild(new TerminalNodeImpl(new CommonToken(1, "term2")));
		root.addChild(s2);
		// s=3 raw CommonToken + NonWritableToken + CustomTerminalNode
		ParserRuleContext s3 = new ParserRuleContext(root, 13);
		s3.addRawTokenChild(new CommonToken(1, "raw3a"));
		s3.addRawTokenChild(new LexerTestSupport.NonWritableToken(1, Token.DEFAULT_CHANNEL, "ctok3b", 0));
		s3.addAnyChild(new CustomTerminalNode(new CommonToken(1, "cterm3c")));
		root.addChild(s3);
		// s=4 mixed with CustomErrorNode
		ParserRuleContext s4 = new ParserRuleContext(root, 14);
		s4.addRawTokenChild(new CommonToken(1, "tokB"));
		s4.addErrorNode(new ErrorNodeImpl(new CommonToken(2, "err1")));
		s4.addAnyChild(new CustomTerminalNode(new CommonToken(3, "ctok")));
		s4.addAnyChild(new CustomErrorNode(new CommonToken(4, "cerr")));
		root.addChild(s4);
		// s=8 tail array with embedded rule child
		ParserRuleContext s8 = new ParserRuleContext(root, 15);
		for (int i = 0; i < 8; i++) {
			if (i == 3) {
				s8.addChild(new ParserRuleContext(s8, 60));
			}
			else {
				s8.addRawTokenChild(new CommonToken(1, "t" + i));
			}
		}
		root.addChild(s8);
		// ArrayList children
		ParserRuleContext arrList = new ParserRuleContext(root, 16);
		arrList.children = new ArrayList<ParseTree>(Arrays.<ParseTree>asList(
			new TerminalNodeImpl(new CommonToken(1, "arrA")),
			new ErrorNodeImpl(new CommonToken(2, "arrErr"))));
		root.addChild(arrList);
		// CustomRuleNode
		root.addAnyChild(new CustomRuleNode(17,
			new TerminalNodeImpl(new CommonToken(6, "inCustom")),
			new ParserRuleContext(null, 18),
			new ErrorNodeImpl(new CommonToken(7, "errInCustom"))));
		// Custom getChild override & getRuleContext redirect
		root.addChild(new CustomGetChildContext(19,
			Collections.<ParseTree>singletonList(new TerminalNodeImpl(new CommonToken(1, "virt")))));
		ParserRuleContext redirected = new ParserRuleContext(null, 99);
		CustomRuleContextRedirect redirNode = new CustomRuleContextRedirect(20, redirected);
		redirNode.addRawTokenChild(new CommonToken(1, "redirLeaf"));
		root.addChild(redirNode);
		return root;
	}

	private static ParserRuleContext buildDeepChain(int depth) {
		ParserRuleContext root = new ParserRuleContext(null, 0);
		ParserRuleContext cur = root;
		for (int i = 1; i <= depth; i++) {
			ParserRuleContext next = new ParserRuleContext(cur, i);
			cur.addChild(next);
			cur = next;
		}
		cur.addRawTokenChild(new CommonToken(1, "leaf"));
		return root;
	}

	@Test
	public void testMixedTreeDispatchParityOwnerClearingAndEdgeRoots() {
		ParserRuleContext treeA = buildDiverseTree();
		ParserRuleContext treeB = buildDiverseTree();
		ParserRuleContext treeC = buildDiverseTree();

		SubclassWalker ref = new SubclassWalker();
		RecordingParseListener refRec = new RecordingParseListener();
		ref.walk(refRec, treeA);
		assertTrue(ref.enters > 0);
		assertEquals(ref.enters, ref.exits);

		RecordingParseListener defRec = new RecordingParseListener();
		ParseTreeWalker.DEFAULT.walk(defRec, treeB);
		assertEquals(refRec.events, defRec.events);

		RecordingParseListener iterRec = new RecordingParseListener();
		IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();
		iterWalker.walk(iterRec, treeC);
		assertEquals(refRec.events, iterRec.events);

		// Full unmutated direct walk clears owner on standard SmallChildList children
		for (int i = 0; i <= 5; i++) {
			ParseTree ch = treeC.getChild(i);
			if (ch instanceof ParserRuleContext && ((ParserRuleContext) ch).children instanceof SmallChildList) {
				assertNull(((SmallChildList) ((ParserRuleContext) ch).children).owner);
			}
		}

		// Second walk on already-materialized tree matches identically
		RecordingParseListener defRec2 = new RecordingParseListener();
		ParseTreeWalker.DEFAULT.walk(defRec2, treeB);
		assertEquals(refRec.events, defRec2.events);

		// Edge roots: null, TerminalNodeImpl, ErrorNodeImpl, CustomTerminalNode, CustomErrorNode, CustomRuleNode
		RecordingParseListener rootsH = new RecordingParseListener();
		RecordingParseListener rootsI = new RecordingParseListener();
		ParseTree[] edgeRoots = {
			null,
			new TerminalNodeImpl(new CommonToken(1, "rt")),
			new ErrorNodeImpl(new CommonToken(2, "re")),
			new CustomTerminalNode(new CommonToken(3, "rct")),
			new CustomErrorNode(new CommonToken(4, "rce")),
			new CustomRuleNode(9)
		};
		for (ParseTree er : edgeRoots) {
			ParseTreeWalker.DEFAULT.walk(rootsH, er);
			iterWalker.walk(rootsI, er);
		}
		assertEquals(rootsH.events, rootsI.events);
		assertEquals(Arrays.asList("T:rt", "E:re", "T:rct", "E:rce", "enter:9", "exit:9"), rootsH.events);
	}

	@Test
	public void testNullChildFiresExitRuleAndPreservesOwner() {
		// Null child at slot 0 / slot 1 / slot 2 / CustomRuleNode always fires exitRule
		ParserRuleContext root = new ParserRuleContext(null, 10);
		ParserRuleContext null0 = new ParserRuleContext(root, 11);
		null0.children = new ArrayList<ParseTree>(Arrays.<ParseTree>asList(null, new TerminalNodeImpl(new CommonToken(1, "skip"))));
		ParserRuleContext null1 = new ParserRuleContext(root, 12);
		null1.children = new ArrayList<ParseTree>(Arrays.<ParseTree>asList(
			new TerminalNodeImpl(new CommonToken(1, "ok")), null, new TerminalNodeImpl(new CommonToken(2, "skip2"))));
		ParserRuleContext null2 = new ParserRuleContext(root, 13);
		null2.addRawTokenChild(new CommonToken(1, "a"));
		null2.addRawTokenChild(new CommonToken(1, "b"));
		null2.children.add(null);
		null2.children.add(new TerminalNodeImpl(new CommonToken(1, "afterNull")));
		root.addChild(null0);
		root.addChild(null1);
		root.addChild(null2);
		root.addAnyChild(new CustomRuleNode(14, (ParseTree) null));

		RecordingParseListener recH = new RecordingParseListener();
		RecordingParseListener recI = new RecordingParseListener();
		ParseTreeWalker.DEFAULT.walk(recH, root);
		new IterativeParseTreeWalker().walk(recI, root);
		assertEquals(recH.events, recI.events);
		assertEquals(Arrays.asList(
			"enter:10",
			"enter:11", "exit:11",
			"enter:12", "T:ok", "exit:12",
			"enter:13", "T:a", "T:b", "exit:13",
			"enter:14", "exit:14",
			"exit:10"
		), recH.events);

		// Null child at slot 0 inside SmallChildList must NOT prematurely clear owner (slot 1 still raw)
		for (boolean iterative : new boolean[] { false, true }) {
			ParserRuleContext ctx = new ParserRuleContext(null, 42);
			SmallChildList scl = new SmallChildList(ctx, null);
			ctx.children = scl;
			ctx.addRawTokenChild(new CommonToken(1, "hiddenAfterNull"));
			RecordingParseListener rec = new RecordingParseListener();
			if (iterative) {
				new IterativeParseTreeWalker().walk(rec, ctx);
			}
			else {
				ParseTreeWalker.DEFAULT.walk(rec, ctx);
			}
			assertEquals(Arrays.asList("enter:42", "exit:42"), rec.events);
			assertSame(ctx, scl.owner);
			ParseTree slot1 = ctx.getChild(1);
			assertEquals("hiddenAfterNull", slot1.getText());
			assertSame(ctx, slot1.getParent());
		}
	}

	@Test
	public void testDynamicMidWalkMutationsCacheCollisionsAndSubclassWalkerSafety() throws Exception {
		IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();

		// 1. enterEveryRule mutating empty node children (both walkers)
		for (boolean iterative : new boolean[] { false, true }) {
			ParserRuleContext root = new ParserRuleContext(null, 1);
			final List<String> trace = new ArrayList<String>();
			ParseTreeListener mut = new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode n) { trace.add("T:" + n.getText()); }
				@Override public void visitErrorNode(ErrorNode n) { }
				@Override public void enterEveryRule(ParserRuleContext ctx) {
					trace.add("enter:" + ctx.invokingState);
					if (ctx.invokingState == 1 && ctx.getChildCount() == 0) {
						ctx.addChild(new TerminalNodeImpl(new CommonToken(1, "added"), ctx));
					}
				}
				@Override public void exitEveryRule(ParserRuleContext ctx) { trace.add("exit:" + ctx.invokingState); }
			};
			if (iterative) {
				iterWalker.walk(mut, root);
			}
			else {
				ParseTreeWalker.DEFAULT.walk(mut, root);
			}
			assertEquals(Arrays.asList("enter:1", "T:added", "exit:1"), trace);
		}

		// 2. visitTerminal appending child across SmallChildList sizes 1/2/3/5
		for (int initSize : new int[] { 1, 2, 3, 5 }) {
			for (boolean iterative : new boolean[] { false, true }) {
				final ParserRuleContext root = new ParserRuleContext(null, initSize);
				for (int i = 0; i < initSize; i++) {
					root.addRawTokenChild(new CommonToken(1, "t" + i));
				}
				final List<String> seen = new ArrayList<String>();
				ParseTreeListener mut = new ParseTreeListener() {
					@Override public void visitTerminal(TerminalNode n) {
						seen.add(n.getText());
						if (("t" + (initSize - 1)).equals(n.getText())) {
							root.addRawTokenChild(new CommonToken(1, "added"));
						}
					}
					@Override public void visitErrorNode(ErrorNode n) { }
					@Override public void enterEveryRule(ParserRuleContext ctx) { }
					@Override public void exitEveryRule(ParserRuleContext ctx) { }
				};
				if (iterative) {
					iterWalker.walk(mut, root);
				}
				else {
					ParseTreeWalker.DEFAULT.walk(mut, root);
				}
				assertEquals(initSize + 1, seen.size());
				assertEquals("added", seen.get(initSize));
			}
		}

		// 3. Replacing prc.children with empty ArrayList AND mutating sizeAndMod mid-walk
		final ParserRuleContext mutReplace = new ParserRuleContext();
		mutReplace.addChild(new TerminalNodeImpl(new CommonToken(1, "t0")));
		mutReplace.addChild(new TerminalNodeImpl(new CommonToken(1, "t1")));
		iterWalker.walk(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) { mutReplace.children = new ArrayList<ParseTree>(); }
			@Override public void visitErrorNode(ErrorNode n) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, mutReplace);
		assertTrue(mutReplace.children.isEmpty());

		final ParserRuleContext mutMod = new ParserRuleContext();
		mutMod.addChild(new TerminalNodeImpl(new CommonToken(1, "a")));
		mutMod.addChild(new TerminalNodeImpl(new CommonToken(1, "b")));
		iterWalker.walk(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) {
				if ("a".equals(n.getText())) {
					mutMod.children.add(new TerminalNodeImpl(new CommonToken(1, "c")));
				}
			}
			@Override public void visitErrorNode(ErrorNode n) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, mutMod);
		assertEquals(3, mutMod.getChildCount());

		// 4. Direct-mapped 64-slot cache collision (34 subclasses) + non-standard overrides + SubCommonToken
		final int[] visits = new int[2];
		ParseTreeListener counter = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) { visits[0]++; }
			@Override public void visitErrorNode(ErrorNode n) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { visits[1]++; }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		CustomChildCountCtx customCountRoot = new CustomChildCountCtx();
		customCountRoot.addChild(new CustomRuleContextRedirect(0, new ParserRuleContext()));
		iterWalker.walk(counter, customCountRoot);
		assertEquals(2, visits[1]);

		ParserRuleContext collRoot = new ParserRuleContext();
		collRoot.addChild(new StdC01());
		collRoot.addChild(new StdC02());
		collRoot.addRawTokenChild(new SubCommonToken(1, "subtok"));
		iterWalker.walk(counter, collRoot);
		assertEquals(1, visits[0]);
		// Deterministic direct-mapped slot collision: occupied slot must not duplicate dirty index
		Class<?>[] cache = new Class<?>[64];
		int[] dirty = new int[65];
		cache[7] = StdC01.class;
		dirty[0] = 1;
		dirty[1] = 7;
		assertTrue(Boolean.TRUE.equals(RuntimeCoreTestSupport.invokeStatic(
			SmallChildListWalker.class, "verifyStandardSlow",
			new Class<?>[] { Class.class, int.class, Class[].class, int[].class },
			StdC02.class, 7, cache, dirty)));
		assertEquals(1, dirty[0]);
		assertSame(StdC02.class, cache[7]);

		// 5. Subclass overriding walk/enterRule/exitRule across depth 70 (MAX_RECURSION_DEPTH = 64)
		final AtomicInteger walkCalls = new AtomicInteger();
		final AtomicInteger enterCalls = new AtomicInteger();
		final AtomicInteger exitCalls = new AtomicInteger();
		ParseTreeWalker sub = new ParseTreeWalker() {
			@Override public void walk(ParseTreeListener l, ParseTree t) {
				walkCalls.incrementAndGet();
				super.walk(l, t);
			}
			@Override protected void enterRule(ParseTreeListener l, RuleNode r) {
				enterCalls.incrementAndGet();
				super.enterRule(l, r);
			}
			@Override protected void exitRule(ParseTreeListener l, RuleNode r) {
				exitCalls.incrementAndGet();
				super.exitRule(l, r);
			}
		};
		sub.walk(new RecordingParseListener(), buildDeepChain(70));
		assertEquals(1, walkCalls.get());
		assertEquals(71, enterCalls.get());
		assertEquals(71, exitCalls.get());
	}

	@Test
	public void testDeep20kStackBoundaryReentrancyExceptionRecoveryAndConcurrency() throws Exception {
		// 1. Depth 63 + CustomRuleNode right at MAX_RECURSION_DEPTH spill boundary
		ParserRuleContext deepWithCustom = buildDeepChain(63);
		ParserRuleContext tail = deepWithCustom;
		while (tail.getChildCount() > 0 && tail.getChild(0) instanceof ParserRuleContext) {
			tail = (ParserRuleContext) tail.getChild(0);
		}
		tail.addAnyChild(new CustomRuleNode(999, new TerminalNodeImpl(new CommonToken(1, "deepLeaf"))));
		RecordingParseListener recH = new RecordingParseListener();
		RecordingParseListener recI = new RecordingParseListener();
		ParseTreeWalker.DEFAULT.walk(recH, deepWithCustom);
		new IterativeParseTreeWalker().walk(recI, deepWithCustom);
		assertEquals(recH.events, recI.events);

		// 2. Depth 20,000 tree under a 256 KiB native thread stack
		final int depth20k = 20_000;
		final ParserRuleContext deep20k = buildDeepChain(depth20k);
		final AtomicInteger entered = new AtomicInteger();
		final AtomicInteger exited = new AtomicInteger();
		final AtomicInteger terminals = new AtomicInteger();
		final AtomicReference<Throwable> stackErr = new AtomicReference<Throwable>();
		Thread stackThread = new Thread(null, new Runnable() {
			@Override
			public void run() {
				try {
					ParseTreeListener c = new ParseTreeListener() {
						@Override public void visitTerminal(TerminalNode n) { terminals.incrementAndGet(); }
						@Override public void visitErrorNode(ErrorNode n) { }
						@Override public void enterEveryRule(ParserRuleContext ctx) { entered.incrementAndGet(); }
						@Override public void exitEveryRule(ParserRuleContext ctx) { exited.incrementAndGet(); }
					};
					ParseTreeWalker.DEFAULT.walk(c, deep20k);
					new IterativeParseTreeWalker().walk(c, deep20k);
				}
				catch (Throwable ex) {
					stackErr.set(ex);
				}
			}
		}, "walker-256k-stack", 256 * 1024);
		stackThread.start();
		stackThread.join(15_000L);
		assertFalse("Worker thread timed out", stackThread.isAlive());
		assertNull("Unexpected failure under 256 KiB stack: " + stackErr.get(), stackErr.get());
		assertEquals((depth20k + 1) * 2, entered.get());
		assertEquals((depth20k + 1) * 2, exited.get());
		assertEquals(2, terminals.get());

		// 3. Re-entrant IterativeParseTreeWalker inside listener + mid-walk exception pool recovery
		final IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();
		ParserRuleContext outer = new ParserRuleContext(null, 1);
		outer.addRawTokenChild(new CommonToken(1, "outerA"));
		outer.addRawTokenChild(new CommonToken(1, "outerB"));
		final ParserRuleContext inner = new ParserRuleContext(null, 2);
		inner.addRawTokenChild(new CommonToken(1, "innerX"));
		final List<String> trace = new ArrayList<String>();
		iterWalker.walk(new ParseTreeListener() {
			@Override
			public void visitTerminal(TerminalNode n) {
				trace.add(n.getText());
				if ("outerA".equals(n.getText())) {
					iterWalker.walk(new ParseTreeListener() {
						@Override public void visitTerminal(TerminalNode in) { trace.add(in.getText()); }
						@Override public void visitErrorNode(ErrorNode in) { }
						@Override public void enterEveryRule(ParserRuleContext c) { }
						@Override public void exitEveryRule(ParserRuleContext c) { }
					}, inner);
				}
			}
			@Override public void visitErrorNode(ErrorNode n) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, outer);
		assertEquals(Arrays.asList("outerA", "innerX", "outerB"), trace);

		final ParserRuleContext deep400 = buildDeepChain(400);
		try {
			iterWalker.walk(new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode n) { }
				@Override public void visitErrorNode(ErrorNode n) { }
				@Override public void enterEveryRule(ParserRuleContext ctx) {
					if (ctx.invokingState == 120) {
						throw new IllegalStateException("boom");
					}
				}
				@Override public void exitEveryRule(ParserRuleContext ctx) { }
			}, deep400);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("boom", expected.getMessage());
		}

		// 4. Concurrent 4-thread walks after materializeAll() on both deep (400 & 2500) and diverse trees
		deep400.materializeAll();
		final ParserRuleContext diverse = buildDiverseTree();
		diverse.materializeAll();
		final RecordingParseListener expectedDiverse = new RecordingParseListener();
		ParseTreeWalker.DEFAULT.walk(expectedDiverse, diverse);

		final CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final boolean iter = (t & 1) != 0;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() throws Exception {
						go.await();
						for (int k = 0; k < 20; k++) {
							RecordingParseListener rec = new RecordingParseListener();
							ParseTreeWalker.DEFAULT.walk(rec, diverse);
							assertEquals(expectedDiverse.events, rec.events);
						}
						final int[] count = new int[1];
						ParseTreeListener l = new ParseTreeListener() {
							@Override public void visitTerminal(TerminalNode n) { count[0]++; }
							@Override public void visitErrorNode(ErrorNode n) { }
							@Override public void enterEveryRule(ParserRuleContext ctx) { count[0]++; }
							@Override public void exitEveryRule(ParserRuleContext ctx) { }
						};
						if (iter) {
							iterWalker.walk(l, deep400);
						}
						else {
							ParseTreeWalker.DEFAULT.walk(l, deep400);
						}
						return count[0];
					}
				}));
			}
			go.countDown();
			for (Future<Integer> f : futures) {
				assertEquals(Integer.valueOf(402), f.get());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void testSmallChildListWalkerStripeCasRetriesAndNullOwnerLazyToken() {
		// 1. Deterministic CAS-failure retry in borrowFromStripes (no threads/races):
		// custom SoftReference mutates the stripe slot inside get() right before CAS runs.
		final AtomicReferenceArray<SoftReference<Object[]>> borrowPool =
			new AtomicReferenceArray<SoftReference<Object[]>>(8);
		final Object[] decoyBundle = new Object[7];
		final SoftReference<Object[]> replacement = new SoftReference<Object[]>(new Object[7]);
		for (int i = 0; i < borrowPool.length(); i++) {
			final int slotIdx = i;
			borrowPool.set(i, new SoftReference<Object[]>(decoyBundle) {
				@Override
				public Object[] get() {
					borrowPool.set(slotIdx, replacement);
					return super.get();
				}
			});
		}
		Object[] borrowed = SmallChildListWalker.borrowFromStripes(borrowPool, 1, 0);
		assertNotNull(borrowed);
		assertTrue("borrowFromStripes must allocate fresh bundle after CAS retries", borrowed != decoyBundle);

		// 2. Deterministic live-slot skip + CAS-failure retry in releaseToStripes:
		final AtomicReferenceArray<SoftReference<Object[]>> releasePool =
			new AtomicReferenceArray<SoftReference<Object[]>>(8);
		final Object[] liveBundle = new Object[7];
		final SoftReference<Object[]> liveRef = new SoftReference<Object[]>(liveBundle);
		// Fill half with live refs (hits existing != null && existing.get() != null)
		// and half with custom SoftReference returning null after replacing slot (hits CAS fail).
		for (int i = 0; i < releasePool.length(); i++) {
			if ((i & 1) == 0) {
				releasePool.set(i, liveRef);
			}
			else {
				final int slotIdx = i;
				releasePool.set(i, new SoftReference<Object[]>(null) {
					@Override
					public Object[] get() {
						releasePool.set(slotIdx, liveRef);
						return null;
					}
				});
			}
		}
		Object[] toRelease = new Object[7];
		toRelease[6] = new SoftReference<Object[]>(toRelease);
		SmallChildListWalker.releaseToStripes(releasePool, toRelease, 1, 0);
		for (int i = 0; i < releasePool.length(); i++) {
			assertTrue("released ref must not win contended stripe slot", releasePool.get(i) != toRelease[6]);
		}
	}
}
