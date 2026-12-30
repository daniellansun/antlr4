/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.InterpreterDataReader;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.msll.MSLLParserInterpreter;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNDeserializerAndLegacyUuids.opts;
import static org.junit.Assert.*;

/**
 * Comprehensive verification of Scheme B-31 zero-NUL 31-bit varint32 serialization
 * ({@link ATNDeserializer#ADDED_VARINT32_ENCODING}), legacy ATN v3 byte-identity
 * boundaries, auto-promotion idempotency, protected customization hooks across all
 * 3 wire formats, and real {@code org.antlr:4.13.2} ATN v4 &amp; {@code .interp}
 * interoperability.
 */
public class TestATNVarint32AndV4Serialization {

	// Genuine org.antlr:antlr4:4.13.2 generated _serializedATN for V4MixLexer
	// (modes, pushMode, popMode, skip, channel, type, more, BMP + SMP U+1F600..U+1F602).
	private static final String REAL_4132_LEXER_ATN16 =
		"\u0004\u0000\u000bJ\u0006\uffff\uffff\u0006\uffff\uffff\u0002\u0000\u0007"
		+ "\u0000\u0002\u0001\u0007\u0001\u0002\u0002\u0007\u0002\u0002\u0003\u0007"
		+ "\u0003\u0002\u0004\u0007\u0004\u0002\u0005\u0007\u0005\u0002\u0006\u0007"
		+ "\u0006\u0002\u0007\u0007\u0007\u0002\b\u0007\b\u0002\t\u0007\t\u0002\n"
		+ "\u0007\n\u0002\u000b\u0007\u000b\u0001\u0000\u0004\u0000\u001c\b\u0000"
		+ "\u000b\u0000\f\u0000\u001d\u0001\u0001\u0001\u0001\u0001\u0002\u0004\u0002"
		+ "#\b\u0002\u000b\u0002\f\u0002$\u0001\u0003\u0001\u0003\u0001\u0004\u0001"
		+ "\u0004\u0001\u0005\u0001\u0005\u0001\u0006\u0001\u0006\u0001\u0007\u0001"
		+ "\u0007\u0001\u0007\u0001\u0007\u0001\u0007\u0001\b\u0004\b5\b\b\u000b"
		+ "\b\f\b6\u0001\b\u0001\b\u0001\t\u0004\t<\b\t\u000b\t\f\t=\u0001\t\u0001"
		+ "\t\u0001\n\u0001\n\u0001\n\u0001\n\u0001\u000b\u0001\u000b\u0001\u000b"
		+ "\u0001\u000b\u0001\u000b\u0000\u0000\f\u0002\u0001\u0004\u0002\u0006\u0003"
		+ "\b\u0004\n\u0005\f\u0006\u000e\u0007\u0010\b\u0012\t\u0014\u0000\u0016"
		+ "\u000b\u0018\n\u0002\u0000\u0001\u0005\u0001\u0000az\u0001\u0000\u8001"
		+ "\uf600\u8001\uf602\u0001\u000009\u0003\u0000\t\n\r\r  \u0001\u0000AZL"
		+ "\u0000\u0002\u0001\u0000\u0000\u0000\u0000\u0004\u0001\u0000\u0000\u0000"
		+ "\u0000\u0006\u0001\u0000\u0000\u0000\u0000\b\u0001\u0000\u0000\u0000\u0000"
		+ "\n\u0001\u0000\u0000\u0000\u0000\f\u0001\u0000\u0000\u0000\u0000\u000e"
		+ "\u0001\u0000\u0000\u0000\u0000\u0010\u0001\u0000\u0000\u0000\u0000\u0012"
		+ "\u0001\u0000\u0000\u0000\u0001\u0014\u0001\u0000\u0000\u0000\u0001\u0016"
		+ "\u0001\u0000\u0000\u0000\u0001\u0018\u0001\u0000\u0000\u0000\u0002\u001b"
		+ "\u0001\u0000\u0000\u0000\u0004\u001f\u0001\u0000\u0000\u0000\u0006\"\u0001"
		+ "\u0000\u0000\u0000\b&\u0001\u0000\u0000\u0000\n(\u0001\u0000\u0000\u0000"
		+ "\f*\u0001\u0000\u0000\u0000\u000e,\u0001\u0000\u0000\u0000\u0010.\u0001"
		+ "\u0000\u0000\u0000\u00124\u0001\u0000\u0000\u0000\u0014;\u0001\u0000\u0000"
		+ "\u0000\u0016A\u0001\u0000\u0000\u0000\u0018E\u0001\u0000\u0000\u0000\u001a"
		+ "\u001c\u0007\u0000\u0000\u0000\u001b\u001a\u0001\u0000\u0000\u0000\u001c"
		+ "\u001d\u0001\u0000\u0000\u0000\u001d\u001b\u0001\u0000\u0000\u0000\u001d"
		+ "\u001e\u0001\u0000\u0000\u0000\u001e\u0003\u0001\u0000\u0000\u0000\u001f"
		+ " \u0007\u0001\u0000\u0000 \u0005\u0001\u0000\u0000\u0000!#\u0007\u0002"
		+ "\u0000\u0000\"!\u0001\u0000\u0000\u0000#$\u0001\u0000\u0000\u0000$\"\u0001"
		+ "\u0000\u0000\u0000$%\u0001\u0000\u0000\u0000%\u0007\u0001\u0000\u0000"
		+ "\u0000&\'\u0005+\u0000\u0000\'\t\u0001\u0000\u0000\u0000()\u0005*\u0000"
		+ "\u0000)\u000b\u0001\u0000\u0000\u0000*+\u0005(\u0000\u0000+\r\u0001\u0000"
		+ "\u0000\u0000,-\u0005)\u0000\u0000-\u000f\u0001\u0000\u0000\u0000./\u0005"
		+ "[\u0000\u0000/0\u0001\u0000\u0000\u000001\u0006\u0007\u0000\u000012\u0006"
		+ "\u0007\u0001\u00002\u0011\u0001\u0000\u0000\u000035\u0007\u0003\u0000"
		+ "\u000043\u0001\u0000\u0000\u000056\u0001\u0000\u0000\u000064\u0001\u0000"
		+ "\u0000\u000067\u0001\u0000\u0000\u000078\u0001\u0000\u0000\u000089\u0006"
		+ "\b\u0002\u00009\u0013\u0001\u0000\u0000\u0000:<\u0007\u0004\u0000\u0000"
		+ ";:\u0001\u0000\u0000\u0000<=\u0001\u0000\u0000\u0000=;\u0001\u0000\u0000"
		+ "\u0000=>\u0001\u0000\u0000\u0000>?\u0001\u0000\u0000\u0000?@\u0006\t\u0003"
		+ "\u0000@\u0015\u0001\u0000\u0000\u0000AB\u0005_\u0000\u0000BC\u0001\u0000"
		+ "\u0000\u0000CD\u0006\n\u0004\u0000D\u0017\u0001\u0000\u0000\u0000EF\u0005"
		+ "]\u0000\u0000FG\u0001\u0000\u0000\u0000GH\u0006\u000b\u0005\u0000HI\u0006"
		+ "\u000b\u0001\u0000I\u0019\u0001\u0000\u0000\u0000\u0006\u0000\u0001\u001d"
		+ "$6=\u0006\u0005\u0001\u0000\u0006\u0000\u0000\u0000\u0002\u0000\u0007"
		+ "\u0001\u0000\u0003\u0000\u0000\u0004\u0000\u0000";

