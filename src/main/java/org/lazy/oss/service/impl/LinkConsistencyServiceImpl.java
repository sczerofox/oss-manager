package org.lazy.oss.service.impl;

import org.lazy.oss.common.log.Log;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.data.vo.LinkConsistencyItemVO;
import org.lazy.oss.data.vo.LinkConsistencyRepairVO;
import org.lazy.oss.data.vo.LinkConsistencyReportVO;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.LinkConsistencyService;
import org.lazy.oss.service.UserService;
import org.lazy.oss.util.TimeUtils;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 链接一致性：文件预览/下载链接与分享链接在响应时按当前监听地址实时生成，不会写库；
 * 当前唯一会持久化的链接是 {@code user_account.avatar}（头像完整预览地址）。
 *
 * <p>host / port 变更后，持久化的旧前缀不会自动跟随，本服务负责检查并在口令确认后批量改写前缀。</p>
 */
@Service
public class LinkConsistencyServiceImpl implements LinkConsistencyService {

    private static final Logger log = Log.get(LinkConsistencyServiceImpl.class);

    private final UserService userService;
    private final UserRepository userRepository;
    private final BaseUrlProvider urls;

    private final Object lock = new Object();

    public LinkConsistencyServiceImpl(UserService userService, UserRepository userRepository,
                                      BaseUrlProvider urls) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.urls = urls;
    }

    @Override
    public LinkConsistencyReportVO check() {
        synchronized (lock) {
            return buildReport();
        }
    }

    @Override
    public LinkConsistencyRepairVO repair(String password) {
        synchronized (lock) {
            userService.verifyPassword(password);
            String baseUrl = urls.baseUrl();
            UserEntity user = userRepository.load();
            String stored = user.avatarOrEmpty().trim();
            int updated = 0;
            if (!stored.isEmpty()) {
                String expected = replacePrefix(stored, baseUrl);
                if (!stored.equals(expected)) {
                    userRepository.save(user.withAvatar(expected));
                    updated = 1;
                    log.info("链接前缀已批量修正：{} -> {}", prefixOf(stored), baseUrl);
                }
            }
            LinkConsistencyReportVO report = buildReport();
            String message = updated > 0
                    ? "已修正 " + updated + " 条链接前缀，当前访问前缀：" + baseUrl
                    : "所有链接前缀已一致，无需修改";
            return new LinkConsistencyRepairVO(updated, baseUrl, message, report);
        }
    }

    private LinkConsistencyReportVO buildReport() {
        String baseUrl = urls.baseUrl();
        String avatar = userRepository.load().avatarOrEmpty().trim();
        List<LinkConsistencyItemVO> links = new ArrayList<>();
        if (!avatar.isEmpty()) {
            String expected = replacePrefix(avatar, baseUrl);
            links.add(new LinkConsistencyItemVO("avatar", "user_account.avatar", "用户头像",
                    avatar, prefixOf(avatar), expected, avatar.equals(expected)));
        }
        int mismatchCount = (int) links.stream().filter(item -> !item.consistent()).count();
        return new LinkConsistencyReportVO(TimeUtils.nowIso(), mismatchCount == 0,
                urls.host(), urls.port(), baseUrl, links.size(), mismatchCount, List.copyOf(links));
    }

    /** 取出链接的访问前缀（scheme://authority）；非绝对地址返回空字符串。 */
    private static String prefixOf(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        int pathStart = url.indexOf('/', scheme + 3);
        return pathStart < 0 ? url : url.substring(0, pathStart);
    }

    /** 保留链接的路径与查询参数，只把访问前缀替换为当前 baseUrl。 */
    private static String replacePrefix(String url, String baseUrl) {
        String value = url == null ? "" : url.trim();
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            int pathStart = value.indexOf('/', scheme + 3);
            String suffix = pathStart >= 0 ? value.substring(pathStart) : "/";
            return baseUrl + suffix;
        }
        if (value.startsWith("/")) {
            return baseUrl + value;
        }
        return baseUrl + "/" + value;
    }
}
