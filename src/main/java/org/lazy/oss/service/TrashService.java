package org.lazy.oss.service;

import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.TrashDeleteVO;
import org.lazy.oss.data.vo.TrashEmptyVO;
import org.lazy.oss.data.vo.TrashRestoreVO;
import org.lazy.oss.data.vo.TrashVO;

/**
 * 回收站：桶 / 项目 / 文件，索引为 data/oss.db 的 trash_records 表。
 *
 * <p>恢复统一按 trash_id 定位；桶/项目恢复必须 force=true，
 * 目标已存在的同名文件会被覆盖；文件恢复不覆盖、不改名。</p>
 */
public interface TrashService {

    PageVO<TrashVO> list(int page, int size);

    TrashVO get(String trashId);

    /** 按 trash_id 恢复；type 为 bucket/project 时 force 必传。 */
    TrashRestoreVO restore(String trashId, boolean force);

    /** 按 trash_id 永久删除（桶/项目/文件都支持）；必须 force。 */
    TrashDeleteVO delete(String trashId, boolean force);

    /** 清空整个回收站；必须 force。 */
    TrashEmptyVO empty(boolean force);
}
