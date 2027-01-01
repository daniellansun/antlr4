/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.mojo.antlr4.MojoTestSupport.CapturingLog;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.antlr.mojo.antlr4.MojoTestSupport.getField;
import static org.antlr.mojo.antlr4.MojoTestSupport.invoke;
import static org.antlr.mojo.antlr4.MojoTestSupport.invokeStatic;
import static org.antlr.mojo.antlr4.MojoTestSupport.readUtf8;
import static org.antlr.mojo.antlr4.MojoTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link GrammarDependencies} and {@link MojoUtils}: SHA-256
 * hashing and cache invalidation, cycle-safe dependency exploration, status
 * serialization/validation, stale-output pruning security guards, and
 * {@code tokenVocab}/import resolution.
 */
public class TestGrammarDependencies {

	private static final Class<?>[] FILE_ARG = {File.class};
	private static final Class<?>[] STR_ARG = {String.class};

	@Rule public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testMojoUtilsSha256VectorsAndRegexFreeNormalizationParity() throws Exception {
		String emptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
		String abcHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
		assertEquals(emptyHash, MojoUtils.sha256Hex(""));
		assertEquals(abcHash, MojoUtils.sha256Hex("abc"));

		File emptyFile = tmp.newFile("empty.g4");
		assertEquals(emptyHash, MojoUtils.sha256Hex(emptyFile));
		assertEquals(32, MojoUtils.checksum(emptyFile).length);

		File abcFile = writeUtf8(new File(tmp.getRoot(), "abc.txt"), "abc");
		assertEquals(abcHash, MojoUtils.sha256Hex(abcFile));
		assertEquals(abcHash, MojoUtils.toHex(MojoUtils.checksum(abcFile)));
		assertTrue(abcHash.matches("[0-9a-f]+"));

		for (String s : new String[]{"", "Foo", "/Foo", "a/b/c/Foo", "C:\\dir\\sub\\Foo", "a/b\\c/Bar", "trailing/"}) {
			assertEquals(s.replaceAll("^.*[/\\\\]", ""), invokeStatic(GrammarDependencies.class, "stripPath", STR_ARG, s));
		}
		for (String s : new String[]{"", "'", "''", "'Foo'", "'Foo", "Foo'", "F'oo", "'''a'''", "'a/b/Foo'"}) {
			assertEquals(s.replaceAll("\\A'|'\\Z", ""), invokeStatic(GrammarDependencies.class, "stripQuotes", STR_ARG, s));
		}
	}

	@Test
	public void testCyclicDependencyExploreAndUnknownNode() throws Exception {
		File root = tmp.newFolder("cycle");
		GrammarDependencies deps = newDeps(root, new File(root, "imports"), new File(root, "out"),
			new File(root, "dependencies.properties"), "cfg", new CapturingLog(false, true));
		deps.addDependencyEdgeForTest("A.g4", "B.g4");
		deps.addDependencyEdgeForTest("B.g4", "C.g4");
		deps.addDependencyEdgeForTest("C.g4", "A.g4");
		deps.addDependencyEdgeForTest("A.g4", "C.g4");

		Collection<String> usages = deps.findUsages("A.g4");
		assertEquals(2, usages.size());
		assertTrue(usages.contains("B.g4") && usages.contains("C.g4"));

		List<String> res = new ArrayList<String>();
		invoke(deps, "explore", new Class<?>[]{String.class, Collection.class, Set.class},
			"NoSuchNode.g4", res, new LinkedHashSet<String>());
		assertTrue(res.isEmpty());
	}

