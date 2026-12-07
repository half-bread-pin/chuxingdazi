package com.visualzyzy.chuxingdazi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color

// 通用设计规范（设计文档 §6）
val Primary = Color(0xFF147D78) // 主色 青绿（浅色态文字/实底按钮底色；白字对比 4.96:1）
val PrimaryBright = Color(0xFF64D8D2) // 暗色态文字/描边主色（与 Primary 同色相 H≈176.9°；#101418 上 10.83:1）
val PrimaryLightBg = Color(0xFFE3EFEF) // 浅底（#147D78 12% 叠白）
val PrimaryDark = Color(0xFF0B625D) // 深色态（同色相 H≈176.6°）
val TextPrimary = Color(0xFF14171C)
val TextSecondary = Color(0xFF5B6472)
val TextTertiary = Color(0xFF939CAA)
val Divider = Color(0xFFEFF2F6)
val PageBackground = Color(0xFFFFFFFF)
val GroupBackground = Color(0xFFF7F8FA)

// 分类色板（地图标记、分类筛选、表单高亮统一使用）
val CategorySight = Color(0xFF2E9E6B) // 景点
val CategoryFood = Color(0xFFF97316) // 美食
val CategoryStay = Color(0xFF8B5CF6) // 住宿
val CategoryTransit = Color(0xFF3B82F6) // 交通
val CategoryShop = Color(0xFFEC4899) // 购物
val CategoryEvent = Color(0xFFE5484D) // 活动
val CategoryOther = Color(0xFF64748B) // 其他

/**
 * P14/P25（2026-11-02）暗色对比度适配：
 * - 文字/描边类的主色一律走 MaterialTheme.colorScheme.primary（暗色 scheme 已换成 PrimaryBright）；
 * - 警示琥珀色两套明暗取值（#9A6B00 在黑底上太暗）。
 */
fun warningAmber(dark: Boolean): Color = if (dark) Color(0xFFE8A800) else Color(0xFF9A6B00)

/** 行程周卡/日卡取色：浅色按规格，深色按现有暗色角色推导（规格未覆盖深色）。 */
fun schedCardBg(dark: Boolean): Color = if (dark) Color(0xFF1E252D) else Color(0xFFF5F7F7)
fun schedCardBorder(dark: Boolean): Color = if (dark) Color(0xFF2E3742) else Color(0xFFDDE5E5)
fun schedCardTitle(dark: Boolean): Color = if (dark) Color(0xFFE6EAEE) else Color(0xFF202829)
fun schedCardSub(dark: Boolean): Color = if (dark) Color(0xFFA6AFBC) else Color(0xFF737D7F)

/** 标签底：深色 16% Primary 叠在 #1E252D 上≈#1C3339；浅色 #147D78 12% 叠白。 */
fun schedTagBg(dark: Boolean): Color = if (dark) Color(0x29147D78) else Color(0xFFE3F2EF)
fun schedTagText(dark: Boolean): Color = if (dark) PrimaryBright else Primary
