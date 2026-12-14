package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.IntStream;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
public class KbVideoUploads {
    private static final int CHUNK_BYTES = 8 * 1024 * 1024;
    private static final int HASH_LENGTH = 64;
    private static final String SHA256 = "[0-9a-f]{64}";
    private static final Duration RETENTION = Duration.ofHours(24);
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(KbVideoUploads.class);

    public record Upload(@Positive long spaceId, @Positive Long parentId, @NotBlank @Size(max = 255) String filename,
                         @Positive long size, @NotNull UUID uploadId, @NotBlank @Pattern(regexp = SHA256) String fingerprint) {
    }

    public record Limits(int chunkBytes, long maxBytes) {
    }

    public record Status(List<Integer> received, KbDocumentService.AttachmentView attachment) {
    }

    private final KbDocumentService documents;
    private final KbPrivateFiles files;
    private final Path root;
    private final long maxBytes;
    private final List<Object> locks = IntStream.range(0, 64).mapToObj(index -> new Object()).toList();

    public KbVideoUploads(KbDocumentService documents, KbPrivateFiles files,
                          @Value("${yudao.kb.video-max-bytes:2147483648}") long maxBytes) {
        this.documents = documents;
        this.files = files;
        this.root = files.videoUploadRoot();
        this.maxBytes = maxBytes;
    }

    public Limits limits() {
        return new Limits(CHUNK_BYTES, maxBytes);
    }

    public Status status(Principal actor, Upload upload) throws IOException {
        UUID id = authorize(actor, upload);
        return locked(id, dir -> {
            var existing = documents.stagedVideo(id);
            if (existing != null) return new Status(List.of(), existing);
            if (!Files.isDirectory(dir)) return new Status(List.of(), null);
            touch(dir);
            return new Status(IntStream.range(0, count(upload))
                    .filter(index -> Files.isRegularFile(part(dir, index))).boxed().toList(), null);
        });
    }

