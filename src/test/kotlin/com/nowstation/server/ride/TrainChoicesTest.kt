package com.nowstation.server.ride

import com.nowstation.server.subway.StationMaps
import com.nowstation.server.subway.SubwayLine.SUIN_BUNDANG
import com.nowstation.server.subway.TrainStatus
import com.nowstation.server.subway.TrainStatus.ARRIVED
import com.nowstation.server.subway.TrainStatus.DEPARTED
import com.nowstation.server.subway.TrainStatus.ENTERING
import com.nowstation.server.tracking.TrainKey
import com.nowstation.server.tracking.TrainState
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** 실제 수인분당선 역 순서 위에서. 태평 → 강남은 수인분당 왕십리 방면(updnLine 0)으로 선릉까지. */
class TrainChoicesTest {
    private val maps = StationMaps.load()
    private val now: Instant = Instant.parse("2026-11-19T09:50:00Z")
    private val map = maps[SUIN_BUNDANG]
    private val leg = RoutePlanner.plan(maps, "태평", "강남")!!.legs.first()

    private fun train(no: String, station: String, status: TrainStatus = ARRIVED, updn: String = "0", terminal: String = "왕십리", seenAgo: Long = 10, express: Boolean = false) =
        TrainState(TrainKey(SUIN_BUNDANG, no), map.stationId(station)!!, status, updn, map.stationId(terminal)!!, now, now.minusSeconds(seenAgo), express = express)

    private fun strip(vararg trains: TrainState) = TrainChoices.strip(maps, trains.toList(), leg, now, Duration.ofMinutes(2))

    @Test
    fun `노선도는 타는 역 네 정거장 전부터 환승역 직전까지, 경로 방향 순서`() {
        val s = strip()
        assertEquals(listOf("서현", "이매", "야탑", "모란", "태평", "가천대", "복정", "수서"), s.stations.take(8))
        assertEquals("선릉", s.stations.last())
        assertEquals(4, s.boardIndex)
    }

    @Test
    fun `경로 방향 열차만, 타는 역에서 가까운 순으로 올린다(반대 방향·오래된 소식·노선도 밖은 뺀다)`() {
        val s = strip(
            train("6208", "이매", ENTERING),
            train("6206", "모란"),
            train("6204", "복정"),
            train("OPP", "가천대", updn = "1", terminal = "인천"),
            train("STALE", "가천대", seenAgo = 300),
            train("FAR", "정자"),
        )
        assertEquals(listOf("6208" to -3, "6206" to -1, "6204" to 2), s.trains.map { it.key.trainNo to it.stopsFromBoard })
    }

    @Test
    fun `골라 둘 열차는 타는 역에 서 있거나 가장 가까이 들어오는 열차`() {
        assertEquals("6206", TrainChoices.suggest(strip(train("6208", "이매"), train("6206", "모란"), train("6204", "복정")))?.key?.trainNo)
        assertEquals("AT", TrainChoices.suggest(strip(train("AT", "태평"), train("6206", "모란")))?.key?.trainNo)
        assertEquals("6206", TrainChoices.suggest(strip(train("GONE", "태평", DEPARTED), train("6206", "모란")))?.key?.trainNo, "이미 떠난 열차는 고르지 않는다")
    }

    @Test
    fun `전광판 말투와 약 몇 분`() {
        val s = strip(train("AT", "태평", ENTERING), train("PREV", "모란"), train("FAR", "야탑"))
        assertEquals(
            listOf("FAR" to "[2]번째 전역 (야탑)", "PREV" to "전역 도착 (모란)", "AT" to "태평 진입"),
            s.trains.map { it.key.trainNo to it.message },
        )
        assertEquals(listOf(4, 2, 0), s.trains.map { it.etaMinutes })
    }

    @Test
    fun `급행과 구간 끝(선릉)까지 가지 않는 열차는 뺀다`() {
        val s = strip(
            train("EXP", "모란", express = true), // 태평에 서지 않는 급행
            train("SHORT", "모란", terminal = "수서"), // 수서에서 끝나 선릉까지 못 감
            train("OK", "야탑"),
        )
        assertEquals(listOf("OK"), s.trains.map { it.key.trainNo })
    }

    @Test
    fun `위치정보가 일반이라 해도 도착정보가 급행이라 한 열차는 뺀다`() {
        val s = TrainChoices.strip(maps, listOf(train("6308", "이매"), train("6058", "서현")), leg, now, Duration.ofMinutes(2), expressTrainNos = setOf("6308"))
        assertEquals(listOf("6058"), s.trains.map { it.key.trainNo })
    }

    @Test
    fun `도착정보 원문에서 노선별 급행 번호를 고른다`() {
        val body = """{"realtimeArrivalList":[{"subwayId":"1075","btrainNo":"6308","btrainSttus":"급행"},{"subwayId":"1075","btrainNo":"6058","btrainSttus":"일반"}]}"""
        val parsed = com.nowstation.server.subway.LiveExpressTrains(
            com.nowstation.server.subway.SeoulSubwayClient(org.springframework.web.client.RestClient.create(), "k",
                com.nowstation.server.subway.ApiCallBudget(java.time.Clock.systemUTC()), java.time.Clock.systemUTC()),
            java.time.Clock.systemUTC(),
        ).parse(body)
        assertEquals(mapOf("1075" to setOf("6308")), parsed)
    }

    @Test
    fun `신도림행은 합정까지 못 가도 노선도에 올린다(대림에서 갈아탐), 다른 데서 끝나는 열차는 뺀다`() {
        val line2 = maps[com.nowstation.server.subway.SubwayLine.LINE_2]
        val leg2 = RoutePlanner.plan(maps, "선릉", "합정")!!.legs.single()
        fun t(no: String, station: String, terminal: String) = TrainState(
            TrainKey(com.nowstation.server.subway.SubwayLine.LINE_2, no), line2.stationId(station)!!, ARRIVED, "0", line2.stationId(terminal)!!, now, now.minusSeconds(10),
        )
        val s = TrainChoices.strip(maps, listOf(t("SDR", "삼성", "신도림"), t("SADANG", "종합운동장", "사당"), t("EUL", "잠실", "을지로입구")), leg2, now, Duration.ofMinutes(2))
        assertEquals(listOf("EUL", "SDR"), s.trains.map { it.key.trainNo })
        assertEquals("SDR", TrainChoices.suggest(s)?.key?.trainNo, "먼저 오는 열차를 골라 둔다")
    }
}
