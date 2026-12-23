/** 한국 날짜(YYYY-MM-DD). toISOString()은 UTC라 한국 시간 0~9시에 어제 날짜가 나온다. */
export function koreaDate(daysFromToday = 0): string {
    const date = new Date(Date.now() + daysFromToday * 24 * 60 * 60 * 1000);
    return date.toLocaleDateString('sv-SE', { timeZone: 'Asia/Seoul' }); // sv-SE 표기가 YYYY-MM-DD
}
