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
import org.apache.maven.plugin.AbstractMojo;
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
import org.codehaus.plexus.compiler.util.scan.mapping.SourceMapping;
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
import java.net.URI;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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

	@Inject
	private BuildContext buildContext;

    public File getSourceDirectory() {
        return sourceDirectory;
    }

    public File getOutputDirectory() {
        return outputDirectory;
    }

    public File getLibDirectory() {
        return libDirectory;
    }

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
        Map<File, Set<String>> priorOutputs = new java.util.LinkedHashMap<File, Set<String>>();
        try {
            grammarFiles = getGrammarFiles(sourceDirectory);
            importGrammarFiles = getImportFiles(sourceDirectory);
            argumentSets = processGrammarFiles(commandArgs, grammarFiles, dependencies, sourceDirectory, priorOutputs);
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

        if (project != null) {
            // Tell Maven that there are some new source files underneath the output directory.
            addSourceRoot(this.getOutputDirectory());
        }

        if (!argumentSets.isEmpty()) {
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

    private void runToolArgumentSets(List<List<String>> argumentSets,
                                     Set<File> grammarFiles,
                                     Set<File> importGrammarFiles,
                                     GrammarDependencies dependencies,
                                     Log log) throws MojoExecutionException, MojoFailureException {
        boolean analyzed = false;
        Map<String, org.antlr.v4.tool.ast.GrammarRootAST> parsedAstCache =
            new HashMap<String, org.antlr.v4.tool.ast.GrammarRootAST>();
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

    private Tool createToolInstance(List<String> args,
                                    GrammarDependencies dependencies,
                                    Log log) throws MojoFailureException {
        return createToolInstance(args, dependencies, null, log);
    }

    private CustomTool createToolInstance(List<String> args,
                                          GrammarDependencies dependencies,
                                          Map<String, org.antlr.v4.tool.ast.GrammarRootAST> parsedAstCache,
                                          Log log) throws MojoFailureException {
        try {
            return new CustomTool(args.toArray(EMPTY_STRING_ARRAY), dependencies, parsedAstCache, buildContext, sourceDirectory);
        } catch (Exception e) {
            log.error("The attempt to create the ANTLR 4 build tool failed, see exception report for details", e);
            throw new MojoFailureException("Error creating an instanceof the ANTLR tool.", e);
        }
    }

    private void analyzeDependencies(GrammarDependencies dependencies,
                                     Set<File> grammarFiles,
                                     Set<File> importGrammarFiles,
                                     Log log) throws MojoFailureException {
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
		if (getOutputDirectory() != null) {
			args.add("-o");
			args.add(outputDirectory.getAbsolutePath());
		}
		if (getLibDirectory() != null && getLibDirectory().isDirectory()) {
			args.add("-lib");
			args.add(libDirectory.getAbsolutePath());
		}
		if (inputEncoding != null && !inputEncoding.isEmpty()) {
			args.add("-encoding");
			outputEncoding = inputEncoding;
			args.add(inputEncoding);
		}
		appendToolFlags(args);
		appendOptionsAndArguments(args);
		return args;
	}

	private void appendToolFlags(List<String> args) {
		if (atn) {
			args.add("-atn");
		}
		args.add(listener ? "-listener" : "-no-listener");
		args.add(visitor ? "-visitor" : "-no-visitor");
		if (treatWarningsAsErrors) {
			args.add("-Werror");
		}
		if (forceATN) {
			args.add("-Xforce-atn");
		}
		if (exactOutputDir) {
			args.add("-Xexact-output-dir");
		}
		if (messageFormat != null && !messageFormat.trim().isEmpty()) {
			args.add("-message-format");
			args.add(messageFormat.trim());
		}
		if (longMessages) {
			args.add("-long-messages");
		}
		if (splitParser) {
			args.add("-split-parser");
		}
	}

	private void appendOptionsAndArguments(List<String> args) {
		if (options != null) {
			for (Map.Entry<String, String> option : options.entrySet()) {
				if (option.getKey() != null) {
					args.add(String.format("-D%s=%s", option.getKey(), option.getValue()));
				}
			}
		}
		if (arguments != null) {
			args.addAll(arguments);
		}
	}

    /**
     *
     * @param sourceDirectory
     * @exception InclusionScanException
     */
    @NotNull
    private List<List<String>> processGrammarFiles(
        List<String> args,
        Set<File> grammarFiles,
        GrammarDependencies dependencies,
        File sourceDirectory,
        Map<File, Set<String>> priorOutputs) throws InclusionScanException, IOException {

        // Determine which grammars must be processed based on configuration digest,
        // SHA-256 content/dependency digests, and expected generated output presence.
        Set<File> grammarFilesToProcess = new HashSet<File>();
        boolean configChanged = dependencies.isConfigChanged();

        for (File grammarFile : grammarFiles) {
            if (needsProcessing(grammarFile, dependencies, configChanged)) {
                Set<String> prev = dependencies.snapshotRelativeOutputs(grammarFile);
                if (!prev.isEmpty()) {
                    priorOutputs.put(grammarFile, prev);
                }
                dependencies.clearGeneratedOutputs(grammarFile);
                grammarFilesToProcess.add(grammarFile);
            }
        }

        grammarFiles = grammarFilesToProcess;

        if (grammarFiles.isEmpty()) {
            getLog().info("No grammars to process");
			return Collections.emptyList();
		}

		MultiMap<String, File> grammarFileByFolder = new MultiMap<String, File>();
		// Iterate each grammar file we were given and add it into the tool's list of
		// grammars to process.
		for (File grammarFile : grammarFiles) {
			buildContext.refresh(grammarFile);
			buildContext.removeMessages(grammarFile);

			getLog().debug("Grammar file '" + grammarFile.getPath() + "' detected.");

			String relPathBase = MojoUtils.findSourceSubdir(sourceDirectory, grammarFile);
			String relPath = relPathBase + grammarFile.getName();
			getLog().debug("  ... relative path is: " + relPath);

			grammarFileByFolder.map(relPathBase, grammarFile);
		}

		List<List<String>> result = new ArrayList<List<String>>();
		for (Map.Entry<String, List<File>> entry : grammarFileByFolder.entrySet()) {
			List<String> folderArgs = new ArrayList<String>(args);
			if (!folderArgs.contains("-package") && !entry.getKey().isEmpty()) {
				folderArgs.add("-package");
				folderArgs.add(getPackageName(entry.getKey()));
			}

			for (File file : entry.getValue()) {
				folderArgs.add(entry.getKey() + file.getName());
			}

			result.add(folderArgs);
		}

		return result;
	}

    private Set<File> getImportFiles(File sourceDirectory) throws InclusionScanException {
        if (!libDirectory.exists()) return Collections.emptySet();

        Set<String> includes = new HashSet<String>();
        includes.add("*.g4");
        includes.add("*.tokens");

        SourceInclusionScanner scan = new SimpleSourceInclusionScanner(includes,
                Collections.<String>emptySet());
        scan.addSourceMapping(new SuffixMapping("G4", "g4"));

        return scan.getIncludedSources(libDirectory, null);
    }

	private Set<File> getGrammarFiles(File sourceDirectory) throws InclusionScanException
	{
		// Which files under the source set should we be looking for as grammar files
		SourceMapping mapping = new SuffixMapping("g4", Collections.<String>emptySet());

		// What are the sets of includes (defaulted or otherwise).
		Set<String> includes = getIncludesPatterns();

		// Copy injected excludes so shared/immutable Maven collections are never mutated.
		Set<String> effectiveExcludes = excludes != null
			? new HashSet<String>(excludes)
			: new HashSet<String>();
		effectiveExcludes.add("imports/**");

		SourceInclusionScanner scan = new SimpleSourceInclusionScanner(includes, effectiveExcludes);
		scan.addSourceMapping(mapping);

		return scan.getIncludedSources(sourceDirectory, null);
	}

	private static String getPackageName(String relativeFolderPath) {
		if (relativeFolderPath.contains("..")) {
			throw new UnsupportedOperationException("Cannot handle relative paths containing '..'");
		}

		List<String> parts = new ArrayList<String>(Arrays.asList(relativeFolderPath.split("[/\\\\\\.]+")));
		while (parts.remove("")) {
			// intentionally blank
		}

		return Utils.join(parts.iterator(), ".");
	}

    public Set<String> getIncludesPatterns() {
        if (includes == null || includes.isEmpty()) {
            return Collections.singleton("**/*.g4");
        }
        return includes;
    }

    private File getDependenciesStatusFile() {
        File statusFile = new File(statusDirectory, "dependencies.properties");

        if (!statusFile.getParentFile().exists()) {
            statusFile.getParentFile().mkdirs();
        }

        return statusFile;
    }

	private boolean needsProcessing(File grammarFile,
									GrammarDependencies dependencies,
									boolean configChanged) throws IOException {
		if (configChanged
				|| !dependencies.hasGrammarRecord(grammarFile)
				|| dependencies.isDependencyChanged(grammarFile)) {
			return true;
		}
		return dependencies.isGrammarChanged(grammarFile)
			|| dependencies.areExpectedOutputsMissing(grammarFile);
	}

	private String computeConfigFingerprint() throws IOException {
		StringBuilder sb = new StringBuilder(256);
		sb.append("version=").append(Tool.VERSION).append('\n');
		sb.append("atn=").append(atn).append('\n');
		sb.append("listener=").append(listener).append('\n');
		sb.append("visitor=").append(visitor).append('\n');
		sb.append("treatWarningsAsErrors=").append(treatWarningsAsErrors).append('\n');
		sb.append("forceATN=").append(forceATN).append('\n');
		sb.append("exactOutputDir=").append(exactOutputDir).append('\n');
		sb.append("messageFormat=").append(messageFormat != null ? messageFormat.trim() : "").append('\n');
		sb.append("longMessages=").append(longMessages).append('\n');
		sb.append("splitParser=").append(splitParser).append('\n');
		sb.append("inputEncoding=").append(inputEncoding != null ? inputEncoding.trim() : "").append('\n');
		sb.append("outputEncoding=").append(outputEncoding != null ? outputEncoding.trim() : "").append('\n');
		sb.append("outputDir=").append(normalizeDirPath(outputDirectory)).append('\n');
		sb.append("libDir=").append(normalizeDirPath(libDirectory)).append('\n');
		appendSortedOptions(sb);
		if (arguments != null && !arguments.isEmpty()) {
			for (String arg : arguments) {
				sb.append("arg:").append(arg).append('\n');
			}
		}
		return MojoUtils.sha256Hex(sb.toString());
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
			sb.append("opt:").append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
		}
	}

	private static String normalizeDirPath(File dir) {
		return dir != null ? dir.toPath().toAbsolutePath().normalize().toString() : "";
	}

	private final class CustomTool extends Tool {
		private final GrammarDependencies dependencies;
		private final Map<String, org.antlr.v4.tool.ast.GrammarRootAST> parsedAstCache;
		private final BuildContext toolBuildContext;
		private final File toolSourceDirectory;
		private boolean capturingParsedAsts;

		CustomTool(String[] args,
				   GrammarDependencies dependencies,
				   BuildContext toolBuildContext,
				   File toolSourceDirectory) {
			this(args, dependencies, null, toolBuildContext, toolSourceDirectory);
		}

		CustomTool(String[] args,
				   GrammarDependencies dependencies,
				   Map<String, org.antlr.v4.tool.ast.GrammarRootAST> parsedAstCache,
				   BuildContext toolBuildContext,
				   File toolSourceDirectory) {
			super(args);
			this.dependencies = dependencies;
			this.parsedAstCache = parsedAstCache;
			this.toolBuildContext = toolBuildContext;
			this.toolSourceDirectory = toolSourceDirectory;
			addListener(new Antlr4ErrorLog(this, toolBuildContext, getLog()));
		}

		void setCapturingParsedAsts(boolean capturing) {
			this.capturingParsedAsts = capturing;
		}

		private String normalizeGrammarKey(String fileName) {
			File file = new File(fileName);
			if (!file.isAbsolute()) {
				File base = inputDirectory != null ? inputDirectory : toolSourceDirectory;
				file = new File(base, fileName);
			}
			return file.toPath().toAbsolutePath().normalize().toString();
		}

		@Override
		public org.antlr.v4.tool.ast.GrammarRootAST parseGrammar(String fileName) {
			if (parsedAstCache != null && fileName != null) {
				String key = normalizeGrammarKey(fileName);
				if (capturingParsedAsts) {
					int errorsBefore = getNumErrors();
					org.antlr.v4.tool.ast.GrammarRootAST ast = super.parseGrammar(fileName);
					if (ast != null && !ast.hasErrors && getNumErrors() == errorsBefore) {
						parsedAstCache.put(key, ast);
					}
					return ast;
				}
				org.antlr.v4.tool.ast.GrammarRootAST cached = parsedAstCache.remove(key);
				if (cached != null) {
					if (grammarOptions != null) {
						cached.cmdLineOptions = grammarOptions;
					}
					return cached;
				}
			}
			return super.parseGrammar(fileName);
		}

		@Override
		public void process(Grammar g, boolean gencode) {
			getLog().info("Processing grammar: " + g.fileName);
			super.process(g, gencode);
		}

		@Override
		public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
			if (outputDirectory == null) {
				return new StringWriter();
			}
			// output directory is a function of where the grammar file lives
			// for subdir/T.g4, you get subdir here.  Well, depends on -o etc...
			// But, if this is a .tokens file, then we force the output to
			// be the base output directory (or current directory if there is not a -o)
			//
			File outputDir;
			if ( fileName.endsWith(CodeGenerator.VOCAB_FILE_EXTENSION) ) {
				outputDir = new File(outputDirectory);
			}
			else {
				outputDir = getOutputDirectory(g.fileName);
			}

			File outputFile = new File(outputDir, fileName);
			if (!outputDir.exists()) {
				outputDir.mkdirs();
			}

			if (dependencies != null) {
				dependencies.invalidateDigestCache(outputFile);
			}
			if (parsedAstCache != null) {
				parsedAstCache.remove(outputFile.toPath().toAbsolutePath().normalize().toString());
			}
			recordOutputForGrammar(g, outputFile);

			URI relativePath = project.getBasedir().toURI().relativize(outputFile.toURI());
			getLog().debug("  Writing file: " + relativePath);
			OutputStream outputStream = toolBuildContext.newFileOutputStream(outputFile);
			int bufSize = (fileName.endsWith(".tokens") || fileName.endsWith(".interp")) ? 8192 : 16384;
			if ( outputEncoding!=null && !outputEncoding.isEmpty()) {
				return new BufferedWriter(new OutputStreamWriter(outputStream, outputEncoding), bufSize);
			}
			else {
				return new BufferedWriter(new OutputStreamWriter(outputStream), bufSize);
			}
		}

		private void recordOutputForGrammar(Grammar g, File outputFile) {
			if (dependencies == null || g == null) {
				return;
			}
			Grammar rootGrammar = g.originalGrammar != null ? g.originalGrammar : g;
			if (rootGrammar.fileName == null) {
				return;
			}
			File srcFile = new File(rootGrammar.fileName);
			if (!srcFile.isAbsolute()) {
				srcFile = new File(toolSourceDirectory, rootGrammar.fileName);
			}
			dependencies.recordGeneratedOutput(srcFile, outputFile);
		}
	}

	/**
	 * Validates the given encoding.
	 *
	 * @return  the validated encoding. If {@code null} was provided, returns the platform default encoding.
	 */
	private String validateEncoding(String encoding) {
		return (encoding == null) ? Charset.defaultCharset().name() : Charset.forName(encoding.trim()).name();
	}
}
