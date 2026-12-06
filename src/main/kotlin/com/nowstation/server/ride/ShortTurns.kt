package com.nowstation.server.ride

import com.nowstation.server.subway.StationMaps
import com.nowstation.server.subway.SubwayLine

/**
 * 구간 끝까지 안 가는 열차를 어디서 내려 다음 열차로 갈아타나(개발자 결정 2026-12-06, 손으로 넣은 목록).
 * 2호선 신도림행은 기사가 "신도림은 갈아타기 복잡하니 대림에서 내려 다음 열차"라고 안내한다.
 * 토요일 자정 선릉 → 합정에서 신도림행만 들어와 노선도가 텅 비었다(합정까지 못 가는 열차는 뺐기 때문).
 */
object ShortTurns {
    private val alightAt = mapOf(SubwayLine.LINE_2 to mapOf("신도림" to "대림"))

    /** [hereId]에 있는 이 열차로 [leg]를 가다 내려 갈아탈 역. 구간 끝까지 가거나 목록에 없는 열차면 null. */
    fun alightStation(maps: StationMaps, leg: Leg, hereId: String, terminalId: String): String? {
        val map = maps[leg.line]
        val terminal = map.station(terminalId)?.name ?: return null
        val at = alightAt[leg.line]?.get(terminal) ?: return null
        if (at !in leg.stations || at == leg.from) return null
        val toAt = map.stopsTo(hereId, leg.heading, at, terminalId) ?: return null
        val toTerminal = map.stopsTo(hereId, leg.heading, terminal, terminalId) ?: return null
        val toEnd = map.stopsTo(hereId, leg.heading, leg.to, terminalId) ?: return null
        return at.takeIf { toAt < toTerminal && toTerminal < toEnd }
    }
}
