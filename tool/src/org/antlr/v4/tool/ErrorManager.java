/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.misc.Utils;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.misc.ErrorBuffer;

import java.io.File;
import java.net.URL;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;

/**
 * Formats and emits grammar and tool diagnostics.
 */
public class ErrorManager {
	/**
	 * Formats DIR of this error manager.
	 */
	public static final String FORMATS_DIR = "org/antlr/v4/tool/templates/messages/formats/";

	/**
	 * Tool of this error manager.
	 */
	public Tool tool;
	/**
	 * Errors of this error manager.
	 */
	public int errors;
	/**
	 * Warnings of this error manager.
	 */
	public int warnings;

	/** All errors that have been generated */
	public Set<ErrorType> errorTypes = EnumSet.noneOf(ErrorType.class);

    /**
     * The group of templates that represent the current message format
     * (loaded lazily on first diagnostic when using the default {@code "antlr"}
     * format).
     */
    volatile STGroup format;

    /**
     * Format name of this error manager.
     */
    volatile String formatName;

    private volatile boolean pendingDefaultAntlrFormat;

    /**
     * Init StringTemplate listener of this error manager (lazily instantiated
     * on first message-format template load to avoid classloading ST4 on
     * error-free direct-Java builds).
     */
    ErrorBuffer initSTListener;

	/**
	 * Creates a error manager from {@code tool}.
	 *
	 * @param tool tool that owns this run
	 */
	public ErrorManager(Tool tool) {
		this.tool = tool;
	}

	/**
	 * Resets error state.
	 */
	public void resetErrorState() {
		errors = 0;
		warnings = 0;
	}

	/**
	 * Returns the message template.
	 *
	 * @param msg message text
	 * @return the message template
	 */
	public ST getMessageTemplate(ANTLRMessage msg) {
		ST messageST = msg.getMessageTemplate(tool.longMessages);
		ST locationST = getLocationFormat();
		ST reportST = getReportFormat(msg.getErrorType().severity);
		ST messageFormatST = getMessageFormat();

		boolean locationValid = false;
		if (msg.line != -1) {
			locationST.add("line", msg.line);
			locationValid = true;
		}
		if (msg.charPosition != -1) {
			locationST.add("column", msg.charPosition);
			locationValid = true;
		}
		if (msg.fileName != null) {
			locationST.add("file", resolveDisplayFileName(msg.fileName));
			locationValid = true;
		}

		messageFormatST.add("id", msg.getErrorType().code);
		messageFormatST.add("text", messageST);

		if (locationValid) reportST.add("location", locationST);
		reportST.add("message", messageFormatST);
		return reportST;
	}

	private String resolveDisplayFileName(String fileName) {
		if (!"antlr".equals(formatName)) {
			return fileName;
		}
		if (tool.hasFileSystem()) {
			ToolFileSystem fs = tool.getFileSystem();
			try {
				if (fs.exists(fileName)) {
					return fs.fileName(fileName);
				}
			}
			catch (IllegalArgumentException ignored) {
				// Non-path tokens such as "<string>" keep their literal display name.
			}
			return fileName;
		}
		return new File(fileName).exists() ? Utils.extractFileName(fileName) : fileName;
	}

    /**
     * Returns a {@link ST} template that formats source locations using the
     * active message format.
     *
     * @return the {@code location} template instance
     */
    public ST getLocationFormat() {
        return getLoadedFormat().getInstanceOf("location");
    }

    /**
     * Returns the report format.
     *
     * @param severity the severity
     * @return the report format
     */
    public ST getReportFormat(ErrorSeverity severity) {
        ST st = getLoadedFormat().getInstanceOf("report");
        st.add("type", severity.getText());
        return st;
    }

    /**
     * Returns the message format.
     *
     * @return the message format
     */
    public ST getMessageFormat() {
        return getLoadedFormat().getInstanceOf("message");
    }
    /**
     * Returns whether the current message format asks for single-line messages.
     *
     * @return {@code true} when the format's {@code wantsSingleLineMessage} template renders {@code true}
     */
    public boolean formatWantsSingleLineMessage() {
        return getLoadedFormat().getInstanceOf("wantsSingleLineMessage").render().equals("true");
    }

    private STGroup getLoadedFormat() {
        STGroup f = format;
        if (f != null) {
            return f;
        }
        synchronized (this) {
            f = format;
            if (f == null && pendingDefaultAntlrFormat) {
                pendingDefaultAntlrFormat = false;
                String fileName = FORMATS_DIR + "antlr" + ErrorFormatLoader.GROUP_FILE_EXTENSION;
                URL url = resolveFormatResource(fileName);
                if (url == null) {
                    rawError("ANTLR installation corrupted; cannot find ANTLR messages format file " + fileName);
                    panic();
                }
                loadFormatGroup(url);
                f = format;
            }
            return f;
        }
    }

