/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * An in-memory list of timestamped log records.
 */
public class LogManager {
    /**
     * One log line: timestamp, caller location, component, and message.
     */
    protected static class Record {
        private static final class TimeFormatHolder {
            static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss:SSS");
            static final ZoneId ZONE = ZoneId.systemDefault();
        }

        long timestamp;
		StackTraceElement location;
		String component;
		String msg;

		/**
		 * Records the current time and the top stack frame.
		 */
		public Record() {
			timestamp = System.currentTimeMillis();
			location = new Throwable().getStackTrace()[0];
		}

		/**
		 * Returns the time, component, file, line, and message.
		 *
		 * @return one formatted log line
		 */
		@Override
        public String toString() {
            String result = TimeFormatHolder.DATE_TIME_FORMATTER.format(
                    LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), TimeFormatHolder.ZONE)) +
                    " " + component + " " + location.getFileName() + ":" + location.getLineNumber() + " " + msg;
            return result;
        }
	}

	/**
	 * Records accumulated by {@link #log(String, String)}, or {@code null}
	 * before the first call.
	 */
	protected List<Record> records;

	/**
	 * Appends a record for {@code component} and {@code msg}.
	 *
	 * @param component component name stored on the record
	 * @param msg message stored on the record
	 */
	public void log(@Nullable String component, String msg) {
		Record r = new Record();
		r.component = component;
		r.msg = msg;
		if ( records==null ) {
			records = new ArrayList<>();
		}
		records.add(r);
	}

    /**
     * Appends a record with a {@code null} component.
     *
     * @param msg message stored on the record
     */
    public void log(String msg) { log(null, msg); }

    /**
     * Writes {@link #toString()} to {@code filename}.
     *
     * @param filename path of the file to write
     * @throws IOException when the file cannot be written
     */
    public void save(String filename) throws IOException {
        FileWriter fw = new FileWriter(filename);
		try (BufferedWriter bw = new BufferedWriter(fw)) {
			bw.write(toString());
		}
    }

    /**
     * Writes this log to {@code ./antlr-} plus the current time, with a
     * {@code .log} suffix.
     *
     * @return the file name that was written
     * @throws IOException when the file cannot be written
     */
    public String save() throws IOException {
        //String dir = System.getProperty("java.io.tmpdir");
        String dir = ".";
        String defaultFilename =
            dir + "/antlr-" +
            new SimpleDateFormat("yyyy-MM-dd-HH.mm.ss").format(new Date()) + ".log";
        save(defaultFilename);
        return defaultFilename;
    }

    /**
     * Returns every record separated by the platform line separator.
     * Returns an empty string when no records have been added.
     *
     * @return the log text
     */
    @Override
    public String toString() {
        if ( records==null ) return "";
        String nl = System.lineSeparator();
        StringBuilder buf = new StringBuilder();
        for (Record r : records) {
            buf.append(r);
            buf.append(nl);
        }
        return buf.toString();
    }

    /**
     * Writes two sample records to standard output and to the default log file.
     *
     * @param args unused
     * @throws IOException when the default log file cannot be written
     */
    public static void main(String[] args) throws IOException {
        LogManager mgr = new LogManager();
        mgr.log("atn", "test msg");
        mgr.log("dfa", "test msg 2");
        System.out.println(mgr);
        mgr.save();
    }
}
