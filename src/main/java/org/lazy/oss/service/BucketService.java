package org.lazy.oss.service;

import org.lazy.oss.data.vo.BucketCreateVO;
import org.lazy.oss.data.vo.BucketDeleteVO;
import org.lazy.oss.data.vo.BucketVO;
import org.lazy.oss.data.vo.PageVO;

/** Bucket：目录即实体，名称统一小写。 */
public interface BucketService {

    PageVO<BucketVO> list(int page, int size);

    BucketCreateVO create(String name);

    BucketVO use(String name);

    BucketVO get(String name);

    /** 删除到回收站；非空桶需要 force=true。 */
    BucketDeleteVO delete(String name, boolean force);
}
