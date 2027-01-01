/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Output-model base node carrying shared metadata for generated lexer and
 * parser files.
 */
public abstract class Recognizer extends OutputModelObject {
	/**
	 * Generated recognizer class name.
	 */
	public String name;
	/**
	 * Grammar name.
	 */
	public String grammarName;
	/**
	 * Grammar file name without directories.
	 */
	public String grammarFileName;
	/**
	 * Normalized {@code accessLevel} for the generated recognizer.
	 */
	public String accessLevel;
	/**
	 * Token name to token type for types greater than zero.
	 */
	public Map<String,Integer> tokens;

	/**
	 * Legacy combined token-name list kept for older code-generation targets.
	 *
	 * @deprecated This field is provided only for compatibility with code
	 * generation targets which have not yet been updated to use
	 * {@link #literalNames} and {@link #symbolicNames}.
	 */
	@Deprecated
	public List<String> tokenNames;

	/**
	 * Target string literals for token literal names.
	 */
	public List<String> literalNames;
	/**
	 * Target string literals for token symbolic names.
	 */
	public List<String> symbolicNames;
	/**
	 * Rule names declared by the grammar.
	 */
	public Set<String> ruleNames;
	/**
	 * Packed rule-name table, or {@code null} when compact metadata tables are off.
	 */
	public String packedRuleNames;
	/**
	 * Packed literal-name table, or {@code null} when compact metadata tables are off.
	 */
	public String packedLiteralNames;
	/**
	 * Packed symbolic-name table, or {@code null} when compact metadata tables are off.
	 */
	public String packedSymbolicNames;
	/**
	 * {@code true} when the target emits packed name tables.
	 */
	public boolean compactMetadataTables;
	/**
	 * {@code true} when the target emits compact context classes.
	 */
	public boolean compactContextClasses;
	/**
	 * {@code true} when the target emits compact alternative blocks.
	 */
	public boolean compactAltBlocks;
	/**
	 * {@code true} when the target fuses {@code setState} with match calls.
	 */
	public boolean fusedStateMatch;
	/** Whether compact synchronized lookahead helpers are enabled in the generated recognizer. */
	public boolean compactSyncLa;
	/** Whether deferred alternative entry points fuse direct-entry and context-swap templates. */
	public boolean fusedDeferredAltEntry;
	/**
	 * {@code true} when target templates emit compact bytecode-equivalent
	 * control-flow and statement layouts.
	 *
	 * @since 4.13.2.24
	 */
	public boolean compactControlFlow;
	/**
	 * Rules of the grammar.
	 */
	public Collection<Rule> rules;
	/**
	 * Translated {@code superClass} option, or {@code null}.
	 */
	@ModelElement public ActionChunk superClass;
	/**
	 * {@code true} when the grammar is abstract.
	 */
	public boolean abstractRecognizer;
	/**
	 * Optional 4-aligned {@code 65,532}-byte Base64 segments for opt-in
	 * {@code -static-lexer-dfa} or {@code -static-parser-dfa} AOT tables, or
	 * {@code null} when disabled or ineligible.
	 *
	 * @since 4.13.2.25
	 */
	public List<String> staticDfaSegments;

	/**
	 * Serialized ATN, or {@code null} when this model omits ATN serialization.
	 */
	@ModelElement public SerializedATN atn;
	/**
	 * Per-rule semantic-predicate functions, in grammar order.
	 */
	@ModelElement public LinkedHashMap<Rule, RuleSempredFunction> sempredFuncs =
		new LinkedHashMap<Rule, RuleSempredFunction>();

	/**
	 * Flat dense {@code switch (predIndex)} cases populated when all semantic
	 * predicate indices across rules are globally unique (the standard case),
	 * avoiding nested {@code switch (ruleIndex)} + per-rule wrapper methods.
	 */
	@ModelElement public List<FlatSempredCase> flatSempreds;

	/**
	 * Typed-context helper methods required only for flat semantic predicates
	 * that reference {@code _localctx} with a rule-specific context subtype.
	 */
	@ModelElement public List<FlatSempredHelper> flatSempredHelpers;

	/**
	 * Source text mapping entry for a single allow-listed pure parser semantic
	 * predicate, rendered into {@code getSempredText(int, int)} on Java parsers
	 * so runtime cross-stage deduplication can verify the predicate allow-list.
	 */
	public static final class SempredTextEntry {
		/** Grammar rule index owning this semantic predicate. */
		public final int ruleIndex;
		/** Global or rule-local semantic predicate index. */
		public final int predIndex;
		/** Quoted Java string literal containing the canonical semantic predicate expression. */
		public final String textLiteral;

