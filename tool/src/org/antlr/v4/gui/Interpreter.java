/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.DecisionInfo;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarParserInterpreter;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Command-line grammar interpreter that parses input using
 * {@link GrammarParserInterpreter} without generating or compiling target code,
 * optionally printing tokens, parse tree text, a Swing GUI view, trace output,
 * or per-decision profiling metrics in CSV format.
 *
 * <pre>
 * java org.antlr.v4.gui.Interpreter [X.g4 | XParser.g4 XLexer.g4] startRuleName
 *     [-tokens] [-tree] [-gui] [-encoding encodingname]
 *     [-trace] [-profile filename.csv] [input-filename]
 * </pre>
 *
 * @since 4.13.2.25
 */
public class Interpreter {
	/** CSV header column names emitted by {@code -profile}. */
	public static final String[] profilerColumnNames = { // NOSONAR java:S2386 - upstream public constant parity
		"Rule", "Invocations", "Time (ms)", "Total k", "Max k", "Ambiguities", "DFA cache miss"
	};

	private static final String FLAG_TREE = "-tree";
	private static final String FLAG_GUI = "-gui";
	private static final String FLAG_TOKENS = "-tokens";
	private static final String FLAG_TRACE = "-trace";
	private static final String FLAG_PROFILE = "-profile";
	private static final String FLAG_ENCODING = "-encoding";
	private static final String GRAMMAR_SUFFIX = ".g4";

	/**
	 * Grammar variant that skips {@code tokenVocab} file lookups when both
	 * split lexer and parser grammars are supplied directly on the command line.
	 */
	protected static class IgnoreTokenVocabGrammar extends Grammar {
		/**
		 * Constructs a grammar backed by an explicit in-memory token vocabulary source.
		 *
		 * @param fileName grammar file path
		 * @param grammarText grammar source text
		 * @param tokenVocabSource companion lexer grammar providing token types
		 * @param listener tool listener receiving diagnostics
		 * @throws RecognitionException if the grammar text fails to parse
		 */
		public IgnoreTokenVocabGrammar(String fileName,
									   String grammarText,
									   Grammar tokenVocabSource,
									   ANTLRToolListener listener)
			throws RecognitionException
		{
			super(fileName, grammarText, tokenVocabSource, listener);
		}

		/**
		 * Imports tokens from tokens file.
		 * @since 4.13.2.25
		 */
		@Override
		public void importTokensFromTokensFile() {
			// Skip .tokens lookup; split grammars are provided directly to Interpreter.
		}
	}

	/** Combined or standalone grammar file path. */
	protected String grammarFileName;
	/** Parser grammar file path when interpreting a split pair. */
	protected String parserGrammarFileName;
	/** Lexer grammar file path when interpreting a split pair. */
	protected String lexerGrammarFileName;
	/** Name of the parser start rule to invoke. */
	protected String startRuleName;
	/** Whether {@code -tree} was specified. */
	protected boolean printTree = false;
	/** Whether {@code -gui} was specified. */
	protected boolean gui = false;
	/** Whether {@code -trace} was specified. */
	protected boolean trace = false;
	/** Explicit input encoding name from {@code -encoding}, or {@code null} for platform default. */
	protected String encoding = null;
	/** Whether {@code -tokens} was specified. */
	protected boolean showTokens = false;
	/** Output CSV file path from {@code -profile}, or {@code null} if profiling is disabled. */
	protected String profileFileName = null;
	/** Input file path, or {@code null} to read from {@code System.in}. */
	protected String inputFileName;
	/** Standard output stream for parse trees and token dumps. */
	/**
	 * NOSONAR java:S106 - default CLI output stream.
	 * @since 4.13.2.25
	 */
	protected PrintStream out = System.out; // NOSONAR java:S106 - default CLI output stream
	/** Error output stream for CLI usage and grammar diagnostics. */
	/**
	 * NOSONAR java:S106 - default CLI error stream.
	 * @since 4.13.2.25
	 */
	protected PrintStream err = System.err; // NOSONAR java:S106 - default CLI error stream

	/**
	 * Constructs an {@link Interpreter} using {@code System.out} and {@code System.err}.
	 *
	 * @param args CLI arguments
	 * @since 4.13.2.25
	 */
	public Interpreter(String[] args) {
		this(args, System.out, System.err); // NOSONAR java:S106 - default CLI streams
	}

	/**
	 * Constructs an {@link Interpreter} with explicit output and error streams
	 * (enabling deterministic in-process testing without mutating global streams).
	 *
	 * @param args CLI arguments
	 * @param out standard output stream
	 * @param err error output stream
	 * @since 4.13.2.25
	 */
	public Interpreter(String[] args, PrintStream out, PrintStream err) {
		this.out = out != null ? out : System.out; // NOSONAR java:S106
		this.err = err != null ? err : System.err; // NOSONAR java:S106
		parseArgs(args);
	}

	private void clearGrammarTargets() {
		grammarFileName = null;
		parserGrammarFileName = null;
		lexerGrammarFileName = null;
	}

