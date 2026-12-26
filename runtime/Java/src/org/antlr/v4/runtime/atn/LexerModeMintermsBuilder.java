/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Cold {@code O(E log E)} endpoint-sweep builder for {@link LexerModeMinterms}.
 *
 * <p>Traverses all ATN states reachable from a lexer mode's
 * {@link TokensStartState}, collects character intervals from every non-epsilon
 * transition (complementing {@link NotSetTransition} against
 * {@code [0, 0x10FFFF]} and excluding {@code EOF = -1}), pins {@code '\n'} and
 * {@code '\r'} as singleton minterms, deduplicates exact predicate-signature
 * bitsets, and packs deduplicated BMP 256-entry pages plus coalesced SMP
 * intervals.</p>
 */
final class LexerModeMintermsBuilder {

	private LexerModeMintermsBuilder() {
	}

	@Nullable
	static LexerModeMinterms build(@NotNull ATN atn, int mode) {
		if (atn.grammarType != ATNType.LEXER || mode < 0 || mode >= atn.modeToStartState.size()) {
			return null;
		}
		TokensStartState modeStart = atn.modeToStartState.get(mode);
		int nStates = atn.states.size();
		if (modeStart == null || nStates == 0) {
			return null;
		}

		EventCollector collector = new EventCollector();
		collectModeTransitionEvents(modeStart, nStates, collector);
		collector.addSingletonPin('\n');
		collector.addSingletonPin('\r');

		long[] events = collector.events;
		int eventCount = collector.eventCount;
		Arrays.sort(events, 0, eventCount);

		int words = (collector.predCount + 63) >>> 6;
		long[] activeBits = new long[Math.max(1, words)];
		long curHash = 0L;
		SignatureTable sigs = new SignatureTable();

		SegmentBuffer segs = new SegmentBuffer(Math.max(16, Math.min(eventCount + 2, 1024)));
		int cursor = 0;
		int i = 0;
		while (i < eventCount) {
			int coord = (int) (events[i] >>> 32);
			if (coord > cursor) {
				int cls = sigs.getOrAdd(curHash, activeBits);
				if (cls >= LexerModeMinterms.MAX_MINTERMS) {
					return null;
				}
				segs.append(cursor, coord - 1, cls);
				cursor = coord;
			}
			do {
				int p = (int) events[i];
				activeBits[p >>> 6] ^= 1L << p;
				curHash ^= mix64(p + 1);
				i++;
			}
			while (i < eventCount && (int) (events[i] >>> 32) == coord);
		}
		if (cursor <= LexerModeMinterms.MAX_CODE_POINT) {
			int cls = sigs.getOrAdd(curHash, activeBits);
			if (cls >= LexerModeMinterms.MAX_MINTERMS) {
				return null;
			}
			segs.append(cursor, LexerModeMinterms.MAX_CODE_POINT, cls);
		}

		return buildTables(sigs.size, segs.lo, segs.hi, segs.cls, segs.count);
	}

	private static final class SegmentBuffer {
		int[] lo;
		int[] hi;
		int[] cls;
		int count;

		SegmentBuffer(int cap) {
			this.lo = new int[cap];
			this.hi = new int[cap];
			this.cls = new int[cap];
		}

		void append(int segLo, int segHi, int segCls) {
			if (count > 0 && cls[count - 1] == segCls) {
				hi[count - 1] = segHi;
				return;
			}
			if (count == lo.length) {
				int nextCap = lo.length << 1;
				lo = Arrays.copyOf(lo, nextCap);
				hi = Arrays.copyOf(hi, nextCap);
				cls = Arrays.copyOf(cls, nextCap);
			}
			lo[count] = segLo;
			hi[count] = segHi;
			cls[count] = segCls;
			count++;
		}
	}

	private static void collectModeTransitionEvents(@NotNull TokensStartState modeStart,
													int nStates,
													@NotNull EventCollector collector)
	{
		boolean[] visited = new boolean[nStates];
		ATNState[] stack = new ATNState[Math.min(Math.max(64, nStates), 256)];
		int sp = 0;
		if (modeStart.stateNumber >= 0 && modeStart.stateNumber < nStates) {
			visited[modeStart.stateNumber] = true;
			stack[sp++] = modeStart;
		}
		while (sp > 0) {
			ATNState s = stack[--sp];
			int optCount = s.getNumberOfOptimizedTransitions();
			for (int i = 0; i < optCount; i++) {
				sp = visitTransition(s.getOptimizedTransition(i), visited, stack, sp, nStates, collector);
				if (sp > stack.length - 2) {
					stack = Arrays.copyOf(stack, stack.length << 1);
				}
			}
			if (s == modeStart && s.isOptimized()) {
				int rawCount = s.getNumberOfTransitions();
				for (int i = 0; i < rawCount; i++) {
					sp = visitTransition(s.transition(i), visited, stack, sp, nStates, collector);
					if (sp > stack.length - 2) {
						stack = Arrays.copyOf(stack, stack.length << 1);
					}
				}
			}
		}
	}

