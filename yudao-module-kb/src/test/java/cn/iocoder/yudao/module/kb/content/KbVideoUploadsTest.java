package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.controller.admin.content.KbDocumentController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class KbVideoUploadsTest {
    @TempDir Path directory;

    private final KbDocumentService documents = mock(KbDocumentService.class);
    private final Principal actor = new Principal(10L, true, Set.of(), Set.of(), Set.of(), Set.of(), Set.of());

    @Test
    void uploadsOutOfOrderAndResumesAcrossServiceInstances() throws Exception {
        var files = new KbPrivateFiles(directory.toString());
        var uploads = new KbVideoUploads(documents, files, 2_147_483_648L);
        byte[] first = new byte[uploads.limits().chunkBytes()];
        byte[] header = HexFormat.of().parseHex("000000186674797069736f6d0000020069736f6d6d703432");
        System.arraycopy(header, 0, first, 0, header.length);
        byte[] last = {1, 2, 3};
        String firstHash = hash(first);
        String lastHash = hash(last);
        var upload = new KbVideoUploads.Upload(1, null, "sample.mp4", first.length + last.length,
                UUID.randomUUID(), hash((firstHash + lastHash).getBytes(StandardCharsets.US_ASCII)));
        when(documents.stageVideo(eq(actor), eq(1L), isNull(), eq("sample.mp4"), any(), any(),
                eq(upload.size()))).thenAnswer(call -> {
            var staged = files.saveVideo("sample.mp4", call.<InputStream>getArgument(4),
                    call.getArgument(5), upload.size());
            var result = new KbDocumentService.AttachmentView(staged.id(), staged.filename(), staged.mime(), staged.size());
            when(documents.stagedVideo(staged.id())).thenReturn(result);
            return result;
        });
        uploads.write(actor, upload, 1, lastHash, last.length, new ByteArrayInputStream(last));
        var restarted = new KbVideoUploads(documents, files, 2_147_483_648L);
        assertEquals(List.of(1), restarted.status(actor, upload).received());
        assertThrows(ServiceException.class, () -> restarted.complete(actor, upload));
        restarted.write(actor, upload, 0, firstHash, first.length, new ByteArrayInputStream(first));
        var completed = restarted.complete(actor, upload);
        assertEquals("video/mp4", completed.contentType());
        assertEquals(upload.size(), Files.size(files.path(completed.id())));
        byte[] result = Files.readAllBytes(files.path(completed.id()));
        assertArrayEquals(last, Arrays.copyOfRange(result, first.length, result.length));
        assertEquals(completed, uploads.status(actor, upload).attachment());
        assertEquals(completed, uploads.complete(actor, upload));
        verify(documents, times(1)).stageVideo(any(), anyLong(), any(), anyString(), any(), any(), anyLong());
    }

    @Test
    void rejectsCorruptChunksAndMislabelledVideo() throws Exception {
        var files = new KbPrivateFiles(directory.toString());
        var uploads = new KbVideoUploads(documents, files, 100);
        byte[] text = "This is text, not video.".getBytes(StandardCharsets.UTF_8);
        String digest = hash(text);
        var upload = new KbVideoUploads.Upload(1, null, "text.webm", text.length, UUID.randomUUID(),
                hash(digest.getBytes(StandardCharsets.US_ASCII)));
        assertThrows(ServiceException.class, () -> uploads.write(actor, upload, 0, "0".repeat(64),
                text.length, new ByteArrayInputStream(text)));
        assertTrue(uploads.status(actor, upload).received().isEmpty());
        var id = UUID.randomUUID();
        assertThrows(ServiceException.class,
                () -> files.saveVideo("text.webm", new ByteArrayInputStream(text), id, text.length));
        assertFalse(Files.exists(files.path(id)));
    }

    @Test
    void detectsOtherSupportedVideoContainers() throws Exception {
        var files = new KbPrivateFiles(directory.toString());
        assertMedia(files, "video.webm", "video/webm",
                "1a45dfa39f4286810142f7810142f2810442f381084282847765626d4287810242858102");
        assertMedia(files, "video.mkv", "video/x-matroska",
                "1a45dfa3a34286810142f7810142f2810442f381084282886d6174726f736b614287810242858102");
        assertMedia(files, "video.mov", "video/quicktime", "0000001466747970717420200000000071742020");
        assertMedia(files, "video.avi", "video/x-msvideo", "524946460400000041564920");
        assertMedia(files, "video.m4v", "video/mp4", "000000186674797069736f6d0000020069736f6d6d703432");
    }

    @Test
    void bindsChunkMetadataAndStreamsByteRanges() throws Exception {
        var files = new KbPrivateFiles(directory.toString());
        var uploads = new KbVideoUploads(documents, files, 2_147_483_648L);
        var playback = mock(KbVideoPlayback.class);
        var identity = mock(KbIdentityService.class);
        when(identity.resolve(10L)).thenReturn(actor);
        var mvc = MockMvcBuilders.standaloneSetup(new KbDocumentController(documents, identity, files,
                null, null, uploads, playback)).build();
        UUID uploadId = UUID.randomUUID();
        byte[] bytes = {10, 20, 30, 40, 50};
        String sha = hash(bytes);
        String fingerprint = hash(sha.getBytes(StandardCharsets.US_ASCII));
        var user = new LoginUser();
        user.setId(actor.userId());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
        try {
            mvc.perform(put("/kb/document/video-upload/chunk").contentType("application/octet-stream")
                            .param("spaceId", "1").param("filename", "test.mp4").param("size", "5")
                            .param("uploadId", uploadId.toString()).param("fingerprint", fingerprint)
                            .param("index", "0").param("sha256", sha).content(bytes))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
            assertEquals(List.of(0), uploads.status(actor,
                    new KbVideoUploads.Upload(1, null, "test.mp4", 5, uploadId, fingerprint)).received());
        } finally {
            SecurityContextHolder.clearContext();
        }

        UUID attachmentId = UUID.randomUUID();
        Files.write(files.path(attachmentId), bytes);
        var attachment = new KbDocumentStore.Attachment(attachmentId, 10, 1, null, "test.mp4",
                "video/mp4", bytes.length, 2L, Instant.now());
        when(playback.resolve("test")).thenReturn(new KbVideoPlayback.Source(attachment, true));
        mvc.perform(get("/kb/document/video-source").param("ticket", "test").header("Range", "bytes=1-3"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 1-3/5"))
                .andExpect(content().bytes(new byte[]{20, 30, 40}));
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void assertMedia(KbPrivateFiles files, String filename, String type, String hex) throws Exception {
        byte[] bytes = HexFormat.of().parseHex(hex);
        assertEquals(type, files.saveVideo(filename, new ByteArrayInputStream(bytes), UUID.randomUUID(), bytes.length).mime());
    }
}
