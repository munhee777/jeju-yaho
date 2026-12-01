// StayListLoadTest가 실행한다. 기본은 20가지 검색(지역 5 × 날짜 4)을 무작위로, MAIN_ONLY면 조건 없는 메인 목록만 반복한다.
import http from 'k6/http';
import { check } from 'k6';

export const options = {
    vus: Number(__ENV.VUS),
    discardResponseBodies: true, // 본문은 쓰지 않는다. 부하 도구의 메모리 사용을 줄인다
    duration: __ENV.DURATION,
    summaryTrendStats: ['avg', 'med', 'p(95)'],
};

function day(offset) {
    const d = new Date(Date.parse(__ENV.TODAY) + offset * 86400000);
    return d.toISOString().slice(0, 10);
}

const queries = [];
for (const region of ['', '애월', '서귀포', '성산', '조천']) {
    for (const dates of [null, [1, 2], [7, 9], [14, 15]]) {
        const params = [];
        if (region) params.push(`region=${encodeURIComponent(region)}`);
        if (dates) params.push(`checkIn=${day(dates[0])}`, `checkOut=${day(dates[1])}`);
        queries.push(params.join('&'));
    }
}

export default function () {
    const query = __ENV.MAIN_ONLY ? '' : queries[Math.floor(Math.random() * queries.length)];
    const res = http.get(`${__ENV.BASE_URL}/api/v1/stays?${query}`, { tags: { name: 'stays' } });
    check(res, { 'status 200': (r) => r.status === 200 });
}

export function handleSummary(data) {
    const m = data.metrics;
    const row = [
        m.http_reqs.values.count,
        m.http_reqs.values.rate.toFixed(1),
        m.http_req_duration.values.avg.toFixed(1),
        m.http_req_duration.values['p(95)'].toFixed(1),
        m.http_req_failed.values.passes, // 실패한 요청 수
        Math.round(m.data_received.values.count / m.http_reqs.values.count),
    ];
    return { [__ENV.OUT]: row.join('\t') };
}
