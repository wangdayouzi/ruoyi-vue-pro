package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.util.FileSystemUtils;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbArchiveService {

    private static final String FORMAT = "kb-platform-v1";
    private static final long MAX_SIZE = 95L * 1024 * 1024;
    private static final int MAX_NODES = 1000;
    private static final int MAX_ENTRIES = 5000;

    private final KbNodeService nodes;
    private final KbNodeStore nodeStore;
    private final KbSpaceService spaces;
    private final KbDocumentService documents;
    private final KbDocumentStore store;
    private final KbPrivateFiles files;
    private final KbStore audit;
    private final ObjectMapper json;
    private final KbAttributeService attributes;

    public record Manifest(String format, List<Entry> nodes, Map<String, String> files) {
    }

    public record Entry(long id, Long parentId, String title, NodeType type,
                        DocumentType documentType, boolean published, List<Revision> revisions,
                        Map<String, String> attributes, List<String> labels) {
    }

    public record Revision(String title, String body, String file) {
    }

    @Transactional(rollbackFor = Exception.class)
    public void export(Principal actor, long spaceId, boolean history, Path target) throws IOException {
        authorize(actor, spaceId);
        var visible = nodes.tree(actor, spaceId).nodes();
        if (visible.size() > MAX_NODES) throw invalidParamException("归档超出 1000 个节点");
        var entries = new LinkedHashMap<Long, Entry>();
        var names = new LinkedHashMap<String, String>();
        long[] size = {0};
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            for (var node : visible) {
                if (node.type() == NodeType.FOLDER) {
                    entries.put(node.id(), new Entry(node.id(), node.parentId(), node.title(), node.type(),
                            null, false, List.of(), Map.of(), List.of()));
                    continue;
                }
                var document = documents.get(actor, node.id());
                var raw = nodeStore.find(node.id());
                if (raw == null || raw.draft() && raw.createdBy() != actor.userId()) continue;
                boolean canDownload = node.actions().contains(Action.DOWNLOAD);
                if (document.type() == DocumentType.FILE && !canDownload) continue;
                var revisions = new ArrayList<Revision>();
                List<Long> numbers = history ? documents.versions(actor, node.id()).stream()
                        .map(KbDocumentStore.VersionHeader::versionNo).sorted().toList() : List.of(document.versionNo());
                for (long number : numbers) {
                    var version = documents.version(actor, node.id(), number);
                    KbDocumentStore.Attachment attachment = version.attachment() == null
                            ? null : documents.readAttachment(actor, node.id(), number, false);
                    String file = attachment == null ? null : addFile(zip, names, size, attachment);
                    String body = version.body();
                    if (body != null) {
                        var html = Jsoup.parseBodyFragment(body);
                        for (var image : html.select("img[src]")) {
                            if (!canDownload) {
                                image.remove();
                                continue;
                            }
                            UUID imageId = UUID.fromString(image.attr("src").substring(3));
                            String ref = addFile(zip, names, size, documents.readImage(actor, node.id(), number, imageId));
                            image.attr("src", "archive:" + ref);
                        }
                        body = html.body().html();
                    }
                    revisions.add(new Revision(version.title(), body, file));
                    if (revisions.size() > MAX_ENTRIES) throw invalidParamException("版本数量超出归档限制");
                }
                var metadata = attributes.metadata(actor, node.id());
                Map<String, String> enabledValues = new LinkedHashMap<>();
                for (var definition : metadata.definitions()) {
                    String value = metadata.values().get(definition.code());
                    if (value != null) enabledValues.put(definition.code(), value);
                }
                entries.put(node.id(), new Entry(node.id(), node.parentId(), node.title(), node.type(),
                        document.type(), document.publishedAt() != null, revisions, enabledValues, metadata.labels()));
            }
            List<Entry> manifestEntries = entries.values().stream().map(entry -> new Entry(entry.id(),
                    entries.containsKey(entry.parentId()) ? entry.parentId() : null, entry.title(), entry.type(),
                    entry.documentType(), entry.published(), entry.revisions(), entry.attributes(), entry.labels())).toList();
            byte[] manifest = json.writeValueAsBytes(new Manifest(FORMAT, manifestEntries, names));
            addSize(size, manifest.length);
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest);
            zip.closeEntry();
        }
        if (Files.size(target) > MAX_SIZE) throw invalidParamException("归档超过 95 MB");
        long count = entries.values().stream().filter(entry -> entry.type() == NodeType.DOCUMENT).count();
        boolean exportedHistory = entries.values().stream().anyMatch(entry -> entry.revisions().size() > 1);
        audit.audit(actor.userId(), actorOrganization(actor), spaceId,
                "ARCHIVE_EXPORTED_" + count + "_NODES_" + entries.size() + (exportedHistory ? "_HISTORY" : "_CURRENT"));
    }

    @Transactional(rollbackFor = Exception.class)
    public int importArchive(Principal actor, long spaceId, Long parentId, InputStream input) throws IOException {
        authorize(actor, spaceId);
        nodes.requireDestination(actor, spaceId, parentId, Action.UPLOAD);
        Path staging = Files.createTempDirectory("kb-import-");
        try {
            return importEntries(actor, spaceId, parentId, read(input, staging));
        } catch (java.util.zip.ZipException malformed) {
            throw invalidParamException("知识库归档 ZIP 无效");
        } finally {
            FileSystemUtils.deleteRecursively(staging);
        }
    }

    private int importEntries(Principal actor, long spaceId, Long parentId, Map<String, Path> files)
            throws IOException {
        Path descriptor = files.remove("manifest.json");
        if (descriptor == null) {
            throw invalidParamException("归档缺少清单，请选择由新版知识库导出的 ZIP");
        }
        Manifest manifest;
        try {
            manifest = json.readValue(descriptor.toFile(), Manifest.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw invalidParamException("知识库归档清单无效");
        }
        if (!FORMAT.equals(manifest.format()) || manifest.nodes() == null || manifest.files() == null
                || manifest.nodes().size() > MAX_NODES || !files.keySet().equals(manifest.files().keySet())) {
            throw invalidParamException("不支持的知识库归档格式");
        }
        Set<Long> ids = new HashSet<>();
        for (Entry node : manifest.nodes()) {
            if (node == null || node.id() <= 0 || !ids.add(node.id()) || node.type() == null
                    || node.title() == null || node.title().isBlank() || node.title().length() > 255
                    || node.type() == NodeType.DOCUMENT && (node.documentType() == null || node.revisions() == null
                    || node.revisions().isEmpty() || node.revisions().size() > MAX_ENTRIES
                    || node.attributes() == null || node.attributes().size() > 200 || node.labels() == null
                    || node.labels().size() > 50 || node.labels().stream().anyMatch(label ->
                    label == null || label.isBlank() || label.length() > 80))) {
                throw invalidParamException("归档节点或版本无效");
            }
        }
        Map<Long, Long> assigned = new LinkedHashMap<>();
        List<Entry> pending = new ArrayList<>(manifest.nodes());
        int count = 0;
        while (!pending.isEmpty()) {
            int remaining = pending.size();
            var iterator = pending.iterator();
            while (iterator.hasNext()) {
                var item = iterator.next();
                if (item.parentId() != null && !assigned.containsKey(item.parentId())) continue;
                Long targetParent = item.parentId() == null ? parentId : assigned.get(item.parentId());
                long id;
                if (item.type() == NodeType.FOLDER) {
                    id = nodes.createNode(actor, new KbNodeService.Create(spaceId, targetParent,
                            item.title(), UUID.randomUUID()), NodeType.FOLDER);
                } else {
                    id = importDocument(actor, spaceId, targetParent, item, manifest.files(), files);
                    count++;
                }
                assigned.put(item.id(), id);
                iterator.remove();
            }
            if (pending.size() == remaining) throw invalidParamException("归档包含循环或缺失的父节点");
        }
        audit.audit(actor.userId(), actorOrganization(actor), spaceId,
                "ARCHIVE_IMPORTED_" + count + "_NODES_" + assigned.size());
        return count;
    }

    private Long actorOrganization(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }

    private long importDocument(Principal actor, long spaceId, Long parent, Entry item,
                                Map<String, String> names, Map<String, Path> entries) throws IOException {
        Map<String, UUID> staged = new LinkedHashMap<>();
        long id = 0;
        for (int index = 0; index < item.revisions().size(); index++) {
            Revision revision = item.revisions().get(index);
            if (revision == null || revision.title() == null || revision.title().isBlank() || revision.title().length() > 255
                    || revision.body() != null && revision.body().length() > 1_000_000) {
                throw invalidParamException("归档版本无效");
            }
            boolean publish = item.published() && index == item.revisions().size() - 1;
            UUID attachment = revision.file() == null ? null
                    : stage(actor, spaceId, parent, revision.file(), names, entries, staged);
            String body = revision.body();
            if (body != null) {
                var html = Jsoup.parseBodyFragment(body);
                for (var image : html.select("img[src]")) {
                    String source = image.attr("src");
                    if (!source.startsWith("archive:")) throw invalidParamException("归档图片引用无效");
                    image.attr("src", "kb:" + stage(actor, spaceId, parent, source.substring(8), names, entries, staged));
                }
                body = html.body().html();
            }
            if (index == 0) {
                id = documents.create(actor, new KbDocumentService.Create(spaceId, parent, revision.title(),
                        UUID.randomUUID(), item.documentType(), body, attachment, false));
                var target = attributes.metadata(actor, id);
                Map<String, String> values = new LinkedHashMap<>();
                for (var definition : target.definitions()) {
                    String value = item.attributes().get(definition.code());
                    if (value != null) values.put(definition.code(), value);
                }
                if (!values.isEmpty() || !item.labels().isEmpty()) {
                    attributes.update(actor, id, new KbAttributeService.Update(target.revision(), values, item.labels()));
                }
                if (publish) documents.update(actor, id,
                        new KbDocumentService.Update(1, revision.title(), body, attachment, true));
            } else {
                documents.update(actor, id, new KbDocumentService.Update(index, revision.title(), body, attachment, publish));
            }
        }
        return id;
    }

    private UUID stage(Principal actor, long spaceId, Long parent, String ref, Map<String, String> names,
                       Map<String, Path> entries, Map<String, UUID> staged) throws IOException {
        if (!entries.containsKey(ref) || names.get(ref) == null) throw invalidParamException("归档附件缺失");
        UUID id = staged.get(ref);
        if (id != null) return id;
        try (InputStream input = Files.newInputStream(entries.get(ref))) {
            id = documents.stage(actor, spaceId, parent, names.get(ref), input).id();
        }
        staged.put(ref, id);
        return id;
    }

    private String addFile(ZipOutputStream zip, Map<String, String> names, long[] size,
                           KbDocumentStore.Attachment file) throws IOException {
        String ref = "files/" + file.id();
        if (names.containsKey(ref)) return ref;
        if (names.size() >= MAX_ENTRIES - 1) throw invalidParamException("归档附件数量超限");
        addSize(size, file.sizeBytes());
        names.put(ref, file.filename());
        zip.putNextEntry(new ZipEntry(ref));
        Files.copy(files.path(file.id()), zip);
        zip.closeEntry();
        return ref;
    }

    private Map<String, Path> read(InputStream input, Path staging) throws IOException {
        Map<String, Path> result = new LinkedHashMap<>();
        long[] used = {0};
        try (var zip = new ZipInputStream(input)) {
            boolean filesDirectorySeen = false;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() && "files/".equals(name) && !filesDirectorySeen) {
                    filesDirectorySeen = true;
                    if (zip.read() != -1) throw invalidParamException("归档目录条目包含数据");
                    continue;
                }
                if (entry.isDirectory() || !("manifest.json".equals(name) || name.matches("files/[a-f0-9-]{36}"))) {
                    throw invalidParamException("仅支持新版知识库导出的归档 ZIP，普通压缩包请解压后选择本地文件夹导入");
                }
                if (result.size() >= MAX_ENTRIES || result.containsKey(name)) {
                    throw invalidParamException("归档条目重复或数量超限");
                }
                Path target = staging.resolve(Integer.toString(result.size()));
                try (OutputStream output = Files.newOutputStream(target)) {
                    byte[] bytes = new byte[8192];
                    int size;
                    while ((size = zip.read(bytes)) != -1) {
                        addSize(used, size);
                        output.write(bytes, 0, size);
                    }
                }
                result.put(name, target);
            }
        }
        return result;
    }

    private void addSize(long[] size, long bytes) {
        size[0] += bytes;
        if (size[0] > MAX_SIZE) throw invalidParamException("归档解压后超过 95 MB");
    }

    private void authorize(Principal actor, long spaceId) {
        var space = spaces.get(actor, spaceId);
        if (!space.canManage() || !space.actions().contains(Action.ARCHIVE)) throw exception(FORBIDDEN);
    }
}
