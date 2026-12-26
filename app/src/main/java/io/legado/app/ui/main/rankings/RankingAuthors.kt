package io.legado.app.ui.main.rankings

/**
 * 作者榜与十二天王的内置资料。
 *
 * 说明：
 * - 白金/大神作家为长期稳定的荣誉身份，这里收录公认度高、代表作明确的作家，
 *   "全部作品"只列可确认的代表作，其余作品可在作者主页内通过搜索书源补齐；
 * - 十二天王按年度收录，入榜理由改写入榜当年公开报道/官方专题的表述，
 *   2026 届为最新一届（2026-12-24 公布）。
 */
object RankingAuthors {

    /** 作家主页共用数据：把作家榜条目与历年十二天王合并检索。 */
    fun findAuthor(name: String): RankingAuthor? {
        allBoards().asSequence().flatMap { it.authors.asSequence() }.firstOrNull { it.name == name }
            ?.let { return it }
        return annualEditions().asSequence().flatMap { it.authors.asSequence() }
            .firstOrNull { it.name == name }
    }

    fun allBoards(): List<RankingAuthorBoard> = qidianBoards() + fanqieBoards()

    fun qidianBoards(): List<RankingAuthorBoard> = listOf(platinumBoard, masterBoard)

    fun fanqieBoards(): List<RankingAuthorBoard> = listOf(fanqieHallBoard, fanqieGoldBoard)

    /** 按 key 查榜（作者主页用于取同榜作家）。 */
    fun findBoard(key: String): RankingAuthorBoard? = allBoards().firstOrNull { it.key == key }

