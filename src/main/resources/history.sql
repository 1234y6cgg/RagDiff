CREATE TABLE IF NOT EXISTS rd_dataset (
    id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    revision BIGINT NOT NULL,
    updated_ms BIGINT NOT NULL,
    summary_json JSON NOT NULL,
    payload MEDIUMBLOB NOT NULL,
    INDEX rd_dataset_time(updated_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_dataset_version (
    dataset_id CHAR(36) CHARACTER SET ascii NOT NULL,
    version_no INT NOT NULL,
    published_ms BIGINT NOT NULL,
    item_count INT NOT NULL,
    note VARCHAR(300) NOT NULL,
    payload MEDIUMBLOB NOT NULL,
    PRIMARY KEY(dataset_id,version_no),
    FOREIGN KEY(dataset_id) REFERENCES rd_dataset(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_experiment (
    seq BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
    saved_ms BIGINT NOT NULL,
    title VARCHAR(180) NOT NULL,
    note VARCHAR(1000) NOT NULL DEFAULT '',
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    mode VARCHAR(20) NOT NULL,
    baseline VARCHAR(80) NOT NULL,
    candidate VARCHAR(80) NOT NULL,
    top_k INT NOT NULL,
    total INT NOT NULL,
    paired INT NOT NULL,
    code INT NOT NULL,
    elapsed_ms BIGINT NOT NULL,
    suite CHAR(64) CHARACTER SET ascii NOT NULL,
    score_json JSON NOT NULL,
    INDEX rd_history(archived, seq),
    INDEX rd_group(suite, top_k, archived, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_judge_usage (
    experiment_id CHAR(36) CHARACTER SET ascii NOT NULL,
    model VARCHAR(150) COLLATE utf8mb4_bin NOT NULL,
    saved_ms BIGINT NOT NULL,
    requests INT NOT NULL,
    measured INT NOT NULL,
    priced INT NOT NULL,
    reused INT NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    cost_usd DECIMAL(28,12),
    PRIMARY KEY(experiment_id,model),
    INDEX rd_usage_time(saved_ms,experiment_id),
    FOREIGN KEY(experiment_id) REFERENCES rd_experiment(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_metric (
    experiment_id CHAR(36) CHARACTER SET ascii NOT NULL,
    metric VARCHAR(40) CHARACTER SET ascii NOT NULL,
    cohort CHAR(64) CHARACTER SET ascii NOT NULL,
    baseline DOUBLE NOT NULL,
    candidate DOUBLE NOT NULL,
    n INT NOT NULL,
    PRIMARY KEY(experiment_id, metric),
    INDEX rd_trend(metric, cohort),
    FOREIGN KEY(experiment_id) REFERENCES rd_experiment(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_job (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
    parent_id CHAR(36) CHARACTER SET ascii UNIQUE,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin UNIQUE,
    config_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    mode VARCHAR(12) NOT NULL,
    title VARCHAR(180) NOT NULL,
    total INT NOT NULL,
    plan_data MEDIUMBLOB NOT NULL,
    phase VARCHAR(12) NOT NULL DEFAULT 'QUEUED',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at DATETIME(3),
    finished_at DATETIME(3),
    owner CHAR(36) CHARACTER SET ascii,
    lease_until DATETIME(3),
    judge_total INT NOT NULL DEFAULT 0,
    code INT,
    INDEX rd_ready(phase,lease_until,seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_judge_checkpoint (
    job_id CHAR(36) CHARACTER SET ascii NOT NULL,
    slot INT NOT NULL,
    model VARCHAR(150) COLLATE utf8mb4_bin NOT NULL,
    saved_ms BIGINT NOT NULL,
    input_tokens BIGINT,
    output_tokens BIGINT,
    cost_usd DECIMAL(28,12),
    PRIMARY KEY(job_id,slot),
    INDEX rd_charge_time(saved_ms),
    FOREIGN KEY(job_id) REFERENCES rd_job(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_step (
    job_id CHAR(36) CHARACTER SET ascii NOT NULL,
    slot INT NOT NULL,
    is_judge BOOLEAN NOT NULL,
    failed BOOLEAN NOT NULL,
    reused BOOLEAN NOT NULL DEFAULT FALSE,
    attempts INT NOT NULL,
    payload MEDIUMBLOB NOT NULL,
    PRIMARY KEY(job_id,is_judge,slot),
    FOREIGN KEY(job_id) REFERENCES rd_job(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_snapshot (
    experiment_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    payload LONGBLOB NOT NULL,
    FOREIGN KEY(experiment_id) REFERENCES rd_experiment(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_monitor (
    id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    created_ms BIGINT NOT NULL,
    settings JSON NOT NULL,
    title VARCHAR(180) NOT NULL,
    mode VARCHAR(12) NOT NULL,
    config_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    total INT NOT NULL,
    plan_data MEDIUMBLOB NOT NULL,
    enabled BOOLEAN NOT NULL,
    next_ms BIGINT NOT NULL,
    active_id CHAR(36) CHARACTER SET ascii,
    good_id CHAR(36) CHARACTER SET ascii,
    last_status VARCHAR(12),
    INDEX rd_due(enabled, active_id, next_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_monitor_run (
    job_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    monitor_id CHAR(36) CHARACTER SET ascii NOT NULL,
    previous_id CHAR(36) CHARACTER SET ascii,
    started_ms BIGINT NOT NULL,
    automatic BOOLEAN NOT NULL,
    finished_ms BIGINT,
    decision JSON,
    event_type VARCHAR(12),
    delivery VARCHAR(12) NOT NULL DEFAULT 'NONE',
    attempts INT NOT NULL DEFAULT 0,
    retry_ms BIGINT,
    INDEX rd_recent(started_ms),
    INDEX rd_delivery(delivery, retry_ms),
    FOREIGN KEY(monitor_id) REFERENCES rd_monitor(id),
    FOREIGN KEY(job_id) REFERENCES rd_job(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_quality_report (
    experiment_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    payload JSON NOT NULL,
    FOREIGN KEY(experiment_id) REFERENCES rd_experiment(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(48) CHARACTER SET ascii NOT NULL UNIQUE,
    password_hash VARCHAR(200) CHARACTER SET ascii NOT NULL,
    site_admin BOOLEAN NOT NULL DEFAULT false,
    token_version BIGINT NOT NULL DEFAULT 1
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS rd_workspace (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(80) NOT NULL UNIQUE,
    owner_id BIGINT NOT NULL,
    FOREIGN KEY(owner_id) REFERENCES rd_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_project (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    name VARCHAR(80) NOT NULL,
    UNIQUE KEY rd_project_name(workspace_id,name),
    FOREIGN KEY(workspace_id) REFERENCES rd_workspace(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rd_member (
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    role_name VARCHAR(20) NOT NULL,
    PRIMARY KEY(project_id,user_id),
    FOREIGN KEY(user_id) REFERENCES rd_user(id),
    FOREIGN KEY(project_id) REFERENCES rd_project(id)
) ENGINE=InnoDB;
