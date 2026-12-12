package com.landfall.storage;

/** 内存实现与真实 S3 实现共享同一套 {@link StorageAdapterContract} 契约语义。 */
class FakeStorageAdapterContractTest implements StorageAdapterContract {

    private final FakeStorageAdapter fake = new FakeStorageAdapter();

    @Override
    public StorageAdapter adapter() {
        return fake;
    }

    @Override
    public void seed(String objectKey, String contentType, byte[] content) {
        fake.putObject(objectKey, contentType, content);
    }
}
