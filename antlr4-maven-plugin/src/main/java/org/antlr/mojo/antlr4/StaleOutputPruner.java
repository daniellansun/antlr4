/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.logging.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Execution-scoped status naming and two-phase stale/deleted-grammar output
 * pruning for {@link Antlr4Mojo} and {@link GrammarDependencies}.
 */
final class StaleOutputPruner {
    static final String DEFAULT_STATUS_FILE = "dependencies.properties";
    private static final String PREFIX_OUT = "out:";
    private static final String RETRY_PLACEHOLDER_SHA256 = "deleted";
    private static final int MAX_SAFE_EXEC_ID_LEN = 64;

    private StaleOutputPruner() {
    }

    /**
     * Snapshot of a deleted grammar's persisted digest and eligible {@code out:}
     * output references captured prior to dependency analysis and tool execution.
     */
    static final class DeletedGrammarSnapshot {
        final String sha256;
        final Set<String> outRefs;

        DeletedGrammarSnapshot(String sha256, Set<String> outRefs) {
            this.sha256 = sha256;
            this.outRefs = outRefs;
        }
    }

    /**
     * Result of Phase-2 deleted-grammar pruning.
     */
    static final class PruneResult {
        final List<File> deletedFiles;
        final boolean stateDirty;

        PruneResult(List<File> deletedFiles, boolean stateDirty) {
            this.deletedFiles = deletedFiles;
            this.stateDirty = stateDirty;
        }
    }

    /**
     * Computes the status filename for {@code mojoExecution}, preserving
     * {@code dependencies.properties} for {@code null}, empty, or {@code "default"}
     * execution IDs and isolating non-default executions cleanly inside
     * {@code statusDirectory}.
     *
     * @param mojoExecution current Maven Mojo execution, or {@code null}
     * @return safe status filename (never containing path separators)
     */
    static String statusFileName(MojoExecution mojoExecution) {
        if (mojoExecution == null) {
            return DEFAULT_STATUS_FILE;
        }
        String id = mojoExecution.getExecutionId();
        if (id == null || id.isEmpty() || "default".equals(id)) {
            return DEFAULT_STATUS_FILE;
        }
        if (isSafeExecutionId(id)) {
            return "dependencies-" + id + ".properties";
        }
        try {
            return "dependencies-h-" + MojoUtils.sha256Hex(id).substring(0, 16) + ".properties";
        }
        catch (IOException ex) {
            throw new IllegalStateException("SHA-256 unavailable for Mojo execution id", ex);
        }
    }

