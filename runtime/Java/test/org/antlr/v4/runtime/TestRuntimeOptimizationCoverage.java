/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive unit tests covering core runtime optimizations introduced for
 * {@link SmallChildList}, {@link ParserRuleContext}, {@link Parser} compact
 * generated-code hooks, {@link DefaultErrorStrategy#tryFastSync},
 * {@link VocabularyImpl#buildTokenNames}, {@link Utils#unpackNames},
 * {@link CodePointBuffer}, {@link CodePointCharStream}, {@link CharStreams},
 * {@link CommonTokenStream}, {@link Lexer}, and {@link CodePointLexerRunner}.
 */
public class TestRuntimeOptimizationCoverage {

	private static TerminalNodeImpl node(int type, String text) {
		return new TerminalNodeImpl(new CommonToken(type, text));
	}

	@Test
	public void smallChildListFullListContractAndTransitions() {
		TerminalNodeImpl t0 = node(1, "a");
		TerminalNodeImpl t1 = node(2, "b");
		TerminalNodeImpl t2 = node(3, "c");
		TerminalNodeImpl t3 = node(4, "d");
		TerminalNodeImpl t4 = node(5, "e");
		TerminalNodeImpl t5 = node(6, "f");

		SmallChildList list = new SmallChildList();
		assertTrue(list.isEmpty());
		assertEquals(0, list.size());
		assertEquals("[]", list.toString());
		assertNull(list.getOrNull(-1));
		assertNull(list.getOrNull(0));
		assertEquals(0, list.tailArrayCapacity());
		assertEquals(-1, list.indexOf(t0));
		assertEquals(-1, list.lastIndexOf(t0));
		assertFalse(list.contains(t0));
		assertFalse(list.remove(t0));
		assertArrayEquals(new Object[0], list.toArray());
		ParseTree[] big = new ParseTree[] { t0, t1 };
		assertSame(big, list.toArray(big));
		assertNull(big[0]);

		// replaceLast on empty appends
		list.replaceLast(t0);
		assertEquals(1, list.size());
		assertSame(t0, list.get(0));
		assertSame(t0, list.getOrNull(0));
		assertNull(list.getOrNull(1));
		list.replaceLast(t1);
		assertSame(t1, list.get(0));

		// 1 -> 2 inline, set, replaceLast, remove(0)
		list.add(t2);
		assertEquals(2, list.size());
		assertSame(t2, list.get(1));
		assertSame(t2, list.getOrNull(1));
		list.replaceLast(t3);
		assertSame(t3, list.get(1));
		assertSame(t3, list.set(1, t2));
		assertSame(t1, list.set(0, t0));
		assertArrayEquals(new Object[] { t0, t2 }, list.toArray());
		assertEquals(2, list.toArray(new ParseTree[0]).length);

		// remove(0) when size == 2 collapses to size == 1
		assertSame(t0, list.remove(0));
		assertEquals(1, list.size());
		assertSame(t2, list.get(0));

		// add(0, elem) when size == 1 -> size == 2
		list.add(0, t0);
		assertEquals(Arrays.asList(t0, t2), list);

		// add(0, elem) when size == 2 -> size == 3 (still inline, 0 backing array!)
		list.add(0, t1);
		assertEquals(Arrays.asList(t1, t0, t2), list);
		assertEquals(0, list.tailArrayCapacity());

		// remove(1) when size == 3 -> size == 2
		assertSame(t0, list.remove(1));
		assertEquals(Arrays.asList(t1, t2), list);
		assertEquals(0, list.tailArrayCapacity());

		// add(1, elem) when size == 2 -> size == 3, remove(0) when size == 3 -> size == 2
		list.add(1, t0);
		assertEquals(Arrays.asList(t1, t0, t2), list);
		assertSame(t1, list.remove(0));
		assertEquals(Arrays.asList(t0, t2), list);

		// addFast 2 -> 3 -> 4 -> 5 -> 6 (allocates initial tail capacity 8 at size == 4)
		list.add(t3);
		list.add(t4);
		list.add(t5);
		list.add(t1);
		assertEquals(6, list.size());
		assertTrue(list.tailArrayCapacity() >= 4);
		assertSame(t1, list.getOrNull(5));
		list.replaceLast(t5);
		assertSame(t5, list.get(5));
		assertSame(t5, list.set(5, t1));

		// trimToSize shrinks excess capacity to size - 2
		list.add(t0);
		list.removeLast();
		list.trimToSize();
		assertEquals(list.size() - 2, list.tailArrayCapacity());
		// second trimToSize is a no-op
		list.trimToSize();

		// add(0, e) and add(mid, e) on size >= 3 triggering ensureTailCapacity
		list.add(0, t4);
		list.add(3, t3);
		assertEquals(8, list.size());
		assertSame(t4, list.remove(0));
		assertSame(t3, list.remove(2));
		assertEquals(6, list.size());
		assertTrue(list.remove(t5));
		assertEquals(5, list.size());

		// removeLast down through 5 -> 4 -> 3 -> 2 -> 1 -> 0
		while (!list.isEmpty()) {
			list.removeLast();
		}
		assertEquals(0, list.size());
		try {
			list.removeLast();
			fail("expected IndexOutOfBoundsException");
		} catch (IndexOutOfBoundsException expected) {
		}
	}

	@Test
	public void smallChildListBulkOpsIteratorsSubListEqualsCopyFrom() {
		TerminalNodeImpl t0 = node(1, "a");
		TerminalNodeImpl t1 = node(2, "b");
		TerminalNodeImpl t2 = node(3, "c");
		TerminalNodeImpl t3 = node(4, "d");

		SmallChildList list = new SmallChildList(t0);
		assertFalse(list.addAll(Collections.<ParseTree>emptyList()));
		assertTrue(list.addAll(Arrays.<ParseTree>asList(t1, t2, t1)));
		assertTrue(list.addAll(1, Collections.<ParseTree>singletonList(t3)));
		assertEquals(Arrays.asList(t0, t3, t1, t2, t1), list);
		assertEquals(2, list.indexOf(t1));
		assertEquals(4, list.lastIndexOf(t1));
		assertTrue(list.containsAll(Arrays.asList(t0, t2)));
		assertFalse(list.containsAll(Arrays.asList(t0, node(9, "z"))));

		// equals / hashCode / toString against RandomAccess and non-RandomAccess lists
		List<ParseTree> arrList = new ArrayList<ParseTree>(list);
		List<ParseTree> linkedList = new LinkedList<ParseTree>(list);
		assertTrue(list.equals(list));
		assertFalse(list.equals("not-a-list"));
		assertFalse(list.equals(Collections.singletonList(t0)));
		assertTrue(list.equals(arrList));
		assertTrue(list.equals(linkedList));
		assertEquals(arrList.hashCode(), list.hashCode());
		assertEquals(arrList.toString(), list.toString());
		arrList.set(2, t0);
		linkedList.set(2, t0);
		assertFalse(list.equals(arrList));
		assertFalse(list.equals(linkedList));

		// null element handling in hashCode / equals / toString
		SmallChildList withNull = new SmallChildList();
		withNull.add(null);
		withNull.add(t0);
		assertEquals(Arrays.asList(null, t0).hashCode(), withNull.hashCode());
		assertEquals("[null, a]", withNull.toString());

		// batchRemove: retainAll & removeAll
		assertTrue(list.retainAll(Arrays.asList(t0, t1, t2)));
		assertFalse(list.retainAll(Arrays.asList(t0, t1, t2)));
		assertTrue(list.removeAll(Collections.singletonList(t1)));
		assertFalse(list.removeAll(Collections.singletonList(t3)));
		assertEquals(Arrays.asList(t0, t2), list);

		// Iterator & ListIterator
		Iterator<ParseTree> it = list.iterator();
		try {
			it.remove();
			fail("expected IllegalStateException");
		} catch (IllegalStateException expected) {
		}
		assertTrue(it.hasNext());
		assertSame(t0, it.next());
		it.remove();
		assertSame(t2, it.next());
		assertFalse(it.hasNext());
		try {
			it.next();
			fail("expected NoSuchElementException");
		} catch (NoSuchElementException expected) {
		}

		// Fail-fast ConcurrentModificationException on Iterator & ListIterator
		Iterator<ParseTree> cmeIt = list.iterator();
		list.add(t1);
		try {
			cmeIt.next();
			fail("expected ConcurrentModificationException");
		} catch (ConcurrentModificationException expected) {
		}
		list.removeLast();

		ListIterator<ParseTree> lit = list.listIterator();
		assertFalse(lit.hasPrevious());
		assertEquals(0, lit.nextIndex());
		assertEquals(-1, lit.previousIndex());
		try {
			lit.previous();
			fail("expected NoSuchElementException");
		} catch (NoSuchElementException expected) {
		}
		try {
			lit.set(t0);
			fail("expected IllegalStateException");
		} catch (IllegalStateException expected) {
		}
		lit.add(t0);
		assertSame(t2, lit.next());
		lit.set(t3);
		assertSame(t3, lit.previous());
		lit.remove();
		assertEquals(Collections.singletonList(t0), list);

		// SubList + fail-fast comodification (both SubList own iterator and root modification)
		list.addAll(Arrays.<ParseTree>asList(t1, t2, t3));
		List<ParseTree> sub = list.subList(1, 3);
		assertEquals(2, sub.size());
		assertSame(t1, sub.get(0));
		assertSame(t2, sub.set(1, t0));
		Iterator<ParseTree> subIt = sub.iterator();
		sub.add(1, t3);
		try {
			subIt.next();
			fail("expected ConcurrentModificationException on SubList iterator");
		} catch (ConcurrentModificationException expected) {
		}
		assertEquals(3, sub.size());
		assertSame(t3, sub.remove(1));
		assertEquals(2, sub.size());
		try { sub.get(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { sub.get(2); fail(); } catch (IndexOutOfBoundsException expected) {}
		// Root structural modification invalidates existing SubList
		list.add(t3);
		try {
			sub.get(0);
			fail("expected ConcurrentModificationException on root modification");
		} catch (ConcurrentModificationException expected) {
		}
		list.removeLast();
		try { list.subList(-1, 1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.subList(0, 99); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.subList(2, 1); fail(); } catch (IllegalArgumentException expected) {}
		try { list.get(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.set(99, t0); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.add(-1, t0); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.remove(99); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.addAll(-1, Collections.<ParseTree>emptyList()); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.listIterator(99); fail(); } catch (IndexOutOfBoundsException expected) {}

		// copyForCopyFrom for sizes 0, 1, 2, 4 including ErrorNodeImpl re-parenting
		ParserRuleContext dst = new ParserRuleContext();
		assertEquals(0, SmallChildList.copyForCopyFrom(Collections.<ParseTree>emptyList(), dst).size());
		ErrorNodeImpl err0 = new ErrorNodeImpl(new CommonToken(1, "e0"));
		SmallChildList c1 = SmallChildList.copyForCopyFrom(Collections.<ParseTree>singletonList(err0), dst);
		assertEquals(1, c1.size());
		assertSame(dst, err0.getParent());
		ErrorNodeImpl err1 = new ErrorNodeImpl(new CommonToken(2, "e1"));
		SmallChildList c2 = SmallChildList.copyForCopyFrom(Arrays.<ParseTree>asList(t0, err1), dst);
		assertEquals(2, c2.size());
		assertSame(dst, err1.getParent());
		SmallChildList c4 = SmallChildList.copyForCopyFrom(Arrays.<ParseTree>asList(t0, t1, err1, t3), dst);
		assertEquals(4, c4.size());
		assertSame(t3, c4.get(3));

		list.clear();
		assertTrue(list.isEmpty());
	}

	@Test
	public void parserRuleContextCustomChildrenListPaths() {
		ParserRuleContext ctx = new ParserRuleContext();
		assertNull(ctx.getChild(0));
		TerminalNodeImpl t0 = node(1, "a");
		TerminalNodeImpl t1 = node(2, "b");
		ctx.replaceLastChild(t0); // children == null branch
		assertSame(t0, ctx.getChild(0));
		assertNull(ctx.getChild(-1));
		assertNull(ctx.getChild(5));

		// Replace internal children with ArrayList to exercise non-SmallChildList branches
		ctx.children = new ArrayList<ParseTree>();
		ctx.replaceLastChild(t0); // empty ArrayList branch
		assertEquals(1, ctx.getChildCount());
		ctx.replaceLastChild(t1); // non-empty ArrayList branch
		assertSame(t1, ctx.getChild(0));
		ctx.addAnyChild(t0); // ArrayList add branch
		assertEquals(2, ctx.getChildCount());
		assertNull(ctx.getChild(-1));
		assertNull(ctx.getChild(99));
		ctx.removeLastChild(); // ArrayList remove branch
		assertEquals(1, ctx.getChildCount());
		Parser.TrimToSizeListener.INSTANCE.exitEveryRule(ctx);
		ctx.children = null;
		ctx.removeLastChild(); // null children branch
	}

	@Test
	public void vocabularyBuildTokenNamesAndUtilsUnpackStrings() {
		VocabularyImpl vocab = new VocabularyImpl(
			new String[] { null, "'+'", null, null },
			new String[] { null, "PLUS", "ID", null });
		String[] names = VocabularyImpl.buildTokenNames(vocab, 4);
		assertArrayEquals(new String[] { "<INVALID>", "'+'", "ID", "<INVALID>" }, names);

		assertArrayEquals(new String[0], Utils.unpackNames(""));
		assertArrayEquals(new String[] { "a" }, Utils.unpackNames("a"));
		assertArrayEquals(new String[] { null, "x", null, "y", null }, Utils.unpackNames("\0x\0\0y\0"));
	}

	@Test
	public void parserCompactHooksAndDefaultErrorStrategyTryFastSync() {
		// Minimal synthetic ATN with one rule and one 3-alt LL(1) decision:
		// s0(RuleStart) -> s1(StarBlockStart, dec=0) -> s2(match 1) / s3(match 2) / s4(match 4) -> s5(RuleStop)
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;
		StarBlockStartState dec = new StarBlockStartState();
		dec.decision = 0;
		BasicState b1 = new BasicState();
		BasicState b2 = new BasicState();
		BasicState end = new BasicState();
		atn.addState(r0);
		atn.addState(dec);
		atn.addState(b1);
		atn.addState(b2);
		atn.addState(end);
		atn.addState(stop0);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(b1));
		dec.addTransition(new EpsilonTransition(b2));
		BasicState b4 = new BasicState();
		atn.addState(b4);
		dec.addTransition(new EpsilonTransition(b4));
		b1.addTransition(new AtomTransition(end, 1));
		b2.addTransition(new AtomTransition(end, 2));
		b4.addTransition(new AtomTransition(end, 4));
		end.addTransition(new EpsilonTransition(stop0));
		atn.defineDecisionState(dec);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(3, "c"),
			new CommonToken(1, "a"),
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(4, "d"),
			new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(toks));

		class TrackedCtx extends ParserRuleContext {
			int alt;
			TrackedCtx(ParserRuleContext parent, int invokingState) { super(parent, invokingState); }
			@Override public int getAltNumber() { return alt; }
			@Override public void setAltNumber(int altNumber) { this.alt = altNumber; }
		}

		class HookParser extends Parser {
			HookParser(TokenStream input) {
				super(input);
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getTokenNames() { return new String[] { "", "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "Hook.g4"; }
			@Override public ATN getATN() { return atn; }

			void exerciseHooks() {
				ParserRuleContext root = _enter(new TrackedCtx(null, -1), 0, 0);
				assertSame(root, _ctx);
				ParserRuleContext child = _enter1(new TrackedCtx(_ctx, 0), 0, 0);
				assertEquals(1, child.getAltNumber());
				exitRule();

				// _lt1, _matchSet2, _matchSetMask, _matchWildcard, _matchOpt, _matchStar, _matchOptPredict, _matchStarPredict
				assertEquals(1, _lt1(b1.stateNumber).getType());
				assertEquals(1, _matchSet2(b1.stateNumber, 1, 2).getType());
				assertEquals(2, _matchSetMask(b2.stateNumber, 0, (1L << 2) | (1L << 3)).getType());
				assertEquals(3, _matchWildcard(end.stateNumber).getType());

				// _matchOpt match & miss
				_matchOpt(dec.stateNumber, b1.stateNumber, 99);
				_matchOpt(dec.stateNumber, b1.stateNumber, 1);

				// _matchOptPredict match & miss
				_matchOptPredict(dec.stateNumber, b1.stateNumber, 0, 2, 2);
				_matchOptPredict(dec.stateNumber, b1.stateNumber, 0, 1, 1);

				// _matchStarPredict enter (token 2) & exit (token 4 -> alt 3 != 2), then consume 4 leaving EOF
				_matchStarPredict(dec.stateNumber, b2.stateNumber, dec.stateNumber, 0, 2, 2);
				assertEquals(4, _match(b4.stateNumber, 4).getType());

				// _syncPredictDeferred: LA(1) is EOF, not in {1, 2, 4} -> tryFastSync returns false -> 0
				setErrorHandler(new DefaultErrorStrategy());
				int d0 = _syncPredictDeferred(dec.stateNumber, 0);
				assertEquals(0, d0);

				// Test tryFastSync when errorRecoveryMode == true
				DefaultErrorStrategy strat = (DefaultErrorStrategy) getErrorHandler();
				strat.beginErrorCondition(this);
				assertTrue(strat.tryFastSync(this, dec.stateNumber));
				strat.endErrorCondition(this);

				// _enterDeferredAlt, _swapOuterAlt, _enterRecAlt, _enterRecDeferred, _unrollDeferredRec
				ParserRuleContext dAlt = _enterDeferredAlt(new TrackedCtx(_ctx, 0), 0, 0, dec.stateNumber, 2);
				assertEquals(2, dAlt.getAltNumber());
				ParserRuleContext swapped = _swapOuterAlt(new TrackedCtx(dAlt.getParent(), 0), 3);
				assertEquals(3, swapped.getAltNumber());
				exitRule();

				ParserRuleContext parentCtx = _ctx;
				_precedenceStack.push(0);
				ParserRuleContext recAlt = _enterRecAlt(new TrackedCtx(parentCtx, 0), dec.stateNumber);
				assertEquals(1, recAlt.getAltNumber());
				_enterRecDeferred(new TrackedCtx(parentCtx, 0), 0, 0);
				_unrollDeferredRec(parentCtx);
				assertSame(parentCtx, _ctx);

				// _recover attaches exception to authentic rule context
				NoViableAltException nvae = new NoViableAltException(this);
				_recover(root, nvae);
				assertSame(nvae, root.exception);

				// _matchEOF
				assertEquals(Token.EOF, _matchEOF(stop0.stateNumber).getType());
				exitRule();
			}

			void exerciseDeferredPredictDirect() {
				// Pure tryFastSll contract: cold DFA returns 0, warm SLL/LL(1) returns alt 1 without touching _ctx,
				// and LL_EXACT_AMBIG_DETECTION / force_global_context / custom error strategy all safely return 0.
				setInputStream(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
					new CommonToken(1, "a"), new CommonToken(Token.EOF, "<EOF>")))));
				setErrorHandler(new DefaultErrorStrategy());
				atn.clearDFA();
				assertEquals("Cold DFA must fall back (0) to authentic context", 0, _syncPredictDeferred(dec.stateNumber, 0));

				// Warm DFA using authentic context
				ParserRuleContext realCtx = new TrackedCtx(null, -1);
				assertEquals(1, _interp.adaptivePredict(_input, 0, realCtx));
				// Now warm SLL / LL(1) succeeds with zero context allocation
				assertEquals(1, _syncPredictDeferred(dec.stateNumber, 0));

				// LL_EXACT_AMBIG_DETECTION must fall back (0)
				_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
				assertEquals(0, _syncPredictDeferred(dec.stateNumber, 0));
				_interp.setPredictionMode(PredictionMode.LL);

				// force_global_context must fall back (0)
				_interp.force_global_context = true;
				assertEquals(0, _syncPredictDeferred(dec.stateNumber, 0));
				_interp.force_global_context = false;

				// Custom DefaultErrorStrategy subclass overriding sync makes _tryFastSync return false -> 0
				setErrorHandler(new DefaultErrorStrategy() {
					@Override public void sync(Parser recognizer) { super.sync(recognizer); }
				});
				assertEquals(0, _syncPredictDeferred(dec.stateNumber, 0));
			}
		}

		HookParser hp = new HookParser(stream);
		hp.exerciseHooks();
		hp.exerciseDeferredPredictDirect();
	}

	@Test
	public void codePointBufferChunkBoundarySurrogatesAndStreams() throws Exception {
		// Split a surrogate pair right across the 256-char chunk boundary in CodePointBuffer.Builder
		StringBuilder sb = new StringBuilder(600);
		for (int i = 0; i < 255; i++) {
			sb.append('a');
		}
		sb.append("\uD83D\uDE00"); // U+1F600 split across index 255 / 256!
		sb.append("tail\u00E9\u4E2D");
		String input = sb.toString();

		CodePointBuffer.Builder b = CodePointBuffer.builder(16);
		b.append(CharBuffer.wrap(input.toCharArray()));
		CodePointCharStream cs = CodePointCharStream.fromBuffer(b.build(), "chunk-test");
		assertEquals("chunk-test", cs.getSourceName());
		assertEquals(input, cs.getText(Interval.of(0, cs.size() - 1)));
		assertEquals(0x1F600, cs.LA(256));

		// Read-only CharBuffer (wrap(CharSequence)) & String multi-chunk (> 256) upgrades:
		// BYTE -> CHAR, BYTE -> INT, and CHAR -> INT must never throw BufferOverflowException!
		StringBuilder roByteToChar = new StringBuilder(600);
		for (int i = 0; i < 300; i++) {
			roByteToChar.append('x');
		}
		roByteToChar.append('\u4E2D'); // triggers BYTE -> CHAR upgrade in chunk 2
		for (int i = 0; i < 280; i++) {
			roByteToChar.append('y');
		}
		String sByteToChar = roByteToChar.toString();
		CodePointBuffer.Builder bRo1 = CodePointBuffer.builder(16);
		bRo1.append(CharBuffer.wrap((CharSequence) sByteToChar));
		CodePointCharStream csRo1 = CodePointCharStream.fromBuffer(bRo1.build());
		assertEquals(sByteToChar, csRo1.getText(Interval.of(0, csRo1.size() - 1)));

		StringBuilder roByteToInt = new StringBuilder(600);
		for (int i = 0; i < 300; i++) {
			roByteToInt.append('a');
		}
		roByteToInt.append("\uD83D\uDE00"); // triggers BYTE -> INT upgrade in chunk 2
		for (int i = 0; i < 280; i++) {
			roByteToInt.append('b');
		}
		String sByteToInt = roByteToInt.toString();
		CodePointBuffer.Builder bRo2 = CodePointBuffer.builder(16);
		bRo2.append(CharBuffer.wrap((CharSequence) sByteToInt));
		CodePointCharStream csRo2 = CodePointCharStream.fromBuffer(bRo2.build());
		assertEquals(sByteToInt, csRo2.getText(Interval.of(0, csRo2.size() - 1)));
		assertEquals(0x1F600, csRo2.LA(301));

		StringBuilder roCharToInt = new StringBuilder(600);
		roCharToInt.append('\u4E2D');
		for (int i = 0; i < 300; i++) {
			roCharToInt.append('\u4E00');
		}
		roCharToInt.append("\uD83D\uDE80"); // triggers CHAR -> INT upgrade in chunk 2
		for (int i = 0; i < 280; i++) {
			roCharToInt.append('\u4E01');
		}
		String sCharToInt = roCharToInt.toString();
		CodePointBuffer.Builder bRo3 = CodePointBuffer.builder(16);
		bRo3.append(CharBuffer.wrap((CharSequence) sCharToInt));
		CodePointCharStream csRo3 = CodePointCharStream.fromBuffer(bRo3.build());
		assertEquals(sCharToInt, csRo3.getText(Interval.of(0, csRo3.size() - 1)));
		assertEquals(0x1F680, csRo3.LA(302));

		// Same multi-chunk upgrades via Builder.append(String)
		CodePointBuffer.Builder bStr = CodePointBuffer.builder(16);
		bStr.append(sByteToInt);
		CodePointCharStream csStr = CodePointCharStream.fromBuffer(bStr.build());
		assertEquals(sByteToInt, csStr.getText(Interval.of(0, csStr.size() - 1)));

		// Also exercise BYTE -> CHAR and CHAR -> INT transitions across CharBuffer chunks
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(4);
		b2.append(CharBuffer.wrap("ascii"));
		b2.append(CharBuffer.wrap("\u4E2D\u6587"));
		b2.append(CharBuffer.wrap("\uD83D\uDE00"));
		CodePointCharStream cs2 = CodePointCharStream.fromBuffer(b2.build());
		assertEquals("ascii\u4E2D\u6587\uD83D\uDE00", cs2.getText(Interval.of(0, cs2.size() - 1)));

		// CharStreams.fromString / fromReader / fromStream edge cases
		CharStream empty = CharStreams.fromString("");
		assertEquals(0, empty.size());
		assertEquals(IntStream.EOF, empty.LA(1));
		CharStream nonAsciiBmp = CharStreams.fromString("abc\u4E2Ddef");
		assertEquals('\u4E2D', nonAsciiBmp.LA(4));
		CharStream nonAsciiSmp = CharStreams.fromString("x\uD83D\uDE00y");
		assertEquals(0x1F600, nonAsciiSmp.LA(2));
		assertEquals("from-reader", CharStreams.fromReader(new StringReader("from-reader")).getText(Interval.of(0, 10)));
		assertEquals("from-stream", CharStreams.fromStream(
			new ByteArrayInputStream("from-stream".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8)
			.getText(Interval.of(0, 10)));
	}

	@Test
	public void commonTokenStreamChunkedScanAndCustomTokenFallback() {
		// Create > TokenList.CHUNK_SIZE (1024) hidden tokens followed by an on-channel token
		List<Token> many = new ArrayList<Token>(1100);
		for (int i = 0; i < 1050; i++) {
			CommonToken h = new CommonToken(2, " ");
			h.setChannel(Token.HIDDEN_CHANNEL);
			many.add(h);
		}
		many.add(new CommonToken(1, "id1"));
		many.add(new CommonToken(1, "id2"));
		many.add(new CommonToken(Token.EOF, "<EOF>"));

		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(many));
		assertEquals("id1", cts.LT(1).getText());
		assertEquals("id2", cts.LT(2).getText());
		cts.consume();
		assertEquals("id1", cts.LT(-1).getText());
		assertEquals(3, cts.getNumberOfOnChannelTokens());

		// Empty token stream (fetchedEOF=true, 0 tokens) throws IllegalStateException in nextOnChannel
		CommonTokenStream empty = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		empty.fetchedEOF = true;
		try {
			empty.nextOnChannel(Integer.MAX_VALUE);
			fail("expected IllegalStateException");
		} catch (IllegalStateException expected) {
		}
		try {
			empty.nextOnChannel(0);
			fail("expected IllegalStateException");
		} catch (IllegalStateException expected) {
		}
	}

	@Test
	public void codePointLexerRunner8Bit16Bit32BitAndLexerSlowPaths() {
		// Build a minimal Lexer ATN with 4 rules:
		// Rule 0 (type 1): [a-z]+       (ASCII self-loop)
		// Rule 1 (type 2): [ \t\r\n]+   (-> skip, tests newline/CR/CRLF & fast skip)
		// Rule 2 (type 3): '#'          (-> more, tests MORE path)
		// Rule 3 (type 4): [\u00E9\u4E2D\uD83D\uDE00] (non-ASCII 8/16/32-bit)
		ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		RuleStartState[] starts = new RuleStartState[4];
		RuleStopState[] stops = new RuleStopState[4];
		for (int i = 0; i < 4; i++) {
			starts[i] = new RuleStartState();
			starts[i].ruleIndex = i;
			stops[i] = new RuleStopState();
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
			modeStart.addTransition(new EpsilonTransition(starts[i]));
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		atn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,
			LexerMoreAction.INSTANCE,
			new LexerCustomAction(0, 0)
		};

		// Rule 0: [a-z]+ (PlusBlockStart + PlusLoopback)
		PlusBlockStartState p0 = new PlusBlockStartState();
		PlusLoopbackState lb0 = new PlusLoopbackState();
		BasicState m0 = new BasicState();
		p0.loopBackState = lb0;
		p0.ruleIndex = 0;
		lb0.ruleIndex = 0;
		m0.ruleIndex = 0;
		atn.addState(p0);
		atn.addState(lb0);
		atn.addState(m0);
		starts[0].addTransition(new EpsilonTransition(p0));
		p0.addTransition(new RangeTransition(m0, 'a', 'z'));
		m0.addTransition(new EpsilonTransition(lb0));
		lb0.addTransition(new EpsilonTransition(p0));
		lb0.addTransition(new EpsilonTransition(stops[0]));
		atn.defineDecisionState(lb0);

		// Rule 1: [ \t\r\n]+ -> skip
		BasicState s1 = new BasicState();
		s1.ruleIndex = 1;
		atn.addState(s1);
		IntervalSet ws = new IntervalSet();
		ws.add(' ');
		ws.add('\t');
		ws.add('\r');
		ws.add('\n');
		starts[1].addTransition(new SetTransition(s1, ws));
		s1.addTransition(new SetTransition(s1, ws));
		s1.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(stops[1], 1, 0, false));

		// Rule 2: '#' -> more
		BasicState s2 = new BasicState();
		s2.ruleIndex = 2;
		atn.addState(s2);
		starts[2].addTransition(new AtomTransition(s2, '#'));
		s2.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(stops[2], 2, 1, false));

		// Rule 3: U+00E9 | U+4E2D | U+1F600
		IntervalSet uni = new IntervalSet();
		uni.add(0x00E9);
		uni.add(0x4E2D);
		uni.add(0x1F600);
		starts[3].addTransition(new SetTransition(stops[3], uni));

		atn.defineDecisionState(modeStart);
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };

		class SyntheticLexer extends Lexer {
			SyntheticLexer(CharStream input) {
				super(input);
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "ID", "WS", "MORE_HASH", "UNI" }; }
			@Override public String getGrammarFileName() { return "Synthetic.g4"; }
			@Override public ATN getATN() { return atn; }
		}

		// 1. StringCharStream (execString) + newline / CR / CRLF / MORE / invalid char recovery + line/col tracking
		String sampleAscii = "foo   \nbar\r\nbaz\r#qux!end";
		SyntheticLexer lexStr = new SyntheticLexer(CharStreams.fromString(sampleAscii));
		List<Token> strTokens = collectTokens(lexStr);
		assertEquals(5, strTokens.size());
		assertEquals("foo", strTokens.get(0).getText());
		assertEquals(1, strTokens.get(0).getLine());
		assertEquals(0, strTokens.get(0).getCharPositionInLine());
		assertEquals("bar", strTokens.get(1).getText());
		assertEquals(2, strTokens.get(1).getLine());
		assertEquals(0, strTokens.get(1).getCharPositionInLine());
		assertEquals("baz", strTokens.get(2).getText());
		assertEquals(3, strTokens.get(2).getLine());
		assertEquals(0, strTokens.get(2).getCharPositionInLine());
		assertEquals("#qux", strTokens.get(3).getText());
		assertEquals(4, strTokens.get(3).getLine()); // standalone '\r' advances line per LexerATNSimulator.consume
		assertEquals(0, strTokens.get(3).getCharPositionInLine());
		assertEquals("end", strTokens.get(4).getText());

		// 2. 8-bit CodePointCharStream (exec8Bit) including multi-char self-loop, Latin-1 0xE9 & invalid char
		byte[] bytes = new byte[] { 'a', 'b', 'c', 'd', 'e', ' ', '\n', '\r', '\n', 'c', '\r', '#', 'd', (byte) 0xE9, '!' };
		CodePointBuffer buf8 = CodePointBuffer.withBytes(ByteBuffer.wrap(bytes));
		SyntheticLexer lex8 = new SyntheticLexer(CodePointCharStream.fromBuffer(buf8));
		assertEquals(Arrays.asList("abcde", "c", "#d", "\u00E9"), collectTexts(lex8));

		// 3. 16-bit CodePointCharStream (exec16Bit) including BMP U+4E2D, self-loop, skip, more, error
		char[] chars = "hello \n\r\n there\r#ok\u4E2D!".toCharArray();
		CodePointBuffer buf16 = CodePointBuffer.withChars(CharBuffer.wrap(chars));
		SyntheticLexer lex16 = new SyntheticLexer(CodePointCharStream.fromBuffer(buf16));
		assertEquals(Arrays.asList("hello", "there", "#ok", "\u4E2D"), collectTexts(lex16));

		// 4. 32-bit CodePointCharStream (exec32Bit) including multi-char self-loop, SMP U+1F600, skip, more, error
		int[] ints = new int[] { 'x', 'y', 'z', 'w', ' ', '\n', '\r', '#', 'z', 0x1F600, '!' };
		CodePointBuffer buf32 = CodePointBuffer.withInts(IntBuffer.wrap(ints));
		SyntheticLexer lex32 = new SyntheticLexer(CodePointCharStream.fromBuffer(buf32));
		assertEquals(Arrays.asList("xyzw", "#z", "\uD83D\uDE00"), collectTexts(lex32));

		// 5. Lexer.finishCodePointSlow FALLBACK_MATCH (optimize_tail_calls = false), custom _text, MORE/SKIP & NoViableAlt
		SyntheticLexer lexFallback = new SyntheticLexer(CharStreams.fromString("   #abc!xy"));
		lexFallback.getInterpreter().optimize_tail_calls = false;
		lexFallback.setText("preset"); // ensures initFallbackTokenState clears _text != null
		assertEquals(Arrays.asList("#abc", "xy"), collectTexts(lexFallback));

		// 6. Mid-token _input swap inside finishCodePointSlow (on SKIP and MORE)
		final boolean[] swapped = new boolean[2];
		class SwappingLexer extends SyntheticLexer {
			SwappingLexer(CharStream input) {
				super(input);
			}
			@Override
			public void skip() {
				super.skip();
				if (!swapped[0]) {
					swapped[0] = true;
					_input = CharStreams.fromString("#hi");
					_tokenFactorySourcePair = org.antlr.v4.runtime.misc.Tuple.create((TokenSource) this, _input);
				}
			}
			@Override
			public void more() {
				super.more();
				if (!swapped[1]) {
					swapped[1] = true;
					_input = CharStreams.fromString("ok");
					_tokenFactorySourcePair = org.antlr.v4.runtime.misc.Tuple.create((TokenSource) this, _input);
					_tokenStartCharIndex = 0;
				}
			}
		}
		SwappingLexer swapLex = new SwappingLexer(CharStreams.fromString("  abc"));
		List<String> swappedToks = collectTexts(swapLex);
		assertTrue("Expected skip() swap to fire", swapped[0]);
		assertTrue("Expected more() swap to fire", swapped[1]);
		assertEquals(Collections.singletonList("ok"), swappedToks);

		// 7. Mid-token swap from CodePointCharStream to non-CodePointCharStream (ANTLRInputStream)
		final boolean[] swappedToLegacy = new boolean[1];
		@SuppressWarnings("deprecation")
		SyntheticLexer legacySwapLex = new SyntheticLexer(CharStreams.fromString("  abc")) {
			@Override
			public void skip() {
				super.skip();
				if (!swappedToLegacy[0]) {
					swappedToLegacy[0] = true;
					_input = new ANTLRInputStream("xy");
					_tokenFactorySourcePair = org.antlr.v4.runtime.misc.Tuple.create((TokenSource) this, _input);
				}
			}
		};
		assertEquals(Collections.singletonList("xy"), collectTexts(legacySwapLex));
		assertTrue("Expected swap to ANTLRInputStream to fire", swappedToLegacy[0]);
	}

	@Test
	public void codePointLexerRunnerInitializesTokenStartBeforeLeadingPredicate() {
		// Regression test: leading lexer semantic predicate evaluated during resolveFastStartState
		// MUST observe the CURRENT token's _tokenStartCharIndex / _tokenStartLine / _tokenStartCharPositionInLine,
		// not the previous token's stale values!
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		modeStart.decision = 0;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0; r0.stopState = stop0;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState stop1 = new RuleStopState(); stop1.ruleIndex = 1; r1.stopState = stop1;
		BasicState predTarget = new BasicState(); predTarget.ruleIndex = 0;
		atn.addState(modeStart); atn.addState(r0); atn.addState(stop0);
		atn.addState(r1); atn.addState(stop1); atn.addState(predTarget);
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { stop0, stop1 };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[0];

		// Rule 0 (type 1): {_tokenStartCharPositionInLine == 0}? 'a'
		// Rule 1 (type 2): 'a' | '\n'
		// In ANTLR4 lexer ATNs, modeStart links to each RuleStartState via EpsilonTransition,
		// and leading semantic predicates hang off the RuleStartState.
		modeStart.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new PredicateTransition(predTarget, 0, 0, false));
		predTarget.addTransition(new AtomTransition(stop0, 'a'));
		modeStart.addTransition(new EpsilonTransition(r1));
		IntervalSet set = new IntervalSet();
		set.add('a');
		set.add('\n');
		r1.addTransition(new SetTransition(stop1, set));
		atn.defineDecisionState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };

		final List<Integer> observedStartIndex = new ArrayList<Integer>();
		final List<Integer> observedStartLine = new ArrayList<Integer>();
		final List<Integer> observedStartCol = new ArrayList<Integer>();
		Lexer predLex = new Lexer(CharStreams.fromString("aa\na")) {
			@Override public String[] getRuleNames() { return new String[] { "BOL_A", "OTHER" }; }
			@Override public String getGrammarFileName() { return "BolPred.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				observedStartIndex.add(_tokenStartCharIndex);
				observedStartLine.add(_tokenStartLine);
				observedStartCol.add(_tokenStartCharPositionInLine);
				return _tokenStartCharPositionInLine == 0;
			}
		};
		predLex.setInterpreter(new LexerATNSimulator(predLex, atn));
		List<Token> toks = collectTokens(predLex);
		assertEquals(4, toks.size());
		assertEquals(1, toks.get(0).getType()); // 'a' at line 1 col 0 -> BOL_A
		assertEquals(2, toks.get(1).getType()); // 'a' at line 1 col 1 -> OTHER
		assertEquals(2, toks.get(2).getType()); // '\n' at line 1 col 2 -> OTHER
		assertEquals(1, toks.get(3).getType()); // 'a' at line 2 col 0 -> BOL_A
		assertEquals(Arrays.asList(0, 1, 2, 3), observedStartIndex);
		assertEquals(Arrays.asList(1, 1, 1, 2), observedStartLine);
		assertEquals(Arrays.asList(0, 1, 2, 0), observedStartCol);
	}

	@Test
	public void commonTokenStreamConsumeEofAndChunkCrossingOffChannel() {
		// 1. Over 270 off-channel tokens (> TokenList.CHUNK_SIZE = 256) between on-channel tokens
		//    followed by trailing off-channel tokens before EOF -> hits scanBufferedOnChannelIndex chunk boundary
		//    and consumeBufferedOffChannel (!fetchedEOF and fetchedEOF paths)
		List<Token> toks = new ArrayList<Token>();
		CommonToken first = new CommonToken(1, "first");
		toks.add(first);
		for (int i = 0; i < 270; i++) {
			CommonToken h = new CommonToken(2, "ws");
			h.setChannel(Token.HIDDEN_CHANNEL);
			toks.add(h);
		}
		CommonToken second = new CommonToken(1, "second");
		toks.add(second);
		for (int i = 0; i < 5; i++) {
			CommonToken h = new CommonToken(2, "ws2");
			h.setChannel(Token.HIDDEN_CHANNEL);
			toks.add(h);
		}
		CommonToken third = new CommonToken(1, "third");
		toks.add(third);

		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		assertEquals("first", cts.LT(1).getText());
		// Pre-fetch 275 tokens into buffer without reaching EOF so consume() scans across chunk boundary
		cts.LT(2);
		cts.seek(0);
		assertEquals("first", cts.LT(1).getText());
		cts.consume(); // scans > 256 buffered off-channel tokens across chunk boundary!
		assertEquals("second", cts.LT(1).getText());

		// Now buffer only the 5 trailing hidden tokens (before third) via sync without fetching third, then consume()
		cts.sync(cts.index() + 5);
		cts.consume(); // buffered off-channel ends before on-channel -> !fetchedEOF -> fetchNextOnChannel
		assertEquals("third", cts.LT(1).getText());

		// Fill to EOF, consume "third" -> lands on EOF, then consume() on EOF throws IllegalStateException
		cts.fill();
		cts.consume();
		assertEquals(Token.EOF, cts.LT(1).getType());
		try {
			cts.consume();
			fail("Expected IllegalStateException when consuming EOF");
		} catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("EOF"));
		}
	}

	private static List<String> collectTexts(Lexer lex) {
		List<String> out = new ArrayList<String>();
		for (Token t : collectTokens(lex)) {
			out.add(t.getText());
		}
		return out;
	}

	private static List<Token> collectTokens(Lexer lex) {
		List<Token> out = new ArrayList<Token>();
		while (true) {
			Token t = lex.nextToken();
			if (t.getType() == Token.EOF) {
				break;
			}
			out.add(t);
		}
		return out;
	}
}
