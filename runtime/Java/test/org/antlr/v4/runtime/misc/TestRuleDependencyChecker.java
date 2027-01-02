/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleDependencies;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.RuntimeCoreTestSupport.LogCheckAction;
import org.antlr.v4.runtime.RuntimeCoreTestSupport.StubRecognizer;
import org.antlr.v4.runtime.TokenStream;
import org.junit.Test;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.AnnotatedElement;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.assertThrowsContaining;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.invokeStatic;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.newInstance;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.withQuietLogger;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Runtime reflection validation tests for {@link RuleDependencyChecker},
 * including version mismatches, nested classes, bounds checks, and captured JUL warnings.
 */
public class TestRuleDependencyChecker {
	private static final String CHECKER_LOG = RuleDependencyChecker.class.getName();

	@Test
	public void validAndCachedDependencies() throws Exception {
		withQuietLogger(CHECKER_LOG, new LogCheckAction() {
			@Override
			public void run(List<LogRecord> records) throws Exception {
				RuleDependencyChecker.checkDependencies(PlainClass.class);
				RuleDependencyChecker.checkDependencies(PlainClass.class);
				assertTrue(RuleDependencyChecker.getDependencies(PlainClass.class).isEmpty());
				assertTrue(RuleDependencyChecker.getDependencies(SampleAnnotation.class).isEmpty());

				List<Tuple2<RuleDependency, AnnotatedElement>> fmDeps =
					RuleDependencyChecker.getDependencies(DependentClass.class);
				assertEquals(3, fmDeps.size());
				List<Tuple2<RuleDependency, AnnotatedElement>> tcDeps =
					RuleDependencyChecker.getDependencies(TypeAndCtorDependent.class);
				assertEquals(2, tcDeps.size());

				RuleDependencyChecker.checkDependencies(CompatibleDependent.class);
				RuleDependencyChecker.checkDependencies(CompatibleDependent.class);
				RuleDependencyChecker.checkDependencies(OuterWithNested.class);
				RuleDependencyChecker.checkDependencies(SelfCheckedRecognizer.class);
				RuleDependencyChecker.checkDependencies(SelfCheckedRecognizer.class);
				RuleDependencyChecker.checkDependencies(OuterHolder.InnerRec.class);
				RuleDependencyChecker.checkDependencies(OuterHolder.class);
				RuleDependencyChecker.checkDependencies(MixedRecognizers.class);

				assertNotNull(newInstance(RuleDependencyChecker.class, new Class<?>[0]));
			}
		});
	}

	@Test
	public void mismatchesUnknownRulesAndNestedRetries() throws Exception {
		withQuietLogger(CHECKER_LOG, new LogCheckAction() {
			@Override
			public void run(List<LogRecord> records) {
				final Class<?>[] failing = {
					MismatchedDependent.class,
					UnknownRuleDependent.class,
					SecondRecognizerMismatch.class,
					OuterThenBadNested.class,
					OuterThenBadNested.class
				};
				for (final Class<?> cls : failing) {
					assertThrows(IllegalStateException.class, () -> RuleDependencyChecker.checkDependencies(cls));
				}
			}
		});
	}

	@Test
	public void warningsForMissingRuleNamesOddAndBoundsFields() throws Exception {
		withQuietLogger(CHECKER_LOG, new LogCheckAction() {
			@Override
			public void run(List<LogRecord> records) throws Exception {
				assertThrows(IllegalStateException.class, () -> RuleDependencyChecker.checkDependencies(DependentOnNoNames.class));
				assertTrue(hasLog(records, Level.WARNING, NoSuchFieldException.class));

				records.clear();
				RuleDependencyChecker.checkDependencies(DependentOnOddRecognizer.class);
				assertTrue(hasLog(records, Level.WARNING, null));

				records.clear();
				assertThrowsContaining(IllegalStateException.class, "unknown rule -1@1", () -> RuleDependencyChecker.checkDependencies(NegativeRuleDependent.class));
				assertThrowsContaining(IllegalStateException.class, "unknown rule 5@1", () -> RuleDependencyChecker.checkDependencies(OobRuleDependent.class));
				boolean sawNeg = false;
				boolean sawPos = false;
				for (LogRecord r : records) {
					if (r.getLevel() == Level.WARNING && r.getMessage() != null
							&& r.getMessage().contains("out of bounds")
							&& r.getParameters() != null && r.getParameters().length > 0) {
						int idx = ((Integer) r.getParameters()[0]).intValue();
						if (idx < 0) sawNeg = true;
						if (idx > 0) sawPos = true;
					}
				}
				assertTrue("Expected negative RULE_* warning", sawNeg);
				assertTrue("Expected out-of-bounds RULE_* warning", sawPos);

				// Private getRuleVersions & getRuleNames on Object.class
				records.clear();
				int[] versions = invokeStatic(RuleDependencyChecker.class, "getRuleVersions",
					new Class<?>[] { Class.class, String[].class }, Object.class, new String[] { "a" });
				assertEquals(1, versions.length);
				assertEquals(0, versions[0]);
				String[] names = invokeStatic(RuleDependencyChecker.class, "getRuleNames",
					new Class<?>[] { Class.class }, Object.class);
				assertEquals(0, names.length);
				assertTrue(hasLog(records, Level.WARNING, NoSuchFieldException.class));

				// Private checkDependencies(List, Class) skips entries whose recognizer is not assignable to recognizerClass (L112-113)
				List<Tuple2<RuleDependency, AnnotatedElement>> deps =
					RuleDependencyChecker.getDependencies(CompatibleDependent.class);
				invokeStatic(RuleDependencyChecker.class, "checkDependencies",
					new Class<?>[] { List.class, Class.class }, deps, OddRecognizer.class);
			}
		});
	}