	private void parseArgs(String[] args) {
		if (args == null || args.length < 2 || args[0] == null || args[1] == null) {
			printUsage();
			return;
		}
		int i = 0;
		grammarFileName = args[i++];
		if (args[i].toLowerCase(Locale.ROOT).endsWith(GRAMMAR_SUFFIX)) {
			parserGrammarFileName = grammarFileName;
			lexerGrammarFileName = args[i++];
			grammarFileName = null;
			if (parserGrammarFileName.toLowerCase(Locale.ROOT).endsWith("lexer.g4")) {
				String swap = parserGrammarFileName;
				parserGrammarFileName = lexerGrammarFileName;
				lexerGrammarFileName = swap;
			}
		}
		if (i >= args.length || args[i] == null) {
			clearGrammarTargets();
			printUsage();
			return;
		}
		startRuleName = args[i++];
		while (i < args.length) {
			int next = parseFlag(args, i);
			if (next < 0) {
				clearGrammarTargets();
				return;
			}
			i = next;
		}
	}

	private int parseFlag(String[] args, int index) {
		String arg = args[index++];
		if (arg == null) {
			return index;
		}
		if (arg.isEmpty() || arg.charAt(0) != '-') {
			inputFileName = arg;
			return index;
		}
		if (FLAG_TREE.equals(arg)) {
			printTree = true;
		}
		else if (FLAG_GUI.equals(arg)) {
			gui = true;
		}
		else if (FLAG_TOKENS.equals(arg)) {
			showTokens = true;
		}
		else if (FLAG_TRACE.equals(arg)) {
			trace = true;
		}
		else if (FLAG_PROFILE.equals(arg)) {
			if (index >= args.length || args[index] == null || args[index].startsWith("-")) {
				err.println("missing CSV filename on -profile (ignoring -profile)");
				return index;
			}
			profileFileName = args[index++];
			if (!profileFileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
				err.println("warning: missing '.csv' suffix on -profile filename: " + profileFileName);
			}
		}
		else if (FLAG_ENCODING.equals(arg)) {
			if (index >= args.length || args[index] == null) {
				err.println("missing encoding on -encoding");
				return -1;
			}
			encoding = args[index++];
		}
		else {
			err.println("unknown option: " + arg);
		}
		return index;
	}

	private void printUsage() {
		err.println("java org.antlr.v4.gui.Interpreter [X.g4|XParser.g4 XLexer.g4] startRuleName\n" +
			"  [-tokens] [-tree] [-gui] [-encoding encodingname]\n" +
			"  [-trace] [-profile filename.csv] [input-filename]");
		err.println("Omitting input-filename makes Interpreter read from stdin.");
	}

	/**
	 * Executes the configured grammar interpretation run and returns profiling
	 * metadata when available.
	 *
	 * @return {@link ParseInfo} from the interpreter run, or {@code null} if
	 * no grammar was loaded or the start rule was not found
	 * @throws RecognitionException if the grammar itself cannot be parsed
	 * @throws IOException if a grammar, input, or profile file cannot be read or written
	 */
	protected ParseInfo interp() throws RecognitionException, IOException {
		if (grammarFileName == null && parserGrammarFileName == null && lexerGrammarFileName == null) {
			return null;
		}
		Grammar[] loaded = loadGrammars();
		Grammar g = loaded[0];
		LexerGrammar lg = (LexerGrammar) loaded[1];

		CharStream charStream = createInputStream();
		if (charStream == null) {
			return null;
		}

		LexerInterpreter lexEngine = (lg != null)
			? lg.createLexerInterpreter(charStream)
			: g.createLexerInterpreter(charStream);
		CommonTokenStream tokens = new CommonTokenStream(lexEngine);
		tokens.fill();

		if (showTokens) {
			printTokens(tokens, lexEngine);
		}

		GrammarParserInterpreter parser = g.createGrammarParserInterpreter(tokens);
		if (profileFileName != null) {
			parser.setProfile(true);
		}
		parser.setTrace(trace);

		Rule r = g.rules.get(startRuleName);
		if (r == null) {
			err.println("No such start rule: " + startRuleName);
			return null;
		}
		ParseTree tree = parser.parse(r.index);
		ParseInfo parseInfo = parser.getParseInfo();

		if (printTree) {
			out.println(tree.toStringTree(parser));
		}
		if (gui) {
			Trees.inspect(tree, parser);
		}
		if (profileFileName != null && parseInfo != null) {
			dumpProfilerCSV(parser, parseInfo);
		}
		return parseInfo;
	}

	private ANTLRToolListener createDiagnosticListener(final Tool tool) {
		return new ANTLRToolListener() {
			@Override
			public void info(String msg) {
				out.println(msg);
			}

			@Override
			public void error(org.antlr.v4.tool.ANTLRMessage msg) {
				err.println(tool.errMgr.getMessageTemplate(msg).render());
			}

			@Override
			public void warning(org.antlr.v4.tool.ANTLRMessage msg) {
				err.println(tool.errMgr.getMessageTemplate(msg).render());
			}
		};
	}

