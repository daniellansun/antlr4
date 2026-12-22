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
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;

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
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for Chunk 8 {@code M5}: thread-safe parallel Maven builds, SHA-256
 * UTF-8 properties incremental state (zero {@code ObjectInputStream}), config
 * and missing-output invalidation, cyclic import cycle guards, immutable
 * {@code excludes} handling, and first-class CLI parameter bindings.
 */
public class TestChunk8MavenPluginIncrementalAndThreadSafety {
    @Rule
    public final TestResources resources = new TestResources();

    @Rule
    public final TestMavenRuntime maven = new TestMavenRuntime();

    @Test
    public void testPluginDescriptorDeclaresThreadSafeTrue() throws Exception {
        try (InputStream in = Antlr4Mojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            assertNotNull("Missing generated plugin.xml descriptor", in);
            byte[] buf = new byte[16384];
            int len = 0;
            int n;
            while ((n = in.read(buf, len, buf.length - len)) > 0) {
                len += n;
            }
            String xml = new String(buf, 0, len, StandardCharsets.UTF_8);
            assertTrue("Expected <threadSafe>true</threadSafe> in plugin.xml",
                xml.contains("<threadSafe>true</threadSafe>"));
        }
    }

    @Test
    public void testSha256PlainPropertiesStateConfigAndMissingOutputInvalidation() throws Exception {
        File baseDir = resources.getBasedir("importTokens");
        File generatedSources = new File(baseDir, "target/generated-sources/antlr4");
        File genParser = new File(generatedSources, "test/SimpleParser.java");
        File genVisitor = new File(generatedSources, "test/SimpleParserVisitor.java");
        File statusDir = new File(baseDir, "target/maven-status/antlr4");
        File propsStatus = new File(statusDir, "dependencies.properties");
        File legacySer = new File(statusDir, "dependencies.ser");

        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);
        MojoExecution exec = maven.newMojoExecution("antlr4");

        // 1st run: generates parser and plain UTF-8 SHA-256 properties file (never dependencies.ser)
        maven.executeMojo(session, project, exec);
        assertTrue(genParser.isFile());
        assertFalse(genVisitor.exists());
        assertTrue(propsStatus.isFile());
        assertFalse("Legacy dependencies.ser must not be created", legacySer.exists());

        Properties saved = new Properties();
        try (InputStream in = Files.newInputStream(propsStatus.toPath())) {
            saved.load(in);
        }
        assertEquals("2", saved.getProperty("format.version"));
        assertEquals(64, saved.getProperty("config.sha256", "").length());
        assertTrue(Integer.parseInt(saved.getProperty("grammar.count", "0")) >= 1);

        // 2nd run: true no-op skip (lastModified must remain identical)
        long origMtime = genParser.lastModified();
        maven.executeMojo(session, project, exec);
        assertEquals("Unchanged incremental build must skip regeneration", origMtime, genParser.lastModified());

        // 3rd run: deleting .java while leaving .tokens intact MUST trigger regeneration
        assertTrue(genParser.delete());
        assertFalse(genParser.exists());
        maven.executeMojo(session, project, exec);
        assertTrue("Deleted .java output must be regenerated", genParser.isFile());

