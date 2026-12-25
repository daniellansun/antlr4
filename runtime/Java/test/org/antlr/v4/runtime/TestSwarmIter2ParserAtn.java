/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit and concurrency tests for Iteration 2 Parser/ATN optimizations:
 * {@link ParserRuleContext#addRawTokenChild} {@code <= 35 B} leaf split,
 * {@link Parser#pushNewRecursionContext} / {@link Parser#unrollRecursionContexts}
 * Tree-ON fast paths, {@link ParserATNSimulator} {@code execDFASllWarmMulti}
 * EOF-cycle fallback, and {@code ShadowFullDFA} / {@code ATNCacheSupport}
 * shared flat {@code invokingReturnStates} table and structural invalidation.
 */
public class TestSwarmIter2ParserAtn {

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

	@Test
	public void testAddRawTokenChildSplitAllPaths() {
		// 1. Empty -> SmallChildList via addCommonTokenChild
		ParserRuleContext ctx = new ParserRuleContext(null, 1);
		CommonToken t0 = new CommonToken(1, "a");
		ctx.addRawTokenChild(t0);
		assertTrue(ctx.children instanceof SmallChildList);
		assertSame(ctx, ((SmallChildList) ctx.children).owner);

		// 2. Non-empty SmallChildList with cleared owner -> addRawTokenFast restores owner
		ctx.materializeAll();
		assertNull(((SmallChildList) ctx.children).owner);
		CommonToken t1 = new CommonToken(2, "b");
		ctx.addRawTokenChild(t1);
		assertSame(ctx, ((SmallChildList) ctx.children).owner);
		assertEquals(2, ctx.getChildCount());
		assertEquals("a", ctx.getChild(0).getText());
		assertEquals("b", ctx.getChild(1).getText());

		// 3. Non-SmallChildList ArrayList -> addCommonTokenChildNonEmpty slow path
		ParserRuleContext listCtx = new ParserRuleContext(null, 2);
		listCtx.children = new ArrayList<ParseTree>();
		listCtx.addRawTokenChild(new CommonToken(3, "arr"));
		assertEquals(1, listCtx.getChildCount());
		assertTrue(listCtx.getChild(0) instanceof TerminalNodeImpl);
		assertEquals("arr", listCtx.getChild(0).getText());

		// 4. Null token and custom non-CommonToken -> addRawTokenChildSlow
		ParserRuleContext slowCtx = new ParserRuleContext(null, 3);
		slowCtx.addRawTokenChild(null);
		slowCtx.addRawTokenChild(new CustomToken(4, "custom"));
		assertEquals(2, slowCtx.getChildCount());
		assertNull(((TerminalNode) slowCtx.getChild(0)).getSymbol());
		assertEquals("custom", slowCtx.getChild(1).getText());
	}

	@Test
	public void testRecursionContextTreeOnTreeOffListenersAndRootUnroll() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		start.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "x"),
			new CommonToken(2, "+"),
			new CommonToken(1, "y"),
			new CommonToken(Token.EOF, "<EOF>")
		);

		// A. Tree-ON, no listeners
		Parser pTreeOn = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(toks)));
		pTreeOn.setBuildParseTree(true);
		ParserRuleContext outer = new ParserRuleContext(null, -1);
		pTreeOn.enterRule(outer, 0, 0);
		ParserRuleContext rec1 = new ParserRuleContext(outer, 0);
		pTreeOn.enterRecursionRule(rec1, 0, 0, 0);
		pTreeOn.consume(); // "x"
		ParserRuleContext rec2 = new ParserRuleContext(outer, 0);
		pTreeOn.pushNewRecursionContext(rec2, 0, 0);
		assertSame(rec2, pTreeOn._ctx);
		assertSame(rec2, rec1.parent);
		assertEquals(1, rec2.getChildCount());
		assertSame(rec1, rec2.getChild(0));
		pTreeOn.consume(); // "+"
		pTreeOn.unrollRecursionContexts(outer);
		assertSame(outer, pTreeOn._ctx);
		assertEquals(1, outer.getChildCount());
		assertSame(rec2, outer.getChild(0));
		assertSame(toks.get(1), rec2.stop);

		// B. Tree-OFF, no listeners
		Parser pTreeOff = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(toks)));
		pTreeOff.setBuildParseTree(false);
		ParserRuleContext outerOff = new ParserRuleContext(null, -1);
		pTreeOff.enterRule(outerOff, 0, 0);
		ParserRuleContext recOff1 = new ParserRuleContext(outerOff, 0);
		pTreeOff.enterRecursionRule(recOff1, 0, 0, 0);
		pTreeOff.consume();
		ParserRuleContext recOff2 = new ParserRuleContext(outerOff, 0);
		pTreeOff.pushNewRecursionContext(recOff2, 0, 0);
		assertEquals(0, recOff2.getChildCount());
		pTreeOff.unrollRecursionContexts(outerOff);
		assertSame(outerOff, pTreeOff._ctx);
		assertEquals(0, outerOff.getChildCount());

		// C. Tree-ON WITH parse listener + root unroll (parent == null)
		Parser pLis = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(toks)));
		pLis.setBuildParseTree(true);
		final List<String> events = new ArrayList<>();
		pLis.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { events.add("T:" + node.getText()); }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { events.add("enter:" + ctx.invokingState); }
			@Override public void exitEveryRule(ParserRuleContext ctx) { events.add("exit:" + ctx.invokingState); }
		});
		ParserRuleContext rootRec1 = new ParserRuleContext(null, 10);
		pLis.enterRecursionRule(rootRec1, 0, 0, 0);
		pLis.consume();
		ParserRuleContext rootRec2 = new ParserRuleContext(null, 20);
		pLis.pushNewRecursionContext(rootRec2, 0, 0);
		assertEquals(1, rootRec2.getChildCount());
		assertSame(rootRec1, rootRec2.getChild(0));
		pLis.unrollRecursionContexts(null);
		assertNull(pLis._ctx);
		assertNull(pLis.lastConsumed);
		assertEquals(Arrays.asList("enter:10", "T:x", "enter:20", "exit:20"), events);
	}

	@Test
	public void testExecDfaSllWarmMultiSingleEofAndEofCycleFallback() {
		// Decision 0: alt 1 = tok1 tok2, alt 2 = tok1 EOF
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		BasicState alt1a = new BasicState();
		BasicState alt1b = new BasicState();
		BasicState alt2a = new BasicState();
		BasicState alt2b = new BasicState();
		start.ruleIndex = 0; stop.ruleIndex = 0; dec.ruleIndex = 0; end.ruleIndex = 0;
		alt1a.ruleIndex = 0; alt1b.ruleIndex = 0; alt2a.ruleIndex = 0; alt2b.ruleIndex = 0;
		start.stopState = stop;
		dec.endState = end;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(dec);
		atn.addState(end);
		atn.addState(alt1a);
		atn.addState(alt1b);
		atn.addState(alt2a);
		atn.addState(alt2b);
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1a));
		dec.addTransition(new EpsilonTransition(alt2a));
		alt1a.addTransition(new AtomTransition(alt1b, 1));
		alt1b.addTransition(new AtomTransition(end, 2));
		alt2a.addTransition(new AtomTransition(alt2b, 1));
		alt2b.addTransition(new AtomTransition(end, Token.EOF));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();

		List<Token> eofInput = Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		List<Token> twoTokInput = Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		Parser p = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(twoTokInput)));
		ParserATNSimulator sim = p.getInterpreter();
		sim.setPredictionMode(PredictionMode.SLL);
		ParserRuleContext ctx = new ParserRuleContext(null, -1);

		// Cold build then warm multi-token hits (normal + single EOF)
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(twoTokInput)), 0, ctx));
		assertEquals(2, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(eofInput)), 0, ctx));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(twoTokInput)), 0, ctx));
		assertEquals(2, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(eofInput)), 0, ctx));

		// Synthesize a 2-state EOF self-loop in the warm DFA to exercise the sawEof -> fallbackWarmStart branch
		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = dfa.s0.get();
		assertNotNull(s0);
		DFAState s1 = s0.getTarget(1);
		assertNotNull(s1);
		DFAState loopState = new DFAState(dfa, s1.configs);
		s1.setTarget(Token.EOF, loopState);
		loopState.setTarget(Token.EOF, loopState);
		try {
			sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(eofInput)), 0, ctx);
		}
		catch (NoViableAltException expected) {
			// Clean termination via fallbackWarmStart -> execDFA repeatedEof (no hang)
		}
	}

	@Test
	public void testShadowFullDfaFlatInvokingReturnStatesTailCallsInvalidationAndConcurrency() throws Exception {
		// Context-sensitive ATN:
		// rule 0 (callerA): invoke rule 2 (non-tail) -> tok 3
		// rule 1 (callerB): invoke rule 2 (optimized tail call) -> tok 4
		// rule 2 (callee): decision 0 -> alt 1: tok 1 ; alt 2: tok 1 tok 2
		// With input "tok1 tok3", SLL sees ambiguity after tok1 (alt1 exits rule2 -> tok3),
		// forcing full-context LL through ShadowFullDFA!
		final ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState s0 = new RuleStartState(); RuleStopState e0 = new RuleStopState();
		BasicState inv0 = new BasicState(); BasicState fol0 = new BasicState();
		RuleStartState s1 = new RuleStartState(); RuleStopState e1 = new RuleStopState();
		BasicState inv1 = new BasicState(); BasicState fol1 = new BasicState();
		RuleStartState s2 = new RuleStartState(); RuleStopState e2 = new RuleStopState();
		BasicBlockStartState dec = new BasicBlockStartState(); BlockEndState bend = new BlockEndState();
		BasicState a1 = new BasicState(); BasicState a2 = new BasicState(); BasicState a2b = new BasicState();

		s0.ruleIndex = 0; e0.ruleIndex = 0; inv0.ruleIndex = 0; fol0.ruleIndex = 0;
		s1.ruleIndex = 1; e1.ruleIndex = 1; inv1.ruleIndex = 1; fol1.ruleIndex = 1;
		s2.ruleIndex = 2; e2.ruleIndex = 2; dec.ruleIndex = 2; bend.ruleIndex = 2;
		a1.ruleIndex = 2; a2.ruleIndex = 2; a2b.ruleIndex = 2;
		s0.stopState = e0; s1.stopState = e1; s2.stopState = e2; dec.endState = bend;

		for (ATNState st : new ATNState[] { s0, e0, inv0, fol0, s1, e1, inv1, fol1, s2, e2, dec, bend, a1, a2, a2b }) {
			atn.addState(st);
		}
		atn.defineDecisionState(dec);

		s0.addTransition(new EpsilonTransition(inv0));
		RuleTransition rtNormal = new RuleTransition(s2, 2, 0, fol0);
		inv0.addTransition(rtNormal);
		fol0.addTransition(new AtomTransition(e0, 3));

		s1.addTransition(new EpsilonTransition(inv1));
		RuleTransition rtTail = new RuleTransition(s2, 2, 0, fol1);
		rtTail.tailCall = true;
		rtTail.optimizedTailCall = true;
		inv1.addTransition(rtTail);
		fol1.addTransition(new AtomTransition(e1, 4));

		s2.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(bend, 1));
		a2.addTransition(new AtomTransition(a2b, 1));
		a2b.addTransition(new AtomTransition(bend, 2));
		bend.addTransition(new EpsilonTransition(e2));

		// Also add a second dummy decision (decision 1) to test shared invokingReturnStates
		BasicBlockStartState dec1 = new BasicBlockStartState();
		BlockEndState bend1 = new BlockEndState();
		dec1.ruleIndex = 2; bend1.ruleIndex = 2; dec1.endState = bend1;
		atn.addState(dec1);
		atn.addState(bend1);
		atn.defineDecisionState(dec1);
		dec1.addTransition(new AtomTransition(bend1, 1));
		dec1.addTransition(new AtomTransition(bend1, 2));

		atn.ruleToStartState = new RuleStartState[] { s0, s1, s2 };
		atn.ruleToStopState = new RuleStopState[] { e0, e1, e2 };
		atn.clearDFA();

		final List<Token> inpA = Arrays.<Token>asList(
			new CommonToken(1, "t1"),
			new CommonToken(3, "t3"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		final List<Token> inpB = Arrays.<Token>asList(
			new CommonToken(1, "t1"),
			new CommonToken(2, "t2"),
			new CommonToken(3, "t3"),
			new CommonToken(Token.EOF, "<EOF>")
		);

		final ParserRuleContext ctxNormal = new ParserRuleContext(new ParserRuleContext(null, -1), inv0.stateNumber);
		// Tail-call context whose parent is ctxNormal
		final ParserRuleContext ctxTail = new ParserRuleContext(ctxNormal, inv1.stateNumber);
		// Orphan tail-call context (parent == null) -> must collapse to EMPTY when optimize_tail_calls == true
		final ParserRuleContext ctxOrphanTail = new ParserRuleContext(null, inv1.stateNumber);

		Parser p = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(inpA)));
		ParserATNSimulator sim = p.getInterpreter();
		sim.setPredictionMode(PredictionMode.LL);
		sim.optimize_tail_calls = true;

		// Cold + warm CommonTokenStream predictions (exercises ShadowFullDFA expand + walkWarmCommon)
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(2, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpB)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxTail));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxOrphanTail));

		// BufferedTokenStream exercises walkWarmGeneric
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpA)), 0, ctxTail));

		// optimize_tail_calls == false must decode ~entry to fol1 instead of skipping inv1
		sim.optimize_tail_calls = false;
		List<Token> inpTailFol = Arrays.<Token>asList(
			new CommonToken(1, "t1"),
			new CommonToken(4, "t4"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpTailFol)), 0, ctxTail));
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpTailFol)), 0, ctxTail));

		// Structural invalidation via addState/removeState must clear shadowFullDfas
		assertNotNull(atn.states.get(inv0.stateNumber));
		BasicState extra = new BasicState();
		atn.addState(extra);
		atn.removeState(extra);

		// Post-invalidation 4-thread concurrent stress across CommonTokenStream + BufferedTokenStream
		sim.optimize_tail_calls = true;
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						Parser tp = createMinimalParser(atn, new CommonTokenStream(new ListTokenSource(inpA)));
						ParserATNSimulator tsim = tp.getInterpreter();
						tsim.setPredictionMode(PredictionMode.LL);
						tsim.optimize_tail_calls = (tid & 1) == 0;
						int sum = 0;
						for (int i = 0; i < 40; i++) {
							TokenStream tsA = (i & 1) == 0
								? new CommonTokenStream(new ListTokenSource(inpA))
								: new BufferedTokenStream(new ListTokenSource(inpA));
							TokenStream tsB = new CommonTokenStream(new ListTokenSource(inpB));
							sum += tsim.adaptivePredict(tsA, 0, ctxNormal);
							sum += tsim.adaptivePredict(tsB, 0, ctxNormal);
							if (tsim.optimize_tail_calls) {
								sum += tsim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxTail);
							}
						}
						return sum;
					}
				}));
			}
			for (int t = 0; t < 4; t++) {
				int expected = (t & 1) == 0 ? 40 * (1 + 2 + 1) : 40 * (1 + 2);
				assertEquals(Integer.valueOf(expected), futures.get(t).get());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	private static Parser createMinimalParser(final ATN atn, TokenStream stream) {
		return new Parser(stream) {
			{
				_interp = new ParserATNSimulator(this, atn);
			}
			@Override @Deprecated public String[] getTokenNames() { return new String[] { "<INVALID>", "T1", "T2", "T3", "T4", "T5" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "Iter2Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}
}
