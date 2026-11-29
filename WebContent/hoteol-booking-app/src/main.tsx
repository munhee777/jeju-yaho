import {createRoot} from "react-dom/client";
import App from "./App";
import { refreshAccessToken } from "./api/session";
import "./style.css";

// 예전 버전이 localStorage에 저장해 둔 토큰 제거
localStorage.removeItem('accessToken');
localStorage.removeItem('refreshToken');

// 화면이 로그인 여부를 바로 판단할 수 있도록, 리프레시 쿠키로 액세스 토큰을 받은 뒤 그린다 (비로그인은 401 → 그대로 진행)
refreshAccessToken().finally(() => createRoot(document.getElementById("root")!).render(<App/>));