        // 4th run: flipping visitor=true changes config fingerprint and triggers regeneration
        MojoExecution visitorExec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("visitor", "true"));
        maven.executeMojo(session, project, visitorExec);
        assertTrue("Config change (visitor=true) must generate SimpleVisitor.java", genVisitor.isFile());

        // 5th run: corrupt binary bytes in dependencies.properties (e.g. legacy .ser) recover gracefully
        Files.write(propsStatus.toPath(), new byte[] { (byte) 0xAC, (byte) 0xED, 0x00, 0x05, 0x73, 0x72 });
        assertTrue(genParser.delete());
        CapturingLog corruptLog = new CapturingLog(false);
        Antlr4Mojo corruptMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, visitorExec);
        corruptMojo.setLog(corruptLog);
        corruptMojo.execute();
        assertTrue("Corrupt status file must recover cleanly and regenerate", genParser.isFile());
        assertTrue("Expected warning for unreadable status file",
            corruptLog.countWarnContaining("Could not load grammar dependency status information") == 1);
        assertTrue("Expected MalformedInputException summary in warning",
            corruptLog.countWarnContaining("MalformedInputException") == 1);
    }

    @Test
    public void testFirstClassParametersExactOutputDirMessageFormatLongMessagesAndImmutableExcludes() throws Exception {
        File baseDir = resources.getBasedir("importTokens");
        File generatedSources = new File(baseDir, "target/generated-sources/antlr4");
        File exactParser = new File(generatedSources, "SimpleParser.java");

        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);
        Xpp3Dom options = new Xpp3Dom("options");
        options.addChild(TestMavenRuntime.newParameter("language", "Java"));

        MojoExecution exec = maven.newMojoExecution("antlr4",
            TestMavenRuntime.newParameter("exactOutputDir", "true"),
            TestMavenRuntime.newParameter("messageFormat", "gnu"),
            TestMavenRuntime.newParameter("longMessages", "true"),
            TestMavenRuntime.newParameter("atn", "true"),
            TestMavenRuntime.newParameter("listener", "false"),
            options);
        maven.executeMojo(session, project, exec);
        assertTrue("exactOutputDir=true must place SimpleParser.java directly in outputDirectory",
            exactParser.isFile());

        // Verify immutable excludes set is never mutated.
        Antlr4Mojo mojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4"));
        Set<String> immutableExcludes = Collections.unmodifiableSet(Collections.singleton("**/ignored/**"));
        mojo.excludes = immutableExcludes;
        mojo.execute();
        assertEquals(1, immutableExcludes.size());
        assertFalse(immutableExcludes.contains("imports/**"));
    }

    @Test
    public void testConcurrentMojoExecutionWithAtnDotGeneration() throws Exception {
        final int threads = 4;
        // TestResources.getBasedir(name) returns the SAME directory on every call within a test
        // method, so give each thread its own copy: concurrent executions must exercise shared
        // static Tool/ST state, not race on the same output files (a reader could hash a file
        // mid-rewrite and observe the empty-file digest).
        final File template = resources.getBasedir("importsStandard");
        final List<File> dirs = new ArrayList<File>(threads);
        for (int i = 0; i < threads; i++) {
            File copy = new File(template.getParentFile(), template.getName() + "_thread" + i);
            deleteRecursively(copy.toPath());
            copyRecursively(template.toPath(), copy.toPath());
            dirs.add(copy);
        }
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(threads);
        try {
            List<Future<byte[]>> futures = new ArrayList<Future<byte[]>>();
            for (int i = 0; i < threads; i++) {
                final File baseDir = dirs.get(i);
                futures.add(exec.submit(new Callable<byte[]>() {
                    @Override
                    public byte[] call() throws Exception {
                        MavenProject project = maven.readMavenProject(baseDir);
                        MavenSession session = maven.newMavenSession(project);
                        MojoExecution mojoExec = maven.newMojoExecution("antlr4",
                            TestMavenRuntime.newParameter("atn", "true"));
                        ready.countDown();
                        start.await();
                        maven.executeMojo(session, project, mojoExec);
                        File generated = new File(baseDir, "target/generated-sources/antlr4/test/TestParser.java");
                        assertTrue(generated.isFile());
                        return MojoUtils.checksum(generated);
                    }
                }));
            }
            ready.await();
            start.countDown();
            byte[] baseline = null;
            for (Future<byte[]> f : futures) {
                byte[] sum = f.get();
                assertEquals(32, sum.length); // SHA-256 = 32 bytes
                if (baseline == null) {
                    baseline = sum;
                }
                else {
                    assertEquals(MojoUtils.toHex(baseline), MojoUtils.toHex(sum));
                }
            }
        }
        finally {
            exec.shutdownNow();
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

    @Test
    public void testCyclicDependencyExploreTerminatesWithoutStackOverflow() throws Exception {
        File tmpDir = Files.createTempDirectory("antlr4-cycle-").toFile();
        try {
            GrammarDependencies deps = new GrammarDependencies(
                tmpDir, new File(tmpDir, "imports"), new File(tmpDir, "out"),
                Collections.<String>emptyList(), new File(tmpDir, "dependencies.properties"),
                "cfg", new CapturingLog(false));
            deps.addDependencyEdgeForTest("A.g4", "B.g4");
            deps.addDependencyEdgeForTest("B.g4", "C.g4");
            deps.addDependencyEdgeForTest("C.g4", "A.g4");
            deps.addDependencyEdgeForTest("A.g4", "C.g4");

            Collection<String> usages = deps.findUsages("A.g4");
            assertEquals(2, usages.size());
            assertTrue(usages.contains("B.g4"));
            assertTrue(usages.contains("C.g4"));
        }
        finally {
            tmpDir.delete();
        }
    }

    @Test
    public void testMojoUtilsSha256Vectors() throws Exception {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            MojoUtils.sha256Hex(""));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            MojoUtils.sha256Hex("abc"));
        File tmp = File.createTempFile("antlr4-sha256-", ".txt");
        try {
            Files.write(tmp.toPath(), "abc".getBytes(StandardCharsets.UTF_8));
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                MojoUtils.sha256Hex(tmp));
        }
        finally {
            tmp.delete();
        }
    }

    @Test
    public void testGrammarDependenciesStatusEdgeCasesAndLegacyConstructor() throws Exception {
        File tmpDir = Files.createTempDirectory("antlr4-dep-edges-").toFile();
        try {
            File srcDir = new File(tmpDir, "src");
            File libDir = new File(tmpDir, "imports");
            File outDir = new File(tmpDir, "out");
            assertTrue(srcDir.mkdirs());
            assertTrue(libDir.mkdirs());
            assertTrue(outDir.mkdirs());
            File gFile = new File(srcDir, "G.g4");
            File outFile = new File(outDir, "GParser.java");
            File extOut = new File(tmpDir, "External.java");
            Files.write(gFile.toPath(), "grammar G; s : 'a' ;".getBytes(StandardCharsets.UTF_8));
            Files.write(outFile.toPath(), "// out".getBytes(StandardCharsets.UTF_8));
            Files.write(extOut.toPath(), "// ext".getBytes(StandardCharsets.UTF_8));
            File status = new File(tmpDir, "status/dependencies.properties");
            CapturingLog log = new CapturingLog(false);

            // 5-arg legacy constructor + empty save is a safe no-op
            GrammarDependencies legacy = new GrammarDependencies(srcDir, libDir,
                Collections.singletonList("-package"), status, log);
            legacy.save();
            assertFalse(status.exists());
            assertTrue(legacy.isConfigChanged());
            assertFalse(legacy.hasGrammarRecord(gFile));
            assertTrue(legacy.isGrammarChanged(gFile));
            assertTrue(legacy.areExpectedOutputsMissing(gFile));
            legacy.clearGeneratedOutputs(gFile);
            legacy.recordGeneratedOutput(null, outFile);
            legacy.recordGeneratedOutput(gFile, null);
            legacy.recordGeneratedOutput(new File(tmpDir, "Outside.g4"), outFile);
            assertTrue(legacy.findUsages("Unknown.g4").isEmpty());

            // Incompatible format version, missing config.sha256, corrupt dep/grammar entries, negative/OOM counts, traversal
            assertTrue(status.getParentFile().mkdirs());
            Files.write(status.toPath(), "format.version=1\nconfig.sha256=abc\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            Files.write(status.toPath(), "format.version=2\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            Files.write(status.toPath(), "format.version=2\nconfig.sha256=abc\ndep.count=-1\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            // Poisoned OOM count must be rejected safely without throwing OutOfMemoryError
            Files.write(status.toPath(),
                ("format.version=2\nconfig.sha256=abc\ndep.count=1\n" +
                 "dep.0.file=src:G.g4\ndep.0.sha256=00\ndep.0.usages.count=2147483647\n").getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            // Path-traversal entries in dep or output prefixes must be rejected safely
            Files.write(status.toPath(),
                ("format.version=2\nconfig.sha256=abc\ndep.count=1\n" +
                 "dep.0.file=src:../External.java\ndep.0.sha256=00\ndep.0.usages.count=0\n").getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            Files.write(status.toPath(),
                ("format.version=2\nconfig.sha256=abc\ngrammar.count=1\n" +
                 "grammar.0.path=G.g4\ngrammar.0.sha256=00\ngrammar.0.outputs.count=1\n" +
                 "grammar.0.outputs.0=out:../External.java\n").getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            Files.write(status.toPath(), "format.version=2\nconfig.sha256=abc\ndep.count=1\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            Files.write(status.toPath(), "format.version=2\nconfig.sha256=abc\ngrammar.count=1\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new GrammarDependencies(srcDir, libDir, outDir, null, status, "abc", log).isConfigChanged());

            assertEquals("Expected all 6 corrupt status cases to log warnings",
                6, log.countWarnContaining("Corrupt grammar dependency status information"));

            // Valid properties with abs: output and plain output path
            String valid =
                "format.version=2\n" +
                "config.sha256=cfg1\n" +
                "dep.count=1\n" +
                "dep.0.file=abs:" + extOut.getAbsolutePath().replace("\\", "\\\\") + "\n" +
                "dep.0.sha256=" + MojoUtils.sha256Hex(extOut) + "\n" +
                "dep.0.usages.count=1\n" +
                "dep.0.usages.0=G.g4\n" +
                "grammar.count=1\n" +
                "grammar.0.path=G.g4\n" +
                "grammar.0.sha256=" + MojoUtils.sha256Hex(gFile) + "\n" +
                "grammar.0.outputs.count=3\n" +
                "grammar.0.outputs.0=out:GParser.java\n" +
                "grammar.0.outputs.1=abs:" + extOut.getAbsolutePath().replace("\\", "\\\\") + "\n" +
                "grammar.0.outputs.2=GParser.java\n";
            Files.write(status.toPath(), valid.getBytes(StandardCharsets.UTF_8));
            GrammarDependencies loaded = new GrammarDependencies(srcDir, libDir, outDir, null, status, "cfg1", log);
            assertFalse(loaded.isConfigChanged());
            assertTrue(loaded.hasGrammarRecord(gFile));
            assertFalse(loaded.isGrammarChanged(gFile));
            assertFalse(loaded.isDependencyChanged(gFile));
            assertFalse(loaded.areExpectedOutputsMissing(gFile));
            assertEquals(3, loaded.getExpectedOutputsForTest(gFile).size());
            loaded.recordGeneratedOutput(gFile, extOut);
            loaded.save();

            // Debug-enabled Mojo execution with null excludes/includes, null option key, and forceATN/treatWarningsAsErrors
            File baseDir = resources.getBasedir("importTokens");
            MavenProject project = maven.readMavenProject(baseDir);
            MavenSession session = maven.newMavenSession(project);
            Antlr4Mojo mojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4",
                TestMavenRuntime.newParameter("forceATN", "true"),
                TestMavenRuntime.newParameter("treatWarningsAsErrors", "true"),
                TestMavenRuntime.newParameter("messageFormat", "   ")));
            mojo.setLog(new CapturingLog(true));
            mojo.excludes = null;
            mojo.includes = null;
            java.util.Map<String, String> optsWithNull = new java.util.HashMap<String, String>();
            optsWithNull.put(null, "ignored");
            optsWithNull.put("language", "Java");
            mojo.options = optsWithNull;
            mojo.execute();
        }
        finally {
            deleteRecursively(tmpDir);
        }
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

    private static final class CapturingLog implements Log {
        private final boolean debugEnabled;
        private final List<String> warnings = new ArrayList<String>();

        CapturingLog(boolean debugEnabled) {
            this.debugEnabled = debugEnabled;
        }

        int countWarnContaining(String substring) {
            int count = 0;
            for (String msg : warnings) {
                if (msg != null && msg.contains(substring)) {
                    count++;
                }
            }
            return count;
        }

        @Override public boolean isDebugEnabled() { return debugEnabled; }
        @Override public void debug(CharSequence content) {}
        @Override public void debug(CharSequence content, Throwable error) {}
        @Override public void debug(Throwable error) {}
        @Override public boolean isInfoEnabled() { return true; }
        @Override public void info(CharSequence content) {}
        @Override public void info(CharSequence content, Throwable error) {}
        @Override public void info(Throwable error) {}
        @Override public boolean isWarnEnabled() { return true; }
        @Override public void warn(CharSequence content) { warnings.add(String.valueOf(content)); }
        @Override public void warn(CharSequence content, Throwable error) { warnings.add(content + ": " + error); }
        @Override public void warn(Throwable error) { warnings.add(String.valueOf(error)); }
        @Override public boolean isErrorEnabled() { return true; }
        @Override public void error(CharSequence content) {}
        @Override public void error(CharSequence content, Throwable error) {}
        @Override public void error(Throwable error) {}
    }
}
