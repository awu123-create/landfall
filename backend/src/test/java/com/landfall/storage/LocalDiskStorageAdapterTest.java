package com.landfall.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

class LocalDiskStorageAdapterTest {

    private LocalDiskStorageAdapter storageAdapter;

    @BeforeEach
    void setUp() {
        // 测试时把文件存到 target/test-uploads 目录
        storageAdapter = new LocalDiskStorageAdapter(new StorageProperties(
                Path.of("./target/test-uploads"), DataSize.ofMegabytes(50), List.of("jpg", "jpeg", "png", "mp4")));
    }

    @Test
    void shouldThrowExceptionWhenFileIsEmpty() {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "test.jpg", "image/jpeg", new byte[0]);
        BusinessException ex = assertThrows(BusinessException.class, () -> storageAdapter.upload(emptyFile, "images"));
        assertEquals(ErrorCode.FILE_EMPTY, ex.getErrorCode());
    }

    @Test
    void shouldThrowExceptionWhenExtensionNotAllowed() {
        MockMultipartFile txtFile = new MockMultipartFile("file", "test.txt", "text/plain", "hello".getBytes());
        BusinessException ex = assertThrows(BusinessException.class, () -> storageAdapter.upload(txtFile, "images"));
        assertEquals(ErrorCode.INVALID_FILE_EXTENSION, ex.getErrorCode());
    }

    @Test
    void shouldRejectFileLargerThanConfiguredLimit() {
        LocalDiskStorageAdapter tinyLimitAdapter = new LocalDiskStorageAdapter(
                new StorageProperties(Path.of("./target/test-uploads"), DataSize.ofBytes(4), List.of("jpg")));
        byte[] jpgHeader = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46};
        MockMultipartFile oversized = new MockMultipartFile("file", "big.jpg", "image/jpeg", jpgHeader);

        BusinessException ex =
                assertThrows(BusinessException.class, () -> tinyLimitAdapter.upload(oversized, "images"));
        assertEquals(ErrorCode.FILE_TOO_LARGE, ex.getErrorCode());
    }

    @Test
    void shouldThrowExceptionWhenMagicNumberMismatch() {
        // 伪造一个 .jpg，但内容是纯文本（不是真正的 jpg 二进制）
        MockMultipartFile fakeJpg = new MockMultipartFile(
                "file", "fake.jpg", "image/jpeg", "not an image".getBytes(StandardCharsets.UTF_8));
        BusinessException ex = assertThrows(BusinessException.class, () -> storageAdapter.upload(fakeJpg, "images"));
        assertEquals(ErrorCode.INVALID_FILE_HEADER, ex.getErrorCode());
    }

    @Test
    void shouldUploadRealJpgSuccessfully() {
        // 构造真实的 JPG 文件头: FF D8 FF E0
        byte[] jpgHeader = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46};
        MockMultipartFile validJpg = new MockMultipartFile("file", "real.jpg", "image/jpeg", jpgHeader);

        StorageResponse response = storageAdapter.upload(validJpg, "images");

        assertNotNull(response);
        assertNotNull(response.assetId());
        assertTrue(response.url().startsWith("/images/"));
    }

    @Test
    void store_persistsDerivedJpegEvenWhenUploadWhitelistOnlyAllowsPng() throws Exception {
        LocalDiskStorageAdapter pngOnlyAdapter = new LocalDiskStorageAdapter(
                new StorageProperties(Path.of("./target/test-uploads"), DataSize.ofMegabytes(50), List.of("png")));

        StorageResponse response = pngOnlyAdapter.store("derived-bytes".getBytes(), "JPG", "thumbs");

        assertTrue(response.url().startsWith("/thumbs/"));
        assertTrue(response.url().endsWith(".jpg"));
        assertTrue(Files.isRegularFile(
                Path.of("./target/test-uploads").resolve(response.url().replaceFirst("^/", ""))));
    }

    @Test
    void store_rejectsUnsafeExtensionCharacters() {
        for (String extension : List.of("", "../evil", "jpg;rm", " JPG")) {
            BusinessException ex = assertThrows(
                    BusinessException.class, () -> storageAdapter.store("derived".getBytes(), extension, "thumbs"));
            assertEquals(ErrorCode.INVALID_FILE_EXTENSION, ex.getErrorCode());
        }
    }

    @Test
    void upload_validatesMp4MagicThroughTricklingStream() {
        byte[] mp4Header = new byte[] {
            0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D, 0x00, 0x00, 0x02, 0x00
        };
        MultipartFile trickling =
                new FixedStreamMultipartFile("clip.mp4", mp4Header, content -> new ByteArrayInputStream(content) {
                    @Override
                    public int read(byte[] buffer, int offset, int length) {
                        return super.read(buffer, offset, Math.min(length, 2));
                    }
                });

        StorageResponse response = storageAdapter.upload(trickling, "videos");

        assertTrue(response.url().startsWith("/videos/"));
    }

    @Test
    void upload_reportsInternalErrorWhenUploadStreamFails() {
        MultipartFile broken = new FixedStreamMultipartFile("clip.mp4", new byte[16], content -> {
            throw new IOException("storage backend unavailable");
        });

        BusinessException ex = assertThrows(BusinessException.class, () -> storageAdapter.upload(broken, "videos"));

        assertEquals(ErrorCode.INTERNAL_ERROR, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("读取上传文件流失败"));
    }

    /** 固定字节内容并可控注入 getInputStream 的上传文件替身。 */
    private record FixedStreamMultipartFile(String filename, byte[] content, StreamSupplier streamSupplier)
            implements MultipartFile {

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return filename;
        }

        @Override
        public String getContentType() {
            return "application/octet-stream";
        }

        @Override
        public boolean isEmpty() {
            return content.length == 0;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public byte[] getBytes() {
            return content;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return streamSupplier.open(content);
        }

        @Override
        public void transferTo(java.io.File dest) {
            throw new UnsupportedOperationException("transferTo 不应再被存储层调用");
        }

        interface StreamSupplier {
            InputStream open(byte[] content) throws IOException;
        }
    }
}
