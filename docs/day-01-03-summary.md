# Day 1–3 总结 · 从跑通模型到 RAG 闭环

> 项目：`spring-ai-knowledge-base`（Spring AI 企业知识库问答）
> 这份文档是 Day 1–3 的**总纲**，用来反复看。每天新增内容往里挂，面试前只看这一份。
> 配套：`docs/concepts/day-01.md`、`day-02.md`、`day-03.md`、`day-03-supplement.md`、`docs/day1.md`（踩坑记录）

---

## 〇、一句话

**你这三天只在做一件事：把「文档」变成「能引用的答案」。**

中间是一条五工位流水线，所有代码都落在这五个位置上。

---

## 一、全局地图

```
                         ┌──────────── 入库（Day 2）────────────┐
  文件                   │                                      │
   ├─ .pdf  ──┐          │   ①解析        ②切块       ③向量化    │
   ├─ .docx ──┼─→ 解析器 ─┼─→ 文字+页码 → 片段 → 1024维数字 ─┐   │
   ├─ .md   ──┤  Router  │                                  │   │
   └─ .txt  ──┘          │                                  ▼   │
                         └──────────────────────  kb_document  │
                                                  kb_chunk    │
                                                       ▲       │
                         ┌──────────── 问答（Day 3）──┼───────┘
   问题 ──→ ③向量化 ──→ ④检索（一条SQL，三道闸）─────┘
                              │
                              ▼
                        ⑤生成（约束 + 引用）──→ 答案 + sources[n]
```

**Day 1 只做了最右端的⑤（裸模型回答），Day 2 补了最左端①②③，Day 3 才把两端接起来。** 前两天觉得零散是正常的——图那时候还没闭合。

---

## 二、五个工位

理解的重点不是“每步做什么”，而是**“不做会出什么事”**。每一个设计决策，都是被一个具体问题逼出来的。

| 工位 | 不做会怎样 | 项目里的实现 | 关键点 |
|---|---|---|---|
| **① 解析** | 三种格式各写一套后续逻辑，改一次要改三处 | `DocumentParser` 接口 + `PdfDocumentParser` / `DocxDocumentParser` / `PlainTextDocumentParser`，出口统一为 `RawSection{text, pageNo, sectionTitle}` | 格式差异全部收敛在这一层，往下全统一 |
| **② 切块** | 整篇一个向量，只能表达“这篇讲人事”，表达不了“第 3 条是年假天数” | `TextChunkSplitter`：段落 → 句子 → 硬切，600 字 / 100 重叠 | 粒度 = 检索分辨率 |
| **③ 向量化** | 语义没法算距离，只能退化成关键词匹配 | `text-embedding-v3`，1024 维 | 只对 `content` 向量化，不拼元数据 |
| **④ 检索** | 取回无关片段模型被带偏；取回越权内容 = 数据泄露 | 一条 SQL，三道闸：版本过滤、权限过滤、相似度阈值 | 三道闸全在 WHERE 里，不在 Java 里 |
| **⑤ 生成** | 模型自由发挥，编出看似合理的答案 | prompt 三条硬约束 + 强制标 `[n]` + 无命中直接拒答 | 拒答路径不调模型 = 0 token |

### 四个格式各自贡献什么

| 格式 | 解析粒度 | 拿得到的位置信息 |
|---|---|---|
| `.md` `.markdown` | 每个 `#` 标题到下一个标题 | `sectionTitle` |
| `.txt` | 整篇一节 | 无 |
| `.pdf` | 每页一节 | `pageNo`（真实页码） |
| `.docx` | 每段一节；表格每行一节，单元格用 ` \| ` 连 | 无 |
| ~~`.doc` `.xlsx` `.pptx` `.html`~~ | 不支持 | — |

### 切块的三级顺序

```
段落 → 句子 → 硬切
只有「一句本身就超过 600 字」时才走到硬切
```

`overlap` 用 `carry` 变量实现：上一片的尾部 100 字作为下一片的开头。**本质是用存储冗余换召回率。**

两个必须记住的细节：

- `chunk_index` 必须**跨 section 连续递增**——唯一键是 `(doc_id, chunk_index)`，每个 section 从 0 重编会撞键
- 硬切不做 overlap——语义已经碎了，再重叠只会更乱

### 检索那条 SQL 的三道闸

