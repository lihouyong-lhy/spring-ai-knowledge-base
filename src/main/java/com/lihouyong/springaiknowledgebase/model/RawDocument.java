package com.lihouyong.springaiknowledgebase.model;

import java.util.List;

/**
 * 一份文档解析后的完整结果。
 *
 * <p><b>为什么把 checksum 放在解析结果里，而不是让服务层再算一次：</b>
 * checksum 描述的是"这份文件"，解析器是第一个拿到文件的地方，顺手算掉最自然。
 * 更重要的是——服务层可以先用 checksum 判断要不要入库，<b>再决定要不要解析</b>。
 * 如果反过来（先解析再判断），重复入库一份 200 页 PDF 会白白浪费几秒钟 CPU。
 * 顺序上的一点差别，决定了幂等能不能省下真实的成本。
 *
 * @param title      文档标题，默认取文件名，可由调用方覆盖
 * @param sourcePath 原始文件全路径，用于溯源展示
 * @param checksum   文件内容 SHA-256，幂等判定依据
 * @param sections   按自然区块切好的片段，尚不是最终切片
 */
public record RawDocument(String title, String sourcePath, String checksum, List<RawSection> sections) {
}
