-- The app's SupabaseClient parses JSON arrays only: expose christmas_sprint as a one-row set.
DROP FUNCTION IF EXISTS public.christmas_sprint(TEXT);

CREATE OR REPLACE FUNCTION public.christmas_sprint(my_uid TEXT DEFAULT NULL)
RETURNS SETOF JSONB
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
        RETURN NEXT public.christmas_sprint_live(my_uid);
        RETURN;
    END IF;
    RETURN NEXT jsonb_build_object(
        'top', frozen -> 'top',
        'me', (SELECT e FROM jsonb_array_elements(frozen -> 'all') e WHERE e ->> 'uid' = my_uid),
        'pending', 0,
        'final', true
    );
END;
$$;

REVOKE EXECUTE ON FUNCTION public.christmas_sprint(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.christmas_sprint(TEXT) TO authenticated;
