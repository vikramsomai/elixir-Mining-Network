-- Mirrors of two RTDB nodes the app reads directly (both ".read": "auth != null" in RTDB).
-- Written only by the sync functions (secret key); signed-in users may read.

-- 1. PUBLIC PROFILES (RTDB /publicProfiles/{uid}, built by economy.js publicProfileOf)
CREATE TABLE IF NOT EXISTS public.public_profiles (
    firebase_uid TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    display_name TEXT,
    profile_pic_url TEXT,
    total_coins NUMERIC(18, 6) NOT NULL DEFAULT 0,
    season_coins NUMERIC(18, 6) NOT NULL DEFAULT 0,
    season_lyx NUMERIC(18, 6) NOT NULL DEFAULT 0,
    is_og_founder BOOLEAN NOT NULL DEFAULT FALSE,
    is_og_legend BOOLEAN NOT NULL DEFAULT FALSE,
    v2_migrated BOOLEAN NOT NULL DEFAULT FALSE,
    legacy_coins_snapshot NUMERIC(18, 6) NOT NULL DEFAULT 0,
    email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    verified_referrals INTEGER NOT NULL DEFAULT 0,
    last_active_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Leaderboard sorts used by the app.
CREATE INDEX IF NOT EXISTS idx_public_profiles_total_coins ON public.public_profiles (total_coins DESC);
CREATE INDEX IF NOT EXISTS idx_public_profiles_season_coins ON public.public_profiles (season_coins DESC);
CREATE INDEX IF NOT EXISTS idx_public_profiles_verified_referrals ON public.public_profiles (verified_referrals DESC);

-- 2. MONTHLY SQUAD STANDINGS (RTDB /monthly_squad_standings/{seasonId}/{uid})
CREATE TABLE IF NOT EXISTS public.monthly_squad_standings (
    season_id TEXT NOT NULL,
    firebase_uid TEXT NOT NULL,
    username TEXT,
    rank INTEGER NOT NULL DEFAULT 0,
    verified_invites INTEGER NOT NULL DEFAULT 0,
    lyx_contribution NUMERIC(18, 2) NOT NULL DEFAULT 0,
    updated_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (season_id, firebase_uid)
);

CREATE INDEX IF NOT EXISTS idx_monthly_squad_standings_rank
    ON public.monthly_squad_standings (season_id, rank ASC);

-- 3. GRANTS + RLS (read-only for signed-in users, same as RTDB auth != null)
GRANT SELECT ON public.public_profiles TO authenticated;
GRANT SELECT ON public.monthly_squad_standings TO authenticated;

ALTER TABLE public.public_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.monthly_squad_standings ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "public_profiles_select_signed_in" ON public.public_profiles;
CREATE POLICY "public_profiles_select_signed_in"
    ON public.public_profiles
    FOR SELECT
    TO authenticated
    USING (true);

DROP POLICY IF EXISTS "monthly_squad_standings_select_signed_in" ON public.monthly_squad_standings;
CREATE POLICY "monthly_squad_standings_select_signed_in"
    ON public.monthly_squad_standings
    FOR SELECT
    TO authenticated
    USING (true);
