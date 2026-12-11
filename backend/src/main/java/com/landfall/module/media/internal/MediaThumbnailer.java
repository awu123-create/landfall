package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * 用 JDK 自带 ImageIO 生成瀑布流缩略图，不引入额外图像库依赖。
 *
 * <p>任何解码/编码失败都返回 {@code null}，上传流程回退为直接使用原图，不因缩略图失败阻断发布。
 */
@Component
class MediaThumbnailer {

    // 防御解压炸弹：超过 8000 万像素的原图不再生成缩略图，避免堆内存被单张图片打爆
    private static final long MAX_SOURCE_PIXELS = 80_000_000L;
    private static final float JPEG_QUALITY = 0.82f;

    Thumbnail generate(InputStream source, int maxEdge) {
        ImageInputStream input;
        try {
            input = ImageIO.createImageInputStream(source);
        } catch (IOException ex) {
            return null;
        }
        if (input == null) {
            return null;
        }
        try (input) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                // 先读文件头宽高：巨图在解码前直接拒绝，绝不把像素载入堆内存。
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_SOURCE_PIXELS) {
                    throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "图片像素尺寸超出上限");
                }
                int subsampling = Math.max(1, Math.max(width, height) / Math.max(1, maxEdge * 2));
                ImageReadParam params = reader.getDefaultReadParam();
                params.setSourceSubsampling(subsampling, subsampling, 0, 0);
                BufferedImage image = reader.read(0, params);
                if (image == null) {
                    return null;
                }
                byte[] content = encodeJpeg(scale(image, maxEdge));
                return new Thumbnail(content, width, height);
            } finally {
                reader.dispose();
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (IOException ex) {
            return null;
        }
    }

    private static BufferedImage scale(BufferedImage source, int maxEdge) {
        int width = source.getWidth();
        int height = source.getHeight();
        double scale = Math.min(1.0d, (double) maxEdge / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));

        // 统一铺白底再绘制，避免带透明通道的 PNG 转 JPEG 后出现黑块
        BufferedImage target = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, targetWidth, targetHeight);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static byte[] encodeJpeg(BufferedImage image) throws IOException {
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("no jpeg writer available");
        }
        ImageWriter writer = writers.next();
        ImageWriteParam params = writer.getDefaultWriteParam();
        params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        params.setCompressionQuality(JPEG_QUALITY);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ImageOutputStream output = ImageIO.createImageOutputStream(buffer)) {
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), params);
        } finally {
            writer.dispose();
        }
        return buffer.toByteArray();
    }

    /** 缩略图字节 + 原图像素尺寸（原图尺寸用于 metadata 与详情页占位）。 */
    record Thumbnail(byte[] content, int sourceWidth, int sourceHeight) {}
}
