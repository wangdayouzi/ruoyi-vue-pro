package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper.FileIndex;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;

import static cn.iocoder.yudao.module.quality.service.export.QualityReportPath.sha256;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Private, rebuildable files. No user-supplied paths or public file URLs. */
@Component
@Slf4j
public class QualityFileStorage {
    private final QualityFileMapper fileMapper;
    private final Path root;

    public QualityFileStorage(QualityFileMapper fileMapper, @Value("${yudao.quality.archive-root}") String directory) {
        this.fileMapper = fileMapper;
        this.root = Path.of(directory).normalize();
        if (!root.isAbsolute() || root.getParent() == null)
            throw new IllegalArgumentException("请使用独立的绝对目录作为 QC 报告存储根目录");
    }

    record Key(long tenant, long version, String reportNo, QualityReportPath path, String format) {
        String relative() {
            // 旧缓存曾按下载日把未登记的发现项写入延期表，不能用于新口径。浏览器归档路径不受影响。
            return "render-v2/" + tenant + "/" + path.cacheDirectory() + "/" + path.filename() + "." + format;
        }
    }

    byte[] read(Key key) {
        try {
            FileIndex expected = fileMapper.selectIndex(key.tenant(), key.version(), key.format(), key.relative());
            if (expected == null) return null;
            Path file = resolve(key, false);
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) != expected.byteSize()) return null;
            try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                byte[] bytes = in.readNBytes(Math.toIntExact(expected.byteSize()));
                if (bytes.length == expected.byteSize() && in.read() == -1 && expected.sha256().equals(sha256(bytes)))
                    return bytes;
            }
            log.warn("QC 文件校验失败，将重新生成，版本 {} 格式 {}", key.version(), key.format());
        } catch (NoSuchFileException ignored) {
            // The report can be rebuilt from its immutable snapshot.
        } catch (IOException | RuntimeException ex) {
            log.warn("QC 文件读取失败，版本 {} 格式 {}", key.version(), key.format(), ex);
        }
        return null;
    }

    @Transactional
    public void save(Key key, byte[] data, LocalDateTime generatedAt) {
        try {
            Path file = resolve(key, true);
            Path tmp = Files.createTempFile(file.getParent(), ".qc-", ".part");
            try {
                Files.write(tmp, data);
                // 转换和写临时文件期间不占报告行锁。只在替换文件和登记索引前核对发号。
                if (fileMapper.lockReportNumber(key.tenant(), key.version(), key.reportNo()) == null) return;
                try {
                    Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp, file, REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            fileMapper.upsert(key.tenant(), key.version(), key.format(), key.relative(),
                    new FileIndex(data.length, sha256(data)), generatedAt);
        } catch (IOException | RuntimeException ex) {
            log.warn("QC 文件暂未保存，下次可重试，版本 {} 格式 {}", key.version(), key.format(), ex);
        }
    }

    private Path resolve(Key key, boolean create) throws IOException {
        Path target = root.resolve(key.relative()).normalize();
        if (!target.startsWith(root)) throw new IOException("无效的报告路径");
        if (create) Files.createDirectories(root);
        Path current = root;
        for (Path part : root.relativize(target.getParent())) {
            current = current.resolve(part);
            if (create && !Files.exists(current, NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException concurrent) {
                    // Another writer created it. Check its type below.
                }
            }
            if (!Files.isDirectory(current, NOFOLLOW_LINKS)) throw new NoSuchFileException(current.toString());
        }
        if (Files.isSymbolicLink(target)) throw new IOException("报告文件不能为符号链接");
        return target;
    }
}
