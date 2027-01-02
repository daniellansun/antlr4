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
		//    - L132-133: mapStateAltLabels skips null AND non-null empty alt labels map
		//    - L160-161, L164: markRuleAltStates with OOB ruleIndex (-1 and 999), null start, 0-transition start
		//    - L182-188, L196: markRuleAltStates foreign ruleIndex, RuleStopState, bss.endState, repeat label/alt
		//    - L70-71: replay step budget exhaustion (> MAX_WITNESS_REPLAY_STEPS = 100_000)
		//    - L230, L236: hasReachablePredicate with RuleTransition followState & revisited targets
		Grammar gWithEmptyAltMap = tool.createGrammar(tool.parse("RepEmptyLbl.g4", new ANTLRStringStream(
			"grammar RepEmptyLbl;\n" +
			"s : 'a' 'b' #First | 'c' #Second ;\n" +
			"unlabeled : 'x' ;\n" +
			"caller : predSub 'z' ;\n" +
			"predSub : {true}? 'y' ;\n")));
		gWithEmptyAltMap.fileName = "RepEmptyLbl.g4";
		tool.process(gWithEmptyAltMap, false);
		org.antlr.v4.tool.Rule emptyLblRule = new org.antlr.v4.tool.Rule(
			gWithEmptyAltMap, "emptyLbl", gWithEmptyAltMap.getRule("unlabeled").ast,
			gWithEmptyAltMap.getRule("unlabeled").index) {
			@Override
			public Map<String, List<org.antlr.v4.runtime.misc.Tuple2<Integer, org.antlr.v4.tool.ast.AltAST>>> getAltLabels() {
				return Collections.emptyMap();
			}
		};
		gWithEmptyAltMap.rules.put("emptyLbl", emptyLblRule);
		ATN isoEmpty = ErrorSiteWitnessReplay.deserializeIsolated(gWithEmptyAltMap);
		String[][] labels = ErrorSiteWitnessReplay.mapStateAltLabels(gWithEmptyAltMap, isoEmpty);
		assertEquals(isoEmpty.states.size(), labels.length);
		int[] altNums = ErrorSiteWitnessReplay.mapStateAltNumbers(gWithEmptyAltMap, isoEmpty);
		assertEquals(isoEmpty.states.size(), altNums.length);
		assertTrue(ErrorSiteWitnessReplay.hasReachablePredicate(isoEmpty, gWithEmptyAltMap.getRule("caller").index));
		assertFalse(ErrorSiteWitnessReplay.hasReachablePredicate(isoEmpty, gWithEmptyAltMap.getRule("unlabeled").index));

		Method markM = ErrorSiteWitnessReplay.class.getDeclaredMethod(
			"markRuleAltStates", ATN.class, int.class, Map.class, String[][].class, int[].class);
		markM.setAccessible(true);
		markM.invoke(null, iso, -1, null, null, altNums);
		markM.invoke(null, iso, 999, null, null, altNums);
		// null RuleStartState & 0-transition RuleStartState (L164)
		ATN tinyAtn = new ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 4);
		org.antlr.v4.runtime.atn.RuleStartState zeroTrStart = new org.antlr.v4.runtime.atn.RuleStartState();
		zeroTrStart.ruleIndex = 1;
		tinyAtn.addState(zeroTrStart);
		tinyAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { null, zeroTrStart };
		markM.invoke(null, tinyAtn, 0, null, null, new int[2]);
		markM.invoke(null, tinyAtn, 1, null, null, new int[2]);

		// Add a foreign-ruleIndex transition on an epsilon-only BlockStartState inside rule 0 so L182-183 executes with 0 stderr
		BasicState foreignSt = new BasicState();
		foreignSt.ruleIndex = 99;
		iso.addState(foreignSt);
		iso.ruleToStartState[0].transition(0).target.addTransition(new EpsilonTransition(foreignSt));
		String[][] preFilledLbls = new String[iso.states.size()][];
		int[] preFilledAlts = new int[iso.states.size()];
		java.util.Arrays.fill(preFilledAlts, 7);
		markM.invoke(null, iso, 0, Collections.singletonMap(Integer.valueOf(1), "First"), preFilledLbls, preFilledAlts);
		// Re-run on pre-populated labelsOut to cover labelsOut[cur.stateNumber] != null (L185)
		markM.invoke(null, iso, 0, Collections.singletonMap(Integer.valueOf(1), "First"), preFilledLbls, null);

		// Trigger per-replay MAX_WITNESS_REPLAY_STEPS (100_000L -> L70-71) within MAX_WITNESS_TOKENS (256)
		// via a shallow non-nullable doubling rule (250 * 2^7 * ~5 states > 160,000 visitState calls)
		StringBuilder replayBudG = new StringBuilder(
			"parser grammar RepBudget;\ntokens { A, B }\ns : step+ ;\nstep : A a1 ;\n");
		for (int i = 1; i < 8; i++) {
			replayBudG.append("a").append(i).append(" : a").append(i + 1).append(" a").append(i + 1).append(" ;\n");
		}
		replayBudG.append("a8 : B? ;\n");
		Grammar gBud = tool.createGrammar(tool.parse("RepBudget.g4", new ANTLRStringStream(replayBudG.toString())));
		gBud.fileName = "RepBudget.g4";
		tool.process(gBud, false);
		ATN isoBud = ErrorSiteWitnessReplay.deserializeIsolated(gBud);
		int[] longWitness = new int[250];
		java.util.Arrays.fill(longWitness, gBud.getTokenType("A"));
		ErrorSiteEnumerator.ReplayOutcome budgetOut = ErrorSiteWitnessReplay.replayWitness(
			gBud, isoBud, gBud.getRule("s").index, longWitness, -1, null);
		assertNotNull(budgetOut);
		assertFalse("budget exhaustion should stop without matching an error", budgetOut.hitSite);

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

	@Test
	public void testFaultInjectingNioFsSandboxAndAtomicOutputStream() throws Exception {
		Path hostDir = tmp.newFolder("faultNio").toPath().toRealPath();
		Path outsideDir = tmp.newFolder("faultOutside").toPath().toRealPath();
		Path outsideFile = outsideDir.resolve("escape.txt");
		Files.write(outsideFile, "secret".getBytes("UTF-8"));

		// 1. NioToolFileSystem: fileSystem.isReadOnly() == true (L84), ReadOnlyFileSystemException catches
		//    in createDirectories (L312-313), openOutputStream (L349-350), delete (L400-401), and L391
		FaultNioFs roFlagFs = new FaultNioFs(FileSystems.getDefault());
		roFlagFs.reportReadOnly = true;
		NioToolFileSystem roAdapter = NioToolFileSystem.of(roFlagFs, roFlagFs.wrap(hostDir), false, false);
		assertTrue(roAdapter.isReadOnly());
		roAdapter.close();

		FaultNioFs throwRoFs = new FaultNioFs(FileSystems.getDefault());
		throwRoFs.throwReadOnlyOnMutate = true;
		NioToolFileSystem dynRo = NioToolFileSystem.of(throwRoFs, throwRoFs.wrap(hostDir), false, false);
		assertFalse(dynRo.isReadOnly());
		try {
			dynRo.createDirectories("newSub");
			fail("expected AccessDeniedException on createDirectories");
		}
		catch (AccessDeniedException expected) {
			assertTrue(expected.getCause() instanceof java.nio.file.ReadOnlyFileSystemException);
		}
		try {
			dynRo.openOutputStream("out.txt");
			fail("expected AccessDeniedException on openOutputStream");
		}
		catch (AccessDeniedException expected) {
			assertTrue(expected.getCause() instanceof java.nio.file.ReadOnlyFileSystemException);
		}
		try {
			dynRo.delete("missing.txt");
			fail("expected AccessDeniedException on delete");
		}
		catch (AccessDeniedException expected) {
			assertTrue(expected.getCause() instanceof java.nio.file.ReadOnlyFileSystemException);
		}
		dynRo.close();

		try (NioToolFileSystem chroot = NioToolFileSystem.chrooted(hostDir)) {
			try {
				chroot.delete("/nonexistent/");
				fail("expected NoSuchFileException");
			}
			catch (java.nio.file.NoSuchFileException expected) {
				assertNotNull(expected);
			}
		}

		// 2. NioSandboxSupport: L67-68, L71, L76-77, L104-105, L113-114, L116, L216, L222-223
		FaultNioFs sbFs = new FaultNioFs(FileSystems.getDefault());
		Path wrappedRoot = sbFs.wrap(hostDir);
		sbFs.throwUnsupportedOnRealPath = true;
		assertEquals(wrappedRoot.toAbsolutePath().normalize(), NioSandboxSupport.resolveRealOrNormalized(wrappedRoot));
		sbFs.throwUnsupportedOnRealPath = false;

		sbFs.forceNormalizeEscape = outsideDir;
		try {
			NioSandboxSupport.resolveChrooted(wrappedRoot, wrappedRoot, "/", "a.txt", false, false);
			fail("expected AccessDeniedException for !cur.startsWith(sandboxRoot)");
		}
		catch (AccessDeniedException expected) {
			assertTrue(expected.getMessage().contains("Path escapes sandbox root"));
		}
		sbFs.forceNormalizeEscape = null;

		Path existingInHost = hostDir.resolve("bind.txt");
		Files.write(existingInHost, "ok".getBytes("UTF-8"));
		sbFs.forceRealPathEscape = outsideFile;
		try {
			NioSandboxSupport.resolveChrooted(wrappedRoot, wrappedRoot, "/", "bind.txt", false, false);
			fail("expected AccessDeniedException for !realTarget.startsWith(sandboxRootReal)");
		}
		catch (AccessDeniedException expected) {
			assertTrue(expected.getMessage().contains("Resolved path escapes sandbox root"));
		}
		sbFs.forceRealPathEscape = null;

		Path innerDir = Files.createDirectory(hostDir.resolve("innerDir"));
		Path linkDir = hostDir.resolve("linkDir");
		boolean symOk = false;
		try {
			Files.createSymbolicLink(linkDir, innerDir);
			symOk = true;
		}
		catch (UnsupportedOperationException | java.io.IOException ignored) {
			// Host filesystem or OS policy does not permit symbolic links
		}
		if (symOk) {
			Path resolvedViaLink = NioSandboxSupport.resolveChrooted(hostDir, hostDir, "/", "linkDir/newfile.txt", true, true);
			assertTrue(resolvedViaLink.startsWith(hostDir));
		}

		sbFs.overrideRelativizeString = "sub/";
		assertEquals("/sub", NioSandboxSupport.relativizeChrootedChild(wrappedRoot, sbFs.wrap(existingInHost)));
		sbFs.overrideRelativizeString = "/already";
		assertEquals("/already", NioSandboxSupport.relativizeChrootedChild(wrappedRoot, sbFs.wrap(existingInHost)));
		sbFs.overrideRelativizeString = null;

		Path atomicTmp = Files.createTempFile(hostDir, "wa-", ".tmp");
		NioAtomicOutputStream atomicOut = new NioAtomicOutputStream(
			hostDir.resolve("wrapAtomic.txt"), atomicTmp, new java.io.ByteArrayOutputStream());
		try {
			NioSandboxSupport.wrapWriter(null, atomicOut, java.nio.charset.StandardCharsets.UTF_8);
			fail("expected NullPointerException from null path");
		}
		catch (NullPointerException expected) {
			assertFalse("aborted temp file must be removed", Files.exists(atomicTmp));
		}
		java.io.OutputStream badCloseOut = new java.io.OutputStream() {
			@Override public void write(int b) {}
			@Override public void close() throws java.io.IOException { throw new java.io.IOException("close boom"); }
		};
		try {
			NioSandboxSupport.wrapWriter(null, badCloseOut, java.nio.charset.StandardCharsets.UTF_8);
			fail("expected NullPointerException with suppressed close IOException");
		}
		catch (NullPointerException expected) {
			assertEquals(1, expected.getSuppressed().length);
			assertEquals("close boom", expected.getSuppressed()[0].getMessage());
		}

		// 3. NioAtomicOutputStream: L40 (parent == null), L47-49, L159-161, L171-172, L174 & L178
		try {
			new NioAtomicOutputStream(FileSystems.getDefault().getRootDirectories().iterator().next());
			fail("expected IOException for root path with null parent");
		}
		catch (java.io.IOException expected) {
			assertTrue(expected.getMessage().contains("Parent directory does not exist"));
		}

		FaultNioFs atomicFs = new FaultNioFs(FileSystems.getDefault());
		atomicFs.failNewOutputStream = true;
		try {
			new NioAtomicOutputStream(atomicFs.wrap(hostDir.resolve("failOpen.txt")));
			fail("expected IOException from Files.newOutputStream");
		}
		catch (java.io.IOException expected) {
			assertEquals("open temp fail", expected.getMessage());
		}
		atomicFs.failNewOutputStream = false;

		atomicFs.failMoveWithFallbackFailure = true;
		try {
			NioAtomicOutputStream.moveWithFallback(
				atomicFs.wrap(hostDir.resolve("src.tmp")), atomicFs.wrap(hostDir.resolve("dst.tmp")));
			fail("expected IOException with suppressed AtomicMoveNotSupportedException");
		}
		catch (java.io.IOException expected) {
			assertEquals("fallback move fail", expected.getMessage());
			assertEquals(1, expected.getSuppressed().length);
		}
		atomicFs.failMoveWithFallbackFailure = false;

		Path nonEmptyDir = Files.createDirectory(hostDir.resolve("delFailDir"));
		Files.write(nonEmptyDir.resolve("c.txt"), "x".getBytes("UTF-8"));
		NioAtomicOutputStream sPrim = new NioAtomicOutputStream(hostDir.resolve("p.txt"), nonEmptyDir, new java.io.OutputStream() {
			@Override public void write(int b) {}
			@Override public void close() throws java.io.IOException { throw new java.io.IOException("primary close"); }
		});
		try {
			sPrim.close();
			fail("expected primary IOException with suppressed delete error");
		}
		catch (java.io.IOException expected) {
			assertEquals("primary close", expected.getMessage());
			assertEquals(1, expected.getSuppressed().length);
		}

		atomicFs.throwRuntimeOnDelete = true;
		NioAtomicOutputStream sDelRt = new NioAtomicOutputStream(
			atomicFs.wrap(hostDir.resolve("r.txt")), atomicFs.wrap(hostDir.resolve("r.tmp")),
			new java.io.ByteArrayOutputStream());
		sDelRt.abort();
		try {
			sDelRt.close();
			fail("expected SecurityException from deleteIfExists");
		}
		catch (SecurityException expected) {
			assertEquals("delete runtime fail", expected.getMessage());
		}
	}

	/** Lightweight pure-JDK delegating NIO FileSystem + Provider for deterministic fault injection. */
	private static final class FaultNioFs extends FileSystem {
		final FileSystem delegate;
		final FaultProvider provider;
		boolean reportReadOnly;
		boolean throwReadOnlyOnMutate;
		boolean throwUnsupportedOnRealPath;
		boolean failNewOutputStream;
		boolean failMoveWithFallbackFailure;
		boolean throwRuntimeOnDelete;
		Path forceNormalizeEscape;
		Path forceRealPathEscape;
		String overrideRelativizeString;

		FaultNioFs(FileSystem delegate) {
			this.delegate = delegate;
			this.provider = new FaultProvider(this, delegate.provider());
		}

		Path wrap(final Path real) {
			if (real == null) return null;
			if (java.lang.reflect.Proxy.isProxyClass(real.getClass())
					&& java.lang.reflect.Proxy.getInvocationHandler(real) instanceof PathHandler) {
				return real;
			}
			return (Path) java.lang.reflect.Proxy.newProxyInstance(
				Path.class.getClassLoader(), new Class<?>[] { Path.class }, new PathHandler(this, real));
		}

		static Path unwrap(Path p) {
			if (p != null && java.lang.reflect.Proxy.isProxyClass(p.getClass())) {
				Object h = java.lang.reflect.Proxy.getInvocationHandler(p);
				if (h instanceof PathHandler) {
					return ((PathHandler) h).real;
				}
			}
			return p;
		}

		@Override public java.nio.file.spi.FileSystemProvider provider() { return provider; }
		@Override public void close() {}
		@Override public boolean isOpen() { return delegate.isOpen(); }
		@Override public boolean isReadOnly() { return reportReadOnly || delegate.isReadOnly(); }
		@Override public String getSeparator() { return delegate.getSeparator(); }
		@Override public Iterable<Path> getRootDirectories() { return delegate.getRootDirectories(); }
		@Override public Iterable<java.nio.file.FileStore> getFileStores() { return delegate.getFileStores(); }
		@Override public java.util.Set<String> supportedFileAttributeViews() { return delegate.supportedFileAttributeViews(); }
		@Override public Path getPath(String first, String... more) { return wrap(delegate.getPath(first, more)); }
		@Override public java.nio.file.PathMatcher getPathMatcher(String syntaxAndPattern) { return delegate.getPathMatcher(syntaxAndPattern); }
		@Override public java.nio.file.attribute.UserPrincipalLookupService getUserPrincipalLookupService() { return delegate.getUserPrincipalLookupService(); }
		@Override public java.nio.file.WatchService newWatchService() throws java.io.IOException { return delegate.newWatchService(); }
	}

	private static final class PathHandler implements java.lang.reflect.InvocationHandler {
		final FaultNioFs owner;
		final Path real;

		PathHandler(FaultNioFs owner, Path real) {
			this.owner = owner;
			this.real = real;
		}

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			String name = method.getName();
			if ("getFileSystem".equals(name)) return owner;
			if ("toRealPath".equals(name)) {
				if (owner.throwUnsupportedOnRealPath) throw new UnsupportedOperationException("no realPath");
				if (owner.forceRealPathEscape != null) return owner.wrap(owner.forceRealPathEscape);
				return owner.wrap(real.toRealPath());
			}
			if ("normalize".equals(name) && owner.forceNormalizeEscape != null) {
				return owner.wrap(owner.forceNormalizeEscape);
			}
			if ("relativize".equals(name) && owner.overrideRelativizeString != null) {
				final String text = owner.overrideRelativizeString;
				return java.lang.reflect.Proxy.newProxyInstance(
					Path.class.getClassLoader(), new Class<?>[] { Path.class },
					new java.lang.reflect.InvocationHandler() {
						@Override public Object invoke(Object p, Method m, Object[] a) {
							return "toString".equals(m.getName()) ? text : null;
						}
					});
			}
			if (args != null) {
				Object[] unwrapped = new Object[args.length];
				for (int i = 0; i < args.length; i++) {
					unwrapped[i] = args[i] instanceof Path ? FaultNioFs.unwrap((Path) args[i]) : args[i];
				}
				args = unwrapped;
			}
			try {
				Object res = method.invoke(real, args);
				return res instanceof Path ? owner.wrap((Path) res) : res;
			}
			catch (InvocationTargetException ite) {
				throw ite.getCause();
			}
		}
	}

	private static final class FaultProvider extends java.nio.file.spi.FileSystemProvider {
		final FaultNioFs owner;
		final java.nio.file.spi.FileSystemProvider delegate;

		FaultProvider(FaultNioFs owner, java.nio.file.spi.FileSystemProvider delegate) {
			this.owner = owner;
			this.delegate = delegate;
		}

		@Override public String getScheme() { return "fault"; }
		@Override public FileSystem newFileSystem(URI uri, Map<String, ?> env) { return owner; }
		@Override public FileSystem getFileSystem(URI uri) { return owner; }
		@Override public Path getPath(URI uri) { return owner.wrap(delegate.getPath(uri)); }
		@Override public java.nio.channels.SeekableByteChannel newByteChannel(Path path, java.util.Set<? extends java.nio.file.OpenOption> options, java.nio.file.attribute.FileAttribute<?>... attrs) throws java.io.IOException {
			if (owner.throwReadOnlyOnMutate && options.contains(java.nio.file.StandardOpenOption.WRITE)) throw new java.nio.file.ReadOnlyFileSystemException();
			return delegate.newByteChannel(FaultNioFs.unwrap(path), options, attrs);
		}
		@Override public java.io.OutputStream newOutputStream(Path path, java.nio.file.OpenOption... options) throws java.io.IOException {
			if (owner.throwReadOnlyOnMutate) throw new java.nio.file.ReadOnlyFileSystemException();
			if (owner.failNewOutputStream) throw new java.io.IOException("open temp fail");
			return delegate.newOutputStream(FaultNioFs.unwrap(path), options);
		}
		@Override public java.nio.file.DirectoryStream<Path> newDirectoryStream(Path dir, java.nio.file.DirectoryStream.Filter<? super Path> filter) throws java.io.IOException { return delegate.newDirectoryStream(FaultNioFs.unwrap(dir), filter); }
		@Override public void createDirectory(Path dir, java.nio.file.attribute.FileAttribute<?>... attrs) throws java.io.IOException {
			if (owner.throwReadOnlyOnMutate) throw new java.nio.file.ReadOnlyFileSystemException();
			delegate.createDirectory(FaultNioFs.unwrap(dir), attrs);
		}
		@Override public void delete(Path path) throws java.io.IOException {
			if (owner.throwReadOnlyOnMutate) throw new java.nio.file.ReadOnlyFileSystemException();
			delegate.delete(FaultNioFs.unwrap(path));
		}
		@Override public boolean deleteIfExists(Path path) throws java.io.IOException {
			if (owner.throwRuntimeOnDelete) throw new SecurityException("delete runtime fail");
			return delegate.deleteIfExists(FaultNioFs.unwrap(path));
		}
		@Override public void copy(Path source, Path target, java.nio.file.CopyOption... options) throws java.io.IOException { delegate.copy(FaultNioFs.unwrap(source), FaultNioFs.unwrap(target), options); }
		@Override public void move(Path source, Path target, java.nio.file.CopyOption... options) throws java.io.IOException {
			if (owner.failMoveWithFallbackFailure) {
				for (java.nio.file.CopyOption o : options) {
					if (o == java.nio.file.StandardCopyOption.ATOMIC_MOVE) {
						throw new java.nio.file.AtomicMoveNotSupportedException("src", "dst", "no atomic");
					}
				}
				throw new java.io.IOException("fallback move fail");
			}
			delegate.move(FaultNioFs.unwrap(source), FaultNioFs.unwrap(target), options);
		}
		@Override public boolean isSameFile(Path path, Path path2) throws java.io.IOException { return delegate.isSameFile(FaultNioFs.unwrap(path), FaultNioFs.unwrap(path2)); }
		@Override public boolean isHidden(Path path) throws java.io.IOException { return delegate.isHidden(FaultNioFs.unwrap(path)); }
		@Override public java.nio.file.FileStore getFileStore(Path path) throws java.io.IOException { return delegate.getFileStore(FaultNioFs.unwrap(path)); }
		@Override public void checkAccess(Path path, java.nio.file.AccessMode... modes) throws java.io.IOException { delegate.checkAccess(FaultNioFs.unwrap(path), modes); }
		@Override public <V extends java.nio.file.attribute.FileAttributeView> V getFileAttributeView(Path path, Class<V> type, java.nio.file.LinkOption... options) { return delegate.getFileAttributeView(FaultNioFs.unwrap(path), type, options); }
		@Override public <A extends java.nio.file.attribute.BasicFileAttributes> A readAttributes(Path path, Class<A> type, java.nio.file.LinkOption... options) throws java.io.IOException { return delegate.readAttributes(FaultNioFs.unwrap(path), type, options); }
		@Override public Map<String, Object> readAttributes(Path path, String attributes, java.nio.file.LinkOption... options) throws java.io.IOException { return delegate.readAttributes(FaultNioFs.unwrap(path), attributes, options); }
		@Override public void setAttribute(Path path, String attribute, Object value, java.nio.file.LinkOption... options) throws java.io.IOException { delegate.setAttribute(FaultNioFs.unwrap(path), attribute, value, options); }
	}
}
