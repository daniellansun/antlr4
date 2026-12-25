/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for Iteration 1 Parser/ATN/Walker optimizations:
 * {@link DefaultErrorStrategy} / {@link DefaultErrorStrategySupport} cold
 * recovery delegation hooks, {@link ATNStaticSummary#probeStateSync} parity,
 * {@link SmallChildList#materializeAllSlots()} owner clearing, and
 * {@link SmallChildListWalker} pooled iterative traversal edge cases.
 */
public class TestSwarmIter1ParserWalker {

	private static final class RecordingListener implements ParseTreeListener {
		final List<String> events = new ArrayList<>();

		@Override
		public void visitTerminal(TerminalNode node) {
			events.add("T:" + node.getText());
		}

		@Override
		public void visitErrorNode(ErrorNode node) {
			events.add("E:" + node.getText());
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

	private static final class CustomToken implements Token {
		private final int type;
		private final String text;

		CustomToken(int type, String text) {
			this.type = type;
			this.text = text;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
		@Override public int getTokenIndex() { return 0; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return text.length() - 1; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	private static final class CustomRuleNode implements RuleNode {
		private final ParserRuleContext ctx;
		private final List<ParseTree> children;

		CustomRuleNode(int state, ParseTree... children) {
			this.ctx = new ParserRuleContext(null, state);
			this.children = Arrays.asList(children);
		}

		@Override public RuleContext getRuleContext() { return ctx; }
		@Override public RuleNode getParent() { return null; }
		@Override public void setParent(RuleContext parent) { }
		@Override public Object getPayload() { return ctx; }
		@Override public ParseTree getChild(int i) { return i >= 0 && i < children.size() ? children.get(i) : null; }
		@Override public int getChildCount() { return children.size(); }
		@Override public String toStringTree(Parser parser) { return "custom"; }
		@Override public String toStringTree() { return "custom"; }
		@Override public String getText() { return "custom"; }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return null; }
	}

	private static ATN buildSingleRuleAtn(int maxTokenType, boolean nullable, boolean acceptEof, int... acceptedTokens) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicState dec = new BasicState();
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		dec.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(dec);
		start.addTransition(new EpsilonTransition(dec));
		for (int tok : acceptedTokens) {
			dec.addTransition(new AtomTransition(stop, tok));
		}
		if (acceptEof) {
			dec.addTransition(new AtomTransition(stop, Token.EOF));
		}
		if (nullable) {
			dec.addTransition(new EpsilonTransition(stop));
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	@Test
	public void testProbeStateSyncWordStridesOneTwoAndThreeNoEofBitCollision() {
		int[] maxTokens = { 10, 109, 170 };
		int[][] accepted = {
			{ 1, 7, 10 },
			{ 1, 63, 64, 65, 109 },
			{ 1, 63, 64, 127, 128, 170 }
		};
		for (int idx = 0; idx < maxTokens.length; idx++) {
			int maxTok = maxTokens[idx];
			int[] toks = accepted[idx];
			for (boolean nullable : new boolean[] { false, true }) {
				ATN atn = buildSingleRuleAtn(maxTok, nullable, true, toks);
				ATNStaticSummary summary = atn.getStaticSummary();
				assertNotNull(summary);
				assertEquals(idx + 1, summary.getWordStride());
				int decState = 2;
				int miss = nullable ? 0 : -1;

				// Cold call (stateNextBits == null) followed by warm calls
				assertEquals(1, summary.probeStateSync(decState, toks[0]));
				for (int tok : toks) {
					assertEquals("accepted tok=" + tok, 1, summary.probeStateSync(decState, tok));
				}
				assertEquals("EOF accepted", 1, summary.probeStateSync(decState, Token.EOF));
				// Critical: token == maxTok + 1 equals eofBit and MUST NOT falsely match EOF!
				assertEquals("eofBit numeric collision guard", miss, summary.probeStateSync(decState, maxTok + 1));
				assertEquals("token 0", miss, summary.probeStateSync(decState, 0));
				assertEquals("token -2", miss, summary.probeStateSync(decState, Token.EPSILON));
				assertEquals("unaccepted token 2", miss, summary.probeStateSync(decState, 2));
				if (maxTok >= 66) {
					assertEquals("unaccepted token 66", miss, summary.probeStateSync(decState, 66));
				}
				if (maxTok >= 129) {
					assertEquals("unaccepted token 129", miss, summary.probeStateSync(decState, 129));
				}
				assertEquals(-1, summary.probeStateSync(-1, toks[0]));
				assertEquals(-1, summary.probeStateSync(999, toks[0]));
			}
		}
	}

	@Test
	public void testDefaultErrorStrategySyncFastAndSupportHooks() {
		ATN atn = new ATN(ATNType.PARSER, 109);
		RuleStartState start0 = new RuleStartState();
		RuleStopState stop0 = new RuleStopState();
		BasicState invoke0 = new BasicState();
		BasicState follow0 = new BasicState();
		RuleStartState start1 = new RuleStartState();
		RuleStopState stop1 = new RuleStopState();
		BasicState dec1 = new BasicState();

		start0.ruleIndex = 0; stop0.ruleIndex = 0; invoke0.ruleIndex = 0; follow0.ruleIndex = 0;
		start1.ruleIndex = 1; stop1.ruleIndex = 1; dec1.ruleIndex = 1;
		start0.stopState = stop0;
		start1.stopState = stop1;
		atn.addState(start0);  // 0
		atn.addState(stop0);   // 1
		atn.addState(invoke0); // 2
		atn.addState(follow0); // 3
		atn.addState(start1);  // 4
		atn.addState(stop1);   // 5
		atn.addState(dec1);    // 6

		start0.addTransition(new EpsilonTransition(invoke0));
		invoke0.addTransition(new RuleTransition(start1, 1, 0, follow0));
		follow0.addTransition(new AtomTransition(stop0, 90));
		start1.addTransition(new EpsilonTransition(dec1));
		dec1.addTransition(new AtomTransition(stop1, 65));
		dec1.addTransition(new EpsilonTransition(stop1));
		atn.ruleToStartState = new RuleStartState[] { start0, start1 };
		atn.ruleToStopState = new RuleStopState[] { stop0, stop1 };

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(65, "tok65"),
			new CustomToken(90, "custom90"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		Parser p = new Parser(cts) {
			{
				_interp = new ParserATNSimulator(this, atn);
			}
			@Override @Deprecated public String[] getTokenNames() { return new String[110]; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "SyncTest.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		ParserRuleContext ctx0 = new ParserRuleContext(null, -1);
		ParserRuleContext ctx1 = new ParserRuleContext(ctx0, invoke0.stateNumber);
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);

		// Uncached LT(1) (cachedLT1 == null -> laOneSlow)
		cts.clearCachedLT1();
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		// Cached CommonToken LT(1)
		assertSame(toks.get(0), cts.LT(1));
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		// Advance to CustomToken (non-CommonToken cachedLT1) -> nullable dec1 records nextTokensContext
		cts.consume();
		assertSame(toks.get(1), cts.LT(1));
		assertEquals(90, des.syncFast(p));
		assertSame(ctx1, des.nextTokensContext);
		assertEquals(dec1.stateNumber, des.nextTokensState);
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		// getErrorRecoverySet via DefaultErrorStrategySupport (including findRecoveryStopToken override)
		assertTrue(des.getErrorRecoverySet(p).contains(90));
		final int[] stopHookCalls = new int[1];
		DefaultErrorStrategy customStop = new DefaultErrorStrategy() {
			@Override
			protected int findRecoveryStopToken(Parser recognizer, RuleContext ctx) {
				stopHookCalls[0]++;
				return 77;
			}
		};
		assertEquals(IntervalSet.of(77), customStop.getErrorRecoverySet(p));
		assertEquals(1, stopHookCalls[0]);

		// getMissingSymbol + constructToken override hook
		final boolean[] constructed = new boolean[1];
		DefaultErrorStrategy customMissing = new DefaultErrorStrategy() {
			@Override
			protected Token constructToken(TokenSource ts, int ttype, String text, Token cur) {
				constructed[0] = true;
				return super.constructToken(ts, ttype, text, cur);
			}
		};
		Token missing = customMissing.getMissingSymbol(p);
		assertTrue(constructed[0]);
		assertEquals(65, missing.getType());

		// BufferedTokenStream exact class fast path in syncFast & tryFastSync
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(toks));
		p.setInputStream(bts);
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		// Custom TokenStream subclass fallback (must invoke overridden LA(1))
		final int[] customLaCalls = new int[1];
		BufferedTokenStream customStream = new BufferedTokenStream(new ListTokenSource(toks)) {
			@Override
			public int LA(int i) {
				customLaCalls[0]++;
				return super.LA(i);
			}
		};
		p.setInputStream(customStream);
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));
		assertEquals(2, customLaCalls[0]);
	}

	@Test
	public void testMaterializeAllSlotsClearsOwnerAndRestoresOnNewRawToken() {
		int[] sizes = { 0, 1, 2, 3, 4, 8 };
		for (int n : sizes) {
			ParserRuleContext ctx = new ParserRuleContext(null, n);
			SmallChildList scl = new SmallChildList();
			scl.owner = ctx;
			ctx.children = scl;
			for (int i = 0; i < n; i++) {
				ctx.addRawTokenChild(new CommonToken(1, "t" + i));
			}
			assertSame(ctx, scl.owner);
			ctx.materializeAll();
			assertNull("owner cleared for size=" + n, scl.owner);
			for (int i = 0; i < n; i++) {
				ParseTree ch = ctx.getChild(i);
				assertTrue(ch instanceof TerminalNodeImpl);
				assertEquals("t" + i, ch.getText());
				assertSame(ctx, ch.getParent());
			}
			// Subsequent addRawTokenChild must restore owner and materialize cleanly
			ctx.addRawTokenChild(new CommonToken(2, "extra"));
			assertSame(ctx, scl.owner);
			ParseTree extra = ctx.getChild(n);
			assertTrue(extra instanceof TerminalNodeImpl);
			assertEquals("extra", extra.getText());
			assertSame(ctx, extra.getParent());
		}
	}

	@Test
	public void testNullChildDoesNotPrematurelyClearOwner() {
		for (boolean iterative : new boolean[] { false, true }) {
			ParserRuleContext ctx = new ParserRuleContext(null, 42);
			SmallChildList scl = new SmallChildList(ctx, null);
			ctx.children = scl;
			ctx.addRawTokenChild(new CommonToken(1, "hiddenAfterNull"));

			RecordingListener rec = new RecordingListener();
			if (iterative) {
				new IterativeParseTreeWalker().walk(rec, ctx);
			}
			else {
				ParseTreeWalker.DEFAULT.walk(rec, ctx);
			}
			assertEquals(Arrays.asList("enter:42", "exit:42"), rec.events);
			// Slot 1 was never visited due to null at slot 0 -> owner MUST still be set!
			assertSame(ctx, scl.owner);
			ParseTree slot1 = ctx.getChild(1);
			assertTrue(slot1 instanceof TerminalNodeImpl);
			assertEquals("hiddenAfterNull", slot1.getText());
			assertSame(ctx, slot1.getParent());
		}
	}

	@Test
	public void testDirectWalkClearsOwnerAfterFullScanAndMatchesSubclassWalker() {
		ParserRuleContext rootA = buildSizedTree();
		ParserRuleContext rootB = buildSizedTree();
		ParserRuleContext rootC = buildSizedTree();

		SubclassWalker ref = new SubclassWalker();
		RecordingListener refRec = new RecordingListener();
		ref.walk(refRec, rootA);
		assertTrue(ref.enters > 0);
		assertEquals(ref.enters, ref.exits);

		RecordingListener defRec = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(defRec, rootB);
		assertEquals(refRec.events, defRec.events);

		RecordingListener iterRec = new RecordingListener();
		new IterativeParseTreeWalker().walk(iterRec, rootC);
		assertEquals(refRec.events, iterRec.events);
		// Verify owner cleared on unmutated fully-walked SmallChildList nodes
		for (int i = 0; i < rootC.getChildCount(); i++) {
			ParseTree ch = rootC.getChild(i);
			if (ch instanceof ParserRuleContext && ((ParserRuleContext) ch).children instanceof SmallChildList) {
				assertNull(((SmallChildList) ((ParserRuleContext) ch).children).owner);
			}
		}

		// Second walk on already-materialized trees
		RecordingListener defRec2 = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(defRec2, rootB);
		assertEquals(refRec.events, defRec2.events);
	}

	private static ParserRuleContext buildSizedTree() {
		ParserRuleContext root = new ParserRuleContext(null, 100);
		// s=0
		root.addChild(new ParserRuleContext(root, 0));
		// s=1 (raw token)
		ParserRuleContext s1 = new ParserRuleContext(root, 1);
		s1.addRawTokenChild(new CommonToken(1, "a"));
		root.addChild(s1);
		// s=2 (rule + error)
		ParserRuleContext s2 = new ParserRuleContext(root, 2);
		s2.addChild(new ParserRuleContext(s2, 20));
		s2.addErrorNode(new ErrorNodeImpl(new CommonToken(2, "err")));
		root.addChild(s2);
		// s=3 (custom token + terminal + rule)
		ParserRuleContext s3 = new ParserRuleContext(root, 3);
		s3.addRawTokenChild(new CustomToken(1, "ct"));
		s3.addChild(new TerminalNodeImpl(new CommonToken(1, "tn")));
		s3.addChild(new ParserRuleContext(s3, 30));
		root.addChild(s3);
		// s=6 (tail array)
		ParserRuleContext s6 = new ParserRuleContext(root, 6);
		for (int i = 0; i < 6; i++) {
			if (i == 3) {
				s6.addChild(new ParserRuleContext(s6, 60));
			}
			else {
				s6.addRawTokenChild(new CommonToken(1, "x" + i));
			}
		}
		root.addChild(s6);
		// CustomRuleNode child
		root.addAnyChild(new CustomRuleNode(77,
			new TerminalNodeImpl(new CommonToken(1, "cr")),
			new ErrorNodeImpl(new CommonToken(2, "cre"))));
		return root;
	}

	@Test
	public void testMidWalkMutationsAcrossAllSmallChildListSizes() {
		int[] initialSizes = { 1, 2, 3, 5 };
		for (int initSize : initialSizes) {
			for (boolean iterative : new boolean[] { false, true }) {
				final ParserRuleContext root = new ParserRuleContext(null, initSize);
				for (int i = 0; i < initSize; i++) {
					root.addRawTokenChild(new CommonToken(1, "t" + i));
				}
				final List<String> seen = new ArrayList<>();
				ParseTreeListener mutating = new ParseTreeListener() {
					@Override
					public void visitTerminal(TerminalNode node) {
						seen.add(node.getText());
						if (("t" + (initSize - 1)).equals(node.getText())) {
							root.addRawTokenChild(new CommonToken(1, "added"));
						}
					}
					@Override public void visitErrorNode(ErrorNode node) { }
					@Override public void enterEveryRule(ParserRuleContext ctx) { }
					@Override public void exitEveryRule(ParserRuleContext ctx) { }
				};
				if (iterative) {
					new IterativeParseTreeWalker().walk(mutating, root);
				}
				else {
					ParseTreeWalker.DEFAULT.walk(mutating, root);
				}
				assertEquals(initSize + 1, seen.size());
				assertEquals("added", seen.get(initSize));
			}
		}
	}

	@Test
	public void testIterativeWalkerReentrancyExceptionSafetyAndDeepOversizedTrim() throws Exception {
		// 1. Re-entrant walkIterative inside listener callback (verifies detach-on-borrow pool)
		final ParserRuleContext outer = new ParserRuleContext(null, 1);
		outer.addRawTokenChild(new CommonToken(1, "outerA"));
		outer.addRawTokenChild(new CommonToken(1, "outerB"));
		final ParserRuleContext inner = new ParserRuleContext(null, 2);
		inner.addRawTokenChild(new CommonToken(1, "innerX"));
		final List<String> trace = new ArrayList<>();
		final IterativeParseTreeWalker iterWalker = new IterativeParseTreeWalker();
		iterWalker.walk(new ParseTreeListener() {
			@Override
			public void visitTerminal(TerminalNode node) {
				trace.add(node.getText());
				if ("outerA".equals(node.getText())) {
					iterWalker.walk(new ParseTreeListener() {
						@Override public void visitTerminal(TerminalNode n) { trace.add(n.getText()); }
						@Override public void visitErrorNode(ErrorNode n) { }
						@Override public void enterEveryRule(ParserRuleContext c) { }
						@Override public void exitEveryRule(ParserRuleContext c) { }
					}, inner);
				}
			}
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, outer);
		assertEquals(Arrays.asList("outerA", "innerX", "outerB"), trace);

		// 2. Exception thrown mid-walk leaves pool clean for subsequent walk
		final ParserRuleContext deep = new ParserRuleContext(null, 0);
		ParserRuleContext cur = deep;
		for (int i = 1; i <= 400; i++) {
			ParserRuleContext next = new ParserRuleContext(cur, i);
			cur.addChild(next);
			cur = next;
		}
		cur.addRawTokenChild(new CommonToken(1, "leaf"));
		try {
			iterWalker.walk(new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode node) { }
				@Override public void visitErrorNode(ErrorNode node) { }
				@Override public void enterEveryRule(ParserRuleContext ctx) {
					if (ctx.invokingState == 120) {
						throw new IllegalStateException("boom");
					}
				}
				@Override public void exitEveryRule(ParserRuleContext ctx) { }
			}, deep);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("boom", expected.getMessage());
		}

		// 3. Subsequent deep walk (> MAX_POOLED_STACK_CAPACITY) + concurrent 4-thread walk
		deep.materializeAll();
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int t = 0; t < 4; t++) {
				final boolean iter = (t & 1) != 0;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						final int[] count = new int[1];
						ParseTreeListener l = new ParseTreeListener() {
							@Override public void visitTerminal(TerminalNode node) { count[0]++; }
							@Override public void visitErrorNode(ErrorNode node) { }
							@Override public void enterEveryRule(ParserRuleContext ctx) { count[0]++; }
							@Override public void exitEveryRule(ParserRuleContext ctx) { }
						};
						if (iter) {
							iterWalker.walk(l, deep);
						}
						else {
							ParseTreeWalker.DEFAULT.walk(l, deep);
						}
						return count[0];
					}
				}));
			}
			for (Future<Integer> f : futures) {
				assertEquals(Integer.valueOf(402), f.get());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}
}
