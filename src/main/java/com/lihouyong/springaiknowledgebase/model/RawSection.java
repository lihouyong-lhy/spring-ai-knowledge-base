package com.lihouyong.springaiknowledgebase.model;

/**
 * 解析器的输出：文档里的一个"自然区块"。
 *
 * <p><b>关键设计：解析和切块是两件事，这里只做解析。</b>
 * 解析器的职责是"把文字和位置信息拿出来"，不负责决定多长一片。
 * 这样分开的好处是：
 * <ul>
 *   <li>调 chunkSize 只动切块器，三种解析器都不用碰；</li>
 *   <li>加一种新格式只写解析器，切块逻辑零改动；</li>
 *   <li>页码这类位置信息在解析阶段才能拿到，切块后再补就晚了。</li>
 * </ul>
 * 如果合成一个类"解析顺便切块"，这两件事就绑死了，改任何一边都要重新验证另一边。
 *
 * @param text         这一段的正文，已经去掉首尾空白
 * @param pageNo       来源页码。PDF 有真实页码；docx/txt 拿不到就是 null
 * @param sectionTitle 所属章节标题，能拿到就带上，用于回答时展示"出自哪一章"
 */
public record RawSection(String text, Integer pageNo, String sectionTitle) {
}
