/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.runtime.ANTLRFileStream;
import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.ParserRuleReturnScope;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenPipeline;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.ToolANTLRLexer;
import org.antlr.v4.parse.ToolANTLRParser;
import org.antlr.v4.runtime.RuntimeMetaData;
import org.antlr.v4.runtime.misc.LogManager;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.BuildDependencyGenerator;
import org.antlr.v4.tool.DefaultToolListener;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTErrorNode;
import org.antlr.v4.tool.ast.GrammarRootAST;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Command-line entry point and compilation pipeline orchestrator for ANTLR 4
 * grammar parsing, semantic/static analysis, ATN generation, and target code
 * generation.
 */
public class Tool {
	public static final String VERSION;
	static {
		String version = Tool.class.getPackage().getImplementationVersion();
		VERSION = version != null ? version : RuntimeMetaData.getRuntimeVersion();
	}

	public static final String GRAMMAR_EXTENSION = ".g4";
	public static final String LEGACY_GRAMMAR_EXTENSION = ".g";

	public static final List<String> ALL_GRAMMAR_EXTENSIONS =
		Collections.unmodifiableList(Arrays.asList(GRAMMAR_EXTENSION, LEGACY_GRAMMAR_EXTENSION));

	/**
	 * Whether a command-line option takes an argument.
	 */
	public static enum OptionArgType { 
		/**
		 * The option takes no argument. The tool writes a boolean field.
		 */
		NONE, 
		/**
		 * The option takes one string argument.
		 */
		STRING } // NONE implies boolean
	/**
	 * One ANTLR command-line option and the {@link Tool} field it sets.
	 */
	public static class Option {
		String fieldName;
		String name;
		OptionArgType argType;
		String description;

		/**
		 * Creates a boolean option. A name starting with {@code -no-} writes false; any other writes true.
		 *
		 * @param fieldName name of the {@link Tool} field this option writes
		 * @param name command-line spelling, including the leading dash
		 * @param description help text printed for this option
		 */
		public Option(String fieldName, String name, String description) {
			this(fieldName, name, OptionArgType.NONE, description);
		}

		/**
		 * Creates an option named {@code name} with argument kind {@code argType} and help text {@code description}.
		 *
		 * @param fieldName name of the {@link Tool} field this option writes
		 * @param name command-line spelling, including the leading dash
		 * @param argType whether the option takes a string argument
		 * @param description help text printed for this option
		 */
		public Option(String fieldName, String name, OptionArgType argType, String description) {
			this.fieldName = fieldName;
			this.name = name;
			this.argType = argType;
			this.description = description;
		}
	}

	// fields set by option manager

	public File inputDirectory; // used by mvn plugin but not set by tool itself.
	public String outputDirectory;
	public String libDirectory;
	public boolean generate_ATN_dot = false;
	public String grammarEncoding = null; // use default locale's encoding
	public String msgFormat = "antlr";
	public boolean launch_ST_inspector = false;
	public boolean ST_inspector_wait_for_close = false;
    public boolean force_atn = false;
    public boolean log = false;
	public boolean gen_listener = true;
	public boolean gen_visitor = false;
	public boolean gen_dependencies = false;
	public String genPackage = null;
	public Map<String, String> grammarOptions = null;
	public boolean warnings_are_errors = false;
	public boolean longMessages = false;
	public boolean exact_output_dir = false;
	/**
	 * When {@code true} and supported by the active target, split generated
	 * parser output into parser, contexts, and DFA source files.
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_split_parser = false;
	/**
	 * When {@code true}, run the read-only {@code GrammarPerfLinter} after
	 * grammar analysis and emit performance advisories via
	 * {@link ErrorManager#info(String)} without affecting warning or error
	 * counts.
	 *
	 * @since 4.13.2.25
	 */
	public boolean perf_lint = false;
	/**
	 * When {@code true} and supported by the active target, emit an opt-in
	 * data-oriented flat-array SoA CST parse entry for statically verified pure
	 * grammars.
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_flat_cst = false;
	/**
	 * When {@code true} and supported by the active target, emit opt-in AOT
	 * bounded static ASCII lexer DFA tables ({@code -static-lexer-dfa}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_static_lexer_dfa = false;
	/**
	 * When {@code true} and supported by the active target, emit opt-in AOT
	 * bounded hybrid parser SLL DFA tables ({@code -static-parser-dfa}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_static_parser_dfa = false;
	/**
	 * When {@code true} and supported by the active target, emit opt-in bounded
	 * strong-{@code SLL(2)} private dispatch helpers ({@code -bounded-ll2}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_bounded_ll2 = false;
	/**
	 * When {@code true}, run opt-in static ambiguity and SLL-to-LL
	 * counterexample generation ({@code -diag-ambiguity}) after analysis and
	 * emit verified witness diagnostics via {@link ErrorManager#info(String)}.
	 *
	 * @since 4.13.2.25
	 */
	public boolean diag_ambiguity = false;
	/**
	 * Optional output path for {@code -gen-error-messages <file>} declarative
	 * {@code .messages} template generation.
	 *
	 * @since 4.13.2.25
	 */
	public String gen_error_messages = null;
	/**
	 * Optional path for {@code -check-error-messages <file>} validation and
	 * witness verification.
	 *
	 * @since 4.13.2.25
	 */
	public String check_error_messages = null;
	/**
	 * Optional path for {@code -compile-error-messages <file>} compilation into
	 * pure Java 8 {@code <Grammar>ErrorMessages.java}.
	 *
	 * @since 4.13.2.25
	 */
	public String compile_error_messages = null;
	/**
	 * When {@code true}, {@code -check-error-messages} fails the build if any
	 * reachable parser error site is uncovered ({@code -require-full-coverage}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean require_full_coverage = false;
	/**
	 * When {@code true} and supported by the active target, emit opt-in typed
	 * Java 8 AST types and iterative projectors ({@code -gen-ast}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_ast = false;
	/**
	 * Optional path to a companion {@code .ast} projection specification
	 * ({@code -ast-spec <file>}).
	 *
	 * @since 4.13.2.25
	 */
	public String ast_spec = null;
	/**
	 * When {@code true} and supported by the active target, emit opt-in
	 * incremental {@code GreenCst} parser methods ({@code -green-cst}).
	 *
	 * @since 4.13.2.25
	 */
	public boolean gen_green_cst = false;

