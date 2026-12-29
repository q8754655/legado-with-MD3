package io.legado.app.domain.model.readaloud

import io.legado.app.utils.GSON

/**
 * 克隆音色包的「特质」解析：把 speakersJson 里每个音色的 `tags` / `traits`
 * （如 `["男","青年","沉稳"]`、`["女","少女","温柔"]`、`["male","young"]`）翻成
 * 声音池与性别/年龄段，供导入时自动归池、配音页按 traits 自动分配。
 *
 * 只做纯字符串归一化，不碰数据库：池名的权威列表与 [io.legado.app.help.readaloud.cast
 * .VoicePoolStore] 的默认池一致，这里用常量对齐（domain 层不反向依赖 help 层）。
 */
object VoiceTraits {

    const val GENDER_MALE = "male"
    const val GENDER_FEMALE = "female"
    const val GENDER_UNKNOWN = "unknown"

    const val AGE_CHILD = "child"
    const val AGE_TEEN = "teen"
    const val AGE_YOUNG_ADULT = "young_adult"
    const val AGE_ADULT = "adult"
    const val AGE_ELDERLY = "elderly"
    const val AGE_UNKNOWN = "unknown"

    /** 默认声音池名（与 VoicePoolStore.DEFAULT_POOLS 同一批，外加两个失配池）。 */
    const val POOL_BOY = "男童"
    const val POOL_MALE_TEEN = "男少年"
    const val POOL_MALE_YOUTH = "男青年"
    const val POOL_MALE_ADULT = "男中年"
    const val POOL_MALE_ELDERLY = "男性老年"
    const val POOL_MALE_FALLBACK = "失配男"
    const val POOL_GIRL = "女童"
    const val POOL_FEMALE_TEEN = "女少女"
    const val POOL_FEMALE_YOUTH = "女青年"
    const val POOL_FEMALE_ADULT = "女中年"
    const val POOL_FEMALE_ELDERLY = "女性老年"
    const val POOL_FEMALE_FALLBACK = "失配女"
    const val POOL_CARTOON = "卡通人物"

    val DEFAULT_POOL_NAMES = listOf(
        POOL_BOY, POOL_MALE_TEEN, POOL_MALE_YOUTH, POOL_MALE_ADULT, POOL_MALE_ELDERLY,
        POOL_MALE_FALLBACK, POOL_GIRL, POOL_FEMALE_TEEN, POOL_FEMALE_YOUTH, POOL_FEMALE_ADULT,
        POOL_FEMALE_ELDERLY, POOL_FEMALE_FALLBACK, POOL_CARTOON,
    )

    /** 池名 → (性别, 年龄段)，解析已有池名标签时反推用。 */
    private val POOL_PROFILE: Map<String, Pair<String, String>> = mapOf(
        POOL_BOY to (GENDER_MALE to AGE_CHILD),
        POOL_MALE_TEEN to (GENDER_MALE to AGE_TEEN),
        POOL_MALE_YOUTH to (GENDER_MALE to AGE_YOUNG_ADULT),
        POOL_MALE_ADULT to (GENDER_MALE to AGE_ADULT),
        POOL_MALE_ELDERLY to (GENDER_MALE to AGE_ELDERLY),
        POOL_MALE_FALLBACK to (GENDER_MALE to AGE_UNKNOWN),
        POOL_GIRL to (GENDER_FEMALE to AGE_CHILD),
        POOL_FEMALE_TEEN to (GENDER_FEMALE to AGE_TEEN),
        POOL_FEMALE_YOUTH to (GENDER_FEMALE to AGE_YOUNG_ADULT),
        POOL_FEMALE_ADULT to (GENDER_FEMALE to AGE_ADULT),
        POOL_FEMALE_ELDERLY to (GENDER_FEMALE to AGE_ELDERLY),
        POOL_FEMALE_FALLBACK to (GENDER_FEMALE to AGE_UNKNOWN),
        POOL_CARTOON to (GENDER_UNKNOWN to AGE_UNKNOWN),
    )

