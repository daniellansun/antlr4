/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Tests for {@link LegacySemanticFallback}, {@link BasicSemanticChecks} package-private
 * and protected delegators, {@link SymbolCollector}, and {@code DirectRuleIssueChecker}
 * legacy fallback via {@link Tool#checkForRuleIssues}.
 */
public class TestCovIter1ToolCoreLegacySemantics {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testLegacySemanticFallbackAllFourEntryPoints() {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		String grammarText =
			"grammar LegacySem;\n" +
			"options { language = Java; }\n" +
			"tokens { EXTRA }\n" +
			"@header { /* hdr */ }\n" +
			"start : a=ID 'x'<assoc=right> sub | /* eps */ ;\n" +
			"sub : ID ;\n" +
			"ID : [a-z]+ ;\n";

		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);

		RuleCollectorData ruleData = LegacySemanticFallback.collectRules(g, root);
		assertTrue(ruleData.rules.containsKey("start"));
		assertTrue(ruleData.rules.containsKey("sub"));
		assertTrue(ruleData.rules.containsKey("ID"));
		for (Rule r : ruleData.rules.values()) {
			g.defineRule(r);
		}

		LegacySemanticFallback.checkBasicSemantics(g, ruleData);

		SymbolCollectorData symData = LegacySemanticFallback.collectSymbols(g, root);
		assertFalse(symData.rulerefs.isEmpty());
		assertFalse(symData.terminals.isEmpty());
		assertTrue(symData.strings.contains("'x'"));
		assertFalse(symData.tokensDefs.isEmpty());
		assertFalse(symData.namedActions.isEmpty());

		RuleAST startAst = g.getRule("start").ast;
		LegacySemanticFallback.checkTransformedRule(g, startAst);
	}

	@Test
	public void testBasicSemanticChecksPackagePrivateAndProtectedDelegators() {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		String grammarText =
			"grammar BscDeleg;\n" +
			"r : ID 'a' ;\n" +
			"ID : 'a' ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		RuleCollector rc = new RuleCollector(g);
		rc.process(root);
		for (Rule r : rc.rules.values()) {
			g.defineRule(r);
		}

		BasicSemanticChecks checks = new BasicSemanticChecks(g, rc);
		assertSame(tool.errMgr, checks.getErrorManager());
		assertTrue(checks.legalGrammarOption("language"));
		assertFalse(checks.legalGrammarOption("notAnOption"));

		checks.checkGrammarName(((GrammarAST) root.getChild(0)).getToken());
		checks.checkNumRules((GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES));
		checks.checkNumPrequels(
			Collections.<GrammarAST>emptyList(),
			Collections.<GrammarAST>emptyList(),
			Collections.<GrammarAST>emptyList());
		checks.checkInvalidRuleDef(((GrammarAST) g.getRule("r").ast.getChild(0)).getToken());
		checks.currentRuleName = "ID";
		checks.checkInvalidRuleRef(((GrammarAST) g.getRule("r").ast.getChild(0)).getToken());
		checks.checkTokenDefinition(((GrammarAST) g.getRule("ID").ast.getChild(0)).getToken());
		g.importedGrammars = Collections.<Grammar>emptyList();
		checks.checkImport(((GrammarAST) root.getChild(0)).getToken());

		org.antlr.runtime.CharStream cs = ((GrammarAST) root.getChild(0)).getToken().getInputStream();
		CommonToken keyTok = new CommonToken(cs, ANTLRParser.ID, 0, 0, 4);
		keyTok.setText("assoc");
		CommonToken valTok = new CommonToken(cs, ANTLRParser.ID, 0, 0, 4);
		valTok.setText("right");
		RuleRefAST rr = new RuleRefAST(new CommonToken(cs, ANTLRParser.RULE_REF, 0, 0, 0));
		rr.token.setText("r");
		TerminalAST term = new TerminalAST(new CommonToken(cs, ANTLRParser.TOKEN_REF, 0, 0, 1));
		term.token.setText("ID");
		GrammarAST optKey = new GrammarAST(keyTok);
		GrammarAST optVal = new GrammarAST(valTok);
		checks.checkOptions(root, optKey.token, optVal);
		checks.checkElementOptions(term, optKey, optVal);
		checks.checkRuleRefOptions(rr, optKey, optVal);
		checks.checkTokenOptions(term, optKey, optVal);

		GrammarAST blockNode = (GrammarAST) g.getRule("r").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		checks.checkElementIsOuterMostInSingleAlt((GrammarAST) blockNode.getChild(0).getChild(0));
		BlockAST optParent = new BlockAST(ANTLRParser.BLOCK);
		optParent.addChild(optKey);
		checks.blockOption(optKey, optVal);
		checks.importGrammar(null, new GrammarAST(new CommonToken(cs, ANTLRParser.ID, 0, 0, 4)));
		assertFalse(listener.errors.isEmpty() && listener.warnings.isEmpty());
	}

	@Test
	public void testDirectRuleIssueCheckerLegacyFallbackOnParserAndLexer() throws Exception {
		java.io.PrintStream origErr = System.err;
		java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
		try {
			System.setErr(new java.io.PrintStream(errBuf, true, "UTF-8"));
			// Combined grammar with trailing bogus node forces DirectGrammarAstWalker to throw
			// UnsupportedAstShape, exercising DirectRuleIssueChecker.LegacyFallback on valid ref,
			// EOF, undefined rule ref, and parser-rule ref inside a lexer rule.
			CapturingListener listener1 = new CapturingListener();
			Tool tool1 = new Tool();
			tool1.addListener(listener1);
			GrammarRootAST combinedAst = tool1.parseGrammarFromString(
				"grammar RuleIssueComb;\n" +
				"start : ok missingRule EOF ;\n" +
				"ok : ID ;\n" +
				"ID : ok ;\n");
			combinedAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "777")));
			Grammar g1 = new Grammar(tool1, combinedAst);
			boolean hasIssues1 = tool1.checkForRuleIssues(g1);
			assertTrue(hasIssues1);
			boolean sawUndef = false;
			boolean sawParserInLexer = false;
			for (ANTLRMessage m : listener1.errors) {
				if (m.getErrorType() == ErrorType.UNDEFINED_RULE_REF) sawUndef = true;
				if (m.getErrorType() == ErrorType.PARSER_RULE_REF_IN_LEXER_RULE) sawParserInLexer = true;
			}
			assertTrue("Expected UNDEFINED_RULE_REF", sawUndef);
			assertTrue("Expected PARSER_RULE_REF_IN_LEXER_RULE", sawParserInLexer);

			// Lexer grammar with trailing bogus node exercises g.isLexer() == true and EOF skip in LegacyFallback
			CapturingListener listener2 = new CapturingListener();
			Tool tool2 = new Tool();
			tool2.addListener(listener2);
			GrammarRootAST lexAst = tool2.parseGrammarFromString(
				"lexer grammar RuleIssueLex;\n" +
				"A : EOF | B | MISSING_FRAG ;\n" +
				"fragment B : 'b' ;\n");
			lexAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "888")));
			LexerGrammar g2 = new LexerGrammar(tool2, lexAst);
			boolean hasIssues2 = tool2.checkForRuleIssues(g2);
			assertTrue(hasIssues2);
			boolean sawUndefLex = false;
			for (ANTLRMessage m : listener2.errors) {
				if (m.getErrorType() == ErrorType.UNDEFINED_RULE_REF) sawUndefLex = true;
			}
			assertTrue("Expected UNDEFINED_RULE_REF in lexer fallback", sawUndefLex);
		}
		finally {
			System.setErr(origErr);
		}
	}
}
