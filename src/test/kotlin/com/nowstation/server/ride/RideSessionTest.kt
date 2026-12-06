package com.nowstation.server.ride

import com.nowstation.server.subway.StationMaps
import com.nowstation.server.subway.SubwayLine
import com.nowstation.server.subway.SubwayLine.LINE_2
import com.nowstation.server.subway.SubwayLine.SUIN_BUNDANG
import com.nowstation.server.subway.TrainPosition
import com.nowstation.server.subway.TrainStatus
import com.nowstation.server.subway.TrainStatus.ARRIVED
import com.nowstation.server.subway.TrainStatus.DEPARTED
import com.nowstation.server.subway.TrainStatus.ENTERING
import com.nowstation.server.tracking.TrainKey
import com.nowstation.server.tracking.TrainTracker
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** 실제 역 데이터 위에서 시간 순서대로 열차 위치·폰 움직임을 흘려 넣어 확인한다. 시각은 시작부터 초. */
class RideSessionTest {
    private val maps = StationMaps.load()
    private val t0: Instant = Instant.parse("2026-11-16T23:20:00Z")
    private fun at(s: Long) = t0.plusSeconds(s)

    /** 폰 움직임을 판단에 쓰던 때의 규칙(지금은 꺼 둠, [RideRules.useMotion]). 그때의 판단을 지키는 테스트가 쓴다. */
    private val motionOn = RideRules(useMotion = true)

    private inner class Harness(origin: String, destination: String? = null, rules: RideRules = RideRules()) {
        val tracker = TrainTracker()
        val session = RideSession("r1", origin, destination, at(0), maps, rules)

        /** 한 노선에서 받은 위치. updn: 수인분당 "0"=왕십리 방면, 2호선 "0"=내선. */
        fun trains(s: Long, line: SubwayLine, vararg trains: Triple<String, String, TrainStatus>, updn: String = "0", terminal: String = "") {
            val terminalId = if (terminal.isEmpty()) "" else maps[line].stationId(terminal)!!
            val positions = trains.map { (no, stationName, status) ->
                val id = maps[line].paths.flatMap { it.stations }.first { it.name == stationName }.id
                TrainPosition(line, no, id, stationName, status, updn, terminalId, terminal, null, express = false, lastTrain = false)
            }
            session.onTrainEvents(tracker.update(line, positions, at(s)), at(s)) { tracker.state(it)?.terminalStationId }
        }

        fun moving(s: Long) = session.onMotion(MotionEvent(MotionKind.MOVING, at(s)), at(s))
        fun stopped(s: Long) = session.onMotion(MotionEvent(MotionKind.STOPPED, at(s)), at(s))
        fun tick(s: Long) = session.tick(at(s))
        fun view(s: Long) = session.view(tracker, at(s))
        fun riding() = assertIs<RidePhase.Riding>(session.phase).train
    }

    @Test
    fun `태평에서 기다리다 폰과 같이 출발한 열차에 탄다`() {
        val h = Harness("태평", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("6050", "태평", ARRIVED))
        h.moving(30) // 실제 출발. 서버는 40초 뒤에야 다음 역에서 열차를 본다
        h.trains(70, SUIN_BUNDANG, Triple("6050", "가천대", ENTERING))

        assertEquals(TrainKey(SUIN_BUNDANG, "6050"), h.riding())
        assertEquals(RideView(RideStatus.MOVING, SUIN_BUNDANG, "가천대", "복정", false), h.view(70))
    }

    @Test
    fun `내릴 역이 있으면 반대 방향 열차가 떠날 때 폰이 흔들려도 타지 않고, 내릴 역 쪽 열차를 기다린다`() {
        val h = Harness("태평", "야탑", rules = motionOn)
        h.stopped(0)
        h.trains(0, SUIN_BUNDANG, Triple("W", "태평", ARRIVED), updn = "0") // 가천대·복정 방면
        h.moving(30) // 승강장에서 걷다 흔들림. 마침 반대편 W가 떠남
        h.stopped(50)
        h.trains(70, SUIN_BUNDANG, Triple("W", "가천대", ENTERING), updn = "0")
        h.tick(200)
        assertIs<RidePhase.Waiting>(h.session.phase, "야탑에 가지 않는 열차다")

        h.trains(300, SUIN_BUNDANG, Triple("Y", "태평", ARRIVED), updn = "1") // 모란·야탑 방면
        h.moving(330)
        h.trains(370, SUIN_BUNDANG, Triple("Y", "모란", ENTERING), updn = "1")

        assertEquals("Y", h.riding().trainNo)
        assertEquals(RideView(RideStatus.MOVING, SUIN_BUNDANG, "모란", "야탑", false), h.view(370), "모란으로 가는 중(야탑까지 두 정거장)은 아직")
    }

