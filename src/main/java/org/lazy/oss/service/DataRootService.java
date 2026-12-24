package org.lazy.oss.service;

import org.lazy.oss.data.vo.InitReportVO;

/**
 * 数据根初始化：只补缺失、已存在不动、绝不覆盖业务数据，重复执行幂等。
 * 只创建目录、日志和 data/oss.db（表与默认配置行），不创建默认账号或默认 Bucket / Project。
 */
public interface DataRootService {

    InitReportVO initialize();

    boolean isReady();
}
