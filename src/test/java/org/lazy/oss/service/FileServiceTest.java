package org.lazy.oss.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.config.ContextResolver;
import org.lazy.oss.config.OssProperties;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.FileStorage;
import org.lazy.oss.io.SqliteDatabase;
import org.lazy.oss.io.RemoteFileDownloader;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.io.repository.BigFileRepository;
import org.lazy.oss.io.repository.FileCatalog;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.impl.ConfigServiceImpl;
import org.lazy.oss.service.impl.DataRootServiceImpl;
import org.lazy.oss.service.impl.FileServiceImpl;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;

import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileServiceTest {

    @TempDir
    Path root;

    private final List<SqliteDatabase> opened = new ArrayList<>();

    @AfterEach
    void closeDatabases() {
        for (SqliteDatabase database : opened) {
            database.close();
        }
    }

    @Test
    void uploadsFileToRepositoryAndFileJson() throws Exception {
        Ctx ctx = ctx();
        byte[] bytes = "hello oss".getBytes(StandardCharsets.UTF_8);

        FileVO file = upload(ctx, bytes, "a.txt");

        assertTrue(file.fileId().matches("oss-file-\\d{8}-\\d+"), file.fileId());
        assertEquals("a.txt", file.fileName());
        assertEquals("pet", file.bucket());
        assertEquals("images", file.project());
        assertEquals(bytes.length, file.size());
        assertEquals(md5(bytes), file.md5());
        assertEquals("http://localhost:4122/api/file/preview/a.txt", file.previewUrl());
        assertEquals("http://localhost:4122/api/file/download/a.txt", file.downloadUrl());
        assertEquals(".txt", file.extension());
        assertEquals("text", file.fileType());

        Path onDisk = ctx.paths().file("pet", "images", "a.txt");
        assertTrue(Files.isRegularFile(onDisk));
        assertEquals("hello oss", Files.readString(onDisk));

        FileIndex index = ctx.index().load();
        assertEquals(1, index.files().size());
        assertEquals(file.fileId(), index.files().get(0).fileId());
        assertFalse(index.files().get(0).isTrash());
    }

    @Test
    void duplicateContentIsRejected() {
        Ctx ctx = ctx();
        byte[] bytes = "same".getBytes(StandardCharsets.UTF_8);
        upload(ctx, bytes, "a.txt");

        BizException error = assertThrows(BizException.class,
                () -> upload(ctx, bytes, "b.txt"));
        assertEquals(ErrorCode.FILE_EXISTS_BY_CONTENT, error.code());
        assertFalse(Files.exists(ctx.paths().file("pet", "images", "b.txt")));
    }

    @Test
    void sameNameWithDifferentContentIsRejected() {
        Ctx ctx = ctx();
        upload(ctx, "one".getBytes(StandardCharsets.UTF_8), "a.txt");

        BizException error = assertThrows(BizException.class,
                () -> upload(ctx, "two".getBytes(StandardCharsets.UTF_8), "a.txt"));
        assertEquals(ErrorCode.FILE_NAME_CONFLICT, error.code());
    }

    @Test
    void listGetDownloadAndDelete() {
        Ctx ctx = ctx();
        byte[] bytes = "content".getBytes(StandardCharsets.UTF_8);
        FileVO file = upload(ctx, bytes, "a.txt");

        PageVO<FileVO> page = ctx.files().list(1, 20);
        assertEquals(1, page.total());
        assertEquals(1, page.records().size());
        assertEquals(file.fileId(), page.records().get(0).fileId());

        assertEquals(file.fileId(), ctx.files().get("a.txt").fileId());
        assertEquals(file.fileId(), ctx.files().get(file.fileId()).fileId());

        FileService.Download download = ctx.files().download("a.txt");
        assertTrue(Files.isRegularFile(download.path()));
        assertEquals("content", read(download.path()));

        ctx.files().delete("a.txt");
        assertFalse(Files.exists(ctx.paths().file("pet", "images", "a.txt")));
        assertTrue(Files.isRegularFile(ctx.paths().trashFile("pet", "images", file.fileId(), "a.txt")));
        assertTrue(ctx.index().load().files().get(0).isTrash());
        assertTrue(ctx.files().list(1, 20).records().isEmpty());
        assertThrows(BizException.class, () -> ctx.files().get("a.txt"));
    }

    @Test
    void rejectsInvalidNameAndOversize() {
        Ctx ctx = ctx();

        BizException badName = assertThrows(BizException.class,
                () -> upload(ctx, "x".getBytes(StandardCharsets.UTF_8), "../a.txt"));
        assertEquals(ErrorCode.FILE_NAME_SEPARATOR, badName.code());

        BizException tooLarge = assertThrows(BizException.class,
                () -> ctx.files().upload(new ByteArrayInputStream(new byte[10]), 60L * 1024 * 1024,
                        "big.bin", null, null));
        assertEquals(ErrorCode.SIZE_LIMIT_EXCEEDED, tooLarge.code());
        assertFalse(Files.exists(ctx.paths().file("pet", "images", "big.bin")));
    }

    @Test
    void fileIdsIncreaseWithoutReuse() {
        Ctx ctx = ctx();
        FileVO first = upload(ctx, "one".getBytes(StandardCharsets.UTF_8), "a.txt");
        FileVO second = upload(ctx, "two".getBytes(StandardCharsets.UTF_8), "b.txt");

        int firstSeq = Integer.parseInt(first.fileId().substring(first.fileId().lastIndexOf('-') + 1));
        int secondSeq = Integer.parseInt(second.fileId().substring(second.fileId().lastIndexOf('-') + 1));
        assertEquals(firstSeq + 1, secondSeq);
    }

    @Test
    void listsOnlyCurrentContextWithPagination() {
        Ctx ctx = ctx();
        upload(ctx, "one".getBytes(StandardCharsets.UTF_8), "a.txt");
        upload(ctx, "two".getBytes(StandardCharsets.UTF_8), "b.txt");
        upload(ctx, "three".getBytes(StandardCharsets.UTF_8), "c.txt");

        PageVO<FileVO> first = ctx.files().list(1, 2);
        assertEquals(3, first.total());
        assertEquals(2, first.totalPages());
        assertEquals(2, first.records().size());

        PageVO<FileVO> second = ctx.files().list(2, 2);
        assertEquals(1, second.records().size());
        assertTrue(ctx.files().list(3, 2).records().isEmpty());

        BizException error = assertThrows(BizException.class, () -> ctx.files().list(0, 20));
        assertEquals(ErrorCode.INVALID_ARGUMENT, error.code());
    }

    @Test
    void canReuploadSameNameAfterDeleteWithoutTrashConflict() {
        Ctx ctx = ctx();
        byte[] bytes = "same".getBytes(StandardCharsets.UTF_8);

        FileVO first = upload(ctx, bytes, "a.txt");
        ctx.files().delete("a.txt");

        FileVO second = upload(ctx, bytes, "a.txt");
        assertEquals(second.fileId(), ctx.files().get("a.txt").fileId());
        assertFalse(first.fileId().equals(second.fileId()));

        ctx.files().delete("a.txt");
        assertTrue(Files.isRegularFile(ctx.paths().trashFile("pet", "images", first.fileId(), "a.txt")));
        assertTrue(Files.isRegularFile(ctx.paths().trashFile("pet", "images", second.fileId(), "a.txt")));
    }

    @Test
    void urlsKeepRawChineseAndSpaces() {
        BaseUrlProvider urls = new BaseUrlProvider(
                new MockEnvironment().withProperty("server.port", "4122"));

        assertEquals("http://localhost:4122/api/file/preview/中文 文件.txt",
                urls.filePreviewUrl("中文 文件.txt"));
        assertEquals("http://localhost:4122/api/file/download/中文 文件.txt",
                urls.fileDownloadUrl("中文 文件.txt"));
    }

    private FileVO upload(Ctx ctx, byte[] bytes, String name) {
        return ctx.files().upload(new ByteArrayInputStream(bytes), bytes.length, name, null, name);
    }

    private Ctx ctx() {
        DataRootPaths paths = new DataRootPaths(new OssProperties(root));
        SqliteDatabase database = new SqliteDatabase(paths);
        opened.add(database);
        ConfigRepository configRepo = new ConfigRepository(database);
        ServerConfigRepository serverRepo = new ServerConfigRepository(database);
        UserRepository userRepo = new UserRepository(database);
        FileIndexRepository indexRepo = new FileIndexRepository(database);
        TrashRepository trashRepo = new TrashRepository(database);
        BigFileRepository bigFileRepo = new BigFileRepository(database);

        new DataRootServiceImpl(paths, database, configRepo, serverRepo).initialize();
        try {
            Files.createDirectories(paths.projectDir("pet", "images"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }

        ConfigService configService = new ConfigServiceImpl(configRepo, userRepo);
        configService.updateCurrent("pet", "images");
        FileStorage storage = new FileStorage(paths);
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment().withProperty("server.port", "4122"));
        FileCatalog catalog = new FileCatalog(indexRepo, bigFileRepo);
        RepositoryScanner scanner = new RepositoryScanner(paths);
        FileServiceImpl files = new FileServiceImpl(paths, scanner,
                indexRepo, catalog, trashRepo, configService, storage, urls,
                new ContextResolver(scanner), new RemoteFileDownloader(storage));
        return new Ctx(paths, files, indexRepo);
    }

    private static String md5(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Ctx(DataRootPaths paths, FileService files, FileIndexRepository index) {
    }
}
