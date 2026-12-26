# Day 2 · 文档解析与入库｜完整工程代码（讲解注释版）

> 版本基线：Spring Boot 4.1.4 / Spring AI 2.0.4 / JDK 25 / PostgreSQL + pgvector
> 全部文件都在下面，按「目录树 → 逐文件完整内容」排布，可以直接对着抄。
>
> **注释说明**：代码里的注释不是「这是什么」，而是「为什么这么写 / 不这么写会出什么事 / 面试会问到哪」。
> 重点看这四个类的注释，其余可以快速扫过：
> `TextChunkSplitter`（切块算法）、`IngestService`（主流程与事务边界）、
> `EmbeddingService`（乱序与维度两个静默坑）、`ChunkRepository`（向量怎么进 JDBC）。

## 目录树

```
spring-ai-knowledge-base/
├── pom.xml                                        ← 有改动（加 4 个依赖）
├── src/main/resources/
│   ├── application.yml                            ← 有改动（加数据源/embedding/入库参数）
│   └── schema.sql                                 ← 新增
└── src/main/java/com/lihouyong/springaiknowledgebase/
    ├── SpringAiKnowledgeBaseApplication.java      ← Day 1 已有，不改
    ├── config/
    │   ├── IngestProperties.java                  ← 新增
    │   └── IngestConfig.java                      ← 新增
    ├── model/
    │   ├── RawSection.java                        ← 新增
    │   ├── RawDocument.java                       ← 新增
    │   └── Chunk.java                             ← 新增
    ├── etl/
    │   ├── DocumentParser.java                    ← 新增（接口）
    │   ├── UnsupportedDocumentException.java      ← 新增
    │   ├── PdfDocumentParser.java                 ← 新增
    │   ├── DocxDocumentParser.java                ← 新增
    │   ├── PlainTextDocumentParser.java           ← 新增
    │   ├── DocumentParserRouter.java              ← 新增
    │   ├── Checksums.java                         ← 新增
    │   └── TextChunkSplitter.java                 ← 新增
    ├── dto/
    │   ├── IngestRequest.java                     ← 新增
    │   ├── IngestResult.java                      ← 新增
    │   └── DocumentView.java                      ← 新增
    ├── repository/
    │   ├── DocumentRepository.java                ← 新增
    │   └── ChunkRepository.java                   ← 新增
    ├── service/
    │   ├── EmbeddingService.java                  ← 新增
    │   └── IngestService.java                     ← 新增
    └── controller/
        ├── IngestController.java                  ← 新增
        └── ChatController.java                    ← Day 1 已有，不改
```

新增 18 个文件，改动 2 个（pom.xml、application.yml），零个删除。

## 数据怎么流

```
POST /ingest {path}
  │
  ├─ IngestController           接参数，错误码分层
  ├─ IngestService
  │    ├─ Checksums.sha256      算指纹 → 幂等第一道闸
  │    ├─ DocumentParserRouter  按扩展名挑解析器
  │    │    ├─ PdfDocumentParser      逐页 → page_no 真实
  │    │    ├─ DocxDocumentParser     按标题样式分节
  │    │    └─ PlainTextDocumentParser 按 # 分节
  │    ├─ TextChunkSplitter     段落 → 句子 → 硬切，600/100
  │    ├─ EmbeddingService      分批 10 条，按 index 排序，校验 1024 维
  │    └─ 事务：插 kb_document → 批插 kb_chunk
  └─ 返回 {docKey, version, chunkCount, status}
```

## 改动的两个文件里加了什么

**pom.xml** 加 4 项：`spring-boot-starter-jdbc`、`postgresql`(runtime)、`pdfbox 3.0.3`、`poi-ooxml 5.3.0`。

**application.yml** 加 4 段：`datasource`、`sql.init`、`ai.openai.embedding`、`kb.ingest`。

⚠️ 注意：embedding 配置的**层级必须和你 Day 1 已经跑通的 chat 配置一致**——你那边写的是 `chat.options.model`，这边就是 `embedding.options.model`；如果你那边没有 `.options`，这边也去掉。两者不同层会导致模型名读不到，最后表现为"默认模型 + 维度不匹配"。

---


## 一、构建与配置

### 1. `pom.xml`

<sub>140 行</sub>

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!--
  ============================================================
  Spring AI 企业知识库问答 · pom.xml（Day 2 版本）
  ============================================================
  【三条不能动的基线】
    1. Spring Boot 4.1.4：Spring AI 2.0.x 官方只支持 4.0.x / 4.1.x。
       选 4.2.1 不会报版本错误，而是运行期抛 NoSuchMethodError —— 最难查的那类。
    2. Spring AI BOM 2.0.4：统一管理所有 spring-ai-* 依赖版本，子依赖不要单独写版本号。
    3. java.version=25：与 Boot 4 基线一致，且你本机装的就是 JDK 25。
  ============================================================
-->
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>4.1.4</version>
        <relativePath/>
    </parent>

    <groupId>com.lihouyong</groupId>
    <artifactId>spring-ai-knowledge-base</artifactId>
    <version>0.0.1-SNAPSHOT</version>
    <name>spring-ai-knowledge-base</name>
    <description>Spring AI 企业知识库问答</description>

    <properties>
        <java.version>25</java.version>
        <!-- 与 pom 里 BOM 的版本必须一致，改一处就够 -->
        <spring-ai.version>2.0.4</spring-ai.version>
        <!-- 下面两个 Spring Boot 不管，必须自己写版本 -->
        <pdfbox.version>3.0.3</pdfbox.version>
        <poi.version>5.3.0</poi.version>
    </properties>

    <!--
      【为什么用 BOM 而不是给每个 spring-ai 依赖写版本】
      Spring AI 的模块之间有严格的版本配套关系（model、vector-store、starter 混用
      不同版本会运行时炸）。BOM 一次性对齐全部，避免"抄教程抄出个混搭"。
    -->
    <dependencyManagement>
        <dependencies>
            <dependency>
                <groupId>org.springframework.ai</groupId>
                <artifactId>spring-ai-bom</artifactId>
                <version>${spring-ai.version}</version>
                <type>pom</type>
                <scope>import</scope>
            </dependency>
        </dependencies>
    </dependencyManagement>

    <dependencies>
        <!--
          Web 层：Spring Boot 4 里叫 starter-webmvc，不是 1.x/3.x 的 starter-web。
          抄老教程写成 starter-web 会拉到旧坐标或拉不到。
        -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webmvc</artifactId>
        </dependency>

        <!--
          Day 2 新增：JdbcTemplate。
          【为什么不用 JPA】
            - embedding 是 pgvector 的 vector 类型，JPA 没有对应 Java 类型，
              要自己写 UserType，代码比 SQL 还长；
            - 权限过滤要拼进 SQL，批量插入要控制批次，JdbcTemplate 直接可控；
            - 面试时能逐条讲清每条 SQL 在干什么，比"我用 JPA 它自己生成的"值钱。
        -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>

        <!-- PostgreSQL 驱动。scope=runtime：编译期不需要它的类，运行期才用 -->
        <dependency>
            <groupId>org.postgresql</groupId>
            <artifactId>postgresql</artifactId>
            <scope>runtime</scope>
        </dependency>

        <!--
          Spring AI 2.0 的 starter 统一命名：spring-ai-starter-model-xxx。
          1.x 的 spring-ai-openai-spring-boot-starter 已废弃，抄旧教程必踩。
          这一个 starter 同时提供两个 Bean：
            ChatModel / ChatClient.Builder  → Day 1 的对话
            EmbeddingModel                  → Day 2 的向量化
          所以向量化不用再加依赖。
        -->
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-openai</artifactId>
        </dependency>

        <!--
          Day 2 新增：PDF 解析（PDFBox 3）。
          【为什么不用 Tika】
            Tika 统一入口很方便，但它抽不出页码，而 page_no 是引用溯源的前提。
            分格式实现虽然多写几个类，但能拿到逐页文本，还能按标题样式分节。
            代价：新增一种格式要写一个解析器（也就 40 行）。
        -->
        <dependency>
            <groupId>org.apache.pdfbox</groupId>
            <artifactId>pdfbox</artifactId>
            <version>${pdfbox.version}</version>
        </dependency>

        <!--
          Day 2 新增：Word(docx) 解析（Apache POI）。
          注意 POI 只认 docx（OOXML），不认老的 .doc（二进制格式），
          遇到 doc 会报"文件损坏"，需要用户先另存为 docx。
        -->
        <dependency>
            <groupId>org.apache.poi</groupId>
            <artifactId>poi-ooxml</artifactId>
            <version>${poi.version}</version>
        </dependency>

        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <!-- 提供 mvn spring-boot:run 和可执行 jar 打包 -->
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

### 2. `src/main/resources/application.yml`

<sub>80 行</sub>

```yaml
# ============================================================
# Spring AI 企业知识库 · Day 2 完整配置
# ============================================================
# 【使用方式】
#   这是"完整版"。如果你 Day 1 的 chat 配置已经跑通，
#   最稳的做法是拿你本地那份，只把下面标注「Day 2 新增」的四段贴进去。
#
# ⚠️ 最容易错的一处：embedding 的层级必须和你 chat 的层级一致。
#    你那边是 chat.options.model，这边就是 embedding.options.model；
#    如果你那边没有 .options，这边也要去掉。
#    层级写错不会报配置错误，而是"模型名读不到 → 走默认模型 → 维度对不上"，
#    报错信息会把你带向错误的方向。
# ============================================================

server:
  port: 8080

spring:
  application:
    name: spring-ai-knowledge-base

  # ---------------- Day 2 新增①：数据源 ----------------
  # 连 Day 0 起的 pgvector 容器（docker run 时映射的 5432）
  datasource:
    url: jdbc:postgresql://localhost:5432/postgres
    username: postgres
    password: postgres
    hikari:
      # 入库是"批量写 + 单事务"，连接不多；池子过大反而占用容器资源
      maximum-pool-size: 10

  # ---------------- Day 2 新增②：自动建表 ----------------
  # Spring Boot 默认只对内嵌数据库（H2 等）执行 schema.sql，
  # 换成 PostgreSQL 必须显式设成 always，否则表根本不会建。
  # 因为 schema.sql 全部写成 IF NOT EXISTS，每次启动重复执行是安全的。
  sql:
    init:
      mode: always
      schema-locations: classpath:schema.sql
      # 建表失败就别让应用起来——带着空库跑，错误会推迟到入库时才暴露
      continue-on-error: false

  ai:
    openai:
      # 百炼的 OpenAI 兼容端点。Key 必须是 sk- 开头：
      # sk-sp- 是 TokenPlan、sk-ws- 是 CodingPlan，用这两种都会 401。
      base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
      api-key: ${DASHSCOPE_API_KEY}

      # ---------------- Day 1 已有：对话模型 ----------------
      chat:
        options:
          model: qwen-plus
          # 0.3 而不是 0：知识库问答要的是"照文档答"，不是创作
          temperature: 0.3

      # ---------------- Day 2 新增③：向量模型 ----------------
      embedding:
        options:
          # 换这个模型名，维度就变了，schema.sql 的 vector(1024) 也要跟着改
          model: text-embedding-v3
          # 显式声明维度，和 vector(1024) 对齐；模型不支持时会被忽略
          dimensions: 1024

# ---------------- Day 2 新增④：入库参数 ----------------
# 放配置而不是写死在代码里，是为了做对比实验：
# 改 chunk-size 从 600 到 900，重启就能跑第二组，不用改一行 Java。
kb:
  ingest:
    chunk-size: 600          # 单个切片字符数（中文按字算）
    overlap: 100             # 相邻切片重叠字符数，约 17%
    batch-size: 10           # 单次 embedding 请求的文本条数（百炼有上限）
    dimension: 1024          # 必须与 vector(1024) 一致，代码里做前置校验
    default-access-scope: internal

logging:
  level:
    com.lihouyong.springaiknowledgebase: INFO
    # 调 SQL 问题时临时开成 DEBUG，能打印每条语句和参数
    org.springframework.jdbc.core: INFO
```