    private val platinumBoard = RankingAuthorBoard(
        key = "qidian_platinum",
        title = "白金作者榜",
        subtitle = "阅文签约作家最高荣誉 · 全部作品",
        description = "阅文集团签约作家的最高荣誉身份，综合创作实力、作品影响力与读者口碑评定。不排名次，按公布名单收录，点开可看人物档案与全部作品。",
        accent = 0xFF8E1B12,
        accentEnd = 0xFFE8A33A,
        badgeLabel = "阅文白金作家",
        authors = listOf(
            RankingAuthor(
                name = "唐家三少",
                badge = "白金作家",
                title = "中国作协主席团委员 · 阅文白金作家",
                bio = "2004 年开始创作，以稳定高产和完整世界观体系著称，代表作《斗罗大陆》系列多次改编为动画、漫画与影视。",
                works = listOf("斗罗大陆", "斗罗大陆Ⅱ绝世唐门", "斗罗大陆Ⅲ龙王传说", "斗罗大陆Ⅳ终极斗罗", "神印王座", "冰火魔厨", "酒神", "天火大道"),
            ),
            RankingAuthor(
                name = "辰东",
                badge = "白金作家",
                title = "阅文白金作家 · 仙侠玄幻代表作家",
                bio = "以宏阔的世界观、悬疑与热血并重的叙事风格闻名，开创“太古战争流”，多部作品长期位居榜单前列。",
                works = listOf("遮天", "完美世界", "圣墟", "神墓", "长生界", "不死不灭", "深空彼岸"),
            ),
            RankingAuthor(
                name = "我吃西红柿",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "2005 年开始写作，擅长升级流与宏大世界构建，《吞噬星空》《盘龙》等作品影响了一代读者。",
                works = listOf("盘龙", "星辰变", "寸芒", "九鼎记", "吞噬星空", "莽荒纪", "雪鹰领主", "飞剑问道", "沧元图"),
            ),
            RankingAuthor(
                name = "天蚕土豆",
                badge = "白金作家",
                title = "阅文白金作家 · 浙江省作协副主席",
                bio = "1989 年生于四川，凭借《斗破苍穹》引领玄幻升级流派，“三十年河东，三十年河西”成为一代读者的共同记忆。",
                works = listOf("斗破苍穹", "武动乾坤", "大主宰", "元尊", "万相之王"),
            ),
            RankingAuthor(
                name = "猫腻",
                badge = "白金作家",
                title = "阅文白金作家 · 影视改编代表作家",
                bio = "文风细腻，人物塑造见长，《庆余年》《将夜》《择天记》等均被改编为热门影视作品。",
                works = listOf("朱雀记", "庆余年", "间客", "将夜", "择天记", "大道朝天"),
            ),
            RankingAuthor(
                name = "忘语",
                badge = "白金作家",
                title = "阅文白金作家 · 凡人流开创者",
                bio = "以《凡人修仙传》开创“凡人流”，塑造了资质平平却步步为营的韩立，成为仙侠品类里程碑。",
                works = listOf("凡人修仙传", "魔天记", "玄界之门", "凡人修仙之仙界篇", "大梦主"),
            ),
            RankingAuthor(
                name = "耳根",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "“耳根一怒，血溅五步”，以《仙逆》《求魔》等作品构筑独树一帜的仙侠情感叙事。",
                works = listOf("仙逆", "求魔", "我欲封天", "一念永恒", "三寸人间", "光阴之外"),
            ),
            RankingAuthor(
                name = "宅猪",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以奇诡想象力与扎实文笔著称，《牧神记》《择日飞升》等作品兼具传统底蕴与创新表达。",
                works = listOf("独步天下", "帝尊", "人道至尊", "牧神记", "临渊行", "择日飞升"),
            ),
            RankingAuthor(
                name = "爱潜水的乌贼",
                badge = "白金作家",
                title = "阅文白金作家 · 四川省作协副主席",
                bio = "以严谨的设定和克苏鲁式奇幻闻名，《诡秘之主》成为现象级作品，获多项网络文学奖项。",
                works = listOf("灭运图录", "奥术神座", "一世之尊", "武道宗师", "诡秘之主", "长夜余火", "宿命之环"),
            ),
            RankingAuthor(
                name = "会说话的肘子",
                badge = "白金作家",
                title = "阅文白金作家 · 十二天王出身",
                bio = "从十二天王走出的人气作家，擅长热血与幽默并重，《大王饶命》《第一序列》《夜的命名术》均获高口碑。",
                works = listOf("英雄联盟之谁与争锋", "大王饶命", "第一序列", "夜的命名术", "宿命之环（参编）", "青山"),
            ),
            RankingAuthor(
                name = "卖报小郎君",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《大奉打更人》将探案、仙侠与古代朝堂融合，创造现象级订阅成绩。",
                works = listOf("大奉打更人", "灵境行者", "欺天"),
            ),
            RankingAuthor(
                name = "老鹰吃小鸡",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《全球高武》《万族之劫》开创高武、万族流热潮，节奏明快。",
                works = listOf("重生之财源滚滚", "全球高武", "万族之劫", "星门"),
            ),
            RankingAuthor(
                name = "横扫天涯",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《天道图书馆》风靡海内外，幽默与升级流结合的代表作家。",
                works = listOf("天道图书馆", "造化图", "天道图书馆2"),
            ),
            RankingAuthor(
                name = "净无痕",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "擅长东方玄幻，《太古神王》《伏天氏》等作品长期居于各大榜单。",
                works = listOf("绝世武神", "太古神王", "伏天氏", "天主"),
            ),
            RankingAuthor(
                name = "乱",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《全职法师》等作品著称，想象力丰富，擅长都市魔法幻想。",
                works = listOf("是神", "宠魅", "全职法师", "牧龙师", "困在日食的那一天"),
            ),
            RankingAuthor(
                name = "蝴蝶蓝",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《全职高手》开创电竞网文经典，叶修成为网络文学最具代表性的角色之一。",
                works = listOf("网游之近战法师", "全职高手", "天醒之路", "王者时刻"),
            ),
            RankingAuthor(
                name = "愤怒的香蕉",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "以《赘婿》闻名，文笔厚重，擅长将家国叙事融入穿越题材。",
                works = listOf("异域求生日记", "隐杀", "异化", "赘婿"),
            ),
            RankingAuthor(
                name = "吱吱",
                badge = "白金作家",
                title = "阅文白金作家 · 女频代表作家",
                bio = "古代言情代表作家，文风端庄细腻，《庶女攻略》《慕南枝》等被改编为热门剧集。",
                works = listOf("以和为贵", "庶女攻略", "好事多磨", "金陵春", "慕南枝", "九重紫"),
            ),
            RankingAuthor(
                name = "希行",
                badge = "白金作家",
                title = "阅文白金作家 · 女频代表作家",
                bio = "以医术与权谋交织的古代言情著称，《君九龄》《大帝姬》等口碑突出。",
                works = listOf("名门医女", "娇娘医经", "诛砂", "君九龄", "大帝姬", "问丹朱"),
            ),
            RankingAuthor(
                name = "丁墨",
                badge = "白金作家",
                title = "阅文白金作家",
                bio = "悬疑爱情小说代表作家，作品多次改编为热播影视剧。",
                works = listOf("如果蜗牛有爱情", "他来了，请闭眼", "美人为馅", "你和我的倾城时光", "乌云遇皎月"),
            ),
        ),
    )

