/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.gui.TestRig;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.DefaultToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for CoStar++ tool static analyses:
 * {@link UseDefAnalyzer#actionIsContextDependent} raw-Java context identifier
 * detection, {@link PredicatePurityAnalyzer} post-action/post-token decision
 * warnings, {@link org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind}
 * classification, and {@link TestRig} interactive {@code -msll} execution.
 */
public class TestPredicatePurityAndUseDef {

	private static boolean findFirstPredCtxDependent(ATN atn) {
		for (ATNState s : atn.states) {
			if (s == null) {
				continue;
			}
			for (int i = 0; i < s.getNumberOfTransitions(); i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition) {
					return ((PredicateTransition) t).isCtxDependent;
				}
			}
		}
		throw new AssertionError("No PredicateTransition found in ATN");
	}

	@Test
	public void testRawJavaContextRefsMarkPredicateContextDependentWhileIgnoringCommentsAndStrings() throws Exception {
		String[] ctxRefPreds = {
			"{_localctx != null}?",
			"{_ctx != null}?",
			"{getContext() != null}?",
			"{getRuleContext() != null}?",
			"{getInvokingContext(0) != null}?"
		};
		for (String pred : ctxRefPreds) {
			String gText =
				"grammar G;\n" +
				"r : " + pred + " A | B ;\n" +
				"A : 'a' ; B : 'b' ;\n";
			Grammar g = new Grammar(gText);
			g.tool.process(g, false);
			assertTrue("Raw Java predicate " + pred + " must set isCtxDependent=true",
				findFirstPredCtxDependent(g.atn));
		}

		// Identifiers only inside string literals or comments must NOT falsely flag isCtxDependent
		String pureText =
			"grammar PureG;\n" +
			"r : { \"_localctx\".length() > 0 /* _ctx getContext */ // getRuleContext\n }? A | B ;\n" +
			"A : 'a' ; B : 'b' ;\n";
		Grammar pure = new Grammar(pureText);
		pure.tool.process(pure, false);
		assertFalse("Strings and comments must not mark predicate as context-dependent",
			findFirstPredCtxDependent(pure.atn));
	}

	@Test
	public void testPredicatePurityAnalyzerReportsPostActionAndPostTokenDecisionPredicates() throws Exception {
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();
		Tool tool = new Tool();
		tool.addListener(new DefaultToolListener(tool) {
			@Override
			public void warning(ANTLRMessage msg) {
				warnings.add(msg);
			}
		});

		// Post-action and post-token predicates inside multi-alt decisions trigger warning
		String impureGrammar =
			"grammar ImpurePred;\n" +
			"s : A {true}? B | A C ;\n" +
			"s2 : {int x = 1;} {x > 0}? A | B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar g = new Grammar(impureGrammar, new DefaultToolListener(tool) {
			@Override
			public void warning(ANTLRMessage msg) {
				warnings.add(msg);
			}
		});
		g.tool.process(g, false);
		int count = PredicatePurityAnalyzer.check(g);
		assertTrue("Expected at least 2 post-token/post-action decision predicates", count >= 2);
		boolean sawWarning = false;
		for (ANTLRMessage m : warnings) {
			if (m.getErrorType() == ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION) {
				sawWarning = true;
				break;
			}
		}
		assertTrue("Expected PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION warning", sawWarning);

		// Leading predicates (before any action/token), lexer grammars, and null grammar report 0
		Grammar clean = new Grammar(
			"grammar CleanPred;\n" +
			"s : {true}? A | B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		clean.tool.process(clean, false);
		assertEquals(0, PredicatePurityAnalyzer.check(clean));
		assertEquals(0, PredicatePurityAnalyzer.check(null));

		LexerGrammar lex = new LexerGrammar("lexer grammar L; A : 'a' ;");
		lex.tool.process(lex, false);
		assertEquals(0, PredicatePurityAnalyzer.check(lex));
	}

	@Test
	public void testOuterAltEntryKindClassificationAndTestRigMsllCli() throws Exception {
		// Verify JavaOutputModelOptimizer computes explicit OuterAltEntryKind variants
		String gText =
			"grammar Kinds;\n" +
			"single : A # SingleL ;\n" +
			"ll1 : A # L1A | B # L1B ;\n" +
			"llStar : A B # LLA | A C # LLB ;\n" +
			"plain : A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar g = new Grammar(gText);
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		ParserFile pf = (ParserFile) controller.buildParserOutputModel(false);
		assertNotNull(pf);

		Set<OuterAltEntryKind> seenKinds = EnumSet.noneOf(OuterAltEntryKind.class);
		for (RuleFunction rf : pf.parser.funcs) {
			for (SrcOp op : rf.code) {
				if (op instanceof CodeBlockForOuterMostAlt) {
					seenKinds.add(((CodeBlockForOuterMostAlt) op).entryKind);
				}
				else if (op instanceof LL1AltBlock) {
					for (CodeBlockForAlt alt : ((LL1AltBlock) op).alts) {
						if (alt instanceof CodeBlockForOuterMostAlt) {
							seenKinds.add(((CodeBlockForOuterMostAlt) alt).entryKind);
						}
					}
				}
			}
		}
		assertTrue("Expected DIRECT_INIT entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.DIRECT_INIT));
		assertTrue("Expected DEFERRED_SYNC_FUSED entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.DEFERRED_SYNC_FUSED));
		assertTrue("Expected MERGED_ALT1 entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.MERGED_ALT1));

		// TestRig -msll executes directly on a .g4 grammar file without javac
		File tmpDir = new File(System.getProperty("java.io.tmpdir"), "antlr4-msll-testrig-" + System.nanoTime());
		assertTrue(tmpDir.mkdirs());
		File gFile = new File(tmpDir, "AmbCli.g4");
		File inFile = new File(tmpDir, "input.txt");
		try {
			try (FileWriter fw = new FileWriter(gFile)) {
				fw.write(
					"grammar AmbCli;\n" +
					"s : p1 | p2 ;\n" +
					"p1 : A B ;\n" +
					"p2 : A B ;\n" +
					"A : 'a' ; B : 'b' ; WS : [ \\t\\r\\n]+ -> skip ;\n");
			}
			try (FileWriter fw = new FileWriter(inFile)) {
				fw.write("a b");
			}
			PrintStream origOut = System.out;
			PrintStream origErr = System.err;
			ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
			ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
			try {
				System.setOut(new PrintStream(outBuf));
				System.setErr(new PrintStream(errBuf));
				TestRig rig = new TestRig(new String[] {
					gFile.getAbsolutePath(), "s", "-msll", "-tree", "-tokens", "-diagnostics", inFile.getAbsolutePath()
				});
				rig.process();
			}
			finally {
				System.setOut(origOut);
				System.setErr(origErr);
			}
			String outStr = outBuf.toString();
			String errStr = errBuf.toString();
			assertTrue("Expected both ambiguous trees in TestRig -msll output: " + outStr,
				outStr.contains("(s (p1 a b))") && outStr.contains("(s (p2 a b))"));
			assertTrue("Expected MSLL telemetry on stderr: " + errStr, errStr.contains("MSLL: trees=2"));
		}
		finally {
			inFile.delete();
			gFile.delete();
			tmpDir.delete();
		}
	}
}
