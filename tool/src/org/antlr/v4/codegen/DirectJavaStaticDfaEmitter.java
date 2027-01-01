/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import java.io.IOException;
import java.util.List;

/**
 * Direct Java emitter for opt-in {@code EF9} AOT static lexer and parser DFA
 * holder, zero-lambda {@code BlobSource}, and lazy {@code _ATN} registration.
 *
 * <p>Produces output byte-for-byte identical to the {@code StaticDfaSupport}
 * blocks in {@code Java.stg} and {@code JavaSplitParser.stg}:</p>
 * <ul>
 *   <li>Zero Java 8 lambdas ({@code 0} {@code CONSTANT_InvokeDynamic});</li>
 *   <li>{@code StaticDfaHolder} is never loaded during recognizer
 *       {@code <clinit>};</li>
 *   <li>Every segment string is 4-aligned Base64 {@code <= 65,532} chars.</li>
 * </ul>
 */
final class DirectJavaStaticDfaEmitter {

	private static final String LEXER_SUPPORT_CLASS = "org.antlr.v4.runtime.dfa.StaticLexerDfaSupport";
	private static final String PARSER_SUPPORT_CLASS = "org.antlr.v4.runtime.atn.StaticParserDfaSupport";

	private DirectJavaStaticDfaEmitter() {
	}

	/**
	 * Emits the lazily loaded {@code StaticDfaHolder}, zero-lambda
	 * {@code StaticDfaSource}, and {@code static} registration block indented by
	 * one tab inside the enclosing recognizer or generated {@code *DFA} class.
	 *
	 * @param w target direct Java writer
	 * @param segments non-empty list of 4-aligned Base64 segments
	 * @param isLexer {@code true} for lexer registration, {@code false} for parser
	 * @throws IOException if the underlying writer fails
	 */
	static void emitStaticDfaBlock(DirectJavaWriter w, List<String> segments, boolean isLexer) throws IOException {
		if (segments == null || segments.isEmpty()) {
			return;
		}
		final String supportClass = isLexer ? LEXER_SUPPORT_CLASS : PARSER_SUPPORT_CLASS;
		final int n = segments.size();
		w.nl();
		w.ln("\tprivate static final class StaticDfaHolder {");
		for (int i = 0; i < n; i++) {
			w.s("\t\tprivate static final String _S").i(i).s(" = \"").s(segments.get(i)).ln("\";");
		}
		w.ln("\t\tstatic String get(int index) {");
		w.ln("\t\t\tswitch (index) {");
		for (int i = 0; i < n; i++) {
			w.s("\t\t\t\tcase ").i(i).s(": return _S").i(i).ln(";");
		}
		w.ln("\t\t\t\tdefault: return null;");
		w.ln("\t\t\t}");
		w.ln("\t\t}");
		w.ln("\t}");
		w.s("\tprivate static final class StaticDfaSource extends ").s(supportClass).ln(".BlobSource {");
		w.s("\t\t@Override public int getSegmentCount() { return ").i(n).ln("; }");
		w.ln("\t\t@Override public String getSegment(int index) { return StaticDfaHolder.get(index); }");
		w.ln("\t}");
		w.s("\tstatic { ").s(supportClass).ln(".register(_ATN, new StaticDfaSource()); }");
	}
}
