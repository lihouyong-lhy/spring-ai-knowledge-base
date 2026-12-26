package com.lihouyong.springaiknowledgebase.service;

import com.lihouyong.springaiknowledgebase.dto.AskResponse.Source;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 向量检索。Day 3 的核心，只有一条 SQL 值得反复看。
 */
@Service
public class RetrievalService {

    private final EmbeddingModel embeddingModel;
    private final JdbcTemplate jdbcTemplate;

    public RetrievalService(EmbeddingModel embeddingModel, JdbcTemplate jdbcTemplate) {
        this.embeddingModel = embeddingModel;
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Source> search(String question, int topK, String accessScope, double minScore) {
        float[] queryVector = embeddingModel.embedForResponse(List.of(question))
                .getResult()
                .getOutput();

        String literal = toVectorLiteral(queryVector);

        return jdbcTemplate.query("""
                SELECT c.content, c.page_no, c.section, d.title,
                       1 - (c.embedding <=> CAST(? AS vector)) AS score
                FROM kb_chunk c
                JOIN kb_document d ON d.id = c.doc_id
                WHERE d.version = (SELECT max(d2.version) FROM kb_document d2
                                   WHERE d2.doc_key = d.doc_key)
                  AND d.access_scope = ?
                  AND 1 - (c.embedding <=> CAST(? AS vector)) >= ?
                ORDER BY c.embedding <=> CAST(? AS vector)
                LIMIT ?
                """,
                (rs, rowNum) -> new Source(
                        rs.getString("title"),
                        rs.getObject("page_no", Integer.class),
                        rs.getString("section"),
                        rs.getDouble("score"),
                        rs.getString("content")
                ),
                literal, accessScope, literal, minScore, literal, topK);
    }


    private String toVectorLiteral(float[] v) {
        StringBuilder sb = new StringBuilder(v.length * 8).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }
}
