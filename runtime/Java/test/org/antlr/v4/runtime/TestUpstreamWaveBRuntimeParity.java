/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.CodePointTransitions;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DFASerializer;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for Wave B runtime API parity ({@code U15}, {@code U16},
 * {@code U17}).
 */
public class TestUpstreamWaveBRuntimeParity {

	private static final class MinimalNoArgLexer extends Lexer {
		MinimalNoArgLexer() {
			super();
		}

		@Override
		public String[] getRuleNames() { return new String[0]; }

		@Override
		public String getGrammarFileName() { return "Minimal.g4"; }

		@Override
		public ATN getATN() { return new ATN(ATNType.LEXER, 0); }
	}

	private static final class ExposedRecognitionException extends RecognitionException {
		ExposedRecognitionException() {
			super("test", null, null, null);
		}

		void assignToken(Token tok) {
			setOffendingToken(tok);
		}
	}

	private static final class ExposedParserInterpreter extends ParserInterpreter {
		ExposedParserInterpreter(ATN atn, TokenStream input) {
			super("Test.g4", VocabularyImpl.EMPTY_VOCABULARY, Collections.singletonList("r"), atn, input);
		}

		int callVisitDecisionState(DecisionState ds) {
			return visitDecisionState(ds);
		}
	}

	private static final class ExposedSerializer extends DFASerializer {
		ExposedSerializer(DFA dfa) {
			super(dfa, VocabularyImpl.EMPTY_VOCABULARY);
		}

		String stateString(DFAState s) {
			return getStateString(s);
		}
	}

	@Test
	public void dfaStateGetAltSetAndDfaGetStatesAndProtectedSerializerHook() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		BasicBlockStartState start = new BasicBlockStartState();
		start.atn = atn;
		DFA dfa = new DFA(start, 0);

		DFAState emptyState = new DFAState(dfa, new ATNConfigSet());
		assertNull(emptyState.getAltSet());

		BasicState s1 = new BasicState();
		s1.stateNumber = 1;
		BasicState s2 = new BasicState();
		s2.stateNumber = 2;
		ATNConfigSet cs1 = new ATNConfigSet();
		cs1.add(ATNConfig.create(s1, 3, PredictionContext.EMPTY_LOCAL));
		cs1.add(ATNConfig.create(s2, 1, PredictionContext.EMPTY_LOCAL));
		cs1.add(ATNConfig.create(s2, 3, PredictionContext.EMPTY_LOCAL));
		DFAState stateA = new DFAState(dfa, cs1);
		stateA.stateNumber = 10;
		assertEquals(new HashSet<>(Arrays.asList(1, 3)), stateA.getAltSet());

