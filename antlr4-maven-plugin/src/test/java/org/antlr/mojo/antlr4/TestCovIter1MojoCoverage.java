/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import me.sunlan.antlr4_maven_plugin.HelpMojo;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive unit tests for {@link GrammarDependencies}, {@link HelpMojo},
 * {@link Antlr4Mojo}, and {@link MojoUtils} targeting stale-output pruning,
 * status serialization/validation, XML help formatting edge paths, and tool
 * argument/cache branches.
 */
public class TestCovIter1MojoCoverage {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testGrammarDependenciesPruneStaleOutputsAllSecurityAndIoBranches() throws Exception {
		File srcDir = tmp.newFolder("src");
		File libDir = tmp.newFolder("lib");
		File outDir = tmp.newFolder("out");
		File statusFile = new File(tmp.newFolder("status"), "deps.status");
		File gFile = writeFile(new File(srcDir, "G.g4"), "grammar G; s : 'a' ;");

		CapturingLog log = new CapturingLog();
		Tool tool = new Tool();
		GrammarDependencies deps = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), statusFile, "cfg-1", log);

		// 1. Before save/load, loadedOutputDir is null -> snapshot & prune return empty
		assertTrue(deps.snapshotRelativeOutputs(gFile).isEmpty());
		assertTrue(deps.pruneStaleOutputs(gFile, Collections.singleton("out:GParser.java")).isEmpty());
		assertTrue(deps.getExpectedOutputsForTest(gFile).isEmpty());

		// Record generated outputs including one inside outDir and one outside (abs:)
		File keepFile = writeFile(new File(outDir, "Keep.java"), "class Keep {}");
		File staleFile = writeFile(new File(outDir, "Stale.java"), "class Stale {}");
		File outsideFile = writeFile(new File(tmp.getRoot(), "Outside.java"), "class Outside {}");
		deps.analyze(Collections.singleton(gFile), Collections.<File>emptySet(), tool);
		deps.recordGeneratedOutput(gFile, keepFile);
		deps.recordGeneratedOutput(gFile, staleFile);
		deps.recordGeneratedOutput(gFile, outsideFile);
		deps.save();

		// Reload so loadedOutputDir matches outDir
		GrammarDependencies reloaded = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), statusFile, "cfg-1", log);
		Set<String> snap = reloaded.snapshotRelativeOutputs(gFile);
		assertTrue(snap.contains("out:Keep.java"));
		assertTrue(snap.contains("out:Stale.java"));
		assertFalse("abs: outputs must not be included in snapshot", snap.toString().contains("Outside.java"));
		assertEquals(3, reloaded.getExpectedOutputsForTest(gFile).size());

		// Snapshot on unknown grammar & empty expectedOutputs
		File unknownG = new File(srcDir, "Unknown.g4");
		assertTrue(reloaded.snapshotRelativeOutputs(unknownG).isEmpty());
		File emptyRecG = writeFile(new File(srcDir, "Empty.g4"), "grammar Empty; s : 'a' ;");
		reloaded.analyze(Collections.singleton(emptyRecG), Collections.<File>emptySet(), tool);
		assertTrue(reloaded.snapshotRelativeOutputs(emptyRecG).isEmpty());
		assertTrue(reloaded.areExpectedOutputsMissing(emptyRecG));
		assertTrue(reloaded.areExpectedOutputsMissing(unknownG));

		// Re-process G keeping only Keep.java, and test every pruneStaleOutputs filter branch
		reloaded.clearGeneratedOutputs(gFile);
		reloaded.recordGeneratedOutput(gFile, keepFile);

		File subDir = new File(outDir, "asDir");
		assertTrue(subDir.mkdirs());
		File symLinkTarget = writeFile(new File(tmp.getRoot(), "symTarget.java"), "sym");
		Path directSymlink = new File(outDir, "directLink.java").toPath();
		Files.createSymbolicLink(directSymlink, symLinkTarget.toPath());

		// Symlinked directory inside outDir pointing outside -> triggers !realTarget.startsWith(outputDirReal) (L297-299)
		File externalDir = tmp.newFolder("externalDir");
		writeFile(new File(externalDir, "escaped.java"), "escaped");
		Path symlinkDir = new File(outDir, "linkedDir").toPath();
		Files.createSymbolicLink(symlinkDir, externalDir.toPath());

		// Non-deletable file inside read-only subdir -> triggers IOException catch (L307-311)
		File roDir = new File(outDir, "roDir");
		assertTrue(roDir.mkdirs());
		File lockedFile = writeFile(new File(roDir, "locked.java"), "locked");
		boolean locked = roDir.setWritable(false) && !Files.isWritable(roDir.toPath());

		try {
			Set<String> prior = new LinkedHashSet<String>();
			prior.add("abs:/tmp/ignored");              // !startsWith("out:")
			prior.add("out:Keep.java");                 // in currentOutputs
			prior.add("out:../escape.java");            // resolveWithinBase -> IllegalArgumentException (L286-288)
			prior.add("out:nonexistent.java");          // !exists
			prior.add("out:asDir");                     // isDirectory
			prior.add("out:directLink.java");           // isSymbolicLink
			prior.add("out:linkedDir/escaped.java");    // realTarget outside outputDirReal (L297-299)
			prior.add("out:Stale.java");                // regular file -> deleted!
			if (locked) {
				prior.add("out:roDir/locked.java");     // delete fails -> IOException caught & ref re-added
			}

			// Null and empty prior checks
			assertTrue(reloaded.pruneStaleOutputs(gFile, null).isEmpty());
			assertTrue(reloaded.pruneStaleOutputs(gFile, Collections.<String>emptySet()).isEmpty());

			List<File> deleted = reloaded.pruneStaleOutputs(gFile, prior);
			assertEquals(1, deleted.size());
			assertEquals(staleFile.getName(), deleted.get(0).getName());
			assertFalse(staleFile.exists());
			assertTrue("keepFile must remain", keepFile.exists());
			assertTrue("escaped file via symlink dir must not be deleted", new File(externalDir, "escaped.java").exists());
			if (locked) {
				assertTrue("locked file must remain", lockedFile.exists());
				assertTrue("failed delete ref must be re-added to record",
					reloaded.getExpectedOutputsForTest(gFile).contains("out:roDir/locked.java"));
				// Also test IOException catch when record == null (L309 false branch)
				assertTrue(reloaded.pruneStaleOutputs(unknownG, Collections.singleton("out:roDir/locked.java")).isEmpty());
			}
		}
		finally {
			roDir.setWritable(true);
		}

		// Missing outputDir -> toRealPath() throws IOException (L270-272)
		File missingOut = new File(tmp.getRoot(), "missingOutDir");
		assertTrue(missingOut.mkdirs());
		File st2 = new File(tmp.newFolder("st2"), "deps.status");
		GrammarDependencies dMissing = new GrammarDependencies(srcDir, libDir, missingOut,
			Collections.<String>emptyList(), st2, "cfg", log);
		dMissing.analyze(Collections.singleton(gFile), Collections.<File>emptySet(), tool);
		dMissing.save();
		GrammarDependencies dMissingReload = new GrammarDependencies(srcDir, libDir, missingOut,
			Collections.<String>emptyList(), st2, "cfg", log);
		assertTrue(missingOut.delete());
		assertTrue(dMissingReload.pruneStaleOutputs(gFile, Collections.singleton("out:x.java")).isEmpty());

		// Different outputDirectory -> isSameOutputDirectory() false (L320)
		File otherOut = tmp.newFolder("otherOut");
		GrammarDependencies dOther = new GrammarDependencies(srcDir, libDir, otherOut,
			Collections.<String>emptyList(), statusFile, "cfg-1", log);
		assertTrue(dOther.snapshotRelativeOutputs(gFile).isEmpty());
	}

	@Test
	public void testGrammarDependenciesEncodingPropertiesCacheAndGraphEdges() throws Exception {
		File srcDir = tmp.newFolder("src2");
		File libDir = tmp.newFolder("lib2");
		File outDir = tmp.newFolder("out2");
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool();

		// 1. Null outputDirectory, null libDirectory, and missing status parent dir
		File nestedStatus = new File(new File(tmp.getRoot(), "newParentDir"), "sub/deps.status");
		GrammarDependencies dNullOut = new GrammarDependencies(srcDir, null, null,
			Collections.<String>emptyList(), nestedStatus, "cfg", log);
		File gInSrc = writeFile(new File(srcDir, "S.g4"), "grammar S; s : 'a' ;");
		File externalDep = writeFile(new File(tmp.getRoot(), "Ext.g4"), "grammar Ext; e : 'e' ;");
		dNullOut.analyze(Collections.singleton(gInSrc), Collections.<File>emptySet(), tool);
		dNullOut.recordGeneratedOutput(gInSrc, new File(outDir, "SParser.java"));
		// Also test saving when parent dir doesn't exist yet (L353) and outputDirectory == null (L360)
		dNullOut.save();
		assertTrue(nestedStatus.isFile());

		// Private helper edge coverage: encode/decodeDependencyFile, encode/resolveRecordedOutput, sha256HexCached, explore, addTokenVocabEdges
		GrammarDependencies dFull = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), null, "cfg", log);
		File gInLib = writeFile(new File(libDir, "L.g4"), "grammar L; l : 'l' ;");
		Method encDep = GrammarDependencies.class.getDeclaredMethod("encodeDependencyFile", File.class);
		Method decDep = GrammarDependencies.class.getDeclaredMethod("decodeDependencyFile", String.class);
		Method encOut = GrammarDependencies.class.getDeclaredMethod("encodeOutputPath", File.class);
		Method resOut = GrammarDependencies.class.getDeclaredMethod("resolveRecordedOutput", String.class);
		Method shaCached = GrammarDependencies.class.getDeclaredMethod("sha256HexCached", File.class);
		Method explore = GrammarDependencies.class.getDeclaredMethod("explore", String.class, java.util.Collection.class, Set.class);
		Method addTokVocab = GrammarDependencies.class.getDeclaredMethod("addTokenVocabEdges", GrammarRootAST.class, File.class);
		encDep.setAccessible(true);
		decDep.setAccessible(true);
		encOut.setAccessible(true);
		resOut.setAccessible(true);
		shaCached.setAccessible(true);
		explore.setAccessible(true);
		addTokVocab.setAccessible(true);

		assertTrue(((String) encDep.invoke(dFull, gInLib)).startsWith("lib:"));
		assertTrue(((String) encDep.invoke(dFull, gInSrc)).startsWith("src:"));
		assertTrue(((String) encDep.invoke(dFull, externalDep)).startsWith("abs:"));
		assertTrue(((String) encDep.invoke(dNullOut, externalDep)).startsWith("abs:"));

		assertEquals(gInLib.getCanonicalFile(), ((File) decDep.invoke(dFull, "lib:L.g4")).getCanonicalFile());
		assertEquals(gInSrc.getCanonicalFile(), ((File) decDep.invoke(dFull, "src:S.g4")).getCanonicalFile());
		assertEquals(externalDep.getAbsolutePath(), ((File) decDep.invoke(dFull, "abs:" + externalDep.getAbsolutePath())).getPath());
		assertEquals("bare.g4", ((File) decDep.invoke(dFull, "bare.g4")).getPath());
		// lib: when libDirectory == null falls through to bare File (L706, L715)
		assertEquals("lib:L.g4", ((File) decDep.invoke(dNullOut, "lib:L.g4")).getPath());

		assertTrue(((String) encOut.invoke(dNullOut, new File(outDir, "X.java"))).startsWith("abs:"));
		assertEquals("rel.java", ((File) resOut.invoke(dNullOut, "rel.java")).getPath());
		assertEquals(new File(outDir, "rel.java").getCanonicalFile(),
			((File) resOut.invoke(dFull, "rel.java")).getCanonicalFile());

		// sha256HexCached: warm hit, mtime change, length change
		String h1 = (String) shaCached.invoke(dFull, gInSrc);
		String h2 = (String) shaCached.invoke(dFull, gInSrc);
		assertEquals(h1, h2);
		assertTrue(gInSrc.setLastModified(gInSrc.lastModified() + 5000L));
		assertEquals(h1, shaCached.invoke(dFull, gInSrc));
		writeFile(gInSrc, "grammar S; s : 'a' 'b' ;");
		assertFalse(h1.equals(shaCached.invoke(dFull, gInSrc)));

		// isGrammarChanged & hasGrammarRecord edge branches
		File missingG = new File(srcDir, "DoesNotExist.g4");
		assertFalse(dFull.hasGrammarRecord(missingG));
		assertTrue(dFull.isGrammarChanged(missingG));
		dFull.analyze(Collections.singleton(gInSrc), Collections.<File>emptySet(), tool);
		assertTrue(dFull.hasGrammarRecord(gInSrc));
		assertFalse(dFull.isGrammarChanged(gInSrc));

		// explore(unknownNode) returns cleanly (L536-537)
		List<String> res = new ArrayList<String>();
		explore.invoke(dFull, "NoSuchNode.g4", res, new LinkedHashSet<String>());
		assertTrue(res.isEmpty());

		// addTokenVocabEdges with non-ASSIGN child inside OPTIONS (L571-572)
		GrammarRootAST fakeRoot = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "grammar"), new org.antlr.runtime.CommonTokenStream());
		GrammarAST optsNode = new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS"));
		optsNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notAnAssign")));
		fakeRoot.addChild(optsNode);
		addTokVocab.invoke(dFull, fakeRoot, gInSrc);
		assertTrue("Non-ASSIGN option must not register any dependency edges", dFull.findUsages("S.g4").isEmpty());

		// Malformed status properties: missing dep sha256, missing usage entry, missing grammar sha256, empty output entry
		int warnsBeforeBad1 = log.warns.size();
		File badStatus1 = writeFile(new File(tmp.getRoot(), "bad1.status"),
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:S.g4\n");
		GrammarDependencies dBad1 = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), badStatus1, "abc", log);
		assertFalse("Corrupt dep status must discard records", dBad1.hasGrammarRecord(gInSrc));
		assertEquals("Corrupt dep status must log warning", warnsBeforeBad1 + 1, log.warns.size());

		File badStatus2 = writeFile(new File(tmp.getRoot(), "bad2.status"),
			"format.version=2\nconfig.sha256=abc\ndep.count=1\ndep.0.file=src:S.g4\ndep.0.sha256=123\ndep.0.usages.count=1\n" +
			"grammar.count=1\ngrammar.0.path=S.g4\ngrammar.0.sha256=123\ngrammar.0.outputs.count=2\ngrammar.0.outputs.0=\ngrammar.0.outputs.1=out:S.java\n");
		GrammarDependencies dPartial = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), badStatus2, "abc", log);
		assertEquals(1, dPartial.getExpectedOutputsForTest(gInSrc).size());

		int warnsBeforeBad3 = log.warns.size();
		File badStatus3 = writeFile(new File(tmp.getRoot(), "bad3.status"),
			"format.version=2\nconfig.sha256=abc\ngrammar.count=1\ngrammar.0.path=S.g4\n");
		GrammarDependencies dBad3 = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), badStatus3, "abc", log);
		assertFalse("Corrupt grammar status must discard records", dBad3.hasGrammarRecord(gInSrc));
		assertEquals("Corrupt grammar status must log warning", warnsBeforeBad3 + 1, log.warns.size());
	}

	@Test
	public void testHelpMojoAllXmlFormatsDeprecationsErrorsAndExpressions() throws Exception {
		// 1. Real plugin-help.xml with isInfoEnabled == false (L156 false branch) and goal == "" (L145)
		CapturingLog silentLog = new CapturingLog(false);
		HelpMojo quietHelp = new HelpMojo();
		quietHelp.setLog(silentLog);
		setField(quietHelp, "goal", "");
		quietHelp.execute();
		assertTrue(silentLog.infos.isEmpty());

		// 2. Synthetic plugin-help.xml via subclass ClassLoader (executes instrumented HelpMojo class directly!)
		// Case A: Missing plugin-help.xml -> MojoExecutionException (L71-73)
		HelpMojo missingHelp = instantiateHelpMojoWithResource(null, false);
		missingHelp.setLog(new CapturingLog());
		try {
			missingHelp.execute();
			fail("Expected MojoExecutionException when plugin-help.xml is missing");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Could not find plugin descriptor"));
		}

		// Case B: IOException while reading stream -> MojoExecutionException (L79-81)
		HelpMojo ioErrHelp = instantiateHelpMojoWithResource(null, true);
		ioErrHelp.setLog(new CapturingLog());
		try {
			ioErrHelp.execute();
			fail("Expected MojoExecutionException on IOException");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("simulated-io"));
		}

		// Case C: Malformed XML -> SAXException caught (L87-89)
		HelpMojo badXmlHelp = instantiateHelpMojoWithResource("<plugin><broken>", false);
		badXmlHelp.setLog(new CapturingLog());
		java.io.PrintStream prevErr = System.err;
		System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream()));
		try {
			badXmlHelp.execute();
			fail("Expected MojoExecutionException on SAXException");
		}
		catch (MojoExecutionException expected) {
			assertTrue("Expected SAXException cause, got " + expected.getCause(),
				expected.getCause() instanceof org.xml.sax.SAXException);
		}
		finally {
			System.setErr(prevErr);
		}

		// Case D: Single goal with name containing id, deprecated goal + detail=true & description,
		//         deprecated parameter, required=true, empty description, expression edge cases
		String richXml =
			"<plugin>" +
			"  <name>MyPlugin g:a:1.0</name>" +
			"  <description>Plugin desc</description>" +
			"  <groupId>g</groupId>" +
			"  <artifactId>a</artifactId>" +
			"  <version>1.0</version>" +
			"  <goalPrefix>gp</goalPrefix>" +
			"  <mojos>" +
			"    <mojo>" +
			"      <goal>legacy</goal>" +
			"      <description>Legacy desc</description>" +
			"      <deprecated>Use modern goal instead</deprecated>" +
			"      <configuration>" +
			"        <p1 default-value=\"def\">${my.prop}</p1>" +
			"        <p2>plainExpr</p2>" +
			"      </configuration>" +
			"      <parameters>" +
			"        <parameter>" +
			"          <name>p1</name>" +
			"          <description>Param one desc</description>" +
			"          <deprecated>Old param</deprecated>" +
			"          <required>true</required>" +
			"        </parameter>" +
			"        <parameter>" +
			"          <name>p2</name>" +
			"          <description></description>" +
			"          <required>false</required>" +
			"        </parameter>" +
			"      </parameters>" +
			"    </mojo>" +
			"  </mojos>" +
			"</plugin>";
		CapturingLog richLog = new CapturingLog();
		HelpMojo richHelp = instantiateHelpMojoWithResource(richXml, false);
		richHelp.setLog(richLog);
		setField(richHelp, "detail", true);
		richHelp.execute();
		String richOut = join(richLog.infos);
		assertTrue(richOut.contains("MyPlugin g:a:1.0"));
		assertTrue(richOut.contains("This plugin has 1 goal:"));
		assertTrue(richOut.contains("Deprecated. Use modern goal instead"));
		assertTrue(richOut.contains("Legacy desc"));
		assertTrue(richOut.contains("Deprecated. Old param"));
		assertTrue(richOut.contains("Required: Yes"));
		assertTrue(richOut.contains("User property: my.prop"));
		// Also run with detail=false on deprecated goal (hits L232 detail==false branch)
		CapturingLog richBriefLog = new CapturingLog();
		HelpMojo richBriefHelp = instantiateHelpMojoWithResource(richXml, false);
		richBriefHelp.setLog(richBriefLog);
		setField(richBriefHelp, "detail", false);
		richBriefHelp.execute();
		assertTrue(join(richBriefLog.infos).contains("Deprecated. Use modern goal instead"));

		// Case E: Empty plugin name -> falls back to id (L132), empty <deprecated> tags, goal with no description & no configuration
		String emptyNameXml =
			"<plugin>" +
			"  <name></name>" +
			"  <description>D</description>" +
			"  <groupId>g</groupId>" +
			"  <artifactId>a</artifactId>" +
			"  <version>2.0</version>" +
			"  <goalPrefix>gp</goalPrefix>" +
			"  <mojos>" +
			"    <mojo>" +
			"      <goal>bare</goal>" +
			"      <deprecated>Old bare</deprecated>" +
			"      <parameters>" +
			"        <parameter><name>x</name><description>dx</description><deprecated></deprecated><required>false</required></parameter>" +
			"      </parameters>" +
			"    </mojo>" +
			"    <mojo>" +
			"      <goal>nodesc</goal>" +
			"      <deprecated></deprecated>" +
			"      <parameters></parameters>" +
			"    </mojo>" +
			"  </mojos>" +
			"</plugin>";
		CapturingLog emptyNameLog = new CapturingLog();
		HelpMojo emptyNameHelp = instantiateHelpMojoWithResource(emptyNameXml, false);
		emptyNameHelp.setLog(emptyNameLog);
		setField(emptyNameHelp, "detail", true);
		emptyNameHelp.execute();
		String emptyOut = join(emptyNameLog.infos);
		assertTrue(emptyOut.contains("g:a:2.0"));
		assertTrue(emptyOut.contains("gp:bare"));
		assertTrue(emptyOut.contains("gp:nodesc"));

		// Case F: Missing required element (<mojos>) -> getSingleChild empty (L178-180)
		HelpMojo missingChild = instantiateHelpMojoWithResource("<plugin><name>n</name><version>1</version><groupId>g</groupId><artifactId>a</artifactId><description>d</description><goalPrefix>p</goalPrefix></plugin>", false);
		missingChild.setLog(new CapturingLog());
		try {
			missingChild.execute();
			fail("Expected MojoExecutionException for missing mojos");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Could not find mojos"));
		}

		// Case G: Duplicate required element (<name>) -> getSingleChild > 1 (L182-184)
		HelpMojo dupChild = instantiateHelpMojoWithResource("<plugin><name>a</name><name>b</name></plugin>", false);
		dupChild.setLog(new CapturingLog());
		try {
			dupChild.execute();
			fail("Expected MojoExecutionException for duplicate name");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Multiple name"));
		}

		// Case H: Duplicate optional element (<description> inside <mojo>) -> findSingleChild > 1 (L212-214)
		String dupOptXml =
			"<plugin><name>n</name><version>1</version><groupId>g</groupId><artifactId>a</artifactId>" +
			"<description>d</description><goalPrefix>p</goalPrefix><mojos><mojo><goal>g1</goal>" +
			"<description>d1</description><description>d2</description></mojo></mojos></plugin>";
		HelpMojo dupOpt = instantiateHelpMojoWithResource(dupOptXml, false);
		dupOpt.setLog(new CapturingLog());
		try {
			dupOpt.execute();
			fail("Expected MojoExecutionException for duplicate optional element");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Multiple description"));
		}

		// Direct reflection checks on static helpers (isNotEmpty, getPropertyFromExpression)
		Method isNotEmpty = HelpMojo.class.getDeclaredMethod("isNotEmpty", String.class);
		isNotEmpty.setAccessible(true);
		assertFalse((Boolean) isNotEmpty.invoke(null, new Object[]{null}));
		assertFalse((Boolean) isNotEmpty.invoke(null, ""));
		assertTrue((Boolean) isNotEmpty.invoke(null, "a"));

		Method getProp = HelpMojo.class.getDeclaredMethod("getPropertyFromExpression", String.class);
		getProp.setAccessible(true);
		assertEquals(null, getProp.invoke(null, new Object[]{null}));
		assertEquals(null, getProp.invoke(null, "plain"));
		assertEquals(null, getProp.invoke(null, "${unclosed"));
		assertEquals(null, getProp.invoke(null, "${a}${b}"));
		assertEquals("ok.prop", getProp.invoke(null, "${ok.prop}"));
	}

	@Test
	public void testAntlr4MojoPrivateOverloadsCustomToolAndMojoUtilsEmptyFile() throws Exception {
		// 1. MojoUtils.checksum on empty 0-byte file vs non-empty file (L37 false branch)
		File emptyFile = tmp.newFile("empty.g4");
		String emptyHash = MojoUtils.sha256Hex("");
		assertEquals(emptyHash, MojoUtils.sha256Hex(emptyFile));
		assertEquals(32, MojoUtils.checksum(emptyFile).length);

		// 2. Antlr4Mojo private methods: createToolInstance 3-arg overload (L371), getCommandArguments,
		//    computeConfigFingerprint with empty/non-empty arguments & options, CustomTool null/error branches
		File srcDir = tmp.newFolder("mojoSrc");
		File outDir = tmp.newFolder("mojoOut");
		File gFile = writeFile(new File(srcDir, "M.g4"), "grammar M; s : 'a' ;");
		File badGFile = writeFile(new File(srcDir, "Bad.g4"), "grammar Bad; s : ;;;");

		Antlr4Mojo mojo = new Antlr4Mojo();
		org.apache.maven.project.MavenProject proj = new org.apache.maven.project.MavenProject();
		proj.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", proj);
		setField(mojo, "sourceDirectory", srcDir);
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "libDirectory", new File(tmp.getRoot(), "nonexistentLib"));
		setField(mojo, "inputEncoding", "");
		setField(mojo, "outputEncoding", "UTF-8");
		setField(mojo, "arguments", Collections.<String>emptyList());
		setField(mojo, "options", Collections.<String, String>emptyMap());
		CapturingLog log = new CapturingLog();
		mojo.setLog(log);

		Method getCmdArgs = Antlr4Mojo.class.getDeclaredMethod("getCommandArguments");
		getCmdArgs.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> argsEmpty = (List<String>) getCmdArgs.invoke(mojo);
		assertFalse(argsEmpty.contains("-lib"));
		assertFalse(argsEmpty.contains("-encoding"));

		Method compFp = Antlr4Mojo.class.getDeclaredMethod("computeConfigFingerprint");
		compFp.setAccessible(true);
		String fp1 = (String) compFp.invoke(mojo);
		assertEquals(64, fp1.length());

		setField(mojo, "arguments", Collections.singletonList("-Xexact-output-dir"));
		Map<String, String> opts = new LinkedHashMap<String, String>();
		opts.put("superClass", "MyParser");
		setField(mojo, "options", opts);
		String fp2 = (String) compFp.invoke(mojo);
		assertFalse(fp1.equals(fp2));

		// 3-arg createToolInstance overload (L371) and 4-arg createToolInstance for CustomTool edge paths
		setField(mojo, "buildContext", new org.sonatype.plexus.build.incremental.DefaultBuildContext());
		List<String> validArgs = java.util.Arrays.asList("-o", outDir.getAbsolutePath());
		Method createTool3 = Antlr4Mojo.class.getDeclaredMethod(
			"createToolInstance", List.class, GrammarDependencies.class, Log.class);
		createTool3.setAccessible(true);
		Tool tool3 = (Tool) createTool3.invoke(mojo, validArgs, null, log);
		assertNotNull(tool3);

		Method createTool4 = Antlr4Mojo.class.getDeclaredMethod(
			"createToolInstance", List.class, GrammarDependencies.class, Map.class, Log.class);
		createTool4.setAccessible(true);

		// (a) null cache & null dependencies
		Tool ctNull = (Tool) createTool4.invoke(mojo, validArgs, null, null, log);
		assertNotNull(ctNull.parseGrammar(gFile.getAbsolutePath()));
		Grammar gObj = ctNull.createGrammar(ctNull.parseGrammarFromString("grammar M; s : 'a' ;"));
		gObj.fileName = gFile.getAbsolutePath();
		try (Writer w = ctNull.getOutputFileWriter(gObj, "MOut.java")) {
			w.write("// ok");
		}
		assertTrue(new File(outDir, "MOut.java").isFile());

		// (b) active cache with capturing + error AST (does not cache broken AST)
		Map<String, GrammarRootAST> astCache = new HashMap<String, GrammarRootAST>();
		Tool ctCached = (Tool) createTool4.invoke(mojo, validArgs, null, astCache, log);
		ctCached.removeListeners();
		ctCached.addListener(new org.antlr.v4.tool.ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(org.antlr.v4.tool.ANTLRMessage msg) { }
			@Override public void warning(org.antlr.v4.tool.ANTLRMessage msg) { }
		});
		Method setCap = ctCached.getClass().getDeclaredMethod("setCapturingParsedAsts", boolean.class);
		setCap.setAccessible(true);
		setCap.invoke(ctCached, Boolean.TRUE);
		GrammarRootAST okAst = ctCached.parseGrammar(gFile.getAbsolutePath());
		assertNotNull(okAst);
		assertEquals(1, astCache.size());
		// Second parse returns cached AST
		assertNotNull(ctCached.parseGrammar(gFile.getAbsolutePath()));
		// Broken grammar has errors -> not added to astCache
		ctCached.parseGrammar(badGFile.getAbsolutePath());
		assertEquals(1, astCache.size());
	}

	/** Public static subclass whose compiled bytes are loaded in a child-first ClassLoader to override plugin-help.xml. */
	public static class HelpMojoChildStub extends HelpMojo {
	}

	/**
	 * Loads {@link HelpMojoChildStub} in a child-first {@link ClassLoader} whose
	 * {@code getResourceAsStream} serves synthetic XML (or missing / IO-failing
	 * stream) while executing the original instrumented {@link HelpMojo} bytecode.
	 */
	private static HelpMojo instantiateHelpMojoWithResource(final String xmlContent, final boolean failIo) throws Exception {
		final String subName = HelpMojoChildStub.class.getName();
		final String classResource = "/" + subName.replace('.', '/') + ".class";
		final byte[] bytecode = readResourceBytes(classResource);

		ClassLoader cl = new ClassLoader(HelpMojo.class.getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (subName.equals(name)) {
					Class<?> defined = findLoadedClass(name);
					if (defined == null) {
						defined = defineClass(name, bytecode, 0, bytecode.length);
					}
					if (resolve) {
						resolveClass(defined);
					}
					return defined;
				}
				return super.loadClass(name, resolve);
			}

			@Override
			public InputStream getResourceAsStream(String name) {
				if (name.endsWith("plugin-help.xml")) {
					if (failIo) {
						return new InputStream() {
							@Override public int read() throws IOException { throw new IOException("simulated-io"); }
						};
					}
					if (xmlContent == null) {
						return null;
					}
					return new ByteArrayInputStream(xmlContent.getBytes(StandardCharsets.UTF_8));
				}
				return super.getResourceAsStream(name);
			}
		};
		Class<?> subClass = cl.loadClass(subName);
		return (HelpMojo) subClass.getDeclaredConstructor().newInstance();
	}

	private static byte[] readResourceBytes(String resourcePath) throws IOException {
		try (InputStream in = TestCovIter1MojoCoverage.class.getResourceAsStream(resourcePath)) {
			assertNotNull("Could not locate compiled class resource " + resourcePath, in);
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[1024];
			int n;
			while ((n = in.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		}
	}

	private static File writeFile(File file, String content) throws IOException {
		File parent = file.getParentFile();
		if (parent != null && !parent.exists()) {
			assertTrue(parent.mkdirs());
		}
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Class<?> cur = target.getClass();
		while (cur != null) {
			try {
				Field field = cur.getDeclaredField(name);
				field.setAccessible(true);
				field.set(target, value);
				return;
			}
			catch (NoSuchFieldException ignored) {
				cur = cur.getSuperclass();
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static String join(List<String> lines) {
		StringBuilder sb = new StringBuilder();
		for (String line : lines) {
			sb.append(line).append('\n');
		}
		return sb.toString();
	}

	private static final class CapturingLog implements Log {
		final boolean infoEnabled;
		final List<String> infos = new ArrayList<String>();
		final List<String> warns = new ArrayList<String>();
		final List<String> errors = new ArrayList<String>();

		CapturingLog() {
			this(true);
		}

		CapturingLog(boolean infoEnabled) {
			this.infoEnabled = infoEnabled;
		}

		@Override public boolean isDebugEnabled() { return true; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return infoEnabled; }
		@Override public void info(CharSequence content) { infos.add(String.valueOf(content)); }
		@Override public void info(CharSequence content, Throwable error) { infos.add(String.valueOf(content)); }
		@Override public void info(Throwable error) { infos.add(String.valueOf(error)); }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { warns.add(String.valueOf(content)); }
		@Override public void warn(CharSequence content, Throwable error) { warns.add(String.valueOf(content)); }
		@Override public void warn(Throwable error) { warns.add(String.valueOf(error)); }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { errors.add(String.valueOf(content)); }
		@Override public void error(CharSequence content, Throwable error) { errors.add(String.valueOf(content)); }
		@Override public void error(Throwable error) { errors.add(String.valueOf(error)); }
	}
}
