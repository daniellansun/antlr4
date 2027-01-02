/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.util.Objects;

/**
 * Wrapper for {@link ByteBuffer} / {@link CharBuffer} / {@link IntBuffer}.
 *
 * Because Java lacks generics on primitive types, these three types
 * do not share an interface, so we have to write one manually.
 */
public class CodePointBuffer {
	/**
	 * Which primitive buffer this wrapper stores.
	 */
	public enum Type {
		/**
		 * The buffer stores bytes.
		 */
		BYTE,
		/**
		 * The buffer stores UTF-16 chars.
		 */
		CHAR,
		/**
		 * The buffer stores Unicode code points.
		 */
		INT
	}
	private final Type type;
	private final ByteBuffer byteBuffer;
	private final CharBuffer charBuffer;
	private final IntBuffer intBuffer;

	private CodePointBuffer(Type type, ByteBuffer byteBuffer, CharBuffer charBuffer, IntBuffer intBuffer) {
		this.type = type;
		this.byteBuffer = byteBuffer;
		this.charBuffer = charBuffer;
		this.intBuffer = intBuffer;
	}

	/**
	 * Wraps {@code byteBuffer}.
	 * @param byteBuffer byte buffer to expose
	 * @return a buffer of type {@link Type#BYTE}
	 */
	public static CodePointBuffer withBytes(ByteBuffer byteBuffer) {
		return new CodePointBuffer(Type.BYTE, byteBuffer, null, null);
	}

	/**
	 * Wraps {@code charBuffer}.
	 * @param charBuffer char buffer to expose
	 * @return a buffer of type {@link Type#CHAR}
	 */
	public static CodePointBuffer withChars(CharBuffer charBuffer) {
		return new CodePointBuffer(Type.CHAR, null, charBuffer, null);
	}

	/**
	 * Wraps {@code intBuffer}.
	 * @param intBuffer int buffer to expose
	 * @return a buffer of type {@link Type#INT}
	 */
	public static CodePointBuffer withInts(IntBuffer intBuffer) {
		return new CodePointBuffer(Type.INT, null, null, intBuffer);
	}

	/**
	 * Returns the position of the wrapped buffer.
	 * @return the position
	 * @throws UnsupportedOperationException when the type is not byte, char, or int
	 */
	public int position() {
		switch (type) {
			case BYTE:
				return byteBuffer.position();
			case CHAR:
				return charBuffer.position();
			case INT:
				return intBuffer.position();
		}
		throw new UnsupportedOperationException("Not reached");
	}

	/**
	 * Sets the position of the wrapped buffer.
	 * @param newPosition position to store
	 */
	public void position(int newPosition) {
		switch (type) {
			case BYTE:
				byteBuffer.position(newPosition);
				break;
			case CHAR:
				charBuffer.position(newPosition);
				break;
			case INT:
				intBuffer.position(newPosition);
				break;
		}
	}

	/**
	 * Returns how many elements remain in the wrapped buffer.
	 * @return the remaining count
	 * @throws UnsupportedOperationException when the type is not byte, char, or int
	 */
	public int remaining() {
		switch (type) {
			case BYTE:
				return byteBuffer.remaining();
			case CHAR:
				return charBuffer.remaining();
			case INT:
				return intBuffer.remaining();
		}
		throw new UnsupportedOperationException("Not reached");
	}

	/**
	 * Returns the element at absolute {@code offset} in the wrapped buffer.
	 * @param offset absolute index
	 * @return the element, widened to {@code int}
	 * @throws UnsupportedOperationException when the type is not byte, char, or int
	 */
	public int get(int offset) {
		switch (type) {
			case BYTE:
				return byteBuffer.get(offset);
			case CHAR:
				return charBuffer.get(offset);
			case INT:
				return intBuffer.get(offset);
		}
		throw new UnsupportedOperationException("Not reached");
	}

	Type getType() {
		return type;
	}

	int arrayOffset() {
		switch (type) {
			case BYTE:
				return byteBuffer.arrayOffset();
			case CHAR:
				return charBuffer.arrayOffset();
			case INT:
				return intBuffer.arrayOffset();
		}
		throw new UnsupportedOperationException("Not reached");
	}

	byte[] byteArray() {
		assert type == Type.BYTE;
		return byteBuffer.array();
	}

	char[] charArray() {
		assert type == Type.CHAR;
		return charBuffer.array();
	}

