/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.codegen.model.OutputModelObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies that GraalVM Native Image {@code reflect-config.json} stays free of
 * deleted-class drift and covers every template-rendered
 * {@link OutputModelObject} subclass and ST4-referenced model inner type under
 * {@code org.antlr.v4.codegen.model}.
 */
public class TestNativeImageReflectConfig {

	private static final String REFLECT_CONFIG_RESOURCE =
		"/META-INF/native-image/me.sunlan/antlr4/reflect-config.json";
	private static final String MODEL_PACKAGE_PREFIX = "org.antlr.v4.codegen.model.";
	private static final String MODEL_PATH_PREFIX = "org/antlr/v4/codegen/model/";

	/** Non-template marker/helper OutputModelObject subclasses intentionally omitted from ST4 reflection metadata. */
	private static final Set<String> NON_TEMPLATE_EXCLUSIONS =
		Collections.singleton("org.antlr.v4.codegen.model.dbg");

	private static final Pattern OBJECT_PATTERN = Pattern.compile("\\{([^{}]*)\\}");
	private static final Pattern PAIR_PATTERN =
		Pattern.compile("\"([^\"]+)\"\\s*:\\s*(?:\"([^\"]*)\"|(true|false))");

	private static final class ReflectEntry {
		final String name;
		final boolean allPublicFields;
		final boolean allPublicMethods;

		ReflectEntry(String name, boolean allPublicFields, boolean allPublicMethods) {
			this.name = name;
			this.allPublicFields = allPublicFields;
			this.allPublicMethods = allPublicMethods;
		}
	}

	@Test
	public void everyRegisteredClassExistsAndNoDeletedClassesRemain() throws Exception {
		Map<String, ReflectEntry> entries = loadReflectConfig();
		assertTrue("Expected > 100 reflect-config.json entries, found " + entries.size(), entries.size() > 100);

		ClassLoader loader = OutputModelObject.class.getClassLoader();
		List<String> missing = new ArrayList<String>();
		for (String className : entries.keySet()) {
			try {
				Class.forName(className, false, loader);
			}
			catch (ClassNotFoundException ex) {
				missing.add(className);
			}
		}
		if (!missing.isEmpty()) {
			fail("reflect-config.json references nonexistent class(es): " + missing);
		}

		ReflectEntry maskCase = entries.get("org.antlr.v4.codegen.model.DirectLL2Switch$MaskCase");
		assertNotNull("DirectLL2Switch$MaskCase must be registered in reflect-config.json", maskCase);
		assertTrue("DirectLL2Switch$MaskCase must enable allPublicFields", maskCase.allPublicFields);
		assertTrue("DirectLL2Switch$MaskCase must enable allPublicMethods", maskCase.allPublicMethods);

		assertNull("Deleted StarBlock$PrecMaskCase must not be registered",
			entries.get("org.antlr.v4.codegen.model.StarBlock$PrecMaskCase"));
		assertNull("Deleted StarBlock$PrecLl2Arm must not be registered",
			entries.get("org.antlr.v4.codegen.model.StarBlock$PrecLl2Arm"));
	}

	@Test
	public void allTemplateRenderedModelClassesAndInnerTypesAreRegistered() throws Exception {
		Map<String, ReflectEntry> entries = loadReflectConfig();
		ClassLoader loader = OutputModelObject.class.getClassLoader();
		Set<String> discoveredNames = discoverModelClasses();
		assertTrue("Expected >= 100 classes under org.antlr.v4.codegen.model, found " + discoveredNames.size(),
			discoveredNames.size() >= 100);

		Set<Class<?>> required = new HashSet<Class<?>>();
		Queue<Class<?>> worklist = new ArrayDeque<Class<?>>();

		for (String className : discoveredNames) {
			Class<?> cls = Class.forName(className, false, loader);
			if (!isEligibleTemplateModelClass(cls)) {
				continue;
			}
			if (OutputModelObject.class.isAssignableFrom(cls) && !NON_TEMPLATE_EXCLUSIONS.contains(className)) {
				if (required.add(cls)) {
					worklist.add(cls);
				}
			}
		}

		// Transitively collect public static non-enum inner classes declared on or referenced by
		// public fields/methods of template-rendered model classes within org.antlr.v4.codegen.model.
		while (!worklist.isEmpty()) {
			Class<?> current = worklist.poll();
			for (Class<?> nested : current.getDeclaredClasses()) {
				if (Modifier.isStatic(nested.getModifiers())
					&& isEligibleTemplateModelClass(nested)
					&& nested.getName().startsWith(MODEL_PACKAGE_PREFIX)
					&& !NON_TEMPLATE_EXCLUSIONS.contains(nested.getName()))
				{
					if (required.add(nested)) {
						worklist.add(nested);
					}
				}
			}
			for (Field field : current.getFields()) {
				collectReferencedModelTypes(field.getGenericType(), required, worklist);
			}
			for (Method method : current.getMethods()) {
				if (method.getDeclaringClass() != Object.class) {
					collectReferencedModelTypes(method.getGenericReturnType(), required, worklist);
				}
			}
		}

		assertTrue("Expected >= 100 required template model classes, found " + required.size(),
			required.size() >= 100);

		Set<String> missing = new TreeSet<String>();
		Set<String> incompleteFlags = new TreeSet<String>();
		for (Class<?> cls : required) {
			String name = cls.getName();
			ReflectEntry entry = entries.get(name);
			if (entry == null) {
				missing.add(name);
			}
			else if (!entry.allPublicFields || !entry.allPublicMethods) {
				incompleteFlags.add(name);
			}
		}

		if (!missing.isEmpty() || !incompleteFlags.isEmpty()) {
			fail("reflect-config.json model coverage gap — missing: " + missing
				+ ", missing allPublicFields/allPublicMethods: " + incompleteFlags);
		}
	}