	private static int visitTransition(@Nullable Transition tr,
									   @NotNull boolean[] visited,
									   @NotNull ATNState[] stack,
									   int sp,
									   int nStates,
									   @NotNull EventCollector collector)
	{
		if (tr == null) {
			return sp;
		}
		ATNState target = tr.target;
		if (target != null && target.stateNumber >= 0 && target.stateNumber < nStates && !visited[target.stateNumber]) {
			visited[target.stateNumber] = true;
			stack[sp++] = target;
		}
		if (tr.serializationType == Transition.RULE) {
			ATNState follow = ((RuleTransition) tr).followState;
			if (follow != null && follow.stateNumber >= 0 && follow.stateNumber < nStates && !visited[follow.stateNumber]) {
				visited[follow.stateNumber] = true;
				stack[sp++] = follow;
			}
			return sp;
		}
		if (!tr.isEpsilon()) {
			collector.addTransition(tr);
		}
		return sp;
	}

	@NotNull
	private static LexerModeMinterms buildTables(int mintermCount,
												 @NotNull int[] segLo,
												 @NotNull int[] segHi,
												 @NotNull int[] segCls,
												 int segCount)
	{
		char[] pageBase = new char[LexerModeMinterms.BMP_PAGES];
		int[][] uniquePages = new int[16][];
		long[] pageHashes = new long[16];
		int uniqueCount = 0;
		int[] pageBuf = new int[LexerModeMinterms.PAGE_SIZE];

		int segIdx = 0;
		for (int p = 0; p < LexerModeMinterms.BMP_PAGES; p++) {
			int pStart = p << 8;
			int pEnd = pStart + 255;
			while (segIdx < segCount && segHi[segIdx] < pStart) {
				segIdx++;
			}
			int pos = pStart;
			int cur = segIdx;
			while (pos <= pEnd && cur < segCount) {
				int stop = Math.min(pEnd, segHi[cur]);
				Arrays.fill(pageBuf, pos - pStart, stop - pStart + 1, segCls[cur]);
				pos = stop + 1;
				if (segHi[cur] <= pEnd) {
					cur++;
				}
			}
			segIdx = cur;

			long h = hashPage(pageBuf);
			int found = -1;
			for (int u = 0; u < uniqueCount; u++) {
				if (pageHashes[u] == h && Arrays.equals(uniquePages[u], pageBuf)) {
					found = u;
					break;
				}
			}
			if (found < 0) {
				found = uniqueCount++;
				if (found == uniquePages.length) {
					uniquePages = Arrays.copyOf(uniquePages, uniquePages.length << 1);
					pageHashes = Arrays.copyOf(pageHashes, pageHashes.length << 1);
				}
				uniquePages[found] = pageBuf.clone();
				pageHashes[found] = h;
			}
			pageBase[p] = (char) (found << 8);
		}

		byte[] pagesByte = null;
		short[] pagesShort = null;
		if (mintermCount <= 256) {
			pagesByte = new byte[uniqueCount * LexerModeMinterms.PAGE_SIZE];
			for (int u = 0; u < uniqueCount; u++) {
				int[] src = uniquePages[u];
				int dstBase = u << 8;
				for (int j = 0; j < LexerModeMinterms.PAGE_SIZE; j++) {
					pagesByte[dstBase + j] = (byte) src[j];
				}
			}
		}
		else {
			pagesShort = new short[uniqueCount * LexerModeMinterms.PAGE_SIZE];
			for (int u = 0; u < uniqueCount; u++) {
				int[] src = uniquePages[u];
				int dstBase = u << 8;
				for (int j = 0; j < LexerModeMinterms.PAGE_SIZE; j++) {
					pagesShort[dstBase + j] = (short) src[j];
				}
			}
		}

		int firstSmp = segIdx;
		while (firstSmp > 0 && segHi[firstSmp - 1] >= LexerModeMinterms.BMP_LIMIT) {
			firstSmp--;
		}
		while (firstSmp < segCount && segHi[firstSmp] < LexerModeMinterms.BMP_LIMIT) {
			firstSmp++;
		}
		int smpCount = segCount - firstSmp;
		int[] smpIntervals = new int[smpCount * 3];
		for (int k = 0; k < smpCount; k++) {
			int si = firstSmp + k;
			int base = k * 3;
			smpIntervals[base] = Math.max(LexerModeMinterms.BMP_LIMIT, segLo[si]);
			smpIntervals[base + 1] = segHi[si];
			smpIntervals[base + 2] = segCls[si];
		}
		int smpSingle = smpCount == 1 ? smpIntervals[2] : -1;
		return new LexerModeMinterms(mintermCount, uniqueCount, pageBase, pagesByte, pagesShort, smpSingle, smpIntervals);
	}

