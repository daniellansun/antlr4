/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.plugin.logging.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Tracks grammar SHA-256 digests, transitive import/{@code tokenVocab}
 * dependencies, Mojo configuration fingerprints, and expected generated output
 * files using a plain UTF-8 {@link Properties} state file (with zero Java
 * object deserialization).
 */
class GrammarDependencies {
    private static final String FORMAT_VERSION_KEY = "format.version";
    private static final String FORMAT_VERSION = "2";
    private static final String CONFIG_SHA256_KEY = "config.sha256";
    private static final String OUTPUT_DIR_KEY = "output.dir";
    private static final String SOURCE_DIR_KEY = "source.dir";
    private static final String DEP_COUNT_KEY = "dep.count";
    private static final String GRAMMAR_COUNT_KEY = "grammar.count";
    private static final String PREFIX_LIB = "lib:";
    private static final String PREFIX_SRC = "src:";
    private static final String PREFIX_OUT = "out:";
    private static final String PREFIX_ABS = "abs:";

    private final Graph<String> graph = new Graph<String>();
    private final File sourceDirectory;
    private final File libDirectory;
    private final File outputDirectory;
    private final File statusFile;
    private final String packageName;
    private final String configFingerprint;
    private final Log log;

    /** Maps dependency files to their SHA-256 hex digest and dependent grammar relative paths. */
    private final Map<File, DependencyRecord> dependencyRecords = new LinkedHashMap<File, DependencyRecord>();
    /** Maps grammar relative paths to their SHA-256 hex digest and expected generated outputs. */
    private final Map<String, GrammarRecord> grammarRecords = new LinkedHashMap<String, GrammarRecord>();

    private boolean stateLoaded;
    private String loadedConfigFingerprint;
    private String loadedOutputDir;
    private String loadedSourceDir;

    /**
     * Loads dependency state for one Maven execution from {@code status}.
     *
     * @param sourceDirectory directory that contains the grammars
     * @param libDirectory directory of imported grammars and token vocabularies
     * @param outputDirectory directory of generated sources
     * @param arguments extra arguments passed to the tool
     * @param status status file that stores dependency state
     * @param configFingerprint fingerprint of the mojo configuration
     * @param log Maven log, or the message to record
     */
    GrammarDependencies(File sourceDirectory, File libDirectory, File outputDirectory,
                        List<String> arguments, File status, String configFingerprint, Log log) {
        this.log = log;
        this.sourceDirectory = sourceDirectory;
        this.libDirectory = libDirectory;
        this.outputDirectory = outputDirectory;
        this.statusFile = status;
        this.packageName = getPackage(arguments);
        this.configFingerprint = configFingerprint != null ? configFingerprint : "";
        loadStatus(status);
    }

    /**
     * Backward-compatible constructor delegating with default output directory
     * and empty configuration fingerprint.
     *
     * @param sourceDirectory directory that contains the grammars
     * @param libDirectory directory of imported grammars and token vocabularies
     * @param arguments extra arguments passed to the tool
     * @param status status file that stores dependency state
     * @param log Maven log, or the message to record
     */
    GrammarDependencies(File sourceDirectory, File libDirectory, List<String> arguments, File status, Log log) {
        this(sourceDirectory, libDirectory, null, arguments, status, "", log);
    }

    /**
     * SHA-256 digest of a dependency file and the grammars that use it.
     */
    static final class DependencyRecord {
        /**
         * SHA-256 hex digest of the dependency file.
         */
        final String sha256;
        /**
         * Grammar paths, relative to the source root, that import or reference this file.
         */
        final Set<String> usages;

        /**
         * Creates a dependency record from {@code sha256}, {@code usages}.
         *
         * @param sha256 SHA-256 hex digest
         * @param usages grammars that depend on this file
         */
        DependencyRecord(String sha256, Collection<String> usages) {
            this.sha256 = sha256;
            this.usages = new LinkedHashSet<String>(usages);
        }
    }

    /**
     * SHA-256 digest of one grammar and the output files the last build expected.
     */
    static final class GrammarRecord {
        /**
         * SHA-256 hex digest of the grammar text at the last successful build.
         */
        String sha256;
        /**
         * Output paths the last build recorded for this grammar.
         */
        final Set<String> expectedOutputs = new LinkedHashSet<String>();

