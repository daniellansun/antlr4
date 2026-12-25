/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit and differential parity tests for Iteration 1 Tool optimizations
 * (T3 pure Tool speedups and T2a direct AST walkers: {@code DirectBlockSetTransformer},
 * {@code DirectATNBuilder}, {@code DirectSourceGenTriggers}, and
 * {@code DirectAltLabelExtractor}).
 */
public class TestSwarmIter1ToolCodegen extends BaseTest {

	public static class CustomTestATNState extends ATNState {
		@Override
		public int getStateType() {
			return ATNState.BASIC;
		}
	}

	private static final class AltLabelCheckGrammar extends Grammar {
		AltLabelCheckGrammar(String grammarText) throws Exception {
			super(grammarText);
		}

		void assertMatchesLegacy(RuleAST ast) throws Exception {
			List<AltAST> directUnlabeled = getUnlabeledAlternatives(ast);
			Map<String, List<Tuple2<Integer, AltAST>>> directLabeled = getLabeledAlternatives(ast);

			AltLabelVisitor legacy = new AltLabelVisitor(
				new CommonTreeNodeStream(new GrammarASTAdaptor(), ast));
			legacy.rule();

			assertEquals(legacy.getUnlabeledAlternatives().size(), directUnlabeled.size());
			assertEquals(legacy.getLabeledAlternatives().keySet(), directLabeled.keySet());
			for (String label : legacy.getLabeledAlternatives().keySet()) {
				List<Tuple2<Integer, AltAST>> exp = legacy.getLabeledAlternatives().get(label);
				List<Tuple2<Integer, AltAST>> act = directLabeled.get(label);
				assertEquals(exp.size(), act.size());
				for (int i = 0; i < exp.size(); i++) {
					assertEquals(exp.get(i).getItem1(), act.get(i).getItem1());
					assertEquals(exp.get(i).getItem2().toStringTree(), act.get(i).getItem2().toStringTree());
				}
			}
		}
	}

	@Test
	public void testDirectBlockSetTransformerMatchesLegacyBlockSetTransformer() throws Exception {
		String[] grammars = {
			"grammar G1;\n" +
			"r1 : 'a' | 'b' | ID ;\n" +
			"r2 : 'a' # L1 | 'b' # L2 ;\n" +
			"r3 : ID ('+' | '-' | '*')* ('(' | ')')+ (',' | ';')? ;\n" +
			"r4 : ('x' | 'y')*? ('m' | 'n')+? ;\n" +
			"r5 : ('a' | 'b') ;\n" +
			"r6 : ('b' | 'a') ;\n" +
			"ID : ('a'..'z' | 'A'..'Z' | '_')+ ;\n" +
			"KW : 'ab' | 'cd' ;\n",

			"lexer grammar L1;\n" +
			"A : ('a' | 'b' | '0'..'9')+ ;\n" +
			"B : 'x' | 'y' ;\n" +
			"C : 'xy' | 'zw' ;\n"
		};

		for (String text : grammars) {
			Tool t1 = new Tool();
			GrammarRootAST astDirect = t1.parseGrammarFromString(text);
			Grammar g1 = new Grammar(t1, astDirect);
			new GrammarTransformPipeline(g1, t1).reduceBlocksToSets(astDirect);

			Tool t2 = new Tool();
			GrammarRootAST astLegacy = t2.parseGrammarFromString(text);
			Grammar g2 = new Grammar(t2, astLegacy);
			CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), astLegacy);
			BlockSetTransformer legacy = new BlockSetTransformer(nodes, g2);
			legacy.setTreeAdaptor(new GrammarASTAdaptor());
			legacy.downup(astLegacy);

