package com.carpet.satdemo.core.ai

/**
 * 对话自动识别场景（方案 docs/SCENE-RECOGNITION-PLAN-2026-12-12 §2，P2，owner 已批）。
 *
 * **第一批只做能跑通、能离线单测、能现场核的最小闭环**：§2.1 的 L1（关键词）+ L3（滞回稳定）
 * 加 §2.3 三道兜底闸全部落地并接进人格路由；L2（模型自报 `[SCENE:xxx]`）依赖真模型配合 +
 * 流式剥离，与「小羊变装」（屏侧固件）一起留第二批 —— 本函数预留 [modelTag] 入参，
 * 第一批网关恒传 null，行为与不接 L2 一致。
 *
 * 解耦口径（方案 §1）：识别结果**只换人格道，不换页归属、不换脸** ——
 * 页归属（[Turn.scene]）仍由发起页/手动锁/屏报页定，这里只喂 [personaScene]。
 *
 * 滞回（§2.3 兜底闸 3「换道后 3 轮内不回切」）：识别出一个场景后，接下来的模糊句沿用该道
 * [HOLD_ROUNDS] 轮 —— 否则「练两句英语」第二句就掉回守护道，历史断成两截，
 * 正是 12-06 owner 报的「记忆都是散的」那个断面。
 *
 * 词表纪律同 SosCopy.BANNED / KidsContentGate：**只收字面、判命中、不判语义**，
 * 宁可漏判回默认人格，不许把车主的车况问句抢给故事/亲子里（§2.2 那句）。
 */

/** 这一轮的场景是谁定的 —— 界面上的「自动识别」日志行、单测都按这个分档说话 */
enum class Recognized {
    /** 用户钉了场景 chip / 从具体页发出 —— 自动识别不参与（§3.2 手动锁优先） */
    Locked,

    /** L1 车况词命中：短路一切，防「油量」被抢成讲故事（§2.3 兜底闸 1，代价最大那条） */
    VehicleKeyword,

    /** L1 明确命中一个非车况场景（故事/英语/亲子） */
    Keyword,

    /** L2 模型自报场景（第一批网关恒不产出；预留） */
    ModelTag,

    /** L3 滞回：本轮没有明确说法，沿用上一轮识别出的道（[SceneRecognizer.HOLD_ROUNDS] 轮内） */
    Hold,

    /** 同一句里两个及以上非车况场景抢 → 维持现路由，不赌（§2.3 兜底闸 2） */
    MixedGuard,

    /** 谁都没命中、滞回也过期 → 交回原有 personaScene 计算 */
    Silent,
}

/**
 * 滞回状态：[scene] = 上一轮自动识别出的道，[age] = 已经沿用了多少轮模糊句。
 * null = 没有待沿用的道。调用方（[AiGateway]）把 [SceneDecision.lane] 原样存回去。
 */
data class Lane(val scene: TurnScene, val age: Int)

/**
 * [scene] = 建议的人格场景，null = 不改现路由。
 * [note] = 给人看的一行说明（换道或冲突时才给），进日志用，可为 null。
 * [lane] = 下一轮的滞回状态，调用方整体替换自己的持有值。
 */
data class SceneDecision(
    val scene: TurnScene?,
    val from: Recognized,
    val note: String? = null,
    val lane: Lane? = null,
)

object SceneRecognizer {

    /** 换道后沿用几轮（方案 §2.3 滞回 N=3） */
    const val HOLD_ROUNDS = 3

    /** 英语陪练：说法特征强，命中即高 */
    private val ENGLISH_WORDS = listOf("英语", "英文", "english", "口语", "陪我练", "怎么读")

    /** 亲子陪伴：只收孩子向的强说法。裸「孩子」也收 —— 车主问「孩子几点放学」代价是走亲子人格答，
     *  不是把车况抢走（那条由 [VEHICLE_WORDS] 短路兜底），可接受；真要钉车主语境用车况词或锁场景 */
    private val FAMILY_WORDS = listOf("娃", "宝宝", "孩子", "睡前音乐", "儿歌", "哄睡", "亲子")

    /**
     * 车载守护：命中即**短路**回守护，不参与「维持现路由」的保守逻辑（§2.3 兜底闸 1）。
     * 只收多字面词，不收裸「车」——「讲个小羊坐车故事」不该因此被拽进车况。
     */
    private val VEHICLE_WORDS = listOf("车况", "油量", "胎压", "围栏", "过境", "停车", "电瓶", "里程", "星历", "额度", "链路")

