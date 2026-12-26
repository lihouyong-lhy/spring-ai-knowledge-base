package com.lihouyong.springaiknowledgebase.service;

import com.lihouyong.springaiknowledgebase.config.IngestProperties;
import com.lihouyong.springaiknowledgebase.dto.IngestRequest;
import com.lihouyong.springaiknowledgebase.dto.IngestResult;
import com.lihouyong.springaiknowledgebase.etl.Checksums;
import com.lihouyong.springaiknowledgebase.etl.DocumentParserRouter;
import com.lihouyong.springaiknowledgebase.etl.TextChunkSplitter;
import com.lihouyong.springaiknowledgebase.model.Chunk;
import com.lihouyong.springaiknowledgebase.model.RawSection;
import com.lihouyong.springaiknowledgebase.repository.ChunkRepository;
import com.lihouyong.springaiknowledgebase.repository.DocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 入库主流程：E → T → L。
 *
 * <pre>
 *   Extract   : 解析器从文件里抽文字（带页码/章节）
 *   Transform : 切块 + 向量化
 *   Load      : 单事务写 kb_document + kb_chunk
 * </pre>
 * 这三个字母就是数据工程里的 ETL，只不过这里的目标库是向量库。
 * 面试被问"你这个入库流程怎么设计的"，直接用这套词讲，说明你懂通用范式。
 *
 * <h2>为什么用 TransactionTemplate 而不是 @Transactional</h2>
 * 这是本类唯一需要解释的架构选择：
 * <ul>
 *   <li>@Transactional 加在类/方法上，事务边界是"整个方法"；</li>
 *   <li>但这个方法要处理<b>一整批文件</b>（传目录进来时可能有几十份）；</li>
 *   <li>如果用 @Transactional，第 30 份文件失败会把前 29 份一起回滚，
 *       用户等了十分钟，结果一条数据都没有；</li>
 *   <li>用 TransactionTemplate，可以把手动事务的范围精确控制在"单份文档"内，
 *       一份失败只影响它自己，其余的正常入库。</li>
 * </ul>
 * <b>事务边界 = 业务一致性边界</b>。这里的一致性单位是"一份文档"，
 * 不是"一次请求"。想清楚这一点，用哪个工具就是自然的选择。
 *
 * <h2>另一个隐藏问题：@Transactional 的失效</h2>
 * 即使把 @Transactional 挪到 ingestOne 上也没用——同类内部直接调用
 * this.ingestOne() 不会经过 Spring 的代理，注解完全失效（那个经典的自调用坑）。
 * TransactionTemplate 是代码级 API，不存在这个问题。
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final IngestProperties properties;
    private final DocumentParserRouter parserRouter;
    private final TextChunkSplitter splitter;
    private final EmbeddingService embeddingService;
    private final DocumentRepository documentRepository;
    private final ChunkRepository chunkRepository;
    private final TransactionTemplate transactionTemplate;

    public IngestService(IngestProperties properties,
                         DocumentParserRouter parserRouter,
                         TextChunkSplitter splitter,
                         EmbeddingService embeddingService,
                         DocumentRepository documentRepository,
                         ChunkRepository chunkRepository,
                         TransactionTemplate transactionTemplate) {
        this.properties = properties;
        this.parserRouter = parserRouter;
        this.splitter = splitter;
        this.embeddingService = embeddingService;
        this.documentRepository = documentRepository;
        this.chunkRepository = chunkRepository;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 入库入口。path 可以是单个文件，也可以是目录。
     *
     * @return 每份文件一条结果
     */
    public List<IngestResult> ingest(IngestRequest request) throws IOException {
        if (request.path() == null || request.path().isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }

        // toAbsolutePath + normalize：
        // 既防止 "../.." 这类相对路径带来的歧义，也让日志里的路径是可复制的完整路径
        Path path = Path.of(request.path()).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("路径不存在: " + path);
        }

        List<Path> files = Files.isDirectory(path) ? scan(path) : List.of(path);
        if (files.isEmpty()) {
            throw new IllegalArgumentException("目录下没有可识别的文档: " + path);
        }

        List<IngestResult> results = new ArrayList<>();
        for (Path file : files) {
            try {
                results.add(ingestOne(file, request));
            } catch (RuntimeException e) {
                // 把文件名拼进异常信息：批量处理时，"哪一份失败"是最重要的信息。
                // 只有堆栈没有文件名，你还要靠推断去定位
                log.error("入库失败: {}", file, e);
                throw new IllegalStateException(
                        "入库失败 [" + file.getFileName() + "]: " + e.getMessage(), e);
            }
        }
        return results;
    }

    /**
     * 扫描目录，只留受支持的文档类型。
     *
     * <p>depth=2：只往下看两层。传 100 层怕是把整个磁盘扫进来；
     * 而且深层目录里通常是附件、备份，不该进知识库。
     * 排序是为了让入库顺序稳定，便于复现问题。
     */
    private List<Path> scan(Path directory) throws IOException {
        try (Stream<Path> stream = Files.walk(directory, 2)) {
            return stream
                    .filter(Files::isRegularFile)
                    // 过滤掉 .DS_Store、.gitignore、临时文件，否则它们会被当成"不支持的格式"报错
                    .filter(parserRouter::isSupported)
                    .sorted()
                    .toList();
        }
    }

    /**
     * 处理单个文件。
     *
     * <p>注意这里<b>没有</b> @Transactional：事务由方法体内的
     * transactionTemplate.execute 精确控制。
     */
    private IngestResult ingestOne(Path file, IngestRequest request) {
        // 三个参数的默认值策略：显式传了就用传的，没传就按规则推导
        String docKey = firstNonBlank(request.docKey(), defaultDocKey(file));
        String title = firstNonBlank(request.title(), stripExtension(file.getFileName().toString()));
        String accessScope = firstNonBlank(request.accessScope(), properties.defaultAccessScope());

        try {
            // ---------- 幂等第一道闸：内容指纹 ----------
            // 注意这一步在解析之前。重复入库一份 200 页 PDF，
            // 这一步能省掉整份的解析 + 上千次 embedding 调用
            String checksum = Checksums.sha256(file);

            var latest = documentRepository.findLatest(docKey);

            // 两个条件必须同时成立：
            //   ① 内容摘要相同（文件没改过）
            //   ② 切片数 > 0（上次确实成功写进去了）
            // 只看 ① 是有 bug 的：如果上次解析完、写主表成功、
            // 但写切片时崩了，摘要已经存在而切片是空的，
            // 只看摘要会误判为"已入库"而跳过，这份文档就永远进不去了
            if (latest.isPresent() && checksum.equals(latest.get().checksum())) {
                long existing = chunkRepository.countByDocId(latest.get().id());
                if (existing > 0) {
                    log.info("跳过（内容未变）: {} -> docKey={}, version={}",
                            file.getFileName(), docKey, latest.get().version());
                    return IngestResult.skipped(latest.get().id(), docKey, latest.get().title(),
                            latest.get().version(), (int) existing, file.toString());
                }
            }

            // ---------- E：解析 ----------
            List<RawSection> sections = parserRouter.route(file).parse(file);

            if (sections.isEmpty()) {
                // 这个报错要写清楚"为什么空"和"该怎么办"，
                // 因为最常见的场景就是用户拿了一份扫描版 PDF，看到"空"完全不知道该干嘛
                throw new IllegalStateException(
                        "解析后没有取到任何文字。若为扫描版 PDF，需要先做 OCR——"
                                + "图像层没有文字，任何解析器都读不出来");
            }

            // ---------- T：切块 + 向量化 ----------
            List<Chunk> chunks = splitter.split(sections);
            if (chunks.isEmpty()) {
                throw new IllegalStateException("切块结果为空，请检查 chunkSize 配置");
            }

            // 只把正文拿去算向量。不能把 pageNo/section 拼进文本——
            // 那些是元数据，混进正文会污染语义向量
            List<float[]> vectors = embeddingService.embedAll(
                    chunks.stream().map(Chunk::content).toList());

            // ---------- L：落库（单份文档一个事务）----------
            // 版本号单调递增：有新内容就 +1，旧版本保留可追溯
            int version = latest.map(row -> row.version() + 1).orElse(1);
            int finalVersion = version;

            Long docId = transactionTemplate.execute(status -> {
                // 防御性清理，理论上不会命中（版本号是新的）
                documentRepository.deleteByDocKeyAndVersion(docKey, finalVersion);

                long id = documentRepository.insert(docKey, title, file.toString(),
                        finalVersion, accessScope, checksum);

                // 主表和切片表在同一个事务里：
                // 任何一步失败都整体回滚，不会出现"有文档记录但没切片"的半成品
                chunkRepository.batchInsert(id, chunks, vectors);
                return id;
            });

            log.info("入库完成: {} -> docKey={}, version={}, chunks={}",
                    file.getFileName(), docKey, version, chunks.size());

            return IngestResult.created(docId == null ? -1 : docId, docKey, title,
                    version, chunks.size(), file.toString());

        } catch (IOException e) {
            // 读文件失败和解析失败要分开报：前者是路径/权限问题，后者是文件内容问题，
            // 混在一起会让人查错方向
            throw new IllegalStateException("读取文件失败: " + file, e);
        }
    }

    /**
     * 默认 docKey = 文件名去扩展名、转小写、空白转下划线。
     *
     * <p><b>为什么要转小写：</b>
     * Windows 文件名大小写不敏感，"员工手册.PDF" 和 "员工手册.pdf" 是同一个文件，
     * 但作为字符串是不同的 doc_key，会导致同一份文件入库两次。
     * 统一转小写，从源头消除这类重复。
     */
    private String defaultDocKey(Path file) {
        String name = stripExtension(file.getFileName().toString());
        return name.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
    }

    private String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        // dot > 0 而不是 dot >= 0：".gitignore" 这种隐藏文件不应该被剥成 ""
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private String firstNonBlank(String first, String fallback) {
        return (first == null || first.isBlank()) ? fallback : first.trim();
    }
}