	/**
	 * Info.
	 *
	 * @param msg message text
	 */
	public void info(String msg) { tool.info(msg); }

	/**
	 * Syntax error.
	 *
	 * @param etype diagnostic kind
	 * @param fileName path of the file to read or write
	 * @param token token associated with the diagnostic
	 * @param antlrException recognition exception that caused the syntax error
	 * @param args command-line or template arguments
	 */
	public void syntaxError(ErrorType etype,
								   String fileName,
								   org.antlr.runtime.Token token,
								   org.antlr.runtime.RecognitionException antlrException,
								   Object... args)
	{
		ANTLRMessage msg = new GrammarSyntaxMessage(etype,fileName,token,antlrException,args);
		emit(etype, msg);
	}

	/**
	 * Fatal internal error.
	 *
	 * @param error the error
	 * @param e the {@code Throwable} value
	 */
	public static void fatalInternalError(String error, Throwable e) {
		internalError(error, e);
		throw new RuntimeException(error, e);
	}

	/**
	 * Internal error.
	 *
	 * @param error the error
	 * @param e the {@code Throwable} value
	 */
	public static void internalError(String error, Throwable e) {
        StackTraceElement location = getLastNonErrorManagerCodeLocation(e);
		internalError("Exception "+e+"@"+location+": "+error);
    }

    /**
     * Internal error.
     *
     * @param error the error
     */
    public static void internalError(String error) {
        StackTraceElement location =
            getLastNonErrorManagerCodeLocation(new Exception());
        String msg = location+": "+error;
        System.err.println("internal error: "+msg);
    }

    /**
     * Raise a predefined message with some number of parameters for the StringTemplate but for which there
     * is no location information possible.
     * @param errorType The Message Descriptor
     * @param args The arguments to pass to the StringTemplate
     */
	public void toolError(ErrorType errorType, Object... args) {
		toolError(errorType, null, args);
	}

	/**
	 * Tool error.
	 *
	 * @param errorType diagnostic kind
	 * @param e the {@code Throwable} value
	 * @param args command-line or template arguments
	 */
	public void toolError(ErrorType errorType, Throwable e, Object... args) {
		ToolMessage msg = new ToolMessage(errorType, e, args);
		emit(errorType, msg);
	}

    /**
     * Handles the grammar error.
     *
     * @param etype diagnostic kind
     * @param fileName path of the file to read or write
     * @param token token associated with the diagnostic
     * @param args command-line or template arguments
     */
    public void grammarError(ErrorType etype,
							 String fileName,
							 org.antlr.runtime.Token token,
							 Object... args)
	{
        ANTLRMessage msg = new GrammarSemanticsMessage(etype,fileName,token,args);
		emit(etype, msg);

	}

	/**
	 * Left recursion cycles.
	 *
	 * @param fileName path of the file to read or write
	 * @param cycles left-recursion cycles to report
	 */
	public void leftRecursionCycles(String fileName, Collection<? extends Collection<Rule>> cycles) {
		errors++;
		ANTLRMessage msg = new LeftRecursionCyclesMessage(fileName, cycles);
		tool.error(msg);
	}

    /**
     * Returns {@code errors}.
     *
     * @return {@code errors}
     */
    public int getNumErrors() {
        return errors;
    }

    /** Return first non ErrorManager code location for generating messages
     *
     * @param e the {@code Throwable} value
     * @return first non ErrorManager code location for generating messages
     */
    private static StackTraceElement getLastNonErrorManagerCodeLocation(Throwable e) {
        StackTraceElement[] stack = e.getStackTrace();
        int i = 0;
        for (; i < stack.length; i++) {
            StackTraceElement t = stack[i];
            if (!t.toString().contains("ErrorManager")) {
                break;
            }
        }
        StackTraceElement location = stack[i];
        return location;
    }

    // S U P P O R T  C O D E

	/**
	 * Emit.
	 *
	 * @param etype diagnostic kind
	 * @param msg message text
	 */
	@SuppressWarnings("fallthrough")
	public void emit(ErrorType etype, ANTLRMessage msg) {
		switch ( etype.severity ) {
			case WARNING_ONE_OFF:
				if ( errorTypes.contains(etype) ) break;
				// fall thru
			case WARNING:
				warnings++;
				tool.warning(msg);
				break;
			case ERROR_ONE_OFF:
				if ( errorTypes.contains(etype) ) break;
				// fall thru
			case ERROR:
				errors++;
				tool.error(msg);
				break;
		}
		errorTypes.add(etype);
	}

