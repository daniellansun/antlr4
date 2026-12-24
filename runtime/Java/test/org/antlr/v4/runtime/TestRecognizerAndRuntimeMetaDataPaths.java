/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Contracts for {@link Recognizer#hasNoErrorListeners()} and
 * {@link RuntimeMetaData#VERSION} / version-check helpers.
 */
public class TestRecognizerAndRuntimeMetaDataPaths {
	private static final int ACC_PUBLIC_STATIC_FINAL = 0x0019;

	@Test
	public void hasNoErrorListenersTracksTheListenerArray() {
		LexerInterpreter lexer = new LexerInterpreter("L",
			new VocabularyImpl(new String[] { null, "A" }, new String[] { null, "'a'" }),
			Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"),
			buildMatchA(),
			CharStreams.fromString("a"));
		assertFalse(lexer.hasNoErrorListeners());
		lexer.removeErrorListeners();
		assertTrue(lexer.hasNoErrorListeners());
		assertEquals(0, lexer.getErrorListeners().size());
		assertEquals("a", lexer.nextToken().getText());
	}

	@Test
	public void runtimeMetaDataMatchesPackagedVersionAndMajorMinor() throws Exception {
		assertEquals(RuntimeMetaData.VERSION, RuntimeMetaData.getRuntimeVersion());
		assertFalse("RuntimeMetaData.VERSION must not be blank",
			RuntimeMetaData.VERSION.trim().isEmpty());
		assertFalse("Unfiltered placeholder leaked into RuntimeMetaData.VERSION",
			RuntimeMetaData.VERSION.contains("${"));
		assertTrue(RuntimeMetaData.getRuntimeVersion().startsWith("4.13"));
		assertEquals(loadPackagedVersion(), RuntimeMetaData.VERSION);
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2.25-SNAPSHOT"));
	}

	@Test
	public void runtimeMetaDataVersionIsCompileTimeConstantWithoutClinit() throws Exception {
		int helperModifiers = RuntimeVersion.class.getModifiers();
		assertFalse("RuntimeVersion must remain package-private", Modifier.isPublic(helperModifiers));
		assertFalse("RuntimeVersion must remain package-private", Modifier.isProtected(helperModifiers));
		assertTrue("RuntimeVersion must be final", Modifier.isFinal(helperModifiers));

		byte[] classBytes = readClassBytes(RuntimeMetaData.class, "RuntimeMetaData.class");
		try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(classBytes))) {
			assertEquals("Invalid classfile magic", 0xCAFEBABE, dis.readInt());
			dis.readUnsignedShort(); // minor
			assertEquals("RuntimeMetaData.class must target Java 8 bytecode (major 52)", 52, dis.readUnsignedShort());

			ConstantPoolStrings cp = readConstantPoolStrings(dis);
			skipFully(dis, 6); // access_flags, this_class, super_class
			int interfacesCount = dis.readUnsignedShort();
			skipFully(dis, interfacesCount * 2);

			String versionConstantValue = readVersionConstantValue(dis, cp);
			assertEquals("RuntimeMetaData.VERSION must carry a JVMS ConstantValue matching RuntimeMetaData.VERSION",
				RuntimeMetaData.VERSION, versionConstantValue);
			assertEquals("RuntimeMetaData.VERSION ConstantValue must match Maven-filtered project.version",
				loadPackagedVersion(), versionConstantValue);

			assertNoClassInitializer(dis, cp.utf8);
		}
	}

	private static String loadPackagedVersion() throws IOException {
		Properties props = new Properties();
		try (InputStream in = RuntimeMetaData.class.getResourceAsStream("/META-INF/antlr4-runtime.properties")) {
			assertNotNull("/META-INF/antlr4-runtime.properties resource must exist", in);
			props.load(in);
		}
		return props.getProperty("version");
	}

	private static byte[] readClassBytes(Class<?> anchor, String resourceName) throws IOException {
		try (InputStream in = anchor.getResourceAsStream(resourceName)) {
			assertNotNull(resourceName + " resource should be readable", in);
			ByteArrayOutputStream buf = new ByteArrayOutputStream();
			byte[] chunk = new byte[4096];
			int read;
			while ((read = in.read(chunk)) != -1) {
				buf.write(chunk, 0, read);
			}
			return buf.toByteArray();
		}
	}

	private static ConstantPoolStrings readConstantPoolStrings(DataInputStream dis) throws IOException {
		int cpCount = dis.readUnsignedShort();
		String[] utf8 = new String[cpCount];
		int[] stringUtf8Idx = new int[cpCount];
		int i = 1;
		while (i < cpCount) {
			int tag = dis.readUnsignedByte();
			switch (tag) {
				case 1: // CONSTANT_Utf8
					utf8[i] = dis.readUTF();
					i++;
					break;
				case 3: // Integer
				case 4: // Float
				case 9: // Fieldref
				case 10: // Methodref
				case 11: // InterfaceMethodref
				case 12: // NameAndType
				case 17: // Dynamic
				case 18: // InvokeDynamic
					skipFully(dis, 4);
					i++;
					break;
				case 5: // Long
				case 6: // Double
					skipFully(dis, 8);
					i += 2; // 8-byte constants consume two CP slots
					break;
				case 7: // Class
				case 16: // MethodType
				case 19: // Module
				case 20: // Package
					skipFully(dis, 2);
					i++;
					break;
				case 8: // String
					stringUtf8Idx[i] = dis.readUnsignedShort();
					i++;
					break;
				case 15: // MethodHandle
					skipFully(dis, 3);
					i++;
					break;
				default:
					throw new AssertionError("Unexpected constant pool tag: " + tag);
			}
		}
		return new ConstantPoolStrings(utf8, stringUtf8Idx);
	}

	private static String readVersionConstantValue(DataInputStream dis, ConstantPoolStrings cp) throws IOException {
		String versionConstantValue = null;
		int fieldsCount = dis.readUnsignedShort();
		for (int f = 0; f < fieldsCount; f++) {
			int accessFlags = dis.readUnsignedShort();
			String name = cp.utf8[dis.readUnsignedShort()];
			String descriptor = cp.utf8[dis.readUnsignedShort()];
			if ("VERSION".equals(name)) {
				assertEquals("RuntimeMetaData.VERSION must be public static final",
					ACC_PUBLIC_STATIC_FINAL, accessFlags & ACC_PUBLIC_STATIC_FINAL);
				assertEquals("RuntimeMetaData.VERSION descriptor must be String",
					"Ljava/lang/String;", descriptor);
			}
			int attrsCount = dis.readUnsignedShort();
			for (int a = 0; a < attrsCount; a++) {
				String attrName = cp.utf8[dis.readUnsignedShort()];
				int attrLen = dis.readInt();
				if ("VERSION".equals(name) && "ConstantValue".equals(attrName)) {
					assertEquals("ConstantValue attribute length must be 2 bytes", 2, attrLen);
					int cvIndex = dis.readUnsignedShort();
					assertTrue("ConstantValue CP index out of bounds: " + cvIndex,
						cvIndex > 0 && cvIndex < cp.stringUtf8Idx.length);
					int utf8Index = cp.stringUtf8Idx[cvIndex];
					assertTrue("ConstantValue must reference a CONSTANT_String entry", utf8Index > 0);
					versionConstantValue = cp.utf8[utf8Index];
				}
				else {
					skipFully(dis, attrLen);
				}
			}
		}
		return versionConstantValue;
	}

	private static void assertNoClassInitializer(DataInputStream dis, String[] utf8) throws IOException {
		int methodsCount = dis.readUnsignedShort();
		for (int m = 0; m < methodsCount; m++) {
			dis.readUnsignedShort(); // access_flags
			String name = utf8[dis.readUnsignedShort()];
			dis.readUnsignedShort(); // descriptor
			assertNotEquals("RuntimeMetaData.class must not emit <clinit>", "<clinit>", name);
			int attrsCount = dis.readUnsignedShort();
			for (int a = 0; a < attrsCount; a++) {
				dis.readUnsignedShort(); // attr_name
				int attrLen = dis.readInt();
				skipFully(dis, attrLen);
			}
		}
	}

	private static void skipFully(DataInputStream dis, int bytes) throws IOException {
		if (bytes < 0) {
			throw new IllegalArgumentException("Negative skip count: " + bytes);
		}
		int remaining = bytes;
		while (remaining > 0) {
			int skipped = dis.skipBytes(remaining);
			if (skipped <= 0) {
				throw new EOFException("Unexpected EOF while skipping " + remaining + " bytes");
			}
			remaining -= skipped;
		}
	}

	private static final class ConstantPoolStrings {
		final String[] utf8;
		final int[] stringUtf8Idx;

		ConstantPoolStrings(String[] utf8, int[] stringUtf8Idx) {
			this.utf8 = utf8;
			this.stringUtf8Idx = stringUtf8Idx;
		}
	}

	private static ATN buildMatchA() {
		ATN atn = new ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 1);
		org.antlr.v4.runtime.atn.TokensStartState tokensStart = new org.antlr.v4.runtime.atn.TokensStartState();
		tokensStart.ruleIndex = -1;
		org.antlr.v4.runtime.atn.RuleStartState ruleStart = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.BasicState mid = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.RuleStopState ruleStop = new org.antlr.v4.runtime.atn.RuleStopState();
		ruleStart.ruleIndex = 0;
		mid.ruleIndex = 0;
		ruleStop.ruleIndex = 0;
		ruleStart.stopState = ruleStop;
		atn.addState(tokensStart);
		atn.addState(ruleStart);
		atn.addState(mid);
		atn.addState(ruleStop);
		tokensStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStart));
		ruleStart.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(mid, 'a'));
		mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStop));
		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { ruleStart };
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { ruleStop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}
}