```sql
WHERE d.version = (SELECT max(d2.version) FROM kb_document d2
                   WHERE d2.doc_key = d.doc_key)     -- 闸1：只查最新版
  AND d.access_scope = ?                             -- 闸2：权限前置
  AND 1 - (c.embedding <=> CAST(? AS vector)) >= ?   -- 闸3：相似度下限
ORDER BY c.embedding <=> CAST(? AS vector)
LIMIT ?
```

参数顺序固定：`literal, accessScope, literal, minScore, literal, topK`（6 个占位符）。

---

## 三、三条不变量（比五个工位更重要）

五个工位是“步骤”，这三条是**任何时候都要守住的底线**。

### ① 可追溯

- 入库：`checksum`（SHA-256）判断内容变没变，`version` 记录第几版，旧版不删
- 检索：只取 `max(version)`
- 生成：答案标 `[n]`，能追到「哪份文档、第几页、哪一章」

### ② 不越权

- `access_scope` 写在 SQL 的 `WHERE` 里
- 理由：查回来再筛，敏感内容已经进了应用内存、甚至已经进了 prompt（token 花掉了，内容也发给了模型服务商）

### ③ 可复现

- 所有行为由配置驱动（chunk-size / top-k / min-score）
- 同样输入跑两次结果一致（幂等）

> **有了这三条，遇到新需求就有判断标准了。** 例：有人提议“让接口传 min-score 方便调试”——立刻能判断不行，阈值属于安全策略，不该由请求方决定。

---

## 四、三天各自的坐标与结论

### Day 1 · 打通模型链路（⑤ 生成）

**目标**：`/ping` 通、`/chat` 能回答、token 有日志。

| 项 | 结论 |
|---|---|
| 版本基线（锁定不可动） | Spring Boot **4.1.4**、Spring AI BOM **2.0.4**、`java.version` **25** |
| 依赖 | `spring-boot-starter-webmvc`（非 starter-web）、`spring-ai-starter-model-openai` |
| 模型 | `qwen-plus`，temperature 0.3，base-url 走 dashscope compatible-mode |
| API Key | 必须 `sk-` 前缀（`sk-sp-`、`sk-ws-` 都是 401） |
| 核心坑 | CMD 里传中文触发 `Invalid character found in request target`——Tomcat 按 RFC 7230 只允许请求行出现 ASCII，用 PowerShell 或浏览器地址栏 |

**这一天的价值**：证明了“模型能调通”，但 `/chat` 是**裸模型**——问年假它答“法定 5/10/15 天，依据国务院令第 514 号”，完全不知道你公司的制度。这个“不知道”正是 Day 2、3 要解决的东西。

### Day 2 · 文档解析与入库（①②③）

**目标**：`/ingest` 能把文档拆成带向量的切片写进库。

**表结构**

```sql
kb_document(id, doc_key, title, source_path, version, access_scope, checksum, created_at)
  UNIQUE(doc_key, version)

kb_chunk(id, doc_id → ON DELETE CASCADE, chunk_index, content,
         page_no, section, embedding vector(1024), created_at)
  UNIQUE(doc_id, chunk_index)
```

**刻意不建向量索引**：数据量小（几十片）全表扫描更快；HNSW 会拖慢批量插入、还有召回损失。等上万片再考虑。这句话本身就是面试加分点。

**幂等机制**（与“同版本先删后插”不同）：

```
checksum 相同 && 切片数 > 0  →  跳过
否则 →  version = max + 1，插新版本，旧版保留
兜底 →  UNIQUE(doc_key, version) 防并发重复
```

> 只看 checksum 是有 bug 的：如果上次写完主表、写切片时崩了，摘要存在但切片是空的，会误判“已入库”而永远进不去。所以必须**同时判断切片数 > 0**。

**五个坑（都在 `docs/day1.md` 里）**

| 现象 | 真因 |
|---|---|
| `TransactionTemplate` 标红 | **括号打错**（`{` 写成 `)`），不是缺依赖 |
| pdfbox/poi 程序包不存在（22 个错误） | pom 缺 `pdfbox 3.0.3` + `poi-ooxml 5.3.0` |
| `Failed to configure a DataSource` | yml 缩进塌陷，`url` 没缩到 `datasource` 下 |
| `Connection to localhost:5432 refused` | 容器在跑但 `PORTS` 只有 `5432/tcp`，漏了 `-p 5432:5432` |
| `mvn` 找不到 | IDEA 的 Maven 不进系统 PATH，用 `.\mvnw.cmd` |

