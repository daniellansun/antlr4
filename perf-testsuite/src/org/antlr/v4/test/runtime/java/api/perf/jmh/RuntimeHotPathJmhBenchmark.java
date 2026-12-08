/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.runtime.java.api.perf.jmh;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.test.runtime.java.api.perf.groovy.GroovyCorpus;
import org.antlr.v4.test.runtime.java.api.perf.groovy.GroovyParseWorkload;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JMH microbenchmarks targeting the Java runtime hot paths and Groovy-like
 * serial / 2-thread parallel workloads optimized on the {@code opt} fork.
 *
 * <p>Uses only public ANTLR4 runtime APIs so the exact same benchmark binary
 * can be paired against baseline and candidate {@code antlr4-runtime} JARs
 * with {@code -prof gc} (for B/op and GC metrics) and {@code -bm sample} /
 * {@code -bm avgt} (for mean/median/P99 latency).</p>
 *
 * <p>Build and run:</p>
 * <pre>
 *   mvn -pl perf-testsuite -am package -DskipTests -Pjmh
 *   java -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark -prof gc
 * </pre>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 6, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx2g", "-XX:+UseG1GC"})
public class RuntimeHotPathJmhBenchmark {

	@State(Scope.Thread)
	public static class RuntimeMicroState {
		public String asciiSource;
		public TerminalNode[] terminals;
		public DFAState denseParserState;
		public DFAState hashParserState;
		public DFAState singletonParserState;
		public int[] denseSymbols;
		public int[] hashSymbols;
		public PredictionContext ctxSingleA;
		public PredictionContext ctxSingleB;
		public PredictionContext ctxArray;
		public PredictionContextCache warmJoinCache;
		public IntervalSet identifierSet;
		public int[] sampleCodePoints;
		public SemanticContext.PrecedencePredicate precA;
		public SemanticContext.PrecedencePredicate precB;
		public SemanticContext.Predicate predA;
		public SemanticContext.Predicate predB;

		@Setup(Level.Trial)
		public void setup() {
			List<CorpusLoader.SourceFile> files = GroovyCorpus.synthetic(4, 20);
			StringBuilder sb = new StringBuilder(20480);
			for (CorpusLoader.SourceFile f : files) {
				sb.append(f.text).append('\n');
			}
			asciiSource = sb.toString();

			terminals = new TerminalNode[8];
			for (int i = 0; i < terminals.length; i++) {
				terminals[i] = new TerminalNodeImpl(new CommonToken(i + 1, "tok" + i));
			}

			// Parser DFA states covering Singleton, Hash, and promoted ArrayEdgeMap layouts.
			EmptyEdgeMap<DFAState> emptyEdges = new EmptyEdgeMap<>(-1, 168);
			EmptyEdgeMap<DFAState> emptyCtx = new EmptyEdgeMap<>(-1, 168);
			DFAState targetA = new DFAState(emptyEdges, emptyCtx, new ATNConfigSet());
			DFAState targetB = new DFAState(emptyEdges, emptyCtx, new ATNConfigSet());

			singletonParserState = new DFAState(emptyEdges, emptyCtx, new ATNConfigSet());
			singletonParserState.setTarget(42, targetA);

			hashParserState = new DFAState(emptyEdges, emptyCtx, new ATNConfigSet());
			hashSymbols = new int[] { 3, 17, 45, 89, 121 };
			for (int i = 0; i < hashSymbols.length; i++) {
				hashParserState.setTarget(hashSymbols[i], (i & 1) == 0 ? targetA : targetB);
			}

			denseParserState = new DFAState(emptyEdges, emptyCtx, new ATNConfigSet());
			denseSymbols = new int[40];
			for (int i = 0; i < denseSymbols.length; i++) {
				int sym = i * 4;
				denseSymbols[i] = sym;
				denseParserState.setTarget(sym, (i & 1) == 0 ? targetA : targetB);
			}

			// PredictionContext graphs (singleton + array) for join microbenchmark.
			warmJoinCache = new PredictionContextCache();
			PredictionContext base = PredictionContext.EMPTY_FULL.getChild(10).getChild(20);
			ctxSingleA = base.getChild(30);
			ctxSingleB = base.getChild(40);
			PredictionContext c1 = base.getChild(50);
			PredictionContext c2 = base.getChild(60);
			PredictionContext c3 = base.getChild(70);
			ctxArray = warmJoinCache.join(warmJoinCache.join(c1, c2), c3);
			warmJoinCache.join(ctxArray, ctxSingleB);

			// Realistic Groovy/Java identifier IntervalSet (ASCII + Unicode ranges).
			identifierSet = new IntervalSet();
			identifierSet.add('$', '$');
			identifierSet.add('0', '9');
			identifierSet.add('A', 'Z');
			identifierSet.add('_', '_');
			identifierSet.add('a', 'z');
			identifierSet.add(0x00C0, 0x00D6);
			identifierSet.add(0x00D8, 0x00F6);
			identifierSet.add(0x00F8, 0x02FF);
			identifierSet.add(0x0370, 0x037D);
			identifierSet.add(0x4E00, 0x9FFF);
			identifierSet.setReadonly(true);

			sampleCodePoints = new int[] {
				'a', 'z', '0', '_', ' ', ';', '(', 'A', '$', '\n',
				0x00E9, 0x03B1, 0x4E2D, 0x002B, 'm', 'x'
			};

			precA = new SemanticContext.PrecedencePredicate(4);
			precB = new SemanticContext.PrecedencePredicate(7);
			predA = new SemanticContext.Predicate(1, 0, false);
			predB = new SemanticContext.Predicate(2, 1, false);
		}
	}