    private static boolean isSafeExecutionId(String id) {
        int len = id.length();
        if (len > MAX_SAFE_EXEC_ID_LEN || id.startsWith("h-")) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-'
                || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Phase 1 (pre-run): captures every grammar record absent from
     * {@code activeGrammarFiles} (keyed via {@link GrammarDependencies#getRelativePath(File)}).
     * Disk-deletable {@code out:} references are captured strictly when both
     * {@code outputDirectory} and {@code sourceDirectory} match the loaded state.
     *
     * @param deps loaded dependency state
     * @param activeGrammarFiles currently present grammar files
     * @return ordered map of deleted grammar keys to snapshots
     */
    static Map<String, DeletedGrammarSnapshot> snapshotDeletedGrammars(GrammarDependencies deps,
                                                                       Collection<File> activeGrammarFiles) {
        Map<String, GrammarDependencies.GrammarRecord> records = deps.getGrammarRecords();
        if (records.isEmpty()) {
            return Collections.emptyMap();
        }
        Set<String> activeKeys = new HashSet<String>();
        if (activeGrammarFiles != null) {
            for (File grammarFile : activeGrammarFiles) {
                activeKeys.add(deps.getRelativePath(grammarFile));
            }
        }
        boolean allowDiskDelete = deps.isSameOutputDirectory() && deps.isSameSourceDirectory();
        Map<String, DeletedGrammarSnapshot> deleted = new LinkedHashMap<String, DeletedGrammarSnapshot>();
        for (Map.Entry<String, GrammarDependencies.GrammarRecord> entry : records.entrySet()) {
            String key = entry.getKey();
            if (activeKeys.contains(key)) {
                continue;
            }
            GrammarDependencies.GrammarRecord rec = entry.getValue();
            Set<String> outRefs = new LinkedHashSet<String>();
            if (allowDiskDelete && rec != null) {
                for (String ref : rec.expectedOutputs) {
                    if (ref.startsWith(PREFIX_OUT)) {
                        outRefs.add(ref);
                    }
                }
            }
            String sha = rec != null ? rec.sha256 : "";
            deleted.put(key, new DeletedGrammarSnapshot(sha, outRefs));
        }
        return deleted;
    }

    /**
     * Deletes stale generated outputs ({@code priorRelOutputs \ currentOutputs})
     * for a re-processed grammar, strictly confined to regular non-symlink
     * {@code out:} files inside canonical {@code outputDirectory}.
     *
     * @param deps dependency state
     * @param grammarFile re-processed grammar file
     * @param priorRelOutputs prior recorded outputs
     * @return stale files removed from disk
     */
    static List<File> pruneStaleOutputs(GrammarDependencies deps,
                                        File grammarFile,
                                        Set<String> priorRelOutputs) {
        if (priorRelOutputs == null || priorRelOutputs.isEmpty()
                || !deps.isSameOutputDirectory() || !deps.isSameSourceDirectory()) {
            return Collections.emptyList();
        }
        Path outputDirReal = resolveOutputDirRealPath(deps);
        if (outputDirReal == null) {
            return Collections.emptyList();
        }
        String grammarKey = deps.getRelativePath(grammarFile);
        Map<String, GrammarDependencies.GrammarRecord> records = deps.getGrammarRecords();
        GrammarDependencies.GrammarRecord record = records.get(grammarKey);
        Set<String> currentOutputs = record != null ? record.expectedOutputs : Collections.<String>emptySet();
        Set<String> siblingOutputs = collectSurvivingOutputs(records, Collections.singleton(grammarKey));
        List<File> deleted = new ArrayList<File>();
        Set<String> failedRefs = new LinkedHashSet<String>();
        for (String ref : priorRelOutputs) {
            if (!ref.startsWith(PREFIX_OUT) || currentOutputs.contains(ref) || siblingOutputs.contains(ref)) {
                continue;
            }
            File removed = pruneSingleStaleOutput(deps, ref, outputDirReal, failedRefs);
            if (removed != null) {
                deleted.add(removed);
            }
        }
        if (record != null && !failedRefs.isEmpty()) {
            record.expectedOutputs.addAll(failedRefs);
        }
        return deleted;
    }

    /**
     * Phase 2 (post-run): deletes unowned generated outputs of grammars removed
     * since the previous build, preserves outputs owned by surviving grammars,
     * retains failed deletes with a non-empty {@code sha256} for next-build retry,
     * and cleans phantom grammar/dependency records.
     *
     * @param deps dependency state
     * @param deletedSnapshots Phase-1 snapshots
     * @param analyzedThisRun whether {@link GrammarDependencies#analyze} ran in this execution
     * @return removed files and whether persisted state changed
     */
    static PruneResult pruneDeletedGrammars(GrammarDependencies deps,
                                            Map<String, DeletedGrammarSnapshot> deletedSnapshots,
                                            boolean analyzedThisRun) {
        if (deletedSnapshots == null || deletedSnapshots.isEmpty()) {
            return new PruneResult(Collections.<File>emptyList(), false);
        }
        Map<String, GrammarDependencies.GrammarRecord> records = deps.getGrammarRecords();
        Set<String> survivingOutputs = collectSurvivingOutputs(records, deletedSnapshots.keySet());
        File outputDir = deps.getOutputDirectory();
        boolean outputDirExists = outputDir != null && outputDir.exists();
        Path outputDirReal = outputDirExists ? resolveOutputDirRealPath(deps) : null;

        List<File> deletedFiles = new ArrayList<File>();
        boolean stateDirty = false;

        for (Map.Entry<String, DeletedGrammarSnapshot> entry : deletedSnapshots.entrySet()) {
            String key = entry.getKey();
            DeletedGrammarSnapshot snap = entry.getValue();
            Set<String> failedRefs = new LinkedHashSet<String>();
            pruneSnapshotOutputs(deps, snap.outRefs, survivingOutputs, outputDirExists, outputDirReal, deletedFiles, failedRefs);
            if (!failedRefs.isEmpty()) {
                String retrySha = (snap.sha256 != null && !snap.sha256.isEmpty())
                    ? snap.sha256
                    : RETRY_PLACEHOLDER_SHA256;
                GrammarDependencies.GrammarRecord retryRec = new GrammarDependencies.GrammarRecord(retrySha);
                retryRec.expectedOutputs.addAll(failedRefs);
                records.put(key, retryRec);
                stateDirty = true;
            }
            else if (records.remove(key) != null) {
                stateDirty = true;
            }
        }

        if (!analyzedThisRun && pruneDeletedUsagesFromDependencies(deps.getDependencyRecords(), deletedSnapshots.keySet())) {
            stateDirty = true;
        }
        return new PruneResult(deletedFiles, stateDirty);
    }

    private static void pruneSnapshotOutputs(GrammarDependencies deps,
                                             Set<String> outRefs,
                                             Set<String> survivingOutputs,
                                             boolean outputDirExists,
                                             Path outputDirReal,
                                             List<File> deletedFiles,
                                             Set<String> failedRefs) {
        for (String ref : outRefs) {
            if (!ref.startsWith(PREFIX_OUT) || survivingOutputs.contains(ref)) {
                continue;
            }
            if (!outputDirExists) {
                continue;
            }
            if (outputDirReal == null) {
                failedRefs.add(ref);
                continue;
            }
            File removed = pruneSingleStaleOutput(deps, ref, outputDirReal, failedRefs);
            if (removed != null) {
                deletedFiles.add(removed);
            }
        }
    }

    private static Set<String> collectSurvivingOutputs(Map<String, GrammarDependencies.GrammarRecord> records,
                                                       Set<String> deletedKeys) {
        Set<String> surviving = new HashSet<String>();
        for (Map.Entry<String, GrammarDependencies.GrammarRecord> entry : records.entrySet()) {
            if (!deletedKeys.contains(entry.getKey()) && entry.getValue() != null) {
                surviving.addAll(entry.getValue().expectedOutputs);
            }
        }
        return surviving;
    }

    private static boolean pruneDeletedUsagesFromDependencies(Map<File, GrammarDependencies.DependencyRecord> depRecords,
                                                              Set<String> deletedKeys) {
        boolean changed = false;
        Iterator<Map.Entry<File, GrammarDependencies.DependencyRecord>> it = depRecords.entrySet().iterator();
        while (it.hasNext()) {
            GrammarDependencies.DependencyRecord rec = it.next().getValue();
            if (rec.usages.removeAll(deletedKeys)) {
                changed = true;
                if (rec.usages.isEmpty()) {
                    it.remove();
                }
            }
        }
        return changed;
    }

    private static Path resolveOutputDirRealPath(GrammarDependencies deps) {
        File outputDirectory = deps.getOutputDirectory();
        if (outputDirectory == null) {
            return null;
        }
        try {
            return outputDirectory.toPath().toRealPath();
        }
        catch (IOException ex) {
            deps.getLog().warn("Could not resolve output directory real path for stale output cleanup (" + ex + ")");
            return null;
        }
    }

    private static File pruneSingleStaleOutput(GrammarDependencies deps,
                                               String ref,
                                               Path outputDirReal,
                                               Set<String> failedRefs) {
        Log log = deps.getLog();
        Path candidate;
        try {
            candidate = GrammarDependencies.resolveWithinBase(
                deps.getOutputDirectory(), ref.substring(PREFIX_OUT.length()), ref).toPath();
        }
        catch (IllegalArgumentException ex) {
            log.warn("Skipping stale output outside outputDirectory: " + ref);
            return null;
        }
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(outputDirReal) || realCandidate.equals(outputDirReal)) {
                log.warn("Refusing to delete stale output resolving outside outputDirectory: " + candidate);
                return null;
            }
            Files.delete(realCandidate);
            File removed = realCandidate.toFile();
            deps.invalidateDigestCache(candidate.toFile());
            deps.invalidateDigestCache(removed);
            log.debug("  Deleted stale generated output: " + realCandidate);
            return removed;
        }
        catch (NoSuchFileException ex) {
            return null;
        }
        catch (IOException ex) {
            log.warn("Could not delete stale generated output " + candidate + " (" + ex + ")");
            failedRefs.add(ref);
            return null;
        }
    }
}
