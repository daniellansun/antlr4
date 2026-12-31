/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;

public class CommonToken implements WritableToken, Serializable {
	private static final long serialVersionUID = -6708843461296520577L;

	private static final boolean COMPACT_STRINGS_JVM =
		CodePointCharStream.isCompactStringsSpecVersion(System.getProperty("java.specification.version"));

	/**
	 * An empty {@link Tuple2} which is used as the default value of
	 * {@link #source} for tokens that do not have a source.
	 */
	protected static final Tuple2<TokenSource, CharStream> EMPTY_SOURCE =
		Tuple.<TokenSource, CharStream>create(null, null);

	/**
	 * This is the backing field for {@link #getType} and {@link #setType}.
	 */
	protected int type;
	/**
	 * This is the backing field for {@link #getLine} and {@link #setLine}.
	 */
	protected int line;
	/**
	 * This is the backing field for {@link #getCharPositionInLine} and
	 * {@link #setCharPositionInLine}.
	 */
	protected int charPositionInLine;
	/**
	 * This is the backing field for {@link #getChannel} and
	 * {@link #setChannel}.
	 */
	protected int channel;
	/**
	 * This is the backing field for {@link #getTokenSource} and
	 * {@link #getInputStream}.
	 *
	 * <p>
	 * These properties share a field to reduce the memory footprint of
	 * {@link CommonToken}. Tokens created by a {@link CommonTokenFactory} from
	 * the same source and input stream share a reference to the same
	 * {@link Tuple2} containing these values.</p>
	 */
	@NotNull
	protected Tuple2<? extends TokenSource, CharStream> source;

	/**
	 * This is the backing field for {@link #getText} when the token text is
	 * explicitly set in the constructor or via {@link #setText}.
	 *
	 * @see #getText()
	 */
	protected String text;

	/**
	 * This is the backing field for {@link #getTokenIndex} and
	 * {@link #setTokenIndex}.
	 */
	protected int index = -1;

	/**
	 * This is the backing field for {@link #getStartIndex} and
	 * {@link #setStartIndex}.
	 */
	protected int start;

	/**
	 * This is the backing field for {@link #getStopIndex} and
	 * {@link #setStopIndex}.
	 */
	protected int stop;

	/**
	 * Constructs a new {@link CommonToken} with the specified token type.
	 *
	 * @param type The token type.
	 */
	public CommonToken(int type) {
		this.type = type;
		this.charPositionInLine = -1;
		this.channel = DEFAULT_CHANNEL;
		this.source = EMPTY_SOURCE;
	}

	/**
	 * Constructs a token from {@code source}. Line and column are copied from the token source when it is not {@code null}; otherwise the column is -1.
	 * @param source token source and character stream
	 * @param type token type
	 * @param channel token channel
	 * @param start start character index
	 * @param stop stop character index
	 */
	public CommonToken(@NotNull Tuple2<? extends TokenSource, CharStream> source, int type, int channel, int start, int stop) {
		this.source = source;
		this.type = type;
		this.channel = channel;
		this.start = start;
		this.stop = stop;
		if (source.getItem1() != null) {
			this.line = source.getItem1().getLine();
			this.charPositionInLine = source.getItem1().getCharPositionInLine();
		}
		else {
			this.charPositionInLine = -1;
		}
	}

	/**
	 * Constructs a token with start coordinates already known to the caller.
	 *
	 * <p>Used by {@link CommonTokenFactory} so emit does not first copy
	 * <em>current</em> lexer line/column from {@code source} (the position
	 * after the token was matched) and then overwrite them with the captured
	 * start coordinates.</p>
	 *
	 * @param source token source pair shared by tokens from the same lexer
	 * @param type token type
	 * @param channel channel
	 * @param start start char index
	 * @param stop stop char index
	 * @param line 1-based line of the first character
	 * @param charPositionInLine 0-based column of the first character
	 */
	public CommonToken(@NotNull Tuple2<? extends TokenSource, CharStream> source, int type, int channel,
					   int start, int stop, int line, int charPositionInLine) {
		this.source = source;
		this.type = type;
		this.channel = channel;
		this.start = start;
		this.stop = stop;
		this.line = line;
		this.charPositionInLine = charPositionInLine;
	}

	/**
	 * Constructs a new {@link CommonToken} with the specified token type and
	 * text.
	 *
	 * @param type The token type.
	 * @param text The text of the token.
	 */
	public CommonToken(int type, String text) {
		this.type = type;
		this.charPositionInLine = -1;
		this.channel = DEFAULT_CHANNEL;
		this.text = text;
		this.source = EMPTY_SOURCE;
	}