    public static Option[] optionDefs = {
		new Option("outputDirectory",             "-o", OptionArgType.STRING, "specify output directory where all output is generated"),
		new Option("libDirectory",                "-lib", OptionArgType.STRING, "specify location of grammars, tokens files"),
		new Option("generate_ATN_dot",            "-atn", "generate rule augmented transition network diagrams"),
		new Option("grammarEncoding",             "-encoding", OptionArgType.STRING, "specify grammar file encoding; e.g., euc-jp"),
		new Option("msgFormat",                   "-message-format", OptionArgType.STRING, "specify output style for messages in antlr, gnu, vs2005"),
		new Option("longMessages",                "-long-messages", "show exception details when available for errors and warnings"),
		new Option("gen_listener",                "-listener", "generate parse tree listener (default)"),
		new Option("gen_listener",                "-no-listener", "don't generate parse tree listener"),
		new Option("gen_visitor",                 "-visitor", "generate parse tree visitor"),
		new Option("gen_visitor",                 "-no-visitor", "don't generate parse tree visitor (default)"),
		new Option("gen_split_parser",            "-split-parser", "split generated parser into parser, contexts, and DFA files"),
		new Option("gen_flat_cst",                "-flat-cst", "generate opt-in flat-array CST parse entry for eligible pure grammars"),
		new Option("gen_green_cst",               "-green-cst", "generate opt-in incremental GreenCst parse entries for eligible pure grammars"),
		new Option("gen_static_lexer_dfa",        "-static-lexer-dfa", "generate opt-in AOT bounded static lexer DFA tables"),
		new Option("gen_static_parser_dfa",       "-static-parser-dfa", "generate opt-in AOT bounded hybrid parser SLL DFA tables"),
		new Option("gen_bounded_ll2",             "-bounded-ll2", "generate opt-in bounded strong-SLL(2) direct dispatch helpers"),
		new Option("perf_lint",                   "-perf-lint", "emit performance optimization advisories for the grammar"),
		new Option("diag_ambiguity",              "-diag-ambiguity", "emit verified static ambiguity and SLL-to-LL counterexample witnesses"),
		new Option("gen_error_messages",          "-gen-error-messages", OptionArgType.STRING, "generate a declarative .messages error catalog template"),
		new Option("check_error_messages",        "-check-error-messages", OptionArgType.STRING, "validate a declarative .messages catalog and verify witnesses"),
		new Option("compile_error_messages",      "-compile-error-messages", OptionArgType.STRING, "compile a .messages catalog into <Grammar>ErrorMessages.java"),
		new Option("require_full_coverage",       "-require-full-coverage", "fail -check-error-messages unless 100% of reachable error sites are covered"),
		new Option("gen_ast",                     "-gen-ast", "generate opt-in immutable typed AST hierarchy and iterative projectors"),
		new Option("ast_spec",                    "-ast-spec", OptionArgType.STRING, "specify a companion .ast declarative AST projection file"),
		new Option("genPackage",                  "-package", OptionArgType.STRING, "specify a package/namespace for the generated code"),
		new Option("gen_dependencies",            "-depend", "generate file dependencies"),
		new Option("",                            "-D<option>=value", "set/override a grammar-level option"),
		new Option("warnings_are_errors",         "-Werror", "treat warnings as errors"),
		new Option("launch_ST_inspector",         "-XdbgST", "launch StringTemplate visualizer on generated code"),
		new Option("ST_inspector_wait_for_close", "-XdbgSTWait", "wait for STViz to close before continuing"),
		new Option("force_atn",                   "-Xforce-atn", "use the ATN simulator for all predictions"),
		new Option("log",                         "-Xlog", "dump lots of logging info to antlr-timestamp.log"),
	    new Option("exact_output_dir",            "-Xexact-output-dir", "all output goes into -o dir regardless of paths/package"),
	};

