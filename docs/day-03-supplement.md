# Day 3 补充册 · 命令 / 参数 / 理论 / 面试题

> 配套文件：`docs/concepts/day-03.md`（概念表 + 10 道面试题）
> 本册补三样东西：**① 今天实际敲过的命令 ② 全部参数与配置项 ③ 阈值这块的理论与新增面试题**

---

## 一、命令手册（PowerShell 5.1）

### 1.1 环境自检

```powershell
# 容器在不在跑（关键看 PORTS 列必须出现 0.0.0.0:5432->5432/tcp）
docker ps --filter name=pgvector

# 容器停了就启动（不要重新 run，run 会丢配置）
docker start pgvector

# 首次创建容器（必须带 -p，否则端口不发布，连不上）
docker run -d --name pgvector -e POSTGRES_PASSWORD=postgres -p 5432:5432 pgvector/pgvector:pg17
```

```powershell
# 环境变量是否生效（换终端后经常丢）
echo $env:DASHSCOPE_API_KEY
```

> `-p 5432:5432` 漏了的表现：`docker ps` 里 PORTS 只有 `5432/tcp`，应用报 `Connection to localhost:5432 refused`。

### 1.2 进数据库

```powershell
# 方式一：进容器里的 psql（推荐，不依赖本机装 psql）
docker exec -it pgvector psql -U postgres -d postgres

# 方式二：单条命令直接跑，不进交互
docker exec -it pgvector psql -U postgres -d postgres -c "select count(*) from kb_chunk;"
```

psql 交互里的常用命令：

```sql
\dt                          -- 看有哪些表
\d kb_chunk                  -- 看表结构、索引、约束
\x                           -- 切换成竖排显示（字段多的时候必用）
\q                           -- 退出
```

### 1.3 数据核查（今天最常用的四条）

```sql
-- ① 文档版本总览：看 doc_key 有几个版本、各自多少片
select doc_id, count(*) as chunks, min(length(content)) as min_len, max(length(content)) as max_len
from kb_chunk group by doc_id order by doc_id;

-- ② 版本表：确认 version 单调递增、旧版没被删
select id, doc_key, version, access_scope, checksum, created_at
from kb_document order by id;

-- ③ 切片明细：看某一版的切片长度和章节，验证分块是否合理
select chunk_index, length(content) as len, section
from kb_chunk where doc_id = 2 order by chunk_index;

-- ④ 抽查正文：确认没有脏字符（比如文件头的 ``` ）
select chunk_index, left(content, 60) from kb_chunk where doc_id = 1 order by chunk_index;
```

清库重来：

```sql
TRUNCATE kb_chunk, kb_document RESTART IDENTITY CASCADE;
```

> `RESTART IDENTITY` 让自增 id 从 1 重新开始，否则 id 会一直往上跳，演示时不好看。

### 1.4 调用接口

```powershell
# 健康检查
Invoke-RestMethod "http://localhost:8080/ping"

# 裸模型（对照组，用来证明 RAG 的价值）
Invoke-RestMethod "http://localhost:8080/chat?q=年假有几天"

# 入库（单文件）
$body = @{ path = "D:\kb-test\test.md"; docKey = "hr-attendance"; title = "员工考勤与休假制度"; accessScope = "internal" } | ConvertTo-Json
Invoke-RestMethod "http://localhost:8080/ingest" -Method Post -ContentType "application/json" -Body $body

# 入库（整个目录）
$body = @{ path = "D:\kb-test"; docKey = "hr"; title = "HR 制度"; accessScope = "internal" } | ConvertTo-Json
Invoke-RestMethod "http://localhost:8080/ingest" -Method Post -ContentType "application/json" -Body $body

# 看已入库文档
Invoke-RestMethod "http://localhost:8080/ingest/documents"

# 检索问答
Invoke-RestMethod "http://localhost:8080/ask?q=年假有几天"
Invoke-RestMethod "http://localhost:8080/ask?q=年假有几天&topK=1"
```

> **PS 5.1 的 `curl` 是 `Invoke-WebRequest` 的别名**，参数不一样。想用真 curl 写 `curl.exe`。
> 中文参数在 CMD 里会触发 `Invalid character found in request target`（Tomcat 按 RFC 7230 只允许 ASCII 在请求行），用 PowerShell 或浏览器地址栏。

### 1.5 只看分数（验证阈值用）

```powershell
# 列出返回的每条 source 的分数
(Invoke-RestMethod "http://localhost:8080/ask?q=年假有几天").sources | ForEach-Object { $_.score }

