package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.storage.StorageProperties;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 媒体字节流读取：原始文件、缩略图、视频封面，支持 HTTP Range（206）分段读取。
 *
 * <p>流层不校验登录态与作品可见性（浏览器原生 {@code <video>} 无法附加 Authorization 头），
 * 可见性由详情接口下发 URL 时经 {@code PostAccessPolicy} 把关；素材 ID 为 UUIDv7，不可枚举。
 */
@Service
class MediaStreamService {

    private static final String ACCEPT_RANGES_VALUE = "bytes";

    private final JdbcTemplate jdbcTemplate;
    private final Path rootLocation;

    MediaStreamService(JdbcTemplate jdbcTemplate, StorageProperties storageProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.rootLocation = storageProperties.localPath().toAbsolutePath().normalize();
    }

    ResponseEntity<Resource> openRaw(UUID assetId, String rangeHeader) {
        MediaAssetRow asset = loadAsset(assetId);
        return respond(resolveFile(asset.rawUrl(), ErrorCode.MEDIA_ASSET_NOT_FOUND), rangeHeader);
    }

    ResponseEntity<Resource> openThumb(UUID assetId) {
        MediaAssetRow asset = loadAsset(assetId);
        return respond(resolveDerivedFile(asset.thumbUrl()), null);
    }

    ResponseEntity<Resource> openCover(UUID assetId) {
        MediaAssetRow asset = loadAsset(assetId);
        return respond(resolveDerivedFile(asset.coverUrl()), null);
    }

    private ResponseEntity<Resource> respond(Path file, String rangeHeader) {
        long size = fileSize(file);
        MediaType mediaType =
                MediaTypeFactory.getMediaType(file.getFileName().toString()).orElse(MediaType.APPLICATION_OCTET_STREAM);
        Optional<MediaRange> range = MediaRange.parse(rangeHeader, size);

        if (range.isEmpty()) {
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.ACCEPT_RANGES, ACCEPT_RANGES_VALUE)
                    .contentLength(size)
                    .body(new FileSystemResource(file));
        }

        MediaRange resolved = range.get();
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .contentType(mediaType)
                .header(HttpHeaders.ACCEPT_RANGES, ACCEPT_RANGES_VALUE)
                .header(HttpHeaders.CONTENT_RANGE, resolved.contentRangeHeader())
                .contentLength(resolved.length())
                .body(new FileSlice(file, resolved.start(), resolved.length()));
    }

    private MediaAssetRow loadAsset(UUID assetId) {
        List<MediaAssetRow> rows = jdbcTemplate.query(
                "SELECT raw_url, thumb_url, cover_url FROM media_assets WHERE id = ?::uuid",
                (rs, rowNum) -> new MediaAssetRow(
                        rs.getString("raw_url"), rs.getString("thumb_url"), rs.getString("cover_url")),
                assetId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
        return rows.get(0);
    }

    private Path resolveFile(String url, ErrorCode missingCode) {
        Path file = rootLocation.resolve(url.replaceFirst("^/", "")).normalize();
        if (!file.startsWith(rootLocation) || !Files.isRegularFile(file)) {
            throw new BusinessException(missingCode);
        }
        return file;
    }

    private Path resolveDerivedFile(String url) {
        if (url == null || url.isBlank()) {
            throw new BusinessException(ErrorCode.MEDIA_DERIVED_NOT_FOUND);
        }
        return resolveFile(url, ErrorCode.MEDIA_DERIVED_NOT_FOUND);
    }

    private long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
    }

    private record MediaAssetRow(String rawUrl, String thumbUrl, String coverUrl) {}

    /** 文件切片资源：只读取 {@code [start, start + length)} 区间，避免把整个视频读进内存。 */
    private static final class FileSlice extends AbstractResource {

        private final Path path;
        private final long start;
        private final long length;

        private FileSlice(Path path, long start, long length) {
            this.path = path;
            this.start = start;
            this.length = length;
        }

        @Override
        public String getDescription() {
            return path + " (bytes " + start + "-" + (start + length - 1) + ")";
        }

        @Override
        public InputStream getInputStream() throws IOException {
            FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
            try {
                channel.position(start);
            } catch (IOException | RuntimeException ex) {
                try {
                    channel.close();
                } catch (IOException closeEx) {
                    ex.addSuppressed(closeEx);
                }
                throw ex;
            }
            return new BoundedInputStream(Channels.newInputStream(channel), length);
        }

        @Override
        public long contentLength() {
            return length;
        }

        @Override
        public String getFilename() {
            return path.getFileName().toString();
        }

        @Override
        public boolean exists() {
            return Files.isRegularFile(path);
        }
    }

    /** 把底层文件流限制在指定字节数内，读到上限即自然结束。 */
    private static final class BoundedInputStream extends FilterInputStream {

        private long remaining;

        private BoundedInputStream(InputStream source, long limit) {
            super(source);
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int value = super.read();
            if (value >= 0) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int read = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public long skip(long count) throws IOException {
            long skipped = super.skip(Math.min(count, remaining));
            remaining -= skipped;
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }
    }
}