	// Genuine org.antlr:antlr4:4.13.2 generated _serializedATN for V4MixParser
	// (left-recursive precedence expr, non-greedy lazySeq, predicate, EOF, plus/star loops).
	private static final String REAL_4132_PARSER_ATN16 =
		"\u0004\u0001\u000b-\u0002\u0000\u0007\u0000\u0002\u0001\u0007\u0001\u0002"
		+ "\u0002\u0007\u0002\u0001\u0000\u0004\u0000\b\b\u0000\u000b\u0000\f\u0000"
		+ "\t\u0001\u0000\u0001\u0000\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001"
		+ "\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0003\u0001"
		+ "\u0017\b\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001\u0001"
		+ "\u0001\u0001\u0005\u0001\u001f\b\u0001\n\u0001\f\u0001\"\t\u0001\u0001"
		+ "\u0002\u0001\u0002\u0005\u0002&\b\u0002\n\u0002\f\u0002)\t\u0002\u0001"
		+ "\u0002\u0001\u0002\u0001\u0002\u0001\'\u0001\u0002\u0003\u0000\u0002\u0004"
		+ "\u0000\u00000\u0000\u0007\u0001\u0000\u0000\u0000\u0002\u0016\u0001\u0000"
		+ "\u0000\u0000\u0004#\u0001\u0000\u0000\u0000\u0006\b\u0003\u0002\u0001"
		+ "\u0000\u0007\u0006\u0001\u0000\u0000\u0000\b\t\u0001\u0000\u0000\u0000"
		+ "\t\u0007\u0001\u0000\u0000\u0000\t\n\u0001\u0000\u0000\u0000\n\u000b\u0001"
		+ "\u0000\u0000\u0000\u000b\f\u0005\u0000\u0000\u0001\f\u0001\u0001\u0000"
		+ "\u0000\u0000\r\u000e\u0006\u0001\uffff\uffff\u0000\u000e\u000f\u0005\u0006"
		+ "\u0000\u0000\u000f\u0010\u0003\u0002\u0001\u0000\u0010\u0011\u0005\u0007"
		+ "\u0000\u0000\u0011\u0017\u0001\u0000\u0000\u0000\u0012\u0013\u0004\u0001"
		+ "\u0000\u0000\u0013\u0017\u0005\u0001\u0000\u0000\u0014\u0017\u0005\u0002"
		+ "\u0000\u0000\u0015\u0017\u0005\u0003\u0000\u0000\u0016\r\u0001\u0000\u0000"
		+ "\u0000\u0016\u0012\u0001\u0000\u0000\u0000\u0016\u0014\u0001\u0000\u0000"
		+ "\u0000\u0016\u0015\u0001\u0000\u0000\u0000\u0017 \u0001\u0000\u0000\u0000"
		+ "\u0018\u0019\n\u0006\u0000\u0000\u0019\u001a\u0005\u0005\u0000\u0000\u001a"
		+ "\u001f\u0003\u0002\u0001\u0007\u001b\u001c\n\u0005\u0000\u0000\u001c\u001d"
		+ "\u0005\u0004\u0000\u0000\u001d\u001f\u0003\u0002\u0001\u0006\u001e\u0018"
		+ "\u0001\u0000\u0000\u0000\u001e\u001b\u0001\u0000\u0000\u0000\u001f\"\u0001"
		+ "\u0000\u0000\u0000 \u001e\u0001\u0000\u0000\u0000 !\u0001\u0000\u0000"
		+ "\u0000!\u0003\u0001\u0000\u0000\u0000\" \u0001\u0000\u0000\u0000#\'\u0005"
		+ "\u0006\u0000\u0000$&\t\u0000\u0000\u0000%$\u0001\u0000\u0000\u0000&)\u0001"
		+ "\u0000\u0000\u0000\'(\u0001\u0000\u0000\u0000\'%\u0001\u0000\u0000\u0000"
		+ "(*\u0001\u0000\u0000\u0000)\'\u0001\u0000\u0000\u0000*+\u0005\u0007\u0000"
		+ "\u0000+\u0005\u0001\u0000\u0000\u0000\u0005\t\u0016\u001e \'";

	private static UUID readWireUuid(char[] serialized) {
		char[] hdr = new char[8];
		for (int i = 0; i < 8; i++) {
			hdr[i] = (char) (serialized[i + 1] - 2);
		}
		return ATNDeserializer.toUUID(hdr, 0);
	}

	private static IntegerList intList(int... values) {
		IntegerList list = new IntegerList(values.length);
		list.addAll(values);
		return list;
	}

	private static void assertNoZeroChars(char[] chars) {
		for (int i = 0; i < chars.length; i++) {
			assertNotEquals("Unexpected NUL char at index " + i, '\u0000', chars[i]);
		}
	}

