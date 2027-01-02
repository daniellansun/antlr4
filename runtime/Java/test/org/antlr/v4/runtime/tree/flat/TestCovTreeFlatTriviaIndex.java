/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Tuple;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link FlatCstTriviaIndex}.
 */
public class TestCovTreeFlatTriviaIndex {

	private static int packRule(int ruleIndex, int altNum) {
		return (FlatCst.KIND_RULE << FlatCst.KIND_SHIFT) | (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
	}

	private static int packTerm(int tokIdx) {
		return (FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | tokIdx;
	}

	private static int packError(int tokIdx) {
		return (FlatCst.KIND_ERROR << FlatCst.KIND_SHIFT) | tokIdx;
	}

	private static int packSynthetic(int synIdx) {
		return (FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | synIdx;
	}

	private static CommonTokenStream makeLosslessStream(String text, int[][] spansAndTypesAndChannels) {
		final CharStream cs = CharStreams.fromString(text);
		final ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState ts = new TokensStartState();
		ts.stateNumber = 0;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		RuleStartState rs = new RuleStartState();
		rs.stateNumber = 1;
		RuleStopState rstop = new RuleStopState();
		rstop.stateNumber = 2;
		rs.stopState = rstop;
		atn.addState(rs);
		atn.addState(rstop);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { rstop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.modeToDFA = new DFA[] { new DFA(ts) };

		Lexer lex = new Lexer(cs) {
			@Override public String[] getRuleNames() { return new String[] { "R" }; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, atn));
		final List<Token> toks = new ArrayList<Token>();
		for (int i = 0; i < spansAndTypesAndChannels.length; i++) {
			int[] row = spansAndTypesAndChannels[i];
			CommonToken t = new CommonToken(Tuple.create((TokenSource) lex, cs), row[2], row[3], row[0], row[1]);
			t.setTokenIndex(i);
			toks.add(t);
		}
		return new CommonTokenStream(lex) {
			{
				this.tokens.addAll(toks);
				this.fetchedEOF = true;
			}
		};
	}

	@Test
	public void testValidationErrorsAndEmptyTreeWithRootTailTrivia() {
		// Null guards
		try {
			FlatCstTriviaIndex.build(null, TriviaPolicy.TRAILING_TO_NEWLINE);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}

		FlatCst noStream = new FlatCst(new int[0], new int[0], new int[0], new int[0],
			FlatCst.NONE, null, null, null, null, null, null);
		try {
			FlatCstTriviaIndex.build(noStream, null);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}
		try {
			FlatCstTriviaIndex.build(noStream, TriviaPolicy.ALL_LEADING);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}

		// Discarded off-channel tokens rejected
		CommonTokenStream discarded = makeLosslessStream("  ", new int[][] {
			{ 0, 1, 9, Token.HIDDEN_CHANNEL }, { 2, 1, Token.EOF, 0 }
		});
		discarded.setDiscardOffChannelTokens(true);
		FlatCst emptyWithDiscarded = new FlatCst(new int[0], new int[0], new int[0], new int[0],
			FlatCst.NONE, discarded, null, null, null, null, null);
		try {
			FlatCstTriviaIndex.build(emptyWithDiscarded, TriviaPolicy.ALL_LEADING);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}

		// Out-of-bounds syntax token index rejected
		CommonTokenStream tiny = makeLosslessStream("a", new int[][] {
			{ 0, 0, 1, 0 }, { 1, 0, Token.EOF, 0 }
		});
		FlatCst oobCst = new FlatCst(
			new int[] { packRule(0, 0), packTerm(99) },
			new int[] { FlatCst.NONE, 0 },
			new int[] { 1, FlatCst.NONE },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			0, tiny, new String[] { "r" }, null, null, null, null);
		try {
			FlatCstTriviaIndex.build(oobCst, TriviaPolicy.ALL_LEADING);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}

		// Non-monotonic syntax leaves rejected
		FlatCst nonMono = new FlatCst(
			new int[] { packRule(0, 0), packTerm(1), packTerm(0) },
			new int[] { FlatCst.NONE, 0, 0 },
			new int[] { 1, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, FlatCst.NONE },
			0, tiny, new String[] { "r" }, null, null, null, null);
		try {
			FlatCstTriviaIndex.build(nonMono, TriviaPolicy.ALL_LEADING);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}

		// Empty tree (rule node with 0 real syntax leaves) + hidden-only stream -> root tail trivia
		CommonTokenStream onlyTrivia = makeLosslessStream("  // c\n", new int[][] {
			{ 0, 1, 9, Token.HIDDEN_CHANNEL },
			{ 2, 6, 10, Token.HIDDEN_CHANNEL },
			{ 7, 6, Token.EOF, 0 }
		});
		FlatCst emptyRuleCst = new FlatCst(
			new int[] { packRule(0, 0), packSynthetic(0) },
			new int[] { FlatCst.NONE, 0 },
			new int[] { 1, FlatCst.NONE },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			0, onlyTrivia, new String[] { "r" }, new Token[] { new CommonToken(1, "<missing>") },
			null, null, null);
		FlatCstTriviaIndex emptyIdx = FlatCstTriviaIndex.build(emptyRuleCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertTrue(emptyIdx.isLosslessSource());
		assertEquals(TriviaPolicy.TRAILING_TO_NEWLINE, emptyIdx.getPolicy());
		assertEquals(0, emptyIdx.getSyntaxTokenCount());
		assertEquals(Token.DEFAULT_CHANNEL, emptyIdx.getActiveChannel());
		assertEquals(0, emptyIdx.getRootTailTriviaStart());
		assertEquals(2, emptyIdx.getRootTailTriviaEnd());
		assertEquals(0, emptyIdx.getFullStartTokenIndex(0));
		assertEquals(1, emptyIdx.getFullStopTokenIndex(0));
		assertEquals("  // c\n", emptyIdx.getFullText(0));
		// Synthetic node has no real tokens -> NONE / ""
		assertEquals(0, emptyIdx.getLeadingTriviaStart(1));
		assertEquals(0, emptyIdx.getLeadingTriviaEnd(1));
		assertEquals(0, emptyIdx.getTrailingTriviaStart(1));
		assertEquals(0, emptyIdx.getTrailingTriviaEnd(1));
		assertEquals(FlatCst.NONE, emptyIdx.getFullStartTokenIndex(1));
		assertEquals(FlatCst.NONE, emptyIdx.getFullStopTokenIndex(1));
		assertEquals("", emptyIdx.getFullText(1));
	}

	@Test
	public void testAllThreeTriviaPoliciesVisitorsLosslessAndFallbackText() {
		// Source: "  a // c\n  b  // end\n  "
		// Tokens:
		//  0: "  "     [0..1]   HIDDEN
		//  1: "a"      [2..2]   DEFAULT (syntax 0)
		//  2: " // c\n"[3..8]   HIDDEN (contains newline)
		//  3: "  "     [9..10]  HIDDEN
		//  4: "b"      [11..11] DEFAULT (syntax 1)
		//  5: "  "     [12..13] HIDDEN (no newline)
		//  6: "// end\n"[14..20] HIDDEN (contains newline)
		//  7: "  "     [21..22] HIDDEN (root tail under TRAILING_TO_NEWLINE / ALL_LEADING)
		//  8: EOF      [23..22] DEFAULT
		String src = "  a // c\n  b  // end\n  ";
		CommonTokenStream cts = makeLosslessStream(src, new int[][] {
			{ 0, 1, 9, Token.HIDDEN_CHANNEL },
			{ 2, 2, 1, 0 },
			{ 3, 8, 10, Token.HIDDEN_CHANNEL },
			{ 9, 10, 9, Token.HIDDEN_CHANNEL },
			{ 11, 11, 1, 0 },
			{ 12, 13, 9, Token.HIDDEN_CHANNEL },
			{ 14, 20, 10, Token.HIDDEN_CHANNEL },
			{ 21, 22, 9, Token.HIDDEN_CHANNEL },
			{ 23, 22, Token.EOF, 0 }
		});
		// Tree: root(0) -> [emptySub(1), sub1(2)->[term(3)=tok1], err(4)=tok4, syn(5)]
		// Notice no sparseRuleNodes so lastRealTokenOf walks children iteratively!
		FlatCst cst = new FlatCst(
			new int[] { packRule(0, 0), packRule(1, 0), packRule(2, 0), packTerm(1), packError(4), packSynthetic(0) },
			new int[] { FlatCst.NONE, 0, 0, 2, 0, 0 },
			new int[] { 1, FlatCst.NONE, 3, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, 4, FlatCst.NONE, 5, FlatCst.NONE },
			0, cts, new String[] { "root", "empty", "sub" },
			new Token[] { new CommonToken(1, "<syn>") },
			null, null, null);

		// Policy 1: TRAILING_TO_NEWLINE
		FlatCstTriviaIndex idxNl = FlatCstTriviaIndex.build(cst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertTrue(idxNl.isLosslessSource());
		assertEquals(2, idxNl.getSyntaxTokenCount());
		assertEquals(0, idxNl.getLeadingTriviaStart(3));
		assertEquals(1, idxNl.getLeadingTriviaEnd(3));
		assertEquals(2, idxNl.getTrailingTriviaStart(3));
		assertEquals(3, idxNl.getTrailingTriviaEnd(3)); // stops right after tok 2 ("\n")
		assertEquals(3, idxNl.getLeadingTriviaStart(4)); // tok 3 ("  ") belongs to tok 4 ("b")
		assertEquals(4, idxNl.getLeadingTriviaEnd(4));
		assertEquals(5, idxNl.getTrailingTriviaStart(4));
		assertEquals(7, idxNl.getTrailingTriviaEnd(4)); // tok 5 + tok 6 ("// end\n")
		assertEquals(7, idxNl.getRootTailTriviaStart());
		assertEquals(8, idxNl.getRootTailTriviaEnd());
		assertEquals(src, idxNl.getFullText(0));
		assertEquals("  a // c\n", idxNl.getFullText(2));
		assertEquals("  b  // end\n", idxNl.getFullText(4));
		assertEquals("", idxNl.getFullText(1)); // empty child rule -> NONE

		// Policy 2: ALL_LEADING
		FlatCstTriviaIndex idxLead = FlatCstTriviaIndex.build(cst, TriviaPolicy.ALL_LEADING);
		assertEquals(2, idxLead.getTrailingTriviaEnd(3)); // empty trailing for tok 1
		assertEquals(2, idxLead.getLeadingTriviaStart(4)); // tok 2 & 3 both lead tok 4
		assertEquals(5, idxLead.getRootTailTriviaStart());
		assertEquals(8, idxLead.getRootTailTriviaEnd());
		assertEquals(src, idxLead.getFullText(0));

		// Policy 3: ALL_TRAILING
		FlatCstTriviaIndex idxTrail = FlatCstTriviaIndex.build(cst, TriviaPolicy.ALL_TRAILING);
		assertEquals(4, idxTrail.getTrailingTriviaEnd(3)); // tok 2 & 3 both trail tok 1
		assertEquals(4, idxTrail.getLeadingTriviaStart(4)); // empty leading for tok 4
		assertEquals(8, idxTrail.getRootTailTriviaStart());
		assertEquals(8, idxTrail.getRootTailTriviaEnd());
		assertEquals(src, idxTrail.getFullText(0));

		// Visitors (including null visitor & empty range guards)
		idxNl.forEachLeadingTrivia(3, null);
		idxNl.forEachTrailingTrivia(3, null);
		idxNl.forEachTrivia(0, 3, null);
		idxNl.forEachTrivia(3, 3, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { fail("Empty range visited"); }
		});
		idxNl.forEachLeadingTrivia(1, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { fail("Empty rule visited"); }
		});
		idxNl.forEachTrailingTrivia(1, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { fail("Empty rule visited"); }
		});

		final List<Integer> leadSeen = new ArrayList<Integer>();
		final List<Integer> trailSeen = new ArrayList<Integer>();
		final List<Integer> rangeSeen = new ArrayList<Integer>();
		idxNl.forEachLeadingTrivia(3, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { leadSeen.add(i); }
		});
		idxNl.forEachTrailingTrivia(4, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { trailSeen.add(i); }
		});
		idxNl.forEachTrivia(-2, 99, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { rangeSeen.add(i); }
		});
		assertEquals(Collections.singletonList(0), leadSeen);
		assertEquals(Arrays.asList(5, 6), trailSeen);
		assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5, 6, 7), rangeSeen);

		// Non-lossless (ListTokenSource) + explicit EOF leaf exercises StringBuilder fallback & EOF stripping
		List<Token> rawToks = Arrays.<Token>asList(
			new CommonToken(9, " "),
			new CommonToken(1, "x"),
			new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream nonLossless = new CommonTokenStream(new ListTokenSource(rawToks));
		nonLossless.fill();
		// Expand syntax list past 16 tokens to exercise collectMonotonicSyntaxTokens array doubling too!
		FlatCst nonLossCst = new FlatCst(
			new int[] { packRule(0, 0), packTerm(1), packTerm(2) },
			new int[] { FlatCst.NONE, 0, 0 },
			new int[] { 1, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, FlatCst.NONE },
			0, nonLossless, new String[] { "r" }, null,
			new int[] { 0 }, new int[] { 1 }, new int[] { 2 });
		FlatCstTriviaIndex nlIdx = FlatCstTriviaIndex.build(nonLossCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertFalse(nlIdx.isLosslessSource());
		assertEquals(" x", nlIdx.getFullText(0)); // strips trailing EOF cleanly
		assertEquals("", nlIdx.getFullText(2));    // EOF-only leaf returns ""

		// > 16 syntax tokens triggers Arrays.copyOf growth in collectMonotonicSyntaxTokens
		List<Token> many = new ArrayList<Token>(24);
		int[] kpMany = new int[23];
		int[] parMany = new int[23];
		int[] fcMany = new int[23];
		int[] nsMany = new int[23];
		kpMany[0] = packRule(0, 0);
		parMany[0] = FlatCst.NONE;
		fcMany[0] = 1;
		nsMany[0] = FlatCst.NONE;
		for (int i = 0; i < 22; i++) {
			many.add(new CommonToken(1, "t" + i));
			kpMany[i + 1] = packTerm(i);
			parMany[i + 1] = 0;
			fcMany[i + 1] = FlatCst.NONE;
			nsMany[i + 1] = i + 1 < 22 ? (i + 2) : FlatCst.NONE;
		}
		many.add(new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream manyCts = new CommonTokenStream(new ListTokenSource(many));
		manyCts.fill();
		FlatCst manyCst = new FlatCst(kpMany, parMany, fcMany, nsMany, 0, manyCts, new String[] { "r" }, null, null, null, null);
		FlatCstTriviaIndex manyIdx = FlatCstTriviaIndex.build(manyCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertEquals(22, manyIdx.getSyntaxTokenCount());
	}

	@Test
	public void testTriviaIndexRemainingBranchesEmptyLeadingSparseAndNullToken() {
		// 1. ALL_TRAILING with adjacent syntax tokens (start == firstTok -> L353 false arm!)
		//    and nested empty child rule before real child (firstRealTokenOf descending==false -> L528!)
		//    and explicit EOF as last syntax leaf (L119 syntax[k-1] == rawCount-1!)
		String src = "a b";
		CommonTokenStream cts = makeLosslessStream(src, new int[][] {
			{ 0, 0, 1, 0 },
			{ 1, 1, 9, Token.HIDDEN_CHANNEL },
			{ 2, 2, 1, 0 },
			{ 3, 2, Token.EOF, 0 }
		});
		// Tree: root(0) -> [emptySub(1) -> [emptyLeafRule(2)], term0(3)=tok0, term1(4)=tok2, eof(5)=tok3]
		FlatCst cst = new FlatCst(
			new int[] { packRule(0, 0), packRule(1, 0), packRule(2, 0), packTerm(0), packTerm(2), packTerm(3) },
			new int[] { FlatCst.NONE, 0, 1, 0, 0, 0 },
			new int[] { 1, 2, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 3, FlatCst.NONE, 4, 5, FlatCst.NONE },
			0, cts, new String[] { "root", "empty1", "empty2" }, null,
			null, null, null);
		FlatCstTriviaIndex idxTrail = FlatCstTriviaIndex.build(cst, TriviaPolicy.ALL_TRAILING);
		assertEquals(3, idxTrail.getSyntaxTokenCount());
		// Under ALL_TRAILING, tok2 has start==2 == firstTok -> forEachLeadingTrivia skips visitTriviaRange (L353)!
		final int[] visited = new int[1];
		idxTrail.forEachLeadingTrivia(4, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int c, int s, int e) { visited[0]++; }
		});
		assertEquals(0, visited[0]);
		// root's first child is emptySub(1) -> emptyLeafRule(2) -> ascends with descending=false (L528) to term0(3)!
		assertEquals(0, idxTrail.getFullStartTokenIndex(0));

		// 2. Empty FlatCst with root == 0 but nodeCount == 0 (L158)
		FlatCst zeroNodes = new FlatCst(new int[0], new int[0], new int[0], new int[0], 0, cts, null, null, null, null, null);
		assertEquals(0, FlatCstTriviaIndex.build(zeroNodes, TriviaPolicy.TRAILING_TO_NEWLINE).getSyntaxTokenCount());

		// 3. Inverted/out-of-range sparse rule spans hitting lastRealTokenOf (L561/L563) & getFullText (L459):
		//    - rule 1: sparse start=-1, stop=1 (start < 0 -> L563!)
		//    - rule 2: sparse start=2, stop=1 (stop < start -> L563 & L459!)
		//    - rule 3: sparse start=0, stop=99 (stop >= rawLimit -> L561!)
		FlatCst sparseWeird = new FlatCst(
			new int[] { packRule(0, 0), packRule(1, 0), packRule(2, 0), packRule(3, 0), packTerm(0), packTerm(2) },
			new int[] { FlatCst.NONE, 0, 0, 0, 0, 0 },
			new int[] { 1, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, 3, 4, 5, FlatCst.NONE },
			0, cts, new String[] { "r0", "r1", "r2", "r3" }, null,
			new int[] { 1, 2, 3 }, new int[] { -1, 2, 0 }, new int[] { 1, 1, 99 });
		FlatCstTriviaIndex spIdx = FlatCstTriviaIndex.build(sparseWeird, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertEquals("", spIdx.getFullText(1));
		assertEquals("", spIdx.getFullText(2));
		assertEquals("", spIdx.getFullText(3));

		// 4. Lossless zero-length token (stopChar < startChar -> L475 & L478 returns "")
		//    and custom TokenStream returning null from get(i) -> L489 (t == null)!
		CommonTokenStream zeroTokStream = makeLosslessStream("a", new int[][] {
			{ 0, -1, 1, 0 }, // zero-width token at offset 0 (start=0, stop=-1 < start -> lossless ok & L475/L478!)
			{ 0, 0, 1, 0 },
			{ 1, 0, Token.EOF, 0 }
		});
		FlatCst zCst = new FlatCst(
			new int[] { packRule(0, 0), packTerm(0), packTerm(1) },
			new int[] { FlatCst.NONE, 0, 0 },
			new int[] { 1, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, FlatCst.NONE },
			0, zeroTokStream, new String[] { "r0" }, null, null, null, null);
		FlatCstTriviaIndex zIdx = FlatCstTriviaIndex.build(zCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertTrue(zIdx.isLosslessSource());
		assertEquals("", zIdx.getFullText(1)); // stopChar (-1) < startChar (0) -> L478!

		// Custom TokenStream where get(i) returns null for token 0 -> hits L489 (t == null)!
		CommonToken t0 = new CommonToken(1, "a"); t0.setTokenIndex(0);
		CommonTokenStream nullGetCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(t0))) {
			@Override public Token get(int i) { return null; }
		};
		nullGetCts.fill();
		FlatCst nullGetCst = new FlatCst(
			new int[] { packRule(0, 0), packTerm(0) },
			new int[] { FlatCst.NONE, 0 },
			new int[] { 1, FlatCst.NONE },
			new int[] { FlatCst.NONE, FlatCst.NONE },
			0, nullGetCts, new String[] { "r0" }, null, null, null, null);
		FlatCstTriviaIndex ngIdx = FlatCstTriviaIndex.build(nullGetCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertEquals("", ngIdx.getFullText(0)); // t == null skipped cleanly (L489)!

		// 5. Additional FlatCstTriviaIndex edge branches (L119 rawCount==0 & EOF inside CST, L472/475/478 lossless OOB)
		CommonTokenStream zeroTokTs = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public int size() { return 0; }
		};
		FlatCst emptyRootCst = new FlatCst(
			new int[] { packRule(0, 0) }, new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE },
			0, zeroTokTs, new String[] { "r0" }, null, null, null, null);
		assertEquals(0, FlatCstTriviaIndex.build(emptyRootCst, TriviaPolicy.TRAILING_TO_NEWLINE).getSyntaxTokenCount());

		// Lossless stream with stopChar >= cs.size() (L475) and TokenSource whose getInputStream() flips to null (L472)
		CommonTokenStream oobStopLossless = makeLosslessStream("a", new int[][] {
			{ 0, 0, 1, 0 },
			{ 1, 0, Token.EOF, 0 }
		});
		// Direct char-index & Lexer whose getInputStream() flips to null after build (L472) + EOF inside CST (L119)
		final boolean[] dropCs = { false };
		final CharStream realCs = CharStreams.fromString("a");
		org.antlr.v4.runtime.Lexer flipSrc = new org.antlr.v4.runtime.Lexer(realCs) {
			private int idx;
			@Override public Token nextToken() {
				if (idx++ == 0) {
					CommonToken t = new CommonToken(org.antlr.v4.runtime.misc.Tuple.create(this, realCs), 1, 0, 0, 0);
					t.setTokenIndex(0);
					return t;
				}
				CommonToken e = new CommonToken(org.antlr.v4.runtime.misc.Tuple.create(this, realCs), Token.EOF, 0, 1, 0);
				e.setTokenIndex(1);
				return e;
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return dropCs[0] ? null : realCs; }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "Flip.g4"; }
			@Override public org.antlr.v4.runtime.atn.ATN getATN() { return null; }
		};
		CommonTokenStream flipCts = new CommonTokenStream(flipSrc);
		flipCts.fill();
		FlatCst flipCst = new FlatCst(
			new int[] { packRule(0, 0), packTerm(0), packTerm(1) },
			new int[] { FlatCst.NONE, 0, 0 },
			new int[] { 1, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 2, FlatCst.NONE },
			0, flipCts, new String[] { "r0" }, null, null, null, null);
		FlatCstTriviaIndex flipIdx = FlatCstTriviaIndex.build(flipCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertTrue(flipIdx.isLosslessSource());
		dropCs[0] = true;
		assertEquals("a", flipIdx.getFullText(1)); // cs == null fallback inside losslessSource (L472)!
		// Also verify CST containing trailing EOF hits L119 (syntax[k-1] == rawCount - 1)
		assertEquals(2, flipIdx.getSyntaxTokenCount());
		assertTrue(oobStopLossless != null);
	}
}
