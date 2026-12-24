package org.lazy.oss.sdk;

import java.util.List;

/** 扫描当前项目目录并导入文件的结果；scanned = imported + skipped。 */
public record FileScanInfo(
        String bucket,
        String project,
        int scanned,
        int imported,
        int skipped,
        List<FileScanSkippedInfo> skippedItems) {
}