# 最小分（断言它必须 >= min-score）
((Invoke-RestMethod "http://localhost:8080/ask?q=年假有几天").sources | Measure-Object -Property score -Minimum).Minimum

# 条数（断言它等于预期）
(Invoke-RestMethod "http://localhost:8080/ask?q=年假有几天").sources.Count
```

### 1.6 构建与 Git

```powershell
# mvn 不在 PATH 时（IDEA 自带的不进系统 PATH）
.\mvnw.cmd clean package -DskipTests

# 提交与打标
git add .
git commit -m "Day 3: RAG 检索问答闭环 + min-score 阈值过滤"
git tag day3
git push
git push --tags
```

---

## 二、参数与配置清单

### 2.1 `application.yml`

```yaml
server:
  port: 8080

spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/postgres
    username: postgres
    password: postgres
  ai:
    openai:
      base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
      api-key: ${DASHSCOPE_API_KEY}
      chat:
        options:
          model: qwen-plus
          temperature: 0.3
      embedding:
        options:
          model: text-embedding-v3

kb:
  ingest:
    chunk-size: 600
    overlap: 100
    batch-size: 10
    dimension: 1024
    default-access-scope: internal
  ask:
    top-k: 5
    min-score: 0.6
```

### 2.2 每个参数：改错了会怎么表现

| 参数 | 值 | 含义 | 改动的影响 | 改错的典型症状 |
|---|---|---|---|---|
| `kb.ingest.chunk-size` | 600 | 单切片目标字数 | 小→召回准但缺上下文；大→上下文全但噪声多、阈值判断变钝 | 设 2000 后每篇只剩 1 片，等于没切 |
| `kb.ingest.overlap` | 100 | 相邻切片重叠字数 | 防"答案正好卡在切口" | 设 0 后跨段问题答不全 |
| `kb.ingest.batch-size` | 10 | 一次 embedding 调用送几条 | 批次大→快但易触发限流/超长 | 设 100 报 400 或超时 |
| `kb.ingest.dimension` | 1024 | 向量维度，必须与模型一致 | 与建表 `vector(1024)` 绑定 | 换模型不改这里 → 插入报维度不匹配 |
| `kb.ingest.default-access-scope` | internal | 未指定权限时的默认值 | 决定谁能检索到 | 设成 public 等于全员可见 |
| `kb.ask.top-k` | 5 | 最多取回几条（**上限**） | 大→噪声+token；小→漏召回 | 设 1 后多跳问题只答一半 |
| `kb.ask.min-score` | 0.6 | 相似度**下限**，低于它的丢弃 | 高→误拒；低→垃圾入库到 prompt | 设 0.9 后所有问题都"无法回答" |
| `spring.ai.openai.chat.options.temperature` | 0.3 | 采样随机性 | 知识问答要确定性，0.1–0.3 | 设 1.0 后同一问题答案每次不同 |
| `MIN_CHUNK_LENGTH`（Java 常量） | 30 | 短于此长度的切片直接丢弃 | 过滤代码块残留、页眉页脚 | **不是配置项**，改要动代码 |

> **`dimension` 和建表语句是一对**：`vector(1024)` 写死在 `CREATE TABLE` 里。换 embedding 模型必须同时改建表 + 全量重刷，不是改一行配置。

### 2.3 接口参数

| 接口 | 方法 | 参数 | 返回 |
|---|---|---|---|
| `/ping` | GET | 无 | `ok` |
| `/chat` | GET | `q` | 裸模型回答（无检索，对照组） |
| `/ingest` | POST | body: `path` / `docKey` / `title` / `accessScope` | `docId` `version` `chunkCount` `status` |
| `/ingest/documents` | GET | 无 | 文档列表 |
| `/ask` | GET | `q`、`topK`（可选，默认取配置） | `{answer, sources[{title,pageNo,section,score,snippet}]}` |

### 2.4 阈值改动的三处联动

```
① yml:                    kb.ask.min-score: 0.6
② RetrievalService:       方法签名加 double minScore + SQL 加 AND 1-(...)>=' ? + 参数第 4 位
③ AskService:             @Value("${kb.ask.min-score:0.6}") 注入 + 传给 search()
```

**漏改任意一处的结果：**

- 漏 ① → 能启动，但一直用默认 0.6，改 yml 没反应
- 漏 ② 的 SQL → 参数传了但没用，等于没有阈值
- 漏 ② 的参数顺序 → **不报错**，分数条件和 topK 绑串，结果诡异
- 漏 ③ → 编译不过

---

## 三、理论补充：分数阈值到底在解决什么

### 3.1 topK 是上限，阈值是下限

```
召回集合 = { 分数 ≥ min-score 的切片 } ∩ { 按距离排序的前 topK 条 }
```

两个条件**同时生效**，所以实际条数可能远小于 topK：

- 年假：5 条里 3 条 ≥ 0.6 → 返回 3 条
- 宠物：5 条全部 < 0.6 → 返回 0 条
- 多跳：5 条全部 ≥ 0.6 → 返回 5 条，topK 才是真正的天花板

**这就是为什么"topK 设 5 却只返回 3 条"不是 bug。**

### 3.2 阈值不是拍脑袋，是看分布找断层

本次实测的真实分布：

| 问题类型 | top1 | top5 区间 | 结论 |
|---|---|---|---|
| 有明确答案（年假） | 0.7826 | 0.5562 ~ 0.7826 | 相关知识集中在 0.63 以上 |
| 有明确答案（多跳） | 0.8143 | 0.6940 ~ 0.8143 | 相关知识全部 ≥ 0.69 |
| 库里没有答案（宠物） | 0.5401 | 0.4924 ~ 0.5401 | 全部 ≤ 0.54 |

**断层：0.54（无答案的最高分）到 0.69（有答案的最低分）之间，宽度 0.15。**

阈值取断层内部任意值都合理，取 0.6 是因为：

- 高于 0.54 → 能挡住全部噪声（宠物问题 0 条）
- 低于 0.69 → 不会误杀多跳问题的相关知识

**上限 0.69 是这个项目阈值的天花板。** 调到 0.7 就开始丢多跳问题的第 4、5 条；调到 0.75 以上，年假的"事假/审批"相关片段也会被砍。

### 3.3 为什么过滤要写在 SQL 的 WHERE 里

和权限过滤同一个道理，三层：

1. **成本** —— 取回 5 条再丢掉 2 条，那 2 条的向量计算和网络传输白花；如果 topK 设 20，白花得更多
2. **语义** —— topK 必须是"过滤之后取 K 条"才叫 topK。先取 5 条再筛剩 1 条，等于系统悄悄把 topK 降成了 1
3. **可观测** —— SQL 里过滤，返回的条数本身就是"命中质量"的信号；在 Java 里过滤，你在日志里看到的条数是假的

### 3.4 `1 - (embedding <=> ?)` 这行的三个细节

```sql
AND 1 - (c.embedding <=> CAST(? AS vector)) >= ?
```

- **`<=>` 是距离（越小越近）**，`1 - 距离` 才是"相似度（越大越近）"。所以比较用 `>=`。写反成 `<=` 不报错，只会把所有相关片段滤掉、留下最不相关的。
- **`CAST(? AS vector)` 而不是 `?::vector`** —— Spring 的 `JdbcTemplate` 把 `:` 后面当命名参数，`?::vector` 会解析异常或绑定错位。
- **同一段 SQL 里 `<=>` 出现两次**（一次算 score、一次排序），这是有意的：POSTGRES 不会自动复用计算结果，但可读性比 20 微秒的差异重要。真要优化就写成子查询加 `ORDER BY score DESC`，代价是 SQL 啰嗦一倍。

### 3.5 无结果分支的正确写法

命中 0 条时的三种做法，只有一种是专业的：

| 做法 | 评价 |
|---|---|
| 直接把问题丢给模型 | ✗ 退回裸模型，等于知识库不存在 |
| 返回空的 answer + 200 | ✗ 前端不知道发生了什么 |
| 明确话术 + 不调模型 + 日志留痕 | ✓ 省 token、用户看得懂、事后可审计 |

**"不调模型"是这段代码的核心价值。** 拒答路径上花 0 token，这是 RAG 相对"全量喂给模型"最直接的降本点。所以日志里必须有这一行，证明它没被调用：

```
检索 0 条, 低于 min-score 0.6, 直接返回拒答（未调用模型）
```

### 3.6 阈值带来的新风险：误拒

阈值是**双向**的刀：

- 调低 → 噪声进 prompt，模型被无关资料带偏（"宠物"问题里混进年假片段，模型可能硬凑答案）
- 调高 → 该答的不答，用户体验断崖（这叫**误拒 false rejection**）

**监控指标：拒答率。** 上线后如果拒答率突然从 8% 涨到 30%，两个可能——阈值配错，或者新入库的文档分块质量差。这个数字比"准确率"更早报警。

### 3.7 阈值之上还有一层：重排（rerank）

本项目是**单路召回**：向量相似度一次定生死。工业界的标准做法是两段：

```
向量粗排（top 50，快，但只比"像不像"）
    ↓
