package com.visualzyzy.chuxingdazi.data.tencent

/**
 * 腾讯位置服务 WebService 状态码分类（官方状态码表，2026-12-05 读取：
 * https://lbs.qq.com/service/webService/webServiceGuide/status）。
 *
 * App 的公交算路走同一套服务的 Android SDK（lbssearch），状态码经 HttpResponseListener
 * 的 statusCode 回调传入：onSuccess 为响应 JSON 的 status（正常 0）；onFailure 为
 * 响应 status（如 373/328）或 SDK 内部码（-1 传输错误 / -2 返回 200 但数据为空 /
 * -3 JSON 解析失败 / 10000–19999 传输层错误码）。
 *
 * 停运检查只对三类做区分：成功 / 明确无公交 / 请求失败；表外未知码一律按请求失败处理。
 */
internal enum class LbsStatusCategory { OK, NO_TRANSIT, REQUEST_FAILED }

internal object LbsStatus {

    /** 分类：0 → OK；327/328/329/379 → NO_TRANSIT；其余一律 REQUEST_FAILED。 */
    fun category(code: Int): LbsStatusCategory = when {
        code == 0 -> LbsStatusCategory.OK
        code in NO_TRANSIT_CODES -> LbsStatusCategory.NO_TRANSIT
        else -> LbsStatusCategory.REQUEST_FAILED
    }

    /** 官方说明原文；SDK 内部码与表外未知码返回 null。 */
    fun describe(code: Int): String? = DESCRIPTIONS[code]

    private val NO_TRANSIT_CODES = setOf(327, 328, 329, 379)

    private val DESCRIPTIONS: Map<Int, String> = mapOf(
        // 成功
        0 to "结果正常",
        // 明确无公交
        327 to "附近无公交站",
        328 to "无可达公交路线",
        329 to "无可达火车路线",
        379 to "提供的起终点无法规划出公交线路",
        // 配额鉴权
        110 to "请求来源未被授权",
        111 to "签名验证失败",
        112 to "IP未被授权",
        113 to "此功能未被授权",
        120 to "此key每秒请求量已达到上限",
        121 to "此key每日调用量已达到上限",
        160 to "sig参数不支持此请求类型",
        161 to "sig参数不支持和非object的POST JSON一起使用",
        190 to "无效的KEY",
        199 to "此key未开启webservice功能",
        // 参数错误
        300 to "缺少必要字段",
        301 to "缺少必要字段key",
        306 to "缺少参数",
        310 to "参数格式错误",
        311 to "key格式错误",
        320 to "参数数据类型错误",
        324 to "get和post中的同一参数值不相同",
        326 to "起终点距离过近",
        330 to "参数长度错误",
        331 to "查询条件过长",
        332 to "途径点个数超过限制",
        333 to "存在无法吸附的坐标点",
        335 to "不支持该城市的公交查询",
        341 to "缺少keyword（关键词）",
        344 to "附近无火车站（公交）",
        347 to "查询无结果",
        348 to "参数错误",
        351 to "存在不共存的参数",
        364 to "是否扩大搜索参数只能为0或1",
        365 to "纬度不能超过±90",
        366 to "经度不能超过±180",
        373 to "起终点距离超长",
        374 to "起终点坐标错误",
        375 to "局域网IP无法定位",
        377 to "提供的起终点无法规划出导航线路",
        378 to "提供的起终点无法规划出步行线路",
        380 to "坐标类型必须在有坐标的情况下使用",
        382 to "IP无法定位",
        384 to "提供的起终点无法规划出骑行线路",
        387 to "没有对应的POI",
        393 to "没有符合条件的数据",
        394 to "错误的查询条件",
        395 to "传入参数不合法",
        396 to "最多支持200个坐标点，且起终点数目乘积最多为625（距离矩阵）",
        397 to "一对多最多支持200个坐标点，多对多最多支持25个坐标点且起终点数目乘积最多为625（距离矩阵）",
        399 to "查询关键字错误",
        400 to "参数无法解码，请对特殊字符在utf8编码下进行urlencode操作",
        402 to "提交的数据格式错误，请确认数据是utf8编码，并对特殊字符进行了urlencode处理",
        403 to "不被支持的接口转发",
        404 to "错误的请求路径",
        405 to "请求方法错误，请更正为：GET",
        406 to "请求方法错误，请更正为：POST",
        407 to "不被支持的请求方法",
        408 to "自定义Referer错误",
        // 系统错误
        500 to "后端超时",
        510 to "后端服务无法连接",
        520 to "后端服务请求失败",
        530 to "后端服务返回数据解析失败",
        531 to "后端服务报错",
        600 to "其他",
    )
}
