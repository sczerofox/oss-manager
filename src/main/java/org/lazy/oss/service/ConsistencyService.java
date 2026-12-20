package org.lazy.oss.service;

import org.lazy.oss.data.vo.ConsistencyReportVO;

/** 只读的数据一致性检查，不修改任何文件或 JSON。 */
public interface ConsistencyService {

    ConsistencyReportVO check();
}