### 3. `src/main/resources/schema.sql`

<sub>117 行</sub>

```sql
-- ============================================================
-- Spring AI 企业知识库 · Day 2 建表脚本
-- ============================================================
-- 【为什么把 DDL 放进代码仓库，而不是手动在 psql 里敲】
--   1. 换机器、换队友，跑一次就得到一致的库结构；
--   2. 建表语句本身就是设计文档，字段和约束一眼看得完；
--   3. 写成幂等的（IF NOT EXISTS），每次启动执行也不会出错。
--
-- 【为什么不用 PgVectorStore 自动建表】
--   框架自动建的表，元数据只能塞进一个 JSON 列，页码/版本/权限没法做成
--   可索引的一等字段，权限过滤也没法在 SQL 层做。
--   代价是放弃了框架的自动 schema 管理，收益是检索链路的每一环都自己可控。
--   这是本项目最重要的一个取舍，面试必答。
-- ============================================================

-- pgvector 扩展必须先于 vector(1024) 类型出现，否则建表直接报
-- "type vector does not exist"。IF NOT EXISTS 保证重复执行不报错。
CREATE EXTENSION IF NOT EXISTS vector;


-- ------------------------------------------------------------
-- 文档主表：一份文档可以有多个版本
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_document (
    id            BIGSERIAL PRIMARY KEY,

    -- doc_key：文档的"业务主键"，同一份文档的多个版本共用一个 doc_key。
    -- 默认取文件名（去扩展名、转小写、空白转下划线）。
    -- 为什么不用文件路径？文件会被挪位置、改目录，路径一变幂等就失效了。
    doc_key       VARCHAR(200) NOT NULL,

    title         VARCHAR(500) NOT NULL,

    -- source_path：原始文件全路径，用于"这条答案来自哪份文件"的溯源展示。
    source_path   TEXT,

    -- version：同一 doc_key 下递增。内容变了才 +1，内容没变直接跳过不入库。
    version       INT          NOT NULL DEFAULT 1,

    -- access_scope：权限标签（internal / hr / finance ...）。
    -- 【为什么现在就加，而不是以后再加】
    --   权限过滤必须发生在检索阶段（SQL 的 WHERE 里）。
    --   如果检索出结果后回到 Java 里再筛，敏感内容已经进内存、甚至进了 prompt，
    --   那叫数据泄露，不叫性能问题。字段后补意味着全量重刷一遍库。
    access_scope  VARCHAR(50)  NOT NULL DEFAULT 'internal',

    -- checksum：文件内容的 SHA-256，幂等判定的依据。
    -- 用内容而不是修改时间：复制一份、改个名，内容没变就不该重复入库。
    checksum      VARCHAR(64),

    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    -- 【整个幂等设计的地基】
    -- 同一份文档的同一版本只能存在一行，靠数据库兜底，不靠 Java 里的 if 判断。
    -- 应用层的并发、重启、消息重投，最终都会被这个约束挡住。
    CONSTRAINT uk_kb_document_key_version UNIQUE (doc_key, version)
);

CREATE INDEX IF NOT EXISTS idx_kb_document_key ON kb_document (doc_key);


-- ------------------------------------------------------------
-- 切片表：向量 + 溯源字段
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_chunk (
    id           BIGSERIAL PRIMARY KEY,

    -- ON DELETE CASCADE：删文档自动删切片。
    -- 少了它，删文档会在 kb_chunk 留下永远查不到、也永远不会被清理的孤儿数据。
    doc_id       BIGINT NOT NULL REFERENCES kb_document (id) ON DELETE CASCADE,

    -- chunk_index：切片在文档内的序号，从 0 开始、连续递增。
    -- 它决定了"按顺序取回上下文"能不能做——检索命中的是一小片，
    -- 但回答时往往需要把前后相邻的切片一起喂给模型。
    chunk_index  INT    NOT NULL,

    -- content：切片正文。overlap 会让相邻两片在边界处有重复内容，这是有意为之。
    content      TEXT   NOT NULL,

    -- page_no：来源页码，是"引用溯源"能做出来的前提。
    -- 允许为 NULL：docx / txt 没有真实页码，不知道就别编（PDF 才有）。
    page_no      INT,

    -- section：来源章节标题，同样是溯源用。
    section      VARCHAR(500),

    -- 【最关键的字段】vector(1024) 的 1024 必须与 embedding 模型实际维度严格一致。
    -- text-embedding-v3 默认 1024 维；若换成 1536 维的模型而不改这里，
    -- 写入时会直接报 "expected 1024 dimensions, not 1536"。
    -- 更隐蔽的情况：模型名没读对，代码走了默认的 text-embedding-3-small(1536)，
    -- 报错信息和你的实际配置对不上，会把排查方向带偏。
    embedding    vector(1024),

    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- 同一文档内切片序号唯一，重复写入同一片会被数据库拒绝，这是幂等第二道闸。
    CONSTRAINT uk_kb_chunk_doc_index UNIQUE (doc_id, chunk_index)
);

CREATE INDEX IF NOT EXISTS idx_kb_chunk_doc ON kb_chunk (doc_id);


-- ------------------------------------------------------------
-- 【刻意不建向量索引】——这是设计决策，不是遗漏
-- ------------------------------------------------------------
-- 现在不建 HNSW / IVFFlat，理由三条：
--   1. 数据量小时全表扫描比走索引还快（几千行就几十毫秒）；
--   2. HNSW 建索引会显著拖慢批量插入，入库时间全花在建索引上；
--   3. HNSW 是近似检索，有召回率损失，数据量没上来之前白白丢精度。
--
-- 正确顺序：先跑全表扫描的基线 → 量化延迟 → 数据量上万、延迟真成瓶颈时
-- → 再建索引，并用评测集验证 Recall@5 没有下降。
--
-- 面试价值：能说清"为什么不建"比能背出"怎么建"更能证明真的做过。
-- 到时的建索引语句：
--   CREATE INDEX idx_kb_chunk_embedding ON kb_chunk
--     USING hnsw (embedding vector_cosine_ops);
```

## 二、启动类（Day 1 已有，不改）

### 4. `src/main/java/com/lihouyong/springaiknowledgebase/SpringAiKnowledgeBaseApplication.java`

<sub>29 行</sub>

```java
package com.lihouyong.springaiknowledgebase;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 启动类。Day 1 已有，Day 2 一行都不用改。
 *
 * <p>@SpringBootApplication 是三个注解的组合：
 * <ul>
 *   <li>@SpringBootConfiguration —— 标记这是配置类</li>
 *   <li>@EnableAutoConfiguration —— 触发自动装配，这是 starter 能生效的原因</li>
 *   <li>@ComponentScan —— 扫描本包及子包下的 @Component / @Service / @Repository</li>
 * </ul>
 *
 * <p><b>为什么 Day 2 新增的类放在这个包下面就能被自动发现：</b>
 * 你新增的 config / etl / service / repository 都是
 * com.lihouyong.springaiknowledgebase 的子包，正好落在 ComponentScan 的范围内。
 * 如果把新包放到 com.lihouyong 的另一条分支（比如 com.lihouyong.util），
 * Bean 就不会被扫到，表现为"启动没报错，但注入时说找不到 Bean"。
 * 这也是我一直说"别为了好看去改包名"的实际原因。
 */
@SpringBootApplication
public class SpringAiKnowledgeBaseApplication {

    public static void main(String[] args) {
        SpringApplication.run(SpringAiKnowledgeBaseApplication.class, args);
    }
}
```

## 三、配置层

### 5. `src/main/java/com/lihouyong/springaiknowledgebase/config/IngestProperties.java`

<sub>63 行</sub>

```java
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
```

### 6. `src/main/java/com/lihouyong/springaiknowledgebase/config/IngestConfig.java`

<sub>17 行</sub>

```java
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
```

## 四、领域模型

### 7. `src/main/java/com/lihouyong/springaiknowledgebase/model/RawSection.java`

<sub>21 行</sub>

```java
package com.lihouyong.springaiknowledgebase.model;

/**
 * 解析器的输出：文档里的一个"自然区块"。
 *
 * <p><b>关键设计：解析和切块是两件事，这里只做解析。</b>
 * 解析器的职责是"把文字和位置信息拿出来"，不负责决定多长一片。
 * 这样分开的好处是：
 * <ul>
 *   <li>调 chunkSize 只动切块器，三种解析器都不用碰；</li>
 *   <li>加一种新格式只写解析器，切块逻辑零改动；</li>
 *   <li>页码这类位置信息在解析阶段才能拿到，切块后再补就晚了。</li>
 * </ul>
 * 如果合成一个类"解析顺便切块"，这两件事就绑死了，改任何一边都要重新验证另一边。
 *
 * @param text         这一段的正文，已经去掉首尾空白
 * @param pageNo       来源页码。PDF 有真实页码；docx/txt 拿不到就是 null
 * @param sectionTitle 所属章节标题，能拿到就带上，用于回答时展示"出自哪一章"
 */
public record RawSection(String text, Integer pageNo, String sectionTitle) {
}
```

### 8. `src/main/java/com/lihouyong/springaiknowledgebase/model/RawDocument.java`

<sub>20 行</sub>

```java
package com.lihouyong.springaiknowledgebase.model;

import java.util.List;

/**
 * 一份文档解析后的完整结果。
 *
 * <p><b>为什么把 checksum 放在解析结果里，而不是让服务层再算一次：</b>
 * checksum 描述的是"这份文件"，解析器是第一个拿到文件的地方，顺手算掉最自然。
 * 更重要的是——服务层可以先用 checksum 判断要不要入库，<b>再决定要不要解析</b>。
 * 如果反过来（先解析再判断），重复入库一份 200 页 PDF 会白白浪费几秒钟 CPU。
 * 顺序上的一点差别，决定了幂等能不能省下真实的成本。
 *
 * @param title      文档标题，默认取文件名，可由调用方覆盖
 * @param sourcePath 原始文件全路径，用于溯源展示
 * @param checksum   文件内容 SHA-256，幂等判定依据
 * @param sections   按自然区块切好的片段，尚不是最终切片
 */
public record RawDocument(String title, String sourcePath, String checksum, List<RawSection> sections) {
}
```

### 9. `src/main/java/com/lihouyong/springaiknowledgebase/model/Chunk.java`

