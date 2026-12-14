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
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for {@link ResilientErrorStrategy} (Medeiros &amp; Mascarenhas
 * anchor-protected deletion, delimiter-scoped recovery sets, balanced-nesting
 * {@code consumeUntil}, and rule-condensed expected diagnostics) and direct
 * {@link Parser#_errHandler} reassignment symmetry on {@link DefaultErrorStrategy}.
 */
public class TestResilientErrorStrategy {

	private static final int T_IF = 1;
	private static final int T_THEN = 2;
	private static final int T_END = 3;
	private static final int T_LBRACE = 4;
	private static final int T_RBRACE = 5;
	private static final int T_LPAREN = 6;
	private static final int T_RPAREN = 7;
	private static final int T_SEMI = 8;
	private static final int T_ID = 9;
	private static final int T_INT = 10;
	private static final int T_STR = 11;
	private static final int T_BOOL = 12;
	private static final int T_BAD = 13;

	private static final String[] LITERALS = new String[] {
		null, "'if'", "'then'", "'end'", "'{'", "'}'", "'('", "')'", "';'", null, null, null, null, null
	};
	private static final String[] SYMBOLICS = new String[] {
		null, "IF", "THEN", "END", "LBRACE", "RBRACE", "LPAREN", "RPAREN", "SEMI", "ID", "INT", "STR", "BOOL", "BAD"
	};
	private static final Vocabulary VOCAB = new VocabularyImpl(LITERALS, SYMBOLICS);

	/**
	 * Builds a parser ATN:
	 * <pre>
	 *   r0 (stmt):  'if' expr 'then' expr 'end' | '{' stmt '}'
	 *   r1 (expr):  ID | INT | STR | BOOL
	 * </pre>
	 */
	private static ATN buildLangAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		BasicBlockStartState s0Dec = new BasicBlockStartState(); s0Dec.ruleIndex = 0;
		BlockEndState s0End = new BlockEndState(); s0End.ruleIndex = 0; s0Dec.endState = s0End;
		BasicState afterIf = new BasicState(); afterIf.ruleIndex = 0;
		BasicState afterCond = new BasicState(); afterCond.ruleIndex = 0;
		BasicState afterThen = new BasicState(); afterThen.ruleIndex = 0;
		BasicState afterBody = new BasicState(); afterBody.ruleIndex = 0;

		BasicState afterLBrace = new BasicState(); afterLBrace.ruleIndex = 0;
		BasicState afterInnerStmt = new BasicState(); afterInnerStmt.ruleIndex = 0;

		BasicBlockStartState eDec = new BasicBlockStartState(); eDec.ruleIndex = 1;
		BlockEndState eEnd = new BlockEndState(); eEnd.ruleIndex = 1; eDec.endState = eEnd;
		BasicState eId = new BasicState(); eId.ruleIndex = 1;
		BasicState eInt = new BasicState(); eInt.ruleIndex = 1;
		BasicState eStr = new BasicState(); eStr.ruleIndex = 1;
		BasicState eBool = new BasicState(); eBool.ruleIndex = 1;
		BasicState altIfStart = new BasicState(); altIfStart.ruleIndex = 0;
		BasicState altBraceStart = new BasicState(); altBraceStart.ruleIndex = 0;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			s0Dec, s0End, afterIf, afterCond, afterThen, afterBody, afterLBrace, afterInnerStmt,
			eDec, eEnd, eId, eInt, eStr, eBool, altIfStart, altBraceStart
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(s0Dec);
		atn.defineDecisionState(eDec);

		r0Start.addTransition(new EpsilonTransition(s0Dec));
		s0Dec.addTransition(new EpsilonTransition(altIfStart));
		s0Dec.addTransition(new EpsilonTransition(altBraceStart));
		altIfStart.addTransition(new AtomTransition(afterIf, T_IF));
		altBraceStart.addTransition(new AtomTransition(afterLBrace, T_LBRACE));
		afterIf.addTransition(new RuleTransition(r1Start, 1, 0, afterCond));
		afterCond.addTransition(new AtomTransition(afterThen, T_THEN));
		afterThen.addTransition(new RuleTransition(r1Start, 1, 0, afterBody));
		afterBody.addTransition(new AtomTransition(s0End, T_END));

		afterLBrace.addTransition(new RuleTransition(r0Start, 0, 0, afterInnerStmt));
		afterInnerStmt.addTransition(new AtomTransition(s0End, T_RBRACE));
		s0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(eDec));
		eDec.addTransition(new EpsilonTransition(eId));
		eDec.addTransition(new EpsilonTransition(eInt));
		eDec.addTransition(new EpsilonTransition(eStr));
		eDec.addTransition(new EpsilonTransition(eBool));
		eId.addTransition(new AtomTransition(eEnd, T_ID));
		eInt.addTransition(new AtomTransition(eEnd, T_INT));
		eStr.addTransition(new AtomTransition(eEnd, T_STR));
		eBool.addTransition(new AtomTransition(eEnd, T_BOOL));
		eEnd.addTransition(new EpsilonTransition(r1Stop));

		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	private static Parser newLangParser(final ATN atn, List<Token> tokens, final List<String> errors) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser p = new Parser(stream) {
			@Override public String[] getTokenNames() { return SYMBOLICS; }
			@Override public String[] getRuleNames() { return new String[] { "stmt", "expr" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Resilient.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				errors.add(msg);
			}
		});
		return p;
	}

	@Test
	public void testAnchorAndMatchingCloserProtectedFromSingleTokenDeletion() {
		ATN atn = buildLangAtn();
		// Simulate Medeiros "if then id end": parser expects expr (state eDec) and sees THEN followed by ID
		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(T_THEN, "then"),
			new CommonToken(T_ID, "x"),
			new CommonToken(T_END, "end"));

		// DefaultErrorStrategy deletes 'then' because LA(2) == ID matches expr!
		List<String> defErrors = new ArrayList<String>();
		Parser defParser = newLangParser(atn, toks, defErrors);
		defParser.setState(atn.getDecisionState(1).stateNumber); // eDec
		defParser._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		DefaultErrorStrategy defStrat = new DefaultErrorStrategy();
		Token deletedByDefault = defStrat.singleTokenDeletion(defParser);
		assertNotNull("DefaultErrorStrategy deletes THEN when LA(2) matches", deletedByDefault);
		assertEquals(T_ID, deletedByDefault.getType());

		// ResilientErrorStrategy refuses to delete structural anchor 'then'
		List<String> resErrors = new ArrayList<String>();
		Parser resParser = newLangParser(atn, toks, resErrors);
		resParser.setState(atn.getDecisionState(1).stateNumber);
		resParser._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		ResilientErrorStrategy resStrat = new ResilientErrorStrategy();
		assertFalse(resStrat.isCondenseExpectedRules());
		assertNull("ResilientErrorStrategy must never delete structural anchor 'then'",
			resStrat.singleTokenDeletion(resParser));
		assertEquals(T_THEN, resParser.getInputStream().LA(1));

		// ResilientErrorStrategy refuses to delete closing '}' when an unclosed '{' is on the active context stack
		List<Token> braceToks = Arrays.<Token>asList(
			new CommonToken(T_RBRACE, "}"),
			new CommonToken(T_ID, "x"));
		Parser braceParser = newLangParser(atn, braceToks, new ArrayList<String>());
		braceParser.setState(atn.getDecisionState(1).stateNumber);
		ParserRuleContext outerBlock = new ParserRuleContext();
		outerBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), outerBlock));
		ParserRuleContext innerExpr = new ParserRuleContext(outerBlock, 6);
		braceParser._ctx = innerExpr;
		assertNull("ResilientErrorStrategy must protect matching closer '}'",
			resStrat.singleTokenDeletion(braceParser));

		// Non-anchor junk token BAD followed by ID IS still deleted cleanly
		List<Token> junkToks = Arrays.<Token>asList(
			new CommonToken(T_BAD, "?"),
			new CommonToken(T_ID, "x"));
		Parser junkParser = newLangParser(atn, junkToks, new ArrayList<String>());
		junkParser.setState(atn.getDecisionState(1).stateNumber);
		junkParser._ctx = new ParserRuleContext();
		Token matchedAfterDel = resStrat.singleTokenDeletion(junkParser);
		assertNotNull(matchedAfterDel);
		assertEquals(T_ID, matchedAfterDel.getType());
	}

	@Test
	public void testDelimiterScopedRecoverySetAndBalancedConsumeUntil() {
		ATN atn = buildLangAtn();
		ResilientErrorStrategy strat = new ResilientErrorStrategy();

		// 1. Nested rule frame inside a root block owning an unclosed '{' scopes recovery set to '}'
		Parser p1 = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), new ArrayList<String>());
		ParserRuleContext rootBlock = new ParserRuleContext(null, -1);
		rootBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), rootBlock));
		ParserRuleContext inner = new ParserRuleContext(rootBlock, 6);
		p1._ctx = inner;
		IntervalSet recSet = strat.getErrorRecoverySet(p1);
		assertTrue("Unclosed '{' on root frame must add '}' to recovery set", recSet.contains(T_RBRACE));

		// 2. Balanced consumeUntil skips inner '{ ; ( ) }' and deeply nested '((((((((((;))))))))))' before stopping at outer ';'
		List<Token> nestedTokens = new ArrayList<Token>();
		nestedTokens.add(new CommonToken(T_BAD, "junk"));
		nestedTokens.add(new CommonToken(T_LBRACE, "{"));
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // inner semicolon: must be skipped!
		nestedTokens.add(new CommonToken(T_LPAREN, "("));
		nestedTokens.add(new CommonToken(T_RPAREN, ")"));
		nestedTokens.add(new CommonToken(T_RBRACE, "}"));
		for (int i = 0; i < 10; i++) {
			nestedTokens.add(new CommonToken(T_LPAREN, "(")); // grows openStack > 8
		}
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // inside 10 parens: must be skipped!
		for (int i = 0; i < 10; i++) {
			nestedTokens.add(new CommonToken(T_RPAREN, ")"));
		}
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // outer stop target!
		nestedTokens.add(new CommonToken(T_ID, "after"));

		Parser p2 = newLangParser(atn, nestedTokens, new ArrayList<String>());
		p2._ctx = new ParserRuleContext();
		strat.consumeUntil(p2, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, p2.getInputStream().LA(1));
		assertEquals("Must stop at the outer ';' right before 'after'",
			T_ID, p2.getInputStream().LA(2));

		// 3. P0.9: Mismatched closer '}' must NOT unwind an open '(' (top-frame-only pop; no outward search)
		List<Token> mismatchedUnwind = Arrays.<Token>asList(
			new CommonToken(T_LBRACE, "{"),
			new CommonToken(T_LPAREN, "("),
			new CommonToken(T_RBRACE, "}"), // mismatched with top '(' -> depth must remain 2!
			new CommonToken(T_SEMI, ";"),   // still inside depth 2 -> must NOT stop here!
			new CommonToken(T_RPAREN, ")"), // pops '(' -> depth 1
			new CommonToken(T_RBRACE, "}"), // pops '{' -> depth 0
			new CommonToken(T_SEMI, ";"),   // outer stop target at depth 0!
			new CommonToken(T_ID, "done"));
		Parser p3 = newLangParser(atn, mismatchedUnwind, new ArrayList<String>());
		p3._ctx = new ParserRuleContext();
		strat.consumeUntil(p3, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, p3.getInputStream().LA(1));
		assertEquals("Mismatched '}' must not pop '('; must stop only at depth-0 ';' before 'done'",
			T_ID, p3.getInputStream().LA(2));
	}

	@Test
	public void testFindUnclosedCloserInFrameInterleavedDelimitersAndDeepNesting() {
		ATN atn = buildLangAtn();
		ResilientErrorStrategy strat = new ResilientErrorStrategy();

		// 1. MAJOR-8: Interleaved '{' '(' ')' '(' '{' '}' has innermost unclosed opener '(' (NOT '{')
		Parser pInterleaved = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), new ArrayList<String>());
		ParserRuleContext frame = new ParserRuleContext(null, -1);
		int[] seq = new int[] { T_LBRACE, T_LPAREN, T_RPAREN, T_LPAREN, T_LBRACE, T_RBRACE };
		String[] texts = new String[] { "{", "(", ")", "(", "{", "}" };
		for (int i = 0; i < seq.length; i++) {
			frame.addChild(new TerminalNodeImpl(new CommonToken(seq[i], texts[i]), frame));
		}
		pInterleaved._ctx = new ParserRuleContext(frame, 6);
		IntervalSet recInterleaved = strat.getErrorRecoverySet(pInterleaved);
		assertTrue("Interleaved '{ ( ) ( { }' must scope to innermost unclosed ')'", recInterleaved.contains(T_RPAREN));
		assertFalse("Outer '{' must not shadow innermost unclosed ')'", recInterleaved.contains(T_RBRACE));

		// 2. Deep nesting (> 8 openers) grows the local O(n) opener stack cleanly
		Parser pDeep = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), new ArrayList<String>());
		ParserRuleContext deepFrame = new ParserRuleContext(null, -1);
		for (int i = 0; i < 10; i++) {
			deepFrame.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), deepFrame));
		}
		pDeep._ctx = new ParserRuleContext(deepFrame, 6);
		IntervalSet recDeep = strat.getErrorRecoverySet(pDeep);
		assertTrue("Deeply nested '(' frame (>8) must return ')'", recDeep.contains(T_RPAREN));

		// 3. Fully balanced frame '{ ( ) }' has no unclosed closer
		Parser pBalanced = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), new ArrayList<String>());
		ParserRuleContext balFrame = new ParserRuleContext(null, -1);
		balFrame.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), balFrame));
		balFrame.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), balFrame));
		balFrame.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), balFrame));
		balFrame.addChild(new TerminalNodeImpl(new CommonToken(T_RBRACE, "}"), balFrame));
		pBalanced._ctx = new ParserRuleContext(balFrame, -1);
		IntervalSet recBal = strat.getErrorRecoverySet(pBalanced);
		assertFalse(recBal.contains(T_RBRACE));
		assertFalse(recBal.contains(T_RPAREN));
	}

	/**
	 * Builds the Medeiros &amp; Mascarenhas (ACM SAC 2018) grammar shape:
	 * <pre>
	 *   r0 (stmt): 'if' expr 'then' (expr? | expr) 'end'
	 *   r1 (expr): ID '(' STR ')' | INT
	 * </pre>
	 * where {@code expr} can start with the body token ({@code ID}) and cannot
	 * start with {@code 'then'}.
	 */
	private static ATN buildSacIfThenAtn(boolean nullableBody) {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		BasicState afterIf = new BasicState(); afterIf.ruleIndex = 0;
		BasicState afterCond = new BasicState(); afterCond.ruleIndex = 0;
		BasicState afterThen = new BasicState(); afterThen.ruleIndex = 0;
		BasicState afterBody = new BasicState(); afterBody.ruleIndex = 0;
		BasicBlockStartState bodyOpt = nullableBody ? new BasicBlockStartState() : null;
		BlockEndState bodyOptEnd = nullableBody ? new BlockEndState() : null;
		BasicState bodyCall = nullableBody ? new BasicState() : null;
		if (nullableBody) {
			bodyOpt.ruleIndex = 0;
			bodyOptEnd.ruleIndex = 0;
			bodyOpt.endState = bodyOptEnd;
			bodyCall.ruleIndex = 0;
		}

		BasicBlockStartState eDec = new BasicBlockStartState(); eDec.ruleIndex = 1;
		BlockEndState eEnd = new BlockEndState(); eEnd.ruleIndex = 1; eDec.endState = eEnd;
		BasicState eCallStart = new BasicState(); eCallStart.ruleIndex = 1;
		BasicState eAfterId = new BasicState(); eAfterId.ruleIndex = 1;
		BasicState eAfterLParen = new BasicState(); eAfterLParen.ruleIndex = 1;
		BasicState eAfterStr = new BasicState(); eAfterStr.ruleIndex = 1;
		BasicState eIntStart = new BasicState(); eIntStart.ruleIndex = 1;

		List<ATNState> all = new ArrayList<ATNState>(Arrays.<ATNState>asList(
			r0Start, r0Stop, r1Start, r1Stop,
			afterIf, afterCond, afterThen, afterBody,
			eDec, eEnd, eCallStart, eAfterId, eAfterLParen, eAfterStr, eIntStart));
		if (nullableBody) {
			all.add(bodyOpt);
			all.add(bodyOptEnd);
			all.add(bodyCall);
		}
		for (ATNState s : all) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(eDec);
		if (nullableBody) {
			atn.defineDecisionState(bodyOpt);
		}

		r0Start.addTransition(new AtomTransition(afterIf, T_IF));
		afterIf.addTransition(new RuleTransition(r1Start, 1, 0, afterCond));
		afterCond.addTransition(new AtomTransition(afterThen, T_THEN));
		if (nullableBody) {
			afterThen.addTransition(new EpsilonTransition(bodyOpt));
			bodyOpt.addTransition(new EpsilonTransition(bodyCall));
			bodyOpt.addTransition(new EpsilonTransition(bodyOptEnd));
			bodyCall.addTransition(new RuleTransition(r1Start, 1, 0, bodyOptEnd));
			bodyOptEnd.addTransition(new EpsilonTransition(afterBody));
		}
		else {
			afterThen.addTransition(new RuleTransition(r1Start, 1, 0, afterBody));
		}
		afterBody.addTransition(new AtomTransition(r0Stop, T_END));

		r1Start.addTransition(new EpsilonTransition(eDec));
		eDec.addTransition(new EpsilonTransition(eCallStart));
		eDec.addTransition(new EpsilonTransition(eIntStart));
		eCallStart.addTransition(new AtomTransition(eAfterId, T_ID));
		eAfterId.addTransition(new AtomTransition(eAfterLParen, T_LPAREN));
		eAfterLParen.addTransition(new AtomTransition(eAfterStr, T_STR));
		eAfterStr.addTransition(new AtomTransition(eEnd, T_RPAREN));
		eIntStart.addTransition(new AtomTransition(eEnd, T_INT));
		eEnd.addTransition(new EpsilonTransition(r1Stop));

		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	private static ParserRuleContext runSacParse(ATN atn, ANTLRErrorStrategy strategy, List<String> errors) {
		List<Token> inputTokens = Arrays.<Token>asList(
			new CommonToken(T_IF, "if"),
			new CommonToken(T_THEN, "then"),
			new CommonToken(T_ID, "print"),
			new CommonToken(T_LPAREN, "("),
			new CommonToken(T_STR, "\"that\""),
			new CommonToken(T_RPAREN, ")"),
			new CommonToken(T_END, "end"));
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(inputTokens));
		ParserInterpreter interp = new ParserInterpreter(
			"SacIfThen.g4", VOCAB, Arrays.asList("stmt", "expr"), atn, stream);
		interp.setErrorHandler(strategy);
		interp.setBuildParseTree(true);
		interp.removeErrorListeners();
		interp.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				errors.add(msg);
			}
		});
		return interp.parse(0);
	}

	@Test
	public void testSac2018IfThenEndRealParseOracle() {
		List<String> rules = Arrays.asList("stmt", "expr");

		// 1. Lua-exact nullable-body shape: DefaultErrorStrategy reports 2 errors
		//    (extraneous 'then' + missing 'then' at 'end'); ResilientErrorStrategy reports 1 error.
		ATN luaShapeAtn = buildSacIfThenAtn(true);
		List<String> defErrors = new ArrayList<String>();
		runSacParse(luaShapeAtn, new DefaultErrorStrategy(), defErrors);
		assertEquals("DefaultErrorStrategy must keep reporting 2 errors: " + defErrors, 2, defErrors.size());
		assertTrue("Expected extraneous 'then' error, got: " + defErrors.get(0),
			defErrors.get(0).contains("extraneous input 'then'"));
		assertTrue("Expected missing 'then' at 'end' error, got: " + defErrors.get(1),
			defErrors.get(1).contains("missing 'then' at 'end'"));

		List<String> resErrors = new ArrayList<String>();
		ParserRuleContext resTree = runSacParse(luaShapeAtn, new ResilientErrorStrategy(), resErrors);
		assertEquals("ResilientErrorStrategy must report exactly 1 error: " + resErrors, 1, resErrors.size());
		for (String msg : resErrors) {
			assertFalse("Must not report missing 'then' at 'end': " + msg,
				msg.contains("missing 'then' at 'end'"));
		}
		assertEquals("Expected 5 children on stmt (if, failed cond expr, 'then', body expr, 'end'): "
			+ resTree.toStringTree(rules), 5, resTree.getChildCount());
		assertEquals("if", resTree.getChild(0).getText());
		assertFalse("Body 'print' must not be parsed as the condition",
			org.antlr.v4.runtime.tree.Trees.toStringTree(resTree.getChild(1), rules).contains("print"));
		assertEquals("Terminal 'then' must remain between 'if' and the body", "then", resTree.getChild(2).getText());
		String bodySubtree = org.antlr.v4.runtime.tree.Trees.toStringTree(resTree.getChild(3), rules);
		assertTrue("Body token 'print(\"that\")' must sit on the 'then' branch: " + bodySubtree,
			bodySubtree.contains("print") && bodySubtree.contains("\"that\""));
		assertEquals("end", resTree.getChild(4).getText());

		// 2. Strict non-nullable body shape ('if' expr 'then' expr 'end'):
		//    ResilientErrorStrategy still reports 1 error and retains 'then' + body on the 'then' branch;
		//    DefaultErrorStrategy still reports 2 errors.
		ATN strictShapeAtn = buildSacIfThenAtn(false);
		List<String> defStrictErrors = new ArrayList<String>();
		runSacParse(strictShapeAtn, new DefaultErrorStrategy(), defStrictErrors);
		assertEquals("DefaultErrorStrategy must report 2 errors on non-nullable shape: " + defStrictErrors,
			2, defStrictErrors.size());
		assertTrue(defStrictErrors.get(0).contains("extraneous input 'then'"));

		List<String> resStrictErrors = new ArrayList<String>();
		ParserRuleContext resStrictTree = runSacParse(strictShapeAtn, new ResilientErrorStrategy(), resStrictErrors);
		assertEquals("ResilientErrorStrategy must report 1 error on non-nullable shape: " + resStrictErrors,
			1, resStrictErrors.size());
		assertEquals("then", resStrictTree.getChild(2).getText());
		assertTrue(org.antlr.v4.runtime.tree.Trees.toStringTree(resStrictTree.getChild(3), rules).contains("print"));
		assertFalse(org.antlr.v4.runtime.tree.Trees.toStringTree(resStrictTree.getChild(1), rules).contains("print"));
	}

	@Test
	public void testNonAnchorKeywordsWhileAndReturnAreStillDeleted() {
		final int tWhile = 1;
		final int tReturn = 2;
		final int tId = 3;
		Vocabulary kwVocab = new VocabularyImpl(
			new String[] { null, "'while'", "'return'", null },
			new String[] { null, "WHILE", "RETURN", "ID" });
		ATN atn = new ATN(ATNType.PARSER, tId);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		BasicState matchId = new BasicState(); matchId.ruleIndex = 0;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(matchId);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new EpsilonTransition(matchId));
		matchId.addTransition(new AtomTransition(stop, tId));
		atn.clearDFA();
		atn.getStaticSummary();

		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		for (int kwType : new int[] { tWhile, tReturn }) {
			String kwText = kwType == tWhile ? "while" : "return";
			CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
				new CommonToken(kwType, kwText),
				new CommonToken(tId, "x"))));
			Parser p = new Parser(stream) {
				@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "WHILE", "RETURN", "ID" }; }
				@Override public String[] getRuleNames() { return new String[] { "r" }; }
				@Override public Vocabulary getVocabulary() { return kwVocab; }
				@Override public String getGrammarFileName() { return "Kw.g4"; }
				@Override public ATN getATN() { return atn; }
			};
			p.setInterpreter(new ParserATNSimulator(p, atn));
			p.removeErrorListeners();
			p.setState(matchId.stateNumber);
			p._ctx = new ParserRuleContext();
			Token recovered = strat.singleTokenDeletion(p);
			assertNotNull("Non-anchor keyword '" + kwText + "' should be deleted when LA(2) is expected", recovered);
			assertEquals(tId, recovered.getType());
		}
	}

	@Test
	public void testUnmatchedCloserDeletedOnceMatchingDefaultAndMatchedCloserProtected() {
		// P0.9: An extra unmatched ')' or '}' with no open opener on the stack is deleted once
		// (1 error), consuming the same tokens as DefaultErrorStrategy.
		ATN atn = buildLangAtn();
		List<String> rules = Arrays.asList("stmt", "expr");
		for (int closerType : new int[] { T_RPAREN, T_RBRACE }) {
			String closerText = closerType == T_RPAREN ? ")" : "}";
			List<Token> input = Arrays.<Token>asList(
				new CommonToken(T_IF, "if"),
				new CommonToken(closerType, closerText), // unmatched extra closer before condition expr
				new CommonToken(T_ID, "cond"),
				new CommonToken(T_THEN, "then"),
				new CommonToken(T_INT, "1"),
				new CommonToken(T_END, "end"));

			List<String> defErrors = new ArrayList<String>();
			CommonTokenStream defStream = new CommonTokenStream(new ListTokenSource(input));
			ParserInterpreter defParser = new ParserInterpreter("UnmatchedCloser.g4", VOCAB, rules, atn, defStream);
			defParser.setErrorHandler(new DefaultErrorStrategy());
			defParser.setBuildParseTree(true);
			defParser.removeErrorListeners();
			defParser.addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
					defErrors.add(msg);
				}
			});
			ParserRuleContext defTree = defParser.parse(0);

			List<String> resErrors = new ArrayList<String>();
			CommonTokenStream resStream = new CommonTokenStream(new ListTokenSource(input));
			ParserInterpreter resParser = new ParserInterpreter("UnmatchedCloser.g4", VOCAB, rules, atn, resStream);
			resParser.setErrorHandler(new ResilientErrorStrategy());
			resParser.setBuildParseTree(true);
			resParser.removeErrorListeners();
			resParser.addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
					resErrors.add(msg);
				}
			});
			ParserRuleContext resTree = resParser.parse(0);

			assertEquals("Unmatched '" + closerText + "' must produce 1 error under DefaultErrorStrategy",
				1, defErrors.size());
			assertEquals("Unmatched '" + closerText + "' must produce 1 error under ResilientErrorStrategy",
				1, resErrors.size());
			assertEquals("Token consumption index must match DefaultErrorStrategy for unmatched '" + closerText + "'",
				defStream.index(), resStream.index());
			assertEquals("Parse tree must match DefaultErrorStrategy for unmatched '" + closerText + "'",
				defTree.toStringTree(rules), resTree.toStringTree(rules));
		}

		// A closer WITH a matching unclosed opener on the active frame is still NOT deleted.
		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		Parser matchedParen = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_RPAREN, ")"),
			new CommonToken(T_ID, "x")), new ArrayList<String>());
		matchedParen.setState(atn.getDecisionState(1).stateNumber);
		ParserRuleContext openParenFrame = new ParserRuleContext();
		openParenFrame.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), openParenFrame));
		matchedParen._ctx = new ParserRuleContext(openParenFrame, 6);
		assertNull("Matching closer ')' with open '(' on stack must not be deleted",
			strat.singleTokenDeletion(matchedParen));
	}

	@Test
	public void testCondenseExpectedRulesDiagnosticsAndDirectErrHandlerReassignmentSymmetry() {
		ATN atn = buildLangAtn();
		List<String> condensedErrors = new ArrayList<String>();
		Parser p = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_BAD, "???"),
			new CommonToken(T_END, "end")), condensedErrors);
		p.setState(atn.getDecisionState(1).stateNumber); // eDec expects {ID, INT, STR} == FIRST(expr)
		p._ctx = new ParserRuleContext();

		ResilientErrorStrategy condensed = new ResilientErrorStrategy(true);
		assertTrue(condensed.isCondenseExpectedRules());
		p.setErrorHandler(condensed);

		condensed.reportInputMismatch(p, new InputMismatchException(p));
		condensed.reportUnwantedToken(p);
		condensed.endErrorCondition(p);
		condensed.reportMissingToken(p);
		assertEquals(3, condensedErrors.size());
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(0),
			condensedErrors.get(0).contains("expr"));
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(1),
			condensedErrors.get(1).contains("expr"));
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(2),
			condensedErrors.get(2).contains("expr"));

		// Verify non-condensed mode delegates to standard DefaultErrorStrategy formatting
		List<String> rawErrors = new ArrayList<String>();
		Parser pRaw = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "???")), rawErrors);
		pRaw.setState(atn.getDecisionState(1).stateNumber);
		pRaw._ctx = new ParserRuleContext();
		ResilientErrorStrategy rawStrat = new ResilientErrorStrategy(false);
		rawStrat.reportInputMismatch(pRaw, new InputMismatchException(pRaw));
		rawStrat.reportUnwantedToken(pRaw);
		rawStrat.endErrorCondition(pRaw);
		rawStrat.reportMissingToken(pRaw);
		assertEquals(3, rawErrors.size());
		assertTrue(rawErrors.get(0).contains("ID"));

		// Seam 2 / BP-5.2: direct protected _errHandler reassignment (bypassing setErrorHandler)
		// must still invoke reportMatch() and sync() on the newly assigned strategy!
		final int[] reportMatchCalls = new int[1];
		final int[] syncCalls = new int[1];
		Parser directAssignParser = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_ID, "a"), new CommonToken(T_INT, "1")), new ArrayList<String>());
		directAssignParser._ctx = new ParserRuleContext();
		directAssignParser._errHandler = new DefaultErrorStrategy() {
			@Override
			public boolean isReportMatchRequired() {
				return true;
			}
			@Override
			public void reportMatch(Parser recognizer) {
				reportMatchCalls[0]++;
				super.reportMatch(recognizer);
			}
			@Override
			public void sync(Parser recognizer) throws RecognitionException {
				syncCalls[0]++;
				super.sync(recognizer);
			}
		};
		directAssignParser.setState(atn.getDecisionState(1).stateNumber);
		directAssignParser._syncLa(atn.getDecisionState(1).stateNumber);
		directAssignParser._consume(atn.getDecisionState(1).stateNumber);
		directAssignParser.consume();
		assertEquals("Direct _errHandler assignment must invoke sync()", 1, syncCalls[0]);
		assertTrue("Direct _errHandler assignment must invoke reportMatch() on consume", reportMatchCalls[0] >= 1);
	}

	@Test
	public void testFallbackVocabCacheEdgeContextsRecoverySuppressionAndPairScan() {
		ATN atn = buildLangAtn();

		// 1. structuralTokens fallback path when atn == null and when atn.getStaticSummary() == null,
		//    including cache miss (null vocab), cache miss (non-null vocab), cache hit, and vocab swap
		ResilientErrorStrategy fbStrat = new ResilientErrorStrategy();
		Parser nullAtnNullVocab = new Parser(new CommonTokenStream(new ListTokenSource(
			Collections.<Token>singletonList(new CommonToken(T_SEMI, ";"))))) {
			@Override public String[] getTokenNames() { return SYMBOLICS; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String getGrammarFileName() { return "Null.g4"; }
			@Override public ATN getATN() { return null; }
		};
		nullAtnNullVocab._ctx = new ParserRuleContext();
		fbStrat.consumeUntil(nullAtnNullVocab, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, nullAtnNullVocab.getInputStream().LA(1));

		final ATN noSumAtn = new ATN(ATNType.LEXER, T_BAD);
		assertNull(noSumAtn.getStaticSummary());
		final Vocabulary[] activeVocab = new Vocabulary[] { VOCAB };
		Parser noSumParser = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_LPAREN, "("),
			new CommonToken(T_SEMI, ";"),
			new CommonToken(T_RPAREN, ")"),
			new CommonToken(T_SEMI, ";"))))) {
			@Override public String[] getTokenNames() { return SYMBOLICS; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public Vocabulary getVocabulary() { return activeVocab[0]; }
			@Override public String getGrammarFileName() { return "NoSum.g4"; }
			@Override public ATN getATN() { return noSumAtn; }
		};
		noSumParser._ctx = new ParserRuleContext();
		fbStrat.consumeUntil(noSumParser, IntervalSet.of(T_SEMI)); // builds & caches VOCAB
		assertEquals(T_SEMI, noSumParser.getInputStream().LA(1));
		// Second call with identical vocab instance hits fallback cache
		fbStrat.consumeUntil(noSumParser, IntervalSet.of(T_SEMI));
		// Swap to distinct Vocabulary instance -> misses fallback cache & rebuilds, then scans to EOF
		activeVocab[0] = new VocabularyImpl(LITERALS, SYMBOLICS);
		fbStrat.consumeUntil(noSumParser, IntervalSet.of(T_END));
		assertEquals(Token.EOF, noSumParser.getInputStream().LA(1));

		// 2. getErrorRecoverySet defensive branches: natural ctx == null loop exit, non-ParserRuleContext,
		//    invokingState >= numStates, null invokingState slot, 0-transition invokingState, null followState
		ATN edgeAtn = buildLangAtn();
		BasicState removed = new BasicState(); removed.ruleIndex = 0;
		edgeAtn.addState(removed);
		int removedNum = removed.stateNumber;
		edgeAtn.removeState(removed);
		BasicState nullFollowCaller = new BasicState(); nullFollowCaller.ruleIndex = 0;
		edgeAtn.addState(nullFollowCaller);
		RuleTransition rtNullFollow = new RuleTransition(edgeAtn.ruleToStartState[1], 1, 0, edgeAtn.ruleToStopState[0]);
		rtNullFollow.followState = null;
		nullFollowCaller.addTransition(rtNullFollow);
		edgeAtn.getStaticSummary();

		ResilientErrorStrategy edgeStrat = new ResilientErrorStrategy();
		Parser edgeP = newLangParser(edgeAtn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")),
			new ArrayList<String>());

		// Natural loop exit (ctx becomes null after processing valid invokingState with null parent)
		edgeP._ctx = new ParserRuleContext(null, 6); // 6 == afterIf -> followState == afterCond (expects THEN)
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).contains(T_THEN));

		// Non-ParserRuleContext parent (plain RuleContext)
		RuleContext plainRoot = new RuleContext(null, -1);
		ParserRuleContext withPlainParent = new ParserRuleContext(null, 6);
		withPlainParent.parent = plainRoot;
		edgeP._ctx = withPlainParent;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).contains(T_THEN));

		// Out-of-range invokingState (>= numStates)
		edgeP._ctx = new ParserRuleContext(null, 999);
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// Removed (null) invokingState slot
		edgeP._ctx = new ParserRuleContext(null, removedNum);
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// 0-transition invokingState (RuleStopState)
		edgeP._ctx = new ParserRuleContext(null, edgeAtn.ruleToStopState[0].stateNumber);
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// RuleTransition with null followState
		edgeP._ctx = new ParserRuleContext(null, nullFollowCaller.stateNumber);
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// 3. findUnclosedCloserInFrame: non-null empty children list, null TerminalNode symbol,
		//    non-terminal child, non-opener at depth 0, non-closer at depth > 0, mismatched closer at depth > 0
		ParserRuleContext emptyChildrenFrame = new ParserRuleContext(null, -1);
		emptyChildrenFrame.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), emptyChildrenFrame));
		emptyChildrenFrame.removeLastChild();
		edgeP._ctx = emptyChildrenFrame;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		ParserRuleContext mixedFrame = new ParserRuleContext(null, -1);
		mixedFrame.addChild(new TerminalNodeImpl(null, mixedFrame));                      // sym == null
		mixedFrame.addChild(new ParserRuleContext(mixedFrame, -1));                       // non-TerminalNode
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "id"), mixedFrame)); // depth 0, non-opener
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), mixedFrame)); // depth 0, closer
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), mixedFrame)); // opens '{'
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), mixedFrame));     // depth 1, non-closer
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), mixedFrame)); // depth 1, mismatched closer
		mixedFrame.addChild(new TerminalNodeImpl(new CommonToken(T_RBRACE, "}"), mixedFrame)); // closes '{'
		edgeP._ctx = mixedFrame;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// 4. hasUnclosedOpenerOnStack & hasUnclosedTokenPair:
		//    plain RuleContext parent, closer at balance == 0, balanced opener+closer, non-matching token
		Parser balPairParser = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_RPAREN, ")"),
			new CommonToken(T_ID, "x")), new ArrayList<String>());
		balPairParser.setState(atn.getDecisionState(1).stateNumber);
		RuleContext plainGrandparent = new RuleContext(null, -1);
		ParserRuleContext balParent = new ParserRuleContext(null, -1);
		balParent.parent = plainGrandparent;
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), balParent)); // closer while balance == 0
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), balParent));     // unrelated token
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), balParent)); // balance -> 1
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), balParent)); // balance -> 0
		balPairParser._ctx = balParent;
		Token deletedBalanced = edgeStrat.singleTokenDeletion(balPairParser);
		assertNotNull("Balanced '()' with leading stray ')' must not protect extra ')'", deletedBalanced);
		assertEquals(T_ID, deletedBalanced.getType());

		// 5. Condensed reportUnwantedToken / reportMissingToken suppress duplicates while in error recovery mode
		List<String> supErrors = new ArrayList<String>();
		Parser supParser = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), supErrors);
		supParser.setState(atn.getDecisionState(1).stateNumber);
		supParser._ctx = new ParserRuleContext();
		ResilientErrorStrategy supStrat = new ResilientErrorStrategy(true);
		supParser.setErrorHandler(supStrat);
		supStrat.beginErrorCondition(supParser);
		supStrat.reportUnwantedToken(supParser);
		supStrat.reportMissingToken(supParser);
		assertTrue("Condensed error reports must be suppressed while already in error recovery mode",
			supErrors.isEmpty());
	}

	@Test
	public void testStructuralTokensClassificationCachingAndConcurrency() throws Exception {
		String[] literals = new String[] {
			null, "'('", "')'", "'{'", "'}'", "'['", "']'", "';'",
			"'then'", "'else'", "'elif'", "'elsif'", "'elseif'",
			"'end'", "'catch'", "'finally'", "'do'", "'fi'", "'done'", "'if'", "'id'"
		};
		Vocabulary vocab = new VocabularyImpl(literals, new String[literals.length]);
		StructuralTokens st = StructuralTokens.fromVocabulary(vocab, literals.length - 1);

		assertTrue(st.isOpener(1));
		assertTrue(st.isCloser(2));
		assertEquals(2, st.matchingCloser(1));
		assertEquals(1, st.matchingOpener(2));

		assertTrue(st.isOpener(3));
		assertTrue(st.isCloser(4));
		assertEquals(4, st.matchingCloser(3));
		assertEquals(3, st.matchingOpener(4));

		assertTrue(st.isOpener(5));
		assertTrue(st.isCloser(6));
		assertEquals(6, st.matchingCloser(5));
		assertEquals(5, st.matchingOpener(6));

		assertFalse(st.isAnchor(2));
		assertFalse(st.isAnchor(4));
		assertFalse(st.isAnchor(6));
		for (int tok = 7; tok <= 18; tok++) {
			assertTrue("Anchor token " + literals[tok], st.isAnchor(tok));
		}
		assertFalse(st.isAnchor(19));
		assertFalse(st.isAnchor(20));

		// Out-of-bounds and malformed-literal guards
		assertFalse(st.isOpener(0));
		assertFalse(st.isOpener(999));
		assertFalse(st.isCloser(0));
		assertFalse(st.isCloser(999));
		assertFalse(st.isAnchor(0));
		assertFalse(st.isAnchor(999));
		assertEquals(Token.INVALID_TYPE, st.matchingCloser(0));
		assertEquals(Token.INVALID_TYPE, st.matchingCloser(999));
		assertEquals(Token.INVALID_TYPE, st.matchingOpener(0));
		assertEquals(Token.INVALID_TYPE, st.matchingOpener(999));

		String[] edgeLits = new String[] {
			null, "", "'", "''", "abc", "'ab", "a'",
			"'('", "')'", "'('", "')'", "'{'", "'}'", "'{'", "'}'", "'['", "']'", "'['", "']'",
			"';'", "'x'", "'while'"
		};
		Vocabulary edgeVocab = new VocabularyImpl(edgeLits, new String[edgeLits.length]);
		StructuralTokens edgeSt = StructuralTokens.fromVocabulary(edgeVocab, edgeLits.length - 1);
		assertTrue(edgeSt.isOpener(7));
		assertTrue(edgeSt.isCloser(8));
		assertFalse(edgeSt.isAnchor(5));
		assertFalse(edgeSt.isAnchor(21));

		Vocabulary unpairedVocab = new VocabularyImpl(new String[] { null, "'('", "'}'" }, new String[3]);
		StructuralTokens unpaired = StructuralTokens.fromVocabulary(unpairedVocab, 2);
		assertFalse(unpaired.isOpener(1));
		assertFalse(unpaired.isCloser(2));

		// Cache hit/miss on (vocab, maxTok) and concurrent multi-vocabulary atomicity
		final Vocabulary vocabA = new VocabularyImpl(
			new String[] { null, "'('", "')'", "'then'", "'id1'", "'id2'", "'id3'" },
			new String[] { null, "LP", "RP", "THEN", "ID1", "ID2", "ID3" });
		final Vocabulary vocabB = new VocabularyImpl(
			new String[] { null, "'id1'", "'id2'", "'id3'", "'{'", "'}'", "'end'" },
			new String[] { null, "ID1", "ID2", "ID3", "LB", "RB", "END" });
		assertSame(StructuralTokens.getCached(vocabA, 6), StructuralTokens.getCached(vocabA, 6));
		assertNotSame(StructuralTokens.getCached(vocabA, 6), StructuralTokens.getCached(vocabA, 3));

		final int iterations = 40_000;
		final java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
		final java.util.concurrent.atomic.AtomicReference<Throwable> failure =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();

		Thread tA = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					start.await();
					for (int i = 0; i < iterations && failure.get() == null; i++) {
						StructuralTokens cur = StructuralTokens.getCached(vocabA, 6);
						if (!cur.isOpener(1) || !cur.isCloser(2) || !cur.isAnchor(3)
							|| cur.isAnchor(2) || cur.isOpener(4) || cur.isCloser(5) || cur.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError(
								"vocabA received mismatched StructuralTokens at iteration " + i));
							return;
						}
					}
				}
				catch (Throwable t) {
					failure.compareAndSet(null, t);
				}
			}
		}, "struct-tok-vocabA");

		Thread tB = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					start.await();
					for (int i = 0; i < iterations && failure.get() == null; i++) {
						StructuralTokens cur = StructuralTokens.getCached(vocabB, 6);
						if (cur.isOpener(1) || cur.isCloser(2) || cur.isAnchor(3)
							|| !cur.isOpener(4) || !cur.isCloser(5) || cur.isAnchor(5) || !cur.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError(
								"vocabB received mismatched StructuralTokens at iteration " + i));
							return;
						}
					}
				}
				catch (Throwable t) {
					failure.compareAndSet(null, t);
				}
			}
		}, "struct-tok-vocabB");

		tA.start();
		tB.start();
		tA.join(30_000L);
		tB.join(30_000L);
		assertFalse("Thread A timed out", tA.isAlive());
		assertFalse("Thread B timed out", tB.isAlive());
		if (failure.get() != null) {
			throw new AssertionError("Concurrent StructuralTokens.getCached race detected", failure.get());
		}

		// ResilientErrorStrategy with getATN() returning null hits fallback maxTok = 0 cleanly
		CommonTokenStream nullAtnStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_SEMI, ";"))));
		Parser nullAtnParser = new Parser(nullAtnStream) {
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "NullAtn.g4"; }
			@Override public ATN getATN() { return null; }
		};
		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		nullAtnParser.setErrorHandler(strat);
		nullAtnParser._ctx = new ParserRuleContext();
		// singleTokenDeletion populates StructuralTokens first when atn == null and then hits getATN() in getExpectedTokens
		boolean nullAtnThrewNpe = false;
		try {
			strat.singleTokenDeletion(nullAtnParser);
		}
		catch (NullPointerException expected) {
			nullAtnThrewNpe = true;
		}
		assertTrue("Expected getExpectedTokens() to hit null getATN() after StructuralTokens init", nullAtnThrewNpe);
	}

	@Test
	public void testStructuralTokensSlotCollisionAndStrategyCacheMiss() {
		final int maxTok = 4;
		Vocabulary v0 = new VocabularyImpl(
			new String[] { null, "'('", "')'", "'a'", "';'" },
			new String[] { null, "LP", "RP", "A", "SEMI" });
		int slot0 = structuralSlot(v0, maxTok);
		Vocabulary colliding = null;
		for (int attempt = 0; attempt < 2048; attempt++) {
			Vocabulary cand = new VocabularyImpl(
				new String[] { null, "'{'", "'}'", "'b'", "'end'" },
				new String[] { null, "LB", "RB", "B", "END" });
			if (structuralSlot(cand, maxTok) == slot0) {
				colliding = cand;
				break;
			}
		}
		assertNotNull("Expected slot collision within 2048 attempts for 64-slot table", colliding);
		StructuralTokens s0 = StructuralTokens.getCached(v0, maxTok);
		assertTrue(s0.isOpener(1));
		assertEquals(')', vocabCloseChar(v0));
		StructuralTokens s1 = StructuralTokens.getCached(colliding, maxTok);
		assertNotSame(s0, s1);
		assertTrue(s1.isOpener(1));
		assertEquals("'}'", colliding.getLiteralName(2));
		// Re-lookup v0 verifies overwritten cache slot rebuilds cleanly on vocabRef mismatch
		assertTrue(StructuralTokens.getCached(v0, maxTok).isCloser(2));

		// Exercise ResilientErrorStrategy cache miss across (same vocab, diff maxTok) and (diff vocab, same maxTok)
		ATN atnSmall = new ATN(ATNType.PARSER, 4);
		ATN atnLarge = new ATN(ATNType.PARSER, 6);
		ResilientErrorStrategy strategy = new ResilientErrorStrategy();
		Parser pSameVocabA = stubNullParser(v0, atnSmall, 99);
		Parser pSameVocabB = stubNullParser(v0, atnLarge, 99);
		Parser pDiffVocab = stubNullParser(colliding, atnLarge, 99);
		for (Parser p : new Parser[] { pSameVocabA, pSameVocabB, pDiffVocab }) {
			p.setErrorHandler(strategy);
			p._ctx = new ParserRuleContext();
			boolean threwExpected = false;
			try {
				strategy.singleTokenDeletion(p);
			}
			catch (IllegalArgumentException expected) {
				threwExpected = true;
			}
			assertTrue("Expected empty-ATN Invalid state number exception after StructuralTokens refresh", threwExpected);
		}
		assertNull(strategy.singleTokenDeletion(stubNullParser(colliding, atnLarge, 4)));
	}

	private static char vocabCloseChar(Vocabulary v) {
		String s = v.getLiteralName(2);
		return s.charAt(1);
	}

	private static int structuralSlot(Vocabulary vocab, int maxTok) {
		int h = System.identityHashCode(vocab) ^ (maxTok * 0x9E3779B9);
		h ^= (h >>> 16);
		return h & 63;
	}

	private static Parser stubNullParser(final Vocabulary vocab, final ATN atn, int tokType) {
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(tokType, "t"))));
		return new Parser(ts) {
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Stub.g4"; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public ATN getATN() { return atn; }
		};
	}
}
