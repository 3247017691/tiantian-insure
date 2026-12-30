CREATE TABLE IF NOT EXISTS underwriting_record (
  underwriting_id VARCHAR(36) PRIMARY KEY,
  visitor_id VARCHAR(36) NOT NULL,
  product_id VARCHAR(40) NOT NULL,
  age INT NOT NULL,
  occupation_class INT NOT NULL,
  admitted BOOLEAN NOT NULL,
  diseases_json VARCHAR(2000) NOT NULL,
  decision VARCHAR(16) NOT NULL,
  matched_rules_json VARCHAR(1000) NOT NULL,
  summary VARCHAR(500) NOT NULL,
  created_at BIGINT NOT NULL,
  expires_at BIGINT NOT NULL
);