	@Test
	public void uuidConstantsMatchCanonicalStringsAndFeatureOrdering() {
		assertEquals(UUID.fromString("E4178468-DF95-44D0-AD87-F22A5D5FB6D3"),
			ReflectTestSupport.getStaticField(ATNDeserializer.class, "BASE_SERIALIZED_UUID"));
		assertEquals(UUID.fromString("AB35191A-1603-487E-B75A-479B831EAF6D"),
			ReflectTestSupport.getStaticField(ATNDeserializer.class, "ADDED_LEXER_ACTIONS"));
		assertEquals(UUID.fromString("C23FEA89-0605-4f51-AFB8-058BCAB8C91B"),
			ReflectTestSupport.getStaticField(ATNDeserializer.class, "ADDED_UNICODE_SMP"));
		assertEquals(UUID.fromString("E1B74A2C-9D38-4F61-8A54-7C2E91D03B65"),
			ATNDeserializer.ADDED_VARINT32_ENCODING);
		assertEquals(UUID.fromString("C23FEA89-0605-4f51-AFB8-058BCAB8C91B"),
			ATNDeserializer.SERIALIZED_UUID);

		ATNDeserializer d = new ATNDeserializer();
		assertTrue(d.isFeatureSupported(ATNDeserializer.SERIALIZED_UUID, ATNDeserializer.ADDED_VARINT32_ENCODING));
		assertTrue(d.isFeatureSupported(ATNDeserializer.ADDED_VARINT32_ENCODING, ATNDeserializer.ADDED_VARINT32_ENCODING));
		assertFalse(d.isFeatureSupported(ATNDeserializer.ADDED_VARINT32_ENCODING, ATNDeserializer.SERIALIZED_UUID));
		assertTrue(ATNDeserializer.isVarint32Uuid(ATNDeserializer.ADDED_VARINT32_ENCODING));
		assertFalse(ATNDeserializer.isVarint32Uuid(ATNDeserializer.SERIALIZED_UUID));
		assertFalse(ATNDeserializer.isVarint32Uuid(UUID.randomUUID()));

		// Verify wire header for ADDED_VARINT32_ENCODING has zero 0x0000 after +2 shift
		IntegerList hdr = new IntegerList();
		ATNSerializer.serializeUUID(hdr, ATNDeserializer.ADDED_VARINT32_ENCODING);
		int[] expectedShifted = { 0x3B67, 0x91D2, 0x7C30, 0x8A56, 0x4F63, 0x9D3A, 0x4A2E, 0xE1B9 };
		for (int i = 0; i < 8; i++) {
			int shifted = (hdr.get(i) + 2) & 0xFFFF;
			assertEquals(expectedShifted[i], shifted);
			assertNotEquals(0, shifted);
		}
	}

