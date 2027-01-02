/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.FailedPredicateException;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link FlatCstBuilder},
 * {@link FlatCstBuilderOps}, {@link FlatCstHybridSupport}, and
 * {@link FlatCstMaterializer}.
 */
public class TestCovTreeFlatBuilderAndHybrid {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'" },
		new String[] { null, "A", "B", "C" });

	private static final String[] RULES = new String[] { "root", "expr", "item" };

	private static ATN buildAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_C);
		RuleStartState r0 = new RuleStartState();
		RuleStopState r0End = new RuleStopState();
		r0.stopState = r0End;
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState sA = new BasicState();
		BlockEndState decEnd = new BlockEndState();
		dec.endState = decEnd;
		BasicState sB = new BasicState();
		BasicState sPred = new BasicState();
		ATNState[] r0States = new ATNState[] { r0, dec, sA, decEnd, sB, sPred, r0End };
		for (ATNState st : r0States) {
			st.stateNumber = atn.states.size();
			st.ruleIndex = 0;
			atn.addState(st);
		}
		dec.decision = 0;
		atn.decisionToState.add(dec);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(sA));
		dec.addTransition(new EpsilonTransition(decEnd));
		sA.addTransition(new AtomTransition(decEnd, T_A));
		decEnd.addTransition(new EpsilonTransition(r0End));
		sB.addTransition(new AtomTransition(sPred, T_B));
		sPred.addTransition(new PredicateTransition(r0End, 0, 0, false));

		RuleStartState r1 = new RuleStartState();
		RuleStopState r1End = new RuleStopState();
		r1.stopState = r1End;
		r1.stateNumber = atn.states.size(); r1.ruleIndex = 1; atn.addState(r1);
		r1End.stateNumber = atn.states.size(); r1End.ruleIndex = 1; atn.addState(r1End);
		r1.addTransition(new AtomTransition(r1End, T_A));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0End, r1End };
		atn.clearDFA();
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Parser makeParser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return ruleIndex == 0; }
			@Override public String[] getRuleNames() { return RULES; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "FlatCov.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> makeToks(int... types) {
		List<Token> out = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String txt = t == T_A ? "a" : (t == T_B ? "b" : "c");
			CommonToken ct = new CommonToken(t, txt);
			ct.setTokenIndex(i);
			out.add(ct);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		out.add(eof);
		return out;
	}

	private static final class CustomRuleCtx extends ParserRuleContext {
		private final int ruleIdx;
		private final int altNum;

		CustomRuleCtx(ParserRuleContext parent, int invState, int ruleIdx, int altNum) {
			super(parent, invState);
			this.ruleIdx = ruleIdx;
			this.altNum = altNum;
		}
		@Override public int getRuleIndex() { return ruleIdx; }
		@Override public int getAltNumber() { return altNum; }
	}

	@Test
	public void testFlatCstBuilderFullSurfaceAndBuilderOps() {
		ATN atn = buildAtn();

		// 1. begin() constructor catch (RuntimeException) restores parser state
		Parser pBoom = new Parser(null) {
			@Override public String[] getRuleNames() { throw new RuntimeException("bad-rules"); }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Boom.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		try {
			FlatCstBuilder.begin(pBoom);
			fail("expected bad-rules");
		}
		catch (RuntimeException expected) {
			assertEquals("bad-rules", expected.getMessage());
		}

		// 2. Standalone unbound builder validation & error paths
		FlatCstBuilder sb = FlatCstBuilder.create(null, RULES);
		try { sb.setAlt(1); fail(); } catch (IllegalStateException expected) {}
		try { sb.exitRule(); fail(); } catch (IllegalStateException expected) {}
		try { sb.unrollRecursion(0); fail(); } catch (IllegalStateException expected) {}
		try { sb.pushRecursion(0, 1); fail(); } catch (IllegalStateException expected) {}
		try { sb.enterRule(-1, 0); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.enterRule(FlatCst.MAX_RULE_INDEX + 1, 0); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.enterRule(0, -1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.enterRule(0, FlatCst.ALT_NUM_MASK + 1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.addToken(-1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.la1(); fail(); } catch (IllegalStateException expected) {}
		try { sb.canDirectPrecSwitch(); fail(); } catch (IllegalStateException expected) {}
		try { FlatCstBuilderOps.doubledCapacity(1 << 30); fail(); } catch (OutOfMemoryError expected) {}
		try { FlatCstBuilderOps.doubledCapacity(1 << 30, 1 << 30); fail(); } catch (OutOfMemoryError expected) {}
		try { FlatCstBuilderOps.doubledCapacity(16, -1); fail(); } catch (OutOfMemoryError expected) {}
		assertEquals(100, FlatCstBuilderOps.doubledCapacity(16, 100));

		// Unbound standalone rule + pushRecursion validation + finish with open frame fails
		sb.enterRule(0, 1);
		try { sb.setAlt(-1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.setAlt(FlatCst.ALT_NUM_MASK + 1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.pushRecursion(-1, 0); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.pushRecursion(0, -1); fail(); } catch (IllegalArgumentException expected) {}
		try { sb.finish(); fail(); } catch (IllegalStateException expected) {}
		sb.pushRecursion(0, 2); // root-level reparent (parent == NONE)
		sb.exitRule();
		assertEquals(2, sb.finish().getNodeCount());
		sb.end();

		// 3. Bound parser builder: fast & slow enter/exit/pushRecursion/unrollRecursion,
		//    match/matchKw/matchOpt/matchStar/matchOptPredict/matchStarPredict/matchSet*/matchWildcard/matchEOF,
		//    deferred sync saveFrame/flush, reusable predictSpine (hit + growth > 32 + exception reset),
		//    resilient opener attachment, throwNoViableAlt, throwFailedPredicate, recover, LeafSink
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(
			makeToks(T_A, T_A, T_A, T_B, T_A, T_A, T_A, T_A, T_B, T_C, T_A, T_B, T_A, T_A)));
		cts.fill();
		Parser p = makeParser(atn, cts);
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			assertTrue(b.canDirectPrecSwitch());
			assertTrue(b.sempred(0, 0));
			assertFalse(b.sempred(1, 0));
			assertEquals(T_A, b.la(1));
			assertEquals(T_A, b.la(2));
			assertEquals(T_A, b.laAt(1));

			// Enter root (depth 0 -> slow path)
			b.enterRule(0, 0, -1);
			b.setAlt(1);

			// Exercise fast enterRule, pushRecursion (fast path & slow path with prevSib >= 0 & prevSib < 0),
			// unrollRecursion (fast & slow mismatched mark), and deferred sync saveFrame (> 64 ints!)
			int recMark = b.enterRecursionRule(1, 7, 1, 2);
			assertTrue(b.precpred(2));
			assertFalse(b.precpred(1));
			b.match(T_A); // fast match(ttype)
			b.pushRecursion(1, 2, 7); // fast pushRecursion!
			b.match(2, T_A); // fast match(state, ttype)
			b.unrollRecursion(recMark); // fast unrollRecursion!

			// Second child recursion rule exercises prevSib >= 0 in both fast & slow pushRecursion!
			int recMark2 = b.enterRecursionRule(1, 7, 1, 2);
			b.matchKw(2, T_A, "a"); // fast matchKw!
			b.pushRecursion(1, 2, 7);
			// Enter & exit 36 deep frames with deferred sync latched to grow frameStack AND deferredFrames (> 64) AND predictSpine (> 32)!
			b.syncLa(1); // LA(1)=T_B at nullable state 1 -> latches deferredSyncState=1!
			for (int d = 0; d < 36; d++) {
				b.enterRule(1, 1, 7, 1);
			}
			// Reusable predictSpine with depth > 32 -> grows predictSpine!
			assertEquals(2, b.adaptivePredict(0)); // LA(1)=T_B -> alt 2
			assertEquals(2, b.syncPredict(1, 0));
			for (int d = 0; d < 36; d++) {
				b.exitRule();
			}
			b.unrollRecursion(recMark2);

			// matchOpt, matchStar (with loop!), matchOptPredict, matchStarPredict (with loop!),
			// matchSet, matchSet2, matchSetMask, matchSetEOF, matchWildcard, matchEOF
			b.matchSet2(4, T_A, T_B);      // consumes T_B
			b.matchOpt(1, 2, T_A);         // hit: consumes T_A
			b.matchOpt(1, 2, T_C);         // miss
			b.matchStar(1, 2, 1, T_C);     // 0 iters
			b.matchStar(1, 2, 1, T_A);     // >= 2 iters (consumes T_A, T_A, T_A -> stops at T_B)
			b.matchSetMask(4, 0, 1L << T_B); // consumes T_B
			b.matchWildcard(4);            // consumes T_C
			b.matchOptPredict(1, 2, 0, 1, T_A); // hit: consumes T_A
			b.matchOptPredict(1, 2, 0, 99, T_A);// miss
			b.matchSet(4, true);           // consumes T_B
			b.matchStarPredict(1, 2, 1, 0, 1, T_A); // >= 2 iters (consumes T_A, T_A -> stops at EOF!)
			b.matchStarPredict(1, 2, 1, 0, 99, T_A);// 0 iters
			b.matchSetEOF(0, true);        // on EOF!
			b.matchEOF(0);                 // on EOF!

			// Unknown match op throws IllegalStateException
			try { FlatCstBuilderOps.matchSlowDispatch(b, 99, -1, 0, 0, 0L); fail(); } catch (IllegalStateException expected) {}

			// LeafSink callbacks directly
			b.acceptToken(0);
			b.acceptErrorToken(0);
			b.acceptMissingToken(new CommonToken(T_A, "<missing>"));

			// Slow paths with non-reusable predictSpine (custom error listener) + ResilientErrorStrategy opener attachment
			p.addErrorListener(new BaseErrorListener());
			p.setErrorHandler(new ResilientErrorStrategy());
			assertTrue(b.adaptivePredict(0) >= 1);
			assertNotNull(b.materializeActiveSpine());
			// throwNoViableAlt, throwFailedPredicate (2-arg & 3-arg), recover(re)
			try { b.throwNoViableAlt(1); fail(); } catch (NoViableAltException nve) { b.recover(nve); }
			try { b.throwFailedPredicate(5, "p()"); fail(); } catch (FailedPredicateException expected) {}
			try { b.throwFailedPredicate(5, "p()", "msg"); fail(); } catch (FailedPredicateException expected) {}
			b.syncChoiceMiss();

			// Exit root (slow path because matchedEOF == true)
			b.exitRule();
			FlatCst cst = b.finish();
			assertTrue(cst.getNodeCount() > 50);
		}
		finally {
			b.end();
			b.end(); // idempotent second end()
		}

		// 4. Depth-0 fast terminal (appendTerminalFast d == 0 -> lines 974-975), deferred sync flushed on end() when !matchedEOF,
		//    plus predictSlow RuntimeException resetting predictSpine
		CommonTokenStream ctsDepth0 = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		ctsDepth0.fill();
		Parser pDepth0 = makeParser(atn, ctsDepth0);
		FlatCstBuilder bDepth0 = FlatCstBuilder.begin(pDepth0);
		try {
			bDepth0.match(T_A); // d == 0 in appendTerminalFast!
			assertEquals(1, bDepth0.finish().getNodeCount());
		}
		finally {
			bDepth0.end();
		}

		CommonTokenStream cts2 = new CommonTokenStream(new ListTokenSource(makeToks(T_B, T_A)));
		Parser p2 = makeParser(atn, cts2);
		FlatCstBuilder b2 = FlatCstBuilder.begin(p2);
		try {
			b2.enterRule(0, 0, -1);
			b2.syncLa(1); // latches deferred sync at nullable state 1 on T_B
			b2.laAt(1);   // deferred active -> delegates to syncLa
			b2.matchKw(2, T_A, "a"); // slow matchKw mismatch -> matchKwSlow!
			b2.exitRule();
		}
		finally {
			b2.end(); // flushes deferred sync since !matchedEOF!
		}
		// predictSlow exception resets predictSpine to null
		Parser pBadPred = makeParser(atn, cts2);
		pBadPred.setInterpreter(new ParserATNSimulator(pBadPred, atn));
		FlatCstBuilder bBadPred = FlatCstBuilder.begin(pBadPred);
		try {
			bBadPred.enterRule(0, 0, -1);
			try {
				bBadPred.adaptivePredict(99); // ArrayIndexOutOfBounds -> resets predictSpine!
				fail();
			}
			catch (RuntimeException expected) {
				assertNull(bBadPred.predictSpine);
			}
			bBadPred.exitRule();
		}
		finally {
			bBadPred.end();
		}
	}

	@Test
	public void testFlatCstHybridSupportAndMaterializerEdgePaths() {
		ATN atn = buildAtn();
		List<Token> tokList = makeToks(T_A, T_B, T_C);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(tokList));
		cts.fill();
		Parser p = makeParser(atn, cts);

		// 1. FlatCstHybridSupport leaf queries: empty, OOB, rule node, terminal, error, synthetic, null tokens
		FlatCstBuilder noTokB = FlatCstBuilder.create(null, RULES);
		assertEquals(FlatCst.NONE, FlatCstHybridSupport.lastAppendedNodeIndex(noTokB));
		assertEquals(Token.INVALID_TYPE, FlatCstHybridSupport.nodeTokenType(noTokB, -1));
		assertEquals(Token.INVALID_TYPE, FlatCstHybridSupport.nodeTokenType(noTokB, 0));
		assertNull(FlatCstHybridSupport.nodeTokenText(noTokB, -1));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(noTokB, -1));
		int rNode = noTokB.enterRule(0, 1);
		assertEquals(Token.INVALID_TYPE, FlatCstHybridSupport.nodeTokenType(noTokB, rNode));
		assertNull(FlatCstHybridSupport.nodeTokenText(noTokB, rNode));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(noTokB, rNode));
		int tNoStream = noTokB.addToken(0);
		assertEquals(Token.INVALID_TYPE, FlatCstHybridSupport.nodeTokenType(noTokB, tNoStream));
		assertNull(FlatCstHybridSupport.nodeTokenText(noTokB, tNoStream));
		assertEquals(0, FlatCstHybridSupport.nodeTokenIndex(noTokB, tNoStream));
		int synNode = noTokB.addMissingToken(new CommonToken(T_B, "<missing b>"));
		assertEquals(T_B, FlatCstHybridSupport.nodeTokenType(noTokB, synNode));
		assertEquals("<missing b>", FlatCstHybridSupport.nodeTokenText(noTokB, synNode));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(noTokB, synNode));
		noTokB.exitRule();
		noTokB.end();

		// 2. spliceSubtree: null no-op, deep > 32 nesting (grows ctxStack!), negative ruleIdx, altNum > 0 & == 0,
		//    ErrorNode (real idx >= 0, missing idx < 0, null symbol), TerminalNode (real, missing, null symbol)
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			FlatCstHybridSupport.spliceSubtree(b, null); // no-op
			b.enterRule(0, 0, -1);
			int tNode = b.addToken(0);
			int eNode = b.addErrorToken(1);
			assertEquals(eNode, FlatCstHybridSupport.lastAppendedNodeIndex(b));
			assertEquals(T_A, FlatCstHybridSupport.nodeTokenType(b, tNode));
			assertEquals("a", FlatCstHybridSupport.nodeTokenText(b, tNode));
			assertEquals(0, FlatCstHybridSupport.nodeTokenIndex(b, tNode));
			assertEquals(T_B, FlatCstHybridSupport.nodeTokenType(b, eNode));
			assertEquals("b", FlatCstHybridSupport.nodeTokenText(b, eNode));
			assertEquals(1, FlatCstHybridSupport.nodeTokenIndex(b, eNode));

			// Build 40-deep nested ParserRuleContext subtree with all child variants
			CustomRuleCtx rootSub = new CustomRuleCtx(null, 1, -1, 2); // ruleIdx < 0 clamped to 0, altNum > 0!
			CustomRuleCtx cur = rootSub;
			for (int d = 0; d < 36; d++) {
				CustomRuleCtx child = new CustomRuleCtx(cur, 1, d % 2, d % 2 == 0 ? 1 : 0);
				cur.addChild(child);
				cur = child;
			}
			CommonToken realT = new CommonToken(T_A, "a"); realT.setTokenIndex(0);
			CommonToken missT = new CommonToken(T_B, "<m>"); missT.setTokenIndex(-1);
			CommonToken errReal = new CommonToken(T_C, "c"); errReal.setTokenIndex(2);
			CommonToken errMiss = new CommonToken(T_A, "<em1>"); errMiss.setTokenIndex(-1);
			cur.addChild(new TerminalNodeImpl(realT));
			cur.addChild(new TerminalNodeImpl(missT));
			cur.addChild(new TerminalNodeImpl(null));
			cur.addChild(new ErrorNodeImpl(errReal));
			cur.addChild(new ErrorNodeImpl(errMiss));
			cur.addChild(new ErrorNodeImpl(null));
			FlatCstHybridSupport.spliceSubtree(b, rootSub);
			b.exitRule();

			FlatCst cst = b.finish();
			ParserRuleContext mat = FlatCstMaterializer.materialize(cst);
			assertNotNull(mat);
			assertTrue(cst.toStringTree().contains("root"));
			assertTrue(FlatCstMaterializer.getRuleText(cst, cst.getRootIndex()).contains("a"));
		}
		finally {
			b.end();
		}

		// 3. FlatCstMaterializer edge paths:
		//    - empty CST -> materialize() == null, toStringTree() == ""
		//    - non-rule root -> materialize() throws IllegalStateException
		//    - rule with single empty rule, rule with > 64 nesting (grows stacks in materialize, getRuleText, toStringTree),
		//      null ruleNames / out-of-range ruleIdx -> "rule#N", null token text -> "<null>" / "null", EOF -> "<EOF>",
		//      resolveRuleStartTokenIndex / resolveRuleStopTokenIndex on leaf, empty rule, nested rules!
		FlatCst emptyCst = FlatCstBuilder.create(cts, RULES).finish();
		assertNull(FlatCstMaterializer.materialize(emptyCst));
		assertEquals("", emptyCst.toStringTree());

		FlatCstBuilder leafRootB = FlatCstBuilder.create(cts, RULES);
		leafRootB.addToken(0);
		FlatCst leafRootCst = leafRootB.finish();
		try {
			FlatCstMaterializer.materialize(leafRootCst);
			fail("expected IllegalStateException for non-rule root");
		}
		catch (IllegalStateException expected) {}
		assertEquals(0, FlatCstMaterializer.resolveRuleStartTokenIndex(leafRootCst, 0));
		assertEquals(0, FlatCstMaterializer.resolveRuleStopTokenIndex(leafRootCst, 0));

		// Empty root rule (with tokens -> sparse span start=0, stop=-1; without tokens -> NONE/NONE)
		FlatCstBuilder emptyRuleB = FlatCstBuilder.create(cts, null);
		emptyRuleB.enterRule(5, 0);
		emptyRuleB.exitRule();
		FlatCst emptyRuleCst = emptyRuleB.finish();
		assertEquals("rule#5", emptyRuleCst.toStringTree());
		assertEquals("", FlatCstMaterializer.getRuleText(emptyRuleCst, 0));
		assertEquals(0, FlatCstMaterializer.resolveRuleStartTokenIndex(emptyRuleCst, 0));
		assertEquals(FlatCst.NONE, FlatCstMaterializer.resolveRuleStopTokenIndex(emptyRuleCst, 0));

		FlatCstBuilder emptyNoTokB = FlatCstBuilder.create(null, null);
		emptyNoTokB.enterRule(5, 0);
		emptyNoTokB.exitRule();
		FlatCst emptyNoTokCst = emptyNoTokB.finish();
		assertEquals(FlatCst.NONE, FlatCstMaterializer.resolveRuleStartTokenIndex(emptyNoTokCst, 0));
		assertEquals(FlatCst.NONE, FlatCstMaterializer.resolveRuleStopTokenIndex(emptyNoTokCst, 0));

		FlatCstBuilder deepB = FlatCstBuilder.create(cts, new String[] { "r0" });
		for (int d = 0; d < 70; d++) {
			deepB.enterRule(d == 0 ? 0 : 9, 0); // rule 9 out of bounds of ruleNames -> "rule#9"!
		}
		CommonToken nullTextTok = new CommonToken(T_A, null);
		deepB.addMissingToken(nullTextTok);
		deepB.addToken(3); // EOF token!
		deepB.addToken(0);
		for (int d = 0; d < 70; d++) {
			deepB.exitRule();
		}
		FlatCst deepCst = deepB.finish();
		assertNotNull(FlatCstMaterializer.materialize(deepCst));
		String treeStr = deepCst.toStringTree();
		assertTrue(treeStr.contains("rule#9"));
		assertTrue(treeStr.contains("<null>"));
		assertTrue(treeStr.contains("<EOF>"));
		String ruleTxt = FlatCstMaterializer.getRuleText(deepCst, 0);
		assertTrue(ruleTxt.contains("null"));
		assertEquals(0, FlatCstMaterializer.resolveRuleStartTokenIndex(deepCst, 0));
		assertEquals(FlatCst.NONE, FlatCstMaterializer.resolveRuleStopTokenIndex(deepCst, 0));
	}

	@Test
	public void testFlatCstBuilderFastPathSlowFallbackAndMaterializerSparseNullTokens() throws Exception {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B, T_A)));
		cts.fill();
		ATN atn = buildAtn();
		Parser p = makeParser(atn, cts);

		// 1. FlatCstBuilder.enterRule L210 (base >= fs.length, startState < 0, n == kp.length)
		//    + pushRecursion L338 (startState < 0, n == kp.length, idx < deferredLivePrefix)
		//    + unrollRecursion L387 (d != recMark, isMatchedEOF, tokens == null)
		//    + match(state, ttype) L614 & consume(state) L681/684 (fastCommon==null, sessionState==null, tryConsumePacked==-1)
		FlatCstBuilder fb = FlatCstBuilder.begin(p);
		fb.enterRule(0, 0, 0, -1); // depth=1
		// Push depth past initial frameStack length (64 frames = 512 ints) -> hits base >= fs.length at L210!
		for (int i = 0; i < 66; i++) {
			fb.enterRule(0, 0, 0, 0);
		}
		// startState < 0 and out-of-range altNum on parser-attached enterRule -> L210 slow fallback
		fb.enterRule(0, 0, -1, 0);
		fb.exitRule();
		try {
			fb.enterRule(0, 99999, 0, 0);
			fail("expected IllegalArgumentException for OOB altNum");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("altNum"));
		}
		for (int i = 0; i < 66; i++) {
			fb.exitRule();
		}
		// Match first token so stopTok >= 0, then hit pushRecursion with startState < 0, OOB altNum, and idx < deferredLivePrefix
		fb.match(0, T_A);
		int mark = fb.enterRecursionRule(0, 0, 0, 0);
		fb.match(0, T_B);
		fb.pushRecursion(0, 1, -1); // startState < 0 -> L338!
		try {
			fb.pushRecursion(0, 99999, 0); // OOB altNum -> L338!
			fail("expected IllegalArgumentException for OOB altNum");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("altNum"));
		}
		fb.deferredLivePrefix = fb.depth;
		fb.pushRecursion(0, 2, 0); // idx < deferredLivePrefix -> L338!
		// Also pushRecursionSlow where parent's OFF_LAST_CHILD != prev (FlatCstBuilderOps L349)
		int pLastSlot = ((fb.depth - 2) << FlatCstBuilder.FRAME_SHIFT) + FlatCstBuilder.OFF_LAST_CHILD;
		int savedLast = fb.frameStack[pLastSlot];
		fb.frameStack[pLastSlot] = FlatCst.NONE;
		fb.pushRecursion(0, 3, -1);
		fb.frameStack[pLastSlot] = savedLast;
		fb.deferredLivePrefix = 0;
		// unrollRecursion with wrong recMark (d != recMark -> L387)
		try {
			fb.unrollRecursion(mark + 9);
			fail("expected IllegalStateException for mismatched recMark");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("Mismatched"));
		}
		// consume(state) when tryConsumePacked returns -1 (errorRecoveryMode == true -> L684!)
		class ErrToggleStrategy extends DefaultErrorStrategy {
			void enterErr(Parser r) { beginErrorCondition(r); }
			void exitErr(Parser r) { endErrorCondition(r); }
		}
		ErrToggleStrategy desRec = new ErrToggleStrategy();
		p.setErrorHandler(desRec);
		desRec.enterErr(p);
		fb.consume(0); // tryConsumePacked returns -1 in errorRecoveryMode -> consumeSlow (L684)!
		desRec.exitErr(p);
		// matchEOF + pushRecursion (L338 isMatchedEOF) + unrollRecursion (L387 isMatchedEOF)
		fb.matchEOF(0);
		fb.pushRecursion(0, 1, 0);
		fb.unrollRecursion(mark);
		fb.exitRule();
		// FlatCstBuilderOps.releaseScratch mismatched array lengths (L130: parentIdx, firstChild, nextSibling)
		fb.parentIdx = new int[1];
		FlatCst built = fb.finish();
		assertNotNull(built);
		for (int mismatchKind = 0; mismatchKind < 2; mismatchKind++) {
			CommonTokenStream mCts = new CommonTokenStream(new ListTokenSource(makeToks(T_A)));
			mCts.fill();
			FlatCstBuilder fbMis = FlatCstBuilder.begin(makeParser(atn, mCts));
			fbMis.enterRule(0, 0, 0, -1);
			fbMis.exitRule();
			if (mismatchKind == 0) {
				fbMis.firstChild = new int[1];
			}
			else {
				fbMis.nextSibling = new int[1];
			}
			assertNotNull(fbMis.finish());
		}

		// FlatCstBuilder L387 (tokens == null in unrollRecursion), L614/L681 (sessionState == null)
		Parser pNullTok = makeParser(atn, null);
		FlatCstBuilder fbNullTok = FlatCstBuilder.begin(pNullTok);
		fbNullTok.enterRule(0, 0, 0, -1);
		int nMark = fbNullTok.enterRecursionRule(0, 0, 0, 0);
		fbNullTok.lastConsumedTokIdx = 0;
		fbNullTok.unrollRecursion(nMark);
		fbNullTok.exitRule();
		assertNotNull(fbNullTok.finish());

		CommonTokenStream stNullCts = new CommonTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		stNullCts.fill();
		FlatCstBuilder fbStNull = FlatCstBuilder.begin(makeParser(atn, stNullCts));
		fbStNull.enterRule(0, 0, 0, -1);
		fbStNull.sessionState = null;
		fbStNull.match(0, T_A); // L614 st == null!
		fbStNull.consume(0); // L681 st == null!
		fbStNull.exitRule();
		assertNotNull(fbStNull.finish());

		// match(state, ttype) & consume(state) with non-CommonTokenStream (fastCommon == null -> L614, L681)
		org.antlr.v4.runtime.BufferedTokenStream plainBts =
			new org.antlr.v4.runtime.BufferedTokenStream(new ListTokenSource(makeToks(T_A, T_B)));
		plainBts.fill();
		Parser pPlain = makeParser(atn, plainBts);
		FlatCstBuilder fbPlain = FlatCstBuilder.begin(pPlain);
		fbPlain.enterRule(0, 0, 0, -1);
		fbPlain.match(0, T_A); // fastCommon == null -> L614!
		fbPlain.consume(0); // fastCommon == null -> L681!
		fbPlain.exitRule();
		assertNotNull(fbPlain.finish());

		// FlatCstBuilderOps L615: syncOrRecoverSlow(SYNC_LA) twice on nullable decision state (deferredSyncState >= 0)
		ATN optAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState oS = new RuleStartState(); oS.ruleIndex = 0;
		BasicBlockStartState oBlk = new BasicBlockStartState(); oBlk.ruleIndex = 0;
		BasicState oA = new BasicState(); oA.ruleIndex = 0;
		BlockEndState oEnd = new BlockEndState(); oEnd.ruleIndex = 0;
		RuleStopState oStop = new RuleStopState(); oStop.ruleIndex = 0;
		oS.stopState = oStop; oBlk.endState = oEnd;
		for (ATNState st : new ATNState[] { oS, oBlk, oA, oEnd, oStop }) {
			st.stateNumber = optAtn.states.size(); optAtn.addState(st);
		}
		oBlk.decision = 0; optAtn.decisionToState.add(oBlk);
		oS.addTransition(new EpsilonTransition(oBlk));
		oBlk.addTransition(new EpsilonTransition(oA));
		oBlk.addTransition(new EpsilonTransition(oEnd));
		oA.addTransition(new AtomTransition(oEnd, T_A));
		oEnd.addTransition(new EpsilonTransition(oStop));
		optAtn.ruleToStartState = new RuleStartState[] { oS };
		optAtn.ruleToStopState = new RuleStopState[] { oStop };
		CommonTokenStream optCts = new CommonTokenStream(new ListTokenSource(makeToks(T_B)));
		optCts.fill();
		Parser pOpt = makeParser(optAtn, optCts);
		FlatCstBuilder fbOpt = FlatCstBuilder.begin(pOpt);
		fbOpt.enterRule(0, 0, oS.stateNumber, -1);
		FlatCstBuilderOps.syncOrRecoverSlow(fbOpt, FlatCstBuilderOps.SYNC_LA, oBlk.stateNumber, null); // latches deferredSyncState >= 0
		FlatCstBuilderOps.syncOrRecoverSlow(fbOpt, FlatCstBuilderOps.SYNC_LA, oBlk.stateNumber, null); // deferredSyncState >= 0 already -> L615!
		fbOpt.exitRule();
		fbOpt.finish();

		// FlatCst L251: getTokenType on KIND_TERMINAL and KIND_ERROR when tokens == null
		FlatCst nullTokCst = new FlatCst(
			new int[] { (FlatCst.KIND_TERMINAL << 30), (FlatCst.KIND_ERROR << 30) },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			0, null, RULES, null, null, null, null);
		assertEquals(Token.INVALID_TYPE, nullTokCst.getTokenType(0));
		assertEquals(Token.INVALID_TYPE, nullTokCst.getTokenType(1));

		// 2. FlatCstMaterializer L123-124 (sparse rule with startIdx >= 0, stopIdx >= 0, tokens == null)
		FlatCst sparseNullToks = new FlatCst(
			new int[] { (0 << FlatCst.RULE_INDEX_SHIFT) },
			new int[] { FlatCst.NONE },
			new int[] { FlatCst.NONE },
			new int[] { FlatCst.NONE },
			0, null, RULES, null,
			new int[] { 0 }, new int[] { 0 }, new int[] { 1 });
		ParserRuleContext matNull = FlatCstMaterializer.materialize(sparseNullToks);
		assertNotNull(matNull);
		assertNull(matNull.start);
		assertNull(matNull.stop);
	}
}