Cross-Encoder 精排（top 5，慢，但真正判断"能不能回答问题"）
    ↓
阈值切尾（只留够格的）
```

**为什么粗排的分数不能直接当"能不能回答"的依据？** 因为 bi-encoder（embedding 模型）把问题和文档**分别**编码，两者从未见过对方；而 cross-encoder 把问题和文档**拼在一起**送进模型，判断精度高一个量级。

面试时可以这样定位自己的方案：「我做的是单路召回 + 分数阈值，属于最小可用版本；要再往上就是加 rerank，把阈值从粗排挪到精排之后，那时候阈值才真正代表'相关性'。」

### 3.8 成本账（一次问答）

```
输入 = system prompt（约 200 字）+ 上下文（3~5 片 × 600 字 ≈ 2000~3000 字）+ 问题（20 字）
输出 = 回答（100~300 字）
```

中文 1 字 ≈ 0.6~1 token，所以**一次问答输入约 2500~3500 token，输出约 200 token**。

阈值过滤的价值直接体现在输入侧：年假问题从 5 条降到 3 条，省 40% 上下文；宠物问题从 5 条降到 0 条，省 100%，而且连输出都省了。

---

## 四、面试题补充（接 day-03.md 的 Q10）

**Q11. 你的相似度阈值 0.6 是怎么定出来的？**

回答框架：**不是试出来的，是看分数分布找断层。** 我先跑了三类问题——库里明确有答案的、跨章节需要多跳的、库里完全没有的。实测结果是：有答案的问题 top1 落在 0.77~0.81，top5 最低 0.69；完全无关的问题 top1 只有 0.54，全部低于 0.54。**中间 0.54~0.69 是一段空白区**，阈值落在这段里都安全，我取 0.6。

加分点：说清阈值的**上下界分别由什么约束**——「下界由噪声的最高分决定（必须高于 0.54），上界由相关知识的最低分决定（必须低于 0.69）。超过 0.7 就会开始误杀多跳问题的召回。」能报出这两个数字，说明数据是真跑过的。

**Q12. 阈值过滤为什么写在 SQL 里，不能查回来在 Java 里筛吗？**

回答框架：三个理由。**语义上**，topK 必须是"过滤之后取 K 条"，先取 5 条再筛掉 2 条，等于系统偷偷把 topK 降成了 3，配置和实际行为不一致。**成本上**，被筛掉的 2 条已经付了向量距离计算和网络传输，如果 topK 设 20，浪费翻四倍。**可观测上**，在 SQL 里过滤，返回的条数本身就是召回质量的信号；在 Java 里过滤，你日志里看到的条数是假的。

加分点：补一句「这和我做权限过滤的理由是同一条——过滤条件越靠近数据源越好，最差的做法是把它放到 prompt 之后。」

**Q13. 加了阈值之后，哪类问题会变差？怎么监控？**

回答框架：**误拒（false rejection）。** 阈值调高会砍掉本来能答的问题，尤其是那种"答案分散在多个片段、单个片段分数都不高"的问题。监控指标是**拒答率**——上线后突然从 8% 涨到 30%，要么阈值配错，要么新入库文档分块质量变差。

加分点：说「拒答率和准确率要一起看。拒答率极低不一定是好事，可能意味着模型在不该答的时候也在硬编。」

**Q14. topK 设 5，结果只返回 3 条，是 bug 吗？**

回答框架：不是。**topK 是上限，不是定量。** 检索链路里有两个条件串联：先按距离排序取前 K 条，再用相似度阈值切尾，两者的交集才是实际返回。所以「5 条里 3 条够格」完全正常，说明剩下 2 条与问题无关，被正确丢弃了。

加分点：反过来讲更有说服力——「如果每次都恰好返回 5 条，说明阈值没生效，或者阈值定得比噪声还低。」

**Q15. 用户只输入两个字"年假"，检索会出什么问题？**

回答框架：**短 query 的向量表达信息量不足**，容易和多个主题都"有点像"，分数分布变平——本来 0.78 的 top1 可能降到 0.65，而无关片段升到 0.6，阈值判断的分辨率下降。三种应对：**query 改写**（用小模型把"年假"扩写成"公司员工年假有多少天，按工作年限怎么算"）；**多 query 召回**（原 query + 改写后的 query 各检索一次，结果去重合并）；**上下文感知**（多轮对话里把上一轮问题拼进来）。

加分点：说「短 query 是阈值最容易被误判的场景，所以我的评测集里专门放了几条两个字的短问题。」

**Q16. 纯向量检索有什么天生的短板？什么时候必须上混合检索？**

回答框架：**向量检索对"精确字面匹配"不敏感。** 比如查"工号 A1024 的考勤记录"、查某个条款编号、查人名缩写——这些词的向量区别很小，反而会被语义近似的其他内容挤掉。这时候要上 **BM25/关键词检索 + 向量检索的混合方案**，用 RRF（倒数排名融合）或加权合并两路结果。

加分点：说清判断标准——「文档里以自然语言制度条文为主，纯向量够用；一旦有大量编号、代码、专有名词、表格，就必须混检索。我这个项目是前者，所以先不上，但代码结构上 `RetrievalService` 只有一个入口方法，加第二路召回不用改上层。」

**Q17. 切片大小和阈值之间有耦合吗？**

回答框架：有，而且是反向的。**切片越大**，单片的语义越"综合"，与具体问题的相似度会被稀释——分数整体下降、分布变平，阈值就得跟着调低；**切片越小**，语义越集中，分数拉得越开，阈值可以调高。所以**换 chunk-size 必须重新标定阈值**，不能沿用。

加分点：说「这也是我一开始 chunk-size 写 600 但实际每片只有 57~110 字的原因——文档每个 section 本来就短，切分参数的上限根本没被触发。参数值和实际行为不一致时要看真实数据，不能只看配置。」

**Q18.（工程方法论题）你怎么证明自己改的东西真的生效了？**

回答框架：三层验证。**第一层，用极端值试探**——把阈值改成 0.95 看是否返回空，能返回空说明参数确实被读到了；这一步的价值在于排除了"配置压根没生效、恰好结果对了"的假象。**第二层，对照预期**——按已有的分数分布算出精确预期（年假 5 条→3 条、宠物 5 条→0 条、多跳 5 条→5 条），实际条数必须逐项对上。**第三层，反向断言**——不仅要测"该拒的拒了"，还要测"该答的没被误杀"，避免单向优化。

加分点：这一条最能体现工程素养。很多人的验证只做"我看到结果变好了"，而**能设计出"证明自己没骗自己"的实验**，是资深和初级的真正分界。可以再补一句「所以我在 URL 上传 `min-score=0.6` 而 yml 里写 0.9 做了个交叉验证，确认系统读的是配置文件而不是别的地方。」

---

## 五、今天的坑（补记）

| 现象 | 原因 | 解决 |
|---|---|---|
| 改 yml 阈值后行为没变 | `@Value` 有默认值 `:0.6`，配置没读到也照跑 | 用极端值 0.95 试探，验证接线 |
| URL 传 `min-score` 无效 | `AskController` 只接 `q`、`topK`，未声明该参数 | 有意如此：阈值属安全策略，不该由请求方决定 |
| 加了参数但过滤没生效 | `minScore` 在参数列表里位置错，绑到了别的占位符 | 数占位符数量（6 个）与参数数量对齐 |
| `?::vector` 报绑定错误 | Spring 把 `:` 当命名参数前缀 | 改 `CAST(? AS vector)` |

> （注：部分内容由豆包 AI 生成）