        /**
         * Creates a grammar record from {@code sha256}.
         *
         * @param sha256 SHA-256 hex digest
         */
        GrammarRecord(String sha256) {
            this.sha256 = sha256;
        }
    }

    private static final class DigestCacheEntry {
        /**
         * Last-modified time of the file when the digest was computed.
         */
        final long lastModified;
        /**
         * File length in bytes when the digest was computed.
         */
        final long length;
        /**
         * Cached SHA-256 hex digest.
         */
        final String sha256;

        /**
         * Creates a digest cache entry from {@code lastModified}, {@code length}, {@code sha256}.
         *
         * @param lastModified file modification time in milliseconds
         * @param length file length in bytes
         * @param sha256 SHA-256 hex digest
         */
        DigestCacheEntry(long lastModified, long length, String sha256) {
            this.lastModified = lastModified;
            this.length = length;
            this.sha256 = sha256;
        }
    }

    /** Per-execution SHA-256 cache (strictly instance-scoped; never shared across Mojo runs). */
    private final Map<String, DigestCacheEntry> sha256Cache = new HashMap<String, DigestCacheEntry>();
    /** Strictly instance-scoped reusable digest &amp; read buffer (never static or ThreadLocal). */
    private MessageDigest sha256Digest;
    private byte[] sha256Buffer;

    /**
     * Evicts any cached SHA-256 digest for {@code file}. Must be invoked when
     * a generated artifact (such as a {@code .tokens} file) is written or
     * deleted during the current Maven execution so dependent grammars always
     * observe fresh content.
     *
     * @param file modified or newly generated file to evict from the digest cache
     * @since 4.13.2.25
     */
    public void invalidateDigestCache(File file) {
        if (file != null) {
            sha256Cache.remove(MojoUtils.normalizedPathString(file));
        }
    }

    private String sha256HexCached(File file) throws IOException {
        String key = MojoUtils.normalizedPathString(file);
        long lastModified = file.lastModified();
        long length = file.length();
        DigestCacheEntry cached = sha256Cache.get(key);
        if (cached != null && cached.lastModified == lastModified && cached.length == length) {
            return cached.sha256;
        }
        if (sha256Digest == null) {
            sha256Digest = MojoUtils.newSha256Digest(file.toString());
            sha256Buffer = new byte[8192];
        }
        String digest = MojoUtils.sha256Hex(file, sha256Digest, sha256Buffer);
        sha256Cache.put(key, new DigestCacheEntry(lastModified, length, digest));
        return digest;
    }

    private static String getPackage(List<String> arguments) {
        int index = (arguments != null) ? arguments.indexOf("-package") : -1;
        if (index > -1 && index + 1 < arguments.size()) {
            return arguments.get(index + 1).replace('.', File.separatorChar) + File.separatorChar;
        }
        return null;
    }

    /**
     * Returns {@code true} if no valid previous state file existed or if the
     * normalized Mojo/Tool configuration fingerprint changed since the last build.
     *
     * @return {@code true} if no valid previous state file existed or if the normalized Mojo/Tool configuration fingerprint changed since the last build
     */
    public boolean isConfigChanged() {
        return !stateLoaded || !configFingerprint.equals(loadedConfigFingerprint);
    }

    /**
     * Returns {@code true} if the given grammar has a persisted digest and
     * generated-output record from a prior build.
     *
     * @param grammarFile grammar file being checked against saved state
     * @return {@code true} if the given grammar has a persisted digest and generated-output record from a prior build
     */
    public boolean hasGrammarRecord(File grammarFile) {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        return record != null && record.sha256 != null && !record.sha256.isEmpty();
    }

    /**
     * Returns {@code true} if the grammar file itself was modified since the
     * last build (compared via SHA-256 digest).
     *
     * @param grammarFile grammar file being checked against saved state
     * @return {@code true} if the grammar file itself was modified since the last build (compared via SHA-256 digest)
     */
    public boolean isGrammarChanged(File grammarFile) throws IOException {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        return record == null || record.sha256 == null || !Files.isRegularFile(grammarFile.toPath())
            || !sha256HexCached(grammarFile).equals(record.sha256);
    }

