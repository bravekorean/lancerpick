package com.example.lancerpick.order.media;

import com.example.lancerpick.common.file.FileStorage;
import com.example.lancerpick.product.media.ProductMediaKind;
import com.example.lancerpick.product.media.ProductMediaUploadService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class OrderMediaUploadService {
    private final OrderMediaTransactions transactions;
    private final FileStorage storage;

    public record Uploaded(String id, long size, String contentType) {}

    public Uploaded upload(long memberId, long targetId, OrderMediaPurpose purpose, MultipartFile file) {
        var result = ProductMediaUploadService.store(
                storage,
                ProductMediaKind.IMAGE,
                file,
                (name, type, size, hash) -> transactions.reserve(memberId, targetId, purpose, type, size, hash),
                OrderMedia::storageKey,
                transactions::markUploaded);
        return new Uploaded(result.id(), result.size(), result.contentType());
    }
}
