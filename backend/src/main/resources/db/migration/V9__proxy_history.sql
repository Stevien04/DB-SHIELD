CREATE TABLE proxy_history_events (
 id VARCHAR(36) PRIMARY KEY, timestamp TIMESTAMP WITH TIME ZONE NOT NULL,
 connection_id BIGINT, database_name VARCHAR(255) NOT NULL,
 database_user VARCHAR(255) NOT NULL, origin VARCHAR(255),
 decision VARCHAR(255) NOT NULL, rule VARCHAR(255)
);
CREATE INDEX idx_proxy_history_time ON proxy_history_events(timestamp);
CREATE INDEX idx_proxy_history_connection ON proxy_history_events(connection_id,timestamp);
