/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Package-private collector of {@code -perf-lint} advisories for one grammar,
 * rendering stable, location-sorted informational lines of the form
 * {@code perf-lint: <file>:<line>:<column>: <CODE> <message>}.
 *
 * <p>Diagnostic codes are grouped by family: {@code PL1xx} lookahead and
 * structural cliffs, {@code PL2xx} Java code generation fast-path degradation,
 * and {@code PL3xx} lexer fast-path diagnostics.</p>
 */
final class PerfLintReport {
	private static final Comparator<Entry> BY_LOCATION = new Comparator<Entry>() {
		@Override
		public int compare(Entry a, Entry b) {
			if (a.line != b.line) {
				return Integer.compare(a.line, b.line);
			}
			if (a.column != b.column) {
				return Integer.compare(a.column, b.column);
			}
			return Integer.compare(a.sequence, b.sequence);
		}
	};

	private final Grammar grammar;
	private final List<Entry> entries = new ArrayList<Entry>();

	/**
	 * Creates a perf lint report from {@code grammar}.
	 *
	 * @param grammar grammar being processed
	 */
	PerfLintReport(Grammar grammar) {
		this.grammar = grammar;
	}

	/**
	 * Builds the ATN fragment for the rule location.
	 *
	 * @param r rule being checked
	 * @return the resulting {@code GrammarAST}
	 */
	static GrammarAST ruleLocation(Rule r) {
		return r != null && r.ast != null ? (GrammarAST) r.ast.getChild(0) : null;
	}

	/**
	 * Records one advisory at {@code location} (or grammar-wide when {@code null}).
	 *
	 * @param code stable diagnostic code such as {@code PL101}
	 * @param location AST node locating the finding, or {@code null}
	 * @param message human-readable advisory text
	 */
	void add(String code, GrammarAST location, String message) {
		int line = 0;
		int column = 0;
		if (location != null && location.getToken() != null) {
			line = Math.max(0, location.getLine());
			column = Math.max(0, location.getCharPositionInLine());
		}
		entries.add(new Entry(entries.size(), line, column, code, message));
	}

	/**
	 * Renders every advisory as a formatted line sorted by source location
	 * (insertion order breaks ties).
	 *
	 * @return the rendered advisory lines
	 */
	List<String> render() {
		List<Entry> sorted = new ArrayList<Entry>(entries);
		Collections.sort(sorted, BY_LOCATION);
		String file = grammar.fileName != null ? grammar.fileName : grammar.name;
		List<String> lines = new ArrayList<String>(sorted.size());
		for (Entry e : sorted) {
			StringBuilder buf = new StringBuilder(96);
			buf.append("perf-lint: ").append(file);
			if (e.line > 0) {
				buf.append(':').append(e.line).append(':').append(e.column);
			}
			buf.append(": ").append(e.code).append(' ').append(e.message);
			lines.add(buf.toString());
		}
		return lines;
	}

	private static final class Entry {
		/**
		 * Sequence of this entry.
		 */
		final int sequence;
		/**
		 * Line of this entry.
		 */
		final int line;
		/**
		 * Column of this entry.
		 */
		final int column;
		/**
		 * Code of this entry.
		 */
		final String code;
		/**
		 * Message of this entry.
		 */
		final String message;

		/**
		 * Creates a entry from {@code sequence}, {@code line}, {@code column}, {@code code}, {@code message}.
		 *
		 * @param sequence the sequence
		 * @param line the line
		 * @param column the column
		 * @param code the code
		 * @param message text to log
		 */
		Entry(int sequence, int line, int column, String code, String message) {
			this.sequence = sequence;
			this.line = line;
			this.column = column;
			this.code = code;
			this.message = message;
		}
	}
}
