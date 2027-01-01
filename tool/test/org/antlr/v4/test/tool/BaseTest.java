/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.ATNPrinter;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.WritableToken;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.DefaultToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarSemanticsMessage;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.junit.Before;
import org.junit.rules.TestRule;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public abstract class BaseTest {
	private static final Logger LOGGER = Logger.getLogger(BaseTest.class.getName());

	public static final String newline = System.getProperty("line.separator");
	public static final String pathSep = System.getProperty("path.separator");
	public static final boolean TEST_IN_SAME_PROCESS = Boolean.parseBoolean(System.getProperty("antlr.testinprocess"));
	public static final boolean STRICT_COMPILE_CHECKS = Boolean.parseBoolean(System.getProperty("antlr.strictcompile"));
	public static final boolean PRESERVE_TEST_DIR = Boolean.parseBoolean(System.getProperty("antlr.preserve-test-dir"));
	public static final String BASE_TEST_DIR;
	public static final boolean CREATE_PER_TEST_DIRECTORIES;
	public static final String CLASSPATH = System.getProperty("java.class.path");

	static {
		String baseTestDir = System.getProperty("antlr.java-test-dir");
		boolean perTestDirectories = false;
		if (baseTestDir == null || baseTestDir.isEmpty()) {
			baseTestDir = System.getProperty("java.io.tmpdir");
			perTestDirectories = true;
		}
		if (!new File(baseTestDir).isDirectory()) {
			throw new UnsupportedOperationException("The specified base test directory does not exist: " + baseTestDir);
		}
		BASE_TEST_DIR = baseTestDir;
		CREATE_PER_TEST_DIRECTORIES = perTestDirectories;
	}

	public String tmpdir = null;

	/** Stderr collected during recognizer execution; does not capture ANTLR Tool errors. */
	protected String stderrDuringParse;

	private BaseTestInMemorySupport inMemory;

	@org.junit.Rule
	public final TestRule testWatcher = new TestWatcher() {
		@Override
		protected void succeeded(Description description) {
			if (!PRESERVE_TEST_DIR) {
				eraseTempDir();
			}
		}
	};

	private static final java.util.concurrent.atomic.AtomicLong TEST_DIR_SEQ =
		new java.util.concurrent.atomic.AtomicLong();
	private static final String FORK_TAG =
		"f" + System.getProperty("surefire.forkNumber", "0")
		+ "-" + Long.toString(System.nanoTime() & 0xFFFFFFFL, 36);

	@Before
	public void setUp() throws Exception {
		inMemory = null;
		if (CREATE_PER_TEST_DIRECTORIES) {
			String testDirectory = getClass().getSimpleName() + "-" + FORK_TAG
				+ "-" + System.currentTimeMillis()
				+ "-" + TEST_DIR_SEQ.incrementAndGet();
			tmpdir = new File(BASE_TEST_DIR, testDirectory).getAbsolutePath();
		}
		else {
			tmpdir = new File(BASE_TEST_DIR).getAbsolutePath();
			if (!PRESERVE_TEST_DIR && new File(tmpdir).exists()) {
				eraseFiles();
			}
		}
	}

	protected boolean testInSameProcess() { return TEST_IN_SAME_PROCESS; }

	/**
	 * Opt-in hook enabling zero-disk {@link org.antlr.v4.tool.OverlayToolFileSystem}
	 * + single-pass in-memory {@link JavaCompiler} execution for eligible
	 * {@link BaseTest} suites. Defaults to {@code false} and is always disabled
	 * when running out-of-process or preserving temp directories.
	 */
	protected boolean useInMemoryPipeline() { return false; }

	private boolean isInMemoryActive() {
		return useInMemoryPipeline() && testInSameProcess() && !PRESERVE_TEST_DIR && CREATE_PER_TEST_DIRECTORIES;
	}

	private BaseTestInMemorySupport inMemory() {
		if (inMemory == null) {
			inMemory = new BaseTestInMemorySupport();
		}
		return inMemory;
	}

	protected Tool newTool(String[] args) { return new Tool(args); }

	protected Tool newTool() { return new Tool(new String[] { "-o", tmpdir }); }

	protected ATN createATN(Grammar g, boolean useSerializer) {
		if (g.atn == null) {
			semanticProcess(g);
			assertEquals(0, g.tool.getNumErrors());
			ParserATNFactory f = g.isLexer() ? new LexerATNFactory((LexerGrammar) g) : new ParserATNFactory(g);
			g.atn = f.createATN();
			assertEquals(0, g.tool.getNumErrors());
		}
		if (useSerializer) {
			char[] serialized = ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames()));
			return new ATNDeserializer().deserialize(serialized);
		}
		return g.atn;
	}

	protected void semanticProcess(Grammar g) {
		if (g.ast != null && !g.ast.hasErrors) {
			Tool antlr = new Tool();
			new SemanticPipeline(g).process();
			if (g.getImportedGrammars() != null) {
				for (Grammar imp : g.getImportedGrammars()) {
					antlr.processNonCombinedGrammar(imp, false);
				}
			}
		}
	}

	public DFA createDFA(Grammar g, DecisionState s) {
		return null;
	}

	public IntegerList getTokenTypesViaATN(String input, LexerATNSimulator lexerATN) {
		CharStream in = CharStreams.fromString(input);
		IntegerList tokenTypes = new IntegerList();
		int ttype;
		do {
			ttype = lexerATN.match(in, Lexer.DEFAULT_MODE);
			tokenTypes.add(ttype);
		} while (ttype != Token.EOF);
		return tokenTypes;
	}

	public List<String> getTokenTypes(LexerGrammar lg, ATN atn, CharStream input) {
		LexerATNSimulator interp = new LexerATNSimulator(atn);
		List<String> tokenTypes = new ArrayList<String>();
		int ttype;
		boolean hitEOF = false;
		do {
			if (hitEOF) {
				tokenTypes.add("EOF");
				break;
			}
			int t = input.LA(1);
			ttype = interp.match(input, Lexer.DEFAULT_MODE);
			tokenTypes.add(ttype == Token.EOF ? "EOF" : lg.typeToTokenList.get(ttype));
			if (t == IntStream.EOF) {
				hitEOF = true;
			}
		} while (ttype != Token.EOF);
		return tokenTypes;
	}

	protected String load(String fileName, @Nullable String encoding) throws IOException {
		if (fileName == null) {
			return null;
		}
		String fullFileName = getClass().getPackage().getName().replace('.', '/') + '/' + fileName;
		InputStream fis = getClass().getClassLoader().getResourceAsStream(fullFileName);
		InputStreamReader isr = encoding != null ? new InputStreamReader(fis, encoding) : new InputStreamReader(fis);
		try {
			char[] data = new char[65000];
			int n = isr.read(data);
			return new String(data, 0, n);
		}
		finally {
			isr.close();
		}
	}

	protected boolean compile(String... fileNames) {
		if (isInMemoryActive()) {
			return inMemory().compile(tmpdir, pathSep, getCompileOptions(), fileNames);
		}
		List<File> files = new ArrayList<File>(fileNames.length);
		for (String fileName : fileNames) {
			files.add(new File(tmpdir, fileName));
		}
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, Charset.forName("UTF-8"));
		try {
			Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromFiles(files);
			return compiler.getTask(null, fileManager, null, getCompileOptions(), null, units).call();
		}
		finally {
			try {
				fileManager.close();
			}
			catch (IOException ioe) {
				ioe.printStackTrace(System.err);
			}
		}
	}

	public List<String> getCompileOptions() {
		List<String> opts = new ArrayList<String>();
		Collections.addAll(opts, "-g", "-source", "1.8", "-target", "1.8", "-implicit:class", "-Xlint:-options");
		String bootclasspath = getBootClassPath();
		if (bootclasspath != null) {
			Collections.addAll(opts, "-bootclasspath", bootclasspath);
		}
		if (STRICT_COMPILE_CHECKS) {
			Collections.addAll(opts, "-Xlint", "-Xlint:-serial", "-Werror");
		}
		Collections.addAll(opts, "-d", tmpdir, "-cp", tmpdir + pathSep + CLASSPATH);
		return opts;
	}

	public String getBootClassPath() {
		String path = System.getProperty("bootclasspath.java6");
		if (path != null) {
			return path;
		}
		path = System.getProperty("java6.home");
		if (path == null) {
			path = System.getenv("JAVA6_HOME");
		}
		return path != null ? path + File.separatorChar + "lib" + File.separatorChar + "rt.jar" : null;
	}

	protected ErrorQueue antlr(String grammarFileName, boolean defaultListener, String... extraOptions) {
		if (isInMemoryActive()) {
			return inMemory().runAntlr(tmpdir, grammarFileName, defaultListener, extraOptions);
		}
		List<String> options = new ArrayList<String>();
		Collections.addAll(options, extraOptions);
		if (!options.contains("-o")) {
			Collections.addAll(options, "-o", tmpdir);
		}
		if (!options.contains("-lib")) {
			Collections.addAll(options, "-lib", tmpdir);
		}
		if (!options.contains("-encoding")) {
			Collections.addAll(options, "-encoding", "UTF-8");
		}
		options.add(new File(tmpdir, grammarFileName).toString());

		Tool antlr = newTool(options.toArray(new String[options.size()]));
		ErrorQueue equeue = new ErrorQueue(antlr);
		antlr.addListener(equeue);
		if (defaultListener) {
			antlr.addListener(new DefaultToolListener(antlr));
		}
		antlr.processGrammarsOnCommandLine();
		return equeue;
	}

	protected ErrorQueue antlr(String grammarFileName, String grammarStr, boolean defaultListener, String... extraOptions) {
		if (isInMemoryActive()) {
			inMemory().putGrammarText(grammarFileName, grammarStr);
			return antlr(grammarFileName, defaultListener, extraOptions);
		}
		mkdir(tmpdir);
		writeFile(tmpdir, grammarFileName, grammarStr);
		return antlr(grammarFileName, defaultListener, extraOptions);
	}

	protected String execLexer(String grammarFileName, String grammarStr, String lexerName, String input) {
		return execLexer(grammarFileName, grammarStr, lexerName, input, false);
	}

	protected String execLexer(String grammarFileName, String grammarStr, String lexerName, String input, boolean showDFA) {
		if (isInMemoryActive()) {
			ErrorQueue equeue = antlr(grammarFileName, grammarStr, false);
			assertTrue("ANTLR errors: " + equeue.errors, equeue.errors.isEmpty());
			inMemory().setInputText(input);
			inMemory().putLexerTestFile(lexerName, showDFA);
			assertTrue(compile(lexerName + ".java", "Test.java"));
			return execClass("Test");
		}
		assertTrue(rawGenerateAndBuildRecognizer(grammarFileName, grammarStr, null, lexerName));
		writeFile(tmpdir, "input", input);
		writeLexerTestFile(lexerName, showDFA);
		compile("Test.java");
		return execClass("Test");
	}

	public ParseTree execParser(String startRuleName, String input, String parserName, String lexerName) throws Exception {
		Tuple2<Parser, Lexer> pl = getParserAndLexer(input, parserName, lexerName);
		return execStartRule(startRuleName, pl.getItem1());
	}

	public ParseTree execStartRule(String startRuleName, Parser parser)
		throws IllegalAccessException, InvocationTargetException, NoSuchMethodException
	{
		Method startRule;
		Object[] args = null;
		try {
			startRule = parser.getClass().getMethod(startRuleName);
		}
		catch (NoSuchMethodException nsme) {
			startRule = parser.getClass().getMethod(startRuleName, int.class);
			args = new Integer[] { 0 };
		}
		return (ParseTree) startRule.invoke(parser, args);
	}

	public Tuple2<Parser, Lexer> getParserAndLexer(String input, String parserName, String lexerName) throws Exception {
		Constructor<? extends Lexer> ctor = loadLexerClassFromTempDir(lexerName).getConstructor(CharStream.class);
		Lexer lexer = ctor.newInstance(CharStreams.fromString(input));
		Constructor<? extends Parser> pctor = loadParserClassFromTempDir(parserName).getConstructor(TokenStream.class);
		Parser parser = pctor.newInstance(new CommonTokenStream(lexer));
		return Tuple.create(parser, lexer);
	}

	public Class<?> loadClassFromTempDir(String name) throws Exception {
		if (isInMemoryActive() && inMemory != null && inMemory.hasCompiledClass(name)) {
			return inMemory.loadClass(name);
		}
		ClassLoader loader = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() }, ClassLoader.getSystemClassLoader());
		return loader.loadClass(name);
	}

	public Class<? extends Lexer> loadLexerClassFromTempDir(String name) throws Exception {
		return loadClassFromTempDir(name).asSubclass(Lexer.class);
	}

	public Class<? extends Parser> loadParserClassFromTempDir(String name) throws Exception {
		return loadClassFromTempDir(name).asSubclass(Parser.class);
	}

	protected String execParser(String grammarFileName, String grammarStr, String parserName,
								String lexerName, String startRuleName, String input, boolean debug)
	{
		return execParser(grammarFileName, grammarStr, parserName, lexerName, startRuleName, input, debug, false);
	}

	protected String execParser(String grammarFileName, String grammarStr, String parserName,
								String lexerName, String startRuleName, String input, boolean debug, boolean profile)
	{
		if (isInMemoryActive()) {
			ErrorQueue equeue = antlr(grammarFileName, grammarStr, false, "-visitor");
			assertTrue("ANTLR errors: " + equeue.errors, equeue.errors.isEmpty());
			inMemory().setInputText(input);
			inMemory().putParserTestFile(parserName, lexerName, startRuleName, debug, profile);
			assertTrue(compile(inMemory().collectParserSourceFiles(grammarFileName, parserName, lexerName)));
			return execClass("Test");
		}
		assertTrue(rawGenerateAndBuildRecognizer(grammarFileName, grammarStr, parserName, lexerName, "-visitor"));
		writeFile(tmpdir, "input", input);
		return rawExecRecognizer(parserName, lexerName, startRuleName, debug, profile);
	}

	protected boolean rawGenerateAndBuildRecognizer(String grammarFileName, String grammarStr,
													@Nullable String parserName, String lexerName, String... extraOptions)
	{
		return rawGenerateAndBuildRecognizer(grammarFileName, grammarStr, parserName, lexerName, false, extraOptions);
	}

	protected boolean rawGenerateAndBuildRecognizer(String grammarFileName, String grammarStr,
													@Nullable String parserName, String lexerName,
													boolean defaultListener, String... extraOptions)
	{
		ErrorQueue equeue = antlr(grammarFileName, grammarStr, defaultListener, extraOptions);
		if (!equeue.errors.isEmpty()) {
			return false;
		}
		List<String> files = new ArrayList<String>();
		if (lexerName != null) {
			files.add(lexerName + ".java");
		}
		if (parserName != null) {
			files.add(parserName + ".java");
			Set<String> optionsSet = new HashSet<String>(Arrays.asList(extraOptions));
			String grammarName = grammarFileName.substring(0, grammarFileName.lastIndexOf('.'));
			if (!optionsSet.contains("-no-listener")) {
				files.add(grammarName + "Listener.java");
				files.add(grammarName + "BaseListener.java");
			}
			if (optionsSet.contains("-visitor")) {
				files.add(grammarName + "Visitor.java");
				files.add(grammarName + "BaseVisitor.java");
			}
		}
		return compile(files.toArray(new String[files.size()]));
	}

	protected String rawExecRecognizer(String parserName, String lexerName,
									   String parserStartRuleName, boolean debug, boolean profile)
	{
		this.stderrDuringParse = null;
		if (isInMemoryActive()) {
			if (parserName == null) {
				inMemory().putLexerTestFile(lexerName, false);
			}
			else {
				inMemory().putParserTestFile(parserName, lexerName, parserStartRuleName, debug, profile);
			}
			compile("Test.java");
			return execClass("Test");
		}
		if (parserName == null) {
			writeLexerTestFile(lexerName, false);
		}
		else {
			writeTestFile(parserName, lexerName, parserStartRuleName, debug, profile);
		}
		compile("Test.java");
		return execClass("Test");
	}

	public String execRecognizer() { return execClass("Test"); }

	public String execClass(String className) {
		if (isInMemoryActive()) {
			this.stderrDuringParse = null;
			try {
				InMemoryJavaCompilerSupport.CapturedOutput out = inMemory().execClass(tmpdir, className);
				if (!out.stderr.isEmpty()) {
					this.stderrDuringParse = out.stderr;
				}
				return out.stdout;
			}
			catch (Exception ex) {
				LOGGER.log(Level.SEVERE, null, ex);
				throw new RuntimeException(ex);
			}
		}
		if (testInSameProcess()) {
			try (URLClassLoader loader = new URLClassLoader(
					new URL[] { new File(tmpdir).toURI().toURL() }, ClassLoader.getSystemClassLoader())) {
				Method mainMethod = loader.loadClass(className).getDeclaredMethod("main", String[].class);
				PipedInputStream stdoutIn = new PipedInputStream();
				PipedInputStream stderrIn = new PipedInputStream();
				PipedOutputStream stdoutOut = new PipedOutputStream(stdoutIn);
				PipedOutputStream stderrOut = new PipedOutputStream(stderrIn);
				StreamVacuum stdoutVacuum = new StreamVacuum(stdoutIn);
				StreamVacuum stderrVacuum = new StreamVacuum(stderrIn);

				PrintStream originalOut = System.out;
				PrintStream originalErr = System.err;
				PrintStream capturedOut = new PrintStream(stdoutOut, false, "UTF-8");
				PrintStream capturedErr = new PrintStream(stderrOut, false, "UTF-8");
				System.setOut(capturedOut);
				System.setErr(capturedErr);
				Throwable primary = null;
				try {
					stdoutVacuum.start();
					stderrVacuum.start();
					mainMethod.invoke(null, (Object) new String[] { new File(tmpdir, "input").getAbsolutePath() });
				}
				catch (Throwable t) {
					primary = t;
					throw t;
				}
				finally {
					System.setErr(originalErr);
					System.setOut(originalOut);
					capturedOut.close();
					capturedErr.close();
					boolean interrupted = Thread.interrupted();
					try {
						try {
							stdoutVacuum.join(15_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
						try {
							stderrVacuum.join(15_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
						try {
							stdoutIn.close();
						}
						catch (IOException ioe) {
							if (primary != null) primary.addSuppressed(ioe);
						}
						try {
							stderrIn.close();
						}
						catch (IOException ioe) {
							if (primary != null) primary.addSuppressed(ioe);
						}
					}
					finally {
						if (interrupted) {
							Thread.currentThread().interrupt();
						}
					}
				}
				if (stderrVacuum.toString().length() > 0) {
					this.stderrDuringParse = stderrVacuum.toString();
				}
				return stdoutVacuum.toString();
			}
			catch (Exception ex) {
				LOGGER.log(Level.SEVERE, null, ex);
				throw new RuntimeException(ex);
			}
		}
		try {
			String[] args = new String[] {
				"java", "-classpath", tmpdir + pathSep + CLASSPATH,
				"-Dfile.encoding=UTF-8", className, new File(tmpdir, "input").getAbsolutePath()
			};
			Process process = Runtime.getRuntime().exec(args, null, new File(tmpdir));
			StreamVacuum stdoutVacuum = new StreamVacuum(process.getInputStream());
			StreamVacuum stderrVacuum = new StreamVacuum(process.getErrorStream());
			stdoutVacuum.start();
			stderrVacuum.start();
			process.waitFor();
			stdoutVacuum.join();
			stderrVacuum.join();
			if (stderrVacuum.toString().length() > 0) {
				this.stderrDuringParse = stderrVacuum.toString();
			}
			return stdoutVacuum.toString();
		}
		catch (Exception e) {
			throw new RuntimeException("can't exec recognizer", e);
		}
	}

	public void testErrors(String[] pairs, boolean printTree) {
		for (int i = 0; i < pairs.length; i += 2) {
			String input = pairs[i];
			String expect = pairs[i + 1];
			String fileName = getFilenameFromFirstLineOfGrammar(input.split("\n")[0]);
			ErrorQueue equeue = antlr(fileName, input, false);
			String actual = equeue.toString(true).replace(tmpdir + File.separator, "");
			String msg = input.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
			assertEquals("error in: " + msg, expect, actual);
		}
	}

	public String getFilenameFromFirstLineOfGrammar(String line) {
		String fileName = "A" + Tool.GRAMMAR_EXTENSION;
		int grIndex = line.lastIndexOf("grammar");
		int semi = line.lastIndexOf(';');
		if (grIndex >= 0 && semi >= 0) {
			int space = line.indexOf(' ', grIndex);
			fileName = line.substring(space + 1, semi) + Tool.GRAMMAR_EXTENSION;
		}
		if (fileName.length() == Tool.GRAMMAR_EXTENSION.length()) {
			fileName = "A" + Tool.GRAMMAR_EXTENSION;
		}
		return fileName;
	}

	void checkRuleATN(Grammar g, String ruleName, String expecting) {
		Rule r = g.getRule(ruleName);
		ATNState startState = g.getATN().ruleToStartState[r.index];
		assertNotNull(new DOTGenerator(g).getDOT(startState));
		assertEquals(expecting, new ATNPrinter(g, startState).asString());
	}

	public void testActions(String templates, String actionName, String action, String expected)
		throws org.antlr.runtime.RecognitionException
	{
		String name = templates.substring(0, templates.indexOf('('));
		STGroup group = new STGroupString(templates);
		ST st = group.getInstanceOf(name);
		st.add(actionName, action);
		ErrorQueue equeue = new ErrorQueue();
		Grammar g = new Grammar(st.render(), equeue);
		if (g.ast != null && !g.ast.hasErrors) {
			new SemanticPipeline(g).process();
			ATNFactory factory = g.isLexer() ? new LexerATNFactory((LexerGrammar) g) : new ParserATNFactory(g);
			g.atn = factory.createATN();
			new AnalysisPipeline(g).process();
			String output = new CodeGenerator(g).generateParser(false).render();
			String b = "#" + actionName + "#";
			String e = "#end-" + actionName + "#";
			assertEquals(expected, output.substring(output.indexOf(b) + b.length(), output.indexOf(e)));
		}
	}

	protected void checkGrammarSemanticsError(ErrorQueue equeue, GrammarSemanticsMessage expectedMessage) throws Exception {
		checkGrammarSemanticsMessage(equeue.errors, expectedMessage);
	}

	protected void checkGrammarSemanticsWarning(ErrorQueue equeue, GrammarSemanticsMessage expectedMessage) throws Exception {
		checkGrammarSemanticsMessage(equeue.warnings, expectedMessage);
	}

	private static void checkGrammarSemanticsMessage(List<ANTLRMessage> messages, GrammarSemanticsMessage expected) {
		ANTLRMessage found = null;
		for (ANTLRMessage m : messages) {
			if (m.getErrorType() == expected.getErrorType()) {
				found = m;
			}
		}
		assertNotNull("no error; " + expected.getErrorType() + " expected", found);
		assertTrue("error is not a GrammarSemanticsMessage", found instanceof GrammarSemanticsMessage);
		assertEquals(Arrays.toString(expected.getArgs()), Arrays.toString(found.getArgs()));
	}

	protected void checkError(ErrorQueue equeue, ANTLRMessage expectedMessage) throws Exception {
		ANTLRMessage found = null;
		for (ANTLRMessage m : equeue.errors) {
			if (m.getErrorType() == expectedMessage.getErrorType()) {
				found = m;
			}
		}
		assertTrue("no error; " + expectedMessage.getErrorType() + " expected", !equeue.errors.isEmpty());
		assertTrue("too many errors; " + equeue.errors, equeue.errors.size() <= 1);
		assertNotNull("couldn't find expected error: " + expectedMessage.getErrorType(), found);
		assertArrayEquals(expectedMessage.getArgs(), found.getArgs());
	}

	public static class FilteringTokenStream extends CommonTokenStream {
		Set<Integer> hide = new HashSet<Integer>();

		public FilteringTokenStream(TokenSource src) { super(src); }

		@Override
		protected boolean sync(int i) {
			if (!super.sync(i)) {
				return false;
			}
			Token t = get(i);
			if (hide.contains(t.getType())) {
				((WritableToken) t).setChannel(Token.HIDDEN_CHANNEL);
			}
			return true;
		}

		public void setTokenTypeChannel(int ttype, int channel) { hide.add(ttype); }
	}

	public static void writeFile(String dir, String fileName, String content) {
		try {
			Utils.writeFile(dir + "/" + fileName, content, "UTF-8");
		}
		catch (IOException ioe) {
			throw new RuntimeException("can't write file", ioe);
		}
	}

	protected void mkdir(String dir) { new File(dir).mkdirs(); }

	protected void writeTestFile(String parserName, String lexerName, String parserStartRuleName,
								 boolean debug, boolean profile)
	{
		ST outputFileST = new ST(
			"import org.antlr.v4.runtime.*;\n" +
			"import org.antlr.v4.runtime.tree.*;\n" +
			"import org.antlr.v4.runtime.atn.*;\n" +
			"import java.io.File;\n" +
			"import java.util.Arrays;\n" +
			"public class Test {\n" +
			"    public static void main(String[] args) throws Exception {\n" +
			"        CharStream input = CharStreams.fromFile(new File(args[0]));\n" +
			"        <lexerName> lex = new <lexerName>(input);\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lex);\n" +
			"        <createParser>\n" +
			"        parser.setBuildParseTree(true);\n" +
			"        parser.getInterpreter().reportAmbiguities = true;\n" +
			"        <profile>\n" +
			"        ParserRuleContext tree = parser.<parserStartRuleName>();\n" +
			"        <if(profile)>System.out.println(Arrays.toString(profiler.getDecisionInfo()));<endif>\n" +
			"        ParseTreeWalker.DEFAULT.walk(new TreeShapeListener(), tree);\n" +
			"    }\n" +
			"    static class TreeShapeListener implements ParseTreeListener {\n" +
			"        @Override public void visitTerminal(TerminalNode node) { }\n" +
			"        @Override public void visitErrorNode(ErrorNode node) { }\n" +
			"        @Override public void exitEveryRule(ParserRuleContext ctx) { }\n" +
			"        @Override public void enterEveryRule(ParserRuleContext ctx) {\n" +
			"            for (int i = 0; i \\< ctx.getChildCount(); i++) {\n" +
			"                ParseTree parent = ctx.getChild(i).getParent();\n" +
			"                if (!(parent instanceof RuleNode) || ((RuleNode)parent).getRuleContext() != ctx) {\n" +
			"                    throw new IllegalStateException(\"Invalid parse tree shape detected.\");\n" +
			"                }\n" +
			"            }\n" +
			"        }\n" +
			"    }\n" +
			"}"
		);
		ST createParserST = new ST(
			"        <parserName> parser = new <parserName>(tokens);\n" +
			(debug ? "        parser.addErrorListener(new DiagnosticErrorListener());\n" : "")
		);
		outputFileST.add("profile", profile
			? "ProfilingATNSimulator profiler = new ProfilingATNSimulator(parser);\nparser.setInterpreter(profiler);"
			: Collections.emptyList());
		outputFileST.add("createParser", createParserST);
		outputFileST.add("parserName", parserName);
		outputFileST.add("lexerName", lexerName);
		outputFileST.add("parserStartRuleName", parserStartRuleName);
		writeFile(tmpdir, "Test.java", outputFileST.render());
	}

	protected void writeLexerTestFile(String lexerName, boolean showDFA) {
		ST outputFileST = new ST(
			"import java.io.File;\n" +
			"import org.antlr.v4.runtime.*;\n" +
			"public class Test {\n" +
			"    public static void main(String[] args) throws Exception {\n" +
			"        CharStream input = CharStreams.fromFile(new File(args[0]));\n" +
			"        <lexerName> lex = new <lexerName>(input);\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lex);\n" +
			"        tokens.fill();\n" +
			"        for (Object t : tokens.getTokens()) System.out.println(t);\n" +
			(showDFA ? "System.out.print(lex.getInterpreter().getDFA(Lexer.DEFAULT_MODE).toLexerString());\n" : "") +
			"    }\n" +
			"}"
		);
		outputFileST.add("lexerName", lexerName);
		writeFile(tmpdir, "Test.java", outputFileST.render());
	}

	/**
	 * Feeds {@code input} to subsequent {@link #execRecognizer()} invocations,
	 * storing it in memory when the in-memory pipeline is active or writing
	 * {@code tmpdir/input} on disk otherwise.
	 *
	 * @param input recognizer input text
	 */
	protected void writeInputFile(String input) {
		if (isInMemoryActive()) {
			inMemory().setInputText(input);
			return;
		}
		mkdir(tmpdir);
		writeFile(tmpdir, "input", input);
	}

	public void writeRecognizerAndCompile(String parserName, String lexerName,
										  String parserStartRuleName, boolean debug, boolean profile)
	{
		if (isInMemoryActive()) {
			if (parserName == null) {
				inMemory().putLexerTestFile(lexerName, debug);
			}
			else {
				inMemory().putParserTestFile(parserName, lexerName, parserStartRuleName, debug, profile);
			}
			assertTrue(compile("Test.java"));
			return;
		}
		if (parserName == null) {
			writeLexerTestFile(lexerName, debug);
		}
		else {
			writeTestFile(parserName, lexerName, parserStartRuleName, debug, profile);
		}
		compile("Test.java");
	}

	protected void eraseFiles(final String filesEndingWith) {
		String[] files = new File(tmpdir).list();
		if (files != null) {
			for (String file : files) {
				if (file.endsWith(filesEndingWith)) {
					new File(tmpdir + "/" + file).delete();
				}
			}
		}
	}

	protected void eraseFiles() {
		if (tmpdir == null) {
			return;
		}
		String[] files = new File(tmpdir).list();
		if (files != null) {
			for (String file : files) {
				new File(tmpdir + "/" + file).delete();
			}
		}
	}

	protected void eraseTempDir() {
		File tmpdirF = new File(tmpdir);
		if (tmpdirF.exists()) {
			eraseFiles();
			tmpdirF.delete();
		}
	}

	public String getFirstLineOfException() {
		if (this.stderrDuringParse == null) {
			return null;
		}
		String[] lines = this.stderrDuringParse.split("\n");
		String prefix = "Exception in thread \"main\" ";
		return lines[0].substring(prefix.length());
	}

	/**
	 * Converts a map to a deterministic key-sorted string representation.
	 *
	 * @param m the map to format
	 * @return sorted string representation, or {@code null} if {@code m} is {@code null}
	 */
	public <K, V> String sortMapToString(Map<K, V> m) {
		return m == null ? null : new TreeMap<K, V>(m).toString();
	}

	public List<String> realElements(List<String> elements) {
		return elements.subList(Token.MIN_USER_TOKEN_TYPE, elements.size());
	}

	public void assertNotNullOrEmpty(String message, String text) {
		assertNotNull(message, text);
		assertFalse(message, text.isEmpty());
	}

	public void assertNotNullOrEmpty(String text) {
		assertNotNull(text);
		assertFalse(text.isEmpty());
	}

	public static class IntTokenStream implements TokenStream {
		IntegerList types;
		int p = 0;

		public IntTokenStream(IntegerList types) { this.types = types; }

		@Override public void consume() { p++; }
		@Override public int LA(int i) { return LT(i).getType(); }
		@Override public int mark() { return index(); }
		@Override public int index() { return p; }
		@Override public void release(int marker) { seek(marker); }
		@Override public void seek(int index) { p = index; }
		@Override public int size() { return types.size(); }
		@Override public String getSourceName() { return UNKNOWN_SOURCE_NAME; }

		@Override
		public Token LT(int i) {
			int rawIndex = p + i - 1;
			CommonToken t = new CommonToken(rawIndex >= types.size() ? Token.EOF : types.get(rawIndex));
			t.setTokenIndex(rawIndex);
			return t;
		}

		@Override public Token get(int i) { return new CommonToken(types.get(i)); }
		@Override public TokenSource getTokenSource() { return null; }
		@NotNull @Override public String getText() { throw new UnsupportedOperationException("can't give strings"); }
		@NotNull @Override public String getText(Interval interval) { throw new UnsupportedOperationException("can't give strings"); }
		@NotNull @Override public String getText(RuleContext ctx) { throw new UnsupportedOperationException("can't give strings"); }
		@NotNull @Override public String getText(Object start, Object stop) { throw new UnsupportedOperationException("can't give strings"); }
	}

	/** Sort a list. */
	public <T extends Comparable<? super T>> List<T> sort(List<T> data) {
		List<T> dup = new ArrayList<T>(data);
		Collections.sort(dup);
		return dup;
	}

	/** Return map sorted by key. */
	public <K extends Comparable<? super K>, V> LinkedHashMap<K, V> sort(Map<K, V> data) {
		LinkedHashMap<K, V> dup = new LinkedHashMap<K, V>();
		List<K> keys = new ArrayList<K>(data.keySet());
		Collections.sort(keys);
		for (K k : keys) {
			dup.put(k, data.get(k));
		}
		return dup;
	}
}
