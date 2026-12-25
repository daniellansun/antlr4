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
import java.nio.file.Path;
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
    private static final String DEP_COUNT_KEY = "dep.count";
    private static final String GRAMMAR_COUNT_KEY = "grammar.count";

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

    GrammarDependencies(File sourceDirectory,
                        File libDirectory,
                        File outputDirectory,
                        List<String> arguments,
                        File status,
                        String configFingerprint,
                        Log log) {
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
     */
    GrammarDependencies(File sourceDirectory,
                        File libDirectory,
                        List<String> arguments,
                        File status,
                        Log log) {
        this(sourceDirectory, libDirectory, null, arguments, status, "", log);
    }

    static final class DependencyRecord {
        final String sha256;
        final Set<String> usages;

        DependencyRecord(String sha256, Collection<String> usages) {
            this.sha256 = sha256;
            this.usages = new LinkedHashSet<String>(usages);
        }
    }

    static final class GrammarRecord {
        String sha256;
        final Set<String> expectedOutputs = new LinkedHashSet<String>();

        GrammarRecord(String sha256) {
            this.sha256 = sha256;
        }
    }

    private static final class DigestCacheEntry {
        final long lastModified;
        final long length;
        final String sha256;

        DigestCacheEntry(long lastModified, long length, String sha256) {
            this.lastModified = lastModified;
            this.length = length;
            this.sha256 = sha256;
        }
    }

    /** Per-execution SHA-256 cache (strictly instance-scoped; never shared across Mojo runs). */
    private final Map<String, DigestCacheEntry> sha256Cache = new HashMap<String, DigestCacheEntry>();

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
            sha256Cache.remove(normalizedDirPath(file));
        }
    }

    private String sha256HexCached(File file) throws IOException {
        String key = normalizedDirPath(file);
        long lastModified = file.lastModified();
        long length = file.length();
        DigestCacheEntry cached = sha256Cache.get(key);
        if (cached != null && cached.lastModified == lastModified && cached.length == length) {
            return cached.sha256;
        }
        String digest = MojoUtils.sha256Hex(file);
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
     */
    public boolean isConfigChanged() {
        return !stateLoaded || !configFingerprint.equals(loadedConfigFingerprint);
    }

    /**
     * Returns {@code true} if the given grammar has a persisted digest and
     * generated-output record from a prior build.
     */
    public boolean hasGrammarRecord(File grammarFile) {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        return record != null && record.sha256 != null && !record.sha256.isEmpty();
    }

    /**
     * Returns {@code true} if the grammar file itself was modified since the
     * last build (compared via SHA-256 digest).
     */
    public boolean isGrammarChanged(File grammarFile) throws IOException {
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        if (record == null || record.sha256 == null || !grammarFile.exists()) {
            return true;
        }
        String current = sha256HexCached(grammarFile);
        return !current.equals(record.sha256);
    }

    /**
     * Returns {@code true} if any expected output file recorded for the given
     * grammar is missing from disk.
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
     */
    public void clearGeneratedOutputs(File grammarFile) {
        String key = getRelativePath(grammarFile);
        GrammarRecord record = grammarRecords.get(key);
        if (record != null) {
            record.expectedOutputs.clear();
        }
    }

    /**
     * Snapshots previously recorded {@code out:}-relative output refs for
     * {@code grammarFile} when the configured output directory matches the
     * directory stored in the status file (never returning {@code abs:} refs).
     *
     * @param grammarFile grammar about to be re-processed
     * @return immutable snapshot of prior {@code out:} relative output refs
     */
    Set<String> snapshotRelativeOutputs(File grammarFile) {
        if (!isSameOutputDirectory()) {
            return Collections.emptySet();
        }
        GrammarRecord record = grammarRecords.get(getRelativePath(grammarFile));
        if (record == null || record.expectedOutputs.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> snapshot = new LinkedHashSet<String>();
        for (String ref : record.expectedOutputs) {
            if (ref.startsWith("out:")) {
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
        if (priorRelOutputs == null || priorRelOutputs.isEmpty() || !isSameOutputDirectory()) {
            return Collections.emptyList();
        }
        Path outputDirReal;
        try {
            outputDirReal = outputDirectory.toPath().toRealPath();
        }
        catch (IOException ex) {
            log.warn("Could not resolve output directory real path for stale output cleanup (" + ex + ")");
            return Collections.emptyList();
        }
        String key = getRelativePath(grammarFile);
        GrammarRecord record = grammarRecords.get(key);
        Set<String> currentOutputs = record != null ? record.expectedOutputs : Collections.<String>emptySet();
        List<File> deleted = new ArrayList<File>();
        for (String ref : priorRelOutputs) {
            if (!ref.startsWith("out:") || currentOutputs.contains(ref)) {
                continue;
            }
            Path candidate;
            try {
                candidate = resolveWithinBase(outputDirectory, ref.substring(4), ref).toPath();
            }
            catch (IllegalArgumentException ex) {
                log.warn("Skipping stale output outside outputDirectory: " + ref);
                continue;
            }
            if (!Files.exists(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || Files.isDirectory(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(candidate)) {
                continue;
            }
            try {
                Path realTarget = candidate.toRealPath();
                if (!realTarget.startsWith(outputDirReal)) {
                    log.warn("Refusing to delete stale output resolving outside outputDirectory: " + candidate);
                    continue;
                }
                if (Files.deleteIfExists(candidate)) {
                    invalidateDigestCache(candidate.toFile());
                    log.debug("  Deleted stale generated output: " + candidate);
                    deleted.add(candidate.toFile());
                }
            }
            catch (IOException ex) {
                log.warn("Could not delete stale generated output " + candidate + " (" + ex + ")");
                if (record != null) {
                    record.expectedOutputs.add(ref);
                }
            }
        }
        return deleted;
    }

    private boolean isSameOutputDirectory() {
        return outputDirectory != null
            && loadedOutputDir != null
            && loadedOutputDir.equals(normalizedDirPath(outputDirectory));
    }

    private static String normalizedDirPath(File dir) {
        return dir.toPath().toAbsolutePath().normalize().toString();
    }

    /**
     * Records a file generated while compiling {@code grammarFile}.
     */
    public void recordGeneratedOutput(File grammarFile, File outputFile) {
        invalidateDigestCache(outputFile);
        if (grammarFile == null || outputFile == null) {
            return;
        }
        String key = safeRelativePath(grammarFile);
        if (key == null) {
            return;
        }
        GrammarRecord record = grammarRecords.get(key);
        if (record == null) {
            record = new GrammarRecord("");
            grammarRecords.put(key, record);
        }
        record.expectedOutputs.add(encodeOutputPath(outputFile));
    }

    public void save() throws IOException {
        if (dependencyRecords.isEmpty() && grammarRecords.isEmpty()) {
            return;
        }
        log.debug("Persisting grammars dependency status: " + statusFile);
        File parent = statusFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        Properties props = new Properties();
        props.setProperty(FORMAT_VERSION_KEY, FORMAT_VERSION);
        props.setProperty(CONFIG_SHA256_KEY, configFingerprint);
        if (outputDirectory != null) {
            props.setProperty(OUTPUT_DIR_KEY, normalizedDirPath(outputDirectory));
        }

        writeDependencyProperties(props);
        writeGrammarProperties(props);

        try (BufferedWriter writer = Files.newBufferedWriter(statusFile.toPath(), StandardCharsets.UTF_8)) {
            props.store(writer, "ANTLR 4 Maven Plugin incremental build state (SHA-256)");
        }
    }

    private void writeDependencyProperties(Properties props) {
        int idx = 0;
        for (Map.Entry<File, DependencyRecord> entry : dependencyRecords.entrySet()) {
            String prefix = "dep." + idx + ".";
            props.setProperty(prefix + "file", encodeDependencyFile(entry.getKey()));
            props.setProperty(prefix + "sha256", entry.getValue().sha256);
            int uIdx = 0;
            for (String usage : entry.getValue().usages) {
                props.setProperty(prefix + "usages." + uIdx, usage);
                uIdx++;
            }
            props.setProperty(prefix + "usages.count", Integer.toString(uIdx));
            idx++;
        }
        props.setProperty(DEP_COUNT_KEY, Integer.toString(idx));
    }

    private void writeGrammarProperties(Properties props) {
        int idx = 0;
        for (Map.Entry<String, GrammarRecord> entry : grammarRecords.entrySet()) {
            GrammarRecord rec = entry.getValue();
            if (rec.sha256 == null || rec.sha256.isEmpty()) {
                continue;
            }
            String prefix = "grammar." + idx + ".";
            props.setProperty(prefix + "path", entry.getKey());
            props.setProperty(prefix + "sha256", rec.sha256);
            int oIdx = 0;
            for (String outRef : rec.expectedOutputs) {
                props.setProperty(prefix + "outputs." + oIdx, outRef);
                oIdx++;
            }
            props.setProperty(prefix + "outputs.count", Integer.toString(oIdx));
            idx++;
        }
        props.setProperty(GRAMMAR_COUNT_KEY, Integer.toString(idx));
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
            GrammarRecord rec = grammarRecords.get(relPath);
            if (rec == null) {
                rec = new GrammarRecord(digest);
                grammarRecords.put(relPath, rec);
            }
            else {
                rec.sha256 = digest;
            }

            Collection<String> usages = findUsages(relPath);
            if (!usages.isEmpty()) {
                dependencyRecords.put(grammarFile, new DependencyRecord(digest, usages));
                log.debug("  " + relPath + " used by " + usages);
            }
        }
        grammarRecords.keySet().retainAll(activeGrammarPaths);

        for (File importFile : importGrammarFiles) {
            Collection<String> usages = findUsages(importFile.getName());
            if (!usages.isEmpty()) {
                dependencyRecords.put(importFile, new DependencyRecord(sha256HexCached(importFile), usages));
                log.debug("  " + importFile.getName() + " imported by " + usages);
            }
        }

        stateLoaded = true;
        loadedConfigFingerprint = configFingerprint;
        return this;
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

            if (rec.usages.contains(grammarPath)) {
                if (!depGrammarFile.exists() || !sha256HexCached(depGrammarFile).equals(rec.sha256)) {
                    log.debug("  " + grammarPath + ": dependency " + depGrammarFile.getName() + " changed");
                    return true;
                }
            }
        }

        return false;
    }

    private String getRelativePath(File grammarFile) {
        if (libDirectory != null && isInsideDirectory(libDirectory, grammarFile)) {
            return grammarFile.getName();
        }
        if (packageName != null) {
            return packageName + grammarFile.getName();
        }
        String path = MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
        return path + grammarFile.getName();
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
        return candidate.toPath().toAbsolutePath().normalize()
            .startsWith(dir.toPath().toAbsolutePath().normalize());
    }

    /**
     * Returns the grammar file names that directly or indirectly use the given
     * grammar, safely guarding against cyclic import/{@code tokenVocab} graphs.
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
                if (option.getType() != ANTLRParser.ASSIGN) {
                    continue;
                }
                String key = option.getChild(0).getText();
                if (!"tokenVocab".equals(key)) {
                    continue;
                }
                String name = stripQuotes(option.getChild(1).getText());
                String grammarName = stripPath(name);
                String grammarPath = MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
                File depGrammarFile = resolve(grammarName, grammarPath);
                if (packageName != null) {
                    grammarPath = packageName;
                }
                graph.addEdge(getRelativePath(depGrammarFile), grammarPath + grammarFile.getName());
            }
        }
    }

    private File resolve(String name, String path) {
        File file = new File(sourceDirectory, path + name + ".g4");
        if (file.exists()) {
            return file;
        }
        file = new File(libDirectory, name + ".g4");
        if (file.exists()) {
            return file;
        }
        return new File(libDirectory, name + ".tokens");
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
            log.warn("Could not load grammar dependency status information (" + ex + "); forcing rebuild");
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
            stateLoaded = true;
        }
        catch (RuntimeException ex) {
            dependencyRecords.clear();
            grammarRecords.clear();
            loadedOutputDir = null;
            stateLoaded = false;
            log.warn("Corrupt grammar dependency status information (" + ex + "); forcing rebuild");
        }
    }

    private void loadDependencyProperties(Properties props) {
        int maxCount = props.size();
        int depCount = parseBoundedNonNegativeInt(props.getProperty(DEP_COUNT_KEY, "0"), maxCount);
        for (int i = 0; i < depCount; i++) {
            String prefix = "dep." + i + ".";
            String encodedFile = props.getProperty(prefix + "file");
            String sha = props.getProperty(prefix + "sha256");
            if (encodedFile == null || sha == null) {
                throw new IllegalArgumentException("Missing dependency entry " + i);
            }
            int uCount = parseBoundedNonNegativeInt(props.getProperty(prefix + "usages.count", "0"), maxCount);
            List<String> usages = new ArrayList<String>();
            for (int j = 0; j < uCount; j++) {
                String u = props.getProperty(prefix + "usages." + j);
                if (u != null) {
                    usages.add(u);
                }
            }
            dependencyRecords.put(decodeDependencyFile(encodedFile), new DependencyRecord(sha, usages));
        }
    }

    private void loadGrammarProperties(Properties props) {
        int maxCount = props.size();
        int grammarCount = parseBoundedNonNegativeInt(props.getProperty(GRAMMAR_COUNT_KEY, "0"), maxCount);
        for (int i = 0; i < grammarCount; i++) {
            String prefix = "grammar." + i + ".";
            String relPath = props.getProperty(prefix + "path");
            String sha = props.getProperty(prefix + "sha256");
            if (relPath == null || sha == null) {
                throw new IllegalArgumentException("Missing grammar entry " + i);
            }
            GrammarRecord rec = new GrammarRecord(sha);
            int oCount = parseBoundedNonNegativeInt(props.getProperty(prefix + "outputs.count", "0"), maxCount);
            for (int j = 0; j < oCount; j++) {
                String outRef = props.getProperty(prefix + "outputs." + j);
                if (outRef != null && !outRef.isEmpty()) {
                    // Validate path containment eagerly so poisoned entries trigger full rebuild on load.
                    resolveRecordedOutput(outRef);
                    rec.expectedOutputs.add(outRef);
                }
            }
            grammarRecords.put(relPath, rec);
        }
    }

    private static int parseBoundedNonNegativeInt(String value, int maxCount) {
        int parsed = Integer.parseInt(value.trim());
        if (parsed < 0 || parsed > maxCount) {
            throw new IllegalArgumentException("Out-of-bounds count: " + parsed + " (max " + maxCount + ")");
        }
        return parsed;
    }

    private String encodeDependencyFile(File file) {
        if (libDirectory != null && isInsideDirectory(libDirectory, file)) {
            return "lib:" + relativize(libDirectory, file);
        }
        if (sourceDirectory != null && isInsideDirectory(sourceDirectory, file)) {
            return "src:" + relativize(sourceDirectory, file);
        }
        return "abs:" + file.getPath();
    }

    private File decodeDependencyFile(String encoded) {
        if (encoded.startsWith("lib:") && libDirectory != null) {
            return resolveWithinBase(libDirectory, encoded.substring(4), encoded);
        }
        if (encoded.startsWith("src:") && sourceDirectory != null) {
            return resolveWithinBase(sourceDirectory, encoded.substring(4), encoded);
        }
        if (encoded.startsWith("abs:")) {
            return new File(encoded.substring(4));
        }
        return new File(encoded);
    }

    private String encodeOutputPath(File outputFile) {
        if (outputDirectory != null) {
            Path base = outputDirectory.toPath().toAbsolutePath().normalize();
            Path target = outputFile.toPath().toAbsolutePath().normalize();
            if (target.startsWith(base)) {
                return "out:" + base.relativize(target).toString();
            }
        }
        return "abs:" + outputFile.getPath();
    }

    private File resolveRecordedOutput(String encoded) {
        if (encoded.startsWith("out:") && outputDirectory != null) {
            return resolveWithinBase(outputDirectory, encoded.substring(4), encoded);
        }
        if (encoded.startsWith("abs:")) {
            return new File(encoded.substring(4));
        }
        return outputDirectory != null
            ? resolveWithinBase(outputDirectory, encoded, encoded)
            : new File(encoded);
    }

    private static File resolveWithinBase(File baseDir, String relativePath, String encoded) {
        Path base = baseDir.toPath().toAbsolutePath().normalize();
        Path resolved = base.resolve(relativePath).normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException("Status path escapes base directory: " + encoded);
        }
        return resolved.toFile();
    }

    private static String relativize(File baseDir, File file) {
        return baseDir.toPath().toAbsolutePath().normalize()
            .relativize(file.toPath().toAbsolutePath().normalize()).toString();
    }

    /** Package-private test helper for seeding cyclic edges in unit tests. */
    void addDependencyEdgeForTest(String from, String to) {
        graph.addEdge(from, to);
    }

    /** Package-private helper exposing recorded output refs for unit tests. */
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
