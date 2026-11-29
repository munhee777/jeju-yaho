import { useEffect } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { getAccessToken } from '../../api/session.ts';

export function KakaoCallback() {
    const [searchParams] = useSearchParams();
    const navigate = useNavigate();

    useEffect(() => {
        // 서버는 리프레시 쿠키만 내려주고, 액세스 토큰은 앱이 시작할 때(main.tsx) 그 쿠키로 발급받는다
        if (searchParams.get('login') === 'success' && getAccessToken()) {
            // 처음 가입했거나 아직 닉네임이 없는 카카오 회원은 닉네임 설정 화면으로
            if (searchParams.get('setNickname') === 'true') {
                navigate('/nickname', { replace: true });
                return;
            }
            alert('카카오 로그인에 성공했습니다!');
            navigate('/'); // 메인 화면으로 이동
        } else {
            alert('로그인에 실패했습니다.');
            navigate('/login');
        }
    }, [searchParams, navigate]);

    return (
        <div style={{ textAlign: 'center', marginTop: '100px', fontSize: '18px' }}>
            로그인 처리 중입니다. 잠시만 기다려주세요...
        </div>
    );
}