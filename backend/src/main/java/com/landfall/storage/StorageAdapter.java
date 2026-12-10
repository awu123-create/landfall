package com.landfall.storage;

import org.springframework.web.multipart.MultipartFile;

/**
 * 存储适配器接口：负责把文件落盘并返回访问信息。
 */
public interface StorageAdapter {

    /**
     * 上传用户提供的文件，执行大小、扩展名与文件头魔数校验。
     *
     * @param file   Spring 的 MultipartFile
     * @param folder 存储的业务目录（如 "images"、"videos"）
     * @return 落盘结果
     */
    StorageResponse upload(MultipartFile file, String folder);

    /**
     * 写入服务端派生的文件（如缩略图），内容可信，因此不重复做魔数校验。
     *
     * @param content   文件字节
     * @param extension 小写扩展名（如 "jpg"）
     * @param folder    存储的业务目录（如 "thumbs"）
     * @return 落盘结果
     */
    StorageResponse store(byte[] content, String extension, String folder);

    /**
     * 删除已落盘文件，文件不存在时静默返回；供落库失败时补偿清理孤儿文件。
     *
     * @param url {@link StorageResponse#url()} 返回的相对路径
     */
    void delete(String url);
}
