/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.DefaultToolListener;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.NioToolFileSystem;
import org.antlr.v4.tool.OverlayToolFileSystem;
import org.antlr.v4.tool.ToolFileSystem;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private zero-disk execution session extracted from {@link BaseTest}
 * to keep {@link BaseTest} well below the 1,000-LOC ceiling while preserving
 * all {@code public}/{@code protected} {@link BaseTest} hooks verbatim.
 */
final class BaseTestInMemorySupport {

	private final MemoryToolFileSystem upper = MemoryToolFileSystem.create();
	private final Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
	private String inputText;

	void setInputText(String inputText) {
		this.inputText = inputText;
	}

	boolean hasCompiledClass(String name) {
		return classes.containsKey(name);
	}

	Class<?> loadClass(String name) throws ClassNotFoundException {
		return InMemoryJavaCompilerSupport
			.newClassLoader(classes, ClassLoader.getSystemClassLoader())
			.loadClass(name);
	}

	void putGrammarText(String grammarFileName, String grammarStr) {
		try {
			upper.putText("/" + grammarFileName, grammarStr);
		}
		catch (IOException ex) {
			throw new RuntimeException(ex);
		}
	}

	ErrorQueue runAntlr(String tmpdir, String grammarFileName, boolean defaultListener, String... extraOptions) {
		List<String> options = new ArrayList<String>(extraOptions.length + 7);
		boolean hasOut = false;
		boolean hasLib = false;
		boolean hasEncoding = false;
		for (int i = 0; i < extraOptions.length; i++) {
			String opt = extraOptions[i];
			if (("-o".equals(opt) || "-lib".equals(opt)) && i + 1 < extraOptions.length) {
				if ("-o".equals(opt)) {
					hasOut = true;
				}
				else {
					hasLib = true;
				}
				options.add(opt);
				options.add(mapToVirtualDir(tmpdir, extraOptions[++i]));
			}
			else {
				if ("-encoding".equals(opt)) {
					hasEncoding = true;
				}
				options.add(opt);
			}
		}
		if (!hasOut) {
			Collections.addAll(options, "-o", "/");
		}
		if (!hasLib) {
			Collections.addAll(options, "-lib", "/");
		}
		if (!hasEncoding) {
			Collections.addAll(options, "-encoding", "UTF-8");
		}
		options.add("/" + grammarFileName);
		Tool antlr = new Tool(options.toArray(new String[options.size()]), createOverlayForTempDir(tmpdir));
		ErrorQueue equeue = new ErrorQueue(antlr);
		antlr.addListener(equeue);
		if (defaultListener) {
			antlr.addListener(new DefaultToolListener(antlr));
		}
		antlr.processGrammarsOnCommandLine();
		return equeue;
	}

	private static String mapToVirtualDir(String tmpdir, String dirArg) {
		if (dirArg == null || dirArg.isEmpty() || tmpdir == null || tmpdir.isEmpty()) {
			return dirArg;
		}
		Path root = new File(tmpdir).toPath().toAbsolutePath().normalize();
		Path candidate = new File(dirArg).toPath().toAbsolutePath().normalize();
		if (candidate.equals(root)) {
			return "/";
		}
		if (candidate.startsWith(root)) {
			String rel = root.relativize(candidate).toString().replace('\\', '/');
			return "/" + rel;
		}
		return dirArg;
	}

	boolean compile(String tmpdir, String pathSep, List<String> rawOptions, String... fileNames) {
		try {
			List<String> paths = new ArrayList<String>(fileNames.length);
			for (String fileName : fileNames) {
				paths.add("/" + fileName);
			}
			List<String> memOptions = filterCompileOptions(tmpdir, pathSep, rawOptions);
			return InMemoryJavaCompilerSupport.compile(upper, paths, classes, memOptions, null);
		}
		catch (IOException ex) {
			throw new RuntimeException(ex);
		}
	}

	String[] collectParserSourceFiles(String grammarFileName, String parserName, String lexerName) {
		List<String> files = new ArrayList<String>();
		if (lexerName != null) {
			files.add(lexerName + ".java");
		}
		if (parserName != null) {
			files.add(parserName + ".java");
			String grammarName = grammarFileName.substring(0, grammarFileName.lastIndexOf('.'));
			addIfPresent(files, grammarName + "Listener.java");
			addIfPresent(files, grammarName + "BaseListener.java");
			addIfPresent(files, grammarName + "Visitor.java");
			addIfPresent(files, grammarName + "BaseVisitor.java");
		}
		files.add("Test.java");
		return files.toArray(new String[files.size()]);
	}

	InMemoryJavaCompilerSupport.CapturedOutput execClass(String tmpdir, String className) throws Exception {
		ClassLoader loader = InMemoryJavaCompilerSupport.newClassLoader(
			classes, ClassLoader.getSystemClassLoader());
		String sourceName = tmpdir != null ? new File(tmpdir, "input").getAbsolutePath() : "input";
		String[] args = new String[] { inputText != null ? inputText : "", sourceName };
		InMemoryJavaCompilerSupport.CapturedOutput raw =
			InMemoryJavaCompilerSupport.runMainCaptured(loader, className, args);
		return new InMemoryJavaCompilerSupport.CapturedOutput(
			normalizeStreamOutput(raw.stdout), normalizeStreamOutput(raw.stderr));
	}

