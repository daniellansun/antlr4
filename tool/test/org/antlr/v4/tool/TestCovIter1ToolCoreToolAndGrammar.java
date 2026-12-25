/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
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
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted edge-case coverage tests for {@link Grammar}, {@link ErrorManager},
 * {@link GrammarParserInterpreter}, {@link GrammarLexerAliasExtractor},
 * {@link DOTGenerator}, {@link LeftRecursiveRule}, {@link Alternative},
 * {@link Rule}, {@link BuildDependencyGenerator},
 * {@link LeftRecursionCyclesMessage}, {@link ATNSerializationCache}, and
 * {@link AttributeDict}.
 */
public class TestCovIter1ToolCoreToolAndGrammar {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testGrammarRecognizerNameImportedAndMetadataEdgeBranches() throws Exception {
		// Imported delegate grammar exercises getRecognizerName() with grammarsFromRootToMe != null (normal & abstract)
		File dir = tmp.getRoot();
		File delFile = new File(dir, "SubG.g4");
		Files.write(delFile.toPath(), "grammar SubG;\nsub : ID ;\nID : [a-z]+ ;\n".getBytes(StandardCharsets.UTF_8));
		File rootFile = new File(dir, "MainG.g4");
		Files.write(rootFile.toPath(), "grammar MainG;\nimport SubG;\nstart : sub ;\n".getBytes(StandardCharsets.UTF_8));

		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool(new String[] { "-lib", dir.getAbsolutePath(), rootFile.getAbsolutePath() });
		tool.addListener(listener);
		Grammar mainG = tool.loadGrammar(rootFile.getAbsolutePath());
		Grammar subG = mainG.getImportedGrammar("SubG");
		assertNotNull(subG);
		assertTrue(subG.getRecognizerName().contains("SubG"));

		// Cover getRecognizerName() when getOutermostGrammar().getGrammarAncestors() is non-null (lines 672-682)
		final Grammar parentRef = mainG;
		Grammar withAncestors = new Grammar(tool, subG.ast) {
			@Override
			public List<Grammar> getGrammarAncestors() {
				return Collections.singletonList(parentRef);
			}
		};
		assertEquals("MainG_SubGParser", withAncestors.getRecognizerName());

		Grammar abstractWithAncestors = new Grammar(tool, subG.ast) {
			@Override
			public List<Grammar> getGrammarAncestors() {
				return Collections.singletonList(parentRef);
			}

			@Override
			public boolean isAbstract() {
				return true;
			}
		};
		assertEquals("MainG_AbstractSubGParser", abstractWithAncestors.getRecognizerName());

		// Grammar.getTokenStream() with ast == null and getStateToGrammarRegion()
		GrammarRootAST savedAst = mainG.ast;
		mainG.ast = null;
		assertNull(mainG.getTokenStream());
		mainG.ast = savedAst;
		mainG.stateToGrammarRegionMap = null;
		assertNull(mainG.getStateToGrammarRegion(99999));

		// defineChannelName with large channel value expands channelValueToNameList
		mainG.defineChannelName("CH_BIG", 10);
		assertEquals("CH_BIG", mainG.channelValueToNameList.get(10));
	}

