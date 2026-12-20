package org.lazy.oss.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 托管打包后的前端（src/main/resources/static 下的 dist 产物）。
 *
 * <p>前端使用 Vue Router HTML5 History 模式，刷新 /login、/file/manage 等页面时需要回退到
 * index.html 交给前端路由处理；这里只匹配前端页面路径，不拦截 /api/** 与 /assets/**。</p>
 */
@Controller
public class FrontendPageController {

    @GetMapping({
            "/",
            "/login",
            "/file/**",
            "/bucket/**",
            "/share/**",
            "/trash/**",
            "/config/**",
            "/system/**",
            "/user/**"
    })
    public String index() {
        return "forward:/index.html";
    }
}
