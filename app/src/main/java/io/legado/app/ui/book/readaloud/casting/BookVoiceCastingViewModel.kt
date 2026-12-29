package io.legado.app.ui.book.readaloud.casting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.R
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.domain.gateway.BookKnowledgeGateway
import io.legado.app.domain.gateway.ReadAloudVoiceGateway
import io.legado.app.domain.gateway.ReadStyleGateway
import io.legado.app.domain.model.readaloud.BookVoiceBinding
import io.legado.app.domain.model.readaloud.ReadAloudVoice
import io.legado.app.domain.model.readaloud.VoiceTraits
import io.legado.app.help.readaloud.cast.BookCastStore
import io.legado.app.help.readaloud.cast.VoicePoolStore
import io.legado.app.ui.book.knowledge.deleteCharacterAvatar
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx

class BookVoiceCastingViewModel(
    private val bookUrl: String,
    private val bookKnowledgeGateway: BookKnowledgeGateway,
    private val voiceGateway: ReadAloudVoiceGateway,
    /** 只为拿排版配置名列表：角色气泡弹层里「应用排版」那一节与高亮规则用同一份候选。 */
    private val styleGateway: ReadStyleGateway,
) : ViewModel() {

    private val _uiState = MutableStateFlow(BookVoiceCastingUiState(bookUrl = bookUrl))
    val uiState = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<BookVoiceCastingEffect>(extraBufferCapacity = 8)
    val effects = _effects.asSharedFlow()

    private var profiles: List<BookCharacterProfile> = emptyList()
    private var castRows: Map<String, BookCastStore.BookCharacterRow> = emptyMap()
    /** 只有角色行、没有可用档案的那批：见 [castingSources]。 */
    private var orphanRows: List<BookCastStore.BookCharacterRow> = emptyList()
    private var voices: List<ReadAloudVoice> = emptyList()
    private var bindings: List<BookVoiceBinding> = emptyList()

    /** 音色 → 引擎显示名，进页面/刷新时取一次，给旁白的音色候选当副标题。 */
    private var engineNames: Map<String, String> = emptyMap()
    private var loadJob: Job? = null

    init {
        load()
    }

    fun onIntent(intent: BookVoiceCastingIntent) {
        when (intent) {
            BookVoiceCastingIntent.Refresh -> load()
            is BookVoiceCastingIntent.SetNarratorVoice -> setNarratorVoice(intent.voiceId)
            is BookVoiceCastingIntent.SaveCharacterOrder -> saveCharacterOrder(intent.characterIds)
            is BookVoiceCastingIntent.SetAvatar -> setAvatar(intent.characterId, intent.avatarUri)
            BookVoiceCastingIntent.AutoMatchByName -> autoMatchVoicesByName()
            BookVoiceCastingIntent.AutoAssignByTraits -> autoAssignVoicesByTraits()
        }
    }

    /**
     * 按角色名把同名音色绑定到角色。克隆音色包（HTTP TTS speakersJson）里的音色名就是角色名时，
     * 导入后点一下就能全部配好；已经手动锁定的绑定只有音色 id 相同才跳过，避免覆盖用户的选择。
     */
    private fun autoMatchVoicesByName() {
        viewModelScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val usable = voices.filter { it.available && it.enabled && !it.excluded }
                    val now = System.currentTimeMillis()
                    var matched = 0
                    profiles.forEach { profile ->
                        val name = profile.name.trim()
                        if (name.length < 2) return@forEach
                        val voice = usable.firstOrNull { it.displayName.trim() == name }
                            ?: usable.firstOrNull {
                                it.displayName.trim().startsWith(name) || it.speakerId.trim() == name
                            }
                            ?: return@forEach
                        val row = castRows[profile.id]?.takeIf { it.name == profile.name }
                            ?: castRows.values.firstOrNull { it.name == profile.name }
                        val subjects = listOfNotNull(profile.id, row?.id).distinct()
                        subjects.forEach { sid ->
                            val existing = bindings.firstOrNull {
                                it.subjectType == BookVoiceBinding.SUBJECT_CHARACTER && it.subjectId == sid
                            }
                            if (existing?.voiceId == voice.id && existing.locked) return@forEach
                            voiceGateway.upsertBinding(
                                BookVoiceBinding(
                                    bookUrl = bookUrl,
                                    subjectType = BookVoiceBinding.SUBJECT_CHARACTER,
                                    subjectId = sid,
                                    voiceId = voice.id,
                                    locked = true,
                                    source = BookVoiceBinding.SOURCE_USER,
                                    confidence = 1f,
                                    createdAt = existing?.createdAt ?: now,
                                    updatedAt = now,
                                )
                            )
                        }
                        if (row != null && row.voiceId != voice.id) {
                            runCatching {
                                BookCastStore.updateCharacter(
                                    bookUrl = bookUrl,
                                    characterId = row.id,
                                    name = row.name,
                                    poolLabel = row.poolLabel,
                                    voiceId = voice.id,
                                    voiceEffect = row.voiceEffect,
                                )
                            }
                        }
                        matched++
                    }
                    matched
                }
                _effects.tryEmit(
                    BookVoiceCastingEffect.ShowToast(
                        if (count == 0) "没有找到与角色同名的音色" else "已为 $count 个角色匹配同名音色"
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showSaveError(e)
            }
        }
    }

    /**
     * 按特质自动分配：角色档案的性别/年龄段（声音池）与性格标签 → 音色池里的音色 + 音色 traits。
     *
     * 选池顺序：角色档案已填的声音池 → 年龄枚举 + 性别推出的池 → 按角色档次（男女主/男女配）
     * 的兜底池；性格标签命中音色 traits 的优先，同级取本书用得最少的那个。
     * 用户锁定的绑定不覆盖；没有旁白绑定时顺带把 traits 为旁白（或名为「旁白」）的音色绑上。
     */
    private fun autoAssignVoicesByTraits() {
        viewModelScope.launch {
            try {
                val message = withContext(Dispatchers.IO) { autoAssignByTraitsBlocking() }
                _effects.tryEmit(BookVoiceCastingEffect.ShowToast(message))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showSaveError(e)
            }
        }
    }

    private suspend fun autoAssignByTraitsBlocking(): String {
        val usable = voices.filter { it.available && it.enabled && !it.excluded }
        if (usable.isEmpty()) return "没有可用音色，请先导入克隆音色包或配置朗读音色"
        val usableById = usable.associateBy(ReadAloudVoice::id)
        val voicePoolCache = HashMap<String, List<ReadAloudVoice>>()
        suspend fun poolVoices(poolName: String): List<ReadAloudVoice> =
            voicePoolCache.getOrPut(poolName) {
                VoicePoolStore.enabledVoiceIdsOfPool(poolName)
                    .mapNotNull(usableById::get)
            }
        val bindingsByKey = bindings.associateBy { it.subjectType to it.subjectId }.toMutableMap()
        val usage = bindings
            .filter { it.subjectType == BookVoiceBinding.SUBJECT_CHARACTER && it.voiceId.isNotBlank() }
            .groupingBy { it.voiceId }
            .eachCount()
            .toMutableMap()
        val now = System.currentTimeMillis()
        var matched = 0
        var kept = 0
        var locked = 0
        var noPool = 0
        var narratorAssigned = false

        // 旁白：没有绑定（或绑的音色已失效且未锁定）时按 traits / 名字找
        val narratorKey = BookVoiceBinding.SUBJECT_NARRATOR to BookVoiceBinding.SUBJECT_NARRATOR
        val narratorExisting = bindingsByKey[narratorKey]
        val narratorVoice = usable
            .filter {
                val traits = VoiceTraits.parse(VoiceTraits.fromJson(it.traitsJson), "${it.displayName} ${it.speakerId}")
                traits.narrator || it.displayName.trim() == "旁白" || it.speakerId in setOf("narr", "narrator")
            }
            .sortedBy { it.displayName }
            .firstOrNull()
        if (narratorVoice != null && narratorExisting?.locked != true &&
            narratorExisting?.voiceId != narratorVoice.id
        ) {
            val updated = BookVoiceBinding(
                bookUrl = bookUrl,
                subjectType = BookVoiceBinding.SUBJECT_NARRATOR,
                subjectId = BookVoiceBinding.SUBJECT_NARRATOR,
                voiceId = narratorVoice.id,
                locked = false,
                source = BookVoiceBinding.SOURCE_AUTO,
                confidence = 0.9f,
                createdAt = narratorExisting?.createdAt ?: now,
                updatedAt = now,
            )
            voiceGateway.upsertBinding(updated)
            bindingsByKey[narratorKey] = updated
            usage[narratorVoice.id] = (usage[narratorVoice.id] ?: 0) + 1
            narratorAssigned = true
        }

        for (profile in profiles) {
            val row = castRows[profile.id]?.takeIf { it.name == profile.name }
                ?: castRows.values.firstOrNull { it.name == profile.name }
            val subjects = listOfNotNull(profile.id, row?.id).distinct()
            val existing = subjects.firstNotNullOfOrNull { sid ->
                bindingsByKey[BookVoiceBinding.SUBJECT_CHARACTER to sid]
            }
            if (existing?.locked == true && existing.voiceId in usableById) {
                locked++
                continue
            }
            val explicitPool = VoicePoolStore.poolNameOrEmpty(profile.voiceAgeBand)
            val gender = resolvedGender(profile)
            val candidatesPools = buildList {
                if (explicitPool.isNotEmpty()) add(explicitPool)
                if (gender != null) {
                    val age = profile.voiceAgeBand
                        .takeIf { it in BookCharacterProfile.ALL_VOICE_AGE_BANDS && it != BookCharacterProfile.VOICE_AGE_UNKNOWN }
                    if (age != null) {
                        VoiceTraits.poolNameFor(gender, age).takeIf { it.isNotEmpty() }?.let(::add)
                    }
                    addAll(VoiceTraits.fallbackPoolOrder(gender, profile.role))
                }
            }.distinct()
            val poolVoices = candidatesPools.firstNotNullOfOrNull { name ->
                poolVoices(name).takeIf { it.isNotEmpty() }
            }
            if (poolVoices == null) {
                noPool++
                continue
            }
            // 已经配好且音色仍在该池里：保持不动（重复点不轮换用户刚看到的分配）
            val current = existing?.voiceId?.let(usableById::get)
            if (current != null && poolVoices.any { it.id == current.id }) {
                kept++
                continue
            }
            // 性格/标签关键词命中 traits 的优先；没人命中就整池里挑
            val charText = profile.personality + " " + profile.tagsJson
            val keywordHits = poolVoices.filter { voice ->
                VoiceTraits.matchesKeywords(VoiceTraits.fromJson(voice.traitsJson), charText)
            }
            val shortlist = keywordHits.ifEmpty { poolVoices }
            val least = shortlist.minOf { usage[it.id] ?: 0 }
            val voice = shortlist
                .filter { (usage[it.id] ?: 0) == least }
                .sortedBy { it.displayName }
                .first()
            subjects.forEach { sid ->
                val key = BookVoiceBinding.SUBJECT_CHARACTER to sid
                val old = bindingsByKey[key]
                if (old?.voiceId == voice.id && old.locked) return@forEach
                val updated = BookVoiceBinding(
                    bookUrl = bookUrl,
                    subjectType = BookVoiceBinding.SUBJECT_CHARACTER,
                    subjectId = sid,
                    voiceId = voice.id,
                    locked = false,
                    source = BookVoiceBinding.SOURCE_AUTO,
                    confidence = 0.8f,
                    createdAt = old?.createdAt ?: now,
                    updatedAt = now,
                )
                voiceGateway.upsertBinding(updated)
                bindingsByKey[key] = updated
            }
            if (row != null && row.voiceId != voice.id) {
                runCatching {
                    BookCastStore.updateCharacter(
                        bookUrl = bookUrl,
                        characterId = row.id,
                        name = row.name,
                        poolLabel = row.poolLabel,
                        voiceId = voice.id,
                        voiceEffect = row.voiceEffect,
                    )
                }
            }
            usage[voice.id] = (usage[voice.id] ?: 0) + 1
            matched++
        }
        return buildString {
            if (matched == 0 && !narratorAssigned) {
                append(
                    when {
                        kept > 0 -> "已按特质配好 $kept 个角色，无需调整"
                        noPool > 0 -> "没有可用声音池匹配这 $noPool 个角色"
                        else -> "没有可自动分配的角色或音色"
                    }
                )
            } else {
                append("已按特质为 $matched 个角色分配音色")
                if (narratorAssigned) append("，旁白已绑定")
                if (kept > 0) append("，$kept 个保持不变")
            }
            if (locked > 0) append("，跳过 $locked 个已锁定")
        }
    }

    private fun resolvedGender(profile: BookCharacterProfile): String? = when (profile.voiceGender) {
        BookCharacterProfile.VOICE_GENDER_MALE,
        BookCharacterProfile.VOICE_GENDER_FEMALE -> profile.voiceGender

        else -> when (profile.role) {
            BookCharacterProfile.ROLE_MALE_LEAD,
            BookCharacterProfile.ROLE_MALE_SUPPORTING -> BookCharacterProfile.VOICE_GENDER_MALE

            BookCharacterProfile.ROLE_FEMALE_LEAD,
            BookCharacterProfile.ROLE_FEMALE_SUPPORTING -> BookCharacterProfile.VOICE_GENDER_FEMALE

            else -> null
        }
    }

    private fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val (liveProfiles, castRowsById) = withContext(Dispatchers.IO) {
                    // 人物档案与配音角色是同一批人：rowsForBook 会双向补齐缺的那一边
                    // （只有档案的补成角色、只有角色的补出档案），所以先跑它再读列表，
                    // 否则老角色会在这页显示成「还没有人物档案」。
                    val rows = BookCastStore.rowsForBook(bookUrl).associateBy { it.id }
                    engineNames = VoicePoolStore.voiceEngineNames()
                    // 取满 500（与 prune/ensure 那几处同一口径）：DAO 是 `order by updatedAt desc
                    // limit :limit`，要的少了就把最久没动过的角色静默截掉，而每分配一章都可能多建几条。
                    bookKnowledgeGateway.getCharacterProfiles(bookUrl, 500)
                        .filter { it.status == BookCharacterProfile.STATUS_ACTIVE } to rows
                }
                profiles = liveProfiles
                castRows = castRowsById
                orphanRows = castingSources(liveProfiles, castRowsById).second
                combine(
                    voiceGateway.observeVoices(),
                    voiceGateway.observeBindings(bookUrl),
                ) { latestVoices, latestBindings -> latestVoices to latestBindings }
                    .collect { (latestVoices, latestBindings) ->
                        voices = latestVoices
                        bindings = latestBindings
                        publishState()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update { it.copy(isLoading = false) }
                _effects.tryEmit(
                    BookVoiceCastingEffect.ShowToast(
                        e.localizedMessage ?: appCtx.getString(R.string.load_failed)
                    )
                )
            }
        }
    }

    private fun publishState() {
        val voicesById = voices.associateBy(ReadAloudVoice::id)
        val bindingsBySubject = bindings.associateBy { it.subjectType to it.subjectId }
        // 只列旁白：不列「未知男/未知女/未知」三条兜底行——旁白这里只需要选一个音色
        val specialItems = listOf(
            specialItem(BookVoiceBinding.SUBJECT_NARRATOR, CastingSubjectKind.Narrator),
        )
        val characterItems = (
            profiles.map { profile -> castingItem(profile, castRows[profile.id]) } +
                orphanRows.map { row -> castingItem(null, row) }
            ).sortedWith(
            // 拖过排序的（sortOrder > 0）就按用户排的那份走；没排过的排在后面，
            // 其中男女主 / 男女配默认置顶（角色档次 ordinal 小的在前），再按台词数、名字。
            compareBy<VoiceCastingItemUi> { if (it.sortOrder > 0) it.sortOrder else Int.MAX_VALUE }
                .thenBy { castRoleTierOf(it.role).ordinal }
                .thenByDescending { it.lineCount }
                .thenBy { it.name }
        )
        val items = (specialItems + characterItems).map { item ->
            val binding = bindingsBySubject[item.subjectType to item.subjectId]
            val voice = binding?.voiceId?.let(voicesById::get)
            item.copy(
                hasBinding = binding != null,
                voiceId = binding?.voiceId.orEmpty(),
                voiceName = voice?.displayName.orEmpty(),
                voiceAvailable = voice?.let { it.available && it.enabled } == true,
            )
        }
        val voiceOptions = voices.map { voice ->
            VoiceOptionUi(
                id = voice.id,
                name = voice.displayName,
                engineType = voice.engineType,
                engineName = engineNames[voice.id] ?: voice.engineId,
                selectable = voice.available && voice.enabled,
            )
        }.sortedWith(
            compareByDescending<VoiceOptionUi> { it.selectable }
                .thenBy { it.engineType }
                .thenBy { it.name.lowercase() }
        )
        _uiState.update {
            it.copy(
                isLoading = false,
                items = items.toImmutableList(),
                voices = voiceOptions.toImmutableList(),
                configNames = styleGateway.currentState.items
                    .map { config -> config.name }
                    .filter { it.isNotBlank() }
                    .toImmutableList(),
            )
        }
    }

    private fun specialItem(subject: String, kind: CastingSubjectKind) = VoiceCastingItemUi(
        subjectType = subject,
        subjectId = subject,
        kind = kind,
        name = "",
    )

    /**
     * 一张角色卡。[profile] 为空 = 这个人只有配音角色行（档案被停用/删掉，或两套 id 对不上），
     * 池、音色、变声、气泡都以角色行为准——那本来就是配音侧的权威值。
     */
    private fun castingItem(
        profile: BookCharacterProfile?,
        row: BookCastStore.BookCharacterRow?,
    ): VoiceCastingItemUi {
        val role = profile?.role.orEmpty()
        return VoiceCastingItemUi(
            subjectType = BookVoiceBinding.SUBJECT_CHARACTER,
            subjectId = profile?.id ?: row?.id.orEmpty(),
            kind = CastingSubjectKind.Character,
            name = row?.name ?: profile?.name.orEmpty(),
            // 档案的 role 存的是 male_lead 这类英文键，直接显示就成了英文；
            // 这里翻成中文名，未知值原样保留以便暴露新增取值
            description = castRoleLabelRes(role)?.let(appCtx::getString) ?: role,
            role = role,
            avatarUri = profile?.avatarUri,
            poolLabel = row?.poolLabel ?: VoicePoolStore.poolNameOrEmpty(profile?.voiceAgeBand),
            voiceEffect = row?.voiceEffect.orEmpty(),
            chapterCount = row?.chapterCount ?: 0,
            lineCount = row?.lineCount ?: 0,
            sortOrder = row?.sortOrder ?: 0,
            bubbleRuleJson = row?.bubbleRuleJson.orEmpty(),
        )
    }

    /**
     * 旁白的音色绑定。旁白不是角色，没有名字/声音池/变声器可存，只有这一条绑定：
     * 空 voiceId 就是删掉绑定，朗读侧回落到朗读引擎自己的默认发音人。
     */
    private fun setNarratorVoice(voiceId: String) {
        val subject = BookVoiceBinding.SUBJECT_NARRATOR
        val binding = bindings.firstOrNull {
            it.subjectType == subject && it.subjectId == subject
        }
        if (voiceId.isBlank()) {
            val doomed = binding ?: return
            viewModelScope.launch {
                try {
                    voiceGateway.deleteBinding(doomed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    showSaveError(e)
                }
            }
            return
        }
        val voice = voices.firstOrNull { it.id == voiceId && it.available && it.enabled } ?: return
        viewModelScope.launch {
            try {
                voiceGateway.upsertBinding(
                    BookVoiceBinding(
                        bookUrl = bookUrl,
                        subjectType = subject,
                        subjectId = subject,
                        voiceId = voice.id,
                        locked = true,
                        source = BookVoiceBinding.SOURCE_USER,
                        confidence = 1f,
                        createdAt = binding?.createdAt ?: System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showSaveError(e)
            }
        }
    }

    private fun saveCharacterOrder(characterIds: List<String>) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    BookCastStore.saveCharacterOrder(bookUrl, characterIds)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showSaveError(e)
            }
        }
    }

    /**
     * 卡片菜单里换头像：只改档案上那一列，其余字段原样写回。
     *
     * 换下来的那份是本地图就删掉（已经没人引用它了）；正文胶囊上那张图是分页时
     * 定下来的地址，不重排一次就还是旧头像。
     */
    private fun setAvatar(characterId: String, avatarUri: String) {
        val profile = profiles.firstOrNull { it.id == characterId } ?: return
        val updated = profile.copy(avatarUri = avatarUri.trim().takeIf { it.isNotBlank() })
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    bookKnowledgeGateway.upsertCharacterProfile(updated)
                    if (profile.avatarUri != updated.avatarUri) {
                        deleteCharacterAvatar(appCtx, profile.avatarUri)
                    }
                    BookCastStore.reloadReaderChapter(bookUrl)
                }
                profiles = profiles.map { if (it.id == updated.id) updated else it }
                publishState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showSaveError(e)
            }
        }
    }

    private fun showSaveError(error: Throwable) {
        _effects.tryEmit(
            BookVoiceCastingEffect.ShowToast(
                error.localizedMessage ?: appCtx.getString(R.string.save_error)
            )
        )
    }
}

/**
 * 这一页列的是谁：档案与配音角色是同一批人，但列表**只按档案**长出来的话，
 * 角色行还活着、档案却不在（被自动清理停用、被删、两套 id 对不上、读档案被条数截断）
 * 就会让人从配音页凭空消失，而正文胶囊列表照旧找他得到。
 * 所以补一遍只有角色行的那批：以角色行为准列出来，池与音色本来就存在那一侧。
 */
internal fun castingSources(
    activeProfiles: List<BookCharacterProfile>,
    rowsById: Map<String, BookCastStore.BookCharacterRow>,
): Pair<List<BookCharacterProfile>, List<BookCastStore.BookCharacterRow>> {
    val profileIds = activeProfiles.mapTo(HashSet()) { it.id }
    return activeProfiles to rowsById.values.filterNot { it.id in profileIds }
}
