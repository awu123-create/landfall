package com.landfall.storage;

/**
 * 对象存储 HEAD 元数据摘要。
 */
public record ObjectInfo(long sizeBytes, String contentType) {}
