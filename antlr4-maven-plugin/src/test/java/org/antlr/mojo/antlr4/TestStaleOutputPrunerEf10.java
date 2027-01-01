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
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.takari.maven.testing.TestMavenRuntime.newParameter;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for Wave 0 {@code EF10}: execution-scoped status files and
 * two-phase deleted-grammar stale output and phantom record pruning.
 */
public class TestStaleOutputPrunerEf10 {
    @Rule
    public final TestResources resources = new TestResources();

    @Rule
    public final TestMavenRuntime maven = new TestMavenRuntime();

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private static void writeText(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            assertTrue(parent.mkdirs());
        }
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void statusFileNameIsolatesNonDefaultAndHashesUnsafeIds() {
        assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(null));
        MojoDescriptor desc = new MojoDescriptor();
        assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, (String) null)));
        assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, "")));
        assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, "default")));

        String lowerSafe = StaleOutputPruner.statusFileName(new MojoExecution(desc, "exec_a-1"));
        assertEquals("dependencies-exec_a-1.properties", lowerSafe);
        String upperHashed = StaleOutputPruner.statusFileName(new MojoExecution(desc, "exec_A-1"));
        assertTrue("Uppercase execution IDs must hash for case-insensitive FS safety",
            upperHashed.startsWith("dependencies-h-") && upperHashed.endsWith(".properties"));
        assertNotEquals("Case-distinct execution IDs must never collide", lowerSafe, upperHashed);

        String traversal = StaleOutputPruner.statusFileName(new MojoExecution(desc, "../escape/id"));
        assertTrue(traversal.startsWith("dependencies-h-") && traversal.endsWith(".properties"));
        assertFalse(traversal.contains("/") || traversal.contains("\\") || traversal.contains(".."));
        String winTraversal = StaleOutputPruner.statusFileName(new MojoExecution(desc, "..\\escape\\id"));
        assertTrue(winTraversal.startsWith("dependencies-h-") && winTraversal.endsWith(".properties"));
        assertFalse(winTraversal.contains("/") || winTraversal.contains("\\") || winTraversal.contains(".."));

        String hPrefixed = StaleOutputPruner.statusFileName(new MojoExecution(desc, "h-1234"));
        assertTrue(hPrefixed.startsWith("dependencies-h-") && !hPrefixed.equals("dependencies-h-1234.properties"));

        String longId = new String(new char[80]).replace('\0', 'a');
        String hashedLong = StaleOutputPruner.statusFileName(new MojoExecution(desc, longId));
        assertTrue(hashedLong.startsWith("dependencies-h-") && hashedLong.length() == "dependencies-h-".length() + 16 + ".properties".length());
    }

    @Test
    public void singleGrammarDeletionRenameAndAllDeletedCleanup() throws Exception {
        File baseDir = resources.getBasedir("importsStandard");
        File srcDir = new File(baseDir, "src/main/antlr4/test");
        File outRoot = new File(baseDir, "target/generated-sources/antlr4");
        File genDir = new File(outRoot, "test");
        File statusFile = new File(baseDir, "target/maven-status/antlr4/dependencies.properties");

        // Add a second independent grammar Alpha.g4
        File alphaG4 = new File(srcDir, "Alpha.g4");
        writeText(alphaG4, "grammar Alpha;\nr : 'a' ;\n");

        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);
        MojoExecution exec = maven.newMojoExecution("antlr4");

        maven.executeMojo(session, project, exec);
        File helloParser = new File(genDir, "HelloParser.java");
        File alphaParser = new File(genDir, "AlphaParser.java");
        File alphaLexer = new File(genDir, "AlphaLexer.java");
        File alphaTokens = new File(outRoot, "Alpha.tokens");
        assertTrue(helloParser.isFile() && alphaParser.isFile() && alphaLexer.isFile() && alphaTokens.isFile());
        assertTrue(statusFile.isFile());

        // Backdate HelloParser so we verify sibling grammar is untouched during Alpha deletion
        long oldTime = System.currentTimeMillis() - 10_000L;
        assertTrue(helloParser.setLastModified(oldTime));
        long backdated = helloParser.lastModified();

        // 1. Delete Alpha.g4 (argumentSets is empty) -> Alpha* removed, Hello* untouched
        assertTrue(alphaG4.delete());
        maven.executeMojo(session, project, exec);
        assertFalse(alphaParser.exists());
        assertFalse(alphaLexer.exists());
        assertFalse(alphaTokens.exists());
        assertTrue(helloParser.isFile());
        assertEquals(backdated, helloParser.lastModified());
        assertTrue(statusFile.isFile());
        String statusAfterSingle = new String(Files.readAllBytes(statusFile.toPath()), StandardCharsets.UTF_8);
        assertFalse("Deleted Alpha.g4 record must be removed", statusAfterSingle.contains("Alpha.g4"));
        assertTrue("Surviving Hello.g4 record must remain", statusAfterSingle.contains("Hello.g4"));

        // 2. Rename Hello.g4 -> Beta.g4 with broken syntax first -> Phase 2 must NOT delete HelloParser
        File helloG4 = new File(srcDir, "Hello.g4");
        File betaG4 = new File(srcDir, "Beta.g4");
        assertTrue(helloG4.delete());
        writeText(betaG4, "grammar Beta;\nbroken ::: ;\n");
        try {
            maven.executeMojo(session, project, exec);
            fail("Expected MojoExecutionException on broken Beta.g4");
        }
        catch (MojoExecutionException expected) {
            assertTrue("Aborted build must leave old HelloParser intact", helloParser.isFile());
        }

        // 3. Fix Beta.g4 -> rename succeeds, Hello* deleted, Beta* generated
        writeText(betaG4, "grammar Beta;\nb : 'b' ;\n");
        maven.executeMojo(session, project, exec);
        assertFalse("Old HelloParser must be pruned on rename", helloParser.exists());
        assertTrue(new File(genDir, "BetaParser.java").isFile());

        // 4. Delete ALL remaining grammars in srcDir -> all outputs AND statusFile removed
        File[] remaining = srcDir.listFiles();
        assertTrue(remaining != null && remaining.length > 0);
        for (File f : remaining) {
            if (f.getName().endsWith(".g4")) {
                assertTrue(f.delete());
            }
        }
        maven.executeMojo(session, project, exec);
        assertFalse(new File(genDir, "BetaParser.java").exists());
        assertFalse(new File(genDir, "TestParser.java").exists());
        assertFalse("Empty state must delete statusFile", statusFile.exists());

        // 5. Re-run on empty sourceDirectory is a clean no-op leaving statusFile absent
        maven.executeMojo(session, project, exec);
        assertFalse(statusFile.exists());
    }

    @Test
    public void multiExecutionIsolationAndPackageDeletion() throws Exception {
        File baseDir = resources.getBasedir("importsStandard");
        File srcA = new File(baseDir, "src/main/antlr4-a");
        File srcB = new File(baseDir, "src/main/antlr4-b");
        File outDir = new File(baseDir, "target/generated-sources/shared");
        writeText(new File(srcA, "One.g4"), "grammar One;\no : '1' ;\n");
        writeText(new File(srcB, "Two.g4"), "grammar Two;\nt : '2' ;\n");

        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);

        Xpp3Dom argPkg = new Xpp3Dom("arguments");
        Xpp3Dom a1 = new Xpp3Dom("argument"); a1.setValue("-package");
        Xpp3Dom a2 = new Xpp3Dom("argument"); a2.setValue("com.acme.gen");
        argPkg.addChild(a1); argPkg.addChild(a2);

        MojoExecution execA = maven.newMojoExecution("antlr4",
            newParameter("sourceDirectory", srcA.getAbsolutePath()),
            newParameter("outputDirectory", outDir.getAbsolutePath()),
            argPkg);
        MojoExecution execAWithId = new MojoExecution(execA.getMojoDescriptor(), "exec-a");
        execAWithId.setConfiguration(execA.getConfiguration());

        MojoExecution execB = maven.newMojoExecution("antlr4",
            newParameter("sourceDirectory", srcB.getAbsolutePath()),
            newParameter("outputDirectory", outDir.getAbsolutePath()));
        MojoExecution execBWithId = new MojoExecution(execB.getMojoDescriptor(), "exec-b");
        execBWithId.setConfiguration(execB.getConfiguration());

        maven.executeMojo(session, project, execAWithId);
        maven.executeMojo(session, project, execBWithId);

        File oneParser = new File(outDir, "OneParser.java");
        File twoParser = new File(outDir, "TwoParser.java");
        assertTrue(oneParser.isFile() && twoParser.isFile());
        assertTrue(new File(baseDir, "target/maven-status/antlr4/dependencies-exec-a.properties").isFile());
        assertTrue(new File(baseDir, "target/maven-status/antlr4/dependencies-exec-b.properties").isFile());

        // Deleting One.g4 in exec-a cleans One* without touching Two* from exec-b
        assertTrue(new File(srcA, "One.g4").delete());
        maven.executeMojo(session, project, execAWithId);
        assertFalse("Deleted -package grammar output must be pruned", oneParser.exists());
        assertTrue("Other execution's output must remain untouched", twoParser.isFile());
        assertFalse(new File(baseDir, "target/maven-status/antlr4/dependencies-exec-a.properties").exists());
        assertTrue(new File(baseDir, "target/maven-status/antlr4/dependencies-exec-b.properties").isFile());
    }

    @Test
    public void sourceDirMismatchSharedOutputProtectionRetryAndSymlinkContainment() throws Exception {
        File src1 = temp.newFolder("src1");
        File src2 = temp.newFolder("src2");
        File lib = temp.newFolder("lib");
        File out = temp.newFolder("out");
        File status = new File(temp.newFolder("status"), "dependencies.properties");
        SystemStreamLog log = new SystemStreamLog();

        File g1 = new File(src1, "G1.g4");
        File g2 = new File(src1, "G2.g4");
        writeText(g1, "grammar G1; a : 'a';");
        writeText(g2, "grammar G2; b : 'b';");
        File sharedOut = new File(out, "Shared.java");
        File g1OnlyOut = new File(out, "G1Only.java");
        File outsideFile = new File(temp.getRoot(), "outside.java");
        writeText(sharedOut, "// shared");
        writeText(g1OnlyOut, "// g1");
        writeText(outsideFile, "// outside");

        GrammarDependencies gd1 = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        gd1.getGrammarRecords().put("G1.g4", new GrammarDependencies.GrammarRecord("sha1"));
        gd1.getGrammarRecords().put("G2.g4", new GrammarDependencies.GrammarRecord("sha2"));
        gd1.recordGeneratedOutput(g1, sharedOut);
        gd1.recordGeneratedOutput(g1, g1OnlyOut);
        gd1.recordGeneratedOutput(g2, sharedOut);
        // Also record an out-of-base symlink if supported
        File linkFile = new File(out, "Link.java");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(linkFile.toPath(), outsideFile.toPath());
            gd1.recordGeneratedOutput(g1, linkFile);
            symlinkCreated = true;
        }
        catch (UnsupportedOperationException | IOException ignored) {
            // Filesystem without symlink support
        }
        gd1.save();

        // 1. Source directory mismatch: src2 reusing same out + status must refuse disk deletion
        GrammarDependencies gdMismatch = new GrammarDependencies(src2, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        Map<String, StaleOutputPruner.DeletedGrammarSnapshot> mismatchSnaps =
            gdMismatch.snapshotDeletedGrammars(Collections.<File>emptyList());
        assertEquals(2, mismatchSnaps.size());
        assertTrue(mismatchSnaps.get("G1.g4").outRefs.isEmpty());
        gdMismatch.pruneDeletedGrammars(mismatchSnaps, false);
        assertTrue("Cross-sourceDir must NOT delete files", g1OnlyOut.isFile() && sharedOut.isFile());

        // 2. Same sourceDir, G1 deleted while G2 survives: G1Only deleted, Shared & symlink target preserved
        GrammarDependencies gdSame = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        Map<String, StaleOutputPruner.DeletedGrammarSnapshot> snaps =
            gdSame.snapshotDeletedGrammars(Collections.singletonList(g2));
        StaleOutputPruner.PruneResult res = gdSame.pruneDeletedGrammars(snaps, false);
        assertTrue(res.stateDirty);
        assertFalse(g1OnlyOut.exists());
        assertTrue("Shared output owned by surviving G2 must remain", sharedOut.isFile());
        assertTrue("Outside file must remain", outsideFile.isFile());
        if (symlinkCreated) {
            assertTrue("Symlink itself must not be deleted", Files.isSymbolicLink(linkFile.toPath()));
        }
        assertFalse(gdSame.getGrammarRecords().containsKey("G1.g4"));

        // 3. IOException retry persistence on read-only subdir (when OS enforces directory permissions)
        File roDir = new File(out, "rosub");
        assertTrue(roDir.mkdirs());
        File lockedFile = new File(roDir, "Locked.java");
        writeText(lockedFile, "// locked");
        File gLock = new File(src1, "GLock.g4");
        GrammarDependencies gdLock = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        gdLock.getGrammarRecords().clear();
        gdLock.getGrammarRecords().put("GLock.g4", new GrammarDependencies.GrammarRecord("shaLock"));
        gdLock.recordGeneratedOutput(gLock, lockedFile);
        gdLock.save();

        if (roDir.setWritable(false) && !Files.isWritable(roDir.toPath())) {
            try {
                GrammarDependencies gdRetry = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
                Map<String, StaleOutputPruner.DeletedGrammarSnapshot> lockSnaps =
                    gdRetry.snapshotDeletedGrammars(Collections.<File>emptyList());
                StaleOutputPruner.PruneResult lockRes = gdRetry.pruneDeletedGrammars(lockSnaps, false);
                assertTrue(lockRes.stateDirty);
                assertTrue(lockRes.deletedFiles.isEmpty());
                assertTrue("Failed delete must retain retry record with non-empty sha256",
                    gdRetry.getGrammarRecords().containsKey("GLock.g4"));
                assertEquals("shaLock", gdRetry.getGrammarRecords().get("GLock.g4").sha256);
                gdRetry.save();
                assertTrue("Status file must persist retry record", status.isFile());
            }
            finally {
                roDir.setWritable(true);
            }
            // Next build after directory becomes writable deletes lockedFile and statusFile
            GrammarDependencies gdRecover = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
            Map<String, StaleOutputPruner.DeletedGrammarSnapshot> recSnaps =
                gdRecover.snapshotDeletedGrammars(Collections.<File>emptyList());
            StaleOutputPruner.PruneResult recRes = gdRecover.pruneDeletedGrammars(recSnaps, false);
            assertTrue(recRes.stateDirty);
            assertEquals(1, recRes.deletedFiles.size());
            assertFalse(lockedFile.exists());
            gdRecover.save();
            assertFalse(status.exists());
        }
        else {
            roDir.setWritable(true);
        }
    }

    @Test
    public void pruneStaleOutputsSiblingProtectionResolveContainmentAndSplitStaticDfaPrune() throws Exception {
        File src1 = temp.newFolder("sec_src1");
        File src2 = temp.newFolder("sec_src2");
        File lib = temp.newFolder("sec_lib");
        File out = temp.newFolder("sec_out");
        File status = new File(temp.newFolder("sec_status"), "dependencies.properties");
        SystemStreamLog log = new SystemStreamLog();

        // 1. resolveWithinBase rejects empty, absolute, base-self ("."), and escaping paths
        for (String bad : new String[] { "", ".", "./", "..", "/etc/passwd", out.getAbsolutePath() + "/x.java" }) {
            try {
                GrammarDependencies.resolveWithinBase(out, bad, "out:" + bad);
                fail("Expected IllegalArgumentException for bad path: " + bad);
            }
            catch (IllegalArgumentException expected) {
                // expected
            }
        }

        // 2. pruneStaleOutputs protects outputs owned by surviving sibling grammar AND refuses sourceDir mismatch
        File g1 = new File(src1, "G1.g4");
        File g2 = new File(src1, "G2.g4");
        writeText(g1, "grammar G1; a : 'a';");
        writeText(g2, "grammar G2; b : 'b';");
        File shared = new File(out, "Shared.tokens");
        File staleOnly = new File(out, "StaleOnly.java");
        writeText(shared, "A=1\n");
        writeText(staleOnly, "// stale");

        GrammarDependencies gdInit = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        gdInit.getGrammarRecords().put("G1.g4", new GrammarDependencies.GrammarRecord("sha1"));
        gdInit.getGrammarRecords().put("G2.g4", new GrammarDependencies.GrammarRecord("sha2"));
        gdInit.recordGeneratedOutput(g1, shared);
        gdInit.recordGeneratedOutput(g1, staleOnly);
        gdInit.recordGeneratedOutput(g2, shared);
        gdInit.save();

        // Source-dir mismatch refuses pruning via pruneStaleOutputs
        GrammarDependencies gdSrcMismatch = new GrammarDependencies(src2, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        assertTrue(gdSrcMismatch.snapshotRelativeOutputs(new File(src2, "G1.g4")).isEmpty());
        assertTrue(gdSrcMismatch.pruneStaleOutputs(new File(src2, "G1.g4"),
            Collections.singleton("out:StaleOnly.java")).isEmpty());
        assertTrue(staleOnly.isFile());

        // Same source-dir: G1 drops both outputs, but G2 still owns shared -> only staleOnly is deleted!
        GrammarDependencies gdSame = new GrammarDependencies(src1, lib, out, Collections.<String>emptyList(), status, "cfg", log);
        Set<String> prior = gdSame.snapshotRelativeOutputs(g1);
        gdSame.clearGeneratedOutputs(g1);
        List<File> removed = gdSame.pruneStaleOutputs(g1, prior);
        assertEquals(1, removed.size());
        assertFalse(staleOnly.exists());
        assertTrue("Surviving sibling G2 output must not be deleted by pruneStaleOutputs", shared.isFile());

        // 3. EF10 x EF9: splitParser + staticLexerDfa + staticParserDfa -> deleting grammar prunes <P>DFA.java too!
        File baseDir = resources.getBasedir("importsStandard");
        File srcDir = new File(baseDir, "src/main/antlr4/test");
        File genDir = new File(baseDir, "target/generated-sources/antlr4/test");
        File splitG4 = new File(srcDir, "SplitEf9.g4");
        writeText(splitG4,
            "grammar SplitEf9;\n" +
            "prog : (ID ID ';' | ID ID ',') EOF ;\n" +
            "ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;\n");
        MavenProject project = maven.readMavenProject(baseDir);
        MavenSession session = maven.newMavenSession(project);
        MojoExecution exec = maven.newMojoExecution("antlr4",
            newParameter("splitParser", "true"),
            newParameter("staticLexerDfa", "true"),
            newParameter("staticParserDfa", "true"));
        maven.executeMojo(session, project, exec);
        File splitDfa = new File(genDir, "SplitEf9ParserDFA.java");
        File splitParser = new File(genDir, "SplitEf9Parser.java");
        assertTrue(splitDfa.isFile() && splitParser.isFile());
        assertTrue(splitG4.delete());
        maven.executeMojo(session, project, exec);
        assertFalse("Deleted split+static grammar must prune <P>DFA.java", splitDfa.exists());
        assertFalse("Deleted split+static grammar must prune <P>.java", splitParser.exists());
    }
}
