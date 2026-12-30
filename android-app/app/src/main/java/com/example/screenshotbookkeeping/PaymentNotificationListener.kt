package com.example.screenshotbookkeeping

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlin.math.abs

data class PaymentNotice(
    val amount: String,
    val merchant: String,
    val platform: String,
    val sourceText: String
)

class PaymentNotificationListener : NotificationListenerService() {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val rescan = object : Runnable {
        override fun run() {
            scanRecent()
            handler.postDelayed(this, 15_000L)
        }
    }

    private fun scanRecent() {
        val now = System.currentTimeMillis()
        runCatching {
            val fresh = activeNotifications.orEmpty().filter { PaymentNotificationBridge.isFreshNotification(it.postTime, now) }
            val summaryGroups = fresh.filter(::isGroupSummary).mapTo(hashSetOf()) { it.groupKey }
            val groupsWithPayments = fresh.asSequence()
                .filter { !isGroupSummary(it) && it.groupKey in summaryGroups }
                .filter { runCatching { PaymentNotificationBridge.parse(it) }.getOrNull() != null }
                .mapTo(hashSetOf()) { it.groupKey }
            fresh.asSequence()
                .filterNot { isGroupSummary(it) && it.groupKey in groupsWithPayments }
                .sortedBy { it.postTime }
                .forEach { processNotification(it, false) }
        }.onFailure {
            PaymentNotificationBridge.recordResult(this, "系统通知补查失败：${it.javaClass.simpleName}")
        }
    }

    override fun onListenerConnected() {
        PaymentNotificationBridge.recordListenerConnected(this)
        // A payment can arrive while Android is reconnecting this service.
        handler.removeCallbacks(rescan)
        handler.post(rescan)
        if (BuildConfig.DEBUG) android.util.Log.i("BookkeepingServices", "notification-listener connected")
    }
    override fun onListenerDisconnected() {
        PaymentNotificationBridge.recordListenerDisconnected(this)
        handler.removeCallbacks(rescan)
        PaymentNotificationBridge.reconnectIfNeeded(this)
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) {
            PaymentNotificationBridge.recordTestCallback(this, sbn)
            return
        }
        // If Android also posts a group summary, read its individual notifications
        // instead. A summary without children can still be picked up by the rescan.
        PaymentNotificationBridge.recordNotificationObserved(this, sbn.packageName)
        if (!isGroupSummary(sbn)) processNotification(sbn, true)
    }

    private fun isGroupSummary(sbn: StatusBarNotification): Boolean =
        sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    private fun processNotification(sbn: StatusBarNotification, live: Boolean) {
        if (sbn.packageName == packageName) return
        val paymentSource = PaymentNotificationBridge.isPaymentSource(sbn.packageName)
        try {
            val notice = PaymentNotificationBridge.parse(sbn) ?: run {
                if (live && paymentSource) {
                    PaymentNotificationBridge.recordResult(this, "${sbn.packageName}：没有读到可识别的支出正文")
                }
                return
            }
            if (!PaymentNotificationBridge.claimPrompt(this, sbn, notice)) return
            PaymentNotificationBridge.recordPaymentMatched(this, sbn.packageName)
            // Banks can reuse the source notification ID. Keep separate payments
            // distinct without alerting again when one notification is updated.
            val notificationId = PaymentNotificationBridge.promptNotificationId(
                sbn.key, PaymentNotificationBridge.sourceEventTime(sbn), notice
            )
            if (!PaymentNotificationBridge.promptsEnabled(this)) {
                PaymentNotificationBridge.recordResult(this, "提醒未发送：截图记账的通知或支付提醒频道已关闭")
                return
            }
            PaymentNotificationBridge.showBookkeepingPrompt(this, notice, notificationId)
            PaymentNotificationBridge.recordPromptSent(this, sbn, notice)
            PaymentNotificationBridge.recordResult(this, "${notice.platform}：已发出记账提醒")
        } catch (error: Exception) {
            PaymentNotificationBridge.recordResult(this, "${sbn.packageName}：处理失败 ${error.javaClass.simpleName}")
        }
    }

    override fun onDestroy() {
        PaymentNotificationBridge.recordListenerDisconnected(this)
        handler.removeCallbacks(rescan)
        super.onDestroy()
    }
}

