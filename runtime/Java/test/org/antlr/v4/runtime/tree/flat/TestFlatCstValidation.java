/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

/**
 * Validation, standalone builder, stack-growth, synthetic-array resize, and
 * {@link FlatNodeView} edge-case tests for {@link FlatCst}.
 */
public class TestFlatCstValidation {
	private static final int T_ID = 1;
	private static final int T_SEMI = 5;
	private static final String[] RULES = { "prog", "stmt" };

	@Test
	public void emptyCstStandaloneAndValidationGuards() {
		FlatCst empty = FlatCstBuilder.create(null, null).finish();
		assertEquals(0, empty.getNodeCount());
		assertEquals(FlatCst.NONE, empty.getRootIndex());
		assertNull(empty.materializeParseTree());
		assertEquals("", empty.toStringTree());
		assertNull(empty.getRuleNames());
		assertNull(empty.getTokenStream());
		assertEquals(FlatCst.NONE, empty.newCursor().getNodeIndex());

		FlatCstBuilder b = FlatCstBuilder.create(null, null);
		int r0 = b.enterRule(0, 1);
		int t0 = b.addToken(0);
		int r1 = b.pushRecursion(0, 2);
		int e0 = b.addErrorToken(1);
		CommonToken missing = new CommonToken(T_SEMI, "<missing ';'>");
		missing.setTokenIndex(-1);
		int s0 = b.addMissingToken(missing);
		b.setAlt(5);
		b.exitRule();
		FlatCst cst = b.finish();
		assertEquals(r1, cst.getRootIndex());
		assertEquals(5, cst.getAltNumber(r1));
		assertEquals(r1, cst.getParent(r0));
		assertEquals(r0, cst.getFirstChild(r1));
		assertEquals(e0, cst.getNextSibling(r0));
		assertEquals(s0, cst.getNextSibling(e0));
		assertEquals(FlatCst.NONE, cst.getNextSibling(s0));
		assertEquals(t0, cst.getFirstChild(r0));
		assertNull(cst.getToken(t0));
		assertEquals(Token.INVALID_TYPE, cst.getTokenType(t0));
		assertSame(missing, cst.getToken(s0));
		assertEquals(T_SEMI, cst.getTokenType(s0));
		assertEquals("<missing ';'>", cst.getText(s0));
		assertTrue(cst.toStringTree().contains("rule#0"));
		assertEquals(0, cst.getRuleStartTokenIndex(r0));
		assertEquals(0, cst.getRuleStopTokenIndex(r0));
		assertEquals(0, cst.getRuleStartTokenIndex(t0));
		assertEquals(0, cst.getRuleStopTokenIndex(t0));

		assertThrowsEx(() -> FlatCstBuilder.begin(null));
		assertThrowsEx(() -> b.setAlt(1));
		assertThrowsEx(() -> b.exitRule());
		assertThrowsEx(() -> b.pushRecursion(0, 0));
		assertThrowsEx(() -> b.unrollRecursion(0));
		assertThrowsEx(() -> b.la1());
		assertThrowsEx(() -> b.match(T_ID));
		assertThrowsEx(() -> b.enterRule(-1, 0));
		assertThrowsEx(() -> b.enterRule(0x10000, 0));
		assertThrowsEx(() -> b.enterRule(0, -1));
		assertThrowsEx(() -> b.enterRule(0, 0x4000));
		assertThrowsEx(() -> b.addToken(-1));
		assertThrowsEx(() -> cst.newCursor(999));
		assertThrowsEx(() -> cst.newCursor(-2));
		b.enterRule(0, 0);
		assertThrowsEx(() -> b.setAlt(-1));
		assertThrowsEx(() -> b.setAlt(0x4000));
		assertThrowsEx(() -> b.finish());
		b.exitRule();
	}

