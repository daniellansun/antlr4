/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Shared lexer ATN builders, stream factories, and token-snapshot helpers for
 * runtime-core lexer, runner, frontier, batcher, and packed-stream test suites.
 */
final class LexerTestSupport {
	private LexerTestSupport() {
	}

	interface ActionFn {
		void run(TestLexer lex, int ruleIndex, int actionIndex);
	}

	interface PredFn {
		boolean test(TestLexer lex, int ruleIndex, int predIndex);
	}

	static final class ExplicitOptOutSim extends LexerATNSimulator {
		ExplicitOptOutSim(Lexer recog, ATN atn) {
			super(recog, atn);
		}

		@Override
		protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() {
			return null;
		}
	}

	static final class NonWritableToken implements Token {
		final int type;
		final int channel;
		final String text;
		final int tokenIndex;

		NonWritableToken(int type, int channel, String text) {
			this(type, channel, text, -1);
		}

		NonWritableToken(int type, int channel, String text, int tokenIndex) {
			this.type = type;
			this.channel = channel;
			this.text = text;
			this.tokenIndex = tokenIndex;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return tokenIndex; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	static final TokenFactory NON_WRITABLE_FACTORY = new TokenFactory() {
		@Override
		public Token create(Tuple2<? extends TokenSource, CharStream> source,
				int type, String text, int channel, int start, int stop, int line, int charPositionInLine) {
			String resolved = text != null ? text
				: (type == Token.EOF ? "<EOF>" : source.getItem2().getText(Interval.of(start, stop)));
			return new NonWritableToken(type, channel, resolved);
		}

		@Override
		public Token create(int type, String text) {
			return new NonWritableToken(type, Token.DEFAULT_CHANNEL, text);
		}
	};

	/**
	 * Reusable {@link Lexer} preserving all {@code LEXER_FAST_FLAGS} eligibility bits
	 * (does not override {@code skip}, {@code emit}, {@code emitEOF}, {@code nextToken}, or {@code setChannel}).
	 */
	static class TestLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final ActionFn actionFn;
		private final PredFn predFn;
		String[] modeNamesOverride;

		TestLexer(ATN atn, CharStream input) {
			this(atn, input, null, null, false);
		}

		TestLexer(ATN atn, CharStream input, boolean silent) {
			this(atn, input, null, null, silent);
		}

		TestLexer(ATN atn, CharStream input, ActionFn actionFn, PredFn predFn) {
			this(atn, input, actionFn, predFn, false);
		}

		TestLexer(ATN atn, CharStream input, ActionFn actionFn, PredFn predFn, boolean silent) {
			super(input);
			this.atn = atn;
			this.actionFn = actionFn;
			this.predFn = predFn;
			int n = atn.ruleToTokenType != null ? atn.ruleToTokenType.length : 1;
			this.ruleNames = new String[n];
			for (int i = 0; i < n; i++) {
				this.ruleNames[i] = "R" + i;
			}
			this._interp = new LexerATNSimulator(this, atn);
			if (silent) {
				removeErrorListeners();
			}
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "TestLexer.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public String[] getModeNames() {
			return modeNamesOverride != null ? modeNamesOverride : super.getModeNames();
		}

		@Override
		public void action(RuleContext ctx, int ruleIndex, int actionIndex) {
			if (actionFn != null) {
				actionFn.run(this, ruleIndex, actionIndex);
			}
		}

		@Override
		public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) {
			return predFn == null || predFn.test(this, ruleIndex, predIndex);
		}
	}

	static LexerInterpreter newInterpreter(ATN atn, CharStream input) {
		int n = atn.ruleToTokenType.length;
		List<String> names = new ArrayList<String>(n);
		for (int i = 0; i < n; i++) {
			names.add("T" + (i + 1));
		}
		return new LexerInterpreter("Interp.g4", VocabularyImpl.EMPTY_VOCABULARY,
			names, Collections.<String>emptyList(), Collections.singletonList("DEFAULT_MODE"), atn, input);
	}

