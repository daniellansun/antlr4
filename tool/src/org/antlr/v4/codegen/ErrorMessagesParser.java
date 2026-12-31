/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorSiteEnumerator;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.AltAST;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private parser and validator for declarative {@code .messages}
 * error catalogs ({@code NG8}), also providing shared bounded VFS/host text
 * reading for declarative tool specs.
 *
 * @since 4.13.2.25
 */
final class ErrorMessagesParser {

	private static final Set<String> ALLOWED_PLACEHOLDERS = new HashSet<String>(Arrays.asList(
		"found", "foundType", "expected", "expectedCondensed", "rule", "caller", "prev", "line", "col"
	));

	private ErrorMessagesParser() {
	}

	static final class ParsedEntry {
		final int lineNum;
		final int ruleIndex;
		final String altLabel;
		final int altNumber;
		final int callerRuleIndex;
		final String siteKind;
		final int expectedTokenType;
		final IntervalSet expectedRuleFirst;
		final int occurrence;
		final int offendingTokenType;
		final String witnessLine;
		final String template;
		final List<Integer> matchedStates = new ArrayList<Integer>();
		int startRuleIndex = -1;

		ParsedEntry(int lineNum,
					int ruleIndex,
					String altLabel,
					int altNumber,
					int callerRuleIndex,
					String siteKind,
					int expectedTokenType,
					IntervalSet expectedRuleFirst,
					int occurrence,
					int offendingTokenType,
					String witnessLine,
					String template)
		{
			this.lineNum = lineNum;
			this.ruleIndex = ruleIndex;
			this.altLabel = altLabel;
			this.altNumber = altNumber;
			this.callerRuleIndex = callerRuleIndex;
			this.siteKind = siteKind;
			this.expectedTokenType = expectedTokenType;
			this.expectedRuleFirst = expectedRuleFirst;
			this.occurrence = occurrence;
			this.offendingTokenType = offendingTokenType;
			this.witnessLine = witnessLine;
			this.template = template;
		}

		int specificity() {
			int score = 0;
			if (offendingTokenType != Token.INVALID_TYPE) {
				score += 8;
			}
			if (callerRuleIndex >= 0) {
				score += 4;
			}
			if (altNumber > 0) {
				score += 2;
			}
			if (expectedRuleFirst != null) {
				score += 1;
			}
			return score;
		}
	}

