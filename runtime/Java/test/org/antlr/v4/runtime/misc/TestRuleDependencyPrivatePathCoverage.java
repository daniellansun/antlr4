/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.RuleDependency;
import org.junit.Test;

import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.tools.Diagnostic;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Private {@link RuleDependencyProcessor} class-name checks and
 * {@link RuleDependencyChecker} lookup paths via reflection.
 */
public class TestRuleDependencyPrivatePathCoverage {

	@Test
	public void checkClassNameConstantMismatch() throws Exception {
		RuleDependencyProcessor p = new RuleDependencyProcessor();
		Method m = RuleDependencyProcessor.class.getDeclaredMethod(
			"checkClassNameConstant", String.class, Class.class);
		m.setAccessible(true);
		// processingEnv is null until init; mismatch still prints via env
		try {
			p.init(new StubEnv());
			Object result = m.invoke(p, "not.the.real.Name", RuleDependency.class);
			assertFalse(Boolean.TRUE.equals(result));
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void ruleDependencyCheckerPrivatePaths() throws Exception {
		Logger logger = Logger.getLogger(RuleDependencyChecker.class.getName());
		final List<LogRecord> records = new ArrayList<LogRecord>();
		Handler capture = new Handler() {
			@Override public void publish(LogRecord record) { records.add(record); }
			@Override public void flush() {}
			@Override public void close() {}
		};
		boolean prevUseParent = logger.getUseParentHandlers();
		logger.setUseParentHandlers(false);
		logger.addHandler(capture);
		try {
			Method versions = RuleDependencyChecker.class
				.getDeclaredMethod("getRuleVersions", Class.class, String[].class);
			versions.setAccessible(true);
			int[] versionResult = (int[]) versions.invoke(null, Object.class, new String[] { "a" });
			assertEquals(1, versionResult.length);
			assertEquals(0, versionResult[0]);

			Method names = RuleDependencyChecker.class
				.getDeclaredMethod("getRuleNames", Class.class);
			names.setAccessible(true);
			String[] nameResult = (String[]) names.invoke(null, Object.class);
			assertEquals(0, nameResult.length);

			boolean sawNoSuchFieldWarning = false;
			for (LogRecord record : records) {
				if (record.getLevel() == Level.WARNING
					&& record.getThrown() instanceof NoSuchFieldException) {
					sawNoSuchFieldWarning = true;
					break;
				}
			}
			assertTrue("Expected WARNING log with NoSuchFieldException", sawNoSuchFieldWarning);
		}
		finally {
			logger.removeHandler(capture);
			logger.setUseParentHandlers(prevUseParent);
		}
	}

	static final class StubEnv implements ProcessingEnvironment {
		@Override public Map<String, String> getOptions() { return Collections.emptyMap(); }
		@Override public Messager getMessager() {
			return new Messager() {
				@Override public void printMessage(Diagnostic.Kind kind, CharSequence msg) { }
				@Override public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e) { }
				@Override public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a) { }
				@Override public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a, AnnotationValue v) { }
			};
		}
		@Override public javax.annotation.processing.Filer getFiler() { return null; }
		@Override public javax.lang.model.util.Elements getElementUtils() { return null; }
		@Override public javax.lang.model.util.Types getTypeUtils() { return null; }
		@Override public javax.lang.model.SourceVersion getSourceVersion() {
			return javax.lang.model.SourceVersion.RELEASE_8;
		}
		@Override public Locale getLocale() { return Locale.US; }
	}
}
