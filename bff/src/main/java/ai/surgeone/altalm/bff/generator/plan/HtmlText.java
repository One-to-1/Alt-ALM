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

    // ---- P5: rich text ----------------------------------------------------------------------------------
    // Every builder below takes PLAIN text and encodes it itself; the only markup in its output is markup it
    // wrote. That keeps the general rule of spec section 6: no `<` reaches a memo that this class did not
    // construct as a whitelisted tag (probe 27's sandbox subset: b, i, u, p, ul, ol, li, table, tr, td).

    private static final String[] EMPHASIS = {"b", "i", "u"};

    /**
     * A parameter token, in the only spelling that survives a memo write: entity-encoded. Probe 53: in a design
     * step it binds to the test's parameter of that name (ref-count 0 -> 1) - or, if there is none, REGISTERS
     * one, after which a direct create of that name is refused. Generator names work as tokens (probe 53 H5).
     */
    public static String token(String name) {
        return "&lt;&lt;&lt;" + encode(name) + "&gt;&gt;&gt;";
    }

    /** One paragraph with one run of up to three words emphasised (bold, italic or underlined), chosen by r. */
    public static String emphasised(String plain, SplitMix64 r) {
        String[] words = plain.split(" ");
        if (words.length < 3) {
            return "<p>" + encode(plain) + "</p>";
        }
        int from = r.nextInt(words.length - 1);
        int len = 1 + r.nextInt(Math.min(3, words.length - from));
        String tag = EMPHASIS[r.nextInt(EMPHASIS.length)];
        StringBuilder out = new StringBuilder("<p>");
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                out.append(' ');
            }
            if (i == from) {
                out.append('<').append(tag).append('>');
            }
            out.append(encode(words[i]));
            if (i == from + len - 1) {
                out.append("</").append(tag).append('>');
            }
        }
        return out.append("</p>").toString();
    }

    /** A bulleted or numbered list of plain items. */
    public static String list(boolean ordered, List<String> items) {
        String tag = ordered ? "ol" : "ul";
        StringBuilder out = new StringBuilder("<").append(tag).append('>');
        items.forEach(i -> out.append("<li>").append(encode(i)).append("</li>"));
        return out.append("</").append(tag).append('>').toString();
    }

    /** A small table of plain cells, one inner list per row. ALM adds the tbody itself (spec section 6). */
    public static String table(List<List<String>> rows) {
        StringBuilder out = new StringBuilder("<table border=\"1\">");
        for (List<String> row : rows) {
            out.append("<tr>");
            row.forEach(c -> out.append("<td>").append(encode(c)).append("</td>"));
            out.append("</tr>");
        }
        return out.append("</table>").toString();
    }

    /**
     * A paragraph holding one generated picture ({@link InlineImage}): an inline {@code data:} PNG, which survives
     * a memo write (spec section 6) and which Alt-ALM's read path renders - the one image source it trusts, since
     * it carries its own bytes and reaches no host.
     */
    public static String image(SplitMix64 r, String alt) {
        return "<p><img src=\"" + InlineImage.barChart(r) + "\" alt=\"" + encode(alt) + "\" width=\""
                + InlineImage.WIDTH + "\" height=\"" + InlineImage.HEIGHT + "\"></p>";
    }

    /** Stands where an ATTACHED image's address goes; the writer replaces it with the stored name's URL. */
    public static final String IMAGE_SLOT = "altalm-memo-image-slot";

    /** The image paragraph for an ATTACHED picture: same markup as {@link #image}, its src a {@link #IMAGE_SLOT}. */
    public static String imageSlot(String alt) {
        return "<p><img src=\"" + IMAGE_SLOT + "\" alt=\"" + encode(alt) + "\" width=\""
                + InlineImage.WIDTH + "\" height=\"" + InlineImage.HEIGHT + "\"></p>";
    }

    /** A whole memo document from blocks this class built. */
    public static String document(List<String> blocks) {
        return "<html><body>" + String.join("", blocks) + "</body></html>";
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
