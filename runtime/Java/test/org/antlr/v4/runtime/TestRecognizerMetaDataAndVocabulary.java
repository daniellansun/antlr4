/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link Recognizer} (vocabulary/rule maps, ClassValue
 * identity cache &amp; dynamic fallback, lock-free CAS error-listener lists,
 * token display, default UOE guards), {@link RuntimeMetaData} (version checks
 * and JVMS classfile {@code ConstantValue} / no-{@code <clinit>} contract),
 * and {@link VocabularyImpl}.
 */
public class TestRecognizerMetaDataAndVocabulary {
	private static final int ACC_PUBLIC_STATIC_FINAL = 0x0019;

	private static class BasicStubRecognizer extends Recognizer<Token, ATNSimulator> {
		private final String[] tokenNames;
		private final String[] ruleNames;

		BasicStubRecognizer(String[] tokenNames, String[] ruleNames) {
			this.tokenNames = tokenNames;
			this.ruleNames = ruleNames;
		}

		@Override @Deprecated public String[] getTokenNames() { return tokenNames; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public IntStream getInputStream() { return null; }
	}

	private static BasicStubRecognizer withLexerInterp(String[] tokenNames, String[] ruleNames, int maxToken) {
		BasicStubRecognizer r = new BasicStubRecognizer(tokenNames, ruleNames);
		ATN atn = new ATN(ATNType.LEXER, maxToken);
		atn.addState(new BasicState());
		r.setInterpreter(new LexerATNSimulator(atn));
		return r;
	}

	private static class StaticNamesParser extends Parser {
		private static final String[] RULES = { "r0", "r1" };
		private static final Vocabulary VOCAB = new VocabularyImpl(
			new String[] { null, "'a'" }, new String[] { null, "A" });
		StaticNamesParser() { super(null); }
		@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A" }; }
		@Override public String[] getRuleNames() { return RULES; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "Static.g4"; }
		@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
	}

	private static class DynamicNamesParser extends StaticNamesParser {
		private final String[] dynamicRules;
		DynamicNamesParser(String[] rules) { this.dynamicRules = rules; }
		@Override public String[] getRuleNames() { return dynamicRules; }
	}

	private static class CustomParserInterpreter extends ParserInterpreter {
		CustomParserInterpreter(Vocabulary vocab, List<String> ruleNames, ATN atn) {
			super("CustomInterp.g4", vocab, ruleNames, atn, null);
		}
	}

	/**
	 * Listener whose {@link #equals} hook injects a concurrent mutation on the
	 * first scan of {@link Recognizer#removeErrorListener}, deterministically
	 * driving the CAS failure/retry loop.
	 */
	private static final class CasMutatingListener extends BaseErrorListener {
		private final BasicStubRecognizer owner;
		private final ANTLRErrorListener<? super Token> extra;
		private boolean mutated;

		CasMutatingListener(BasicStubRecognizer owner, ANTLRErrorListener<? super Token> extra) {
			this.owner = owner;
			this.extra = extra;
		}

