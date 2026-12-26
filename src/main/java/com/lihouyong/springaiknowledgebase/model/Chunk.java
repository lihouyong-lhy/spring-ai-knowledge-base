package com.lihouyong.springaiknowledgebase.model;

/**
 * 最终入库的切片。
 *
 * <p><b>index 必须是文档内的全局序号，不是"每页从 0 开始"。</b>
 * 因为 (doc_id, chunk_index) 是唯一键：如果每页都从 0 开始编号，
 * 第二页的第 0 片会撞上第一页的第 0 片，插入直接报唯一键冲突。
 * 这类错误在单页文档上测不出来，换成 PDF 立刻炸——所以从一开始就按全局序号编。
 *
 * <p><b>index 连续还有第二个用处：</b>检索命中第 5 片时，可以把第 4、6 片一起取出来
 * 补上下文。序号断了就取不到相邻切片，回答的完整性会明显下降。
 *
 * @param index   文档内全局切片序号，从 0 开始连续递增
 * @param content 切片正文（已包含与前一片重叠的部分）
 * @param pageNo  来源页码，可为 null
 * @param section 来源章节，可为 null
 */
public record Chunk(int index, String content, Integer pageNo, String section) {
}
