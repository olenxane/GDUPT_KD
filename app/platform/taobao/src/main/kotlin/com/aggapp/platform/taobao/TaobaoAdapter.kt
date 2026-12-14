package com.aggapp.platform.taobao

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.PlatformError
import com.aggapp.core.model.TrackPoint
import com.aggapp.platform.api.AppLog
import com.aggapp.platform.api.CapturedRequest
import com.aggapp.platform.api.CredentialRefresher
import com.aggapp.platform.api.LoginMode
import com.aggapp.platform.api.PlatformAdapter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 淘宝（菜鸟驿站）适配器 —— mtop 协议直调 + 真机 WebView 登录。
 *
 * 登录（2026-12-09 改造）：真机 WebView 打开官方 H5 登录页（TbWebviewLoginActivity），
 *   用户在真实浏览器环境完成短信验证/风控，收割 .taobao.com 全量 Cookie 后
 *   completeWebviewLogin 探测落库。原短信协议登录（§3.4）已移除——阿里风控对零指纹
 *   协议会话宽限期从天级压缩到秒级（cookie2/unb 落地后 mtop 即刻 SESSION_EXPIRED），
 *   协议层无解（详见 2026-12-08 调试日志复盘）。
 *
 * mtop 直调（§5.2/§5.4/§7，参考 taobao/js/fetch_idcode.js）：
 *   sign = MD5(token & t & appKey & data)，token 取 _m_h5_tk 下划线前 32 位，appKey=12574478；
 *   首调 FAIL_SYS_TOKEN_EMPTY 换网关下发的新 token 重试一次（两段式）。
 *   Node 直调带全量 Cookie（含 httpOnly）+ Referer 已验证全链路可行；Android OkHttp 可直接读取
 *   httpOnly Cookie（Node/WebView 读不到的限制不存在），登录态存于 Credential.token 原样携带。
 *   若线上报 FAIL_SYS_ILLEGAL_ACCESS（网关要求页面上下文 lib.mtop），需降级 WebView 注入方案（§5.4.1）。
 */
@Singleton
class TaobaoAdapter @Inject constructor() : PlatformAdapter, CredentialRefresher {
    override val platform = Platform.TAOBAO
    // 2026-12-09：短信协议登录被风控定向收紧（零指纹客户端会话创建后秒级 SESSION_EXPIRED），
    // 登录改走真机 WebView 官方 H5 页（TbWebviewLoginActivity）；协议链路类保留作参考但不再接线
    override val loginMode = LoginMode.WEBVIEW

    override fun latestCredential(cred: Credential): Credential? =
        mtop.rotatedCookie(cred)?.let { cred.copy(token = it) }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(com.aggapp.platform.api.NetDebug.interceptor) // debug 包请求日志（淘宝登录链路重点）
        .build()

    private val mtop = TaobaoMtopClient(http)

    /** 调试导出：协议登录链路已移除（2026-12-09），保留本节占位说明 */
    fun debugSessionDump(): String =
        "短信协议登录链路已于 2026-12-09 移除（风控对零指纹会话秒级销毁），现走真机 WebView 登录，无协议中间态"

