/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Final Iteration 5 tail line and branch coverage for {@link NioToolFileSystem},
 * {@link VirtualPathSupport}, {@link BuildDependencyGenerator},
 * {@link ErrorSiteWitnessReplay}, {@link DirectBlockSetTransformer}, and
 * {@link ParameterizedRuleExpander}.
 */
public class TestCovToolCoreNioDepsAndReplayFinal {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testNioToolFileSystemVirtualPathAndBuildDepsFinal() throws Exception {
		// 1. Create a real tiny ZIP file and open a ZIP FileSystem to test cross-FS root rejection (L69-70)
		//    and ReadOnlyFileSystemException catches in openWriter / createDirectories / delete (L312, L349, L400)
		File zipFile = tmp.newFile("sample.zip");
		try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
			zos.putNextEntry(new ZipEntry("sub/G.g4"));
			zos.write("grammar G; s : 'a' ;".getBytes("UTF-8"));
			zos.closeEntry();
		}

		URI zipUri = URI.create("jar:" + zipFile.toURI().toString());
		try (FileSystem zipFs = FileSystems.newFileSystem(zipUri, Collections.<String, Object>emptyMap())) {
			Path zipRoot = zipFs.getPath("/");
			Path hostDir = tmp.newFolder("hostDir").toPath();

			Constructor<NioToolFileSystem> nioCtor = NioToolFileSystem.class.getDeclaredConstructor(
				FileSystem.class, Path.class, Path.class, String.class,
				boolean.class, boolean.class, boolean.class);
			nioCtor.setAccessible(true);

			// sandboxRoot from zipFs with host FileSystem -> IllegalArgumentException (L69-70)
			try {
				nioCtor.newInstance(FileSystems.getDefault(), hostDir, zipRoot, "/", false, false, true);
				fail("expected IllegalArgumentException for mismatched sandboxRoot FileSystem");
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof IllegalArgumentException);
				assertTrue(expected.getCause().getMessage().contains("sandboxRoot"));
			}

			// Valid host chrooted instance rejects deleting symlink (security check), while unjailed FS deletes symlink (L391)
			NioToolFileSystem hostFs = nioCtor.newInstance(
				FileSystems.getDefault(), hostDir, hostDir, "/", false, false, true);
			Path target = hostDir.resolve("real.txt");
			Files.write(target, "hi".getBytes("UTF-8"));
			Path sym = hostDir.resolve("link.txt");
			boolean symlinkCreated = false;
			try {
				Files.createSymbolicLink(sym, target);
				symlinkCreated = true;
			}
			catch (UnsupportedOperationException | java.io.IOException ignored) {
				// Host filesystem or OS policy does not permit symbolic links
			}
			if (symlinkCreated) {
				try {
					hostFs.delete("/link.txt");
					fail("expected AccessDeniedException for chrooted symlink delete");
				}
				catch (AccessDeniedException expected) {
					assertTrue(expected.getMessage().contains("Symbolic link"));
				}
			}
			hostFs.close();

			if (symlinkCreated) {
				NioToolFileSystem unjailed = NioToolFileSystem.of(FileSystems.getDefault(), hostDir);
				unjailed.delete("link.txt");
				assertFalse(Files.exists(sym));
				assertTrue(Files.exists(target));
				unjailed.close();
			}

