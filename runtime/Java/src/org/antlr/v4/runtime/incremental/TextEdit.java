/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Objects;

/**
 * Immutable document text edit expressed strictly in {@link org.antlr.v4.runtime.CharStream}
 * Unicode code-point coordinates ({@code NG11}).
 *
 * <p>LSP clients holding UTF-16 code-unit offsets should convert via
 * {@link #fromUtf16Offsets(CharSequence, int, int, String)} so documents
 * containing supplementary code points ({@code > U+FFFF}) remain exact.</p>
 *
 * @since 4.13.2.25
 */
public final class TextEdit {
	private final int oldStart;
	private final int oldEnd;
	@NotNull private final String newText;
	private final int newCodePointLength;

	private TextEdit(int oldStart, int oldEnd, @NotNull String newText, int newCodePointLength) {
		this.oldStart = oldStart;
		this.oldEnd = oldEnd;
		this.newText = newText;
		this.newCodePointLength = newCodePointLength;
	}

	/**
	 * Creates a validated code-point {@link TextEdit} replacing
	 * {@code [oldStart, oldEnd)} with {@code newText}.
	 *
	 * @param oldStart inclusive start code-point index ({@code >= 0})
	 * @param oldEnd exclusive end code-point index ({@code >= oldStart})
	 * @param newText replacement text (non-null, may be empty for deletion)
	 * @return validated immutable {@link TextEdit}
	 * @throws IllegalArgumentException if coordinates are negative or inverted
	 * @throws NullPointerException if {@code newText} is {@code null}
	 */
	@NotNull
	public static TextEdit of(int oldStart, int oldEnd, @NotNull String newText) {
		Objects.requireNonNull(newText, "newText");
		if (oldStart < 0) {
			throw new IllegalArgumentException("oldStart must be >= 0: " + oldStart);
		}
		if (oldEnd < oldStart) {
			throw new IllegalArgumentException("oldEnd (" + oldEnd + ") < oldStart (" + oldStart + ")");
		}
		return new TextEdit(oldStart, oldEnd, newText, newText.codePointCount(0, newText.length()));
	}

	/**
	 * Converts UTF-16 code-unit offsets on {@code oldDocument} into a validated
	 * code-point {@link TextEdit}.
	 *
	 * @param oldDocument previous document text
	 * @param utf16Start inclusive UTF-16 start offset
	 * @param utf16End exclusive UTF-16 end offset
	 * @param newText replacement text
	 * @return validated immutable {@link TextEdit}
	 * @throws NullPointerException if {@code oldDocument} or {@code newText} is {@code null}
	 * @throws IllegalArgumentException if UTF-16 offsets are out of bounds or split a surrogate pair
	 */
	@NotNull
	public static TextEdit fromUtf16Offsets(@NotNull CharSequence oldDocument,
											int utf16Start,
											int utf16End,
											@NotNull String newText)
	{
		Objects.requireNonNull(oldDocument, "oldDocument");
		Objects.requireNonNull(newText, "newText");
		int len = oldDocument.length();
		if (utf16Start < 0 || utf16End < utf16Start || utf16End > len) {
			throw new IllegalArgumentException(
				"UTF-16 range [" + utf16Start + ", " + utf16End + ") out of bounds for length " + len);
		}
		if (utf16Start > 0 && utf16Start < len
			&& Character.isHighSurrogate(oldDocument.charAt(utf16Start - 1))
			&& Character.isLowSurrogate(oldDocument.charAt(utf16Start))) {
			throw new IllegalArgumentException("utf16Start splits a surrogate pair at " + utf16Start);
		}
		if (utf16End > 0 && utf16End < len
			&& Character.isHighSurrogate(oldDocument.charAt(utf16End - 1))
			&& Character.isLowSurrogate(oldDocument.charAt(utf16End))) {
			throw new IllegalArgumentException("utf16End splits a surrogate pair at " + utf16End);
		}
		int cpStart = Character.codePointCount(oldDocument, 0, utf16Start);
		int cpEnd = cpStart + Character.codePointCount(oldDocument, utf16Start, utf16End);
		return of(cpStart, cpEnd, newText);
	}

	/**
	 * Returns the inclusive start code-point index in the old document.
	 *
	 * @return inclusive old start code-point offset
	 */
	public int getOldStart() {
		return oldStart;
	}

	/**
	 * Returns the exclusive end code-point index in the old document.
	 *
	 * @return exclusive old end code-point offset
	 */
	public int getOldEnd() {
		return oldEnd;
	}

	/**
	 * Returns the replacement text.
	 *
	 * @return replacement string
	 */
	@NotNull
	public String getNewText() {
		return newText;
	}

	/**
	 * Returns the code-point length of {@link #getNewText()}.
	 *
	 * @return replacement code-point length
	 */
	public int getNewCodePointLength() {
		return newCodePointLength;
	}

	/**
	 * Returns the signed code-point length delta ({@code newCodePointLength - (oldEnd - oldStart)}).
	 *
	 * @return signed code-point delta
	 */
	public int getDelta() {
		return newCodePointLength - (oldEnd - oldStart);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof TextEdit)) {
			return false;
		}
		TextEdit other = (TextEdit) obj;
		return oldStart == other.oldStart
			&& oldEnd == other.oldEnd
			&& newCodePointLength == other.newCodePointLength
			&& newText.equals(other.newText);
	}

	@Override
	public int hashCode() {
		int h = oldStart;
		h = 31 * h + oldEnd;
		h = 31 * h + newText.hashCode();
		return h;
	}

	@Override
	public String toString() {
		return "TextEdit[" + oldStart + ".." + oldEnd + " -> len=" + newCodePointLength + "]";
	}
}
