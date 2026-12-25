/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.RuleFunction;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive tests exercising the legacy ANTLR 3 {@link SourceGenTriggers}
 * tree walker across all grammar constructs, element options, labeled blocks,
 * synthetic AST forms, and recovery paths, verifying structural parity with
 * {@code DirectSourceGenTriggers}.
 */
public class TestCovIter1ToolCodegenSourceGenTriggers {

	private static final String RICH_GRAMMAR =
		"grammar RichSGT;\n" +
		"start[int p]\n" +
		"  : a=ID b+=INT+ s='kw' sl+='kw2'\n" +
		"    r1=sub[1] rs+=sub[2]\n" +
		"    setLbl=(ID | INT) notLbl=~(ID | INT) notTok=~SEMI\n" +
		"    wd=. optBlk starBlk plusBlk nestedBlk epsRule predRule optBlockRule\n" +
		"    expr EOF\n" +
		"  ;\n" +
		"sub[int x]\n" +
		"  : ID { int k = $x; }\n" +
		"  ;\n" +
		"optBlk\n" +
		"  : (ID INT)? (ID SEMI | ID COMMA)? (ID SEMI | ID COMMA)??\n" +
		"  ;\n" +
		"starBlk\n" +
		"  : ID* (ID INT)* (ID SEMI | ID COMMA)* (ID SEMI)*?\n" +
		"  ;\n" +
		"plusBlk\n" +
		"  : ID+ (ID INT)+ (ID SEMI | ID COMMA)+ (ID SEMI)+?\n" +
		"  ;\n" +
		"nestedBlk\n" +
		"  : (ID SEMI | INT COMMA) (ID | INT | SEMI)\n" +
		"  ;\n" +
		"epsRule\n" +
		"  : ID\n" +
		"  |\n" +
		"  ;\n" +
		"predRule\n" +
		"  : {true}? ID\n" +
		"  | {true}?<fail='fixed'> INT\n" +
		"  | {true}?<fail={\"dyn\"}> SEMI\n" +
		"  ;\n" +
		"optBlockRule\n" +
		"  : (ID SEMI | INT COMMA)\n" +
		"  ;\n" +
		"expr\n" +
		"  : <assoc=right> expr '^' expr\n" +
		"  | expr '*' expr\n" +
		"  | ID\n" +
		"  ;\n" +
		"SEMI  : ';' ;\n" +
		"COMMA : ',' ;\n" +
		"ID    : [a-z]+ ;\n" +
		"INT   : [0-9]+ ;\n" +
		"WS    : [ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void testLegacySourceGenTriggersMatchesDirectWalkerAcrossRichGrammar() throws Exception {
		Grammar g = buildProcessedGrammar(RICH_GRAMMAR);

