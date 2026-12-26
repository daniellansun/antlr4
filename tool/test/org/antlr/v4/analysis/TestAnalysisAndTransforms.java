/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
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
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.STGroup;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link LeftRecursiveRuleAnalyzer},
 * {@link LeftRecursiveRuleTransformer}, {@link LeftRecursiveRuleAltInfo},
 * {@link LeftRecursionDetector}, {@link LeftFactoringRuleTransformer},
 * {@link AnalysisPipeline}, and {@link GrammarTransformPipeline}.
 */
public class TestAnalysisAndTransforms {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static LeftFactoringRuleTransformer makeLfTransformer(String grammarText, Map<String, Rule> outRules) {
		Tool tool = ToolTestSupport.newQuietTool(null);
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		RuleCollector rc = new RuleCollector(g);
		rc.process(root);
		for (Rule r : rc.rules.values()) {
			g.defineRule(r);
			outRules.put(r.name, r);
		}
		return new LeftFactoringRuleTransformer(root, outRules, g);
	}

	private static boolean hasMsg(List<ANTLRMessage> msgs, ErrorType type) {
		for (ANTLRMessage m : msgs) {
			if (m.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testLeftRecursiveRuleAnalyzerTransformerAndAltInfo() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		tool.log = true;

		String grammarText =
			"grammar LrAnal;\n" +
			"e returns [int v]\n" +
			"    : <assoc=left> e '+' e #add\n" +
			"    | <assoc=right> e '^' e #pow\n" +
			"    | e '?' e ':' e #ternary\n" +
			"    | '-' e #neg\n" +
			"    | e '++' #post\n" +
			"    | ID #id\n    ;\nID : [a-z]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		GrammarTransformPipeline.setGrammarPtr(g, root);
		RuleAST eAst = (RuleAST) root.getFirstChildWithType(ANTLRParser.RULES).getChild(0);

		// Unknown target fallback to Java, cache miss/hit, STGroup.verbose=true, and deferTemplates=true
		assertTrue(new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "UnknownTargetLang", false).rec_rule());
		ToolTestSupport.withSTFlags(new ToolTestSupport.ThrowingRunnable() {
			@Override
			public void run() throws Exception {
				STGroup.trackCreationEvents = false;
				STGroup.verbose = false;
				LeftRecursiveRuleAnalyzer a1 = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
				assertTrue(a1.rec_rule());
				assertNotNull(a1.getArtificialOpPrecRule());
				LeftRecursiveRuleAnalyzer a2 = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
				assertTrue(a2.rec_rule());
				assertNotNull(a2.getArtificialOpPrecRule());

				try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
					STGroup.verbose = true;
					LeftRecursiveRuleAnalyzer aVerbose = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
					assertTrue(aVerbose.rec_rule());
					assertNotNull(new Grammar("grammar LrV; e : e '+' e | ID ; ID : [a-z]+ ;", eq).getRule("e"));
					assertNotNull(std.out());
				}
				finally {
					STGroup.verbose = false;
				}
			}
		});

		LeftRecursiveRuleAnalyzer deferred = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", true);
		assertTrue(deferred.rec_rule());
		assertTrue(deferred.getArtificialOpPrecRule().contains("_prec("));
		tool.log = false;
		assertTrue(deferred.getArtificialOpPrecRule().contains("_prec("));
		tool.log = true;

		// Labeled recursive refs + setAltAssoc conflict/bogus + null/empty guards
		GrammarRootAST lblRoot = tool.parseGrammarFromString(
			"grammar LabeledLr; e : a=e '+' b+=e | c=sub '*' e | <assoc=right> e '^' e | ID ; sub : ID ; ID : [a-z]+ ;");
		Grammar gLbl = new Grammar(tool, lblRoot);
		GrammarTransformPipeline.setGrammarPtr(gLbl, lblRoot);
		RuleAST lblAst = (RuleAST) lblRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		LeftRecursiveRuleAnalyzer aLbl = new LeftRecursiveRuleAnalyzer(lblAst, tool, "e", "Java", false);
		assertTrue(aLbl.rec_rule() && aLbl.getArtificialOpPrecRule() != null);

		BlockAST blk = (BlockAST) eAst.getFirstChildWithType(ANTLRParser.BLOCK);
		AltAST altLeft = (AltAST) blk.getChild(0);
		AltAST altRight = (AltAST) blk.getChild(1);
		altLeft.g = g;
		altRight.g = g;
		deferred.setAltAssoc(altLeft, 1);
		deferred.setAltAssoc(altRight, 1);
		AltAST badAssoc = (AltAST) altLeft.dupTree();
		badAssoc.g = g;
		badAssoc.setOption("assoc", new GrammarAST(new CommonToken(ANTLRParser.ID, "bogus")));
		deferred.setAltAssoc(badAssoc, 9);
		assertFalse(eq.errors.isEmpty());

		assertNull(deferred.addPrecedenceArgToRules(null, 1));
		assertEquals("", deferred.text(null));
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(null, "e"));
		RuleAST noBlk = new RuleAST(ANTLRParser.RULE);
		noBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(noBlk, "e"));
		RuleAST emptyAltRule = new RuleAST(ANTLRParser.RULE);
		emptyAltRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		BlockAST eBlk = new BlockAST(ANTLRParser.BLOCK);
		eBlk.addChild(new AltAST(ANTLRParser.ALT));
		AltAST optsOnly = new AltAST(ANTLRParser.ALT);
		optsOnly.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		eBlk.addChild(optsOnly);
		AltAST lblTerm = new AltAST(ANTLRParser.ALT);
		GrammarAST assignTerm = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assignTerm.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		assignTerm.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		lblTerm.addChild(assignTerm);
		eBlk.addChild(lblTerm);
		AltAST lblOther = new AltAST(ANTLRParser.ALT);
		GrammarAST assignOther = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assignOther.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "y")));
		assignOther.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "other")));
		lblOther.addChild(assignOther);
		eBlk.addChild(lblOther);
		emptyAltRule.addChild(eBlk);
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(emptyAltRule, "e"));
		assertNull(deferred.stripLeftRecursion(((GrammarAST) blk.getChild(5)).dupTree()));

		// Wide token span (> 4096 tokens) hitting byTokenMap fallback in text() & indexAltSubtree()
		StringBuilder bigG = new StringBuilder("grammar BigSpan;\ne : e '+' e | ");
		for (int i = 0; i < 2200; i++) {
			if (i > 0) bigG.append(' ');
			bigG.append("ID");
		}
		bigG.append(" ;\nID : 'a' ;\n");
		GrammarRootAST bigRoot = tool.parseGrammarFromString(bigG.toString());
		Grammar bigGram = new Grammar(tool, bigRoot);
		GrammarTransformPipeline.setGrammarPtr(bigGram, bigRoot);
		RuleAST bigAst = (RuleAST) bigRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		LeftRecursiveRuleAnalyzer bigAnal = new LeftRecursiveRuleAnalyzer(bigAst, tool, "e", "Java", false);
		AltAST wideAlt = (AltAST) ((GrammarAST) bigAst.getFirstChildWithType(ANTLRParser.BLOCK)).getChild(1);
		assertTrue(wideAlt.getTokenStopIndex() - wideAlt.getTokenStartIndex() > 4096);
		assertTrue(bigAnal.rec_rule() && bigAnal.text(wideAlt).contains("ID") && bigAnal.getArtificialOpPrecRule() != null);

		// LeftRecursiveRuleAltInfo & ASSOC enum
		AltAST altNode = new AltAST(new CommonToken(1, "ALT"));
		LeftRecursiveRuleAltInfo info1 = new LeftRecursiveRuleAltInfo(1, "x");
		LeftRecursiveRuleAltInfo info2 = new LeftRecursiveRuleAltInfo(1, "x", "a", "b", false, altNode);
		assertEquals(1, info1.altNum);
		assertEquals("x", info1.altText);
		assertNotNull(info1.toString());
		assertEquals("a", info2.leftRecursiveRuleRefLabel);
		assertEquals("b", info2.altLabel);
		assertFalse(info2.isListLabel);
		assertEquals(altNode, info2.originalAltAST);
		assertNotNull(LeftRecursiveRuleAnalyzer.ASSOC.left);
		assertNotNull(LeftRecursiveRuleAnalyzer.ASSOC.right);

		// LeftRecursiveRuleTransformer edge paths: broken artificial rule, NONCONFORMING_LR_RULE with r.ast.g == null, ARG_ACTION != null
		int errBefore = eq.errors.size();
		LeftRecursiveRuleTransformer xform = new LeftRecursiveRuleTransformer(root, g.rules.values(), g);
		assertNull(xform.parseArtificialRule(g, "bad ::: ???"));
		assertTrue(eq.errors.size() > errBefore);

		GrammarRootAST nonConfRoot = tool.parseGrammarFromString("grammar NonConf; r : r | 'x' ;");
		Grammar nonConfG = new Grammar(tool, nonConfRoot);
		RuleAST rAst = (RuleAST) nonConfRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		rAst.g = null;
		LeftRecursiveRule badLr = new LeftRecursiveRule(nonConfG, "r", rAst);
		new LeftRecursiveRuleTransformer(nonConfRoot, Collections.<Rule>singletonList(badLr), nonConfG) {
			@Override public boolean translateLeftRecursiveRule(GrammarRootAST ast, LeftRecursiveRule r, String lang) { return false; }
		}.translateLeftRecursiveRules();
		assertTrue(hasMsg(eq.errors, ErrorType.NONCONFORMING_LR_RULE));

		GrammarRootAST argRoot = tool.parseGrammarFromString("grammar ArgLr; e : e '+' e | ID ; ID : [a-z]+ ;");
		Grammar argG = new Grammar(tool, argRoot);
		GrammarTransformPipeline.setGrammarPtr(argG, argRoot);
		RuleAST argRuleAst = (RuleAST) argRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		LeftRecursiveRule lrWithArg = new LeftRecursiveRule(argG, "e", argRuleAst);
		argG.defineRule(lrWithArg);
		new LeftRecursiveRuleTransformer(argRoot, Collections.<Rule>singletonList(lrWithArg), argG) {
			@Override public RuleAST parseArtificialRule(Grammar gArg, String ruleText) {
				return super.parseArtificialRule(gArg, ruleText.replaceFirst("^e\\b", "e[int _p]"));
			}
		}.translateLeftRecursiveRules();
		assertNotNull(lrWithArg.args.get("_p"));
	}

	@Test
	public void testLeftRecursionDetectorRolloverCyclesAndAnalysisPipeline() throws Exception {
		// 1. Mid-recursion rollover latching across sibling nullable rules
		Grammar gRoll = new Grammar(
			"grammar RolloverLR;\na : b c d | 'x' ;\nb : | 'b' ;\nc : | 'c' ;\nd : a | 'd' ;\n", SILENT);
		LeftRecursionDetector detRoll = new LeftRecursionDetector(gRoll, gRoll.atn);
		LeftRecursionDetector.StampContext rollCtx = new LeftRecursionDetector.StampContext(
			gRoll.atn.states.size(), gRoll.atn.ruleToStartState.length);
		Arrays.fill(rollCtx.stateStamp, 1);
		rollCtx.stamp = -2;
		detRoll.checkWithStampContext(rollCtx);
		assertFalse(detRoll.listOfRecursiveCycles.isEmpty());
		assertFalse(rollCtx.wrapped);
		assertTrue(rollCtx.stamp >= 1);

		// 2. Subclass legacy check(), StampContext API transitions, tiny state/rule arrays, self-loop, addRulesToCycle, foreign state
		Grammar g = new Grammar("grammar LrDet;\na : b 'x' | c ;\nb : ;\nc : a 'y' | 'z' ;\n", SILENT);
		LeftRecursionDetector subDet = new LeftRecursionDetector(g, g.atn) { };
		subDet.check();
		assertFalse(subDet.listOfRecursiveCycles.isEmpty());

		LeftRecursionDetector det = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext ctx = new LeftRecursionDetector.StampContext(g.atn.states.size(), g.atn.ruleToStartState.length);
		ctx.stamp = -2;
		assertEquals(-1, ctx.nextTopLevelStamp());
		assertEquals(0, ctx.nextChildStamp());
		assertTrue(ctx.wrapped);
		assertEquals(0, ctx.nextChildStamp());
		assertEquals(1, ctx.nextTopLevelStamp());
		assertFalse(ctx.wrapped);

		det.checkWithStampContext(new LeftRecursionDetector.StampContext(g.atn.states.size(), 1));
		assertFalse(det.listOfRecursiveCycles.isEmpty());
		LeftRecursionDetector detSmall = new LeftRecursionDetector(g, g.atn);
		detSmall.checkWithStampContext(new LeftRecursionDetector.StampContext(1, g.atn.ruleToStartState.length));
		assertFalse(detSmall.listOfRecursiveCycles.isEmpty());

		BasicState loopState = new BasicState();
		loopState.addTransition(new EpsilonTransition(loopState));
		assertFalse(det.check(g.getRule("a"), loopState, new HashSet<ATNState>()));

		// Mutual cycle with tiny ruleActive + foreign negative state + separate cycles in addRulesToCycle
		Grammar gMut = new Grammar("grammar LrMut;\na : b 'x' ;\nb : c 'y' | 'z' ;\nc : b 'w' | 'k' ;\nd : 'm' ;\n", SILENT);
		LeftRecursionDetector mutDet = new LeftRecursionDetector(gMut, gMut.atn);
		mutDet.checkWithStampContext(new LeftRecursionDetector.StampContext(gMut.atn.states.size(), 1));
		assertFalse(mutDet.listOfRecursiveCycles.isEmpty());

		LeftRecursionDetector cDet = new LeftRecursionDetector(gMut, gMut.atn);
		cDet.addRulesToCycle(gMut.getRule("a"), gMut.getRule("b"));
		cDet.addRulesToCycle(gMut.getRule("a"), gMut.getRule("c"));
		assertEquals(1, cDet.listOfRecursiveCycles.size());
		LeftRecursionDetector twoCycles = new LeftRecursionDetector(gMut, gMut.atn);
		twoCycles.addRulesToCycle(gMut.getRule("a"), gMut.getRule("b"));
		twoCycles.addRulesToCycle(gMut.getRule("c"), gMut.getRule("d"));
		assertEquals(2, twoCycles.listOfRecursiveCycles.size());

		ATN negAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = new RuleStartState();
		rs0.ruleIndex = 0;
		RuleStopState st0 = new RuleStopState();
		st0.ruleIndex = 0;
		rs0.stopState = st0;
		BasicState foreign = new BasicState();
		foreign.ruleIndex = 99;
		foreign.stateNumber = -1;
		negAtn.addState(rs0);
		negAtn.addState(st0);
		rs0.addTransition(new EpsilonTransition(foreign));
		foreign.addTransition(new EpsilonTransition(st0));
		negAtn.ruleToStartState = new RuleStartState[] { rs0 };
		negAtn.ruleToStopState = new RuleStopState[] { st0 };
		LeftRecursionDetector negDet = new LeftRecursionDetector(gMut, negAtn);
		negDet.checkWithStampContext(new LeftRecursionDetector.StampContext(4, 0));
		assertTrue(negDet.listOfRecursiveCycles.isEmpty());
	}

	@Test
	public void testAnalysisPipelineExitLookaheadAndSyntheticAtnLoopGuards() throws Exception {
		// AnalysisPipeline exit-lookahead & loop guard cases (grammar + synthetic ATN)
		Grammar gMulti = new Grammar(
			"grammar MultiOpt;\n" +
			"s : ('a' | 'b')? {true}? ;\nt : ('a' | EOF)? {true}? ;\nu : ('a' | 'b')+ {true}? ;\nv : ('a' | 'b')* {true}? ;\n" +
			"w : ('a')? 'b' ;\nx : ('a')* 'b' ;\nz : ('a' 'x' | 'b' 'y')? 'c' ;\n", SILENT);
		new AnalysisPipeline(gMulti).process();
		assertFalse(gMulti.decisionLOOK.isEmpty());

		Grammar gSyn = new Grammar("grammar SynAnal; s : 'a' ;", SILENT);
		ATN syn = new ATN(ATNType.PARSER, 10);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;
		BasicState deadEnd = new BasicState();
		deadEnd.ruleIndex = 0;
		syn.addState(start);
		syn.addState(stop);
		syn.addState(deadEnd);
		syn.ruleToStartState = new RuleStartState[] { start };
		syn.ruleToStopState = new RuleStopState[] { stop };

		// Non-StarBlock / Non-PlusBlock, 2-transition StarBlock / PlusBlock, multi-alt optional (EOF alt, nil exit -> add EOF, epsilon alt)
		StarLoopEntryState se1 = new StarLoopEntryState();
		se1.ruleIndex = 0;
		BasicState b1 = new BasicState();
		b1.ruleIndex = 0;
		BasicState p1 = new BasicState();
		p1.ruleIndex = 0;
		syn.addState(se1);
		syn.addState(b1);
		syn.addState(p1);
		syn.defineDecisionState(se1);
		se1.addTransition(new EpsilonTransition(b1));
		se1.addTransition(new EpsilonTransition(p1));
		b1.addTransition(new AtomTransition(stop, 1));
		p1.addTransition(new PredicateTransition(stop, 0, 0, true));

		PlusLoopbackState pl1 = new PlusLoopbackState();
		pl1.ruleIndex = 0;
		BasicState b2 = new BasicState();
		b2.ruleIndex = 0;
		BasicState p2 = new BasicState();
		p2.ruleIndex = 0;
		syn.addState(pl1);
		syn.addState(b2);
		syn.addState(p2);
		syn.defineDecisionState(pl1);
		pl1.addTransition(new EpsilonTransition(b2));
		pl1.addTransition(new EpsilonTransition(p2));
		b2.addTransition(new AtomTransition(stop, 1));
		p2.addTransition(new PredicateTransition(stop, 0, 0, true));

		StarLoopEntryState se2 = new StarLoopEntryState();
		se2.ruleIndex = 0;
		StarBlockStartState sb2 = new StarBlockStartState();
		sb2.ruleIndex = 0;
		BasicState sa1 = new BasicState();
		sa1.ruleIndex = 0;
		BasicState sa2 = new BasicState();
		sa2.ruleIndex = 0;
		BasicState sx = new BasicState();
		sx.ruleIndex = 0;
		syn.addState(se2);
		syn.addState(sb2);
		syn.addState(sa1);
		syn.addState(sa2);
		syn.addState(sx);
		syn.defineDecisionState(se2);
		se2.addTransition(new EpsilonTransition(sb2));
		se2.addTransition(new EpsilonTransition(sx));
		sb2.addTransition(new EpsilonTransition(sa1));
		sb2.addTransition(new EpsilonTransition(sa2));
		sa1.addTransition(new AtomTransition(stop, 1));
		sa2.addTransition(new AtomTransition(stop, 2));
		sx.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		PlusLoopbackState pl2 = new PlusLoopbackState();
		pl2.ruleIndex = 0;
		PlusBlockStartState pb2 = new PlusBlockStartState();
		pb2.ruleIndex = 0;
		BasicState pa1 = new BasicState();
		pa1.ruleIndex = 0;
		BasicState pa2 = new BasicState();
		pa2.ruleIndex = 0;
		BasicState px = new BasicState();
		px.ruleIndex = 0;
		syn.addState(pl2);
		syn.addState(pb2);
		syn.addState(pa1);
		syn.addState(pa2);
		syn.addState(px);
		syn.defineDecisionState(pl2);
		pl2.addTransition(new EpsilonTransition(pb2));
		pl2.addTransition(new EpsilonTransition(px));
		pb2.addTransition(new EpsilonTransition(pa1));
		pb2.addTransition(new EpsilonTransition(pa2));
		pa1.addTransition(new AtomTransition(stop, 1));
		pa2.addTransition(new AtomTransition(stop, 2));
		px.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		// 3 BasicBlockStartState multi-alt optionals: (1, EOF)->stop, (1, 2)->deadEnd (exitLook.isNil()), (eps, 1)->deadEnd
		int[][] bssModes = { { 1, Token.EOF, 0 }, { 1, 2, 1 }, { 0, 1, 1 } };
		for (int[] bm : bssModes) {
			BasicBlockStartState bss = new BasicBlockStartState();
			bss.ruleIndex = 0;
			BlockEndState bend = new BlockEndState();
			bend.ruleIndex = 0;
			bss.endState = bend;
			BasicState a0 = new BasicState();
			a0.ruleIndex = 0;
			BasicState a1 = new BasicState();
			a1.ruleIndex = 0;
			syn.addState(bss);
			syn.addState(bend);
			syn.addState(a0);
			syn.addState(a1);
			syn.defineDecisionState(bss);
			bss.addTransition(new EpsilonTransition(a0));
			bss.addTransition(new EpsilonTransition(a1));
			bss.addTransition(new EpsilonTransition(bend));
			a0.addTransition(bm[0] == 0 ? new EpsilonTransition(bend) : new AtomTransition(bend, bm[0]));
			a1.addTransition(new AtomTransition(bend, bm[1]));
			bend.addTransition(new PredicateTransition(bm[2] == 0 ? stop : deadEnd, 0, 0, true));
		}
		// Single-alt BasicBlockStartState (nAlts==1), 2-alt (pred/null alt0 + eps alt0), and 3-alt non-optional with pred alt2
		BasicBlockStartState bss1 = new BasicBlockStartState();
		bss1.ruleIndex = 0;
		BlockEndState bend1 = new BlockEndState();
		bend1.ruleIndex = 0;
		bss1.endState = bend1;
		BasicState a1Only = new BasicState();
		a1Only.ruleIndex = 0;
		syn.addState(bss1);
		syn.addState(bend1);
		syn.addState(a1Only);
		syn.defineDecisionState(bss1);
		bss1.addTransition(new EpsilonTransition(a1Only));
		a1Only.addTransition(new AtomTransition(bend1, 1));
		bend1.addTransition(new EpsilonTransition(stop));

		BasicBlockStartState bssPred0 = new BasicBlockStartState();
		bssPred0.ruleIndex = 0;
		BlockEndState bendP0 = new BlockEndState();
		bendP0.ruleIndex = 0;
		bssPred0.endState = bendP0;
		BasicState bp0 = new BasicState();
		bp0.ruleIndex = 0;
		syn.addState(bssPred0);
		syn.addState(bendP0);
		syn.addState(bp0);
		syn.defineDecisionState(bssPred0);
		bssPred0.addTransition(new EpsilonTransition(bp0));
		bssPred0.addTransition(new EpsilonTransition(bendP0));
		bp0.addTransition(new PredicateTransition(bendP0, 0, 0, true));
		bendP0.addTransition(new PredicateTransition(stop, 0, 0, true));

		BasicBlockStartState bssEps0 = new BasicBlockStartState();
		bssEps0.ruleIndex = 0;
		BlockEndState bendE0 = new BlockEndState();
		bendE0.ruleIndex = 0;
		bssEps0.endState = bendE0;
		BasicState be0 = new BasicState();
		be0.ruleIndex = 0;
		syn.addState(bssEps0);
		syn.addState(bendE0);
		syn.addState(be0);
		syn.defineDecisionState(bssEps0);
		bssEps0.addTransition(new EpsilonTransition(be0));
		bssEps0.addTransition(new EpsilonTransition(bendE0));
		be0.addTransition(new EpsilonTransition(bendE0));
		bendE0.addTransition(new PredicateTransition(stop, 0, 0, true));

		BasicBlockStartState bss3NonOpt = new BasicBlockStartState();
		bss3NonOpt.ruleIndex = 0;
		BlockEndState bend3 = new BlockEndState();
		bend3.ruleIndex = 0;
		bss3NonOpt.endState = bend3;
		BasicState c0 = new BasicState();
		c0.ruleIndex = 0;
		BasicState c1 = new BasicState();
		c1.ruleIndex = 0;
		BasicState c2 = new BasicState();
		c2.ruleIndex = 0;
		syn.addState(bss3NonOpt);
		syn.addState(bend3);
		syn.addState(c0);
		syn.addState(c1);
		syn.addState(c2);
		syn.defineDecisionState(bss3NonOpt);
		bss3NonOpt.addTransition(new EpsilonTransition(c0));
		bss3NonOpt.addTransition(new EpsilonTransition(c1));
		bss3NonOpt.addTransition(new EpsilonTransition(c2));
		c0.addTransition(new AtomTransition(bend3, 1));
		c1.addTransition(new AtomTransition(bend3, 2));
		c2.addTransition(new PredicateTransition(bend3, 0, 0, true));
		bend3.addTransition(new EpsilonTransition(stop));

		start.addTransition(new EpsilonTransition(se1));
		gSyn.atn = syn;
		new AnalysisPipeline(gSyn).process();
		assertEquals(11, gSyn.decisionLOOK.size());
	}

	@Test
	public void testLeftFactoringRuleTransformerGuardsAndExpansion() throws Exception {
		Logger lfLog = Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		Level prevLevel = lfLog.getLevel();
		lfLog.setLevel(Level.SEVERE);
		try {
			// 1. Guards, quantifier expansion, suppressAccessor, cycles, labeled refs, 3-alt combined prefix
			String g1 =
				"grammar LfGuards;\nstart @leftfactor { , fact , }\n" +
				" : fact 'p1' | fact 'p2' | fact 'p3' | fact? 'a' | fact* 'b' | fact+? 'c' | fact? | fact* | (<assoc=right> fact) 'd' | x=fact " +
					"'e' | (fact | 'q')? 'f' | (fact 'm')? 'g' | fact+ 'h' | cyc1 'i' | 'z' ;\n" +
				"cyc1 : cyc2 '1' | '2' ;\ncyc2 : cyc1 '3' | fact '4' ;\n" +
				"fact options { suppressAccessor = true; } : ID ;\nwithArg[int k] : ID ;\nemptyArg[] : ID ;\nID : [a-z]+ ;\n";
			Map<String, Rule> rules = new HashMap<String, Rule>();
			LeftFactoringRuleTransformer t = makeLfTransformer(g1, rules);
			t.translateLeftFactoredRules();
			assertNotNull(rules.get("start"));

			Rule rStart = rules.get("start");
			for (String txt : new String[] { "fact", null, "", "{", "{}", "{fact", " , " }) {
				rStart.namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, new ActionAST(new CommonToken(ANTLRParser.ACTION, txt)));
				t.translateLeftFactoredRules();
			}
			Rule emptyArg = rules.get("emptyArg");
			emptyArg.args = new AttributeDict();
			rStart.namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{emptyArg}")));
			t.translateLeftFactoredRules();

			rStart.namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{withArg}")));
			try {
				t.translateLeftFactoredRules();
				fail();
			}
			catch (UnsupportedOperationException expected) { assertTrue(expected.getMessage().contains("arguments")); }

			// Direct method guards
			assertNull(t.expandOptionalQuantifiersForAlt(new AltAST(ANTLRParser.ALT)));
			BlockAST blkEmpty = new BlockAST(ANTLRParser.BLOCK);
			blkEmpty.addChild(new AltAST(ANTLRParser.ALT));
			assertFalse(t.expandOptionalQuantifiersForBlock(blkEmpty, false));
			assertFalse(t.translateLeftFactoredDecision(blkEmpty, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, true));

			RuleAST orphanRule = new RuleAST(ANTLRParser.RULE);
			orphanRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "notInMap")));
			BlockAST orphanBlk = new BlockAST(ANTLRParser.BLOCK);
			AltAST okAlt = new AltAST(ANTLRParser.ALT);
			okAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			orphanBlk.addChild(okAlt);
			orphanRule.addChild(orphanBlk);
			assertTrue(t.expandOptionalQuantifiersForBlock(orphanBlk, false));

			AltAST epsAlt = new AltAST(ANTLRParser.ALT);
			epsAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
			try {
				t.translateLeftFactoredAlternative(epsAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, true);
				fail();
			}
			catch (IllegalArgumentException expected) { }
			try {
				t.translateLeftFactoredAlternative(epsAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, false);
				fail();
			}
			catch (IllegalArgumentException expected) { }
			assertSame(epsAlt, t.translateLeftFactoredAlternative(epsAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, false));
			assertNull(t.translateLeftFactoredAlternative(epsAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

			RuleRefAST factRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact"));
			try {
				t.translateLeftFactoredElement(factRef, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, true);
				fail();
			}
			catch (IllegalArgumentException expected) { }
			try {
				t.translateLeftFactoredElement(factRef, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, true);
				fail();
			}
			catch (UnsupportedOperationException expected) { }
			try {
				t.translateLeftFactoredElement(factRef, "withArg", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true);
				fail();
			}
			catch (UnsupportedOperationException expected) { }
			assertNotNull(t.translateLeftFactoredElement(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "unknownFact")), "unknownFact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

			emptyArg.args.add(new Attribute("p"));
			RuleRefAST argRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "emptyArg"));
			try {
				t.translateLeftFactoredElement(argRef, "emptyArg", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, false);
				fail();
			}
			catch (UnsupportedOperationException expected) { }
			try {
				t.translateLeftFactoredElement(argRef.dupTree(), "emptyArg", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, false);
				fail();
			}
			catch (UnsupportedOperationException expected) { }

			GrammarAST assign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
			assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "lbl")));
			assign.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNull(t.translateLeftFactoredElement(assign, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

			PlusBlockAST ngPlus = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"),
				new CommonToken(ANTLRParser.QUESTION, "?"));
			ngPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNotNull(t.translateLeftFactoredElement(ngPlus, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
			PlusBlockAST gPlus = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
			gPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNotNull(t.translateLeftFactoredElement(gPlus, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
			GrammarAST plainPlus = new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"));
			plainPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNotNull(t.translateLeftFactoredElement(plainPlus, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

			// Unwrap / two-alt / non-BLOCK OPTIONAL branches
			BlockAST nonAltBlk = new BlockAST(ANTLRParser.BLOCK);
			nonAltBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
			assertNull(t.translateLeftFactoredElement(nonAltBlk, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
			BlockAST twoAlt = new BlockAST(ANTLRParser.BLOCK);
			AltAST ba1 = new AltAST(ANTLRParser.ALT);
			ba1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			ba1.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'1'")));
			AltAST ba2 = new AltAST(ANTLRParser.ALT);
			ba2.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			ba2.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'2'")));
			twoAlt.addChild(ba1);
			twoAlt.addChild(ba2);
			assertNotNull(t.translateLeftFactoredElement(twoAlt.dupTree(), "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
			GrammarAST fTwo = t.translateLeftFactoredElement(twoAlt, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true);
			assertTrue(fTwo == null || fTwo.isNil());

			AltAST optNonBlk = new AltAST(ANTLRParser.ALT);
			GrammarAST opt1 = new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?"));
			opt1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			optNonBlk.addChild(opt1);
			assertNotNull(t.expandOptionalQuantifiersForAlt(optNonBlk));
			AltAST optWeird = new AltAST(ANTLRParser.ALT);
			GrammarAST opt2 = new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?"));
			opt2.addChild(nonAltBlk.dupTree());
			optWeird.addChild(opt2);
			assertNotNull(t.expandOptionalQuantifiersForAlt(optWeird));

			BlockAST eoSole = new BlockAST(ANTLRParser.BLOCK);
			AltAST eoAlt = new AltAST(ANTLRParser.ALT);
			eoAlt.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
			eoAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			eoSole.addChild(eoAlt);
			assertNull(t.translateLeftFactoredElement(eoSole, "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
			assertNull(t.translateLeftFactoredElement(blkEmpty.dupTree(), "fact", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

			// Defensive IllegalStateException when PARTIAL_UNFACTORED fails
			Map<String, Rule> rules2 = new HashMap<String, Rule>();
			LeftFactoringRuleTransformer base2 = makeLfTransformer("grammar LfBad; a : fact 'x' | 'y'; fact : ID; ID : 'a';", rules2);
			LeftFactoringRuleTransformer failUnf = new LeftFactoringRuleTransformer(base2._ast, rules2, base2._g) {
				@Override protected boolean translateLeftFactoredDecision(GrammarAST b, String f, boolean v, DecisionFactorMode m, boolean inc) {
					return m != DecisionFactorMode.PARTIAL_UNFACTORED && super.translateLeftFactoredDecision(b, f, v, m, inc);
				}
			};
			try {
				failUnf.createLeftFactoredRuleVariant(rules2.get("a"), "fact");
				fail();
			}
			catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("unfactored")); }
		}
		finally {
			lfLog.setLevel(prevLevel);
		}
	}

	@Test
	public void testGrammarTransformPipelineHelpersAndImports() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);
		GrammarRootAST root = tool.parseGrammarFromString(
			"grammar Gtp;\noptions { superClass=Base; tokenVocab=V; }\ntokens { FOO }\n" +
			"@header {}\n@members { int i; }\n@lexer::header {}\n@lexer::members { int j; }\n" +
			"a : FOO ID ('x' | 'y' | 'if') | b ;\nb : 'z' ;\nIF : 'if' ;\nID : [a-z]+ ;\nWS : [ \\n]+ -> skip ;\n");
		assertNotNull(root.getOptionString("superClass"));
		root.setOption("language", new GrammarAST(new CommonToken(1, "Java")));
		assertEquals("Java", root.getOptionString("language"));
		assertNotNull(root.dupNode());

		RuleAST optsRule = new RuleAST(new CommonToken(1, "opts"));
		optsRule.setOption("foo", new GrammarAST(new CommonToken(2, "bar")));
		assertEquals(1, optsRule.getNumberOfOptions());
		assertEquals("bar", optsRule.getOptionString("foo"));
		assertNotNull(optsRule.dupNode());

		Grammar g = new Grammar(tool, root);
		GrammarTransformPipeline base = new GrammarTransformPipeline(g, tool);
		g.ast = null;
		base.process();
		g.ast = root;
		base.expandParameterizedLoops(null);
		GrammarTransformPipeline.setGrammarPtr(g, null);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, null);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, new GrammarAST(ANTLRParser.ID));

		final List<Integer> expanded = new ArrayList<Integer>();
		GrammarTransformPipeline sub = new GrammarTransformPipeline(g, tool) {
			@Override public GrammarAST expandParameterizedLoop(GrammarAST t) {
				expanded.add(t.getType());
				return super.expandParameterizedLoop(t);
			}
		};
		GrammarAST tree3 = new GrammarAST(ANTLRParser.BLOCK);
		tree3.addChild(new GrammarAST(new CommonToken(3, "TYPE3")));
		tree3.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		sub.expandParameterizedLoops(tree3);
		assertEquals(Collections.singletonList(3), expanded);

		for (String idx : new String[] { "99999", "-1" }) {
			TerminalAST tNode = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
			tNode.setOption(LeftRecursiveRuleTransformer.TOKENINDEX_OPTION_NAME, new GrammarAST(new CommonToken(ANTLRParser.INT, idx)));
			tNode.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
			GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, tNode);
		}
		g.ast = null;
		TerminalAST tNullAst = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		tNullAst.setOption(LeftRecursiveRuleTransformer.TOKENINDEX_OPTION_NAME, new GrammarAST(new CommonToken(ANTLRParser.INT, "5")));
		tNullAst.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, tNullAst);
		assertEquals(5, tNullAst.getTokenStartIndex());
		g.ast = root;

		GrammarRootAST noRulesRoot = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), root.tokenStream);
		noRulesRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "NoRules")));
		assertNotNull(new GrammarTransformPipeline(new Grammar(tool, noRulesRoot), tool).extractImplicitLexer(new Grammar(tool, noRulesRoot)));
		// No parser string literals (newLitRules == null) and no lexer rules at all (return null)
		GrammarRootAST noLitRoot = tool.parseGrammarFromString("grammar NoLit; a : ID ; ID : [a-z]+ ;");
		Grammar noLitG = new Grammar(tool, noLitRoot);
		assertNotNull(new GrammarTransformPipeline(noLitG, tool).extractImplicitLexer(noLitG));
		GrammarRootAST noLexRoot = tool.parseGrammarFromString("grammar NoLex; a : b ; b : ;");
		Grammar noLexG = new Grammar(tool, noLexRoot);
		assertNull(new GrammarTransformPipeline(noLexG, tool).extractImplicitLexer(noLexG));
		base.process();
		tool.process(g, false);
		assertNotNull(g.implicitLexer);

		// Imported delegate lexer actions, modes, and options
		File dir = tmp.getRoot();
		ToolTestSupport.writeUtf8(dir, "DelLex.g4",
			"lexer grammar DelLex;\noptions { caseInsensitive = true; }\n@members { int d = 1; }\n" +
			"D1 : 'd' ;\nmode SHARED_M;\nSM_IMP : 's' ;\nSM_OVR : 'o' ;\n" +
			"mode ONLY_OVR_M;\nOVR_RULE : 'v' ;\nmode NEW_M;\nNM_RULE : 'n' ;\n");
		File rootFile = ToolTestSupport.writeUtf8(dir, "RootLex.g4",
			"lexer grammar RootLex;\noptions { caseInsensitive = false; }\nimport DelLex;\n" +
			"@members { int r1 = 1; }\n@members { int r2 = 2; }\nR1 : 'r' ;\nOVR_RULE : 'v2' ;\n" +
			"mode SHARED_M;\nSM_OVR : 'o2' ;\n");
		ErrorQueue impEq = new ErrorQueue();
		Tool impTool = ToolTestSupport.newQuietTool(impEq, "-lib", dir.getAbsolutePath(), rootFile.getAbsolutePath());
		assertNotNull(impTool.loadGrammar(rootFile.getAbsolutePath()));
		assertTrue(hasMsg(impEq.errors, ErrorType.ACTION_REDEFINITION));
		assertTrue(hasMsg(impEq.warnings, ErrorType.OPTIONS_IN_DELEGATE));

		File matchFile = ToolTestSupport.writeUtf8(dir, "RootLexMatch.g4",
			"lexer grammar RootLexMatch;\noptions { caseInsensitive = true; }\nimport DelLex;\nR1 : 'r' ;\n");
		ErrorQueue matchEq = new ErrorQueue();
		assertNotNull(ToolTestSupport.newQuietTool(matchEq, "-lib", dir.getAbsolutePath(), matchFile.getAbsolutePath())
			.loadGrammar(matchFile.getAbsolutePath()));
		assertFalse(hasMsg(matchEq.warnings, ErrorType.OPTIONS_IN_DELEGATE));
	}

	@Test
	public void testEmptyExitPredChannelMergeScopeAssertAndTokenVocabEdges() throws Exception {
		Grammar gEmpty = new Grammar(
			"grammar EmptyExit;\ns : A* dead ;\nemptyBodyPred : A | dead ;\n" +
			"emptyBodyCtx : A | deadCtx[true] ;\nemptyExitCtx : A* deadCtx[true] ;\n" +
			"dead : {false}? ~(A | B) ;\ndeadCtx[boolean ok] : {$ok}? ~(A | B) ;\nA : 'a' ; B : 'b' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		gEmpty.tool.process(gEmpty, false);
		assertNotNull(gEmpty.decisionLOOK);

		java.io.File dir = ToolTestSupport.newTempDir("analysis-edges");
		try {
			ToolTestSupport.writeUtf8(dir, "ImpCh.g4",
				"lexer grammar ImpCh;\nchannels { SHARED, IMPCH }\nB : 'b' ;\n");
			java.io.File rootCh = ToolTestSupport.writeUtf8(dir, "RootCh.g4",
				"lexer grammar RootCh;\nchannels { ROOTCH, SHARED }\nimport ImpCh;\nA : 'a' ;\n");
			ErrorQueue eqCh = new ErrorQueue();
			Tool tCh = ToolTestSupport.newQuietTool(eqCh, "-lib", dir.getAbsolutePath(), rootCh.getAbsolutePath());
			Grammar gCh = tCh.loadGrammar(rootCh.getAbsolutePath());
			tCh.process(gCh, false);
			assertTrue(gCh.channelNameToValueMap.containsKey("IMPCH"));

			ActionAST act = new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int x"));
			try {
				org.antlr.v4.parse.ScopeParser.parseTypedArgList(act, "int x, List<String> ys", gEmpty);
			}
			catch (AssertionError expected) {
				assertNotNull(expected.getMessage());
			}

			ToolTestSupport.writeUtf8(dir, "MixTok.tokens", "\nBADLINE\nA=1\n");
			java.io.File useMix = ToolTestSupport.writeUtf8(dir, "UseMix.g4",
				"parser grammar UseMix;\noptions { tokenVocab = MixTok; }\ns : A ;\n");
			ErrorQueue eqMix = new ErrorQueue();
			Tool tMix = ToolTestSupport.newQuietTool(eqMix, "-lib", dir.getAbsolutePath(), useMix.getAbsolutePath());
			Grammar gMix = tMix.loadGrammar(useMix.getAbsolutePath());
			tMix.process(gMix, false);
			assertFalse(eqMix.errors.isEmpty());

			java.io.File cmdVoc = ToolTestSupport.writeUtf8(dir, "CmdVoc.g4",
				"parser grammar CmdVoc;\noptions { tokenVocab = InTreeName; }\ns : A ;\n");
			ErrorQueue eqCmd = new ErrorQueue();
			Tool tCmd = ToolTestSupport.newQuietTool(eqCmd, "-lib", dir.getAbsolutePath(), "-DtokenVocab=CmdMissing", cmdVoc.getAbsolutePath());
			Grammar gCmd = tCmd.loadGrammar(cmdVoc.getAbsolutePath());
			tCmd.process(gCmd, false);
			assertTrue(hasMsg(eqCmd.errors, ErrorType.CANNOT_FIND_TOKENS_FILE_GIVEN_ON_CMDLINE));
		}
		finally {
			ToolTestSupport.deleteRecursively(dir);
		}
	}
}
