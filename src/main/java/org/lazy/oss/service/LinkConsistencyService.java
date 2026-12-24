package org.lazy.oss.service;

import org.lazy.oss.data.vo.LinkConsistencyRepairVO;
import org.lazy.oss.data.vo.LinkConsistencyReportVO;

/** 链接一致性：检查持久化链接前缀，口令确认后批量改为当前访问前缀。 */
public interface LinkConsistencyService {

    /** 只读检查：列出所有持久化链接及其与当前 base_url 的差异。 */
    LinkConsistencyReportVO check();

    /** 先校验当前账号口令，再把所有持久化链接的访问前缀批量改为当前 base_url。 */
    LinkConsistencyRepairVO repair(String password);
}