	private static String normalizeStreamOutput(String text) throws IOException {
		if (text == null || text.isEmpty()) {
			return "";
		}
		StringBuilder buf = new StringBuilder(text.length() + 1);
		TestOutputReading.append(new BufferedReader(new StringReader(text)), buf);
		return buf.toString();
	}

	void putParserTestFile(String parserName, String lexerName, String parserStartRuleName,
						   boolean debug, boolean profile) {
		StringBuilder sb = new StringBuilder(1024);
		sb.append("import org.antlr.v4.runtime.*;\n")
		  .append("import org.antlr.v4.runtime.tree.*;\n")
		  .append("import org.antlr.v4.runtime.atn.*;\n")
		  .append("import java.util.Arrays;\n")
		  .append("public class Test {\n")
		  .append("    public static void main(String[] args) throws Exception {\n")
		  .append("        CharStream input = CharStreams.fromString(args[0], args.length > 1 ? args[1] : \"input\");\n")
		  .append("        ").append(lexerName).append(" lex = new ").append(lexerName).append("(input);\n")
		  .append("        CommonTokenStream tokens = new CommonTokenStream(lex);\n")
		  .append("        ").append(parserName).append(" parser = new ").append(parserName).append("(tokens);\n");
		if (debug) {
			sb.append("        parser.addErrorListener(new DiagnosticErrorListener());\n");
		}
		sb.append("        parser.setBuildParseTree(true);\n")
		  .append("        parser.getInterpreter().reportAmbiguities = true;\n");
		if (profile) {
			sb.append("        ProfilingATNSimulator profiler = new ProfilingATNSimulator(parser);\n")
			  .append("        parser.setInterpreter(profiler);\n");
		}
		sb.append("        ParserRuleContext tree = parser.").append(parserStartRuleName).append("();\n");
		if (profile) {
			sb.append("        System.out.println(Arrays.toString(profiler.getDecisionInfo()));\n");
		}
		sb.append("        ParseTreeWalker.DEFAULT.walk(new TreeShapeListener(), tree);\n")
		  .append("    }\n")
		  .append("    static class TreeShapeListener implements ParseTreeListener {\n")
		  .append("        @Override public void visitTerminal(TerminalNode node) { }\n")
		  .append("        @Override public void visitErrorNode(ErrorNode node) { }\n")
		  .append("        @Override public void exitEveryRule(ParserRuleContext ctx) { }\n")
		  .append("        @Override public void enterEveryRule(ParserRuleContext ctx) {\n")
		  .append("            for (int i = 0; i < ctx.getChildCount(); i++) {\n")
		  .append("                ParseTree parent = ctx.getChild(i).getParent();\n")
		  .append("                if (!(parent instanceof RuleNode) || ((RuleNode)parent).getRuleContext() != ctx) {\n")
		  .append("                    throw new IllegalStateException(\"Invalid parse tree shape detected.\");\n")
		  .append("                }\n")
		  .append("            }\n")
		  .append("        }\n")
		  .append("    }\n")
		  .append("}\n");
		putGrammarText("Test.java", sb.toString());
	}

	void putLexerTestFile(String lexerName, boolean showDFA) {
		StringBuilder sb = new StringBuilder(512);
		sb.append("import org.antlr.v4.runtime.*;\n")
		  .append("public class Test {\n")
		  .append("    public static void main(String[] args) throws Exception {\n")
		  .append("        CharStream input = CharStreams.fromString(args[0], args.length > 1 ? args[1] : \"input\");\n")
		  .append("        ").append(lexerName).append(" lex = new ").append(lexerName).append("(input);\n")
		  .append("        CommonTokenStream tokens = new CommonTokenStream(lex);\n")
		  .append("        tokens.fill();\n")
		  .append("        for (Object t : tokens.getTokens()) System.out.println(t);\n");
		if (showDFA) {
			sb.append("        System.out.print(lex.getInterpreter().getDFA(Lexer.DEFAULT_MODE).toLexerString());\n");
		}
		sb.append("    }\n")
		  .append("}\n");
		putGrammarText("Test.java", sb.toString());
	}

	private void addIfPresent(List<String> files, String fileName) {
		if (upper.exists("/" + fileName)) {
			files.add(fileName);
		}
	}

	private ToolFileSystem createOverlayForTempDir(String tmpdir) {
		File dir = new File(tmpdir);
		if (dir.isDirectory()) {
			try {
				return new OverlayToolFileSystem(upper, NioToolFileSystem.chrootedReadOnly(dir.toPath()));
			}
			catch (IOException ex) {
				throw new RuntimeException(ex);
			}
		}
		return upper;
	}

	private static List<String> filterCompileOptions(String tmpdir, String pathSep, List<String> rawOptions) {
		List<String> memOptions = new ArrayList<String>(rawOptions.size());
		String tmpPrefix = tmpdir + pathSep;
		for (int i = 0; i < rawOptions.size(); i++) {
			String opt = rawOptions.get(i);
			if ("-d".equals(opt) && i + 1 < rawOptions.size()) {
				i++;
				continue;
			}
			if (("-cp".equals(opt) || "-classpath".equals(opt) || "--class-path".equals(opt))
				&& i + 1 < rawOptions.size()) {
				String cp = rawOptions.get(++i);
				if (cp.startsWith(tmpPrefix)) {
					cp = cp.substring(tmpPrefix.length());
				}
				memOptions.add(opt);
				memOptions.add(cp);
				continue;
			}
			memOptions.add(opt);
		}
		return memOptions;
	}
}