    /**
     * 真机 WebView 登录收尾（2026-12-09 新链路）：TbWebviewLoginActivity 已在真实 WebView
     * 环境中完成官方 H5 登录并收割 .taobao.com 全量 Cookie。这里组装 Credential 并做
     * mtop 轻量探测（getTimeStamp）验证登录态真实可用——cookie2/unb 在但会话无效时
     * （NeedRelogin）不落库，防止把死凭据当登录成功。
     */
    suspend fun completeWebviewLogin(webviewCookieHeader: String): Credential {
        val cookies = TaobaoCookieStore.parse(webviewCookieHeader)
        if (cookies["cookie2"].isNullOrBlank() || cookies["unb"].isNullOrBlank()) {
            AppLog.e("TB", "webview login complete: cookie missing | len=${webviewCookieHeader.length}")
            throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                "WebView 登录后 Cookie 缺 cookie2/unb，请在弹窗中完成登录",
            )
        }
        val cred = buildSmsCredential(cookies, "")
        val alive = try {
            mtop.request(cred, API_ALIVE_PROBE, "1.0", "{}")
            true
        } catch (e: PlatformError.NeedRelogin) {
            false
        }
        AppLog.d("TB", "webview login complete: unb=${cookies["unb"]} probe(alive)=$alive")
        if (!alive) {
            throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                "登录态探测失败（cookie2/unb 已落地但会话无效），请重试",
            )
        }
        return cred
    }

    /** 凭据组装：全量 Cookie 存 token；extra 落 unb/_m_h5_tk/tracknick/mobile（§3.3 字段表） */
    private fun buildSmsCredential(cookies: TaobaoCookieStore, phone: String): Credential = Credential(
        platform = platform,
        token = cookies.header(), // 全量 Cookie 原样保存，mtop 直调必须带齐（§9.3）
        extra = mapOf(
            "unb" to (cookies["unb"] ?: ""),
            "_m_h5_tk" to (cookies["_m_h5_tk"] ?: ""), // 登录时可能尚未下发，mtop 两段式会自动补
            "tracknick" to (cookies["tracknick"] ?: ""), // URL 编码昵称，展示用
            "mobile" to phone,
        ),
        capturedAt = System.currentTimeMillis(),
    )

    /** 协议短信登录已移除（2026-12-09，风控秒级销毁零指纹会话）：loginMode 为 WEBVIEW，接口方法不再接线 */
    override suspend fun sendSmsCode(phone: String) {
        throw PlatformError.ParseFailed(Platform.TAOBAO, "淘宝已改用 WebView 登录，请从登录页进入")
    }

    /** 同上：协议短信登录已移除 */
    override suspend fun loginWithSmsCode(phone: String, smsCode: String): Credential {
        throw PlatformError.ParseFailed(Platform.TAOBAO, "淘宝已改用 WebView 登录，请从登录页进入")
    }

    /** WebView 登录入口：官方 H5 登录页（与 TbWebviewLoginActivity.LOGIN_URL 一致） */
    override fun loginUrl(): String = "https://login.m.taobao.com/login.htm"

    /** WebView 兜底登录判定（§3.3 幂等规则）：cookie2 与 unb 同时非空 → 登录成功 */
    override fun detectLoginSuccess(req: CapturedRequest, cookies: Map<String, String>): Credential? {
        val cookie2 = cookies["cookie2"]
        val unb = cookies["unb"]
        if (cookie2.isNullOrBlank() || unb.isNullOrBlank()) return null
        return Credential(
            platform = platform,
            token = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" },
            extra = mapOf(
                "unb" to unb,
                "_m_h5_tk" to (cookies["_m_h5_tk"] ?: ""),
                "tracknick" to (cookies["tracknick"] ?: ""),
            ),
            capturedAt = System.currentTimeMillis(),
        )
    }

    /** 登录态校验（§4/§5.3）：mtop search.getTimeStamp 轻量探测，needLogin=true 下会话失效即
     *  FAIL_SYS_SESSION_EXPIRED → NeedRelogin → false；网络/解析类错误按 §4.4 原样抛给上层。 */
    override suspend fun checkAlive(cred: Credential): Boolean {
        return try {
            mtop.request(cred, API_ALIVE_PROBE, "1.0", "{}")
            true
        } catch (e: PlatformError.NeedRelogin) {
            false
        }
    }

    /** 身份码（§5.2 直调 mtop）：mtop.cainiao.pickup.identity.getIdentityMessage（v=1.0，data={}）。
     *  返回 XNST 前缀动态码（每次调用不同、无静态段），码内容为字符串 → 本地 ZXing 渲染 QR；
     *  响应无显式时效字段，按页面行为取 180s 级刷新周期。 */
    override suspend fun fetchIdentityCode(cred: Credential): IdentityCode {
        val json = mtop.request(cred, API_IDENTITY_MESSAGE, "1.0", "{}")
        // 响应结构（§5.2 脱敏样例）：data.data.{identityCode, accountName, phone}
        val content = (((json["data"] as? JsonObject)?.get("data") as? JsonObject)
            ?.get("identityCode") as? JsonPrimitive)
            ?.content
            ?.takeIf { it.isNotBlank() }
            ?: throw PlatformError.ParseFailed(Platform.TAOBAO, "身份码响应缺 identityCode 字段")
        return IdentityCode(
            platform = platform,
            type = CodeType.QR,
            content = content,
            expireAt = System.currentTimeMillis() + IDENTITY_CODE_TTL_MILLIS,
        )
    }

    /**
     * 快递列表（taobao.md §6 实测）：mtop.cainiao.pickup.search.queryMultiStationPackages
     * data {stationType:"XY", pageNo, pageSize}；响应按站点聚合。**2026-09-27 实测真实结构**：
     * stationPackageAssembleList[].stationMessageDTO（站点信息）
     *   + groupList[].certainPickupWaybillList[]{waybillNo, pickupCode, stationId, upCpCode,
     *     receiverName, privacyNumber, collectionTime, pickedWaybill, status, ...}
     * （实测样例：运单号 79144370359463 直出 pickupCode "22-5-7603"）。
     */
    override suspend fun fetchExpressList(cred: Credential, page: Int): List<ExpressItem> {
        val json = mtop.request(
            cred,
            API_QUERY_MULTI_STATION_PACKAGES,
            "1.0",
            """{"stationType":"XY","pageNo":$page,"pageSize":$PAGE_SIZE}""",
        )
        val data = json["data"] as? JsonObject ?: return emptyList()
        val assemble = (data["data"] as? JsonObject)?.get("stationPackageAssembleList") as? JsonArray
            ?: return emptyList()
        val out = mutableListOf<ExpressItem>()
        for (stationEl in assemble) {
            val station = stationEl as? JsonObject ?: continue
            val meta = station["stationMessageDTO"] as? JsonObject ?: JsonObject(emptyMap())
            // 驿站名以站点级 meta 为准（上游 v1.0.10 修复：pkg 级 stationName 常缺失或不一致，
            // 显示错误源于误用包裹级字段；站点级 stationMessageDTO.stationName 才是官方名）
            val stationName = meta.str("stationName") ?: meta.str("name")
                ?: station.str("stationName") ?: "菜鸟驿站"
            val stationAddress = meta.str("stationAddress") ?: meta.str("address")
            for (pkgEl in collectPackages(station)) {
                val pkg = pkgEl as? JsonObject ?: continue
                val trackingNo = pkg.str("waybillNo") ?: continue
                // 状态判断依据（上游 v1.0.10，按可靠性排序）：
                // 1. status（"3"=待取在站，其他=已取出库）——但实测滞留件签收后 status 仍为 "3"
                // 2. signTime 有值 = 已签收/已取出（实测待取件无此字段，滞留件带 signTime 且 status 仍为 "3"）
                // 3. pickedWaybill 兜底（字段不稳定，实测双向都可能出错）
                val status = pkg.str("status")
                val picked = (status != null && status != STATUS_WAIT_PICKUP) ||
                    pkg.str("signTime") != null ||
                    pkg.str("pickedWaybill") == "true"
                out += ExpressItem(
                    id = trackingNo, // 菜鸟列表以运单号为主键（fetchPickupCode 入参）
                    platform = Platform.TAOBAO,
                    station = stationName, // 站点级官方名，不用 pkg 级（实测缺失/不一致）
                    stationAddress = stationAddress,
                    trackingNo = trackingNo,
                    pickupCode = pkg.str("pickupCode"),
                    // nickName 是添加来源标记（如"运单号添加"），不是商品名，哨兵值不进 summary
                    summary = pkg.str("nickName")
                        ?.takeIf { it.isNotBlank() && it !in ExpressItem.SUMMARY_SENTINELS },
                    // 入库图（上游 v1.0.10，详情弹窗头部展示）
                    imageUrl = pkg.str("inStorePicUrl") ?: pkg.str("picUrl"),
                    status = if (picked) ExpressStatus.PICKED else ExpressStatus.WAIT_PICKUP,
                    arrivedAt = pkg.str("collectionTime")?.parseTime(),
                    fetchDeadline = null,
                    raw = pkg.toString(),
                )
            }
        }
        return out
    }

    /** 收集站点下的包裹（真实路径 groupList[].certainPickupWaybillList[]；兼容旧候选键） */
    private fun collectPackages(station: JsonObject): List<JsonElement> {
        val groups = station["groupList"] as? JsonArray
        if (groups != null) {
            val out = mutableListOf<JsonElement>()
            for (g in groups) {
                val list = (g as? JsonObject)?.get("certainPickupWaybillList") as? JsonArray
                if (list != null) out.addAll(list)
            }
            return out
        }
        return PKG_LIST_KEYS.firstNotNullOfOrNull { key ->
            (station[key] as? JsonArray)?.takeIf { it.isNotEmpty() }
        } ?: emptyList<JsonElement>()
    }

    /** "2026-09-27 16:45:14" → epoch 毫秒（本地时区）；解析失败返回 null */
    private fun String.parseTime(): Long? = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).parse(this)?.time
    } catch (_: Exception) {
        null
    }

    /**
     * 取件码（taobao.md §6/§6.3 v1.3 实测链路）：
     * ① 列表直出：queryMultiStationPackages 主路径带完整 pickupCode，命中即返回、无需额外请求；
     * ② 按运单号查兜底：multiOneSearch（实测关键字段 searchValue）确认包裹在站待取
     *    （status="3"；"4"=已取不出列表；查无此单走业务码）→ 再调①列表拿完整码。
     *    ⚠️ multiOneSearch 响应的 pickupCode 脱敏为 ***，绝不可直接采用，必须回列表获取。
     */
    override suspend fun fetchPickupCode(cred: Credential, expressId: String): PickupCode? {
        if (expressId.isBlank()) return null
        // ① 列表内查找（直出完整 pickupCode）
        listPickupCode(cred, expressId)?.let { return it }
        // ② 按运单号查（multiOneSearch，§6.3 实测入参）：在站待取才回列表补码
        return try {
            val ts = System.currentTimeMillis()
            val data = """{"searchValue":"$expressId","stationType":"XN","source":"DEFAULT",""" +
                """"traceId":"$ts-${randomTrace()}","stationCode":"POINT_0",""" +
                """"searchKey":"ST_${ts}_POINT_0_${(0..999).random()}"}"""
            val json = mtop.request(cred, API_MULTI_ONE_SEARCH, "1.0", data)
            // 实测响应路径 data.data.pkgResultResps[].certainPickupWaybillList[]
            val pkgs = (((json["data"] as? JsonObject)?.get("data") as? JsonObject)
                ?.get("pkgResultResps") as? JsonArray).orEmpty()
                .mapNotNull { ((it as? JsonObject)?.get("certainPickupWaybillList") as? JsonArray) }
                .flatten()
                .mapNotNull { it as? JsonObject }
            if (pkgs.none { it.str("status") == STATUS_WAIT_PICKUP }) return null // 已取/查无 → 列表必无
            listPickupCode(cred, expressId)
        } catch (e: PlatformError.ParseFailed) {
            null // waybill-5047 等业务码 → 查不到
        }
    }

    /**
     * 快递详情（上游 v1.0.10，taobao.md §6.4，2026-10-24 实测）：mtop.cainiao.pickup.query.logicdetail。
     * 入参 stationId/stationType/cpCode 只能取自列表项原始 JSON（raw），缺任一降级返回 null；
     * 响应 pkgBasicInfo（pkgStatus/signTimeDesc/脱敏收件人）+ pkgLogicDetailList 倒序完整时间线。
     */
    override suspend fun fetchDetail(cred: Credential, item: ExpressItem): ExpressDetail? {
        val no = item.trackingNo?.takeIf { it.isNotBlank() } ?: return null
        val raw = item.raw?.let { r -> runCatching { Json.parseToJsonElement(r).jsonObject }.getOrNull() }
            ?: return null
        val stationId = raw.str("stationId") ?: return null
        val cpCode = raw.str("upCpCode") ?: return null
        val stationType = raw.str("stationType") ?: "YZ"
        val data = """{"stationId":"$stationId","stationType":"$stationType","mailNo":"$no",""" +
            """"cpCode":"$cpCode","bizVersion":"3.6"}"""
        val json = mtop.request(cred, API_LOGIC_DETAIL, "1.0", data)
        val inner = (json["data"] as? JsonObject)?.get("data") as? JsonObject ?: return null
        val basic = inner["pkgBasicInfo"] as? JsonObject
        val tracks = (inner["pkgLogicDetailList"] as? JsonArray).orEmpty().mapNotNull { el ->
            val n = el as? JsonObject ?: return@mapNotNull null
            TrackPoint(
                opName = n.str("currentStatus"),
                opTime = n.str("timeNode"),
                description = n.str("traceDesc"),
            )
        }
        if (tracks.isEmpty() && basic == null) return null
        return ExpressDetail(
            trackingNo = no,
            statusDesc = basic?.str("pkgStatus") ?: basic?.str("signTimeDesc"),
            courier = raw.str("upCpCode") ?: raw.str("cpCode"),
            goodsName = item.summary,
            goodsImage = raw.str("inStorePicUrl") ?: item.imageUrl,
            tracks = tracks,
            receiver = basic?.str("name"),
        )
    }

    /** 列表内按运单号查找完整取件码（queryMultiStationPackages 翻页；脱敏 *** 视为无码） */
    private suspend fun listPickupCode(cred: Credential, expressId: String): PickupCode? {
        for (page in 1..PICKUP_PROBE_PAGES) {
            val json = mtop.request(
                cred,
                API_QUERY_MULTI_STATION_PACKAGES,
                "1.0",
                """{"stationType":"XY","pageNo":$page,"pageSize":$PAGE_SIZE}""",
            )
            val assemble = (((json["data"] as? JsonObject)?.get("data") as? JsonObject)
                ?.get("stationPackageAssembleList")) as? JsonArray ?: break
            if (assemble.isEmpty()) break
            for (stationEl in assemble) {
                val station = stationEl as? JsonObject ?: continue
                for (pkgEl in collectPackages(station)) {
                    val pkg = pkgEl as? JsonObject ?: continue
                    if (pkg.str("waybillNo") == expressId) {
                        val code = pkg.str("pickupCode")
                        if (code != null && code != MASKED_PICKUP_CODE) {
                            return PickupCode(expressId, Platform.TAOBAO, code)
                        }
                    }
                }
            }
        }
        return null
    }

    /** multiOneSearch traceId 随机段（Node 实测格式 {ts}-{随机小写串}） */
    private fun randomTrace(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }

    private companion object {
        /** §5.2 身份码接口 */
        private const val API_IDENTITY_MESSAGE = "mtop.cainiao.pickup.identity.getIdentityMessage"

        /** §6 快递列表（实测 SUCCESS）：按站点聚合 */
        private const val API_QUERY_MULTI_STATION_PACKAGES =
            "mtop.cainiao.pickup.search.queryMultiStationPackages"

        /** §6.3 按运单号查/添加（2026-09-29 实测 SUCCESS，关键字段 searchValue） */
        private const val API_MULTI_ONE_SEARCH = "mtop.cainiao.pickup.search.multiOneSearch"

        /** §6.4 包裹详情（上游 v1.0.10；pkgBasicInfo + pkgLogicDetailList 完整时间线，2026-10-24 实测） */
        private const val API_LOGIC_DETAIL = "mtop.cainiao.pickup.query.logicdetail"

        /** status 枚举（§6.3 双样本实测）："3"=待取件（在站） */
        private const val STATUS_WAIT_PICKUP = "3"

        /** multiOneSearch 响应取件码脱敏标记（***），不可直接采用 */
        private const val MASKED_PICKUP_CODE = "***"

        /** 快递列表每页条数 / 取件码查找最多翻页数 */
        private const val PAGE_SIZE = 10
        private const val PICKUP_PROBE_PAGES = 3

        /** 包裹数组候选键（collectPackages 仍在用） */
        private val PKG_LIST_KEYS = arrayOf(
            "packageList", "packages", "pkgList", "waybillList", "cabinetPackages",
            "packageDTOList", "mailNoList", "list",
        )

        /** §5.3 checkAlive 候选：服务器时间戳（同页面实测 SUCCESS） */
        private const val API_ALIVE_PROBE = "mtop.cainiao.pickup.search.getTimeStamp"

        /** §5.2：动态码按 180s 级周期缓存 */
        private const val IDENTITY_CODE_TTL_MILLIS = 180_000L
    }
}
