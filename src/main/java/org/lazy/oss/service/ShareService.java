package org.lazy.oss.service;

import org.lazy.oss.data.dto.CreateShareRequest;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.ShareCreateVO;
import org.lazy.oss.data.vo.ShareDeleteVO;
import org.lazy.oss.data.vo.ShareVO;

import java.nio.file.Path;

/** 分享链接：创建、列表、详情、失效、公开下载。 */
public interface ShareService {

    ShareCreateVO create(CreateShareRequest request);

    PageVO<ShareVO> list(int page, int size);

    ShareVO info(String shareId);

    /** 删除即失效；非失效操作需要 force=true。 */
    ShareDeleteVO delete(String shareId, boolean force);

    /** 按公开 token 下载；会校验过期、次数，并累加 downloadCount。 */
    Download download(String token);

    /** 公开下载需要的文件信息。 */
    record Download(String fileName, Path path, String mimeType, long size) {
    }
}
