package com.lihouyong.springaiknowledgebase;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);
    private final ChatClient chatClient;

    public ChatController(ChatClient.Builder builder) {
        this.chatClient = builder.build();
    }

    @GetMapping("/ping")
    public String ping() {
        return "ok";
    }

    @GetMapping("/chat")
    public Map<String, Object> chat(@RequestParam("q") String q) {
        ChatResponse resp = chatClient.prompt().user(q).call().chatResponse();
        var usage = resp.getMetadata().getUsage();
        log.info("tokens in={} out={}", usage.getPromptTokens(), usage.getCompletionTokens());
        return Map.of(
                "answer", resp.getResult().getOutput().getText(),
                "in", usage.getPromptTokens(),
                "out", usage.getCompletionTokens()
        );
    }
}