    private val masterBoard = RankingAuthorBoard(
        key = "qidian_master",
        title = "大神作者榜",
        subtitle = "阅文签约大神作家 · 全部作品",
        description = "阅文集团签约大神作家，是白金作家之后的实力派荣誉梯队，多位作家由十二天王晋升而来。不排名次，按公布名单收录，点开可看人物档案与全部作品。",
        accent = 0xFF7A2E1B,
        accentEnd = 0xFFD9A24A,
        badgeLabel = "阅文大神作家",
        authors = listOf(
            RankingAuthor(
                name = "鹅是老五",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "以《最强弃少》《造化之门》等都市修真作品深受读者喜爱，被称为“修真流的稳健派”。",
                works = listOf("星舞九神", "最强弃少", "造化之门", "不朽凡人", "天下第九", "弃宇宙"),
            ),
            RankingAuthor(
                name = "鱼人二代",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "都市校园题材代表作家，长篇《校花的贴身高手》连载多年、热度持久。",
                works = listOf("重生追美记", "很纯很暧昧", "校花的贴身高手", "极品修真强少"),
            ),
            RankingAuthor(
                name = "跃千愁",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "文风老练，擅长玄幻与仙侠权谋，《道君》《飞天》等口碑扎实。",
                works = listOf("修真界败类", "美女如云之国际闲人", "飞天", "道君", "前任无双"),
            ),
            RankingAuthor(
                name = "骷髅精灵",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "以机甲、游戏与热血战斗见长，《机动风暴》《圣堂》等作品开创热血流派。",
                works = listOf("猛龙过江", "机动风暴", "界王", "武装风暴", "雄霸天下", "圣堂", "星战风暴"),
            ),
            RankingAuthor(
                name = "意千重",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "古代言情作家，擅长宅斗与家国叙事，《国色芳华》等作品被改编为影视剧。",
                works = listOf("剩女不淑", "喜良缘", "国色芳华", "世婚", "良陈美锦", "画春光"),
            ),
            RankingAuthor(
                name = "蒋胜男",
                badge = "大神作家",
                title = "阅文大神作家 · 编剧",
                bio = "历史小说作家，代表作《芈月传》《燕云台》兼具文学性与历史考据。",
                works = listOf("凤霸九天", "芈月传", "权力巅峰的女人", "燕云台"),
            ),
            RankingAuthor(
                name = "我会修空调",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "从十二天王走出，擅长悬疑与惊悚题材，《我有一座冒险屋》长期位居悬疑分类前列。",
                works = listOf("我有一座冒险屋", "我的治愈系游戏", "机械拼图"),
            ),
            RankingAuthor(
                name = "狐尾的笔",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "以《道诡异仙》开创“癫狂流”仙侠，叙事诡谲、想象力惊人。",
                works = listOf("异度降临时", "道诡异仙", "命运游乐场"),
            ),
            RankingAuthor(
                name = "季越人",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "以家族修仙流派《玄鉴仙族》崛起，文风细腻、群像刻画备受好评。",
                works = listOf("玄鉴仙族"),
            ),
            RankingAuthor(
                name = "最白的乌鸦",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "以《赤心巡天》成为古典仙侠代表作家之一，文笔凝练、剧情厚重。",
                works = listOf("赤心巡天"),
            ),
            RankingAuthor(
                name = "错哪儿了",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "都市重生题材作家，以《重生的我只想专心学习》等作品获得高人气。",
                works = listOf("重生的我只想专心学习", "重生之似水流年"),
            ),
            RankingAuthor(
                name = "金色茉莉花",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "轻小说与奇幻作家，风格轻快幽默，擅长日常与冒险交织的叙事。",
                works = listOf("我本无意成仙", "谁还不是个修行者了"),
            ),
            RankingAuthor(
                name = "裴屠狗",
                badge = "大神作家",
                title = "阅文大神作家 · 十二天王出身",
                bio = "以《诸天投影》《大道纪》等诸天流作品积聚口碑。",
                works = listOf("诸天投影", "大道纪", "诸天从心录"),
            ),
            RankingAuthor(
                name = "历史系之狼",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "历史穿越题材代表作家，《家父汉高祖》等作品以史实与推演结合见长。",
                works = listOf("捡到一只始皇帝", "家父汉高祖", "汉阙"),
            ),
            RankingAuthor(
                name = "言归正传",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "以《我师兄实在太稳健了》开辟“稳健流”风潮，幽默与仙侠并重。",
                works = listOf("洪荒二郎传", "我师兄实在太稳健了", "太上宝箓"),
            ),
            RankingAuthor(
                name = "志鸟村",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "以《大医凌然》开创医疗职场流派，专业细节扎实。",
                works = listOf("重生之神级学霸", "大医凌然", "天影", "国医"),
            ),
            RankingAuthor(
                name = "油爆香菇",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "女频古言作家，擅长美食与宅斗日常，《掌欢》等作品口碑出众。",
                works = listOf("掌欢", "花语仙缘", "金牌调解员"),
            ),
            RankingAuthor(
                name = "想见江南",
                badge = "大神作家",
                title = "阅文大神作家",
                bio = "都市异能题材作家，擅长小人物成长与热血逆袭。",
                works = listOf("极品全能学生", "我的美女公寓", "超级黄金手", "修真聊天群（参评）"),
            ),
        ),
    )