	@Test
	public void schemeB31CodecRoundTripsAllBoundariesWithZeroNulAndRejectsInvalidValues() {
		int[] boundaries = {
			-1, 0, 1, 125, 126, 2_045, 2_046, 32_765, 32_766,
			65_533, 65_534, 65_535, 65_536, 0x10FFFF,
			0x3FFF7FFD, 0x3FFF7FFE, 0x40000000, Integer.MAX_VALUE
		};
		IntegerList encoded = new IntegerList();
		for (int v : boundaries) {
			ATNVarint32Serializer.writeSignedVarint32(encoded, v);
		}
		char[] chars = Utils.toCharArray(encoded);
		assertNoZeroChars(chars);

		ATNVarint32Deserializer.Reader r = new ATNVarint32Deserializer.Reader(chars, 0);
		for (int expected : boundaries) {
			assertEquals(expected, r.readSigned());
		}
		r.requireExactEof();

		// Exact landmark wire code units
		assertWireUnits(-1, 0x0001);
		assertWireUnits(0, 0x0002);
		assertWireUnits(32_765, 0x7FFF);
		assertWireUnits(32_766, 0x8000, 0x0001);
		assertWireUnits(65_534, 0x8001, 0x0001);
		assertWireUnits(65_535, 0x8001, 0x0002);
		assertWireUnits(0x10FFFF, 0x8021, 0x0002);
		assertWireUnits(0x3FFF7FFD, 0xFFFD, 0x8000);
		assertWireUnits(0x3FFF7FFE, 0xFFFE, 0x7FFF, 0x7FFF);
		assertWireUnits(Integer.MAX_VALUE, 0xFFFF, 0x8000, 0x8000);

		// Writer domain enforcement: signed rejects < -1, non-negative rejects < 0
		assertThrows(UnsupportedOperationException.class,
			() -> ATNVarint32Serializer.writeSignedVarint32(new IntegerList(), -2));
		assertThrows(UnsupportedOperationException.class,
			() -> ATNVarint32Serializer.writeSignedVarint32(new IntegerList(), Integer.MIN_VALUE));
		assertThrows(UnsupportedOperationException.class,
			() -> ATNVarint32Serializer.writeNonNegativeVarint32(new IntegerList(), -1));

		// Reader rejects NUL, truncated 2/3-char, invalid continuation, overlong 3-char, negative non-neg, trailing
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0x8000 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0x8000, 0x0000 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0x8000, 0x8001 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0xFFFE, 0x0001 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0xFFFE, 0x0000, 0x0001 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0xFFFE, 0x0001, 0x8001 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0xFFFE, 0x0001, 0x0001 }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0xFFFE, 0x7FFF, 0x7FFE }, 0).readSigned());
		assertThrows(IllegalArgumentException.class,
			() -> new ATNVarint32Deserializer.Reader(new char[] { 0x0001 }, 0).readNonNegative("field"));
		ATNVarint32Deserializer.Reader trailing = new ATNVarint32Deserializer.Reader(new char[] { 0x0002, 0x0002 }, 0);
		assertEquals(0, trailing.readNonNegative("x"));
		assertThrows(IllegalArgumentException.class, trailing::requireExactEof);
	}

	private static void assertWireUnits(int value, int... expectedUnits) {
		IntegerList out = new IntegerList();
		ATNVarint32Serializer.writeSignedVarint32(out, value);
		assertEquals(expectedUnits.length, out.size());
		for (int i = 0; i < expectedUnits.length; i++) {
			assertEquals(expectedUnits[i], out.get(i));
		}
		ATNVarint32Deserializer.Reader r = new ATNVarint32Deserializer.Reader(Utils.toCharArray(out), 0);
		assertEquals(value, r.readSigned());
		r.requireExactEof();
	}

	@Test
	public void legacyV3BoundariesStayLegacyAndParserActionSentinelIsIdempotent() {
		// (a) maxTokenType == 0xFFFF + BMP 0xFFFE..0xFFFF + SMP 0x10FFFF + ActionTransition(-1) stay legacy v3
		AtnBuilder b = AtnBuilder.lexer(0xFFFF);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState m1 = b.basic(0);
		BasicState m2 = b.basic(0);
		eps(ts, r0);
		set(r0, m1, IntervalSet.of(11, 0xFFFF));
		set(m1, m2, IntervalSet.of(0x10FFFE, 0x10FFFF));
		action(m2, r0.stopState, 0, -1, false);
		ATN raw = b.buildRaw();

		char[] first = ATNSerializer.getSerializedAsChars(raw, Collections.singletonList("R0"));
		assertEquals(ATNDeserializer.SERIALIZED_UUID, readWireUuid(first));
		ATN restored = new ATNDeserializer(opts(false, false, false)).deserialize(first);
		assertTrue(restored.hasUnicodeSMPTransitions());
		// ActionTransition.actionIndex == -1 survives legacy v3 decode cleanly (BC-3)
		ActionTransition restoredAct = (ActionTransition) restored.states.get(m2.stateNumber).transition(0);
		assertEquals(-1, restoredAct.actionIndex);
		// Second serialization stays legacy v3 and byte-identical (idempotency theorem)
		char[] second = ATNSerializer.getSerializedAsChars(restored, Collections.singletonList("R0"));
		assertArrayEquals(first, second);

		// (b) 65,535 states stays legacy v3 (<= 0xFFFF states & <= 0xFFFF edges)
		ATN maxLegacyStates = buildChainParserAtn(65_535, 1);
		char[] legacy65535 = ATNSerializer.getSerializedAsChars(maxLegacyStates, Collections.singletonList("s"));
		assertEquals(ATNDeserializer.SERIALIZED_UUID, readWireUuid(legacy65535));
		ATN deser65535 = new ATNDeserializer(opts(false, false, false)).deserialize(legacy65535);
		assertEquals(65_535, deser65535.states.size());
		assertArrayEquals(legacy65535, ATNSerializer.getSerializedAsChars(deser65535, Collections.singletonList("s")));

		// (c) 40,000 BMP + 25,536 SMP = 65,536 combined sets (max setIndex = 65,535) stays legacy v3
		ATN maxLegacySets = buildMultiSetAtn(40_000, 25_536);
		char[] legacySetChars = ATNSerializer.getSerializedAsChars(maxLegacySets, Collections.singletonList("s"));
		assertEquals(ATNDeserializer.SERIALIZED_UUID, readWireUuid(legacySetChars));

		// (d) 40,000 BMP + 25,537 SMP = 65,537 combined sets (max setIndex = 65,536) auto-promotes to varint32
		ATN overLegacySets = buildMultiSetAtn(40_000, 25_537);
		char[] promotedSetChars = ATNSerializer.getSerializedAsChars(overLegacySets, Collections.singletonList("s"));
		assertEquals(ATNDeserializer.ADDED_VARINT32_ENCODING, readWireUuid(promotedSetChars));
		assertNoZeroChars(promotedSetChars);

		// (e) Set containing value below Token.EOF (-5..-1) throws UOE on both legacy and varint32
		AtnBuilder negSet = AtnBuilder.parser(2);
		RuleStartState nr = negSet.rule(0);
		set(nr, nr.stopState, IntervalSet.of(-5, -1));
		assertThrows(UnsupportedOperationException.class,
			() -> ATNSerializer.getSerialized(negSet.buildRaw(), Collections.singletonList("s")));
		AtnBuilder negSetProm = AtnBuilder.parser(70_000);
		RuleStartState npr = negSetProm.rule(0);
		set(npr, npr.stopState, IntervalSet.of(-5, -1));
		assertThrows(UnsupportedOperationException.class,
			() -> ATNSerializer.getSerialized(negSetProm.buildRaw(), Collections.singletonList("s")));
	}

	@Test
	public void autoPromotionTriggersOnEveryOverflowAndSentinelAndIsIdempotent() {
		// 1. numStates == 65,536
		ATN s65536 = buildChainParserAtn(65_536, 1);
		assertPromotesAndIdempotent(s65536, Collections.singletonList("s"));

		// 2. nedges == 65,536 with only ~20,000 states (Stage 1 mid-pass trigger)
		AtnBuilder eb = AtnBuilder.parser(4);
		RuleStartState er0 = eb.rule(0);
		BasicState hub = eb.basic(0);
		eps(er0, hub);
		for (int i = 0; i < 16_384; i++) {
			BasicState leaf = eb.basic(0);
			eps(hub, leaf);
			eps(leaf, er0.stopState);
			eps(leaf, er0.stopState);
			eps(leaf, er0.stopState);
		}
		assertTrue(eb.atn.states.size() < 20_000);
		assertPromotesAndIdempotent(eb.buildRaw(), Collections.singletonList("s"));

		// 3. All 9 sentinel-aliased fields at 0xFFFF (65,535) must auto-promote and preserve 65,535 (never -1!)
		AtnBuilder sb = AtnBuilder.lexer(10);
		TokensStartState sts = sb.mode("DEFAULT_MODE");
		RuleStartState sr0 = sb.lexerRule(0, 65_535);
		BasicState sm = sb.basic(0);
		eps(sts, sr0);
		atom(sr0, sm, 'a');
		action(sm, sr0.stopState, 0, 65_535, false);
		sb.lexerActions(
			new LexerTypeAction(65_535), new LexerChannelAction(65_535),
			new LexerModeAction(65_535), new LexerPushModeAction(65_535),
			new LexerCustomAction(65_535, 65_535),
			new LexerTypeAction(-1), new LexerChannelAction(-1),
			new LexerModeAction(-1), new LexerPushModeAction(-1),
			new LexerCustomAction(-1, -1),
			LexerMoreAction.INSTANCE, LexerPopModeAction.INSTANCE, LexerSkipAction.INSTANCE);
		ATN sentRestored = assertPromotesAndIdempotent(sb.buildRaw(), Collections.singletonList("A"));
		assertEquals(65_535, sentRestored.ruleToTokenType[0]);
		assertEquals(65_535, ((ActionTransition) sentRestored.states.get(sm.stateNumber).transition(0)).actionIndex);
		assertEquals(65_535, ((LexerTypeAction) sentRestored.lexerActions[0]).getType());
		assertEquals(65_535, ((LexerChannelAction) sentRestored.lexerActions[1]).getChannel());
		assertEquals(65_535, ((LexerModeAction) sentRestored.lexerActions[2]).getMode());
		assertEquals(65_535, ((LexerPushModeAction) sentRestored.lexerActions[3]).getMode());
		assertEquals(65_535, ((LexerCustomAction) sentRestored.lexerActions[4]).getRuleIndex());
		assertEquals(65_535, ((LexerCustomAction) sentRestored.lexerActions[4]).getActionIndex());
		assertEquals(-1, ((LexerTypeAction) sentRestored.lexerActions[5]).getType());
		assertEquals(-1, ((LexerChannelAction) sentRestored.lexerActions[6]).getChannel());
		assertEquals(-1, ((LexerModeAction) sentRestored.lexerActions[7]).getMode());
		assertEquals(-1, ((LexerPushModeAction) sentRestored.lexerActions[8]).getMode());
		assertEquals(-1, ((LexerCustomAction) sentRestored.lexerActions[9]).getRuleIndex());
		assertEquals(-1, ((LexerCustomAction) sentRestored.lexerActions[9]).getActionIndex());

		// 4. ATNState.ruleIndex == 65,535
		AtnBuilder riB = AtnBuilder.parser(2);
		RuleStartState rir = riB.rule(0);
		BasicState hiRule = riB.basic(65_535);
		atom(rir, hiRule, 1);
		eps(hiRule, rir.stopState);
		ATN riRestored = assertPromotesAndIdempotent(riB.buildRaw(), Collections.singletonList("s"));
		assertEquals(65_535, riRestored.states.get(hiRule.stateNumber).ruleIndex);

		// 5. Lexer SMP detection across Atom, Range (including EOF..SMP), and Set transitions in varint32
		AtnBuilder smpB = AtnBuilder.lexer(0x10FFFF);
		TokensStartState smpTs = smpB.mode("DEFAULT_MODE");
		RuleStartState smpR0 = smpB.lexerRule(0, 1);
		RuleStartState smpR1 = smpB.lexerRule(1, 2);
		RuleStartState smpR2 = smpB.lexerRule(2, 3);
		eps(smpTs, smpR0);
		eps(smpTs, smpR1);
		eps(smpTs, smpR2);
		atom(smpR0, smpR0.stopState, 0x1F600);
		range(smpR1, smpR1.stopState, Token.EOF, 0x1F605);
		set(smpR2, smpR2.stopState, IntervalSet.of(Token.EOF, 0x1F610));
		ATN smpRestored = assertPromotesAndIdempotent(smpB.buildRaw(), Arrays.asList("A", "B", "C"));
		assertTrue(smpRestored.hasUnicodeSMPTransitions());

		// Verify ATNSerializer.decode does not mutate caller array on varint32
		char[] wire = ATNSerializer.getSerializedAsChars(smpRestored, Arrays.asList("A", "B", "C"));
		char[] snapshot = wire.clone();
		String dump = new ATNSerializer(smpRestored, Arrays.asList("A", "B", "C"), Arrays.asList("EOF", "A", "B", "C")).decode(wire);
		assertArrayEquals("ATNSerializer.decode must not mutate caller array", snapshot, wire);
		assertTrue(dump.contains("max type " + 0x10FFFF));

		// 6. Isolated single-sentinel promotion tests for each of the 9 sentinel fields individually
		verifyIsolatedSentinelPromotion();

		// 7. Varint32 round-trip fidelity for sllStates, nonGreedyStates, precedenceStates, leftFactored
		//    (including RULE_VARIANT_DELIMITER), and non-sentinel -1 rejection on promoted ATNs
		verifyVarint32StateFlagsAndLeftFactoredAndNonSentinelRejection();

		// 8. ATN v4 SMP detection via AtomTransition and RangeTransition (including EOF..SMP)
		verifyV4SmpAtomAndRangeDetection();
	}

	private static void verifyIsolatedSentinelPromotion() {
		// (1) ruleToTokenType == 65535
		AtnBuilder b1 = AtnBuilder.lexer(10);
		TokensStartState t1 = b1.mode("DEFAULT_MODE");
		RuleStartState r1 = b1.lexerRule(0, 65_535);
		eps(t1, r1);
		atom(r1, r1.stopState, 'a');
		ATN a1 = assertPromotesAndIdempotent(b1.buildRaw(), Collections.singletonList("A"));
		assertEquals(65_535, a1.ruleToTokenType[0]);

		// (2) ActionTransition.actionIndex == 65535
		AtnBuilder b2 = AtnBuilder.lexer(10);
		TokensStartState t2 = b2.mode("DEFAULT_MODE");
		RuleStartState r2 = b2.lexerRule(0, 1);
		BasicState m2 = b2.basic(0);
		eps(t2, r2);
		atom(r2, m2, 'a');
		action(m2, r2.stopState, 0, 65_535, false);
		ATN a2 = assertPromotesAndIdempotent(b2.buildRaw(), Collections.singletonList("A"));
		assertEquals(65_535, ((ActionTransition) a2.states.get(m2.stateNumber).transition(0)).actionIndex);

		// (3) ATNState.ruleIndex == 65535
		AtnBuilder b3 = AtnBuilder.parser(2);
		RuleStartState r3 = b3.rule(0);
		BasicState hiRule = b3.basic(65_535);
		atom(r3, hiRule, 1);
		eps(hiRule, r3.stopState);
		ATN a3 = assertPromotesAndIdempotent(b3.buildRaw(), Collections.singletonList("s"));
		assertEquals(65_535, a3.states.get(hiRule.stateNumber).ruleIndex);

		// (4)-(9) Each LexerAction payload field at 65535 individually
		LexerAction[] singleActions = new LexerAction[] {
			new LexerTypeAction(65_535),
			new LexerChannelAction(65_535),
			new LexerModeAction(65_535),
			new LexerPushModeAction(65_535),
			new LexerCustomAction(65_535, 0),
			new LexerCustomAction(0, 65_535)
		};
		for (int i = 0; i < singleActions.length; i++) {
			AtnBuilder lb = AtnBuilder.lexer(10);
			TokensStartState ts = lb.mode("DEFAULT_MODE");
			RuleStartState lr = lb.lexerRule(0, 1);
			eps(ts, lr);
			atom(lr, lr.stopState, 'a');
			lb.lexerActions(singleActions[i]);
			ATN res = assertPromotesAndIdempotent(lb.buildRaw(), Collections.singletonList("A"));
			assertEquals("Isolated sentinel lexerAction #" + i, singleActions[i], res.lexerActions[0]);
		}
	}

	private static void verifyVarint32StateFlagsAndLeftFactoredAndNonSentinelRejection() {
		AtnBuilder b = AtnBuilder.parser(70_000); // forces ADDED_VARINT32_ENCODING
		RuleStartState r0 = b.precRule(0);
		RuleStartState r1 = b.rule(1);
		r1.leftFactored = true;
		RuleStartState r2 = b.rule(2); // leftFactored via RULE_VARIANT_DELIMITER in ruleNames

		BasicBlockStartState sllBlk = b.block(0);
		sllBlk.sll = true;
		BasicBlockStartState ngBlk = b.block(0);
		ngBlk.nonGreedy = true;

		eps(r0, sllBlk);
		atom(sllBlk, sllBlk.endState, 1);
		eps(sllBlk.endState, ngBlk);
		atom(ngBlk, ngBlk.endState, 2);
		eps(ngBlk.endState, r0.stopState);
		atom(r1, r1.stopState, 1);
		atom(r2, r2.stopState, 2);

		List<String> names = Arrays.asList("expr", "lf", "base" + ATNSimulator.RULE_VARIANT_DELIMITER + "1");
		ATN restored = assertPromotesAndIdempotent(b.buildRaw(), names);
		assertTrue(restored.ruleToStartState[0].isPrecedenceRule);
		assertFalse(restored.ruleToStartState[0].leftFactored);
		assertTrue(restored.ruleToStartState[1].leftFactored);
		assertTrue("RULE_VARIANT_DELIMITER must set leftFactored in varint32", restored.ruleToStartState[2].leftFactored);
		assertTrue(((DecisionState) restored.states.get(sllBlk.stateNumber)).sll);
		assertFalse(((DecisionState) restored.states.get(sllBlk.stateNumber)).nonGreedy);
		assertTrue(((DecisionState) restored.states.get(ngBlk.stateNumber)).nonGreedy);
		assertFalse(((DecisionState) restored.states.get(ngBlk.stateNumber)).sll);

		// Non-sentinel -1 field on promoted ATN must be rejected (UnsupportedOperationException)
		AtnBuilder negPrec = AtnBuilder.parser(70_000);
		RuleStartState nr0 = negPrec.rule(0);
		RuleStartState nr1 = negPrec.rule(1);
		call(nr0, nr1, -1, nr0.stopState);
		atom(nr1, nr1.stopState, 1);
		assertThrows(UnsupportedOperationException.class,
			() -> ATNSerializer.getSerialized(negPrec.buildRaw(), Arrays.asList("a", "b")));
	}

	private static void verifyV4SmpAtomAndRangeDetection() {
		// Minimal valid ATN v4 lexer with AtomTransition(0x1F600)
		int[] v4AtomSmp = new int[] {
			4, ATNType.LEXER.ordinal(), 1,
			3, ATNState.TOKEN_START, -1, ATNState.RULE_START, 0, ATNState.RULE_STOP, 0,
			0, 0, // nonGreedy, precedence
			1, 1, 1, // 1 lexer rule: start=1, tokenType=1
			1, 0, // 1 mode: start=0
			0, // 0 sets
			2, // 2 edges
			0, 1, Transition.EPSILON, 0, 0, 0,
			1, 2, Transition.ATOM, 0x1F600, 0, 0,
			1, 0, // 1 decision: state 0
			0 // 0 lexer actions
		};
		ATN atomAtn = new ATNDeserializer().deserialize(v4AtomSmp);
		assertTrue("ATN v4 AtomTransition > 0xFFFF must flag SMP", atomAtn.hasUnicodeSMPTransitions());

		// Minimal valid ATN v4 lexer with RangeTransition(EOF..0x1F605) -> arg1=0, arg2=0x1F605, arg3=1
		int[] v4RangeSmp = v4AtomSmp.clone();
		int edge2Base = v4RangeSmp.length - 9;
		v4RangeSmp[edge2Base + 2] = Transition.RANGE;
		v4RangeSmp[edge2Base + 3] = 0;
		v4RangeSmp[edge2Base + 4] = 0x1F605;
		v4RangeSmp[edge2Base + 5] = 1;
		ATN rangeAtn = new ATNDeserializer().deserialize(v4RangeSmp);
		assertTrue("ATN v4 RangeTransition(EOF..SMP) must flag SMP", rangeAtn.hasUnicodeSMPTransitions());

		// Minimal valid ATN v4 lexer with pure BMP AtomTransition('a') must NOT flag SMP
		int[] v4Bmp = v4AtomSmp.clone();
		v4Bmp[edge2Base + 3] = 'a';
		ATN bmpAtn = new ATNDeserializer().deserialize(v4Bmp);
		assertFalse("ATN v4 BMP-only lexer must not flag SMP", bmpAtn.hasUnicodeSMPTransitions());
	}

	private static ATN assertPromotesAndIdempotent(ATN atn, List<String> ruleNames) {
		char[] first = ATNSerializer.getSerializedAsChars(atn, ruleNames);
		assertEquals(ATNDeserializer.ADDED_VARINT32_ENCODING, readWireUuid(first));
		assertNoZeroChars(first);
		ATN restored = new ATNDeserializer(opts(false, false, false)).deserialize(first);
		char[] second = ATNSerializer.getSerializedAsChars(restored, ruleNames);
		assertArrayEquals(first, second);
		assertEquals(
			new ATNSerializer(atn, ruleNames, null).decode(first),
			new ATNSerializer(restored, ruleNames, null).decode(second));
		return restored;
	}

	private static ATN buildChainParserAtn(int targetStates, int maxTokenType) {
		AtnBuilder b = AtnBuilder.parser(maxTokenType);
		RuleStartState r0 = b.rule(0);
		ATNState prev = r0;
		for (int i = b.atn.states.size(); i < targetStates; i++) {
			BasicState next = b.basic(0);
			atom(prev, next, 1);
			prev = next;
		}
		eps(prev, r0.stopState);
		return b.buildRaw();
	}

	private static ATN buildMultiSetAtn(int bmpCount, int smpCount) {
		AtnBuilder b = AtnBuilder.lexer(0xFFFF);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		eps(ts, r0);
		BasicState hub = b.basic(0);
		eps(r0, hub);
		int edgeBudget = 65_533; // + 2 eps edges above = exact 65,535 serialized edges
		for (int i = 0; i < bmpCount; i++) {
			IntervalSet s = new IntervalSet();
			s.add(1 + i);
			s.add(65_000);
			ATNState src = edgeBudget-- > 0 ? hub : r0.stopState;
			set(src, r0.stopState, s);
		}
		for (int i = 0; i < smpCount; i++) {
			ATNState src = edgeBudget-- > 0 ? hub : r0.stopState;
			set(src, r0.stopState, IntervalSet.of(0x10000 + i));
		}
		return b.buildRaw();
	}

	@Test
	public void protectedSubclassHooksFireIdenticallyAcrossAllThreeWireFormats() {
		final int[] counts = new int[6]; // state, edge, lexerAction, markPrec, verify, checkCond
		ATNDeserializer custom = new ATNDeserializer(opts(true, false, false)) {
			@Override protected ATNState stateFactory(int type, int ruleIndex) {
				counts[0]++;
				return super.stateFactory(type, ruleIndex);
			}
			@Override protected Transition edgeFactory(ATN atn, int type, int src, int trg, int a1, int a2, int a3, List<IntervalSet> sets) {
				counts[1]++;
				return super.edgeFactory(atn, type, src, trg, a1, a2, a3, sets);
			}
			@Override protected LexerAction lexerActionFactory(LexerActionType type, int d1, int d2) {
				counts[2]++;
				return super.lexerActionFactory(type, d1, d2);
			}
			@Override protected void markPrecedenceDecisions(ATN atn) {
				counts[3]++;
				super.markPrecedenceDecisions(atn);
			}
			@Override protected void verifyATN(ATN atn) {
				counts[4]++;
				super.verifyATN(atn);
			}
			@Override protected void checkCondition(boolean condition, String message) {
				counts[5]++;
				super.checkCondition(condition, message);
			}
		};

		// Format 1: legacy v3 lexer with action
		AtnBuilder lb1 = AtnBuilder.lexer(127);
		TokensStartState ts1 = lb1.mode("DEFAULT_MODE");
		RuleStartState r1 = lb1.lexerRule(0, 1);
		BasicState m1 = lb1.basic(0);
		eps(ts1, r1);
		atom(r1, m1, 'a');
		action(m1, r1.stopState, 0, 0, false);
		lb1.lexerActions(LexerSkipAction.INSTANCE);
		char[] legacyWire = ATNSerializer.getSerializedAsChars(lb1.buildRaw(), Collections.singletonList("A"));
		assertEquals(ATNDeserializer.SERIALIZED_UUID, readWireUuid(legacyWire));
		Arrays.fill(counts, 0);
		custom.deserialize(legacyWire);
		for (int c : counts) {
			assertTrue(c > 0);
		}

		// Format 2: ADDED_VARINT32_ENCODING lexer with action
		AtnBuilder lb2 = AtnBuilder.lexer(0x10FFFF);
		TokensStartState ts2 = lb2.mode("DEFAULT_MODE");
		RuleStartState r2 = lb2.lexerRule(0, 1);
		BasicState m2 = lb2.basic(0);
		eps(ts2, r2);
		atom(r2, m2, 'a');
		action(m2, r2.stopState, 0, 0, false);
		lb2.lexerActions(LexerSkipAction.INSTANCE);
		char[] varintWire = ATNSerializer.getSerializedAsChars(lb2.buildRaw(), Collections.singletonList("A"));
		assertEquals(ATNDeserializer.ADDED_VARINT32_ENCODING, readWireUuid(varintWire));
		Arrays.fill(counts, 0);
		custom.deserialize(varintWire);
		for (int c : counts) {
			assertTrue(c > 0);
		}

		// Format 3: ATN v4 int[] real 4.13.2 lexer
		int[] v4Ints = ATNDeserializer.decodeIntsEncodedAs16BitWords(REAL_4132_LEXER_ATN16.toCharArray(), true);
		Arrays.fill(counts, 0);
		custom.deserialize(v4Ints);
		for (int c : counts) {
			assertTrue(c > 0);
		}
	}

	@Test
	public void realUpstream4132AtnV4AndInterpInteropExecutesEndToEnd() throws Exception {
		// 1. 16-bit word codec exact bit-identity against real org.antlr:4.13.2 _serializedATN
		char[] lex16 = REAL_4132_LEXER_ATN16.toCharArray();
		int[] lexTrimmed = ATNDeserializer.decodeIntsEncodedAs16BitWords(lex16, true);
		int[] lexUntrimmed = ATNDeserializer.decodeIntsEncodedAs16BitWords(lex16);
		assertEquals(lex16.length, lexUntrimmed.length);
		assertTrue(lexTrimmed.length < lexUntrimmed.length); // SMP & -1 entries used 2 words
		IntegerList reencoded = ATNDeserializer.encodeIntsWith16BitWords(intList(lexTrimmed));
		assertArrayEquals(lex16, Utils.toCharArray(reencoded));

		// Boundary values of encodeIntsWith16BitWords / decodeIntsEncodedAs16BitWords
		IntegerList wordBounds = intList(-1, 0, 0x7FFF, 0x8000, 0xFFFF, 0x10FFFF, 0x7FFF_FFFE);
		char[] packedBounds = Utils.toCharArray(ATNDeserializer.encodeIntsWith16BitWords(wordBounds));
		assertArrayEquals(wordBounds.toArray(), ATNDeserializer.decodeIntsEncodedAs16BitWords(packedBounds, true));

		// 2. Deserialize real 4.13.2 lexer (untrimmed!) and parser, verify metadata + SMP detection
		ATN lexAtn = new ATNDeserializer().deserialize(lexUntrimmed);
		assertEquals(ATNType.LEXER, lexAtn.grammarType);
		assertTrue(lexAtn.hasUnicodeSMPTransitions());
		assertEquals(2, lexAtn.modeToStartState.size());
		assertEquals(2, lexAtn.modeToDFA.length);
		assertEquals(6, lexAtn.lexerActions.length);

		int[] parserInts = ATNDeserializer.decodeIntsEncodedAs16BitWords(REAL_4132_PARSER_ATN16.toCharArray());
		ATN parserAtn = new ATNDeserializer().deserialize(parserInts);
		assertEquals(ATNType.PARSER, parserAtn.grammarType);
		assertTrue(parserAtn.ruleToStartState[1].isPrecedenceRule);

		// 3. Execute real 4.13.2 lexer + parser via LexerInterpreter, ParserInterpreter & MSLLParserInterpreter
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, null, null, null, "'+'", "'*'", "'('", "')'", "'['", null, "']'", "'_'" },
			new String[] { null, "ID", "EMOJI", "NUM", "PLUS", "STAR", "LPAREN", "RPAREN", "ENTER_M", "WS", "EXIT_M", "M_MORE" });
		List<String> lexRuleNames = Arrays.asList("ID", "EMOJI", "NUM", "PLUS", "STAR", "LPAREN", "RPAREN", "ENTER_M", "WS", "M_TAG", "M_MORE", "EXIT_M");
		List<String> channels = Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN", "", "", "HIDDEN_CH");
		List<String> modes = Arrays.asList("DEFAULT_MODE", "M");
		List<String> parserRules = Arrays.asList("prog", "expr", "lazySeq");

		String sample = "abc + [_DEF] * \uD83D\uDE00 + (123)";
		LexerInterpreter lex = new LexerInterpreter("V4MixLexer.g4", vocab, lexRuleNames, channels, modes, lexAtn, CharStreams.fromString(sample));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		tokens.fill();
		List<String> defaultTokens = new ArrayList<>();
		int hiddenChannelCount = 0;
		for (Token t : tokens.getTokens()) {
			if (t.getChannel() == 2) {
				hiddenChannelCount++;
			}
			else if (t.getType() != Token.EOF) {
				defaultTokens.add(t.getType() + ":" + t.getText());
			}
		}
		assertTrue(hiddenChannelCount >= 4);
		assertEquals(
			Arrays.asList("1:abc", "4:+", "1:_DEF", "5:*", "2:\uD83D\uDE00", "4:+", "6:(", "3:123", "7:)"),
			defaultTokens);

		// Parse with ParserInterpreter AND MSLLParserInterpreter (precedence: * binds tighter than +)
		ParserInterpreter pi = new ParserInterpreter("V4MixParser.g4", vocab, parserRules, parserAtn, tokens);
		ParserRuleContext tree = pi.parse(0);
		assertEquals(0, pi.getNumberOfSyntaxErrors());
		assertNotNull(tree);
		String treeStr = tree.toStringTree(parserRules);
		assertTrue("Unexpected parse tree: " + treeStr, treeStr.contains("(expr (expr _DEF) * (expr \uD83D\uDE00))"));

		tokens.seek(0);
		MSLLParserInterpreter msll = new MSLLParserInterpreter("V4MixParser.g4", vocab, parserRules, parserAtn, tokens);
		org.antlr.v4.runtime.msll.MSLLResult<Void> msllRes = msll.parse(0,
			(ruleIndex, predIndex, isCtxDependent, lookahead) -> true);
		assertTrue("MSLL parse failed: " + msllRes, msllRes.isSuccess() && !msllRes.getTrees().isEmpty());
		assertEquals(tree.toStringTree(parserRules), msllRes.getTrees().get(0).toStringTree(parserRules));

		// 4. Real 4.13.2 .interp file ingestion via InterpreterDataReader
		File tmpInterp = File.createTempFile("v4mix-parser-", ".interp");
		try {
			StringBuilder sb = new StringBuilder();
			sb.append("token literal names:\nnull\nnull\nnull\nnull\n'+'\n'*'\n'('\n')'\n'['\nnull\n']'\n'_'\n\n");
			sb.append("token symbolic names:\nnull\nID\nEMOJI\nNUM\nPLUS\nSTAR\nLPAREN\nRPAREN\nENTER_M\nWS\nEXIT_M\nM_MORE\n\n");
			sb.append("rule names:\nprog\nexpr\nlazySeq\n\n\natn:\n");
			int[] trimmedParserInts = ATNDeserializer.decodeIntsEncodedAs16BitWords(REAL_4132_PARSER_ATN16.toCharArray(), true);
			sb.append(Arrays.toString(trimmedParserInts)).append('\n');
			try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmpInterp), StandardCharsets.UTF_8)) {
				w.write(sb.toString());
			}
			InterpreterDataReader.InterpreterData interpData = InterpreterDataReader.parseFile(tmpInterp.getAbsolutePath());
			ATN interpAtn = (ATN) ReflectTestSupport.getField(interpData, "atn");
			assertNotNull(interpAtn);
			assertEquals(parserAtn.states.size(), interpAtn.states.size());
			assertEquals(ATNType.PARSER, interpAtn.grammarType);
			assertTrue(interpAtn.ruleToStartState[1].isPrecedenceRule);
		}
		finally {
			tmpInterp.delete();
		}

		// 5. > 65,535-state ATN v4 payload through encodeIntsWith16BitWords -> decode -> deserialize(int[])
		int nStates = 70_000;
		IntegerList bigV4 = new IntegerList(nStates * 3);
		bigV4.add(4); // version
		bigV4.add(ATNType.PARSER.ordinal());
		bigV4.add(1); // maxTokenType
		bigV4.add(nStates);
		bigV4.add(ATNState.RULE_START);
		bigV4.add(0);
		bigV4.add(ATNState.RULE_STOP);
		bigV4.add(0);
		for (int i = 2; i < nStates; i++) {
			bigV4.add(ATNState.BASIC);
			bigV4.add(0);
		}
		bigV4.add(0); // nonGreedy
		bigV4.add(0); // precedence
		bigV4.add(1); // nrules
		bigV4.add(0); // rule 0 startState
		bigV4.add(0); // nmodes
		bigV4.add(0); // nsets
		bigV4.add(1); // nedges
		bigV4.add(0); bigV4.add(1); bigV4.add(Transition.ATOM); bigV4.add(1); bigV4.add(0); bigV4.add(0);
		bigV4.add(0); // ndecisions
		char[] packedBigV4 = Utils.toCharArray(ATNDeserializer.encodeIntsWith16BitWords(bigV4));
		ATN bigV4Atn = new ATNDeserializer().deserialize(ATNDeserializer.decodeIntsEncodedAs16BitWords(packedBigV4));
		assertEquals(nStates, bigV4Atn.states.size());
	}
}