**数据层面的两个真问题**

1. `test.md` 第一行是三个反引号（复制代码块带进去的），切出 3 字垃圾片 → 加 `MIN_CHUNK_LENGTH = 30` 过滤
2. `chunk-size: 600` 实际没参与——每个 section 都短于 600，一节一片。实测 7 片、57–110 字

**版本机制已验证**：改内容自动升 version，旧版保留，库里两版并存。

### Day 3 · 检索问答（④ 检索 + ⑤ 生成）

**四个文件**：`AskController` / `RetrievalService` / `AskService` / `AskResponse`

**接口**：`GET /ask?q=&topK=` → `{answer, sources[{title, pageNo, section, score, snippet}]}`

**实测证据链（这是你最值钱的东西）**

| 实验 | 结果 | 证明了什么 |
|---|---|---|
| 问年假 | 5/10/15 天，标 `[1]`，`section=三、年假` | 检索命中 + 引用可追 |
| 问“能不能带宠物” | “根据现有资料无法回答。”，5 条分数全 ≤ 0.54 | 约束生效 |
| topK=1 vs topK=5（年假） | 答案完全一致（0.7826） | topK 真实生效 |
| 多跳 topK=1 | 加班答对，审批答“未在资料中提及” | 模型逐项判断（加分行为） |
| 多跳 topK=5 | 审批 `[2]`（0.7967）+ 加班 `[1]`（0.8143）都答对 | topK 不足会漏召回 |
| 文档加“公司年假多两天”后 `/ask` | 答 7/12/17 天（0.7782） | **RAG 的决定性证明** |
| 同一问题走 `/chat` | 仍答法定 5/10/15 天，引国务院令第 514 号 | 裸模型不知道公司制度 |

**阈值 0.6 是怎么来的（不是试出来的）**

实测分数分布：

| 问题类型 | top1 | top5 区间 |
|---|---|---|
| 有答案（年假） | 0.7826 | 0.5562 – 0.7826 |
| 有答案（多跳） | 0.8143 | 0.6940 – 0.8143 |
| 库里没有（宠物） | 0.5401 | 0.4924 – 0.5401 |

**断层：0.54 → 0.69，宽 0.15。** 阈值落在这段里都安全：

- 下界 0.54：必须高于它，才能挡住全部噪声
- 上界 0.69：必须低于它，才不会误杀多跳问题的相关知识

取 0.6。**上限 0.69 是这个项目阈值的天花板**，调到 0.7 就开始丢多跳的召回。

---

## 五、参数速查

| 参数 | 值 | 一句话 | 改错的症状 |
|---|---|---|---|
| `kb.ingest.chunk-size` | 600 | 单切片目标字符数 | 设 2000 等于没切 |
| `kb.ingest.overlap` | 100 | 相邻切片重叠字符 | 设 0 跨段问题答不全 |
| `kb.ingest.batch-size` | 10 | 一次 embedding 送几条 | 设 100 易限流/超时 |
| `kb.ingest.dimension` | 1024 | 向量维度，与建表绑定 | 换模型不改这里 → 维度不匹配 |
| `kb.ingest.default-access-scope` | internal | 未指定时的默认权限 | 设 public 等于全员可见 |
| `kb.ask.top-k` | 5 | 取回上限 | 设 1 多跳只答一半 |
| `kb.ask.min-score` | 0.6 | 相似度下限 | 设 0.9 所有问题都拒答 |
| `chat.options.temperature` | 0.3 | 采样随机性 | 设 1.0 每次答案不同 |
| `MIN_CHUNK_LENGTH`（常量） | 30 | 短于此长度的切片丢弃 | 不是配置项，改要动代码 |

**阈值三处联动**（漏一处就白改）：

```
① yml: kb.ask.min-score: 0.6
② RetrievalService: 方法签名加 double minScore + SQL 加条件 + 参数第 4 位
③ AskService: @Value 注入 + 传参
```

---

## 六、自检 12 问

不看代码，能答出这 12 条，说明真懂了。

**链路**

1. 从一份 PDF 到一次带引用的回答，中间经过哪五步？
2. 为什么必须切块？三个理由分别是什么？
3. `overlap` 解决的是什么边界问题？

**设计**

4. 为什么格式差异要收敛在“解析”这一层？
5. 为什么 `chunk_index` 必须跨 section 连续？
6. 为什么向量化时不能把 pageNo/section 拼进正文？

**检索**