		@Override
		public boolean equals(Object obj) {
			if (!mutated && obj == this) {
				mutated = true;
				owner.addErrorListener(extra);
			}
			return obj == this;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(this);
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testRecognizerMapsStateDisplayPredicatesAndDefaultGuards() {
		BasicStubRecognizer r = withLexerInterp(new String[] { null, "'x'", "ID" }, new String[] { "s", "expr" }, 2);
		assertNotNull(r.getVocabulary());
		Map<String, Integer> tokMap = r.getTokenTypeMap();
		assertEquals(Integer.valueOf(Token.EOF), tokMap.get("EOF"));
		assertEquals(tokMap.get("EOF"), r.getTokenTypeMap().get("EOF"));
		assertEquals(Token.INVALID_TYPE, r.getTokenType("NOPE"));
		assertEquals(1, r.getTokenType("'x'"));
		assertEquals(2, r.getTokenType("ID"));

		Map<String, Integer> ruleMap = r.getRuleIndexMap();
		assertEquals(Integer.valueOf(0), ruleMap.get("s"));
		assertEquals(Integer.valueOf(1), ruleMap.get("expr"));
		assertSame(ruleMap, r.getRuleIndexMap());

		// Null ruleNames & unsupported serializedATN / tokenFactory guards
		final BasicStubRecognizer nullRules = withLexerInterp(new String[] { null, "A" }, null, 1);
		assertThrows(UnsupportedOperationException.class, () -> nullRules.getRuleIndexMap());
		assertThrows(UnsupportedOperationException.class, () -> nullRules.getSerializedATN());
		assertThrows(UnsupportedOperationException.class, () -> nullRules.getTokenFactory());
		assertThrows(UnsupportedOperationException.class, () -> nullRules.setTokenFactory(CommonTokenFactory.DEFAULT));

		// State, interpreter, ATN, defaults
		assertEquals(-1, r.getState());
		r.setState(42);
		assertEquals(42, r.getState());
		assertSame(r.getInterpreter().atn, r.getATN());
		ATN atn2 = new ATN(ATNType.LEXER, 1);
		atn2.addState(new BasicState());
		ATNSimulator nextInterp = new LexerATNSimulator(atn2);
		r.setInterpreter(nextInterp);
		assertSame(nextInterp, r.getInterpreter());
		assertSame(atn2, r.getATN());
		assertNull(r.getParseInfo());
		assertTrue(r.sempred(null, 0, 0));
		assertTrue(r.precpred(null, 0));
		r.action(null, 0, 0);
		assertEquals(-1, Recognizer.EOF);
		assertEquals("Stub.g4", r.getGrammarFileName());
		assertNull(r.getInputStream());

		// getErrorHeader & getTokenErrorDisplay
		CommonToken tok = new CommonToken(1, "hi");
		tok.setLine(3);
		tok.setCharPositionInLine(7);
		RecognitionException re = new RecognitionException(r, null, null) {};
		re.setOffendingToken(r, tok);
		assertEquals("line 3:7", r.getErrorHeader(re));
		assertEquals("<no token>", r.getTokenErrorDisplay(null));
		assertEquals("'hi'", r.getTokenErrorDisplay(new CommonToken(1, "hi")));
		CommonToken eof = new CommonToken(Token.EOF);
		eof.setText(null);
		assertEquals("'<EOF>'", r.getTokenErrorDisplay(eof));
		CommonToken noText = new CommonToken(5);
		noText.setText(null);
		assertEquals("'<5>'", r.getTokenErrorDisplay(noText));
		String wsDisplay = r.getTokenErrorDisplay(new CommonToken(1, "a\nb\rc\td"));
		assertTrue(wsDisplay.contains("\\n") && wsDisplay.contains("\\r") && wsDisplay.contains("\\t"));
	}

	@Test
	public void testRecognizerClassValueIdentityCacheAndDynamicFallback() {
		StaticNamesParser r1 = new StaticNamesParser();
		StaticNamesParser r2 = new StaticNamesParser();
		Map<String, Integer> tok1 = r1.getTokenTypeMap();
		assertSame(tok1, r2.getTokenTypeMap());
		assertEquals(Integer.valueOf(1), tok1.get("A"));
		assertEquals(Integer.valueOf(1), tok1.get("'a'"));
		assertSame(r1.getRuleIndexMap(), r2.getRuleIndexMap());

		DynamicNamesParser d1 = new DynamicNamesParser(new String[] { "x" });
		DynamicNamesParser d2 = new DynamicNamesParser(new String[] { "y", "z" });
		assertEquals(Integer.valueOf(0), d1.getRuleIndexMap().get("x"));
		assertEquals(Integer.valueOf(1), d2.getRuleIndexMap().get("z"));
		assertNotNull(d1.getTokenTypeMap());

		// ParserInterpreter & LexerInterpreter subclasses start in DYNAMIC mode
		ATN interpAtn = new ATN(ATNType.PARSER, 2);
		Vocabulary vA = new VocabularyImpl(new String[] { null, "'x'" }, new String[] { null, "X" });
		Vocabulary vB = new VocabularyImpl(new String[] { null, "'y'" }, new String[] { null, "Y" });
		CustomParserInterpreter pi1 = new CustomParserInterpreter(vA, Collections.singletonList("p1"), interpAtn);
		CustomParserInterpreter pi2 = new CustomParserInterpreter(vB, Collections.singletonList("p2"), interpAtn);
		assertEquals(Integer.valueOf(1), pi1.getTokenTypeMap().get("X"));
		assertEquals(Integer.valueOf(1), pi2.getTokenTypeMap().get("Y"));
		assertEquals(Integer.valueOf(0), pi1.getRuleIndexMap().get("p1"));
		assertEquals(Integer.valueOf(0), pi2.getRuleIndexMap().get("p2"));
		ClassValue<Recognizer.IdentityCacheSlot> cv = Recognizer.IdentityCacheSlot.newClassCache();
		assertSame(Recognizer.IdentityCacheSlot.DYNAMIC, cv.get(CustomParserInterpreter.class).state);

		ATN emptyLexAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState lms = new TokensStartState();
		emptyLexAtn.addState(lms);
		emptyLexAtn.modeToStartState.add(lms);
		emptyLexAtn.ruleToStartState = new RuleStartState[0];
		emptyLexAtn.ruleToStopState = new RuleStopState[0];
		emptyLexAtn.ruleToTokenType = new int[0];
		emptyLexAtn.modeToDFA = new DFA[] { new DFA(lms, 0) };
		LexerInterpreter lexSub = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"),
			emptyLexAtn, CharStreams.fromString("")) {};
		assertNotNull(lexSub.getTokenTypeMap());
		lexSub.removeErrorListener(null);
	}

