/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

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
	private static final int WRITE_CHUNK_CHARS = 8192;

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
		try (Writer fw = tool.getOutputFileWriter(g, g.name + ".interp")) {
			if (fw instanceof DirectUtf8FileWriter) {
				writeDirect((DirectUtf8FileWriter) fw, g);
				return;
			}
			StringBuilder content = buildContent(g);
			int len = content.length();
			if (len > 0) {
				char[] buf = new char[Math.min(len, WRITE_CHUNK_CHARS)];
				int pos = 0;
				while (pos < len) {
					int chunk = Math.min(buf.length, len - pos);
					content.getChars(pos, pos + chunk, buf, 0);
					fw.write(buf, 0, chunk);
					pos += chunk;
				}
			}
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe);
		}
	}

	private static void writeDirect(DirectUtf8FileWriter fw, Grammar g) throws IOException {
		String[] litNames = g.getTokenLiteralNames();
		String[] symNames = g.getTokenSymbolicNames();
		String[] ruleNames = g.getRuleNames();
		int[] serializedATN = ATNSerializationCache.getSerializedArray(g, g.atn, Arrays.asList(ruleNames));

		fw.write("token literal names:\n");
		writeLines(fw, litNames);
		fw.write("\ntoken symbolic names:\n");
		writeLines(fw, symNames);
		fw.write("\nrule names:\n");
		writeLines(fw, ruleNames);
		fw.write('\n');

		if (g.isLexer()) {
			fw.write("channel names:\n");
			for (String channel : g.getInterpreterChannelNames()) {
				fw.write(Grammar.interpreterChannelLine(channel));
				fw.write('\n');
			}
			fw.write("\nmode names:\n");
			for (String mode : ((LexerGrammar) g).modes.keySet()) {
				fw.write(mode);
				fw.write('\n');
			}
		}
		fw.write("\natn:\n");
		fw.writeBracketedInts(serializedATN);
	}

	private static void writeLines(DirectUtf8FileWriter fw, String[] names) throws IOException {
		for (int i = 0; i < names.length; i++) {
			String name = names[i];
			fw.write(name != null ? name : "null");
			fw.write('\n');
		}
	}

	/**
	 * Returns the {@code .interp} text for {@code g}: token names, rule names, lexer channels and modes, and the serialized ATN.
	 *
	 * @param g grammar being processed
	 * @return the {@code .interp} text for {@code g}: token names, rule names, lexer channels and modes, and the serialized ATN
	 */
	static String generate(Grammar g) {
		return buildContent(g).toString();
	}

	private static StringBuilder buildContent(Grammar g) {
		String[] litNames = g.getTokenLiteralNames();
		String[] symNames = g.getTokenSymbolicNames();
		String[] ruleNames = g.getRuleNames();
		int[] serializedATN = ATNSerializationCache.getSerializedArray(g, g.atn, Arrays.asList(ruleNames));
		int atnSize = serializedATN.length;
		int initCap = 128 + (litNames.length + symNames.length + ruleNames.length) * 16 + atnSize * 5;
		StringBuilder content = new StringBuilder(initCap);

		content.append("token literal names:\n");
		for (String name : litNames) {
			content.append(name).append('\n');
		}
		content.append('\n');

		content.append("token symbolic names:\n");
		for (String name : symNames) {
			content.append(name).append('\n');
		}
		content.append('\n');

		content.append("rule names:\n");
		for (String name : ruleNames) {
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

		content.append("atn:\n");
		if (atnSize == 0) {
			content.append("[]");
		}
		else {
			content.append('[').append(serializedATN[0]);
			for (int i = 1; i < atnSize; i++) {
				content.append(", ").append(serializedATN[i]);
			}
			content.append(']');
		}
		return content;
	}
}
