/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;

/**
 * Wrapper for {@link ByteBuffer} / {@link CharBuffer} / {@link IntBuffer}.
 *
 * Because Java lacks generics on primitive types, these three types
 * do not share an interface, so we have to write one manually.
 */
public class CodePointBuffer {
	public enum Type {
		BYTE,
		CHAR,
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

	public static CodePointBuffer withBytes(ByteBuffer byteBuffer) {
		return new CodePointBuffer(Type.BYTE, byteBuffer, null, null);
	}

	public static CodePointBuffer withChars(CharBuffer charBuffer) {
		return new CodePointBuffer(Type.CHAR, null, charBuffer, null);
	}

	public static CodePointBuffer withInts(IntBuffer intBuffer) {
		return new CodePointBuffer(Type.INT, null, null, intBuffer);
	}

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

	public static Builder builder(int initialBufferSize) {
		return new Builder(initialBufferSize);
	}

	public static class Builder {
		private Type type;
		private ByteBuffer byteBuffer;
		private CharBuffer charBuffer;
		private IntBuffer intBuffer;
		private int prevHighSurrogate;

		private Builder(int initialBufferSize) {
			type = Type.BYTE;
			byteBuffer = ByteBuffer.allocate(initialBufferSize);
			charBuffer = null;
			intBuffer = null;
			prevHighSurrogate = -1;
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

		public CodePointBuffer build() {
			if (prevHighSurrogate != -1 && type == Type.INT) {
				ensureRemaining(1);
				intBuffer.put(prevHighSurrogate & 0xFFFF);
				prevHighSurrogate = -1;
			}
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

		private static int roundUpToNextPowerOfTwo(int i) {
			if (i <= 1) {
				return 1;
			}
			int bits = 32 - Integer.numberOfLeadingZeros(i - 1);
			if (bits >= 31) {
				return Integer.MAX_VALUE;
			}
			return 1 << bits;
		}

		private static int computeNewCapacity(int currentCapacity, int remainingNeeded) {
			long needed = (long) currentCapacity + (long) remainingNeeded;
			if (needed > Integer.MAX_VALUE) {
				throw new OutOfMemoryError("CodePointBuffer capacity overflow: " + needed);
			}
			return roundUpToNextPowerOfTwo((int) needed);
		}

		public void ensureRemaining(int remainingNeeded) {
			if (remainingNeeded <= 0) {
				return;
			}
			switch (type) {
				case BYTE:
					if (byteBuffer.remaining() < remainingNeeded) {
						ByteBuffer newBuffer = ByteBuffer.allocate(computeNewCapacity(byteBuffer.capacity(), remainingNeeded));
						byteBuffer.flip();
						newBuffer.put(byteBuffer);
						byteBuffer = newBuffer;
					}
					break;
				case CHAR:
					if (charBuffer.remaining() < remainingNeeded) {
						CharBuffer newBuffer = CharBuffer.allocate(computeNewCapacity(charBuffer.capacity(), remainingNeeded));
						charBuffer.flip();
						newBuffer.put(charBuffer);
						charBuffer = newBuffer;
					}
					break;
				case INT:
					if (intBuffer.remaining() < remainingNeeded) {
						IntBuffer newBuffer = IntBuffer.allocate(computeNewCapacity(intBuffer.capacity(), remainingNeeded));
						intBuffer.flip();
						newBuffer.put(intBuffer);
						intBuffer = newBuffer;
					}
					break;
			}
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
			ensureRemaining(remaining);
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
			ensureRemaining(len);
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
		 * Appends UTF-16 code units directly from a {@code char[]} slice,
		 * avoiding {@link CharBuffer} wrapper allocation in
		 * {@link CharStreams#fromReader(java.io.Reader, String)}.
		 */
		void append(char[] in, int offset, int length) {
			ensureRemaining(length);
			appendArray(in, offset, offset + length, true);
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

		private void byteToCharBuffer(int toAppend) {
			byteBuffer.flip();
			// CharBuffers hold twice as much per unit as ByteBuffers, so start with half the capacity.
			CharBuffer newBuffer = CharBuffer.allocate(Math.max(byteBuffer.remaining() + toAppend, byteBuffer.capacity() / 2));
			while (byteBuffer.hasRemaining()) {
				newBuffer.put((char) (byteBuffer.get() & 0xFF));
			}
			type = Type.CHAR;
			byteBuffer = null;
			charBuffer = newBuffer;
		}

		private void byteToIntBuffer(int toAppend) {
			byteBuffer.flip();
			// IntBuffers hold four times as much per unit as ByteBuffers, so start with one quarter the capacity.
			IntBuffer newBuffer = IntBuffer.allocate(Math.max(byteBuffer.remaining() + toAppend, byteBuffer.capacity() / 4));
			while (byteBuffer.hasRemaining()) {
				newBuffer.put(byteBuffer.get() & 0xFF);
			}
			type = Type.INT;
			byteBuffer = null;
			intBuffer = newBuffer;
		}

		private void charToIntBuffer(int toAppend) {
			charBuffer.flip();
			// IntBuffers hold two times as much per unit as ByteBuffers, so start with one half the capacity.
			IntBuffer newBuffer = IntBuffer.allocate(Math.max(charBuffer.remaining() + toAppend, charBuffer.capacity() / 2));
			while (charBuffer.hasRemaining()) {
				newBuffer.put(charBuffer.get() & 0xFFFF);
			}
			type = Type.INT;
			charBuffer = null;
			intBuffer = newBuffer;
		}
	}
}