	private static boolean isEligibleTemplateModelClass(Class<?> cls) {
		return Modifier.isPublic(cls.getModifiers())
			&& !cls.isInterface()
			&& !cls.isEnum()
			&& !cls.isAnnotation()
			&& !cls.isAnonymousClass()
			&& !cls.isLocalClass()
			&& !cls.isSynthetic();
	}

	private static void collectReferencedModelTypes(Type type, Set<Class<?>> required, Queue<Class<?>> worklist) {
		if (type instanceof Class<?>) {
			Class<?> cls = (Class<?>) type;
			while (cls.isArray()) {
				cls = cls.getComponentType();
			}
			if (cls.getName().startsWith(MODEL_PACKAGE_PREFIX)
				&& isEligibleTemplateModelClass(cls)
				&& !NON_TEMPLATE_EXCLUSIONS.contains(cls.getName()))
			{
				if (required.add(cls)) {
					worklist.add(cls);
				}
			}
		}
		else if (type instanceof ParameterizedType) {
			ParameterizedType pt = (ParameterizedType) type;
			collectReferencedModelTypes(pt.getRawType(), required, worklist);
			for (Type arg : pt.getActualTypeArguments()) {
				collectReferencedModelTypes(arg, required, worklist);
			}
		}
		else if (type instanceof GenericArrayType) {
			collectReferencedModelTypes(((GenericArrayType) type).getGenericComponentType(), required, worklist);
		}
		else if (type instanceof WildcardType) {
			WildcardType wt = (WildcardType) type;
			for (Type bound : wt.getUpperBounds()) {
				collectReferencedModelTypes(bound, required, worklist);
			}
			for (Type bound : wt.getLowerBounds()) {
				collectReferencedModelTypes(bound, required, worklist);
			}
		}
	}

	private static Set<String> discoverModelClasses() throws Exception {
		URL codeSource = OutputModelObject.class.getProtectionDomain().getCodeSource().getLocation();
		assertNotNull("Unable to locate code source for OutputModelObject", codeSource);
		File location = new File(codeSource.toURI());
		Set<String> classNames = new TreeSet<String>();
		if (location.isDirectory()) {
			File modelDir = new File(location, MODEL_PATH_PREFIX);
			assertTrue("Expected compiled model directory: " + modelDir.getAbsolutePath(), modelDir.isDirectory());
			collectClassesFromDirectory(location, modelDir, classNames);
		}
		else {
			assertTrue("Expected compiled model JAR: " + location.getAbsolutePath(), location.isFile());
			try (JarFile jar = new JarFile(location)) {
				Enumeration<JarEntry> entries = jar.entries();
				while (entries.hasMoreElements()) {
					String name = entries.nextElement().getName();
					if (name.startsWith(MODEL_PATH_PREFIX) && name.endsWith(".class")) {
						classNames.add(name.substring(0, name.length() - 6).replace('/', '.'));
					}
				}
			}
		}
		return classNames;
	}

	private static void collectClassesFromDirectory(File root, File dir, Set<String> out) {
		File[] children = dir.listFiles();
		if (children == null) {
			return;
		}
		for (File child : children) {
			if (child.isDirectory()) {
				collectClassesFromDirectory(root, child, out);
			}
			else if (child.getName().endsWith(".class")) {
				String rel = root.toPath().relativize(child.toPath()).toString().replace('\\', '/');
				out.add(rel.substring(0, rel.length() - 6).replace('/', '.'));
			}
		}
	}

	private static Map<String, ReflectEntry> loadReflectConfig() throws IOException {
		String json;
		try (InputStream is = TestNativeImageReflectConfig.class.getResourceAsStream(REFLECT_CONFIG_RESOURCE)) {
			assertNotNull("Missing classpath resource: " + REFLECT_CONFIG_RESOURCE, is);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = is.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
			json = new String(out.toByteArray(), StandardCharsets.UTF_8);
		}

		String trimmed = json.trim();
		assertTrue("reflect-config.json must be a JSON array", trimmed.startsWith("[") && trimmed.endsWith("]"));

		Map<String, ReflectEntry> entries = new LinkedHashMap<String, ReflectEntry>();
		Matcher objMatcher = OBJECT_PATTERN.matcher(trimmed);
		while (objMatcher.find()) {
			String body = objMatcher.group(1);
			String name = null;
			boolean allPublicFields = false;
			boolean allPublicMethods = false;
			Matcher pairMatcher = PAIR_PATTERN.matcher(body);
			while (pairMatcher.find()) {
				String key = pairMatcher.group(1);
				String strVal = pairMatcher.group(2);
				String boolVal = pairMatcher.group(3);
				if ("name".equals(key)) {
					name = strVal;
				}
				else if ("allPublicFields".equals(key)) {
					allPublicFields = "true".equals(boolVal);
				}
				else if ("allPublicMethods".equals(key)) {
					allPublicMethods = "true".equals(boolVal);
				}
			}
			assertNotNull("reflect-config.json object missing \"name\": " + body, name);
			assertFalse("reflect-config.json entry has empty \"name\"", name.trim().isEmpty());
			assertNull("Duplicate reflect-config.json entry for " + name,
				entries.put(name, new ReflectEntry(name, allPublicFields, allPublicMethods)));
		}
		return entries;
	}
}
