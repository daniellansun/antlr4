/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureErr;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureOut;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@code org.antlr.v4.runtime.misc} utilities:
 * {@link InterpreterDataReader}, {@link Utils}, {@link LogManager}, {@link TestRig},
 * {@link Tuple}/{@link Tuple2}/{@link Tuple3}, {@link MurmurHash}, {@link Func0}/{@link Func1}/{@link Predicate},
 * {@link ParseCancellationException}, {@link Args}, and {@link ObjectEqualityComparator}.
 */
public class TestMiscUtilities {
	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private File writeTemp(String name, String content) throws IOException {
		File f = tmp.newFile(name);
		Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return f;
	}

	private static String readXPathLexerAtnLine() throws IOException {
		String rel = "target/generated-sources/antlr4/org/antlr/v4/runtime/tree/xpath/XPathLexer.interp";
		File cwd = new File(System.getProperty("user.dir"));
		File[] bases = { cwd, new File(cwd, "runtime/Java"), new File("."), new File("runtime/Java"),
			new File(cwd, ".."), new File(cwd, "../runtime/Java") };
		for (File base : bases) {
			File f = new File(base, rel);
			if (f.isFile()) {
				List<String> lines = Files.readAllLines(f.getCanonicalFile().toPath(), StandardCharsets.UTF_8);
				for (int i = 0; i < lines.size() - 1; i++) {
					if ("atn:".equals(lines.get(i))) {
						return lines.get(i + 1);
					}
				}
			}
		}
		throw new IOException("XPathLexer.interp not found under " + cwd.getAbsolutePath());
	}

	@Test
	public void interpreterDataReaderValidLayoutsAndMalformedRejections() throws IOException {
		new InterpreterDataReader();
		InterpreterDataReader.InterpreterData missing =
			InterpreterDataReader.parseFile(new File(tmp.getRoot(), "nope.interp").getAbsolutePath());
		assertTrue(missing.ruleNames.isEmpty());
		assertNull(missing.atn);
		assertNull(missing.vocabulary);

		String atn = readXPathLexerAtnLine();
		String bracketed = atn.startsWith("[") ? atn : "[" + atn + "]";

		// Parser layout, double blank before atn, bracketed atn, all-null vocab
		InterpreterDataReader.InterpreterData pData = InterpreterDataReader.parseFile(writeTemp("p.interp",
			"token literal names:\nnull\n'a'\n\ntoken symbolic names:\nnull\nA\n\nrule names:\nr\ns\n\natn:\n" + atn + "\n")
			.getAbsolutePath());
		assertEquals(Arrays.asList("r", "s"), pData.ruleNames);
		assertNotNull(pData.vocabulary);
		assertNotNull(pData.atn);
		assertNull(pData.channels);
		assertNull(pData.modes);

		InterpreterDataReader.InterpreterData dbl = InterpreterDataReader.parseFile(writeTemp("p2.interp",
			"token literal names:\nnull\n\ntoken symbolic names:\nnull\n\nrule names:\ns\n\n\natn:\n" + bracketed + "\n")
			.getAbsolutePath());
		assertEquals(Collections.singletonList("s"), dbl.ruleNames);
		assertNotNull(dbl.atn);

		// Lexer layout with channel holes ("", "null") and modes
		InterpreterDataReader.InterpreterData lData = InterpreterDataReader.parseFile(writeTemp("l.interp",
			"token literal names:\nnull\n\ntoken symbolic names:\nID\n\nrule names:\nID\n\n"
			+ "channel names:\nDEFAULT_TOKEN_CHANNEL\nHIDDEN\nA\n\"\"\nZ\nnull\n\n"
			+ "mode names:\nDEFAULT_MODE\n\natn:\n" + atn + "\n").getAbsolutePath());
		assertEquals(Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN", "A", "", "Z", "null"), lData.channels);
		assertEquals(Collections.singletonList("DEFAULT_MODE"), lData.modes);
		assertNotNull(lData.atn);

		// All truncated / malformed / out-of-range char inputs
		String[] badInputs = {
			"not a valid header\n",
			"token names:\nA\n\n",
			"token names:\nA\n\natn:\n",
			"token literal names:\n'a'\n",
			"token literal names:\nnull\n\nNOT symbolic names:\n",
			"token literal names:\n\ntoken symbolic names:\nID\n",
			"token literal names:\nnull\n\ntoken symbolic names:\nA\n\nNOT rule names:\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\nchannel names:\nDEFAULT_TOKEN_CHANNEL\n",
			"token literal names:\nnull\n\ntoken symbolic names:\nID\n\nrule names:\nID\n\nchannel names:\nDEFAULT_TOKEN_CHANNEL\n\nnot modes:\natn:\n" + atn + "\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\nchannel names:\n\nmode names:\nDEFAULT_MODE\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\nnot_atn:\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\nnot-numbers\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n[3, 0\n",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n[]\n"
		};
		for (int i = 0; i < badInputs.length; i++) {
			final File f = writeTemp("bad-" + i + ".interp", badInputs[i]);
			assertThrows(RuntimeException.class, () -> InterpreterDataReader.parseFile(f.getAbsolutePath()));
		}
		for (String badVal : Arrays.asList("-1", "65536", "70000")) {
			final File f = writeTemp("oob-" + badVal + ".interp",
				"token literal names:\n\ntoken symbolic names:\n\nrule names:\nr\n\n\natn:\n[" + badVal + "]\n");
			IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> InterpreterDataReader.parseFile(f.getAbsolutePath()));
			assertTrue(ex.getMessage().contains(badVal));
		}
	}

