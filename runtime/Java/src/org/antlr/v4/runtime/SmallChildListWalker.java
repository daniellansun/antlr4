/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.RuleNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

import java.lang.ref.SoftReference;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Package-private direct-slot iterative {@link SmallChildList} parse-tree
 * walker invoked by unsubclassed
 * {@link org.antlr.v4.runtime.tree.IterativeParseTreeWalker} instances and by
 * {@link org.antlr.v4.runtime.tree.ParseTreeWalker} when recursion spills at
 * depth {@code 64}.
 *
 * <p>Eliminates per-child {@code invokeinterface} {@link RuleNode#getChildCount()}
 * and {@link RuleNode#getChild(int)} dispatch as well as per-walk stack
 * allocations while preserving exact upstream semantics:</p>
 * <ul>
 *   <li>Verifies unmodified {@code getChild(int)}, {@code getChildCount()},
 *       and {@code getRuleContext()} per concrete {@link ParserRuleContext}
 *       subclass via a leak-free {@link ClassValue} accelerated by a
 *       detach-on-borrow Fibonacci-hashed 512-slot sparse-cleared
 *       {@code Class<?>[]} table (zero {@code Class<?>} references retained
 *       after return).</li>
 *   <li>Pools iterative traversal stacks using exclusively JDK bootstrap array
 *       types ({@code Object[]}, {@code Class<?>[]}, {@code int[]}) behind a
 *       detach-on-borrow {@link SoftReference} so iterative walks and deep
 *       spills allocate zero heap per file without pinning this runtime's
 *       {@link ClassLoader}, dropping oversized stacks ({@code > 256}) on
 *       return.</li>
 *   <li>Detects listener mutations to {@link ParserRuleContext#children} or
 *       {@link SmallChildList#sizeAndMod} mid-walk and transparently resumes
 *       via standard indexed {@code getChild(i)} traversal.</li>
 *   <li>Materializes raw {@link CommonToken} leaves in place without bumping
 *       {@code sizeAndMod}, clears {@link SmallChildList#owner} to {@code null}
 *       only after a full unmutated scan of all slots, performs zero writes on
 *       already-materialized trees (safe for concurrent readers after
 *       {@link ParserRuleContext#materializeAll()}), tests {@link ErrorNode}
 *       strictly before {@link TerminalNode}, and stops at {@code null}
 *       children identically to {@code ParseTreeWalker}.</li>
 * </ul>
 */
final class SmallChildListWalker {
	private static final int INITIAL_STACK_CAPACITY = 64;
	private static final int MAX_POOLED_STACK_CAPACITY = 256;
	private static final int CACHE_BITS = 9;
	private static final int CACHE_SIZE = 1 << CACHE_BITS;
	private static final int CACHE_SHIFT = 32 - CACHE_BITS;
	private static final int FIB_HASH = 0x9E3779B9;
	private static final int PROBE_LIMIT = 4;
	private static final int MIN_VIRTUAL_POOL_SIZE = 16;
	private static final int MAX_VIRTUAL_POOL_SIZE = 128;
	/** 32 references (128 B COOPS / 256 B non-COOPS) per virtual-thread stripe for 128-byte cache-line isolation. */
	private static final int VIRTUAL_STRIPE_STRIDE = 32;
	/** 32 leading reference slots isolating logical slot 0 from the array header's 128-byte cache line. */
	private static final int LEADING_PAD = 32;

	/**
	 * Per-thread 1-element bootstrap {@code Object[]} slot holding a
	 * {@code SoftReference<Object[]>} to a 7-element bootstrap bundle:
	 * <ol>
	 *   <li>{@code [0]} {@code Object[] nodeStack}</li>
	 *   <li>{@code [1]} {@code int[] indexStack}</li>
	 *   <li>{@code [2]} {@code Object[] sclStack}</li>
	 *   <li>{@code [3]} {@code int[] smStack}</li>
	 *   <li>{@code [4]} {@code Class<?>[] verifiedClasses} (512-slot sparse-cleared)</li>
	 *   <li>{@code [5]} {@code int[] dirtySlots} (index 0 holds count; 1..count hold dirty indices)</li>
	 *   <li>{@code [6]} {@code SoftReference<Object[]> selfRef}</li>
	 * </ol>
	 * Detached on borrow for re-entrant safety; all {@code Class<?>} and node
	 * references are cleared in {@code finally} before returning to the slot.
	 */
	private static final ThreadLocal<Object[]> WALK_POOL = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	private static final ClassValue<Boolean> STANDARD_CONTEXT = new ClassValue<Boolean>() {
		@Override
		protected Boolean computeValue(Class<?> cls) {
			try {
				return cls.getMethod("getChild", int.class).getDeclaringClass() == ParserRuleContext.class
					&& cls.getMethod("getChildCount").getDeclaringClass() == ParserRuleContext.class
					&& cls.getMethod("getRuleContext").getDeclaringClass() == RuleContext.class;
			}
			catch (NoSuchMethodException | SecurityException | LinkageError ex) {
				return Boolean.FALSE;
			}
		}
	};

	private SmallChildListWalker() {
	}

	/** Lazy holder avoiding stripe allocation on JDK 8–20 and platform-thread JVMs. */
	private static final class VirtualWalkPoolHolder {
		static final int LOGICAL_SLOTS = computeVirtualPoolSize(Runtime.getRuntime().availableProcessors());
		static final AtomicReferenceArray<SoftReference<Object[]>> SLOTS =
			new AtomicReferenceArray<SoftReference<Object[]>>(LEADING_PAD + LOGICAL_SLOTS * VIRTUAL_STRIPE_STRIDE);
	}

	static int computeVirtualPoolSize(int processors) {
		if (processors <= (MIN_VIRTUAL_POOL_SIZE >>> 1)) {
			return MIN_VIRTUAL_POOL_SIZE;
		}
		if (processors >= (MAX_VIRTUAL_POOL_SIZE >>> 1)) {
			return MAX_VIRTUAL_POOL_SIZE;
		}
		int doubled = processors << 1;
		return 1 << (32 - Integer.numberOfLeadingZeros(doubled - 1));
	}

	static void walkIterative(ParseTreeListener listener, ParserRuleContext root) {
		boolean virtual = RuntimeTreeSupport.isCurrentThreadVirtual();
		Object[] slot = virtual ? null : WALK_POOL.get();
		Object[] bundle = virtual ? borrowVirtual() : borrowBundle(slot);
		Class<?>[] cache = (Class<?>[]) bundle[4];
		int[] dirty = (int[]) bundle[5];
		dirty[0] = 0;
		try {
			runIterative(listener, root, bundle, cache, dirty);
		}
		finally {
			clearCacheAndRelease(virtual, slot, bundle, cache, dirty);
		}
	}

	@SuppressWarnings("unchecked")
	private static Object[] borrowBundle(Object[] slot) {
		SoftReference<Object[]> ref = (SoftReference<Object[]>) slot[0];
		Object[] bundle = ref != null ? ref.get() : null;
		if (bundle != null) {
			slot[0] = null;
			return bundle;
		}
		return newBundle();
	}

	private static Object[] borrowVirtual() {
		return borrowFromStripes(VirtualWalkPoolHolder.SLOTS, VIRTUAL_STRIPE_STRIDE, LEADING_PAD);
	}

	static Object[] borrowFromStripes(AtomicReferenceArray<SoftReference<Object[]>> pool,
									  int stride,
									  int leadingPad)
	{
		int logicalSlots = (pool.length() - leadingPad) / stride;
		int mask = logicalSlots - 1;
		int start = mixThreadId(Thread.currentThread().getId()) & mask;
		for (int i = 0; i < PROBE_LIMIT; i++) {
			int idx = leadingPad + ((start + i) & mask) * stride;
			SoftReference<Object[]> ref = pool.get(idx);
			if (ref == null) {
				continue;
			}
			// Capture strong reference strictly before CAS checkout so GC cannot clear it mid-claim.
			Object[] bundle = ref.get();
			if (bundle == null) {
				pool.compareAndSet(idx, ref, null);
				continue;
			}
			if (pool.compareAndSet(idx, ref, null)) {
				return bundle;
			}
		}
		return newBundle();
	}

	static void releaseToStripes(AtomicReferenceArray<SoftReference<Object[]>> pool,
								 Object[] bundle,
								 int stride,
								 int leadingPad)
	{
		@SuppressWarnings("unchecked")
		SoftReference<Object[]> selfRef = (SoftReference<Object[]>) bundle[6];
		int logicalSlots = (pool.length() - leadingPad) / stride;
		int mask = logicalSlots - 1;
		int start = mixThreadId(Thread.currentThread().getId()) & mask;
		for (int i = 0; i < PROBE_LIMIT; i++) {
			int idx = leadingPad + ((start + i) & mask) * stride;
			SoftReference<Object[]> existing = pool.get(idx);
			if (existing == null || existing.get() == null) {
				if (pool.compareAndSet(idx, existing, selfRef)) {
					return;
				}
			}
		}
	}

	private static int mixThreadId(long id) {
		long z = (id ^ (id >>> 30)) * 0xBF58476D1CE4E5B9L;
		return (int) (z ^ (z >>> 27));
	}

	private static Object[] newBundle() {
		Object[] bundle = new Object[] {
			new Object[INITIAL_STACK_CAPACITY],
			new int[INITIAL_STACK_CAPACITY],
			new Object[INITIAL_STACK_CAPACITY],
			new int[INITIAL_STACK_CAPACITY],
			new Class<?>[CACHE_SIZE],
			new int[CACHE_SIZE + 1],
			null
		};
		bundle[6] = new SoftReference<Object[]>(bundle);
		return bundle;
	}

	private static void clearCacheAndRelease(boolean virtual,
											 Object[] slot,
											 Object[] bundle,
											 Class<?>[] cache,
											 int[] dirty)
	{
		// Clear all Class<?> references strictly before publishing to either pool (JMM happens-before).
		int n = dirty[0];
		if (n > 0) {
			for (int i = 1; i <= n; i++) {
				cache[dirty[i]] = null;
			}
			dirty[0] = 0;
		}
		if (((Object[]) bundle[0]).length > MAX_POOLED_STACK_CAPACITY) {
			return;
		}
		if (virtual) {
			releaseToStripes(VirtualWalkPoolHolder.SLOTS, bundle, VIRTUAL_STRIPE_STRIDE, LEADING_PAD);
		}
		else if (slot[0] == null) {
			slot[0] = bundle[6];
		}
	}

	private static boolean isStandardFast(Class<?> cls, Class<?>[] cache, int[] dirty) {
		int idx = (cls.hashCode() * FIB_HASH) >>> CACHE_SHIFT;
		if (cache[idx] == cls) {
			return true;
		}
		return verifyStandardSlow(cls, idx, cache, dirty);
	}

	private static boolean verifyStandardSlow(Class<?> cls, int idx, Class<?>[] cache, int[] dirty) {
		if (cls == ParserRuleContext.class || STANDARD_CONTEXT.get(cls) == Boolean.TRUE) {
			if (cache[idx] == null) {
				int n = dirty[0] + 1;
				dirty[0] = n;
				dirty[n] = idx;
			}
			cache[idx] = cls;
			return true;
		}
		return false;
	}

	private static void runIterative(ParseTreeListener listener,
									 RuleNode root,
									 Object[] bundle,
									 Class<?>[] cache,
									 int[] dirty)
	{
		Object[] nodeStack = (Object[]) bundle[0];
		int[] indexStack = (int[]) bundle[1];
		Object[] sclStack = (Object[]) bundle[2];
		int[] smStack = (int[]) bundle[3];
		int top = 0;

		try {
			RuleNode current = root;
			SmallChildList curScl = enterAndResolveChildren(listener, current, cache, dirty);
			int curSm = curScl != null ? curScl.sizeAndMod : 0;
			int nextChild = 0;

			while (true) {
				Object raw = null;
				int curSize = 0;
				if (curScl != null) {
					ParserRuleContext prc = (ParserRuleContext) current;
					if (prc.children == curScl && curScl.sizeAndMod == curSm) {
						curSize = curSm & SmallChildList.SIZE_MASK;
						if (nextChild < curSize) {
							raw = nextChild == 0 ? curScl.first
								: (nextChild == 1 ? curScl.second
									: (curSize == 3 ? curScl.thirdOrTail : ((Object[]) curScl.thirdOrTail)[nextChild - 2]));
						}
						else if (curScl.owner != null) {
							curScl.owner = null;
						}
					}
					else {
						curScl = null;
						raw = nextChild < current.getChildCount() ? current.getChild(nextChild) : null;
					}
				}
				else {
					raw = nextChild < current.getChildCount() ? current.getChild(nextChild) : null;
				}

				if (raw != null) {
					int childSlot = nextChild++;
					if (visitIterativeLeaf(listener, curScl, raw, childSlot, curSize)) {
						continue;
					}
					if (top == nodeStack.length) {
						int newCap = nodeStack.length << 1;
						nodeStack = Arrays.copyOf(nodeStack, newCap);
						indexStack = Arrays.copyOf(indexStack, newCap);
						sclStack = Arrays.copyOf(sclStack, newCap);
						smStack = Arrays.copyOf(smStack, newCap);
						bundle[0] = nodeStack;
						bundle[1] = indexStack;
						bundle[2] = sclStack;
						bundle[3] = smStack;
					}
					nodeStack[top] = current;
					indexStack[top] = nextChild;
					sclStack[top] = curScl;
					smStack[top] = curSm;
					top++;
					current = (RuleNode) raw;
					curScl = enterAndResolveChildren(listener, current, cache, dirty);
					curSm = curScl != null ? curScl.sizeAndMod : 0;
					nextChild = 0;
					continue;
				}

				if (curScl != null) {
					ParserRuleContext prc = (ParserRuleContext) current;
					prc.exitRule(listener);
					listener.exitEveryRule(prc);
				}
				else {
					exitGeneric(listener, current);
				}
				if (top == 0) {
					return;
				}
				top--;
				current = (RuleNode) nodeStack[top];
				nodeStack[top] = null;
				nextChild = indexStack[top];
				curScl = (SmallChildList) sclStack[top];
				sclStack[top] = null;
				curSm = smStack[top];
			}
		}
		finally {
			for (int i = 0; i < top; i++) {
				nodeStack[i] = null;
				sclStack[i] = null;
			}
		}
	}

	private static SmallChildList enterAndResolveChildren(ParseTreeListener listener,
														  RuleNode node,
														  Class<?>[] cache,
														  int[] dirty)
	{
		if (node instanceof ParserRuleContext && isStandardFast(node.getClass(), cache, dirty)) {
			ParserRuleContext prc = (ParserRuleContext) node;
			listener.enterEveryRule(prc);
			prc.enterRule(listener);
			List<ParseTree> c = prc.children;
			return c instanceof SmallChildList ? (SmallChildList) c : null;
		}
		enterGeneric(listener, node);
		return null;
	}

	private static boolean visitIterativeLeaf(ParseTreeListener listener,
											  SmallChildList scl,
											  Object raw,
											  int slot,
											  int size)
	{
		if (raw instanceof ParserRuleContext) {
			return false;
		}
		if (raw.getClass() == TerminalNodeImpl.class) {
			listener.visitTerminal((TerminalNodeImpl) raw);
			return true;
		}
		if (scl != null) {
			if (raw.getClass() == CommonToken.class && scl.owner != null) {
				TerminalNodeImpl tn = new TerminalNodeImpl((CommonToken) raw, scl.owner);
				scl.rawSet(slot, size, tn);
				listener.visitTerminal(tn);
				return true;
			}
			if (scl.isRawToken(raw)) {
				listener.visitTerminal((TerminalNode) scl.materializeAt(slot, size, (Token) raw));
				return true;
			}
		}
		// ErrorNode MUST be tested strictly before TerminalNode (ErrorNodeImpl extends TerminalNodeImpl).
		if (raw instanceof ErrorNode) {
			listener.visitErrorNode((ErrorNode) raw);
			return true;
		}
		if (raw instanceof TerminalNode) {
			listener.visitTerminal((TerminalNode) raw);
			return true;
		}
		return false;
	}

	private static void enterGeneric(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		listener.enterEveryRule(ctx);
		ctx.enterRule(listener);
	}

	private static void exitGeneric(ParseTreeListener listener, RuleNode r) {
		ParserRuleContext ctx = (ParserRuleContext) r.getRuleContext();
		ctx.exitRule(listener);
		listener.exitEveryRule(ctx);
	}
}
