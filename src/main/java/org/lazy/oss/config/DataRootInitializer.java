package org.lazy.oss.config;

import org.lazy.oss.common.log.Log;
import org.lazy.oss.service.DataRootService;
import org.slf4j.Logger;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 启动即初始化数据根：目录、日志与 data/oss.db（表与默认配置）。失败则应用不启动（不静默重置）。 */
@Component
@Order(0)
public class DataRootInitializer implements ApplicationRunner {

    private static final Logger log = Log.get(DataRootInitializer.class);

    private final DataRootService dataRootService;

    public DataRootInitializer(DataRootService dataRootService) {
        this.dataRootService = dataRootService;
    }

    @Override
    public void run(ApplicationArguments args) {
        dataRootService.initialize();
        log.info("数据根初始化完成");
    }
}