	@Test
	public void utilsStringsFilesPredicatesAndOverflowGuards() throws IOException {
		List<String> abc = Arrays.asList("a", "b", "c");
		assertEquals("a, b, c", Utils.join(abc, ", "));
		assertEquals("a, b, c", Utils.join(abc.iterator(), ", "));
		assertEquals("a|b|c", Utils.join(new String[] { "a", "b", "c" }, "|"));
		assertEquals("", Utils.join(Collections.<String>emptyList(), ","));
		assertEquals("only", Utils.join(Collections.singletonList("only"), ","));
		assertEquals("", Utils.sequence(5, ""));
		assertEquals("", Utils.sequence(0, "x"));
		assertEquals("", Utils.sequence(-1, "ab"));
		assertEquals("xxx", Utils.sequence(3, "x"));
		assertThrows(OutOfMemoryError.class, () -> Utils.sequence(600_000_000, "abcd"));
		assertArrayEquals(new String[0], Utils.unpackNames(""));
		assertArrayEquals(new String[] { "a" }, Utils.unpackNames("a"));
		assertArrayEquals(new String[] { null, "x", null, "y", null }, Utils.unpackNames("\0x\0\0y\0"));
		assertNull(Utils.expandTabs(null, 4));
		assertEquals("a   b\n    ", Utils.expandTabs("a\tb\n\t", 4));
		String plainTabs = "plain text";
		assertSame(plainTabs, Utils.expandTabs(plainTabs, 4));
		assertThrows(IllegalArgumentException.class, () -> Utils.expandTabs("a\tb", 0));
		assertEquals("   ", Utils.spaces(3));
		assertEquals("", Utils.spaces(0));
		assertEquals("\n\n", Utils.newlines(2));
		assertEquals(3, Utils.count("banana", 'a'));
		assertEquals(0, Utils.count(null, 'a'));

		Integer one = Integer.valueOf(1);
		assertTrue(Utils.equals(null, null) && Utils.equals("a", "a") && Utils.equals(one, one));
		assertFalse(Utils.equals(null, "a") || Utils.equals("a", null) || Utils.equals("a", "b"));
		assertEquals(0, Utils.numNonnull(null));
		assertEquals(0, Utils.numNonnull(new Object[0]));
		assertEquals(2, Utils.numNonnull(new Object[] { "a", null, "b", null }));

		Utils.removeAllElements(null, "x");
		List<String> rem = new ArrayList<String>(Arrays.asList("a", "b", "a", "c"));
		Utils.removeAllElements(rem, "a");
		assertEquals(Arrays.asList("b", "c"), rem);

		assertEquals("a\u00B7b", Utils.escapeWhitespace("a b", true));
		assertEquals("a b", Utils.escapeWhitespace("a b", false));
		assertEquals("a\\tb\\nc\\rd", Utils.escapeWhitespace("a\tb\nc\rd", false));

		// Predicate removeAll (List & Iterable)
		List<Integer> nums = new ArrayList<Integer>(Arrays.asList(1, 2, 3, 4, 5));
		Utils.removeAll(nums, a -> a % 2 == 0);
		assertEquals(Arrays.asList(1, 3, 5), nums);
		Utils.removeAll(nums, a -> false);
		assertEquals(Arrays.asList(1, 3, 5), nums);
		Utils.removeAll(nums, a -> true);
		assertTrue(nums.isEmpty());
		Set<String> set = new LinkedHashSet<String>(Arrays.asList("a", "bb", "c"));
		Utils.removeAll((Iterable<String>) set, s -> s.length() > 1);
		assertEquals(new LinkedHashSet<String>(Arrays.asList("a", "c")), set);
		List<String> list2 = new ArrayList<String>(Arrays.asList("x", "yy"));
		Utils.removeAll((Iterable<String>) list2, s -> s.length() == 1);
		assertEquals(Collections.singletonList("yy"), list2);

		// toMap, toCharArray (BMP + supplementary), toSet(BitSet)
		Map<String, Integer> map = Utils.toMap(new String[] { "a", "b", "c" });
		assertEquals(Integer.valueOf(2), map.get("c"));
		assertTrue(Utils.toMap(new String[0]).isEmpty());
		assertNull(Utils.toCharArray(null));
		IntegerList bmp = new IntegerList();
		bmp.add('a');
		bmp.add('b');
		assertArrayEquals(new char[] { 'a', 'b' }, Utils.toCharArray(bmp));
		IntegerList supp = new IntegerList();
		supp.add('A');
		supp.add(0x1F600);
		supp.add('Z');
		assertEquals("A" + new String(Character.toChars(0x1F600)) + "Z", new String(Utils.toCharArray(supp)));
		BitSet bits = new BitSet();
		bits.set(1);
		bits.set(3);
		bits.set(5);
		assertEquals("{1, 3, 5}", Utils.toSet(bits).toString());
		assertTrue(Utils.toSet(new BitSet()).isNil());

		// File I/O, partial-read Reader, overflow guards
		File fEmpty = tmp.newFile("empty.txt");
		File fBytes = tmp.newFile("bytes.txt");
		Utils.writeFile(fBytes, "hello".getBytes(StandardCharsets.UTF_8));
		assertArrayEquals(new char[0], Utils.readFile(fEmpty.getAbsolutePath()));
		assertEquals("hello", new String(Utils.readFile(fBytes.getAbsolutePath())));
		String fUtf8 = tmp.newFile("utf8.txt").getAbsolutePath();
		Utils.writeFile(fUtf8, "hello-default");
		assertEquals("hello-default", new String(Utils.readFile(fUtf8)));
		Utils.writeFile(fUtf8, "\u4E2D\u6587\u00E9abc", "UTF-8");
		assertEquals("\u4E2D\u6587\u00E9abc", new String(Utils.readFile(fUtf8, "UTF-8")));
		final String badEncPath = fBytes.getAbsolutePath();
		assertThrows(IOException.class, () -> Utils.readFile(badEncPath, "NO-SUCH-CHARSET-XYZ"));

		final char[] payload = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();
		Reader chunked = new Reader() {
			int pos;
			@Override public int read(char[] cbuf, int off, int len) {
				if (pos >= payload.length) return -1;
				int n = Math.min(2, Math.min(len, payload.length - pos));
				System.arraycopy(payload, pos, cbuf, off, n);
				pos += n;
				return n;
			}
			@Override public void close() {}
		};
		assertArrayEquals(payload, Utils.readAllChars(chunked, 0));
		assertEquals(0, Utils.checkedInitialCapacity(0L));
		assertEquals(123, Utils.checkedInitialCapacity(123L));
		assertThrows(IOException.class, () -> Utils.checkedInitialCapacity(Integer.MAX_VALUE));
		assertEquals(256, Utils.growCharBuffer(0, 0));
		assertEquals(2, Utils.growCharBuffer(1, 1));
		assertEquals(150, Utils.growCharBuffer(100, 100));
		assertEquals(Integer.MAX_VALUE - 8, Utils.growCharBuffer(1_600_000_000, 1_600_000_000));
		assertThrows(OutOfMemoryError.class, () -> Utils.growCharBuffer(Integer.MAX_VALUE - 8, Integer.MAX_VALUE - 8));
	}

