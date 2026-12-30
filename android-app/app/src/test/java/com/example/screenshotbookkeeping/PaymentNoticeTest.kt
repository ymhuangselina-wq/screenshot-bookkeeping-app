package com.example.screenshotbookkeeping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentNoticeTest {
    @Test fun recognizesNovember10AlipayNotice() {
        assertEquals("8.57", PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "交易提醒", "你有一笔8.57元的支出，点击领取2个支付宝积分。")?.amount)
    }
    @Test fun recognizesActualExpenseEvenWhenPointsAreAdvertised() {
        assertEquals("16.80", PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "交易提醒", "你有一笔16.80元的支出，点击领取2个支付宝积分。")?.amount)
        assertNull(PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "优惠助手", "消费满200元领取积分"))
    }
    @Test fun recognizesUnionPayAndTransferAndBankText() {
        assertEquals("59.90", PaymentNotificationBridge.parseContent("com.unionpay", "云闪付", "支付成功，金额59.90元")?.amount)
        assertEquals("20.00", PaymentNotificationBridge.parseContent("com.tencent.mm", "微信支付", "转账成功 ￥20.00")?.amount)
        assertEquals("100", PaymentNotificationBridge.parseContent("com.bank.other", "银行", "尾号1234消费人民币100元")?.amount)
    }
    @Test fun supportsInboxLinesWithoutMainText() {
        assertEquals("35", PaymentNotificationBridge.parseContent("com.unionpay", "云闪付", "", lines = listOf("付款成功 35元"))?.amount)
        assertEquals("18.80", PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "支付宝", "", lines = listOf("支付成功", "实付￥18.80"))?.amount)
    }
    @Test fun matchesCurrentExpenseWithoutReadingOldRefunds() {
        val notice = PaymentNotificationBridge.parseContent(
            "com.tencent.mm", "微信支付", "付款成功 ￥35.00",
            lines = listOf("退款到账 ￥12.00", "付款成功 ￥35.00")
        )
        assertEquals("35.00", notice?.amount)
        assertNull(PaymentNotificationBridge.parseContent(
            "com.tencent.mm", "微信支付", "退款到账 ￥12.00",
            lines = listOf("付款成功 ￥35.00")
        ))
        assertNull(PaymentNotificationBridge.parseContent(
            "com.tencent.mm", "微信支付", "2条通知",
            lines = listOf("付款成功 ￥35.00", "退款到账 ￥12.00")
        ))
    }
    @Test fun keepsUnionPayPaymentCandidateWhenAmountIsHidden() {
        val notice = PaymentNotificationBridge.parseContent("com.unionpay", "云闪付", "支付成功，请点击查看详情")
        assertEquals("", notice?.amount)
        assertEquals("云闪付", notice?.platform)
        assertEquals("", PaymentNotificationBridge.parseContent("com.unionpay", "云闪付", "动账提醒，请点击查看详情")?.amount)
    }
    @Test fun recognizesBankSmsAndBankOfBeijingSettlementPush() {
        val sms = PaymentNotificationBridge.parseContent(
            "com.google.android.apps.messaging", "95526", "您尾号1234账户快捷支付结算人民币88.00元"
        )
        assertEquals("88.00", sms?.amount)
        assertEquals("银行短信", sms?.platform)
        val push = PaymentNotificationBridge.parseContent(
            "com.bankofbeijing.mobilebanking", "交易提醒", "尾号1234账户结算人民币66.50元"
        )
        assertEquals("66.50", push?.amount)
        assertEquals("北京银行", push?.platform)
        assertNull(PaymentNotificationBridge.parseContent("com.google.android.apps.messaging", "朋友", "今晚支出30元"))
    }
    @Test fun recognizesBankSettlementFromAnotherBankPackage() {
        val notice = PaymentNotificationBridge.parseContent(
            "com.regional.mobile", "账户动账提醒", "借记卡尾号3092快捷支付结算人民币38.20元"
        )
        assertEquals("38.20", notice?.amount)
        assertNull(PaymentNotificationBridge.parseContent(
            "com.regional.mobile", "账户动账提醒", "借记卡尾号3092收到转入人民币38.20元"
        ))
    }
    @Test fun recognizesModernExpenseWordingAndThousandsSeparators() {
        assertEquals("18.80", PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "支付宝", "你有一笔支出￥18.80")?.amount)
        assertEquals("1234.56", PaymentNotificationBridge.parseContent("com.tencent.mm", "微信支付", "已支付￥1,234.56")?.amount)
        assertEquals("9.90", PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "交易提醒", "付款金额 9.90元")?.amount)
    }
    @Test fun rejectsRefundsAndUnrelatedMessages() {
        assertNull(PaymentNotificationBridge.parseContent("com.tencent.mm", "微信支付", "退款成功 ￥25.00"))
        assertNull(PaymentNotificationBridge.parseContent("com.tencent.mm", "微信支付", "收款到账 ￥25.00"))
        assertNull(PaymentNotificationBridge.parseContent("com.eg.android.AlipayGphone", "支付宝", "收到转账 ￥88.00"))
        assertNull(PaymentNotificationBridge.parseContent("com.random.chat", "朋友", "晚餐25元"))
        assertNull(PaymentNotificationBridge.parseContent("com.random.app", "信用卡福利", "消费优惠活动火热进行中"))
    }
    @Test fun ignoresNotificationsThatPredateListenerConnection() {
        org.junit.Assert.assertFalse(PaymentNotificationBridge.isFreshNotification(10_000L, 400_000L))
        org.junit.Assert.assertTrue(PaymentNotificationBridge.isFreshNotification(19_000L, 20_000L))
        org.junit.Assert.assertTrue(PaymentNotificationBridge.isFreshNotification(21_000L, 20_000L))
    }
    @Test fun recognizesUnionPayAndCmbActualNoticeText() {
        assertEquals("61.70", PaymentNotificationBridge.parseContent("com.unionpay", "交易提醒", "您在财付通-名创优品（广州）有限责任公司有一笔61.70人民币的消费已成功，点击查看详情")?.amount)
        assertEquals("61.70", PaymentNotificationBridge.parseContent("cmb.pb", "招商银行", "信用卡通知：您尾号1234的招行信用卡消费61.70人民币。")?.amount)
        assertNull(PaymentNotificationBridge.parseContent("com.cmbchina.ccd.pluto.cmbActivity", "天天消费，持续守护", "您已完成每日消费任务，点我刮最高5000元健康险保额"))
    }
    @Test fun createsFreshPromptIdWhenPaymentAppReusesItsNotificationKey() {
        val notice = PaymentNotice("59.90", "支付消费", "云闪付", "支付成功，金额59.90元")
        val first = PaymentNotificationBridge.promptNotificationId("com.unionpay", 1_000L, notice)
        val repeatedCallback = PaymentNotificationBridge.promptNotificationId("com.unionpay", 1_000L, notice)
        val nextPayment = PaymentNotificationBridge.promptNotificationId("com.unionpay", 2_000L, notice)

        assertEquals(first, repeatedCallback)
        assertEquals(first, PaymentNotificationBridge.promptNotificationId(
            "com.unionpay", 1_000L, notice.copy(amount = "59.9", sourceText = "付款成功，查看交易详情")
        ))
        org.junit.Assert.assertNotEquals(first, nextPayment)
    }

    @Test fun deduplicatesBankAndUnionPayByTransactionTimeRatherThanRescanTime() {
        val notice = PaymentNotice("59.90", "支付消费", "云闪付", "支付成功，金额59.90元")
        org.junit.Assert.assertTrue(PaymentNotificationBridge.isDuplicateBankPrompt(
            notice, 240_000L, "招商银行", "59.9", 230_000L
        ))
        org.junit.Assert.assertFalse(PaymentNotificationBridge.isDuplicateBankPrompt(
            notice, 240_000L, "招商银行", "59.9", 100_000L
        ))
        org.junit.Assert.assertFalse(PaymentNotificationBridge.isDuplicateBankPrompt(
            notice, 240_000L, "支付宝", "59.9", 230_000L
        ))
    }
}
