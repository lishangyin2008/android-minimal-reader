package com.quietreader.app;

/**
 * A book-source problem the user can act on: malformed JSON, a missing field, an invalid CSS
 * selector, a URL that is not HTTPS, a page that no longer matches its rules, or content that is
 * empty / suspicious / too large.
 *
 * <p>Checked on purpose: every caller has to decide what to show instead of silently returning an
 * empty list and pretending the request succeeded. Network failures use {@link java.io.IOException}
 * instead, so the UI can tell "站点打不开" apart from "规则不对".</p>
 *
 * <p>Messages are written for display. They may contain a field label and the offending selector so
 * the user can fix the rule; nothing here is ever written to the log.</p>
 */
public class SourceRuleException extends Exception {

    public SourceRuleException(String message) {
        super(message == null || message.isEmpty() ? "书源规则有误" : message);
    }

    public SourceRuleException(String message, Throwable cause) {
        super(message == null || message.isEmpty() ? "书源规则有误" : message, cause);
    }
}
