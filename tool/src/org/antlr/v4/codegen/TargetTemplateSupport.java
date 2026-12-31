/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Rule;
import org.stringtemplate.v4.NumberRenderer;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STErrorListener;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.StringRenderer;
import org.stringtemplate.v4.misc.STMessage;

/**
 * Cold StringTemplate 4 helpers extracted from {@link Target} ({@code NG0})
 * so {@link Target} remains well below 1,000 LOC and default DirectJava
 * Cold-Tool runs load zero extra classes.
 */
final class TargetTemplateSupport {
	private TargetTemplateSupport() {
	}

	static STErrorListener createErrorListener(final Target target) {
		return new STErrorListener() {
			@Override
			public void compileTimeError(STMessage msg) {
				reportError(msg);
			}

			@Override
			public void runTimeError(STMessage msg) {
				reportError(msg);
			}

			@Override
			public void IOError(STMessage msg) {
				reportError(msg);
			}

			@Override
			public void internalError(STMessage msg) {
				reportError(msg);
			}

			private void reportError(STMessage msg) {
				target.getCodeGenerator().tool.errMgr.toolError(ErrorType.STRING_TEMPLATE_WARNING, msg.cause, msg.toString());
			}
		};
	}

	static STGroup loadTemplates(Target target) {
		STGroup result = new STGroupFile(
			CodeGenerator.TEMPLATE_ROOT + "/" + target.getLanguage() + "/" + target.getLanguage() + STGroup.GROUP_FILE_EXTENSION);
		result.registerRenderer(Integer.class, new NumberRenderer());
		result.registerRenderer(String.class, new StringRenderer());
		result.setListener(target.createTemplateErrorListener());
		return result;
	}

	static String getListLabel(Target target, String label) {
		ST st = target.getTemplates().getInstanceOf("ListLabelName");
		st.add("label", label);
		return st.render();
	}

	static String getRuleFunctionContextStructName(Target target, Rule r) {
		if (r.g.isLexer()) {
			return target.getTemplates().getInstanceOf("LexerRuleContext").render();
		}
		String baseName = r.getBaseContext();
		return Utils.capitalize(baseName) + target.getTemplates().getInstanceOf("RuleContextNameSuffix").render();
	}

	static String getAltLabelContextStructName(Target target, String label) {
		return Utils.capitalize(label) + target.getTemplates().getInstanceOf("RuleContextNameSuffix").render();
	}

	static String getRuleFunctionContextStructName(Target target, RuleFunction function) {
		return getRuleFunctionContextStructName(target, function.rule);
	}

	static String getImplicitTokenLabel(Target target, String tokenName) {
		ST st = target.getTemplates().getInstanceOf("ImplicitTokenLabel");
		int ttype = target.getCodeGenerator().g.getTokenType(tokenName);
		if (tokenName.startsWith("'")) {
			return "s" + ttype;
		}
		String text = target.getTokenTypeAsTargetLabel(target.getCodeGenerator().g, ttype);
		st.add("tokenName", text);
		return st.render();
	}

	static String getImplicitSetLabel(Target target, String id) {
		ST st = target.getTemplates().getInstanceOf("ImplicitSetLabel");
		st.add("id", id);
		return st.render();
	}

	static String getImplicitRuleLabel(Target target, String ruleName) {
		ST st = target.getTemplates().getInstanceOf("ImplicitRuleLabel");
		st.add("ruleName", ruleName);
		return st.render();
	}

	static String getFileName(Target target, String baseName) {
		ST extST = target.getTemplates().getInstanceOf("codeFileExtension");
		return baseName + extST.render();
	}
}
