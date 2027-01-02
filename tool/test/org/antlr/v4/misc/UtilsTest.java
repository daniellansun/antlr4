/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.misc;

import org.antlr.runtime.Token;
import org.antlr.v4.runtime.misc.Func1;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;

public class UtilsTest {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testStripFileExtension() {
		Assert.assertNull(Utils.stripFileExtension(null));
		Assert.assertEquals("foo", Utils.stripFileExtension("foo"));
		Assert.assertEquals("foo", Utils.stripFileExtension("foo.txt"));
	}

	@Test
	public void testJoin() {
		Assert.assertEquals("foobbar",
			Utils.join(new String[]{"foo", "bar"}, "b"));
		Assert.assertEquals("foo,bar",
			Utils.join(new String[]{"foo", "bar"}, ","));
	}

	@Test
	public void testSortLinesInString() {
		Assert.assertEquals("bar\nbaz\nfoo\n",
			Utils.sortLinesInString("foo\nbar\nbaz"));
	}

	@Test
	public void testNodesToStrings() {
		ArrayList<GrammarAST> values = new ArrayList<GrammarAST>();
		values.add(new GrammarAST(Token.EOR_TOKEN_TYPE));
		values.add(new GrammarAST(Token.DOWN));
		values.add(new GrammarAST(Token.UP));

		Assert.assertNull(Utils.nodesToStrings(null));
		Assert.assertNotNull(Utils.nodesToStrings(values));
	}

	@Test
	public void testCapitalize() {
		Assert.assertEquals("Foo", Utils.capitalize("foo"));
	}

	@Test
	public void testDecapitalize() {
		Assert.assertEquals("fOO", Utils.decapitalize("FOO"));
	}

	@Test
	public void testSelect() {
		ArrayList<String> strings = new ArrayList<String>();
		strings.add("foo");
		strings.add("bar");

		Func1<String, String> func1 = new Func1<String, String>() {
			@Override
			public String eval(String arg1) {
				return "baz";
			}
		};

		ArrayList<String> retval = new ArrayList<String>();
		retval.add("baz");
		retval.add("baz");

		Assert.assertEquals(retval, Utils.select(strings, func1));
		Assert.assertNull(Utils.select(null, null));
	}

	@Test
	public void testFind() {
		ArrayList<String> strings = new ArrayList<String>();
		strings.add("foo");
		strings.add("bar");
		Assert.assertEquals("foo", Utils.find(strings, String.class));

		Assert.assertNull(Utils.find(new ArrayList<Object>(), String.class));
	}

	@Test
	public void testIndexOf() {
		ArrayList<String> strings = new ArrayList<String>();
		strings.add("foo");
		strings.add("bar");
		Predicate<Object> filter = new Predicate<Object>() {
			@Override
			public boolean eval(Object o) {
				return true;
			}
		};
		Assert.assertEquals(0, Utils.indexOf(strings, filter));
		Assert.assertEquals(-1, Utils.indexOf(new ArrayList<Object>(), null));
	}

	@Test
	public void testLastIndexOf() {
		ArrayList<String> strings = new ArrayList<String>();
		strings.add("foo");
		strings.add("bar");
		Predicate<Object> filter = new Predicate<Object>() {
			@Override
			public boolean eval(Object o) {
				return true;
			}
		};
		Assert.assertEquals(1, Utils.lastIndexOf(strings, filter));
		Assert.assertEquals(-1, Utils.lastIndexOf(new ArrayList<Object>(), null));
	}

	@Test
	public void testSetSize() {
		ArrayList<String> strings = new ArrayList<String>();
		strings.add("foo");
		strings.add("bar");
		strings.add("baz");
		Assert.assertEquals(3, strings.size());

		Utils.setSize(strings, 2);
		Assert.assertEquals(2, strings.size());

		Utils.setSize(strings, 4);
		Assert.assertEquals(4, strings.size());
	}

