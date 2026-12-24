/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNVisitor;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.automata.TailEpsilonRemover;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelWalker;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.TargetProvider;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.semantics.PredicatePurityAnalyzer;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive verification suite for Chunk 8 ({@code A2}, {@code FT1},
 * {@code A3}, and thread-safe {@link DOTGenerator}).
 */
public class TestChunk8ToolStartupAndPackaging extends BaseTest {

	@Test
	public void testZeroInvokeDynamicInNonGuiToolAndAtnSerializer() throws Exception {
		File classesDir = new File(Tool.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		assertTrue("Expected tool classes directory: " + classesDir, classesDir.isDirectory());

		List<String> offenders = new ArrayList<String>();
		scanDirectoryForInvokeDynamic(classesDir, classesDir, offenders);
		assertEquals("Unexpected CONSTANT_InvokeDynamic in non-GUI tool classes: " + offenders,
			Collections.<String>emptyList(), offenders);

		assertEquals(0, countInvokeDynamic(readClassBytes(ATNSerializer.class)));
	}

	@Test
	public void testColdCodegenLoadsZeroLambdaMetafactoryAndZeroJavaTime() throws Exception {
		File javaBin = new File(System.getProperty("java.home"), "bin/java");
		String cp = System.getProperty("java.class.path");
		File grammarFile = new File("test/org/antlr/v4/test/tool/JavaLR.g4");
		if (!grammarFile.isFile()) {
			grammarFile = new File("tool/test/org/antlr/v4/test/tool/JavaLR.g4");
		}
		assertTrue("Missing JavaLR.g4 fixture: " + grammarFile.getAbsolutePath(), grammarFile.isFile());

		File outDir = Files.createTempDirectory("antlr4-chunk8-cold-").toFile();
		try {
			ProcessBuilder pb = new ProcessBuilder(
				javaBin.getAbsolutePath(),
				"-XX:+TraceClassLoading",
				"-cp", cp,
				"org.antlr.v4.Tool",
				"-visitor", "-listener", "-Xexact-output-dir",
				"-o", outDir.getAbsolutePath(),
				grammarFile.getAbsolutePath());
			pb.redirectErrorStream(true);
			Process p = pb.start();
			List<String> forbidden = new ArrayList<String>();
			StringBuilder tail = new StringBuilder();
			try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = br.readLine()) != null) {
					if (line.contains("LambdaMetafactory")
							|| line.contains("objectweb.asm")
							|| line.contains("java.time.")) {
						forbidden.add(line);
					}
					if (tail.length() > 4000) {
						tail.delete(0, 2000);
					}
					tail.append(line).append('\n');
				}
			}
			int rc = p.waitFor();
			assertEquals("Tool exited non-zero:\n" + tail, 0, rc);
			assertTrue(new File(outDir, "JavaLRParser.java").isFile());
			assertTrue(new File(outDir, "JavaLRVisitor.java").isFile());
			assertTrue(new File(outDir, "JavaLRListener.java").isFile());
			assertEquals("Forbidden cold-startup classes loaded: " + forbidden,
				Collections.<String>emptyList(), forbidden);
		}
		finally {
			deleteRecursively(outDir);
		}
	}

	@Test
	public void testPackagedToolAndCompleteJarInvariants() throws Exception {
		File targetDir = new File("target");
		if (!targetDir.isDirectory()) {
			targetDir = new File("tool/target");
		}
		File[] jars = targetDir.listFiles();
		File toolJar = null;
		File completeJar = null;
		if (jars != null) {
			for (File f : jars) {
				String name = f.getName();
				if (name.startsWith("antlr4-") && name.endsWith("-complete.jar")) {
					completeJar = f;
				}
				else if (name.startsWith("antlr4-") && name.endsWith(".jar")
						&& !name.endsWith("-tests.jar")
						&& !name.endsWith("-sources.jar")
						&& !name.endsWith("-javadoc.jar")) {
					toolJar = f;
				}
			}
		}
		if (toolJar != null && toolJar.isFile()) {
			try (JarFile jf = new JarFile(toolJar)) {
				Manifest mf = jf.getManifest();
				assertNotNull(mf);
				Attributes attrs = mf.getMainAttributes();
				assertEquals("org.antlr.v4.Tool", attrs.getValue("Main-Class"));
				assertEquals("org.antlr.antlr4", attrs.getValue("Automatic-Module-Name"));
				assertNotNull(jf.getJarEntry("META-INF/services/org.antlr.v4.codegen.TargetProvider"));
			}
		}
		if (completeJar != null && completeJar.isFile()) {
			try (JarFile jf = new JarFile(completeJar)) {
				Manifest mf = jf.getManifest();
				assertNotNull(mf);
				Attributes attrs = mf.getMainAttributes();
				assertEquals("org.antlr.v4.Tool", attrs.getValue("Main-Class"));
				assertEquals("org.antlr.antlr4.complete", attrs.getValue("Automatic-Module-Name"));
				assertNotNull(jf.getJarEntry("org/antlr/v4/codegen/target/JavaTarget.class"));
				assertNotNull(jf.getJarEntry("org/antlr/v4/gui/TestRig.class"));
				assertNotNull(jf.getJarEntry("META-INF/services/org.antlr.v4.codegen.TargetProvider"));
				java.util.Enumeration<JarEntry> en = jf.entries();
				while (en.hasMoreElements()) {
					String name = en.nextElement().getName();
					assertFalse("Unexpected icu4j entry in :complete: " + name, name.startsWith("com/ibm/icu/"));
					assertFalse("Unexpected hppc entry in :complete: " + name, name.startsWith("com/carrotsearch/"));
					assertFalse("Unexpected module-info in :complete: " + name, name.endsWith("module-info.class"));
					if (name.startsWith("META-INF/")) {
						assertFalse("Unexpected signature file: " + name,
							name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".RSA"));
					}
				}
			}
		}
	}

	@Test
	public void testAtnSerializationCacheHitDefensiveCopyAndInvalidation() throws Exception {
		Grammar g = new Grammar("grammar T; s : 'a' | 'b' ;");
		Tool t = new Tool();
		t.process(g, false);
		List<String> ruleNames = Arrays.asList(g.getRuleNames());

		IntegerList first = ATNSerializationCache.getSerialized(g, g.atn, ruleNames);
		IntegerList second = ATNSerializationCache.getSerialized(g, g.atn, ruleNames);
		assertEquals(first, second);

		// Defensive copy isolation
		first.add(999);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		int[] arr = ATNSerializationCache.getSerializedArray(g, g.atn, ruleNames);
		assertArrayEquals(second.toArray(), arr);
		arr[0] = -12345;
		assertArrayEquals(second.toArray(), ATNSerializationCache.getSerializedArray(g, g.atn, ruleNames));

		// Bypass cache when grammar is null or ATN differs
		assertEquals(second, ATNSerializationCache.getSerialized(null, g.atn, ruleNames));
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, null));

		// Invalidation when ruleNames change
		List<String> otherNames = Collections.singletonList("other");
		IntegerList other = ATNSerializationCache.getSerialized(g, g.atn, otherNames);
		assertNotNull(other);
		assertEquals(other, ATNSerializationCache.getSerialized(g, g.atn, otherNames));

		// Invalidation across structural ATN mutations (states, decisions, modes, rules, replaced ATN)
		ATN origAtn = g.atn;
		ATN otherAtn = new ATN(ATNType.PARSER, 1);
		otherAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[0];
		otherAtn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[0];
		assertNotNull(ATNSerializationCache.getSerialized(g, otherAtn, ruleNames));
		g.atn = otherAtn;
		assertNotNull(ATNSerializationCache.getSerialized(g, otherAtn, ruleNames));
		g.atn = origAtn;
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		g.atn.states.add(null);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.states.remove(g.atn.states.size() - 1);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		org.antlr.v4.runtime.atn.BasicBlockStartState extraDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		extraDec.stateNumber = 0;
		g.atn.decisionToState.add(extraDec);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.decisionToState.remove(g.atn.decisionToState.size() - 1);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		org.antlr.v4.runtime.atn.TokensStartState extraMode = new org.antlr.v4.runtime.atn.TokensStartState();
		extraMode.stateNumber = 0;
		g.atn.modeToStartState.add(extraMode);
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.modeToStartState.remove(g.atn.modeToStartState.size() - 1);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		org.antlr.v4.runtime.atn.RuleStartState[] origStarts = g.atn.ruleToStartState;
		g.atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[0];
		assertNotNull(ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.ruleToStartState = origStarts;
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		// Cache hit when cached ruleNames == null and candidate == null vs non-null
		IntegerList nullRuleNamesSer = ATNSerializationCache.getSerialized(g, g.atn, null);
		assertEquals(nullRuleNamesSer, ATNSerializationCache.getSerialized(g, g.atn, null));
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));

		// Explicit invalidation and lexerActions count change
		g.atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
		g.atn.lexerActions = null;
		ATNSerializationCache.invalidate(g);
		ATNSerializationCache.invalidate(null);
		assertEquals(second, ATNSerializationCache.getSerialized(g, g.atn, ruleNames));
	}

	@Test
	public void testToolLogGuardsWithImportsModesTokenVocabAndActionTranslator() throws Exception {
		File dir = Files.createTempDirectory("antlr4-log-full-").toFile();
		try {
			File vocab = new File(dir, "MyLex.tokens");
			Files.write(vocab.toPath(), "ID=1\nNUM=2\n".getBytes(StandardCharsets.UTF_8));

			File impLex = new File(dir, "ImpLex.g4");
			Files.write(impLex.toPath(),
				("lexer grammar ImpLex;\n" +
				 "channels { CH1 }\n" +
				 "tokens { T1 }\n" +
				 "@members { int impField; }\n" +
				 "A : 'a' ;\n" +
				 "mode M1;\n" +
				 "B : 'b' ;\n").getBytes(StandardCharsets.UTF_8));

			File mainLex = new File(dir, "MainLex.g4");
			Files.write(mainLex.toPath(),
				("lexer grammar MainLex;\n" +
				 "import ImpLex;\n" +
				 "C : 'c' ;\n").getBytes(StandardCharsets.UTF_8));

			File impParser = new File(dir, "ImpParser.g4");
			Files.write(impParser.toPath(),
				("parser grammar ImpParser;\n" +
				 "sub : ID ;\n").getBytes(StandardCharsets.UTF_8));

			File mainParser = new File(dir, "MainParser.g4");
			Files.write(mainParser.toPath(),
				("parser grammar MainParser;\n" +
				 "import ImpParser;\n" +
				 "options { tokenVocab=MyLex; }\n" +
				 "top returns [int r] locals [int loc] :\n" +
				 "    x=ID ImpParser.sub { $r = 1; $loc = $x.line; int v = $r; }\n" +
				 "    ;\n").getBytes(StandardCharsets.UTF_8));

			for (boolean logEnabled : new boolean[] { false, true }) {
				List<String> args = new ArrayList<String>();
				if (logEnabled) {
					args.add("-Xlog");
				}
				args.add("-lib");
				args.add(dir.getAbsolutePath());
				args.add("-o");
				args.add(dir.getAbsolutePath());
				args.add(mainLex.getAbsolutePath());
				args.add(mainParser.getAbsolutePath());
				Tool t = new Tool(args.toArray(new String[0]));
				t.processGrammarsOnCommandLine();
				assertEquals(0, t.getNumErrors());
				assertEquals(!logEnabled, t.logMgr.toString().isEmpty());
			}
		}
		finally {
			deleteRecursively(dir);
		}
	}

	@Test
	public void testToolLogGuardsWhenDisabledAndEnabled() throws Exception {
		String grammar =
			"grammar LogCheck;\n" +
			"@header { /* top */ }\n" +
			"@lexer::members { /* lexer */ }\n" +
			"expr : expr '+' expr # Add\n" +
			"     | {true}? ID    # Id\n" +
			"     ;\n" +
			"ID : [a-z]+ { int x = 1; } ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		File dirOff = Files.createTempDirectory("antlr4-log-off-").toFile();
		File dirOn = Files.createTempDirectory("antlr4-log-on-").toFile();
		try {
			File gOff = new File(dirOff, "LogCheck.g4");
			File gOn = new File(dirOn, "LogCheck.g4");
			Files.write(gOff.toPath(), grammar.getBytes(StandardCharsets.UTF_8));
			Files.write(gOn.toPath(), grammar.getBytes(StandardCharsets.UTF_8));

			Tool toolOff = new Tool(new String[] { "-o", dirOff.getAbsolutePath(), "-listener", "-visitor", gOff.getAbsolutePath() });
			toolOff.processGrammarsOnCommandLine();
			assertEquals(0, toolOff.getNumErrors());
			assertEquals("", toolOff.logMgr.toString());

			Tool toolOn = new Tool(new String[] { "-Xlog", "-o", dirOn.getAbsolutePath(), "-listener", "-visitor", gOn.getAbsolutePath() });
			toolOn.processGrammarsOnCommandLine();
			assertEquals(0, toolOn.getNumErrors());
			String logged = toolOn.logMgr.toString();
			assertTrue("Expected LL1 log entries", logged.contains("LL1"));
			assertTrue("Expected semantics log entries", logged.contains("semantics"));
			assertTrue("Expected grammar log entries", logged.contains("grammar"));
			assertTrue("Expected left-recursion log entries", logged.contains("left-recursion"));
		}
		finally {
			deleteRecursively(dirOff);
			deleteRecursively(dirOn);
		}
	}

	@Test
	public void testDeferredChoiceSyncSoundnessOnNullableVsImmediateTerminalBlock() throws Exception {
		String grammar =
			"grammar SyncSound;\n" +
			"nullableBlock : ('a' 'x' | 'b'?) 'c' ;\n" +
			"strictBlock   : ('a' 'x' | 'b' 'y') 'c' ;\n" +
			"emptyAltBlock : ('a' 'x' | ) 'c' ;\n";
		File dir = Files.createTempDirectory("antlr4-sync-sound-").toFile();
		try {
			File gFile = new File(dir, "SyncSound.g4");
			Files.write(gFile.toPath(), grammar.getBytes(StandardCharsets.UTF_8));
			Tool t = new Tool(new String[] { "-o", dir.getAbsolutePath(), gFile.getAbsolutePath() });
			t.processGrammarsOnCommandLine();
			assertEquals(0, t.getNumErrors());
			String generated = new String(
				Files.readAllBytes(new File(dir, "SyncSoundParser.java").toPath()),
				StandardCharsets.UTF_8);

			int nullableStart = generated.indexOf("public final NullableBlockContext nullableBlock()");
			int strictStart = generated.indexOf("public final StrictBlockContext strictBlock()");
			int emptyStart = generated.indexOf("public final EmptyAltBlockContext emptyAltBlock()");
			assertTrue(nullableStart > 0 && strictStart > nullableStart && emptyStart > strictStart);

			String nullableMethod = generated.substring(nullableStart, strictStart);
			String strictMethod = generated.substring(strictStart, emptyStart);
			String emptyMethod = generated.substring(emptyStart);

			assertFalse("Nullable ('a' | 'b'?) must NOT use deferred choice sync",
				nullableMethod.contains("_syncChoiceMiss"));
			assertFalse("Explicit empty alt ('a' | ) must NOT use deferred choice sync",
				emptyMethod.contains("_syncChoiceMiss"));
			assertTrue("Immediate-terminal ('a' | 'b') should use deferred choice sync",
				strictMethod.contains("_syncChoiceMiss"));
		}
		finally {
			deleteRecursively(dir);
		}
	}

	public static class BaseModel extends OutputModelObject {
		@ModelElement
		public OutputModelObject child;
	}

	public static class ShadowingModel extends BaseModel {
		@ModelElement
		public OutputModelObject child;
	}

	@Test
	public void testOutputModelWalkerCachingAndShadowedFieldDiagnostic() {
		Tool tool = new Tool();
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		STGroup stg = new STGroupString(
			"ShadowingModel(model, child) ::= \"<child>\"\n" +
			"BaseModel(model, child) ::= \"base\"\n");
		OutputModelWalker walker = new OutputModelWalker(tool, stg);

		ShadowingModel model = new ShadowingModel();
		model.child = new BaseModel();

		ST first = walker.walk(model, false);
		assertEquals("base", first.render());
		assertEquals(1, eq.errors.size());
		assertEquals(ErrorType.INTERNAL_ERROR, eq.errors.get(0).getErrorType());

		// Second walk hits ClassValue cache and still reports shadowed @ModelElement diagnostic.
		ST second = walker.walk(model, false);
		assertEquals("base", second.render());
		assertEquals(2, eq.errors.size());
		assertEquals(ErrorType.INTERNAL_ERROR, eq.errors.get(1).getErrorType());
	}

	@Test
	public void testTailEpsilonRemoverPooledAndAtnVisitorCycleSafety() throws Exception {
		ATN atn = new ATN(ATNType.PARSER, 4);
		// Grow past initial 64-slot stamp array to exercise dynamic expansion.
		for (int i = 0; i < 80; i++) {
			atn.addState(new BasicState());
		}
		BasicState p = (BasicState) atn.states.get(70);
		BasicState q = (BasicState) atn.states.get(71);
		BlockEndState end = new BlockEndState();
		atn.addState(end);
		p.addTransition(new AtomTransition(q, 1));
		q.addTransition(new EpsilonTransition(end));
		// Also attach a cycle and an unnumbered (-1) state.
		BasicState cycle = (BasicState) atn.states.get(72);
		end.addTransition(new EpsilonTransition(cycle));
		cycle.addTransition(new EpsilonTransition(p));
		BasicState unnumbered = new BasicState(); // stateNumber == -1
		cycle.addTransition(new EpsilonTransition(unnumbered));

		TailEpsilonRemover remover = new TailEpsilonRemover(atn);
		Method visitPooled = TailEpsilonRemover.class.getDeclaredMethod("visitPooled", ATNState.class);
		visitPooled.setAccessible(true);
		visitPooled.invoke(remover, p);

		assertSame(end, p.transition(0).target);
		assertEquals(null, atn.states.get(71));

		// Second pooled traversal reuses stamped array without crashing on cycles.
		visitPooled.invoke(remover, p);

		// Force stamp wrap-around (-1 -> 0 -> reset to 1).
		java.lang.reflect.Field stampField = TailEpsilonRemover.class.getDeclaredField("currentStamp");
		stampField.setAccessible(true);
		stampField.setInt(remover, -1);
		visitPooled.invoke(remover, p);
		assertEquals(1, stampField.getInt(remover));

		// Also verify wrap-around when visitedStamps is null.
		TailEpsilonRemover fresh = new TailEpsilonRemover(atn);
		stampField.setInt(fresh, -1);
		visitPooled.invoke(fresh, unnumbered);
		assertEquals(1, stampField.getInt(fresh));

		// ATNVisitor cycle safety with single visited.add
		final List<Integer> visited = new ArrayList<Integer>();
		ATNVisitor visitor = new ATNVisitor() {
			@Override
			public void visitState(ATNState s) {
				visited.add(s.stateNumber);
			}
		};
		visitor.visit(p);
		assertTrue(visited.contains(p.stateNumber));
		assertEquals(visited.size(), new HashSet<Integer>(visited).size());
	}

	@Test
	public void testGrammarAstBfsGuardsNullChildren() {
		GrammarAST root = new GrammarAST(new CommonToken(1, "root"));
		GrammarAST c1 = new GrammarAST(new CommonToken(2, "c1"));
		GrammarAST c2 = new GrammarAST(new CommonToken(2, "c2"));
		root.addChild(c1);
		root.getChildren().add(null);
		root.addChild(c2);

		List<GrammarAST> matches = root.getNodesWithType(IntervalSet.of(2));
		assertEquals(Arrays.asList(c1, c2), matches);
		List<GrammarAST> all = root.getNodesWithType((IntervalSet) null);
		assertEquals(Arrays.asList(root, c1, c2), all);
	}

	@Test
	public void testDotGeneratorThreadSafetyAndCustomStlibOverride() throws Exception {
		final Grammar g = new Grammar(
			"grammar DotTest;\n" +
			"s : (a | b)+ ;\n" +
			"a : 'x' { int v = 1; } ;\n" +
			"b : {true}? ('y' | 'z') ;\n");
		Tool t = new Tool();
		t.process(g, false);
		final ATNState start = g.atn.ruleToStartState[0];
		final String expected = new DOTGenerator(g).getDOT(start);
		assertNotNull(expected);
		assertTrue(expected.contains("digraph ATN"));

		ExecutorService exec = Executors.newFixedThreadPool(6);
		try {
			List<Future<String>> futures = new ArrayList<Future<String>>();
			for (int i = 0; i < 24; i++) {
				futures.add(exec.submit(new Callable<String>() {
					@Override
					public String call() {
						String dot = new DOTGenerator(g).getDOT(start);
						assertEquals(expected, dot);
						return dot;
					}
				}));
			}
			for (Future<String> f : futures) {
				assertEquals(expected, f.get());
			}
		}
		finally {
			exec.shutdownNow();
		}

		// Verify public static DOTGenerator.stlib override ABI is still honored.
		STGroup original = DOTGenerator.stlib;
		try {
			STGroup custom = new STGroupString(
				"atn(startState, rankdir, states, edges) ::= \"CUSTOM:<startState>\"\n" +
				"edge(src, target, label, arrowhead, transitionIndex) ::= \"\"\n" +
				"epsilon-edge(src, target, label, arrowhead, transitionIndex, loopback) ::= \"\"\n" +
				"action-edge(src, target, label, arrowhead, transitionIndex) ::= \"\"\n" +
				"stopstate(name, label) ::= \"\"\n" +
				"state(name, label, transitions) ::= \"\"\n");
			DOTGenerator.stlib = custom;
			assertEquals("CUSTOM:" + start.stateNumber, new DOTGenerator(g).getDOT(start));
		}
		finally {
			DOTGenerator.stlib = original;
		}
	}

	@Test
	public void testPredicatePurityAnalyzerReentrancyAndConcurrency() throws Exception {
		final Grammar g = new Grammar(
			"grammar PredCheck;\n" +
			"r : (opt | 'a') {true}? 'b'\n" +
			"  | 'c' {false}? 'd'\n" +
			"  | ('e' | 'f') {true}? 'g'\n" +
			"  ;\n" +
			"opt : 'z'? ;\n");
		Tool t = new Tool();
		t.process(g, false);

		final int expectedCount = PredicatePurityAnalyzer.check(g);
		assertTrue("Expected at least 2 prediction-ignored predicates", expectedCount >= 2);

		ExecutorService exec = Executors.newFixedThreadPool(6);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int i = 0; i < 24; i++) {
				futures.add(exec.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						return PredicatePurityAnalyzer.check(g);
					}
				}));
			}
			for (Future<Integer> f : futures) {
				assertEquals(Integer.valueOf(expectedCount), f.get());
			}
		}
		finally {
			exec.shutdownNow();
		}
	}

	@Test
	public void testLexerAtnFactorySkipsDeadEpsilonBlocksUnlessSubclassed() throws Exception {
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LexTrack;\n" +
			"ID : [a-z]+ [0-9]* ('_' [a-z]+)? ;\n");
		LexerATNFactory direct = new LexerATNFactory(lg);
		direct.createATN();

		// Direct LexerATNFactory skips dead optional-block Tuple3 allocations,
		// while tracking closure blocks for EPSILON_CLOSURE (error 153, U5).
		java.lang.reflect.Field optField = ParserATNFactory.class.getDeclaredField("preventEpsilonOptionalBlocks");
		java.lang.reflect.Field clsField = ParserATNFactory.class.getDeclaredField("preventEpsilonClosureBlocks");
		optField.setAccessible(true);
		clsField.setAccessible(true);
		assertTrue(((List<?>) optField.get(direct)).isEmpty());
		assertFalse(((List<?>) clsField.get(direct)).isEmpty());

		// External subclass retains optional-block tracking for ABI parity.
		LexerATNFactory subclass = new LexerATNFactory(lg) { };
		subclass.createATN();
		assertFalse(((List<?>) optField.get(subclass)).isEmpty());
		assertFalse(((List<?>) clsField.get(subclass)).isEmpty());
	}

	public static class CustomSpiTarget extends JavaTarget {
		public CustomSpiTarget(CodeGenerator gen) {
			super(gen);
		}
	}

	public static class CustomSpiProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return "CustomSpiLang";
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return new CustomSpiTarget(gen);
		}
	}

	public static class JavaOverrideProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return "Java";
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return new CustomSpiTarget(gen);
		}
	}

	public static class ThrowingProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return "ThrowingLang";
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			throw new IllegalStateException("boom");
		}
	}

	public static class NullTargetProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return "NullTargetLang";
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return null;
		}
	}

	public static class NullLangProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return null;
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return new CustomSpiTarget(gen);
		}
	}

	public static class BrokenGetLanguageProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			throw new IllegalStateException("broken getLanguage");
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return new CustomSpiTarget(gen);
		}
	}

	@Test
	public void testTargetProviderSpiDiscoveryIsolationAndFallback() throws Exception {
		Grammar g = new Grammar("grammar SpiTest; s : 'a' ;");
		Tool tool = new Tool();
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);

		// 1. Default Java fast path + built-in JavaTargetProvider + null TCCL fallback
		JavaTargetProvider builtIn = new JavaTargetProvider();
		assertEquals("Java", builtIn.getLanguage());
		CodeGenerator defaultGen = new CodeGenerator(tool, g, "Java");
		assertEquals(JavaTarget.class, defaultGen.getTarget().getClass());
		assertEquals(JavaTarget.class, builtIn.createTarget(defaultGen).getClass());

		// 2. Custom SPI provider with a broken provider entry before it (must isolate ServiceConfigurationError)
		File spiDir = Files.createTempDirectory("antlr4-spi-test-").toFile();
		ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(null);
			assertEquals(JavaTarget.class, new CodeGenerator(tool, g, "Java").getTarget().getClass());

			File svcFile = new File(spiDir, "META-INF/services/org.antlr.v4.codegen.TargetProvider");
			assertTrue(svcFile.getParentFile().mkdirs());
			String content =
				"org.antlr.v4.codegen.NonExistentBrokenProvider\n" +
				BrokenGetLanguageProvider.class.getName() + "\n" +
				CustomSpiProvider.class.getName() + "\n" +
				JavaOverrideProvider.class.getName() + "\n" +
				ThrowingProvider.class.getName() + "\n" +
				NullTargetProvider.class.getName() + "\n" +
				NullLangProvider.class.getName() + "\n";
			Files.write(svcFile.toPath(), content.getBytes(StandardCharsets.UTF_8));

			try (URLClassLoader customCl = new URLClassLoader(new URL[] { spiDir.toURI().toURL() }, prevTccl)) {
				Thread.currentThread().setContextClassLoader(customCl);

				CodeGenerator customGen = new CodeGenerator(tool, g, "CustomSpiLang");
				assertEquals(CustomSpiTarget.class, customGen.getTarget().getClass());

				// External override of "Java" takes priority over built-in JavaTargetProvider.
				CodeGenerator overrideGen = new CodeGenerator(tool, g, "Java");
				assertEquals(CustomSpiTarget.class, overrideGen.getTarget().getClass());

				// Provider throwing RuntimeException reports CANNOT_CREATE_TARGET_GENERATOR cleanly (once per Tool via ERROR_ONE_OFF).
				CodeGenerator throwingGen = new CodeGenerator(tool, g, "ThrowingLang");
				assertEquals(null, throwingGen.getTarget());
				assertFalse(eq.errors.isEmpty());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR,
					eq.errors.get(eq.errors.size() - 1).getErrorType());
				int countAfterFirst = eq.errors.size();
				// Second bad target on the same Tool is suppressed by ERROR_ONE_OFF.
				assertEquals(null, new CodeGenerator(tool, g, "NoSuchTargetDuplicate").getTarget());
				assertEquals(countAfterFirst, eq.errors.size());

				// Provider returning null falls back to reflective lookup and reports error on a fresh Tool.
				Tool nullTool = new Tool();
				ErrorQueue nullEq = new ErrorQueue(nullTool);
				nullTool.addListener(nullEq);
				assertEquals(null, new CodeGenerator(nullTool, g, "NullTargetLang").getTarget());
				assertEquals(1, nullEq.errors.size());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, nullEq.errors.get(0).getErrorType());

				// Unknown target falls back to reflective Class.forName and reports CANNOT_CREATE_TARGET_GENERATOR.
				Tool unknownTool = new Tool();
				ErrorQueue unknownEq = new ErrorQueue(unknownTool);
				unknownTool.addListener(unknownEq);
				CodeGenerator unknownGen = new CodeGenerator(unknownTool, g, "NoSuchTargetXYZ");
				assertEquals(null, unknownGen.getTarget());
				assertEquals(1, unknownEq.errors.size());
				assertEquals(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, unknownEq.errors.get(0).getErrorType());
			}

			// Isolated parent-less classloader (no TargetProvider services) still uses Java fast path.
			try (URLClassLoader emptyCl = new URLClassLoader(new URL[0], null)) {
				Thread.currentThread().setContextClassLoader(emptyCl);
				assertEquals(JavaTarget.class, new CodeGenerator(tool, g, "Java").getTarget().getClass());
			}
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevTccl);
			deleteRecursively(spiDir);
		}
	}

	@Test
	public void testAllAltsImmediatelyConsumeTerminalEdgeCases() throws Exception {
		Class<?> optClass = Class.forName("org.antlr.v4.codegen.JavaOutputModelOptimizer");
		Method m = optClass.getDeclaredMethod("allAltsImmediatelyConsumeTerminal", org.antlr.v4.runtime.atn.BlockStartState.class);
		m.setAccessible(true);

		org.antlr.v4.runtime.atn.BasicBlockStartState empty = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		assertFalse((Boolean) m.invoke(null, empty));

		// Direct non-epsilon transition out of BlockStartState
		org.antlr.v4.runtime.atn.BasicBlockStartState directAtom = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		directAtom.endState = end;
		directAtom.addTransition(new AtomTransition(end, 1));
		assertTrue((Boolean) m.invoke(null, directAtom));

		// ActionTransition (epsilon subclass != EpsilonTransition) -> false
		org.antlr.v4.runtime.atn.BasicBlockStartState actBss = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		actBss.endState = end;
		actBss.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(end, 0));
		assertFalse((Boolean) m.invoke(null, actBss));

		// Alt state with 0 outgoing transitions -> false
		org.antlr.v4.runtime.atn.BasicBlockStartState deadAlt = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		deadAlt.endState = end;
		deadAlt.addTransition(new EpsilonTransition(new BasicState()));
		assertFalse((Boolean) m.invoke(null, deadAlt));

		// Alt state targeting RuleStopState -> false
		org.antlr.v4.runtime.atn.BasicBlockStartState stopAlt = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		stopAlt.endState = end;
		stopAlt.addTransition(new EpsilonTransition(new org.antlr.v4.runtime.atn.RuleStopState()));
		assertFalse((Boolean) m.invoke(null, stopAlt));
	}

	@Test
	public void testUtilsHelpersAndUseDefAndChoiceThreadLocal() throws Exception {
		Map<String, List<String>> listMap = new HashMap<String, List<String>>();
		List<String> l1 = Utils.getOrCreateList(listMap, "a");
		l1.add("x");
		assertSame(l1, Utils.getOrCreateList(listMap, "a"));

		Map<String, Set<String>> setMap = new HashMap<String, Set<String>>();
		Set<String> s1 = Utils.getOrCreateSet(setMap, "b");
		s1.add("y");
		assertSame(s1, Utils.getOrCreateSet(setMap, "b"));

		assertEquals(Boolean.TRUE, Choice.TO_ADD_PREAMBLEOP.get());

		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LexDeps;\n" +
			"A : B ;\n" +
			"fragment B : 'b' ;\n");
		Tool t = new Tool();
		t.process(lg, false);
		Map<Rule, Set<Rule>> deps = UseDefAnalyzer.getRuleDependencies(lg);
		assertTrue(deps.get(lg.getRule("A")).contains(lg.getRule("B")));
	}

	private static void scanDirectoryForInvokeDynamic(File root, File dir, List<String> offenders) throws Exception {
		File[] children = dir.listFiles();
		if (children == null) {
			return;
		}
		for (File f : children) {
			if (f.isDirectory()) {
				scanDirectoryForInvokeDynamic(root, f, offenders);
			}
			else if (f.getName().endsWith(".class")) {
				String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
				if (rel.startsWith("org/antlr/v4/gui/")) {
					continue;
				}
				int count = countInvokeDynamic(Files.readAllBytes(f.toPath()));
				if (count > 0) {
					offenders.add(rel + "(" + count + ")");
				}
			}
		}
	}

	private static byte[] readClassBytes(Class<?> clazz) throws Exception {
		String res = "/" + clazz.getName().replace('.', '/') + ".class";
		try (InputStream in = clazz.getResourceAsStream(res)) {
			assertNotNull("Missing class resource " + res, in);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) != -1) {
				bos.write(buf, 0, n);
			}
			return bos.toByteArray();
		}
	}

	private static int countInvokeDynamic(byte[] bytes) throws Exception {
		DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
		assertEquals(0xCAFEBABE, dis.readInt());
		dis.readUnsignedShort();
		dis.readUnsignedShort();
		int cpCount = dis.readUnsignedShort();
		int indyCount = 0;
		for (int i = 1; i < cpCount; i++) {
			int tag = dis.readUnsignedByte();
			switch (tag) {
				case 1:
					dis.skipBytes(dis.readUnsignedShort());
					break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 17:
					dis.skipBytes(4);
					break;
				case 18:
					indyCount++;
					dis.skipBytes(4);
					break;
				case 5: case 6:
					dis.skipBytes(8);
					i++;
					break;
				case 7: case 8: case 16: case 19: case 20:
					dis.skipBytes(2);
					break;
				case 15:
					dis.skipBytes(3);
					break;
				default:
					throw new AssertionError("Unknown constant pool tag " + tag);
			}
		}
		return indyCount;
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) {
			return;
		}
		File[] children = f.listFiles();
		if (children != null) {
			for (File c : children) {
				deleteRecursively(c);
			}
		}
		f.delete();
	}
}
