package com.example.screenshotbookkeeping

internal data class TripReceipt(val fare: String, val origin: String? = null, val destination: String? = null) {
    val purpose: String
        get() = if (origin != null && destination != null) "打车｜$origin → $destination" else "打车"

    fun toDraft(config: AppConfig?): DraftResponse? {
        val fields = config?.fields.orEmpty()
        val warning = "已识别打车行程，按分享时间填入日期，请核对行程时间和车费"
        if (fields.isEmpty()) {
            return DraftResponse(true, purpose = purpose, amount = fare.toDouble(), warnings = listOf(warning))
        }
        val amount = fields.filter { it.fieldType == 2 && it.displayName.contains(Regex("金额|支出|费用|车费|付款")) }
            .singleOrNull() ?: return null
        val textFields = fields.filter { it.fieldType == 1 }
        val start = textFields.firstOrNull { it.displayName in startLabels }
        val end = textFields.firstOrNull { it.displayName in endLabels }
        val descriptions = textFields.filter { it != start && it != end }
        val description = descriptions.firstOrNull { it.displayName.contains(Regex("用途|目的(?!地)|摘要|内容")) }
            ?: descriptions.firstOrNull { it.primary }
            ?: descriptions.firstOrNull { it.displayName.contains("名称") }
        val values = buildMap {
            put(amount.fieldId, fare)
            if (description != null) put(description.fieldId, purpose)
            if (start != null && origin != null) put(start.fieldId, origin)
            if (end != null && destination != null) put(end.fieldId, destination)
        }
        return DraftResponse(true, values = values, warnings = listOf(warning))
    }

    companion object {
        private val completed = Regex("行程(?:已)?(?:结束|完成)")
        private val startLabels = setOf("起点", "出发地", "上车地点", "上车点", "出发地点")
        private val endLabels = setOf("终点", "目的地", "下车地点", "下车点", "到达地点")
        private val time = Regex("""(?:[01]?\d|2[0-3])[:：][0-5]\d""")
        private val routeLabels = Regex("出发地|起点|上车地点|上车点|目的地|终点|下车地点|下车点")
        private val controls = Regex("再来一单|呼叫返程|收藏路线|费用说明|联系司机|开发票|联系客服")

        private fun route(text: String): List<String> {
            // Only use the itinerary below the heading. Map pins above it may be clipped.
            val heading = completed.find(text) ?: return emptyList()
            val section = text.substring(heading.range.last + 1).take(220)
            val detail = section.substringBefore(farePattern.find(section)?.value ?: return emptyList())
            val markers = if (time.findAll(detail).count() == 2) time else routeLabels
            val parts = detail.split(markers).drop(1)
            if (parts.size != 2) return emptyList()
            val places = parts.flatMap { part ->
                part.lines().map { line ->
                    line.substring(0, controls.find(line)?.range?.first ?: line.length)
                        .trim { !it.isLetterOrDigit() && it !in "）)" }
                        .replace('(', '（').replace(')', '）')
                }.filter { it.length in 2..60 && it.any { c -> c in '一'..'龥' } && !it.contains("公里") }
            }
            return places.takeIf { it.size == 2 && it[0] != it[1] } ?: emptyList()
        }
        private val farePattern = Regex("""(?<![\d.])([1-9]\d{0,5}(?:\.\d{1,2})?|0\.\d{1,2})元""")
        private val discount = Regex("""(?:优惠|节省|减免|抵扣|已省|优惠券|立减|券后省)[：:¥￥]?\d+(?:\.\d+)?元""")
        private val labels = Regex("费用说明|费用疑问|费用明细|开[发發]票|行程费用|实付金额|支付金额|车费")

        fun parse(text: String): TripReceipt? {
            val compact = text.replace(Regex("""\s+"""), "")
            if (listOf("行程列表", "订单列表", "待支付", "待付款", "未支付", "已取消", "退款成功", "预估车费")
                    .any(compact::contains)) return null
            val trip = completed.findAll(compact).singleOrNull() ?: return null
            val section = compact.substring(trip.range.last + 1).take(240)
            val bill = section.split(Regex("领任务|第二单|活动专区|本次服务怎么样|推荐活动"), limit = 2).first()
            if (!labels.containsMatchIn(bill)) return null
            val candidates = farePattern.findAll(discount.replace(bill, ""))
                .map { it.groupValues[1].toBigDecimal().setScale(2) }.distinct().toList()
            val amount = candidates.singleOrNull()?.takeIf { it.signum() > 0 } ?: return null
            val places = route(text)
            return TripReceipt(amount.toPlainString(), places.getOrNull(0), places.getOrNull(1))
        }
    }
}
