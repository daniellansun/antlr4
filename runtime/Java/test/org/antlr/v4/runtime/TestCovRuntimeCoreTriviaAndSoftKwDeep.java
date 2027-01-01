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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.Trees;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.junit.Test;

import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted deep-branch coverage tests for {@link SoftKeywordSupport},
 * {@link FlatCstTriviaBridge}, {@link FlatCstTriviaIndex},
 * {@link ResilientErrorStrategy}, and {@link Trees}.
 */
public class TestCovRuntimeCoreTriviaAndSoftKwDeep {

	private static final int T_ID = 1;
	private static final int T_WS = 2;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "' '" },
		new String[] { null, "ID", "WS" });

	@Test
	public void testSoftKeywordSupportDeepEdgeBranches() {
		// 1. textEqualsCodePoint: start < 0 -> delegates to cs.getText; stop < start - 1; supplementary 32-bit shorter/longer expected
		CodePointBuffer.Builder cb32 = CodePointBuffer.builder(8);
		cb32.append(CharBuffer.wrap("\uD83D\uDE00a"));
		CodePointCharStream cs32 = CodePointCharStream.fromBuffer(cb32.build());
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 1, "\uD83D\uDE00a"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 1, "x"));      // utf16Len < cpLen
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 0, "\uD83D\uDE00a")); // pos > stop
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 1, "\uD83D\uDE00"));  // pos != stop + 1

		// 2. textEqualsStreamRange with null expected on non-CodePointCharStream (returning null vs non-null) & CodePointCharStream
		CharStream nullTextCs = new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 5; }
			@Override public String getSourceName() { return "nullText"; }
		};
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 0, 1, null));
		assertFalse(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 0, 10, null));
		assertFalse(SoftKeywordSupport.textEqualsStreamRange(CharStreams.fromString("ab"), 0, 1, null));
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 0, 10, "<EOF>"));

		// 3. tokenTextEquals with non-CommonToken (custom Token returning null & non-null text)
		Token customNullTok = new Token() {
			@Override public String getText() { return null; }
			@Override public int getType() { return T_ID; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		assertFalse(SoftKeywordSupport.tokenTextEquals(null, "a"));
		assertTrue(SoftKeywordSupport.tokenTextEquals(customNullTok, null));
		assertFalse(SoftKeywordSupport.tokenTextEquals(customNullTok, "a"));

		// 4. kwCommonStreamMulti when cts.p == -1 (setupOnChannelBase inside kwCommonStreamMulti!) + matchKw in errorRecoveryMode
		ATN atn = new ATN(ATNType.PARSER, T_WS);
		RuleStartState rs = new RuleStartState();
		RuleStopState re = new RuleStopState();
		rs.stopState = re;
		BasicState s1 = new BasicState();
		rs.stateNumber = 0; rs.ruleIndex = 0; atn.addState(rs);
		s1.stateNumber = 1; s1.ruleIndex = 0; atn.addState(s1);
		re.stateNumber = 2; re.ruleIndex = 0; atn.addState(re);
		rs.addTransition(new EpsilonTransition(s1));
		s1.addTransition(new AtomTransition(re, T_ID));
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { re };
		atn.clearDFA();

		List<Token> list = Arrays.<Token>asList(
			new CommonToken(T_ID, "alpha"),
			new CommonToken(T_ID, "beta"),
			new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(list));
		@SuppressWarnings("deprecation")
		Parser p = new Parser(cts) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
				_ctx = new ParserRuleContext();
			}
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Kw.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		assertEquals(-1, cts.p);
		assertTrue(SoftKeywordSupport.kw(p, 2, "beta")); // triggers cts.p == -1 setup inside kwCommonStreamMulti!
		assertFalse(SoftKeywordSupport.kw(p, 1, "nope"));
		// matchKw while in errorRecoveryMode == true triggers parser._reportMatchSlow()!
		((DefaultErrorStrategy) p.getErrorHandler()).beginErrorCondition(p);
		Token matched = SoftKeywordSupport.matchKw(p, 1, T_ID, "alpha");
		assertEquals("alpha", matched.getText());
		assertFalse(p.errorRecoveryMode);
	}

	@Test
	public void testFlatCstTriviaBridgeIndexResilientAndTreesDeepBranches() {
		// 1. FlatCstTriviaBridge: stringContainsNewline(null), getCharStream(null source), isLexerIncrementalPure (null interp / null ATN / null state)
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 5; }
			@Override public String getSourceName() { return "n"; }
		}, 0, 1));
		BufferedTokenStream noSrcBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public TokenSource getTokenSource() { return null; }
		};
		assertNull(FlatCstTriviaBridge.getCharStream(noSrcBts));

		@SuppressWarnings("deprecation")
		Lexer nullInterpLex = new Lexer() {
			{ setInterpreter(null); }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return null; }
		};
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(nullInterpLex));

		// 2. FlatCstTriviaIndex: binarySearch miss (slot < 0) when a leaf token index was skipped during build,
		//    getFullText with stopChar < startChar (empty zero-length token range) & EOF-only range
		CommonToken t0 = new CommonToken(T_ID, "a"); t0.setStartIndex(0); t0.setStopIndex(0); t0.setTokenIndex(0);
		CommonToken t1 = new CommonToken(T_ID, "b"); t1.setStartIndex(1); t1.setStopIndex(0); t1.setTokenIndex(1); // stop < start!
		CommonToken t2 = new CommonToken(Token.EOF, "<EOF>"); t2.setStartIndex(-1); t2.setStopIndex(-1); t2.setTokenIndex(2);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(t0, t1, t2)));
		cts.fill();
		FlatCstBuilder b = FlatCstBuilder.create(cts, new String[] { "r0" });
		b.enterRule(0, 0);
		int n0 = b.addToken(0);
		int n1 = b.addToken(1);
		int nEof = b.addToken(2);
		b.exitRule();
		FlatCst cst = b.finish();
		FlatCstTriviaIndex ti = FlatCstTriviaIndex.build(cst, org.antlr.v4.runtime.tree.flat.TriviaPolicy.TRAILING_TO_NEWLINE);
		assertEquals(0, ti.getLeadingTriviaStart(n0));
		assertEquals(1, ti.getTrailingTriviaEnd(n0));
		assertEquals("", ti.getFullText(nEof)); // effStop < startTok!
		assertEquals("b", ti.getFullText(n1));

		// 3. ResilientErrorStrategy: tryStarLoopEntryStay false on null ATN, OOB state, precedence StarLoopEntryState;
		//    findMissingSeparatorOnSync on inErrorRecoveryMode & OOB state!
		ATN precLoopAtn = new ATN(ATNType.PARSER, T_WS);
		RuleStartState ps = new RuleStartState();
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.precedenceRuleDecision = true;
		RuleStopState pe = new RuleStopState();
		ps.stopState = pe;
		ps.stateNumber = 0; ps.ruleIndex = 0; precLoopAtn.addState(ps);
		sle.stateNumber = 1; sle.ruleIndex = 0; precLoopAtn.addState(sle);
		pe.stateNumber = 2; pe.ruleIndex = 0; precLoopAtn.addState(pe);
		sle.decision = 0; precLoopAtn.decisionToState.add(sle);
		ps.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new AtomTransition(pe, T_ID));
		precLoopAtn.ruleToStartState = new RuleStartState[] { ps };
		precLoopAtn.ruleToStopState = new RuleStopState[] { pe };
		precLoopAtn.clearDFA();

		CommonTokenStream pCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_WS, " "), new CommonToken(T_ID, "a"), new CommonToken(Token.EOF, "<EOF>"))));
		@SuppressWarnings("deprecation")
		Parser pPrec = new Parser(pCts) {
			{
				setInterpreter(new ParserATNSimulator(this, precLoopAtn));
				removeErrorListeners();
				_ctx = new ParserRuleContext();
			}
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return precLoopAtn; }
		};
		ResilientErrorStrategy rsStrat = new ResilientErrorStrategy();
		pPrec.setErrorHandler(rsStrat);
		pPrec.setState(1); // precedence StarLoopEntryState -> tryStarLoopEntryStay returns false -> super.sync deletes T_WS!
		rsStrat.sync(pPrec);
		assertEquals(T_ID, pPrec.getInputStream().LA(1));
		pPrec.setState(999); // OOB state -> findMissingSeparatorOnSync returns INVALID_TYPE!
		assertEquals(Token.INVALID_TYPE, rsStrat.findMissingSeparatorOnSync(pPrec));
		rsStrat.beginErrorCondition(pPrec);
		assertEquals(Token.INVALID_TYPE, rsStrat.findMissingSeparatorOnSync(pPrec));

		// 4. Trees: deep > 32 toStringTree stack growth, whitespace escaping (\t, \n, \r),
		//    getNodeText (rule:alt, ErrorNode, TerminalNode, null ruleNames), getChildren, getAncestors
		ParserRuleContext root = new ParserRuleContext() {
			@Override public int getRuleIndex() { return 0; }
			@Override public int getAltNumber() { return 2; }
		};
		ParserRuleContext cur = root;
		for (int i = 0; i < 36; i++) {
			ParserRuleContext next = new ParserRuleContext(cur, 0) {
				@Override public int getRuleIndex() { return 0; }
			};
			cur.addChild(next);
			cur = next;
		}
		cur.addChild(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_ID, "a\tb\nc\rd")));
		cur.addChild(new org.antlr.v4.runtime.tree.ErrorNodeImpl(new CommonToken(T_ID, "err")));
		String lisp = Trees.toStringTree(root, Arrays.asList("r0"));
		assertTrue(lisp.contains("r0:2"));
		assertTrue(lisp.contains("a\\tb\\nc\\rd"));
		assertTrue(lisp.contains("err"));
		assertEquals("a\\tb\\nc\\rd", Trees.toStringTree(cur.getChild(0)));
		assertEquals(2, Trees.getChildren(cur).size());
		assertTrue(Trees.getAncestors(root).isEmpty());
		assertEquals(37, Trees.getAncestors(cur.getChild(0)).size());
	}
}
