/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Shared parser ATN builders, minimal {@link Parser} stubs, token-stream
 * factories, and recording listeners for runtime-core parser, error-strategy,
 * diagnostics, rule-context, and walker test suites.
 */
final class ParserTestSupport {

	private ParserTestSupport() {
	}

	static final Vocabulary AB_VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'" },
		new String[] { null, "A", "B", "C" }
	);

	static <T extends ATNState> T addState(ATN atn, T st, int ruleIndex) {
		st.ruleIndex = ruleIndex;
		atn.addState(st);
		return st;
	}

	static CommonToken tokAt(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		t.setLine(1);
		t.setCharPositionInLine(index);
		return t;
	}

	static CommonTokenStream streamOfTypes(int... types) {
		List<Token> list = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			String txt = types[i] == 1 ? "a" : (types[i] == 2 ? "b" : "t" + types[i]);
			list.add(tokAt(types[i], txt, i));
		}
		list.add(tokAt(Token.EOF, "<EOF>", types.length));
		return new CommonTokenStream(new ListTokenSource(list));
	}

	static CommonTokenStream streamOfTokens(Token... tokens) {
		List<Token> list = new ArrayList<Token>(tokens.length + 1);
		boolean hasEof = false;
		for (int i = 0; i < tokens.length; i++) {
			Token t = tokens[i];
			if (t instanceof WritableToken && t.getTokenIndex() < 0) {
				((WritableToken) t).setTokenIndex(i);
			}
			if (t.getType() == Token.EOF) {
				hasEof = true;
			}
			list.add(t);
		}
		if (!hasEof) {
			list.add(tokAt(Token.EOF, "<EOF>", list.size()));
		}
		return new CommonTokenStream(new ListTokenSource(list));
	}

	/** Builds {@code r0 : tokTypes[0] tokTypes[1] ... ;} with zero mixed epsilon/non-epsilon states. */
	static ATN buildSequenceAtn(int maxTokenType, int... tokTypes) {
		ATN atn = new ATN(ATNType.PARSER, Math.max(maxTokenType, 2));
		RuleStartState start = addState(atn, new RuleStartState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		start.stopState = stop;
		ATNState cur = start;
		for (int i = 0; i < tokTypes.length; i++) {
			ATNState next = (i == tokTypes.length - 1) ? (ATNState) stop : addState(atn, new BasicState(), 0);
			cur.addTransition(new AtomTransition(next, tokTypes[i]));
			cur = next;
		}
		if (tokTypes.length == 0) {
			start.addTransition(new EpsilonTransition(stop));
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	/** Builds {@code r0 : (altTokens[0] | altTokens[1] | ...) ;} with decision 0. */
	static ATN buildChoiceAtn(int maxTokenType, int... altTokens) {
		ATN atn = new ATN(ATNType.PARSER, Math.max(maxTokenType, 2));
		RuleStartState start = addState(atn, new RuleStartState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		start.stopState = stop;
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 0);
		BlockEndState end = addState(atn, new BlockEndState(), 0);
		dec.endState = end;
		end.startState = dec;
		start.addTransition(new EpsilonTransition(dec));
		for (int t : altTokens) {
			BasicState branch = addState(atn, new BasicState(), 0);
			dec.addTransition(new EpsilonTransition(branch));
			branch.addTransition(new AtomTransition(end, t));
		}
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	/** Builds {@code r0 : r1 B ; r1 : (A | B) ;} where A=1, B=2. */
	static ATN buildTwoRuleChoiceAtn() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = addState(atn, new RuleStartState(), 0);
		BasicState r0Follow = addState(atn, new BasicState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0.stopState = r0Stop;
		RuleStartState r1 = addState(atn, new RuleStartState(), 1);
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 1);
		BlockEndState end = addState(atn, new BlockEndState(), 1);
		dec.endState = end;
		end.startState = dec;
		BasicState a1 = addState(atn, new BasicState(), 1);
		BasicState a2 = addState(atn, new BasicState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1.stopState = r1Stop;
		atn.defineDecisionState(dec);
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(r0Stop, 2));
		r1.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(r1Stop));
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.clearDFA();
		return atn;
	}

	/** Builds {@code r0 : (tok1 tok2)* ;} with star-loop decision 0. */
	static ATN buildStarPairAtn(int tok1, int tok2) {
		ATN atn = new ATN(ATNType.PARSER, Math.max(tok1, tok2));
		RuleStartState rStart = addState(atn, new RuleStartState(), 0);
		RuleStopState rStop = addState(atn, new RuleStopState(), 0);
		rStart.stopState = rStop;
		StarLoopEntryState loopEntry = addState(atn, new StarLoopEntryState(), 0);
		StarBlockStartState blkStart = addState(atn, new StarBlockStartState(), 0);
		BlockEndState blkEnd = addState(atn, new BlockEndState(), 0);
		blkStart.endState = blkEnd;
		blkEnd.startState = blkStart;
		BasicState mid = addState(atn, new BasicState(), 0);
		StarLoopbackState loopBack = addState(atn, new StarLoopbackState(), 0);
		loopEntry.loopBackState = loopBack;
		LoopEndState loopEnd = addState(atn, new LoopEndState(), 0);
		loopEnd.loopBackState = loopBack;
		rStart.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(blkStart));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		blkStart.addTransition(new AtomTransition(mid, tok1));
		mid.addTransition(new AtomTransition(blkEnd, tok2));
		blkEnd.addTransition(new EpsilonTransition(loopBack));
		loopBack.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(rStop));
		atn.defineDecisionState(loopEntry);
		atn.ruleToStartState = new RuleStartState[] { rStart };
		atn.ruleToStopState = new RuleStopState[] { rStop };
		atn.decisionToDFA = new DFA[] { new DFA(loopEntry, 0) };
		return atn;
	}

	/**
	 * Builds context-sensitive ATN: {@code r0: r2 B C; r1: r2 C; r2: A B | A;} (A=1, B=2, C=3).
	 */
	static ATN buildContextSensitiveAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0.stopState = r0Stop;
		RuleStartState r1 = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1.stopState = r1Stop;
		RuleStartState r2 = addState(atn, new RuleStartState(), 2);
		RuleStopState r2Stop = addState(atn, new RuleStopState(), 2);
		r2.stopState = r2Stop;
		BasicState r0Fol = addState(atn, new BasicState(), 0);
		BasicState r0Mid = addState(atn, new BasicState(), 0);
		r0.addTransition(new RuleTransition(r2, 2, 0, r0Fol));
		r0Fol.addTransition(new AtomTransition(r0Mid, 2));
		r0Mid.addTransition(new AtomTransition(r0Stop, 3));
		BasicState r1Fol = addState(atn, new BasicState(), 1);
		r1.addTransition(new RuleTransition(r2, 2, 0, r1Fol));
		r1Fol.addTransition(new AtomTransition(r1Stop, 3));
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 2);
		BlockEndState end = addState(atn, new BlockEndState(), 2);
		dec.endState = end;
		BasicState a1a = addState(atn, new BasicState(), 2);
		BasicState a1b = addState(atn, new BasicState(), 2);
		BasicState a2 = addState(atn, new BasicState(), 2);
		r2.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1a));
		dec.addTransition(new EpsilonTransition(a2));
		a1a.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(end, 2));
		a2.addTransition(new AtomTransition(end, 1));
		end.addTransition(new EpsilonTransition(r2Stop));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		r2Stop.addTransition(new EpsilonTransition(r0Fol));
		r2Stop.addTransition(new EpsilonTransition(r1Fol));
		for (ATNState s : atn.states) {
			s.onlyHasEpsilonTransitions();
		}
		return atn;
	}

	/** Clean reusable {@link Parser} stub with zero deprecation warnings. */
	static class MiniParser extends Parser {
		private final ATN atn;
		private final Vocabulary vocab;
		private final String[] ruleNames;
		private final String serialized;

		MiniParser(TokenStream input, ATN atn, Vocabulary vocab, String[] ruleNames, boolean withSerialized, boolean silent) {
			super(input);
			this.atn = atn;
			this.vocab = vocab != null ? vocab : AB_VOCAB;
			this.ruleNames = ruleNames != null ? ruleNames : new String[] { "r0" };
			this.serialized = (withSerialized && atn != null)
				? ATNSerializer.getSerializedAsString(atn, Arrays.asList(this.ruleNames))
				: null;
			if (atn != null) {
				setInterpreter(new ParserATNSimulator(this, atn));
			}
			if (silent) {
				removeErrorListeners();
			}
		}

		MiniParser(TokenStream input, ATN atn, boolean silent) {
			this(input, atn, AB_VOCAB, new String[] { "r0" }, false, silent);
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public String getSerializedATN() {
			if (serialized != null) {
				return serialized;
			}
			return super.getSerializedATN();
		}
	}

	static final class RecordingParseListener implements ParseTreeListener {
		final List<String> events = new ArrayList<String>();

		@Override public void visitTerminal(TerminalNode node) { events.add("T:" + node.getText()); }
		@Override public void visitErrorNode(ErrorNode node) { events.add("E:" + node.getText()); }
		@Override public void enterEveryRule(ParserRuleContext ctx) { events.add("enter:" + ctx.invokingState); }
		@Override public void exitEveryRule(ParserRuleContext ctx) { events.add("exit:" + ctx.invokingState); }
	}

	/** Hybrid {@link CommonToken} implementing {@link org.antlr.v4.runtime.tree.ParseTree}. */
	static final class HybridTokenParseTree extends CommonToken implements org.antlr.v4.runtime.tree.ParseTree {
		private static final long serialVersionUID = 1L;

		HybridTokenParseTree(int type, String text) {
			super(type, text);
		}

		@Override public org.antlr.v4.runtime.tree.ParseTree getParent() { return null; }
		@Override public void setParent(RuleContext parent) { }
		@Override public Object getPayload() { return this; }
		@Override public org.antlr.v4.runtime.tree.ParseTree getChild(int i) { return null; }
		@Override public int getChildCount() { return 0; }
		@Override public String toStringTree() { return getText(); }
		@Override public String toStringTree(Parser parser) { return getText(); }
		@Override public org.antlr.v4.runtime.misc.Interval getSourceInterval() { return org.antlr.v4.runtime.misc.Interval.INVALID; }
		@Override public <T> T accept(org.antlr.v4.runtime.tree.ParseTreeVisitor<? extends T> visitor) { return null; }
	}
}
