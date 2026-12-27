/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import java.awt.Font;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * PostScript page used to draw a parse tree.
 */
public class PostScriptDocument {
	/**
	 * Default font of this post script document.
	 */
	public static final String DEFAULT_FONT = "Courier New";

	/**
	 * Postscript font names of this post script document.
	 */
	public static final Map<String, String> POSTSCRIPT_FONT_NAMES;
	static {
		POSTSCRIPT_FONT_NAMES = new HashMap<String, String>();
		POSTSCRIPT_FONT_NAMES.put(Font.SANS_SERIF + ".plain", "ArialMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SANS_SERIF + ".bold", "Arial-BoldMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SANS_SERIF + ".italic", "Arial-ItalicMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SANS_SERIF + ".bolditalic", "Arial-BoldItalicMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SERIF + ".plain", "TimesNewRomanPSMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SERIF + ".bold", "TimesNewRomanPS-BoldMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SERIF + ".italic", "TimesNewRomanPS-ItalicMT");
		POSTSCRIPT_FONT_NAMES.put(Font.SERIF + ".bolditalic", "TimesNewRomanPS-BoldItalicMT");
		POSTSCRIPT_FONT_NAMES.put(Font.MONOSPACED + ".plain", "CourierNewPSMT");
		POSTSCRIPT_FONT_NAMES.put(Font.MONOSPACED + ".bold", "CourierNewPS-BoldMT");
		POSTSCRIPT_FONT_NAMES.put(Font.MONOSPACED + ".italic", "CourierNewPS-ItalicMT");
		POSTSCRIPT_FONT_NAMES.put(Font.MONOSPACED + ".bolditalic", "CourierNewPS-BoldItalicMT");
	}

	/**
	 * Bounding box width of this post script document.
	 */
	protected int boundingBoxWidth;
	/**
	 * Bounding box height of this post script document.
	 */
	protected int boundingBoxHeight;

	/**
	 * Font metrics of this post script document.
	 */
	protected SystemFontMetrics fontMetrics;
	/**
	 * Font name of this post script document.
	 */
	protected String fontName;
	/**
	 * Font size of this post script document.
	 */
	protected int fontSize = 12;
	/**
	 * Line width of this post script document.
	 */
	protected double lineWidth = 0.3;
	/**
	 * Bounding box of this post script document.
	 */
	protected String boundingBox;

	/**
	 * Ps of this post script document.
	 */
	protected StringBuilder ps = new StringBuilder();
	/**
	 * Whether closed is enabled.
	 */
	protected boolean closed = false;

	/**
	 * Creates a post script document with default arguments.
	 */
	public PostScriptDocument() {
		this(DEFAULT_FONT, 12);
	}

	/**
	 * Creates a post script document from {@code fontName}, {@code fontSize}.
	 *
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 */
	public PostScriptDocument(String fontName, int fontSize) {
		header();
		setFont(fontName, fontSize);
	}

	/**
	 * Returns the PS.
	 *
	 * @return the PS
	 */
	public String getPS() {
		close();
		return header()+ps.toString();
	}

	/**
	 * Sets the page size, in points.
	 *
	 * @param w the {@code int} value
	 * @param h the {@code int} value
	 */
	public void boundingBox(int w, int h) {
		boundingBoxWidth = w;
		boundingBoxHeight = h;
		boundingBox = String.format(Locale.US, "%%%%BoundingBox: %d %d %d %d\n", 0,0,
									boundingBoxWidth,boundingBoxHeight);
	}

	/**
	 * Finishes the document.
	 */
	public void close() {
		if ( closed ) return;
//		ps.append("showpage\n");
		ps.append("%%Trailer\n");
		closed = true;
	}

	/** Compute the header separately because we need to wait for the bounding box
	 *
	 * @return the PostScript header
	 */
	protected StringBuilder header() {
		StringBuilder b = new StringBuilder();
		b.append("%!PS-Adobe-3.0 EPSF-3.0\n");
		b.append(boundingBox).append("\n");
		b.append("0.3 setlinewidth\n");
		b.append("%% x y w h highlight\n" +
				 "/highlight {\n" +
				 "        4 dict begin\n" +
				 "        /h exch def\n" +
				 "        /w exch def\n" +
				 "        /y exch def\n" +
				 "        /x exch def\n" +
				 "        gsave\n" +
				 "        newpath\n" +
				 "        x y moveto\n" +
				 "        0 h rlineto     % up to left corner\n" +
				 "        w 0 rlineto     % to upper right corner\n" +
				 "        0 h neg rlineto % to lower right corner\n" +
				 "        w neg 0 rlineto % back home to lower left corner\n" +
				 "        closepath\n" +
				 "        .95 .83 .82 setrgbcolor\n" +
				 "        fill\n" +
				 "        grestore\n" +
				 "        end\n" +
				 "} def\n");

		return b;
	}

