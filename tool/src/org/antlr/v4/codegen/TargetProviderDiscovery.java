/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Fail-closed {@link TargetProvider} SPI discovery helper extracted from
 * {@link CodeGenerator} to avoid loading {@link ServiceLoader}, JDK streams,
 * and {@code jimage} module readers on standard non-modular CLI classpath runs
 * where built-in {@link JavaTargetProvider} is the sole registered provider.
 */
final class TargetProviderDiscovery {
	static final String SERVICE_RESOURCE = "META-INF/services/org.antlr.v4.codegen.TargetProvider";
	static final String BUILTIN_PROVIDER_CLASS = "org.antlr.v4.codegen.target.JavaTargetProvider";
	static final int MAX_FAST_CLASSPATH_ENTRIES = 16;
	private static final int MAX_SPI_OR_MANIFEST_BYTES = 65536;
	private static final int MAX_CONSECUTIVE_SPI_ERRORS = 64;

	private TargetProviderDiscovery() {
	}

	static Map<String, WeakReference<Class<? extends TargetProvider>>> discover(@Nullable ClassLoader cl) {
		Map<String, WeakReference<Class<? extends TargetProvider>>> fast = tryDiscoverBuiltInOnly(cl);
		if (fast != null) {
			return fast;
		}
		return ServiceLoaderFallback.discover(cl);
	}

	@Nullable
	static Map<String, WeakReference<Class<? extends TargetProvider>>> tryDiscoverBuiltInOnly(@Nullable ClassLoader cl) {
		if (!isStandardNonModularAppLoader(cl)) {
			return null;
		}
		String classpath = System.getProperty("java.class.path");
		return tryScanClasspathForBuiltInOnly(classpath);
	}

	@Nullable
	static Map<String, WeakReference<Class<? extends TargetProvider>>> tryScanClasspathForBuiltInOnly(
			@Nullable String classpath)
	{
		if (classpath == null || classpath.isEmpty()) {
			return null;
		}
		List<String> entries = splitClasspath(classpath, File.pathSeparatorChar);
		if (entries == null || entries.isEmpty()) {
			return null;
		}
		boolean foundBuiltIn = false;
		byte[] buf = new byte[4096];
		for (int i = 0, n = entries.size(); i < n; i++) {
			String entry = entries.get(i);
			if (entry.indexOf('*') >= 0) {
				return null;
			}
			File f = new File(entry);
			try {
				if (!f.exists() || !f.canRead()) {
					return null;
				}
				int status;
				if (f.isDirectory()) {
					status = inspectDirectoryEntry(f, buf);
				}
				else if (f.isFile()) {
					status = inspectArchiveEntry(f, buf);
				}
				else {
					return null;
				}
				if (status < 0) {
					return null;
				}
				if (status > 0) {
					foundBuiltIn = true;
				}
			}
			catch (IOException | SecurityException ignored) {
				return null;
			}
		}
		if (!foundBuiltIn) {
			return null;
		}
		return Collections.<String, WeakReference<Class<? extends TargetProvider>>>singletonMap(
			CodeGenerator.DEFAULT_LANGUAGE,
			new WeakReference<Class<? extends TargetProvider>>(JavaTargetProvider.class));
	}

	private static boolean isStandardNonModularAppLoader(@Nullable ClassLoader cl) {
		if (cl == null) {
			return false;
		}
		try {
			if (cl != ClassLoader.getSystemClassLoader() || cl != CodeGenerator.class.getClassLoader()) {
				return false;
			}
		}
		catch (SecurityException ignored) {
			return false;
		}
		String loaderName = cl.getClass().getName();
		if (!"sun.misc.Launcher$AppClassLoader".equals(loaderName)
				&& !"jdk.internal.loader.ClassLoaders$AppClassLoader".equals(loaderName)) {
			return false;
		}
		// Reject JDK 8 extension dirs and any module/bootclasspath override so SPI can never be bypassed.
		if (System.getProperty("java.ext.dirs") != null
				|| isSet("jdk.module.path")
				|| isSet("jdk.module.upgrade.path")
				|| isSet("jdk.boot.class.path.append")) {
			return false;
		}
		return !isNamedModule(CodeGenerator.class);
	}

	private static boolean isSet(String prop) {
		String val = System.getProperty(prop);
		return val != null && !val.isEmpty();
	}

	private static boolean isNamedModule(Class<?> cls) {
		if ("1.8".equals(System.getProperty("java.specification.version"))) {
			return false;
		}
		try {
			Method getModule = Class.class.getMethod("getModule");
			Object module = getModule.invoke(cls);
			if (module == null) {
				return false;
			}
			Method isNamed = module.getClass().getMethod("isNamed");
			return Boolean.TRUE.equals(isNamed.invoke(module));
		}
		catch (ReflectiveOperationException | RuntimeException ex) {
			// Fail closed if module state cannot be determined cleanly.
			return true;
		}
	}

	@Nullable
	private static List<String> splitClasspath(String classpath, char sep) {
		List<String> out = new ArrayList<String>(4);
		int len = classpath.length();
		int start = 0;
		for (int i = 0; i <= len; i++) {
			if (i == len || classpath.charAt(i) == sep) {
				if (i == start) {
					return null;
				}
				if (out.size() >= MAX_FAST_CLASSPATH_ENTRIES) {
					return null;
				}
				out.add(classpath.substring(start, i));
				start = i + 1;
			}
		}
		return out;
	}

