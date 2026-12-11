package com.example.data

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class KalaOrderRepository(
    private val menuItemDao: MenuItemDao,
    private val orderDao: OrderDao,
    private val botSettingsDao: BotSettingsDao,
    private val botContactStateDao: BotContactStateDao,
    private val botActivityLogDao: BotActivityLogDao,
    private val cashflowDao: CashflowDao,
    private val database: KalaOrderDatabase? = null,
) {
    private val statusUpdateMutex = Mutex()

    val menuItems: Flow<List<MenuItemRecord>> = menuItemDao.observeAll().map { list ->
        list.map { it.toRecord() }
    }

    val orders: Flow<List<OrderRecord>> = orderDao.observeAll().map { list ->
        list.map { it.toRecord() }
    }

    val botSettings: Flow<BotSettings> = botSettingsDao.observe().map { entity ->
        entity?.toDomain() ?: BotSettings()
    }

    val botActivityLogs: Flow<List<BotActivityLogRecord>> = botActivityLogDao.observeRecent().map { list ->
        list.map { it.toRecord() }
    }

    val cashflowEntries: Flow<List<CashflowEntryRecord>> = cashflowDao.observeAll().map { list ->
        list.map { it.toRecord() }
    }

    suspend fun ensureSeedData() {
        if (botSettingsDao.get() == null) {
            botSettingsDao.save(BotSettingsEntity.fromDomain(BotSettings()))
        }
    }

    suspend fun getBotSettingsSnapshot(): BotSettings {
        return botSettingsDao.get()?.toDomain() ?: BotSettings()
    }

    suspend fun getMenuSnapshot(): List<MenuItemRecord> {
        return menuItemDao.getAllSnapshot().map { it.toRecord() }
    }

    suspend fun getOrderCountSnapshot(): Int = orderDao.count()

    suspend fun getContactState(contactKey: String): BotContactStateEntity? =
        botContactStateDao.getByKey(contactKey)

    suspend fun saveContactState(state: BotContactStateEntity) =
        botContactStateDao.upsert(state)

    suspend fun clearContactCooldowns() = botContactStateDao.clearAll()

    suspend fun logBotActivity(
        senderName: String,
        sourceApp: String,
        incomingMessage: String,
        replyPreview: String,
        outcome: BotLogOutcome,
    ) {
        val now = System.currentTimeMillis()
        val timeLabel = SimpleDateFormat("HH:mm", Locale("in", "ID")).format(Date(now))
        botActivityLogDao.insert(
            BotActivityLogEntity(
                senderName = senderName.ifBlank { "Kontak WA" },
                sourceApp = sourceApp,
                incomingMessage = incomingMessage.take(160),
                replyPreview = replyPreview.take(240),
                outcome = outcome.name,
                timestampLabel = timeLabel,
                createdAtMillis = now,
            )
        )
    }

    suspend fun clearBotActivityLogs() {
        botActivityLogDao.clearAll()
    }

    suspend fun updateOrderStatus(orderId: Long, status: OrderStatus) {
        statusUpdateMutex.withLock {
            val existingOrder = orderDao.getById(orderId) ?: return
            val oldStatus = OrderStatus.fromKey(existingOrder.status)
            if (oldStatus == status) return

            orderDao.updateStatus(orderId, status.name)

            val items = OrderEntity.decodeLineItems(existingOrder.itemsJson)
            when {
                status == OrderStatus.DIBATALKAN && oldStatus != OrderStatus.DIBATALKAN -> {
                    items.forEach { item ->
                        if (item.menuCode.isNotBlank() && item.quantity > 0) {
                            adjustMenuStock(item.menuCode, +item.quantity)
                        }
                    }
                }

                oldStatus == OrderStatus.DIBATALKAN && status != OrderStatus.DIBATALKAN -> {
                    items.forEach { item ->
                        if (item.menuCode.isNotBlank() && item.quantity > 0) {
                            adjustMenuStock(item.menuCode, -item.quantity)
                        }
                    }
                }
            }
        }
    }

    suspend fun saveMenuItem(item: MenuItemRecord) {
        menuItemDao.upsert(MenuItemEntity.fromRecord(item))
    }

    suspend fun saveMenuItemsBulk(items: List<MenuItemRecord>) {
        if (items.isEmpty()) return
        menuItemDao.upsertAll(items.map { MenuItemEntity.fromRecord(it) })
    }

    suspend fun adjustMenuStock(code: String, delta: Int) {
        val trimmedCode = code.trim()
        val current = menuItemDao.getByCode(trimmedCode)
            ?: menuItemDao.getByCode(trimmedCode.uppercase())
            ?: return
        val nextStock = (current.stock + delta).coerceAtLeast(0)
        menuItemDao.updateStock(current.code, nextStock)
    }

    suspend fun deleteMenuItem(code: String) {
        menuItemDao.deleteByCode(code)
    }

    suspend fun saveBotSettings(settings: BotSettings) {
        botSettingsDao.save(BotSettingsEntity.fromDomain(settings))
    }

    suspend fun completeInitialSetup(
        storeName: String,
        whatsappNumber: String,
        initialCapitalAmount: Int,
        initialMenus: List<MenuItemRecord>,
    ) {
        val current = getBotSettingsSnapshot()
        val resolvedName = storeName.trim().ifBlank { current.storeName.ifBlank { "Usaha Saya" } }
        botSettingsDao.save(
            BotSettingsEntity.fromDomain(
                current.copy(
                    storeName = resolvedName,
                    whatsappNumber = whatsappNumber.trim(),
                    setupCompleted = true,
                )
            )
        )

        if (initialMenus.isNotEmpty()) {
            menuItemDao.upsertAll(initialMenus.map { MenuItemEntity.fromRecord(it) })
        }

        if (initialCapitalAmount > 0) {
            val now = System.currentTimeMillis()
            val dateLabel = SimpleDateFormat("dd MMM yyyy", Locale("in", "ID")).format(Date(now))
            cashflowDao.upsert(
                CashflowEntryEntity(
                    type = CashflowType.CAPITAL.name,
                    category = "Modal Awal",
                    title = "Modal Kas Awal Usaha",
                    amount = initialCapitalAmount,
                    note = "Dicatat saat pengaturan awal $resolvedName",
                    dateLabel = dateLabel,
                    createdAtMillis = now,
                )
            )
        }
    }

    suspend fun exportBackupJson(): String {
        val settings = botSettingsDao.get() ?: BotSettingsEntity.fromDomain(BotSettings())
        val menus = menuItemDao.getAllSnapshot()
        val orders = orderDao.getAllSnapshot()
        val cashflows = cashflowDao.getAllSnapshot()
        return KalaOrderBackupEngine.exportJson(
            settings = settings,
            menus = menus,
            orders = orders,
            cashflows = cashflows,
        )
    }

    suspend fun restoreFromBackupJson(rawJson: String): BackupRestoreSummary {
        val payload = KalaOrderBackupEngine.parseBackupJson(rawJson)
        val runRestore: suspend () -> BackupRestoreSummary = {
            orderDao.clearAll()
            cashflowDao.clearAll()
            menuItemDao.clearAll()
            botSettingsDao.save(payload.settings)
            if (payload.menus.isNotEmpty()) {
                menuItemDao.upsertAll(payload.menus)
            }
            if (payload.orders.isNotEmpty()) {
                orderDao.insertAll(payload.orders)
            }
            if (payload.cashflows.isNotEmpty()) {
                cashflowDao.upsertAll(payload.cashflows)
            }
            BackupRestoreSummary(
                menuCount = payload.menus.size,
                orderCount = payload.orders.size,
                cashflowCount = payload.cashflows.size,
            )
        }
        return database?.withTransaction { runRestore() } ?: runRestore()
    }

    suspend fun resetSelectedData(selection: DataResetSelection) {
        if (selection.clearOrders) {
            orderDao.clearAll()
        }
        if (selection.clearCashflow) {
            cashflowDao.clearAll()
        }
        if (selection.clearMenu) {
            menuItemDao.clearAll()
        }
        if (selection.clearBotLogs) {
            botActivityLogDao.clearAll()
            botContactStateDao.clearAll()
        }
    }

    suspend fun saveCashflowEntry(entry: CashflowEntryRecord) {
        val label = entry.dateLabel.ifBlank {
            SimpleDateFormat("dd MMM yyyy", Locale("in", "ID")).format(Date(entry.createdAtMillis))
        }
        cashflowDao.upsert(
            CashflowEntryEntity.fromRecord(entry.copy(dateLabel = label))
        )
    }

    suspend fun deleteCashflowEntry(id: Long) {
        cashflowDao.deleteById(id)
    }

    suspend fun getOrderByCode(orderCode: String): OrderRecord? =
        orderDao.getByOrderCode(orderCode.trim())?.toRecord()

    suspend fun updateOrderPaymentStatus(
        orderId: Long,
        isPaid: Boolean,
        paymentMethod: PaymentMethod,
        paidAmount: Int,
    ) {
        orderDao.updatePaymentStatus(
            orderId = orderId,
            isPaid = isPaid,
            paymentMethod = paymentMethod.name,
            paidAmount = if (isPaid) paidAmount.coerceAtLeast(0) else 0,
        )
    }

    suspend fun createOrder(
        customerName: String,
        customerPhone: String,
        channel: OrderChannel,
        items: List<OrderLineItem>,
        note: String,
        paymentMethod: PaymentMethod = PaymentMethod.TUNAI,
        paidAmount: Int = 0,
        isPaid: Boolean = true,
    ): String = statusUpdateMutex.withLock {
        val runBlock: suspend () -> String = {
            val nextNumber = orderDao.getMaxId() + 1L
            val orderCode = "KO-${nextNumber.toString().padStart(4, '0')}"
            val total = items.sumOf { it.subtotal }
            val now = System.currentTimeMillis()
            val timeLabel = SimpleDateFormat("HH:mm", Locale("in", "ID")).format(Date(now))

            val entity = OrderEntity(
                orderCode = orderCode,
                customerName = customerName.ifBlank { "Pelanggan Walk-in" },
                customerPhone = customerPhone.ifBlank { "-" },
                channel = channel.name,
                status = OrderStatus.MENUNGGU.name,
                itemsJson = OrderEntity.encodeLineItems(items),
                totalAmount = total,
                note = note.trim(),
                timestampLabel = timeLabel,
                createdAtMillis = now,
                paymentMethod = paymentMethod.name,
                paidAmount = if (isPaid) paidAmount.coerceAtLeast(0) else 0,
                isPaid = isPaid,
            )
            orderDao.insert(entity)

            // Decrement stock for ordered menu items atomically with the order insert
            items.forEach { line ->
                if (line.menuCode.isNotBlank() && line.quantity > 0) {
                    adjustMenuStock(line.menuCode, -line.quantity)
                }
            }
            orderCode
        }
        database?.withTransaction { runBlock() } ?: runBlock()
    }

    /**
     * Parses Indonesian WhatsApp shorthand orders such as "2 A1, 1 B1" or "A2 1, B2 2".
     */
    fun parseWhatsAppMessage(
        message: String,
        catalog: List<MenuItemRecord>,
    ): List<OrderLineItem> {
        if (message.isBlank() || catalog.isEmpty()) return emptyList()
        val catalogByCode = catalog.associateBy { it.code.uppercase() }
        val quantities = linkedMapOf<String, Int>()

        val qtyFirstRegex = Regex("""(\d+)\s*[xX*]?\s*([A-Za-z]\d+)\b""")
        val codeFirstRegex = Regex("""\b([A-Za-z]\d+)\s*[xX*:\-]?\s*(\d+)\b""")

        val matchedSpans = mutableListOf<IntRange>()
        qtyFirstRegex.findAll(message).forEach { match ->
            val qty = match.groupValues[1].toIntOrNull()?.coerceIn(1, 99) ?: 1
            val code = match.groupValues[2].uppercase()
            if (catalogByCode.containsKey(code)) {
                quantities[code] = (quantities[code] ?: 0) + qty
                matchedSpans.add(match.range)
            }
        }

        codeFirstRegex.findAll(message).forEach { match ->
            val overlaps = matchedSpans.any { span ->
                match.range.first <= span.last && span.first <= match.range.last
            }
            if (!overlaps) {
                val code = match.groupValues[1].uppercase()
                val qty = match.groupValues[2].toIntOrNull()?.coerceIn(1, 99) ?: 1
                if (catalogByCode.containsKey(code)) {
                    quantities[code] = (quantities[code] ?: 0) + qty
                    matchedSpans.add(match.range)
                }
            }
        }

        // Fallback: bare menu codes like "A1 sama B1" -> quantity 1
        if (quantities.isEmpty()) {
            val bareCodeRegex = Regex("""\b([A-Za-z]\d+)\b""")
            bareCodeRegex.findAll(message).forEach { match ->
                val code = match.groupValues[1].uppercase()
                if (catalogByCode.containsKey(code)) {
                    quantities[code] = (quantities[code] ?: 0) + 1
                }
            }
        }

        return quantities.mapNotNull { (code, qty) ->
            val item = catalogByCode[code] ?: return@mapNotNull null
            OrderLineItem(
                menuCode = item.code,
                menuName = item.name,
                quantity = qty,
                unitPrice = item.price,
            )
        }
    }

    companion object {
        fun fromContext(context: Context): KalaOrderRepository {
            val db = KalaOrderDatabase.getInstance(context)
            return KalaOrderRepository(
                menuItemDao = db.menuItemDao(),
                orderDao = db.orderDao(),
                botSettingsDao = db.botSettingsDao(),
                botContactStateDao = db.botContactStateDao(),
                botActivityLogDao = db.botActivityLogDao(),
                cashflowDao = db.cashflowDao(),
                database = db,
            )
        }
    }
}