	/**
	 * Sets the font.
	 *
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 */
	public void setFont(String fontName, int fontSize) {
		this.fontMetrics = new SystemFontMetrics(fontName);
		this.fontName = fontMetrics.getFont().getPSName();
		this.fontSize = fontSize;

		String psname = POSTSCRIPT_FONT_NAMES.get(this.fontName);
		if (psname == null) {
			psname = this.fontName;
		}

		ps.append(String.format(Locale.US, "/%s findfont %d scalefont setfont\n", psname, fontSize));
	}

	/**
	 * Sets the stroke width.
	 *
	 * @param w the {@code double} value
	 */
	public void lineWidth(double w) {
		lineWidth = w;
		ps.append(w).append(" setlinewidth\n");
	}

	/**
	 * Moves the pen to the given point.
	 *
	 * @param x the {@code double} value
	 * @param y the {@code double} value
	 */
	public void move(double x, double y) {
		ps.append(String.format(Locale.US, "%1.3f %1.3f moveto\n", x, y));
	}

	/**
	 * Draws a line from the current point to the given point.
	 *
	 * @param x the {@code double} value
	 * @param y the {@code double} value
	 */
	public void lineto(double x, double y) {
		ps.append(String.format(Locale.US, "%1.3f %1.3f lineto\n", x, y));
	}

	/**
	 * Draws a line between the two given points.
	 *
	 * @param x1 the {@code double} value
	 * @param y1 the {@code double} value
	 * @param x2 the {@code double} value
	 * @param y2 the {@code double} value
	 */
	public void line(double x1, double y1, double x2, double y2) {
		move(x1, y1);
		lineto(x2, y2);
	}

	/**
	 * Appends a rectangle to the current path.
	 *
	 * @param x the {@code double} value
	 * @param y the {@code double} value
	 * @param width the width
	 * @param height the height
	 */
	public void rect(double x, double y, double width, double height) {
		line(x, y, x, y + height);
		line(x, y + height, x + width, y + height);
		line(x + width, y + height, x + width, y);
		line(x + width, y, x, y);
	}

	/** Make red box
	 *
	 * @param x the {@code double} value
	 * @param y the {@code double} value
	 * @param width the width
	 * @param height the height
	 */
	public void highlight(double x, double y, double width, double height) {
		ps.append(String.format(Locale.US, "%1.3f %1.3f %1.3f %1.3f highlight\n", x, y, width, height));
	}

	/**
	 * Strokes the current path.
	 */
	public void stroke() {
		ps.append("stroke\n");
	}

//	public void rarrow(double x, double y) {
//		ps.append(String.format(Locale.US, "%1.3f %1.3f rarrow\n", x,y));
//	}
//
//	public void darrow(double x, double y) {
//		ps.append(String.format(Locale.US, "%1.3f %1.3f darrow\n", x,y));
//	}

	/**
	 * Draws {@code text} at the given point.
	 *
	 * @param s the text
	 * @param x the {@code double} value
	 * @param y the {@code double} value
	 */
	public void text(String s, double x, double y) {
		StringBuilder buf = new StringBuilder();
		// escape \, (, ): \\,  \(,  \)
		for (char c : s.toCharArray()) {
			switch ( c ) {
				case '\\' :
				case '(' :
				case ')' :
					buf.append('\\');
					buf.append(c);
					break;
				default :
					buf.append(c);
					break;
			}
		}
		s = buf.toString();
		move(x,y);
		ps.append(String.format(Locale.US, "(%s) show\n", s));
		stroke();
	}

	// courier new: wid/hei 7.611979	10.0625
	/** All chars are 600 thousands of an 'em' wide if courier
	 *
	 * @param c character to measure
	 * @return the width
	 */
	public double getWidth(char c) { return fontMetrics.getWidth(c, fontSize); }
	/**
	 * Returns the width.
	 *
	 * @param s the text
	 * @return the width
	 */
	public double getWidth(String s) { return fontMetrics.getWidth(s, fontSize); }
	/**
	 * Returns the line height.
	 *
	 * @return the line height
	 */
	public double getLineHeight() { return fontMetrics.getLineHeight(fontSize); }

	/**
	 * Returns the font size.
	 *
	 * @return the font size
	 */
	public int getFontSize() { return fontSize; }
}
