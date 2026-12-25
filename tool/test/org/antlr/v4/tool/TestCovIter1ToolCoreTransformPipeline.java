/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleTransformer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted branch and edge-case tests for {@link GrammarTransformPipeline}.
 */
public class TestCovIter1ToolCoreTransformPipeline {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testExpandParameterizedLoopsAugmentTokensAndNullGuards() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		GrammarRootAST root = tool.parseGrammarFromString("grammar Gtp; r : ID ; ID : 'a' ;");
		Grammar g = new Grammar(tool, root);
		GrammarTransformPipeline base = new GrammarTransformPipeline(g, tool);
		// null root guard in process() and expandParameterizedLoops()
		g.ast = null;
		base.process();
		g.ast = root;
		base.expandParameterizedLoops(null);
		GrammarTransformPipeline.setGrammarPtr(g, null);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, null);

		// Subclass exercises expandParameterizedLoops visitor (both type == 3 and type != 3)
		final List<Integer> expandedTypes = new ArrayList<Integer>();
		GrammarTransformPipeline sub = new GrammarTransformPipeline(g, tool) {
			@Override
			public GrammarAST expandParameterizedLoop(GrammarAST t) {
				expandedTypes.add(t.getType());
				return super.expandParameterizedLoop(t);
			}
		};
		GrammarAST treeWithType3 = new GrammarAST(ANTLRParser.BLOCK);
		treeWithType3.addChild(new GrammarAST(new CommonToken(3, "TYPE3")));
		treeWithType3.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		sub.expandParameterizedLoops(treeWithType3);
		assertEquals(1, expandedTypes.size());
		assertEquals(Integer.valueOf(3), expandedTypes.get(0));

		// augmentTokensWithOriginalPosition: empty ELEMENT_OPTIONS returns early (line 110)
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, new GrammarAST(ANTLRParser.ID));

		// augmentTokensWithOriginalPosition: missing originalNode (lookupIdx = 99999), negative lookupIdx (-1), and g.ast == null
		TerminalAST termMissing = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		termMissing.setOption(LeftRecursiveRuleTransformer.TOKENINDEX_OPTION_NAME,
			new GrammarAST(new CommonToken(ANTLRParser.INT, "99999")));
		GrammarAST eo1 = new GrammarAST(ANTLRParser.ELEMENT_OPTIONS);
		termMissing.addChild(eo1);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, termMissing);
		assertEquals(99999, termMissing.getTokenStartIndex());

		TerminalAST termNeg = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		termNeg.setOption(LeftRecursiveRuleTransformer.TOKENINDEX_OPTION_NAME,
			new GrammarAST(new CommonToken(ANTLRParser.INT, "-1")));
		termNeg.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, termNeg);
		assertTrue(termNeg.getTokenStartIndex() >= -1);

		// Also cover g.ast == null branch on line 133
		g.ast = null;
		TerminalAST termNullAst = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		termNullAst.setOption(LeftRecursiveRuleTransformer.TOKENINDEX_OPTION_NAME,
			new GrammarAST(new CommonToken(ANTLRParser.INT, "5")));
		termNullAst.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, termNullAst);
		assertEquals(5, termNullAst.getTokenStartIndex());
		g.ast = root;

		// extractImplicitLexer when combinedRulesRoot == null (line 467)
		GrammarRootAST noRulesRoot = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), root.tokenStream);
		noRulesRoot.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "NoRules")));
		Grammar noRulesG = new Grammar(tool, noRulesRoot);
		assertNotNull(new GrammarTransformPipeline(noRulesG, tool).extractImplicitLexer(noRulesG));
	}

	@Test
	public void testIntegrateImportedGrammarsActionsModesAndOptions() throws Exception {
		// Delegate lexer grammar with matching option, differing option, shared mode, new mode, empty-after-override mode, and duplicate action in root
		File dir = tmp.getRoot();
		File delFile = new File(dir, "DelLex.g4");
		Files.write(delFile.toPath(), (
			"lexer grammar DelLex;\n" +
			"options { caseInsensitive = true; }\n" +
			"@members { int delField = 1; }\n" +
			"D1 : 'd' ;\n" +
			"mode SHARED_M;\n" +
			"SM_IMP : 's' ;\n" +
			"SM_OVR : 'o' ;\n" +
			"mode ONLY_OVR_M;\n" +
			"OVR_RULE : 'v' ;\n" +
			"mode NEW_M;\n" +
			"NM_RULE : 'n' ;\n").getBytes(StandardCharsets.UTF_8));

		File rootFile = new File(dir, "RootLex.g4");
		Files.write(rootFile.toPath(), (
			"lexer grammar RootLex;\n" +
			"options { caseInsensitive = false; }\n" +
			"import DelLex;\n" +
			"@members { int r1 = 1; }\n" +
			"@members { int r2 = 2; }\n" +
			"R1 : 'r' ;\n" +
			"OVR_RULE : 'v2' ;\n" +
			"mode SHARED_M;\n" +
			"SM_OVR : 'o2' ;\n").getBytes(StandardCharsets.UTF_8));

		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool(new String[] { "-lib", dir.getAbsolutePath(), rootFile.getAbsolutePath() });
		tool.addListener(listener);
		Grammar g = tool.loadGrammar(rootFile.getAbsolutePath());
		assertNotNull(g);
		boolean sawActionRedef = false;
		boolean sawOptionsInDelegate = false;
		for (ANTLRMessage m : listener.errors) {
			if (m.getErrorType() == ErrorType.ACTION_REDEFINITION) sawActionRedef = true;
		}
		for (ANTLRMessage m : listener.warnings) {
			if (m.getErrorType() == ErrorType.OPTIONS_IN_DELEGATE) sawOptionsInDelegate = true;
		}
		assertTrue("Expected ACTION_REDEFINITION", sawActionRedef);
		assertTrue("Expected OPTIONS_IN_DELEGATE warning", sawOptionsInDelegate);

		// Matching delegate option suppresses OPTIONS_IN_DELEGATE
		File rootMatchFile = new File(dir, "RootLexMatch.g4");
		Files.write(rootMatchFile.toPath(), (
			"lexer grammar RootLexMatch;\n" +
			"options { caseInsensitive = true; }\n" +
			"import DelLex;\n" +
			"R1 : 'r' ;\n").getBytes(StandardCharsets.UTF_8));
		CapturingListener listener2 = new CapturingListener();
		Tool tool2 = new Tool(new String[] { "-lib", dir.getAbsolutePath(), rootMatchFile.getAbsolutePath() });
		tool2.addListener(listener2);
		Grammar g2 = tool2.loadGrammar(rootMatchFile.getAbsolutePath());
		assertNotNull(g2);
		for (ANTLRMessage m : listener2.warnings) {
			assertNotEquals(ErrorType.OPTIONS_IN_DELEGATE, m.getErrorType());
		}
	}
}
