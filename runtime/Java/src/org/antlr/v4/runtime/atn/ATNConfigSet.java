/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Represents a set of ATN configurations (see {@link ATNConfig}). As
 * configurations are added to the set, they are merged with other
 * {@link ATNConfig} instances already in the set when possible using the
 * graph-structured stack.
 *
 * <p>An instance of this class represents the complete set of positions (with
 * context) in an ATN which would be associated with a single DFA state. Its
 * internal representation is more complex than traditional state used for NFA
 * to DFA conversion due to performance requirements (both improving speed and
 * reducing memory overhead) as well as supporting features such as semantic
 * predicates and non-greedy operators in a form to support ANTLR's prediction
 * algorithm.</p>
 *
 * <p>PERF: Backed directly by a flat {@code ATNConfig[]} array + {@code int size}
 * (no {@link ArrayList} wrapper allocation per DFA state or transient scratch
 * set), a lazily allocated {@code unmerged} overflow list (allocated only on
 * semantic-context key collisions), and a private primitive {@code long}-keyed
 * keyless {@code ATNConfig[]} merge table ({@code ConfigMergeTable}, 4 B/slot) for writable sets so hot
 * add/merge paths avoid {@link Long} boxing and {@link ArrayList} dispatch.</p>
 *
 * @author Sam Harwell
 */
public class ATNConfigSet implements Set<ATNConfig> {

	private static final int DEFAULT_ELEMENT_CAPACITY = 10;
	private static final ATNConfig[] EMPTY_ELEMENTS = new ATNConfig[0];

	/**
	 * Minimum expected-element hint passed to the primitive {@code long}-keyed
	 * merge map when a positive capacity is requested. Matches the previous
	 * {@code HashMap} default capacity floor so small hints still expand
	 * reasonably during closure fan-out.
	 */
	private static final int MIN_MERGED_CONFIG_CAPACITY = 16;

	/**
	 * Capacity floor shared by hot-path scratch sets (lexer reach, parser
	 * reach/intermediate, epsilon-closure BFS buffers).
	 */
	static final int SCRATCH_CAPACITY_FLOOR = 16;

	/**
	 * When the number of configs is less than table-length / this factor,
	 * {@link #clear()} removes known merge keys one-by-one (O(n)) instead of
	 * bulk-filling the open-addressed table (O(capacity)). Retained scratch
	 * sets often keep a large table after a wide fan-out edge while later
	 * edges hold only a handful of configs.
	 */
	static final int SPARSE_CLEAR_CAPACITY_FACTOR = 4;

	/**
	 * Converts a source config count into a scratch-buffer capacity hint used
	 * when allocating or sizing retained {@link ATNConfigSet} instances on
	 * prediction / lexing hot paths. Doubles the source size (with overflow
	 * guard) and floors at {@link #SCRATCH_CAPACITY_FLOOR}.
	 *
	 * @param sourceSize number of configs in the source set, or {@code 0}
	 * @return positive expected-element capacity for a writable config set
	 */
	static int scratchCapacity(int sourceSize) {
		if (sourceSize <= 0) {
			return SCRATCH_CAPACITY_FLOOR;
		}
		if (sourceSize < (Integer.MAX_VALUE >> 1)) {
			return Math.max(SCRATCH_CAPACITY_FLOOR, sourceSize << 1);
		}
		return Integer.MAX_VALUE;
	}

	/** Shared empty read-only configuration set for O(1) static {@link org.antlr.v4.runtime.NoViableAltException} construction. */
	static final ATNConfigSet EMPTY_READONLY = new ATNConfigSet(new ATNConfigSet(0), true);

	/**
	 * Keyless {@code ATNConfig[]} merge index keyed by {@code (state, alt)}
	 * (or subclass {@link #getKey}). {@code null} for read-only DFA sets.
	 */
	private final ConfigMergeTable mergedConfigs;

	/**
	 * Lazily allocated overflow list holding configs that collide in
	 * {@link #mergedConfigs} (same state and alternative, different semantic
	 * contexts). Remains {@code null} for read-only sets and for all writable
	 * sets without semantic-context collisions.
	 */
	@Nullable
	private ArrayList<ATNConfig> unmerged;

	/** Flat backing array for all configs in this set. */
	private ATNConfig[] elements;

	/** Number of valid configs in {@link #elements}. */
	private int size;

	private int uniqueAlt;
	private ConflictInfo conflictInfo;
	// Used in parser and lexer. In lexer, it indicates we hit a pred
	// while computing a closure operation.  Don't make a DFA state from this.
	private boolean hasSemanticContext;
	private boolean dipsIntoOuterContext;
	/**
	 * When {@code true}, this config set represents configurations where the entire
	 * outer context has been consumed by the ATN interpreter. This prevents the
	 * {@link ParserATNSimulator#closure} from pursuing the global FOLLOW when a
	 * rule stop state is reached with an empty prediction context.
	 * <p>
	 * Note: {@code outermostConfigSet} and {@link #dipsIntoOuterContext} should never
	 * be true at the same time.
	 */
	private boolean outermostConfigSet;

	/**
	 * Cached {@link #hashCode()} for both writable scratch sets and readonly
	 * DFA sets. {@code 0} means uncomputed (zero is reserved; a raw hash of
	 * zero is stored as {@code 1}). Invalidated on every mutating operation
	 * that participates in {@link #hashCode()}.
	 */
	private int cachedHashCode;