    data class Profile(
        val gender: String = GENDER_UNKNOWN,
        val age: String = AGE_UNKNOWN,
        val narrator: Boolean = false,
        /** 该进的声音池；空串 = 旁白/无法判定性别或年龄段。 */
        val poolName: String = "",
        /** 除掉性别/年龄/旁白/池名之外的标签（性格、身份），用于按 traits 匹配角色。 */
        val keywords: List<String> = emptyList(),
    )

    /**
     * @param identity 音色名/音色 id，用于旁白兜底识别（标签没写旁白时，
     *   名为「旁白」或 toneID 为 narr/narrator 的音色同样当旁白）。
     */
    fun parse(tags: List<String>, identity: String = ""): Profile {
        var gender = GENDER_UNKNOWN
        var age = AGE_UNKNOWN
        var narrator = identity.isNotBlank() && isNarrator(identity.lowercase())
        var directPool = ""
        val keywords = ArrayList<String>()
        for (raw in tags) {
            val token = raw.trim()
            if (token.isEmpty()) continue
            val lower = token.lowercase()
            if (lower in POOL_PROFILE) {
                directPool = lower
                continue
            }
            if (isNarrator(lower)) {
                narrator = true
                continue
            }
            val tokenGender = genderOf(lower)
            val tokenAge = ageOf(lower)
            if (tokenGender != GENDER_UNKNOWN) {
                if (gender == GENDER_UNKNOWN) gender = tokenGender
            }
            if (tokenAge != AGE_UNKNOWN) {
                if (age == AGE_UNKNOWN) age = tokenAge
            }
            if (tokenGender == GENDER_UNKNOWN && tokenAge == AGE_UNKNOWN) {
                keywords += token
            }
        }
        if (directPool.isNotEmpty()) {
            val (poolGender, poolAge) = POOL_PROFILE.getValue(directPool)
            gender = poolGender
            age = poolAge
        }
        val poolName = when {
            directPool.isNotEmpty() -> directPool
            narrator -> ""
            gender == GENDER_UNKNOWN -> ""
            else -> poolNameFor(gender, age)
        }
        return Profile(gender, age, narrator, poolName, keywords)
    }

    /** 性别 + 年龄段 → 默认池名；性别未知给空串。 */
    fun poolNameFor(gender: String, age: String): String = when (gender) {
        GENDER_MALE -> when (age) {
            AGE_CHILD -> POOL_BOY
            AGE_TEEN -> POOL_MALE_TEEN
            AGE_YOUNG_ADULT -> POOL_MALE_YOUTH
            AGE_ADULT -> POOL_MALE_ADULT
            AGE_ELDERLY -> POOL_MALE_ELDERLY
            else -> POOL_MALE_FALLBACK
        }

        GENDER_FEMALE -> when (age) {
            AGE_CHILD -> POOL_GIRL
            AGE_TEEN -> POOL_FEMALE_TEEN
            AGE_YOUNG_ADULT -> POOL_FEMALE_YOUTH
            AGE_ADULT -> POOL_FEMALE_ADULT
            AGE_ELDERLY -> POOL_FEMALE_ELDERLY
            else -> POOL_FEMALE_FALLBACK
        }

        else -> ""
    }