    private fun storyHit(q: String) = isStoryAsk(q)
    private fun englishHit(q: String) = ENGLISH_WORDS.any { q.contains(it, ignoreCase = true) }
    private fun familyHit(q: String) = FAMILY_WORDS.any { q.contains(it) }
    private fun vehicleHit(q: String) = VEHICLE_WORDS.any { q.contains(it, ignoreCase = true) }

    /** 车况词是否命中（兜底闸 1 的公开判据，给 L2 标注短路用：车况词命中时模型标注不许把 outfit 抢走）。 */
    fun isVehicleQuestion(q: String): Boolean = vehicleHit(q)

    /** 非车况场景词命中数（兜底闸 2：≥2 为混合句，维持现路由不换装）。 */
    fun mixedSceneCount(q: String): Int = listOf(storyHit(q), englishHit(q), familyHit(q)).count { it }

    /**
     * [lockedScene] = 这一轮页面/手动锁给的场景（[DialogBridge] 的 personaScene）。
     * null 或 [TurnScene.assistant] 算「自动档」——沿用 12-08 B3 故事兜底那条口径：
     * 只有没被明确钉进具体页（车辆/家人/英语/故事）时，识别才参与。
     * [held] = 上一轮的滞回状态（[Lane]），首轮/换话题后传 null。
     * [modelTag] 第一批网关恒传 null（L2 留第二批）。
     */
    fun decide(
        question: String,
        lockedScene: TurnScene?,
        held: Lane? = null,
        modelTag: TurnScene? = null,
    ): SceneDecision {
        val q = question.trim()

        // 1) 手动锁 / 具体页发出的那轮：不参与，尊重车主钉的那道；滞回道不动（页每轮自己会传）
        if (lockedScene != null && lockedScene != TurnScene.assistant) {
            return SceneDecision(lockedScene, Recognized.Locked, lane = held)
        }

        // 2) 车况词短路（兜底闸 1）：宁可盖过故事/亲子，也不让「油量」掉进故事屋。
        //    同时清空滞回道 —— 车况是默认人格，不需要它粘住后面的闲聊
        if (vehicleHit(q)) {
            return SceneDecision(TurnScene.vehicle, Recognized.VehicleKeyword, "自动识别 vehicle ← 车况词")
        }

        // 3) 非车况三档命中集合
        val hits = buildList {
            if (storyHit(q)) add(TurnScene.story)
            if (englishHit(q)) add(TurnScene.english)
            if (familyHit(q)) add(TurnScene.family)
        }
        if (hits.size >= 2) {
            // 兜底闸 2：一句话同时抢两个非车况场景 → 维持现路由，不赌。滞回道开始变老
            return SceneDecision(null, Recognized.MixedGuard, "多个场景词同现，维持现路由不抢", lane = age(held))
        }
        if (hits.size == 1) {
            val s = hits[0]
            return SceneDecision(s, Recognized.Keyword, "自动识别 $s ← 「${q.take(20)}」", lane = Lane(s, 0))
        }

        // 4) 本轮没有明确说法：先试 L2 模型标注（第一批恒 null），再退 L3 滞回
        if (modelTag != null && modelTag != TurnScene.assistant && modelTag != TurnScene.vehicle) {
            return SceneDecision(modelTag, Recognized.ModelTag, "自动识别 $modelTag ← 模型标注", lane = Lane(modelTag, 0))
        }
        held?.let { l ->
            if (l.age < HOLD_ROUNDS) {
                return SceneDecision(l.scene, Recognized.Hold, "沿用上一轮识别的 ${l.scene}（第 ${l.age + 1} 轮）", lane = l.copy(age = l.age + 1))
            }
        }
        return SceneDecision(null, Recognized.Silent, lane = age(held))
    }

    /** 沿用未命中：滞回道继续变老；本来就是 null 保持 null */
    private fun age(held: Lane?): Lane? = held?.let { it.copy(age = it.age + 1) }

    // ── L3 投票 + 滞回（设计稿 §2.3，台账 reczz28kGMyWgdSe）──────────────────────
    /** 投票窗口 N：最近 5 轮 scene 取多数，抑制单轮抖动 */
    const val VOTE_WINDOW = 5

    /**
     * 换装最小稳定票数：同一场景至少积累到这个票数才换 outfit（L3 是稳定器，不是识别器）。
     * 单次模型标注不许立刻翻盘 —— 否则模型一轮标 story、一轮标 family，屏上一直在换装，
     * 正是设计稿 §2.3「抑制抖动」要防的。取 3 = 5 轮窗口的过半门槛。
     */
    const val MIN_STABLE_VOTES = 3