    /**
     * 番茄小说「殿堂作家」：平台最高级别作家荣誉（公开资料：番茄小说官方作家荣誉页）。
     * 2026 年新晋：天蚕土豆；其余为长期在列的殿堂作家。
     */
    private val fanqieHallBoard = RankingAuthorBoard(
        key = "fanqie_hall",
        title = "番茄殿堂作家",
        subtitle = "番茄小说作家最高荣誉 · 全部作品",
        description = "番茄小说授予长期深耕、作品影响力突出的签约作家的最高荣誉等级，由平台按年度评定。不排名次，按公开名单收录，点开可看人物档案与全部作品。",
        accent = 0xFF9A3412,
        accentEnd = 0xFFF59E0B,
        badgeLabel = "番茄殿堂作家",
        authors = listOf(
            RankingAuthor(
                name = "空留",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 古言代表作家",
                bio = "番茄小说殿堂作家，代表作《惜花芷》《惹金枝》等多部作品已改编为影视剧。",
                works = listOf("惜花芷", "惹金枝"),
            ),
            RankingAuthor(
                name = "杀虫队队员",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 悬疑脑洞代表作家",
                bio = "番茄小说殿堂作家，代表作《十日终焉》长期位居番茄巅峰榜前列，是悬疑脑洞品类的现象级作品。",
                works = listOf("十日终焉"),
            ),
            RankingAuthor(
                name = "三九音域",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 都市高武代表作家",
                bio = "番茄小说殿堂作家，代表作《我在精神病院学斩神》为都市高武现象级作品，已进行多形态改编。",
                works = listOf("我在精神病院学斩神"),
            ),
            RankingAuthor(
                name = "天蚕土豆",
                badge = "番茄殿堂作家",
                title = "2026 新晋 · 殿堂作家",
                bio = "中国作家协会第十届全国委员会委员、浙江省网络作家协会副主席，曾获第六届茅盾新人奖·网络文学奖，作品多次入选中国网络文学影响力榜。2026 年晋升番茄小说殿堂作家。",
                works = listOf("神通者", "斗破苍穹", "武动乾坤", "大主宰", "元尊", "万相之王"),
                year = 2026,
                reason = "2026 年新晋殿堂作家。年度新作《神通者》上线仅五日阅读用户突破千万，蝉联阅读榜 Top1、巅峰榜 Top3。",
            ),
            RankingAuthor(
                name = "燕北",
                badge = "番茄殿堂作家",
                title = "殿堂作家",
                bio = "番茄小说殿堂作家，代表作《天神殿》。",
                works = listOf("天神殿"),
            ),
        ),
    )

