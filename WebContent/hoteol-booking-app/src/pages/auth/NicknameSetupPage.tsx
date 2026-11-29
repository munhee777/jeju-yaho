import React, { useState } from 'react';
import { Navigate, useNavigate } from 'react-router-dom';
import axios from 'axios';
import { Footer } from '../../components/common/Footer.tsx';
import { decodeJwtPayload } from '../../api/jwt.ts';
import { getAccessToken, setAccessToken } from '../../api/session.ts';

const DEFAULT_NICKNAME = '카카오 사용자';
const MAX_BYTES = 50; // 서버 이름 컬럼 크기

// 카카오에서 받은 닉네임이 있으면 입력칸에 미리 채운다 (JWT의 name 클레임)
function nameFromToken(token: string): string {
    try {
        const name = decodeJwtPayload(token).name ?? '';
        return name === DEFAULT_NICKNAME ? '' : name;
    } catch {
        return '';
    }
}

export function NicknameSetupPage() {
    const navigate = useNavigate();
    const token = getAccessToken();
    const [nickname, setNickname] = useState(() => (token ? nameFromToken(token) : ''));
    const [saving, setSaving] = useState(false);
    const [errorMessage, setErrorMessage] = useState('');

    if (!token) return <Navigate to="/login" replace />;

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        const name = nickname.trim();

        if (name.length < 2 || name === DEFAULT_NICKNAME) {
            setErrorMessage('2자 이상의 닉네임을 입력해 주세요.');
            return;
        }
        if (new TextEncoder().encode(name).length > MAX_BYTES) {
            setErrorMessage('닉네임이 너무 깁니다. 한글은 16자까지 가능합니다.');
            return;
        }

        setSaving(true);
        setErrorMessage('');
        try {
            const { data } = await axios.put<{ token: string }>(
                '/api/v1/members/me',
                { name },
                { headers: { Authorization: `Bearer ${token}` } }
            );
            setAccessToken(data.token); // 바뀐 이름이 담긴 새 토큰
            navigate('/', { replace: true });
        } catch {
            setErrorMessage('닉네임 저장 중 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.');
        } finally {
            setSaving(false);
        }
    };

    return (
        <div style={{ backgroundColor: '#f8fafc', minHeight: '100vh', display: 'flex', flexDirection: 'column', justifyContent: 'space-between' }}>
            <main style={{ flex: 1, display: 'flex', alignItems: 'center', justifyContent: 'center', padding: '20px' }}>
                <form onSubmit={handleSubmit} style={{ background: '#fff', padding: '36px', borderRadius: '16px', boxShadow: '0 4px 20px rgba(0,0,0,0.05)', width: '100%', maxWidth: '400px' }}>
                    <h1 style={{ fontSize: '22px', color: '#0f172a', margin: '0 0 8px' }}>닉네임을 설정해 주세요</h1>
                    <p style={{ fontSize: '13px', color: '#64748b', margin: '0 0 20px' }}>
                        예약 내역과 리뷰에 표시되는 이름입니다. 나중에 프로필에서 바꿀 수 있습니다.
                    </p>
                    <label htmlFor="nickname" style={{ display: 'block', fontSize: '13px', fontWeight: 600, marginBottom: '6px' }}>닉네임</label>
                    <input
                        id="nickname"
                        value={nickname}
                        onChange={(e) => setNickname(e.target.value)}
                        maxLength={16}
                        autoFocus
                        placeholder="2~16자"
                        style={{ width: '100%', boxSizing: 'border-box', padding: '12px', border: '1px solid #cbd5e1', borderRadius: '8px', fontSize: '15px' }}
                    />
                    {errorMessage && <p role="alert" style={{ color: '#dc2626', fontSize: '13px', margin: '8px 0 0' }}>{errorMessage}</p>}
                    <button type="submit" disabled={saving} style={{ width: '100%', marginTop: '18px', padding: '13px 0', background: '#123f4d', color: '#fff', border: 'none', borderRadius: '8px', fontWeight: 700, cursor: 'pointer' }}>
                        {saving ? '저장 중...' : '저장하고 시작하기'}
                    </button>
                    <button type="button" onClick={() => navigate('/', { replace: true })} style={{ width: '100%', marginTop: '8px', padding: '10px 0', background: 'transparent', color: '#64748b', border: 'none', cursor: 'pointer', fontSize: '13px' }}>
                        나중에 할게요
                    </button>
                </form>
            </main>
            <Footer />
        </div>
    );
}