		for (Rule r : g.rules.values()) {
			GrammarAST blk = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
			assertNotNull("Expected BLOCK for rule " + r.name, blk);

			// 1. Walk with legacy SourceGenTriggers
			CodeGenerator legacyGen = new CodeGenerator(g);
			ParserFactory legacyFactory = new ParserFactory(legacyGen);
			OutputModelController legacyCtrl = new OutputModelController(legacyFactory);
			legacyFactory.setController(legacyCtrl);
			RuleFunction legacyRf = legacyFactory.rule(r);
			legacyCtrl.currentRule.push(legacyRf);

			CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), blk);
			QuietSourceGenTriggers triggers = new QuietSourceGenTriggers(nodes, legacyCtrl);
			List<? extends SrcOp> legacyOps = triggers.block(null, null);
			assertNotNull("Legacy walker returned null for rule " + r.name, legacyOps);
			assertFalse("Legacy walker returned empty ops for rule " + r.name, legacyOps.isEmpty());
			assertTrue("Unexpected recognition errors on rule " + r.name + ": " + triggers.errors,
				triggers.errors.isEmpty());

			// 2. Compare structural parity with DirectSourceGenTriggers (invoked via buildParserOutputModel)
			CodeGenerator directGen = new CodeGenerator(g);
			ParserFactory directFactory = new ParserFactory(directGen);
			OutputModelController directCtrl = new OutputModelController(directFactory);
			directFactory.setController(directCtrl);
			RuleFunction directRf = directFactory.rule(r);
			directCtrl.currentRule.push(directRf);

			Class<?> directClass = Class.forName("org.antlr.v4.codegen.DirectSourceGenTriggers");
			java.lang.reflect.Constructor<?> ctor = directClass.getDeclaredConstructor(OutputModelController.class);
			ctor.setAccessible(true);
			Object directWalker = ctor.newInstance(directCtrl);
			Method walkRuleBlock = directClass.getDeclaredMethod("walkRuleBlock", GrammarAST.class);
			walkRuleBlock.setAccessible(true);
			@SuppressWarnings("unchecked")
			List<? extends SrcOp> directOps = (List<? extends SrcOp>) walkRuleBlock.invoke(directWalker, blk);

			Field directLookahead = directClass.getDeclaredField("hasLookaheadBlock");
			directLookahead.setAccessible(true);
			assertEquals("hasLookaheadBlock parity mismatch for rule " + r.name,
				directLookahead.getBoolean(directWalker), triggers.hasLookaheadBlock);
			assertEquals("Top-level op count parity mismatch for rule " + r.name,
				directOps.size(), legacyOps.size());
			for (int i = 0; i < directOps.size(); i++) {
				assertEquals("Op class parity mismatch for rule " + r.name + " index " + i,
					directOps.get(i).getClass(), legacyOps.get(i).getClass());
			}
		}

		// Also exercise dummy() entry point on a rule block containing non-LL(1) StarBlock loops
		Rule starRule = g.getRule("starBlk");
		GrammarAST starBlk = (GrammarAST) starRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.currentRule.push(factory.rule(starRule));
		QuietSourceGenTriggers dummyTriggers = new QuietSourceGenTriggers(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), starBlk), ctrl);
		dummyTriggers.dummy();
		assertTrue("dummy() should complete without recognition errors", dummyTriggers.errors.isEmpty());
		assertTrue("starBlk rule contains lookahead StarBlock", dummyTriggers.hasLookaheadBlock);
	}

	@Test
	public void testSyntheticAstFormsCoverAllRareSourceGenTriggersAlternatives() throws Exception {
		Grammar g = buildProcessedGrammar(
			"grammar SynthSGT;\n" +
			"s[int p] : ID 'lit' sub[1] . (ID SEMI | INT COMMA) EOF ;\n" +
			"sub[int x] : ID ;\n" +
			"SEMI : ';' ; COMMA : ',' ; ID : [a-z]+ ; INT : [0-9]+ ;\n");

		Rule sRule = g.getRule("s");
		GrammarAST sBlk = (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		AltAST sAlt0 = (AltAST) sBlk.getChild(0);
		GrammarAST realIdTok = (GrammarAST) sAlt0.getChild(0);
		GrammarAST realLitTok = (GrammarAST) sAlt0.getChild(1);
		GrammarAST realRuleRef = (GrammarAST) sAlt0.getChild(2);
		GrammarAST realWildcard = (GrammarAST) sAlt0.getChild(3);
		BlockAST realChoiceBlk = (BlockAST) sAlt0.getChild(4);

		// Build a controller with currentRule set
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		RuleFunction rf = factory.rule(sRule);
		ctrl.currentRule.push(rf);
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);

		// 1. elementOptions with ALL 5 elementOption alternatives:
		//    ID, ^(ASSIGN ID ID), ^(ASSIGN ID STRING_LITERAL), ^(ASSIGN ID ACTION), ^(ASSIGN ID INT)
		GrammarAST allElementOpts = buildAllFiveElementOptions();

		// 2. ^(ALT elementOptions EPSILON)
		AltAST epsAltWithOpts = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		epsAltWithOpts.alt = sRule.alt[1];
		epsAltWithOpts.addChild(allElementOpts.dupTree());
		epsAltWithOpts.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		BlockAST epsBlock = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST blkOpts = new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS"));
		GrammarAST blkOptAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		blkOptAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "k")));
		blkOptAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")));
		blkOpts.addChild(blkOptAssign);
		epsBlock.addChild(blkOpts);
		epsBlock.addChild(epsAltWithOpts);
		QuietSourceGenTriggers tr1 = runWalker(epsBlock, ctrl);
		List<? extends SrcOp> epsOps = tr1.block(null, null);
		assertEquals(1, epsOps.size());
		assertTrue(tr1.errors.isEmpty());

		// 3. Single synthetic ALT covering every rare element/atom/terminal/ruleref/labeledElement branch:
		AltAST synthAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		synthAlt.alt = sRule.alt[1];
		synthAlt.addChild(allElementOpts.dupTree());

		// 3a. ^(ACTION elementOptions)
		ActionAST actWithOpts = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int z = 0; }"));
		actWithOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(actWithOpts);

		// 3b. ^(ASSIGN ID block) and ^(PLUS_ASSIGN ID block) using realChoiceBlk
		GrammarAST assignBlk = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assignBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "bLbl")));
		assignBlk.addChild(realChoiceBlk.dupTree());
		synthAlt.addChild(assignBlk);

		GrammarAST plusAssignBlk = new GrammarAST(new CommonToken(ANTLRParser.PLUS_ASSIGN, "+="));
		plusAssignBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "bList")));
		plusAssignBlk.addChild(realChoiceBlk.dupTree());
		synthAlt.addChild(plusAssignBlk);

		// 3c. ^(RANGE STRING_LITERAL STRING_LITERAL)
		GrammarAST rangeNode = new GrammarAST(new CommonToken(ANTLRParser.RANGE, ".."));
		rangeNode.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		rangeNode.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		synthAlt.addChild(rangeNode);

		// 3d. ^(DOT ID terminal) and ^(DOT ID ruleref)
		GrammarAST dotTerm = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotTerm.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "Pkg")));
		dotTerm.addChild(realIdTok.dupTree());
		synthAlt.addChild(dotTerm);

		GrammarAST dotRule = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "Pkg")));
		dotRule.addChild(realRuleRef.dupTree());
		synthAlt.addChild(dotRule);

		// 3e. ^(WILDCARD elementOptions)
		GrammarAST wcWithOpts = realWildcard.dupNode();
		wcWithOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(wcWithOpts);

		// 3f. ^(STRING_LITERAL elementOptions)
		GrammarAST strWithOpts = realLitTok.dupNode();
		strWithOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(strWithOpts);

		// 3g. ^(TOKEN_REF ARG_ACTION elementOptions) and ^(TOKEN_REF elementOptions)
		GrammarAST tokWithArgAndOpts = realIdTok.dupNode();
		tokWithArgAndOpts.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		tokWithArgAndOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(tokWithArgAndOpts);

		GrammarAST tokWithOpts = realIdTok.dupNode();
		tokWithOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(tokWithOpts);

		// 3h. ^(RULE_REF ARG_ACTION elementOptions) and ^(RULE_REF elementOptions)
		RuleRefAST rrWithBoth = (RuleRefAST) realRuleRef.dupNode();
		rrWithBoth.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		rrWithBoth.addChild(allElementOpts.dupTree());
		synthAlt.addChild(rrWithBoth);

		RuleRefAST rrWithOpts = (RuleRefAST) realRuleRef.dupNode();
		rrWithOpts.addChild(allElementOpts.dupTree());
		synthAlt.addChild(rrWithOpts);

		BlockAST synthBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		synthBlk.addChild(synthAlt);

		QuietSourceGenTriggers tr2 = runWalker(synthBlk, ctrl);
		List<? extends SrcOp> synthOps = tr2.block(null, null);
		assertNotNull(synthOps);
		assertEquals(1, synthOps.size());
		assertTrue("Expected zero recognition errors on synthetic valid AST: " + tr2.errors, tr2.errors.isEmpty());
		CodeBlockForAlt cba = (CodeBlockForAlt) synthOps.get(0);
		assertTrue("Expected generated ops inside synthetic alt", cba.ops.size() >= 8);

		// 4. Exercise DirectSourceGenTriggers DOT with STRING_LITERAL and RULE_REF too
		Class<?> directClass = Class.forName("org.antlr.v4.codegen.DirectSourceGenTriggers");
		java.lang.reflect.Constructor<?> ctor = directClass.getDeclaredConstructor(OutputModelController.class);
		ctor.setAccessible(true);
		Object directWalker = ctor.newInstance(ctrl);
		Method walkRuleBlock = directClass.getDeclaredMethod("walkRuleBlock", GrammarAST.class);
		walkRuleBlock.setAccessible(true);
		BlockAST dotStrBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST dotStrAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		dotStrAlt.alt = sRule.alt[1];
		GrammarAST dotStr = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotStr.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "Pkg")));
		dotStr.addChild(realLitTok.dupTree());
		dotStrAlt.addChild(dotStr);
		dotStrAlt.addChild(dotRule.dupTree());
		dotStrBlk.addChild(dotStrAlt);
		assertNotNull(walkRuleBlock.invoke(directWalker, dotStrBlk));
	}

	@Test
	public void testSourceGenTriggersDirectRuleEntryPointsRecoveryAndDfaDescription() throws Exception {
		Grammar g = buildProcessedGrammar("grammar RecSGT; s : ID ; ID : [a-z]+ ;");
		Rule sRule = g.getRule("s");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.currentRule.push(factory.rule(sRule));
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);

		// Exercise DFA7.getDescription() and tokenNames/grammarFileName metadata
		QuietSourceGenTriggers meta = runWalker(new GrammarAST(new CommonToken(ANTLRParser.ID, "bad")), ctrl);
		assertNotNull(meta.getTokenNames());
		assertTrue(meta.getGrammarFileName().contains("SourceGenTriggers.g"));
		Field dfa7Field = SourceGenTriggers.class.getDeclaredField("dfa7");
		dfa7Field.setAccessible(true);
		Object dfa7 = dfa7Field.get(meta);
		Method getDesc = dfa7.getClass().getMethod("getDescription");
		assertNotNull(getDesc.invoke(dfa7));

		// Exercise isInRuleBlock false paths (parent == null, parent != BLOCK, gp == null, gp != RULE)
		AltAST orphanAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		orphanAlt.alt = sRule.alt[1];
		orphanAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		QuietSourceGenTriggers trOrphan = runWalker(orphanAlt, ctrl);
		SourceGenTriggers.alternative_return altRet = trOrphan.alternative();
		assertNotNull(altRet.altCodeBlock);
		assertFalse(altRet.altCodeBlock instanceof CodeBlockForOuterMostAlt);

		// Malformed trees to exercise catch/recover paths cleanly without spamming stderr:
		// 1. dummy / block on wrong token
		QuietSourceGenTriggers r1 = runWalker(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")), ctrl);
		r1.dummy();
		assertFalse(r1.errors.isEmpty());

		// 2. block with empty BLOCK (no alternatives -> EarlyExitException in block)
		BlockAST emptyBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		QuietSourceGenTriggers r2 = runWalker(emptyBlk, ctrl);
		r2.block(null, null);
		assertFalse(r2.errors.isEmpty());

		// 3. block with OPTIONS having 0 children -> EarlyExitException inside OPTIONS
		BlockAST badOptsBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		badOptsBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS")));
		QuietSourceGenTriggers r3 = runWalker(badOptsBlk, ctrl);
		r3.block(null, null);
		assertFalse(r3.errors.isEmpty());

		// 4. alt on wrong token -> NoViableAltException
		QuietSourceGenTriggers r4 = runWalker(new AltAST(new CommonToken(ANTLRParser.INT, "1")), ctrl);
		r4.alt(false);
		assertFalse(r4.errors.isEmpty());

		// 5. element / labeledElement / subrule / blockSet / atom / ruleref / range / terminal / elementOptions / elementOption on bad tokens
		GrammarAST badTok = new GrammarAST(new CommonToken(ANTLRParser.INT, "9"));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.element());
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.labeledElement());
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.subrule());
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.blockSet(null, false));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.atom(null, false));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.ruleref(null));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.range(null));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.terminal(null));
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.elementOptions());
		assertHasRecoveryError(runWalker(badTok, ctrl), tr -> tr.elementOption());

		// 6. Malformed ASSIGN in elementOption (bad rhs token)
		GrammarAST badOptAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		badOptAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "k")));
		badOptAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
		assertHasRecoveryError(runWalker(badOptAssign, ctrl), tr -> tr.elementOption());

		// 7. Malformed DOT (bad second child) -> atom DFA error
		GrammarAST badDot = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		badDot.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
		badDot.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")));
		assertHasRecoveryError(runWalker(badDot, ctrl), tr -> tr.atom(null, false));

		// 8. Malformed ASSIGN / PLUS_ASSIGN in labeledElement (bad rhs)
		GrammarAST badLblAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		badLblAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		badLblAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")));
		assertHasRecoveryError(runWalker(badLblAssign, ctrl), tr -> tr.labeledElement());

		GrammarAST badLblPlus = new GrammarAST(new CommonToken(ANTLRParser.PLUS_ASSIGN, "+="));
		badLblPlus.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		badLblPlus.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "1")));
		assertHasRecoveryError(runWalker(badLblPlus, ctrl), tr -> tr.labeledElement());

		// 9. Empty SET in blockSet (EarlyExitException)
		GrammarAST emptySet = new GrammarAST(new CommonToken(ANTLRParser.SET, "SET"));
		assertHasRecoveryError(runWalker(emptySet, ctrl), tr -> tr.blockSet(null, false));

		// 10. Empty ELEMENT_OPTIONS (EarlyExitException)
		GrammarAST emptyElOpts = new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		assertHasRecoveryError(runWalker(emptyElOpts, ctrl), tr -> tr.elementOptions());

		// 11. Valid range() direct return value is null
		GrammarAST validRange = new GrammarAST(new CommonToken(ANTLRParser.RANGE, ".."));
		validRange.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		validRange.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		QuietSourceGenTriggers rValidRange = runWalker(validRange, ctrl);
		assertNull(rValidRange.range(null));
		assertTrue(rValidRange.errors.isEmpty());

		// Ensure Choice import is meaningfully verified
		Rule rChoice = buildProcessedGrammar("grammar ChG; s : A B | C D ; A:'a';B:'b';C:'c';D:'d';").getRule("s");
		GrammarAST cBlk = (GrammarAST) rChoice.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		CodeGenerator cg = new CodeGenerator(rChoice.g);
		ParserFactory pf = new ParserFactory(cg);
		OutputModelController oc = new OutputModelController(pf);
		pf.setController(oc);
		oc.currentRule.push(pf.rule(rChoice));
		QuietSourceGenTriggers trChoice = runWalker(cBlk, oc);
		List<? extends SrcOp> cOps = trChoice.block(null, null);
		assertEquals(1, cOps.size());
		assertTrue(cOps.get(0) instanceof Choice);
	}

	private interface TriggerCall {
		void call(QuietSourceGenTriggers tr) throws RecognitionException;
	}

	private static void assertHasRecoveryError(QuietSourceGenTriggers tr, TriggerCall call) throws Exception {
		call.call(tr);
		assertFalse("Expected recognition error to be recorded", tr.errors.isEmpty());
	}

	private static GrammarAST buildAllFiveElementOptions() {
		GrammarAST opts = new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		// 1. bare ID
		opts.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "bareOpt")));
		// 2. ^(ASSIGN ID ID)
		GrammarAST optId = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		optId.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "assoc")));
		optId.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		opts.addChild(optId);
		// 3. ^(ASSIGN ID STRING_LITERAL)
		GrammarAST optStr = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		optStr.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "fail")));
		optStr.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'msg'")));
		opts.addChild(optStr);
		// 4. ^(ASSIGN ID ACTION)
		GrammarAST optAct = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		optAct.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "fail")));
		optAct.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{\"dyn\"}")));
		opts.addChild(optAct);
		// 5. ^(ASSIGN ID INT)
		GrammarAST optInt = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		optInt.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "p")));
		optInt.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "2")));
		opts.addChild(optInt);
		return opts;
	}

	private static QuietSourceGenTriggers runWalker(GrammarAST root, OutputModelController ctrl) {
		return new QuietSourceGenTriggers(new CommonTreeNodeStream(new GrammarASTAdaptor(), root), ctrl);
	}

	private static Grammar buildProcessedGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	/** Subclass capturing ANTLR 3 recognition errors without printing to stderr. */
	private static final class QuietSourceGenTriggers extends SourceGenTriggers {
		final List<String> errors = new ArrayList<String>();

		QuietSourceGenTriggers(TreeNodeStream input, OutputModelController controller) {
			super(input, controller);
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}
}
