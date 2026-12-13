package com.visualzyzy.chuxingdazi.data.appfunctions.common

/**
 * 分页契约：
 * - input 省略 = `offset=0`、`limit=50`；`limit=0` 也按省略处理（反序列化后与省略不可区分）；
 * - `offset < 0`、`limit < 0` 是非法参数；`limit > 200` 是超出上限；
 * - `limit` 1..200 合法；
 * - 返回 `items/total/offset/limit/hasMore`，`hasMore = offset + items.size < total`。
 *
 * 服务路径统一用 [resolve] + [slice]，不把负数当合法输入。
 */
data class PageRequest(val offset: Int, val limit: Int)

data class PageSlice<T>(
    val items: List<T>,
    val total: Int,
    val offset: Int,
    val limit: Int,
    val hasMore: Boolean,
)

object Paging {

    const val DEFAULT_LIMIT = 50
    const val MIN_LIMIT = 1
    const val MAX_LIMIT = 200

    /** 解析省略/显式值；非法直接抛内部错误码，由入口映射为官方异常。 */
    fun resolve(offset: Int?, limit: Int?): PageRequest {
        val resolvedOffset = offset ?: 0
        if (resolvedOffset < 0) {
            throw AppFunctionFailure.invalidArgument("offset 不能为负数；请传 0 或正整数")
        }
        // 0 与「省略」在反序列化后无法区分：两者都取默认值 50。
        val resolvedLimit = if (limit == null || limit == 0) DEFAULT_LIMIT else limit
        if (resolvedLimit < MIN_LIMIT) {
            throw AppFunctionFailure.invalidArgument("limit 不能为负数；请传 1 到 200 之间的整数（省略或 0 取 50）")
        }
        if (resolvedLimit > MAX_LIMIT) {
            throw AppFunctionFailure.limitExceeded("limit 最大为 $MAX_LIMIT；请把 limit 降到不超过 $MAX_LIMIT 后重试（省略取 50）")
        }
        return PageRequest(resolvedOffset, resolvedLimit)
    }

    /**
     * 在已按稳定顺序排好的全量列表上切片；越界 offset 返回空 items 且 hasMore=false。
     *
     * 直接构造的 [PageRequest] 也按 [resolve] 的同一规则校验/归一：负数 offset 或 limit
     * 拒绝（[AppFunctionFailure]），limit=0 按省略取默认值，避免负下标越界或空页死循环。
     */
    fun <T> slice(all: List<T>, request: PageRequest): PageSlice<T> {
        val resolved = resolve(request.offset, request.limit)
        val total = all.size
        val from = minOf(resolved.offset, total)
        val to = minOf(from + resolved.limit, total)
        val items = if (from >= total) emptyList() else all.subList(from, to).toList()
        return PageSlice(
            items = items,
            total = total,
            offset = resolved.offset,
            limit = resolved.limit,
            hasMore = from + items.size < total,
        )
    }

    fun <T> slice(all: List<T>, offset: Int? = null, limit: Int? = null): PageSlice<T> =
        slice(all, resolve(offset, limit))
}
