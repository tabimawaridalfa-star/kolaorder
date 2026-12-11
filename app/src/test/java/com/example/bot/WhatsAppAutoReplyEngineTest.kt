package com.example.bot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BotLogOutcome
import com.example.data.KalaOrderDatabase
import com.example.data.KalaOrderRepository
import com.example.data.MenuCategory
import com.example.data.MenuItemRecord
import com.example.data.OrderStatus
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
class WhatsAppAutoReplyEngineTest {

    private lateinit var db: KalaOrderDatabase
    private lateinit var repository: KalaOrderRepository
    private lateinit var engine: WhatsAppAutoReplyEngine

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
        engine = WhatsAppAutoReplyEngine(repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun statusAndCancelCommands_verifyOwnerAndRestoreStock() = runTest {
        repository.saveMenuItem(
            MenuItemRecord(
                code = "A1",
                name = "Nasi Goreng",
                category = MenuCategory.MAKANAN,
                price = 20_000,
                stock = 10,
                isAvailable = true,
            )
        )

        val orderDecision = engine.processIncomingMessage(
            senderName = "Budi",
            senderPhoneOrTag = "WhatsApp",
            sourceAppLabel = "WhatsApp",
            incomingMessage = "2 A1",
            isGroupChat = false,
        )
        val orderCode = orderDecision.createdOrderCode!!
        assertEquals(BotLogOutcome.CREATED_ORDER, orderDecision.outcome)
        assertEquals(8, db.menuItemDao().getByCode("A1")!!.stock)

        // Cek STATUS
        val statusDecision = engine.processIncomingMessage(
            senderName = "Budi",
            senderPhoneOrTag = "WhatsApp",
            sourceAppLabel = "WhatsApp",
            incomingMessage = "STATUS $orderCode",
            isGroupChat = false,
        )
        assertEquals(BotLogOutcome.CHECKED_STATUS, statusDecision.outcome)
        assertTrue(statusDecision.replyText!!.contains("Menunggu"))

        // Orang lain tidak boleh membatalkan pesanan Budi
        val otherCancel = engine.processIncomingMessage(
            senderName = "Orang Lain",
            senderPhoneOrTag = "WhatsApp",
            sourceAppLabel = "WhatsApp",
            incomingMessage = "BATAL $orderCode",
            isGroupChat = false,
        )
        assertEquals(BotLogOutcome.CANCELLED_ORDER, otherCancel.outcome)
        assertTrue(otherCancel.replyText!!.contains("pemesan aslinya"))
        assertEquals(OrderStatus.MENUNGGU, repository.getOrderByCode(orderCode)!!.status)

        // Pemesan asli membatalkan -> status DIBATALKAN dan stok kembali 10
        val ownerCancel = engine.processIncomingMessage(
            senderName = "Budi",
            senderPhoneOrTag = "WhatsApp",
            sourceAppLabel = "WhatsApp",
            incomingMessage = "BATAL $orderCode",
            isGroupChat = false,
        )
        assertEquals(BotLogOutcome.CANCELLED_ORDER, ownerCancel.outcome)
        assertEquals(OrderStatus.DIBATALKAN, repository.getOrderByCode(orderCode)!!.status)
        assertEquals(10, db.menuItemDao().getByCode("A1")!!.stock)
    }
}