	@Test
	public void testWriteIfChanged() throws IOException {
		Path target = tmp.getRoot().toPath().resolve("sub").resolve("nested").resolve("payload.bin");
		byte[] v1 = "alpha".getBytes(StandardCharsets.UTF_8);
		Assert.assertTrue("First write should create missing parents and return true",
			Utils.writeIfChanged(target, v1));
		Assert.assertArrayEquals(v1, Files.readAllBytes(target));

		// Backdate mtime by 10s so 1-second timestamp granularity cannot false-pass.
		FileTime backdated = FileTime.fromMillis(Math.max(1000L, System.currentTimeMillis() - 10_000L));
		Files.setLastModifiedTime(target, backdated);
		FileTime beforeSkip = Files.getLastModifiedTime(target);
		Assert.assertFalse("Byte-identical rewrite must return false",
			Utils.writeIfChanged(target, v1.clone()));
		Assert.assertEquals("Byte-identical rewrite must preserve mtime",
			beforeSkip, Files.getLastModifiedTime(target));

		// Same length, different content -> must overwrite.
		byte[] v2SameLen = "omega".getBytes(StandardCharsets.UTF_8);
		Assert.assertTrue("Same-length changed bytes must rewrite",
			Utils.writeIfChanged(target, v2SameLen));
		Assert.assertArrayEquals(v2SameLen, Files.readAllBytes(target));

		// Different length -> must overwrite.
		byte[] v3DiffLen = "longer-payload".getBytes(StandardCharsets.UTF_8);
		Assert.assertTrue("Different-length bytes must rewrite",
			Utils.writeIfChanged(target, v3DiffLen));
		Assert.assertArrayEquals(v3DiffLen, Files.readAllBytes(target));

		// Blocked parent directory (regular file in ancestor path) -> IOException.
		File blocker = tmp.newFile("blocker.file");
		Path blocked = blocker.toPath().resolve("child").resolve("out.bin");
		try {
			Utils.writeIfChanged(blocked, v1);
			Assert.fail("Expected IOException when parent path is blocked by a regular file");
		}
		catch (IOException expected) {
			// expected
		}

		// Null arguments -> NullPointerException.
		try {
			Utils.writeIfChanged(null, v1);
			Assert.fail("Expected NullPointerException for null output");
		}
		catch (NullPointerException expected) {
			// expected
		}
		try {
			Utils.writeIfChanged(target, null);
			Assert.fail("Expected NullPointerException for null bytes");
		}
		catch (NullPointerException expected) {
			// expected
		}
	}

	@Test
	public void testEscapeSequenceParsingAndCharSupportEdgeCases() {
		// Instantiate abstract utility class anonymously (EscapeSequenceParsing L23)
		EscapeSequenceParsing subclass = new EscapeSequenceParsing() { };
		Assert.assertNotNull(subclass);
		// Truncated backslash literal hits i + 1 >= n in CharSupport.getCharValueFromGrammarCharLiteral (L136)
		Assert.assertEquals(-1, CharSupport.getCharValueFromGrammarCharLiteral("'\\"));
		// Truncated backslash in getStringFromGrammarStringLiteral hits L136 (i+1 >= n) and L161 (end > n)
		Assert.assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\'"));
		// Extended Unicode escape above Character.MAX_CODE_POINT & non-hex hits EscapeSequenceParsing L180
		EscapeSequenceParsing.Result tooHigh = EscapeSequenceParsing.parseEscape("\\u{110000}", 0);
		Assert.assertEquals(EscapeSequenceParsing.Result.Type.INVALID, tooHigh.type);
		Assert.assertEquals(EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape("\\u{ZZZZ}", 0).type);
		Assert.assertEquals(EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape("\\uZZZZ", 0).type);
		// MutableInt.equals across equal Number, unequal Number, and non-Number (MutableInt L34)
		MutableInt mi = new MutableInt(7);
		Assert.assertTrue(mi.equals(Integer.valueOf(7)));
		Assert.assertFalse(mi.equals(Integer.valueOf(8)));
		Assert.assertFalse(mi.equals("7"));
		// Isolated Graph node with explicitly null edges list exercises Graph.DFS (L129)
		Graph<String> graph = new Graph<String>();
		Graph.Node<String> solo = graph.getNode("solo");
		solo.edges = null;
		Assert.assertEquals(java.util.Collections.singletonList("solo"), graph.sort());
		// Utils.extractFileName & hasAsciiDrivePrefix boundary characters (L87, L102)
		Assert.assertEquals("plain.g4", Utils.extractFileName("plain.g4"));
		Assert.assertEquals("trail", Utils.extractFileName("trail/"));
		Assert.assertEquals("upper.g4", Utils.extractFileName("C:upper.g4"));
		Assert.assertEquals("lower.g4", Utils.extractFileName("z:lower.g4"));
		Assert.assertEquals("@:nonalpha.g4", Utils.extractFileName("@:nonalpha.g4"));
		Assert.assertEquals("[:between.g4", Utils.extractFileName("[:between.g4"));
		Assert.assertEquals("{:above.g4", Utils.extractFileName("{:above.g4"));
	}
}
