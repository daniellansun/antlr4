/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.automata.ATNPrinter;
import org.antlr.v4.automata.ATNVisitor;
import org.antlr.v4.gui.Interpreter;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated API and edge-case tests for {@link Grammar}, {@link LexerGrammar},
 * {@link Rule}, {@link LeftRecursiveRule}, {@link GrammarParserInterpreter},
 * {@link DOTGenerator}, {@link GrammarLexerAliasExtractor}, and {@code tool.ast} nodes.
 */
public class TestToolGrammarRuleAndAstApi extends BaseTest {

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testGrammarRuleAlternativeDotParserInterpreterAndAliasExtractor() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);

		// 1. Imported grammar ancestors, cyclic imports, lexer modes & empty-delegate integration
		ToolTestSupport.writeUtf8(dir, "SubG.g4", "grammar SubG; sub : ID ; ID : [a-z]+ ;");
		File mainFile = ToolTestSupport.writeUtf8(dir, "MainG.g4", "grammar MainG; import SubG; start : sub ;");
		Tool impTool = ToolTestSupport.newQuietTool(null, "-lib", tmpdir, mainFile.getAbsolutePath());
		Grammar mainG = impTool.loadGrammar(mainFile.getAbsolutePath());
		Grammar subG = mainG.getImportedGrammar("SubG");
		assertNotNull(subG);
		final Grammar parentRef = mainG;
		assertEquals("MainG_SubGParser", new Grammar(impTool, subG.ast) {
			@Override public List<Grammar> getGrammarAncestors() { return Collections.singletonList(parentRef); }
		}.getRecognizerName());
		assertEquals("MainG_AbstractSubGParser", new Grammar(impTool, subG.ast) {
			@Override public List<Grammar> getGrammarAncestors() { return Collections.singletonList(parentRef); }
			@Override public boolean isAbstract() { return true; }
		}.getRecognizerName());

		GrammarRootAST savedAst = mainG.ast;
		mainG.ast = null;
		assertNull(mainG.getTokenStream());
		mainG.ast = savedAst;
		mainG.stateToGrammarRegionMap = null;
		assertNull(mainG.getStateToGrammarRegion(99999));
		mainG.defineChannelName("CH_BIG", 10);
		assertEquals("CH_BIG", mainG.channelValueToNameList.get(10));
		mainG.defineChannelName("CH_DUP", 2);
		mainG.defineChannelName("CH_DUP", 2);
		mainG.defineChannelName("CH_IN", 1);
		assertEquals("CH_IN", mainG.channelValueToNameList.get(1));
		mainG.defineChannelName("MYCH");
		mainG.setChannelNameForValue(11, "MYCH");
		assertTrue(mainG.getChannelValue("MYCH") >= 0);

		File cycA = ToolTestSupport.writeUtf8(dir, "CycA.g4", "grammar CycA; import CycB; @header {}\n a : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "CycB.g4", "grammar CycB; import CycA; @members { int b; } b : 'b' ;");
		Grammar gCyc = impTool.loadGrammar(cycA.getAbsolutePath());
		assertFalse(gCyc.getAllImportedGrammars().isEmpty());

		ToolTestSupport.writeUtf8(dir, "LexModeDel.g4", "lexer grammar LexModeDel; A : 'a' ; mode M_SHARED; S1 : 's' ; mode M_NEW; N1 : 'n' ;");
		File lexModeRoot = ToolTestSupport.writeUtf8(dir, "LexModeRoot.g4",
			"lexer grammar LexModeRoot; import LexModeDel; B : 'b' ; mode M_OTHER; O1 : 'o' ; mode M_SHARED; S2 : 't' ;");
		Grammar gLm = impTool.loadGrammar(lexModeRoot.getAbsolutePath());
		impTool.process(gLm, false);
		ToolTestSupport.writeUtf8(dir, "LexDelOnlyModes.g4", "lexer grammar LexDelOnlyModes; A : 'a' ; mode M_ONLY; M1 : 'm' ;");
		File lexNoModes = ToolTestSupport.writeUtf8(dir, "LexNoModesRoot.g4", "lexer grammar LexNoModesRoot; import LexDelOnlyModes; B : 'b' ;");
		Grammar gLnm = impTool.loadGrammar(lexNoModes.getAbsolutePath());
		new GrammarTransformPipeline(gLnm, impTool).integrateImportedGrammars(gLnm);

		ToolTestSupport.writeUtf8(dir, "EmptyDel.g4", "grammar EmptyDel;");
		File actRoot = ToolTestSupport.writeUtf8(dir, "ActRoot.g4", "grammar ActRoot; import EmptyDel; @members { int z; } s : 'a' ;");
		Grammar gAct = impTool.loadGrammar(actRoot.getAbsolutePath());
		new GrammarTransformPipeline(gAct, impTool).integrateImportedGrammars(gAct);
		ToolTestSupport.writeUtf8(dir, "DelNullOpt.g4", "grammar DelNullOpt; d : 'd' ;");
		File rootNullOpt = ToolTestSupport.writeUtf8(dir, "RootNullOpt.g4", "grammar RootNullOpt; import DelNullOpt; r : d ;");
		Grammar gRno = impTool.loadGrammar(rootNullOpt.getAbsolutePath());
		GrammarAST optsN = node(ANTLRParser.OPTIONS, "OPTIONS");
		GrammarAST va = node(ANTLRParser.ASSIGN, "=");
		va.addChild(node(ANTLRParser.ID, "nullOpt"));
		optsN.addChild(va);
		gRno.getImportedGrammar("DelNullOpt").ast.addChild(optsN);
		new GrammarTransformPipeline(gRno, impTool).integrateImportedGrammars(gRno);
		Grammar gEmptyComb = new Grammar(impTool, impTool.parseGrammarFromString("grammar EmptyComb;"));
		assertNull(gEmptyComb.getStateToGrammarRegion(0));
		assertNull(new GrammarTransformPipeline(gEmptyComb, impTool).extractImplicitLexer(gEmptyComb));
		GrammarAST plainP = node(ANTLRParser.ID, "plain");
		plainP.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "EO"));
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(gAct, plainP);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(gAct, new GrammarAST((org.antlr.runtime.Token) null));

		// Legacy .g import
		ToolTestSupport.writeUtf8(dir, "Legacy.g", "parser grammar Legacy; p : 'p' ;");
		ToolTestSupport.writeUtf8(dir, "UseLeg.g4", "grammar UseLeg; import Legacy; s : p ; WS : [ \\n]+ -> skip ;");
		antlr("UseLeg.g4", false);

		// 2. Grammar, Alternative, Rule, LeftRecursiveRule, ATNSerializationCache, DOTGenerator
		Grammar g = new Grammar("grammar AltRuleBr; options { abstract=true; } start : sub lbl=sub t=ID ts+=ID rs+=sub ; sub : ID ; ID : [a-z]+ ;", SILENT);
		Rule start = g.getRule("start"), sub = g.getRule("sub");
		Alternative alt = start.alt[1];
		assertTrue(alt.resolvesToAttributeDict("sub", null) && alt.resolvesToAttributeDict("lbl", null));
		assertFalse(alt.resolvesToAttributeDict("ts", null) || alt.resolvesToAttributeDict("rs", null) || alt.resolvesToAttributeDict("missing", null));
		assertNull(alt.resolveToAttribute("ts", "text", null));
		assertNull(alt.resolveToAttribute("rs", "text", null));
		assertNull(alt.resolveToAttribute("missing", null));
		assertEquals(sub, alt.resolveToRule("lbl"));
		assertEquals(sub, alt.resolveToRule("sub"));
		assertNull(alt.resolveToRule("t"));
		assertNull(alt.resolveToRule("missing"));
		assertEquals(sub, start.resolveToRule("lbl"));
		assertNull(start.resolveToRule("t"));
		sub.setBaseContext("");
		assertEquals("sub", sub.getBaseContext());
		sub.setBaseContext("custom");
		assertEquals("custom", sub.getBaseContext());
		sub.modifiers = Collections.singletonList(node(ANTLRParser.PUBLIC, "public"));
		assertFalse(sub.isFragment());
		assertTrue(g.isAbstract() && g.getTypeString() != null && g.getDefaultActionScope() != null);
		assertNotNull(Grammar.getGrammarTypeToFileNameSuffix(ANTLRParser.PARSER));
		assertNotNull(Grammar.getGrammarTypeToFileNameSuffix(ANTLRParser.LEXER));
		assertNotNull(Grammar.getGrammarTypeToFileNameSuffix(ANTLRParser.COMBINED));
		assertEquals(org.antlr.v4.runtime.Lexer.MAX_CHAR_VALUE, g.getMaxCharValue());
		assertNotNull(g.getTokenTypes());
		assertNotNull(g.getAllCharValues());
		g.resolvesToLabel("x", null);
		g.resolvesToListLabel("x", null);
		g.resolvesToToken("x", null);
		g.resolvesToAttributeDict("x", null);
		g.resolveToAttribute("x", null);
		g.resolveToAttribute("x", "y", null);
		assertTrue(g.undefineRule(sub));
		assertFalse(g.undefineRule(sub));
		assertTrue(g.defineRule(sub));
		Rule bogusR = new Rule(g, "bogus", null, 1);
		for (int badIdx : new int[] { -1, 9999, 0 }) {
			bogusR.index = badIdx;
			assertFalse(g.undefineRule(bogusR));
		}
		g.importVocab(g);
		g.importVocab(g.implicitLexer);
		int litT = g.defineStringLiteral("'overrideLit'");
		int alT = g.defineTokenAlias("OVERRIDE_TOK", "'overrideLit'");
		assertTrue(litT > 0 && alT > 0);
		for (int tt : new int[] { -5, 9999, alT }) {
			assertNotNull(g.getTokenDisplayName(tt));
			assertNotNull(g.getTokenName(tt));
		}
		assertNotEquals(Interval.INVALID, g.getStateToGrammarRegion(0));
		Grammar.setNodeOptions(new TerminalAST(new CommonToken(ANTLRParser.ID, "x")), node(ANTLRParser.OPTIONS, "OPTIONS"));
		TerminalAST hasKid = new TerminalAST(new CommonToken(ANTLRParser.ID, "x"));
		hasKid.addChild(node(ANTLRParser.ID, "c"));
		Grammar.setNodeOptions(hasKid, node(ANTLRParser.OPTIONS, "OPTIONS"));
		g.indexToPredMap = new java.util.LinkedHashMap<Integer, PredAST>();
		g.indexToPredMap.put(0, new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{p0}?")));
		g.indexToPredMap.put(1, new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{p1}?")));
		SemanticContext.Predicate sp1 = new SemanticContext.Predicate(0, 0, false), sp2 = new SemanticContext.Predicate(0, 1, false);
		assertNotNull(g.getSemanticContextDisplayString(sp1));
		assertNotNull(g.getSemanticContextDisplayString(SemanticContext.and(sp1, sp2)));
		assertNotNull(g.getSemanticContextDisplayString(SemanticContext.or(sp1, sp2)));
		LexerGrammar lgTok = new LexerGrammar("lexer grammar LTok; fragment F : 'f' ; A : 'a' ;", SILENT);
		assertTrue(lgTok.getRule("F").isFragment()
			&& lgTok.getTokenDisplayName(1) != null
			&& lgTok.getTokenDisplayName(-1) != null
			&& lgTok.getTokenName(9999) != null);

		// LeftRecursiveRule empty/null branches + ATNSerializationCache
		RuleAST lrAst = new RuleAST(ANTLRParser.RULE);
		lrAst.addChild(node(ANTLRParser.RULE_REF, "e"));
		LeftRecursiveRule lr = new LeftRecursiveRule(g, "e", lrAst);
		lr.alt[1].ast = new AltAST(ANTLRParser.ALT);
		assertEquals(0, lr.getOriginalNumberOfAlts());
		assertNull(lr.getAltLabels());
		assertFalse(lr.hasAltSpecificContexts());
		lr.recPrimaryAlts = new ArrayList<LeftRecursiveRuleAltInfo>();
		lr.recOpAlts = new OrderedHashMap<Integer, LeftRecursiveRuleAltInfo>();
		assertNull(lr.getUnlabeledAltASTs());
		assertNull(lr.getPrimaryAlts());
		assertNull(lr.getRecursiveOpAlts());
		Grammar gSmall = new Grammar("grammar Small2; x : 'b' ;", SILENT);
		assertNotNull(ATNSerializationCache.getSerialized(null, g.atn, Arrays.asList(g.getRuleNames())));
		assertNotNull(ATNSerializationCache.getSerialized(g, gSmall.atn, Arrays.asList(gSmall.getRuleNames())));

		// DOTGenerator (normal, null grammar, RangeTransition on parser grammar, > 8 configs in DFA)
		Grammar gDot = new Grammar("grammar DotEdge; r : 'a' 'x' | 'b' 'y' ;", SILENT);
		DOTGenerator dot = new DOTGenerator(gDot), nullDot = new DOTGenerator(null);
		assertNull(dot.getDOT((ATNState) null));
		BasicState bs1 = new BasicState(), bs2 = new BasicState(), bs3 = new BasicState(), bs4 = new BasicState();
		bs1.stateNumber = 1;
		bs2.stateNumber = 2;
		bs3.stateNumber = 3;
		bs4.stateNumber = 4;
		bs1.addTransition(new AtomTransition(bs2, 1));
		bs2.addTransition(new SetTransition(bs3, IntervalSet.of(1, 2)));
		bs3.addTransition(new RangeTransition(bs4, 1, 5));
		assertNotNull(dot.getDOT(bs3, false));
		assertTrue(nullDot.getDOT(bs1, new String[] { "r" }, false).contains("s1"));
		DFA dfa = new DFA(gDot.atn.getDecisionState(0), 0);
		ATNConfigSet cfgSet = new ATNConfigSet();
		for (int i = 0; i < 10; i++) {
			BasicState st = new BasicState();
			st.stateNumber = 100 + i;
			cfgSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		}
		DFAState d0 = new DFAState(dfa, cfgSet);
		d0.stateNumber = 0;
		DFAState dErr = new DFAState(dfa, new ATNConfigSet());
		dErr.stateNumber = Integer.MAX_VALUE;
		d0.setTarget(1, dErr);
		d0.setTarget(2, d0);
		dfa.s0.set(d0);
		dfa.states.put(d0, d0);
		dfa.states.put(dErr, dErr);
		assertTrue(dot.getDOT(dfa, false).contains("s0") && nullDot.getDOT(dfa, false).contains("s0"));
		assertNotNull(new ATNPrinter(gDot, gDot.atn.states.get(0)).asString());
		new ATNVisitor().visit(gDot.atn.states.get(0));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testAliasExtractorAstEdgesAndInterpreterDiagnostics() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		Tool impTool = ToolTestSupport.newQuietTool(null, "-lib", tmpdir);

		// GrammarLexerAliasExtractor all shape guards
		GrammarRootAST emptyAl = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
		emptyAl.addChild(node(ANTLRParser.ID, "E"));
		assertNull(GrammarLexerAliasExtractor.extract(emptyAl));
		emptyAl.addChild(node(ANTLRParser.RULES, "RULES"));
		assertNull(GrammarLexerAliasExtractor.extract(emptyAl));
		GrammarRootAST richLex = impTool.parseGrammarFromString(
			"lexer grammar AE; channels { CH1 } A : 'a' { int x; } ; B : 'b' -> skip, channel(CH1) ; C : 'c' -> channel(CH1), skip ; D : 'd' | 'e' ;");
		GrammarAST rNode = (GrammarAST) richLex.getFirstChildWithType(ANTLRParser.RULES);
		RuleAST rShort = new RuleAST(ANTLRParser.RULE);
		rShort.addChild(node(ANTLRParser.TOKEN_REF, "S"));
		rNode.addChild(rShort);
		RuleAST rLow = new RuleAST(ANTLRParser.RULE);
		rLow.addChild(node(ANTLRParser.RULE_REF, "low"));
		rLow.addChild(new BlockAST(ANTLRParser.BLOCK));
		rNode.addChild(rLow);
		RuleAST rTokKid = new RuleAST(ANTLRParser.RULE);
		GrammarAST tk = node(ANTLRParser.TOKEN_REF, "B");
		tk.addChild(node(ANTLRParser.ID, "x"));
		rTokKid.addChild(tk);
		rTokKid.addChild(new BlockAST(ANTLRParser.BLOCK));
		rNode.addChild(rTokKid);
		assertTrue(GrammarLexerAliasExtractor.extract(richLex).size() >= 3);

		GrammarRootAST synAl = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
		synAl.addChild(node(ANTLRParser.ID, "All"));
		GrammarAST sr = node(ANTLRParser.RULES, "RULES");
		RuleAST rMod = new RuleAST(ANTLRParser.RULE);
		rMod.addChild(node(ANTLRParser.TOKEN_REF, "RM"));
		rMod.addChild(node(ANTLRParser.RULEMODIFIERS, "M"));
		BlockAST bm = new BlockAST(ANTLRParser.BLOCK);
		AltAST am = new AltAST(ANTLRParser.ALT);
		am.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'m'")));
		bm.addChild(am);
		rMod.addChild(bm);
		sr.addChild(rMod);
		RuleAST rNB = new RuleAST(ANTLRParser.RULE);
		rNB.addChild(node(ANTLRParser.TOKEN_REF, "RNB"));
		rNB.addChild(node(ANTLRParser.ID, "nb"));
		sr.addChild(rNB);
		RuleAST rBA = new RuleAST(ANTLRParser.RULE);
		rBA.addChild(node(ANTLRParser.TOKEN_REF, "RBA"));
		BlockAST bba = new BlockAST(ANTLRParser.BLOCK);
		bba.addChild(node(ANTLRParser.ID, "na"));
		rBA.addChild(bba);
		sr.addChild(rBA);
		RuleAST rPr = new RuleAST(ANTLRParser.RULE);
		rPr.addChild(node(ANTLRParser.TOKEN_REF, "RP"));
		BlockAST bp = new BlockAST(ANTLRParser.BLOCK);
		AltAST ap = new AltAST(ANTLRParser.ALT);
		ap.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'p'")));
		ap.addChild(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?")));
		bp.addChild(ap);
		rPr.addChild(bp);
		sr.addChild(rPr);
		RuleAST rTi = new RuleAST(ANTLRParser.RULE);
		rTi.addChild(node(ANTLRParser.TOKEN_REF, "RT"));
		BlockAST bt = new BlockAST(ANTLRParser.BLOCK);
		AltAST at = new AltAST(ANTLRParser.ALT);
		at.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'t'")));
		at.addChild(node(ANTLRParser.ID, "na"));
		bt.addChild(at);
		rTi.addChild(bt);
		sr.addChild(rTi);
		GrammarAST c1 = node(ANTLRParser.LEXER_ACTION_CALL, "c");
		c1.addChild(node(ANTLRParser.ID, "mode"));
		GrammarAST cD0 = node(ANTLRParser.LEXER_ACTION_CALL, "c");
		GrammarAST d0a = node(ANTLRParser.ID, "mode");
		d0a.addChild(node(ANTLRParser.ID, "n"));
		cD0.addChild(d0a);
		cD0.addChild(node(ANTLRParser.ID, "M"));
		GrammarAST cD1 = node(ANTLRParser.LEXER_ACTION_CALL, "c");
		cD1.addChild(node(ANTLRParser.ID, "mode"));
		GrammarAST d1a = node(ANTLRParser.ID, "M");
		d1a.addChild(node(ANTLRParser.ID, "n"));
		cD1.addChild(d1a);
		GrammarAST vc = node(ANTLRParser.LEXER_ACTION_CALL, "c");
		vc.addChild(node(ANTLRParser.ID, "channel"));
		vc.addChild(node(ANTLRParser.ID, "HIDDEN"));
		GrammarAST[][] cmdLists = { { c1 }, { cD0 }, { cD1 }, { node(ANTLRParser.ID, "skip"), node(ANTLRParser.ID, "more") },
			{ vc.dupTree(), vc.dupTree() }, { c1.dupTree(), node(ANTLRParser.ID, "skip") }, { node(ANTLRParser.ID, "skip"), node(ANTLRParser.ID, "more"),
				node(ANTLRParser.ID, "popMode") } };
		int ci = 0;
		for (GrammarAST[] cmds : cmdLists) {
			RuleAST rl = new RuleAST(ANTLRParser.RULE);
			rl.addChild(node(ANTLRParser.TOKEN_REF, "RL" + ci++));
			BlockAST bl = new BlockAST(ANTLRParser.BLOCK);
			GrammarAST laa = node(ANTLRParser.LEXER_ALT_ACTION, "L");
			AltAST in = new AltAST(ANTLRParser.ALT);
			in.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x" + ci + "'")));
			laa.addChild(in);
			for (GrammarAST c : cmds) laa.addChild(c);
			bl.addChild(laa);
			rl.addChild(bl);
			sr.addChild(rl);
		}
		RuleAST rLc = new RuleAST(ANTLRParser.RULE);
		rLc.addChild(node(ANTLRParser.TOKEN_REF, "RLC"));
		BlockAST bLc = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST lLc = node(ANTLRParser.LEXER_ALT_ACTION, "L");
		AltAST iLc = new AltAST(ANTLRParser.ALT);
		TerminalAST lw = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'q'"));
		lw.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "E"));
		iLc.addChild(lw);
		lLc.addChild(iLc);
		lLc.addChild(node(ANTLRParser.ID, "skip"));
		bLc.addChild(lLc);
		rLc.addChild(bLc);
		sr.addChild(rLc);
		synAl.addChild(sr);
		assertEquals(2, GrammarLexerAliasExtractor.extract(synAl).size());

		// 4. GrammarParserInterpreter (ambig at EOF, nested ambig, stub Parser, invalid subclass ctor, BailButConsume, Interpreter error callback)
		final Grammar ambG = new Grammar("grammar NestedAmb; top : 'x' mid 'y' ; mid : a | b ; a : ID ; b : ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;", SILENT);
		org.antlr.v4.runtime.CommonTokenStream ambToks = new org.antlr.v4.runtime.CommonTokenStream(ambG.createLexerInterpreter(CharStreams.fromString("x foo y")));
		ambToks.fill();
		GrammarParserInterpreter gpi = ambG.createGrammarParserInterpreter(ambToks);
		BitSet alts = new BitSet();
		alts.set(1);
		alts.set(2);
		assertEquals(2, GrammarParserInterpreter.getAllPossibleParseTrees(ambG, gpi, ambToks, 0, alts, 1, 1, 0).size());
		assertEquals(2, GrammarParserInterpreter.getLookaheadParseTrees(ambG, gpi, ambToks, 0, 0, 1, 1).size());
		assertEquals(2, GrammarParserInterpreter.getAllPossibleParseTrees(ambG, gpi, ambToks, 0, alts, 1, ambToks.size(), 0).size());
		assertFalse(GrammarParserInterpreter.getLookaheadParseTrees(ambG, gpi, ambToks, 0, 0, 1, ambToks.size() + 5).isEmpty());
		Parser stubP = new Parser(ambToks) {
			@Override public String[] getTokenNames() { return ambG.getTokenNames(); }
			@Override public String[] getRuleNames() { return ambG.getRuleNames(); }
			@Override public String getGrammarFileName() { return "NestedAmb.g4"; }
			@Override public ATN getATN() { return ambG.atn; }
		};
		assertNotNull(GrammarParserInterpreter.deriveTempParserInterpreter(ambG, stubP, ambToks));
		ParserInterpreter badSub = new ParserInterpreter("NestedAmb.g4", ambG.getVocabulary(), Arrays.asList(ambG.getRuleNames()), ambG.atn, ambToks) { };
		try {
			GrammarParserInterpreter.deriveTempParserInterpreter(ambG, badSub, ambToks);
			fail();
		}
		catch (IllegalArgumentException expected) { }
		gpi.removeErrorListeners();
		ambToks.seek(0);
		gpi.reset();
		gpi.setErrorHandler(new GrammarParserInterpreter.BailButConsumeErrorStrategy());
		assertNotNull(gpi.parse(ambG.getRule("top").index));

		File errSemG = ToolTestSupport.writeUtf8(dir, "ErrSemG.g4", "grammar ErrSemG; s : undefinedRule ; ID : [a-z]+ ;");
		File okNoStartG = ToolTestSupport.writeUtf8(dir, "OkNoStart.g4", "grammar OkNoStart; s : ID ; ID : [a-z]+ ;");
		File inF = ToolTestSupport.writeUtf8(dir, "in.txt", "abc");
		ByteArrayOutputStream iErr = new ByteArrayOutputStream();
		try {
			new Interpreter(new String[] { errSemG.getAbsolutePath(), "s", inF.getAbsolutePath() },
				new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"), new PrintStream(iErr, true, "UTF-8")) {
				Object go() throws Exception { return interp(); }
			}.go();
			fail();
		}
		catch (NullPointerException expected) { assertTrue(iErr.toString("UTF-8").contains("undefinedRule")); }
		iErr.reset();
		String[] noStartArgs = {
			okNoStartG.getAbsolutePath(), "noSuchStart", "-profile",
			new File(dir, "p.csv").getAbsolutePath(), inF.getAbsolutePath()
		};
		assertNull(new Interpreter(noStartArgs,
			new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"), new PrintStream(iErr, true, "UTF-8")) {
			Object go() throws Exception { return interp(); }
		}.go());
		assertTrue(iErr.toString("UTF-8").contains("No such start rule"));
	}

	@Test
	public void testRemainingToolGrammarRuleAndAstEdges() throws Exception {
		File dir = new File(tmpdir);
		mkdir(tmpdir);

		// Tool CLI empty arg, duplicate grammar file, empty -D value, removeListener, quoted & 1-char tokenVocab sort
		File vLex = ToolTestSupport.writeUtf8(dir, "QuotedV.g4", "lexer grammar QuotedV;\nA : 'a' ;\n");
		File pUse = ToolTestSupport.writeUtf8(dir, "UseQuotedV.g4", "parser grammar UseQuotedV;\noptions { tokenVocab = 'sub/QuotedV'; }\ns : A ;\n");
		File pOne = ToolTestSupport.writeUtf8(dir, "UseOneV.g4", "parser grammar UseOneV;\noptions { tokenVocab = V; }\ns : A ;\n");
		ErrorQueue cliEq = new ErrorQueue();
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			Tool cli = new Tool(new String[] { "", "-Dlanguage=", vLex.getAbsolutePath(), vLex.getAbsolutePath(), pUse.getAbsolutePath() });
			cli.addListener(cliEq);
			cli.removeListener(cliEq);
			cli.sortGrammarByTokenVocab(Arrays.asList(pUse.getAbsolutePath(), pOne.getAbsolutePath(), vLex.getAbsolutePath()));
			assertTrue(cli.getNumErrors() > 0);
			assertNotNull(std.err());
		}

		// DefaultToolListener gnu single-line formatting & ErrorManager non-antlr existing filename
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			Tool gnuTool = new Tool();
			gnuTool.errMgr.setFormat("gnu");
			org.antlr.v4.tool.DefaultToolListener dtl = new org.antlr.v4.tool.DefaultToolListener(gnuTool);
			dtl.info("line1\nline2");
			org.antlr.v4.tool.GrammarSemanticsMessage gsm = new org.antlr.v4.tool.GrammarSemanticsMessage(
				ErrorType.UNDEFINED_RULE_REF, vLex.getAbsolutePath(), new CommonToken(1, "x"), "x");
			dtl.error(gsm);
			dtl.warning(gsm);
			assertTrue(std.out().contains("line1") || std.err().contains("QuotedV.g4"));
		}

		// EscapeSequenceParsing self-equality
		EscapeSequenceParsing.Result escRes = EscapeSequenceParsing.parseEscape("\\n", 0);
		assertTrue(escRes.equals(escRes));

		// BuildDependencyGenerator "." outputDir, "/." outputDir, getGenerator, groomQualifiedFileName
		Grammar plainG = new Grammar("grammar Plain;\ns : 'a' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		plainG.fileName = "Plain.g4";
		plainG.tool.outputDirectory = null;
		BuildDependencyGenerator bdPlain = new BuildDependencyGenerator(plainG.tool, plainG);
		assertEquals("Plain.java", bdPlain.getOutputFile("Plain.java").getPath());
		assertNotNull(bdPlain.getGenerator());
		assertEquals("out" + File.separator + "Plain.java", bdPlain.groomQualifiedFileName("out", "Plain.java"));
		Tool dotOutTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", tmpdir + File.separator + ".", "-Xexact-output-dir");
		assertTrue(new BuildDependencyGenerator(dotOutTool, plainG).getOutputFile("Plain.java").getPath().endsWith("Plain.java"));

		// DOTGenerator RangeTransition with isLexer=false & isLexer=true
		LexerGrammar rngLg = new LexerGrammar("lexer grammar RngDot;\nA : 'a'..'z' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		rngLg.tool.process(rngLg, false);
		DOTGenerator rngDot = new DOTGenerator(rngLg);
		assertNotNull(rngDot.getDOT(rngLg.atn.ruleToStartState[0], false));
		assertNotNull(rngDot.getDOT(rngLg.atn.ruleToStartState[0], true));

		// Grammar error constructor, undefineRule index 0, scoped getRule, pred display, lexer tokenTypes,
		// importVocab channels, duplicate literal/channel, invalid suffix, LeftRecursiveRule stateToGrammarRegion
		try {
			new Grammar("Bad.g4", "not a grammar", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
			fail("Expected UnsupportedOperationException on null AST");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		Grammar g2 = new Grammar("grammar G2;\na : b ;\nb : 'x' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		assertTrue(g2.undefineRule(g2.getRule("a")));

		Grammar impSub = new Grammar("parser grammar ImpSub;\nok : 'x' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		impSub.name = "ImpSub";
		Grammar impG = new Grammar("grammar ImpRoot;\ns : 'a' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		impG.importedGrammars = Arrays.asList(impSub);
		assertNotNull(impG.getRule(null, "s"));
		assertNotNull(impG.getRule("ImpSub", "ok"));
		assertNull(impG.getRule("MissingImp", "ok"));

		Grammar predG = new Grammar("grammar PredG;\ns : {true}? 'a' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		predG.tool.process(predG, false);
		assertEquals("{1>=prec}?", predG.getSemanticContextDisplayString(new org.antlr.v4.runtime.atn.SemanticContext.PrecedencePredicate(1)));
		predG.indexToPredMap = null;
		assertNotNull(predG.getPredicateDisplayString(new org.antlr.v4.runtime.atn.SemanticContext.Predicate(0, 0, false)));

		LexerGrammar chLg = new LexerGrammar("lexer grammar ChLg;\nchannels { MYCH }\nA : 'a' ;\nB : x=A ;\nC : y='a' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		chLg.tool.process(chLg, false);
		assertEquals(org.antlr.v4.tool.LabelType.LEXER_STRING_LABEL,
			new org.antlr.v4.tool.LabelElementPair(chLg, new GrammarAST(new CommonToken(ANTLRParser.ID, "y")),
				new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")), ANTLRParser.ASSIGN).type);
		assertEquals(org.antlr.v4.tool.LabelType.TOKEN_LIST_LABEL,
			new org.antlr.v4.tool.LabelElementPair(chLg, new GrammarAST(new CommonToken(ANTLRParser.ID, "y")),
				new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")), ANTLRParser.PLUS_ASSIGN).type);
		assertEquals(org.antlr.v4.tool.LabelType.TOKEN_LABEL,
			new org.antlr.v4.tool.LabelElementPair(chLg, new GrammarAST(new CommonToken(ANTLRParser.ID, "x")),
				new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")), ANTLRParser.ASSIGN).type);
		assertNotNull(chLg.getTokenTypes());
		Rule ruleA = chLg.getRule("A");
		assertTrue(chLg.undefineRule(ruleA));
		assertFalse(chLg.undefineRule(ruleA));
		try {
			chLg.createParserInterpreter(null);
			fail("Expected ISE");
		}
		catch (IllegalStateException expected) { }
		try {
			chLg.createGrammarParserInterpreter(null);
			fail("Expected ISE");
		}
		catch (IllegalStateException expected) { }

		Grammar dstVoc = new Grammar("grammar DstVoc;\ns : 'a' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		dstVoc.importVocab(chLg);
		assertEquals(dstVoc.defineStringLiteral("'a'"), dstVoc.defineStringLiteral("'a'"));
		assertEquals(dstVoc.defineChannelName("MINE"), dstVoc.defineChannelName("MINE"));
		assertEquals("<invalid>", Grammar.getGrammarTypeToFileNameSuffix(0));

		// LeftRecursiveRule getOriginalAST, getUnlabeledAltASTs (both unlabeled & all-labeled), stateToGrammarRegion cache
		Grammar lrUnlbl = new Grammar("grammar LrUnlbl;\ne : e '+' e | INT ;\nINT : [0-9]+ ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		lrUnlbl.tool.process(lrUnlbl, false);
		org.antlr.v4.tool.LeftRecursiveRule lrRule = (org.antlr.v4.tool.LeftRecursiveRule) lrUnlbl.getRule("e");
		assertNotNull(lrRule.getOriginalAST());
		assertEquals(2, lrRule.getUnlabeledAltASTs().size());
		assertNotNull(lrUnlbl.getStateToGrammarRegion(lrUnlbl.atn.ruleToStartState[lrRule.index].stateNumber));
		assertNotNull(lrUnlbl.getStateToGrammarRegion(lrUnlbl.atn.ruleToStartState[lrRule.index].stateNumber));

		Grammar lrLbl = new Grammar("grammar LrLbl;\ne : e '+' e # Add | INT # Num ;\nINT : [0-9]+ ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		lrLbl.tool.process(lrLbl, false);
		assertNull(((org.antlr.v4.tool.LeftRecursiveRule) lrLbl.getRule("e")).getUnlabeledAltASTs());

		// GrammarLexerAliasExtractor lit with child
		GrammarAST fakeAlt = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST litWithChild = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'"));
		litWithChild.addChild(new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "OPT")));
		fakeAlt.addChild(litWithChild);
		java.lang.reflect.Method exAlt = org.antlr.v4.tool.GrammarLexerAliasExtractor.class
			.getDeclaredMethod("extractAltLiteral", org.antlr.runtime.tree.Tree.class);
		exAlt.setAccessible(true);
		assertNull(exAlt.invoke(null, fakeAlt));

		// GrammarParserInterpreter BailButConsumeErrorStrategy recover() on non-EOF, repeated error, and EOF
		Grammar bailG = new Grammar("grammar BailG;\ns : ('a' 'b' | 'c' 'd') ('a' 'b' | 'c' 'd') ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		bailG.tool.process(bailG, false);
		for (String badIn : new String[] { "d d", "" }) {
			org.antlr.v4.runtime.CommonTokenStream bts = new org.antlr.v4.runtime.CommonTokenStream(bailG.createLexerInterpreter(CharStreams.fromString(badIn)));
			org.antlr.v4.tool.GrammarParserInterpreter bgpi = bailG.createGrammarParserInterpreter(bts);
			bgpi.removeErrorListeners();
			bgpi.setErrorHandler(new org.antlr.v4.tool.GrammarParserInterpreter.BailButConsumeErrorStrategy());
			bgpi.parse(0);
		}

		// Rule helpers: getOriginalNumberOfAlts, getUnlabeledAltASTs, resolveToAttribute null scope, resolvesToAttributeDict, resolveToRule, equals, toString
		Grammar ruleG = new Grammar(
			"grammar RuleG;\ns[int p] returns [int q] : id=ID ids+=ID subLbl=sub | ('y' 'y' | 'w' 'w') ;\n" +
			"lblOnly : 'a' # A | 'b' # B ;\nsub : 'z' ;\nID : [a-z]+ ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		ruleG.tool.process(ruleG, false);
		Rule rs = ruleG.getRule("s");
		assertEquals(2, rs.getOriginalNumberOfAlts());
		assertEquals(2, rs.getUnlabeledAltASTs().size());
		assertNull(ruleG.getRule("lblOnly").getUnlabeledAltASTs());
		assertNull(rs.resolveToAttribute("ids", "text", null));
		assertTrue(rs.resolvesToAttributeDict("id", null));
		assertFalse(rs.resolvesToAttributeDict("nope", null));
		assertEquals(rs, rs.resolveToRule("s"));
		assertEquals(ruleG.getRule("sub"), rs.resolveToRule("subLbl"));
		assertEquals(ruleG.getRule("sub"), rs.resolveToRule("sub"));
		assertFalse(rs.equals("notARule"));
		assertFalse(rs.equals(ruleG.getRule("sub")));
		assertTrue(rs.toString().contains("args=") && rs.toString().contains("retvals="));

		// tool/ast constructors, GrammarRootAST null checks, GrammarAST helpers, RuleAST.getLexerAction
		CommonToken tok = new CommonToken(ANTLRParser.ID, "x");
		assertNotNull(new ActionAST(ANTLRParser.ACTION));
		assertNotNull(new ActionAST(ANTLRParser.ACTION, tok));
		assertNotNull(new AltAST(ANTLRParser.ALT, tok));
		assertNotNull(new PredAST(ANTLRParser.SEMPRED));
		assertNotNull(new PredAST(ANTLRParser.SEMPRED, tok));
		assertNotNull(new RuleRefAST(ANTLRParser.RULE_REF));
		assertNotNull(new RuleRefAST(ANTLRParser.RULE_REF, tok));
		assertNotNull(new TerminalAST(ANTLRParser.TOKEN_REF));
		try {
			new GrammarRootAST(tok, null);
			fail("Expected NPE");
		}
		catch (NullPointerException expected) { }
		try {
			new GrammarRootAST(ANTLRParser.GRAMMAR, tok, null);
			fail("Expected NPE");
		}
		catch (NullPointerException expected) { }
		try {
			new GrammarRootAST(ANTLRParser.GRAMMAR, tok, "G", null);
			fail("Expected NPE");
		}
		catch (NullPointerException expected) { }
		GrammarRootAST emptyRoot = new GrammarRootAST(ANTLRParser.GRAMMAR, tok, new CommonTokenStream());
		assertNull(emptyRoot.getGrammarName());
		RuleAST sAst = rs.ast;
		AltAST altAst = (AltAST) sAst.getFirstDescendantWithType(ANTLRParser.ALT);
		assertEquals(altAst, altAst.getOutermostAltNode());
		assertEquals(altAst, ((GrammarAST) altAst.getChild(0)).getOutermostAltNode());
		AltAST innerAlt = (AltAST) ((GrammarAST) rs.alt[2].ast.getChild(0)).getFirstDescendantWithType(ANTLRParser.ALT);
		assertEquals(rs.alt[2].ast, innerAlt.getOutermostAltNode());
		assertNull(new GrammarAST(tok).getOutermostAltNode());
		assertNull(new GrammarAST(tok).getFirstDescendantWithType(ANTLRParser.SEMI));
		assertNull(sAst.getFirstDescendantWithType(ANTLRParser.SEMI));
		assertNotNull(sAst.toTokenString());

		LexerGrammar actLg = new LexerGrammar(
			"lexer grammar ActLg;\nA : 'a' { int k = 1; } ;\nB : 'b' ;\nC : 'c' | 'd' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		assertNotNull(actLg.getRule("A").ast.getLexerAction());
		assertNull(actLg.getRule("B").ast.getLexerAction());
		assertNull(actLg.getRule("C").ast.getLexerAction());
	}
}
