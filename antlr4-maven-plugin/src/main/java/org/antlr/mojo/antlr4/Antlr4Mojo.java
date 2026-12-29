/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.compiler.util.scan.InclusionScanException;
import org.codehaus.plexus.compiler.util.scan.SimpleSourceInclusionScanner;
import org.codehaus.plexus.compiler.util.scan.SourceInclusionScanner;
import org.codehaus.plexus.compiler.util.scan.mapping.SuffixMapping;
import org.sonatype.plexus.build.incremental.BuildContext;

import javax.inject.Inject;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Parses ANTLR 4 grammar files {@code *.g4} and transforms them into Java
 * source files.
 *
 * @author Sam Harwell
 */
@Mojo(
	name = "antlr4",
	defaultPhase = LifecyclePhase.GENERATE_SOURCES,
	requiresDependencyResolution = ResolutionScope.COMPILE,
	requiresProject = true,
	threadSafe = true)
public class Antlr4Mojo extends AbstractMojo {
	private static final String[] EMPTY_STRING_ARRAY = new String[0];

	// First, let's deal with the options that the ANTLR tool itself
    // can be configured by.
    //

    /**
     * If set to true then the ANTLR tool will generate a description of the ATN
     * for each rule in <a href="http://www.graphviz.org">Dot format</a>.
     */
    @Parameter(property = "antlr4.atn", defaultValue = "false")
    protected boolean atn;

	/**
	 * specify grammar file encoding; e.g., euc-jp
	 */
	@Parameter(property = "project.build.sourceEncoding")
	protected String inputEncoding;

	/**
	 * specify output file encoding; defaults to source encoding
	 */
	@Parameter(property = "project.build.sourceEncoding")
	protected String outputEncoding;

	/**
	 * Generate parse tree listener interface and base class.
	 */
	@Parameter(property = "antlr4.listener", defaultValue = "true")
	protected boolean listener;

	/**
	 * Generate parse tree visitor interface and base class.
	 */
	@Parameter(property = "antlr4.visitor", defaultValue = "false")
	protected boolean visitor;

	/**
	 * Treat warnings as errors.
	 */
	@Parameter(property = "antlr4.treatWarningsAsErrors", defaultValue = "false")
	protected boolean treatWarningsAsErrors;

	/**
	 * Use the ATN simulator for all predictions.
	 */
	@Parameter(property = "antlr4.forceATN", defaultValue = "false")
	protected boolean forceATN;

	/**
	 * Generate all output directly into the configured output directory
	 * regardless of grammar paths or package ({@code -Xexact-output-dir}).
	 */
	@Parameter(property = "antlr4.exactOutputDir", defaultValue = "false")
	protected boolean exactOutputDir;

	/**
	 * Specify output style for messages in {@code antlr}, {@code gnu}, or
	 * {@code vs2005} format ({@code -message-format}).
	 */
	@Parameter(property = "antlr4.messageFormat")
	protected String messageFormat;

	/**
	 * Show exception details when available for errors and warnings
	 * ({@code -long-messages}).
	 */
	@Parameter(property = "antlr4.longMessages", defaultValue = "false")
	protected boolean longMessages;

	/**
	 * A list of grammar options to explicitly specify to the tool. These
	 * options are passed to the tool using the
	 * <code>-D&lt;option&gt;=&lt;value&gt;</code> syntax.
	 */
	@Parameter
	protected Map<String, String> options;

	/**
	 * When {@code true}, passes {@code -split-parser} to the ANTLR tool so Java
	 * parsers are split into {@code <Parser>.java}, {@code <Parser>Contexts.java},
	 * and {@code <Parser>DFA.java}.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.splitParser", defaultValue = "false")
	protected boolean splitParser;

	/**
	 * When {@code true}, passes {@code -static-lexer-dfa} to the ANTLR tool so
	 * Java lexers embed lazily decoded AOT static ASCII DFA tables.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.staticLexerDfa", defaultValue = "false")
	protected boolean staticLexerDfa;

	/**
	 * When {@code true}, passes {@code -static-parser-dfa} to the ANTLR tool so
	 * Java parsers embed lazily decoded AOT bounded hybrid SLL DFA tables.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.staticParserDfa", defaultValue = "false")
	protected boolean staticParserDfa;

	/**
	 * A list of additional command line arguments to pass to the ANTLR tool.
	 */
	@Parameter
	protected List<String> arguments;