	/**
	 * Returns {@code 0} if no service file exists, {@code 1} if only the built-in
	 * {@link JavaTargetProvider} is listed, or {@code -1} to fail closed.
	 */
	private static int inspectDirectoryEntry(File dir, byte[] buf) throws IOException {
		File svc = new File(dir, SERVICE_RESOURCE);
		if (!svc.exists()) {
			return 0;
		}
		if (!svc.isFile() || svc.length() > MAX_SPI_OR_MANIFEST_BYTES) {
			return -1;
		}
		try (InputStream in = new FileInputStream(svc)) {
			byte[] data = readBounded(in, buf);
			return data == null ? -1 : parseServiceFile(data);
		}
	}

	/**
	 * Returns {@code 0} if no service entry exists and manifest has no
	 * {@code Class-Path}, {@code 1} if only the built-in provider is listed,
	 * or {@code -1} to fail closed.
	 */
	private static int inspectArchiveEntry(File jarFile, byte[] buf) throws IOException {
		try (ZipFile zf = new ZipFile(jarFile)) {
			ZipEntry manifest = zf.getEntry("META-INF/MANIFEST.MF");
			if (manifest != null) {
				try (InputStream min = zf.getInputStream(manifest)) {
					byte[] mdata = readBounded(min, buf);
					if (mdata == null || hasManifestClassPathHeader(mdata)) {
						return -1;
					}
				}
			}
			ZipEntry svc = zf.getEntry(SERVICE_RESOURCE);
			if (svc == null) {
				return 0;
			}
			try (InputStream sin = zf.getInputStream(svc)) {
				byte[] sdata = readBounded(sin, buf);
				return sdata == null ? -1 : parseServiceFile(sdata);
			}
		}
	}

	@Nullable
	private static byte[] readBounded(InputStream in, byte[] buf) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(256);
		int total = 0;
		int r;
		while ((r = in.read(buf)) >= 0) {
			total += r;
			if (total > MAX_SPI_OR_MANIFEST_BYTES) {
				return null;
			}
			out.write(buf, 0, r);
		}
		return out.toByteArray();
	}

	static boolean hasManifestClassPathHeader(byte[] data) {
		int len = data.length;
		int pos = 0;
		while (pos < len) {
			int lineStart = pos;
			while (pos < len && data[pos] != '\n' && data[pos] != '\r') {
				pos++;
			}
			int lineLen = pos - lineStart;
			if (lineLen >= 11 && matchesClassPathPrefix(data, lineStart)) {
				return true;
			}
			while (pos < len && (data[pos] == '\n' || data[pos] == '\r')) {
				pos++;
			}
		}
		return false;
	}

	private static boolean matchesClassPathPrefix(byte[] data, int off) {
		// Case-insensitive ASCII match for "class-path:"
		return eqAsciiLower(data[off], 'c')
			&& eqAsciiLower(data[off + 1], 'l')
			&& eqAsciiLower(data[off + 2], 'a')
			&& eqAsciiLower(data[off + 3], 's')
			&& eqAsciiLower(data[off + 4], 's')
			&& data[off + 5] == '-'
			&& eqAsciiLower(data[off + 6], 'p')
			&& eqAsciiLower(data[off + 7], 'a')
			&& eqAsciiLower(data[off + 8], 't')
			&& eqAsciiLower(data[off + 9], 'h')
			&& data[off + 10] == ':';
	}

	private static boolean eqAsciiLower(byte b, char lower) {
		int c = b & 0xFF;
		if (c >= 'A' && c <= 'Z') {
			c += ('a' - 'A');
		}
		return c == lower;
	}

	static int parseServiceFile(byte[] data) {
		String text = new String(data, StandardCharsets.UTF_8);
		int len = text.length();
		int pos = 0;
		boolean foundBuiltIn = false;
		while (pos < len) {
			int nl = pos;
			while (nl < len && text.charAt(nl) != '\n' && text.charAt(nl) != '\r') {
				nl++;
			}
			int end = nl;
			int comment = text.indexOf('#', pos);
			if (comment >= 0 && comment < end) {
				end = comment;
			}
			int s = pos;
			while (s < end && text.charAt(s) <= ' ') {
				s++;
			}
			while (end > s && text.charAt(end - 1) <= ' ') {
				end--;
			}
			if (end > s) {
				String name = text.substring(s, end);
				if (!BUILTIN_PROVIDER_CLASS.equals(name)) {
					return -1;
				}
				foundBuiltIn = true;
			}
			pos = nl + 1;
		}
		return foundBuiltIn ? 1 : 0;
	}

	/**
	 * Isolated fallback holder so {@link ServiceLoader} is never referenced or
	 * loaded on the standard non-modular CLI fast path.
	 */
	private static final class ServiceLoaderFallback {
		static Map<String, WeakReference<Class<? extends TargetProvider>>> discover(@Nullable ClassLoader cl) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> providers =
				new LinkedHashMap<String, WeakReference<Class<? extends TargetProvider>>>();
			ServiceLoader<TargetProvider> loader = cl != null
				? ServiceLoader.load(TargetProvider.class, cl)
				: ServiceLoader.load(TargetProvider.class);
			Iterator<TargetProvider> it = loader.iterator();
			int consecutiveErrors = 0;
			while (consecutiveErrors < MAX_CONSECUTIVE_SPI_ERRORS) {
				try {
					if (!it.hasNext()) {
						break;
					}
					TargetProvider provider = it.next();
					consecutiveErrors = 0;
					CodeGenerator.registerProvider(providers, provider);
				}
				catch (ServiceConfigurationError | LinkageError | RuntimeException ignored) {
					consecutiveErrors++;
				}
			}
			return providers.isEmpty()
				? Collections.<String, WeakReference<Class<? extends TargetProvider>>>emptyMap()
				: Collections.unmodifiableMap(providers);
		}
	}
}
