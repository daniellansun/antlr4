/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.packaging;

import org.antlr.v4.runtime.RuntimeCoreTestSupport;
import org.apache.felix.framework.FrameworkFactory;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.Constants;
import org.osgi.framework.FrameworkEvent;
import org.osgi.framework.launch.Framework;
import org.osgi.framework.wiring.BundleCapability;
import org.osgi.framework.wiring.BundleRevision;
import org.osgi.framework.wiring.BundleWire;
import org.osgi.framework.wiring.BundleWiring;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Gate G2: Live embedded OSGi Core R7/R8 resolution integration tests using
 * Apache Felix 7.0.5 against the real packaged {@code antlr4-runtime} JAR.
 */
public class RuntimeOsgiResolutionIT {

	private static final String CONSUMER_IMPORTS =
		"org.antlr.v4.runtime;version=\"[4.13,5)\",org.antlr.v4.runtime.misc;version=\"[4.13,5)\"";

	private static final String FOREIGN_UPSTREAM_EXPORTS =
		"org.antlr.v4.runtime;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.atn;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.dfa;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.misc;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.tree;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.tree.pattern;version=\"4.13.2\","
		+ "org.antlr.v4.runtime.tree.xpath;version=\"4.13.2\"";

	@Test
	public void resolvesAndExecutesInMinimalSystemPackageFramework() throws Exception {
		try (FelixHarness felix = FelixHarness.start()) {
			BundleContext ctx = felix.context();
			File runtimeJar = RuntimePackagingManifestIT.resolveRuntimeJar();
			Bundle runtime = ctx.installBundle(runtimeJar.toURI().toString());
			runtime.start();

			assertEquals("antlr4-runtime must reach ACTIVE without javax.* or org.antlr.v4.gui",
				Bundle.ACTIVE, runtime.getState());

			// Verify zero required/wired javax.* or org.antlr.v4.gui imports in minimal environment
			BundleWiring wiring = runtime.adapt(BundleWiring.class);
			assertNotNull(wiring);
			List<BundleWire> wires = wiring.getRequiredWires(BundleRevision.PACKAGE_NAMESPACE);
			assertTrue("Expected zero wired package imports in minimal framework, got: " + wires, wires.isEmpty());

			// Verify Provide-Capability me.sunlan.antlr4.runtime carries exact typed OSGi Version
			List<BundleCapability> caps = wiring.getCapabilities("me.sunlan.antlr4.runtime");
			assertEquals("Expected me.sunlan.antlr4.runtime capability", 1, caps.size());
			assertEquals(runtime.getVersion(), caps.get(0).getAttributes().get("version"));

			// Install & start a real OSGi consumer bundle importing runtime + misc and requiring capability
			byte[] consumerJar = createBundleJar(
				"test.consumer.minimal", "1.0.0", null, CONSUMER_IMPORTS,
				"me.sunlan.antlr4.runtime;filter:=\"(version>=4.13.2)\"");
			Bundle consumer = ctx.installBundle("mem:consumer-minimal.jar", new ByteArrayInputStream(consumerJar));
			consumer.start();
			assertEquals("Consumer bundle must resolve uses:= and reach ACTIVE", Bundle.ACTIVE, consumer.getState());
			assertPackageWiredTo(consumer, "org.antlr.v4.runtime.misc", runtime);

			// Verify consumer and runtime share the exact same class space for core & merged annotation classes
			Class<?> intervalSetClass = consumer.loadClass("org.antlr.v4.runtime.misc.IntervalSet");
			assertSame(runtime.loadClass("org.antlr.v4.runtime.misc.IntervalSet"), intervalSetClass);
			Method ofMethod = intervalSetClass.getMethod("of", int.class, int.class);
			assertEquals("{1..5}", ofMethod.invoke(null, Integer.valueOf(1), Integer.valueOf(5)).toString());

			Class<?> charStreamsClass = consumer.loadClass("org.antlr.v4.runtime.CharStreams");
			Object stream = charStreamsClass.getMethod("fromString", String.class).invoke(null, "hello");
			assertEquals(Integer.valueOf(5), stream.getClass().getMethod("size").invoke(stream));

			assertSame(runtime.loadClass("org.antlr.v4.runtime.misc.NotNull"),
				consumer.loadClass("org.antlr.v4.runtime.misc.NotNull"));
			assertSame(runtime.loadClass("org.antlr.v4.runtime.misc.Nullable"),
				consumer.loadClass("org.antlr.v4.runtime.misc.Nullable"));
		}
	}