	// helper vars for option management
	protected boolean haveOutputDir = false;
	protected boolean return_dont_exit = false;

    // The internal options are for my use on the command line during dev
    public static boolean internalOption_PrintGrammarTree = false;
    public static boolean internalOption_ShowATNConfigsInDFA = false;


	public final String[] args;

	protected List<String> grammarFiles = new ArrayList<String>();

	public ErrorManager errMgr;
    public LogManager logMgr = new LogManager();

	List<ANTLRToolListener> listeners = new CopyOnWriteArrayList<ANTLRToolListener>();

	/** Track separately so if someone adds a listener, it's the only one
	 *  instead of it and the default stderr listener.
	 */
	DefaultToolListener defaultListener = new DefaultToolListener(this);

	private static final int SMALL_OUTPUT_BUFFER_SIZE = 8192;
	private static final int DEFAULT_OUTPUT_BUFFER_SIZE = 32768;

	private ToolFileSystem fileSystem;
	private volatile File lastVerifiedOutputDir;

	/**
	 * Parses the arguments and compiles every grammar file, then exits with status 1 when the run reported an error.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
        Tool antlr = new Tool(args);
        if ( args.length == 0 ) { antlr.help(); antlr.exit(0); }

        try {
            antlr.processGrammarsOnCommandLine();
        }
        finally {
            if ( antlr.log ) {
                try {
                    String logname = antlr.saveLogFile();
                    System.out.println("wrote "+logname);
                }
                catch (IOException ioe) {
                    antlr.errMgr.toolError(ErrorType.INTERNAL_ERROR, ioe);
                }
            }
        }
		if ( antlr.return_dont_exit ) return;

		if (antlr.errMgr.getNumErrors() > 0) {
			antlr.exit(1);
		}
		antlr.exit(0);
	}

	/**
	 * Creates a tool with no arguments and default options.
	 */
	public Tool() { this(null, null); }

	/**
	 * Creates a tool, installs its error manager, and applies {@code args}.
	 *
	 * @param args command-line arguments, or {@code null}
	 */
	public Tool(String[] args) { this(args, null); }

	/**
	 * Creates a tool with an optional {@link ToolFileSystem}, installs its error
	 * manager, and applies {@code args} against {@code fileSystem} (or host disk
	 * when {@code fileSystem} is {@code null}).
	 *
	 * @param args command-line arguments, or {@code null}
	 * @param fileSystem virtual filesystem abstraction, or {@code null} for host disk I/O
	 * @since 4.13.2.25
	 */
	public Tool(@Nullable String[] args, @Nullable ToolFileSystem fileSystem) {
		this.args = args;
		this.fileSystem = fileSystem;
		errMgr = new ErrorManager(this);
		// We have to use the default message format until we have
		// parsed the -message-format command line option.
		errMgr.setFormat("antlr");
		handleArgs();
		errMgr.setFormat(msgFormat);
	}

	/**
	 * Returns the active {@link ToolFileSystem}, or {@code null} when using
	 * default host disk I/O.
	 *
	 * @return the configured virtual filesystem, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public ToolFileSystem getFileSystem() {
		return fileSystem;
	}

	/**
	 * Configures the {@link ToolFileSystem} for programmatic {@code new Tool()}
	 * usage prior to grammar processing.
	 *
	 * <p>This setter does not re-run {@link #handleArgs()}; callers passing
	 * {@code -o} or {@code -lib} should use {@link #Tool(String[], ToolFileSystem)}.
	 * Passing {@code null} reverts subsequent I/O to host disk; cached imported
	 * grammars are not cleared.</p>
	 *
	 * @param fileSystem virtual filesystem abstraction, or {@code null} for host disk I/O
	 * @since 4.13.2.25
	 */
	public void setFileSystem(@Nullable ToolFileSystem fileSystem) {
		this.fileSystem = fileSystem;
	}

