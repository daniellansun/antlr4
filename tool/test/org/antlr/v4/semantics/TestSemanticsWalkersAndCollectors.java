/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.ATNOptimizer;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelWalker;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.gui.TestRig;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LabelElementPair;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolMessage;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.antlr.v4.unicode.UnicodeData;
import org.junit.Test;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.misc.MultiMap;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link SemanticPipeline} fallbacks, {@link RuleCollector},
 * {@link SymbolCollector}, {@link SymbolChecks}, {@link BlankActionSplitterListener},
 * and semantic error/codegen entry-kind branches.
 */
public class TestSemanticsWalkersAndCollectors extends BaseTest {

	private static boolean hasMsg(List<ANTLRMessage> msgs, ErrorType type) {
		for (ANTLRMessage m : msgs) if (m.getErrorType() == type) return true;
		return false;
	}

	private static List<ANTLRMessage> msgsOf(List<ANTLRMessage> msgs, ErrorType type) {
		List<ANTLRMessage> out = new ArrayList<ANTLRMessage>();
		for (ANTLRMessage m : msgs) if (m.getErrorType() == type) out.add(m);
		return out;
	}

	private static boolean firstPredCtxDep(ATN atn) {
		for (ATNState s : atn.states) {
			if (s == null) continue;
			for (int i = 0; i < s.getNumberOfTransitions(); i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition) return ((PredicateTransition) t).isCtxDependent;
			}
		}
		throw new AssertionError("No PredicateTransition found");
	}

	private static Grammar processWithCapture(String text, ErrorQueue eq, String langOverride, boolean werr) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		tool.warnings_are_errors = werr;
		if (langOverride != null) tool.grammarOptions = Collections.singletonMap("language", langOverride);
		GrammarRootAST root = tool.parse("Test.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		if (langOverride != null) root.cmdLineOptions = tool.grammarOptions;
		Grammar g = tool.createGrammar(root);
		g.fileName = "Test.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testLegacyFallbacksSemanticPipelineAndEngineBranches() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. LegacySemanticFallback all 4 entry points & BasicSemanticChecks delegators
		GrammarRootAST legRoot = tool.parseGrammarFromString(
			"grammar LegacySem; options { language = Java; } tokens { EXTRA } @header {} start : a=ID 'x'<assoc=right> sub | ; sub : ID ; ID : [a-z]+ ;");
		Grammar legG = new Grammar(tool, legRoot);
		RuleCollectorData rd = LegacySemanticFallback.collectRules(legG, legRoot);
		for (Rule r : rd.rules.values()) legG.defineRule(r);
		LegacySemanticFallback.checkBasicSemantics(legG, rd);
		SymbolCollectorData sd = LegacySemanticFallback.collectSymbols(legG, legRoot);
		assertTrue(sd.strings.contains("'x'") && !sd.rulerefs.isEmpty() && !sd.tokensDefs.isEmpty() && !sd.namedActions.isEmpty());
		LegacySemanticFallback.checkTransformedRule(legG, legG.getRule("start").ast);

		GrammarRootAST dRoot = tool.parseGrammarFromString("grammar BscDeleg; r : ID 'a' ; ID : 'a' ;");
		Grammar dg = new Grammar(tool, dRoot);
		RuleCollector rc = new RuleCollector(dg);
		rc.process(dRoot);
		for (Rule r : rc.rules.values()) dg.defineRule(r);
		BasicSemanticChecks bsc = new BasicSemanticChecks(dg, rc);
		assertSame(tool.errMgr, bsc.getErrorManager());
		assertTrue(bsc.legalGrammarOption("language") && !bsc.legalGrammarOption("notAnOption"));
		bsc.checkGrammarName(((GrammarAST) dRoot.getChild(0)).getToken());
		bsc.checkNumRules((GrammarAST) dRoot.getFirstChildWithType(ANTLRParser.RULES));
		bsc.checkNumPrequels(Collections.<GrammarAST>emptyList(), Collections.<GrammarAST>emptyList(), Collections.<GrammarAST>emptyList());
		bsc.checkInvalidRuleDef(((GrammarAST) dg.getRule("r").ast.getChild(0)).getToken());
		bsc.currentRuleName = "ID";
		bsc.checkInvalidRuleRef(((GrammarAST) dg.getRule("r").ast.getChild(0)).getToken());
		bsc.checkTokenDefinition(((GrammarAST) dg.getRule("ID").ast.getChild(0)).getToken());
		dg.importedGrammars = Collections.<Grammar>emptyList();
		bsc.checkImport(((GrammarAST) dRoot.getChild(0)).getToken());
		org.antlr.runtime.CharStream cs = ((GrammarAST) dRoot.getChild(0)).getToken().getInputStream();
		CommonToken kt = new CommonToken(cs, ANTLRParser.ID, 0, 0, 4);
		kt.setText("assoc");
		CommonToken vt = new CommonToken(cs, ANTLRParser.ID, 0, 0, 4);
		vt.setText("right");
		RuleRefAST rr = new RuleRefAST(new CommonToken(cs, ANTLRParser.RULE_REF, 0, 0, 0));
		rr.token.setText("r");
		TerminalAST term = new TerminalAST(new CommonToken(cs, ANTLRParser.TOKEN_REF, 0, 0, 1));
		term.token.setText("ID");
		GrammarAST ok = new GrammarAST(kt), ov = new GrammarAST(vt);
		bsc.checkOptions(dRoot, ok.token, ov);
		bsc.checkElementOptions(term, ok, ov);
		bsc.checkRuleRefOptions(rr, ok, ov);
		bsc.checkTokenOptions(term, ok, ov);
		bsc.checkElementIsOuterMostInSingleAlt((GrammarAST) ((GrammarAST) dg.getRule("r").ast.getFirstChildWithType(ANTLRParser.BLOCK)).getChild(0).getChild(0));
		BlockAST optP = new BlockAST(ANTLRParser.BLOCK);
		optP.addChild(ok);
		bsc.blockOption(ok, ov);
		bsc.importGrammar(null, new GrammarAST(new CommonToken(cs, ANTLRParser.ID, 0, 0, 4)));

		// 2. DirectRuleIssueChecker & SemanticPipeline legacy fallbacks + null/no-rules/duplicate-literal/hasTypeOrMoreCommand
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			ErrorQueue e1 = new ErrorQueue();
			Tool t1 = ToolTestSupport.newQuietTool(e1);
			GrammarRootAST cAst = t1.parseGrammarFromString("grammar RC; start : ok missingRule EOF ; ok : ID ; ID : ok ;");
			cAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "777")));
			assertTrue(t1.checkForRuleIssues(new Grammar(t1, cAst)));
			assertTrue(hasMsg(e1.errors, ErrorType.UNDEFINED_RULE_REF) && hasMsg(e1.errors, ErrorType.PARSER_RULE_REF_IN_LEXER_RULE));

			ErrorQueue e2 = new ErrorQueue();
			Tool t2 = ToolTestSupport.newQuietTool(e2);
			GrammarRootAST lAst = t2.parseGrammarFromString("lexer grammar RL; A : EOF | B | MISSING ; fragment B : 'b' ;");
			lAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "888")));
			assertTrue(t2.checkForRuleIssues(new LexerGrammar(t2, lAst)));
			assertTrue(hasMsg(e2.errors, ErrorType.UNDEFINED_RULE_REF));

			Grammar gNull = new Grammar(t1, t1.parseGrammarFromString("grammar SN; r : 'a' ;"));
			gNull.ast = null;
			new SemanticPipeline(gNull).process();

			GrammarRootAST badRoot = t1.parseGrammarFromString("grammar SF; r : sub ID ; sub : 'a' ; ID : 'b' ;");
			badRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "999")));
			Grammar gFall = new Grammar(t1, badRoot);
			SemanticPipeline sp = new SemanticPipeline(gFall);
			sp.process();
			SymbolCollector sc = new SymbolCollector(gFall);
			sc.process(badRoot);
			sp.identifyStartRules(sc);
			assertFalse(gFall.getRule("sub").isStartRule);
			RuleAST badRule = (RuleAST) gFall.getRule("r").ast.dupTree();
			badRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "888")));
			SemanticPipeline.checkTransformedRule(gFall, badRule);
			assertNotNull(std.err());
		}

		// Duplicate literal alias clearing + empty lexer + hasTypeOrMoreCommand edge cases
		new LexerGrammar("lexer grammar DLTok; tokens { lowerTok, UP } T1 : 'a' ;", SILENT);
		LexerGrammar dupLex = new LexerGrammar("lexer grammar DL; T1 : 'same' ; T2 : 'same' ; C : 'c' -> more ; D : 'd' -> type(T1) ;", SILENT);
		assertFalse(dupLex.stringLiteralToTypeMap.containsKey("'same'"));
		int t1Type = dupLex.getTokenType("T1");
		while (dupLex.typeToStringLiteralList.size() <= t1Type) dupLex.typeToStringLiteralList.add(null);
		dupLex.typeToStringLiteralList.set(t1Type, "'same'");
		dupLex.stringLiteralToTypeMap.put("'same'", t1Type);
		SemanticPipeline lp = new SemanticPipeline(dupLex);
		lp.assignLexerTokenTypes(dupLex, Collections.<GrammarAST>emptyList());
		assertNull(dupLex.typeToStringLiteralList.get(t1Type));
		assertFalse(lp.hasTypeOrMoreCommand(new Rule(dupLex, "NA", null, 1)));
		RuleAST nbAst = new RuleAST(ANTLRParser.RULE);
		nbAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "NB")));
		assertFalse(lp.hasTypeOrMoreCommand(new Rule(dupLex, "NB", nbAst, 1)));
		RuleAST obAst = new RuleAST(ANTLRParser.RULE);
		obAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "OB")));
		BlockAST ob = new BlockAST(ANTLRParser.BLOCK);
		ob.addChild(new GrammarAST(ANTLRParser.OPTIONS));
		AltAST laa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST in = new AltAST(ANTLRParser.ALT);
		in.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		laa.addChild(in);
		laa.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "more")));
		ob.addChild(laa);
		obAst.addChild(ob);
		assertTrue(lp.hasTypeOrMoreCommand(new Rule(dupLex, "OB", obAst, 1)));

		GrammarRootAST noRulesLex = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
		noRulesLex.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "NoRulesLex")));
		LexerGrammar emptyLex = new LexerGrammar(tool, noRulesLex);
		new SemanticPipeline(emptyLex).assignLexerTokenTypes(emptyLex, Collections.<GrammarAST>emptyList());
	}

	@Test
	public void testBasicSemanticCheckEngineSymbolChecksRuleCollectorAndAttributes() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// BasicSemanticCheckEngine & SymbolChecks & RuleCollectorData & AttributeChecks edge branches
		ErrorQueue bsEq = new ErrorQueue();
		Grammar gTrans = new Grammar(
			"grammar TransBase;\noptions { k=1; caseInsensitive=bogusVal; }\noptions { bogusGramOpt=1; }\ntokens { A }\ntokens { B }\n" +
			"import ImpA;\nimport ImpB;\n" +
			"r1 options { baseContext = r2; } : 'a' #l1 ;\nr2 options { baseContext = r3; } : 'b' ;\nr3 : 'c' ;\n" +
			"r4 options { baseContext = r3; } : 'd' #l4 ;\nr5 options { bogusParRuleOpt=1; } : (options { k=1; } : 'e') {true}?<bogusPred=1> r3<bogusR=1> ;\n", bsEq);
		assertTrue(hasMsg(bsEq.errors, ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE)
			&& hasMsg(bsEq.errors, ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP)
			&& hasMsg(bsEq.errors, ErrorType.REPEATED_PREQUEL) && hasMsg(bsEq.warnings, ErrorType.ILLEGAL_OPTION));

		ErrorQueue lexBsEq = new ErrorQueue();
		new LexerGrammar("lexer grammar LBs; lowerRule : 'a' ; A options { baseContext=x; bogusLOpt=1; } : (options { bogusLB=1; } : 'a') " +
			"'a'<assoc=right> { $text; $x = 1; } ;",
			lexBsEq);
		assertTrue(hasMsg(lexBsEq.errors, ErrorType.PARSER_RULES_NOT_ALLOWED) && hasMsg(lexBsEq.errors, ErrorType.LEXER_RULE_CANNOT_HAVE_BASE_CONTEXT));

		ErrorQueue ciEq = new ErrorQueue();
		new LexerGrammar("lexer grammar CiOk; A options { caseInsensitive = true; } : 'a' | '\\u{10400}'..'\\u{10427}' ;", ciEq);
		assertTrue(ciEq.errors.isEmpty());

		// Invalid imports + qualified missing rule
		ToolTestSupport.writeUtf8(dir, "ImpLex.g4", "lexer grammar ImpLex; A : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "ImpPar.g4", "parser grammar ImpPar; p : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "SelfNameParser.g4", "parser grammar SelfNameParser; p : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "DelSym.g4", "grammar DelSym; existing : 'x' ;");
		File pImpL = ToolTestSupport.writeUtf8(dir, "ParImpLex.g4", "parser grammar ParImpLex; import ImpLex; r : A ;");
		File lImpP = ToolTestSupport.writeUtf8(dir, "LexImpPar.g4", "lexer grammar LexImpPar; import ImpPar; A : 'a' ;");
		File selfImp = ToolTestSupport.writeUtf8(dir, "SelfName.g4", "grammar SelfName; import SelfNameParser; r : p ;");
		File rootSym = ToolTestSupport.writeUtf8(dir, "RootSym.g4", "grammar RootSym; import DelSym; r : DelSym.missingRule ;");
		ErrorQueue impEq = new ErrorQueue();
		Tool impTool = ToolTestSupport.newQuietTool(impEq, "-lib", dir.getAbsolutePath());
		for (File f : new File[] { pImpL, lImpP, selfImp, rootSym }) impTool.process(impTool.loadGrammar(f.getAbsolutePath()), false);
		assertTrue(hasMsg(impEq.errors, ErrorType.INVALID_IMPORT));

		// Direct BasicSemanticCheckEngine, RuleCollectorData, SymbolChecks, AttributeChecks edge guards
		GrammarRootAST bcRoot = tool.parseGrammarFromString("grammar Bc; r1 : 'a' #lblA | 'b' #lblB ; r2 : 'c' ;");
		Grammar bcG = new Grammar(tool, bcRoot);
		RuleCollectorData rcd = new RuleCollectorData(bcG);
		rcd.processGrammar(bcRoot);
		rcd.rules.get("r2").setBaseContext("missingBase");
		RuleAST rNoBlkAst = new RuleAST(ANTLRParser.RULE);
		rNoBlkAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "rNB")));
		Rule rNoBlk = new Rule(bcG, "rNB", rNoBlkAst, 1);
		rNoBlk.setBaseContext("r1");
		rcd.rules.put("rNB", rNoBlk);
		BasicSemanticCheckEngine eng = new BasicSemanticCheckEngine(bcG, rcd);
		eng.finishGrammar(bcRoot, (GrammarAST) bcRoot.getChild(0));
		assertTrue(hasMsg(eq.errors, ErrorType.BASE_CONTEXT_MUST_BE_RULE_NAME));
		Rule r1 = rcd.rules.get("r1");
		eng.finishRule(r1.ast, (GrammarAST) r1.ast.getChild(0), (GrammarAST) r1.ast.getFirstChildWithType(ANTLRParser.BLOCK));
		for (GrammarAST mNode : new GrammarAST[] {
			new GrammarAST(ANTLRParser.MODE),
			new GrammarAST(ANTLRParser.MODE) {{ addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, ""))); }},
			new GrammarAST(ANTLRParser.MODE) {{ addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, (String) null))); }}
		}) {
			eng.enterMode(mNode);
			eng.exitMode(mNode);
		}
		assertEquals(LexerGrammar.DEFAULT_MODE_NAME, eng.currentModeName);
		eng.discoverLexerRule(new RuleAST(ANTLRParser.RULE), new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX")), null, null,
			new BlockAST(ANTLRParser.BLOCK));
		eng.discoverLexerRule(new RuleAST(ANTLRParser.RULE), new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX2")),
			Collections.singletonList(new GrammarAST(new CommonToken(ANTLRParser.PUBLIC, "public"))), new BlockAST(ANTLRParser.BLOCK));
		eng.finishRule(new RuleAST(ANTLRParser.RULE) {{ addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX"))); }},
			new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX")), new BlockAST(ANTLRParser.BLOCK));
		eng.checkAssocElementOption = false;
		TerminalAST tokA = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		tokA.g = gTrans;
		new AltAST(ANTLRParser.ALT).addChild(tokA);
		eng.elementOption(tokA, new GrammarAST(new CommonToken(new ANTLRStringStream("assoc"), ANTLRParser.ID, 0, 0, 4)),
			new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		PredAST pOpt = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		pOpt.g = gTrans;
		eng.elementOption(pOpt, new GrammarAST(new CommonToken(new ANTLRStringStream("fail"), ANTLRParser.ID, 0, 0, 3)), null);

		// RuleCollectorData.extractCaseInsensitiveOption malformed & unknown options
		GrammarAST lxOpts = new GrammarAST(ANTLRParser.OPTIONS);
		lxOpts.addChild(new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "=")));
		GrammarAST o1 = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		o1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		o1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "v")));
		lxOpts.addChild(o1);
		GrammarAST o2 = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		o2.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "caseInsensitive")));
		o2.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "maybe")));
		lxOpts.addChild(o2);
		RuleAST lxR = new RuleAST(ANTLRParser.RULE);
		lxR.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "LX3")));
		BlockAST lxB = new BlockAST(ANTLRParser.BLOCK);
		lxB.addChild(new AltAST(ANTLRParser.ALT));
		rcd.discoverLexerRule(lxR, (GrammarAST) lxR.getChild(0), Collections.<GrammarAST>emptyList(), lxOpts, lxB);
		assertTrue(rcd.rules.containsKey("LX3"));

		// SymbolChecks & AttributeChecks
		ErrorQueue symEq = new ErrorQueue();
		Grammar gSym = new Grammar(
			"grammar SymBr;\nstart : a=sub | sub[1] | needArg ;\n" +
			"sub options { baseContext = baseR; } : ID #myAlt ;\n" +
			"baseR : ID #baseAlt ;\nneedArg[int k] locals [int k] : ID ;\nID : [a-z]+ ;\n", symEq);
		assertTrue(symEq.errors.toString(), hasMsg(symEq.errors, ErrorType.RULE_HAS_NO_ARGS));
		assertTrue(symEq.errors.toString(), hasMsg(symEq.errors, ErrorType.MISSING_RULE_ARGS));
		ErrorQueue symUndefEq = new ErrorQueue();
		new Grammar("grammar SymBrUndef; start options { baseContext = start; } : noRule[1] ;", symUndefEq);
		assertTrue(symUndefEq.errors.toString(), hasMsg(symUndefEq.errors, ErrorType.UNDEFINED_RULE_REF));
		ErrorQueue lrLblEq = new ErrorQueue();
		new Grammar("grammar SymLrLbl; other : 'b' ; e : a=e '+' e | a=other ;", lrLblEq);
		assertTrue(lrLblEq.errors.toString(), hasMsg(lrLblEq.errors, ErrorType.LABEL_TYPE_CONFLICT));
		ErrorQueue attrEq = new ErrorQueue();
		new Grammar("grammar AttrBr; sub : t=ID { $missing = 1; int k = $t.doesNotExist; int q = $sub.missing; } ; ID : [a-z]+ ;", attrEq);
		assertTrue(attrEq.errors.toString(), hasMsg(attrEq.errors, ErrorType.UNKNOWN_ATTRIBUTE_IN_SCOPE));
		ErrorQueue lexAttrEq = new ErrorQueue();
		new LexerGrammar("lexer grammar LexAttr; A : 'a' { $x = 1; int y = $z; } ;", lexAttrEq);
		assertTrue(lexAttrEq.errors.toString(), hasMsg(lexAttrEq.errors, ErrorType.ATTRIBUTE_IN_LEXER_ACTION));
		SymbolCollector legacySc = new SymbolCollector(gSym);
		legacySc.tokenIDRefs.add(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		SymbolChecks sc = new SymbolChecks(gSym, legacySc);
		sc.checkActionRedefinitions(null);
		Rule sub = gSym.getRule("sub");
		sub.alt[1].labelDefs.map("nullLbl", new LabelElementPair(gSym, null, new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")), ANTLRParser.ASSIGN));
		AltAST emptyAlt = new AltAST(ANTLRParser.ALT);
		emptyAlt.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, ""));
		sub.alt[1].labelDefs.map("emptyAlt", new LabelElementPair(gSym, emptyAlt, new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")), ANTLRParser.ASSIGN));
		sc.checkForLabelConflicts(Collections.singletonList(sub));
		sub.setBaseContext("totallyMissing");
		sc.checkForLabelConflicts(Collections.singletonList(sub));
		Attribute noTok = new Attribute("dupAttr");
		noTok.token = null;
		sub.args = new AttributeDict();
		sub.args.add(noTok);
		sub.retvals = new AttributeDict();
		sub.retvals.add(new Attribute("dupAttr"));
		sc.checkForAttributeConflicts(sub);
		GrammarAST dotNode = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "Imp")));
		dotNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		gSym.importedGrammars = Collections.<Grammar>emptyList();
		gSym.tool.log = true;
		sc.checkForQualifiedRuleIssues(gSym, Collections.singletonList(dotNode));
		sc.checkForQualifiedRuleIssues(gSym, Collections.<GrammarAST>emptyList());

		// Channel conflicts, repeated literals, unreachable lexer tokens
		ErrorQueue chEq = new ErrorQueue();
		new LexerGrammar("lexer grammar LC1; channels { A } A : 'a' ;", chEq);
		new LexerGrammar("lexer grammar LC2; channels { M } A : 'a' -> mode(M) ; mode M; B : 'b' ;", chEq);
		assertTrue(chEq.errors.size() >= 2);
		ErrorQueue unEq = new ErrorQueue();
		new LexerGrammar("lexer grammar LU; A : 'a' ; B : 'a' ; C : 'a' -> skip ;", unEq);
		assertFalse(unEq.warnings.isEmpty());
		Grammar repLit = new Grammar("grammar RepLit; s : 'x' ; A : 'x' ; B : 'x' ;", SILENT);
		assertTrue(repLit.getTokenType("'x'") == Token.INVALID_TYPE || repLit.tool.errMgr.warnings > 0);
	}

	@Test
	public void testCodegenEntryKindsErrorEmitAndHwBranchesSweep() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);

		// 1. OuterAltEntryKind classification + TestRig -msll direct execution on ambiguous .g4
		Grammar gk = new Grammar("grammar Kinds;\nsingle : A # SingleL ;\nll1 : A # L1A | B # L1B ;\nllStar : A B # LLA | A C # LLB ;\nplain : " +
			"A ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n",
			SILENT);
		gk.tool.process(gk, false);
		CodeGenerator kGen = new CodeGenerator(gk);
		ParserFactory kPf = new ParserFactory(kGen);
		OutputModelController kCtrl = new OutputModelController(kPf);
		kPf.setController(kCtrl);
		ParserFile pf = (ParserFile) kCtrl.buildParserOutputModel(false);
		Set<OuterAltEntryKind> kinds = EnumSet.noneOf(OuterAltEntryKind.class);
		for (RuleFunction rf : pf.parser.funcs) {
			for (SrcOp op : rf.code) {
				if (op instanceof CodeBlockForOuterMostAlt) kinds.add(((CodeBlockForOuterMostAlt) op).entryKind);
				else if (op instanceof LL1AltBlock) for (CodeBlockForAlt a : ((LL1AltBlock) op).alts)
					if (a instanceof CodeBlockForOuterMostAlt) kinds.add(((CodeBlockForOuterMostAlt) a).entryKind);
			}
		}
		assertTrue(kinds.contains(OuterAltEntryKind.DIRECT_INIT)
			&& kinds.contains(OuterAltEntryKind.DEFERRED_SYNC_FUSED)
			&& kinds.contains(OuterAltEntryKind.MERGED_ALT1));

		File ambFile = ToolTestSupport.writeUtf8(dir, "AmbCli.g4",
			"grammar AmbCli; s : p1 | p2 ; p1 : A B ; p2 : A B ; A : 'a' ; B : 'b' ; WS : [ \\t\\r\\n]+ -> skip ;");
		File ambIn = ToolTestSupport.writeUtf8(dir, "in.txt", "a b");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { ambFile.getAbsolutePath(), "s", "-msll", "-tree", "-tokens", "-diagnostics", ambIn.getAbsolutePath() }).process();
			assertTrue(std.out().contains("(s (p1 a b))") && std.out().contains("(s (p2 a b))") && std.err().contains("MSLL: trees=2"));
		}

		// 2. OutputModelWalker, LeftRecursiveRule metadata, Alternative.resolve*, Grammar/JavaTarget/ErrorManager emit
		Grammar g2 = new Grammar(
			"grammar T2;\noptions { superClass=Base; }\ne : e '*' e | e '+' e | e '?' | '-' e | '(' e ')' | ID ;\n" +
			"s : x=ID y+=ID* z=a | ID+ | INT* | 'x'? | . ;\na : INT ;\nID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\n]+ -> skip ;\n", SILENT);
		g2.tool.process(g2, false);
		LeftRecursiveRule lr = (LeftRecursiveRule) g2.getRule("e");
		assertNotNull(lr.toString());
		assertTrue(lr.getOriginalNumberOfAlts() >= 3);
		Rule sr = g2.getRule("s");
		for (int i = 1; i <= sr.numberOfAlts; i++) {
			Alternative alt = sr.alt[i];
			if (alt == null) continue;
			assertNotNull(alt.toString());
			alt.resolveToAttribute("x", null);
			alt.resolveToAttribute("y", null);
			alt.resolveToRule("a");
			alt.resolveToRule("s");
			alt.resolveToRule("nope");
			alt.resolvesToLabel("x", null);
			alt.resolvesToListLabel("y", null);
			alt.resolvesToToken("x", null);
			alt.resolvesToAttributeDict("x", null);
		}
		assertNotNull(g2.getRule(0));
		assertNull(g2.getRule("missing"));
		assertNotNull(g2.getTokenDisplayName(1));
		assertNotNull(g2.getTokenName(1));
		assertNotNull(g2.getTokenNames());
		assertNotNull(g2.getTokenLiteralNames());
		assertNotNull(g2.getTokenSymbolicNames());
		assertNotNull(g2.ast.getNodesWithType(null));
		for (Rule r : g2.rules.values()) if (r.ast != null) {
			assertNotNull(r.ast.getRuleName());
			assertNotNull(r.ast.dupNode());
			r.ast.isLexerRule();
		}

		CodeGenerator g2Gen = new CodeGenerator(g2);
		ParserFactory g2Pf = new ParserFactory(g2Gen);
		OutputModelController g2Ctrl = new OutputModelController(g2Pf);
		g2Pf.setController(g2Ctrl);
		OutputModelObject fileObj = g2Ctrl.buildParserOutputModel(false);
		assertNotNull(new OutputModelWalker(g2.tool, g2Gen.getTarget().getTemplates()).walk(fileObj, false));
		JavaTarget jt = (JavaTarget) g2Gen.getTarget();
		assertNotNull(jt.getTargetStringLiteralFromString("a\nb\tc"));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(g2Gen, "'\\n'", true));
		assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(g2Gen, "'a'", false));
		assertFalse(jt.needsHeader());
		assertNotNull(jt.getRuleFunctionContextStructName(sr));

		Tool errTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		ErrorManager em = errTool.errMgr;
		for (ErrorType et : new ErrorType[] { ErrorType.CANNOT_WRITE_FILE, ErrorType.INVALID_CMDLINE_ARG, ErrorType.ERROR_READING_IMPORTED_GRAMMAR,
			ErrorType.INTERNAL_ERROR, ErrorType.SYNTAX_ERROR, ErrorType.UNDEFINED_RULE_REF, ErrorType.EPSILON_CLOSURE, ErrorType.ILLEGAL_OPTION }) {
			em.emit(et, new ToolMessage(et, "a", "b", "c"));
			em.emit(et, new ToolMessage(et, "a", "b", "c"));
		}
		assertTrue(em.warnings >= 1);

		// Complex actions / -Werror / -message-format gnu & vs2005 / modes
		writeFile(tmpdir, "CA.g4",
			"grammar CA; @members { int c; } s : a[1] ; a[int i] returns [int j] : ID { $j = $i + 1; $a::j = 2; System.out.println($ID.text); } ; ID : [a-z]+ ;");
		antlr("CA.g4", false, "-listener", "-visitor");
		writeFile(tmpdir, "W.g4", "grammar W; s : 'x' | 'x' ; WS : [ \\n]+ -> skip ;");
		antlr("W.g4", false, "-Werror", "-message-format", "gnu");
		antlr("W.g4", false, "-message-format", "vs2005");

		// 3. Hand-written branch sweep (ParserATNFactory NoTrack + precedence epsilon,
		//    LexerATNFactory zeroCmd + TOKEN_REF set, ATNOptimizer NotSet, UnicodeData & CharSupport)
		Grammar gPf = new Grammar("grammar PfRem; r : ('a')* ('b')+ ;", SILENT);
		class NoTrackPf extends ParserATNFactory {
			NoTrackPf(Grammar g) { super(g); }
			@Override protected boolean trackEpsilonClosureBlocks() { return false; }
			void callEps(ATNState a, ATNState b) { epsilon(a, b, false); }
		}
		NoTrackPf pfNt = new NoTrackPf(gPf);
		assertNotNull(pfNt.createATN());
		pfNt.setCurrentRuleName("r");
		pfNt.setCurrentOuterAlt(1);
		ATNState sA = pfNt.newState(), sB = pfNt.newState();
		sA.addTransition(new EpsilonTransition(sB, 1));
		pfNt.callEps(sA, sB);
		assertEquals(2, sA.getNumberOfTransitions());
		ATNFactory.Handle hs = pfNt.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		assertNotNull(pfNt.block(new BlockAST(ANTLRParser.BLOCK), null, Collections.singletonList(hs)));

		LexerGrammar lg = new LexerGrammar("lexer grammar LexRem; A : [-a-z0-9-] ; B : [a-c-d] ; C : [\\p{Nd}-x] ;", SILENT);
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);
		lf.codegenTemplates = new STGroupString("LexerZeroCmdCommand() ::= \"z();\"\n");
		assertNotNull(lf.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "zeroCmd"))));
		assertNotNull(lf.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "zeroCmd")), new GrammarAST(new CommonToken(ANTLRParser.ID, "arg1"))));
		assertNotNull(lf.set(new GrammarAST(ANTLRParser.SET),
			Collections.<GrammarAST>singletonList(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"))), false));

		ATN optAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState nrs = new RuleStartState();
		nrs.ruleIndex = 0;
		RuleStopState nrstop = new RuleStopState();
		nrstop.ruleIndex = 0;
		nrs.stopState = nrstop;
		BasicBlockStartState ndec = new BasicBlockStartState();
		ndec.ruleIndex = 0;
		BlockEndState nbend = new BlockEndState();
		nbend.ruleIndex = 0;
		ndec.endState = nbend;
		BasicState ns1 = new BasicState();
		ns1.ruleIndex = 0;
		BasicState ns2 = new BasicState();
		ns2.ruleIndex = 0;
		optAtn.addState(nrs);
		optAtn.addState(nrstop);
		optAtn.addState(ndec);
		optAtn.addState(nbend);
		optAtn.addState(ns1);
		optAtn.addState(ns2);
		optAtn.defineDecisionState(ndec);
		optAtn.ruleToStartState = new RuleStartState[] { nrs };
		optAtn.ruleToStopState = new RuleStopState[] { nrstop };
		ns1.addTransition(new SetTransition(nbend, IntervalSet.of('a', 'b')));
		ns2.addTransition(new NotSetTransition(nbend, IntervalSet.of('a', 'c')));
		ndec.addTransition(new EpsilonTransition(ns1));
		ndec.addTransition(new EpsilonTransition(ns2));
		nrs.addTransition(new EpsilonTransition(ndec));
		nbend.addTransition(new EpsilonTransition(nrstop));
		ATNOptimizer.optimize(lg, optAtn);
		assertEquals(2, ndec.getNumberOfTransitions());

		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints("NonExistentPropertyXYZ"));
		assertNotNull(UnicodeData.getPropertyCodePoints("Emoji"));
		assertNotNull(UnicodeData.getPropertyCodePoints("Script=Greek"));
		assertNotNull(UnicodeData.getPropertyCodePoints("InBasic_Latin"));
		assertEquals(-1, CharSupport.getCharValueFromGrammarCharLiteral(null));
		assertEquals(-1, CharSupport.getCharValueFromGrammarCharLiteral("x"));
		assertEquals("'\\''", CharSupport.getANTLRCharLiteralForChar('\''));
		assertNotNull(CharSupport.getANTLRCharLiteralForChar(-1));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\q'"));
	}

	@Test
	public void testRemainingSemanticsListenerChecksAndLeftFactorBranches() throws Exception {
		BlankActionSplitterListener blank = new BlankActionSplitterListener();
		blank.templateInstance("$st(x={y})");
		blank.indirectTemplateInstance("%st(x={y})");
		blank.setExprAttribute("%x.y = z;");
		blank.setSTAttribute("%x.y = z;");
		blank.templateExpr("%{foo}");

		ErrorQueue eqLex = new ErrorQueue();
		new LexerGrammar("lexer grammar LexQual;\nA : 'a' { $x.y; } ;\n", eqLex);
		assertFalse(eqLex.errors.isEmpty());

		ErrorQueue eqAttr = new ErrorQueue();
		new Grammar("grammar AttrUnk;\ns : j ;\nj : 'j' { $s::nope = 1; } ;\n", eqAttr);
		assertFalse(eqAttr.errors.isEmpty());

		Grammar lf = new Grammar("grammar LF;\ns @leftfactor{e} : a e | b e | c ;\na : 'a' ; b : 'b' ; c : 'c' ; e : 'e' ;\n", SILENT);
		assertNotNull(lf.getRule("s"));
		try {
			new Grammar("grammar LFChain;\ns @leftfactor{a,b} : a b | c ;\na : 'a' ; b : 'b' ; c : 'c' ;\n", SILENT);
			fail("Expected UnsupportedOperationException for chained left factoring");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("Chained left factoring"));
		}

		Grammar subImp = new Grammar("parser grammar SubImp;\nok : 'x' ;\n", SILENT);
		subImp.name = "SubImp";
		ErrorQueue eqQual = new ErrorQueue();
		Grammar rootQual = new Grammar("grammar RootQual;\ns : 'a' ;\n", eqQual);
		rootQual.importedGrammars = java.util.Arrays.asList(subImp);
		GrammarAST dotOk = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotOk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "SubImp")));
		dotOk.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "ok")));
		GrammarAST dotMiss = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotMiss.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "SubImp")));
		dotMiss.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "missing")));
		GrammarAST dotNoG = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotNoG.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "NoSuch")));
		dotNoG.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "ok")));
		SymbolChecks sc = new SymbolChecks(rootQual, new SymbolCollector(rootQual));
		rootQual.tool.log = false;
		sc.checkForQualifiedRuleIssues(rootQual, java.util.Arrays.asList(dotOk, dotMiss, dotNoG));
		assertEquals(2, eqQual.errors.size());
	}

	@Test
	public void testValidImportTypesLiveMutationReassignmentAndDefaultPairs() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		ToolTestSupport.writeUtf8(dir, "ImpLexLive.g4", "lexer grammar ImpLexLive; A : 'a' ;");
		File parImpLex = ToolTestSupport.writeUtf8(dir, "ParImpLexLive.g4",
			"parser grammar ParImpLexLive; import ImpLexLive; r : A ;");

		// 1. Default zero-allocation table path (externalImportTypes == null)
		BasicSemanticCheckEngine.ImportTypesSupplier savedSupplier = BasicSemanticCheckEngine.externalImportTypes;
		try {
			BasicSemanticCheckEngine.externalImportTypes = null;
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.LEXER, ANTLRParser.LEXER));
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.LEXER, ANTLRParser.COMBINED));
			assertFalse(BasicSemanticCheckEngine.isValidImport(ANTLRParser.LEXER, ANTLRParser.PARSER));
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.PARSER, ANTLRParser.PARSER));
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.PARSER, ANTLRParser.COMBINED));
			assertFalse(BasicSemanticCheckEngine.isValidImport(ANTLRParser.PARSER, ANTLRParser.LEXER));
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.COMBINED, ANTLRParser.COMBINED));
			assertFalse(BasicSemanticCheckEngine.isValidImport(ANTLRParser.COMBINED, ANTLRParser.PARSER));
			assertTrue(BasicSemanticCheckEngine.isValidImport(9999, ANTLRParser.PARSER));
		}
		finally {
			BasicSemanticCheckEngine.externalImportTypes = savedSupplier;
		}

		// 2. Ensure BasicSemanticChecks <clinit> registers the live hook
		MultiMap<Integer, Integer> originalMap = BasicSemanticChecks.validImportTypes;
		assertNotNull(BasicSemanticCheckEngine.externalImportTypes);
		try {
			// Default rejects parser importing lexer on both direct and legacy paths
			assertTrue(hasMsg(runDirectImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));
			assertTrue(hasMsg(runLegacyImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));

			// In-place mutation of BasicSemanticChecks.validImportTypes
			originalMap.map(ANTLRParser.LEXER, ANTLRParser.PARSER);
			assertFalse(hasMsg(runDirectImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));
			assertFalse(hasMsg(runLegacyImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));

			// Full field reassignment to a restricted map
			MultiMap<Integer, Integer> restricted = new MultiMap<Integer, Integer>();
			restricted.map(ANTLRParser.LEXER, ANTLRParser.LEXER);
			BasicSemanticChecks.validImportTypes = restricted;
			assertTrue(hasMsg(runDirectImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));
			assertTrue(hasMsg(runLegacyImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));

			// Empty map (missing key -> validDelegators == null -> allowed)
			BasicSemanticChecks.validImportTypes = new MultiMap<Integer, Integer>();
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.LEXER, ANTLRParser.PARSER));
			assertFalse(hasMsg(runDirectImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));

			// Null map -> allowed without NPE
			BasicSemanticChecks.validImportTypes = null;
			assertTrue(BasicSemanticCheckEngine.isValidImport(ANTLRParser.LEXER, ANTLRParser.PARSER));
			assertFalse(hasMsg(runDirectImportCheck(dir, parImpLex).errors, ErrorType.INVALID_IMPORT));
		}
		finally {
			List<Integer> lexerDelegators = originalMap.get(ANTLRParser.LEXER);
			if (lexerDelegators != null) {
				lexerDelegators.remove(Integer.valueOf(ANTLRParser.PARSER));
			}
			BasicSemanticChecks.validImportTypes = originalMap;
		}
	}

	private static ErrorQueue runDirectImportCheck(File libDir, File grammarFile) {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq, "-lib", libDir.getAbsolutePath());
		Grammar g = tool.loadGrammar(grammarFile.getAbsolutePath());
		tool.process(g, false);
		return eq;
	}

	private static ErrorQueue runLegacyImportCheck(File libDir, File grammarFile) {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq, "-lib", libDir.getAbsolutePath());
		Grammar g = tool.loadGrammar(grammarFile.getAbsolutePath());
		RuleCollector rc = new RuleCollector(g);
		rc.process(g.ast);
		new BasicSemanticChecks(g, rc).process();
		return eq;
	}

	@Test
	public void testNonFragmentRuleCountBindingNullElementOptionAndDirectRuleIssues() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parseGrammarFromString("lexer grammar ModeSub; A : 'a' ;");
		LexerGrammar lg = new LexerGrammar(tool, root);
		RuleCollector rc = new RuleCollector(lg);
		rc.process(root);

		class TrackingSemanticChecks extends BasicSemanticChecks {
			TrackingSemanticChecks(Grammar g, RuleCollector rc) { super(g, rc); }
			int count() { return nonFragmentRuleCount; }
			void setCount(int n) { nonFragmentRuleCount = n; }
			void callEnterMode(GrammarAST m) { enterMode(m); }
			void callExitMode(GrammarAST m) { exitMode(m); }
			void callExitLexerRule(GrammarAST t) { exitLexerRule(t); }
		}

		TrackingSemanticChecks checks = new TrackingSemanticChecks(lg, rc);
		GrammarAST modeM1 = new GrammarAST(ANTLRParser.MODE);
		modeM1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "M1")));
		RuleAST ruleAst = new RuleAST(ANTLRParser.RULE);
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST idTok = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "T1"));
		GrammarAST fragMod = new GrammarAST(new CommonToken(ANTLRParser.FRAGMENT, "fragment"));

		// enterMode resets subclass field; non-fragment rule increments it directly
		checks.setCount(7);
		checks.callEnterMode(modeM1);
		assertEquals(0, checks.count());
		checks.discoverLexerRule(ruleAst, idTok, Collections.<GrammarAST>emptyList(), blk);
		assertEquals(1, checks.count());
		checks.callExitLexerRule(ruleAst);
		checks.callExitMode(modeM1);
		assertTrue(msgsOf(eq.errors, ErrorType.MODE_WITHOUT_RULES).isEmpty());

		// Fragment rule leaves count 0, but subclass manual override to 1 is observed by exitMode
		checks.callEnterMode(modeM1);
		checks.discoverLexerRule(ruleAst, idTok, Collections.singletonList(fragMod), blk);
		assertEquals(0, checks.count());
		checks.callExitLexerRule(ruleAst);
		checks.setCount(1);
		checks.callExitMode(modeM1);
		assertTrue(msgsOf(eq.errors, ErrorType.MODE_WITHOUT_RULES).isEmpty());

		// Subclass manual override back to 0 triggers MODE_WITHOUT_RULES on exitMode
		checks.callEnterMode(modeM1);
		checks.discoverLexerRule(ruleAst, idTok, Collections.<GrammarAST>emptyList(), blk);
		assertEquals(1, checks.count());
		checks.callExitLexerRule(ruleAst);
		checks.setCount(0);
		checks.callExitMode(modeM1);
		assertEquals(1, msgsOf(eq.errors, ErrorType.MODE_WITHOUT_RULES).size());

		// BasicSemanticCheckEngine.checkElementOptions null ID guard + ACTION + ALT assoc
		ErrorQueue optEq = new ErrorQueue();
		Tool optTool = ToolTestSupport.newQuietTool(optEq);
		GrammarRootAST optRoot = optTool.parseGrammarFromString("grammar OptG; r : ID ; ID : 'a' ;");
		Grammar optG = new Grammar(optTool, optRoot);
		RuleCollectorData optData = new RuleCollectorData(optG);
		optData.processGrammar(optRoot);
		BasicSemanticCheckEngine eng = new BasicSemanticCheckEngine(optG, optData);
		eng.currentRuleName = "r";
		org.antlr.runtime.CharStream cs = ((GrammarAST) optRoot.getChild(0)).getToken().getInputStream();
		TerminalAST term = new TerminalAST(new CommonToken(cs, ANTLRParser.TOKEN_REF, 0, 0, 1));
		term.token.setText("ID");
		GrammarAST assocId = new GrammarAST(new CommonToken(cs, ANTLRParser.ID, 0, 0, 4));
		assocId.token.setText("assoc");
		GrammarAST valAst = new GrammarAST(new CommonToken(cs, ANTLRParser.ID, 0, 0, 4));
		valAst.token.setText("right");
		assertFalse(eng.checkElementOptions(term, null, valAst));
		assertTrue(optEq.errors.isEmpty() && optEq.warnings.isEmpty());
		ActionAST actAst = new ActionAST(new CommonToken(cs, ANTLRParser.ACTION, 0, 0, 2));
		assertFalse(eng.checkElementOptions(actAst, valAst, valAst));
		AltAST altAst = new AltAST(new CommonToken(cs, ANTLRParser.ALT, 0, 0, 2));
		assertFalse(eng.checkElementOptions(altAst, assocId, valAst));
		assertTrue(msgsOf(optEq.warnings, ErrorType.UNRECOGNIZED_ASSOC_OPTION).isEmpty());
		assertTrue(eng.checkRuleRefOptions(assocId, null));
		assertTrue(eng.checkTokenOptions(assocId, null));

		// DirectRuleIssueChecker direct path with EOF, valid ref, missing ref, and parser ref in lexer
		ErrorQueue directEq = new ErrorQueue();
		Tool directTool = ToolTestSupport.newQuietTool(directEq);
		GrammarRootAST cleanLex = directTool.parseGrammarFromString(
			"lexer grammar DirectLexCheck; A : EOF | B ; fragment B : 'b' ;");
		assertFalse(directTool.checkForRuleIssues(new LexerGrammar(directTool, cleanLex)));
		GrammarRootAST badLex = directTool.parseGrammarFromString(
			"lexer grammar DirectLexBad; A : EOF | MISSING ;");
		assertTrue(directTool.checkForRuleIssues(new LexerGrammar(directTool, badLex)));
		assertTrue(hasMsg(directEq.errors, ErrorType.UNDEFINED_RULE_REF));
		ErrorQueue combEq = new ErrorQueue();
		Tool combTool = ToolTestSupport.newQuietTool(combEq);
		GrammarRootAST badComb = combTool.parseGrammarFromString(
			"grammar DirectCombBad; start : ok missingRule EOF ; ok : ID ; ID : ok ;");
		assertTrue(combTool.checkForRuleIssues(new Grammar(combTool, badComb)));
		assertTrue(hasMsg(combEq.errors, ErrorType.UNDEFINED_RULE_REF));
		assertTrue(hasMsg(combEq.errors, ErrorType.PARSER_RULE_REF_IN_LEXER_RULE));
	}
}
