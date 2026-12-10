-- Reverts 20261210000001 (applied, then found unnecessary: only 19 users have a referrer
-- and the RTDB referredBy query is indexed, so reading referrals from the mirror saves nothing).
ALTER TABLE public.users DROP COLUMN IF EXISTS referral_verified;
ALTER TABLE public.users DROP COLUMN IF EXISTS referral_status;
