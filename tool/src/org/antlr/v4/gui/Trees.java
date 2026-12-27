/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.Tree;

import javax.print.PrintException;
import javax.swing.JDialog;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Future;

/**
 * Static helpers for walking and labeling parse trees.
 */
public class Trees {
	/** Call this method to view a parse tree in a dialog box visually.
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @return the resulting {@code Future}
	 */
	public static Future<JDialog> inspect(@Nullable Tree t, @Nullable List<String> ruleNames) {
		TreeViewer viewer = new TreeViewer(ruleNames, t);
		return viewer.open();
	}

	/** Call this method to view a parse tree in a dialog box visually.
	 *
	 * @param t the {@code Tree} value
	 * @param parser parser that owns the recognition exception
	 * @return the resulting {@code Future}
	 */
	public static Future<JDialog> inspect(@Nullable Tree t, @Nullable Parser parser) {
		List<String> ruleNames = parser != null ? Arrays.asList(parser.getRuleNames()) : null;
		return inspect(t, ruleNames);
	}

	/** Save this tree in a postscript file
	 *
	 * @param t the {@code Tree} value
	 * @param parser parser that owns the recognition exception
	 * @param fileName path of the file to read or write
	 */
	public static void save(@Nullable Tree t, @Nullable Parser parser, String fileName)
		throws IOException, PrintException
	{
		List<String> ruleNames = parser != null ? Arrays.asList(parser.getRuleNames()) : null;
		save(t, ruleNames, fileName);
	}

	/** Save this tree in a postscript file using a particular font name and size
	 *
	 * @param t the {@code Tree} value
	 * @param parser parser that owns the recognition exception
	 * @param fileName path of the file to read or write
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 */
	public static void save(Tree t, @Nullable Parser parser, String fileName,
					 String fontName, int fontSize)
		throws IOException
	{
		List<String> ruleNames = parser != null ? Arrays.asList(parser.getRuleNames()) : null;
		save(t, ruleNames, fileName, fontName, fontSize);
	}

	/** Save this tree in a postscript file
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @param fileName path of the file to read or write
	 */
	public static void save(Tree t, @Nullable List<String> ruleNames, String fileName)
		throws IOException, PrintException
	{
		writePS(t, ruleNames, fileName);
	}

	/** Save this tree in a postscript file using a particular font name and size
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @param fileName path of the file to read or write
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 */
	public static void save(Tree t,
	                        @Nullable List<String> ruleNames, String fileName,
	                        String fontName, int fontSize)
	throws IOException
	{
		writePS(t, ruleNames, fileName, fontName, fontSize);
	}

	/**
	 * Returns the PS.
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 * @return the PS
	 */
	public static String getPS(Tree t, @Nullable List<String> ruleNames,
							   String fontName, int fontSize)
	{
		TreePostScriptGenerator psgen =
			new TreePostScriptGenerator(ruleNames, t, fontName, fontSize);
		return psgen.getPS();
	}

	/**
	 * Returns the PS.
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @return the PS
	 */
	public static String getPS(Tree t, @Nullable List<String> ruleNames) {
		return getPS(t, ruleNames, "Helvetica", 11);
	}

	/**
	 * Writes PS.
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @param fileName path of the file to read or write
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 * @throws IOException when a grammar or output file cannot be read or written
	 */
	public static void writePS(Tree t, @Nullable List<String> ruleNames,
							   String fileName,
							   String fontName, int fontSize)
		throws IOException
	{
		String ps = getPS(t, ruleNames, fontName, fontSize);
		FileWriter f = new FileWriter(fileName);
		try (BufferedWriter bw = new BufferedWriter(f)) {
			bw.write(ps);
		}
	}

	/**
	 * Writes PS.
	 *
	 * @param t the {@code Tree} value
	 * @param ruleNames the rule names
	 * @param fileName path of the file to read or write
	 * @throws IOException when a grammar or output file cannot be read or written
	 */
	public static void writePS(Tree t, @Nullable List<String> ruleNames, String fileName)
		throws IOException
	{
		writePS(t, ruleNames, fileName, "Helvetica", 11);
	}

	/** Print out a whole tree in LISP form. Arg nodeTextProvider is used on the
	 *  node payloads to get the text for the nodes.
	 *
	 *  @since 4.5.1
	 *
	 * @param t the {@code Tree} value
	 * @param nodeTextProvider the node text provider
	 * @return string tree for this trees
	 */
	public static String toStringTree(@Nullable Tree t, @NotNull TreeTextProvider nodeTextProvider) {
		if ( t==null ) return "null";
		String s = Utils.escapeWhitespace(nodeTextProvider.getText(t), false);
		if ( t.getChildCount()==0 ) return s;
		StringBuilder buf = new StringBuilder();
		buf.append("(");
		s = Utils.escapeWhitespace(nodeTextProvider.getText(t), false);
		buf.append(s);
		buf.append(' ');
		for (int i = 0; i<t.getChildCount(); i++) {
			if ( i>0 ) buf.append(' ');
			buf.append(toStringTree(t.getChild(i), nodeTextProvider));
		}
		buf.append(")");
		return buf.toString();
	}

	private Trees() {
	}
}
