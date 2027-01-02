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
		/**
		 * Enter-outer-alt was merged into {@code _enter1}. Selects template {@code outerAltMerged1}.
		 */
		MERGED_ALT1("outerAltMerged1"),
		/**
		 * Enter-outer-alt was hoisted before the enclosing {@code switch (_alt)}.
		 * Selects template {@code outerAltMerged1}.
		 *
		 * @since 4.13.2.25
		 */
		HOISTED_ALT("outerAltMerged1"),
		/**
		 * Deferred alt-block arm with fused direct entry and context swap. Selects template {@code outerAltDeferredAltFused}.
		 */
		DEFERRED_ALT_FUSED("outerAltDeferredAltFused"),
		/**
		 * Deferred labeled alt-block arm that still tests {@code _localctx == null}. Selects template {@code outerAltDeferredAltLabeledTernary}.
		 */
		DEFERRED_ALT_LABELED_TERNARY("outerAltDeferredAltLabeledTernary"),
		/**
		 * Deferred labeled alt-block arm. Selects template {@code outerAltDeferredAltLabeled}.
		 */
		DEFERRED_ALT_LABELED("outerAltDeferredAltLabeled"),
		/**
		 * Deferred unlabeled alt-block arm. Selects template {@code outerAltDeferredAltBase}.
		 */
		DEFERRED_ALT_BASE("outerAltDeferredAltBase"),
		/**
		 * Deferred left-recursive outermost alternative. Selects template {@code outerAltDeferredLeftRec}.
		 */
		DEFERRED_LEFT_REC("outerAltDeferredLeftRec"),
		/**
		 * Deferred sync arm with a fused entry. Selects template {@code outerAltDeferredSyncFused}.
		 */
		DEFERRED_SYNC_FUSED("outerAltDeferredSyncFused"),
		/**
		 * Deferred labeled sync arm with a fused entry. Selects template {@code outerAltDeferredSyncLabeledFused}.
		 */
		DEFERRED_SYNC_LABELED_FUSED("outerAltDeferredSyncLabeledFused"),
		/**
		 * Deferred base sync arm with a fused entry. Selects template {@code outerAltDeferredSyncBaseFused}.
		 */
		DEFERRED_SYNC_BASE_FUSED("outerAltDeferredSyncBaseFused"),
		/**
		 * Deferred sync arm using the unfused entry. Selects template {@code outerAltDeferredSyncLegacy}.
		 */
		DEFERRED_SYNC_LEGACY("outerAltDeferredSyncLegacy"),
		/**
		 * Outermost alternative whose context was built at rule entry. Selects template {@code outerAltDirectInit}.
		 */
		DIRECT_INIT("outerAltDirectInit"),
		/**
		 * Ordinary outermost alternative entry. Selects template {@code outerAltStandard}.
		 */
		STANDARD("outerAltStandard");

		private final String templateName;

		/**
		 * Stores the legacy StringTemplate name for this entry strategy.
		 *
		 * @param templateName template selected for this kind
		 */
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

	/**
	 * Stores {@code alt} and copies its alternative label, if any.
	 *
	 * @param factory output-model factory building this block
	 * @param alt grammar alternative this block implements
	 */
	public CodeBlockForOuterMostAlt(OutputModelFactory factory, Alternative alt) {
		super(factory);
		this.alt = alt;
		altLabel = alt.ast.altLabel!=null ? alt.ast.altLabel.getText() : null;
	}

	/**
	 * Returns the target sub-template name corresponding to {@link #entryKind}.
	 *
	 * @return template name for the current entry kind, or the standard kind when unset
	 */
	public String getEntryTemplate() {
		return (entryKind != null ? entryKind : OuterAltEntryKind.STANDARD).getTemplateName();
	}
}
