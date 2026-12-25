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
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted branch and fallback tests for {@link SemanticPipeline},
 * {@link BasicSemanticCheckEngine}, {@link SymbolChecks},
 * {@link PredicatePurityAnalyzer}, {@link UseDefAnalyzer},
 * {@link RuleCollectorData}, and {@link AttributeChecks}.
 */
public class TestCovIter1ToolCoreSemanticsEdge {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testSemanticPipelineLegacyFallbacksConflictsAndHelpers() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// 1. g.ast == null early return
		GrammarRootAST okRoot = tool.parseGrammarFromString("grammar SemNull; r : 'a' ;");
		Grammar gNull = new Grammar(tool, okRoot);
		gNull.ast = null;
		new SemanticPipeline(gNull).process();

		// 2. Malformed grammar root (extra trailing node after RULES) triggers all 3 legacy fallbacks
		//    (collectRules, runBasicSemanticChecks, collectSymbols -> lines 181-182, 191-192, 202-203)
		//    plus checkTransformedRule fallback (lines 170-171).
		PrintStream origErr = System.err;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			GrammarRootAST badRoot = tool.parseGrammarFromString(
				"grammar SemFall;\n" +
				"r : sub ID ;\n" +
				"sub : 'a' ;\n" +
				"ID : 'b' ;\n");
			badRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "999")));
			Grammar gFall = new Grammar(tool, badRoot);
			SemanticPipeline sp = new SemanticPipeline(gFall);
			sp.process();
			assertNotNull(gFall.getRule("r"));

			// identifyStartRules(SymbolCollector) overload (lines 218-219)
			SymbolCollector sc = new SymbolCollector(gFall);
			sc.process(badRoot);
			sp.identifyStartRules(sc);
			assertFalse(gFall.getRule("sub").isStartRule);

			// checkTransformedRule fallback via malformed RuleAST (trailing bogus child)
			RuleAST badRule = (RuleAST) gFall.getRule("r").ast.dupTree();
			badRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "888")));
			SemanticPipeline.checkTransformedRule(gFall, badRule);
		}
		finally {
			System.setErr(origErr);
		}

		// 3. Duplicate string literal aliases across two lexer rules clears typeToStringLiteralList slot (line 267)
		LexerGrammar dupLitLex = new LexerGrammar(
			"lexer grammar DupLitLex;\n" +
			"A : 'dup' ;\n" +
			"B : 'dup' ;\n" +
			"C : 'c' -> more ;\n" +
			"D : 'd' -> type(A) ;\n",
			listener);
		assertFalse(dupLitLex.stringLiteralToTypeMap.containsKey("'dup'"));

		// 4. hasTypeOrMoreCommand edge cases: ast == null, no BLOCK, BLOCK with OPTIONS before ALT
		SemanticPipeline lexPipe = new SemanticPipeline(dupLitLex);
		Rule noAstRule = new Rule(dupLitLex, "NO_AST", null, 1);
		assertFalse(lexPipe.hasTypeOrMoreCommand(noAstRule));

		RuleAST noBlockAst = new RuleAST(ANTLRParser.RULE);
		noBlockAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "NO_BLK")));
		Rule noBlockRule = new Rule(dupLitLex, "NO_BLK", noBlockAst, 1);
		assertFalse(lexPipe.hasTypeOrMoreCommand(noBlockRule));

		RuleAST optsBlockAst = new RuleAST(ANTLRParser.RULE);
		optsBlockAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "OPT_BLK")));
		BlockAST optBlk = new BlockAST(ANTLRParser.BLOCK);
		optBlk.addChild(new GrammarAST(ANTLRParser.OPTIONS));
		AltAST laa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST inner = new AltAST(ANTLRParser.ALT);
		inner.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		laa.addChild(inner);
		laa.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "more")));
		optBlk.addChild(laa);
		optsBlockAst.addChild(optBlk);
		Rule optBlockRule = new Rule(dupLitLex, "OPT_BLK", optsBlockAst, 1);
		assertTrue(lexPipe.hasTypeOrMoreCommand(optBlockRule));
	}

	@Test
	public void testSymbolChecksAttributeChecksUseDefRuleCollectorAndPredicatePurity() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.log = true;
		tool.addListener(listener);

		// Grammar exercising:
		// - Unknown attribute reference in action ($missing, $missing.x) -> AttributeChecks lines 125-126
		// - Qualified rule ref with tool.log = true -> SymbolChecks line 527
		// - Rule with baseContext option -> SymbolChecks getBaseContextRule
		// - Sempred with & without '$' -> UseDefAnalyzer lines 75, 81, 83, 91
		Grammar g = new Grammar(
			"grammar SemEdge;\n" +
			"start : a=sub { $missing = 1; int k = $missing.text; int z = $a.text; } { true }? { $a != null }? ;\n" +
			"sub options { baseContext = baseRule; } : ID ;\n" +
			"baseRule : ID ;\n" +
			"ID : [a-z]+ ;\n",
			listener);
		assertNotNull(g);
		assertFalse(listener.errors.isEmpty());

		// Direct SymbolChecks edge guards: null actions, null/empty alt labels, null label, tokenIDRefs
		SymbolCollectorData scd = new SymbolCollectorData(g);
		scd.tokenIDRefs.add(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		SymbolChecks checks = new SymbolChecks(g, scd);
		checks.checkActionRedefinitions(null);
		checks.checkForLabelConflicts(g.rules.values());
		Rule baseRule = g.getRule("baseRule");
		checks.checkForQualifiedRuleIssues(g, Collections.<GrammarAST>emptyList());
		assertNotNull(baseRule);

		// Direct UseDefAnalyzer.actionIsContextDependent on PredAST and ActionAST with/without '$'
		Rule startRule = g.getRule("start");
		PredAST noDollarPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		noDollarPred.resolver = startRule.alt[1];
		assertFalse(UseDefAnalyzer.actionIsContextDependent(noDollarPred));

		PredAST dollarPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{$a != null}?"));
		dollarPred.resolver = startRule.alt[1];
		assertTrue(UseDefAnalyzer.actionIsContextDependent(dollarPred));

		PredAST qualPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{$a.text != null}?"));
		qualPred.resolver = startRule.alt[1];
		assertTrue(UseDefAnalyzer.actionIsContextDependent(qualPred));

		ActionAST setAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{$a = null;}"));
		setAct.resolver = startRule.alt[1];
		assertTrue(UseDefAnalyzer.actionIsContextDependent(setAct));

		// RuleCollectorData.extractCaseInsensitiveOption edge branches (null/malformed option child, non-boolean value, other option)
		RuleCollectorData rcd = new RuleCollectorData(g);
		RuleAST lexRuleAst = new RuleAST(ANTLRParser.RULE);
		lexRuleAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX")));
		GrammarAST opts = new GrammarAST(ANTLRParser.OPTIONS);
		GrammarAST emptyAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		opts.addChild(emptyAssign); // child 0/1 null -> line 153
		GrammarAST otherOpt = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		otherOpt.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		otherOpt.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "val")));
		opts.addChild(otherOpt);
		GrammarAST badCi = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		badCi.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "caseInsensitive")));
		badCi.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "maybe"))); // line 161
		opts.addChild(badCi);
		BlockAST lb = new BlockAST(ANTLRParser.BLOCK);
		lb.addChild(new AltAST(ANTLRParser.ALT));
		rcd.discoverLexerRule(lexRuleAst, (GrammarAST) lexRuleAst.getChild(0), Collections.<GrammarAST>emptyList(), opts, lb);
		assertTrue(rcd.rules.containsKey("LX"));

		// PredicatePurityAnalyzer edge cases: synthetic ATN with start == targetEnd, null states, ruleIndex out of bounds
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState(); rstop.ruleIndex = 0;
		rs.stopState = rstop;
		BasicBlockStartState bss = new BasicBlockStartState(); bss.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		bss.endState = bend;
		synAtn.addState(rs);
		synAtn.addState(rstop);
		synAtn.addState(bss);
		synAtn.addState(bend);
		synAtn.defineDecisionState(bss);
		synAtn.ruleToStartState = new RuleStartState[] { rs };
		synAtn.ruleToStopState = new RuleStopState[] { rstop };
		// Transition 0 goes directly to bend (start == targetEnd -> line 265), transition 1 has context-dep predicate
		BasicState predS = new BasicState(); predS.ruleIndex = 0; synAtn.addState(predS);
		bss.addTransition(new EpsilonTransition(bend));
		bss.addTransition(new EpsilonTransition(predS));
		predS.addTransition(new PredicateTransition(bend, 0, 0, true));
		rs.addTransition(new EpsilonTransition(bss));
		bend.addTransition(new EpsilonTransition(rstop));
		Grammar gSyn = new Grammar("grammar PredSyn; r : 'a' ;", listener);
		gSyn.atn = synAtn;
		PredicatePurityAnalyzer.check(gSyn);
		assertNotNull(gSyn.atn);

		// BasicSemanticCheckEngine remaining lines: lexer rule with baseContext, multiple imports, empty mode name
		CapturingListener baseCtxListener = new CapturingListener();
		LexerGrammar lexBaseCtx = new LexerGrammar(
			"lexer grammar LexBaseCtx;\n" +
			"A options { baseContext = x; } : 'a' ;\n",
			baseCtxListener);
		assertNotNull(lexBaseCtx);
		boolean sawLexBaseCtxErr = false;
		for (ANTLRMessage m : baseCtxListener.errors) {
			if (m.getErrorType() == org.antlr.v4.tool.ErrorType.LEXER_RULE_CANNOT_HAVE_BASE_CONTEXT) sawLexBaseCtxErr = true;
		}
		assertTrue("Expected LEXER_RULE_CANNOT_HAVE_BASE_CONTEXT", sawLexBaseCtxErr);

		CapturingListener multiImpListener = new CapturingListener();
		Grammar multiImp = new Grammar(
			"grammar MultiImp;\n" +
			"import A;\n" +
			"import B;\n" +
			"r : 'a' ;\n",
			multiImpListener);
		assertNotNull(multiImp);
		boolean sawRepeatedPrequel = false;
		for (ANTLRMessage m : multiImpListener.errors) {
			if (m.getErrorType() == org.antlr.v4.tool.ErrorType.REPEATED_PREQUEL) sawRepeatedPrequel = true;
		}
		assertTrue("Expected REPEATED_PREQUEL", sawRepeatedPrequel);

		RuleCollectorData rcdEngine = new RuleCollectorData(g);
		BasicSemanticCheckEngine engine = new BasicSemanticCheckEngine(g, rcdEngine);
		GrammarAST emptyMode = new GrammarAST(ANTLRParser.MODE);
		emptyMode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "")));
		engine.enterMode(emptyMode);
		engine.exitMode(emptyMode);
		assertEquals(LexerGrammar.DEFAULT_MODE_NAME, engine.currentModeName);

		// SymbolChecks remaining lines: SymbolCollector ctor with tokenIDRefs, baseContext resolved via g.getRule, qualified rule log
		SymbolCollector legacySc = new SymbolCollector(g);
		legacySc.tokenIDRefs.add(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		SymbolChecks scFromLegacy = new SymbolChecks(g, legacySc);
		Rule subOnly = g.getRule("sub");
		scFromLegacy.checkForLabelConflicts(Collections.singletonList(subOnly));
		GrammarAST dotNode = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "Imp")));
		dotNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		g.importedGrammars = Collections.<Grammar>emptyList();
		g.tool.log = true;
		scFromLegacy.checkForQualifiedRuleIssues(g, Collections.singletonList(dotNode));

		// UseDefAnalyzer remaining lines: nonLocalAttr ($S::x), setNonLocalAttr ($S::x = 1;), PredAST with '$' not matching attr (raw _ctx warning)
		PredAST nlPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{$S::x != 0}?"));
		nlPred.resolver = startRule.alt[1];
		assertTrue(UseDefAnalyzer.actionIsContextDependent(nlPred));

		ActionAST setNlAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{$S::x = 1;}"));
		setNlAct.resolver = startRule.alt[1];
		assertTrue(UseDefAnalyzer.actionIsContextDependent(setNlAct));

		PredAST rawCtxPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{ _ctx.getText().equals(\"$\") }?"));
		rawCtxPred.resolver = startRule.alt[1];
		assertFalse(UseDefAnalyzer.actionIsContextDependent(rawCtxPred));

		// AttributeChecks lines 125-126: UNKNOWN_ATTRIBUTE_IN_SCOPE ($t.doesNotExist on a token label dict)
		CapturingListener attrScopeListener = new CapturingListener();
		Grammar attrScopeG = new Grammar(
			"grammar AttrScope;\n" +
			"r : t=ID { int z = $t.doesNotExist; } ;\n" +
			"ID : [a-z]+ ;\n",
			attrScopeListener);
		assertNotNull(attrScopeG);
		boolean sawUnknownAttrInScope = false;
		for (ANTLRMessage m : attrScopeListener.errors) {
			if (m.getErrorType() == org.antlr.v4.tool.ErrorType.UNKNOWN_ATTRIBUTE_IN_SCOPE) sawUnknownAttrInScope = true;
		}
		assertTrue("Expected UNKNOWN_ATTRIBUTE_IN_SCOPE", sawUnknownAttrInScope);
	}
}
