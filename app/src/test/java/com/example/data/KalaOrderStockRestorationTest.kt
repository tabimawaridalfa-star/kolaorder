package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KalaOrderStockRestorationTest {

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
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun cancelOrder_restoresStock_andOtherTransitionsDoNotChangeStock() = runTest {
        // Kopi Susu Gula Aren stok 29
        repository.saveMenuItem(
            MenuItemRecord(
                code = "B3",
                name = "Kopi Susu Gula Aren",
                category = MenuCategory.MINUMAN,
                price = 15000,
                stock = 29,
                isAvailable = true,
            )
        )

        // Buat pesanan 1x -> stok jadi 28
        repository.createOrder(
            customerName = "Pelanggan A",
            customerPhone = "08123456789",
            channel = OrderChannel.KASIR,
            items = listOf(OrderLineItem("B3", "Kopi Susu Gula Aren", 1, 15000)),
            note = "",
        )
        val firstOrder = repository.orders.first().first()
        assertEquals(28, db.menuItemDao().getByCode("B3")!!.stock)
        assertTrue(db.menuItemDao().getByCode("B3")!!.isAvailable)

        // Tekan Tolak (DIBATALKAN) -> stok kembali 29
        repository.updateOrderStatus(firstOrder.id, OrderStatus.DIBATALKAN)
        assertEquals(29, db.menuItemDao().getByCode("B3")!!.stock)
        assertTrue(db.menuItemDao().getByCode("B3")!!.isAvailable)

        // Cegah pengembalian ganda saat update ke DIBATALKAN dipanggil lagi
        repository.updateOrderStatus(firstOrder.id, OrderStatus.DIBATALKAN)
        assertEquals(29, db.menuItemDao().getByCode("B3")!!.stock)

        // Buat pesanan lain 1x -> stok jadi 28
        repository.createOrder(
            customerName = "Pelanggan B",
            customerPhone = "08198765432",
            channel = OrderChannel.WHATSAPP,
            items = listOf(OrderLineItem("B3", "Kopi Susu Gula Aren", 1, 15000)),
            note = "",
        )
        val secondOrder = repository.orders.first().first { it.customerName == "Pelanggan B" }
        assertEquals(28, db.menuItemDao().getByCode("B3")!!.stock)

        // Transisi Menunggu -> Diproses -> Selesai tidak mengubah stok
        repository.updateOrderStatus(secondOrder.id, OrderStatus.DIPROSES)
        assertEquals(28, db.menuItemDao().getByCode("B3")!!.stock)

        repository.updateOrderStatus(secondOrder.id, OrderStatus.SELESAI)
        assertEquals(28, db.menuItemDao().getByCode("B3")!!.stock)
    }

    @Test
    fun cancelAndReopenOrder_updatesAvailabilityAndClampsStockAtZero() = runTest {
        // Menu stok 2 -> dipesan 2x -> stok 0 (habis)
        repository.saveMenuItem(
            MenuItemRecord(
                code = "A1",
                name = "Nasi Goreng Spesial",
                category = MenuCategory.MAKANAN,
                price = 22000,
                stock = 2,
                isAvailable = true,
            )
        )

        repository.createOrder(
            customerName = "Rina",
            customerPhone = "0811111111",
            channel = OrderChannel.KASIR,
            items = listOf(OrderLineItem("A1", "Nasi Goreng Spesial", 2, 22000)),
            note = "",
        )
        val order = repository.orders.first().first()
        val afterOrder = db.menuItemDao().getByCode("A1")!!
        assertEquals(0, afterOrder.stock)
        assertFalse(afterOrder.isAvailable)

        // Dibatalkan -> stok kembali 2 dan isAvailable kembali true (tersedia)
        repository.updateOrderStatus(order.id, OrderStatus.DIBATALKAN)
        val afterCancel = db.menuItemDao().getByCode("A1")!!
        assertEquals(2, afterCancel.stock)
        assertTrue(afterCancel.isAvailable)

        // Simulasikan stok tinggal 1 sebelum pesanan batal dikembalikan ke antrean
        repository.adjustMenuStock("A1", -1)
        assertEquals(1, db.menuItemDao().getByCode("A1")!!.stock)

        // Pesanan Dibatalkan dikembalikan ke MENUNGGU -> stok dikurangi 2, clamped minimal 0, isAvailable false
        repository.updateOrderStatus(order.id, OrderStatus.MENUNGGU)
        val afterReopen = db.menuItemDao().getByCode("A1")!!
        assertEquals(0, afterReopen.stock)
        assertFalse(afterReopen.isAvailable)
    }
}