	/**
	 * Returns {@code true} when this tool is configured with a non-{@code null}
	 * {@link ToolFileSystem}.
	 *
	 * @return {@code true} if a virtual filesystem is active
	 * @since 4.13.2.25
	 */
	public boolean hasFileSystem() {
		return fileSystem != null;
	}

	/**
	 * Persists {@link #logMgr} entries to a timestamped {@code antlr-*.log}
	 * file in the active {@link ToolFileSystem}, or delegates to
	 * {@link LogManager#save()} on host disk when no virtual filesystem is set.
	 *
	 * @return the created log file name
	 * @throws IOException if writing the log file fails
	 * @since 4.13.2.25
	 */
	public String saveLogFile() throws IOException {
		if (fileSystem != null) {
			return ToolIoSupport.saveLogFile(this, fileSystem);
		}
		return logMgr.save();
	}

	protected void handleArgs() {
		if (fileSystem == null && tryHandleCommonArgsFast()) {
			return;
		}
		ToolOptionDispatcher.handleArgs(this, fileSystem != null);
		if (fileSystem != null) {
			ToolIoSupport.validateOutputDirectory(this, fileSystem);
			ToolIoSupport.validateLibDirectory(this, fileSystem);
		}
	}

	private boolean tryHandleCommonArgsFast() {
		String[] a = this.args;
		if (a != null) {
			if (!areCommonArgsOnly(a)) {
				return false;
			}
			applyCommonArgs(a);
		}
		outputDirectory = validateHostDir(outputDirectory, true);
		libDirectory = validateHostDir(libDirectory, false);
		return true;
	}

	private static boolean areCommonArgsOnly(String[] a) {
		for (int i = 0; i < a.length; i++) {
			String arg = a[i];
			if (arg.isEmpty()) return false;
			if (arg.charAt(0) != '-') continue;
			switch (arg) {
				case "-o": case "-package": case "-lib": case "-encoding":
					if (++i >= a.length) return false;
					break;
				case "-visitor": case "-no-visitor": case "-listener": case "-no-listener":
				case "-Xexact-output-dir":
					break;
				default:
					return false;
			}
		}
		return true;
	}

	private void applyCommonArgs(String[] a) {
		for (int i = 0; i < a.length; i++) {
			String arg = a[i];
			if (arg.charAt(0) != '-') {
				if (!grammarFiles.contains(arg)) grammarFiles.add(arg);
				continue;
			}
			switch (arg) {
				case "-o": outputDirectory = a[++i]; break;
				case "-package": genPackage = a[++i]; break;
				case "-lib": libDirectory = a[++i]; break;
				case "-encoding": grammarEncoding = a[++i]; break;
				case "-visitor": gen_visitor = true; break;
				case "-no-visitor": gen_visitor = false; break;
				case "-listener": gen_listener = true; break;
				case "-no-listener": gen_listener = false; break;
				default: exact_output_dir = true; break;
			}
		}
	}

	private String validateHostDir(String dir, boolean isOut) {
		if (dir == null) return ".";
		dir = stripTrailingSeparator(dir);
		File f = new File(dir);
		if (isOut) {
			haveOutputDir = true;
			if (f.exists() && !f.isDirectory()) {
				errMgr.toolError(ErrorType.OUTPUT_DIR_IS_FILE, dir);
				return ".";
			}
		}
		else if (!f.exists()) {
			errMgr.toolError(ErrorType.DIR_NOT_FOUND, dir);
			return ".";
		}
		return dir;
	}

	static String stripTrailingSeparator(String dir) {
		int len = dir.length();
		if (len <= 1) return dir;
		char last = dir.charAt(len - 1);
		if (last != '/' && last != '\\') return dir;
		char drive = dir.charAt(0);
		if (len == 3 && dir.charAt(1) == ':' && ((drive >= 'A' && drive <= 'Z') || (drive >= 'a' && drive <= 'z'))) {
			return dir;
		}
		return dir.substring(0, len - 1);
	}

	protected void handleOptionSetArg(String arg) {
		ToolIoSupport.handleOptionSetArg(this, arg);
	}

