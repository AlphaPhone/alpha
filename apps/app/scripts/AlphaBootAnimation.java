// spec/app/image/index.md, "The branding packet is staged only into a production Pixel 10a"
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/** Headless source-file tool for the Alpha native Pixel suite. The first firmware splash is independent. */
public final class AlphaBootAnimation {
    private static final int FRAMES = 24;
    private static final String TRIM = "800x480+140+972\n";

    private static Path2D emblem(Path svg) throws IOException {
        String source = Files.readString(svg);
        var path = Pattern.compile("<path\\b[^>]*?\\bd=\"([^\"]+)\"").matcher(source);
        if (!source.contains("viewBox=\"0 0 120 120\"") || !path.find()) throw new IOException("Missing Alpha emblem");
        String edges = path.group(1);
        if (path.find() || !edges.matches("[MLHVlhvz0-9.,\\s-]+")) throw new IOException("Unexpected Alpha emblem geometry");
        String[] tokens = edges.replaceAll("([A-Za-z])", " $1 ").replace("-", " -").trim().split("[,\\s]+");
        var mark = new Path2D.Double();
        char op = 0;
        for (int n = 0; n < tokens.length;) {
            if (Character.isLetter(tokens[n].charAt(0))) op = tokens[n++].charAt(0);
            var last = mark.getCurrentPoint();
            switch (op) {
                case 'M' -> {
                    mark.moveTo(Double.parseDouble(tokens[n++]), Double.parseDouble(tokens[n++]));
                    op = 'L';
                }
                case 'L' -> mark.lineTo(Double.parseDouble(tokens[n++]), Double.parseDouble(tokens[n++]));
                case 'l' -> mark.lineTo(last.getX() + Double.parseDouble(tokens[n++]), last.getY() + Double.parseDouble(tokens[n++]));
                case 'H', 'h' -> mark.lineTo((op == 'h' ? last.getX() : 0) + Double.parseDouble(tokens[n++]), last.getY());
                case 'V', 'v' -> mark.lineTo(last.getX(), (op == 'v' ? last.getY() : 0) + Double.parseDouble(tokens[n++]));
                case 'z' -> { mark.closePath(); op = 0; }
                default -> throw new IOException("Unsupported emblem command");
            }
        }
        return mark;
    }

    private static byte[] frame(Path2D mark, Font font, int index) throws IOException {
        var picture = new BufferedImage(800, 480, BufferedImage.TYPE_INT_RGB);
        var g = picture.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.BLUE);
            g.fillRect(0, 0, picture.getWidth(), picture.getHeight());
            double reveal = Math.max(0.0, Math.min(1.0, (index - 7) / 14.0));
            double t = reveal * reveal * (3.0 - 2.0 * reveal);
            var transform = AffineTransform.getTranslateInstance(280, 120 - 68 * t);
            transform.scale(2, 2);
            g.setColor(Color.WHITE);
            g.fill(transform.createTransformedShape(mark));
            if (t > 0) {
                var title = font.createGlyphVector(g.getFontRenderContext(), "Alpha Phone").getOutline();
                var bounds = title.getBounds2D();
                g.setColor(new Color(255, 255, 255, (int) Math.round(255 * t)));
                g.translate(400 - bounds.getCenterX(), 374 - 14 * t - bounds.getCenterY());
                g.fill(title);
            }
        } finally {
            g.dispose();
        }
        var png = new ByteArrayOutputStream();
        if (!ImageIO.write(picture, "png", png)) throw new IOException("No PNG writer");
        return png.toByteArray();
    }

    private static void store(ZipOutputStream out, String name, byte[] data) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.length);
        var crc = new CRC32();
        crc.update(data);
        entry.setCrc(crc.getValue());
        out.putNextEntry(entry);
        out.write(data);
        out.closeEntry();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Usage: AlphaBootAnimation MARK.svg FONT.ttf OUTPUT.zip");
        var mark = emblem(Path.of(args[0]));
        var font = Font.createFont(Font.TRUETYPE_FONT, Path.of(args[1]).toFile()).deriveFont(76f);
        if (font.canDisplayUpTo("Alpha Phone") != -1) throw new IOException("Missing Alpha Phone glyph");
        ImageIO.setUseCache(false);
        try (var out = new ZipOutputStream(Files.newOutputStream(Path.of(args[2])))) {
            String desc = "1080 2424 30\np 1 0 part0 #0000FF\np 0 29 part1 #0000FF\n";
            store(out, "desc.txt", desc.getBytes(StandardCharsets.US_ASCII));
            store(out, "part0/trim.txt", TRIM.repeat(FRAMES).getBytes(StandardCharsets.US_ASCII));
            byte[] last = null;
            for (int i = 0; i < FRAMES; i++) {
                last = frame(mark, font, i);
                store(out, String.format(Locale.ROOT, "part0/%04d.png", i), last);
            }
            store(out, "part1/trim.txt", TRIM.getBytes(StandardCharsets.US_ASCII));
            store(out, "part1/0000.png", last);
        }
    }
}
