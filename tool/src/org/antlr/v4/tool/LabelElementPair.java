/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.BitSet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * A label bound to the grammar element it names, with the label kind resolved.
 */
public class LabelElementPair {
    /**
     * Token type for tokens of this label and element pair.
     */
    public static final BitSet tokenTypeForTokens = new BitSet();
    static {
        tokenTypeForTokens.add(ANTLRParser.TOKEN_REF);
        tokenTypeForTokens.add(ANTLRParser.STRING_LITERAL);
        tokenTypeForTokens.add(ANTLRParser.WILDCARD);
    }

    /**
     * Label of this label and element pair.
     */
    public GrammarAST label;
    /**
     * Element of this label and element pair.
     */
    public GrammarAST element;
    /**
     * Type of this label and element pair.
     */
    public LabelType type;

    /**
     * Binds {@code label} to {@code element} and classifies the pair from {@code labelOp} and the grammar kind.
     *
     * @param g grammar being processed
     * @param label label AST
     * @param element element the label names
     * @param labelOp token type of the label operator, {@code =} or {@code +=}
     */
    public LabelElementPair(Grammar g, GrammarAST label, GrammarAST element, int labelOp) {
        this.label = label;
        this.element = element;
        // compute general case for label type
        if ( element.getFirstDescendantWithType(tokenTypeForTokens)!=null ) {
            if ( labelOp==ANTLRParser.ASSIGN ) type = LabelType.TOKEN_LABEL;
            else type = LabelType.TOKEN_LIST_LABEL;
        }
        else if ( element.getFirstDescendantWithType(ANTLRParser.RULE_REF)!=null ) {
            if ( labelOp==ANTLRParser.ASSIGN ) type = LabelType.RULE_LABEL;
            else type = LabelType.RULE_LIST_LABEL;
        }

        // now reset if lexer and string
        if ( g.isLexer() ) {
            if ( element.getFirstDescendantWithType(ANTLRParser.STRING_LITERAL)!=null ) {
                if ( labelOp==ANTLRParser.ASSIGN ) type = LabelType.LEXER_STRING_LABEL;
            }
        }
    }

    /**
     * Returns the label text, label kind, and element text.
     *
     * @return the label text, label kind, and element text
     */
    @Override
    public String toString() {
        return label.getText()+" "+type+" "+element.toString();
    }
}