	/**
	 * Tracks whether any context join mutated an existing config since construction
	 * or the last {@link #clear()}, allowing {@link ReachComputation}'s
	 * {@code optimize_unique_closure} fast path to skip redundant
	 * {@link #optimizeConfigs} passes when every context is already canonical.
	 */
	private boolean contextJoined;

	public ATNConfigSet() {
		this(0);
	}

	/**
	 * Constructs an empty, writable config set with the given capacity hint for
	 * the primary configuration storage. Larger hints reduce rehashing when the
	 * approximate number of configurations is known in advance (for example
	 * when seeding a set from another configuration set during closure or
	 * reach operations).
	 *
	 * @param expectedSize expected number of configurations, or {@code <= 0}
	 * for the default map/array capacities
	 */
	public ATNConfigSet(int expectedSize) {
		if (expectedSize > 0) {
			this.mergedConfigs = new ConfigMergeTable(mergedMapExpectedElements(expectedSize));
			this.elements = new ATNConfig[expectedSize];
		}
		else {
			this.mergedConfigs = new ConfigMergeTable();
			this.elements = new ATNConfig[DEFAULT_ELEMENT_CAPACITY];
		}

		this.uniqueAlt = ATN.INVALID_ALT_NUMBER;
	}

	private static int mergedMapExpectedElements(int expectedSize) {
		return expectedSize < MIN_MERGED_CONFIG_CAPACITY ? MIN_MERGED_CONFIG_CAPACITY : expectedSize;
	}

	@SuppressWarnings("unchecked")
	protected ATNConfigSet(ATNConfigSet set, boolean readonly) {
		final int n = set.size;
		if (readonly) {
			this.mergedConfigs = null;
			this.elements = n == 0 ? EMPTY_ELEMENTS : Arrays.copyOf(set.elements, n);
			this.size = n;
		} else if (!set.isReadOnly()) {
			// Deep copy package-private merge index without exposing internal table types.
			this.mergedConfigs = set.mergedConfigs.copy();
			this.unmerged = set.unmerged != null ? (ArrayList<ATNConfig>) set.unmerged.clone() : null;
			this.elements = set.elements.clone();
			this.size = n;
		} else {
			// Writable clone of a read-only set: clone(false) populates elements
			// and mergedConfigs via add().
			this.mergedConfigs = new ConfigMergeTable(mergedMapExpectedElements(n));
			this.elements = new ATNConfig[n > 0 ? n : DEFAULT_ELEMENT_CAPACITY];
		}

		this.dipsIntoOuterContext = set.dipsIntoOuterContext;
		this.hasSemanticContext = set.hasSemanticContext;
		this.outermostConfigSet = set.outermostConfigSet;

		if (readonly || !set.isReadOnly()) {
			this.uniqueAlt = set.uniqueAlt;
			this.conflictInfo = set.conflictInfo;
		}

		if (readonly) {
			// Preserve an already-computed hash lazily: when enable_global_context_dfa
			// is false, transient full-context states are never hashed into dfa.states.
			this.cachedHashCode = set.cachedHashCode;
		}
	}

	/**
	 * Get the set of all alternatives represented by configurations in this
	 * set.
	 */
	@NotNull
	public BitSet getRepresentedAlternatives() {
		if (conflictInfo != null) {
			return (BitSet) conflictInfo.getConflictedAlts().clone();
		}

		BitSet alts = new BitSet();
		final ATNConfig[] arr = this.elements;
		for (int i = 0, n = this.size; i < n; i++) {
			alts.set(arr[i].getAlt());
		}

		return alts;
	}

	public final boolean isReadOnly() {
		return mergedConfigs == null;
	}

	/**
	 * Package-private check for {@link ConflictDetector}: whether this writable
	 * set holds any key-colliding configs in {@link #unmerged}.
	 */
	final boolean hasUnmerged() {
		return unmerged != null && !unmerged.isEmpty();
	}

	/**
	 * Package-private direct backing-array accessor for hot loops in
	 * {@link ConflictDetector} and {@link ReachComputation}. Callers must read
	 * strictly within {@code [0, size())}.
	 */
	final ATNConfig[] elementsArray() {
		return elements;
	}

	/**
	 * Package-private capacity bound check for thread-local scratch pooling.
	 */
	final boolean isOversized(int maxCapacity) {
		return elements.length > maxCapacity
			|| (mergedConfigs != null && mergedConfigs.capacity() > maxCapacity);
	}

	/**
	 * Package-private flag indicating whether any context join occurred since
	 * construction or the last {@link #clear()}.
	 */
	final boolean hasJoinedContext() {
		return contextJoined;
	}

	public boolean isOutermostConfigSet() {
		return outermostConfigSet;
	}

	public void setOutermostConfigSet(boolean outermostConfigSet) {
		if (this.outermostConfigSet && !outermostConfigSet) {
			throw new IllegalStateException();
		}

		assert !outermostConfigSet || !dipsIntoOuterContext;
		this.outermostConfigSet = outermostConfigSet;
		invalidateHash();
	}

	public Set<ATNState> getStates() {
		Set<ATNState> states = new HashSet<>();
		final ATNConfig[] arr = this.elements;
		for (int i = 0, n = this.size; i < n; i++) {
			states.add(arr[i].getState());
		}

		return states;
	}