7. 三道闸各是什么？为什么都必须在 SQL 的 WHERE 里？
8. `<=>` 是距离还是相似度？写反会怎样？
9. topK 设 5 却只返回 3 条，是 bug 吗？

**生成与工程**

10. 命中 0 条时为什么不能把问题丢给模型？
11. 幂等为什么不能只看 checksum？
12. 怎么证明你改的一个参数真的生效了？

---

## 七、面试话术索引

| 被问到 | 去哪找答案 |
|---|---|
| 完整讲一遍 RAG 链路 | `day-03.md` Q1 |
| 余弦相似度 vs 内积 | `day-03.md` Q2 |
| `<=>` 与排序方向 | `day-03.md` Q3 |
| topK 怎么定 | `day-03.md` Q4 |
| 权限为什么在检索阶段过滤 | `day-03.md` Q5 |
| 模型自己编怎么治 | `day-03.md` Q6 |
| 为什么限定最新版本 | `day-03.md` Q7 |
| 效果怎么评估 | `day-03.md` Q8 |
| 为什么同一个 embedding 模型 | `day-03.md` Q9 |
| token 成本怎么算怎么降 | `day-03.md` Q10 |
| **阈值 0.6 怎么定的** | `day-03-supplement.md` Q11 |
| 阈值为什么写在 SQL 里 | `day-03-supplement.md` Q12 |
| 加阈值后哪类问题变差 | `day-03-supplement.md` Q13 |
| topK≠返回条数 | `day-03-supplement.md` Q14 |
| 短 query 怎么办 | `day-03-supplement.md` Q15 |
| 什么时候必须混合检索 | `day-03-supplement.md` Q16 |
| 切片大小与阈值的耦合 | `day-03-supplement.md` Q17 |
| **怎么证明改动真生效** | `day-03-supplement.md` Q18 |
| 为什么不用框架的 TokenTextSplitter | 见本文附录 |
| 为什么不用 VectorStore 抽象 | 见本文附录 |

---

## 八、已知缺口（待补）

| 项 | 状态 |
|---|---|
| `min-score=0.6` 三组预期验证 | 0.9 极端值已验证接线；0.6 的三组（年假 3 / 宠物 0 / 多跳 5）未跑 |
| `test.md` 恢复干净 | 「加两天」是追加的，同片内 5 天与 7 天并存，应改原文 |
| Day 3 提交 + `tag day3` | 未做 |
| `README.md` 引用 `docs/plan.md` | 死链，未处理 |
| `tag day1` | 不确定是否已打 |
| 多格式入库验证 | 代码支持 pdf/docx，但只用 md 验过；缺 pdf 页码、docx 表格的实测 |
| 评测集 | 还没建，Day 3 的效果判断全是单点手动测 |

---

## 附录 · 一个反复被问的取舍

**为什么不用 Spring AI 自带的 `TokenTextSplitter`？**

Spring AI 有完整 ETL 链路（`DocumentReader` → `DocumentTransformer` → `VectorStore`），`TokenTextSplitter` 按 token 切。没用的三个理由：

1. **单位不可控**——中文 char/token 比例随模型变，参数含义不固定，没法向人解释“600 到底多长”
2. **元数据易丢**——页码/章节要跟着每个切片走，框架用 Map 存 metadata，多个 Transformer 后完整性要额外保证
3. **解决不了核心问题**——版本化、幂等、权限这套必须自己写，那分块自己写更连贯

**顺带**：`VectorStore` 抽象也没用——检索是手写 `JdbcTemplate.query`，要带版本子查询和权限条件，抽象层反而挡路。

**结论一句话**：用了框架最稳的两块（模型调用、embedding），绕开了控制力要求最高的两块（切分、存储）。

---

## 附录 · 三条“不做会死”的对照

| 如果这么写 | 会出什么事 |
|---|---|
| `ORDER BY embedding <=> ? DESC` | 取到最不相关的 K 条，不报错，答案莫名离谱 |
| 阈值条件写成 `<=` 而不是 `>=` | 滤掉所有相关片段，留下噪声 |
| `?::vector` 而不是 `CAST(? AS vector)` | Spring 把 `:` 当命名参数前缀，绑定错位 |
| 每个 section 从 0 编 `chunk_index` | 第二个 section 插入时撞唯一键失败 |
| 命中 0 条时把问题丢给模型 | 退回裸模型，知识库等于不存在 |

> （注：部分内容由豆包 AI 生成）