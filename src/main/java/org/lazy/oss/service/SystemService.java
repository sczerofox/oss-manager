package org.lazy.oss.service;

import org.lazy.oss.data.vo.SystemStatusVO;

/** 服务自身状态汇总（数据根、目录、JSON 文件、当前配置与账号）。 */
public interface SystemService {

    SystemStatusVO status();
}
