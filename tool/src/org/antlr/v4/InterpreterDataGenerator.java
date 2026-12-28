/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;

import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;

/**
 * Package-private helper extracted from {@link Tool} to build {@code .interp}
 * metadata files while keeping {@link Tool} focused and below 1,000 LOC.
 */
final class InterpreterDataGenerator {
	private InterpreterDataGenerator() {
	}

	/**
	 * Generates and writes the {@code .interp} metadata file for {@code g}
	 * through {@link Tool#getOutputFileWriter(Grammar, String)}.
	 *
	 * @param tool active tool instance
	 * @param g grammar being processed
	 */
	static void write(Tool tool, Grammar g) {
		String content = Tool.generateInterpreterData(g);
		try (Writer fw = tool.getOutputFileWriter(g, g.name + ".interp")) {
			fw.write(content);
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe);
		}
	}

	/**
	 * Returns the {@code .interp} text for {@code g}: token names, rule names, lexer channels and modes, and the serialized ATN.
	 *
	 * @param g grammar being processed
	 * @return the {@code .interp} text for {@code g}: token names, rule names, lexer channels and modes, and the serialized ATN
	 */
	static String generate(Grammar g) {
		StringBuilder content = new StringBuilder();

		content.append("token literal names:\n");
		String[] names = g.getTokenLiteralNames();
		for (String name : names) {
			content.append(name).append('\n');
		}
		content.append('\n');

		content.append("token symbolic names:\n");
		names = g.getTokenSymbolicNames();
		for (String name : names) {
			content.append(name).append('\n');
		}
		content.append('\n');

		content.append("rule names:\n");
		names = g.getRuleNames();
		for (String name : names) {
			content.append(name).append('\n');
		}
		content.append('\n');

		if (g.isLexer()) {
			content.append("channel names:\n");
			// Indexes 0 and 1 are placeholders. getInterpreterChannelNames
			// starts user channels at index 2. A hole is the two-quote line,
			// never a blank line, because a blank line ends this section.
			for (String channel : g.getInterpreterChannelNames()) {
				content.append(Grammar.interpreterChannelLine(channel)).append('\n');
			}
			content.append('\n');

			content.append("mode names:\n");
			for (String mode : ((LexerGrammar) g).modes.keySet()) {
				content.append(mode).append('\n');
			}
		}
		content.append('\n');

		IntegerList serializedATN = ATNSerializationCache.getSerialized(g, g.atn, Arrays.asList(g.getRuleNames()));
		content.append("atn:\n");
		content.append(serializedATN.toString());
		return content.toString();
	}
}
