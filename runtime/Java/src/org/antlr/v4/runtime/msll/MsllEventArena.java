/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.InterpreterRuleContext;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.util.Arrays;
import java.util.List;

/**
 * Package-private append-only primitive event, call-stack, and precedence-stack
 * arena backing {@link MSLLParserInterpreter}.
 *
 * <p>Because each stack descriptor references arena indices rather than mutable
 * tree or stack objects, forking copies only integer heads in O(1) without
 * copying open parse-tree prefixes. Parse trees are materialized lazily from
 * the recorded event chain solely for surviving root completions.</p>
 */
final class MsllEventArena {
	static final int EVT_ENTER_RULE = 1;
	static final int EVT_PUSH_REC_RULE = 2;
	static final int EVT_CONSUME_TOKEN = 3;
	static final int EVT_EXIT_RULE = 4;
	static final int EVT_UNROLL_REC = 5;

	private static final int EVENT_STRIDE = 3;
	private static final int CALL_STRIDE = 5;
	private static final int PREC_STRIDE = 3;
	private static final int INITIAL_EVENTS = 256;
	private static final int INITIAL_CALLS = 64;
	private static final int INITIAL_PRECS = 32;
	private static final int MAX_RETAINED_EVENTS = 4096;
	private static final int MAX_RETAINED_CALLS = 1024;
	private static final int MAX_RETAINED_PRECS = 512;
	private static final int MAX_ARENA_INTS = 1 << 30;

	private int[] treeEventArena;
	private int treeEventCount;
	private int[] callArena;
	private int callCount;
	private int[] precArena;
	private int precCount;

	MsllEventArena() {
	}

	void reset() {
		if (treeEventArena == null || treeEventArena.length > MAX_RETAINED_EVENTS * EVENT_STRIDE) {
			treeEventArena = new int[INITIAL_EVENTS * EVENT_STRIDE];
		}
		treeEventCount = 0;
		if (callArena == null || callArena.length > MAX_RETAINED_CALLS * CALL_STRIDE) {
			callArena = new int[INITIAL_CALLS * CALL_STRIDE];
		}
		callCount = 0;
		if (precArena == null || precArena.length > MAX_RETAINED_PRECS * PREC_STRIDE) {
			precArena = new int[INITIAL_PRECS * PREC_STRIDE];
		}
		precCount = 0;
	}

	static int[] growArena(int[] arr, int count, int stride) {
		final int len = arr.length;
		final int maxAligned = (MAX_ARENA_INTS / stride) * stride;
		final long off = (long) count * stride;
		if (off + stride > maxAligned) {
			throw new OutOfMemoryError("MSLL arena capacity exceeded");
		}
		long nextEntries = (long) count + Math.max(1L, (long) (count >>> 1));
		long nextInts = nextEntries * stride;
		int newLen = (int) Math.min(Math.max(nextInts, off + stride), (long) maxAligned);
		if (newLen <= len) {
			throw new OutOfMemoryError("MSLL arena capacity exceeded");
		}
		return Arrays.copyOf(arr, newLen);
	}

	int getTreeEventCount() {
		return treeEventCount;
	}

	int appendTreeEvent(int prevEvent, int kind, int payload, int w2) {
		if ((payload & ~0x0FFFFFFF) != 0) {
			throw new IllegalArgumentException("MSLL event payload exceeds 28-bit limit: " + payload);
		}
		int idx = treeEventCount;
		int off = idx * EVENT_STRIDE;
		if (off < 0 || off + EVENT_STRIDE > treeEventArena.length) {
			treeEventArena = growArena(treeEventArena, idx, EVENT_STRIDE);
		}
		treeEventArena[off] = prevEvent;
		treeEventArena[off + 1] = (kind << 28) | (payload & 0x0FFFFFFF);
		treeEventArena[off + 2] = w2;
		treeEventCount = idx + 1;
		return idx;
	}

	int pushCallFrame(int parentCall, int returnState, int ruleIndex, boolean isPrecRule, int invokingState) {
		int idx = callCount;
		int off = idx * CALL_STRIDE;
		if (off < 0 || off + CALL_STRIDE > callArena.length) {
			callArena = growArena(callArena, idx, CALL_STRIDE);
		}
		int meta = (ruleIndex & 0x7FFFFFFF) | (isPrecRule ? 0x80000000 : 0);
		int parentHash = parentCall >= 0 ? callArena[parentCall * CALL_STRIDE + 4] : 0;
		int spineHash = ((parentHash * 31 + returnState) * 31 + meta) * 31 + invokingState;
		callArena[off] = parentCall;
		callArena[off + 1] = returnState;
		callArena[off + 2] = meta;
		callArena[off + 3] = invokingState;
		callArena[off + 4] = spineHash;
		callCount = idx + 1;
		return idx;
	}

	int pushPrecFrame(int parentPrec, int prec) {
		int idx = precCount;
		int off = idx * PREC_STRIDE;
		if (off < 0 || off + PREC_STRIDE > precArena.length) {
			precArena = growArena(precArena, idx, PREC_STRIDE);
		}
		int parentHash = parentPrec >= 0 ? precArena[parentPrec * PREC_STRIDE + 2] : 0;
		precArena[off] = parentPrec;
		precArena[off + 1] = prec;
		precArena[off + 2] = parentHash * 31 + prec;
		precCount = idx + 1;
		return idx;
	}

	int currentPrecedence(int precHead) {
		return precHead >= 0 ? precArena[precHead * PREC_STRIDE + 1] : 0;
	}

