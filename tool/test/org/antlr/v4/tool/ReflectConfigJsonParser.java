/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Strict, zero-dependency recursive-descent JSON parser for flat GraalVM Native
 * Image {@code reflect-config.json} arrays.
 *
 * <p>Accepts only a top-level JSON array of flat objects whose {@code "name"}
 * property is a non-blank JSON string and whose remaining keys all map to JSON
 * booleans ({@code true} or {@code false}). Any nested object ({@code &#123;}),
 * nested array ({@code [}), duplicate key within an entry, duplicate
 * {@code "name"} entry, non-boolean flag value, invalid escape, malformed
 * delimiter, or trailing content is rejected immediately with an
 * {@link IllegalArgumentException}.</p>
 */
final class ReflectConfigJsonParser {

	static final class ReflectEntry {
		final String name;
		final Map<String, Boolean> flags;

		ReflectEntry(String name, Map<String, Boolean> flags) {
			this.name = name;
			this.flags = Collections.unmodifiableMap(new LinkedHashMap<String, Boolean>(flags));
		}

		boolean hasFlag(String flagName) {
			return Boolean.TRUE.equals(flags.get(flagName));
		}
	}

	private final String input;
	private int pos;

	private ReflectConfigJsonParser(String input) {
		this.input = input;
	}

	static Map<String, ReflectEntry> parse(String json) {
		if (json == null) {
			throw new IllegalArgumentException("reflect-config.json content must not be null");
		}
		return new ReflectConfigJsonParser(json).parseTopLevelArray();
	}

	private Map<String, ReflectEntry> parseTopLevelArray() {
		skipWhitespace();
		if (peek() != '[') {
			throw error("Expected top-level JSON array '['", pos);
		}
		pos++;
		skipWhitespace();

		Map<String, ReflectEntry> entries = new LinkedHashMap<String, ReflectEntry>();
		if (peek() == ']') {
			pos++;
		}
		else {
			while (true) {
				ReflectEntry entry = parseEntryObject();
				if (entries.put(entry.name, entry) != null) {
					throw new IllegalArgumentException("Duplicate reflect-config.json entry for \"" + entry.name + "\"");
				}
				skipWhitespace();
				int next = peek();
				if (next == ',') {
					pos++;
					skipWhitespace();
				}
				else if (next == ']') {
					pos++;
					break;
				}
				else {
					throw error("Expected ',' or ']' after reflect-config.json entry", pos);
				}
			}
		}

		skipWhitespace();
		if (pos != input.length()) {
			throw error("Unexpected trailing content after reflect-config.json array", pos);
		}
		return entries;
	}

	private ReflectEntry parseEntryObject() {
		int objStart = pos;
		if (peek() != '{') {
			throw error("Expected JSON object '{' for reflect-config.json entry", pos);
		}
		pos++;
		skipWhitespace();

		Set<String> seenKeys = new HashSet<String>();
		Map<String, Boolean> flags = new LinkedHashMap<String, Boolean>();
		String name = null;

		if (peek() == '}') {
			pos++;
		}
		else {
			while (true) {
				int keyStart = pos;
				String key = parseString();
				if (!seenKeys.add(key)) {
					throw new IllegalArgumentException(
						"Duplicate key \"" + key + "\" in reflect-config.json object at offset " + keyStart);
				}
				skipWhitespace();
				if (peek() != ':') {
					throw error("Expected ':' after key \"" + key + "\"", pos);
				}
				pos++;
				skipWhitespace();

				int valueChar = peek();
				if (valueChar == '{') {
					throw new IllegalArgumentException(
						"Unsupported nested JSON object for key \"" + key + "\" at offset " + pos);
				}
				if (valueChar == '[') {
					throw new IllegalArgumentException(
						"Unsupported nested JSON array for key \"" + key + "\" at offset " + pos);
				}

				if ("name".equals(key)) {
					if (valueChar != '"') {
						throw error("Expected string value for \"name\"", pos);
					}
					name = parseString();
					if (name.trim().isEmpty()) {
						throw new IllegalArgumentException(
							"reflect-config.json entry has empty \"name\" at offset " + keyStart);
					}
				}
				else {
					boolean flagValue = parseBoolean(key);
					flags.put(key, Boolean.valueOf(flagValue));
				}

				skipWhitespace();
				int next = peek();
				if (next == ',') {
					pos++;
					skipWhitespace();
				}
				else if (next == '}') {
					pos++;
					break;
				}
				else {
					throw error("Expected ',' or '}' in reflect-config.json object", pos);
				}
			}
		}

		if (name == null) {
			throw new IllegalArgumentException(
				"reflect-config.json object missing \"name\" key at offset " + objStart);
		}
		return new ReflectEntry(name, flags);
	}

	private boolean parseBoolean(String key) {
		int start = pos;
		if (matchLiteral("true")) {
			return true;
		}
		if (matchLiteral("false")) {
			return false;
		}
		throw error("Expected boolean value for key \"" + key + "\"", start);
	}

	private boolean matchLiteral(String literal) {
		int len = literal.length();
		if (!input.regionMatches(pos, literal, 0, len)) {
			return false;
		}
		int after = pos + len;
		if (after < input.length() && !isDelimiterOrWhitespace(input.charAt(after))) {
			return false;
		}
		pos = after;
		return true;
	}

	private static boolean isDelimiterOrWhitespace(char c) {
		return c == ',' || c == '}' || c == ']' || isJsonWhitespace(c);
	}

	private String parseString() {
		int start = pos;
		if (peek() != '"') {
			throw error("Expected JSON string starting with '\"'", pos);
		}
		pos++;
		StringBuilder sb = new StringBuilder();
		while (pos < input.length()) {
			char c = input.charAt(pos++);
			if (c == '"') {
				return sb.toString();
			}
			if (c == '\\') {
				sb.append(parseEscape());
			}
			else if (c < 0x20) {
				throw new IllegalArgumentException(
					"Unescaped control character 0x" + Integer.toHexString(c)
						+ " in JSON string at offset " + (pos - 1));
			}
			else {
				sb.append(c);
			}
		}
		throw new IllegalArgumentException("Unterminated JSON string starting at offset " + start);
	}

	private char parseEscape() {
		if (pos >= input.length()) {
			throw new IllegalArgumentException("Unterminated escape sequence in JSON string at offset " + pos);
		}
		char esc = input.charAt(pos++);
		switch (esc) {
		case '"': return '"';
		case '\\': return '\\';
		case '/': return '/';
		case 'b': return '\b';
		case 'f': return '\f';
		case 'n': return '\n';
		case 'r': return '\r';
		case 't': return '\t';
		case 'u': return parseHex4();
		default:
			throw new IllegalArgumentException(
				"Invalid escape sequence '\\" + esc + "' in JSON string at offset " + (pos - 1));
		}
	}

	private char parseHex4() {
		if (pos + 4 > input.length()) {
			throw new IllegalArgumentException("Incomplete \\uXXXX escape at offset " + pos);
		}
		int value = 0;
		for (int i = 0; i < 4; i++) {
			char c = input.charAt(pos + i);
			int digit = asciiHexDigit(c);
			if (digit < 0) {
				throw new IllegalArgumentException(
					"Invalid hex digit '" + c + "' in \\uXXXX escape at offset " + (pos + i));
			}
			value = (value << 4) | digit;
		}
		pos += 4;
		return (char) value;
	}

	private static int asciiHexDigit(char c) {
		if (c >= '0' && c <= '9') {
			return c - '0';
		}
		if (c >= 'A' && c <= 'F') {
			return c - 'A' + 10;
		}
		if (c >= 'a' && c <= 'f') {
			return c - 'a' + 10;
		}
		return -1;
	}

	private void skipWhitespace() {
		while (pos < input.length() && isJsonWhitespace(input.charAt(pos))) {
			pos++;
		}
	}

	private static boolean isJsonWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n';
	}

	private int peek() {
		return pos < input.length() ? input.charAt(pos) : -1;
	}

	private IllegalArgumentException error(String message, int offset) {
		String found = offset < input.length() ? "'" + input.charAt(offset) + "'" : "end of input";
		return new IllegalArgumentException(message + " at offset " + offset + ", found " + found);
	}
}