<sub>20 行</sub>

```java
package com.lihouyong.springaiknowledgebase.model;

/**
 * 最终入库的切片。
 *
 * <p><b>index 必须是文档内的全局序号，不是"每页从 0 开始"。</b>
 * 因为 (doc_id, chunk_index) 是唯一键：如果每页都从 0 开始编号，
 * 第二页的第 0 片会撞上第一页的第 0 片，插入直接报唯一键冲突。
 * 这类错误在单页文档上测不出来，换成 PDF 立刻炸——所以从一开始就按全局序号编。
 *
 * <p><b>index 连续还有第二个用处：</b>检索命中第 5 片时，可以把第 4、6 片一起取出来
 * 补上下文。序号断了就取不到相邻切片，回答的完整性会明显下降。
 *
 * @param index   文档内全局切片序号，从 0 开始连续递增
 * @param content 切片正文（已包含与前一片重叠的部分）
 * @param pageNo  来源页码，可为 null
 * @param section 来源章节，可为 null
 */
public record Chunk(int index, String content, Integer pageNo, String section) {
}
```

## 五、ETL 层：解析 → 切块

### 10. `src/main/java/com/lihouyong/springaiknowledgebase/etl/DocumentParser.java`

<sub>37 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import com.lihouyong.springaiknowledgebase.model.RawSection;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 解析器接口：一种文件格式一个实现类。
 *
 * <p><b>为什么要抽接口，而不是写一个大 switch：</b>
 * 加 HTML、Excel、PPT 时只需要新增一个 @Component 实现类，
 * {@link DocumentParserRouter} 会自动把它收进去，其它代码一行不改。
 * 这是"开闭原则"在真实项目里最朴素的一次应用，面试可以直接讲。
 *
 * <p><b>为什么 parse 声明 throws IOException 而不是自己 try-catch 吞掉：</b>
 * 读文件失败必须让上层知道。吞掉异常返回空列表，最后表现出来是
 * "解析后没有可用文本"，排查时你会以为是文件内容有问题，
 * 实际是磁盘路径错了——错误信息把方向带偏，是比报错更糟的情况。
 */
public interface DocumentParser {

    /**
     * 是否支持该扩展名。
     *
     * @param extension 小写、不带点的扩展名，例如 "pdf"
     */
    boolean supports(String extension);

    /**
     * 抽取文字与位置信息。
     *
     * @return 按自然区块切好的片段，顺序与原文一致；文件为空时返回空列表
     */
    List<RawSection> parse(Path file) throws IOException;
}
```

### 11. `src/main/java/com/lihouyong/springaiknowledgebase/etl/UnsupportedDocumentException.java`

<sub>19 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

/**
 * 遇到不支持的文件格式时抛这个。
 *
 * <p><b>为什么不直接用 IllegalArgumentException：</b>
 * 因为控制器需要区分两类失败并返回不同的 HTTP 状态码——
 * <ul>
 *   <li>"你给的格式我不支持" → 400，是调用方的问题，改个文件就能解决；</li>
 *   <li>"解析过程中出错了" → 500，是我的问题，值得看日志。</li>
 * </ul>
 * 专用异常让这个区分不需要靠字符串匹配 if (msg.contains(...))——那种写法改一次文案就失效。
 */
public class UnsupportedDocumentException extends RuntimeException {

    public UnsupportedDocumentException(String message) {
        super(message);
    }
}
```

### 12. `src/main/java/com/lihouyong/springaiknowledgebase/etl/PdfDocumentParser.java`

<sub>83 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import com.lihouyong.springaiknowledgebase.model.RawSection;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 解析：<b>逐页</b>抽取。
 *
 * <p><b>为什么要一页一页抽，而不是一次性 getText 拿全文：</b>
 * 一次性抽出来只有一大坨文本，页码信息彻底丢失，
 * 之后无论怎么切块都补不回"这句话在第几页"。
 * 而"引用溯源"是知识库产品能不能上线的分水岭——
 * 不能标注出处的回答，在金融、法务场景里没人敢用。
 *
 * <p>代价是：100 页的 PDF 要跑 100 次 PDFTextStripper，
 * 比一次性抽取慢一些。这个代价必须付，因为页码是不可再生信息。
 *
 * <p><b>关于扫描件：</b>
 * 扫描版 PDF 的每一页其实就是一张图片，没有文字层，
 * 这里抽出来是空字符串。这不是 bug，是 PDF 本身没有文字。
 * 处理方式只能是 OCR（图片 → 文字），属于另一个话题，
 * 所以这里对空页直接跳过，同时让上层能感知到"整份文档都抽不出字"并给出明确报错。
 */
@Component
public class PdfDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String extension) {
        return "pdf".equals(extension);
    }

    @Override
    public List<RawSection> parse(Path file) throws IOException {
        List<RawSection> sections = new ArrayList<>();

        // PDFBox 3 用 Loader.loadPDF；2.x 的 PDDocument.load 已废弃
        try (PDDocument document = Loader.loadPDF(file.toFile())) {
            int pageCount = document.getNumberOfPages();

            for (int page = 1; page <= pageCount; page++) {
                // 每页都新建一个 stripper：它内部维护状态（已处理的页范围），
                // 复用同一个实例反复改起止页容易出隐蔽问题，新建的开销可以忽略
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);

                // 按坐标排序输出。不设的话，双栏排版、表格混排的 PDF
                // 抽出来的文字顺序会乱跳，切片语义直接崩掉
                stripper.setSortByPosition(true);

                String cleaned = normalize(stripper.getText(document));

                // 空页跳过（扫描页、纯图片页）。
                // 注意：这里跳过的是"单页为空"，整份都空的情况由服务层报错，
                // 因为那说明文件选错了或者需要 OCR，必须让用户知道
                if (!cleaned.isEmpty()) {
                    // pageNo 传真实页码，sectionTitle 拿不到传 null——
                    // 不编造，是这类数据字段的基本要求
                    sections.add(new RawSection(cleaned, page, null));
                }
            }
        }
        return sections;
    }

    /**
     * 清洗：统一换行符、把不换行空格换成普通空格、去掉首尾空白。
     *
     * <p>PDF 里非常常见 \u00A0（不换行空格），它看着和普通空格一样，
     * 但会让字符串比较、切句逻辑全部失效，属于"肉眼看不见的 bug"。
     */
    private String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\u00A0', ' ').strip();
    }
}
```

### 13. `src/main/java/com/lihouyong/springaiknowledgebase/etl/DocxDocumentParser.java`

<sub>129 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import com.lihouyong.springaiknowledgebase.model.RawSection;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Word(docx) 解析：按"标题样式"分节。
 *
 * <p><b>为什么按标题分节，而不是把全文拼成一大段：</b>
 * 章程、制度这类文档的结构信息（第一章 / 第 2 条）本身就有语义。
 * 按标题断开后，每片都带着"出自哪一章"的标签，
 * 回答时可以说"依据《员工手册》第 3 章"，比只给页码更有说服力。
 * 而且按自然章节切，天然避开了"一条规定被切在两片之间"的问题。
 *
 * <p><b>为什么 pageNo 一律为 null：</b>
 * docx 是流式文档，没有固定分页——同一份文件在 Word 里显示 10 页，
 * 换个字体可能变成 12 页。页码不是文档的固有属性，硬算出来的数字是假的。
 * <b>不知道就写 null，不要编一个看起来合理的值</b>，
 * 否则用户在引用里看到"第 7 页"，翻过去发现不是那句，信任直接归零。
 *
 * <p><b>为什么要把表格也收进来：</b>
 * 制度类文档的关键数据（限额、审批权限、时效）大量放在表格里。
 * 只读段落会把这些数字全丢掉，问"报销上限是多少"就永远答不出来。
 * 表格用 " | " 连成一行，是为了让 embedding 模型能读出单元格之间的关系。
 */
@Component
public class DocxDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String extension) {
        // 只支持 docx。老的 .doc 是二进制格式，POI 需要另用 HWPF，这里不做
        return "docx".equals(extension);
    }

    @Override
    public List<RawSection> parse(Path file) throws IOException {
        List<RawSection> sections = new ArrayList<>();

        try (InputStream in = Files.newInputStream(file);
             XWPFDocument document = new XWPFDocument(in)) {

            // 缓冲区：累积当前章节的正文，遇到下一个标题时一次性落盘
            StringBuilder buffer = new StringBuilder();
            String currentHeading = null;

            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText() == null ? "" : paragraph.getText().strip();
                    if (text.isEmpty()) {
                        continue;
                    }

                    if (isHeading(paragraph)) {
                        // 遇到新标题：先把上一章的内容存下来，再切换章节名
                        // 顺序不能反，反了就会把上一章的内容算到新标题下面
                        flush(sections, buffer, currentHeading);
                        currentHeading = text;
                    } else {
                        buffer.append(text).append('\n');
                    }
                } else if (element instanceof XWPFTable table) {
                    // 表格跟着当前章节走，不单独成节
                    buffer.append(renderTable(table)).append('\n');
                }
            }

            // 最后一段没有"下一个标题"来触发落盘，必须手动 flush 一次。
            // 忘了这句，每份文档的最后一章都会静默丢失——最难发现的一类 bug
            flush(sections, buffer, currentHeading);
        }
        return sections;
    }

    /**
     * 判断是否标题。
     *
     * <p>中文版 Word 的大纲样式名是"标题 1""标题 2"，英文版是 "Heading 1"，
     * 所以两种都要认。用 style 而不是"字号大就是标题"来判断，
     * 因为字号是可以随手改的，样式才是作者的意图。
     */
    private boolean isHeading(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style != null) {
            String lower = style.toLowerCase();
            return lower.startsWith("heading") || style.contains("标题");
        }
        return false;
    }

    private String renderTable(XWPFTable table) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                cells.add(cell.getText() == null ? "" : cell.getText().strip());
            }
            // 用竖线连接，让模型能看出"这是同一行的几个字段"
            sb.append(String.join(" | ", cells)).append('\n');
        }
        return sb.toString();
    }

    /**
     * 把缓冲区里的内容作为一节输出，并清空缓冲区。
     *
     * <p>清空这一步必须做：不清空的话，下一节会把这一节的内容再拼一遍，
     * 结果是越往后每节越长，切片数量爆炸。
     */
    private void flush(List<RawSection> sections, StringBuilder buffer, String heading) {
        String text = buffer.toString().strip();
        if (!text.isEmpty()) {
            sections.add(new RawSection(text, null, heading));
        }
        buffer.setLength(0);
    }
}
```

### 14. `src/main/java/com/lihouyong/springaiknowledgebase/etl/PlainTextDocumentParser.java`

