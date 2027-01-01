/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.v4.tool.Grammar;

/** A CommonToken that can also track it's original location,
 *  derived from options on the element ref like BEGIN&lt;line=34,...&gt;.
 */
public class GrammarToken extends CommonToken {
	/**
	 * G of this grammar token.
	 */
	public Grammar g;
	/**
	 * Original token index of this grammar token.
	 */
	public int originalTokenIndex = -1;

	/**
	 * Creates a grammar token from {@code g}, {@code oldToken}.
	 *
	 * @param g grammar being processed
	 * @param oldToken the old token
	 */
	public GrammarToken(Grammar g, Token oldToken) {
		super(oldToken);
		this.g = g;
	}

	/**
	 * Returns the char position in line.
	 *
	 * @return the char position in line
	 */
	@Override
	public int getCharPositionInLine() {
		if ( originalTokenIndex>=0 ) return g.originalTokenStream.get(originalTokenIndex).getCharPositionInLine();
		return super.getCharPositionInLine();
	}

	/**
	 * Returns the line.
	 *
	 * @return the line
	 */
	@Override
	public int getLine() {
		if ( originalTokenIndex>=0 ) return g.originalTokenStream.get(originalTokenIndex).getLine();
		return super.getLine();
	}

	/**
	 * Returns {@code originalTokenIndex}.
	 *
	 * @return {@code originalTokenIndex}
	 */
	@Override
	public int getTokenIndex() {
		return originalTokenIndex;
	}

	/**
	 * Returns the start index.
	 *
	 * @return the start index
	 */
	@Override
	public int getStartIndex() {
		if ( originalTokenIndex>=0 ) {
			return ((CommonToken)g.originalTokenStream.get(originalTokenIndex)).getStartIndex();
		}
		return super.getStartIndex();
	}

	/**
	 * Returns the stop index.
	 *
	 * @return the stop index
	 */
	@Override
	public int getStopIndex() {
		int n = super.getStopIndex() - super.getStartIndex() + 1;
		return getStartIndex() + n - 1;
	}

	/**
	 * Returns the debug text of this grammar token.
	 *
	 * @return the debug text of this grammar token
	 */
	@Override
	public String toString() {
		String channelStr = "";
		if ( channel>0 ) {
			channelStr=",channel="+channel;
		}
		String txt = getText();
		if ( txt!=null ) {
			txt = escapeControlChars(txt);
		}
		else {
			txt = "<no text>";
		}
		return "[@"+getTokenIndex()+","+getStartIndex()+":"+getStopIndex()+
			   "='"+txt+"',<"+getType()+">"+channelStr+","+getLine()+":"+getCharPositionInLine()+"]";
	}

	private static String escapeControlChars(String txt) {
		int len = txt.length();
		StringBuilder sb = null;
		for (int i = 0; i < len; i++) {
			char c = txt.charAt(i);
			String esc;
			if (c == '\n') {
				esc = "\\n";
			}
			else if (c == '\r') {
				esc = "\\r";
			}
			else if (c == '\t') {
				esc = "\\t";
			}
			else {
				if (sb != null) {
					sb.append(c);
				}
				continue;
			}
			if (sb == null) {
				sb = new StringBuilder(len + 8);
				sb.append(txt, 0, i);
			}
			sb.append(esc);
		}
		return sb != null ? sb.toString() : txt;
	}
}
