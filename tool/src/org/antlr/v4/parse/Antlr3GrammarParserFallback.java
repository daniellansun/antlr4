/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.ParserRuleReturnScope;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;

/**
 * Cold fallback isolating legacy ANTLR 3 {@link ToolANTLRLexer},
 * {@link ToolANTLRParser}, {@link CommonTokenStream}, and
 * {@link GrammarASTAdaptor} classloading from {@link Tool#parse} and
 * {@link org.antlr.v4.analysis.LeftRecursiveRuleTransformer#parseArtificialRule}
 * when {@link DirectG4Parser} handles valid grammars directly.
 *
 * @since 4.13.2.25
 */
public final class Antlr3GrammarParserFallback {
	private Antlr3GrammarParserFallback() {
	}

	/**
	 * Parses a grammar via {@link ToolANTLRLexer} and {@link ToolANTLRParser}.
	 *
	 * @param tool owning tool
	 * @param fileName grammar source file name
	 * @param in character stream positioned at start
	 * @return parsed {@link GrammarRootAST}, or {@code null} on fatal error
	 */
	public static GrammarRootAST parse(Tool tool, String fileName, CharStream in) {
		try {
			GrammarASTAdaptor adaptor = new GrammarASTAdaptor(in);
			ToolANTLRLexer lexer = new ToolANTLRLexer(in, tool);
			CommonTokenStream tokens = new CommonTokenStream(lexer);
			lexer.tokens = tokens;
			ToolANTLRParser p = new ToolANTLRParser(tokens, tool);
			p.setTreeAdaptor(adaptor);
			ParserRuleReturnScope r = p.grammarSpec();
			GrammarAST root = (GrammarAST) r.getTree();
			if (root instanceof GrammarRootAST) {
				((GrammarRootAST) root).hasErrors = lexer.getNumberOfSyntaxErrors() > 0 || p.getNumberOfSyntaxErrors() > 0;
				assert ((GrammarRootAST) root).tokenStream == tokens;
				if (tool.grammarOptions != null) {
					((GrammarRootAST) root).cmdLineOptions = tool.grammarOptions;
				}
				return (GrammarRootAST) root;
			}
			return null;
		}
		catch (RecognitionException re) {
			ErrorManager.internalError("can't generate this message at moment; antlr recovers");
		}
		return null;
	}

	/**
	 * Parses an artificial left-recursive rule via {@link ANTLRLexer} and
	 * {@link ToolANTLRParser}.
	 *
	 * @param tool owning tool
	 * @param g grammar owning the transformed rule
	 * @param ruleText rewritten rule text
	 * @return parsed {@link RuleAST}, or {@code null} on parse failure
	 */
	public static RuleAST parseArtificialRule(Tool tool, Grammar g, String ruleText) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(ruleText));
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor(lexer.getCharStream());
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		lexer.tokens = tokens;
		ToolANTLRParser p = new ToolANTLRParser(tokens, tool);
		p.setTreeAdaptor(adaptor);
		Token ruleStart = null;
		try {
			ParserRuleReturnScope r = p.rule();
			RuleAST tree = (RuleAST) r.getTree();
			ruleStart = (Token) r.getStart();
			GrammarTransformPipeline.setGrammarPtr(g, tree);
			GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, tree);
			return tree;
		}
		catch (Exception e) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
								  e,
								  ruleStart,
								  "error parsing rule created during left-recursion detection: " + ruleText);
		}
		return null;
	}
}
