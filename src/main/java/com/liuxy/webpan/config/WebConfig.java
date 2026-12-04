package com.liuxy.webpan.config;

import com.liuxy.webpan.auth.AuthInterceptor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

@Configuration
@EnableConfigurationProperties(WebpanProperties.class)
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    public WebConfig(AuthInterceptor authInterceptor, WebpanProperties props) {
        this.authInterceptor = authInterceptor;
        try {
            Files.createDirectories(props.dataPath());
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建数据目录: " + props.dataPath(), e);
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/login", "/api/auth/token", "/api/public/**");
    }
}
