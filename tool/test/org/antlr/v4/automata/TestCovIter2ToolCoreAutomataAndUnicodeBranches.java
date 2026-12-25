/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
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
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroupString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and edge-case coverage tests for {@link ParserATNFactory},
 * {@link LexerATNFactory}, {@link ATNOptimizer}, and
 * {@link CaseInsensitiveRangeFolder}.
 */
public class TestCovIter2ToolCoreAutomataAndUnicodeBranches {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testParserATNFactoryRemainingLinesAndBranches() throws Exception {
		CapturingListener listener = new CapturingListener();

		// L307: ParserATNFactory on a 2-alt LexerGrammar hits `if (g.isLexer())` in block()
		LexerGrammar lg2Alt = new LexerGrammar(
			"lexer grammar LexTwoAlt;\n" +
			"A : 'a' 'x' | 'b' 'y' ;\n",
			listener);
		ParserATNFactory pfLex = new ParserATNFactory(lg2Alt);
		assertNotNull(pfLex.createATN());

		Grammar g = new Grammar("grammar PfBr; r : 'a' 'b' ;", listener);
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		// L865: 0-arg newState()
		ATNState st = pf.newState();
		assertNotNull(st);

		// L490: block() with unexpected ebnfRoot type returns null
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		ATNFactory.Handle h1 = pf.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		ATNFactory.Handle h2 = pf.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		assertNull(pf.block(blk, new GrammarAST(new CommonToken(ANTLRParser.ID, "badEbnf")), Arrays.asList(h1, h2)));

		// L557, L559, L575: elemList with Handle having null left / null right (triggers connectElements null guards)
		ATNFactory.Handle nullLeft = new ATNFactory.Handle(null, pf.newState());
		ATNFactory.Handle nullRight = new ATNFactory.Handle(pf.newState(), null);
		assertNotNull(pf.elemList(Arrays.asList(h1, nullLeft, nullRight, h2)));

		// L884, L886: blockHasWildcardAlt with non-AltAST child, AltAST with ELEMENT_OPTIONS + WILDCARD,
		// and 2-child AltAST whose child 0 is NOT ELEMENT_OPTIONS
		BlockAST wcBlk1 = new BlockAST(ANTLRParser.BLOCK);
		wcBlk1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notAlt")));
		AltAST twoNonOpts = new AltAST(ANTLRParser.ALT);
		twoNonOpts.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		twoNonOpts.addChild(new GrammarAST(new CommonToken(ANTLRParser.WILDCARD, ".")));
		wcBlk1.addChild(twoNonOpts);
		assertFalse(ParserATNFactory.blockHasWildcardAlt(wcBlk1));

		BlockAST wcBlk2 = new BlockAST(ANTLRParser.BLOCK);
		AltAST optsWc = new AltAST(ANTLRParser.ALT);
		optsWc.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		optsWc.addChild(new GrammarAST(new CommonToken(ANTLRParser.WILDCARD, ".")));
		wcBlk2.addChild(optsWc);
		assertTrue(ParserATNFactory.blockHasWildcardAlt(wcBlk2));
	}