		/**
		 * Creates an allow-listed predicate text mapping entry.
		 *
		 * @param ruleIndex grammar rule index owning this semantic predicate
		 * @param predIndex global or rule-local semantic predicate index
		 * @param textLiteral quoted Java string literal containing the canonical predicate text
		 */
		public SempredTextEntry(int ruleIndex, int predIndex, String textLiteral) {
			this.ruleIndex = ruleIndex;
			this.predIndex = predIndex;
			this.textLiteral = textLiteral;
		}
	}

	/**
	 * Non-null only for Java parser grammars that contain at least one semantic
	 * predicate matching the closed runtime deduplication allow-list.
	 */
	public List<SempredTextEntry> allowListedSempredTexts;

	/**
	 * Creates a recognizer model that includes ATN serialization.
	 *
	 * @param factory output-model factory for the current grammar
	 */
	public Recognizer(OutputModelFactory factory) {
		this(factory, true);
	}

	/**
	 * Constructs a recognizer output model, optionally omitting
	 * {@link SerializedATN} serialization when only context classes are built.
	 *
	 * @param factory output-model factory for the current grammar
	 * @param includeATN {@code true} to serialize the grammar ATN
	 * @since 4.13.2.25
	 */
	protected Recognizer(OutputModelFactory factory, boolean includeATN) {
		super(factory);

		Grammar g = factory.getGrammar();
		String normalizedFileName = OutputFile.normalizeGrammarFileName(g.fileName);
		grammarFileName = Utils.extractFileName(normalizedFileName);
		grammarName = g.name;
		name = g.getRecognizerName();
		accessLevel = factory.getTarget().normalizeAccessLevel(g, g.getOptionString("accessLevel"));
		tokens = new LinkedHashMap<String,Integer>();
		for (Map.Entry<String, Integer> entry : g.tokenNameToTypeMap.entrySet()) {
			Integer ttype = entry.getValue();
			if ( ttype>0 ) {
				tokens.put(entry.getKey(), ttype);
			}
		}

		ruleNames = g.rules.keySet();
		rules = g.rules.values();
		atn = includeATN ? new SerializedATN(factory, g.atn, Arrays.asList(g.getRuleNames())) : null;
		if (g.getOptionString("superClass") != null) {
			superClass = new ActionText(null, g.getOptionString("superClass"));
		}
		else {
			superClass = null;
		}

		tokenNames = translateTokenStringsToTarget(g.getTokenDisplayNames(), factory);
		literalNames = translateTokenStringsToTarget(g.getTokenLiteralNames(), factory);
		symbolicNames = translateTokenStringsToTarget(g.getTokenSymbolicNames(), factory);
		abstractRecognizer = g.isAbstract();
		compactContextClasses = factory.getTarget().supportsCompactContextClasses();
		compactAltBlocks = factory.getTarget().supportsCompactAltBlocks();
		fusedStateMatch = factory.getTarget().supportsFusedStateMatch();
		compactSyncLa = factory.getTarget().supportsCompactSyncLa();
		fusedDeferredAltEntry = factory.getTarget().supportsFusedDeferredAltEntry();
		compactControlFlow = factory.getTarget().supportsCompactControlFlow();
		if (factory.getTarget().supportsCompactMetadataTables()) {
			compactMetadataTables = true;
			int lineLimit = compactControlFlow ? COMPACT_PACKED_LINE_LIMIT : DEFAULT_PACKED_LINE_LIMIT;
			packedRuleNames = packRawNames(ruleNames, factory, lineLimit);
			packedLiteralNames = packTargetStringLiterals(literalNames, lineLimit);
			packedSymbolicNames = packTargetStringLiterals(symbolicNames, lineLimit);
		}
	}

	private static String packRawNames(Collection<String> names, OutputModelFactory factory, int lineLimit) {
		String[] raw = new String[names.size()];
		int idx = 0;
		for (String name : names) {
			raw[idx++] = name != null ? factory.getTarget().getTargetStringLiteralFromString(name, true) : null;
		}
		return packTargetStringLiterals(Arrays.asList(raw), lineLimit);
	}

	private static final int DEFAULT_PACKED_LINE_LIMIT = 100;
	private static final int COMPACT_PACKED_LINE_LIMIT = 2048;

	/**
	 * Joins already target-quoted Java string literals (or {@code null} slots)
	 * into a NUL ({@code U+0000})-delimited compile-time constant Java string
	 * expression (wrapped across lines for readability) when safe and within
	 * JVM constant-pool UTF-8 limits; otherwise returns {@code null} to fall
	 * back to an array initializer.
	 *
	 * @param targetLiterals already target-quoted literals
	 * @return packed Java string expression, or {@code null}
	 */
	private static String packTargetStringLiterals(List<String> targetLiterals) {
		return packTargetStringLiterals(targetLiterals, DEFAULT_PACKED_LINE_LIMIT);
	}

