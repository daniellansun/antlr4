/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.Arrays;

/** Do not buffer up the entire char stream. It does keep a small buffer
 *  for efficiency and also buffers while a mark exists (set by the
 *  lookahead prediction in parser). "Unbuffered" here refers to fact
 *  that it doesn't buffer all data, not that's it's on demand loading of char.
 */
public class UnbufferedCharStream implements UnicodeCharStream, CharStream {
	private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

	/** Computes overflow-safe 1.5x growth clamped to {@link #MAX_ARRAY_SIZE}. */
	static int growBufferLength(int currentLength, int minRequired) {
		if (minRequired < 0 || minRequired > MAX_ARRAY_SIZE) {
			throw new OutOfMemoryError("Buffer capacity overflow");
		}
		long grown = (long) currentLength + (long) (currentLength >>> 1);
		if (grown < minRequired) {
			grown = minRequired;
		}
		if (grown > MAX_ARRAY_SIZE) {
			grown = MAX_ARRAY_SIZE;
		}
		return (int) grown;
	}
	/**
	 * A moving window buffer of the data being scanned. While there's a marker,
	 * we keep adding to buffer. Otherwise, {@link #consume consume()} resets so
	 * we start filling at index 0 again.
	 */
   	protected char[] data;

	/**
	 * The number of characters currently in {@link #data data}.
	 *
	 * <p>This is not the buffer capacity, that's {@code data.length}.</p>
	 */
   	protected int n;

	/**
	 * 0..n-1 index into {@link #data data} of next character.
	 *
	 * <p>The {@code LA(1)} character is {@code data[p]}. If {@code p == n}, we are
	 * out of buffered characters.</p>
	 */
   	protected int p=0;

	/**
	 * Count up with {@link #mark mark()} and down with
	 * {@link #release release()}. When we {@code release()} the last mark,
	 * {@code numMarkers} reaches 0 and we reset the buffer. Copy
	 * {@code data[p]..data[n-1]} to {@code data[0]..data[(n-1)-p]}.
	 */
	protected int numMarkers = 0;

	/**
	 * This is the {@code LA(-1)} character for the current position.
	 */
	protected int lastChar = -1;

	/**
	 * When {@code numMarkers > 0}, this is the {@code LA(-1)} character for the
	 * first character in {@link #data data}. Otherwise, this is unspecified.
	 */
	protected int lastCharBufferStart;

	/**
	 * Absolute character index. It's the index of the character about to be
	 * read via {@code LA(1)}. Goes from 0 to the number of characters in the
	 * entire stream, although the stream size is unknown before the end is
	 * reached.
	 */
    protected int currentCharIndex = 0;

	/**
	 * Reader that supplies characters for {@link #nextChar()}.
	 */
    protected Reader input;

	/**
	 * Set when {@link #nextChar()} returns EOF. The historical buffer still
	 * stores that EOF as {@code (char) -1} ({@code U+FFFF}) so existing
	 * window walks keep their layout. {@link #LA} treats {@code U+FFFF} as
	 * EOF only when it is that trailing sentinel. A real {@code U+FFFF}
	 * earlier in the buffer is returned as itself.
	 */
	protected boolean hitEOF;

	/**
	 * Name of this character stream. An empty or missing name is reported as
	 * {@link IntStream#UNKNOWN_SOURCE_NAME}.
	 */
	public String name;

	/**
	 * Creates a stream with a 256-character window and no reader.
	 * Subclasses that supply characters themselves use this constructor.
	 */
	public UnbufferedCharStream() {
		this(256);
	}

	/**
	 * Creates a stream with a window of {@code bufferSize} characters and no reader.
	 * Subclasses that supply characters themselves use this constructor.
	 *
	 * @param bufferSize initial length of {@link #data}
	 */
	public UnbufferedCharStream(int bufferSize) {
		n = 0;
		data = new char[bufferSize];
	}

	/**
	 * Creates a stream that decodes {@code input} with the platform default charset
	 * into a 256-character window and reads the first character.
	 *
	 * @param input source byte stream
	 */
	public UnbufferedCharStream(InputStream input) {
		this(input, 256);
	}

	/**
	 * Creates a stream that reads {@code input} into a 256-character window
	 * and fetches the first character.
	 *
	 * @param input source reader
	 */
	public UnbufferedCharStream(Reader input) {
		this(input, 256);
	}

	/**
	 * Creates a stream that decodes {@code input} with the platform default charset
	 * into a window of {@code bufferSize} characters and reads the first character.
	 *
	 * @param input source byte stream
	 * @param bufferSize initial character buffer size
	 */
	public UnbufferedCharStream(InputStream input, int bufferSize) {
		this(bufferSize);
		this.input = new InputStreamReader(input);
		fill(1); // prime
	}

