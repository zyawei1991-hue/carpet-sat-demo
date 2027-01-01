import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    // AGP 9 起内置 Kotlin（kotlin-android 插件与新 DSL 不兼容，已移除），KGP 版本随 AGP（2.2.10）
    kotlin("plugin.compose")
    // Room 注解处理。KSP 版本锁在根 build.gradle.kts（2.2.10-2.0.2，KSP2）
    id("com.google.devtools.ksp")
}

/**
 * 构建口径（附录 E.10 #9）。三条都不是"顺手配的"，每条背后都是一个会出事的理由：
 *
 *  - **minSdk 26**：基础通信 aar 自己写 24，星历 aar 要 26 —— 取大的那个。
 *    装在 24/25 上不是"星历功能没了"，是 `libdecodeutil.so` 那层直接起不来。
 *  - **两个 aar 走本地文件**，没有 maven 坐标可解，所以 RxJava3 必须我们显式声明：
 *    aar 的 classes.jar 里全是 `io/reactivex/rxjava3/...`，它不传递依赖，漏了就是一次 NoClassDefFoundError。
 *  - **明文只按域名放行**：星历那个 aar 的 manifest 里带着 `usesCleartextTraffic="true"`，
 *    merger 会把它并进我们应用，所以要用 `tools:replace` 顶回去（见 AndroidManifest.xml），
 *    白名单本身在 `res/xml/network_security_config.xml`。
 */