	private Grammar[] loadGrammars() throws RecognitionException, IOException {
		Tool tool = new Tool();
		ANTLRToolListener listener = createDiagnosticListener(tool);
		if (grammarFileName != null) {
			String grammarContent = readFileUtf8(grammarFileName);
			Grammar g = new Grammar(grammarFileName, grammarContent, null, listener);
			return new Grammar[] { g, null };
		}
		String lexerGrammarContent = readFileUtf8(lexerGrammarFileName);
		LexerGrammar lg = new LexerGrammar(lexerGrammarFileName, lexerGrammarContent, listener);
		String parserGrammarContent = readFileUtf8(parserGrammarFileName);
		Grammar g = new IgnoreTokenVocabGrammar(parserGrammarFileName, parserGrammarContent, lg, listener);
		return new Grammar[] { g, lg };
	}

	private CharStream createInputStream() throws IOException {
		Charset charset = encoding == null ? Charset.defaultCharset() : Charset.forName(encoding);
		if (inputFileName == null) {
			return CharStreams.fromStream(System.in, charset);
		}
		try {
			return CharStreams.fromPath(Paths.get(inputFileName), charset);
		}
		catch (NoSuchFileException nsfe) {
			err.println("Can't find input file " + inputFileName);
			throw nsfe;
		}
	}

	private void printTokens(CommonTokenStream tokens, LexerInterpreter lexEngine) {
		for (Token tok : tokens.getTokens()) {
			if (tok instanceof CommonToken) {
				out.println(((CommonToken) tok).toString(lexEngine));
			}
			else {
				out.println(tok.toString());
			}
		}
	}

	private static String readFileUtf8(String path) throws IOException {
		return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
	}

	private void dumpProfilerCSV(GrammarParserInterpreter parser, ParseInfo parseInfo) throws IOException {
		int decisionCount = parser.getATN().decisionToState.size();
		String[] ruleNamesByDecision = new String[decisionCount];
		for (int i = 0; i < decisionCount; i++) {
			ruleNamesByDecision[i] = parser.getRuleNames()[parser.getATN().getDecisionState(i).ruleIndex];
		}

		DecisionInfo[] decisionInfo = parseInfo.getDecisionInfo();
		try (BufferedWriter writer = Files.newBufferedWriter(Paths.get(profileFileName), StandardCharsets.UTF_8)) {
			writeCsvHeader(writer);
			for (int decision = 0; decision < decisionInfo.length; decision++) {
				for (int col = 0; col < profilerColumnNames.length; col++) {
					if (col > 0) {
						writer.write(',');
					}
					Object val = getValue(decisionInfo[decision], ruleNamesByDecision, decision, col);
					writer.write(formatCsvValue(val));
				}
				writer.newLine();
			}
		}
	}

	private static void writeCsvHeader(BufferedWriter writer) throws IOException {
		for (int i = 0; i < profilerColumnNames.length; i++) {
			if (i > 0) {
				writer.write(',');
			}
			writer.write(profilerColumnNames[i]);
		}
		writer.newLine();
	}

	private static String formatCsvValue(Object val) {
		if (val instanceof Double) {
			return String.format(Locale.ROOT, "%s", val);
		}
		return String.valueOf(val);
	}

	/**
	 * Extracts the column value at {@code col} for {@code decisionInfo}.
	 *
	 * @param decisionInfo profiling metrics for {@code decision}
	 * @param ruleNamesByDecision mapping from decision index to rule name
	 * @param decision decision index
	 * @param col zero-based index into {@link #profilerColumnNames}
	 * @return formatted cell object
	 */
	public static Object getValue(DecisionInfo decisionInfo,
								  String[] ruleNamesByDecision,
								  int decision,
								  int col)
	{
		switch (col) {
			case 0:
				return String.format(Locale.ROOT, "%s:%d", ruleNamesByDecision[decision], decision);
			case 1:
				return decisionInfo.invocations;
			case 2:
				return decisionInfo.timeInPrediction / (1000.0 * 1000.0);
			case 3:
				return decisionInfo.LL_TotalLook + decisionInfo.SLL_TotalLook;
			case 4:
				return Math.max(decisionInfo.LL_MaxLook, decisionInfo.SLL_MaxLook);
			case 5:
				return decisionInfo.ambiguities.size();
			case 6:
				return decisionInfo.SLL_ATNTransitions + decisionInfo.LL_ATNTransitions;
			default:
				return "n/a";
		}
	}

	/**
	 * Command-line entry point for interpreting a grammar against an input file or stdin.
	 *
	 * @param args CLI arguments
	 * @throws RecognitionException if the grammar itself cannot be parsed
	 * @throws IOException if a grammar, input, or profile file cannot be read or written
	 */
	public static void main(String[] args) throws RecognitionException, IOException {
		Interpreter interpreter = new Interpreter(args);
		try {
			interpreter.interp();
		}
		catch (NoSuchFileException nsfe) {
			System.exit(1);
		}
	}
}
