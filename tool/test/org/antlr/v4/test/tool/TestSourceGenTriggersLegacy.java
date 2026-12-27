/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.List;

import static org.antlr.v4.codegen.CodegenTestSupport.ast;
import static org.antlr.v4.codegen.CodegenTestSupport.buildGrammar;
import static org.antlr.v4.codegen.CodegenTestSupport.createController;
import static org.antlr.v4.codegen.CodegenTestSupport.getField;
import static org.antlr.v4.codegen.CodegenTestSupport.invoke;
import static org.antlr.v4.codegen.CodegenTestSupport.newInstance;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for the legacy ANTLR 3 {@link SourceGenTriggers} tree
 * walker: structural parity with {@code DirectSourceGenTriggers}, synthetic
 * AST alternatives, {@code isInRuleBlock} parent chains, follow-set matrices,
 * and deterministic scripted-stream lookahead/early-exit recovery.
 */
public class TestSourceGenTriggersLegacy {

	private static final String RICH_GRAMMAR =
		"grammar RichSGT;\n" +
		"start[int p] : a=ID b+=INT+ s='kw' sl+='kw2' r1=sub[1] rs+=sub[2]\n" +
		"  setLbl=(ID | INT) notLbl=~(ID | INT) notTok=~SEMI\n" +
		"  wd=. optBlk starBlk plusBlk nestedBlk epsRule predRule optBlockRule expr EOF ;\n" +
		"sub[int x] : ID { int k = $x; } ;\n" +
		"optBlk : (ID INT)? (ID SEMI | ID COMMA)? (ID SEMI | ID COMMA)?? ;\n" +
		"starBlk : ID* (ID INT)* (ID SEMI | ID COMMA)* (ID SEMI)*? ;\n" +
		"plusBlk : ID+ (ID INT)+ (ID SEMI | ID COMMA)+ (ID SEMI)+? ;\n" +
		"nestedBlk : (ID SEMI | INT COMMA) (ID | INT | SEMI) ;\n" +
		"epsRule : ID | ;\n" +
		"predRule : {true}? ID | {true}?<fail='fixed'> INT | {true}?<fail={\"dyn\"}> SEMI ;\n" +
		"optBlockRule : (ID SEMI | INT COMMA) ;\n" +
		"expr : <assoc=right> expr '^' expr | expr '*' expr | ID ;\n" +
		"SEMI:';' ; COMMA:',' ; ID:[a-z]+ ; INT:[0-9]+ ; WS:[ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void testLegacySourceGenTriggersMatchesDirectWalkerAndDummyEntry() throws Exception {
		Grammar g = buildGrammar(RICH_GRAMMAR);
		Class<?> directCls = Class.forName("org.antlr.v4.codegen.DirectSourceGenTriggers");

		for (Rule r : g.rules.values()) {
			GrammarAST blk = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
			assertNotNull(blk);

			OutputModelController legacyCtrl = controllerForRule(g, r);
			QuietSourceGenTriggers triggers = walkTree(blk, legacyCtrl);
			List<? extends SrcOp> legacyOps = triggers.block(null, null);
			assertTrue(legacyOps != null && !legacyOps.isEmpty() && triggers.errors.isEmpty());

			OutputModelController directCtrl = controllerForRule(g, r);
			Object directWalker = newInstance(directCls, new Class<?>[]{OutputModelController.class}, directCtrl);
			@SuppressWarnings("unchecked")
			List<? extends SrcOp> directOps = (List<? extends SrcOp>) invoke(
				directWalker, "walkRuleBlock", new Class<?>[]{GrammarAST.class}, blk);

			assertEquals(getField(directWalker, "hasLookaheadBlock"), triggers.hasLookaheadBlock);
			assertEquals(directOps.size(), legacyOps.size());
			for (int i = 0; i < directOps.size(); i++) {
				assertEquals(directOps.get(i).getClass(), legacyOps.get(i).getClass());
			}
		}