    /* --------------------------------------------------------------------
     * The following are Maven specific parameters, rather than specific
     * options that the ANTLR tool can use.
     */

	/**
	 * Provides an explicit list of all the grammars that should be included in
	 * the generate phase of the plugin. Note that the plugin is smart enough to
	 * realize that imported grammars should be included but not acted upon
	 * directly by the ANTLR Tool.
	 * <p>
	 * A set of Ant-like inclusion patterns used to select files from the source
	 * directory for processing. By default, the pattern
	 * <code>**&#47;*.g4</code> is used to select grammar files.
	 * </p>
	 */
    @Parameter
    protected Set<String> includes = new HashSet<String>();
    /**
     * A set of Ant-like exclusion patterns used to prevent certain files from
     * being processed. By default, this set is empty such that no files are
     * excluded.
     */
    @Parameter
    protected Set<String> excludes = new HashSet<String>();
    /**
     * The current Maven project.
     */
    @Parameter(property = "project", required = true, readonly = true)
    protected MavenProject project;

	/**
	 * Specifies whether sources are added to the {@code compile} or
	 * {@code test} scope.
	 */
	@Parameter(property = "antlr4.generateTestSources", defaultValue = "false")
	private boolean generateTestSources;

	/**
	 * When {@code true}, buffers regenerated output files in memory and skips
	 * writing through {@link BuildContext#newFileOutputStream(File)} whenever
	 * the destination already exists as a regular file with byte-identical
	 * content, preserving modification timestamps for downstream incremental
	 * builds.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.preserveUnchangedOutputs", defaultValue = "false")
	protected boolean preserveUnchangedOutputs;

    /**
     * The directory where the ANTLR grammar files ({@code *.g4}) are located.
     */
	@Parameter(defaultValue = "${basedir}/src/main/antlr4")
    private File sourceDirectory;

    /**
     * Specify output directory where the Java files are generated.
     */
	@Parameter(defaultValue = "${project.build.directory}/generated-sources/antlr4")
    private File outputDirectory;

    /**
     * Specify location of imported grammars and tokens files.
     */
	@Parameter(defaultValue = "${basedir}/src/main/antlr4/imports")
    private File libDirectory;

    /**
     * The directory where build status information is located.
     */
    @Parameter(defaultValue = "${project.build.directory}/maven-status/antlr4", readonly=true)
    private File statusDirectory;

    /**
     * The current Maven Mojo execution, used to isolate incremental status
     * files across multiple {@code <execution>} blocks sharing a build directory.
     */
    @Parameter(defaultValue = "${mojoExecution}", readonly = true)
    private MojoExecution mojoExecution;

	@Inject
	private BuildContext buildContext;

    /**
     * Returns the directory that holds the input grammars.
     *
     * @return the directory that holds the input grammars
     */
    public File getSourceDirectory() {
        return sourceDirectory;
    }

    /**
     * Returns the directory where generated sources are written.
     *
     * @return the directory where generated sources are written
     */
    public File getOutputDirectory() {
        return outputDirectory;
    }

    /**
     * Returns the directory of imported grammars and token files.
     *
     * @return the directory of imported grammars and token files
     */
    public File getLibDirectory() {
        return libDirectory;
    }

    /**
     * Registers {@code outputDir} as a compile or test-compile source root, following {@code generateTestSources}.
     *
     * @param outputDir directory to register as a source root
     */
    void addSourceRoot(File outputDir) {
		if (generateTestSources) {
			project.addTestCompileSourceRoot(outputDir.getPath());
		}
		else {
			project.addCompileSourceRoot(outputDir.getPath());
		}
    }

    /**
     * An instance of the ANTLR tool build
     */
    protected Tool tool;

    /**
     * The main entry point for this Mojo, it is responsible for converting
     * ANTLR 4.x grammars into the target language specified by the grammar.
     *
     * @exception MojoExecutionException if a configuration or grammar error causes
     * the code generation process to fail
     * @exception MojoFailureException if an instance of the ANTLR 4 {@link Tool}
     * cannot be created
     */
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        Log log = getLog();
        outputEncoding = validateEncoding(outputEncoding);
        if (inputEncoding != null && !inputEncoding.isEmpty()) {
            inputEncoding = validateEncoding(inputEncoding);
        }
        logDebugConfiguration(log);