	/**
	 * Constructs a new {@link CommonToken} as a copy of another {@link Token}.
	 *
	 * <p>
	 * If {@code oldToken} is also a {@link CommonToken} instance, the newly
	 * constructed token will share a reference to the {@link #text} field and
	 * the {@link Tuple2} stored in {@link #source}. Otherwise, {@link #text} will
	 * be assigned the result of calling {@link #getText}, and {@link #source}
	 * will be constructed from the result of {@link Token#getTokenSource} and
	 * {@link Token#getInputStream}.</p>
	 *
	 * @param oldToken The token to copy.
	 */
	public CommonToken(@NotNull Token oldToken) {
		type = oldToken.getType();
		line = oldToken.getLine();
		index = oldToken.getTokenIndex();
		charPositionInLine = oldToken.getCharPositionInLine();
		channel = oldToken.getChannel();
		start = oldToken.getStartIndex();
		stop = oldToken.getStopIndex();

		if (oldToken instanceof CommonToken) {
			text = ((CommonToken)oldToken).text;
			source = ((CommonToken)oldToken).source;
		}
		else {
			text = oldToken.getText();
			source = Tuple.create(oldToken.getTokenSource(), oldToken.getInputStream());
		}
	}

	/**
	 * Returns the token type.
	 * @return {@link #type}
	 */
	@Override
	public int getType() {
		return type;
	}

	/**
	 * Sets the line number.
	 * @param line line to store
	 */
	@Override
	public void setLine(int line) {
		this.line = line;
	}

	/**
	 * Returns {@link #text} when it is set. Otherwise returns the text of {@link #start} through {@link #stop} from the input stream, or {@code null} when there is no stream.
	 * @return the token text
	 */
	@Override
	public String getText() {
		String t = text;
		if (t != null) {
			return t;
		}

		CharStream input = getInputStream();
		if (input == null) {
			return null;
		}
		if (input instanceof CodePointCharStream) {
			return getCodePointText((CodePointCharStream) input);
		}
		return getGenericStreamText(input);
	}

	/**
	 * Compares this token's text with {@code expected} without allocating a
	 * {@link String} slice when backed by a {@link CodePointCharStream}.
	 *
	 * <p>Returns the exact same result as
	 * {@code java.util.Objects.equals(getText(), expected)} across explicit
	 * {@link #setText(String)} overrides, {@code null}, empty tokens,
	 * {@code "<EOF>"}, BMP characters, and supplementary Unicode code points.</p>
	 *
	 * @param expected candidate string to compare against, or {@code null}
	 * @return {@code true} if this token's text equals {@code expected}
	 * @since 4.13.2.25
	 */
	public boolean textEquals(@Nullable String expected) {
		if (expected == null) {
			return textEqualsNull();
		}
		String t = text;
		if (t != null) {
			return t.equals(expected);
		}
		return SoftKeywordSupport.textEqualsFromStream(this, expected);
	}

	private boolean textEqualsNull() {
		if (text != null) {
			return false;
		}
		CharStream input = getInputStream();
		if (input == null) {
			return true;
		}
		if (input instanceof CodePointCharStream) {
			return false;
		}
		return getGenericStreamText(input) == null;
	}

	private String getCodePointText(CodePointCharStream cs) {
		int s = start;
		int e = stop;
		int n = cs.size;
		if (s == e) {
			if (s >= 0 && s < n) {
				int c = cs.codePointAt(s);
				if ((c & ~0x7F) == 0) {
					return CodePointCharStream.ASCII_STRINGS[c];
				}
			}
			else if (s >= n) {
				return "<EOF>";
			}
			return resolveMultiOrNonAsciiText(cs);
		}
		if (s >= n || e >= n) {
			return "<EOF>";
		}
		return resolveMultiOrNonAsciiText(cs);
	}

	private String getGenericStreamText(CharStream input) {
		int n = input.size();
		if (start < n && stop < n) {
			return input.getText(Interval.of(start, stop));
		}
		return "<EOF>";
	}

	final String codePointTokenText(CodePointCharStream cs) {
		int s = start;
		if (s == stop && s >= 0 && s < cs.size) {
			int c = cs.codePointAt(s);
			if ((c & ~0x7F) == 0) {
				return CodePointCharStream.ASCII_STRINGS[c];
			}
		}
		return resolveMultiOrNonAsciiText(cs);
	}