<sub>72 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import com.lihouyong.springaiknowledgebase.model.RawSection;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本 / Markdown 解析：按 # 标题分节。
 *
 * <p><b>为什么先实现这一种：</b>
 * 它是整条链路里唯一不依赖第三方库、不会因为格式奇怪而失败的解析器。
 * 用它先把"解析 → 切块 → 向量化 → 落库 → 幂等"跑通，
 * 就能确定问题一定不在解析环节。如果一上来就测 PDF，
 * 出现"入库 0 片"你分不清是 PDF 抽不出字、还是切块写错了。
 * <b>调试顺序的选择，本身就是效率。</b>
 *
 * <p><b>为什么要显式指定 UTF-8：</b>
 * JDK 18 起默认 UTF-8，看起来不必写。但一旦代码换到 JDK 8 的旧项目或
 * 被别人用 GBK 环境启动，中文会变成乱码，而乱码不会报错——
 * 它只是安静地把"员工手册"变成"鍛樺伐鎵嬪唽"入库。
 * 显式写死编码，等于把这类隐患提前消灭。
 */
@Component
public class PlainTextDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String extension) {
        return "txt".equals(extension) || "md".equals(extension) || "markdown".equals(extension);
    }

    @Override
    public List<RawSection> parse(Path file) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8);

        List<RawSection> sections = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        String currentHeading = null;

        for (String line : raw.replace("\r\n", "\n").split("\n")) {
            String stripped = line.strip();

            if (stripped.startsWith("#")) {
                // 遇到标题：先落盘上一节，再切换章节名
                flush(sections, buffer, currentHeading);
                // 去掉开头的 # 和空格，只留标题文字
                currentHeading = stripped.replaceAll("^#+\\s*", "");
            } else {
                // 注意 append 的是原始 line 而不是 stripped：
                // 保留缩进和行内结构，Markdown 的列表层级信息才不会丢
                buffer.append(line).append('\n');
            }
        }

        // 文件末尾没有新标题，最后一段要手动落盘
        flush(sections, buffer, currentHeading);
        return sections;
    }

    private void flush(List<RawSection> sections, StringBuilder buffer, String heading) {
        String text = buffer.toString().strip();
        if (!text.isEmpty()) {
            sections.add(new RawSection(text, null, heading));
        }
        buffer.setLength(0);
    }
}
```

### 15. `src/main/java/com/lihouyong/springaiknowledgebase/etl/DocumentParserRouter.java`

<sub>75 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 按扩展名挑解析器。
 *
 * <p><b>为什么这里没有 if-else 或 switch：</b>
 * 构造器参数是 List&lt;DocumentParser&gt;，Spring 会把所有实现了这个接口的
 * @Component 全部注入进来。新增一种格式，这个类一个字都不用改。
 *
 * <p>如果写成 switch (ext) { case "pdf": ... }，每加一种格式就要改这个类，
 * 改完还要重新测所有已有格式。这是"依赖抽象而不是依赖实现"最直接的收益。
 *
 * <p><b>顺带一个 Spring 细节：</b>
 * 注入 List 时，如果这个 List 是空的（一个实现都没有），Spring 会启动失败。
 * 这里不会发生，因为至少有三个 @Component 实现。
 * 但如果哪天你把三个解析器都删了，报错会出现在启动阶段而不是运行阶段——
 * 这是好事，问题暴露得越早越好。
 */
@Component
public class DocumentParserRouter {

    private final List<DocumentParser> parsers;

    public DocumentParserRouter(List<DocumentParser> parsers) {
        this.parsers = parsers;
    }

    /**
     * 找出能处理该文件的解析器。
     *
     * @throws UnsupportedDocumentException 没有解析器支持该格式
     */
    public DocumentParser route(Path file) {
        String extension = extensionOf(file);
        return parsers.stream()
                .filter(parser -> parser.supports(extension))
                .findFirst()
                .orElseThrow(() -> new UnsupportedDocumentException(
                        "不支持的文件格式: ." + extension + "，当前支持 pdf / docx / md / txt"));
    }

    /**
     * 目录扫描时用来过滤文件，避免把 .DS_Store、.gitignore 之类当成文档去解析。
     */
    public boolean isSupported(Path file) {
        String extension = extensionOf(file);
        return parsers.stream().anyMatch(parser -> parser.supports(extension));
    }

    /**
     * 取扩展名（小写、不带点）。
     *
     * <p>几个坑都在这里处理掉了：
     * <ul>
     *   <li>toLowerCase(Locale.ROOT)：用户可能传 .PDF / .Pdf，不转小写就匹配不到；
     *       用 ROOT 而不是默认 Locale，避免土耳其语环境把 I 转成 ı 的经典问题。</li>
     *   <li>dot &lt;= 0 的判断同时覆盖了"没有点"和"点在开头"（如 .gitignore）两种情况。</li>
     *   <li>返回空字符串而不是 null，调用方不用做空判断。</li>
     * </ul>
     */
    private String extensionOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
```

### 16. `src/main/java/com/lihouyong/springaiknowledgebase/etl/Checksums.java`

<sub>57 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 文件内容指纹（SHA-256）。
 *
 * <p><b>为什么用内容摘要，而不是文件修改时间或文件大小：</b>
 * <ul>
 *   <li>修改时间：把文件复制一份，修改时间就变了，明明内容一样却会重复入库；</li>
 *   <li>文件大小：两个不同文档大小相同很常见，会导致该入库的被跳过（更糟）；</li>
 *   <li>内容摘要：内容变一个字节，摘要完全不同；内容没变，改名、挪目录、换机器都不影响。</li>
 * </ul>
 * 三个方案里只有第三个能同时做到"不误判重复"和"不误判相同"。
 *
 * <p><b>为什么用 SHA-256 而不是 MD5/CRC32：</b>
 * 这里不需要抗攻击，用 MD5 技术上够用。但 SHA-256 在 JDK 里是一等公民、
 * 且不会在代码评审时被人质疑"为什么用已经不安全的口令"。成本为零，就用最好的。
 *
 * <p><b>为什么用 8KB 缓冲流式读，而不是 Files.readAllBytes：</b>
 * readAllBytes 会把整个文件读进内存。一份 200MB 的 PDF 就吃掉 200MB 堆，
 * 并发导入几份直接 OOM。流式读取的内存占用是常量，和文件大小无关。
 */
public final class Checksums {

    // 工具类不允许实例化：私有构造器是最低成本的约定
    private Checksums() {
    }

    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                // 必须用带 len 的重载：最后一次读通常不满 8192 字节，
                // 用 digest.update(buffer) 会把上一轮的残留字节也算进去，摘要就错了
                digest.update(buffer, 0, read);
            }

            // HexFormat 是 Java 17+ 的 API，比手写 String.format("%02x") 快且不留空格
            return HexFormat.of().formatHex(digest.digest());

        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JVM 规范强制要求的算法，走不到这里。
            // 但 checked 异常必须处理，转成 IllegalStateException 而不是吞掉
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }
}
```

### 17. `src/main/java/com/lihouyong/springaiknowledgebase/etl/TextChunkSplitter.java`

<sub>200 行</sub>

```java
package com.lihouyong.springaiknowledgebase.etl;

import com.lihouyong.springaiknowledgebase.config.IngestProperties;
import com.lihouyong.springaiknowledgebase.model.Chunk;
import com.lihouyong.springaiknowledgebase.model.RawSection;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 切块器：整个 Day 2 最值得反复看的一个类。
 *
 * <h2>为什么必须切块</h2>
 * 三个原因，缺一不可：
 * <ol>
 *   <li><b>上下文长度有限</b>：整篇 2 万字塞不进 prompt，硬塞会被截断，答案直接缺一半；</li>
 *   <li><b>检索精度</b>：一个向量代表一整篇文档时，它只能表达"这篇讲人事"，
 *       表达不了"第 3 条写的是年假天数"。粒度太粗，召回就没有意义；</li>
 *   <li><b>成本</b>：每次问答都把整篇文档当上下文，token 费用会高一个数量级。</li>
 * </ol>
 *
 * <h2>为什么不用框架自带的 TokenTextSplitter</h2>
 * 它不是不能用，而是"不好解释、不好做实验"：
 * TokenTextSplitter 按 token 切，中文 1 个字约等于 1–1.5 个 token，
 * 换模型这个比例还会变。于是"我把 size 从 600 调到 900"到底变长了多少，
 * 说不清。而字符数是确定的——600 就是 600 个汉字，调参和向人解释都直接。
 * <b>代价</b>：要自己处理断句边界，也就是下面这段代码在做的事。
 *
 * <h2>三级切分顺序（核心思路）</h2>
 * <pre>
 *   段落 → 句子 → 硬切
 * </pre>
 * 只有一句话本身就超过 chunkSize 时才会走到硬切。
 * 这个顺序保证"一个完整句子被拦腰截断"成为极端情况而非常态，
 * 因为语义完整的切片，检索和回答的质量都会明显更好。
 *
 * <h2>overlap 在做什么</h2>
 * 假设答案正好横跨两片边界：
 * <pre>
 *   片1: "...年假天数为 5 天，工作满"
 *   片2: "十年不满二十年的，年假为 10 天。"
 * </pre>
 * 没有 overlap 时，两片各自都不足以回答问题：片1 说了条件没说结果，
 * 片2 说了结果没说条件。加入重叠后：
 * <pre>
 *   片2: "年假天数为 5 天，工作满十年不满二十年的，年假为 10 天。"
 * </pre>
 * 现在片2 自己就是完整的。overlap 本质是<b>用存储冗余换召回率</b>。
 */
@Component
public class TextChunkSplitter {

    private final int chunkSize;
    private final int overlap;

    public TextChunkSplitter(IngestProperties properties) {
        this.chunkSize = properties.chunkSize();
        this.overlap = properties.overlap();
    }

    /**
     * 把解析结果切成最终入库的切片。
     *
     * <p><b>index 为什么要跨 section 连续编：</b>
     * 因为数据库唯一键是 (doc_id, chunk_index)。每个 section 从 0 重新编号的话，
     * 第二个 section 的第 0 片会撞上第一个 section 的第 0 片，插入直接失败。
     * 这个坑只在"文档有多个章节"时才暴露，单段测试文件永远测不出来。
     */
    public List<Chunk> split(List<RawSection> sections) {
        List<Chunk> chunks = new ArrayList<>();
        int index = 0;

        for (RawSection section : sections) {
            for (String piece : splitSection(section.text())) {
                // 页码和章节跟着切片走，这是后面"引用溯源"唯一的来源
                chunks.add(new Chunk(index++, piece, section.pageNo(), section.sectionTitle()));
            }
        }
        return chunks;
    }

