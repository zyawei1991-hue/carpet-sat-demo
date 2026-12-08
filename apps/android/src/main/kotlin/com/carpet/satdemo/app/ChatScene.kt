package com.carpet.satdemo.app

import com.carpet.satdemo.core.ai.TurnScene

/**
 * 对话场景（12-06 任务书 A；12-07 修订版加「故事」）：**8 个手动场景 + 自动**。这是对话页场景条与路由的唯一事实源。
 *
 * 与手机上原有的四个 Tab 场景（[com.carpet.satdemo.app.ui.Scene]）是两回事：
 * Tab 场景管的是"看哪些卡"，这一层管的是"这句话按谁的人格、带哪条提示词、命中哪个技能"。
 * 手动锁定**路由与提示词，但不剥夺通用 skill** —— 养车场景问天气，天气技能照跑。
 *
 * LBS 主动推荐本轮不做：只预留 [hint] 与状态结构（[ChatSceneState]），
 * 不实现入口、触发、卡片、通知（任务书 §9）。
 */
enum class ChatSceneId(
    /** 场景条上那颗 chip 的字。四字以内：44dp 的条上 13sp 放得下 */
    val chip: String,
    val label: String,
    /**
     * 路由到哪条人格道。null = 自动（保持现有语义路由：技能表先匹配，没命中走守护人格）。
     * 英语场景钉 [TurnScene.english] —— 「它」卡上那个旧的英语陪练布尔开关由本条替代（严格同源）。
     */
    val turn: TurnScene?,
    /**
     * 手动场景锁定的提示词（任务书 §3：SceneProfile.promptVersion 的落点）。
     * 追加在事实表后交给模型；null = 不加话。
     */
    val hint: String?,
    /** 场景色（ARGB long）。选中 chip 实底、手动时输入框上沿 2dp 线、空态问候字都用它 */
    val color: Long,
    /** 快捷问句（任务书 §7 固定表）。输入框有内容时整排隐藏 */
    val quickPrompts: List<String>,
    /** 空态问候（头像下面那句） */
    val greeting: String,
    /** 输入框占位文，随场景换 */
    val placeholder: String,
) {
    AUTO(
        "自动", "自动识别",
        turn = null, hint = null,
        color = 0xFF5B8DBE,
        quickPrompts = listOf("附近哪有充电桩", "胎压报警了", "陪我练英语"),
        greeting = "我是车宠，今天想聊点什么？",
        placeholder = "跟它说一句",
    ),
    COMPANION(
        "聊聊", "闲聊陪伴",
        turn = TurnScene.assistant, hint = null,
        color = 0xFF7E6BD9,
        quickPrompts = listOf("今天有点累", "讲个冷笑话", "还记得上次吗"),
        greeting = "今天想聊点什么？",
        placeholder = "随便聊点什么",
    ),
    STORY(
        "故事", "讲故事",
        turn = TurnScene.story,
        hint = "现在按讲故事人的口吻回答：一次只讲一个 3 分钟以内的小故事，情节简单、句子短、结尾温暖，" +
            "故事要有完整的开头、经过和结尾，一般 300 到 600 字，不许两三句话就收尾，" +
            "讲完留一个小问题跟孩子互动。不讲恐怖内容、不说教、不夹广告。",
        color = 0xFF7B9D4F,
        quickPrompts = listOf("讲个恐龙故事", "睡前故事", "继续昨天那个"),
        greeting = "想听什么故事？恐龙、魔法还是车车？",
        placeholder = "想听个什么故事",
    ),
    ENGLISH(
        "英语", "英语陪练",
        turn = TurnScene.english, hint = null,
        color = 0xFF3F9D7B,
        quickPrompts = listOf("练习点咖啡", "纠正这句英文", "用英语聊周末"),
        greeting = "Let's practice English! 开口就行，卡壳我帮你接。",
        placeholder = "Say something in English…",
    ),
    CAR_CARE(
        "养车", "养车顾问",
        turn = TurnScene.vehicle,
        hint = "现在按养车顾问的口吻回答：懂保养、胎压、故障灯、油耗这类事，" +
            "给判断时先说依据（读数/经验值），说不准就说不准。",
        color = 0xFFB07B3F,
        quickPrompts = listOf("保养灯亮了", "胎压多少正常", "附近哪有靠谱修车"),
        greeting = "车的事交给我，先说说哪里不对劲？",
        placeholder = "车哪里不对劲",
    ),
    TRAVEL(
        "导航", "出行导航",
        turn = TurnScene.vehicle,
        hint = "现在按出行导航助手的口吻回答：算路、路线选择、充电/加油中途规划。" +
            "真正起导航要走地图卡的「算路去…」按钮，别只在对话里描述路线。",
        color = 0xFF3E7FA8,
        quickPrompts = listOf("导航回家", "最近充电站在哪", "还有多远"),
        greeting = "要去哪儿？说个地址，或到地图卡上点「算路去…」。",
        placeholder = "去哪儿",
    ),
    NEARBY(
        "周边", "周边生活",
        turn = TurnScene.assistant,
        hint = "现在按周边生活助手的口吻回答：吃饭、停车、咖啡店、商场这类事。" +
            "「附近」的问句会真的去高德查，把最近的几条说给用户；查不到就换说法。",
        color = 0xFF9D6B9D,
        quickPrompts = listOf("附近有什么好吃的", "能停车的商场", "带宠物的咖啡馆"),
        greeting = "找吃的、停车、咖啡店，说个名字就行。",
        placeholder = "附近找什么",
    ),
    SAFETY(
        "安全", "安全求助",
        turn = TurnScene.vehicle,
        hint = "现在是安全求助场景。第一句先确认人和车现在的状态，再给下一步动作；" +
            "卫星求救的入口在首屏长按 SOS，对话里不替用户发求救。",
        color = 0xFFC24545,
        quickPrompts = listOf("胎压报警还能开吗", "我撞到护栏了", "怎么用卫星求救"),
        greeting = "先确认你安全。人没事吗？",
        placeholder = "说说现在的状况",
    ),
    SATELLITE(
        "卫星", "卫星通信",
        turn = TurnScene.vehicle,
        hint = "现在按卫星通信讲解的口吻回答：过顶窗口、额度、发送状态、消息压缩。" +
            "数字一律来自事实表，表里没有就说不确定，不编。",
        color = 0xFF6B7280,
        quickPrompts = listOf("给家里发条卫星短信", "没信号怎么办", "压缩到40字"),
        greeting = "有信号、过顶、额度的问题问我。",
        placeholder = "卫星这条链路，问吧",
    ),
    ;

    /** 手动场景集合（顺序即场景条与「全部」面板的顺序；auto 永远第一个 chip） */
    companion object {
        val manual: List<ChatSceneId> get() = entries.filter { it != AUTO }

        /** 冷启动回灌：id 失效（配置下线/改名）返回 null，宿主回自动 + 提示 */
        fun of(id: String?): ChatSceneId? = entries.firstOrNull { it.name == id }
    }
}

/**
 * 对话场景的单一状态源（任务书 §3）。DataStore 的位置由 prefs 顶了（App 全部配置走 SharedPreferences，
 * 单独引 DataStore 是为一条状态加一套依赖，不值）：冷启动恢复上次手动，id 失效回自动。
 *
 * [rev] 单调递增：切换、撤销、硬切各 +1，界面拿它判"这条状态是不是新的"。
 */
data class ChatSceneState(
    val mode: Mode,
    val sceneId: ChatSceneId,
    val rev: Int,
    val updatedAtMs: Long,
) {
    enum class Mode { AUTO, MANUAL }

    val isManual: Boolean get() = mode == Mode.MANUAL

    companion object {
        fun auto(rev: Int = 0, nowMs: Long = System.currentTimeMillis()) =
            ChatSceneState(Mode.AUTO, ChatSceneId.AUTO, rev, nowMs)
    }
}
