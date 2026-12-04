package com.liuxy.webpan.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 前端为单页应用，页面路由统一 forward 到 index.html，由 Vue Router 接管。
 */
@Controller
public class SpaForwardController {

    @GetMapping({"/", "/login", "/files", "/album", "/mounts", "/shares", "/s/{token}"})
    public String forward() {
        return "forward:/index.html";
    }
}
