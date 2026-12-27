/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * A {@link TokenStream} that keeps only a moving window of tokens.
 * {@link #size()} is not supported. Text outside the current window is not available.
 */
public class UnbufferedTokenStream implements TokenStream {
	/**
	 * Source that supplies tokens through {@link TokenSource#nextToken()}.
	 */
	protected TokenSource tokenSource;

	/**
	 * A moving window buffer of the data being scanned. While there's a marker,
	 * we keep adding to buffer. Otherwise, {@link #consume consume()} resets so
	 * we start filling at index 0 again.
	 */
	protected Token[] tokens;

	/**
	 * The number of tokens currently in {@link #tokens tokens}.
	 *
	 * <p>This is not the buffer capacity, that's {@code tokens.length}.</p>
	 */
	protected int n;

	/**
	 * 0..n-1 index into {@link #tokens tokens} of next token.
	 *
	 * <p>The {@code LT(1)} token is {@code tokens[p]}. If {@code p == n}, we are
	 * out of buffered tokens.</p>
	 */
	protected int p=0;

	/**
	 * Count up with {@link #mark mark()} and down with
	 * {@link #release release()}. When we {@code release()} the last mark,
	 * {@code numMarkers} reaches 0 and we reset the buffer. Copy
	 * {@code tokens[p]..tokens[n-1]} to {@code tokens[0]..tokens[(n-1)-p]}.
	 */
	protected int numMarkers = 0;

	/**
	 * This is the {@code LT(-1)} token for the current position.
	 */
	protected Token lastToken;

	/**
	 * When {@code numMarkers > 0}, this is the {@code LT(-1)} token for the
	 * first token in {@link #tokens}. Otherwise, this is {@code null}.
	 */
	protected Token lastTokenBufferStart;

	/**
	 * Absolute token index. It's the index of the token about to be read via
	 * {@code LT(1)}. Goes from 0 to the number of tokens in the entire stream,
	 * although the stream size is unknown before the end is reached.
	 *
	 * <p>This value is used to set the token indexes if the stream provides tokens
	 * that implement {@link WritableToken}.</p>
	 */
	protected int currentTokenIndex = 0;

	/**
	 * Capacity requested at construction. When the window grows past
	 * {@link #SHRINK_THRESHOLD} and then drains, {@link #tokens} is
	 * reallocated back to this size so a burst of lookahead or a long marked
	 * region does not pin a large array for the rest of the parse.
	 */
	private final int initialBufferSize;

	/**
	 * Minimum capacity ({@value} slots) a {@link #tokens} array must exceed
	 * before it is shrunk back to {@link #initialBufferSize}.
	 */
	private static final int SHRINK_THRESHOLD = 4096;

	/**
	 * Creates a stream with a 256-token window and fetches the first token.
	 * @param tokenSource source of tokens
	 */
	public UnbufferedTokenStream(TokenSource tokenSource) {
		this(tokenSource, 256);
	}

	/**
	 * Creates a stream with a window of {@code bufferSize} tokens and fetches the first token.
	 * @param tokenSource source of tokens
	 * @param bufferSize initial window length
	 */
	public UnbufferedTokenStream(TokenSource tokenSource, int bufferSize) {
		this.tokenSource = tokenSource;
		this.tokens = new Token[bufferSize];
		this.initialBufferSize = bufferSize;
		n = 0;
		fill(1); // prime the pump
	}

	@Override
	/**
	 * Returns the token at absolute index {@code i} when it is still in the window.
	 * @param i absolute token index
	 * @return the token
	 * @throws IndexOutOfBoundsException when {@code i} is outside the window
	 */
	public Token get(int i) {
		int bufferStartIndex = getBufferStartIndex();
		if (i < bufferStartIndex || i >= bufferStartIndex + n) {
			throw new IndexOutOfBoundsException("get("+i+") outside buffer: "+
			                    bufferStartIndex+".."+(bufferStartIndex+n));
		}
		return tokens[i - bufferStartIndex];
	}

	@Override
	/**
	 * Returns the token at lookahead {@code i}. {@code -1} returns {@link #lastToken}.
	 * @param i lookahead offset
	 * @return the token
	 * @throws IndexOutOfBoundsException when {@code i} addresses a negative buffer slot
	 */
	public Token LT(int i) {
		if ( i==-1 ) {
			return lastToken;
		}

		sync(i);
        int index = p + i - 1;
        if ( index < 0 ) {
			throw new IndexOutOfBoundsException("LT("+i+") gives negative index");
		}

		if ( index >= n ) {
			assert n > 0 && tokens[n-1].getType() == Token.EOF;
			return tokens[n-1];
		}

		return tokens[index];
	}

	@Override
	/**
	 * Returns the type of {@link #LT(int)}.
	 * @param i lookahead offset
	 * @return the token type
	 */
	public int LA(int i) {
		return LT(i).getType();
	}

	@Override
	/**
	 * Returns {@link #tokenSource}.
	 * @return the token source
	 */
	public TokenSource getTokenSource() {
		return tokenSource;
	}

	@NotNull
	@Override
	/**
	 * Returns an empty string. This stream does not retain the whole input.
	 * @return an empty string
	 */
	public String getText() {
		return "";
	}

	@NotNull
	@Override
	/**
	 * Returns the text of {@code ctx}'s source interval when that interval is still buffered.
	 * @param ctx context whose source interval is rendered
	 * @return the concatenated token text
	 */
	public String getText(RuleContext ctx) {
		return getText(ctx.getSourceInterval());
	}

	@NotNull
	@Override
	/**
	 * Returns the text from {@code start} through {@code stop} when both are tokens.
	 * @param start first symbol
	 * @param stop last symbol
	 * @return the concatenated token text
	 * @throws UnsupportedOperationException when either symbol is not a {@link Token}
	 */
	public String getText(Object start, Object stop) {
		if (start instanceof Token && stop instanceof Token) {
			return getText(Interval.of(((Token)start).getTokenIndex(), ((Token)stop).getTokenIndex()));
		}

		throw new UnsupportedOperationException("The specified start and stop symbols are not supported.");
	}

	@Override
	/**
	 * Advances one token. With no active mark at the end of the window, the buffer is flushed.
	 * @throws IllegalStateException when the next token is EOF
	 */
	public void consume() {
		if (LA(1) == Token.EOF) {
			throw new IllegalStateException("cannot consume EOF");
		}

		// buf always has at least tokens[p==0] in this method due to ctor
		lastToken = tokens[p];   // track last token for LT(-1)

		// if we're at last token and no markers, opportunity to flush buffer
		if ( p == n-1 && numMarkers==0 ) {
			int oldN = n;
			n = 0;
			p = -1; // p++ will leave this at 0
			lastTokenBufferStart = lastToken;
			// Drop references to flushed tokens (or the oversized array) so
			// they do not stay reachable after the parser moves on.
			if (tokens.length > Math.max(SHRINK_THRESHOLD, initialBufferSize)) {
				tokens = new Token[initialBufferSize];
			}
			else {
				clearSlots(0, oldN);
			}
		}

		p++;
		currentTokenIndex++;
		sync(1);
	}

	/** Make sure we have 'need' elements from current position {@link #p p}. Last valid
	 *  {@code p} index is {@code tokens.length-1}.  {@code p+need-1} is the tokens index 'need' elements
	 *  ahead.  If we need 1 element, {@code (p+1-1)==p} must be less than {@code tokens.length}.
	 * @param want number of tokens that must be available from {@link #p}
	 */
	protected void sync(int want) {
		int need = (p+want-1) - n + 1; // how many more elements we need?
		if ( need > 0 ) {
			fill(need);
		}
	}

	/**
	 * Add {@code n} elements to the buffer. Returns the number of tokens
	 * actually added to the buffer. If the return value is less than {@code n},
	 * then EOF was reached before {@code n} tokens could be added.
	 * @param n number of tokens requested
	 * @return the number of tokens added
	 */
	protected int fill(int n) {
		for (int i=0; i<n; i++) {
			if (this.n > 0 && tokens[this.n-1].getType() == Token.EOF) {
				return i;
			}

			Token t = tokenSource.nextToken();
			add(t);
		}

		return n;
	}

	/**
	 * Appends {@code t}, growing the window when it is full.
	 * A {@link WritableToken} receives the absolute index of the new slot.
	 * @param t token to store
	 */
	protected void add(@NotNull Token t) {
		if ( n>=tokens.length ) {
			tokens = Arrays.copyOf(tokens, UnbufferedCharStream.growBufferLength(tokens.length, n + 1));
		}

		if (t instanceof WritableToken) {
			((WritableToken)t).setTokenIndex(getBufferStartIndex() + n);
		}

		tokens[n++] = t;
	}

	/**
	 * Return a marker that we can release later.
	 *
	 * <p>The specific marker value used for this class allows for some level of
	 * protection against misuse where {@code seek()} is called on a mark or
	 * {@code release()} is called in the wrong order.</p>
	 * @return a negative marker that must be released in reverse order
	 */
	@Override
	public int mark() {
		if (numMarkers == 0) {
			lastTokenBufferStart = lastToken;
		}

		int mark = -numMarkers - 1;
		numMarkers++;
		return mark;
	}

	@Override
	/**
	 * Releases {@code marker}. The last release shifts the live tail to the start of the window.
	 * @param marker marker returned by {@link #mark()}
	 * @throws IllegalStateException when {@code marker} is not the most recent mark
	 */
	public void release(int marker) {
		int expectedMark = -numMarkers;
		if ( marker!=expectedMark ) {
			throw new IllegalStateException("release() called with an invalid marker.");
		}

		numMarkers--;
		if ( numMarkers==0 ) { // can we release buffer?
			int oldN = n;
			int newN = oldN - p;
			if (newN <= initialBufferSize && tokens.length > Math.max(SHRINK_THRESHOLD, initialBufferSize)) {
				// Shrink the oversized window while shifting the live tail.
				Token[] shrunk = new Token[initialBufferSize];
				System.arraycopy(tokens, p, shrunk, 0, newN);
				tokens = shrunk;
				n = newN;
				p = 0;
			}
			else if (p > 0) {
				// Copy tokens[p]..tokens[n-1] to tokens[0]..tokens[(n-1)-p], reset ptrs
				// p is last valid token; move nothing if p==n as we have no valid char
				System.arraycopy(tokens, p, tokens, 0, newN); // shift n-p tokens from p to 0
				clearSlots(newN, oldN);
				n = newN;
				p = 0;
			}

			lastTokenBufferStart = lastToken;
		}
	}

	/**
	 * Nulls the vacated slots {@code tokens[from..to-1]}, using a single
	 * store for the common one-slot streaming case.
	 */
	private void clearSlots(int from, int to) {
		if (to - from == 1) {
			tokens[from] = null;
		}
		else {
			Arrays.fill(tokens, from, to, null);
		}
	}

	@Override
	/**
	 * Returns the absolute index of the token about to be read.
	 * @return {@link #currentTokenIndex}
	 */
	public int index() {
		return currentTokenIndex;
	}

	@Override
	/**
	 * Moves the cursor to absolute index {@code index} when that token is still buffered.
	 * @param index absolute token index
	 * @throws IllegalArgumentException when {@code index} is before the window
	 * @throws UnsupportedOperationException when {@code index} is past the buffered tokens
	 */
	public void seek(int index) { // seek to absolute index
		if (index == currentTokenIndex) {
			return;
		}

		if (index > currentTokenIndex) {
			sync(index - currentTokenIndex);
			index = Math.min(index, getBufferStartIndex() + n - 1);
		}

		int bufferStartIndex = getBufferStartIndex();
		int i = index - bufferStartIndex;
		if ( i < 0 ) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		else if (i >= n) {
			throw new UnsupportedOperationException("seek to index outside buffer: "+
													index+" not in "+ bufferStartIndex +".."+(bufferStartIndex +n));
		}

		p = i;
		currentTokenIndex = index;
		if (p == 0) {
			lastToken = lastTokenBufferStart;
		}
		else {
			lastToken = tokens[p-1];
		}
	}

	@Override
	/**
	 * This stream does not know the total number of tokens.
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	public int size() {
		throw new UnsupportedOperationException("Unbuffered stream cannot know its size");
	}

	@Override
	/**
	 * Returns the source name of {@link #tokenSource}.
	 * @return that name
	 */
	public String getSourceName() {
		return tokenSource.getSourceName();
	}

	@NotNull
	@Override
	/**
	 * Returns the text of {@code interval} when it lies entirely in the current window.
	 * @param interval absolute token indexes
	 * @return the concatenated token text, stopping at EOF
	 * @throws UnsupportedOperationException when {@code interval} is outside the window
	 */
	public String getText(Interval interval) {
		int bufferStartIndex = getBufferStartIndex();
		// Window is the filled count, not the array capacity. Slack slots are null.
		int bufferStopIndex = bufferStartIndex + n - 1;

		int start = interval.a;
		int stop = interval.b;
		if (start < bufferStartIndex || stop > bufferStopIndex) {
			throw new UnsupportedOperationException("interval "+interval+" not in token buffer window: "+
													bufferStartIndex+".."+bufferStopIndex);
		}

		int a = start - bufferStartIndex;
		int b = stop - bufferStartIndex;

		StringBuilder buf = new StringBuilder();
		for (int i = a; i <= b; i++) {
			Token t = tokens[i];
			if (t.getType() == Token.EOF) {
				break;
			}
			buf.append(t.getText());
		}

		return buf.toString();
	}

	/**
	 * Returns the absolute index of {@code tokens[0]}.
	 * @return {@link #currentTokenIndex} minus {@link #p}
	 */
	protected final int getBufferStartIndex() {
		return currentTokenIndex - p;
	}
}