	public void optimizeConfigs(ATNSimulator interpreter) {
		final int n = this.size;
		if (n == 0) {
			return;
		}

		final ATN atn = interpreter.atn;
		final ATNConfig[] arr = this.elements;
		final ParserATNSimulator parserSim = interpreter instanceof ParserATNSimulator
			? (ParserATNSimulator) interpreter : null;
		// 2-slot register cache eliminates redundant interner probes when
		// adjacent configs share the same PredictionContext.
		PredictionContext lastRaw1 = null;
		PredictionContext lastCached1 = null;
		PredictionContext lastRaw2 = null;
		PredictionContext lastCached2 = null;
		ContextIdentityMap sharedVisited = null;
		try {
			for (int i = 0; i < n; i++) {
				ATNConfig config = arr[i];
				PredictionContext ctx = config.getContext();
				if (!ctx.isEmpty()) {
					PredictionContext cached;
					if (ctx == lastRaw1) {
						cached = lastCached1;
					}
					else if (ctx == lastRaw2) {
						cached = lastCached2;
					}
					else {
						if (sharedVisited == null && n > 2 && !(ctx instanceof SingletonPredictionContext)) {
							sharedVisited = parserSim != null
								? parserSim.borrowOptimizeVisited()
								: new ContextIdentityMap(16);
						}
						cached = atn.getCachedContext(ctx, sharedVisited);
						lastRaw2 = lastRaw1;
						lastCached2 = lastCached1;
						lastRaw1 = ctx;
						lastCached1 = cached;
					}
					if (cached != ctx) {
						config.setCanonicalContext(cached);
					}
				}
			}
		}
		finally {
			if (sharedVisited != null && parserSim != null) {
				parserSim.returnOptimizeVisited(sharedVisited);
			}
		}
	}

	public ATNConfigSet clone(boolean readonly) {
		ATNConfigSet copy = new ATNConfigSet(this, readonly);
		if (!readonly && this.isReadOnly()) {
			final ATNConfig[] arr = this.elements;
			for (int i = 0, n = this.size; i < n; i++) {
				copy.add(arr[i], null);
			}
		}

		return copy;
	}

	@Override
	public int size() {
		return size;
	}

	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	@Override
	public boolean contains(Object o) {
		if (!(o instanceof ATNConfig)) {
			return false;
		}

		// Read-only DFA sets drop the merge index; fall back to linear scan.
		if (mergedConfigs == null) {
			final ATNConfig[] arr = this.elements;
			for (int i = 0, n = this.size; i < n; i++) {
				if (arr[i].contains((ATNConfig) o)) {
					return true;
				}
			}
			return false;
		}

		ATNConfig config = (ATNConfig) o;
		final boolean isBase = getClass() == ATNConfigSet.class;
		final ATNState st = config.getState();
		final int mapIndex = isBase
			? mergedConfigs.indexOfDirect(st, st.stateNumber, config.getAlt())
			: mergedConfigs.indexOfCustom(getKey(config), this);
		if (mapIndex >= 0) {
			ATNConfig mergedConfig = mergedConfigs.indexGet(mapIndex);
			if (isBase ? sameSemanticContext(config, mergedConfig) : canMerge(config, getKey(config), mergedConfig)) {
				return mergedConfig.contains(config);
			}
			final ArrayList<ATNConfig> overflow = this.unmerged;
			if (overflow != null) {
				for (int i = 0, n = overflow.size(); i < n; i++) {
					if (overflow.get(i).contains(config)) {
						return true;
					}
				}
			}
		}

		return false;
	}

	@Override
	public Iterator<ATNConfig> iterator() {
		return new ATNConfigSetIterator();
	}

	@Override
	public Object[] toArray() {
		return Arrays.copyOf(elements, size, Object[].class);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T[] toArray(T[] a) {
		final int n = this.size;
		if (a.length < n) {
			return (T[]) Arrays.copyOf(elements, n, a.getClass());
		}
		System.arraycopy(elements, 0, a, 0, n);
		if (a.length > n) {
			a[n] = null;
		}
		return a;
	}

	@Override
	public boolean add(ATNConfig e) {
		return add(e, null);
	}

	public boolean add(ATNConfig e, @Nullable PredictionContextCache contextCache) {
		ensureWritable();
		assert !outermostConfigSet || !e.getReachesIntoOuterContext();

		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}

		// PERF: Single probe via keyless ConfigMergeTable (4 B/slot) — avoids
		// separate long[] keys array and double hashing on the add-or-merge path.
		final boolean isBase = getClass() == ATNConfigSet.class;
		final int mapIndex;
		final long key;
		if (isBase) {
			ATNState st = e.getState();
			mapIndex = mergedConfigs.indexOfDirect(st, st.stateNumber, e.getAlt());
			key = 0L;
		}
		else {
			key = getKey(e);
			mapIndex = mergedConfigs.indexOfCustom(key, this);
		}
		final boolean addKey = mapIndex < 0;
		if (!addKey) {
			ATNConfig mergedConfig = mergedConfigs.indexGet(mapIndex);
			if (isBase ? sameSemanticContext(e, mergedConfig) : canMerge(e, key, mergedConfig)) {
				return !mergeConfigContext(e, e.getContext(), contextCache, mergedConfig);
			}
			if (this.unmerged != null) {
				long k = isBase ? getKey(e) : key;
				int res = mergeIntoUnmerged(e, k, contextCache);
				if (res >= 0) {
					return res != 0;
				}
			}
		}

		appendElement(e);
		if (addKey) {
			mergedConfigs.indexInsert(mapIndex, e, isBase ? null : this);
		} else {
			addUnmerged(e);
		}

		updatePropertiesForAddedConfig(e);
		invalidateHash();
		return true;
	}