android {
    namespace = "com.carpet.satdemo.app"
    // Compose 1.13/foundation 1.13 的 AAR 元数据要求 compileSdk 37.1+（37.2 含 QPR2 接口）。
    // AGP 9 的 minor 版 DSL：装的是 platforms/android-37.2，首次构建会自动拉
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    defaultConfig {
        applicationId = "com.carpet.satdemo.app"
        // 星历 SDK 要 26（基础通信 SDK 只要 24），装到 24/25 上是 native 库起不来，不是少个功能
        minSdk = 26
        targetSdk = 34
        versionCode = 130020
        versionName = "1.29.102"

        // 星历 aar 只带 arm64-v8a 的 libdecodeutil.so。真机都是 arm64，
        // 但别在这里加 abiFilters 之外的假设：换了 SoC 就得回来改
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        // **模型口径烧进包**（V1.18）。首页不再让用户填 Base URL / Key / 模型名：
        // 出包时就该是能用的那一套。值放在根目录 `local.properties`（gitignore 第 5 行），
        // 公开仓库里没有这个文件，字段就退成空串 —— 那种构只能走本机规则，但**编得过**。
        // 密钥因此进得了 APK，这是刻意的取舍：它原本就要落到手机上才能用。
        val baked = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.let { f ->
                // 必须按 UTF-8 读：`Properties.load(InputStream)` 只会解 ISO-8859-1 和 \uXXXX，
                // 数字钥匙的 appid 是中文登录名（全角括号），走 InputStream 会把名字烧成乱码，
                // 于是鉴权静默 10004 —— 看着像 key 不对，其实是编码不对
                f.reader(Charsets.UTF_8).use { load(it) }
            }
        }
        fun bakedField(key: String): String {
            val sb = StringBuilder("\"")
            (baked.getProperty(key) ?: "").forEach { c ->
                when {
                    c == '\\' -> sb.append("\\\\")
                    c == '"' -> sb.append("\\\"")
                    // 非 ASCII 一律出 \uXXXX：BuildConfig 是 javac 编出来的，别让中文登录名
                    // 依赖源文件编码；javac 认 \uXXXX，任何编码下都是同一个字
                    c.code > 0x7f -> sb.append("\\u").append("%04X".format(c.code))
                    else -> sb.append(c)
                }
            }
            return sb.append('"').toString()
        }
        buildConfigField("String", "AI_BASE_URL", bakedField("maomao.baseUrl"))
        buildConfigField("String", "AI_API_KEY", bakedField("maomao.apiKey"))
        buildConfigField("String", "AI_MODEL", bakedField("maomao.model"))
        // AI 对话 B 方案第一批（owner 12-17 拍板 pos 903）：直连主档开关。
        // ai.primary=direct 选中 dashscope qwen-flash 直连主档（复用 core 的 OpenAiCompatProvider，
        // SSE 流式 + function calling 原生）；ai.model 指定模型名，留空退 qwen-flash。
        // 两把都只落 local.properties（gitignore），公开仓库退空串 → 装配落回 1.29.76 现行为，编得过、也能演示。
        buildConfigField("String", "AI_PRIMARY", bakedField("ai.primary"))
        buildConfigField("String", "AI_PRIMARY_MODEL", bakedField("ai.model"))
        // Azure Speech F0（D13 的正路）：真·晓伊走公开 REST，不再靠逆向令牌。
        // key/region 同样只落在 local.properties（gitignore），公开仓库里退成空串，链路自动跳过
        buildConfigField("String", "AZURE_SPEECH_REGION", bakedField("azure.speechRegion"))
        buildConfigField("String", "AZURE_SPEECH_KEY", bakedField("azure.speechKey"))
        // 硅基流动 ASR（12-07 起为备选，默认换 Qwen3-ASR）：同上只落 local.properties，没配就退成空串
        buildConfigField("String", "SILICONFLOW_ASR_KEY", bakedField("siliconflow.asrKey"))
        // 阿里云百炼 Qwen3-ASR（owner 12-07 拍板换掉的转写服务）：dashscope.apiKey 必填，
        // dashscope.workspaceId 可选（不填走默认空间主域 dashscope.aliyuncs.com）；
        // asr.provider 选转写供应商：缺省=qwen3，填 siliconflow 切回旧的（对比/降级用）
        buildConfigField("String", "DASHSCOPE_API_KEY", bakedField("dashscope.apiKey"))
        buildConfigField("String", "DASHSCOPE_WORKSPACE_ID", bakedField("dashscope.workspaceId"))
        buildConfigField("String", "ASR_PROVIDER", bakedField("asr.provider"))
        // 扣子 Coze 智能体（owner 12-02 拍板：五项能力走托管智能体先跑通）。
        // token=个人中心 PAT（pat_ 开头）、bot_id=发布并开了 Agent-as-API 的那个 Bot。
        // 同样只落 local.properties（gitignore），公开仓库里退成空串 → CozeProvider.live=false →
        // 网关自动退回上面那条 maomao OpenAI 兼容端点，编得过、也能演示（只是没有那五项）。
        buildConfigField("String", "COZE_TOKEN", bakedField("coze.token"))
        buildConfigField("String", "COZE_BOT_ID", bakedField("coze.botId"))
        // 区域基址：国内 api.coze.cn、海外 api.coze.com；留空时代码用国内默认
        buildConfigField("String", "COZE_API_BASE", bakedField("coze.apiBase"))
        // 高德路径规划（Web 服务）的 key：同上只落 local.properties（gitignore 第 5 行）。
        // 没配就退成空串，导航卡照实说"这台包没配路线服务"、只给演示路线，
        // 不许悄悄把算路失败显示成"正在算"（docs/AMAP-ROUTE-2026-11-30.md §6）
        buildConfigField("String", "AMAP_KEY", bakedField("amap.key"))
        // **这是另一把 key，不是上面那把**。高德的 key 按「服务平台」分档，一个 key 只属于一档：
        // `amap.key` 是 **Web 服务**（静态图/算路 REST 用），地图 SDK 要的是 **Android 平台**那把，
        // 而且绑死「包名 + 签名证书 SHA-1」。把 Web 那把喂进 SDK，运行期就是 INVALID_USER_SCODE，
        // 表现是地图区域一片白、logcat 一句鉴权失败 —— 看着像代码错，其实是 key 的档位不对。
        // 没配就退成空串：地图页走「没 key」那一格说人话，静态图那张照旧能出。
        val amapAndroidKey = baked.getProperty("amap.android.key") ?: ""
        buildConfigField("String", "AMAP_ANDROID_KEY", bakedField("amap.android.key"))
        manifestPlaceholders["amapApiKey"] = amapAndroidKey
        // 数字钥匙正式凭据：owner 11-30 在多维表下令「正式的就是之前发你的，直接写入APP」，
        // 现场就不必每台手机手导一次配置文件（那是白送的失败面）。值仍只落 local.properties，
        // 仓库里不出现；应用私有目录里那份导入配置若存在则覆盖内置，换车/轮换 KEY 走这条路。
        // 风险照实记在 docs/APP-CHANGES-2026-11-30.md：反编译能拿走这把能熄火的钥匙
        buildConfigField("String", "DIGITALKEY_APPID", bakedField("digitalkey.appid"))
        buildConfigField("String", "DIGITALKEY_KEY", bakedField("digitalkey.key"))
        buildConfigField("String", "DIGITALKEY_IMEI", bakedField("digitalkey.imei"))
        buildConfigField("String", "DIGITALKEY_LICENSE", bakedField("digitalkey.licenseNumber"))
    }

    /**
     * **一把签名供两个变体用**（owner 12-03 拍板：以后只发一种包）。
     *
     * debug 之前吃 `~/.android/debug.keystore`，release 吃 `carpet-release.keystore` ——
     * 两把钥匙签出来的包在手机上互不兼容（实测证书 SHA-256 `1742c474…` vs `9d58de61…`），
     * 换变体装就得先卸载，而卸载会把本机状态整片清掉（配置、对话台账、保养单）。
     * 让 debug 复用同一把 `release`，切换就不再是卸载重装，owner 也就只需要收一个包。
     *
     * 三条不能糊：①〔SDK文〕没要求平台签名，platform 密钥要 AOSP 的那套，出了这条链子
     * 等于把系统权限交给一个 demo；②密钥从 `keystore.properties` 读，那文件不进版本库
     * （见下面的 verifyReleaseSigning）；③**没有 keystore 的机器上 debug 不许改成未签名**，
     * 否则 CI 和别人的笔记本上 `assembleDebug` 直接装不上 —— 所以这里按文件是否存在来挂。
     */
    signingConfigs {
        create("release") {
            rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
                val p = Properties().apply { f.inputStream().use { load(it) } }
                p.getProperty("storeFile")?.let { storeFile = rootProject.file(it) }
                p.getProperty("storePassword")?.let { storePassword = it }
                p.getProperty("keyAlias")?.let { keyAlias = it }
                p.getProperty("keyPassword")?.let { keyPassword = it }
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // 有 keystore 才挂：没有的机器（CI、别人笔记本）退回 AGP 默认的 debug keystore，
            // 免得 debug 变体变成"能编出来但装不上"那种更难查的状态
            if (rootProject.file("keystore.properties").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // AGP 9 内置 Kotlin 不再挂 kotlinOptions DSL；jvmTarget 跟 compileOptions 的 17 对齐

    /**
     * §5.2 的技术选型：**Jetpack Compose + Material 3，深色为默认**（车载夜间是主场景）。
     * 之前这一版 App 是纯代码搭的 View —— 那是演示控制台的形状，不是产品的形状。
     * Kotlin 2.0+ 的 Compose 编译器并进 Kotlin 发布流（org.jetbrains.kotlin.plugin.compose），
     * 版本跟 Kotlin 一致，composeOptions DSL 已废除。
     */
    buildFeatures {
        compose = true
        // 上面 defaultConfig 里的 buildConfigField 靠它生成 BuildConfig
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
        // 压缩原生库换取更小的下载包；minSdk 26 安装时会自动解压。
        jniLibs.useLegacyPackaging = true
    }

    /**
     * **截图 harness**（V1.10.1）。这台机器上没有手机也没有 emulator，所以"UI 乱不乱"这句
     * 我一直只能靠数学说 —— 而 §5.2 里"一屏密度""看着挤不挤"那半条恰恰是眼睛的活。
     * Robolectric 的 NATIVE 图形模式能在 JVM 里把 Compose 真画出来（不是影子绘制），
     * 于是 `captureToImage()` 出一张真 PNG。要它就必须带上资源：合并后的 manifest 与 R 都由它读。
     */
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    lint {
        // 白名单还没填真域名，别把"明文"这件事糊过去：让它继续报错，报给我们自己看
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core"))

    // 厂商给的 aar：没有 maven 坐标，只能按文件依赖（E.2 那两个包名，`com.example.*` 是原样）
    // ycbtsdk-release 是 TK8 宇宸戒指 SDK（owner 老工程 libs/ 同一份，331KB）：
    // 蓝牙权限我们 manifest 已全有；它字节码里 new Gson()，所以下面必须显式声明 gson
    implementation(files("libs/protocollibrary_1.0.0.aar", "libs/ephemerislibrary-release.aar", "libs/ycbtsdk-release.aar"))
    // aar 不传递依赖。protocollibrary 的 classes.jar 里全是 rxjava3，漏了它运行期才炸
    implementation("io.reactivex.rxjava3:rxjava:3.1.12")
    // ycbtsdk 用 com.google.gson.Gson 序列化回调 HashMap（javap 核实），和 owner 老工程同版本
    implementation("com.google.code.gson:gson:2.8.6")

    // 星迈/即米（Starmax）运动健康手表 SDK：官方 demo 包 androidsdksimple20250306.zip 里
    // app/src/main/libs/bluetoothsdk-release.aar 原样拷入（1,343,018 B）。它只做 Protobuf 命令帧
    // 编解码（StarmaxBleClient / StarmaxSend / MapStarmaxNotify），BLE 扫描连接那层要宿主自己写。
    // 依赖两条都是 aar 里 javap 核实过的、且不传递：
    //  - classes.jar 全是 io.reactivex.Single/Observable（RxJava2 的包名，和上面的 rxjava3 不是一套，
    //    两者包名不同可共存），漏了运行期 NoClassDefFoundError；
    //  - Notify$Reply 等是 com.google.protobuf.GeneratedMessageLite 子类，demo 用 protobuf-javalite 3.18.1。
    implementation(files("libs/bluetoothsdk-release.aar"))
    implementation("io.reactivex.rxjava2:rxjava:2.2.21")
    implementation("com.google.protobuf:protobuf-javalite:3.18.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    /**
     * **高德可交互地图 SDK**（owner 12-04：「导航和地图还是太山寨了，换成像高德一样的可交互地图」）。
     *
     * 三条实称过的事实，决定了这里为什么是一个**我们自己封的 aar**而不是 Maven 坐标：
     *  - Maven Central 上 `com.amap.api:3dmap:10.0.600` 发的是 **jar**（同一个坐标的 .aar 是 404），
     *    而 AGP 对普通 jar 只做 dex —— jar 里 `lib/<abi>/` 下那两颗 `.so` 和 `assets` 下那 170 个文件
     *    **都不会进 APK**。
     *    直接引坐标的结果是"编译过、装得上、地图区纯白"，正好是最难查的那一类。所以按厂商那两个 aar
     *    同一条路走：`tools/wrap_amap_aar.py` 把 jar 拆成 classes.jar + jni/ + assets/ 封成 aar。
     *  - 体积（从 jar 里逐项称的）：arm64 那颗 .so 未压缩 **19,530 KB**、deflate 后 7,494 KB；
     *    assets 170 个文件未压缩 3,097 KB；字节码 3,026 KB。封出来的 aar 落盘 12,062,433 B。
     *    下面 packaging 块里 `useLegacyPackaging=true` 是这版 APK 能把 .so 压着放的原因，别关掉。
     *  - **只搬 arm64-v8a**：上面 abiFilters 已经只有这一档，真机也是 arm64。jar 里那颗 v7a 是 13,097 KB，
     *    封进来纯属白占 —— 别为"兼容性"把它加回去。
     *
     * 另外两条这个 jar 不会替我们做的事：key 那行 `meta-data` 和权限得自己写在 App 的 manifest 里；
     * aar 的包名**不能**用 `com.amap.api.map3d` —— jar 自带那 9 个 R 类就在那个包下，AGP 又要按
     * aar 包名再生成一份 R，两边同名会让 `AarToClassTransform` 直接报 "already contains entry"。
     */
    implementation(files("libs/amap-3dmap-10.0.600.aar"))

    // 对话台账落盘（APP-OPENSOURCE-BASICS.md §2，THIRD-PARTY.md 有记账）。
    // room-ktx 的 suspend DAO 扩展不缺它也编得过，但 loadRecent 走 Flow 的口径要它，一并声明
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // 配置键值落盘（MaintStore 的 SharedPreferences 退役，§2，THIRD-PARTY.md 有记账）
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // §5.2 选型：Compose + Material 3。BOM 统一版本，别在单个 artifact 上写版本号（写了也不生效）
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // 按压反馈的颜色住在这个包里（material3 1.2.1 只是运行时依赖它，编译期拿不到）。
    // 不显式声明就换不掉它默认的 ripple 色，而默认色正是 colorScheme.primary
    implementation("androidx.compose.material:material-ripple")
    // 图标一律用官方 Material 图标集，不再自己画 vector ——
    // 自绘的那批既没有官方网格对齐，也撑不起"卫星/围栏/待补发"这些语义
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    // ViewModel 拿在 composable 手里要靠这个：viewModel {} 的入口住在这个包，
    // runtime-compose 只有 collectAsStateWithLifecycle，不给 VM 的获取通道
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // 只在 debug 变体里注册一个空 Activity 供 Compose 测试规则宿主使用（release 包不受影响）
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    /**
     * 截图那一套走的是 **JUnit 4**（`AndroidJUnit4` + `createComposeRule` 两个都是 4 的 Rule），
     * 而本模块跑在 JUnit Platform 上，所以必须挂 vintage 引擎，否则测试会被"发现不到"而静默跳过 ——
     * 静默跳过的测试看起来和全绿一模一样，是最坏的一种假阳性。
     */
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.5.0")
    testImplementation("androidx.test.ext:junit:1.1.5")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.compose.ui:ui-test-manifest")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.10.2")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Robolectric 的 android-all jar 默认直连 Maven Central，这台机器拖死（jstack 实锤：fetchArtifact parking）。
    // 走阿里云镜像；首次拉完落 ~/.m2 后面就快了
    systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/public")
    systemProperty("robolectric.dependency.repo.id", "aliyun")
    // 扣子积分止损（2026-12-15）：测试 JVM 禁真出网 —— 带真 token 的请求一发都不许出门。
    // 见 core 的 assertRealAiNetworkAllowed()；测试要答话就注假 provider（AppRuntime.modelProvider）
    systemProperty("carpet.demo.blockRealAi", "1")
}

tasks.register("verifyCleartextPolicy") {
    group = "verification"
    description = "在 merger 产物上确认：明文默认关闭，只有白名单域名例外"
    doLast {
        val merged = fileTree(layout.buildDirectory.asFile.get())
            .matching { include("**/merged_manifest/debug/**/AndroidManifest.xml") }
            .files.firstOrNull()
            ?: error("没找到 merger 输出的 manifest —— 先跑一次 :app:processDebugMainManifest")
        val xml = merged.readText()
        require(!xml.contains("""usesCleartextTraffic="true"""")) {
            """合并后的 manifest 里明文是开的。星历那个 aar 自己带了 usesCleartextTraffic="true"，""" +
                """被它顶掉就等于把"只按域名放行"这条整体作废（E.10 #9）"""
        }
        require(xml.contains("networkSecurityConfig=")) {
            "合并后的 manifest 没挂 networkSecurityConfig，白名单文件成了没人读的摆设"
        }
        require(xml.contains("""minSdkVersion="26"""")) {
            "minSdk 被谁改回去了：星历 SDK 要 26，装在 24/25 上是 libdecodeutil.so 起不来"
        }
        logger.lifecycle("明文策略：默认关闭 + 白名单文件生效，minSdk 26 ✅")
    }
}

// 出包顺带就把这条查了，别指望人记得单独跑
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("verifyCleartextPolicy") }

/**
 * **A-2「备份面关掉」的取证处**（`docs/TWIN-MEMORY-IA-2026-12-13.md` §9，owner 12-13 拍板的批 A 硬门槛）。
 * 和 [verifyCleartextPolicy] 同一个道理：查**合并产物**而不是源文件 —— 厂商 aar 也允许写
 * `allowBackup="true"`，源文件绿着、装机行为却还是"能备份"，这种缝只有 merger 输出看得见。
 */
tasks.register("verifyBackupPolicy") {
    group = "verification"
    description = "在 merger 产物上确认：allowBackup=false，且两份备份排除文件真的挂上了"
    doLast {
        val merged = fileTree(layout.buildDirectory.asFile.get())
            .matching { include("**/merged_manifest/debug/**/AndroidManifest.xml") }
            .files.firstOrNull()
            ?: error("没找到 merger 输出的 manifest —— 先跑一次 :app:processDebugMainManifest")
        val xml = merged.readText()
        require(xml.contains("""android:allowBackup="false"""")) {
            """备份面是开着的（allowBackup 不是 false）。合并后的清单一旦被某个 aar 顶成 true，""" +
                """chat.db / memory.db / SharedPreferences（含 ai_key）就能被整机备份搬走"""
        }
        require(!xml.contains("""android:allowBackup="true"""")) {
            "合并产物里出现了 allowBackup=\"true\"：说明有库的属性赢了，A-2 等于没做"
        }
        require(xml.contains("android:dataExtractionRules=")) {
            "清单没挂 dataExtractionRules（API 31+ 读这一份），排除文件成了摆设"
        }
        require(xml.contains("android:fullBackupContent=")) {
            "清单没挂 fullBackupContent（API 30 及以下读这一份），排除文件成了摆设"
        }
        listOf("backup_rules.xml", "data_extraction_rules.xml").forEach { name ->
            val f = file("src/main/res/xml/$name")
            require(f.exists()) { "缺 res/xml/$name：manifest 挂了一个不存在的文件，装机才会发现" }
            require(f.readText().contains("<exclude")) { "$name 里一条 exclude 都没有，等于没写" }
        }
        logger.lifecycle("备份策略：allowBackup=false + 云备份/迁移双排除，minSdk 侧文件齐 ✅")
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("verifyBackupPolicy") }

/**
 * 凭据加密这面的尺子（工单 `reczz28ksPtWittM`，判据 owner 12-13 拍）：
 * ① 主源码不许再把密钥明文写进 SharedPreferences；② 密钥那一路必须过 AndroidKeyStore；
 * ③ 新的 `secrets` prefs 文件不能变成一条反向的"备份里带 key"通道。
 * 真机 Keystore 能不能解回旧密文（覆盖安装）不在这条里称 —— 那是现场称的活，这里只钉代码形状。
 */
val verifyKeystorePolicy by tasks.registering {
    group = "verification"
    description = "确认：ai_key 不再明文进 prefs、密钥走 AndroidKeyStore 封装、secrets 文件不在备份放行面里"
    doLast {
        val main = file("src/main/kotlin")
        require(main.exists()) { "找不到主源码目录，这条核验没意义：$main" }
        val kt = main.walkTopDown().filter { it.extension == "kt" }.toList()
        val plaintextWrites = kt.flatMap { f ->
            Regex("""putString\(\s*(KEY_AI_KEY|"ai_key")""").findAll(f.readText())
                .map { "${f.name}:${it.value}" }.toList()
        }
        require(plaintextWrites.isEmpty()) {
            "主源码把密钥明文写回了 SharedPreferences：$plaintextWrites（只能走 SecretVault.put）"
        }
        val readers = kt.flatMap { f ->
            Regex("""getString\(\s*KEY_AI_KEY""").findAll(f.readText()).map { f.name }.toList()
        }
        require(readers.size <= 1) {
            "ai_key 的明文读点超过一处（$readers）—— 除一次性迁移外不该再有人读它"
        }
        val vault = file("src/main/kotlin/com/carpet/satdemo/app/SecretVault.kt")
        require(vault.exists()) { "缺 SecretVault.kt：密钥封装的口子没了" }
        val vt = vault.readText()
        require(vt.contains("AndroidKeyStore")) { "SecretVault 没接 AndroidKeyStore（判据①③靠它）" }
        require(vt.contains("AES/GCM/NoPadding")) { "SecretVault 不是 AES-GCM 认证加密" }
        require(!vt.contains("ENCRYPTION_PADDING_PKCS7")) { "GCM 模式下不该出现 PKCS7 填充" }
        val rules = file("src/main/res/xml/backup_rules.xml").readText()
        val extraction = file("src/main/res/xml/data_extraction_rules.xml").readText()
        require(rules.contains("""path="secrets.xml"""")) {
            "backup_rules.xml 没显式排除 secrets.xml：哪天 allowBackup 被顶回 true，密文就跟着上云"
        }
        require(extraction.contains("""<exclude domain="sharedpref" />""")) {
            "data_extraction_rules.xml 不再整域排除 sharedpref：判据②（不走系统备份恢复）被破"
        }
        logger.lifecycle("凭据策略：ai_key 零明文写入 + Keystore 封装 + secrets 不在放行面 ✅")
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("verifyKeystorePolicy") }

/**
 * **这条是给 V1.8 那次闪退补的**。根因是 `:core` 里用了 JDK 11 的 `java.net.http.HttpClient`
 * —— Android 没有这个包，而它在 `Application.onCreate` 的装配链上，一点开就 `NoClassDefFoundError`。
 * 编译、`:core` 单测、桌面彩排台、`:app:lintDebug` 四层全拦不住（前三层跑在 JDK 17 上，
 * lint 不分析依赖模块的 Kotlin 源）。**这道鸿沟只在"打完包"之后才存在**，所以尺子必须挂在出包之后，
 * 拿 APK 的字节去对厂商的 android.jar —— 靠人记得单独跑，就一定会有那天不跑。
 */
val verifyApkAndroidCompat by tasks.registering {
    group = "verification"
    description = "对 APK 字节核 android.jar：包里出现 Android 没有的 java.*/javax.* 就红"
    doLast {
        val apk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        require(apk.exists()) { "还没有 debug 包可查：先跑 :app:assembleDebug" }
        // AGP 9 新 DSL 摘掉了 sdkDirectory；SDK 路径直接读 local.properties（这台机器的 sdk.dir 在那儿）
        val sdkRoot = runCatching {
            Properties().apply { rootProject.file("local.properties").inputStream().use { load(it) } }
                .getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: ""
        }.getOrDefault("")
        // AGP 9 的 minor 版 DSL 下 `android.compileSdk` 只剩大版本（37），而装的是 platforms/android-37.2，
        // 且 `compileSdkVersion` 在这个 DSL 里是 setter 不是可读属性。原来拼 "android-$compileSdk"
        // 在 37.x 上必然找不到 jar —— 12-13 第一次把 assembleDebug 放进闸门才撞出来。
        // 改成按大版本在这台机器**实际装着**的 platform 里取最高 minor 版；取不到就红，不许悄悄跳过。
        val major = "${android.compileSdk}"
        val jar = File(sdkRoot, "platforms").listFiles { f -> f.isDirectory }
            ?.filter { it.name == "android-$major" || it.name.startsWith("android-$major.") }
            ?.filter { File(it, "android.jar").exists() }
            ?.sortedByDescending { it.name }
            ?.firstOrNull()
            ?.let { File(it, "android.jar") }
        require(jar != null) {
            "找不到 android.jar（$sdkRoot/platforms 下没有 android-$major[.x] 带 jar）" +
                " —— 它是这条核验的对照组，缺它就是没查"
        }
        val script = rootProject.file("tools/dex_vs_android.py")
        // Gradle 9 摘掉了 Project.exec，改走 ProcessBuilder（语义不变：探测失败不算过，只喊出来）
        // 没 python 的机器（CI、别人笔记本）上不能把出包顶死，但必须喊出来，不能让"跳过"长得像"通过"
        val py = listOf("python", "python3", "py").firstOrNull { name ->
            runCatching {
                ProcessBuilder(name, "--version").redirectErrorStream(true).start()
                    .waitFor() == 0
            }.isSuccess
        }
        if (py == null) {
            logger.warn("!! 这台机器上没有 python，APK↔android.jar 的核验**没跑**。别把它当成过了。")
        } else {
            // 退出码必须接住：只 inheritIO 不判就是"喊完还是绿的"，一条不会红的核验等于没核验（12-13 实称出来的）
            val code = ProcessBuilder(py, script.absolutePath, apk.absolutePath, jar.absolutePath)
                .inheritIO().start().waitFor()
            require(code == 0) {
                "APK↔android.jar 核不过（退出码 $code）：包里有 Android 自己没提供的 java.*/javax.*，" +
                    "明细见 tools/dex_vs_android.py 的输出"
            }
        }
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("verifyApkAndroidCompat") }

/**
 * 出包前把"不许平台签名"这条钉住：`./gradlew :app:verifyReleaseSigning assembleRelease`。
 * 它现在只是注释和约定，而约定这东西在赶工那天最容易破 ——
 * 有人为了拿系统权限去刷 `platform.x509.pem`，改的还是一行配置，review 时最难看出来。
 *
 * 故意不挂在 `check` 上：`check` 要在没密钥的机器（CI、别人笔记本）上也能跑。
 */
val verifyReleaseSigning by tasks.registering {
    group = "verification"
    description = "确认 release 用的是普通 keystore，不是 AOSP 平台密钥"
    doLast {
        val cfg = android.signingConfigs.getByName("release")
        val file = cfg.storeFile
        require(file != null) {
            "release 没配 keystore.properties —— 宁可不出包，也别出一个用 debug 密钥签的\"正式版\""
        }
        val path = file.absolutePath.lowercase()
        require(!path.contains("platform")) {
            "签名密钥路径里出现 platform：这个 App 不要 AOSP 平台密钥（E.10 #9 的\"普通签名\"）"
        }
        require(file.exists()) { "keystore 不存在：$file" }
        logger.lifecycle("release 签名：${file.name}（普通 keystore）")
    }
}

/**
 * **交付只认这一个文件**（owner 12-03：以后别发两种包，我每次还得卸载重装）。
 *
 * 之所以做成任务而不是口头约定：这两天真出过事 —— debug 与 release 是两把钥匙签的，
 * 手机认定它们是两个不同的应用，换变体装必须先卸载，而卸载会把本机状态整片清掉
 * （导过的配置、对话台账、保养单）。owner 拿到的文件一旦有两个，出事的是他那边。
 *
 * 于是这里做三件事：把 release 产物按版本号落到仓库根 `dist/`（`*.apk` 已被 gitignore 挡住，
 * 不进库）、报尺寸（**只报不拦** —— 30MB 那条线 12-03 由 owner 撤了）、报出**这把签名的证书指纹**。
 * 指纹是给自己看的尺子：装机时手机上/`apksigner` 读出的 SHA-256 必须与这里印的同一个，
 * 不一样就说明这台机器在用一个没统一的 keystore —— 那正是卸载重装那个坑的源头。
 *
 * 故意**不**挂在 `check` 上：`check` 要在没有 keystore 的机器上也能跑（同 verifyReleaseSigning）。
 */
val packageDemoApk by tasks.registering {
    group = "distribution"
    description = "出唯一交付包：dist/carpet-demo-<versionName>.apk + 尺寸 + MD5 + 证书指纹"
    dependsOn("assembleRelease", "verifyReleaseSigning")

    val version = android.defaultConfig.versionName ?: error("defaultConfig.versionName 没填，包名没法定")
    val src = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    // 沿用仓库里 dist/ 已有的前缀，但**不再带 -debug/-release 后缀**：那种文件名本身就在暗示
    // 「有两种包可发」，而 owner 12-03 要的正是只留一种
    val dst = rootProject.file("dist/carpet-sat-demo-$version.apk")
    inputs.file(src)
    outputs.file(dst)

    doLast {
        val apk = src.get().asFile
        require(apk.exists()) { "没有 release 产物：$apk —— assembleRelease 没跑成" }
        val bytes = apk.readBytes()
        // **这里不拦尺寸**：30MB 那条线在 12-03 被 owner 撤了（「是谁设的线？我觉得没必要设线」——
        // 台账里查无出处，是我自设的纪律）。尺寸仍然要**报**：引 SDK 之后它变了 2 倍，
        // 现场得知道自己装的是什么，但"多大算超"这次不由构建脚本替 owner 决定。
        dst.parentFile?.mkdirs()
        dst.outputStream().use { it.write(bytes) }
        val md5 = MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        logger.lifecycle("唯一交付包：${dst.absolutePath}")
        logger.lifecycle("  尺寸=${bytes.size} B（1.29.35 是 12,958,121 B）  MD5=$md5")
        logger.lifecycle("  debug 包不再发给 owner：apps/android/build/outputs/apk/debug/ 只是本机自测产物")

        val cfg = android.signingConfigs.getByName("release")
        val store = cfg.storeFile
        if (store == null || !store.exists()) {
            logger.warn("!! 这台机器没有 keystore.properties —— 打不出交付包，且本机 debug 包用的是默认调试钥匙，" +
                "与正式包不是同一把签名，别拿它当包发出去")
        } else {
            val pw = (cfg.storePassword ?: "").toCharArray()
            val ks = listOf("PKCS12", "JKS").firstNotNullOfOrNull { type ->
                runCatching {
                    KeyStore.getInstance(type).apply { store.inputStream().use { load(it, pw) } }
                }.getOrNull()
            } ?: error("keystore 读不开：$store")
            val alias = cfg.keyAlias ?: error("keyAlias 没配")
            val cert = ks.getCertificate(alias) ?: error("keystore 里没有别名 $alias")
            val fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString("") { "%02x".format(it) }
            logger.lifecycle("  签名证书 SHA-256=$fp（装机时与 apksigner 读出的这个值对一下）")
        }
    }
}
