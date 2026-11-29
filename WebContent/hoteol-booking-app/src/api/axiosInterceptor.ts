import axios from 'axios';
import { getAccessToken, refreshAccessToken, setAccessToken } from './session';

export function setupAxiosInterceptors() {
    axios.interceptors.request.use(
        (config) => {
            const token = getAccessToken();
            if (token && !config.url?.includes('/auth/refresh')) {
                config.headers.Authorization = `Bearer ${token}`;
            }
            return config;
        },
        (error) => Promise.reject(error)
    );

    axios.interceptors.response.use(
        (response) => response,
        async (error) => {
            const originalRequest = error.config;

            if (
                error.response?.status === 401 &&
                getAccessToken() && // 비로그인 방문자는 재발급/로그인 화면 이동 없음
                !originalRequest.url?.includes('/auth/refresh') &&
                !originalRequest._retry
            ) {
                originalRequest._retry = true;

                const newAccessToken = await refreshAccessToken();
                if (newAccessToken) {
                    originalRequest.headers.Authorization = `Bearer ${newAccessToken}`;
                    return axios(originalRequest);
                }
                setAccessToken(null);
                alert('안전한 이용을 위해 다시 로그인해 주세요.');
                window.location.href = '/login';
            }
            return Promise.reject(error);
        }
    );
}