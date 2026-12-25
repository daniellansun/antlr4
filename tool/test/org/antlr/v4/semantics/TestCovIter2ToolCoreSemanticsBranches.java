/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LabelElementPair;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and edge-case coverage tests for {@link BasicSemanticCheckEngine},
 * {@link SymbolChecks}, {@link PredicatePurityAnalyzer}, and
 * {@link SemanticPipeline}.
 */
public class TestCovIter2ToolCoreSemanticsBranches {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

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

		boolean hasWarning(ErrorType t) {
			for (ANTLRMessage m : warnings) if (m.getErrorType() == t) return true;
			return false;
		}
	}

	@Test
	public void testBasicSemanticCheckEngineBaseContextsOptionsAndImports() throws Exception {
		// 1. BaseContext edge paths:
		//    - L256: rule with setBaseContext("noSuchRule") WITHOUT optionAST on r.ast
		//    - L304: getRuleAltCount when rule.ast == null and when rule.ast has no BLOCK
		//    - L326: finishRule when altLabel is not yet in altLabelToRuleName
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);
		GrammarRootAST root = tool.parseGrammarFromString(
			"grammar BaseCtxEdge;\n" +
			"r1 : 'a' #lblA | 'b' #lblB ;\n" +
			"r2 : 'c' ;\n");
		Grammar g = new Grammar(tool, root);
		RuleCollectorData rcd = new RuleCollectorData(g);
		rcd.processGrammar(root);

		Rule r1 = rcd.rules.get("r1");
		Rule r2 = rcd.rules.get("r2");
		r2.setBaseContext("missingBase"); // no optionAST -> hits L256!

		RuleAST noBlkAst = new RuleAST(ANTLRParser.RULE);
		noBlkAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "rNoBlk")));
		Rule noBlkRule = new Rule(g, "rNoBlk", noBlkAst, 1);
		noBlkRule.setBaseContext("r1");
		rcd.rules.put("rNoBlk", noBlkRule);

		BasicSemanticCheckEngine engine = new BasicSemanticCheckEngine(g, rcd);
		engine.finishGrammar(root, (GrammarAST) root.getChild(0));
		assertTrue(listener.hasError(ErrorType.BASE_CONTEXT_MUST_BE_RULE_NAME));

		// Call finishRule directly on r1 when altLabelToRuleName is empty -> hits L326!
		engine.finishRule(r1.ast, (GrammarAST) r1.ast.getChild(0),
			(GrammarAST) r1.ast.getFirstChildWithType(ANTLRParser.BLOCK));

		// 2. checkElementOptions edge branches: checkAssocElementOption=false, invalid sempred & ruleref options,
		//    and caseInsensitive non-boolean / null value
		CapturingListener optListener = new CapturingListener();
		Grammar gOpts = new Grammar(
			"grammar ElemOptEdge;\n" +
			"options { caseInsensitive = bogusVal; }\n" +
			"r : { true }?<bogusPredOpt=1> sub<bogusRuleOpt=1> ;\n" +
			"sub : 'a' ;\n",
			optListener);
		assertNotNull(gOpts);
		assertTrue(optListener.hasWarning(ErrorType.ILLEGAL_OPTION));
		assertTrue(optListener.hasWarning(ErrorType.ILLEGAL_OPTION_VALUE)
			|| optListener.hasError(ErrorType.ILLEGAL_OPTION_VALUE));

		// 3. Invalid delegate imports: parser importing lexer, lexer importing parser, and G importing GParser
		File dir = tmp.getRoot();
		Files.write(new File(dir, "ImpLex.g4").toPath(), "lexer grammar ImpLex; A : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(new File(dir, "ImpPar.g4").toPath(), "parser grammar ImpPar; p : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(new File(dir, "SelfNameParser.g4").toPath(), "parser grammar SelfNameParser; p : 'a' ;".getBytes(StandardCharsets.UTF_8));
		File pImpL = new File(dir, "ParImpLex.g4");
		Files.write(pImpL.toPath(), "parser grammar ParImpLex; import ImpLex; r : A ;".getBytes(StandardCharsets.UTF_8));
		File lImpP = new File(dir, "LexImpPar.g4");
		Files.write(lImpP.toPath(), "lexer grammar LexImpPar; import ImpPar; A : 'a' ;".getBytes(StandardCharsets.UTF_8));
		File selfImp = new File(dir, "SelfName.g4");
		Files.write(selfImp.toPath(), "grammar SelfName; import SelfNameParser; r : p ;".getBytes(StandardCharsets.UTF_8));

		CapturingListener impListener = new CapturingListener();
		Tool impTool = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		impTool.addListener(impListener);
		Grammar gPI = impTool.loadGrammar(pImpL.getAbsolutePath());
		impTool.process(gPI, false);
		Grammar gLI = impTool.loadGrammar(lImpP.getAbsolutePath());
		impTool.process(gLI, false);
		Grammar gSI = impTool.loadGrammar(selfImp.getAbsolutePath());
		impTool.process(gSI, false);
		assertTrue(impListener.hasError(ErrorType.INVALID_IMPORT));
	}

	@Test
	public void testSymbolChecksRemainingLinesAndBranches() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar SymBr;\n" +
			"start : a=sub | sub[1] | needArg ;\n" +
			"sub options { baseContext = baseR; } : ID #myAlt ;\n" +
			"baseR : ID #baseAlt ;\n" +
			"needArg[int k] : ID ;\n" +
			"ID : [a-z]+ ;\n",
			listener);
		assertTrue(listener.hasError(ErrorType.RULE_HAS_NO_ARGS));
		assertTrue(listener.hasError(ErrorType.MISSING_RULE_ARGS));

		// L151 & L198: LabelElementPair with null label & empty altLabel name in checkForLabelConflicts
		// L304: baseContext resolved via g.getRule when baseRule is NOT in the passed rules collection
		SymbolCollectorData scd = new SymbolCollectorData(g);
		SymbolChecks checks = new SymbolChecks(g, scd);

		Rule sub = g.getRule("sub");
		LabelElementPair nullLblPair = new LabelElementPair(
			g, null, new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")), ANTLRParser.ASSIGN);
		sub.alt[1].labelDefs.map("nullLbl", nullLblPair);
		AltAST emptyAltLabelAst = new AltAST(ANTLRParser.ALT);
		emptyAltLabelAst.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, ""));
		LabelElementPair emptyAltPair = new LabelElementPair(
			g, emptyAltLabelAst, new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")), ANTLRParser.ASSIGN);
		sub.alt[1].labelDefs.map("emptyAlt", emptyAltPair);

		checks.checkForLabelConflicts(Collections.singletonList(sub));

		// L359: attribute without token falls back to rule ID token in checkForAttributeConflicts
		Attribute noTokAttr = new Attribute("dupAttr");
		noTokAttr.token = null;
		sub.args = new AttributeDict();
		sub.args.add(noTokAttr);
		sub.retvals = new AttributeDict();
		sub.retvals.add(new Attribute("dupAttr"));
		checks.checkForAttributeConflicts(sub);

		checks.checkForQualifiedRuleIssues(g, Collections.<GrammarAST>emptyList());
		assertNotNull(g.rules);
	}

	@Test
	public void testPredicatePurityAnalyzerAndSemanticPipelineBranches() throws Exception {
		// 1. PredicatePurityAnalyzer:
		//    - L265: nested block where start == targetEnd (bypass epsilon edge directly to block end)
		//    - L162: null state & out-of-range ruleIndex in atn.states
		//    - L181/187: null DecisionState and DecisionState whose ruleIndex has no Rule in g ("rule_N")
		//    - L197: StarLoopEntryState and PlusLoopbackState with predicate after token
		//    - L224: atn.ruleToStartState == null
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar("grammar PurBr; r : 'a' ;", listener);
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = new RuleStartState(); rs0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		rs0.stopState = stop0;
		synAtn.addState(rs0);
		synAtn.addState(stop0);
		synAtn.addState(null); // null state in atn.states -> L162
		BasicState negRuleState = new BasicState(); negRuleState.ruleIndex = -1;
		BasicState oobRuleState = new BasicState(); oobRuleState.ruleIndex = 99;
		synAtn.addState(negRuleState);
		synAtn.addState(oobRuleState);

		// Decision 0: BasicBlockStartState with a nested BasicBlockStartState whose transition(0) goes directly to its own endState (L265!)
		BasicBlockStartState outerDec = new BasicBlockStartState(); outerDec.ruleIndex = 0;
		BlockEndState outerEnd = new BlockEndState(); outerEnd.ruleIndex = 0;
		outerDec.endState = outerEnd;
		BasicBlockStartState innerOpt = new BasicBlockStartState(); innerOpt.ruleIndex = 0;
		BlockEndState innerEnd = new BlockEndState(); innerEnd.ruleIndex = 0;
		innerOpt.endState = innerEnd;
		BasicState afterTok = new BasicState(); afterTok.ruleIndex = 0;
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 0;
		synAtn.addState(outerDec); synAtn.addState(outerEnd);
		synAtn.addState(innerOpt); synAtn.addState(innerEnd);
		synAtn.addState(afterTok); synAtn.addState(alt2);
		synAtn.defineDecisionState(outerDec);
		outerDec.addTransition(new EpsilonTransition(innerOpt));
		outerDec.addTransition(new EpsilonTransition(alt2));
		innerOpt.addTransition(new EpsilonTransition(innerEnd));
		innerEnd.addTransition(new AtomTransition(afterTok, 1));
		afterTok.addTransition(new PredicateTransition(outerEnd, 0, 0, false));
		alt2.addTransition(new AtomTransition(outerEnd, 2));

		// Decision 1: StarLoopEntryState with ruleIndex = 1 (valid in ruleToStartState[2], no Rule in g -> fallback "rule_1" on L187!)
		RuleStartState rs1 = new RuleStartState(); rs1.ruleIndex = 1;
		RuleStopState stop1 = new RuleStopState(); stop1.ruleIndex = 1;
		rs1.stopState = stop1;
		synAtn.addState(rs1); synAtn.addState(stop1);
		StarLoopEntryState star = new StarLoopEntryState(); star.ruleIndex = 1;
		StarBlockStartState sblk = new StarBlockStartState(); sblk.ruleIndex = 1;
		BasicState sAfter = new BasicState(); sAfter.ruleIndex = 1;
		synAtn.addState(star); synAtn.addState(sblk); synAtn.addState(sAfter);
		synAtn.defineDecisionState(star);
		star.addTransition(new EpsilonTransition(sblk));
		star.addTransition(new EpsilonTransition(stop1));
		sblk.addTransition(new AtomTransition(sAfter, 1));
		sAfter.addTransition(new PredicateTransition(star, 1, 0, false));

		// Decision 2: PlusLoopbackState with predicate after token
		PlusLoopbackState plus = new PlusLoopbackState(); plus.ruleIndex = 0;
		PlusBlockStartState pblk = new PlusBlockStartState(); pblk.ruleIndex = 0;
		BasicState pAfter = new BasicState(); pAfter.ruleIndex = 0;
		synAtn.addState(plus); synAtn.addState(pblk); synAtn.addState(pAfter);
		synAtn.defineDecisionState(plus);
		plus.addTransition(new EpsilonTransition(pblk));
		plus.addTransition(new EpsilonTransition(stop0));
		pblk.addTransition(new AtomTransition(pAfter, 1));
		pAfter.addTransition(new PredicateTransition(plus, 0, 0, false));

		// Null entry in decisionToState -> L181
		synAtn.decisionToState.add(null);

		synAtn.ruleToStartState = new RuleStartState[] { rs0, rs1 };
		synAtn.ruleToStopState = new RuleStopState[] { stop0, stop1 };
		rs0.addTransition(new EpsilonTransition(outerDec));
		outerEnd.addTransition(new EpsilonTransition(stop0));
		g.indexToRule.add(null);
		g.atn = synAtn;
		g.sempreds.put(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{p}?")), 0);
		g.indexToPredMap = null;
		int purityWarnings = PredicatePurityAnalyzer.check(g);
		assertTrue("Expected >= 2 purity warnings, got " + purityWarnings, purityWarnings >= 2);
		assertTrue(listener.hasWarning(ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION));

		// ruleToStartState == null branch (L224)
		ATN noRulesAtn = new ATN(ATNType.PARSER, 1);
		noRulesAtn.ruleToStartState = null;
		g.atn = noRulesAtn;
		PredicatePurityAnalyzer.check(g);

		// 2. SemanticPipeline L266-267: conflicting duplicate literal in lexer grammar clears typeToStringLiteralList slot
		//    when typeToStringLiteralList already holds the conflicting literal at the mapped token type.
		CapturingListener semListener = new CapturingListener();
		LexerGrammar lexDup = new LexerGrammar(
			"lexer grammar SemPipeDup;\n" +
			"tokens { lowerTok, UPPER_TOK }\n" +
			"T1 : 'same' ;\n" +
			"T2 : 'same' ;\n" +
			"T3 : 'x' -> skip ;\n",
			semListener);
		assertFalse(lexDup.stringLiteralToTypeMap.containsKey("'same'"));
		// Explicitly test assignLexerTokenTypes on a clean LexerGrammar whose defineTokenAlias populates typeToStringLiteralList
		LexerGrammar lexClean = new LexerGrammar("lexer grammar SemPipeClean; T1 : 'dup' ; T2 : 'dup' ;", semListener);
		lexClean.typeToStringLiteralList.clear();
		lexClean.typeToStringLiteralList.add(null);
		lexClean.stringLiteralToTypeMap.clear();
		new SemanticPipeline(lexClean).assignLexerTokenTypes(lexClean, Collections.<GrammarAST>emptyList());
		assertFalse(lexClean.stringLiteralToTypeMap.containsKey("'dup'"));

		// 3. Additional BasicSemanticCheckEngine branches:
		//    - L124/126: empty MODE node (0 children) & null mode name
		//    - L160/162: discoverLexerRule with modifiers == null and non-FRAGMENT modifier
		//    - L237/241/273/290: transitive baseContext + RULE_WITH_TOO_FEW_ALT_LABELS_GROUP
		//    - L378/384: multiple options {} and multiple tokens {}
		//    - L411: parser rule inside lexer grammar
		//    - L450/495/505/514/547/568: single-alt subrule options, illegal lexer block/rule/grammar options, checkAssocElementOption=false
		CapturingListener bsListener = new CapturingListener();
		Grammar gTransBase = new Grammar(
			"grammar TransBase;\n" +
			"options { k = 1; }\n" +
			"options { bogusGramOpt = 1; }\n" +
			"tokens { A }\n" +
			"tokens { B }\n" +
			"r1 options { baseContext = r2; } : 'a' #l1 ;\n" +
			"r2 options { baseContext = r3; } : 'b' ;\n" +
			"r3 : 'c' ;\n" +
			"r4 options { baseContext = r3; } : 'd' #l4 ;\n" +
			"r5 : (options { k = 1; } : 'e') ;\n",
			bsListener);
		assertNotNull(gTransBase);
		assertTrue(bsListener.hasError(ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE));
		assertTrue(bsListener.hasError(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP));
		assertTrue(bsListener.hasError(ErrorType.REPEATED_PREQUEL));

		CapturingListener lexBsListener = new CapturingListener();
		LexerGrammar lexBs = new LexerGrammar(
			"lexer grammar LexBsBr;\n" +
			"lowerParserRule : 'a' ;\n" +
			"A options { bogusLexRuleOpt = 1; } : (options { bogusLexBlkOpt = 1; } : 'a') ;\n",
			lexBsListener);
		assertNotNull(lexBs);
		assertTrue(lexBsListener.hasError(ErrorType.PARSER_RULES_NOT_ALLOWED));

		RuleCollectorData rcdExtra = new RuleCollectorData(gTransBase);
		BasicSemanticCheckEngine engExtra = new BasicSemanticCheckEngine(gTransBase, rcdExtra);
		GrammarAST emptyModeNode = new GrammarAST(ANTLRParser.MODE);
		engExtra.enterMode(emptyModeNode);
		engExtra.exitMode(emptyModeNode);
		GrammarAST nullNameMode = new GrammarAST(ANTLRParser.MODE);
		nullNameMode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, (String) null)));
		engExtra.enterMode(nullNameMode);
		engExtra.exitMode(nullNameMode);
		engExtra.discoverLexerRule(
			new RuleAST(ANTLRParser.RULE),
			new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX")),
			null, null, new BlockAST(ANTLRParser.BLOCK));
		engExtra.discoverLexerRule(
			new RuleAST(ANTLRParser.RULE),
			new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX2")),
			Collections.singletonList(new GrammarAST(new CommonToken(ANTLRParser.PUBLIC, "public"))),
			null, new BlockAST(ANTLRParser.BLOCK));
		engExtra.finishRule(
			new RuleAST(ANTLRParser.RULE) {{ addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX"))); }},
			new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX")),
			new BlockAST(ANTLRParser.BLOCK));
		engExtra.checkAssocElementOption = false;
		AltAST tokParent = new AltAST(ANTLRParser.ALT);
		TerminalAST tokA = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		tokA.g = gTransBase;
		tokParent.addChild(tokA);
		CommonToken assocTok = new CommonToken(new org.antlr.runtime.ANTLRStringStream("assoc"), ANTLRParser.ID, 0, 0, 4);
		engExtra.elementOption(tokA,
			new GrammarAST(assocTok),
			new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		PredAST predOpt = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		predOpt.g = gTransBase;
		CommonToken failTok = new CommonToken(new org.antlr.runtime.ANTLRStringStream("fail"), ANTLRParser.ID, 0, 0, 3);
		engExtra.elementOption(predOpt,
			new GrammarAST(failTok), null);

		// 4. Additional SymbolChecks branches:
		//    - L244: label colliding with rule name
		//    - L253: label conflict inside LeftRecursiveRule
		//    - L299: baseContext == r.name
		//    - L409/445: unreachable lexer tokens with string alts & lexer commands
		//    - L510: call to undefined rule WITH args
		//    - L536: qualified rule ref to missing rule in existing delegate
		CapturingListener symUndefListener = new CapturingListener();
		Grammar gSymUndef = new Grammar(
			"grammar SymBrUndef;\n" +
			"start options { baseContext = start; } : noRule[1] ;\n",
			symUndefListener);
		assertNotNull(gSymUndef);
		assertTrue(symUndefListener.hasError(ErrorType.UNDEFINED_RULE_REF));

		CapturingListener symLrLblListener = new CapturingListener();
		Grammar gSymLrLbl = new Grammar(
			"grammar SymBrLrLbl;\n" +
			"other : 'b' ;\n" +
			"e : a=e '+' e | a=other ;\n",
			symLrLblListener);
		assertNotNull(gSymLrLbl);
		assertTrue("Expected LABEL_TYPE_CONFLICT in " + symLrLblListener.errors,
			symLrLblListener.hasError(ErrorType.LABEL_TYPE_CONFLICT));

		CapturingListener lexUnreachListener = new CapturingListener();
		LexerGrammar lexUnreach = new LexerGrammar(
			"lexer grammar LexUnreach;\n" +
			"A : 'a' ;\n" +
			"B : 'a' ;\n" +
			"C : 'a' -> skip ;\n",
			lexUnreachListener);
		assertNotNull(lexUnreach);
		assertFalse(lexUnreachListener.warnings.isEmpty());

		File dir = tmp.getRoot();
		Files.write(new File(dir, "DelSym.g4").toPath(), "grammar DelSym; existing : 'x' ;".getBytes(StandardCharsets.UTF_8));
		File rootSymFile = new File(dir, "RootSym.g4");
		Files.write(rootSymFile.toPath(), "grammar RootSym; import DelSym; r : DelSym.missingRule ;".getBytes(StandardCharsets.UTF_8));
		CapturingListener qualListener = new CapturingListener();
		Tool qTool = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		qTool.addListener(qualListener);
		Grammar gQual = qTool.loadGrammar(rootSymFile.getAbsolutePath());
		qTool.process(gQual, false);
		assertFalse("Expected nonlocal rule error", qualListener.errors.isEmpty());
	}
}
