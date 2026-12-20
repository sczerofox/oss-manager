package org.lazy.oss;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 只验证 Spring 上下文能起来。数据根指向 target/ 下的临时目录，
 * 避免在开发目录里生成 config/ data/ repository/ 等运行期目录。
 */
@SpringBootTest(properties = "oss.root=target/test-runtime")
class OssManagerApplicationTests {

	@Test
	void contextLoads() {
	}

}
