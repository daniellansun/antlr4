/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.AttributeResolver;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 branch-completion tests for {@link CodeGenPipeline},
 * {@link SplitParserCodeGenSupport}, {@link DirectJavaCodeEmitter},
 * {@link JavaPrecedenceSwitchOptimizer}, {@link JavaLeftRecursiveSafetyAnalyzer},
 * {@link OutputModelController}, {@link JavaTarget}, {@link CodeGenerator},
 * {@link ActionTranslator}, {@link ParserFactory},
 * {@link JavaCompactLayoutOptimizer}, {@link JavaOutputModelOptimizer},
 * {@link FastObjectModelAdaptor}, {@link DefaultOutputModelFactory},
 * {@link PrecompiledSTGroup}, and {@link JavaIdentifierScanner}.
 */
public class TestCovIter3CodegenPipelineAndCore {

	@Test
	public void testCodeGenPipelineSplitParserAndDirectJavaCodeEmitterBranches() throws Exception {
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			// 1. Force ST4 path in CodeGenPipeline.process() via STGroup.trackCreationEvents = true
			//    to recover ALL non-AWT branches in CodeGenPipeline (L73,78,83,86,91,97,101,103,111,116,122,126,128).
			STGroup.trackCreationEvents = true;
			STGroup.verbose = false;

			// (a) No listener, no visitor (L83 false, L108 false)
			final List<String> written = new ArrayList<String>();
			Tool tNoLV = memoryTool(written, null);
			tNoLV.gen_listener = false;
			tNoLV.gen_visitor = false;
			Grammar gNoLV = parseAndProcess(tNoLV, "grammar PipeNoLV; s : A ; A : 'a' ;");
			new CodeGenPipeline(gNoLV).process();
			assertTrue(written.contains("PipeNoLVParser.java"));
			assertFalse(written.contains("PipeNoLVListener.java"));

			// (b) Both listener & visitor, ST4 success path (L78, L83, L91, L101, L103, L116, L126, L128)
			written.clear();
			Tool tLV = memoryTool(written, null);
			tLV.gen_listener = true;
			tLV.gen_visitor = true;
			Grammar gLV = parseAndProcess(tLV, "grammar PipeLV; s : A ; A : 'a' ;");
			new CodeGenPipeline(gLV).process();
			assertTrue(written.contains("PipeLVParser.java"));
			assertTrue(written.contains("PipeLVListener.java"));
			assertTrue(written.contains("PipeLVBaseListener.java"));
			assertTrue(written.contains("PipeLVVisitor.java"));
			assertTrue(written.contains("PipeLVBaseVisitor.java"));

			// (c) Error-short-circuit branches in CodeGenPipeline (L91, L103, L116, L128):
			//     throw IOException while writing the parser so errMgr.getNumErrors() > errorCount
			//     skips listener, baseListener, visitor, baseVisitor, and vocab writes cleanly.
			written.clear();
			final List<ANTLRMessage> pipeErrs = new ArrayList<ANTLRMessage>();
			Tool tFailFirst = new Tool() {
				@Override
				public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
					if (fileName.endsWith("Parser.java")) {
						throw new IOException("simulated write failure on " + fileName);
					}
					written.add(fileName);
					return new StringWriter();
				}
			};
			tFailFirst.removeListeners();
			tFailFirst.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { pipeErrs.add(msg); }
				@Override public void warning(ANTLRMessage msg) { }
			});
			tFailFirst.gen_listener = true;
			tFailFirst.gen_visitor = true;
			Grammar gFailFirst = parseAndProcess(tFailFirst, "grammar PipeFail; s : A ; A : 'a' ;");
			new CodeGenPipeline(gFailFirst).process();
			assertFalse("Expected CANNOT_WRITE_FILE error from parser write failure", pipeErrs.isEmpty());
			assertTrue("Subsequent listener/visitor/vocab writes must be skipped after error", written.isEmpty());

			// Drive SplitParserCodeGenSupport.generateAndWriteSplitParser when errorCount mismatches (L228, L233, L238)
			written.clear();
			CodeGenPipeline customPipe = new CodeGenPipeline(gLV);
			SplitParserCodeGenSupport.generateAndWriteSplitParser(customPipe, new CodeGenerator(gLV), -1);
			assertTrue("Error-count mismatch must skip writing all 3 split parser files", written.isEmpty());

			// 2. DirectJavaCodeEmitter exact-class guard (L59) + SplitParserCodeGenSupport guard branches (L42, L65, L68, L72, L165-166, L170)
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;
			Grammar gPar = parseAndProcess(memoryTool(written, null), "grammar DirExtP; s : A ; A : 'a' ;");
			CodeGenerator subGen = new CodeGenerator(gPar) { };
			assertFalse("CodeGenerator subclass must not be eligible for DirectJavaCodeEmitter",
				DirectJavaCodeEmitter.isEligible(subGen));
			assertFalse(DirectJavaCodeEmitter.tryProcess(new CodeGenPipeline(gPar), subGen, 0));

			assertFalse(SplitParserCodeGenSupport.isSplitParser((OutputModelFactory) null));
			ParserFactory pfNullCtrl = new ParserFactory(new CodeGenerator(gPar));
			assertFalse(SplitParserCodeGenSupport.isSplitParser(pfNullCtrl));
			assertEquals("DirExtPParser", SplitParserCodeGenSupport.getContextClassName(null, gPar));
			assertFalse(SplitParserCodeGenSupport.isSplitParser(new CodeGenerator(gPar).getTarget(), null));
			assertFalse(SplitParserCodeGenSupport.isSplitParser((Target) null, gPar));
			// g.tool == null in isSplitParser(target, g) (L68)
			Grammar nullToolG = new Grammar(null, gPar.ast);
			assertFalse(SplitParserCodeGenSupport.isSplitParser(new CodeGenerator(gPar).getTarget(), nullToolG));
			// buildParserOutputModel(ctrl, SOURCE) (non-split SourceType -> L165/L170) & null target with split type (L165-166)
			OutputModelController normCtrl = new OutputModelController(pfNullCtrl);
			pfNullCtrl.setController(normCtrl);
			assertNotNull(SplitParserCodeGenSupport.buildParserOutputModel(normCtrl, SourceType.SOURCE));

			final CodeGenerator nullTargetGen = new CodeGenerator(gPar) {
				@Override public Target getTarget() { return null; }
			};
			ParserFactory ntPf = new ParserFactory(new CodeGenerator(gPar)) {
				@Override public CodeGenerator getGenerator() { return nullTargetGen; }
			};
			OutputModelController ntCtrl = new OutputModelController(ntPf);
			ntPf.setController(ntCtrl);
			try {
				SplitParserCodeGenSupport.buildParserOutputModel(ntCtrl, SourceType.SOURCE_DFA);
				fail("Expected UnsupportedOperationException when target is null for split SourceType");
			}
			catch (UnsupportedOperationException expected) {
				assertTrue("Unexpected message: " + expected.getMessage(),
					expected.getMessage().toLowerCase(java.util.Locale.ROOT).contains("split"));
			}
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testJavaPrecedenceSwitchOptimizerAllGuardBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar PrecSwAll;\n" +
			"e : e '+' e\n" +
			"  | e '*' e\n" +
			"  | A\n" +
			"  ;\n" +
			"s : (A)* ;\n" +
			"sNG : (A)*? ;\n" +
			"altR : A A | B B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile model = (ParserFile) ctrl.buildParserOutputModel(false);
		LeftRecursiveRule lrRule = (LeftRecursiveRule) g.getRule("e");
		LeftRecursiveRuleFunction realLrf = (LeftRecursiveRuleFunction) model.parser.funcs.get(0);
		assertNotNull("Baseline e rule should build directPrecSwitch", realLrf.directPrecSwitch);

		// Locate the real StarLoopEntryState on rule 'e' so findEligibleStar succeeds when we test extractEligibleInnerAlt!
		CodeBlockForOuterMostAlt realOuter = (CodeBlockForOuterMostAlt) realLrf.code.get(0);
		StarBlock realStar = null;
		for (SrcOp op : realOuter.ops) {
			if (op instanceof StarBlock) {
				realStar = (StarBlock) op;
				break;
			}
		}
		assertNotNull(realStar);
		LL1Analyzer ll1 = new LL1Analyzer(g.atn);
		GrammarAST sStarAst = (GrammarAST) g.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST sNgStarAst = (GrammarAST) g.getRule("sNG").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST realAltBlkAst = (GrammarAST) g.getRule("altR").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		TerminalAST tokA = (TerminalAST) g.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		// 1. findEligibleStar L170-174: exercise EVERY disjunct cleanly!
		//    (a) getSingleTokenMatch() != null (L170)
		CodeBlockForAlt singleA = new CodeBlockForAlt(pf);
		singleA.addOp(new MatchToken(pf, tokA));
		StarBlock sbSingle = new StarBlock(pf, sStarAst, Collections.singletonList(singleA));
		assertNotNull(sbSingle.getSingleTokenMatch());
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbSingle);

		//    (b) continueAlt != 1 via non-greedy (A)*? (L170)
		StarBlock sbBadCont = new StarBlock(pf, sNgStarAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		assertEquals(2, sbBadCont.continueAlt);
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbBadCont);

		//    (c) label != null (L171)
		StarBlock sbLbl = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbLbl.label = new TokenDecl(pf, "lbl");
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbLbl);

		//    (d) preamble non-empty vs empty (L171)
		StarBlock sbPre = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbPre);

		//    (e) alts == null and alts.size() == 2 (L172)
		StarBlock sbNullAlts = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbNullAlts.preamble = Collections.emptyList();
		sbNullAlts.alts = null;
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbNullAlts);

		StarBlock sbTwoAlts = new StarBlock(pf, realStar.ast,
			Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbTwoAlts);

		//    (f) ast.atnState NOT instanceof StarLoopEntryState -> hits L173-174!
		GrammarAST fakeNonStarAst = new GrammarAST(new CommonToken(ANTLRParser.CLOSURE, "*"));
		fakeNonStarAst.atnState = new BasicState();
		StarBlock sbNotStarState = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbNotStarState.ast = fakeNonStarAst;
		assertPrecNotOptimized(pf, lrRule, g, gen.getTarget(), ll1, sbNotStarState);

		// 2. extractEligibleInnerAlt L201-211 (using realStar.ast so findEligibleStar SUCCEEDS!):
		//    (a) wrapper.locals non-empty, wrapper.preamble non-empty, wrapper.ops == null, wrapper.ops.size() == 2
		CodeBlockForAlt wLoc = new CodeBlockForAlt(pf);
		wLoc.addLocalDecl(new TokenDecl(pf, "l"));
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wLoc);

		CodeBlockForAlt wPre = new CodeBlockForAlt(pf);
		wPre.addPreambleOp(new CaptureNextToken(pf, "p"));
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wPre);

		CodeBlockForAlt wNullOps = new CodeBlockForAlt(pf);
		wNullOps.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		wNullOps.preamble = Collections.emptyList();
		wNullOps.ops = null;
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wNullOps);

		//    (b) inner AltBlock with deferredRule != null, preamble non-empty, alts == null, alts.size() == 1 (L208-211)
		AltBlock inDef = new AltBlock(pf, realAltBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inDef.deferredRule = realLrf;
		CodeBlockForAlt wInDef = new CodeBlockForAlt(pf);
		wInDef.addOp(inDef);
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wInDef);

		AltBlock inPre = new AltBlock(pf, realAltBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		CodeBlockForAlt wInPre = new CodeBlockForAlt(pf);
		wInPre.addOp(inPre);
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wInPre);

		AltBlock inNullAlts = new AltBlock(pf, realAltBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inNullAlts.preamble = Collections.emptyList();
		inNullAlts.alts = null;
		CodeBlockForAlt wInNull = new CodeBlockForAlt(pf);
		wInNull.addOp(inNullAlts);
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wInNull);

		AltBlock inOneAlt = new AltBlock(pf, realAltBlkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		CodeBlockForAlt wInOne = new CodeBlockForAlt(pf);
		wInOne.addOp(inOneAlt);
		assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), ll1, realStar.ast, wInOne);

		// 3. isDirectRuleStopLoopEnd L195-196 (0 transitions, 2 transitions, non-EpsilonTransition)
		LoopEndState les0 = new LoopEndState();
		les0.epsilonOnlyTransitions = true;
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(les0));
		LoopEndState lesNonEps = new LoopEndState();
		lesNonEps.epsilonOnlyTransitions = true;
		lesNonEps.addTransition(new AtomTransition(new RuleStopState(), 1));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(lesNonEps));
		LoopEndState lesOk = new LoopEndState();
		lesOk.epsilonOnlyTransitions = true;
		lesOk.addTransition(new EpsilonTransition(new RuleStopState()));
		assertTrue(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(lesOk));

		// 4. L103 (first.isNil(), first.contains(EPSILON), first.getMinElement() <= 0) via synthetic LL1Analyzer stub
		StarLoopEntryState realStarState = (StarLoopEntryState) realStar.ast.atnState;
		BlockStartState innerBlkState = null;
		ATNState loopEntryTarget = realStarState.transition(0).target;
		if (loopEntryTarget instanceof BlockStartState) {
			innerBlkState = (BlockStartState) loopEntryTarget;
		}
		else if (loopEntryTarget.getNumberOfTransitions() > 0
				&& loopEntryTarget.transition(0).target instanceof BlockStartState) {
			innerBlkState = (BlockStartState) loopEntryTarget.transition(0).target;
		}
		if (innerBlkState != null) {
			GrammarAST syntheticInnerAst = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
			syntheticInnerAst.atnState = innerBlkState;
			AltBlock syntheticInner = new AltBlock(pf, syntheticInnerAst,
				Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
			CodeBlockForAlt wSyn = new CodeBlockForAlt(pf);
			wSyn.addOp(syntheticInner);
			for (final IntervalSet forcedLook : Arrays.asList(
					new IntervalSet(),
					IntervalSet.of(Token.EPSILON),
					IntervalSet.of(Token.EOF))) {
				LL1Analyzer fakeLl1 = new LL1Analyzer(g.atn) {
					@Override
					public IntervalSet LOOK(ATNState s, org.antlr.v4.runtime.atn.PredictionContext ctx) {
						return forcedLook;
					}
				};
				assertPrecNotOptimizedWithRealStar(pf, lrRule, g, gen.getTarget(), fakeLl1, realStar.ast, wSyn);
			}
		}
	}

	@Test
	public void testSafetyAnalyzerControllerJavaTargetActionTranslatorAndMiscCoreBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar MiscCore3;\n" +
			"u : u '+' u | A ;\n" +
			"e : e '+' e # Add | A B # P1 | A C # P2 ;\n" +
			"s : A | B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);

		// 1. JavaLeftRecursiveSafetyAnalyzer remaining 13 branches (L94,123,125,127,151,161,164,199,209,216,242,265,273)
		JavaLeftRecursiveSafetyAnalyzer analyzer = new JavaLeftRecursiveSafetyAnalyzer(ctrl);
		LeftRecursiveRule lrr = (LeftRecursiveRule) g.getRule("u");
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(pf, lrr);

		// Null entries in g.rules, g.namedActions, r.actions, r.namedActions, r.recOpAlts, r.leftRecursiveRuleRefLabels,
		// AttributeDict.attributes, GrammarASTWithOptions.options, and non-GrammarAST child (CommonTree)
		Map<String, ActionAST> origGNamed = g.namedActions;
		List<ActionAST> origRActs = lrr.actions;
		Map<String, ActionAST> origRNamed = lrr.namedActions;
		List<org.antlr.v4.runtime.misc.Tuple2<GrammarAST, String>> origLabels = lrr.leftRecursiveRuleRefLabels;
		try {
			g.namedActions = Collections.<String, ActionAST>singletonMap("k", null);
			lrr.actions = Collections.<ActionAST>singletonList(null);
			lrr.namedActions = Collections.<String, ActionAST>singletonMap("custom", null);
			lrr.leftRecursiveRuleRefLabels = null;
			assertTrue(analyzer.canUseFastRecStop(lrr));
			assertTrue(analyzer.canOmitPrevCtx(lrr, lrf));

			// Put null Rule in g.rules map (L127)
			g.rules.put("__nullRule__", null);
			assertTrue(analyzer.canUseFastRecStop(lrr));
			g.rules.remove("__nullRule__");

			// null recOpAlts (L161) and null altInfo entry (L164)
			org.antlr.v4.misc.OrderedHashMap<Integer, LeftRecursiveRuleAltInfo> origOps = lrr.recOpAlts;
			try {
				lrr.recOpAlts = null;
				assertTrue(analyzer.canOmitPrevCtx(lrr, lrf));
				lrr.recOpAlts = new org.antlr.v4.misc.OrderedHashMap<Integer, LeftRecursiveRuleAltInfo>();
				lrr.recOpAlts.put(Integer.valueOf(1), null); // L164 altInfo == null
				assertTrue(analyzer.canOmitPrevCtx(lrr, lrf));
			}
			finally {
				lrr.recOpAlts = origOps;
			}
		}
		finally {
			g.namedActions = origGNamed;
			lrr.actions = origRActs;
			lrr.namedActions = origRNamed;
			lrr.leftRecursiveRuleRefLabels = origLabels;
		}

		// g.rules == null (L125) and another rule mentioning _input (L127 true!)
		Grammar gNullRules = buildGrammar("grammar NullRules3; u : u '+' u | A ; A : 'a' ;");
		JavaLeftRecursiveSafetyAnalyzer nrAn = new JavaLeftRecursiveSafetyAnalyzer(
			new OutputModelController(new ParserFactory(new CodeGenerator(gNullRules))));
		org.antlr.v4.misc.OrderedHashMap<String, Rule> origRules = gNullRules.rules;
		try {
			gNullRules.rules = null;
			assertTrue(nrAn.canUseFastRecStop((LeftRecursiveRule) origRules.get("u")));
		}
		finally {
			gNullRules.rules = origRules;
		}
		Grammar gInputRef = buildGrammar("grammar InpRef3; u : u '+' u | A ; helper : A { _input.LA(1); } ; A : 'a' ;");
		JavaLeftRecursiveSafetyAnalyzer irAn = new JavaLeftRecursiveSafetyAnalyzer(
			new OutputModelController(new ParserFactory(new CodeGenerator(gInputRef))));
		assertFalse("Rule referencing _input must disable fast rec stop (L127)",
			irAn.canUseFastRecStop((LeftRecursiveRule) gInputRef.getRule("u")));

		// g == null on controller -> hits L94 & L123 (g == null)
		CodeGenerator nullGGen = new CodeGenerator(g.tool, null, "Java");
		ParserFactory nullGPf = new ParserFactory(nullGGen);
		OutputModelController nullGCtrl = new OutputModelController(nullGPf);
		JavaLeftRecursiveSafetyAnalyzer nullGAnalyzer = new JavaLeftRecursiveSafetyAnalyzer(nullGCtrl);
		assertFalse(nullGAnalyzer.canUseDirectPrecedence(lrr));
		assertFalse(nullGAnalyzer.canUseFastRecStop(lrr));

		// dictMentionsAny with null Attribute value (L242) & astMentionsAny with null option value (L265) & CommonTree child (L273)
		Method dictMentions = JavaLeftRecursiveSafetyAnalyzer.class.getDeclaredMethod("dictMentionsAny", AttributeDict.class, String[].class);
		Method astMentions = JavaLeftRecursiveSafetyAnalyzer.class.getDeclaredMethod("astMentionsAny", GrammarAST.class, String[].class);
		dictMentions.setAccessible(true);
		astMentions.setAccessible(true);
		AttributeDict nullAttrDict = new AttributeDict(AttributeDict.DictType.LOCAL);
		nullAttrDict.attributes.put("nullA", null);
		assertFalse((Boolean) dictMentions.invoke(null, nullAttrDict, new String[]{"_prevctx"}));

		RuleRefAST nullOptAst = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e"));
		nullOptAst.setOption("nullOpt", null);
		nullOptAst.addChild(new CommonTree(new CommonToken(ANTLRParser.ID, "plainCommonTree")));
		assertFalse((Boolean) astMentions.invoke(null, nullOptAst, new String[]{"_prevctx"}));

		// 2. OutputModelController:
		//    - SourceType.SOURCE_LEAN (L129)
		//    - recRuleDeferredAltInit with formalArguments == null (L316), recRuleSetStopToken(x) without fastRecStop (L355),
		//      recRuleSetPrevCtx(x) without omitPrevCtx (L373)
		//    - left-rec rule with non-list single label (e1=e '+' e2=e -> L420 false branch!)
		Grammar singleLblLr = buildGrammar(
			"grammar SingleLblLr;\n" +
			"e : lhs=e '+' rhs=e # Add | A # Atom ;\n" +
			"A : 'a' ;\n");
		CodeGenerator noArgTplGen = new CodeGenerator(singleLblLr) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup custom;
					@Override
					public STGroup getTemplates() {
						if (custom == null) {
							STGroup child = new STGroupString(
								"recRuleDeferredAltInit() ::= \"\"\n" +
								"recRuleSetStopToken(dummy) ::= \"_ctx.stop = _input.LT(-1);\"\n" +
								"recRuleSetPrevCtx(dummy) ::= \"_prevctx = _localctx;\"\n");
							child.importTemplates(super.getTemplates());
							custom = child;
						}
						return custom;
					}
				};
			}
		};
		assertNotNull(noArgTplGen.generateParser(false).render());
		assertNotNull(ctrl.buildParserOutputModel(SourceType.SOURCE_LEAN));

		// 3. JavaTarget remaining branches (L166,177,180,344,433,437-440):
		JavaTarget jt = (JavaTarget) gen.getTarget();
		// Valid short braced escape, empty braced escape, non-hex chars '/' & 'G' & '{'
		assertEquals("\"A\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u{41}'", true));
		assertEquals("\"\\\\u{}\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u{}'", true));
		assertEquals("\"\\\\u000/\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u000/'", true));
		assertEquals("\"\\\\u000G\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u000G'", true));
		assertEquals("\"\\\\u000{\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u000{'", true));
		// normalizeAccessLevel with g.tool == null (L433), g.ast == null (L437), cmdLineOptions containing accessLevel (L438-440)
		Grammar gAcc = buildGrammar("grammar AccBr; options { accessLevel = public; } s : A ; A : 'a' ;");
		final List<ANTLRMessage> accErrs = new ArrayList<ANTLRMessage>();
		gAcc.tool.removeListeners();
		gAcc.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { accErrs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		JavaTarget jtAcc1 = new JavaTarget(new CodeGenerator(gAcc));
		Grammar nullToolAccG = new Grammar(null, gAcc.ast);
		assertEquals("public ", jtAcc1.normalizeAccessLevel(nullToolAccG, "bogus")); // L433 g.tool == null
		org.antlr.v4.tool.ast.GrammarRootAST origAst = gAcc.ast;
		try {
			gAcc.ast = null;
			assertEquals("public ", jtAcc1.normalizeAccessLevel(gAcc, "bogus")); // L437 g.ast == null
		}
		finally {
			gAcc.ast = origAst;
		}
		// cmdLineOptions containing accessLevel -> fromCmdLine == true (L438-440)
		JavaTarget jtAcc2 = new JavaTarget(new CodeGenerator(gAcc));
		Map<String, String> origCmdOpts = gAcc.ast.cmdLineOptions;
		try {
			gAcc.ast.cmdLineOptions = Collections.singletonMap("accessLevel", "bogus");
			assertEquals("public ", jtAcc2.normalizeAccessLevel(gAcc, "bogus"));
			assertEquals(2, accErrs.size());
		}
		finally {
			gAcc.ast.cmdLineOptions = origCmdOpts;
		}
		// Grammar-level accessLevel option (fromCmdLine == false && optionAST.getToken() != null -> L440 true!)
		JavaTarget jtAcc3 = new JavaTarget(new CodeGenerator(gAcc));
		assertEquals("public ", jtAcc3.normalizeAccessLevel(gAcc, "bogus"));
		assertEquals(3, accErrs.size());

		// 4. ActionTranslator remaining branches (L117, L120, L169 default, L212-213 ARG & default):
		RuleFunction sRf = pf.rule(g.getRule("s"));
		ctrl.currentRule.push(sRf);
		ActionAST nullTextAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, null));
		assertTrue(ActionTranslator.translateAction(pf, sRf, new CommonToken(ANTLRParser.ACTION, null), nullTextAct).isEmpty());
		ActionAST emptyAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, ""));
		assertTrue(ActionTranslator.translateAction(pf, sRf, new CommonToken(ANTLRParser.ACTION, ""), emptyAct).isEmpty());
		ActionAST noOpenCurly = new ActionAST(new CommonToken(ANTLRParser.ACTION, "noOpen}"));
		assertFalse(ActionTranslator.translateAction(pf, sRf, new CommonToken(ANTLRParser.ACTION, "noOpen}"), noOpenCurly).isEmpty());
		ActionAST noCloseCurly = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{noClose"));
		assertFalse(ActionTranslator.translateAction(pf, sRf, new CommonToken(ANTLRParser.ACTION, "{noClose"), noCloseCurly).isEmpty());

		// qualifiedAttr resolving to ARG (L213!) and LOCAL (L212 default!), plus attr resolving to TOKEN (L169 default!)
		AttributeDict argDict = new AttributeDict(AttributeDict.DictType.ARG);
		final Attribute argAttr = new Attribute("p", "int p");
		argDict.add(argAttr);
		AttributeDict locDict = new AttributeDict(AttributeDict.DictType.LOCAL);
		final Attribute locAttr = new Attribute("l", "int l");
		locDict.add(locAttr);
		AttributeDict tokDict = new AttributeDict(AttributeDict.DictType.TOKEN);
		final Attribute tokAttr = new Attribute("t", "Token t");
		tokDict.add(tokAttr);

		ActionAST qArgAst = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{$s.p; $s.l; $t;}"));
		qArgAst.resolver = new AttributeResolver() {
			@Override public boolean resolvesToListLabel(String x, ActionAST node) { return false; }
			@Override public boolean resolvesToLabel(String x, ActionAST node) { return false; }
			@Override public boolean resolvesToAttributeDict(String x, ActionAST node) { return false; }
			@Override public boolean resolvesToToken(String x, ActionAST node) { return false; }
			@Override public Attribute resolveToAttribute(String x, ActionAST node) {
				return "t".equals(x) ? tokAttr : null;
			}
			@Override public Attribute resolveToAttribute(String x, String y, ActionAST node) {
				if ("p".equals(y)) return argAttr;
				if ("l".equals(y)) return locAttr;
				return null;
			}
		};
		List<ActionChunk> qChunks = ActionTranslator.translateAction(pf, sRf, qArgAst.token, qArgAst);
		boolean foundArgRef = false;
		for (ActionChunk ch : qChunks) {
			if (ch instanceof ArgRef) {
				foundArgRef = true;
			}
		}
		assertTrue("Expected ArgRef from qualifiedAttr resolving to DictType.ARG (L213)", foundArgRef);

		// 5. FastObjectModelAdaptor: putFieldIfBetter with non-Field prev (L170), static method on public class (L246)
		Method putField = FastObjectModelAdaptor.class.getDeclaredMethod(
			"putFieldIfBetter", Map.class, Map.class, String.class, java.lang.reflect.Field.class);
		putField.setAccessible(true);
		Map<String, java.lang.reflect.Member> mmap = new HashMap<String, java.lang.reflect.Member>();
		Map<String, Integer> pmap = new HashMap<String, Integer>();
		Method someMethod = StaticAndFieldBean.class.getMethod("getStaticProp");
		java.lang.reflect.Field someField = StaticAndFieldBean.class.getField("staticProp");
		mmap.put("staticProp", someMethod);
		pmap.put("staticProp", Integer.valueOf(1));
		putField.invoke(null, mmap, pmap, "staticProp", someField); // prev is Method, not Field -> L170 false!
		assertSame(someMethod, mmap.get("staticProp"));
		// Public static getter resolves via adaptor, while allowStatic==false rejects static method (L246!)
		assertEquals("static-method", FastObjectModelAdaptor.INSTANCE.getProperty(null, null, new PkgSubWithStaticSuper(), "staticProp", "staticProp"));
		Method findDecl = FastObjectModelAdaptor.class.getDeclaredMethod(
			"findDeclaredPublicZeroArg", Class.class, String.class, boolean.class);
		findDecl.setAccessible(true);
		assertNull(findDecl.invoke(null, StaticAndFieldBean.class, "getStaticProp", Boolean.FALSE));
		assertNotNull(findDecl.invoke(null, StaticAndFieldBean.class, "getStaticProp", Boolean.TRUE));
		// Public subclass of package-private base emits ONLY a bridge method for getBridgeProp -> hits L249 & L252-253!
		Method bridgeM = (Method) findDecl.invoke(null, BridgeOnlyPub.class, "getBridgeProp", Boolean.TRUE);
		assertNotNull(bridgeM);
		assertTrue(bridgeM.isBridge());

		// 6. JavaIdentifierScanner remaining 1 branch (L216 pos < len false when string ends right after backslash-u)
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u", "_prevctx"));

		// 7. DefaultOutputModelFactory: rule with @after action (L64) and null controller (L68)
		Grammar afterG = buildGrammar("grammar AfterF; s @after { int a = 1; } : A ; A : 'a' ;");
		ParserFactory afterPf = new ParserFactory(new CodeGenerator(afterG)) {
			@Override public org.antlr.v4.codegen.model.decl.CodeBlock getCurrentBlock() { return null; }
			@Override public RuleFunction getCurrentRuleFunction() { return null; }
		};
		assertEquals(1, afterPf.rulePostamble(sRf, afterG.getRule("s")).size()); // controller == null -> L68 false!

		// 8. PrecompiledSTGroup: writeGroup with non-empty imports (L448)
		STGroupString parentG = new STGroupString("p() ::= \"hi\"\n");
		STGroupString childG = new STGroupString("c() ::= \"<p()>\"\n");
		childG.importTemplates(parentG);
		childG.load();
		ByteArrayOutputStream impOut = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("cg", "cg.stg", '<', '>',
			Collections.singletonMap("/c", childG.rawGetTemplate("/c")), null, new DataOutputStream(impOut));
		assertTrue(impOut.size() > 0);

		// 9. ParserFactory: getCurrentOuterMostAlt / EBNF root branches (L239,241,261,263,287)
		Grammar ebnfG = buildGrammar(
			"grammar EbnfPf;\n" +
			"s : (A | B) (A | B)? (A | B)+ (A | B)* ;\n" +
			"alt2 : A A | B B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		ParserFactory ebnfPf = new ParserFactory(new CodeGenerator(ebnfG));
		OutputModelController ebnfCtrl = new OutputModelController(ebnfPf);
		ebnfPf.setController(ebnfCtrl);
		assertNotNull(ebnfCtrl.buildParserOutputModel(false));
		// Direct call to getChoiceBlock / getLL1ChoiceBlock with ebnfRoot == null (L239, L261)
		GrammarAST realChoiceBlk = (GrammarAST) ebnfG.getRule("alt2").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		ebnfCtrl.currentRule.push(ebnfPf.rule(ebnfG.getRule("alt2")));
		assertNotNull(ebnfPf.getChoiceBlock((org.antlr.v4.tool.ast.BlockAST) realChoiceBlk,
			Arrays.asList(new CodeBlockForAlt(ebnfPf), new CodeBlockForAlt(ebnfPf)), null));
		assertNotNull(ebnfPf.getLL1ChoiceBlock((org.antlr.v4.tool.ast.BlockAST) realChoiceBlk,
			Arrays.asList(new CodeBlockForAlt(ebnfPf), new CodeBlockForAlt(ebnfPf))));

		// 10. JavaOutputModelOptimizer: cachedLl1Atn != atn (L87) & canFuseDeferredSwap altLabelCtxs empty (L196)
		JavaOutputModelOptimizer opt = new JavaOutputModelOptimizer(ctrl);
		Method getLl1 = JavaOutputModelOptimizer.class.getDeclaredMethod(
			"getLl1Analyzer", org.antlr.v4.runtime.atn.ATN.class);
		getLl1.setAccessible(true);
		Grammar g2 = buildGrammar("grammar OptSwap2; s : A ; A : 'a' ;");
		assertNotNull(getLl1.invoke(opt, g.atn));
		assertNotNull(getLl1.invoke(opt, g2.atn)); // cachedLl1Atn != atn -> L87!
		// RuleFunction with empty altLabelCtxs map (L196)
		RuleFunction emptyMapRf = pf.rule(g.getRule("s"));
		emptyMapRf.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>();
		opt.optimizeNormalRuleEntry(g.getRule("s"), emptyMapRf);
		assertNotNull(emptyMapRf);

		// 11. CodeGenerator: write(ST, fileName) with target == null (L435)
		final List<String> wFiles = new ArrayList<String>();
		Tool wTool = memoryTool(wFiles, null);
		Grammar wg = parseAndProcess(wTool, "grammar Wg3; s : A ; A : 'a' ;");
		CodeGenerator ntWGen = new CodeGenerator(wg) {
			@Override public Target getTarget() { return null; }
		};
		ntWGen.write(new ST("body"), "Wg3Out.java");
		assertTrue(wFiles.contains("Wg3Out.java"));
	}

	@Test
	public void testDirectJavaEmitterRemainingNonCtxPrefixBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar DjFinal3;\n" +
			"s[int p] locals [int a = 1, int b = 2] : A # AltA | B # AltB ;\n" +
			"plain : A ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		ctrl.directJavaMode = true;
		pf.setController(ctrl);
		ParserFile model = (ParserFile) ctrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.Parser parser = model.parser;

		// 1. DirectJavaMetadataEmitter:
		//    - L167: !hasSempreds && allowListedSempredTexts non-empty
		parser.flatSempreds = null;
		parser.sempredFuncs = null;
		parser.allowListedSempredTexts = Collections.singletonList(
			new org.antlr.v4.codegen.model.Recognizer.SempredTextEntry(0, 0, "\"true\""));
		String pAllowOut = DirectJavaCodeEmitter.renderToString(model, SourceType.SOURCE, 72);
		assertTrue(pAllowOut.contains("class DjFinal3Parser"));

		//    - L205 (lx.modes == null on direct emit), L259 (lx.flatSempreds empty list), L311 (emitModes empty list)
		Grammar lg = buildGrammar("lexer grammar DjLex3; A : 'a' ;");
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory lpf = new ParserFactory(lgen);
		OutputModelController lctrl = new OutputModelController(lpf);
		lctrl.directJavaMode = true;
		lpf.setController(lctrl);
		org.antlr.v4.codegen.model.LexerFile lf = (org.antlr.v4.codegen.model.LexerFile) lctrl.buildLexerOutputModel(false);
		org.antlr.v4.codegen.model.Lexer lx = lf.lexer;
		lx.flatActions = null;
		lx.actionFuncs = null;
		lx.flatSempreds = Collections.emptyList();
		lx.sempredFuncs = null;
		lx.modes = Collections.emptyList();
		String lexEmptyOut = DirectJavaCodeEmitter.renderToString(lf, SourceType.SOURCE, 72);
		assertTrue(lexEmptyOut.contains("class DjLex3 extends Lexer"));

		// 2. DirectJavaActionEmitter L386, L416, L429, L436:
		//    emitDumpActions on lexer with modes == emptyList, actionFuncs non-empty, sempredFuncs emptyMap, flatSempreds emptyList
		lx.modes = Collections.emptyList();
		lx.actionFuncs = new LinkedHashMap<Rule, org.antlr.v4.codegen.model.RuleActionFunction>();
		lx.actionFuncs.put(lg.getRule("A"), new org.antlr.v4.codegen.model.RuleActionFunction(lpf, lg.getRule("A"), "RuleContext"));
		lx.sempredFuncs = new LinkedHashMap<Rule, org.antlr.v4.codegen.model.RuleSempredFunction>();
		lx.flatSempreds = Collections.emptyList();
		StringWriter actSw = new StringWriter();
		DirectJavaActionEmitter.emitDumpActions(new DirectJavaWriter(actSw, "\n", 72), lx, "");
		assertTrue(actSw.toString().contains("public void action("));

		// 3. DirectJavaStructEmitter L55 (ctorAttrs empty non-null), L128 & L134 (middle mode provideCopyFrom with hasAttrs/hasCtorAttrs)
		org.antlr.v4.codegen.model.decl.StructDecl st = new org.antlr.v4.codegen.model.decl.StructDecl(pf, g.getRule("s"));
		st.ctorAttrs = new org.antlr.v4.runtime.misc.OrderedHashSet<org.antlr.v4.codegen.model.decl.AttributeDecl>();
		st.attrs = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		st.attrs.add(new TokenDecl(pf, "t1"));
		st.provideCopyFrom = true;
		parser.compactContextClasses = true;
		parser.compactControlFlow = false;
		StringWriter stSw1 = new StringWriter();
		DirectJavaStructEmitter.emitStructDecl(new DirectJavaWriter(stSw1, "\n", 72), parser, null, st, "Token");
		assertTrue(stSw1.toString().contains("this.t1 = ctx.t1;"));

		st.attrs = null;
		Attribute cAttr = new Attribute("c1", "int c1");
		cAttr.type = "int";
		st.ctorAttrs.add(new org.antlr.v4.codegen.model.decl.AttributeDecl(pf, cAttr));
		StringWriter stSw2 = new StringWriter();
		DirectJavaStructEmitter.emitStructDecl(new DirectJavaWriter(stSw2, "\n", 72), parser, null, st, "Token");
		assertTrue(stSw2.toString().contains("public SContext() { }"));

		// 4. DirectJavaRuleEmitter L141 (hasLookaheadBlock=false), L466 (2 locals -> !first true), L476 (locals == null)
		RuleFunction plainRf = model.parser.funcs.get(1);
		plainRf.hasLookaheadBlock = false;
		plainRf.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		plainRf.locals.add(new TokenDecl(pf, "loc1"));
		plainRf.locals.add(new TokenDecl(pf, "loc2"));
		StringWriter rfSw1 = new StringWriter();
		DirectJavaRuleEmitter.emitRuleFunction(new DirectJavaWriter(rfSw1, "\n", 72), parser, null, plainRf, "Token", false);
		assertTrue(rfSw1.toString().contains("Token loc1"));
		assertTrue(rfSw1.toString().contains("Token loc2"));
		assertFalse(rfSw1.toString().contains("int _alt;"));

		plainRf.locals = null;
		StringWriter rfSw2 = new StringWriter();
		DirectJavaRuleEmitter.emitRuleFunction(new DirectJavaWriter(rfSw2, "\n", 72), parser, null, plainRf, "Token", false);
		assertTrue(rfSw2.toString().contains("public final PlainContext plain()"));
	}

	private static void assertPrecNotOptimized(ParserFactory pf, LeftRecursiveRule rule, Grammar g,
											   Target target, LL1Analyzer ll1, StarBlock sb) {
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(pf, rule);
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(pf, rule.alt[1]);
		oa.addOp(sb);
		lrf.code = Collections.<SrcOp>singletonList(oa);
		JavaPrecedenceSwitchOptimizer.optimize(lrf, g, target, ll1);
		assertNull(lrf.directPrecSwitch);
	}

	private static void assertPrecNotOptimizedWithRealStar(ParserFactory pf, LeftRecursiveRule rule, Grammar g,
														   Target target, LL1Analyzer ll1, GrammarAST realStarAst,
														   CodeBlockForAlt wrapper) {
		StarBlock sb = new StarBlock(pf, realStarAst, Collections.singletonList(wrapper));
		assertPrecNotOptimized(pf, rule, g, target, ll1, sb);
	}

	private static Tool memoryTool(final List<String> written, final List<ANTLRMessage> errors) {
		Tool tool = new Tool() {
			@Override
			public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
				written.add(fileName);
				return new StringWriter();
			}
		};
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) {
				if (errors != null) errors.add(msg);
			}
			@Override public void warning(ANTLRMessage msg) { }
		});
		return tool;
	}

	private static Grammar parseAndProcess(Tool tool, String text) {
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(text));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		return g;
	}

	private static Grammar buildGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = parseAndProcess(tool, grammarText);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	public static class StaticAndFieldBean {
		public String staticProp = "field-val";
		public static String getStaticProp() { return "static-method"; }
	}

	static class PkgSubWithStaticSuper extends StaticAndFieldBean {
	}

	static class PkgBridgeBase {
		public String getBridgeProp() { return "bridged"; }
	}

	public static class BridgeOnlyPub extends PkgBridgeBase {
	}
}
