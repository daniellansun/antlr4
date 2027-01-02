/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrParser;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietGrammarTreeVisitor;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.act;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.alt;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.block;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.down;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.eof;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeDfaDescriptions;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.nodesOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.pred;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.ruleRef;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.set;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.streamOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.term;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tok;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tree;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.up;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

	@Test
	public void testFollowSetEdgeTokensAndRulesTreeShapes() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. rules() edge trees: childless RULES (LA(1)!=DOWN), ^(RULES RULE) (LA11_2!=DOWN), ^(RULES ^(RULE INT)) (LA11_3!=RULE_REF/TOKEN_REF)
		final List<String> ruleEvents = new ArrayList<String>();
		QuietGrammarTreeVisitor vEmptyRules = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.RULES)), tool.errMgr) {
			@Override public void discoverRules(GrammarAST rules) { ruleEvents.add("discover"); }
			@Override public void finishRules(GrammarAST rules) { ruleEvents.add("finish"); }
		};
		vEmptyRules.rules();
		assertTrue(vEmptyRules.errors.isEmpty());
		assertEquals(1, ruleEvents.size());
		assertEquals("discover", ruleEvents.get(0));

		QuietGrammarTreeVisitor vChildlessRule = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.RULES), down(), tok(ANTLRParser.RULE), up()), tool.errMgr);
		vChildlessRule.rules();
		assertFalse(vChildlessRule.errors.isEmpty());

		QuietGrammarTreeVisitor vBadRuleHead = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.RULES), down(), tok(ANTLRParser.RULE), down(), tok(ANTLRParser.INT), up(), up()), tool.errMgr);
		vBadRuleHead.rules();
		assertFalse(vBadRuleHead.errors.isEmpty());

		// 2. rule() RULEMODIFIERS upper bound (> PUBLIC), childless elementOptions(), ruleref TEMPLATE_ARGS non-UP exit
		QuietGrammarTreeVisitor vModHi = new QuietGrammarTreeVisitor(
			nodesOf(new RuleAST(ANTLRParser.RULE), down(), ruleRef("r"),
				tok(ANTLRParser.RULEMODIFIERS), down(), tok(ANTLRParser.WILDCARD), up(), up()), tool.errMgr);
		vModHi.rule();
		assertFalse(vModHi.errors.isEmpty());

		QuietGrammarTreeVisitor vLeafEo = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.ELEMENT_OPTIONS)), tool.errMgr);
		vLeafEo.elementOptions();
		assertTrue(vLeafEo.errors.isEmpty());

		QuietGrammarTreeVisitor vTaEof = new QuietGrammarTreeVisitor(
			nodesOf(ruleRef("r"), down(), tok(ANTLRParser.TEMPLATE_ARGS), down(), eof(), up(), up()), tool.errMgr);
		vTaEof.ruleref();
		assertFalse(vTaEof.errors.isEmpty());

		// 3. alternative() loop40 covering all element-start token types including RANGE & DOT
		TerminalAST aStr = term(ANTLRParser.STRING_LITERAL, "'a'");
		TerminalAST zStr = term(ANTLRParser.STRING_LITERAL, "'z'");
		TerminalAST idTok = term(ANTLRParser.TOKEN_REF, "ID");
		final List<String> altEvents = new ArrayList<String>();
		AltAST allElemsAlt = alt(
			act("{ int a; }"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), idTok.dupNode()),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), idTok.dupNode()),
			tree(ANTLRParser.NOT, "~", set(aStr.dupNode())),
			tree(ANTLRParser.PLUS_ASSIGN, "+=", node(ANTLRParser.ID, "xs"), idTok.dupNode()),
			tree(ANTLRParser.RANGE, "..", aStr.dupNode(), zStr.dupNode()),
			ruleRef("sub"),
			pred("{ true }?"),
			aStr.dupNode(),
			idTok.dupNode(),
			block(alt(aStr.dupNode())),
			tree(ANTLRParser.CLOSURE, "*", block(alt(aStr.dupNode()))),
			tree(ANTLRParser.OPTIONAL, "?", block(alt(aStr.dupNode()))),
			tree(ANTLRParser.POSITIVE_CLOSURE, "+", block(alt(aStr.dupNode()))),
			set(aStr.dupNode()),
			node(ANTLRParser.WILDCARD, "."));
		QuietGrammarTreeVisitor vAllAlt = new QuietGrammarTreeVisitor(streamOf(allElemsAlt), tool.errMgr) {
			@Override public void stringRef(TerminalAST ref) { altEvents.add("s:" + ref.getText()); }
			@Override public void tokenRef(TerminalAST ref) { altEvents.add("t:" + ref.getText()); }
			@Override public void ruleRef(GrammarAST ref, ActionAST arg) { altEvents.add("r:" + ref.getText()); }
			@Override public void actionInAlt(ActionAST action) { altEvents.add("a"); }
		};
		vAllAlt.alternative();
		assertTrue("Expected zero errors: " + vAllAlt.errors, vAllAlt.errors.isEmpty());
		assertTrue(altEvents.contains("s:'a'") && altEvents.contains("t:ID")
			&& altEvents.contains("r:sub") && altEvents.contains("a"));

		// 4. lexerElement() ACTION/SEMPRED & lexerAtom() WILDCARD follow gaps (RULE_REF, EPSILON, EOF)
		for (int ft : new int[] { ANTLRParser.RULE_REF, ANTLRParser.EPSILON }) {
			QuietGrammarTreeVisitor vAct = new QuietGrammarTreeVisitor(nodesOf(act(), tok(ft)), tool.errMgr);
			vAct.lexerElement();
			assertTrue(vAct.errors.isEmpty());
			QuietGrammarTreeVisitor vPred = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?"), tok(ft)), tool.errMgr);
			vPred.lexerElement();
			assertTrue(vPred.errors.isEmpty());
			QuietGrammarTreeVisitor vWc = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.WILDCARD), tok(ft)), tool.errMgr);
			vWc.lexerAtom();
			assertTrue(vWc.errors.isEmpty());
		}
		QuietGrammarTreeVisitor vLexActEof = new QuietGrammarTreeVisitor(nodesOf(act(), eof()), tool.errMgr);
		vLexActEof.lexerElement();
		assertFalse(vLexActEof.errors.isEmpty());
		QuietGrammarTreeVisitor vLexPredEof = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?"), eof()), tool.errMgr);
		vLexPredEof.lexerElement();
		assertFalse(vLexPredEof.errors.isEmpty());
		QuietGrammarTreeVisitor vLexWcEof = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.WILDCARD), eof()), tool.errMgr);
		vLexWcEof.lexerAtom();
		assertFalse(vLexWcEof.errors.isEmpty());

		// 5. element() ACTION/SEMPRED + EOF, atom() WILDCARD + EOR, terminal() STRING_LITERAL/TOKEN_REF + LEXER_CHAR_SET/EOF/EPSILON/EOR
		QuietGrammarTreeVisitor vElActEof = new QuietGrammarTreeVisitor(nodesOf(act(), eof()), tool.errMgr);
		vElActEof.element();
		assertFalse(vElActEof.errors.isEmpty());
		QuietGrammarTreeVisitor vElPredEof = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?"), eof()), tool.errMgr);
		vElPredEof.element();
		assertFalse(vElPredEof.errors.isEmpty());
		QuietGrammarTreeVisitor vAtomEor = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.WILDCARD), tok(Token.EOR_TOKEN_TYPE)), tool.errMgr);
		vAtomEor.atom();
		assertFalse(vAtomEor.errors.isEmpty());

		for (TerminalAST termNode : new TerminalAST[] { aStr, idTok }) {
			for (GrammarAST followNode : new GrammarAST[] {
				tok(ANTLRParser.LEXER_CHAR_SET), eof(), tok(ANTLRParser.EPSILON)
			}) {
				QuietGrammarTreeVisitor vOk = new QuietGrammarTreeVisitor(
					nodesOf(termNode.dupNode(), followNode), tool.errMgr);
				vOk.terminal();
				assertTrue(vOk.errors.isEmpty());
			}
			QuietGrammarTreeVisitor vEor = new QuietGrammarTreeVisitor(
				nodesOf(termNode.dupNode(), tok(Token.EOR_TOKEN_TYPE)), tool.errMgr);
			vEor.terminal();
			assertFalse(vEor.errors.isEmpty());
		}
	}

	private interface FailFastVisitorCall {
		void call(GrammarTreeVisitor v) throws RecognitionException;
	}

	private static final class FailFastVisitor extends GrammarTreeVisitor {
		private final String tag;

		FailFastVisitor(TreeNodeStream input, String tag) {
			super(input);
			this.tag = tag;
		}

		@Override
		public void reportError(RecognitionException e) {
			throw new IllegalStateException("fail-fast:" + tag, e);
		}
	}

	@Test
	public void testFailFastExceptionPropagationAcrossAllRuleFinallyBlocks() throws Exception {
		final TerminalAST optOwner = term(ANTLRParser.TOKEN_REF, "ID");
		final Object[] colonInput = { tok(ANTLRParser.COLON) };
		final Object[] altColonInput = { new AltAST(ANTLRParser.COLON) };
		final Object[] finallyColonInput = { tok(ANTLRParser.FINALLY), tok(ANTLRParser.COLON) };

		Object[][] cases = {
			{ "optionsSpec", colonInput, (FailFastVisitorCall) v -> v.optionsSpec() },
			{ "option", colonInput, (FailFastVisitorCall) v -> v.option() },
			{ "optionValue", colonInput, (FailFastVisitorCall) v -> v.optionValue() },
			{ "tokensSpec", colonInput, (FailFastVisitorCall) v -> v.tokensSpec() },
			{ "tokenSpec", colonInput, (FailFastVisitorCall) v -> v.tokenSpec() },
			{ "channelsSpec", colonInput, (FailFastVisitorCall) v -> v.channelsSpec() },
			{ "channelSpec", colonInput, (FailFastVisitorCall) v -> v.channelSpec() },
			{ "action", colonInput, (FailFastVisitorCall) v -> v.action() },
			{ "rules", colonInput, (FailFastVisitorCall) v -> v.rules() },
			{ "mode", colonInput, (FailFastVisitorCall) v -> v.mode() },
			{ "exceptionGroup", finallyColonInput, (FailFastVisitorCall) v -> v.exceptionGroup() },
			{ "finallyClause", colonInput, (FailFastVisitorCall) v -> v.finallyClause() },
			{ "locals", colonInput, (FailFastVisitorCall) v -> v.locals() },
			{ "ruleReturns", colonInput, (FailFastVisitorCall) v -> v.ruleReturns() },
			{ "throwsSpec", colonInput, (FailFastVisitorCall) v -> v.throwsSpec() },
			{ "ruleAction", colonInput, (FailFastVisitorCall) v -> v.ruleAction() },
			{ "ruleModifier", colonInput, (FailFastVisitorCall) v -> v.ruleModifier() },
			{ "lexerRuleBlock", colonInput, (FailFastVisitorCall) v -> v.lexerRuleBlock() },
			{ "ruleBlock", colonInput, (FailFastVisitorCall) v -> v.ruleBlock() },
			{ "lexerOuterAlternative", altColonInput, (FailFastVisitorCall) v -> v.lexerOuterAlternative() },
			{ "outerAlternative", altColonInput, (FailFastVisitorCall) v -> v.outerAlternative() },
			{ "lexerAlternative", colonInput, (FailFastVisitorCall) v -> v.lexerAlternative() },
			{ "lexerElements", colonInput, (FailFastVisitorCall) v -> v.lexerElements() },
			{ "lexerElement", colonInput, (FailFastVisitorCall) v -> v.lexerElement() },
			{ "labeledLexerElement", colonInput, (FailFastVisitorCall) v -> v.labeledLexerElement() },
			{ "lexerBlock", colonInput, (FailFastVisitorCall) v -> v.lexerBlock() },
			{ "lexerAtom", colonInput, (FailFastVisitorCall) v -> v.lexerAtom() },
			{ "actionElement", colonInput, (FailFastVisitorCall) v -> v.actionElement() },
			{ "alternative", altColonInput, (FailFastVisitorCall) v -> v.alternative() },
			{ "lexerCommand", colonInput, (FailFastVisitorCall) v -> v.lexerCommand() },
			{ "lexerCommandExpr", colonInput, (FailFastVisitorCall) v -> v.lexerCommandExpr() },
			{ "element", colonInput, (FailFastVisitorCall) v -> v.element() },
			{ "astOperand", colonInput, (FailFastVisitorCall) v -> v.astOperand() },
			{ "labeledElement", colonInput, (FailFastVisitorCall) v -> v.labeledElement() },
			{ "subrule", colonInput, (FailFastVisitorCall) v -> v.subrule() },
			{ "lexerSubrule", colonInput, (FailFastVisitorCall) v -> v.lexerSubrule() },
			{ "blockSuffix", colonInput, (FailFastVisitorCall) v -> v.blockSuffix() },
			{ "ebnfSuffix", colonInput, (FailFastVisitorCall) v -> v.ebnfSuffix() },
			{ "block", colonInput, (FailFastVisitorCall) v -> v.block() },
			{ "range", colonInput, (FailFastVisitorCall) v -> v.range() },
			{ "elementOptions", colonInput, (FailFastVisitorCall) v -> v.elementOptions() },
			{ "elementOption", colonInput, (FailFastVisitorCall) v -> v.elementOption(optOwner) }
		};
		for (Object[] c : cases) {
			String name = (String) c[0];
			Object[] nodes = (Object[]) c[1];
			FailFastVisitorCall call = (FailFastVisitorCall) c[2];
			FailFastVisitor visitor = new FailFastVisitor(nodesOf(nodes), name);
			try {
				call.call(visitor);
				fail("Expected fail-fast IllegalStateException for " + name);
			}
			catch (IllegalStateException expected) {
				assertEquals("fail-fast:" + name, expected.getMessage());
				assertTrue(expected.getCause() instanceof RecognitionException);
			}
		}
	}
}
