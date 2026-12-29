package io.legado.app.domain.usecase

import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.repository.HttpTtsRepository
import io.legado.app.domain.gateway.ReadAloudVoiceGateway
import io.legado.app.domain.model.readaloud.HttpTtsCatalogDraft
import io.legado.app.domain.model.readaloud.HttpTtsEmotionDraft
import io.legado.app.domain.model.readaloud.HttpTtsSpeakerDraft
import io.legado.app.domain.model.readaloud.ReadAloudVoice
import io.legado.app.domain.model.readaloud.VoiceTraits
import io.legado.app.help.readaloud.cast.VoicePoolStore
import io.legado.app.help.readaloud.speech.HttpTtsCatalogParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 克隆音色包导入（HTTP TTS 源 JSON，含 `speakersJson`，如 `md3_http_tts_示例.json`）。
 *
 * 与「在线朗读」页的普通导入不同：这里除了把源与发言人目录写进 `httpTTS` /
 * `read_aloud_voices`，还会按每个音色的 traits（`speakersJson` 里的 `tags` / `traits`，
 * 如 `["男","青年","沉稳"]`）自动归入对应的默认声音池（男青年 / 女青年 / 男性老年…），
 * 这样角色档案的 `voiceAgeBand`（存的就是池名）与配音页自动选音立刻能用上这些克隆音色；
 * 没有 traits 的普通 HTTP 源仍可用「在线朗读」页原入口导入，行为不变。
 *
 * 幂等：同名 HTTP 源复用已有 id（不重复建引擎），音色按 engineType+engineId+speakerId
 * 的固定 id 对账，池成员按并集追加，同一份包导两次不会翻倍。
 */
