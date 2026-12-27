/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.apache.maven.plugin.logging.Log;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;

/**
 * This implementation of {@link ANTLRToolListener} reports messages to the
 * {@link Log} instance provided by Maven.
 *
 * @author Sam Harwell
 */
public class Antlr4ErrorLog implements ANTLRToolListener {

    private final Tool tool;
    private final BuildContext buildContext;
    private final Log log;

    /**
     * Creates an instance of {@link Antlr4ErrorLog}.
     *
     * @param tool The ANTLR tool instance
     * @param buildContext The incremental build context
     * @param log The Maven log
     */
    public Antlr4ErrorLog(@NotNull Tool tool, @NotNull BuildContext buildContext, @NotNull Log log) {
        this.tool = tool;
        this.buildContext = buildContext;
        this.log = log;
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation passes the message to the Maven log.
     * </p>
     * @param message The message to send to Maven
     */
    @Override
    public void info(String message) {
        log.info(formatMessage(message));
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation passes the message to the Maven log.
     * </p>
     * @param message The message to send to Maven.
     */
    @Override
    public void error(ANTLRMessage message) {
        reportMessage(message, BuildContext.SEVERITY_ERROR);
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation passes the message to the Maven log.
     * </p>
     * @param message The message to send to Maven.
     */
    @Override
    public void warning(ANTLRMessage message) {
        reportMessage(message, BuildContext.SEVERITY_WARNING);
    }

    private String formatMessage(String message) {
        return tool.errMgr.formatWantsSingleLineMessage() ? message.replace('\n', ' ') : message;
    }

    private void reportMessage(ANTLRMessage message, int severity) {
        String outputMsg = formatMessage(tool.errMgr.getMessageTemplate(message).render());
        if (severity == BuildContext.SEVERITY_ERROR) {
            log.error(outputMsg);
        }
        else {
            log.warn(outputMsg);
        }
        if (message.fileName != null) {
            String text = message.getMessageTemplate(false).render();
            buildContext.addMessage(
                new File(message.fileName), message.line, message.charPosition, text, severity, message.getCause());
        }
    }
}
