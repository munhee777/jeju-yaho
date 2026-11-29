import axios from 'axios';

// 액세스 토큰은 메모리에만 둔다. localStorage에 두면 XSS 스크립트가 그대로 읽어 갈 수 있다.
// 새로고침하면 사라지므로 HttpOnly 쿠키의 리프레시 토큰으로 다시 발급받는다.
let accessToken: string | null = null;
let pendingRefresh: Promise<string | null> | null = null;

export const getAccessToken = () => accessToken;

export const setAccessToken = (token: string | null) => {
    accessToken = token;
};

/** 새 액세스 토큰을 발급받는다. 실패하면 null. 동시에 여러 번 불러도 요청은 한 번만 보낸다. */
export function refreshAccessToken(): Promise<string | null> {
    pendingRefresh ??= axios
        .post<{ token: string }>('/api/v1/auth/refresh', {}, { withCredentials: true, timeout: 5000 })
        .then((res) => {
            accessToken = res.data.token;
            return accessToken;
        })
        .catch(() => null)
        .finally(() => {
            pendingRefresh = null;
        });
    return pendingRefresh;
}

/** 서버의 리프레시 토큰을 폐기한다. 실패하면 쿠키가 남아 새로고침 때 다시 로그인되므로 예외를 그대로 던진다. */
export async function logout(): Promise<void> {
    await axios.post('/api/v1/auth/logout', {}, { withCredentials: true });
    accessToken = null;
}

/** axios 인터셉터를 거치지 않는 fetch용: 토큰을 붙이고, 만료(401)면 재발급 후 한 번 더 보낸다. */
export async function authFetch(url: string, init: RequestInit = {}): Promise<Response> {
    const send = () => {
        const headers = new Headers(init.headers);
        if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`);
        return fetch(url, { ...init, headers });
    };
    const response = await send();
    if (response.status !== 401 || !accessToken) return response;
    return (await refreshAccessToken()) ? send() : response;
}
