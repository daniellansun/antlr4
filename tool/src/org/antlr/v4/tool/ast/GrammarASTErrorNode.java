/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.CommonErrorNode;

/** A node representing erroneous token range in token stream */
public class GrammarASTErrorNode extends GrammarAST {
    /**
     * ANTLR 3 error node that holds the offending token span.
     */
    CommonErrorNode delegate;
    /**
     * Creates an error node spanning {@code start} through {@code stop} for recognition exception {@code e}.
     *
     * @param input character or token stream to parse
     * @param start the start
     * @param stop the stop
     * @param e the {@code RecognitionException} value
     */
    public GrammarASTErrorNode(TokenStream input, Token start, Token stop,
                               org.antlr.runtime.RecognitionException e)
    {
        delegate = new CommonErrorNode(input,start,stop,e);
    }

    /**
     * Returns whether the underlying error node is nil.
     *
     * @return {@code true} when the underlying error node is nil
     */
    @Override
    public boolean isNil() { return delegate.isNil(); }

    /**
     * Returns the token type stored on the underlying error node.
     *
     * @return the token type stored on the underlying error node
     */
    @Override
    public int getType() { return delegate.getType(); }

    /**
     * Returns the text stored on the underlying error node.
     *
     * @return the text stored on the underlying error node
     */
    @Override
    public String getText() { return delegate.getText(); }
    /**
     * Returns the text of the underlying error node.
     *
     * @return the text of the underlying error node
     */
    @Override
    public String toString() { return delegate.toString(); }
}
