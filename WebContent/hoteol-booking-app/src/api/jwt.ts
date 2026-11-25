export interface JwtPayload {
    sub?: string;
    name?: string;
    role?: string;
    exp?: number;
}

// JWT는 base64url(-, _)을 쓰므로 atob에 넣기 전에 일반 base64로 바꿔야 하고, 한글은 UTF-8로 디코딩해야 한다.
export function decodeJwtPayload(token: string): JwtPayload {
    const base64 = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    return JSON.parse(new TextDecoder().decode(bytes));
}
