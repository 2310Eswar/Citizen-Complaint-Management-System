package com.civic.complaints.service.storage;

public interface StorageService {

    record StoredFilePair(String storedFilename, String thumbnailFilename) {}

    StoredFilePair storeComplaintPhoto(byte[] fullBytes, String extension, byte[] thumbnailWebpBytes);

    byte[] read(String storedFilename);

    void deleteQuietly(String storedFilename);
}
