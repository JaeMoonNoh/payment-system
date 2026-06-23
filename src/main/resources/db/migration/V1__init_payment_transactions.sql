-- 1. 결제 트랜잭션 테이블 생성
CREATE TABLE payment_transactions (
    order_id VARCHAR(255) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    cart_id BIGINT NOT NULL,
    status VARCHAR(50) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    pg_query_count INT NOT NULL DEFAULT 0,
    cancel_retry_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 2. 단일 유저 결제 조회 성능 최적화를 위한 인덱스
CREATE INDEX idx_payment_transactions_user_id ON payment_transactions(user_id);

-- 💡 3. [Hole 1 방어] 이중 결제 원천 차단을 위한 부분 유니크 인덱스 (TOCTOU 방어)
-- 아직 결제 정합성이 확정되지 않은 상태는 유저+장바구니 조합당 단 1건만 존재할 수 있습니다.
CREATE UNIQUE INDEX uix_active_order 
ON payment_transactions(user_id, cart_id) 
WHERE status IN (
    'PENDING',
    'PROCESSING',
    'CANCEL_PENDING',
    'MANUAL_INTERVENTION',
    'MANUAL_REFUND_REQUIRED'
);