	private static String packTargetStringLiterals(List<String> targetLiterals, int lineLimit) {
		if (targetLiterals == null || targetLiterals.isEmpty()) {
			return "\"\"";
		}
		// A single null element cannot be distinguished from an empty array by Utils.unpackNames("").
		if (targetLiterals.size() == 1 && targetLiterals.get(0) == null) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		sb.append('"');
		int utf8Bytes = 0;
		int lineChars = 1;
		for (int i = 0, n = targetLiterals.size(); i < n; i++) {
			String lit = targetLiterals.get(i);
			String inner = null;
			if (lit != null) {
				if (lit.length() < 2 || lit.charAt(0) != '"' || lit.charAt(lit.length() - 1) != '"') {
					return null;
				}
				inner = lit.substring(1, lit.length() - 1);
				if (inner.isEmpty() || containsNulEscape(inner)) {
					return null;
				}
			}
			int sepChars = i > 0 ? 6 : 0; // "\u0000"
			int addChars = sepChars + (inner != null ? inner.length() : 0);
			if (i > 0) {
				utf8Bytes += 2;
				if (utf8Bytes > 60000) {
					return null;
				}
			}
			if (inner != null) {
				// Conservative upper bound: each char is <= 3 UTF-8 bytes.
				// Guard inner.length() first to prevent int multiplication overflow.
				if (inner.length() > 20000 || utf8Bytes > 60000 - inner.length() * 3) {
					return null;
				}
				utf8Bytes += inner.length() * 3;
			}
			if (lineChars > 1 && lineChars + addChars > lineLimit) {
				sb.append("\" +\n\t\"");
				lineChars = 1;
			}
			if (i > 0) {
				sb.append("\\u0000");
				lineChars += 6;
			}
			if (inner != null) {
				sb.append(inner);
				lineChars += inner.length();
			}
		}
		sb.append('"');
		return sb.toString();
	}

	private static boolean containsNulEscape(String inner) {
		for (int i = 0, len = inner.length(); i < len; i++) {
			char c = inner.charAt(i);
			if (c == '\0') {
				return true;
			}
			if (c == '\\' && i + 1 < len) {
				char next = inner.charAt(i + 1);
				if (next == '0') {
					return true;
				}
				if (next == 'u') {
					int j = i + 2;
					while (j < len && inner.charAt(j) == 'u') {
						j++;
					}
					if (j + 3 < len
						&& inner.charAt(j) == '0' && inner.charAt(j + 1) == '0'
						&& inner.charAt(j + 2) == '0' && inner.charAt(j + 3) == '0') {
						return true;
					}
				}
				i++;
			}
		}
		return false;
	}

	/**
	 * Translates each token display string into a target literal and drops
	 * trailing {@code null} entries.
	 *
	 * @param tokenStrings token display strings from the grammar
	 * @param factory output-model factory whose target performs the translation
	 * @return translated literals without trailing nulls
	 */
	protected static List<String> translateTokenStringsToTarget(String[] tokenStrings, OutputModelFactory factory) {
		String[] result = tokenStrings.clone();
		for (int i = 0; i < tokenStrings.length; i++) {
			result[i] = translateTokenStringToTarget(tokenStrings[i], factory);
		}

		int lastTrueEntry = result.length - 1;
		while (lastTrueEntry >= 0 && result[lastTrueEntry] == null) {
			lastTrueEntry --;
		}

		if (lastTrueEntry < result.length - 1) {
			result = Arrays.copyOf(result, lastTrueEntry + 1);
		}

		return Arrays.asList(result);
	}

	/**
	 * Translates one token name or literal into a target string literal.
	 *
	 * @param tokenName token display string, or {@code null}
	 * @param factory output-model factory whose target performs the translation
	 * @return the target literal, or {@code null} when {@code tokenName} is {@code null}
	 */
	protected static String translateTokenStringToTarget(String tokenName, OutputModelFactory factory) {
		if (tokenName == null) {
			return null;
		}

		if (tokenName.charAt(0) == '\'') {
			boolean addQuotes = false;
			String targetString =
				factory.getTarget().getTargetStringLiteralFromANTLRStringLiteral(factory.getGenerator(), tokenName, addQuotes);
			return "\"'" + targetString + "'\"";
		}
		else {
			return factory.getTarget().getTargetStringLiteralFromString(tokenName, true);
		}
	}

}
