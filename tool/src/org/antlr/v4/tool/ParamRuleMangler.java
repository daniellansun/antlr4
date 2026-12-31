/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;
import java.util.Set;

/**
 * Deterministic, {@code '$'}-free rule and alternative-label mangler for
 * parameterized grammar rules ({@code NG12}).
 *
 * <p>Produces kind-tagged canonical signatures to prevent delimiter collisions
 * (such as {@code foo<a__b, c>} vs {@code foo<a, b__c>} or {@code foo<','>} vs
 * {@code foo<COMMA>}), avoids {@code '$'} entirely so {@link Rule#getBaseContext()}
 * never truncates synthesized rule names, disambiguates collisions via 64-bit
 * FNV-1a hashes, and enforces a hard {@value #MAX_MANGLED_NAME_LEN}-character
 * cap so generated {@code .class} filenames never exceed OS 255-byte limits.</p>
 *
 * @since 4.13.2.25
 */
final class ParamRuleMangler {
	/** Hard upper bound on synthesized rule and alt-label identifier length. */
	static final int MAX_MANGLED_NAME_LEN = 80;
	private static final long FNV_OFFSET = 0xcbf29ce484222325L;
	private static final long FNV_PRIME = 0x100000001b3L;

	private final Set<String> occupiedNames;

	ParamRuleMangler(Set<String> occupiedNames) {
		this.occupiedNames = occupiedNames;
	}

	/**
	 * Computes a collision-free, kind-tagged canonical signature for template
	 * arguments {@code args}.
	 */
	static String canonicalSignature(List<GrammarAST> args) {
		StringBuilder sb = new StringBuilder(64);
		for (int i = 0, n = args.size(); i < n; i++) {
			if (i > 0) {
				sb.append('|');
			}
			appendCanonical(args.get(i), sb);
		}
		return sb.toString();
	}

	private static void appendCanonical(GrammarAST node, StringBuilder sb) {
		if (node == null) {
			sb.append("Z");
			return;
		}
		int t = node.getType();
		if (t == ANTLRParser.RULE_REF) {
			sb.append("R:").append(escapeSig(node.getText()));
		}
		else if (t == ANTLRParser.TOKEN_REF) {
			sb.append("T:").append(escapeSig(node.getText()));
		}
		else if (t == ANTLRParser.STRING_LITERAL) {
			sb.append("S:").append(escapeSig(node.getText()));
		}
		else if (t == ANTLRParser.NOT) {
			sb.append("N");
		}
		else if (t == ANTLRParser.BLOCK) {
			sb.append("B");
		}
		else {
			sb.append("K").append(t).append(':').append(escapeSig(node.getText()));
		}
		int cc = node.getChildCount();
		if (cc > 0) {
			sb.append('(');
			for (int i = 0; i < cc; i++) {
				if (i > 0) {
					sb.append(',');
				}
				appendCanonical((GrammarAST) node.getChild(i), sb);
			}
			sb.append(')');
		}
	}

	private static String escapeSig(String s) {
		if (s == null) {
			return "";
		}
		StringBuilder out = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' || c == '|' || c == ',' || c == '(' || c == ')') {
				out.append('\\');
			}
			out.append(c);
		}
		return out.toString();
	}

	/**
	 * Allocates a unique {@code '$'}-free mangled parser rule name for
	 * {@code templateName} instantiated with {@code args} and {@code canonicalSig}.
	 */
	String mangleRuleName(String templateName, List<GrammarAST> args, String canonicalSig) {
		StringBuilder readable = new StringBuilder(templateName.length() + 32);
		appendSanitizedIdent(templateName, readable);
		for (int i = 0, n = args.size(); i < n; i++) {
			readable.append("__");
			appendReadableArg(args.get(i), readable);
		}
		String candidate = readable.toString();
		String hashHex = fnv1aHex64(templateName + "#" + canonicalSig);
		if (candidate.length() > MAX_MANGLED_NAME_LEN || occupiedNames.contains(candidate)) {
			candidate = truncateWithHash(candidate, hashHex);
		}
		int salt = 1;
		while (occupiedNames.contains(candidate)) {
			candidate = truncateWithHash(readable.toString(), fnv1aHex64(templateName + "#" + canonicalSig + "#" + (salt++)));
		}
		occupiedNames.add(candidate);
		return candidate;
	}

	/**
	 * Produces a {@code '$'}-free, collision-safe prefixed {@code #altLabel}
	 * scoped to synthesized rule {@code mangledRuleName}.
	 */
	String mangleAltLabel(String mangledRuleName, String origLabel) {
		String raw = mangledRuleName + "__" + origLabel;
		String candidate = raw;
		if (candidate.length() > MAX_MANGLED_NAME_LEN || occupiedNames.contains(candidate)) {
			candidate = truncateWithHash(raw, fnv1aHex64(raw));
		}
		int salt = 1;
		while (occupiedNames.contains(candidate)) {
			candidate = truncateWithHash(raw, fnv1aHex64(raw + "#" + (salt++)));
		}
		occupiedNames.add(candidate);
		return candidate;
	}

	private static String truncateWithHash(String stem, String hashHex) {
		// Format: <stem>_h<16hex> (total length <= MAX_MANGLED_NAME_LEN)
		int suffixLen = 2 + hashHex.length();
		int maxStem = MAX_MANGLED_NAME_LEN - suffixLen;
		String prefix = stem.length() > maxStem ? stem.substring(0, maxStem) : stem;
		return prefix + "_h" + hashHex;
	}

	private static void appendReadableArg(GrammarAST arg, StringBuilder sb) {
		if (arg == null) {
			sb.append("empty");
			return;
		}
		int t = arg.getType();
		if (t == ANTLRParser.RULE_REF || t == ANTLRParser.TOKEN_REF) {
			appendSanitizedIdent(arg.getText(), sb);
		}
		else if (t == ANTLRParser.STRING_LITERAL) {
			String txt = arg.getText();
			StringBuilder inner = new StringBuilder();
			for (int i = 1; txt != null && i < txt.length() - 1; i++) {
				char c = txt.charAt(i);
				if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
					inner.append(c);
				}
			}
			sb.append("lit_");
			if (inner.length() > 0) {
				sb.append(inner);
			}
			else {
				sb.append(fnv1aHex64(txt != null ? txt : "").substring(0, 6));
			}
		}
		else if (t == ANTLRParser.NOT) {
			sb.append("not");
		}
		else if (t == ANTLRParser.BLOCK) {
			sb.append("blk");
		}
		else {
			sb.append("arg");
		}
	}

	private static void appendSanitizedIdent(String s, StringBuilder sb) {
		if (s == null || s.isEmpty()) {
			sb.append("x");
			return;
		}
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
				sb.append(c);
			}
			else {
				sb.append('_');
			}
		}
	}

	static String fnv1aHex64(String s) {
		long h = FNV_OFFSET;
		for (int i = 0; i < s.length(); i++) {
			h ^= s.charAt(i);
			h *= FNV_PRIME;
		}
		String hex = Long.toHexString(h);
		if (hex.length() == 16) {
			return hex;
		}
		StringBuilder pad = new StringBuilder(16);
		for (int i = hex.length(); i < 16; i++) {
			pad.append('0');
		}
		pad.append(hex);
		return pad.toString();
	}
}
