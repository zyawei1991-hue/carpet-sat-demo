package com.carpet.satdemo.core.ai

/**
 * 场景识别 **B 方案**的独立场景键（owner 2026-12-16 拍板 B，台账 `reczz28kGMyWgdSe`；
 * 设计稿 `docs/SCENE-OUTFIT-INTEGRATION-DESIGN-2026-12-15.md` §2.4）。
 *
 * **独立**是指它的值域与 [TurnScene]/[Persona] 解耦：
 * - `vehicle`/`family` 这两道既换人格也换装；
 * - `story`/`english` **只换装与口吻、不改人格** —— 人格仍归 assistant，
 *   hint 只说"按当前人格的口吻讲/练"，绝不重写"你是谁"（身份串归 [Persona.identity] 唯一管）；
 * - `assistant`/`auto` 不加额外口吻行。
 *
 * 这样识别层（SceneKey）与人格层（Persona）、变装层（屏侧 outfit）各自演进、不互相绑死。
 * 本批只做「把 SceneKey 的口吻行接进 system prompt」这一刀；屏侧 `state.ui.outfit` 属配合项，不在此处。
 */
enum class SceneKey {
    vehicle, family, story, english, assistant, auto,
    ;

    companion object {
        /** 从当前场景道映射：null = 没识别出来 = [auto] */
        fun of(scene: TurnScene?): SceneKey = when (scene) {
            TurnScene.vehicle -> vehicle
            TurnScene.family -> family
            TurnScene.story -> story
            TurnScene.english -> english
            TurnScene.assistant -> assistant
            null -> auto
        }

        /**
         * 这一场景追加到 system prompt 的**口吻提示行**；[assistant]/[auto] 返回 null = 不多加话。
         *
         * 纪律：
         * - 只描述**说话口吻与风格**，不改写人格身份（B 方案 story/english 不改人格）——
         *   story/english 那两条明说"按当前人格的要求"，身份串仍由 [Persona.identity] 决定；
         * - 礼貌口径、安全红线照旧（不催、不命令、不替平台承诺求救），且本行在 `AiGateway.guard`
         *   之前进 prompt，模型若踩线仍由 guard 整句替换 —— 这一刀不动红线。
         */
        fun promptHint(key: SceneKey): String? = when (key) {
            vehicle -> "现在按车载守护的口吻回答：先说车况与链路事实，数字一律来自事实表，表里没有就说不确定。"
            family -> "现在按亲子陪伴的口吻回答：温暖、句子短、不说教，不讲恐怖内容。"
            // story/english 只换口吻不改人格：说"按当前人格的要求"，不重述身份
            story -> "这次用讲故事的口吻：按当前故事人格的要求讲，一次一个、有头有尾、结尾留个小问题；不说教、不夹广告、不讲恐怖内容。"
            english -> "这次用英语陪练的口吻：按当前陪练人格的要求，一两句简单英语先接住对方；不批改语法、不纠错、不打分。"
            assistant, auto -> null
        }

        // ── 场景 → 变装（设计稿 §3，台账 reczz28kGMyWgdSe）──────────────────────
        // 屏侧 `state.ui.outfit` 走 0–4 独立 int 枚举，与人格换道解耦：
        // story/english 只驱动换装、不改人格（B 方案）。
        // TODO(设计稿侧写死第 4 套语义)：屏侧 12-18 回执称当前帧组只到 0–3，
        //   第 4 套（ENGLISH=4）的素材/语义待设计稿侧最终确认；本批先按映射表落 4，
        //   屏侧若按越界归 0 兜底不影响安全，待其补帧组即可。改映射只改这里，不动调用侧。
        const val OUTFIT_DAILY = 0
        const val OUTFIT_CAR = 1
        const val OUTFIT_FAMILY = 2
        const val OUTFIT_STORY = 3
        const val OUTFIT_ENGLISH = 4

        /** 场景 → outfit。assistant/auto/未知一律回 DAILY(0)，不猜测（设计稿 §6 安全红线）。 */
        fun outfitOf(key: SceneKey): Int = when (key) {
            vehicle -> OUTFIT_CAR
            family -> OUTFIT_FAMILY
            story -> OUTFIT_STORY
            english -> OUTFIT_ENGLISH
            assistant, auto -> OUTFIT_DAILY
        }

        // ── L2 模型标注（设计稿 §2.2）──────────────────────────────────────────
        /** 追加到事实表尾部的标注指令；模型回答首行输出 `[SCENE:xxx]`，该行不计入正文。 */
        const val TAG_INSTRUCTION =
            "回答第一行单独输出 [SCENE:xxx]（xxx 取 vehicle/family/story/english/assistant，没把握输出 auto），这一行不计入正文；从第二行起才是要说的话。"

        /** 行首标注正则：只认 `\\[SCENE:xxx]` 开头的一行，大小写归一。 */
        private val TAG_RE = Regex("""^\[SCENE:(\w+)\]\s*""", RegexOption.IGNORE_CASE)

        /**
         * 解析模型回答首行的场景标注 → [SceneKey]；解析不出、auto、未知词一律 null（=维持现路由/回 DAILY）。
         * 只认首行，正文里出现的 `[SCENE:...]` 不动 —— 防止模型在正文里夹带改场景。
         */
        fun parseModelTag(raw: String): SceneKey? {
            val first = raw.substringBefore('\n').trim()
            val m = TAG_RE.find(first) ?: return null
            return when (m.groupValues[1].lowercase()) {
                "vehicle" -> vehicle
                "family" -> family
                "story" -> story
                "english" -> english
                "assistant" -> assistant
                else -> null // auto 及任何未知词 → 不猜
            }
        }

        /**
         * 剥掉回答首行的 `[SCENE:xxx]` 标注，正文原样返回（去掉标注行后那一行不留下空行）。
         * 与 [parseModelTag] 成对使用：先解析再剥，剥完才 guard/入账/回镜。
         */
        fun stripModelTag(raw: String): String {
            val nl = raw.indexOf('\n')
            if (nl < 0) {
                // 单行：剥掉行首标注（可能同行还带正文），没标注原样返回
                val first = raw.trim()
                val m = TAG_RE.find(first) ?: return raw
                return first.substring(m.range.last + 1).trim()
            }
            val first = raw.substring(0, nl).trim()
            if (TAG_RE.find(first) == null) return raw
            // 标注行的剩余部分（同行正文）保留，再接上后续行
            val m = TAG_RE.find(first)!!
            val rest = first.substring(m.range.last + 1).trim()
            return if (rest.isEmpty()) raw.substring(nl + 1) else rest + "\n" + raw.substring(nl + 1)
        }
    }
}

/**
 * 手动场景锁的 [hint] 与自动识别 [SceneKey] 的口吻行**合并**成最终送进 `hintLine` 的一句话。
 *
 * 纯逻辑、零副作用，单测直接钉多场景 + 礼貌红线。手动 hint 优先（用户钉的场景 chip 压过自动识别——
 * 同 `SCENE-OUTFIT-INTEGRATION-DESIGN` §3「手动锁优先于自动识别」）；手动没有时才用自动口吻行。
 */
object SceneHint {
    fun merge(manualHint: String?, key: SceneKey): String? {
        if (!manualHint.isNullOrBlank()) return manualHint
        return SceneKey.promptHint(key)
    }
}
