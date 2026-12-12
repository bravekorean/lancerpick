package com.example.lancerpick.common.file;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Optional;

/**
 * 로컬 개발용 저장소. 기본 위치는 실행 디렉터리의 {@code file/}(백엔드 폴더에서 실행하면 {@code LancerPick/file/}, Git 제외).
 * 계약서 PDF 저장소와 같은 방어를 쓴다: 서버 UUID 키만 허용, 임시 파일→원자적 이동, 덮어쓰기·경로 탈출·심볼릭 링크 차단.
 */
public class LocalFileStorage implements FileStorage {
    private final Path root;

    public LocalFileStorage(String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public void put(String key, Path source, long size, String contentType, String cacheControl) throws IOException {
        Path target = resolve(key);
        Path directory = target.getParent();
        checkAncestors(directory);
        Files.createDirectories(directory);
        checkAncestors(directory);
        Path temporary = Files.createTempFile(directory, ".upload-", ".tmp");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            if (Files.size(temporary) != size) throw new IOException("Size mismatch");
            // 덮어쓰지 않는다(REPLACE_EXISTING 없음). 같은 키는 업로드 행 하나에만 속한다.
            Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public void delete(String key) throws IOException {
        Path target = resolve(key);
        checkAncestors(target.getParent());
        if (Files.isSymbolicLink(target)) throw new IOException("Invalid file");
        Files.deleteIfExists(target);
    }

    @Override
    public InputStream open(String key) throws IOException {
        Path target = resolve(key);
        checkAncestors(target.getParent());
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing file");
        return Files.newInputStream(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public Optional<URI> presignedGet(String key, Duration ttl) {
        return Optional.empty();
    }

    private Path resolve(String key) throws IOException {
        Path target = root.resolve(FileStorage.requireKey(key)).normalize();
        if (!target.startsWith(root) || !target.getParent().getParent().equals(root))
            throw new IOException("Invalid storage key");
        return target;
    }

    private static void checkAncestors(Path directory) throws IOException {
        for (Path p = directory; p != null; p = p.getParent()) {
            if (Files.isSymbolicLink(p)) throw new IOException("Symbolic directory not allowed");
        }
    }
}
