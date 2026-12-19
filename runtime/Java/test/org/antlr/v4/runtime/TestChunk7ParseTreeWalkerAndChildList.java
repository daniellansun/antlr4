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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive unit tests for Chunk 7 {@code W1} ({@link ParseTreeWalker}
 * hybrid recursion + iterative spill + null-child-0 {@code exitRule} fix +
 * {@link IterativeParseTreeWalker}), {@code W2} (split {@link SmallChildList} /
 * {@link LazyTerminalChildList} accessors + {@link ParserRuleContext#materializeAll()}),
 * and {@code W3a} ({@code SmallChildList.addFast} inline {@code s == 2} and
 * {@code addRawTokenChildNonEmpty}).
 */
public class TestChunk7ParseTreeWalkerAndChildList {

	private static final class RecordingListener implements ParseTreeListener {
		final List<String> events = new ArrayList<>();

		@Override
		public void visitTerminal(TerminalNode node) {
			events.add("T:" + node.getSymbol().getText());
		}

		@Override
		public void visitErrorNode(ErrorNode node) {
			events.add("E:" + node.getSymbol().getText());
		}

		@Override
		public void enterEveryRule(ParserRuleContext ctx) {
			events.add("enter:" + ctx.invokingState);
		}

		@Override
		public void exitEveryRule(ParserRuleContext ctx) {
			events.add("exit:" + ctx.invokingState);
		}
	}

	private static final class CustomTerminalNode implements TerminalNode {
		private final Token sym;
		private RuleNode parent;

		CustomTerminalNode(Token sym) { this.sym = sym; }
		@Override public Token getSymbol() { return sym; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext parent) { this.parent = parent; }
		@Override public Token getPayload() { return sym; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return sym.getText(); }
		@Override public String toStringTree(Parser parser) { return sym.getText(); }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitTerminal(this); }
		@Override public String getText() { return sym.getText(); }
	}

	private static final class CustomErrorNode implements ErrorNode {
		private final Token sym;
		private RuleNode parent;

		CustomErrorNode(Token sym) { this.sym = sym; }
		@Override public Token getSymbol() { return sym; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext parent) { this.parent = parent; }
		@Override public Token getPayload() { return sym; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return sym.getText(); }
		@Override public String toStringTree(Parser parser) { return sym.getText(); }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitErrorNode(this); }
		@Override public String getText() { return sym.getText(); }
	}

	private static final class CustomRuleNode implements RuleNode {
		private final ParserRuleContext ctx;
		private final List<ParseTree> kids;
		private RuleNode parent;

		CustomRuleNode(int id, ParseTree... kids) {
			this.ctx = new ParserRuleContext(null, id);
			this.kids = new ArrayList<>(Arrays.asList(kids));
		}

		@Override public RuleContext getRuleContext() { return ctx; }
		@Override public RuleNode getParent() { return parent; }
		@Override public void setParent(RuleContext parent) { this.parent = parent; }
		@Override public Object getPayload() { return ctx; }
		@Override public ParseTree getChild(int i) { return i >= 0 && i < kids.size() ? kids.get(i) : null; }
		@Override public int getChildCount() { return kids.size(); }
		@Override public String toStringTree() { return "custom"; }
		@Override public String toStringTree(Parser parser) { return "custom"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitChildren(this); }
		@Override public String getText() { return "custom"; }
	}

	private static final class CustomToken extends CommonToken {
		private static final long serialVersionUID = 1L;
		CustomToken(int type, String text) { super(type, text); }
	}

	private static final class TokenParseTree extends CommonToken implements ParseTree {
		private static final long serialVersionUID = 1L;
		TokenParseTree(int type, String text) { super(type, text); }
		@Override public ParseTree getParent() { return null; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public Object getPayload() { return this; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public String toStringTree() { return getText(); }
		@Override public String toStringTree(Parser parser) { return getText(); }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return null; }
	}

	@Test
	public void testW1MixedTreeDispatchParityAndErrorBeforeTerminal() {
		ParserRuleContext root = new ParserRuleContext(null, 1);
		ParserRuleContext emptyChild = new ParserRuleContext(root, 2);
		ParserRuleContext singleChild = new ParserRuleContext(root, 3);
		singleChild.addRawTokenChild(new CommonToken(1, "tokA"));

		ParserRuleContext errorFirst = new ParserRuleContext(root, 30);
		errorFirst.addErrorNode(new ErrorNodeImpl(new CommonToken(8, "errFirst")));

		ParserRuleContext multiChild = new ParserRuleContext(root, 4);
		multiChild.addRawTokenChild(new CommonToken(2, "tokB"));
		multiChild.addErrorNode(new ErrorNodeImpl(new CommonToken(3, "err1")));
		multiChild.addAnyChild(new CustomTerminalNode(new CommonToken(4, "ctok")));
		multiChild.addAnyChild(new CustomErrorNode(new CommonToken(5, "cerr")));

		CustomRuleNode customRule = new CustomRuleNode(5,
			new TerminalNodeImpl(new CommonToken(6, "inCustom")),
			new ParserRuleContext(null, 6),
			new ErrorNodeImpl(new CommonToken(7, "errInCustom")));

		root.addChild(emptyChild);
		root.addChild(singleChild);
		root.addChild(errorFirst);
		root.addChild(multiChild);
		root.addAnyChild(customRule);

		RecordingListener recHybrid = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(recHybrid, root);

		RecordingListener recIter = new RecordingListener();
		new IterativeParseTreeWalker().walk(recIter, root);

		assertEquals(recHybrid.events, recIter.events);
		assertEquals(Arrays.asList(
			"enter:1",
			"enter:2", "exit:2",
			"enter:3", "T:tokA", "exit:3",
			"enter:30", "E:errFirst", "exit:30",
			"enter:4", "T:tokB", "E:err1", "T:ctok", "E:cerr", "exit:4",
			"enter:5", "T:inCustom", "enter:6", "exit:6", "E:errInCustom", "exit:5",
			"exit:1"
		), recHybrid.events);

		// Root edge cases: null, TerminalNodeImpl, ErrorNodeImpl, CustomTerminalNode, CustomErrorNode, CustomRuleNode
		RecordingListener rootsH = new RecordingListener();
		RecordingListener rootsI = new RecordingListener();
		ParseTree[] edgeRoots = new ParseTree[] {
			null,
			new TerminalNodeImpl(new CommonToken(1, "rt")),
			new ErrorNodeImpl(new CommonToken(2, "re")),
			new CustomTerminalNode(new CommonToken(3, "rct")),
			new CustomErrorNode(new CommonToken(4, "rce")),
			new CustomRuleNode(9)
		};
		IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();
		for (ParseTree er : edgeRoots) {
			ParseTreeWalker.DEFAULT.walk(rootsH, er);
			iterWalker.walk(rootsI, er);
		}
		assertEquals(rootsH.events, rootsI.events);
		assertEquals(Arrays.asList("T:rt", "E:re", "T:rct", "E:rce", "enter:9", "exit:9"), rootsH.events);
	}

	@Test
	public void testW1NullChildZeroAndNullChildLaterAlwaysFireMatchingExitRule() {
		// Parent -> childWithNull0 (children = [null, tok]) AND childWithNull1 (children = [tok, null, tok2])
		// AND customRuleWithNull (children = [null])
		ParserRuleContext root = new ParserRuleContext(null, 10);
		ParserRuleContext null0 = new ParserRuleContext(root, 11);
		null0.children = new ArrayList<>(Arrays.<ParseTree>asList(null, new TerminalNodeImpl(new CommonToken(1, "skip"))));
		ParserRuleContext null1 = new ParserRuleContext(root, 12);
		null1.children = new ArrayList<>(Arrays.<ParseTree>asList(
			new TerminalNodeImpl(new CommonToken(1, "ok")),
			null,
			new TerminalNodeImpl(new CommonToken(2, "skip2"))));
		CustomRuleNode customNull = new CustomRuleNode(13, (ParseTree) null);

		root.addChild(null0);
		root.addChild(null1);
		root.addAnyChild(customNull);

		RecordingListener recH = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(recH, root);
		RecordingListener recI = new RecordingListener();
		new IterativeParseTreeWalker().walk(recI, root);

		assertEquals(recH.events, recI.events);
		assertEquals(Arrays.asList(
			"enter:10",
			"enter:11", "exit:11",
			"enter:12", "T:ok", "exit:12",
			"enter:13", "exit:13",
			"exit:10"
		), recH.events);
	}

	@Test
	public void testW1DynamicChildMutationDuringEnterRuleAndSubclassOverrideSafety() {
		// Listener mutates node children during enterEveryRule
		final ParserRuleContext root = new ParserRuleContext(null, 1);
		final List<String> trace = new ArrayList<>();
		ParseTreeListener mutating = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { trace.add("T:" + node.getText()); }
			@Override public void visitErrorNode(ErrorNode node) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {
				trace.add("enter:" + ctx.invokingState);
				if (ctx.invokingState == 1 && ctx.getChildCount() == 0) {
					ctx.addChild(new TerminalNodeImpl(new CommonToken(1, "added"), ctx));
				}
			}
			@Override public void exitEveryRule(ParserRuleContext ctx) { trace.add("exit:" + ctx.invokingState); }
		};
		ParseTreeWalker.DEFAULT.walk(mutating, root);
		assertEquals(Arrays.asList("enter:1", "T:added", "exit:1"), trace);

		// Same dynamic child mutation on IterativeParseTreeWalker
		final ParserRuleContext rootIter = new ParserRuleContext(null, 1);
		trace.clear();
		new IterativeParseTreeWalker().walk(mutating, rootIter);
		assertEquals(Arrays.asList("enter:1", "T:added", "exit:1"), trace);

		// Subclass overriding walk + enterRule/exitRule must NOT re-invoke overridden walk() at any depth
		final AtomicInteger walkCalls = new AtomicInteger();
		final AtomicInteger enterCalls = new AtomicInteger();
		final AtomicInteger exitCalls = new AtomicInteger();
		ParseTreeWalker sub = new ParseTreeWalker() {
			@Override public void walk(ParseTreeListener listener, ParseTree t) {
				walkCalls.incrementAndGet();
				super.walk(listener, t);
			}
			@Override protected void enterRule(ParseTreeListener listener, RuleNode r) {
				enterCalls.incrementAndGet();
				super.enterRule(listener, r);
			}
			@Override protected void exitRule(ParseTreeListener listener, RuleNode r) {
				exitCalls.incrementAndGet();
				super.exitRule(listener, r);
			}
		};
		// Depth 70 crosses MAX_RECURSION_DEPTH = 64 boundary
		ParserRuleContext chainRoot = buildDeepChain(70);
		sub.walk(new RecordingListener(), chainRoot);
		assertEquals("walk() must not re-enter itself recursively", 1, walkCalls.get());
		assertEquals(71, enterCalls.get());
		assertEquals(71, exitCalls.get());
	}

	@Test
	public void testW1DeepTree20000Under256kStackAndBoundarySpillParity() throws Exception {
		// 1. Exact parity across depth 75 including CustomRuleNode right at depth 64 spill boundary
		ParserRuleContext deepWithCustom = buildDeepChain(63);
		ParserRuleContext tail = deepWithCustom;
		while (tail.getChildCount() > 0 && tail.getChild(0) instanceof ParserRuleContext) {
			tail = (ParserRuleContext) tail.getChild(0);
		}
		tail.addAnyChild(new CustomRuleNode(999, new TerminalNodeImpl(new CommonToken(1, "deepLeaf"))));

		RecordingListener recH = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(recH, deepWithCustom);
		RecordingListener recI = new RecordingListener();
		new IterativeParseTreeWalker().walk(recI, deepWithCustom);
		assertEquals(recH.events, recI.events);

		// 2. Depth 20,000 tree under a 256 KiB native thread stack (-Xss256k equivalent)
		final int depth = 20_000;
		final ParserRuleContext root = buildDeepChain(depth);
		final AtomicInteger entered = new AtomicInteger();
		final AtomicInteger exited = new AtomicInteger();
		final AtomicInteger terminals = new AtomicInteger();
		final AtomicReference<Throwable> err = new AtomicReference<>();

		Thread t = new Thread(null, new Runnable() {
			@Override
			public void run() {
				try {
					ParseTreeListener counter = new ParseTreeListener() {
						@Override public void visitTerminal(TerminalNode node) { terminals.incrementAndGet(); }
						@Override public void visitErrorNode(ErrorNode node) {}
						@Override public void enterEveryRule(ParserRuleContext ctx) { entered.incrementAndGet(); }
						@Override public void exitEveryRule(ParserRuleContext ctx) { exited.incrementAndGet(); }
					};
					ParseTreeWalker.DEFAULT.walk(counter, root);
					new IterativeParseTreeWalker().walk(counter, root);
				}
				catch (Throwable ex) {
					err.set(ex);
				}
			}
		}, "walker-256k-stack", 256 * 1024);
		t.start();
		t.join(15_000L);
		assertFalse("Worker thread timed out", t.isAlive());
		assertNull("Unexpected failure under 256 KiB stack: " + err.get(), err.get());
		assertEquals((depth + 1) * 2, entered.get());
		assertEquals((depth + 1) * 2, exited.get());
		assertEquals(2, terminals.get());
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
	public void testW2AndW3aSplitChildListAccessorsAndAddFastAndRawTokenPaths() {
		// 1. Plain SmallChildList: sizes 0 -> 1 -> 2 -> 3 -> 4 -> 5 -> 6 (inline s==2 and growth)
		SmallChildList plain = new SmallChildList();
		assertNull(plain.getOrNull(0));
		assertNull(plain.getOrNull(-1));
		try {
			plain.get(0);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		ParserRuleContext[] rules = new ParserRuleContext[6];
		for (int i = 0; i < rules.length; i++) {
			rules[i] = new ParserRuleContext(null, i);
			plain.addFast(rules[i]); // exercises s==0 addSlow, s==1, inline s==2, s==3,4,5,6 growAndAdd
			assertEquals(i + 1, plain.size());
			for (int k = 0; k <= i; k++) {
				assertSame(rules[k], plain.getOrNull(k));
				assertSame(rules[k], plain.get(k));
			}
			assertNull(plain.getOrNull(i + 1));
			assertNull(plain.getOrNull(-1));
		}

		// 2. LazyTerminalChildList: mixed ParserRuleContext, raw CommonToken, custom Token, null, materialized TerminalNodeImpl
		ParserRuleContext ctx = new ParserRuleContext(null, 100);
		assertEquals(0, ctx.getChildCount());
		assertNull(ctx.getChild(0));
		assertNull(ctx.getChild(-1));

		// First raw CommonToken -> SmallChildList with owner set (s==1)
		CommonToken t0 = new CommonToken(1, "t0");
		ctx.addRawTokenChild(t0);
		assertEquals(1, ctx.getChildCount());
		assertSame(SmallChildList.class, ctx.children.getClass());
		assertSame(ctx, ((SmallChildList) ctx.children).owner);
		// Second raw CommonToken -> addRawTokenChildNonEmpty fast path (s==2)
		CommonToken t1 = new CommonToken(2, "t1");
		ctx.addRawTokenChild(t1);
		// Third: ParserRuleContext child (s==3, triggers inline s==2 Object[4] allocation)
		ParserRuleContext subRule = new ParserRuleContext(ctx, 101);
		ctx.addChild(subRule);
		// Fourth: custom non-CommonToken Token (hits materializeOrResolveSlot raw instanceof Token path)
		CustomToken customTok = new CustomToken(3, "custom");
		ctx.addRawTokenChild(customTok);
		// Fifth: null Token (hits addRawTokenChild t==null slow path)
		ctx.addRawTokenChild(null);
		// Sixth: Token implementing ParseTree (hits addRawTokenChildSlow t instanceof ParseTree path)
		ctx.addRawTokenChild(new TokenParseTree(4, "tpt"));

		assertEquals(6, ctx.getChildCount());
		assertNull(ctx.getChild(-1));
		assertNull(ctx.getChild(6));

		// Check getOrNull + get identity & materialization across slots 0, 1, 2 (rule), 3 (custom token), 4, 5
		ParseTree g0a = ctx.getChild(0);
		ParseTree g0b = ctx.children.get(0);
		assertSame(g0a, g0b);
		assertTrue(g0a instanceof TerminalNodeImpl);
		assertSame(t0, ((TerminalNodeImpl) g0a).getSymbol());
		assertSame(ctx, g0a.getParent());

		ParseTree g1a = ctx.children.get(1);
		ParseTree g1b = ctx.getChild(1);
		assertSame(g1a, g1b);
		assertSame(t1, ((TerminalNodeImpl) g1a).getSymbol());

		assertSame(subRule, ctx.getChild(2));
		assertSame(subRule, ctx.children.get(2));

		ParseTree g3a = ctx.getChild(3);
		ParseTree g3b = ctx.children.get(3);
		assertSame(g3a, g3b);
		assertSame(customTok, ((TerminalNodeImpl) g3a).getSymbol());

		assertTrue(ctx.getChild(4) instanceof TerminalNodeImpl);
		assertNull(((TerminalNodeImpl) ctx.getChild(4)).getSymbol());
		assertTrue(ctx.getChild(5) instanceof TerminalNodeImpl);

		try {
			ctx.children.get(99);
			fail("Expected IndexOutOfBoundsException on LazyTerminalChildList.get");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}

		// 3. Rule-first SmallChildList switches owner in place when first raw token arrives
		ParserRuleContext conv = new ParserRuleContext(null, 200);
		conv.addChild(new ParserRuleContext(conv, 201));
		assertSame(SmallChildList.class, conv.children.getClass());
		assertNull(((SmallChildList) conv.children).owner);
		conv.addRawTokenChild(new CommonToken(5, "afterRule"));
		assertSame(SmallChildList.class, conv.children.getClass());
		assertSame(conv, ((SmallChildList) conv.children).owner);
		assertEquals(2, conv.getChildCount());
		// Materialize slot 1 (s == 2 branch inside materializeOrResolveSlot!)
		ParseTree second = conv.getChild(1);
		assertTrue(second instanceof TerminalNodeImpl);
		assertEquals("afterRule", second.getText());
		assertSame(second, conv.getChild(1));

		// 4. Custom non-SmallChildList List<ParseTree> (getChildSlow & getChildCount slow path)
		ParserRuleContext customListCtx = new ParserRuleContext(null, 300);
		customListCtx.children = new ArrayList<>();
		customListCtx.addRawTokenChild(new CommonToken(6, "inArrayList"));
		assertEquals(1, customListCtx.getChildCount());
		assertEquals("inArrayList", customListCtx.getChild(0).getText());
		assertNull(customListCtx.getChild(-1));
		assertNull(customListCtx.getChild(1));
	}

	@Test
	public void testW2MaterializeAllSubtreeAndConcurrentReadSafety() throws Exception {
		ParserRuleContext root = new ParserRuleContext(null, 1);

		// Empty owned SmallChildList (s == 0)
		ParserRuleContext emptyLazy = new ParserRuleContext(root, 2);
		SmallChildList emptyOwned = new SmallChildList();
		emptyOwned.owner = emptyLazy;
		emptyLazy.children = emptyOwned;

		// Size 1 LazyTerminalChildList
		ParserRuleContext lazy1 = new ParserRuleContext(root, 3);
		lazy1.addRawTokenChild(new CommonToken(1, "one"));

		// Size 2 LazyTerminalChildList
		ParserRuleContext lazy2 = new ParserRuleContext(root, 4);
		lazy2.addRawTokenChild(new CommonToken(2, "twoA"));
		lazy2.addRawTokenChild(new CommonToken(3, "twoB"));

		// Size 4 LazyTerminalChildList mixing raw tokens, nested rule, and already-materialized node
		ParserRuleContext lazy4 = new ParserRuleContext(root, 5);
		lazy4.addRawTokenChild(new CommonToken(4, "fourA"));
		ParserRuleContext nested = new ParserRuleContext(lazy4, 6);
		nested.addRawTokenChild(new CommonToken(5, "deep"));
		lazy4.addChild(nested);
		lazy4.addRawTokenChild(new CommonToken(6, "fourC"));
		lazy4.addChild(new TerminalNodeImpl(new CommonToken(7, "alreadyMat"), lazy4));

		// Custom ArrayList holding a child rule with raw token
		ParserRuleContext arrParent = new ParserRuleContext(root, 7);
		arrParent.children = new ArrayList<>();
		ParserRuleContext underArr = new ParserRuleContext(arrParent, 8);
		underArr.addRawTokenChild(new CommonToken(8, "underArrTok"));
		arrParent.children.add(underArr);
		arrParent.children.add(new TerminalNodeImpl(new CommonToken(9, "arrLeaf"), arrParent));

		// Custom RuleNode containing a nested ParserRuleContext with an unmaterialized raw token (m4)
		ParserRuleContext underCustomRule = new ParserRuleContext(null, 10);
		underCustomRule.addRawTokenChild(new CommonToken(10, "underCustomRuleTok"));
		CustomRuleNode embeddedCustomRule = new CustomRuleNode(11, underCustomRule);

		// Null children node
		ParserRuleContext nullKids = new ParserRuleContext(root, 9);

		root.addChild(emptyLazy);
		root.addChild(lazy1);
		root.addChild(lazy2);
		root.addChild(lazy4);
		root.addChild(arrParent);
		root.addAnyChild(embeddedCustomRule);
		root.addChild(nullKids);

		// Materialize entire subtree in one call
		root.materializeAll();

		// Assert zero unmaterialized raw Token slots remain anywhere (including inside custom RuleNode)!
		assertNoRawTokens(lazy1);
		assertNoRawTokens(lazy2);
		assertNoRawTokens(lazy4);
		assertNoRawTokens(nested);
		assertNoRawTokens(underArr);
		assertNoRawTokens(underCustomRule);

		// Verify concurrent read-only walks across 4 threads produce identical traces
		final RecordingListener expected = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(expected, root);

		final CountDownLatch go = new CountDownLatch(1);
		final AtomicReference<Throwable> failure = new AtomicReference<>();
		Thread[] readers = new Thread[4];
		for (int i = 0; i < readers.length; i++) {
			readers[i] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						go.await();
						for (int k = 0; k < 50; k++) {
							RecordingListener rec = new RecordingListener();
							ParseTreeWalker.DEFAULT.walk(rec, root);
							assertEquals(expected.events, rec.events);
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			});
			readers[i].start();
		}
		go.countDown();
		for (Thread r : readers) {
			r.join(10_000L);
			assertFalse("Reader thread timed out", r.isAlive());
		}
		assertNull(failure.get());
		assertFalse(expected.events.isEmpty());
	}

	private static void assertNoRawTokens(ParserRuleContext ctx) {
		SmallChildList scl = (SmallChildList) ctx.children;
		int n = scl.size();
		for (int i = 0; i < n; i++) {
			Object raw = scl.rawGet(i, n);
			assertFalse("Unmaterialized raw Token remained at slot " + i, raw instanceof Token);
			if (raw instanceof TerminalNodeImpl) {
				assertSame(ctx, ((TerminalNodeImpl) raw).getParent());
			}
		}
	}
}
