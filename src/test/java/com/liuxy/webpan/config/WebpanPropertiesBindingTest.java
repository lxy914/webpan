package com.liuxy.webpan.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 回归测试：application.properties 使用点分键 webpan.auth.*，必须真正绑定到嵌套 Auth record。
 * 历史问题：扁平 authPassword 字段的绑定名是 webpan.auth-password，点分键被静默忽略，
 * 密码始终是默认值 admin（恰好与示例配置相同，长期未暴露）。
 */
class WebpanPropertiesBindingTest {

    @Configuration
    @EnableConfigurationProperties(WebpanProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @Test
    void dotSeparatedAuthKeysBind() {
        runner.withPropertyValues(
                        "webpan.auth.password=from-config",
                        "webpan.auth.max-failures=9",
                        "webpan.auth.lock-minutes=7")
                .run(ctx -> {
                    WebpanProperties.Auth auth = ctx.getBean(WebpanProperties.class).auth();
                    assertThat(auth.password()).isEqualTo("from-config");
                    assertThat(auth.maxFailures()).isEqualTo(9);
                    assertThat(auth.lockMinutes()).isEqualTo(7);
                });
    }

    @Test
    void authDefaultsWhenAbsent() {
        runner.run(ctx -> {
            WebpanProperties.Auth auth = ctx.getBean(WebpanProperties.class).auth();
            assertThat(auth.password()).isEqualTo("admin");
            assertThat(auth.maxFailures()).isEqualTo(5);
            assertThat(auth.lockMinutes()).isEqualTo(5);
        });
    }
}