		ATNConfigSet cs2 = new ATNConfigSet();
		cs2.add(ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL));
		DFAState stateB = new DFAState(dfa, cs2);
		stateB.stateNumber = 2;

		dfa.states.put(stateA, stateA);
		dfa.states.put(stateB, stateB);

		List<DFAState> ordered = dfa.getStates();
		assertEquals(2, ordered.size());
		assertEquals(2, ordered.get(0).stateNumber);
		assertEquals(10, ordered.get(1).stateNumber);

		ExposedSerializer ser = new ExposedSerializer(dfa);
		assertEquals("s2", ser.stateString(stateB));
	}

	@Test
	public void integerListToCharArrayAndUtilsHelpers() {
		IntegerList empty = new IntegerList();
		assertEquals(0, empty.toCharArray().length);
		assertNull(Utils.toCharArray(null));

		IntegerList mixed = new IntegerList();
		mixed.add('A');
		mixed.add(0x1F600); // supplementary code point (surrogate pair)
		mixed.add('Z');
		char[] expected = new String(new int[] { 'A', 0x1F600, 'Z' }, 0, 3).toCharArray();
		assertArrayEquals(expected, mixed.toCharArray());
		assertArrayEquals(expected, Utils.toCharArray(mixed));

		assertNull(Utils.expandTabs(null, 4));
		assertEquals("a   b\n\t".replace("\t", "    "), Utils.expandTabs("a\tb\n\t", 4));
		try {
			Utils.expandTabs("a\tb", 0);
			fail("Expected IllegalArgumentException for tabSize <= 0");
		}
		catch (IllegalArgumentException expectedEx) {
			// expected
		}
		assertEquals("   ", Utils.spaces(3));
		assertEquals("", Utils.spaces(0));
		assertEquals("\n\n", Utils.newlines(2));
		assertEquals("abab", Utils.sequence(2, "ab"));
		assertEquals("", Utils.sequence(-1, "ab"));
		assertEquals(3, Utils.count("banana", 'a'));
		assertEquals(0, Utils.count(null, 'a'));
	}

	@Test
	public void parserRuleContextLinksTerminalAndErrorNodeParents() {
		ParserRuleContext parent = new ParserRuleContext();
		ParserRuleContext otherParent = new ParserRuleContext();
		TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(1, "x"));
		leaf.setParent(otherParent);
		parent.addChild((TerminalNode) leaf);
		assertSame(parent, leaf.getParent());

		ErrorNodeImpl err = new ErrorNodeImpl(new CommonToken(1, "bad"));
		err.setParent(otherParent);
		ErrorNode added = parent.addErrorNode(err);
		assertSame(err, added);
		assertSame(parent, err.getParent());
	}

	@Test
	public void lexerNoArgConstructorAndValidateInputStreamNullGuards() {
		MinimalNoArgLexer lexer = new MinimalNoArgLexer();
		assertNull(lexer.getInputStream());
		// Must not throw NPE or UnsupportedOperationException when interpreter/ATN or input is null
		lexer.setInputStream(CharStreams.fromString("abc"));
		assertEquals("abc", lexer.getInputStream().toString());
		lexer.setInputStream(null);
		assertNull(lexer.getInputStream());
	}

	@Test
	public void unbufferedCharStreamCharsetConstructorAndInterpreterRuleContextAndRecognitionException() {
		byte[] utf8 = "héllo".getBytes(StandardCharsets.UTF_8);
		UnbufferedCharStream stream = new UnbufferedCharStream(new ByteArrayInputStream(utf8), 16, StandardCharsets.UTF_8);
		assertEquals('h', stream.LA(1));
		stream.consume();
		assertEquals('é', stream.LA(1));

		try {
			new UnbufferedCharStream(new ByteArrayInputStream(utf8), 16, null);
			fail("Expected NullPointerException for null charset");
		}
		catch (NullPointerException expected) {
			// expected
		}

		InterpreterRuleContext emptyCtx = new InterpreterRuleContext();
		assertEquals(-1, emptyCtx.getRuleIndex());

		ExposedRecognitionException ex = new ExposedRecognitionException();
		Token tok = new CommonToken(1, "offending");
		ex.assignToken(tok);
		assertSame(tok, ex.getOffendingToken());

		// ParserInterpreter.visitDecisionState returns 1 without syncing when transitions <= 1
		ATN atn = new ATN(ATNType.PARSER, 1);
		BasicBlockStartState ds = new BasicBlockStartState();
		ds.decision = 0;
		ds.addTransition(new EpsilonTransition(new BasicState()));
		atn.addState(ds);
		ExposedParserInterpreter pi = new ExposedParserInterpreter(atn, new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())));
		assertEquals(1, pi.callVisitDecisionState(ds));
	}

	@Test
	public void codePointTransitionsFoldsSingleBmpCodePointRangeToAtom() {
		BasicState target = new BasicState();
		Transition singleBmp = CodePointTransitions.createWithCodePointRange(target, 'a', 'a');
		assertTrue(singleBmp instanceof AtomTransition);
		assertEquals('a', ((AtomTransition) singleBmp).label);

		Transition rangeBmp = CodePointTransitions.createWithCodePointRange(target, 'a', 'z');
		assertTrue(rangeBmp instanceof RangeTransition);

		Transition singleSmp = CodePointTransitions.createWithCodePointRange(target, 0x1F600, 0x1F600);
		assertTrue(singleSmp instanceof SetTransition);
	}

	@Test
	public void utilsSequenceOverflowAndExpandTabsIdentityFastPath() {
		String noTabs = "plain text without tabs";
		assertSame("expandTabs must return original String when no tab is present",
			noTabs, Utils.expandTabs(noTabs, 4));
		try {
			Utils.sequence(600_000_000, "abcd");
			fail("Expected OutOfMemoryError on signed int capacity overflow");
		}
		catch (OutOfMemoryError expected) {
			// expected
		}
	}
}
