/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Iteration 2 optimizations: {@link SmallChildListWalker}
 * direct-slot {@link ParseTreeWalker} / {@link IterativeParseTreeWalker}
 * dispatch, {@link ATNStaticSummary#probeStateSync(int, int)}, and
 * {@link Parser} {@code _syncSlow}/{@code _syncLaSlow}/{@code _matchOpt}/
 * {@code _matchStar} core paths.
 */
public class TestIter2WalkerAndParserCore {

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

	private static final class CustomGetChildContext extends ParserRuleContext {
		private final List<ParseTree> virtualChildren;

		CustomGetChildContext(int state, List<ParseTree> virtualChildren) {
			super(null, state);
			this.virtualChildren = virtualChildren;
		}

		@Override
		public int getChildCount() {
			return virtualChildren.size();
		}

		@Override
		public ParseTree getChild(int i) {
			return virtualChildren.get(i);
		}
	}

	private static final class CustomRuleContextRedirect extends ParserRuleContext {
		private final ParserRuleContext target;

		CustomRuleContextRedirect(int state, ParserRuleContext target) {
			super(null, state);
			this.target = target;
		}

		@Override
		public RuleContext getRuleContext() {
			return target;
		}
	}

	private static final class CustomWalker extends ParseTreeWalker {
		int customEnters;
		int customExits;

		@Override
		protected void enterRule(ParseTreeListener listener, RuleNode r) {
			customEnters++;
			super.enterRule(listener, r);
		}

		@Override
		protected void exitRule(ParseTreeListener listener, RuleNode r) {
			customExits++;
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

	private static final class CustomTerminalNode implements TerminalNode {
		private final Token sym;

		CustomTerminalNode(Token sym) {
			this.sym = sym;
		}

		@Override public Token getSymbol() { return sym; }
		@Override public RuleNode getParent() { return null; }
		@Override public void setParent(RuleContext parent) { }
		@Override public Object getPayload() { return sym; }
		@Override public ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree(Parser parser) { return sym.getText(); }
		@Override public String toStringTree() { return sym.getText(); }
		@Override public String getText() { return sym.getText(); }
		@Override public Interval getSourceInterval() { return Interval.INVALID; }
		@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitTerminal(this); }
	}

	private static ParserRuleContext buildDiverseTree() {
		ParserRuleContext root = new ParserRuleContext(null, 1);
		// Child 0: 0-child rule
		ParserRuleContext empty = new ParserRuleContext(root, 10);
		root.addChild(empty);
		// Child 1: 1-child raw CommonToken
		ParserRuleContext one = new ParserRuleContext(root, 11);
		one.addRawTokenChild(new CommonToken(1, "tok1"));
		root.addChild(one);
		// Child 2: 2-child (ErrorNodeImpl + TerminalNodeImpl)
		ParserRuleContext two = new ParserRuleContext(root, 12);
		two.addErrorNode(new ErrorNodeImpl(new CommonToken(2, "err2")));
		two.addChild(new TerminalNodeImpl(new CommonToken(1, "term2")));
		root.addChild(two);
		// Child 3: 3-child (raw CommonToken + custom Token + custom TerminalNode)
		ParserRuleContext three = new ParserRuleContext(root, 13);
		three.addRawTokenChild(new CommonToken(1, "raw3a"));
		three.addRawTokenChild(new CustomToken(1, "ctok3b"));
		three.addChild(new CustomTerminalNode(new CommonToken(1, "cterm3c")));
		root.addChild(three);
		// Child 4: 8-child tail array (size >= 4)
		ParserRuleContext eight = new ParserRuleContext(root, 14);
		for (int i = 0; i < 8; i++) {
			eight.addRawTokenChild(new CommonToken(1, "t" + i));
		}
		root.addChild(eight);
		// Child 5: ArrayList children
		ParserRuleContext arrList = new ParserRuleContext(root, 15);
		arrList.children = new ArrayList<ParseTree>(Arrays.asList(
			new TerminalNodeImpl(new CommonToken(1, "arrA")),
			new ErrorNodeImpl(new CommonToken(2, "arrErr"))
		));
		root.addChild(arrList);
		// Child 6: custom getChild override
		CustomGetChildContext customGet = new CustomGetChildContext(16,
			Collections.<ParseTree>singletonList(new TerminalNodeImpl(new CommonToken(1, "virt"))));
		root.addChild(customGet);
		// Child 7: custom getRuleContext redirect
		ParserRuleContext redirected = new ParserRuleContext(null, 99);
		CustomRuleContextRedirect redirNode = new CustomRuleContextRedirect(17, redirected);
		redirNode.addRawTokenChild(new CommonToken(1, "redirLeaf"));
		root.addChild(redirNode);
		return root;
	}

	@Test
	public void testSmallChildListWalkerMatchesCustomSubclassAndIterative() {
		ParserRuleContext treeA = buildDiverseTree();
		ParserRuleContext treeB = buildDiverseTree();
		ParserRuleContext treeC = buildDiverseTree();

		CustomWalker refWalker = new CustomWalker();
		RecordingListener refRec = new RecordingListener();
		refWalker.walk(refRec, treeA);
		assertTrue(refWalker.customEnters > 0);
		assertEquals(refWalker.customEnters, refWalker.customExits);

		RecordingListener fastRec = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(fastRec, treeB);
		assertEquals(refRec.events, fastRec.events);

		RecordingListener iterRec = new RecordingListener();
		new IterativeParseTreeWalker().walk(iterRec, treeC);
		assertEquals(refRec.events, iterRec.events);

		// Second walk on already-materialized treeB must produce identical events
		RecordingListener fastRec2 = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(fastRec2, treeB);
		assertEquals(refRec.events, fastRec2.events);
	}

	@Test
	public void testWalkerHandlesNullChildAndDynamicMutationMidWalk() {
		// Null child stops iteration identically to baseline ParseTreeWalker
		for (boolean iterative : new boolean[] { false, true }) {
			ParserRuleContext nullAt0 = new ParserRuleContext(null, 1);
			nullAt0.children = new SmallChildList(nullAt0, null);
			nullAt0.children.add(new TerminalNodeImpl(new CommonToken(1, "unreachable")));
			RecordingListener rec0 = new RecordingListener();
			if (iterative) {
				new IterativeParseTreeWalker().walk(rec0, nullAt0);
			}
			else {
				ParseTreeWalker.DEFAULT.walk(rec0, nullAt0);
			}
			assertEquals(Arrays.asList("enter:1", "exit:1"), rec0.events);

			ParserRuleContext nullAt2 = new ParserRuleContext(null, 2);
			nullAt2.addRawTokenChild(new CommonToken(1, "a"));
			nullAt2.addRawTokenChild(new CommonToken(1, "b"));
			nullAt2.children.add(null);
			nullAt2.children.add(new TerminalNodeImpl(new CommonToken(1, "afterNull")));
			RecordingListener rec2 = new RecordingListener();
			if (iterative) {
				new IterativeParseTreeWalker().walk(rec2, nullAt2);
			}
			else {
				ParseTreeWalker.DEFAULT.walk(rec2, nullAt2);
			}
			assertEquals(Arrays.asList("enter:2", "T:a", "T:b", "exit:2"), rec2.events);
		}

		// Listener mutates ctx.children mid-walk (adds a child on first terminal visit)
		for (boolean iterative : new boolean[] { false, true }) {
			final ParserRuleContext root = new ParserRuleContext(null, 3);
			root.addRawTokenChild(new CommonToken(1, "first"));
			root.addRawTokenChild(new CommonToken(1, "second"));
			final List<String> seen = new ArrayList<>();
			ParseTreeListener mutating = new ParseTreeListener() {
				@Override
				public void visitTerminal(TerminalNode node) {
					seen.add(node.getText());
					if ("first".equals(node.getText())) {
						root.addRawTokenChild(new CommonToken(1, "appended"));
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
			assertEquals(Arrays.asList("first", "second", "appended"), seen);
		}
	}

	@Test
	public void testDeepTreeSpillAndConcurrentWalkAfterMaterializeAll() throws Exception {
		final int depth = 2500;
		ParserRuleContext root = new ParserRuleContext(null, 0);
		ParserRuleContext cur = root;
		for (int i = 1; i <= depth; i++) {
			ParserRuleContext child = new ParserRuleContext(cur, i);
			cur.addChild(child);
			cur = child;
		}
		cur.addRawTokenChild(new CommonToken(1, "bottom"));
		root.materializeAll();

		final int[] count = new int[1];
		ParseTreeWalker.DEFAULT.walk(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { count[0]++; }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		}, root);
		assertEquals(1, count[0]);

		// Concurrent walks across 4 threads on materialized tree
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int t = 0; t < 4; t++) {
				final boolean iter = (t & 1) != 0;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						final int[] seen = new int[1];
						ParseTreeListener l = new ParseTreeListener() {
							@Override public void visitTerminal(TerminalNode node) { seen[0]++; }
							@Override public void visitErrorNode(ErrorNode node) { }
							@Override public void enterEveryRule(ParserRuleContext ctx) { seen[0]++; }
							@Override public void exitEveryRule(ParserRuleContext ctx) { }
						};
						if (iter) {
							new IterativeParseTreeWalker().walk(l, root);
						}
						else {
							ParseTreeWalker.DEFAULT.walk(l, root);
						}
						return seen[0];
					}
				}));
			}
			for (Future<Integer> f : futures) {
				assertEquals(Integer.valueOf(depth + 2), f.get());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void testProbeStateSyncAndParserMatchOptStarAndSyncFallbacks() {
		// Build minimal parser ATN: rule0 -> state2 --(tok 1)--> stopState(1), state2 --(eps)--> stopState(1)
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicState opt = new BasicState();
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		opt.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start); // 0
		atn.addState(stop);  // 1
		atn.addState(opt);   // 2
		start.addTransition(new EpsilonTransition(opt));
		opt.addTransition(new AtomTransition(stop, 1));
		opt.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertEquals(1, summary.probeStateSync(opt.stateNumber, 1));
		assertEquals(0, summary.probeStateSync(opt.stateNumber, 2));
		assertEquals(0, summary.probeStateSync(opt.stateNumber, Token.EOF));
		assertEquals(-1, summary.probeStateSync(-1, 1));
		assertEquals(-1, summary.probeStateSync(999, 1));

		// Exercise Parser._matchOpt, _matchStar, _syncSlow, _syncLaSlow under Default, Bail, and custom strategy
		final List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(1, "a"),
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		TokenStream stream = new CommonTokenStream(new ListTokenSource(toks));
		Parser p = new Parser(stream) {
			{
				_interp = new ParserATNSimulator(this, atn);
			}
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		ParserRuleContext ctx = new ParserRuleContext(null, 0);
		p.enterRule(ctx, 0, 0);
		// _matchOpt present
		p._matchOpt(opt.stateNumber, opt.stateNumber, 1);
		assertEquals(1, ctx.getChildCount());
		// _matchStar consumes remaining two '1' tokens
		p._matchStar(opt.stateNumber, opt.stateNumber, opt.stateNumber, 1);
		assertEquals(3, ctx.getChildCount());
		// _matchOpt absent (token 2 != 1)
		p._matchOpt(opt.stateNumber, opt.stateNumber, 1);
		assertEquals(3, ctx.getChildCount());
		assertEquals(2, p._input.LA(1));

		// Direct field assignment to custom ANTLRErrorStrategy triggers syncSlowFallback / syncLaSlowFallback
		final int[] customSyncs = new int[1];
		p._errHandler = new DefaultErrorStrategy() {
			@Override
			public void sync(Parser recognizer) {
				customSyncs[0]++;
				super.sync(recognizer);
			}
		};
		p._sync(opt.stateNumber);
		assertEquals(2, p._syncLa(opt.stateNumber));
		assertEquals(2, customSyncs[0]);

		// BailErrorStrategy (isSyncRequired == false)
		p.setErrorHandler(new BailErrorStrategy());
		p._sync(opt.stateNumber);
		assertEquals(2, p._syncLa(opt.stateNumber));
		p.exitRule();
		assertSame(toks.get(2), ctx.stop);
	}
}
