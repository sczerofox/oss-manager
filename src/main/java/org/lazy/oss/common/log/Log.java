package org.lazy.oss.common.log;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 日志入口：业务代码统一通过它取 Logger，不直接依赖具体日志实现。 */
public final class Log {

    private Log() {
    }

    public static Logger get(Class<?> type) {
        return LoggerFactory.getLogger(type);
    }
}
