-- Christmas squad sprint (announced on X, 2026-12-10).
-- Window: friends who joined from 2026-12-10 00:00 UTC; ends 2026-12-25 10:00 UTC.
-- A verified active invite = invitee with email verified + at least 7 completed 24h sessions,
-- not banned / multi-account / excluded, referral not rejected.
-- Rank: most verified active invites, then higher total sessions of those invitees, then
-- earlier time the inviter reached their count (latest join among counted invitees).
-- Prizes need a minimum: #1 30, #2 15, #3 5 invites; a tier below its minimum rolls over.
-- Results are frozen into sprint_results at the end (cloud function), so invitees who reach
-- 7 sessions after the deadline don't change them.

CREATE TABLE IF NOT EXISTS public.sprint_results (
    sprint_id TEXT PRIMARY KEY,
    results JSONB NOT NULL,
    frozen_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
ALTER TABLE public.sprint_results ENABLE ROW LEVEL SECURITY;
-- Read through christmas_sprint() only; writes by the service role.

CREATE INDEX IF NOT EXISTS idx_users_referred_by ON public.users (referred_by);

CREATE OR REPLACE FUNCTION public.christmas_sprint_live(my_uid TEXT DEFAULT NULL)
RETURNS JSONB
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    WITH invitees AS (
        SELECT i.referred_by AS inviter, i.sessions_completed, i.created_at,
               (i.email_verified AND i.sessions_completed >= 7
                AND NOT i.multi_account_flag AND NOT i.is_banned AND NOT i.exclude_from_rewards) AS ok
        FROM public.users i
        WHERE i.referred_by IS NOT NULL
          AND i.referred_by NOT LIKE 'REJECTED%'
          AND i.created_at >= TIMESTAMPTZ '2026-12-10 00:00:00+00'
          AND i.created_at <  TIMESTAMPTZ '2026-12-25 10:00:00+00'
    ),
    q AS (
        SELECT inviter, count(*) AS invites, sum(sessions_completed) AS sessions, max(created_at) AS reached_at
        FROM invitees WHERE ok GROUP BY inviter
    ),
    r AS (
        SELECT q.inviter, q.invites, q.sessions, u.username,
               row_number() OVER (ORDER BY q.invites DESC, q.sessions DESC, q.reached_at ASC) AS rank
        FROM q JOIN public.users u ON u.firebase_uid = q.inviter
        WHERE NOT u.is_banned AND NOT u.exclude_from_rewards AND NOT u.multi_account_flag
    )
    SELECT jsonb_build_object(
        'top', coalesce((SELECT jsonb_agg(jsonb_build_object('rank', rank, 'username', username,
                                                            'invites', invites, 'sessions', sessions) ORDER BY rank)
                         FROM r WHERE rank <= 10), '[]'::jsonb),
        'me', (SELECT jsonb_build_object('rank', rank, 'invites', invites) FROM r WHERE inviter = my_uid),
        -- My friends who joined in the window but don't qualify yet (on their way).
        'pending', (SELECT count(*) FROM invitees WHERE inviter = my_uid AND NOT ok),
        'final', false
    );
$$;

-- What the app calls: live standings until the end, then the frozen results (with my row).
CREATE OR REPLACE FUNCTION public.christmas_sprint(my_uid TEXT DEFAULT NULL)
RETURNS JSONB
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    frozen JSONB;
BEGIN
    SELECT results INTO frozen FROM public.sprint_results WHERE sprint_id = 'christmas_2026';
    IF frozen IS NULL THEN
        RETURN public.christmas_sprint_live(my_uid);
    END IF;
    RETURN jsonb_build_object(
        'top', frozen -> 'top',
        'me', (SELECT e FROM jsonb_array_elements(frozen -> 'all') e WHERE e ->> 'uid' = my_uid),
        'pending', 0,
        'final', true
    );
END;
$$;

-- Server only: snapshot of every ranked inviter, stored at the deadline.
CREATE OR REPLACE FUNCTION public.christmas_sprint_freeze()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    snap JSONB;
BEGIN
    WITH invitees AS (
        SELECT i.referred_by AS inviter, i.sessions_completed, i.created_at
        FROM public.users i
        WHERE i.referred_by IS NOT NULL AND i.referred_by NOT LIKE 'REJECTED%'
          AND i.created_at >= TIMESTAMPTZ '2026-12-10 00:00:00+00'
          AND i.created_at <  TIMESTAMPTZ '2026-12-25 10:00:00+00'
          AND i.email_verified AND i.sessions_completed >= 7
          AND NOT i.multi_account_flag AND NOT i.is_banned AND NOT i.exclude_from_rewards
    ),
    q AS (
        SELECT inviter, count(*) AS invites, sum(sessions_completed) AS sessions, max(created_at) AS reached_at
        FROM invitees GROUP BY inviter
    ),
    r AS (
        SELECT q.inviter, q.invites, q.sessions, u.username,
               row_number() OVER (ORDER BY q.invites DESC, q.sessions DESC, q.reached_at ASC) AS rank
        FROM q JOIN public.users u ON u.firebase_uid = q.inviter
        WHERE NOT u.is_banned AND NOT u.exclude_from_rewards AND NOT u.multi_account_flag
    )
    SELECT jsonb_build_object(
        'top', coalesce((SELECT jsonb_agg(jsonb_build_object('rank', rank, 'username', username,
                                                            'invites', invites, 'sessions', sessions) ORDER BY rank)
                         FROM r WHERE rank <= 10), '[]'::jsonb),
        'all', coalesce((SELECT jsonb_agg(jsonb_build_object('uid', inviter, 'rank', rank, 'invites', invites) ORDER BY rank)
                         FROM r), '[]'::jsonb)
    ) INTO snap;
    INSERT INTO public.sprint_results (sprint_id, results) VALUES ('christmas_2026', snap)
    ON CONFLICT (sprint_id) DO NOTHING;
    RETURN snap;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.christmas_sprint_live(TEXT) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.christmas_sprint_freeze() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.christmas_sprint(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.christmas_sprint(TEXT) TO authenticated;
GRANT EXECUTE ON FUNCTION public.christmas_sprint_live(TEXT) TO service_role;
GRANT EXECUTE ON FUNCTION public.christmas_sprint_freeze() TO service_role;