	@Test
	public void testLexerATNFactoryAndATNOptimizerRemainingBranches() throws Exception {
		CapturingListener listener = new CapturingListener();

		// LexerATNFactory command error branches:
		// - skip(arg) & more(arg) (unwanted arg), bare mode & bare channel (missing arg)
		// - non-Java language option triggers eager target template loading (L99)
		// - charset escape & dash-range edge cases (L583)
		LexerGrammar lgPy = new LexerGrammar(
			"lexer grammar LexPyBr;\n" +
			"options { language = Python3; }\n" +
			"A : 'a' -> skip(1) ;\n" +
			"B : 'b' -> more(1) ;\n" +
			"C : 'c' -> mode ;\n" +
			"D : 'd' -> channel ;\n" +
			"E : [-a-z\\p{Lu}-0-9-] ;\n",
			listener);
		assertNotNull(lgPy.atn);
		assertFalse(listener.errors.isEmpty());

		// LexerATNFactory custom command templates: formal arg missing vs formal arg present without arg (L267, L299)
		LexerATNFactory lf = new LexerATNFactory(lgPy) { };
		lf.codegenTemplates = new STGroupString(
			"LexerNoArgCmdCommand() ::= \"noArg();\"\n" +
			"LexerNeedArgCmdCommand(arg) ::= \"needArg(<arg>);\"\n");
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);
		int errsBefore = listener.errors.size();
		assertNotNull(lf.lexerCallCommand(
			new GrammarAST(new CommonToken(ANTLRParser.ID, "noArgCmd")),
			new GrammarAST(new CommonToken(ANTLRParser.ID, "x"))));
		assertNotNull(lf.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "needArgCmd"))));
		assertTrue(listener.errors.size() >= errsBefore + 2);

		// LexerATNFactory L392: containsOutOfRangeExtendedEscape with unclosed and non-hex extended escapes
		ATNFactory.Handle hUnclosed = lf.stringLiteral(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'\\u{41'")));
		assertSame(hUnclosed.left, hUnclosed.right);
		ATNFactory.Handle hNonHex = lf.stringLiteral(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'\\u{zzzz}\\q'")));
		assertSame(hNonHex.left, hNonHex.right);

		// LexerATNFactory with unknown language -> getCodegenTemplates() hits target == null (L112, L116)
		// and custom command template with formalArguments == null (L267, L299)
		LexerGrammar lgUnknown = new LexerGrammar(
			"lexer grammar LexUnkTgt;\noptions { language = MissingLangXYZ; }\nA : 'a' ;\n", listener);
		LexerATNFactory lfUnk = new LexerATNFactory(lgUnknown);
		lfUnk.createATN();
		lfUnk.setCurrentRuleName("A");
		lfUnk.setCurrentOuterAlt(1);
		assertNotNull(lfUnk.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "customCmd"))));

		// ATNOptimizer: NotSetTransition (L98), large gallop intervals (L214, L216), and exact boundary intervals
		ATN optAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState(); rstop.ruleIndex = 0;
		rs.stopState = rstop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		dec.endState = bend;
		optAtn.addState(rs); optAtn.addState(rstop); optAtn.addState(dec); optAtn.addState(bend);
		optAtn.defineDecisionState(dec);
		optAtn.ruleToStartState = new RuleStartState[] { rs };
		optAtn.ruleToStopState = new RuleStopState[] { rstop };

		IntervalSet many = new IntervalSet();
		for (int i = 0; i < 40; i++) {
			many.add(10 + i * 4, 11 + i * 4);
		}
		BasicState sMany = new BasicState(); sMany.ruleIndex = 0; optAtn.addState(sMany);
		sMany.addTransition(new SetTransition(bend, many));

		IntervalSet nearStart = new IntervalSet();
		nearStart.add(14, 15);
		nearStart.add(150, 151); // forces galloping past multiple powers of 2 -> hits L214, L216!
		nearStart.add(999, 1000); // target past all intervals -> hits bound >= size!
		BasicState sNear = new BasicState(); sNear.ruleIndex = 0; optAtn.addState(sNear);
		sNear.addTransition(new SetTransition(bend, nearStart));

		// NotSetTransition inside lexer decision hits L98!
		BasicState sNot = new BasicState(); sNot.ruleIndex = 0; optAtn.addState(sNot);
		sNot.addTransition(new org.antlr.v4.runtime.atn.NotSetTransition(bend, IntervalSet.of('a', 'b')));

		dec.addTransition(new EpsilonTransition(sMany));
		dec.addTransition(new EpsilonTransition(sNear));
		dec.addTransition(new EpsilonTransition(sNot));
		rs.addTransition(new EpsilonTransition(dec));
		bend.addTransition(new EpsilonTransition(rstop));
		ATNOptimizer.optimize(lgPy, optAtn);
		assertTrue(optAtn.states.size() > 0);
	}
}
