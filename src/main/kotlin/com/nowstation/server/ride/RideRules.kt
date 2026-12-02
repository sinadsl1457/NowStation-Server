package com.nowstation.server.ride

import java.time.Duration

/**
 * 탑승 판단 기준값. 실기기 없이(에뮬레이터·녹화 데이터) 정한 값이라 실제 지하철에서 다시 맞춰야 한다.
 *
 * 폰은 출발을 바로 느끼지만, 서버가 열차 출발을 관측하는 건 API 지연(보통 30~50초, 최대 1~2분)과
 * 받아 오는 간격(15~20초)만큼 늦다. 그래서 "출발 관측 [departureLookBack] 전 ~ [departureLookAhead] 후"에
 * 폰이 움직이기 시작했으면 같은 출발로 본다.
 */
data class RideRules(
    /**
     * 폰 움직임(가속도)을 판단(탈 열차, 역을 떠남, 역 사이 정차)에 쓸지. 꺼 둔다(개발자 결정, 2026-12-02): 붐비는 열차에서 앉아 영상을 보니
     * 출발 16번 중 맞게 잡은 게 없고, 틀린 출발 2번이 "이매에 서 있는데 이번 역 서현"을 냈다. 판단 코드와 테스트는 다시 시도할 때를 위해 남긴다.
     */
    val useMotion: Boolean = false,
    val departureLookBack: Duration = Duration.ofSeconds(120),
    val departureLookAhead: Duration = Duration.ofSeconds(15),
    /** 폰 움직임이 서버에 늦게 도착할 수 있어, 판단을 이만큼 미룬다. */
    val motionUploadGrace: Duration = Duration.ofSeconds(30),
    /**
     * 폰이 이 역에서 멈춘 시각이 공공 데이터가 열차를 이 역에서 처음 본 시각보다 이만큼 앞서도 이 역 정차로 본다
     * (2026-11-16 녹화: 6073 모란 — 폰 정차 09:47:45, 데이터 진입 09:47:55·도착 09:48:36, 폰 출발 09:48:20).
     */
    val stopBeforeSeen: Duration = Duration.ofSeconds(90),
    /** 탄 열차 정보가 이보다 오래 갱신되지 않으면 "위치 확인 중". */
    val staleAfter: Duration = Duration.ofSeconds(120),
)
