CREATE TABLE IF NOT EXISTS missing_item_ticket (
    id BIGINT NOT NULL AUTO_INCREMENT,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_line_id BIGINT NOT NULL,
    missing_quantity INT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uq_missing_item_application UNIQUE (application_id)
) ENGINE=InnoDB;
