CREATE TABLE IF NOT EXISTS product (
  id VARCHAR(40) PRIMARY KEY, name VARCHAR(64) NOT NULL, kind VARCHAR(24) NOT NULL,
  underwriting_pack VARCHAR(64) NOT NULL, enabled BOOLEAN NOT NULL, sort_order INT NOT NULL
);
CREATE TABLE IF NOT EXISTS product_plan (
  id VARCHAR(64) PRIMARY KEY, product_id VARCHAR(40) NOT NULL, name VARCHAR(64) NOT NULL,
  enabled BOOLEAN NOT NULL, rate DECIMAL(10,6) NOT NULL, wait_days INT NOT NULL,
  deductible DECIMAL(12,2) NOT NULL, amount_min INT NOT NULL, amount_max INT NOT NULL,
  amount_step INT NOT NULL, age_min INT NOT NULL, age_max INT NOT NULL,
  occupation_max INT NOT NULL, high_risk_occupation INT, high_risk_amount_cap INT,
  sort_order INT NOT NULL
);
CREATE TABLE IF NOT EXISTS coverage (
  id VARCHAR(64) PRIMARY KEY, plan_id VARCHAR(64) NOT NULL, name VARCHAR(64) NOT NULL,
  description VARCHAR(255) NOT NULL, benefit_ratio DECIMAL(8,4) NOT NULL, sort_order INT NOT NULL
);
CREATE TABLE IF NOT EXISTS plan_period (
  plan_id VARCHAR(64) NOT NULL, coverage_period INT NOT NULL, payment_period INT NOT NULL,
  sort_order INT NOT NULL, PRIMARY KEY (plan_id, coverage_period, payment_period)
);
CREATE TABLE IF NOT EXISTS plan_factor (
  plan_id VARCHAR(64) NOT NULL, dimension VARCHAR(32) NOT NULL, factor_value VARCHAR(32) NOT NULL,
  multiplier DECIMAL(10,6) NOT NULL, PRIMARY KEY (plan_id, dimension, factor_value)
);
CREATE TABLE IF NOT EXISTS application_order (
  id VARCHAR(36) PRIMARY KEY, visitor VARCHAR(36) NOT NULL, request_id VARCHAR(36) NOT NULL,
  product_id VARCHAR(40) NOT NULL, title VARCHAR(64) NOT NULL, age INT NOT NULL,
  amount INT NOT NULL, premium DECIMAL(14,2) NOT NULL, state VARCHAR(24) NOT NULL,
  created BIGINT NOT NULL, expires BIGINT NOT NULL, policy VARCHAR(40) UNIQUE,
  snapshot_json TEXT,
  UNIQUE(visitor,request_id)
);
CREATE TABLE IF NOT EXISTS visit (
  event_id VARCHAR(36) PRIMARY KEY, visitor VARCHAR(36) NOT NULL,
  member_id VARCHAR(36), day_key VARCHAR(10) NOT NULL, page VARCHAR(24) NOT NULL
);
CREATE TABLE IF NOT EXISTS daily (
  day_key VARCHAR(10) PRIMARY KEY, pv BIGINT NOT NULL, uv BIGINT NOT NULL, dau BIGINT NOT NULL
);
