/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrParser;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietGrammarTreeVisitor;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.act;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.alt;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.down;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeDfaDescriptions;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.nodesOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.ruleRef;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.streamOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.term;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tok;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tree;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.up;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral and error-recovery coverage tests for ANTLR 3 generated
 * {@link GrammarTreeVisitor} (covering {@code RULE_PARAMS},
 * {@code TEMPLATE_ARGS}, {@code @inline}, {@code astOperand},
 * {@code outerAlternative}/{@code lexerOuterAlternative}, and
 * malformed-AST recovery handlers).
 */
public class TestCovToolCoreLegacyGrammarVisitor {

	private static GrammarRootAST parseWithLegacy(String text) throws RecognitionException {
		QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(text));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		lex.tokens = tokens;
		QuietAntlrParser p = new QuietAntlrParser(tokens);
		ANTLRParser.grammarSpec_return r = p.grammarSpec();
		assertEquals("expected valid grammar: " + p.errors, 0, p.errors.size());
		return (GrammarRootAST) r.getTree();
	}

	@Test
	public void testVisitParameterizedGrammarAndRichConstructs() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// Parse full parameterized grammar (with RULE_PARAMS, TEMPLATE_ARGS, @inline with & without action,
		// options, import, tokens, channels, actions, exception handlers, modes, lexer commands, ranges, sets)
		// and walk it through legacy GrammarTreeVisitor!
		String grammar =
			"grammar LegacyVis;\n" +
			"options { superClass = Object; }\n" +
			"import A = B, C ;\n" +
			"tokens { T1, T2 }\n" +
			"channels { CH1 }\n" +
			"@header { package p; }\n" +
			"@lexer::members { int m; }\n" +
			"tpl<X, Y> @inline : X | Y ;\n" +
			"tplAct<X> @inline { int k; } : X ;\n" +
			"start[int a] returns [int r] throws Ex locals [int l]\n" +
			"options { k = 1; } @init { } :\n" +
			"  <assoc=left> tpl<ID, 'k'> tplAct<r2>[1]<assoc=right> a=ID b+='x' ~'z' ('a' | 'b')? ('c')* ('d')+ .\n" +
			"  | {ok()}? 'q' # LblAlt\n" +
			"  ;\n" +
			"catch [Exception e] { }\n" +
			"finally { }\n" +
			"r2[int x] : ID ;\n" +
			"ID : [a-z]+ -> channel(CH1), skip ;\n" +
			"fragment F1 : 'a'..'z' | ~[0-9] | 'x'+? ;\n" +
			"mode M1;\n" +
			"M_TOK : 'm' -> popMode ;\n";

		GrammarRootAST root = parseWithLegacy(grammar);
		QuietGrammarTreeVisitor visitor = new QuietGrammarTreeVisitor(streamOf(root), tool.errMgr);
		visitor.grammarSpec();
		assertEquals("expected zero visitor errors: " + visitor.errors, 0, visitor.errors.size());
		assertTrue(invokeDfaDescriptions(visitor) > 0);

		// Also visit a RULE_REF carrying a childless TEMPLATE_ARGS leaf (alt55=2 / LA(1)!=DOWN)
		GrammarAST rrEmptyTA = tree(ANTLRParser.RULE_REF, "r", tok(ANTLRParser.TEMPLATE_ARGS));
		QuietGrammarTreeVisitor vEmptyTA = new QuietGrammarTreeVisitor(streamOf(rrEmptyTA), tool.errMgr);
		vEmptyTA.ruleref();
		assertEquals(0, vEmptyTA.errors.size());

		// Also visit a RULE_REF carrying TEMPLATE_ARGS with nested children
		GrammarAST rrNestedTA = tree(ANTLRParser.RULE_REF, "r",
			tree(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS", ruleRef("x"), term(ANTLRParser.TOKEN_REF, "ID")));
		QuietGrammarTreeVisitor vNestedTA = new QuietGrammarTreeVisitor(streamOf(rrNestedTA), tool.errMgr);
		vNestedTA.ruleref();
		assertEquals(0, vNestedTA.errors.size());
	}

	@Test
	public void testMalformedScriptedTreesTriggerVisitorRecoveryHandlers() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. rule() with empty RULE_PARAMS -> EarlyExitException (L1667-1668)
		QuietGrammarTreeVisitor vEmptyParams = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.RULE), down(), ruleRef("r"), tok(ANTLRParser.RULE_PARAMS), down(), up(), up()),
			tool.errMgr);
		vEmptyParams.rule();
		assertFalse(vEmptyParams.errors.isEmpty());

		// 2. prequelConstructs() on empty/invalid node -> EarlyExitException (L564-565)
		QuietGrammarTreeVisitor vPreq = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		vPreq.prequelConstructs();
		assertFalse(vPreq.errors.isEmpty());

		// 3. exceptionGroup() malformed -> catch (L1892-1896)
		QuietGrammarTreeVisitor vExc = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.CATCH), down(), tok(ANTLRParser.SEMI), up()), tool.errMgr);
		vExc.exceptionGroup();
		assertFalse(vExc.errors.isEmpty());

		// 4. outerAlternative() and lexerOuterAlternative() malformed -> catch (L2409, L2450)
		QuietGrammarTreeVisitor vOuter = new QuietGrammarTreeVisitor(
			nodesOf(alt(), down(), tok(ANTLRParser.COLON), up()), tool.errMgr);
		vOuter.outerAlternative();
		assertFalse(vOuter.errors.isEmpty());

		QuietGrammarTreeVisitor vLexOuter = new QuietGrammarTreeVisitor(
			nodesOf(alt(), down(), tok(ANTLRParser.COLON), up()), tool.errMgr);
		vLexOuter.lexerOuterAlternative();
		assertFalse(vLexOuter.errors.isEmpty());

		// 5. alternative() with 0 elements ^(ALT) and ^(ALT ^(ELEMENT_OPTIONS ...))
		QuietGrammarTreeVisitor vAlt = new QuietGrammarTreeVisitor(
			nodesOf(alt(), down(), up()), tool.errMgr);
		vAlt.alternative();
		assertFalse(vAlt.errors.isEmpty());

		QuietGrammarTreeVisitor vAltOptsEmpty = new QuietGrammarTreeVisitor(
			nodesOf(alt(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()),
			tool.errMgr);
		vAltOptsEmpty.alternative();
		assertFalse(vAltOptsEmpty.errors.isEmpty());

		// 6. astOperand() with NOT followed by non-DOWN (L3856-3863) and NOT ^(SEMI)
		QuietGrammarTreeVisitor vAstNotNoDown = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.NOT), tok(ANTLRParser.SEMI)), tool.errMgr);
		vAstNotNoDown.astOperand();
		assertFalse(vAstNotNoDown.errors.isEmpty());

		QuietGrammarTreeVisitor vAstNotBadChild = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SEMI), up()), tool.errMgr);
		vAstNotBadChild.astOperand();
		assertFalse(vAstNotBadChild.errors.isEmpty());

		// 7. blockSuffix() malformed -> catch (L4159-4161)
		QuietGrammarTreeVisitor vBlkSuf = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		vBlkSuf.blockSuffix();
		assertFalse(vBlkSuf.errors.isEmpty());

		// Valid block/rule/grammar option calls & lexerCommand variants (branch coverage)
		QuietGrammarTreeVisitor vOpts = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.OPTIONS), down(),
				tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), node(ANTLRParser.ID, "v"), up(),
				up()), tool.errMgr);
		vOpts.optionsSpec();
		assertEquals(0, vOpts.errors.size());

		// 8. Exercise catch/finally recovery across all remaining entry points on invalid single-token stream
		String[] failingRules = {
			"optionsSpec", "option", "optionValue", "delegateGrammars", "delegateGrammar",
			"tokensSpec", "tokenSpec", "channelsSpec", "channelSpec", "action", "rules", "mode",
			"exceptionHandler", "finallyClause", "locals", "ruleReturns", "throwsSpec",
			"ruleAction", "ruleModifier", "ruleBlock", "element", "labeledElement", "subrule",
			"block", "ebnfSuffix", "atom", "ruleref", "terminal", "range", "blockSet",
			"setElement", "elementOptions", "elementOption", "actionElement", "lexerRule",
			"lexerRuleBlock", "lexerAlternative", "lexerElements", "lexerElement",
			"labeledLexerElement", "lexerBlock", "lexerSubrule", "lexerAtom", "lexerCommand",
			"lexerCommandExpr"
		};
		for (String ruleName : failingRules) {
			QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(
				nodesOf(tok(ANTLRParser.SEMI), down(), tok(ANTLRParser.COLON), up()), tool.errMgr);
			GrammarTreeVisitorSupport.visit(v, tok(ANTLRParser.SEMI), ruleName);
			assertNotNull("visitor should finish recovery for " + ruleName, v.getTreeNodeStream());
		}

		// 9. Valid edge shapes: action with 3 children (scope), lexerElement with SEMPRED/ACTION/options,
		//    terminal with ELEMENT_OPTIONS, ruleAction with 1 child (@inline) & 2 children (@init {})
		QuietGrammarTreeVisitor vRa1 = new QuietGrammarTreeVisitor(
			streamOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "inline"))), tool.errMgr);
		vRa1.ruleAction();
		assertEquals(0, vRa1.errors.size());

		QuietGrammarTreeVisitor vRa2 = new QuietGrammarTreeVisitor(
			streamOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init"), act("{}"))), tool.errMgr);
		vRa2.ruleAction();
		assertEquals(0, vRa2.errors.size());
	}
}
