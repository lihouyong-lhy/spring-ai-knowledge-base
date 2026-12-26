# Day 1 · 打通模型调用链路

> 对应目标卡：D1 建工程 + 打通 `/chat` + 打印 token 用量

## 概念

| 概念 | 一句话解释 | 为什么重要 |
| --- | --- | --- |
| Spring AI | Spring 生态里连接「应用」和「模型」的一层框架，提供模型、向量库、工具的统一抽象 | 不用换掉 Java 技术栈就能做 AI 应用，是后端转型的最低成本路径 |
| ChatClient | 面向使用者的高层流式 API，一行链式调用完成请求 | 业务代码只依赖它，换模型不改业务 |
| ChatModel | 底层的模型调用抽象，是 ChatClient 的构建块 | 2.0 明确了分工：ChatClient 是常用面，ChatModel 是底层件 |
| Advisor | 可组合的横切关注点，类比 Servlet Filter | RAG、记忆、日志、限流都靠它插进调用链 |
| OpenAI 兼容端点 | 大量厂商提供与 OpenAI 相同协议的接口 | openai starter 因此可以接百炼、DeepSeek 等任意兼容模型 |
| Usage / Token 计量 | 每次调用返回 promptTokens、completionTokens | 成本可观测是做 AI 应用和做 Demo 的分界线 |
| Starter 命名 | 2.0 统一为 `spring-ai-starter-model-xxx` | 1.x 的 `spring-ai-xxx-spring-boot-starter` 已废弃，旧教程不可直接抄 |

## 面试题

**Q1. 直接用 HTTP 调模型接口就行了，为什么还要 Spring AI？**

回答框架：三层。一是抽象——模型、向量库、工具都有统一接口，换厂商只改 starter 和配置；
            二是工程设施——重试、超时、可观测、结构化输出框架已经给了；
            三是与 Spring 体系无缝——事务、配置、Bean 管理、Actuator 直接复用。

            加分点：主动说"如果只是做一次性脚本，直接调 HTTP 更轻"，承认框架的适用边界比一味吹框架可信。

**Q2. ChatClient 和 ChatModel 是什么关系？**

回答框架：ChatModel 是底层模型调用抽象，负责一次请求-响应；
        ChatClient 是它之上的门面，封装了 advisor 链、默认 system prompt、结构化输出、工具调用。
        业务层依赖 ChatClient，只有需要精细控制底层参数时才碰 ChatModel。

        加分点：提到 2.0 明确了这个分工，1.0 时期两者边界更模糊。

**Q3. Spring AI 2.0 要求 Spring Boot 4，升级带来了什么实质变化？**

回答框架：基线是 Spring Boot 4 / Framework 7 / Jackson 3 / Java 17 起（推荐 21+）。
        实质变化四点——Jackson 3 提升序列化；
        JSpecify 空安全注解把 NPE 前移到编译期；
        options 改为不可变 + builder，配置键去掉 `.options` 段；
        provider 收敛到 7 家核心（OpenAI、Anthropic、Bedrock、Google GenAI、Mistral、DeepSeek、Ollama）。

        加分点：能说出"provider 收敛是取舍，换来的是每个 provider 用官方 SDK、跟进新特性更快"。

**Q4. 项目里怎么做到模型可替换？**

回答框架：业务代码只依赖 ChatClient 和 EmbeddingModel 这类接口，具体 provider 由 starter 和配置决定。
        演示时换 starter、改 base-url 和模型名，业务代码零改动。

        加分点：提到这是选 Spring AI 而非手写 HTTP 客户端的核心原因，也是金融行业"模型不能绑死一家"的实际诉求。

**Q5. token 成本怎么统计和优化？**

回答框架：统计——从 ChatResponse 的 metadata 取 usage，按调用方累计；
        节省Token优化——收敛 topK、相同问题缓存、简单问题用小模型路由、长文档先摘要再进 prompt。

        加分点：说清"输入 token 通常比输出贵"，所以控制上下文比控制回答长度更有效。
