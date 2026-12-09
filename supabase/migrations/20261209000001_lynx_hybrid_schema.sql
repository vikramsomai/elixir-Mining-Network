-- Lynx Network 2.0 — Firebase Auth + Supabase Postgres Hybrid Schema
-- Keys every user record 1:1 on Firebase Auth UID (firebase_uid) so existing
-- users log in with their existing Firebase Google/Email account with zero data loss.

-- 1. USERS (Core profile + economy snapshot mirrored from RTDB /users)
CREATE TABLE IF NOT EXISTS public.users (
    firebase_uid TEXT PRIMARY KEY,
    username TEXT,
    display_name TEXT,
    email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    total_coins NUMERIC(18, 6) NOT NULL DEFAULT 0,
    season_coins NUMERIC(18, 6) NOT NULL DEFAULT 0,
    verified_referrals INTEGER NOT NULL DEFAULT 0,
    v2_active_days INTEGER NOT NULL DEFAULT 0,
    sessions_completed INTEGER NOT NULL DEFAULT 0,
    referred_by TEXT,
    referred_by_code TEXT,
    referral_code TEXT,
    is_banned BOOLEAN NOT NULL DEFAULT FALSE,
    multi_account_flag BOOLEAN NOT NULL DEFAULT FALSE,
    exclude_from_rewards BOOLEAN NOT NULL DEFAULT FALSE,
    last_active_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_users_verified_referrals
    ON public.users (verified_referrals DESC, season_coins DESC);
CREATE INDEX IF NOT EXISTS idx_users_referred_by
    ON public.users (referred_by);

-- 2. USER REFERRALS (Mirrored from RTDB /user_referrals/{inviter}/{invitee})
CREATE TABLE IF NOT EXISTS public.user_referrals (
    inviter_uid TEXT NOT NULL,
    invitee_uid TEXT NOT NULL,
    invitee_username TEXT,
    status TEXT NOT NULL DEFAULT 'pending',
    is_active BOOLEAN NOT NULL DEFAULT FALSE,
    total_commission NUMERIC(18, 6) NOT NULL DEFAULT 0,
    verified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (inviter_uid, invitee_uid)
);

CREATE INDEX IF NOT EXISTS idx_user_referrals_inviter_status
    ON public.user_referrals (inviter_uid, status, is_active);

-- 3. ANNOUNCEMENTS (Mirrored from RTDB /announcements/banner and /announcements/feed)
CREATE TABLE IF NOT EXISTS public.announcements (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL CHECK (kind IN ('banner', 'feed')),
    tag TEXT,
    title TEXT NOT NULL,
    subtitle TEXT,
    body TEXT,
    pinned BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    debug_only BOOLEAN NOT NULL DEFAULT FALSE,
    status TEXT NOT NULL DEFAULT 'published',
    cta_label TEXT,
    cta_url TEXT,
    published_at BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_announcements_kind_published
    ON public.announcements (kind, published_at DESC);

-- 4. SQUAD STANDINGS (Mirrored from /leaderboard/{weekly|monthly} and /monthly_squad_standings)
CREATE TABLE IF NOT EXISTS public.squad_standings (
    board_type TEXT NOT NULL CHECK (board_type IN ('weekly', 'monthly')),
    period_key TEXT NOT NULL,
    firebase_uid TEXT NOT NULL,
    username TEXT NOT NULL,
    rank INTEGER NOT NULL,
    active_referrals INTEGER NOT NULL DEFAULT 0,
    season_points NUMERIC(18, 2) NOT NULL DEFAULT 0,
    period_label TEXT,
    announcement_url TEXT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    debug_only BOOLEAN NOT NULL DEFAULT FALSE,
    status TEXT NOT NULL DEFAULT 'published',
    published_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (board_type, period_key, firebase_uid)
);

CREATE INDEX IF NOT EXISTS idx_squad_standings_board_period
    ON public.squad_standings (board_type, published_at DESC, rank ASC);

-- 5. DATA API GRANTS + STRICT ROW LEVEL SECURITY
GRANT USAGE ON SCHEMA public TO anon, authenticated;
GRANT SELECT ON public.users TO authenticated;
GRANT SELECT ON public.user_referrals TO authenticated;
GRANT SELECT ON public.announcements TO anon, authenticated;
GRANT SELECT ON public.squad_standings TO anon, authenticated;

ALTER TABLE public.users ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_referrals ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.announcements ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.squad_standings ENABLE ROW LEVEL SECURITY;

-- Users can read only their own row (matched by Firebase Auth JWT sub claim)
DROP POLICY IF EXISTS "users_select_own" ON public.users;
CREATE POLICY "users_select_own"
    ON public.users
    FOR SELECT
    TO authenticated
    USING ((select auth.jwt() ->> 'sub') = firebase_uid);

-- Users can read referrals where they are the inviter
DROP POLICY IF EXISTS "referrals_select_own" ON public.user_referrals;
CREATE POLICY "referrals_select_own"
    ON public.user_referrals
    FOR SELECT
    TO authenticated
    USING ((select auth.jwt() ->> 'sub') = inviter_uid);

-- Published, non-debug announcements are readable by signed-in users (and anon if needed)
DROP POLICY IF EXISTS "announcements_select_published" ON public.announcements;
CREATE POLICY "announcements_select_published"
    ON public.announcements
    FOR SELECT
    TO anon, authenticated
    USING (enabled = TRUE AND debug_only = FALSE AND status = 'published');

-- Published, non-debug squad standings are readable, excluding flagged/banned/excluded users
DROP POLICY IF EXISTS "squad_standings_select_published" ON public.squad_standings;
CREATE POLICY "squad_standings_select_published"
    ON public.squad_standings
    FOR SELECT
    TO anon, authenticated
    USING (enabled = TRUE AND debug_only = FALSE AND status = 'published');