    /**
     * Returns {@code true} if any expected output file recorded for the given
     * grammar is missing from disk.
     *
     * @param grammarFile grammar file being checked against saved state
     * @return {@code true} if any expected output file recorded for the given grammar is missing from disk
     */
    public boolean areExpectedOutputsMissing(File grammarFile) {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        if (record == null || record.expectedOutputs.isEmpty()) {
            return true;
        }
        for (String outputRef : record.expectedOutputs) {
            File outputFile = resolveRecordedOutput(outputRef);
            if (!outputFile.isFile()) {
                log.debug("  " + getRelativePath(grammarFile) + ": expected output missing: " + outputFile);
                return true;
            }
        }
        return false;
    }

    /**
     * Clears previously recorded output files for a grammar right before it is
     * re-processed so stale output references are not retained.
     *
     * @param grammarFile grammar file being checked against saved state
     */
    public void clearGeneratedOutputs(File grammarFile) {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        if (record != null) {
            record.expectedOutputs.clear();
        }
    }

    /**
     * Snapshots previously recorded {@code out:}-relative output refs for
     * {@code grammarFile} when both configured output and source directories
     * match the directories stored in the status file (never returning {@code abs:} refs).
     *
     * @param grammarFile grammar about to be re-processed
     * @return immutable snapshot of prior {@code out:} relative output refs
     */
    Set<String> snapshotRelativeOutputs(File grammarFile) {
        if (!isSameOutputDirectory() || !isSameSourceDirectory()) {
            return Collections.emptySet();
        }
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        if (record == null || record.expectedOutputs.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> snapshot = new LinkedHashSet<String>();
        for (String ref : record.expectedOutputs) {
            if (ref.startsWith(PREFIX_OUT)) {
                snapshot.add(ref);
            }
        }
        return snapshot;
    }

    /**
     * Deletes stale generated outputs ({@code priorRelOutputs \ currentOutputs})
     * after a successful ANTLR tool run, strictly restricted to regular non-symlink
     * {@code out:} files whose canonical real path stays inside {@code outputDirectory}.
     *
     * @param grammarFile grammar that was just re-processed successfully
     * @param priorRelOutputs snapshot captured via {@link #snapshotRelativeOutputs(File)}
     * @return list of stale files removed from disk
     */
    List<File> pruneStaleOutputs(File grammarFile, Set<String> priorRelOutputs) {
        return StaleOutputPruner.pruneStaleOutputs(this, grammarFile, priorRelOutputs);
    }

    Map<String, StaleOutputPruner.DeletedGrammarSnapshot> snapshotDeletedGrammars(Collection<File> activeGrammarFiles) {
        return StaleOutputPruner.snapshotDeletedGrammars(this, activeGrammarFiles);
    }

    StaleOutputPruner.PruneResult pruneDeletedGrammars(Map<String, StaleOutputPruner.DeletedGrammarSnapshot> deletedSnapshots,
                                                       boolean analyzedThisRun) {
        return StaleOutputPruner.pruneDeletedGrammars(this, deletedSnapshots, analyzedThisRun);
    }

    boolean isSameOutputDirectory() {
        return outputDirectory != null
            && loadedOutputDir != null
            && loadedOutputDir.equals(MojoUtils.normalizedPathString(outputDirectory));
    }

    boolean isSameSourceDirectory() {
        return sourceDirectory != null
            && loadedSourceDir != null
            && loadedSourceDir.equals(MojoUtils.normalizedPathString(sourceDirectory));
    }

    File getOutputDirectory() {
        return outputDirectory;
    }

    Log getLog() {
        return log;
    }

    Map<String, GrammarRecord> getGrammarRecords() {
        return grammarRecords;
    }

    Map<File, DependencyRecord> getDependencyRecords() {
        return dependencyRecords;
    }

    /**
     * Records a file generated while compiling {@code grammarFile}.
     *
     * @param grammarFile grammar file being checked against saved state
     * @param outputFile generated file to record
     */
    public void recordGeneratedOutput(File grammarFile, File outputFile) {
        invalidateDigestCache(outputFile);
        if (grammarFile == null || outputFile == null) {
            return;
        }
        String key = safeRelativePath(grammarFile);
        if (key != null) {
            getOrCreateGrammarRecord(key).expectedOutputs.add(encodeOutputPath(outputFile));
        }
    }

    private GrammarRecord getOrCreateGrammarRecord(String key) {
        GrammarRecord record = grammarRecords.get(key);
        if (record == null) {
            record = new GrammarRecord("");
            grammarRecords.put(key, record);
        }
        return record;
    }

    /**
     * Writes the dependency graph, grammar digests, and expected outputs to the status file.
     * Deletes {@code statusFile} if no grammar or dependency records remain.
     *
     * @throws IOException when a grammar or output file cannot be read or written
     */
    public void save() throws IOException {
        if (dependencyRecords.isEmpty() && grammarRecords.isEmpty()) {
            if (statusFile != null) {
                Files.deleteIfExists(statusFile.toPath());
            }
            return;
        }
        log.debug("Persisting grammars dependency status: " + statusFile);
        File parent = statusFile.getParentFile();
        if (parent != null && !parent.exists()) {
            Files.createDirectories(parent.toPath());
        }

        Properties props = new Properties();
        props.setProperty(FORMAT_VERSION_KEY, FORMAT_VERSION);
        props.setProperty(CONFIG_SHA256_KEY, configFingerprint);
        if (outputDirectory != null) {
            props.setProperty(OUTPUT_DIR_KEY, MojoUtils.normalizedPathString(outputDirectory));
        }
        if (sourceDirectory != null) {
            props.setProperty(SOURCE_DIR_KEY, MojoUtils.normalizedPathString(sourceDirectory));
        }

        int depIdx = 0;
        for (Map.Entry<File, DependencyRecord> entry : dependencyRecords.entrySet()) {
            writeRecord(props, "dep." + depIdx++ + ".", "file", encodeDependencyFile(entry.getKey()),
                entry.getValue().sha256, "usages", entry.getValue().usages);
        }
        props.setProperty(DEP_COUNT_KEY, Integer.toString(depIdx));

        int grammarIdx = 0;
        for (Map.Entry<String, GrammarRecord> entry : grammarRecords.entrySet()) {
            GrammarRecord rec = entry.getValue();
            if (rec.sha256 != null && !rec.sha256.isEmpty()) {
                writeRecord(props, "grammar." + grammarIdx++ + ".", "path", entry.getKey(),
                    rec.sha256, "outputs", rec.expectedOutputs);
            }
        }
        props.setProperty(GRAMMAR_COUNT_KEY, Integer.toString(grammarIdx));

        try (BufferedWriter writer = Files.newBufferedWriter(statusFile.toPath(), StandardCharsets.UTF_8)) {
            props.store(writer, "ANTLR 4 Maven Plugin incremental build state (SHA-256)");
        }
    }

    private static void writeRecord(Properties props, String prefix, String idKey, String idValue,
                                    String sha256, String listName, Collection<String> items) {
        props.setProperty(prefix + idKey, idValue);
        props.setProperty(prefix + "sha256", sha256);
        int idx = 0;
        for (String item : items) {
            props.setProperty(prefix + listName + "." + idx++, item);
        }
        props.setProperty(prefix + listName + ".count", Integer.toString(idx));
    }

    /**
     * Performs dependency analysis for the given grammar files and updates
     * persisted SHA-256 digests for all active grammars and dependencies.
     *
     * @param grammarFiles the grammar files
     * @param importGrammarFiles the import grammar and tokens files
     * @param tool the ANTLR tool instance used to parse grammar headers
     * @return self-reference
     * @throws IOException if hashing any grammar or dependency fails
     */
    public GrammarDependencies analyze(Set<File> grammarFiles,
                                       Set<File> importGrammarFiles,
                                       Tool tool) throws IOException {
        log.debug("Analysing grammar dependencies " + sourceDirectory);

        Collection<File> grammarsAndTokens = new HashSet<File>();
        grammarsAndTokens.addAll(importGrammarFiles);
        grammarsAndTokens.addAll(grammarFiles);

        for (File grammarFile : grammarsAndTokens) {
            if (!grammarFile.getName().endsWith(".tokens")) {
                analyse(grammarFile, tool);
            }
        }

        dependencyRecords.clear();
        Set<String> activeGrammarPaths = new HashSet<String>();
        for (File grammarFile : grammarFiles) {
            String relPath = getRelativePath(grammarFile);
            activeGrammarPaths.add(relPath);
            String digest = sha256HexCached(grammarFile);
            getOrCreateGrammarRecord(relPath).sha256 = digest;
            recordDependencyIfUsed(grammarFile, relPath, digest, "used by");
        }
        grammarRecords.keySet().retainAll(activeGrammarPaths);

        for (File importFile : importGrammarFiles) {
            recordDependencyIfUsed(importFile, importFile.getName(), null, "imported by");
        }

        stateLoaded = true;
        loadedConfigFingerprint = configFingerprint;
        return this;
    }

    private void recordDependencyIfUsed(File file, String graphKey, String precomputedDigest, String relation)
            throws IOException {
        Collection<String> usages = findUsages(graphKey);
        if (!usages.isEmpty()) {
            String digest = precomputedDigest != null ? precomputedDigest : sha256HexCached(file);
            dependencyRecords.put(file, new DependencyRecord(digest, usages));
            log.debug("  " + graphKey + " " + relation + " " + usages);
        }
    }

    /**
     * Determines whether a grammar or tokens file used by {@code grammarFile}
     * was modified or removed since the last build.
     *
     * @param grammarFile the grammar to check
     * @return {@code true} if any transitive dependency changed or was deleted
     * @throws IOException if hashing a dependency fails
     */
    public boolean isDependencyChanged(File grammarFile) throws IOException {
        String grammarPath = getRelativePath(grammarFile);

        for (Map.Entry<File, DependencyRecord> e : dependencyRecords.entrySet()) {
            File depGrammarFile = e.getKey();
            DependencyRecord rec = e.getValue();
            if (rec.usages.contains(grammarPath)
                    && (!Files.isRegularFile(depGrammarFile.toPath())
                        || !sha256HexCached(depGrammarFile).equals(rec.sha256))) {
                log.debug("  " + grammarPath + ": dependency " + depGrammarFile.getName() + " changed");
                return true;
            }
        }

        return false;
    }

    String getRelativePath(File grammarFile) {
        if (libDirectory != null && isInsideDirectory(libDirectory, grammarFile)) {
            return grammarFile.getName();
        }
        String prefix = packageName != null ? packageName : MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
        return prefix + grammarFile.getName();
    }

    private String safeRelativePath(File grammarFile) {
        try {
            return getRelativePath(grammarFile);
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isInsideDirectory(File dir, File candidate) {
        return MojoUtils.normalizedPath(candidate).startsWith(MojoUtils.normalizedPath(dir));
    }

    /**
     * Returns the grammar file names that directly or indirectly use the given
     * grammar, safely guarding against cyclic import/{@code tokenVocab} graphs.
     *
     * @param grammarFileName the grammar file name
     * @return the grammar file names that directly or indirectly use the given grammar, safely guarding against cyclic import/{@code tokenVocab} graphs
     */
    Collection<String> findUsages(String grammarFileName) {
        Collection<String> result = new ArrayList<String>();
        Set<String> visited = new HashSet<String>();
        visited.add(grammarFileName);
        explore(grammarFileName, result, visited);
        return result;
    }

    private void explore(String grammarName, Collection<String> result, Set<String> visited) {
        Graph.Node<String> start = graph.getNode(grammarName);
        if (start == null) {
            return;
        }
        for (Graph.Node<String> node : start.edges) {
            if (visited.add(node.payload)) {
                result.add(node.payload);
                explore(node.payload, result, visited);
            }
        }
    }

    private void analyse(File grammarFile, Tool tool) {
        GrammarRootAST grammar = tool.parseGrammar(grammarFile.getAbsolutePath());
        if (grammar == null) {
            return;
        }

        addImportEdges(grammar, grammarFile);
        addTokenVocabEdges(grammar, grammarFile);
    }

    private void addImportEdges(GrammarRootAST grammar, File grammarFile) {
        for (GrammarAST importDecl : grammar.getAllChildrenWithType(ANTLRParser.IMPORT)) {
            for (Tree id : importDecl.getAllChildrenWithType(ANTLRParser.ID)) {
                if (id != null) {
                    graph.addEdge(id.getText() + ".g4", getRelativePath(grammarFile));
                }
            }
        }
    }

    private void addTokenVocabEdges(GrammarRootAST grammar, File grammarFile) {
        for (GrammarAST options : grammar.getAllChildrenWithType(ANTLRParser.OPTIONS)) {
            for (int i = 0, count = options.getChildCount(); i < count; i++) {
                Tree option = options.getChild(i);
                if (option.getType() != ANTLRParser.ASSIGN || !"tokenVocab".equals(option.getChild(0).getText())) {
                    continue;
                }
                String grammarPath = MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
                File depGrammarFile = resolve(stripPath(stripQuotes(option.getChild(1).getText())), grammarPath);
                String targetPath = packageName != null ? packageName : grammarPath;
                graph.addEdge(getRelativePath(depGrammarFile), targetPath + grammarFile.getName());
            }
        }
    }

    private File resolve(String name, String path) {
        File file = new File(sourceDirectory, path + name + ".g4");
        if (file.exists()) {
            return file;
        }
        file = new File(libDirectory, name + ".g4");
        return file.exists() ? file : new File(libDirectory, name + ".tokens");
    }

    private void loadStatus(File file) {
        if (file == null || !file.isFile()) {
            return;
        }
        log.debug("Load grammars dependency status: " + file);
        Properties props = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        catch (Exception ex) {
            warnRebuild("Could not load", ex);
            return;
        }

        if (!FORMAT_VERSION.equals(props.getProperty(FORMAT_VERSION_KEY))) {
            log.debug("Ignoring incompatible grammar dependency status format in " + file);
            return;
        }
        String savedConfig = props.getProperty(CONFIG_SHA256_KEY);
        if (savedConfig == null) {
            return;
        }

        try {
            loadDependencyProperties(props);
            loadGrammarProperties(props);
            loadedConfigFingerprint = savedConfig;
            loadedOutputDir = props.getProperty(OUTPUT_DIR_KEY);
            loadedSourceDir = props.getProperty(SOURCE_DIR_KEY);
            stateLoaded = true;
        }
        catch (RuntimeException ex) {
            dependencyRecords.clear();
            grammarRecords.clear();
            loadedOutputDir = null;
            loadedSourceDir = null;
            stateLoaded = false;
            warnRebuild("Corrupt", ex);
        }
    }

    private void warnRebuild(String reason, Exception ex) {
        log.warn(reason + " grammar dependency status information (" + ex + "); forcing rebuild");
    }

    private void loadDependencyProperties(Properties props) {
        int depCount = parseCount(props, DEP_COUNT_KEY);
        for (int i = 0; i < depCount; i++) {
            String prefix = "dep." + i + ".";
            String encodedFile = requireProperty(props, prefix + "file", "dependency", i);
            String sha = requireProperty(props, prefix + "sha256", "dependency", i);
            List<String> usages = readIndexedList(props, prefix + "usages.", false);
            dependencyRecords.put(decodeDependencyFile(encodedFile), new DependencyRecord(sha, usages));
        }
    }

    private void loadGrammarProperties(Properties props) {
        int grammarCount = parseCount(props, GRAMMAR_COUNT_KEY);
        for (int i = 0; i < grammarCount; i++) {
            String prefix = "grammar." + i + ".";
            String relPath = requireProperty(props, prefix + "path", "grammar", i);
            String sha = requireProperty(props, prefix + "sha256", "grammar", i);
            GrammarRecord rec = new GrammarRecord(sha);
            for (String outRef : readIndexedList(props, prefix + "outputs.", true)) {
                // Validate path containment eagerly so poisoned entries trigger full rebuild on load.
                resolveRecordedOutput(outRef);
                rec.expectedOutputs.add(outRef);
            }
            grammarRecords.put(relPath, rec);
        }
    }

    private static List<String> readIndexedList(Properties props, String listPrefix, boolean skipEmpty) {
        int count = parseCount(props, listPrefix + "count");
        List<String> items = new ArrayList<String>(Math.min(count, 64));
        for (int j = 0; j < count; j++) {
            String value = props.getProperty(listPrefix + j);
            if (value != null && (!skipEmpty || !value.isEmpty())) {
                items.add(value);
            }
        }
        return items;
    }

    private static String requireProperty(Properties props, String key, String label, int index) {
        String value = props.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing " + label + " entry " + index);
        }
        return value;
    }

    private static int parseCount(Properties props, String key) {
        int parsed = Integer.parseInt(props.getProperty(key, "0").trim());
        int maxCount = props.size();
        if (parsed < 0 || parsed > maxCount) {
            throw new IllegalArgumentException("Out-of-bounds count: " + parsed + " (max " + maxCount + ")");
        }
        return parsed;
    }

    private String encodeDependencyFile(File file) {
        return encodePath(file, libDirectory, PREFIX_LIB, sourceDirectory, PREFIX_SRC);
    }

    private File decodeDependencyFile(String encoded) {
        return decodePath(encoded, libDirectory, PREFIX_LIB, sourceDirectory, PREFIX_SRC, null);
    }

    private String encodeOutputPath(File outputFile) {
        return encodePath(outputFile, outputDirectory, PREFIX_OUT, null, null);
    }

    private File resolveRecordedOutput(String encoded) {
        return decodePath(encoded, outputDirectory, PREFIX_OUT, null, null, outputDirectory);
    }

    private static String encodePath(File file, File base1, String prefix1, File base2, String prefix2) {
        Path target = MojoUtils.normalizedPath(file);
        String encoded = tryEncodeRelative(target, base1, prefix1);
        if (encoded == null) {
            encoded = tryEncodeRelative(target, base2, prefix2);
        }
        return encoded != null ? encoded : PREFIX_ABS + file.getPath();
    }

    private static String tryEncodeRelative(Path target, File baseDir, String prefix) {
        if (baseDir == null) {
            return null;
        }
        Path base = MojoUtils.normalizedPath(baseDir);
        return target.startsWith(base) ? prefix + base.relativize(target) : null;
    }

    private static File decodePath(String encoded, File base1, String prefix1,
                                   File base2, String prefix2, File defaultBase) {
        if (base1 != null && encoded.startsWith(prefix1)) {
            return resolveWithinBase(base1, encoded.substring(prefix1.length()), encoded);
        }
        if (base2 != null && encoded.startsWith(prefix2)) {
            return resolveWithinBase(base2, encoded.substring(prefix2.length()), encoded);
        }
        if (encoded.startsWith(PREFIX_ABS)) {
            return new File(encoded.substring(PREFIX_ABS.length()));
        }
        return defaultBase != null ? resolveWithinBase(defaultBase, encoded, encoded) : new File(encoded);
    }

    static File resolveWithinBase(File baseDir, String relativePath, String encoded) {
        if (relativePath == null || relativePath.isEmpty()) {
            throw new IllegalArgumentException("Empty status path: " + encoded);
        }
        Path rel;
        try {
            rel = Paths.get(relativePath);
        }
        catch (InvalidPathException ex) {
            throw new IllegalArgumentException("Invalid status path: " + encoded, ex);
        }
        if (rel.getRoot() != null) {
            throw new IllegalArgumentException("Absolute status path escapes base directory: " + encoded);
        }
        Path base = MojoUtils.normalizedPath(baseDir);
        Path resolved = base.resolve(rel).normalize();
        if (!resolved.startsWith(base) || resolved.equals(base)) {
            throw new IllegalArgumentException("Status path escapes base directory: " + encoded);
        }
        return resolved.toFile();
    }

    /** Package-private test helper for seeding cyclic edges in unit tests.
     *
     * @param from start of an interval, or the dependency-graph source
     * @param to the {@code String} value
     */
    void addDependencyEdgeForTest(String from, String to) {
        graph.addEdge(from, to);
    }

    /** Package-private helper exposing recorded output refs for unit tests.
     *
     * @param grammarFile grammar file being checked against saved state
     * @return the expected outputs for test
     */
    Set<String> getExpectedOutputsForTest(File grammarFile) {
        GrammarRecord rec = grammarRecords.get(getRelativePath(grammarFile));
        return rec != null
            ? Collections.unmodifiableSet(rec.expectedOutputs)
            : Collections.<String>emptySet();
    }

    private static String stripPath(String str) {
        int slash = Math.max(str.lastIndexOf('/'), str.lastIndexOf('\\'));
        return slash >= 0 ? str.substring(slash + 1) : str;
    }

    private static String stripQuotes(String str) {
        int len = str.length();
        int start = (len > 0 && str.charAt(0) == '\'') ? 1 : 0;
        int end = (len > start && str.charAt(len - 1) == '\'') ? len - 1 : len;
        return (start == 0 && end == len) ? str : str.substring(start, end);
    }
}