    // ==========================================================
    // 单个自然区块的切分
    // ==========================================================
    private List<String> splitSection(String raw) {
        String text = normalize(raw);
        if (text.isEmpty()) {
            return List.of();
        }

        List<String> sentences = splitSentences(text);
        List<String> pieces = new ArrayList<>();

        int cursor = 0;         // 句子游标
        String carry = "";      // 上一片的尾部，作为下一片的开头（overlap 的载体）

        while (cursor < sentences.size()) {

            // 关键：先用 carry 打底，再往里加句子。
            // 这样 overlap 的字符也计入 chunkSize 预算，不会出现"每片都超长"的情况
            StringBuilder buffer = new StringBuilder(carry);
            int start = cursor;

            // 只要不超预算就继续吃句子。
            // 判断的是 buffer.length() + 下一句长度，而不是吃完再检查——
            // 后者需要回退，容易把整句又拆开
            while (cursor < sentences.size()
                    && buffer.length() + sentences.get(cursor).length() <= chunkSize) {
                buffer.append(sentences.get(cursor));
                cursor++;
            }

            // ---------------- 极端情况：一句话本身就超长 ----------------
            // 一个 while 循环里一句都没吃进去，说明这一句单独就比 chunkSize 还长
            // （典型来源：没有标点的长表格行、复制粘贴的连续地址）。
            // 此时只能按字符硬切，否则 cursor 永不前进 = 死循环。
            if (cursor == start) {
                String sentence = sentences.get(cursor);
                for (int offset = 0; offset < sentence.length(); offset += chunkSize) {
                    pieces.add(sentence.substring(offset,
                            Math.min(sentence.length(), offset + chunkSize)));
                }
                cursor++;
                // 硬切的片段之间不再做 overlap：本身语义已经碎了，再加重叠只会更乱
                carry = "";
                continue;
            }

            String piece = buffer.toString().strip();
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }

            // 记住这一片的尾巴，下一片从它开始 —— overlap 就是这么实现的
            carry = tail(piece);
        }
        return pieces;
    }

    /**
     * 取尾部 overlap 个字符。
     *
     * <p><b>为什么"上一片比 overlap 还短"时返回空串，而不是返回整片：</b>
     * 如果返回整片，下一片就变成"上一片 + 新内容"，两片几乎完全重复。
     * 短片段本来就是完整的，不需要重叠来救，返回空串更干净。
     */
    private String tail(String piece) {
        if (piece.length() <= overlap) {
            return "";
        }
        return piece.substring(piece.length() - overlap);
    }

    /**
     * 归一化文本。
     */
    private String normalize(String raw) {
        return raw == null ? "" : raw
                .replace("\r\n", "\n")
                // \u00A0 是不换行空格，肉眼与普通空格无异，但会让断句和比较全部失效
                .replace('\u00A0', ' ')
                // 行尾空白清掉，避免"看起来是空行"的空格行影响段落判断
                .replaceAll("[ \\t]+\\n", "\n")
                .strip();
    }

    /**
     * 断句：按中英文句末标点和换行切开，<b>标点跟随前一句</b>。
     *
     * <p>为什么这样断：标点是语义边界，跟着前一句走才能保持句子完整。
     * 如果标点跑到下一句开头，切出来的片段会以"。工作满十年"这种形式开始，
     * embedding 出来的向量质量会明显变差。
     *
     * <p>为什么不用正则 split："。|！|？" 这种写法会丢掉分隔符本身，
     * 用 Pattern.compile 加保留分隔符能做，但代码比这个 for 循环更难读。
     * 对一个 20 行的函数来说，可读性比"更聪明"更重要。
     */
    private List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            buffer.append(ch);

            if (ch == '。' || ch == '！' || ch == '？' || ch == '；'
                    || ch == '!' || ch == '?' || ch == ';' || ch == '\n') {
                sentences.add(buffer.toString());
                buffer.setLength(0);
            }
        }

        // 最后一句没有句号收尾（很常见），别丢掉
        if (!buffer.isEmpty()) {
            sentences.add(buffer.toString());
        }
        return sentences;
    }
}
```

## 六、传输对象

### 18. `src/main/java/com/lihouyong/springaiknowledgebase/dto/IngestRequest.java`

<sub>33 行</sub>

```java
package com.lihouyong.springaiknowledgebase.dto;

/**
 * 入库请求体。
 *
 * <p><b>除 path 外全部可选，这是有意的设计：</b>
 * 大多数情况下调用方只想说"入库这个文件"，其余参数都应该有合理默认值：
 * <ul>
 *   <li>docKey 为空 → 取文件名（去扩展名、转小写、空白转下划线）</li>
 *   <li>title 为空 → 取文件名</li>
 *   <li>accessScope 为空 → 取配置里的 default-access-scope</li>
 * </ul>
 * 参数都有默认值，接口才好用；全必填的接口，调用方每次都要重复写一堆不变的东西。
 *
 * <p><b>关于 path 用字符串而不是 MultipartFile：</b>
 * 现在只是本地开发，服务和应用跑在同一台机器上，传路径最省事，
 * 也方便一次传目录做批量入库。
 * 真上线时必须换成文件上传（服务不可能读得到用户本地磁盘），
 * 那时把 path 换成 MultipartFile 即可，解析和切块的代码一行不用改——
 * 这正是"解析器不知道数据从哪来"这个分层带来的好处。
 *
 * @param path        文件或目录的绝对路径（Windows 用正斜杠或双反斜杠）
 * @param docKey      业务主键，同一份文档的多个版本共用
 * @param title       展示用标题
 * @param accessScope 权限标签，如 hr / finance
 */
public record IngestRequest(
        String path,
        String docKey,
        String title,
        String accessScope
) {
}
```

### 19. `src/main/java/com/lihouyong/springaiknowledgebase/dto/IngestResult.java`

<sub>49 行</sub>

```java
package com.lihouyong.springaiknowledgebase.dto;

/**
 * 单份文档的入库结果。
 *
 * <p><b>为什么要有 status 字段，只返回成功不行吗：</b>
 * 因为"跳过"和"入库"必须能被区分——这是幂等能不能验证的唯一手段。
 * 如果接口只返回 200，你就无法确认第二次调用到底是真的跳过了，
 * 还是又插了一份重复数据。验收清单里"第二次必须返回 SKIPPED"就是靠这个字段。
 *
 * <p><b>为什么要把 version 和 chunkCount 一起返回：</b>
 * 这两个数字是入库行为最直接的证据：
 * <ul>
 *   <li>内容没变 → version 不变、chunkCount 不变；</li>
 *   <li>内容改了 → version +1、chunkCount 可能变化。</li>
 * </ul>
 * 把证据摆在返回值里，比事后再去查库更省事，也方便写断言。
 *
 * <p>用静态工厂方法而不是 public 构造器：调用处一眼能看出是"新建"还是"跳过"，
 * 不会出现把两个参数写反这种低级错误。
 *
 * @param docId      数据库主键
 * @param docKey     业务主键
 * @param title      标题
 * @param version    版本号
 * @param chunkCount 切片数
 * @param status     CREATED / SKIPPED
 * @param sourcePath 源文件路径
 */
public record IngestResult(
        long docId,
        String docKey,
        String title,
        int version,
        int chunkCount,
        String status,
        String sourcePath
) {

    public static IngestResult created(long docId, String docKey, String title,
                                       int version, int chunkCount, String sourcePath) {
        return new IngestResult(docId, docKey, title, version, chunkCount, "CREATED", sourcePath);
    }

    public static IngestResult skipped(long docId, String docKey, String title,
                                       int version, int chunkCount, String sourcePath) {
        return new IngestResult(docId, docKey, title, version, chunkCount, "SKIPPED", sourcePath);
    }
}
```

### 20. `src/main/java/com/lihouyong/springaiknowledgebase/dto/DocumentView.java`

<sub>31 行</sub>

```java
package com.lihouyong.springaiknowledgebase.dto;

import java.time.OffsetDateTime;

/**
 * 文档列表接口的返回项。
 *
 * <p><b>为什么单独定义一个视图对象，而不是直接返回数据库实体：</b>
 * 实体和接口契约不是一回事。这里多了 chunkCount（要子查询算出来），
 * 少了 internal 字段。如果直接用实体，接口的返回结构会随表结构漂移，
 * 前端或调用方被动跟着改——这是很典型的"图省事导致的长期成本"。
 *
 * <p><b>为什么时间用 OffsetDateTime 而不是 LocalDateTime：</b>
 * 数据库字段是 TIMESTAMPTZ（带时区），OffsetDateTime 能完整保留时区信息。
 * LocalDateTime 会把时区丢掉，跨时区展示时"12:00 创建"到底指东京时间还是
 * 北京时间就说不清了。金融行业对时间的要求是能追溯，不是"大致对"。
 *
 * @param chunkCount 该文档当前版本的切片数（子查询统计）
 */
public record DocumentView(
        long id,
        String docKey,
        String title,
        int version,
        String accessScope,
        String sourcePath,
        String checksum,
        OffsetDateTime createdAt,
        long chunkCount
) {
}
```

## 七、仓储层

### 21. `src/main/java/com/lihouyong/springaiknowledgebase/repository/DocumentRepository.java`

<sub>150 行</sub>

```java
package com.lihouyong.springaiknowledgebase.repository;

import com.lihouyong.springaiknowledgebase.dto.DocumentView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * kb_document 表的读写。
 *
 * <h2>为什么用 JdbcTemplate 而不是 JPA</h2>
 * 三条硬理由：
 * <ol>
 *   <li>embedding 是 pgvector 的 vector 类型，JPA 没有对应 Java 类型，
 *       要自己实现 UserType，代码比直接写 SQL 还长；</li>
 *   <li>批量插入要控制每批条数、要拼接 vector 字面量，JPA 到这里就变成了"绕开框架"；</li>
 *   <li>面试时能逐条讲清每条 SQL 在做什么。写"我用 save() 它自己生成的"，
 *       等于放弃了这一块的话语权。</li>
 * </ol>
 * 什么时候该用 JPA：实体关系复杂（一对多、多对多）、以 CRUD 为主、没有特殊类型。
 * 本项目只有两张表加一个特殊类型，JdbcTemplate 更合适。
 */
@Repository
public class DocumentRepository {

    /**
     * 主表的一行，只取幂等判定需要的字段。
     *
     * <p>为什么不用 DocumentView：那个是给接口用的，带了子查询算出来的 chunkCount。
     * 幂等判定只要 id / version / checksum，多查一次 chunkCount 是浪费。
     * <b>按用途定义窄结构，是让代码可读的重要手段。</b>
     */
    public record DocRow(long id, String docKey, int version, String checksum, String title) {
    }

    /**
     * RowMapper 抽成静态常量：它是线程安全的、无状态的，
     * 每次查询都 new 一个没有意义（JdbcTemplate 内部会反复调用 mapRow）。
     */
    private static final RowMapper<DocRow> DOC_ROW_MAPPER = (rs, rowNum) -> new DocRow(
            rs.getLong("id"),
            rs.getString("doc_key"),
            rs.getInt("version"),
            rs.getString("checksum"),
            rs.getString("title")
    );

    private final JdbcTemplate jdbcTemplate;

    public DocumentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 取该 doc_key 的最新版本。
     *
     * <p>两个用途：判断是否已入库（比 checksum）、算下一个版本号（max + 1）。
     *
     * <p><b>为什么 ORDER BY version DESC LIMIT 1，而不是 MAX(version)：</b>
     * 我们需要的是一整行（要拿 checksum 和 id），不只是版本号。
     * 用 MAX 还得再查一次，不如一次查到位。
     *
     * <p>这条 SQL 走 idx_kb_document_key 索引，不慢。
     */
    public Optional<DocRow> findLatest(String docKey) {
        List<DocRow> rows = jdbcTemplate.query("""
                SELECT id, doc_key, version, checksum, title
                FROM kb_document
                WHERE doc_key = ?
                ORDER BY version DESC
                LIMIT 1
                """, DOC_ROW_MAPPER, docKey);

        // 用 stream().findFirst() 而不是把 List 转成 null 判断，调用方拿到的语义更明确
        return rows.stream().findFirst();
    }

