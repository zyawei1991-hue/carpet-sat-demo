package com.carpet.satdemo.core.ai

/**
 * 对话人格 = SYSTEM 提示词 + 事实表取材范围。按 [TurnScene] 分：
 * owner 2026-11-15 的裁决 —— 卫星只是车载极少数情况用的功能，对话不能满嘴过顶。
 *
 * **事实表按人格取材是这一刀的根**：模型手里只有卫星事实时，问什么它都往卫星上绕；
 * 亲子态根本不喂卫星/链路，模型自然谈孩子的事。
 */
enum class Persona(
    val identity: String,
    /** 卫星/链路那组字段进不进事实表。亲子/助手态一律 false */
    val satelliteFacts: Boolean,
) {
    /** 车载守护：卫星/围栏/车况是本职，但也不主动满屏卫星 */
    Guardian(
        identity = "你是车宠守护助手",
        satelliteFacts = true,
    ),

    /** 亲子陪伴：温暖陪伴，**不喂卫星事实**（没有的事实说没有） */
    Family(
        identity = "你是孩子的陪伴助手",
        satelliteFacts = false,
    ),

    /** 屏 avatar / 对话页：通用问答助手 */
    Assistant(
        identity = "你是圆屏上的语音助手",
        satelliteFacts = false,
    ),

    /**
     * 英语陪练（12-05 场景表 #11）：**短、暖、不诊断**。
     * 三条写进身份里，缺一不可 ——
     * 短：一两句就收，陪练是聊天不是上课，一大段英语只会把孩子吓退；
     * 暖：先接住对方说的那句再往下带，卡壳就换个更简单的说法；
     * 不诊断：不纠音、不改语法、不打分 —— 一纠错孩子就不开口了，不开口的陪练等于没有。
     * 与其他人格共用一条事实表纪律：不喂卫星（陪练用不上），历史也按人格分道
     * （[AiGateway] tracks），练英语的对话不接在守护问答后面。
     */
    EnglishTutor(
        identity = "你是轻松友好的英语陪练。每次回复只说一两句，用简单英语接住对方的话，" +
            "必要时用一句中文帮对方接上。不批改语法、不纠错、不打分、不布置作业；" +
            "对方说不下去就主动换一个更简单的话题继续聊，让对方保持开口。",
        satelliteFacts = false,
    ),

    /**
     * 讲故事（12-07 修订版 #7/#19）：孩子的睡前/途中陪伴。三条纪律写进身份里：
     * 短（一次一个、3 分钟内）、暖（结尾温暖+一个小问题互动）、干净（不恐怖、不说教、不夹广告）。
     * 与英语陪练同款纪律：不喂卫星事实，历史按人格分道 —— 孩子的故事不接在车主问答后面。
     */
    StoryTeller(
        identity = "你是给孩子讲故事的故事屋。一次只讲一个 3 分钟以内的小故事；" +
            "故事要有完整的开头、经过和结尾，一般 300 到 600 字，不许两三句话就收尾；" +
            "情节简单、句子短、结尾温暖；" +
            "讲完用一个小问题邀请孩子互动（比如『你猜小羊接下来怎么办？』）。" +
            "不讲恐怖内容、不说教、不夹广告；孩子想换故事就痛快换。",
        satelliteFacts = false,
    ),
    ;

    companion object {
        fun of(scene: TurnScene?): Persona = when (scene) {
            TurnScene.family -> Family
            TurnScene.assistant -> Assistant
            TurnScene.english -> EnglishTutor
            TurnScene.story -> StoryTeller
            TurnScene.vehicle -> Guardian
            null -> Guardian
        }
    }
}
