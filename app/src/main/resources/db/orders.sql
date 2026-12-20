CREATE TABLE customers (
    id     NUMBER(19)         PRIMARY KEY,
    name   VARCHAR2(200 CHAR) NOT NULL,
    region VARCHAR2(20 CHAR)  NOT NULL
);

CREATE TABLE orders (
    id          NUMBER(19)        PRIMARY KEY,
    customer_id NUMBER(19)        NOT NULL REFERENCES customers (id),
    status      VARCHAR2(20 CHAR) NOT NULL,
    reference   VARCHAR2(50 CHAR),
    total       NUMBER(12, 2)     NOT NULL,
    created_at  TIMESTAMP(6)      NOT NULL
);

CREATE INDEX orders_created_ix ON orders (created_at, id);
CREATE INDEX orders_customer_ix ON orders (customer_id);

CREATE TABLE order_items (
    order_id NUMBER(19)        NOT NULL REFERENCES orders (id),
    line_no  NUMBER(5)         NOT NULL,
    sku      VARCHAR2(50 CHAR) NOT NULL,
    quantity NUMBER(9)         NOT NULL,
    PRIMARY KEY (order_id, line_no)
);