	static List<ParsedEntry> parseAndValidate(Grammar g,
											  String path,
											  List<ErrorSiteEnumerator.ErrorSite> sites,
											  boolean verifyWitnesses)
	{
		String content;
		try {
			content = readTextBounded(g.tool, path, ErrorMessagesCompiler.MAX_MESSAGES_FILE_BYTES);
		}
		catch (IOException ioe) {
			g.tool.errMgr.toolError(ErrorType.CANNOT_OPEN_FILE, ioe, path);
			return null;
		}
		if (content == null) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Error messages file exceeds maximum size of "
					+ ErrorMessagesCompiler.MAX_MESSAGES_FILE_BYTES + " bytes: " + path);
			return null;
		}

		List<ParsedEntry> entries = new ArrayList<ParsedEntry>();
		Set<String> seenHeaders = new HashSet<String>();
		String[] lines = content.split("\r?\n");
		int i = 0;
		boolean hadError = false;
		ATN isolated = verifyWitnesses ? ErrorSiteEnumerator.deserializeIsolated(g) : null;
		long[] cumulativeReplayBudget = verifyWitnesses
			? new long[] { ErrorMessagesCompiler.MAX_TOTAL_WITNESS_REPLAY_STEPS } : null;
		LL1Analyzer ll1 = new LL1Analyzer(g.atn);

		while (i < lines.length) {
			String line = lines[i].trim();
			int lineNum = i + 1;
			i++;
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			if (entries.size() >= ErrorMessagesCompiler.MAX_MESSAGE_ENTRIES) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"Error messages catalog exceeds maximum entries ("
						+ ErrorMessagesCompiler.MAX_MESSAGE_ENTRIES + "): " + path);
				return null;
			}
			String header = line;
			String witness = null;
			String template = null;
			while (i < lines.length) {
				String next = lines[i].trim();
				if (next.isEmpty()) {
					i++;
					continue;
				}
				if (next.startsWith("# witness:")) {
					witness = next.substring("# witness:".length()).trim();
					i++;
					continue;
				}
				if (next.startsWith("#")) {
					i++;
					continue;
				}
				if (next.startsWith("\"")) {
					template = unquoteTemplate(next);
					i++;
					break;
				}
				break;
			}
			if (template == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": missing or malformed quoted message template for entry: " + header);
				hadError = true;
				continue;
			}
			if (!validatePlaceholders(g.tool, path, lineNum, template)) {
				hadError = true;
				continue;
			}
			String canonicalKey = header.replaceAll("\\s+", " ");
			if (!seenHeaders.add(canonicalKey)) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": duplicate/shadowed .messages key: " + header);
				hadError = true;
				continue;
			}
			ParsedEntry entry = parseHeader(g, ll1, path, lineNum, header, witness, template);
			if (entry == null) {
				hadError = true;
				continue;
			}
			resolveStatesForEntry(g, sites, entry);
			if (entry.matchedStates.isEmpty()) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": orphaned .messages entry matches no reachable ATN site: " + header);
				hadError = true;
				continue;
			}
			if (verifyWitnesses && entry.witnessLine != null
					&& !ErrorMessagesCompiler.verifyEntryWitness(g, isolated, path, lineNum, entry, cumulativeReplayBudget)) {
				hadError = true;
			}
			entries.add(entry);
		}
		return hadError ? null : entries;
	}

	private static ParsedEntry parseHeader(Grammar g,
										   LL1Analyzer ll1,
										   String path,
										   int lineNum,
										   String header,
										   String witness,
										   String template)
	{
		int atIdx = header.indexOf(" @ ");
		if (atIdx < 0) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": invalid .messages header (missing ' @ '): " + header);
			return null;
		}
		String left = header.substring(0, atIdx).trim();
		String right = header.substring(atIdx + 3).trim();
		int onIdx = right.lastIndexOf(" on ");
		if (onIdx < 0) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": invalid .messages header (missing ' on '): " + header);
			return null;
		}
		String sitePart = right.substring(0, onIdx).trim();
		String offSpec = right.substring(onIdx + 4).trim();

		// Parse left: <rule>[#<altLabel>] [in <callerRule>]
		String ruleSpec = left;
		String callerRuleName = null;
		int inIdx = left.indexOf(" in ");
		if (inIdx >= 0) {
			ruleSpec = left.substring(0, inIdx).trim();
			callerRuleName = left.substring(inIdx + 4).trim();
		}
		String ruleName = ruleSpec;
		String altLabel = null;
		int hashIdx = ruleSpec.indexOf('#');
		if (hashIdx >= 0) {
			ruleName = ruleSpec.substring(0, hashIdx).trim();
			altLabel = ruleSpec.substring(hashIdx + 1).trim();
		}
		Rule rule = g.getRule(ruleName);
		if (rule == null) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": unknown parser rule '" + ruleName + "'");
			return null;
		}
		int callerIdx = -1;
		if (callerRuleName != null) {
			Rule caller = g.getRule(callerRuleName);
			if (caller == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": unknown caller rule '" + callerRuleName + "'");
				return null;
			}
			callerIdx = caller.index;
		}

		// Parse sitePart: <kind>[(<arg>)][#<occ>]
		int occ = 0;
		int occHash = sitePart.lastIndexOf('#');
		if (occHash > sitePart.lastIndexOf(')')) {
			String occStr = sitePart.substring(occHash + 1).trim();
			sitePart = sitePart.substring(0, occHash).trim();
			try {
				occ = Integer.parseInt(occStr);
				if (occ < 1) {
					throw new NumberFormatException();
				}
			}
			catch (NumberFormatException nfe) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": invalid occurrence selector '#" + occStr + "'");
				return null;
			}
		}

		String siteKind = sitePart;
		String siteArg = null;
		int lp = sitePart.indexOf('(');
		if (lp >= 0) {
			if (!sitePart.endsWith(")")) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": malformed site selector: " + sitePart);
				return null;
			}
			siteKind = sitePart.substring(0, lp).trim();
			siteArg = sitePart.substring(lp + 1, sitePart.length() - 1).trim();
		}
		if (!isValidSiteKind(siteKind)) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": unknown site selector '" + siteKind + "'");
			return null;
		}
		if ("no_viable_alt".equals(siteKind) && altLabel != null) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + lineNum + ": #altLabel '" + altLabel + "' is forbidden on no_viable_alt sites");
			return null;
		}
		int altNum = 0;
		if (altLabel != null) {
			altNum = resolveAltNumber(rule, altLabel);
			if (altNum <= 0) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": unknown alternative label '#" + altLabel + "' in rule '" + ruleName + "'");
				return null;
			}
		}

		int expectedTok = Token.INVALID_TYPE;
		IntervalSet expectedRuleFirst = null;
		if (siteArg != null && !siteArg.isEmpty()) {
			if (siteArg.startsWith("expected=@")) {
				String expectedRuleName = siteArg.substring("expected=@".length()).trim();
				Rule expRule = g.getRule(expectedRuleName);
				if (expRule == null) {
					g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
						path + ":" + lineNum + ": unknown expected rule '@" + expectedRuleName + "'");
					return null;
				}
				ATNState rs = g.atn.ruleToStartState[expRule.index];
				expectedRuleFirst = ll1.LOOK(rs, PredictionContext.EMPTY_LOCAL);
				expectedRuleFirst.remove(Token.EPSILON);
			}
			else {
				expectedTok = resolveTokenSpec(g, siteArg);
				if (expectedTok == Token.INVALID_TYPE) {
					g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
						path + ":" + lineNum + ": unknown token in site selector: " + siteArg);
					return null;
				}
			}
		}

		int offTok = Token.INVALID_TYPE;
		if (!"*".equals(offSpec)) {
			offTok = resolveTokenSpec(g, offSpec);
			if (offTok == Token.INVALID_TYPE) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": unknown offending token: " + offSpec);
				return null;
			}
		}

		return new ParsedEntry(
			lineNum, rule.index, altLabel, altNum,
			callerIdx, siteKind, expectedTok,
			expectedRuleFirst, occ, offTok, witness, template);
	}

	private static void resolveStatesForEntry(Grammar g,
											  List<ErrorSiteEnumerator.ErrorSite> sites,
											  ParsedEntry entry)
	{
		for (ErrorSiteEnumerator.ErrorSite s : sites) {
			if (s.ruleIndex != entry.ruleIndex) {
				continue;
			}
			if (!entry.siteKind.equals(s.siteKind)
					&& !("unwanted".equals(entry.siteKind) || "predicate".equals(entry.siteKind))) {
				continue;
			}
			if (entry.altLabel != null && !entry.altLabel.equals(s.altLabel)) {
				continue;
			}
			if (entry.expectedTokenType != Token.INVALID_TYPE && s.expectedTokenType != entry.expectedTokenType) {
				continue;
			}
			if (entry.occurrence > 0 && s.occurrence != entry.occurrence) {
				continue;
			}
			entry.matchedStates.add(Integer.valueOf(s.stateNumber));
			if (entry.startRuleIndex < 0) {
				entry.startRuleIndex = s.startRuleIndex;
			}
		}
		if (entry.matchedStates.isEmpty() && ("unwanted".equals(entry.siteKind) || "predicate".equals(entry.siteKind))) {
			ATN atn = g.atn;
			for (int i = 0, n = atn.states.size(); i < n; i++) {
				ATNState st = atn.states.get(i);
				if (st != null && st.ruleIndex == entry.ruleIndex) {
					entry.matchedStates.add(Integer.valueOf(st.stateNumber));
				}
			}
		}
	}

	private static boolean validatePlaceholders(Tool tool, String path, int lineNum, String template) {
		int pos = 0;
		int len = template.length();
		while (pos < len) {
			int open = template.indexOf('{', pos);
			if (open < 0) {
				break;
			}
			int close = template.indexOf('}', open + 1);
			if (close < 0) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": unclosed placeholder '{' in template");
				return false;
			}
			String name = template.substring(open + 1, close);
			if (!ALLOWED_PLACEHOLDERS.contains(name)) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + lineNum + ": unknown placeholder '{" + name + "}'");
				return false;
			}
			pos = close + 1;
		}
		return true;
	}

	private static boolean isValidSiteKind(String k) {
		return "match".equals(k) || "missing_sep".equals(k) || "no_viable_alt".equals(k)
			|| "unwanted".equals(k) || "predicate".equals(k);
	}

	private static int resolveAltNumber(Rule rule, String altLabel) {
		Map<String, List<Tuple2<Integer, AltAST>>> labels = rule.getAltLabels();
		if (labels == null) {
			return 0;
		}
		List<Tuple2<Integer, AltAST>> list = labels.get(altLabel);
		return (list != null && !list.isEmpty()) ? list.get(0).getItem1().intValue() : 0;
	}

	static int resolveTokenSpec(Grammar g, String spec) {
		if ("EOF".equals(spec) || "<EOF>".equals(spec)) {
			return Token.EOF;
		}
		Vocabulary vocab = g.getVocabulary();
		int maxTok = g.atn != null ? g.atn.maxTokenType : 0;
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= maxTok; t++) {
			String lit = vocab.getLiteralName(t);
			if (spec.equals(lit)) {
				return t;
			}
			String sym = vocab.getSymbolicName(t);
			if (spec.equals(sym)) {
				return t;
			}
		}
		return Token.INVALID_TYPE;
	}

	/**
	 * Parses a double-quoted template literal, rejecting unterminated strings
	 * (including trailing escaped quotes such as {@code "abc\"}) and unescaped
	 * interior quotes.
	 */
	static String unquoteTemplate(String raw) {
		if (raw == null || raw.length() < 2 || raw.charAt(0) != '"') {
			return null;
		}
		StringBuilder sb = new StringBuilder(raw.length());
		int i = 1;
		int n = raw.length();
		while (i < n) {
			char c = raw.charAt(i++);
			if (c == '"') {
				return i == n ? sb.toString() : null;
			}
			if (c == '\\') {
				if (i >= n) {
					return null;
				}
				char next = raw.charAt(i++);
				switch (next) {
				case 'n': sb.append('\n'); break;
				case 'r': sb.append('\r'); break;
				case 't': sb.append('\t'); break;
				case '"': sb.append('"'); break;
				case '\\': sb.append('\\'); break;
				default: sb.append('\\').append(next); break;
				}
			}
			else {
				sb.append(c);
			}
		}
		return null;
	}

	/**
	 * Reads a UTF-8 text file via {@link Tool#getFileSystem()} (or host disk)
	 * up to {@code maxBytes}, returning {@code null} if the file exceeds the cap.
	 */
	static String readTextBounded(Tool tool, String path, int maxBytes) throws IOException {
		ToolFileSystem fs = tool != null ? tool.getFileSystem() : null;
		try (InputStream in = fs != null ? fs.openInputStream(path) : new FileInputStream(new File(path))) {
			ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
			byte[] buf = new byte[4096];
			int total = 0;
			int r;
			while ((r = in.read(buf)) >= 0) {
				total += r;
				if (total > maxBytes) {
					return null;
				}
				baos.write(buf, 0, r);
			}
			return new String(baos.toByteArray(), StandardCharsets.UTF_8);
		}
	}
}
