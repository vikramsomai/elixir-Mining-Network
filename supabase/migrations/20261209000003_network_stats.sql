-- Network stats from the Supabase mirror, so the scheduled updateNetworkStats function no
-- longer downloads all of RTDB /publicProfiles (hourly) and every week-miner's full /users
-- record (every 6 hours). RTDB stays the source of truth; these columns are mirrored by
-- syncUserToSupabase.

ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS session_end_at BIGINT,   -- RTDB users/{uid}/sessionEndAt (ms)
    ADD COLUMN IF NOT EXISTS country TEXT;           -- RTDB users/{uid}/country, only if a valid 2-letter code

CREATE INDEX IF NOT EXISTS idx_users_session_end_at
    ON public.users (session_end_at);

-- Same figures updateNetworkStatsNow() computed from RTDB:
--   total_mined  = sum of max(0, totalcoins) over every public profile
--   active_week  = users whose session ends at or after week_start
--   countries    = top 10 countries among those users
CREATE OR REPLACE FUNCTION public.network_stats(week_start BIGINT)
RETURNS JSONB
LANGUAGE sql
STABLE
SET search_path = public
AS $$
    SELECT jsonb_build_object(
        'profiles',    (SELECT count(*) FROM public.public_profiles),
        'total_mined', (SELECT coalesce(sum(greatest(total_coins, 0)), 0) FROM public.public_profiles),
        'active_week', (SELECT count(*) FROM public.users WHERE session_end_at >= week_start),
        'countries',   (SELECT coalesce(jsonb_agg(jsonb_build_array(country, n) ORDER BY n DESC, country), '[]'::jsonb)
                        FROM (SELECT country, count(*) AS n
                              FROM public.users
                              WHERE session_end_at >= week_start AND country IS NOT NULL
                              GROUP BY country
                              ORDER BY n DESC, country
                              LIMIT 10) t)
    );
$$;

-- Server only: the app never calls this.
REVOKE EXECUTE ON FUNCTION public.network_stats(BIGINT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.network_stats(BIGINT) TO service_role;
