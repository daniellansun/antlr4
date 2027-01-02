/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the plain-text interpreter data file produced by the ANTLR tool.
 */
public class InterpreterDataReader {

	/**
	 * ATN, vocabulary, and name lists loaded from one interpreter data file.
	 */
	public static class InterpreterData {
	  /**
	   * Deserialized ATN, or {@code null} when the file could not be read.
	   */
	  ATN atn;

	  /**
	   * Vocabulary built from the literal and symbolic name sections.
	   */
	  Vocabulary vocabulary;

	  /**
	   * Rule names, in rule-index order.
	   */
	  List<String> ruleNames;

	  /**
	   * Channel names. Set only for a lexer grammar.
	   */
	  List<String> channels; // Only valid for lexer grammars.

	  /**
	   * Mode names. Set only for a lexer grammar.
	   */
	  List<String> modes; // ditto
	}

	/**
	 * The structure of the data file is very simple. Everything is line based with empty lines
	 * separating the different parts. For lexers the layout is:
	 * token literal names:
	 * ...
	 *
	 * token symbolic names:
	 * ...
	 *
	 * rule names:
	 * ...
	 *
	 * channel names:
	 * ...
	 * A line of two quote characters is a hole and is stored as an empty name,
	 * so the indexes stay aligned with the lexer. A blank line still ends the
	 * section. The word null is kept as text; older files used it for placeholders.
	 *
	 * mode names:
	 * ...
	 *
	 * atn:
	 * {@code <a single line with comma separated int values>} enclosed in a pair of squared brackets.
	 *
	 * Data for a parser does not contain channel and mode names.
	 *
	 * @param fileName path of the interpreter data file
	 * @return the parsed data; sections left unset when the file cannot be read
	 * @throws RuntimeException when a section header is not the expected text
	 * @throws IllegalArgumentException when a v3 ATN element does not fit in a 16-bit char or the ATN payload is malformed
	 */
	public static InterpreterData parseFile(String fileName) {
		InterpreterData result = new InterpreterData();
		result.ruleNames = new ArrayList<>();

		try (BufferedReader br = Files.newBufferedReader(Paths.get(fileName), StandardCharsets.UTF_8)) {
			String line;
			List<String> literalNames = new ArrayList<>();
			List<String> symbolicNames = new ArrayList<>();

			line = br.readLine();
			if (!"token literal names:".equals(line))
				throw new RuntimeException("Unexpected data entry");
			while ((line = br.readLine()) != null) {
				if (line.isEmpty())
					break;
				literalNames.add(line.equals("null") ? "" : line);
			}

			line = br.readLine();
			if (!"token symbolic names:".equals(line))
				throw new RuntimeException("Unexpected data entry");
			while ((line = br.readLine()) != null) {
				if (line.isEmpty())
					break;
				symbolicNames.add(line.equals("null") ? "" : line);
			}

			result.vocabulary = new VocabularyImpl(literalNames.toArray(new String[0]), symbolicNames.toArray(new String[0]));

			line = br.readLine();
			if (!"rule names:".equals(line))
				throw new RuntimeException("Unexpected data entry");
			while ((line = br.readLine()) != null) {
				if (line.isEmpty())
					break;
				result.ruleNames.add(line);
			}

			// The rule-name loop consumed the separating blank. Tool.generateInterpreterData
			// then writes "channel names:" for a lexer, or one more blank and "atn:"
			// for a parser (the extra blank is outside the lexer-only block).
			line = br.readLine();
			if ("channel names:".equals(line)) {
				result.channels = new ArrayList<String>();
				while ((line = br.readLine()) != null) {
					if (line.isEmpty())
						break;
					result.channels.add("\"\"".equals(line) ? "" : line);
				}

				line = br.readLine();
				if (!"mode names:".equals(line))
					throw new RuntimeException("Unexpected data entry");
				result.modes = new ArrayList<String>();
				while ((line = br.readLine()) != null) {
					if (line.isEmpty())
						break;
					result.modes.add(line);
				}
				line = br.readLine();
			}
			else if (line != null && line.isEmpty()) {
				line = br.readLine();
			}

			if (!"atn:".equals(line))
				throw new RuntimeException("Unexpected data entry");
			line = br.readLine();
			if (line == null)
				throw new RuntimeException("Unexpected data entry");
			result.atn = parseSerializedAtn(line);
		} catch (IOException e) {
			// We just swallow the error and return empty objects instead.
		}
		// We just swallow the error and return empty objects instead.

		return result;
	}

	private static ATN parseSerializedAtn(String line) {
		String payload = line.trim();
		if (payload.startsWith("[") && payload.endsWith("]")) {
			payload = payload.substring(1, payload.length() - 1).trim();
		}
		String[] elements = payload.isEmpty() ? new String[0] : payload.split(",");
		ATNDeserializer deserializer = new ATNDeserializer();
		if (elements.length > 0 && "4".equals(elements[0].trim())) {
			int[] serializedATN = new int[elements.length];
			for (int i = 0; i < elements.length; ++i) {
				serializedATN[i] = Integer.parseInt(elements[i].trim());
			}
			return deserializer.deserialize(serializedATN);
		}
		char[] serializedATN = new char[elements.length];
		for (int i = 0; i < elements.length; ++i) {
			int val = Integer.parseInt(elements[i].trim());
			if (val < 0 || val > 0xFFFF) {
				throw new IllegalArgumentException("ATN data element out of 16-bit char range: " + val);
			}
			serializedATN[i] = (char) val;
		}
		return deserializer.deserialize(serializedATN);
	}

}