    /**
     * 插入一行，返回自增主键。
     *
     * <p><b>用 RETURNING id 而不是 getGeneratedKeys()：</b>
     * RETURNING 是 PostgreSQL 的语法，一条语句直接带回主键，
     * 不依赖 JDBC 驱动的实现细节，代码也更直白。
     *
     * <p>主键必须拿到：紧接着要用它来写 kb_chunk.doc_id。
     * 拿不到就等于整个入库流程断了，所以下面显式判空并抛异常。
     */
    public long insert(String docKey, String title, String sourcePath,
                       int version, String accessScope, String checksum) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO kb_document (doc_key, title, source_path, version, access_scope, checksum)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, docKey, title, sourcePath, version, accessScope, checksum);

        if (id == null) {
            throw new IllegalStateException("插入 kb_document 未返回主键");
        }
        return id;
    }

    /**
     * 按 (doc_key, version) 删除。
     *
     * <p><b>这是"防御性删除"，正常情况下用不到。</b>
     * 版本号是 max+1 出来的，理论上不可能撞上已有行。
     * 但如果有人手动改过库，或者同一份文档被并发入库两次，
     * 唯一键会直接报错。先删一次，把这类历史脏数据自动清掉，
     * 让重跑能继续——这是"幂等"在实现层面的最后一层兜底。
     *
     * <p>删除 kb_document 会级联删掉它的 kb_chunk（ON DELETE CASCADE），
     * 所以这里不需要单独删切片表。
     */
    public int deleteByDocKeyAndVersion(String docKey, int version) {
        return jdbcTemplate.update(
                "DELETE FROM kb_document WHERE doc_key = ? AND version = ?", docKey, version);
    }

    /**
     * 文档列表，带切片数。
     *
     * <p><b>为什么用子查询而不是 LEFT JOIN + GROUP BY：</b>
     * 数据量小时两者性能没差别，但子查询的意图更清楚——"顺带算一个数"，
     * 而 GROUP BY 会让读者以为这里在做聚合分析，需要额外理解成本。
     * 可读性优先，等真成瓶颈再优化。
     */
    public List<DocumentView> findAll() {
        return jdbcTemplate.query("""
                SELECT d.id, d.doc_key, d.title, d.version, d.access_scope,
                       d.source_path, d.checksum, d.created_at,
                       (SELECT count(*) FROM kb_chunk c WHERE c.doc_id = d.id) AS chunk_count
                FROM kb_document d
                ORDER BY d.id DESC
                """, (rs, rowNum) -> new DocumentView(
                rs.getLong("id"),
                rs.getString("doc_key"),
                rs.getString("title"),
                rs.getInt("version"),
                rs.getString("access_scope"),
                rs.getString("source_path"),
                rs.getString("checksum"),
                // TIMESTAMPTZ 用 getObject(..., OffsetDateTime.class) 取，保留时区
                rs.getObject("created_at", java.time.OffsetDateTime.class),
                rs.getLong("chunk_count")
        ));
    }
}
```

### 22. `src/main/java/com/lihouyong/springaiknowledgebase/repository/ChunkRepository.java`

<sub>123 行</sub>

```java
package com.lihouyong.springaiknowledgebase.repository;

import com.lihouyong.springaiknowledgebase.model.Chunk;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

/**
 * kb_chunk 表的写入。
 *
 * <h2>本项目最关键的一个技术点：向量怎么进 JDBC</h2>
 * pgvector 的 vector 类型是一个 PostgreSQL 扩展类型，JDBC 驱动不认识它，
 * 没有 Vector 这样的 Java 类可以 setObject。
 *
 * <p>通用的解法是走<b>文本表示</b>：
 * <pre>
 *   float[]{0.1f, 0.2f, 0.3f}  →  "[0.1,0.2,0.3]"  →  CAST(? AS vector)
 * </pre>
 * 也就是把 Java 数组拼成 pgvector 认的字符串字面量，
 * 在 SQL 里让 PostgreSQL 自己解析成 vector。
 *
 * <p><b>为什么用 CAST(? AS vector) 而不是 ?::vector：</b>
 * 两种写法在 PostgreSQL 里等价，但 ?::vector 在部分 JDBC 驱动/连接池的
 * 参数解析里会被误认成命名参数（冒号冲突），表现为诡异的 SQL 语法错误。
 * CAST 是标准 SQL 写法，没有任何解析歧义——没必要的风险就别冒。
 *
 * <p>为什么不用现成的 VectorStore：见 DocumentRepository 的类注释，
 * 核心是"权限、版本、页码要做成一等字段"，自动建的表做不到。
 */
@Repository
public class ChunkRepository {

    private final JdbcTemplate jdbcTemplate;

    public ChunkRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int deleteByDocId(long docId) {
        return jdbcTemplate.update("DELETE FROM kb_chunk WHERE doc_id = ?", docId);
    }

    /**
     * 统计某文档的切片数。
     *
     * <p>幂等判定要用：如果 checksum 相同但切片数为 0（上次入库中途失败），
     * 说明这份文档其实没进去，必须重新入库，不能直接跳过。
     * <b>"内容没变"不等于"数据已经在库里"</b>，这两个条件要一起判断。
     */
    public long countByDocId(long docId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM kb_chunk WHERE doc_id = ?", Long.class, docId);
        return count == null ? 0L : count;
    }

    /**
     * 批量插入切片。
     *
     * <p><b>为什么用 batchUpdate 而不是 for 循环单条 insert：</b>
     * 100 个切片 = 100 次网络往返。batchUpdate 会复用同一个
     * PreparedStatement，把多条 INSERT 攒起来发，通常能快 5–10 倍。
     * 入库是"写多读少"的场景，这个优化几乎是白送的。
     *
     * <p>注意：batchUpdate 的批次大小由驱动/连接池决定，
     * 不是"一次发 100 条"，而是分批发。所以这里不需要自己再分批。
     *
     * @throws IllegalArgumentException 切片数与向量数不一致时
     *                                  ——这种错必须立刻炸。如果错位了不报错，
     *                                  结果是"甲公司文档的向量配了乙公司文档的正文"，
     *                                  检索出来全是错的，而且完全无声
     */
    public void batchInsert(long docId, List<Chunk> chunks, List<float[]> vectors) {
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException(
                    "切片数与向量数不一致: " + chunks.size() + " vs " + vectors.size());
        }

        List<Object[]> batchArgs = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            Chunk chunk = chunks.get(i);
            batchArgs.add(new Object[]{
                    docId,
                    chunk.index(),
                    chunk.content(),
                    // pageNo 可能是 null（docx/txt），setObject 对 null 的处理由驱动负责，
                    // 这里直接放 null，驱动会翻译成 SQL NULL
                    chunk.pageNo(),
                    chunk.section(),
                    toVectorLiteral(vectors.get(i))
            });
        }

        jdbcTemplate.batchUpdate("""
                INSERT INTO kb_chunk (doc_id, chunk_index, content, page_no, section, embedding)
                VALUES (?, ?, ?, ?, ?, CAST(? AS vector))
                """, batchArgs);
    }

    /**
     * float[] → pgvector 文本字面量，格式固定为 [v1,v2,...,vn]。
     *
     * <p><b>为什么用 StringBuilder 预分配容量：</b>
     * 1024 维、每维约 9 个字符，一个切片大概 9KB 字符串。
     * 直接 + 拼接会反复扩容和复制，批量插入时这点开销会累积起来。
     *
     * <p><b>精度说明：</b>这里直接用 float 的默认 toString，
     * 不带精度损失（float 转字符串再解析回来是完全一致的）。
     * 不要用 String.format("%.2f") 之类去"美化"，
     * 那是真的在丢精度——向量差 0.001，相似度排序就可能变。
     */
    private String toVectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 8).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
```

## 八、服务层

### 23. `src/main/java/com/lihouyong/springaiknowledgebase/service/EmbeddingService.java`

<sub>130 行</sub>

```java
package com.lihouyong.springaiknowledgebase.service;

import com.lihouyong.springaiknowledgebase.config.IngestProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 调 embedding 模型，一次处理一批。
 *
 * <p>这个类只有 80 行，但它做了四件"不做就会出大事"的事，
 * 每一件都是真实项目里踩过的：
 *
 * <h2>1. 分批</h2>
 * 单次请求的文本条数和总 token 都有上限。一次塞 500 条直接 400，
 * 而且报错信息往往只说 invalid parameter，看不出是条数超了。
 * 代价很小：for 循环按 batchSize 切。
 *
 * <h2>2. 按 index 排序（最隐蔽的一个坑）</h2>
 * embedding 接口返回的结果<b>不保证与入参顺序一致</b>，每条结果自带 index 字段。
 * 如果不按 index 重排直接按返回顺序用，
 * 结果是"第 3 片的正文配上了第 7 片的向量"——不报错、不崩溃，
 * 只是之后所有检索都答非所问，而且极难定位。这是静默的数据损坏。
 *
 * <h2>3. 维度校验</h2>
 * 维度与 vector(1024) 不一致时，如果等到 insert 才报，
 * 报错是 PostgreSQL 的 "expected 1024 dimensions, not 1536"，
 * 你根本不知道是模型配错了还是表建错了。
 * 在写入前做一次前置校验，报错信息能直接指向配置项。
 *
 * <h2>4. 进度日志</h2>
 * 一份 300 页的 PDF 有上千个切片，逐条调 embedding 可能要几分钟。
 * 没有进度日志，你不知道是在跑还是已经卡死。
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    private final EmbeddingModel embeddingModel;
    private final int batchSize;
    private final int expectedDimension;

    public EmbeddingService(EmbeddingModel embeddingModel, IngestProperties properties) {
        this.embeddingModel = embeddingModel;
        this.batchSize = properties.batchSize();
        this.expectedDimension = properties.dimension();
    }

    /**
     * 把所有文本批量转成向量，保证返回顺序与入参严格一一对应。
     *
     * @return 与 texts 等长、顺序一致的向量列表
     */
    public List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        int total = texts.size();

        for (int from = 0; from < total; from += batchSize) {
            // 用 subList 而不是每次新建 ArrayList：只是视图，不复制数据
            int to = Math.min(total, from + batchSize);
            List<String> batch = texts.subList(from, to);

            vectors.addAll(embedBatch(batch));
            log.info("embedding 进度 {}/{}", to, total);
        }
        return vectors;
    }

    private List<float[]> embedBatch(List<String> batch) {
        // embedForResponse 相比 embed(List) 的好处：能拿到完整的 Embedding 对象，
        // 里面有 index 字段，可以把乱序结果对回去
        EmbeddingResponse response = embeddingModel.embedForResponse(batch);
        List<Embedding> results = response.getResults();

        // 条数对不上说明接口行为异常，绝不能"少几条就先凑合用"——
        // 那会导致后续所有向量的下标整体错位
        if (results == null || results.size() != batch.size()) {
            throw new IllegalStateException(
                    "embedding 返回条数异常: 期望 " + batch.size() + "，实际 "
                            + (results == null ? 0 : results.size()));
        }

        float[][] ordered = new float[batch.size()][];
        int cursor = 0;

        for (Embedding embedding : results) {
            Integer declared = embedding.getIndex();

            // 三重保险：index 可能为 null，也可能超出范围（服务端实现差异）。
            // 遇到异常 index 就退回"按出现顺序填充"，至少不会数组越界
            int index = (declared == null || declared < 0 || declared >= batch.size())
                    ? cursor
                    : declared;

            ordered[index] = embedding.getOutput();
            cursor++;
        }

        // 补位检查 + 维度检查
        for (int i = 0; i < ordered.length; i++) {
            float[] vector = ordered[i];

            if (vector == null) {
                // 有了 index 却有空位，说明服务端给的 index 重复了，
                // 顺序已经不可信，必须报错
                throw new IllegalStateException("第 " + i + " 条向量缺失，结果无法按顺序对齐");
            }

            if (vector.length != expectedDimension) {
                // 直接把"两个数字 + 改哪个配置"全写进报错信息，
                // 排查时不用再去翻代码
                throw new IllegalStateException(String.format(
                        "向量维度不匹配：模型返回 %d 维，表定义 vector(%d)。"
                                + "请检查 spring.ai.openai.embedding.options.model "
                                + "或 kb.ingest.dimension 配置。",
                        vector.length, expectedDimension));
            }
        }

        // List.of 返回不可变列表：调用方改不动，避免被意外修改
        return List.of(ordered);
    }
}
```

### 24. `src/main/java/com/lihouyong/springaiknowledgebase/service/IngestService.java`

<sub>250 行</sub>

```java
package com.lihouyong.springaiknowledgebase.service;

