#按日积累的概念与面试题见：[概念与面试题](docs/concepts/)
#按日积累的遇到的问题和解解决方案：[问题和解解决方案](docs/)

# spring-ai-knowledge-base
RAG knowledge-base Q&amp;A on Spring AI 2.0 + pgvector｜混合检索 + 重排 + 引用溯源，含评测集

## IDEA 报 Unable to create injector
- 现象：Maven sync 报 Guice 容器初始化失败，pom 全部飘红
- 原因：IDEA 用的是 Bundled Maven（版本较老），在 JDK 25 下 Plexus 容器启动失败
- 解决：Settings → Build Tools → Maven → Maven home path 改成本地 3.10.3