	/**
	 * Orders grammars by {@code tokenVocab}, then prints dependencies or compiles each grammar.
	 */
	public void processGrammarsOnCommandLine() {
		List<GrammarRootAST> sortedGrammars = sortGrammarByTokenVocab(grammarFiles);

		for (GrammarRootAST t : sortedGrammars) {
			final Grammar g = createGrammar(t);
			g.fileName = t.fileName;
			if ( gen_dependencies ) {
				BuildDependencyGenerator dep =
					new BuildDependencyGenerator(this, g);
				System.out.println(dep.getDependencies().render());
			}
			else {
				// A syntax error in an earlier file must not hide a later grammar.
				process(g, true);
			}
		}
	}

	/** To process a grammar, we load all of its imported grammars into
		subordinate grammar objects. Then we merge the imported rules
		into the root grammar. If a root grammar is a combined grammar,
		we have to extract the implicit lexer. Once all this is done, we
		process the lexer first, if present, and then the parser grammar
	 */
	public void process(Grammar g, boolean gencode) {
		g.loadImportedGrammars();

		GrammarTransformPipeline transform = new GrammarTransformPipeline(g, this);
		transform.process();

		LexerGrammar lexerg;
		GrammarRootAST lexerAST;
		if ( g.ast!=null && g.ast.grammarType== ANTLRParser.COMBINED &&
			 !g.ast.hasErrors )
		{
			lexerAST = transform.extractImplicitLexer(g); // alters g.ast
			if ( lexerAST!=null ) {
				if (grammarOptions != null) {
					lexerAST.cmdLineOptions = grammarOptions;
				}

				lexerg = new LexerGrammar(this, lexerAST);
				lexerg.fileName = g.fileName;
				lexerg.originalGrammar = g;
				g.implicitLexer = lexerg;
				lexerg.implicitLexerOwner = g;

				int prevErrors = errMgr.getNumErrors();
				processNonCombinedGrammar(lexerg, gencode);
				if (errMgr.getNumErrors() > prevErrors) {
					return;
				}

			}
		}
		if ( g.implicitLexer!=null ) g.importVocab(g.implicitLexer);
		processNonCombinedGrammar(g, gencode);
	}

	/**
	 * Runs semantic checks, ATN construction, analysis, and optional code generation for one lexer or parser grammar.
	 *
	 * @param g grammar being processed
	 * @param gencode whether to emit target source after analysis
	 */
	public void processNonCombinedGrammar(Grammar g, boolean gencode) {
		if ( g.ast==null || g.ast.hasErrors ) return;
		if ( internalOption_PrintGrammarTree ) System.out.println(g.ast.toStringTree());

		boolean ruleFail = checkForRuleIssues(g);
		if ( ruleFail ) return;

		int prevErrors = errMgr.getNumErrors();
		// MAKE SURE GRAMMAR IS SEMANTICALLY CORRECT (FILL IN GRAMMAR OBJECT)
		SemanticPipeline sem = new SemanticPipeline(g);
		sem.process();

		if ( errMgr.getNumErrors()>prevErrors ) return;

		// BUILD ATN FROM AST
		ATNFactory factory;
		if ( g.isLexer() ) factory = new LexerATNFactory((LexerGrammar)g);
		else factory = new ParserATNFactory(g);
		g.atn = factory.createATN();

		if ( !g.isLexer() && sem.hasSoftKeywords ) {
			org.antlr.v4.semantics.SoftKeywordLowerer.lower(g);
			if ( errMgr.getNumErrors()>prevErrors ) return;
		}

		if ( generate_ATN_dot ) generateATNs(g);

		if (gencode && errMgr.getNumErrors()==prevErrors ) InterpreterDataGenerator.write(this, g);

		// PERFORM GRAMMAR ANALYSIS ON ATN: BUILD DECISION DFAs
		AnalysisPipeline anal = new AnalysisPipeline(g);
		anal.process();

		if ( !g.isLexer() && g.sempreds != null && !g.sempreds.isEmpty() && g.tool.getNumErrors()==prevErrors ) {
			org.antlr.v4.semantics.PredicatePurityAnalyzer.check(g);
		}

		if ( g.tool.getNumErrors()>prevErrors ) return;

		if ( perf_lint ) {
			org.antlr.v4.semantics.GrammarPerfLinter.lint(g);
		}

		if ( diag_ambiguity && !g.isLexer() ) {
			org.antlr.v4.semantics.AmbiguityCounterexampleLint.diagnose(g);
		}

		if ( (gen_error_messages != null || check_error_messages != null) && !g.isLexer() ) {
			org.antlr.v4.codegen.ErrorMessagesCompiler.processAnalysisCommands(g);
		}

		// GENERATE CODE
		if ( gencode ) {
			CodeGenPipeline gen = new CodeGenPipeline(g);
			gen.process();
		}
	}