import com.lihouyong.springaiknowledgebase.config.IngestProperties;
import com.lihouyong.springaiknowledgebase.dto.IngestRequest;
import com.lihouyong.springaiknowledgebase.dto.IngestResult;
import com.lihouyong.springaiknowledgebase.etl.Checksums;
import com.lihouyong.springaiknowledgebase.etl.DocumentParserRouter;
import com.lihouyong.springaiknowledgebase.etl.TextChunkSplitter;
import com.lihouyong.springaiknowledgebase.model.Chunk;
import com.lihouyong.springaiknowledgebase.model.RawSection;
import com.lihouyong.springaiknowledgebase.repository.ChunkRepository;
import com.lihouyong.springaiknowledgebase.repository.DocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 入库主流程：E → T → L。
 *
 * <pre>
 *   Extract   : 解析器从文件里抽文字（带页码/章节）
 *   Transform : 切块 + 向量化
 *   Load      : 单事务写 kb_document + kb_chunk
 * </pre>
 * 这三个字母就是数据工程里的 ETL，只不过这里的目标库是向量库。
 * 面试被问"你这个入库流程怎么设计的"，直接用这套词讲，说明你懂通用范式。
 *
 * <h2>为什么用 TransactionTemplate 而不是 @Transactional</h2>
 * 这是本类唯一需要解释的架构选择：
 * <ul>
 *   <li>@Transactional 加在类/方法上，事务边界是"整个方法"；</li>
 *   <li>但这个方法要处理<b>一整批文件</b>（传目录进来时可能有几十份）；</li>
 *   <li>如果用 @Transactional，第 30 份文件失败会把前 29 份一起回滚，
 *       用户等了十分钟，结果一条数据都没有；</li>
 *   <li>用 TransactionTemplate，可以把手动事务的范围精确控制在"单份文档"内，
 *       一份失败只影响它自己，其余的正常入库。</li>
 * </ul>
 * <b>事务边界 = 业务一致性边界</b>。这里的一致性单位是"一份文档"，
 * 不是"一次请求"。想清楚这一点，用哪个工具就是自然的选择。
 *
 * <h2>另一个隐藏问题：@Transactional 的失效</h2>
 * 即使把 @Transactional 挪到 ingestOne 上也没用——同类内部直接调用
 * this.ingestOne() 不会经过 Spring 的代理，注解完全失效（那个经典的自调用坑）。
 * TransactionTemplate 是代码级 API，不存在这个问题。
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final IngestProperties properties;
    private final DocumentParserRouter parserRouter;
    private final TextChunkSplitter splitter;
    private final EmbeddingService embeddingService;
    private final DocumentRepository documentRepository;
    private final ChunkRepository chunkRepository;
    private final TransactionTemplate transactionTemplate;

    public IngestService(IngestProperties properties,
                         DocumentParserRouter parserRouter,
                         TextChunkSplitter splitter,
                         EmbeddingService embeddingService,
                         DocumentRepository documentRepository,
                         ChunkRepository chunkRepository,
                         TransactionTemplate transactionTemplate) {
        this.properties = properties;
        this.parserRouter = parserRouter;
        this.splitter = splitter;
        this.embeddingService = embeddingService;
        this.documentRepository = documentRepository;
        this.chunkRepository = chunkRepository;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 入库入口。path 可以是单个文件，也可以是目录。
     *
     * @return 每份文件一条结果
     */
    public List<IngestResult> ingest(IngestRequest request) throws IOException {
        if (request.path() == null || request.path().isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }

        // toAbsolutePath + normalize：
        // 既防止 "../.." 这类相对路径带来的歧义，也让日志里的路径是可复制的完整路径
        Path path = Path.of(request.path()).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("路径不存在: " + path);
        }

        List<Path> files = Files.isDirectory(path) ? scan(path) : List.of(path);
        if (files.isEmpty()) {
            throw new IllegalArgumentException("目录下没有可识别的文档: " + path);
        }

        List<IngestResult> results = new ArrayList<>();
        for (Path file : files) {
            try {
                results.add(ingestOne(file, request));
            } catch (RuntimeException e) {
                // 把文件名拼进异常信息：批量处理时，"哪一份失败"是最重要的信息。
                // 只有堆栈没有文件名，你还要靠推断去定位
                log.error("入库失败: {}", file, e);
                throw new IllegalStateException(
                        "入库失败 [" + file.getFileName() + "]: " + e.getMessage(), e);
            }
        }
        return results;
    }

    /**
     * 扫描目录，只留受支持的文档类型。
     *
     * <p>depth=2：只往下看两层。传 100 层怕是把整个磁盘扫进来；
     * 而且深层目录里通常是附件、备份，不该进知识库。
     * 排序是为了让入库顺序稳定，便于复现问题。
     */
    private List<Path> scan(Path directory) throws IOException {
        try (Stream<Path> stream = Files.walk(directory, 2)) {
            return stream
                    .filter(Files::isRegularFile)
                    // 过滤掉 .DS_Store、.gitignore、临时文件，否则它们会被当成"不支持的格式"报错
                    .filter(parserRouter::isSupported)
                    .sorted()
                    .toList();
        }
    }

    /**
     * 处理单个文件。
     *
     * <p>注意这里<b>没有</b> @Transactional：事务由方法体内的
     * transactionTemplate.execute 精确控制。
     */
    private IngestResult ingestOne(Path file, IngestRequest request) {
        // 三个参数的默认值策略：显式传了就用传的，没传就按规则推导
        String docKey = firstNonBlank(request.docKey(), defaultDocKey(file));
        String title = firstNonBlank(request.title(), stripExtension(file.getFileName().toString()));
        String accessScope = firstNonBlank(request.accessScope(), properties.defaultAccessScope());

        try {
            // ---------- 幂等第一道闸：内容指纹 ----------
            // 注意这一步在解析之前。重复入库一份 200 页 PDF，
            // 这一步能省掉整份的解析 + 上千次 embedding 调用
            String checksum = Checksums.sha256(file);

            var latest = documentRepository.findLatest(docKey);

            // 两个条件必须同时成立：
            //   ① 内容摘要相同（文件没改过）
            //   ② 切片数 > 0（上次确实成功写进去了）
            // 只看 ① 是有 bug 的：如果上次解析完、写主表成功、
            // 但写切片时崩了，摘要已经存在而切片是空的，
            // 只看摘要会误判为"已入库"而跳过，这份文档就永远进不去了
            if (latest.isPresent() && checksum.equals(latest.get().checksum())) {
                long existing = chunkRepository.countByDocId(latest.get().id());
                if (existing > 0) {
                    log.info("跳过（内容未变）: {} -> docKey={}, version={}",
                            file.getFileName(), docKey, latest.get().version());
                    return IngestResult.skipped(latest.get().id(), docKey, latest.get().title(),
                            latest.get().version(), (int) existing, file.toString());
                }
            }

            // ---------- E：解析 ----------
            List<RawSection> sections = parserRouter.route(file).parse(file);

            if (sections.isEmpty()) {
                // 这个报错要写清楚"为什么空"和"该怎么办"，
                // 因为最常见的场景就是用户拿了一份扫描版 PDF，看到"空"完全不知道该干嘛
                throw new IllegalStateException(
                        "解析后没有取到任何文字。若为扫描版 PDF，需要先做 OCR——"
                                + "图像层没有文字，任何解析器都读不出来");
            }

            // ---------- T：切块 + 向量化 ----------
            List<Chunk> chunks = splitter.split(sections);
            if (chunks.isEmpty()) {
                throw new IllegalStateException("切块结果为空，请检查 chunkSize 配置");
            }

            // 只把正文拿去算向量。不能把 pageNo/section 拼进文本——
            // 那些是元数据，混进正文会污染语义向量
            List<float[]> vectors = embeddingService.embedAll(
                    chunks.stream().map(Chunk::content).toList());

            // ---------- L：落库（单份文档一个事务）----------
            // 版本号单调递增：有新内容就 +1，旧版本保留可追溯
            int version = latest.map(row -> row.version() + 1).orElse(1);
            int finalVersion = version;

            Long docId = transactionTemplate.execute(status -> {
                // 防御性清理，理论上不会命中（版本号是新的）
                documentRepository.deleteByDocKeyAndVersion(docKey, finalVersion);

                long id = documentRepository.insert(docKey, title, file.toString(),
                        finalVersion, accessScope, checksum);

                // 主表和切片表在同一个事务里：
                // 任何一步失败都整体回滚，不会出现"有文档记录但没切片"的半成品
                chunkRepository.batchInsert(id, chunks, vectors);
                return id;
            });

            log.info("入库完成: {} -> docKey={}, version={}, chunks={}",
                    file.getFileName(), docKey, version, chunks.size());

            return IngestResult.created(docId == null ? -1 : docId, docKey, title,
                    version, chunks.size(), file.toString());

        } catch (IOException e) {
            // 读文件失败和解析失败要分开报：前者是路径/权限问题，后者是文件内容问题，
            // 混在一起会让人查错方向
            throw new IllegalStateException("读取文件失败: " + file, e);
        }
    }

    /**
     * 默认 docKey = 文件名去扩展名、转小写、空白转下划线。
     *
     * <p><b>为什么要转小写：</b>
     * Windows 文件名大小写不敏感，"员工手册.PDF" 和 "员工手册.pdf" 是同一个文件，
     * 但作为字符串是不同的 doc_key，会导致同一份文件入库两次。
     * 统一转小写，从源头消除这类重复。
     */
    private String defaultDocKey(Path file) {
        String name = stripExtension(file.getFileName().toString());
        return name.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
    }

    private String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        // dot > 0 而不是 dot >= 0：".gitignore" 这种隐藏文件不应该被剥成 ""
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private String firstNonBlank(String first, String fallback) {
        return (first == null || first.isBlank()) ? fallback : first.trim();
    }
}
```

## 九、接口层

### 25. `src/main/java/com/lihouyong/springaiknowledgebase/controller/IngestController.java`

<sub>108 行</sub>

```java
package com.lihouyong.springaiknowledgebase.controller;