			// Open read-only zipFS via NioToolFileSystem.openZipArchive
			NioToolFileSystem roFs = NioToolFileSystem.openZipArchive(zipFile.toPath());
			try {
				assertTrue(roFs.isReadOnly());
				assertTrue(roFs.exists("/sub/G.g4"));
				try {
					roFs.openWriter("/sub/out.txt", null);
					fail("expected AccessDeniedException on read-only archive");
				}
				catch (AccessDeniedException expected) {
					assertNotNull(expected.getMessage());
				}
			}
			finally {
				roFs.close();
			}
		}

		// 2. VirtualPathSupport remaining 9 branch edges -> 100% L / 100% B!
		assertFalse(VirtualPathSupport.isAbsolute("C:rel"));
		assertTrue(VirtualPathSupport.isAbsolute("c:\\abs"));
		assertTrue(VirtualPathSupport.isAbsolute("Z:/abs"));
		assertNull(VirtualPathSupport.parent("/"));
		assertNull(VirtualPathSupport.parent(""));
		assertEquals("a", VirtualPathSupport.resolve(null, "a"));
		assertEquals("a", VirtualPathSupport.resolve("", "a"));
		assertEquals("a", VirtualPathSupport.resolve(".", "a"));
		assertEquals("/a/b", VirtualPathSupport.resolve("/a///", "b"));
		assertEquals("/a", VirtualPathSupport.normalize("/", "/a/").canonicalPath);
		assertTrue(VirtualPathSupport.normalize("/", "/a/").trailingSeparator);
		assertFalse(VirtualPathSupport.normalize("/", "/").trailingSeparator);
		for (String badWd : new String[] { "sub", "" }) {
			try {
				VirtualPathSupport.normalizeWorkingDirectory(badWd);
				fail("expected InvalidPathException for non-absolute workingDir: " + badWd);
			}
			catch (java.nio.file.InvalidPathException expected) {
				assertTrue(expected.getMessage().contains("absolute"));
			}
		}
		assertFalse(VirtualPathSupport.hasDrivePrefix("1:abc"));
		assertTrue(VirtualPathSupport.hasDrivePrefix("a:foo"));
		assertEquals("/a/b", VirtualPathSupport.normalize("/", "a\\b").canonicalPath);
		try {
			VirtualPathSupport.normalize("/", "a\u0000b");
			fail("expected IllegalArgumentException for NUL char");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected.getMessage());
		}
		assertEquals("/.a", VirtualPathSupport.normalize("/", "/.a").canonicalPath);
		assertEquals("/", VirtualPathSupport.normalize("/", "/a/..").canonicalPath);

		// 3. BuildDependencyGenerator remaining lines (L197-198, L247-248, L373, L389-392 -> 0 L_miss!)
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq, "-o", "/");
		Grammar g = tool.createGrammar(tool.parse("Bd.g4", new ANTLRStringStream("grammar Bd; s : 'a' ;")));
		g.fileName = "Bd.g4";
		tool.process(g, false);
		BuildDependencyGenerator bdg = new BuildDependencyGenerator(tool, g);
		assertNull(bdg.getDependenciesFileList());
		assertNotNull(bdg.getDependencies());
		assertTrue(bdg.getDependencies().render().contains("Bd.g4"));

		// Virtual FS with space in output dir, "/." dir, absolute fileName, & root-parent escapeVirtualDirSpaces
		Path vRoot = tmp.newFolder("virtDeps").toPath();
		Tool vTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", "/dir with space");
		vTool.setFileSystem(NioToolFileSystem.chrooted(vRoot));
		BuildDependencyGenerator vBdg = new BuildDependencyGenerator(vTool, g);
		assertEquals("/dir\\ with\\ space/Bd.java", vBdg.groomQualifiedFileName("/dir with space", "Bd.java"));
		assertEquals("/plain/Bd.java", vBdg.groomQualifiedFileName("/plain", "Bd.java"));
		assertEquals("/abs/X.java", vBdg.groomQualifiedFileName("/plain", "/abs/X.java"));
		assertEquals("Bd.java", vBdg.groomQualifiedFileName(".", "Bd.java"));
		assertEquals(new File("/dir\\ with\\ space/Bd.java").getPath(), vBdg.getOutputFile("Bd.java").getPath());
		assertEquals(new File("/abs/Bd.java").getPath(), vBdg.getOutputFile("/abs/Bd.java").getPath());

		Tool vDotTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-Xexact-output-dir", "-o", "/.");
		vDotTool.setFileSystem(NioToolFileSystem.chrooted(vRoot));
		BuildDependencyGenerator vDotBdg = new BuildDependencyGenerator(vDotTool, g);
		assertEquals(new File("/Bd.java").getPath(), vDotBdg.getOutputFile("Bd.java").getPath());

		Method escVirtM = BuildDependencyGenerator.class.getDeclaredMethod(
			"escapeVirtualDirSpaces", ToolFileSystem.class, String.class);
		escVirtM.setAccessible(true);
		assertEquals("/Bd.java", escVirtM.invoke(null, vTool.getFileSystem(), "/Bd.java"));
		assertEquals("Bd.java", escVirtM.invoke(null, vTool.getFileSystem(), "Bd.java"));

		List<File> genFiles = bdg.getGeneratedFileList();
		assertFalse(genFiles.isEmpty());
	}

	@Test
	public void testErrorSiteReplayDirectBlockSetAndExpanderTail() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("RepFinal.g4", new ANTLRStringStream(
			"grammar RepFinal;\n" +
			"s : 'a' 'b' #First | 'c' #Second ;\n" +
			"unlabeled : 'x' ;\n" +
			"loop : ('a' | 'b')* ;\n")));
		g.fileName = "RepFinal.g4";
		tool.process(g, false);
		ATN iso = ErrorSiteWitnessReplay.deserializeIsolated(g);
		assertNotNull(iso);

		// 1. ErrorSiteWitnessReplay:
		//    - L132-133: mapStateAltLabels skips 'unlabeled' (empty alt labels)
		//    - L160-161: markRuleAltStates with OOB ruleIndex (-1 and 999)
		//    - L182-183: markRuleAltStates hits foreign ruleIndex / RuleStopState / bss.endState
		//    - L70-71: replay step budget exhaustion (> MAX_WITNESS_REPLAY_STEPS = 10_000)
		String[][] labels = ErrorSiteWitnessReplay.mapStateAltLabels(g, iso);
		assertEquals(iso.states.size(), labels.length);
		int[] altNums = ErrorSiteWitnessReplay.mapStateAltNumbers(g, iso);
		assertEquals(iso.states.size(), altNums.length);

		Method markM = ErrorSiteWitnessReplay.class.getDeclaredMethod(
			"markRuleAltStates", ATN.class, int.class, Map.class, String[][].class, int[].class);
		markM.setAccessible(true);
		markM.invoke(null, iso, -1, null, null, altNums);
		markM.invoke(null, iso, 999, null, null, altNums);

		// Add a foreign-ruleIndex transition on an epsilon-only BlockStartState inside rule 0 so L182-183 executes with 0 stderr
		BasicState foreignSt = new BasicState();
		foreignSt.ruleIndex = 99;
		iso.addState(foreignSt);
		iso.ruleToStartState[0].transition(0).target.addTransition(new EpsilonTransition(foreignSt));
		markM.invoke(null, iso, 0, null, null, new int[iso.states.size()]);

		// Trigger per-replay MAX_WITNESS_REPLAY_STEPS (L70-71) on 'loop' rule with 4,000 'a' tokens (visits > 12,000 states)
		ATN isoClean = ErrorSiteWitnessReplay.deserializeIsolated(g);
		int tokA = g.getTokenType("'a'");
		int[] longWitness = new int[4000];
		java.util.Arrays.fill(longWitness, tokA);
		ErrorSiteEnumerator.ReplayOutcome budgetOut = ErrorSiteWitnessReplay.replayWitness(
			g, isoClean, g.getRule("loop").index, longWitness, -1, null);
		assertNotNull(budgetOut);

		// 2. DirectBlockSetTransformer remaining lines (L49-50, L263-264 -> 0 L_miss!) + branches (L125, L228, L269-271)
		DirectBlockSetTransformer.transform(g, null);
		Method hasOptM = DirectBlockSetTransformer.class.getDeclaredMethod("hasOptionNamed", GrammarAST.class, String.class);
		hasOptM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasOptM.invoke(null, null, "text"));
		assertEquals(Boolean.FALSE, hasOptM.invoke(null, new GrammarAST(new CommonToken(ANTLRParser.ID, "x")), "text"));

		GrammarAST eoMixed = new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "EO"));
		eoMixed.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "flag")));
		GrammarAST asgOther = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		asgOther.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "assoc")));
		asgOther.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		eoMixed.addChild(asgOther);
		assertEquals(Boolean.FALSE, hasOptM.invoke(null, eoMixed, "text"));
		assertEquals(Boolean.TRUE, hasOptM.invoke(null, eoMixed, "assoc"));

		Method isValidEoM = DirectBlockSetTransformer.class.getDeclaredMethod("isValidElementOptions", GrammarAST.class);
		isValidEoM.setAccessible(true);
		assertEquals(Boolean.FALSE, isValidEoM.invoke(null, (Object) null));
		assertEquals(Boolean.FALSE, isValidEoM.invoke(null, new GrammarAST(new CommonToken(ANTLRParser.ID, "x"))));
		assertEquals(Boolean.TRUE, isValidEoM.invoke(null, eoMixed));

		// 3. ParameterizedRuleExpander remaining lines:
		//    - L173-174: non-RuleAST child inside RULES node skipped cleanly
		//    - L493-494: templateRuleAsts.contains(r) skipped in inline bytecode check
		//    - L508-512: MAX_EXPANSION_WORK & MAX_SYNTHESIZED_AST_NODES caps via accountWorkAndNode
		ErrorQueue pEq = new ErrorQueue();
		Tool pTool = ToolTestSupport.newQuietTool(pEq);
		GrammarRootAST pRoot = pTool.parse("ExpTail.g4", new ANTLRStringStream(
			"grammar ExpTail;\n" +
			"m<X> @inline : X ;\n" +
			"s : m<ID> ;\n" +
			"ID : [a-z]+ ;\n"));
		GrammarAST rulesNode = (GrammarAST) pRoot.getFirstChildWithType(ANTLRParser.RULES);
		rulesNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"))); // non-RuleAST -> L174!
		RuleAST shortRule = new RuleAST(ANTLRParser.RULE);
		shortRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "tiny")));
		rulesNode.addChild(shortRule); // childCount < 2 -> L174!
		Grammar pG = pTool.createGrammar(pRoot);
		pG.fileName = "ExpTail.g4";
		ParameterizedRuleExpander.expand(pG);
		assertEquals(0, pEq.errors.size());

		// Trigger MAX_EXPANSION_WORK (L509) & MAX_SYNTHESIZED_AST_NODES (L512) cleanly via accountWorkAndNode
		Constructor<ParameterizedRuleExpander> expCtor = ParameterizedRuleExpander.class.getDeclaredConstructor(
			Grammar.class, GrammarAST.class, boolean.class);
		expCtor.setAccessible(true);
		Field workF = ParameterizedRuleExpander.class.getDeclaredField("expansionWork");
		workF.setAccessible(true);
		Field nodesF = ParameterizedRuleExpander.class.getDeclaredField("synthesizedAstNodes");
		nodesF.setAccessible(true);

		ParameterizedRuleExpander expWork = expCtor.newInstance(pG, rulesNode, false);
		workF.setInt(expWork, ParameterizedRuleExpander.MAX_EXPANSION_WORK);
		try {
			expWork.accountWorkAndNode();
			fail("expected abortError on MAX_EXPANSION_WORK");
		}
		catch (RuntimeException expected) {
			assertFalse(pEq.errors.isEmpty());
		}

		ParameterizedRuleExpander expNodes = expCtor.newInstance(pG, rulesNode, false);
		nodesF.setInt(expNodes, ParameterizedRuleExpander.MAX_SYNTHESIZED_AST_NODES);
		try {
			expNodes.accountWorkAndNode();
			fail("expected abortError on MAX_SYNTHESIZED_AST_NODES");
		}
		catch (RuntimeException expected) {
			assertTrue(pEq.errors.size() >= 2);
		}
	}
}