    /**
     * 番茄小说「金番作家」：每年由平台评审晋级的人气实力作家（公开资料：番茄官方金番作家名单）。
     * 2026 年新晋：不要大脑要小脑、奶糖酥、微微的薇、煮熟的来福鸽。
     */
    private val fanqieGoldBoard = RankingAuthorBoard(
        key = "fanqie_gold",
        title = "番茄金番作家",
        subtitle = "年度评审晋级 · 人气实力作家",
        description = "番茄小说金番作家由平台评审团队按作品质量、人气与变现能力年度评定晋级，是番茄作家荣誉体系的中坚力量。不排名次，按公开名单收录，点开可看人物档案与全部作品。",
        accent = 0xFFB45309,
        accentEnd = 0xFFFBBF24,
        badgeLabel = "番茄金番作家",
        authors = listOf(
            RankingAuthor(
                name = "不要大脑要小脑",
                badge = "番茄金番作家",
                title = "2026 新晋 · 年度人气作者男频 Top1",
                bio = "90 后作家，番茄小说 2026 年度人气作者男频 Top1，擅长群像权谋与大故事背景设定。",
                works = listOf("序列：吃神者"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《序列：吃神者》累计阅读用户超千万，为番茄小说 2026 年度人气作者男频 Top1。",
            ),
            RankingAuthor(
                name = "奶糖酥",
                badge = "番茄金番作家",
                title = "2026 新晋 · 现言作家",
                bio = "番茄现言作家，文风细腻温暖，善于在日常生活中捕捉真实的情感脉络，始终坚信“文字总有温度”。",
                works = listOf("溯雨信笺", "甜雾"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《溯雨信笺》《甜雾》等多部作品已出版上市、改编高热度短剧，多次登上巅峰榜前列与分类榜 Top1。",
            ),
            RankingAuthor(
                name = "微微的薇",
                badge = "番茄金番作家",
                title = "2026 新晋 · 历史作家",
                bio = "番茄历史作家，文风细腻诙谐、干净利落，有烟火气，致力构建自己的历史题材网文宇宙。",
                works = listOf("喜唐", "余明", "欢宋"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《喜唐》《余明》《欢宋》，其中《余明》五次登上番茄小说巅峰榜。",
            ),
            RankingAuthor(
                name = "煮熟的来福鸽",
                badge = "番茄金番作家",
                title = "2026 新晋 · 玄幻作家",
                bio = "四川省作家协会会员，番茄小说签约玄幻作家，拥有千万字长篇创作经验，深耕东方玄幻题材。",
                works = listOf("灵墟：剑棺，瞎剑客"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《灵墟：剑棺，瞎剑客》为番茄小说巅峰榜作品，累计阅读量超千万，已出版实体书并改编漫剧《山海藏墟》。",
            ),
            RankingAuthor(
                name = "阿刀",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，擅长历史与家国叙事。",
                works = listOf("少年行", "山河志"),
            ),
            RankingAuthor(
                name = "爱哭的小十七",
                badge = "番茄金番作家",
                title = "金番作家 · 玄幻",
                bio = "番茄小说金番作家，代表作《万古第一废材》。",
                works = listOf("万古第一废材"),
            ),
            RankingAuthor(
                name = "80年代的风",
                badge = "番茄金番作家",
                title = "金番作家 · 历史",
                bio = "番茄小说金番作家，代表作《废物皇子：为何要逼我做皇帝？》。",
                works = listOf("废物皇子：为何要逼我做皇帝？"),
            ),
            RankingAuthor(
                name = "板面王仔",
                badge = "番茄金番作家",
                title = "2024 金番 · 历史古代实力作家",
                bio = "番茄小说金番作家，历史古代实力作家。",
                works = listOf("皇家金牌县令"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《皇家金牌县令》连续 7 个月霸榜番茄巅峰榜，长剧已售出。",
            ),
            RankingAuthor(
                name = "初点点",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，擅长古代言情。",
                works = listOf("绮靡", "嫡女锦杀"),
            ),
            RankingAuthor(
                name = "采薇采薇",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，代表作《穿成恶女后每天都在洗白》。",
                works = listOf("穿成恶女后每天都在洗白"),
            ),
            RankingAuthor(
                name = "丛月",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，代表作《首辅家的锦鲤妻》。",
                works = listOf("首辅家的锦鲤妻"),
            ),
            RankingAuthor(
                name = "东周公子南",
                badge = "番茄金番作家",
                title = "金番作家 · 历史",
                bio = "番茄小说金番作家，代表作《冒姓琅琊》长期位居巅峰榜前列。",
                works = listOf("冒姓琅琊"),
            ),
            RankingAuthor(
                name = "恩怨各一半",
                badge = "番茄金番作家",
                title = "金番作家 · 都市年代",
                bio = "番茄小说金番作家，擅长年代与都市重生题材。",
                works = listOf("重生：回到1983当富翁"),
            ),
            RankingAuthor(
                name = "房车齐全",
                badge = "番茄金番作家",
                title = "2024 金番 · 年代文",
                bio = "番茄小说金番作家，擅长现实题材创作。",
                works = listOf("1987：今夜不眠"),
                year = 2024,
                reason = "2024 年度金番作家。都市年代力作《1987：今夜不眠》稳居单品类数据前列。",
            ),
            RankingAuthor(
                name = "冯一病",
                badge = "番茄金番作家",
                title = "金番作家 · 都市",
                bio = "番茄小说金番作家，代表作《都市：修仙十年，下山即无敌》。",
                works = listOf("都市：修仙十年，下山即无敌"),
            ),
            RankingAuthor(
                name = "枫舟问禅",
                badge = "番茄金番作家",
                title = "金番作家 · 仙侠",
                bio = "番茄小说金番作家，代表作《问鼎仙途》。",
                works = listOf("问鼎仙途"),
            ),
            RankingAuthor(
                name = "公主不回家",
                badge = "番茄金番作家",
                title = "2024 金番 · 00 后新锐作家",
                bio = "00 后新锐作家，擅长爆笑修仙日常。",
                works = listOf("一剑星河渡"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《一剑星河渡》为爆笑修仙日常，超 21 万人打出 9.6 高分。",
            ),
            RankingAuthor(
                name = "霍北山",
                badge = "番茄金番作家",
                title = "2024 金番 · 年代文爆款作家",
                bio = "番茄小说金番作家，年代文爆款作家。",
                works = listOf("昨日思念如风"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《昨日思念如风》改编短剧霸屏春节档。",
            ),
            RankingAuthor(
                name = "撼动猩",
                badge = "番茄金番作家",
                title = "2024 金番 · 游戏竞技",
                bio = "番茄小说金番作家，擅长反套路技术流游戏文。",
                works = listOf("网游：我有超神级天赋"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《网游：我有超神级天赋》累计读者已超千万。",
            ),
            RankingAuthor(
                name = "京祺",
                badge = "番茄金番作家",
                title = "金番作家 · 超人气婚恋言情作家",
                bio = "番茄小说金番作家，超人气婚恋言情作家，创作多部热销作品。",
                works = listOf("野玫瑰", "我于深渊时见你"),
            ),
            RankingAuthor(
                name = "君天",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《赘婿复仇，麒麟上身，我无敌了！》。",
                works = listOf("赘婿复仇，麒麟上身，我无敌了！"),
            ),
            RankingAuthor(
                name = "家养了只肥兔",
                badge = "番茄金番作家",
                title = "2024 金番 · 玄幻",
                bio = "番茄小说金番作家，擅长腹黑反派整活日常。",
                works = listOf("风起荒古"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《风起荒古》累计 500 万人加入书架阅读。",
            ),
            RankingAuthor(
                name = "洛宝儿",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《玫瑰锋芒》。",
                works = listOf("玫瑰锋芒"),
            ),
            RankingAuthor(
                name = "六个葫芦",
                badge = "番茄金番作家",
                title = "2024 金番 · 95 后作家",
                bio = "95 后作家，番茄小说金番作家，创作爆发力突出。",
                works = listOf("至死方休！", "时停起手"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《至死方休！》11 万人打出 9.6 高分；新作《时停起手》登顶年度巅峰榜，作品已实现动漫、纸质书、短剧多维度改编。",
            ),
            RankingAuthor(
                name = "梨花满园",
                badge = "番茄金番作家",
                title = "2024 金番 · 言情",
                bio = "番茄小说金番作家，代表作《光自冬日来》蝉联各言情阅读追更榜。",
                works = listOf("光自冬日来"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《光自冬日来》蝉联各言情阅读追更榜，斩获数十枚勋章。",
            ),
            RankingAuthor(
                name = "猫不秃",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《游戏入侵》。",
                works = listOf("游戏入侵"),
            ),
            RankingAuthor(
                name = "喵金金",
                badge = "番茄金番作家",
                title = "2024 金番 · 穿越爽文",
                bio = "番茄小说金番作家，擅长不落俗套的穿越爽文。",
                works = listOf("曦曦御心"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《曦曦御心》超百万在读。",
            ),
            RankingAuthor(
                name = "沐潇三生",
                badge = "番茄金番作家",
                title = "2024 金番 · 90 后 · 传统玄幻",
                bio = "90 后作家，番茄小说金番作家，深耕传统玄幻赛道，创作风格成熟。",
                works = listOf("天渊"),
                year = 2024,
                reason = "2024 年度金番作家、2025 年度中国网络文学影响力榜新人榜上榜作家。代表作《天渊》站内在读人数超 170 万，读者评分 9.5，长期稳居玄幻赛道榜首，动画改编已启动。",
            ),
            RankingAuthor(
                name = "鸟松米",
                badge = "番茄金番作家",
                title = "金番作家 · 言情",
                bio = "番茄小说金番作家，擅长细腻温暖的双向治愈爱情故事。",
                works = listOf("深情诱引", "过分野", "盛夏芬德拉"),
            ),
            RankingAuthor(
                name = "晴天白鹭",
                badge = "番茄金番作家",
                title = "2024 金番 · 女频人气作家",
                bio = "番茄小说金番作家，女频人气作家。",
                works = listOf("另谋高嫁：这侯府夫人我不做了！"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《另谋高嫁：这侯府夫人我不做了！》为女频人气作品。",
            ),
            RankingAuthor(
                name = "宋象白",
                badge = "番茄金番作家",
                title = "2024 金番 · 古言",
                bio = "番茄小说金番作家，擅长古言题材。",
                works = listOf("十恶不赦", "野心不大，你和天下"),
                year = 2024,
                reason = "2024 年度金番作家。多部古言作品达 9.7 高分。",
            ),
            RankingAuthor(
                name = "小盐子",
                badge = "番茄金番作家",
                title = "金番作家 · 言情",
                bio = "番茄小说金番作家，擅长反套路言情。",
                works = listOf("蓄意逐风"),
                reason = "代表作《蓄意逐风》入选 2025 年度中国网络文学影响力榜网络小说榜，站内最高在读超 380 万，读者评分 9.8。",
            ),
            RankingAuthor(
                name = "妖夜",
                badge = "番茄金番作家",
                title = "金番作家 · 玄幻",
                bio = "番茄小说金番作家，擅长热血玄幻。",
                works = listOf("武碎星河"),
                reason = "代表作《武碎星河》入选 2025 年度中国网络文学影响力榜网络小说榜，百亿级点击量。",
            ),
        ),
    )

    /**
     * 十二天王年度专题。理由据公开报道（中国作家网、湖北日报等）整理；
     * 未公布代表作的作家以“—”占位，不做猜测。
     */
    fun annualEditions(): List<AnnualEdition> = listOf(
        AnnualEdition(
            year = 2026,
            title = "2026 网络文学榜样作家 · 十二天王",
            authors = listOf(
                RankingAuthor(name = "醋六香", badge = "2026 十二天王", title = "爆梗修仙人气王", works = listOf("原来我是仙道天骄"), year = 2026, reason = "00 后作家，16 岁入行，第一部作品首订仅个位数；沉淀多年后，新作《原来我是仙道天骄》上架 9 天实现万订。"),
                RankingAuthor(name = "田隶", badge = "2026 十二天王", title = "武道热血王", works = listOf("武道！"), year = 2026, reason = "毕业于中国政法大学的律师，把逻辑思辨融入玄幻武道叙事。"),
                RankingAuthor(name = "中世纪的兔子", badge = "2026 十二天王", title = "塔防种田爆款王", works = listOf("我在永夜打造庇护所"), year = 2026, reason = "1999 年出生，作品《我在永夜打造庇护所》改编漫剧《三千庇护》全网播放量突破 50 亿，带动原著登顶畅销榜前列。"),
                RankingAuthor(name = "喜欢吃圣代", badge = "2026 十二天王", title = "异国逆袭冒险王", works = listOf("人在美利坚：我的叔叔堂吉诃德"), year = 2026, reason = "前大厂产品经理，把海外求学中的情绪与思考转化为“美利坚”都市见闻，同名漫剧在海外收获大批受众。"),
                RankingAuthor(name = "瑟瑟发抖梨花猫", badge = "2026 十二天王", title = "奇幻天赋流王者", works = listOf("我的魔法没有上限！"), year = 2026, reason = "以天赋流奇幻见长，想象力充沛，是本届奇幻赛道的新锐代表。"),
                RankingAuthor(name = "绿茶藨子", badge = "2026 十二天王", title = "轻小说反套路王者", works = listOf("从魔法少女开始独断万古"), year = 2026, reason = "具备扎实的知识储备，把社会制度与历史考据融入轻小说叙事。"),
                RankingAuthor(name = "夜星月语", badge = "2026 十二天王", title = "历史权谋新晋王者", works = listOf("夺嫡在嘉靖朝"), year = 2026, reason = "以考据扎实的历史权谋见长，为历史赛道注入新的表达。"),
                RankingAuthor(name = "一片苏叶", badge = "2026 十二天王", title = "古典仙侠人气王", works = listOf("清光宝鉴"), year = 2026, reason = "从教师转型全职作家，在电竞、武侠、仙侠赛道多次实现题材突破。"),
                RankingAuthor(name = "八宝饭", badge = "2026 十二天王", title = "仙侠口碑王者", works = listOf("乌龙山修行笔记"), year = 2026, reason = "以知识与考据融入仙侠叙事，口碑扎实。"),
                RankingAuthor(name = "稚嫩小菠萝", badge = "2026 十二天王", title = "历史文脑洞王", works = listOf("尸祸一六四四"), year = 2026, reason = "历史脑洞题材新锐，切入角度独特。"),
                RankingAuthor(name = "咸鱼飞行家", badge = "2026 十二天王", title = "西幻长青王者", works = listOf("呢喃诗章"), year = 2026, reason = "物理学博士，耗时六年打磨 1400 余万字，构建宏大的蒸汽朋克世界。"),
                RankingAuthor(name = "温柔劝睡师", badge = "2026 十二天王", title = "悬疑怪谈第一人", works = emptyList(), year = 2026, reason = "悬疑怪谈赛道的代表作家，本届“悬疑怪谈第一人”称号获得者。"),
            ),
        ),
        AnnualEdition(
            year = 2025,
            title = "2025 网络文学榜样作家 · 十二天王",
            authors = listOf(
                RankingAuthor(name = "鹤守月满池", badge = "2025 十二天王", works = listOf("苟在初圣魔门当人材"), year = 2025, reason = "《苟在初圣魔门当人材》在传统修真框架中融入谜团推理，165 天达成 10 万均订，刷新行业纪录。"),
                RankingAuthor(name = "沙拉古斯", badge = "2025 十二天王", works = listOf("普罗之主"), year = 2025, reason = "《普罗之主》杂糅蒸汽朋克、民俗志怪与独特道门，构建了光怪陆离的“普罗州”。"),
                RankingAuthor(name = "甲壳蚁", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "95 后作家，作品题材创新、口碑突出。"),
                RankingAuthor(name = "生吃菌子", badge = "2025 十二天王", works = listOf("这个地下城长蘑菇了"), year = 2025, reason = "以“菌类”主角的轻小说视角切入传统奇幻，轻松快乐、脑洞清奇。"),
                RankingAuthor(name = "汐尺", badge = "2025 十二天王", works = listOf("我的化身正在成为最终BOSS"), year = 2025, reason = "00 后作家，把超凡战斗、角色扮演与悬疑解谜结合，作品已推进漫画改编。"),
                RankingAuthor(name = "七月封阳", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "本届十二天王，作品以创新世界观受到关注。"),
                RankingAuthor(name = "絮理", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "00 后作家，笔下题材融合与创新意识突出。"),
                RankingAuthor(name = "雪梨炖茶", badge = "2025 十二天王", works = listOf("冬日重现"), year = 2025, reason = "《冬日重现》精巧编织时间循环、悬疑解谜与青春恋爱的多层叙事。"),
                RankingAuthor(name = "唐宋元明氢", badge = "2025 十二天王", works = listOf("以一龙之力打倒整个世界！"), year = 2025, reason = "在《以一龙之力打倒整个世界！》中融入哲学思辨意味。"),
                RankingAuthor(name = "渔雪", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "本届十二天王，创作兼具类型突破与个人风格。"),
                RankingAuthor(name = "怕辣的红椒", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "本届十二天王，题材探索受到读者认可。"),
                RankingAuthor(name = "如星也", badge = "2025 十二天王", works = emptyList(), year = 2025, reason = "本届十二天王，为年度创新力量的代表。"),
            ),
        ),
        AnnualEdition(
            year = 2024,
            title = "2024 网络文学榜样作家 · 十二天王",
            authors = listOf(
                RankingAuthor(name = "城城与蝉", badge = "2024 十二天王", works = listOf("天才俱乐部"), year = 2024, reason = "《天才俱乐部》将科幻与悬疑推理结合，均订突破 10 万，获第 35 届银河奖最佳科幻网络文学奖。"),
                RankingAuthor(name = "神威校尉", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，作品覆盖军事/历史题材。"),
                RankingAuthor(name = "蛊真人", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，题材与叙事风格独特。"),
                RankingAuthor(name = "孤独麦客", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，作品口碑突出。"),
                RankingAuthor(name = "康斯坦丁伯爵", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，长期深耕西幻题材。"),
                RankingAuthor(name = "一片雪饼", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，年轻一代网文创作者代表。"),
                RankingAuthor(name = "古羲", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，作品长期保持高人气。"),
                RankingAuthor(name = "陆月十九", badge = "2024 十二天王", works = listOf("从斩妖除魔开始长生不死"), year = 2024, reason = "《从斩妖除魔开始长生不死》以想象力丰富、笔力深厚、人物塑造出色受到好评。"),
                RankingAuthor(name = "纯九莲宝灯", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，作品以独特设定见长。"),
                RankingAuthor(name = "愤怒的乌贼", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，创作活力充沛。"),
                RankingAuthor(name = "鹤招", badge = "2024 十二天王", works = listOf("万历明君"), year = 2024, reason = "《万历明君》讲述穿越万历皇帝、携手张居正改革的故事，上架后长期位列历史分类月票榜、畅销榜前列。"),
                RankingAuthor(name = "米饭的米", badge = "2024 十二天王", works = emptyList(), year = 2024, reason = "本届十二天王，作品受年轻读者欢迎。"),
            ),
        ),
    )
}