	/**
	 * Resolves multi-character, non-ASCII single-character, empty, or
	 * out-of-range slices of a {@link CodePointCharStream}, returning an
	 * ATN-proved fixed literal without allocating when verified read-only.
	 *
	 * <p>Direct concrete-stream branches eliminate redundant virtual
	 * {@code matchesExact}/{@code getText} dispatch and bounds math on valid
	 * multi-char spans while intentionally staying above HotSpot's
	 * {@code FreqInlineSize} ({@code 325 B}) with only 2 register arguments
	 * ({@code this}, {@code cs}) so {@link #getText()} stays compact enough to
	 * inline cleanly into callers under OpenJDK 8/17/25 {@code InlineSmallCode}
	 * budgets without caller register spilling.</p>
	 */
	private String resolveMultiOrNonAsciiText(CodePointCharStream cs) {
		int s = start;
		int e = stop;
		if (e > s && s >= 0 && e < cs.size) {
			int len = e - s + 1;
			String literal = null;
			int t = type;
			if (t > 0) {
				TokenSource tokenSource = source.getItem1();
				if (tokenSource instanceof Lexer) {
					LexerATNSimulator interp = ((Lexer) tokenSource)._interp;
					if (interp != null && interp.atn != null) {
						literal = interp.atn.getFixedLiteral(t);
					}
				}
			}
			if (cs instanceof CodePointCharStream.CodePointStringCharStream) {
				String str = ((CodePointCharStream.CodePointStringCharStream) cs).str;
				if (literal != null && literal.length() == len
					&& matchStringLiteral(str, s, e, literal, len, COMPACT_STRINGS_JVM)) {
					return literal;
				}
				if (len == 2 && str.charAt(s) == '\r' && str.charAt(e) == '\n') {
					return "\r\n";
				}
				return str.substring(s, e + 1);
			}
			if (cs instanceof CodePointCharStream.CodePoint8BitCharStream) {
				byte[] arr = ((CodePointCharStream.CodePoint8BitCharStream) cs).byteArray;
				if (literal != null && literal.length() == len) {
					int last = len - 1;
					if ((arr[s] & 0xFF) == literal.charAt(0) && (arr[e] & 0xFF) == literal.charAt(last)) {
						boolean match = true;
						for (int i = 1; i < last; i++) {
							if ((arr[s + i] & 0xFF) != literal.charAt(i)) {
								match = false;
								break;
							}
						}
						if (match) {
							return literal;
						}
					}
				}
				if (len == 2 && arr[s] == '\r' && arr[e] == '\n') {
					return "\r\n";
				}
				return slice8Bit(arr, s, len, COMPACT_STRINGS_JVM);
			}
			if (cs instanceof CodePointCharStream.CodePoint16BitCharStream) {
				char[] arr = ((CodePointCharStream.CodePoint16BitCharStream) cs).charArray;
				if (literal != null && literal.length() == len) {
					int last = len - 1;
					if (arr[s] == literal.charAt(0) && arr[e] == literal.charAt(last)) {
						boolean match = true;
						for (int i = 1; i < last; i++) {
							if (arr[s + i] != literal.charAt(i)) {
								match = false;
								break;
							}
						}
						if (match) {
							return literal;
						}
					}
				}
				if (len == 2 && arr[s] == '\r' && arr[e] == '\n') {
					return "\r\n";
				}
				return new String(arr, s, len);
			}
			if (literal != null && literal.length() == len && cs.matchesExact(s, literal)) {
				return literal;
			}
		}
		return cs.getText(s, e);
	}