	static CodePointCharStream bytesStream(String latin1) {
		byte[] bytes = latin1.getBytes(StandardCharsets.ISO_8859_1);
		return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)), "bytes");
	}

	static CodePointCharStream chars16Stream(String bmp) {
		return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(bmp.toCharArray())), "chars16");
	}

	static CodePointCharStream ints32Stream(String text) {
		int[] cps = text.codePoints().toArray();
		return CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)), "ints32");
	}

	static CodePointCharStream[] allFourStreams(String latin1) {
		return new CodePointCharStream[] {
			CharStreams.fromString(latin1),
			bytesStream(latin1),
			chars16Stream(latin1),
			ints32Stream(latin1)
		};
	}

	static String formatTok(Token t) {
		return t.getType() + ":" + t.getChannel() + "@" + t.getStartIndex() + ".." + t.getStopIndex()
			+ "(" + t.getLine() + ":" + t.getCharPositionInLine() + ")=" + t.getText();
	}

	static String snapshotTokens(TokenStream ts) {
		StringBuilder sb = new StringBuilder();
		while (true) {
			Token t = ts.LT(1);
			sb.append(formatTok(t)).append('|');
			if (t.getType() == Token.EOF) {
				break;
			}
			ts.consume();
		}
		return sb.toString();
	}

	static List<String> lexAllFormatted(Lexer lex) {
		List<String> out = new ArrayList<String>();
		Token tok;
		do {
			tok = lex.nextToken();
			out.add(formatTok(tok));
		} while (tok.getType() != Token.EOF);
		return out;
	}

	static void warmDfa(ATN atn, String warm) {
		for (int i = 0; i < 6; i++) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString(warm), true));
			while (cts.LA(1) != Token.EOF) {
				cts.consume();
			}
		}
		assertNotNull(atn.modeToDFA[0].s0.get());
	}

	static void warmFlat(ATN atn, String sample) {
		for (int i = 0; i < 6; i++) {
			CommonTokenStream w = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString(sample), true));
			w.fill();
		}
		DFA dfa = atn.modeToDFA[0];
		for (int i = 0; i < 128 && !dfa.ensureFlatLexerReady(256); i++) {
			// promote to flat
		}
	}

	static void assertTokenListParity(List<Token> expected, List<Token> actual) {
		assertEquals(expected.size(), actual.size());
		for (int i = 0; i < expected.size(); i++) {
			assertEquals("tok@" + i, formatTok(expected.get(i)), formatTok(actual.get(i)));
		}
	}

	static IntervalSet setOf(int... cps) {
		IntervalSet set = new IntervalSet();
		for (int cp : cps) {
			set.add(cp);
		}
		return set;
	}

	static void finalizeAtnStates(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
	}

	/**
	 * Fluent builder for clean lexer {@link ATN} graphs with zero mixed epsilon/non-epsilon states.
	 */
	static final class AtnBuilder {
		final ATN atn;
		final TokensStartState modeStart;
		private final List<RuleStartState> starts = new ArrayList<RuleStartState>();
		private final List<RuleStopState> stops = new ArrayList<RuleStopState>();
		private final List<Integer> tokenTypes = new ArrayList<Integer>();
		private LexerAction[] lexerActions = new LexerAction[0];

		AtnBuilder() {
			this(64);
		}

		AtnBuilder(int maxTokenType) {
			this.atn = new ATN(ATNType.LEXER, maxTokenType);
			this.modeStart = add(new TokensStartState(), -1);
		}

		<T extends ATNState> T add(T state, int ruleIndex) {
			state.ruleIndex = ruleIndex;
			atn.addState(state);
			return state;
		}

		RuleStartState beginRule(int tokenType) {
			int r = starts.size();
			RuleStartState s = add(new RuleStartState(), r);
			RuleStopState e = add(new RuleStopState(), r);
			s.stopState = e;
			starts.add(s);
			stops.add(e);
			tokenTypes.add(tokenType);
			modeStart.addTransition(new EpsilonTransition(s));
			return s;
		}

		void linkActionOrEpsilon(ATNState from, RuleStopState stop, int ruleIndex, int... actionIndices) {
			if (actionIndices == null || actionIndices.length == 0) {
				from.addTransition(new EpsilonTransition(stop));
				return;
			}
			ATNState cur = from;
			for (int i = 0; i < actionIndices.length; i++) {
				int actIdx = actionIndices[i];
				if (actIdx < 0) {
					continue;
				}
				boolean last = (i == actionIndices.length - 1);
				ATNState next = last ? (ATNState) stop : add(new BasicState(), ruleIndex);
				cur.addTransition(new ActionTransition(next, ruleIndex, actIdx, false));
				cur = next;
			}
			if (cur != stop) {
				cur.addTransition(new EpsilonTransition(stop));
			}
		}

		AtnBuilder actions(LexerAction... actions) {
			this.lexerActions = actions;
			return this;
		}

		AtnBuilder atom(int tokenType, int cp, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			if (actionIndices == null || actionIndices.length == 0) {
				s.addTransition(new AtomTransition(s.stopState, cp));
			}
			else {
				BasicState mid = add(new BasicState(), s.ruleIndex);
				s.addTransition(new AtomTransition(mid, cp));
				linkActionOrEpsilon(mid, s.stopState, s.ruleIndex, actionIndices);
			}
			return this;
		}

		AtnBuilder literal(int tokenType, String lit, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			ATNState cur = s;
			for (int i = 0; i < lit.length(); i++) {
				boolean last = (i == lit.length() - 1) && (actionIndices == null || actionIndices.length == 0);
				ATNState next = last ? (ATNState) s.stopState : add(new BasicState(), s.ruleIndex);
				cur.addTransition(new AtomTransition(next, lit.charAt(i)));
				cur = next;
			}
			if (cur != s.stopState) {
				linkActionOrEpsilon(cur, s.stopState, s.ruleIndex, actionIndices);
			}
			return this;
		}

		AtnBuilder set(int tokenType, IntervalSet set, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			if (actionIndices == null || actionIndices.length == 0) {
				s.addTransition(new SetTransition(s.stopState, set));
			}
			else {
				BasicState mid = add(new BasicState(), s.ruleIndex);
				s.addTransition(new SetTransition(mid, set));
				linkActionOrEpsilon(mid, s.stopState, s.ruleIndex, actionIndices);
			}
			return this;
		}

		AtnBuilder range(int tokenType, int a, int b, int... actionIndices) {
			return set(tokenType, IntervalSet.of(a, b), actionIndices);
		}

		/** Clean {@code PlusBlockStartState}/{@code PlusLoopbackState} rule matching {@code set+}. */
		AtnBuilder plus(int tokenType, IntervalSet set, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			int r = s.ruleIndex;
			PlusBlockStartState blk = add(new PlusBlockStartState(), r);
			BlockEndState end = add(new BlockEndState(), r);
			PlusLoopbackState loop = add(new PlusLoopbackState(), r);
			blk.endState = end;
			blk.loopBackState = loop;
			atn.defineDecisionState(loop);
			s.addTransition(new EpsilonTransition(blk));
			blk.addTransition(new SetTransition(end, set));
			end.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			if (actionIndices == null || actionIndices.length == 0) {
				loop.addTransition(new EpsilonTransition(s.stopState));
			}
			else {
				BasicState act = add(new BasicState(), r);
				loop.addTransition(new EpsilonTransition(act));
				linkActionOrEpsilon(act, s.stopState, r, actionIndices);
			}
			return this;
		}

		AtnBuilder plusRange(int tokenType, int a, int b, int... actionIndices) {
			return plus(tokenType, IntervalSet.of(a, b), actionIndices);
		}

		/** Matches {@code prefix (~excl)* suffix} using clean star-loop states. */
		AtnBuilder delimited(int tokenType, String prefix, IntervalSet excl, String suffix, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			int r = s.ruleIndex;
			ATNState cur = s;
			for (int i = 0; i < prefix.length(); i++) {
				BasicState nxt = add(new BasicState(), r);
				cur.addTransition(new AtomTransition(nxt, prefix.charAt(i)));
				cur = nxt;
			}
			StarLoopEntryState entry = add(new StarLoopEntryState(), r);
			StarBlockStartState blk = add(new StarBlockStartState(), r);
			BlockEndState end = add(new BlockEndState(), r);
			StarLoopbackState back = add(new StarLoopbackState(), r);
			BasicState exit = add(new BasicState(), r);
			blk.endState = end;
			entry.loopBackState = back;
			atn.defineDecisionState(entry);
			cur.addTransition(new EpsilonTransition(entry));
			entry.addTransition(new EpsilonTransition(blk));
			entry.addTransition(new EpsilonTransition(exit));
			blk.addTransition(new NotSetTransition(end, excl));
			end.addTransition(new EpsilonTransition(back));
			back.addTransition(new EpsilonTransition(entry));
			ATNState tail = exit;
			for (int i = 0; i < suffix.length(); i++) {
				BasicState nxt = add(new BasicState(), r);
				tail.addTransition(new AtomTransition(nxt, suffix.charAt(i)));
				tail = nxt;
			}
			linkActionOrEpsilon(tail, s.stopState, r, actionIndices);
			return this;
		}

		/** Matches C-style block comments without mixed epsilon/non-epsilon states. */
		AtnBuilder blockComment(int tokenType, int... actionIndices) {
			RuleStartState s = beginRule(tokenType);
			int r = s.ruleIndex;
			BasicState c1 = add(new BasicState(), r);
			BasicState body = add(new BasicState(), r);
			BasicState star = add(new BasicState(), r);
			BasicState end = add(new BasicState(), r);
			s.addTransition(new AtomTransition(c1, '/'));
			c1.addTransition(new AtomTransition(body, '*'));
			body.addTransition(new AtomTransition(star, '*'));
			body.addTransition(new NotSetTransition(body, IntervalSet.of('*')));
			star.addTransition(new AtomTransition(end, '/'));
			star.addTransition(new AtomTransition(star, '*'));
			star.addTransition(new NotSetTransition(body, setOf('*', '/')));
			linkActionOrEpsilon(end, s.stopState, r, actionIndices);
			return this;
		}

		ATN build(boolean finalizeStates) {
			atn.ruleToStartState = starts.toArray(new RuleStartState[starts.size()]);
			atn.ruleToStopState = stops.toArray(new RuleStopState[stops.size()]);
			atn.ruleToTokenType = new int[tokenTypes.size()];
			for (int i = 0; i < tokenTypes.size(); i++) {
				atn.ruleToTokenType[i] = tokenTypes.get(i);
			}
			atn.lexerActions = lexerActions;
			atn.defineMode("DEFAULT_MODE", modeStart);
			if (finalizeStates) {
				finalizeAtnStates(atn);
			}
			return atn;
		}

		ATN build() {
			return build(false);
		}
	}

	/**
	 * Java-like 9-rule lexer ATN used by frontier scanner parity and cold-edge suites:
	 * ID, '(', ')', ';', '==', STRING, LINE_COMMENT, BLOCK_COMMENT, WS.
	 */
	static ATN buildJavaLikeAtn(boolean hiddenChannel) {
		LexerAction wsAct = hiddenChannel ? new LexerChannelAction(Token.HIDDEN_CHANNEL) : LexerSkipAction.INSTANCE;
		return new AtnBuilder()
			.actions(wsAct)
			.plusRange(1, 'a', 'z')
			.atom(2, '(')
			.atom(3, ')')
			.atom(4, ';')
			.literal(5, "==")
			.delimited(6, "\"", setOf('"', '\r', '\n'), "\"")
			.delimited(7, "//", setOf('\r', '\n'), "", 0)
			.blockComment(8, 0)
			.plus(9, setOf(' ', '\t', '\r', '\n', '\f'), 0)
			.build();
	}

	/**
	 * Builds the 5-rule rich lexer ATN: '/' {pred}?, '/', ' ' -> skip, [\r\n], 'a' | '\u4e2d' | U+1F600.
	 */
	static ATN buildRichLexerAtn() {
		AtnBuilder b = new AtnBuilder().actions(LexerSkipAction.INSTANCE);
		RuleStartState r0 = b.beginRule(10);
		BasicState r0m = b.add(new BasicState(), 0);
		BasicState r0p = b.add(new BasicState(), 0);
		r0.addTransition(new AtomTransition(r0m, '/'));
		r0m.addTransition(new PredicateTransition(r0p, 0, 0, false));
		r0p.addTransition(new EpsilonTransition(r0.stopState));

		b.atom(11, '/');
		b.atom(12, ' ', 0);
		b.set(13, IntervalSet.of('\n', '\r'));
		b.set(14, setOf('a', '\u4e2d', 0x1F600));
		return b.build();
	}

	/**
	 * Builds the 7-rule flexible ATN: 'a', 's'->skip, 'm'->more, 'x'->act0, 'y'->act1, ' '->ch(1), 'e' EOF 'z'.
	 */
	static ATN buildFlexAtn() {
		AtnBuilder b = new AtnBuilder().actions(
			LexerSkipAction.INSTANCE,
			LexerMoreAction.INSTANCE,
			new LexerCustomAction(3, 0),
			new LexerCustomAction(4, 1),
			new LexerChannelAction(Lexer.HIDDEN));
		b.atom(1, 'a');
		b.atom(2, 's', 0);
		b.atom(3, 'm', 1);
		b.atom(4, 'x', 2);
		b.atom(5, 'y', 3);
		b.atom(6, ' ', 4);
		RuleStartState r6 = b.beginRule(7);
		BasicState m6a = b.add(new BasicState(), 6);
		BasicState m6b = b.add(new BasicState(), 6);
		r6.addTransition(new AtomTransition(m6a, 'e'));
		m6a.addTransition(new AtomTransition(m6b, IntStream.EOF));
		m6b.addTransition(new AtomTransition(r6.stopState, 'z'));
		return b.build();
	}

	/**
	 * Direct-packed eligible 2-rule ATN: ID ([a-z]+), WS ([ \t]+ -> skip or HIDDEN).
	 */
	static ATN buildDirectEligibleAtn(boolean skipWs) {
		return new AtnBuilder()
			.actions(skipWs ? LexerSkipAction.INSTANCE : new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.plusRange(1, 'a', 'z')
			.plus(2, setOf(' ', '\t'), 0)
			.build();
	}

	static final class CustomWritableToken implements WritableToken {
		int type;
		int channel;
		String text;
		int index = -1;

		CustomWritableToken(int type, int channel, String text) {
			this.type = type;
			this.channel = channel;
			this.text = text;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return index; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
		@Override public void setText(String text) { this.text = text; }
		@Override public void setType(int ttype) { this.type = ttype; }
		@Override public void setLine(int line) {}
		@Override public void setCharPositionInLine(int pos) {}
		@Override public void setChannel(int channel) { this.channel = channel; }
		@Override public void setTokenIndex(int index) { this.index = index; }
	}
}