	@Test
	public void testLockFreeErrorListenersCasRetryAndConcurrency() throws Exception {
		// 1. hasNoErrorListeners on LexerInterpreter + add/remove edges
		LexerInterpreter lexer = new LexerInterpreter("L",
			new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" }),
			Collections.singletonList("A"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"),
			new AtnBuilder().atom(1, 'a').build(), CharStreams.fromString("a"));
		assertFalse(lexer.hasNoErrorListeners());
		lexer.removeErrorListeners();
		assertTrue(lexer.hasNoErrorListeners());
		assertEquals("a", lexer.nextToken().getText());

		final BasicStubRecognizer r = withLexerInterp(new String[] { null, "A" }, new String[] { "r" }, 1);
		assertThrows(NullPointerException.class, () -> r.addErrorListener(null));
		r.removeErrorListeners();
		r.removeErrorListeners(); // idempotent when already empty
		BaseErrorListener l1 = new BaseErrorListener();
		BaseErrorListener l2 = new BaseErrorListener();
		BaseErrorListener l3 = new BaseErrorListener();
		r.addErrorListener(l1);
		r.addErrorListener(l2);
		r.addErrorListener(l3);
		r.removeErrorListener(new BaseErrorListener());
		r.removeErrorListener(null);
		assertEquals(3, r.getErrorListeners().size());
		r.removeErrorListener(l2);
		assertEquals(Arrays.<ANTLRErrorListener<? super Token>>asList(l1, l3), r.getErrorListeners());
		r.removeErrorListener(l3); // removes tail element (tail == 0 branch)
		r.removeErrorListener(l1);
		assertTrue(r.getErrorListeners().isEmpty());
		r.addErrorListener(ConsoleErrorListener.INSTANCE);
		assertNotNull(r.getErrorListenerDispatch());
		VocabularyImpl nullDisp = new VocabularyImpl(
			new String[] { null, "'a'" }, new String[] { null, "A" }, new String[] { null, null });
		assertEquals("'a'", nullDisp.getDisplayName(1));

		// 2. Deterministic CAS retry on removeErrorListener
		BasicStubRecognizer casRec = withLexerInterp(new String[] { null, "A" }, new String[] { "r" }, 1);
		casRec.removeErrorListeners();
		BaseErrorListener extra = new BaseErrorListener();
		CasMutatingListener target = new CasMutatingListener(casRec, extra);
		casRec.addErrorListener(target);
		casRec.removeErrorListener(target);
		assertEquals(1, casRec.getErrorListeners().size());
		assertTrue(casRec.getErrorListeners().contains(extra));

		// 3. 4-thread concurrent add/remove CAS contention
		final BasicStubRecognizer shared = withLexerInterp(new String[] { null, "A" }, new String[] { "r" }, 1);
		shared.removeErrorListeners();
		final int threadCount = 4;
		final CyclicBarrier start = new CyclicBarrier(threadCount);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		Thread[] threads = new Thread[threadCount];
		for (int t = 0; t < threadCount; t++) {
			final BaseErrorListener listener = new BaseErrorListener();
			threads[t] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						for (int i = 0; i < 400; i++) {
							shared.addErrorListener(listener);
							shared.removeErrorListener(listener);
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			}, "recognizer-cas-" + t);
			threads[t].start();
		}
		for (Thread th : threads) {
			th.join(10_000L);
			assertFalse("Worker timed out", th.isAlive());
		}
		assertNull("Unexpected worker exception: " + failure.get(), failure.get());
		assertTrue(shared.getErrorListeners().isEmpty());
	}

