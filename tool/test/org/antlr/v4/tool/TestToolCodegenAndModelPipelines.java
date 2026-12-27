/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNVisitor;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.automata.TailEpsilonRemover;
import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.CodeGenPipeline;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.CodeGeneratorExtension;
import org.antlr.v4.codegen.DefaultOutputModelFactory;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelWalker;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.TargetProvider;
import org.antlr.v4.codegen.UnicodeEscapes;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.dbg;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.HdrTarget;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.semantics.PredicatePurityAnalyzer;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.misc.STMessage;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for tool caching/pooling/concurrency, {@link TargetProvider} SPI,
 * {@link OutputModelWalker}, {@link CodeGenPipeline}, and optimizer soundness.
 */
public class TestToolCodegenAndModelPipelines extends BaseTest {

	private static final ANTLRToolListener SILENT = org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;

	@Test
	public void testCachePoolingConcurrencySpiAndOptimizerSoundness() throws Exception {
		// 1. ATNSerializationCache hit, defensive copy, mutation invalidation
		Grammar g = new Grammar("grammar T; s : 'a' | 'b' ;");
		List<String> ruleNames = Arrays.asList(g.getRuleNames());
		IntegerList first = ATNSerializationCache.getSerialized(g, g.atn, ruleNames);
		IntegerList second = ATNSerializationCache.getSerialized(g, g.atn, ruleNames);
		assertEquals(first, second);
		first.add(999);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		int[] arr = ATNSerializationCache.getSerializedArray(g, g.atn, ruleNames);
		assertArrayEquals(second.toArray(), arr);
		arr[0] = -12345;
		assertArrayEquals(second.toArray(), ATNSerializationCache.getSerializedArray(g, g.atn, ruleNames));
		assertEquals(second, ATNSerializationCache.getSerialized(null, g.atn, ruleNames));
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, null));
		List<String> otherNames = Collections.singletonList("other");
		IntegerList otherSer = ATNSerializationCache.getSerialized(g, g.atn, otherNames);
		assertEquals(otherSer, ATNSerializationCache.getSerialized(g, g.atn, otherNames));

		ATN origAtn = g.atn, otherAtn = new ATN(ATNType.PARSER, 1);
		otherAtn.ruleToStartState = new RuleStartState[0];
		otherAtn.ruleToStopState = new RuleStopState[0];
		assertNotNull(ATNSerializationCache.getSerialized(g, otherAtn, ruleNames));
		g.atn = otherAtn;
		assertNotNull(ATNSerializationCache.getSerialized(g, otherAtn, ruleNames));
		g.atn = origAtn;
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.states.add(null);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.states.remove(g.atn.states.size() - 1);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		BasicBlockStartState exDec = new BasicBlockStartState();
		exDec.stateNumber = 0;
		g.atn.decisionToState.add(exDec);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.decisionToState.remove(g.atn.decisionToState.size() - 1);
		TokensStartState exMode = new TokensStartState();
		exMode.stateNumber = 0;
		g.atn.modeToStartState.add(exMode);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.modeToStartState.remove(g.atn.modeToStartState.size() - 1);
		RuleStartState[] origStarts = g.atn.ruleToStartState;
		g.atn.ruleToStartState = new RuleStartState[0];
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.ruleToStartState = origStarts;
		IntegerList nullRn = ATNSerializationCache.getSerialized(g, g.atn, null);
		assertEquals(nullRn, ATNSerializationCache.getSerialized(g, g.atn, null));
		g.atn.lexerActions = new LexerAction[0];
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.lexerActions = null;
		ATNSerializationCache.invalidate(g);
		ATNSerializationCache.invalidate(null);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		// 2. TailEpsilonRemover pooled stamp expansion, wrap-around & ATNVisitor cycle safety
		ATN atn = new ATN(ATNType.PARSER, 4);
		for (int i = 0; i < 80; i++) atn.addState(new BasicState());
		BasicState p = (BasicState) atn.states.get(70), q = (BasicState) atn.states.get(71), cycle = (BasicState) atn.states.get(72);
		BlockEndState end = new BlockEndState();
		atn.addState(end);
		p.addTransition(new AtomTransition(q, 1));
		q.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(cycle));
		cycle.addTransition(new EpsilonTransition(p));
		BasicState unnumbered = new BasicState();
		cycle.addTransition(new EpsilonTransition(unnumbered));
		TailEpsilonRemover remover = new TailEpsilonRemover(atn);
		Method visitPooled = TailEpsilonRemover.class.getDeclaredMethod("visitPooled", ATNState.class);
		visitPooled.setAccessible(true);
		visitPooled.invoke(remover, p);
		assertSame(end, p.transition(0).target);
		assertNull(atn.states.get(71));
		visitPooled.invoke(remover, p);
		Field stampF = TailEpsilonRemover.class.getDeclaredField("currentStamp");
		stampF.setAccessible(true);
		stampF.setInt(remover, -1);
		visitPooled.invoke(remover, p);
		assertEquals(1, stampF.getInt(remover));
		TailEpsilonRemover fresh = new TailEpsilonRemover(atn);
		stampF.setInt(fresh, -1);
		visitPooled.invoke(fresh, unnumbered);
		assertEquals(1, stampF.getInt(fresh));
		final List<Integer> visited = new ArrayList<Integer>();
		new ATNVisitor() {
			@Override public void visitState(ATNState s) { visited.add(s.stateNumber); }
		}
		.visit(p);
		assertTrue(visited.contains(p.stateNumber));
		assertEquals(visited.size(), new HashSet<Integer>(visited).size());

		// 3. DOTGenerator & PredicatePurityAnalyzer concurrency + DOTGenerator.stlib override + interpreter DFA DOT
		final Grammar dotG = new Grammar("grammar DotTest; s : (a | b)+ ; a : 'x' { int v = 1; } ; b : {true}? ('y' | 'z') ;");
		final ATNState start = dotG.atn.ruleToStartState[0];
		final String expectedDot = new DOTGenerator(dotG).getDOT(start);
		assertTrue(expectedDot.contains("digraph ATN"));
		final Grammar predG = new Grammar("grammar PredCheck; r : (opt | 'a') {true}? 'b' | 'c' {false}? 'd' | ('e' | 'f') {true}? 'g' ; opt : 'z'? ;", SILENT);
		final int expectedPred = PredicatePurityAnalyzer.check(predG);
		assertTrue(expectedPred >= 2);
		ExecutorService exec = Executors.newFixedThreadPool(6);
		try {
			List<Future<String>> dotFuts = new ArrayList<Future<String>>();
			List<Future<Integer>> predFuts = new ArrayList<Future<Integer>>();
			for (int i = 0; i < 18; i++) {
				dotFuts.add(exec.submit(new Callable<String>() { @Override public String call() { return new DOTGenerator(dotG).getDOT(start); } }));
				predFuts.add(exec.submit(new Callable<Integer>() { @Override public Integer call() { return PredicatePurityAnalyzer.check(predG); } }));
			}
			for (Future<String> f : dotFuts) assertEquals(expectedDot, f.get());
			for (Future<Integer> f : predFuts) assertEquals(Integer.valueOf(expectedPred), f.get());
		}
		finally { exec.shutdownNow(); }
		STGroup origStlib = DOTGenerator.stlib;
		try {
			DOTGenerator.stlib = new STGroupString(
				"atn(startState, rankdir, states, edges) ::= \"CUSTOM:<startState>\"\n" +
				"edge(src, target, label, arrowhead, transitionIndex) ::= \"\"\n" +
				"epsilon-edge(src, target, label, arrowhead, transitionIndex, loopback) ::= \"\"\n" +
				"action-edge(src, target, label, arrowhead, transitionIndex) ::= \"\"\n" +
				"stopstate(name, label) ::= \"\"\nstate(name, label, transitions) ::= \"\"\n");
			assertEquals("CUSTOM:" + start.stateNumber, new DOTGenerator(dotG).getDOT(start));
		}
		finally { DOTGenerator.stlib = origStlib; }

		// Interpreter DFA DOT (parser + lexer)
		Grammar dfaG = new Grammar("grammar DfaG; s : a | b ; a : ID ; b : INT ; ID : [a-z]+ ; INT : [0-9]+ ; WS : [ \\n]+ -> skip ;");
		LexerInterpreter lexI = dfaG.implicitLexer.createLexerInterpreter(CharStreams.fromString("hello 123"));
		ParserInterpreter pi = dfaG.createParserInterpreter(new org.antlr.v4.runtime.CommonTokenStream(lexI));
		assertNotNull(pi.parse(dfaG.getRule("s").index));
		DOTGenerator pdot = new DOTGenerator(dfaG), ldot = new DOTGenerator(dfaG.implicitLexer);
		for (DFA d : pi.getATN().decisionToDFA) if (d != null && d.s0.get() != null) {
			assertNotNull(pdot.getDOT(d, false));
			pdot.getDOT(d, true);
		}
		for (DFA d : lexI.getATN().decisionToDFA) if (d != null && d.s0.get() != null) ldot.getDOT(d, true);

		// 4. LexerATNFactory dead optional tracking vs subclass parity
		LexerGrammar lg = new LexerGrammar("lexer grammar LexTrack; ID : [a-z]+ [0-9]* ('_' [a-z]+)? ;");
		LexerATNFactory direct = new LexerATNFactory(lg);
		direct.createATN();
		Field optF = ParserATNFactory.class.getDeclaredField("preventEpsilonOptionalBlocks");
		optF.setAccessible(true);
		Field clsF = ParserATNFactory.class.getDeclaredField("preventEpsilonClosureBlocks");
		clsF.setAccessible(true);
		assertTrue(((List<?>) optF.get(direct)).isEmpty());
		assertFalse(((List<?>) clsF.get(direct)).isEmpty());
		LexerATNFactory subLex = new LexerATNFactory(lg) { };
		subLex.createATN();
		assertFalse(((List<?>) optF.get(subLex)).isEmpty());
		assertFalse(((List<?>) clsF.get(subLex)).isEmpty());

		// 5. TargetProvider SPI discovery, isolation, override, fallback
		Grammar spiG = new Grammar("grammar SpiTest; s : 'a' ;");
		ErrorQueue spiEq = new ErrorQueue();
		Tool spiTool = ToolTestSupport.newQuietTool(spiEq);
		JavaTargetProvider builtIn = new JavaTargetProvider();
		assertEquals("Java", builtIn.getLanguage());
		CodeGenerator defGen = new CodeGenerator(spiTool, spiG, "Java");
		assertEquals(JavaTarget.class, defGen.getTarget().getClass());
		assertEquals(JavaTarget.class, builtIn.createTarget(defGen).getClass());
		File spiDir = Files.createTempDirectory("antlr4-spi-").toFile();
		ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(null);
			assertEquals(JavaTarget.class, new CodeGenerator(spiTool, spiG, "Java").getTarget().getClass());
			File svc = new File(spiDir, "META-INF/services/org.antlr.v4.codegen.TargetProvider");
			assertTrue(svc.getParentFile().mkdirs());
			ToolTestSupport.writeUtf8(svc.getParentFile(), svc.getName(),
				"org.antlr.v4.codegen.NonExistentBrokenProvider\n" + BrokenGetLanguageProvider.class.getName() + "\n" +
				CustomSpiProvider.class.getName() + "\n" + JavaOverrideProvider.class.getName() + "\n" +
				ThrowingProvider.class.getName() + "\n" + NullTargetProvider.class.getName() + "\n" + NullLangProvider.class.getName() + "\n");
			try (URLClassLoader customCl = new URLClassLoader(new URL[] { spiDir.toURI().toURL() }, prevTccl)) {
				Thread.currentThread().setContextClassLoader(customCl);
				assertEquals(CustomSpiTarget.class, new CodeGenerator(spiTool, spiG, "CustomSpiLang").getTarget().getClass());
				assertEquals(CustomSpiTarget.class, new CodeGenerator(spiTool, spiG, "Java").getTarget().getClass());
				assertNull(new CodeGenerator(spiTool, spiG, "ThrowingLang").getTarget());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, spiEq.errors.get(spiEq.errors.size() - 1).getErrorType());
				int c1 = spiEq.errors.size();
				assertNull(new CodeGenerator(spiTool, spiG, "NoSuchTargetDup").getTarget());
				assertEquals(c1, spiEq.errors.size()); // ERROR_ONE_OFF
				ErrorQueue nullEq = new ErrorQueue();
				assertNull(new CodeGenerator(ToolTestSupport.newQuietTool(nullEq), spiG, "NullTargetLang").getTarget());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, nullEq.errors.get(0).getErrorType());
				ErrorQueue unkEq = new ErrorQueue();
				assertNull(new CodeGenerator(ToolTestSupport.newQuietTool(unkEq), spiG, "NoSuchTargetXYZ").getTarget());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, unkEq.errors.get(0).getErrorType());
			}
			try (URLClassLoader emptyCl = new URLClassLoader(new URL[0], null)) {
				Thread.currentThread().setContextClassLoader(emptyCl);
				assertEquals(JavaTarget.class, new CodeGenerator(spiTool, spiG, "Java").getTarget().getClass());
			}
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevTccl);
			deleteRecursively(spiDir);
		}

		// 6. Deferred choice sync soundness + JavaOutputModelOptimizer.allAltsImmediatelyConsumeTerminal + Utils/Choice/UseDef
		mkdir(tmpdir);
		File syncF = ToolTestSupport.writeUtf8(new File(tmpdir), "SyncSound.g4",
			"grammar SyncSound; nullableBlock : ('a' 'x' | 'b'?) 'c' ; strictBlock : ('a' 'x' | 'b' 'y') 'c' ; emptyAltBlock : ('a' 'x' | ) 'c' ;");
		Tool st = ToolTestSupport.newQuietTool(null, "-o", tmpdir, syncF.getAbsolutePath());
		st.processGrammarsOnCommandLine();
		assertEquals(0, st.getNumErrors());
		String syncGen = new String(Files.readAllBytes(new File(tmpdir, "SyncSoundParser.java").toPath()), StandardCharsets.UTF_8);
		int ns = syncGen.indexOf("nullableBlock()"), ss = syncGen.indexOf("strictBlock()"), es = syncGen.indexOf("emptyAltBlock()");
		assertTrue(ns > 0 && ss > ns && es > ss);
		assertFalse(syncGen.substring(ns, ss).contains("_syncChoiceMiss"));
		assertTrue(syncGen.substring(ss, es).contains("_syncChoiceMiss"));
		assertFalse(syncGen.substring(es).contains("_syncChoiceMiss"));

		Method allTerm = Class.forName("org.antlr.v4.codegen.JavaOutputModelOptimizer").getDeclaredMethod("allAltsImmediatelyConsumeTerminal", BlockStartState.class);
		allTerm.setAccessible(true);
		BlockEndState be = new BlockEndState();
		assertFalse((Boolean) allTerm.invoke(null, new BasicBlockStartState()));
		BasicBlockStartState directA = new BasicBlockStartState();
		directA.endState = be;
		directA.addTransition(new AtomTransition(be, 1));
		assertTrue((Boolean) allTerm.invoke(null, directA));
		BasicBlockStartState actB = new BasicBlockStartState();
		actB.endState = be;
		actB.addTransition(new ActionTransition(be, 0));
		assertFalse((Boolean) allTerm.invoke(null, actB));
		BasicBlockStartState deadB = new BasicBlockStartState();
		deadB.endState = be;
		deadB.addTransition(new EpsilonTransition(new BasicState()));
		assertFalse((Boolean) allTerm.invoke(null, deadB));
		BasicBlockStartState stopB = new BasicBlockStartState();
		stopB.endState = be;
		stopB.addTransition(new EpsilonTransition(new RuleStopState()));
		assertFalse((Boolean) allTerm.invoke(null, stopB));

		Map<String, List<String>> lm = new HashMap<String, List<String>>();
		List<String> l1 = Utils.getOrCreateList(lm, "a");
		l1.add("x");
		assertSame(l1, Utils.getOrCreateList(lm, "a"));
		Map<String, Set<String>> sm = new HashMap<String, Set<String>>();
		Set<String> s1 = Utils.getOrCreateSet(sm, "b");
		s1.add("y");
		assertSame(s1, Utils.getOrCreateSet(sm, "b"));
		assertEquals(Boolean.TRUE, Choice.TO_ADD_PREAMBLEOP.get());
		LexerGrammar depLg = new LexerGrammar("lexer grammar LexDeps; A : B ; fragment B : 'b' ;");
		assertTrue(UseDefAnalyzer.getRuleDependencies(depLg).get(depLg.getRule("A")).contains(depLg.getRule("B")));
	}

	@Test
	public void testTargetsOutputModelWalkerAndCodeGenPipeline() throws Exception {
		mkdir(tmpdir);
		// 1. HdrTarget (parser + lexer), CovTarget, PlainTarget, and BuildDependencyGenerator
		ErrorQueue hdrEq = new ErrorQueue();
		Grammar hdrP = new Grammar("T.g4",
			"grammar T; options { language=Hdr; }\na : x=(A | B) | y+=C | (A | B)? (C | D)* (E | F)+ ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; WS : [ \\t\\r\\n]+ -> skip ;\n", hdrEq);
		nameFromAst(hdrP);
		hdrP.tool.gen_visitor = true;
		forceOutput(hdrP.tool, tmpdir);
		new CodeGenPipeline(hdrP).process();
		assertTrue(HdrTarget.missingTemplates.toString(), HdrTarget.missingTemplates.isEmpty());
		assertFalse(hdrEq.toString(), has(hdrEq, ErrorType.CODE_GEN_TEMPLATES_INCOMPLETE));
		assertTrue(read(new File(tmpdir, "TParser.java")).contains("class TParser"));
		assertTrue(new File(tmpdir, "TListener.java").isFile() && new File(tmpdir, "TBaseListener.java").isFile()
			&& new File(tmpdir, "TVisitor.java").isFile() && new File(tmpdir, "TBaseVisitor.java").isFile() && new File(tmpdir, "T.tokens").isFile());
		LexerGrammar hdrL = new LexerGrammar("L.g4", "lexer grammar L; options { language=Hdr; } A : 'a' ;", hdrEq);
		nameFromAst(hdrL);
		forceOutput(hdrL.tool, tmpdir);
		new CodeGenPipeline(hdrL).process();
		assertTrue(read(new File(tmpdir, "L.java")).contains("class L"));

		Grammar covP = new Grammar(new File(tmpdir, "CovT.g4").getAbsolutePath(), "grammar CovT; options { language=Cov; } bad : 'x' ;", SILENT);
		nameFromAst(covP);
		covP.tool.gen_listener = true;
		covP.tool.gen_visitor = true;
		CodeGenerator covGen = new CodeGenerator(covP);
		assertTrue(covGen.getTarget().needsHeader());
		assertNotNull(covGen.getHeaderFileName());
		BuildDependencyGenerator covDeps = new BuildDependencyGenerator(covP.tool, covP);
		assertTrue(covDeps.getGeneratedFileList().size() > 2);
		covP.fileName = "dir with spaces/CovT.g4";
		assertTrue(covDeps.getOutputFile("CovT.cov").getPath().contains("CovT.cov"));
		covP.fileName = new File(tmpdir, "CovT.g4").getAbsolutePath();
		covP.tool.outputDirectory = tmpdir;
		try {
			new CodeGenPipeline(covP).process();
			fail("Expected NullPointerException for incomplete CovTarget parser templates");
		}
		catch (NullPointerException expected) {
			// CovTarget intentionally omits parser templates
		}
		LexerGrammar covL = new LexerGrammar(new File(tmpdir, "CovL.g4").getAbsolutePath(), "lexer grammar CovL; options { language=Cov; } A : 'a' ;", SILENT);
		nameFromAst(covL);
		covL.tool.outputDirectory = tmpdir;
		new CodeGenPipeline(covL).process();
		Grammar plainP = new Grammar(new File(tmpdir, "PlainP.g4").getAbsolutePath(), "parser grammar PlainP; options { language=Plain; } a : 'a' ;", SILENT);
		nameFromAst(plainP);
		assertNull(new CodeGenerator(plainP).getHeaderFileName());

		// 2. Missing language target refuses all 29 CodeGenerator write/name methods
		Grammar gMiss = new Grammar("grammar M; options { language=NoSuchLang; } a : 'x' ;", SILENT);
		forceOutput(gMiss.tool, tmpdir);
		new CodeGenPipeline(gMiss).process();
		final CodeGenerator badGen = new CodeGenerator(gMiss.tool, gMiss, "NoSuchLang");
		assertNull(badGen.getTarget());
		assertNull(badGen.getTemplates());
		Runnable[] ops = {
			new Runnable() { @Override public void run() { badGen.generateLexer(); } },
			new Runnable() { @Override public void run() { badGen.generateLexer(true); } },
			new Runnable() { @Override public void run() { badGen.generateParser(); } },
			new Runnable() { @Override public void run() { badGen.generateParser(true); } },
			new Runnable() { @Override public void run() { badGen.generateListener(); } },
			new Runnable() { @Override public void run() { badGen.generateListener(true); } },
			new Runnable() { @Override public void run() { badGen.generateBaseListener(); } },
			new Runnable() { @Override public void run() { badGen.generateBaseListener(true); } },
			new Runnable() { @Override public void run() { badGen.generateVisitor(); } },
			new Runnable() { @Override public void run() { badGen.generateVisitor(true); } },
			new Runnable() { @Override public void run() { badGen.generateBaseVisitor(); } },
			new Runnable() { @Override public void run() { badGen.generateBaseVisitor(true); } },
			new Runnable() { @Override public void run() { badGen.writeRecognizer(null, false); } },
			new Runnable() { @Override public void run() { badGen.writeListener(null, false); } },
			new Runnable() { @Override public void run() { badGen.writeBaseListener(null, false); } },
			new Runnable() { @Override public void run() { badGen.writeVisitor(null, false); } },
			new Runnable() { @Override public void run() { badGen.writeBaseVisitor(null, false); } },
			new Runnable() { @Override public void run() { badGen.writeVocabFile(); } },
			new Runnable() { @Override public void run() { badGen.getRecognizerFileName(); } },
			new Runnable() { @Override public void run() { badGen.getRecognizerFileName(true); } },
			new Runnable() { @Override public void run() { badGen.getListenerFileName(); } },
			new Runnable() { @Override public void run() { badGen.getListenerFileName(true); } },
			new Runnable() { @Override public void run() { badGen.getVisitorFileName(); } },
			new Runnable() { @Override public void run() { badGen.getVisitorFileName(true); } },
			new Runnable() { @Override public void run() { badGen.getBaseListenerFileName(); } },
			new Runnable() { @Override public void run() { badGen.getBaseListenerFileName(true); } },
			new Runnable() { @Override public void run() { badGen.getBaseVisitorFileName(); } },
			new Runnable() { @Override public void run() { badGen.getBaseVisitorFileName(true); } },
			new Runnable() { @Override public void run() { badGen.getHeaderFileName(); } },
		};
		for (Runnable op : ops) {
			try {
				op.run();
				fail();
			}
			catch (UnsupportedOperationException expected) { assertNotNull(expected.getMessage()); }
		}

		// 3. OutputModelWalker incomplete/nested/shadowed/header/dbg paths
		ErrorQueue omEq = new ErrorQueue();
		Tool omTool = ToolTestSupport.newQuietTool(omEq);
		STGroup stg = new STGroupString(
			"ProbeModel(omo, child, kids, arr, map, bad) ::= \"ok\"\n" +
			"Nested(omo) ::= \"n\"\nNoArgsModel() ::= \"plain\"\nDupField(omo, child) ::= \"ok\"\n");
		OutputModelWalker walker = new OutputModelWalker(omTool, stg);
		ProbeModel pm = new ProbeModel();
		pm.child = new Nested();
		pm.kids = Arrays.<OutputModelObject>asList(new Nested(), null);
		pm.arr = new OutputModelObject[] { new Nested(), null };
		pm.map = new LinkedHashMap<String, OutputModelObject>();
		pm.map.put("k", new Nested());
		pm.bad = "bad";
		assertEquals("ok", walker.walk(pm, false).render());
		assertTrue(has(omEq, ErrorType.INTERNAL_ERROR));
		assertTrue(walker.walk(new NoTemplate(), false).render().contains("invalid"));
		assertTrue(walker.walk(new NoTemplate(), true).render().contains("invalid"));
		assertNotNull(walker.walk(new NoArgsModel(), false));
		DupField dup = new DupField();
		dup.child = new Nested();
		int beforeDup = omEq.errors.size();
		assertEquals("ok", walker.walk(dup, false).render());
		assertEquals("ok", walker.walk(dup, false).render()); // hits ClassValue cache
		assertEquals(beforeDup + 2, omEq.errors.size());

		// 4. Factory decl lookup, CodeGeneratorExtension, variant rules, Target/JavaTarget ThreadLocal STErrorListener, ActionTranslator, UnicodeEscapes
		Grammar gW = new Grammar("grammar W; e : e '*' e | INT ; a : x=. | ys+=. | ; INT : [0-9]+ ;", SILENT);
		nameFromAst(gW);
		CodeGenerator genW = new CodeGenerator(gW);
		ParserFactory pf = new ParserFactory(genW);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		CodeBlock cb = new CodeBlock(pf);
		ctrl.setCurrentBlock(cb);
		assertNull(((DefaultOutputModelFactory) pf).getCurrentDeclForName("x"));
		Decl d = new Decl(pf, "x");
		cb.addLocalDecl(d);
		assertEquals(d, pf.getCurrentDeclForName("x"));
		assertNull(pf.getCurrentDeclForName("missing"));
		assertEquals(-1, pf.getCodeBlockLevel());
		assertEquals(-1, pf.getTreeLevel());
		assertNull(pf.getRoot());
		ctrl.setCurrentOuterMostAlternativeBlock(null);
		assertNull(pf.getCurrentOuterMostAlternativeBlock());
		ctrl.addExtension(new CodeGeneratorExtension(pf));
		assertNull(ctrl.getCurrentRuleFunction());
		assertNull(ctrl.popCurrentRule());
		OutputModelObject pRoot = ctrl.buildParserOutputModel(false);
		assertNotNull(pRoot);
		assertNotNull(ctrl.buildListenerOutputModel(false));
		assertNotNull(ctrl.buildVisitorOutputModel(false));
		OutputModelWalker javaWalker = new OutputModelWalker(gW.tool, genW.getTemplates());
		assertNotNull(javaWalker.walk(pRoot, false));
		assertTrue(javaWalker.walk(pRoot, true).render().contains("invalid"));
		assertTrue(javaWalker.walk(new dbg(), false).render().contains("invalid"));
		Rule lfR = new Rule(gW, "a" + ATNSimulator.RULE_LF_VARIANT_MARKER + "x", gW.getRule("a").ast, 1);
		Rule nolfR = new Rule(gW, "a" + ATNSimulator.RULE_NOLF_VARIANT_MARKER + "x", gW.getRule("a").ast, 1);
		assertNotNull(pf.rule(lfR));
		assertNotNull(pf.rule(nolfR));
		assertNotNull(lfR.getBaseContext());
		assertNotNull(new ActionTranslator(pf, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"))));

		LexerGrammar actLex = new LexerGrammar("lexer grammar Acts; A : 'a' {int x;} ; B : 'b' {true}? ; C : 'c' ;");
		nameFromAst(actLex);
		ParserFactory lf = new ParserFactory(new CodeGenerator(actLex));
		OutputModelController lctrl = new OutputModelController(lf);
		lf.setController(lctrl);
		lctrl.addExtension(new CodeGeneratorExtension(lf));
		assertNotNull(lctrl.buildLexerOutputModel(false));

		Target target = genW.getTarget();
		GrammarAST tokAst = new GrammarAST(new CommonToken(ANTLRParser.ID, "a"));
		tokAst.token.setTokenIndex(7);
		assertEquals("loop7", target.getLoopLabel(tokAst));
		assertEquals("cnt7", target.getLoopCounter(tokAst));
		assertEquals((1 << 16) / 3, target.getSerializedATNSegmentLimit());
		assertEquals(Integer.MAX_VALUE, new LimitTarget(genW).getSerializedATNSegmentLimit());
		assertEquals("_wild", target.getElementName("."));
		assertEquals("Nope", target.getElementName("Nope"));
		assertEquals("RuleContext", new CodeGenerator(actLex).getTarget().getRuleFunctionContextStructName(actLex.getRule("A")));
		Field cacheF = JavaTarget.class.getDeclaredField("targetTemplates");
		cacheF.setAccessible(true);
		((ThreadLocal<?>) cacheF.get(null)).remove();
		ErrorQueue stWarn = new ErrorQueue();
		gW.tool.removeListeners();
		gW.tool.addListener(stWarn);
		org.stringtemplate.v4.STErrorListener stL = new CodeGenerator(gW).getTarget().getTemplates().getListener();
		STMessage stMsg = new STMessage(org.stringtemplate.v4.misc.ErrorType.SYNTAX_ERROR, null, new IllegalStateException("st"));
		stL.compileTimeError(stMsg);
		stL.runTimeError(stMsg);
		stL.IOError(stMsg);
		stL.internalError(stMsg);
		assertEquals(4, stWarn.warnings.size());
		StringBuilder uesc = new StringBuilder();
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x0A, uesc);
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x41, uesc);
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x10000, uesc);
		assertTrue(uesc.length() > 0 && UnicodeEscapes.lowSurrogate(0x10000) == (char) 0xDC00);
	}

	private static void nameFromAst(Grammar g) {
		if (g.name == null && g.ast != null && g.ast.getChildCount() > 0) g.name = g.ast.getChild(0).getText();
	}

	private static void forceOutput(Tool tool, String dir) throws Exception {
		tool.outputDirectory = dir;
		Field flag = Tool.class.getDeclaredField("haveOutputDir");
		flag.setAccessible(true);
		flag.setBoolean(tool, true);
	}

	private static boolean has(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage m : eq.all) if (m.getErrorType() == type) return true;
		for (ANTLRMessage m : eq.errors) if (m.getErrorType() == type) return true;
		return false;
	}

	private static String read(File f) throws Exception {
		assertTrue(f.getPath() + " missing", f.isFile());
		return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) return;
		File[] kids = f.listFiles();
		if (kids != null) for (File c : kids) deleteRecursively(c);
		f.delete();
	}

	public static class CustomSpiTarget extends JavaTarget { public CustomSpiTarget(CodeGenerator gen) { super(gen); } }
	public static class CustomSpiProvider implements TargetProvider {
		@Override public String getLanguage() { return "CustomSpiLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return new CustomSpiTarget(gen); }
	}
	public static class JavaOverrideProvider implements TargetProvider {
		@Override public String getLanguage() { return "Java"; }
		@Override public Target createTarget(CodeGenerator gen) { return new CustomSpiTarget(gen); }
	}
	public static class ThrowingProvider implements TargetProvider {
		@Override public String getLanguage() { return "ThrowingLang"; }
		@Override public Target createTarget(CodeGenerator gen) { throw new IllegalStateException("boom"); }
	}
	public static class NullTargetProvider implements TargetProvider {
		@Override public String getLanguage() { return "NullTargetLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return null; }
	}
	public static class NullLangProvider implements TargetProvider {
		@Override public String getLanguage() { return null; }
		@Override public Target createTarget(CodeGenerator gen) { return new CustomSpiTarget(gen); }
	}
	public static class BrokenGetLanguageProvider implements TargetProvider {
		@Override public String getLanguage() { throw new IllegalStateException("broken"); }
		@Override public Target createTarget(CodeGenerator gen) { return new CustomSpiTarget(gen); }
	}
	public static final class LimitTarget extends Target {
		public LimitTarget(CodeGenerator gen) { super(gen, "Limit"); }
		@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { sb.append(cp); }
		@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String lit, boolean q) { return lit; }
		@Override public String encodeIntAsCharEscape(int v) { return Integer.toString(v); }
		@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
	}
	public static class ProbeModel extends OutputModelObject {
		@ModelElement public OutputModelObject child;
		@ModelElement public List<OutputModelObject> kids;
		@ModelElement public OutputModelObject[] arr;
		@ModelElement public Map<String, OutputModelObject> map;
		@ModelElement public String bad;
	}
	public static class Nested extends OutputModelObject { }
	public static class NoTemplate extends OutputModelObject { }
	public static class NoArgsModel extends OutputModelObject { }
	public static class DupParent extends OutputModelObject { @ModelElement public OutputModelObject child; }
	public static class DupField extends DupParent { @ModelElement public OutputModelObject child; }
}
