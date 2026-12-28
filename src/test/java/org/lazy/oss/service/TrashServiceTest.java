package org.lazy.oss.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.config.ContextResolver;
import org.lazy.oss.config.OssProperties;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.TrashDeleteVO;
import org.lazy.oss.data.vo.TrashEmptyVO;
import org.lazy.oss.data.vo.TrashRestoreVO;
import org.lazy.oss.data.vo.TrashVO;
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
import org.lazy.oss.service.impl.BucketServiceImpl;
import org.lazy.oss.service.impl.ConfigServiceImpl;
import org.lazy.oss.service.impl.DataRootServiceImpl;
import org.lazy.oss.service.impl.FileServiceImpl;
import org.lazy.oss.service.impl.ProjectServiceImpl;
import org.lazy.oss.service.impl.TrashServiceImpl;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrashServiceTest {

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
    void fileDeleteCreatesTrashEntryAndRestore() {
        Ctx ctx = ctx();
        FileVO file = upload(ctx, "hello trash", "a.txt");
        ctx.files().delete("a.txt");

        TrashVO entry = onlyEntry(ctx);
        assertEquals("file", entry.type());
        assertTrue(entry.trashId().matches("oss-trash-\\d{8}-\\d+"), entry.trashId());
        assertEquals(file.fileId(), entry.fileId());
        assertEquals("a.txt", entry.name());
        assertTrue(entry.present());
        assertEquals(entry.trashId(), ctx.trash().get(entry.trashId()).trashId());

        TrashRestoreVO restored = ctx.trash().restore(entry.trashId(), false);
        assertEquals("file", restored.type());
        assertTrue(Files.isRegularFile(ctx.paths().file("pet", "images", "a.txt")));
        assertEquals(0, ctx.trash().list(1, 10).total());
        assertFalse(trashHasEntries(ctx));
        assertEquals(1, ctx.files().list(1, 10).total());
    }

    @Test
    void fileRestoreNeverOverwrites() {
        Ctx ctx = ctx();
        upload(ctx, "old", "a.txt");
        ctx.files().delete("a.txt");
        String trashId = onlyEntry(ctx).trashId();
        upload(ctx, "new", "a.txt");

        BizException error = assertThrows(BizException.class,
                () -> ctx.trash().restore(trashId, false));
        assertEquals(ErrorCode.RESTORE_CONFLICT, error.code());
        assertEquals("new", read(ctx.paths().file("pet", "images", "a.txt")));
    }

    @Test
    void permanentDeleteRequiresForce() {
        Ctx ctx = ctx();
        upload(ctx, "to delete", "a.txt");
        ctx.files().delete("a.txt");
        TrashVO entry = onlyEntry(ctx);

        BizException error = assertThrows(BizException.class,
                () -> ctx.trash().delete(entry.trashId(), false));
        assertEquals(ErrorCode.CONFIRM_REQUIRED, error.code());

        TrashDeleteVO deleted = ctx.trash().delete(entry.trashId(), true);
        assertTrue(deleted.isDelete());
        assertEquals("已删除：文件 --- a.txt", deleted.message());
        assertFalse(ctx.trash().get(entry.trashId()).present());
        assertTrue(ctx.trash().get(entry.trashId()).isDelete());
        assertEquals(0, ctx.trash().list(1, 10).total());
        assertTrue(ctx.index().load().files().isEmpty());
        assertFalse(Files.exists(ctx.paths().trashFile("pet", "images",
                entry.fileId(), "a.txt")));
        assertFalse(trashHasEntries(ctx));
        assertEquals(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                assertThrows(BizException.class,
                        () -> ctx.trash().restore(entry.trashId(), false)).code());
    }

    @Test
    void emptyRequiresForce() {
        Ctx ctx = ctx();
        upload(ctx, "one", "a.txt");
        upload(ctx, "two", "b.txt");
        ctx.files().delete("a.txt");
        ctx.files().delete("b.txt");

        BizException error = assertThrows(BizException.class, () -> ctx.trash().empty(false));
        assertEquals(ErrorCode.CONFIRM_REQUIRED, error.code());

        TrashEmptyVO done = ctx.trash().empty(true);
        assertEquals(2, done.files());
        assertEquals(0, ctx.trash().list(1, 10).total());
        assertTrue(ctx.index().load().files().isEmpty());
        assertFalse(trashHasEntries(ctx));

        TrashEmptyVO again = ctx.trash().empty(false);
        assertEquals(0, again.files());
        assertTrue(again.message().contains("已经是空的"));
    }

    @Test
    void emptyIgnoresTombstones() {
        Ctx ctx = ctx();
        upload(ctx, "one", "a.txt");
        upload(ctx, "two", "b.txt");
        ctx.files().delete("a.txt");
        ctx.files().delete("b.txt");
        List<TrashVO> records = ctx.trash().list(1, 20).records();
        assertEquals(2, records.size());
        TrashVO deleted = records.get(0);
        ctx.trash().delete(deleted.trashId(), true);

        TrashEmptyVO done = ctx.trash().empty(true);
        assertEquals(1, done.files());
        assertTrue(done.message().contains("1 个文件"));
        assertTrue(ctx.index().load().files().isEmpty());
        assertEquals(0, ctx.trash().list(1, 20).total());
    }

    @Test
    void bucketDeleteAndRestore() {
        Ctx ctx = ctx();
        upload(ctx, "bucket file", "a.txt");

        ctx.buckets().delete("pet", true);
        assertFalse(Files.isDirectory(ctx.paths().bucketDir("pet")));
        TrashVO entry = onlyEntry(ctx);
        assertEquals("bucket", entry.type());
        assertEquals("pet", entry.name());
        assertEquals(1, entry.files());

        BizException noForce = assertThrows(BizException.class,
                () -> ctx.trash().restore(entry.trashId(), false));
        assertEquals(ErrorCode.CONFIRM_REQUIRED, noForce.code());

        TrashRestoreVO restored = ctx.trash().restore(entry.trashId(), true);
        assertEquals("bucket", restored.type());
        assertEquals("bucket file", read(ctx.paths().file("pet", "images", "a.txt")));
        assertEquals(0, ctx.trash().list(1, 10).total());
    }

    @Test
    void bucketRestoreOverwritesConflictingFiles() throws Exception {
        Ctx ctx = ctx();
        upload(ctx, "old", "a.txt");
        ctx.buckets().delete("pet", true);
        String trashId = onlyEntry(ctx).trashId();

        Files.createDirectories(ctx.paths().projectDir("pet", "images"));
        ctx.configService().updateCurrent("pet", "images");
        FileVO fresh = upload(ctx, "new", "a.txt");

        TrashRestoreVO restored = ctx.trash().restore(trashId, true);
        assertEquals("bucket", restored.type());
        assertEquals("old", read(ctx.paths().file("pet", "images", "a.txt")));
        assertTrue(ctx.index().load().files().stream()
                .noneMatch(record -> record.fileId().equals(fresh.fileId())));
    }

    @Test
    void projectDeleteAndRestore() {
        Ctx ctx = ctx();
        upload(ctx, "project file", "a.txt");

        ctx.projects().delete("images", true);
        assertFalse(Files.isDirectory(ctx.paths().projectDir("pet", "images")));
        TrashVO entry = onlyEntry(ctx);
        assertEquals("project", entry.type());
        assertEquals("images", entry.name());
        assertEquals("pet", entry.bucket());

        BizException noForce = assertThrows(BizException.class,
                () -> ctx.trash().restore(entry.trashId(), false));
        assertEquals(ErrorCode.CONFIRM_REQUIRED, noForce.code());

        ctx.trash().restore(entry.trashId(), true);
        assertEquals("project file", read(ctx.paths().file("pet", "images", "a.txt")));
    }

    @Test
    void permanentDeleteNeverReusesFileId() {
        Ctx ctx = ctx();
        FileVO first = upload(ctx, "first", "a.txt");
        ctx.files().delete("a.txt");
        TrashVO entry = onlyEntry(ctx);
        ctx.trash().delete(entry.trashId(), true);

        FileVO second = upload(ctx, "second", "b.txt");
        int firstSeq = sequence(first.fileId());
        int secondSeq = sequence(second.fileId());
        assertTrue(secondSeq > firstSeq, first.fileId() + " -> " + second.fileId());

        FileIndex index = ctx.index().load();
        assertEquals(second.fileId(), index.lastId());
    }

    private TrashVO onlyEntry(Ctx ctx) {
        List<TrashVO> records = ctx.trash().list(1, 20).records();
        assertEquals(1, records.size());
        return records.get(0);
    }

    private FileVO upload(Ctx ctx, String content, String name) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return ctx.files().upload(new ByteArrayInputStream(bytes), bytes.length, name, null, name);
    }

    private int sequence(String fileId) {
        return Integer.parseInt(fileId.substring(fileId.lastIndexOf('-') + 1));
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

        RepositoryScanner scanner = new RepositoryScanner(paths);
        ConfigService configService = new ConfigServiceImpl(configRepo, userRepo);
        configService.updateCurrent("pet", "images");
        FileStorage storage = new FileStorage(paths);
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment().withProperty("server.port", "4122"));
        FileCatalog catalog = new FileCatalog(indexRepo, bigFileRepo);
        ContextResolver contextResolver = new ContextResolver(scanner);

        FileService files = new FileServiceImpl(paths, scanner, indexRepo, catalog, trashRepo,
                configService, storage, urls, contextResolver, new RemoteFileDownloader(storage));
        BucketService buckets = new BucketServiceImpl(paths, scanner, contextResolver, configService,
                catalog, trashRepo, storage);
        ProjectService projects = new ProjectServiceImpl(paths, scanner, contextResolver, configService,
                catalog, trashRepo, storage);
        TrashService trash = new TrashServiceImpl(paths, catalog, trashRepo, storage);
        return new Ctx(paths, files, buckets, projects, trash, indexRepo, configService);
    }

private boolean trashHasEntries(Ctx ctx) {
        try (var entries = Files.list(ctx.paths().trashDir())) {
            return entries.findAny().isPresent();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Ctx(DataRootPaths paths, FileService files, BucketService buckets,
                       ProjectService projects, TrashService trash,
                       FileIndexRepository index, ConfigService configService) {
    }
}