	/**
	 * Important enough to avoid multiple definitions that we do very early,
	 * right after AST construction. Also check for undefined rules in
	 * parser/lexer to avoid exceptions later. Return true if we find multiple
	 * definitions of the same rule or a reference to an undefined rule or
	 * parser rule ref in lexer rule.
	 */
	public boolean checkForRuleIssues(final Grammar g) {
		return DirectRuleIssueChecker.checkForRuleIssues(g, errMgr);
	}

	/**
	 * Parses the named grammars and returns them so a grammar is processed after the grammar named by its {@code tokenVocab} option.
	 *
	 * @param fileNames the file names
	 * @return the resulting {@code List}
	 */
	public List<GrammarRootAST> sortGrammarByTokenVocab(List<String> fileNames) {
		if (fileNames == null || fileNames.isEmpty()) {
			return new ArrayList<GrammarRootAST>(0);
		}
		if (fileNames.size() == 1) {
			String fileName = fileNames.get(0);
			int errorsBefore = errMgr.getNumErrors();
			GrammarAST t = parseGrammar(fileName);
			if (t == null || t instanceof GrammarASTErrorNode
					|| ((GrammarRootAST) t).hasErrors || errMgr.getNumErrors() > errorsBefore) {
				return new ArrayList<GrammarRootAST>(0);
			}
			GrammarRootAST root = (GrammarRootAST) t;
			root.fileName = fileName;
			List<GrammarRootAST> single = new ArrayList<GrammarRootAST>(1);
			single.add(root);
			return single;
		}
		return ToolOptionDispatcher.sortGrammarByTokenVocab(this, fileNames);
	}

	/** Manually get option node from tree; return null if no defined. */
	public static GrammarAST findOptionValueAST(GrammarRootAST root, String option) {
		return ToolOptionDispatcher.findOptionValueAST(root, option);
	}


	/** Given the raw AST of a grammar, create a grammar object
		associated with the AST. Once we have the grammar object, ensure
		that all nodes in tree referred to this grammar. Later, we will
		use it for error handling and generally knowing from where a rule
		comes from.
	 */
	public Grammar createGrammar(GrammarRootAST ast) {
		final Grammar g;
		if ( ast.grammarType==ANTLRParser.LEXER ) g = new LexerGrammar(this, ast);
		else g = new Grammar(this, ast);

		// ensure each node has pointer to surrounding grammar
		GrammarTransformPipeline.setGrammarPtr(g, ast);
		return g;
	}

	public GrammarRootAST parseGrammar(String fileName) {
		if (fileSystem != null) {
			return ToolIoSupport.parseGrammar(this, fileSystem, fileName);
		}
		try {
			File file = new File(fileName);
			if (!file.isAbsolute()) {
				file = new File(inputDirectory, fileName);
			}

			ANTLRFileStream in = new ANTLRFileStream(file.getAbsolutePath(), grammarEncoding);
			GrammarRootAST t = parse(fileName, in);
			return t;
		}
		catch (IOException ioe) {
			errMgr.toolError(ErrorType.CANNOT_OPEN_FILE, ioe, fileName);
		}
		return null;
	}

	/** Convenience method to load and process an ANTLR grammar. Useful
	 *  when creating interpreters.  If you need to access to the lexer
	 *  grammar created while processing a combined grammar, use
	 *  getImplicitLexer() on returned grammar.
	 */
	public Grammar loadGrammar(String fileName) {
		GrammarRootAST grammarRootAST = parseGrammar(fileName);
		final Grammar g = createGrammar(grammarRootAST);
		g.fileName = fileName;
		process(g, false);
		return g;
	}

	final Map<String, Grammar> importedGrammars = new HashMap<String, Grammar>();