	int[] intArray() {
		assert type == Type.INT;
		return intBuffer.array();
	}

	/**
	 * Returns a builder that starts as a byte buffer of {@code initialBufferSize}.
	 * @param initialBufferSize starting capacity
	 * @return the builder
	 */
	public static Builder builder(int initialBufferSize) {
		return new Builder(initialBufferSize);
	}

	/**
	 * Grows a byte, char, or int buffer and flips it into a {@link CodePointBuffer}.
	 */
	public static class Builder {
		static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;
		static final int SOFT_DOUBLE_LIMIT = 1 << 20;
		private static final int MIN_GROWN_CAPACITY = 16;

		private Type type;
		private ByteBuffer byteBuffer;
		private CharBuffer charBuffer;
		private IntBuffer intBuffer;
		private int prevHighSurrogate;
		int utf8Pending;
		private byte[] directScratch;

		private Builder(int initialBufferSize) {
			type = Type.BYTE;
			byteBuffer = ByteBuffer.allocate(initialBufferSize);
			charBuffer = null;
			intBuffer = null;
			prevHighSurrogate = -1;
		}

		private Builder(byte[] asciiPrefix, int validLength) {
			type = Type.BYTE;
			byteBuffer = ByteBuffer.wrap(asciiPrefix);
			byteBuffer.position(validLength);
			charBuffer = null;
			intBuffer = null;
			prevHighSurrogate = -1;
		}

		private Builder(CharBuffer charBuffer) {
			type = Type.CHAR;
			this.byteBuffer = null;
			this.charBuffer = charBuffer;
			this.intBuffer = null;
			prevHighSurrogate = -1;
		}

		private Builder(IntBuffer intBuffer) {
			type = Type.INT;
			this.byteBuffer = null;
			this.charBuffer = null;
			this.intBuffer = intBuffer;
			prevHighSurrogate = -1;
		}

		/**
		 * Package-private factory adopting an already-populated ASCII prefix
		 * array ({@code asciiPrefix[0..validLength)}) with zero copy when
		 * {@link CharStreams} transitions from direct ASCII draining to
		 * streaming {@link java.nio.charset.CharsetDecoder} decoding.
		 */
		static Builder fromAsciiPrefix(byte[] asciiPrefix, int validLength) {
			return new Builder(asciiPrefix, validLength);
		}

		static Builder fromAsciiPrefixCopy(byte[] src, int srcOff, int asciiLen, int totalCap) {
			int cap = Math.max(asciiLen, totalCap);
			byte[] copy = new byte[cap];
			if (asciiLen > 0) {
				System.arraycopy(src, srcOff, copy, 0, asciiLen);
			}
			return new Builder(copy, asciiLen);
		}

		static Builder fromAsciiPrefixAsChar(byte[] src, int srcOff, int asciiLen, int totalCap) {
			int cap = Math.max(asciiLen, totalCap);
			CharBuffer cb = CharBuffer.allocate(cap);
			if (asciiLen > 0) {
				char[] dst = cb.array();
				for (int i = 0; i < asciiLen; i++) {
					dst[i] = (char) src[srcOff + i];
				}
				cb.position(asciiLen);
			}
			return new Builder(cb);
		}

		static Builder fromAsciiPrefixAsInt(byte[] src, int srcOff, int asciiLen, int totalCap) {
			int cap = Math.max(asciiLen, totalCap);
			IntBuffer ib = IntBuffer.allocate(cap);
			if (asciiLen > 0) {
				int[] dst = ib.array();
				for (int i = 0; i < asciiLen; i++) {
					dst[i] = src[srcOff + i];
				}
				ib.position(asciiLen);
			}
			return new Builder(ib);
		}

		Type getType() {
			return type;
		}

		ByteBuffer getByteBuffer() {
			return byteBuffer;
		}

		CharBuffer getCharBuffer() {
			return charBuffer;
		}

		IntBuffer getIntBuffer() {
			return intBuffer;
		}

		byte[] acquireDirectScratch(int needed) {
			int want = Math.min(needed, CodePointUtf8ChunkDecoder.DIRECT_CHUNK_SIZE);
			byte[] s = directScratch;
			if (s == null || s.length < want) {
				int grown = s == null ? want : Math.min(CodePointUtf8ChunkDecoder.DIRECT_CHUNK_SIZE, s.length << 1);
				s = new byte[Math.max(want, grown)];
				directScratch = s;
			}
			return s;
		}

