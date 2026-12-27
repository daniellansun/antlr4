/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

/** the various kinds of labels. t=type, id=ID, types+=type ids+=ID */
public enum LabelType {
    /**
     * A single rule label, as in {@code e=expr}.
     */
    RULE_LABEL,
    /**
     * A single token label, as in {@code id=ID}.
     */
    TOKEN_LABEL,
    /**
     * A list label on a rule, as in {@code es+=expr}.
     */
    RULE_LIST_LABEL,
    /**
     * A list label on a token, as in {@code ids+=ID}.
     */
    TOKEN_LIST_LABEL,
    /**
     * A lexer label on a string or character literal, as in {@code x='a'}.
     */
    LEXER_STRING_LABEL;         // used in lexer for x='a'
}
