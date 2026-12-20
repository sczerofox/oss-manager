package org.lazy.oss.service;

import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.ProjectDeleteVO;
import org.lazy.oss.data.vo.ProjectVO;

/**
 * Project：当前 Bucket 内的项目模块，目录即实体。
 *
 * <p>所有方法都依赖 config 里的 current_bucket；没有当前桶时返回 OSS-305。</p>
 */
public interface ProjectService {

    PageVO<ProjectVO> list(int page, int size);

    ProjectVO create(String project);

    ProjectVO use(String project);

    ProjectVO get(String project);

    /** 删除到回收站；非空项目需要 force=true。 */
    ProjectDeleteVO delete(String project, boolean force);
}
