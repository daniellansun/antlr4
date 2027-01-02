/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarAST;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;
import java.util.Map;

/** Parses {@code .tokens} vocabulary files imported via {@code tokenVocab}. */
public class TokenVocabParser {
	/**
	 * G of this token vocab parser.
	 */
	protected final Grammar g;

	/**
	 * Creates a token vocab parser from {@code g}.
	 *
	 * @param g grammar being processed
	 */
	public TokenVocabParser(Grammar g) {
		this.g = g;
	}

	/** Load a vocab file {@code <vocabName>.tokens} and return mapping.
	 *
	 * @return the resulting {@code Map}
	 */
	public Map<String,Integer> load() {
		Map<String,Integer> tokens = new LinkedHashMap<String,Integer>();
		Tool tool = g.tool;
		String vocabName = g.getOptionString("tokenVocab");
		boolean useVfs = tool.hasFileSystem();
		File fullFile = useVfs ? null : getImportedVocabFile();
		Object errorFileArg = useVfs
			? (vocabName + CodeGenerator.VOCAB_FILE_EXTENSION)
			: fullFile;
		try {
			InputStream rawStream;
			if (useVfs) {
				ToolFileSystem fs = tool.getFileSystem();
				String vocabPath = resolveVirtualVocabPathForLoad(fs);
				errorFileArg = vocabPath;
				rawStream = fs.openInputStream(vocabPath);
			}
			else {
				rawStream = new FileInputStream(fullFile);
			}
			try (InputStream is = rawStream;
				 InputStreamReader isr = (tool.grammarEncoding != null)
					? new InputStreamReader(is, tool.grammarEncoding)
					: new InputStreamReader(is);
				 BufferedReader br = new BufferedReader(isr)) {
				readTokensFromReader(br, tool, vocabName, tokens);
			}
		}
		catch (FileNotFoundException fnfe) {
			reportMissingTokensFile(tool, vocabName, errorFileArg);
		}
		catch (Exception e) {
			tool.errMgr.toolError(ErrorType.ERROR_READING_TOKENS_FILE, e, errorFileArg, e.getMessage());
		}
		return tokens;
	}

	private void readTokensFromReader(BufferedReader br,
									  Tool tool,
									  String vocabName,
									  Map<String, Integer> tokens) throws IOException {
		String tokenDef = br.readLine();
		int lineNum = 1;
		while (tokenDef != null) {
			parseTokenLine(tokenDef, lineNum, tool, vocabName, tokens);
			lineNum++;
			tokenDef = br.readLine();
		}
	}

	private void parseTokenLine(String tokenDef,
								int lineNum,
								Tool tool,
								String vocabName,
								Map<String, Integer> tokens) {
		int eq = tokenDef.lastIndexOf('=');
		int idEnd = eq;
		while (idEnd > 0 && isHorizontalSpace(tokenDef.charAt(idEnd - 1))) {
			idEnd--;
		}
		int len = tokenDef.length();
		int valStart = eq + 1;
		while (eq > 0 && valStart < len && isHorizontalSpace(tokenDef.charAt(valStart))) {
			valStart++;
		}
		int valEnd = valStart;
		while (eq > 0 && valEnd < len && tokenDef.charAt(valEnd) >= '0' && tokenDef.charAt(valEnd) <= '9') {
			valEnd++;
		}
		int tail = valEnd;
		while (eq > 0 && tail < len && isHorizontalSpace(tokenDef.charAt(tail))) {
			tail++;
		}
		boolean validLine = eq > 0 && idEnd > 0 && valEnd > valStart && tail == len;
		if (!validLine) {
			if (len > 0) {
				tool.errMgr.toolError(ErrorType.TOKENS_FILE_SYNTAX_ERROR,
									  vocabName + CodeGenerator.VOCAB_FILE_EXTENSION,
									  " bad token def: " + tokenDef,
									  lineNum);
			}
			return;
		}
		String tokenID = tokenDef.substring(0, idEnd);
		String tokenTypeS = tokenDef.substring(valStart, valEnd);
		int tokenType;
		try {
			tokenType = Integer.parseInt(tokenTypeS);
		}
		catch (NumberFormatException nfe) {
			tool.errMgr.toolError(ErrorType.TOKENS_FILE_SYNTAX_ERROR,
								  vocabName + CodeGenerator.VOCAB_FILE_EXTENSION,
								  " bad token type: " + tokenTypeS,
								  lineNum);
			tokenType = Token.INVALID_TOKEN_TYPE;
		}
		if (tool.log) {
			tool.log("grammar", "import " + tokenID + "=" + tokenType);
		}
		tokens.put(tokenID, tokenType);
	}