	static boolean matchStringLiteral(String str, int s, int e, String literal, int len, boolean compactStrings) {
		if (!compactStrings) {
			return str.regionMatches(s, literal, 0, len);
		}
		int last = len - 1;
		if (str.charAt(s) != literal.charAt(0) || str.charAt(e) != literal.charAt(last)) {
			return false;
		}
		for (int i = 1; i < last; i++) {
			if (str.charAt(s + i) != literal.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	static String slice8Bit(byte[] arr, int s, int len, boolean compactStrings) {
		if (compactStrings) {
			return new String(arr, s, len, StandardCharsets.ISO_8859_1);
		}
		char[] chars = new char[len];
		for (int i = 0; i < len; i++) {
			chars[i] = (char) (arr[s + i] & 0xFF);
		}
		return new String(chars);
	}

	/**
	 * Returns the shared canonical text of a fixed-literal token without
	 * allocating, or {@code null} when the caller must slice the input.
	 *
	 * <p>The literal is returned only when {@code tokenSource} is a
	 * {@link Lexer} whose ATN proves {@code type} always matches one BMP
	 * non-surrogate literal of length {@code >= 2}, the bounds satisfy
	 * {@code 0 <= start < stop < cs.size()}, and the input at
	 * {@code [start..stop]} equals the literal exactly. The check is read-only,
	 * so a result is always equal to {@code cs.getText(start, stop)}.</p>
	 *
	 * @param tokenSource the token source that created the token
	 * @param type the token type
	 * @param cs the input stream the token indexes into
	 * @param start the token start index
	 * @param stop the token stop index (inclusive)
	 * @return the canonical literal, or {@code null}
	 */
	static String fixedLiteral(TokenSource tokenSource, int type, CodePointCharStream cs, int start, int stop) {
		if (stop <= start || start < 0 || type <= 0 || stop >= cs.size || !(tokenSource instanceof Lexer)) {
			return null;
		}
		LexerATNSimulator interp = ((Lexer) tokenSource)._interp;
		if (interp == null || interp.atn == null) {
			return null;
		}
		String literal = interp.atn.getFixedLiteral(type);
		return literal != null && literal.length() == stop - start + 1 && cs.matchesExact(start, literal)
			? literal
			: null;
	}

	/**
	 * Explicitly set the text for this token. If {code text} is not
	 * {@code null}, then {@link #getText} will return this value rather than
	 * extracting the text from the input.
	 *
	 * @param text The explicit text of the token, or {@code null} if the text
	 * should be obtained from the input along with the start and stop indexes
	 * of the token.
	 */
	@Override
	public void setText(String text) {
		this.text = text;
	}

	/**
	 * Returns the line number.
	 * @return {@link #line}
	 */
	@Override
	public int getLine() {
		return line;
	}

	/**
	 * Returns the character position in the line.
	 * @return {@link #charPositionInLine}
	 */
	@Override
	public int getCharPositionInLine() {
		return charPositionInLine;
	}

	/**
	 * Sets the character position in the line.
	 * @param charPositionInLine position to store
	 */
	@Override
	public void setCharPositionInLine(int charPositionInLine) {
		this.charPositionInLine = charPositionInLine;
	}

	/**
	 * Returns the channel.
	 * @return {@link #channel}
	 */
	@Override
	public int getChannel() {
		return channel;
	}

	/**
	 * Sets the channel.
	 * @param channel channel to store
	 */
	@Override
	public void setChannel(int channel) {
		this.channel = channel;
	}

	/**
	 * Sets the token type.
	 * @param type token type to store
	 */
	@Override
	public void setType(int type) {
		this.type = type;
	}

	/**
	 * Returns the start character index.
	 * @return {@link #start}
	 */
	@Override
	public int getStartIndex() {
		return start;
	}

	/**
	 * Sets the start character index.
	 * @param start index to store
	 */
	public void setStartIndex(int start) {
		this.start = start;
	}

	/**
	 * Returns the stop character index.
	 * @return {@link #stop}
	 */
	@Override
	public int getStopIndex() {
		return stop;
	}

	/**
	 * Sets the stop character index.
	 * @param stop index to store
	 */
	public void setStopIndex(int stop) {
		this.stop = stop;
	}

	/**
	 * Returns the token index.
	 * @return {@link #index}
	 */
	@Override
	public int getTokenIndex() {
		return index;
	}

	/**
	 * Sets the token index.
	 * @param index index to store
	 */
	@Override
	public void setTokenIndex(int index) {
		this.index = index;
	}

	/**
	 * Returns the token source from {@link #source}.
	 * @return the first element of {@link #source}
	 */
	@Override
	public TokenSource getTokenSource() {
		return source.getItem1();
	}

	/**
	 * Returns the character stream from {@link #source}.
	 * @return the second element of {@link #source}
	 */
	@Override
	public CharStream getInputStream() {
		return source.getItem2();
	}

	/**
	 * Returns {@link #toString(Recognizer)} with a {@code null} recognizer.
	 * @return the token text
	 */
	@Override
	public String toString() {
		return toString(null);
	}

	/**
	 * Returns the index, character range, text, type, channel, line, and column.
	 * When {@code r} is not {@code null}, the type is the vocabulary display name.
	 * @param r recognizer whose vocabulary names the type, or {@code null}
	 * @return the token description
	 */
	public String toString(@Nullable Recognizer<?, ?> r) {
		String channelStr = "";
		if ( channel>0 ) {
			channelStr=",channel="+channel;
		}
		String txt = getText();
		if ( txt!=null ) {
			txt = txt.replace("\n","\\n");
			txt = txt.replace("\r","\\r");
			txt = txt.replace("\t","\\t");
		}
		else {
			txt = "<no text>";
		}

		String typeString = String.valueOf(type);
		if ( r!=null ) {
			typeString = r.getVocabulary().getDisplayName(type);
		}

		return "[@"+getTokenIndex()+","+start+":"+stop+"='"+txt+"',<"+typeString+">"+channelStr+","+line+":"+getCharPositionInLine()+"]";
	}
}