	private int mergeIntoUnmerged(ATNConfig e, long key, PredictionContextCache contextCache) {
		final ArrayList<ATNConfig> overflow = this.unmerged;
		for (int i = 0, n = overflow.size(); i < n; i++) {
			ATNConfig unmergedConfig = overflow.get(i);
			if (canMerge(e, key, unmergedConfig)) {
				return mergeConfigContext(e, e.getContext(), contextCache, unmergedConfig) ? 0 : 1;
			}
		}
		return -1;
	}

	private static boolean sameSemanticContext(ATNConfig left, ATNConfig right) {
		SemanticContext ls = left.getSemanticContext();
		SemanticContext rs = right.getSemanticContext();
		return ls == rs || (ls != null && ls.equals(rs));
	}

	private void appendElement(ATNConfig e) {
		final int s = this.size;
		ATNConfig[] arr = this.elements;
		if (s == arr.length) {
			arr = growElements(s);
		}
		arr[s] = e;
		this.size = s + 1;
	}

	private ATNConfig[] growElements(int minSize) {
		int oldCap = elements.length;
		int newCap = oldCap == 0 ? DEFAULT_ELEMENT_CAPACITY : oldCap + (oldCap >> 1) + 1;
		if (newCap <= minSize) {
			newCap = minSize + 1;
		}
		ATNConfig[] grown = Arrays.copyOf(elements, newCap);
		this.elements = grown;
		return grown;
	}

	private void addUnmerged(ATNConfig e) {
		ArrayList<ATNConfig> overflow = this.unmerged;
		if (overflow == null) {
			overflow = new ArrayList<>(4);
			this.unmerged = overflow;
		}
		overflow.add(e);
	}

	/**
	 * Zero-allocation merge-on-hit variant of {@link #add(ATNConfig, PredictionContextCache)}
	 * for {@link EpsilonClosure} and {@link ReachComputation}. Probes by
	 * {@code (targetState, template.getAlt())} before allocating an
	 * {@link ATNConfig}; on miss always materializes a fresh transformed copy
	 * (never aliasing {@code template}). Subclasses fall back to {@link #add}.
	 */
	boolean addTransformed(@NotNull ATNState targetState,
						   @NotNull ATNConfig template,
						   @Nullable PredictionContextCache contextCache)
	{
		return addTransformed(targetState, template, template.getContext(), contextCache);
	}

	/**
	 * Zero-allocation merge-on-hit variant with an explicit {@code incomingContext}
	 * (used for BFS rule transitions in {@link EpsilonClosure}).
	 *
	 * <p>PERF: Kept as a single self-contained method above HotSpot C2's
	 * 325-byte {@code FreqInlineSize} threshold so it compiles as its own C2
	 * root instead of inlining into recursive {@link EpsilonClosure#walk} and
	 * stalling the C2 compiler queue.</p>
	 */
	boolean addTransformed(@NotNull ATNState targetState,
						   @NotNull ATNConfig template,
						   @NotNull PredictionContext incomingContext,
						   @Nullable PredictionContextCache contextCache)
	{
		if (getClass() != ATNConfigSet.class) {
			ATNConfig transformed = incomingContext == template.getContext()
				? template.transformParser(targetState)
				: template.transformParser(targetState, incomingContext);
			return add(transformed, contextCache);
		}

		ensureWritable();
		assert !outermostConfigSet || !template.getReachesIntoOuterContext();

		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}

		final int alt = template.getAlt();
		final int stateNumber = targetState.stateNumber;
		final int mapIndex = mergedConfigs.indexOfDirect(targetState, stateNumber, alt);
		final boolean addKey = mapIndex < 0;
		final SemanticContext ls = template.getSemanticContext();
		if (!addKey) {
			ATNConfig mergedConfig = mergedConfigs.indexGet(mapIndex);
			SemanticContext rs = mergedConfig.getSemanticContext();
			if (ls == rs || (ls != null && ls.equals(rs))) {
				return !mergeConfigContext(template, incomingContext, contextCache, mergedConfig);
			}
			if (this.unmerged != null) {
				int res = mergeTransformedUnmerged(template, incomingContext, contextCache, keyOf(stateNumber, alt), ls);
				if (res >= 0) {
					return res != 0;
				}
			}
		}

		// On miss, ALWAYS materialize a new ATNConfig so template is never
		// mutated in place by later merges into this set.
		ATNConfig e = template.transformParser(targetState, incomingContext, ls);
		appendElement(e);
		if (addKey) {
			mergedConfigs.indexInsert(mapIndex, e, null);
		} else {
			addUnmerged(e);
		}