		// dummy() entry on rule with non-LL(1) StarBlock
		Rule starRule = g.getRule("starBlk");
		QuietSourceGenTriggers dummy = walkTree((GrammarAST) starRule.ast.getFirstChildWithType(ANTLRParser.BLOCK),
			controllerForRule(g, starRule));
		dummy.dummy();
		assertTrue(dummy.errors.isEmpty() && dummy.hasLookaheadBlock);
	}

	@Test
	public void testSyntheticAstFormsAndRareAlternatives() throws Exception {
		Grammar g = buildGrammar(
			"grammar SynthSGT;\ns[int p] : ID 'lit' sub[1] . (ID SEMI | INT COMMA) EOF ;\n" +
			"sub[int x] : ID ;\nSEMI:';'; COMMA:','; ID:[a-z]+; INT:[0-9]+;");
		Rule sRule = g.getRule("s");
		AltAST sAlt0 = (AltAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		GrammarAST realId = (GrammarAST) sAlt0.getChild(0), realLit = (GrammarAST) sAlt0.getChild(1);
		GrammarAST realRr = (GrammarAST) sAlt0.getChild(2), realWc = (GrammarAST) sAlt0.getChild(3);
		BlockAST realChoice = (BlockAST) sAlt0.getChild(4);

		OutputModelController ctrl = controllerForRule(g, sRule);
		GrammarAST allOpts = buildAllFiveElementOptions();

		// ^(BLOCK ^(OPTIONS ^(ASSIGN ID INT)) ^(ALT elementOptions EPSILON))
		BlockAST epsBlock = blk(ast(ANTLRParser.OPTIONS, "OPTIONS", ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "k"), ast(ANTLRParser.INT, "1"))),
			alt(sRule, allOpts.dupTree(), ast(ANTLRParser.EPSILON, "EPSILON")));
		QuietSourceGenTriggers tr1 = walkTree(epsBlock, ctrl);
		assertEquals(1, tr1.block(null, null).size());
		assertTrue(tr1.errors.isEmpty());

		// Synthetic ALT covering every rare element/atom/terminal/ruleref/labeledElement form
		ActionAST actOpts = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int z = 0; }"));
		actOpts.addChild(allOpts.dupTree());
		GrammarAST wcOpts = realWc.dupNode();
		wcOpts.addChild(allOpts.dupTree());
		GrammarAST strOpts = realLit.dupNode();
		strOpts.addChild(allOpts.dupTree());
		GrammarAST tokArgOpts = realId.dupNode();
		tokArgOpts.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		tokArgOpts.addChild(allOpts.dupTree());
		GrammarAST tokOpts = realId.dupNode();
		tokOpts.addChild(allOpts.dupTree());
		RuleRefAST rrBoth = (RuleRefAST) realRr.dupNode();
		rrBoth.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		rrBoth.addChild(allOpts.dupTree());
		RuleRefAST rrOpts = (RuleRefAST) realRr.dupNode();
		rrOpts.addChild(allOpts.dupTree());
		GrammarAST dotRule = ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "Pkg"), realRr.dupTree());

		BlockAST synthBlk = blk(alt(sRule,
			allOpts.dupTree(), actOpts,
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "bLbl"), realChoice.dupTree()),
			ast(ANTLRParser.PLUS_ASSIGN, "+=", ast(ANTLRParser.ID, "bList"), realChoice.dupTree()),
			ast(ANTLRParser.RANGE, "..", new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")),
				new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'"))),
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "Pkg"), realId.dupTree()),
			dotRule, wcOpts, strOpts, tokArgOpts, tokOpts, rrBoth, rrOpts));
		QuietSourceGenTriggers tr2 = walkTree(synthBlk, ctrl);
		List<? extends SrcOp> synthOps = tr2.block(null, null);
		assertTrue(tr2.errors.isEmpty() && synthOps.size() == 1 && ((CodeBlockForAlt) synthOps.get(0)).ops.size() >= 8);

		// Also verify DirectSourceGenTriggers DOT with STRING_LITERAL & RULE_REF
		Class<?> directCls = Class.forName("org.antlr.v4.codegen.DirectSourceGenTriggers");
		Object directWalker = newInstance(directCls, new Class<?>[]{OutputModelController.class}, ctrl);
		BlockAST dotStrBlk = blk(alt(sRule,
			ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "Pkg"), realLit.dupTree()), dotRule.dupTree()));
		assertNotNull(invoke(directWalker, "walkRuleBlock", new Class<?>[]{GrammarAST.class}, dotStrBlk));
	}

	@Test
	public void testMetadataIsInRuleBlockFollowSetsAtomMatricesAndScriptedRecovery() throws Exception {
		Grammar g = buildGrammar(
			"grammar SgtAll;\ns : x=A xs+=B 'lit' . (A | B) (A B | A C)+ (A B | A C)* sub ;\nsub : A ;\nA:'a'; B:'b'; C:'c';");
		Rule sRule = g.getRule("s");
		OutputModelController ctrl = controllerForRule(g, sRule);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ctrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);

		TerminalAST realA = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		TerminalAST realStr = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.STRING_LITERAL);
		GrammarAST realWc = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.WILDCARD);
		GrammarAST setRoot = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.SET);
		GrammarAST rrNode = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.RULE_REF);
		ActionAST realPred = (ActionAST) buildGrammar("grammar SgtP; s : {true}? A ; A:'a';")
			.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);

		// Metadata + DFA7.getDescription() + Choice verification + full walk with non-LL1 + and *
		QuietSourceGenTriggers meta = walkTree(ast(ANTLRParser.ID, "bad"), ctrl);
		assertTrue(meta.getTokenNames() != null && meta.getGrammarFileName().contains("SourceGenTriggers.g"));
		assertNotNull(invoke(getField(meta, "dfa7"), "getDescription", new Class<?>[0]));

		QuietSourceGenTriggers trFull = walkTree((GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK), ctrl);
		assertTrue(trFull.block(null, null) != null && trFull.hasLookaheadBlock && trFull.errors.isEmpty());

		Rule cRule = buildGrammar("grammar ChG; s : A B | C D ; A:'a'; B:'b'; C:'c'; D:'d';").getRule("s");
		List<? extends SrcOp> cOps = walkTree((GrammarAST) cRule.ast.getFirstChildWithType(ANTLRParser.BLOCK),
			controllerForRule(cRule.g, cRule)).block(null, null);
		assertTrue(cOps.size() == 1 && cOps.get(0) instanceof Choice);

		// isInRuleBlock false parent chains (orphan, BLOCK without RULE grandparent, non-BLOCK parent)
		AltAST orphanAlt = alt(sRule, ast(ANTLRParser.EPSILON, "EPSILON"));
		assertFalse(walkTree(orphanAlt, ctrl).alternative().altCodeBlock instanceof CodeBlockForOuterMostAlt);
		AltAST altInOrphanBlk = alt(sRule, ast(ANTLRParser.EPSILON, "EPSILON"));
		blk(altInOrphanBlk);
		assertFalse(walkTree(altInOrphanBlk, ctrl).alternative().altCodeBlock instanceof CodeBlockForOuterMostAlt);
		AltAST altInOpt = alt(sRule, ast(ANTLRParser.EPSILON, "EPSILON"));
		ast(ANTLRParser.OPTIONAL, "?", altInOpt);
		assertFalse(walkTree(altInOpt, ctrl).alternative().altCodeBlock instanceof CodeBlockForOuterMostAlt);

		// Follow-set sibling token matrix (LA(2) disjunctions after ACTION, SEMPRED, WILDCARD, STRING_LITERAL, TOKEN_REF)
		int[] followTokens = {
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.NOT,
			ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF, ANTLRParser.SEMPRED,
			ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.BLOCK, ANTLRParser.CLOSURE,
			ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : followTokens) {
			assertOk(scripted(ctrl, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int x = 1; }")), tok(ft)), CALL_ELEMENT, true);
			assertOk(scripted(ctrl, realPred.dupNode(), tok(ft)), CALL_ELEMENT, true);
			assertOk(scripted(ctrl, realWc.dupNode(), tok(ft)), CALL_ATOM, true);
			assertOk(scripted(ctrl, realStr.dupNode(), tok(ft)), CALL_TERMINAL, true);
			assertOk(scripted(ctrl, realA.dupNode(), tok(ft)), CALL_TERMINAL, true);
		}

		// Valid rare scripted shapes: TOKEN_REF children (ARG_ACTION, ACTION, ID, WILDCARD), blockSet all atom kinds,
		// ASSIGN/PLUS_ASSIGN all atom kinds, DOT STRING_LITERAL, valid range()
		assertOk(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), up()), CALL_TERMINAL, true);
		assertOk(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ACTION), up()), CALL_TERMINAL, true);
		assertOk(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ID), up()), CALL_TERMINAL, true);
		assertOk(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.WILDCARD), up()), CALL_TERMINAL, true);

		assertOk(scripted(ctrl, setRoot.dupNode(), down(),
			tok(ANTLRParser.NOT), down(), realA.dupNode(), up(),
			tok(ANTLRParser.RANGE), down(), realStr.dupNode(), realStr.dupNode(), up(),
			tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realA.dupNode(), up(),
			realWc.dupNode(), realStr.dupNode(), realA.dupNode(),
			setRoot.dupNode(), down(), realA.dupNode(), up(), up()), CALL_BLOCK_SET, true);
		assertOk(scripted(ctrl, setRoot.dupNode(), down(), rrNode.dupNode(), up()), CALL_BLOCK_SET, true);
		assertOk(scripted(ctrl, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realStr.dupNode(), up()), CALL_ATOM, false);

		GrammarAST xId = ast(ANTLRParser.ID, "x"), xsId = ast(ANTLRParser.ID, "xs");
		ast(ANTLRParser.ASSIGN, "=", xId);
		ast(ANTLRParser.PLUS_ASSIGN, "+=", xsId);
		for (int opType : new int[]{ANTLRParser.ASSIGN, ANTLRParser.PLUS_ASSIGN}) {
			GrammarAST lbl = opType == ANTLRParser.ASSIGN ? xId : xsId;
			assertOk(scripted(ctrl, tok(opType), down(), lbl, tok(ANTLRParser.NOT), down(), realA.dupNode(), up(), up()), CALL_LABELED, true);
			assertOk(scripted(ctrl, tok(opType), down(), lbl, tok(ANTLRParser.RANGE), down(), realStr.dupNode(), realStr.dupNode(), up(), up()), CALL_LABELED, false);
			assertOk(scripted(ctrl, tok(opType), down(), lbl, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realStr.dupNode(), up(), up()), CALL_LABELED, false);
			assertOk(scripted(ctrl, tok(opType), down(), lbl, realWc.dupNode(), up()), CALL_LABELED, true);
			assertOk(scripted(ctrl, tok(opType), down(), lbl, setRoot.dupNode(), down(), realA.dupNode(), up(), up()), CALL_LABELED, true);
		}
		QuietSourceGenTriggers rValidRange = walkTree(ast(ANTLRParser.RANGE, "..",
			ast(ANTLRParser.STRING_LITERAL, "'a'"), ast(ANTLRParser.STRING_LITERAL, "'z'")), ctrl);
		assertTrue(rValidRange.range(null) == null && rValidRange.errors.isEmpty());

		// Tree & scripted recovery / early-exit / lookahead error paths
		GrammarAST bad = ast(ANTLRParser.INT, "9");
		assertRecovery(walkTree(bad, ctrl), CALL_DUMMY);
		assertRecovery(walkTree(blk(), ctrl), CALL_BLOCK);
		assertRecovery(walkTree(blk(ast(ANTLRParser.OPTIONS, "OPTIONS")), ctrl), CALL_BLOCK);
		assertRecovery(walkTree(new AltAST(new CommonToken(ANTLRParser.INT, "1")), ctrl), CALL_ALT);
		for (TriggerCall c : new TriggerCall[]{CALL_ELEMENT, CALL_LABELED, CALL_SUBRULE, CALL_BLOCK_SET, CALL_ATOM,
			CALL_RULEREF, CALL_RANGE, CALL_TERMINAL, CALL_EL_OPTS, CALL_EL_OPT}) {
			assertRecovery(walkTree(bad, ctrl), c);
		}
		assertRecovery(walkTree(ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "k"), ast(ANTLRParser.SEMI, ";")), ctrl), CALL_EL_OPT);
		assertRecovery(walkTree(ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "M"), ast(ANTLRParser.INT, "1")), ctrl), CALL_ATOM);
		assertRecovery(walkTree(ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.INT, "1")), ctrl), CALL_LABELED);
		assertRecovery(walkTree(ast(ANTLRParser.PLUS_ASSIGN, "+=", ast(ANTLRParser.ID, "x"), ast(ANTLRParser.INT, "1")), ctrl), CALL_LABELED);
		assertRecovery(walkTree(ast(ANTLRParser.SET, "SET"), ctrl), CALL_BLOCK_SET);
		assertRecovery(walkTree(ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"), ctrl), CALL_EL_OPTS);

		assertRecovery(scripted(ctrl, blk(), down(), tok(ANTLRParser.OPTIONS), down(), up(), up()), CALL_BLOCK);
		assertRecovery(scripted(ctrl, blk(), down(), tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ID), eof()), CALL_BLOCK);
		assertRecovery(scripted(ctrl, alt(sRule), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(), tok(ANTLRParser.INT), up()), CALL_ALT);
		assertRecovery(scripted(ctrl, alt(sRule), down(), tok(ANTLRParser.INT), up()), CALL_ALT);
		assertRecovery(scripted(ctrl, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")), tok(ANTLRParser.INT)), CALL_ELEMENT);
		assertRecovery(scripted(ctrl, new ActionAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?")), tok(ANTLRParser.INT)), CALL_ELEMENT);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)), CALL_LABELED);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()), CALL_LABELED);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), tok(ANTLRParser.INT)), CALL_LABELED);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), tok(ANTLRParser.INT), up()), CALL_LABELED);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.SET), down(), tok(ANTLRParser.INT), up()), CALL_BLOCK_SET);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.DOT), tok(ANTLRParser.INT)), CALL_ATOM);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.INT), up()), CALL_ATOM);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.WILDCARD), tok(ANTLRParser.INT)), CALL_ATOM);
		assertRecovery(scripted(ctrl, new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")), tok(ANTLRParser.INT)), CALL_TERMINAL);
		assertRecovery(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), eof()), CALL_TERMINAL);
		assertRecovery(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), down(), up(), up()), CALL_TERMINAL);
		assertRecovery(scripted(ctrl, realA.dupNode(), down(), eof()), CALL_TERMINAL);
		assertRecovery(scripted(ctrl, realA.dupNode(), tok(ANTLRParser.INT)), CALL_TERMINAL);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.INT), up()), CALL_EL_OPTS);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)), CALL_EL_OPT);
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()), CALL_EL_OPT);
	}

	private interface TriggerCall { Object call(QuietSourceGenTriggers tr) throws RecognitionException; }
	private static final TriggerCall CALL_DUMMY = tr -> {
		tr.dummy();
		return null;
	};
	private static final TriggerCall CALL_BLOCK = tr -> tr.block(null, null);
	private static final TriggerCall CALL_ALT = tr -> tr.alt(false);
	private static final TriggerCall CALL_ELEMENT = tr -> tr.element();
	private static final TriggerCall CALL_LABELED = tr -> tr.labeledElement();
	private static final TriggerCall CALL_SUBRULE = tr -> tr.subrule();
	private static final TriggerCall CALL_BLOCK_SET = tr -> tr.blockSet(null, false);
	private static final TriggerCall CALL_ATOM = tr -> tr.atom(null, false);
	private static final TriggerCall CALL_RULEREF = tr -> tr.ruleref(null);
	private static final TriggerCall CALL_RANGE = tr -> tr.range(null);
	private static final TriggerCall CALL_TERMINAL = tr -> tr.terminal(null);
	private static final TriggerCall CALL_EL_OPTS = tr -> {
		tr.elementOptions();
		return null;
	};
	private static final TriggerCall CALL_EL_OPT = tr -> {
		tr.elementOption();
		return null;
	};

	private static void assertOk(QuietSourceGenTriggers tr, TriggerCall call, boolean expectNonNull) throws Exception {
		Object res = call.call(tr);
		assertTrue("Unexpected errors: " + tr.errors, tr.errors.isEmpty());
		if (expectNonNull) {
			assertNotNull(res);
		}
		else {
			assertNull(res);
		}
	}

	private static void assertRecovery(QuietSourceGenTriggers tr, TriggerCall call) throws Exception {
		call.call(tr);
		assertFalse("Expected recognition error", tr.errors.isEmpty());
	}

	private static OutputModelController controllerForRule(Grammar g, Rule r) {
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ctrl.currentRule.push(((ParserFactory) ctrl.delegate).rule(r));
		if (r.alt != null && r.alt.length > 1) ctrl.setCurrentOuterMostAlt(r.alt[1]);
		return ctrl;
	}

	private static QuietSourceGenTriggers walkTree(GrammarAST root, OutputModelController ctrl) {
		return new QuietSourceGenTriggers(new CommonTreeNodeStream(new GrammarASTAdaptor(), root), ctrl);
	}

	private static QuietSourceGenTriggers scripted(OutputModelController ctrl, Object... nodes) {
		return new QuietSourceGenTriggers(new ScriptedTreeNodeStream(nodes), ctrl);
	}

	private static BlockAST blk(GrammarAST... children) {
		BlockAST b = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		for (GrammarAST c : children) b.addChild(c);
		return b;
	}

	private static AltAST alt(Rule r, GrammarAST... children) {
		AltAST a = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		a.alt = r.alt[1];
		for (GrammarAST c : children) a.addChild(c);
		return a;
	}

	private static GrammarAST tok(int type) { return ast(type, "T" + type); }
	private static GrammarAST down() { return ast(Token.DOWN, "DOWN"); }
	private static GrammarAST up() { return ast(Token.UP, "UP"); }
	private static GrammarAST eof() { return ast(Token.EOF, "EOF"); }

	private static GrammarAST buildAllFiveElementOptions() {
		return ast(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
			ast(ANTLRParser.ID, "bareOpt"),
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "assoc"), ast(ANTLRParser.ID, "right")),
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "fail"), ast(ANTLRParser.STRING_LITERAL, "'msg'")),
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "fail"), new ActionAST(new CommonToken(ANTLRParser.ACTION, "{\"dyn\"}"))),
			ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "p"), ast(ANTLRParser.INT, "2")));
	}

	private static final class ScriptedTreeNodeStream extends CommonTreeNodeStream {
		private final Object[] scriptedNodes;
		private int nextIdx;
		ScriptedTreeNodeStream(Object... nodes) {
			super(new GrammarASTAdaptor(), new GrammarAST(new CommonToken(Token.INVALID_TOKEN_TYPE, "ROOT")));
			this.eof = new GrammarAST(new CommonToken(Token.EOF, "EOF"));
			this.scriptedNodes = nodes;
		}
		@Override public boolean isEOF(Object o) {
			return o == eof || (o instanceof GrammarAST && ((GrammarAST) o).getType() == Token.EOF);
		}
		@Override public Object nextElement() {
			if (nextIdx < scriptedNodes.length) {
				Object n = scriptedNodes[nextIdx++];
				return isEOF(n) ? eof : n;
			}
			return eof;
		}
	}

	private static final class QuietSourceGenTriggers extends SourceGenTriggers {
		final List<String> errors = new java.util.ArrayList<String>();
		QuietSourceGenTriggers(org.antlr.runtime.tree.TreeNodeStream input, OutputModelController controller) { super(input, controller); }
		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
	}
}
