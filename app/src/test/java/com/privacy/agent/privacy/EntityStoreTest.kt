package com.privacy.agent.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EntityStoreTest {

    private fun store(): EntityStore = EntityStore().also { it.newSession() }

    @Test
    fun exactMatchAcrossModalitiesSharesIdAndPlaceholder() {
        val store = store()
        val task = store.observe(
            EntityCandidate("phone", "19977776666", Modality.TASK, source = "task")
        )
        val ocr = store.observe(
            EntityCandidate("phone", "19977776666", Modality.OCR, source = "ocr")
        )
        val a11y = store.observe(
            EntityCandidate("phone", "199 7777 6666", Modality.A11Y, source = "a11y")
        )

        assertEquals(task.id, ocr.id)
        assertEquals(task.id, a11y.id)
        assertEquals("PHONE_1", task.placeholder)
        assertEquals(3, store.occurrences(task.id).size)
    }

    @Test
    fun fuzzyMatchMergesOcrTypo() {
        val store = store()
        val original = store.observe(
            EntityCandidate("address", "浙江省杭州市西湖区文三路88号", Modality.OCR)
        )
        val ocrTypo = store.observe(
            EntityCandidate("address", "浙江省杭州市西湖区文三路8号", Modality.OCR)
        )

        assertEquals(original.id, ocrTypo.id)
        assertEquals(1, store.entities().size)
    }

    @Test
    fun differentTypesWithSameValueStaySeparate() {
        val store = store()
        val phone = store.observe(EntityCandidate("phone", "13800138000", Modality.TASK))
        val account = store.observe(EntityCandidate("account", "13800138000", Modality.OCR))

        assertNotEquals(phone.id, account.id)
        assertEquals("PHONE_1", phone.placeholder)
        assertEquals("ACCOUNT_1", account.placeholder)
    }

    @Test
    fun resolveRestoresOriginalValue() {
        val store = store()
        val entity = store.observe(
            EntityCandidate("phone", "19977776666", Modality.TASK)
        )

        assertEquals(
            "call 19977776666 now",
            store.resolve("call ${entity.placeholder} now")
        )
    }

    @Test
    fun newSessionIsolatesAndResetsCounters() {
        val store = store()
        val firstSession = store.currentSessionId()
        store.observe(EntityCandidate("phone", "19977776666", Modality.TASK))
        store.newSession()

        assertNotEquals(firstSession, store.currentSessionId())
        assertNull(store.find("19977776666", "phone"))
        val next = store.observe(EntityCandidate("phone", "19977776666", Modality.TASK))
        assertEquals("PHONE_1", next.placeholder)
        assertEquals(1, store.entities().size)
    }

    @Test
    fun duplicateOccurrenceIsDeduplicated() {
        val store = store()
        val candidate = EntityCandidate("name", "张明远", Modality.OCR, box = listOf(1, 2, 3, 4))
        store.observe(candidate)
        store.observe(candidate)

        val entity = store.find("张明远", "name")!!
        assertEquals(1, store.occurrences(entity.id).size)
    }

    @Test
    fun placeholdersAreCountedPerType() {
        val store = store()
        val first = store.observe(EntityCandidate("phone", "13800138000", Modality.TASK))
        val second = store.observe(EntityCandidate("phone", "13900139000", Modality.TASK))
        val name = store.observe(EntityCandidate("name", "张明远", Modality.OCR))

        assertEquals("PHONE_1", first.placeholder)
        assertEquals("PHONE_2", second.placeholder)
        assertEquals("NAME_1", name.placeholder)
    }

    @Test
    fun fullWidthDigitsAreCanonicalized() {
        assertEquals("13800138000", EntityStore.normalize("１３８-００１３-８０００"))
        assertEquals("张明远", EntityStore.normalize("张 明 远"))
    }

    @Test
    fun observeReturnsSameInstanceForExactRepeat() {
        val store = store()
        val first = store.observe(EntityCandidate("phone", "19977776666", Modality.TASK))
        val second = store.observe(EntityCandidate("phone", "19977776666", Modality.OCR))
        assertSame(first, second)
    }

    @Test
    fun similarityIsSane() {
        assertTrue(EntityStore.similarity("张明远", "张明远") == 1.0)
        assertTrue(EntityStore.similarity("张明远", "张明远先生") > 0.5)
        assertTrue(EntityStore.similarity("abc", "xyz") < 0.5)
    }
}
