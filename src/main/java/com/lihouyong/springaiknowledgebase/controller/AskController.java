package com.lihouyong.springaiknowledgebase.controller;

import com.lihouyong.springaiknowledgebase.dto.AskResponse;
import com.lihouyong.springaiknowledgebase.service.AskService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AskController {

    private final AskService askService;

    public AskController(AskService askService) {
        this.askService = askService;
    }

    /**
     * curl "http://localhost:8080/ask?q=年假有几天"
     * topK 可选，用于做对比实验：?q=xxx&topK=1
     */
    @GetMapping("/ask")
    public AskResponse ask(@RequestParam("q") String question,
                           @RequestParam(value = "topK", required = false) Integer topK) {
        return askService.ask(question, topK);
    }
}