        if (!sourceDirectory.isDirectory()) {
            log.info("No ANTLR 4 grammars to compile in " + sourceDirectory.getAbsolutePath());
            return;
        }

        File outputDir = getOutputDirectory();
        if (!outputDir.exists()) {
            outputDir.mkdirs();
        }

        List<String> commandArgs = getCommandArguments();
        GrammarDependencies dependencies = new GrammarDependencies(
            sourceDirectory, libDirectory, outputDir, arguments,
            getDependenciesStatusFile(), computeConfigFingerprintOrThrow(), log);

        Set<File> grammarFiles;
        Set<File> importGrammarFiles;
        List<List<String>> argumentSets;
        Map<File, Set<String>> priorOutputs = new LinkedHashMap<File, Set<String>>();
        Map<String, StaleOutputPruner.DeletedGrammarSnapshot> deletedSnapshots;
        try {
            grammarFiles = getGrammarFiles();
            deletedSnapshots = dependencies.snapshotDeletedGrammars(grammarFiles);
            importGrammarFiles = getImportFiles();
            argumentSets = processGrammarFiles(commandArgs, grammarFiles, dependencies, priorOutputs);
        } catch (Exception e) {
            log.error(e);
            throw new MojoExecutionException("Fatal error occured while evaluating the names of the grammar files to analyze", e);
        }

        log.debug("Output directory base will be " + outputDirectory.getAbsolutePath());
        log.info("ANTLR 4: Processing source directory " + sourceDirectory.getAbsolutePath());
        runToolArgumentSets(argumentSets, grammarFiles, importGrammarFiles, dependencies, log);

        for (Map.Entry<File, Set<String>> entry : priorOutputs.entrySet()) {
            for (File stale : dependencies.pruneStaleOutputs(entry.getKey(), entry.getValue())) {
                buildContext.refresh(stale);
            }
        }
        StaleOutputPruner.PruneResult deletedPrune =
            dependencies.pruneDeletedGrammars(deletedSnapshots, !argumentSets.isEmpty());
        for (File stale : deletedPrune.deletedFiles) {
            buildContext.refresh(stale);
        }

        if (project != null) {
            // Tell Maven that there are some new source files underneath the output directory.
            addSourceRoot(this.getOutputDirectory());
        }

