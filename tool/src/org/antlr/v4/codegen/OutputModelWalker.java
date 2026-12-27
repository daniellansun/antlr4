/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.tool.ErrorType;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.compiler.FormalArgument;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Convert an output model tree to template hierarchy by walking
 *  the output model. Each output model object has a corresponding template
 *  of the same name.  An output model object can have nested objects.
 *  We identify those nested objects by the list of arguments in the template
 *  definition. For example, here is the definition of the parser template:
 *
 *  Parser(parser, scopes, funcs) ::= &lt;&lt;...&gt;&gt;
 *
 *  The first template argument is always the output model object from which
 *  this walker will create the template. Any other arguments identify
 *  the field names within the output model object of nested model objects.
 *  So, in this case, template Parser is saying that output model object
 *  Parser has two fields the walker should chase called a scopes and funcs.
 *
 *  This simple mechanism means we don't have to include code in every
 *  output model object that says how to create the corresponding template.
 */
public class OutputModelWalker {
	/**
	 * Shared empty field array used when a model type has no {@code @ModelElement} fields.
	 */
	static final Field[] EMPTY_FIELDS = new Field[0];
	/**
	 * Shared empty name array paired with {@link #EMPTY_FIELDS}.
	 */
	static final String[] EMPTY_NAMES = new String[0];

	private static final class ModelElementMeta {
		/**
		 * Simple class name, used as the template name.
		 */
		final String simpleName;
		/**
		 * {@code @ModelElement} fields, with {@code null} marking a shadowed name.
		 */
		final Field[] fields;
		/**
		 * Names parallel to {@link #fields}.
		 */
		final String[] fieldNames;

		/**
		 * Stores the template name and the nested model fields.
		 *
		 * @param simpleName simple class name
		 * @param fields model-element fields
		 * @param fieldNames names of those fields
		 */
		ModelElementMeta(String simpleName, Field[] fields, String[] fieldNames) {
			this.simpleName = simpleName;
			this.fields = fields;
			this.fieldNames = fieldNames;
		}
	}

	private static final ClassValue<ModelElementMeta> MODEL_ELEMENT_CACHE = new ClassValue<ModelElementMeta>() {
		/**
		 * Collects public {@code @ModelElement} fields of {@code type}.
		 * A repeated field name is recorded as {@code null} so the walk can report it.
		 *
		 * @param type output-model class
		 * @return cached template name and nested fields
		 */
		@Override
		protected ModelElementMeta computeValue(Class<?> type) {
			String simpleName = type.getSimpleName();
			Field[] declaredPublic = type.getFields();
			List<Field> resolvedFields = new ArrayList<Field>();
			List<String> resolvedNames = new ArrayList<String>();
			Set<String> seenNames = new HashSet<String>();
			for (Field fi : declaredPublic) {
				if (fi.getAnnotation(ModelElement.class) == null) {
					continue;
				}
				String fieldName = fi.getName();
				if (seenNames.add(fieldName)) {
					resolvedFields.add(fi);
				}
				else {
					// Sentinel null marks a shadowed @ModelElement name to emit INTERNAL_ERROR in order.
					resolvedFields.add(null);
				}
				resolvedNames.add(fieldName);
			}
			Field[] fieldArr = resolvedFields.isEmpty() ? EMPTY_FIELDS : resolvedFields.toArray(EMPTY_FIELDS);
			String[] nameArr = resolvedNames.isEmpty() ? EMPTY_NAMES : resolvedNames.toArray(EMPTY_NAMES);
			return new ModelElementMeta(simpleName, fieldArr, nameArr);
		}
	};

	/**
	 * Tool that receives walker diagnostics.
	 */
	Tool tool;
	/**
	 * Template group whose template names match output-model class names.
	 */
	STGroup templates;
	private Parser currentParser;

	/**
	 * Stores the tool and the template group used to render the model.
	 *
	 * @param tool tool that receives diagnostics
	 * @param templates code-generation template group
	 */
	public OutputModelWalker(Tool tool,
							 STGroup templates)
	{
		this.tool = tool;
		this.templates = templates;
	}

	/**
	 * Walks {@code omo} as a header or monolithic source template.
	 *
	 * @param omo root output-model node
	 * @param header {@code true} for the header view
	 * @return populated template
	 */
	public ST walk(OutputModelObject omo, boolean header) {
		return walk(omo, header ? SourceType.HEADER : SourceType.SOURCE);
	}