	@Test
	public void testRuntimeMetaDataVersionChecksAndClassfileConstantValueContract() throws Exception {
		String packaged = loadPackagedVersion();
		assertNotNull(RuntimeMetaData.VERSION);
		assertEquals(RuntimeMetaData.VERSION, RuntimeMetaData.getRuntimeVersion());
		assertFalse(RuntimeMetaData.VERSION.trim().isEmpty());
		assertFalse(RuntimeMetaData.VERSION.contains("${"));
		assertTrue(RuntimeMetaData.VERSION.startsWith("4.13"));
		assertEquals(packaged, RuntimeMetaData.VERSION);

		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2.25-SNAPSHOT"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13-SNAPSHOT"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.0-beta1"));
		assertEquals("4", RuntimeMetaData.getMajorMinorVersion("4"));
		assertEquals("", RuntimeMetaData.getMajorMinorVersion(""));

		ByteArrayOutputStream okBuf = new ByteArrayOutputStream();
		PrintStream okOut = new PrintStream(okBuf);
		RuntimeMetaData.checkVersion("4.13.2", "4.13.1", okOut);
		RuntimeMetaData.checkVersion(RuntimeMetaData.VERSION, RuntimeMetaData.VERSION, okOut);
		RuntimeMetaData.checkVersion(null, null, okOut);
		assertEquals("", okBuf.toString());

		ByteArrayOutputStream warnBuf = new ByteArrayOutputStream();
		RuntimeMetaData.checkVersion("4.9.0", "4.12.0", new PrintStream(warnBuf));
		String warnings = warnBuf.toString();
		assertTrue(warnings.contains("ANTLR Tool version 4.9.0"));
		assertTrue(warnings.contains("ANTLR Runtime version 4.12.0"));
		RuntimeMetaData.checkVersion(RuntimeMetaData.VERSION, RuntimeMetaData.VERSION);

		// Package-private final RuntimeVersion + JVMS classfile verification (major 52, ConstantValue, no <clinit>)
		int helperMods = RuntimeVersion.class.getModifiers();
		assertFalse(Modifier.isPublic(helperMods));
		assertFalse(Modifier.isProtected(helperMods));
		assertTrue(Modifier.isFinal(helperMods));

		byte[] classBytes = readClassBytes(RuntimeMetaData.class, "RuntimeMetaData.class");
		try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(classBytes))) {
			assertEquals(0xCAFEBABE, dis.readInt());
			dis.readUnsignedShort(); // minor
			assertEquals("RuntimeMetaData.class must target Java 8 bytecode (major 52)", 52, dis.readUnsignedShort());
			ConstantPoolStrings cp = readConstantPoolStrings(dis);
			skipFully(dis, 6); // access_flags, this_class, super_class
			skipFully(dis, dis.readUnsignedShort() * 2); // interfaces

			String cv = readVersionConstantValue(dis, cp);
			assertEquals(RuntimeMetaData.VERSION, cv);
			assertEquals(packaged, cv);
			assertNoClassInitializer(dis, cp.utf8);
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testVocabularyImplContractsDefensiveCopiesAndBuildTokenNames() {
		Vocabulary empty = VocabularyImpl.EMPTY_VOCABULARY;
		assertEquals("EOF", empty.getSymbolicName(Token.EOF));
		assertEquals("EOF", empty.getDisplayName(Token.EOF));
		assertEquals("0", empty.getDisplayName(Token.INVALID_TYPE));
		assertNull(empty.getLiteralName(1));
		assertNull(empty.getSymbolicName(1));
		assertEquals(-1, empty.getMaxTokenType());
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getLiteralNames().length);
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getSymbolicNames().length);
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getDisplayNames().length);