		/**
		 * Flips the active buffer and returns it. Any pending incomplete UTF-8
		 * sequence (via {@link #appendUtf8(ByteBuffer)}) or trailing high
		 * surrogate is flushed first.
		 *
		 * @return the finished buffer
		 */
		public CodePointBuffer build() {
			finishUtf8();
			flushPendingHighSurrogate();
			switch (type) {
				case BYTE:
					byteBuffer.flip();
					break;
				case CHAR:
					charBuffer.flip();
					break;
				case INT:
					intBuffer.flip();
					break;
			}
			return new CodePointBuffer(type, byteBuffer, charBuffer, intBuffer);
		}

		private void flushPendingHighSurrogate() {
			if (prevHighSurrogate != -1 && type == Type.INT) {
				ensureRemaining(1);
				intBuffer.put(prevHighSurrogate & 0xFFFF);
				prevHighSurrogate = -1;
			}
		}

		static int computeNewCapacity(int currentCapacity, int currentPosition, int remainingNeeded) {
			long minCapacity = (long) currentPosition + (long) remainingNeeded;
			if (minCapacity > MAX_ARRAY_SIZE) {
				throw new OutOfMemoryError("CodePointBuffer capacity overflow: " + minCapacity);
			}
			long grown = currentCapacity < SOFT_DOUBLE_LIMIT
				? ((long) currentCapacity << 1)
				: (long) currentCapacity + (long) (currentCapacity >>> 1);
			if (grown < MIN_GROWN_CAPACITY) {
				grown = MIN_GROWN_CAPACITY;
			}
			long target = Math.max(minCapacity, grown);
			return (int) Math.min(target, (long) MAX_ARRAY_SIZE);
		}

		static int computeUpgradeCapacity(int remaining, int toAppend, int minCapacity) {
			long needed = (long) remaining + (long) toAppend;
			if (needed > MAX_ARRAY_SIZE) {
				throw new OutOfMemoryError("CodePointBuffer capacity overflow: " + needed);
			}
			long target = Math.max(needed, (long) minCapacity);
			return (int) Math.min(target, (long) MAX_ARRAY_SIZE);
		}

		/**
		 * Grows the active buffer until at least {@code remainingNeeded} elements can be appended.
		 * A non-positive request does nothing.
		 * @param remainingNeeded free slots required
		 * @throws OutOfMemoryError when the required capacity exceeds the array limit
		 */
		public void ensureRemaining(int remainingNeeded) {
			if (remainingNeeded <= 0) {
				return;
			}
			switch (type) {
				case BYTE:
					if (byteBuffer.remaining() < remainingNeeded) {
						ByteBuffer newBuffer = ByteBuffer.allocate(
							computeNewCapacity(byteBuffer.capacity(), byteBuffer.position(), remainingNeeded));
						byteBuffer.flip();
						newBuffer.put(byteBuffer);
						byteBuffer = newBuffer;
					}
					break;
				case CHAR:
					if (charBuffer.remaining() < remainingNeeded) {
						CharBuffer newBuffer = CharBuffer.allocate(
							computeNewCapacity(charBuffer.capacity(), charBuffer.position(), remainingNeeded));
						charBuffer.flip();
						newBuffer.put(charBuffer);
						charBuffer = newBuffer;
					}
					break;
				case INT:
					if (intBuffer.remaining() < remainingNeeded) {
						IntBuffer newBuffer = IntBuffer.allocate(
							computeNewCapacity(intBuffer.capacity(), intBuffer.position(), remainingNeeded));
						intBuffer.flip();
						newBuffer.put(intBuffer);
						intBuffer = newBuffer;
					}
					break;
			}
		}

		private void prepareUtf16Append(int remainingNeeded) {
			finishUtf8();
			ensureRemaining(remainingNeeded);
		}

