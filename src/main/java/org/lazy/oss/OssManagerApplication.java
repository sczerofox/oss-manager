package org.lazy.oss;

import org.lazy.oss.banner.StartBanner;
import org.lazy.oss.config.ServerStartupConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class OssManagerApplication {

	public static void main(String[] args) {
		ServerStartupConfig.Plan plan;
		try {
			plan = ServerStartupConfig.resolve(args);
		} catch (RuntimeException e) {
			System.err.println("[错误] 启动监听配置失败：" + e.getMessage());
			System.exit(1);
			return;
		}

		SpringApplication application = new SpringApplication(OssManagerApplication.class);
		application.setBanner(new StartBanner());
		application.setDefaultProperties(plan.defaultProperties());
		application.run(args);
		if (!plan.enabled()) {
			System.out.println("HTTP 监听已关闭：data/oss.db 的 server_config.enabled=false");
		}
	}

}
