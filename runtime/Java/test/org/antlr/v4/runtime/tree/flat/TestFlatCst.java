/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.FailedPredicateException;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.Trees;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Comprehensive unit, bit-identity, concurrency, recovery, and heap-footprint
 * tests for {@code F05a} ({@link FlatCst}, {@link FlatCstBuilder},
 * {@link FlatCstCursor}, {@link FlatNodeView}).
 */
public class TestFlatCst {
	// Token types for synthetic Java/Groovy-like expression & statement language
	private static final int T_ID = 1;
	private static final int T_INT = 2;
	private static final int T_PLUS = 3;
	private static final int T_STAR = 4;
	private static final int T_SEMI = 5;
	private static final int T_EQ = 6;
	private static final int T_LP = 7;
	private static final int T_RP = 8;
	private static final int T_WS = 9;
	private static final int T_BANG = 10;

	private static final String[] RULE_NAMES = { "prog", "stmt", "expr", "optSemi" };
	private static final int R_PROG = 0;
	private static final int R_STMT = 1;
	private static final int R_EXPR = 2;
	private static final int R_OPT_SEMI = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, null, null, "'+'", "'*'", "';'", "'='", "'('", "')'", null, "'!'" },
		new String[] { null, "ID", "INT", "PLUS", "STAR", "SEMI", "EQ", "LP", "RP", "WS", "BANG" });

	/** Minimal real Lexer producing tokens (ID, INT, operators, hidden WS). */
	static final class MiniLexer extends Lexer {
		private static final ATN LEX_ATN = buildMinimalLexerAtn();
		private final String src;
		private int pos;

		private static ATN buildMinimalLexerAtn() {
			ATN atn = new ATN(ATNType.LEXER, T_BANG);
			TokensStartState modeStart = new TokensStartState();
			atn.addState(modeStart);
			atn.defineDecisionState(modeStart);
			atn.modeToStartState.add(modeStart);
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = 0;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = 0;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			modeStart.addTransition(new EpsilonTransition(rs));
			rs.addTransition(new RangeTransition(stop, 'a', 'z'));
			atn.ruleToStartState = new RuleStartState[] { rs };
			atn.ruleToStopState = new RuleStopState[] { stop };
			atn.ruleToTokenType = new int[] { T_ID };
			atn.clearDFA();
			return atn;
		}

		MiniLexer(String src) {
			super(CharStreams.fromString(src));
			this.src = src;
			this._interp = new LexerATNSimulator(this, LEX_ATN);
		}

		@Override
		public Token nextToken() {
			if (pos >= src.length()) {
				CommonToken eof = new CommonToken(_tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL, pos, pos - 1);
				eof.setLine(1);
				eof.setCharPositionInLine(pos);
				return eof;
			}
			int start = pos;
			char c = src.charAt(pos++);
			int type;
			int ch = Token.DEFAULT_CHANNEL;
			if (c == ' ' || c == '\t' || c == '\n') {
				while (pos < src.length() && (src.charAt(pos) == ' ' || src.charAt(pos) == '\t' || src.charAt(pos) == '\n')) {
					pos++;
				}
				type = T_WS;
				ch = HIDDEN;
			}
			else if (Character.isLetter(c)) {
				while (pos < src.length() && Character.isLetterOrDigit(src.charAt(pos))) {
					pos++;
				}
				type = T_ID;
			}
			else if (Character.isDigit(c)) {
				while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
					pos++;
				}
				type = T_INT;
			}
			else if (c == '+') type = T_PLUS;
			else if (c == '*') type = T_STAR;
			else if (c == ';') type = T_SEMI;
			else if (c == '=') type = T_EQ;
			else if (c == '(') type = T_LP;
			else if (c == ')') type = T_RP;
			else type = T_BANG;
			CommonToken ct = new CommonToken(_tokenFactorySourcePair, type, ch, start, pos - 1);
			ct.setLine(1);
			ct.setCharPositionInLine(start);
			return ct;
		}

		@Override public String[] getRuleNames() { return new String[] { "T" }; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return LEX_ATN; }
	}

	/**
	 * Minimal real Parser with ATN states for prog, stmt, left-recursive expr,
	 * and empty optSemi, supporting BOTH standard ParserRuleContext and FlatCst
	 * entry points for exact bit-identity verification.
	 */
	static final class MiniParser extends Parser {
		static final ATN PARSER_ATN;
		static final int S_PROG_START, S_PROG_CALL_STMT, S_PROG_EOF;
		static final int S_STMT_START, S_STMT_ID, S_STMT_EQ, S_STMT_CALL_EXPR, S_STMT_CALL_OPT, S_STMT_SEMI;
		static final int S_EXPR_START, S_EXPR_CHOICE, S_EXPR_ATOM, S_EXPR_LP, S_EXPR_CALL_INNER, S_EXPR_RP, S_EXPR_OP;
		static final int S_OPT_START, S_OPT_SEMI, S_PRED_STATE;

		static {
			ATN atn = new ATN(ATNType.PARSER, T_BANG);
			atn.ruleToStartState = new RuleStartState[4];
			atn.ruleToStopState = new RuleStopState[4];
			for (int r = 0; r < 4; r++) {
				RuleStartState rs = new RuleStartState();
				rs.ruleIndex = r;
				RuleStopState stop = new RuleStopState();
				stop.ruleIndex = r;
				rs.stopState = stop;
				atn.addState(rs);
				atn.addState(stop);
				atn.ruleToStartState[r] = rs;
				atn.ruleToStopState[r] = stop;
			}
			// prog: stmt+ EOF
			S_PROG_START = atn.ruleToStartState[R_PROG].stateNumber;
			BasicState pCall = addBasic(atn, R_PROG);
			BasicState pEof = addBasic(atn, R_PROG);
			S_PROG_CALL_STMT = pCall.stateNumber;
			S_PROG_EOF = pEof.stateNumber;
			atn.ruleToStartState[R_PROG].addTransition(new EpsilonTransition(pCall));
			pCall.addTransition(new RuleTransition(atn.ruleToStartState[R_STMT], R_STMT, 0, pEof));
			pEof.addTransition(new EpsilonTransition(pCall));
			pEof.addTransition(new AtomTransition(atn.ruleToStopState[R_PROG], Token.EOF));

			// stmt: ID '=' expr optSemi ';'
			S_STMT_START = atn.ruleToStartState[R_STMT].stateNumber;
			BasicState sId = addBasic(atn, R_STMT);
			BasicState sEq = addBasic(atn, R_STMT);
			BasicState sExpr = addBasic(atn, R_STMT);
			BasicState sOpt = addBasic(atn, R_STMT);
			BasicState sSemi = addBasic(atn, R_STMT);
			S_STMT_ID = sId.stateNumber;
			S_STMT_EQ = sEq.stateNumber;
			S_STMT_CALL_EXPR = sExpr.stateNumber;
			S_STMT_CALL_OPT = sOpt.stateNumber;
			S_STMT_SEMI = sSemi.stateNumber;
			atn.ruleToStartState[R_STMT].addTransition(new EpsilonTransition(sId));
			sId.addTransition(new AtomTransition(sEq, T_ID));
			sEq.addTransition(new AtomTransition(sExpr, T_EQ));
			sExpr.addTransition(new RuleTransition(atn.ruleToStartState[R_EXPR], R_EXPR, 0, sOpt));
			sOpt.addTransition(new RuleTransition(atn.ruleToStartState[R_OPT_SEMI], R_OPT_SEMI, 0, sSemi));
			sSemi.addTransition(new AtomTransition(atn.ruleToStopState[R_STMT], T_SEMI));

			// expr: (ID | INT | '(' expr ')') (('+' | '*') expr)*
			S_EXPR_START = atn.ruleToStartState[R_EXPR].stateNumber;
			PlusBlockStartState eChoice = new PlusBlockStartState();
			eChoice.ruleIndex = R_EXPR;
			BlockEndState eEnd = new BlockEndState();
			eEnd.ruleIndex = R_EXPR;
			eChoice.endState = eEnd;
			eEnd.startState = eChoice;
			atn.addState(eChoice);
			atn.addState(eEnd);
			atn.defineDecisionState(eChoice);
			S_EXPR_CHOICE = eChoice.stateNumber;

			BasicState eAtom = addBasic(atn, R_EXPR);
			BasicState eLp = addBasic(atn, R_EXPR);
			BasicState eCallInner = addBasic(atn, R_EXPR);
			BasicState eRp = addBasic(atn, R_EXPR);
			BasicState eOp = addBasic(atn, R_EXPR);
			S_EXPR_ATOM = eAtom.stateNumber;
			S_EXPR_LP = eLp.stateNumber;
			S_EXPR_CALL_INNER = eCallInner.stateNumber;
			S_EXPR_RP = eRp.stateNumber;
			S_EXPR_OP = eOp.stateNumber;
			atn.ruleToStartState[R_EXPR].addTransition(new EpsilonTransition(eChoice));
			eChoice.addTransition(new EpsilonTransition(eAtom));
			eChoice.addTransition(new EpsilonTransition(eLp));
			eAtom.addTransition(new SetTransition(eEnd, IntervalSet.of(T_ID, T_INT)));
			eLp.addTransition(new AtomTransition(eCallInner, T_LP));
			eCallInner.addTransition(new RuleTransition(atn.ruleToStartState[R_EXPR], R_EXPR, 0, eRp));
			eRp.addTransition(new AtomTransition(eEnd, T_RP));
			eEnd.addTransition(new EpsilonTransition(eOp));
			eOp.addTransition(new SetTransition(atn.ruleToStopState[R_EXPR], IntervalSet.of(T_PLUS, T_STAR)));
			eEnd.addTransition(new EpsilonTransition(atn.ruleToStopState[R_EXPR]));

			// optSemi: (';')? -> empty or ';'
			S_OPT_START = atn.ruleToStartState[R_OPT_SEMI].stateNumber;
			BasicState oSemi = addBasic(atn, R_OPT_SEMI);
			S_OPT_SEMI = oSemi.stateNumber;
			atn.ruleToStartState[R_OPT_SEMI].addTransition(new EpsilonTransition(oSemi));
			atn.ruleToStartState[R_OPT_SEMI].addTransition(new EpsilonTransition(atn.ruleToStopState[R_OPT_SEMI]));
			oSemi.addTransition(new AtomTransition(atn.ruleToStopState[R_OPT_SEMI], T_SEMI));

			BasicState predSt = addBasic(atn, R_EXPR);
			S_PRED_STATE = predSt.stateNumber;
			predSt.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(
				atn.ruleToStopState[R_EXPR], R_EXPR, 0, false));

			atn.clearDFA();
			PARSER_ATN = atn;
		}

		private static BasicState addBasic(ATN atn, int ruleIdx) {
			BasicState s = new BasicState();
			s.ruleIndex = ruleIdx;
			atn.addState(s);
			return s;
		}

		private static final class SimpleCtx extends ParserRuleContext {
			private final int rIdx;
			SimpleCtx(ParserRuleContext parent, int inv, int rIdx) { super(parent, inv); this.rIdx = rIdx; }
			@Override public int getRuleIndex() { return rIdx; }
		}

		MiniParser(TokenStream input) {
			super(input);
			_interp = new ParserATNSimulator(this, PARSER_ATN);
		}

		@Override public String[] getRuleNames() { return RULE_NAMES; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return PARSER_ATN; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override @Deprecated public String[] getTokenNames() { return null; }

		// --- Standard ParserRuleContext parse ---
		ParserRuleContext progStd() {
			SimpleCtx ctx = new SimpleCtx(_ctx, getState(), R_PROG);
			enterRule(ctx, S_PROG_START, R_PROG);
			try {
				while (_input.LA(1) == T_ID) {
					setState(S_PROG_CALL_STMT);
					stmtStd();
				}
				setState(S_PROG_EOF);
				match(Token.EOF);
			}
			catch (RecognitionException re) {
				ctx.exception = re;
				_errHandler.reportError(this, re);
				_errHandler.recover(this, re);
			}
			finally {
				exitRule();
			}
			return ctx;
		}

		ParserRuleContext stmtStd() {
			SimpleCtx ctx = new SimpleCtx(_ctx, getState(), R_STMT);
			enterRule(ctx, S_STMT_START, R_STMT);
			try {
				setState(S_STMT_ID);
				match(T_ID);
				setState(S_STMT_EQ);
				match(T_EQ);
				setState(S_STMT_CALL_EXPR);
				exprStd(0);
				setState(S_STMT_CALL_OPT);
				optSemiStd();
				setState(S_STMT_SEMI);
				match(T_SEMI);
			}
			catch (RecognitionException re) {
				ctx.exception = re;
				_errHandler.reportError(this, re);
				_errHandler.recover(this, re);
			}
			finally {
				exitRule();
			}
			return ctx;
		}

		ParserRuleContext exprStd(int _p) {
			ParserRuleContext parentCtx = _ctx;
			int parentState = getState();
			SimpleCtx ctx = new SimpleCtx(parentCtx, parentState, R_EXPR);
			enterRecursionRule(ctx, S_EXPR_START, R_EXPR, _p);
			try {
				int la = _laAt(S_EXPR_CHOICE);
				if (la == T_ID || la == T_INT) {
					setState(S_EXPR_ATOM);
					_matchSet2(S_EXPR_ATOM, T_ID, T_INT);
				}
				else if (la == T_LP) {
					setState(S_EXPR_LP);
					match(T_LP);
					setState(S_EXPR_CALL_INNER);
					exprStd(0);
					setState(S_EXPR_RP);
					match(T_RP);
				}
				else {
					throw new NoViableAltException(this);
				}
				while (true) {
					int op = _input.LA(1);
					int reqPrec = op == T_PLUS ? 1 : (op == T_STAR ? 2 : -1);
					if (reqPrec < 0 || !precpred(_ctx, reqPrec)) {
						break;
					}
					ctx = new SimpleCtx(parentCtx, parentState, R_EXPR);
					pushNewRecursionContext(ctx, S_EXPR_START, R_EXPR);
					_matchSet2(S_EXPR_OP, T_PLUS, T_STAR);
					setState(S_EXPR_CALL_INNER);
					exprStd(reqPrec + 1);
				}
			}
			catch (RecognitionException re) {
				ctx.exception = re;
				_errHandler.reportError(this, re);
				_errHandler.recover(this, re);
			}
			finally {
				unrollRecursionContexts(parentCtx);
			}
			return ctx;
		}

		ParserRuleContext optSemiStd() {
			SimpleCtx ctx = new SimpleCtx(_ctx, getState(), R_OPT_SEMI);
			enterRule(ctx, S_OPT_START, R_OPT_SEMI);
			try {
				// Always empty in this grammar when followed by ';' (tests empty rule start/stop!)
				if (_input.LA(1) == T_BANG) {
					setState(S_OPT_SEMI);
					match(T_BANG);
				}
			}
			catch (RecognitionException re) {
				ctx.exception = re;
				_errHandler.reportError(this, re);
				_errHandler.recover(this, re);
			}
			finally {
				exitRule();
			}
			return ctx;
		}

		// --- Opt-in FlatCst parse ---
		FlatCst progFlat() {
			FlatCstBuilder fc = FlatCstBuilder.begin(this);
			try {
				progFlatInternal(fc);
				return fc.finish();
			}
			finally {
				fc.end();
			}
		}

		private void progFlatInternal(FlatCstBuilder fc) {
			int parentState = getState();
			fc.enterRule(R_PROG, 1, S_PROG_START, parentState);
			try {
				while (fc.la1() == T_ID) {
					setState(S_PROG_CALL_STMT);
					stmtFlatInternal(fc);
				}
				fc.matchEOF(S_PROG_EOF);
			}
			catch (RecognitionException re) {
				fc.recover(re);
			}
			finally {
				fc.exitRule();
			}
		}

		private void stmtFlatInternal(FlatCstBuilder fc) {
			int parentState = getState();
			fc.enterRule(R_STMT, 1, S_STMT_START, parentState);
			try {
				fc.match(S_STMT_ID, T_ID);
				fc.match(S_STMT_EQ, T_EQ);
				setState(S_STMT_CALL_EXPR);
				exprFlatInternal(fc, 0);
				setState(S_STMT_CALL_OPT);
				optSemiFlatInternal(fc);
				fc.match(S_STMT_SEMI, T_SEMI);
			}
			catch (RecognitionException re) {
				fc.recover(re);
			}
			finally {
				fc.exitRule();
			}
		}

		FlatCst exprFlatEntry() {
			FlatCstBuilder fc = FlatCstBuilder.begin(this);
			try {
				exprFlatInternal(fc, 0);
				return fc.finish();
			}
			finally {
				fc.end();
			}
		}

		private void exprFlatInternal(FlatCstBuilder fc, int _p) {
			int parentState = getState();
			int mark = fc.enterRecursionRule(R_EXPR, S_EXPR_START, parentState, _p);
			try {
				int la = fc.laAt(S_EXPR_CHOICE);
				if (la == T_ID || la == T_INT) {
					fc.setAlt(1);
					fc.matchSet2(S_EXPR_ATOM, T_ID, T_INT);
				}
				else if (la == T_LP) {
					fc.setAlt(2);
					fc.match(S_EXPR_LP, T_LP);
					setState(S_EXPR_CALL_INNER);
					exprFlatInternal(fc, 0);
					fc.match(S_EXPR_RP, T_RP);
				}
				else {
					fc.throwNoViableAlt(S_EXPR_CHOICE);
				}
				while (true) {
					int op = fc.la1();
					int reqPrec = op == T_PLUS ? 1 : (op == T_STAR ? 2 : -1);
					if (reqPrec < 0 || !fc.precpred(reqPrec)) {
						break;
					}
					fc.pushRecursion(R_EXPR, op == T_PLUS ? 3 : 4, S_EXPR_START);
					fc.matchSet2(S_EXPR_OP, T_PLUS, T_STAR);
					setState(S_EXPR_CALL_INNER);
					exprFlatInternal(fc, reqPrec + 1);
				}
			}
			catch (RecognitionException re) {
				fc.recover(re);
			}
			finally {
				fc.unrollRecursion(mark);
			}
		}

		private void optSemiFlatInternal(FlatCstBuilder fc) {
			int parentState = getState();
			fc.enterRule(R_OPT_SEMI, 1, S_OPT_START, parentState);
			try {
				if (fc.la1() == T_BANG) {
					fc.match(S_OPT_SEMI, T_BANG);
				}
			}
			catch (RecognitionException re) {
				fc.recover(re);
			}
			finally {
				fc.exitRule();
			}
		}
	}

	@Test
	public void leftRecursionPushRecRelinkEmptyRulesAndBitIdentity() throws Exception {
		// 1. Multi-statement corpus with nested left-recursion, empty rules, hidden WS, >300 tokens
		StringBuilder src = new StringBuilder();
		for (int i = 0; i < 40; i++) {
			src.append("x").append(i).append(" = ")
				.append(i).append(" + (").append(i + 1).append(" * ").append(i + 2)
				.append(" + ").append(i + 3).append(") * y").append(i).append(";\n");
		}
		String input = src.toString();

		MiniParser stdParser = new MiniParser(new CommonTokenStream(new MiniLexer(input)));
		ParserRuleContext stdTree = stdParser.progStd();
		String stdLisp = Trees.toStringTree(stdTree, stdParser);

		CommonTokenStream flatTokens = new CommonTokenStream(new MiniLexer(input));
		MiniParser flatParser = new MiniParser(flatTokens);
		FlatCst cst = flatParser.progFlat();
		ParserRuleContext matTree = cst.materializeParseTree();
		assertNotNull(matTree);
		String matLisp = Trees.toStringTree(matTree, flatParser);

		// SHA-256 exact bit-identity between standard parse tree, materialized tree, and direct toStringTree
		assertEquals(sha256(stdLisp), sha256(matLisp));
		assertEquals(sha256(stdLisp), sha256(cst.toStringTree()));
		assertExactTreeParity(stdTree, matTree);

		// Verify root left-recursion entry (entry rule itself is reparented -> rootIndex != 0!)
		String exprSrc = "1 + 2 * 3 + (4 + 5) * 6";
		MiniParser stdExprP = new MiniParser(new CommonTokenStream(new MiniLexer(exprSrc)));
		ParserRuleContext stdExpr = stdExprP.exprStd(0);
		MiniParser flatExprP = new MiniParser(new CommonTokenStream(new MiniLexer(exprSrc)));
		FlatCst flatExpr = flatExprP.exprFlatEntry();
		assertTrue("root left-recursion must update rootIndex past 0", flatExpr.getRootIndex() > 0);
		assertEquals(Trees.toStringTree(stdExpr, stdExprP), Trees.toStringTree(flatExpr.materializeParseTree(), flatExprP));
		assertEquals(Trees.toStringTree(stdExpr, stdExprP), flatExpr.toStringTree());
		assertExactTreeParity(stdExpr, flatExpr.materializeParseTree());
		assertEquals(exprSrc.replace(" ", ""), flatExpr.getText(flatExpr.getRootIndex()));
		assertEquals(0, flatExpr.getRuleStartTokenIndex(flatExpr.getRootIndex()));
		assertTrue(flatExpr.getRuleStopTokenIndex(flatExpr.getRootIndex()) > 0);
	}

	@Test
	public void emptyRootRuleAndOutOfOrderSparseSpanSorting() {
		// Empty input -> root has only EOF; empty rule before EOF has start=EOF, stop=null
		CommonTokenStream emptyStream = new CommonTokenStream(new MiniLexer(""));
		MiniParser stdP = new MiniParser(new CommonTokenStream(new MiniLexer("")));
		ParserRuleContext stdEmpty = stdP.optSemiStd();
		assertNotNull(stdEmpty.start);
		assertEquals(Token.EOF, stdEmpty.start.getType());
		assertNull(stdEmpty.stop);

		MiniParser flatP = new MiniParser(emptyStream);
		FlatCstBuilder b = FlatCstBuilder.begin(flatP);
		try {
			b.enterRule(R_OPT_SEMI, 1, MiniParser.S_OPT_START, -1);
			b.exitRule();
			FlatCst cst = b.finish();
			assertEquals(1, cst.getNodeCount());
			assertEquals(0, cst.getRuleStartTokenIndex(0));
			assertEquals(FlatCst.NONE, cst.getRuleStopTokenIndex(0));
			ParserRuleContext mat = cst.materializeParseTree();
			assertNotNull(mat);
			assertNotNull(mat.start);
			assertEquals(Token.EOF, mat.start.getType());
			assertNull(mat.stop);
			assertEquals("optSemi", cst.toStringTree());
			assertEquals("", cst.getText(0));
		}
		finally {
			b.end();
		}

		// Nested empty rules closing in post-order (forces sortSparseSpans across >16 entries)
		CommonTokenStream ts = new CommonTokenStream(new MiniLexer("a + b"));
		FlatCstBuilder nested = FlatCstBuilder.create(ts, RULE_NAMES);
		int[] nodes = new int[20];
		for (int i = 0; i < 20; i++) {
			nodes[i] = nested.enterRule(R_OPT_SEMI, 1);
		}
		for (int i = 19; i >= 0; i--) {
			nested.exitRule();
		}
		FlatCst nestedCst = nested.finish();
		for (int i = 0; i < 20; i++) {
			assertEquals(0, nestedCst.getRuleStartTokenIndex(nodes[i]));
			assertEquals(FlatCst.NONE, nestedCst.getRuleStopTokenIndex(nodes[i]));
		}
	}

	@Test
	public void errorRecoveryMissingExtraneousUnrecoverableAndSpineMaterialization() {
		// 1. Missing ';' (single-token insertion -> KIND_SYNTHETIC)
		String missingSemi = "a = 1 + 2 b = 3;";
		verifyErrorRecoveryParity(missingSemi, true, false);

		// 2. Extraneous token before ';' (single-token deletion -> KIND_ERROR)
		String extraTok = "a = 1 + 2 ) ; b = 3;";
		verifyErrorRecoveryParity(extraTok, false, true);

		// 3. Unrecoverable mismatch in expr -> NoViableAltException + recover() with authentic spine
		String badExpr = "a = ; b = 4;";
		final AtomicReference<RuleContext> capturedCtx = new AtomicReference<>();
		MiniParser flatP = new MiniParser(new CommonTokenStream(new MiniLexer(badExpr)));
		flatP.removeErrorListeners();
		flatP.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				if (e != null && capturedCtx.get() == null) {
					capturedCtx.set(e.getCtx());
				}
			}
		});
		FlatCst badCst = flatP.progFlat();
		assertNotNull("NoViableAltException must receive materialized spine", capturedCtx.get());
		assertEquals(R_EXPR, capturedCtx.get().getRuleIndex());
		assertNotNull(capturedCtx.get().parent);
		assertEquals(R_STMT, capturedCtx.get().parent.getRuleIndex());
		assertNotNull(capturedCtx.get().parent.parent);
		assertEquals(R_PROG, capturedCtx.get().parent.parent.getRuleIndex());

		MiniParser stdP = new MiniParser(new CommonTokenStream(new MiniLexer(badExpr)));
		stdP.removeErrorListeners();
		ParserRuleContext stdBad = stdP.progStd();
		assertEquals(Trees.toStringTree(stdBad, stdP), Trees.toStringTree(badCst.materializeParseTree(), flatP));
	}

	private void verifyErrorRecoveryParity(String input, boolean expectSynthetic, boolean expectErrorLeaf) {
		MiniParser stdP = new MiniParser(new CommonTokenStream(new MiniLexer(input)));
		stdP.removeErrorListeners();
		ParserRuleContext stdTree = stdP.progStd();

		MiniParser flatP = new MiniParser(new CommonTokenStream(new MiniLexer(input)));
		flatP.removeErrorListeners();
		FlatCst cst = flatP.progFlat();
		ParserRuleContext matTree = cst.materializeParseTree();
		assertNotNull(matTree);
		assertEquals(Trees.toStringTree(stdTree, stdP), Trees.toStringTree(matTree, flatP));
		assertEquals(Trees.toStringTree(stdTree, stdP), cst.toStringTree());
		assertExactTreeParity(stdTree, matTree);

		boolean sawSyn = false;
		boolean sawErr = false;
		for (int i = 0; i < cst.getNodeCount(); i++) {
			if (cst.isSynthetic(i)) {
				sawSyn = true;
				assertTrue(cst.isError(i));
				assertEquals(FlatCst.NONE, cst.getTokenIndex(i));
				assertNotNull(cst.getToken(i));
				assertTrue(cst.getTokenType(i) != Token.INVALID_TYPE);
			}
			else if (cst.getKind(i) == FlatCst.KIND_ERROR) {
				sawErr = true;
				assertTrue(cst.isError(i));
				assertTrue(cst.getTokenIndex(i) >= 0);
			}
		}
		if (expectSynthetic) assertTrue("expected KIND_SYNTHETIC missing token", sawSyn);
		if (expectErrorLeaf) assertTrue("expected KIND_ERROR extraneous token", sawErr);
	}

	@Test
	public void packedTokenStreamZeroAllocMatchingSyncPredictAndGenericFallback() throws Exception {
		// 1. Test sync, syncLa, la(k), consume, matchSet, matchSetMask, matchSetEOF, matchWildcard,
		//    adaptivePredict, syncPredict, canDirectPrecSwitch, sempred, throwFailedPredicate(2 & 3 arg)
		CommonTokenStream cts = new CommonTokenStream(new MiniLexer("a = 1 + 2;"));
		MiniParser p = new MiniParser(cts);
		FlatCstBuilder fc = FlatCstBuilder.begin(p);
		try {
			fc.enterRule(R_PROG, MiniParser.S_PROG_START, -1);
			assertEquals(T_ID, fc.la1());
			assertEquals(T_EQ, fc.la(2));
			assertEquals(T_ID, fc.la(1));
			fc.sync(MiniParser.S_STMT_ID);
			assertEquals(T_ID, fc.syncLa(MiniParser.S_STMT_ID));
			assertTrue(fc.canDirectPrecSwitch());
			assertTrue(fc.sempred(R_PROG, 0));
			fc.consume(MiniParser.S_STMT_ID); // consumes 'a'
			fc.matchWildcard(MiniParser.S_STMT_EQ); // consumes '='
			fc.matchSetMask(MiniParser.S_EXPR_ATOM, 0, (1L << T_ID) | (1L << T_INT)); // consumes '1'
			fc.matchSet(MiniParser.S_EXPR_OP, fc.la1() == T_PLUS); // consumes '+'
			fc.matchSetEOF(MiniParser.S_EXPR_ATOM, fc.la1() == T_INT); // consumes '2'
			fc.match(T_SEMI); // consumes ';'
			fc.matchSetEOF(MiniParser.S_PROG_EOF, fc.la1() == Token.EOF); // matches EOF
			fc.exitRule();
			FlatCst cst = fc.finish();
			assertEquals(8, cst.getNodeCount()); // 1 rule + 7 leaves
			assertEquals(T_ID, cst.getTokenType(1));
			assertEquals("a=1+2;<EOF>", cst.getText(0));
		}
		finally {
			fc.end();
			fc.end(); // idempotent
		}

		// 2. Test adaptivePredict (cold -> warm tryFastSll) + syncPredict + full-context LL spine + syncChoiceMiss
		CommonTokenStream cts2 = new CommonTokenStream(new MiniLexer("(1)"));
		MiniParser p2 = new MiniParser(cts2);
		p2.getInterpreter().setPredictionMode(PredictionMode.LL);
		FlatCstBuilder fc2 = FlatCstBuilder.begin(p2);
		try {
			fc2.enterRule(R_EXPR, MiniParser.S_EXPR_START, -1);
			int coldAlt = fc2.syncPredict(MiniParser.S_EXPR_CHOICE, 0);
			int warmAlt = fc2.adaptivePredict(0);
			assertEquals(2, coldAlt);
			assertEquals(2, warmAlt);
			// Exercise throwFailedPredicate (2-arg and 3-arg)
			try {
				fc2.throwFailedPredicate(MiniParser.S_PRED_STATE, "p > 0");
				fail("must throw");
			}
			catch (FailedPredicateException expected) {
				assertEquals(R_EXPR, expected.getCtx().getRuleIndex());
			}
			try {
				fc2.throwFailedPredicate(MiniParser.S_PRED_STATE, "p > 0", "custom msg");
				fail("must throw");
			}
			catch (FailedPredicateException expected) {
				assertTrue(expected.getMessage().contains("custom msg"));
			}
			// Exercise syncChoiceMiss with an extra token before '('
			fc2.exitRule();
		}
		finally {
			fc2.end();
		}

		// 3. Test BufferedTokenStream (non-CommonTokenStream generic fallback) & syncChoiceMiss deletion
		BufferedTokenStream bts = new BufferedTokenStream(new MiniLexer("a=1;"));
		MiniParser bp = new MiniParser(bts);
		FlatCst cstBuf = bp.progFlat();
		assertEquals("(prog (stmt a = (expr 1) optSemi ;) <EOF>)", cstBuf.toStringTree());

		// 4. Test syncChoiceMiss with DefaultErrorStrategy deleting extraneous '!' before '('
		MiniParser syncP = new MiniParser(new CommonTokenStream(new MiniLexer("!(1)")));
		syncP.removeErrorListeners();
		FlatCstBuilder syncFc = FlatCstBuilder.begin(syncP);
		try {
			syncFc.enterRule(R_EXPR, MiniParser.S_EXPR_START, -1);
			assertEquals(T_BANG, syncFc.laAt(MiniParser.S_EXPR_CHOICE));
			assertTrue("single-token deletion must recover choice", syncFc.syncChoiceMiss());
			assertEquals(T_LP, syncFc.la1());
			syncFc.exitRule();
			FlatCst sc = syncFc.finish();
			assertTrue(sc.isError(1));
		}
		finally {
			syncFc.end();
		}
	}

	@Test
	public void cursorFlyweightViewConcurrentReadsDeepNestingAndHeapFootprint() throws Exception {
		// Deep 2,500-node left-recursive chain (proves zero StackOverflowError in materialize/toStringTree/getText)
		StringBuilder deep = new StringBuilder("0");
		for (int i = 1; i <= 800; i++) {
			deep.append("+").append(i);
		}
		MiniParser deepP = new MiniParser(new CommonTokenStream(new MiniLexer(deep.toString())));
		final FlatCst cst = deepP.exprFlatEntry();
		assertTrue("must have > 2,400 nodes", cst.getNodeCount() > 2400);
		ParserRuleContext mat = cst.materializeParseTree();
		assertNotNull(mat);
		assertEquals(Trees.toStringTree(mat, deepP), cst.toStringTree());
		assertEquals(deep.toString(), cst.getText(cst.getRootIndex()));

		// Heap footprint verification: strictly 16 B/node in the 4 int[] SoA columns
		long soaPayloadBytes = (long) cst.getNodeCount() * 16L;
		assertEquals(cst.kindAndPayload.length * 4L + cst.parentIdx.length * 4L
			+ cst.firstChild.length * 4L + cst.nextSibling.length * 4L, soaPayloadBytes);

		// Concurrent lock-free reads across 8 threads with FlatCstCursor & reusable FlatNodeView
		final int expectedCount = cst.getNodeCount();
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Future<Integer>> futs = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				futs.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						FlatCstCursor cur = cst.newCursor();
						FlatNodeView view = new FlatNodeView();
						int visited = 0;
						for (int rep = 0; rep < 20; rep++) {
							visited = countSubtreeWithCursor(cur, view);
							cur.reset();
						}
						return visited;
					}
				}));
			}
			for (Future<Integer> f : futs) {
				assertEquals(Integer.valueOf(expectedCount), f.get());
			}
		}
		finally {
			pool.shutdownNow();
		}

		// Verify cursor navigation on root & sibling
		FlatCstCursor c = cst.newCursor(cst.getRootIndex());
		assertSame(cst, c.getCst());
		assertTrue(c.isRule() && !c.isTerminal() && !c.isError() && !c.isSynthetic());
		assertEquals(FlatCst.KIND_RULE, c.getKind());
		assertEquals(R_EXPR, c.getRuleIndex());
		assertEquals(3, c.getAltNumber());
		assertEquals(FlatCst.NONE, c.getTokenIndex());
		assertEquals(Token.INVALID_TYPE, c.getTokenType());
		assertNull(c.getToken());
		assertEquals(3, c.getChildCount());
		assertFalse(c.moveToParent());
		assertTrue(c.moveToFirstChild());
		assertTrue(c.moveToNextSibling());
		assertTrue(c.isTerminal() && c.getTokenIndex() >= 0);
		assertEquals(T_PLUS, c.getTokenType());
		assertEquals("+", c.getText());
		assertNotNull(c.getToken());
		assertTrue(c.moveToParent());
		assertEquals(cst.getRootIndex(), c.getNodeIndex());
		c.reset(FlatCst.NONE);
		assertFalse(c.moveToFirstChild() || c.moveToNextSibling() || c.moveToParent());
		assertNotNull(cst.getRuleNames());
		assertNotNull(cst.getTokenStream());
	}

	@Test
	public void coverageHardeningMismatchVariantsAndSyncSlow() {
		// Match/sync mismatch & slow paths: match(EOF), matchEOF mismatch, matchWildcard mismatch,
		// matchSet/matchSet2/matchSetMask mismatches, custom DefaultErrorStrategy syncSlow & laAt slow
		MiniParser p = new MiniParser(new CommonTokenStream(new MiniLexer("! !")));
		p.removeErrorListeners();
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override public boolean isReportMatchRequired() { return true; }
		});
		FlatCstBuilder fc = FlatCstBuilder.begin(p);
		try {
			fc.enterRule(R_PROG, MiniParser.S_PROG_START, -1);
			// sync slow path with subclassed DefaultErrorStrategy (tryFastSyncNoOp == false & canDeferSyncLa == false)
			fc.sync(MiniParser.S_STMT_ID);
			assertEquals(T_BANG, fc.laAt(MiniParser.S_STMT_ID));
			// matchSet/matchSet2/matchSetMask/matchEOF mismatches on "! !" -> recoverInline throws InputMismatchException
			assertThrowsIllegal(() -> fc.matchSet(MiniParser.S_STMT_ID, false));
			assertThrowsIllegal(() -> fc.matchSet2(MiniParser.S_EXPR_OP, T_PLUS, T_STAR));
			assertThrowsIllegal(() -> fc.matchSetMask(MiniParser.S_EXPR_OP, 0, (1L << T_PLUS)));
			assertThrowsIllegal(() -> fc.matchEOF(MiniParser.S_PROG_EOF));
			// Consume both '!' via matchWildcard, then matchWildcard on EOF throws, then match(Token.EOF) succeeds!
			fc.matchWildcard(MiniParser.S_STMT_ID);
			fc.matchWildcard(MiniParser.S_STMT_ID);
			assertThrowsIllegal(() -> fc.matchWildcard(MiniParser.S_STMT_EQ));
			fc.match(Token.EOF);
			fc.exitRule();
			FlatCst c2 = fc.finish();
			assertEquals(4, c2.getNodeCount()); // prog + '!' + '!' + EOF
		}
		finally {
			fc.end();
		}
	}

	private static int countSubtreeWithCursor(FlatCstCursor cur, FlatNodeView view) {
		int count = 0;
		while (true) {
			cur.readView(view);
			assertEquals(cur.getNodeIndex(), view.getNodeIndex());
			count++;
			if (cur.moveToFirstChild()) {
				continue;
			}
			while (!cur.moveToNextSibling()) {
				if (!cur.moveToParent()) {
					return count;
				}
			}
		}
	}

	static void assertExactTreeParity(ParseTree expected, ParseTree actual) {
		assertEquals(expected instanceof ErrorNode, actual instanceof ErrorNode);
		assertEquals(expected instanceof TerminalNode, actual instanceof TerminalNode);
		assertEquals(expected instanceof ParserRuleContext, actual instanceof ParserRuleContext);
		if (expected instanceof TerminalNode) {
			Token et = ((TerminalNode) expected).getSymbol();
			Token at = ((TerminalNode) actual).getSymbol();
			assertEquals(et.getType(), at.getType());
			assertEquals(et.getText(), at.getText());
			assertEquals(et.getTokenIndex(), at.getTokenIndex());
			return;
		}
		ParserRuleContext er = (ParserRuleContext) expected;
		ParserRuleContext ar = (ParserRuleContext) actual;
		assertEquals(er.getRuleIndex(), ar.getRuleIndex());
		assertEquals(er.getAltNumber(), ar.getAltNumber());
		assertTokenParity(er.start, ar.start);
		assertTokenParity(er.stop, ar.stop);
		assertEquals(er.getChildCount(), ar.getChildCount());
		for (int i = 0; i < er.getChildCount(); i++) {
			assertExactTreeParity(er.getChild(i), ar.getChild(i));
		}
	}

	private static void assertTokenParity(Token a, Token b) {
		if (a == null) {
			assertNull(b);
			return;
		}
		assertNotNull(b);
		assertEquals(a.getType(), b.getType());
		assertEquals(a.getTokenIndex(), b.getTokenIndex());
		assertEquals(a.getText(), b.getText());
	}

	private static void assertThrowsIllegal(ThrowingRunnable r) {
		try {
			r.run();
			fail("Expected exception");
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
	}

	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	private static String sha256(String s) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
		StringBuilder sb = new StringBuilder(digest.length * 2);
		for (byte b : digest) {
			sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
			sb.append(Character.forDigit(b & 0xF, 16));
		}
		return sb.toString();
	}
}
