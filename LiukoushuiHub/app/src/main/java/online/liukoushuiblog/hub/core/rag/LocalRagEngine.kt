package online.liukoushuiblog.hub.core.rag

import kotlinx.coroutines.flow.first
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.RagIndexDao
import online.liukoushuiblog.hub.core.database.RagIndexEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

data class RagSearchHit(
    val sourceType: String,
    val sourceId: String,
    val title: String,
    val snippet: String,
    val score: Float
)

/**
 * 端侧混合检索 RAG 引擎（Room rag_index 持久化）：
 * - 基于本地 64 维 L2 归一化哈希字符特征向量 + 关键词匹配的混合检索；
 * - 对 Memos 日记、VanBlog 文章与 Vikunja做增量分块索引；
 * - 零外部向量库原生崩溃风险，完全支持离线即时召回与分享剪藏入库。
 */
@Singleton
class LocalRagEngine @Inject constructor(
    private val ragIndexDao: RagIndexDao,
    private val memoDao: MemoDao,
    private val blogPostDao: BlogPostDao,
    private val todoDao: TodoDao
) {

    suspend fun syncIncremental(maxEntitiesPerType: Int = 120): Int {
        val now = System.currentTimeMillis()
        val chunks = mutableListOf<RagIndexEntity>()

        val memos = memoDao.getAllMemos().first().take(maxEntitiesPerType)
        val memoChunksBySource = linkedMapOf<String, List<RagIndexEntity>>()
        memos.forEach { memo ->
            val raw = memo.content.trim()
            if (raw.isNotBlank()) {
                val snippetTitle = raw.lineSequence().firstOrNull()?.take(36) ?: "随手日记"
                val built = chunkEntity("memo", memo.name, snippetTitle, raw, now)
                memoChunksBySource[memo.name] = built
                chunks.addAll(built)
            }
        }
        cleanupStaleChunks("memo", memoChunksBySource, removeMissingSources = memos.size < maxEntitiesPerType)

        val blogs = blogPostDao.getAllPosts().take(maxEntitiesPerType)
        val blogChunksBySource = linkedMapOf<String, List<RagIndexEntity>>()
        blogs.forEach { post ->
            val body = listOfNotNull(post.title, post.excerpt, post.publishTime)
                .filter { it.isNotBlank() }
                .joinToString("\n")
            if (body.isNotBlank()) {
                val built = chunkEntity("blog", post.id, post.title, body, now)
                blogChunksBySource[post.id] = built
                chunks.addAll(built)
            }
        }
        cleanupStaleChunks("blog", blogChunksBySource, removeMissingSources = blogs.size < maxEntitiesPerType)

        val todos = todoDao.getAllTodos().take(maxEntitiesPerType)
        val todoChunksBySource = linkedMapOf<String, List<RagIndexEntity>>()
        todos.forEach { todo ->
            val body = listOfNotNull(todo.title, todo.description.takeIf { it.isNotBlank() }, todo.dueDate?.let { "截止 $it" })
                .joinToString(" · ")
            if (body.isNotBlank()) {
                val sid = todo.id.toString()
                val built = chunkEntity("todo", sid, todo.title, body, now)
                todoChunksBySource[sid] = built
                chunks.addAll(built)
            }
        }
        cleanupStaleChunks("todo", todoChunksBySource, removeMissingSources = todos.size < maxEntitiesPerType)

        if (chunks.isNotEmpty()) {
            ragIndexDao.upsertAll(chunks)
        }
        return chunks.size
    }

    private suspend fun cleanupStaleChunks(
        sourceType: String,
        latestBySource: Map<String, List<RagIndexEntity>>,
        removeMissingSources: Boolean
    ) {
        val existing = ragIndexDao.getBySourceType(sourceType)
        if (existing.isEmpty()) return
        val existingBySource = existing.groupBy { it.sourceId }
        for ((sid, oldChunks) in existingBySource) {
            val latest = latestBySource[sid]
            if (latest == null) {
                if (removeMissingSources) {
                    ragIndexDao.deleteBySource(sourceType, sid)
                }
            } else {
                val newIds = latest.map { it.id }.toSet()
                if (oldChunks.any { it.id !in newIds }) {
                    ragIndexDao.deleteBySource(sourceType, sid)
                }
            }
        }
    }

    suspend fun indexSingleText(
        sourceType: String,
        sourceId: String,
        title: String,
        content: String
    ) {
        val clean = content.trim()
        if (clean.isBlank()) return
        val now = System.currentTimeMillis()
        ragIndexDao.deleteBySource(sourceType, sourceId)
        ragIndexDao.upsertAll(chunkEntity(sourceType, sourceId, title.ifBlank { clean.take(36) }, clean, now))
    }

    suspend fun search(query: String, limit: Int = 4): List<RagSearchHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return emptyList()

        var allChunks = ragIndexDao.getAll(limit = 500)
        if (allChunks.isEmpty()) {
            syncIncremental()
            allChunks = ragIndexDao.getAll(limit = 500)
        }
        if (allChunks.isEmpty()) return emptyList()

        val queryVec = encodeVector(cleanQuery)
        val tokens = tokenize(cleanQuery)
        val lowerQuery = cleanQuery.lowercase()

        return allChunks
            .mapNotNull { entity ->
                val vec = entity.embeddingBlob?.let(::unpackVector)
                val vecScore = if (vec != null && vec.size == queryVec.size) cosineSimilarity(queryVec, vec) else 0f
                val haystack = "${entity.title}\n${entity.chunkText}".lowercase()
                val lexical = computeLexicalScore(lowerQuery, tokens, haystack)
                val combined = (vecScore * 0.45f) + (lexical * 0.55f)
                if (combined < 0.14f && lexical <= 0f) {
                    null
                } else {
                    RagSearchHit(
                        sourceType = entity.sourceType,
                        sourceId = entity.sourceId,
                        title = entity.title,
                        snippet = entity.chunkText.take(220),
                        score = combined
                    )
                }
            }
            .sortedByDescending { it.score }
            .distinctBy { "${it.sourceType}:${it.sourceId}" }
            .take(limit)
    }

    companion object {
        internal const val VECTOR_DIM = 64
        private const val CHUNK_MAX_CHARS = 360

        internal fun chunkEntity(
            sourceType: String,
            sourceId: String,
            title: String,
            rawText: String,
            updatedAt: Long
        ): List<RagIndexEntity> {
            val clean = rawText.trim()
            if (clean.isEmpty()) return emptyList()
            val slices = mutableListOf<String>()
            var idx = 0
            while (idx < clean.length && slices.size < 4) {
                val end = (idx + CHUNK_MAX_CHARS).coerceAtMost(clean.length)
                slices.add(clean.substring(idx, end))
                idx = end
            }
            return slices.mapIndexed { chunkIdx, text ->
                RagIndexEntity(
                    id = "$sourceType:$sourceId:$chunkIdx",
                    sourceType = sourceType,
                    sourceId = sourceId,
                    title = title.take(80),
                    chunkText = text,
                    embeddingBlob = packVector(encodeVector("$title\n$text")),
                    updatedAt = updatedAt
                )
            }
        }

        internal fun encodeVector(text: String): FloatArray {
            val vec = FloatArray(VECTOR_DIM)
            val norm = text.lowercase().trim()
            if (norm.isEmpty()) return vec
            for (i in norm.indices) {
                val c1 = norm[i]
                if (!c1.isWhitespace()) {
                    val idx1 = (c1.code and 0x7FFF) % VECTOR_DIM
                    vec[idx1] += 1.0f
                }
                if (i + 1 < norm.length) {
                    val c2 = norm[i + 1]
                    if (!c1.isWhitespace() && !c2.isWhitespace()) {
                        val bi = ((c1.code * 31) + c2.code) and 0x7FFFFFFF
                        vec[bi % VECTOR_DIM] += 1.5f
                    }
                }
            }
            var sumSq = 0.0f
            for (v in vec) sumSq += v * v
            val mag = sqrt(sumSq)
            if (mag > 1e-6f) {
                for (i in vec.indices) vec[i] /= mag
            }
            return vec
        }

        internal fun packVector(vec: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.BIG_ENDIAN)
            vec.forEach { buf.putFloat(it) }
            return buf.array()
        }

        internal fun unpackVector(bytes: ByteArray): FloatArray? {
            if (bytes.size != VECTOR_DIM * 4) return null
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            return FloatArray(VECTOR_DIM) { buf.getFloat() }
        }

        internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size) return 0f
            var dot = 0f
            for (i in a.indices) dot += a[i] * b[i]
            return dot.coerceIn(0f, 1f)
        }

        private fun tokenize(query: String): List<String> =
            query.lowercase()
                .split(Regex("""[\s,，。、;；:：!?！？/()（）\[\]]+"""))
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()

        private fun computeLexicalScore(lowerQuery: String, tokens: List<String>, haystack: String): Float {
            if (haystack.contains(lowerQuery)) return 1.0f
            if (tokens.isEmpty()) return if (haystack.contains(lowerQuery)) 0.8f else 0f
            val hits = tokens.count { haystack.contains(it) }
            return hits.toFloat() / tokens.size.toFloat()
        }
    }
}
