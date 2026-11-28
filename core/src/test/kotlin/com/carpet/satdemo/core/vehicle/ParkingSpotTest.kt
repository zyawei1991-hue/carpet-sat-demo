package com.carpet.satdemo.core.vehicle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ParkingSpotTest {

    @Test
    fun `有效定位才能成桩 零点和超界一律拒`() {
        assertNull(ParkingSpot.fromOrNull(0.0, 0.0, 1L))
        assertNull(ParkingSpot.fromOrNull(null, 120.0, 1L))
        assertNull(ParkingSpot.fromOrNull(91.0, 120.0, 1L))
        assertNull(ParkingSpot.fromOrNull(30.0, 181.0, 1L))
        val spot = ParkingSpot.fromOrNull(31.166546, 121.395718, 1_700_000_000_000L)
        assertNotNull(spot)
        spot!!
        assertEquals(311_665_460, spot.latE7)
        assertEquals(1_213_957_180, spot.lonE7)
        assertEquals("31.167, 121.396", spot.describe())
    }

    @Test
    fun `落盘文本坏掉时回 null 而不是半个车位`() {
        val spot = ParkingSpot(311_665_460, 1_213_957_180, 1_700_000_000_000L)
        val round = ParkingSpot.decode(ParkingSpot.encode(spot))
        assertEquals(spot, round)
        assertNull(ParkingSpot.decode(null))
        assertNull(ParkingSpot.decode(""))
        assertNull(ParkingSpot.decode("31/121"))
        assertNull(ParkingSpot.decode("abc/def/ghi"))
        assertNull(ParkingSpot.decode("9000000000/0/1"))
    }

    @Test
    fun `定位太新太旧的分界 与 maxAge 同口径`() {
        val now = 1_700_000_000_000L
        assertNotNull(ParkingRecorder.spotOrNull(31.0, 121.0, ageS = 0, nowMs = now))
        assertNotNull(ParkingRecorder.spotOrNull(31.0, 121.0, ageS = 120, nowMs = now))
        // 超过 120 秒的旧点：宁可不记，也不把车主领到一个空车位
        assertNull(ParkingRecorder.spotOrNull(31.0, 121.0, ageS = 121, nowMs = now))
        // fixAge 报不上来（null）不等于无效：寻车卡同口径，坐标在就认
        assertNotNull(ParkingRecorder.spotOrNull(31.0, 121.0, ageS = null, nowMs = now))
        assertNull(ParkingRecorder.spotOrNull(0.0, 0.0, ageS = 5, nowMs = now))
    }
}
