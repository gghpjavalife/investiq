CREATE TABLE poc_record (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name VARCHAR(100) NOT NULL,
    category VARCHAR(100) NOT NULL,
    CONSTRAINT uk_poc_record_name UNIQUE (name)
);