	private static boolean isHorizontalSpace(char c) {
		return c == ' ' || c == '\t';
	}

	private void reportMissingTokensFile(Tool tool, String vocabName, Object errorFileArg) {
		GrammarAST inTree = g.ast.getOptionAST("tokenVocab");
		String inTreeValue = inTree.getToken().getText();
		if (vocabName.equals(inTreeValue)) {
			tool.errMgr.grammarError(ErrorType.CANNOT_FIND_TOKENS_FILE_REFD_IN_GRAMMAR,
									 g.fileName,
									 inTree.getToken(),
									 errorFileArg);
		}
		else {
			tool.errMgr.toolError(ErrorType.CANNOT_FIND_TOKENS_FILE_GIVEN_ON_CMDLINE,
								  errorFileArg,
								  g.name);
		}
	}

	/** Return a File descriptor for vocab file.  Look in library or
	 *  in -o output path.  antlr -o foo T.g4 U.g4 where U needs T.tokens
	 *  won't work unless we look in foo too. If we do not find the
	 *  file in the lib directory then must assume that the .tokens file
	 *  is going to be generated as part of this build and we have defined
	 *  .tokens files so that they ALWAYS are generated in the base output
	 *  directory, which means the current directory for the command line tool if there
	 *  was no output directory specified.
	 *
	 * @return a File descriptor for vocab file
	 */
	public File getImportedVocabFile() {
		if (g.tool.hasFileSystem()) {
			return new File(resolveVirtualVocabPath(g.tool.getFileSystem()));
		}
		String vocabName = g.getOptionString("tokenVocab");
		File f = new File(g.tool.libDirectory,
						  File.separator +
						  vocabName +
						  CodeGenerator.VOCAB_FILE_EXTENSION);
		if (f.exists()) {
			return f;
		}

		// We did not find the vocab file in the lib directory, so we need
		// to look for it in the output directory which is where .tokens
		// files are generated (in the base, not relative to the input
		// location.)
		f = new File(g.tool.outputDirectory, vocabName + CodeGenerator.VOCAB_FILE_EXTENSION);
		if ( f.exists() ) {
			return f;
		}

		// Still not found? Use the grammar's subfolder then.
		String fileDirectory;
		int lastSep = Math.max(g.fileName.lastIndexOf(File.separatorChar), g.fileName.lastIndexOf('/'));
		if (lastSep == -1) {
			// No path is included in the file name, so make the file
			// directory the same as the parent grammar (which might still be just ""
			// but when it is not, we will write the file in the correct place.
			fileDirectory = ".";
		}
		else {
			fileDirectory = g.fileName.substring(0, lastSep);
		}
		return new File(fileDirectory, vocabName + CodeGenerator.VOCAB_FILE_EXTENSION);
	}

	private String resolveVirtualVocabPathForLoad(ToolFileSystem fs) {
		if (getClass() == TokenVocabParser.class) {
			return resolveVirtualVocabPath(fs);
		}
		File custom = getImportedVocabFile();
		return custom != null ? fs.toAbsolutePath(custom.getPath()) : resolveVirtualVocabPath(fs);
	}

	private String resolveVirtualVocabPath(ToolFileSystem fs) {
		String vocabFileName = g.getOptionString("tokenVocab") + CodeGenerator.VOCAB_FILE_EXTENSION;
		String candidate = fs.resolve(g.tool.libDirectory, vocabFileName);
		if (fs.exists(candidate)) {
			return fs.toAbsolutePath(candidate);
		}
		candidate = fs.resolve(g.tool.outputDirectory, vocabFileName);
		if (fs.exists(candidate)) {
			return fs.toAbsolutePath(candidate);
		}
		String parentDir = g.fileName != null ? fs.parent(g.fileName) : null;
		candidate = fs.resolve(parentDir != null ? parentDir : ".", vocabFileName);
		return fs.toAbsolutePath(candidate);
	}
}