	/**
	 * Walks {@code omo} using the template view selected by {@code sourceType}.
	 *
	 * @param omo root output-model node
	 * @param sourceType target source flavor (monolithic, header, or split-parser view)
	 * @return populated StringTemplate instance
	 * @since 4.13.2.25
	 */
	public ST walk(OutputModelObject omo, SourceType sourceType) {
		// CREATE TEMPLATE FOR THIS OUTPUT OBJECT
		Class<? extends OutputModelObject> cl = omo.getClass();
		ModelElementMeta meta = MODEL_ELEMENT_CACHE.get(cl);
		String templateName = meta.simpleName;
		if ( templateName == null ) {
			tool.errMgr.toolError(ErrorType.NO_MODEL_TO_TEMPLATE_MAPPING, meta.simpleName);
			return new ST("["+templateName+" invalid]");
		}

		if (sourceType == SourceType.HEADER) {
			templateName += "Header";
		}
		else if (sourceType != null && !sourceType.templateSuffix.isEmpty()) {
			String specialized = templateName + sourceType.templateSuffix;
			if (templates.isDefined(specialized)) {
				templateName = specialized;
			}
		}

		ST st = templates.getInstanceOf(templateName);
		if ( st == null ) {
			tool.errMgr.toolError(ErrorType.CODE_GEN_TEMPLATES_INCOMPLETE, templateName);
			return new ST("["+templateName+" invalid]");
		}
		if ( st.impl.formalArguments == null ) {
			tool.errMgr.toolError(ErrorType.CODE_TEMPLATE_ARG_ISSUE, templateName, "<none>");
			return st;
		}

		Map<String,FormalArgument> formalArgs = st.impl.formalArguments;

		// PASS IN OUTPUT MODEL OBJECT TO TEMPLATE AS FIRST ARG
		Set<String> argNames = formalArgs.keySet();
		Iterator<String> arg_it = argNames.iterator();
		String modelArgName = arg_it.next(); // ordered so this is first arg
		st.add(modelArgName, omo);

		// COMPUTE STs FOR EACH NESTED MODEL OBJECT MARKED WITH @ModelElement AND MAKE ST ATTRIBUTE
		Parser prevParser = currentParser;
		boolean enteredParser = omo instanceof Parser;
		if (enteredParser) {
			currentParser = (Parser) omo;
		}
		try {
			Field[] fields = meta.fields;
			String[] fieldNames = meta.fieldNames;
			for (int i = 0; i < fields.length; i++) {
				Field fi = fields[i];
				String fieldName = fieldNames[i];
				if (fi == null) {
					tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "Model object " + meta.simpleName + " has multiple fields named '" + fieldName + "'");
					continue;
				}

				// Just don't set @ModelElement fields w/o formal arg in target ST
				if ( formalArgs.get(fieldName)==null ) continue;

				try {
					Object o = fi.get(omo);
					if ( o instanceof OutputModelObject ) {  // SINGLE MODEL OBJECT?
						OutputModelObject nestedOmo = (OutputModelObject)o;
						ST nestedST = walk(nestedOmo, sourceType);
						st.add(fieldName, nestedST);
					}
					else if ( o instanceof Collection || o instanceof OutputModelObject[] ) {
						// LIST OF MODEL OBJECTS?
						if ( o instanceof OutputModelObject[] ) {
							o = Arrays.asList((OutputModelObject[])o);
						}
						Collection<?> nestedOmos = (Collection<?>)o;
						for (Object nestedOmo : nestedOmos) {
							if ( nestedOmo==null ) continue;
							ST nestedST = walk((OutputModelObject)nestedOmo, sourceType);
							st.add(fieldName, nestedST);
						}
					}
					else if ( o instanceof Map<?, ?> ) {
						Map<?, ?> nestedOmoMap = (Map<?, ?>)o;
						int mapSize = nestedOmoMap.size();
						if ( mapSize == 0 ) {
							st.add(fieldName, Collections.emptyMap());
						}
						else {
							Map<Object, ST> m = new LinkedHashMap<Object, ST>(Math.max(4, (mapSize * 4 + 2) / 3));
							for (Map.Entry<?, ?> entry : nestedOmoMap.entrySet()) {
								ST nestedST = walk((OutputModelObject)entry.getValue(), sourceType);
								m.put(entry.getKey(), nestedST);
							}
							st.add(fieldName, m);
						}
					}
					else if ( o!=null ) {
						tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "not recognized nested model element: "+fieldName);
					}
				}
				catch (IllegalAccessException iae) {
					tool.errMgr.toolError(ErrorType.CODE_TEMPLATE_ARG_ISSUE, templateName, fieldName);
				}
			}
			if (formalArgs.containsKey("_java")) {
				St4JavaFragmentBridge.populate(templates, currentParser, omo, st);
			}
			return st;
		}
		finally {
			if (enteredParser) {
				currentParser = prevParser;
			}
		}
	}

}
