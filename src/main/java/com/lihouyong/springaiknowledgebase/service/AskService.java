package com.lihouyong.springaiknowledgebase.service;

import com.lihouyong.springaiknowledgebase.dto.AskResponse;
import com.lihouyong.springaiknowledgebase.dto.AskResponse.Source;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 检索 + 生成。RAG 的 R 和 G 都在这里汇合。
 */
@Service
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);

    private static final String SYSTEM_PROMPT = """
            你是企业知识库助手。规则：
            1. 只依据【资料】中的内容回答，不要使用资料以外的任何知识。
            2. 每条结论后用 [编号] 标注来源，例如 [1]、[2]。
            3. 如果资料不足以回答，直接说"根据现有资料无法回答"，不要猜测。
            4. 用中文回答，简洁直接。
            """;

    private final ChatClient chatClient;
    private final RetrievalService retrievalService;
    private final int defaultTopK;
    @Value("${kb.ask.min-score:0.6}")
    private double minScore;

    public AskService(ChatClient.Builder builder,
                      RetrievalService retrievalService,
                      @Value("${kb.ask.top-k:5}") int defaultTopK) {
        this.chatClient = builder.build();
        this.retrievalService = retrievalService;
        this.defaultTopK = defaultTopK;
    }

    public AskResponse ask(String question, Integer topK) {
        int k = (topK == null || topK <= 0) ? defaultTopK : topK;
        long start = System.currentTimeMillis();

        List<Source> sources = retrievalService.search(question, k, "internal",minScore);
        long retrieveMs = System.currentTimeMillis() - start;

        if (sources.isEmpty()) {
            return new AskResponse("知识库中没有检索到相关内容。", List.of());
        }

        // 编号从 1 开始：模型对 [1][2] 的遵守度明显高于 [0][1]
        StringBuilder context = new StringBuilder("【资料】\n");
        for (int i = 0; i < sources.size(); i++) {
            Source s = sources.get(i);
            context.append('[').append(i + 1).append("] 《").append(s.title()).append('》');
            if (s.section() != null) {
                context.append(" · ").append(s.section());
            }
            if (s.pageNo() != null) {
                context.append(" 第").append(s.pageNo()).append('页');
            }
            context.append('\n').append(s.snippet()).append("\n\n");
        }

        long llmStart = System.currentTimeMillis();
        String answer = chatClient.prompt()
                .system(SYSTEM_PROMPT)
                .user(context + "\n【问题】\n" + question)
                .call()
                .content();
        long llmMs = System.currentTimeMillis() - llmStart;

        // 这两个耗时是后面优化 topK 的唯一依据，别省
        log.info("检索 {} 条, 检索耗时 {}ms, 生成耗时 {}ms, 上下文 {} 字",
                sources.size(), retrieveMs, llmMs, context.length());

        return new AskResponse(answer, sources);
    }
}
