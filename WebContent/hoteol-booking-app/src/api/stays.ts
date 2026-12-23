import type { Stay } from '../types/stay';
import { authFetch, getAccessToken } from './session';

const apiBase = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '');

export async function toggleAccommodationLike(contentId: string): Promise<{ liked: boolean; message: string }> {
  const token = getAccessToken();
  const response = await authFetch(`${apiBase}/api/v1/likes/accommodations/${contentId}`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });
  if (!response.ok) throw new Error('위시리스트 처리 중 오류가 발생했습니다.');
  return response.json();
}

// 💡 내 위시리스트 숙소 목록 조회
export async function fetchMyWishlist(checkIn?: string, checkOut?: string, guests?: number): Promise<Stay[]> {
  const token = getAccessToken();
  const params = new URLSearchParams();
  if (checkIn && checkIn.trim()) params.append('checkIn', checkIn.trim());
  if (checkOut && checkOut.trim()) params.append('checkOut', checkOut.trim());
  if (guests && guests > 0) params.append('guests', String(guests));

  const queryString = params.toString() ? `?${params.toString()}` : '';
  const response = await authFetch(`${apiBase}/api/v1/likes/accommodations/my${queryString}`, {
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });
  if (!response.ok) throw new Error('위시리스트를 불러오지 못했습니다.');
  return response.json();
}