	/**
	 * Constructs an unbuffered character stream reading from {@code input}
	 * using the specified {@link java.nio.charset.Charset}.
	 *
	 * <p>Note: this constructor eagerly primes the buffer via blocking stream
	 * I/O ({@code fill(1)}). Non-blocking/reactive event-loop callers should
	 * prefer {@link CharStreams#fromString(String)} or {@link CodePointBuffer}.
	 * Closing {@code input} remains the caller's responsibility.</p>
	 *
	 * @param input source byte stream
	 * @param bufferSize initial character buffer size
	 * @param charset character set used to decode {@code input}
	 * @throws NullPointerException if {@code charset} is {@code null}
	 * @since 4.13.2.25
	 */
	public UnbufferedCharStream(InputStream input, int bufferSize, java.nio.charset.Charset charset) {
		this(bufferSize);
		this.input = new InputStreamReader(input, java.util.Objects.requireNonNull(charset, "charset"));
		fill(1); // prime
	}

	/**
	 * Creates a stream that reads {@code input} into a window of {@code bufferSize}
	 * characters and fetches the first character.
	 *
	 * @param input source reader
	 * @param bufferSize initial character buffer size
	 */
	public UnbufferedCharStream(Reader input, int bufferSize) {
		this(bufferSize);
		this.input = input;
		fill(1); // prime
	}

	/**
	 * Consumes the current character and loads the next one.
	 * The window is reset when no mark is outstanding and the cursor is on the last buffered character.
	 *
	 * @throws IllegalStateException when the current character is EOF
	 */
	@Override
	public void consume() {
		if (LA(1) == IntStream.EOF) {
			throw new IllegalStateException("cannot consume EOF");
		}

		// buf always has at least data[p==0] in this method due to ctor
		lastChar = data[p];   // track last char for LA(-1)

		if (p == n-1 && numMarkers==0) {
			n = 0;
			p = -1; // p++ will leave this at 0
			lastCharBufferStart = lastChar;
		}

		p++;
		currentCharIndex++;
		sync(1);
	}

	/**
	 * Make sure we have 'need' elements from current position {@link #p p}.
	 * Last valid {@code p} index is {@code data.length-1}. {@code p+need-1} is
	 * the char index 'need' elements ahead. If we need 1 element,
	 * {@code (p+1-1)==p} must be less than {@code data.length}.
	 *
	 * @param want number of characters required ahead of the current position, counting the current one
	 */
	protected void sync(int want) {
		int need = (p+want-1) - n + 1; // how many more elements we need?
		if ( need > 0 ) {
			fill(need);
		}
	}

	/**
	 * Add {@code n} characters to the buffer. Returns the number of characters
	 * actually added to the buffer. If the return value is less than {@code n},
	 * then EOF was reached before {@code n} characters could be added.
	 *
	 * @param n number of characters to try to add
	 * @return the number of characters added
	 * @throws RuntimeException when {@link #nextChar()} throws {@link java.io.IOException}
	 */
	protected int fill(int n) {
		for (int i=0; i<n; i++) {
			if (hitEOF) {
				return i;
			}

			try {
				int c = nextChar();
				if (c == IntStream.EOF) {
					hitEOF = true;
				}
				// Store EOF as the historical U+FFFF sentinel so buffer length
				// and seek clamping stay the same. LA distinguishes it.
				add(c);
			}
			catch (IOException ioe) {
				throw new RuntimeException(ioe);
			}
		}

		return n;
	}

	/**
	 * Override to provide different source of characters than
	 * {@link #input input}.
	 *
	 * @return the next character, or {@link IntStream#EOF}
	 * @throws IOException when the underlying reader fails
	 */
	protected int nextChar() throws IOException {
		return input.read();
	}

	/**
	 * Appends {@code c} to {@link #data}, growing the array when it is full.
	 * EOF is stored as {@code (char) -1}.
	 *
	 * @param c character to store
	 */
	protected void add(int c) {
		if ( n>=data.length ) {
			data = Arrays.copyOf(data, growBufferLength(data.length, n + 1));
        }
        data[n++] = (char)c;
    }

	/**
	 * Returns the character {@code i} positions ahead of the cursor.
	 * {@code LA(-1)} is {@link #lastChar}. A position before the window fails.
	 * A position at or past the buffered characters, including the trailing
	 * {@code U+FFFF} EOF sentinel, returns {@link IntStream#EOF}.
	 *
	 * @param i lookahead, where {@code 1} is the current character
	 * @return that character, or {@link IntStream#EOF}
	 * @throws IndexOutOfBoundsException when the computed buffer index is negative
	 */
    @Override
    public int LA(int i) {
		if ( i==-1 ) return lastChar; // special case
        sync(i);
        int index = p + i - 1;
        if ( index < 0 ) throw new IndexOutOfBoundsException();
		if ( index >= n ) return IntStream.EOF;
		char c = data[index];
		// Only the trailing sentinel means EOF. A real U+FFFF is data.
		if (hitEOF && index == n - 1 && c == (char)IntStream.EOF) return IntStream.EOF;
        return c;
    }