	/**
	 * Try current dir then dir of g then lib dir
	 * @param g The parent grammar requesting the import.
	 * @param nameNode The node associated with the imported grammar name.
	 */
	public Grammar loadImportedGrammar(Grammar g, GrammarAST nameNode) throws IOException {
		if (fileSystem != null) {
			return ToolIoSupport.loadImportedGrammar(this, fileSystem, g, nameNode);
		}
		String name = nameNode.getText();
		Grammar imported = importedGrammars.get(name);
		if (imported == null) {
			if (g.tool.log) g.tool.log("grammar", "load " + name + " from " + g.fileName);
			File importedFile = null;
			for (String extension : ALL_GRAMMAR_EXTENSIONS) {
				importedFile = getImportedGrammarFile(g, name + extension);
				if (importedFile != null) break;
			}
			if (importedFile == null) {
				errMgr.grammarError(ErrorType.CANNOT_FIND_IMPORTED_GRAMMAR, g.fileName, nameNode.getToken(), name);
				return null;
			}
			String absolutePath = importedFile.getAbsolutePath();
			ANTLRFileStream in = new ANTLRFileStream(absolutePath, grammarEncoding);
			int errorsBefore = errMgr.getNumErrors();
			GrammarRootAST root = parse(g.fileName, in);
			if (root == null || root.hasErrors || errMgr.getNumErrors() > errorsBefore) return null;
			imported = createGrammar(root);
			imported.fileName = absolutePath;
			importedGrammars.put(root.getGrammarName(), imported);
		}
		return imported;
	}

	public GrammarRootAST parseGrammarFromString(String grammar) {
		return parse("<string>", new ANTLRStringStream(grammar));
	}

	public GrammarRootAST parse(String fileName, CharStream in) {
		try {
			GrammarASTAdaptor adaptor = new GrammarASTAdaptor(in);
			ToolANTLRLexer lexer = new ToolANTLRLexer(in, this);
			CommonTokenStream tokens = new CommonTokenStream(lexer);
			lexer.tokens = tokens;
			ToolANTLRParser p = new ToolANTLRParser(tokens, this);
			p.setTreeAdaptor(adaptor);
			ParserRuleReturnScope r = p.grammarSpec();
			GrammarAST root = (GrammarAST)r.getTree();
			if ( root instanceof GrammarRootAST) {
				((GrammarRootAST)root).hasErrors = lexer.getNumberOfSyntaxErrors()>0 || p.getNumberOfSyntaxErrors()>0;
				assert ((GrammarRootAST)root).tokenStream == tokens;
				if ( grammarOptions!=null ) {
					((GrammarRootAST)root).cmdLineOptions = grammarOptions;
				}
				return ((GrammarRootAST)root);
			}
			return null;
		}
		catch (RecognitionException re) {
			// TODO: do we gen errors now?
			ErrorManager.internalError("can't generate this message at moment; antlr recovers");
		}
		return null;
	}

	public void generateATNs(Grammar g) {
		ToolIoSupport.generateATNs(this, g);
	}

	/**
	 * Generates the {@code .interp} metadata text (token names, rule names,
	 * lexer channels/modes, and serialized ATN) for {@code g}.
	 *
	 * @param g the compiled grammar whose ATN has already been constructed
	 * @return the formatted {@code .interp} file content
	 * @since 4.13.2.25
	 */
	public static String generateInterpreterData(Grammar g) {
		return InterpreterDataGenerator.generate(g);
	}

