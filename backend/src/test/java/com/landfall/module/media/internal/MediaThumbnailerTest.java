package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class MediaThumbnailerTest {

    private final MediaThumbnailer thumbnailer = new MediaThumbnailer();

    @Test
    void generate_scalesWithinMaxEdgeAndKeepsSourceDimensions() throws Exception {
        BufferedImage source = new BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        ImageIO.write(source, "png", encoded);

        MediaThumbnailer.Thumbnail thumbnail =
                thumbnailer.generate(new ByteArrayInputStream(encoded.toByteArray()), 640);

        assertNotNull(thumbnail);
        assertEquals(1600, thumbnail.sourceWidth());
        assertEquals(1200, thumbnail.sourceHeight());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(thumbnail.content()));
        assertNotNull(decoded);
        assertTrue(Math.max(decoded.getWidth(), decoded.getHeight()) <= 640);
    }

    @Test
    void generate_keepsSmallImageAtOriginalPixelSize() throws Exception {
        BufferedImage source = new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        ImageIO.write(source, "png", encoded);

        MediaThumbnailer.Thumbnail thumbnail =
                thumbnailer.generate(new ByteArrayInputStream(encoded.toByteArray()), 640);

        assertNotNull(thumbnail);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(thumbnail.content()));
        assertNotNull(decoded);
        assertEquals(320, decoded.getWidth());
        assertEquals(200, decoded.getHeight());
    }

    @Test
    void generate_returnsNullForNonImageContent() {
        byte[] notAnImage = "this is not an image".getBytes(StandardCharsets.UTF_8);
        assertNull(thumbnailer.generate(new ByteArrayInputStream(notAnImage), 640));
    }
}