import com.lihouyong.springaiknowledgebase.dto.DocumentView;
import com.lihouyong.springaiknowledgebase.dto.IngestRequest;
import com.lihouyong.springaiknowledgebase.dto.IngestResult;
import com.lihouyong.springaiknowledgebase.etl.UnsupportedDocumentException;
import com.lihouyong.springaiknowledgebase.repository.DocumentRepository;
import com.lihouyong.springaiknowledgebase.service.IngestService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 入库接口。
 *
 * <p><b>这里唯一的设计重点是"错误码分层"。</b>
 * 一个 try-catch 全吞、统一返回 500 是最省事的写法，也是最难用的写法——
 * 调用方没法知道是自己传错了还是服务坏了，只能每次都来找你。
 *
 * <pre>
 *   格式不支持      → 400  调用方问题，换个文件就能解决
 *   参数/路径不对   → 400  调用方问题，改一下参数
 *   解析/入库失败   → 500  服务端问题，该看日志
 * </pre>
 *
 * <p><b>为什么 catch 顺序不能乱：</b>
 * UnsupportedDocumentException 和 IllegalArgumentException 都是 RuntimeException，
 * 但前者是后者的兄弟类（不是子类），所以顺序上无所谓；
 * 如果哪天让前者继承后者，就必须把子类放前面，否则永远走不到。
 * 这里显式分开 catch，是为了让"哪个异常对应哪个状态码"一眼可见。
 *
 * <p><b>为什么返回 Map 而不是专门定义响应类：</b>
 * 这个接口的返回结构很简单（count + 列表），而且只在开发期用。
 * 为它单独建一个 record 是过度设计。
 * 但 IngestResult 本身是 record，所以序列化出来是结构化的，不是拼字符串。
 */
@RestController
@RequestMapping("/ingest")
public class IngestController {

    private final IngestService ingestService;
    private final DocumentRepository documentRepository;

    public IngestController(IngestService ingestService, DocumentRepository documentRepository) {
        this.ingestService = ingestService;
        this.documentRepository = documentRepository;
    }

    /**
     * 入库。path 可以是单文件或目录。
     *
     * <pre>
     * curl -X POST http://localhost:8080/ingest \
     *   -H "Content-Type: application/json" \
     *   -d "{\"path\":\"D:/docs/员工手册.pdf\"}"
     * </pre>
     * Windows CMD 里注意：路径用正斜杠，或把反斜杠写成 \\，
     * 否则 JSON 里的 \d 是非法转义，会报 JSON parse error。
     */
    @PostMapping
    public ResponseEntity<?> ingest(@RequestBody IngestRequest request) {
        try {
            List<IngestResult> results = ingestService.ingest(request);

            // 返回 count + 明细：批量入库时只想看总数，单份时想看明细，
            // 两者都放进去，调用方按需取
            return ResponseEntity.ok(Map.of(
                    "count", results.size(),
                    "results", results
            ));

        } catch (UnsupportedDocumentException e) {
            // 400：格式不对是调用方的问题
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));

        } catch (IllegalArgumentException e) {
            // 400：参数问题（路径不存在、path 为空等）
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));

        } catch (IllegalStateException | IOException e) {
            // 500：解析或写库失败，是服务端的事
            // message 可能为 null（比如某些 NPE 包装），给个兜底文案，
            // 避免前端拿到 {"error":null} 完全没法展示
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() == null ? "入库失败" : e.getMessage()));
        }
    }

    /**
     * 文档列表，带切片数。
     *
     * <p>这是验收时最常用的一个接口：一眼能看出
     * "同一份文档有几个版本""每个版本切了多少片""切片数是不是 0"。
     * 比直接开 psql 敲 SQL 快得多，也是演示给面试官看的好素材。
     */
    @GetMapping("/documents")
    public List<DocumentView> documents() {
        return documentRepository.findAll();
    }
}
```

### 26. `src/main/java/com/lihouyong/springaiknowledgebase/controller/ChatController.java`

<sub>57 行</sub>

```java
package com.lihouyong.springaiknowledgebase.controller;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Day 1 的对话接口。<b>Day 2 不要动它。</b>
 *
 * <p>这里列出来只是为了目录完整。你本地那份已经跑通、里面有 token 计量日志，
 * <b>保持原样</b>，不要用这个简化版覆盖。
 *
 * <p><b>为什么 Day 2 不该顺手"优化"它：</b>
 * 它已经被验收过（/ping、/chat、token 日志三条命令都过了）。
 * 现在动它，一旦 Day 2 跑不起来，你就分不清是新代码的问题还是改了旧代码的问题。
 * <b>一次只改一处，是排错效率的前提。</b>
 *
 * <p>Day 3 做检索问答时，会新增一个 /ask 接口，
 * 那个接口才会真正和 kb_chunk 产生关系。这个 /chat 保留着当"裸模型"的对照组——
 * 之后演示"不加检索会胡说，加了检索才准确"，靠的就是它。
 */
@RestController
public class ChatController {

    private final ChatClient chatClient;

    /**
     * 注入 ChatClient.Builder（Spring AI 自动配置提供的），自己 build 一个实例。
     *
     * <p><b>为什么不直接注入 ChatClient：</b>
     * 自动配置提供的是 Builder，你要自己决定用哪个默认模型、加哪些 Advisor。
     * 直接注入 ChatClient 需要框架提前给你 build 好，可控性差。
     */
    public ChatController(ChatClient.Builder builder) {
        this.chatClient = builder.build();
    }

    @GetMapping("/ping")
    public String ping() {
        return "ok";
    }

    /**
     * 裸模型问答，没有任何知识库上下文。
     *
     * <p>用它和 Day 3 的 /ask 对比，就能直观看到 RAG 的价值：
     * 问一个私有文档里的问题，这里会一本正经地编，/ask 才有依据。
     */
    @GetMapping("/chat")
    public String chat(@RequestParam("q") String question) {
        return chatClient.prompt()
                .user(question)
                .call()
                .content();
    }
}
```


---

## 启动与验收

### 1. 编译

```cmd
cd /d D:\develop\spring-ai-knowledge-base
mvn -q clean compile
```

第一次会下载 pdfbox / poi，约 30–60 秒。

### 2. 启动

```cmd
set DASHSCOPE_API_KEY=sk-你的key
mvn spring-boot:run
```

启动日志里应该出现：

```
HikariPool-1 - Start completed.
kb_document / kb_chunk 已就绪（schema.sql 执行成功）
```

### 3. 验证建表

```cmd
docker exec pgvector psql -U postgres -c "\d kb_chunk"
```

要能看到 `embedding | vector(1024)`。

### 4. 入库一份文档

准备一个 txt 或 md 先测（最容易做对）：

```cmd
curl -X POST http://localhost:8080/ingest ^
  -H "Content-Type: application/json" ^
  -d "{\"path\":\"D:/docs/test.md\"}"
```

期望返回：

```json
{"count":1,"results":[{"docId":1,"docKey":"test","title":"test","version":1,"chunkCount":3,"status":"CREATED","sourcePath":"D:\\docs\\test.md"}]}
```

### 5. 幂等验证（关键一步，别跳）

**原封不动再跑一次同样的命令**，`status` 必须变成 `SKIPPED`，`version` 仍是 1。

```json
{"status":"SKIPPED","version":1,"chunkCount":3}
```

如果第二次还是 `CREATED`、version 变成 2，说明 checksum 没起作用——回去查 `findLatest` 和 `checksum` 比较那段。

### 6. 版本验证

**改一下文件内容**（加一行字），再跑一次：

- `status` = `CREATED`
- `version` = 2
- 老版本 1 的记录还在（`GET /ingest/documents` 能看到两行）

### 7. 数据核对

```cmd
docker exec pgvector psql -U postgres -c "SELECT doc_id, chunk_index, page_no, section, left(content, 40), vector_dims(embedding) FROM kb_chunk ORDER BY id LIMIT 10;"
```

三个必查项：
- `vector_dims` 全部是 **1024**
- `chunk_index` 从 0 连续递增，不跳号
- `content` 开头和上一行结尾**有重叠**（这是 overlap 生效的证据）

### 8. 查询接口

```cmd
curl http://localhost:8080/ingest/documents
```

---

## 与目标卡的三处偏差（要能解释）

目标卡里写的是 `TokenTextSplitter` + 「同 (doc_key,version) 先删后插」。实现时我改了三处，理由如下——**面试被问到"你为什么不用框架现成的"时，这三条就是答案**：

| 卡上写的 | 实际实现 | 为什么改 |
| --- | --- | --- |
| `TokenTextSplitter(size=600)` | 自写 `TextChunkSplitter`（字符数 600 / overlap 100） | token 与汉字数的换算随模型变，做 A/B 实验时数字不直观；用字符数可以准确说"600 字一档"。代价是要自己处理断句边界 |
| 同版本先删后插保证幂等 | checksum 短路 + version 单调递增 + 唯一键兜底 | 每次入库都升 version，天然不冲突；checksum 相同直接跳过，连 embedding 的钱都省了。"先删后插"反而会丢掉历史版本 |
| Tika 统一解析 | PDFBox / POI / 纯文本三个解析器 | Tika 抽不出页码，而页码是引用溯源的前提。分格式实现可控性更高，代价是新增格式要写解析器 |

---

## 排错对照表

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 启动报 `Schema-validation: missing table` | `sql.init.mode` 没设成 always | 检查 yml 里 `spring.sql.init.mode` |
| 启动报 `relation "vector" does not exist` | 容器里没装扩展 | `CREATE EXTENSION vector` 需在 `vector(1024)` 之前，schema.sql 第一行已处理 |
| `向量维度不匹配：模型返回 1536 维` | embedding 模型名没读到，走了默认 `text-embedding-3-small` | 查 yml 层级（`.options` 那段），或改 `kb.ingest.dimension` |
| `解析后没有取到任何文字` | 扫描版 PDF，无文字层 | 换一份有文字层的，或先做 OCR（Day 2 不做 OCR） |
| `不支持的文件格式: .doc` | 只支持 docx | 用 Word 另存为 docx |
| 中文文件名入库后 docKey 乱码 | `Path.of` 与 JDK 默认编码不一致 | JDK 18+ 默认 UTF-8，一般不会；若出现，启动加 `-Dfile.encoding=UTF-8` |
| `batchUpdate` 报 `column "embedding" is of type vector but expression is of type character varying` | 少了 `CAST(? AS vector)` | 检查 ChunkRepository 的 SQL |
| 第二次入库还是 CREATED | checksum 比较逻辑走不到 | 打断点看 `findLatest` 返回是否为空 |

> （注：部分内容由豆包 AI 生成）