    @Test
    fun `첫 열차를 놓치면 무시하고 폰과 같이 출발한 다음 열차를 따라간다`() {
        val h = Harness("태평", rules = motionOn)
        h.stopped(0)
        h.trains(0, SUIN_BUNDANG, Triple("A", "태평", ARRIVED))
        h.trains(70, SUIN_BUNDANG, Triple("A", "가천대", ENTERING)) // A 출발, 폰은 그대로
        h.tick(120)
        assertIs<RidePhase.Waiting>(h.session.phase)

        h.trains(300, SUIN_BUNDANG, Triple("A", "복정", ARRIVED), Triple("B", "태평", ARRIVED))
        h.moving(330)
        h.trains(370, SUIN_BUNDANG, Triple("A", "수서", ENTERING), Triple("B", "가천대", ENTERING))

        assertEquals("B", h.riding().trainNo)
    }

    @Test
    fun `한티에서 5분 정차하면 그동안 이번 역 한티, 다음 역 선릉으로 유지한다`() {
        val h = Harness("태평", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.moving(30)
        h.trains(70, SUIN_BUNDANG, Triple("T", "가천대", ENTERING))
        h.stopped(900)
        h.trains(940, SUIN_BUNDANG, Triple("T", "한티", ARRIVED))

        for (s in 940L..1240L step 20) {
            h.trains(s, SUIN_BUNDANG, Triple("T", "한티", ARRIVED))
            assertEquals(RideView(RideStatus.AT_STATION, SUIN_BUNDANG, "한티", "선릉", false), h.view(s), "${s}초")
        }
        assertIs<RidePhase.Riding>(h.session.phase)
    }

    @Test
    fun `선릉에서 내려 2호선으로 갈아타면 2호선 열차를 따라가고 역삼을 떠나면 하차 알림`() {
        val h = Harness("태평", destination = "강남", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.moving(30)
        h.trains(70, SUIN_BUNDANG, Triple("T", "가천대", ENTERING))
        h.stopped(1000)
        h.trains(1040, SUIN_BUNDANG, Triple("T", "선릉", ARRIVED))
        // 수인분당 열차는 떠나는데 폰은 멈춘 채(내려서 걸어감)
        h.trains(1100, SUIN_BUNDANG, Triple("T", "선정릉", ENTERING))
        h.tick(1150)
        assertEquals("선릉", assertIs<RidePhase.Waiting>(h.session.phase).stationName)

        h.trains(1200, LINE_2, Triple("2222", "선릉", ARRIVED))
        h.moving(1230)
        h.trains(1260, LINE_2, Triple("2222", "선릉", DEPARTED))

        assertEquals(TrainKey(LINE_2, "2222"), h.riding())
        assertEquals(RideView(RideStatus.MOVING, LINE_2, "역삼", "강남", false), h.view(1260), "역삼으로 가는 중(강남까지 두 정거장)은 아직")

        h.trains(1320, LINE_2, Triple("2222", "역삼", ARRIVED))
        h.stopped(1300)
        h.moving(1340)
        h.trains(1380, LINE_2, Triple("2222", "역삼", DEPARTED))
        assertEquals(RideView(RideStatus.MOVING, LINE_2, "강남", "교대", true), h.view(1380))
    }

    @Test
    fun `역 사이 터널에서 멈추면 사이 정차로 보여 준다`() {
        val h = Harness("선릉", rules = motionOn)
        h.trains(0, LINE_2, Triple("2222", "선릉", ARRIVED))
        h.moving(20)
        h.trains(40, LINE_2, Triple("2222", "선릉", DEPARTED))
        h.stopped(60)

        assertEquals(RideView(RideStatus.HOLDING_BETWEEN, LINE_2, "역삼", "강남", false), h.view(80))
    }

    @Test
    fun `탄 열차 소식이 2분 넘게 없으면 위치 확인 중`() {
        val h = Harness("태평", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.moving(30)
        h.trains(70, SUIN_BUNDANG, Triple("T", "가천대", ENTERING))

        assertEquals(RideStatus.STALE, h.view(70 + 121).status)
    }

    @Test
    fun `폰 움직임이 열차 출발 관측보다 늦게 도착해도 탄 열차를 찾는다`() {
        val h = Harness("태평", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.trains(70, SUIN_BUNDANG, Triple("T", "가천대", ENTERING))
        // 지하라 업로드가 늦어 80초에 도착한 30초 시각의 움직임
        h.session.onMotion(MotionEvent(MotionKind.MOVING, at(30)), at(80))

        assertEquals("T", h.riding().trainNo)
    }

    @Test
    fun `수인분당선은 출발을 다음 역에서야 알아도(2분 넘게 늦게) 탄 열차를 찾고, 다음 역 정차를 내림으로 오해하지 않는다`() {
        val h = Harness("태평", rules = motionOn)
        h.stopped(0)
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.moving(30) // 실제 출발
        h.trains(60, SUIN_BUNDANG, Triple("T", "태평", ARRIVED)) // 응답은 아직 태평 도착
        h.trains(120, SUIN_BUNDANG, Triple("T", "태평", ARRIVED))
        h.stopped(130) // 가천대 도착(폰)
        h.trains(170, SUIN_BUNDANG, Triple("T", "가천대", ENTERING)) // 그제야 태평 출발을 앎(움직임 140초 뒤)
        h.tick(240)
        assertEquals("T", h.riding().trainNo)

        h.moving(170) // 가천대 출발
        h.trains(320, SUIN_BUNDANG, Triple("T", "복정", ENTERING)) // 가천대 출발 관측(150초 뒤)
        h.stopped(300)
        h.tick(400)
        assertEquals("T", h.riding().trainNo, "가천대에서 내린 게 아니다")
    }

    @Test
    fun `이미 타고 가다가 켤 때 출발역을 열차가 곧 설 역(개포동)으로 하면 내 열차를 찾는다`() {
        val h = Harness("개포동", "왕십리", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("MINE", "대모산입구", ENTERING), Triple("BEHIND", "수서", ARRIVED))
        h.stopped(40) // 내 열차가 개포동에 섬
        h.trains(45, SUIN_BUNDANG, Triple("MINE", "개포동", ARRIVED), Triple("BEHIND", "대모산입구", ENTERING))
        h.moving(70) // 개포동 출발
        h.trains(110, SUIN_BUNDANG, Triple("MINE", "구룡", ENTERING), Triple("BEHIND", "대모산입구", ARRIVED))
        h.stopped(130) // 구룡에 섬
        h.moving(160) // 구룡 출발. 마침 뒤 열차가 개포동에 들어옴
        h.trains(170, SUIN_BUNDANG, Triple("MINE", "도곡", ENTERING), Triple("BEHIND", "개포동", ARRIVED))
        h.tick(200)

        assertEquals("MINE", h.riding().trainNo)
    }

    @Test
    fun `이미 지나온 역을 출발역으로 하면 뒤 열차를 탄 것으로 잘못 따라간다(현재 한계)`() {
        val h = Harness("개포동", "왕십리", rules = motionOn)
        // 내 열차는 이미 개포동을 떠나 구룡에 들어옴. 뒤 열차가 개포동에 서 있음
        h.trains(0, SUIN_BUNDANG, Triple("MINE", "구룡", ENTERING), Triple("BEHIND", "개포동", ARRIVED))
        h.stopped(20) // 구룡에 섬
        h.moving(50) // 구룡 출발 = 마침 뒤 열차도 개포동 출발
        h.trains(90, SUIN_BUNDANG, Triple("MINE", "도곡", ENTERING), Triple("BEHIND", "구룡", ENTERING))
        h.tick(130)

        assertEquals("BEHIND", h.riding().trainNo)
    }

    @Test
    fun `탄 열차가 이미 출발한 뒤에 누르면(자리에 앉고 나서) 출발역 태평으로는 내 열차를 못 찾는다(현재 한계)`() {
        val h = Harness("태평", "왕십리", rules = motionOn)
        // 내 열차는 누르기 20초 전에 태평을 떠남. 뒤 열차는 아직 멀리
        h.trains(0, SUIN_BUNDANG, Triple("MINE", "태평", ARRIVED))
        h.trains(40, SUIN_BUNDANG, Triple("MINE", "가천대", ENTERING))
        h.stopped(60) // 가천대에 섬
        h.moving(90) // 가천대 출발
        h.trains(130, SUIN_BUNDANG, Triple("MINE", "복정", ENTERING))
        h.tick(300)

        assertIs<RidePhase.Waiting>(h.session.phase)
    }

    @Test
    fun `사용자가 고른 열차는 폰 움직임 없이 바로 타고, 그 열차를 따라간다`() {
        val h = Harness("태평", "왕십리")
        h.trains(0, SUIN_BUNDANG, Triple("MINE", "가천대", ARRIVED), Triple("OTHER", "태평", ARRIVED))
        val gachon = maps[SUIN_BUNDANG].stationId("가천대")!!
        h.session.choose(TrainKey(SUIN_BUNDANG, "MINE"), gachon, at(5))

        assertEquals("MINE", h.riding().trainNo)
        h.trains(60, SUIN_BUNDANG, Triple("MINE", "복정", ENTERING), Triple("OTHER", "가천대", ENTERING))
        assertEquals(RideView(RideStatus.MOVING, SUIN_BUNDANG, "복정", "수서", false), h.view(60))
    }

    @Test
    fun `고른 열차는 폰이 가만히 있어도 그대로 따라가고, 환승역(선릉)에 오면 환승 알림 후 다음 구간을 기다린다`() {
        val h = Harness("태평", "강남")
        h.stopped(0)
        h.trains(0, SUIN_BUNDANG, Triple("6206", "모란", ENTERING))
        h.session.choose(TrainKey(SUIN_BUNDANG, "6206"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        h.trains(60, SUIN_BUNDANG, Triple("6206", "태평", ARRIVED))
        h.trains(120, SUIN_BUNDANG, Triple("6206", "가천대", ENTERING)) // 폰 움직임 없음: 그래도 따라간다
        h.tick(300)
        assertEquals("6206", h.riding().trainNo)
        assertEquals("선릉", h.session.detail(h.tracker, at(300)).target)

        h.trains(1000, SUIN_BUNDANG, Triple("6206", "선릉", ARRIVED))
        assertEquals("선릉", assertIs<RidePhase.Waiting>(h.session.phase).stationName)
        val d = h.session.detail(h.tracker, at(1000))
        assertEquals(RideNotice.TRANSFER, d.notice)
        assertEquals(LINE_2, h.session.wantsSuggestion()?.line, "서비스가 2호선 강남 방면 열차를 골라 두도록")
    }

    @Test
    fun `내릴 역에 오면 환승 대기로 바꾸지 않고 도착`() {
        val h = Harness("한티", "선릉")
        h.trains(0, SUIN_BUNDANG, Triple("T", "한티", ARRIVED))
        h.session.choose(TrainKey(SUIN_BUNDANG, "T"), maps[SUIN_BUNDANG].stationId("한티")!!, at(0))
        assertEquals(false, h.view(0).prepareToAlight, "아직 타는 역(한티)에 있다")
        h.trains(100, SUIN_BUNDANG, Triple("T", "선릉", ARRIVED))
        assertIs<RidePhase.Arrived>(h.session.phase)
        assertEquals(RideStatus.ARRIVED, h.view(100).status)
    }

    @Test
    fun `내릴 준비는 내릴 역 바로 앞 역을 떠날 때부터(출발 상태가 없는 수인분당선은 폰 출발로), 내릴 역에 오면 더 따라가지 않는다`() {
        // 2026-11-27 실기기(태평 → 왕십리 환승): 압구정로데오 → 서울숲 가는 중부터 "곧 왕십리"가 떠 두 정거장 앞이라 헷갈렸다(개발자 피드백)
        val h = Harness("선릉", "태평", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("9038", "복정", ARRIVED), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "9038"), maps[SUIN_BUNDANG].stationId("선릉")!!, at(0))
        assertEquals(false, h.view(0).prepareToAlight)

        h.trains(100, SUIN_BUNDANG, Triple("9038", "가천대", ENTERING), updn = "1")
        assertEquals("가천대", h.view(100).thisStation)
        assertEquals(false, h.view(100).prepareToAlight, "가천대로 가는 중(태평까지 두 정거장)에는 아직 아니다")
        h.stopped(140) // 폰도 가천대에 선 걸 느낌(이 역에서 선 걸 못 본 움직임은 출발로 보지 않는다)
        h.trains(150, SUIN_BUNDANG, Triple("9038", "가천대", ARRIVED), updn = "1")
        assertEquals(false, h.view(150).prepareToAlight, "가천대에 서 있을 때도 아직 아니다")

        h.moving(160)
        assertEquals("태평", h.view(170).thisStation)
        assertEquals(true, h.view(170).prepareToAlight, "가천대를 떠나 태평으로 가는 중 → 내릴 준비")

        h.trains(300, SUIN_BUNDANG, Triple("9038", "태평", ARRIVED), updn = "1")
        assertEquals(RidePhase.Arrived("태평", SUIN_BUNDANG, at(300)), h.session.phase)
        h.trains(450, SUIN_BUNDANG, Triple("9038", "모란", ARRIVED), updn = "1")
        assertEquals(RideStatus.ARRIVED, h.view(450).status)
        assertEquals("태평", h.view(450).thisStation, "열차가 모란으로 가도 태평 도착 그대로")
    }

    @Test
    fun `열차가 타는 역에 있는 동안에는 내릴 준비를 켜지 않는다(한 정거장 경로)`() {
        val h = Harness("태평", "모란")
        h.trains(0, SUIN_BUNDANG, Triple("T", "태평", ARRIVED), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "T"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        assertEquals(false, h.view(0).prepareToAlight, "태평에 서 있을 때 다음 역이 모란이어도 아직 아니다")
        h.trains(100, SUIN_BUNDANG, Triple("T", "모란", ENTERING), updn = "1")
        assertIs<RidePhase.Arrived>(h.session.phase)
    }

    @Test
    fun `공공 데이터가 도착을 늦게 보여 줘도 폰이 그 역에서 섰다가 떠나면 다음 역으로 넘긴다(센서가 먼저)`() {
        // 2026-11-16 녹화 6073 모란: 폰 정차 09:47:45 → 데이터 모란 진입 09:47:55 → 폰 출발 09:48:20 → 데이터 도착 09:48:36
        val h = Harness("태평", "야탑", rules = motionOn)
        h.trains(0, SUIN_BUNDANG, Triple("6073", "태평", ARRIVED), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "6073"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        h.moving(10)
        h.stopped(110)
        h.trains(120, SUIN_BUNDANG, Triple("6073", "모란", ENTERING), updn = "1")
        assertEquals("모란", h.view(120).thisStation)
        h.moving(145)
        assertEquals("야탑", h.view(150).thisStation, "데이터는 아직 모란 진입이지만 폰이 모란을 떠났다")
        assertEquals(true, h.view(150).prepareToAlight)
    }

    @Test
    fun `폰이 이 역에서 멈춘 걸 못 봤으면 데이터 도착 뒤 폰 움직임 한 번으로 떠났다고 보지 않는다`() {
        // 2026-12-02 실기기(태평 → 미금, 6567, 영상을 손에 들고 봄): 폰은 태평 정차(06:41:55) 뒤 9분 동안 출발·정차를 하나도 못 잡다가
        // 이매 도착(06:50:38) 17초 뒤 움직임 한 번(06:50:55, 폰을 만짐) → 이매에 서 있는데 "이번 역 서현" 배너가 떴다(개발자 제보)
        val h = Harness("태평", "미금", rules = motionOn)
        h.stopped(0)
        h.trains(0, SUIN_BUNDANG, Triple("6567", "태평", ENTERING), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "6567"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        h.trains(31, SUIN_BUNDANG, Triple("6567", "태평", ARRIVED), updn = "1")
        h.trains(93, SUIN_BUNDANG, Triple("6567", "모란", ENTERING), updn = "1")
        h.trains(139, SUIN_BUNDANG, Triple("6567", "모란", ARRIVED), updn = "1")
        h.trains(293, SUIN_BUNDANG, Triple("6567", "야탑", ENTERING), updn = "1")
        h.trains(355, SUIN_BUNDANG, Triple("6567", "야탑", ARRIVED), updn = "1")
        h.trains(477, SUIN_BUNDANG, Triple("6567", "이매", ENTERING), updn = "1")
        h.trains(523, SUIN_BUNDANG, Triple("6567", "이매", ARRIVED), updn = "1")
        h.moving(540)
        assertEquals("이매", h.view(544).thisStation, "폰이 이매에서 섰던 기록이 없다: 움직임 한 번은 폰을 만진 것일 수 있다")

        h.trains(615, SUIN_BUNDANG, Triple("6567", "서현", ENTERING), updn = "1")
        assertEquals("서현", h.view(615).thisStation, "데이터가 서현으로 가는 걸 보이면 넘어간다")
    }

    @Test
    fun `기본은 폰 움직임을 판단에 쓰지 않는다 - 역에서 섰다가 움직여도 데이터가 다음 역을 보일 때 넘어간다`() {
        // 2026-12-02 실기기: 붐비는 열차에서 앉아 영상을 보니 출발 16번 중 맞게 잡은 게 없고 틀린 출발 2번(개발자 결정: 센서는 꺼 둔다)
        val h = Harness("태평", "미금")
        h.trains(0, SUIN_BUNDANG, Triple("6567", "태평", ARRIVED), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "6567"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        h.trains(100, SUIN_BUNDANG, Triple("6567", "이매", ARRIVED), updn = "1")
        h.stopped(95)
        h.moving(120)
        assertEquals(RideView(RideStatus.AT_STATION, SUIN_BUNDANG, "이매", "서현", false), h.view(125))
        h.stopped(200) // 역 사이 정차로 보지도 않는다
        h.trains(190, SUIN_BUNDANG, Triple("6567", "서현", ENTERING), updn = "1")
        assertEquals(RideView(RideStatus.MOVING, SUIN_BUNDANG, "서현", "수내", false), h.view(210))
    }

    @Test
    fun `기본은 폰 움직임으로 탈 열차를 정하지 않는다(서버가 골라 두고 사람이 고친다)`() {
        val h = Harness("태평")
        h.trains(0, SUIN_BUNDANG, Triple("6050", "태평", ARRIVED))
        h.moving(30)
        h.trains(70, SUIN_BUNDANG, Triple("6050", "가천대", ENTERING))
        h.tick(200)
        assertIs<RidePhase.Waiting>(h.session.phase)
    }

    @Test
    fun `내릴 준비는 데이터가 열차를 내릴 역 바로 앞 역에 도착으로 보일 때부터(폰 움직임 없이)`() {
        // 센서를 끈 뒤: 수인분당선은 출발 상태가 없어 "앞 역을 떠남"을 모른다. 진입까지 기다리면 데이터가 늦어 거의 도착할 때 울린다
        val h = Harness("선릉", "태평")
        h.trains(0, SUIN_BUNDANG, Triple("9038", "복정", ARRIVED), updn = "1")
        h.session.choose(TrainKey(SUIN_BUNDANG, "9038"), maps[SUIN_BUNDANG].stationId("선릉")!!, at(0))
        h.trains(100, SUIN_BUNDANG, Triple("9038", "가천대", ENTERING), updn = "1")
        assertEquals(false, h.view(100).prepareToAlight, "가천대로 가는 중(태평까지 두 정거장)에는 아직 아니다")
        h.trains(150, SUIN_BUNDANG, Triple("9038", "가천대", ARRIVED), updn = "1")
        assertEquals(RideView(RideStatus.AT_STATION, SUIN_BUNDANG, "가천대", "태평", true), h.view(150), "가천대에 섰다 → 다음 역 태평, 내릴 준비")
        h.trains(250, SUIN_BUNDANG, Triple("9038", "태평", ENTERING), updn = "1")
        assertIs<RidePhase.Arrived>(h.session.phase)
    }

    @Test
    fun `최종 목적지까지 남은 정거장은 지금 구간 남은 수와 다음 구간을 더한다`() {
        val h = Harness("태평", "강남")
        h.trains(0, SUIN_BUNDANG, Triple("T", "수서", ARRIVED))
        h.session.choose(TrainKey(SUIN_BUNDANG, "T"), maps[SUIN_BUNDANG].stationId("태평")!!, at(0))
        val d = h.session.detail(h.tracker, at(0))
        assertEquals(6, d.remainingStops, "수서 → 선릉")
        assertEquals(8, d.totalRemainingStops, "수서 → 선릉 6 + 선릉 → 강남 2")
    }

    @Test
    fun `신도림행은 대림에서 내려 다음 열차로 갈아타게 한다(기사 안내와 같음)`() {
        val h = Harness("선릉", "합정")
        h.trains(0, LINE_2, Triple("SDR", "선릉", ARRIVED), terminal = "신도림")
        h.session.choose(TrainKey(LINE_2, "SDR"), maps[LINE_2].stationId("선릉")!!, at(0))

        h.trains(1500, LINE_2, Triple("SDR", "구로디지털단지", ARRIVED), terminal = "신도림")
        val d = h.session.detail(h.tracker, at(1500))
        assertEquals("대림", d.target, "이 열차로는 대림까지")
        assertEquals(1, d.remainingStops)
        assertEquals(6, d.totalRemainingStops, "구로디지털단지 → 합정")
        assertEquals(true, h.view(1500).prepareToAlight, "대림 바로 앞 역에 섰다")

        h.trains(1600, LINE_2, Triple("SDR", "대림", ARRIVED), terminal = "신도림")
        assertEquals("대림", assertIs<RidePhase.Waiting>(h.session.phase).stationName)
        assertEquals(RideNotice.TRANSFER, h.session.detail(h.tracker, at(1600)).notice)
        val next = h.session.wantsSuggestion()
        assertEquals(LINE_2, next?.line)
        assertEquals("대림" to "합정", next?.from to next?.to, "대림에서 합정 방면 다음 열차를 골라 두도록")
        assertEquals(next, h.session.currentLeg())
    }

    @Test
    fun `합정까지 가는 열차는 대림에서 내리게 하지 않는다`() {
        val h = Harness("선릉", "합정")
        h.trains(0, LINE_2, Triple("EUL", "선릉", ARRIVED), terminal = "을지로입구")
        h.session.choose(TrainKey(LINE_2, "EUL"), maps[LINE_2].stationId("선릉")!!, at(0))
        h.trains(1600, LINE_2, Triple("EUL", "대림", ARRIVED), terminal = "을지로입구")
        assertEquals("EUL", h.riding().trainNo)
        assertEquals("합정", h.session.detail(h.tracker, at(1600)).target)
    }

    @Test
    fun `신도림이나 대림이 내릴 역이면 신도림행을 그대로 타고 간다`() {
        for (dest in listOf("신도림", "대림")) {
            val h = Harness("선릉", dest)
            h.trains(0, LINE_2, Triple("SDR", "선릉", ARRIVED), terminal = "신도림")
            h.session.choose(TrainKey(LINE_2, "SDR"), maps[LINE_2].stationId("선릉")!!, at(0))
            h.trains(1600, LINE_2, Triple("SDR", "대림", ARRIVED), terminal = "신도림")
            assertEquals(dest, h.session.detail(h.tracker, at(1600)).target, "$dest: 갈아탈 역 없이 내릴 역까지")
            if (dest == "신도림") assertEquals("SDR", h.riding().trainNo, "대림에서 내리게 하지 않는다")
            h.trains(1700, LINE_2, Triple("SDR", "신도림", ARRIVED), terminal = "신도림")
            if (dest == "신도림") assertIs<RidePhase.Arrived>(h.session.phase)
        }
    }
}