		/**
		 * Appends UTF-16 code units from {@code utf16In}.
		 *
		 * <p>Array-backed buffers use a specialized monomorphic {@code char[]} conversion
		 * path to allow the HotSpot C2 compiler to inline accesses and eliminate bounds checks
		 * on the tight conversion loop. Non-array and read-only buffers (such as
		 * {@link CharBuffer#wrap(CharSequence)}) fall back to a zero-copy {@link CharSequence}
		 * interface path without throwing {@link java.nio.ReadOnlyBufferException}.</p>
		 *
		 * <p>Each call is treated as a complete UTF-16 sequence: an unpaired high surrogate
		 * at the end of a call is written as a lone code unit and is not carried across calls.</p>
		 *
		 * @param utf16In input buffer containing UTF-16 code units to append
		 */
		public void append(CharBuffer utf16In) {
			int remaining = utf16In.remaining();
			prepareUtf16Append(remaining);
			if (utf16In.hasArray()) {
				char[] in = utf16In.array();
				int inOffset = utf16In.arrayOffset() + utf16In.position();
				int inLimit = utf16In.arrayOffset() + utf16In.limit();
				utf16In.position(utf16In.limit());
				appendArray(in, inOffset, inLimit, true);
			}
			else if (remaining > 0) {
				char[] tmp = new char[Math.min(remaining, 256)];
				int left = remaining;
				while (left > 0) {
					ensureRemaining(left + (prevHighSurrogate != -1 ? 1 : 0));
					int n = Math.min(left, tmp.length);
					utf16In.get(tmp, 0, n);
					left -= n;
					appendArray(tmp, 0, n, left == 0);
				}
			}
		}

		/**
		 * Appends UTF-16 code units directly from a {@link String}.
		 *
		 * <p>Package-private because the runtime's public string factory is
		 * {@link CharStreams#fromString(String)}.</p>
		 *
		 * @param utf16In input string containing UTF-16 code units to append
		 */
		void append(String utf16In) {
			int len = utf16In.length();
			prepareUtf16Append(len);
			if (len == 0) {
				return;
			}
			char[] tmp = new char[Math.min(len, 256)];
			for (int off = 0; off < len; ) {
				ensureRemaining((len - off) + (prevHighSurrogate != -1 ? 1 : 0));
				int n = Math.min(len - off, tmp.length);
				utf16In.getChars(off, off + n, tmp, 0);
				off += n;
				appendArray(tmp, 0, n, off == len);
			}
		}

		/**
		 * Appends a streaming UTF-16 chunk directly from a {@code char[]} slice,
		 * carrying any trailing high surrogate into the next chunk (or flushing
		 * it inside {@link #build()}) so supplementary code points split across
		 * {@link java.io.Reader} or {@link java.nio.charset.CharsetDecoder}
		 * buffers are never corrupted into lone surrogates.
		 */
		void appendChunk(char[] in, int offset, int length) {
			prepareUtf16Append(length > 0 ? length + (prevHighSurrogate != -1 ? 1 : 0) : 0);
			if (length <= 0) {
				return;
			}
			appendArray(in, offset, offset + length, false);
		}

		/**
		 * Incrementally decodes and appends UTF-8 bytes from {@code utf8In}
		 * without blocking, advancing {@code utf8In.position()} to
		 * {@code utf8In.limit()}.
		 *
		 * <p>Supports heap, sliced, read-only, and direct off-heap
		 * {@link ByteBuffer} instances. Multi-byte UTF-8 sequences split across
		 * chunk boundaries (including 1-byte chunks) are carried seamlessly
		 * into subsequent calls; call {@link #finishUtf8()} or {@link #build()}
		 * at end-of-stream to flush any truncated trailing sequence as
		 * {@code U+FFFD}. Pure-ASCII and Latin-1 ({@code U+0000..U+00FF}) code
		 * points remain in compact {@link Type#BYTE} storage, upgrading to
		 * {@link Type#CHAR} or {@link Type#INT} only when higher code points
		 * appear.</p>
		 *
		 * @param utf8In non-null buffer supplying the next UTF-8 byte chunk
		 * @throws NullPointerException if {@code utf8In} is {@code null}
		 * @throws OutOfMemoryError if appending exceeds the maximum buffer size
		 * @since 4.13.2.25
		 */
		public void appendUtf8(ByteBuffer utf8In) {
			Objects.requireNonNull(utf8In, "utf8In");
			flushPendingHighSurrogate();
			CodePointUtf8ChunkDecoder.appendUtf8(this, utf8In);
		}

		/**
		 * Flushes any incomplete trailing UTF-8 byte sequence accumulated by
		 * {@link #appendUtf8(ByteBuffer)} as a single {@code U+FFFD}
		 * replacement character and resets the UTF-8 chunk decoder state.
		 *
		 * <p>Idempotent when no partial UTF-8 sequence is pending; invoked
		 * automatically by {@link #build()}.</p>
		 *
		 * @since 4.13.2.25
		 */
		public void finishUtf8() {
			CodePointUtf8ChunkDecoder.finishUtf8(this);
		}

