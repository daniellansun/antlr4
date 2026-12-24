/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Pair;
import org.antlr.v4.runtime.misc.Triple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.misc.Tuple3;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive tests for Chunk 7 {@code A4} (additive {@code org.antlr:4.13.2}
 * API compatibility bridge) and {@code E1} (zero-happy-path-cost continuation,
 * source-line, lexer, and missing-separator diagnostics).
 */
public class TestChunk7ApiCompatibilityAndDiagnostics {

	private static final int T_LPAREN = 1;
	private static final int T_RPAREN = 2;
	private static final int T_COMMA = 3;
	private static final int T_ID = 4;
	private static final int T_INT = 5;
	private static final int T_STR = 6;
	private static final int T_BOOL = 7;
	private static final int T_SEMI = 8;

	private static final String[] LITERALS = new String[] {
		null, "'('", "')'", "','", null, null, null, null, "';'"
	};
	private static final String[] SYMBOLICS = new String[] {
		null, "LPAREN", "RPAREN", "COMMA", "ID", "INT", "STR", "BOOL", "SEMI"
	};
	private static final Vocabulary VOCAB = new VocabularyImpl(LITERALS, SYMBOLICS);

	private static final class SimpleParser extends Parser {
		private final ATN atn;
		private final String[] rules;
		boolean sempredResult = true;

		SimpleParser(TokenStream input, ATN atn, String[] rules) {
			super(input);
			this.atn = atn;
			this.rules = rules;
			if (atn != null) {
				setInterpreter(new ParserATNSimulator(this, atn));
			}
		}

		@Override public String[] getTokenNames() { return SYMBOLICS; }
		@Override public String[] getRuleNames() { return rules; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "Simple.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return sempredResult; }
	}

	private static final class SimpleLexer extends Lexer {
		private final String[] modes;

		SimpleLexer(CharStream input, String[] modes) {
			super(input);
			this.modes = modes;
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[0]; }
		@Override public String[] getModeNames() { return modes; }
		@Override public String getGrammarFileName() { return "SimpleLexer.g4"; }
		@Override public ATN getATN() { return null; }
	}

	@Test
	public void testA4CharStreamsPathZipFsAndStream3Arg() throws Exception {
		Path tmpDir = Files.createTempDirectory("antlr4-a4-charstreams");
		try {
			// Default filesystem UTF-8 and ISO-8859-1
			Path utf8File = tmpDir.resolve("utf8.txt");
			Files.write(utf8File, "hello \u4e16\u754c \uD83D\uDE00".getBytes(StandardCharsets.UTF_8));
			CharStream cs1 = CharStreams.fromPath(utf8File);
			assertEquals("hello \u4e16\u754c \uD83D\uDE00", cs1.getText(Interval.of(0, cs1.size() - 1)));
			assertEquals(utf8File.toString(), cs1.getSourceName());

			Path latinFile = tmpDir.resolve("latin.txt");
			Files.write(latinFile, "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1));
			CharStream cs2 = CharStreams.fromPath(latinFile, StandardCharsets.ISO_8859_1);
			assertEquals("caf\u00e9", cs2.getText(Interval.of(0, cs2.size() - 1)));

			// Non-default NIO FileSystem (ZipFileSystem)
			Path zipPath = tmpDir.resolve("sample.zip");
			URI zipUri = URI.create("jar:" + zipPath.toUri());
			try (FileSystem zfs = FileSystems.newFileSystem(zipUri, Collections.singletonMap("create", "true"))) {
				Path inside = zfs.getPath("/dir/inside.txt");
				Files.createDirectories(inside.getParent());
				Files.write(inside, "zip-content".getBytes(StandardCharsets.UTF_8));
				CharStream csZip = CharStreams.fromPath(inside);
				assertEquals("zip-content", csZip.getText(Interval.of(0, csZip.size() - 1)));
			}

			// 3-arg fromStream(InputStream, Charset, long)
			byte[] raw = "stream-data".getBytes(StandardCharsets.UTF_8);
			CharStream cs3 = CharStreams.fromStream(new ByteArrayInputStream(raw), StandardCharsets.UTF_8, raw.length);
			assertEquals("stream-data", cs3.getText(Interval.of(0, cs3.size() - 1)));
			assertEquals(IntStream.UNKNOWN_SOURCE_NAME, cs3.getSourceName());
		}
		finally {
			try (java.util.stream.Stream<Path> walk = Files.walk(tmpDir)) {
				List<Path> paths = new ArrayList<>();
				walk.sorted(Collections.reverseOrder()).forEach(paths::add);
				for (Path p : paths) {
					Files.deleteIfExists(p);
				}
			}
		}
	}

	@Test
	public void testA4RuntimeMetaDataVersionAndChecks() {
		assertNotNull(RuntimeMetaData.VERSION);
		assertEquals(RuntimeMetaData.VERSION, RuntimeMetaData.getRuntimeVersion());
		assertTrue("RuntimeMetaData.VERSION should start with 4.13", RuntimeMetaData.VERSION.startsWith("4.13"));

		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2.24"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2.24-SNAPSHOT"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2"));
		// The build-generated compile-time VERSION constant must track ${project.version} (filtered into the resource)
		java.util.Properties props = new java.util.Properties();
		try (java.io.InputStream in = RuntimeMetaData.class.getResourceAsStream("/META-INF/antlr4-runtime.properties")) {
			assertNotNull(in);
			props.load(in);
		}
		catch (java.io.IOException e) {
			throw new RuntimeException(e);
		}
		assertEquals(props.getProperty("version"), RuntimeMetaData.VERSION);
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13-SNAPSHOT"));
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.0-beta1"));
		assertEquals("4", RuntimeMetaData.getMajorMinorVersion("4"));
		assertEquals("", RuntimeMetaData.getMajorMinorVersion(""));

		// Compatible patch versions emit 0 warnings
		ByteArrayOutputStream okBuf = new ByteArrayOutputStream();
		PrintStream okOut = new PrintStream(okBuf);
		RuntimeMetaData.checkVersion("4.13.2", "4.13.1", okOut);
		RuntimeMetaData.checkVersion(RuntimeMetaData.VERSION, RuntimeMetaData.VERSION, okOut);
		RuntimeMetaData.checkVersion(null, null, okOut);
		assertEquals("", okBuf.toString());

		// Incompatible tool & compile-time versions emit both warnings
		ByteArrayOutputStream warnBuf = new ByteArrayOutputStream();
		RuntimeMetaData.checkVersion("4.9.0", "4.12.0", new PrintStream(warnBuf));
		String warnings = warnBuf.toString();
		assertTrue(warnings.contains("ANTLR Tool version 4.9.0"));
		assertTrue(warnings.contains("ANTLR Runtime version 4.12.0"));

		// Public 2-arg overload smoke test with matching versions (no stderr noise)
		RuntimeMetaData.checkVersion(RuntimeMetaData.VERSION, RuntimeMetaData.VERSION);
	}

	@Test
	public void testA4VocabularyIntervalSetPairTripleParserRecognizerParseTree() throws Exception {
		// 1. VocabularyImpl defensive copies + empty arrays
		String[] lits = new String[] { null, "'a'" };
		String[] syms = new String[] { null, "A" };
		String[] disp = new String[] { null, "A_DISP" };
		VocabularyImpl v = new VocabularyImpl(lits, syms, disp);
		String[] gotLits = v.getLiteralNames();
		String[] gotSyms = v.getSymbolicNames();
		String[] gotDisp = v.getDisplayNames();
		assertArrayEquals(lits, gotLits);
		assertArrayEquals(syms, gotSyms);
		assertArrayEquals(disp, gotDisp);
		assertNotSame(lits, gotLits);
		gotLits[1] = "CORRUPTED";
		assertEquals("'a'", v.getLiteralName(1));
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getLiteralNames().length);
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getSymbolicNames().length);
		assertEquals(0, VocabularyImpl.EMPTY_VOCABULARY.getDisplayNames().length);

