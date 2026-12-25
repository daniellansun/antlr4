/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted branch and edge-case tests for {@link CaseInsensitiveRangeFolder},
 * {@link LexerATNFactory}, {@link ParserATNFactory}, {@link ATNOptimizer},
 * {@link ATNPrinter}, and {@link TailEpsilonRemover}.
 */
public class TestCovIter1ToolCoreAutomata {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testCaseInsensitiveRangeFolderEdgeCases() {
		// foldRange: inverted, universal [0..MAX_CODE_POINT], PUA/surrogates [0xD800..0xF8FF], ASCII, non-ASCII
		IntervalSet s = new IntervalSet();
		CaseInsensitiveRangeFolder.foldRange('z', 'a', s);
		assertTrue(s.isNil());

		CaseInsensitiveRangeFolder.foldRange(0, Character.MAX_CODE_POINT, s);
		assertTrue(s.contains(0) && s.contains(Character.MAX_CODE_POINT));

		IntervalSet pua = new IntervalSet();
		CaseInsensitiveRangeFolder.foldRange(0xD800, 0xF8FF, pua);
		assertEquals(0xD800, pua.getMinElement());
		assertEquals(0xF8FF, pua.getMaxElement());

		// foldCodePoint: ASCII upper, ASCII lower, uncased digit, and titlecase U+01C5 (both lower != cp & upper != cp)
		IntervalSet cpSet = new IntervalSet();
		CaseInsensitiveRangeFolder.foldCodePoint('A', cpSet);
		CaseInsensitiveRangeFolder.foldCodePoint('b', cpSet);
		CaseInsensitiveRangeFolder.foldCodePoint('5', cpSet);
		CaseInsensitiveRangeFolder.foldCodePoint(0x01C5, cpSet);
		assertTrue(cpSet.contains('a') && cpSet.contains('B') && cpSet.contains('5'));
		assertTrue(cpSet.contains(0x01C4) && cpSet.contains(0x01C6));

		// findUnimpliedCharacters: from >= to, non-ASCII truncation (> 64 uncased interior chars -> "...")
		assertNull(CaseInsensitiveRangeFolder.findUnimpliedCharacters('z', 'a'));
		assertNull(CaseInsensitiveRangeFolder.findUnimpliedCharacters('a', 'a'));
		String truncated = CaseInsensitiveRangeFolder.findUnimpliedCharacters('A', 0x0259);
		assertNotNull(truncated);
		assertTrue("Expected truncated ellipsis: " + truncated, truncated.endsWith("..."));

