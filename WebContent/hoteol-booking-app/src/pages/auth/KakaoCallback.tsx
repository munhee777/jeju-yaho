import { useEffect } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';

export function KakaoCallback() {
    const [searchParams] = useSearchParams();
    const navigate = useNavigate();

    useEffect(() => {
        const token = searchParams.get('token');
        if (token) {
            // 발급된 JWT 토큰을 로컬스토리지에 저장
            localStorage.setItem('accessToken', token);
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