	private static boolean hasLog(List<LogRecord> records, Level level, Class<?> thrownType) {
		for (LogRecord r : records) {
			if (level != null && r.getLevel() != level) continue;
			if (thrownType != null && !thrownType.isInstance(r.getThrown())) continue;
			return true;
		}
		return false;
	}

	@Retention(RetentionPolicy.RUNTIME)
	@interface SampleAnnotation {
	}

	static class PlainClass {
		int x;
		void m() {}
	}

	public static class FakeRecognizer extends StubRecognizer {
		public static final String[] ruleNames = { "a", "b" };
		public static final int RULE_a = 0;
		public static final int RULE_b = 1;
		public FakeRecognizer() { super("Fake.g4", ruleNames); }
		@RuleVersion(1) public void a() {}
		@RuleVersion(0) public void b() {}
	}

	public static class OddRecognizer extends StubRecognizer {
		public static final String[] ruleNames = { "a", "b", "c" };
		public static final int RULE_a = 0, RULE_b = 1, RULE_c = 2, RULE_Bad = 9, RULE_ = 8, RULE_missing = 2, RULE_oob = 50;
		public OddRecognizer() { super("Odd.g4", ruleNames); }
		@RuleVersion(1) public void a() {}
		@RuleVersion(0) public void b() {}
		public void c() {}
		public void missing() {}
	}

	public static class NoNamesRecognizer extends StubRecognizer {
		public static final int RULE_a = 0;
		public NoNamesRecognizer() { super("NoNames.g4", "a"); }
		@RuleVersion(0) public void a() {}
	}

	public abstract static class BoundsRecognizer extends Parser {
		public static final String[] ruleNames = { "alpha" };
		public static final int RULE_alpha = 0, RULE_neg = -1, RULE_oob = 99, RULE_ = 0, RULE_Upper = 0;
		BoundsRecognizer(TokenStream input) { super(input); }
		@RuleVersion(1) public void alpha() {}
	}

	@RuleDependency(recognizer = SelfCheckedRecognizer.class, rule = 0, version = 1)
	public static class SelfCheckedRecognizer extends StubRecognizer {
		public static final String[] ruleNames = { "a" };
		public static final int RULE_a = 0;
		public int notStatic;
		public SelfCheckedRecognizer() { super("Self.g4", ruleNames); }
		@RuleVersion(1) public void a() {}
	}

	static class OuterHolder {
		@RuleDependency(recognizer = InnerRec.class, rule = 0, version = 0)
		public static class InnerRec extends StubRecognizer {
			public static final String[] ruleNames = { "a" };
			public static final int RULE_a = 0;
			public InnerRec() { super("Inner.g4", ruleNames); }
			@RuleVersion(0) public void a() {}
		}
	}

	static class DependentClass {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1) public int field;
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 1, version = 0) public void method() {}
		@RuleDependencies({ @RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1) }) public int multi;
	}

	@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1)
	static class TypeAndCtorDependent {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 1, version = 0) public TypeAndCtorDependent() {}
	}

	static class CompatibleDependent {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1) public int ok;
	}

	static class MismatchedDependent {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 0) public int bad;
	}

	static class UnknownRuleDependent {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 99, version = 0) public int bad;
	}

	static class OuterWithNested {
		static class Nested {
			@RuleDependency(recognizer = FakeRecognizer.class, rule = 1, version = 0) int ok;
		}
	}

	static class OuterThenBadNested {
		static class BadNested {
			@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 0) int bad;
		}
	}

	static class DependentOnNoNames {
		@RuleDependency(recognizer = NoNamesRecognizer.class, rule = 0, version = 0) int x;
	}

	static class DependentOnOddRecognizer {
		@RuleDependency(recognizer = OddRecognizer.class, rule = 0, version = 1) int ok;
	}

	@RuleDependency(recognizer = BoundsRecognizer.class, rule = -1, version = 1)
	static class NegativeRuleDependent {
	}

	@RuleDependency(recognizer = BoundsRecognizer.class, rule = 5, version = 1)
	static class OobRuleDependent {
	}

	static class SecondRecognizerMismatch {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1) int left;
		@RuleDependency(recognizer = OddRecognizer.class, rule = 0, version = 99) int right;
	}

	static class MixedRecognizers {
		@RuleDependency(recognizer = FakeRecognizer.class, rule = 0, version = 1) int left;
		@RuleDependency(recognizer = OddRecognizer.class, rule = 0, version = 1) int right;
	}
}