	@Test
	public void legacyAnnotationsBundleDoesNotSubstituteMiscExport() throws Exception {
		try (FelixHarness felix = FelixHarness.start()) {
			BundleContext ctx = felix.context();

			// Synthetic legacy 4-class annotations bundle exporting org.antlr.v4.runtime.misc;version="4.13.2"
			// (without mandatory javax.* imports so it resolves cleanly in the minimal framework)
			byte[] legacyJar = createBundleJar(
				"test.legacy.antlr4-annotations", "4.13.2.24",
				"org.antlr.v4.runtime.misc;version=\"4.13.2\"", null, null);
			Bundle legacy = ctx.installBundle("mem:legacy-annotations.jar", new ByteArrayInputStream(legacyJar));
			legacy.start();
			assertEquals("Legacy stub bundle must resolve and start first", Bundle.ACTIVE, legacy.getState());

			// Install & start antlr4-runtime; -noimport:=true prevents §3.8/§3.8.1 substitution
			Bundle runtime = ctx.installBundle(RuntimePackagingManifestIT.resolveRuntimeJar().toURI().toString());
			runtime.start();
			assertEquals(Bundle.ACTIVE, runtime.getState());

			BundleWiring runtimeWiring = runtime.adapt(BundleWiring.class);
			assertNotNull(runtimeWiring);
			for (BundleWire wire : runtimeWiring.getRequiredWires(BundleRevision.PACKAGE_NAMESPACE)) {
				assertFalse("antlr4-runtime must never wire org.antlr.v4.runtime.misc to legacy bundle",
					wire.getProvider().getBundle().equals(legacy));
			}

			boolean exportsMisc = false;
			for (BundleCapability cap : runtimeWiring.getCapabilities(BundleRevision.PACKAGE_NAMESPACE)) {
				if ("org.antlr.v4.runtime.misc".equals(cap.getAttributes().get(BundleRevision.PACKAGE_NAMESPACE))) {
					exportsMisc = true;
				}
			}
			assertTrue("antlr4-runtime must retain its own org.antlr.v4.runtime.misc export", exportsMisc);

			// Consumer importing runtime + misc must wire misc to antlr4-runtime via uses:= consistency
			byte[] consumerJar = createBundleJar(
				"test.consumer.coexist", "1.0.0", null, CONSUMER_IMPORTS, null);
			Bundle consumer = ctx.installBundle("mem:consumer-coexist.jar", new ByteArrayInputStream(consumerJar));
			consumer.start();
			assertEquals(Bundle.ACTIVE, consumer.getState());
			assertPackageWiredTo(consumer, "org.antlr.v4.runtime.misc", runtime);

			Class<?> intervalSetClass = consumer.loadClass("org.antlr.v4.runtime.misc.IntervalSet");
			assertSame(runtime.loadClass("org.antlr.v4.runtime.misc.IntervalSet"), intervalSetClass);
			Object set = intervalSetClass.getMethod("of", int.class).invoke(null, Integer.valueOf(42));
			assertEquals("42", set.toString());
			assertSame(runtime.loadClass("org.antlr.v4.runtime.misc.NotNull"),
				consumer.loadClass("org.antlr.v4.runtime.misc.NotNull"));
		}
	}

	@Test
	public void foreignUpstreamRuntimeBundleDoesNotCrossWireMeSunlanPackages() throws Exception {
		try (FelixHarness felix = FelixHarness.start()) {
			BundleContext ctx = felix.context();

			// Foreign bundle exporting all 7 overlapping upstream 4.13.2 packages first
			byte[] foreignJar = createBundleJar(
				"org.antlr.antlr4-runtime", "4.13.2", FOREIGN_UPSTREAM_EXPORTS, null, null);
			Bundle foreign = ctx.installBundle("mem:foreign-upstream-runtime.jar", new ByteArrayInputStream(foreignJar));
			foreign.start();
			assertEquals("Foreign runtime stub must start first", Bundle.ACTIVE, foreign.getState());

			Bundle runtime = ctx.installBundle(RuntimePackagingManifestIT.resolveRuntimeJar().toURI().toString());
			runtime.start();
			assertEquals(Bundle.ACTIVE, runtime.getState());

			BundleWiring runtimeWiring = runtime.adapt(BundleWiring.class);
			assertNotNull(runtimeWiring);
			for (BundleWire wire : runtimeWiring.getRequiredWires(BundleRevision.PACKAGE_NAMESPACE)) {
				assertFalse("me.sunlan.antlr4-runtime must never cross-wire to foreign org.antlr bundle",
					wire.getProvider().getBundle().equals(foreign));
			}

			// Verify me.sunlan runtime resolves its own unified class space cleanly across packages
			Class<?> metaClass = runtime.loadClass("org.antlr.v4.runtime.RuntimeMetaData");
			Class<?> atnClass = runtime.loadClass("org.antlr.v4.runtime.atn.ATN");
			assertSame("Cross-package class space must remain unified inside me.sunlan.antlr4-runtime",
				metaClass.getClassLoader(), atnClass.getClassLoader());
			Object version = metaClass.getMethod("getRuntimeVersion").invoke(null);
			assertNotNull(version);
			assertFalse(version.toString().isEmpty());
		}
	}

