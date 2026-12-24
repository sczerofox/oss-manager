package org.lazy.oss.data.vo;

import java.util.List;

/** 扫描当前项目目录并导入文件的结果：scanned = imported + skipped。 */
public record FileScanVO(
        String bucket,
        String project,
        int scanned,
        int imported,
        int skipped,
        List<FileScanSkippedVO> skippedItems) {
}
