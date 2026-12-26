package com.lihouyong.springaiknowledgebase.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 只干一件事：把 {@link IngestProperties} 注册成 Bean。
 *
 * <p><b>为什么要单独放一个类，而不是在主类上加 @ConfigurationPropertiesScan：</b>
 * 你 Day 1 的主类已经跑通了，动它就要重新验证一遍启动。
 * 新增一个配置类完全不影响原有链路，是"改动面最小"的做法。
 * 这是工程习惯：能加新类解决的，不要去改已经验收过的文件。
 */
@Configuration
@EnableConfigurationProperties(IngestProperties.class)
public class IngestConfig {
}
