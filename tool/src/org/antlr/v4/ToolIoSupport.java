/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Package-private collaborator hosting {@link ToolFileSystem} I/O wiring and
 * cold CLI helpers extracted from {@link Tool}.
 *
 * <p>Because {@link Tool} invokes these methods only behind
 * {@code if (fileSystem != null)} guards or cold flags ({@code -D},
 * {@code -atn}, zero-arg {@code help()}), this class is never loaded during
 * default host-disk Cold Tool execution (including composite grammars).</p>
 */
final class ToolIoSupport {

	private static final int READ_CHUNK_CHARS = 8192;
	private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

	private ToolIoSupport() {
	}

	/** Validates {@code -o} against {@code fs}, matching {@link Tool#handleArgs()}. */
	static void validateOutputDirectory(Tool tool, ToolFileSystem fs) {
		if (tool.outputDirectory != null) {
			tool.outputDirectory = Tool.stripTrailingSeparator(tool.outputDirectory);
			tool.haveOutputDir = true;
			if (fs.exists(tool.outputDirectory) && !fs.isDirectory(tool.outputDirectory)) {
				tool.errMgr.toolError(ErrorType.OUTPUT_DIR_IS_FILE, tool.outputDirectory);
				tool.outputDirectory = ".";
			}
		}
		else {
			tool.outputDirectory = ".";
		}
	}

	/** Validates {@code -lib} against {@code fs}, matching {@link Tool#handleArgs()}. */
	static void validateLibDirectory(Tool tool, ToolFileSystem fs) {
		if (tool.libDirectory != null) {
			tool.libDirectory = Tool.stripTrailingSeparator(tool.libDirectory);
			if (!fs.exists(tool.libDirectory)) {
				tool.errMgr.toolError(ErrorType.DIR_NOT_FOUND, tool.libDirectory);
				tool.libDirectory = ".";
			}
		}
		else {
			tool.libDirectory = ".";
		}
	}

