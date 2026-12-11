package com.landfall.storage;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
public class LocalDiskStorageAdapter implements StorageAdapter {

    private final Path rootLocation;
    private final long maxFileSizeBytes;
    private final List<String> allowedExtensions;

    // 使用构造器注入，落盘目录与准入约束统一来自 landfall.storage.*
    public LocalDiskStorageAdapter(StorageProperties properties) {
        this.rootLocation = properties.localPath().toAbsolutePath().normalize();
        this.maxFileSizeBytes = properties.maxFileSize().toBytes();
        this.allowedExtensions = properties.allowedExtensions();
    }

    @Override
    public StorageResponse upload(MultipartFile file, String folder) {
        // 1. 空文件校验
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.FILE_EMPTY);
        }

        // 2. 大小校验
        if (file.getSize() > maxFileSizeBytes) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }

        // 3. 扩展名校验
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }
        String extension = getExtension(originalFilename);
        if (!allowedExtensions.contains(extension)) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }

        // 4. 魔数校验（防伪造扩展名）
        if (!isValidMagicNumber(file, extension)) {
            throw new BusinessException(ErrorCode.INVALID_FILE_HEADER);
        }

        // 5. 生成 UUIDv7 后落盘：先写同目录隐藏临时文件再原子 move，避免半截文件对外可见
        StorageResponse stored = allocate(folder, extension, file.getSize());
        Path targetFile = resolveFileWithinRoot(stored.url());

        try {
            Files.createDirectories(targetFile.getParent());
            Path tempFile = Files.createTempFile(targetFile.getParent(), ".upload-", ".tmp");
            try (InputStream input = file.getInputStream()) {
                Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tempFile);
            }
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件落盘失败: " + e.getMessage());
        }

        return new StorageResponse(stored.assetId(), stored.url(), file.getContentType(), file.getSize());
    }

    @Override
    public StorageResponse store(byte[] content, String extension, String folder) {
        if (content == null || content.length == 0) {
            throw new BusinessException(ErrorCode.FILE_EMPTY);
        }
        String normalizedExtension = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        // 服务端派生文件（如 jpg 缩略图）不校验用户上传白名单，仅约束安全字符集，
        // 避免配置只允许 png 上传时缩略图无法落盘。
        if (!normalizedExtension.matches("[a-z0-9]+")) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }

        StorageResponse stored = allocate(folder, normalizedExtension, content.length);
        Path targetFile = resolveFileWithinRoot(stored.url());

        try {
            Files.createDirectories(targetFile.getParent());
            Path tempFile = Files.createTempFile(targetFile.getParent(), ".upload-", ".tmp");
            try {
                Files.write(tempFile, content);
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tempFile);
            }
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件落盘失败: " + e.getMessage());
        }

        return stored;
    }

    @Override
    public void delete(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        Path targetFile = resolveFileWithinRoot(url);
        try {
            Files.deleteIfExists(targetFile);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件清理失败: " + e.getMessage());
        }
    }

    private StorageResponse allocate(String folder, String extension, long size) {
        String assetId = UuidV7Generator.generate().toString();
        String fileName = assetId + "." + extension;
        return new StorageResponse(assetId, "/" + folder + "/" + fileName, null, size);
    }

    // 所有相对路径统一经此解析并做前缀校验，防止目录穿越
    private Path resolveFileWithinRoot(String url) {
        Path file = this.rootLocation.resolve(url.replaceFirst("^/", "")).normalize();
        if (!file.startsWith(this.rootLocation)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法路径");
        }
        return file;
    }

    private String getExtension(String filename) {
        int dotIndex = filename.lastIndexOf('.');
        if (dotIndex < 0) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }
        return filename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    }

    // 核心：文件头魔数校验
    private boolean isValidMagicNumber(MultipartFile file, String extension) {
        // readNBytes 循环读满，防止底层流短读导致合法魔数被误判。
        byte[] header;
        try (InputStream is = file.getInputStream()) {
            header = is.readNBytes(8);
        } catch (IOException e) {
            // 读流失败是基础设施故障，不伪装成用户上传的魔数错误。
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取上传文件流失败");
        }
        return switch (extension) {
                // JPG 开头是 FF D8 FF
            case "jpg", "jpeg" -> header.length >= 3
                    && (header[0] == (byte) 0xFF)
                    && (header[1] == (byte) 0xD8)
                    && (header[2] == (byte) 0xFF);
                // PNG 开头是 89 50 4E 47
            case "png" -> header.length >= 4
                    && (header[0] == (byte) 0x89)
                    && (header[1] == (byte) 0x50)
                    && (header[2] == (byte) 0x4E)
                    && (header[3] == (byte) 0x47);
                // MP4 第 5-8 个字节是 'f' 't' 'y' 'p'
            case "mp4" -> header.length >= 8
                    && (header[4] == 'f')
                    && (header[5] == 't')
                    && (header[6] == 'y')
                    && (header[7] == 'p');
            default -> false;
        };
    }
}
