package io.github.luze0y.fucsuperx;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Host-only geometry checks and a diagram; no Android runtime or device is involved. */
public final class WifiGeometryRenderTest {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Specify the host preview PNG path");
        BufferedImage image = new BufferedImage(1080, 620, BufferedImage.TYPE_INT_RGB);
        Graphics2D canvas = image.createGraphics();
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        canvas.setColor(new Color(0x16191F));
        canvas.fillRect(0, 0, image.getWidth(), image.getHeight());
        canvas.setColor(Color.WHITE);
        canvas.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 22));
        canvas.drawString("Wi-Fi styles | host-rendered geometry", 28, 36);
        canvas.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        canvas.drawString("Large contours and 18 px glyphs; Android rendering and device placement remain untested.", 28, 62);
        for (int level = 0; level <= 3; level++) canvas.drawString("Signal " + level, 310 + level * 195, 100);
        int contours = 0;
        for (SbWifiGeometry.Style style : SbWifiGeometry.Style.values()) {
            Path2D.Float[] paths = new Path2D.Float[style.bands];
            for (int i = 0; i < paths.length; i++) {
                Outline outline = new Outline();
                style.trace(i, outline);
                paths[i] = outline.path;
                if (new Area(outline.path).isEmpty()) throw new AssertionError("Empty Wi-Fi contour");
                for (float x = .013f; x < style.radius; x += .3f) {
                    for (float y = -style.radius + .017f; y < 0f; y += .3f) {
                        if (outline.path.contains(x, y) != outline.path.contains(-x, y)) {
                            throw new AssertionError("Asymmetric Wi-Fi contour: " + style + "/" + i);
                        }
                    }
                }
                for (int previous = 0; previous < i; previous++) {
                    Area overlap = new Area(outline.path);
                    overlap.intersect(new Area(paths[previous]));
                    if (!overlap.isEmpty()) throw new AssertionError("Overlapping Wi-Fi bands");
                }
                contours++;
            }
            int top = 125 + style.ordinal() * 160;
            canvas.setColor(Color.WHITE);
            canvas.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
            canvas.drawString(style.name(), 28, top + 46);
            canvas.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
            canvas.drawString(style.bands + " bands", 28, top + 70);
            for (int level = 0; level <= 3; level++) {
                draw(canvas, paths, style, level, 345 + level * 195, top + 45, 82f);
                draw(canvas, paths, style, level, 345 + level * 195, top + 112, 18f);
            }
        }
        canvas.dispose();
        if (!ImageIO.write(image, "PNG", new File(args[0]))) throw new AssertionError("PNG encoder unavailable");
        System.out.println("PASS: " + contours + " nonempty, symmetric Wi-Fi contours with separated bands; host preview rendered");
    }

    private static void draw(Graphics2D target, Path2D.Float[] paths, SbWifiGeometry.Style style,
                             int level, float cx, float cy, float height) {
        Graphics2D canvas = (Graphics2D) target.create();
        canvas.translate(cx, cy + height / 2f);
        canvas.scale(height / style.radius, height / style.radius);
        for (int i = 0; i < paths.length; i++) {
            canvas.setColor(i < style.litBands(level) ? Color.WHITE : new Color(0x565A60));
            canvas.fill(paths[i]);
        }
        canvas.dispose();
    }

    private static final class Outline implements SbWifiGeometry.Sink {
        final Path2D.Float path = new Path2D.Float();
        public void move(float x, float y) { path.moveTo(x, y); }
        public void line(float x, float y) { path.lineTo(x, y); }
        public void quad(float x1, float y1, float x2, float y2) { path.quadTo(x1, y1, x2, y2); }
        public void cubic(float x1, float y1, float x2, float y2, float x3, float y3) {
            path.curveTo(x1, y1, x2, y2, x3, y3);
        }
        public void arc(float l, float t, float r, float b, float start, float sweep) {
            path.append(new Arc2D.Float(l, t, r - l, b - t, -start, -sweep, Arc2D.OPEN), true);
        }
        public void close() { path.closePath(); }
    }
}