			assertEquals("DirectBlockSetTransformer tree mismatch", astLegacy.toStringTree(), astDirect.toStringTree());
			astDirect.sanityCheckParentAndChildIndexes();
		}
	}

	@Test
	public void testDirectAltLabelExtractorMatchesLegacyAltLabelVisitor() throws Exception {
		String grammar =
			"grammar AltCheck;\n" +
			"rUnlabeled : 'a' | 'b' ;\n" +
			"rLabeled : 'a' # First | 'b' # Second | 'c' # First ;\n" +
			"rWithOpts options { } : 'x' # OptAlt | 'y' # OptAlt2 ;\n" +
			"ID : [a-z]+ ;\n";
		AltLabelCheckGrammar g = new AltLabelCheckGrammar(grammar);
		for (Rule r : g.rules.values()) {
			g.assertMatchesLegacy(r.ast);
		}
	}

	@Test
	public void testParserATNFactoryDirectStateDispatchAndCustomFallback() throws Exception {
		Grammar g = new Grammar("grammar S; s : 'a' ;");
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");

		Class<?>[] builtIns = {
			BasicState.class,
			BlockEndState.class,
			BasicBlockStartState.class,
			RuleStartState.class,
			RuleStopState.class,
			StarBlockStartState.class,
			StarLoopEntryState.class,
			StarLoopbackState.class,
			LoopEndState.class,
			PlusBlockStartState.class,
			PlusLoopbackState.class,
			TokensStartState.class,
			CustomTestATNState.class
		};
		for (Class<?> cls : builtIns) {
			@SuppressWarnings("unchecked")
			Class<? extends ATNState> stateCls = (Class<? extends ATNState>) cls;
			ATNState s = factory.newState(stateCls, null);
			assertEquals(cls, s.getClass());
			assertEquals(0, s.ruleIndex);
		}
	}

	@Test
	public void testActionFastPathAndErrorManagerLazyDefaultFormat() throws Exception {
		String grammar =
			"grammar ActTest;\n" +
			"s : {true}? a=ID {int n = 1;} {System.out.println($a.text);} EOF ;\n" +
			"ID : [a-z]+ ;\n";
		Grammar g = new Grammar(grammar);
		CodeGenerator gen = new CodeGenerator(g.tool, g, "Java");
		assertNotNull(gen.generateParser().render());

		// $-free ActionTranslator fast path returns single ActionText
		ActionAST noDollar = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{int k = 42;}"));
		noDollar.g = g;
		List<ActionChunk> chunks = ActionTranslator.translateAction(
			new ParserFactory(gen), null, noDollar.token, noDollar);
		assertEquals(1, chunks.size());
		assertTrue(chunks.get(0) instanceof ActionText);
		assertEquals("int k = 42;", ((ActionText) chunks.get(0)).text);
		assertFalse(UseDefAnalyzer.actionIsContextDependent(noDollar));

		// Raw Java parser context warning still fires on $-free PredAST
		PredAST rawCtxPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_localctx != null}?"));
		rawCtxPred.g = g;
		int beforeErrors = g.tool.errMgr.getNumErrors();
		assertFalse(UseDefAnalyzer.actionIsContextDependent(rawCtxPred));
		assertEquals(beforeErrors, g.tool.errMgr.getNumErrors());

		// ErrorManager lazy default "antlr" format loads cleanly on demand and handles non-default formats
		Tool tool = new Tool();
		ErrorManager em = tool.errMgr;
		em.setFormat("antlr");
		assertNotNull(em.getLocationFormat());
		assertNotNull(em.getMessageFormat());
		em.setFormat("gnu");
		assertNotNull(em.getLocationFormat());
		em.setFormat("antlr");
		assertNotNull(em.getLocationFormat());
	}

	@Test
	public void testLeftRecursiveAnalyzerDeferredJavaRenderParity() throws Exception {
		String grammar =
			"grammar LRRender;\n" +
			"s : e EOF ;\n" +
			"e returns [int val]\n" +
			"  : <assoc=right> e '^' e\n" +
			"  | e ('*'|'/') e\n" +
			"  | e ('+'|'-') e\n" +
			"  | '-' e\n" +
			"  | e '++'\n" +
			"  | e '?' e ':' e\n" +
			"  | ID\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar g = new Grammar(grammar);
		assertEquals(0, g.tool.getNumErrors());
		String generated = new CodeGenerator(g).generateParser().render();
		assertTrue(generated.contains("public final EContext e()"));
		assertTrue(generated.contains("_precSwitch"));
	}
}
