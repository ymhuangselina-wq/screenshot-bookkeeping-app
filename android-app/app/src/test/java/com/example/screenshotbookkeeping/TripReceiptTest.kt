package com.example.screenshotbookkeeping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripReceiptTest {
    @Test fun readsCompletedRideWithoutCountingDiscountOrNextRideCoupon() {
        val text = """
            本单节省8.76元
            行程结束 | 全程10.1公里，25分钟
            19:30 青山小区(北门)
            19:55 东湖大厦5号楼
            26.94元优惠8.76元一
            开发票 费用说明 费用疑问
            领任务完单 第二单最高抵扣10元
            曹操-经济型
        """.trimIndent()
        val receipt = TripReceipt.parse(text)
        assertEquals(TripReceipt("26.94", "青山小区（北门）", "东湖大厦5号楼"), receipt)
        val fields = listOf(DynamicFieldDto("fee", "支出金额", 2), DynamicFieldDto("what", "用途", 1))
        val config = AppConfig(emptyList(), emptyList(), emptyList(), fields = fields)
        assertEquals(mapOf("fee" to "26.94", "what" to "打车｜青山小区（北门） → 东湖大厦5号楼"), receipt?.toDraft(config)?.values)
    }

    @Test fun readsSeparateTimeAndAddressColumnsAndIgnoresMapPins() {
        val receipt = TripReceipt.parse("地图终点大厦\n行程结束\n19:30\n19:55\n青山小区\n东湖大厦\n26.94元 费用说明")
        val fields = listOf(DynamicFieldDto("fee", "金额", 2), DynamicFieldDto("end", "目的地", 1),
            DynamicFieldDto("start", "出发地", 1), DynamicFieldDto("what", "用途", 1))
        val config = AppConfig(emptyList(), emptyList(), emptyList(), fields = fields)
        assertEquals(mapOf("fee" to "26.94", "start" to "青山小区", "end" to "东湖大厦",
            "what" to "打车｜青山小区 → 东湖大厦"), receipt?.toDraft(config)?.values)
        assertEquals("打车", TripReceipt.parse("行程结束\n19:30 青山小区\n19:55\n26.94元 费用说明")?.purpose)
    }

    @Test fun requiresOneUnambiguousFinalFare() {
        assertEquals("30.00", TripReceipt.parse("行程已完成 车费 30 元 费用说明")?.fare)
        assertNull(TripReceipt.parse("行程结束 费用说明 优惠8.76元 第二单最高抵扣10元"))
        assertNull(TripReceipt.parse("行程结束 费用说明 26.94元 另付5元"))
        assertNull(TripReceipt.parse("行程结束 待支付 26.94元 费用说明"))
        assertNull(TripReceipt.parse("行程列表 行程结束 26.94元 费用说明"))
        assertNull(TripReceipt.parse("行程中 预估车费 26.94元 费用说明"))
    }
}
