-- Added for reading referrals from the mirror; reverted by 20261210000002 (not needed:
-- only 19 users have a referrer and the RTDB referredBy query is indexed).
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS referral_verified BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS referral_status TEXT;
