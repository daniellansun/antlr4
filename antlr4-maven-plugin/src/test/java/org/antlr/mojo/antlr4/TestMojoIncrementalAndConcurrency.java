/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.antlr.mojo.antlr4.MojoTestSupport.CapturingLog;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;

import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.takari.maven.testing.TestMavenRuntime.newParameter;
import static org.antlr.mojo.antlr4.MojoTestSupport.copyTree;
import static org.antlr.mojo.antlr4.MojoTestSupport.deleteTree;
import static org.antlr.mojo.antlr4.MojoTestSupport.loadProperties;
import static org.antlr.mojo.antlr4.MojoTestSupport.readResourceBytes;
import static org.antlr.mojo.antlr4.MojoTestSupport.readUtf8;
import static org.antlr.mojo.antlr4.MojoTestSupport.withFileSuffix;
import static org.antlr.mojo.antlr4.MojoTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Integration tests for {@link Antlr4Mojo} incremental SHA-256 build state,
 * {@code <splitParser>} stale-output cleanup, first-class CLI parameter
 * bindings, immutable {@code excludes} handling, and parallel thread safety.
 */
public class TestMojoIncrementalAndConcurrency {

	@Rule public final TestResources resources = new TestResources();
	@Rule public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void testPluginDescriptorDeclaresThreadSafeAndSplitParser() throws Exception {
		String xml = new String(readResourceBytes(Antlr4Mojo.class, "/META-INF/maven/plugin.xml"), StandardCharsets.UTF_8);
		assertTrue(xml.contains("<threadSafe>true</threadSafe>") && xml.contains("<name>splitParser</name>"));
		assertTrue(xml.contains("${antlr4.inputEncoding}") && xml.contains("${antlr4.outputEncoding}"));
		assertTrue(xml.contains("${project.basedir}/src/main/antlr4")
			&& xml.contains("${project.basedir}/src/main/antlr4/imports"));
		assertTrue(xml.contains("default-value=\"${project}\""));
		assertFalse(xml.contains("${basedir}"));
	}

	@Test
	public void testSha256PlainPropertiesStateConfigAndMissingOutputInvalidation() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
		File genParser = new File(genDir, "SimpleParser.java");
		File genVisitor = new File(genDir, "SimpleParserVisitor.java");
		File statusDir = new File(baseDir, "target/maven-status/antlr4");
		File propsStatus = new File(statusDir, "dependencies.properties");

		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		MojoExecution exec = maven.newMojoExecution("antlr4");

		// Initial run writes plain UTF-8 properties (never legacy .ser)
		maven.executeMojo(session, project, exec);
		assertTrue(genParser.isFile() && !genVisitor.exists() && propsStatus.isFile());
		assertFalse(new File(statusDir, "dependencies.ser").exists());
		Properties saved = loadProperties(propsStatus);
		assertEquals("2", saved.getProperty("format.version"));
		assertEquals(64, saved.getProperty("config.sha256", "").length());
		assertTrue(Integer.parseInt(saved.getProperty("grammar.count", "0")) >= 1);

		// Backdate output so a sub-second spurious rebuild cannot match the saved mtime
		assertTrue(genParser.setLastModified(genParser.lastModified() - 10_000L));
		long origMtime = genParser.lastModified();
		maven.executeMojo(session, project, exec);
		assertEquals(origMtime, genParser.lastModified());
		assertTrue(genParser.delete());
		maven.executeMojo(session, project, exec);
		assertTrue(genParser.isFile());

		// Config fingerprint flip (visitor=true); corrupt binary status recovers cleanly
		MojoExecution visitorExec = maven.newMojoExecution("antlr4", newParameter("visitor", "true"));
		maven.executeMojo(session, project, visitorExec);
		assertTrue(genVisitor.isFile());