	@Test
	public void stackGrowthSyntheticResizeSingleLeafTextAndAllViewKinds() {
		CommonToken tokA = new CommonToken(T_ID, "a");
		tokA.setTokenIndex(0);
		CommonToken tokErr = new CommonToken(T_SEMI, ";");
		tokErr.setTokenIndex(1);
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(tokA, tokErr)));
		ts.fill();

		FlatCstBuilder b = FlatCstBuilder.create(ts, RULES);
		int singleLeafRule = -1;
		for (int d = 0; d < 40; d++) {
			int n = b.enterRule(1, 1);
			if (d == 39) {
				singleLeafRule = n;
			}
		}
		int tokNode = b.addToken(0);
		b.exitRule();
		int errNode = b.addErrorToken(1);
		int synNode = -1;
		for (int i = 0; i < 6; i++) {
			CommonToken m = new CommonToken(T_SEMI, "<missing ';'>");
			m.setTokenIndex(-1);
			synNode = b.addMissingToken(m);
		}
		for (int d = 0; d < 39; d++) {
			b.exitRule();
		}
		FlatCst cst = b.finish();
		assertEquals("a", cst.getText(singleLeafRule));

		FlatNodeView v = new FlatNodeView();
		cst.readView(singleLeafRule, v);
		assertTrue(v.isRule());
		assertEquals(1, v.getRuleIndex());
		assertEquals(1, v.getAltNumber());
		assertEquals(FlatCst.NONE, v.getTokenIndex());

		cst.readView(tokNode, v);
		assertTrue(v.isTerminal());
		assertEquals(0, v.getTokenIndex());

		cst.readView(errNode, v);
		assertTrue(v.isError());
		assertFalse(v.isSynthetic());
		assertEquals(1, v.getTokenIndex());

		cst.readView(synNode, v);
		assertTrue(v.isError());
		assertTrue(v.isSynthetic());
		assertEquals(FlatCst.NONE, v.getTokenIndex());

		// Empty view & getNodeView & custom BufferedTokenStream fallback coverage
		FlatNodeView emptyView = new FlatNodeView();
		assertNull(emptyView.getCst());
		assertEquals(FlatCst.NONE, emptyView.getNodeIndex());
		assertNull(emptyView.getToken());
		assertEquals(Token.INVALID_TYPE, emptyView.getTokenType());
		assertNull(emptyView.getText());

		FlatNodeView fresh = cst.getNodeView(tokNode);
		assertSame(cst, fresh.getCst());
		assertEquals(singleLeafRule, fresh.getParentIndex());
		assertEquals(FlatCst.NONE, fresh.getFirstChildIndex());
		assertEquals(FlatCst.NONE, fresh.getNextSiblingIndex());
		assertEquals(T_ID, fresh.getTokenType());
		assertEquals("a", fresh.getText());
		assertNotNull(fresh.getToken());

		org.antlr.v4.runtime.BufferedTokenStream customBts =
			new org.antlr.v4.runtime.BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(tokA))) {
				@Override public Token get(int i) { return super.get(i); }
			};
		customBts.fill();
		FlatCstBuilder bCustom = FlatCstBuilder.create(customBts, RULES);
		bCustom.enterRule(0, 1);
		int leafIdx = bCustom.addToken(0);
		bCustom.exitRule();
		FlatCst cstCustom = bCustom.finish();
		assertEquals(T_ID, cstCustom.getTokenType(leafIdx));
		assertEquals("a", cstCustom.getText(leafIdx));
	}

	@Test
	public void review168RegressionsStandalonePushRecSyncDeleteEofStopSessionRestoreAndRecoveryMode() {
		// 1. Standalone non-first-child enterRule + pushRecursion must preserve preceding siblings & update spine ruleIndex
		FlatCstBuilder sb = FlatCstBuilder.create(null, RULES);
		int parent = sb.enterRule(0, 1);
		int sib0 = sb.addToken(0);
		int child1 = sb.enterRule(1, 1);
		int tok1 = sb.addToken(1);
		int recIdx = sb.pushRecursion(0, 2);
		assertEquals("pushRecursion must update active spine ruleIndex", 0, sb.materializeActiveSpine().getRuleIndex());
		int tok2 = sb.addToken(2);
		sb.exitRule();
		int sib2 = sb.addToken(3);
		sb.exitRule();
		FlatCst scst = sb.finish();
		assertEquals("preceding sibling must remain firstChild of parent", sib0, scst.getFirstChild(parent));
		assertEquals("preceding sibling must link to reparented recIdx", recIdx, scst.getNextSibling(sib0));
		assertEquals("reparented recIdx must link to trailing sibling", sib2, scst.getNextSibling(recIdx));
		assertEquals("original child1 must be firstChild of recIdx", child1, scst.getFirstChild(recIdx));
		assertEquals("tok2 must follow child1 under recIdx", tok2, scst.getNextSibling(child1));
		assertEquals(tok1, scst.getFirstChild(child1));

		// 2a. sync() single-token deletion right before rule exit updates lastConsumedTokIdx & ctx.stop identically
		String syncInput = "!(1)";
		TestFlatCst.MiniParser stdSyncP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer(syncInput)));
		stdSyncP.removeErrorListeners();
		org.antlr.v4.runtime.ParserRuleContext stdSyncCtx = new org.antlr.v4.runtime.ParserRuleContext(null, -1) {
			@Override public int getRuleIndex() { return 2; }
		};
		stdSyncP.enterRule(stdSyncCtx, TestFlatCst.MiniParser.S_EXPR_START, 2);
		stdSyncP.setState(TestFlatCst.MiniParser.S_EXPR_CHOICE);
		stdSyncP.getErrorHandler().sync(stdSyncP); // deletes extraneous '!'
		stdSyncP.exitRule();

		TestFlatCst.MiniParser flatSyncP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer(syncInput)));
		flatSyncP.removeErrorListeners();
		FlatCstBuilder sfc = FlatCstBuilder.begin(flatSyncP);
		FlatCst syncCst;
		try {
			sfc.enterRule(2, TestFlatCst.MiniParser.S_EXPR_START, -1);
			sfc.sync(TestFlatCst.MiniParser.S_EXPR_CHOICE); // deletes extraneous '!'
			sfc.exitRule();
			syncCst = sfc.finish();
		}
		finally {
			sfc.end();
		}
		TestFlatCst.assertExactTreeParity(stdSyncCtx, syncCst.materializeParseTree());

		// 2b. Extraneous token before EOF in matchEOF: stop must stay pre-EOF deleted token (NOT EOF)
		String extraBeforeEof = "a = 1; !";
		TestFlatCst.MiniParser stdEofP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer(extraBeforeEof)));
		stdEofP.removeErrorListeners();
		org.antlr.v4.runtime.ParserRuleContext stdEofTree = stdEofP.progStd();
		TestFlatCst.MiniParser flatEofP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer(extraBeforeEof)));
		flatEofP.removeErrorListeners();
		FlatCst flatEofCst = flatEofP.progFlat();
		TestFlatCst.assertExactTreeParity(stdEofTree, flatEofCst.materializeParseTree());

		// 3b. SessionState restores precedence stack depth & lastConsumed if parse aborts mid-recursion
		TestFlatCst.MiniParser abortP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a")));
		int precBefore = abortP.getPrecedence();
		FlatCstBuilder abortFc = FlatCstBuilder.begin(abortP);
		try {
			abortFc.enterRecursionRule(2, TestFlatCst.MiniParser.S_EXPR_START, -1, 7);
			assertEquals(7, abortP.getPrecedence());
			// Abort without calling unrollRecursion (simulating BailErrorStrategy / ParseCancellationException)
		}
		finally {
			abortFc.end();
		}
		assertEquals("precedence stack must be restored on mid-recursion abort", precBefore, abortP.getPrecedence());

		// 3c. Custom ANTLRErrorStrategy staying in errorRecoveryMode after reportMatch -> KIND_ERROR leaf
		TestFlatCst.MiniParser recP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a")));
		recP.setErrorHandler(new org.antlr.v4.runtime.DefaultErrorStrategy() {
			@Override public boolean isReportMatchRequired() { return true; }
			@Override public boolean inErrorRecoveryMode(org.antlr.v4.runtime.Parser r) { return true; }
			@Override public void reportMatch(org.antlr.v4.runtime.Parser r) { /* stay recovering */ }
		});
		FlatCstBuilder recFc = FlatCstBuilder.begin(recP);
		FlatCst recCst;
		try {
			recFc.enterRule(0, TestFlatCst.MiniParser.S_PROG_START, -1);
			recFc.match(TestFlatCst.MiniParser.S_STMT_ID, T_ID);
			recFc.matchEOF(TestFlatCst.MiniParser.S_PROG_EOF);
			recFc.exitRule();
			recCst = recFc.finish();
		}
		finally {
			recFc.end();
		}
		assertEquals("matched token during active errorRecoveryMode must be KIND_ERROR", FlatCst.KIND_ERROR, recCst.getKind(1));
		assertEquals("matched EOF during active errorRecoveryMode must be KIND_ERROR", FlatCst.KIND_ERROR, recCst.getKind(2));
	}

	@Test
	public void endAlwaysRestoresSessionAndReleasesScratchWhenDeferredFlushThrowsAndDoubledCapacityGuardsOverflow() {
		// 1. Exception during flushDeferredSync inside end() must still execute endSession() and releaseScratch()
		TestFlatCst.MiniParser p = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a")));
		org.antlr.v4.runtime.ParserRuleContext prevCtx = new org.antlr.v4.runtime.ParserRuleContext(null, -1);
		p.setContext(prevCtx);
		p.setState(42);
		int prevPrec = p.getPrecedence();

		FlatCstBuilder b = FlatCstBuilder.begin(p);
		b.enterRecursionRule(2, TestFlatCst.MiniParser.S_EXPR_START, -1, 7);
		b.predictSpine = new org.antlr.v4.runtime.ParserRuleContext[1];
		Object[] capturedSlot = b.poolSlot;
		// Force a deterministic NullPointerException inside FlatCstBuilderOps.flushDeferredSync
		b.deferredSyncState = 1;
		b.deferredSyncDepth = 2;
		b.deferredLivePrefix = 0;
		b.deferredFrames = null;

		try {
			b.end();
			fail("Expected NullPointerException from corrupted deferredFrames during flushDeferredSync");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		assertSame("endSession must restore prior ParserRuleContext even when flushDeferredSync throws", prevCtx, p.getContext());
		assertEquals("endSession must restore prior ATN state", 42, p.getState());
		assertEquals("endSession must unwind precedence stack", prevPrec, p.getPrecedence());
		assertNull("outer finally must clear predictSpine", b.predictSpine);
		assertNull("outer finally must release poolSlot", b.poolSlot);
		assertNull("outer finally must release poolBundle", b.poolBundle);
		if (capturedSlot != null) {
			assertNotNull("released scratch bundle must be returned to thread pool slot", capturedSlot[0]);
		}
		// Subsequent end() call must remain safely idempotent
		b.end();

		// 2. Unbound FlatCstBuilder.adaptivePredict must fail fast via requireParser
		final FlatCstBuilder unbound = FlatCstBuilder.create(null, null);
		try {
			unbound.adaptivePredict(0);
			fail("Expected IllegalStateException on unbound FlatCstBuilder.adaptivePredict");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected.getMessage());
		}

		// 3. FlatCstBuilderOps.doubledCapacity overflow guards (both 1-arg and 2-arg)
		assertEquals(16, FlatCstBuilderOps.doubledCapacity(8));
		assertEquals(16, FlatCstBuilderOps.doubledCapacity(8, 10));
		assertEquals(200, FlatCstBuilderOps.doubledCapacity(64, 200));
		assertEquals((1 << 30) + 1, FlatCstBuilderOps.doubledCapacity(1 << 30, (1 << 30) + 1));
		for (int[] bad : new int[][] { { 1 << 30, 0 }, { Integer.MAX_VALUE, Integer.MIN_VALUE }, { 64, Integer.MIN_VALUE } }) {
			try {
				FlatCstBuilderOps.doubledCapacity(bad[0], bad[1]);
				fail("Expected OutOfMemoryError on doubledCapacity(" + bad[0] + ", " + bad[1] + ")");
			}
			catch (OutOfMemoryError expected) {
				assertNotNull(expected);
			}
		}
		try {
			FlatCstBuilderOps.doubledCapacity(1 << 30);
			fail("Expected OutOfMemoryError on 1-arg doubling overflow");
		}
		catch (OutOfMemoryError expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void badUnrollPreservesPrecedenceDoubleEndIdempotencyAndPushRecursionSparseSpanDoubling() {
		// 1. exitRuleSlow: unrollRecursion(badMark) on bound parser must NOT pop or corrupt _precedenceStack
		TestFlatCst.MiniParser p = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a")));
		int basePrec = p.getPrecedence();
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			// depth == 0 bad unroll must throw without popping precedence
			try {
				b.unrollRecursion(0);
				fail("Expected IllegalStateException on unrollRecursion with empty depth");
			}
			catch (IllegalStateException expected) {
				assertEquals("precedence stack must not be popped when depth == 0", basePrec, p.getPrecedence());
			}
			int mark = b.enterRecursionRule(2, TestFlatCst.MiniParser.S_EXPR_START, -1, 9);
			assertEquals(9, p.getPrecedence());
			try {
				b.unrollRecursion(mark + 1);
				fail("Expected IllegalStateException on mismatched unrollRecursion mark");
			}
			catch (IllegalStateException expected) {
				assertEquals("precedence stack must stay intact on mismatched unrollRecursion mark", 9, p.getPrecedence());
			}
			b.unrollRecursion(mark);
			assertEquals("valid unrollRecursion must pop precedence back to base", basePrec, p.getPrecedence());
		}
		finally {
			b.end();
		}
		// Double end() idempotency on a normally ended bound parser + standalone end()
		p.setState(77);
		b.end();
		assertEquals("second end() must be a no-op and must not overwrite parser state", 77, p.getState());
		assertEquals(basePrec, p.getPrecedence());
		FlatCstBuilder.create(null, null).end();

		// 2. > 8 sparse spans via pushRecursionSlow hitting recordSparseSpan 8 -> 16 doubling
		CommonToken tok = new CommonToken(T_ID, "a");
		tok.setTokenIndex(0);
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(tok)));
		ts.fill();
		FlatCstBuilder sb = FlatCstBuilder.create(ts, RULES);
		sb.enterRule(0, 0);
		for (int i = 0; i < 10; i++) {
			CommonToken syn = new CommonToken(T_SEMI, "<missing ';'>");
			syn.setTokenIndex(-1);
			sb.addMissingToken(syn);
			sb.pushRecursion(0, 1);
		}
		sb.exitRule();
		assertTrue("pushRecursionSlow must record > 8 sparse spans and double backing array", sb.sparseSpanCount >= 10);
		assertTrue("sparseRuleNodes must have doubled beyond initial capacity 8", sb.sparseRuleNodes.length >= 16);
		FlatCst cst = sb.finish();
		assertEquals(0, cst.getRuleStartTokenIndex(cst.getRootIndex()));
		assertEquals(-1, cst.getRuleStopTokenIndex(cst.getRootIndex()));
	}

	private interface ThrowingAction {
		void run() throws Exception;
	}

	private static void assertThrowsEx(ThrowingAction action) {
		try {
			action.run();
			fail("Expected exception");
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
	}
}
