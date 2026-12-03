package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class MediaFileService {

    private final JdbcTemplate jdbcTemplate;
    private final Path rootLocation;

    MediaFileService(JdbcTemplate jdbcTemplate, @Value("${landfall.storage.local-path:./uploads}") String localPath) {
        this.jdbcTemplate = jdbcTemplate;
        this.rootLocation = Paths.get(localPath).toAbsolutePath().normalize();
    }

    Resource loadImage(UUID assetId) {
        List<String> rawUrls = jdbcTemplate.query(
                "SELECT raw_url FROM media_assets WHERE id = ?::uuid AND media_type = 'IMAGE'",
                (rs, rowNum) -> rs.getString("raw_url"),
                assetId.toString());
        if (rawUrls.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        Path file = rootLocation.resolve(rawUrls.get(0).replaceFirst("^/", "")).normalize();
        if (!file.startsWith(rootLocation) || !Files.isRegularFile(file)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        return new FileSystemResource(file);
    }
}
