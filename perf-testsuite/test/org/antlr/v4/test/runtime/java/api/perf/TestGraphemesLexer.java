/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.runtime.java.api.perf;

import org.antlr.v4.runtime.ANTLRErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link graphemesLexer} recognizes Unicode 11+ emoji modifier
 * sequences and lexes {@code emoji.txt} with zero syntax errors.
 */
public class TestGraphemesLexer {

	@Test
	public void recognizesEmojiModifierAndZwjSequences() {
		String oldManMedium = "\uD83D\uDC74\uD83C\uDFFD";
		String vulcanDark = "\uD83D\uDD96\uD83C\uDFFF";
		String womanBowingLight = "\uD83D\uDE47\uD83C\uDFFB\u200D\u2640\uFE0F";

		List<Token> tokens = lexWithoutErrors(oldManMedium + vulcanDark + womanBowingLight);
		assertEquals(3, tokens.size());
		assertEquals(graphemesLexer.EmojiCoreSequence, tokens.get(0).getType());
		assertEquals(oldManMedium, tokens.get(0).getText());
		assertEquals(graphemesLexer.EmojiCoreSequence, tokens.get(1).getType());
		assertEquals(vulcanDark, tokens.get(1).getText());
		assertEquals(graphemesLexer.EmojiZWJSequence, tokens.get(2).getType());
		assertEquals(womanBowingLight, tokens.get(2).getText());
	}

	@Test
	public void lexesBundledEmojiCorpusWithoutErrors() throws Exception {
		String resource = "org/antlr/v4/test/runtime/java/api/perf/emoji.txt";
		try (InputStream is = TestGraphemesLexer.class.getClassLoader().getResourceAsStream(resource)) {
			assertNotNull("Missing test resource: " + resource, is);
			CharStream input = CharStreams.fromStream(is, StandardCharsets.UTF_8);
			List<Token> tokens = lexStreamWithoutErrors(input);
			assertTrue("Expected emoji corpus tokens", tokens.size() > 10);
			int coreCount = 0;
			int zwjCount = 0;
			for (Token token : tokens) {
				if (token.getType() == graphemesLexer.EmojiCoreSequence) {
					coreCount++;
				}
				else if (token.getType() == graphemesLexer.EmojiZWJSequence) {
					zwjCount++;
				}
			}
			assertTrue("Expected EmojiCoreSequence matches", coreCount > 0);
			assertTrue("Expected EmojiZWJSequence matches", zwjCount > 0);
		}
	}

	private static List<Token> lexWithoutErrors(String text) {
		return lexStreamWithoutErrors(CharStreams.fromString(text));
	}

	private static List<Token> lexStreamWithoutErrors(CharStream input) {
		final List<String> errors = new ArrayList<String>();
		graphemesLexer lexer = new graphemesLexer(input);
		lexer.removeErrorListeners();
		lexer.addErrorListener(new ANTLRErrorListener<Integer>() {
			@Override
			public <T extends Integer> void syntaxError(
					Recognizer<T, ?> recognizer,
					T offendingSymbol,
					int line,
					int charPositionInLine,
					String msg,
					RecognitionException e) {
				errors.add(line + ":" + charPositionInLine + " " + msg);
			}
		});
		CommonTokenStream stream = new CommonTokenStream(lexer);
		stream.fill();
		assertTrue("Unexpected lexer errors: " + errors, errors.isEmpty());
		List<Token> result = new ArrayList<Token>();
		for (Token token : stream.getTokens()) {
			if (token.getType() != Token.EOF) {
				result.add(token);
			}
		}
		return result;
	}
}
