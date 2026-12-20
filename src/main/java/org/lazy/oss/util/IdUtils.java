package org.lazy.oss.util;

import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.BigFileIndex;
import org.lazy.oss.entity.ShareIndex;
import org.lazy.oss.entity.ShareRecord;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.entity.TrashRecord;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** 标识生成：file_id / trash_id 都从索引里的 last_id + 现有记录取最大序号 +1。 */
public final class IdUtils {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private IdUtils() {
    }

    /** 用户 ID：u- + 8 位十六进制。 */
    public static String userId() {
        return "u-" + PasswordUtils.hex(PasswordUtils.randomBytes(4));
    }

    /** 访问 token：32 位十六进制（16 字节）。 */
    public static String token() {
        return PasswordUtils.hex(PasswordUtils.randomBytes(16));
    }

    /** 新格式：oss-file-YYYYMMDD-N。 */
    public static String nextFileId(FileIndex index) {
        String prefix = "oss-file-" + LocalDate.now().format(DAY) + "-";
        int max = sequenceOf(index.lastId(), prefix);
        for (FileRecord record : index.files()) {
            max = Math.max(max, sequenceOf(record.fileId(), prefix));
        }
        return prefix + (max + 1);
    }

    /** 大文件新格式：oss-big-file-YYYYMMDD-N。 */
    public static String nextBigFileId(BigFileIndex index) {
        String prefix = "oss-big-file-" + LocalDate.now().format(DAY) + "-";
        int max = sequenceOf(index.lastId(), prefix);
        for (FileRecord record : index.files()) {
            max = Math.max(max, sequenceOf(record.fileId(), prefix));
        }
        return prefix + (max + 1);
    }

    /** 回收站条目：oss-trash-YYYYMMDD-N。 */
    public static String nextTrashId(TrashIndex index) {
        String prefix = "oss-trash-" + LocalDate.now().format(DAY) + "-";
        int max = sequenceOf(index.lastId(), prefix);
        for (TrashRecord record : index.trash()) {
            max = Math.max(max, sequenceOf(record.trashId(), prefix));
        }
        return prefix + (max + 1);
    }

/** 分享条目：oss-share-YYYYMMDD-N。 */
    public static String nextShareId(ShareIndex index) {
        String prefix = "oss-share-" + LocalDate.now().format(DAY) + "-";
        int max = sequenceOf(index.lastId(), prefix);
        for (ShareRecord record : index.shares()) {
            max = Math.max(max, sequenceOf(record.shareId(), prefix));
        }
        return prefix + (max + 1);
    }

    public static boolean looksLikeFileId(String value) {
        return value != null && value.matches("(?i)^oss-file-\\d{8}-\\d+$");
    }

    public static boolean looksLikeBigFileId(String value) {
        return value != null && value.matches("(?i)^oss-big-file-\\d{8}-\\d+$");
    }

    private static int sequenceOf(String id, String prefix) {
        if (id == null || !id.toLowerCase().startsWith(prefix)) {
            return 0;
        }
        try {
            return Integer.parseInt(id.substring(prefix.length()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