	@Test
	public void logManagerAndTestRigProxy() throws Exception {
		LogManager mgr = new LogManager();
		assertEquals("", mgr.toString());
		mgr.log("componentA", "hello");
		mgr.log("world");
		assertTrue(mgr.toString().contains("componentA") && mgr.toString().contains("world"));

		File out = tmp.newFile("test.log");
		mgr.save(out.getAbsolutePath());
		assertTrue(new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8).contains("hello"));

		String defFile = mgr.save();
		try {
			File f = new File(defFile);
			assertTrue(defFile.contains("antlr-") && defFile.endsWith(".log") && f.exists());
			assertTrue(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).contains("hello"));
		}
		finally {
			new File(defFile).delete();
		}

		FilenameFilter logFilter = (dir, name) -> name.startsWith("antlr-") && name.endsWith(".log");
		Set<String> prior = new HashSet<String>();
		File[] before = new File(".").listFiles(logFilter);
		if (before != null) {
			for (File f : before) prior.add(f.getName());
		}
		try {
			String printed = captureOut(() -> LogManager.main(new String[0]));
			assertTrue(printed.contains("atn") && printed.contains("test msg")
				&& printed.contains("dfa") && printed.contains("test msg 2"));
		}
		finally {
			File[] after = new File(".").listFiles(logFilter);
			if (after != null) {
				for (File f : after) {
					if (!prior.contains(f.getName())) f.delete();
				}
			}
		}

		// Deprecated TestRig proxy delegation & error handling
		checkTestRigProxy();
	}

	@SuppressWarnings("deprecation")
	private void checkTestRigProxy() throws Exception {
		new TestRig();
		try {
			org.antlr.v4.gui.TestRig.throwOnMain = false;
			final String[] args = { "SomeGrammar", "rule", "-tree", "-SLL" };
			String err = captureErr(() -> TestRig.main(args));
			assertTrue(err.contains("TestRig"));
			assertArrayEquals(args, org.antlr.v4.gui.TestRig.lastArgs);

			captureErr(() -> TestRig.main(new String[0]));
			assertEquals(0, org.antlr.v4.gui.TestRig.lastArgs.length);

			captureErr(() -> TestRig.main(null));
			assertNull(org.antlr.v4.gui.TestRig.lastArgs);

			org.antlr.v4.gui.TestRig.throwOnMain = true;
			String errThrow = captureErr(() -> TestRig.main(new String[] { "G", "r" }));
			assertTrue(errThrow.contains("Problems calling") || errThrow.contains("TestRig"));
		}
		finally {
			org.antlr.v4.gui.TestRig.throwOnMain = false;
			org.antlr.v4.gui.TestRig.lastArgs = null;
		}
	}

	@Test
	public void tuplesMurmurHashFuncPredicateArgsComparatorAndCancellation() throws Exception {
		new Utils();

		// Pair & Triple (Serializable + Tuple converters)
		Pair<String, Integer> p1 = new Pair<String, Integer>("k", 42);
		Pair<String, Integer> p2 = Pair.from(new Tuple2<String, Integer>("k", 42));
		assertEquals("k", p1.a);
		assertEquals(Integer.valueOf(42), p1.b);
		assertEquals(p1, p1);
		assertEquals(p1, p2);
		assertEquals(p1.hashCode(), p2.hashCode());
		assertEquals("(k, 42)", p1.toString());
		assertNotEquals(p1, "not-a-pair");
		assertNotEquals(p1, new Pair<String, Integer>("other", 42));
		assertNotEquals(p1, new Pair<String, Integer>("k", 43));
		assertEquals(new Tuple2<String, Integer>("k", 42), p1.toTuple2());

		java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
		try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(baos)) {
			oos.writeObject(p1);
		}
		try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(baos.toByteArray()))) {
			assertEquals(p1, ois.readObject());
		}

		Triple<String, Integer, Boolean> t1 = new Triple<String, Integer, Boolean>("a", 1, Boolean.TRUE);
		Triple<String, Integer, Boolean> t2 = Triple.from(new Tuple3<String, Integer, Boolean>("a", 1, Boolean.TRUE));
		assertEquals("a", t1.a);
		assertEquals(Integer.valueOf(1), t1.b);
		assertEquals(Boolean.TRUE, t1.c);
		assertEquals(t1, t1);
		assertEquals(t1, t2);
		assertEquals(t1.hashCode(), t2.hashCode());
		assertEquals("(a, 1, true)", t1.toString());
		assertNotEquals(t1, "not-a-triple");
		assertNotEquals(t1, new Triple<String, Integer, Boolean>("b", 1, Boolean.TRUE));
		assertNotEquals(t1, new Triple<String, Integer, Boolean>("a", 2, Boolean.TRUE));
		assertNotEquals(t1, new Triple<String, Integer, Boolean>("a", 1, Boolean.FALSE));
		assertEquals(new Tuple3<String, Integer, Boolean>("a", 1, Boolean.TRUE), t1.toTuple3());

		// Tuple2 & Tuple3
		Tuple2<String, Integer> t2a = Tuple.create("x", 2), t2b = Tuple.create("x", 2), t2c = Tuple.create("x", 3);
		assertEquals("(x, 2)", t2a.toString());
		assertTrue(t2a.equals(t2a) && t2a.equals(t2b));
		assertEquals(t2a.hashCode(), t2b.hashCode());
		assertFalse(t2a.equals(t2c) || t2a.equals(null) || t2a.equals("x"));
		assertNotEquals(t2a.hashCode(), t2c.hashCode());
		Tuple2<String, String> t2n1 = new Tuple2<String, String>(null, "b");
		assertTrue(t2n1.equals(new Tuple2<String, String>(null, "b")));
		assertFalse(t2n1.equals(new Tuple2<String, String>("a", null)));
		assertEquals(Tuple.create(null, null), Tuple.create(null, null));
		assertEquals(Tuple.create(null, null).hashCode(), Tuple.create(null, null).hashCode());

		Tuple3<String, Integer, Boolean> t3a = Tuple.create("a", 1, Boolean.TRUE);
		assertEquals("(a, 1, true)", t3a.toString());
		assertEquals("a", t3a.getItem1());
		assertEquals(Integer.valueOf(1), t3a.getItem2());
		assertEquals(Boolean.TRUE, t3a.getItem3());
		assertTrue(t3a.equals(t3a) && t3a.equals(Tuple.create("a", 1, Boolean.TRUE)));
		assertEquals(t3a.hashCode(), Tuple.create("a", 1, Boolean.TRUE).hashCode());
		assertFalse(t3a.equals(Tuple.create("a", 1, Boolean.FALSE)) || t3a.equals(null) || t3a.equals(t2a));
		Tuple3<String, String, String> t3n = Tuple.create(null, null, null);
		assertEquals(t3n, Tuple.create(null, null, null));
		assertEquals(t3n.hashCode(), Tuple.create(null, null, null).hashCode());
		assertFalse(t3n.equals(Tuple.create("a", null, null))
			|| t3n.equals(Tuple.create(null, "b", null))
			|| t3n.equals(Tuple.create(null, null, "c")));

		// MurmurHash
		assertEquals(0, MurmurHash.initialize());
		assertEquals(42, MurmurHash.initialize(42));
		assertEquals(MurmurHash.update(0, 0), MurmurHash.update(0, null));
		assertEquals(MurmurHash.update(0, "hello".hashCode()), MurmurHash.update(0, "hello"));
		int h = MurmurHash.update(MurmurHash.initialize(1), 99);
		assertNotEquals(MurmurHash.finish(h, 1), MurmurHash.finish(h, 2));
		String[] arr = { "a", "b", null };
		assertEquals(MurmurHash.hashCode(arr, 7), MurmurHash.hashCode(arr, 7));
		assertNotEquals(MurmurHash.hashCode(arr, 7), MurmurHash.hashCode(arr, 8));
		assertEquals(MurmurHash.finish(0, 0), MurmurHash.hashCode(new Object[0], 0));

		// Func0, Func1, Predicate
		Func0<Integer> f0 = () -> 42;
		Func1<String, Integer> f1 = s -> s.length();
		Predicate<String> p = s -> s != null && s.startsWith("a");
		assertEquals(Integer.valueOf(42), f0.eval());
		assertEquals(Integer.valueOf(3), f1.eval("abc"));
		assertTrue(p.eval("abc") && !p.eval("xyz") && !p.eval(null));

		// Args, ObjectEqualityComparator, ParseCancellationException
		Args.notNull("ok", "v");
		NullPointerException npe = assertThrows(NullPointerException.class, () -> Args.notNull("myParam", null));
		assertEquals("myParam cannot be null.", npe.getMessage());

		ObjectEqualityComparator cmp = ObjectEqualityComparator.INSTANCE;
		assertEquals(0, cmp.hashCode(null));
		assertEquals("abc".hashCode(), cmp.hashCode("abc"));
		assertTrue(cmp.equals(null, null) && cmp.equals("a", "a"));
		assertFalse(cmp.equals(null, "a") || cmp.equals("a", null) || cmp.equals("a", "b"));

		RuntimeException root = new RuntimeException("root");
		assertTrue(new ParseCancellationException() instanceof CancellationException);
		assertEquals("msg", new ParseCancellationException("msg").getMessage());
		assertSame(root, new ParseCancellationException(root).getCause());
		ParseCancellationException both = new ParseCancellationException("m", root);
		assertEquals("m", both.getMessage());
		assertSame(root, both.getCause());
	}
}
