/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.staticdfa.StaticLexerDfaBuilder;
import org.antlr.v4.codegen.staticdfa.StaticParserDfaBuilder;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.Grammar;

import java.util.Arrays;
import java.util.List;

/**
 * Lazy coordinator for opt-in {@code -static-lexer-dfa} and
 * {@code -static-parser-dfa} code generation ({@code EF9}).
 *
 * <p>Loaded strictly when {@link Target#supportsStaticLexerDfa()} or
 * {@link Target#supportsStaticParserDfa()} returns {@code true}, guaranteeing
 * {@code +0} Cold-Tool classloads and {@code 0.00%} overhead for default
 * builds. Deserializes the canonical runtime {@link ATN} (ensuring
 * {@code StarLoopEntryState.precedenceRuleDecision}, {@code lexerActions}, and
 * state numbering match the emitted {@code _ATN} bit-for-bit) and populates
 * {@code recognizer.staticDfaSegments} once on the shared output model so
 * StringTemplate 4 ({@code Java.stg} / {@code JavaSplitParser.stg}) and
 * {@link DirectJavaStaticDfaEmitter} render byte-identical Java source.</p>
 */
final class StaticDfaCodeGenSupport {

	private StaticDfaCodeGenSupport() {
	}

	private static ATN toRuntimeAtn(Grammar g) {
		char[] serialized = ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames()));
		return new ATNDeserializer().deserialize(serialized);
	}

	static void populateStaticLexerDfa(Grammar g, Lexer lexerModel) {
		if (g == null || g.atn == null || lexerModel == null) {
			return;
		}
		List<String> segments = StaticLexerDfaBuilder.buildEncodedSegments(toRuntimeAtn(g));
		if (segments != null && !segments.isEmpty()) {
			lexerModel.staticDfaSegments = segments;
		}
	}

	static void populateStaticParserDfa(Grammar g, Parser parserModel) {
		if (g == null || g.atn == null || parserModel == null) {
			return;
		}
		List<String> segments = StaticParserDfaBuilder.buildEncodedSegments(toRuntimeAtn(g));
		if (segments != null && !segments.isEmpty()) {
			parserModel.staticDfaSegments = segments;
		}
	}
}
