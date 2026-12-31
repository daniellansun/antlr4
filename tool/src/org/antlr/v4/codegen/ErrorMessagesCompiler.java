/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.tool.ErrorSiteEnumerator;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ToolFileSystem;

import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Compiler, validator, and generator for declarative {@code .messages} error
 * catalogs ({@code NG8}).
 *
 * <p>Routes all file reads and writes through {@link Tool#getFileSystem()} when
 * installed, enforces hard DoS bounds ({@value #MAX_MESSAGES_FILE_BYTES} bytes,
 * {@value #MAX_MESSAGE_ENTRIES} entries, {@value #MAX_WITNESS_TOKENS} witness
 * tokens), validates symbolic keys, placeholders, coverage, and witnesses, and
 * emits reflection-free pure Java 8 {@code <Grammar>ErrorMessages.java} state
 * switches with chunked ASCII-safe literal emission that prevents Java code or
 * JLS &sect;3.3 {@code &#92;uXXXX} injection.</p>
 *
 * @since 4.13.2.25
 */
public final class ErrorMessagesCompiler {

	/** Maximum allowed {@code .messages} source file size (4 MiB). */
	public static final int MAX_MESSAGES_FILE_BYTES = 4 * 1024 * 1024;
	/** Maximum allowed entries in a single {@code .messages} catalog. */
	public static final int MAX_MESSAGE_ENTRIES = 16_384;
	/** Maximum tokens allowed in a {@code # witness:} line. */
	public static final int MAX_WITNESS_TOKENS = 256;

	private static final int MAX_LITERAL_CHUNK_CHARS = 4096;
	private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

	private ErrorMessagesCompiler() {
	}

	/**
	 * Executes {@code -gen-error-messages} and {@code -check-error-messages}
	 * commands on parser grammar {@code g}.
	 *
	 * @param g processed parser or combined grammar
	 */
	public static void processAnalysisCommands(Grammar g) {
		if (g == null || g.isLexer() || g.atn == null) {
			return;
		}
		Tool tool = g.tool;
		if (tool.gen_error_messages != null) {
			generateTemplate(g, tool.gen_error_messages);
		}
		if (tool.check_error_messages != null) {
			checkMessagesFile(g, tool.check_error_messages);
		}
	}

	/**
	 * Executes {@code -compile-error-messages} during code generation, emitting
	 * {@code <Grammar>ErrorMessages.java} via {@link Tool#getOutputFileWriter}
	 * for Java targets.
	 *
	 * @param g processed parser or combined grammar
	 */
	public static void compileMessagesIfRequested(Grammar g) {
		if (g == null || g.isLexer() || g.atn == null) {
			return;
		}
		Tool tool = g.tool;
		if (tool.compile_error_messages == null) {
			return;
		}
		Target target = new CodeGenerator(g).getTarget();
		if (target != null && !"Java".equals(target.getLanguage())) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"-compile-error-messages is only supported for the Java target (got '" + target.getLanguage() + "')");
			return;
		}
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		List<ErrorMessagesParser.ParsedEntry> entries =
			ErrorMessagesParser.parseAndValidate(g, tool.compile_error_messages, sites, false);
		if (entries == null) {
			return;
		}
		String fileName = g.name + "ErrorMessages.java";
		if (!isSafeOutputFileName(fileName)) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "Invalid error messages output filename: " + fileName);
			return;
		}
		String source = emitJavaCatalog(g, entries);
		try (Writer w = tool.getOutputFileWriter(g, fileName)) {
			w.write(source);
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, fileName);
		}
	}

	private static void generateTemplate(Grammar g, String targetPath) {
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		String content = ErrorSiteEnumerator.formatTemplate(g, sites);
		try {
			writeText(g.tool, targetPath, content);
			g.tool.errMgr.info("Generated " + sites.size() + " error message templates to " + targetPath);
		}
		catch (IOException ioe) {
			g.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, targetPath);
		}
	}

	private static void checkMessagesFile(Grammar g, String path) {
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		List<ErrorMessagesParser.ParsedEntry> entries = ErrorMessagesParser.parseAndValidate(g, path, sites, true);
		if (entries == null) {
			return;
		}
		Set<Integer> coveredStates = new HashSet<Integer>();
		for (ErrorMessagesParser.ParsedEntry e : entries) {
			for (Integer st : e.matchedStates) {
				coveredStates.add(st);
			}
		}
		int total = sites.size();
		int covered = 0;
		for (ErrorSiteEnumerator.ErrorSite s : sites) {
			if (coveredStates.contains(Integer.valueOf(s.stateNumber))) {
				covered++;
			}
		}
		g.tool.errMgr.info("Error message catalog coverage for " + g.name + ": " + covered + "/" + total + " sites");
		if (g.tool.require_full_coverage && covered < total) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Incomplete error message coverage for " + g.name + ": " + covered + "/" + total
					+ " reachable sites covered (-require-full-coverage)");
		}
	}

	private static String emitJavaCatalog(Grammar g, List<ErrorMessagesParser.ParsedEntry> entries) {
		String className = g.name + "ErrorMessages";
		StringBuilder sb = new StringBuilder(Math.max(1024, entries.size() * 256));
		sb.append("// Generated from ").append(g.fileName != null ? new File(g.fileName).getName() : g.name)
			.append(" by ANTLR ").append(Tool.VERSION).append("\n");
		if (g.tool.genPackage != null && !g.tool.genPackage.isEmpty()) {
			sb.append("package ").append(g.tool.genPackage).append(";\n\n");
		}
		sb.append("import org.antlr.v4.runtime.ErrorMessageCatalog;\n");
		sb.append("import org.antlr.v4.runtime.ErrorMessageContext;\n");
		sb.append("import org.antlr.v4.runtime.misc.IntervalSet;\n");
		sb.append("import org.antlr.v4.runtime.misc.NotNull;\n");
		sb.append("import org.antlr.v4.runtime.misc.Nullable;\n\n");
		sb.append("public final class ").append(className).append(" implements ErrorMessageCatalog {\n");
		sb.append("\tpublic static final ").append(className).append(" INSTANCE = new ").append(className).append("();\n\n");
		sb.append("\tprivate ").append(className).append("() {\n\t}\n\n");
		sb.append("\t@Override\n\t@Nullable\n\tpublic String format(@NotNull ErrorMessageContext ctx) {\n");
		sb.append("\t\tswitch (ctx.getStateNumber()) {\n");

		Map<Integer, List<ErrorMessagesParser.ParsedEntry>> byState =
			new TreeMap<Integer, List<ErrorMessagesParser.ParsedEntry>>();
		for (ErrorMessagesParser.ParsedEntry e : entries) {
			for (Integer st : e.matchedStates) {
				List<ErrorMessagesParser.ParsedEntry> list = byState.get(st);
				if (list == null) {
					list = new ArrayList<ErrorMessagesParser.ParsedEntry>(2);
					byState.put(st, list);
				}
				list.add(e);
			}
		}

		for (Map.Entry<Integer, List<ErrorMessagesParser.ParsedEntry>> stateEntry : byState.entrySet()) {
			List<ErrorMessagesParser.ParsedEntry> list = stateEntry.getValue();
			Collections.sort(list, new Comparator<ErrorMessagesParser.ParsedEntry>() {
				@Override
				public int compare(ErrorMessagesParser.ParsedEntry a, ErrorMessagesParser.ParsedEntry b) {
					int cmp = Integer.compare(b.specificity(), a.specificity());
					return cmp != 0 ? cmp : Integer.compare(a.lineNum, b.lineNum);
				}
			});
			sb.append("\t\tcase ").append(stateEntry.getKey().intValue()).append(": {\n");
			for (ErrorMessagesParser.ParsedEntry e : list) {
				emitEntryCheckAndFormat(sb, e);
			}
			sb.append("\t\t\tbreak;\n\t\t}\n");
		}
		sb.append("\t\tdefault:\n\t\t\tbreak;\n\t\t}\n\t\treturn null;\n\t}\n");
		sb.append("\n\tprivate static boolean hasAnyExpected(IntervalSet expected, int... tokens) {\n");
		sb.append("\t\tif (expected == null || expected.isNil()) return false;\n");
		sb.append("\t\tfor (int t : tokens) { if (expected.contains(t)) return true; }\n");
		sb.append("\t\treturn false;\n\t}\n");
		sb.append("}\n");
		return sb.toString();
	}

	private static void emitEntryCheckAndFormat(StringBuilder sb, ErrorMessagesParser.ParsedEntry e) {
		sb.append("\t\t\tif (ctx.getSiteKind() == ErrorMessageContext.SiteKind.")
			.append(siteKindEnumName(e.siteKind));
		if (e.offendingTokenType != Token.INVALID_TYPE) {
			sb.append(" && ctx.getOffendingTokenType() == ").append(e.offendingTokenType);
		}
		if (e.callerRuleIndex >= 0) {
			sb.append(" && ctx.getCallerRuleIndex() == ").append(e.callerRuleIndex);
		}
		if (e.altNumber > 0) {
			sb.append(" && (ctx.getAltNumber() == 0 || ctx.getAltNumber() == ").append(e.altNumber).append(')');
		}
		if (e.expectedRuleFirst != null && !e.expectedRuleFirst.isNil()) {
			sb.append(" && hasAnyExpected(ctx.getExpectedTokens()");
			for (int t : e.expectedRuleFirst.toArray()) {
				sb.append(", ").append(t);
			}
			sb.append(')');
		}
		sb.append(") {\n");
		sb.append("\t\t\t\tStringBuilder sb = new StringBuilder(64);\n");
		emitTemplateChunks(sb, e.template);
		sb.append("\t\t\t\treturn sb.toString();\n\t\t\t}\n");
	}

	private static void emitTemplateChunks(StringBuilder out, String template) {
		int pos = 0;
		int len = template.length();
		while (pos < len) {
			int open = template.indexOf('{', pos);
			if (open < 0) {
				appendLiteralChunk(out, template.substring(pos));
				break;
			}
			if (open > pos) {
				appendLiteralChunk(out, template.substring(pos, open));
			}
			int close = template.indexOf('}', open + 1);
			if (close < 0) {
				appendLiteralChunk(out, template.substring(open));
				break;
			}
			String name = template.substring(open + 1, close);
			out.append("\t\t\t\tsb.append(").append(placeholderExpr(name)).append(");\n");
			pos = close + 1;
		}
	}

	private static void appendLiteralChunk(StringBuilder out, String literal) {
		int len = literal.length();
		for (int pos = 0; pos < len; pos += MAX_LITERAL_CHUNK_CHARS) {
			int end = Math.min(len, pos + MAX_LITERAL_CHUNK_CHARS);
			out.append("\t\t\t\tsb.append(\"")
				.append(escapeJavaLiteralSafe(literal.substring(pos, end)))
				.append("\");\n");
		}
	}

	/**
	 * Escapes {@code raw} for safe embedding inside a Java double-quoted string
	 * literal, neutralizing ASCII control characters with 3-digit octal escapes
	 * (immune to JLS &sect;3.3 preprocessing) and escaping all non-ASCII
	 * characters ({@code >= 0x80}, including C1 controls and Unicode BiDi
	 * overrides) as lowercase {@code &#92;uXXXX} escapes.
	 *
	 * @param raw raw literal text to escape
	 * @return ASCII-safe Java string-literal body (without enclosing quotes)
	 */
	public static String escapeJavaLiteralSafe(String raw) {
		StringBuilder sb = new StringBuilder(raw.length() + 8);
		for (int i = 0, n = raw.length(); i < n; i++) {
			char c = raw.charAt(i);
			switch (c) {
			case '\\':
				sb.append("\\\\");
				break;
			case '"':
				sb.append("\\\"");
				break;
			case '\n':
				sb.append("\\n");
				break;
			case '\r':
				sb.append("\\r");
				break;
			case '\t':
				sb.append("\\t");
				break;
			case '\b':
				sb.append("\\b");
				break;
			case '\f':
				sb.append("\\f");
				break;
			default:
				if (c < 0x20 || c == 0x7F) {
					sb.append('\\')
						.append((char) ('0' + ((c >>> 6) & 0x7)))
						.append((char) ('0' + ((c >>> 3) & 0x7)))
						.append((char) ('0' + (c & 0x7)));
				}
				else if (c >= 0x80) {
					sb.append("\\u")
						.append(HEX_DIGITS[(c >>> 12) & 0xF])
						.append(HEX_DIGITS[(c >>> 8) & 0xF])
						.append(HEX_DIGITS[(c >>> 4) & 0xF])
						.append(HEX_DIGITS[c & 0xF]);
				}
				else {
					sb.append(c);
				}
				break;
			}
		}
		return sb.toString();
	}

	private static String placeholderExpr(String name) {
		if ("found".equals(name)) {
			return "ctx.formatFound()";
		}
		if ("foundType".equals(name)) {
			return "ctx.formatFoundType()";
		}
		if ("expected".equals(name)) {
			return "ctx.formatExpected()";
		}
		if ("expectedCondensed".equals(name)) {
			return "ctx.formatExpectedCondensed()";
		}
		if ("rule".equals(name)) {
			return "ctx.formatRule()";
		}
		if ("caller".equals(name)) {
			return "ctx.formatCaller()";
		}
		if ("prev".equals(name)) {
			return "ctx.formatPrev()";
		}
		if ("line".equals(name)) {
			return "ctx.getLine()";
		}
		if ("col".equals(name)) {
			return "ctx.getCharPositionInLine()";
		}
		return "\"\"";
	}

	private static String siteKindEnumName(String siteKind) {
		if ("missing_sep".equals(siteKind)) {
			return "MISSING_SEP";
		}
		if ("no_viable_alt".equals(siteKind)) {
			return "NO_VIABLE_ALT";
		}
		if ("unwanted".equals(siteKind)) {
			return "UNWANTED";
		}
		if ("predicate".equals(siteKind)) {
			return "PREDICATE";
		}
		return "MATCH";
	}

	static boolean isSafeOutputFileName(String fileName) {
		return fileName != null && !fileName.isEmpty()
			&& !fileName.contains("..") && !fileName.contains("/") && !fileName.contains("\\");
	}

	private static void writeText(Tool tool, String path, String content) throws IOException {
		ToolFileSystem fs = tool.getFileSystem();
		if (fs != null) {
			String parent = fs.parent(path);
			if (parent != null && !parent.isEmpty()) {
				fs.createDirectories(parent);
			}
			try (Writer w = fs.openWriter(path, "UTF-8")) {
				w.write(content);
			}
			return;
		}
		File f = new File(path);
		File parent = f.getParentFile();
		if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
			throw new IOException("Cannot create parent directory: " + parent);
		}
		try (Writer w = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8)) {
			w.write(content);
		}
	}

	static final long MAX_TOTAL_WITNESS_REPLAY_STEPS = 2_000_000L;

	static boolean verifyEntryWitness(Grammar g,
									  ATN isolated,
									  String path,
									  int lineNum,
									  ErrorMessagesParser.ParsedEntry entry,
									  long[] cumulativeBudget)
	{
		int[] toks = parseWitnessTokens(g, entry.witnessLine);
		if (toks == null) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": witness contains unknown token or exceeds "
					+ MAX_WITNESS_TOKENS + " tokens: " + entry.witnessLine);
			return false;
		}
		int startRule = entry.startRuleIndex >= 0
			? entry.startRuleIndex
			: (g.atn.ruleToStartState.length > 0 ? 0 : -1);
		ErrorSiteEnumerator.ReplayOutcome out = ErrorSiteEnumerator.replayWitness(
			g, isolated, startRule, toks, -1, cumulativeBudget);
		if (!out.hitSite || !entry.matchedStates.contains(Integer.valueOf(out.offendingState))) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": stale witness did not trigger a matching error site (hit state "
					+ out.offendingState + "): " + entry.witnessLine);
			return false;
		}
		return true;
	}

	private static int[] parseWitnessTokens(Grammar g, String witnessLine) {
		if (witnessLine == null || witnessLine.isEmpty()) {
			return new int[0];
		}
		List<String> parts = tokenizeWitness(witnessLine);
		if (parts.size() > MAX_WITNESS_TOKENS) {
			return null;
		}
		int[] out = new int[parts.size()];
		int count = 0;
		for (String p : parts) {
			if ("[predicated]".equals(p)) {
				continue;
			}
			int t = ErrorMessagesParser.resolveTokenSpec(g, p);
			if (t == Token.INVALID_TYPE) {
				return null;
			}
			if (t != Token.EOF) {
				out[count++] = t;
			}
		}
		return Arrays.copyOf(out, count);
	}

	private static List<String> tokenizeWitness(String s) {
		List<String> out = new ArrayList<String>();
		int i = 0;
		int n = s.length();
		while (i < n) {
			while (i < n && Character.isWhitespace(s.charAt(i))) {
				i++;
			}
			if (i >= n) {
				break;
			}
			if (s.charAt(i) == '\'') {
				int start = i++;
				while (i < n) {
					char c = s.charAt(i++);
					if (c == '\\' && i < n) {
						i++;
					}
					else if (c == '\'') {
						break;
					}
				}
				out.add(s.substring(start, i));
			}
			else {
				int start = i;
				while (i < n && !Character.isWhitespace(s.charAt(i))) {
					i++;
				}
				out.add(s.substring(start, i));
			}
		}
		return out;
	}
}
