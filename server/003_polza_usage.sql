CREATE TABLE IF NOT EXISTS polza_usage (
    utc_day date NOT NULL,
    subject text NOT NULL,
    request_count integer NOT NULL CHECK (request_count > 0),
    PRIMARY KEY (utc_day, subject)
);
