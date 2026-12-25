/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 branch-completion tests for {@link GrammarDependencies} and
 * {@link Antlr4Mojo}, covering digest cache length-mismatch, empty/null sha256
 * records, missing output keys, null directory encoding/decoding, multi-package
 * argument-set execution, and {@code CustomTool} edge branches.
 */
public class TestCovIter2MojoBranches {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testGrammarDependenciesRemainingBranches() throws Exception {
		File srcDir = tmp.newFolder("src");
		File libDir = tmp.newFolder("lib");
		File outDir = tmp.newFolder("out");
		File gFile = writeFile(new File(srcDir, "G.g4"), "grammar G; s : 'a' ;");
		CapturingLog log = new CapturingLog();

		// 1. sha256HexCached: same lastModified timestamp but DIFFERENT file length (L151 cached.length == length false branch!)
		GrammarDependencies deps = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), null, "cfg", log);
		Method shaCached = GrammarDependencies.class.getDeclaredMethod("sha256HexCached", File.class);
		shaCached.setAccessible(true);
		long origMtime = gFile.lastModified();
		String h1 = (String) shaCached.invoke(deps, gFile);
		writeFile(gFile, "grammar G; s : 'a' 'b' 'c' ;");
		assertTrue(gFile.setLastModified(origMtime));
		String h2 = (String) shaCached.invoke(deps, gFile);
		assertFalse("Changed file length with identical mtime must recompute SHA-256", h1.equals(h2));

		// 2. Empty grammar.0.sha256 & missing outputs.0 key in status file:
		//    - L677 (outRef == null)
		//    - L181 (!record.sha256.isEmpty() false)
		//    - L393 (rec.sha256.isEmpty() true skipped on save())
		File emptyShaStatus = writeFile(new File(tmp.getRoot(), "emptySha.status"),
			"format.version=2\nconfig.sha256=cfg\noutput.dir=" + outDir.getAbsolutePath() + "\n" +
			"grammar.count=1\ngrammar.0.path=G.g4\ngrammar.0.sha256=\ngrammar.0.outputs.count=1\n");
		GrammarDependencies dEmptySha = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), emptyShaStatus, "cfg", log);
		assertFalse("Empty sha256 record must not count as valid grammar record", dEmptySha.hasGrammarRecord(gFile));
		dEmptySha.save();
		String savedText = new String(Files.readAllBytes(emptyShaStatus.toPath()), StandardCharsets.UTF_8);
		assertTrue("Empty-sha256 grammar record must be omitted on save", savedText.contains("grammar.count=0"));

		// 3. isGrammarChanged when record exists with valid sha256, then grammarFile is deleted (L190 !grammarFile.exists())
		File delG = writeFile(new File(srcDir, "Del.g4"), "grammar Del; s : 'd' ;");
		deps.analyze(Collections.singleton(delG), Collections.<File>emptySet(), new Tool());
		assertTrue(deps.hasGrammarRecord(delG));
		assertTrue(delG.delete());
		assertTrue("Deleted grammar file must be treated as changed", deps.isGrammarChanged(delG));

		// 4. Null sourceDirectory, null libDirectory, null outputDirectory branches (L318, L699, L709, L730)
		GrammarDependencies dAllNull = new GrammarDependencies(null, null, null,
			Collections.<String>emptyList(), null, "cfg", log);
		assertTrue(dAllNull.snapshotRelativeOutputs(gFile).isEmpty());
		Method encDep = GrammarDependencies.class.getDeclaredMethod("encodeDependencyFile", File.class);
		Method decDep = GrammarDependencies.class.getDeclaredMethod("decodeDependencyFile", String.class);
		Method resOut = GrammarDependencies.class.getDeclaredMethod("resolveRecordedOutput", String.class);
		encDep.setAccessible(true);
		decDep.setAccessible(true);
		resOut.setAccessible(true);

		assertTrue(((String) encDep.invoke(dAllNull, gFile)).startsWith("abs:"));
		assertEquals("src:G.g4", ((File) decDep.invoke(dAllNull, "src:G.g4")).getPath());
		assertEquals("out:GParser.java", ((File) resOut.invoke(dAllNull, "out:GParser.java")).getPath());

		// 5. GrammarRecord with null sha256 exercises L181, L190, L393 null-sha256 branches directly
		Field recField = GrammarDependencies.class.getDeclaredField("grammarRecords");
		recField.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<String, Object> recs = (Map<String, Object>) recField.get(dEmptySha);
		Class<?> recCls = Class.forName("org.antlr.mojo.antlr4.GrammarDependencies$GrammarRecord");
		java.lang.reflect.Constructor<?> recCtor = recCls.getDeclaredConstructor(String.class);
		recCtor.setAccessible(true);
		recs.put("G.g4", recCtor.newInstance(new Object[]{null}));
		assertFalse(dEmptySha.hasGrammarRecord(gFile));
		assertTrue(dEmptySha.isGrammarChanged(gFile));
		dEmptySha.save();
	}

	@Test
	public void testAntlr4MojoRemainingBranchesAndCustomTool() throws Exception {
		File srcDir = tmp.newFolder("mSrc");
		File libDir = tmp.newFolder("mLib");
		File outDir = tmp.newFolder("mOut");
		File statusDir = tmp.newFolder("mStatus");
		File subA = new File(srcDir, "pkg/a/GA.g4");
		File subB = new File(srcDir, "pkg/b/GB.g4");
		writeFile(subA, "grammar GA; a : 'a' ;");
		writeFile(subB, "grammar GB; b : 'b' ;");

		CapturingLog log = new CapturingLog();
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "sourceDirectory", srcDir);
		setField(mojo, "libDirectory", libDir);
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "statusDirectory", statusDir);
		setField(mojo, "buildContext", new DefaultBuildContext());
		setField(mojo, "project", null); // L302 project == null branch!
		setField(mojo, "inputEncoding", null); // L416 inputEncoding == null branch!
		setField(mojo, "outputEncoding", "UTF-8");
		mojo.setLog(log);

		// 1. getCommandArguments with null libDirectory, existing libDirectory, null inputEncoding, non-empty inputEncoding (L412, L416)
		Method getCmdArgs = Antlr4Mojo.class.getDeclaredMethod("getCommandArguments");
		getCmdArgs.setAccessible(true);
		setField(mojo, "libDirectory", null);
		@SuppressWarnings("unchecked")
		List<String> argsNullLib = (List<String>) getCmdArgs.invoke(mojo);
		assertFalse(argsNullLib.contains("-lib"));
		assertFalse(argsNullLib.contains("-encoding"));

		setField(mojo, "libDirectory", libDir);
		setField(mojo, "inputEncoding", "UTF-8");
		@SuppressWarnings("unchecked")
		List<String> argsWithLibEnc = (List<String>) getCmdArgs.invoke(mojo);
		assertTrue(argsWithLibEnc.contains("-lib"));
		assertTrue(argsWithLibEnc.contains("-encoding"));

		// 2. execute() with 2 subdirectories (pkg/a and pkg/b) -> hits L350 !analyzed false & L604 !hasGrammarRecord
		MavenProject proj = new MavenProject();
		proj.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", proj);
		mojo.execute();
		assertTrue(new File(outDir, "pkg/a/GAParser.java").isFile());
		assertTrue(new File(outDir, "pkg/b/GBParser.java").isFile());

		// Also run execute() with explicit -package in arguments on nested subdirs (L521 !folderArgs.contains("-package") false!)
		File outDir2 = tmp.newFolder("mOut2");
		File statusDir2 = tmp.newFolder("mStatus2");
		setField(mojo, "outputDirectory", outDir2);
		setField(mojo, "statusDirectory", statusDir2);
		setField(mojo, "arguments", Arrays.asList("-package", "custom.override"));
		mojo.execute();
		assertTrue(new File(outDir2, "pkg/a/GAParser.java").isFile());

		// 3. Test project == null directly via execute() with empty sourceDirectory and addSourceRoot (L302 false)
		File emptySrc = tmp.newFolder("emptySrc");
		Antlr4Mojo noProjMojo = new Antlr4Mojo();
		setField(noProjMojo, "sourceDirectory", emptySrc);
		setField(noProjMojo, "libDirectory", libDir);
		setField(noProjMojo, "outputDirectory", outDir);
		setField(noProjMojo, "statusDirectory", statusDir);
		setField(noProjMojo, "project", null);
		setField(noProjMojo, "buildContext", new DefaultBuildContext());
		noProjMojo.setLog(log);
		noProjMojo.execute();
		assertTrue(outDir.isDirectory());

		// 4. CustomTool edge branches: inputDirectory == null (L690), fileName == null (L698), non-existent file returning null ast (L703)
		Method createTool4 = Antlr4Mojo.class.getDeclaredMethod(
			"createToolInstance", List.class, GrammarDependencies.class, Map.class, Log.class);
		createTool4.setAccessible(true);
		Map<String, GrammarRootAST> cache = new HashMap<String, GrammarRootAST>();
		Tool ct = (Tool) createTool4.invoke(mojo, Arrays.asList("-o", outDir.getAbsolutePath()), null, cache, log);
		ct.inputDirectory = null; // hits L690 inputDirectory == null -> uses toolSourceDirectory!
		ct.removeListeners();
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		ct.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Method setCap = ct.getClass().getDeclaredMethod("setCapturingParsedAsts", boolean.class);
		setCap.setAccessible(true);
		setCap.invoke(ct, Boolean.TRUE);
		// Seed cache via absolute path, then switch to read mode and clear inputDirectory so relative lookup uses toolSourceDirectory (L690)
		assertNotNull(ct.parseGrammar(subA.getAbsolutePath()));
		setCap.invoke(ct, Boolean.FALSE);
		ct.inputDirectory = null;
		assertNotNull(ct.parseGrammar("pkg/a/GA.g4"));
		// Non-existent file returns null ast -> hits L703 ast == null false branch
		setCap.invoke(ct, Boolean.TRUE);
		assertNull(ct.parseGrammar("pkg/a/DoesNotExist.g4"));
		assertFalse(errs.isEmpty());
		// Null filename bypasses cache (L698) and delegates to Tool.parseGrammar(null) -> NullPointerException
		try {
			ct.parseGrammar(null);
			org.junit.Assert.fail("Expected NullPointerException for null fileName");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		// 5. needsProcessing when !dependencies.hasGrammarRecord(grammarFile) directly (L604)
		GrammarDependencies freshDeps = new GrammarDependencies(srcDir, libDir, outDir,
			Collections.<String>emptyList(), null, "cfg", log);
		Method needsProc = Antlr4Mojo.class.getDeclaredMethod(
			"needsProcessing", File.class, GrammarDependencies.class, boolean.class);
		needsProc.setAccessible(true);
		assertTrue((Boolean) needsProc.invoke(mojo, subA, freshDeps, false));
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

	private static final class CapturingLog implements Log {
		@Override public boolean isDebugEnabled() { return false; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return false; }
		@Override public void info(CharSequence content) { }
		@Override public void info(CharSequence content, Throwable error) { }
		@Override public void info(Throwable error) { }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { }
		@Override public void warn(CharSequence content, Throwable error) { }
		@Override public void warn(Throwable error) { }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { }
		@Override public void error(CharSequence content, Throwable error) { }
		@Override public void error(Throwable error) { }
	}
}
