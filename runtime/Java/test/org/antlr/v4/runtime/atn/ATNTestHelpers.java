/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenFactory;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenFactory;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shared test DSL, fluent {@link AtnBuilder}, and standard ATN/stream fixtures
 * for runtime ATN, DFA, and MSLL unit tests.
 */
public final class ATNTestHelpers {
	private ATNTestHelpers() {
	}

	/**
	 * Fluent builder for hand-crafted parser and lexer {@link ATN} graphs.
	 */
	public static final class AtnBuilder {
		public final ATN atn;
		private final List<RuleStartState> ruleStarts = new ArrayList<RuleStartState>();
		private final List<RuleStopState> ruleStops = new ArrayList<RuleStopState>();
		private final List<Integer> tokenTypes = new ArrayList<Integer>();
		private LexerAction[] lexerActions;

		private AtnBuilder(ATNType type, int maxTokenType) {
			this.atn = new ATN(type, maxTokenType);
		}

		public static AtnBuilder parser(int maxTokenType) {
			return new AtnBuilder(ATNType.PARSER, maxTokenType);
		}

		public static AtnBuilder lexer(int maxTokenType) {
			return new AtnBuilder(ATNType.LEXER, maxTokenType);
		}

		public static AtnBuilder lexer() {
			return new AtnBuilder(ATNType.LEXER, Character.MAX_CODE_POINT);
		}

		public <T extends ATNState> T add(T state, int ruleIndex) {
			state.ruleIndex = ruleIndex;
			atn.addState(state);
			return state;
		}

		public BasicState basic(int ruleIndex) {
			return add(new BasicState(), ruleIndex);
		}

		public RuleStartState rule(int ruleIndex) {
			return rule(ruleIndex, false);
		}

		public RuleStartState precRule(int ruleIndex) {
			return rule(ruleIndex, true);
		}

		public RuleStartState rule(int ruleIndex, boolean precedence) {
			RuleStartState start = add(new RuleStartState(), ruleIndex);
			RuleStopState stop = add(new RuleStopState(), ruleIndex);
			start.stopState = stop;
			start.isPrecedenceRule = precedence;
			while (ruleStarts.size() <= ruleIndex) {
				ruleStarts.add(null);
				ruleStops.add(null);
			}
			ruleStarts.set(ruleIndex, start);
			ruleStops.set(ruleIndex, stop);
			return start;
		}

		public RuleStartState lexerRule(int ruleIndex, int tokenType) {
			RuleStartState start = rule(ruleIndex, false);
			while (tokenTypes.size() <= ruleIndex) {
				tokenTypes.add(0);
			}
			tokenTypes.set(ruleIndex, tokenType);
			return start;
		}

		public BasicBlockStartState block(int ruleIndex) {
			BasicBlockStartState start = blockNoDec(ruleIndex);
			atn.defineDecisionState(start);
			return start;
		}

		public BasicBlockStartState blockNoDec(int ruleIndex) {
			BasicBlockStartState start = add(new BasicBlockStartState(), ruleIndex);
			BlockEndState end = add(new BlockEndState(), ruleIndex);
			start.endState = end;
			end.startState = start;
			return start;
		}

		/** Greedy star loop: alt 0 enters {@code StarBlockStartState}, alt 1 exits to {@code LoopEndState}. */
		public StarLoopEntryState starLoop(int ruleIndex) {
			StarLoopEntryState entry = add(new StarLoopEntryState(), ruleIndex);
			StarBlockStartState blkStart = add(new StarBlockStartState(), ruleIndex);
			BlockEndState blkEnd = add(new BlockEndState(), ruleIndex);
			StarLoopbackState loop = add(new StarLoopbackState(), ruleIndex);
			LoopEndState end = add(new LoopEndState(), ruleIndex);
			blkStart.endState = blkEnd;
			blkEnd.startState = blkStart;
			entry.loopBackState = loop;
			end.loopBackState = loop;
			eps(entry, blkStart);
			eps(entry, end);
			eps(blkEnd, loop);
			eps(loop, entry);
			atn.defineDecisionState(entry);
			return entry;
		}

