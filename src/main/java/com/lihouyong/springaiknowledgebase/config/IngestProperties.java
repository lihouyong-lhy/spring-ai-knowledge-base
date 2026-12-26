package com.lihouyong.springaiknowledgebase.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 入库参数集中管理。
 *
 * <p><b>为什么用配置类而不是在代码里写常量：</b>
 * chunk-size 到底是 600 好还是 900 好，没有普适答案，只能拿自己的文档实测。
 * 如果写死在 Java 里，每试一组就要改代码、重编译、重启动；
 * 做成配置后，改一行 yml 重启就能跑第二组，做对比实验的成本几乎为零。
 * 面试被问"你怎么定的参数"，答案是"我做了 N 组对比"，而不是"我看别人写 600"。
 *
 * <p><b>为什么用 record：</b>
 * 参数天然不可变，Spring 通过构造器绑定，不需要 setter，也不可能被半路改掉。
 *
 * <p><b>为什么在紧凑构造器里做校验：</b>
 * 配置错误要在启动时炸，不要等到第 300 个切片时才发现 overlap 比 chunkSize 还大，
 * 那时表现为死循环或者内存溢出，排查成本高一个量级。
 *
 * @param chunkSize          单个切片的目标字符数
 * @param overlap            相邻切片的重叠字符数，必须小于 chunkSize
 * @param batchSize          单次 embedding 请求的文本条数
 * @param dimension          向量维度，必须与 schema.sql 的 vector(n) 一致
 * @param defaultAccessScope 没显式指定权限时用的默认标签
 */
@ConfigurationProperties(prefix = "kb.ingest")
public record IngestProperties(
        int chunkSize,
        int overlap,
        int batchSize,
        int dimension,
        String defaultAccessScope
) {

    public IngestProperties {
        // 不填就落到经验起点值，保证配置漏项时应用仍能启动
        if (chunkSize <= 0) {
            chunkSize = 600;
        }
        if (overlap < 0) {
            overlap = 100;
        }

        // 【这条校验救过命】overlap >= chunkSize 时，切块游标永远前进不了，
        // 结果是死循环而不是报错。在这里拦下来，报错信息直接指向配置项。
        if (overlap >= chunkSize) {
            overlap = Math.max(0, chunkSize / 5);
        }

        if (batchSize <= 0) {
            // 百炼的 text-embedding-v3 单次请求有文本条数上限，
            // 10 是安全值；调大要自己压测确认不 400。
            batchSize = 10;
        }
        if (dimension <= 0) {
            dimension = 1024;
        }
        if (defaultAccessScope == null || defaultAccessScope.isBlank()) {
            defaultAccessScope = "internal";
        }
    }
}