	@Test
	public void testErrorManagerSeverityOneOffFormatVerifyAndPanic() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);
		ErrorManager em = tool.errMgr;

		// ERROR_ONE_OFF emitted twice deduplicates the second emission
		ANTLRMessage w1 = new ToolMessage(ErrorType.NO_RULES, "G");
		em.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
		em.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
		assertEquals(1, listener.errors.size());

		// setFormat with missing format falls back to "antlr"; rawError(msg, ex), panic(ErrorType), panic(String)
		PrintStream origErr = System.err;
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(errBuf, true, "UTF-8"));
			em.setFormat("nonexistent_format_xyz");
			em.setFormat("antlr"); // idempotent no-op branch
			ErrorManager.rawError("test raw", new RuntimeException("cause"));

			try {
				em.panic(ErrorType.CANNOT_OPEN_FILE, "missing.g4");
				fail("Expected Error panic");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}
			try {
				ErrorManager.panic("direct panic msg");
				fail("Expected Error panic");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}

			// Subclass whose verifyFormat() returns false triggers panic on "antlr" (lines 298-300)
			ErrorManager badVerify = new ErrorManager(tool) {
				@Override
				protected boolean verifyFormat() {
					return false;
				}
			};
			badVerify.setFormat("antlr");
			try {
				badVerify.getMessageTemplate(w1);
				fail("Expected Error panic when antlr format fails verifyFormat()");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}
		}
		finally {
			System.setErr(origErr);
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testGrammarParserInterpreterAmbiguityAndDeriveTrees() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar AmbInterp;\n" +
			"s : a | b ;\n" +
			"a : ID ;\n" +
			"b : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n",
			listener);

		LexerInterpreter lex = g.createLexerInterpreter(CharStreams.fromString("foo"));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		tokens.fill();

		GrammarParserInterpreter gpi = g.createGrammarParserInterpreter(tokens);
		java.util.BitSet alts = new java.util.BitSet();
		alts.set(1);
		alts.set(2);
		// Ambiguity ending right before EOF (stopIndex >= tokens.size() - 1 -> line 294)
		List<ParserRuleContext> allTrees = GrammarParserInterpreter.getAllPossibleParseTrees(
			g, gpi, tokens, 0, alts, 0, tokens.size(), 0);
		assertEquals(2, allTrees.size());

		// Non-ParserInterpreter Parser passed to deriveTempParserInterpreter exercises lines 412-416
		Parser stubParser = new Parser(tokens) {
			@Override public String[] getTokenNames() { return g.getTokenNames(); }
			@Override public String[] getRuleNames() { return g.getRuleNames(); }
			@Override public String getGrammarFileName() { return "AmbInterp.g4"; }
			@Override public ATN getATN() { return g.atn; }
		};
		assertNotNull(GrammarParserInterpreter.deriveTempParserInterpreter(g, stubParser, tokens));

		// ParserInterpreter subclass without (Grammar, ATN, TokenStream) ctor triggers IllegalArgumentException (lines 407-408)
		org.antlr.v4.runtime.ParserInterpreter noMatchingCtor = new org.antlr.v4.runtime.ParserInterpreter(
			"AmbInterp.g4", g.getVocabulary(), Arrays.asList(g.getRuleNames()), g.atn, tokens) { };
		try {
			GrammarParserInterpreter.deriveTempParserInterpreter(g, noMatchingCtor, tokens);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("can't create parser"));
		}

		// Lookahead trees with stopIndex past EOF (stopTreeAt > overallRange.b -> line 377)
		List<ParserRuleContext> lookTrees = GrammarParserInterpreter.getLookaheadParseTrees(
			g, gpi, tokens, 0, 0, 0, tokens.size() + 5);
		assertFalse(lookTrees.isEmpty());
	}

	@Test
	public void testLexerAliasExtractorDotGeneratorAndModelHelpers() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// GrammarLexerAliasExtractor edge cases: empty rules, wrong child count, non-TOKEN_REF,
		// TOKEN_REF with child, multi-alt BLOCK, LEXER_ALT_ACTION with ACTION/SEMPRED & 2 commands
		GrammarRootAST emptyRoot = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		emptyRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "EmptyAlias")));
		emptyRoot.addChild(new GrammarAST(ANTLRParser.RULES));
		assertNull(GrammarLexerAliasExtractor.extract(emptyRoot));

		GrammarRootAST richLexRoot = tool.parseGrammarFromString(
			"lexer grammar AliasEdge;\n" +
			"channels { CH1 }\n" +
			"A : 'a' { int x; } ;\n" +
			"B : 'b' -> skip, channel(CH1) ;\n" +
			"C : 'c' -> channel(CH1), skip ;\n" +
			"D : 'd' | 'e' ;\n");
		GrammarAST rulesNode = (GrammarAST) richLexRoot.getFirstChildWithType(ANTLRParser.RULES);
		RuleAST oneChildRule = new RuleAST(ANTLRParser.RULE);
		oneChildRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "SHORT")));
		rulesNode.addChild(oneChildRule);
		RuleAST parserNameRule = new RuleAST(ANTLRParser.RULE);
		parserNameRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "low")));
		parserNameRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		rulesNode.addChild(parserNameRule);
		RuleAST tokWithChildRule = new RuleAST(ANTLRParser.RULE);
		GrammarAST tokChild = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "BAD"));
		tokChild.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		tokWithChildRule.addChild(tokChild);
		tokWithChildRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		rulesNode.addChild(tokWithChildRule);
		List<Tuple2<GrammarAST, GrammarAST>> aliases = GrammarLexerAliasExtractor.extract(richLexRoot);
		assertTrue(aliases.size() >= 3);

		// DOTGenerator: null state, RangeTransition on non-lexer grammar (line 286),
		// DFA with > 8 configs in same alt (lines 159, 162)
		Grammar g = new Grammar("grammar DotEdge; r : 'a' 'x' | 'b' 'y' ;", listener);
		DOTGenerator dot = new DOTGenerator(g);
		assertNull(dot.getDOT((org.antlr.v4.runtime.atn.ATNState) null));
		BasicState rs1 = new BasicState(); rs1.stateNumber = 1;
		BasicState rs2 = new BasicState(); rs2.stateNumber = 2;
		rs1.addTransition(new RangeTransition(rs2, 1, 2));
		String rangeDot = dot.getDOT(rs1, false);
		assertNotNull(rangeDot);

		DFA dfa = new DFA(g.atn.getDecisionState(0), 0);
		ATNConfigSet cfgSet = new ATNConfigSet();
		for (int i = 0; i < 10; i++) {
			BasicState st = new BasicState();
			st.stateNumber = 100 + i;
			cfgSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		}
		DFAState s0 = new DFAState(dfa, cfgSet);
		s0.stateNumber = 0;
		DFAState errState = new DFAState(dfa, new ATNConfigSet());
		errState.stateNumber = Integer.MAX_VALUE;
		s0.setTarget(1, errState);
		s0.setTarget(2, s0);
		dfa.s0.set(s0);
		dfa.states.put(s0, s0);
		dfa.states.put(errState, errState);
		String dfaDot = dot.getDOT(dfa, false);
		assertTrue(dfaDot.contains("s0"));

		// LeftRecursiveRule edge branches (null / empty recPrimaryAlts & recOpAlts)
		RuleAST lrAst = new RuleAST(ANTLRParser.RULE);
		lrAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		LeftRecursiveRule lr = new LeftRecursiveRule(g, "e", lrAst);
		lr.alt[1].ast = new AltAST(ANTLRParser.ALT);
		assertEquals(0, lr.getOriginalNumberOfAlts());
		assertNull(lr.getAltLabels());
		assertFalse(lr.hasAltSpecificContexts());
		lr.recPrimaryAlts = new ArrayList<LeftRecursiveRuleAltInfo>();
		lr.recOpAlts = new org.antlr.v4.misc.OrderedHashMap<Integer, LeftRecursiveRuleAltInfo>();
		assertNull(lr.getUnlabeledAltASTs());
		assertNull(lr.getPrimaryAlts());
		assertNull(lr.getRecursiveOpAlts());

		// Alternative & Rule & BuildDependencyGenerator & LeftRecursionCyclesMessage & ATNSerializationCache & AttributeDict
		Rule r = g.getRule("r");
		Alternative alt = r.alt[1];
		assertNull(alt.resolveToAttribute("missing", null));
		r.setBaseContext("customBase");
		assertEquals("customBase", r.getBaseContext());
		r.modifiers = Collections.singletonList(new GrammarAST(new CommonToken(ANTLRParser.PUBLIC, "public")));
		assertFalse(r.isFragment());

		g.name = "DotEdge";
		g.fileName = "DotEdge.g4";
		BuildDependencyGenerator bdg = new BuildDependencyGenerator(g.tool, g);
		assertNotNull(bdg.getDependencies());
		assertNotNull(bdg.getDependencies()); // cached template branch (line 260)

		// BuildDependencyGenerator with unknown language target hits target == null (line 83)
		Grammar badTargetG = new Grammar("grammar BadTgt; options { language = UnknownTgt; } r : 'a' ;", listener);
		badTargetG.fileName = "BadTgt.g4";
		BuildDependencyGenerator bdgBad = new BuildDependencyGenerator(badTargetG.tool, badTargetG);
		assertTrue(bdgBad.getGeneratedFileList().isEmpty());

		// LeftRecursionCyclesMessage with null cycles & collection containing null (lines 21, 26)
		LeftRecursionCyclesMessage mNull = new LeftRecursionCyclesMessage("f.g4", null);
		assertNotNull(mNull);
		LeftRecursionCyclesMessage mWithNullEntry = new LeftRecursionCyclesMessage(
			"f.g4", Collections.<java.util.Collection<Rule>>singletonList(null));
		assertNotNull(mWithNullEntry);

		// ATNSerializationCache with g == null and g.atn != atn (line 94)
		Grammar g2 = new Grammar("grammar Small2; x : 'b' ;", listener);
		assertNotNull(ATNSerializationCache.getSerialized(null, g.atn, Arrays.asList(g.getRuleNames())));
		assertNotNull(ATNSerializationCache.getSerialized(g, g2.atn, Arrays.asList(g2.getRuleNames())));

		// AttributeDict.intersection with null and empty dicts (line 74)
		AttributeDict emptyDict = new AttributeDict();
		AttributeDict nonEmpty = new AttributeDict();
		nonEmpty.add(new Attribute("x"));
		assertTrue(emptyDict.intersection(nonEmpty).isEmpty());
		assertTrue(nonEmpty.intersection(null).isEmpty());
		assertTrue(nonEmpty.intersection(emptyDict).isEmpty());
	}
}