		if (this.size == 1) {
			uniqueAlt = alt;
		} else if (uniqueAlt != alt) {
			uniqueAlt = ATN.INVALID_ALT_NUMBER;
		}
		if (ls != SemanticContext.NONE && !hasSemanticContext && !SemanticContext.NONE.equals(ls)) {
			hasSemanticContext = true;
		}
		dipsIntoOuterContext |= template.getReachesIntoOuterContext();
		assert !outermostConfigSet || !dipsIntoOuterContext;
		invalidateHash();
		return true;
	}

	/**
	 * Single-probe cold variant of {@link #addTransformed(ATNState, ATNConfig, PredictionContext, PredictionContextCache)}
	 * returning the inserted or merged {@link ATNConfig} slot directly so
	 * {@link EpsilonClosureColdOps} avoids a redundant second hash lookup when
	 * tracking BFS wave-fresh histories. Subclasses delegate to
	 * {@link #addReturningSlot(ATNConfig, PredictionContextCache)}.
	 */
	@Nullable
	ATNConfig addTransformedReturningSlot(@NotNull ATNState targetState,
										  @NotNull ATNConfig template,
										  @NotNull PredictionContext incomingContext,
										  @Nullable PredictionContextCache contextCache)
	{
		if (getClass() != ATNConfigSet.class) {
			ATNConfig transformed = incomingContext == template.getContext()
				? template.transformParser(targetState)
				: template.transformParser(targetState, incomingContext);
			return addReturningSlot(transformed, contextCache);
		}
		ensureWritable();
		assert !outermostConfigSet || !template.getReachesIntoOuterContext();
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		final int alt = template.getAlt();
		final int stateNumber = targetState.stateNumber;
		final int mapIndex = mergedConfigs.indexOfDirect(targetState, stateNumber, alt);
		final boolean addKey = mapIndex < 0;
		final SemanticContext ls = template.getSemanticContext();
		if (!addKey) {
			ATNConfig existing = matchSlotAt(mapIndex, stateNumber, alt, ls);
			if (existing != null) {
				mergeConfigContext(template, incomingContext, contextCache, existing);
				return existing;
			}
		}
		ATNConfig e = template.transformParser(targetState, incomingContext, ls);
		appendElement(e);
		if (addKey) {
			mergedConfigs.indexInsert(mapIndex, e, null);
		} else {
			addUnmerged(e);
		}
		updatePropertiesForAddedConfig(e);
		invalidateHash();
		return e;
	}

	/**
	 * Single-probe cold variant of {@link #add(ATNConfig, PredictionContextCache)}
	 * returning the inserted or merged {@link ATNConfig} slot directly (for
	 * virtual-path BFS enqueue in {@link EpsilonClosureColdOps}, including
	 * writable {@link ATNConfigSet} subclasses).
	 */
	@Nullable
	ATNConfig addReturningSlot(@NotNull ATNConfig e, @Nullable PredictionContextCache contextCache) {
		if (getClass() != ATNConfigSet.class) {
			int prevSize = size();
			add(e, contextCache);
			if (size() > prevSize) {
				return get(prevSize);
			}
			return findCustomMatchingSlot(e);
		}
		ensureWritable();
		assert !outermostConfigSet || !e.getReachesIntoOuterContext();
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		final ATNState st = e.getState();
		final int stateNumber = st.stateNumber;
		final int alt = e.getAlt();
		final int mapIndex = mergedConfigs.indexOfDirect(st, stateNumber, alt);
		final boolean addKey = mapIndex < 0;
		if (!addKey) {
			ATNConfig existing = matchSlotAt(mapIndex, stateNumber, alt, e.getSemanticContext());
			if (existing != null) {
				mergeConfigContext(e, e.getContext(), contextCache, existing);
				return existing;
			}
		}
		appendElement(e);
		if (addKey) {
			mergedConfigs.indexInsert(mapIndex, e, null);
		} else {
			addUnmerged(e);
		}
		updatePropertiesForAddedConfig(e);
		invalidateHash();
		return e;
	}

	@Nullable
	private ATNConfig matchSlotAt(int mapIndex, int stateNumber, int alt, @Nullable SemanticContext ls) {
		ATNConfig mergedConfig = mergedConfigs.indexGet(mapIndex);
		SemanticContext rs = mergedConfig.getSemanticContext();
		if (ls == rs || (ls != null && ls.equals(rs))) {
			return mergedConfig;
		}
		if (this.unmerged != null) {
			return findUnmerged(keyOf(stateNumber, alt), ls);
		}
		return null;
	}

	@Nullable
	private ATNConfig findUnmerged(long key, @Nullable SemanticContext ls) {
		final ArrayList<ATNConfig> overflow = this.unmerged;
		for (int i = 0, n = overflow.size(); i < n; i++) {
			ATNConfig unmergedConfig = overflow.get(i);
			if (key == keyOf(unmergedConfig.getState().stateNumber, unmergedConfig.getAlt())) {
				SemanticContext urs = unmergedConfig.getSemanticContext();
				if (ls == urs || (ls != null && ls.equals(urs))) {
					return unmergedConfig;
				}
			}
		}
		return null;
	}

	@Nullable
	private ATNConfig findCustomMatchingSlot(@NotNull ATNConfig e) {
		if (mergedConfigs == null) {
			return null;
		}
		final long key = getKey(e);
		final int mapIndex = mergedConfigs.indexOfCustom(key, this);
		if (mapIndex < 0) {
			return null;
		}
		ATNConfig mergedConfig = mergedConfigs.indexGet(mapIndex);
		if (canMerge(e, key, mergedConfig)) {
			return mergedConfig;
		}
		if (this.unmerged != null) {
			final ArrayList<ATNConfig> overflow = this.unmerged;
			for (int i = 0, n = overflow.size(); i < n; i++) {
				ATNConfig unmergedConfig = overflow.get(i);
				if (canMerge(e, key, unmergedConfig)) {
					return unmergedConfig;
				}
			}
		}
		return null;
	}

	private int mergeTransformedUnmerged(ATNConfig template,
										 PredictionContext incomingContext,
										 PredictionContextCache contextCache,
										 long key,
										 SemanticContext ls)
	{
		ATNConfig unmergedConfig = findUnmerged(key, ls);
		if (unmergedConfig != null) {
			return mergeConfigContext(template, incomingContext, contextCache, unmergedConfig) ? 0 : 1;
		}
		return -1;
	}

	private boolean mergeConfigContext(ATNConfig e,
									   PredictionContext incomingCtx,
									   @Nullable PredictionContextCache contextCache,
									   ATNConfig unmergedConfig)
	{
		final int eDepth = e.getOuterContextDepth();
		final int existingDepth = unmergedConfig.getOuterContextDepth();
		if (eDepth > existingDepth) {
			unmergedConfig.setOuterContextDepth(eDepth);
			if (existingDepth == 0) {
				invalidateHash();
			}
		}
		if (e.isPrecedenceFilterSuppressed() && !unmergedConfig.isPrecedenceFilterSuppressed()) {
			unmergedConfig.setPrecedenceFilterSuppressed(true);
		}

		final PredictionContext existingCtx = unmergedConfig.getContext();
		updatePropertiesForMergedConfig(e);
		if (existingCtx == incomingCtx) {
			return true;
		}

		final PredictionContext joined = contextCache != null
			? contextCache.join(existingCtx, incomingCtx)
			: PredictionContext.join(existingCtx, incomingCtx, PredictionContextCache.UNCACHED);
		if (existingCtx == joined) {
			return true;
		}
		if (existingCtx.hashCode() == joined.hashCode() && existingCtx.equals(joined)) {
			unmergedConfig.setCanonicalContext(joined);
			return true;
		}

		unmergedConfig.setContext(joined);
		contextJoined = true;
		invalidateHash();
		return false;
	}

	private void updatePropertiesForMergedConfig(ATNConfig config) {
		// merged configs can't change the alt or semantic context
		if (!dipsIntoOuterContext && config.getReachesIntoOuterContext()) {
			dipsIntoOuterContext = true;
		}
		assert !outermostConfigSet || !dipsIntoOuterContext;
	}

	private void updatePropertiesForAddedConfig(ATNConfig config) {
		if (this.size == 1) {
			uniqueAlt = config.getAlt();
		} else if (uniqueAlt != config.getAlt()) {
			uniqueAlt = ATN.INVALID_ALT_NUMBER;
		}

		if (!hasSemanticContext) {
			SemanticContext sem = config.getSemanticContext();
			if (sem != SemanticContext.NONE && !SemanticContext.NONE.equals(sem)) {
				hasSemanticContext = true;
			}
		}
		if (!dipsIntoOuterContext && config.getReachesIntoOuterContext()) {
			dipsIntoOuterContext = true;
		}
		assert !outermostConfigSet || !dipsIntoOuterContext;
	}

	/**
	 * Whether {@code left} may merge into the existing {@code right} config.
	 *
	 * <p>PERF: The packed {@code leftKey} already encodes
	 * {@code (stateNumber, alt)} (see {@link #getKey}). Comparing keys alone
	 * establishes state+alt equality; a separate
	 * {@code getState().stateNumber} walk is redundant on the hot merge path.</p>
	 */
	protected boolean canMerge(ATNConfig left, long leftKey, ATNConfig right) {
		if (leftKey != getKey(right)) {
			return false;
		}

		return sameSemanticContext(left, right);
	}

	private static long keyOf(int stateNumber, int alt) {
		long key = stateNumber & 0xFFFFFFFFL;
		return (key << 24) | (alt & 0xFFFFFF);
	}

	/**
	 * Packed {@code (stateNumber, alt)} key. The alternative keeps the full
	 * 24 bits stored by {@link ATNConfig}.
	 */
	protected long getKey(ATNConfig e) {
		return keyOf(e.getState().stateNumber, e.getAlt());
	}

	@Override
	public boolean remove(Object o) {
		ensureWritable();

		throw new UnsupportedOperationException("Not supported yet.");
	}

	@Override
	public boolean containsAll(Collection<?> c) {
		for (Object o : c) {
			if (!(o instanceof ATNConfig)) {
				return false;
			}

			if (!contains(o)) {
				return false;
			}
		}

		return true;
	}

	@Override
	public boolean addAll(Collection<? extends ATNConfig> c) {
		return addAll(c, null);
	}

	public boolean addAll(Collection<? extends ATNConfig> c, PredictionContextCache contextCache) {
		ensureWritable();

		boolean changed = false;
		if (c instanceof ATNConfigSet) {
			ATNConfigSet other = (ATNConfigSet) c;
			final ATNConfig[] arr = other.elements;
			for (int i = 0, n = other.size; i < n; i++) {
				changed |= add(arr[i], contextCache);
			}
			return changed;
		}
		for (ATNConfig group : c) {
			changed |= add(group, contextCache);
		}

		return changed;
	}

	@Override
	public boolean retainAll(Collection<?> c) {
		ensureWritable();
		throw new UnsupportedOperationException("Not supported yet.");
	}

	@Override
	public boolean removeAll(Collection<?> c) {
		ensureWritable();
		throw new UnsupportedOperationException("Not supported yet.");
	}

	/**
	 * Removes all configurations and resets working-set flags so the instance
	 * can be reused as hot-path scratch (see {@code RetainedConfigSet}).
	 *
	 * <p><strong>PERF:</strong> Empty clear is O(1). Non-empty clear nulls only
	 * the used prefix {@code [0, size)} of {@code elements} and uses
	 * occupancy-aware sparse clear on {@code mergedConfigs}.</p>
	 */
	@Override
	public void clear() {
		ensureWritable();

		final int n = this.size;
		if (n == 0 && (unmerged == null || unmerged.isEmpty()) && mergedConfigs.isEmpty()) {
			resetWorkingFlags();
			return;
		}

		mergedConfigs.clear();
		if (unmerged != null) {
			unmerged.clear();
		}
		final ATNConfig[] arr = this.elements;
		for (int i = 0; i < n; i++) {
			arr[i] = null;
		}
		this.size = 0;
		resetWorkingFlags();
	}

	/**
	 * Removes shadowed top-level {@link ATNState#RULE_STOP} configurations
	 * (empty context, zero optimized transitions) appearing strictly after an
	 * earlier higher-priority top-level {@link ATNState#RULE_STOP}. Because
	 * {@link LexerATNSimulator#addDFAState} accepts only the first
	 * {@code RULE_STOP} and zero-transition stop states emit no outgoing edges,
	 * dropping shadowed stops merges duplicate char-1 lexer DFA states (e.g.
	 * from trailing catch-all rules like {@code ANY : . ;}) directly into
	 * their steady-state self-loop DFA states.
	 */
	final void pruneShadowedLexerStops() {
		ensureWritable();
		final int n = this.size;
		if (n < 2) {
			return;
		}
		final ATNConfig[] arr = this.elements;
		int firstStop = -1;
		int dropIdx = -1;
		for (int i = 0; i < n; i++) {
			ATNConfig c = arr[i];
			ATNState st = c.getState();
			if (st.stateType == ATNState.RULE_STOP
				&& c.getContext().isEmpty()
				&& st.noNonEpsilonOptimizedTransitions
				&& st.getNumberOfOptimizedTransitions() == 0) {
				if (firstStop < 0) {
					firstStop = i;
				}
				else {
					dropIdx = i;
					break;
				}
			}
		}
		if (dropIdx < 0) {
			return;
		}
		int write = dropIdx;
		for (int i = dropIdx + 1; i < n; i++) {
			ATNConfig c = arr[i];
			ATNState st = c.getState();
			if (st.stateType == ATNState.RULE_STOP
				&& c.getContext().isEmpty()
				&& st.noNonEpsilonOptimizedTransitions
				&& st.getNumberOfOptimizedTransitions() == 0) {
				continue;
			}
			arr[write++] = c;
		}
		for (int i = write; i < n; i++) {
			arr[i] = null;
		}
		this.size = write;
		mergedConfigs.clear();
		if (unmerged != null) {
			unmerged.clear();
		}
		int rebuiltUniqueAlt = ATN.INVALID_ALT_NUMBER;
		final boolean isBase = getClass() == ATNConfigSet.class;
		final ATNConfigSet customOwner = isBase ? null : this;
		for (int i = 0; i < write; i++) {
			ATNConfig c = arr[i];
			int alt = c.getAlt();
			if (i == 0) {
				rebuiltUniqueAlt = alt;
			}
			else if (rebuiltUniqueAlt != alt) {
				rebuiltUniqueAlt = ATN.INVALID_ALT_NUMBER;
			}
			int idx = isBase
				? mergedConfigs.indexOfStateAlt(c.getState().stateNumber, alt)
				: mergedConfigs.indexOfCustom(getKey(c), this);
			if (idx < 0) {
				mergedConfigs.indexInsert(idx, c, customOwner);
			}
			else {
				if (unmerged == null) {
					unmerged = new ArrayList<ATNConfig>();
				}
				unmerged.add(c);
			}
		}
		this.uniqueAlt = rebuiltUniqueAlt;
		invalidateHash();
	}

	private void resetWorkingFlags() {
		dipsIntoOuterContext = false;
		hasSemanticContext = false;
		outermostConfigSet = false;
		contextJoined = false;
		uniqueAlt = ATN.INVALID_ALT_NUMBER;
		conflictInfo = null;
		invalidateHash();
	}

	private void invalidateHash() {
		cachedHashCode = 0;
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}

		if (!(obj instanceof ATNConfigSet)) {
			return false;
		}

		ATNConfigSet other = (ATNConfigSet) obj;
		if (this.outermostConfigSet != other.outermostConfigSet) {
			return false;
		}
		final int n = this.size;
		if (n != other.size) {
			return false;
		}
		int h1 = this.cachedHashCode;
		int h2 = other.cachedHashCode;
		if (h1 != 0 && h2 != 0 && h1 != h2) {
			return false;
		}
		if (!Utils.equals(conflictInfo, other.conflictInfo)) {
			return false;
		}
		final ATNConfig[] left = this.elements;
		final ATNConfig[] right = other.elements;
		for (int i = 0; i < n; i++) {
			ATNConfig a = left[i];
			ATNConfig b = right[i];
			if (a != b && (a == null || !a.equals(b))) {
				return false;
			}
		}
		return true;
	}

	@Override
	public int hashCode() {
		int hashCode = cachedHashCode;
		if (hashCode != 0) {
			return hashCode;
		}
		return computeHashCode();
	}

	private int computeHashCode() {
		int listHash = 1;
		final ATNConfig[] arr = this.elements;
		for (int i = 0, n = this.size; i < n; i++) {
			ATNConfig c = arr[i];
			listHash = 31 * listHash + (c == null ? 0 : c.hashCode());
		}

		int hashCode = 1;
		hashCode = 5 * hashCode ^ (outermostConfigSet ? 1 : 0);
		hashCode = 5 * hashCode ^ listHash;
		if (hashCode == 0) {
			hashCode = 1;
		}
		cachedHashCode = hashCode;
		return hashCode;
	}

	@Override
	public String toString() {
		return toString(false);
	}

	public String toString(boolean showContext) {
		StringBuilder buf = new StringBuilder();
		ATNConfig[] sortedConfigs = Arrays.copyOf(elements, size);
		Arrays.sort(sortedConfigs, (o1, o2) -> {
			if (o1.getAlt() != o2.getAlt()) {
				return o1.getAlt() - o2.getAlt();
			} else if (o1.getState().stateNumber != o2.getState().stateNumber) {
				return o1.getState().stateNumber - o2.getState().stateNumber;
			} else {
				return o1.getSemanticContext().toString().compareTo(o2.getSemanticContext().toString());
			}
		});

		buf.append("[");
		for (int i = 0; i < sortedConfigs.length; i++) {
			if (i > 0) {
				buf.append(", ");
			}
			buf.append(sortedConfigs[i].toString(null, true, showContext));
		}
		buf.append("]");

		if ( hasSemanticContext ) buf.append(",hasSemanticContext=").append(hasSemanticContext);
		if ( uniqueAlt!=ATN.INVALID_ALT_NUMBER ) buf.append(",uniqueAlt=").append(uniqueAlt);
		if ( conflictInfo!=null ) {
			buf.append(",conflictingAlts=").append(conflictInfo.getConflictedAlts());
			if (!conflictInfo.isExact()) {
				buf.append("*");
			}
		}
		if ( dipsIntoOuterContext ) buf.append(",dipsIntoOuterContext");
		return buf.toString();
	}

	public int getUniqueAlt() {
		return uniqueAlt;
	}

	public boolean hasSemanticContext() {
		return hasSemanticContext;
	}

	public void clearExplicitSemanticContext() {
		ensureWritable();
		hasSemanticContext = false;
	}

	public void markExplicitSemanticContext() {
		ensureWritable();
		hasSemanticContext = true;
	}

	public ConflictInfo getConflictInfo() {
		return conflictInfo;
	}

	public void setConflictInfo(ConflictInfo conflictInfo) {
		ensureWritable();
		this.conflictInfo = conflictInfo;
	}

	public BitSet getConflictingAlts() {
		if (conflictInfo == null) {
			return null;
		}

		return conflictInfo.getConflictedAlts();
	}

	public boolean isExactConflict() {
		if (conflictInfo == null) {
			return false;
		}

		return conflictInfo.isExact();
	}

	public boolean getDipsIntoOuterContext() {
		return dipsIntoOuterContext;
	}

	public ATNConfig get(int index) {
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		return elements[index];
	}

	public void remove(int index) {
		ensureWritable();
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		final ATNConfig[] arr = this.elements;
		final ATNConfig config = arr[index];
		int numMoved = this.size - index - 1;
		if (numMoved > 0) {
			System.arraycopy(arr, index + 1, arr, index, numMoved);
		}
		arr[--this.size] = null;
		invalidateHash();
		final boolean isBase = getClass() == ATNConfigSet.class;
		final ATNConfigSet customOwner = isBase ? null : this;
		long key = getKey(config);
		int mapIndex = isBase
			? mergedConfigs.indexOfStateAlt(config.getState().stateNumber, config.getAlt())
			: mergedConfigs.indexOfCustom(key, this);
		if (mapIndex >= 0 && mergedConfigs.indexGet(mapIndex) == config) {
			if (unmerged != null) {
				for (int i = 0, n = unmerged.size(); i < n; i++) {
					ATNConfig candidate = unmerged.get(i);
					if (getKey(candidate) == key) {
						mergedConfigs.indexReplace(mapIndex, candidate);
						unmerged.remove(i);
						return;
					}
				}
			}
			mergedConfigs.indexRemove(mapIndex, customOwner);
		} else if (unmerged != null) {
			for (int i = 0, n = unmerged.size(); i < n; i++) {
				if (unmerged.get(i) == config) {
					unmerged.remove(i);
					return;
				}
			}
		}
	}

	protected final void ensureWritable() {
		if (isReadOnly()) {
			throw new IllegalStateException("This ATNConfigSet is read only.");
		}
	}

	private final class ATNConfigSetIterator implements Iterator<ATNConfig> {

		int index = -1;
		boolean removed = false;

		@Override
		public boolean hasNext() {
			return index + 1 < size;
		}

		@Override
		public ATNConfig next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}

			index++;
			removed = false;
			return elements[index];
		}

		@Override
		public void remove() {
			if (removed || index < 0 || index >= size) {
				throw new IllegalStateException();
			}

			ATNConfigSet.this.remove(index);
			index--;
			removed = true;
		}

	}
}
