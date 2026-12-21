/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Trees;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted branch/edge coverage tests for Iteration 1 runtime optimizations:
 * 3-inline-slot unified {@link SmallChildList}, lazy delta chunks and page-0
 * reuse in {@link TokenList}, {@link IntegerList} cached {@code _top},
 * {@link BufferedTokenStream} / {@link CommonTokenStream} edge guards,
 * {@link Parser#_ltMinus1Slow()}, and {@link Trees#evaluatePureTree}.
 */
public class TestIteration1RuntimeCoverage {

	@Test
	public void testSmallChildListThreeSlotAndFourSlotBoundaries() {
		// 1. materializeAllSlots at size == 3 (both raw Token and non-Token in slot 2)
		ParserRuleContext owner = new ParserRuleContext();
		CommonToken t0 = new CommonToken(1, "a");
		CommonToken t1 = new CommonToken(2, "b");
		CommonToken t2 = new CommonToken(3, "c");
		owner.addRawTokenChild(t0);
		owner.addRawTokenChild(t1);
		owner.addRawTokenChild(t2);
		SmallChildList list = (SmallChildList) owner.children;
		assertEquals(3, list.size());
		assertEquals(0, list.tailArrayCapacity());
		list.materializeAllSlots();
		assertTrue(list.rawGet(2, 3) instanceof TerminalNodeImpl);
		// Second call sees already-materialized non-Token in slot 2
		list.materializeAllSlots();
		assertEquals(3, list.size());

		// 2. add(index, elem) at size == 3 for index = 0, 1, 2
		for (int idx = 0; idx < 3; idx++) {
			SmallChildList s3 = new SmallChildList();
			TerminalNodeImpl n0 = new TerminalNodeImpl(t0);
			TerminalNodeImpl n1 = new TerminalNodeImpl(t1);
			TerminalNodeImpl n2 = new TerminalNodeImpl(t2);
			TerminalNodeImpl ins = new TerminalNodeImpl(new CommonToken(4, "x"));
			s3.add(n0);
			s3.add(n1);
			s3.add(n2);
			s3.add(idx, ins);
			assertEquals(4, s3.size());
			assertEquals(SmallChildList.INITIAL_TAIL_CAPACITY, s3.tailArrayCapacity());
			assertSame(ins, s3.get(idx));
		}

		// 3. remove(index) at size == 4 for index = 0, 1, 2 (demotes tail array back to inline slot 2)
		for (int idx = 0; idx < 3; idx++) {
			SmallChildList s4 = new SmallChildList();
			TerminalNodeImpl n0 = new TerminalNodeImpl(t0);
			TerminalNodeImpl n1 = new TerminalNodeImpl(t1);
			TerminalNodeImpl n2 = new TerminalNodeImpl(t2);
			TerminalNodeImpl n3 = new TerminalNodeImpl(new CommonToken(4, "d"));
			s4.add(n0);
			s4.add(n1);
			s4.add(n2);
			s4.add(n3);
			ParseTree[] expected = new ParseTree[] { n0, n1, n2, n3 };
			ParseTree removed = s4.remove(idx);
			assertSame(expected[idx], removed);
			assertEquals(3, s4.size());
			assertEquals(0, s4.tailArrayCapacity());
			int pos = 0;
			for (int k = 0; k < 4; k++) {
				if (k != idx) {
					assertSame(expected[k], s4.get(pos++));
				}
			}
		}

		// 4. set() OOB and listIterator(index) OOB
		SmallChildList empty = new SmallChildList();
		try {
			empty.set(-1, new TerminalNodeImpl(t0));
			fail("Expected OOB");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			empty.set(0, new TerminalNodeImpl(t0));
			fail("Expected OOB");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		// 5. BLOCKER #6: hybrid ParseTree + Token node must never NPE in custom List<ParseTree>
		// or get wrapped/corrupted inside SmallChildList!
		final CommonToken hybridBacking = new CommonToken(7, "hyb");
		final class HybridTreeToken extends CommonToken implements TerminalNode {
			HybridTreeToken() { super(hybridBacking); }
			@Override public Token getSymbol() { return this; }
			@Override public RuleNode getParent() { return null; }
			@Override public void setParent(RuleContext parent) { }
			@Override public Object getPayload() { return this; }
			@Override public ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitTerminal(this); }
			@Override public String getText() { return "hyb"; }
			@Override public String toStringTree(Parser parser) { return "hyb"; }
			@Override public String toStringTree() { return "hyb"; }
		}
		HybridTreeToken hybrid = new HybridTreeToken();
		// Custom List<ParseTree> (scl == null)
		ParserRuleContext customListCtx = new ParserRuleContext();
		customListCtx.children = new ArrayList<ParseTree>(Collections.<ParseTree>singletonList(hybrid));
		assertSame(hybrid, customListCtx.getChild(HybridTreeToken.class, 0));
		assertSame(hybrid, customListCtx.getToken(7, 0));
		assertEquals(Collections.<TerminalNode>singletonList(hybrid), customListCtx.getTokens(7));

		// SmallChildList with owner != null (mixed with real raw token)
		ParserRuleContext sclCtx = new ParserRuleContext();
		sclCtx.addRawTokenChild(t0);
		sclCtx.addAnyChild(hybrid);
		assertSame(hybrid, sclCtx.getChild(HybridTreeToken.class, 0));
		assertSame(hybrid, sclCtx.getToken(7, 0));
		assertEquals(Collections.<TerminalNode>singletonList(hybrid), sclCtx.getTokens(7));
		((SmallChildList) sclCtx.children).materializeAllSlots();
		assertSame(hybrid, sclCtx.children.get(1));
		assertSame(hybrid, sclCtx.children.set(1, hybrid));
		assertSame(hybrid, sclCtx.children.remove(1));
	}

	@Test
	public void testTokenListLazyDeltaAndPage0ReuseAndDemote() {
		CharStream cs = CharStreams.fromString("abcdef");
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(null, cs);
		TokenList list = new TokenList();

		// Pure-packed chunk 0 -> zero delta chunk allocated!
		for (int i = 0; i < 10; i++) {
			list.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 1, 1, i, null);
		}
		assertTrue(list.packedMode);
		assertTrue(list.hasPackedChunkMetadata(0));
		assertFalse(list.hasDeltaChunk(0));

		// Clear in packed mode with small directory -> reuses page 0!
		list.clear();
		assertFalse(list.packedMode);
		assertEquals(0, list.size());
		// Refill into reused page 0
		list.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null);
		assertEquals(1, list.typeAtFast(0));
		assertFalse(list.hasDeltaChunk(0));

		// Mixed object + packed in same chunk allocates delta chunk lazily
		list.add(new CommonToken(2, "obj"));
		list.appendPacked(src, 3, Token.DEFAULT_CHANNEL, 1, 2, 1, 1, null);
		assertTrue(list.hasDeltaChunk(0));
		assertEquals(3, list.typeAtFast(2));

		// Grow past INITIAL_CHUNK_DIR (16 chunks = 4096 tokens) to exercise directory growth & non-reused clear
		TokenList big = new TokenList();
		for (int i = 0; i < (17 * TokenList.CHUNK_SIZE) + 5; i++) {
			if (i == 17 * TokenList.CHUNK_SIZE) {
				big.add(new CommonToken(9, "mix"));
			}
			else {
				big.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null);
			}
		}
		assertTrue(big.hasDeltaChunk(17));
		assertFalse(big.hasDeltaChunk(0));
		big.clear();
		assertEquals(0, big.size());

		// Also cover MINOR #15: object-mode clear() followed by packed append keeps chunk 0 identity-packed (zero deltaChunk)
		TokenList objThenPacked = new TokenList();
		objThenPacked.add(new CommonToken(1, "obj"));
		objThenPacked.clear();
		objThenPacked.appendPacked(src, 2, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null);
		assertTrue(objThenPacked.packedMode);
		assertFalse(objThenPacked.hasDeltaChunk(0));
		assertEquals(2, objThenPacked.typeAtFast(0));

		// Also cover demoteToObjectMode when size == 0
		TokenList emptyPacked = new TokenList();
		emptyPacked.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null);
		emptyPacked.remove(0);
		assertEquals(0, emptyPacked.size());
		emptyPacked.add(0, new CommonToken(5, "x"));
		assertFalse(emptyPacked.packedMode);
		assertEquals(1, emptyPacked.size());
	}

	@Test
	public void testIntegerListCachedTopAllMutators() {
		IntegerStack stack = new IntegerStack();
		try {
			stack.peek();
			fail("Expected IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			stack.pop();
			fail("Expected IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
		}

		// Empty addAll branches
		stack.addAll(new int[0]);
		stack.addAll(new IntegerList());
		stack.addAll(Collections.<Integer>emptyList());
		stack.sort();
		assertTrue(stack.isEmpty());

		// Populated addAll / set / removeAt / removeRange / sort
		stack.addAll(new int[] { 10, 20 });
		assertEquals(20, stack.peek());
		IntegerList other = new IntegerList();
		other.add(30);
		stack.addAll(other);
		assertEquals(30, stack.peek());
		stack.addAll(Arrays.asList(5, 15));
		assertEquals(15, stack.peek());
		stack.set(0, 99);
		assertEquals(15, stack.peek());
		stack.set(stack.size() - 1, 42);
		assertEquals(42, stack.peek());
		stack.sort();
		assertEquals(99, stack.peek());
		// removeAt leaving non-empty and leaving empty
		stack.removeAt(stack.size() - 1);
		assertEquals(42, stack.peek());
		stack.removeRange(0, stack.size());
		assertTrue(stack.isEmpty());
		stack.push(7);
		assertEquals(7, stack.removeAt(0));
		assertTrue(stack.isEmpty());
		stack.push(11);
		stack.push(22);
		stack.removeRange(0, 1);
		assertEquals(22, stack.peek());
		assertEquals(22, stack.pop());
		assertTrue(stack.isEmpty());
	}

	@Test
	public void testBufferedAndCommonTokenStreamAndParserAndTreesEdges() {
		// 1. BufferedTokenStream.getTokens range guards + EOF type filter
		CommonToken t0 = new CommonToken(1, "a");
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(t0, eof)));
		bts.fill();
		BitSet types = new BitSet();
		types.set(1);
		assertEquals(1, bts.getTokens(0, 1, types).size());
		assertNull(bts.getTokens(1, 0, types));
		try {
			bts.getTokens(0, -1, types);
			fail("Expected IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			bts.getTokens(5, 1, types);
			fail("Expected IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
		}

		// 2. BufferedTokenStream.nextTokenOnChannel with swapped custom tokens list (non-fastTokens)
		BufferedTokenStream customBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "h") {{ setChannel(Lexer.HIDDEN); }},
			new CommonToken(2, "k")
		)));
		customBts.tokens = new ArrayList<Token>();
		customBts.tokens.add(new CommonToken(1, "h") {{ setChannel(Lexer.HIDDEN); }});
		customBts.fetchedEOF = true;
		// startedInRange = true, next index exceeds tokenCount() and sync() returns false
		assertEquals(0, customBts.nextTokenOnChannel(0, Token.DEFAULT_CHANNEL));
		// startedInRange = false (i < 0 with custom tokens list hitting fallback branch)
		BufferedTokenStream syncBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "h") {{ setChannel(Lexer.HIDDEN); }},
			new CommonToken(2, "k")
		)));
		syncBts.tokens = new ArrayList<Token>();
		assertEquals(1, syncBts.nextTokenOnChannel(0, Token.DEFAULT_CHANNEL));

		// 3. CommonTokenStream.nextOnChannelIndexAndType when packedMode == true and source is non-Lexer
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		cts.fastTokens.packedMode = true;
		long packed = cts.nextOnChannelIndexAndType(-1);
		assertTrue(packed >= 0L);
		cts.fill();
		assertTrue(cts.nextOnChannelIndexAndType(0) >= 0L);

		// 4. Parser._ltMinus1Slow when cachedLTMinus1 is null during pushNewRecursionContext
		final ATN atn = new ATN(ATNType.PARSER, 2);
		CommonTokenStream pStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "y"))));
		Parser parser = new Parser(pStream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "X", "Y" }; }
			@Override public String[] getRuleNames() { return new String[] { "expr" }; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		ParserRuleContext root = new ParserRuleContext();
		parser._ctx = root;
		pStream.consume();
		pStream.cachedLTMinus1 = null;
		ParserRuleContext rec = new ParserRuleContext();
		parser.pushNewRecursionContext(rec, 0, 0);
		assertNotNull(root.stop);

		// 5. Trees.evaluatePureTree directly on a TerminalNode root and on a custom non-ParserRuleContext RuleNode (MINOR #16)
		final TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(1, "42"));
		PureSemanticSpec<String> spec = new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token token) { return token.getText(); }
			@Override public String reduceAlt(int ruleIndex, int altNum, List<String> childValues, List<Token> tokens) {
				return "r" + ruleIndex + ":" + childValues.get(0);
			}
		};
		assertEquals("42", Trees.evaluatePureTree(leaf, spec));
		List<String> out = new ArrayList<String>();
		assertTrue(Trees.tryEvaluatePureTree(leaf, spec, out));
		assertEquals(Collections.singletonList("42"), out);

		final RuleContext rc = new RuleContext() {
			@Override public int getRuleIndex() { return 3; }
		};
		RuleNode customRuleNode = new RuleNode() {
			@Override public RuleContext getRuleContext() { return rc; }
			@Override public RuleNode getParent() { return null; }
			@Override public void setParent(RuleContext parent) { }
			@Override public Object getPayload() { return rc; }
			@Override public ParseTree getChild(int i) { return leaf; }
			@Override public int getChildCount() { return 1; }
			@Override public Interval getSourceInterval() { return Interval.INVALID; }
			@Override public <T> T accept(ParseTreeVisitor<? extends T> visitor) { return visitor.visitChildren(this); }
			@Override public String getText() { return "42"; }
			@Override public String toStringTree(Parser parser) { return "(r 42)"; }
			@Override public String toStringTree() { return "(r 42)"; }
		};
		assertEquals("r3:42", Trees.evaluatePureTree(customRuleNode, spec));
	}
}