	int precParent(int precHead) {
		return precArena[precHead * PREC_STRIDE];
	}

	int callParent(int callHead) {
		return callArena[callHead * CALL_STRIDE];
	}

	int callReturnState(int callHead) {
		return callArena[callHead * CALL_STRIDE + 1];
	}

	int callRuleIndex(int callHead) {
		return callArena[callHead * CALL_STRIDE + 2] & 0x7FFFFFFF;
	}

	boolean callIsPrecedence(int callHead) {
		return (callArena[callHead * CALL_STRIDE + 2] & 0x80000000) != 0;
	}

	int callInvokingState(int callHead) {
		return callArena[callHead * CALL_STRIDE + 3];
	}

	int callSpineHash(int callHead) {
		return callHead >= 0 ? callArena[callHead * CALL_STRIDE + 4] : 0;
	}

	int precSpineHash(int precHead) {
		return precHead >= 0 ? precArena[precHead * PREC_STRIDE + 2] : 0;
	}

	/**
	 * Returns {@code true} iff the two call-stack arena heads represent
	 * structurally identical call spines.
	 */
	boolean callSpinesEqual(int headA, int headB) {
		if (headA == headB) {
			return true;
		}
		if (headA < 0 || headB < 0) {
			return false;
		}
		if (callArena[headA * CALL_STRIDE + 4] != callArena[headB * CALL_STRIDE + 4]) {
			return false;
		}
		int a = headA;
		int b = headB;
		while (a != b) {
			if (a < 0 || b < 0) {
				return false;
			}
			int offA = a * CALL_STRIDE;
			int offB = b * CALL_STRIDE;
			if (callArena[offA + 1] != callArena[offB + 1]
				|| callArena[offA + 2] != callArena[offB + 2]
				|| callArena[offA + 3] != callArena[offB + 3]) {
				return false;
			}
			a = callArena[offA];
			b = callArena[offB];
		}
		return true;
	}

	/**
	 * Returns {@code true} iff the two precedence-stack arena heads represent
	 * structurally identical precedence spines.
	 */
	boolean precSpinesEqual(int headA, int headB) {
		if (headA == headB) {
			return true;
		}
		if (headA < 0 || headB < 0) {
			return false;
		}
		if (precArena[headA * PREC_STRIDE + 2] != precArena[headB * PREC_STRIDE + 2]) {
			return false;
		}
		int a = headA;
		int b = headB;
		while (a != b) {
			if (a < 0 || b < 0) {
				return false;
			}
			int offA = a * PREC_STRIDE;
			int offB = b * PREC_STRIDE;
			if (precArena[offA + 1] != precArena[offB + 1]) {
				return false;
			}
			a = precArena[offA];
			b = precArena[offB];
		}
		return true;
	}

	@NotNull
	ParserRuleContext materializeTree(int eventHead, @NotNull List<Token> seenTokens) {
		int len = 0;
		for (int cur = eventHead; cur >= 0; cur = treeEventArena[cur * EVENT_STRIDE]) {
			len++;
		}
		int[] chain = new int[len];
		int pos = len;
		for (int cur = eventHead; cur >= 0; cur = treeEventArena[cur * EVENT_STRIDE]) {
			chain[--pos] = cur;
		}

		ParserRuleContext root = null;
		ParserRuleContext cur = null;
		Token lastConsumed = null;
		int nextTokIdx = 0;

		for (int i = 0; i < len; i++) {
			int off = chain[i] * EVENT_STRIDE;
			int kindAndPayload = treeEventArena[off + 1];
			int kind = kindAndPayload >>> 28;
			int payload = kindAndPayload & 0x0FFFFFFF;
			int w2 = treeEventArena[off + 2];

			switch (kind) {
			case EVT_ENTER_RULE: {
				InterpreterRuleContext ctx = new InterpreterRuleContext(cur, w2, payload);
				if (nextTokIdx < seenTokens.size()) {
					ctx.start = seenTokens.get(nextTokIdx);
				}
				if (cur != null) {
					cur.addChild(ctx);
				}
				else {
					root = ctx;
				}
				cur = ctx;
				break;
			}

			case EVT_PUSH_REC_RULE: {
				if (cur != null) {
					ParserRuleContext parent = (ParserRuleContext) cur.parent;
					InterpreterRuleContext rec = new InterpreterRuleContext(parent, w2, payload);
					rec.start = cur.start;
					cur.stop = lastConsumed != null ? lastConsumed : cur.start;
					if (parent != null) {
						parent.removeLastChild();
						parent.addChild(rec);
					}
					else {
						root = rec;
					}
					cur.parent = rec;
					rec.addChild(cur);
					cur = rec;
				}
				else {
					cur = new InterpreterRuleContext(null, w2, payload);
				}
				break;
			}

			case EVT_CONSUME_TOKEN: {
				Token tok = seenTokens.get(payload);
				lastConsumed = tok;
				nextTokIdx = payload + 1;
				if (cur != null) {
					TerminalNodeImpl tn = new TerminalNodeImpl(tok);
					tn.setParent(cur);
					cur.addChild(tn);
				}
				break;
			}

			case EVT_EXIT_RULE:
			case EVT_UNROLL_REC:
				if (cur != null) {
					cur.stop = lastConsumed != null ? lastConsumed : cur.start;
					ParserRuleContext parent = (ParserRuleContext) cur.parent;
					if (parent == null) {
						root = cur;
					}
					cur = parent;
				}
				break;

			default:
				break;
			}
		}

		if (root == null) {
			throw new IllegalStateException("Empty MSLL event chain");
		}
		return root;
	}
}
