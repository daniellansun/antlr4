/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.ATNOptimizer;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.antlr.v4.unicode.UnicodeData;
import org.junit.Test;
import org.stringtemplate.v4.STGroupString;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Iteration 3 branch-sweep tests for hand-written {@code semantics},
 * {@code automata}, {@code misc}, and {@code unicode} classes
 * in {@code tool-core}.
 */
public class TestCovIter3ToolCoreHwBranchesSweep {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }

		boolean hasError(ErrorType t) {
			for (ANTLRMessage m : errors) if (m.getErrorType() == t) return true;
			return false;
		}
	}

	@Test
	public void testSemanticsPipelineBasicChecksAndPurityRemainingBranches() throws Exception {
		// 1. SemanticPipeline L266-267: conflicting duplicate literal when typeToStringLiteralList
		//    already holds that literal at slot `value` -> clears typeToStringLiteralList.set(value, null)!
		CapturingListener semL = new CapturingListener();
		LexerGrammar lexDup = new LexerGrammar("lexer grammar SemDupSlot;\nT1 : 'same' ;\nT2 : 'same' ;\n", semL);
		int t1Type = lexDup.getTokenType("T1");
		assertTrue(t1Type > 0);
		while (lexDup.typeToStringLiteralList.size() <= t1Type) {
			lexDup.typeToStringLiteralList.add(null);
		}
		lexDup.typeToStringLiteralList.set(t1Type, "'same'");
		lexDup.stringLiteralToTypeMap.put("'same'", t1Type);
		new SemanticPipeline(lexDup).assignLexerTokenTypes(lexDup, Collections.<GrammarAST>emptyList());
		assertNull(lexDup.typeToStringLiteralList.get(t1Type));
		assertFalse(lexDup.stringLiteralToTypeMap.containsKey("'same'"));

		// SemanticPipeline L250: LexerGrammar with no RULES node -> litAliases == null
		Tool emptyTool = new Tool();
		emptyTool.addListener(new CapturingListener());
		GrammarRootAST noRulesRoot = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		noRulesRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "NoRulesLex")));
		LexerGrammar emptyLex = new LexerGrammar(emptyTool, noRulesRoot);
		new SemanticPipeline(emptyLex).assignLexerTokenTypes(emptyLex, Collections.<GrammarAST>emptyList());

		// 2. BasicSemanticCheckEngine: repeated import prequel (L381), illegal parser rule option, legal lexer caseInsensitive option
		CapturingListener bsL = new CapturingListener();
		Grammar gMultiImp = new Grammar(
			"grammar MultiImp;\n" +
			"import A;\n" +
			"import B;\n" +
			"r options { bogusParRuleOpt = 1; } : 'a' | 'b' ;\n",
			bsL);
		assertNotNull(gMultiImp);
		assertTrue(bsL.hasError(ErrorType.REPEATED_PREQUEL));

		CapturingListener lexOptL = new CapturingListener();
		LexerGrammar lexCiOk = new LexerGrammar(
			"lexer grammar LexCiOk;\n" +
			"A options { caseInsensitive = true; } : 'a' | '\\u{10400}'..'\\u{10427}' ;\n",
			lexOptL);
		assertNotNull(lexCiOk);
		assertTrue(lexOptL.errors.isEmpty());

		// 3. SymbolChecks: local colliding with arg (L339), baseContext missing in both map and grammar (L303)
		CapturingListener symL = new CapturingListener();
		Grammar gSym = new Grammar(
			"grammar SymRem;\n" +
			"r[int x] locals [int x] : 'a' ;\n",
			symL);
		assertFalse("Expected attribute conflict error", symL.errors.isEmpty());

		SymbolCollectorData scd = new SymbolCollectorData(gSym);
		SymbolChecks sc = new SymbolChecks(gSym, scd);
		Rule r = gSym.getRule("r");
		r.setBaseContext("totallyMissingRule");
		sc.checkForLabelConflicts(Collections.singletonList(r));

		// 4. PredicatePurityAnalyzer:
		//    - L181: DecisionState with < 2 transitions (1 transition -> skipped)
		//    - L197-200: StarLoopEntryState with a LoopEndState target!
		//    - L268: startNum < 0 inside nested block check
		CapturingListener purL = new CapturingListener();
		Grammar gPur = new Grammar("grammar PurRem; r : 'a' ;", purL);
		ATN syn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = new RuleStartState(); rs0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		rs0.stopState = stop0;
		syn.addState(rs0); syn.addState(stop0);

		BasicBlockStartState singleTransDec = new BasicBlockStartState(); singleTransDec.ruleIndex = 0;
		BlockEndState stEnd = new BlockEndState(); stEnd.ruleIndex = 0;
		singleTransDec.endState = stEnd;
		syn.addState(singleTransDec); syn.addState(stEnd);
		syn.defineDecisionState(singleTransDec);
		singleTransDec.addTransition(new EpsilonTransition(stEnd));

		StarLoopEntryState star = new StarLoopEntryState(); star.ruleIndex = 0;
		StarBlockStartState sblk = new StarBlockStartState(); sblk.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 0;
		BasicState afterTok = new BasicState(); afterTok.ruleIndex = 0;
		syn.addState(star); syn.addState(sblk); syn.addState(loopEnd); syn.addState(afterTok);
		syn.defineDecisionState(star);
		star.addTransition(new EpsilonTransition(sblk));
		star.addTransition(new EpsilonTransition(loopEnd));
		sblk.addTransition(new AtomTransition(afterTok, 1));
		afterTok.addTransition(new PredicateTransition(star, 0, 0, false));
		loopEnd.addTransition(new EpsilonTransition(stop0));

		BasicBlockStartState outer = new BasicBlockStartState(); outer.ruleIndex = 0;
		BlockEndState outerEnd = new BlockEndState(); outerEnd.ruleIndex = 0;
		outer.endState = outerEnd;
		BasicBlockStartState unregInner = new BasicBlockStartState(); unregInner.ruleIndex = 0; unregInner.stateNumber = -1;
		BlockEndState unregEnd = new BlockEndState(); unregEnd.ruleIndex = 0;
		unregInner.endState = unregEnd;
		BasicState outerAlt2 = new BasicState(); outerAlt2.ruleIndex = 0;
		syn.addState(outer); syn.addState(outerEnd); syn.addState(unregEnd); syn.addState(outerAlt2);
		syn.defineDecisionState(outer);
		outer.addTransition(new EpsilonTransition(unregInner));
		outer.addTransition(new EpsilonTransition(outerAlt2));
		outerAlt2.addTransition(new AtomTransition(outerEnd, 1));

		syn.ruleToStartState = new RuleStartState[] { rs0 };
		syn.ruleToStopState = new RuleStopState[] { stop0 };
		rs0.addTransition(new EpsilonTransition(star));
		gPur.atn = syn;
		gPur.sempreds.put(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{p}?")), 0);
		gPur.indexToPredMap = null;
		assertTrue(PredicatePurityAnalyzer.check(gPur) >= 1);
	}

	@Test
	public void testAutomataUnicodeAndCharSupportRemainingBranches() throws Exception {
		CapturingListener listener = new CapturingListener();

		// 1. ParserATNFactory:
		//    - L470: single-alt BasicBlockStartState (alts.size() == 1 -> no decision defined)
		//    - L631/L684: trackEpsilonClosureBlocks() == false subclass
		//    - L743: epsilon(a, b, false) when existing EpsilonTransition has outermostPrecedenceReturn() != -1
		Grammar gPf = new Grammar("grammar PfRem; r : ('a')* ('b')+ ;", listener);
		class NoTrackFactory extends ParserATNFactory {
			NoTrackFactory(Grammar g) { super(g); }
			@Override protected boolean trackEpsilonClosureBlocks() { return false; }
			void callEps(ATNState a, ATNState b) { epsilon(a, b, false); }
		}
		NoTrackFactory pfNoTrack = new NoTrackFactory(gPf);
		assertNotNull(pfNoTrack.createATN());
		pfNoTrack.setCurrentRuleName("r");
		pfNoTrack.setCurrentOuterAlt(1);
		ATNState sA = pfNoTrack.newState();
		ATNState sB = pfNoTrack.newState();
		sA.addTransition(new EpsilonTransition(sB, 1)); // outermostPrecedenceReturn() == 1 != -1 -> L743!
		pfNoTrack.callEps(sA, sB);
		assertEquals(2, sA.getNumberOfTransitions());

		ATNFactory.Handle hSingle = pfNoTrack.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		assertNotNull(pfNoTrack.block(new BlockAST(ANTLRParser.BLOCK), null, Collections.singletonList(hSingle)));

		// 2. LexerATNFactory:
		//    - L267/L299: custom command template with formalArguments == null
		//    - L361: set() containing TOKEN_REF inside a lexer grammar
		//    - L583: charset dash edges
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LexRem;\n" +
			"A : [-a-z0-9-] ;\n" +
			"B : [a-c-d] ;\n" +
			"C : [\\p{Nd}-x] ;\n",
			listener);
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);
		lf.codegenTemplates = new STGroupString(
			"LexerZeroCmdCommand() ::= \"z();\"\n");
		assertNotNull(lf.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "zeroCmd"))));
		assertNotNull(lf.lexerCallCommand(
			new GrammarAST(new CommonToken(ANTLRParser.ID, "zeroCmd")),
			new GrammarAST(new CommonToken(ANTLRParser.ID, "arg1"))));
		assertNotNull(lf.set(new GrammarAST(ANTLRParser.SET),
			Collections.<GrammarAST>singletonList(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"))), false));

		// 3. ATNOptimizer L98-99: SetTransition in alt 0 followed by NotSetTransition in alt 1 hits L98-99!
		ATN notOptAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState nrs = new RuleStartState(); nrs.ruleIndex = 0;
		RuleStopState nrstop = new RuleStopState(); nrstop.ruleIndex = 0;
		nrs.stopState = nrstop;
		BasicBlockStartState ndec = new BasicBlockStartState(); ndec.ruleIndex = 0;
		BlockEndState nbend = new BlockEndState(); nbend.ruleIndex = 0;
		ndec.endState = nbend;
		BasicState ns1 = new BasicState(); ns1.ruleIndex = 0;
		BasicState ns2 = new BasicState(); ns2.ruleIndex = 0;
		notOptAtn.addState(nrs); notOptAtn.addState(nrstop);
		notOptAtn.addState(ndec); notOptAtn.addState(nbend);
		notOptAtn.addState(ns1); notOptAtn.addState(ns2);
		notOptAtn.defineDecisionState(ndec);
		notOptAtn.ruleToStartState = new RuleStartState[] { nrs };
		notOptAtn.ruleToStopState = new RuleStopState[] { nrstop };
		ns1.addTransition(new SetTransition(nbend, IntervalSet.of('a', 'b')));
		ns2.addTransition(new NotSetTransition(nbend, IntervalSet.of('a', 'c')));
		ndec.addTransition(new EpsilonTransition(ns1));
		ndec.addTransition(new EpsilonTransition(ns2));
		nrs.addTransition(new EpsilonTransition(ndec));
		nbend.addTransition(new EpsilonTransition(nrstop));
		ATNOptimizer.optimize(lg, notOptAtn);
		assertEquals(2, ndec.getNumberOfTransitions());

		// 4. UnicodeData remaining branches (L75, L88-89, L158, L168, L188)
		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints("NonExistentPropertyXYZ"));
		assertNotNull(UnicodeData.getPropertyCodePoints("Emoji"));
		assertNotNull(UnicodeData.getPropertyCodePoints("Script=Greek"));
		assertNotNull(UnicodeData.getPropertyCodePoints("InBasic_Latin"));

		// 5. CharSupport remaining branches (L95, L120)
		assertEquals(-1, CharSupport.getCharValueFromGrammarCharLiteral(null));
		assertEquals(-1, CharSupport.getCharValueFromGrammarCharLiteral("x"));
		assertEquals("'\\''", CharSupport.getANTLRCharLiteralForChar('\''));
		assertNotNull(CharSupport.getANTLRCharLiteralForChar(-1));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\q'"));
	}
}