	/** Parses {@code fileName} by reading from {@code fs}. */
	static GrammarRootAST parseGrammar(Tool tool, ToolFileSystem fs, String fileName) {
		try {
			String resolved = fileName;
			if (!fs.isAbsolute(resolved) && tool.inputDirectory != null) {
				resolved = fs.resolve(tool.inputDirectory.getPath(), resolved);
			}
			String absPath = fs.toAbsolutePath(resolved);
			ANTLRStringStream in = readStringStream(fs, absPath, tool.grammarEncoding);
			return tool.parse(fileName, in);
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_OPEN_FILE, ioe, fileName);
		}
		return null;
	}

	/** Loads an imported delegate grammar from {@code fs}. */
	static Grammar loadImportedGrammar(Tool tool, ToolFileSystem fs,
									   Grammar g, GrammarAST nameNode) throws IOException {
		String name = nameNode.getText();
		Grammar imported = tool.importedGrammars.get(name);
		if (imported != null) {
			return imported;
		}
		if (g.tool.log) {
			g.tool.log("grammar", "load " + name + " from " + g.fileName);
		}
		String resolvedPath = resolveImportedGrammarPath(tool, fs, g, name);
		if (resolvedPath == null) {
			tool.errMgr.grammarError(
				ErrorType.CANNOT_FIND_IMPORTED_GRAMMAR, g.fileName, nameNode.getToken(), name);
			return null;
		}
		ANTLRStringStream in = readStringStream(fs, resolvedPath, tool.grammarEncoding);
		int errorsBefore = tool.errMgr.getNumErrors();
		GrammarRootAST root = tool.parse(g.fileName, in);
		if (root == null || root.hasErrors || tool.errMgr.getNumErrors() > errorsBefore) {
			return null;
		}
		imported = tool.createGrammar(root);
		imported.fileName = resolvedPath;
		tool.importedGrammars.put(root.getGrammarName(), imported);
		return imported;
	}

	/** Opens an output {@link Writer} against {@code fs}, validating charset before directory creation. */
	static Writer getOutputFileWriter(Tool tool, ToolFileSystem fs, Grammar g, String fileName)
			throws IOException {
		if (tool.outputDirectory == null) {
			return new StringWriter();
		}
		resolveCharset(tool.grammarEncoding);
		String outputDir;
		if (tool.getClass() == Tool.class) {
			outputDir = computeOutputDirectoryPath(tool, fs, g.fileName);
		}
		else {
			File dirFile = tool.getOutputDirectory(g.fileName);
			outputDir = dirFile != null ? dirFile.getPath() : ".";
		}
		String absOutputDir = fs.toAbsolutePath(outputDir);
		if (!fs.exists(absOutputDir)) {
			fs.createDirectories(absOutputDir);
		}
		String targetPath = fs.resolve(absOutputDir, fileName);
		return fs.openWriter(targetPath, tool.grammarEncoding);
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

	/** Probes for an imported grammar file in {@code fs}. */
	static File getImportedGrammarFile(Tool tool, ToolFileSystem fs, Grammar g, String fileName) {
		String found = probeImportedGrammarPath(tool, fs, g, fileName);
		return found != null ? new File(found) : null;
	}

	/** Computes the virtual output directory for {@code fileNameWithPath} as a {@link File} carrier. */
	static File getOutputDirectory(Tool tool, ToolFileSystem fs, String fileNameWithPath) {
		return new File(computeOutputDirectoryPath(tool, fs, fileNameWithPath));
	}

	/** Persists {@code -Xlog} entries into {@code fs} using a locale-independent {@link SimpleDateFormat}. */
	static String saveLogFile(Tool tool, ToolFileSystem fs) throws IOException {
		String ts = new SimpleDateFormat("yyyy-MM-dd-HH.mm.ss", Locale.ROOT).format(new Date());
		String logName = "antlr-" + ts + ".log";
		String path = fs.resolve(".", logName);
		try (Writer w = fs.openWriter(path, null)) {
			w.write(tool.logMgr.toString());
		}
		return logName;
	}

	/** Handles {@code -Doption=value} command-line options (extracted cold CLI path). */
	static void handleOptionSetArg(Tool tool, String arg) {
		int eq = arg.indexOf('=');
		if (eq > 0 && arg.length() > 3) {
			String option = arg.substring("-D".length(), eq);
			String value = arg.substring(eq + 1);
			if (value.isEmpty()) {
				tool.errMgr.toolError(ErrorType.BAD_OPTION_SET_SYNTAX, arg);
				return;
			}
			if (Grammar.parserOptions.contains(option) || Grammar.lexerOptions.contains(option)) {
				if (tool.grammarOptions == null) {
					tool.grammarOptions = new HashMap<String, String>();
				}
				tool.grammarOptions.put(option, value);
			}
			else {
				tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION, null, null, option);
			}
		}
		else {
			tool.errMgr.toolError(ErrorType.BAD_OPTION_SET_SYNTAX, arg);
		}
	}

	/** Generates Graphviz {@code .dot} ATN graphs (extracted {@code -atn} cold path). */
	static void generateATNs(Tool tool, Grammar g) {
		DOTGenerator dotGenerator = new DOTGenerator(g);
		List<Grammar> grammars = new ArrayList<Grammar>();
		grammars.add(g);
		List<Grammar> imported = g.getAllImportedGrammars();
		if (imported != null) {
			grammars.addAll(imported);
		}
		for (Grammar ig : grammars) {
			for (Rule r : ig.rules.values()) {
				try {
					String dot = dotGenerator.getDOT(g.atn.ruleToStartState[r.index], g.isLexer());
					if (dot != null) {
						tool.writeDOTFile(g, r, dot);
					}
				}
				catch (IOException ioe) {
					tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe);
				}
			}
		}
	}

	/** Prints CLI usage help (extracted zero-arg cold path). */
	static void printHelp(Tool tool) {
		tool.info("ANTLR Parser Generator  Version " + Tool.VERSION);
		for (Tool.Option o : Tool.optionDefs) {
			String name = o.name + (o.argType != Tool.OptionArgType.NONE ? " ___" : "");
			String s = String.format(" %-19s %s", name, o.description);
			tool.info(s);
		}
	}

	private static String resolveImportedGrammarPath(Tool tool, ToolFileSystem fs, Grammar g, String name) {
		if (tool.getClass() == Tool.class) {
			for (String extension : Tool.ALL_GRAMMAR_EXTENSIONS) {
				String candidate = probeImportedGrammarPath(tool, fs, g, name + extension);
				if (candidate != null) {
					return fs.toAbsolutePath(candidate);
				}
			}
			return null;
		}
		for (String extension : Tool.ALL_GRAMMAR_EXTENSIONS) {
			File importedFile = tool.getImportedGrammarFile(g, name + extension);
			if (importedFile != null) {
				return fs.toAbsolutePath(importedFile.getPath());
			}
		}
		return null;
	}

	private static String probeImportedGrammarPath(Tool tool, ToolFileSystem fs, Grammar g, String fileName) {
		String inputBase = tool.inputDirectory != null ? tool.inputDirectory.getPath() : ".";
		String candidate = fs.resolve(inputBase, fileName);
		if (fs.exists(candidate)) {
			return candidate;
		}
		String parentDir = g.fileName != null ? fs.parent(g.fileName) : null;
		candidate = fs.resolve(parentDir != null ? parentDir : ".", fileName);
		if (fs.exists(candidate)) {
			return candidate;
		}
		candidate = fs.resolve(tool.libDirectory, fileName);
		if (fs.exists(candidate)) {
			return candidate;
		}
		return null;
	}

	private static String computeOutputDirectoryPath(Tool tool, ToolFileSystem fs, String fileNameWithPath) {
		String fileDirectory = ".";
		if (fileNameWithPath != null) {
			String parent = fs.parent(fileNameWithPath);
			if (parent != null) {
				fileDirectory = parent;
			}
		}
		if (tool.haveOutputDir) {
			if (tool.exact_output_dir
				|| fs.isAbsolute(fileDirectory)
				|| fileDirectory.startsWith("~")) {
				return tool.outputDirectory;
			}
			return fs.resolve(tool.outputDirectory, fileDirectory);
		}
		return fileDirectory;
	}

	private static ANTLRStringStream readStringStream(ToolFileSystem fs, String absPath, @Nullable String encoding)
			throws IOException {
		char[] chars = new char[READ_CHUNK_CHARS];
		int len = 0;
		try (InputStream is = fs.openInputStream(absPath);
			 InputStreamReader reader = (encoding != null)
				? new InputStreamReader(is, encoding)
				: new InputStreamReader(is)) {
			int n;
			while ((n = reader.read(chars, len, chars.length - len)) != -1) {
				len += n;
				if (len == chars.length) {
					int nextCap = chars.length >= (MAX_ARRAY_SIZE >> 1) ? MAX_ARRAY_SIZE : (chars.length << 1);
					chars = Arrays.copyOf(chars, nextCap);
				}
			}
		}
		if (chars.length != len) {
			chars = Arrays.copyOf(chars, len);
		}
		ANTLRStringStream stream = new ANTLRStringStream(chars, len);
		stream.name = absPath;
		return stream;
	}
}