		String[] lits = { null, "'+'", "'-'" };
		String[] syms = { null, "PLUS", "MINUS" };
		String[] disp = { null, "PLUS_D", "MINUS_D" };
		VocabularyImpl v = new VocabularyImpl(lits, syms);
		assertEquals(2, v.getMaxTokenType());
		assertEquals("'+'", v.getLiteralName(1));
		assertEquals("PLUS", v.getSymbolicName(1));
		assertEquals("'+'", v.getDisplayName(1));
		assertEquals("99", v.getDisplayName(99));

		VocabularyImpl vDisp = new VocabularyImpl(lits, syms, disp);
		assertEquals("PLUS_D", vDisp.getDisplayName(1));
		String[] gotLits = vDisp.getLiteralNames();
		assertArrayEquals(lits, gotLits);
		assertArrayEquals(syms, vDisp.getSymbolicNames());
		assertArrayEquals(disp, vDisp.getDisplayNames());
		assertNotSame(lits, gotLits);
		gotLits[1] = "MUTATED";
		assertEquals("'+'", vDisp.getLiteralName(1));

		VocabularyImpl allNull = new VocabularyImpl(null, null, null);
		assertEquals(-1, allNull.getMaxTokenType());
		assertEquals("0", allNull.getDisplayName(0));

		assertSame(VocabularyImpl.EMPTY_VOCABULARY, VocabularyImpl.fromTokenNames(null));
		assertSame(VocabularyImpl.EMPTY_VOCABULARY, VocabularyImpl.fromTokenNames(new String[0]));
		Vocabulary classified = VocabularyImpl.fromTokenNames(new String[] { "<INVALID>", "ID", "'//'", "rule_ref", "", null });
		assertEquals("ID", classified.getSymbolicName(1));
		assertNull(classified.getLiteralName(1));
		assertEquals("'//'", classified.getLiteralName(2));
		assertNull(classified.getSymbolicName(2));
		assertNull(classified.getLiteralName(3));
		assertNull(classified.getSymbolicName(3));
		assertEquals("rule_ref", classified.getDisplayName(3));
		assertNull(classified.getLiteralName(4));
		assertNull(classified.getSymbolicName(4));

