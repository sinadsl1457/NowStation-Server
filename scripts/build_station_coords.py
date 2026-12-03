"""서울시 역사 정보(subwayStationMaster)로 src/main/resources/stations/coords.json을 만든다: 역 이름 → [위도, 경도].
앱이 내 위치에서 가장 가까운 타는 역을 폰 안에서 고를 때 쓴다(위치는 서버로 보내지 않음).
- 이름은 괄호를 떼고 맞춘다(잠실(송파구청) → 잠실).
- 한 역이 여러 노선에 있으면(왕십리: 2호선·5호선·경원선·분당선) 우리 노선 순서대로 첫 노선 좌표를 쓴다.
- 우리 역 중 하나라도 좌표가 없으면 멈춘다.
사용: curl -s "http://openapi.seoul.go.kr:8088/$SEOUL_SUBWAY_KEY/json/subwayStationMaster/1/1000/" > master.json
      python3 scripts/build_station_coords.py master.json"""
import json, re, sys, os, glob

# 우리 노선 → 역사 정보의 노선 이름(수인분당선은 분당선·수인선으로, 신분당선 연장 구간은 따로 나온다)
ROUTES = {
    'LINE_2': ['2호선'],
    'LINE_3': ['3호선'],
    'SUIN_BUNDANG': ['분당선', '수인선'],
    'SINBUNDANG': ['신분당선', '신분당선(연장)', '신분당선(연장2)'],
}

rows = json.load(open(sys.argv[1], encoding='utf-8'))['subwayStationMaster']['row']
by_name = {}
for r in rows:
    by_name.setdefault(re.sub(r'\(.*\)', '', r['BLDN_NM']).strip(), []).append(r)

base = os.path.join(os.path.dirname(__file__), '..', 'src', 'main', 'resources', 'stations')
coords, missing = {}, []
for line, routes in ROUTES.items():
    data = json.load(open(os.path.join(base, f'{line}.json'), encoding='utf-8'))
    for name in [s['name'] for p in data['paths'] for s in p['stations']]:
        if name in coords:
            continue
        cands = by_name.get(name, [])
        pick = next((r for route in routes for r in cands if r['ROUTE'] == route), cands[0] if cands else None)
        if pick is None:
            missing.append(f'{line} {name}')
            continue
        coords[name] = [round(float(pick['LAT']), 6), round(float(pick['LOT']), 6)]
if missing:
    print('좌표 없음:', missing); sys.exit(1)
with open(os.path.join(base, 'coords.json'), 'w', encoding='utf-8') as f:
    json.dump(dict(sorted(coords.items())), f, ensure_ascii=False, indent=1)
print(f'역 {len(coords)}개 좌표')
