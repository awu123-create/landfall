package com.landfall.storage;

import jakarta.validation.constraints.NotEmpty;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体存储的落盘目录与准入约束，统一由 {@code landfall.storage.*} 外部化配置驱动。
 *
 * <p>默认值与迁移 {@code V003} 的 50MB / jpg、jpeg、png、mp4 约束保持一致；缺省字段在压缩构造器内归一化，
 * 使 {@code new LocalDiskStorageAdapter(...)} 的测试构造无需依赖 Spring 容器。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.storage")
public record StorageProperties(Path localPath, DataSize maxFileSize, @NotEmpty List<String> allowedExtensions) {

    public StorageProperties {
        localPath = localPath == null ? Path.of("./uploads") : localPath;
        maxFileSize = maxFileSize == null ? DataSize.ofMegabytes(50) : maxFileSize;
        allowedExtensions =
                allowedExtensions == null ? List.of("jpg", "jpeg", "png", "mp4") : List.copyOf(allowedExtensions);
    }
}
