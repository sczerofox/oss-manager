package org.lazy.oss.common.log;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AccessLogFilterTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger("org.lazy.oss.web");
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attach() {
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void logsUrlQueryParamsAndStatus() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/trash/empty");
        request.setScheme("http");
        request.setServerName("localhost");
        request.setServerPort(4122);
        request.setQueryString("force=true&time=20261212023506");
        request.addParameter("force", "true");
        request.addParameter("time", "20261212023506");

        MockHttpServletResponse response = new MockHttpServletResponse();
        new AccessLogFilter().doFilter(request, response, new MockFilterChain());

        assertEquals(2, appender.list.size());
        assertEquals("---> http://localhost:4122/api/trash/empty?force=true&time=20261212023506"
                        + "   force: true   time: 20261212023506",
                appender.list.get(0).getFormattedMessage());
        assertEquals("<--- 200 OK", appender.list.get(1).getFormattedMessage());
    }
}