		void appendAsciiToByteBuffer(byte[] src, int off, int len) {
			ByteBuffer bb = byteBuffer;
			if (bb.remaining() < len) {
				ensureRemaining(len);
				bb = byteBuffer;
			}
			System.arraycopy(src, off, bb.array(), bb.arrayOffset() + bb.position(), len);
			bb.position(bb.position() + len);
		}

		void appendAsciiBytes(byte[] src, int off, int len) {
			if (len <= 0) {
				return;
			}
			ensureRemaining(len);
			switch (type) {
				case BYTE: {
					byte[] dst = byteBuffer.array();
					int dstOff = byteBuffer.arrayOffset() + byteBuffer.position();
					System.arraycopy(src, off, dst, dstOff, len);
					byteBuffer.position(byteBuffer.position() + len);
					break;
				}
				case CHAR: {
					char[] dst = charBuffer.array();
					int dstOff = charBuffer.arrayOffset() + charBuffer.position();
					for (int i = 0; i < len; i++) {
						dst[dstOff + i] = (char) (src[off + i] & 0x7F);
					}
					charBuffer.position(charBuffer.position() + len);
					break;
				}
				case INT: {
					int[] dst = intBuffer.array();
					int dstOff = intBuffer.arrayOffset() + intBuffer.position();
					for (int i = 0; i < len; i++) {
						dst[dstOff + i] = src[off + i] & 0x7F;
					}
					intBuffer.position(intBuffer.position() + len);
					break;
				}
			}
		}

		void appendCodePoint(int cp) {
			switch (type) {
				case BYTE:
					if (cp <= 0xFF) {
						ensureRemaining(1);
						byteBuffer.put((byte) cp);
					}
					else if (cp <= 0xFFFF) {
						byteToCharBuffer(1);
						charBuffer.put((char) cp);
					}
					else {
						byteToIntBuffer(1);
						intBuffer.put(cp);
					}
					break;
				case CHAR:
					if (cp <= 0xFFFF) {
						ensureRemaining(1);
						charBuffer.put((char) cp);
					}
					else {
						charToIntBuffer(1);
						intBuffer.put(cp);
					}
					break;
				case INT:
					ensureRemaining(1);
					intBuffer.put(cp);
					break;
			}
		}

		private void appendArray(char[] in, int offset, int limit, boolean flushTrailing) {
			switch (type) {
				case BYTE:
					appendArrayByte(in, offset, limit, flushTrailing);
					break;
				case CHAR:
					appendArrayChar(in, offset, limit, flushTrailing);
					break;
				case INT:
					appendArrayInt(in, offset, limit, flushTrailing);
					break;
			}
		}

		// --- Monomorphic Direct char[] Array Conversion Paths ---

		private void appendArrayByte(char[] in, int start, int limit, boolean flushTrailing) {
			assert prevHighSurrogate == -1;

			byte[] outByte = byteBuffer.array();
			int outOffset = byteBuffer.arrayOffset() + byteBuffer.position();

			int inOffset = start;
			while (inOffset < limit) {
				char c = in[inOffset];
				if (c <= 0xFF) {
					outByte[outOffset++] = (byte) (c & 0xFF);
				}
				else {
					byteBuffer.position(outOffset - byteBuffer.arrayOffset());
					if (!Character.isHighSurrogate(c)) {
						byteToCharBuffer(limit - inOffset);
						appendArrayChar(in, inOffset, limit, flushTrailing);
					}
					else {
						byteToIntBuffer(limit - inOffset);
						appendArrayInt(in, inOffset, limit, flushTrailing);
					}
					return;
				}
				inOffset++;
			}

			byteBuffer.position(outOffset - byteBuffer.arrayOffset());
		}

		private void appendArrayChar(char[] in, int start, int limit, boolean flushTrailing) {
			assert prevHighSurrogate == -1;

			char[] outChar = charBuffer.array();
			int outOffset = charBuffer.arrayOffset() + charBuffer.position();

			int inOffset = start;
			while (inOffset < limit) {
				char c = in[inOffset];
				if (!Character.isHighSurrogate(c)) {
					outChar[outOffset++] = c;
				}
				else {
					charBuffer.position(outOffset - charBuffer.arrayOffset());
					charToIntBuffer(limit - inOffset);
					appendArrayInt(in, inOffset, limit, flushTrailing);
					return;
				}
				inOffset++;
			}

			charBuffer.position(outOffset - charBuffer.arrayOffset());
		}

