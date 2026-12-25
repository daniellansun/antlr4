/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.gui.Interpreter;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and edge-case coverage tests for {@link Grammar},
 * {@link GrammarLexerAliasExtractor}, {@link GrammarTransformPipeline},
 * {@link GrammarParserInterpreter}, {@link Alternative}, {@link Rule},
 * {@link DOTGenerator}, and {@link Interpreter}.
 */
public class TestCovIter2ToolCoreToolAndGuiBranches {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	@Test
	public void testAlternativeRuleDotGeneratorAndGrammarBranches() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar AltRuleBr;\n" +
			"start : sub lbl=sub t=ID ts+=ID rs+=sub ;\n" +
			"sub : ID ;\n" +
			"ID : [a-z]+ ;\n",
			listener);
		Rule start = g.getRule("start");
		Alternative alt = start.alt[1];

		// Alternative L67, L69, L99, L133-134:
		// - resolvesToAttributeDict on rule ref, RULE_LABEL, TOKEN_LIST_LABEL (false), RULE_LIST_LABEL (false)
		assertTrue(alt.resolvesToAttributeDict("sub", null));
		assertTrue(alt.resolvesToAttributeDict("lbl", null));
		assertFalse(alt.resolvesToAttributeDict("ts", null));
		assertFalse(alt.resolvesToAttributeDict("rs", null));
		assertFalse(alt.resolvesToAttributeDict("missing", null));

		// - resolveToAttribute(x, y, node) on TOKEN_LIST_LABEL hits scope == null (L99!)
		assertNull(alt.resolveToAttribute("ts", "text", null));
		assertNull(alt.resolveToAttribute("rs", "text", null));

		// - resolveToRule on RULE_LABEL (L134!), on ruleRef, on TOKEN_LABEL (false), on missing
		assertEquals(g.getRule("sub"), alt.resolveToRule("lbl"));
		assertEquals(g.getRule("sub"), alt.resolveToRule("sub"));
		assertNull(alt.resolveToRule("t"));
		assertNull(alt.resolveToRule("missing"));

		// Rule.getBaseContext with empty baseContext field & optionBaseContext (L153-162) & resolveToRule (L349)
		assertEquals(g.getRule("sub"), start.resolveToRule("lbl"));
		assertNull(start.resolveToRule("t"));
		Rule sub = g.getRule("sub");
		sub.setBaseContext("");
		assertEquals("sub", sub.getBaseContext());
		sub.setBaseContext("custom");
		assertEquals("custom", sub.getBaseContext());

		// DOTGenerator with grammar == null covers every `else if (grammar != null)` false branch (L113, L135, L269, L277, L286)
		DOTGenerator nullGDot = new DOTGenerator(null);
		BasicState s1 = new BasicState(); s1.stateNumber = 1;
		BasicState s2 = new BasicState(); s2.stateNumber = 2;
		BasicState s3 = new BasicState(); s3.stateNumber = 3;
		BasicState s4 = new BasicState(); s4.stateNumber = 4;
		s1.addTransition(new AtomTransition(s2, 1));
		s2.addTransition(new SetTransition(s3, IntervalSet.of(1, 2)));
		s3.addTransition(new RangeTransition(s4, 1, 5));
		String atnDot = nullGDot.getDOT(s1, new String[] { "r" }, false);
		assertTrue(atnDot.contains("s1"));

		Grammar gDec = new Grammar("grammar DotNullG; r : 'a' 'x' | 'b' 'y' ;", listener);
		DFA dfa = new DFA(gDec.atn.getDecisionState(0), 0);
		ATNConfigSet cfg = new ATNConfigSet();
		cfg.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL));
		DFAState d0 = new DFAState(dfa, cfg);
		d0.stateNumber = 0;
		d0.setTarget(1, d0);
		dfa.s0.set(d0);
		dfa.states.put(d0, d0);
		assertTrue(nullGDot.getDOT(dfa, false).contains("s0"));

		// Grammar token display / name / channel edge branches (out-of-bounds ttype, negative ttype, lexer vs parser)
		assertNotNull(g.getTokenDisplayName(-5));
		assertNotNull(g.getTokenDisplayName(9999));
		assertNotNull(g.getTokenName(-5));
		assertNotNull(g.getTokenName(9999));
		LexerGrammar lg = new LexerGrammar("lexer grammar LexTokBr; A : 'a' ;", listener);
		assertNotNull(lg.getTokenDisplayName(1));
		assertNotNull(lg.getTokenDisplayName(-1));
		assertNotNull(lg.getTokenName(1));
		assertNotNull(lg.getTokenName(9999));

		// Grammar.defineTokenName / defineChannelName duplicate & out-of-range branches
		g.defineChannelName("CH_DUP", 2);
		g.defineChannelName("CH_DUP", 2);
		assertEquals(Integer.valueOf(2), g.channelNameToValueMap.get("CH_DUP"));
		g.defineChannelName("CH_INRANGE", 1);
		assertEquals("CH_INRANGE", g.channelValueToNameList.get(1));

		// Grammar.undefineRule guard branches (r.index < 0, >= size, slot mismatch)
		Rule bogusRule = new Rule(g, "bogus", null, 1);
		bogusRule.index = -1;
		assertFalse(g.undefineRule(bogusRule));
		bogusRule.index = 9999;
		assertFalse(g.undefineRule(bogusRule));
		bogusRule.index = 0;
		assertFalse(g.undefineRule(bogusRule));

		// Grammar.setNodeOptions with 0 children on node & 0 children on options (L1291)
		Grammar.setNodeOptions(new TerminalAST(new CommonToken(ANTLRParser.ID, "x")), node(ANTLRParser.OPTIONS, "OPTIONS"));
		TerminalAST hasKid = new TerminalAST(new CommonToken(ANTLRParser.ID, "x"));
		hasKid.addChild(node(ANTLRParser.ID, "c"));
		Grammar.setNodeOptions(hasKid, node(ANTLRParser.OPTIONS, "OPTIONS"));

		// Cyclic grammar import exercises Grammar.loadImportedGrammars visiting.add(this.name) == false (L422)
		// and GrammarTransformPipeline lexer modes merging (L318, L325, L326) + actions merging (L255, L259)
		File dir = tmp.getRoot();
		File cycA = new File(dir, "CycA.g4");
		File cycB = new File(dir, "CycB.g4");
		Files.write(cycA.toPath(), "grammar CycA; import CycB; @header { // a\n } a : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(cycB.toPath(), "grammar CycB; import CycA; @members { int b; } b : 'b' ;".getBytes(StandardCharsets.UTF_8));
		Tool cycTool = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		cycTool.addListener(listener);
		Grammar gCycA = cycTool.loadGrammar(cycA.getAbsolutePath());
		assertNotNull(gCycA.getImportedGrammar("CycB"));
		assertFalse(gCycA.getAllImportedGrammars().isEmpty());

		File lexDel = new File(dir, "LexModeDel.g4");
		File lexRoot = new File(dir, "LexModeRoot.g4");
		Files.write(lexDel.toPath(),
			"lexer grammar LexModeDel;\nA : 'a' ;\nmode M_SHARED;\nS1 : 's' ;\nmode M_NEW;\nN1 : 'n' ;\n".getBytes(StandardCharsets.UTF_8));
		Files.write(lexRoot.toPath(),
			"lexer grammar LexModeRoot;\nimport LexModeDel;\nB : 'b' ;\nmode M_OTHER;\nO1 : 'o' ;\nmode M_SHARED;\nS2 : 't' ;\n".getBytes(StandardCharsets.UTF_8));
		Tool lexTool = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		lexTool.addListener(listener);
		Grammar gLexRoot = lexTool.loadGrammar(lexRoot.getAbsolutePath());
		lexTool.process(gLexRoot, false);
		assertNotNull(gLexRoot.ast);
	}

	@Test
	public void testGrammarLexerAliasExtractorAndTransformPipelineBranches() throws Exception {
		// Cover every branch of GrammarLexerAliasExtractor (L38, L70, L78, L81, L98, L108, L112, L117, L120-121, L126-129)
		GrammarRootAST noRulesRoot = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		noRulesRoot.addChild(node(ANTLRParser.ID, "NoRules"));
		assertNull(GrammarLexerAliasExtractor.extract(noRulesRoot));

		GrammarRootAST root = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		root.addChild(node(ANTLRParser.ID, "AliasAll"));
		GrammarAST rules = node(ANTLRParser.RULES, "RULES");

		// 1. Rule with 3 children (modifier + TOKEN_REF + BLOCK)
		RuleAST rMod = new RuleAST(ANTLRParser.RULE);
		rMod.addChild(node(ANTLRParser.TOKEN_REF, "R_MOD"));
		rMod.addChild(node(ANTLRParser.RULEMODIFIERS, "MODS"));
		BlockAST bMod = new BlockAST(ANTLRParser.BLOCK);
		AltAST aMod = new AltAST(ANTLRParser.ALT);
		aMod.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'m'")));
		bMod.addChild(aMod);
		rMod.addChild(bMod);
		rules.addChild(rMod);

		// 2. Rule whose block child is NOT a BLOCK (L70)
		RuleAST rNotBlk = new RuleAST(ANTLRParser.RULE);
		rNotBlk.addChild(node(ANTLRParser.TOKEN_REF, "R_NOTBLK"));
		rNotBlk.addChild(node(ANTLRParser.ID, "notBlk"));
		rules.addChild(rNotBlk);

		// 3. Rule whose single block child is neither ALT nor LEXER_ALT_ACTION (L81!)
		RuleAST rBadAltType = new RuleAST(ANTLRParser.RULE);
		rBadAltType.addChild(node(ANTLRParser.TOKEN_REF, "R_BADALT"));
		BlockAST bBad = new BlockAST(ANTLRParser.BLOCK);
		bBad.addChild(node(ANTLRParser.ID, "notAlt"));
		rBadAltType.addChild(bBad);
		rules.addChild(rBadAltType);

		// 4. ALT with 2 children: STRING_LITERAL + SEMPRED (L98 true) and STRING_LITERAL + ID (L98 false)
		RuleAST rSempred = new RuleAST(ANTLRParser.RULE);
		rSempred.addChild(node(ANTLRParser.TOKEN_REF, "R_PRED"));
		BlockAST bPred = new BlockAST(ANTLRParser.BLOCK);
		AltAST aPred = new AltAST(ANTLRParser.ALT);
		aPred.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'p'")));
		aPred.addChild(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?")));
		bPred.addChild(aPred);
		rSempred.addChild(bPred);
		rules.addChild(rSempred);

		RuleAST rTailId = new RuleAST(ANTLRParser.RULE);
		rTailId.addChild(node(ANTLRParser.TOKEN_REF, "R_TID"));
		BlockAST bTid = new BlockAST(ANTLRParser.BLOCK);
		AltAST aTid = new AltAST(ANTLRParser.ALT);
		aTid.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'t'")));
		aTid.addChild(node(ANTLRParser.ID, "notAct"));
		bTid.addChild(aTid);
		rTailId.addChild(bTid);
		rules.addChild(rTailId);

		// 5. LEXER_ALT_ACTION shapes
		GrammarAST call1Child = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		call1Child.addChild(node(ANTLRParser.ID, "mode"));
		GrammarAST callDeep0 = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		GrammarAST deepArg0 = node(ANTLRParser.ID, "mode");
		deepArg0.addChild(node(ANTLRParser.ID, "nested"));
		callDeep0.addChild(deepArg0);
		callDeep0.addChild(node(ANTLRParser.ID, "M"));
		GrammarAST callDeep1 = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		callDeep1.addChild(node(ANTLRParser.ID, "mode"));
		GrammarAST deepArg1 = node(ANTLRParser.ID, "M");
		deepArg1.addChild(node(ANTLRParser.ID, "nested"));
		callDeep1.addChild(deepArg1);
		GrammarAST validCall = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		validCall.addChild(node(ANTLRParser.ID, "channel"));
		validCall.addChild(node(ANTLRParser.ID, "HIDDEN"));

		GrammarAST[][] laaCmdLists = new GrammarAST[][] {
			{ call1Child },
			{ callDeep0 },
			{ callDeep1 },
			{ node(ANTLRParser.ID, "skip"), node(ANTLRParser.ID, "more") },
			{ validCall.dupTree(), validCall.dupTree() },
			{ call1Child.dupTree(), node(ANTLRParser.ID, "skip") },
			{ node(ANTLRParser.ID, "skip"), node(ANTLRParser.ID, "more"), node(ANTLRParser.ID, "popMode") }
		};
		int idx = 0;
		for (GrammarAST[] cmds : laaCmdLists) {
			RuleAST rl = new RuleAST(ANTLRParser.RULE);
			rl.addChild(node(ANTLRParser.TOKEN_REF, "R_LAA_" + idx++));
			BlockAST bl = new BlockAST(ANTLRParser.BLOCK);
			GrammarAST laa = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
			AltAST inner = new AltAST(ANTLRParser.ALT);
			inner.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x" + idx + "'")));
			laa.addChild(inner);
			for (GrammarAST c : cmds) laa.addChild(c);
			bl.addChild(laa);
			rl.addChild(bl);
			rules.addChild(rl);
		}

		// L108/L112: LEXER_ALT_ACTION whose alt has STRING_LITERAL with a child
		RuleAST rLitChild = new RuleAST(ANTLRParser.RULE);
		rLitChild.addChild(node(ANTLRParser.TOKEN_REF, "R_LITCHILD"));
		BlockAST bLc = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST laaLc = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
		AltAST innerLc = new AltAST(ANTLRParser.ALT);
		TerminalAST litWithKid = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'q'"));
		litWithKid.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "EO"));
		innerLc.addChild(litWithKid);
		laaLc.addChild(innerLc);
		laaLc.addChild(node(ANTLRParser.ID, "skip"));
		bLc.addChild(laaLc);
		rLitChild.addChild(bLc);
		rules.addChild(rLitChild);

		root.addChild(rules);
		List<org.antlr.v4.runtime.misc.Tuple2<GrammarAST, GrammarAST>> found = GrammarLexerAliasExtractor.extract(root);
		assertNotNull(found);
		assertEquals(2, found.size());

		// GrammarTransformPipeline L115 (non-GrammarASTWithOptions parent of ELEMENT_OPTIONS) & L381 (importOption == null)
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);
		Grammar gPipe = new Grammar(tool, tool.parseGrammarFromString("grammar GtpBr; r : ID ; ID : 'a' ;"));
		GrammarAST plainParent = node(ANTLRParser.ID, "plain");
		plainParent.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "EO"));
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(gPipe, plainParent);

		// Delegate grammar with an empty/valueless option node (importOption == null -> L381!)
		File dir = tmp.getRoot();
		File delFile = new File(dir, "DelNullOpt.g4");
		Files.write(delFile.toPath(), "grammar DelNullOpt; d : 'd' ;".getBytes(StandardCharsets.UTF_8));
		File rootFile = new File(dir, "RootNullOpt.g4");
		Files.write(rootFile.toPath(), "grammar RootNullOpt; import DelNullOpt; r : d ;".getBytes(StandardCharsets.UTF_8));
		Tool t2 = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		t2.addListener(listener);
		Grammar rootG = t2.loadGrammar(rootFile.getAbsolutePath());
		Grammar delG = rootG.getImportedGrammar("DelNullOpt");
		GrammarAST optsNode = node(ANTLRParser.OPTIONS, "OPTIONS");
		GrammarAST valuelessAssign = node(ANTLRParser.ASSIGN, "=");
		valuelessAssign.addChild(node(ANTLRParser.ID, "nullOpt"));
		optsNode.addChild(valuelessAssign);
		delG.ast.addChild(optsNode);
		new GrammarTransformPipeline(rootG, t2).integrateImportedGrammars(rootG);
		assertNotNull(rootG.ast);
	}

	@Test
	public void testGrammarParserInterpreterNullAtnNestedAmbiguityAndInterpreterErrorListener() throws Exception {
		CapturingListener listener = new CapturingListener();
		// Grammar where ambiguity occurs INSIDE a nested rule `mid` under `top` so
		// Trees.isAncestorOf(overrideDecisionRoot, ambigSubTree) is true (L310, L385!)
		Grammar g = new Grammar(
			"grammar NestedAmb;\n" +
			"top : 'x' mid 'y' ;\n" +
			"mid : a | b ;\n" +
			"a : ID ;\n" +
			"b : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n",
			listener);

		LexerInterpreter lex = g.createLexerInterpreter(CharStreams.fromString("x foo y"));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		tokens.fill();

		// L310 & L385: decision 0 is inside `mid` (at token index 1 "foo"), parsed from `top` (rule 0)
		GrammarParserInterpreter gpi = g.createGrammarParserInterpreter(tokens);
		BitSet alts = new BitSet();
		alts.set(1);
		alts.set(2);
		List<ParserRuleContext> allTrees = GrammarParserInterpreter.getAllPossibleParseTrees(
			g, gpi, tokens, 0, alts, 1, 1, 0);
		assertEquals(2, allTrees.size());

		List<ParserRuleContext> lookTrees = GrammarParserInterpreter.getLookaheadParseTrees(
			g, gpi, tokens, 0, 0, 1, 1);
		assertEquals(2, lookTrees.size());

		// Interpreter L302-303 (error listener callback on grammar with semantic error)
		File errGFile = tmp.newFile("ErrSemG.g4");
		Files.write(errGFile.toPath(), "grammar ErrSemG;\ns : undefinedRule ;\nID : [a-z]+ ;\n".getBytes(StandardCharsets.UTF_8));
		File inFile = tmp.newFile("errsem.in");
		Files.write(inFile.toPath(), "abc".getBytes(StandardCharsets.UTF_8));
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			new Interpreter(
				new String[] { errGFile.getAbsolutePath(), "s", inFile.getAbsolutePath() },
				new PrintStream(outBuf, true, "UTF-8"),
				new PrintStream(errBuf, true, "UTF-8")) {
				void run() throws Exception {
					interp();
				}
			}.run();
			fail("Expected NullPointerException when ATN is absent after semantic error");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		assertTrue("Expected semantic error logged by diagnostic listener", errBuf.toString("UTF-8").contains("undefinedRule"));

		// Valid grammar with missing start rule + -profile
		File okGFile = tmp.newFile("OkNoStart.g4");
		Files.write(okGFile.toPath(), "grammar OkNoStart;\ns : ID ;\nID : [a-z]+ ;\n".getBytes(StandardCharsets.UTF_8));
		File profFile = new File(tmp.getRoot(), "unused.csv");
		ByteArrayOutputStream errBuf2 = new ByteArrayOutputStream();
		final org.antlr.v4.runtime.atn.ParseInfo[] result = new org.antlr.v4.runtime.atn.ParseInfo[1];
		new Interpreter(
			new String[] { okGFile.getAbsolutePath(), "noSuchStartRule", "-profile", profFile.getAbsolutePath(), inFile.getAbsolutePath() },
			new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"),
			new PrintStream(errBuf2, true, "UTF-8")) {
			void run() throws Exception {
				result[0] = interp();
			}
		}.run();
		assertNull(result[0]);
		assertTrue(errBuf2.toString("UTF-8").contains("No such start rule"));
	}
}