	private static long hashPage(@NotNull int[] page) {
		long h = 0x9E3779B97F4A7C15L;
		for (int i = 0; i < LexerModeMinterms.PAGE_SIZE; i++) {
			h = (h * 31L) ^ page[i];
		}
		return mix64(h);
	}

	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	private static final class EventCollector {
		long[] events = new long[128];
		int eventCount;
		int predCount;
		private final boolean[] asciiAtomSeen = new boolean[128];

		void addSingletonPin(int cp) {
			emitInterval(predCount++, cp, cp);
		}

		void addTransition(@NotNull Transition tr) {
			switch (tr.serializationType) {
			case Transition.ATOM: {
				int c = ((AtomTransition) tr).label;
				if (c < 0 || c > LexerModeMinterms.MAX_CODE_POINT) {
					return;
				}
				if (c < 128) {
					if (asciiAtomSeen[c]) {
						return;
					}
					asciiAtomSeen[c] = true;
				}
				emitInterval(predCount++, c, c);
				return;
			}
			case Transition.RANGE: {
				RangeTransition rt = (RangeTransition) tr;
				int lo = Math.max(0, rt.from);
				int hi = Math.min(LexerModeMinterms.MAX_CODE_POINT, rt.to);
				if (lo <= hi && !(lo == 0 && hi == LexerModeMinterms.MAX_CODE_POINT)) {
					emitInterval(predCount++, lo, hi);
				}
				return;
			}
			case Transition.SET: {
				IntervalSet set = ((SetTransition) tr).set;
				if (set == null) {
					return;
				}
				List<Interval> ivs = set.getIntervals();
				int p = predCount;
				boolean emitted = false;
				for (int i = 0, n = ivs.size(); i < n; i++) {
					Interval iv = ivs.get(i);
					int lo = Math.max(0, iv.a);
					int hi = Math.min(LexerModeMinterms.MAX_CODE_POINT, iv.b);
					if (lo <= hi && !(n == 1 && lo == 0 && hi == LexerModeMinterms.MAX_CODE_POINT)) {
						emitInterval(p, lo, hi);
						emitted = true;
					}
				}
				if (emitted) {
					predCount++;
				}
				return;
			}
			case Transition.NOT_SET: {
				IntervalSet set = ((NotSetTransition) tr).set;
				if (set == null) {
					return;
				}
				List<Interval> ivs = set.getIntervals();
				int p = predCount;
				int cursor = 0;
				boolean emitted = false;
				for (int i = 0, n = ivs.size(); i < n; i++) {
					Interval iv = ivs.get(i);
					int lo = Math.max(0, iv.a);
					int hi = Math.min(LexerModeMinterms.MAX_CODE_POINT, iv.b);
					if (lo > hi) {
						continue;
					}
					if (cursor < lo) {
						emitInterval(p, cursor, lo - 1);
						emitted = true;
					}
					cursor = hi + 1;
				}
				if (cursor > 0 && cursor <= LexerModeMinterms.MAX_CODE_POINT) {
					emitInterval(p, cursor, LexerModeMinterms.MAX_CODE_POINT);
					emitted = true;
				}
				if (emitted) {
					predCount++;
				}
				return;
			}
			default:
				return;
			}
		}

		private void emitInterval(int predId, int lo, int hi) {
			if (eventCount + 2 > events.length) {
				events = Arrays.copyOf(events, events.length << 1);
			}
			events[eventCount++] = (((long) lo) << 32) | (predId & 0xFFFFFFFFL);
			if (hi < LexerModeMinterms.MAX_CODE_POINT) {
				events[eventCount++] = (((long) (hi + 1)) << 32) | (predId & 0xFFFFFFFFL);
			}
		}
	}

	private static final class SignatureTable {
		private long[] hashes = new long[32];
		private long[][] bits = new long[32][];
		private int[] ids = new int[32];
		int size;

		int getOrAdd(long hash, @NotNull long[] active) {
			if ((size << 1) >= hashes.length) {
				rehash();
			}
			int mask = hashes.length - 1;
			int slot = (int) hash & mask;
			while (true) {
				long[] cur = bits[slot];
				if (cur == null) {
					int id = size++;
					hashes[slot] = hash;
					bits[slot] = active.clone();
					ids[slot] = id;
					return id;
				}
				if (hashes[slot] == hash && Arrays.equals(cur, active)) {
					return ids[slot];
				}
				slot = (slot + 1) & mask;
			}
		}

		private void rehash() {
			int newCap = hashes.length << 1;
			int newMask = newCap - 1;
			long[] nh = new long[newCap];
			long[][] nb = new long[newCap][];
			int[] ni = new int[newCap];
			for (int i = 0; i < hashes.length; i++) {
				long[] b = bits[i];
				if (b != null) {
					int slot = (int) hashes[i] & newMask;
					while (nb[slot] != null) {
						slot = (slot + 1) & newMask;
					}
					nh[slot] = hashes[i];
					nb[slot] = b;
					ni[slot] = ids[i];
				}
			}
			hashes = nh;
			bits = nb;
			ids = ni;
		}
	}
}
