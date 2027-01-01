/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Fail-closed {@link TargetProvider} SPI discovery helper extracted from
 * {@link CodeGenerator} to avoid loading {@link ServiceLoader} on standard
 * non-modular application-classloader runs where built-in
 * {@link JavaTargetProvider} is the sole registered provider.
 */
final class TargetProviderDiscovery {
	static final String SERVICE_RESOURCE = "META-INF/services/org.antlr.v4.codegen.TargetProvider";
	static final String BUILTIN_PROVIDER_CLASS = "org.antlr.v4.codegen.target.JavaTargetProvider";
	static final int MAX_SERVICE_RESOURCES = 64;
	static final int MAX_SPI_BYTES = 65536;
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
		return inspectServiceResources(cl);
	}

	@Nullable
	static Map<String, WeakReference<Class<? extends TargetProvider>>> inspectServiceResources(ClassLoader cl) {
		try {
			Enumeration<URL> urls = cl.getResources(SERVICE_RESOURCE);
			boolean foundBuiltIn = false;
			int resourceCount = 0;
			byte[] buf = new byte[512];
			while (urls.hasMoreElements()) {
				if (++resourceCount > MAX_SERVICE_RESOURCES) {
					return null;
				}
				int status = inspectServiceUrl(urls.nextElement(), buf);
				if (status < 0) {
					return null;
				}
				if (status > 0) {
					foundBuiltIn = true;
				}
			}
			if (!foundBuiltIn) {
				return null;
			}
			return Collections.<String, WeakReference<Class<? extends TargetProvider>>>singletonMap(
				CodeGenerator.DEFAULT_LANGUAGE,
				new WeakReference<Class<? extends TargetProvider>>(JavaTargetProvider.class));
		}
		catch (IOException | SecurityException ignored) {
			return null;
		}
	}

	static int inspectServiceUrl(URL url, byte[] buf) throws IOException {
		if (url == null) {
			return -1;
		}
		String proto = url.getProtocol();
		if (!"file".equals(proto) && !"jar".equals(proto)) {
			return -1;
		}
		URLConnection conn = url.openConnection();
		// Disable URLConnection caching so JarURLConnection closes its underlying
		// JarFile immediately on stream close instead of pinning handles in
		// JarFileFactory (which blocks temp-JAR deletion on Windows).
		conn.setUseCaches(false);
		try (InputStream in = conn.getInputStream()) {
			byte[] data = readBounded(in, buf);
			return data == null ? -1 : parseServiceFile(data);
		}
	}

	private static boolean isStandardNonModularAppLoader(@Nullable ClassLoader cl) {
		if (cl == null) {
			return false;
		}
		try {
			if (cl != ClassLoader.getSystemClassLoader() || cl != CodeGenerator.class.getClassLoader()) {
				return false;
			}
			if (!isStandardAppLoaderName(cl.getClass().getName())) {
				return false;
			}
			return !isSet("jdk.module.path")
				&& !isSet("jdk.module.upgrade.path")
				&& !isSet("jdk.module.main");
		}
		catch (SecurityException ignored) {
			return false;
		}
	}

	static boolean isStandardAppLoaderName(String loaderName) {
		return "sun.misc.Launcher$AppClassLoader".equals(loaderName)
			|| "jdk.internal.loader.ClassLoaders$AppClassLoader".equals(loaderName);
	}

	private static boolean isSet(String prop) {
		String val = System.getProperty(prop);
		return val != null && !val.isEmpty();
	}

	@Nullable
	private static byte[] readBounded(InputStream in, byte[] buf) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(128);
		int total = 0;
		int r;
		while ((r = in.read(buf)) >= 0) {
			total += r;
			if (total > MAX_SPI_BYTES) {
				return null;
			}
			out.write(buf, 0, r);
		}
		return out.toByteArray();
	}

	static int parseServiceFile(byte[] data) {
		String text = new String(data, StandardCharsets.UTF_8);
		int len = text.length();
		int pos = 0;
		boolean foundBuiltIn = false;
		while (pos < len) {
			int nl = findLineEnd(text, pos, len);
			String name = extractServiceEntry(text, pos, nl);
			if (name != null) {
				if (!BUILTIN_PROVIDER_CLASS.equals(name)) {
					return -1;
				}
				foundBuiltIn = true;
			}
			pos = nl + 1;
		}
		return foundBuiltIn ? 1 : 0;
	}

	private static int findLineEnd(String text, int start, int len) {
		int nl = start;
		while (nl < len && text.charAt(nl) != '\n' && text.charAt(nl) != '\r') {
			nl++;
		}
		return nl;
	}

	@Nullable
	private static String extractServiceEntry(String text, int start, int lineEnd) {
		int end = lineEnd;
		int comment = text.indexOf('#', start);
		if (comment >= 0 && comment < end) {
			end = comment;
		}
		int s = start;
		while (s < end && text.charAt(s) <= ' ') {
			s++;
		}
		while (end > s && text.charAt(end - 1) <= ' ') {
			end--;
		}
		return end > s ? text.substring(s, end) : null;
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