		VocabularyImpl buildVocab = new VocabularyImpl(
			new String[] { null, "'+'", null, null },
			new String[] { null, "PLUS", "ID", null });
		assertArrayEquals(new String[] { "<INVALID>", "'+'", "ID", "<INVALID>" },
			VocabularyImpl.buildTokenNames(buildVocab, 4));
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
			assertNotNull(in);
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
				case 1:
					utf8[i++] = dis.readUTF();
					break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
					skipFully(dis, 4);
					i++;
					break;
				case 5: case 6:
					skipFully(dis, 8);
					i += 2;
					break;
				case 7: case 16: case 19: case 20:
					skipFully(dis, 2);
					i++;
					break;
				case 8:
					stringUtf8Idx[i++] = dis.readUnsignedShort();
					break;
				case 15:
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
				assertEquals(ACC_PUBLIC_STATIC_FINAL, accessFlags & ACC_PUBLIC_STATIC_FINAL);
				assertEquals("Ljava/lang/String;", descriptor);
			}
			int attrsCount = dis.readUnsignedShort();
			for (int a = 0; a < attrsCount; a++) {
				String attrName = cp.utf8[dis.readUnsignedShort()];
				int attrLen = dis.readInt();
				if ("VERSION".equals(name) && "ConstantValue".equals(attrName)) {
					assertEquals(2, attrLen);
					int cvIndex = dis.readUnsignedShort();
					assertTrue(cvIndex > 0 && cvIndex < cp.stringUtf8Idx.length);
					int utf8Index = cp.stringUtf8Idx[cvIndex];
					assertTrue(utf8Index > 0);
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
			dis.readUnsignedShort();
			String name = utf8[dis.readUnsignedShort()];
			dis.readUnsignedShort();
			assertNotEquals("RuntimeMetaData.class must not emit <clinit>", "<clinit>", name);
			int attrsCount = dis.readUnsignedShort();
			for (int a = 0; a < attrsCount; a++) {
				dis.readUnsignedShort();
				skipFully(dis, dis.readInt());
			}
		}
	}

	private static void skipFully(DataInputStream dis, int bytes) throws IOException {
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

	@Test(timeout = 30000)
	public void testRecognizerRemoveNullListenerAndConcurrentAddCasRetry() throws Exception {
		final Recognizer<Token, ATNSimulator> rec = new Recognizer<Token, ATNSimulator>() {
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "R.g4"; }
			@Override public ATN getATN() { return null; }
			@Override public IntStream getInputStream() { return null; }
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
			@Override public void setTokenFactory(TokenFactory input) { }
		};
		// removeErrorListener(null) exercises listener == null branch (Recognizer.java:425)
		rec.removeErrorListener(null);
		assertEquals(1, rec.getErrorListeners().size());

		// Concurrent addErrorListener CAS contention exercises retry branch (Recognizer.java:406, 410)
		final int threads = 4;
		final int rounds = 200;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final Thread[] workers = new Thread[threads];
		for (int i = 0; i < threads; i++) {
			workers[i] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < rounds; r++) {
							barrier.await(15, TimeUnit.SECONDS);
							rec.addErrorListener(new BaseErrorListener());
						}
					}
					catch (Throwable t) {
						err.compareAndSet(null, t);
						for (Thread w : workers) {
							if (w != null && w != Thread.currentThread()) {
								w.interrupt();
							}
						}
					}
				}
			}, "rec-cas-" + i);
			workers[i].start();
		}
		boolean anyHung = false;
		try {
			for (Thread w : workers) {
				w.join(15_000L);
			}
		}
		finally {
			for (Thread w : workers) {
				if (w != null && w.isAlive()) {
					anyHung = true;
				}
			}
			if (anyHung) {
				for (Thread w : workers) {
					if (w != null && w.isAlive()) {
						w.interrupt();
					}
				}
				boolean interrupted = false;
				for (Thread w : workers) {
					if (w != null && w.isAlive()) {
						try {
							w.join(5_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
					}
				}
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("worker threads must not hang", anyHung);
		assertNull("unexpected worker error: " + err.get(), err.get());
		assertEquals(1 + threads * rounds, rec.getErrorListeners().size());
	}
}
