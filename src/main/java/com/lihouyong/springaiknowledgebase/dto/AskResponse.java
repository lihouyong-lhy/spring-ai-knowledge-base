package com.lihouyong.springaiknowledgebase.dto;

import java.util.List;

/**
 * 问答返回。answer 是模型回答，sources 是引用来源。
 * 必须把 sources 一起返回——只给答案不给出处，用户没法验证，产品也不敢上线。
 */
public record AskResponse(String answer, List<Source> sources) {

    public record Source(
            String title,
            Integer pageNo,
            String section,
            double score,
            String snippet
    ) {
    }
}