    /**
     * 角色没有显式声音池时的兜底候选池（按顺序尝试，取第一个有可用音色的）。
     * 男女主默认青年，男配女配先试中年再退青年，最后落到失配池。
     */
    fun fallbackPoolOrder(gender: String, role: String): List<String> {
        if (gender == GENDER_MALE) {
            return when (role) {
                "male_lead" -> listOf(POOL_MALE_YOUTH, POOL_MALE_TEEN, POOL_MALE_ADULT, POOL_MALE_FALLBACK)
                "male_supporting" -> listOf(POOL_MALE_YOUTH, POOL_MALE_ADULT, POOL_MALE_TEEN, POOL_MALE_ELDERLY, POOL_MALE_FALLBACK)
                else -> listOf(POOL_MALE_YOUTH, POOL_MALE_ADULT, POOL_MALE_TEEN, POOL_MALE_ELDERLY, POOL_MALE_FALLBACK)
            }
        }
        if (gender == GENDER_FEMALE) {
            return when (role) {
                "female_lead" -> listOf(POOL_FEMALE_YOUTH, POOL_FEMALE_TEEN, POOL_FEMALE_ADULT, POOL_FEMALE_FALLBACK)
                "female_supporting" -> listOf(POOL_FEMALE_YOUTH, POOL_FEMALE_ADULT, POOL_FEMALE_TEEN, POOL_FEMALE_ELDERLY, POOL_FEMALE_FALLBACK)
                else -> listOf(POOL_FEMALE_YOUTH, POOL_FEMALE_ADULT, POOL_FEMALE_TEEN, POOL_FEMALE_ELDERLY, POOL_FEMALE_FALLBACK)
            }
        }
        return emptyList()
    }

    /** 音色 traitsJson（字符串数组）解析；坏数据或旧对象形态一律当没有标签。 */
    fun fromJson(traitsJson: String): List<String> {
        if (traitsJson.isBlank()) return emptyList()
        return runCatching {
            GSON.fromJson(traitsJson, Array<String>::class.java)?.filter { it.isNotBlank() }.orEmpty()
        }.getOrDefault(emptyList())
    }

    /** 音色标签里是否命中角色特质文本（性格/身份关键词）。 */
    fun matchesKeywords(voiceTags: List<String>, characterText: String): Boolean {
        if (voiceTags.isEmpty() || characterText.isBlank()) return false
        val text = characterText.lowercase()
        return parse(voiceTags).keywords.any { keyword ->
            val k = keyword.lowercase()
            k.length >= 2 && text.contains(k)
        }
    }

    private fun isNarrator(lower: String): Boolean =
        lower.contains("旁白") || lower.contains("narr") || lower.contains("解说") ||
            lower.contains("画外音") || lower.contains("narrator")

    private fun genderOf(lower: String): String = when {
        lower.contains("女") || lower.contains("female") || lower.contains("woman") ||
            lower.contains("girl") || lower.contains("lady") || lower.contains("御姐") ||
            lower.contains("萝莉") || lower.contains("姐") || lower.contains("妹") -> GENDER_FEMALE

        lower.contains("男") || lower.contains("male") || lower.contains("man") ||
            lower.contains("boy") || lower.contains("大叔") || lower.contains("正太") ||
            lower.contains("哥") || lower.contains("叔") || lower.contains("爷") -> GENDER_MALE

        else -> GENDER_UNKNOWN
    }

    private fun ageOf(lower: String): String = when {
        lower.contains("萝莉") || lower.contains("正太") || lower.contains("儿童") ||
            lower.contains("幼") || lower.contains("童") || lower.contains("child") ||
            lower.contains("kid") || lower.contains("baby") -> AGE_CHILD

        lower.contains("少女") || lower.contains("少年") || lower.contains("teen") ||
            lower.contains("youth") -> AGE_TEEN

        lower.contains("青年") || lower.contains("年轻") || lower.contains("young") ||
            lower.contains("大学生") || lower.contains("御姐") || lower.contains("姐") ||
            lower.contains("妹") -> AGE_YOUNG_ADULT

        lower.contains("中年") || lower.contains("成年") || lower.contains("adult") ||
            lower.contains("middle") || lower.contains("大叔") || lower.contains("阿姨") ||
            lower.contains("叔") -> AGE_ADULT

        lower.contains("老年") || lower.contains("老人") || lower.contains("长者") ||
            lower.contains("爷爷") || lower.contains("奶奶") || lower.contains("elder") ||
            lower.contains("old") || lower.contains("爷") -> AGE_ELDERLY

        else -> AGE_UNKNOWN
    }
}
