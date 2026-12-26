# Day 0–1 踩坑记录

> 记录原则：**现象 → 原因 → 解决 → 下次怎么避免**。
> 面试问"你遇到过什么难题"，答案就从这里出——有具体报错、有定位过程、有取舍理由的坑，比"我学了什么"值钱得多。

环境基线：Windows + IDEA Ultimate + JDK 25（Microsoft OpenJDK 25.0.5.1）+ Maven 3.10.3 + Docker Desktop(WSL2) + Spring Boot 4.1.4 + Spring AI 2.0.4

---

## 坑 1｜Spring Boot 版本选高了，Spring AI 直接不兼容

**现象**：start.spring.io / IDEA 向导的 Boot 版本下拉里有 4.2.1、4.2.2(SNAPSHOT)，看起来更新更好，差点就选了。

**原因**：Spring AI 2.0.x 官方只支持 Spring Boot **4.0.x 和 4.1.x**。跨大版本不会在启动时明确报"版本不兼容"，而是运行期抛 `NoSuchMethodError`、`NoClassDefFoundError` 这类看不出根因的错误——排查半天会以为是自己的代码问题。

**解决**：锁定 Boot **4.1.4** + Spring AI BOM **2.0.4**，`java.version=25`。

**避免**：选版本前先看官方文档的 compatibility 表，别信"最新就是最好"。Maven Central 上 spring-ai-bom 最新是 2.1.1、starter-parent 最新是 4.2.1，但都不在支持矩阵内。

---

## 坑 2｜starter 名字变了，旧教程抄过来直接 404

**现象**：按 1.x 教程写 `spring-ai-openai-spring-boot-starter`，Maven 拉不到包。

**原因**：2.0 把 starter 统一重命名为 `spring-ai-starter-model-xxx`。

**解决**：用 `spring-ai-starter-model-openai`。同理 web 用 `spring-boot-starter-webmvc`（不是 `starter-web`）。

**避免**：搜到的教程先看发布时间和版本号，1.x 的依赖坐标在 2.0 上基本全废。

---

## 坑 3｜IDEA 报 `Unable to create injector`，项目根本导不进来（耗时最长）

**现象**：IDEA 打开 pom 报错：

```
Unable to create injector, see the following errors
... ArtifactHandlerManager / DefaultPlexusContainer ...
```

项目树不完整，没有 `target/`，但**命令行 `mvn -v`、`mvn compile` 完全正常**。

**定位过程**：这一步是关键——命令行能跑、IDEA 不能跑，说明问题不在 Maven 本身，而在 **IDEA 侧注入的 Maven 配置**。

**根因（两个叠加）**：
1. IDEA 的 Maven 设置里 **Local repository 勾了 Override**，指向 `D:\soft-develop\apache-maven-3.10.3\repository`，而命令行用的是 `C:\Users\lihouyong\.m2\repository`——两套仓库互不相通，IDEA 在空仓库上解析依赖直接崩。
2. `Use settings from .mvn/maven.config` 勾选着，加载了不存在的配置。

**解决**：
- Local repository **取消 Override**（回到默认 `~/.m2/repository`）
- User settings file 指向 `C:\Users\lihouyong\.m2\settings.xml`
- 取消 `.mvn/maven.config` 勾选
- 仍不行就删 `.idea` 重新 Open，或 Invalidate Caches

**避免**：IDEA 的 Maven 设置要和命令行的 `mvn -v` / `mvn help:effective-settings` 输出**逐项对齐**。出现"命令行好、IDE 坏"，先怀疑配置分叉，别怀疑代码。

---

## 坑 4｜settings.xml 的 `mirrorOf` 写了 `*`，把 Spring 的仓库一起劫持了

**现象**：配了阿里云镜像后，某些 spring-ai 依赖仍然拉不到。

**原因**：`<mirrorOf>*</mirrorOf>` 会把**所有**仓库（包括 spring milestones、spring-ai 的仓库）都重定向到阿里云 public，而阿里云没有那些包。

**解决**：`<mirrorOf>central</mirrorOf>`，只镜像 central。

**避免**：镜像只接管 central，这是最稳的写法。写 `*` 是很多人从博客抄来的坏习惯。

---

## 坑 5｜Docker Desktop 与 VMware 抢 Hyper-V

