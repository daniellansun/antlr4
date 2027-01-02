/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep branch sweep (Part A) targeting {@link BoundedLL2PrecedenceOptimizer},
 * {@link BoundedLL2Optimizer}, {@link BoundedLL2Lookahead}, {@link CodeGenPipeline},
 * and {@link ErrorMessagesCompiler}.
 */
public class TestCovCodegenIter5DeepBranchSweepA {

	private static final class BuiltModel {
		final Tool tool;
		final Grammar g;
		final CodeGenerator gen;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, Grammar g, CodeGenerator gen, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.g = g;
			this.gen = gen;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel buildModel(String grammarText, String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertNotNull("Grammar ATN must build", g.atn);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, g, gen, pf, file);
	}

	private static LeftRecursiveRuleFunction findLrFunc(ParserFile file, String name) {
		for (RuleFunction rf : file.parser.funcs) {
			if (name.equals(rf.name) && rf instanceof LeftRecursiveRuleFunction) {
				return (LeftRecursiveRuleFunction) rf;
			}
		}
		return null;
	}

	@Test
	public void testBoundedLl2PrecedenceOptimizerAllRejectionAndCollisionMaskBranches() {
		// 1) External FOLLOW overlap (line 139): '+' is both op and external FOLLOW of e
		BuiltModel mFollow = buildModel(
			"grammar PrecFollowOverlap;\n" +
			"start : e '+' ;\n" +
			"e : e '+' e | e '*' e | ID ;\n" +
			"ID : [a-z]+ ;\n", "-bounded-ll2");
		LeftRecursiveRuleFunction rfFollow = findLrFunc(mFollow.file, "e");
		assertNotNull(rfFollow);
		assertNull("External FOLLOW overlap must disqualify directPrecSwitch", rfFollow.directPrecSwitch);

		// 2) Nullable recursive alt (line 121): e A?
		BuiltModel mNull = buildModel(
			"grammar PrecNullable;\n" +
			"e : e A? | e B e | C ;\n" +
			"A:'a'; B:'b'; C:'c';\n", "-bounded-ll2");
		LeftRecursiveRuleFunction rfNull = findLrFunc(mNull.file, "e");
		assertNotNull(rfNull);
		assertNull("Nullable recursive alt must disqualify directPrecSwitch", rfNull.directPrecSwitch);

		// 3) Colliding prec ops:
		//    - action after colliding prefix (stepLook == null -> line 261)
		//    - identical LA(2) after colliding prefix (unique.isNil() -> line 281, empty cases -> line 299)
		//    - 1 large unique LA(2) set (>= 7 tokens) + 0 small cases -> PrecMaskCase & innerCases.isEmpty() (lines 296, 303)
		BuiltModel mCol = buildModel(
			"grammar PrecColSweep;\n" +
			"eAct  : eAct '+' { int k = 1; } T1 | eAct '+' T2 | eAct '*' eAct | T9 ;\n" +
			"eSame : eSame '+' T1 T2 | eSame '+' T1 T3 | eSame '*' eSame | T9 ;\n" +
			"eMask : eMask '+' (T1|T2|T3|T4|T5|T6|T7|T8) | eMask '+' (T1|T2) | eMask '*' eMask | T9 ;\n" +
			"eTwoS : eTwoS '+' (T1|T2|T3) | eTwoS '+' (T4|T5|T6) | eTwoS '*' eTwoS | T9 ;\n" +
			"T1:'1'; T2:'2'; T3:'3'; T4:'4'; T5:'5'; T6:'6'; T7:'7'; T8:'8'; T9:'9';\n", "-bounded-ll2");
		LeftRecursiveRuleFunction rfAct = findLrFunc(mCol.file, "eAct");
		LeftRecursiveRuleFunction rfSame = findLrFunc(mCol.file, "eSame");
		LeftRecursiveRuleFunction rfMask = findLrFunc(mCol.file, "eMask");
		LeftRecursiveRuleFunction rfTwoS = findLrFunc(mCol.file, "eTwoS");
		assertNotNull(rfAct);
		assertNotNull(rfSame);
		assertNotNull(rfMask);
		assertNotNull(rfTwoS);
		assertNotNull("eMask should build DirectPrecSwitch with LL(2) mask arm", rfMask.directPrecSwitch);
		assertFalse("eMask should have LL(2) mask arm", rfMask.directPrecSwitch.ll2Arms.isEmpty());
		assertNotNull("eTwoS should build DirectPrecSwitch with 2 small LL(2) arms", rfTwoS.directPrecSwitch);

		// 4) Structural guard rejections on BoundedLL2PrecedenceOptimizer.optimize:
		//    star == null (line 95), inner == null (line 105), !reachesOnlyTargetPureEpsilon (line 109),
		//    prec <= 0 (line 125), hasOnlySyntheticEmptyActions non-empty / null text
		LeftRecursiveRule lr = (LeftRecursiveRule) mCol.g.getRule("eTwoS");
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(mCol.g.atn);
		Target tgt = mCol.factory.getTarget();

		LeftRecursiveRuleFunction noStar = new LeftRecursiveRuleFunction(mCol.factory, lr);
		CodeBlockForOuterMostAlt emptyOuter = new CodeBlockForOuterMostAlt(mCol.factory, lr.alt[1]);
		emptyOuter.ops = Collections.<SrcOp>emptyList();
		noStar.code = Collections.<SrcOp>singletonList(emptyOuter);
		BoundedLL2PrecedenceOptimizer.optimize(noStar, mCol.factory, mCol.g, tgt, ll1);
		assertNull(noStar.directPrecSwitch);

		// star with empty alt body -> extractEligibleInnerAlt returns null (line 105)
		LeftRecursiveRuleFunction realLr = findLrFunc(mFollow.file, "e");
		CodeBlockForOuterMostAlt realOuter = (CodeBlockForOuterMostAlt) realLr.code.get(0);
		StarBlock realStar = null;
		for (SrcOp op : realOuter.ops) {
			if (op instanceof StarBlock) {
				realStar = (StarBlock) op;
				break;
			}
		}
		assertNotNull(realStar);
		List<CodeBlockForAlt> savedStarAlts = realStar.alts;
		try {
			CodeBlockForAlt emptyBody = new CodeBlockForAlt(mFollow.factory);
			emptyBody.ops = Collections.<SrcOp>emptyList();
			realStar.alts = Collections.singletonList(emptyBody);
			BoundedLL2PrecedenceOptimizer.optimize(realLr, mFollow.factory, mFollow.g, mFollow.factory.getTarget(),
				LL1Analyzer.createSingleThreaded(mFollow.g.atn));
			assertNull(realLr.directPrecSwitch);
		}
		finally {
			realStar.alts = savedStarAlts;
		}

		// hasOnlySyntheticEmptyActions with null text & non-empty text
		Rule rTmp = mCol.g.getRule("eTwoS");
		List<ActionAST> savedActs = rTmp.actions;
		try {
			rTmp.actions = Collections.singletonList(new ActionAST(new CommonToken(ANTLRParser.ACTION, null)));
			assertFalse(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(rTmp));
			rTmp.actions = Collections.singletonList(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ x++; }")));
			assertFalse(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(rTmp));
		}
		finally {
			rTmp.actions = savedActs;
		}
	}

