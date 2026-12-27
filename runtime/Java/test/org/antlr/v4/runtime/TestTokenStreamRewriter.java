/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link TokenStreamRewriter}, covering inserts,
 * replacements, deletions, named programs, rollback, {@code OpIndexMap} growth
 * and probe-chain deletion, overlap validation, and subclass overrides.
 */
public class TestTokenStreamRewriter {

	private static CommonToken ct(int type, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setTokenIndex(index);
		return t;
	}

	private static CommonTokenStream streamOf(String... texts) {
		List<Token> toks = new ArrayList<Token>(texts.length + 1);
		for (int i = 0; i < texts.length; i++) {
			toks.add(ct(i + 1, texts[i], i));
		}
		toks.add(ct(Token.EOF, "<EOF>", texts.length));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	private static final class ExposedRewriter extends TokenStreamRewriter {
		ExposedRewriter(TokenStream tokens) {
			super(tokens);
		}

		int exposeLast(String name) {
			return getLastRewriteTokenIndex(name);
		}

		@Override
		protected void setLastRewriteTokenIndex(String programName, int i) {
			super.setLastRewriteTokenIndex(programName, i);
		}

		String callCatOpText(Object a, Object b) {
			return catOpText(a, b);
		}

		List<? extends RewriteOperation> callGetKindOfOps(List<RewriteOperation> list, int before) {
			return getKindOfOps(list, InsertBeforeOp.class, before);
		}
	}

	@Test
	public void testBasicInsertsReplacesDeletesNamedProgramsRollbackAndIntervals() {
		CommonTokenStream s = streamOf("a", "b", "c", "d");
		TokenStreamRewriter rw = new TokenStreamRewriter(s);
		assertSame(s, rw.getTokenStream());
		assertEquals("default", TokenStreamRewriter.DEFAULT_PROGRAM_NAME);
		assertEquals(100, TokenStreamRewriter.PROGRAM_INIT_SIZE);
		assertEquals(0, TokenStreamRewriter.MIN_TOKEN_INDEX);
		assertEquals(-1, rw.getLastRewriteTokenIndex());
		assertEquals("abcd", rw.getText());
		assertEquals("abcd", rw.getText("unknown-prog"));
		assertEquals("bc", rw.getText(Interval.of(1, 2)));

		// insertBefore / insertAfter / replace / delete by index and Token
		rw.insertBefore(0, "[");
		rw.insertAfter(3, "]");
		assertEquals("[abcd]", rw.getText());
		assertEquals("[bc", rw.getText(Interval.of(0, 2)).replace("a", ""));
		assertEquals("abcd", s.getText()); // original stream unchanged

		TokenStreamRewriter byObj = new TokenStreamRewriter(s);
		byObj.insertBefore(s.get(1), "(");
		byObj.insertAfter(s.get(2), ")");
		assertEquals("a(bc)d", byObj.getText());

		TokenStreamRewriter repObj = new TokenStreamRewriter(s);
		repObj.replace(s.get(1), s.get(2), "XY");
		assertEquals("aXYd", repObj.getText());
		repObj.replace(s.get(0), "A");
		assertEquals("AXYd", repObj.getText());

		TokenStreamRewriter delObj = new TokenStreamRewriter(s);
		delObj.delete(s.get(1), s.get(2));
		assertEquals("ad", delObj.getText());
		delObj.delete(s.get(0));
		assertEquals("d", delObj.getText());
		delObj.delete(3);
		assertEquals("", delObj.getText());

		// Named programs are independent; deleteProgram clears; rollback trims
		TokenStreamRewriter named = new TokenStreamRewriter(s);
		named.replace("p1", 0, 0, "X");
		named.delete("p2", 1, 2);
		named.insertAfter("p2", s.get(3), "!");
		assertEquals("Xbcd", named.getText("p1"));
		assertEquals("ad!", named.getText("p2"));
		assertEquals("abcd", named.getText());
		named.deleteProgram("p1");
		assertEquals("abcd", named.getText("p1"));
		named.deleteProgram();
		assertEquals("abcd", named.getText());

		TokenStreamRewriter rb = new TokenStreamRewriter(s);
		rb.insertBefore(0, "1");
		rb.insertBefore(1, "2");
		rb.insertBefore(2, "3");
		rb.rollback(1);
		assertEquals("1abcd", rb.getText());
		rb.rollback("nonexistent", 0);
		rb.rollback(TokenStreamRewriter.DEFAULT_PROGRAM_NAME, -5);
		assertEquals("abcd", rb.getText());

		// Out-of-bounds replace validation & interval clamping
		final TokenStreamRewriter bad = new TokenStreamRewriter(s);
		assertThrows(IllegalArgumentException.class, () -> bad.replace("p", 2, 1, "x"));
		assertThrows(IllegalArgumentException.class, () -> bad.replace("p", -2, -1, "x"));
		assertThrows(IllegalArgumentException.class, () -> bad.replace("p", 0, 99, "x"));

		bad.insertBefore(0, "<");
		assertEquals("<abcd", bad.getText(Interval.of(-5, 100)));
	}

	@Test
	public void testCoalescingOverlapsErrorsAndBaseOperationContracts() {
		CommonTokenStream s = streamOf("a", "b", "c", "d");

		// Multiple inserts at same index + insertAfter then insertBefore + insert at replace left boundary
		TokenStreamRewriter multi = new TokenStreamRewriter(s);
		multi.insertBefore(1, "1");
		multi.insertBefore(1, "2");
		multi.insertAfter(0, "A");
		assertEquals("aA21bcd", multi.getText());

		TokenStreamRewriter leftEdge = new TokenStreamRewriter(s);
		leftEdge.insertBefore(1, "PRE:");
		leftEdge.replace(1, 2, "BC");
		assertEquals("aPRE:BCd", leftEdge.getText());

		TokenStreamRewriter insBeforeDel = new TokenStreamRewriter(s);
		insBeforeDel.insertBefore(1, "KEEP");
		insBeforeDel.delete(1);
		assertEquals("aKEEPcd", insBeforeDel.getText());

		// Insert strictly after prior replace & insert inside later replace (dropped)
		TokenStreamRewriter afterRep = new TokenStreamRewriter(s);
		afterRep.insertBefore(2, "X");
		afterRep.replace(0, 1, "AB");
		assertEquals("ABXcd", afterRep.getText());

		TokenStreamRewriter insideLaterRep = new TokenStreamRewriter(s);
		insideLaterRep.insertBefore(2, "mid");
		insideLaterRep.replace(1, 3, "Z");
		assertEquals("aZ", insideLaterRep.getText());

		// Overlapping deletes combine; nested replace drops inner; disjoint deletes both apply
		TokenStreamRewriter ovDel = new TokenStreamRewriter(s);
		ovDel.delete(0, 1);
		ovDel.delete(1, 2);
		assertEquals("d", ovDel.getText());

		TokenStreamRewriter nestedRep = new TokenStreamRewriter(s);
		nestedRep.replace(1, 1, "B");
		nestedRep.replace(0, 2, "ABC");
		assertEquals("ABCd", nestedRep.getText());

		TokenStreamRewriter disjDel = new TokenStreamRewriter(s);
		disjDel.delete(0, 0);
		disjDel.delete(2, 2);
		assertEquals("bd", disjDel.getText());

		// Non-nested overlapping replace, delete+replace overlap, and insert inside prior replace throw
		final TokenStreamRewriter badOverlap = new TokenStreamRewriter(s);
		badOverlap.replace(0, 1, "X");
		badOverlap.replace(1, 2, "Y");
		assertTrue(assertThrows(IllegalArgumentException.class, new ThrowingRunnable() {
			@Override public void run() { badOverlap.getText(); }
		}).getMessage().contains("overlap"));

		final TokenStreamRewriter badDelRep = new TokenStreamRewriter(s);
		badDelRep.delete(0, 1);
		badDelRep.replace(1, 2, "R");
		assertTrue(assertThrows(IllegalArgumentException.class, new ThrowingRunnable() {
			@Override public void run() { badDelRep.getText(); }
		}).getMessage().contains("overlap"));

		final TokenStreamRewriter badInsert = new TokenStreamRewriter(s);
		badInsert.replace(1, 3, "R");
		badInsert.insertBefore(2, "bad");
		assertThrows(IllegalArgumentException.class, () -> badInsert.getText());

		// Base RewriteOperation.execute/toString, DeleteOp/ReplaceOp toString, trailing opMap scan
		TokenStreamRewriter rwOps = new TokenStreamRewriter(s);
		rwOps.delete(0, 1);
		rwOps.replace(2, 2, "Z");
		List<TokenStreamRewriter.RewriteOperation> prog = rwOps.programs.get(TokenStreamRewriter.DEFAULT_PROGRAM_NAME);
		assertTrue(prog.get(0).toString().startsWith("<DeleteOp@"));
		assertTrue(prog.get(1).toString().startsWith("<ReplaceOp@"));
		TokenStreamRewriter.RewriteOperation baseOp = new TokenStreamRewriter.RewriteOperation(s, 1, "txt");
		assertEquals(1, baseOp.execute(new StringBuilder()));
		assertTrue(baseOp.toString().contains("RewriteOperation@"));

		// Trailing opMap scan: insertBefore(0) stays in opMap (< lastIdx), insertAfter(EOF) appended
		TokenStreamRewriter rwTail = new TokenStreamRewriter(s);
		rwTail.insertBefore(0, "H");
		rwTail.insertAfter(4, "T");
		assertEquals("bcdT", rwTail.getText(Interval.of(1, 4)));
		assertEquals("b", rwTail.getText(Interval.of(1, 1)));
	}

	@Test
	public void testOpIndexMapGrowthDeletionSubclassOverridesAndDuplicateErrors() {
		List<Token> toks = new ArrayList<Token>(61);
		for (int i = 0; i < 60; i++) toks.add(ct(1, "t" + i, i));
		toks.add(ct(Token.EOF, "<EOF>", 60));
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(toks));
		stream.fill();

		// 60 tokens so OpIndexMap grows past 16/32 and exercises probe-chain backward-shift deletion
		TokenStreamRewriter rw = new TokenStreamRewriter(stream);
		for (int i = 0; i < 40; i += 2) rw.replace(i, i, "R" + i);
		rw.insertBefore(4, "B4:");
		rw.insertAfter(4, ":A4");
		rw.delete(10, 14);
		rw.delete(12, 16);
		String out = rw.getText();
		assertTrue(out.contains("B4:R4:A4"));
		assertFalse(out.contains("R10"));
		assertFalse(out.contains("R14"));
		assertTrue(out.contains("R38"));
		assertTrue(out.contains("t59"));

		// Subclass overriding reduceToSingleOperationPerIndex takes legacy Map path
		final AtomicBoolean overrideCalled = new AtomicBoolean(false);
		TokenStreamRewriter subOverride = new TokenStreamRewriter(stream) {
			@Override
			protected Map<Integer, RewriteOperation> reduceToSingleOperationPerIndex(List<RewriteOperation> rewrites) {
				overrideCalled.set(true);
				return super.reduceToSingleOperationPerIndex(rewrites);
			}
		};
		subOverride.replace(0, 0, "SUB0");
		subOverride.insertBefore(0, "PRE:");
		assertTrue(subOverride.getText().startsWith("PRE:SUB0t1"));
		assertTrue(overrideCalled.get());

		// Duplicate surviving op at same index triggers Error; null slots are skipped
		final TokenStreamRewriter dupRw = new TokenStreamRewriter(stream);
		final List<TokenStreamRewriter.RewriteOperation> dupList = new ArrayList<TokenStreamRewriter.RewriteOperation>(Arrays.asList(
			null,
			new TokenStreamRewriter.RewriteOperation(stream, 3, "a"),
			new TokenStreamRewriter.RewriteOperation(stream, 3, "b")
		));
		assertThrows(Error.class, () -> dupRw.reduceToSingleOperationPerIndex(dupList));

		// ExposedRewriter exercises !directScan path, getLastRewriteTokenIndex, catOpText, getKindOfOps, subclass getText
		CommonTokenStream small = streamOf("a", "b", "c");
		ExposedRewriter sub = new ExposedRewriter(small);
		assertEquals(-1, sub.exposeLast("missing"));
		sub.setLastRewriteTokenIndex("prog", 2);
		assertEquals(2, sub.exposeLast("prog"));

		sub.insertBefore(0, "P");
		sub.insertBefore(1, "Q");
		sub.replace(0, 0, "A");
		sub.replace(1, 2, "BC");
		sub.insertAfter(3, "END");
		assertEquals("PAQBCEND", sub.getText(Interval.of(0, 3)));

		ExposedRewriter sub2 = new ExposedRewriter(small);
		sub2.insertBefore(0, "H");
		sub2.insertAfter(3, "T");
		assertEquals("b", sub2.getText(Interval.of(1, 1)));
		assertEquals("bcT", sub2.getText(Interval.of(1, 3)));

		assertEquals("b", sub.callCatOpText(null, "b"));
		assertEquals("a", sub.callCatOpText("a", null));
		assertEquals("", sub.callCatOpText(null, null));

		List<TokenStreamRewriter.RewriteOperation> nullOps = new ArrayList<TokenStreamRewriter.RewriteOperation>();
		nullOps.add(null);
		assertTrue(sub.callGetKindOfOps(nullOps, 10).isEmpty());

		// 2-arg protected RewriteOperation ctor, 2-arg replace(int, Object), and dual insertAfter coalescing
		TokenStreamRewriter.RewriteOperation bareOp = new TokenStreamRewriter.RewriteOperation(small, 1) {};
		assertEquals(1, bareOp.index);
		TokenStreamRewriter rwExtra = new TokenStreamRewriter(small);
		rwExtra.replace(1, "B");
		rwExtra.insertAfter(0, "1");
		rwExtra.insertAfter(0, "2");
		assertEquals("a21Bc", rwExtra.getText());
		TokenStreamRewriter rwAfterBefore = new TokenStreamRewriter(small);
		rwAfterBefore.insertAfter(0, "A");
		rwAfterBefore.insertBefore(1, "B");
		rwAfterBefore.insertAfter(1, "C");
		rwAfterBefore.insertBefore(1, "D");
		assertEquals("aDABbCc", rwAfterBefore.getText());
	}
}