		/** Greedy plus loop: {@code blkStart.loopBackState} is the decision state. */
		public PlusBlockStartState plusLoop(int ruleIndex) {
			PlusBlockStartState blkStart = add(new PlusBlockStartState(), ruleIndex);
			BlockEndState blkEnd = add(new BlockEndState(), ruleIndex);
			PlusLoopbackState loop = add(new PlusLoopbackState(), ruleIndex);
			LoopEndState end = add(new LoopEndState(), ruleIndex);
			blkStart.endState = blkEnd;
			blkEnd.startState = blkStart;
			blkStart.loopBackState = loop;
			end.loopBackState = loop;
			eps(blkEnd, loop);
			eps(loop, blkStart);
			eps(loop, end);
			atn.defineDecisionState(loop);
			return blkStart;
		}

		public TokensStartState mode(String name) {
			TokensStartState ts = add(new TokensStartState(), -1);
			atn.defineMode(name, ts);
			return ts;
		}

		public AtnBuilder lexerActions(LexerAction... actions) {
			this.lexerActions = actions;
			return this;
		}

		/** Wires {@code from -t0-> b1 -t1-> ... -> to} using fresh {@link BasicState} intermediates. */
		public AtnBuilder chainAtoms(int ruleIndex, ATNState from, ATNState to, int... labels) {
			if (labels.length == 0) {
				eps(from, to);
				return this;
			}
			ATNState cur = from;
			for (int i = 0; i < labels.length - 1; i++) {
				BasicState next = basic(ruleIndex);
				atom(cur, next, labels[i]);
				cur = next;
			}
			atom(cur, to, labels[labels.length - 1]);
			return this;
		}

		public ATN buildRaw() {
			atn.ruleToStartState = ruleStarts.toArray(new RuleStartState[ruleStarts.size()]);
			atn.ruleToStopState = ruleStops.toArray(new RuleStopState[ruleStops.size()]);
			if (atn.grammarType == ATNType.LEXER) {
				if (!tokenTypes.isEmpty()) {
					int[] arr = new int[tokenTypes.size()];
					for (int i = 0; i < arr.length; i++) {
						arr[i] = tokenTypes.get(i);
					}
					atn.ruleToTokenType = arr;
				}
				atn.lexerActions = lexerActions != null ? lexerActions : new LexerAction[0];
			}
			return atn;
		}

		public ATN build() {
			buildRaw();
			atn.clearDFA();
			return atn;
		}
	}

	// ---- Concise ATN transition wiring helpers ----

	public static EpsilonTransition eps(ATNState from, ATNState to) {
		EpsilonTransition t = new EpsilonTransition(to);
		from.addTransition(t);
		return t;
	}

	public static AtomTransition atom(ATNState from, ATNState to, int label) {
		AtomTransition t = new AtomTransition(to, label);
		from.addTransition(t);
		return t;
	}

	public static RangeTransition range(ATNState from, ATNState to, int fromLabel, int toLabel) {
		RangeTransition t = new RangeTransition(to, fromLabel, toLabel);
		from.addTransition(t);
		return t;
	}

	public static SetTransition set(ATNState from, ATNState to, int... tokens) {
		IntervalSet is = new IntervalSet();
		for (int tok : tokens) {
			is.add(tok);
		}
		return set(from, to, is);
	}

	public static SetTransition set(ATNState from, ATNState to, IntervalSet tokens) {
		SetTransition t = new SetTransition(to, tokens);
		from.addTransition(t);
		return t;
	}

	public static NotSetTransition notSet(ATNState from, ATNState to, IntervalSet tokens) {
		NotSetTransition t = new NotSetTransition(to, tokens);
		from.addTransition(t);
		return t;
	}

	public static WildcardTransition wild(ATNState from, ATNState to) {
		WildcardTransition t = new WildcardTransition(to);
		from.addTransition(t);
		return t;
	}

	public static PredicateTransition pred(ATNState from, ATNState to, int ruleIndex, int predIndex, boolean ctxDep) {
		PredicateTransition t = new PredicateTransition(to, ruleIndex, predIndex, ctxDep);
		from.addTransition(t);
		return t;
	}

	public static PrecedencePredicateTransition precPred(ATNState from, ATNState to, int precedence) {
		PrecedencePredicateTransition t = new PrecedencePredicateTransition(to, precedence);
		from.addTransition(t);
		return t;
	}

	public static ActionTransition action(ATNState from, ATNState to, int ruleIndex, int actionIndex, boolean ctxDep) {
		ActionTransition t = new ActionTransition(to, ruleIndex, actionIndex, ctxDep);
		from.addTransition(t);
		return t;
	}

