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
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
	 * Specify grammar file encoding (for example, {@code UTF-8} or
	 * {@code euc-jp}); defaults to {@code ${project.build.sourceEncoding}}.
	 */
	@Parameter(property = "antlr4.inputEncoding", defaultValue = "${project.build.sourceEncoding}")
	protected String inputEncoding;

	/**
	 * Specify generated output file encoding; defaults to
	 * {@code ${project.build.sourceEncoding}} (falling back to
	 * {@link #inputEncoding} when left unset).
	 */
	@Parameter(property = "antlr4.outputEncoding", defaultValue = "${project.build.sourceEncoding}")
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
	 * When {@code true}, passes {@code -bounded-ll2} to the ANTLR tool so Java
	 * parsers emit opt-in bounded strong-{@code SLL(2)} dispatch helpers.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.boundedLl2", defaultValue = "false")
	protected boolean boundedLl2;

	/**
	 * When {@code true}, passes {@code -diag-ambiguity} to the ANTLR tool to
	 * emit verified static ambiguity and SLL-to-LL counterexample witnesses.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.diagAmbiguity", defaultValue = "false")
	protected boolean diagAmbiguity;

	/**
	 * Optional {@code .messages} file compiled into
	 * {@code <Grammar>ErrorMessages.java} via {@code -compile-error-messages}.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.compileErrorMessages")
	protected File compileErrorMessages;

	/**
	 * Optional {@code .messages} file validated via {@code -check-error-messages}.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.checkErrorMessages")
	protected File checkErrorMessages;

	/**
	 * When {@code true}, passes {@code -require-full-coverage} alongside
	 * {@code -check-error-messages}.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.requireFullCoverage", defaultValue = "false")
	protected boolean requireFullCoverage;

	/**
	 * When {@code true}, passes {@code -gen-ast} to generate opt-in typed Java 8
	 * AST hierarchies and iterative projectors.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.genAst", defaultValue = "false")
	protected boolean genAst;

	/**
	 * Optional companion {@code .ast} projection specification passed via
	 * {@code -ast-spec}.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.astSpec")
	protected File astSpec;

	/**
	 * When {@code true}, passes {@code -flat-cst} to emit opt-in zero-allocation
	 * {@code FlatCst} parser methods.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.flatCst", defaultValue = "false")
	protected boolean flatCst;

	/**
	 * When {@code true}, passes {@code -perf-lint} to run deterministic static
	 * grammar performance lints (zero-token cycles, predicate purity, unbounded lookahead).
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.perfLint", defaultValue = "false")
	protected boolean perfLint;

	/**
	 * When {@code true}, passes {@code -green-cst} to emit opt-in compiled
	 * incremental {@code GreenCst} parser methods.
	 *
	 * @since 4.13.2.25
	 */
	@Parameter(property = "antlr4.greenCst", defaultValue = "false")
	protected boolean greenCst;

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
    @Parameter(defaultValue = "${project}", required = true, readonly = true)
    protected MavenProject project;

	/**
	 * Specifies whether sources are added to the {@code compile} or
	 * {@code test} scope.
	 */
	@Parameter(property = "antlr4.generateTestSources", defaultValue = "false")
	private boolean generateTestSources;

	/**
	 * When {@code true}, buffers regenerated output files in memory and skips
	 * writing through {@code BuildContext.newFileOutputStream(File)} whenever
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
	@Parameter(defaultValue = "${project.basedir}/src/main/antlr4")
    private File sourceDirectory;

    /**
     * Specify output directory where the Java files are generated.
     */
	@Parameter(defaultValue = "${project.build.directory}/generated-sources/antlr4")
    private File outputDirectory;

    /**
     * Specify location of imported grammars and tokens files.
     */
	@Parameter(defaultValue = "${project.basedir}/src/main/antlr4/imports")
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
        if (inputEncoding != null && !inputEncoding.isEmpty()) {
            inputEncoding = validateEncoding(inputEncoding);
        }
        if ((outputEncoding == null || outputEncoding.isEmpty())
                && inputEncoding != null && !inputEncoding.isEmpty()) {
            outputEncoding = inputEncoding;
        }
        else {
            outputEncoding = validateEncoding(outputEncoding);
        }
        logDebugConfiguration(log);

        if (!sourceDirectory.isDirectory()) {
            log.info("No ANTLR 4 grammars to compile in " + sourceDirectory.getAbsolutePath());
            return;
        }

        File outputDir = getOutputDirectory();
        if (!outputDir.exists()) {
            try {
                Files.createDirectories(outputDir.toPath());
            }
            catch (IOException ex) {
                throw new MojoExecutionException("Failed to create output directory: " + outputDir, ex);
            }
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
		return Antlr4MojoArgsBuilder.buildCommandArguments(this);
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
				Antlr4MojoArgsBuilder.appendOption(folderArgs, "-package", getPackageName(entry.getKey()));
			}
			for (File file : entry.getValue()) {
				folderArgs.add(entry.getKey() + file.getName());
			}
			result.add(folderArgs);
		}
		return result;
	}

	private Set<File> getImportFiles() throws IOException {
		if (libDirectory == null || !libDirectory.isDirectory()) {
			return Collections.emptySet();
		}
		Set<String> importIncludes = new HashSet<String>(Arrays.asList("*.g4", "*.tokens"));
		return GrammarFileScanner.scan(libDirectory, importIncludes, Collections.<String>emptySet());
	}

	private Set<File> getGrammarFiles() throws IOException {
		// Copy injected excludes so shared/immutable Maven collections are never mutated.
		Set<String> effectiveExcludes = excludes != null ? new HashSet<String>(excludes) : new HashSet<String>();
		effectiveExcludes.add("imports/**");
		return GrammarFileScanner.scan(sourceDirectory, getIncludesPatterns(), effectiveExcludes);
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

	private File getDependenciesStatusFile() throws MojoExecutionException {
		if (!statusDirectory.exists()) {
			try {
				Files.createDirectories(statusDirectory.toPath());
			}
			catch (IOException ex) {
				throw new MojoExecutionException("Failed to create status directory: " + statusDirectory, ex);
			}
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
		return Antlr4MojoConfigFingerprint.compute(this);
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
				int initCap = fileName.endsWith(".java") ? 65536 : bufSize;
				Writer writer = ContentPreservingOutputWriter.open(
					outputFile, outputEncoding, toolBuildContext, dependencies, parsedAstCache, initCap);
				recordOutputForGrammar(g, outputFile);
				logWritingFile(outputFile);
				return writer;
			}

			if (!outputDir.exists()) {
				Files.createDirectories(outputDir.toPath());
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
			boolean ok = false;
			Exception primary = null;
			try {
				OutputStreamWriter writer = (outputEncoding != null && !outputEncoding.isEmpty())
					? new OutputStreamWriter(outputStream, outputEncoding)
					: new OutputStreamWriter(outputStream);
				Writer buffered = new BufferedWriter(writer, bufSize);
				ok = true;
				return buffered;
			}
			catch (IOException | RuntimeException ex) {
				primary = ex;
				throw ex;
			}
			finally {
				if (!ok) {
					try {
						outputStream.close();
					}
					catch (IOException closeEx) {
						if (primary != null) {
							primary.addSuppressed(closeEx);
						}
					}
				}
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
