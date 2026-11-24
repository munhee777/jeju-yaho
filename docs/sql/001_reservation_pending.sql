-- 결제 흐름 재설계(PENDING 선점) 용 스키마 변경.
-- spring.jpa.hibernate.ddl-auto=validate 이므로 앱 배포 전에 먼저 실행해야 합니다.

ALTER TABLE RESERVATION ADD (
    ORDER_ID   VARCHAR2(64),
    EXPIRES_AT TIMESTAMP
);

-- 기존 예약은 ORDER_ID가 NULL (Oracle 단일 컬럼 유니크 인덱스는 NULL 중복 허용)
CREATE UNIQUE INDEX UX_RESERVATION_ORDER_ID ON RESERVATION (ORDER_ID);

-- 만료 스케줄러의 조회(STATUS = 'PENDING' AND EXPIRES_AT < now) 용
CREATE INDEX IX_RESERVATION_STATUS_EXPIRES ON RESERVATION (STATUS, EXPIRES_AT);
