/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Parser for opt-in companion {@code .ast} projection specifications ({@code NG9}).
 *
 * <p>Reads specification files strictly through {@link Tool#getFileSystem()} when
 * installed, enforces hard DoS caps ({@value #MAX_AST_SPEC_BYTES} bytes,
 * {@value #MAX_AST_DECLARATIONS} declarations), and parses a strictly closed
 * type grammar ({@code String | int | long | boolean | Token | List<T> | DeclaredAstType})
 * to eliminate arbitrary Java type injection.</p>
 *
 * @since 4.13.2.25
 */
final class AstProjectionSpecParser {

	/** Hard upper bound on companion {@code .ast} file size (2 MiB). */
	static final int MAX_AST_SPEC_BYTES = 2 * 1024 * 1024;
	/** Hard upper bound on total declarations in a single {@code .ast} file. */
	static final int MAX_AST_DECLARATIONS = 4_096;

	private AstProjectionSpecParser() {
	}

	static final class AstSpec {
		final Set<String> prunedSymbols = new LinkedHashSet<String>();
		final Set<String> inlinedRules = new LinkedHashSet<String>();
		final Set<String> keptAsString = new LinkedHashSet<String>();
		final Set<String> sealedRules = new LinkedHashSet<String>();
		final List<NodeDecl> nodeDecls = new ArrayList<NodeDecl>();
	}

	static final class NodeDecl {
		final int line;
		final String astName;
		final String ruleName;
		final String altLabel;
		final List<FieldBinding> fields;

		NodeDecl(int line, String astName, String ruleName, String altLabel, List<FieldBinding> fields) {
			this.line = line;
			this.astName = astName;
			this.ruleName = ruleName;
			this.altLabel = altLabel;
			this.fields = fields;
		}
	}

	static final class FieldBinding {
		final int line;
		final String fieldName;
		final TypeRef typeRef;
		final String sourceName;

		FieldBinding(int line, String fieldName, TypeRef typeRef, String sourceName) {
			this.line = line;
			this.fieldName = fieldName;
			this.typeRef = typeRef;
			this.sourceName = sourceName;
		}
	}

	static final class TypeRef {
		final String baseName;
		final boolean isList;

		TypeRef(String baseName, boolean isList) {
			this.baseName = baseName;
			this.isList = isList;
		}
	}

	static AstSpec parseFile(Tool tool, String path) {
		String content;
		try {
			content = ErrorMessagesParser.readTextBounded(tool, path, MAX_AST_SPEC_BYTES);
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_OPEN_FILE, ioe, path);
			return null;
		}
		if (content == null) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST spec exceeds maximum size of " + MAX_AST_SPEC_BYTES + " bytes: " + path);
			return null;
		}
		return parseContent(tool, path, content);
	}

	static AstSpec parseContent(Tool tool, String path, String content) {
		Scanner sc = new Scanner(content);
		AstSpec spec = new AstSpec();
		int declCount = 0;

		while (sc.hasMore()) {
			if (declCount >= MAX_AST_DECLARATIONS) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + sc.line + ": AST spec exceeds maximum declarations (" + MAX_AST_DECLARATIONS + ")");
				return null;
			}
			int line = sc.line;
			String kw = sc.nextWord();
			if (kw == null) {
				break;
			}
			declCount++;
			if ("prune".equals(kw)) {
				if (!parseSymbolList(tool, path, sc, spec.prunedSymbols)) {
					return null;
				}
			}
			else if ("inline".equals(kw)) {
				if (!parseSymbolList(tool, path, sc, spec.inlinedRules)) {
					return null;
				}
			}
			else if ("sealed".equals(kw)) {
				if (!parseSymbolList(tool, path, sc, spec.sealedRules)) {
					return null;
				}
			}
			else if ("keep".equals(kw)) {
				String sym = sc.nextTokenOrWord();
				String asKw = sc.nextWord();
				String typeKw = sc.nextWord();
				if (sym == null || !"as".equals(asKw) || !"String".equals(typeKw) || !sc.consumeChar(';')) {
					tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
						path + ":" + line + ": expected 'keep <symbol> as String;'");
					return null;
				}
				spec.keptAsString.add(sym);
			}
			else if ("node".equals(kw)) {
				NodeDecl decl = parseNodeDecl(tool, path, line, sc);
				if (decl == null) {
					return null;
				}
				spec.nodeDecls.add(decl);
			}
			else {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + line + ": unexpected directive '" + kw + "' in .ast spec");
				return null;
			}
		}
		return spec;
	}

	private static boolean parseSymbolList(Tool tool, String path, Scanner sc, Set<String> target) {
		int line = sc.line;
		String first = sc.nextTokenOrWord();
		if (first == null) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, path + ":" + line + ": expected symbol name");
			return false;
		}
		target.add(first);
		while (sc.consumeChar(',')) {
			String next = sc.nextTokenOrWord();
			if (next == null) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, path + ":" + sc.line + ": expected symbol after ','");
				return false;
			}
			target.add(next);
		}
		if (!sc.consumeChar(';')) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, path + ":" + sc.line + ": expected ';' after declaration");
			return false;
		}
		return true;
	}

	private static NodeDecl parseNodeDecl(Tool tool, String path, int line, Scanner sc) {
		String astName = sc.nextWord();
		String fromKw = sc.nextWord();
		String ruleRef = sc.nextWord();
		if (astName == null || !"from".equals(fromKw) || ruleRef == null) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + line + ": expected 'node <AstName> from <rule>[#<AltLabel>] { ... }'");
			return null;
		}
		String altLabel = null;
		if (sc.consumeChar('#')) {
			altLabel = sc.nextWord();
			if (altLabel == null) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + sc.line + ": expected alternative label after '#'");
				return null;
			}
		}
		if (!sc.consumeChar('{')) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + sc.line + ": expected '{' to start node field bindings");
			return null;
		}
		List<FieldBinding> fields = new ArrayList<FieldBinding>();
		while (sc.hasMore() && !sc.peekChar('}')) {
			int fline = sc.line;
			String fname = sc.nextWord();
			if (fname == null || !sc.consumeChar(':')) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + fline + ": expected '<fieldName> : <Type> <- <source>;'");
				return null;
			}
			TypeRef tref = parseClosedType(tool, path, fline, sc);
			if (tref == null) {
				return null;
			}
			if (!sc.consumeArrow()) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + fline + ": expected '<-' after field type");
				return null;
			}
			String src = sc.nextTokenOrWord();
			if (src == null || !sc.consumeChar(';')) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + fline + ": expected '<source>;' after '<-'");
				return null;
			}
			fields.add(new FieldBinding(fline, fname, tref, src));
		}
		if (!sc.consumeChar('}')) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + sc.line + ": unclosed '{' in node declaration '" + astName + "'");
			return null;
		}
		return new NodeDecl(line, astName, ruleRef, altLabel, fields);
	}

	private static TypeRef parseClosedType(Tool tool, String path, int line, Scanner sc) {
		String head = sc.nextWord();
		if (head == null) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, path + ":" + line + ": missing field type");
			return null;
		}
		if ("List".equals(head)) {
			if (!sc.consumeChar('<')) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, path + ":" + line + ": expected '<' after List");
				return null;
			}
			String elem = sc.nextWord();
			if (elem == null || "List".equals(elem) || !sc.consumeChar('>')) {
				tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					path + ":" + line + ": invalid List element type (nested Lists/arbitrary Java generics forbidden)");
				return null;
			}
			return new TypeRef(elem, true);
		}
		if ((sc.peekChar('<') && !sc.peekArrow()) || sc.peekChar('.') || sc.peekChar('[')) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				path + ":" + line + ": arbitrary Java type syntax forbidden in .ast spec near '" + head + "'");
			return null;
		}
		return new TypeRef(head, false);
	}

	private static final class Scanner {
		private final String src;
		private int pos;
		int line = 1;

		Scanner(String src) {
			this.src = src;
		}

		boolean hasMore() {
			skipWsAndComments();
			return pos < src.length();
		}

		boolean peekChar(char expected) {
			skipWsAndComments();
			return pos < src.length() && src.charAt(pos) == expected;
		}

		boolean consumeChar(char expected) {
			skipWsAndComments();
			if (pos < src.length() && src.charAt(pos) == expected) {
				pos++;
				return true;
			}
			return false;
		}

		boolean peekArrow() {
			skipWsAndComments();
			return pos + 1 < src.length() && src.charAt(pos) == '<' && src.charAt(pos + 1) == '-';
		}

		boolean consumeArrow() {
			skipWsAndComments();
			if (pos + 1 < src.length() && src.charAt(pos) == '<' && src.charAt(pos + 1) == '-') {
				pos += 2;
				return true;
			}
			return false;
		}

		String nextWord() {
			skipWsAndComments();
			if (pos >= src.length()) {
				return null;
			}
			int start = pos;
			if (!Character.isJavaIdentifierStart(src.charAt(pos))) {
				return null;
			}
			pos++;
			while (pos < src.length() && Character.isJavaIdentifierPart(src.charAt(pos))) {
				pos++;
			}
			return src.substring(start, pos);
		}

		String nextTokenOrWord() {
			skipWsAndComments();
			if (pos >= src.length()) {
				return null;
			}
			if (src.charAt(pos) == '\'') {
				int start = pos++;
				while (pos < src.length()) {
					char c = src.charAt(pos++);
					if (c == '\\' && pos < src.length()) {
						pos++;
					}
					else if (c == '\'') {
						return src.substring(start, pos);
					}
				}
				return null;
			}
			return nextWord();
		}

		private void skipWsAndComments() {
			int n = src.length();
			while (pos < n) {
				char c = src.charAt(pos);
				if (c == '\n') {
					line++;
					pos++;
				}
				else if (Character.isWhitespace(c)) {
					pos++;
				}
				else if (c == '/' && pos + 1 < n && src.charAt(pos + 1) == '/') {
					pos += 2;
					while (pos < n && src.charAt(pos) != '\n') pos++;
				}
				else if (c == '#') {
					// Note: '#' inside node headers is parsed via consumeChar('#') after ruleRef;
					// standalone line comments use '//' or '/* */'.
					break;
				}
				else if (c == '/' && pos + 1 < n && src.charAt(pos + 1) == '*') {
					pos += 2;
					while (pos + 1 < n && !(src.charAt(pos) == '*' && src.charAt(pos + 1) == '/')) {
						if (src.charAt(pos) == '\n') line++;
						pos++;
					}
					pos = Math.min(n, pos + 2);
				}
				else {
					break;
				}
			}
		}
	}
}
