/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Output model for an invocation of an outlined switch-arm helper method
 * ({@link OutlinedAltHelper}) emitted by {@code HugeRuleOutliner}.
 *
 * @since 4.13.2.25
 */
public class OutlinedAltCall extends SrcOp {
	/** Target helper method name to invoke. */
	public final String helperName;

	/** Ordered Java argument expressions passed to the helper. */
	public final List<String> argExprs;

	/**
	 * Creates a call site to an outlined arm helper.
	 *
	 * @param factory active output-model factory
	 * @param helperName target helper method name
	 * @param argExprs argument expressions (defensively copied)
	 */
	public OutlinedAltCall(OutputModelFactory factory, String helperName, List<String> argExprs) {
		super(factory);
		this.helperName = helperName;
		this.argExprs = Collections.unmodifiableList(new ArrayList<String>(argExprs));
	}
}
