CREATE TABLE orders (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    client_order_id VARCHAR(64) NOT NULL UNIQUE,
    symbol          VARCHAR(16) NOT NULL,
    side            VARCHAR(4)  NOT NULL,
    price           BIGINT      NOT NULL,
    qty             BIGINT      NOT NULL,
    remaining       BIGINT      NOT NULL,
    status          VARCHAR(16) NOT NULL,
    created_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE trades (
    id             BIGINT PRIMARY KEY,
    symbol         VARCHAR(16) NOT NULL,
    taker_order_id BIGINT      NOT NULL,
    maker_order_id BIGINT      NOT NULL,
    price          BIGINT      NOT NULL,
    qty            BIGINT      NOT NULL,
    created_at     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
