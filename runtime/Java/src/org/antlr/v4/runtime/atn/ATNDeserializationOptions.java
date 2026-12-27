/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Options that control ATN deserialization. A new instance verifies the ATN,
 * does not generate rule-bypass transitions, and runs the deserialization
 * optimizer. {@link #getDefaultOptions()} is that configuration made read-only.
 *
 * @author Sam Harwell
 */
public class ATNDeserializationOptions {
	private static final ATNDeserializationOptions defaultOptions;
	static {
		defaultOptions = new ATNDeserializationOptions();
		defaultOptions.makeReadOnly();
	}

	private boolean readOnly;
	private boolean verifyATN;
	private boolean generateRuleBypassTransitions;
	private boolean optimize;

	/**
	 * Creates writable options that verify the ATN, skip rule-bypass transitions,
	 * and optimize.
	 */
	public ATNDeserializationOptions() {
		this.verifyATN = true;
		this.generateRuleBypassTransitions = false;
		this.optimize = true;
	}

	/**
	 * Copies the verify, bypass, and optimize flags from {@code options}. The
	 * copy is writable even when {@code options} is read-only.
	 *
	 * @param options options to copy
	 */
	public ATNDeserializationOptions(ATNDeserializationOptions options) {
		this.verifyATN = options.verifyATN;
		this.generateRuleBypassTransitions = options.generateRuleBypassTransitions;
		this.optimize = options.optimize;
	}

	/**
	 * Returns the shared read-only default options.
	 *
	 * @return the default options
	 */
	@NotNull
	public static ATNDeserializationOptions getDefaultOptions() {
		return defaultOptions;
	}

	/**
	 * Returns whether setters reject further changes.
	 *
	 * @return {@code true} after {@link #makeReadOnly()}
	 */
	public final boolean isReadOnly() {
		return readOnly;
	}

	/**
	 * Marks these options read-only. Later setters throw
	 * {@link IllegalStateException}.
	 */
	public final void makeReadOnly() {
		readOnly = true;
	}

	/**
	 * Returns whether deserialization verifies the ATN.
	 *
	 * @return the verify flag; {@code true} on a new instance
	 */
	public final boolean isVerifyATN() {
		return verifyATN;
	}

	/**
	 * Sets whether deserialization verifies the ATN.
	 *
	 * @param verifyATN {@code true} to verify
	 * @throws IllegalStateException if these options are read-only
	 */
	public final void setVerifyATN(boolean verifyATN) {
		throwIfReadOnly();
		this.verifyATN = verifyATN;
	}

	/**
	 * Returns whether deserialization adds rule-bypass transitions.
	 *
	 * @return the bypass flag; {@code false} on a new instance
	 */
	public final boolean isGenerateRuleBypassTransitions() {
		return generateRuleBypassTransitions;
	}

	/**
	 * Sets whether deserialization adds rule-bypass transitions.
	 *
	 * @param generateRuleBypassTransitions {@code true} to generate bypasses
	 * @throws IllegalStateException if these options are read-only
	 */
	public final void setGenerateRuleBypassTransitions(boolean generateRuleBypassTransitions) {
		throwIfReadOnly();
		this.generateRuleBypassTransitions = generateRuleBypassTransitions;
	}

	/**
	 * Returns whether deserialization runs the ATN optimizer.
	 *
	 * @return the optimize flag; {@code true} on a new instance
	 */
	public final boolean isOptimize() {
		return optimize;
	}

	/**
	 * Sets whether deserialization runs the ATN optimizer.
	 *
	 * @param optimize {@code true} to optimize
	 * @throws IllegalStateException if these options are read-only
	 */
	public final void setOptimize(boolean optimize) {
		throwIfReadOnly();
		this.optimize = optimize;
	}

	/**
	 * Rejects a mutation of read-only options.
	 *
	 * @throws IllegalStateException if {@link #isReadOnly()} is {@code true}
	 */
	protected void throwIfReadOnly() {
		if (isReadOnly()) {
			throw new IllegalStateException("The object is read only.");
		}
	}
}