	private static void assertPackageWiredTo(Bundle consumer, String packageName, Bundle expectedProvider) {
		BundleWiring wiring = consumer.adapt(BundleWiring.class);
		assertNotNull(wiring);
		for (BundleWire wire : wiring.getRequiredWires(BundleRevision.PACKAGE_NAMESPACE)) {
			if (packageName.equals(wire.getCapability().getAttributes().get(BundleRevision.PACKAGE_NAMESPACE))) {
				assertEquals("Package " + packageName + " must wire to " + expectedProvider.getSymbolicName(),
					expectedProvider, wire.getProvider().getBundle());
				return;
			}
		}
		throw new AssertionError("Expected wire for package " + packageName + " on " + consumer.getSymbolicName());
	}

	private static byte[] createBundleJar(
			String symbolicName, String version, String exportPackage, String importPackage, String requireCapability)
			throws IOException {
		Manifest mf = new Manifest();
		Attributes attrs = mf.getMainAttributes();
		attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
		attrs.putValue("Bundle-ManifestVersion", "2");
		attrs.putValue("Bundle-SymbolicName", symbolicName);
		attrs.putValue("Bundle-Version", version);
		if (exportPackage != null) {
			attrs.putValue("Export-Package", exportPackage);
		}
		if (importPackage != null) {
			attrs.putValue("Import-Package", importPackage);
		}
		if (requireCapability != null) {
			attrs.putValue("Require-Capability", requireCapability);
		}

		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try (JarOutputStream jos = new JarOutputStream(baos, mf)) {
			jos.finish();
		}
		return baos.toByteArray();
	}

	private static final class FelixHarness implements AutoCloseable {
		private final Framework framework;
		private final Path storageDir;

		private FelixHarness(Framework framework, Path storageDir) {
			this.framework = framework;
			this.storageDir = storageDir;
		}

		static FelixHarness start() throws Exception {
			Path storageDir = Files.createTempDirectory("felix-osgi-it");
			Framework framework = null;
			try {
				Map<String, String> config = new HashMap<String, String>();
				config.put(Constants.FRAMEWORK_STORAGE, storageDir.toAbsolutePath().toString());
				config.put(Constants.FRAMEWORK_STORAGE_CLEAN, Constants.FRAMEWORK_STORAGE_CLEAN_ONFIRSTINIT);
				// Minimal framework exports ONLY org.osgi.framework — intentionally omits all javax.* compiler packages
				config.put(Constants.FRAMEWORK_SYSTEMPACKAGES, "org.osgi.framework;version=\"1.10.0\"");
				config.put(Constants.FRAMEWORK_SYSTEMCAPABILITIES,
					"osgi.ee; osgi.ee=\"JavaSE\"; version:List<Version>=\"1.8\"");

				framework = new FrameworkFactory().newFramework(config);
				framework.init();
				framework.start();
				return new FelixHarness(framework, storageDir);
			}
			catch (Exception | Error ex) {
				try {
					if (framework != null) {
						framework.stop();
						framework.waitForStop(10000L);
					}
				}
				finally {
					RuntimeCoreTestSupport.deleteRecursively(storageDir);
				}
				throw ex;
			}
		}

		BundleContext context() {
			return framework.getBundleContext();
		}

		@Override
		public void close() throws IOException, BundleException {
			try {
				framework.stop();
				FrameworkEvent event = framework.waitForStop(10000L);
				assertEquals("Felix framework must stop cleanly within timeout",
					FrameworkEvent.STOPPED, event.getType());
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted waiting for Felix framework shutdown", ex);
			}
			finally {
				RuntimeCoreTestSupport.deleteRecursively(storageDir);
			}
		}
	}
}