**现象**：本机装了 VMware Workstation Pro，装 Docker Desktop 前需要开 Hyper-V / WSL2。

**原因**：Hyper-V 与 VMware 的虚拟化层互斥，共存会让 VMware 变成"跑在 Hyper-V 之上"，性能明显下降。

**解决**：卸载 VMware，清理残留的 VMnet 虚拟网卡，保留 Docker Desktop（WSL2 后端）。

**避免**：Windows 上做容器化开发，VMware 和 Docker Desktop 基本只能二选一，提前决定。

---

## 坑 6｜镜像加速器配了但不生效

**现象**：`docker pull` 卡住或超时。

**原因**：网上教程普遍给的 `https://<你的ID>.mirror.aliyuncs.com` **只在阿里云 ECS 内网有效**，本地机器用它等于没配。

**解决**：用公共加速器 `https://docker.1ms.run`、`https://docker.m.daocloud.io`，配在 Docker Desktop 的 Docker Engine JSON 里，重启生效。

**避免**：看到"专属加速器"先想清楚它绑不绑云厂商网络。

---

## 坑 7｜百炼 API Key 前缀不对，一直 401

**现象**：Key 填进配置，调用返回 401 Unauthorized。

**原因**：百炼控制台里的 Key 有多种前缀，只有 `sk-` 开头的才是标准 API Key：
- `sk-sp-` → TokenPlan 专用
- `sk-ws-` → CodingPlan 专用

拿后两种配到 `spring.ai.openai.api-key` 上，鉴权必然失败。

**解决**：在「模型」→「API-KEY 管理」里创建 `sk-` 开头的 Key，权限选全部，开启"用完即停"防超额。

**避免**：Key 一定走环境变量 `DASHSCOPE_API_KEY`，绝不写进 `application.yml`。

---

## 坑 8｜`Invalid character found in the request target`（中文参数）

**现象**：

```
GET /chat?q=你好
java.lang.IllegalArgumentException: Invalid character found in the request target
```

**原因**：Tomcat 按 RFC 7230 只允许 ASCII 出现在请求行里。Windows CMD 默认 GBK 编码，curl 把中文原样塞进 URL，Tomcat 直接拒收。**和 Spring AI、和业务代码无关**。

**解决（三选一）**：
1. 先用英文验证通路：`curl "http://localhost:8080/chat?q=hello"`
2. 浏览器地址栏直接输中文——浏览器会自动百分号编码
3. `chcp 65001` 切 UTF-8 后再用 `curl -G --data-urlencode "q=你好" http://localhost:8080/chat`

**没有采用**：`server.tomcat.relaxed-query-chars` 放宽服务端校验。这是一条安全边界，为了本地测试方便去动它，等于把这个配置带到生产——不划算。

**避免**：区分"客户端编码问题"和"服务端 bug"。看报错出现在 Tomcat 层（`request target`），就知道请求还没进 Spring MVC。

---

## 坑 9｜密钥差点被 commit 上去

**现象**：`.gitignore` 是建仓时选的 Java 模板，不含 `application-local.yml`、`.env`。

**风险**：Key 一旦 push 到 GitHub，即使后面删掉，历史记录里还在；Public 仓库还可能已被爬虫抓走。

**解决**：
- `.gitignore` 手动补 `application-local.yml`、`.env`
- `application.yml` 里用 `${DASHSCOPE_API_KEY}` 占位
- 推送前跑一次 `git grep -n "sk-"`，**必须无输出**

**避免**：把这条检查写进每天的验收清单，不是"想起来才做"。

---

## 复盘：这几个坑的共同点

真正花时间的不是写代码，是**环境配置的隐性分叉**——命令行和 IDE 两套配置、文档和教程两个版本、控制台里两种 Key。

对应到面试，这是个能讲的话题：

> "我做第一个 AI 应用时，最大的成本不在模型调用，而在环境基线对齐。比如 IDEA 报 Maven 容器注入失败，命令行却完全正常——一旦意识到是 IDE 侧覆盖了本地仓库路径，问题就定位了。这件事让我后来养成习惯：先确认基线（版本矩阵、仓库路径、Key 类型），再动业务代码。"

**能讲清"怎么定位"比讲"最后怎么修好"更值钱。**

> （注：部分内容由豆包 AI 生成）