		Files.write(propsStatus.toPath(), new byte[]{(byte) 0xAC, (byte) 0xED, 0x00, 0x05, 0x73, 0x72});
		assertTrue(genParser.delete());
		CapturingLog corruptLog = new CapturingLog(false, true);
		Antlr4Mojo corruptMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, visitorExec);
		corruptMojo.setLog(corruptLog);
		corruptMojo.execute();
		assertTrue(genParser.isFile());
		assertEquals(1, corruptLog.countWarnContaining("Could not load grammar dependency status information"));
		assertEquals(1, corruptLog.countWarnContaining("MalformedInputException"));
	}

	@Test
	public void testFirstClassParametersImmutableExcludesAndDebugOptions() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);

		Xpp3Dom options = new Xpp3Dom("options");
		options.addChild(newParameter("language", "Java"));
		maven.executeMojo(session, project, maven.newMojoExecution("antlr4",
			newParameter("exactOutputDir", "true"), newParameter("messageFormat", "gnu"),
			newParameter("longMessages", "true"), newParameter("atn", "true"),
			newParameter("listener", "false"), options));
		assertTrue(new File(baseDir, "target/generated-sources/antlr4/SimpleParser.java").isFile());

		Antlr4Mojo immutMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4"));
		Set<String> immutableExcludes = Collections.unmodifiableSet(Collections.singleton("**/ignored/**"));
		immutMojo.excludes = immutableExcludes;
		immutMojo.execute();
		assertEquals(1, immutableExcludes.size());
		assertFalse(immutableExcludes.contains("imports/**"));

		Antlr4Mojo dbgMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4",
			newParameter("forceATN", "true"), newParameter("treatWarningsAsErrors", "true"),
			newParameter("messageFormat", "   ")));
		dbgMojo.setLog(new CapturingLog(true, true));
		dbgMojo.excludes = null;
		dbgMojo.includes = null;
		Map<String, String> optsWithNull = new HashMap<String, String>();
		optsWithNull.put(null, "ignored");
		optsWithNull.put("language", "Java");
		dbgMojo.options = optsWithNull;
		dbgMojo.execute();
	}

	@Test
	public void testSplitParserIncrementalLifecycleAndStaleOutputCleanup() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
		File parserFile = new File(genDir, "SimpleParser.java");
		File contextsFile = new File(genDir, "SimpleParserContexts.java");
		File dfaFile = new File(genDir, "SimpleParserDFA.java");

		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		MojoExecution splitExec = maven.newMojoExecution("antlr4", newParameter("splitParser", "true"));
		MojoExecution monoExec = maven.newMojoExecution("antlr4", newParameter("splitParser", "false"));

		maven.executeMojo(session, project, splitExec);
		assertTrue(parserFile.isFile() && contextsFile.isFile() && dfaFile.isFile());
		assertTrue(readUtf8(parserFile).contains("SimpleParserDFA._ATN"));

		long backdated = System.currentTimeMillis() - 10_000L;
		assertTrue(parserFile.setLastModified(backdated) && dfaFile.setLastModified(backdated));
		long pMtime = parserFile.lastModified(), dMtime = dfaFile.lastModified();
		maven.executeMojo(session, project, splitExec);
		assertEquals(pMtime, parserFile.lastModified());
		assertEquals(dMtime, dfaFile.lastModified());

		assertTrue(dfaFile.delete());
		maven.executeMojo(session, project, splitExec);
		assertTrue(dfaFile.isFile());

		maven.executeMojo(session, project, monoExec);
		assertTrue(parserFile.isFile() && !contextsFile.exists() && !dfaFile.exists());
		String monoSrc = readUtf8(parserFile);
		assertTrue(!monoSrc.contains("SimpleParserDFA") && monoSrc.contains("public static final String _serializedATN"));

		maven.executeMojo(session, project, splitExec);
		assertTrue(parserFile.isFile() && contextsFile.isFile() && dfaFile.isFile());
	}

	@Test
	public void testStaleCleanupNeverDeletesExternalAbsFilesOrWorkingOutputsOnToolFailure() throws Throwable {
		File baseDir = resources.getBasedir("importTokens");
		File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
		final File contextsFile = new File(genDir, "SimpleParserContexts.java");
		final File dfaFile = new File(genDir, "SimpleParserDFA.java");
		File statusFile = new File(baseDir, "target/maven-status/antlr4/dependencies.properties");
		File outsideFile = writeUtf8(new File(baseDir, "target/outside-victim.java"), "// must never be deleted\n");

		final MavenProject project = maven.readMavenProject(baseDir);
		final MavenSession session = maven.newMavenSession(project);
		MojoExecution splitExec = maven.newMojoExecution("antlr4", newParameter("splitParser", "true"));
		final MojoExecution monoExec = maven.newMojoExecution("antlr4", newParameter("splitParser", "false"));

		maven.executeMojo(session, project, splitExec);
		Properties props = loadProperties(statusFile);
		int oCount = Integer.parseInt(props.getProperty("grammar.0.outputs.count"));
		props.setProperty("grammar.0.outputs." + oCount, "abs:" + outsideFile.getAbsolutePath());
		props.setProperty("grammar.0.outputs.count", Integer.toString(oCount + 1));
		try (BufferedWriter w = Files.newBufferedWriter(statusFile.toPath(), StandardCharsets.UTF_8)) {
			props.store(w, "injected abs ref");
		}

		maven.executeMojo(session, project, monoExec);
		assertTrue(outsideFile.isFile() && !contextsFile.exists() && !dfaFile.exists());

		maven.executeMojo(session, project, splitExec);
		withFileSuffix(new File(baseDir, "src/main/antlr4/test/SimpleParser.g4"), "\nbroken ::: ;", () -> {
			assertThrows(MojoExecutionException.class, () -> maven.executeMojo(session, project, monoExec));
			assertTrue(contextsFile.isFile() && dfaFile.isFile());
		});
	}

	@Test
	public void testConcurrentMojoExecutionWithAtnAndSplitParser() throws Exception {
		runConcurrentBuilds("atn", "_atn_thread", false);
		runConcurrentBuilds("splitParser", "_split_thread", true);
	}

	private void runConcurrentBuilds(final String paramName, String suffix, final boolean split) throws Exception {
		final int threads = 4;
		File template = resources.getBasedir("importsStandard");
		List<File> dirs = new ArrayList<File>(threads);
		for (int i = 0; i < threads; i++) {
			File copy = new File(template.getParentFile(), template.getName() + suffix + i);
			deleteTree(copy);
			copyTree(template, copy);
			dirs.add(copy);
		}
		// Configure each Antlr4Mojo sequentially on the test thread so we exercise concurrent
		// Antlr4Mojo.execute()/Tool/DOTGenerator/GrammarDependencies without racing inside
		// Takari's TestMavenRuntime Plexus container lookup.
		List<Antlr4Mojo> mojos = new ArrayList<Antlr4Mojo>(threads);
		for (File baseDir : dirs) {
			MavenProject project = maven.readMavenProject(baseDir);
			MavenSession session = maven.newMavenSession(project);
			MojoExecution exec = maven.newMojoExecution("antlr4", newParameter(paramName, "true"));
			mojos.add((Antlr4Mojo) maven.lookupConfiguredMojo(session, exec));
		}
		final CountDownLatch ready = new CountDownLatch(threads), start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<String>> futures = new ArrayList<Future<String>>();
			for (int i = 0; i < threads; i++) {
				final File baseDir = dirs.get(i);
				final Antlr4Mojo mojo = mojos.get(i);
				futures.add(pool.submit(() -> {
					ready.countDown();
					assertTrue("worker timed out waiting for start latch", start.await(30, TimeUnit.SECONDS));
					mojo.execute();
					File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
					File p = new File(genDir, "TestParser.java");
					assertTrue(p.isFile());
					String digest = MojoUtils.toHex(MojoUtils.checksum(p));
					if (split) {
						File c = new File(genDir, "TestParserContexts.java");
						File d = new File(genDir, "TestParserDFA.java");
						assertTrue(c.isFile() && d.isFile());
						digest += ":" + MojoUtils.toHex(MojoUtils.checksum(c))
							+ ":" + MojoUtils.toHex(MojoUtils.checksum(d));
					}
					return digest;
				}));
			}
			try {
				assertTrue("workers did not become ready", ready.await(30, TimeUnit.SECONDS));
			}
			finally {
				start.countDown();
			}
			String baseline = null;
			for (Future<String> f : futures) {
				String digest = f.get();
				assertTrue(digest.length() >= 64);
				if (baseline == null) baseline = digest;
				else assertEquals("Concurrent outputs must be bit-identical", baseline, digest);
			}
		}
		finally {
			start.countDown();
			pool.shutdownNow();
			assertTrue("worker pool did not terminate before cleanup", pool.awaitTermination(30, TimeUnit.SECONDS));
			for (File copy : dirs) deleteTree(copy);
		}
	}
}