class ImportCloneVoicePackUseCase(
    private val httpTtsRepository: HttpTtsRepository,
    private val voiceGateway: ReadAloudVoiceGateway,
) {

    data class Speaker(
        val speakerName: String,
        val toneID: String,
        val tags: List<String>,
        val traits: VoiceTraits.Profile,
    )

    data class Source(
        val source: HttpTTS,
        val speakers: List<Speaker>,
        val emotions: List<HttpTtsEmotionDraft>,
    )

    data class PoolCount(val name: String, val count: Int)

    data class Preview(
        val sources: List<Source>,
        val engineCount: Int,
        val voiceCount: Int,
        val narratorCount: Int,
        val untaggedCount: Int,
        val poolCounts: List<PoolCount>,
    ) {
        val isEmpty: Boolean get() = voiceCount == 0
    }

    data class Result(
        val engineCount: Int,
        val voiceCount: Int,
        val poolCounts: List<PoolCount>,
        val narratorCount: Int,
        val untaggedCount: Int,
    )

    /** 解析文件：只读不写库，给确认对话框展示「导多少音色、各进哪个池」。 */
    suspend fun preview(text: String): Preview = withContext(Dispatchers.IO) {
        val trimmed = text.trim().removePrefix("\uFEFF")
        require(trimmed.startsWith("[") || trimmed.startsWith("{")) { "bad json" }
        val parsed: List<HttpTTS>
        val drafts: List<HttpTtsCatalogDraft>
        if (trimmed.startsWith("[")) {
            parsed = HttpTTS.fromJsonArray(trimmed).getOrThrow()
            drafts = HttpTtsCatalogParser.parseList(trimmed)
        } else {
            parsed = listOf(HttpTTS.fromJson(trimmed).getOrThrow())
            drafts = listOf(HttpTtsCatalogParser.parse(trimmed))
        }
        // 源文件通常不带 id：同一毫秒解析出来的多个源会撞 id，这里按出现顺序拉开
        val usedIds = HashSet<Long>()
        val sources = ArrayList<Source>()
        parsed.forEachIndexed { index, raw ->
            var source = raw
            while (!usedIds.add(source.id)) {
                source = source.copy(id = source.id + 1)
            }
            val draft = drafts.getOrElse(index) { HttpTtsCatalogDraft() }
            if (draft.speakers.isEmpty()) return@forEachIndexed
            val speakers = draft.speakers.map { speaker ->
                Speaker(
                    speakerName = speaker.speakerName,
                    toneID = speaker.toneID,
                    tags = speaker.tags,
                    traits = VoiceTraits.parse(
                        tags = speaker.tags,
                        identity = "${speaker.speakerName} ${speaker.toneID}",
                    ),
                )
            }
            sources += Source(source, speakers, draft.emotions)
        }
        require(sources.isNotEmpty()) { "no speakers" }
        val all = sources.flatMap { it.speakers }
        Preview(
            sources = sources,
            engineCount = sources.size,
            voiceCount = all.size,
            narratorCount = all.count { it.traits.narrator },
            untaggedCount = all.count { it.traits.poolName.isEmpty() && !it.traits.narrator },
            poolCounts = all.filter { it.traits.poolName.isNotEmpty() }
                .groupingBy { it.traits.poolName }
                .eachCount()
                .map { PoolCount(it.key, it.value) }
                .sortedWith(compareByDescending<PoolCount> { it.count }.thenBy { it.name }),
        )
    }

    /** 落库：引擎 + 目录 + 按 traits 归池。同名引擎复用已有 id，重复导入不翻倍。 */
    suspend fun apply(preview: Preview): Result = withContext(Dispatchers.IO) {
        VoicePoolStore.ensureGroups()
        val existing = httpTtsRepository.getAll()
        var engines = 0
        var voices = 0
        var narrator = 0
        var untagged = 0
        val poolCount = LinkedHashMap<String, Int>()
        for (src in preview.sources) {
            val raw = src.source
            val match = existing.firstOrNull { it.name == raw.name }
            val now = System.currentTimeMillis()
            val toSave = raw.copy(id = match?.id ?: raw.id, lastUpdateTime = now)
            val draft = HttpTtsCatalogDraft(
                speakers = src.speakers.map {
                    HttpTtsSpeakerDraft(it.speakerName, it.toneID, it.tags)
                },
                emotions = src.emotions,
            )
            httpTtsRepository.importWithCatalogs(listOf(toSave to draft))
            engines++
            val engineId = toSave.id.toString()
            val bySpeaker = voiceGateway.getVoices()
                .filter { it.engineType == ReadAloudVoice.ENGINE_HTTP && it.engineId == engineId }
                .associateBy { it.speakerId }
            for (speaker in src.speakers) {
                voices++
                if (speaker.traits.narrator) narrator++
                val poolName = speaker.traits.poolName
                if (poolName.isEmpty()) {
                    if (!speaker.traits.narrator) untagged++
                    continue
                }
                val voice = bySpeaker[speaker.toneID] ?: continue
                ensurePoolMember(poolName, voice.id)
                poolCount[poolName] = (poolCount[poolName] ?: 0) + 1
            }
        }
        Result(
            engineCount = engines,
            voiceCount = voices,
            poolCounts = poolCount.map { PoolCount(it.key, it.value) }
                .sortedWith(compareByDescending<PoolCount> { it.count }.thenBy { it.name }),
            narratorCount = narrator,
            untaggedCount = untagged,
        )
    }

    /** 池同名复用（大概率命中默认池 男青年/女青年…），没有才在「克隆音色」组下新建。 */
    private suspend fun ensurePoolMember(poolName: String, voiceId: String) {
        val pool = VoicePoolStore.listPools().firstOrNull { it.name == poolName } ?: run {
            val groupId = cloneGroupId()
            VoicePoolStore.createPool(poolName, groupId)
            VoicePoolStore.listPools().firstOrNull { it.name == poolName } ?: return
        }
        VoicePoolStore.addMembers(pool.id, setOf(voiceId))
    }

    private suspend fun cloneGroupId(): String {
        VoicePoolStore.listGroups()
            .firstOrNull { it.parentId.isEmpty() && it.name == CLONE_GROUP_NAME }
            ?.let { return it.id }
        VoicePoolStore.createGroup(CLONE_GROUP_NAME, "")
        return VoicePoolStore.listGroups()
            .firstOrNull { it.parentId.isEmpty() && it.name == CLONE_GROUP_NAME }
            ?.id.orEmpty()
    }

    companion object {
        /** 默认池都被删光时新建的池挂在这个分组下。 */
        const val CLONE_GROUP_NAME = "克隆音色"
    }
}