	/** This method is used by all code generators to create new output
	 *  files. If the outputDir set by -o is not present it will be created.
	 *  The final filename is sensitive to the output directory and
	 *  the directory where the grammar file was found.  If -o is /tmp
	 *  and the original grammar file was foo/t.g4 then output files
	 *  go in /tmp/foo.
	 *
	 *  The output dir -o spec takes precedence if it's absolute.
	 *  E.g., if the grammar file dir is absolute the output dir is given
	 *  precedence. "-o /tmp /usr/lib/t.g4" results in "/tmp/T.java" as
	 *  output (assuming t.g4 holds T.java).
	 *
	 *  If no -o is specified, then just write to the directory where the
	 *  grammar file was found.
	 *
	 *  If outputDirectory==null then write a String.
	 */
	public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
		if (fileSystem != null) {
			return ToolIoSupport.getOutputFileWriter(this, fileSystem, g, fileName);
		}
		if (outputDirectory == null) {
			return new StringWriter();
		}
		Charset charset = grammarEncoding != null ? ToolIoSupport.resolveCharset(grammarEncoding) : null;
		File outputDir = getOutputDirectory(g.fileName);
		File outputFile = new File(outputDir, fileName);
		FileOutputStream fos = openOutputFileStream(outputDir, outputFile);
		try {
			int bufSize = (fileName.endsWith(".tokens") || fileName.endsWith(".interp"))
				? SMALL_OUTPUT_BUFFER_SIZE : DEFAULT_OUTPUT_BUFFER_SIZE;
			BufferedOutputStream bos = new BufferedOutputStream(fos, bufSize);
			OutputStreamWriter osw = (charset != null)
				? new OutputStreamWriter(bos, charset) : new OutputStreamWriter(bos);
			return new BufferedWriter(osw, 8192);
		}
		catch (RuntimeException ex) {
			try { fos.close(); } catch (Exception closeEx) { ex.addSuppressed(closeEx); }
			throw ex;
		}
	}

	private FileOutputStream openOutputFileStream(File outputDir, File outputFile) throws IOException {
		if (outputDir.equals(lastVerifiedOutputDir)) {
			try {
				return new FileOutputStream(outputFile);
			}
			catch (FileNotFoundException fnfe) {
				lastVerifiedOutputDir = null;
				if (!outputDir.exists() && outputDir.mkdirs()) {
					FileOutputStream fos = new FileOutputStream(outputFile);
					lastVerifiedOutputDir = outputDir;
					return fos;
				}
				throw fnfe;
			}
		}
		if (!outputDir.exists()) outputDir.mkdirs();
		FileOutputStream fos = new FileOutputStream(outputFile);
		lastVerifiedOutputDir = outputDir;
		return fos;
	}

	public File getImportedGrammarFile(Grammar g, String fileName) {
		if (fileSystem != null) {
			return ToolIoSupport.getImportedGrammarFile(this, fileSystem, g, fileName);
		}
		File importedFile = new File(inputDirectory, fileName);
		if (!importedFile.exists()) {
			String parentDir = new File(g.fileName).getParent();
			importedFile = new File(parentDir, fileName);
			if (!importedFile.exists()) {
				importedFile = new File(libDirectory, fileName);
				if (!importedFile.exists()) return null;
			}
		}
		return importedFile;
	}

	/**
	 * Return the location where ANTLR will generate output files for a given
	 * file. This is a base directory and output files will be relative to
	 * here in some cases such as when -o option is used and input files are
	 * given relative to the input directory.
	 *
	 * @param fileNameWithPath path to input source
	 */
	public File getOutputDirectory(String fileNameWithPath) {
		if (fileSystem != null) {
			return ToolIoSupport.getOutputDirectory(this, fileSystem, fileNameWithPath);
		}
		int lastSep = fileNameWithPath != null ? Math.max(fileNameWithPath.lastIndexOf(File.separatorChar), fileNameWithPath.lastIndexOf('/')) : -1;
		String fileDirectory = lastSep == -1 ? "." : fileNameWithPath.substring(0, lastSep);
		if (!haveOutputDir) {
			return new File(fileDirectory);
		}
		if (exact_output_dir
			|| new File(fileDirectory).isAbsolute()
			|| fileDirectory.startsWith("~")) {
			return new File(outputDirectory);
		}
		return new File(outputDirectory, fileDirectory);
	}

	protected void writeDOTFile(Grammar g, Rule r, String dot) throws IOException {
		writeDOTFile(g, r.g.name + "." + r.name, dot);
	}

	protected void writeDOTFile(Grammar g, String name, String dot) throws IOException {
		try (Writer fw = getOutputFileWriter(g, name + ".dot")) {
			fw.write(dot);
		}
	}

	public void help() {
		ToolIoSupport.printHelp(this);
	}

    public void log(@Nullable String component, String msg) { logMgr.log(component, msg); }
    public void log(String msg) { log(null, msg); }

	public int getNumErrors() { return errMgr.getNumErrors(); }

	public void addListener(ANTLRToolListener tl) {
		if ( tl!=null ) listeners.add(tl);
	}
	public void removeListener(ANTLRToolListener tl) { listeners.remove(tl); }
	public void removeListeners() { listeners.clear(); }
	public List<ANTLRToolListener> getListeners() { return listeners; }

	public void info(String msg) {
		if ( listeners.isEmpty() ) {
			defaultListener.info(msg);
			return;
		}
		for (ANTLRToolListener l : listeners) l.info(msg);
	}
	public void error(ANTLRMessage msg) {
		if ( listeners.isEmpty() ) {
			defaultListener.error(msg);
			return;
		}
		for (ANTLRToolListener l : listeners) l.error(msg);
	}
	public void warning(ANTLRMessage msg) {
		if ( listeners.isEmpty() ) {
			defaultListener.warning(msg);
		}
		else {
			for (ANTLRToolListener l : listeners) l.warning(msg);
		}

		if (warnings_are_errors) {
			errMgr.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ANTLRMessage(ErrorType.WARNING_TREATED_AS_ERROR));
		}
	}

	public void version() {
		info("ANTLR Parser Generator  Version " + VERSION);
	}

	public void exit(int e) { System.exit(e); }

	public void panic() { throw new Error("ANTLR panic"); }

}