	public static RuleTransition call(ATNState from, RuleStartState target, int prec, ATNState follow) {
		RuleTransition t = new RuleTransition(target, target.ruleIndex, prec, follow);
		from.addTransition(t);
		return t;
	}

	public static Vocabulary vocabOf(String... symbolicNames) {
		String[] sym = new String[symbolicNames.length + 1];
		System.arraycopy(symbolicNames, 0, sym, 1, symbolicNames.length);
		return new VocabularyImpl(new String[0], sym);
	}

	public static Vocabulary vocabABC() {
		return new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'" },
			new String[] { null, "A", "B", "C" });
	}

	public static List<Token> createTokens(int... tokenTypes) {
		ArrayList<Token> list = new ArrayList<Token>(tokenTypes.length + 1);
		TokenFactory factory = CommonTokenFactory.DEFAULT;
		for (int i = 0; i < tokenTypes.length; i++) {
			CommonToken t = (CommonToken) factory.create(tokenTypes[i], String.valueOf(tokenTypes[i]));
			t.setTokenIndex(i);
			list.add(t);
		}
		CommonToken eof = (CommonToken) factory.create(Token.EOF, "<EOF>");
		eof.setTokenIndex(tokenTypes.length);
		list.add(eof);
		return list;
	}

	public static CommonTokenStream streamOf(int... tokenTypes) {
		return new CommonTokenStream(new ListTokenSource(createTokens(tokenTypes)));
	}

	public static CommonTokenStream primedStream(int... tokenTypes) {
		CommonTokenStream s = streamOf(tokenTypes);
		s.LA(1);
		return s;
	}

	public static BufferedTokenStream bufferedStream(int... tokenTypes) {
		BufferedTokenStream s = new BufferedTokenStream(new ListTokenSource(createTokens(tokenTypes)));
		s.LA(1);
		return s;
	}

	public static LexerInterpreter createLexer(ATN atn, String input) {
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" });
		return new LexerInterpreter("TestLexer", vocab, Collections.singletonList("A"),
			null, Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(input));
	}

	public static ParserInterpreter createParser(ATN atn, int... tokenTypes) {
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'" },
			new String[] { null, "A", "B" });
		return createParser(atn, vocab, Collections.singletonList("s"), tokenTypes);
	}

	public static ParserInterpreter createParser(ATN atn, Vocabulary vocab, List<String> ruleNames, int... tokenTypes) {
		return new ParserInterpreter("TestParser", vocab, ruleNames, atn, streamOf(tokenTypes));
	}

	// ---- Standard minimal ATN fixtures ----

	/** Lexer ATN matching {@code 'a'} as token type 1. */
	public static ATN buildLexerMatchA() {
		AtnBuilder b = AtnBuilder.lexer(1);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState mid = b.basic(0);
		eps(ts, r0);
		atom(r0, mid, 'a');
		eps(mid, r0.stopState);
		return b.build();
	}

	/** Lexer ATN matching {@code [a-z]} as token type 1. */
	public static ATN buildLexerMatchLetterRange() {
		AtnBuilder b = AtnBuilder.lexer(1);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState mid = b.basic(0);
		eps(ts, r0);
		range(r0, mid, 'a', 'z');
		eps(mid, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : A B ;}. */
	public static ATN buildParserAB() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		b.chainAtoms(0, r0, r0.stopState, 1, 2);
		return b.build();
	}

	/** Parser ATN for {@code s : A | B ;}. */
	public static ATN buildParserAorB() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		eps(r0, blk);
		atom(blk, blk.endState, 1);
		atom(blk, blk.endState, 2);
		eps(blk.endState, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : A* ;}. */
	public static ATN buildParserAStar() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		StarLoopEntryState entry = b.starLoop(0);
		StarBlockStartState blk = (StarBlockStartState) entry.transition(0).target;
		LoopEndState end = (LoopEndState) entry.transition(1).target;
		eps(r0, entry);
		atom(blk, blk.endState, 1);
		eps(end, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : A+ ;}. */
	public static ATN buildParserAPlus() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		PlusBlockStartState blk = b.plusLoop(0);
		LoopEndState end = (LoopEndState) blk.loopBackState.transition(1).target;
		eps(r0, blk);
		atom(blk, blk.endState, 1);
		eps(end, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : A? B ;}. */
	public static ATN buildParserOptionalAthenB() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState opt = b.block(0);
		BasicState altA = b.basic(0);
		BasicState afterOpt = b.basic(0);
		eps(r0, opt);
		eps(opt, altA);
		atom(altA, opt.endState, 1);
		eps(opt, opt.endState);
		eps(opt.endState, afterOpt);
		atom(afterOpt, r0.stopState, 2);
		return b.build();
	}

	/** Parser ATN for {@code s : A | A ;}. */
	public static ATN buildParserAmbiguousAA() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState a1 = b.basic(0);
		BasicState a2 = b.basic(0);
		eps(r0, blk);
		eps(blk, a1);
		atom(a1, blk.endState, 1);
		eps(blk, a2);
		atom(a2, blk.endState, 1);
		eps(blk.endState, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : t A | t B ; t : A ;}. */
	public static ATN buildParserContextSensitive() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState s = b.rule(0);
		RuleStartState t = b.rule(1);
		BasicBlockStartState blk = b.block(0);
		BasicState a1 = b.basic(0), a1After = b.basic(0);
		BasicState a2 = b.basic(0), a2After = b.basic(0);
		eps(s, blk);
		eps(blk, a1);
		call(a1, t, 0, a1After);
		atom(a1After, blk.endState, 1);
		eps(blk, a2);
		call(a2, t, 0, a2After);
		atom(a2After, blk.endState, 2);
		eps(blk.endState, s.stopState);
		atom(t, t.stopState, 1);
		return b.build();
	}

	/** Parser ATN for {@code s : {p}? A | B ;}. */
	public static ATN buildParserWithPredicate() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState gate = b.basic(0), after = b.basic(0), alt2 = b.basic(0);
		eps(r0, blk);
		pred(blk, gate, 0, 0, false);
		eps(gate, after);
		atom(after, blk.endState, 1);
		eps(blk, alt2);
		atom(alt2, blk.endState, 2);
		eps(blk.endState, r0.stopState);
		return b.build();
	}

	/** Parser ATN for {@code s : t ; t : A ;}. */
	public static ATN buildParserRuleCall() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState s = b.rule(0);
		RuleStartState t = b.rule(1);
		BasicState after = b.basic(0);
		call(s, t, 0, after);
		eps(after, s.stopState);
		atom(t, t.stopState, 1);
		return b.build();
	}

	/** Parser ATN for {@code s : . B ;}. */
	public static ATN buildParserWildcardThenB() {
		AtnBuilder b = AtnBuilder.parser(3);
		RuleStartState r0 = b.rule(0);
		BasicState mid = b.basic(0);
		wild(r0, mid);
		atom(mid, r0.stopState, 2);
		return b.build();
	}

	/** Lexer ATN with two modes and pushMode/skip/popMode actions. */
	public static ATN buildLexerWithModesAndActions() {
		AtnBuilder b = AtnBuilder.lexer();
		TokensStartState defMode = b.mode("DEFAULT_MODE");
		TokensStartState mode1 = b.mode("MODE1");
		RuleStartState a = b.lexerRule(0, 1);
		BasicState aMid = b.basic(0), aAct = b.basic(0);
		atom(a, aMid, 'a');
		action(aMid, aAct, 0, 0, false);
		eps(aAct, a.stopState);

		RuleStartState ws = b.lexerRule(1, Token.INVALID_TYPE);
		BasicState wsMid = b.basic(1), wsAct = b.basic(1);
		atom(ws, wsMid, ' ');
		action(wsMid, wsAct, 1, 1, false);
		eps(wsAct, ws.stopState);

		RuleStartState bRule = b.lexerRule(2, 2);
		BasicState bMid = b.basic(2), bAct = b.basic(2);
		atom(bRule, bMid, 'b');
		action(bMid, bAct, 2, 2, false);
		eps(bAct, bRule.stopState);

		eps(defMode, a);
		eps(defMode, ws);
		eps(mode1, bRule);
		b.lexerActions(new LexerPushModeAction(1), LexerSkipAction.INSTANCE, LexerPopModeAction.INSTANCE);
		return b.build();
	}

	/** Replaces {@link System#err} with a sink stream and returns the previous stream for {@code finally} restore. */
	public static PrintStream muteErr() {
		PrintStream orig = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		return orig;
	}

	/** Executes {@code action} while suppressing deliberate {@link System#err} diagnostics. */
	public static void silenceErr(Runnable action) {
		PrintStream orig = muteErr();
		try {
			action.run();
		}
		finally {
			System.setErr(orig);
		}
	}
}