	@Test
	public void testBoundedLl2OptimizerAndLookaheadDeepBranches() {
		// 1) Grammar exercising:
		//    - non-greedy StarBlock / OptionalBlock (line 165)
		//    - residual k>2 collision with 2 large arms vs 1 large mask arm + 0 small arms vs small >2 tokens
		//    - helper name collision (_ll2Predict_0 in @members -> line 550)
		//    - 17-deep rule chain hitting MAX_WALK_DEPTH in collectAfterToken (line 175)
		//    - recursive rule cycle hitting calledRules.get in walkLook (line 285)
		StringBuilder deep = new StringBuilder();
		deep.append("grammar Ll2DeepSweep;\n");
		deep.append("@members { int _ll2Predict_0; int _ll2Predict_1; }\n");
		deep.append("start : ngStar ngOpt twoLarge oneMaskOnly bigSmall recChoice deepChoice ;\n");
		deep.append("ngStar : (T1 T2 | T1 T3)*? T1 T4 ;\n");
		deep.append("ngOpt  : (T1 T2 | T1 T3)?? T1 T4 ;\n");
		deep.append("twoLarge : T1 (T2|T3|T4|T5|T6|T7|T8|T9) | T1 (T2|T10|T11|T12|T13|T14|T15|T16) ;\n");
		deep.append("oneMaskOnly : T1 (T2|T3|T4|T5|T6|T7|T8|T9) | T1 T2 T10 ;\n");
		deep.append("bigSmall : T1 (T2|T3|T4|T5|T6|T7|T8|T9) | T1 (T2|T10|T11|T12) ;\n");
		deep.append("recChoice : T1 recLoop | T1 T2 ;\n");
		deep.append("recLoop : recLoop T3 | T4 ;\n");
		deep.append("deepChoice : T1 d0 | T1 T2 ;\n");
		for (int i = 0; i < 18; i++) {
			deep.append("d").append(i).append(" : ");
			if (i < 17) deep.append("d").append(i + 1).append(" ;\n");
			else deep.append("T3 ;\n");
		}
		for (int t = 1; t <= 16; t++) {
			deep.append("T").append(t).append(" : 't").append(t).append("' ;\n");
		}
		BuiltModel m = buildModel(deep.toString(), "-bounded-ll2");
		assertNotNull(m.file.parser);

		// Also analyze twoLarge with factory == null (hits line 463 residual=true & residual=false!)
		DecisionState twoLargeDs = null;
		DecisionState oneMaskDs = null;
		for (DecisionState ds : m.g.atn.decisionToState) {
			if (ds == null) continue;
			String rName = m.g.getRule(ds.ruleIndex).name;
			if ("twoLarge".equals(rName) && ds.getNumberOfTransitions() == 2) twoLargeDs = ds;
			if ("oneMaskOnly".equals(rName) && ds.getNumberOfTransitions() == 2) oneMaskDs = ds;
		}
		assertNotNull(twoLargeDs);
		assertNotNull(oneMaskDs);
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(null, m.g, twoLargeDs, m.factory.getTarget()));
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(null, m.g, oneMaskDs, m.factory.getTarget()));

		// 2) tryBuildMaskCase guards: EOF-only (positive.isNil -> line 529) & > MAX_MASK_TERMS disjoint words (line 534)
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, IntervalSet.of(Token.EOF), 1, "_la"));
		IntervalSet hugeSpan = new IntervalSet();
		hugeSpan.add(1);
		hugeSpan.add(70);
		hugeSpan.add(140);
		hugeSpan.add(210);
		hugeSpan.add(280);
		hugeSpan.add(350);
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, hugeSpan, 1, "_la"));

		// 3) isStructuralCandidate false branches via synthetic Choice variants
		AltBlock realAlt = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("twoLarge".equals(rf.name) && rf.code.get(0) instanceof AltBlock) {
				realAlt = (AltBlock) rf.code.get(0);
			}
		}
		assertNotNull(realAlt);
		CodeBlockForAlt emptyAlt = new CodeBlockForAlt(m.factory);
		emptyAlt.ops = Collections.<SrcOp>emptyList();

		AltBlock badDec = new AltBlock(m.factory, realAlt.ast, Arrays.asList(emptyAlt, emptyAlt));
		badDec.decision = -1;
		AltBlock badState = new AltBlock(m.factory, realAlt.ast, Arrays.asList(emptyAlt, emptyAlt));
		badState.stateNumber = -999;
		AltBlock defAlt = new AltBlock(m.factory, realAlt.ast, Arrays.asList(emptyAlt, emptyAlt));
		defAlt.deferredRule = m.file.parser.funcs.get(0);
		AltBlock badNAlts = new AltBlock(m.factory, realAlt.ast, Collections.singletonList(emptyAlt));
		AltBlock withLabel = new AltBlock(m.factory, realAlt.ast, Arrays.asList(emptyAlt, emptyAlt));
		withLabel.label = new Decl(m.factory, "lbl", "Token lbl");
		RuleFunction synthRf = new RuleFunction(m.factory, m.g.getRule("twoLarge"));
		synthRf.code = Arrays.<SrcOp>asList(badDec, badState, defAlt, badNAlts, withLabel);
		BoundedLL2Optimizer.optimize(synthRf, m.factory, m.g);
		assertNull(badDec.directLl2);
		assertNull(defAlt.directLl2);
		assertNull(badNAlts.directLl2);

		// 4) BoundedLL2Lookahead: visited cap (>1024) in collectAfterToken (line 144) & walkLook (line 241),
		//    plus depth-0 blocked predicate (line 295) vs depth-2 allowed predicate & synthetic action
		ATN bigAtn = new ATN(ATNType.PARSER, 10);
		BasicState prev = null;
		for (int i = 0; i < 1030; i++) {
			BasicState s = new BasicState();
			s.stateNumber = i;
			bigAtn.states.add(s);
			if (prev != null) {
				prev.addTransition(new EpsilonTransition(s));
			}
			prev = s;
		}
		assertNull("Visited cap in collectAfterToken must return null",
			BoundedLL2Lookahead.collectAfterToken(bigAtn, bigAtn.states.get(0), 1, null));
		assertNull("Visited cap in walkLook must return null",
			BoundedLL2Lookahead.computeLook(bigAtn, bigAtn.states.get(0), PredictionContext.EMPTY_LOCAL, 0, null));

		// Depth-0 blocked predicate vs depth-2 allowed predicate & synthetic ActionTransition
		ATN predAtn = new ATN(ATNType.PARSER, 10);
		BasicState p0 = new BasicState(); p0.stateNumber = 0;
		BasicState p1 = new BasicState(); p1.stateNumber = 1;
		BasicState p2 = new BasicState(); p2.stateNumber = 2;
		BasicState p3 = new BasicState(); p3.stateNumber = 3;
		p0.addTransition(new PredicateTransition(p1, 0, 0, true)); // ctx-dependent pred
		p1.addTransition(new ActionTransition(p2, 0, -1, false));  // synthetic empty action
		p2.addTransition(new AtomTransition(p3, 1));
		predAtn.states.addAll(Arrays.<ATNState>asList(p0, p1, p2, p3));
		BitSet allowR0 = new BitSet();
		allowR0.set(0);
		assertNull("Depth-0 predicate must block walkLook",
			BoundedLL2Lookahead.computeLook(predAtn, p0, PredictionContext.EMPTY_LOCAL, 0, allowR0));
		IntervalSet allowedAtDepth2 = BoundedLL2Lookahead.computeLook(
			predAtn, p0, PredictionContext.EMPTY_LOCAL, 2, allowR0);
		assertNotNull("Depth-2 ctx-dependent predicate should pass walkLook", allowedAtDepth2);
		assertTrue(allowedAtDepth2.contains(1));

		// EOF collision in analyzeStrongSll2 (line 229)
		ATN eofAtn = new ATN(ATNType.PARSER, 5);
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.stateNumber = 0; d0.decision = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.stateNumber = 1; stop0.ruleIndex = 0;
		BlockEndState end0 = new BlockEndState(); end0.stateNumber = 2;
		d0.endState = end0;
		d0.addTransition(new EpsilonTransition(stop0));
		d0.addTransition(new EpsilonTransition(stop0));
		eofAtn.states.addAll(Arrays.<ATNState>asList(d0, stop0, end0));
		eofAtn.decisionToState.add(d0);
		ATN savedAtn = m.g.atn;
		try {
			m.g.atn = eofAtn;
			assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, d0, m.factory.getTarget()));
		}
		finally {
			m.g.atn = savedAtn;
		}
	}

	@Test
	public void testCodeGenPipelineHeaderAndHeadlessVizAndErrorMessagesCompilerBranches() throws Exception {
		// 1) CodeGenPipeline with custom non-Java TargetProvider (needsHeader() == true!) + -visitor + -listener
		//    in MemoryToolFileSystem — covers ALL 8 target.needsHeader() branches (lines 90, 95, 103, 114, 118, 128, 139, 143)
		//    AND ErrorMessagesCompiler non-Java target check (lines 97-99)!
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		ClassLoader hdrCl = createProviderClassLoader(prevCl, CovHdrTargetProvider.class.getName());
		Thread.currentThread().setContextClassLoader(hdrCl);
		try {
			MemoryToolFileSystem memFs = MemoryToolFileSystem.create();
			Tool hdrTool = new Tool(new String[] { "-Dlanguage=CovHdr", "-visitor", "-listener", "-o", "/out" }, memFs);
			hdrTool.removeListeners();
			hdrTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { }
				@Override public void warning(ANTLRMessage msg) { }
			});
			GrammarRootAST hdrRoot = hdrTool.parseGrammarFromString(
				"grammar CovHdrGram;\n" +
				"start : ID ;\n" +
				"ID : [a-z]+ ;\n");
			Grammar hdrG = hdrTool.createGrammar(hdrRoot);
			hdrG.fileName = "/CovHdrGram.g4";
			hdrTool.process(hdrG, true);

			GrammarRootAST lexRoot = hdrTool.parseGrammarFromString(
				"lexer grammar CovHdrLex;\n" +
				"ID : [a-z]+ ;\n");
			Grammar lexG = hdrTool.createGrammar(lexRoot);
			lexG.fileName = "/CovHdrLex.g4";
			hdrTool.process(lexG, true);

			Map<String, String> hdrOut = memFs.snapshotText();
			boolean sawParserH = false, sawLexerH = false, sawListenerH = false, sawVisitorH = false;
			for (String p : hdrOut.keySet()) {
				if (p.endsWith("CovHdrGramParser.h")) sawParserH = true;
				if (p.endsWith("CovHdrLex.h")) sawLexerH = true;
				if (p.endsWith("CovHdrGramListener.h")) sawListenerH = true;
				if (p.endsWith("CovHdrGramVisitor.h")) sawVisitorH = true;
			}
			assertTrue("Expected parser header generated: " + hdrOut.keySet(), sawParserH);
			assertTrue("Expected lexer header generated: " + hdrOut.keySet(), sawLexerH);
			assertTrue("Expected listener header generated: " + hdrOut.keySet(), sawListenerH);
			assertTrue("Expected visitor header generated: " + hdrOut.keySet(), sawVisitorH);

			// ErrorMessagesCompiler non-Java target rejection (lines 97-99!)
			List<String> nonJavaErrors = new ArrayList<String>();
			Tool njTool = new Tool(new String[] { "-Dlanguage=CovHdr", "-compile-error-messages", "dummy.messages" });
			njTool.removeListeners();
			njTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { nonJavaErrors.add(String.valueOf(msg)); }
				@Override public void warning(ANTLRMessage msg) { }
			});
			Grammar njG = njTool.createGrammar(njTool.parseGrammarFromString(
				"grammar NonJavaErrMsg;\nstart : A ;\nA : 'a' ;\n"));
			njTool.process(njG, false);
			ErrorMessagesCompiler.compileMessagesIfRequested(njG);
			assertFalse("Non-Java -compile-error-messages must report an error", nonJavaErrors.isEmpty());
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
		}

		// 2) CodeGenPipeline.writeRecognizer with launch_ST_inspector = true in headless mode (lines 196, 200-209)
		if (GraphicsEnvironment.isHeadless()) {
			boolean prevTrack = STGroup.trackCreationEvents;
			boolean prevVerbose = STGroup.verbose;
			try {
				Tool vizTool = new Tool();
				vizTool.launch_ST_inspector = true;
				vizTool.removeListeners();
				vizTool.addListener(new ANTLRToolListener() {
					@Override public void info(String msg) { }
					@Override public void error(ANTLRMessage msg) { }
					@Override public void warning(ANTLRMessage msg) { }
				});
				Grammar vg = vizTool.createGrammar(vizTool.parseGrammarFromString(
					"grammar VizHeadless;\nstart : A ;\nA : 'a' ;\n"));
				vizTool.process(vg, false);
				CodeGenPipeline pipe = new CodeGenPipeline(vg);
				CodeGenerator vgen = new CodeGenerator(vg);
				ST st = new ST("class Dummy {}");
				try {
					pipe.writeRecognizer(st, vgen, SourceType.SOURCE);
					fail("Expected HeadlessException from StVizBridge in headless environment");
				}
				catch (HeadlessException expected) {
					assertNotNull(expected);
				}
			}
			finally {
				STGroup.trackCreationEvents = prevTrack;
				STGroup.verbose = prevVerbose;
			}
		}

		// 3) ErrorMessagesCompiler: isSafeOutputFileName (line 389) and real-FS writeText (lines 398-404)
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName(null));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName(""));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("../evil.java"));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("a/b.java"));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("a\\b.java"));
		assertTrue(ErrorMessagesCompiler.isSafeOutputFileName("SafeErrorMessages.java"));

		// Real-FS writeText: nested new subdir (succeeds) + parent is existing regular file (IOException -> line 400!)
		Path tmpDir = Files.createTempDirectory("antlr4-cov-errmsg-");
		try {
			File nestedOut = new File(new File(tmpDir.toFile(), "sub1/sub2"), "gen.messages");
			Tool fsTool = new Tool(new String[] { "-gen-error-messages", nestedOut.getAbsolutePath() });
			fsTool.removeListeners();
			fsTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { }
				@Override public void warning(ANTLRMessage msg) { }
			});
			Grammar fsG = fsTool.createGrammar(fsTool.parseGrammarFromString(
				"grammar FsErrMsg;\nstart : A ;\nA : 'a' ;\n"));
			fsTool.process(fsG, false);
			assertTrue("Expected generated error messages file on real FS", nestedOut.isFile());

			// Now use the existing regular file as a parent directory -> mkdirs() fails -> line 400 throws IOException
			List<String> fsErrors = new ArrayList<String>();
			Tool badFsTool = new Tool(new String[] {
				"-gen-error-messages", new File(nestedOut, "child.messages").getAbsolutePath()
			});
			badFsTool.removeListeners();
			badFsTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { fsErrors.add(String.valueOf(msg)); }
				@Override public void warning(ANTLRMessage msg) { }
			});
			Grammar badFsG = badFsTool.createGrammar(badFsTool.parseGrammarFromString(
				"grammar BadFsErrMsg;\nstart : A ;\nA : 'a' ;\n"));
			badFsTool.process(badFsG, false);
			assertFalse("Uncreatable parent directory must report CANNOT_WRITE_FILE error", fsErrors.isEmpty());
		}
		finally {
			deleteRecursively(tmpDir.toFile());
		}
	}

	public static final class CovHdrTargetProvider implements TargetProvider {
		@Override public String getLanguage() { return "CovHdr"; }
		@Override public Target createTarget(CodeGenerator gen) { return new CovHdrTarget(gen); }
	}

	private static final class CovHdrTarget extends JavaTarget {
		CovHdrTarget(CodeGenerator gen) { super(gen); }
		@Override public String getLanguage() { return "CovHdr"; }
		@Override public boolean needsHeader() { return true; }
		@Override public String getRecognizerFileName(boolean header) {
			return super.getRecognizerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getListenerFileName(boolean header) {
			return super.getListenerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getBaseListenerFileName(boolean header) {
			return super.getBaseListenerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getVisitorFileName(boolean header) {
			return super.getVisitorFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getBaseVisitorFileName(boolean header) {
			return super.getBaseVisitorFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override
		protected STGroup loadTemplates() {
			final STGroup base = new JavaTarget(getCodeGenerator()).getTemplates();
			return new STGroup() {
				@Override
				public ST getInstanceOf(String name) {
					if ("headerFileExtension".equals(name) || "/headerFileExtension".equals(name)) {
						return new ST(".h");
					}
					if (name != null && name.endsWith("Header")) {
						ST s = base.getInstanceOf(name.substring(0, name.length() - 6));
						if (s != null) return s;
					}
					return base.getInstanceOf(name);
				}
				@Override
				public boolean isDefined(String name) {
					if ("headerFileExtension".equals(name) || "/headerFileExtension".equals(name)) {
						return true;
					}
					if (name != null && name.endsWith("Header")
							&& base.isDefined(name.substring(0, name.length() - 6))) {
						return true;
					}
					return base.isDefined(name);
				}
			};
		}
	}

	private static ClassLoader createProviderClassLoader(ClassLoader parent, final String providerClassName) {
		final String svc = "META-INF/services/" + TargetProvider.class.getName();
		return new ClassLoader(parent) {
			@Override
			public Enumeration<URL> getResources(String name) throws IOException {
				if (svc.equals(name)) {
					final byte[] data = (providerClassName + "\n").getBytes(StandardCharsets.UTF_8);
					URL url = new URL("mem", "", 0, "/" + svc, new URLStreamHandler() {
						@Override
						protected URLConnection openConnection(URL u) {
							return new URLConnection(u) {
								@Override public void connect() { }
								@Override public InputStream getInputStream() { return new ByteArrayInputStream(data); }
							};
						}
					});
					return Collections.enumeration(Collections.singletonList(url));
				}
				return super.getResources(name);
			}
		};
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) return;
		File[] kids = f.listFiles();
		if (kids != null) {
			for (File k : kids) deleteRecursively(k);
		}
		f.delete();
	}

	public static final class NoBaseHdrTargetProvider implements TargetProvider {
		@Override public String getLanguage() { return "NoBaseHdr"; }
		@Override public Target createTarget(CodeGenerator gen) { return new NoBaseHdrTarget(gen); }
	}

	private static final class NoBaseHdrTarget extends JavaTarget {
		static volatile boolean failHeaderTemplate;

		NoBaseHdrTarget(CodeGenerator gen) { super(gen); }
		@Override public String getLanguage() { return "NoBaseHdr"; }
		@Override public boolean needsHeader() { return true; }
		@Override public boolean wantsBaseListener() { return false; }
		@Override public boolean wantsBaseVisitor() { return false; }
		@Override public String getRecognizerFileName(boolean header) {
			return super.getRecognizerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getListenerFileName(boolean header) {
			return super.getListenerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getBaseListenerFileName(boolean header) {
			return super.getBaseListenerFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getVisitorFileName(boolean header) {
			return super.getVisitorFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override public String getBaseVisitorFileName(boolean header) {
			return super.getBaseVisitorFileName(header).replace(".java", header ? ".h" : ".cpp");
		}
		@Override
		protected STGroup loadTemplates() {
			final STGroup base = new JavaTarget(getCodeGenerator()).getTemplates();
			return new STGroup() {
				@Override
				public ST getInstanceOf(String name) {
					if ("headerFileExtension".equals(name) || "/headerFileExtension".equals(name)) {
						return new ST(".h");
					}
					if (failHeaderTemplate && "ParserFileHeader".equals(name)) {
						return null;
					}
					if (name != null && name.endsWith("Header")) {
						ST s = base.getInstanceOf(name.substring(0, name.length() - 6));
						if (s != null) return s;
					}
					return base.getInstanceOf(name);
				}
				@Override
				public boolean isDefined(String name) {
					if ("headerFileExtension".equals(name) || "/headerFileExtension".equals(name)) {
						return true;
					}
					if (failHeaderTemplate && "ParserFileHeader".equals(name)) {
						return false;
					}
					if (name != null && name.endsWith("Header")
							&& base.isDefined(name.substring(0, name.length() - 6))) {
						return true;
					}
					return base.isDefined(name);
				}
			};
		}
	}

	@Test
	public void testIter4SurgicalPipelineControllerAndLeftRecBranches() throws Exception {
		// 1) CodeGenPipeline L90 (header error), L118 (wantsBaseListener==false), L143 (wantsBaseVisitor==false)
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(
				createProviderClassLoader(prevCl, NoBaseHdrTargetProvider.class.getName()));
			MemoryToolFileSystem memFs = MemoryToolFileSystem.create();
			Tool nbTool = new Tool(new String[] {
				"-Dlanguage=NoBaseHdr", "-listener", "-visitor", "-o", "/out"
			}, memFs);
			nbTool.removeListeners();
			nbTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { }
				@Override public void warning(ANTLRMessage msg) { }
			});
			Grammar nbG = nbTool.createGrammar(nbTool.parseGrammarFromString(
				"grammar NoBaseP;\nstart : A ;\nA : 'a' ;\n"));
			nbG.fileName = "/NoBaseP.g4";
			nbTool.process(nbG, true);
			Map<String, String> outMap = memFs.snapshotText();
			assertTrue(outMap.containsKey("/out/NoBasePParser.h"));
			assertTrue(outMap.containsKey("/out/NoBasePListener.cpp"));
			assertFalse(outMap.containsKey("/out/NoBasePBaseListener.cpp"));
			assertFalse(outMap.containsKey("/out/NoBasePBaseVisitor.cpp"));

			// Now fail ParserFileHeader template -> generateParser(true) adds error -> L90 false!
			NoBaseHdrTarget.failHeaderTemplate = true;
			try {
				MemoryToolFileSystem errFs = MemoryToolFileSystem.create();
				Tool errHdrTool = new Tool(new String[] { "-Dlanguage=NoBaseHdr", "-o", "/out" }, errFs);
				errHdrTool.removeListeners();
				errHdrTool.addListener(new ANTLRToolListener() {
					@Override public void info(String msg) { }
					@Override public void error(ANTLRMessage msg) { }
					@Override public void warning(ANTLRMessage msg) { }
				});
				Grammar errG = errHdrTool.createGrammar(errHdrTool.parseGrammarFromString(
					"grammar FailHdrP;\nstart : A ;\nA : 'a' ;\n"));
				errG.fileName = "/FailHdrP.g4";
				errHdrTool.process(errG, true);
				assertTrue(errHdrTool.errMgr.getNumErrors() > 0);
				assertFalse(errFs.exists("/out/FailHdrPParser.h"));
			}
			finally {
				NoBaseHdrTarget.failHeaderTemplate = false;
			}
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
		}

		// 2) CodeGenPipeline L164: compile_error_messages fails while gen_ast=true (errorCount mismatch)
		//    AND ast_spec != null with gen_ast == false!
		MemoryToolFileSystem postFs = MemoryToolFileSystem.create();
		Tool postErrTool = new Tool(new String[] {
			"-compile-error-messages", "/missing.messages", "-gen-ast", "-o", "/out"
		}, postFs);
		postErrTool.removeListeners();
		postErrTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar postG = postErrTool.createGrammar(postErrTool.parseGrammarFromString(
			"grammar PostErr;\nstart : A ;\nA : 'a' ;\n"));
		postG.fileName = "/PostErr.g4";
		postErrTool.process(postG, true);
		assertTrue(postErrTool.errMgr.getNumErrors() > 0);
		assertFalse(postFs.exists("/out/PostErrAst.java"));

		// ast_spec != null with gen_ast == false -> L164 short-circuit second operand!
		MemoryToolFileSystem specFs = MemoryToolFileSystem.create();
		try (java.io.Writer sw = specFs.openWriter("/s.ast", "UTF-8")) {
			sw.write("prune ';';\n");
		}
		Tool specOnlyTool = new Tool(new String[] { "-ast-spec", "/s.ast", "-o", "/out" }, specFs);
		specOnlyTool.removeListeners();
		specOnlyTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar specG = specOnlyTool.createGrammar(specOnlyTool.parseGrammarFromString(
			"grammar SpecOnlyPipe;\nstart : A ';' ;\nA : 'a' ;\n"));
		specG.fileName = "/SpecOnlyPipe.g4";
		specOnlyTool.process(specG, true);
		assertTrue(specFs.exists("/out/SpecOnlyPipeAst.java"));

		// 3) OutputModelController L155-156, L205, L208, L502
		Tool ctrlTool = new Tool();
		ctrlTool.removeListeners();
		ctrlTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		// Pure non-left-rec grammar so g.sempreds is empty -> hits L155 (sempredFuncs==null) & L156 (sempredFuncs non-empty)!
		Grammar plainSpG = ctrlTool.createGrammar(ctrlTool.parseGrammarFromString(
			"grammar PlainSp;\nstart : A ;\nA:'a';\n"));
		ctrlTool.process(plainSpG, false);
		ParserFactory plainPf1 = new ParserFactory(new CodeGenerator(plainSpG));
		OutputModelController plainCtrl1 = new OutputModelController(plainPf1);
		plainPf1.setController(plainCtrl1);
		plainCtrl1.addExtension(new CodeGeneratorExtension(plainPf1) {
			@Override
			public org.antlr.v4.codegen.model.Parser parser(org.antlr.v4.codegen.model.Parser p) {
				p.sempredFuncs = null;
				return p;
			}
		});
		assertNotNull(plainCtrl1.buildParserOutputModel(false));

		ParserFactory plainPf2 = new ParserFactory(new CodeGenerator(plainSpG));
		OutputModelController plainCtrl2 = new OutputModelController(plainPf2);
		plainPf2.setController(plainCtrl2);
		plainCtrl2.addExtension(new CodeGeneratorExtension(plainPf2) {
			@Override
			public org.antlr.v4.codegen.model.Parser parser(org.antlr.v4.codegen.model.Parser p) {
				Rule r = plainSpG.getRule("start");
				p.sempredFuncs.put(r, new org.antlr.v4.codegen.model.RuleSempredFunction(plainPf2, r, "StartContext"));
				return p;
			}
		});
		assertNotNull(plainCtrl2.buildParserOutputModel(false));

		// L502: isDeferrableDirectLeftRecRule with primaryAltBlock.label != null, preamble == null, and preamble non-empty
		Grammar spG = ctrlTool.createGrammar(ctrlTool.parseGrammarFromString(
			"grammar CtrlBranches;\nstart : e ;\ne : e '+' e #add | A #a | B #b ;\nA:'a'; B:'b';\n"));
		ctrlTool.process(spG, false);
		ParserFactory spPf = new ParserFactory(new CodeGenerator(spG));
		OutputModelController spCtrl = new OutputModelController(spPf);
		spPf.setController(spCtrl);
		LeftRecursiveRule lr = (LeftRecursiveRule) spG.getRule("e");
		org.antlr.v4.tool.ast.GrammarAST lrBlk = (org.antlr.v4.tool.ast.GrammarAST)
			lr.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		AltBlock abLbl = new AltBlock(spPf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abLbl.label = new Decl(spPf, "x", "Token x");
		AltBlock abNullPre = new AltBlock(spPf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abNullPre.preamble = null;
		AltBlock abPre = new AltBlock(spPf, lrBlk, Collections.<CodeBlockForAlt>emptyList());
		abPre.addPreambleOp(new org.antlr.v4.codegen.model.CaptureNextTokenType(spPf, "_la"));
		Map<String, org.antlr.v4.codegen.model.decl.AltLabelStructDecl> lblMap =
			Collections.singletonMap("a", new org.antlr.v4.codegen.model.decl.AltLabelStructDecl(spPf, lr, "a"));
		java.lang.reflect.Method mDefer = OutputModelController.class.getDeclaredMethod(
			"isDeferrableDirectLeftRecRule", Target.class, LeftRecursiveRule.class, SrcOp.class, Map.class);
		mDefer.setAccessible(true);
		assertFalse((Boolean) mDefer.invoke(spCtrl, spPf.getTarget(), lr, abLbl, lblMap));
		assertTrue((Boolean) mDefer.invoke(spCtrl, spPf.getTarget(), lr, abNullPre, lblMap));
		assertFalse((Boolean) mDefer.invoke(spCtrl, spPf.getTarget(), lr, abPre, lblMap));

		// L205, L208: lexer with null actionFuncs & sempredFuncs via OutputModelController.lexer override
		org.antlr.v4.tool.LexerGrammar lxG = (org.antlr.v4.tool.LexerGrammar) ctrlTool.createGrammar(
			ctrlTool.parseGrammarFromString("lexer grammar CtrlLexNull;\nA : 'a' ;\n"));
		ctrlTool.process(lxG, false);
		LexerFactory lxF = new LexerFactory(new CodeGenerator(lxG));
		OutputModelController lxCtrl = new OutputModelController(lxF) {
			@Override
			public org.antlr.v4.codegen.model.Lexer lexer(org.antlr.v4.codegen.model.LexerFile file) {
				org.antlr.v4.codegen.model.Lexer l = super.lexer(file);
				l.actionFuncs = null;
				l.sempredFuncs = null;
				return l;
			}
		};
		lxF.setController(lxCtrl);
		assertNotNull(lxCtrl.buildLexerOutputModel(false));

		// 4) LeftRecursiveOutputModelSupport L116, L118, L210, L247:
		//    - e3 unlabeled non-LL(1) multi-primary left-rec rule -> primaryStuff is AltBlock, altLabelCtxs==null (L118!)
		//      AND canOmitPrevCtx==true with recRuleSetPrevCtx(dummy) lacking omitPrevCtx (L210!)
		Grammar lrG = ctrlTool.createGrammar(ctrlTool.parseGrammarFromString(
			"grammar LrSupportEdges;\n" +
			"e1 : xs+=e1 '+' e1 #add | x=e1 '*' e1 #mul | A #a | B #b ;\n" +
			"e2 : e2 '+' e2 #add2 | A #onlyPrim ;\n" +
			"e3 : e3 '+' e3 | A B | A C ;\n" +
			"A:'a'; B:'b'; C:'c';\n"));
		ctrlTool.process(lrG, false);
		final STGroup realJavaStg = new JavaTarget(new CodeGenerator(lrG)).getTemplates();
		final org.stringtemplate.v4.STGroupString overrideStg = new org.stringtemplate.v4.STGroupString(
			"recRuleDeferredAltInit(ctxName, decState, hasLabel) ::= <</* <ctxName> <decState> <hasLabel> */>>\n" +
			"recRuleSetPrevCtx(dummy) ::= <</* prev */>>\n" +
			"recRuleLabeledAltStartAction(ruleName, currentAltLabel, ctxName, label) ::= <</* <ruleName> <ctxName> <label> */>>\n" +
			"recRuleAltStartAction(ruleName, ctxName, label) ::= <</* <ruleName> <ctxName> <label> */>>\n");
		CodeGenerator slimTplCg = new CodeGenerator(lrG) {
			private Target slimTarget;
			@Override
			public Target getTarget() {
				if (slimTarget == null) {
					slimTarget = new JavaTarget(this) {
						@Override
						protected STGroup loadTemplates() {
							return new STGroup() {
								@Override
								public ST getInstanceOf(String name) {
									if (overrideStg.isDefined(name)) {
										return overrideStg.getInstanceOf(name);
									}
									return realJavaStg.getInstanceOf(name);
								}
							};
						}
					};
				}
				return slimTarget;
			}
		};
		ParserFactory slimPf = new ParserFactory(slimTplCg);
		OutputModelController slimCtrl = new OutputModelController(slimPf);
		slimPf.setController(slimCtrl);
		assertNotNull(slimCtrl.buildParserOutputModel(false));
		assertTrue("Missing isListLabel formal arg on list-labeled LR alt must report CODE_TEMPLATE_ARG_ISSUE",
			ctrlTool.errMgr.getNumErrors() > 0);
	}
}
