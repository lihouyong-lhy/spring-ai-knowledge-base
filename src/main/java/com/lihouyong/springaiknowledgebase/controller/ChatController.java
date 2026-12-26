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
