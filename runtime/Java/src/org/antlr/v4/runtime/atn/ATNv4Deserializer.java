/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.NotNull;

import java.io.InvalidClassException;
import java.util.Arrays;
import java.util.Locale;

/**
 * Package-private cold deserializer for upstream ATN Serialization Version 4
 * ({@code int[]}) payloads and 16-bit word packing/unpacking helpers backing
 * {@link ATNDeserializer#deserialize(int[])},
 * {@link ATNDeserializer#decodeIntsEncodedAs16BitWords(char[], boolean)}, and
 * {@link ATNDeserializer#encodeIntsWith16BitWords(IntegerList)}.
 *
 * <p>Delegates the shared ATN section pipeline to
 * {@link ATNVarint32Deserializer#deserializeSections} with the monomorphic
 * {@code int[]} mode of {@link ATNVarint32Deserializer.Reader}. Loaded lazily
 * under JVMS 4.10.1.2 only when a caller explicitly invokes an ATN v4 API or
 * parses a version-4 {@code .interp} file; legacy ATN v3 deserialization never
 * loads this class.</p>
 */
final class ATNv4Deserializer {
	private static final int SERIALIZED_VERSION_V4 = 4;

	private ATNv4Deserializer() {
	}

	@NotNull
	static ATN deserialize(@NotNull ATNDeserializer owner, @NotNull int[] data) {
		if (data.length == 0) {
			throw new IllegalArgumentException("Serialized ATN data is empty.");
		}
		int version = data[0];
		if (version != SERIALIZED_VERSION_V4) {
			String reason = String.format(
				Locale.ROOT,
				"Could not deserialize ATN with version %d (expected %d).",
				version, SERIALIZED_VERSION_V4);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}
		if (data.length < 4) {
			throw new IllegalArgumentException("Serialized ATN data is truncated (length " + data.length + ").");
		}

		ATNType grammarType = ATNDeserializer.resolveGrammarType(data[1]);
		int maxTokenType = data[2];
		if (maxTokenType < 0) {
			throw new IllegalArgumentException("Negative maxTokenType in ATN v4 data: " + maxTokenType);
		}
		ATN atn = new ATN(grammarType, maxTokenType);

		ATNVarint32Deserializer.Reader r = new ATNVarint32Deserializer.Reader(data, 3);
		ATNVarint32Deserializer.deserializeSections(owner, r, atn, false);

		// Trailing elements are intentionally ignored so untrimmed arrays from
		// decodeIntsEncodedAs16BitWords(char[]) deserialize directly without copying.
		return owner.finalizeDeserializedATN(atn);
	}

	@NotNull
	static int[] decodeIntsEncodedAs16BitWords(@NotNull char[] data16, boolean trimToSize) {
		int[] out = new int[data16.length];
		int i = 0;
		int outPos = 0;
		while (i < data16.length) {
			char hi = data16[i++];
			if ((hi & 0x8000) == 0) {
				out[outPos++] = hi;
			}
			else {
				if (i >= data16.length) {
					throw new IllegalArgumentException(
						"Truncated 16-bit encoded ATN data at offset " + (i - 1) + ".");
				}
				char lo = data16[i++];
				int v = ((hi & 0x7FFF) << 16) | (lo & 0xFFFF);
				out[outPos++] = (v == 0x7FFF_FFFF) ? -1 : v;
			}
		}
		return trimToSize ? Arrays.copyOf(out, outPos) : out;
	}

	@NotNull
	static IntegerList encodeIntsWith16BitWords(@NotNull IntegerList data) {
		int n = data.size();
		int cap = (int) Math.min(ATNDeserializer.MAX_ARRAY_SIZE, (long) n + (n >>> 1));
		IntegerList out = new IntegerList(Math.max(0, cap));
		for (int i = 0; i < n; i++) {
			int v = data.get(i);
			if (v < -1 || v >= 0x7FFF_FFFF) {
				throw new UnsupportedOperationException(
					"Serialized ATN v4 integer out of 16-bit-word encodable range [-1 .. 0x7FFFFFFE]: " + v);
			}
			if (v == -1) {
				out.add(0xFFFF);
				out.add(0xFFFF);
			}
			else if (v <= 0x7FFF) {
				out.add(v);
			}
			else {
				out.add(0x8000 | (v >>> 16));
				out.add(v & 0xFFFF);
			}
		}
		return out;
	}
}