	@Test
	public void testStatusLoadSaveValidationAndEdgeCases() throws Exception {
		File srcDir = tmp.newFolder("src"), libDir = tmp.newFolder("imports"), outDir = tmp.newFolder("out");
		File gFile = writeUtf8(new File(srcDir, "G.g4"), "grammar G; s : 'a' ;");
		File outFile = writeUtf8(new File(outDir, "GParser.java"), "// out");
		File extOut = writeUtf8(new File(tmp.getRoot(), "External.java"), "// ext");
		File status = new File(tmp.getRoot(), "status/dependencies.properties");
		CapturingLog log = new CapturingLog(false, true);

		// Legacy 5-arg constructor, empty save no-op, and null/outside guards
		GrammarDependencies legacy = new GrammarDependencies(
			srcDir, libDir, Collections.singletonList("-package"), status, log);
		legacy.save();
		assertFalse(status.exists());
		assertTrue(legacy.isConfigChanged() && !legacy.hasGrammarRecord(gFile)
			&& legacy.isGrammarChanged(gFile) && legacy.areExpectedOutputsMissing(gFile));
		legacy.clearGeneratedOutputs(gFile);
		legacy.recordGeneratedOutput(null, outFile);
		legacy.recordGeneratedOutput(gFile, null);
		legacy.recordGeneratedOutput(new File(tmp.getRoot(), "Outside.g4"), outFile);
		assertTrue(legacy.findUsages("Unknown.g4").isEmpty());

		// Empty save with null configFingerprint is a no-op
		newDeps(srcDir, libDir, outDir, new File(tmp.getRoot(), "empty-fp.properties"), null, log).save();
		assertFalse(new File(tmp.getRoot(), "empty-fp.properties").exists());

		// recordGeneratedOutput creates record; save() creates missing parent dirs
		GrammarDependencies recDeps = newDeps(srcDir, libDir, outDir, status, "fp", log);
		recDeps.recordGeneratedOutput(gFile, outFile);
		assertFalse(recDeps.getExpectedOutputsForTest(gFile).isEmpty());
		recDeps.save();
		assertTrue(status.isFile() && readUtf8(status).contains("format.version"));

		// Malformed/corrupt/poisoned status payloads
		String[] badCases = {
			"format.version=1\nconfig.sha256=abc\n",
			"format.version=2\n",
			"format.version=2\nconfig.sha256=abc\ndep.count=-1\n",
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:G.g4\ndep.0.sha256=00\ndep.0.usages.count=2147483647\n",
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:../External.java\ndep.0.sha256=00\ndep.0.usages.count=0\n",
			"format.version=2\nconfig.sha256=abc\ngrammar.count=1\ngrammar.0.path=G.g4\n"
				+ "grammar.0.sha256=00\ngrammar.0.outputs.count=1\ngrammar.0.outputs.0=out:../External.java\n",
			"format.version=2\nconfig.sha256=abc\ndep.count=1\n",
			"format.version=2\nconfig.sha256=abc\ngrammar.count=1\n",
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:G.g4\n",
			"format.version=2\nconfig.sha256=abc\ngrammar.count=1\ngrammar.0.path=G.g4\n"
		};
		for (String content : badCases) {
			writeUtf8(status, content);
			GrammarDependencies d = new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log);
			assertTrue(d.isConfigChanged() && !d.hasGrammarRecord(gFile));
		}
		assertEquals(8, log.countWarnContaining("Corrupt grammar dependency status information"));