        if (!argumentSets.isEmpty() || deletedPrune.stateDirty) {
            saveDependencyStatus(dependencies, log);
        }
    }

    private void logDebugConfiguration(Log log) {
        if (!log.isDebugEnabled()) {
            return;
        }
        logPatternSet(log, "ANTLR: Exclude: ", excludes);
        logPatternSet(log, "ANTLR: Include: ", includes);
        log.debug("ANTLR: Output: " + outputDirectory);
        log.debug("ANTLR: Library: " + libDirectory);
    }

    private static void logPatternSet(Log log, String prefix, Set<String> patterns) {
        if (patterns == null) {
            return;
        }
        for (String pattern : patterns) {
            log.debug(prefix + pattern);
        }
    }

    private String computeConfigFingerprintOrThrow() throws MojoExecutionException {
        try {
            return computeConfigFingerprint();
        } catch (IOException ex) {
            throw new MojoExecutionException("Failed to compute ANTLR 4 configuration digest", ex);
        }
    }

    private void runToolArgumentSets(List<List<String>> argumentSets, Set<File> grammarFiles,
                                     Set<File> importGrammarFiles, GrammarDependencies dependencies,
                                     Log log) throws MojoExecutionException, MojoFailureException {
        boolean analyzed = false;
        Map<String, GrammarRootAST> parsedAstCache = new HashMap<String, GrammarRootAST>();
        for (List<String> args : argumentSets) {
            CustomTool customTool = createToolInstance(args, dependencies, parsedAstCache, log);
            tool = customTool;
            if (!analyzed) {
                customTool.setCapturingParsedAsts(true);
                try {
                    analyzeDependencies(dependencies, grammarFiles, importGrammarFiles, log);
                }
                finally {
                    customTool.setCapturingParsedAsts(false);
                }
                analyzed = true;
            }
            tool.inputDirectory = sourceDirectory;
            tool.processGrammarsOnCommandLine();
            if (tool.getNumErrors() > 0) {
                throw new MojoExecutionException("ANTLR 4 caught " + tool.getNumErrors() + " build errors.");
            }
        }
    }

    private Tool createToolInstance(List<String> args, GrammarDependencies dependencies, Log log)
            throws MojoFailureException {
        return createToolInstance(args, dependencies, null, log);
    }

    private CustomTool createToolInstance(List<String> args, GrammarDependencies dependencies,
                                          Map<String, GrammarRootAST> parsedAstCache, Log log)
            throws MojoFailureException {
        try {
            return new CustomTool(args.toArray(EMPTY_STRING_ARRAY), dependencies, parsedAstCache, buildContext, sourceDirectory);
        } catch (Exception e) {
            log.error("The attempt to create the ANTLR 4 build tool failed, see exception report for details", e);
            throw new MojoFailureException("Error creating an instanceof the ANTLR tool.", e);
        }
    }

    private void analyzeDependencies(GrammarDependencies dependencies, Set<File> grammarFiles,
                                     Set<File> importGrammarFiles, Log log) throws MojoFailureException {
        try {
            dependencies.analyze(grammarFiles, importGrammarFiles, tool);
        } catch (Exception e) {
            log.error("Dependency analysis failed, see exception report for details", e);
            throw new MojoFailureException("Dependency analysis failed.", e);
        }
    }

    private static void saveDependencyStatus(GrammarDependencies dependencies, Log log) {
        try {
            dependencies.save();
        } catch (IOException ex) {
            log.warn("Could not save grammar dependency status", ex);
        }
    }

	private List<String> getCommandArguments() {
		List<String> args = new ArrayList<String>();
		File outputDir = getOutputDirectory();
		if (outputDir != null) {
			appendOption(args, "-o", outputDir.getAbsolutePath());
		}
		File libDir = getLibDirectory();
		if (libDir != null && libDir.isDirectory()) {
			appendOption(args, "-lib", libDir.getAbsolutePath());
		}
		if (inputEncoding != null && !inputEncoding.isEmpty()) {
			outputEncoding = inputEncoding;
			appendOption(args, "-encoding", inputEncoding);
		}
		appendFlag(args, atn, "-atn");
		args.add(listener ? "-listener" : "-no-listener");
		args.add(visitor ? "-visitor" : "-no-visitor");
		appendFlag(args, treatWarningsAsErrors, "-Werror");
		appendFlag(args, forceATN, "-Xforce-atn");
		appendFlag(args, exactOutputDir, "-Xexact-output-dir");
		String fmt = trimmedOrEmpty(messageFormat);
		if (!fmt.isEmpty()) {
			appendOption(args, "-message-format", fmt);
		}
		appendFlag(args, longMessages, "-long-messages");
		appendFlag(args, splitParser, "-split-parser");
		appendFlag(args, staticLexerDfa, "-static-lexer-dfa");
		appendFlag(args, staticParserDfa, "-static-parser-dfa");
		appendOptionsAndArguments(args);
		return args;
	}

	private static void appendFlag(List<String> args, boolean enabled, String flag) {
		if (enabled) {
			args.add(flag);
		}
	}

	private static void appendOption(List<String> args, String flag, String value) {
		args.add(flag);
		args.add(value);
	}

	private void appendOptionsAndArguments(List<String> args) {
		if (options != null) {
			for (Map.Entry<String, String> option : options.entrySet()) {
				if (option.getKey() != null) {
					args.add("-D" + option.getKey() + "=" + option.getValue());
				}
			}
		}
		if (arguments != null) {
			args.addAll(arguments);
		}
	}

    @NotNull
    private List<List<String>> processGrammarFiles(List<String> args, Set<File> grammarFiles,
                                                   GrammarDependencies dependencies,
                                                   Map<File, Set<String>> priorOutputs) throws IOException {
        Set<File> toProcess = new HashSet<File>();
        boolean configChanged = dependencies.isConfigChanged();
        for (File grammarFile : grammarFiles) {
            if (!needsProcessing(grammarFile, dependencies, configChanged)) {
                continue;
            }
            Set<String> prev = dependencies.snapshotRelativeOutputs(grammarFile);
            if (!prev.isEmpty()) {
                priorOutputs.put(grammarFile, prev);
            }
            dependencies.clearGeneratedOutputs(grammarFile);
            toProcess.add(grammarFile);
        }

        if (toProcess.isEmpty()) {
            getLog().info("No grammars to process");
            return Collections.emptyList();
        }

        MultiMap<String, File> grammarFileByFolder = new MultiMap<String, File>();
        for (File grammarFile : toProcess) {
            buildContext.refresh(grammarFile);
            buildContext.removeMessages(grammarFile);
            getLog().debug("Grammar file '" + grammarFile.getPath() + "' detected.");
            String relPathBase = MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
            getLog().debug("  ... relative path is: " + relPathBase + grammarFile.getName());
            grammarFileByFolder.map(relPathBase, grammarFile);
        }

        List<List<String>> result = new ArrayList<List<String>>();
        for (Map.Entry<String, List<File>> entry : grammarFileByFolder.entrySet()) {
            List<String> folderArgs = new ArrayList<String>(args);
            if (!folderArgs.contains("-package") && !entry.getKey().isEmpty()) {
                appendOption(folderArgs, "-package", getPackageName(entry.getKey()));
            }
            for (File file : entry.getValue()) {
                folderArgs.add(entry.getKey() + file.getName());
            }
            result.add(folderArgs);
        }
        return result;
    }

    private Set<File> getImportFiles() throws InclusionScanException {
        if (!libDirectory.exists()) {
            return Collections.emptySet();
        }
        Set<String> importIncludes = new HashSet<String>(Arrays.asList("*.g4", "*.tokens"));
        SourceInclusionScanner scan = new SimpleSourceInclusionScanner(importIncludes, Collections.<String>emptySet());
        scan.addSourceMapping(new SuffixMapping("G4", "g4"));
        return scan.getIncludedSources(libDirectory, null);
    }

    private Set<File> getGrammarFiles() throws InclusionScanException {
        // Copy injected excludes so shared/immutable Maven collections are never mutated.
        Set<String> effectiveExcludes = excludes != null ? new HashSet<String>(excludes) : new HashSet<String>();
        effectiveExcludes.add("imports/**");
        SourceInclusionScanner scan = new SimpleSourceInclusionScanner(getIncludesPatterns(), effectiveExcludes);
        scan.addSourceMapping(new SuffixMapping("g4", Collections.<String>emptySet()));
        return scan.getIncludedSources(sourceDirectory, null);
    }

    private static String getPackageName(String relativeFolderPath) {
        if (relativeFolderPath.contains("..")) {
            throw new UnsupportedOperationException("Cannot handle relative paths containing '..'");
        }
        List<String> parts = new ArrayList<String>(Arrays.asList(relativeFolderPath.split("[/\\\\\\.]+")));
        parts.removeAll(Collections.singleton(""));
        return Utils.join(parts.iterator(), ".");
    }

    /**
     * Returns the include patterns that select grammar files, using every {@code .g4} file when none were configured.
     *
     * @return the include patterns that select grammar files, using every {@code .g4} file when none were configured
     */
    public Set<String> getIncludesPatterns() {
        return (includes == null || includes.isEmpty()) ? Collections.singleton("**/*.g4") : includes;
    }

    private File getDependenciesStatusFile() {
        if (!statusDirectory.exists()) {
            statusDirectory.mkdirs();
        }
        return new File(statusDirectory, StaleOutputPruner.statusFileName(mojoExecution));
    }

	private boolean needsProcessing(File grammarFile,
									GrammarDependencies dependencies,
									boolean configChanged) throws IOException {
		return configChanged
			|| !dependencies.hasGrammarRecord(grammarFile)
			|| dependencies.isDependencyChanged(grammarFile)
			|| dependencies.isGrammarChanged(grammarFile)
			|| dependencies.areExpectedOutputsMissing(grammarFile);
	}

	private String computeConfigFingerprint() throws IOException {
		StringBuilder sb = new StringBuilder(256);
		appendProperty(sb, "version", Tool.VERSION);
		appendProperty(sb, "atn", atn);
		appendProperty(sb, "listener", listener);
		appendProperty(sb, "visitor", visitor);
		appendProperty(sb, "treatWarningsAsErrors", treatWarningsAsErrors);
		appendProperty(sb, "forceATN", forceATN);
		appendProperty(sb, "exactOutputDir", exactOutputDir);
		appendProperty(sb, "messageFormat", trimmedOrEmpty(messageFormat));
		appendProperty(sb, "longMessages", longMessages);
		appendProperty(sb, "splitParser", splitParser);
		if (staticLexerDfa) {
			appendProperty(sb, "staticLexerDfa", true);
		}
		if (staticParserDfa) {
			appendProperty(sb, "staticParserDfa", true);
		}
		appendProperty(sb, "inputEncoding", trimmedOrEmpty(inputEncoding));
		appendProperty(sb, "outputEncoding", trimmedOrEmpty(outputEncoding));
		appendProperty(sb, "outputDir", MojoUtils.normalizedPathString(outputDirectory));
		appendProperty(sb, "libDir", MojoUtils.normalizedPathString(libDirectory));
		appendSortedOptions(sb);
		if (arguments != null) {
			for (String arg : arguments) {
				sb.append("arg:").append(arg).append('\n');
			}
		}
		return MojoUtils.sha256Hex(sb.toString());
	}

	private static void appendProperty(StringBuilder sb, String key, Object value) {
		sb.append(key).append('=').append(value).append('\n');
	}

	private static String trimmedOrEmpty(String value) {
		return value != null ? value.trim() : "";
	}

	private void appendSortedOptions(StringBuilder sb) {
		if (options == null || options.isEmpty()) {
			return;
		}
		Map<String, String> sorted = new TreeMap<String, String>();
		for (Map.Entry<String, String> entry : options.entrySet()) {
			if (entry.getKey() != null) {
				sorted.put(entry.getKey(), entry.getValue());
			}
		}
		for (Map.Entry<String, String> entry : sorted.entrySet()) {
			appendProperty(sb, "opt:" + entry.getKey(), entry.getValue());
		}
	}

	private final class CustomTool extends Tool {
		private final GrammarDependencies dependencies;
		private final Map<String, GrammarRootAST> parsedAstCache;
		private final BuildContext toolBuildContext;
		private final File toolSourceDirectory;
		private boolean capturingParsedAsts;

		/**
		 * Creates a custom tool from {@code args}, {@code dependencies}, {@code toolBuildContext}, {@code toolSourceDirectory}.
		 *
		 * @param args tool command-line arguments
		 * @param dependencies the dependencies
		 * @param toolBuildContext the tool build context
		 * @param toolSourceDirectory the tool source directory
		 */
		CustomTool(String[] args, GrammarDependencies dependencies,
				   BuildContext toolBuildContext, File toolSourceDirectory) {
			this(args, dependencies, null, toolBuildContext, toolSourceDirectory);
		}

		/**
		 * Creates a custom tool from {@code args}, {@code dependencies}, {@code parsedAstCache}, {@code toolBuildContext}, {@code toolSourceDirectory}.
		 *
		 * @param args tool command-line arguments
		 * @param dependencies the dependencies
		 * @param parsedAstCache the parsed AST cache
		 * @param toolBuildContext the tool build context
		 * @param toolSourceDirectory the tool source directory
		 */
		CustomTool(String[] args, GrammarDependencies dependencies,
				   Map<String, GrammarRootAST> parsedAstCache,
				   BuildContext toolBuildContext, File toolSourceDirectory) {
			super(args);
			this.dependencies = dependencies;
			this.parsedAstCache = parsedAstCache;
			this.toolBuildContext = toolBuildContext;
			this.toolSourceDirectory = toolSourceDirectory;
			addListener(new Antlr4ErrorLog(this, toolBuildContext, getLog()));
		}

		/**
		 * Sets {@code capturingParsedAsts}.
		 *
		 * @param capturing the capturing
		 */
		void setCapturingParsedAsts(boolean capturing) {
			this.capturingParsedAsts = capturing;
		}

		private File resolveFile(File base, String path) {
			File file = new File(path);
			return file.isAbsolute() ? file : new File(base, path);
		}

		private String normalizeGrammarKey(String fileName) {
			File base = inputDirectory != null ? inputDirectory : toolSourceDirectory;
			return MojoUtils.normalizedPathString(resolveFile(base, fileName));
		}

		/**
		 * Parses {@code fileName}. While capturing, stores a clean tree. After capturing, returns a stored tree when one remains.
		 *
		 * @param fileName path of the file to read or write
		 * @return the resulting {@code GrammarRootAST}
		 * @since 4.13.2.25
		 */
		@Override
		public GrammarRootAST parseGrammar(String fileName) {
			if (parsedAstCache == null || fileName == null) {
				return super.parseGrammar(fileName);
			}
			String key = normalizeGrammarKey(fileName);
			if (capturingParsedAsts) {
				int errorsBefore = getNumErrors();
				GrammarRootAST ast = super.parseGrammar(fileName);
				if (ast != null && !ast.hasErrors && getNumErrors() == errorsBefore) {
					parsedAstCache.put(key, ast);
				}
				return ast;
			}
			GrammarRootAST cached = parsedAstCache.remove(key);
			if (cached != null) {
				if (grammarOptions != null) {
					cached.cmdLineOptions = grammarOptions;
				}
				return cached;
			}
			return super.parseGrammar(fileName);
		}

		/**
		 * Compiles {@code g} for this Maven execution and records generated outputs.
		 *
		 * @param g grammar being processed
		 * @param gencode whether to emit target source after analysis
		 */
		@Override
		public void process(Grammar g, boolean gencode) {
			getLog().info("Processing grammar: " + g.fileName);
			super.process(g, gencode);
		}

		/**
		 * Opens a writer for {@code fileName}. A null output directory returns an in-memory writer.
		 *
		 * @param g grammar being processed
		 * @param fileName generated file name
		 * @return the writer for that file
		 * @throws IOException when the output file cannot be opened
		 */
		@Override
		public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
			if (outputDirectory == null) {
				return new StringWriter();
			}
			// Force .tokens files into the base output directory; other outputs follow grammar subdir.
			File outputDir = fileName.endsWith(CodeGenerator.VOCAB_FILE_EXTENSION)
				? new File(outputDirectory)
				: getOutputDirectory(g.fileName);
			File outputFile = new File(outputDir, fileName);

			int bufSize = (fileName.endsWith(".tokens") || fileName.endsWith(".interp")) ? 8192 : 16384;
			if (preserveUnchangedOutputs) {
				Writer writer = ContentPreservingOutputWriter.open(
					outputFile, outputEncoding, toolBuildContext, dependencies, parsedAstCache, bufSize);
				recordOutputForGrammar(g, outputFile);
				logWritingFile(outputFile);
				return writer;
			}

			if (!outputDir.exists()) {
				outputDir.mkdirs();
			}

			if (dependencies != null) {
				dependencies.invalidateDigestCache(outputFile);
			}
			if (parsedAstCache != null) {
				parsedAstCache.remove(MojoUtils.normalizedPathString(outputFile));
			}
			recordOutputForGrammar(g, outputFile);
			logWritingFile(outputFile);

			OutputStream outputStream = toolBuildContext.newFileOutputStream(outputFile);
			try {
				OutputStreamWriter writer = (outputEncoding != null && !outputEncoding.isEmpty())
					? new OutputStreamWriter(outputStream, outputEncoding)
					: new OutputStreamWriter(outputStream);
				return new BufferedWriter(writer, bufSize);
			}
			catch (Throwable t) {
				try {
					outputStream.close();
				}
				catch (Throwable suppressed) {
					t.addSuppressed(suppressed);
				}
				throw t;
			}
		}

		private void logWritingFile(File outputFile) {
			if (!getLog().isDebugEnabled()) {
				return;
			}
			Object display = (project != null && project.getBasedir() != null)
				? (Object) project.getBasedir().toURI().relativize(outputFile.toURI())
				: outputFile.getPath();
			getLog().debug("  Writing file: " + display);
		}

		private void recordOutputForGrammar(Grammar g, File outputFile) {
			if (dependencies == null || g == null) {
				return;
			}
			Grammar rootGrammar = g.originalGrammar != null ? g.originalGrammar : g;
			if (rootGrammar.fileName != null) {
				dependencies.recordGeneratedOutput(resolveFile(toolSourceDirectory, rootGrammar.fileName), outputFile);
			}
		}
	}

	/**
	 * Validates the given encoding.
	 *
	 * @param encoding the encoding name, or {@code null} for platform default
	 * @return the validated encoding name
	 */
	private String validateEncoding(String encoding) {
		return (encoding == null) ? Charset.defaultCharset().name() : Charset.forName(encoding.trim()).name();
	}
}
