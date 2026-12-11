package com.example.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BackupPayload(
    val settings: BotSettingsEntity,
    val menus: List<MenuItemEntity>,
    val orders: List<OrderEntity>,
    val cashflows: List<CashflowEntryEntity>,
)

data class BackupRestoreSummary(
    val menuCount: Int,
    val orderCount: Int,
    val cashflowCount: Int,
)

/**
 * Pure JSON backup/restore serializer for offline-first KalaOrder data (zero extra dependencies).
 */
object KalaOrderBackupEngine {
    private const val BACKUP_FORMAT_VERSION = 1

    fun suggestedBackupFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(nowMillis))
        return "KalaOrder_Backup_$stamp.json"
    }

    fun exportJson(
        settings: BotSettingsEntity,
        menus: List<MenuItemEntity>,
        orders: List<OrderEntity>,
        cashflows: List<CashflowEntryEntity>,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val root = JSONObject().apply {
            put("app", "KalaOrder")
            put("schemaVersion", BACKUP_FORMAT_VERSION)
            put("exportedAtMillis", nowMillis)
            put("settings", JSONObject().apply {
                put("storeName", settings.storeName)
                put("storeOpen", settings.storeOpen)
                put("botActive", settings.botActive)
                put("autoReplyEnabled", settings.autoReplyEnabled)
                put("autoNotifyReady", settings.autoNotifyReady)
                put("whatsappNumber", settings.whatsappNumber)
                put("greetingTemplate", settings.greetingTemplate)
                put("listenWhatsApp", settings.listenWhatsApp)
                put("listenWhatsAppBusiness", settings.listenWhatsAppBusiness)
                put("ignoreGroupChats", settings.ignoreGroupChats)
                put("welcomeCooldownMinutes", settings.welcomeCooldownMinutes)
                put("welcomeMessageTemplate", settings.welcomeMessageTemplate)
                put("closedStoreTemplate", settings.closedStoreTemplate)
                put("setupCompleted", settings.setupCompleted)
            })
            put("menus", JSONArray().apply {
                menus.forEach { m ->
                    put(JSONObject().apply {
                        put("code", m.code)
                        put("name", m.name)
                        put("category", m.category)
                        put("price", m.price)
                        put("stock", m.stock)
                        put("isAvailable", m.isAvailable)
                    })
                }
            })
            put("orders", JSONArray().apply {
                orders.forEach { o ->
                    put(JSONObject().apply {
                        put("orderCode", o.orderCode)
                        put("customerName", o.customerName)
                        put("customerPhone", o.customerPhone)
                        put("channel", o.channel)
                        put("status", o.status)
                        put("itemsJson", o.itemsJson)
                        put("totalAmount", o.totalAmount)
                        put("note", o.note)
                        put("timestampLabel", o.timestampLabel)
                        put("createdAtMillis", o.createdAtMillis)
                        put("paymentMethod", o.paymentMethod)
                        put("paidAmount", o.paidAmount)
                        put("isPaid", o.isPaid)
                    })
                }
            })
            put("cashflows", JSONArray().apply {
                cashflows.forEach { c ->
                    put(JSONObject().apply {
                        put("type", c.type)
                        put("category", c.category)
                        put("title", c.title)
                        put("amount", c.amount)
                        put("note", c.note)
                        put("dateLabel", c.dateLabel)
                        put("createdAtMillis", c.createdAtMillis)
                    })
                }
            })
        }
        return root.toString(2)
    }

    fun parseBackupJson(rawJson: String): BackupPayload {
        val root = runCatching { JSONObject(rawJson) }.getOrElse {
            throw IllegalArgumentException("File bukan JSON backup yang valid.")
        }
        if (root.optString("app") != "KalaOrder") {
            throw IllegalArgumentException("File ini bukan backup resmi KalaOrder.")
        }

        val sObj = root.optJSONObject("settings") ?: JSONObject()
        val defaults = BotSettings()
        val settings = BotSettingsEntity(
            id = 1,
            storeName = sObj.optString("storeName", defaults.storeName),
            storeOpen = sObj.optBoolean("storeOpen", defaults.storeOpen),
            botActive = sObj.optBoolean("botActive", defaults.botActive),
            autoReplyEnabled = sObj.optBoolean("autoReplyEnabled", defaults.autoReplyEnabled),
            autoNotifyReady = sObj.optBoolean("autoNotifyReady", defaults.autoNotifyReady),
            whatsappNumber = sObj.optString("whatsappNumber", defaults.whatsappNumber),
            greetingTemplate = sObj.optString("greetingTemplate", defaults.greetingTemplate),
            listenWhatsApp = sObj.optBoolean("listenWhatsApp", defaults.listenWhatsApp),
            listenWhatsAppBusiness = sObj.optBoolean("listenWhatsAppBusiness", defaults.listenWhatsAppBusiness),
            ignoreGroupChats = sObj.optBoolean("ignoreGroupChats", defaults.ignoreGroupChats),
            welcomeCooldownMinutes = sObj.optInt("welcomeCooldownMinutes", defaults.welcomeCooldownMinutes),
            welcomeMessageTemplate = sObj.optString("welcomeMessageTemplate", defaults.welcomeMessageTemplate),
            closedStoreTemplate = sObj.optString("closedStoreTemplate", defaults.closedStoreTemplate),
            setupCompleted = sObj.optBoolean("setupCompleted", true),
        )

        val menusArr = root.optJSONArray("menus") ?: JSONArray()
        val menus = buildList {
            for (i in 0 until menusArr.length()) {
                val obj = menusArr.getJSONObject(i)
                val code = obj.optString("code", "").trim().uppercase()
                if (code.isNotEmpty()) {
                    add(
                        MenuItemEntity(
                            code = code,
                            name = obj.optString("name", code),
                            category = obj.optString("category", MenuCategory.MAKANAN.name),
                            price = obj.optInt("price", 0).coerceAtLeast(0),
                            stock = obj.optInt("stock", 0).coerceAtLeast(0),
                            isAvailable = obj.optBoolean("isAvailable", true),
                        )
                    )
                }
            }
        }

        val ordersArr = root.optJSONArray("orders") ?: JSONArray()
        val orders = buildList {
            for (i in 0 until ordersArr.length()) {
                val obj = ordersArr.getJSONObject(i)
                add(
                    OrderEntity(
                        orderCode = obj.optString("orderCode", "KO-0001"),
                        customerName = obj.optString("customerName", "Pelanggan"),
                        customerPhone = obj.optString("customerPhone", "-"),
                        channel = obj.optString("channel", OrderChannel.KASIR.name),
                        status = obj.optString("status", OrderStatus.SELESAI.name),
                        itemsJson = obj.optString("itemsJson", "[]"),
                        totalAmount = obj.optInt("totalAmount", 0).coerceAtLeast(0),
                        note = obj.optString("note", ""),
                        timestampLabel = obj.optString("timestampLabel", "00:00"),
                        createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                        paymentMethod = obj.optString("paymentMethod", PaymentMethod.TUNAI.name),
                        paidAmount = obj.optInt("paidAmount", 0).coerceAtLeast(0),
                        isPaid = obj.optBoolean("isPaid", true),
                    )
                )
            }
        }

        val cashArr = root.optJSONArray("cashflows") ?: JSONArray()
        val cashflows = buildList {
            for (i in 0 until cashArr.length()) {
                val obj = cashArr.getJSONObject(i)
                add(
                    CashflowEntryEntity(
                        type = obj.optString("type", CashflowType.EXPENSE.name),
                        category = obj.optString("category", "Lainnya"),
                        title = obj.optString("title", "Catatan Kas"),
                        amount = obj.optInt("amount", 0).coerceAtLeast(0),
                        note = obj.optString("note", ""),
                        dateLabel = obj.optString("dateLabel", ""),
                        createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                    )
                )
            }
        }

        return BackupPayload(
            settings = settings,
            menus = menus,
            orders = orders,
            cashflows = cashflows,
        )
    }
}
