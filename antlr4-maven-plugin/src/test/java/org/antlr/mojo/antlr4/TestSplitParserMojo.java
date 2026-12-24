/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests for {@code <splitParser>} ({@code U21}) in {@link Antlr4Mojo}:
 * plugin descriptor binding, incremental build no-op skip, missing split-file
 * invalidation, atomic real-path-contained stale split-file cleanup when toggling
 * {@code true -> false}, refusal to delete {@code abs:} external files or outputs
 * on failed Tool runs, and concurrent parallel execution determinism.
 */
public class TestSplitParserMojo {
    @Rule
    public final TestResources resources = new TestResources();

    @Rule
    public final TestMavenRuntime maven = new TestMavenRuntime();

    @Test
    public void testPluginDescriptorDeclaresSplitParserParameter() throws Exception {
        try (InputStream in = Antlr4Mojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            assertNotNull("Missing generated plugin.xml descriptor", in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            String xml = new String(out.toByteArray(), StandardCharsets.UTF_8);
            assertTrue("Expected <name>splitParser</name> in plugin.xml",
                xml.contains("<name>splitParser</name>"));
        }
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
        MojoExecution splitExec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("splitParser", "true"));
        MojoExecution monoExec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("splitParser", "false"));

        // 1. Initial splitParser=true run generates all 3 split parser files.
        maven.executeMojo(session, project, splitExec);
        assertTrue(parserFile.isFile());
        assertTrue(contextsFile.isFile());
        assertTrue(dfaFile.isFile());
        assertTrue(new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8)
            .contains("SimpleParserDFA._ATN"));

        // 2. Backdate mtimes by 10s so coarse filesystem granularity cannot mask regeneration.
        long backdated = System.currentTimeMillis() - 10_000L;
        assertTrue(parserFile.setLastModified(backdated));
        assertTrue(dfaFile.setLastModified(backdated));
        long parserMtime = parserFile.lastModified();
        long dfaMtime = dfaFile.lastModified();
        maven.executeMojo(session, project, splitExec);
        assertEquals(parserMtime, parserFile.lastModified());
        assertEquals(dfaMtime, dfaFile.lastModified());

        // 3. Deleting one split file (*DFA.java) triggers regeneration.
        assertTrue(dfaFile.delete());
        assertFalse(dfaFile.exists());
        maven.executeMojo(session, project, splitExec);
        assertTrue("Deleted SimpleParserDFA.java must be regenerated", dfaFile.isFile());

        // 4. Toggling splitParser=true -> false MUST delete stale *Contexts.java and *DFA.java.
        maven.executeMojo(session, project, monoExec);
        assertTrue(parserFile.isFile());
        assertFalse("Stale SimpleParserContexts.java must be deleted on config toggle", contextsFile.exists());
        assertFalse("Stale SimpleParserDFA.java must be deleted on config toggle", dfaFile.exists());
        String monoSrc = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
        assertFalse(monoSrc.contains("SimpleParserDFA"));
        assertTrue(monoSrc.contains("public static final String _serializedATN"));

        // 5. Toggling back false -> true regenerates all 3 split files.
        maven.executeMojo(session, project, splitExec);
        assertTrue(parserFile.isFile());
        assertTrue(contextsFile.isFile());
        assertTrue(dfaFile.isFile());
    }

    @Test
    public void testStaleCleanupNeverDeletesExternalAbsFilesOrWorkingOutputsOnToolFailure() throws Exception {
        File baseDir = resources.getBasedir("importTokens");
        File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
        File contextsFile = new File(genDir, "SimpleParserContexts.java");
        File dfaFile = new File(genDir, "SimpleParserDFA.java");
        File statusFile = new File(baseDir, "target/maven-status/antlr4/dependencies.properties");
        File outsideFile = new File(baseDir, "target/outside-victim.java");
        Files.createDirectories(outsideFile.getParentFile().toPath());
        Files.write(outsideFile.toPath(), "// must never be deleted\n".getBytes(StandardCharsets.UTF_8));

        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);
        MojoExecution splitExec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("splitParser", "true"));
        MojoExecution monoExec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("splitParser", "false"));

        // Generate split outputs first.
        maven.executeMojo(session, project, splitExec);
        assertTrue(contextsFile.isFile());
        assertTrue(dfaFile.isFile());

        // 1. Inject an abs: output ref pointing outside outputDirectory into dependencies.properties.
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(statusFile.toPath())) {
            props.load(in);
        }
        int oCount = Integer.parseInt(props.getProperty("grammar.0.outputs.count"));
        props.setProperty("grammar.0.outputs." + oCount, "abs:" + outsideFile.getAbsolutePath());
        props.setProperty("grammar.0.outputs.count", Integer.toString(oCount + 1));
        try (java.io.BufferedWriter w = Files.newBufferedWriter(statusFile.toPath(), StandardCharsets.UTF_8)) {
            props.store(w, "injected abs ref");
        }

        // Toggling splitParser=false must prune stale in-dir split files but NEVER delete outsideFile.
        maven.executeMojo(session, project, monoExec);
        assertTrue("External abs: file outside outputDirectory must NEVER be deleted", outsideFile.isFile());
        assertFalse(contextsFile.exists());
        assertFalse(dfaFile.exists());

        // 2. Regenerate split outputs, then introduce a syntax error in the grammar and toggle to false:
        //    atomic post-Tool cleanup must preserve existing working outputs when Tool fails!
        maven.executeMojo(session, project, splitExec);
        assertTrue(contextsFile.isFile());
        assertTrue(dfaFile.isFile());
        File grammarFile = new File(baseDir, "src/main/antlr4/test/SimpleParser.g4");
        byte[] origGrammar = Files.readAllBytes(grammarFile.toPath());
        try {
            Files.write(grammarFile.toPath(), "parser grammar SimpleParser; broken ::: ;".getBytes(StandardCharsets.UTF_8));
            try {
                maven.executeMojo(session, project, monoExec);
                fail("Expected MojoExecutionException on broken grammar");
            }
            catch (MojoExecutionException expected) {
                // expected
            }
            assertTrue("Existing contexts file must not be deleted when Tool fails", contextsFile.isFile());
            assertTrue("Existing DFA file must not be deleted when Tool fails", dfaFile.isFile());
        }
        finally {
            Files.write(grammarFile.toPath(), origGrammar);
        }
    }

    @Test
    public void testConcurrentSplitParserMojoExecution() throws Exception {
        final int threads = 4;
        final File template = resources.getBasedir("importsStandard");
        final List<File> dirs = new ArrayList<File>(threads);
        for (int i = 0; i < threads; i++) {
            File copy = new File(template.getParentFile(), template.getName() + "_split_thread" + i);
            deleteRecursively(copy.toPath());
            copyRecursively(template.toPath(), copy.toPath());
            dirs.add(copy);
        }
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<Future<String>>();
            for (int i = 0; i < threads; i++) {
                final File baseDir = dirs.get(i);
                futures.add(exec.submit(new Callable<String>() {
                    @Override
                    public String call() throws Exception {
                        MavenProject project = maven.readMavenProject(baseDir);
                        MavenSession session = maven.newMavenSession(project);
                        MojoExecution mojoExec = maven.newMojoExecution("antlr4",
                            TestMavenRuntime.newParameter("splitParser", "true"));
                        ready.countDown();
                        start.await();
                        maven.executeMojo(session, project, mojoExec);
                        File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
                        File p = new File(genDir, "TestParser.java");
                        File c = new File(genDir, "TestParserContexts.java");
                        File d = new File(genDir, "TestParserDFA.java");
                        assertTrue(p.isFile());
                        assertTrue(c.isFile());
                        assertTrue(d.isFile());
                        return MojoUtils.toHex(MojoUtils.checksum(p))
                            + ":" + MojoUtils.toHex(MojoUtils.checksum(c))
                            + ":" + MojoUtils.toHex(MojoUtils.checksum(d));
                    }
                }));
            }
            ready.await();
            start.countDown();
            String baseline = null;
            for (Future<String> f : futures) {
                String digest = f.get();
                if (baseline == null) {
                    baseline = digest;
                } else {
                    assertEquals("Concurrent splitParser outputs must be bit-identical", baseline, digest);
                }
            }
        }
        finally {
            exec.shutdownNow();
            for (File copy : dirs) {
                deleteRecursively(copy.toPath());
            }
        }
    }

    private static void copyRecursively(final Path source, final Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file).toString()), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
