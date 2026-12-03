package ai.surgeone.altalm.bff.generator.plan;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;

/**
 * A small generated picture for a memo (P5): a bar chart drawn from the seed, as an inline {@code data:} PNG.
 *
 * <h2>Why inline and not an attachment</h2>
 *
 * Spec section 6 names both as surviving a memo write (data-model section 6). An attachment would need two more
 * row kinds - the upload, then a memo update carrying an address only known after it (ALM renames duplicates,
 * probe 40) - and cleanup for both. An inline image is part of the memo's own text: it is in the plan, signed by
 * the digest, created by the one write that creates the record, and deleted with it. Generating ATTACHED images
 * stays a deferred item.
 *
 * <p>Deterministic: the same seed draws the same pixels, and the PNG encoder writes no timestamp, so the digest
 * of a plan with images is stable across resolves. Headless - no display is touched.
 */
public final class InlineImage {

    static final int WIDTH = 120;
    static final int HEIGHT = 48;
    private static final int BARS = 6;

    private InlineImage() {
    }

    /** A bar chart as {@code data:image/png;base64,...}. */
    static String barChart(SplitMix64 r) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png(r));
    }

    /**
     * The same picture as PNG bytes - what an ATTACHED memo image uploads. Re-drawn from its seed at send time, so
     * the bytes never sit in the plan or its digest; the same seed always gives the same bytes.
     */
    public static byte[] png(long seed) {
        return png(new SplitMix64(seed));
    }

    private static byte[] png(SplitMix64 r) {
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        int background = 0xF4F6F9;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                img.setRGB(x, y, background);
            }
        }
        // One hue, varied lightness - a chart, not confetti.
        Color base = new Color(0x1A5FB4);
        int slot = WIDTH / BARS;
        for (int b = 0; b < BARS; b++) {
            int h = 6 + r.nextInt(HEIGHT - 10);
            int shade = darker(base.getRGB(), b);
            for (int y = HEIGHT - 2 - h; y < HEIGHT - 2; y++) {
                for (int x = b * slot + 3; x < (b + 1) * slot - 3; x++) {
                    img.setRGB(x, y, shade);
                }
            }
        }
        for (int x = 0; x < WIDTH; x++) {
            img.setRGB(x, HEIGHT - 2, 0x8A93A0);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static int darker(int rgb, int step) {
        double f = 1.0 - step * 0.08;
        int red = (int) (((rgb >> 16) & 0xFF) * f);
        int green = (int) (((rgb >> 8) & 0xFF) * f);
        int blue = (int) ((rgb & 0xFF) * f);
        return (red << 16) | (green << 8) | blue;
    }
}
