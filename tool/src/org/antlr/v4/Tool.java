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
import org.antlr.v4.misc.Graph;
import org.antlr.v4.misc.Utils;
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
import org.stringtemplate.v4.STGroup;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.lang.reflect.Field;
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
		new Option("gen_static_lexer_dfa",        "-static-lexer-dfa", "generate opt-in AOT bounded static lexer DFA tables"),
		new Option("gen_static_parser_dfa",       "-static-parser-dfa", "generate opt-in AOT bounded hybrid parser SLL DFA tables"),
		new Option("perf_lint",                   "-perf-lint", "emit performance optimization advisories for the grammar"),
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
	private static final int DEFAULT_OUTPUT_BUFFER_SIZE = 16384;

	private ToolFileSystem fileSystem;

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
		int i=0;
		while ( args!=null && i<args.length ) {
			String arg = args[i];
			i++;
			if ( arg.startsWith("-D") ) { // -Dlanguage=Java syntax
				handleOptionSetArg(arg);
				continue;
			}
			if ( arg.isEmpty() ) {
				errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
				continue;
			}
			if ( arg.charAt(0)!='-' ) { // file name
				if ( !grammarFiles.contains(arg) ) grammarFiles.add(arg);
				continue;
			}
			boolean found = false;
			for (Option o : optionDefs) {
				if ( arg.equals(o.name) ) {
					found = true;
					String argValue = null;
					if ( o.argType==OptionArgType.STRING ) {
						if ( i>=args.length ) {
							errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
							// Leave the field unset so the defaults below still run.
							continue;
						}
						argValue = args[i];
						i++;
					}
					// use reflection to set field
					Class<? extends Tool> c = this.getClass();
					try {
						Field f = c.getField(o.fieldName);
						if ( argValue==null ) {
							if ( arg.startsWith("-no-") ) f.setBoolean(this, false);
							else f.setBoolean(this, true);
						}
						else f.set(this, argValue);
					}
					catch (Exception e) {
						errMgr.toolError(ErrorType.INTERNAL_ERROR, "can't access field "+o.fieldName);
					}
				}
			}
			if ( !found ) {
				errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
			}
		}
		if (fileSystem != null) {
			ToolIoSupport.validateOutputDirectory(this, fileSystem);
			ToolIoSupport.validateLibDirectory(this, fileSystem);
		}
		else {
			if ( outputDirectory!=null ) {
				outputDirectory = stripTrailingSeparator(outputDirectory);
				File outDir = new File(outputDirectory);
				haveOutputDir = true;
				if (outDir.exists() && !outDir.isDirectory()) {
					errMgr.toolError(ErrorType.OUTPUT_DIR_IS_FILE, outputDirectory);
					outputDirectory = ".";
				}
			}
			else {
				outputDirectory = ".";
			}
			if ( libDirectory!=null ) {
				libDirectory = stripTrailingSeparator(libDirectory);
				File outDir = new File(libDirectory);
				if (!outDir.exists()) {
					errMgr.toolError(ErrorType.DIR_NOT_FOUND, libDirectory);
					libDirectory = ".";
				}
			}
			else {
				libDirectory = ".";
			}
		}
		if ( launch_ST_inspector ) {
			STGroup.trackCreationEvents = true;
			return_dont_exit = true;
		}
	}

	static String stripTrailingSeparator(String dir) {
		int len = dir.length();
		if (len <= 1) {
			return dir;
		}
		char last = dir.charAt(len - 1);
		if (last != '/' && last != '\\') {
			return dir;
		}
		if (len == 3 && dir.charAt(1) == ':') {
			char c0 = dir.charAt(0);
			if ((c0 >= 'A' && c0 <= 'Z') || (c0 >= 'a' && c0 <= 'z')) {
				return dir;
			}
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

		if ( generate_ATN_dot ) generateATNs(g);

		if (gencode && errMgr.getNumErrors()==prevErrors ) InterpreterDataGenerator.write(this, g);

		// PERFORM GRAMMAR ANALYSIS ON ATN: BUILD DECISION DFAs
		AnalysisPipeline anal = new AnalysisPipeline(g);
		anal.process();

		if ( !g.isLexer() && g.tool.getNumErrors()==prevErrors ) {
			org.antlr.v4.semantics.PredicatePurityAnalyzer.check(g);
		}

		if ( g.tool.getNumErrors()>prevErrors ) return;

		if ( perf_lint ) {
			org.antlr.v4.semantics.GrammarPerfLinter.lint(g);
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
		Graph<String> g = new Graph<String>();
		List<GrammarRootAST> roots = new ArrayList<GrammarRootAST>();
		for (String fileName : fileNames) {
			int errorsBefore = errMgr.getNumErrors();
			GrammarAST t = parseGrammar(fileName);
			if ( t==null || t instanceof GrammarASTErrorNode) continue; // came back as error node
			if ( ((GrammarRootAST)t).hasErrors ) continue;
			// A syntax diagnostic can be reported without hasErrors, for example
			// an unterminated string. Building an ATN from that tree crashes.
			// A later file that parsed cleanly is still processed.
			if ( errMgr.getNumErrors() > errorsBefore ) continue;
			GrammarRootAST root = (GrammarRootAST)t;
			roots.add(root);
			root.fileName = fileName;
			String grammarName = root.getChild(0).getText();

			GrammarAST tokenVocabNode = findOptionValueAST(root, "tokenVocab");
			// Make grammars depend on any tokenVocab options
			if ( tokenVocabNode!=null ) {
				String vocabName = tokenVocabNode.getText();
				// Strip quote characters if any
				int len = vocabName.length();
				int firstChar = vocabName.charAt(0);
				int lastChar = vocabName.charAt(len - 1);
				if (len >= 2 && firstChar == '\'' && lastChar == '\'') {
					vocabName = vocabName.substring(1, len-1);
				}
				// Use only the leaf filename portion across '/' and '\' separators
				vocabName = Utils.extractFileName(vocabName);
				g.addEdge(grammarName, vocabName);
			}
			// add cycle to graph so we always process a grammar if no error
			// even if no dependency
			g.addEdge(grammarName, grammarName);
		}

		List<String> sortedGrammarNames = g.sort();

		List<GrammarRootAST> sortedRoots = new ArrayList<GrammarRootAST>();
		for (String grammarName : sortedGrammarNames) {
			for (GrammarRootAST root : roots) {
				if ( root.getGrammarName().equals(grammarName) ) {
					sortedRoots.add(root);
					break;
				}
			}
		}

		return sortedRoots;
	}

	/** Manually get option node from tree; return null if no defined. */
	public static GrammarAST findOptionValueAST(GrammarRootAST root, String option) {
		GrammarAST options = (GrammarAST)root.getFirstChildWithType(ANTLRParser.OPTIONS);
		if ( options!=null && options.getChildCount() > 0 ) {
			for (Object o : options.getChildren()) {
				GrammarAST c = (GrammarAST)o;
				if ( c.getType() == ANTLRParser.ASSIGN &&
					 c.getChild(0).getText().equals(option) )
				{
					return (GrammarAST)c.getChild(1);
				}
			}
		}
		return null;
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
		Charset charset = resolveCharset(grammarEncoding);
		File outputDir = getOutputDirectory(g.fileName);
		File outputFile = new File(outputDir, fileName);
		if (!outputDir.exists()) {
			outputDir.mkdirs();
		}
		FileOutputStream fos = new FileOutputStream(outputFile);
		try {
			OutputStreamWriter osw = (charset != null)
				? new OutputStreamWriter(fos, charset)
				: new OutputStreamWriter(fos);
			int bufSize = (fileName.endsWith(".tokens") || fileName.endsWith(".interp"))
				? SMALL_OUTPUT_BUFFER_SIZE : DEFAULT_OUTPUT_BUFFER_SIZE;
			return new BufferedWriter(osw, bufSize);
		}
		catch (RuntimeException ex) {
			try {
				fos.close();
			}
			catch (Exception closeEx) {
				ex.addSuppressed(closeEx);
			}
			throw ex;
		}
	}

	@Nullable
	static Charset resolveCharset(@Nullable String encoding) throws UnsupportedEncodingException {
		if (encoding == null) {
			return null;
		}
		try {
			return Charset.forName(encoding);
		}
		catch (IllegalArgumentException ex) {
			UnsupportedEncodingException uee = new UnsupportedEncodingException(encoding);
			uee.initCause(ex);
			throw uee;
		}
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
		int lastSep = fileNameWithPath != null ? fileNameWithPath.lastIndexOf(File.separatorChar) : -1;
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