	/**
	 * Return a marker that we can release later.
	 *
	 * <p>The specific marker value used for this class allows for some level of
	 * protection against misuse where {@code seek()} is called on a mark or
	 * {@code release()} is called in the wrong order.</p>
	 *
	 * @return a negative marker that must be released in reverse order
	 */
    @Override
    public int mark() {
		if (numMarkers == 0) {
			lastCharBufferStart = lastChar;
		}

		int mark = -numMarkers - 1;
		numMarkers++;
		return mark;
    }

	/**
	 * Decrements the mark count. The last release shifts the live tail to the start of the window.
	 *
	 * @param marker marker returned by {@link #mark()}
	 * @throws IllegalStateException when {@code marker} is not the most recent mark
	 */
    @Override
    public void release(int marker) {
		int expectedMark = -numMarkers;
		if ( marker!=expectedMark ) {
			throw new IllegalStateException("release() called with an invalid marker.");
		}

		numMarkers--;
		if ( numMarkers==0 && p > 0 ) { // release buffer when we can, but don't do unnecessary work
			// Copy data[p]..data[n-1] to data[0]..data[(n-1)-p], reset ptrs
			// p is last valid char; move nothing if p==n as we have no valid char
			System.arraycopy(data, p, data, 0, n - p); // shift n-p char from p to 0
			n = n - p;
			p = 0;
			lastCharBufferStart = lastChar;
		}
    }

	/**
	 * Returns the absolute index of the character about to be read.
	 *
	 * @return {@link #currentCharIndex}
	 */
    @Override
    public int index() {
		return currentCharIndex;
    }

	/**
	 * Moves the cursor to absolute index {@code index} when that character is still buffered.
	 * An index past the current position is loaded first and then clamped to the last buffered character.
	 *
	 * @param index absolute character index
	 * @throws IllegalArgumentException when {@code index} is before the window
	 * @throws UnsupportedOperationException when {@code index} is outside the buffered characters
	 */
    @Override
    public void seek(int index) {
		if (index == currentCharIndex) {
			return;
		}

		if (index > currentCharIndex) {
			sync(index - currentCharIndex);
			index = Math.min(index, getBufferStartIndex() + n - 1);
		}

        // index == to bufferStartIndex should set p to 0
        int i = index - getBufferStartIndex();
        if ( i < 0 ) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		else if (i >= n) {
            throw new UnsupportedOperationException("seek to index outside buffer: "+
                    index+" not in "+getBufferStartIndex()+".."+(getBufferStartIndex()+n));
        }

		p = i;
		currentCharIndex = index;
		if (p == 0) {
			lastChar = lastCharBufferStart;
		}
		else {
			lastChar = data[p-1];
		}
    }

	/**
	 * This stream does not know the length of its source.
	 *
	 * @return unused; this method always throws
	 * @throws UnsupportedOperationException always
	 */
    @Override
    public int size() {
        throw new UnsupportedOperationException("Unbuffered stream cannot know its size");
    }

	/**
	 * Returns {@link #name}, or {@link IntStream#UNKNOWN_SOURCE_NAME} when that name is missing or empty.
	 *
	 * @return the source name
	 */
    @Override
    public String getSourceName() {
		if (name == null || name.isEmpty()) {
			return UNKNOWN_SOURCE_NAME;
		}

		return name;
	}

	/**
	 * Returns the characters in {@code interval} when that interval lies in the current window.
	 *
	 * @param interval absolute character indexes
	 * @return the text of that interval
	 * @throws IllegalArgumentException when {@code interval} is invalid or extends past the end of a finished stream
	 * @throws UnsupportedOperationException when {@code interval} is outside the window
	 */
	@Override
	public String getText(Interval interval) {
		if (interval.a < 0 || interval.b < interval.a - 1) {
			throw new IllegalArgumentException("invalid interval");
		}

		int bufferStartIndex = getBufferStartIndex();
		if (n > 0 && data[n - 1] == Character.MAX_VALUE && hitEOF) {
			if (interval.a + interval.length() > bufferStartIndex + n) {
				throw new IllegalArgumentException("the interval extends past the end of the stream");
			}
		}

		if (interval.a < bufferStartIndex || interval.b >= bufferStartIndex + n) {
			throw new UnsupportedOperationException("interval "+interval+" outside buffer: "+
			                    bufferStartIndex+".."+(bufferStartIndex+n-1));
		}
		// convert from absolute to local index
		int i = interval.a - bufferStartIndex;
		return new String(data, i, interval.length());
	}

	/**
	 * Returns the absolute index of {@code data[0]}.
	 *
	 * @return {@link #currentCharIndex} minus {@link #p}
	 */
	protected final int getBufferStartIndex() {
		return currentCharIndex - p;
	}

	/**
	 * Returns {@code false}. This stream exposes UTF-16 code units.
	 * {@inheritDoc}
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean supportsUnicodeCodePoints() {
		return false;
	}
}