		// 2. IntervalSet.get(int) O(numIntervals) + overflow-safe full int range
		IntervalSet is = new IntervalSet();
		is.add(10, 12); // indices 0,1,2 -> 10,11,12
		is.add(20, 21); // indices 3,4 -> 20,21
		assertEquals(-1, is.get(-1));
		assertEquals(10, is.get(0));
		assertEquals(12, is.get(2));
		assertEquals(20, is.get(3));
		assertEquals(21, is.get(4));
		assertEquals(-1, is.get(5));

		IntervalSet huge = IntervalSet.of(Integer.MIN_VALUE, Integer.MAX_VALUE);
		assertEquals(Integer.MIN_VALUE, huge.get(0));
		assertEquals(Integer.MIN_VALUE + 100, huge.get(100));

		// 3. Pair & Triple + Serializable + Tuple converters
		Pair<String, Integer> p1 = new Pair<>("k", 42);
		Pair<String, Integer> p2 = Pair.from(new Tuple2<>("k", 42));
		assertEquals("k", p1.a);
		assertEquals(Integer.valueOf(42), p1.b);
		assertEquals(p1, p1);
		assertEquals(p1, p2);
		assertEquals(p1.hashCode(), p2.hashCode());
		assertEquals("(k, 42)", p1.toString());
		assertNotEquals(p1, "not-a-pair");
		assertNotEquals(p1, new Pair<>("other", 42));
		assertNotEquals(p1, new Pair<>("k", 43));
		assertEquals(new Tuple2<>("k", 42), p1.toTuple2());

		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
			oos.writeObject(p1);
		}
		try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
			assertEquals(p1, ois.readObject());
		}

		Triple<String, Integer, Boolean> t1 = new Triple<>("a", 1, Boolean.TRUE);
		Triple<String, Integer, Boolean> t2 = Triple.from(new Tuple3<>("a", 1, Boolean.TRUE));
		assertEquals("a", t1.a);
		assertEquals(Integer.valueOf(1), t1.b);
		assertEquals(Boolean.TRUE, t1.c);
		assertEquals(t1, t1);
		assertEquals(t1, t2);
		assertEquals(t1.hashCode(), t2.hashCode());
		assertEquals("(a, 1, true)", t1.toString());
		assertNotEquals(t1, "not-a-triple");
		assertNotEquals(t1, new Triple<>("b", 1, Boolean.TRUE));
		assertNotEquals(t1, new Triple<>("a", 2, Boolean.TRUE));
		assertNotEquals(t1, new Triple<>("a", 1, Boolean.FALSE));
		assertEquals(new Tuple3<>("a", 1, Boolean.TRUE), t1.toTuple3());

		// 4. ParserRuleContext.EMPTY & IterativeParseTreeWalker declared walk()
		assertSame(ParserRuleContext.EMPTY, ParserRuleContext.emptyContext());
		assertSame(ParserRuleContext.class, ParserRuleContext.EMPTY.getClass());
		assertNotNull(IterativeParseTreeWalker.class.getDeclaredMethod("walk", ParseTreeListener.class, ParseTree.class));

		// 5. ParseTree default setParent throws UOE on minimal impl
		ParseTree minimalTree = new ParseTree() {
			@Override public ParseTree getParent() { return null; }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public Object getPayload() { return null; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public String toStringTree() { return ""; }
			@Override public String toStringTree(Parser parser) { return ""; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return null; }
			@Override public String getText() { return ""; }
		};
		try {
			minimalTree.setParent(ParserRuleContext.EMPTY);
			fail("Expected UnsupportedOperationException from default ParseTree.setParent");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}

		// 6. Recognizer default getTokenFactory/setTokenFactory throw UOE
		Recognizer<Token, ATNSimulator> minimalRec = new Recognizer<Token, ATNSimulator>() {
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "Min.g4"; }
			@Override public ATN getATN() { return null; }
			@Override public IntStream getInputStream() { return null; }
		};
		try {
			minimalRec.getTokenFactory();
			fail("Expected UOE from Recognizer.getTokenFactory");
		}
		catch (UnsupportedOperationException expected) {}
		try {
			minimalRec.setTokenFactory(CommonTokenFactory.DEFAULT);
			fail("Expected UOE from Recognizer.setTokenFactory");
		}
		catch (UnsupportedOperationException expected) {}

		// 7. Parser.getTokenStream / setTokenStream / setTokenFactory / dumpDFA(PrintStream) & RecognitionException.getCtx
		ATN atn = new ATN(ATNType.PARSER, T_SEMI);
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0; atn.addState(d0);
		BasicBlockStartState d1 = new BasicBlockStartState(); d1.ruleIndex = 0; atn.addState(d1);
		atn.defineDecisionState(d0);
		atn.defineDecisionState(d1);
		DFA dfa0 = new DFA(d0, 0);
		DFA dfa1 = new DFA(d1, 1);
		DFAState s0 = dfa0.addState(new DFAState(dfa0, new ATNConfigSet()));
		dfa0.s0.set(s0);
		DFAState s1 = dfa1.addState(new DFAState(dfa1, new ATNConfigSet()));
		dfa1.s0.set(s1);
		atn.decisionToDFA = new DFA[] { dfa0, dfa1 };

		ListTokenSource src = new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_ID, "x")));
		CommonTokenStream ts1 = new CommonTokenStream(src);
		CommonTokenStream ts2 = new CommonTokenStream(src);
		SimpleParser parser = new SimpleParser(ts1, atn, new String[] { "r0" });
		assertSame(ts1, parser.getTokenStream());
		parser.setTokenStream(ts2);
		assertSame(ts2, parser.getTokenStream());

		CommonTokenFactory customFactory = new CommonTokenFactory(true);
		parser.setTokenFactory(customFactory);
		assertSame(customFactory, parser.getTokenFactory());

		ByteArrayOutputStream dfaOut = new ByteArrayOutputStream();
		parser.dumpDFA(new PrintStream(dfaOut));
		String dumped = dfaOut.toString();
		assertTrue(dumped.contains("Decision 0:"));
		assertTrue(dumped.contains("Decision 1:"));

		ParserRuleContext ctx = new ParserRuleContext(null, 7);
		RecognitionException re = new RecognitionException(parser, ts2, ctx);
		assertSame(ctx, re.getCtx());
	}

	@Test
	public void testE1ExpectedContinuationsAndResilientReportNoViableAlt() {
		// Grammar:
		//   r0 (stmt): '(' r1 ';' ;
		//   r1 (expr): ID | INT | STR | BOOL ;
		ATN atn = new ATN(ATNType.PARSER, T_SEMI);
		RuleStartState r0Start = add(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = add(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = add(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = add(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };

		BasicState callR1 = add(atn, new BasicState(), 0);
		BasicState afterR1 = add(atn, new BasicState(), 0);
		r0Start.addTransition(new AtomTransition(callR1, T_LPAREN));
		callR1.addTransition(new RuleTransition(r1Start, 1, 0, afterR1));
		afterR1.addTransition(new AtomTransition(r0Stop, T_SEMI));

		BasicBlockStartState dec = add(atn, new BasicBlockStartState(), 1);
		BlockEndState end = add(atn, new BlockEndState(), 1);
		dec.endState = end;
		r1Start.addTransition(new EpsilonTransition(dec));
		BasicState sId = add(atn, new BasicState(), 1);
		BasicState sInt = add(atn, new BasicState(), 1);
		BasicState sStr = add(atn, new BasicState(), 1);
		BasicState sBool = add(atn, new BasicState(), 1);
		dec.addTransition(new EpsilonTransition(sId));
		dec.addTransition(new EpsilonTransition(sInt));
		dec.addTransition(new EpsilonTransition(sStr));
		dec.addTransition(new EpsilonTransition(sBool));
		sId.addTransition(new AtomTransition(end, T_ID));
		sInt.addTransition(new AtomTransition(end, T_INT));
		sStr.addTransition(new AtomTransition(end, T_STR));
		sBool.addTransition(new AtomTransition(end, T_BOOL));
		end.addTransition(new EpsilonTransition(r1Stop));
		atn.defineDecisionState(dec);
		atn.clearDFA();
		atn.getStaticSummary();

		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_COMMA, ","))));
		Token badTok = ts.LT(1);
		SimpleParser parser = new SimpleParser(ts, atn, new String[] { "stmt", "expr" });
		parser.setState(dec.stateNumber);
		ParserRuleContext r0Ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		ParserRuleContext r1Ctx = new ParserRuleContext(r0Ctx, callR1.stateNumber);
		parser._ctx = r1Ctx;

		// 1. Static 0xFF expected certificate returned directly
		IntervalSet cert = IntervalSet.of(T_ID, T_INT);
		NoViableAltException nvaeStatic = new NoViableAltException(parser, ts, badTok, badTok, null, r1Ctx, cert);
		assertSame(cert, nvaeStatic.getExpectedContinuationTokens());

		// 2. Dead-end configs: non-epsilon summary fast path + false-predicate filtering + RuleStopState caller FOLLOW!
		ATNConfigSet deadEnds = new ATNConfigSet();
		deadEnds.add(ATNConfig.create(sId, 1, PredictionContext.EMPTY_LOCAL)); // summary fast path -> T_ID
		deadEnds.add(ATNConfig.create(sInt, 2, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(1, 0, false))); // filtered out when sempredResult==false
		deadEnds.add(ATNConfig.create(r1Stop, 3, PredictionContext.EMPTY_LOCAL)); // RuleStopState -> caller FOLLOW T_SEMI via LL1Analyzer!
		parser.sempredResult = false;
		NoViableAltException nvaeDead = new NoViableAltException(parser, ts, badTok, badTok, deadEnds, r1Ctx);
		IntervalSet cont = nvaeDead.getExpectedContinuationTokens();
		assertNotNull(cont);
		assertTrue(cont.contains(T_ID));
		assertFalse("False semantic predicate config must be skipped", cont.contains(T_INT));
		assertTrue("RuleStopState config must include caller FOLLOW ';'", cont.contains(T_SEMI));

		// 3. When sempred evaluates true, T_INT IS included
		parser.sempredResult = true;
		IntervalSet contTrue = nvaeDead.getExpectedContinuationTokens();
		assertTrue(contTrue.contains(T_INT));

		// 4. Null deadEndConfigs falls back to getExpectedTokens()
		NoViableAltException nvaeNull = new NoViableAltException(parser, ts, badTok, badTok, null, r1Ctx);
		IntervalSet fallback = nvaeNull.getExpectedContinuationTokens();
		assertNotNull(fallback);
		assertTrue(fallback.contains(T_ID));
		assertTrue(fallback.contains(T_BOOL));

		// 4b. B1 regression (under-inclusive SLL subrule config): SingletonPredictionContext(EMPTY_LOCAL, r1Stop)
		//     MUST still append caller outerPredCtx and recover caller FOLLOW ';'
		RuleStartState r2Start = add(atn, new RuleStartState(), 2);
		RuleStopState r2Stop = add(atn, new RuleStopState(), 2);
		r2Start.stopState = r2Stop;
		PredictionContext sllSubruleCtx = PredictionContext.EMPTY_LOCAL.getChild(r1Stop.stateNumber);
		ATNConfigSet sllSubruleDead = new ATNConfigSet();
		sllSubruleDead.add(ATNConfig.create(r2Stop, 1, sllSubruleCtx));
		NoViableAltException nvaeSllSub = new NoViableAltException(parser, ts, badTok, badTok, sllSubruleDead, r1Ctx);
		IntervalSet sllSubCont = nvaeSllSub.getExpectedContinuationTokens();
		assertNotNull(sllSubCont);
		assertTrue("SLL callee-subrule dead-end config must recover caller FOLLOW ';'", sllSubCont.contains(T_SEMI));

		// 4c. B1 regression (over-inclusive outermost full-context LL config): EMPTY_FULL on outermost config set
		//     MUST NOT re-append ruleCtx (yields EOF cleanly instead of bogus caller FOLLOW ';')
		ATNConfigSet fullCtxDead = new ATNConfigSet();
		fullCtxDead.setOutermostConfigSet(true);
		fullCtxDead.add(ATNConfig.create(r0Stop, 1, PredictionContext.EMPTY_FULL));
		NoViableAltException nvaeFull = new NoViableAltException(parser, ts, badTok, badTok, fullCtxDead, r1Ctx);
		IntervalSet fullCont = nvaeFull.getExpectedContinuationTokens();
		assertNotNull(fullCont);
		assertTrue("Outermost full-context EMPTY_FULL config must expect EOF", fullCont.contains(Token.EOF));
		assertFalse("Outermost full-context EMPTY_FULL config must not duplicate ruleCtx FOLLOW ';'", fullCont.contains(T_SEMI));

		// 5. ResilientErrorStrategy.reportNoViableAlternative (both condensed and token-level, plus DefaultErrorStrategy unchanged!)
		final List<String> defaultMsgs = new ArrayList<>();
		final List<String> resilientMsgs = new ArrayList<>();
		final List<String> condensedMsgs = new ArrayList<>();

		parser.removeErrorListeners();
		parser.addErrorListener(capture(defaultMsgs));
		new DefaultErrorStrategy().reportNoViableAlternative(parser, nvaeNull);
		assertEquals("no viable alternative at input ','", defaultMsgs.get(0));

		parser.removeErrorListeners();
		parser.addErrorListener(capture(resilientMsgs));
		new ResilientErrorStrategy(false).reportNoViableAlternative(parser, nvaeNull);
		assertTrue(resilientMsgs.get(0).contains("no viable alternative at input ',' expecting"));
		assertTrue(resilientMsgs.get(0).contains("ID"));

		parser.removeErrorListeners();
		parser.addErrorListener(capture(condensedMsgs));
		new ResilientErrorStrategy(true).reportNoViableAlternative(parser, nvaeNull);
		assertEquals("no viable alternative at input ',' expecting expr", condensedMsgs.get(0));

		// EOF start token & null input stream branches in ResilientErrorStrategy.reportNoViableAlternative
		CommonToken eofTok = new CommonToken(Token.EOF, "<EOF>");
		NoViableAltException nvaeEof = new NoViableAltException(parser, ts, eofTok, eofTok, null, r1Ctx);
		final List<String> eofMsgs = new ArrayList<>();
		parser.removeErrorListeners();
		parser.addErrorListener(capture(eofMsgs));
		new ResilientErrorStrategy(false).reportNoViableAlternative(parser, nvaeEof);
		assertTrue(eofMsgs.get(0).startsWith("no viable alternative at input '<EOF>'"));

		SimpleParser nullInputParser = new SimpleParser(null, atn, new String[] { "stmt", "expr" });
		nullInputParser.removeErrorListeners();
		final List<String> nullInMsgs = new ArrayList<>();
		nullInputParser.addErrorListener(capture(nullInMsgs));
		new ResilientErrorStrategy(false).reportNoViableAlternative(nullInputParser, nvaeStatic);
		assertTrue(nullInMsgs.get(0).startsWith("no viable alternative at input '<unknown input>'"));
	}

	@Test
	public void testE1LexerDiagnosticsAndSourceLineCaret() {
		// 1. LexerDiagnostics escaping (control chars, SMP emoji without (char) truncation, EOF, invalid code point)
		assertEquals("<EOF>", LexerDiagnostics.escapeCodePoint(IntStream.EOF));
		assertEquals("\\n", LexerDiagnostics.escapeCodePoint('\n'));
		assertEquals("\\r", LexerDiagnostics.escapeCodePoint('\r'));
		assertEquals("\\t", LexerDiagnostics.escapeCodePoint('\t'));
		assertEquals("\\b", LexerDiagnostics.escapeCodePoint('\b'));
		assertEquals("\\f", LexerDiagnostics.escapeCodePoint('\f'));
		assertEquals("\\u0007", LexerDiagnostics.escapeCodePoint(0x07));
		assertEquals("\\uFFFD", LexerDiagnostics.escapeCodePoint(-2));
		assertEquals("\uD83D\uDE00", LexerDiagnostics.escapeCodePoint(0x1F600));
		assertEquals("a\\nb\uD83D\uDE00\\u0001", LexerDiagnostics.escapeText("a\nb\uD83D\uDE00\u0001"));

		// 2. formatLexerError across DEFAULT_MODE, named non-default mode, unnamed mode, matched prefix, EOF, null input
		CodePointCharStream cs = CharStreams.fromString("ab\uD83D\uDE00");
		cs.consume(); // index=1 ('b')
		cs.consume(); // index=2 (emoji)
		SimpleLexer lex = new SimpleLexer(cs, new String[] { "DEFAULT_MODE", "STR_MODE" });
		LexerNoViableAltException lne = new LexerNoViableAltException(lex, cs, 0, null);
		assertEquals("token recognition error at: 'ab' before '\uD83D\uDE00'", LexerDiagnostics.formatLexerError(lex, lne));

		lex._mode = 1;
		assertEquals("[mode STR_MODE] token recognition error at: 'ab' before '\uD83D\uDE00'",
			LexerDiagnostics.formatLexerError(lex, lne));

		lex._mode = 2; // out of modeNames bounds -> #2
		cs.consume(); // at EOF (index=3)
		LexerNoViableAltException lneEof = new LexerNoViableAltException(lex, cs, 3, null);
		assertEquals("[mode #2] token recognition error at: <EOF>", LexerDiagnostics.formatLexerError(lex, lneEof));

		LexerNoViableAltException lneNull = new LexerNoViableAltException(lex, null, 0, null);
		assertTrue(LexerDiagnostics.formatLexerError(lex, lneNull).endsWith("<unknown input>"));

		// 3. getSourceLine & formatSourceCaret across CodePointCharStream (8/16/32-bit), ANTLRInputStream, CRLF, CR, tabs, EOF
		CodePointCharStream crlf = CharStreams.fromString("ab\r\ncd\ref\n");
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 0));
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 2)); // on '\r'
		assertEquals("ab", LexerDiagnostics.getSourceLine(crlf, 3)); // on '\n' of '\r\n' -> stays on line 1!
		assertEquals("cd", LexerDiagnostics.getSourceLine(crlf, 4));
		assertEquals("cd", LexerDiagnostics.getSourceLine(crlf, 6)); // on bare '\r'
		assertEquals("ef", LexerDiagnostics.getSourceLine(crlf, 7));
		assertEquals("", LexerDiagnostics.getSourceLine(crlf, 10)); // EOF after trailing '\n'

		CodePointCharStream smp = CharStreams.fromString("\t\uD83D\uDE00x");
		assertEquals("\t\uD83D\uDE00x", LexerDiagnostics.getSourceLine(smp, 2));
		// Tab expands to col 4 (default tabSize=4 when <= 0), emoji is +1 -> col 5 -> 5 spaces before '^'
		assertEquals("\t\uD83D\uDE00x\n     ^", LexerDiagnostics.formatSourceCaret(smp, 2, 0));
		assertEquals("\t\uD83D\uDE00x\n         ^", LexerDiagnostics.formatSourceCaret(smp, 2, 8));

		// Empty stream
		CodePointCharStream empty = CharStreams.fromString("");
		assertEquals("", LexerDiagnostics.getSourceLine(empty, 0));
		assertEquals("\n^", LexerDiagnostics.formatSourceCaret(empty, 0, 4));

		// ANTLRInputStream support
		@SuppressWarnings("deprecation")
		ANTLRInputStream legacy = new ANTLRInputStream("first\nsecond");
		assertEquals("second", LexerDiagnostics.getSourceLine(legacy, 8));
		assertEquals("second\n  ^", LexerDiagnostics.formatSourceCaret(legacy, 8, 4));

		// Unsupported UnbufferedCharStream / null / negative charIndex -> null
		assertNull(LexerDiagnostics.getSourceLine(new UnbufferedCharStream(new StringReader("abc")), 0));
		assertNull(LexerDiagnostics.formatSourceCaret(new UnbufferedCharStream(new StringReader("abc")), 0, 4));
		assertNull(LexerDiagnostics.getSourceLine(null, 0));
		assertNull(LexerDiagnostics.getSourceLine(crlf, -1));
		assertNull(LexerDiagnostics.formatSourceCaret(null, 0, 4));
		assertNull(LexerDiagnostics.formatSourceCaret(crlf, -1, 4));
	}

	@Test
	public void testE1MissingSeparatorSyncAndReportInputMismatch() {
		// Build ATN for inline list: call : '(' ID (',' ID)* ')' ;
		// Plus separate-rule list:   idList : ID (',' ID)* ;
		ATN atn = new ATN(ATNType.PARSER, T_SEMI);
		RuleStartState r0Start = add(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = add(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = add(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = add(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };

		// Inline greedy loop inside rule 0: '(' ID (',' ID)* ')'
		BasicState afterLParen = add(atn, new BasicState(), 0);
		StarLoopEntryState loopEntry0 = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState blkStart0 = add(atn, new StarBlockStartState(), 0);
		BlockEndState blkEnd0 = add(atn, new BlockEndState(), 0);
		blkStart0.endState = blkEnd0;
		StarLoopbackState loopBack0 = add(atn, new StarLoopbackState(), 0);
		LoopEndState loopEnd0 = add(atn, new LoopEndState(), 0);
		loopEntry0.loopBackState = loopBack0;
		loopEnd0.loopBackState = loopBack0;
		BasicState sepState0 = add(atn, new BasicState(), 0);
		BasicState afterComma0 = add(atn, new BasicState(), 0);

		r0Start.addTransition(new AtomTransition(afterLParen, T_LPAREN));
		afterLParen.addTransition(new AtomTransition(loopEntry0, T_ID));
		loopEntry0.addTransition(new EpsilonTransition(blkStart0));
		loopEntry0.addTransition(new EpsilonTransition(loopEnd0));
		blkStart0.addTransition(new EpsilonTransition(sepState0));
		sepState0.addTransition(new AtomTransition(afterComma0, T_COMMA));
		afterComma0.addTransition(new AtomTransition(blkEnd0, T_ID));
		blkEnd0.addTransition(new EpsilonTransition(loopBack0));
		loopBack0.addTransition(new EpsilonTransition(loopEntry0));
		loopEnd0.addTransition(new AtomTransition(r0Stop, T_RPAREN));
		atn.defineDecisionState(loopEntry0);

		// Separate rule 1: idList : ID (',' ID)* ; (exits to r1Stop -> EPSILON in nextTokens!)
		StarLoopEntryState loopEntry1 = add(atn, new StarLoopEntryState(), 1);
		StarBlockStartState blkStart1 = add(atn, new StarBlockStartState(), 1);
		BlockEndState blkEnd1 = add(atn, new BlockEndState(), 1);
		blkStart1.endState = blkEnd1;
		StarLoopbackState loopBack1 = add(atn, new StarLoopbackState(), 1);
		LoopEndState loopEnd1 = add(atn, new LoopEndState(), 1);
		loopEntry1.loopBackState = loopBack1;
		loopEnd1.loopBackState = loopBack1;
		BasicState afterComma1 = add(atn, new BasicState(), 1);
		r1Start.addTransition(new AtomTransition(loopEntry1, T_ID));
		loopEntry1.addTransition(new EpsilonTransition(blkStart1));
		loopEntry1.addTransition(new EpsilonTransition(loopEnd1));
		blkStart1.addTransition(new AtomTransition(afterComma1, T_COMMA));
		afterComma1.addTransition(new AtomTransition(blkEnd1, T_ID));
		blkEnd1.addTransition(new EpsilonTransition(loopBack1));
		loopBack1.addTransition(new EpsilonTransition(loopEntry1));
		loopEnd1.addTransition(new EpsilonTransition(r1Stop));
		atn.defineDecisionState(loopEntry1);
		atn.clearDFA();

		// 1. Inline STAR_LOOP_BACK sync: LA(1) is ID 'b' where ',' or ')' is expected -> "missing ',' before 'b'"
		CommonTokenStream tsInline = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_ID, "b"),
			new CommonToken(T_RPAREN, ")"))));
		SimpleParser pInline = new SimpleParser(tsInline, atn, new String[] { "call", "idList" });
		pInline.setState(loopBack0.stateNumber);
		pInline._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		List<String> inlineMsgs = new ArrayList<>();
		pInline.removeErrorListeners();
		pInline.addErrorListener(capture(inlineMsgs));
		ResilientErrorStrategy stratInline = new ResilientErrorStrategy(false);
		pInline.setErrorHandler(stratInline);
		stratInline.sync(pInline);
		assertEquals(1, inlineMsgs.size());
		assertEquals("missing ',' before 'b'", inlineMsgs.get(0));

		// 2. Separate-rule list: sync records nextTokensState=loopEntry1 (EPSILON), then match(')') fails -> reportInputMismatch!
		CommonTokenStream tsSep = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_ID, "b"),
			new CommonToken(T_RPAREN, ")"))));
		SimpleParser pSep = new SimpleParser(tsSep, atn, new String[] { "call", "idList" });
		pSep.setState(loopEntry1.stateNumber);
		pSep._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		List<String> sepMsgs = new ArrayList<>();
		pSep.removeErrorListeners();
		pSep.addErrorListener(capture(sepMsgs));
		ResilientErrorStrategy stratSep = new ResilientErrorStrategy(false);
		pSep.setErrorHandler(stratSep);
		stratSep.sync(pSep); // records nextTokensState = loopEntry1 and returns without error
		assertTrue(sepMsgs.isEmpty());
		pSep.setState(loopEnd0.stateNumber); // now attempting to match ')'
		stratSep.reportInputMismatch(pSep, new InputMismatchException(pSep));
		assertEquals(1, sepMsgs.size());
		assertEquals("missing ',' before 'b'", sepMsgs.get(0));

		// 2b. M1 regression: stale nextTokensState after advancing past ';' MUST NOT falsely report missing ','
		CommonTokenStream tsStale = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_SEMI, ";"),
			new CommonToken(T_ID, "foo"))));
		SimpleParser pStale = new SimpleParser(tsStale, atn, new String[] { "call", "idList" });
		pStale.setState(loopEntry1.stateNumber);
		pStale._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		List<String> staleMsgs = new ArrayList<>();
		pStale.removeErrorListeners();
		pStale.addErrorListener(capture(staleMsgs));
		ResilientErrorStrategy stratStale = new ResilientErrorStrategy(false);
		pStale.setErrorHandler(stratStale);
		stratStale.sync(pStale); // latches nextTokensState = loopEntry1 at token index 0
		tsStale.consume(); // advances stream to token index 1 ('foo') without intervening sync!
		pStale.setState(loopEnd0.stateNumber); // expects ')' (not a loop state)
		// Mirror DefaultErrorStrategy.recoverInline which copies stale nextTokensState into e.getOffendingState()!
		stratStale.reportInputMismatch(pStale, new InputMismatchException(pStale, stratStale.nextTokensState, stratStale.nextTokensContext));
		assertEquals(1, staleMsgs.size());
		assertTrue("Stale nextTokensState must emit mismatched input, not missing separator: " + staleMsgs.get(0),
			staleMsgs.get(0).startsWith("mismatched input 'foo'"));

		// 3. B2 regression: RuleTransition (block : '{' stmt* '}' ; stmt : '(' ID ')') MUST NOT cross into stmt!
		RuleStartState stmtStart = add(atn, new RuleStartState(), 0);
		RuleStopState stmtStop = add(atn, new RuleStopState(), 0);
		stmtStart.stopState = stmtStop;
		BasicState afterStmtLParen = add(atn, new BasicState(), 0);
		BasicState afterStmtId = add(atn, new BasicState(), 0);
		stmtStart.addTransition(new AtomTransition(afterStmtLParen, T_LPAREN));
		afterStmtLParen.addTransition(new AtomTransition(afterStmtId, T_ID));
		afterStmtId.addTransition(new AtomTransition(stmtStop, T_RPAREN));

		StarLoopEntryState ruleLoopEntry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState ruleLoopBlk = add(atn, new StarBlockStartState(), 0);
		BlockEndState ruleLoopEnd = add(atn, new BlockEndState(), 0);
		ruleLoopBlk.endState = ruleLoopEnd;
		ruleLoopEntry.addTransition(new EpsilonTransition(ruleLoopBlk));
		ruleLoopBlk.addTransition(new RuleTransition(stmtStart, 0, 0, ruleLoopEnd));
		assertEquals("Must never cross RuleTransition to misidentify '(' as loop separator",
			Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, ruleLoopEntry));

		// 3b. B2 regression: PredicateTransition before ',' (({pred}? ',' ID)*) MUST NOT bypass predicate!
		StarLoopEntryState predLoopEntry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState predLoopBlk = add(atn, new StarBlockStartState(), 0);
		BlockEndState predLoopEnd = add(atn, new BlockEndState(), 0);
		predLoopBlk.endState = predLoopEnd;
		BasicState afterPred = add(atn, new BasicState(), 0);
		BasicState afterPredComma = add(atn, new BasicState(), 0);
		predLoopEntry.addTransition(new EpsilonTransition(predLoopBlk));
		predLoopBlk.addTransition(new PredicateTransition(afterPred, 0, 0, false));
		afterPred.addTransition(new AtomTransition(afterPredComma, T_COMMA));
		afterPredComma.addTransition(new AtomTransition(predLoopEnd, T_ID));
		assertEquals("Must never cross PredicateTransition in missing-separator inference",
			Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, predLoopEntry));

		// 4. Negative cases for detectMissingSeparator
		CommonTokenStream tsSemi = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_SEMI, ";"))));
		SimpleParser pNeg = new SimpleParser(tsSemi, atn, new String[] { "call", "idList" });
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pNeg, loopBack0));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pNeg, r0Start));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pNeg, null));

		// Non-greedy or precedence loop -> INVALID_TYPE
		StarLoopEntryState nonGreedy = new StarLoopEntryState();
		nonGreedy.nonGreedy = true;
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, nonGreedy));
		StarLoopEntryState precLoop = new StarLoopEntryState();
		precLoop.precedenceRuleDecision = true;
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, precLoop));

		// Epsilon cycle inside loop body -> terminates cleanly with INVALID_TYPE
		StarLoopEntryState cycEntry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState cycBlk = add(atn, new StarBlockStartState(), 0);
		BlockEndState cycEnd = add(atn, new BlockEndState(), 0);
		cycBlk.endState = cycEnd;
		BasicState cycNode = add(atn, new BasicState(), 0);
		cycEntry.addTransition(new EpsilonTransition(cycBlk));
		cycBlk.addTransition(new EpsilonTransition(cycNode));
		cycNode.addTransition(new EpsilonTransition(cycNode));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, cycEntry));

		// Loop entry whose transition(0) is NOT a BlockStartState, block without endState, EOF sep, unassigned stateNumber < 0
		StarLoopEntryState nonBlockEntry = add(atn, new StarLoopEntryState(), 0);
		nonBlockEntry.addTransition(new EpsilonTransition(r0Stop));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, nonBlockEntry));

		StarLoopEntryState noEndEntry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState noEndBlk = add(atn, new StarBlockStartState(), 0);
		noEndEntry.addTransition(new EpsilonTransition(noEndBlk));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, noEndEntry));

		StarLoopEntryState eofSepEntry = add(atn, new StarLoopEntryState(), 0);
		StarBlockStartState eofSepBlk = add(atn, new StarBlockStartState(), 0);
		eofSepBlk.endState = add(atn, new BlockEndState(), 0);
		eofSepEntry.addTransition(new EpsilonTransition(eofSepBlk));
		eofSepBlk.addTransition(new AtomTransition(eofSepBlk.endState, Token.EOF));
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, eofSepEntry));

		StarLoopEntryState unindexedEntry = new StarLoopEntryState();
		StarBlockStartState unindexedBlk = new StarBlockStartState(); // stateNumber == -1
		unindexedBlk.endState = new BlockEndState();
		unindexedEntry.addTransition(new EpsilonTransition(unindexedBlk));
		unindexedBlk.addTransition(new EpsilonTransition(unindexedBlk)); // self-loop with stateNumber == -1!
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(pInline, unindexedEntry));

		// ResilientErrorStrategy.sync when already in errorRecoveryMode, out-of-range state (M4), or expected LA(1)
		stratInline.beginErrorCondition(pInline);
		stratInline.sync(pInline); // early return on errorRecoveryMode
		stratInline.endErrorCondition(pInline);
		pInline.setState(9999);
		try {
			stratInline.sync(pInline);
			fail("Expected IndexOutOfBoundsException from super.sync on out-of-range state");
		}
		catch (IndexOutOfBoundsException expected) {
			// findMissingSeparatorOnSync guarded out-of-range state and delegated cleanly to super.sync
		}
		pInline.setState(loopBack0.stateNumber);
		CommonTokenStream tsExpected = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_COMMA, ","))));
		pInline.setTokenStream(tsExpected);
		stratInline.sync(pInline); // LA(1)==',' is expected -> no error!
		assertEquals(1, inlineMsgs.size());

		// reportInputMismatch when ATN is null falls back cleanly (M4)
		SimpleParser nullAtnP = new SimpleParser(tsExpected, null, new String[0]);
		nullAtnP.removeErrorListeners();
		List<String> nullAtnMsgs = new ArrayList<>();
		nullAtnP.addErrorListener(capture(nullAtnMsgs));
		ResilientErrorStrategy stratNull = new ResilientErrorStrategy(false);
		try {
			stratNull.reportInputMismatch(nullAtnP, new InputMismatchException(nullAtnP));
			fail("Expected NullPointerException from super.reportInputMismatch when ATN is null");
		}
		catch (NullPointerException expected) {
			// detectMissingSeparatorForMismatch guarded atn == null and delegated cleanly
		}
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(nullAtnP, loopEntry0));
	}

	private static <T extends ATNState> T add(ATN atn, T s, int ruleIdx) {
		s.ruleIndex = ruleIdx;
		atn.addState(s);
		return s;
	}

	private static BaseErrorListener capture(final List<String> msgs) {
		return new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String msg, RecognitionException e) {
				msgs.add(msg);
			}
		};
	}
}