object PaymentNotificationBridge {
    const val EXTRA_AMOUNT = "payment_notice_amount"
    const val EXTRA_MERCHANT = "payment_notice_merchant"
    const val EXTRA_PLATFORM = "payment_notice_platform"
    const val EXTRA_SOURCE = "payment_notice_source"

    private const val CHANNEL_ID = "payment_bookkeeping"
    private const val STATUS_PREFS = "payment_notification_status"
    private const val TEST_TAG = "payment-bookkeeping-test"
    private const val TEST_ID = 20260927
    private var lastTestElapsed: Long? = null
    @Volatile private var connectedInProcess = false
    private val supportedPackages = mapOf(
        "com.eg.android.AlipayGphone" to "支付宝",
        "com.tencent.mm" to "微信支付",
        "com.unionpay" to "云闪付",
        "com.icbc" to "工商银行",
        "com.chinamworld.main" to "建设银行",
        "com.android.bankabc" to "农业银行",
        "com.chinamworld.bocmbci" to "中国银行",
        "cmb.pb" to "招商银行",
        "com.cmbchina.ccd.pluto.cmbActivity" to "掌上生活",
        "cn.com.cmbc.newmbank" to "民生银行",
        "com.bankcomm.Bankcomm" to "交通银行",
        "com.ecitic.bank.mobile" to "中信银行",
        "cn.com.spdb.mobilebank.per" to "浦发银行",
        "com.pingan.paces.ccms" to "平安银行",
        "com.yitong.mbank.psbc" to "邮储银行",
        "com.bankofbeijing.mobilebanking" to "北京银行"
    )
    private val smsPackages = setOf(
        "com.google.android.apps.messaging", "com.android.mms", "com.android.messaging",
        "com.samsung.android.messaging", "com.miui.mms", "com.huawei.message",
        "com.coloros.mms", "com.oplus.mms", "com.vivo.message"
    )
    private val successWords = listOf("支付成功", "付款成功", "交易成功", "扣款成功", "转账成功", "已转账")
    private val outgoingWords = listOf("已支付", "支付了", "支付金额", "实付", "付款", "付给", "扣款", "扣账", "扣收", "转出", "消费", "支出")
    private val incomingWords = listOf("退款", "收款", "收入", "入账", "到账", "转入", "收到转账", "红包到账")
    private val nonPaymentWords = listOf("消费任务", "健康险保额", "消费达标")
    private val promotionWords = listOf("优惠", "活动", "积分", "抽奖", "广告")
    private val settlementWords = listOf("结算", "动账", "交易提醒", "账务变动", "交易通知", "交易明细")
    private val bankEvidenceWords = listOf("银行", "信用卡", "借记卡", "尾号", "卡号", "扣款", "消费", "转账")
    private val amountPatterns = listOf(
        Regex("(?:¥|￥|人民币|RMB|CNY)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE),
        Regex("(?:支付|已支付|实付|付款|支出|消费|交易|金额|扣款|扣账)[：:\\s]*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*元?"),
        Regex("([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*元")
        ,Regex("([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*人民币")
    )

    fun parse(sbn: StatusBarNotification): PaymentNotice? {
        val notification = sbn.notification
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val latestMessage = extras.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty()
            .filterIsInstance<Bundle>()
            .lastOrNull { !it.getCharSequence("text").isNullOrBlank() }
        // MessagingStyle carries prior messages as well. For a new alert only
        // use the most recent message, including an SMS sender such as 95526.
        if (latestMessage != null) {
            val sender = latestMessage.getCharSequence("sender")?.toString().orEmpty()
            val message = latestMessage.getCharSequence("text")?.toString().orEmpty()
            return parseContent(sbn.packageName, sender.ifBlank { title }, message)
        }
        val inbox = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { it.toString() }
        val current = listOfNotNull(
            notification.tickerText?.toString(),
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()
        )
        return parseContent(sbn.packageName, title, text, bigText, inbox, current)
    }

    internal fun parseContent(
        packageName: String,
        title: String,
        text: String,
        bigText: String = "",
        lines: List<String> = emptyList(),
        currentDetails: List<String> = emptyList()
    ): PaymentNotice? {
        val current = listOf(title, bigText, text).filter(String::isNotBlank).distinct().joinToString(" ")
        if (isNonExpense(current)) return null
        val primary = parsePayload(packageName, title, bigText.ifBlank { text }, current)
        if (primary?.amount?.isNotBlank() == true) return primary

        val detail = lines.lastOrNull(String::isNotBlank) ?: currentDetails.filter(String::isNotBlank).distinct().joinToString(" ")
        if (detail.isBlank()) return primary
        val expanded = listOf(current, detail).filter(String::isNotBlank).distinct().joinToString(" ")
        return parsePayload(packageName, title, detail, expanded) ?: primary
    }

    private fun isNonExpense(source: String) =
        incomingWords.any(source::contains) || nonPaymentWords.any(source::contains)

    private fun parsePayload(packageName: String, title: String, body: String, source: String): PaymentNotice? {
        if (isNonExpense(source)) return null
        val isBankSms = packageName in smsPackages && (
            bankEvidenceWords.any(source::contains) || Regex("(?:^|\\D)(?:95526|95\\d{3}|106\\d{5,})(?:\\D|$)").containsMatchIn(source)
        )
        val knownPackage = packageName in supportedPackages || isBankSms
        val platform = supportedPackages[packageName] ?: run {
            if (isBankSms) return@run "银行短信"
            if (bankEvidenceWords.none(source::contains)) return null
            "银行卡"
        }
        val amount = amountPatterns.firstNotNullOfOrNull { pattern ->
            pattern.find(source)?.groupValues?.getOrNull(1)
        }?.replace(",", "").orEmpty()
        val unionPayEvidence = packageName == "com.unionpay" && listOf("动账提醒", "交易提醒", "订单支付", "支付结果").any(source::contains)
        val bankAccountEvidence = listOf("尾号", "卡号", "信用卡", "借记卡").any(source::contains)
        val settlementEvidence = amount.isNotBlank() &&
            (packageName in supportedPackages || isBankSms || bankAccountEvidence) &&
            settlementWords.any(source::contains)
        if (successWords.none(source::contains) && outgoingWords.none(source::contains) && !unionPayEvidence && !settlementEvidence) return null
        if (!knownPackage && amount.isBlank()) return null
        val explicitExpense = amount.isNotBlank() && (
            Regex("(?:你|您)?有一笔\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?\\s*元的支出").containsMatchIn(source) ||
            Regex("(?:已支付|支付了|消费|扣款)\\s*(?:人民币|[¥￥])?\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?\\s*(?:元|人民币)").containsMatchIn(source)
        )
        if (promotionWords.any(source::contains) && successWords.none(source::contains) && !explicitExpense) return null
        val merchant = listOf(title, body)
            .firstOrNull { value -> value.isNotBlank() && (successWords + outgoingWords).none(value::contains) && amountPatterns.none { it.containsMatchIn(value) } }
            ?.take(40)
            ?: if (source.contains("转账")) "转账" else "支付消费"
        return PaymentNotice(amount, merchant, platform, source)
    }

    internal fun promptNotificationId(sourceKey: String, sourcePostedAt: Long, notice: PaymentNotice): Int =
        promptEventKey(sourceKey, sourcePostedAt, notice).hashCode()

    private fun promptEventKey(sourceKey: String, sourcePostedAt: Long, notice: PaymentNotice): String {
        val detail = normalizedAmount(notice) ?: notice.sourceText.trim().replace(Regex("\\s+"), " ")
        return listOf(sourceKey, sourcePostedAt.toString(), detail).joinToString("|")
    }

    private fun normalizedAmount(notice: PaymentNotice): String? =
        notice.amount.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()

    fun sourceEventTime(sbn: StatusBarNotification): Long =
        sbn.notification.`when`.takeIf { isFreshNotification(it, sbn.postTime) } ?: sbn.postTime

    internal fun isFreshNotification(postTime: Long, now: Long): Boolean =
        postTime > 0L && postTime >= now - 5 * 60_000L && postTime <= now + 60_000L

    fun isPaymentSource(packageName: String): Boolean =
        packageName in supportedPackages || packageName in smsPackages || packageName.contains("bank", ignoreCase = true)

    fun recordResult(context: Context, result: String) {
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putString("last_result", result).putLong("result_at", System.currentTimeMillis()).apply()
    }

    private fun seenKey(sbn: StatusBarNotification, notice: PaymentNotice): String =
        "event:" + promptNotificationId(sbn.key, sourceEventTime(sbn), notice)

    fun claimPrompt(context: Context, sbn: StatusBarNotification, notice: PaymentNotice): Boolean {
        val prefs = context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        val key = seenKey(sbn, notice)
        val legacyKey = "event:" + listOf(sbn.key, sbn.postTime, notice.sourceText).joinToString("|").hashCode()
        if (prefs.contains(key) || prefs.contains(legacyKey)) return false
        val recentPlatform = prefs.getString("recent_platform", "").orEmpty()
        val now = System.currentTimeMillis()
        val duplicate = isDuplicateBankPrompt(
            notice, sourceEventTime(sbn), recentPlatform, prefs.getString("recent_amount", "").orEmpty(),
            prefs.getLong("recent_source_at", 0L)
        )
        if (duplicate) {
            prefs.edit().putLong(key, now).apply()
            recordResult(context, "已合并云闪付与银行的重复提醒")
        }
        return !duplicate
    }

    fun recordPromptSent(context: Context, sbn: StatusBarNotification, notice: PaymentNotice) {
        val prefs = context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        prefs.edit().apply {
            prefs.all.filter { (key, value) -> key.startsWith("event:") && value is Long && now - value > 10 * 60_000L }
                .keys.forEach(::remove)
            putLong(seenKey(sbn, notice), now)
            putString("recent_amount", normalizedAmount(notice).orEmpty())
            putString("recent_platform", notice.platform)
            putLong("recent_source_at", sourceEventTime(sbn))
        }.apply()
    }

    internal fun isDuplicateBankPrompt(
        notice: PaymentNotice,
        eventTime: Long,
        previousPlatform: String,
        previousAmount: String,
        previousEventTime: Long
    ): Boolean {
        fun isBank(platform: String): Boolean = platform == "银行卡" || platform == "银行短信" ||
            platform == "掌上生活" || platform.endsWith("银行")
        val bankAndUnionPay = (notice.platform == "云闪付" && isBank(previousPlatform)) ||
            (isBank(notice.platform) && previousPlatform == "云闪付")
        return bankAndUnionPay && normalizedAmount(notice) == previousAmount &&
            previousEventTime > 0L && abs(eventTime - previousEventTime) <= 90_000L
    }

    fun listenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        val component = ComponentName(context, PaymentNotificationListener::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    fun recordListenerConnected(context: Context) {
        connectedInProcess = true
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("listener_connected", true)
            .putLong("connected_at", System.currentTimeMillis()).apply()
    }

    fun recordListenerDisconnected(context: Context) {
        connectedInProcess = false
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("listener_connected", false).apply()
    }

    fun listenerConnected(context: Context): Boolean = connectedInProcess && listenerEnabled(context)

    fun reconnectIfNeeded(context: Context) {
        if (!connectedInProcess && listenerEnabled(context)) {
            NotificationListenerService.requestRebind(ComponentName(context, PaymentNotificationListener::class.java))
        }
    }

    fun recordNotificationObserved(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        prefs.edit().apply {
            putLong("callback_at", now).putString("callback_package", packageName)
            if (isPaymentSource(packageName)) putLong("observed_at", now).putString("observed_package", packageName)
        }.apply()
    }

    fun recordPaymentMatched(context: Context, packageName: String) {
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putLong("matched_at", System.currentTimeMillis()).putString("matched_package", packageName).apply()
    }

    fun diagnosticSummary(context: Context): String {
        val prefs = context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        fun display(value: Long): String = if (value <= 0L) "暂无" else android.text.format.DateFormat.format("MM-dd HH:mm", value).toString()
        return "监听连接 ${display(prefs.getLong("connected_at", 0L))} · " +
            "最近回调 ${display(prefs.getLong("callback_at", 0L))} ${prefs.getString("callback_package", "")} · " +
            "收到支付应用通知 ${display(prefs.getLong("observed_at", 0L))} ${prefs.getString("observed_package", "")} · " +
            "匹配成功 ${display(prefs.getLong("matched_at", 0L))}" +
            " · 处理结果 ${display(prefs.getLong("result_at", 0L))} ${prefs.getString("last_result", "暂无")}"
    }

    fun promptsEnabled(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            (manager.getNotificationChannel(CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_HIGH) != NotificationManager.IMPORTANCE_NONE
    }

    fun headsUpAllowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return promptsEnabled(context) &&
            (manager.getNotificationChannel(CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH
    }

    fun testStatus(context: Context): String {
        val prefs = context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        val sentAt = prefs.getLong("test_sent_at", 0L)
        if (sentAt == 0L) return "尚未发送"
        return when {
            prefs.getLong("test_callback_at", 0L) == sentAt -> "测试通知已发出，监听已收到回调"
            System.currentTimeMillis() - sentAt < 4_000L -> "测试通知已发出，正在等监听回调"
            else -> "测试通知已发出，未收到监听回调"
        }
    }

    fun recordTestCallback(context: Context, sbn: StatusBarNotification) {
        if (sbn.tag != TEST_TAG || sbn.id != TEST_ID) return
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putLong("test_callback_at", sbn.notification.`when`).apply()
    }

    fun showTestPrompt(context: Context) {
        val elapsed = SystemClock.elapsedRealtime()
        if (lastTestElapsed?.let { elapsed - it < 1_500L } == true) return
        val postedAt = System.currentTimeMillis()
        // Earlier builds posted the test under this ID without a tag.
        context.getSystemService(NotificationManager::class.java).cancel(TEST_ID)
        showBookkeepingPrompt(
            context,
            PaymentNotice("25.50", "包点早餐", "支付宝", "支付成功 ￥25.50 包点早餐"),
            TEST_ID,
            test = true,
            postedAt = postedAt
        )
        lastTestElapsed = elapsed
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
            .putLong("test_sent_at", postedAt).apply()
    }

    fun showBookkeepingPrompt(
        context: Context,
        notice: PaymentNotice,
        notificationId: Int,
        test: Boolean = false,
        postedAt: Long = System.currentTimeMillis()
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "支付完成记账", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "检测到支付成功后，提醒你确认并记账"
                }
            )
        }
        check(promptsEnabled(context)) { "通知权限或提醒频道已关闭" }
        val intent = Intent(context, MainActivity::class.java).apply {
            action = if (test) "bookkeeping.TEST_PAYMENT" else "bookkeeping.OPEN_PAYMENT"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_AMOUNT, notice.amount)
            putExtra(EXTRA_MERCHANT, notice.merchant)
            putExtra(EXTRA_PLATFORM, notice.platform)
            putExtra(EXTRA_SOURCE, notice.sourceText)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(if (test) "截图记账测试提醒" else "刚完成一笔支付？")
            .setContentText(when {
                test -> "点此打开记账页，查看示例填单"
                notice.amount.isNotBlank() -> "¥${notice.amount} · ${notice.merchant}，点击打开记账页"
                else -> "${notice.platform}支付提醒，点击打开记账页"
            })
            .setContentIntent(pendingIntent)
            .setWhen(postedAt)
            .setOnlyAlertOnce(!test)
            .setShowWhen(true)
            .setPriority(Notification.PRIORITY_HIGH)
            .setDefaults(Notification.DEFAULT_ALL)
            .setAutoCancel(true)
            .setTimeoutAfter(5 * 60 * 1_000L)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        manager.notify(if (test) TEST_TAG else null, notificationId, notification)
    }
}
