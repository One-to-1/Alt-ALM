package ai.surgeone.altalm.bff.generator.plan;

import java.util.List;

/**
 * Plain text as the HTML a memo field holds.
 *
 * <p>Probe 27: memo fields are HTML and only HTML — ALM parses whatever arrives as HTML and
 * re-serialises it into a full {@code <html><body>} document, collapsing newlines to spaces. So a
 * generated memo is built as that document from the start, one {@code <p>} per paragraph, with
 * every character that could be markup entity-encoded.
 *
 * <p>⚠️ <strong>Never a raw {@code <<<}.</strong> {@code <<<name>>>} is a parameter token, and a
 * design step whose description carries one registers a test-parameter as a side effect (probe 9,
 * Route B). P4a creates parameters directly (Route A) and leaves tokens to P5, so the encoding here
 * is also what keeps generated text from registering parameters nobody planned. An entity-encoded
 * token {@code &lt;&lt;&lt;x&gt;&gt;&gt;} is exactly the Route-B spelling, so this class must never
 * be used to build one deliberately — tokens get their own builder when P5 needs them.
 */
public final class HtmlText {

    private HtmlText() {
    }

    /**
     * @param plain paragraphs of plain text; none may be null
     * @return {@code <html><body><p>…</p>…</body></html>} with {@code & < > "} encoded and no newline
     */
    public static String paragraphs(List<String> plain) {
        StringBuilder out = new StringBuilder("<html><body>");
        for (String p : plain) {
            out.append("<p>").append(encode(p)).append("</p>");
        }
        return out.append("</body></html>").toString();
    }

    /** One paragraph. */
    public static String paragraph(String plain) {
        return paragraphs(List.of(plain));
    }

    /** Entity-encodes markup characters and turns every line break or tab into a space. */
    static String encode(String plain) {
        StringBuilder out = new StringBuilder(plain.length() + 16);
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\r', '\n', '\t' -> out.append(' ');
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