    public void write(Principal actor, Upload upload, int index, String sha256, long contentLength,
                      InputStream body) throws IOException {
        UUID id = authorize(actor, upload);
        if (index < 0 || index >= count(upload) || sha256 == null || !sha256.matches(SHA256)) {
            throw invalidParamException("视频分片无效");
        }
        long expected = Math.min(CHUNK_BYTES, upload.size() - (long) index * CHUNK_BYTES);
        if (contentLength >= 0 && contentLength != expected) throw invalidParamException("视频分片大小不符");
        locked(id, dir -> {
            if (documents.stagedVideo(id) != null) return null;
            Files.createDirectories(dir);
            touch(dir);
            Path temp = dir.resolve("incoming.tmp");
            try {
                var digest = digest();
                try (var output = Files.newOutputStream(temp)) {
                    output.write(sha256.getBytes(StandardCharsets.US_ASCII));
                    byte[] buffer = new byte[64 * 1024];
                    long remaining = expected;
                    while (remaining > 0) {
                        int read = body.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read < 0) throw invalidParamException("视频分片大小不符");
                        digest.update(buffer, 0, read);
                        output.write(buffer, 0, read);
                        remaining -= read;
                    }
                    if (body.read() != -1) throw invalidParamException("视频分片大小不符");
                }
                if (!sha256.equals(HexFormat.of().formatHex(digest.digest()))) {
                    throw invalidParamException("视频分片校验失败");
                }
                Files.move(temp, part(dir, index), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
            return null;
        });
    }

    public KbDocumentService.AttachmentView complete(Principal actor, Upload upload) throws IOException {
        UUID id = authorize(actor, upload);
        return locked(id, dir -> {
            var existing = documents.stagedVideo(id);
            if (existing != null) return existing;
            var fingerprint = digest();
            for (int index = 0; index < count(upload); index++) {
                Path path = part(dir, index);
                if (!Files.isRegularFile(path)) throw invalidParamException("视频还有分片未上传");
                try (var input = Files.newInputStream(path)) {
                    fingerprint.update(input.readNBytes(HASH_LENGTH));
                }
            }
            if (!upload.fingerprint().equals(HexFormat.of().formatHex(fingerprint.digest()))) {
                FileSystemUtils.deleteRecursively(dir);
                throw invalidParamException("视频文件校验失败，请重新上传");
            }
            try (var input = new SequenceInputStream(parts(dir, count(upload)))) {
                var attachment = documents.stageVideo(actor, upload.spaceId(), upload.parentId(), upload.filename(),
                        input, id, upload.size());
                try {
                    FileSystemUtils.deleteRecursively(dir);
                } catch (IOException failure) {
                    LOG.warn("无法清理已完成的视频分片", failure);
                }
                return attachment;
            }
        });
    }

    @Scheduled(cron = "${yudao.kb.video-upload-cleanup-cron:0 15 * * * *}", zone = "Asia/Shanghai")
    public void removeExpiredUploads() {
        if (!Files.isDirectory(root)) return;
        Instant cutoff = Instant.now().minus(RETENTION);
        try (var directories = Files.list(root)) {
            for (Path dir : directories.filter(Files::isDirectory).toList()) {
                if (!dir.getFileName().toString().matches("[0-9a-f-]{36}")) continue;
                locked(UUID.fromString(dir.getFileName().toString()), path -> {
                    if (Files.exists(path) && Files.getLastModifiedTime(path).toInstant().isBefore(cutoff)) {
                        UUID id = UUID.fromString(path.getFileName().toString());
                        if (documents.stagedVideo(id) == null) files.remove(id);
                        FileSystemUtils.deleteRecursively(path);
                    }
                    return null;
                });
            }
        } catch (IOException | IllegalArgumentException failure) {
            LOG.warn("无法清理过期的视频分片", failure);
        }
    }

    private UUID authorize(Principal actor, Upload upload) {
        if (!KbPrivateFiles.isVideoName(upload.filename())) throw invalidParamException("该视频格式不受支持");
        if (upload.size() <= 0 || upload.size() > maxBytes) throw invalidParamException("视频文件为空或超出上传上限");
        documents.requireUploadDestination(actor, upload.spaceId(), upload.parentId());
        String key = actor.userId() + ":" + upload.spaceId() + ":" + upload.parentId() + ":" + upload.uploadId()
                + ":" + upload.size() + ":" + upload.fingerprint() + ":" + upload.filename();
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static int count(Upload upload) {
        return Math.toIntExact((upload.size() - 1) / CHUNK_BYTES + 1);
    }

    private static Path part(Path dir, int index) {
        return dir.resolve(index + ".part");
    }

    private static void touch(Path dir) throws IOException {
        Files.setLastModifiedTime(dir, FileTime.from(Instant.now()));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Enumeration<InputStream> parts(Path dir, int count) {
        return new Enumeration<>() {
            private int next;

            @Override
            public boolean hasMoreElements() {
                return next < count;
            }

            @Override
            public InputStream nextElement() {
                if (!hasMoreElements()) throw new NoSuchElementException();
                try {
                    var stream = Files.newInputStream(part(dir, next++));
                    try {
                        stream.skipNBytes(HASH_LENGTH);
                        return stream;
                    } catch (IOException failure) {
                        stream.close();
                        throw failure;
                    }
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        };
    }

    @FunctionalInterface
    private interface UploadOperation<T> {
        T apply(Path dir) throws IOException;
    }

    private <T> T locked(UUID id, UploadOperation<T> operation) throws IOException {
        int stripe = Math.floorMod(id.hashCode(), locks.size());
        synchronized (locks.get(stripe)) {
            Files.createDirectories(root);
            try (var channel = FileChannel.open(root.resolve("lock-" + stripe),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var ignored = channel.lock()) {
                return operation.apply(root.resolve(id.toString()));
            }
        }
    }
}