		private void appendArrayInt(char[] in, int start, int limit, boolean flushTrailing) {
			int[] outInt = intBuffer.array();
			int outOffset = intBuffer.arrayOffset() + intBuffer.position();

			int inOffset = start;
			while (inOffset < limit) {
				char c = in[inOffset++];
				if (prevHighSurrogate != -1) {
					if (Character.isLowSurrogate(c)) {
						outInt[outOffset++] = Character.toCodePoint((char) prevHighSurrogate, c);
						prevHighSurrogate = -1;
					}
					else {
						outInt[outOffset++] = prevHighSurrogate;
						if (Character.isHighSurrogate(c)) {
							prevHighSurrogate = c & 0xFFFF;
						}
						else {
							outInt[outOffset++] = c & 0xFFFF;
							prevHighSurrogate = -1;
						}
					}
				}
				else if (Character.isHighSurrogate(c)) {
					prevHighSurrogate = c & 0xFFFF;
				}
				else {
					outInt[outOffset++] = c & 0xFFFF;
				}
			}

			if (flushTrailing && prevHighSurrogate != -1) {
				outInt[outOffset++] = prevHighSurrogate & 0xFFFF;
				prevHighSurrogate = -1;
			}

			intBuffer.position(outOffset - intBuffer.arrayOffset());
		}

		// --- Compact Storage Upgrade Buffer Growth Helpers ---

		void upgradeByteToChar(int toAppend) {
			byteToCharBuffer(toAppend);
		}

		void upgradeByteToInt(int toAppend) {
			byteToIntBuffer(toAppend);
		}

		void upgradeCharToInt(int toAppend) {
			charToIntBuffer(toAppend);
		}

		private void byteToCharBuffer(int toAppend) {
			int rem = byteBuffer.position();
			// CharBuffers hold twice as much per unit as ByteBuffers, so start with half the capacity.
			// Allocate strictly before flip() so OOM leaves byteBuffer uncorrupted in write mode.
			CharBuffer newBuffer = CharBuffer.allocate(computeUpgradeCapacity(rem, toAppend, byteBuffer.capacity() >>> 1));
			byteBuffer.flip();
			byte[] src = byteBuffer.array();
			int srcOff = byteBuffer.arrayOffset() + byteBuffer.position();
			char[] dst = newBuffer.array();
			for (int i = 0; i < rem; i++) {
				dst[i] = (char) (src[srcOff + i] & 0xFF);
			}
			newBuffer.position(rem);
			type = Type.CHAR;
			byteBuffer = null;
			charBuffer = newBuffer;
		}

		private void byteToIntBuffer(int toAppend) {
			int rem = byteBuffer.position();
			// IntBuffers hold four times as much per unit as ByteBuffers, so start with one quarter the capacity.
			// Allocate strictly before flip() so OOM leaves byteBuffer uncorrupted in write mode.
			IntBuffer newBuffer = IntBuffer.allocate(computeUpgradeCapacity(rem, toAppend, byteBuffer.capacity() >>> 2));
			byteBuffer.flip();
			byte[] src = byteBuffer.array();
			int srcOff = byteBuffer.arrayOffset() + byteBuffer.position();
			int[] dst = newBuffer.array();
			for (int i = 0; i < rem; i++) {
				dst[i] = src[srcOff + i] & 0xFF;
			}
			newBuffer.position(rem);
			type = Type.INT;
			byteBuffer = null;
			intBuffer = newBuffer;
		}

		private void charToIntBuffer(int toAppend) {
			int rem = charBuffer.position();
			// IntBuffers hold two times as much per unit as CharBuffers, so start with one half the capacity.
			// Allocate strictly before flip() so OOM leaves charBuffer uncorrupted in write mode.
			IntBuffer newBuffer = IntBuffer.allocate(computeUpgradeCapacity(rem, toAppend, charBuffer.capacity() >>> 1));
			charBuffer.flip();
			char[] src = charBuffer.array();
			int srcOff = charBuffer.arrayOffset() + charBuffer.position();
			int[] dst = newBuffer.array();
			for (int i = 0; i < rem; i++) {
				dst[i] = src[srcOff + i] & 0xFFFF;
			}
			newBuffer.position(rem);
			type = Type.INT;
			charBuffer = null;
			intBuffer = newBuffer;
		}
	}
}