    /**
     * Resets the message format template group. Called from {@link Tool} when
     * the user supplies a {@code -message-format} option; defaults to
     * {@code "antlr"}.
     *
     * @param formatName message format name (for example {@code "antlr"},
     *                   {@code "gnu"}, or {@code "vs2005"})
     */
    public void setFormat(String formatName) {
        synchronized (this) {
            if (formatName != null && formatName.equals(this.formatName) && (format != null || pendingDefaultAntlrFormat)) {
                return;
            }
            this.formatName = formatName;
            this.format = null;
            this.pendingDefaultAntlrFormat = false;
            if ("antlr".equals(formatName)) {
                // Defer locating and parsing the built-in default antlr.stg until a diagnostic is actually formatted.
                this.pendingDefaultAntlrFormat = true;
                return;
            }
            String fileName = FORMATS_DIR + formatName + ErrorFormatLoader.GROUP_FILE_EXTENSION;
            URL url = resolveFormatResource(fileName);
            if ( url==null ) {
                rawError("no such message format file "+fileName+" retrying with default ANTLR format");
                setFormat("antlr"); // recurse on this rule, trying the default message format
                return;
            }
            loadFormatGroup(url);
        }
    }

    private static URL resolveFormatResource(String fileName) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        URL url = cl != null ? cl.getResource(fileName) : null;
        if (url == null) {
            cl = ErrorManager.class.getClassLoader();
            url = cl != null ? cl.getResource(fileName) : null;
        }
        return url;
    }

    private void loadFormatGroup(URL url) {
        this.pendingDefaultAntlrFormat = false;
        format = ErrorFormatLoader.loadFormatGroup(this, url);

        if ( ErrorFormatLoader.hasInitErrors(this) ) {
            rawError("ANTLR installation corrupted; can't load messages format file:\n"+
                     initSTListener.toString());
            panic();
        }

        boolean formatOK = verifyFormat();
        if ( !formatOK && formatName.equals("antlr") ) {
            rawError("ANTLR installation corrupted; ANTLR messages format file "+formatName+".stg incomplete");
            panic();
        }
        else if ( !formatOK ) {
            setFormat("antlr"); // recurse on this rule, trying the default message format
        }
    }

    /**
     * Verifies that the loaded message format template group defines the
     * required {@code location}, {@code message}, and {@code report} templates.
     *
     * @return {@code true} if all required templates are defined
     */
    protected boolean verifyFormat() {
        boolean ok = true;
        if (!format.isDefined("location")) {
            System.err.println("Format template 'location' not found in " + formatName);
            ok = false;
        }
        if (!format.isDefined("message")) {
            System.err.println("Format template 'message' not found in " + formatName);
            ok = false;
        }
        if (!format.isDefined("report")) {
            System.err.println("Format template 'report' not found in " + formatName);
            ok = false;
        }
        return ok;
    }

    /**
     * Emits an unformatted error message directly to {@link System#err} when an
     * error occurs during {@link ErrorManager} initialization.
     *
     * @param msg the raw error message
     */
    static void rawError(String msg) {
        System.err.println(msg);
    }

    /**
     * Emits an unformatted error message and stack trace directly to
     * {@link System#err} during {@link ErrorManager} initialization.
     *
     * @param msg the raw error message
     * @param e the cause throwable whose stack trace is printed
     */
    static void rawError(String msg, Throwable e) {
        rawError(msg);
        e.printStackTrace(System.err);
    }

	/**
	 * Panic.
	 *
	 * @param errorType diagnostic kind
	 * @param args command-line or template arguments
	 */
	public void panic(ErrorType errorType, Object... args) {
		ToolMessage msg = new ToolMessage(errorType, args);
		ST msgST = getMessageTemplate(msg);
		String outputMsg = msgST.render();
		if ( formatWantsSingleLineMessage() ) {
			outputMsg = outputMsg.replace('\n', ' ');
		}
		panic(outputMsg);
	}

	/**
	 * Panic.
	 *
	 * @param msg message text
	 */
	public static void panic(String msg) {
		rawError(msg);
		panic();
	}

    /**
     * Panic.
     */
    public static void panic() {
        // can't call tool.panic since there may be multiple tools; just
        // one error manager
        throw new Error("ANTLR ErrorManager panic");
    }
}