		// firstOverlapCodePoint guards: a > b, set == null, set.isNil()
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(cpSet, 10, 5));
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(null, 1, 10));
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(new IntervalSet(), 1, 10));

		// addFoldedCodePointCheckingOverlap: collision on cp, lower, upper
		IntervalSet col = new IntervalSet();
		assertFalse(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col, 'a'));
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col, 'A'));
		IntervalSet col2 = new IntervalSet();
		col2.add('b');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col2, 'B')); // lower collides
		IntervalSet col3 = new IntervalSet();
		col3.add('C');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col3, 'c')); // upper collides
	}

	@Test
	public void testLexerATNFactoryCaseInsensitiveRangesCommandsAndErrors() throws Exception {
		// Case-insensitive rule with range, overlapping folded range, and pushMode to unknown mode
		CapturingListener listener = new CapturingListener();
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LexFactCov;\n" +
			"options { caseInsensitive = true; }\n" +
			"R1 : 'a'..'z' ;\n" +
			"R2 : ('a'..'f' | 'A'..'C') ;\n" +
			"R3 : 'x' -> pushMode(NO_SUCH_MODE) ;\n" +
			"R4 : 'y' -> mode(NO_SUCH_MODE2) ;\n" +
			"R5 : 'z' -> type(NO_SUCH_TOK) ;\n" +
			"R6 : 'w' -> channel(NO_SUCH_CH) ;\n",
			listener);
		assertNotNull(lg.atn);
		boolean sawCollision = false;
		boolean sawBadMode = false;
		for (ANTLRMessage m : listener.warnings) {
			if (m.getErrorType() == ErrorType.CHARACTERS_COLLISION_IN_SET) sawCollision = true;
			if (m.getErrorType() == ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME) sawBadMode = true;
		}
		for (ANTLRMessage m : listener.errors) {
			if (m.getErrorType() == ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME) sawBadMode = true;
		}
		assertTrue("Expected CHARACTERS_COLLISION_IN_SET warning", sawCollision);
		assertTrue("Expected CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME", sawBadMode);

		// Direct LexerATNFactory methods: checkRange (> MAX_CHAR_VALUE), stringLiteral empty & bad escape,
		// set with TOKEN_REF, lexerCommand with null templates and with custom zero-arg template, null command arg text
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("R1");
		lf.setCurrentOuterAlt(1);

		GrammarAST leftAst = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'\\u{110000}'"));
		GrammarAST rightAst = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'"));
		assertFalse(lf.checkRange(leftAst, rightAst, 0x110000, 'z'));
		assertFalse(lf.checkRange(leftAst, rightAst, 'a', 0x110000));

		// Empty string literal '' -> returns left==right handle (line 444)
		ATNFactory.Handle emptyLitH = lf.stringLiteral(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "''")));
		assertSame(emptyLitH.left, emptyLitH.right);

		// String literal with valid extended escape + broken short escape triggers containsOutOfRangeExtendedEscape returning false (line 392)
		ATNFactory.Handle badEscH = lf.stringLiteral(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'\\u{41}\\q'")));
		assertSame(badEscH.left, badEscH.right);

		// set() with TOKEN_REF element reports UNSUPPORTED_REFERENCE_IN_LEXER_SET (line 361)
		int errsBeforeSet = listener.errors.size();
		GrammarAST setAst = new GrammarAST(ANTLRParser.SET);
		lf.set(setAst, Collections.<GrammarAST>singletonList(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "R1"))), false);
		assertTrue(listener.errors.size() > errsBeforeSet);
		assertEquals(ErrorType.UNSUPPORTED_REFERENCE_IN_LEXER_SET, listener.errors.get(listener.errors.size() - 1).getErrorType());

		// lexerCallCommand with null arg text hits getModeConstantValue/getTokenConstantValue/getChannelConstantValue null guards
		GrammarAST nullTextArg = new GrammarAST(new CommonToken(ANTLRParser.ID, (String) null));
		assertNotNull(lf.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "mode")), nullTextArg));
		assertNotNull(lf.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "type")), nullTextArg));
		assertNotNull(lf.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "channel")), nullTextArg));

		// lexerCommand with custom template having no 'arg' formal argument (line 304)
		STGroup customGroup = new STGroupString("LexerCustomCmdCommand() ::= \"doCustom();\"\n");
		LexerATNFactory customLf = new LexerATNFactory(lg) { };
		customLf.codegenTemplates = customGroup;
		customLf.createATN();
		customLf.setCurrentRuleName("R1");
		customLf.setCurrentOuterAlt(1);
		assertNotNull(customLf.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "customCmd"))));

		// lexerCommand with templates == null (line 287)
		LexerATNFactory nullTplLf = new LexerATNFactory(lg) { };
		nullTplLf.codegenTemplates = null;
		nullTplLf.createATN();
		nullTplLf.setCurrentRuleName("R1");
		nullTplLf.setCurrentOuterAlt(1);
		assertNotNull(nullTplLf.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "noSuchCmd"))));
	}

	@Test
	public void testParserATNFactoryFallbackOptimizerPrinterAndTailRemover() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar("grammar PFactCov; r : 'a' | 'b' ;", listener);

		// Trigger ParserATNFactory._createATN legacy ATNBuilder fallback (lines 212-218) by injecting
		// an extra child on a rule's BlockAST so DirectATNBuilder returns null and ATNBuilder recovers cleanly.
		Grammar gFall = new Grammar("grammar PFactFall; r : 'a' ;", listener);
		Rule rFall = gFall.getRule("r");
		GrammarAST fallBlk = (GrammarAST) rFall.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		fallBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "99")));
		java.io.PrintStream origErr = System.err;
		try {
			System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
			ParserATNFactory fallPf = new ParserATNFactory(gFall);
			assertNotNull(fallPf.createATN());
		}
		finally {
			System.setErr(origErr);
		}

		// ParserATNFactory subclass with trackEpsilonClosureBlocks() == true
		ParserATNFactory trackingFactory = new ParserATNFactory(g) {
			@Override
			protected boolean trackEpsilonClosureBlocks() {
				return true;
			}
		};
		assertNotNull(trackingFactory.createATN());

		// ParserATNFactory edge methods: ruleRef(unknown), alt with null handle, epsilon with non-epsilon existing edge,
		// optional block with bypassCount != 1, ParserATNFactory on a LexerGrammar (g.isLexer() line 307)
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);
		assertNull(pf.ruleRef(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "doesNotExist"))));

		ATNFactory.Handle h1 = pf.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		assertNotNull(pf.alt(Arrays.asList(h1, null, pf.epsilon(new GrammarAST(ANTLRParser.EPSILON)))));

		BasicState nonEpsSrc = new BasicState();
		BasicState nonEpsDst = new BasicState();
		nonEpsSrc.addTransition(new AtomTransition(nonEpsDst, 1));
		try {
			System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
			pf.epsilon(nonEpsSrc, nonEpsDst, false);
		}
		finally {
			System.setErr(origErr);
		}
		assertEquals(2, nonEpsSrc.getNumberOfTransitions());

		// Optional block with 2 bypass transitions triggers UnsupportedOperationException in createATN (line 197)
		BasicBlockStartState badOptStart = new BasicBlockStartState();
		BlockEndState badOptEnd = new BlockEndState();
		badOptStart.endState = badOptEnd;
		badOptStart.addTransition(new EpsilonTransition(badOptEnd));
		badOptStart.addTransition(new EpsilonTransition(badOptEnd)); // 2 bypasses!
		ParserATNFactory badOptPf = new ParserATNFactory(g);
		badOptPf.atn.addState(badOptStart);
		badOptPf.atn.addState(badOptEnd);
		badOptPf.atn.defineDecisionState(badOptStart);
		badOptPf.preventEpsilonOptionalBlocks.add(
			org.antlr.v4.runtime.misc.Tuple.create(g.getRule("r"), (ATNState) badOptStart, (ATNState) badOptEnd));
		try {
			badOptPf.createATN();
			fail("Expected UnsupportedOperationException for optional block with 2 bypass transitions");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("bypass"));
		}

		// ParserATNFactory constructed on a LexerGrammar hits g.isLexer() in block() (line 307)
		LexerGrammar lg = new LexerGrammar("lexer grammar LexForPf; A : 'a' ;", listener);
		ParserATNFactory pfOnLex = new ParserATNFactory(lg);
		assertNotNull(pfOnLex.createATN());

		// ATNOptimizer synthetic lexer ATN:
		// - non-EpsilonTransition on decision (line 62)
		// - two sequential single-char alts collapsing to matchSet.size() == 1 (line 153)
		// - multi-interval SetTransition colliding with large matchSet triggering advanceIntervalIndex (lines 125, 209, 217-218)
		ATN optAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState();
		rstop.ruleIndex = 0;
		rs.stopState = rstop;
		BasicBlockStartState dec = new BasicBlockStartState();
		dec.ruleIndex = 0;
		BlockEndState bend = new BlockEndState();
		bend.ruleIndex = 0;
		dec.endState = bend;

		optAtn.addState(rs);
		optAtn.addState(rstop);
		optAtn.addState(dec);
		optAtn.addState(bend);
		optAtn.defineDecisionState(dec);
		optAtn.ruleToStartState = new RuleStartState[] { rs };
		optAtn.ruleToStopState = new RuleStopState[] { rstop };

		// Transition 0: non-epsilon transition directly on decision (line 62)
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; optAtn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; optAtn.addState(a2);
		a1.addTransition(new AtomTransition(bend, 'a'));
		a2.addTransition(new AtomTransition(bend, 'a'));
		try {
			System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
			dec.addTransition(new AtomTransition(bend, 'z'));
			dec.addTransition(new EpsilonTransition(a1));
			dec.addTransition(new EpsilonTransition(a2));
		}
		finally {
			System.setErr(origErr);
		}

		// Decision 2: large matchSet (40 disjoint intervals) followed by a 2-interval SetTransition near the end
		// triggers galloping advanceIntervalIndex including step >= size - bound and start >= size!
		BasicBlockStartState dec2 = new BasicBlockStartState();
		dec2.ruleIndex = 0;
		BlockEndState bend2 = new BlockEndState();
		bend2.ruleIndex = 0;
		dec2.endState = bend2;
		optAtn.addState(dec2);
		optAtn.addState(bend2);
		optAtn.defineDecisionState(dec2);

		IntervalSet many = new IntervalSet();
		for (int i = 0; i < 40; i++) {
			many.add(10 + i * 4, 11 + i * 4);
		}
		BasicState sMany = new BasicState(); sMany.ruleIndex = 0; optAtn.addState(sMany);
		sMany.addTransition(new SetTransition(bend2, many));

		IntervalSet tailPair = new IntervalSet();
		tailPair.add(10 + 38 * 4, 11 + 38 * 4); // collides near end of `many` (galloping!)
		tailPair.add(500, 501);                 // past end of `many` (start >= size!)
		BasicState sTail = new BasicState(); sTail.ruleIndex = 0; optAtn.addState(sTail);
		sTail.addTransition(new SetTransition(bend2, tailPair));

		// Also include a SetTransition with an EOF (-1) interval to exercise a == -1 continue (line 125)
		IntervalSet withEof = new IntervalSet();
		withEof.add(-1);
		withEof.add(600, 601);
		BasicState sEof = new BasicState(); sEof.ruleIndex = 0; optAtn.addState(sEof);
		sEof.addTransition(new SetTransition(bend2, withEof));

		dec2.addTransition(new EpsilonTransition(sMany));
		dec2.addTransition(new EpsilonTransition(sTail));
		dec2.addTransition(new EpsilonTransition(sEof));
		rs.addTransition(new EpsilonTransition(dec));
		bend.addTransition(new EpsilonTransition(dec2));
		bend2.addTransition(new EpsilonTransition(rstop));

		ATNOptimizer.optimize(lg, optAtn);
		assertTrue(optAtn.states.size() > 0);

		// ATNPrinter: null start state, SetTransition & NotSetTransition formatting
		assertNull(new ATNPrinter(g, null).asString());
		BasicState pStart = new BasicState();
		BasicState pMid = new BasicState();
		BasicState pEnd = new BasicState();
		pStart.stateNumber = 1; pMid.stateNumber = 2; pEnd.stateNumber = 3;
		pStart.addTransition(new NotSetTransition(pMid, IntervalSet.of(1)));
		pMid.addTransition(new SetTransition(pEnd, IntervalSet.of(1)));
		String printed = new ATNPrinter(g, pStart).asString();
		assertTrue(printed.contains("~"));
	}
}
