package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KalaOrderBackupAndRecapTest {

    private lateinit var db: KalaOrderDatabase
    private lateinit var repository: KalaOrderRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, KalaOrderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = KalaOrderRepository(
            menuItemDao = db.menuItemDao(),
            orderDao = db.orderDao(),
            botSettingsDao = db.botSettingsDao(),
            botContactStateDao = db.botContactStateDao(),
            botActivityLogDao = db.botActivityLogDao(),
            cashflowDao = db.cashflowDao(),
            database = db,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun backupExportAndRestore_preservesMenusOrdersPaymentMethodsAndCashflow() = runTest {
        repository.saveMenuItem(
            MenuItemRecord("A1", "Nasi Goreng", MenuCategory.MAKANAN, 22_000, 10, true)
        )
        val code1 = repository.createOrder(
            customerName = "Rina",
            customerPhone = "Meja 1",
            channel = OrderChannel.KASIR,
            items = listOf(OrderLineItem("A1", "Nasi Goreng", 1, 22_000)),
            note = "",
            paymentMethod = PaymentMethod.TUNAI,
            paidAmount = 50_000,
        )
        val code2 = repository.createOrder(
            customerName = "Budi",
            customerPhone = "Meja 2",
            channel = OrderChannel.KASIR,
            items = listOf(OrderLineItem("A1", "Nasi Goreng", 2, 22_000)),
            note = "",
            paymentMethod = PaymentMethod.QRIS,
            paidAmount = 44_000,
        )
        val codeKasbon = repository.createOrder(
            customerName = "Pak RT",
            customerPhone = "Meja 3",
            channel = OrderChannel.KASIR,
            items = listOf(OrderLineItem("A1", "Nasi Goreng", 1, 22_000)),
            note = "Bayar sore",
            paymentMethod = PaymentMethod.TUNAI,
            paidAmount = 0,
            isPaid = false,
        )
        val order1 = repository.getOrderByCode(code1)!!
        val order2 = repository.getOrderByCode(code2)!!
        val orderKasbon = repository.getOrderByCode(codeKasbon)!!
        repository.updateOrderStatus(order1.id, OrderStatus.SELESAI)
        repository.updateOrderStatus(order2.id, OrderStatus.SELESAI)
        repository.updateOrderStatus(orderKasbon.id, OrderStatus.SELESAI)

        // Check FinanceRecapEngine payment method breakdown, Kasbon & Top Menus
        val summary = FinanceRecapEngine.computeSummary(
            orders = repository.orders.first(),
            cashflowEntries = emptyList(),
            period = FinancePeriod.ALL_TIME,
            selectedMonth = FinanceYearMonth.current(),
        )
        val tunai = summary.incomeByPaymentMethod.first { it.method == PaymentMethod.TUNAI }
        val qris = summary.incomeByPaymentMethod.first { it.method == PaymentMethod.QRIS }
        assertEquals(22_000, tunai.amount)
        assertEquals(1, tunai.count)
        assertEquals(44_000, qris.amount)
        assertEquals(1, qris.count)
        assertEquals(22_000, summary.unpaidOrderTotal)
        assertEquals(1, summary.unpaidOrderCount)
        assertEquals(3, summary.topMenus.first().totalQty)

        // Export JSON, wipe DB, then restore
        val json = repository.exportBackupJson()
        repository.resetSelectedData(DataResetSelection(clearOrders = true, clearCashflow = true, clearMenu = true, clearBotLogs = true))
        assertEquals(0, repository.getOrderCountSnapshot())

        val restored = repository.restoreFromBackupJson(json)
        assertEquals(1, restored.menuCount)
        assertEquals(3, restored.orderCount)
        val restoredOrder1 = repository.getOrderByCode(code1)!!
        assertEquals(PaymentMethod.TUNAI, restoredOrder1.paymentMethod)
        assertEquals(50_000, restoredOrder1.paidAmount)
        assertEquals(28_000, restoredOrder1.changeAmount)
        assertTrue(FinanceRecapEngine.buildWhatsAppRecapText(summary, "Kedai Alfa").contains("QRIS"))
    }
}
