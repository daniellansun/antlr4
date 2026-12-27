/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

/**
 * Classifies the generated output file flavor produced for a recognizer.
 *
 * <p>Default monolithic generation uses {@link #SOURCE} (and {@link #HEADER}
 * for header-based targets). Opt-in {@code -split-parser} generation splits a
 * Java parser into three files: {@link #SOURCE_LEAN} ({@code <Parser>.java}),
 * {@link #SOURCE_CONTEXTS} ({@code <Parser>Contexts.java}), and
 * {@link #SOURCE_DFA} ({@code <Parser>DFA.java}).</p>
 *
 * @since 4.13.2.25
 */
public enum SourceType {
	/** Monolithic recognizer source file. */
	SOURCE("", ""),
	/** Split parser source file containing rule methods without context classes or inline ATN/DFA. */
	SOURCE_LEAN("", "Lean"),
	/** Split parser context-classes container ({@code <Parser>Contexts.java}). */
	SOURCE_CONTEXTS("Contexts", "Contexts"),
	/** Split parser serialized ATN and DFA holder ({@code <Parser>DFA.java}). */
	SOURCE_DFA("DFA", "DFA"),
	/** Target header file (for header-based targets). */
	HEADER("", "Header");

	/** Suffix inserted before the source file extension when naming split outputs. */
	public final String fileNameSuffix;

	/** Suffix appended to top-level template names when walking specialized split views. */
	public final String templateSuffix;

	/**
	 * Stores the file-name and template suffixes for this output flavor.
	 *
	 * @param fileNameSuffix suffix inserted before the source extension
	 * @param templateSuffix suffix appended to top-level template names
	 */
	SourceType(String fileNameSuffix, String templateSuffix) {
		this.fileNameSuffix = fileNameSuffix;
		this.templateSuffix = templateSuffix;
	}

	/**
	 * Returns {@code true} if this source type is one of the three
	 * {@code -split-parser} output flavors.
	 *
	 * @return {@code true} for {@link #SOURCE_LEAN}, {@link #SOURCE_CONTEXTS}, or {@link #SOURCE_DFA}
	 */
	public boolean isSplitParserType() {
		return this == SOURCE_LEAN || this == SOURCE_CONTEXTS || this == SOURCE_DFA;
	}
}