	@State(Scope.Benchmark)
	public static class GroovyWorkloadState {
		public List<CorpusLoader.SourceFile> files;
		public String singleFile;
		public ExecutorService pool2;

		@Setup(Level.Trial)
		public void setup() {
			files = GroovyCorpus.synthetic(16, 15);
			singleFile = files.get(0).text;
			pool2 = Executors.newFixedThreadPool(2);
			// Warm shared GroovyLike lexer and parser DFAs prior to timed iterations.
			GroovyParseWorkload.parseSerial(files, ParseWorkload.PredictionStrategy.TWO_STAGE, false, true);
		}

		@TearDown(Level.Trial)
		public void tearDown() {
			if (pool2 != null) {
				pool2.shutdownNow();
			}
		}
	}

	@Benchmark
	public void charStreams_fromString_ascii(RuntimeMicroState st, Blackhole bh) {
		bh.consume(CharStreams.fromString(st.asciiSource));
	}

	@Benchmark
	public void parserRuleContext_addChildren_1_2_4_8(RuntimeMicroState st, Blackhole bh) {
		TerminalNode[] nodes = st.terminals;
		ParserRuleContext c1 = new ParserRuleContext();
		c1.addChild(nodes[0]);

		ParserRuleContext c2 = new ParserRuleContext();
		c2.addChild(nodes[0]);
		c2.addChild(nodes[1]);

		ParserRuleContext c4 = new ParserRuleContext();
		for (int i = 0; i < 4; i++) {
			c4.addChild(nodes[i]);
		}

		ParserRuleContext c8 = new ParserRuleContext();
		for (int i = 0; i < 8; i++) {
			c8.addChild(nodes[i]);
		}
		bh.consume(c1);
		bh.consume(c2);
		bh.consume(c4);
		bh.consume(c8);
	}

	@Benchmark
	public void dfaState_getTarget_dense(RuntimeMicroState st, Blackhole bh) {
		DFAState s = st.denseParserState;
		int[] syms = st.denseSymbols;
		int hits = 0;
		for (int i = 0; i < syms.length; i++) {
			if (s.getTarget(syms[i]) != null) {
				hits++;
			}
		}
		bh.consume(hits);
	}

	@Benchmark
	public void dfaState_getTarget_sparse(RuntimeMicroState st, Blackhole bh) {
		DFAState hs = st.hashParserState;
		DFAState ss = st.singletonParserState;
		int[] syms = st.hashSymbols;
		int hits = 0;
		for (int i = 0; i < syms.length; i++) {
			if (hs.getTarget(syms[i]) != null) {
				hits++;
			}
		}
		if (ss.getTarget(42) != null) {
			hits++;
		}
		if (ss.getTarget(Token.EOF) != null) {
			hits++;
		}
		bh.consume(hits);
	}

	@Benchmark
	public void predictionContext_join(RuntimeMicroState st, Blackhole bh) {
		PredictionContext ab = PredictionContextCache.UNCACHED.join(st.ctxSingleA, st.ctxSingleB);
		PredictionContext abc = PredictionContextCache.UNCACHED.join(st.ctxArray, st.ctxSingleA);
		PredictionContext cached = st.warmJoinCache.join(st.ctxArray, st.ctxSingleB);
		bh.consume(ab);
		bh.consume(abc);
		bh.consume(cached);
	}

	@Benchmark
	public void intervalSet_contains(RuntimeMicroState st, Blackhole bh) {
		IntervalSet set = st.identifierSet;
		int[] cps = st.sampleCodePoints;
		int matches = 0;
		for (int i = 0; i < cps.length; i++) {
			if (set.contains(cps[i])) {
				matches++;
			}
		}
		bh.consume(matches);
	}

	@Benchmark
	public void semanticContext_andOr(RuntimeMicroState st, Blackhole bh) {
		SemanticContext andPrec = SemanticContext.and(st.precA, st.precB);
		SemanticContext orPrec = SemanticContext.or(st.precA, st.precB);
		SemanticContext andPred = SemanticContext.and(st.predA, st.predB);
		SemanticContext orPred = SemanticContext.or(andPred, st.precA);
		bh.consume(andPrec);
		bh.consume(orPrec);
		bh.consume(orPred);
	}

	@Benchmark
	@OutputTimeUnit(TimeUnit.MICROSECONDS)
	public void groovyLike_lex_serial(GroovyWorkloadState st, Blackhole bh) {
		bh.consume(GroovyParseWorkload.lexFile(st.singleFile, false));
	}

	@Benchmark
	@OutputTimeUnit(TimeUnit.MICROSECONDS)
	public void groovyLike_parse_serial(GroovyWorkloadState st, Blackhole bh) {
		bh.consume(GroovyParseWorkload.parseSerial(
			st.files, ParseWorkload.PredictionStrategy.TWO_STAGE, false, true));
	}

	@Benchmark
	@OutputTimeUnit(TimeUnit.MICROSECONDS)
	public void groovyLike_parse_parallel_2t(GroovyWorkloadState st, Blackhole bh) throws Exception {
		final List<CorpusLoader.SourceFile> files = st.files;
		final AtomicInteger next = new AtomicInteger(0);
		List<Callable<Integer>> workers = new ArrayList<>(2);
		for (int t = 0; t < 2; t++) {
			workers.add(new Callable<Integer>() {
				@Override
				public Integer call() {
					int tokens = 0;
					int i;
					while ((i = next.getAndIncrement()) < files.size()) {
						tokens += GroovyParseWorkload.parseFile(
							files.get(i).text, ParseWorkload.PredictionStrategy.TWO_STAGE, false, true);
					}
					return tokens;
				}
			});
		}
		int total = 0;
		for (Future<Integer> f : st.pool2.invokeAll(workers)) {
			total += f.get();
		}
		bh.consume(total);
	}
}
