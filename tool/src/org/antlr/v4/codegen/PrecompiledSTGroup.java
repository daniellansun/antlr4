/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.stringtemplate.v4.ModelAdaptor;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.compiler.CompiledST;
import org.stringtemplate.v4.compiler.FormalArgument;
import org.stringtemplate.v4.misc.Aggregate;
import org.stringtemplate.v4.misc.AggregateModelAdaptor;
import org.stringtemplate.v4.misc.Interval;
import org.stringtemplate.v4.misc.MapModelAdaptor;
import org.stringtemplate.v4.misc.STModelAdaptor;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Binary-precompiled {@link STGroup} loader bypassing runtime StringTemplate 4
 * lexing, parsing, and bytecode compilation on cold {@link org.antlr.v4.Tool}
 * invocations.
 *
 * <p>Only used for built-in unmodified targets when
 * {@code !STGroup.trackCreationEvents && !STGroup.verbose}; debug/inspector
 * modes ({@code -XdbgST}) and custom {@link Target} subclasses transparently
 * fall back to standard {@link org.stringtemplate.v4.STGroupFile} loading.</p>
 *
 * <p>Uses exclusively {@code public}/{@code protected} StringTemplate 4 APIs
 * (zero reflection, zero {@code --add-opens}, zero {@code invokedynamic}) and
 * installs a lock-free {@link FastObjectModelAdaptor} fast path for
 * {@link #getModelAdaptor(Class)}.</p>
 *
 * @since 4.13.2.25
 */
public final class PrecompiledSTGroup extends STGroup {
	static final int MAGIC = 0x53543442; // "ST4B"
	static final int FORMAT_VERSION = 1;

	static final byte VAL_NULL = 0;
	static final byte VAL_BOOLEAN = 1;
	static final byte VAL_STRING = 2;
	static final byte VAL_EMPTY_LIST = 3;
	static final byte VAL_DICT_KEY = 4;

	private static final int MAX_POOL_SIZE = 1 << 20;
	private static final int MAX_CODE_SIZE = 1 << 22;
	private static final int MAX_ENTRIES = 1 << 20;
	private static final int MAX_UTF_BYTES = 1 << 24;
	private static final int MAX_CUMULATIVE_BYTES = 32 * 1024 * 1024;
	private static final int MAX_INITIAL_CAP = 64;
	private static final int UTF_CHUNK_SIZE = 8192;
	private static final String[] EMPTY_STRING_ARRAY = new String[0];
	private static final ST.RegionType[] REGION_TYPES = ST.RegionType.values();

	private static final MapModelAdaptor MAP_ADAPTOR = new MapModelAdaptor();
	private static final STModelAdaptor ST_ADAPTOR = new STModelAdaptor();
	private static final AggregateModelAdaptor AGGREGATE_ADAPTOR = new AggregateModelAdaptor();

	private final String groupName;
	private final String fileName;
	private final String resourcePath;
	private volatile boolean alreadyLoaded = true;
	private volatile boolean adaptorsCustomized;

	private PrecompiledSTGroup(String groupName,
							   String fileName,
							   String resourcePath,
							   char delimStart,
							   char delimStop) {
		super(delimStart, delimStop);
		this.groupName = groupName;
		this.fileName = fileName;
		this.resourcePath = resourcePath;
		// Register lock-free adaptor in super's TypeRegistry too in case a caller later registers custom adaptors.
		super.registerModelAdaptor(Object.class, FastObjectModelAdaptor.INSTANCE);
	}

	/**
	 * Installs the lock-free {@link FastObjectModelAdaptor} on {@code group}
	 * for {@link Object} property resolution (preserving ST4's more specific
	 * {@code Map}, {@code ST}, and {@code Aggregate} adaptors).
	 *
	 * @param group template group to accelerate
	 * @since 4.13.2.25
	 */
	public static void registerFastAdaptor(STGroup group) {
		group.registerModelAdaptor(Object.class, FastObjectModelAdaptor.INSTANCE);
	}

	/**
	 * Loads a precompiled binary ST4 template group from the classpath,
	 * returning {@code null} if the binary resource is absent so callers can
	 * fall back cleanly to {@link org.stringtemplate.v4.STGroupFile}.
	 *
	 * @param resourcePath classpath resource path of the {@code .stg.bin} file
	 * @return loaded {@link PrecompiledSTGroup}, or {@code null} if unavailable
	 * @since 4.13.2.25
	 */
	public static PrecompiledSTGroup loadResource(String resourcePath) {
		InputStream raw = openResource(resourcePath);
		if (raw == null) {
			return null;
		}
		try {
			return readFromStream(raw, resourcePath);
		}
		catch (IOException ex) {
			throw new IllegalStateException("Failed to load precompiled ST4 template group: " + resourcePath, ex);
		}
		finally {
			closeQuietly(raw);
		}
	}

	private static InputStream openResource(String resourcePath) {
		ClassLoader cl = PrecompiledSTGroup.class.getClassLoader();
		return cl != null
			? cl.getResourceAsStream(resourcePath)
			: ClassLoader.getSystemResourceAsStream(resourcePath);
	}

	private static void closeQuietly(InputStream in) {
		try {
			in.close();
		}
		catch (IOException ignored) {
			// Best-effort close
		}
	}

	@Override
	public String getName() {
		return groupName;
	}

	@Override
	public String getFileName() {
		return fileName;
	}

	@Override
	public boolean isDefined(String name) {
		if (!alreadyLoaded) {
			load();
		}
		return super.isDefined(name);
	}

	@Override
	public boolean isDictionary(String name) {
		if (!alreadyLoaded) {
			load();
		}
		return super.isDictionary(name);
	}

	@Override
	public synchronized void unload() {
		super.unload();
		if (resourcePath != null) {
			alreadyLoaded = false;
		}
	}

	@Override
	protected synchronized CompiledST load(String name) {
		if (!alreadyLoaded) {
			load();
		}
		return rawGetTemplate(name);
	}

	@Override
	public synchronized void load() {
		if (alreadyLoaded || resourcePath == null) {
			return;
		}
		InputStream raw = openResource(resourcePath);
		if (raw == null) {
			throw new IllegalStateException("Precompiled ST4 template group no longer available: " + resourcePath);
		}
		try {
			DataInputStream dis = new DataInputStream(new BufferedInputStream(raw, 32768));
			readHeader(dis);
			dis.readUTF(); // groupName
			dis.readUTF(); // fileName
			dis.readChar(); // delimStart
			dis.readChar(); // delimStop
			populateGroupBody(dis, this);
			alreadyLoaded = true;
		}
		catch (IOException ex) {
			throw new IllegalStateException("Failed to reload precompiled ST4 template group: " + resourcePath, ex);
		}
		finally {
			closeQuietly(raw);
		}
	}

	@Override
	public <T> void registerModelAdaptor(Class<T> attributeType, ModelAdaptor<? super T> adaptor) {
		adaptorsCustomized = true;
		super.registerModelAdaptor(attributeType, adaptor);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> ModelAdaptor<? super T> getModelAdaptor(Class<T> attributeType) {
		if (!adaptorsCustomized) {
			if (Map.class.isAssignableFrom(attributeType)) {
				return (ModelAdaptor<? super T>) MAP_ADAPTOR;
			}
			if (ST.class.isAssignableFrom(attributeType)) {
				return (ModelAdaptor<? super T>) ST_ADAPTOR;
			}
			if (Aggregate.class.isAssignableFrom(attributeType)) {
				return (ModelAdaptor<? super T>) AGGREGATE_ADAPTOR;
			}
			return (ModelAdaptor<? super T>) FastObjectModelAdaptor.INSTANCE;
		}
		return super.getModelAdaptor(attributeType);
	}

	/**
	 * Reads a {@link PrecompiledSTGroup} from a binary stream written by
	 * {@link #writeGroup(String, String, char, char, Map, Map, DataOutputStream)}.
	 *
	 * @param in input stream positioned at the start of the binary payload
	 * @return reconstructed {@link PrecompiledSTGroup}
	 * @throws IOException on I/O or format-version mismatch
	 */
	static PrecompiledSTGroup readFromStream(InputStream in) throws IOException {
		return readFromStream(in, null);
	}

	private static PrecompiledSTGroup readFromStream(InputStream in, String resourcePath) throws IOException {
		DataInputStream dis = new DataInputStream(new BufferedInputStream(in, 32768));
		readHeader(dis);
		String gName = dis.readUTF();
		String fName = dis.readUTF();
		char delimStart = dis.readChar();
		char delimStop = dis.readChar();

		PrecompiledSTGroup group = new PrecompiledSTGroup(gName, fName, resourcePath, delimStart, delimStop);
		populateGroupBody(dis, group);
		return group;
	}

	private static void readHeader(DataInputStream dis) throws IOException {
		int magic = dis.readInt();
		int version = dis.readInt();
		if (magic != MAGIC || version != FORMAT_VERSION) {
			throw new IOException("Invalid ST4 binary template header: magic=0x"
				+ Integer.toHexString(magic) + " version=" + version);
		}
	}

	private static void populateGroupBody(DataInputStream dis, PrecompiledSTGroup group) throws IOException {
		int[] budget = new int[] { MAX_CUMULATIVE_BYTES };
		int maxCodeSize = requireRange(dis.readInt(), 1, MAX_CODE_SIZE, "maxCodeSize");

		int poolSize = requireRange(dis.readInt(), 0, MAX_POOL_SIZE, "poolSize");
		consumeBudget(budget, (long) poolSize * 48L, "pool");
		List<CompiledST> pool = new ArrayList<CompiledST>(Math.min(poolSize, MAX_INITIAL_CAP));
		List<FormalArgument> pendingDefaultArgs = new ArrayList<FormalArgument>();
		List<Integer> pendingDefaultPoolIndices = new ArrayList<Integer>();
		int actualMaxCodeSize = 1;
		for (int i = 0; i < poolSize; i++) {
			CompiledST st = readCompiledST(dis, group, maxCodeSize, poolSize,
				pendingDefaultArgs, pendingDefaultPoolIndices, budget);
			if (st.codeSize > actualMaxCodeSize) {
				actualMaxCodeSize = st.codeSize;
			}
			pool.add(st);
		}
		consumeBudget(budget, (long) actualMaxCodeSize * 4L, "sharedSourceMap");
		Interval[] sharedSourceMap = new Interval[actualMaxCodeSize];
		for (int i = 0; i < poolSize; i++) {
			pool.get(i).sourceMap = sharedSourceMap;
		}
		// Wire compiledDefaultValue references now that the pool is fully populated
		for (int i = 0; i < pendingDefaultArgs.size(); i++) {
			pendingDefaultArgs.get(i).compiledDefaultValue = pool.get(pendingDefaultPoolIndices.get(i).intValue());
		}
		// Wire implicitlyDefinedTemplates references once pool is populated
		for (int i = 0; i < poolSize; i++) {
			int impCount = requireRange(dis.readInt(), 0, poolSize, "implicitlyDefinedTemplates");
			if (impCount > 0) {
				consumeBudget(budget, (long) impCount * 4L, "implicitlyDefinedTemplates");
				List<CompiledST> imps = new ArrayList<CompiledST>(Math.min(impCount, MAX_INITIAL_CAP));
				for (int j = 0; j < impCount; j++) {
					int impIdx = requireRange(dis.readInt(), 0, poolSize - 1, "implicitTemplateIndex");
					imps.add(pool.get(impIdx));
				}
				pool.get(i).implicitlyDefinedTemplates = imps;
			}
		}

		int templateEntries = requireRange(dis.readInt(), 0, MAX_ENTRIES, "templateEntries");
		consumeBudget(budget, (long) templateEntries * 32L, "templateEntries");
		Map<String, CompiledST> tmap = new LinkedHashMap<String, CompiledST>(
			Math.min(Math.max(16, (templateEntries * 4 + 2) / 3), MAX_INITIAL_CAP));
		for (int i = 0; i < templateEntries; i++) {
			String key = readBudgetedUTF(dis, budget);
			int idx = requireRange(dis.readInt(), 0, poolSize - 1, "templatePoolIndex");
			tmap.put(key, pool.get(idx));
		}

		int dictCount = requireRange(dis.readInt(), 0, MAX_ENTRIES, "dictCount");
		consumeBudget(budget, (long) dictCount * 32L, "dictCount");
		Map<String, Map<String, Object>> dmap = new HashMap<String, Map<String, Object>>(
			Math.min(Math.max(4, dictCount * 2), MAX_INITIAL_CAP));
		for (int i = 0; i < dictCount; i++) {
			String dictName = readBudgetedUTF(dis, budget);
			int entryCount = requireRange(dis.readInt(), 0, MAX_ENTRIES, "dictEntryCount");
			consumeBudget(budget, (long) entryCount * 32L, "dictEntryCount");
			Map<String, Object> dict = new HashMap<String, Object>(
				Math.min(Math.max(8, (entryCount * 4 + 2) / 3), MAX_INITIAL_CAP));
			for (int j = 0; j < entryCount; j++) {
				String k = readBudgetedUTF(dis, budget);
				Object v = readValue(dis, budget);
				dict.put(k, v);
			}
			dmap.put(dictName, dict);
		}
		// Publish decoded tables atomically so a mid-stream failure never leaves the group half-populated.
		group.templates = tmap;
		group.dictionaries = dmap;
	}

	private static CompiledST readCompiledST(DataInputStream dis,
											 STGroup group,
											 int maxCodeSize,
											 int poolSize,
											 List<FormalArgument> pendingDefaultArgs,
											 List<Integer> pendingDefaultPoolIndices,
											 int[] budget)
		throws IOException
	{
		CompiledST c = new CompiledST();
		c.nativeGroup = group;
		c.name = readNullableUTF(dis, budget);
		c.prefix = readNullableUTF(dis, budget);
		int flags = dis.readByte() & 0xFF;
		c.hasFormalArgs = (flags & 1) != 0;
		c.isRegion = (flags & 2) != 0;
		c.isAnonSubtemplate = (flags & 4) != 0;
		int regionOrd = requireRange(dis.readByte(), -1, REGION_TYPES.length - 1, "regionDefType");
		c.regionDefType = regionOrd >= 0 ? REGION_TYPES[regionOrd] : null;
		c.numberOfArgsWithDefaultValues = requireRange(dis.readInt(), 0, MAX_ENTRIES, "numberOfArgsWithDefaultValues");

		int argCount = requireRange(dis.readInt(), -1, MAX_ENTRIES, "argCount");
		if (argCount >= 0) {
			consumeBudget(budget, (long) argCount * 48L, "argCount");
			Map<String, FormalArgument> args = new LinkedHashMap<String, FormalArgument>(
				Math.min(Math.max(4, (argCount * 4 + 2) / 3), MAX_INITIAL_CAP));
			for (int i = 0; i < argCount; i++) {
				String aName = readBudgetedUTF(dis, budget);
				int aIndex = dis.readInt();
				Token defTok = null;
				if (dis.readBoolean()) {
					int tokType = dis.readInt();
					String tokText = readNullableUTF(dis, budget);
					defTok = new CommonToken(tokType, tokText);
				}
				FormalArgument fa = new FormalArgument(aName, defTok);
				fa.index = aIndex;
				fa.defaultValue = readValue(dis, budget);
				int compiledDefaultIdx = requireRange(dis.readInt(), -1, poolSize - 1, "compiledDefaultValueIndex");
				if (compiledDefaultIdx >= 0) {
					pendingDefaultArgs.add(fa);
					pendingDefaultPoolIndices.add(Integer.valueOf(compiledDefaultIdx));
				}
				args.put(aName, fa);
			}
			c.formalArguments = args;
		}

		int strCount = requireRange(dis.readInt(), -1, MAX_ENTRIES, "strCount");
		if (strCount >= 0) {
			consumeBudget(budget, (long) strCount * 4L, "strCount");
			List<String> strs = new ArrayList<String>(Math.min(strCount, MAX_INITIAL_CAP));
			for (int i = 0; i < strCount; i++) {
				strs.add(readNullableUTF(dis, budget));
			}
			c.strings = strs.toArray(EMPTY_STRING_ARRAY);
		}

		int codeSize = requireRange(dis.readInt(), 0, maxCodeSize, "codeSize");
		consumeBudget(budget, codeSize, "codeSize");
		c.codeSize = codeSize;
		byte[] instrs = readBytesChunked(dis, codeSize);
		c.instrs = instrs;
		return c;
	}

	private static void consumeBudget(int[] budget, long bytes, String label) throws IOException {
		if (bytes < 0L || bytes > budget[0]) {
			throw new IOException("ST4 binary payload exceeds cumulative memory budget at " + label);
		}
		budget[0] -= (int) bytes;
	}

	private static String readBudgetedUTF(DataInputStream dis, int[] budget) throws IOException {
		String s = dis.readUTF();
		consumeBudget(budget, (long) s.length() * 2L, "utf");
		return s;
	}

	private static byte[] readBytesChunked(DataInputStream dis, int len) throws IOException {
		if (len == 0) {
			return new byte[0];
		}
		if (len <= UTF_CHUNK_SIZE) {
			byte[] bytes = new byte[len];
			dis.readFully(bytes);
			return bytes;
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(UTF_CHUNK_SIZE);
		byte[] chunk = new byte[UTF_CHUNK_SIZE];
		int remaining = len;
		while (remaining > 0) {
			int step = Math.min(remaining, UTF_CHUNK_SIZE);
			dis.readFully(chunk, 0, step);
			out.write(chunk, 0, step);
			remaining -= step;
		}
		return out.toByteArray();
	}

	private static int requireRange(int value, int min, int max, String label) throws IOException {
		if (value < min || value > max) {
			throw new IOException("Invalid ST4 binary field " + label + ": " + value
				+ " (expected [" + min + ".." + max + "])");
		}
		return value;
	}

	/**
	 * Serializes a fully loaded {@link STGroup} into the compact binary format
	 * consumed by {@link #readFromStream(InputStream)}.
	 *
	 * <p>Uses a package-local subclass hook to access {@code STGroup.templates}
	 * and {@code STGroup.dictionaries} directly without reflection.</p>
	 *
	 * @param groupName logical group name returned by {@link STGroup#getName()}
	 * @param fileName resource file name returned by {@link STGroup#getFileName()}
	 * @param delimStart start delimiter character
	 * @param delimStop stop delimiter character
	 * @param templates compiled template map from the source {@link STGroup}
	 * @param dictionaries compiled dictionary map from the source {@link STGroup}
	 * @param out destination binary output stream
	 * @throws IOException on I/O failure or unsupported value type
	 */
	static void writeGroup(String groupName,
						   String fileName,
						   char delimStart,
						   char delimStop,
						   Map<String, CompiledST> templates,
						   Map<String, Map<String, Object>> dictionaries,
						   DataOutputStream out) throws IOException
	{
		// Collect unique CompiledST instances (including compiledDefaultValue and implicitlyDefinedTemplates)
		IdentityHashMap<CompiledST, Integer> poolIndex = new IdentityHashMap<CompiledST, Integer>();
		List<CompiledST> pool = new ArrayList<CompiledST>();
		int maxCodeSize = 1;
		for (CompiledST c : templates.values()) {
			if (c != null && c != STGroup.NOT_FOUND_ST) {
				maxCodeSize = collectCompiledST(c, poolIndex, pool, maxCodeSize);
			}
		}

		out.writeInt(MAGIC);
		out.writeInt(FORMAT_VERSION);
		out.writeUTF(groupName);
		out.writeUTF(fileName);
		out.writeChar(delimStart);
		out.writeChar(delimStop);
		out.writeInt(maxCodeSize);

		out.writeInt(pool.size());
		for (int i = 0; i < pool.size(); i++) {
			writeCompiledST(pool.get(i), poolIndex, out);
		}
		for (int i = 0; i < pool.size(); i++) {
			List<CompiledST> imps = pool.get(i).implicitlyDefinedTemplates;
			if (imps == null || imps.isEmpty()) {
				out.writeInt(0);
			}
			else {
				out.writeInt(imps.size());
				for (int j = 0; j < imps.size(); j++) {
					out.writeInt(poolIndex.get(imps.get(j)).intValue());
				}
			}
		}

		int validEntries = 0;
		for (CompiledST c : templates.values()) {
			if (c != null && c != STGroup.NOT_FOUND_ST) {
				validEntries++;
			}
		}
		out.writeInt(validEntries);
		for (Map.Entry<String, CompiledST> e : templates.entrySet()) {
			CompiledST c = e.getValue();
			if (c != null && c != STGroup.NOT_FOUND_ST) {
				out.writeUTF(e.getKey());
				out.writeInt(poolIndex.get(c).intValue());
			}
		}

		if (dictionaries == null || dictionaries.isEmpty()) {
			out.writeInt(0);
		}
		else {
			TreeMap<String, Map<String, Object>> sortedDicts = new TreeMap<String, Map<String, Object>>(dictionaries);
			out.writeInt(sortedDicts.size());
			for (Map.Entry<String, Map<String, Object>> de : sortedDicts.entrySet()) {
				out.writeUTF(de.getKey());
				TreeMap<String, Object> sortedEntries = new TreeMap<String, Object>(de.getValue());
				out.writeInt(sortedEntries.size());
				for (Map.Entry<String, Object> kv : sortedEntries.entrySet()) {
					out.writeUTF(kv.getKey());
					writeValue(kv.getValue(), out);
				}
			}
		}
	}

	private static int collectCompiledST(CompiledST c,
										 IdentityHashMap<CompiledST, Integer> poolIndex,
										 List<CompiledST> pool,
										 int maxCodeSize) {
		if (poolIndex.containsKey(c)) {
			return maxCodeSize;
		}
		poolIndex.put(c, Integer.valueOf(pool.size()));
		pool.add(c);
		if (c.codeSize > maxCodeSize) {
			maxCodeSize = c.codeSize;
		}
		if (c.formalArguments != null) {
			for (FormalArgument fa : c.formalArguments.values()) {
				if (fa.compiledDefaultValue != null) {
					maxCodeSize = collectCompiledST(fa.compiledDefaultValue, poolIndex, pool, maxCodeSize);
				}
			}
		}
		if (c.implicitlyDefinedTemplates != null) {
			for (int i = 0; i < c.implicitlyDefinedTemplates.size(); i++) {
				maxCodeSize = collectCompiledST(c.implicitlyDefinedTemplates.get(i), poolIndex, pool, maxCodeSize);
			}
		}
		return maxCodeSize;
	}

	private static void writeCompiledST(CompiledST c,
										IdentityHashMap<CompiledST, Integer> poolIndex,
										DataOutputStream out) throws IOException {
		writeNullableUTF(c.name, out);
		writeNullableUTF(c.prefix, out);
		int flags = (c.hasFormalArgs ? 1 : 0)
			| (c.isRegion ? 2 : 0)
			| (c.isAnonSubtemplate ? 4 : 0);
		out.writeByte(flags);
		out.writeByte(c.regionDefType != null ? c.regionDefType.ordinal() : -1);
		out.writeInt(c.numberOfArgsWithDefaultValues);

		if (c.formalArguments == null) {
			out.writeInt(-1);
		}
		else {
			out.writeInt(c.formalArguments.size());
			for (FormalArgument fa : c.formalArguments.values()) {
				out.writeUTF(fa.name);
				out.writeInt(fa.index);
				if (fa.defaultValueToken != null) {
					out.writeBoolean(true);
					out.writeInt(fa.defaultValueToken.getType());
					writeNullableUTF(fa.defaultValueToken.getText(), out);
				}
				else {
					out.writeBoolean(false);
				}
				writeValue(fa.defaultValue, out);
				out.writeInt(fa.compiledDefaultValue != null
					? poolIndex.get(fa.compiledDefaultValue).intValue()
					: -1);
			}
		}

		if (c.strings == null) {
			out.writeInt(-1);
		}
		else {
			out.writeInt(c.strings.length);
			for (int i = 0; i < c.strings.length; i++) {
				writeNullableUTF(c.strings[i], out);
			}
		}

		out.writeInt(c.codeSize);
		if (c.codeSize > 0) {
			out.write(c.instrs, 0, c.codeSize);
		}
	}

	private static void writeNullableUTF(String s, DataOutputStream out) throws IOException {
		if (s == null) {
			out.writeInt(-1);
		}
		else {
			byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
			out.writeInt(bytes.length);
			if (bytes.length > 0) {
				out.write(bytes);
			}
		}
	}

	private static String readNullableUTF(DataInputStream dis, int[] budget) throws IOException {
		int len = requireRange(dis.readInt(), -1, MAX_UTF_BYTES, "utfLength");
		if (len < 0) {
			return null;
		}
		if (len == 0) {
			return "";
		}
		consumeBudget(budget, len, "utfLength");
		return new String(readBytesChunked(dis, len), StandardCharsets.UTF_8);
	}

	private static void writeValue(Object v, DataOutputStream out) throws IOException {
		if (v == null) {
			out.writeByte(VAL_NULL);
		}
		else if (v == STGroup.DICT_KEY) {
			out.writeByte(VAL_DICT_KEY);
		}
		else if (v instanceof Boolean) {
			out.writeByte(VAL_BOOLEAN);
			out.writeBoolean(((Boolean) v).booleanValue());
		}
		else if (v instanceof String) {
			out.writeByte(VAL_STRING);
			writeNullableUTF((String) v, out);
		}
		else if (v instanceof List && ((List<?>) v).isEmpty()) {
			out.writeByte(VAL_EMPTY_LIST);
		}
		else {
			throw new IOException("Unsupported ST4 default/dictionary value type: " + v.getClass().getName());
		}
	}

	private static Object readValue(DataInputStream dis, int[] budget) throws IOException {
		byte tag = dis.readByte();
		switch (tag) {
			case VAL_NULL:
				return null;
			case VAL_BOOLEAN:
				return Boolean.valueOf(dis.readBoolean());
			case VAL_STRING:
				return readNullableUTF(dis, budget);
			case VAL_EMPTY_LIST:
				return Collections.emptyList();
			case VAL_DICT_KEY:
				return STGroup.DICT_KEY;
			default:
				throw new IOException("Unknown ST4 binary value tag: " + tag);
		}
	}
}