    /**
     * L3 稳定器：在最近 [recent]（旧→新）里取多数 SceneKey。
     * - 空 / 全 auto → null（没识别出来，维持现路由 / outfit 回 DAILY）。
     * - 多数（>半数）且票数达 [MIN_STABLE_VOTES] 才认；不足 / 平票不赌 → null
     *   （§6 兜底闸 2「混合句不抢」的同款保守）。
     * 纯函数、零副作用，单测直接钉多数 / 平票 / 空窗 / 弱信号。
     */
    fun vote(recent: List<SceneKey>): SceneKey? {
        val votes = recent.filter { it != SceneKey.auto && it != SceneKey.assistant }
        if (votes.isEmpty()) return null
        val counts = votes.groupingBy { it }.eachCount()
        val top = counts.maxByOrNull { it.value } ?: return null
        // 平票（两个候选同为最高）→ 不赌
        if (counts.values.count { it == top.value } > 1) return null
        // 严格多数 + 最小稳定票数：弱信号（1 票、2 票）不换装
        return if (top.value * 2 > votes.size && top.value >= MIN_STABLE_VOTES) top.key else null
    }

    /**
     * 三道闸 + 安全红线下的最终 outfit 决策（设计稿 §3/§6）：
     * 1) 安全卡面（SOS/越界/紧急遮罩）→ 强制 DAILY(0)，无视识别结果（[safeCard] = true 时）。
     * 2) 车况词命中 → 钉 CAR(1)，短路一切（代价最大那条，防「油量」被抢成故事屋）。
     * 3) 混合句（两个及以上非车况场景同现）→ 维持现路由，不换 outfit（传 null 让它保持）。
     * 4) L3 稳定后的 [scene] → 映射；没法稳定 → DAILY(0)。
     *
     * **入口对应表（review②：生产路径只传 scene，另三参数恒默认，落点写清）**：
     * 本函数是纯函数 / 三闸集中裁决点，生产调用只有一个 —— [AiGateway] 的 `learn()` 里
     * `recognizeOutfit(stable)`，只传 [scene]。另三参数的「生产来源」与「何时非默认」如下，
     * 说明为何生产侧恒为默认 false（不是漏接，是同一道闸已在别处落过）：
     *
     * | 参数 | 生产来源 | 何时非默认 / 为何生产恒默认 |
     * |---|---|---|
     * | [scene] | `AiGateway.learn()` → `vote(recentScenes)` 的 L3 稳定结果 | 唯一实际传参：投票过半且≥MIN_STABLE_VOTES 才非 null，否则 null→DAILY |
     * | [safeCard] | 屏侧 `DemoRuntime.noteScreenCard`（SOS/越界卡面强制 outfit=0） | 安全卡面闸在屏侧落地，网关够不到卡面状态 → 生产恒 false；仅当将来有「卡面状态回灌 core」的调用方时才非默认，当前仅单测覆盖 |
     * | [mixed] | `AiGateway.learn()` → `mixedSceneCount(q) >= 2` | 混合句在 `learn()` 的 `when` 分支里已「维持现 outfit」短路，不走到本函数 → 生产恒 false；直接调用本函数（单测/未来调用方）才非默认 |
     * | [vehicleHit] | `AiGateway.learn()` → `isVehicleQuestion(q)` | 车况词在 `learn()` 的 `when` 分支里已直接钉 CAR 短路，不走到本函数 → 生产恒 false；直接调用本函数（单测/未来调用方）才非默认 |
     *
     * 三闸在本函数与 `learn()` 的 `when` 分支是**同一判据的两处表达**（判据同源、行为一致），
     * 由 `生产路径三参数恒默认_判据同源` 用例钉死；任一处改判据而另一处没跟，用例会红。
     *
     * @param scene L3 投票稳定后的场景；null=没稳定出来
     * @param safeCard 当前是不是安全卡面（SOS/越界）；true 时强制 0
     * @param mixed 本轮是不是混合句（多场景词同现）；true 时维持现路由
     * @param vehicleHit 本轮车况词是否命中
     */
    fun recognizeOutfit(
        scene: SceneKey?,
        safeCard: Boolean = false,
        mixed: Boolean = false,
        vehicleHit: Boolean = false,
    ): Int = when {
        safeCard -> SceneKey.OUTFIT_DAILY
        vehicleHit -> SceneKey.OUTFIT_CAR
        mixed -> SceneKey.OUTFIT_DAILY
        else -> scene?.let { SceneKey.outfitOf(it) } ?: SceneKey.OUTFIT_DAILY
    }
}