		// Empty output slot + empty/null sha256 GrammarRecord handling
		writeUtf8(status,
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:G.g4\ndep.0.sha256=123\ndep.0.usages.count=1\n"
			+ "grammar.count=1\ngrammar.0.path=G.g4\ngrammar.0.sha256=123\ngrammar.0.outputs.count=2\n"
			+ "grammar.0.outputs.0=\ngrammar.0.outputs.1=out:G.java\n");
		assertEquals(1, new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log)
			.getExpectedOutputsForTest(gFile).size());

		writeUtf8(status,
			"format.version=2\nconfig.sha256=cfg\noutput.dir=" + outDir.getAbsolutePath().replace("\\", "\\\\") + "\n"
			+ "grammar.count=1\ngrammar.0.path=G.g4\ngrammar.0.sha256=\ngrammar.0.outputs.count=1\n");
		GrammarDependencies emptySha = new GrammarDependencies(srcDir, libDir, outDir, null, status, "cfg", log);
		assertFalse(emptySha.hasGrammarRecord(gFile));
		emptySha.save();
		assertTrue(readUtf8(status).contains("grammar.count=0"));

		@SuppressWarnings("unchecked")
		Map<String, Object> recs = (Map<String, Object>) getField(emptySha, "grammarRecords");
		Constructor<?> recCtor = Class.forName("org.antlr.mojo.antlr4.GrammarDependencies$GrammarRecord")
			.getDeclaredConstructor(String.class);
		recCtor.setAccessible(true);
		recs.put("G.g4", recCtor.newInstance(new Object[]{null}));
		assertTrue(!emptySha.hasGrammarRecord(gFile) && emptySha.isGrammarChanged(gFile));
		emptySha.save();

		// Valid reload with abs:/out:/plain outputs + deleted grammar detection
		String escapedExt = extOut.getAbsolutePath().replace("\\", "\\\\");
		writeUtf8(status,
			"format.version=2\nconfig.sha256=cfg1\n"
			+ "dep.count=1\ndep.0.file=abs:" + escapedExt + "\ndep.0.sha256=" + MojoUtils.sha256Hex(extOut) + "\n"
			+ "dep.0.usages.count=1\ndep.0.usages.0=G.g4\n"
			+ "grammar.count=1\ngrammar.0.path=G.g4\ngrammar.0.sha256=" + MojoUtils.sha256Hex(gFile) + "\n"
			+ "grammar.0.outputs.count=3\ngrammar.0.outputs.0=out:GParser.java\n"
			+ "grammar.0.outputs.1=abs:" + escapedExt + "\ngrammar.0.outputs.2=GParser.java\n");
		GrammarDependencies loaded = new GrammarDependencies(srcDir, libDir, outDir, null, status, "cfg1", log);
		assertFalse(loaded.isConfigChanged() || loaded.isGrammarChanged(gFile)
			|| loaded.isDependencyChanged(gFile) || loaded.areExpectedOutputsMissing(gFile));
		assertTrue(loaded.hasGrammarRecord(gFile));
		assertEquals(3, loaded.getExpectedOutputsForTest(gFile).size());
		loaded.recordGeneratedOutput(gFile, extOut);
		loaded.save();

		File delG = writeUtf8(new File(srcDir, "Del.g4"), "grammar Del; s : 'd' ;");
		analyzeOne(loaded, delG, new Tool());
		assertTrue(loaded.hasGrammarRecord(delG) && delG.delete() && loaded.isGrammarChanged(delG));
	}

	@Test
	public void testPruneStaleOutputsSecurityAndIoBranches() throws Exception {
		File srcDir = tmp.newFolder("pSrc"), libDir = tmp.newFolder("pLib"), outDir = tmp.newFolder("pOut");
		File statusFile = new File(tmp.newFolder("pStatus"), "deps.status");
		File gFile = writeUtf8(new File(srcDir, "G.g4"), "grammar G; s : 'a' ;");
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool();

		GrammarDependencies deps = newDeps(srcDir, libDir, outDir, statusFile, "cfg-1", log);
		assertTrue(deps.snapshotRelativeOutputs(gFile).isEmpty()
			&& deps.pruneStaleOutputs(gFile, Collections.singleton("out:GParser.java")).isEmpty()
			&& deps.getExpectedOutputsForTest(gFile).isEmpty());

		File keepFile = writeUtf8(new File(outDir, "Keep.java"), "class Keep {}");
		File staleFile = writeUtf8(new File(outDir, "Stale.java"), "class Stale {}");
		File outsideFile = writeUtf8(new File(tmp.getRoot(), "Outside.java"), "class Outside {}");
		analyzeOne(deps, gFile, tool);
		deps.recordGeneratedOutput(gFile, keepFile);
		deps.recordGeneratedOutput(gFile, staleFile);
		deps.recordGeneratedOutput(gFile, outsideFile);
		deps.save();

		GrammarDependencies reloaded = newDeps(srcDir, libDir, outDir, statusFile, "cfg-1", log);
		Set<String> snap = reloaded.snapshotRelativeOutputs(gFile);
		assertTrue(snap.contains("out:Keep.java") && snap.contains("out:Stale.java") && !snap.toString().contains("Outside.java"));
		assertEquals(3, reloaded.getExpectedOutputsForTest(gFile).size());

		File unknownG = new File(srcDir, "Unknown.g4");
		File emptyRecG = writeUtf8(new File(srcDir, "Empty.g4"), "grammar Empty; s : 'a' ;");
		analyzeOne(reloaded, emptyRecG, tool);
		assertTrue(reloaded.snapshotRelativeOutputs(unknownG).isEmpty()
			&& reloaded.snapshotRelativeOutputs(emptyRecG).isEmpty()
			&& reloaded.areExpectedOutputsMissing(emptyRecG) && reloaded.areExpectedOutputsMissing(unknownG));

		reloaded.clearGeneratedOutputs(gFile);
		reloaded.recordGeneratedOutput(gFile, keepFile);
		assertTrue(new File(outDir, "asDir").mkdirs());
		File externalDir = tmp.newFolder("externalDir");
		writeUtf8(new File(externalDir, "escaped.java"), "escaped");
		boolean symlinksOk = tryCreateSymlink(new File(outDir, "directLink.java"),
			writeUtf8(new File(tmp.getRoot(), "symTarget.java"), "sym"))
			&& tryCreateSymlink(new File(outDir, "linkedDir"), externalDir);

		File roDir = new File(outDir, "roDir");
		assertTrue(roDir.mkdirs());
		File lockedFile = writeUtf8(new File(roDir, "locked.java"), "locked");
		boolean locked = roDir.setWritable(false) && !Files.isWritable(roDir.toPath());
		try {
			Set<String> prior = new LinkedHashSet<String>();
			Collections.addAll(prior, "abs:/tmp/ignored", "out:Keep.java", "out:../escape.java",
				"out:nonexistent.java", "out:asDir", "out:Stale.java");
			if (symlinksOk) {
				prior.add("out:directLink.java");
				prior.add("out:linkedDir/escaped.java");
			}
			if (locked) prior.add("out:roDir/locked.java");
			assertTrue(reloaded.pruneStaleOutputs(gFile, null).isEmpty()
				&& reloaded.pruneStaleOutputs(gFile, Collections.<String>emptySet()).isEmpty());

			List<File> deleted = reloaded.pruneStaleOutputs(gFile, prior);
			assertEquals(1, deleted.size());
			assertEquals(staleFile.getName(), deleted.get(0).getName());
			assertTrue(!staleFile.exists() && keepFile.exists() && new File(externalDir, "escaped.java").exists());
			if (locked) {
				assertTrue(lockedFile.exists() && reloaded.getExpectedOutputsForTest(gFile).contains("out:roDir/locked.java"));
				assertTrue(reloaded.pruneStaleOutputs(unknownG, Collections.singleton("out:roDir/locked.java")).isEmpty());
			}
		}
		finally {
			roDir.setWritable(true);
		}

		// Missing outputDir and mismatched outputDir
		File missingOut = tmp.newFolder("missingOutDir");
		File st2 = new File(tmp.newFolder("st2"), "deps.status");
		GrammarDependencies dMiss = newDeps(srcDir, libDir, missingOut, st2, "cfg", log);
		analyzeOne(dMiss, gFile, tool);
		dMiss.save();
		GrammarDependencies dMissReload = newDeps(srcDir, libDir, missingOut, st2, "cfg", log);
		assertTrue(missingOut.delete());
		assertTrue(dMissReload.pruneStaleOutputs(gFile, Collections.singleton("out:x.java")).isEmpty());
		assertTrue(newDeps(srcDir, libDir, tmp.newFolder("otherOut"), statusFile, "cfg-1", log)
			.snapshotRelativeOutputs(gFile).isEmpty());
	}

	@Test
	public void testEncodingDecodingDigestCacheAndTokenVocabResolution() throws Exception {
		File srcDir = tmp.newFolder("eSrc"), libDir = tmp.newFolder("eLib"), outDir = tmp.newFolder("eOut");
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool();

		File gInSrc = writeUtf8(new File(srcDir, "S.g4"), "grammar S; s : 'a' ;");
		File gInLib = writeUtf8(new File(libDir, "L.g4"), "lexer grammar L; A : 'a';");
		File externalDep = writeUtf8(new File(tmp.getRoot(), "Ext.g4"), "grammar Ext; e : 'e' ;");

		File nestedStatus = new File(tmp.getRoot(), "newParentDir/sub/deps.status");
		GrammarDependencies dNullOut = newDeps(srcDir, null, null, nestedStatus, "cfg", log);
		analyzeOne(dNullOut, gInSrc, tool);
		dNullOut.recordGeneratedOutput(gInSrc, new File(outDir, "SParser.java"));
		dNullOut.save();
		assertTrue(nestedStatus.isFile());

		GrammarDependencies dFull = newDeps(srcDir, libDir, outDir, null, "cfg", log);
		GrammarDependencies dAllNull = newDeps(null, null, null, null, "cfg", log);
		assertTrue(dAllNull.snapshotRelativeOutputs(gInSrc).isEmpty());

		assertTrue(((String) invoke(dFull, "encodeDependencyFile", FILE_ARG, gInLib)).startsWith("lib:"));
		assertTrue(((String) invoke(dFull, "encodeDependencyFile", FILE_ARG, gInSrc)).startsWith("src:"));
		assertTrue(((String) invoke(dFull, "encodeDependencyFile", FILE_ARG, externalDep)).startsWith("abs:"));
		assertTrue(((String) invoke(dNullOut, "encodeDependencyFile", FILE_ARG, externalDep)).startsWith("abs:"));
		assertTrue(((String) invoke(dAllNull, "encodeDependencyFile", FILE_ARG, gInSrc)).startsWith("abs:"));

		assertEquals(gInLib.getCanonicalFile(), ((File) invoke(dFull, "decodeDependencyFile", STR_ARG, "lib:L.g4")).getCanonicalFile());
		assertEquals(gInSrc.getCanonicalFile(), ((File) invoke(dFull, "decodeDependencyFile", STR_ARG, "src:S.g4")).getCanonicalFile());
		assertEquals(externalDep.getAbsolutePath(),
			((File) invoke(dFull, "decodeDependencyFile", STR_ARG, "abs:" + externalDep.getAbsolutePath())).getPath());
		assertEquals("bare.g4", ((File) invoke(dFull, "decodeDependencyFile", STR_ARG, "bare.g4")).getPath());
		assertEquals("lib:L.g4", ((File) invoke(dNullOut, "decodeDependencyFile", STR_ARG, "lib:L.g4")).getPath());
		assertEquals("src:S.g4", ((File) invoke(dAllNull, "decodeDependencyFile", STR_ARG, "src:S.g4")).getPath());

		assertTrue(((String) invoke(dNullOut, "encodeOutputPath", FILE_ARG, new File(outDir, "X.java"))).startsWith("abs:"));
		assertEquals("rel.java", ((File) invoke(dNullOut, "resolveRecordedOutput", STR_ARG, "rel.java")).getPath());
		assertEquals("out:GParser.java", ((File) invoke(dAllNull, "resolveRecordedOutput", STR_ARG, "out:GParser.java")).getPath());
		assertEquals(new File(outDir, "rel.java").getCanonicalFile(),
			((File) invoke(dFull, "resolveRecordedOutput", STR_ARG, "rel.java")).getCanonicalFile());

		// sha256HexCached: warm hit, mtime change, same-mtime length change
		String h1 = (String) invoke(dFull, "sha256HexCached", FILE_ARG, gInSrc);
		assertEquals(h1, invoke(dFull, "sha256HexCached", FILE_ARG, gInSrc));
		assertTrue(gInSrc.setLastModified(gInSrc.lastModified() + 5000L));
		assertEquals(h1, invoke(dFull, "sha256HexCached", FILE_ARG, gInSrc));
		long mtime2 = gInSrc.lastModified();
		writeUtf8(gInSrc, "grammar S; s : 'a' 'b' 'c' ;");
		assertTrue(gInSrc.setLastModified(mtime2));
		assertFalse(h1.equals(invoke(dFull, "sha256HexCached", FILE_ARG, gInSrc)));

		// Same-ms same-length eviction + tokenVocab/import analysis
		File lexFile = writeUtf8(new File(srcDir, "MyLex.g4"), "lexer grammar MyLex; A : 'a'; B : 'b';");
		File parFile = writeUtf8(new File(srcDir, "MyPar.g4"), "parser grammar MyPar; options { tokenVocab = MyLex; } s : A B;");
		File tokFile = writeUtf8(new File(libDir, "MyLex.tokens"), "A=1\nB=2\n");
		File impTok = writeUtf8(new File(libDir, "ImportedLex.tokens"), "A=1\nB=2\n");
		File onlyPar = writeUtf8(new File(srcDir, "OnlyPar.g4"), "parser grammar OnlyPar; options { tokenVocab = ImportedLex; } s : A;");
		File libPar = writeUtf8(new File(srcDir, "LibPar.g4"), "parser grammar LibPar; options { tokenVocab = L; language = Java; } s : A;");
		File importer = writeUtf8(new File(srcDir, "Imp.g4"), "grammar Imp; import L; s : A;");
		File emptyG = writeUtf8(new File(srcDir, "EmptyG.g4"), "");

		Set<File> grammars = new LinkedHashSet<File>();
		Collections.addAll(grammars, lexFile, parFile, onlyPar, libPar, importer, emptyG);
		Set<File> imports = new HashSet<File>();
		Collections.addAll(imports, tokFile, impTok, gInLib);

		GrammarDependencies deps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.singletonList("-package"),
			new File(tmp.getRoot(), "evict.properties"), "cfg-1", log);
		deps.analyze(grammars, imports, tool);
		assertTrue(!deps.isGrammarChanged(parFile) && !deps.isDependencyChanged(parFile)
			&& !deps.isDependencyChanged(onlyPar) && deps.hasGrammarRecord(libPar) && deps.hasGrammarRecord(importer));

		long origLexMtime = lexFile.lastModified();
		writeUtf8(lexFile, "lexer grammar MyLex; A : 'x'; B : 'y';");
		assertTrue(lexFile.setLastModified(origLexMtime));
		deps.invalidateDigestCache(lexFile);
		assertTrue(deps.isDependencyChanged(parFile));

		long origTokMtime = impTok.lastModified();
		writeUtf8(impTok, "A=3\nB=4\n");
		assertTrue(impTok.setLastModified(origTokMtime));
		deps.recordGeneratedOutput(onlyPar, impTok);
		assertTrue(deps.isDependencyChanged(onlyPar));

		// Non-ASSIGN child inside OPTIONS is ignored cleanly
		GrammarRootAST fakeRoot = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "grammar"), new CommonTokenStream());
		GrammarAST optsNode = new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS"));
		optsNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notAnAssign")));
		fakeRoot.addChild(optsNode);
		invoke(dFull, "addTokenVocabEdges", new Class<?>[]{GrammarRootAST.class, File.class}, fakeRoot, gInSrc);
		assertTrue(dFull.findUsages("S.g4").isEmpty());
	}

	private static GrammarDependencies newDeps(File src, File lib, File out, File status, String cfg, CapturingLog log) {
		return new GrammarDependencies(src, lib, out, Collections.<String>emptyList(), status, cfg, log);
	}

	private static void analyzeOne(GrammarDependencies deps, File grammar, Tool tool) throws Exception {
		deps.analyze(Collections.singleton(grammar), Collections.<File>emptySet(), tool);
	}

	private static boolean tryCreateSymlink(File link, File target) {
		try {
			Files.createSymbolicLink(link.toPath(), target.toPath());
			return true;
		}
		catch (UnsupportedOperationException | java.io.IOException unsupported) {
			return false;
		}
	}
}
