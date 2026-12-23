/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

/**
 * Regression tests for {@code baseContext} alt-label completion and cross-rule
 * label type/attribute validation (tunnelvisionlabs/antlr4#44 and #48).
 */
public class TestBaseContextSemanticChecks extends BaseTest {

	// https://github.com/tunnelvisionlabs/antlr4/issues/44
	@Test
	public void testAltLabelCompletionBaseLabeledDerivedUnlabeled() {
		String grammar =
			"grammar T;\n" +
			"expression\n" +
			"  : ID # alt1\n" +
			"  ;\n" +
			"\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID\n" +
			"  ;\n" +
			"\n" +
			"ID : [a-z]+;\n";

		String expected =
			"error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP.code + "): T.g4:6:0: rule 'expression2': must label all alternatives in rules with the same base context, or none\n";

		testErrors(new String[] { grammar, expected }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/44 (left-recursive base rule)
	@Test
	public void testAltLabelCompletionLeftRecursiveBaseLabeledDerivedUnlabeled() {
		String grammar =
			"grammar T;\n" +
			"expression\n" +
			"  : ID # alt1\n" +
			"  | expression '+' expression # alt2\n" +
			"  ;\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID\n" +
			"  ;\n" +
			"ID : [a-z]+;\n";

		String expected =
			"error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP.code + "): T.g4:6:0: rule 'expression2': must label all alternatives in rules with the same base context, or none\n";

		testErrors(new String[] { grammar, expected }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/44 (left-recursive derived rule)
	@Test
	public void testAltLabelCompletionBaseUnlabeledLeftRecursiveDerivedLabeled() {
		String grammar =
			"grammar T;\n" +
			"expression\n" +
			"  : ID\n" +
			"  | NUMBER\n" +
			"  ;\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID # alt1\n" +
			"  | expression2 '+' expression2 # alt2\n" +
			"  ;\n" +
			"ID : [a-z]+;\n" +
			"NUMBER : [0-9]+;\n";

		String expected =
			"error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP.code + "): T.g4:2:0: rule 'expression': must label all alternatives in rules with the same base context, or none\n";

		testErrors(new String[] { grammar, expected }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/44 (derived declared before LR base)
	@Test
	public void testAltLabelCompletionDerivedFirstLeftRecursiveBaseLabeled() {
		String grammar =
			"grammar T;\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID\n" +
			"  ;\n" +
			"expression\n" +
			"  : ID # alt1\n" +
			"  | expression '+' expression # alt2\n" +
			"  ;\n" +
			"ID : [a-z]+;\n";

		String expected =
			"error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP.code + "): T.g4:2:0: rule 'expression2': must label all alternatives in rules with the same base context, or none\n";

		testErrors(new String[] { grammar, expected }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/44 (partial LR rule suppresses group error)
	@Test
	public void testAltLabelCompletionLeftRecursivePartialSuppressesGroupError() {
		String grammar =
			"grammar T;\n" +
			"expression\n" +
			"  : ID # alt1\n" +
			"  | expression '+' expression\n" +
			"  ;\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID\n" +
			"  ;\n" +
			"ID : [a-z]+;\n";

		String expected =
			"error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS.code + "): T.g4:2:0: rule 'expression': must label all alternatives or none\n";

		testErrors(new String[] { grammar, expected }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/44 (both LR rules fully labeled)
	@Test
	public void testAltLabelCompletionBothLeftRecursiveRulesFullyLabeledValid() {
		String grammar =
			"grammar T;\n" +
			"expression\n" +
			"  : ID # alt1\n" +
			"  | expression '+' expression # alt2\n" +
			"  ;\n" +
			"expression2\n" +
			"options { baseContext = expression; }\n" +
			"  : ID # alt3\n" +
			"  | expression2 '+' expression2 # alt4\n" +
			"  ;\n" +
			"ID : [a-z]+;\n";

		testErrors(new String[] { grammar, "" }, true);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48
	@Test
	public void testBaseContextLabelTypeConflictAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"\n" +
			"a : 'a';\n" +
			"b : 'b';\n" +
			"y1 : value=a;\n" +
			"y2 options { baseContext = y1; } : value=b;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:6:35: label 'value=b' type mismatch with previous definition: value=a\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (token vs rule label across baseContext)
	@Test
	public void testBaseContextTokenVsRuleLabelConflictAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"y1 : value=a;\n" +
			"y2 options { baseContext = y1; } : value=ID;\n" +
			"ID : [a-z]+;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:4:35: label 'value' type mismatch with previous definition: TOKEN_LABEL!=RULE_LABEL\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (single vs list label across baseContext)
	@Test
	public void testBaseContextSingleVsListLabelConflictAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"y1 : value=a;\n" +
			"y2 options { baseContext = y1; } : value+=a;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:4:35: label 'value' type mismatch with previous definition: RULE_LIST_LABEL!=RULE_LABEL\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (same #altLabel across baseContext rules)
	@Test
	public void testBaseContextLabelTypeConflictInSharedAltLabelAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"b : 'b';\n" +
			"y1 : value=a # alt1;\n" +
			"y2 options { baseContext = y1; } : value=b # alt1;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:5:35: label 'value=b' type mismatch with previous definition: value=a\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (case-insensitive #altLabel alias across baseContext rules)
	@Test
	public void testBaseContextLabelTypeConflictInCaseAliasedAltLabelAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"b : 'b';\n" +
			"y1 : value=a # alt1;\n" +
			"y2 options { baseContext = y1; } : value=b # Alt1;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:5:35: label 'value=b' type mismatch with previous definition: value=a\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (different #altLabels across baseContext rules are distinct subclasses)
	@Test
	public void testBaseContextDifferentLabelTypesInDistinctAltLabelsValid() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"b : 'b';\n" +
			"y1 : value=a # alt1;\n" +
			"y2 options { baseContext = y1; } : value=b # alt2;\n";

		testErrors(new String[] { grammar, "" }, false);
	}

	// Same #altLabel reused across multiple alternatives within a single rule
	@Test
	public void testLabelTypeConflictInSharedAltLabelWithinSingleRule() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"b : 'b';\n" +
			"y1 : value=a # alt1 | value=b # alt1;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:4:22: label 'value=b' type mismatch with previous definition: value=a\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (compatible target rules sharing a baseContext remain valid)
	@Test
	public void testBaseContextCompatibleTargetRulesAcrossRulesValid() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"a2 options { baseContext = a; } : 'b';\n" +
			"y1 : value=a;\n" +
			"y2 options { baseContext = y1; } : value=a2;\n";

		testErrors(new String[] { grammar, "" }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (left-recursive label vs derived baseContext rule)
	@Test
	public void testBaseContextLeftRecursiveLabelTypeConflictAcrossRules() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"y1 : 'a' | value=y1 '+' y1;\n" +
			"y2 options { baseContext = y1; } : value=a;\n";

		String expected =
			"error(" + ErrorType.LABEL_TYPE_CONFLICT.code + "): A.g4:4:35: label 'value=a' type mismatch with previous definition: value=y1\n";

		testErrors(new String[] { grammar, expected }, false);
	}

	// https://github.com/tunnelvisionlabs/antlr4/issues/48 (label in derived rule conflicts with base rule arg/retval/local)
	@Test
	public void testBaseContextLabelConflictsWithBaseRuleAttributes() {
		String grammar =
			"grammar A;\n" +
			"a : 'a';\n" +
			"y1[int p] returns [int r] locals [int l] : 'a';\n" +
			"y2 options { baseContext = y1; } : p=a r=a l=a;\n";

		String expected =
			"error(" + ErrorType.LABEL_CONFLICTS_WITH_ARG.code + "): A.g4:4:35: label 'p' conflicts with parameter with same name\n" +
			"error(" + ErrorType.LABEL_CONFLICTS_WITH_RETVAL.code + "): A.g4:4:39: label 'r' conflicts with return value with same name\n" +
			"error(" + ErrorType.LABEL_CONFLICTS_WITH_LOCAL.code + "): A.g4:4:43: label 'l' conflicts with local with same name\n";

		testErrors(new String[] { grammar, expected }, false);
	}
}
