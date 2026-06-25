-- ------------------------------------------------------------
--  SecureVote Database Schema
--  PostgreSQL 18  |  Database: securevote
-- ------------------------------------------------------------

-- Drop tables if re-running
DROP TABLE IF EXISTS votes CASCADE;
DROP TABLE IF EXISTS voters CASCADE;
DROP TABLE IF EXISTS candidates CASCADE;

-- ── Candidates ──────────────────────────────────────────────
CREATE TABLE candidates (
    id         SERIAL PRIMARY KEY,
    name       VARCHAR(100) NOT NULL UNIQUE,
    symbol     VARCHAR(10)  NOT NULL DEFAULT '🏛️',
    party_color VARCHAR(10) NOT NULL DEFAULT '#38bdf8',
    votes      INT          NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- ── Voters ──────────────────────────────────────────────────
CREATE TABLE voters (
    id             INT          PRIMARY KEY,
    name           VARCHAR(200) NOT NULL,
    region         VARCHAR(100) NOT NULL DEFAULT '',
    aadhaar        VARCHAR(12)  NOT NULL DEFAULT '',
    has_voted      BOOLEAN      NOT NULL DEFAULT FALSE,
    voted_candidate VARCHAR(100) REFERENCES candidates(name) ON UPDATE CASCADE,
    registered_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- ── Vote Audit Log ───────────────────────────────────────────
CREATE TABLE votes (
    id             SERIAL       PRIMARY KEY,
    voter_id       INT          NOT NULL REFERENCES voters(id),
    candidate_name VARCHAR(100) NOT NULL REFERENCES candidates(name),
    voted_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- ── Seed Data ───────────────────────────────────────────────
INSERT INTO candidates (name, symbol, party_color, votes) VALUES
    ('Party A', '🌹', '#e63946', 1500),
    ('Party B', '⚡', '#3a86ff', 1800);

INSERT INTO voters (id, name, region, has_voted, voted_candidate) VALUES
    (10015, 'Alice Cooper',  'North', FALSE, NULL),
    (10002, 'Bob Miller',    'East',  FALSE, NULL),
    (10034, 'Charlie Sheen', 'West',  FALSE, NULL),
    (10009, 'Diana Prince',  'South', FALSE, NULL);

-- ── Useful Views ─────────────────────────────────────────────
CREATE OR REPLACE VIEW election_summary AS
SELECT
    c.name,
    c.symbol,
    c.party_color,
    c.votes,
    ROUND(c.votes::NUMERIC / NULLIF(SUM(c.votes) OVER (), 0) * 100, 2) AS vote_share_pct,
    RANK() OVER (ORDER BY c.votes DESC) AS standing,
    c.created_at
FROM candidates c;

CREATE OR REPLACE VIEW voter_turnout AS
SELECT
    COUNT(*)                                          AS total_registered,
    COUNT(*) FILTER (WHERE has_voted)                 AS total_voted,
    ROUND(COUNT(*) FILTER (WHERE has_voted)::NUMERIC
          / NULLIF(COUNT(*), 0) * 100, 2)             AS turnout_pct
FROM voters;

-- 1. Regional Voter Turnout Analysis
CREATE OR REPLACE VIEW regional_turnout_summary AS
SELECT
    region,
    COUNT(*) AS total_registered,
    COUNT(*) FILTER (WHERE has_voted) AS total_voted,
    ROUND(
        COUNT(*) FILTER (WHERE has_voted)::NUMERIC / 
        NULLIF(COUNT(*), 0) * 100, 
        2
    ) AS turnout_pct
FROM voters
GROUP BY region
ORDER BY turnout_pct DESC, region ASC;

-- 2. Candidate Regional Votes Breakdown (showing votes per candidate in each region)
CREATE OR REPLACE VIEW candidate_regional_votes AS
WITH regional_candidates AS (
    SELECT c.name AS candidate_name, c.symbol AS candidate_symbol, r.region
    FROM candidates c
    CROSS JOIN (SELECT DISTINCT region FROM voters) r
)
SELECT
    rc.region,
    rc.candidate_name,
    rc.candidate_symbol,
    COUNT(vt.id) AS votes_received,
    ROUND(
        COUNT(vt.id)::NUMERIC / 
        NULLIF(SUM(COUNT(vt.id)) OVER (PARTITION BY rc.region), 0) * 100, 
        2
    ) AS regional_vote_share_pct
FROM regional_candidates rc
LEFT JOIN voters v ON v.region = rc.region
LEFT JOIN votes vt ON vt.voter_id = v.id AND vt.candidate_name = rc.candidate_name
GROUP BY rc.region, rc.candidate_name, rc.candidate_symbol
ORDER BY rc.region ASC, votes_received DESC;

-- 3. Comprehensive Voter Audit Log (detects discrepancies for election integrity)
CREATE OR REPLACE VIEW voter_audit_report AS
SELECT
    v.id AS voter_id,
    v.name AS voter_name,
    v.region,
    v.has_voted AS voter_record_voted,
    v.voted_candidate AS voter_record_candidate,
    vt.candidate_name AS audit_log_candidate,
    vt.voted_at AS vote_timestamp,
    CASE
        WHEN v.has_voted = TRUE AND vt.id IS NULL 
            THEN 'DISCREPANCY: Marked as voted but missing audit log record'
        WHEN v.has_voted = FALSE AND vt.id IS NOT NULL 
            THEN 'DISCREPANCY: Marked as NOT voted but audit log record exists'
        WHEN v.voted_candidate <> vt.candidate_name 
            THEN 'DISCREPANCY: Candidate choice mismatch between registry and audit log'
        WHEN v.has_voted = FALSE AND vt.id IS NULL 
            THEN 'Consistent (Not Voted)'
        ELSE 'Consistent (Voted)'
    END AS audit_integrity_status
FROM voters v
FULL OUTER JOIN votes vt ON v.id = vt.voter_id;

-- 4. Election Winner and Margin Analysis (tracks leading margin details)
CREATE OR REPLACE VIEW election_winner_margin AS
WITH ranked_candidates AS (
    SELECT
        name,
        symbol,
        party_color,
        votes,
        ROW_NUMBER() OVER (ORDER BY votes DESC) AS rank_position,
        SUM(votes) OVER () AS total_election_votes
    FROM candidates
)
SELECT
    w.name AS winner_name,
    w.symbol AS winner_symbol,
    w.party_color AS winner_party_color,
    w.votes AS winner_votes,
    r.name AS runner_up_name,
    r.symbol AS runner_up_symbol,
    r.party_color AS runner_up_party_color,
    r.votes AS runner_up_votes,
    (w.votes - COALESCE(r.votes, 0)) AS vote_margin,
    ROUND(
        (w.votes - COALESCE(r.votes, 0))::NUMERIC / 
        NULLIF(w.total_election_votes, 0) * 100, 
        2
    ) AS margin_percentage
FROM ranked_candidates w
LEFT JOIN ranked_candidates r ON r.rank_position = 2
WHERE w.rank_position = 1;

-- 5. Voting Velocity / Hourly Traffic Density (shows peak casting hours)
CREATE OR REPLACE VIEW voting_time_density AS
SELECT
    DATE_TRUNC('hour', voted_at) AS hour_bucket,
    COUNT(*) AS votes_cast,
    ROUND(
        COUNT(*)::NUMERIC / 
        NULLIF(SUM(COUNT(*)) OVER (), 0) * 100, 
        2
    ) AS percentage_of_total_votes
FROM votes
GROUP BY hour_bucket
ORDER BY hour_bucket DESC;

-- Done
SELECT 'SecureVote schema created successfully.' AS status;
