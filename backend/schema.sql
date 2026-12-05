-- =========================================================
-- ARUNACHALAM J PORTFOLIO — MYSQL 8.0 SCHEMA
-- =========================================================

CREATE DATABASE IF NOT EXISTS portfolio_db
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE portfolio_db;

CREATE TABLE IF NOT EXISTS portfolio_state (
  id INT PRIMARY KEY,
  data_json LONGTEXT NOT NULL,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS admin_users (
  id INT PRIMARY KEY,
  username VARCHAR(100) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  google_email VARCHAR(255) NOT NULL DEFAULT 'arunachalam.j.2025.csecs@rajalakshmi.edu.in',
  google_client_id VARCHAR(255) NOT NULL DEFAULT '',
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS contact_messages (
  id VARCHAR(64) PRIMARY KEY,
  sender_name VARCHAR(150) NOT NULL,
  sender_email VARCHAR(255) NOT NULL,
  subject VARCHAR(255) NOT NULL,
  message TEXT NOT NULL,
  is_read BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Seed default admin credentials
INSERT IGNORE INTO admin_users (id, username, password_hash, google_email, google_client_id)
VALUES (1, 'admin', 'password123', 'arunachalam.j.2025.csecs@rajalakshmi.edu.in', '682256783245-329sju1uoqes62looa5j525gbt3j4b71.apps.googleusercontent.com');
