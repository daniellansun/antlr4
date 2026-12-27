/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.Alternative;

/** The code associated with the outermost alternative of a rule.
 *  Sometimes we might want to treat them differently in the
 *  code generation.
 */
public class CodeBlockForOuterMostAlt extends CodeBlockForAlt {
	/**
	 * The label for the alternative; or null if the alternative is not labeled.
	 */
	public String altLabel;
	/**
	 * The alternative.
	 */
	public Alternative alt;
	/**
	 * Tier 2a: true when the enclosing single-alt rule already constructed the
	 * labeled context directly at rule entry.
	 */
	public boolean directInit;
	/**
	 * Tier 2a with listener generation enabled: fallback copyFrom only when
	 * streaming {@code _parseListeners != null}.
	 */
	public boolean directInitHasListener;
	/**
	 * Tier 2b/2c: non-null when the enclosing rule defers context creation and
	 * {@code enterRule} into this alternative arm.
	 */
	public RuleFunction deferredRule;
	/**
	 * Decision state number for {@code setState}/{@code _sync} on direct entry
	 * under Tier 2b.
	 */
	public int deferredStateNumber;
	/**
	 * Tier 2b: {@code true} when this arm belongs to a deferred LL(*)
	 * {@link AltBlock} rule using {@code _enterDeferredAlt}/{@code _swapOuterAlt}.
	 */
	public boolean deferredAltBlock;
	/**
	 * Tier 2b: {@code true} when this outermost block wraps a deferred
	 * left-recursive rule so {@code enterOuterAlt} runs only when
	 * {@code _localctx != null}.
	 */
	public boolean deferredLeftRec;

	/**
	 * {@code true} when {@code enterOuterAlt(_localctx, 1)} was merged into
	 * {@code _enter1(...)} in the enclosing rule preamble.
	 */
	public boolean mergedOuterAlt1;

	/**
	 * Classification of outermost-alternative entry codegen strategy computed
	 * once by {@code JavaOutputModelOptimizer} and dispatched by the
	 * single-author {@code DirectJavaOuterAltEmitter} (for both direct Java
	 * emission and the ST4 fragment bridge).
	 */
	public enum OuterAltEntryKind {
		MERGED_ALT1("outerAltMerged1"),
		DEFERRED_ALT_FUSED("outerAltDeferredAltFused"),
		DEFERRED_ALT_LABELED_TERNARY("outerAltDeferredAltLabeledTernary"),
		DEFERRED_ALT_LABELED("outerAltDeferredAltLabeled"),
		DEFERRED_ALT_BASE("outerAltDeferredAltBase"),
		DEFERRED_LEFT_REC("outerAltDeferredLeftRec"),
		DEFERRED_SYNC_FUSED("outerAltDeferredSyncFused"),
		DEFERRED_SYNC_LABELED_FUSED("outerAltDeferredSyncLabeledFused"),
		DEFERRED_SYNC_BASE_FUSED("outerAltDeferredSyncBaseFused"),
		DEFERRED_SYNC_LEGACY("outerAltDeferredSyncLegacy"),
		DIRECT_INIT("outerAltDirectInit"),
		STANDARD("outerAltStandard");

		private final String templateName;

		OuterAltEntryKind(String templateName) {
			this.templateName = templateName;
		}

		/**
		 * Returns the legacy StringTemplate name associated with this alternative
		 * entry strategy.
		 *
		 * @return the template name associated with this entry kind
		 */
		public String getTemplateName() {
			return templateName;
		}
	}

	/**
	 * {@code true} when this labeled arm of a deferred rule can fuse its
	 * {@code _localctx == null} direct-entry and non-null swap branches into
	 * unified {@code _enterDeferredAlt} / {@code _enterDeferredSyncAlt}
	 * because the base rule context declares no custom fields.
	 */
	public boolean fusedDeferredSwap;

	/** Entry codegen strategy for this outermost alternative. */
	public OuterAltEntryKind entryKind = OuterAltEntryKind.STANDARD;

	public CodeBlockForOuterMostAlt(OutputModelFactory factory, Alternative alt) {
		super(factory);
		this.alt = alt;
		altLabel = alt.ast.altLabel!=null ? alt.ast.altLabel.getText() : null;
	}

	/** Returns the target sub-template name corresponding to {@link #entryKind}. */
	public String getEntryTemplate() {
		return (entryKind != null ? entryKind : OuterAltEntryKind.STANDARD).getTemplateName();
	}
}
